"""Conservative cross-region thumbnail reuse. Never change the original lookup.

The clients prefer a domestic jacket only for a matched chart family. Even one
foreign-only chart using the same image needs the actual overseas thumbnail.
An image comparison is an optimization hint, never an identity or data source.
"""

from __future__ import annotations

from collections import Counter, defaultdict
from dataclasses import dataclass, field
import json
import logging

from .objects import as_json
from .projections import CN_GENRES, KINDS, LXNS_GENRES


log = logging.getLogger(__name__)
_DOMESTIC_GENRES = {name: display for display, name in LXNS_GENRES.items()}


def _key(title: str, genre: str, kind: str) -> tuple[str, str, str]:
    return title, "" if kind == "utage" else genre, kind


def _visible(row: dict) -> set[str]:
    return {s["type"] for s in row.get("sheets", [])
            if s["regions"].get("jp") or s["regions"].get("intl")}


def _utage_owners(data: dict) -> dict[str, int]:
    """A title-only party-chart lookup is unsafe, even when the art repeats."""
    zeta = [s for s in data["zetaraku"]["songs"] if s.get("category") == "宴会場"]
    dx = [s for s in data["dxrating"]["songs"] if s["category"] == "宴会場"]
    titles = Counter(s["title"] for s in zeta)
    rows = defaultdict(list)
    claims = Counter()
    for song in dx:
        rows[song["title"]].append(song)
        for chart in song["sheets"]:
            if n := chart.get("internalId"):
                claims[n if n >= 100000 else n + 100000] += 1
    artists = {s["id"]: s["artist"] for s in data["songs"]["songs"] if s["id"] >= 100000}
    result = {}
    for song in zeta:
        title = song["title"]
        if titles[title] != 1 or len(rows[title]) != 1 or len(song["sheets"]) != 1:
            continue
        record = rows[title][0]
        if len(record["sheets"]) != 1:
            continue
        sheet, chart = song["sheets"][0], record["sheets"][0]
        n = chart.get("internalId")
        if not n:
            continue
        n = n if n >= 100000 else n + 100000
        if (claims[n] == 1 and song["artist"] and song["artist"] == record["artist"] == artists.get(n)
                and song["imageName"].removesuffix(".png") == record.get("imageName", "").removesuffix(".png")
                and sheet["type"] == "utage" and chart["type"] in ("utage", "utage2p")
                and all(sheet[k] and sheet[k] == chart[k] for k in ("difficulty", "level"))):
            result[song["songId"]] = n
    return result


def candidates(data: dict, catalog: dict | None = None) -> dict[str, str]:
    """Require every visible owner to have the same unique, active CN jacket.

    The independent review only needs two signed feeds. Publication independently
    checks the candidates against the complete, normalized identity graph.
    """
    domestic = defaultdict(list)
    for song in data["songs"]["songs"]:
        for name, charts in song.get("difficulties", {}).items():
            if charts:
                genre = _DOMESTIC_GENRES.get(song["genre"], song["genre"])
                k = _key(song["title"], genre, KINDS[name])
                domestic[k].append(None if song.get("disabled") else song["id"])

    verified = {}
    if catalog is not None:
        for group in catalog["songs"].values():
            sources = group["sources"]
            cn, zeta = sources.get("songs"), sources.get("zetaraku")
            if cn and zeta:
                verified[zeta["songId"]] = (zeta["imageName"], cn["id"])

    utage = _utage_owners(data) if catalog is not None else {}
    owners = defaultdict(set)
    for song in data["zetaraku"]["songs"]:
        key = song["imageName"]
        for kind in _visible(song):
            title = song["title"]
            # ZetarakuCatalogConverter distinguishes the two Link records.
            if song["songId"] == "Link (2)" and kind != "utage":
                title = "Link(CoF)"
            category = CN_GENRES.get(song["category"], song["category"])
            ids = domestic[_key(title, category, kind)]
            n = ids[0] if len(ids) == 1 else None
            if catalog is not None:
                if verified.get(song["songId"]) != (key, n) or (kind == "utage" and utage.get(song["songId"]) != n):
                    n = None
            owners[key].add(str(n % 10000 or n) if n else None)

    pairs = {key: next(iter(ids)) for key, ids in owners.items() if len(ids) == 1 and None not in ids}
    count = Counter(pairs.values())
    return {key: jacket for key, jacket in pairs.items() if count[jacket] == 1}


# Bump when the comparison policy changes. Until a new signed pair is
# rechecked, clients keep the complete foreign variant rather than trusting
# an older policy. The cached negatives aren't image or catalog identities.
REVIEW_VERSION = 1


@dataclass
class Review:
    shared: dict[str, str] = field(default_factory=dict)
    distinct: dict[str, str] = field(default_factory=dict)

    def __bool__(self):
        return bool(self.shared or self.distinct)


def cached(indexes: dict) -> Review:
    doc = indexes.get("overseas", {}).get("supplement", {})
    if doc.get("reviewVersion") != REVIEW_VERSION:
        return Review()
    return Review(doc["shared"], doc.get("distinct", {}))


def encode_review(refs: dict, indexes: dict, review: Review) -> str:
    """Compact job output, bound to the two signed input indexes (never an artifact)."""
    positions = {key: i for i, key in enumerate(sorted(indexes["overseas"]["items"]))}

    def compact(pairs):
        return sorted([positions[k], int(v)] for k, v in pairs.items())

    return as_json({"jacket": refs["jacket"]["sha256"], "overseas": refs["overseas"]["sha256"],
                    "reviewVersion": REVIEW_VERSION, "pairs": compact(review.shared),
                    "distinct": compact(review.distinct)}).decode("ascii")


def decode_review(text: str, refs: dict, indexes: dict) -> Review:
    if not text:
        return Review()
    try:
        if len(text) > 64 * 1024:
            raise ValueError
        raw = json.loads(text)
        keys = sorted(indexes["overseas"]["items"])
        jackets = indexes["jacket"]["items"]

        def expand(pairs):
            result = {}
            for i, n in pairs:
                if type(i) is not int or type(n) is not int or not 0 <= i < len(keys) or str(n) not in jackets:
                    raise ValueError
                result[keys[i]] = str(n)
            return result

        result = Review(expand(raw["pairs"]), expand(raw["distinct"]))
        if result.shared.keys() & result.distinct.keys() or encode_review(refs, indexes, result) != text:
            raise ValueError
        return result
    except (ValueError, TypeError, KeyError, RecursionError):
        log.warning("Ignoring invalid or stale independent cover review")
        return Review()


def approved(data: dict, catalog: dict, previous: dict, additions: dict, matches: Review,
             refresh: tuple[str, str] | None = None) -> Review:
    """No new approval from staging. Accept only pairs in the signed prior graph.

    Every current owner must still resolve to that jacket through both the
    native clients' lookup and the canonical identity graph. Changed artwork
    ships in full until a separate job can compare a signed version.
    """
    before = cached(previous)
    if not before and not matches:
        return Review()

    def unchanged(kind, key):
        old = previous[kind]["items"].get(key)
        if old is None:
            return False
        update = additions.get(kind, {}).get(key)
        if update is None:
            return refresh != (kind, key)
        return all(old[role] == update[role] for role in ("original", "thumb"))

    result = Review()
    for key, jacket in candidates(data, catalog).items():
        if not unchanged("jacket", jacket) or not unchanged("overseas", key):
            continue
        if before.distinct.get(key) == jacket or matches.distinct.get(key) == jacket:
            result.distinct[key] = jacket
        elif before.shared.get(key) == jacket or matches.shared.get(key) == jacket:
            result.shared[key] = jacket
    return result
