"""Adapters for the public feeds. Preserve native fields and positional semantics."""

from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Any

Row = dict[str, Any]
Slot = tuple[str, int | None]  # None is a team aggregate, never a player score.
DIFFICULTY = {"basic": 0, "advanced": 1, "expert": 2, "master": 3, "remaster": 4}
KINDS = {"standard": "std", "std": "std", "SD": "std", "DX": "dx", "dx": "dx",
         "utage": "utage", "utage2p": "utage"}
# DXDataIdMap uses the clients' display genre. Catalog identities use LXNS's
# native genre, so the two mappings must remain distinct.
CN_GENRES = {
    "POPS＆アニメ": "流行&动漫", "niconico＆ボーカロイド": "niconico & VOCALOID",
    "東方Project": "东方Project", "ゲーム＆バラエティ": "其他游戏",
    "maimai": "舞萌", "オンゲキ＆CHUNITHM": "音击&中二节奏",
}
LXNS_GENRES = {
    "流行&动漫": "POPSアニメ", "niconico & VOCALOID": "niconicoボーカロイド",
    "东方Project": "東方Project", "其他游戏": "ゲームバラエティ",
    "舞萌": "maimai", "音击&中二节奏": "オンゲキCHUNITHM",
}
COLLECTIONS = {"plate": "plates", "icon": "icons", "frame": "frames", "trophy": "trophies",
               "collection-genre": "collectionGenres", "course": "courses"}
REQUIRED = {"songs", "music", "stats", "aliases", "dxrating", "zetaraku", *COLLECTIONS}
NOTES = ("tap", "hold", "slide", "touch", "break")


def check(condition: bool, field: str) -> None:
    if not condition:
        raise ValueError(f"Invalid or ambiguous public catalog field: {field}")


def rows(value: Any, field: str) -> list[Row]:
    check(isinstance(value, list) and all(isinstance(r, dict) for r in value), field)
    return value


def text(value: Any, field: str) -> str:
    check(isinstance(value, str) and bool(value), field)
    return value


def integer(value: Any, field: str, minimum: int = 1) -> int:
    check(type(value) is int and minimum <= value <= 2_147_483_647, field)
    return value


def decimal_id(value: Any, field: str) -> int:
    if isinstance(value, str):
        check(len(value) <= 10 and value.isascii() and value.isdecimal(), field)
        value = int(value)
    return integer(value, field)


def stat_id(raw: Any) -> int:
    n = decimal_id(raw, "stats.id")
    check(str(n) == raw, "stats.id")
    return n


def number(value: Any, field: str) -> None:
    check((type(value) is int and -(2**63) <= value < 2**63)
          or (type(value) is float and math.isfinite(value)), field)


def optional(row: Row, fields: str, expected: type = str) -> None:
    for field in fields.split():
        if row.get(field) is not None:
            check(type(row[field]) is expected, field)


def validate_stat(row: Row) -> None:
    """Apply the same field checks during collection and normalization."""
    check(isinstance(row, dict), "stats entry")
    for field in ("cnt", "fit_diff", "avg", "avg_dx", "std_dev", "achievements"):
        if row.get(field) is not None:
            number(row[field], field)
    if "diff" in row:
        text(row["diff"], "diff")
    for field in ("dist", "fc_dist"):
        if row.get(field) is not None:
            check(isinstance(row[field], list), field)
            for value in row[field]:
                number(value, field)


def _positions(indices: list[int], field: str) -> None:
    # Both clients sort, then look up the array by record difficulty. A gap
    # silently moves every following constant and note array to another slot.
    check(len(indices) <= len(DIFFICULTY) and sorted(indices) == list(range(len(indices))), field)


