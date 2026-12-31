"""Exercise the handoff with only synthetic images and a local signed Edge."""

import base64
import json
from io import BytesIO
from types import SimpleNamespace

import pytest
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import ec
from PIL import Image

from starfold_catalog import feeds, media, release, resources, snapshot, stage
from starfold_catalog.objects import ObjectStore, as_json


def image(color, fmt="PNG"):
    out = BytesIO()
    Image.new("RGB", (250, 220), color).save(out, fmt)
    return out.getvalue()


@pytest.fixture
def edge(tmp_path, monkeypatch):
    key = ec.generate_private_key(ec.SECP256R1())
    monkeypatch.setattr(release, "_signature", lambda data: base64.b64encode(
        key.sign(data, ec.ECDSA(hashes.SHA256()))).decode())
    monkeypatch.setattr(resources, "MINIMUMS", dict.fromkeys(resources.KINDS_WITH_FEED, 1))
    monkeypatch.setattr(feeds, "validate", lambda key, data, old=None: feeds.count(key, data))
    monkeypatch.setattr(stage.time, "time", lambda: 1800000000)
    monkeypatch.setattr(resources.time, "sleep", lambda _: None)
    monkeypatch.delenv("GITHUB_EVENT_NAME", raising=False)
    data = {
        "songs": {"songs": [{"id": 10008}]}, "songs-all": {"songs": [{"id": 8}]},
        "music": [{"id": "8"}], "zetaraku": {"songs": [{"imageName": "a" * 64 + ".png"}]},
        "dxrating": {"songs": [{"id": "8"}], "versions": []},
        **{kind: {kind + "s": [{"id": 1}]} for kind in ("icon", "frame", "plate")},
    }
    objects = ObjectStore(tmp_path / "edge")
    refs = {k: {**objects.put(as_json(v), "json"), "count": 1} for k, v in data.items()}
    prior = {}
    for kind, keys in resources.identities(data).items():
        entry = media.encode(kind, image("red"), objects)
        index = media.build_index(kind, dict.fromkeys(keys, entry), objects)
        prior[kind] = {**objects.put(as_json(index), "json"), "count": 1}
    work, incoming = tmp_path / "work", tmp_path / "incoming"
    incoming.mkdir()
    body = release.unsigned(1799999999, refs, prior)
    e = SimpleNamespace(public=key.public_key(), previous=prior, data=data, work=work,
                        store=ObjectStore(work / "public"), incoming=incoming,
                        marker=work / "prepared.json", urls=[], body=body,
                        r2=SimpleNamespace(read_object=objects.read), raw=release.sign(body, key.public_key()))

    def download(url, limit):
        e.urls.append(url)
        if url == release.ROOT + "manifest.json":
            return e.raw, None
        if url.startswith(release.ROOT + "objects/"):
            return (objects.directory / url.split("/")[-1]).read_bytes(), None
        assert url.startswith(("https://assets2.lxns.net/maimai/", feeds.ZETA + "img/cover/"))
        return image("blue", "JPEG"), None

    monkeypatch.setattr(feeds, "download", download)
    return e


def collect(e, status):
    (e.incoming / "fetch-status.json").write_bytes(as_json(status))
    for k, ok in status.items():
        if ok:
            (e.incoming / f"{k}.json").write_bytes(as_json(e.data[k]))
    stage.prepare(e.public, e.work, e.incoming, None)


def offline(monkeypatch):
    def forbidden(*args, **kwargs):
        pytest.fail("Network or decoding attempted during offline publication")

    monkeypatch.setattr(feeds, "download", forbidden)
    monkeypatch.setattr(Image, "open", forbidden)


