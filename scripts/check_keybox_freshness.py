#!/usr/bin/env python3
"""Release gate for the bundled software-KeyMint keybox.

Background (2026-11-25): 31452/31453 shipped the Yurikey generation whose leaf
ran 2026-11-11..2026-11-25. After that leaf expired the engine carrier
(`userspace/ksud/builtin/tricky_store/engineconf.sh`) downgraded its detector
routing to "off": detector packages were stripped from target.txt and received
the real TEE attestation, while the boot-state spoof still told every reader
that the device was locked and verified. Maple 2.8.2 reported four hard
contradictions from that state (attestation vs. boot command line, TEE state,
TEE boot-state side channel, boot-lock grading).

2026-11-29: the carrier's selector accepts a **multi-box pool** (`keybox.xml`
may carry several `<Keybox>` elements): `select_keybox_from_pool` picks one
currently-usable box at boot and on every periodic sweep, preferring the first
box and falling back to later ones. The bundled `keybox.xml` is currently a
**single usable box** (Yurikey58: one `<Keybox>` with EC+RSA keys), not a
two-box pool; multi-box pools are supported when fetched/imported from external
feeds (for such pools the last box is the long-lived fallback). Two hard
constraints come from the detector side and are enforced here as well:

  * Google-rooted only. `_route_decision` refuses AOSP/Knox roots, and a
    software root combined with "TEE" claims is itself a detection item.
  * A bundled box must not appear in the known-revoked list. Maple 3.0.0 ships
    `res/raw/attestation_revoked_serials.txt` (~1761 Google serials) and
    compares every certificate serial in the chain against it
    (att_a06_revocation / attestation_revocation / drm_level). The "Yurikey54"
    box that used to sit in the manager pool is listed there, so it must never
    be shipped again - `keybox-denylist.txt` is the local copy of that rule.

What the gate enforces (build fails):

  1. Both documents parse, declare the right `<NumberOfKeyboxes>`, and every
     box is structurally sound: 2..8 certificates, issuer/subject links,
     certificate signatures verify, leaf key matches `<PrivateKey>`, root is
     self-signed.
  2. No certificate serial appears in `keybox-denylist.txt` (anti-keybox list).
  3. At least one box is **usable right now**: every certificate in its chain
     is inside its validity window, its root is Google / Google-RKP, it carries
     an ECDSA key (OMY refuses a keybox without an EC entry), and its leaf has
     at least `--require-days` left (same floor as the runtime selector's
     `KEYBOX_MIN_DAYS`). This is the "no usable box" failure.
  4. The engine carrier's document ends with a usable box. The bundled copy is
     a single box, so that box is what OMY signs with; for multi-box pools
     (fetched/imported external feeds), OMY's own parser keeps the *last* EC
     and the *last* RSA block in the document, so the last box must be the
     long-lived safe one and must carry every algorithm used earlier in the
     pool - otherwise OMY would pair the EC key of one keybox with the RSA key
     of another.
  5. The engine copy (`keybox-omk.xml`, mirrored to
     `/data/misc/keystore/omk/keybox.xml`) is a separate gate (2026-12-16, U7):
     exactly one `<Keybox>`, EC-only (`algorithm="ec"`/`"ecdsa"`, no RSA entry),
     its private key in SEC1 `EC PRIVATE KEY` form with `[0]` named-curve
     parameters matching the leaf certificate's curve OID, a Google root, a
     currently-valid chain and leaf with `--require-days` left, and no revoked
     serial. OMK 1.3.0 rejects PKCS#8 / missing curve parameters / RSA entries
     and silently falls back to its AOSP template, so a fresh-looking carrier
     pool is not enough for a release.

  6. Root accounting is per key, never last-wins: every `<Key>` in every box
     must chain to one of the Google anchors, and all keys of a box must share
     the same root kind. A mixed-root box (e.g. EC chain under AOSP + RSA chain
     under Google) is a hard failure rather than being judged by whichever key
     happens to be last in the document.

What is a warning, not a failure (rotation in progress):

  * The best usable box has less than `--min-days` head-room. The bundled
    single box (currently Yurikey58) has a long validity window; external feeds
    or imports (multi-box pools supported) can supply a fresher box when a
    rotating one is near expiry, so blocking the release here would only force
    shipping the expired box later. The hard floor stays `--require-days`
    (1.0, same as the runtime selector): a document with NO usable box still
    fails the build.
  * A box in a multi-box pool (external feed/import) is already expired / not
    yet valid. That is expected for a rotating primary once it ages out; the
    selector simply stops choosing it. A revoked serial is still a hard error,
    not a warning.

Refresh procedure lives in docs/tee-reliability-plan.md; the daily mirror
(`_scratch/keybox_mirror.py`) is the source of the current generation.
"""

