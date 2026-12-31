from io import BytesIO
from zipfile import ZIP_STORED, ZipFile

import pytest
from PIL import Image

from starfold_catalog.media import build_index, discover, encode, import_local
from starfold_catalog.objects import ObjectStore, as_json


def artwork(size=(400, 400), color="red", fmt="PNG"):
    out = BytesIO()
    mode = "RGB" if fmt == "JPEG" else "RGBA"
    Image.new(mode, size, color).save(out, fmt)
    return out.getvalue()


def test_discover_only_public_names_and_distinguish_partner_variants(tmp_path):
    for relative in (
        "jacket/UI_Jacket_000008.png",
        "nameplate/UI_Plate_000008.png",
        "partner/UI_Partner_000008.png",
        "partner/UI_PartnerResult_000008.png",
        "partner/UI_Partner_000009.png",
        "other/UI_Jacket_000001.png",
        "jacket/UI_Icon_000001.png",
        "jacket/archive/UI_Jacket_000001.png",
        "jacket/UI_Jacket_000001.png.tmp",
    ):
        file = tmp_path / relative
        file.parent.mkdir(parents=True, exist_ok=True)
        file.touch()
    assert discover(tmp_path) == {
        "jacket": {"8": tmp_path / "jacket/UI_Jacket_000008.png"},
        "plate": {"8": tmp_path / "nameplate/UI_Plate_000008.png"},
        "partner": {
            "8": tmp_path / "partner/UI_PartnerResult_000008.png",
            "9": tmp_path / "partner/UI_Partner_000009.png",
        },
        "partner-result": {"8": tmp_path / "partner/UI_Partner_000008.png"},
    }
    (tmp_path / "jacket/UI_Jacket_8.png").touch()
    with pytest.raises(ValueError, match="Duplicate jacket ID 8"):
        discover(tmp_path)


def test_reject_links(tmp_path):
    folder = tmp_path / "frame"
    folder.symlink_to(tmp_path, target_is_directory=True)
    with pytest.raises(ValueError, match="directory"):
        discover(tmp_path)
    folder.unlink()
    folder.mkdir()
    (folder / "UI_Frame_000001.png").symlink_to(tmp_path / "missing")
    with pytest.raises(ValueError, match="UI_Frame"):
        discover(tmp_path)


@pytest.mark.parametrize("kind,fmt,ext,size,expected", [
    ("jacket", "PNG", "png", (400, 400), (192, 192)),
    ("overseas", "JPEG", "jpg", (400, 300), (192, 192)),
    ("overseas", "WEBP", "webp", (128, 140), (128, 128)),
    ("icon", "PNG", "png", (128, 128), (128, 128)),
    ("frame", "PNG", "png", (1080, 452), (512, 214)),
    ("plate", "PNG", "png", (720, 116), (512, 82)),
])
def test_encode_preserves_original_and_does_not_upscale(tmp_path, kind, fmt, ext, size, expected):
    store = ObjectStore(tmp_path)
    source = artwork(size, fmt=fmt)
    item = encode(kind, source, store)
    assert item == encode(kind, source, store)
    assert set(item) == {"original", "thumb"}
    assert item["original"]["ext"] == ext
    assert store.read(item["original"]) == source
    for variant, pair in (("original", size), ("thumb", expected)):
        assert (item[variant]["width"], item[variant]["height"]) == pair
    with Image.open(BytesIO(store.read(item["thumb"]))) as im:
        assert im.format == "WEBP"
        assert im.size == expected


def test_alpha_and_center_crop(tmp_path):
    store = ObjectStore(tmp_path)
    image = Image.new("RGBA", (400, 200), "red")
    image.paste((0, 255, 0, 116), (100, 0, 300, 200))
    source = BytesIO()
    image.save(source, "PNG")
    item = encode("jacket", source.getvalue(), store)
    with Image.open(BytesIO(store.read(item["thumb"]))) as im:
        assert im.getpixel((10, 10))[3] == 116
        assert im.getpixel((10, 10))[1] > 240


