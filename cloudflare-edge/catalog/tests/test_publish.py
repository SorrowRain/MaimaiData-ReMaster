"""Exercise the actual release protocol with a tiny in-memory S3 implementation."""

import base64
import hashlib
import json
import threading
from copy import deepcopy
from io import BytesIO
from pathlib import Path

import pytest
from botocore.exceptions import ClientError
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec
from PIL import Image

from starfold_catalog import checks, feeds, media, publish, release, resources, snapshot, stage
from starfold_catalog.objects import MANIFEST, OBJECTS, ObjectStore, as_json, object_name
from starfold_catalog.storage import PRIVATE, PUBLIC, VALIDATION, Storage
from test_canonical import sample


class S3:
    def __init__(self):
        self.files = {}
        self.writes = []
        self.lock = threading.Lock()

    def get_object(self, Bucket, Key):
        with self.lock:
            if (Bucket, Key) not in self.files:
                raise ClientError({"Error": {"Code": "NoSuchKey"}}, "GetObject")
            data, etag = self.files[Bucket, Key]
            return {"Body": BytesIO(data), "ETag": etag, "ContentLength": len(data)}

    def put_object(self, Bucket, Key, Body, ContentMD5, **options):
        with self.lock:
            current = self.files.get((Bucket, Key))
            if (current and options.get("IfNoneMatch") == "*") or (
                "IfMatch" in options and (not current or current[1] != options["IfMatch"])
            ):
                raise ClientError({"Error": {"Code": "PreconditionFailed"}}, "PutObject")
            assert ContentMD5 == base64.b64encode(hashlib.md5(Body, usedforsecurity=False).digest()).decode()
            tag = '"' + hashlib.md5(Body, usedforsecurity=False).hexdigest() + '"'
            self.writes.append((Bucket, Key))
            self.files[Bucket, Key] = (Body, tag)
            return {"ETag": tag}

    def delete_object(self, Bucket, Key):
        assert Bucket == PRIVATE and Key.startswith("history/v1/")
        self.files.pop((Bucket, Key), None)

    def get_paginator(self, call):
        assert call == "list_objects_v2"
        return self

    def paginate(self, Bucket, Prefix):
        yield {"Contents": [{"Key": k, "Size": len(v[0]), "ETag": v[1]} for (b, k), v in self.files.items()
                            if b == Bucket and k.startswith(Prefix)]}


class World:
    def __init__(self, root: Path):
        self.root = root
        self.r2 = Storage(S3())
        self.key = ec.generate_private_key(ec.SECP256R1())
        self.feeds = sample()
        self.feeds["songs-all"] = deepcopy(self.feeds["songs"])
        self.feeds["songs-all"]["songs"].append({**self.feeds["songs"]["songs"][0], "id": 811, "disabled": True})
        self.feeds["zetaraku"]["songs"][0]["imageName"] = "a" * 64 + ".png"
        self.feeds["dxrating"]["songs"][0]["imageName"] = "a" * 64
        self.input = root / "incoming"
        self.input.mkdir()
        for name, data in self.feeds.items():
            (self.input / (name + ".json")).write_bytes(as_json(data))
        self.local = root / "images"
        for kind, name in (("icon", "Icon_000001"), ("frame", "Frame_000001"), ("nameplate", "Plate_000001"),
                           ("jacket", "Jacket_001422"), ("jacket", "Jacket_000811")):
            folder = self.local / kind
            folder.mkdir(parents=True, exist_ok=True)
            Image.new("RGB", (96, 96), "orange").save(folder / f"UI_{name}.png")
        folder = root / "extra" / "overseas"
        folder.mkdir(parents=True)
        Image.new("RGB", (80, 80), "yellow").save(folder / ("a" * 64 + ".png"))
        self.extra = folder.parent
        self.now = 1800000000

    def run(self, *, bootstrap=False, rollback=None, **options):
        self.now += 90
        if not rollback:
            status = self.input / "fetch-status.json"
            if not status.exists():
                status.write_bytes(as_json(dict.fromkeys(feeds.FEEDS, True)))
            observed = options.pop("observed", self.now)
            (self.input / "fetch-started.json").write_bytes(as_json(
                {k: observed for k, ok in json.loads(status.read_bytes()).items() if ok}))
        return publish.run(self.r2, self.key.public_key(), ObjectStore(self.root / str(self.now)),
                           None if rollback else self.input, rollback=rollback,
                           local=self.local if bootstrap else None, supplements=self.extra if bootstrap else None,
                           bootstrap=bootstrap, **options)

    def head(self):
        return publish.current(self.r2, self.key.public_key())


