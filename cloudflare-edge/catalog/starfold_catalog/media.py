"""Import public artwork and build seekable, reproducible thumbnail packs."""

from __future__ import annotations

import re
import stat
from concurrent.futures import ThreadPoolExecutor
from io import BytesIO
from pathlib import Path
from zipfile import ZIP_STORED, ZipFile, ZipInfo

from PIL import Image, ImageOps

from .objects import ObjectStore, object_name

# The shipped PartnerResult artwork is the 512px portrait. Partner is a
# different 128px illustration of the same character, not a downsample.
_LOCAL = {
    "jacket": ("jacket", "Jacket"),
    "plate": ("nameplate", "Plate"),
    "frame": ("frame", "Frame"),
    "icon": ("icon", "Icon"),
    "chara": ("chara", "Chara"),
    "partner": ("partner", "PartnerResult"),
    "partner-result": ("partner", "Partner"),
    "rights": ("rights", "Rights"),
}
_COVERS = {"jacket", "overseas"}
_MAX_SIDE = {
    "jacket": 192, "overseas": 192, "icon": 192, "chara": 192,
    "partner": 192, "partner-result": 192, "frame": 512, "plate": 512, "rights": 384,
}
_EXTENSIONS = {"PNG": "png", "JPEG": "jpg", "WEBP": "webp"}
_MAX_BYTES = 8 * 1024 * 1024
_MAX_PIXELS = 8 * 1024 * 1024


def discover(root: Path) -> dict[str, dict[str, Path]]:
    """Only accept the known, flat image layout of a safely unpacked release."""
    if not stat.S_ISDIR(root.lstat().st_mode):
        raise ValueError("Expected a real images directory")
    groups = {}
    for kind, (directory, prefix) in _LOCAL.items():
        folder = root / directory
        try:
            mode = folder.lstat().st_mode
        except FileNotFoundError:
            continue
        if not stat.S_ISDIR(mode):
            raise ValueError(f"Invalid artwork directory: {directory}")
        pattern = re.compile(rf"UI_{prefix}_([0-9]{{1,10}})\.png")
        for path in sorted(folder.iterdir()):
            match = pattern.fullmatch(path.name)
            if not match:
                continue
            info = path.lstat()
            if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
                raise ValueError(f"Expected a regular file without links: {directory}/{path.name}")
            key = str(int(match[1]))
            group = groups.setdefault(kind, {})
            if key in group:
                raise ValueError(f"Duplicate {kind} ID {key}: {group[key].name}, {path.name}")
            group[key] = path

    # Fall back to the small illustration when a portrait is absent.
    for key, path in list(groups.get("partner-result", {}).items()):
        if key not in groups.setdefault("partner", {}):
            groups["partner"][key] = path
            del groups["partner-result"][key]
    return {kind: paths for kind, paths in groups.items() if paths}


def _thumbnail(kind: str, source: bytes, resource_id: str | None) -> tuple[str, tuple[int, int], Image.Image]:
    if not 0 < len(source) <= _MAX_BYTES:
        raise ValueError("Invalid image byte length")
    with Image.open(BytesIO(source), formats=tuple(_EXTENSIONS)) as probe:
        fmt = probe.format
        width, height = probe.size
        longest, shortest = max(probe.size), min(probe.size)
        if longest > 4096 or width * height > _MAX_PIXELS:
            raise ValueError(f"Image too large: {width}x{height}")
        if longest > shortest * (2 if kind in _COVERS else 16):
            raise ValueError(f"Invalid {kind} aspect ratio: {width}x{height}")
        if getattr(probe, "is_animated", False):
            raise ValueError("Animated artwork is unsupported")
        if fmt == "PNG" and not source.endswith(b"\x00\x00\x00\x00IEND\xaeB\x60\x82"):
            raise ValueError("Invalid PNG ending")
        if fmt == "JPEG" and not source.endswith(b"\xff\xd9"):
            raise ValueError("Invalid JPEG ending")
        if fmt == "WEBP" and int.from_bytes(source[4:8], "little") + 8 != len(source):
            raise ValueError("Invalid WebP length")
        probe.verify()

    # verify() checks structure (including PNG chunk CRCs), load() also
    # exercises the pixel decoder before the original may enter the store.
    with Image.open(BytesIO(source), formats=(fmt,)) as decoded:
        decoded.load()
        ImageOps.exif_transpose(decoded, in_place=True)
        image = decoded.convert("RGBA")
    # Frame 1 is the official “no frame” choice. Preserve its identity and alpha.
    blank_slot = (kind, resource_id, width, height) == ("frame", "1", 1080, 452)
    if not blank_slot and image.getbbox() is None:
        raise ValueError("Fully transparent artwork")
    side = _MAX_SIDE[kind]
    if kind in _COVERS and width != height:
        # Center crop like the mobile cover tiles and Best50Renderer.
        size = min(side, shortest)
        image = ImageOps.fit(image, (size, size), method=Image.Resampling.LANCZOS)
    else:
        image.thumbnail((side, side), Image.Resampling.LANCZOS)
    if not blank_slot and image.getbbox() is None:
        raise ValueError("No visible pixels after resizing")
    image.info.clear()
    return _EXTENSIONS[fmt], (width, height), image


