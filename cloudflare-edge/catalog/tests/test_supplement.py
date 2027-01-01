"""Offline release graph tests. Matching is upstream of the physical pack builder."""

from copy import deepcopy
from io import BytesIO
from zipfile import ZIP_STORED, ZipFile

import pytest
from PIL import Image

from starfold_catalog import checks, cover_reuse, cover_review, feeds, media, release, resources, retention
from starfold_catalog.objects import MANIFEST, OBJECTS, PREFIX, ObjectStore, as_json, check, object_name
from starfold_catalog.storage import PUBLIC
from test_publish import signed_world as signed_world
from test_publish import world as world
from test_retention import _timestamps

A, B, C = (letter * 64 + ".png" for letter in "abc")
SHARED = {A: "1422"}


def _image(store, color):
    raw = BytesIO()
    Image.new("RGB", (80, 80), color).save(raw, "PNG")
    return media.encode("overseas", raw.getvalue(), store)


def _publish(w, monkeypatch, shared):
    # Exercise upload, inventory, journaling and activation with a known matching result.
    build = resources.build

    def inject(*args, **kwargs):
        kwargs["shared"] = shared
        return build(*args, **kwargs)

    with monkeypatch.context() as patch:
        patch.setattr(resources, "build", inject)
        w.review_report = w.run()
    return w.head()


@pytest.fixture
def covers(world, monkeypatch):
    # Seed all nine groups, including retained overseas items outside the current feed.
    original = media.import_local

    def seed(root, store):
        groups = original(root, store)
        groups["overseas"] = {B: _image(store, "blue"), C: _image(store, "green")}
        for kind in ("chara", "partner", "partner-result", "rights"):
            groups[kind] = groups["icon"]
        return groups

    with monkeypatch.context() as patch:
        patch.setattr(media, "import_local", seed)
        patch.setattr(resources, "MINIMUMS", dict.fromkeys((*resources.MINIMUMS, "chara", "partner",
                                                           "partner-result", "rights"), 1))
        world.initial_report = world.run(bootstrap=True)
    world.legacy_version = world.head().version
    world.legacy = world.head().payload["resources"]
    world.legacy_indexes = resources.load_indexes(world.r2, world.legacy)
    world.first = _publish(world, monkeypatch, SHARED)
    world.refs = world.first.payload["resources"]
    world.indexes = resources.load_indexes(world.r2, world.refs)
    return world


def test_full_v1_unchanged_and_supplement_reachable(covers):
    w = covers
    assert len(w.refs) == 9
    assert {k for k in w.refs if w.refs[k] != w.legacy[k]} == {"overseas"}
    index = dict(w.indexes["overseas"])
    doc = index.pop("supplement")
    assert index == w.legacy_indexes["overseas"]
    assert w.refs["overseas"]["count"] == len(index["items"]) == 3
    assert doc["schemaVersion"] == 1 and doc["jacketSha256"] == w.refs["jacket"]["sha256"]
    assert doc["shared"] == SHARED and doc["offsets"].keys() == {B, C}
    assert list(resources.references(w.indexes)).count(doc["pack"]) == 1
    blob = w.r2.read_object(doc["pack"])
    with ZipFile(BytesIO(blob)) as archive:
        assert all(member.compress_type == ZIP_STORED for member in archive.infolist())
        assert set(archive.namelist()) == {object_name(index["items"][key]["thumb"]) for key in (B, C)}
    for key, start in doc["offsets"].items():
        thumb = index["items"][key]["thumb"]
        check(blob[start:start + thumb["bytes"]], thumb)


def test_byte_budget_covers_full_packs_supplement_and_rollback(covers):
    w = covers
    before, after = w.initial_report, w.review_report
    assert before["fullDownloadBytes"] == before["firstDownloadBytes"]
    full = w.indexes["overseas"]["pack"]["bytes"]
    extra = w.indexes["overseas"]["supplement"]["pack"]["bytes"]
    assert after["fullDownloadBytes"] - after["firstDownloadBytes"] == full - extra > 0
    assert after["changedCoverIndexes"] and before["changedCoverIndexes"]
    rolled = w.run(rollback=w.legacy_version)
    assert rolled["changedCoverIndexes"]
    assert rolled["firstDownloadBytes"] == rolled["fullDownloadBytes"] == before["firstDownloadBytes"]
    assert not w.run()["changedCoverIndexes"]


