"""Offline checks for the publisher's shared object validation index."""

import gzip
import hashlib
import json
from io import BytesIO

import pytest
from botocore.exceptions import ClientError, ReadTimeoutError
from botocore.response import StreamingBody
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec
from urllib3.exceptions import ReadTimeoutError as HTTPTimeout

from starfold_catalog import release, storage
from starfold_catalog.objects import OBJECTS, ObjectStore, as_json, object_name
from starfold_catalog.storage import PRIVATE, PUBLIC, VALIDATION, Storage


@pytest.fixture
def public(monkeypatch):
    key = ec.generate_private_key(ec.SECP256R1())
    monkeypatch.setenv("CATALOG_SIGNING_KEY", key.private_bytes(
        serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()).decode())
    return key.public_key()


def tag(data):
    return '"' + hashlib.md5(data, usedforsecurity=False).hexdigest() + '"'


def seed(client, ref, data):
    key = OBJECTS + object_name(ref)
    client.files[PUBLIC, key] = data, tag(data)
    return key


class Inventory:
    def __init__(self):
        self.files = {}
        self.writes = []
        self.reads = []
        self.pages = 0

    def get_object(self, Bucket, Key):
        self.reads.append((Bucket, Key))
        if (Bucket, Key) not in self.files:
            raise ClientError({"Error": {"Code": "NoSuchKey"}}, "GetObject")
        data, etag = self.files[Bucket, Key]
        return {"Body": BytesIO(data), "ETag": etag, "ContentLength": len(data)}

    def put_object(self, Bucket, Key, Body, **options):
        current = self.files.get((Bucket, Key))
        if current:
            if current[1] != options.get("IfMatch"):
                raise ClientError({"Error": {"Code": "PreconditionFailed"}}, "PutObject")
        else:
            assert options["IfNoneMatch"] == "*"
        self.writes.append((Bucket, Key))
        self.files[Bucket, Key] = Body, tag(Body)
        return {"ETag": tag(Body)}

    def get_paginator(self, call):
        assert call == "list_objects_v2"
        return self

    def paginate(self, Bucket, Prefix):
        assert (Bucket, Prefix) == (PUBLIC, OBJECTS)
        rows = [{"Key": k, "Size": len(data), **({"ETag": etag} if etag else {})}
                for (b, k), (data, etag) in self.files.items() if b == Bucket and k.startswith(Prefix)]
        for start in range(0, len(rows), 1000):
            self.pages += 1
            yield {"Contents": rows[start:start + 1000]}


def test_direct_public_bucket_only_accepts_immutable_content_addresses_and_manifest():
    client = Inventory()
    r2 = Storage(client)
    content = b'{"v":1}'
    digest = hashlib.sha256(content).hexdigest()
    key = OBJECTS + digest + ".json"
    valid = "application/json"
    for path, mime, body, expected in (
        (OBJECTS + "unlisted/source.json", valid, content, None),
        (OBJECTS + digest + ".txt", "text/plain", content, None),
        (key, valid, b'{"v":2}', None),
        (key, "image/png", content, None),
        (key, valid, content, "replace"),
        (storage.MANIFEST, valid, content, None),
    ):
        with pytest.raises(ValueError):
            r2.put(PUBLIC, path, body, mime, immutable=True, expected=expected)
    with pytest.raises(ValueError):
        r2.put(PUBLIC, storage.MANIFEST, content, "application/octet-stream")
    assert not client.writes
    assert r2.put(PUBLIC, key, content, valid, immutable=True) == tag(content)
    assert r2.put(PUBLIC, key, content, valid, immutable=True) == tag(content)
    assert client.writes == [(PUBLIC, key)]


