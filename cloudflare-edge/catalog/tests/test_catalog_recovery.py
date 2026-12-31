"""Failure injection against signed releases on the in-memory object store."""

import gzip
import json

import pytest
from PIL import Image

from starfold_catalog import feeds, projections, publish, release, snapshot
from starfold_catalog.objects import OBJECTS, as_json, object_name
from starfold_catalog.storage import PRIVATE, PUBLIC
from test_canonical import domestic, overseas, sample
from test_publish import signed_world as signed_world


def aliases(ids, name="alias"):
    # Keep enough unrelated upstream entries to pass the real identity floor.
    return {"aliases": [{"song_id": n, "aliases": [name]} for n in [*ids, *range(800000, 800850)]]}


def stats():
    charts = {str(i): [{"fit_diff": 4.5}] * 4 + [{}] for i in range(1, 1201)}
    charts["11422"] = [{"fit_diff": 4.2}]
    return {"charts": charts, "diff_data": {str(i): {} for i in range(20)}}


@pytest.fixture
def catalog(signed_world, monkeypatch):
    validate = feeds.validate

    def validate_small(key, value, old=None, **options):
        if key == "aliases" or (key == "stats" and len(value["charts"]) >= 1200):
            return validate(key, value, old, **options)
        # Retain converted-row and version guards for the small companion feeds.
        projections.validate_compatibility(key, value, old)
        return feeds.count(key, value)

    monkeypatch.setattr(feeds, "validate", validate_small)
    (signed_world.input / "aliases.json").write_bytes(as_json(aliases([1422])))
    return signed_world


def two_releases(w):
    first = w.run(bootstrap=True)["version"]
    (w.input / "aliases.json").write_bytes(as_json(aliases([1422], "changed")))
    w.run()
    current = w.head()
    public = PUBLIC, OBJECTS + object_name(current.payload["datasets"]["aliases"])
    private = PRIVATE, snapshot.raw_path("aliases", current.record["sources"]["aliases"])
    return first, public, private


@pytest.mark.parametrize("damage", ["missing", "wrong-digest"])
def test_rollback_uses_verified_private_baseline_when_live_object_breaks(catalog, damage):
    first, public, _ = two_releases(catalog)
    files = catalog.r2.client.files
    raw, tag = files.pop(public)
    if damage == "wrong-digest":
        files[public] = (raw.replace(b"changed", b"corrupt"), tag)
    assert catalog.run(rollback=first)["action"] == "rollback"
    restored = catalog.head()
    assert restored.record["rollbackOf"] == first
    assert catalog.r2.read_object(restored.payload["datasets"]["aliases"]) == as_json(aliases([1422]))


def test_signed_rollback_can_predate_a_large_alias_expansion(catalog):
    path = catalog.input / "aliases.json"
    original = aliases([1422, *range(1, 50)])
    expanded = aliases([1422, *range(1, 151)])
    path.write_bytes(as_json(original))
    first = catalog.run(bootstrap=True)["version"]
    path.write_bytes(as_json(expanded))
    catalog.run()
    path.write_bytes(as_json(original))
    with pytest.raises(ValueError, match="lost over 10%"):
        catalog.run()
    assert catalog.run(rollback=first)["action"] == "rollback"
    assert catalog.head().payload["datasets"]["aliases"]["count"] == 900
    with pytest.raises(ValueError, match="rollback coverage"):
        feeds.validate("aliases", original, aliases(range(1, 1001)), rollback=True)


def test_rollback_recovers_missing_live_stats_with_real_coverage_gates(catalog):
    path = catalog.input / "stats.json"
    data = stats()
    path.write_bytes(as_json(data))
    first = catalog.run(bootstrap=True)["version"]
    data["charts"]["1"][0] = {"fit_diff": 4.7}
    path.write_bytes(as_json(data))
    catalog.run()
    del catalog.r2.client.files[PUBLIC, OBJECTS + object_name(catalog.head().payload["datasets"]["stats"])]
    assert catalog.run(rollback=first)["action"] == "rollback"
    assert catalog.r2.read_object(catalog.head().payload["datasets"]["stats"]) == as_json(stats())


@pytest.mark.parametrize("damage", ["missing", "wrong-digest", "schema-drift"])
def test_rollback_requires_both_signed_digests_for_private_fallback(catalog, monkeypatch, damage):
    first, public, private = two_releases(catalog)
    files = catalog.r2.client.files
    del files[public]
    if damage == "missing":
        del files[private]
    elif damage == "wrong-digest":
        files[private] = gzip.compress(as_json(aliases([1422], "tamper"))), "bad"
    else:
        parse = feeds.parse

        def changed_projection(key, raw):
            if key == "aliases" and b"changed" in raw:
                return aliases([1422], "new schema")
            return parse(key, raw)

        monkeypatch.setattr(feeds, "parse", changed_projection)
    before = catalog.head().version
    with pytest.raises(ValueError, match="Missing source|Corrupt source|Object integrity"):
        catalog.run(rollback=first)
    assert catalog.head().version == before


