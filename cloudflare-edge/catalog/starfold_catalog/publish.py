"""Stage validated data, persist history, then switch a single signed pointer."""

from __future__ import annotations

import gzip
import hashlib
import json
import logging
import time
import zlib
from dataclasses import dataclass
from pathlib import Path
from tempfile import TemporaryDirectory

from botocore.exceptions import BotoCoreError, ClientError

from . import canonical, cover_reuse, feeds, history, media, patches, projections, release, resources, snapshot
from .objects import MANIFEST, OBJECTS, ObjectStore, as_json, check, object_name
from .storage import PRIVATE, PUBLIC, Storage

log = logging.getLogger(__name__)
# Leave margin below the account-wide free allowance, including the unrelated application bucket.
BUDGET = 7_500_000_000
RECOVERY_BUDGET = 8_500_000_000
ROLLBACK_AGE = 45 * 86400
FRESHNESS_PATH = "validation/v1/sources.json"
MAX_RECEIPT_BYTES = 64 * 1024
MAX_JOURNAL_BYTES = 2 * 1024**2
# A release can repair a lost replay baseline and write a new checkpoint.
# Neither overwrites nor later garbage collection are counted as free space.
MAX_RELEASE_GROWTH = 2 * history.MAX_BYTES + MAX_JOURNAL_BYTES + release.MAX_MANIFEST
MAX_AGE = 7 * 86400
NORMALIZED = {"catalog": "songs", "fitting": "charts", "collections": "items", "links": "sources", "game": "metadata"}


@dataclass
class Head:
    body: dict
    record: dict
    etag: str | None = None

    @property
    def version(self) -> int:
        return self.body.get("configVersion", 0)

    @property
    def payload(self) -> dict:
        return self.body.get("payload", {})


def record_path(version: int) -> str:
    if type(version) is not int or version <= 0:
        raise ValueError("Invalid release number")
    return f"releases/{version}.json"


def archived(r2: Storage, version: int, public) -> Head:
    record = release.open_record("journal", r2.require(PRIVATE, record_path(version), MAX_JOURNAL_BYTES), public)
    body = release.verify(as_json(record["envelope"]), public)
    if body["configVersion"] != version:
        raise ValueError("Archive reference mismatch")
    return Head(body, record)


def current(r2: Storage, public) -> Head:
    live = r2.get(PUBLIC, MANIFEST, release.MAX_MANIFEST)
    if not live:
        return Head({}, {})
    raw, etag = live
    body = release.verify(raw, public)
    head = archived(r2, body["configVersion"], public)
    if head.body != body:
        raise ValueError("Published pointer disagrees with the private release record")
    head.etag = etag
    return head


def _checks(r2: Storage, head: Head, snap: snapshot.Snapshot, version: int, public) -> tuple[dict, str | None]:
    """Record actual successes even on runs which do not change public bytes.

    A new package, re-sign or a still working unrelated source must never advance
    the clock of a failing source. Only the live head may use this receipt.
    """
    checked = dict(head.record.get("verifiedAt", {}))
    receipt = r2.get(PRIVATE, FRESHNESS_PATH, MAX_RECEIPT_BYTES)
    if receipt:
        recent = release.open_record("freshness", receipt[0], public)
        if recent["version"] == head.version:
            for key, when in recent["verifiedAt"].items():
                checked[key] = max(checked.get(key, 0), when)
    for key, observed in snap.verified.items():
        if observed < checked.get(key, 0):
            raise ValueError(f"Refusing stale collection for {key}")
        checked[key] = observed
    stale = [key for key in feeds.FEEDS if not 0 <= version - checked.get(key, 0) < MAX_AGE]
    if stale:
        raise ValueError("Stale sources require a successful full refresh: " + ", ".join(stale))
    return checked, receipt[1] if receipt else None


def project(store: ObjectStore, datasets: dict) -> tuple[dict, dict]:
    normalized = canonical.build(datasets)
    refs = {}
    for key, value in (datasets | normalized).items():
        count = feeds.count(key, value) if key in feeds.FEEDS else len(value[NORMALIZED[key]])
        refs[key] = {**store.put(as_json(value), "json"), "count": count}
        log.info("Projection %s: %d rows, %d bytes", key, count, refs[key]["bytes"])
    return refs, normalized


