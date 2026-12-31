"""Immutable, flat, content-addressed objects. Remote paths never come from feeds."""

from __future__ import annotations

import hashlib
import json
import os
import re
from pathlib import Path
from tempfile import NamedTemporaryFile
from typing import Any

PREFIX = "v1/catalog/"
OBJECTS = PREFIX + "objects/"
MANIFEST = PREFIX + "manifest.json"
TYPES = {
    "json": "application/json",
    "png": "image/png",
    "jpg": "image/jpeg",
    "webp": "image/webp",
    "zip": "application/zip",
}


def as_json(value: Any) -> bytes:
    return json.dumps(value, ensure_ascii=False, allow_nan=False, separators=(",", ":"), sort_keys=True).encode()


def object_name(ref: dict) -> str:
    ext = ref.get("ext")
    digest = ref.get("sha256")
    size = ref.get("bytes")
    if (not isinstance(ext, str) or ext not in TYPES or not isinstance(digest, str)
            or not re.fullmatch("[a-f0-9]{64}", digest) or type(size) is not int or size < 1):
        raise ValueError("Malformed object reference")
    return f"{digest}.{ext}"


def check(data: bytes, ref: dict) -> bytes:
    if len(data) != ref["bytes"] or hashlib.sha256(data).hexdigest() != ref["sha256"]:
        raise ValueError(f"Object integrity error: {object_name(ref)}")
    return data


def atomic_write(path: Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with NamedTemporaryFile(dir=path.parent, delete=False) as tmp:
        try:
            tmp.write(data)
            tmp.close()
            os.replace(tmp.name, path)
        finally:
            Path(tmp.name).unlink(missing_ok=True)


class ObjectStore:
    def __init__(self, directory: Path):
        self.directory = directory
        directory.mkdir(parents=True, exist_ok=True)

    def path(self, ref: dict) -> Path:
        return self.directory / object_name(ref)

    def read(self, ref: dict) -> bytes:
        return check(self.path(ref).read_bytes(), ref)

    def put(self, data: bytes, ext: str) -> dict:
        ref = {"sha256": hashlib.sha256(data).hexdigest(), "bytes": len(data), "ext": ext}
        path = self.path(ref)
        if not path.exists() or path.read_bytes() != data:
            atomic_write(path, data)
        return ref
