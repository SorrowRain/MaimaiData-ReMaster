"""Collect untrusted public inputs separately from the credentialed publishing step."""

from __future__ import annotations

import gzip
import hashlib
import json
import logging
import time
import zlib
from collections.abc import Iterable
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field
from functools import cached_property
from io import BytesIO
from pathlib import Path

import requests

from . import feeds, release
from .objects import atomic_write, as_json, check
from .storage import PRIVATE, Storage

log = logging.getLogger(__name__)
MAX_OBSERVATION_BYTES = 4096


def frozen_sources(failures: Iterable[str]) -> set[str]:
    """Coupled providers must advance together. The songs-all archive is independent."""
    frozen = set(failures)
    for pair in (("zetaraku", "dxrating"), ("songs", "music")):
        if not frozen.isdisjoint(pair):
            frozen.update(pair)
    return frozen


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


def _available_raw(r2: Storage, key: str, ref: dict) -> bytes | None:
    entry = r2.get(PRIVATE, raw_path(key, ref), feeds.FEED_LIMIT)
    if entry is None:
        return None
    try:
        return check(unpack(entry[0], feeds.FEED_LIMIT), ref)
    except (ValueError, gzip.BadGzipFile, EOFError, zlib.error) as exc:
        raise ValueError(f"Corrupt source archive: {key}") from exc


def read_raw(r2: Storage, key: str, ref: dict) -> bytes:
    data = _available_raw(r2, key, ref)
    if data is None:
        raise ValueError(f"Missing source archive: {key}")
    return data


def _timestamp_patch(key: str, old: dict, new: dict, before: bytes, after: bytes) -> dict | None:
    """Only collapse a response if replacing its single timestamp reproduces every byte.

    DXRating updates its clock even when no chart or alias changed. Reusing a
    projection must never discard an unmapped field or change in formatting.
    """
    if key != "dxrating":
        return None
    start, end = old.get("updatedAt"), new.get("updatedAt")
    if not all(isinstance(v, str) and 0 < len(v) <= 64 for v in (start, end)):
        return None
    token, value = as_json(start), as_json(end)
    if start == end or before.count(token) != 1 or before.replace(token, value, 1) != after:
        return None
    return {"offset": before.index(token), "length": len(token), "updatedAt": end}


def restore_observation(r2: Storage, record: dict) -> bytes:
    base = read_raw(r2, "dxrating", record["base"])
    offset, length = record["offset"], record["length"]
    body = base[:offset] + as_json(record["updatedAt"]) + base[offset + length:]
    return check(body, record["response"])


@dataclass
class _Source:
    data: dict | list
    ref: dict
    change: bytes | None = None
    repair: bytes | None = None
    observation: dict | None = None


@dataclass
class Snapshot:
    datasets: dict
    sources: dict
    changes: dict[str, bytes]
    failures: list[str]
    verified: dict[str, int]
    observations: dict = field(default_factory=dict)
    repairs: dict[str, bytes] = field(default_factory=dict)

    def save_observations(self, r2: Storage, public, version: int):
        for name, event in self.observations.items():
            path = f"observations/{name}/{version}.json"
            proof = release.seal("observation", event)
            if len(proof) > MAX_OBSERVATION_BYTES:
                raise ValueError("Oversized source observation")
            r2.put(PRIVATE, path, proof, "application/json", immutable=True)
            if release.open_record("observation", r2.require(PRIVATE, path, MAX_OBSERVATION_BYTES), public) != event:
                raise ValueError("Unverified source observation")

    @cached_property
    def archives(self) -> dict[str, bytes]:
        """Budget and upload the same gzip bytes, even for tiny or incompressible inputs."""
        return {key: gzip.compress(raw, compresslevel=6, mtime=0)
                for key, raw in (self.changes | self.repairs).items()}

    def backup(self, r2: Storage):
        for key, packed in self.archives.items():
            ref = self.sources[key]
            r2.put(PRIVATE, raw_path(key, ref), packed, "application/gzip", immutable=True)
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
    status.update(dict.fromkeys(frozen_sources(failed), False))

    def one(key: str) -> _Source:
        old_ref = previous.get(key)
        if not status.get(key):
            if not old_ref:
                raise ValueError(f"Cannot bootstrap without a valid {key} feed")
            data = feeds.parse(key, read_raw(r2, key, old_ref))
            feeds.validate(key, data)
            return _Source(data, old_ref)

        path = incoming / f"{key}.json"
        if not path.is_file() or path.is_symlink() or path.stat().st_size > feeds.FEED_LIMIT:
            raise ValueError(f"Invalid input: {key}")
        raw = path.read_bytes()
        data = feeds.parse(key, raw)
        digest = hashlib.sha256(raw).hexdigest()
        before = _available_raw(r2, key, old_ref) if old_ref else None
        if old_ref and digest == old_ref["sha256"]:
            feeds.validate(key, data)
            # Only identical fresh bytes can fill an absent signed archive.
            # Defer the immutable PUT until all checks and dry-run handling finish.
            repair = check(raw, old_ref) if before is None else None
            return _Source(data, old_ref, repair=repair)
        if old_ref and before is None:
            raise ValueError(f"Missing source archive: {key}")
        old = feeds.parse(key, before) if old_ref else None
        count = feeds.validate(key, data, old)
        ref = {"sha256": digest, "bytes": len(raw), "count": count, "changedAt": version}
        if old_ref and (patch := _timestamp_patch(key, old, data, before, raw)):
            event = {**patch, "verifiedAt": started[key], "base": old_ref, "response": ref}
            return _Source(old, old_ref, observation=event)
        return _Source(data, ref, change=raw)

    snap = Snapshot({}, {}, {}, failed, {k: started[k] for k, ok in status.items() if ok})
    with ThreadPoolExecutor(4) as pool:
        for key, source in zip(feeds.FEEDS, pool.map(one, feeds.FEEDS), strict=True):
            snap.datasets[key] = source.data
            snap.sources[key] = source.ref
            if source.observation is not None:
                snap.observations[key] = source.observation
            if source.repair is not None:
                snap.repairs[key] = source.repair
            if source.change is not None:
                snap.changes[key] = source.change
    return snap
