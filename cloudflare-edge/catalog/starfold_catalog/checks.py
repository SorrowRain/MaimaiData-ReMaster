"""External readback runs without R2 credentials or access to the signing key."""

from __future__ import annotations

import json
import logging
import time
from functools import partial

from . import feeds, patches, publish, release, resources
from .objects import check, object_name

log = logging.getLogger(__name__)


def fetch_object(ref: dict, *, base: str) -> bytes:
    if base not in release.OBJECT_BASES.values():
        raise ValueError("Unexpected catalog object base")
    name = object_name(ref)
    if ref["bytes"] > 64 * 1024**2:
        raise ValueError("Oversized object")
    content, _ = feeds.download(base + name, ref["bytes"])
    return check(content, ref)


def verify_edge(public, minimum: int = 0, *, full: bool = False, covers: bool = False,
                probe_host: str | None = None) -> dict:
    if probe_host is not None:
        if probe_host not in release.OBJECT_BASES:
            raise ValueError("Unknown catalog host")
        full = True
    for attempt in range(5):
        data, _ = feeds.download(release.ROOT + "manifest.json", release.MAX_MANIFEST)
        body = release.verify(data, public)
        if body["configVersion"] >= minimum:
            break
        if attempt == 4:
            raise ValueError("Edge did not expose the new release after revalidation")
        # A cached previous manifest may legitimately survive up to 60s.
        time.sleep(17)
    serial = body["configVersion"]
    if not serial <= time.time() < serial + release.VALID_FOR:
        raise ValueError("Release outside validity period")
    payload = body["payload"]
    base_url = payload["objectBase"] if probe_host is None else release.OBJECT_BASES[probe_host]
    read = partial(fetch_object, base=base_url)
    datasets = payload["datasets"]
    resources.check_coverage(payload["resources"])
    if not (feeds.FEEDS.keys() | publish.NORMALIZED.keys()) <= datasets.keys():
        raise ValueError("Missing data projection")
    hints = payload.get("patches", {})
    # The pointer may already have advanced on a failed run. A retry must
    # still exercise every advertised patch through the public endpoint.
    checked = {}
    for key in sorted(datasets if full else {"songs", "stats", "aliases"} | hints.keys()):
        raw = read(datasets[key])
        if key in hints:
            hint = hints[key]
            base, patch = read(hint["base"]), read(hint["patch"])
            if patches.apply(base, patch, datasets[key]) != raw:
                raise ValueError(f"Patch does not reproduce published dataset: {key}")
            checked[key + "-patch"] = len(patch)
            del base, patch
        if key in feeds.FEEDS:
            count = feeds.validate(key, feeds.parse(key, raw))
            if count != datasets[key]["count"]:
                raise ValueError("Sanity count mismatch")
        else:
            normalized = json.loads(raw)
            field = publish.NORMALIZED.get(key)
            if (normalized.get("schemaVersion") != 1 or not field
                    or len(normalized[field]) != datasets[key]["count"]):
                raise ValueError("Invalid normalized data")
        checked[key] = len(raw)
    indexes = {}
    for kind, ref in sorted(payload["resources"].items()):
        if not full and kind not in ("jacket", "overseas"):
            continue
        index = resources._checked_index(kind, ref, read(ref))
        indexes[kind] = index
        rows = index["items"]
        sample = rows.get("8", next(iter(rows.values())))
        for name in ("thumb", "original"):
            read(sample[name])
        if full or covers:
            resources.check_offsets(read(index["pack"]), rows, {k: v["offset"] for k, v in rows.items()})
            if "supplement" in index:
                doc = index["supplement"]
                resources.check_offsets(read(doc["pack"]), rows, doc["offsets"])
                checked["overseas-supplement"] = len(doc["offsets"])
        checked[kind + "-items"] = len(rows)
        log.info("Verified %s (%d entries)", kind, len(rows))
    resources.check_binding(payload["resources"], indexes)
    return {"version": serial, "checked": checked, "digest": release.manifest_digest(body),
            "objectBase": base_url}