import argparse
import base64
import datetime
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parent.parent
CARRIER = ROOT / "userspace/ksud/builtin/tricky_store"
BUILTIN = CARRIER / "keybox.xml"
OMK = CARRIER / "keybox-omk.xml"
DENYLIST = CARRIER / "keybox-denylist.txt"
POOL = ROOT / "manager/app/src/main/assets/xec_keybox.xml"
# 信任锚（公钥 PEM），与 third_party/tricky-addon-enhanced 的 validate.rs 一致。
ROOT_PEMS = {
    "google": ROOT / "third_party/tricky-addon-enhanced/rust/src/keybox/roots/google.pem",
    "google_rkp": ROOT / "third_party/tricky-addon-enhanced/rust/src/keybox/roots/google_rkp.pem",
}

OID_EC_PUBLIC_KEY = bytes.fromhex("2a8648ce3d0201")

_OPENSSL = None


def openssl() -> str:
    global _OPENSSL
    if _OPENSSL:
        return _OPENSSL
    candidates = [
        os.environ.get("OPENSSL"),
        shutil.which("openssl"),
        r"C:\Program Files\Git\usr\bin\openssl.exe",
        "/usr/bin/openssl",
        "/usr/local/opt/openssl/bin/openssl",
    ]
    for candidate in candidates:
        if candidate and pathlib.Path(candidate).is_file():
            _OPENSSL = str(candidate)
            return _OPENSSL
    raise SystemExit("openssl not found on PATH; install it or set OPENSSL")


def run_openssl(args, data=None):
    if isinstance(data, str):
        data = data.encode()
    proc = subprocess.run([openssl(), *args], input=data, capture_output=True)
    if proc.returncode != 0:
        detail = (proc.stderr or proc.stdout).decode("utf-8", "replace").strip()
        raise RuntimeError("openssl %s failed: %s" % (" ".join(args), detail[:300]))
    return proc.stdout


def clean_pem(node_text):
    return "\n".join(line.strip() for line in (node_text or "").splitlines()) + "\n"


def pem_body(pem_bytes):
    """DER bytes of a PEM block (certificate or public key)."""
    body = b"".join(
        line.strip() for line in pem_bytes.splitlines() if not line.strip().startswith(b"-----")
    )
    return base64.b64decode(body)


def cert_dates(pem):
    out = run_openssl(["x509", "-noout", "-startdate", "-enddate"], pem.encode()).decode(
        "utf-8", "replace"
    )
    start = re.search(r"notBefore=(.+)", out)
    end = re.search(r"notAfter=(.+)", out)
    if not start or not end:
        raise RuntimeError("openssl did not report certificate dates")

    def parse(value):
        return datetime.datetime.strptime(value.strip(), "%b %d %H:%M:%S %Y %Z").replace(
            tzinfo=datetime.timezone.utc
        )

    return parse(start.group(1)), parse(end.group(1))


def cert_names(pem):
    out = run_openssl(
        ["x509", "-noout", "-subject", "-issuer", "-nameopt", "RFC2253"], pem.encode()
    ).decode("utf-8", "replace")
    issuer = subject = None
    for line in out.splitlines():
        if line.startswith("subject="):
            subject = line.split("=", 1)[1].strip()
        elif line.startswith("issuer="):
            issuer = line.split("=", 1)[1].strip()
    if issuer is None or subject is None:
        raise RuntimeError("openssl did not report certificate names")
    return subject, issuer


