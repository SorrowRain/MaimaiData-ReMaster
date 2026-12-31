"""Synthetic sources only. No app state, network or fixture downloads."""

from copy import deepcopy
import json
import re

import pytest

from starfold_catalog.canonical import build
from starfold_catalog.projections import COLLECTIONS


def counts(tap=4):
    return {"tap": tap, "hold": 2, "slide": 1, "touch": 0, "break": 1, "total": tap + 4}


def domestic(n=1422, title="\u3000"):
    return {
        "id": n, "title": title, "genre": "maimai", "artist": "A", "bpm": 111, "version": 26000,
        "difficulties": {"standard": [], "dx": [
            {"type": "dx", "difficulty": 0, "level": "4", "level_value": 4.2,
             "version": 26000, "note_designer": "B", "notes": counts()},
        ]},
    }


def overseas(dx, title="\u3000", sid="a", n=11422):
    sheet = {"type": "dx", "difficulty": "basic", "level": "4", "internalLevelValue": 4.3,
             "noteCounts": counts(), "version": "EARLY"}
    song = {"title": title, "category": "maimai", "artist": "A", "version": "EARLY",
            "imageName": "cover" if dx else "cover.png", "sheets": [sheet]}
    if dx:
        song["id"] = sid
        sheet.update(id=sid + "0", serverIds=["intl", "jp"], multiverInternalLevelValue={"EARLY": 4.1},
                     serverOverrides={"cn": {"levelValue": 4.6}})
        if n is not None:
            sheet["internalId"] = n
    else:
        song["songId"] = sid
        sheet.update(regions={"intl": True, "jp": True, "usa": False, "cn": False},
                     regionOverrides={"intl": {"level": "4+", "levelValue": 4.7, "version": "LATE"}})
    return song


def music(n="11422", title="\u3000"):
    return {"id": n, "title": title, "type": "DX", "level": ["4"], "ds": [4.2], "cids": [99],
            "charts": [{"charter": "B", "notes": [4, 2, 1, 0, 1]}],
            "basic_info": {"genre": "舞萌", "artist": "A", "bpm": 111, "is_new": True}}


def sample():
    ref = {"id": 1422, "title": "\u3000", "type": "dx"}
    dist = {"dist": [0] * 13 + [5], "fc_dist": [1, 2, 1, 0, 1]}
    stat = dict(dist, avg=99.5, avg_dx=8.5, cnt=5, diff="4", fit_diff=4.21234, std_dev=1.23)
    return {
        "songs": {"songs": [domestic()], "versions": [{"version": 26000, "title": "New", "id": 25}]},
        "aliases": {"aliases": [{"song_id": 1422, "aliases": ["one", "two"]}]},
        "music": [music()],
        "stats": {"charts": {"11422": [stat, {}, {}, {}, {}]},
                  "diff_data": {"4": dict(dist, achievements=98.1)}},
        "dxrating": {"updatedAt": "t0", "songs": [overseas(True)],
                     "versions": [{"version": "EARLY"}, {"version": "LATE"}],
                     "tags": [{"id": 1, "group_id": 6}], "tagGroups": [{"id": 6}],
                     "aliases": [{"song_id": "a", "name": "two"}] * 2,
                     "tagSongs": [{"song_id": "a", "sheet_id": "a0", "sheet_type": "dx",
                                   "sheet_difficulty": "basic", "tag_id": 1}]},
        "zetaraku": {"updateTime": "t0", "songs": [overseas(False)]},
        "collection-genre": {"collectionGenres": [{"id": 9, "title": "Demo", "genre": "実績"}]},
        "plate": {"plates": [{"id": 1, "name": "真極", "genre": "実績",
                              "required": [{"difficulties": [0, 3], "fc": "ap",
                                            "songs": [ref, dict(ref, type="standard")]}]}]},
        "icon": {"icons": [{"id": 1, "name": "I"}]},
        "frame": {"frames": [{"id": 1, "name": "F"}]},
        "trophy": {"trophies": [{"id": 1, "name": "\u3000", "color": "Gold"}]},
        "course": {"courses": [{"id": 1, "name": "C", "songs": [dict(ref, difficulty=0)]},
                               {"id": 2, "name": "R", "level_ranges": [{"min_level": 14.5}]}]},
    }


