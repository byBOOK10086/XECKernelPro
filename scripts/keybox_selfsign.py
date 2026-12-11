#!/usr/bin/env python3
"""Offline self-signed keybox generator (EC-only, OMK-compatible).

Why this exists
---------------
OMK 1.3.0-7742865 only parses EC/SEC1 keys inside a keybox and its RSA path is
broken (it rejects even its own bundled template), so anything we hand the engine
must be EC-only. A self-signed box can be produced fully offline, which is what
"刷入 KMI 时本地自动生成" needs. It CANNOT pass Play Integrity STRONG: the chain
roots to a local CA, not Google. The UI must say so.

Usage:
    python3 scripts/keybox_selfsign.py --out keybox-selfsigned.xml [--days 1825]

Needs `cryptography` on the build host only; the app performs the same steps at
runtime with java.security.
"""
import argparse
import datetime
import io

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID


def _name(cn):
    return x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, cn)])


def build(days: int, device_id: str) -> str:
    now = datetime.datetime.now(datetime.timezone.utc)
    root_key = ec.generate_private_key(ec.SECP256R1())
    root_subject = _name("XEC Local Root CA")
    root_cert = (
        x509.CertificateBuilder()
        .subject_name(root_subject)
        .issuer_name(root_subject)
        .public_key(root_key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - datetime.timedelta(days=1))
        .not_valid_after(now + datetime.timedelta(days=days + 1825))
        .add_extension(x509.BasicConstraints(ca=True, path_length=None), critical=True)
        .sign(root_key, hashes.SHA256())
    )
    dev_key = ec.generate_private_key(ec.SECP256R1())
    leaf = (
        x509.CertificateBuilder()
        .subject_name(_name("XEC Local Device"))
        .issuer_name(root_subject)
        .public_key(dev_key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - datetime.timedelta(days=1))
        .not_valid_after(now + datetime.timedelta(days=days))
        .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
        .sign(root_key, hashes.SHA256())
    )
    sec1 = dev_key.private_bytes(
        serialization.Encoding.PEM,
        serialization.PrivateFormat.TraditionalOpenSSL,
        serialization.NoEncryption(),
    ).decode()
    leaf_pem = leaf.public_bytes(serialization.Encoding.PEM).decode()
    root_pem = root_cert.public_bytes(serialization.Encoding.PEM).decode()

    lines = [
        '<?xml version="1.0" encoding="UTF-8"?>',
        "<AndroidAttestation>",
        "    <NumberOfKeyboxes>1</NumberOfKeyboxes>",
        '    <Keybox DeviceID="%s">' % device_id,
        '        <Key algorithm="ecdsa">',
        '            <PrivateKey format="pem">',
        sec1.rstrip("\n"),
        "            </PrivateKey>",
        "            <CertificateChain>",
        "                <NumberOfCertificates>2</NumberOfCertificates>",
        '                <Certificate format="pem">',
        leaf_pem.rstrip("\n"),
        "                </Certificate>",
        '                <Certificate format="pem">',
        root_pem.rstrip("\n"),
        "                </Certificate>",
        "            </CertificateChain>",
        "        </Key>",
        "    </Keybox>",
        "</AndroidAttestation>",
        "",
    ]
    return "\n".join(lines)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--days", type=int, default=1825)
    ap.add_argument("--device-id", default="xec-local-selfsigned")
    args = ap.parse_args()
    io.open(args.out, "w", encoding="utf-8", newline="\n").write(build(args.days, args.device_id))
    print("wrote", args.out)


if __name__ == "__main__":
    main()
