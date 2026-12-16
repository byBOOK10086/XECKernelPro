"""R-04 / R-09 regressions for the engine-side OMK copy and shell keybox flow.

Run: python -m unittest discover -s userspace/ksud/tests -p 'test_*.py'

The shell tests extract the real functions from the built-in scripts and run
them with a fake `xudc keybox omk` helper, so the ordering/rollback/fallback
rules are exercised on the host without root, Android or a real keybox.
The freshness-gate tests call the repository's release guard directly against
the bundled fixtures (openssl is required, as in CI).
"""

import base64
import datetime
import hashlib
import importlib.util
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[3]
CARRIER = ROOT / "userspace/ksud/builtin/tricky_store"
SERVICE = CARRIER / "service.sh"
POST_FS = CARRIER / "post-fs-data.sh"
ENGINECONF = CARRIER / "engineconf.sh"
KEYBOX_FEED = CARRIER / "keybox-feed.sh"
BASH = shutil.which("bash") or "C:/Program Files/Git/bin/bash.exe"

DERIVED_PREFIX = b"DERIVED-OMK\n"


def load_freshness_gate():
    spec = importlib.util.spec_from_file_location(
        "check_keybox_freshness", ROOT / "scripts/check_keybox_freshness.py"
    )
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def shell_function(text, signature):
    lines = text.splitlines()
    start = next(i for i, line in enumerate(lines) if line.startswith(signature))
    for end in range(start + 1, len(lines)):
        if lines[end] == "}":
            return "\n".join(lines[start : end + 1])
    raise AssertionError("unterminated shell function: %s" % signature)