def test_invalid_images_are_not_written(tmp_path):
    store = ObjectStore(tmp_path)
    png = artwork()
    animation = BytesIO()
    Image.new("RGB", (10, 10), "red").save(
        animation, "PNG", save_all=True, append_images=[Image.new("RGB", (10, 10), "blue")],
    )
    for source in (
        b"", b"<html>", png[:-10], png + b"junk", png[:50] + b"bad" + png[53:],
        b"0" * (8 * 1024 * 1024 + 1), artwork(fmt="GIF"), artwork(color=(255, 255, 255, 0)),
        artwork((400, 30)), artwork((3000, 3000)), animation.getvalue(),
    ):
        with pytest.raises(ValueError):
            encode("jacket", source, store)
    assert not list(tmp_path.iterdir())


def test_local_import_preserves_only_known_blank_frame(tmp_path):
    store = ObjectStore(tmp_path / "objects")
    directory = tmp_path / "frame"
    directory.mkdir()
    blank = artwork((1080, 452), (255, 255, 255, 0))
    (directory / "UI_Frame_000001.png").write_bytes(blank)
    source = artwork()
    (directory / "UI_Frame_000002.png").write_bytes(source)
    items = import_local(tmp_path, store)["frame"]
    assert items["2"] == encode("frame", source, store)
    assert store.read(items["1"]["original"]) == blank
    assert Image.open(BytesIO(store.read(items["1"]["thumb"]))).getbbox() is None
    with pytest.raises(ValueError, match="transparent"):
        encode("frame", blank, store, resource_id="2")
    (directory / "UI_Frame_000001.png").write_bytes(b"broken")
    with pytest.raises(ValueError, match="frame/1 .*UI_Frame_000001.png"):
        import_local(tmp_path, store, workers=1)


def test_stable_pack_offsets_dedup_and_repack_without_originals(tmp_path, monkeypatch):
    store = ObjectStore(tmp_path)
    red = encode("jacket", artwork(), store)
    blue = encode("jacket", artwork(color="blue"), store)
    items = {"8": red, "15": blue, "0": red}
    for item in (red, blue):
        store.path(item["original"]).unlink()
    reads = []
    read = store.read

    def track(ref):
        reads.append(ref)
        return read(ref)

    monkeypatch.setattr(store, "read", track)
    index = build_index("jacket", items, store)
    assert len(reads) == 2
    assert index["kind"] == "jacket" and index["schemaVersion"] == 1
    assert "offset" not in red
    assert index["items"]["8"]["offset"] == index["items"]["0"]["offset"]
    data = read(index["pack"])
    with ZipFile(BytesIO(data)) as pack:
        assert pack.testzip() is None
        assert len(pack.infolist()) == 2
        for member in pack.infolist():
            assert member.date_time == (1980, 1, 1, 0, 0, 0)
            assert member.compress_type == ZIP_STORED
        for value in index["items"].values():
            start = value["offset"]
            assert data[start:start + value["thumb"]["bytes"]] == read(value["thumb"])

    old = {k: {**v, "offset": -1} for k, v in reversed(index["items"].items())}
    assert as_json(build_index("jacket", old, store)) == as_json(index)
    assert build_index("jacket", {"1": red, "2": blue}, store)["pack"] == index["pack"]
    store.path(red["thumb"]).write_bytes(b"broken")
    with pytest.raises(ValueError, match="integrity"):
        build_index("jacket", old, store)


def test_overseas_preserves_full_name_without_using_it_as_archive_path(tmp_path):
    store = ObjectStore(tmp_path)
    item = encode("overseas", artwork(), store)
    name = "sample.123.jpg"
    index = build_index("overseas", {name: item}, store)
    assert set(index["items"]) == {name}
    with ZipFile(BytesIO(store.read(index["pack"]))) as pack:
        assert pack.namelist() == [item["thumb"]["sha256"] + ".webp"]
    for kind, key in (("jacket", "000008"), ("overseas", "../test.jpg")):
        with pytest.raises(ValueError):
            build_index(kind, {key: item}, store)

def test_jpeg_at_png_path_and_replacement_preserves_old_pack(tmp_path):
    store = ObjectStore(tmp_path)
    key = "a" * 64 + ".png"
    before = encode("overseas", artwork(fmt="JPEG"), store)
    first = build_index("overseas", {key: before}, store)
    after = encode("overseas", artwork(fmt="JPEG", color="blue"), store)
    second = build_index("overseas", {key: after}, store)
    assert first["pack"] != second["pack"]
    for index in (first, second):
        item = index["items"][key]
        assert item["original"]["ext"] == "jpg"
        offset = item["offset"]
        assert store.read(index["pack"])[offset:offset + item["thumb"]["bytes"]] == store.read(item["thumb"])