def test_new_image_only_and_publish_without_decoder(edge, monkeypatch):
    e = edge
    e.data["songs"]["songs"].append({"id": 10009})
    e.data["music"].append({"id": "9"})
    collect(e, {"songs": True, "music": True, "frame": True})
    assert [url for url in e.urls if not url.startswith(release.ROOT)] == [
        "https://assets2.lxns.net/maimai/jacket/9.png"]
    offline(monkeypatch)
    updates = stage.load(e.store, e.data, e.previous, None)
    assert updates.keys() == {"jacket"} and updates["jacket"].keys() == {"9"}
    refs, indexes = resources.build(e.store, e.r2, e.data, e.previous, updates, offline=True)
    assert {kind for kind in refs if refs[kind] != e.previous[kind]} == {"jacket"}
    assert indexes["jacket"]["items"]["9"]["original"]["ext"] == "jpg"
    with pytest.raises(ValueError, match="unresolved"):
        resources.build(e.store, e.r2, e.data, e.previous, {}, offline=True)


def test_failed_pair_freezes_both_and_no_unchanged_download(edge, monkeypatch):
    e = edge
    e.data["songs"]["songs"].append({"id": 9})
    e.data["zetaraku"]["songs"].append({"imageName": "b" * 64 + ".png"})
    monkeypatch.setattr(Image, "open", lambda *_a, **_kw: pytest.fail("unexpected decode"))
    collect(e, {"songs": True, "music": False, "zetaraku": True, "dxrating": False, "icon": True})
    assert len(e.urls) == 2 and e.urls[-1].endswith(e.previous["icon"]["sha256"] + ".json")
    assert stage.load(e.store, e.data, e.previous, None) == {}


@pytest.mark.parametrize("failed", ["dxrating", "music", "songs", "songs-all", "icon"])
def test_publisher_freezes_only_failed_sources_after_successful_artwork(edge, monkeypatch, failed):
    e = edge
    cover = "b" * 64 + ".png"
    e.data["zetaraku"]["songs"].append({"imageName": cover})
    e.data["songs"]["songs"].append({"id": 9})
    e.data["music"].append({"id": "9"})
    e.data["songs-all"]["songs"].append({"id": 10})
    e.data["icon"]["icons"].append({"id": 2})
    # The artwork job does not fetch DXRating. It cannot predict a later failure.
    collect(e, {k: True for k in e.data if k != "dxrating"})
    offline(monkeypatch)

    # Use the original synthetic public bytes as the publisher's raw backups.
    monkeypatch.setattr(feeds, "FEEDS", {k: feeds.FEEDS[k] for k in e.data})
    monkeypatch.setattr(snapshot, "_available_raw", lambda r2, key, ref: r2.read_object(ref))
    status = {k: k != failed for k in e.data}
    (e.incoming / "fetch-status.json").write_bytes(as_json(status))
    (e.incoming / "fetch-started.json").write_bytes(as_json({k: 1800000000 for k in e.data if status[k]}))
    (e.incoming / "dxrating.json").write_bytes(as_json(e.data["dxrating"]))
    snap = snapshot.assemble(e.incoming, e.body["payload"]["datasets"], e.r2, 1800000001)
    assert snap.failures == [failed]
    with pytest.raises(ValueError, match="targets"):
        stage.load(e.store, snap.datasets, e.previous, None)
    updates = stage.load(e.store, snap.datasets, e.previous, None, failures=snap.failures)
    expected = {"jacket": {"9", "10"}, "icon": {"2"}, "overseas": {cover}}
    if failed in ("music", "songs"):
        expected["jacket"].remove("9")
    elif failed == "songs-all":
        expected["jacket"].remove("10")
    else:
        del expected["overseas" if failed == "dxrating" else "icon"]
    assert {kind: set(items) for kind, items in updates.items()} == expected
    refs, indexes = resources.build(e.store, e.r2, snap.datasets, e.previous, updates, offline=True)
    assert {kind for kind in refs if refs[kind] != e.previous[kind]} == expected.keys()
    assert {kind: set(index["items"]) for kind, index in indexes.items()} == resources.identities(snap.datasets)


