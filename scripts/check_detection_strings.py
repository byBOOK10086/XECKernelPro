#!/usr/bin/env python3
"""守卫：Maple 3.0.0 用来认 KernelSU 的“名字 / 路径 / 动作”面必须保持关闭。

依据 `_scratch/maple-300/REPORT-300.md` 的 P0-1 / P0-3 / §6：

  * `kernelsu`（Root框架特征）只认 app 能看到的四个东西：`/proc/modules` 里的
    模块名、`/sys/module/<名>`、`/data/adb/{ksud,ksu,...}` 路径、`ps` 里的
    `ksud` 进程；native cmdline 扫描认 `kernelsu|ksud` 词元。
  * `root_manager_identity` 按 `me.weishu.kernelsu.magica.LAUNCH` 等 5 个已知
    动作 + 6 个 scheme 查管理器。
  * `kernelsu_traits` 的管理器清单比对 `zygotePreloadName ==
    me.weishu.kernelsu.magica.AppZygotePreload`。

这个脚本守两件事：

1. **源码不变量（默认，CI guards job 阻断）**：上面这些“运行期身份”必须分别是
   `xeccore`（模块名）、`/data/adb/xudc`（守护进程路径）、`xecpro`（域）与
   `com.xecpro.kernel.XecPreload`（zygotePreloadName），且清单里不再有
   KernelSU 命名空间的动作 / scheme。这是 REPORT-300 §7 P0-3 要求的
   “把 LKM/守护进程命名不变量钉死在 CI 里”。

2. **构建产物扫描（`--artifacts`，可选）**：把 `kernelsu|ksud|magisk|apatch`
   四个词元（大小写不敏感）在“我们自己构建的”产物里数出来。APK 里由构建
   步骤按 sha256 原样落地的第三方载荷（Magisk/KPatch/OMY/ReVanced 类资产）
   不属于“我们构建的文件”，按前缀跳过；其余条目不跳过、不白名单。

产物扫描默认是**阻断**的（有命中就 exit 1）。但当前产物仍有命中：内核侧是
`KernelSU:` 开头的 dmesg 日志前缀，xudc 里有 Rust panic 定位路径与给第三方
Zygisk 消费者用的官方路径串，管理器侧是整个 `me.weishu.kernelsu.*` 源码
命名空间（P2-1 只改组件类名，不改命名空间）。这些字符串都不会进入 Maple
的判定通道（见 REPORT-300 §6.2），所以流水线里先用 `--report-only` 打印
`::warning::` 记账；清理完成后去掉这个开关即成为阻断门禁。**不要**为了让
它变绿去加白名单——要么清理字符串，要么在报告里说明为什么它不可见。

用法：
  python scripts/check_detection_strings.py
  python scripts/check_detection_strings.py --artifacts dist/*.apk target/*/release/xudc
  python scripts/check_detection_strings.py --artifacts artifacts/ko/*.ko --report-only
  python scripts/check_detection_strings.py --quiet
"""
from __future__ import annotations

import argparse
import pathlib
import re
import sys
import zipfile

# 以脚本位置定根，不依赖调用时的 cwd
ROOT = pathlib.Path(__file__).resolve().parents[1]

INIT_C = 'kernel/core/init.c'
KSUD_H = 'kernel/runtime/ksud.h'
DEFS_RS = 'userspace/ksud/src/defs.rs'
SELINUX_H = 'kernel/selinux/selinux.h'
MANIFEST = 'manager/app/src/main/AndroidManifest.xml'

# REPORT-300 §7 P0-3 的四个词元；查的是小写字节流。
TOKENS = (b'kernelsu', b'ksud', b'magisk', b'apatch')

# 构建期原样落地的第三方载荷：workflow 里逐条 sha256 钉死，不是我们编译的
# 代码，改不了也不该改（改一个字节签名就不再是上游产物）。只跳过这些条目。
APK_THIRD_PARTY_PREFIXES = (
    'assets/magisk/',
    'assets/kpatch/',
    'assets/omy/',
    'assets/xec_keybox.xml',  # 证书池，base64/正文里偶然出现词元
)
APK_THIRD_PARTY_LIBS = (
    'libmagiskboot.so',
    'libmagiskpolicy.so',
    'libxecbootinit.so',
    'libxeccoresu.so',
    'libinit-ld.so',
    'libbusybox.so',
    'libxecimgtool.so',
)

# 管理器里公开的 root 管理器 scheme（root_manager_identity 的 6 个之一）。
FORBIDDEN_SCHEMES = ('ksu', 'kernelsu', 'ksun', 'sukisu', 'apatch', 'magica')


def read(rel: str) -> str:
    return (ROOT / rel).read_text(encoding='utf-8')


def is_third_party_apk_entry(name: str) -> bool:
    if name.startswith(APK_THIRD_PARTY_PREFIXES):
        return True
    return name.rsplit('/', 1)[-1] in APK_THIRD_PARTY_LIBS


