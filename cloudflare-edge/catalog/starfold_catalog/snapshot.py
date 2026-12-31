"""Collect untrusted public inputs separately from the credentialed publishing step."""

from __future__ import annotations

import gzip
import hashlib
import json
import logging
import time
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from io import BytesIO
from pathlib import Path

import requests

from . import feeds
from .objects import atomic_write, as_json, check
from .storage import PRIVATE, Storage

log = logging.getLogger(__name__)


def _download_one(key: str, directory: Path) -> bool:
    feed = feeds.FEEDS[key]
    try:
        data, _ = feeds.download(feed.url, feeds.FEED_LIMIT)
        count = feeds.validate(key, feeds.parse(key, data))
        atomic_write(directory / f"{key}.json", data)
        log.info("Fetched %s (%d rows)", key, count)
        return True
    except (requests.RequestException, ValueError, KeyError, TypeError, UnicodeError) as exc:
        log.warning("Unavailable or invalid feed %s (%s)", key, type(exc).__name__)
        return False


def collect(directory: Path, hour: int | None, *, only: set[str] | None = None):
    """All times UTC. Never re-use a half-written scratch directory."""
    directory.mkdir(parents=True, exist_ok=False)
    # A scheduled run may start in the next hour if GitHub queues it.
    # Map it back to its two-hour slot instead of silently collecting nothing.
    if hour is not None:
        hour -= hour % 2
    requested = [k for k, feed in feeds.FEEDS.items()
                 if (only is None or k in only) and (hour is None or hour % feed.hours == 0)]

    def fetch(key):
        # Use the beginning of the HTTP observation, never publication time.
        # An app may have obtained newer bytes directly while we were staging.
        start = int(time.time())
        return key, start, _download_one(key, directory)

    with ThreadPoolExecutor(3) as pool:
        results = list(pool.map(fetch, requested))
    status = {k: ok for k, _, ok in results}
    atomic_write(directory / "fetch-started.json", as_json({k: t for k, t, ok in results if ok}))
    # The publishing process must never quietly treat a failed request as "not due".
    atomic_write(directory / "fetch-status.json", as_json(status))


def unpack(data: bytes, limit: int) -> bytes:
    with gzip.GzipFile(fileobj=BytesIO(data), mode="rb") as stream:
        plain = stream.read(limit + 1)
        if len(plain) > limit:
            raise ValueError("Oversized archive")
        return plain


def raw_path(key: str, ref: dict) -> str:
    if key not in feeds.FEEDS or len(ref["sha256"]) != 64 or not all(c in "0123456789abcdef" for c in ref["sha256"]):
        raise ValueError("Invalid input reference")
    return "raw/" + key + "/" + ref["sha256"] + ".json.gz"


def read_raw(r2: Storage, key: str, ref: dict) -> bytes:
    data = r2.require(PRIVATE, raw_path(key, ref), feeds.FEED_LIMIT)
    return check(unpack(data, feeds.FEED_LIMIT), ref)


@dataclass
class Snapshot:
    datasets: dict
    sources: dict
    changes: dict[str, bytes]
    failures: list[str]
    verified: dict[str, int]

    def backup(self, r2: Storage):
        for key, raw in self.changes.items():
            ref = self.sources[key]
            r2.put(PRIVATE, raw_path(key, ref), gzip.compress(raw, compresslevel=6, mtime=0),
                   "application/gzip", immutable=True)
            read_raw(r2, key, ref)


def assemble(incoming: Path | None, previous: dict, r2: Storage, version: int) -> Snapshot:
    # Re-parse archived bytes under the current schema. Never publish arbitrary raw filenames.
    status = {}
    started = {}
    if incoming:
        report = incoming / "fetch-status.json"
        if report.is_file():
            status = json.loads(report.read_bytes())
            if not status or not set(status) <= feeds.FEEDS.keys() or not all(type(v) is bool for v in status.values()):
                raise ValueError("Invalid fetch result")
            started = json.loads((incoming / "fetch-started.json").read_bytes())
            if (not isinstance(started, dict) or started.keys() != {k for k, ok in status.items() if ok}
                    or any(type(t) is not int or not 0 <= version - t <= 3600 for t in started.values())):
                raise ValueError("Invalid or stale fetch timestamps")
        else:
            # Local seeding is intentionally strict.
            status = dict.fromkeys(feeds.FEEDS, True)
            started = {k: min(version, int((incoming / f"{k}.json").stat().st_mtime)) for k in status}
    failed = [k for k, ok in status.items() if not ok]
    # Coupled providers must advance together. Other groups may safely advance independently.
    for group in (("zetaraku", "dxrating"), ("songs", "music")):
        if set(failed).intersection(group):
            status.update(dict.fromkeys(group, False))

    def one(key):
        old_ref = previous.get(key)
        if status.get(key):
            path = incoming / f"{key}.json"
            if not path.is_file() or path.is_symlink() or path.stat().st_size > feeds.FEED_LIMIT:
                raise ValueError(f"Invalid input: {key}")
            raw = path.read_bytes()
        elif old_ref:
            raw = read_raw(r2, key, old_ref)
        else:
            raise ValueError(f"Cannot bootstrap without a valid {key} feed")
        data = feeds.parse(key, raw)
        digest = hashlib.sha256(raw).hexdigest()
        if old_ref and digest == old_ref["sha256"]:
            feeds.validate(key, data)
            return key, data, old_ref, None
        old = feeds.parse(key, read_raw(r2, key, old_ref)) if old_ref else None
        count = feeds.validate(key, data, old)
        return key, data, {"sha256": digest, "bytes": len(raw), "count": count, "changedAt": version}, raw

    snap = Snapshot({}, {}, {}, failed, {k: started[k] for k, ok in status.items() if ok})
    with ThreadPoolExecutor(4) as pool:
        for key, data, ref, change in pool.map(one, feeds.FEEDS):
            snap.datasets[key] = data
            snap.sources[key] = ref
            if change is not None:
                snap.changes[key] = change
    return snap
