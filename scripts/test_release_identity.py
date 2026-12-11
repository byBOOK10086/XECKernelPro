import pathlib
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from check_version_monotonic import check_release, release_versions, tagged_version_codes, validate_apk


class ReleaseIdentityTest(unittest.TestCase):
    def test_semver_release_uses_apk_version(self):
        pages = [[], [{'tag_name': 'v2.1.0-rc.1', 'assets': [{'name': 'XECKernel_31461-release.apk'}]}]]
        self.assertEqual(release_versions(pages, 'v2.1.0'), {31461: 'v2.1.0-rc.1'})

    def test_existing_draft_tag_is_rejected(self):
        pages = [[{'tag_name': 'v2.1.0', 'draft': True, 'assets': []}]]
        with self.assertRaisesRegex(ValueError, 'release already exists'):
            release_versions(pages, 'v2.1.0')

    def test_other_drafts_do_not_reserve_public_version_codes(self):
        pages = [[{'tag_name': 'v2.1.0-rc.1', 'draft': True,
                   'assets': [{'name': 'XECKernel_31462-release.apk'}]}]]
        self.assertEqual(release_versions(pages, 'v2.1.0'), {})

    def test_manifest_and_filename_match(self):
        validate_apk('XECKernel_31462-release.apk', "package: name='com.xecpro.kernel' versionCode='31462'", 31462)

    def test_manifest_identity_and_debug_flag_are_enforced(self):
        for identity in (
            "package: name='com.xecpro.kernel' versionCode='31461'",
            "package: name='com.example.other' versionCode='31462'",
            "package: name='com.xecpro.kernel' versionCode='31462'\napplication-debuggable\n",
        ):
            with self.subTest(identity=identity), self.assertRaises(ValueError):
                validate_apk('XECKernel_31462-release.apk', identity, 31462)

    def test_filename_mismatch_is_rejected(self):
        with self.assertRaisesRegex(ValueError, 'filename'):
            validate_apk('XECKernel_31461-release.apk', "package: name='com.xecpro.kernel' versionCode='31462'", 31462)

    @patch('check_version_monotonic._git')
    def test_checkout_mismatch_blocks_release(self, git):
        git.return_value = 'wrong\n'
        with self.assertRaisesRegex(ValueError, 'checkout differs'):
            check_release(pathlib.Path('.'), 31462, 'v2.1.0', 'expected', '', '', '')

    @patch('check_version_monotonic._git')
    def test_existing_remote_tag_blocks_release(self, git):
        with tempfile.TemporaryDirectory() as path:
            root = pathlib.Path(path)
            version = 'versionCode=31462\n'
            (root / 'version.properties').write_text(version, encoding='utf-8')
            git.side_effect = ['expected\n', version, '', 'old-sha\trefs/tags/v2.1.0\n']
            with self.assertRaisesRegex(ValueError, 'remote tag already exists'):
                check_release(root, 31462, 'v2.1.0', 'expected', '', '', '')

    @patch('check_version_monotonic._git')
    def test_git_failure_is_reported(self, git):
        git.side_effect = subprocess.CalledProcessError(128, ['git', 'tag'])
        codes, error = tagged_version_codes(pathlib.Path('.'))
        self.assertEqual(codes, {})
        self.assertIsNotNone(error)
