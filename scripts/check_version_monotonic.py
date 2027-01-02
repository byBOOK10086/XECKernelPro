#!/usr/bin/env python3
"""守卫：公开版本码只许前进，不许倒退。

`version.properties` 里的 `versionCode` 是用户能在「关于」页、更新日志、Release tag
和 APK 文件名里看到的那个数字，管理器检查更新时也拿它比较大小。它被从 git 提交数推导
过两次，两次都是对外事故：

  1. 为了给 debug 变体留一个 +1 而整体乘十 → 公开号变成 312770（六位数），
     同时内核报 31277、管理器报 312770，「LKM 可更新」提示永远清不掉。
  2. 改成「31000 + 提交数」后，从另一个功能分支(346 个提交) 切回
     fresh-main(279 个提交) → 31346 倒退成 31279，装了 31346 的用户永远收不到更新。

现在它是单一真源，护栏对比历史数字标签。发版步骤还会检查 GitHub Release（含 SemVer）
已有的 APK 版本、目标标签、源码提交及待上传 APK 的实际 Manifest。

失败条件：
  - `version.properties` 缺失，或没有可解析的 `versionCode`；
  - `versionCode` 不大于仓库数字标签或已经公开的 APK 版本中的最大值。

修复方式：把 `version.properties` 里的数字改到大于历史最大值（通常 +1），重新发版。
"""
from __future__ import annotations

import argparse
import json
import pathlib
import re
import subprocess
import sys

TAG_RE = re.compile(r'^v(\d+)(?:-|$)')
KV_RE = re.compile(r'^\s*versionCode\s*=\s*(\d+)\s*$')
APK_RE = re.compile(r'_(\d+)-release\.apk$')
VERSION_NAME_RE = re.compile(r"versionName='([^']*)'")

# 无 `.git` 的源码快照（例如审计解压的归档）没有 tag 可读。这里内置一份
# 已公开发布的版本表作为下限，让版本守卫在没有 git 时也能判断"是否倒退"。
# 新增公开 Release 后把它加进来；这不会替代有 git 时的真实 tag 校验。
BUILTIN_RELEASED_VERSIONS: dict[int, str] = {
    31461: 'v31461',
    31462: 'v31462-bbbd5dd1',
    31463: 'v31463',
    31464: 'v31464',
    31465: 'v31465-515f471c',
    31466: 'v31466-cb0bb83f',
    31467: 'v31467-321d0897',
}


def read_version_code(path: pathlib.Path) -> int | None:
    if not path.is_file():
        print('FAIL: %s is missing' % path.name, file=sys.stderr)
        return None
    for line in path.read_text(encoding='utf-8').splitlines():
        m = KV_RE.match(line)
        if m:
            return int(m.group(1))
    print('FAIL: %s has no parsable "versionCode=<int>" line' % path.name, file=sys.stderr)
    return None


def _git(root: pathlib.Path, *args: str) -> str:
    return subprocess.run(
        ['git', *args],
        cwd=root,
        capture_output=True,
        text=True,
        encoding='utf-8',
        errors='replace',
        check=True,
    ).stdout


def tagged_version_codes(root: pathlib.Path) -> tuple[dict[int, str], str | None]:
    """Return numeric tag codes, including tags on the current commit."""
    try:
        listed = _git(root, 'tag', '--list')
    except (OSError, subprocess.CalledProcessError) as exc:
        return {}, str(exc)

    codes: dict[int, str] = {}
    for tag in listed.splitlines():
        name = tag.strip()
        m = TAG_RE.match(name)
        if m:
            codes[int(m.group(1))] = name
    return codes, None


def release_versions(pages: list, selected_tag: str) -> dict[int, str]:
    if not pages or any(not isinstance(page, list) for page in pages):
        raise ValueError('invalid GitHub release listing')
    codes = {}
    for page in pages:
        for release in page:
            tag = release['tag_name']
            if tag == selected_tag:
                raise ValueError(f'release already exists for {tag}')
            if release.get('draft'):
                continue
            for asset in release['assets']:
                match = APK_RE.search(asset['name'])
                if match:
                    codes[int(match.group(1))] = tag
    return codes


