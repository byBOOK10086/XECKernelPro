#!/usr/bin/env python3
"""守卫：管理器默认网络配置不得全局允许明文，凭据端点必须 HTTPS（审计 R-03）。

背景：31465 曾为解决镜像/远程助手走 HTTP 的问题，把
`network_security_config.xml` 改成全局 `cleartextTrafficPermitted="true"`，
同时 RemoteApi / RemoteUploader 硬编码 `http://` 端点，导致账号密码、30 天 Bearer
token 与上传账号口令在明文 HTTP 上传输。这个守卫把修复钉死：

  1. `network_security_config.xml` 的 `base-config` 必须显式
     `cleartextTrafficPermitted="false"`；`AndroidManifest.xml` 必须引用该配置。
  2. `cleartextTrafficPermitted="true"` 只允许出现在 `<domain-config>` 中，且
     `<domain>` 必须是精确主机（禁止通配符/子域）、`includeSubdomains` 不为 true；
     白名单只允许 42.193.123.248（非敏感只读镜像 GET，不承载账号/口令/Bearer/上传凭据）。
  3. `RemoteApi.kt` / `RemoteUploader.kt` 不得硬编码明文 `http://` 地址；每个
     `URL(...)` 所在函数必须先经过 `RemoteEndpointPolicy` 的 HTTPS 校验，且策略只接受
     https scheme。
  4. `manager/app/build.gradle.kts` 不得把 `XEC_HUB_BASE` / `XEC_UPLOAD_BASE`
     默认成明文 HTTP（两者都必须由 `injectedProperty` 注入，默认空 = 未配置 fail closed）。

失败时打印具体文件/行号并返回非零；通过时只打印一行 OK。
"""
from __future__ import annotations

import pathlib
import re
import sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[1]

NSC = 'manager/app/src/main/res/xml/network_security_config.xml'
MANIFEST = 'manager/app/src/main/AndroidManifest.xml'
REMOTE_API = 'manager/app/src/main/java/me/weishu/kernelsu/ui/screen/remote/RemoteApi.kt'
REMOTE_UPLOADER = 'manager/app/src/main/java/me/weishu/kernelsu/ui/screen/remote/RemoteUploader.kt'
GRADLE = 'manager/app/build.gradle.kts'

ANDROID_NS = '{http://schemas.android.com/apk/res/android}'
CLEARTEXT = 'cleartextTrafficPermitted'

# 明文只允许这一个非敏感镜像主机；精确匹配，不允许子域/通配符/端口。
ALLOWED_CLEARTEXT_HOSTS = {'42.193.123.248'}

# 函数内构造 URL(...) 之前必须出现的 HTTPS 策略调用（只认会抛异常/失败关闭的校验；
# 布尔判断 isHttpsBase(...) 不能单独作为放行依据）。
HTTPS_GUARD_TOKENS = (
    'requireHttpsBase(',
    'requireUploadConfig(',
    'requireConfigured()',
    'requireBase()',
)

REMOTE_API_REQUIRED = (
    'BuildConfig.XEC_HUB_BASE',
    'object RemoteEndpointPolicy',
    'private const val HTTPS_SCHEME = "https"',
    'HTTPS_SCHEME.equals(uri.scheme',
    'fun requireBase(): String',
)

REMOTE_API_ENTRY_POINTS = ('register', 'login', 'me', 'share', 'redeem')

REMOTE_UPLOADER_REQUIRED = (
    'BuildConfig.XEC_UPLOAD_BASE',
    # S-1：上传账号/口令改为运行时设置（UploadCredentials），不再有 BuildConfig 字段。
    'UploadCredentials',
    'RemoteEndpointPolicy.requireHttpsBase',
    'RemoteEndpointPolicy.isHttpsBase',
)


def _attr(elem: ET.Element, name: str) -> str | None:
    return elem.attrib.get(name, elem.attrib.get(ANDROID_NS + name))


