"""Only the two catalog buckets are reachable. All writes are single-part."""

from __future__ import annotations

import base64
import gzip
import hashlib
import logging
import os
import re
import time
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from io import BytesIO
from typing import Iterable

import boto3
from botocore.config import Config
from botocore.exceptions import ClientError, ReadTimeoutError, ResponseStreamingError
from cryptography.hazmat.primitives.asymmetric import ec

from . import release
from .objects import MANIFEST, OBJECTS, TYPES, ObjectStore, check, object_name

PUBLIC = "starfold-public"
PRIVATE = "starfold-private"
MAX_OBJECT_BYTES = 64 * 1024 * 1024
# Never promote unsigned v1 fingerprints into a signed index.
VALIDATION = "validation/v2/objects.json.gz"
MAX_VALIDATION_BYTES = 16 * 1024 * 1024
SINGLE_PART = re.compile(r'"[a-f0-9]{32}"')
log = logging.getLogger(__name__)


def _content_tag(data: bytes) -> str:
    """Only derive a reusable single-part R2 validator from SHA-256 checked bytes."""
    return '"' + hashlib.md5(data, usedforsecurity=False).hexdigest() + '"'


def _pack_validation(entries: dict, public: ec.EllipticCurvePublicKey) -> bytes:
    raw = release.seal("objects", {"objects": entries})
    if len(raw) > MAX_VALIDATION_BYTES:
        raise ValueError("Oversized validation index")
    # Check the configured signer before replacing a trusted shared index.
    release.open_record("objects", raw, public)
    return gzip.compress(raw, compresslevel=3, mtime=0)


def _unpack_validation(data: bytes, public: ec.EllipticCurvePublicKey) -> dict:
    with gzip.GzipFile(fileobj=BytesIO(data)) as stream:
        raw = stream.read(MAX_VALIDATION_BYTES + 1)
    if len(raw) > MAX_VALIDATION_BYTES:
        raise ValueError("Oversized validation index")
    doc = release.open_record("objects", raw, public)
    entries = doc.get("objects") if isinstance(doc, dict) else None
    if not isinstance(entries, dict):
        raise ValueError("Invalid validation index")
    for name, entry in entries.items():
        if not (isinstance(entry, list) and len(entry) == 2 and type(entry[0]) is int
                and isinstance(entry[1], str) and SINGLE_PART.fullmatch(entry[1])):
            raise ValueError(f"Invalid validation entry: {name}")
    return entries


def connect():
    account = os.environ["CATALOG_R2_ACCOUNT"]
    if not re.fullmatch("[0-9a-f]{32}", account):
        raise ValueError("Expected an R2 account ID")
    return boto3.client(
        "s3", endpoint_url=f"https://{account}.r2.cloudflarestorage.com", region_name="auto",
        aws_access_key_id=os.environ["CATALOG_R2_ACCESS_KEY_ID"],
        aws_secret_access_key=os.environ["CATALOG_R2_SECRET_ACCESS_KEY"],
        config=Config(signature_version="s3v4", request_checksum_calculation="when_required",
                      retries={"mode": "standard", "total_max_attempts": 5},
                      max_pool_connections=24, connect_timeout=10, read_timeout=60),
    )


