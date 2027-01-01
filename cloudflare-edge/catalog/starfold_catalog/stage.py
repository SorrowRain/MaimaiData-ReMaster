"""Prepare artwork without secrets, then admit only the verified delta offline."""

from __future__ import annotations

import hashlib
import json
import os
import stat
import time
from collections.abc import Iterable
from pathlib import Path

from . import checks, feeds, media, release, resources, snapshot
from .objects import ObjectStore, as_json, atomic_write, check, object_name


def _read(path: Path, limit: int) -> bytes:
    info = path.lstat()
    if (not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or not 0 < info.st_size <= limit):
        raise ValueError("Unsafe or oversized staging file")
    with path.open("rb") as stream:
        data = stream.read(limit + 1)
    if len(data) != info.st_size:
        raise ValueError("Staging file size changed")
    return data


def _check_directory(directory: Path) -> None:
    if not stat.S_ISDIR(directory.lstat().st_mode):
        raise ValueError("Expected a staging directory without links")


def _collected(incoming: Path) -> dict:
    _check_directory(incoming)
    status = json.loads(_read(incoming / "fetch-status.json", 16 * 1024))
    if (not isinstance(status, dict) or not status or not status.keys() <= feeds.FEEDS.keys()
            or not all(type(v) is bool for v in status.values())):
        raise ValueError("Invalid fetch result")
    frozen = snapshot.frozen_sources(k for k, ok in status.items() if not ok)
    data = {}
    for sources in resources.SOURCES.values():
        for key in sources:
            if status.get(key) and key not in frozen:
                raw = _read(incoming / f"{key}.json", feeds.FEED_LIMIT)
                data[key] = feeds.parse(key, raw)
                feeds.validate(key, data[key])
    return data


def _base(previous: dict) -> str:
    return hashlib.sha256(as_json(previous)).hexdigest()


def prepare(public, work: Path, incoming: Path | None, refresh: tuple[str, str] | None) -> None:
    """Read signed Edge metadata only for the kinds due in this run."""
    if not incoming and not refresh:
        raise ValueError("Missing image source or refresh request")
    work.mkdir(parents=True, exist_ok=True)
    _check_directory(work)
    marker = work / "prepared.json"
    marker.unlink(missing_ok=True)
    store = ObjectStore(work / "public")
    _check_directory(store.directory)
    raw, _ = feeds.download(release.ROOT + "manifest.json", release.MAX_MANIFEST)
    body = release.verify(raw, public)
    version, payload = body["configVersion"], body["payload"]
    now = time.time()
    # A manual recovery may read an expired archive. At publication its
    # resource graph still has to match the authoritative current R2 head.
    manual = refresh is not None or os.getenv("GITHUB_EVENT_NAME") == "workflow_dispatch"
    if now < version or (now >= version + release.VALID_FOR and not manual):
        raise ValueError("Release outside validity period")
    previous = payload["resources"]
    resources.check_coverage(previous)
    collected = _collected(incoming) if incoming else {}
    expected = resources.feed_identities(collected)
    if refresh is not None:
        kind, key = refresh
        if kind not in resources.SOURCES:
            raise ValueError("Unsupported refresh kind")
        # No new feed is needed for a manual refresh. Confirm membership
        # using the signed public projection, never an input-supplied URL.
        for source in resources.SOURCES[kind]:
            if key in expected.get(kind, set()):
                break
            if source not in collected:
                ref = payload["datasets"][source]
                data = feeds.parse(source, checks.fetch_object(ref, base=payload["objectBase"]))
                if feeds.validate(source, data) != ref["count"]:
                    raise ValueError("Invalid release dataset count")
                if key in resources.feed_identities({source: data})[kind]:
                    expected.setdefault(kind, set()).add(key)
        if key not in expected.get(kind, set()):
            raise ValueError("Refresh target missing from source data")

    pending = []
    for kind, keys in sorted(expected.items()):
        ref = previous[kind]
        raw = checks.fetch_object(ref, base=payload["objectBase"])
        old = resources._checked_index(kind, ref, raw)
        missing = keys - old["items"].keys()
        if refresh and refresh[0] == kind:
            missing.add(refresh[1])
        if missing:
            # Keep the signed index bytes for an independent membership
            # check in load(). A list of purported missing IDs is untrusted.
            store.put(raw, "json")
            pending.extend((kind, key) for key in sorted(missing))
    if len(pending) > resources.IMAGE_BUDGET:
        raise ValueError("Too many new images to prepare")
    additions = {}
    for kind, key in pending:
        additions.setdefault(kind, {})[key] = resources.remote_image(kind, key, store)
    atomic_write(marker, as_json({"schemaVersion": 1, "base": _base(previous),
                                  "refresh": refresh, "additions": additions}))


