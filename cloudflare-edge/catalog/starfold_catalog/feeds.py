"""Public feeds only. Keep unknown fields in private snapshots until explicitly mapped."""

from __future__ import annotations

import json
import math
import re
import time
from dataclasses import dataclass

import requests

from . import projections

LXNS = "https://maimai.lxns.net/api/v0/maimai/"
FISH = "https://www.diving-fish.com/api/maimaidxprober/"
ZETA = "https://dp4p6x0xfi5o9.cloudfront.net/maimai/"
UA = "Starfold/1.0 (+https://github.com/SorrowRain/Starfold)"
FEED_LIMIT = 24 * 1024 * 1024


@dataclass(frozen=True)
class Feed:
    url: str
    rows: str | None
    minimum: int
    hours: int = 24
    identity: str = "id"


FEEDS = {
    "songs": Feed(LXNS + "song/list?notes=true", "songs", 1200, 2),
    "songs-all": Feed(LXNS + "song/list?notes=true&all=true", "songs", 1200),
    "aliases": Feed(LXNS + "alias/list", "aliases", 850, 6, "song_id"),
    "music": Feed(FISH + "music_data", None, 1200, 2),
    "stats": Feed(FISH + "chart_stats", "charts", 1200, 6),
    "zetaraku": Feed(ZETA + "data.json", "songs", 1550, 6, "songId"),
    "dxrating": Feed("https://miruku.dxrating.net/api/v1/dxdata", "songs", 1500, 6),
    "icon": Feed(LXNS + "icon/list", "icons", 1000),
    "plate": Feed(LXNS + "plate/list", "plates", 380),
    "frame": Feed(LXNS + "frame/list", "frames", 350),
    "trophy": Feed(LXNS + "trophy/list", "trophies", 3000),
    "collection-genre": Feed(LXNS + "collection-genre/list", "collectionGenres", 180),
    "course": Feed(LXNS + "course/list", "courses", 20),
}


def _schema(fields: str = "", **children) -> dict:
    return {**dict.fromkeys(fields.split()), **children}


_NOTES = _schema("tap hold slide touch break total")
_LX_CHARTS = _schema(
    "type difficulty level level_value note_designer version lock_type locked release_date kanji description is_buddy",
    notes={**_NOTES, "left": _NOTES, "right": _NOTES},
)
_REQUIRED = _schema("difficulties fc fs rate", songs=_schema("id title type"))
_SONGS = _schema(
    songs=_schema("id artist bpm disabled genre locked map release_date rights title version",
                  difficulties=dict.fromkeys(("dx", "standard", "utage"), _LX_CHARTS)),
    genres=_schema("genre id title"), versions=_schema("id title version"),
)
_REGIONS = ("jp", "intl", "usa", "cn")
_OVERRIDES = dict.fromkeys(_REGIONS, _schema("internalLevel internalLevelValue level levelValue version"))
_TRANSLATIONS = _schema("en ja ko zh-Hans")
_COMMON = _schema(categories=_schema("category"), versions=_schema("version abbr releaseDate"),
                  types=_schema("type abbr name iconHeight iconUrl"), difficulties=_schema("difficulty name color"))