def test_frozen_feed_does_not_authorize_other_targets_or_bypass_index_checks(edge, monkeypatch):
    e = edge
    e.data["icon"]["icons"].append({"id": 2})
    collect(e, {"icon": True})
    e.data["icon"]["icons"].pop()
    offline(monkeypatch)
    with pytest.raises(ValueError, match="targets"):
        stage.load(e.store, e.data, e.previous, None, failures=["dxrating"])
    with monkeypatch.context() as patch:
        patch.setattr(resources, "IMAGE_BUDGET", 0)
        with pytest.raises(ValueError, match="targets"):
            stage.load(e.store, e.data, e.previous, None, failures=["icon"])
    doc = json.loads(e.marker.read_bytes())
    e.marker.write_bytes(as_json(doc | {"failures": ["icon"]}))
    with pytest.raises(ValueError, match="stale"):
        stage.load(e.store, e.data, e.previous, None)
    extra = doc["additions"]["icon"]["2"]
    e.marker.write_bytes(as_json(doc | {"additions": {"icon": {"02": extra}}}))
    with pytest.raises(ValueError, match="targets"):
        stage.load(e.store, e.data, e.previous, None, failures=["icon"])
    doc["refresh"] = ["icon", "2"]
    e.marker.write_bytes(as_json(doc))
    with pytest.raises(ValueError, match="targets"):
        stage.load(e.store, e.data, e.previous, ("icon", "2"), failures=["icon"])
    doc["refresh"] = None
    e.marker.write_bytes(as_json(doc))
    e.store.path(e.previous["icon"]).write_bytes(b"{}")
    with pytest.raises(ValueError, match="integrity"):
        stage.load(e.store, e.data, e.previous, None, failures=["icon"])


def test_refresh_must_be_requested_and_must_be_consumed(edge, monkeypatch):
    e = edge
    target = ("jacket", "8")
    stage.prepare(e.public, e.work, None, target)
    offline(monkeypatch)
    with pytest.raises(ValueError, match="stale"):
        stage.load(e.store, e.data, e.previous, None)
    updates = stage.load(e.store, e.data, e.previous, target)
    _, indexes = resources.build(e.store, e.r2, e.data, e.previous, updates, offline=True, refresh=target)
    assert indexes["jacket"]["items"]["8"]["original"] == updates["jacket"]["8"]["original"]
    with pytest.raises(ValueError, match="refresh"):
        resources.build(e.store, e.r2, e.data, e.previous, {}, offline=True, refresh=target)
    doc = json.loads(e.marker.read_bytes())
    doc["refresh"] = None
    e.marker.write_bytes(as_json(doc))
    with pytest.raises(ValueError, match="replace"):
        stage.load(e.store, e.data, e.previous, None)
    # A previously indexed supplemental ID can be absent from current datasets.
    e.data["songs"]["songs"] = e.data["songs-all"]["songs"] = [{"id": 9}]
    e.data["music"] = [{"id": "9"}]
    with pytest.raises(ValueError, match="replace"):
        stage.load(e.store, e.data, e.previous, None, failures=["music"])


def test_expiry_and_recovery_still_require_the_current_resource_graph(edge, monkeypatch):
    e = edge
    monkeypatch.setattr(stage.time, "time", lambda: e.body["configVersion"] + release.VALID_FOR)
    with pytest.raises(ValueError, match="validity"):
        collect(e, {"icon": True})
    monkeypatch.setenv("GITHUB_EVENT_NAME", "workflow_dispatch")
    collect(e, {"icon": True})
    assert stage.load(e.store, e.data, e.previous, None) == {}
    newer = e.previous | {"icon": e.previous["plate"]}
    with pytest.raises(ValueError, match="stale"):
        stage.load(e.store, e.data, newer, None)
    monkeypatch.setattr(stage.time, "time", lambda: e.body["configVersion"] - 1)
    with pytest.raises(ValueError, match="validity"):
        stage.prepare(e.public, e.work, None, ("icon", "1"))


def test_untrusted_manifest_no_image_fetch(edge):
    e = edge
    with pytest.raises(ValueError, match="Untrusted"):
        stage.prepare(ec.generate_private_key(ec.SECP256R1()).public_key(), e.work, None, ("icon", "1"))
    assert len(e.urls) == 1 and not e.marker.exists()


