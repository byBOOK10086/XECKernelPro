#!/usr/bin/env python3
"""Sign a remote-assistant module link with the XEC release key (audit S-05).

The manager only auto-flashes links that carry a valid ECDSA P-256 signature
over the canonical string:

    xec-remote-v1\\n<url>\\n<sha256>\\n<plan>

It also embeds the SHA-256 digest in the link; unsigned links (or links whose
signature does not verify) are downloaded to public Downloads and never flashed
automatically.

Key material is never stored in the repository. Provide the PKCS#8 PEM private
key with ``--key`` or the ``XEC_REMOTE_SIGN_KEY`` environment variable (PEM text
or a path to the PEM file).

Examples
--------
    # Sign a local module zip hosted at a direct URL; copy the signed link.
    python scripts/sign_remote_module.py \\
        --file XECKernelPro-TA-module.zip \\
        --url https://example.com/modules/ta.zip \\
        --plan "volup=yes"

    # Also emit an offline XEC2 share code (same codec as the manager).
    python scripts/sign_remote_module.py --file module.zip --url ... --code

Signing requires the ``cryptography`` package (system Python already has it on
this workstation; CI does not call this script).
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import os
import pathlib
import sys
import urllib.parse
import zlib

PREFIX = "XEC2"
OBF_KEY = b"XecRemoteModule1"


def canonical(url: str, sha256: str, plan: str) -> bytes:
    return ("xec-remote-v1\n" + url.strip() + "\n" + sha256.strip().lower() + "\n" + plan.strip()).encode("utf-8")


def load_private_key(spec: str):
    from cryptography.hazmat.primitives import serialization

    text = spec.strip()
    if "\n" not in text and pathlib.Path(text).is_file():
        text = pathlib.Path(text).read_text(encoding="utf-8")
    return serialization.load_pem_private_key(text.encode("utf-8"), password=None)


def sign_der(private_key, payload: bytes) -> bytes:
    from cryptography.hazmat.primitives import hashes
    from cryptography.hazmat.primitives.asymmetric import ec

    return private_key.sign(payload, ec.ECDSA(hashes.SHA256()))


def java_urlencode(value: str) -> str:
    # Java URLEncoder keeps [A-Za-z0-9._*-] and maps space to '+'.
    return urllib.parse.quote_plus(value, safe="*-._")


def annotate(url: str, sha256: str, plan: str, signature: str) -> str:
    base = url.strip().split("#", 1)[0]
    parts = []
    if plan.strip():
        parts.append("xec=" + java_urlencode(plan.strip()))
    parts.append("sha256=" + sha256.lower())
    parts.append("sig=" + signature)
    return base + "#" + "&".join(parts)


def encode_xec2(links: list[str]) -> str:
    payload = "\n".join(link.strip() for link in links if link.strip()).encode("utf-8")
    xored = bytes(payload[i] ^ OBF_KEY[i % len(OBF_KEY)] for i in range(len(payload)))
    encoded = base64.urlsafe_b64encode(xored).decode("ascii").rstrip("=")
    return "%s.%08X.%s" % (PREFIX, zlib.crc32(payload) & 0xFFFFFFFF, encoded)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--file", help="local module zip; computes sha256 and size")
    parser.add_argument("--sha256", help="expected sha256 (hex) when --file is not used")
    parser.add_argument("--url", required=True, help="direct download URL of the zip")
    parser.add_argument("--plan", default="", help="optional volume-key plan text (same format as manager)")
    parser.add_argument("--code", action="store_true", help="print an XEC2 share code instead of only the link")
    parser.add_argument("--key", default=os.environ.get("XEC_REMOTE_SIGN_KEY", ""), help="private key PEM or path")
    args = parser.parse_args()

    if not args.key.strip():
        print(
            "error: provide the private key with --key or XEC_REMOTE_SIGN_KEY (never commit it)",
            file=sys.stderr,
        )
        return 2
    if args.file:
        data = pathlib.Path(args.file).read_bytes()
        sha256 = hashlib.sha256(data).hexdigest()
    elif args.sha256:
        sha256 = args.sha256.strip().lower()
        if len(sha256) != 64 or any(c not in "0123456789abcdef" for c in sha256):
            print("error: --sha256 must be 64 hex characters", file=sys.stderr)
            return 2
    else:
        print("error: pass --file or --sha256", file=sys.stderr)
        return 2

    try:
        private_key = load_private_key(args.key)
    except Exception as exc:  # noqa: BLE001 - CLI boundary
        print("error: cannot load private key: %s" % exc, file=sys.stderr)
        return 2

    payload = canonical(args.url, sha256, args.plan)
    signature = base64.urlsafe_b64encode(sign_der(private_key, payload)).decode("ascii").rstrip("=")
    link = annotate(args.url, sha256, args.plan, signature)
    if args.code:
        print(encode_xec2([link]))
    else:
        print(link)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
