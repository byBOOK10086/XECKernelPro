# 远程模块签名与一键刷入边界（S-05）

日期：2026-12-16。对应审计 S-05（远程助手下载模块后只校验 `PK` 头即 root 刷入）。

## 行为

| 链接类型 | SHA-256 | XEC 发布签名 | 接收端行为 |
|---|---|---|---|
| 已签名（`#xec=…&sha256=…&sig=…`） | 必须匹配 | 必须通过内置公钥验签 | 自动下载 → 校验摘要 → 验签 → 按顺序刷入（保留音量键脚本支持） |
| 未签名 / 签名不符 / 旧版无摘要链接 | 有则校验 | 不通过或缺失 | **不自动刷入**；SHA-256 匹配时保存到公共 `Download/XECKernelRemote/`，提示用户到「模块」页手动选择安装；摘要缺失/不符直接拒绝 |

签名覆盖规范串（UTF-8，LF 换行，`plan` 为空时为空串）：

```
xec-remote-v1
<url>
<sha256 小写 hex>
<plan 原文>
```

签名算法：ECDSA P-256 + SHA-256（`SHA256withECDSA`），DER 签名做 base64url（去 `=`）后放在链接 fragment 的 `sig=`。实现见
`manager/app/src/main/java/me/weishu/kernelsu/ui/screen/remote/RemoteModuleSignature.kt` 与
`manager/app/src/main/java/me/weishu/kernelsu/ui/screen/remote/RemoteKeyPlan.kt`。

内置公钥（SPKI base64，`RemoteModuleSignature.PINNED_PUBLIC_KEY_B64`）：

```
MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEFAJ0h14SPPY4AvXgsH0LfdJxEchhJy05mPqbYOJj+bsiUWAwxy/2vpvYC1BSHVJJEFt7O7WapbUjcyii9uZ7rA==
```

## 签发

私钥**不入库**，离线保存在开发机 `_scratch/xec_remote_signing_ec_private.pem`（PKCS#8 PEM；另有备份在仓库 Actions secret `REMOTE_MODULE_SIGN_KEY`，仅供维护者恢复，不要写进代码或日志）。签发需要 Python `cryptography`（本机系统 Python 已装）：

```powershell
# 生成带签名链接（--file 自动算 sha256）
python scripts/sign_remote_module.py `
  --key C:\Users\Lenovo\Desktop\kernelSU\_scratch\xec_remote_signing_ec_private.pem `
  --file path\to\module.zip `
  --url http://42.193.123.248:5244/d/uploads/<file>.zip `
  --plan "volup=yes"

# 直接得到离线 XEC2 加密码（与管理器 codec 相同）
python scripts/sign_remote_module.py --key ... --file module.zip --url ... --code
```

- 管理器上传/离线出码流程仍会自动附加 SHA-256，但**不会**附加签名（管理器不持有私钥）；因此普通用户生成的链接在接收端只会保存到下载目录。
- 需要一键刷入时，由持有发布私钥的维护者用上面的脚本签发链接/短码后分发；XEC Hub 短码会原样保存链接 fragment，带签名链接可经 Hub 下发。

## 测试

- `RemoteIntegrityTest`：签名向量（由生产私钥签发）通过内置公钥验签；篡改 URL/摘要/脚本后验签失败；未签名链接 `verify=false`；fragment 往返保留 `sig`。
- `scripts/sign_remote_module.py` 与 Kotlin 端 canonical 串、base64url 编码一致（向量测试固定）。

## 边界与残余

- 签名保证“链接由持有 XEC 发布私钥的人签发 + 内容摘要匹配”，不保证签发内容本身无恶意；发布私钥泄露需立即轮换：重新生成密钥对、替换内置公钥并发版，旧签名随之失效。
- 没有在线撤销列表：已签发的链接在私钥轮换前持续有效。
- 未签名链接从未自动刷入；用户手动在模块页安装仍属于用户主动操作（与本地 ZIP 安装同级）。
- 该机制替代不了对分享者身份的强认证；若要按账号做权限/审计，需要 XEC Hub 服务端签发短时凭证（当前 Hub 仅保存链接与次数记录）。