def test_complete_catalog_is_queryable_without_losing_source_evidence():
    data = sample()
    original = deepcopy(data)
    result = build(data)
    assert data == original
    assert not data.keys() & result.keys()
    assert all(re.fullmatch("[a-z0-9-]+", k) for k in result)
    assert json.loads(json.dumps(result, allow_nan=False)) == result
    catalog, links = result["catalog"], result["links"]
    uid, = links["records"]["11422"]
    assert set(links["sources"].values()) == {uid}
    song = catalog["songs"][uid]
    assert song["title"] == "\u3000"
    assert song["sources"]["songs"]["version"] == 26000
    chart_id = song["tracks"]["dx"]["charts"]["0"]
    assert links["sheets"] == {"music:99": chart_id, "dxrating:a0": chart_id}
    chart = catalog["charts"][chart_id]
    assert chart["notes"] == counts()
    assert chart["regions"]["cn"]["constant"] == 4.2
    assert chart["regions"]["jp"]["constant"] == 4.3
    assert chart["regions"]["intl"] == {
        "source": "zetaraku", "available": True, "level": "4+", "constant": 4.7, "version": "LATE",
    }
    assert chart["regions"]["usa"]["available"] is False
    assert "regions.cn" in chart["conflicts"]
    assert chart["sources"]["dxrating"]["multiverInternalLevelValue"] == {"EARLY": 4.1}
    assert chart["sources"]["dxrating"]["serverOverrides"]["cn"]["levelValue"] == 4.6
    assert result["fitting"]["charts"] == {chart_id: data["stats"]["charts"]["11422"][0]}
    assert result["fitting"]["levels"] == data["stats"]["diff_data"]
    assert result["fitting"]["slots"]["11422"] == 5
    assert links["aliases"]["dxrating:a"] == {"names": ["two", "two"], "songId": uid}
    assert links["aliases"]["aliases:1422"]["songId"] == uid
    assert links["tags"] == {chart_id: [1]}
    assert result["game"]["metadata"]["dxrating:tags"] == data["dxrating"]["tags"]
    items = result["collections"]["items"]
    assert {key.partition(":")[0] for key in items} == COLLECTIONS.keys()
    assert items["plate:1"]["genreId"] == 9
    assert items["plate:1"]["required"][0]["songs"][0]["songId"] == uid
    assert items["course:1"]["songs"][0]["songId"] == uid
    assert items["course:2"] == data["course"]["courses"][1]
    assert items["trophy:1"]["color"] == "Gold"


def test_counterpart_has_distinct_identity_and_four_note_sd_includes_break():
    data = sample()
    data["songs"]["songs"][0]["difficulties"]["standard"] = [
        {"type": "standard", "difficulty": 0, "level": "4", "level_value": 4.4}]
    sd = dict(music(1422), type="SD", cids=[98], charts=[{"notes": [4, 2, 1, 3]}])
    data["music"].append(sd)
    data["stats"]["charts"]["1422"] = [{"fit_diff": 4.5}]
    result = build(data)
    links, catalog = result["links"], result["catalog"]
    assert links["records"]["1422"] == links["records"]["11422"]
    assert links["sheets"]["music:98"] != links["sheets"]["music:99"]
    sd_key = links["sheets"]["music:98"]
    assert catalog["charts"][sd_key]["notes"]["break"] == 3
    assert "touch" not in catalog["charts"][sd_key]["notes"]
    assert result["fitting"]["charts"][sd_key]["fit_diff"] == 4.5