def scan_bytes(buf: bytes) -> dict[str, int]:
    low = buf.lower()
    hits: dict[str, int] = {}
    for tok in TOKENS:
        # 普通 ASCII（dex 的 MUTF-8、native 库、资源正文……）
        n = low.count(tok)
        # 二进制 AndroidManifest.xml / resources.arsc 的字符串池是 UTF-16LE；
        # 只按 ASCII 找会漏掉最重要的一层：清单里的 me.weishu.kernelsu.*
        # 组件名和 magica.LAUNCH 动作恰好都以 UTF-16 存放。
        n += low.count(tok.decode().encode('utf-16-le'))
        if n:
            hits[tok.decode()] = n
    return hits


def scan_artifact(path: pathlib.Path) -> list[tuple[str, dict[str, int]]]:
    """返回 [(entry or '<file>', {token: count})]，只保留有命中的行。"""
    rows: list[tuple[str, dict[str, int]]] = []
    if path.suffix.lower() == '.apk' and zipfile.is_zipfile(path):
        with zipfile.ZipFile(path) as zf:
            for info in zf.infolist():
                if info.is_dir() or is_third_party_apk_entry(info.filename):
                    continue
                try:
                    data = zf.read(info)
                except (OSError, zipfile.BadZipFile):
                    continue
                hits = scan_bytes(data)
                if hits:
                    rows.append((info.filename, hits))
        return rows
    hits = scan_bytes(path.read_bytes())
    if hits:
        rows.append(('<file>', hits))
    return rows


