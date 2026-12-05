"""Secret-free versioned references. Local parsing never grants remote authority."""
from __future__ import annotations

from dataclasses import dataclass
import json
import os
from pathlib import Path
from typing import Any, cast
import tempfile
from urllib.parse import unquote, urlsplit

import httpx

from .api.runtime import ObservationImpl
from .client import Client, Context, Job, scope_token
from .dto import OBSERVATION_CLASS, object_payload, observation_from_wire
from .errors import (ConfigurationError, InvalidRequestError, JobUnavailableError, KlabError,
                     MissingAssetError, ProtocolError, UnsupportedOperationError)
from .transport import _normalize_service_url

MAX_HANDLE_BYTES = 65536
MAX_PERCENT_DECODINGS = 4
_COMMON = {"version", "kind", "runtime_id", "runtime_url", "context_id", "scope"}
_JOB_FIELDS = {"job_id", "service", "service_id", "service_url", "result_kind"}
_RELATIONSHIP_FIELDS = {"source_observation_id", "target_observation_id"}


class HandleFormatError(InvalidRequestError):
    """Local schema/JSON failure; diagnostics never include the supplied data."""


class HandleIdentityError(InvalidRequestError):
    """Configured/remote identity differs; no file-provided origin is followed."""


class HandleIOError(KlabError):
    """Local file operation failed; inspect the explicitly requested destination."""


def _text(value):
    if not isinstance(value, str) or not value.strip() or any(ord(c) < 32 for c in value):
        raise HandleFormatError("Handle identifiers require nonblank, control-free text")
    try:
        size = len(value.encode("utf-8"))
    except UnicodeError:
        raise HandleFormatError("Handle text must be valid UTF-8") from None
    if size > 4096:
        raise HandleFormatError("Handle identifier exceeds its size limit")
    return value


def _id(value):
    if type(value) is not int or not 0 < value <= 2**63 - 1:
        raise HandleFormatError("Handle IDs require positive signed-64-bit integers")
    return value


def _service_identity(value):
    _text(value)
    if any(c.isspace() for c in value) or value.startswith("eyJ") and value.count(".") == 2:
        raise HandleFormatError("Service identities cannot contain authentication material")
    return value


def _url(value):
    _text(value)
    try:
        parsed = urlsplit(value)
        if (parsed.scheme not in {"https", "http"} or not parsed.hostname or parsed.username is not None
                or parsed.password is not None or "?" in value or "#" in value or any(c.isspace() for c in value)):
            raise HandleFormatError("Handle origins must be explicit credential-free HTTP(S) service URLs")
        return _text(_normalize_service_url(value))
    except (ValueError, httpx.InvalidURL):
        raise HandleFormatError("Invalid handle service URL") from None


def _selection(token, root):
    _text(token)
    _text(root)
    try:
        validated = cast(str, scope_token(token))  # _text above rejects non-text/user-only scopes.
    except InvalidRequestError:
        raise HandleFormatError("Invalid saved scope grammar") from None
    base, marker, observer = validated.partition("#")
    parts = base.split(".")
    if len(parts) < 2 or ".".join(parts[:2]) != root or len(root.split(".")) != 2:
        raise HandleFormatError("Saved root and focused context identities differ")
    focus = tuple(_id(int(part)) for part in parts[2:])
    observer_id = _id(int(observer)) if marker else None
    return focus, observer_id