@pytest.mark.parametrize("publish_change", [False, True])
def test_exact_input_repairs_missing_archive_without_changing_source_identity(catalog, publish_change):
    catalog.run(bootstrap=True)
    first = catalog.head()
    ref = first.record["sources"]["dxrating"]
    key = PRIVATE, snapshot.raw_path("dxrating", ref)
    del catalog.r2.client.files[key]
    if publish_change:
        (catalog.input / "aliases.json").write_bytes(as_json(aliases([1422], "changed")))
    preview = catalog.run(dry_run=True)
    assert preview["archiveRepairs"] == ["dxrating"] and key not in catalog.r2.client.files
    report = catalog.run()
    assert report["archiveRepairs"] == ["dxrating"] and not report["clockOnly"]
    assert report["changedFeeds"] == (["aliases"] if publish_change else [])
    assert report["action"] == ("published" if publish_change else "unchanged")
    assert (catalog.head().version > first.version) == publish_change
    assert catalog.head().record["sources"]["dxrating"] == ref
    assert snapshot.read_raw(catalog.r2, "dxrating", ref) == (catalog.input / "dxrating.json").read_bytes()
    assert not catalog.run()["archiveRepairs"]
    if publish_change:
        assert catalog.run(rollback=first.version)["action"] == "rollback"


def test_unchanged_archive_repair_is_budgeted_and_cannot_overwrite_a_racing_object(catalog, monkeypatch):
    catalog.run(bootstrap=True)
    ref = catalog.head().record["sources"]["aliases"]
    key = PRIVATE, snapshot.raw_path("aliases", ref)
    files = catalog.r2.client.files
    del files[key]
    with monkeypatch.context() as patch:
        patch.setattr(publish, "RECOVERY_BUDGET", sum(len(data) for data, _ in files.values()))
        with pytest.raises(ValueError, match="Storage budget"):
            catalog.run()
    assert key not in files
    put = catalog.r2.put

    def race(bucket, path, *args, **kwargs):
        if (bucket, path) == key:
            files[key] = b"other", "different"
        return put(bucket, path, *args, **kwargs)

    monkeypatch.setattr(catalog.r2, "put", race)
    with pytest.raises(RuntimeError, match="Concurrent"):
        catalog.run()
    assert files[key] == (b"other", "different")


@pytest.mark.parametrize("failure", ["corrupt", "unavailable", "clock-only", "changed"])
def test_bad_or_unrecoverable_base_does_not_advance_receipts_or_sign_deltas(catalog, failure):
    catalog.run(bootstrap=True)
    head = catalog.head()
    key = PRIVATE, snapshot.raw_path("dxrating", head.record["sources"]["dxrating"])
    files = catalog.r2.client.files
    del files[key]
    if failure == "corrupt":
        files[key] = b"not gzip", "bad"
    elif failure == "unavailable":
        (catalog.input / "fetch-status.json").write_bytes(as_json({"dxrating": False, "aliases": True}))
    else:
        data = catalog.feeds["dxrating"]
        data["updatedAt"] = "t1"
        if failure == "changed":
            data["futureField"] = "not a clock"
        (catalog.input / "dxrating.json").write_bytes(as_json(data))
    catalog.now += 7200
    before = dict(files)
    with pytest.raises(ValueError, match="source archive"):
        catalog.run()
    assert files == before


def test_repaired_base_still_restores_signed_clock_observation(catalog):
    catalog.run(bootstrap=True)
    ref = catalog.head().record["sources"]["dxrating"]
    key = PRIVATE, snapshot.raw_path("dxrating", ref)
    source = catalog.input / "dxrating.json"
    original = source.read_bytes()
    source.write_bytes(as_json({**catalog.feeds["dxrating"], "updatedAt": "t1"}))
    assert catalog.run()["clockOnly"] == ["dxrating"]
    path = f"observations/dxrating/{catalog.now}.json"
    event = release.open_record("observation", catalog.r2.require(PRIVATE, path), catalog.key.public_key())
    expected = source.read_bytes()
    del catalog.r2.client.files[key]
    source.write_bytes(original)
    assert catalog.run()["action"] == "unchanged"
    assert snapshot.restore_observation(catalog.r2, event) == expected


