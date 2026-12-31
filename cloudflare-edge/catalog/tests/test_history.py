"""Exercise the public SQLite handoff with small, synthetic releases."""

from contextlib import closing
from copy import deepcopy
import json
import sqlite3

import pytest

from starfold_catalog import history
from starfold_catalog.canonical import build
from starfold_catalog.projections import COLLECTIONS


def release():
    return {
        **{key: {name: []} for key, name in COLLECTIONS.items()},
        "songs": {"songs": [{"id": 12, "title": "AT", "genre": "maimai", "artist": "A", "bpm": 100,
                             "version": 26000, "difficulties": {"standard": [], "dx": [
                                 {"type": "dx", "difficulty": 0, "level": "3", "level_value": 3.1}]}}],
                  "versions": [{"id": 25, "title": "New", "version": 26000}]},
        "music": [{"id": "10012", "title": "AT", "type": "DX", "level": ["3"], "ds": [3.1],
                   "cids": [123], "charts": [{"notes": [5, 4, 3, 2, 1]}],
                   "basic_info": {"artist": "A", "genre": "舞萌"}}],
        "stats": {"charts": {"10012": [{"cnt": 5, "fit_diff": 3.2, "avg_dx": 10.1}]},
                  "diff_data": {"3": {"achievements": 95.1}}},
        "aliases": {"aliases": [{"song_id": 12, "aliases": ["a", "b"]}]},
        "dxrating": {"versions": [{"version": "old"}, {"version": "new"}],
                     "songs": [{"id": "ds1", "title": "AT", "artist": "A", "category": "maimai",
                                "imageName": "at",
                                "sheets": [{"id": "sheet1", "type": "dx", "difficulty": "basic", "level": "3",
                                            "internalId": 10012, "multiverInternalLevelValue": {"old": 3.3},
                                            "internalLevelValue": 3.2, "serverIds": ["jp"]}]}]},
        "zetaraku": {"versions": [{"version": "old"}, {"version": "new"}],
                     "songs": [{"songId": "AT", "title": "AT", "artist": "A", "category": "maimai",
                                "imageName": "at.png", "version": "old",
                                "sheets": [{"type": "dx", "difficulty": "basic", "level": "3",
                                            "internalLevelValue": 3.2, "regions": {"jp": True, "intl": True}}]}]},
        "icon": {"icons": [{"id": 3, "name": "Test icon"}]},
        "plate": {"plates": [{"id": 1, "name": "覇者", "genre": "実績", "required": [
            {"songs": [{"id": 12, "type": "dx"}, {"id": 13, "type": "dx"}]}]}]},
    }


def save(db, data, version):
    return history.update(db, data, build(data), version)


def query(db, statement, args=()):
    with closing(sqlite3.connect(db)) as conn:
        return conn.execute(statement, args).fetchall()


def test_first_snapshot_is_structured_indexed_and_replayable(tmp_path):
    db = tmp_path / "fresh" / "history.sqlite"
    data = release()
    start = save(db, data, 100)
    assert start["added"] == start["current"] > 0
    assert start["bytes"] == db.stat().st_size
    assert query(db, "SELECT song_id,artist,title FROM songs") == [("s:12", "A", "AT")]
    assert query(db, "SELECT song_id,type,record_index FROM charts") == [("s:12", "dx", 0)]
    assert query(db, "SELECT tap,hold,slide,touch,break_count,total FROM charts "
                     "WHERE record_id=10012 AND record_index=0") == [(5, 4, 3, 2, 1, 15)]
    assert query(db, "SELECT target_id FROM source_links WHERE source_id='music:123'") == [("s:12/dx/0",)]
    assert query(db, "SELECT region,constant FROM regions ORDER BY region") == [
        ("cn", 3.1), ("intl", 3.2), ("jp", 3.2)]
    assert query(db, "SELECT version,constant FROM chart_versions") == [("old", 3.3)]
    assert query(db, "SELECT name FROM aliases ORDER BY name") == [("a",), ("b",)]
    assert query(db, "SELECT kind,id,name FROM collections ORDER BY kind") == [
        ("icon", 3, "Test icon"), ("plate", 1, "覇者")]
    assert query(db, "SELECT chart_id,avg_dx FROM fitting") == [("s:12/dx/0", 10.1)]
    assert query(db, "SELECT count(*) FROM pragma_index_list('facts')")[0][0] >= 3
    original = db.read_bytes()
    data["aliases"]["aliases"][0]["aliases"].reverse()
    data["dxrating"]["updatedAt"] = "different clock"
    assert save(db, data, 100)["added"] == 0
    assert db.read_bytes() == original
    assert save(db, data, 200)["changed"] == 0
    assert query(db, "SELECT count(*) FROM facts") == [(start["current"],)]
    assert query(db, "SELECT version FROM stat_releases") == [(100,)]
    assert list(db.parent.iterdir()) == [db]