def cert_serial(pem):
    out = run_openssl(["x509", "-noout", "-serial"], pem.encode()).decode("utf-8", "replace")
    match = re.search(r"serial=([0-9A-Fa-f]+)", out)
    if not match:
        raise RuntimeError("openssl did not report a serial number")
    return match.group(1).lower().lstrip("0") or "0"


def cert_public_key(pem):
    return run_openssl(["x509", "-noout", "-pubkey"], pem.encode())


def private_public_key(pem):
    return run_openssl(["pkey", "-pubout"], pem.encode())


def verify_chain(pems):
    """Verify every signature in the chain with openssl (not just the names)."""
    with tempfile.TemporaryDirectory(prefix="keybox-chain-") as tmp:
        tmp = pathlib.Path(tmp)
        for index, pem in enumerate(pems):
            (tmp / ("c%d.pem" % index)).write_text(pem, encoding="utf-8")
        root = tmp / ("c%d.pem" % (len(pems) - 1))
        args = ["verify", "-CAfile", str(root)]
        if len(pems) > 2:
            untrusted = tmp / "untrusted.pem"
            untrusted.write_text("".join(pems[1:-1]), encoding="utf-8")
            args += ["-untrusted", str(untrusted)]
        proc = subprocess.run([openssl(), *args, str(tmp / "c0.pem")], capture_output=True)
        if proc.returncode != 0:
            detail = (proc.stderr or proc.stdout).decode("utf-8", "replace").strip()
            last = detail.splitlines()[-1][:160] if detail else "chain verify failed"
            return False, last
        proc = subprocess.run(
            [openssl(), "verify", "-CAfile", str(root), "-check_ss_sig", str(root)],
            capture_output=True,
        )
        if proc.returncode != 0:
            return False, "root self-signature does not verify"
    return True, ""


def root_kind(pems):
    """Compare the chain root's public key with the Google trust anchors."""
    try:
        root_pub = pem_body(run_openssl(["x509", "-noout", "-pubkey"], pems[-1].encode()))
    except RuntimeError:
        return "unknown"
    for name, path in ROOT_PEMS.items():
        if not path.is_file():
            continue
        try:
            if pem_body(path.read_bytes()) == root_pub:
                return name
        except Exception:  # noqa: BLE001 - a broken anchor must not crash the gate
            continue
    return "unknown"


def der_tlv(data, offset=0):
    """Read one strict DER TLV; return (tag, content_bytes, next_offset)."""
    if offset + 2 > len(data):
        raise ValueError("truncated DER")
    tag = data[offset]
    first = data[offset + 1]
    pos = offset + 2
    if first < 0x80:
        length = first
    else:
        count = first & 0x7F
        if count == 0 or count > 4 or pos + count > len(data):
            raise ValueError("malformed DER length")
        length = int.from_bytes(data[pos : pos + count], "big")
        pos += count
    end = pos + length
    if end > len(data):
        raise ValueError("DER value overruns buffer")
    return tag, data[pos:end], end


def pem_der(text):
    """DER bytes of one PEM block (certificate or private key)."""
    body = "".join(
        line.strip()
        for line in (text or "").splitlines()
        if line.strip() and not line.strip().startswith("-----")
    )
    if not body:
        raise ValueError("empty PEM body")
    return base64.b64decode(body, validate=True)


