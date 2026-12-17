#!/usr/bin/env python3
"""守卫：发布相关源码里不得出现明文凭据或本机绝对路径。

服务器端代码现在是对外开源的（AGPL-3.0 §13），所以它同时也是"任何人都能读到"的。
管理器/脚本同样随仓库与 APK 公开，审计已证明只在 server/ 里查会漏掉真实凭据
（历史上的 RemoteUploader 上传口令、ksubot Telegram hash）。这条守卫做三件事：

  1. 扫描 `server/`、`manager/app/src/main/`、`scripts/`、`.github/workflows/`
     以及发布脚本里的文本文件，任何"口令/令牌 = 字面量"的写法直接判失败；
  2. 禁止出现本机绝对路径（`C:\\Users\\...`）——那会把开发机目录结构带进公开仓库；
  3. 确认 `.env.example` 存在且**只含占位符**（`XEC_OPENLIST_PASS=` 后面必须是空的）。
  4. 审计 S-1：上传账号/口令不得再经 BuildConfig / CI secret 编进 APK——管理器源码、
     资源、build.gradle.kts 与 workflow 里不得再出现旧上传账号 token、旧口令前缀或
     已删除的 `XEC_UPLOAD_USER` / `XEC_UPLOAD_PASS` 字段（编译产物由
     `check_apk_secrets.py` 另行扫描）。

失败时只打印文件名、行号和掩码后的片段，不复述密钥本身。
"""
from __future__ import annotations

import pathlib
import re
import sys

SERVER_DIR = 'server'
TEXT_SUFFIXES = {'.py', '.ps1', '.md', '.html', '.json', '.yml', '.yaml', '.txt', '.env', '.example'}
SCAN_DIRS = {
    'server': TEXT_SUFFIXES,
    'manager/app/src/main': {'.kt', '.java', '.py', '.sh', '.xml', '.json', '.txt', '.md', '.yml', '.yaml'},
    'scripts': {'.py', '.ps1', '.sh', '.md', '.txt', '.yml', '.yaml', '.json'},
    '.github/workflows': {'.yml', '.yaml'},
}
EXTRA_FILES = ('repack_apk.py', 'manager/app/build.gradle.kts')

# 形如 password = "...", token: "...", ADMIN = ("admin", "...") 的赋值。
SECRET_ASSIGN = re.compile(
    r'(?i)\b(password|passwd|pwd|secret|token|apikey|api_key|api_hash)\b\s*[:=]\s*[\'"][^\'"\s]{4,}[\'"]')
ADMIN_TUPLE = re.compile(r'ADMIN\s*=\s*\(\s*[\'"]admin[\'"]\s*,\s*[\'"][^\'"]+[\'"]\s*\)')
BEARER = re.compile(r'Bearer\s+[A-Za-z0-9_\-\.]{20,}')
WINDOWS_PATH = re.compile(r'[A-Za-z]:[\\/]{1,2}Users[\\/]', re.I)
# 我们自己的口令前缀，作为"这条串有没有漏出来"的哨兵（不写全值）。
CANARY = re.compile(r'[\'"]Xec-[A-Za-z0-9]{6,}[\'"]')

# S-1：旧上传账号/口令前缀与已删除的 BuildConfig 字段。只扫管理器主源码/资源、
# build.gradle.kts 与 workflow（scripts/ 下的扫描器自身需要这些检测模式）。
OLD_UPLOAD_USER_TOKEN = re.compile(r'(?<![A-Za-z0-9_])xupload(?![A-Za-z0-9_])', re.IGNORECASE)
OLD_UPLOAD_PASS_PREFIX = re.compile(r'Xup-[A-Za-z0-9_-]{8,}')
REMOVED_UPLOAD_FIELDS = ('XEC_UPLOAD_USER', 'XEC_UPLOAD_PASS')
UPLOAD_CREDENTIAL_SOURCE_DIRS = (
    ('manager/app/src/main', {'.kt', '.java', '.xml'}),
    ('.github/workflows', {'.yml', '.yaml'}),
)
UPLOAD_CREDENTIAL_SOURCE_FILES = ('manager/app/build.gradle.kts',)