def _history_key(version: int) -> str:
    if type(version) is not int or version < 1:
        raise ValueError("Invalid history revision")
    return f"history/v1/{version}.sqlite.gz"


def _pack_checkpoint(data: bytes) -> bytes:
    packed = gzip.compress(data, compresslevel=3, mtime=0)
    if len(packed) > history.MAX_BYTES:
        raise ValueError("Oversized checkpoint")
    return packed


def _restore(r2: Storage, head: Head, db: Path, public):
    previous = head.record["database"]
    backup = r2.get(PRIVATE, _history_key(head.version), history.MAX_BYTES)
    if backup:
        try:
            db.write_bytes(check(snapshot.unpack(backup[0], history.MAX_BYTES), previous))
            return
        except (ValueError, gzip.BadGzipFile, EOFError, zlib.error):
            log.warning("Checkpoint failed integrity check, replaying verified inputs")
    # Checkpoints are expendable. Replay the last committed snapshot on the
    # retained previous database, or on an empty database at a shard boundary.
    base = head.record.get("previousCheckpoint")
    if base:
        prior = archived(r2, base, public)
        raw = r2.require(PRIVATE, _history_key(base), history.MAX_BYTES)
        db.write_bytes(check(snapshot.unpack(raw, history.MAX_BYTES), prior.record["database"]))
    data, normalized = _replay(r2, head)
    summary = history.update(db, data.datasets, normalized, head.version,
                             rollback=head.record["rollbackOf"] is not None)
    if any(summary[k] != previous["stats"][k] for k in ("current", "version", "added", "changed", "removed")):
        raise ValueError("Failed to reconstruct the last committed history")
    recovered = db.read_bytes()
    if hashlib.sha256(recovered).hexdigest() == previous["sha256"]:
        r2.put(PRIVATE, _history_key(head.version), _pack_checkpoint(recovered),
               "application/gzip", expected=backup[1] if backup else None)
    log.warning("Recovered database at version %s from signed records", head.version)


def _replay(r2: Storage, target: Head) -> tuple[snapshot.Snapshot, dict]:
    snap = snapshot.assemble(None, target.record["sources"], r2, target.version)
    datasets = target.payload["datasets"]
    for name, value in snap.datasets.items():
        check(as_json(value), datasets[name])
    normalized = {key: json.loads(r2.read_object(datasets[key])) for key in NORMALIZED}
    return snap, normalized


def _live_projection(r2: Storage, head: Head, key: str) -> dict:
    """A broken live object must not prevent recovery to an intact release."""
    ref = head.payload["datasets"][key]
    try:
        raw = r2.read_object(ref)
    except ValueError:
        # Require both the journal's raw digest and the public manifest's
        # projection digest. A schema change cannot silently alter the baseline.
        source = snapshot.read_raw(r2, key, head.record["sources"][key])
        value = feeds.parse(key, source)
        check(as_json(value), ref)
        log.warning("Reconstructed live %s projection from verified private source", key)
        return value
    return json.loads(raw)


def _history(r2: Storage, head: Head, snap: snapshot.Snapshot, normalized: dict, version: int, public,
             rollback: bool) -> dict:
    previous = head.record.get("database")
    with TemporaryDirectory() as folder:
        db = Path(folder) / "catalog.sqlite"
        if previous and not previous["stats"]["archiveSoon"]:
            _restore(r2, head, db, public)
        summary = history.update(db, snap.datasets, normalized, version, rollback=rollback)
        log.info("History: %s", summary)
        raw = db.read_bytes()
    key = _history_key(version)
    packed = _pack_checkpoint(raw)
    r2.put(PRIVATE, key, packed, "application/gzip", immutable=True)
    ref = {"bytes": len(raw), "sha256": hashlib.sha256(raw).hexdigest(), "stats": summary}
    check(snapshot.unpack(r2.require(PRIVATE, key, len(packed)), history.MAX_BYTES), ref)
    return ref


def _cleanup_history(r2: Storage, head: Head) -> None:
    # Keep the last two full checkpoints and every sealed shard. The release
    # graph and the individual raw snapshots are retained for reconstruction.
    obsolete = head.record.get("previousCheckpoint")
    if obsolete and obsolete < head.version:
        r2.client.delete_object(Bucket=PRIVATE, Key=_history_key(obsolete))


