"""Client decoding and positional checks using the same fixtures as the query model."""

from copy import deepcopy

import pytest

from starfold_catalog.canonical import build
from starfold_catalog.projections import _dx_coverage, _plate_group_count, validate_compatibility
from test_canonical import domestic, overseas, sample


@pytest.mark.parametrize("kind", ["standard", "dx"])
@pytest.mark.parametrize("slots", [None, [1], [0, 2, 3], [0, 1, 1], [0, 1, 2, 3, 4, 5]])
def test_required_arrays_and_dense_positions_for_both_cn_families(kind, slots):
    data = sample()
    diffs = data["songs"]["songs"][0]["difficulties"]
    if slots is None:
        del diffs[kind]
    else:
        diffs[kind] = [dict(diffs["dx"][0], type=kind, difficulty=i) for i in slots]
    with pytest.raises(ValueError, match=kind):
        validate_compatibility("songs", data["songs"])
    with pytest.raises(ValueError, match=kind):
        build(data)


def test_version_is_taken_from_first_sorted_difficulty_and_falls_back_to_song():
    data = sample()
    song = data["songs"]["songs"][0]
    charts = song["difficulties"]["dx"]
    charts.insert(0, dict(charts[0], difficulty=1, version=26000))
    charts[1]["version"] = 25999
    # Both the raw song and the first wire entry still claim 26000.
    with pytest.raises(ValueError, match="converted.version"):
        build(data)
    charts[1]["version"] = None
    valid = build(data)
    charts.reverse()
    assert build(data) == valid
    song["version"] = 25999
    # A separate SD group contributes its own converted version.
    song["difficulties"]["standard"] = [dict(charts[0], type="standard", version=26000)]
    build(data)


def test_utage_contributes_one_converted_version_and_requires_both_regular_arrays():
    data = sample()
    song = data["songs"]["songs"][0]
    song.update(id=111772, genre="宴会場", difficulties={"standard": [], "dx": [], "utage": [
        {"type": "utage", "difficulty": 0, "level": "12?", "version": 25999}]})
    with pytest.raises(ValueError, match="converted.version"):
        build(data)
    del song["difficulties"]["utage"][0]["version"]
    build(data)
    del song["difficulties"]["standard"]
    with pytest.raises(ValueError, match="standard"):
        build(data)


@pytest.mark.parametrize("field", ["title", "id", "version"])
def test_cn_version_rows_require_all_mobile_decoder_fields(field):
    data = sample()
    del data["songs"]["versions"][0][field]
    with pytest.raises(ValueError, match="versions"):
        build(data)


def test_cn_rollback_guard_uses_major_version_after_conversion():
    data = sample()["songs"]
    old = deepcopy(data)
    old["songs"][0]["difficulties"]["dx"][0]["version"] = 26499
    validate_compatibility("songs", data, old)
    data["songs"][0]["difficulties"]["dx"][0]["version"] = 25999
    data["versions"][0]["version"] = 25500
    validate_compatibility("songs", data)
    with pytest.raises(ValueError, match="converted.version"):
        validate_compatibility("songs", data, old)
    data["versions"].clear()
    with pytest.raises(ValueError, match="converted.version"):
        validate_compatibility("songs", data)


@pytest.mark.parametrize("region", ["jp", "intl"])
@pytest.mark.parametrize("kind", ["std", "dx"])
def test_regional_filter_must_run_before_position_check(region, kind):
    data = sample()
    sheets = data["zetaraku"]["songs"][0]["sheets"]
    sheets[0]["type"] = kind
    sheets.append(deepcopy(dict(sheets[0], difficulty="advanced")))
    sheets.append(deepcopy(dict(sheets[0], difficulty="expert")))
    sheets.reverse()
    build(data)
    sheets[1]["regions"][region] = False
    with pytest.raises(ValueError, match=f"{region}.{kind}.difficulty"):
        build(data)
    sheets[0]["regions"][region] = False
    build(data)  # A missing suffix leaves the remaining indices intact.


@pytest.mark.parametrize("field", ["imageName", "version"])
def test_zetaraku_must_decode_on_both_clients(field):
    data = sample()
    del data["zetaraku"]["songs"][0][field]
    with pytest.raises(ValueError, match=field):
        build(data)


@pytest.mark.parametrize("region", ["jp", "intl"])
def test_one_empty_region_is_rejected_even_on_first_sync(region):
    data = sample()
    data["zetaraku"]["songs"][0]["sheets"][0]["regions"][region] = False
    with pytest.raises(ValueError, match=f"{region}.converted"):
        build(data)


def test_count_guard_uses_converted_groups_and_checks_each_server_separately():
    data = sample()
    old = deepcopy(data["songs"])
    old["songs"] = [domestic(i) for i in range(1, 52)]
    for song in old["songs"][:50]:
        diffs = song["difficulties"]
        diffs["standard"] = [dict(diffs["dx"][0], type="standard")]
    data["songs"]["songs"] = [domestic(i) for i in range(1, 51)]
    with pytest.raises(ValueError, match="songs.converted"):
        validate_compatibility("songs", data["songs"], old)
    data["songs"]["songs"].append(domestic(51))
    validate_compatibility("songs", data["songs"], old)

    foreign = {"songs": [overseas(False, sid=str(i)) for i in range(101)]}
    old = deepcopy(foreign)
    for song in foreign["songs"][50:]:
        song["sheets"][0]["regions"]["intl"] = False
    with pytest.raises(ValueError, match="intl.converted"):
        validate_compatibility("zetaraku", foreign, old)
    foreign["songs"][50]["sheets"][0]["regions"]["intl"] = True
    validate_compatibility("zetaraku", foreign, old)