def check_upload_credentials_not_compiled(root: pathlib.Path) -> list[str]:
    """S-1：上传凭据不得回到源码/资源/构建脚本/工作流。"""
    errors: list[str] = []
    targets: list[tuple[pathlib.Path, str]] = []
    for directory, suffixes in UPLOAD_CREDENTIAL_SOURCE_DIRS:
        for path in sorted((root / directory).rglob('*')):
            if path.is_file() and path.suffix.lower() in suffixes:
                targets.append((path, path.relative_to(root).as_posix()))
    for extra in UPLOAD_CREDENTIAL_SOURCE_FILES:
        path = root / extra
        if path.is_file():
            targets.append((path, extra))
    for path, rel in targets:
        text = path.read_text(encoding='utf-8', errors='replace')
        for lineno, line in enumerate(text.splitlines(), 1):
            if OLD_UPLOAD_USER_TOKEN.search(line) or OLD_UPLOAD_PASS_PREFIX.search(line):
                errors.append(
                    '%s:%d old upload account/password token must not be compiled into the app' % (rel, lineno)
                )
            for name in REMOVED_UPLOAD_FIELDS:
                if name in line:
                    errors.append(
                        '%s:%d removed upload credential field %s must not be referenced'
                        % (rel, lineno, name)
                    )
    return errors


def mask(line: str) -> str:
    return re.sub(r'([\'"])([^\'"]{3,})\1', lambda m: m.group(1) + m.group(2)[:2] + '***' + m.group(1), line.strip())[:140]


def main() -> int:
    root = pathlib.Path(__file__).resolve().parents[1]
    base = root / SERVER_DIR
    if not base.is_dir():
        print('FAIL: %s/ is missing' % SERVER_DIR, file=sys.stderr)
        return 1

    errors: list[str] = []
    checked = 0
    targets: list[tuple[pathlib.Path, str]] = []
    for directory, suffixes in SCAN_DIRS.items():
        for path in sorted((root / directory).rglob('*')):
            if not path.is_file():
                continue
            rel = path.relative_to(root).as_posix()
            if '__pycache__' in rel or '/build/' in rel or '/target/' in rel:
                continue
            # 本文件自身含规则说明（示例字符串/路径），不作为扫描对象。
            if rel == 'scripts/check_server_secrets.py':
                continue
            if path.suffix.lower() in suffixes or path.name == '.env.example':
                targets.append((path, rel))
    for extra in EXTRA_FILES:
        path = root / extra
        if path.is_file():
            targets.append((path, extra))
    seen: set[str] = set()
    for path, rel in targets:
        if rel in seen:
            continue
        seen.add(rel)
        checked += 1
        text = path.read_text(encoding='utf-8', errors='replace')
        for lineno, line in enumerate(text.splitlines(), 1):
            for name, pattern in (
                ('plaintext credential', SECRET_ASSIGN),
                ('plaintext admin tuple', ADMIN_TUPLE),
                ('bearer token', BEARER),
                ('absolute home path', WINDOWS_PATH),
                ('leaked password prefix', CANARY),
            ):
                if pattern.search(line):
                    errors.append('%s:%d %s: %s' % (rel, lineno, name, mask(line)))

    example = base / '.env.example'
    if not example.is_file():
        errors.append('server/.env.example: missing')
    else:
        for lineno, line in enumerate(example.read_text(encoding='utf-8', errors='replace').splitlines(), 1):
            if line.startswith('XEC_OPENLIST_PASS=') and line.strip() != 'XEC_OPENLIST_PASS=':
                errors.append('server/.env.example:%d placeholder must stay empty: %s' % (lineno, line.strip()))
            if line.startswith('XEC_GH_TOKEN=') and line.strip() != 'XEC_GH_TOKEN=':
                errors.append('server/.env.example:%d placeholder must stay empty: %s' % (lineno, line.strip()))

    if errors:
        print('FAIL: repository is not safe to publish:', file=sys.stderr)
        for err in errors:
            print('  - ' + err, file=sys.stderr)
        return 1

    errors = check_upload_credentials_not_compiled(root)
    if errors:
        print('FAIL: upload credentials must stay out of source/resources/workflows:', file=sys.stderr)
        for err in errors:
            print('  - ' + err, file=sys.stderr)
        return 1

    print('OK: %d server/manager/script file(s) carry no plaintext credentials or absolute paths' % checked)
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
