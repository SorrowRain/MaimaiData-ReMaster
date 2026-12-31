"""Public query model. Source rows are evidence, never client scoring inputs.

Look up a full game record number in links.records. Its candidate song keys lead
to catalog.songs[key].tracks[kind].charts[index], then catalog.charts and
fitting.charts by the same chart key. "pair" holds unsplit team facts only.
Source identities are kept even for disabled, unmatched and conflicting records.
An unambiguous numeric key is s:<base> (std/dx) or u:<full> (utage).
Otherwise the key is <source>:<native id>. Treat either as an opaque key.
"""

from __future__ import annotations

from collections import Counter, defaultdict
from copy import deepcopy
from typing import Any

from .projections import (
    COLLECTIONS, KINDS, REQUIRED, Entry, Row, Slot, check, decimal_id, entries,
    integer, note_counts, number, optional, record_id, rows, text, validate_compatibility,
)


def _matching_charts(a: Entry, b: Entry) -> int:
    matches = 0
    for key in a.charts.keys() & b.charts.keys():
        left, right = note_counts(a.charts[key]), note_counts(b.charts[key])
        if left.get("total") and left["total"] == right.get("total") and all(
            left.get(k) is not None and left[k] == right.get(k) for k in ("tap", "hold", "slide", "break")
        ):
            matches += 1
    return matches


def _compatible(a: Entry, b: Entry) -> bool:
    return (a.meta["title"] == b.meta["title"] and a.genre == b.genre
            and (a.info["artist"] == b.info["artist"] or _matching_charts(a, b) >= 2))


def _overseas_key(entry: Entry) -> tuple:
    # Covers repeat across originals and Utage. Several Utage variants can
    # even share title, artist, jacket AND kanji (e.g. Wonderland Wars).
    image = entry.meta.get("imageName", "").rsplit(".", 1)[0]
    families = tuple(sorted({kind for kind, _ in entry.charts}))
    variants = tuple((c["difficulty"], c["level"]) for (kind, _), c in entry.charts.items()
                     if kind == "utage")
    return entry.meta["title"], entry.genre, entry.info["artist"], image, families, variants


def _groups(data: Row, conflicts: Row) -> dict[str, list[Entry]]:
    groups: dict[str, list[Entry]] = defaultdict(list)
    dx_by_key = defaultdict(list)
    for source in ("songs", "music", "dxrating"):
        members = entries(data, source)
        claims = defaultdict(list)
        for entry in members:
            if entry.base:
                claims[entry.claim].append(entry.ref)
        for entry in members:
            base = entry.base
            if base and len(claims[entry.claim]) > 1:
                conflicts[entry.ref] = {"reason": "duplicate-id", "candidates": claims[entry.claim]}
                base = None
            elif base and any(not _compatible(other, entry) for other in groups[base]):
                conflicts[entry.ref] = {"reason": "identity", "candidate": base}
                base = None
            elif not base and any(c.get("internalId") is not None for c in entry.charts.values()):
                conflicts[entry.ref] = {"reason": "inconsistent-internal-ids"}
            uid = base or entry.ref
            groups[uid].append(entry)
            if source == "dxrating":
                dx_by_key[_overseas_key(entry)].append(uid)

    # Zetaraku has no numeric ID. Require reciprocal uniqueness with DXRating.
    # A CN-only fallback additionally needs a matching chart fingerprint.
    by_title = defaultdict(list)
    for uid, group in groups.items():
        by_title[group[0].meta["title"]].append(uid)
    pending = []
    for entry in entries(data, "zetaraku"):
        candidates = dx_by_key.get(_overseas_key(entry), [])
        if not candidates:
            candidates = [uid for uid in by_title[entry.meta["title"]]
                          if not any(e.source == "dxrating" for e in groups[uid])
                          and any(e.genre == entry.genre and e.info["artist"] == entry.info["artist"]
                                  and _matching_charts(e, entry) for e in groups[uid])]
        pending.append((entry, candidates))
    claimed = Counter(uid for _, candidates in pending for uid in candidates)
    for entry, candidates in pending:
        if len(candidates) == 1 and claimed[candidates[0]] == 1:
            uid = candidates[0]
        else:
            if candidates:
                conflicts[entry.ref] = {"reason": "ambiguous", "candidates": sorted(candidates)}
            uid = entry.ref
        groups[uid].append(entry)
    return groups


def _region(source: str, song: Entry, chart: Row, region: str, available: bool) -> Row:
    overrides = chart.get("regionOverrides", chart.get("serverOverrides", {})).get(region, {})
    constant = next((r[k] for r in (overrides, chart)
                     for k in ("internalLevelValue", "levelValue", "level_value")
                     if r.get(k) is not None), None)
    version = overrides.get("version") or chart.get("version") or song.meta.get("version")
    return {"source": source, "available": available, "level": overrides.get("level") or chart["level"],
            "constant": constant, "version": version}


