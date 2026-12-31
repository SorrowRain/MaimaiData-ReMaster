"""Single-file, single-writer SQLite history for the normalized public feeds.

Every fact has a half-open lifetime [since, until). To read a historical snapshot
use `since <= :v AND (until IS NULL OR :v < until)`. Null until means current.
For each source, `version_order` stores the ordered keys of its `version` rows.
The optional songs-all archive also keeps `archived_song` rows and the full
genres array in `metadata`. Neither participates in playable chart lookups.
Changing stats releases have a short rolling window. Archive the previous file
before rotation if older observations are required. Durable facts are never
silently pruned: archive and seed a new shard before the file cap is reached.
"""

from __future__ import annotations

import json
import sqlite3
from collections.abc import Iterator
from contextlib import closing
from pathlib import Path
from typing import Any

from .projections import COLLECTIONS, REQUIRED, Row, check, integer, rows, text

Fact = tuple[str, str, str, Any]
STAT_RELEASES = 16
MAX_BYTES = 192 * 1024**2
SCHEMA = """
PRAGMA user_version = 1;
CREATE TABLE state (id INTEGER PRIMARY KEY CHECK(id = 1), version INTEGER NOT NULL);
INSERT INTO state VALUES (1, 0);
CREATE TABLE stat_releases (version INTEGER PRIMARY KEY);
CREATE TABLE facts (
    kind TEXT NOT NULL, entity TEXT NOT NULL, source TEXT NOT NULL,
    since INTEGER NOT NULL, until INTEGER CHECK(until > since), prior INTEGER CHECK(prior < since),
    body TEXT NOT NULL CHECK(json_valid(body)),
    PRIMARY KEY(kind, entity, source, since)
) WITHOUT ROWID;
CREATE UNIQUE INDEX active ON facts(kind, entity, source) WHERE until IS NULL;
CREATE INDEX introduced ON facts(since);
CREATE INDEX retired ON facts(until) WHERE until IS NOT NULL;
CREATE INDEX by_record ON facts(body->>'recordId',body->>'recordIndex')
    WHERE kind='chart' AND until IS NULL;
CREATE VIEW current_facts AS SELECT * FROM facts WHERE until IS NULL;
CREATE VIEW changes AS
    SELECT kind,entity,source,since AS version,
           CASE WHEN prior IS NULL THEN 'added' ELSE 'changed' END AS action,body FROM facts
    UNION ALL
    SELECT kind,entity,source,until,'removed',NULL FROM facts f
    WHERE until IS NOT NULL AND NOT EXISTS(SELECT 1 FROM facts n WHERE (n.kind,n.entity,n.source,n.since)
        = (f.kind,f.entity,f.source,f.until));

CREATE VIEW songs AS SELECT entity AS song_id, body->>'title' AS title, body->>'artist' AS artist,
    body->>'genre' AS genre, body->>'bpm' AS bpm, body->'tracks' AS tracks
    FROM current_facts WHERE kind='song';
CREATE VIEW charts AS SELECT entity AS chart_id,body->>'songId' AS song_id,body->>'type' AS type,
    body->>'recordId' AS record_id,body->>'recordIndex' AS record_index,body->>'notesSource' AS notes_source,
    body->>'$.notes.tap' AS tap,body->>'$.notes.hold' AS hold,body->>'$.notes.slide' AS slide,
    body->>'$.notes.touch' AS touch,body->>'$.notes.break' AS break_count,body->>'$.notes.total' AS total,
    body->'conflicts' AS conflicts
    FROM current_facts WHERE kind='chart';
CREATE VIEW regions AS SELECT f.entity AS chart_id, r.key AS region, r.value->>'available' AS available,
    r.value->>'level' AS level,r.value->>'constant' AS constant,r.value->>'version' AS version,
    r.value->>'source' AS source
    FROM current_facts f,json_each(f.body,'$.regions') r WHERE f.kind='chart';
CREATE VIEW chart_versions AS SELECT entity AS chart_id, source AS version, body->>'$' AS constant
    FROM current_facts WHERE kind='dxrating_constant';
CREATE VIEW versions AS SELECT source,entity AS version,body FROM current_facts WHERE kind='version';
CREATE VIEW source_links AS SELECT entity AS source_id,body->>'$' AS target_id,kind
    FROM current_facts WHERE kind IN ('sources','sheets');
CREATE VIEW fitting AS SELECT entity AS chart_id, body->>'fit_diff' AS fit_diff, body->>'cnt' AS cnt,
    body->>'avg' AS avg, body->>'avg_dx' AS avg_dx, body->>'std_dev' AS std_dev,
    body->>'diff' AS diff, body->'dist' AS dist, body->'fc_dist' AS fc_dist
    FROM current_facts WHERE kind='stats' AND source='charts';
CREATE VIEW aliases AS SELECT f.entity AS source_id, f.body->>'songId' AS song_id, n.value AS name
    FROM current_facts f,json_each(f.body,'$.names') n WHERE f.kind='aliases';
CREATE VIEW collections AS SELECT entity,source AS kind,body->>'id' AS id,
    coalesce(body->>'name',body->>'title') AS name,body->>'genreId' AS genre_id,body
    FROM current_facts WHERE kind='collection';
"""

