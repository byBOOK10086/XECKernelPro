"""Carrier regressions using synthetic files, no network or hardware keys."""
from pathlib import Path
import json
import os
import re
import shutil
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
CARRIER = ROOT / 'userspace/ksud/builtin/tricky_store'
TA = ROOT / 'userspace/ksud/builtin/TA_enhanced'
TA_RUST = ROOT / 'third_party/tricky-addon-enhanced/rust/src'
BASH = shutil.which('bash') or 'C:/Program Files/Git/bin/bash.exe'


class CarrierTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix='tee-test-')
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        for name in ['runtime', 'module', 'proc', 'mirror']:
            (self.root / name).mkdir()
        for name in ['keybox-feed.sh', 'engineconf.sh', 'injection-status.sh']:
            self.write(name, (CARRIER / name).read_text(encoding='utf-8'))
        self.write('runtime/keybox.xml', '<AndroidAttestation>old</AndroidAttestation>')
        self.write('module/keybox.xml', '<AndroidAttestation>old</AndroidAttestation>')
        self.write('candidate', '<AndroidAttestation>new</AndroidAttestation>')
        self.report = {'ok': True, 'leaf_days_left': 12, 'keys': [{'keybox_index': 1, 'root_type': 'google_rkp', 'key_match': 'matched', 'ok': True}]}
        self.write('valid.json', json.dumps(self.report, indent=2))
        self.write('validator', '#!/bin/sh\ncat "$FIXTURE/valid.json"\nexit "$VALIDATE_RC"\n')
        (self.root / 'validator').chmod(0o755)

    def write(self, name, value):
        (self.root / name).write_text(value, encoding='utf-8', newline='\n')

    def run_shell(self, code):
        self.write('run.sh', code)
        return subprocess.run([BASH, (self.root / 'run.sh').as_posix()], env=dict(os.environ, FIXTURE=self.root.as_posix(), VALIDATE_RC='0'), capture_output=True, text=True, timeout=30)

    def feed(self, setup='', action='refresh_keybox_if_stale'):
        return self.run_shell(r'''
RUNTIME="$FIXTURE/runtime"
MODPATH="$FIXTURE/module"
export RUNTIME MODPATH
. "$FIXTURE/keybox-feed.sh"
keybox_lock() { return 0; }
log_line() { :; }
_ta_enhanced_bin() { printf '%s\n' "$FIXTURE/validator"; }
_keybox_health_line() { echo '1 2 google_rkp'; }
_mirror_keybox_unlocked() { cp "$RUNTIME/keybox.xml" "$FIXTURE/mirror/keybox.xml"; }
feed_download() { echo "$1" >> "$FIXTURE/requests"; cp "$FIXTURE/candidate" "$2"; }
XEC_KEYBOX_FEEDS='https://first.invalid/feed https://second.invalid/feed'
unset XEC_KEYBOX_HTTP_HOSTS XEC_KEYBOX_FEED
''' + setup + '\n' + action + '\n')

    def status(self):
        return (self.root / 'runtime/.keybox-feed.status').read_text().strip().split(' ', 1)[1]

    def url_allowed(self, url, hosts=''):
        """Run the real `_xec_url_allowed` parser against one URL/host list."""
        script = (
            '. "$FIXTURE/keybox-feed.sh"\n'
            'if _xec_url_allowed "$1"; then echo allow; else echo deny; fi\n'
        )
        result = subprocess.run(
            [BASH, '-c', script, 'bash', url],
            env=dict(os.environ, FIXTURE=self.root.as_posix(), XEC_KEYBOX_HTTP_HOSTS=hosts),
            capture_output=True,
            text=True,
            timeout=30,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        return result.stdout.strip()

    def test_http_blocked(self):
        self.assertNotEqual(self.feed("XEC_KEYBOX_FEEDS='http://first.invalid/feed'").returncode, 0)
        # 2026-11-29：换箱源改成"HTTPS 任意 + 明文仅白名单主机"，非白名单的明文源
        # 现在报 blocked-no-allowed-source（旧文案 blocked-no-https-source 已不再出现）。
        self.assertEqual(self.status(), 'blocked-no-allowed-source')
        self.assertFalse((self.root / 'requests').exists())

    def test_engineconf_ships_empty_feed_and_http_hosts(self):
        # R-09 第二版：默认不联网；明文 HTTP 只在用户显式同时配置 feeds 与 hosts
        # 后才可能放行，不能随包默认指向国内镜像。
        result = self.run_shell(r'''
unset XEC_KEYBOX_FEEDS XEC_KEYBOX_FEED XEC_KEYBOX_HTTP_HOSTS
MODPATH="$FIXTURE/module"
. "$MODPATH/engineconf.sh"
printf 'feeds=[%s]\nhosts=[%s]\n' "$XEC_KEYBOX_FEEDS" "$XEC_KEYBOX_HTTP_HOSTS"
''')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('feeds=[]', result.stdout)
        self.assertIn('hosts=[]', result.stdout)

    def test_default_feed_disabled(self):
        result = self.feed("XEC_KEYBOX_FEEDS=''")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.status(), 'blocked-no-allowed-source')
        self.assertFalse((self.root / 'requests').exists())

    def test_default_http_hosts_do_not_allow_http_feed(self):
        result = self.feed("XEC_KEYBOX_FEEDS='http://42.193.123.248:5244/feed'")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.status(), 'blocked-no-allowed-source')
        self.assertFalse((self.root / 'requests').exists())

    def test_explicit_http_opt_in_allows_exact_host_only(self):
        result = self.feed(
            "XEC_KEYBOX_FEEDS='http://42.193.123.248:5244/feed'\n"
            "XEC_KEYBOX_HTTP_HOSTS='42.193.123.248'"
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.status(), 'installed-runtime-unconfirmed')
        self.assertEqual(
            (self.root / 'requests').read_text().splitlines(),
            ['http://42.193.123.248:5244/feed'],
        )

    def test_userinfo_feed_url_blocked_even_with_host_opt_in(self):
        # `_host=${_host%%:*}` 时代这个 URL 会被截成白名单主机从而绕过检查。
        result = self.feed(
            "XEC_KEYBOX_FEEDS='http://42.193.123.248:5244@evil.example/feed'\n"
            "XEC_KEYBOX_HTTP_HOSTS='42.193.123.248'"
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.status(), 'blocked-no-allowed-source')
        self.assertFalse((self.root / 'requests').exists())

    def test_explicit_https_feed_still_allowed(self):
        result = self.feed("XEC_KEYBOX_FEEDS='HTTPS://first.invalid/feed'")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.status(), 'installed-runtime-unconfirmed')

    def test_url_parser_rejects_userinfo_and_malformed_forms(self):
        hosts = '42.193.123.248'
        for url in [
            'http://42.193.123.248:5244@evil.example/feed',
            'http://evil.example@42.193.123.248:5244/feed',
            'http://user:pass@42.193.123.248:5244/feed',
            'HTTP://42.193.123.248:5244@evil.example/feed',
            'http://42.193.123.248%40evil.example/feed',
            'http://42.193.123.248.evil.example/feed',
            'http://42.193.123.248:abc/feed',
            'http://42.193.123.248:/feed',
            'http://42.193.123.248:0/feed',
            'http://42.193.123.248:65536/feed',
            'http://42.193.123.248:5244:80/feed',
            'http://42.193.123.248:5244\\@evil.example/feed',
            ' http://42.193.123.248:5244/feed',
            'http://42.193.123.248:5244/feed ',
            'http://42.193.123.248:5244/feed\t',
            'ftp://42.193.123.248/feed',
            'http:/42.193.123.248/feed',
            '//42.193.123.248/feed',
            'http:///feed',
            'http://',
        ]:
            self.assertEqual(self.url_allowed(url, hosts), 'deny', url)
        for url in [
            'https://user@example.com/feed',
            'HTTPS://user:pass@example.com/feed',
            'https://example.com:bad/feed',
            'https://example.com:/feed',
            'https://example.com:99999/feed',
            'https://example.com:443:80/feed',
            ' https://example.com/feed',
            'ftp://example.com/feed',
            'https://exa mple.com/feed',
            'https://[::1/feed',
        ]:
            self.assertEqual(self.url_allowed(url, ''), 'deny', url)

    def test_url_parser_allows_valid_uppercase_and_whitelisted(self):
        hosts = '42.193.123.248'
        for url in [
            'https://example.com/feed',
            'HTTPS://Example.COM/feed?x=1',
            'http://42.193.123.248:5244/feed',
            'HTTP://42.193.123.248:5244/feed',
            'http://42.193.123.248/feed',
            'http://42.193.123.248:65535/feed',
            'http://42.193.123.248:5244/feed?x=a@b',
            'http://42.193.123.248:5244/feed#frag',
        ]:
            self.assertEqual(self.url_allowed(url, hosts), 'allow', url)
        # Bare whitelist host accepts any valid port; host match is exact and
        # case-insensitive (never a suffix/prefix of the URL authority).
        self.assertEqual(
            self.url_allowed('http://mirror.example.com:8080/feed', 'Mirror.Example.COM'),
            'allow',
        )
        self.assertEqual(
            self.url_allowed('HTTP://MIRROR.EXAMPLE.COM/feed', 'mirror.example.com'),
            'allow',
        )
        self.assertEqual(
            self.url_allowed('http://mirror.example.com.evil.example/feed', 'mirror.example.com'),
            'deny',
        )
        # host:port whitelist entry pins the port.
        self.assertEqual(
            self.url_allowed('http://mirror.example.com:8080/feed', 'mirror.example.com:8080'),
            'allow',
        )
        self.assertEqual(
            self.url_allowed('http://mirror.example.com:8081/feed', 'mirror.example.com:8080'),
            'deny',
        )
        self.assertEqual(
            self.url_allowed('http://mirror.example.com/feed', 'mirror.example.com:8080'),
            'deny',
        )
        # no HTTP host configured -> HTTP denied, HTTPS still syntactically allowed.
        self.assertEqual(self.url_allowed('http://42.193.123.248:5244/feed', ''), 'deny')
        self.assertEqual(self.url_allowed('https://example.com/feed', ''), 'allow')
        self.assertEqual(self.url_allowed('http://[::1]:8080/feed', '[::1]:8080'), 'allow')

    def test_custom_survives_failed_health(self):
        self.write('runtime/keybox.xml', 'user-file')
        self.assertEqual(self.feed('_keybox_health_line() { return 1; }').returncode, 0)
        self.assertEqual(self.status(), 'custom-preserved')
        self.assertEqual((self.root / 'runtime/keybox.xml').read_text(), 'user-file')

    def test_missing_validator(self):
        self.assertNotEqual(self.feed('_ta_enhanced_bin() { return 1; }').returncode, 0)
        self.assertEqual(self.status(), 'validator-unavailable')

    def test_validation_failure_cannot_be_overridden_by_json(self):
        self.assertNotEqual(self.feed('export VALIDATE_RC=1').returncode, 0)
        self.assertEqual(self.status(), 'no-usable-candidate')
        self.assertIn('old', (self.root / 'runtime/keybox.xml').read_text())

    def test_invalid_or_missing_private_key_rejected(self):
        for field, value in [('ok', False), ('key_match', 'skipped'), ('root_type', 'unknown'), ('keybox_index', 2)]:
            report = json.loads(json.dumps(self.report))
            report['keys'][0][field] = value
            self.write('valid.json', json.dumps(report, indent=2))
            (self.root / 'runtime/.keybox_feed.stamp').unlink(missing_ok=True)
            self.assertNotEqual(self.feed().returncode, 0, field)
            self.assertIn('old', (self.root / 'runtime/keybox.xml').read_text())

    def test_identical_primary_tries_backup(self):
        result = self.feed(r'''
feed_download() {
    echo "$1" >> "$FIXTURE/requests"
    case "$1" in *first*) cp "$RUNTIME/keybox.xml" "$2" ;; *) cp "$FIXTURE/candidate" "$2" ;; esac
}
''')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len((self.root / 'requests').read_text().splitlines()), 2)
        self.assertEqual(self.status(), 'installed-runtime-unconfirmed')
        self.assertIn('new', (self.root / 'mirror/keybox.xml').read_text())

    def test_invalid_primary_tries_backup(self):
        self.write('validator', '#!/bin/sh\ncase "$(cat "$3")" in *invalid*) exit 1;; esac\ncat "$FIXTURE/valid.json"\n')
        result = self.feed(r'''
feed_download() {
    case "$1" in *first*) echo '<AndroidAttestation>invalid</AndroidAttestation>' > "$2" ;; *) cp "$FIXTURE/candidate" "$2" ;; esac
}
''')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.status(), 'installed-runtime-unconfirmed')

    def test_mirror_failure_restores_old_file(self):
        result = self.feed(r'''
_mirror_keybox_unlocked() {
    grep -q new "$RUNTIME/keybox.xml" && return 1
    cp "$RUNTIME/keybox.xml" "$FIXTURE/mirror/keybox.xml"
}
''')
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.status(), 'files-restored-runtime-unconfirmed')
        self.assertIn('old', (self.root / 'runtime/keybox.xml').read_text())
        self.assertIn('old', (self.root / 'mirror/keybox.xml').read_text())

    def test_interrupted_transaction_recovered(self):
        result = self.feed(r'''
cp "$RUNTIME/keybox.xml" "$RUNTIME/.keybox-feed.backup"
cp "$FIXTURE/candidate" "$RUNTIME/keybox.xml"
feed_sha "$RUNTIME/keybox.xml" > "$RUNTIME/.keybox-feed.pending"
''', 'mirror_keybox')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('old', (self.root / 'runtime/keybox.xml').read_text())

    def test_concurrent_edit_preserved(self):
        result = self.feed('feed_download() { echo user-file > "$RUNTIME/keybox.xml"; cp "$FIXTURE/candidate" "$2"; }')
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.status(), 'concurrent-edit-preserved')

    def test_lock_denial_does_not_write(self):
        self.assertNotEqual(self.feed('keybox_lock() { return 1; }').returncode, 0)
        self.assertFalse((self.root / 'requests').exists())

    def test_real_flock_exclusion(self):
        if self.run_shell('command -v flock').returncode: self.skipTest('native flock unavailable')
        result = self.run_shell(r'''
RUNTIME="$FIXTURE/runtime"
. "$FIXTURE/keybox-feed.sh"
( keybox_lock || exit 1; ( keybox_lock && exit 1; exit 0 ) )
''')
        self.assertEqual(result.returncode, 0, result.stderr)

    def probe(self, maps=None, state='42 payload.so', pids='42'):
        (self.root / 'proc/42').mkdir(exist_ok=True)
        if maps is not None: self.write('proc/42/maps', maps)
        self.write('state', state)
        return self.run_shell(r'''
export STATE="$FIXTURE/state" PROC_ROOT="$FIXTURE/proc"
pidof() { echo 'PIDS'; }
export -f pidof
bash "$FIXTURE/injection-status.sh"
'''.replace('PIDS', pids)).returncode

    def test_unreadable_maps_unknown(self):
        self.assertEqual(self.probe(), 2)

    def test_payload_scoped_to_current_pid(self):
        self.assertEqual(self.probe('mapping payload.so'), 0)
        self.assertEqual(self.probe('mapping payload.so', state='43 payload.so'), 1)

    def test_empty_maps_unknown(self):
        self.assertEqual(self.probe(''), 2)

    def test_absent_payload_or_keystore(self):
        self.assertEqual(self.probe('normal maps'), 1)
        self.assertEqual(self.probe('normal maps', pids=''), 1)