def test_utage_aggregate_does_not_replace_a_player_and_ids_never_use_jacket_remainder():
    data = sample()
    song = domestic(111422, "[X]U")
    song["genre"] = "宴会場"
    song["difficulties"] = {"standard": [], "dx": [], "utage": [
        {"type": "utage", "level": "14?", "difficulty": 0, "is_buddy": True,
         "notes": {"left": counts(2), "right": counts(3)}, "kanji": "X"}]}
    data["songs"]["songs"].append(song)
    df = music("111422", "[X]U")
    df.update(level=["14?", "14?"], ds=[14, 14], cids=[100, 101],
              charts=[{"notes": [2, 2, 1, 0, 1]}, {"notes": [3, 2, 1, 0, 1]}])
    df["basic_info"]["genre"] = "宴会場"
    data["music"].append(df)
    data["stats"]["charts"]["111422"] = [{"cnt": 2}, {"cnt": 1}]
    for dx, name in ((True, "dxrating"), (False, "zetaraku")):
        item = overseas(dx, "[X]U", "u", 111422)
        item["category"] = "宴会場"
        item["sheets"][0].update(type="utage2p" if dx else "utage", difficulty="【X】",
                                 noteCounts={"total": 13}, level="14?")
        data[name]["songs"].append(item)
    result = build(data)
    catalog, links = result["catalog"], result["links"]
    uid, = links["records"]["111422"]
    assert uid not in links["records"]["11422"]
    slots = catalog["songs"][uid]["tracks"]["utage"]["charts"]
    assert set(slots) == {"10", "11", "pair"}
    assert [catalog["charts"][slots[i]]["notes"]["total"] for i in ("10", "11", "pair")] == [6, 7, 13]
    assert result["fitting"]["charts"][slots["11"]] == {"cnt": 1}
    assert catalog["charts"][slots["pair"]]["recordIndex"] is None
    assert slots["pair"] not in result["fitting"]["charts"]


def test_conflicting_titles_and_ambiguous_overseas_editions_never_merge():
    data = sample()
    data["songs"]["songs"].append(domestic(321, "Link"))
    for dx, name in ((True, "dxrating"), (False, "zetaraku")):
        entry = overseas(dx, "Other", "wrong", 10321)
        data[name]["songs"].append(entry)
        for suffix in ("1", "2"):
            variant = overseas(dx, "[宴]Song", "u" + suffix, None)
            variant["category"] = "宴会場"
            variant["sheets"][0].update(type="utage", difficulty="【宴】", level="13?")
            data[name]["songs"].append(variant)
    links = build(data)["links"]
    assert len(links["records"]["10321"]) == 2
    assert links["sources"]["songs:321"] != links["sources"]["dxrating:wrong"]
    assert links["conflicts"]["dxrating:wrong"]["reason"] == "identity"
    ids = {links["sources"][f"{name}:u{suffix}"] for name in ("dxrating", "zetaraku") for suffix in ("1", "2")}
    assert len(ids) == 4
    for name in ("dxrating", "zetaraku"):
        data[name]["songs"][-1]["sheets"][0]["level"] = "14?"
    links = build(data)["links"]
    assert links["sources"]["dxrating:u1"] == links["sources"]["zetaraku:u1"]
    assert links["sources"]["dxrating:u2"] == links["sources"]["zetaraku:u2"]
    assert links["sources"]["dxrating:u1"] != links["sources"]["dxrating:u2"]


def test_fallback_requires_unique_match_in_both_directions():
    data = sample()
    data["dxrating"]["songs"] = [overseas(True, "Unrelated", n=10123)]
    other = overseas(False, sid="b")
    other["imageName"] = "other.png"
    data["zetaraku"]["songs"].append(other)
    result = build(data)
    assert len(result["catalog"]["songs"]) == 4
    assert set(result["links"]["conflicts"]) == {"zetaraku:a", "zetaraku:b"}
    data["zetaraku"]["songs"].reverse()
    assert build(data) == result


