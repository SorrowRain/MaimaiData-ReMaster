"""Signed single-hop updates over synthetic public files and in-memory storage."""

from copy import deepcopy
import hashlib
import json

import pytest

from starfold_catalog import checks, feeds, patches, publish, release, retention
from starfold_catalog.objects import MANIFEST, OBJECTS, PREFIX, as_json, object_name
from starfold_catalog.storage import PUBLIC
from test_publish import signed_world as signed_world
from test_publish import world as world
from test_retention import _timestamps


def _aliases(w, label):
    # Enough distinct records to exercise real compressed savings with one edit.
    rows = [{"song_id": i, "aliases": [hashlib.sha256(str(i).encode()).hexdigest()]}
            for i in range(800000, 801000)]
    rows.insert(500, {"song_id": 1422, "aliases": [label]})
    (w.input / "aliases.json").write_bytes(as_json({"aliases": rows}))


def _stats(w):
    w.feeds["stats"]["charts"]["11422"][0]["cnt"] += 1
    (w.input / "stats.json").write_bytes(as_json(w.feeds["stats"]))


def _key(ref):
    return PUBLIC, OBJECTS + object_name(ref)


@pytest.fixture
def updated(world):
    w = world
    _aliases(w, "one")
    assert w.run(bootstrap=True)["newPatches"] == []
    first = w.head()
    assert "patches" not in first.payload
    assert w.run()["action"] == "unchanged"
    _aliases(w, "two")
    report = w.run()
    assert report["newPatches"] == ["aliases"]
    hint = w.head().payload["patches"]["aliases"]
    assert report["patchBytes"] == {"aliases": hint["patch"]["bytes"]}
    assert hint["base"] == {k: v for k, v in first.payload["datasets"]["aliases"].items() if k != "count"}
    assert "count" not in hint["patch"]
    return w


def test_only_immediate_base_and_no_reads_for_stats_or_renewal(updated, monkeypatch):
    w = updated
    prior = w.head()
    target = prior.payload["datasets"]["aliases"]
    hint = prior.payload["patches"]["aliases"]
    with monkeypatch.context() as patch:
        read = w.r2.read_object

        def tracked(ref):
            assert ref["sha256"] not in {r["sha256"] for r in (hint["base"], hint["patch"], target)}
            return read(ref)

        patch.setattr(w.r2, "read_object", tracked)
        patch.setattr(patches, "create", lambda *_: pytest.fail("unnecessary patch"))
        assert w.run()["action"] == "unchanged"
        assert w.head().version == prior.version
        _stats(w)
        assert w.run()["newPatches"] == []
        assert w.head().payload["patches"] == prior.payload["patches"]
        w.now += 7 * 86400
        assert w.run()["action"] == "published"
        assert w.head().payload["patches"] == prior.payload["patches"]
    _aliases(w, "three")
    assert w.run()["newPatches"] == ["aliases"]
    current = w.head().payload
    new = current["patches"]["aliases"]
    assert new["base"]["sha256"] == target["sha256"] != hint["base"]["sha256"]
    full = current["datasets"]["aliases"]
    assert patches.apply(read(new["base"]), read(new["patch"]), full) == read(full)
    assert len(w.r2.require(PUBLIC, MANIFEST)) <= release.MAX_MANIFEST


def test_archive_verification_requires_bound_patch_descriptors(updated):
    w = updated
    head = w.head()
    public = w.key.public_key()
    assert release.verify(as_json(head.record["envelope"]), public) == head.body
    for field, value in (("targetSha256", "f" * 64), ("schemaVersion", True),
                         ("base", head.payload["datasets"]["aliases"])):
        broken = deepcopy(head.body)
        broken["payload"]["patches"]["aliases"][field] = value
        with pytest.raises(ValueError):
            release.sign(broken, public)
    for key in ("stats", "music"):
        broken = deepcopy(head.body)
        broken["payload"]["patches"][key] = broken["payload"]["patches"].pop("aliases")
        with pytest.raises(ValueError):
            release.sign(broken, public)