def validate_apk(name: str, badging: str, current: int, expected_tag: str | None = None) -> None:
    match = APK_RE.search(name)
    if not match or int(match.group(1)) != current:
        raise ValueError(f'APK filename {name} must end in _{current}-release.apk')
    package = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)'", badging, re.M)
    if not package or package[1] != 'com.xecpro.kernel' or int(package[2]) != current:
        raise ValueError('APK manifest package or versionCode disagrees with the release')
    if 'application-debuggable' in badging.splitlines():
        raise ValueError('release APK is debuggable')
    # 第三版审计 S-3/L-4：versionName 必须与发布 tag / 文件名同口径
    # `v<versionCode>-<short8 sha>`（或没有 git 的本地构建 `v<versionCode>`），
    # 不能再出现 v31466-...-g321d0897 这种 git describe 的旧 tag 串。
    vn = VERSION_NAME_RE.search(badging)
    version_name = vn.group(1) if vn else ''
    if expected_tag and re.fullmatch(r'v\d+-[0-9a-f]{8}', expected_tag):
        if version_name != expected_tag:
            raise ValueError(f'APK versionName {version_name!r} must equal release tag {expected_tag!r}')
    elif not re.fullmatch(r'v%d(-[0-9a-f]{8})?' % current, version_name):
        raise ValueError(
            f'APK versionName {version_name!r} must be v{current}-<short8 sha> (or v{current})')


def check_release(root: pathlib.Path, current: int, tag: str, expected_sha: str,
                  directory: str, aapt2: str, releases_json: str) -> dict[int, str]:
    if _git(root, 'rev-parse', 'HEAD').strip() != expected_sha:
        raise ValueError('release checkout differs from the workflow commit')
    if _git(root, 'show', 'HEAD:version.properties') != (root / 'version.properties').read_text(encoding='utf-8'):
        raise ValueError('version.properties differs from the workflow commit')
    _git(root, 'check-ref-format', f'refs/tags/{tag}')
    if _git(root, 'ls-remote', '--refs', 'origin', f'refs/tags/{tag}').strip():
        raise ValueError(f'remote tag already exists: {tag}')
    apks = sorted(pathlib.Path(directory).glob('*.apk'))
    if len(apks) != 1 or not apks[0].is_file():
        raise ValueError('release requires exactly one APK artifact')
    apk = apks[0]
    badging = subprocess.run([aapt2, 'dump', 'badging', str(apk)], capture_output=True,
                             text=True, encoding='utf-8', errors='replace', check=True).stdout
    validate_apk(apk.name, badging, current, expected_tag=tag)
    return release_versions(json.loads(pathlib.Path(releases_json).read_text(encoding='utf-8')), tag)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--release', nargs=5, metavar=('TAG', 'SHA', 'APK_DIR', 'AAPT2', 'RELEASES_JSON'))
    args = parser.parse_args()
    root = pathlib.Path(__file__).resolve().parents[1]
    current = read_version_code(root / 'version.properties')
    if current is None:
        return 1

    codes, error = tagged_version_codes(root)
    snapshot_mode = False
    if error is not None:
        if args.release:
            print(f'FAIL: cannot read git tags: {error}', file=sys.stderr)
            return 1
        # 无 .git 的源码快照：用内置历史表兜底；有 git 时永远以真实 tag 为准。
        snapshot_mode = True
        codes = dict(BUILTIN_RELEASED_VERSIONS)
        print('NOTE: git tags unavailable (%s); using built-in released-version table (max v%d)'
              % (str(error).splitlines()[0] if str(error) else error, max(codes)))

    if args.release:
        try:
            codes.update(check_release(root, current, *args.release))
        except (KeyError, OSError, subprocess.CalledProcessError, TypeError, ValueError) as exc:
            print(f'FAIL: {exc}', file=sys.stderr)
            return 1

    if not codes:
        print('OK: versionCode=%d (no prior release versions found)' % current)
        return 0

    highest = max(codes)
    if snapshot_mode and current == highest:
        print('OK (snapshot): versionCode=%d matches the highest built-in release %s; '
              'bump before the next release.' % (current, codes[highest]))
        return 0
    if current <= highest:
        print(
            'FAIL: version.properties says versionCode=%d, but %s already has versionCode=%d.'
            % (current, codes[highest], highest),
            file=sys.stderr,
        )
        offenders = sorted(c for c in codes if c >= current)
        print('      versions at or above the current code: ' + ', '.join(codes[c] for c in offenders), file=sys.stderr)
        print(
            '\n      The public version code must strictly increase: users on the tag above would\n'
            '      never be offered this build, because the updater compares this number.\n'
            '      Bump version.properties to %d or higher.' % (highest + 1),
            file=sys.stderr,
        )
        return 1

    print('OK: versionCode=%d is ahead of the highest tag v%d' % (current, highest))
    return 0


if __name__ == '__main__':
    sys.exit(main())
