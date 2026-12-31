"""External readback runs without R2 credentials or access to the signing key."""

from __future__ import annotations

import json
import logging
import time

from . import feeds, publish, release, resources
from .objects import check, object_name

log = logging.getLogger(__name__)


def fetch_object(ref: dict) -> bytes:
    name = object_name(ref)
    if ref["bytes"] > 64 * 1024**2:
        raise ValueError("Oversized object")
    content, _ = feeds.download(release.ROOT + "objects/" + name, ref["bytes"])
    return check(content, ref)


def verify_edge(public, minimum: int = 0, *, full: bool = False) -> dict:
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
    checked = {}
    for key in (sorted(datasets) if full else ("songs", "stats", "aliases")):
        raw = fetch_object(datasets[key])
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
    for kind, ref in sorted(payload["resources"].items()):
        if not full and kind != "jacket":
            continue
        index = resources._checked_index(kind, ref, fetch_object(ref))
        rows = index["items"]
        sample = rows.get("8", next(iter(rows.values())))
        for name in ("thumb", "original"):
            fetch_object(sample[name])
        if full:
            pack = fetch_object(index["pack"])
            for row in rows.values():
                start = row["offset"]
                check(pack[start:start + row["thumb"]["bytes"]], row["thumb"])
        checked[kind + "-items"] = len(rows)
        log.info("Verified %s (%d entries)", kind, len(rows))
    return {"version": serial, "checked": checked}