def test_same_utage_number_with_different_titles_does_not_share_stats():
    data = sample()
    local = domestic(111772, "[宴]Demo")
    local.update(genre="宴会場", difficulties={"standard": [], "dx": [], "utage": [
        {"type": "utage", "difficulty": 0, "kanji": "X", "level": "14?", "notes": counts()}]})
    data["songs"]["songs"].append(local)
    fish = music("111772", "[宴]Demo")
    fish["basic_info"]["genre"] = "宴会場"
    fish["cids"] = [100]
    data["music"].append(fish)
    data["stats"]["charts"]["111772"] = [{"fit_diff": 14.39}]
    for dx, name in ((True, "dxrating"), (False, "zetaraku")):
        item = overseas(dx, "[X]Demo", "x", 111772)
        item["category"] = "宴会場"
        item["sheets"][0].update(type="utage", difficulty="【X】", level="14?")
        data[name]["songs"].append(item)
    result = build(data)
    links = result["links"]
    assert set(links["records"]["111772"]) == {"u:111772", "dxrating:x"}
    assert links["sources"]["zetaraku:x"] == "dxrating:x"
    assert links["sheets"]["dxrating:x0"] not in result["fitting"]["charts"]
    assert result["fitting"]["charts"][links["sheets"]["music:100"]] == {"fit_diff": 14.39}


def test_inconsistent_internal_ids_do_not_depend_on_sheet_order():
    data = sample()
    sheets = data["dxrating"]["songs"][0]["sheets"]
    sheets.append(dict(sheets[0], id="a1", internalId=10004, difficulty="advanced"))
    before = build(data)
    assert before["links"]["conflicts"]["dxrating:a"]["reason"] == "inconsistent-internal-ids"
    assert "10004" not in before["links"]["records"]
    assert len(before["catalog"]["songs"]) == 2
    sheets.reverse()
    assert build(data) == before


def test_utage_offset_is_source_specific_and_duplicate_claims_remain_distinct():
    data = sample()
    local = domestic(45, "[宴]U")
    local.update(genre="宴会場", difficulties={"standard": [], "dx": [], "utage": [
        {"type": "utage", "difficulty": 0, "level": "13?", "notes": counts()}]})
    data["songs"]["songs"].append(local)
    for sid, n in (("extra", 45), ("other", 100045)):
        entry = overseas(True, "[宴]U", sid, n)
        entry["category"] = "宴会場"
        entry["sheets"][0].update(type="utage", difficulty="【宴】", level="13?")
        data["dxrating"]["songs"].append(entry)
    links = build(data)["links"]
    assert links["records"]["45"] == ["u:45"]
    assert links["records"]["100045"] == ["dxrating:extra", "dxrating:other"]
    assert links["conflicts"]["dxrating:other"]["candidates"] == links["records"]["100045"]


def test_sparse_feeds_do_not_fabricate_songs_or_discard_unresolved_rows():
    data = sample()
    data["songs"]["songs"][0]["disabled"] = True
    data["aliases"]["aliases"].append({"song_id": 17, "aliases": ["missing"]})
    data["stats"]["charts"]["999"] = [{"avg": 44}]
    data["dxrating"]["tagSongs"][0]["song_id"] = "orphan"
    data["course"]["courses"][0]["songs"][0]["title"] = "mismatch"
    data["zetaraku"]["songs"].append(overseas(False, "Only overseas", "outside"))
    result = build(data)
    links, catalog = result["links"], result["catalog"]
    assert not catalog["charts"]["s:1422/dx/0"]["regions"]["cn"]["available"]
    assert links["aliases"]["aliases:17"]["songId"] is None
    assert result["fitting"]["unmatched"] == {"999/0": {"avg": 44}}
    assert links["unmatchedTags"]["a0"] == data["dxrating"]["tagSongs"]
    assert result["collections"]["items"]["course:1"]["songs"][0]["songId"] is None
    key = links["sources"]["zetaraku:outside"]
    assert "recordId" not in catalog["songs"][key]["tracks"]["dx"]