class BaselinePolicyTests(unittest.TestCase):
    """M-1 product decision: manager is NOT injected (real TEE self-check),
    and the removed built-in verifier APK must not be advertised or targeted."""

    def test_baseline_has_no_removed_builtin_verifier(self):
        baseline = (CARRIER / 'target.baseline.txt').read_text(encoding='utf-8')
        active = [
            line.strip()
            for line in baseline.splitlines()
            if line.strip() and not line.lstrip().startswith('#')
        ]
        self.assertNotIn('wu.keyChain.test', active)
        self.assertNotIn('wu.keyChain.test!', active)
        self.assertNotIn('wu.keyChain.test?', active)
        # The comment must no longer claim a bundled XEC verifier APK exists.
        self.assertNotIn('XEC 管理器内置的验机工具', baseline)
        self.assertNotIn('keychain-check', baseline)

    def test_manager_is_not_in_baseline(self):
        baseline = (CARRIER / 'target.baseline.txt').read_text(encoding='utf-8')
        active = [
            line.strip()
            for line in baseline.splitlines()
            if line.strip() and not line.lstrip().startswith('#')
        ]
        self.assertNotIn('com.xecpro.kernel', active)

    def test_more_exclude_does_not_exclude_manager(self):
        path = ROOT / 'userspace/ksud/builtin/TA_enhanced/more-exclude.json'
        data = json.loads(path.read_text(encoding='utf-8'))
        pkgs = set()

        def walk(node):
            if isinstance(node, dict):
                value = node.get('package-name')
                if isinstance(value, str):
                    pkgs.add(value)
                for v in node.values():
                    walk(v)
            elif isinstance(node, list):
                for v in node:
                    walk(v)

        walk(data)
        self.assertNotIn('com.xecpro.kernel', pkgs)
        # Other root managers may stay as suggestions; the file must stay valid.
        self.assertIn('com.topjohnwu.magisk', pkgs)


