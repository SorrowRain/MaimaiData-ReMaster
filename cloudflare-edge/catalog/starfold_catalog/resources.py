"""Resolve known image identities and change only packs with new content."""

from __future__ import annotations

import json
import logging
import re
import time
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from . import feeds, media
from .objects import ObjectStore, as_json, check, object_name
from .projections import decimal_id, integer
from .storage import Storage

log = logging.getLogger(__name__)
OVERSEAS_KEY = re.compile(r"[a-f0-9]{64}\.png")
NUMERIC_KEY = re.compile(r"0|[1-9][0-9]{0,9}")
SOURCES = {"jacket": ("songs", "songs-all", "music"), "overseas": ("zetaraku",),
           "icon": ("icon",), "plate": ("plate",), "frame": ("frame",)}
KINDS_WITH_FEED = tuple(SOURCES)
MINIMUMS = {"chara": 1195, "frame": 443, "icon": 1293, "jacket": 1493, "overseas": 1785,
            "partner": 28, "partner-result": 28, "plate": 464, "rights": 307}
IMAGE_BUDGET = 80


def check_coverage(refs: dict) -> None:
    for kind, minimum in MINIMUMS.items():
        ref = refs.get(kind)
        if not isinstance(ref, dict) or type(ref.get("count")) is not int or ref["count"] < minimum:
            raise ValueError(f"Insufficient resource coverage for {kind}: need at least {minimum}")


def feed_identities(data: dict) -> dict[str, set[str]]:
    """Use the same identity rules for a partial collection and a complete snapshot."""
    result = {}
    for kind, sources in SOURCES.items():
        if data.keys().isdisjoint(sources):
            continue
        keys = set()
        for key in sources:
            if key not in data:
                continue
            rows = data[key] if key == "music" else data[key][feeds.FEEDS[key].rows]
            for row in rows:
                if kind == "overseas":
                    keys.add(row["imageName"])
                elif kind == "jacket":
                    n = decimal_id(row["id"], "music.id") if key == "music" else integer(row["id"], key + ".id")
                    keys.add(str(n % 10000 or n))
                else:
                    keys.add(str(integer(row["id"], key + ".id", 0)))
        pattern = OVERSEAS_KEY if kind == "overseas" else NUMERIC_KEY
        if not keys or not all(isinstance(k, str) and pattern.fullmatch(k) for k in keys):
            raise ValueError(f"Unexpected {kind} image identity")
        result[kind] = keys
    return result


def identities(data: dict) -> dict[str, set[str]]:
    if any(key not in data for sources in SOURCES.values() for key in sources):
        raise ValueError("Incomplete image source data")
    return feed_identities(data)


def _candidates(kind: str, identity: str) -> list[str]:
    if kind == "overseas" and OVERSEAS_KEY.fullmatch(identity):
        return [feeds.ZETA + "img/cover/" + identity]
    if kind not in KINDS_WITH_FEED or kind == "overseas" or not NUMERIC_KEY.fullmatch(identity):
        raise ValueError("Unsupported resource")
    urls = [f"https://assets2.lxns.net/maimai/{kind}/{identity}.png"]
    if kind == "jacket":
        urls.append(f"https://www.diving-fish.com/covers/{int(identity):05d}.png")
    return urls


def remote_image(kind: str, identity: str, store: ObjectStore) -> dict:
    for url in _candidates(kind, identity):
        # A conservative cadence for new artwork only. A rate limit stops the batch.
        time.sleep(2 if kind != "overseas" else 0.5)
        try:
            data, _ = feeds.download(url, 8 * 1024 * 1024)
            return media.encode(kind, data, store, resource_id=identity)
        except feeds.DownloadError as exc:
            if exc.status != 404:
                raise
    raise ValueError(f"No artwork available for {kind}/{identity}")


def import_supplements(root: Path, expected: dict[str, set[str]], store: ObjectStore) -> dict:
    """Import a bounded set of known identities. Never derive remote keys from local paths."""
    folders = {}
    for kind, keys in expected.items():
        folder = root / kind
        if not folder.exists():
            continue
        if root.is_symlink() or folder.is_symlink() or not folder.is_dir():
            raise ValueError("Unsafe artwork source")

        def load(key):
            file = folder / (key if kind == "overseas" else key + ".png")
            if not file.exists():
                return None
            if file.is_symlink() or not file.is_file() or file.stat().st_size > 8 * 1024**2:
                raise ValueError("Unsafe artwork input")
            return media.encode(kind, file.read_bytes(), store, resource_id=key)

        with ThreadPoolExecutor(4) as pool:
            ids = sorted(keys)
            folders[kind] = {k: v for k, v in zip(ids, pool.map(load, ids), strict=True) if v}
    return folders