def _chart(uid: str, slot: Slot, group: dict[str, Entry], sources: Row, servers: set[str]) -> Row:
    kind, index = slot
    counts = {src: note_counts(c) for src, c in sources.items()}
    best = max(counts, key=lambda src: len(counts[src]))
    conflicts = [f"notes.{k}" for k in ("tap", "hold", "slide", "touch", "break", "total")
                 if len({c[k] for c in counts.values() if k in c}) > 1]
    # Regions are independent: LXNS owns CN, Zetaraku supplies its explicit
    # regional flags and overrides, DXRating supplies any remaining regions.
    claims = {}
    if dx := sources.get("dxrating"):
        claims["dxrating"] = {s: s in dx["serverIds"] for s in servers.union(dx["serverIds"])}
    if zeta := sources.get("zetaraku"):
        claims["zetaraku"] = zeta["regions"]
    if "songs" in sources:
        claims["songs"] = {"cn": not group["songs"].meta.get("disabled", False)}
    regions = {}
    for src, flags in claims.items():
        for region, available in flags.items():
            if region in regions and regions[region]["available"] != available:
                conflicts.append(f"regions.{region}")
            regions[region] = _region(src, group[src], sources[src], region, available)
    if "songs" not in sources:
        # Foreign catalogs can still list retired CN charts. Absence from the
        # current LXNS feed is authoritative even when the song itself exists.
        if regions.get("cn", {}).get("available"):
            conflicts.append("regions.cn")
        regions["cn"] = {"source": "songs", "available": False, "level": None,
                         "constant": None, "version": None}
    if kind != "utage" and "songs" in sources and "music" in sources:
        if sources["songs"]["level_value"] != sources["music"]["ds"]:
            conflicts.append("constant.cn")
        if sources["songs"]["level"] != sources["music"]["level"]:
            conflicts.append("level.cn")
    result = {"songId": uid, "type": kind, "recordIndex": index, "sources": sources, "regions": regions}
    if counts[best]:
        result.update(notes=counts[best], notesSource=best)
    if conflicts:
        result["conflicts"] = sorted(set(conflicts))
    return result


def _catalog(data: Row, links: Row) -> Row:
    songs, charts = {}, {}
    groups = _groups(data, links["conflicts"])
    servers = {text(s.get("id"), "servers.id") for s in rows(data["dxrating"].get("servers", []), "servers")}
    for uid, group in sorted(groups.items()):
        head = group[0]
        meta, tracks, by_source = {}, {}, {}
        slots: dict[Slot, Row] = defaultdict(dict)
        pair = any(("utage", None) in e.charts or ("utage", 11) in e.charts for e in group)
        for entry in group:
            src = entry.source
            links["sources"][entry.ref] = uid
            by_source[src] = entry
            if src == "music":
                meta.setdefault(src, {})[next(iter(entry.ids))] = entry.meta
            else:
                meta[src] = entry.meta
            for kind, n in entry.ids.items():
                track = tracks.setdefault(kind, {})
                check(track.setdefault("recordId", n) == n, "conflicting track ids")
                links["records"].setdefault(str(n), set()).add(uid)
            for slot, chart in entry.charts.items():
                if pair and src == "zetaraku" and slot == ("utage", 10) and ("utage", 11) not in entry.charts:
                    slot = ("utage", None)
                check(src not in slots[slot], f"{src} duplicate slot")
                slots[slot][src] = chart

        for slot, sources in slots.items():
            kind, index = slot
            label = str(index) if index is not None else "pair"
            key = f"{uid}/{kind}/{label}"
            track = tracks.setdefault(kind, {})
            track.setdefault("charts", {})[label] = key
            charts[key] = _chart(uid, slot, by_source, sources, servers)
            if "recordId" in track:
                charts[key]["recordId"] = track["recordId"]
            for src, field in (("dxrating", "id"), ("music", "cid")):
                if src in sources:
                    ref = f"{src}:{sources[src][field]}"
                    check(ref not in links["sheets"], "sheet id")
                    links["sheets"][ref] = key

        song = {"title": head.meta["title"], "artist": head.info["artist"], "genre": head.genre,
                "bpm": next((e.info["bpm"] for e in group if e.info.get("bpm") is not None), None),
                "sources": meta, "tracks": tracks}
        differences = [field for field in ("artist", "bpm")
                       if len({e.info[field] for e in group if e.info.get(field) is not None}) > 1]
        if differences:
            song["conflicts"] = differences
        songs[uid] = song
    links["records"] = {k: sorted(v) for k, v in links["records"].items()}
    return {"schemaVersion": 1, "songs": songs, "charts": charts}


