#!/usr/bin/env python3
"""守卫：发布 APK / DEX 里不得携带上传账号口令或已知凭据（审计 S-1 / L-5）。

背景：S-1 的发布 APK 把 CI 注入 `BuildConfig.XEC_UPLOAD_USER` / `XEC_UPLOAD_PASS`
的上传账号口令经 R8 常量折叠后留在了 `classes.dex` 的字符串池里。仓库源码扫描
（`check_server_secrets.py`）只覆盖文本文件，看不到 APK/DEX 字节，所以 CI 全绿却
把口令发出去了。这条守卫直接解包**将要发布的 APK**，检查编译产物本身：

  1. 扫描 `classes*.dex`、`resources.arsc`、`assets/**`（以及其它非库条目）的原始
     字节，同时按 UTF-8 / UTF-16LE 解码出字符串，找：
       - 旧上传账号名（独立 ASCII token，避免误伤普通单词/路径）；
       - 旧口令前缀 `Xup-` 后跟 base64url 字符；
       - 编译期注入的常量名 `XEC_UPLOAD_USER` / `XEC_UPLOAD_PASS`（移除
         BuildConfig 字段后应彻底消失；`XEC_UPLOAD_BASE` 是合法端点名，不拦）。
  2. 额外的精确值（`--forbid-value` / `--forbid-env`，例如轮换后的口令、构建
     canary、CI secret 注入值）：以 UTF-8 与 UTF-16LE 两种编码在全部条目原始
     字节里做精确匹配。CI 可以传入 `XEC_UPLOAD_PASS` / `XEC_UPLOAD_USER` 环境
     变量做“当前 secret 不得进包”的额外兜底（未设置则跳过）。
  3. `--self-test`：在临时目录里造一个含 canary 的合成 APK，断言能命中；再造
     一个干净合成 APK（带合法 `XEC_UPLOAD_BASE`），断言不误报。不依赖网络。

输出只给条目名、偏移、长度和首 4 个字符（已足够定位，不打印完整 secret）；
任何命中返回 1，干净返回 0，参数/APK 读取错误返回 2。

用法：
  python3 scripts/check_apk_secrets.py --apk dist/XECKernel.apk
  python3 scripts/check_apk_secrets.py --apk dist/XECKernel.apk \
      --forbid-env XEC_UPLOAD_PASS --forbid-value 'XEC_SECRET_CANARY_...'
  python3 scripts/check_apk_secrets.py --self-test
"""
from __future__ import annotations

import argparse
import os
import pathlib
import re
import sys
import tempfile
import zipfile

# 旧上传账号名与旧口令前缀。它们已从源码/CI 移除，出现即视为泄露（只用于检测，
# 不会出现在任何 UI/日志/资源里）。
OLD_USER_TOKEN = re.compile(rb'(?<![A-Za-z0-9_])xupload(?![A-Za-z0-9_])')
OLD_PASS_PREFIX = re.compile(rb'Xup-[A-Za-z0-9_-]{8,}')
# 已删除的 BuildConfig 字段名：源码里也不该再引用，编译产物里更不该出现。
REMOVED_FIELDS = (b'XEC_UPLOAD_USER', b'XEC_UPLOAD_PASS')

# 扫描的条目：DEX、资源表、资产；顺带扫 APK 里其余文本类条目（manifest、res XML 等）。
SCAN_NAME = re.compile(r'(^classes\d*\.dex$)|(^resources\.arsc$)|(^assets/)')
TEXT_ENTRY_SUFFIXES = ('.xml', '.json', '.txt', '.js', '.html', '.css', '.properties', '.cfg', '.ini', '.md')


def _mask(value: bytes, keep: int = 4) -> str:
    """只显示前缀 + 长度，绝不打印完整值。"""
    shown = value[:keep].decode('utf-8', errors='replace') if value else ''
    return f'{shown}...(len={len(value)})'


def _patterns_for(value: str) -> list[tuple[str, bytes]]:
    """把明文值变成 (encoding, needle) 的匹配器。"""
    raw = value.encode('utf-8')
    if not raw:
        return []
    return [('utf8', raw), ('utf16le', value.encode('utf-16-le'))]


def _find_all(haystack: bytes, needle: bytes) -> list[int]:
    offsets: list[int] = []
    start = 0
    while True:
        pos = haystack.find(needle, start)
        if pos < 0:
            return offsets
        offsets.append(pos)
        start = pos + max(1, len(needle))


def scan_bytes(data: bytes, exact: list[tuple[str, str]]) -> list[tuple[str, int, str]]:
    """扫一段条目字节，返回 (kind, offset, detail)；detail 已掩码。"""
    hits: list[tuple[str, int, str]] = []

    for m in OLD_USER_TOKEN.finditer(data):
        hits.append(('old upload account token', m.start(), f'offset={m.start()} token={_mask(m.group(0), 2)}'))
    for m in OLD_PASS_PREFIX.finditer(data):
        hits.append(('old upload password prefix', m.start(), f'offset={m.start()} value={_mask(m.group(0))}'))
    for field in REMOVED_FIELDS:
        for pos in _find_all(data, field):
            hits.append(('removed BuildConfig field', pos, f'offset={pos} name={field.decode()}'))
    for label, value in exact:
        raw = value.encode('utf-8')
        for enc_name, needle in _patterns_for(value):
            for pos in _find_all(data, needle):
                hits.append((
                    'forbidden credential value',
                    pos,
                    f'offset={pos} encoding={enc_name} value={_mask(raw)}',
                ))
    return hits