@pytest.fixture
def signed_world(tmp_path, monkeypatch):
    w = World(tmp_path)
    monkeypatch.setenv("CATALOG_SIGNING_KEY", w.key.private_bytes(
        serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()).decode())
    monkeypatch.setattr(publish.time, "time", lambda: w.now)
    monkeypatch.setattr(resources, "MINIMUMS", dict.fromkeys(resources.KINDS_WITH_FEED, 1))
    return w


@pytest.fixture
def world(signed_world, monkeypatch):
    # Protocol-only fixtures have tiny feeds. Validation tests use signed_world directly.
    monkeypatch.setattr(feeds, "validate", lambda key, value, old=None, **options: feeds.count(key, value))
    return signed_world


def test_staging_publication_idempotence_and_signed_rollback(world):
    w = world
    with pytest.raises(ValueError, match="bootstrap"):
        w.run()
    assert w.run(bootstrap=True, dry_run=True)["action"] == "preview"
    assert not w.r2.client.writes
    report = w.run(bootstrap=True)
    first = w.head()
    assert first.version == report["version"]
    assert w.r2.client.writes[-1] == (PUBLIC, MANIFEST)
    assert all(k.startswith(OBJECTS) or k == MANIFEST for b, k in w.r2.client.writes if b == PUBLIC)
    writes = len(w.r2.client.writes)
    assert w.run()["action"] == "unchanged"
    assert len(w.r2.client.writes) == writes
    (w.input / "aliases.json").write_bytes(as_json({"aliases": [{"song_id": 1422, "aliases": ["new"]}]}))
    changed = w.run()
    assert changed["changedFeeds"] == ["aliases"]
    assert 0 < changed["uploaded"] < report["uploaded"]
    second = w.head()
    assert first.payload["resources"] == second.payload["resources"]
    assert first.payload["datasets"]["aliases"] != second.payload["datasets"]["aliases"]
    assert w.run(rollback=first.version)["action"] == "rollback"
    third = w.head()
    assert first.version < second.version < third.version
    assert first.payload["datasets"] == third.payload["datasets"]
    assert third.record["rollbackOf"] == first.version
    assert len(w.r2.list_sizes(PRIVATE, "history/")) == 2


def test_original_missing_never_switches_release_even_if_thumbnail_pack_exists(world):
    world.run(bootstrap=True)
    h = world.head()
    index = json.loads(world.r2.read_object(h.payload["resources"]["jacket"]))
    missing = index["items"]["811"]["original"]
    del world.r2.client.files[PUBLIC, OBJECTS + object_name(missing)]
    with pytest.raises(FileNotFoundError):
        world.run()
    assert world.head().version == h.version


def test_corrupt_staged_bytes_duplicate_write_and_stale_cas(world):
    world.run(bootstrap=True)
    h = world.head()
    with pytest.raises(RuntimeError, match="Concurrent"):
        world.r2.put(PUBLIC, MANIFEST, b"stale", "application/json", expected="obsolete")
    assert world.head().version == h.version
    with pytest.raises(ValueError, match="public"):
        world.r2.put(PUBLIC, "raw/test", b"private", "application/json")
    (world.input / "songs.json").write_bytes(b"<html>")
    with pytest.raises(ValueError):
        world.run()
    assert world.head().version == h.version


def test_no_new_release_on_mutated_signature(world):
    world.run(bootstrap=True)
    raw, tag = world.r2.client.files[PUBLIC, MANIFEST]
    env = json.loads(raw)
    env["keyId"] = "k1"
    world.r2.client.files[PUBLIC, MANIFEST] = as_json(env), tag
    with pytest.raises(ValueError, match="signer"):
        world.run()


def test_unavailable_pair_keeps_verified_sources(world):
    world.run(bootstrap=True)
    old = world.head()
    (world.input / "fetch-status.json").write_bytes(as_json({"dxrating": False, "zetaraku": True}))
    (world.input / "zetaraku.json").write_bytes(b"should not be consumed")
    report = world.run()
    assert report["unavailable"] == ["dxrating"]
    assert world.head().version == old.version


