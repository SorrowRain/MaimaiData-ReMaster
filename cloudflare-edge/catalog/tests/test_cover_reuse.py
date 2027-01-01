"""Cross-region cover equivalence, staging isolation and native lookup rules."""

from copy import deepcopy
from io import BytesIO
import json

import pytest
from PIL import Image

from starfold_catalog import canonical, checks, cover_reuse, cover_review, feeds, publish, resources, stage
from starfold_catalog.objects import MANIFEST, ObjectStore, as_json
from starfold_catalog.storage import PUBLIC
from test_canonical import domestic, overseas, sample
from test_publish import signed_world as signed_world
from test_publish import world as world

KEY = "a" * 64 + ".png"


def test_pair_requires_unique_native_chart_family_and_independent_identity():
    data = sample()
    row = data["zetaraku"]["songs"][0]
    row["imageName"] = KEY
    data["dxrating"]["songs"][0]["imageName"] = KEY[:-4]
    graph = canonical.build(data)["catalog"]
    assert cover_reuse.candidates(data, graph) == {KEY: "1422"}
    assert cover_reuse.candidates(data, {"songs": {}}) == {}
    # A foreign-only SD chart on the same art keeps the whole foreign image.
    sd = deepcopy(row["sheets"][0])
    sd.update(type="std", regions={"jp": False, "intl": True})
    row["sheets"].append(sd)
    assert not cover_reuse.candidates(data)
    sd["regions"]["intl"] = False
    assert cover_reuse.candidates(data) == {KEY: "1422"}
    # An inactive or ambiguous domestic entry cannot accidentally be a substitute.
    data["songs"]["songs"][0]["disabled"] = True
    assert not cover_reuse.candidates(data)
    data["songs"]["songs"][0]["disabled"] = False
    data["songs"]["songs"].append(domestic(100))
    assert not cover_reuse.candidates(data)


def test_mixed_owners_and_reverse_collisions_never_merge():
    data = sample()
    row = data["zetaraku"]["songs"][0]
    other = overseas(False, title="Another", sid="b")
    data["zetaraku"]["songs"].append(other)
    assert not cover_reuse.candidates(data)
    other["title"] = row["title"]
    other["imageName"] = "b" * 64 + ".png"
    assert not cover_reuse.candidates(data)
    # One visible JP/INTL claimant for this source is now foreign-only.
    other["imageName"] = row["imageName"]
    other["category"] = "宴会場"
    other["sheets"][0]["type"] = "utage"
    assert not cover_reuse.candidates(data)


def test_native_genre_and_special_title_are_checked():
    cn = domestic(10555, title="Link")
    cn["genre"] = "POPSアニメ"
    z = overseas(False, title="Link", sid="Link (2)")
    z.update(category="POPS＆アニメ", imageName=KEY)
    data = {"songs": {"songs": [cn]}, "zetaraku": {"songs": [z]}}
    assert not cover_reuse.candidates(data)
    cn["title"] = "Link(CoF)"
    assert cover_reuse.candidates(data) == {KEY: "555"}
    z["category"] = "maimai"
    assert not cover_reuse.candidates(data)


