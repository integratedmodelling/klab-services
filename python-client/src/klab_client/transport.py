"""Explicit, origin-bound synchronous HTTP transport. No automatic retries."""
from __future__ import annotations

import math
import re
import time
from dataclasses import dataclass, field
from contextlib import contextmanager
from urllib.parse import urlsplit

import httpx

from .errors import (
    AuthenticationError, AuthorizationError, ConfigurationError, InvalidRequestError,
    MissingAssetError, ProtocolError, ServerError, SubmissionOutcomeUnknown, TransportError,
)


_ADVERTISEMENT_REQUIRED = object()


def _normalize_service_url(value):
    """Canonical service origin/base path, retaining path and escape semantics."""
    url = httpx.URL(value)
    if url.port == {"http": 80, "https": 443}[url.scheme]:
        url = url.copy_with(port=None)
    return str(url).rstrip("/")


@dataclass(frozen=True)
class Endpoint:
    url: str
    credential: str | None = field(default=None, repr=False)

    def __post_init__(self):
        parsed = urlsplit(self.url)
        if (parsed.scheme not in {"http", "https"} or not parsed.hostname
                or parsed.username or parsed.password or parsed.query or parsed.fragment):
            raise ConfigurationError("Endpoint must be an HTTP(S) service URL without credentials/query/fragment")
        if self.credential is not None and (not self.credential.strip() or "\r" in self.credential or "\n" in self.credential):
            raise ConfigurationError("Issued credential must be nonblank and single-line")


class _TransportPolicy:
    """Shared configuration, credential redaction and wire-response interpretation."""

    def __init__(self, endpoints, *, timeout=30, poll_interval=.5):
        if not all(math.isfinite(v) and v > 0 for v in (timeout, poll_interval)):
            raise ConfigurationError("Timeout and polling interval must be finite and positive")
        self.endpoints = dict(endpoints)
        self.timeout = timeout
        self.poll_interval = poll_interval
        self.local_service_keys = {}
        self.credential_resolver = None
        self.sensitive_values: tuple[str, ...] = ()

    def redact(self, text: str) -> str:
        for value in self.sensitive_values:
            if value:
                text = text.replace(value, "[REDACTED]")
        for endpoint in self.endpoints.values():
            if endpoint.credential:
                text = text.replace(endpoint.credential, "[REDACTED]")
        return re.sub(r"(?i)(authorization|access[_-]?token|server-key|credential)(\s*[=:]\s*)([^\s,;]+)",
                      r"\1\2[REDACTED]", text)

    def endpoint(self, service: str) -> Endpoint:
        try:
            return self.endpoints[service]
        except KeyError:
            raise ConfigurationError(f"Configure the {service} endpoint explicitly") from None

    def _credential(self, service, endpoint, deadline=None):
        if self.credential_resolver is not None:
            return self.credential_resolver(service, endpoint.url, deadline)
        return endpoint.credential

    def _headers(self, route, *, response="json", scope=None, service_id=None,
                 text=None, max_response_bytes=None, binary=None, relationship=None):
        if max_response_bytes is not None and (type(max_response_bytes) is not int or max_response_bytes <= 0):
            raise InvalidRequestError("Response byte budget must be a positive integer")
        if not route.startswith("/") or ".." in route or route.startswith("//"):
            raise InvalidRequestError("Route must be a service-relative absolute path")
        headers = {"Accept": "text/plain, application/json;q=0.9" if response == "text" else "application/json"}
        if response == "connect":
            headers["klab-scope-advertisement"] = "check"
        if response == "avro":
            headers["Accept"] = "application/octet-stream"
        if max_response_bytes is not None:
            headers["Accept-Encoding"] = "identity"
        if scope:
            headers["klab-scope"] = scope
        if service_id:
            headers["klab-service"] = service_id
        if relationship is not None:
            if (not isinstance(relationship, tuple) or len(relationship) != 2
                    or any(type(n) is not int or not 1 <= n <= 2**63 - 1 for n in relationship)
                    or relationship[0] == relationship[1] or not scope or not service_id):
                raise InvalidRequestError("Relationship headers require a scoped Runtime and two distinct persisted IDs")
            headers["klab-source-observation"] = str(relationship[0])
            headers["klab-target-observation"] = str(relationship[1])
        if text is not None:
            headers["Content-Type"] = "text/plain"
        if binary is not None:
            headers["Content-Type"] = "application/octet-stream"
        return headers

    def _content(self, binary, json, text, files):
        if binary is None:
            try:
                return text.encode() if text is not None else None
            except (AttributeError, TypeError, ValueError):
                raise InvalidRequestError("Text body cannot be encoded as checked UTF8") from None
        if (not isinstance(binary, bytes) or len(binary) > 8 * 1024 * 1024
                or json is not None or text is not None or files is not None):
            raise InvalidRequestError("Binary body requires at most8MiB explicit bytes and no competing body")
        return binary

    def _response(self, result, service, method, route, *, response="json", ambiguous=False):
        if not 200 <= result.status_code < 300:
            if ambiguous and result.status_code >= 500:
                raise SubmissionOutcomeUnknown(f"{service} {method} HTTP {result.status_code}; "
                    "server outcome unknown; inspect remote state before retrying: "
                    + self.redact(result.text)[:2000])
            error = {401: AuthenticationError, 403: AuthorizationError, 400: InvalidRequestError,
                     404: MissingAssetError, 422: InvalidRequestError}.get(result.status_code, ServerError)
            failure = error(f"{service} {method} HTTP {result.status_code}: "
                            + self.redact(result.text)[:2000])
            failure.status_code = result.status_code
            raise failure
        if response == "connect" and result.headers.get("klab-scope-advertisement") == "required":
            return _ADVERTISEMENT_REQUIRED
        if response == "text":
            return result.text
        if response == "avro":
            media = result.headers.get("content-type", "").split(";", 1)[0].strip().lower()
            if media not in ("", "application/octet-stream"):
                raise ProtocolError("Provider data response declares an incompatible media type")
            return result.content
        if response == "bytes":
            return result.content
        if (response == "json" and service == "resources" and method == "GET"
                and result.status_code == 200 and result.content == b""
                and route.startswith("/api/v1/retrieve/")):
            # ResourceCRUDController returns a Java null directly for absent
            # assets, which Spring can serialize as HTTP200 with no bytes. This
            # native read route only: malformed JSON and all other routes stay strict.
            asset_class, separator, urn = route[len("/api/v1/retrieve/"):].partition("/")
            if asset_class and separator and urn:
                failure = MissingAssetError("Resources native retrieval returned no asset (HTTP 200 empty body)")
                failure.status_code = 200
                raise failure
        try:
            return result.json()
        except ValueError:
            raise ProtocolError(f"{service} returned invalid JSON for {route}") from None