def test_one_unavailable_pair_does_not_drop_other_results_or_poison_cache(covers, monkeypatch):
    w = covers
    monkeypatch.setattr(cover_reuse, "candidates", lambda _: {A: "1422", B: "811", C: "1422"})
    broken = w.indexes["overseas"]["items"][B]["thumb"]
    calls = []

    def read(ref, *, base):
        assert base == w.first.payload['objectBase']
        calls.append(ref)
        if ref == broken:
            raise feeds.DownloadError(502)
        return w.r2.read_object(ref)

    monkeypatch.setattr(checks, "fetch_object", read)
    verdict = cover_reuse.decode_review(cover_review.compare(w.first.payload), w.refs, w.indexes)
    assert broken in calls
    assert verdict == cover_reuse.Review(distinct={C: "1422"})
    assert all(ref["ext"] != "zip" for ref in calls)


def test_all_shared_on_bootstrap_produces_a_valid_empty_zip(world, monkeypatch):
    store = ObjectStore(world.root / "empty")
    groups = media.import_local(world.local, store)
    groups["overseas"] = {A: _image(store, "orange")}
    monkeypatch.setattr(resources, "load_indexes", lambda *_: pytest.fail("already loaded"))
    refs, indexes = resources.build(store, world.r2, world.feeds, {}, groups, shared=SHARED, prior_indexes={})
    doc = indexes["overseas"]["supplement"]
    assert doc["offsets"] == {} and doc["shared"] == SHARED
    assert doc["jacketSha256"] == refs["jacket"]["sha256"]
    with ZipFile(BytesIO(store.read(doc["pack"]))) as archive:
        assert not archive.namelist()


def test_reuse_rebind_and_remove_without_reads_or_repacking(covers, monkeypatch):
    w = covers
    store = ObjectStore(w.root / "cold")
    before = deepcopy(w.indexes)

    def forbidden(*args, **kwargs):
        pytest.fail("unexpected read, decode or ZIP build")

    monkeypatch.setattr(w.r2, "read_object", forbidden)
    monkeypatch.setattr(Image, "open", forbidden)
    monkeypatch.setattr(media, "build_index", forbidden)

    def rebuild(updates, **options):
        return resources.build(store, w.r2, w.feeds, w.refs, updates, offline=True, prior_indexes=w.indexes, **options)

    assert rebuild({}, shared=SHARED) == (w.refs, w.indexes)
    assert not list(store.directory.iterdir())
    for options in ({}, {"shared": {}}):
        assert rebuild({}, **options) == (w.legacy, w.legacy_indexes)
    # A new original changes the jacket index reference without changing its ZIP.
    old = w.indexes["jacket"]["items"]["811"]
    new = {"thumb": old["thumb"], "original": w.indexes["overseas"]["items"][B]["original"]}
    refs, indexes = rebuild({"jacket": {"811": new}}, shared=SHARED, refresh=("jacket", "811"))
    assert refs["jacket"] != w.refs["jacket"]
    expected = deepcopy(w.indexes["overseas"])
    expected["supplement"]["jacketSha256"] = refs["jacket"]["sha256"]
    assert indexes["overseas"] == expected
    assert w.indexes == before


def test_changed_overseas_reads_previous_full_zip_once(covers, monkeypatch):
    w = covers
    store = ObjectStore(w.root / "cold")
    new = "d" * 64 + ".png"
    w.feeds["zetaraku"]["songs"].append({"imageName": new})
    additions = {"overseas": {new: _image(store, "red")}}
    reads = []
    read = w.r2.read_object

    def track(ref):
        reads.append(ref)
        return read(ref)

    monkeypatch.setattr(w.r2, "read_object", track)
    monkeypatch.setattr(Image, "open", lambda *a, **kw: pytest.fail("publisher decoded artwork"))
    _, indexes = resources.build(store, w.r2, w.feeds, w.refs, additions, offline=True,
                                 shared=SHARED, prior_indexes=w.indexes)
    assert reads == [w.indexes["overseas"]["pack"]]
    index = indexes["overseas"]
    assert index["items"].keys() == {A, B, C, new}
    assert index["supplement"]["offsets"].keys() == {B, C, new}
    assert all(store.read(pack) for pack in resources.packs(index))