def test_review_bound_to_prior_indexes_and_changed_artwork_is_retained():
    data = sample()
    graph = canonical.build(data)["catalog"]
    k = data["zetaraku"]["songs"][0]["imageName"]
    valid = cover_reuse.Review({k: "1422"})
    empty = cover_reuse.Review()
    item = {"original": {"sha256": "a" * 64}, "thumb": {"sha256": "b" * 64}}
    previous = {"jacket": {"items": {"1422": item}}, "overseas": {"items": {k: item}}}
    refs = {"overseas": {"sha256": "c" * 64}, "jacket": {"sha256": "d" * 64}}
    encoded = cover_reuse.encode_review(refs, previous, valid)
    assert cover_reuse.decode_review(encoded, refs, previous) == valid
    for bad in ("", "x" * 65537, "{}", "false", "[]", encoded.replace("[0,", "[true,"),
                encoded.replace("[0,", "[-1,"), encoded.replace("1422", "99"), encoded + " "):
        assert not cover_reuse.decode_review(bad, refs, previous)
    assert not cover_reuse.decode_review(encoded, refs | {"jacket": refs["overseas"]}, previous)
    assert cover_reuse.approved(data, graph, previous, {}, valid) == valid
    assert not cover_reuse.approved(data, graph, previous, {}, empty)
    doc = {"shared": valid.shared, "reviewVersion": cover_reuse.REVIEW_VERSION + 1, "distinct": {}}
    previous["overseas"]["supplement"] = doc
    assert not cover_reuse.approved(data, graph, previous, {}, empty)
    doc["reviewVersion"] = cover_reuse.REVIEW_VERSION
    assert cover_reuse.approved(data, graph, previous, {}, empty) == valid
    for kind, target in (("jacket", "1422"), ("overseas", k)):
        assert not cover_reuse.approved(data, graph, previous, {}, valid, (kind, target))
        assert cover_reuse.approved(data, graph, previous, {kind: {target: item}}, empty, (kind, target)) == valid
        for role in ("original", "thumb"):
            update = {kind: {target: {**item, role: {"sha256": "c" * 64}}}}
            assert not cover_reuse.approved(data, graph, previous, update, valid)
    data["zetaraku"]["songs"][0]["title"] = "Unrelated"
    assert not cover_reuse.approved(data, graph, previous, {}, valid)


def test_native_category_does_not_accept_a_domestic_spelling_from_zetaraku():
    data = sample()
    data["songs"]["songs"][0]["genre"] = "POPSアニメ"
    data["zetaraku"]["songs"][0]["category"] = "POPSアニメ"
    assert not cover_reuse.candidates(data)


def test_rejections_are_bound_to_policy_and_images_like_positive_matches():
    data = sample()
    graph = canonical.build(data)["catalog"]
    key = data["zetaraku"]["songs"][0]["imageName"]
    item = {"original": {"sha256": "a" * 64}, "thumb": {"sha256": "b" * 64}}
    refs = {"jacket": item["original"], "overseas": item["thumb"]}
    indexes = {"jacket": {"items": {"1422": item}}, "overseas": {"items": {key: item}}}
    review = cover_reuse.Review(distinct={key: "1422"})
    raw = cover_reuse.encode_review(refs, indexes, review)
    assert cover_reuse.decode_review(raw, refs, indexes) == review
    doc = {"reviewVersion": cover_reuse.REVIEW_VERSION, "shared": {}, "distinct": review.distinct}
    indexes["overseas"]["supplement"] = doc
    empty = cover_reuse.Review()
    assert cover_reuse.approved(data, graph, indexes, {}, empty) == review
    changed = {"jacket": {"1422": dict(item, original={"sha256": "c" * 64})}}
    assert not cover_reuse.approved(data, graph, indexes, changed, empty)
    doc["reviewVersion"] += 1
    assert not cover_reuse.cached(indexes)
    assert not cover_reuse.approved(data, graph, indexes, {}, empty)
    conflict = as_json({**json.loads(raw), "pairs": [[0, 1422]]}).decode()
    assert not cover_reuse.decode_review(conflict, refs, indexes)


def test_ambiguous_party_song_retains_overseas_artwork_even_with_a_numeric_link():
    data = sample()
    cn = data["songs"]["songs"][0]
    cn.update(id=111422, genre="宴会場", difficulties={"utage": [{}]})
    zeta, dx = (data[k]["songs"][0] for k in ("zetaraku", "dxrating"))
    for row in (zeta, dx):
        row["category"] = "宴会場"
        row["sheets"][0].update(type="utage", difficulty="【協】")
    dx["sheets"][0].update(type="utage2p", internalId=111422)
    graph = {"songs": {"u:111422": {"sources": {"songs": cn, "zetaraku": zeta}}}}
    assert cover_reuse.candidates(data, graph) == {zeta["imageName"]: "1422"}
    for source in ("zetaraku", "dxrating"):
        duplicate = deepcopy(data)
        duplicate[source]["songs"].append(dict(duplicate[source]["songs"][0], songId="other", imageName=KEY))
        assert not cover_reuse.candidates(duplicate, graph)
    dx["artist"] = "other"
    assert not cover_reuse.candidates(data, graph)