def _checked_index(kind: str, ref: dict, raw: bytes) -> dict:
    index = json.loads(check(raw, ref))
    if (type(index["schemaVersion"]) is not int or index["schemaVersion"] != 1 or index["kind"] != kind
            or not isinstance(index["items"], dict) or not index["items"]):
        raise ValueError("Invalid release index")
    if len(index["items"]) != ref["count"]:
        raise ValueError(f"Invalid {kind} coverage")
    pack = index["pack"]
    object_name(pack)
    if pack["ext"] != "zip" or pack["bytes"] > 64 * 1024**2:
        raise ValueError("Invalid pack")
    keys = OVERSEAS_KEY if kind == "overseas" else NUMERIC_KEY
    for key, item in index["items"].items():
        thumb, original = item["thumb"], item["original"]
        if (not keys.fullmatch(key) or thumb["ext"] != "webp" or original["ext"] not in {"png", "jpg", "webp"}
                or type(item["offset"]) is not int or not 0 <= item["offset"] <= pack["bytes"] - thumb["bytes"]):
            raise ValueError("Invalid resource index entry")
        for image in (thumb, original):
            object_name(image)
            if image["bytes"] > 12 * 1024**2 or not all(
                type(image[axis]) is int and 1 <= image[axis] <= 4096 for axis in ("width", "height")
            ):
                raise ValueError("Invalid image dimensions")
    return index


def references(indexes: dict):
    for index in indexes.values():
        yield index["pack"]
        for item in index["items"].values():
            yield item["original"]
            yield item["thumb"]


def load_indexes(r2: Storage, refs: dict) -> dict:
    def read(kind: str):
        return kind, _checked_index(kind, refs[kind], r2.read_object(refs[kind]))

    with ThreadPoolExecutor(4) as pool:
        return dict(pool.map(read, refs))


def _fill_from_pack(previous: dict, store: ObjectStore, r2: Storage) -> None:
    """One verified fetch replaces thousands of small R2 reads on a new runner."""
    blob = r2.read_object(previous["pack"])
    for item in previous["items"].values():
        offset, thumb = item["offset"], item["thumb"]
        store.put(check(blob[offset:offset + thumb["bytes"]], thumb), "webp")


def build(store: ObjectStore, r2: Storage, datasets: dict, previous: dict, additions: dict,
          *, budget: int = IMAGE_BUDGET, refresh: tuple[str, str] | None = None,
          offline: bool = False) -> tuple[dict, dict]:
    """Reuse old indexes and preserve supplemental entries. Only the selected ID can be force-refetched."""
    indexes = load_indexes(r2, previous)
    items = {kind: dict(index["items"]) for kind, index in indexes.items()}
    expected = identities(datasets)
    for kind, updates in additions.items():
        if offline and any(key not in expected.get(kind, ()) or
                           (key in items.get(kind, {}) and (kind, key) != refresh) for key in updates):
            raise ValueError("Prepared artwork outside the requested changes")
        items.setdefault(kind, {}).update(updates)
    missing = [(k, key) for k, keys in expected.items() for key in sorted(keys - items.get(k, {}).keys())]
    if refresh:
        kind, key = refresh
        if key not in expected.get(kind, set()):
            raise ValueError("Requested artwork is not in an upstream catalog")
        if offline and key not in additions.get(kind, {}):
            raise ValueError("Requested refresh was not prepared")
        if not offline and refresh not in missing:
            missing.append(refresh)
    if offline and missing:
        raise ValueError(f"Offline publication has {len(missing)} unresolved images")
    if len(missing) > budget:
        raise ValueError(f"{len(missing)} missing images. Use an offline import to seed the catalog first")
    for kind, key in missing:
        items.setdefault(kind, {})[key] = remote_image(kind, key, store)
    refs = dict(previous)
    for kind, group in sorted(items.items()):
        old = indexes.get(kind)
        if old and old["items"].keys() == group.keys() and all(
            all(row[v] == old["items"][key][v] for v in ("original", "thumb")) for key, row in group.items()
        ):
            continue
        if not group:
            continue
        # A successful HTTP placeholder for every new song is not a valid catalog.
        if kind in ("jacket", "overseas") and max(Counter(r["original"]["sha256"] for r in group.values()).values()) > 8:
            raise ValueError(f"Excessive duplicate covers: {kind}")
        if old:
            _fill_from_pack(old, store, r2)
        index = media.build_index(kind, group, store)
        blob = store.read(index["pack"])
        for row in index["items"].values():
            offset = row["offset"]
            check(blob[offset:offset + row["thumb"]["bytes"]], row["thumb"])
        raw = as_json(index)
        ref = {**store.put(raw, "json"), "count": len(group)}
        refs[kind] = ref
        indexes[kind] = _checked_index(kind, ref, raw)
        log.info("Built %s: %d images, %d bytes in pack", kind, len(group), len(blob))
    if not all(keys <= indexes[k]["items"].keys() for k, keys in expected.items()):
        raise ValueError("Unresolved image identities")
    check_coverage(refs)
    return refs, indexes