@pytest.mark.parametrize("shared", [{A: "01422"}, {A: 1422}, {A: "999"}, {A: "811", B: "811"}, {"bad": "811"}])
def test_invalid_input_mapping(covers, shared):
    w = covers
    with pytest.raises(ValueError, match="shared"):
        resources.build(ObjectStore(w.root / "cold"), w.r2, w.feeds, w.refs, {}, shared=shared, offline=True)


def test_invalid_partition_binding_and_pack(covers):
    w = covers
    store = ObjectStore(w.root / "bad")
    index = w.indexes["overseas"]
    doc = index["supplement"]
    for patch in ({"schemaVersion": True}, {"jacketSha256": "bad"}, {"shared": {}},
                  {"reviewVersion": False}, {"distinct": {A: "811"}}, {"distinct": {C: "1422"}},
                  {"pack": {**doc["pack"], "ext": "json"}}, {"pack": {**doc["pack"], "bytes": 65 * 1024**2}},
                  {"offsets": {B: 0}}, {"offsets": {A: 0, B: 0, C: 0}}, {"offsets": {B: False, C: 0}},
                  {"offsets": {B: 0, C: doc["pack"]["bytes"]}}, {"shared": {A: "811", C: "811"}}):
        raw = as_json({**index, "supplement": {**doc, **patch}})
        ref = {**store.put(raw, "json"), "count": 3}
        with pytest.raises(ValueError):
            resources._checked_index("overseas", ref, raw)
    for patch in ({"jacketSha256": "0" * 64}, {"shared": {A: "999"}}):
        raw = as_json({**index, "supplement": {**doc, **patch}})
        ref = {**store.put(raw, "json"), "count": 3}
        w.r2.client.files[PUBLIC, OBJECTS + object_name(ref)] = raw, "synthetic"
        with pytest.raises(ValueError, match="jacket"):
            resources.load_indexes(w.r2, {**w.refs, "overseas": ref})


def test_retention_and_rollback_follow_both_pack_generations(covers, monkeypatch):
    w = covers
    latest = _publish(w, monkeypatch, {B: "811"})
    old = w.indexes["overseas"]["supplement"]["pack"]
    new = resources.load_indexes(w.r2, latest.payload["resources"])["overseas"]["supplement"]["pack"]
    assert old != new
    client = w.r2.client
    orphan = PUBLIC, OBJECTS + "f" * 64 + ".zip"
    client.files[orphan] = b"garbage", "etag"
    with monkeypatch.context() as patch:
        _timestamps(w, patch, w.now - retention.GRACE - 1000)
        patch.setattr(client, "delete_object", lambda Bucket, Key: client.files.pop((Bucket, Key)))
        assert retention.prune(w.r2, w.key.public_key(), apply=True)["deleted"] == 1
    assert orphan not in client.files
    assert w.r2.read_object(old) and w.r2.read_object(new)
    key = PUBLIC, OBJECTS + object_name(old)
    saved = client.files.pop(key)
    with pytest.raises(FileNotFoundError):
        w.run(rollback=w.first.version)
    assert w.head().version == latest.version
    client.files[key] = saved
    assert w.run(rollback=w.first.version)["action"] == "rollback"
    assert w.head().payload["resources"] == w.refs


def test_public_verify_checks_every_offset_even_with_valid_signed_refs(covers, monkeypatch):
    w = covers
    public = w.key.public_key()
    files = w.r2.client.files

    def download(url, limit):
        assert url.startswith(release.ROOT)
        data = files[PUBLIC, PREFIX + url.removeprefix(release.ROOT)][0]
        assert len(data) <= limit
        return data, None

    monkeypatch.setattr(feeds, "download", download)
    assert checks.verify_edge(public, full=True)["checked"]["overseas-supplement"] == 2
    assert checks.verify_edge(public, covers=True)["checked"]["overseas-supplement"] == 2
    index = deepcopy(w.indexes["overseas"])
    offsets = index["supplement"]["offsets"]
    offsets[C] = offsets[B]
    raw = as_json(index)
    ref = {**ObjectStore(w.root / "bad").put(raw, "json"), "count": 3}
    files[PUBLIC, OBJECTS + object_name(ref)] = raw, "etag"
    body = deepcopy(w.first.body)
    body["payload"]["resources"]["overseas"] = ref
    files[PUBLIC, MANIFEST] = release.sign(body, public), "etag"
    with pytest.raises(ValueError, match="integrity"):
        checks.verify_edge(public, full=True)
    with pytest.raises(ValueError, match="integrity"):
        checks.verify_edge(public, covers=True)