def _dataset_patches(r2: Storage, store: ObjectStore, previous: dict, datasets: dict, baseline: dict | None) -> dict:
    hints = {}
    for key in sorted(patches.KEYS & previous.get("datasets", {}).keys() & datasets.keys()):
        old, target = previous["datasets"][key], datasets[key]
        if old["sha256"] == target["sha256"]:
            if key in previous.get("patches", {}):
                hints[key] = previous["patches"][key]
            continue
        # The only possible base is the last full public projection. Reuse the
        # signed songs/aliases baseline already loaded for compatibility checks.
        base = {field: old[field] for field in ("ext", "bytes", "sha256")}
        try:
            source = check(as_json(baseline[key]), base) if baseline and key in baseline else r2.read_object(base)
            delta = patches.create(source, store.read(target))
            if delta is None:
                continue
            hint = {"schemaVersion": 1, "base": base, "targetSha256": target["sha256"],
                    "patch": store.put(delta, "json")}
            patches.validate({key: hint}, datasets)
            hints[key] = hint
        except (ValueError, OSError, BotoCoreError, ClientError):
            log.warning("Could not prepare optional patch for %s. Keeping full dataset.", key)
    return hints


def _all_refs(body: dict, indexes: dict) -> dict:
    refs = {}
    payload = body["payload"]
    for ref in (*payload["datasets"].values(), *payload["resources"].values(),
                *resources.references(indexes), *release.patch_refs(payload)):
        name = object_name(ref)
        if name in refs and refs[name]["bytes"] != ref["bytes"]:
            raise ValueError("Conflicting references")
        refs[name] = ref
    return refs


def _activate(r2: Storage, head: Head, snap: snapshot.Snapshot, normalized: dict,
              raw: bytes, version: int, public, rollback: int | None, verified_at: dict):
    db = _history(r2, head, snap, normalized, version, public, rollback is not None)
    # Only the preconditioned pointer can authorize a history entry. Merely
    # finding a correctly signed candidate in private storage isn't enough.
    committed = [v for v in [head.version, *head.record.get("committed", [])]
                 if v > 0 and version - v <= ROLLBACK_AGE]
    record = {"envelope": json.loads(raw), "sources": snap.sources, "database": db,
              "previous": head.version, "rollbackOf": rollback, "committed": committed,
              "verifiedAt": verified_at}
    if head.version and not head.record["database"]["stats"]["archiveSoon"]:
        record["previousCheckpoint"] = head.version
    journal = release.seal("journal", record)
    if len(journal) > MAX_JOURNAL_BYTES:
        raise ValueError("Oversized release journal")
    r2.put(PRIVATE, record_path(version), journal, "application/json", immutable=True)
    if archived(r2, version, public).record != record:
        raise ValueError("Unverified backup")
    r2.put(PUBLIC, MANIFEST, raw, "application/json", expected=head.etag)
    if r2.require(PUBLIC, MANIFEST, release.MAX_MANIFEST) != raw:
        raise ValueError("Could not confirm active release")
    _cleanup_history(r2, head)


def _budget(r2: Storage, refs: dict, snap: snapshot.Snapshot, *, recovery: bool, checkpoint: bool,
            receipt: bool) -> int:
    """Return net space available to replace the private validation index."""
    inventory = r2.list_sizes(PUBLIC, "")
    used = sum(inventory.values()) + sum(r2.list_sizes(PRIVATE, "").values())
    growth = sum(ref["bytes"] for name, ref in refs.items() if OBJECTS + name not in inventory)
    estimate = used + growth + sum(map(len, snap.archives.values()))
    estimate += snapshot.MAX_OBSERVATION_BYTES * len(snap.observations)
    if receipt:
        estimate += MAX_RECEIPT_BYTES
    if checkpoint:
        estimate += MAX_RELEASE_GROWTH
    headroom = (RECOVERY_BUDGET if recovery else BUDGET) - estimate
    log.info("Storage in dedicated buckets: %d bytes; headroom for validation index: %d", used, headroom)
    if headroom < 0:
        raise ValueError("Storage budget exceeded. Inspect retention before publishing.")
    return headroom