def test_only_changed_facts_age_and_removal_then_reappearance_is_a_gap(tmp_path):
    db = tmp_path / "history.sqlite"
    data = release()
    save(db, data, 1)
    data["stats"]["charts"]["10012"][0]["avg_dx"] = 13
    data["icon"]["icons"].clear()
    result = save(db, data, 2)
    assert (result["changed"], result["removed"], result["added"]) == (1, 1, 0)
    assert query(db, "SELECT kind FROM collections") == [("plate",)]
    assert query(db, "SELECT body->>'avg_dx' FROM facts "
                     "WHERE kind='stats' AND source='charts' AND until=2") == [(10.1,)]
    data["icon"]["icons"].append({"id": 3, "name": "Test icon"})
    assert save(db, data, 3)["added"] == 1
    assert query(db, "SELECT since,until FROM facts WHERE kind='collection' AND source='icon' ORDER BY since") == [
        (1, 2), (3, None)]
    assert query(db, "SELECT version,kind,action FROM changes WHERE version>1 ORDER BY version,kind") == [
        (2, "collection", "removed"), (2, "stats", "changed"), (3, "collection", "added")]
    assert query(db, "PRAGMA integrity_check") == [("ok",)]


def test_historical_constant_correction_changes_only_that_version(tmp_path):
    db = tmp_path / "history.sqlite"
    data = release()
    history_map = data["dxrating"]["songs"][0]["sheets"][0]["multiverInternalLevelValue"]
    history_map["first"] = 3.5
    save(db, data, 1)
    history_map["old"] = 3.4
    assert save(db, data, 2)["changed"] == 1
    assert query(db, "SELECT kind,entity,source FROM changes WHERE version=2") == [
        ("dxrating_constant", "s:12/dx/0", "old")]
    assert query(db, "SELECT version,constant FROM chart_versions ORDER BY version") == [
        ("first", 3.5), ("old", 3.4)]


def test_version_order_is_replayable_and_changes_without_rewriting_version_rows(tmp_path):
    db = tmp_path / "history.sqlite"
    data = release()
    save(db, data, 1)
    before = db.read_bytes()
    stale = build(data)
    for source in ("zetaraku", "dxrating"):
        data[source]["versions"].reverse()
    with pytest.raises(ValueError, match="version coverage"):
        history.update(db, data, stale, 2)
    with pytest.raises(ValueError, match="version reused"):
        save(db, data, 1)
    assert db.read_bytes() == before
    assert save(db, data, 2)["changed"] == 2
    assert query(db, "SELECT source,kind FROM changes WHERE version=2 ORDER BY source") == [
        ("dxrating", "version_order"), ("zetaraku", "version_order")]
    for source in ("zetaraku", "dxrating"):
        assert query(db, "SELECT since,until,body FROM facts WHERE kind='version_order' "
                         "AND source=? ORDER BY since", (source,)) == [
            (1, 2, '["old","new"]'), (2, None, '["new","old"]')]
    assert query(db, "SELECT count(*) FROM facts WHERE kind='version' AND since>1") == [(0,)]
    assert save(db, data, 2)["changed"] == 0


def archived_release():
    data = release()
    archive = data["songs-all"] = deepcopy(data["songs"])
    archive["genres"] = [{"id": i, "title": name, "genre": name}
                         for i in (104, 105, 106) for name in ("original", "retired")]
    archive["versions"].append({"id": 14, "title": "Other", "version": 20500})
    archive["songs"][0]["disabled"] = True
    data["songs"]["songs"][0].update(id=30, title="Live")
    archive["songs"].extend(deepcopy(data["songs"]["songs"]))
    data["zetaraku"]["songs"][0]["sheets"][0]["regions"]["cn"] = True
    return data