def _image_size(ext: str, raw: bytes) -> tuple[int, int]:
    """Read only fixed header fields. No pixel decoder runs during publication."""
    if (ext == "png" and raw.startswith(b"\x89PNG\r\n\x1a\n\0\0\0\rIHDR")
            and raw.endswith(b"\0\0\0\0IEND\xaeB\x60\x82")):
        return int.from_bytes(raw[16:20]), int.from_bytes(raw[20:24])
    if (ext == "webp" and len(raw) >= 30 and raw[:4] == b"RIFF" and raw[8:12] == b"WEBP"
            and int.from_bytes(raw[4:8], "little") == len(raw) - 8):
        codec = raw[12:16]
        if codec == b"VP8X" and not raw[20] & 2:
            return 1 + int.from_bytes(raw[24:27], "little"), 1 + int.from_bytes(raw[27:30], "little")
        if codec == b"VP8 " and raw[23:26] == b"\x9d\x01\x2a":
            return int.from_bytes(raw[26:28], "little") & 16383, int.from_bytes(raw[28:30], "little") & 16383
        if codec == b"VP8L" and raw[20] == 47:
            bits = int.from_bytes(raw[21:25], "little")
            return 1 + (bits & 16383), 1 + ((bits >> 14) & 16383)
    if ext == "jpg" and raw.startswith(b"\xff\xd8") and raw.endswith(b"\xff\xd9"):
        pos = 2
        while pos + 9 <= len(raw) and raw[pos] == 255:
            if raw[pos + 1] == 255:
                pos += 1
                continue
            length = int.from_bytes(raw[pos + 2:pos + 4])
            if length < 2 or pos + 2 + length > len(raw) or raw[pos + 1] == 0xDA:
                break
            if raw[pos + 1] in (0xC0, 0xC1, 0xC2) and length >= 8:
                return int.from_bytes(raw[pos + 7:pos + 9]), int.from_bytes(raw[pos + 5:pos + 7])
            pos += 2 + length
    raise ValueError("Invalid prepared image header")


def _check_item(store: ObjectStore, kind: str, item: dict) -> None:
    if not isinstance(item, dict) or item.keys() != {"original", "thumb"}:
        raise ValueError("Invalid prepared image pair")
    for variant, ref in item.items():
        if not isinstance(ref, dict) or ref.keys() != {"sha256", "bytes", "ext", "width", "height"}:
            raise ValueError("Invalid prepared image fields")
        name = object_name(ref)
        width, height = ref["width"], ref["height"]
        limit = media._MAX_SIDE[kind] if variant == "thumb" else 4096
        if (ref["ext"] not in {"png", "jpg", "webp"} or ref["bytes"] > media._MAX_BYTES
                or type(width) is not int or type(height) is not int
                or not 1 <= min(width, height) <= max(width, height) <= limit
                or width * height > media._MAX_PIXELS
                or (variant == "thumb" and ref["ext"] != "webp")):
            raise ValueError("Invalid prepared image metadata")
        data = check(_read(store.directory / name, ref["bytes"]), ref)
        if _image_size(ref["ext"], data) != (width, height):
            raise ValueError("Prepared image dimensions disagree")
    original, thumb = item["original"], item["thumb"]
    low, high = sorted((original["width"], original["height"]))
    if high > low * (2 if kind in media._COVERS else 16):
        raise ValueError("Invalid prepared image aspect ratio")
    side = media._MAX_SIDE[kind]
    if kind in media._COVERS:
        if not thumb["width"] == thumb["height"] == min(side, low):
            raise ValueError("Invalid prepared cover size")
    else:
        small, large = sorted((thumb["width"], thumb["height"]))
        if large != min(high, side) or abs(small * high - large * low) >= high:
            raise ValueError("Invalid prepared thumbnail size")


def load(store: ObjectStore, datasets: dict, previous: dict, refresh: tuple[str, str] | None,
         *, failures: Iterable[str] = ()) -> dict:
    """Trust the publisher's source snapshot and prior refs, not the staging process."""
    _check_directory(store.directory.parent)
    _check_directory(store.directory)
    raw = _read(store.directory.parent / "prepared.json", 128 * 1024)
    doc = json.loads(raw)
    if (not isinstance(doc, dict) or doc.keys() != {"schemaVersion", "base", "refresh", "additions"}
            or as_json(doc) != raw or type(doc["schemaVersion"]) is not int or doc["schemaVersion"] != 1
            or doc["base"] != _base(previous) or doc["refresh"] != (list(refresh) if refresh else None)
            or not isinstance(doc["additions"], dict)):
        raise ValueError("Invalid or stale prepared artwork")
    resources.check_coverage(previous)
    expected = resources.identities(datasets)
    frozen = snapshot.frozen_sources(failures)
    additions = {}
    remaining = resources.IMAGE_BUDGET
    for kind, updates in doc["additions"].items():
        if kind not in expected or not isinstance(updates, dict) or not updates or len(updates) > remaining:
            raise ValueError("Unexpected prepared image targets")
        remaining -= len(updates)
        ref = previous[kind]
        index = resources._checked_index(kind, ref, _read(store.path(ref), ref["bytes"]))
        # The publisher may have frozen a feed after staging succeeded. Other
        # feeds sharing this index (e.g. songs-all) can still need new keys.
        degraded = refresh is None and not frozen.isdisjoint(resources.SOURCES[kind])
        pattern = resources.OVERSEAS_KEY if kind == "overseas" else resources.NUMERIC_KEY
        for key, item in updates.items():
            if key in index["items"] and (kind, key) != refresh:
                raise ValueError("Cannot replace existing artwork without a matching refresh")
            if key not in expected[kind]:
                if degraded and pattern.fullmatch(key):
                    continue
                raise ValueError("Unexpected prepared image targets")
            _check_item(store, kind, item)
            additions.setdefault(kind, {})[key] = item
    if refresh and refresh[1] not in additions.get(refresh[0], {}):
        raise ValueError("Missing prepared refresh")
    return additions