def test_bootstrap_refuses_well_populated_but_unmatched_aliases(catalog):
    (catalog.input / "aliases.json").write_bytes(as_json(aliases([])))
    with pytest.raises(ValueError, match="aliases.matches"):
        catalog.run(bootstrap=True)
    assert not catalog.r2.client.writes


def test_song_only_update_still_checks_retained_aliases(catalog):
    first = catalog.run(bootstrap=True)["version"]
    data = catalog.feeds["songs"]
    data["songs"][0]["id"] = 811
    (catalog.input / "songs.json").write_bytes(as_json(data))
    (catalog.input / "fetch-status.json").write_bytes(as_json({"songs": True, "music": True, "aliases": False}))
    with pytest.raises(ValueError, match="aliases.matches"):
        catalog.run()
    assert catalog.head().version == first


def test_utage_alias_fallback_counts_one_converted_row_per_song():
    data = sample()
    song = domestic(111422)
    song["difficulties"] = {"standard": [], "dx": [], "utage": [{"is_buddy": True}]}
    data["songs"]["songs"] = [song]
    assert projections._alias_matches(data) == 1
    data["aliases"] = aliases([111422, 1422])
    assert projections._alias_matches(data) == 1


def test_alias_coverage_checks_normal_publish_and_private_rollback_baseline(catalog):
    # 50 songs with SD+DX and one DX yield 101 converted rows. The small
    # change in source identity coverage passes the independent 90% gate.
    data = catalog.feeds["songs"]
    for n in range(1, 51):
        song = domestic(n, f"Track {n}")
        diffs = song["difficulties"]
        diffs["standard"] = [dict(diffs["dx"][0], type="standard")]
        data["songs"].append(song)
        Image.new("RGB", (16, 16), (n, 0, 0)).save(catalog.local / "jacket" / f"UI_Jacket_{n:06}.png")
    (catalog.input / "songs.json").write_bytes(as_json(data))
    path = catalog.input / "aliases.json"
    sparse = aliases(range(1, 26))
    full = aliases([1422, *range(1, 51)])
    assert feeds.validate("aliases", sparse, full)
    path.write_bytes(as_json(sparse))
    first = catalog.run(bootstrap=True)["version"]
    path.write_bytes(as_json(full))
    second = catalog.run()["version"]
    path.write_bytes(as_json(sparse))
    with pytest.raises(ValueError, match="aliases.matches"):
        catalog.run()
    del catalog.r2.client.files[PUBLIC, OBJECTS + object_name(catalog.head().payload["datasets"]["aliases"])]
    with pytest.raises(ValueError, match="aliases.matches"):
        catalog.run(rollback=first)
    assert catalog.head().version == second
    path.write_bytes(as_json(aliases([11422, *range(1, 26)])))
    assert catalog.run()["action"] == "published"  # 51 of 101, including the full DX ID


@pytest.mark.parametrize("key,field", [("dxrating", "updatedAt"), ("zetaraku", "updateTime")])
def test_optional_overseas_clocks_must_decode_as_strings(key, field):
    data = sample()[key]
    data["songs"] = [overseas(key == "dxrating", sid=str(i)) for i in range(1550)]
    if key == "zetaraku":
        for song in data["songs"]:
            song["sheets"] = [dict(song["sheets"][0], difficulty=d) for d in list(projections.DIFFICULTY)[:4]]
    for bad in (1800000000, True, ["t1"]):
        with pytest.raises(ValueError, match=field):
            feeds.validate(key, {**data, field: bad})
    for good in ("t1", None):
        assert feeds.validate(key, {**data, field: good}) == 1550
    del data[field]
    assert feeds.validate(key, data) == 1550


@pytest.mark.parametrize("song_id,invalid", [
    ("1201", None), ("1201", [None]), ("1201", [[]]), ("1201", [1]),
    ("1201", [{"fit_diff": []}]), ("1201", [{"dist": [None]}]), ("0", [{}]), ("01", [{}]),
])
def test_bad_stat_slot_does_not_abort_collection_of_other_feeds(tmp_path, monkeypatch, song_id, invalid):
    data = stats()
    data["charts"][song_id] = invalid
    with pytest.raises(ValueError):
        feeds.validate("stats", data)
    payloads = {feeds.FEEDS["stats"].url: as_json(data), feeds.FEEDS["aliases"].url: as_json(aliases([1422]))}
    monkeypatch.setattr(feeds, "download", lambda url, limit: (payloads[url], None))
    incoming = tmp_path / "incoming"
    snapshot.collect(incoming, None, only={"stats", "aliases"})
    assert json.loads((incoming / "fetch-status.json").read_bytes()) == {"stats": False, "aliases": True}
    assert json.loads((incoming / "fetch-started.json").read_bytes()).keys() == {"aliases"}
    assert not (incoming / "stats.json").exists()