def run(r2: Storage, public, store: ObjectStore, incoming: Path | None, *, local: Path | None = None,
        supplements: Path | None = None, refresh: tuple[str, str] | None = None,
        rollback: int | None = None, dry_run: bool = False, bootstrap: bool = False, prepared: bool = False,
        cover_review: str = "", route: str | None = None, expected_digest: str | None = None) -> dict:
    if rollback is not None and (type(rollback) is not int or rollback <= 0):
        raise ValueError("Invalid rollback version")
    head = current(r2, public)
    version = int(time.time())
    if head.version >= version:
        raise ValueError("Refusing to reuse or regress the active timestamp")
    if not head.version and not (bootstrap and local and incoming):
        raise ValueError("No signed head: a first release needs an explicit local bootstrap")
    if head.version and bootstrap:
        raise ValueError("Bootstrap is only allowed for an empty catalog")
    if prepared and (local or supplements or bootstrap or rollback):
        raise ValueError("Unexpected inputs for staged media")
    previous = head.payload
    # Host selection is a signed property of the live pointer, not a property
    # of the content being rolled back. Never infer it from a scheduled job.
    object_base = previous.get("objectBase", release.OBJECT_BASES["edge"])
    if route is None and expected_digest is not None:
        raise ValueError("A preflight digest requires a routing operation")
    if route is not None:
        if route not in release.OBJECT_BASES or any((incoming, local, supplements, refresh, rollback,
                                                    bootstrap, prepared, cover_review)):
            raise ValueError("Routing requires a known host and no other inputs")
        if expected_digest != release.manifest_digest(head.body):
            raise ValueError("The active release changed after the routing preflight")
        if version >= head.version + release.VALID_FOR or not previous.get("verifiedAt"):
            raise ValueError("Refresh the catalog before changing its delivery host")
        object_base = release.OBJECT_BASES[route]
        # Replay the exact public graph. A host switch never collects upstream
        # feeds, drops a patch, advances public freshness or changes a rollback.
        snap, normalized = _replay(r2, head)
        datasets, groups = previous["datasets"], previous["resources"]
        indexes = resources.load_indexes(r2, groups)
        resources.check_coverage(groups)
        verified_at = previous["verifiedAt"]
        receipt_times, _ = _checks(r2, head, snap, version, public)
        baseline = None
    elif rollback:
        if rollback >= head.version or any((incoming, local, supplements, refresh)):
            raise ValueError("Rollback must point to a previous release without new inputs")
        if rollback not in head.record["committed"] or version - rollback > ROLLBACK_AGE:
            raise ValueError("Rollback target outside committed history")
        target = archived(r2, rollback, public)
        snap, normalized = _replay(r2, target)
        datasets, groups = target.payload["datasets"], target.payload["resources"]
        indexes = resources.load_indexes(r2, groups)
        resources.check_coverage(groups)
        # Reject a rollback that installed clients would refuse. The historical
        # all-songs set is allowed to lose newly introduced IDs on rollback only.
        baseline = {}
        for key in ("songs", "plate", "zetaraku", "dxrating", "stats", "aliases"):
            live = _live_projection(r2, head, key)
            feeds.validate(key, snap.datasets[key], live, rollback=True)
            if key in ("songs", "aliases"):
                baseline[key] = live
        projections.validate_aliases(snap.datasets, baseline)
        verified_at = target.record["verifiedAt"]
    else:
        snap = snapshot.assemble(incoming, head.record.get("sources", {}), r2, version)
        if snap.failures:
            log.warning("Kept the previous verified snapshot for unavailable feeds: %s", ", ".join(snap.failures))
        verified_at, receipt_etag = _checks(r2, head, snap, version, public)
        baseline = None
        if head.version and ("songs" in snap.changes or "aliases" in snap.changes):
            baseline = {key: _live_projection(r2, head, key) if key in snap.changes else snap.datasets[key]
                        for key in ("songs", "aliases")}
        projections.validate_aliases(snap.datasets, baseline)
        datasets, normalized = project(store, snap.datasets)
        additions = media.import_local(local, store) if local else {}
        if supplements:
            updates = resources.import_supplements(supplements, resources.identities(snap.datasets), store)
            for kind, items in updates.items():
                additions.setdefault(kind, {}).update(items)
        prior = previous.get("resources", {})
        if prepared:
            from . import stage
            additions = stage.load(store, snap.datasets, prior, refresh, failures=snap.failures)
        prior_indexes = resources.load_indexes(r2, prior)
        matches = cover_reuse.decode_review(cover_review, prior, prior_indexes)
        review = cover_reuse.approved(snap.datasets, normalized["catalog"], prior_indexes, additions, matches, refresh)
        groups, indexes = resources.build(store, r2, snap.datasets, prior, additions, refresh=refresh,
                                           offline=prepared, shared=review.shared, distinct=review.distinct,
                                           prior_indexes=prior_indexes)

    if route is not None:
        hints = previous.get("patches", {})
    else:
        hints = {} if rollback else _dataset_patches(r2, store, previous, datasets, baseline)
    unchanged = (object_base == previous.get("objectBase") and "verifiedAt" in previous
                 and datasets == previous.get("datasets") and groups == previous.get("resources")
                 and not snap.changes and not rollback and version < head.version + 7 * 86400)
    write_receipt = route is None and unchanged and bool(snap.verified) and version - head.version >= 3600
    renewal = datasets == previous.get("datasets") and groups == previous.get("resources") and not snap.changes

    # A missing old patch/base or insufficient space for the optimization must
    # not prevent a full release. Recompute the budget and verify every required
    # object again on fallback, before any journal or pointer can be committed.
    while True:
        body = release.unsigned(version, datasets, groups, verified_at=verified_at, patches=hints or None,
                                object_base=object_base)
        refs = _all_refs(body, indexes)
        if dry_run:
            break
        try:
            if not unchanged:
                raw = release.sign(body, public)
            headroom = _budget(r2, refs, snap, recovery=bool(rollback) or renewal, checkpoint=not unchanged,
                               receipt=write_receipt)
            uploaded = r2.upload(store, refs.values(), public, validation_headroom=headroom)
            break
        except (ValueError, OSError, BotoCoreError, ClientError):
            if route is not None or not hints:
                raise
            log.warning("Could not verify release with optional patches. Retrying full datasets only.")
            hints = {}
            # Even when all data stayed the same, the current manifest now
            # advertises an unusable delta. Withdraw it via a new signed head.
            unchanged = False
            write_receipt = False

    report = {"objectBase": object_base, "previous": head.version, "version": head.version if unchanged else version,
              "datasets": {k: d["count"] for k, d in datasets.items()},
              "patchBytes": {k: h["patch"]["bytes"] for k, h in hints.items()},
              "newPatches": sorted(k for k, h in hints.items() if previous.get("patches", {}).get(k) != h),
              "images": {k: d["count"] for k, d in groups.items()},
              "changedFeeds": sorted(snap.changes), "clockOnly": sorted(snap.observations),
              "archiveRepairs": sorted(snap.repairs),
              "unavailable": snap.failures, "objects": len(refs),
              "packBytes": {k: idx["pack"]["bytes"] for k, idx in indexes.items()}}
    if supplement := indexes.get("overseas", {}).get("supplement"):
        report["overseasSupplement"] = {"bytes": supplement["pack"]["bytes"],
                                        "items": len(supplement["offsets"]), "shared": len(supplement["shared"])}
    first = ("songs", "aliases", "plate", "stats", "zetaraku", "dxrating")
    base_size = (sum(datasets[k]["bytes"] for k in first) + groups["jacket"]["bytes"]
                 + groups["overseas"]["bytes"] + indexes["jacket"]["pack"]["bytes"])
    report["firstDownloadBytes"] = base_size + (supplement or indexes["overseas"])["pack"]["bytes"]
    report["fullDownloadBytes"] = base_size + indexes["overseas"]["pack"]["bytes"]
    report["changedCoverIndexes"] = any(groups[k] != previous.get("resources", {}).get(k)
                                        for k in ("jacket", "overseas"))
    if dry_run:
        return {**report, "action": "preview"}
    report["uploaded"] = uploaded
    snap.backup(r2)
    snap.save_observations(r2, public, version)
    if unchanged:
        if write_receipt:
            proof = release.seal("freshness", {"version": head.version, "verifiedAt": verified_at})
            r2.put(PRIVATE, FRESHNESS_PATH, proof, "application/json", expected=receipt_etag)
        return {**report, "action": "unchanged"}
    _activate(r2, head, snap, normalized, raw, version, public, rollback,
              receipt_times if route is not None else verified_at)
    return {**report, "action": "rollback" if rollback else "published"}
