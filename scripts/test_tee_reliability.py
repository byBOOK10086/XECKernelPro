"""Carrier regressions using synthetic files, no network or hardware keys."""
from pathlib import Path
import json
import os
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
CARRIER = ROOT / 'userspace/ksud/builtin/tricky_store'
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


if __name__ == '__main__':
    unittest.main(verbosity=2)