def test_validation_index_drops_collected_objects_but_preserves_restored_bytes(tmp_path, public):
    client = Inventory()
    store = ObjectStore(tmp_path)
    refs = [store.put(str(i).encode(), "json") for i in range(3)]
    r2 = Storage(client)
    assert r2.upload(store, refs, public) == 3
    for ref in refs[:2]:
        del client.files[PUBLIC, OBJECTS + object_name(ref)]
    # One missing item is still referenced and must be uploaded and kept.
    assert r2.upload(store, [refs[0]], public) == 1
    entries = storage._unpack_validation(client.files[PRIVATE, VALIDATION][0], public)
    assert entries.keys() == {object_name(refs[0]), object_name(refs[2])}
    del client.files[PUBLIC, OBJECTS + object_name(refs[2])]
    assert r2.upload(store, [refs[0]], public) == 0
    assert storage._unpack_validation(client.files[PRIVATE, VALIDATION][0], public).keys() == {object_name(refs[0])}


def test_preflight_charges_only_net_validation_growth_before_any_put(tmp_path, public):
    client = Inventory()
    store = ObjectStore(tmp_path)
    refs = [store.put(str(i).encode(), "json") for i in range(82)]
    r2 = Storage(client)
    for ref in refs[:40]:
        seed(client, ref, store.read(ref))
    with pytest.raises(ValueError, match="Storage budget"):
        r2.upload(store, refs[:41], public, validation_headroom=1)
    assert not client.writes
    assert r2.upload(store, refs[:41], public) == 1
    assert len(client.files[PRIVATE, VALIDATION][0]) > 512
    # A full second copy cannot fit, but replacing the old index can.
    assert r2.upload(store, refs[:42], public, validation_headroom=512) == 1
    client.writes.clear()
    assert r2.upload(store, refs[:42], public, validation_headroom=0) == 0
    with pytest.raises(ValueError, match="Storage budget"):
        r2.upload(store, refs, public, validation_headroom=0)
    assert not client.writes


def test_paged_inventory_reuses_validations_across_releases_and_rollback(tmp_path, public):
    client = Inventory()
    store = ObjectStore(tmp_path)
    refs = []
    for i in range(1001):
        data = str(i).encode()
        ref = {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(), "ext": "jpg"}
        seed(client, ref, data)
        refs.append(ref)
    assert Storage(client).upload(store, refs, public) == 0
    assert client.pages == 2 and len(client.reads) == 1002
    assert client.writes == [(PRIVATE, VALIDATION)]
    client.reads.clear()
    assert Storage(client).upload(store, iter(refs), public) == 0
    assert client.pages == 4 and client.reads == [(PRIVATE, VALIDATION)]
    assert client.writes == [(PRIVATE, VALIDATION)]

    new = store.put(b"new", "zip")
    assert Storage(client).upload(store, [new, new], public) == 1
    key = OBJECTS + object_name(new)
    assert client.writes == [(PRIVATE, VALIDATION), (PUBLIC, key), (PRIVATE, VALIDATION)]
    assert client.reads[-1] == (PUBLIC, key)
    client.reads.clear()
    assert Storage(client).upload(store, refs, public) == 0
    assert client.reads == [(PRIVATE, VALIDATION)] and len(client.writes) == 3


@pytest.mark.parametrize("ext", ["png", "webp", "zip", "json"])
def test_changed_equal_length_object_is_read_even_with_local_copy(tmp_path, public, ext):
    client = Inventory()
    store = ObjectStore(tmp_path)
    ref = store.put(b"good", ext)
    key = seed(client, ref, b"good")
    assert Storage(client).upload(store, [ref], public) == 0
    assert client.reads == [(PRIVATE, VALIDATION)]  # SHA-checked local cold start
    seed(client, ref, b"evil")
    with pytest.raises(ValueError, match="integrity"):
        Storage(client).upload(store, [ref], public)
    assert client.reads[-1] == (PUBLIC, key)
    assert client.writes == [(PRIVATE, VALIDATION)]


@pytest.mark.parametrize("unknown", [None, 'W/"weak"', '"1234-2"', "opaque"])
def test_unknown_list_tag_always_requires_sha_check(tmp_path, public, unknown):
    client = Inventory()
    store = ObjectStore(tmp_path)
    ref = store.put(b"good", "webp")
    key = seed(client, ref, b"good")
    client.files[PUBLIC, key] = b"good", unknown
    assert Storage(client).upload(store, [ref], public) == 0
    client.files[PUBLIC, key] = b"evil", unknown
    with pytest.raises(ValueError, match="integrity"):
        Storage(client).upload(store, [ref], public)
    assert client.reads.count((PUBLIC, key)) == 2