@pytest.mark.parametrize("state", ["archived", "disabled", "missing-difficulty"])
def test_cn_availability_requires_this_live_lxns_chart_even_if_both_foreign_feeds_agree(state):
    data = sample()
    local = data["songs"]["songs"][0]
    dx = data["dxrating"]["songs"][0]["sheets"]
    zeta = data["zetaraku"]["songs"][0]["sheets"]
    zeta[0]["regions"]["cn"] = True
    dx[0]["serverIds"].append("cn")
    slot = 0
    if state == "archived":
        data["songs-all"] = deepcopy(data["songs"])
        data["songs-all"]["songs"][0]["disabled"] = True
        data["songs"]["songs"] = [domestic(30, "Live")]
    elif state == "disabled":
        local["disabled"] = True
    else:
        slot = 1
        dx.append(dict(dx[0], id="a1", difficulty="advanced"))
        zeta.append(dict(zeta[0], difficulty="advanced"))
    charts = build(data)["catalog"]["charts"]
    chart = charts[f"s:1422/dx/{slot}"]
    assert chart["regions"]["cn"]["source"] == "songs"
    assert chart["regions"]["cn"]["available"] is False
    assert chart["regions"]["jp"]["available"] is True
    assert "regions.cn" in chart["conflicts"]
    assert chart["sources"]["zetaraku"]["regions"]["cn"] is True
    assert "cn" in chart["sources"]["dxrating"]["serverIds"]
    if state != "disabled":
        assert "songs" not in chart["sources"]
        assert all(chart["regions"]["cn"][key] is None for key in ("level", "constant", "version"))
    if slot:
        assert charts["s:1422/dx/0"]["regions"]["cn"]["available"] is True


def test_order_and_fetch_clock_jitter_do_not_churn_datasets():
    data = sample()
    for dx, name in ((True, "dxrating"), (False, "zetaraku")):
        data[name]["songs"].append(overseas(dx, "B", "b", 10100))
    data["songs"]["songs"].append(domestic(100, "B"))
    before = build(data)
    for name in ("songs", "dxrating", "zetaraku"):
        data[name]["songs"].reverse()
    data["dxrating"]["updatedAt"] = data["zetaraku"]["updateTime"] = "t1"
    data["aliases"]["aliases"][0]["aliases"].reverse()
    data["dxrating"]["songs"][0]["sheets"][0]["serverIds"].reverse()
    data["plate"]["plates"][0]["required"][0]["difficulties"].reverse()
    assert json.dumps(build(data), sort_keys=True) == json.dumps(before, sort_keys=True)
    data["stats"]["charts"]["11422"][0]["cnt"] += 1
    assert {name for name, value in build(data).items() if value != before[name]} == {"fitting"}


@pytest.mark.parametrize("path,value", [
    (("songs", "songs", 0, "id"), True),
    (("songs", "songs", 0, "title"), " "),
    (("songs", "songs", 0, "version"), "26000"),
    (("songs", "songs", 0, "bpm"), 111.5),
    (("songs", "versions", 0, "id"), True),
    (("songs", "songs", 0, "difficulties", "dx", 0, "notes", "tap"), False),
    (("dxrating", "songs", 0, "sheets", 0, "internalId"), 1422.1),
    (("dxrating", "songs", 0, "imageName"), []),
    (("course", "courses", 0, "life"), False),
    (("course", "courses", 1, "level_ranges", 0, "min_level"), "14"),
    (("plate", "plates", 0, "required", 0, "fc"), []),
    (("dxrating", "songs", 0, "sheets", 0, "multiverInternalLevelValue"), {"EARLY": "4"}),
    (("zetaraku", "songs", 0, "sheets", 0, "regions"), {"jp": "yes"}),
    (("music", 0, "ds"), []),
    (("music", 0, "charts", 0, "notes"), [4, 2, 1, 1]),
    (("stats", "charts", "11422", 0, "fit_diff"), float("nan")),
    (("stats", "charts", "11422", 0, "fc_dist"), [False]),
    (("trophy", "trophies", 0, "id"), "1"),
    (("catalog",), {}),
])
def test_reject_invalid_fields_and_collisions(path, value):
    data = target = sample()
    for step in path[:-1]:
        target = target[step]
    target[path[-1]] = value
    with pytest.raises(ValueError):
        build(data)
