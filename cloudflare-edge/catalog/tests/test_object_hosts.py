"""Exercise signed delivery-host changes against one in-memory object store."""

import hashlib

import pytest

from starfold_catalog import checks, cover_review, feeds, publish, release, resources, retention, stage
from starfold_catalog.objects import MANIFEST, OBJECTS, ObjectStore, as_json
from starfold_catalog.storage import PUBLIC
from test_patch_release import _key, _stats
from test_patch_release import updated as updated
from test_publish import signed_world as signed_world
from test_publish import world as world
from test_retention import _timestamps


EDGE = "https://edge.0xsr.dev/v1/catalog/objects/"
ASSETS = "https://assets.0xsr.dev/v1/catalog/objects/"


def _serve(w, monkeypatch, base):
    calls = []

    def download(url, limit):
        if url == "https://edge.0xsr.dev/v1/catalog/manifest.json":
            key = MANIFEST
        else:
            assert url.startswith(base), url
            key = OBJECTS + url.removeprefix(base)
        calls.append((PUBLIC, key))
        return w.r2.require(PUBLIC, key, limit), None

    monkeypatch.setattr(feeds, "download", download)
    return calls


def _digest(head):
    return hashlib.sha256(as_json(head.body)).hexdigest()


def _route(w, host, digest):
    w.now += 90
    store = ObjectStore(w.root / str(w.now))
    return publish.run(w.r2, w.key.public_key(), store, None, route=host, expected_digest=digest)


def test_full_preflight_and_host_change_preserve_the_verified_graph(updated, monkeypatch):
    w = updated
    public = w.key.public_key()
    source = w.head()
    assert source.payload["objectBase"] == EDGE
    # A newer private observation must not become a public timestamp during routing.
    w.now += 3600
    assert w.run()["action"] == "unchanged"
    calls = _serve(w, monkeypatch, ASSETS)
    probe = checks.verify_edge(public, probe_host="assets")
    assert calls[0] == (PUBLIC, MANIFEST)
    assert probe["objectBase"] == ASSETS
    assert probe["version"] == source.version
    assert probe["digest"] == _digest(source)
    assert source.payload["datasets"].keys() <= probe["checked"].keys()
    indexes = resources.load_indexes(w.r2, source.payload["resources"])
    hint = source.payload["patches"]["aliases"]
    assert {_key(hint["base"]), _key(hint["patch"])} <= set(calls)
    assert all(_key(index["pack"]) in calls for index in indexes.values())
    assert w.head() == source

    _route(w, "assets", probe["digest"])
    moved = w.head()
    assert moved.version > source.version
    assert moved.payload == {**source.payload, "objectBase": ASSETS,
                             "expiresAt": release.timestamp(moved.version + release.VALID_FOR)}
    assert moved.record["sources"] == source.record["sources"]
    assert moved.record["previous"] == source.version
    assert publish.archived(w.r2, source.version, public).body == source.body
    assert checks.verify_edge(public)["digest"] == _digest(moved)

    calls.clear()
    monkeypatch.setattr(resources, "remote_image", lambda kind, key, store: indexes[kind]["items"][key])
    stage.prepare(public, w.root / "refresh", None, ("jacket", "1422"))
    assert _key(moved.payload["datasets"]["songs"]) in calls
    assert _key(moved.payload["resources"]["jacket"]) in calls
    calls.clear()
    cover_review.review(public)
    assert _key(moved.payload["datasets"]["zetaraku"]) in calls
    assert _key(moved.payload["resources"]["overseas"]) in calls


def test_sync_prune_and_content_rollback_keep_the_live_host_until_explicit_switch_back(world, monkeypatch):
    w = world
    public = w.key.public_key()
    w.run(bootstrap=True)
    original = w.head()
    _stats(w)
    w.run()
    _route(w, "assets", _digest(w.head()))
    _stats(w)
    assert w.run()["action"] == "published"
    assert w.head().payload["objectBase"] == ASSETS

    # These old stats now belong only to an Edge archive, still eligible for rollback.
    client = w.r2.client
    unused = PUBLIC, OBJECTS + "b" * 64 + ".json"
    client.files[unused] = b"x", "unused"
    _timestamps(w, monkeypatch, w.now - retention.GRACE - 1)
    monkeypatch.setattr(client, "delete_object", lambda Bucket, Key: client.files.pop((Bucket, Key)))
    assert retention.prune(w.r2, public, apply=True)["deleted"] == 1
    assert unused not in client.files
    assert _key(original.payload["datasets"]["stats"]) in client.files
    w.run(rollback=original.version)
    restored = w.head()
    assert restored.payload["objectBase"] == ASSETS
    assert restored.payload["datasets"] == original.payload["datasets"]
    assert restored.record["rollbackOf"] == original.version

    _serve(w, monkeypatch, EDGE)
    probe = checks.verify_edge(public, probe_host="edge")
    assert probe["digest"] == _digest(restored)
    _route(w, "edge", probe["digest"])
    back = w.head()
    assert back.version > restored.version
    assert back.payload["objectBase"] == EDGE
    assert back.payload["verifiedAt"] == restored.payload["verifiedAt"]
    assert checks.verify_edge(public)["digest"] == _digest(back)