def test_one_image_change_retains_other_groups_and_individual_references(world):
    world.run(bootstrap=True)
    first = world.head()
    folder = world.root / "patch" / "jacket"
    folder.mkdir(parents=True)
    Image.new("RGB", (96, 96), "cyan").save(folder / "UI_Jacket_001422.png")
    world.now += 1
    result = publish.run(world.r2, world.key.public_key(), ObjectStore(world.root / "again"),
                         None, local=folder.parent)
    second = world.head()
    assert result["uploaded"] == 4  # Original, small image, ZIP, JSON.
    before, after = first.payload["resources"], second.payload["resources"]
    assert {k for k in before if before[k] != after[k]} == {"jacket"}
    a, b = [resources.load_indexes(world.r2, {"jacket": g["jacket"]})["jacket"] for g in (before, after)]
    assert a["items"]["811"]["thumb"] == b["items"]["811"]["thumb"]
    assert a["items"]["1422"]["thumb"] != b["items"]["1422"]["thumb"]
    assert a["pack"] != b["pack"]


def test_archive_proof_binds_private_provenance(world):
    world.run(bootstrap=True)
    head = world.head()
    key = (PRIVATE, publish.record_path(head.version))
    blob, etag = world.r2.client.files[key]
    edited = json.loads(blob)
    edited["record"]["sources"]["aliases"]["sha256"] = "0" * 64
    world.r2.client.files[key] = as_json(edited), etag
    with pytest.raises(ValueError, match="Untrusted catalog record"):
        world.run()


def test_only_committed_releases_can_be_restored(world, monkeypatch):
    world.run(bootstrap=True)
    head = world.head()
    old_put = world.r2.put

    def lose_cas(bucket, key, data, content_type, **kwargs):
        if bucket == PUBLIC and key == MANIFEST:
            raise RuntimeError("competing publisher")
        return old_put(bucket, key, data, content_type, **kwargs)

    (world.input / "aliases.json").write_bytes(as_json({"aliases": [{"song_id": 1422, "aliases": ["new"]}]}))
    monkeypatch.setattr(world.r2, "put", lose_cas)
    with pytest.raises(RuntimeError, match="competing"):
        world.run()
    orphan = world.now
    assert world.head().version == head.version
    monkeypatch.setattr(world.r2, "put", old_put)
    world.run()
    assert world.head().version > orphan
    with pytest.raises(ValueError, match="committed history"):
        world.run(rollback=orphan)


@pytest.mark.parametrize("target", [False, True, 0, -42, 1.5])
def test_invalid_rollback_is_never_a_normal_publish(world, target):
    with pytest.raises(ValueError, match="rollback version"):
        world.run(rollback=target)
    assert not world.r2.client.writes


@pytest.mark.parametrize("corrupt", [False, True])
def test_replay_missing_or_corrupt_last_database(world, corrupt):
    world.run(bootstrap=True)
    first = world.head()
    (world.input / "aliases.json").write_bytes(as_json({"aliases": [{"song_id": 1422, "aliases": ["new"]}]}))
    world.run()
    second = world.head()
    key = (PRIVATE, publish._history_key(second.version))
    if corrupt:
        world.r2.client.files[key] = (b"not gzip", '"corrupted"')
    else:
        del world.r2.client.files[key]
    world.run(rollback=first.version)
    assert world.head().record["database"]["stats"]["version"] > second.version
    assert world.head().record["database"]["stats"]["current"] == first.record["database"]["stats"]["current"]
    assert len(world.r2.list_sizes(PRIVATE, "history/")) == 2


def test_stale_feed_cannot_be_masked_by_other_advancing_data(world):
    world.run(bootstrap=True)
    origin = world.head().version
    report = world.input / "fetch-status.json"
    success = dict.fromkeys(feeds.FEEDS, True)
    report.write_bytes(as_json(success | {"dxrating": False}))
    for day in (1, 3, 6, 7):
        world.now = origin + day * 86400 - 90
        (world.input / "aliases.json").write_bytes(as_json(
            {"aliases": [{"song_id": 1422, "aliases": [f"alias-{day}"]}]}))
        if day < 7:
            world.run()
        else:
            with pytest.raises(ValueError, match="Stale sources.*dxrating"):
                world.run()
            report.write_bytes(as_json({"aliases": True}))
            with pytest.raises(ValueError, match="Stale sources.*dxrating"):
                world.run()
    report.write_bytes(as_json(success))
    assert world.run()["action"] == "published"


def test_success_without_a_change_refreshes_private_observations_only(world):
    world.run(bootstrap=True)
    first = world.head()
    world.now += 6 * 86400
    assert world.run()["action"] == "unchanged"
    assert world.head().version == first.version
    world.now += 86400
    (world.input / "fetch-status.json").write_bytes(as_json({"songs": True, "music": True}))
    assert world.run()["action"] == "published"
    assert world.head().record["verifiedAt"]["aliases"] > first.version