def _cn_projection(data: Row) -> tuple[list[int], int]:
    ids = []
    newest = 0
    for song in rows(data.get("songs"), "songs"):
        sid = integer(song.get("id"), "songs.id")
        version = integer(song.get("version"), "songs.version")
        diffs = song.get("difficulties")
        check(isinstance(diffs, dict), "difficulties")
        first = []
        for kind in ("standard", "dx"):
            charts = rows(diffs.get(kind), f"difficulties.{kind}")
            if charts:
                indices = [integer(c.get("difficulty"), "difficulty", 0) for c in charts]
                _positions(indices, f"songs.{sid}.{kind}.difficulty")
                first.append((record_id(sid, kind), charts[indices.index(0)]))
        utage = rows(diffs.get("utage", []), "difficulties.utage")
        if sid >= 100_000 or utage:
            # LXNSCatalogConverter emits one song for the first Utage entry,
            # including both sides of a buddy. Regular groups would be lost.
            check(bool(utage) and not first, f"songs.{sid}.utage")
            first = [(sid, utage[0])]
        for numeric_id, chart in first:
            value = chart.get("version")
            newest = max(newest, version if value is None else integer(value, "version"))
            ids.append(numeric_id)
    return ids, newest


def _alias_matches(data: Row) -> int:
    # CatalogPolicy.applying counts converted rows, including separate SD/DX
    # entries. Jacket fallback is for display only, never a canonical identity.
    by_id = {integer(row.get("song_id"), "aliases.song_id")
             for row in rows(data["aliases"]["aliases"], "aliases") if row.get("aliases")}
    ids, _ = _cn_projection(data["songs"])
    return sum(n in by_id or (n % 10_000 or n) in by_id for n in ids)


def validate_aliases(data: Row, old: Row | None = None) -> None:
    prior = _alias_matches(old) if old is not None else 0
    _accepts(_alias_matches(data), prior, "aliases.matches")


def _regional_count(data: Row, region: str) -> int:
    count = 0
    for song in rows(data.get("songs"), "zetaraku.songs"):
        check(isinstance(song.get("imageName"), str) and isinstance(song.get("version"), str),
              "zetaraku.imageName/version")
        groups: dict[str, list[int]] = {}
        for sheet in rows(song.get("sheets"), "sheets"):
            flags = sheet.get("regions")
            check(isinstance(flags, dict), "regions")
            optional(flags, region, bool)
            if flags.get(region) is not True:
                continue
            kind = sheet.get("type")
            check(kind in ("std", "dx", "utage"), "zetaraku.sheet.type")
            indices = groups.setdefault(kind, [])
            if kind != "utage":
                difficulty = text(sheet.get("difficulty"), "sheet.difficulty")
                check(difficulty in DIFFICULTY, "sheet.difficulty")
                indices.append(DIFFICULTY[difficulty])
        for kind, indices in groups.items():
            _positions(indices, f"zetaraku.{region}.{kind}.difficulty")
        count += len(groups)
    return count


def _plate_group_count(data: Row) -> int:
    # LXNSCatalogConverter coalesces badges with identical song sets. Rules
    # without an explicit difficulty use the first populated set as a cue.
    groups = set()
    for plate in rows(data.get("plates"), "plates"):
        name = text(plate.get("name"), "plate.name")
        if plate.get("genre") != "実績" or not (name == "覇者" or name.endswith(("極", "将", "神", "舞舞"))):
            continue
        regular, remaster = set(), set()
        for rule in rows(plate.get("required", []), "plate.required"):
            ids = {record_id(integer(s.get("id"), "required.id"), text(s.get("type"), "required.type").lower())
                   for s in rows(rule.get("songs", []), "required.songs")}
            levels = rule.get("difficulties", [])
            check(isinstance(levels, list), "required.difficulties")
            diffs = {integer(i, "required.difficulty", 0) for i in levels}
            if diffs == {4}:
                remaster.update(ids)
            elif diffs and diffs <= {0, 1, 2, 3}:
                regular.update(ids)
            elif 4 in diffs:
                regular.update(ids)
                remaster.update(ids)
            elif regular:
                remaster.update(ids)
            else:
                regular.update(ids)
        if len(regular) > 1:
            groups.add((frozenset(regular), frozenset(remaster)))
    return len(groups)


def _dx_constants(sheet: Row) -> Row:
    history = sheet.get("multiverInternalLevelValue", {})
    check(isinstance(history, dict), "multiverInternalLevelValue")
    for version, constant in history.items():
        text(version, "version")
        number(constant, "multiverInternalLevelValue")
    return history


