"""Compare published thumbnails on a separate, unprivileged runner.

This job reads only a signed public snapshot. It has no access to publisher
credentials and takes no input from the fresh artwork staging artifact.
"""

from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor
from functools import partial
from io import BytesIO
import json
import logging
import time

from PIL import Image, ImageChops, ImageFilter, ImageStat
from requests import RequestException

from . import checks, cover_reuse, feeds, release, resources
from .objects import check


def _preview(data: bytes) -> Image.Image:
    with Image.open(BytesIO(data), formats=("WEBP",)) as image:
        if image.is_animated or image.width != image.height or not 64 <= image.width <= 192:
            raise ValueError("Invalid cover preview")
        return image.convert("RGBA")


def similar(left: bytes, right: bytes) -> bool:
    """Keep variants with different crops, small marks or transparent overlays."""
    try:
        a, b = _preview(left), _preview(right)
    except (OSError, ValueError, Image.DecompressionBombError):
        # One uncertain image must never suppress comparison of unrelated pairs.
        return False
    # Foreign covers may be 190px to a 192px domestic preview. Check local
    # differences at the smaller native resolution before smoothing codec noise.
    side = min(a.width, b.width)
    resize = Image.Resampling.LANCZOS
    x, y = a.resize((side, side), resize), b.resize((side, side), resize)
    native = ImageChops.difference(x, y)
    # The outermost pixel often contains resampling bleed from a transparent
    # texture border. Still check its RGB and the downsampled alpha below.
    alpha = native.getchannel("A").crop((1, 1, side - 1, side - 1))
    if max(high for _, high in native.getextrema()[:3]) > 96 or alpha.getextrema()[1] > 8:
        return False
    # Compare a sliding 3x3 neighborhood before the 64px pass. A coherent
    # small mark can otherwise disappear into a tile of alternating codec noise.
    blur = ImageFilter.BoxBlur(1)
    patch = ImageChops.difference(x.filter(blur), y.filter(blur))
    if max(high for _, high in patch.getextrema()[:3]) > 48:
        return False
    diff = ImageChops.difference(a.resize((64, 64), resize), b.resize((64, 64), resize))
    means = ImageStat.Stat(diff).mean
    tiles = diff.convert("RGB").resize((8, 8), Image.Resampling.BOX)
    return (diff.getextrema()[3][1] <= 8 and means[3] <= 1 and sum(means[:3]) <= 12
            and max(high for _, high in tiles.getextrema()) <= 16)


def compare(payload: dict) -> str:
    refs = payload["resources"]
    read = partial(checks.fetch_object, base=payload["objectBase"])
    indexes = {k: resources._checked_index(k, refs[k], read(refs[k]))
               for k in ("jacket", "overseas")}
    resources.check_binding(refs, indexes)
    data = {key: json.loads(read(payload["datasets"][key])) for key in ("songs", "zetaraku")}
    prior = cover_reuse.cached(indexes)
    pairs = [(k, j) for k, j in cover_reuse.candidates(data).items()
             if prior.shared.get(k) != j and prior.distinct.get(k) != j]
    # A typical recheck involves only a few dozen previously rejected pairs.
    # Bound request count for initial adoption and larger releases.
    packs = ({k: read(index["pack"]) for k, index in indexes.items()}
             if len(pairs) > 32 else {})

    def preview(kind, key):
        index = indexes[kind]
        row = index["items"][key]
        ref = row["thumb"]
        if not packs:
            return read(ref)
        start = row["offset"]
        return check(packs[kind][start:start + ref["bytes"]], ref)

    def equivalent(pair):
        k, j = pair
        try:
            return similar(preview("overseas", k), preview("jacket", j))
        except (RequestException, ValueError):
            # A failed transfer is neither a match nor a cached rejection.
            return None

    review = cover_reuse.Review()
    failures = 0
    with ThreadPoolExecutor(max_workers=4) as pool:
        for (k, j), same in zip(pairs, pool.map(equivalent, pairs), strict=True):
            if same is None:
                failures += 1
            elif same:
                review.shared[k] = j
            else:
                review.distinct[k] = j
    logging.info("New cover checks: %d shared, %d distinct, %d unavailable",
                 len(review.shared), len(review.distinct), failures)
    if failures:
        logging.warning("Keeping %d unresolved overseas covers for retry", failures)
    output = cover_reuse.encode_review(refs, indexes, review)
    if len(output) > 64 * 1024:
        raise ValueError("Cover review output exceeds the transfer limit")
    return output


def review(public) -> str:
    raw, _ = feeds.download(release.ROOT + "manifest.json", release.MAX_MANIFEST)
    body = release.verify(raw, public)
    if not body["configVersion"] <= time.time() < body["configVersion"] + release.VALID_FOR:
        raise ValueError("Release outside validity period")
    return compare(body["payload"])