def sha256_file(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


class ShellHarness(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix="keybox-omk-test-")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.runtime = self.root / "runtime"
        self.module = self.root / "module"
        self.omk = self.root / "omk"
        for path in [self.runtime, self.module, self.omk]:
            path.mkdir()
        for name in ["engineconf.sh", "keybox-feed.sh"]:
            shutil.copyfile(CARRIER / name, self.module / name)
        (self.module / "keybox-omk.xml").write_bytes(
            (CARRIER / "keybox-omk.xml").read_bytes()
        )
        (self.module / "engine-gate.sh").write_text(
            "engine_gate_check() {\n"
            '    if [ "${GATE_RC:-0}" = "0" ]; then return 0; fi\n'
            '    echo "skip: test gate"\n'
            "    return 1\n"
            "}\n",
            encoding="utf-8",
            newline="\n",
        )
        self.xudc = self.root / "fake-xudc"
        self.xudc.write_text(
            "#!/bin/sh\n"
            'if [ "$2" = "omk" ] && [ "$3" = "--help" ]; then exit 0; fi\n'
            '[ "$1" = "keybox" ] && [ "$2" = "omk" ] || exit 2\n'
            'src="$3"; dst="$4"\n'
            '[ -f "$src" ] || exit 3\n'
            'n=$(grep -c \'<Keybox\' "$src" 2>/dev/null)\n'
            'case "$n" in \'\'|*[!0-9]*) n=0 ;; esac\n'
            '[ "$n" -lt 2 ] || { echo "keybox_omk=failed reason=multi-box"; exit 1; }\n'
            '[ -f "$FIXTURE/derive-fail" ] && { echo "keybox_omk=failed reason=invalid-der"; exit 1; }\n'
            '{ printf \'DERIVED-OMK\\n\'; cat "$src"; } > "$dst" || exit 4\n',
            encoding="utf-8",
            newline="\n",
        )
        self.xudc.chmod(0o755)
        self.legacy_xudc = self.root / "legacy-xudc"
        self.legacy_xudc.write_text(
            "#!/bin/sh\n"
            'echo "error: unrecognized subcommand" >&2\n'
            "exit 2\n",
            encoding="utf-8",
            newline="\n",
        )
        self.legacy_xudc.chmod(0o755)
        self.live = self.runtime / "keybox.xml"
        self.runtime_omk = self.runtime / "keybox-omk.xml"
        self.target_omk = self.omk / "keybox.xml"

    def run_script(self, code, extra_env=None):
        script = self.root / "run.sh"
        script.write_text(code, encoding="utf-8", newline="\n")
        env = dict(
            os.environ,
            FIXTURE=self.root.as_posix(),
            XUDC_BIN=self.xudc.as_posix(),
        )
        env.pop("ENGINE_ALLOWED", None)
        env.pop("GATE_RC", None)
        if extra_env:
            env.update(extra_env)
        return subprocess.run(
            [BASH, script.as_posix()],
            env=env,
            capture_output=True,
            text=True,
            timeout=60,
        )

    def write(self, path, data):
        path.parent.mkdir(parents=True, exist_ok=True)
        if isinstance(data, bytes):
            path.write_bytes(data)
        else:
            path.write_text(data, encoding="utf-8", newline="\n")

    def mirror_script(self, service_functions, action):
        return (
            'RUNTIME="$FIXTURE/runtime"\n'
            'MODPATH="$FIXTURE/module"\n'
            'OMK="$FIXTURE/omk"\n'
            "export RUNTIME MODPATH OMK FIXTURE XUDC_BIN\n"
            'log_line() { printf \'%s\\n\' "$*" >> "$FIXTURE/log"; }\n'
            "chown() { return 0; }\n"
            'ENGINE_ALLOWED="${ENGINE_ALLOWED:-1}"\n'
            'export ENGINE_ALLOWED\n'
            '. "$MODPATH/engineconf.sh"\n'
            + "\n".join(service_functions)
            + '\n_KB_OMK="$OMK/keybox.xml"\n'
            '_KB_CARRIER_OMK="$RUNTIME/keybox-omk.xml"\n'
            + action
            + "\n"
        )

    def run_mirror(self, engine_allowed="1", xudc_bin=None):
        source = SERVICE.read_text(encoding="utf-8")
        functions = [
            shell_function(source, "_kb_sha() {"),
            shell_function(source, "_kb_device_id() {"),
            shell_function(source, "_kb_write_carrier_omk() {"),
            shell_function(source, "_kb_mirror_omk_target() {"),
            shell_function(source, "_mirror_keybox_unlocked() {"),
        ]
        extra = {"ENGINE_ALLOWED": engine_allowed}
        if xudc_bin is not None:
            extra["XUDC_BIN"] = xudc_bin
        return self.run_script(
            self.mirror_script(functions, "_mirror_keybox_unlocked; echo mirror_rc=$?"),
            extra,
        )

    def run_seed(self, extra_env=None):
        source = POST_FS.read_text(encoding="utf-8")
        code = (
            'RUNTIME="$FIXTURE/runtime"\n'
            'MODPATH="$FIXTURE/module"\n'
            'OMK="$FIXTURE/omk"\n'
            'OMK_STATE="$FIXTURE/omk-state"\n'
            'LOG_FILE="$RUNTIME/.engine.log"\n'
            "export RUNTIME MODPATH OMK OMK_STATE LOG_FILE FIXTURE XUDC_BIN\n"
            'log_line() { printf \'%s\\n\' "$*" >> "$LOG_FILE"; }\n'
            "chown() { return 0; }\n"
            '. "$MODPATH/engineconf.sh"\n'
            + shell_function(source, "seed_keybox() {")
            + "\nseed_keybox; echo seed_rc=$?\n"
        )
        return self.run_script(code, extra_env)

    def log_text(self):
        log = self.root / "log"
        return log.read_text(encoding="utf-8") if log.exists() else ""

    def seed_log(self):
        log = self.runtime / ".engine.log"
        return log.read_text(encoding="utf-8") if log.exists() else ""


class MirrorTests(ShellHarness):
    def test_mirror_derives_from_live_and_replaces_stale_copies(self):
        live = (CARRIER / "keybox.xml").read_bytes()
        self.write(self.live, live)
        self.write(self.runtime_omk, b"STALE-RUNTIME")
        self.write(self.target_omk, b"STALE-TARGET")
        result = self.run_mirror()
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        expected = DERIVED_PREFIX + live
        self.assertEqual(self.runtime_omk.read_bytes(), expected)
        self.assertEqual(self.target_omk.read_bytes(), expected)
        self.assertIn("mirrored to", self.log_text())
        self.assertNotIn("WARN keybox", self.log_text())

    def test_mirror_falls_back_to_bundled_for_multi_box_live(self):
        bundled = (CARRIER / "keybox-omk.xml").read_bytes()
        packed = (CARRIER / "keybox.xml").read_text(encoding="utf-8")
        box = packed[
            packed.index("<Keybox") : packed.index("</Keybox>") + len("</Keybox>")
        ]
        multi = (
            '<AndroidAttestation><NumberOfKeyboxes>2</NumberOfKeyboxes>'
            + box
            + box
            + "</AndroidAttestation>"
        )
        self.write(self.live, multi)
        self.write(self.runtime_omk, b"STALE-RUNTIME")
        self.write(self.target_omk, b"STALE-TARGET")
        result = self.run_mirror()
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        self.assertEqual(self.target_omk.read_bytes(), bundled)
        self.assertEqual(self.runtime_omk.read_bytes(), bundled)
        self.assertIn("WARN keybox: live OMK derivation failed", self.log_text())

    def test_mirror_falls_back_to_bundled_when_helper_present_but_fails(self):
        bundled = (CARRIER / "keybox-omk.xml").read_bytes()
        self.write(self.live, (CARRIER / "keybox.xml").read_bytes())
        self.write(self.runtime_omk, b"STALE-RUNTIME")
        self.write(self.target_omk, b"STALE-TARGET")
        self.write(self.root / "derive-fail", b"1")
        result = self.run_mirror()
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        self.assertEqual(self.target_omk.read_bytes(), bundled)
        self.assertEqual(self.runtime_omk.read_bytes(), bundled)
        self.assertIn("helper=capable", self.log_text())

    def test_mirror_prefers_runtime_when_helper_missing(self):
        self.write(self.live, (CARRIER / "keybox.xml").read_bytes())
        self.write(self.runtime_omk, b"MANAGER-OMK")
        self.write(self.target_omk, b"STALE-TARGET")
        result = self.run_mirror(xudc_bin="/nonexistent/xudc")
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        # With no helper, `_xudc_bin` cannot find xudc and the manager-written
        # runtime copy is the freshest fallback (bundled is not used).
        self.assertEqual(self.target_omk.read_bytes(), b"MANAGER-OMK")
        self.assertIn("helper=missing", self.log_text())

    def test_mirror_prefers_runtime_when_helper_is_legacy(self):
        self.write(self.live, (CARRIER / "keybox.xml").read_bytes())
        self.write(self.runtime_omk, b"MANAGER-OMK")
        self.write(self.target_omk, b"STALE-TARGET")
        result = self.run_mirror(xudc_bin=self.legacy_xudc.as_posix())
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        self.assertEqual(self.target_omk.read_bytes(), b"MANAGER-OMK")
        self.assertIn("helper=unsupported", self.log_text())

    def test_mirror_uses_bundled_when_capable_helper_fails(self):
        bundled = (CARRIER / "keybox-omk.xml").read_bytes()
        self.write(self.live, (CARRIER / "keybox.xml").read_bytes())
        self.write(self.runtime_omk, b"MANAGER-OMK")
        self.write(self.target_omk, b"STALE-TARGET")
        self.write(self.root / "derive-fail", b"1")
        result = self.run_mirror()
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        self.assertEqual(self.target_omk.read_bytes(), bundled)
        self.assertIn("helper=capable", self.log_text())

    def test_mirror_uses_bundled_when_helper_missing_and_runtime_absent(self):
        bundled = (CARRIER / "keybox-omk.xml").read_bytes()
        self.write(self.live, (CARRIER / "keybox.xml").read_bytes())
        self.write(self.target_omk, b"STALE-TARGET")
        result = self.run_mirror(xudc_bin="/nonexistent/xudc")
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        self.assertEqual(self.target_omk.read_bytes(), bundled)
        self.assertEqual(self.runtime_omk.read_bytes(), bundled)
        self.assertIn("helper=missing", self.log_text())

    def test_mirror_skips_when_gate_denied(self):
        self.write(self.live, (CARRIER / "keybox.xml").read_bytes())
        self.write(self.runtime_omk, b"OLD-RUNTIME")
        self.write(self.target_omk, b"OLD-TARGET")
        result = self.run_mirror(engine_allowed="0")
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        self.assertEqual(self.runtime_omk.read_bytes(), b"OLD-RUNTIME")
        self.assertEqual(self.target_omk.read_bytes(), b"OLD-TARGET")
        self.assertEqual(self.log_text(), "")


class SeedTests(ShellHarness):
    def test_seed_derives_from_single_box_live_before_stale_fallbacks(self):
        live = (CARRIER / "keybox.xml").read_bytes()
        self.write(self.live, live)
        self.write(self.runtime_omk, b"STALE-RUNTIME")
        self.write(self.target_omk, b"STALE-TARGET")
        result = self.run_seed()
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        expected = DERIVED_PREFIX + live
        self.assertEqual(self.runtime_omk.read_bytes(), expected)
        self.assertEqual(self.target_omk.read_bytes(), expected)
        self.assertNotIn("WARN post-fs-data", self.seed_log())

    def test_seed_respects_gate(self):
        self.write(self.live, (CARRIER / "keybox.xml").read_bytes())
        self.write(self.runtime_omk, b"OLD-RUNTIME")
        self.write(self.target_omk, b"OLD-TARGET")
        result = self.run_seed({"GATE_RC": "1"})
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        self.assertEqual(self.runtime_omk.read_bytes(), b"OLD-RUNTIME")
        self.assertEqual(self.target_omk.read_bytes(), b"OLD-TARGET")
        self.assertIn("INFO gate: keybox not mirrored", self.seed_log())

    def test_seed_falls_back_for_multi_box_live(self):
        bundled = (CARRIER / "keybox-omk.xml").read_bytes()
        packed = (CARRIER / "keybox.xml").read_text(encoding="utf-8")
        box = packed[
            packed.index("<Keybox") : packed.index("</Keybox>") + len("</Keybox>")
        ]
        self.write(
            self.live,
            '<AndroidAttestation><NumberOfKeyboxes>2</NumberOfKeyboxes>'
            + box
            + box
            + "</AndroidAttestation>",
        )
        self.write(self.runtime_omk, b"STALE-RUNTIME")
        result = self.run_seed()
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        self.assertEqual(self.target_omk.read_bytes(), bundled)
        self.assertEqual(self.runtime_omk.read_bytes(), bundled)
        self.assertIn("WARN post-fs-data: live OMK derivation failed", self.seed_log())

    def test_seed_falls_back_to_bundled_when_helper_unavailable_and_runtime_absent(self):
        bundled = (CARRIER / "keybox-omk.xml").read_bytes()
        self.write(self.live, (CARRIER / "keybox.xml").read_bytes())
        result = self.run_seed({"XUDC_BIN": "/nonexistent/xudc"})
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        self.assertEqual(self.target_omk.read_bytes(), bundled)
        self.assertEqual(self.runtime_omk.read_bytes(), bundled)
        self.assertIn("helper=missing", self.seed_log())


class RollbackTests(ShellHarness):
    def test_select_keybox_from_pool_rolls_back_live_and_omk_on_mirror_failure(self):
        old = b"<AndroidAttestation>old</AndroidAttestation>"
        candidate = b"<AndroidAttestation>new</AndroidAttestation>"
        self.write(self.live, old)
        self.write(self.module / "keybox.xml", candidate)
        self.write(self.root / "candidate.xml", candidate)
        self.write(
            self.runtime / ".keybox_feed.installed", sha256_file(self.live) + "\n"
        )
        old_stamp = "%s 100 google_rkp primary pool %s 0\n" % (
            sha256_file(self.live),
            sha256_file(self.module / "keybox.xml"),
        )
        self.write(
            self.runtime / ".keybox_selected",
            old_stamp,
        )
        self.write(self.root / "mirror-fail-once", b"1")
        code = (
            'RUNTIME="$FIXTURE/runtime"\n'
            'MODPATH="$FIXTURE/module"\n'
            "export RUNTIME MODPATH FIXTURE\n"
            'log_line() { printf \'%s\\n\' "$*" >> "$FIXTURE/log"; }\n'
            '. "$MODPATH/keybox-feed.sh"\n'
            "keybox_lock() { return 0; }\n"
            "feed_recover() { return 0; }\n"
            "_ta_enhanced_bin() { printf '%s\\n' /bin/true; }\n"
            "_xec_box_verdict() { return 1; }\n"
            "_xec_pick_box() { cp \"$FIXTURE/candidate.xml\" \"$2\" || return 1; "
            "printf '50 google_rkp 999 primary 1\\n'; }\n"
            "_mirror_keybox_unlocked() {\n"
            '    printf \'MIRROR %s\\n\' "$(cat "$RUNTIME/keybox.xml")" >> "$FIXTURE/mirror-calls"\n'
            '    if [ -f "$FIXTURE/mirror-fail-once" ] && '
            '[ "$(cat "$RUNTIME/keybox.xml")" = "$(cat "$FIXTURE/candidate.xml")" ]; then\n'
            '        rm -f "$FIXTURE/mirror-fail-once"\n'
            "        return 1\n"
            "    fi\n"
            '    cp "$RUNTIME/keybox.xml" "$FIXTURE/target-keybox.xml"\n'
            "    return 0\n"
            "}\n"
            "select_keybox_from_pool; echo select_rc=$?\n"
        )
        result = self.run_script(code)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("select_rc=1", result.stdout)
        self.assertEqual(self.live.read_bytes(), old)
        self.assertEqual(
            (self.runtime / ".keybox_feed.installed").read_text().strip(),
            sha256_file(self.live),
        )
        # The selection stamp is restored to the pre-transaction value (the old
        # live box), not left pointing at the rolled-back candidate.
        self.assertEqual((self.runtime / ".keybox_selected").read_text(), old_stamp)
        self.assertEqual((self.root / "target-keybox.xml").read_bytes(), old)
        calls = (self.root / "mirror-calls").read_text().splitlines()
        self.assertEqual(len(calls), 2)
        self.assertEqual(calls[0].strip(), "MIRROR " + candidate.decode())
        self.assertEqual(calls[1].strip(), "MIRROR " + old.decode())

    def test_install_last_box_rolls_back_live_on_mirror_failure(self):
        packed = (CARRIER / "keybox.xml").read_text(encoding="utf-8")
        box = packed[
            packed.index("<Keybox") : packed.index("</Keybox>") + len("</Keybox>")
        ]
        multi = (
            '<AndroidAttestation><NumberOfKeyboxes>2</NumberOfKeyboxes>'
            + "\n"
            + box
            + "\n"
            + box
            + "\n"
            + "</AndroidAttestation>"
        )
        self.write(self.live, multi)
        self.write(self.module / "keybox.xml", multi)
        code = (
            'RUNTIME="$FIXTURE/runtime"\n'
            'MODPATH="$FIXTURE/module"\n'
            "export RUNTIME MODPATH FIXTURE\n"
            'log_line() { printf \'%s\\n\' "$*" >> "$FIXTURE/log"; }\n'
            '. "$MODPATH/keybox-feed.sh"\n'
            "keybox_lock() { return 0; }\n"
            "feed_recover() { return 0; }\n"
            "_mirror_keybox_unlocked() {\n"
            '    n=$(grep -c \'<Keybox\' "$RUNTIME/keybox.xml" 2>/dev/null)\n'
            '    printf \'MIRROR boxes=%s\\n\' "$n" >> "$FIXTURE/mirror-calls"\n'
            '    [ "$n" -lt 2 ] && return 1\n'
            '    cp "$RUNTIME/keybox.xml" "$FIXTURE/target-keybox.xml"\n'
            "    return 0\n"
            "}\n"
            "install_last_box_from_pool; echo install_rc=$?\n"
        )
        result = self.run_script(code)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("install_rc=1", result.stdout)
        self.assertEqual(self.live.read_text(encoding="utf-8"), multi)
        self.assertEqual(
            (self.root / "target-keybox.xml").read_text(encoding="utf-8"), multi
        )
        calls = (self.root / "mirror-calls").read_text().splitlines()
        self.assertEqual(calls, ["MIRROR boxes=1", "MIRROR boxes=2"])


class FreshnessGateTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.mod = load_freshness_gate()
        cls.now = datetime.datetime.now(datetime.timezone.utc)
        cls.denylist = cls.mod.load_denylist()

    def test_bundled_omk_passes_omk_gate_and_carrier_pool_fails_it(self):
        errors, warnings, notes = self.mod.check_document(
            self.mod.OMK,
            self.now,
            self.denylist,
            1.0,
            3.0,
            False,
            omk=True,
        )
        self.assertEqual(errors, [], "\n".join(errors))
        self.assertTrue(any("alg=ecdsa" in note for note in notes), notes)

        errors, _, _ = self.mod.check_document(
            self.mod.BUILTIN,
            self.now,
            self.denylist,
            1.0,
            3.0,
            True,
            omk=True,
        )
        text = "\n".join(errors)
        self.assertIn("OMK copy must carry exactly one EC <Key>", text)
        self.assertIn("not EC-only", text)
        self.assertIn("must be SEC1 EC PRIVATE KEY", text)

    def test_omk_without_curve_parameters_is_rejected(self):
        omk_text = (CARRIER / "keybox-omk.xml").read_text(encoding="utf-8")
        match = re.search(
            r"-----BEGIN EC PRIVATE KEY-----(.*?)-----END EC PRIVATE KEY-----",
            omk_text,
            re.S,
        )
        self.assertIsNotNone(match)
        der = base64.b64decode("".join(match.group(1).split()))
        tag, body, end = self.mod.der_tlv(der, 0)
        self.assertEqual((tag, end), (0x30, len(der)))
        marker = bytes.fromhex("a00a06082a8648ce3d030107")
        index = body.find(marker)
        self.assertGreaterEqual(index, 0)
        stripped = body[:index] + body[index + len(marker) :]

        def tlv(tag_byte, payload):
            length = len(payload)
            if length < 0x80:
                header = bytes([length])
            else:
                octets = length.to_bytes((length.bit_length() + 7) // 8, "big")
                header = bytes([0x80 | len(octets)]) + octets
            return bytes([tag_byte]) + header + payload

        stripped_der = tlv(0x30, stripped)
        encoded = base64.b64encode(stripped_der).decode()
        lines = "\n".join(encoded[i : i + 64] for i in range(0, len(encoded), 64))
        replacement = (
            "-----BEGIN EC PRIVATE KEY-----\n"
            + lines
            + "\n-----END EC PRIVATE KEY-----"
        )
        modified = omk_text[: match.start()] + replacement + omk_text[match.end() :]
        with tempfile.TemporaryDirectory(prefix="keybox-omk-gate-") as tmp:
            path = Path(tmp) / "keybox-omk.xml"
            path.write_text(modified, encoding="utf-8", newline="\n")
            errors, _, _ = self.mod.check_document(
                path,
                self.now,
                self.denylist,
                1.0,
                3.0,
                False,
                omk=True,
            )
        self.assertTrue(
            any("[0] named-curve parameters" in error for error in errors),
            "\n".join(errors),
        )

    def test_mixed_roots_are_checked_per_key_not_last_wins(self):
        # Was the U7/M11 failure: an EC key under AOSP followed by an RSA key
        # under Google was judged by the last key's root only.
        with mock.patch.object(self.mod, "root_kind", side_effect=["aosp_ec", "google"]):
            errors, _, _ = self.mod.check_document(
                self.mod.BUILTIN,
                self.now,
                self.denylist,
                1.0,
                3.0,
                True,
            )
        text = "\n".join(errors)
        self.assertIn("box[0].key[0] root is aosp_ec", text)
        self.assertIn("mixes trust roots across keys", text)

        facts = self.mod.Box(0)
        facts.days = 100
        facts.root = "google"
        facts.roots = ["google", "aosp_ec"]
        facts.algorithm = {"ecdsa"}
        facts.valid_now = True
        self.assertFalse(facts.usable(1.0))

    def test_release_gate_cli_includes_omk_copy(self):
        result = subprocess.run(
            [sys.executable, str(ROOT / "scripts/check_keybox_freshness.py")],
            capture_output=True,
            text=True,
            timeout=180,
        )
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("keybox-omk.xml [OMK copy]", result.stdout)


if __name__ == "__main__":
    unittest.main(verbosity=2)