def scan_apk(apk: pathlib.Path, exact: list[tuple[str, str]]) -> list[str]:
    problems: list[str] = []
    with zipfile.ZipFile(apk) as zf:
        names = zf.namelist()
        for name in names:
            if not (SCAN_NAME.search(name) or name.lower().endswith(TEXT_ENTRY_SUFFIXES)):
                continue
            data = zf.read(name)
            for kind, offset, detail in scan_bytes(data, exact):
                problems.append(f'{name}: {kind} at {detail}')
        # 压缩包目录/文件名本身也算入口：防止凭据藏在 assets 子目录名里。
        for name in names:
            raw = name.encode('utf-8')
            if OLD_USER_TOKEN.search(raw) or OLD_PASS_PREFIX.search(raw):
                problems.append(f'{name}: old credential token in entry name')
    return problems


def _selftest() -> int:
    failures: list[str] = []
    canary = 'XEC_SECRET_CANARY_7f3a9c1e5b2d'
    with tempfile.TemporaryDirectory(prefix='xec-apk-secrets-') as td:
        tmp = pathlib.Path(td)

        dirty = tmp / 'dirty.apk'
        with zipfile.ZipFile(dirty, 'w') as zf:
            zf.writestr('classes.dex', b'\x64\x65\x78\n\x00' + b'xupload' + b'\x00' + b'Xup-' + b'A' * 32)
            zf.writestr('resources.arsc', b'abc' + canary.encode('utf-16-le'))
        found = scan_apk(dirty, [('canary', canary)])
        kinds = '\n'.join(found)
        for expected in ('old upload account token', 'old upload password prefix', 'forbidden credential value'):
            if expected not in kinds:
                failures.append(f'dirty.apk: expected hit missing: {expected}')
        if any(canary in line for line in found):
            failures.append('dirty.apk: report leaked the full canary value')
        if not any('utf16le' in line for line in found):
            failures.append('dirty.apk: UTF-16LE canary not detected')

        clean = tmp / 'clean.apk'
        with zipfile.ZipFile(clean, 'w') as zf:
            zf.writestr('classes.dex', b'\x64\x65\x78\n\x00XEC_UPLOAD_BASE\x00https://upload.example.com\x00upload account\x00')
            zf.writestr('resources.arsc', '上传账号'.encode('utf-8'))
            zf.writestr('assets/readme.txt', b'placeholder credential entry; no real secrets here')
        clean_found = scan_apk(clean, [('canary', canary)])
        if clean_found:
            failures.append('clean.apk: false positives: ' + '; '.join(clean_found))

        missing = tmp / 'missing.apk'
        if not missing.exists():
            try:
                scan_apk(missing, [])
                failures.append('missing.apk: expected read failure')
            except (OSError, zipfile.BadZipFile):
                pass

    if failures:
        print('FAIL: check_apk_secrets self-test:', file=sys.stderr)
        for item in failures:
            print('  - ' + item, file=sys.stderr)
        return 1
    print('OK: check_apk_secrets self-test passed (dirty detected incl. UTF-16LE; clean passes)')
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description='Scan a release APK/DEX for leaked upload credentials')
    parser.add_argument('--apk', nargs='+', type=pathlib.Path, help='APK (or zip) to scan; repeatable/multiple')
    parser.add_argument('--forbid-env', action='append', default=[], metavar='NAME',
                        help='also scan the non-empty value of this environment variable (repeatable)')
    parser.add_argument('--forbid-value', action='append', default=[], metavar='TOKEN',
                        help='also scan this exact literal value (repeatable)')
    parser.add_argument('--self-test', action='store_true', help='run synthetic positive/negative self-test')
    args = parser.parse_args(argv)

    if args.self_test:
        return _selftest()
    if args.apk is None:
        parser.error('--apk is required (or pass --self-test)')

    exact: list[tuple[str, str]] = []
    # 默认就会检查本机环境里遗留的上传账号/口令（如果存在）：防止本地带 secret 构建
    # 把旧值编进 APK。CI 里这两个 env 已不再注入，因此自然跳过。
    env_names: list[str] = []
    for name in ('XEC_UPLOAD_PASS', 'XEC_UPLOAD_USER', *args.forbid_env):
        if name and name not in env_names:
            env_names.append(name)
    for name in env_names:
        value = os.environ.get(name, '')
        if value:
            exact.append((f'env:{name}', value))
    for index, value in enumerate(args.forbid_value):
        if value:
            exact.append((f'arg:{index}', value))

    any_problem = False
    for apk in args.apk:
        try:
            problems = scan_apk(apk, exact)
        except (OSError, zipfile.BadZipFile, KeyError) as exc:
            print(f'FAIL: cannot scan APK {apk}: {exc}', file=sys.stderr)
            return 2
        if problems:
            any_problem = True
            print(f'FAIL: {apk} carries forbidden upload credentials in its compiled payload:', file=sys.stderr)
            for item in problems:
                print('  - ' + item, file=sys.stderr)
            print('Remove the credential from BuildConfig/source and rotate it before releasing.', file=sys.stderr)
        else:
            extra = f' (+{len(exact)} explicit value(s))' if exact else ''
            print(f'OK: {apk} carries no old upload account token, password prefix or forbidden credential{extra}')
    if any_problem:
        return 1
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
