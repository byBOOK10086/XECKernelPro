# 云端链接：主页公告与 Yurikey 自动更新

管理器内置两个云端入口，改云端文件即可生效，**不需要重新发版 APK**。地址集中在
`manager/app/src/main/java/me/weishu/kernelsu/data/cloud/CloudLinks.kt`：

| 常量 | 默认地址 | 用途 |
|---|---|---|
| `ANNOUNCEMENT_URL` | `http://42.193.123.248:5244/d/announce/announcement.json` | 主页公告 |
| `YURIKEY_URL` | `http://42.193.123.248:5244/d/keybox/yurikey` | 上游 Yurikey 原箱（自动检测新一代） |
| `MERGED_KEYBOX_URL` | `http://42.193.123.248:5244/d/keybox/xec` | 合并池（当期箱 + 长期回退箱） |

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