def _webp(image):
    out = BytesIO()
    image.save(out, "WEBP", lossless=True)
    return out.getvalue()


def test_pixel_check_rejects_small_corner_marks_transparency_and_different_artwork():
    plain = Image.new("RGBA", (192, 192), (85, 85, 85, 255))
    baseline = _webp(plain)
    assert cover_review.similar(baseline, _webp(Image.new("RGB", (96, 96), (86, 83, 84))))
    for color in ("orange", (85, 85, 85, 220)):
        assert not cover_review.similar(baseline, _webp(Image.new("RGBA", plain.size, color)))
    # A tiny logo has a low global mean error, but must be kept separately.
    for mark, size in (((130, 130, 130, 255), (20, 20)), ("white", (1, 2)), ((85, 85, 85, 240), (1, 2))):
        changed = plain.copy()
        changed.paste(mark, (1, 1, size[0] + 1, size[1] + 1))
        assert not cover_review.similar(baseline, _webp(changed))
    small = Image.new("RGB", (64, 64), (85, 85, 85))
    small.paste((165, 165, 165), (0, 0, 3, 3))
    assert not cover_review.similar(baseline, _webp(small))
    for size in ((96, 97), (60, 60)):
        assert not cover_review.similar(baseline, _webp(Image.new("RGB", size, (85, 85, 85))))
    assert not cover_review.similar(baseline, b"invalid WebP")


def _artwork(world, monkeypatch, suffix=""):
    public = world.key.public_key()
    work = world.root / ("artwork" + suffix)
    monkeypatch.setattr(feeds, "download", lambda *_: (world.r2.require(PUBLIC, MANIFEST), None))
    monkeypatch.setattr(checks, "fetch_object", lambda ref, *, base: world.r2.read_object(ref))
    stage.prepare(public, work, world.input, None)
    return work


@pytest.mark.parametrize("same", [True, False])
def test_end_to_end_decision_and_offline_replay(world, monkeypatch, same):
    if same:
        Image.new("RGB", (80, 80), "orange").save(world.extra / "overseas" / KEY)
    world.run(bootstrap=True)
    work = _artwork(world, monkeypatch)
    doc = json.loads((work / "prepared.json").read_bytes())
    assert "matches" not in doc
    verdict = cover_review.review(world.key.public_key())
    assert len(json.loads(verdict)["pairs"]) == int(same)
    assert not doc["additions"]
    assert not list((work / "public").iterdir())
    # The signing job must never decode image bytes, including on first adoption.
    monkeypatch.setattr(Image, "open", lambda *_a, **_kw: pytest.fail("decoded pixels during signing"))
    world.now += 90
    report = publish.run(world.r2, world.key.public_key(), ObjectStore(work / "public"),
                         world.input, prepared=True, cover_review=verdict)
    indexes = resources.load_indexes(world.r2, world.head().payload["resources"])
    if same:
        assert report["overseasSupplement"]["shared"] == 1
        assert indexes["overseas"]["supplement"]["shared"] == {KEY: "1422"}
        _artwork(world, monkeypatch, "2")
        assert not json.loads(cover_review.review(world.key.public_key()))["pairs"]
        assert world.run()["action"] == "unchanged"
    else:
        assert "overseasSupplement" not in report
        assert "supplement" not in indexes["overseas"]


@pytest.mark.parametrize("matches", [True, {}, ["a" * 64]])
def test_reject_malformed_staged_verdicts(world, monkeypatch, matches):
    world.run(bootstrap=True)
    work = _artwork(world, monkeypatch)
    marker = work / "prepared.json"
    marker.write_bytes(as_json(json.loads(marker.read_bytes()) | {"matches": matches}))
    with pytest.raises(ValueError, match="stale prepared artwork"):
        stage.load(ObjectStore(work / "public"), world.feeds, world.head().payload["resources"], None)