@dataclass(frozen=True)
class Handle:
    kind: str
    runtime_id: str
    runtime_url: str
    context_id: str
    scope: str
    version: int = 1
    observation_id: int | None = None
    job_id: int | None = None
    service: str | None = None
    service_id: str | None = None
    service_url: str | None = None
    result_kind: str | None = None
    source_observation_id: int | None = None
    target_observation_id: int | None = None

    def __post_init__(self):
        if type(self.version) is not int:
            raise HandleFormatError("Handle schema version must be an integer")
        if self.version not in (1, 2):
            raise UnsupportedOperationError("Unsupported saved-handle schema version")
        if self.version == 2:
            if self.source_observation_id is None or self.target_observation_id is None:
                raise UnsupportedOperationError("Handle version2 requires an explicit persisted relationship pair")
            _id(self.source_observation_id); _id(self.target_observation_id)
            if self.source_observation_id == self.target_observation_id:
                raise HandleFormatError("Saved relationship endpoints must be distinct")
        elif self.source_observation_id is not None or self.target_observation_id is not None:
            raise HandleFormatError("Version1 cannot carry relationship endpoint fields")
        if self.kind not in ("context", "observation", "job"):
            raise HandleFormatError("Unknown handle kind")
        _service_identity(self.runtime_id)
        _selection(self.scope, self.context_id)
        object.__setattr__(self, "runtime_url", _url(self.runtime_url))
        job_fields = (self.job_id, self.service, self.service_id, self.service_url, self.result_kind)
        if self.kind == "job":
            _id(self.job_id)
            if self.observation_id is not None or self.service not in ("runtime", "resolver", "resources"):
                raise HandleFormatError("Invalid job service or extra observation identity")
            _service_identity(self.service_id)
            object.__setattr__(self, "service_url", _url(self.service_url))
            allowed = ({"observation", "mapping", "observation-table"} if self.service == "runtime" else
                {"provider-data"} if self.service == "resources" else {"dataflow", "mapping"})
            if not isinstance(self.result_kind, str) or self.result_kind not in allowed:
                raise HandleFormatError("Unknown or incompatible saved job decoder")
            if self.service == "runtime" and (self.service_id != self.runtime_id or self.service_url != self.runtime_url):
                raise HandleFormatError("Runtime job identity must equal its home Runtime")
        else:
            if any(value is not None for value in job_fields):
                raise HandleFormatError("Non-job handles cannot carry job/service/decoder fields")
            if self.kind == "observation":
                _id(self.observation_id)
            elif self.observation_id is not None:
                raise HandleFormatError("Context handles cannot carry an observation ID")

    def to_dict(self):
        values = {key: getattr(self, key) for key in _COMMON}
        if self.version == 2:
            values.update({key: getattr(self, key) for key in _RELATIONSHIP_FIELDS})
        if self.kind == "observation":
            values["observation_id"] = self.observation_id
        elif self.kind == "job":
            values.update({key: getattr(self, key) for key in _JOB_FIELDS})
        return values

    def dumps(self):
        return json.dumps(self.to_dict(), sort_keys=True, ensure_ascii=False, separators=(",", ":"))

    def inspect(self):
        return {**self.to_dict(), "remote_verified": False}

    def save(self, path, *, overwrite=False):
        return save_handle(self, path, overwrite=overwrite)

    def restore(self, client, *, allow_relocation=False):
        return restore_handle(client, self, allow_relocation=allow_relocation)

    @classmethod
    def loads(cls, contents):
        if not isinstance(contents, (str, bytes)):
            raise HandleFormatError("Saved handles require UTF-8 JSON text or bytes")
        try:
            raw = contents.encode("utf-8") if isinstance(contents, str) else contents
            if len(raw) > MAX_HANDLE_BYTES:
                raise HandleFormatError("Saved handle exceeds the input size limit")
            values = json.loads(raw.decode("utf-8"), object_pairs_hook=_unique, parse_constant=_invalid_constant)
        except (UnicodeError, ValueError, RecursionError):
            raise HandleFormatError("Invalid or truncated saved-handle JSON") from None
        if not isinstance(values, dict):
            raise HandleFormatError("Saved handle must be a JSON object")
        kind = values.get("kind")
        expected = _COMMON | ({"observation_id"} if kind == "observation" else _JOB_FIELDS if kind == "job" else set())
        if values.get("version") == 2: expected |= _RELATIONSHIP_FIELDS
        if set(values) != expected:
            raise HandleFormatError("Saved handle fields are missing or unknown; snapshots/secrets are not supported")
        return cls(**values)

    @classmethod
    def load(cls, path):
        return load_handle(path)


