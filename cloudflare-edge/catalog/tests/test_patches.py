"""Tests target the actual transmitted bytes, including Unicode and canonical ordering."""

from base64 import b64encode
from copy import deepcopy
import gzip
from hashlib import sha256
import json
from random import Random

import pytest

from starfold_catalog import patches
from starfold_catalog.objects import as_json


def ref(data):
    return dict(ext="json", sha256=sha256(data).hexdigest(), bytes=len(data))


def records(count=1100):
    rng = Random(21)
    return [{"id": n, "name": f"曲目🎵{n}", "test": rng.randbytes(28).hex()} for n in range(count)]


def test_sparse_edits_round_trip_exact_bytes_without_changing_full_projection():
    rows = records()
    old = as_json({"songs": rows})
    rows.pop(116)
    rows[400]["name"] = '新しい},\u007b曲名 🍑'
    rows[510:510] = records(2)
    rows.append({"id": len(rows), "name": "新增"})
    new = as_json({"songs": rows})
    for before, after in ((old, new), (new, old)):
        delta = patches.create(before, after)
        assert delta and patches.create(before, after) == delta
        assert len(gzip.compress(delta)) * 2 <= len(gzip.compress(after))
        assert 1 < len(json.loads(delta)["ops"]) <= 64
        assert patches.apply(before, delta, ref(after)) == after


def test_savings_must_cover_uncompressed_connections_too():
    common = {"aliases": [b64encode(Random(n).randbytes(5700)).decode() for n in range(4)]}

    def series(letter):
        return as_json([common, *({"aliases": [letter * 76], "song_id": i} for i in range(849))])

    old, new = series("b"), series("a")
    delta = patches._program(old, new)
    assert delta and len(delta) < patches.MAX_PATCH
    assert len(gzip.compress(new)) - len(gzip.compress(delta)) >= patches.MIN_SAVING
    assert len(new) - len(delta) < patches.MIN_SAVING
    assert patches.create(old, new) is None


def test_no_hint_for_tiny_incompressible_rewrite_or_pathological_inputs():
    base = records()
    data = as_json(base)
    assert patches.create(data, data) is None
    assert patches.create(data, b"short") is None
    assert patches.create(data, as_json([dict(row, name="new") for row in base])) is None
    assert patches.create(data, as_json([dict(row, name="x") if n % 2 else row
                                         for n, row in enumerate(base)])) is None
    assert patches.create(data, as_json(base + [{"name": "a" * patches.MAX_PATCH}])) is None
    assert patches.create(data, as_json([{}] * (patches.MAX_PARTS + 5))) is None
    assert patches.create(data, as_json([{}] * 15000)) is None
    repeated = [{"name": "common"}] * 1400
    assert patches.create(as_json(repeated), as_json(repeated + [{}])) is None


def test_random_public_row_edits_and_duplicate_anchors():
    rng = Random(3)
    base = records(670)
    base[340:380] = base[150:190]
    raw = as_json(base)
    generated = 0
    for i in range(20):
        rows = list(base)
        for _ in range(1 + i % 5):
            pos = rng.randint(0, len(rows) - 1)
            rows[pos:pos + rng.randint(0, 2)] = [{"id": 5000 + i, "title": "試験 " + str(pos)}]
        target = as_json(rows)
        delta = patches.create(raw, target)
        if delta:
            assert patches.apply(raw, delta, ref(target)) == target
            generated += 1
    assert generated >= 15


def test_manifest_only_accepts_an_exact_target_and_distinct_json_refs():
    target = ref(b"z" * 999)
    info = {"schemaVersion": 1, "base": ref(b"a" * 999), "targetSha256": target["sha256"], "patch": ref(b"b")}
    hints = {name: deepcopy(info) for name in patches.KEYS}
    datasets = dict.fromkeys(hints, target)
    patches.validate(hints, datasets)
    patches.validate({}, datasets)
    for key in ("stats", "music", "songs-all", "catalog", "unknown"):
        with pytest.raises(ValueError):
            patches.validate({key: info}, {key: target})
    for bad in (None, [], {"other": 1}, {**info, "schemaVersion": True}, {**info, "base": target},
                {**info, "targetSha256": "a" * 64}, {**info, "base": info["patch"]},
                {**info, "patch": dict(ref(b"b"), count=1)}, {**info, "patch": dict(ref(b"b"), ext="png")},
                {**info, "base": dict(ref(b"a"), bytes=2**35)}, {**info, "patch": ref(b"x" * 999)},
                {**info, "base": {"ext": "json", "bytes": False, "sha256": "A" * 64}}):
        with pytest.raises(ValueError):
            patches.validate({"songs": bad}, datasets)
    with pytest.raises(ValueError):
        patches.validate(hints, {})


def test_strict_range_and_reconstruction_rules():
    data = bytes(range(256)) * 16
    copy = {"start": 0, "length": len(data)}
    target = ref(data)

    def wrap(ops):
        return as_json({"schemaVersion": 1, "ops": ops})

    assert patches.apply(data, wrap([copy]), target) == data
    # Literal bytes can be non-UTF-8 fragments, even though the final object must
    # exactly match a separate full projection.
    literal = b64encode(data[:5]).decode()
    assert patches.apply(data, wrap([{"data": literal}, {"start": 5, "length": len(data) - 5}]), target) == data
    for ops in ([], {}, [copy] * 65, [1], [{}], [dict(copy, start=True)], [dict(copy, length=0)],
                [dict(copy, start=-1)], [dict(copy, start=2**100)], [dict(copy, length=2**63)],
                [dict(copy, length=1024)], [dict(copy, data="YQ==")], [{"data": "YQ=="}],
                [{"data": "*"}, copy], [{"data": ""}, copy], [{"data": "YR=="}, copy],
                [dict(copy, length=2048), dict(copy, length=2048)], [copy, {"data": "YQ=="}]):
        with pytest.raises(ValueError):
            patches.apply(data, wrap(ops), target)
    for bad in (b"?", b"[]", b'{"schemaVersion":true,"ops":[]}', b'{"ops":[],"ops":[]}',
                b"[" * 2000, b" " + wrap([copy]), b" " * (patches.MAX_PATCH + 1)):
        with pytest.raises(ValueError):
            patches.apply(data, bad, target)
    with pytest.raises(ValueError, match="integrity"):
        patches.apply(data, wrap([copy]), ref(b"x" * len(data)))