class Storage:
    def __init__(self, client=None):
        self.client = client if client is not None else connect()

    def get(self, bucket: str, key: str, limit: int) -> tuple[bytes, str] | None:
        """A genuine absence is distinct from transient errors or an invalid body."""
        # SDK request retries end at the response headers. Restart the whole GET
        # on a stream timeout, keeping StreamingBody's exception translation.
        for attempt in range(3):
            try:
                response = self.client.get_object(Bucket=bucket, Key=key)
            except ClientError as exc:
                if exc.response["Error"]["Code"] == "NoSuchKey":
                    return None
                raise
            try:
                with closing(response["Body"]) as stream:
                    if response["ContentLength"] > limit:
                        raise ValueError(f"Object exceeds read limit: {key}")
                    data = stream.read(limit + 1)
                break
            except (ReadTimeoutError, ResponseStreamingError, TimeoutError):
                if attempt == 2:
                    raise
                time.sleep(0.5 * 2**attempt)
        if len(data) != response["ContentLength"] or len(data) > limit:
            raise ValueError(f"Truncated or oversized object: {key}")
        return data, response["ETag"]

    def require(self, bucket: str, key: str, limit: int = MAX_OBJECT_BYTES) -> bytes:
        result = self.get(bucket, key, limit)
        if result is None:
            raise ValueError(f"Missing object: {key}")
        return result[0]

    def inventory(self, bucket: str, prefix: str) -> Iterable[dict]:
        pages = self.client.get_paginator("list_objects_v2").paginate(Bucket=bucket, Prefix=prefix)
        for page in pages:
            yield from page.get("Contents", [])

    def list_sizes(self, bucket: str, prefix: str) -> dict[str, int]:
        return {record["Key"]: record["Size"] for record in self.inventory(bucket, prefix)}

    def put(self, bucket: str, key: str, data: bytes, content_type: str,
            *, expected: str | None = None, immutable: bool = False) -> str:
        """CAS by default. Publishing a first version must never clobber an existing one."""
        conditions = {"IfMatch": expected} if expected else {"IfNoneMatch": "*"}
        if bucket == PUBLIC:
            if immutable:
                # This bucket is served directly by the CDN. Validate the full
                # public key and media type here, even for future callers of put().
                ext = key.rsplit(".", 1)[-1]
                ref = {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(), "ext": ext}
                if (expected is not None or key != OBJECTS + object_name(ref)
                        or content_type != TYPES[ext] or len(data) > MAX_OBJECT_BYTES):
                    raise ValueError("Unexpected public object, type or write condition")
                cache = "public, max-age=31536000, immutable"
            elif key == MANIFEST and content_type == TYPES["json"]:
                cache = "public, max-age=60, must-revalidate"
            else:
                raise ValueError("Unknown public key")
        elif bucket == PRIVATE:
            cache = "private, no-store"
        else:
            raise ValueError("Unknown catalog bucket")
        # S3 Content-MD5 is an additional transport checksum. Addressing and
        # the signed release always use SHA-256 of the actual content.
        checksum = base64.b64encode(hashlib.md5(data, usedforsecurity=False).digest()).decode()
        try:
            result = self.client.put_object(Bucket=bucket, Key=key, Body=data, ContentMD5=checksum,
                                            ContentType=content_type, CacheControl=cache, **conditions)
        except ClientError as exc:
            if exc.response["Error"]["Code"] != "PreconditionFailed":
                raise
            # A retried content-addressed PUT can race another publisher, or lose
            # a success response. A mutable manifest never accepts a stale write.
            if immutable:
                existing = self.get(bucket, key, len(data))
                if existing and existing[0] == data:
                    return existing[1]
            raise RuntimeError(f"Concurrent publish or object conflict at {key}") from exc
        return result["ETag"]

    def read_object(self, ref: dict) -> bytes:
        name = object_name(ref)
        if ref["bytes"] > MAX_OBJECT_BYTES:
            raise ValueError(f"Oversized public object: {name}")
        return check(self.require(PUBLIC, OBJECTS + name, ref["bytes"]), ref)

    def upload(self, store: ObjectStore, refs: Iterable[dict], public: ec.EllipticCurvePublicKey,
               workers: int = 6, *, validation_headroom: int | None = None) -> int:
        """Never upload a directory: only objects referenced by the validated graph."""
        inventory = {row["Key"]: (row["Size"], row.get("ETag")) for row in self.inventory(PUBLIC, OBJECTS)}
        saved = self.get(PRIVATE, VALIDATION, MAX_VALIDATION_BYTES)
        # This private index covers the whole bucket, including older releases.
        # A bad index aborts the publish. Absence triggers a fresh validation.
        verified = _unpack_validation(saved[0], public) if saved else {}
        pending = {}
        for ref in refs:
            name = object_name(ref)
            key = OBJECTS + name
            if ref["bytes"] > MAX_OBJECT_BYTES:
                raise ValueError(f"Cannot publish oversized object {key}")
            if key in inventory:
                size, tag = inventory[key]
                if size != ref["bytes"]:
                    raise ValueError(f"Remote object has unexpected size: {key}")
                if verified.get(name) == [size, tag]:
                    continue
            if name in pending and pending[name]["bytes"] != ref["bytes"]:
                raise ValueError("Conflicting references")
            pending[name] = ref

        def fingerprint(name: str) -> str:
            ref = pending[name]
            key = OBJECTS + name
            if key not in inventory:
                # Predict the exact signed index before the first write. The
                # upload still has to pass a separate remote SHA-256 readback.
                return _content_tag(store.read(ref))
            if name not in verified:
                # Cold start with a complete local import. ObjectStore.read
                # verifies SHA-256 before we compare the transport fingerprint.
                tag = inventory[key][1]
                if isinstance(tag, str) and SINGLE_PART.fullmatch(tag):
                    try:
                        local = store.read(ref)
                    except FileNotFoundError:
                        pass
                    else:
                        if _content_tag(local) == tag:
                            return tag
            # Always re-read changed/unknown tags.
            return _content_tag(self.read_object(ref))

        missing = [name for name in pending if OBJECTS + name not in inventory]
        log.info("Checking %d objects, including %d new uploads", len(pending), len(missing))
        changes = {}
        with ThreadPoolExecutor(max_workers=workers) as pool:
            for pos, (name, tag) in enumerate(zip(pending, pool.map(fingerprint, pending), strict=True), 1):
                entry = [pending[name]["bytes"], tag]
                if verified.get(name) != entry:
                    changes[name] = entry
                if pos % 250 == 0:
                    log.info("Verified %d/%d objects", pos, len(pending))
        # Keep all existing rollback objects, but do not let proofs for deleted
        # files accumulate indefinitely. A missing object just re-uploaded may
        # have the exact same fingerprint and therefore not appear in changes.
        retained = {name: proof for name, proof in verified.items() if OBJECTS + name in inventory or name in pending}
        packed = None
        if changes or len(retained) != len(verified):
            packed = _pack_validation(retained | changes, public)
            growth = len(packed) - (len(saved[0]) if saved else 0)
            if validation_headroom is not None and growth > validation_headroom:
                raise ValueError("Storage budget exceeded while rebuilding the validation index.")

        def upload_one(name: str) -> None:
            ref = pending[name]
            self.put(PUBLIC, OBJECTS + name, store.read(ref), TYPES[ref["ext"]], immutable=True)
            self.read_object(ref)

        if missing:
            with ThreadPoolExecutor(max_workers=workers) as pool:
                for pos, _ in enumerate(pool.map(upload_one, missing), 1):
                    if pos % 250 == 0:
                        log.info("Uploaded and verified %d/%d objects", pos, len(missing))
        if packed is not None:
            self.put(PRIVATE, VALIDATION, packed, "application/gzip",
                     expected=saved[1] if saved else None)
        return len(missing)