def test_auxiliary_feeds_are_not_treated_as_playable_projections():
    validate_compatibility("songs-all", {"songs": []})
    validate_compatibility("icon", {"icons": []})


@pytest.mark.parametrize("invalid", ["no-rules", "not-achievement", "not-version", "remaster-only", "same-id"])
def test_plate_rows_must_produce_a_real_rule_group(invalid):
    data = sample()
    plate = data["plate"]["plates"][0]
    rule = plate["required"][0]
    if invalid == "no-rules":
        del plate["required"]
    elif invalid == "not-achievement":
        plate["genre"] = "Other"
    elif invalid == "not-version":
        plate["name"] = "真"
    elif invalid == "remaster-only":
        rule["difficulties"] = [4]
    else:
        rule["songs"][1].update(id=11422, type="DX")  # same as DX on 1422
    with pytest.raises(ValueError, match="plate.groups"):
        validate_compatibility("plate", data["plate"], sample()["plate"])
    with pytest.raises(ValueError, match="plate.groups"):
        build(data)


def test_plate_group_identity_uses_both_sets_and_preserves_fallback_rule_order():
    main = [{"id": 1, "type": "dx"}, {"id": 2, "type": "standard"}]
    extra = [{"id": 10001, "type": "dx"}]
    rules = [{"songs": main, "difficulties": [0, 3]}, {"songs": extra, "difficulties": [4]}]
    base = {"genre": "実績", "name": "真極", "required": rules}
    badges = [base, dict(base, name="覇者", required=[{"songs": main}, {"songs": extra}]),
              dict(base, name="超将", required=[{"songs": extra, "difficulties": [0, 4]}, rules[0]])]
    assert _plate_group_count({"plates": badges}) == 1
    badges.append(dict(base, name="真舞舞", required=[rules[0]]))
    assert _plate_group_count({"plates": badges}) == 2


def test_plate_shrink_guard_counts_distinct_groups_even_when_badge_count_is_unchanged():
    old = {"plates": [{"name": f"{i}神", "genre": "実績", "required": [
        {"songs": [{"id": i, "type": "dx"}, {"id": i, "type": "standard"}]}]} for i in range(1, 102)]}
    data = deepcopy(old)
    for plate in data["plates"][50:]:
        plate["required"] = old["plates"][0]["required"]
    with pytest.raises(ValueError, match="plate.groups"):
        validate_compatibility("plate", data, old)
    data["plates"][50] = old["plates"][50]
    validate_compatibility("plate", data, old)


def test_dxrating_requires_usable_ids_even_with_history_and_all_song_rows_present():
    data = sample()
    del data["dxrating"]["songs"][0]["sheets"][0]["internalId"]
    assert _dx_coverage(data["dxrating"]) == (0, 1)
    with pytest.raises(ValueError, match="idsByKey"):
        validate_compatibility("dxrating", data["dxrating"], sample()["dxrating"])
    with pytest.raises(ValueError, match="idsByKey"):
        build(data)


def test_dx_keys_distinguish_sd_dx_and_deduplicate_mapped_genres_and_utage_titles():
    regular = overseas(True, "Live")
    dx = regular["sheets"][0]
    regular["sheets"].extend([dict(dx, difficulty="advanced"), dict(dx, type="std")])
    duplicate = dict(regular, category="舞萌")
    buddy = dict(regular, title="[宴]Live", category="宴会場", sheets=[dict(dx, type="utage2p")])
    single = dict(buddy, sheets=[dict(dx, type="utage", internalId=112345)])
    assert _dx_coverage({"songs": [regular, duplicate, buddy, single]}) == (3, 2)


def test_dx_history_uses_recent_four_or_explicit_fallback_and_no_invented_measurements():
    old = sample()["dxrating"]
    data = deepcopy(old)
    data["versions"] += [{"version": str(n)} for n in range(3)]
    sheet = data["songs"][0]["sheets"][0]
    del sheet["internalLevelValue"]
    # EARLY has left the retained four-version window. On first sync the
    # clients only require IDs, but an existing history cannot be erased.
    validate_compatibility("dxrating", data)
    with pytest.raises(ValueError, match="versionConstantsByKey"):
        validate_compatibility("dxrating", data, old)
    sheet["multiverInternalLevelValue"]["LATE"] = 4.1
    validate_compatibility("dxrating", data, old)
    del data["versions"]
    validate_compatibility("dxrating", data, old)
    sheet["multiverInternalLevelValue"].clear()
    assert _dx_coverage(data) == (1, 0)
    sheet.update(internalLevelValue=4.2, version="unknown")
    assert _dx_coverage(data) == (1, 0)
    data["versions"] = old["versions"]
    validate_compatibility("dxrating", data, old)
    sheet["difficulty"] = "unknown"
    assert _dx_coverage(data) == (1, 0)


@pytest.mark.parametrize("lost", ["idsByKey", "versionConstantsByKey"])
def test_dx_coverage_shrink_is_guarded_independently_for_both_maps(lost):
    old = sample()["dxrating"]
    old["songs"] = [overseas(True, title=str(i), sid=str(i)) for i in range(101)]
    data = deepcopy(old)
    for song in data["songs"][50:]:
        sheet = song["sheets"][0]
        if lost == "idsByKey":
            del sheet["internalId"]
        else:
            del sheet["internalLevelValue"], sheet["multiverInternalLevelValue"]
    with pytest.raises(ValueError, match=lost):
        validate_compatibility("dxrating", data, old)
    data["songs"][50] = old["songs"][50]
    validate_compatibility("dxrating", data, old)