def test_archive_has_independent_registry_preserves_genre_ties_and_survives_missing_feed(tmp_path):
    db = tmp_path / "history.sqlite"
    data = archived_release()
    save(db, data, 1)
    archive = data.pop("songs-all")
    assert query(db, "SELECT source,version FROM versions WHERE version='20500'") == [("songs-all", "20500")]
    assert query(db, "SELECT body FROM current_facts WHERE source='songs-all' AND kind='version_order'") == [
        ("[20500,26000]",)]
    genres, = query(db, "SELECT body FROM current_facts WHERE source='songs-all' AND entity='genres'")
    assert json.loads(genres[0]) == archive["genres"]
    assert query(db, "SELECT entity,body->>'disabled' FROM current_facts WHERE kind='archived_song'") == [("12", 1)]
    assert query(db, "SELECT source,available,constant FROM regions WHERE chart_id='s:12/dx/0' AND region='cn'") == [
        ("songs", 0, None)]
    assert query(db, "SELECT conflicts FROM charts WHERE chart_id='s:12/dx/0'") == [('["regions.cn"]',)]
    data["stats"]["charts"]["10012"][0]["cnt"] += 1
    result = save(db, data, 2)
    assert (result["added"], result["removed"], result["changed"]) == (0, 0, 1)
    assert query(db, "SELECT DISTINCT since,until FROM facts WHERE source='songs-all'") == [(1, None)]
    archive["versions"].reverse()
    archive["genres"].reverse()
    archive["songs"].reverse()
    data["songs-all"] = archive
    assert save(db, data, 2)["changed"] == 0
    archive["versions"][0]["title"] = "Corrected"
    assert save(db, data, 3)["changed"] == 1
    assert query(db, "SELECT kind,entity,source FROM changes WHERE version=3") == [("version", "20500", "songs-all")]


def test_archive_downgrade_is_atomic_but_a_real_return_can_leave_the_archive(tmp_path):
    db = tmp_path / "history.sqlite"
    data = archived_release()
    save(db, data, 1)
    before = db.read_bytes()
    with pytest.raises(ValueError, match="songs-all history lost"):
        save(db, {**data, "songs-all": data["songs"]}, 2)
    assert db.read_bytes() == before
    returning = data["songs-all"]["songs"][0]
    data["songs"]["songs"].append(dict(returning, disabled=False))
    save(db, data, 2)
    assert query(db, "SELECT entity,since,until FROM facts WHERE kind='archived_song'") == [("12", 1, 2)]
    assert query(db, "SELECT available FROM regions WHERE chart_id='s:12/dx/0' AND region='cn'") == [(1,)]


def test_verified_content_rollback_closes_archive_interval_and_replays_identically(tmp_path):
    db = tmp_path / "history.sqlite"
    original = archived_release()
    normalized = build(original)
    save(db, original, 100)
    latest = deepcopy(original)
    extra = dict(latest["songs-all"]["songs"][0], id=1321, title="Retired")
    latest["songs-all"]["songs"].append(extra)
    assert save(db, latest, 101)["added"] == 1
    before = db.read_bytes()
    with pytest.raises(ValueError, match="songs-all history lost"):
        history.update(db, original, normalized, 102)
    for version, flag, reason in ((100, True, "version rollback"), (101, True, "version reused"),
                                  (102, 1, "history.rollback"), (102, "yes", "history.rollback")):
        with pytest.raises(ValueError, match=reason):
            history.update(db, original, normalized, version, rollback=flag)
    assert db.read_bytes() == before

    result = history.update(db, original, normalized, 102, rollback=True)
    assert (result["added"], result["changed"], result["removed"]) == (0, 0, 1)
    assert query(db, "SELECT entity,since,until FROM facts WHERE kind='archived_song' ORDER BY since") == [
        ("12", 100, None), ("1321", 101, 102)]
    assert query(db, "SELECT action,version FROM changes WHERE kind='archived_song' AND entity='1321' "
                     "ORDER BY version") == [("added", 101), ("removed", 102)]
    assert query(db, "SELECT entity FROM current_facts WHERE kind='archived_song'") == [("12",)]
    assert json.loads(query(db, "SELECT body FROM facts WHERE kind='archived_song' AND entity='1321'")[0][0]) == extra
    restored = db.read_bytes()
    assert history.update(db, original, normalized, 102, rollback=True)["removed"] == 0
    assert db.read_bytes() == restored

    # Recovery from the preceding checkpoint must reproduce the signed file.
    replay = tmp_path / "replayed.sqlite"
    replay.write_bytes(before)
    assert history.update(replay, original, normalized, 102, rollback=True) == result
    assert replay.read_bytes() == restored
    assert save(db, latest, 103)["added"] == 1
    assert query(db, "SELECT since,until FROM facts WHERE kind='archived_song' AND entity='1321' ORDER BY since") == [
        (101, 102), (103, None)]


