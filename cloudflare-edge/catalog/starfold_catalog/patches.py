"""Optional, single-hop updates between two immutable public JSON files.

The client only needs bounded byte copies and literal appends. All normalization
stays in the publisher. Neither JSON parsing nor re-encoding by a phone may
change which bytes are signed or stored in the object cache.
"""

from __future__ import annotations

from base64 import b64decode, b64encode
from bisect import bisect_left
from collections import defaultdict
import gzip
import hashlib
import json

from .objects import as_json, check, object_name

KEYS = frozenset({"songs", "aliases", "plate", "zetaraku", "dxrating"})
MAX_DATA = 32 * 1024 * 1024
MAX_PATCH = 128 * 1024
MAX_OPS = 64
MIN_SAVING = 16 * 1024
MAX_PARTS = 65536
_SEPARATOR = b"},{"


def _size(ref: dict) -> int:
    if not isinstance(ref, dict) or ref.get("ext") != "json":
        raise ValueError("Expected JSON object")
    object_name(ref)
    if ref["bytes"] > MAX_DATA:
        raise ValueError("Oversized JSON object")
    return ref["bytes"]


def validate(hints: dict, datasets: dict) -> None:
    """Validate the entire optional manifest field, including target bindings."""
    if not isinstance(hints, dict) or not hints.keys() <= KEYS & datasets.keys():
        raise ValueError("Unknown catalog patch target")
    for key, hint in hints.items():
        if (not isinstance(hint, dict) or hint.keys() != {"schemaVersion", "base", "targetSha256", "patch"}
                or type(hint["schemaVersion"]) is not int or hint["schemaVersion"] != 1):
            raise ValueError("Invalid patch descriptor")
        base, patch, target = hint["base"], hint["patch"], datasets[key]
        for ref in (base, patch):
            _size(ref)
            if ref.keys() != {"sha256", "bytes", "ext"}:
                raise ValueError("Invalid patch object fields")
        if (patch["bytes"] >= _size(target) or patch["bytes"] > MAX_PATCH
                or hint["targetSha256"] != target["sha256"]
                or len({ref["sha256"] for ref in (base, patch, target)}) != 3):
            raise ValueError("Invalid patch binding")


def apply(base: bytes, patch: bytes, target: dict) -> bytes:
    """Read only the caller's checked base bytes, never a URL or a file path."""
    size = _size(target)
    if not 0 < len(base) <= MAX_DATA or not 0 < len(patch) <= min(MAX_PATCH, size - 1):
        raise ValueError("Invalid patch inputs")
    try:
        doc = json.loads(patch)
        if as_json(doc) != patch:
            raise ValueError("Noncanonical patch")
    except (RecursionError, UnicodeError) as exc:
        raise ValueError("Malformed patch") from exc
    if (not isinstance(doc, dict) or doc.keys() != {"schemaVersion", "ops"}
            or type(doc["schemaVersion"]) is not int or doc["schemaVersion"] != 1
            or not isinstance(doc["ops"], list) or not 1 <= len(doc["ops"]) <= MAX_OPS):
        raise ValueError("Invalid patch program")
    end, result = 0, bytearray()
    for op in doc["ops"]:
        if not isinstance(op, dict):
            raise ValueError("Invalid patch operation")
        remaining = size - len(result)
        if op.keys() == {"start", "length"}:
            start, length = op["start"], op["length"]
            if (type(start) is not int or type(length) is not int or start < end
                    or not 0 < length <= min(len(base) - start, remaining)):
                raise ValueError("Out-of-range patch copy")
            end = start + length
            result.extend(memoryview(base)[start:end])
        elif op.keys() == {"data"} and isinstance(op["data"], str):
            data = b64decode(op["data"], validate=True)
            if not 0 < len(data) <= remaining or b64encode(data).decode("ascii") != op["data"]:
                raise ValueError("Invalid patch literal")
            result.extend(data)
        else:
            raise ValueError("Unknown patch operation")
    if not end:
        raise ValueError("Patch must reuse base bytes")
    return check(bytes(result), target)


def _records(raw: bytes):
    # Consecutive objects in the canonical arrays are stable anchors even when
    # an insertion moves every subsequent byte. Splitting inside a quoted
    # string is harmless because this is strictly a byte-level comparison.
    start = 0
    while (at := raw.find(_SEPARATOR, start)) != -1:
        yield raw[start:at + 2]
        start = at + 2
    yield raw[start:]


def _program(base: bytes, target: bytes) -> bytes | None:
    if max(base.count(_SEPARATOR), target.count(_SEPARATOR)) >= MAX_PARTS:
        return None
    positions = defaultdict(list)
    cursor = 0
    for record in _records(base):
        positions[record].append(cursor)
        cursor += len(record)

    # Each lookup moves forward only. Repeated rows never trigger a quadratic
    # diff. A suboptimal match simply causes a normal full-file update.
    ops, literal, end, added = [], bytearray(), 0, 0
    for record in _records(target):
        offsets = positions.get(record, ())
        pos = bisect_left(offsets, end)
        if pos == len(offsets):
            added += len(record)
            if added > MAX_PATCH * 3 // 4:
                return None
            literal.extend(record)
            continue
        if literal:
            ops.append({"data": b64encode(literal).decode("ascii")})
            literal.clear()
        start = offsets[pos]
        if start == end and ops and "length" in ops[-1]:
            ops[-1]["length"] += len(record)
        else:
            ops.append({"start": start, "length": len(record)})
        if len(ops) > MAX_OPS:
            return None
        end = start + len(record)
    if literal:
        ops.append({"data": b64encode(literal).decode("ascii")})
    if end == 0 or len(ops) > MAX_OPS:
        return None
    return as_json({"schemaVersion": 1, "ops": ops})


def create(base: bytes, target: bytes) -> bytes | None:
    """Prefer full CDN objects unless compression still leaves a clear gain."""
    if (base == target or not 0 < len(base) <= MAX_DATA
            or not MIN_SAVING <= len(target) <= MAX_DATA):
        return None
    patch = _program(base, target)
    if not patch or len(patch) > min(MAX_PATCH, len(target) // 2, len(target) - MIN_SAVING):
        return None
    small = len(gzip.compress(patch, compresslevel=6, mtime=0))
    full = len(gzip.compress(target, compresslevel=6, mtime=0))
    if small * 2 > full or full - small < MIN_SAVING:
        return None
    ref = {"sha256": hashlib.sha256(target).hexdigest(), "bytes": len(target), "ext": "json"}
    apply(base, patch, ref)
    return patch