class Transport(_TransportPolicy):
    def __init__(self, endpoints: dict[str, Endpoint], *, timeout: float = 30,
                 poll_interval: float = .5, verify: bool | str = True,
                 http_transport: httpx.BaseTransport | None = None):
        super().__init__(endpoints, timeout=timeout, poll_interval=poll_interval)
        self._http = httpx.Client(timeout=timeout, verify=verify, transport=http_transport,
                                  follow_redirects=False, trust_env=False)

    def request(self, service: str, method: str, route: str, *, scope: str | None = None,
                service_id: str | None = None, json=None, text: str | None = None,
                params=None, response: str = "json", ambiguous: bool = False,
                 timeout: float | None = None, deadline: float | None = None,
                    max_response_bytes: int | None = None, files=None, binary=None, relationship=None):
        endpoint = self.endpoint(service)
        content = self._content(binary, json, text, files)
        headers = self._headers(route, response=response, scope=scope, service_id=service_id,
                                text=text, max_response_bytes=max_response_bytes, binary=binary, relationship=relationship)
        credential = self._credential(service, endpoint, deadline)
        if credential:
            headers["Authorization"] = credential
            if key := self.local_service_keys.get(endpoint.url):
                headers["server-key"] = key
        try:
            if deadline is not None and time.monotonic() >= deadline:
                raise TransportError("Request waiting deadline expired")
            with self._http.stream(method, endpoint.url.rstrip("/") + route,
                                         headers=headers, json=json, files=files,
                                         content=content,
                                         params=params, timeout=timeout or self.timeout) as streamed:
                if max_response_bytes is not None and streamed.headers.get("content-encoding", "identity").lower() != "identity":
                    raise ProtocolError("Byte-bounded responses require identity content encoding")
                chunks = []
                received = 0
                for chunk in streamed.iter_bytes(chunk_size=65536 if max_response_bytes is not None else None):
                    received += len(chunk)
                    if max_response_bytes is not None and received > max_response_bytes:
                        raise ProtocolError("Response exceeded the requested byte budget")
                    if deadline is not None and time.monotonic() >= deadline:
                        raise TransportError("Request waiting deadline expired")
                    chunks.append(chunk)
                if deadline is not None and time.monotonic() >= deadline:
                    raise TransportError("Request waiting deadline expired")
                decoded_headers = {key: value for key, value in streamed.headers.items()
                                   if key.lower() not in {"content-encoding", "content-length"}}
                result = httpx.Response(streamed.status_code, headers=decoded_headers,
                                        content=b"".join(chunks))
        except httpx.TransportError:
            error = SubmissionOutcomeUnknown if ambiguous else TransportError
            raise error(f"{service} {method} request failed"
                        + ("; server outcome unknown; inspect remote state before retrying" if ambiguous else "")) from None
        except (ValueError, TypeError):
            raise InvalidRequestError("Request cannot be serialized as the checked transport DTO") from None
        return self._response(result, service, method, route, response=response, ambiguous=ambiguous)

    @contextmanager
    def stream(self, service, route, *, media_type, scope=None, service_id=None, params=None):
        """Origin-bound GET stream; errors never buffer or echo binary response bodies."""
        endpoint = self.endpoint(service)
        if not route.startswith("/") or ".." in route or route.startswith("//"):
            raise InvalidRequestError("Route must be a service-relative absolute path")
        headers = {"Accept": media_type, "Accept-Encoding": "identity"}
        credential = self._credential(service, endpoint)
        if credential:
            headers["Authorization"] = credential
            if key := self.local_service_keys.get(endpoint.url):
                headers["server-key"] = key
        if scope:
            headers["klab-scope"] = scope
        if service_id:
            headers["klab-service"] = service_id
        try:
            with self._http.stream("GET", endpoint.url.rstrip("/") + route, headers=headers,
                                   timeout=self.timeout, params=params) as response:
                if not 200 <= response.status_code < 300:
                    error = {400: InvalidRequestError, 401: AuthenticationError,
                        403: AuthorizationError, 404: MissingAssetError,
                        422: InvalidRequestError}.get(response.status_code, ServerError)
                    raise error(f"{service} export HTTP {response.status_code}")
                yield response
        except httpx.TransportError:
            raise TransportError(f"{service} export transport failed; no file was published") from None
        except httpx.StreamError:
            raise ProtocolError("Export response was not an unread stream") from None

    def close(self):
        self._http.close()