def _read_xml(root: pathlib.Path, rel: str) -> tuple[ET.Element | None, str | None]:
    try:
        return ET.parse(root / rel).getroot(), None
    except (OSError, ET.ParseError) as exc:
        return None, f'{rel}: 读不到或不是合法 XML（{exc}）'


def check_network_config(root: pathlib.Path) -> list[str]:
    problems: list[str] = []
    nsc, err = _read_xml(root, NSC)
    if err is not None:
        return [err]
    assert nsc is not None
    if nsc.tag != 'network-security-config':
        return [f'{NSC}: 根元素不是 network-security-config']

    base_configs = [e for e in nsc if e.tag == 'base-config']
    if not base_configs:
        problems.append(f'{NSC}: 缺少 <base-config cleartextTrafficPermitted="false">')
    for base in base_configs:
        value = _attr(base, CLEARTEXT)
        if value is None or value.strip().lower() != 'false':
            problems.append(
                f'{NSC}: base-config cleartextTrafficPermitted 必须显式为 "false"（实际 {value!r}）'
            )

    for elem in nsc.iter():
        value = _attr(elem, CLEARTEXT)
        if value is None or value.strip().lower() != 'true':
            continue
        if elem.tag == 'base-config':
            problems.append(f'{NSC}: 禁止全局明文（base-config 不得为 true）')
            continue
        if elem.tag != 'domain-config':
            problems.append(f'{NSC}: <{elem.tag}> 不允许开启明文')
            continue
        domains = [d for d in elem if d.tag == 'domain']
        if not domains:
            problems.append(f'{NSC}: 明文 domain-config 必须显式列出精确 <domain>')
        for domain in domains:
            host = (domain.text or '').strip().lower()
            include_sub = _attr(domain, 'includeSubdomains')
            if not host:
                problems.append(f'{NSC}: <domain> 为空')
            elif '*' in host or host.startswith('.') or '/' in host or ':' in host:
                problems.append(f'{NSC}: 明文 <domain> 不得是通配符/子域/URL 形式：{host!r}')
            elif include_sub is not None and include_sub.strip().lower() != 'false':
                problems.append(f'{NSC}: 明文 <domain> 必须 includeSubdomains="false"：{host!r}')
            elif host not in ALLOWED_CLEARTEXT_HOSTS:
                problems.append(
                    f'{NSC}: 明文 <domain> {host!r} 不在允许清单 {sorted(ALLOWED_CLEARTEXT_HOSTS)} 中'
                )
    return problems


def check_manifest(root: pathlib.Path) -> list[str]:
    manifest, err = _read_xml(root, MANIFEST)
    if err is not None:
        return [err]
    assert manifest is not None
    application = manifest.find('application')
    ref = _attr(application, 'networkSecurityConfig') if application is not None else None
    if ref != '@xml/network_security_config':
        return [
            f'{MANIFEST}: application 必须引用 android:networkSecurityConfig='
            f'"@xml/network_security_config"（实际 {ref!r}）'
        ]
    return []


def check_remote_source(root: pathlib.Path, rel: str, required: tuple[str, ...]) -> list[str]:
    problems: list[str] = []
    try:
        text = (root / rel).read_text(encoding='utf-8')
    except OSError as exc:
        return [f'{rel}: 读不到（{exc}）']

    for lineno, line in enumerate(text.splitlines(), 1):
        if 'http://' in line:
            problems.append(f'{rel}:{lineno}: 硬编码明文 http:// 地址（凭据端点禁止明文）')
    for token in required:
        if token not in text:
            problems.append(f'{rel}: 缺少必需内容 `{token}`（凭据端点必须强制 HTTPS）')

    # 每个 URL(...) 构造所在函数必须先经过 HTTPS 策略校验，不能绕过策略直接开连接。
    for match in re.finditer(r'\bURL\(', text):
        line_no = text.count('\n', 0, match.start()) + 1
        fn_start = text.rfind('fun ', 0, match.start())
        segment = text[fn_start:match.start()] if fn_start >= 0 else text[:match.start()]
        if not any(token in segment for token in HTTPS_GUARD_TOKENS):
            problems.append(f'{rel}:{line_no}: URL(...) 所在函数没有先经过 HTTPS 策略校验')
    return problems


