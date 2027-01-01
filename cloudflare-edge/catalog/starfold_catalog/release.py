"""Sign a small, immutable release graph with a dedicated P-256 catalog key."""

from __future__ import annotations

import base64
import hashlib
import json
import os
import re
from datetime import UTC, datetime

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

from . import patches as dataset_patches
from .objects import as_json, object_name

DOMAIN = b"remaidata-v1\n"  # Existing mobile SignedEnvelopeVerifier wire format.
KEY_ID = "c1"
ROOT = "https://edge.0xsr.dev/v1/catalog/"
# The pointer stays on Edge. Only these complete prefixes are supported by both clients.
OBJECT_BASES = {"edge": ROOT + "objects/", "assets": "https://assets.0xsr.dev/v1/catalog/objects/"}
MAX_MANIFEST = 256 * 1024
VALID_FOR = 14 * 86400
NAME = re.compile("[a-z][a-z0-9-]{0,47}")


def public_key(raw: bytes) -> ec.EllipticCurvePublicKey:
    key = serialization.load_der_public_key(base64.b64decode(raw.strip(), validate=True))
    if not isinstance(key, ec.EllipticCurvePublicKey) or not isinstance(key.curve, ec.SECP256R1):
        raise ValueError("Not a catalog verification key")
    return key


def timestamp(seconds: int) -> str:
    return datetime.fromtimestamp(seconds, UTC).strftime("%Y-%m-%dT%H:%M:%SZ")


def manifest_digest(body: dict) -> str:
    """Bind a routing preflight to the exact verified release, independent of signature bytes."""
    return hashlib.sha256(as_json(body)).hexdigest()


def unsigned(version: int, datasets: dict, resources: dict, *, verified_at: dict | None = None,
             patches: dict | None = None, object_base: str = OBJECT_BASES["edge"]) -> dict:
    if object_base not in OBJECT_BASES.values():
        raise ValueError("Unexpected catalog object base")
    optional = {}
    if verified_at is not None:
        if not isinstance(verified_at, dict) or not verified_at or not verified_at.keys() <= datasets.keys():
            raise ValueError("Invalid verified source list")
        if not all(type(stamp) is int and 0 < stamp <= version for stamp in verified_at.values()):
            raise ValueError("Invalid verified source timestamp")
        optional["verifiedAt"] = verified_at
    dataset_patches.validate({} if patches is None else patches, datasets)
    if patches is not None:
        optional["patches"] = patches
    return {"schemaVersion": 1, "configVersion": version, "audience": "catalog", "issuedAt": timestamp(version),
            "payload": {"expiresAt": timestamp(version + VALID_FOR), "objectBase": object_base,
                        "datasets": datasets, "resources": resources, **optional}}


def patch_refs(payload: dict):
    """Both dependencies stay live even after the base release leaves retention."""
    for hint in payload.get("patches", {}).values():
        yield hint["base"]
        yield hint["patch"]


def verify(data: bytes, public: ec.EllipticCurvePublicKey) -> dict:
    """Verify even an expired archive for recovery. Clients check the active time window too."""
    if not 0 < len(data) <= MAX_MANIFEST:
        raise ValueError("Invalid envelope size")
    env = json.loads(data)
    if env["keyId"] != KEY_ID:
        raise ValueError("Unknown catalog signer")
    content = base64.b64decode(env["signed"], validate=True)
    signature = base64.b64decode(env["signature"], validate=True)
    try:
        public.verify(signature, DOMAIN + content, ec.ECDSA(hashes.SHA256()))
    except InvalidSignature as exc:
        raise ValueError("Untrusted release") from exc
    body = json.loads(content)
    version = body["configVersion"]
    if type(version) is not int or not 0 < version < 10**11:
        raise ValueError("Invalid release serial")
    payload = body["payload"]
    datasets, resources = payload["datasets"], payload["resources"]
    if not all(isinstance(group, dict) and group for group in (datasets, resources)):
        raise ValueError("Empty release group")
    expected = unsigned(version, datasets, resources, verified_at=payload.get("verifiedAt"),
                        patches=payload.get("patches"), object_base=payload.get("objectBase"))
    if body != expected or as_json(body) != content:
        raise ValueError("Unexpected audience, lifetime or schema")
    for group in (datasets, resources):
        for name, ref in group.items():
            object_name(ref)
            if (not NAME.fullmatch(name) or ref["ext"] != "json" or ref["bytes"] > 32 * 1024**2
                    or type(ref["count"]) is not int or ref["count"] < 1):
                raise ValueError(f"Invalid dataset {name}")
    return body


def _signature(message: bytes) -> str:
    secret = os.environ["CATALOG_SIGNING_KEY"].encode()
    key = serialization.load_pem_private_key(secret, password=None)
    if not isinstance(key, ec.EllipticCurvePrivateKey) or not isinstance(key.curve, ec.SECP256R1):
        raise ValueError("Expected a P-256 signing key")
    return base64.b64encode(key.sign(message, ec.ECDSA(hashes.SHA256()))).decode()


def _private_message(kind: str, record: dict) -> bytes:
    if kind not in {"journal", "freshness", "objects", "observation"}:
        raise ValueError("Unknown catalog record type")
    return b"starfold-private-v1/" + kind.encode() + b"\n" + as_json(record)


def seal(kind: str, record: dict) -> bytes:
    """A catalog envelope is public. Its private provenance has a separate purpose."""
    return as_json({"record": record, "proof": _signature(_private_message(kind, record))})


def open_record(kind: str, data: bytes, public: ec.EllipticCurvePublicKey) -> dict:
    sealed = json.loads(data)
    try:
        public.verify(base64.b64decode(sealed["proof"], validate=True),
                      _private_message(kind, sealed["record"]), ec.ECDSA(hashes.SHA256()))
    except (InvalidSignature, KeyError, TypeError) as exc:
        raise ValueError("Untrusted catalog record") from exc
    return sealed["record"]


def sign(body: dict, public: ec.EllipticCurvePublicKey) -> bytes:
    content = as_json(body)
    envelope = as_json({"keyId": KEY_ID, "signed": base64.b64encode(content).decode(),
                        "signature": _signature(DOMAIN + content)})
    verify(envelope, public)
    return envelope