def _resolve(links: Row, n: int) -> str | None:
    # Resolve LXNS references by their native or normalized chart ID. Never
    # associate an Utage with an original just because they share a jacket.
    native = links["sources"].get(f"songs:{n}")
    if native is not None:
        return native
    candidates = set(links["records"].get(str(n), []))
    if n < 10_000:
        candidates.update(links["records"].get(str(n + 10_000), []))
    return next(iter(candidates)) if len(candidates) == 1 else None


def _annotations(data: Row, catalog: Row, links: Row) -> None:
    aliases = links["aliases"]
    for entry in rows(data["aliases"].get("aliases"), "aliases"):
        n = integer(entry.get("song_id"), "aliases.song_id")
        names = entry.get("aliases")
        check(isinstance(names, list) and all(isinstance(v, str) for v in names), "aliases")
        aliases.setdefault(f"aliases:{n}", {"songId": _resolve(links, n), "names": []})["names"].extend(names)
    dx = data["dxrating"]
    for row in rows(dx.get("aliases", []), "dxrating.aliases"):
        ref = "dxrating:" + text(row.get("song_id"), "aliases.song_id")
        uid = links["sources"].get(ref)
        aliases.setdefault(ref, {"songId": uid, "names": []})["names"].append(text(row.get("name"), "alias"))
    for value in aliases.values():
        value["names"].sort()  # repeated declarations remain countable

    for row in rows(dx.get("tagSongs", []), "tagSongs"):
        sheet_id = text(row.get("sheet_id"), "tag.sheet_id")
        song_id = text(row.get("song_id"), "tag.song_id")
        tag = integer(row.get("tag_id"), "tag.tag_id")
        text(row.get("sheet_type"), "tag.sheet_type")
        text(row.get("sheet_difficulty"), "tag.sheet_difficulty")
        key = links["sheets"].get("dxrating:" + sheet_id)
        chart = catalog["charts"].get(key)
        if chart:
            sheet = chart["sources"]["dxrating"]
            if (links["sources"].get("dxrating:" + song_id) == chart["songId"]
                    and sheet["type"] == row.get("sheet_type") and sheet["difficulty"] == row.get("sheet_difficulty")):
                links["tags"].setdefault(key, []).append(tag)
                continue
        links["unmatchedTags"].setdefault(sheet_id, []).append(row)
    for tags in links["tags"].values():
        tags.sort()
    for tags in links["unmatchedTags"].values():
        tags.sort(key=lambda r: (r["song_id"], r["tag_id"], r.get("sheet_type"), r.get("sheet_difficulty")))


def _fitting(data: Row, links: Row) -> Row:
    stats = data["stats"]
    levels = stats.get("diff_data", {})
    check(isinstance(stats.get("charts"), dict) and isinstance(levels, dict), "stats")
    result = {"schemaVersion": 1, "charts": {}, "levels": levels, "slots": {}, "unmatched": {}}

    def validate(row: Row) -> None:
        check(isinstance(row, dict), "stats entry")
        for field in ("cnt", "fit_diff", "avg", "avg_dx", "std_dev", "achievements"):
            if row.get(field) is not None:
                number(row[field], field)
        if "diff" in row:
            text(row["diff"], "diff")
        for field in ("dist", "fc_dist"):
            if row.get(field) is not None:
                check(isinstance(row[field], list), field)
                for v in row[field]:
                    number(v, field)

    for row in levels.values():
        validate(row)
    # Both Diving Fish feeds use the same raw positions, including the two
    # sides of a buddy. Use chart IDs directly so no other source can claim
    # a stat based on a reused game number or a missing slot.
    ids = {decimal_id(song["id"], "music.id"): song["cids"] for song in data["music"]}
    for raw_id, values in stats["charts"].items():
        n = decimal_id(raw_id, "stats.id")
        check(str(n) == raw_id, "stats.id")
        result["slots"][raw_id] = len(rows(values, "stats.charts"))
        cids = ids.get(n, [])
        for i, row in enumerate(values):
            if not row:  # trailing {} is an absent slot, never a zero-valued stat
                continue
            validate(row)
            if i < len(cids):
                key = links["sheets"][f"music:{cids[i]}"]
                result["charts"][key] = row
            else:
                result["unmatched"][f"{raw_id}/{i}"] = row
    return result