def test_same_route_does_not_renew_data_or_its_freshness_receipt(world):
    world.run(bootstrap=True)
    current = world.head()
    world.now += 3600
    assert _route(world, "edge", _digest(current))["action"] == "unchanged"
    assert world.head() == current


def test_replaced_source_invalidates_preflight(world, monkeypatch):
    world.run(bootstrap=True)
    _serve(world, monkeypatch, ASSETS)
    probe = checks.verify_edge(world.key.public_key(), probe_host="assets")
    _stats(world)
    world.run()
    replacement = world.head()
    assert replacement.version > probe["version"]
    with pytest.raises(ValueError):
        _route(world, "assets", probe["digest"])
    assert world.head() == replacement


def test_route_cannot_overwrite_a_concurrent_pointer_write(world, monkeypatch):
    world.run(bootstrap=True)
    source = world.head()
    client = world.r2.client
    put = client.put_object

    def compete(**options):
        if (options["Bucket"], options["Key"]) == (PUBLIC, MANIFEST):
            raw, _ = client.files[PUBLIC, MANIFEST]
            client.files[PUBLIC, MANIFEST] = raw, '"concurrent"'
        return put(**options)

    monkeypatch.setattr(client, "put_object", compete)
    with pytest.raises(RuntimeError, match="Concurrent"):
        _route(world, "assets", _digest(source))
    assert world.head().body == source.body
    assert world.head().etag == '"concurrent"'


def test_disappearing_patch_cannot_be_silently_dropped_on_route(updated, monkeypatch):
    w = updated
    source = w.head()
    _serve(w, monkeypatch, ASSETS)
    probe = checks.verify_edge(w.key.public_key(), probe_host="assets")
    del w.r2.client.files[_key(source.payload["patches"]["aliases"]["patch"])]
    with pytest.raises(FileNotFoundError):
        _route(w, "assets", probe["digest"])
    assert w.head() == source


def test_unknown_route_missing_preflight_and_mixed_inputs_are_rejected(world, monkeypatch):
    world.run(bootstrap=True)
    source = world.head()
    monkeypatch.setattr(feeds, "download", lambda *_: pytest.fail("Unexpected request"))
    with pytest.raises(ValueError):
        checks.verify_edge(world.key.public_key(), probe_host="other")
    with pytest.raises(ValueError):
        _route(world, "other", _digest(source))
    with pytest.raises(ValueError):
        _route(world, "assets", None)
    with pytest.raises(ValueError):
        world.run(route="assets", expected_digest=_digest(source))
    assert world.head() == source


@pytest.mark.parametrize("base", [
    "https://assets.0xsr.dev.invalid/v1/catalog/objects/", "https://assets.0xsr.dev@other.invalid/v1/catalog/objects/",
    "http://assets.0xsr.dev/v1/catalog/objects/", ASSETS.rstrip("/"), EDGE + "../", ASSETS + "?redirect=1",
])
def test_only_exact_object_prefixes_are_accepted_even_with_a_valid_signature(world, monkeypatch, base):
    ref = {"sha256": "a" * 64, "ext": "json", "bytes": 3, "count": 1}
    args = world.now, {"songs": ref}, {"jacket": ref}
    with pytest.raises(ValueError):
        release.unsigned(*args, object_base=base)
    body = release.unsigned(*args)
    body["payload"]["objectBase"] = base
    with pytest.raises(ValueError):
        release.sign(body, world.key.public_key())
    monkeypatch.setattr(feeds, "download", lambda *_: pytest.fail("Unexpected request"))
    with pytest.raises(ValueError):
        checks.fetch_object(ref, base=base)
