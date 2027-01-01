"""External readback runs without R2 credentials or access to the signing key."""

from __future__ import annotations

import json
import logging
import time

from . import feeds, patches, publish, release, resources
from .objects import check, object_name

log = logging.getLogger(__name__)


def fetch_object(ref: dict) -> bytes:
    name = object_name(ref)
    if ref["bytes"] > 64 * 1024**2:
        raise ValueError("Oversized object")
    content, _ = feeds.download(release.ROOT + "objects/" + name, ref["bytes"])
    return check(content, ref)


def verify_edge(public, minimum: int = 0, *, full: bool = False, covers: bool = False) -> dict:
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
    datasets = payload["datasets"]
    resources.check_coverage(payload["resources"])
    if not (feeds.FEEDS.keys() | publish.NORMALIZED.keys()) <= datasets.keys():
        raise ValueError("Missing data projection")
    hints = payload.get("patches", {})
    # The pointer may already have advanced on a failed run. A retry must
    # still exercise every advertised patch through the public endpoint.
    checked = {}
    for key in sorted(datasets if full else {"songs", "stats", "aliases"} | hints.keys()):
        raw = fetch_object(datasets[key])
        if key in hints:
            hint = hints[key]
            base, patch = fetch_object(hint["base"]), fetch_object(hint["patch"])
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
        index = resources._checked_index(kind, ref, fetch_object(ref))
        indexes[kind] = index
        rows = index["items"]
        sample = rows.get("8", next(iter(rows.values())))
        for name in ("thumb", "original"):
            fetch_object(sample[name])
        if full or covers:
            resources.check_offsets(fetch_object(index["pack"]), rows, {k: v["offset"] for k, v in rows.items()})
            if "supplement" in index:
                doc = index["supplement"]
                resources.check_offsets(fetch_object(doc["pack"]), rows, doc["offsets"])
                checked["overseas-supplement"] = len(doc["offsets"])
        checked[kind + "-items"] = len(rows)
        log.info("Verified %s (%d entries)", kind, len(rows))
    resources.check_binding(payload["resources"], indexes)
    return {"version": serial, "checked": checked}