# The staging tables live only for the duration of this connection. Carry
# primary keys through the diff, without duplicating payloads in another table.
DELTA = """
CREATE TEMP TABLE delta AS
SELECT n.kind,n.entity,n.source,f.since,1 AS present
FROM incoming n LEFT JOIN current_facts f USING(kind,entity,source)
WHERE f.since IS NULL OR f.body != n.body
UNION ALL
SELECT f.kind,f.entity,f.source,f.since,0 FROM current_facts f
LEFT JOIN incoming n USING(kind,entity,source) WHERE n.kind IS NULL
"""


def _versions(source: str, versions: list[Row]) -> Iterator[Fact]:
    # A reorder changes the adjacent-version lookup without changing any
    # version's fields. Keep order separately so it costs only one revision.
    yield "version_order", "versions", source, [row["version"] for row in versions]
    for version in versions:
        yield "version", str(version["version"]), source, version


def _archive(raw: Row) -> Iterator[Fact]:
    # LXNS all=true has its own versions and genres. Some genre IDs have
    # multiple distinct names. Preserve every declaration, including ties.
    data = raw["songs-all"]
    check(isinstance(data, dict), "songs-all")
    versions = rows(data.get("versions"), "songs-all.versions")
    yield from _versions("songs-all", sorted(versions, key=lambda v: integer(v.get("version"), "version")))
    if "genres" in data:
        genres = rows(data["genres"], "songs-all.genres")
        yield "metadata", "genres", "songs-all", sorted(
            genres, key=lambda g: (integer(g.get("id"), "genre.id"), text(g.get("genre"), "genre")))
    live = {song["id"] for song in raw["songs"]["songs"]}
    for song in rows(data.get("songs"), "songs-all.songs"):
        sid = integer(song.get("id"), "songs-all.id")
        if sid not in live:
            yield "archived_song", str(sid), "songs-all", song


def _facts(raw: Row, normalized: Row) -> Iterator[Fact]:
    for kind in ("song", "chart"):
        for key, row in normalized["catalog"][kind + "s"].items():
            yield kind, key, "", {k: v for k, v in row.items() if k != "sources"}
            for source, fact in row["sources"].items():
                if kind == "chart" and source == "dxrating" and "multiverInternalLevelValue" in fact:
                    # A correction to one past version must not re-archive the
                    # sheet or all other historical constants with it.
                    fact = dict(fact)
                    for version, constant in fact.pop("multiverInternalLevelValue").items():
                        yield "dxrating_constant", key, version, constant
                yield kind + "_source", key, source, fact
    for key, value in normalized["collections"]["items"].items():
        yield "collection", key, key.partition(":")[0], value
    for key, value in normalized["game"]["metadata"].items():
        source, _, name = key.partition(":")
        if name == "versions":
            yield from _versions(source, value)
        else:
            yield "metadata", name, source, value
    if "songs-all" in raw:
        yield from _archive(raw)
    for section in ("sources", "sheets", "records", "aliases", "tags", "unmatchedTags", "conflicts"):
        for key, value in normalized["links"][section].items():
            yield section, key, "", value
    for section in ("charts", "levels", "slots", "unmatched"):
        for key, value in normalized["fitting"][section].items():
            yield "stats", key, section, value


