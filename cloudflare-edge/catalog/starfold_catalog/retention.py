"""Prune reproducible public files after the signed rollback and offline windows.

Never collect artwork, raw feeds, committed journals or sealed databases. This
runs in the same serialized Actions group as the publisher, without a signer.
"""

from __future__ import annotations

import re
import time
from concurrent.futures import ThreadPoolExecutor

from . import publish, release, resources
from .objects import MANIFEST, OBJECTS, object_name
from .storage import PRIVATE, PUBLIC, Storage

# The client accepts a manifest for 14 days. Operators can recover any release
# for 45 days. Even a long-lived dataset may become active again near the end.
GRACE = 60 * 86400
DERIVED = re.compile(re.escape(OBJECTS) + r"[a-f0-9]{64}\.(?:json|zip)")
RECORD = re.compile(r"releases/([0-9]{10})\.json")
CHECKPOINT = re.compile(r"history/v1/([0-9]{10})\.sqlite\.gz")
LIMIT = 1500


def prune(r2: Storage, public, *, apply: bool = False) -> dict:
    now = int(time.time())
    head = publish.current(r2, public)
    if not head.version or head.version > now:
        raise ValueError("Require a verified live release before cleanup")
    # Budget failures can outlast a renewal interval. Never advance the garbage
    # collection watermark beyond the last *committed* version during an outage.
    cutoff = head.version - GRACE
    # The signed ancestry is the source of truth. Walk a little past the
    # rollback set. The first older version could have stayed live for months.
    journal = {head.version: head}
    child = head
    while child.version >= cutoff and child.record["previous"]:
        version = child.record["previous"]
        if type(version) is not int or version >= child.version:
            raise ValueError("Invalid release ancestry")
        child = publish.archived(r2, version, public)
        journal[version] = child

    keep = set()
    indexes = {}
    for item in journal.values():
        for ref in (*item.payload["datasets"].values(), *release.patch_refs(item.payload)):
            keep.add(OBJECTS + object_name(ref))
        resources.check_coverage(item.payload["resources"])
        for kind, ref in item.payload["resources"].items():
            name = OBJECTS + object_name(ref)
            keep.add(name)
            indexes[name] = kind, ref

    candidates = {}
    for obj in r2.inventory(PUBLIC, OBJECTS):
        name = obj["Key"]
        if (name not in keep and DERIVED.fullmatch(name)
                and obj["LastModified"].timestamp() < cutoff):
            candidates[name] = obj["Size"]
    if any(name.endswith(".zip") for name in candidates):
        def packs(row):
            kind, ref = row
            index = resources._checked_index(kind, ref, r2.read_object(ref))
            return [OBJECTS + object_name(pack) for pack in resources.packs(index)]
        with ThreadPoolExecutor(4) as pool:
            for names in pool.map(packs, indexes.values()):
                keep.update(names)
    garbage = {(PUBLIC, name): size for name, size in candidates.items() if name not in keep}
    # Uncommitted candidates can exist after a lost CAS. Only remove entries
    # inside the chain we actually walked and past a full day's grace.
    oldest = min(journal)
    protected = {head.version, head.record["previous"], head.record.get("previousCheckpoint")}
    stale = now - head.version >= publish.MAX_AGE
    records = r2.list_sizes(PRIVATE, "releases/")
    for pattern, entries in ((RECORD, records), (CHECKPOINT, r2.list_sizes(PRIVATE, "history/v1/"))):
        for key, size in entries.items():
            match = pattern.fullmatch(key)
            if not match:
                continue
            version = int(match[1])
            if stale and pattern is RECORD and version > head.version:
                raise ValueError("A newer journal exists beyond the stale live release")
            # A publisher may have lost its connection after switching the
            # manifest and before deleting an obsolete, ordinary checkpoint.
            # An archive boundary is permanent, including across shard rotations.
            if pattern is CHECKPOINT and version not in protected and 0 < version < now - 86400:
                entry = journal.get(version)
                # The last cleanup might predate the public retention window.
                # Outside the walk, only a verified record can prove that a
                # database is disposable. Keep unclassified files for review.
                if version < oldest and publish.record_path(version) in records:
                    entry = publish.archived(r2, version, public)
                if entry and entry.record["database"]["stats"]["archiveSoon"] == 0:
                    garbage[PRIVATE, key] = size
            # A crash can occur before the journal PUT. All committed
            # checkpoints (including permanently sealed shards) are in
            # the same signed ancestry, irrespective of journal orphans.
            if oldest < version < min(now - 86400, head.version) and version not in journal:
                if pattern is RECORD:
                    publish.archived(r2, version, public)
                garbage[PRIVATE, key] = size
    if len(garbage) > LIMIT:
        raise ValueError("Unusually large cleanup plan, review before proceeding")
    if garbage and apply:
        if publish.current(r2, public).etag != head.etag:
            raise ValueError("Head changed during cleanup")
        for bucket, key in garbage:
            if key == MANIFEST:
                raise ValueError("Unexpected mutable key")
            r2.client.delete_object(Bucket=bucket, Key=key)
    return {"version": head.version, "retained": len(journal), "eligibleBytes": sum(garbage.values()),
            "eligible": len(garbage), "deleted": len(garbage) if apply else 0}