def sec1_curve_oid(pem_text):
    """Return the named-curve OID bytes from SEC1 `[0] parameters`, or None.

    OMK 1.3.0's `import_sec1_private_key()` requires `ECPrivateKey.parameters`
    to be a named-curve OID; it rejects a PKCS#8 wrapper and a SEC1 key with
    no `[0]` field. A SEC1 key that embeds curve parameters inside PKCS#8 (or
    carries explicit parameters) is not acceptable either.
    """
    der = pem_der(pem_text)
    tag, body, end = der_tlv(der, 0)
    if tag != 0x30 or end != len(der):
        raise ValueError("SEC1 ECPrivateKey is not a single SEQUENCE")
    pos = 0
    tag, _version, pos = der_tlv(body, pos)
    if tag != 0x02:
        raise ValueError("SEC1 ECPrivateKey has no version INTEGER")
    tag, _key, pos = der_tlv(body, pos)
    if tag != 0x04:
        raise ValueError("SEC1 ECPrivateKey has no privateKey OCTET STRING")
    params = None
    while pos < len(body):
        tag, value, pos = der_tlv(body, pos)
        if tag == 0xA0:
            ptag, oid, pend = der_tlv(value, 0)
            if ptag != 0x06 or pend != len(value):
                raise ValueError("SEC1 [0] parameters are not a named-curve OID")
            params = oid
    return params


def cert_curve_oid(cert_pem):
    """Named-curve OID bytes from the leaf certificate SubjectPublicKeyInfo."""
    der = pem_der(cert_pem)
    tag, cert_body, end = der_tlv(der, 0)
    if tag != 0x30 or end != len(der):
        raise ValueError("certificate is not a single SEQUENCE")
    tag, tbs, _ = der_tlv(cert_body, 0)
    if tag != 0x30:
        raise ValueError("certificate has no TBSCertificate SEQUENCE")
    pos = 0
    tag, _first, next_pos = der_tlv(tbs, pos)
    if tag == 0xA0:
        pos = next_pos
    tag, _serial, pos = der_tlv(tbs, pos)
    if tag != 0x02:
        raise ValueError("TBSCertificate has no serialNumber INTEGER")
    # signature, issuer, validity, subject
    for _ in range(4):
        tag, _field, pos = der_tlv(tbs, pos)
        if tag != 0x30:
            raise ValueError("TBSCertificate field is not a SEQUENCE")
    tag, spki, _ = der_tlv(tbs, pos)
    if tag != 0x30:
        raise ValueError("TBSCertificate has no SubjectPublicKeyInfo SEQUENCE")
    tag, algorithm, _ = der_tlv(spki, 0)
    if tag != 0x30:
        raise ValueError("SubjectPublicKeyInfo has no AlgorithmIdentifier")
    tag, oid, pos = der_tlv(algorithm, 0)
    if tag != 0x06 or oid != OID_EC_PUBLIC_KEY:
        raise ValueError("leaf public key is not id-ecPublicKey")
    tag, curve_oid, pos = der_tlv(algorithm, pos)
    if tag != 0x06 or pos != len(algorithm):
        raise ValueError("leaf EC public key has no named-curve parameter OID")
    return curve_oid


def load_denylist():
    if not DENYLIST.is_file():
        return None
    serials = set()
    for line in DENYLIST.read_text(encoding="utf-8", errors="replace").splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        serials.add(line.split()[0].lower())
    return serials


class Box:
    """One <Keybox>: structural verdict plus per-key facts."""

    def __init__(self, index):
        self.index = index
        self.algorithm = set()
        self.days = None            # ta-style floor((notAfter - now)/86400), min over keys
        self.valid_now = True       # every cert of every key inside its window
        self.roots = []             # trust-root kind of every key (never last-wins)
        self.root = "unknown"       # single kind, "mixed", or "unknown"
        self.serials = []
        self.revoked = []           # denylisted serials found in this box
        self.errors = []            # structural problems (hard failures)

    def usable(self, min_days):
        return (
            not self.errors
            and self.valid_now
            and self.days is not None
            and self.days >= min_days
            and self.root in ("google", "google_rkp")
            and bool(self.roots)
            and all(root in ("google", "google_rkp") for root in self.roots)
            and "ecdsa" in self.algorithm
            and not self.revoked
        )

    def describe(self):
        return (
            "box[%d] alg=%-11s root=%-10s leaf_days_left=%-4s valid_now=%s"
            % (
                self.index,
                ",".join(sorted(self.algorithm)) or "-",
                self.root,
                "?" if self.days is None else self.days,
                self.valid_now,
            )
        )