class TaKeyboxDefaultOffTests(unittest.TestCase):
    """S-4: the TA daemon keybox fetch is opt-in and re-checks the runtime
    gate/user-managed marker; service.sh/NOTICE must describe that contract."""

    def test_keybox_config_defaults_to_disabled(self):
        config = (TA_RUST / 'config/mod.rs').read_text(encoding='utf-8')
        block = re.search(r'impl Default for KeyboxConfig \{(.*?)\n\}', config, re.S)
        self.assertIsNotNone(block)
        self.assertRegex(block.group(1), r'enabled:\s*false\b')
        self.assertNotRegex(block.group(1), r'enabled:\s*true\b')
        self.assertIn('opt-in', config)
        self.assertIn('keybox::fetch()', config)

    def test_fetch_rechecks_user_managed_and_boot_gate_before_network(self):
        source = (TA_RUST / 'keybox/mod.rs').read_text(encoding='utf-8')
        self.assertIn('/data/adb/tricky_store/.keybox-user-managed', source)
        self.assertIn('/data/adb/ksu/.boot_gate', source)
        self.assertIn('/proc/sys/kernel/random/boot_id', source)
        self.assertIn('pub fn keybox_fetch_allowed(', source)
        self.assertIn('unlocked=', source)
        self.assertIn('boot_id=', source)
        policy = source[source.index('pub fn fetch_policy_check()'):]
        self.assertIn('keybox_fetch_allowed(', policy)
        fetch = source[source.index('pub fn fetch(config: &Config)'):]
        guard = fetch.index('fetch_policy_check()?;')
        self.assertLess(guard, fetch.index('sources::fetch_'))
        self.assertLess(guard, fetch.index('install_data('))
        # The daemon task pre-checks before its network probe too.
        tasks = (TA_RUST / 'daemon/tasks.rs').read_text(encoding='utf-8')
        keybox_task = tasks[tasks.index('impl DaemonTask for KeyboxTask'):]
        self.assertLess(
            keybox_task.index('fetch_policy_check'), keybox_task.index('wait_for_network(7)')
        )

    def test_keybox_sources_are_https_only(self):
        sources = (TA_RUST / 'keybox/sources.rs').read_text(encoding='utf-8')
        for name in ('YURIKEY_URL', 'UPSTREAM_URL'):
            match = re.search(r'const ' + name + r': &str =\s*"([^"]+)"', sources)
            self.assertIsNotNone(match, name)
            self.assertTrue(match.group(1).startswith('https://'), name)
        self.assertNotIn('"http://', sources)
        self.assertIn('validate_custom_url', sources)
        self.assertIn('must use https://', sources)

    def test_service_sh_derives_remote_priority_and_defaults_keybox_off(self):
        service = (TA / 'service.sh').read_text(encoding='utf-8')
        self.assertIn('/data/adb/.xudc_secure/remote_priority_off', service)
        self.assertRegex(
            service,
            r'if \[ -f "\$REMOTE_PRIORITY_MARKER" \]; then\s+REMOTE_PRIORITY="false"',
        )
        self.assertRegex(service, r'else\s+REMOTE_PRIORITY="true"')
        self.assertIn('export REMOTE_PRIORITY', service)
        first_use = re.search(r'\$REMOTE_PRIORITY(?![\w])', service).start()
        first_assign = service.index('REMOTE_PRIORITY="')
        export_at = service.index('export REMOTE_PRIORITY')
        self.assertLess(first_assign, first_use)
        self.assertLess(first_assign, export_at)
        self.assertLess(export_at, first_use)
        self.assertNotIn('REMOTE_PRIO_OFF', service)
        # security_patch pinning is default-on (REMOTE_PRIORITY=true unless marker exists)
        pin = service[service.index('if [ "$REMOTE_PRIORITY" = "true" ]; then'):]
        self.assertIn('security_patch.auto_update true', pin)
        self.assertIn('security_patch.interval 7200', pin)
        # keybox.enabled=false is only written for a fresh install (missing config)
        # before the daemon starts, so a WebUI opt-in is never reset on every boot.
        self.assertIn('if [ ! -f "$TA_CONFIG" ]; then', service)
        self.assertEqual(service.count('config set keybox.enabled false'), 1)
        guard = service.index('if [ ! -f "$TA_CONFIG" ]; then')
        set_off = service.index('config set keybox.enabled false')
        daemon = service.index('"$BIN" daemon --manager')
        self.assertLess(guard, set_off)
        self.assertLess(set_off, daemon)
        self.assertIn('keybox auto-fetch: off by default', service)

    def test_notice_matches_new_defaults(self):
        notice = (TA / 'NOTICE.md').read_text(encoding='utf-8')
        self.assertIn('remote_priority_off', notice)
        self.assertIn('REMOTE_PRIORITY', notice)
        self.assertIn('security_patch.interval=7200', notice)
        self.assertIn('keybox.enabled', notice)
        for stale in ('REMOTE_PRIO_OFF', 'keybox.enabled=true', 'keybox.interval=180', 'interval=180'):
            self.assertNotIn(stale, notice, stale)
        self.assertNotRegex(notice, r'keybox\.enabled\s*=\s*true')
        self.assertIn('默认', notice)
        self.assertIn('默认关闭', notice)

    def test_bundled_keybox_is_single_box_and_wording_matches(self):
        for name, boxes, keys in (('keybox.xml', 1, 2), ('keybox-omk.xml', 1, 1)):
            root = ET.parse(CARRIER / name).getroot()
            self.assertEqual(len(root.findall('Keybox')), boxes, name)
            self.assertEqual(len(root.findall('.//Key')), keys, name)
        engineconf = (CARRIER / 'engineconf.sh').read_text(encoding='utf-8')
        feed = (CARRIER / 'keybox-feed.sh').read_text(encoding='utf-8')
        freshness = (ROOT / 'scripts/check_keybox_freshness.py').read_text(encoding='utf-8')
        self.assertIn('单箱', engineconf)
        self.assertIn('单箱', feed)
        self.assertIn('single usable box', freshness)
        self.assertRegex(freshness, r'external\s+feeds')
        self.assertNotIn('随包带的是一个池', feed)
        self.assertNotIn('随包副本是一个"池"', engineconf)
        self.assertNotIn('no usable box in the bundled pool', feed)



