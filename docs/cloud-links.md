# 云端链接：主页公告与 Yurikey 自动更新

管理器内置两个云端入口，改云端文件即可生效，**不需要重新发版 APK**。地址集中在
`manager/app/src/main/java/me/weishu/kernelsu/data/cloud/CloudLinks.kt`：

| 常量 | 默认地址 | 用途 |
|---|---|---|
| `ANNOUNCEMENT_URL` | `http://42.193.123.248:5244/d/announce/announcement.json` | 主页公告 |
| `YURIKEY_URL` | `http://42.193.123.248:5244/d/keybox/yurikey` | 上游 Yurikey 原箱（自动检测新一代） |
| `MERGED_KEYBOX_URL` | `http://42.193.123.248:5244/d/keybox/xec` | 合并池（当期箱 + 长期回退箱） |

## 0. 网络与凭据策略（2026-12-16 审计 R-03）

**凭据/令牌只走 HTTPS，明文 HTTP 仅限非敏感只读镜像 GET。**

- `manager/app/src/main/res/xml/network_security_config.xml` 的
  `base-config` 已恢复为 `cleartextTrafficPermitted="false"`，不再全局放行明文。
- 唯一明文例外是精确主机 `42.193.123.248`（`includeSubdomains="false"`，无通配符）：
  用于主页公告、模块/主题索引、版本检查与已签名模块直链等**非敏感 GET**。
  该主机当前没有 HTTPS 服务，所以保留这个窄口子；它不得承载账号、口令、Bearer token 或上传凭据。
  注意：管理器侧的 keybox feed 已由 `KeyboxFeedPolicy` 强制 HTTPS（审计 R-09），
  当前 `CloudLinks.KEYBOX_URLS` 的 HTTP 镜像会被跳过并给出明确提示，直到镜像提供 HTTPS。
- 账号与上传端点必须为 HTTPS：
  - `RemoteApi`（登录、注册、`/api/me`、短码生成/兑换）只从 `BuildConfig.XEC_HUB_BASE`
    读取基址；
  - `RemoteUploader`（模块/主题/背景上传）只从 `BuildConfig.XEC_UPLOAD_BASE`
    读取基址，账号口令仍由 `XEC_UPLOAD_USER` / `XEC_UPLOAD_PASS` 在构建时注入；
  - 两者默认都是空串（未配置），并由 `RemoteEndpointPolicy.requireHttpsBase` 强制校验：
    空、`http://`、畸形地址（缺主机名、内嵌用户信息、带查询串/fragment、非法端口）都会在
    建立任何连接之前抛 `IOException`（fail closed），不会把凭据降级到明文。
  - `manager/app/build.gradle.kts` 不再给 `XEC_UPLOAD_BASE` 提供 HTTP 默认值；若外部真的注入
    非 `https://` 基址，构建期直接失败。
- **当前用户可见影响**：在服务端提供有效 HTTPS 证书并注入 `XEC_HUB_BASE` /
  `XEC_UPLOAD_BASE` 之前，**登录/注册、短码生成/兑换、文件上传不可用**，界面会显示
  “未配置/仅允许 HTTPS”的明确错误；离线 XEC2 加密码、直接链接、主页公告、
  模块/主题索引与版本检查仍可用（公告、索引与版本检查走 `42.193.123.248` 的只读 GET 例外）；
  keybox 云端自动更新/签发因 HTTP 源被 `KeyboxFeedPolicy` 拦截而暂不可用，
  内置与本地 keybox 的列出/应用不受影响（需等服务端提供 HTTPS 源）。
  远程模块助手中，用户粘贴的非白名单主机 `http://` 直链会被系统拦截；`42.193.123.248`
  上的已签名直链仍可下载。
- **残留**：服务端（XEC Hub / OpenList）目前仍只监听 HTTP；上传仍是长期账号口令机制，
  “服务端签发、短期、仅 `/uploads`、可撤销”的上传 token 尚未实现。服务端上 HTTPS 后，
  CI 应注入 HTTPS 的 `XEC_HUB_BASE` / `XEC_UPLOAD_BASE`，并移除
  `network_security_config.xml` 中 `42.193.123.248` 的明文例外。
- 守卫：`python scripts/check_network_security.py`（检查默认网络配置、明文白名单、
  RemoteApi/RemoteUploader 的 HTTPS 强制与 gradle 默认值）。

## 1. 主页公告

App 启动后进入首页时拉取一次 `ANNOUNCEMENT_URL`，同一条公告只弹一次（按 `id` 去重，
已读 id 存在 SharedPreferences `cloud_announcement/last_seen_id`）。拉取/解析失败静默
忽略，不影响首页。

公告是 UTF-8 JSON：

```json
{
  "id": "2026-12-05-cloud-channel",
  "title": "公告标题",
  "message": "正文，支持 \n 换行",
  "title_en": "Title for English locales",
  "message_en": "Body for English locales",
  "url": "https://example.com/detail",
  "published_at": "2026-12-05T11:00:00+08:00",
  "min_version_code": 31450,
  "max_version_code": 0,
  "enabled": true
}
```

- `id`：必填，改 id 才会再次弹窗；回复同 id 不会打扰用户。
- `message`：必填，纯文本展示（不渲染 HTML/Markdown）。
- `title_en` / `message_en`：可选，英文系统优先使用。
- `url`：可选，非空时弹窗显示「查看详情」。
- `min_version_code` / `max_version_code`：可选，按 `versionCode` 限制展示范围。
- `enabled`：可选，`false` 可临时撤下公告。

上传/更新（OpenList `/announce/announcement.json`）：

```
python _scratch/announcement_upload.py
```

脚本会建 `/announce` 目录、上传并回读校验；也可以直接在 OpenList 网页端覆盖该文件。
改完立即生效，用户下次冷启动即可看到；要立即重弹请更换 `id`。

## 2. Yurikey 自动更新

`KeyboxAutoUpdater`（`ui/screen/tools/KeyboxAutoUpdater.kt`）在 App 启动后进入首页时：

1. 每 6 小时至多拉取一次 `CloudLinks.KEYBOX_URLS`（合并池 + 上游 Yurikey 原箱）；
2. 复用密钥池的完整本地校验（XML 结构、私钥/证书配对、证书链、有效期）；
3. 选有效期最长且剩余 ≥3 天的箱子缓存到 `filesDir/cloud_keybox/latest.xml`；
4. **只有用户此前在「Keybox 密钥池」里手动应用过云端箱子**（记录在
   SharedPreferences `cloud_keybox_auto/user_managed`）时，才会静默应用到新箱子；
   从未应用过的用户只会自动下载/缓存，绝不会覆盖其自定义 keybox。

首次应用仍由工具页的「Keybox 密钥池」完成（需要 root / ta-enhanced CLI）；之后保持最新
全自动。所有失败静默，不影响首页。