def inspect_box(index, box, now, denylist, omk=False):
    facts = Box(index)
    keys = box.findall("Key")
    if not keys:
        facts.errors.append("box[%d] has no <Key>" % index)
        return facts
    if omk and len(keys) != 1:
        facts.errors.append(
            "box[%d] OMK copy must carry exactly one EC <Key> (found %d)"
            % (index, len(keys))
        )
    for key_index, key in enumerate(keys):
        label = "box[%d].key[%d]" % (index, key_index)
        chain = key.find("CertificateChain")
        if chain is None:
            facts.errors.append("%s has no CertificateChain" % label)
            continue
        declared = chain.find("NumberOfCertificates")
        cert_nodes = chain.findall("Certificate")
        if declared is None:
            facts.errors.append("%s has no NumberOfCertificates" % label)
        elif (declared.text or "").strip() != str(len(cert_nodes)):
            facts.errors.append(
                "%s declares %s certificates but carries %d"
                % (label, (declared.text or "").strip(), len(cert_nodes))
            )
        if not 2 <= len(cert_nodes) <= 8:
            facts.errors.append(
                "%s carries %d certificates (expected 2..8)" % (label, len(cert_nodes))
            )
            continue

        raw_algorithm = (key.get("algorithm") or "").strip()
        algorithm = raw_algorithm.lower()
        if algorithm in ("ec", "ecdsa"):
            facts.algorithm.add("ecdsa")
        elif algorithm:
            facts.algorithm.add(algorithm)
        else:
            facts.errors.append("%s has no algorithm attribute" % label)
        if omk and raw_algorithm not in ("ec", "ecdsa"):
            facts.errors.append(
                "%s OMK copy is not EC-only with lowercase algorithm=\"ec\"/\"ecdsa\" "
                "(found algorithm=%r)" % (label, raw_algorithm or "missing")
            )

        pems = [clean_pem(node.text) for node in cert_nodes]
        try:
            dates = [cert_dates(pem) for pem in pems]
            names = [cert_names(pem) for pem in pems]
            serials = [cert_serial(pem) for pem in pems]
        except RuntimeError as error:
            facts.errors.append("%s certificate cannot be parsed: %s" % (label, error))
            continue

        facts.serials.extend(serials)
        if denylist is not None:
            facts.revoked.extend(serial for serial in serials if serial in denylist)

        for not_before, not_after in dates:
            if now > not_after or now < not_before:
                facts.valid_now = False
        for cert_index in range(len(pems) - 1):
            if names[cert_index][1] != names[cert_index + 1][0]:
                facts.errors.append(
                    "%s certificate[%d] issuer does not match certificate[%d] subject"
                    % (label, cert_index, cert_index + 1)
                )
        if names[-1][0] != names[-1][1]:
            facts.errors.append("%s root certificate is not self-signed" % label)

        try:
            private = key.find("PrivateKey")
            if private is None or not (private.text or "").strip():
                facts.errors.append("%s has no PrivateKey" % label)
            else:
                private_text = clean_pem(private.text)
                if omk:
                    # OMK 1.3.0 只走 import_sec1_private_key：SEC1 EC PRIVATE KEY
                    # 且必须带 [0] named-curve OID；PKCS#8 / 缺参数会被它判无效并
                    # 静默退回内置 AOSP 模板（fallback=true）。
                    if "BEGIN EC PRIVATE KEY" not in private_text:
                        facts.errors.append(
                            "%s OMK private key must be SEC1 EC PRIVATE KEY "
                            "(found %s); OMK 1.3.0 cannot import it"
                            % (
                                label,
                                "PKCS#8"
                                if "BEGIN PRIVATE KEY" in private_text
                                else "other/unparseable",
                            )
                        )
                    else:
                        try:
                            sec1_oid = sec1_curve_oid(private_text)
                            leaf_oid = cert_curve_oid(pems[0])
                        except (ValueError, RuntimeError) as der_error:
                            facts.errors.append(
                                "%s OMK SEC1 key cannot be checked: %s"
                                % (label, der_error)
                            )
                        else:
                            if sec1_oid is None:
                                facts.errors.append(
                                    "%s OMK SEC1 key has no [0] named-curve parameters "
                                    "(OMK 1.3.0 rejects it and falls back to its template)"
                                    % label
                                )
                            elif leaf_oid is None:
                                facts.errors.append(
                                    "%s leaf certificate has no named-curve OID" % label
                                )
                            elif sec1_oid != leaf_oid:
                                facts.errors.append(
                                    "%s OMK SEC1 curve OID does not match the leaf "
                                    "certificate" % label
                                )
                elif "BEGIN PRIVATE KEY" not in private_text:
                    # ta-enhanced 的 Rust 解析器只认 PKCS#8（BEGIN PRIVATE KEY）。
                    # SEC1（BEGIN EC PRIVATE KEY / RSA PRIVATE KEY）在 Python 这侧能解析、
                    # 门禁全绿，但设备上会报 "private key present but unparseable"，
                    # key_match=mismatched → 引擎签不出证明 → 检测工具拿到真实 TEE。
                    # 31461 随包的箱子就是这个形态，2026-12-08 真机定位。
                    facts.errors.append(
                        "%s private key is not PKCS#8 (BEGIN PRIVATE KEY); "
                        "ta-enhanced cannot parse it" % label
                    )
                if private_public_key(private_text) != cert_public_key(pems[0]):
                    facts.errors.append("%s private key does not match the leaf certificate" % label)
        except RuntimeError as error:
            facts.errors.append("%s private key cannot be validated: %s" % (label, error))

        ok, detail = verify_chain(pems)
        if not ok:
            facts.errors.append("%s chain signature verify failed: %s" % (label, detail))
        kind = root_kind(pems)
        facts.roots.append(kind)
        if kind not in ("google", "google_rkp"):
            facts.errors.append(
                "%s root is %s; every key must chain to a Google/Google RKP root"
                % (label, kind)
            )
        # 与 ta-enhanced 一致：叶子剩余天数按整日向下取整，>=1 才够"今天之后继续用"。
        leaf_days = int((dates[0][1] - now).total_seconds() // 86400)
        facts.days = leaf_days if facts.days is None else min(facts.days, leaf_days)
    kinds = sorted(set(facts.roots))
    if not kinds:
        facts.root = "unknown"
    elif len(kinds) == 1:
        facts.root = kinds[0]
    else:
        facts.root = "mixed(%s)" % ",".join(kinds)
        facts.errors.append(
            "box[%d] mixes trust roots across keys (%s); every key in a box must "
            "share one Google/Google RKP root" % (index, ",".join(kinds))
        )
    return facts


def check_document(
    path, now, denylist, min_days, warn_days, require_last_usable, omk=False
):
    """Return (errors, warnings, notes). Errors fail the build; warnings do not."""
    errors, warnings, notes = [], [], []
    if not path.is_file():
        return ["%s is missing" % path], warnings, notes
    try:
        root = ET.fromstring(path.read_bytes())
    except ET.ParseError as error:
        return ["%s is not valid XML: %s" % (path, error)], warnings, notes
    if root.tag != "AndroidAttestation":
        errors.append("%s root element is %r, expected AndroidAttestation" % (path, root.tag))
    boxes = root.findall("Keybox")
    if not boxes:
        return errors + ["%s carries no <Keybox>" % path], warnings, notes
    if omk and len(boxes) != 1:
        errors.append(
            "%s OMK copy must carry exactly one <Keybox> (found %d)"
            % (path.name, len(boxes))
        )
    declared = root.find("NumberOfKeyboxes")
    if declared is None or (declared.text or "").strip() != str(len(boxes)):
        errors.append(
            "%s NumberOfKeyboxes does not match the %d boxes it carries" % (path, len(boxes))
        )

    facts = [
        inspect_box(index, box, now, denylist, omk=omk)
        for index, box in enumerate(boxes)
    ]
    for fact in facts:
        notes.append("  " + fact.describe())
        errors.extend("%s %s" % (path.name, error) for error in fact.errors)
        if fact.revoked:
            errors.append(
                "%s box[%d] carries known-revoked chain serial(s) %s "
                "(see userspace/ksud/builtin/tricky_store/keybox-denylist.txt; "
                "Maple 3.0.0 compares against the bundled Google revocation list)"
                % (path.name, fact.index, ",".join(fact.revoked))
            )
        if not fact.valid_now:
            if omk:
                errors.append(
                    "%s box[%d] OMK copy is outside its validity window right now "
                    "(leaf_days_left=%s); the engine would present an expired chain"
                    % (path.name, fact.index, fact.days)
                )
            else:
                warnings.append(
                    "%s box[%d] is outside its validity window right now "
                    "(leaf_days_left=%s) - the selector will skip it"
                    % (path.name, fact.index, fact.days)
                )

    if len(facts) == 1:
        notes.append(
            "  single box document (bundled copy is one box; multi-box pools "
            "come from external feeds/imports)"
        )

    usable = [fact for fact in facts if fact.usable(min_days)]
    if not usable:
        target = "OMK copy" if omk else "box"
        errors.append(
            "%s: no %s is usable right now (need: currently-valid chain, Google root, "
            "ECDSA key, leaf >= %.1f days left, not revoked); detector routing would "
            "fall back to the real TEE" % (path.name, target, min_days)
        )
        return errors, warnings, notes

    best = max(usable, key=lambda fact: fact.days)
    notes.append(
        "  best usable box[%d] leaf_days_left=%s root=%s" % (best.index, best.days, best.root)
    )
    if omk:
        for fact in facts:
            if fact.days is not None and fact.days < warn_days:
                warnings.append(
                    "%s: OMK box[%d] has %s day(s) left (< %.1f); rotate the OMK copy "
                    "before it expires"
                    % (path.name, fact.index, fact.days, warn_days)
                )
    else:
        primary = facts[0]
        if primary.days is None or primary.days < warn_days:
            warnings.append(
                "%s: primary (first) box[%d] has %s day(s) left (< %.1f). Release is allowed "
                "because box[%d] is usable (%s days) and external feeds/imports (multi-box "
                "pools supported) can refresh it, but rotate the bundled single box as soon "
                "as upstream publishes one"
                % (path.name, primary.index, primary.days, warn_days, best.index, best.days)
            )

    if require_last_usable and not omk:
        last = facts[-1]
        if not last.usable(min_days):
            errors.append(
                "%s: the LAST box must be usable (OMY keeps the last EC/RSA block, so it "
                "is what signs when the selector never runs): %s"
                % (path.name, last.describe())
            )
        # OMY 是"按算法各取最后一块"（keybox.rs: KEY_BLOCK_RE 迭代时后一份覆盖前一份），
        # 不是"取最后一个 <Keybox>"。若前面的箱子带 RSA、最后一份只有 EC，OMY 会把
        # 前一份的 RSA 私钥/链和最后一份的 EC 拼在一起用——两份箱子的身份混搭。
        # 因此最后一份必须覆盖池里出现过的每一种算法。
        earlier = set()
        for fact in facts[:-1]:
            earlier.update(fact.algorithm)
        missing = sorted(earlier - last.algorithm)
        if missing:
            errors.append(
                "%s: the LAST box must also carry every algorithm present earlier in the "
                "pool (%s) because OMY resolves EC and RSA independently; otherwise it "
                "mixes two keybox identities" % (path.name, ",".join(missing))
            )
    return errors, warnings, notes


ROTATION_WARN_DAYS = 3.0


def main():
    parser = argparse.ArgumentParser(description="Bundled keybox freshness gate")
    parser.add_argument(
        "--min-days",
        type=float,
        default=ROTATION_WARN_DAYS,
        help="rotation head-room warning threshold (default 3.0)",
    )
    parser.add_argument(
        "--require-days",
        type=float,
        default=1.0,
        help="minimum leaf days for a box to count as usable (default 1.0, same as the "
        "runtime selector's KEYBOX_MIN_DAYS)",
    )
    parser.add_argument(
        "--as-of",
        default=None,
        help="evaluate as if today were this date (YYYY-MM-DD, UTC noon) - used to rehearse "
        "the expiry scenario",
    )
    parser.add_argument("--files", nargs="*", default=None)
    args = parser.parse_args()

    now = datetime.datetime.now(datetime.timezone.utc)
    if args.as_of:
        try:
            day = datetime.datetime.strptime(args.as_of, "%Y-%m-%d")
        except ValueError:
            raise SystemExit("--as-of must be YYYY-MM-DD")
        now = day.replace(hour=12, tzinfo=datetime.timezone.utc)

    denylist = load_denylist()
    if denylist is None:
        print("ERROR: %s is missing (it is the anti-keybox revocation guard)" % DENYLIST)
        return 1
    if not denylist:
        print("ERROR: %s lists no serial; refusing a gate that cannot catch revoked boxes" % DENYLIST)
        return 1

    if args.files:
        targets = []
        for item in args.files:
            path = pathlib.Path(item)
            # Explicit files named keybox-omk.xml are validated as the OMK copy.
            targets.append((path, False, path.name == "keybox-omk.xml"))
    else:
        # 引擎随包 keybox（当前是单箱，不是多箱池；外部 feed/导入可提供多箱池）：
        # 最后一份必须是可用箱（OMY 的"最后一块"语义；单箱时即该箱本身）；OMK 副本
        # 走独立门禁（EC-only + SEC1 named-curve 参数 + Google 根 + 有效期/吊销）。
        targets = [
            (BUILTIN, True, False),
            (OMK, False, True),
            (POOL, False, False),
        ]

    all_errors, all_warnings = [], []
    for path, require_last, omk in targets:
        errors, warnings, notes = check_document(
            path,
            now,
            denylist,
            args.require_days,
            args.min_days,
            require_last,
            omk=omk,
        )
        print(
            "== %s%s (as of %s UTC)"
            % (path, " [OMK copy]" if omk else "", now.strftime("%Y-%m-%d"))
        )
        for note in notes:
            print(note)
        for warning in warnings:
            print("WARN: " + warning)
        for error in errors:
            print("ERROR: " + error)
        all_errors.extend(errors)
        all_warnings.extend(warnings)

    if all_errors:
        print(
            "\nThe bundled keybox is not usable for a release. Refresh it first:\n"
            "  run the daily mirror (_scratch/keybox_mirror.py all) to fetch the\n"
            "  current yurikey generation, then decode _scratch/keybox-mirror/yurikey\n"
            "  into userspace/ksud/builtin/tricky_store/keybox.xml (the bundled copy is a\n"
            "  single box; if you build a multi-box pool from an external feed/import, keep\n"
            "  the long-lived unrevoked fallback as the last box - never the revoked\n"
            "  Yurikey54; see keybox-denylist.txt), and rebuild\n"
            "  manager/app/src/main/assets/xec_keybox.xml from the merged feed.\n"
            "  keybox-omk.xml must be a single EC-only box in SEC1 form with [0]\n"
            "  named-curve parameters matching its leaf certificate (and a Google root);\n"
            "  regenerate it together with the bundled generation.\n"
            "See docs/tee-reliability-plan.md for the full procedure."
        )
        return 1
    if all_warnings:
        print(
            "\nBundled keybox is usable; %d warning(s) above (rotation pending)." % len(all_warnings)
        )
        return 0
    print("\nBundled keybox is fresh enough (>= %.1f leaf days)." % args.min_days)
    return 0


if __name__ == "__main__":
    sys.exit(main())