def _dx_coverage(data: Row) -> tuple[int, int]:
    """Count distinct keys in the two maps extracted by DXDataIdMap."""
    songs = rows(data.get("songs"), "dxrating.songs")
    versions = rows(data.get("versions", []), "dxrating.versions")
    recent = {text(row.get("version"), "version") for row in versions[-4:]}
    if not recent:
        recent = {v for song in songs for sheet in rows(song.get("sheets"), "sheets")
                  for v in _dx_constants(sheet)}
    mapped, historical = set(), set()
    for song in songs:
        title = text(song.get("title"), "dxrating.title")
        category = text(song.get("category"), "dxrating.category")
        genre = CN_GENRES.get(category, category)
        for sheet in rows(song.get("sheets"), "sheets"):
            sid = sheet.get("internalId")
            if sid is not None:
                integer(sid, "internalId", 0)
            if genre == "宴会場":
                if sid:
                    mapped.add(f"utage|{title}")
                continue
            kind = sheet.get("type")
            if kind not in ("std", "dx"):
                continue
            key = f"{title}|{genre}|{'SD' if kind == 'std' else 'DX'}"
            if sid:
                mapped.add(key)
            difficulty = sheet.get("difficulty")
            if not isinstance(difficulty, str) or difficulty not in DIFFICULTY:
                continue
            history = _dx_constants(sheet)
            current = sheet.get("internalLevelValue")
            if current is not None:
                number(current, "internalLevelValue")
            # Only key presence matters. The newest version is always at or
            # after any known debut, and unknown debuts allow the same fallback.
            if recent and (not recent.isdisjoint(history) or (current is not None and current > 0)):
                historical.add(key)
    return len(mapped), len(historical)


def _accepts(count: int, previous: int, field: str) -> None:
    check(count > 0 and (previous < 100 or count * 2 >= previous), field)