def test_failed_source_cannot_look_fresh_when_others_advance(world):
    world.run(bootstrap=True)
    original = world.head().version
    (world.input / "fetch-status.json").write_bytes(as_json({"stats": False, "aliases": True}))
    (world.input / "aliases.json").write_bytes(as_json({"aliases": [{"song_id": 1422, "aliases": ["new"]}]}))
    report = world.run()
    times = world.head().payload["verifiedAt"]
    assert report["version"] == times["aliases"] > times["stats"] == times["songs"] == original


def test_late_failure_after_staging_still_publishes_healthy_feeds(world, monkeypatch):
    world.run(bootstrap=True)
    old = world.head()
    public = world.key.public_key()
    work = world.root / "stage"
    status = world.input / "fetch-status.json"
    status.write_bytes(as_json({"zetaraku": True}))
    new = "b" * 64 + ".png"
    world.feeds["zetaraku"]["songs"].append({"imageName": new})
    (world.input / "zetaraku.json").write_bytes(as_json(world.feeds["zetaraku"]))
    art = next((world.extra / "overseas").glob("*.png")).read_bytes()
    monkeypatch.setattr(feeds, "download", lambda *_: (world.r2.require(PUBLIC, MANIFEST), None))
    monkeypatch.setattr(checks, "fetch_object", lambda ref, *, base: world.r2.read_object(ref))
    monkeypatch.setattr(resources, "remote_image", lambda kind, key, store: media.encode(kind, art, store))
    stage.prepare(public, work, world.input, None)
    assert new in json.loads((work / "prepared.json").read_bytes())["additions"]["overseas"]

    world.now += 90
    status.write_bytes(as_json({"zetaraku": True, "dxrating": False, "aliases": True}))
    (world.input / "fetch-started.json").write_bytes(as_json({"zetaraku": world.now, "aliases": world.now}))
    (world.input / "aliases.json").write_bytes(as_json({"aliases": [{"song_id": 1422, "aliases": ["new"]}]}))
    result = publish.run(world.r2, public, ObjectStore(work / "public"), world.input, prepared=True)
    assert result["action"] == "published" and result["unavailable"] == ["dxrating"]
    assert result["changedFeeds"] == ["aliases"]
    current = world.head().payload
    assert current["resources"] == old.payload["resources"]
    assert current["verifiedAt"]["zetaraku"] == current["verifiedAt"]["dxrating"] == old.version
    assert current["verifiedAt"]["aliases"] == world.now


def test_retention_keeps_live_references_raw_history_and_unrelated_data(world, monkeypatch):
    from datetime import UTC, datetime
    from starfold_catalog import retention
    world.run(bootstrap=True)
    client = world.r2.client
    head = world.head()
    item = json.loads(world.r2.read_object(head.payload["resources"]["jacket"]))
    live_pack = (PUBLIC, OBJECTS + object_name(item["pack"]))
    unused = (PUBLIC, OBJECTS + "c" * 64 + ".json")
    image = (PUBLIC, OBJECTS + "b" * 64 + ".png")
    unrelated = (PUBLIC, "keep/elsewhere.json")
    recent = (PUBLIC, OBJECTS + "a" * 64 + ".zip")
    for key in (unused, image, unrelated, recent):
        client.files[key] = (b"x", "example")
    original = set(client.files)
    old_paginate = client.paginate

    def paginate(Bucket, Prefix):
        for page in old_paginate(Bucket, Prefix):
            for obj in page["Contents"]:
                when = world.now if obj["Key"] == recent[1] else world.now - retention.GRACE - 100
                obj["LastModified"] = datetime.fromtimestamp(when, UTC)
            yield page
    monkeypatch.setattr(client, "paginate", paginate)
    monkeypatch.setattr(client, "delete_object", lambda Bucket, Key: client.files.pop((Bucket, Key)))
    assert retention.prune(world.r2, world.key.public_key())["eligible"] == 1
    assert set(client.files) == original
    assert retention.prune(world.r2, world.key.public_key(), apply=True)["deleted"] == 1
    assert set(client.files) == original - {unused}
    assert live_pack in client.files


def test_public_clock_describes_the_fetch_not_the_later_publish(world):
    observed = world.now - 200
    world.run(bootstrap=True, observed=observed)
    assert world.head().payload["verifiedAt"] == dict.fromkeys(feeds.FEEDS, observed)
    with pytest.raises(ValueError, match="timestamp"):
        world.run(observed=world.now + 500)
    with pytest.raises(ValueError, match="timestamp"):
        world.run(observed=world.now - 4000)
    with pytest.raises(ValueError, match="stale collection"):
        world.run(observed=observed - 1)