def _unique(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise HandleFormatError("Duplicate saved-handle JSON keys")
        result[key] = value
    return result


def _invalid_constant(value):
    raise HandleFormatError("Nonfinite JSON values are not permitted in handles")


def _runtime_identity(client):
    try:
        identity = client._known_runtime_identity()
    except InvalidRequestError as error:
        raise HandleIdentityError(str(error)) from None
    if not identity:
        raise ConfigurationError("Initialize/configure the home Runtime identity before offline handle creation")
    return identity


def _no_credentials(reference, client):
    credentials = (tuple(endpoint.credential for endpoint in client.transport.endpoints.values() if endpoint.credential)
                   + tuple(client.transport.sensitive_values))
    for value in reference.to_dict().values():
        if not isinstance(value, str):
            continue
        # Inspection only: never rewrite identity/base paths or route to decoded URLs.
        # Schema bounds each value; a fixed decoding budget bounds layered escapes.
        depth = 0
        while True:
            if any(credential and credential in value for credential in credentials):
                raise HandleFormatError("A saved reference cannot contain a configured credential")
            try:
                decoded = unquote(value, encoding="utf-8", errors="strict")
            except UnicodeError:
                raise HandleFormatError("Saved reference contains invalid percent-encoded UTF-8") from None
            if decoded == value:
                break
            if depth == MAX_PERCENT_DECODINGS:
                raise HandleFormatError("Saved reference exceeds the percent-encoding inspection limit")
            depth += 1
            value = decoded


def to_handle(source):
    if isinstance(source, Handle):
        return source
    extra = {}
    if isinstance(source, Context):
        context, client, kind = source, source.client, "context"
    elif isinstance(source, ObservationImpl):
        if source._context is None:
            raise HandleFormatError("Unbound observations cannot produce durable handles")
        context, client, kind = source._context, source._context.client, "observation"
        extra["observation_id"] = _id(source.id)
    elif isinstance(source, Job):
        source._check_binding()
        client, kind = source.client, "job"
        token = scope_token(source.scope)
        if token is None or len(token.split("#")[0].split(".")) < 2:
            raise HandleFormatError("Durable job handles require a context scope")
        root = ".".join(token.split("#")[0].split(".")[:2])
        context = source.scope if isinstance(source.scope, Context) else Context(client, {"id": root}, token=token)
        if source.result_kind is None:
            raise UnsupportedOperationError("Custom job decoders cannot be saved; use supported service job helpers")
        service = source.service
        if service not in ("runtime", "resolver", "resources"):
            raise UnsupportedOperationError("Unsupported saved executing-service kind")
        service_id = _runtime_identity(client) if service == "runtime" else client._service_id_cache.get(service)
        if not service_id:
            raise ConfigurationError("Read the executing peer capabilities before offline job-handle creation")
        extra.update(job_id=source.id, service=service, service_id=service_id,
            service_url=client.transport.endpoint(service).url, result_kind=source.result_kind)
    else:
        raise HandleFormatError("Only Context, bound ObservationImpl, Job or Handle objects can be saved")
    from .selections import relationship_options
    selection = relationship_options(context).get("relationship")
    if selection is not None:
        extra.update(version=2, source_observation_id=selection[0], target_observation_id=selection[1])
    runtime_url = _url(client.transport.endpoint("runtime").url)
    try:
        client._validate_context_binding(context)
    except InvalidRequestError as error:
        raise HandleIdentityError(str(error)) from None
    runtime_id = _runtime_identity(client)
    reference = Handle(kind=kind, runtime_id=runtime_id, runtime_url=runtime_url,
        context_id=context.id, scope=cast(str, scope_token(context)), **extra)
    _no_credentials(reference, client)
    return reference


def save_handle(source, path, *, overwrite=False):
    if type(overwrite) is not bool:
        raise HandleFormatError("Overwrite policy must be an explicit boolean")
    reference = to_handle(source)
    data = reference.dumps().encode("utf-8")
    temporary = None
    failure = close_note = None
    try:
        destination = Path(path)
        if not destination.parent.is_dir():
            raise HandleIOError("Handle destination parent must already exist")
        descriptor, name = tempfile.mkstemp(prefix=".klab-handle-", dir=destination.parent)
        temporary = Path(name)
        try:
            view = memoryview(data)
            while view:
                written = os.write(descriptor, view)
                if written <= 0:
                    raise OSError("Short handle write")
                view = view[written:]
            os.fsync(descriptor)
        except BaseException as error:
            failure = error
            raise
        finally:
            try:
                os.close(descriptor)
            except BaseException as cleanup:
                close_note = "Handle descriptor cleanup failed: " + type(cleanup).__name__
                if failure is None:
                    raise
                failure.add_note(close_note)
        if overwrite:
            os.replace(temporary, destination)
            temporary = None
        else:
            # Atomic no-clobber publication; unsupported filesystems fail explicitly.
            os.link(temporary, destination)
    except (OSError, TypeError, ValueError):
        failure = HandleIOError("Handle write/publication failed; inspect the requested destination")
        if close_note is not None:
            failure.add_note(close_note)
        raise failure from None
    except BaseException as error:
        failure = error
        raise
    finally:
        if temporary is not None:
            try:
                temporary.unlink(missing_ok=True)
            except OSError:
                if failure is None:
                    raise HandleIOError("Handle temporary-file cleanup failed; inspect the requested destination") from None
                failure.add_note("Handle temporary-file cleanup failed: OSError")
    return reference


def load_handle(path):
    try:
        with Path(path).open("rb") as stream:
            data = stream.read(MAX_HANDLE_BYTES + 1)
    except (OSError, TypeError, ValueError):
        raise HandleIOError("Cannot read the requested handle file") from None
    return Handle.loads(data)


def _lookup(context, observation_id):
    rows = context.client.runtime.query_knowledge_graph(
        {"type": "QUERY", "resultType": "OBSERVATION", "id": observation_id, "limit": 2}, context)
    if not rows:
        raise MissingAssetError("Saved observation/selection is absent or inaccessible in this context")
    if len(rows) != 1 or rows[0].get("@CLASS") != OBSERVATION_CLASS:
        raise ProtocolError("Observation lookup returned an incompatible or nonunique asset")
    return _decode_observation(context, rows[0], observation_id)


def _decode_observation(context, payload, observation_id=None):
    payload = object_payload(payload, "observation")
    if payload.get("@CLASS") != OBSERVATION_CLASS:
        raise ProtocolError("Saved observation job returned an incompatible result")
    if (type(payload.get("id")) is not int or payload["id"] < 0
            or observation_id is not None and payload["id"] != observation_id):
        raise HandleIdentityError("Observation lookup returned a different identity")
    urn = payload.get("urn")
    if not isinstance(urn, str) or not urn.startswith((context.id + ".", context.id + ":")):
        raise HandleIdentityError("Observation lookup returned an asset outside the saved context")
    return observation_from_wire(payload, context)


def restore_handle(client, reference, *, allow_relocation=False):
    if not isinstance(client, Client) or not isinstance(reference, Handle) or type(allow_relocation) is not bool:
        raise HandleFormatError("Restore requires an explicit Client, validated Handle and boolean relocation policy")
    _no_credentials(reference, client)
    runtime_url = _url(client.transport.endpoint("runtime").url)
    if runtime_url != reference.runtime_url and not allow_relocation:
        raise HandleIdentityError("Configured Runtime origin/base path differs from the saved reference")
    if reference.kind == "job":
        service_url = _url(client.transport.endpoint(cast(str, reference.service)).url)
        if service_url != reference.service_url and not allow_relocation:
            raise HandleIdentityError("Configured job-service origin/base path differs from the saved reference")
    runtime_id = client.runtime.capabilities().service_id
    if runtime_id != reference.runtime_id or client.runtime_service_id not in (None, runtime_id):
        raise HandleIdentityError("Authenticated/configured home Runtime identity differs from the saved reference")
    if reference.kind == "job" and reference.service != "runtime":
        if getattr(client, cast(str, reference.service)).capabilities().service_id != reference.service_id:
            raise HandleIdentityError("Executing peer identity differs from the saved reference")
    client.runtime_service_id = runtime_id
    root = client.attach_context(reference.context_id)
    if root.id != reference.context_id:
        raise ProtocolError("Attach returned a different root context")
    if root.configuration.get("serviceId") not in (None, runtime_id):
        raise HandleIdentityError("Attached context belongs to another Runtime")
    focus, observer = _selection(reference.scope, reference.context_id)
    for observation_id in focus:
        _lookup(root, observation_id)
    if observer is not None:
        selected = _lookup(root, observer)
        if "AGENT" not in selected.observable.semantics.raw.get("type", []):
            raise HandleIdentityError("Saved observer selection is not a persisted agent")
    context = Context(client, root.configuration, token=reference.scope, owned=False)
    if reference.version == 2:
        source = _lookup(root, reference.source_observation_id)
        target = _lookup(root, reference.target_observation_id)
        context = context.between(source, target)
    if reference.kind == "context":
        return context
    if reference.kind == "observation":
        observation = _lookup(root, reference.observation_id)
        observation._context = context
        return observation
    decoder = None
    if reference.result_kind == "observation":
        decoder = lambda payload: _decode_observation(context, payload)
    elif reference.result_kind == "dataflow":
        decoder = lambda payload: object_payload(payload, "dataflow")
    job_type = Job
    if reference.result_kind == "provider-data":
        from .provider_data import ProviderDataJob
        job_type = ProviderDataJob
    # Frozen Handle validation requires these fields for the remaining Job kind.
    job: Job[Any] = job_type(client, cast(int, reference.job_id), context, service=reference.service, decoder=decoder, result_kind=reference.result_kind)
    if job.status().status == "EMPTY":
        raise JobUnavailableError(job.id, "Saved job is unavailable or expired; no work was recreated")
    return job