def test_invalid_releases_and_failed_writes_leave_prior_snapshot_intact(tmp_path, monkeypatch):
    db = tmp_path / "history.sqlite"
    data = release()
    save(db, data, 10)
    previous = db.read_bytes()
    data["stats"]["charts"]["10012"][0]["cnt"] = 72
    for version in (True, 0, -1, 2**63, 9, 10):
        with pytest.raises(ValueError):
            save(db, data, version)
    with pytest.raises(ValueError):
        history.update(db, {k: v for k, v in data.items() if k != "icon"}, build(data), 11)
    assert db.read_bytes() == previous

    def fail_after_write(connection, version):
        assert connection.execute("SELECT cnt FROM fitting").fetchone()[0] == 72
        raise sqlite3.OperationalError("synthetic interrupted commit")

    with monkeypatch.context() as patch:
        patch.setattr(history, "_retain_stats", fail_after_write)
        with pytest.raises(sqlite3.OperationalError):
            save(db, data, 11)
    assert query(db, "SELECT version FROM state") == [(10,)]
    assert query(db, "SELECT cnt FROM fitting") == [(5,)]
    assert save(db, data, 11)["changed"] == 1


def test_stats_bound_counts_only_changes_and_keeps_cross_window_intervals(tmp_path, monkeypatch):
    monkeypatch.setattr(history, "STAT_RELEASES", 3)
    db = tmp_path / "history.sqlite"
    data = release()
    for version in range(1, 10):
        if version % 2:
            data["stats"]["charts"]["10012"][0]["cnt"] = version
        data["icon"]["icons"][0]["name"] = f"icon {version}"
        result = save(db, data, version)
    assert (result["statsSince"], result["pruned"]) == (5, 1)
    assert query(db, "SELECT version FROM stat_releases ORDER BY version") == [(5,), (7,), (9,)]
    assert query(db, "SELECT since FROM facts WHERE kind='stats' AND source='charts' ORDER BY since") == [
        (5,), (7,), (9,)]
    assert query(db, "SELECT since FROM facts WHERE kind='stats' AND source='levels'") == [(1,)]
    assert query(db, "SELECT action FROM changes WHERE kind='stats' AND version=5") == [("changed",)]
    assert query(db, "SELECT count(*) FROM facts WHERE kind='collection'") == [(10,)]
    assert query(db, "SELECT count(*) FROM facts WHERE kind='chart'") == [(1,)]


def test_reject_partial_history_projection_and_size_overflow(tmp_path, monkeypatch):
    db = tmp_path / "history.sqlite"
    data = release()
    save(db, data, 1)
    original = db.read_bytes()
    for section, table in (("fitting", "charts"), ("catalog", "charts"), ("catalog", "songs"),
                           ("collections", "items"), ("links", "sources")):
        truncated = build(data)
        truncated[section][table].clear()
        with pytest.raises(ValueError, match="coverage"):
            history.update(db, data, truncated, 2)
    monkeypatch.setattr(history, "MAX_BYTES", db.stat().st_size)
    data["icon"]["icons"][0]["description"] = "a" * (2 * db.stat().st_size)
    with pytest.raises(sqlite3.OperationalError, match="full"):
        save(db, data, 2)
    assert db.read_bytes() == original