def _stage(db: sqlite3.Connection, raw: Row, normalized: Row, *, rollback: bool) -> None:
    check(REQUIRED <= raw.keys(), "incomplete history release")
    for name in ("catalog", "collections", "game", "fitting", "links"):
        check(normalized.get(name, {}).get("schemaVersion") == 1, f"{name}.schemaVersion")
    # Missing a whole feed must not turn a failed fetch into a mass deletion.
    catalog = normalized["catalog"]
    sources = normalized["links"]["sources"]
    count = len(raw["music"]) + sum(len(raw[k]["songs"]) for k in ("songs", "zetaraku", "dxrating"))
    check(count == len(sources) and set(sources.values()) == catalog["songs"].keys(), "history song coverage")
    chart_ids = {key for song in catalog["songs"].values() for track in song["tracks"].values()
                 for key in track["charts"].values()}
    check(chart_ids == catalog["charts"].keys(), "history chart coverage")
    check(sum(len(raw[k][field]) for k, field in COLLECTIONS.items())
          == len(normalized["collections"]["items"]), "history collection coverage")
    for source in ("songs", "zetaraku", "dxrating"):
        versions = raw[source].get("versions")
        if source == "songs" and versions is not None:
            versions = sorted(versions, key=lambda row: row["version"])
        check(normalized["game"]["metadata"].get(f"{source}:versions") == versions, "history version coverage")
    fitting = normalized["fitting"]
    observed = raw["stats"]["charts"]
    check({k: len(v) for k, v in observed.items()} == fitting["slots"]
          and sum(bool(item) for values in observed.values() for item in values)
          == len(fitting["charts"]) + len(fitting["unmatched"]), "history stats coverage")
    db.execute("""CREATE TEMP TABLE incoming (
        kind TEXT, entity TEXT, source TEXT, body TEXT NOT NULL,
        PRIMARY KEY(kind, entity, source)) WITHOUT ROWID""")
    batch = ((kind, key, source, json.dumps(value, sort_keys=True, separators=(",", ":"),
                                           ensure_ascii=False, allow_nan=False))
             for kind, key, source, value in _facts(raw, normalized))
    db.executemany("INSERT INTO incoming VALUES(?,?,?,?)", batch)
    if "songs-all" not in raw:
        # A release with only the 12 client feeds has no new observation
        # about the archive. Keep the original open intervals intact.
        db.execute("""INSERT INTO incoming SELECT kind,entity,source,body FROM current_facts
                    WHERE source='songs-all' AND kind IN ('archived_song','version','version_order','metadata')""")
    db.execute(DELTA)
    if not rollback:
        # During an ordinary refresh, only reactivation can remove an archive
        # identity. A signed rollback closes intervals at its new release ID.
        removed = {int(row[0]) for row in db.execute(
            "SELECT entity FROM delta WHERE kind='archived_song' AND NOT present")}
        check(removed <= {song["id"] for song in raw["songs"]["songs"]}, "songs-all history lost")


def _retain_stats(db: sqlite3.Connection, version: int) -> int:
    if not db.execute("SELECT 1 FROM delta WHERE kind='stats' LIMIT 1").fetchone():
        return 0
    db.execute("INSERT INTO stat_releases VALUES(?)", (version,))
    db.execute("""DELETE FROM stat_releases WHERE version IN
                (SELECT version FROM stat_releases ORDER BY version DESC LIMIT -1 OFFSET ?)""",
               (STAT_RELEASES,))
    # An unchanged fact can span the entire window. Only delete closed
    # intervals which cannot be visible at any retained observation.
    return db.execute("""DELETE FROM facts WHERE kind='stats' AND until <=
                       (SELECT min(version) FROM stat_releases)""").rowcount


def update(path: Path, datasets: dict[str, Any], normalized: dict[str, Any], version: int,
           *, rollback: bool = False) -> dict[str, int]:
    """Advance a release. Only the publisher may authorize a verified rollback.

    Restoring older content still uses a new, increasing publication version.
    Matching replays are no-ops, including replays of a rollback.
    """
    check(type(rollback) is bool, "history.rollback")
    check(type(version) is int and 0 < version < 2**63, "history.version")
    check(not path.exists() or path.stat().st_size <= MAX_BYTES, "history needs new shard")
    path.parent.mkdir(parents=True, exist_ok=True)
    with closing(sqlite3.connect(path)) as db, db:
        db.execute("PRAGMA temp_store=MEMORY")
        page = db.execute("PRAGMA page_size").fetchone()[0]
        db.execute(f"PRAGMA max_page_count={MAX_BYTES // page}")
        schema = db.execute("PRAGMA user_version").fetchone()[0]
        check(schema in (0, 1), "history schema")
        db.executescript("BEGIN IMMEDIATE; " + (SCHEMA if not schema else ""))
        previous = db.execute("SELECT version FROM state WHERE id=1").fetchone()[0]
        check(version >= previous, "history version rollback")
        _stage(db, datasets, normalized, rollback=rollback)
        added, changed, removed = db.execute("""
            SELECT count(*) FILTER(WHERE since IS NULL),
                   count(*) FILTER(WHERE since IS NOT NULL AND present),
                   count(*) FILTER(WHERE NOT present) FROM delta""").fetchone()
        check(version != previous or not (added or changed or removed), "history version reused")
        if version > previous:
            db.execute("""UPDATE facts SET until=? WHERE (kind,entity,source,since) IN
                        (SELECT kind,entity,source,since FROM delta WHERE since IS NOT NULL)""", (version,))
            db.execute("""INSERT INTO facts
                        SELECT n.kind,n.entity,n.source,?,NULL,d.since,n.body
                        FROM delta d JOIN incoming n USING(kind,entity,source)""", (version,))
            db.execute("UPDATE state SET version=? WHERE id=1", (version,))
        pruned = _retain_stats(db, version)
        floor = db.execute("SELECT min(version) FROM stat_releases").fetchone()[0]
        size = db.execute("PRAGMA page_count").fetchone()[0] * page
        return {"version": version, "added": added, "changed": changed, "removed": removed,
                "current": db.execute("SELECT count(*) FROM incoming").fetchone()[0],
                "pruned": pruned, "statsSince": floor or 0, "bytes": size,
                "archiveSoon": int(size >= 3 * MAX_BYTES // 4)}