_CHART = _schema("type difficulty level internalLevelValue noteDesigner isSpecial version", noteCounts=_NOTES)
# None denotes a scalar or a list of scalars. A tuple describes dynamic dictionary keys.
_SCHEMAS = {
    "songs": _SONGS, "songs-all": _SONGS,
    "aliases": _schema(aliases=_schema("song_id aliases")),
    "collection-genre": _schema(collectionGenres=_schema("id title genre")),
    "course": _schema(courses=_schema("id name category course_rank life recover",
                      damage=_schema("perfect great good miss"), songs=_schema("id title type difficulty"),
                      level_ranges=_schema("difficulties min_level max_level"))),
    **{kind: {FEEDS[kind].rows: _schema("id name color description genre release_date", required=_REQUIRED)}
       for kind in ("plate", "trophy", "icon", "frame")},
    "music": _schema("id title type ds level cids", charts=_schema("notes charter"),
                     basic_info=_schema("artist bpm from genre is_new release_date title")),
    "stats": _schema(charts=(re.compile(r"[0-9]{1,9}"), _schema("avg avg_dx cnt diff dist fc_dist fit_diff std_dev")),
                     diff_data=(re.compile(r"[0-9]{1,2}\+?\??"), _schema("achievements dist fc_dist"))),
    "zetaraku": {
        **_COMMON, "regions": _schema("region name"), "updateTime": None,
        "songs": _schema("songId category title artist bpm imageName version releaseDate isNew isLocked comment",
                         sheets={**_CHART, **_schema("internalLevel levelValue", regions=dict.fromkeys(_REGIONS),
                                                   regionOverrides=_OVERRIDES)}),
    },
    "dxrating": {
        **_COMMON, "servers": _schema("id name"), "schemaVersion": None, "updatedAt": None,
        "songs": _schema("id category title artist bpm imageName version isNew isLocked reading readingSource searchAcronyms",
                         sheets={**_CHART, **_schema("id comment internalId serverIds releaseDate",
                                                   multiverInternalLevelValue="versions", serverOverrides=_OVERRIDES)}),
        "tagGroups": _schema("id color", localized_name=_TRANSLATIONS),
        "tags": _schema("id group_id", localized_name=_TRANSLATIONS, localized_description=_TRANSLATIONS),
        "tagSongs": _schema("song_id sheet_id sheet_type sheet_difficulty tag_id"),
        "aliases": _schema("song_id name"),
    },
}


def _project(value, schema, versions: set[str], depth: int = 0):
    if depth > 20:
        raise ValueError("Excessive nesting")
    if isinstance(value, list):
        return [_project(v, schema, versions, depth + 1) for v in value]
    if isinstance(value, dict):
        if schema == "versions":
            schema = dict.fromkeys(versions)
        if isinstance(schema, tuple):
            pattern, child = schema
            if not all(pattern.fullmatch(k) for k in value):
                raise ValueError("Invalid map key")
            return {k: _project(v, child, versions, depth + 1) for k, v in value.items()}
        if not isinstance(schema, dict):
            raise ValueError("Unexpected object at scalar field")
        return {k: _project(v, schema[k], versions, depth + 1) for k, v in value.items() if k in schema}
    if value is not None and schema is not None:
        raise ValueError("Unexpected scalar at object field")
    if isinstance(value, str) and (len(value) > 8192 or "\0" in value):
        raise ValueError("Invalid public text")
    if isinstance(value, float) and not math.isfinite(value):
        raise ValueError("Non-finite number")
    return value


def parse(key: str, raw: bytes):
    if not 0 < len(raw) <= FEED_LIMIT:
        raise ValueError(f"{key}: invalid size")
    data = json.loads(raw.decode("utf-8-sig"))
    versions = {v["version"] for v in data["versions"]} if key == "dxrating" else set()
    return _project(data, _SCHEMAS[key], versions)


def count(key: str, data) -> int:
    feed = FEEDS[key]
    return len(data[feed.rows] if feed.rows else data)