def test_missing_validation_or_missing_object_never_counts_as_a_hit(tmp_path, public):
    client = Inventory()
    store = ObjectStore(tmp_path)
    ref = store.put(b"good", "jpg")
    key = seed(client, ref, b"good")
    Storage(client).upload(store, [ref], public)
    store.path(ref).unlink()
    del client.files[PRIVATE, VALIDATION]
    assert Storage(client).upload(store, [ref], public) == 0
    assert client.reads[-1] == (PUBLIC, key)
    seed(client, ref, b"bad size")
    with pytest.raises(ValueError, match="size"):
        Storage(client).upload(store, [ref], public)
    del client.files[PUBLIC, key]
    with pytest.raises(FileNotFoundError):
        Storage(client).upload(store, [ref], public)


def test_invalid_local_bytes_cannot_seed_validation(tmp_path, public):
    client = Inventory()
    store = ObjectStore(tmp_path)
    ref = store.put(b"good", "webp")
    store.path(ref).write_bytes(b"evil")
    seed(client, ref, b"evil")
    with pytest.raises(ValueError, match="integrity"):
        Storage(client).upload(store, [ref], public)
    assert not client.writes


@pytest.mark.parametrize("failure", ["missing", "corrupt", "denied"])
def test_readback_failure_never_commits_validation(tmp_path, public, monkeypatch, failure):
    client = Inventory()
    store = ObjectStore(tmp_path)
    ref = store.put(b"good", "zip")
    key = OBJECTS + object_name(ref)
    get = client.get_object

    def fetch(Bucket, Key):
        if Bucket == PUBLIC:
            if failure == "denied":
                raise ClientError({"Error": {"Code": "AccessDenied"}}, "GetObject")
            if failure == "missing":
                del client.files[PUBLIC, key]
            else:
                seed(client, ref, b"evil")
        return get(Bucket, Key)

    monkeypatch.setattr(client, "get_object", fetch)
    with pytest.raises(ClientError if failure == "denied" else ValueError):
        Storage(client).upload(store, [ref], public)
    assert client.writes == [(PUBLIC, key)]


@pytest.mark.parametrize("forgery", ["tampered", "unsigned", "freshness", "journal"])
def test_corrupt_validation_cannot_authorize_new_fingerprint(tmp_path, public, forgery):
    client = Inventory()
    store = ObjectStore(tmp_path)
    ref = store.put(b"good", "png")
    seed(client, ref, b"good")
    Storage(client).upload(store, [ref], public)
    seed(client, ref, b"evil")
    doc = json.loads(gzip.decompress(client.files[PRIVATE, VALIDATION][0]))
    record = doc["record"]
    record["objects"][object_name(ref)][1] = tag(b"evil")
    if forgery == "tampered":
        raw = as_json(doc)
    elif forgery == "unsigned":
        digest = hashlib.sha256(as_json(record["objects"])).hexdigest()
        raw = as_json({"sha256": digest, **record})
    else:
        raw = release.seal(forgery, record)
    damaged = gzip.compress(raw)
    client.files[PRIVATE, VALIDATION] = damaged, tag(damaged)
    with pytest.raises(ValueError, match="Untrusted"):
        Storage(client).upload(store, [ref], public)
    assert client.writes == [(PRIVATE, VALIDATION)]