def _function_body(text: str, name: str) -> str | None:
    """粗略取出顶层 `fun <name>(...) { ... }` 的函数体（按花括号配平；本仓函数体足够简单）。"""
    match = re.search(r'\bfun\s+' + re.escape(name) + r'\s*\(', text)
    if match is None:
        return None
    start = text.find('{', match.end())
    if start < 0:
        return None
    depth = 0
    for index in range(start, len(text)):
        char = text[index]
        if char == '{':
            depth += 1
        elif char == '}':
            depth -= 1
            if depth == 0:
                return text[start:index + 1]
    return None


def check_hub_entry_points(root: pathlib.Path) -> list[str]:
    """所有 Hub 对外接口在组装 JSON / 建连接之前必须先调用 requireBase()（失败关闭）。"""
    problems: list[str] = []
    try:
        text = (root / REMOTE_API).read_text(encoding='utf-8')
    except OSError as exc:
        return [f'{REMOTE_API}: 读不到（{exc}）']
    for name in REMOTE_API_ENTRY_POINTS:
        body = _function_body(text, name)
        if body is None:
            problems.append(f'{REMOTE_API}: 找不到接口函数 {name}()')
            continue
        guard_pos = body.find('requireBase()')
        if guard_pos < 0:
            problems.append(f'{REMOTE_API}: {name}() 未先调用 requireBase() 校验 HTTPS 基址')
            continue
        for token in ('JSONObject(', 'JSONArray(', 'post('):
            pos = body.find(token)
            if 0 <= pos < guard_pos:
                problems.append(
                    f'{REMOTE_API}: {name}() 在 requireBase() 之前就执行 {token}（未失败关闭）'
                )
    return problems


def check_gradle(root: pathlib.Path) -> list[str]:
    problems: list[str] = []
    try:
        text = (root / GRADLE).read_text(encoding='utf-8')
    except OSError as exc:
        return [f'{GRADLE}: 读不到（{exc}）']

    for lineno, line in enumerate(text.splitlines(), 1):
        if 'http://' in line:
            problems.append(f'{GRADLE}:{lineno}: 构建脚本不得出现明文 http:// 默认值或地址')
        lowered = line.lower()
        if ('xec_hub_base' in lowered or 'xec_upload_base' in lowered) and 'ifempty' in lowered:
            problems.append(
                f'{GRADLE}:{lineno}: XEC_HUB_BASE / XEC_UPLOAD_BASE 不得用 ifEmpty 回落到默认地址'
            )
    for name in ('XEC_HUB_BASE', 'XEC_UPLOAD_BASE'):
        if f'injectedProperty("{name}")' not in text:
            problems.append(
                f'{GRADLE}: {name} 必须由 injectedProperty 读取（默认空 = 未配置，仅接受 HTTPS）'
            )
        if f'buildConfigField("String", "{name}"' not in text:
            problems.append(f'{GRADLE}: 缺少 buildConfigField("{name}") 注入')
    return problems


def check(root: pathlib.Path) -> list[str]:
    problems: list[str] = []
    problems += check_network_config(root)
    problems += check_manifest(root)
    problems += check_remote_source(root, REMOTE_API, REMOTE_API_REQUIRED)
    problems += check_hub_entry_points(root)
    problems += check_remote_source(root, REMOTE_UPLOADER, REMOTE_UPLOADER_REQUIRED)
    problems += check_gradle(root)
    return problems


def main() -> int:
    problems = check(ROOT)
    if problems:
        print('FAIL: network security guard failed:', file=sys.stderr)
        for item in problems:
            print('  - ' + item, file=sys.stderr)
        return 1
    print(
        'OK: base cleartext disabled; cleartext only for non-sensitive GET mirror '
        '42.193.123.248; credential endpoints require HTTPS'
    )
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
