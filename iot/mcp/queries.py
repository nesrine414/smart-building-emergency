"""Read-only, bounded queries for the Smart Building MCP server."""

from __future__ import annotations

import re
from collections.abc import Iterable, Mapping
from typing import Any


_BUILDING_ID = re.compile(r"^building-[1-9][0-9]*$")
_ROOM_ID = re.compile(r"^[0-9]{1,5}$")
_READING_FIELDS = (
    "buildingId",
    "roomId",
    "type",
    "value",
    "unit",
    "sensorId",
    "timestamp",
    "edgeId",
)
_INCIDENT_FIELDS = (
    "buildingId",
    "roomId",
    "sensorId",
    "type",
    "severity",
    "status",
    "description",
    "occupied",
    "timestamp",
    "updatedAt",
    "affectedRoomIds",
    "recommendation",
    "detectedAt",
    "reportedDescription",
    "reportedAt",
    "detectionDescription",
)


class QueryInputError(ValueError):
    """Raised when a requested building or room is outside the server contract."""


def parse_allowed_buildings(raw: str) -> frozenset[str]:
    """Parse an explicit, non-wildcard allowlist of canonical building IDs."""
    buildings = frozenset(part.strip() for part in raw.split(",") if part.strip())
    if not buildings or any(not _BUILDING_ID.fullmatch(item) for item in buildings):
        raise ValueError("MCP_ALLOWED_BUILDINGS must list canonical IDs such as building-1")
    return buildings


def _building_id(value: str, allowed_buildings: frozenset[str]) -> str:
    if not isinstance(value, str) or not _BUILDING_ID.fullmatch(value):
        raise QueryInputError("building_id must use the canonical building-N format")
    if value not in allowed_buildings:
        raise QueryInputError("building_id is not enabled on this MCP server")
    return value


def _room_id(value: str) -> str:
    # Accept the legacy prompt spelling, but always query the canonical MongoDB roomId.
    if isinstance(value, str) and value.startswith("room-"):
        value = value[5:]
    if not isinstance(value, str) or not _ROOM_ID.fullmatch(value):
        raise QueryInputError("room_id must be a numeric room ID such as 101")
    return value


def _limit(value: int, default: int = 20) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        return default
    return max(1, min(value, 50))


def _projection(fields: Iterable[str]) -> dict[str, int]:
    return {**{field: 1 for field in fields}, "_id": 0}


def _safe_text(value: Any, max_length: int = 1200) -> Any:
    """Bound free text from incident documents before returning it to an LLM."""
    if isinstance(value, str):
        return value[:max_length]
    return value


def _shape(document: Mapping[str, Any], fields: Iterable[str]) -> dict[str, Any]:
    result: dict[str, Any] = {}
    for field in fields:
        if field not in document:
            continue
        value = document[field]
        if field in {"description", "recommendation", "reportedDescription", "detectionDescription"}:
            value = _safe_text(value)
        elif field == "affectedRoomIds" and isinstance(value, list):
            value = [str(item)[:64] for item in value[:50]]
        result[field] = value
    return result


def latest_readings(
    database: Any,
    allowed_buildings: frozenset[str],
    room_id: str,
    building_id: str = "building-1",
    limit: int = 20,
) -> dict[str, Any]:
    """Return the newest bounded set of readings for one canonical room."""
    building = _building_id(building_id, allowed_buildings)
    room = _room_id(room_id)
    maximum = _limit(limit)
    cursor = (
        database["readings"]
        .find(
            {"buildingId": building, "roomId": room},
            _projection(_READING_FIELDS),
        )
        .sort("timestamp", -1)
        .limit(maximum)
    )
    readings = [_shape(document, _READING_FIELDS) for document in cursor]
    return {"buildingId": building, "roomId": room, "count": len(readings), "readings": readings}


def active_incidents(
    database: Any,
    allowed_buildings: frozenset[str],
    building_id: str = "building-1",
    limit: int = 20,
) -> dict[str, Any]:
    """Return OPEN and ACKNOWLEDGED incidents for one allowlisted building."""
    building = _building_id(building_id, allowed_buildings)
    maximum = _limit(limit)
    cursor = (
        database["incidents"]
        .find(
            {"buildingId": building, "status": {"$in": ["OPEN", "ACKNOWLEDGED"]}},
            _projection(_INCIDENT_FIELDS),
        )
        .sort("timestamp", -1)
        .limit(maximum)
    )
    incidents = [_shape(document, _INCIDENT_FIELDS) for document in cursor]
    return {"buildingId": building, "count": len(incidents), "incidents": incidents}


def latest_ml_risk_score(
    database: Any,
    allowed_buildings: frozenset[str],
    room_id: str,
    building_id: str = "building-1",
) -> dict[str, Any]:
    """Return the latest stored RISK reading without inventing a risk category."""
    building = _building_id(building_id, allowed_buildings)
    room = _room_id(room_id)
    document = (
        database["readings"]
        .find(
            {"buildingId": building, "roomId": room, "type": "RISK"},
            _projection(_READING_FIELDS),
        )
        .sort("timestamp", -1)
        .limit(1)
    )
    reading = next(iter(document), None)
    return {
        "buildingId": building,
        "roomId": room,
        "found": reading is not None,
        "reading": _shape(reading, _READING_FIELDS) if reading is not None else None,
        "level": None,
        "explanation": None,
    }