def encode(kind: str, source: bytes, store: ObjectStore, *, resource_id: str | None = None) -> dict:
    """Keep original bytes for zoom/export. Never upscale a preview."""
    if kind not in _MAX_SIDE:
        raise ValueError(f"Unknown image kind: {kind}")
    try:
        ext, (width, height), image = _thumbnail(kind, source, resource_id)
    except (Image.DecompressionBombError, OSError, SyntaxError, EOFError, OverflowError) as exc:
        raise ValueError(f"Invalid {kind} image: {exc}") from exc
    preview = BytesIO()
    image.save(preview, "WEBP", quality=82, method=4, alpha_quality=100)
    return {
        "original": {**store.put(source, ext), "width": width, "height": height},
        "thumb": {**store.put(preview.getvalue(), "webp"), "width": image.width, "height": image.height},
    }


def import_local(root: Path, store: ObjectStore, workers: int = 4) -> dict[str, dict[str, dict]]:
    """Seed group items once. Daily updates can encode just the changed IDs."""
    paths = discover(root)
    if not paths:
        raise ValueError("No public artwork found")

    def load(job: tuple[str, str, Path]) -> dict:
        kind, key, path = job
        try:
            with path.open("rb") as stream:
                source = stream.read(_MAX_BYTES + 1)
            if not source.startswith(b"\x89PNG\r\n\x1a\n"):
                raise ValueError("Expected a PNG")
            return encode(kind, source, store, resource_id=key)
        except (OSError, ValueError) as exc:
            raise ValueError(f"Could not import {kind}/{key} ({path.name}): {exc}") from exc

    jobs = [(kind, key, path) for kind, group in paths.items() for key, path in group.items()]
    groups = {}
    with ThreadPoolExecutor(max_workers=workers) as executor:
        for (kind, key, _), item in zip(jobs, executor.map(load, jobs), strict=True):
            groups.setdefault(kind, {})[key] = item
    return groups


def build_index(kind: str, items: dict[str, dict], store: ObjectStore) -> dict:
    """Pack one changed group using only its cached thumbs. Ignore old offsets."""
    if kind not in _MAX_SIDE:
        raise ValueError(f"Unknown image kind: {kind}")
    thumbs = {}
    indexed = {}
    for key, item in sorted(items.items()):
        if kind == "overseas":
            if not key or key in {".", ".."} or re.search(r"[/\\\x00-\x1f]", key):
                raise ValueError("Expected a cover filename")
        elif not re.fullmatch(r"0|[1-9][0-9]*", key):
            raise ValueError(f"Expected an unpadded {kind} ID")
        original, thumb = item["original"], item["thumb"]
        object_name(original)
        name = object_name(thumb)
        if original["ext"] not in _EXTENSIONS.values() or thumb["ext"] != "webp":
            raise ValueError(f"Invalid image format for {kind}/{key}")
        if thumbs.setdefault(name, thumb)["bytes"] != thumb["bytes"]:
            raise ValueError(f"Inconsistent thumbnail size for {kind}/{key}")
        indexed[key] = {"original": original, "thumb": thumb}

    buffer = BytesIO()
    offsets = {}
    # Digest order keeps the same ZIP even if IDs or originals change.
    with ZipFile(buffer, "w", compression=ZIP_STORED, allowZip64=False) as archive:
        for name, ref in sorted(thumbs.items()):
            data = store.read(ref)
            member = ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            member.create_system = 3
            member.external_attr = 0o100644 << 16
            archive.writestr(member, data, compress_type=ZIP_STORED)
            # BytesIO is seekable, so no trailing data descriptor is written.
            offsets[name] = buffer.tell() - len(data)
    for item in indexed.values():
        item["offset"] = offsets[object_name(item["thumb"])]
    return {"schemaVersion": 1, "kind": kind, "pack": store.put(buffer.getvalue(), "zip"), "items": indexed}
