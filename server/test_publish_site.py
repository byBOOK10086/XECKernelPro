# SPDX-License-Identifier: AGPL-3.0-or-later
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import publish_site as publisher
import write_version_json


class ReleasePublisherTests(unittest.TestCase):
    def setUp(self):
        self.blob = b"reference"
        self.bad_blob = b"different"
        self.name = "XECKernel_31461-release.apk"
        self.asset = {
            "name": self.name,
            "size": len(self.blob),
            "digest": "sha256:" + hashlib.sha256(self.blob).hexdigest(),
        }
        self.release = {"tag_name": "v31461", "assets": [self.asset]}
        directory = self.enterContext(tempfile.TemporaryDirectory())
        self.local = Path(directory) / self.name
        self.enterContext(patch.object(publisher, "APK_DIR", self.local.parent))
        self.enterContext(patch.object(publisher, "OPENLIST", "https://openlist.example"))
        self.enterContext(patch.object(publisher, "latest_release", return_value=self.release))
        self.enterContext(patch.object(publisher, "ol_token", return_value="test-token"))
        self.download = self.enterContext(
            patch.object(publisher, "asset_stream", side_effect=lambda asset: io.BytesIO(self.blob))
        )
        self.mirror_blob = self.blob
        self.upload_codes = iter(())
        self.open = self.enterContext(patch.object(publisher.urllib.request, "build_opener")).return_value.open
        self.open.side_effect = self.request

    def request(self, request, *, timeout):
        if (request.get_method(), request.full_url) == ("PUT", publisher.OPENLIST + "/api/fs/put"):
            return self.response(next(self.upload_codes, 200))
        if (request.get_method(), request.full_url) == ("GET", publisher.OPENLIST + "/d/apk/" + self.name):
            return io.BytesIO(self.mirror_blob)
        self.fail(f"Unexpected request: {request.get_method()} {request.full_url}")

    @staticmethod
    def response(code):
        response = io.BytesIO(json.dumps({"code": code}).encode())
        response.status = 200
        return response

    def uploads(self):
        return [call.args[0] for call in self.open.call_args_list if call.args[0].get_method() == "PUT"]

    def uploaded_paths(self):
        return [request.get_header("File-path") for request in self.uploads()]

    def test_same_size_corrupt_cache_is_replaced(self):
        self.local.write_bytes(self.bad_blob)
        self.assertEqual(publisher.step_apk(), self.name)
        self.download.assert_called_once_with(self.asset)
        self.assertEqual(self.local.read_bytes(), self.blob)
        self.assertEqual(self.uploads()[0].data, self.blob)
        self.assertEqual(self.uploaded_paths(), ["/apk/" + self.name, "/apk/version.json"])
        manifest = json.loads(self.uploads()[1].data)
        self.assertEqual((manifest["versionCode"], manifest["apkName"]), (31461, self.name))

    def test_same_size_wrong_download_never_reaches_upload(self):
        self.download.side_effect = lambda asset: io.BytesIO(self.bad_blob)
        with self.assertRaisesRegex(SystemExit, "SHA-256"):
            publisher.step_apk()
        self.open.assert_not_called()
        self.assertEqual(list(self.local.parent.iterdir()), [])

    def test_missing_digest_never_reaches_upload(self):
        del self.asset["digest"]
        with self.assertRaisesRegex(SystemExit, "SHA-256"):
            publisher.step_apk()
        self.download.assert_not_called()
        self.open.assert_not_called()

    def test_apk_upload_application_error_blocks_manifest(self):
        self.upload_codes = iter([500, 200])
        with self.assertRaisesRegex(SystemExit, "code 500"):
            publisher.step_apk()
        self.assertEqual(self.uploaded_paths(), ["/apk/" + self.name])

    def test_manifest_upload_application_error_is_reported(self):
        self.upload_codes = iter([200, 500])
        with self.assertRaisesRegex(SystemExit, "code 500"):
            publisher.step_apk()
        self.assertEqual(self.uploaded_paths(), ["/apk/" + self.name, "/apk/version.json"])

    def test_both_entrypoints_reject_same_size_wrong_mirror(self):
        self.mirror_blob = self.bad_blob
        for publish, uploaded in (
            (publisher.step_apk, ["/apk/" + self.name]),
            (write_version_json.main, []),
        ):
            with self.subTest(publish=publish.__name__):
                self.open.reset_mock()
                with self.assertRaisesRegex(SystemExit, "SHA-256"):
                    publish()
                self.assertEqual(self.uploaded_paths(), uploaded)

    def test_manifest_only_success_leaves_apk_untouched(self):
        write_version_json.main()
        self.download.assert_not_called()
        self.assertEqual(self.uploaded_paths(), ["/apk/version.json"])
