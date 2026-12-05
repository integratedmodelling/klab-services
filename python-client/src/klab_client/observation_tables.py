"""Committed native ObservationTableResult v1 snapshots returned by Runtime."""
from __future__ import annotations

from dataclasses import dataclass
from math import isfinite

from .errors import InvalidRequestError, ProtocolError
from .scan_slices import ScanSlice

TABLE_RESULT_BYTES = 8 * 1024 * 1024


@dataclass(frozen=True)
class TableSlice(ScanSlice):
    untimed: bool = False

    def to_wire(self):
        return {**super().to_wire(), "untimed": self.untimed}


@dataclass(frozen=True)
class TableInput:
    aliases: tuple[str, ...]
    observable: str
    observation_id: int
    revision: str
    slice: TableSlice
    geometry: str


@dataclass(frozen=True)
class TableHeader:
    key: str
    title: str
    subtitle: str
    total: bool
    span: int
    children: tuple[TableHeader, ...]


@dataclass(frozen=True)
class TableScalar:
    status: str
    unit: str
    value: int | float | None
    eligible: int
    valid: int


@dataclass(frozen=True)
class TableCell:
    row: int
    column: int
    field: str
    scalar: TableScalar | None
    table: TableView | None


@dataclass(frozen=True)
class TableView:
    title: str
    subtitle: str
    rows: tuple[TableHeader, ...]
    columns: tuple[TableHeader, ...]
    cells: tuple[TableCell, ...]


def _require(condition, field):
    if not condition:
        raise ProtocolError(f"Invalid native observation table {field}")


def _get(obj, key, kind):
    _require(isinstance(obj, dict) and type(obj.get(key)) is kind, key)
    value = obj[key]
    if kind is int:
        _require(-(2**63) <= value < 2**63, key)
    return value


def _slice(obj):
    untimed = obj.get("untimed", False)
    _require(type(untimed) is bool, "untimed")
    try:
        result = TableSlice(_get(obj, "type", str), _get(obj, "key", str), _get(obj, "start", int),
                            _get(obj, "end", int), untimed)
    except InvalidRequestError as exc:
        raise ProtocolError("Invalid native observation table slice") from exc
    _require(not untimed or (result.type == "INPUT_CHANGE" and result.start == result.end == 0), "untimed")
    return result


def _input(obj):
    aliases = _get(obj, "aliases", list)
    oid = _get(obj, "observationId", int)
    _require(aliases and all(isinstance(a, str) for a in aliases) and oid > 0, "input")
    return TableInput(tuple(aliases), _get(obj, "observable", str), oid, _get(obj, "revision", str),
                      _slice(_get(obj, "slice", dict)), _get(obj, "geometry", str))


def _header(obj):
    children = tuple(_header(h) for h in _get(obj, "children", list))
    span = _get(obj, "span", int)
    _require(span == (sum(h.span for h in children) if children else 1), "header span")
    return TableHeader(_get(obj, "key", str), _get(obj, "title", str), _get(obj, "subtitle", str),
                       _get(obj, "total", bool), span, children)


def _scalar(obj):
    status = _get(obj, "status", str)
    integer, real = obj.get("integerValue"), obj.get("realValue")
    _require(status in {"VALUE", "EMPTY", "NO_DATA", "UNDEFINED"}
             and (int(integer is not None) + int(real is not None)) == int(status == "VALUE"), "scalar")
    value = None
    if integer is not None:
        value = _get(obj, "integerValue", int)
    if real is not None:
        _require(type(real) in (float, int) and abs(real) <= 1.7976931348623157e308 and isfinite(real), "realValue")
        value = float(real)
    eligible, valid = _get(obj, "eligible", int), _get(obj, "valid", int)
    _require(0 <= valid <= eligible, "scalar coverage")
    return TableScalar(status, _get(obj, "unit", str), value, eligible, valid)


def _view(obj):
    rows = tuple(_header(h) for h in _get(obj, "rows", list))
    columns = tuple(_header(h) for h in _get(obj, "columns", list))
    width = sum(h.span for h in columns)
    raw_cells = _get(obj, "cells", list)
    _require(sum(h.span for h in rows) * width == len(raw_cells), "rectangle")
    cells = []
    for index, cell in enumerate(raw_cells):
        row, col = _get(cell, "row", int), _get(cell, "column", int)
        _require((row, col) == divmod(index, width), "coordinates")
        nested, scalar = cell.get("table"), cell.get("scalar")
        _require((nested is None) != (scalar is None), "cell")
        cells.append(TableCell(row, col, _get(cell, "field", str), _scalar(scalar) if scalar is not None else None,
                               _view(nested) if nested is not None else None))
    return TableView(_get(obj, "title", str), _get(obj, "subtitle", str), rows, columns, tuple(cells))


@dataclass(frozen=True)
class ObservationTableResult:
    version: int
    definition: str
    context_id: str
    source_id: int
    source_revision: str
    slice: TableSlice
    locations: int
    valid_locations: int
    root: TableView
    inputs: tuple[TableInput, ...]
    plan_id: int
    definition_revision: str | None

    @classmethod
    def from_wire(cls, obj, context_id):
        _require(_get(obj, "version", int) == 1 and _get(obj, "contextId", str) == context_id, "version/context")
        source_id = _get(obj, "sourceId", int)
        locations, valid = _get(obj, "locations", int), _get(obj, "validLocations", int)
        _require(source_id > 0 and 0 <= valid <= locations, "source/coverage")
        inputs = () if obj.get("inputs") is None else tuple(_input(i) for i in _get(obj, "inputs", list))
        plan = _get(obj, "planId", int) if "planId" in obj else 0
        revision = obj.get("definitionRevision")
        _require(revision is None or isinstance(revision, str), "definitionRevision")
        _require(plan >= 0 and (not plan or (inputs and revision is not None)), "plan evidence")
        try:
            view = _view(_get(obj, "root", dict))
        except RecursionError as exc:
            raise ProtocolError("Native table nesting exceeds decoder capacity") from exc
        return cls(1, _get(obj, "definition", str), context_id, source_id, _get(obj, "sourceRevision", str),
                   _slice(_get(obj, "slice", dict)), locations, valid, view, inputs, plan, revision)