def validate_compatibility(key: str, data: Row, old: Row | None = None) -> None:
    """Check the projections consumed by CatalogSync, optionally against the last release."""
    if key == "songs":
        ids, newest = _cn_projection(data)
        prior, previous = _cn_projection(old) if old is not None else ([], 0)
        _accepts(len(ids), len(prior), "songs.converted")
        versions = rows(data.get("versions"), "songs.versions")
        latest = 0
        for row in versions:
            integer(row.get("id"), "songs.versions.id", 0)
            text(row.get("title"), "songs.versions.title")
            latest = max(latest, integer(row.get("version"), "songs.versions.version"))
        check(latest > 0 and latest // 500 == newest // 500 >= previous // 500, "songs.converted.version")
    elif key == "zetaraku":
        optional(data, "updateTime")
        for region in ("jp", "intl"):
            previous = _regional_count(old, region) if old is not None else 0
            _accepts(_regional_count(data, region), previous, f"zetaraku.{region}.converted")
    elif key == "plate":
        previous = _plate_group_count(old) if old is not None else 0
        _accepts(_plate_group_count(data), previous, "plate.groups")
    elif key == "dxrating":
        optional(data, "updatedAt")
        mapped, historical = _dx_coverage(data)
        previous, prior_history = _dx_coverage(old) if old is not None else (0, 0)
        _accepts(mapped, previous, "dxrating.idsByKey")
        # CatalogSync accepts an IDs-only first sync but protects any existing history.
        if prior_history:
            _accepts(historical, prior_history, "dxrating.versionConstantsByKey")


def record_id(n: int, kind: str) -> int:
    """LXNS IDs are already full for Utage. Only DX gets a type offset."""
    return n + 10_000 if kind == "dx" and n < 10_000 else n


def base_id(n: int, kind: str) -> int:
    return n - 10_000 if kind == "dx" and 10_000 < n < 20_000 else n


def note_counts(chart: Row) -> Row:
    """Unknown counts stay unknown. Diving Fish uses a four-element array for SD."""
    counts = chart.get("notes", chart.get("noteCounts"))
    if isinstance(counts, list):
        keys = NOTES if len(counts) == 5 else ("tap", "hold", "slide", "break")
        return {**dict(zip(keys, counts, strict=True)), "total": sum(counts)}
    return {k: v for k, v in (counts or {}).items() if v is not None}


def _counts(value: Any) -> None:
    if value is not None:
        check(isinstance(value, dict), "noteCounts")
        for name in (*NOTES, "total"):
            if value.get(name) is not None:
                integer(value[name], name, 0)


@dataclass
class Entry:
    source: str
    native: str
    meta: Row
    ids: dict[str, int]
    charts: dict[Slot, Row]

    @property
    def info(self) -> Row:
        return self.meta["basic_info"] if self.source == "music" else self.meta

    @property
    def genre(self) -> str:
        raw = self.info.get("genre", self.info.get("category"))
        cn = CN_GENRES.get(raw, raw)
        return LXNS_GENRES.get(cn, cn)

    @property
    def base(self) -> str | None:
        bases = {("u" if kind == "utage" else "s", base_id(n, kind)) for kind, n in self.ids.items()}
        if len(bases) == 1:
            prefix, n = bases.pop()
            return f"{prefix}:{n}"
        return None

    @property
    def ref(self) -> str:
        return f"{self.source}:{self.native}"

    @property
    def claim(self) -> tuple[str | None, str | None]:
        # Only Diving Fish publishes SD and DX as separate song rows.
        return self.base, next(iter(self.ids)) if self.source == "music" else None

    def add(self, kind: str, index: int | None, chart: Row) -> None:
        check((kind, index) not in self.charts, f"{self.source} duplicate chart")
        self.charts[kind, index] = chart


def _lxns(song: Row) -> Entry:
    n = integer(song.get("id"), "songs.id")
    integer(song.get("version"), "songs.version")
    integer(song.get("bpm"), "songs.bpm", 0)
    optional(song, "release_date rights map")
    diffs = song.get("difficulties")
    check(isinstance(diffs, dict) and diffs.keys() <= {"standard", "dx", "utage"}, "difficulties")
    entry = Entry("songs", str(n), {k: v for k, v in song.items() if k != "difficulties"}, {}, {})
    for raw_type, charts in diffs.items():
        kind = KINDS[raw_type]
        for chart in rows(charts, raw_type):
            check(chart.get("type") == raw_type, "difficulties.type")
            index = integer(chart.get("difficulty"), "difficulty", 0)
            text(chart.get("level"), "level")
            if kind != "utage" or chart.get("level_value") is not None:
                number(chart.get("level_value"), "level_value")
            if chart.get("version") is not None:
                integer(chart["version"], "version")
            optional(chart, "locked is_buddy", bool)
            optional(chart, "release_date note_designer kanji description")
            optional(chart, "lock_type", int)
            entry.ids[kind] = record_id(n, kind)
            notes = chart.get("notes")
            if kind == "utage" and isinstance(notes, dict) and ("left" in notes or "right" in notes):
                for player, side in enumerate(("left", "right"), 10):
                    check(isinstance(notes.get(side), dict), side)
                    _counts(notes[side])
                    entry.add(kind, player, {**chart, "side": side, "notes": notes[side]})
            else:
                _counts(notes)
                if kind == "utage":
                    check(index in (0, 1, 10, 11), "utage.difficulty")
                    if chart.get("is_buddy"):
                        entry.add(kind, None, chart)
                        continue
                    index = 11 if index in (1, 11) else 10
                else:
                    check(index <= 4, "difficulty")
                entry.add(kind, index, chart)
    return entry


def _music(song: Row) -> Entry:
    n = decimal_id(song.get("id"), "music.id")
    check(isinstance(song.get("basic_info"), dict) and song.get("type") in ("SD", "DX"), "music")
    optional(song["basic_info"], "title release_date from")
    optional(song["basic_info"], "is_new", bool)
    kind = "utage" if n >= 100_000 or song["basic_info"].get("genre") == "宴会場" else KINDS[song["type"]]
    charts = rows(song.get("charts"), "music.charts")
    fields = ("ds", "level", "cids")
    for field in fields:
        check(isinstance(song.get(field), list) and len(song[field]) == len(charts), f"music.{field}")
    check(len(charts) <= (2 if kind == "utage" else 5), "music.charts")
    meta = {k: v for k, v in song.items() if k not in (*fields, "charts")}
    entry = Entry("music", str(n), meta, {kind: record_id(n, kind)}, {})
    for i, chart in enumerate(charts):
        optional(chart, "charter")
        notes = chart.get("notes")
        check(isinstance(notes, list) and len(notes) == (4 if kind == "std" else 5), "music.notes")
        for count in notes:
            integer(count, "music.notes", 0)
        number(song["ds"][i], "music.ds")
        text(song["level"][i], "music.level")
        cid = integer(song["cids"][i], "music.cids")
        entry.add(kind, i + (10 if kind == "utage" else 0),
                  {**chart, "cid": cid, "level": song["level"][i], "ds": song["ds"][i]})
    return entry


def _overseas(source: str, song: Row) -> Entry:
    dx = source == "dxrating"
    native = text(song.get("id" if dx else "songId"), f"{source}.id")
    optional(song, "releaseDate reading readingSource comment version")
    check(isinstance(song.get("imageName", ""), str), "imageName")
    entry = Entry(source, native, {k: v for k, v in song.items() if k != "sheets"}, {}, {})
    if "searchAcronyms" in song:
        terms = song["searchAcronyms"]
        check(isinstance(terms, list) and all(isinstance(t, str) for t in terms), "searchAcronyms")
        entry.meta["searchAcronyms"] = sorted(terms)
    candidates: dict[str, set[int]] = {}
    for sheet in rows(song.get("sheets"), "sheets"):
        raw_type = text(sheet.get("type"), "sheet.type")
        check(raw_type in ("std", "dx", "utage", "utage2p"), "sheet.type")
        kind = KINDS[raw_type]
        difficulty = text(sheet.get("difficulty"), "sheet.difficulty")
        if kind == "utage":
            # DXRating's utage2p is the combined sheet. Zetaraku can give two
            # ordered player sheets, or a single unsplit description.
            index = None if raw_type == "utage2p" else 10 + len(entry.charts)
            check(index is None or index <= 11, "utage players")
        else:
            check(difficulty in DIFFICULTY, "sheet.difficulty")
            index = DIFFICULTY[difficulty]
        text(sheet.get("level"), "sheet.level")
        optional(sheet, "noteDesigner releaseDate internalLevel comment")
        optional(sheet, "isSpecial", bool)
        _counts(sheet.get("noteCounts"))
        if dx:
            text(sheet.get("id"), "sheet.id")
            servers = sheet.get("serverIds")
            check(isinstance(servers, list) and all(isinstance(v, str) for v in servers), "serverIds")
            sheet = {**sheet, "serverIds": sorted(servers)}
            if sheet.get("internalId") is not None:
                n = integer(sheet["internalId"], "internalId")
                # DXRating alone can publish an unprefixed Utage internal ID.
                if kind == "utage" and n < 100_000:
                    n += 100_000
                candidates.setdefault(kind, set()).add(record_id(n, kind))
            _dx_constants(sheet)
        else:
            regions = sheet.get("regions")
            check(isinstance(regions, dict) and all(type(v) is bool for v in regions.values()), "regions")
        overrides = sheet.get("serverOverrides" if dx else "regionOverrides", {})
        check(isinstance(overrides, dict), "overrides")
        for row in (sheet, *overrides.values()):
            check(isinstance(row, dict), "override")
            for field in ("levelValue", "internalLevelValue"):
                if row.get(field) is not None:
                    number(row[field], field)
            for field in ("level", "version"):
                if row.get(field) is not None:
                    text(row[field], field)
        entry.add(kind, index, sheet)
    # A disagreement within one sheet family is evidence only, never a tie-breaker.
    if all(len(ns) == 1 for ns in candidates.values()):
        entry.ids = {kind: next(iter(ns)) for kind, ns in candidates.items()}
    return entry


def entries(datasets: Row, source: str) -> list[Entry]:
    data = datasets[source]
    items = rows(data if source == "music" else data.get("songs"), source)
    result = []
    for song in items:
        title = text(song.get("title"), f"{source}.title")
        check(bool(title.strip()) or title == "\u3000", f"{source}.title")
        if source == "songs":
            entry = _lxns(song)
        elif source == "music":
            entry = _music(song)
        else:
            entry = _overseas(source, song)
        check(bool(entry.charts), f"{source}.charts")
        text(entry.info.get("genre", entry.info.get("category")), "genre")
        check(isinstance(entry.info.get("artist"), str), "artist")
        if entry.info.get("bpm") is not None:
            number(entry.info["bpm"], "bpm")
        optional(song, "disabled locked isLocked isNew", bool)
        result.append(entry)
    check(len({entry.native for entry in result}) == len(result), f"{source}.id")
    return sorted(result, key=lambda entry: entry.native)