@pytest.mark.parametrize("local", [True, False])
def test_unsigned_v1_is_ignored_and_v2_is_rebuilt_from_checked_bytes(tmp_path, public, local):
    client = Inventory()
    store = ObjectStore(tmp_path)
    ref = store.put(b"good", "png")
    if not local:
        store.path(ref).unlink()
    key = seed(client, ref, b"evil")
    old_key = "validation/v1/objects.json.gz"
    entries = {object_name(ref): [4, tag(b"evil")]}
    raw = as_json({"objects": entries, "sha256": hashlib.sha256(as_json(entries)).hexdigest()})
    old = gzip.compress(raw)
    client.files[PRIVATE, old_key] = old, tag(old)
    with pytest.raises(ValueError, match="integrity"):
        Storage(client).upload(store, [ref], public)
    assert client.reads == [(PRIVATE, VALIDATION), (PUBLIC, key)] and not client.writes
    client.reads.clear()
    seed(client, ref, b"good")
    assert Storage(client).upload(store, [ref], public) == 0
    assert client.reads == [(PRIVATE, VALIDATION)] + ([] if local else [(PUBLIC, key)])
    assert client.writes == [(PRIVATE, "validation/v2/objects.json.gz")]
    signed = gzip.decompress(client.files[PRIVATE, VALIDATION][0])
    assert release.open_record("objects", signed, public) == {"objects": {object_name(ref): [4, tag(b"good")]}}
    assert client.files[PRIVATE, old_key] == (old, tag(old))


def test_mismatched_key_cannot_create_or_reuse_index(tmp_path, public):
    client = Inventory()
    store = ObjectStore(tmp_path)
    ref = store.put(b"good", "png")
    seed(client, ref, b"good")
    other = ec.generate_private_key(ec.SECP256R1()).public_key()
    with pytest.raises(ValueError, match="Untrusted"):
        Storage(client).upload(store, [ref], other)
    assert not client.writes
    assert Storage(client).upload(store, [ref], public) == 0
    with pytest.raises(ValueError, match="Untrusted"):
        Storage(client).upload(store, [ref], other)
    assert client.writes == [(PRIVATE, VALIDATION)]


@pytest.mark.parametrize("existing", [False, True])
def test_concurrent_validation_write_aborts_without_overwriting(tmp_path, public, monkeypatch, existing):
    client = Inventory()
    store = ObjectStore(tmp_path)
    a, b, c = [store.put(data, "jpg") for data in (b"a", b"b", b"c")]
    for ref in (a, b, c):
        seed(client, ref, store.read(ref))
    if existing:
        Storage(client).upload(store, [a], public)
    put = client.put_object

    def race(**kwargs):
        assert (kwargs["Bucket"], kwargs["Key"]) == (PRIVATE, VALIDATION)
        monkeypatch.setattr(client, "put_object", put)
        Storage(client).upload(store, [b], public)
        return put(**kwargs)

    monkeypatch.setattr(client, "put_object", race)
    with pytest.raises(RuntimeError, match="Concurrent"):
        Storage(client).upload(store, [c], public)
    client.reads.clear()
    Storage(client).upload(ObjectStore(tmp_path / "empty"), [b, c], public)
    assert client.reads == [(PRIVATE, VALIDATION), (PUBLIC, OBJECTS + object_name(c))]


@pytest.mark.parametrize("failures", [2, 3])
def test_stream_timeout_restarts_get_with_bounded_backoff(monkeypatch, failures):
    sleeps, streams = [], []
    monkeypatch.setattr(storage.time, "sleep", sleeps.append)

    class Interrupted(BytesIO):
        def read(self, size):
            super().read(1)
            raise HTTPTimeout(None, "object", "timeout")

    def fetch(**kwargs):
        body = Interrupted(b"lost") if len(streams) < failures else BytesIO(b"good")
        streams.append(body)
        return {"Body": StreamingBody(body, 4), "ETag": str(len(streams)), "ContentLength": 4}

    client = Inventory()
    monkeypatch.setattr(client, "get_object", fetch)
    if failures == 3:
        with pytest.raises(ReadTimeoutError):
            Storage(client).get(PUBLIC, "key", 4)
    else:
        assert Storage(client).get(PUBLIC, "key", 4) == (b"good", "3")
    assert sleeps == [0.5, 1.0]
    assert len(streams) == 3 and all(stream.closed for stream in streams)


def test_get_failure_is_not_absence(tmp_path, public, monkeypatch):
    client = Inventory()

    def denied(**kwargs):
        raise ClientError({"Error": {"Code": "AccessDenied"}}, "GetObject")

    monkeypatch.setattr(client, "get_object", denied)
    with pytest.raises(ClientError, match="AccessDenied"):
        Storage(client).upload(ObjectStore(tmp_path), [], public)
    assert not client.writes