@pytest.mark.parametrize("mutation", [
    "unknown", "replacement", "extra", "boolean", "size", "traversal", "object", "base-index", "link",
])
def test_untrusted_handoff(edge, mutation):
    e = edge
    e.data["icon"]["icons"].append({"id": 2})
    collect(e, {"icon": True})
    doc = json.loads(e.marker.read_bytes())
    changes = doc["additions"]["icon"]
    ref = changes["2"]["thumb"]
    if mutation == "unknown":
        changes["3"] = changes.pop("2")
    elif mutation == "replacement":
        changes["1"] = changes.pop("2")
    elif mutation == "extra":
        ref["url"] = "file:///invalid"
    elif mutation == "boolean":
        ref["width"] = True
    elif mutation == "size":
        ref["height"] -= 1
    elif mutation == "traversal":
        ref["sha256"] = "../invalid"
    elif mutation == "base-index":
        e.store.path(e.previous["icon"]).write_bytes(b"{}")
    elif mutation == "object":
        e.store.path(ref).write_bytes(b"x" * ref["bytes"])
    elif mutation == "link":
        file = e.store.path(ref)
        file.rename(e.work / "copy")
        file.symlink_to(e.work / "copy")
    e.marker.write_bytes(as_json(doc))
    with pytest.raises(ValueError):
        stage.load(e.store, e.data, e.previous, None)


def test_budget_is_checked_before_any_third_party_request(edge, monkeypatch):
    monkeypatch.setattr(resources, "IMAGE_BUDGET", 1)
    edge.data["icon"]["icons"].extend([{"id": 2}, {"id": 3}])
    with pytest.raises(ValueError, match="Too many"):
        collect(edge, {"icon": True})
    assert all(url.startswith(release.ROOT) for url in edge.urls)


def test_all_production_groups_required():
    assert set(resources.MINIMUMS) == {
        "jacket", "overseas", "plate", "icon", "frame", "chara", "partner", "partner-result", "rights"}
    refs = {kind: {"count": count} for kind, count in resources.MINIMUMS.items()}
    resources.check_coverage(refs)
    for kind in refs:
        with pytest.raises(ValueError, match=kind):
            resources.check_coverage({k: v for k, v in refs.items() if kind != k})
        with pytest.raises(ValueError, match=kind):
            resources.check_coverage(refs | {kind: {"count": refs[kind]["count"] - 1}})


@pytest.mark.parametrize("fmt", ["PNG", "JPEG", "WEBP"])
def test_offline_header_checks_support_encoded_formats(tmp_path, monkeypatch, fmt):
    store = ObjectStore(tmp_path)
    src = BytesIO()
    Image.new("RGB" if fmt == "JPEG" else "RGBA", (720, 116),
              "blue" if fmt == "JPEG" else (1, 2, 3, 160)).save(src, fmt, progressive=True)
    item = media.encode("plate", src.getvalue(), store)
    offline(monkeypatch)
    stage._check_item(store, "plate", item)
    item["original"].update(store.put(b"<html>not an image</html>", "png"))
    with pytest.raises(ValueError, match="header"):
        stage._check_item(store, "plate", item)


def test_refuses_offline_overwrite_even_if_called_directly(edge, monkeypatch):
    e = edge
    update = media.encode("plate", image("green"), e.store)
    offline(monkeypatch)
    for identity in ("1", "99"):
        with pytest.raises(ValueError, match="outside"):
            resources.build(e.store, e.r2, e.data, e.previous, {"plate": {identity: update}}, offline=True)


def test_unchanged_missing_production_group_fails_build(edge, monkeypatch):
    monkeypatch.setitem(resources.MINIMUMS, "rights", 1)
    offline(monkeypatch)
    with pytest.raises(ValueError, match="rights"):
        resources.build(edge.store, edge.r2, edge.data, edge.previous, {}, offline=True)
