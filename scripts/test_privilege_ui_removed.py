"""Keep the privilege console and the manual home-screen triggers out of the UI."""
import json
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / 'manager/app/src/main/java'
RES = ROOT / 'manager/app/src/main/res'
PRIVILEGE_SCREEN = JAVA / 'me/weishu/kernelsu/ui/screen/privilege/PrivilegeScreen.kt'
REMOVED_KEYS = {
    'home_jailbreak', 'home_jailbreak_entry_summary', 'jailbreak_timeout',
    'jailbreak_resume_started', 'theme_editor_block_home_privilege',
}
REMOVED_PREFIXES = ('privilege_', 'bl_', 'permanent_', 'home_hero_jailbreak_')


def iter_java():
    for path in JAVA.rglob('*.kt'):
        yield path, path.read_text(encoding='utf-8', errors='replace')


class PrivilegeUiRemovedTests(unittest.TestCase):
    def test_privilege_screen_file_is_gone(self):
        self.assertFalse(PRIVILEGE_SCREEN.exists())

    def test_no_privilege_screen_or_route_references(self):
        banned = (
            'PrivilegeScreen',
            'Route.Privilege',
            'onOpenPrivilege',
            'onPrivilegeUpdate',
            'InstallMethod.PrivilegeUpdate',
            'R.string.privilege_',
            'onJailbreak',
            'XcBlocks.HOME_PRIVILEGE',
        )
        hits = []
        for path, text in iter_java():
            for needle in banned:
                if needle in text:
                    hits.append('%s: %s' % (path.relative_to(ROOT).as_posix(), needle))
        self.assertEqual([], hits)

    def test_no_manual_replay_in_screens(self):
        # Boot receivers and the user's automatic-recovery preference are separate.
        screens = JAVA / 'me/weishu/kernelsu/ui/screen'
        for path in screens.rglob('*.kt'):
            source = path.read_text(encoding='utf-8')
            for target in ('XecMagicaService', 'AutoReplayService', 'GhostLockRunner'):
                self.assertFalse(target in source, f'{path.name}: {target}')

    def assert_no_removed_keys(self, path, keys):
        removed = [k for k in keys if k in REMOVED_KEYS or k.startswith(REMOVED_PREFIXES)]
        self.assertEqual([], removed, str(path.relative_to(ROOT)))

    def test_no_privilege_console_strings(self):
        for path in RES.glob('values*/*.xml'):
            strings = ET.parse(path).getroot().findall('string')
            self.assert_no_removed_keys(path, (node.attrib['name'] for node in strings))

    def test_no_removed_theme_entries(self):
        catalog = RES.parent / 'assets/theme-text-keys.json'
        self.assert_no_removed_keys(catalog, json.loads(catalog.read_text(encoding='utf-8')))
        keep = RES / 'raw/theme_text_keep.xml'
        refs = ET.parse(keep).getroot().attrib['{http://schemas.android.com/tools}keep']
        self.assert_no_removed_keys(keep, (ref.split('/')[-1] for ref in refs.split(',')))

    def test_install_method_has_no_privilege_update(self):
        source = (JAVA / 'me/weishu/kernelsu/ui/screen/install/InstallUtils.kt').read_text(encoding='utf-8')
        self.assertNotIn('PrivilegeUpdate', source)

    def test_settings_actions_do_not_open_privilege(self):
        source = (JAVA / 'me/weishu/kernelsu/ui/screen/settings/SettingsUiState.kt').read_text(encoding='utf-8')
        self.assertNotIn('onOpenPrivilege', source)


if __name__ == '__main__':
    unittest.main(verbosity=2)