def validate(key: str, data, old=None, *, rollback: bool = False) -> int:
    """Reject truncated successes before merging. Compare stable identities, not only row counts."""
    feed = FEEDS[key]

    def identities(source):
        rows = source[feed.rows] if feed.rows else source
        if key == "stats":
            if (not isinstance(rows, dict) or not isinstance(source.get("diff_data"), dict)
                    or len(source["diff_data"]) < 20):
                raise ValueError("Incomplete chart statistics")
            measured = 0
            usable = set()
            for song_id, charts in rows.items():
                projections.stat_id(song_id)
                for chart in projections.rows(charts, "stats.charts"):
                    projections.validate_stat(chart)
                    fit = chart.get("fit_diff")
                    if fit is not None and fit > 0:
                        measured += 1
                        usable.add(song_id)
            if measured < 4600:
                raise ValueError("Too few measured charts")
            for level in source["diff_data"].values():
                projections.validate_stat(level)
            return usable
        if not isinstance(rows, list):
            raise ValueError(f"{key}: not an array")
        ids = {row[feed.identity] for row in rows}
        if len(ids) != len(rows) or None in ids or "" in ids:
            raise ValueError(f"{key}: duplicate or missing identities")
        if key == "aliases":
            return {r["song_id"] for r in rows if type(r["song_id"]) is int and r["song_id"] > 0
                    and any(isinstance(a, str) and a.strip() for a in r["aliases"])}
        return ids

    ids = identities(data)
    if len(ids) < feed.minimum:
        raise ValueError(f"{key}: {len(ids)} rows below initial publication floor")
    if old is not None:
        baseline = identities(old)
        # A signed historical release can legitimately predate new entries.
        # Keep the client coverage limit, even on an explicit rollback.
        if rollback and len(baseline) >= 100 and len(ids) * 2 < len(baseline):
            raise ValueError(f"{key}: insufficient rollback coverage")
        if not rollback and len(ids & baseline) < len(baseline) * 0.90:
            raise ValueError(f"{key}: lost over 10% of previous identities")
    if key in {"songs", "songs-all"}:
        def major(doc):
            return max(v["version"] for v in doc["versions"]) // 500
        if major(data) < max(52, major(old) if old else 0):
            raise ValueError(f"{key}: version rolled back")
        if sum(len(v) for row in data["songs"] for v in row["difficulties"].values()) < 4900:
            raise ValueError(f"{key}: incomplete difficulties")
        if key == "songs-all":
            # A CDN or an upstream may ignore all=true and serve a valid but
            # current-only result. A general 10% loss gate misses this case.
            versions = {v["version"] for v in data["versions"]}
            # Genre IDs 104–106 were re-used. Keep both names for each ID.
            genres = {(v["id"], v["genre"]) for v in data["genres"]}
            if 20500 not in versions or len(genres) < 10:
                raise ValueError("songs-all: missing historical versions or genres")
            if old is not None:
                lost = identities(old) - ids
                old_versions = {v["version"] for v in old["versions"]}
                old_genres = {(v["id"], v["genre"]) for v in old["genres"]}
                if lost or old_versions - versions or old_genres - genres:
                    raise ValueError("songs-all: historical identities disappeared")
            elif len(ids) < 1400:
                raise ValueError("songs-all: incomplete archive")
    if key == "zetaraku":
        for region in ("jp", "intl"):
            if sum(bool(sheet["regions"].get(region)) for song in data["songs"] for sheet in song["sheets"]) < 5000:
                raise ValueError(f"Missing {region} projection")
    projections.validate_compatibility(key, data, old)
    return count(key, data)


class DownloadError(ValueError):
    def __init__(self, status: int):
        super().__init__(f"Unexpected HTTP {status}")
        self.status = status


def download(url: str, limit: int, *, etag: str | None = None, session=None) -> tuple[bytes | None, str | None]:
    """Call fixed public origins only. Do not follow redirects or share auth with player services."""
    headers = {"User-Agent": UA}
    if etag and len(etag) <= 256 and re.fullmatch(r'(W/)?"[!-~]*"', etag):
        headers["If-None-Match"] = etag
    transport = session or requests
    for attempt in range(3):
        try:
            with transport.get(url, headers=headers, stream=True, timeout=(8, 28), allow_redirects=False) as response:
                if response.status_code == 304 and "If-None-Match" in headers:
                    return None, etag
                if response.status_code in (429, 500, 502, 503, 504) and attempt < 2:
                    retry = response.headers.get("Retry-After", "")
                    delay = int(retry) if retry.isdigit() else 2 ** (attempt + 1)
                    if delay <= 20 and (not retry or retry.isdigit()):
                        time.sleep(delay)
                        continue
                if response.status_code != 200:
                    raise DownloadError(response.status_code)
                body = bytearray()
                for chunk in response.iter_content(65536):
                    if len(body) + len(chunk) > limit:
                        raise ValueError("Download exceeds size limit")
                    body.extend(chunk)
                if not body:
                    raise ValueError("Received an empty response")
                return bytes(body), response.headers.get("ETag")
        except (requests.Timeout, requests.ConnectionError, requests.exceptions.ChunkedEncodingError):
            if attempt == 2:
                raise
            time.sleep(2 ** attempt)
    raise RuntimeError("Retry limit reached")