def test_collector_reaps_uncommitted_checkpoint_only_within_known_history(world, monkeypatch):
    from datetime import UTC, datetime
    from starfold_catalog import retention
    world.run(bootstrap=True)
    first = world.head()
    orphan = (PRIVATE, publish._history_key(first.version + 5))
    outside = (PRIVATE, publish._history_key(first.version - 5))
    client = world.r2.client
    client.files[orphan] = client.files[outside] = (b"orphan", "etag")
    world.now += 2 * 86400
    (world.input / "aliases.json").write_bytes(as_json({"aliases": [{"song_id": 1422, "aliases": ["two"]}]}))
    world.run()
    before = set(client.files)
    page = client.paginate

    def list_page(Bucket, Prefix):
        for records in page(Bucket, Prefix):
            for obj in records["Contents"]:
                obj["LastModified"] = datetime.fromtimestamp(world.now, UTC)
            yield records
    monkeypatch.setattr(client, "paginate", list_page)
    assert retention.prune(world.r2, world.key.public_key(), apply=True)["deleted"] == 1
    assert set(client.files) == before - {orphan}


@pytest.mark.parametrize("clock", [True, False])
def test_unchanged_release_reserves_space_for_observations_and_receipts(world, monkeypatch, clock):
    source = world.input / "dxrating.json"
    data = world.feeds["dxrating"]
    source.write_bytes(as_json({**data, "updatedAt": "2026-12-31T16:00:00.000Z"}))
    world.run(bootstrap=True)
    before = dict(world.r2.client.files)
    if clock:
        source.write_bytes(as_json({**data, "updatedAt": "2026-12-31T18:00:00.000Z"}))
    else:
        world.now += 3600
    monkeypatch.setattr(publish, "RECOVERY_BUDGET", sum(len(v[0]) for v in before.values()) + 1)
    with pytest.raises(ValueError, match="Storage budget"):
        world.run()
    assert before == world.r2.client.files


def test_index_rebuild_and_clock_observation_share_one_budget(world, monkeypatch):
    source = world.input / "dxrating.json"
    data = world.feeds["dxrating"]
    source.write_bytes(as_json({**data, "updatedAt": "2026-12-31T16:00:00.000Z"}))
    world.run(bootstrap=True)
    del world.r2.client.files[PRIVATE, VALIDATION]
    before = dict(world.r2.client.files)
    source.write_bytes(as_json({**data, "updatedAt": "2026-12-31T18:00:00.000Z"}))
    with monkeypatch.context() as patch:
        limit = sum(len(data) for data, _ in before.values()) + snapshot.MAX_OBSERVATION_BYTES
        patch.setattr(publish, "RECOVERY_BUDGET", limit)
        with pytest.raises(ValueError, match="Storage budget.*validation index"):
            world.run()
    assert world.r2.client.files == before
    assert world.run()["clockOnly"] == ["dxrating"]
    assert (PRIVATE, VALIDATION) in world.r2.client.files


def test_only_a_clock_change_reuses_public_data_but_archives_the_exact_response(world):
    source = world.input / "dxrating.json"
    data = world.feeds["dxrating"]
    source.write_bytes(as_json({**data, "updatedAt": "2026-12-31T16:00:00.000Z"}))
    world.run(bootstrap=True)
    initial = world.head()
    updated = {**data, "updatedAt": "2026-12-31T19:02:44.652817770+00:00"}
    source.write_bytes(as_json(updated))
    result = world.run()
    assert result["action"] == "unchanged" and result["uploaded"] == 0
    assert result["clockOnly"] == ["dxrating"] and not result["changedFeeds"]
    assert world.head().version == initial.version
    path = f"observations/dxrating/{world.now}.json"
    record = release.open_record("observation", world.r2.require(PRIVATE, path), world.key.public_key())
    assert snapshot.restore_observation(world.r2, record) == source.read_bytes()
    # Even unprojected changes must preserve the entire new source snapshot.
    source.write_bytes(as_json({**updated, "futureField": 99}))
    result = world.run()
    assert result["action"] == "published" and result["changedFeeds"] == ["dxrating"]
    assert not result["clockOnly"]
    assert snapshot.read_raw(world.r2, "dxrating", world.head().record["sources"]["dxrating"]) == source.read_bytes()
