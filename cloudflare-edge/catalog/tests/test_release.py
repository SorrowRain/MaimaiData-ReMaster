import base64
import hashlib
import json

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec

from starfold_catalog import feeds, release, snapshot
from starfold_catalog.objects import ObjectStore, as_json, object_name


@pytest.fixture
def pub(monkeypatch):
    key = ec.generate_private_key(ec.SECP256R1())
    monkeypatch.setenv("CATALOG_SIGNING_KEY", key.private_bytes(
        serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()).decode())
    return key.public_key()


def test_manifest_cannot_cross_audience_or_merge_mutated_objects(tmp_path, pub):
    ref = {**ObjectStore(tmp_path).put(b"[1]", "json"), "count": 1}
    doc = release.unsigned(1800000000, {"songs": ref}, {"jacket": ref})
    envelope = release.sign(doc, pub)
    assert release.verify(envelope, pub) == doc
    altered = json.loads(envelope)
    altered["signed"] = base64.b64encode(as_json({**doc, "configVersion": 1800000001})).decode()
    with pytest.raises(ValueError):
        release.verify(as_json(altered), pub)
    with pytest.raises(ValueError):
        release.sign({**doc, "audience": "bootstrap"}, pub)
    with pytest.raises(ValueError):
        release.sign({**doc, "schemaVersion": 2}, pub)
    with pytest.raises(ValueError):
        release.verify(envelope, ec.generate_private_key(ec.SECP256R1()).public_key())
    with pytest.raises(ValueError):
        release.verify(b"x" * (release.MAX_MANIFEST + 1), pub)


@pytest.mark.parametrize("field,value", [
    ("ext", "../x"), ("ext", "html"), ("bytes", -1), ("bytes", True), ("sha256", "Z" * 64), ("sha256", "../")
])
def test_untrusted_object_reference(field, value):
    with pytest.raises(ValueError):
        object_name({"sha256": "0" * 64, "ext": "json", "bytes": 1, field: value})


def test_projection_filters_future_fields_without_modifying_source_bytes():
    raw = as_json({"songs": [{"id": 1, "title": "　", "player": "private",
                             "difficulties": {"dx": [{"notes": {"tap": 0, "other": "private"}}]}}],
                   "players": [42], "token": "private"})
    observed = feeds.parse("songs", raw)
    assert observed == {"songs": [{"id": 1, "title": "　", "difficulties": {"dx": [{"notes": {"tap": 0}}]}}]}
    assert b"private" in raw
    for bad in (b'{"songs":[{"title":{"extra":7}}]}', b'{"songs":[{"bpm":NaN}]}', b'{}\xff'):
        with pytest.raises(ValueError):
            feeds.parse("songs", bad)


def test_reject_mass_replacement_even_when_count_is_equal():
    one = {"icons": [{"id": i} for i in range(1100)]}
    two = {"icons": [{"id": i + 10000} for i in range(1100)]}
    assert feeds.validate("icon", one) == 1100
    with pytest.raises(ValueError, match="identities"):
        feeds.validate("icon", two, one)
    one["icons"].append({"id": 0})
    with pytest.raises(ValueError, match="duplicate"):
        feeds.validate("icon", one)


def test_decompression_bounds_and_private_path():
    import gzip
    expected = b"x" * 4096
    compressed = gzip.compress(expected, mtime=0)
    assert snapshot.unpack(compressed, 4096) == expected
    with pytest.raises(ValueError):
        snapshot.unpack(compressed, 4095)
    with pytest.raises(ValueError):
        snapshot.raw_path("../../alias", {"sha256": hashlib.sha256(expected).hexdigest()})


def test_no_redirects_and_actual_bytes_bounded_even_without_length():
    class Response:
        status_code = 302
        headers = {"Location": "https://other.invalid/"}
        def __enter__(self):
            return self
        def __exit__(self, *args):
            pass
        def iter_content(self, size):
            yield b"1234"
            yield b"56"

    class Session:
        def get(self, url, **kwargs):
            assert kwargs["allow_redirects"] is False
            assert kwargs["stream"]
            assert "Authorization" not in kwargs["headers"]
            return Response()

    with pytest.raises(ValueError, match="302"):
        feeds.download("https://example.invalid/", 6, session=Session())
    Response.status_code = 200
    with pytest.raises(ValueError, match="size"):
        feeds.download("https://example.invalid/", 5, session=Session())
    assert feeds.download("https://example.invalid/", 6, session=Session())[0] == b"123456"


def test_archive_cannot_be_replaced_by_active_or_slightly_smaller_set():
    songs = [{"id": i, "difficulties": {"standard": [{}] * 4}} for i in range(1443)]
    archive = {"songs": songs, "versions": [{"version": 20500}, {"version": 26000}],
               "genres": [{"id": i % 7, "genre": str(i)} for i in range(10)]}
    assert feeds.validate("songs-all", archive) == 1443
    with pytest.raises(ValueError, match="historical"):
        feeds.validate("songs-all", {**archive, "songs": songs[:-1]}, archive)
    with pytest.raises(ValueError, match="historical"):
        feeds.validate("songs-all", {**archive, "versions": [{"version": 26000}]})
    with pytest.raises(ValueError, match="historical"):
        feeds.validate("songs-all", {**archive, "genres": archive["genres"][:-1]})


def test_reject_well_sized_unusable_stats_and_aliases():
    stats = {"diff_data": dict.fromkeys(range(20)), "charts": {
        str(i): [{"cnt": 42}, {"fit_diff": 0}, {}, {"fit_diff": None}] for i in range(1, 1401)}}
    with pytest.raises(ValueError, match="measured"):
        feeds.validate("stats", stats)
    with pytest.raises(ValueError, match="floor"):
        feeds.validate("aliases", {"aliases": [{"song_id": i, "aliases": ["  ", ""]} for i in range(1, 1101)]})


def test_delayed_scheduled_collection_uses_expected_slot(tmp_path, monkeypatch):
    monkeypatch.setattr(snapshot, "_download_one", lambda name, directory: True)
    for hour, expected in [(1, feeds.FEEDS.keys()), (3, {"songs", "music"}),
                           (7, {"songs", "music", "stats", "aliases", "zetaraku", "dxrating"})]:
        path = tmp_path / str(hour)
        snapshot.collect(path, hour)
        assert set(json.loads((path / "fetch-status.json").read_bytes())) == set(expected)


@pytest.mark.parametrize("slot", [None, 0, 2, 6])
def test_artwork_and_publisher_use_same_collection_scope(tmp_path, monkeypatch, slot):
    from starfold_catalog import __main__, resources
    monkeypatch.setattr(snapshot, "_download_one", lambda name, directory: True)
    flags = [] if slot is None else ["--scheduled", str(slot)]
    expected = {name for name, feed in feeds.FEEDS.items() if slot is None or slot % feed.hours == 0}
    artwork = {name for names in resources.SOURCES.values() for name in names}
    for job, extra in (("metadata", []), ("staging", ["--artwork-only"])):
        path = tmp_path / job
        monkeypatch.setattr("sys.argv", ["catalog", "collect", "--incoming", str(path), *flags, *extra])
        __main__.main()
        sources = set(json.loads((path / "fetch-status.json").read_bytes()))
        assert sources == (expected & artwork if extra else expected)
