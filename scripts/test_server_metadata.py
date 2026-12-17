#!/usr/bin/env python3
"""Host tests for the release metadata written to /apk/version.json (audit M-4).

No network, no OpenList credentials: only the pure payload-validation helpers
and source-level wiring are checked.
"""
from __future__ import annotations

import pathlib
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "server"))

import publish_site  # noqa: E402


class VersionJsonSha256Tests(unittest.TestCase):
    def test_payload_helper_accepts_lowercase_sha256(self):
        digest = "a" * 64
        payload = {"versionCode": 31468, "size": 123, "sha256": digest}
        self.assertEqual(publish_site.version_json_sha256(payload), digest)

    def test_payload_helper_rejects_missing_or_bad_digest(self):
        for payload in (
            {"versionCode": 1, "size": 1},
            {"versionCode": 1, "size": 1, "sha256": "A" * 64},
            {"versionCode": 1, "size": 1, "sha256": "abc"},
            {"versionCode": 1, "size": 0, "sha256": "a" * 64},
            {"versionCode": 1, "sha256": "a" * 64},
        ):
            with self.subTest(payload=payload), self.assertRaises(SystemExit):
                publish_site.version_json_sha256(payload)

    def test_publish_version_json_writes_sha256_and_validates(self):
        source = (ROOT / "server/publish_site.py").read_text(encoding="utf-8")
        start = source.index("def publish_version_json(")
        end = source.index("def apk_asset(", start)
        body = source[start:end]
        self.assertIn('"sha256": digest', body)
        self.assertIn("digest = release_sha256(asset)", body)
        self.assertIn("version_json_sha256(payload)", body)
        # The sha256 must be the release asset digest, not recomputed differently.
        self.assertLess(body.index("release_sha256(asset)"), body.index('"sha256": digest'))

    def test_write_version_json_checks_digest_after_publish(self):
        source = (ROOT / "server/write_version_json.py").read_text(encoding="utf-8")
        self.assertIn('payload.get("sha256")', source)
        self.assertIn("ps.release_sha256(asset)", source)
        self.assertIn('raise SystemExit("version.json sha256 does not match', source)

    def test_verify_step_checks_live_version_json_digest(self):
        source = (ROOT / "server/publish_site.py").read_text(encoding="utf-8")
        start = source.index("def step_verify():")
        body = source[start:source.index("def main():", start)]
        self.assertIn("version.json", body)
        self.assertIn('meta.get("sha256") != digest', body)


if __name__ == "__main__":
    unittest.main(verbosity=2)