class TeeEngineStartupRegressionTests(unittest.TestCase):
    """2026-12-25: the built-in engine must start even when an upstream Oh My
    Keymint module is installed, and repair must pull keyboxes through the
    manager cloud-issue path instead of ta-enhanced's GitHub fetch."""

    def test_external_engine_dirs_include_upstream_omk(self):
        source = (ROOT / 'userspace/ksud/src/tee_external.rs').read_text(encoding='utf-8')
        block = re.search(r'const EXTERNAL_ENGINE_DIRS: \[&str; \d+\] = \[(.*?)\];', source, re.S)
        self.assertIsNotNone(block)
        for name in ('"tricky_store"', '".tricky_store"', '"oh_my_keymint"', '"ohmykeymint"'):
            self.assertIn(name, block.group(1))
        process_source = (ROOT / 'userspace/ksud/src/engine_process.rs').read_text(encoding='utf-8')
        markers = re.search(
            r'pub const ENGINE_MARKERS: \[&str; \d+\] = \[(.*?)\];',
            process_source,
            re.S,
        )
        self.assertIsNotNone(markers)
        for path in (
            '/data/adb/modules/oh_my_keymint',
            '/data/adb/modules/ohmykeymint',
            '/data/adb/omk/keymint',
            '/data/adb/omk/inject',
        ):
            self.assertIn(path, markers.group(1))

    def test_builtin_tricky_store_scripts_never_stand_down(self):
        service = (CARRIER / 'service.sh').read_text(encoding='utf-8')
        fn = service[service.index('external_engine_active() {'):service.index('mkdir -p "$RUNTIME" || exit 1')]
        builtin_branch = fn[fn.index('if [ "$SELF_DIR" = "$BUILTIN_DIR" ]; then'):]
        head = builtin_branch[:builtin_branch.index('[ -f "$BUILTIN_DIR/module.prop" ]')]
        self.assertIn('return 1', head)
        self.assertNotIn('oh_my_keymint', head)
        post = (CARRIER / 'post-fs-data.sh').read_text(encoding='utf-8')
        self.assertIn('[ "$self" = "$BUILTIN_DIR" ] && return 1', post)

    def test_ta_service_keeps_module_prop(self):
        service = (TA / 'service.sh').read_text(encoding='utf-8')
        self.assertNotIn('rm -f "$MODPATH/module.prop"', service)

    def test_service_stage_magisk_gate_matches_post_fs_data(self):
        source = (ROOT / 'userspace/ksud/src/init_event.rs').read_text(encoding='utf-8')
        stage = source[source.index('pub fn run_stage('):source.index('pub fn on_services()')]
        self.assertIn('utils::foreign_magisk_owns_modules() || utils::is_safe_mode()', stage)
        self.assertNotIn('utils::has_magisk_installed() || utils::is_safe_mode()', stage)

    def test_unverified_health_does_not_mark_bootstate_ready(self):
        engineconf = (CARRIER / 'engineconf.sh').read_text(encoding='utf-8')
        builtin = (ROOT / 'userspace/ksud/src/builtin.rs').read_text(encoding='utf-8')
        self.assertIn("printf 'unknown no-health", engineconf)
        self.assertNotIn("printf 'on no-health", engineconf)
        self.assertIn('route.split_whitespace().next() != Some("on")', builtin)

    def test_route_change_resynchronizes_bootstate(self):
        engineconf = (CARRIER / 'engineconf.sh').read_text(encoding='utf-8')
        route_write = engineconf.index('printf \'%s %s\\n\' "$_want" "$_reason" > "$RUNTIME/.detector_route"')
        resync = engineconf.index('_sync_bootstate_after_route_change', route_write)
        self.assertLess(route_write, resync)
        self.assertIn('builtin sync-bootstate --wait 0', engineconf)

    def test_shutdown_rollback_restores_running_engine_after_restoring_state(self):
        source = (ROOT / 'userspace/ksud/src/builtin.rs').read_text(encoding='utf-8')
        rollback = source[source.index('fn rollback(&mut self) -> Result<()> {'):]
        rollback = rollback[:rollback.index('\n    }\n}')]
        restore_flag = rollback.index('self.flag_snapshot.take()')
        restore_engine = rollback.index('start_tee_engine(true)')
        self.assertLess(restore_flag, restore_engine)
        self.assertIn(
            'state.restore_engine_after_rollback = engine_was_running || keystore_was_injected;',
            source,
        )
        outcome = source.index('let outcome: Result<()>')
        unlock = source.index('drop(control_lock);', outcome)
        rollback_call = source.index('match state.rollback()', unlock)
        self.assertLess(unlock, rollback_call)

    def test_unrelated_comm_does_not_stop_a_process(self):
        source = (ROOT / 'userspace/ksud/src/engine_process.rs').read_text(encoding='utf-8')
        body = source[source.index('pub fn is_engine_process'):]
        body = body[:body.index('\n}')]
        self.assertNotIn('comm.trim()', body)
        self.assertIn('ignores_unrelated_process_with_legacy_engine_comm', source)

    def test_repair_keybox_uses_manager_cloud_issue_not_github_fetch(self):
        source = (ROOT / 'manager/app/src/main/java/me/weishu/kernelsu/ui/screen/settings/TeeDiagnostics.kt').read_text(encoding='utf-8')
        fn = source[source.index('suspend fun refreshKeybox()'):][:1600]
        self.assertIn('KeyboxCloudIssue.issueLatest(ksuApp, manual = true)', fn)
        self.assertNotIn('keybox fetch', fn)


