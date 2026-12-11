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
        self.enterContext(patch.object(publisher, "latest_release", return_value=self.release))
        self.enterContext(patch.object(publisher, "ol_token", return_value="test-token"))
        self.download = self.enterContext(
            patch.object(publisher, "asset_stream", side_effect=lambda asset: io.BytesIO(self.blob))
        )
        self.remote = self.enterContext(
            patch.object(publisher, "http", side_effect=lambda *args, **kwargs: io.BytesIO(self.blob))
        )
        if hasattr(publisher, "ol_stat"):
            self.enterContext(
                patch.object(publisher, "ol_stat", return_value={"code": 200, "data": {"size": len(self.blob)}})
            )
        self.upload = self.enterContext(patch.object(publisher.urllib.request, "urlopen"))
        self.upload.side_effect = lambda *args, **kwargs: self.response(200)

    @staticmethod
    def response(code):
        response = io.BytesIO(json.dumps({"code": code}).encode())
        response.status = 200
        return response

    def uploaded_paths(self):
        return [call.args[0].get_header("File-path") for call in self.upload.call_args_list]

    def test_same_size_corrupt_cache_is_replaced(self):
        self.local.write_bytes(self.bad_blob)
        self.assertEqual(publisher.step_apk(), self.name)
        self.download.assert_called_once_with(self.asset)
        self.assertEqual(self.local.read_bytes(), self.blob)
        self.assertEqual(self.upload.call_args_list[0].args[0].data, self.blob)
        self.assertEqual(self.uploaded_paths(), ["/apk/" + self.name, "/apk/version.json"])
        manifest = json.loads(self.upload.call_args_list[1].args[0].data)
        self.assertEqual((manifest["versionCode"], manifest["apkName"]), (31461, self.name))

    def test_same_size_wrong_download_never_reaches_upload(self):
        self.download.side_effect = lambda asset: io.BytesIO(self.bad_blob)
        with self.assertRaisesRegex(SystemExit, "SHA-256"):
            publisher.step_apk()
        self.upload.assert_not_called()
        self.assertEqual(list(self.local.parent.iterdir()), [])

    def test_missing_digest_never_reaches_upload(self):
        del self.asset["digest"]
        with self.assertRaisesRegex(SystemExit, "SHA-256"):
            publisher.step_apk()
        self.download.assert_not_called()
        self.upload.assert_not_called()

    def test_apk_upload_application_error_blocks_manifest(self):
        self.upload.side_effect = [self.response(500), self.response(200)]
        with self.assertRaisesRegex(SystemExit, "code 500"):
            publisher.step_apk()
        self.assertEqual(self.uploaded_paths(), ["/apk/" + self.name])

    def test_manifest_upload_application_error_is_reported(self):
        self.upload.side_effect = [self.response(200), self.response(500)]
        with self.assertRaisesRegex(SystemExit, "code 500"):
            publisher.step_apk()
        self.assertEqual(self.uploaded_paths(), ["/apk/" + self.name, "/apk/version.json"])

    def test_both_entrypoints_reject_same_size_wrong_mirror(self):
        self.remote.side_effect = lambda *args, **kwargs: io.BytesIO(self.bad_blob)
        for publish, uploaded in (
            (publisher.step_apk, ["/apk/" + self.name]),
            (write_version_json.main, []),
        ):
            with self.subTest(publish=publish.__name__):
                self.upload.reset_mock()
                with self.assertRaisesRegex(SystemExit, "SHA-256"):
                    publish()
                self.assertEqual(self.uploaded_paths(), uploaded)

    def test_manifest_only_success_leaves_apk_untouched(self):
        write_version_json.main()
        self.download.assert_not_called()
        self.assertEqual(self.uploaded_paths(), ["/apk/version.json"])