def test_public_readback_reconstructs_all_patches_even_on_retry(updated, monkeypatch):
    w = updated
    public = w.key.public_key()
    files = w.r2.client.files
    head = w.head()
    hint = head.payload["patches"]["aliases"]
    calls = []

    def download(url, limit):
        assert url.startswith(release.ROOT)
        key = PUBLIC, PREFIX + url.removeprefix(release.ROOT)
        calls.append(key)
        return files[key][0], None

    monkeypatch.setattr(feeds, "download", download)
    patch_key = _key(hint["patch"])
    saved = files.pop(patch_key)
    try:
        with pytest.raises(KeyError):
            checks.verify_edge(public)
    finally:
        files[patch_key] = saved
    assert w.run()["action"] == "unchanged"
    for full in (False, True):
        calls.clear()
        assert checks.verify_edge(public, full=full)["checked"]["aliases-patch"] == hint["patch"]["bytes"]
        assert calls.count(_key(hint["base"])) == calls.count(patch_key) == 1
    # Valid descriptor and object hash, but copying the base cannot yield the new target.
    invalid = as_json({"schemaVersion": 1, "ops": [{"start": 0, "length": hint["base"]["bytes"]}]})
    hint["patch"] = {"sha256": hashlib.sha256(invalid).hexdigest(), "bytes": len(invalid), "ext": "json"}
    files[_key(hint["patch"])] = invalid, "synthetic"
    files[PUBLIC, MANIFEST] = release.sign(head.body, public), "synthetic"
    for full in (False, True):
        with pytest.raises(ValueError):
            checks.verify_edge(public, full=full)


def test_patch_retention_beyond_base_release_and_rollback_without_patch(updated, monkeypatch):
    w = updated
    hint = w.head().payload["patches"]["aliases"]
    files = w.r2.client.files
    public = w.key.public_key()
    w.now += retention.GRACE + 1
    target = w.run()["version"]
    _aliases(w, "three")
    w.run()
    _timestamps(w, monkeypatch, w.now - retention.GRACE - 1)
    monkeypatch.setattr(w.r2.client, "delete_object", lambda Bucket, Key: files.pop((Bucket, Key)))
    retention.prune(w.r2, public, apply=True)
    assert _key(hint["base"]) in files and _key(hint["patch"]) in files
    # The archived manifest still carries a patch, but rollback only needs complete files.
    archived_patch = files.pop(_key(hint["patch"]))
    result = w.run(rollback=target)
    assert result["action"] == "rollback" and not result["patchBytes"]
    assert "patches" not in w.head().payload
    files[_key(hint["patch"])] = archived_patch
    w.now += retention.GRACE + 1
    w.run()
    retention.prune(w.r2, public, apply=True)
    assert _key(hint["base"]) not in files and _key(hint["patch"]) not in files


@pytest.mark.parametrize("missing", ["base", "patch"])
def test_lost_optional_object_cannot_block_next_full_release(updated, missing):
    w = updated
    prior = w.head()
    del w.r2.client.files[_key(prior.payload["patches"]["aliases"][missing])]
    assert w.run()["action"] == "published"
    repaired = w.head()
    assert repaired.version > prior.version
    assert repaired.payload["datasets"] == prior.payload["datasets"]
    assert repaired.payload["resources"] == prior.payload["resources"]
    assert "patches" not in repaired.payload
    assert w.run()["action"] == "unchanged"
    assert w.head().version == repaired.version
    _stats(w)
    assert w.run()["action"] == "published"
    assert "patches" not in w.head().payload
    assert w.r2.read_object(w.head().payload["datasets"]["aliases"]) == (w.input / "aliases.json").read_bytes()


def test_fallback_still_checks_mandatory_objects(updated, monkeypatch):
    w = updated
    head = w.head()
    index = json.loads(w.r2.read_object(head.payload["resources"]["jacket"]))
    optional = _key(head.payload["patches"]["aliases"]["patch"])
    required = _key(index["items"]["811"]["original"])
    del w.r2.client.files[optional]
    upload = w.r2.upload
    attempts = []

    def tracked(store, refs, *args, **kwargs):
        attempts.append({_key(ref) for ref in refs})
        if len(attempts) == 2:
            del w.r2.client.files[required]
        return upload(store, refs, *args, **kwargs)

    monkeypatch.setattr(w.r2, "upload", tracked)
    _stats(w)
    with pytest.raises(FileNotFoundError):
        w.run()
    assert len(attempts) == 2 and optional in attempts[0] and optional not in attempts[1]
    assert required in attempts[1] and w.head().version == head.version


def test_unprofitable_update_discards_old_hint(updated):
    w = updated
    (w.input / "aliases.json").write_bytes(as_json(w.feeds["aliases"]))
    assert w.run()["patchBytes"] == {}
    assert "patches" not in w.head().payload


def test_patch_budget_fallback_and_no_stale_hint(updated, monkeypatch):
    w = updated
    _aliases(w, "three")
    budget = publish._budget
    attempts = []

    def constrained(r2, refs, *args, **kwargs):
        attempts.append(set(refs))
        if len(attempts) == 1:
            raise ValueError("Storage budget exceeded")
        return budget(r2, refs, *args, **kwargs)

    monkeypatch.setattr(publish, "_budget", constrained)
    assert w.run()["newPatches"] == []
    assert len(attempts) == 2 and len(attempts[0] - attempts[1]) == 2
    assert "patches" not in w.head().payload
    assert w.run()["action"] == "unchanged"