class EngineGateAndHealthProbeTests(unittest.TestCase):
    """M-1 whitelist gate and T-10 three-state health probe, executed against
    the real shell functions with synthetic boot properties/binaries."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix='tee-gate-health-')
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        (self.root / 'runtime').mkdir()
        self.write('boot_id', 'boot-1\n')
        self.write('runtime/keybox.xml', '<Keybox><DeviceID>1</DeviceID></Keybox>')
        self.write('fake-ta', '#!/bin/sh\nprintf "1 10 google_rkp\\n"\n')
        (self.root / 'fake-ta').chmod(0o755)

    def write(self, name, value):
        (self.root / name).write_text(value, encoding='utf-8', newline='\n')

    def run_shell(self, code, env=None):
        self.write('run.sh', code)
        merged = dict(os.environ, FIXTURE=self.root.as_posix())
        if env:
            merged.update(env)
        return subprocess.run(
            [BASH, (self.root / 'run.sh').as_posix()],
            env=merged,
            capture_output=True,
            text=True,
            timeout=30,
        )

    def gate(self, props, gate_text=None):
        if gate_text is not None:
            self.write('boot_gate', gate_text)
        cases = []
        for key in (
            'ro.boot.flash.locked',
            'ro.boot.verifiedbootstate',
            'ro.boot.vbmeta.device_state',
        ):
            value = props.get(key)
            if value is None:
                cases.append(f'        {key}) return 1 ;;')
            else:
                cases.append(f"        {key}) printf '%s\\n' '{value}' ;;")
        return self.run_shell(
            '\n'.join([
                f'. "{CARRIER.as_posix()}/engine-gate.sh"',
                'getprop() {',
                '    case "$1" in',
                *cases,
                '        *) return 1 ;;',
                '    esac',
                '}',
                'engine_gate_check',
            ]) + '\n',
            env={
                'XEC_BOOT_GATE_FILE': (self.root / 'boot_gate').as_posix(),
                'XEC_BOOT_ID_FILE': (self.root / 'boot_id').as_posix(),
            },
        )

    def test_boot_gate_same_boot_id_wins_over_spoofed_properties(self):
        result = self.gate(
            {
                'ro.boot.flash.locked': '1',
                'ro.boot.verifiedbootstate': 'green',
                'ro.boot.vbmeta.device_state': 'locked',
            },
            'boot_id=boot-1\nunlocked=1\n',
        )
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

        result = self.gate(
            {
                'ro.boot.flash.locked': '0',
                'ro.boot.verifiedbootstate': 'orange',
                'ro.boot.vbmeta.device_state': 'unlocked',
            },
            'boot_id=boot-1\nunlocked=0\n',
        )
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)

    def test_stale_or_malformed_boot_gate_falls_back_to_properties(self):
        unlocked = {
            'ro.boot.flash.locked': '0',
            'ro.boot.verifiedbootstate': 'orange',
            'ro.boot.vbmeta.device_state': 'unlocked',
        }
        for gate_text in (
            'boot_id=previous-boot\nunlocked=0\n',
            'boot_id=boot-1\nunlocked=maybe\n',
            'unlocked=1\n',
        ):
            with self.subTest(gate_text=gate_text):
                result = self.gate(unlocked, gate_text)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_property_whitelist_allows_only_unlocked_states(self):
        allowed = [
            {
                'ro.boot.flash.locked': '0',
                'ro.boot.verifiedbootstate': 'orange',
            },
            {
                'ro.boot.flash.locked': '0',
                'ro.boot.verifiedbootstate': 'red',
                'ro.boot.vbmeta.device_state': 'UNLOCKED',
            },
        ]
        denied = [
            {
                'ro.boot.flash.locked': '0',
                'ro.boot.verifiedbootstate': 'green',
                'ro.boot.vbmeta.device_state': 'unlocked',
            },
            {
                'ro.boot.flash.locked': '0',
                'ro.boot.verifiedbootstate': 'yellow',
                'ro.boot.vbmeta.device_state': 'unlocked',
            },
            {
                'ro.boot.flash.locked': '1',
                'ro.boot.verifiedbootstate': 'orange',
                'ro.boot.vbmeta.device_state': 'unlocked',
            },
            {
                'ro.boot.flash.locked': '0',
                'ro.boot.verifiedbootstate': 'orange',
                'ro.boot.vbmeta.device_state': 'locked',
            },
            {
                'ro.boot.flash.locked': '0',
                'ro.boot.verifiedbootstate': 'orange',
                'ro.boot.vbmeta.device_state': 'green',
            },
            {
                'ro.boot.flash.locked': '0',
                'ro.boot.vbmeta.device_state': 'unlocked',
            },
            {
                'ro.boot.verifiedbootstate': 'orange',
                'ro.boot.vbmeta.device_state': 'unlocked',
            },
            {},
        ]
        for props in allowed:
            with self.subTest(props=props, want=0):
                result = self.gate(props)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        for props in denied:
            with self.subTest(props=props, want=1):
                result = self.gate(props)
                self.assertEqual(result.returncode, 1, result.stdout + result.stderr)

    def health_probe(self, setup='', env=None):
        return self.run_shell(
            '\n'.join([
                f'RUNTIME="$FIXTURE/runtime"',
                'log_line() { :; }',
                f'. "{CARRIER.as_posix()}/engineconf.sh"',
                '_ta_enhanced_bin() { printf "%s\\n" "$FIXTURE/fake-ta"; }',
                setup,
                '_keybox_health_line',
                'exit $?',
            ]) + '\n',
            env=env,
        )

    def test_health_probe_returns_three_failure_classes(self):
        result = self.health_probe()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), '1 10 google_rkp')

        result = self.health_probe('timeout() { return 124; }')
        self.assertEqual(result.returncode, 2, result.stdout + result.stderr)

        result = self.health_probe('timeout() { return 137; }')
        self.assertEqual(result.returncode, 2, result.stdout + result.stderr)

        result = self.health_probe('timeout() { return 7; }')
        self.assertEqual(result.returncode, 3, result.stdout + result.stderr)

        self.write('fake-ta', '#!/bin/sh\nexit 0\n')
        (self.root / 'fake-ta').chmod(0o755)
        result = self.health_probe()
        self.assertEqual(result.returncode, 3, result.stdout + result.stderr)

        result = self.health_probe(env={'PATH': self.root.as_posix()})
        self.assertEqual(result.returncode, 3, result.stdout + result.stderr)

    def route_decision(self, health_rc, keybox=True):
        if not keybox:
            (self.root / 'runtime/keybox.xml').unlink()
        self.write('log', '')
        return self.run_shell('\n'.join([
            'RUNTIME="$FIXTURE/runtime"',
            'log_line() { printf "%s\\n" "$*" >> "$FIXTURE/log"; }',
            f'. "{CARRIER.as_posix()}/engineconf.sh"',
            f'_keybox_health_line() {{ return {health_rc}; }}',
            '_route_decision',
        ]) + '\n')

    def test_route_decision_maps_probe_timeout_and_failure_to_off(self):
        result = self.route_decision(2)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), 'off health-probe-timeout')
        self.assertIn('WARN target.txt: keybox health probe timed out', (self.root / 'log').read_text())

        result = self.route_decision(3)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), 'off health-probe-failed')
        self.assertIn('WARN target.txt: keybox health probe failed', (self.root / 'log').read_text())

    def test_route_decision_keeps_first_boot_unknown_semantics(self):
        result = self.route_decision(1)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(result.stdout.startswith('unknown no-health'), result.stdout)

        result = self.route_decision(1, keybox=False)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), 'off no-health+no-keybox')


class FeedHealthStatusTests(unittest.TestCase):
    setUp = CarrierTests.setUp
    write = CarrierTests.write
    run_shell = CarrierTests.run_shell
    feed = CarrierTests.feed
    status = CarrierTests.status

    def test_feed_maps_health_probe_failure_classes(self):
        cases = [
            (1, 'validator-unavailable'),
            (2, 'health-probe-timeout'),
            (3, 'health-probe-failed'),
        ]
        for rc, expected in cases:
            with self.subTest(rc=rc):
                result = self.feed(f'_keybox_health_line() {{ return {rc}; }}')
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(self.status(), expected)


if __name__ == '__main__':
    unittest.main(verbosity=2)