def _collections(data: Row, catalog: Row, links: Row) -> Row:
    items, genres = {}, defaultdict(list)

    def requirement(ref: Row) -> Row:
        kind = KINDS.get(text(ref.get("type"), "requirement.type"))
        check(kind is not None, "requirement.type")
        optional(ref, "title")
        n = record_id(integer(ref.get("id"), "requirement.id"), kind)
        uid = _resolve(links, n)
        song = catalog["songs"].get(uid)
        if not song or kind not in song["tracks"] or ref.get("title", song["title"]) != song["title"]:
            uid = None
        return {**ref, "songId": uid}

    for genre in rows(data["collection-genre"].get("collectionGenres"), "collectionGenres"):
        genres[text(genre.get("genre"), "genre")].append(integer(genre.get("id"), "genre.id"))
    for kind, field in COLLECTIONS.items():
        for raw in rows(data[kind].get(field), field):
            item = dict(raw)
            key = f"{kind}:{integer(raw.get('id'), field + '.id')}"
            check(key not in items, field)
            text(raw.get("title" if kind == "collection-genre" else "name"), field + ".name")
            optional(raw, "color description genre category release_date")
            if kind == "course":
                optional(raw, "course_rank life recover", int)
                check(isinstance(raw.get("damage", {}), dict), "damage")
                optional(raw.get("damage", {}), "perfect great good miss", int)
                for level_range in rows(raw.get("level_ranges", []), "level_ranges"):
                    for bound in ("min_level", "max_level"):
                        if bound in level_range:
                            number(level_range[bound], bound)
                    indices = level_range.get("difficulties", [])
                    check(isinstance(indices, list) and all(type(i) is int for i in indices), "difficulties")
                if "songs" in raw:  # Track order is meaningful. Never sort these.
                    item["songs"] = [requirement(r) for r in rows(raw["songs"], "course.songs")]
                    for track in item["songs"]:
                        integer(track.get("difficulty"), "course.difficulty", 0)
            elif kind != "collection-genre":
                candidates = genres.get(raw.get("genre"), [])
                if len(candidates) == 1:
                    item["genreId"] = candidates[0]
                if "required" in raw:
                    requirements = []
                    for group in rows(raw["required"], "required"):
                        optional(group, "fc fs rate")
                        rule = dict(group)
                        if "songs" in rule:
                            refs = [requirement(r) for r in rows(rule["songs"], "required.songs")]
                            rule["songs"] = sorted(refs, key=lambda r: (r["id"], r["type"], r.get("title", "")))
                        if "difficulties" in rule:
                            check(isinstance(rule["difficulties"], list), "required.difficulties")
                            rule["difficulties"] = sorted(integer(v, "difficulty", 0) for v in rule["difficulties"])
                        requirements.append(rule)
                    item["required"] = requirements
            items[key] = item
    return {"schemaVersion": 1, "items": items}


def _game(data: Row) -> Row:
    # Do not let fetch clocks churn otherwise identical immutable objects.
    # Preserve all three version registries independently (including order).
    metadata = {}
    for source in ("songs", "zetaraku", "dxrating"):
        for field, value in data[source].items():
            if field in {"songs", "tagSongs", "aliases", "updatedAt", "updateTime"}:
                continue
            if field == "versions":
                for row in rows(value, "versions"):
                    optional(row, "title abbr releaseDate")
                    if source == "songs":
                        integer(row.get("version"), "songs.versions")
                        optional(row, "id", int)
                    else:
                        text(row.get("version"), "versions")
                check(len({r["version"] for r in value}) == len(value), "duplicate versions")
                if source == "songs":
                    value = sorted(value, key=lambda r: r["version"])
            elif field in ("tags", "tagGroups", "genres"):
                value = sorted(rows(value, field), key=lambda r: integer(r.get("id"), field + ".id"))
            metadata[f"{source}:{field}"] = value
    return {"schemaVersion": 1, "metadata": metadata}


def build(datasets: dict[str, Any]) -> dict[str, Any]:
    """Build independently addressable public datasets from one complete release."""
    check(REQUIRED <= datasets.keys(), "missing dataset")
    check(all(isinstance(datasets[k], dict) for k in REQUIRED - {"music"}), "object dataset")
    for source in ("songs", "zetaraku", "plate", "dxrating"):
        validate_compatibility(source, datasets[source])
    # Facts below reuse native rows. Keep this snapshot independent of later
    # refreshes (and of any compatibility projections built by the publisher).
    datasets = deepcopy(datasets)
    links = {"schemaVersion": 1, "sources": {}, "sheets": {}, "records": {}, "aliases": {},
             "tags": {}, "unmatchedTags": {}, "conflicts": {}}
    catalog = _catalog(datasets, links)
    _annotations(datasets, catalog, links)
    result = {"catalog": catalog, "links": links, "fitting": _fitting(datasets, links),
              "collections": _collections(datasets, catalog, links), "game": _game(datasets)}
    check(datasets.keys().isdisjoint(result), "dataset name collision")
    return result