def check_source() -> tuple[list[str], list[str], list[str]]:
    """返回 (problems, checked, notices)。"""
    problems: list[str] = []
    checked: list[str] = []
    notices: list[str] = []

    def want(rel: str, needle: str, what: str) -> None:
        try:
            text = read(rel)
        except OSError as exc:
            problems.append(f'{rel}: 读不到（{exc}）')
            return
        checked.append(f'{rel}: {what}')
        if needle not in text:
            problems.append(f'{rel}: 期望出现 `{needle}`（{what}），实际没有')

    # 1) LKM 运行期模块名
    want(INIT_C, '#define KSU_LKM_SAFE_NAME "xeccore"', 'LKM 安全模块名 = xeccore')
    want(INIT_C, 'THIS_MODULE->name, KSU_LKM_SAFE_NAME', '模块名确实写回 THIS_MODULE->name')

    # 2) 守护进程路径（内核侧 exec 的路径）
    want(KSUD_H, '#define KSUD_PATH "/data/adb/xudc"', 'KSUD_PATH = /data/adb/xudc')

    # 3) 守护进程路径（用户态二进制自己的常量）
    want(DEFS_RS, 'pub const ADB_DIR: &str = "/data/adb/";', 'ADB_DIR = /data/adb/')
    want(DEFS_RS, 'pub const DAEMON_PATH: &str = concatcp!(ADB_DIR, "xudc");',
         'DAEMON_PATH 由 ADB_DIR + "xudc" 拼成')

    # 4) SELinux 域/文件类型（selinux_policy / selinux_context 的字符串面）
    want(SELINUX_H, '#define KERNEL_SU_DOMAIN "xecpro"', 'SELinux 域 = xecpro')
    want(SELINUX_H, '#define KERNEL_SU_FILE "xecpro_file"', 'SELinux 文件类型 = xecpro_file')

    # 5) 管理器清单：zygotePreloadName、已知动作、深链 scheme、开机覆盖
    try:
        manifest = read(MANIFEST)
    except OSError as exc:
        problems.append(f'{MANIFEST}: 读不到（{exc}）')
    else:
        checked.append(f'{MANIFEST}: 组件/动作/scheme/zygotePreloadName')
        preload = re.search(r'android:zygotePreloadName="([^"]+)"', manifest)
        if not preload:
            problems.append(f'{MANIFEST}: 没有 android:zygotePreloadName')
        elif preload.group(1) != 'com.xecpro.kernel.XecPreload':
            problems.append(
                f'{MANIFEST}: zygotePreloadName 是 `{preload.group(1)}`，'
                f'期望 `com.xecpro.kernel.XecPreload`（kernelsu_traits 管理器清单项）'
            )

        actions = re.findall(r'<action\s+android:name="([^"]+)"', manifest)
        if 'me.weishu.kernelsu.magica.LAUNCH' in actions:
            problems.append(
                f'{MANIFEST}: 仍声明 `me.weishu.kernelsu.magica.LAUNCH`'
                f'（Maple root_manager_identity 已知动作表第 4 项）'
            )
        if 'android.intent.action.USER_UNLOCKED' not in actions:
            problems.append(f'{MANIFEST}: XecBootReceiver 不再声明 USER_UNLOCKED（开机恢复会失效）')
        # BOOT_COMPLETED is deliberately not required: a BOOT_COMPLETED receiver
        # is a risk_app_components [gpi,receiver] signature.  The safe recovery
        # path is USER_UNLOCKED plus MY_PACKAGE_REPLACED on XecBootReceiver; the
        # latter covers manager updates without RECEIVE_BOOT_COMPLETED.
        if 'android.intent.action.MY_PACKAGE_REPLACED' not in actions:
            problems.append(
                f'{MANIFEST}: XecBootReceiver 不再声明 MY_PACKAGE_REPLACED（更新后恢复会失效）'
            )

        schemes = set()
        for tag in re.findall(r'<data\b[^>]*>', manifest, re.S):
            m = re.search(r'android:scheme="([^"]+)"', tag)
            if m:
                schemes.add(m.group(1))
        bad = sorted(schemes.intersection(FORBIDDEN_SCHEMES))
        if bad:
            problems.append(
                f'{MANIFEST}: 仍声明 root 管理器 scheme {bad}'
                f'（Maple root_manager_identity 的 6 个 scheme 探测）'
            )

        # 非阻断记账：组件类名还在 me.weishu.kernelsu.* 命名空间（REPORT-300 P2-1）。
        ksu_components = re.findall(
            r'<(?:activity|activity-alias|service|receiver|provider)\s+[^>]*?'
            r'android:name="(me\.weishu\.kernelsu\.[^"]+)"',
            manifest, re.S,
        )
        if ksu_components:
            notices.append(
                f'{MANIFEST}: {len(ksu_components)} 个组件的类名仍在 me.weishu.kernelsu.* '
                f'命名空间（REPORT-300 P2-1，未在 31455 修）：{", ".join(sorted(ksu_components))}'
            )

    return problems, checked, notices


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--artifacts', nargs='+', metavar='PATH',
                    help='要扫描的构建产物（.apk / .ko / xudc 等）')
    ap.add_argument('--report-only', action='store_true',
                    help='产物有命中时只打印 ::warning:: 并返回 0（清理期用）')
    ap.add_argument('--quiet', action='store_true', help='只在失败/告警时输出')
    args = ap.parse_args()

    problems, checked, notices = check_source()

    artifact_rows: list[tuple[pathlib.Path, list[tuple[str, dict[str, int]]]]] = []
    artifact_problems: list[str] = []
    if args.artifacts:
        for raw in args.artifacts:
            path = pathlib.Path(raw)
            if not path.is_file():
                artifact_problems.append(f'产物不存在：{raw}')
                continue
            artifact_rows.append((path, scan_artifact(path)))

    hits_total = sum(
        sum(row[1].values()) for _, rows in artifact_rows for row in rows
    )

    if problems or artifact_problems:
        print(f'FAIL: 检测面命名不变量被破坏，共 {len(problems) + len(artifact_problems)} 处：',
              file=sys.stderr)
        for item in problems + artifact_problems:
            print(f'  - {item}', file=sys.stderr)
        print(
            '\n这些常量就是 Maple 3.0.0 判定 KernelSU 的依据（REPORT-300 §6）：'
            '改成上游名字（kernelsu/ksud/ksu）等于把隐藏面全部作废。',
            file=sys.stderr,
        )
        return 1

    hits_total = 0
    for path, rows in artifact_rows:
        hits = sum(sum(h.values()) for _, h in rows)
        hits_total += hits
        if not rows:
            continue
        rel = path.name
        if args.report_only:
            print(f'::warning title=检测词元（非阻断）::{rel}: {hits} 处命中，'
                  f'见 REPORT-300 P0-3 记账', file=sys.stderr)
        else:
            print(f'FAIL: {rel} 里仍有 Maple 检测词元：', file=sys.stderr)
        for entry, token_hits in sorted(rows, key=lambda r: -sum(r[1].values()))[:20]:
            detail = ', '.join(f'{tok}={n}' for tok, n in sorted(token_hits.items()))
            print(f'  - {rel}!{entry}: {detail}', file=sys.stderr)

    if artifact_rows and hits_total and not args.report_only:
        print(
            '\n构建产物仍带 kernelsu|ksud|magisk|apatch 词元。先确认这些字符串'
            '是否会进入 Maple 的判定通道（REPORT-300 §6.2）；能清理就清理，'
            '不能清理就把原因写进报告，不要在这里加白名单。',
            file=sys.stderr,
        )
        return 1

    if not args.quiet:
        print(f'OK: {len(checked)} 项检测面不变量成立')
        for item in checked:
            print(f'  - {item}')
        for item in notices:
            print(f'NOTE: {item}')
        if artifact_rows:
            scanned = ', '.join(p.name for p, _ in artifact_rows)
            print(f'扫描产物：{scanned} > 命中 {hits_total} 处词元'
                  f'{"（--report-only，不阻断）" if args.report_only else ""}')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
