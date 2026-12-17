# XECKernelPro 后端安全审计（2026-12-17 状态）

本文件最初记录 2026-12-10 / 12-11 对 31461 基线的三轮后端审计；2026-12-16 与 12-17 两版《审计.md》复核后，已按当前发布线（`codex/next-31455`，`versionCode=31468`）重写状态。历史 31461 逐包证据仍可在 git 历史与 `docs/audit-response-2026-12-16*.md` 中查到。

- 当前发布线：`codex/next-31455`，`versionCode=31468`；上一公开版 `v31467-321d0897`（2026-12-16）。
- 对应整改记录：[第二版审计回应](docs/audit-response-2026-12-16-v2.md) · [第三版审计回应](docs/audit-response-2026-12-17-v3.md)
- 第三方与许可证声明：[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) · [LICENSE-MATRIX.md](LICENSE-MATRIX.md)
- 测试证据：[TEST_REPORT.md](TEST_REPORT.md) · 未决问题：[UNRESOLVED_ISSUES.md](UNRESOLVED_ISSUES.md)

## 信任模型

| 边界 | 必须验证的属性 | 当前证据 |
| --- | --- | --- |
| 非特权进程 → 内核控制面 | 调用授权、结构体大小、用户缓冲区范围和失败语义 | UAPI 三份镜像一致。M9 的复制长度在分发器中受调用方容量约束。实机权限和兼容性矩阵待跑。 [分发器](kernel/supercall/dispatch.c) |
| 外部包 → 特权安装器 | 来源真实性、受限归档解包、安装失败后可恢复 | 模块 ID、安装锁和恢复日志已有实现。生产 ZIP 校验器 Host 回归覆盖路径穿越、链接、重复名和解压尺寸。设备端拒绝行为与失败回滚待验收。 [模块安装](userspace/ksud/src/module.rs) · [归档校验器](userspace/ksud/src/module_archive.rs) |
| 镜像写入 → 设备重启 | 备份完整、回读一致、回滚限定目标、独立救援 | 静态确认了写后回读及目标约束。纯决策测试覆盖合法刷写、A/B 槽回退、失败恢复和重试。早于 `/data` 可用的故障需独立救援。 [事务 I/O](userspace/ksud/src/boot_txn.rs) |
| 模块脚本 → 系统服务及持久化 | 最小权限、完整文件替换、锁覆盖、可审计状态 | Tricky Store 通配 SELinux 授权已收敛为具体权限集；keybox 写入共享真实 `.boot_gate` 判定、OMK 派生一致性与锁（进程内 Mutex + 引擎 flock 同一锁文件）；TA daemon 的 keybox 拉取默认关闭，运行期校验用户自管标记与 boot gate。 [SELinux 规则](userspace/ksud/builtin/tricky_store/sepolicy.rule) · [keybox 派生](userspace/ksud/src/keybox_omk.rs) |
| 远程源 → CI → 发布端 → 设备 | 固定来源、隔离发布密钥、校验分发资产、客户端拒绝无效来源 | 远程 Action 已固定 commit SHA、移除 `secrets: inherit`；上传口令不再编入 APK（运行时由用户录入，Android Keystore 加密保存），并轮换 31467 泄露口令、撤销旧会话；`check_apk_secrets.py` 在构建后扫描 APK/DEX 并接入发布门禁；`version.json` 增加 sha256，客户端跳过 prerelease。 [发布工作流](.github/workflows/build-xecpro.yml) · [服务端脚本](server/publish_site.py) |

## 当前未闭环的真实阻断（RELEASE BLOCKER）

以下 6 项属于外部授权/对应源码/独立复现证据，代码侧无法单方面闭合；在材料补齐前不应宣称“可发布 / B 级”。（31461 基线中“标签与产物源码错位”“30 项逐包 blocker 混列”“上传凭据入 APK”“TEE 证明用 DN”“TA 默认联网”等已在 31466–31468 关闭。）

1. **RELEASE BLOCKER — Oh My Keymint 外部授权与对应源码获取方式**：`third_party/OhMyKeymint/AUTHORIZATION.md` 仍是维护者陈述；GLA v4 §3/§4(4) 的完整对应源码及明确获取方式需外部确认。 [授权记录](third_party/OhMyKeymint/AUTHORIZATION.md)
2. **RELEASE BLOCKER — TA_enhanced 的 GPL-3.0 履约**：TA ZIP 仅带 `NOTICE.md`，缺独立 GPL 文本、完整对应源码入口及 WebUI 字体/资源许可说明。 [第三方声明](THIRD_PARTY_NOTICES.md)
3. **RELEASE BLOCKER — 8 个 KMI `kernelsu.ko` 的对应源码与构建关联**：需逐 KMI 对应 KernelSU 派生代码、实际 GKI/DDK 源修订、配置、补丁、符号版本与构建脚本。 [KMI 构建配方](.github/workflows/ddk-lkm.yml)
4. **RELEASE BLOCKER — APK 内第三方组件（Magisk 载荷、KPatch-Next、libsu、GhostLock、libxeccli 内嵌资产等）**：需逐项补齐准确源码修订、strip/构建配方、适用许可证与 NOTICE。 [第三方声明](THIRD_PARTY_NOTICES.md)
5. **RELEASE BLOCKER — `keybox.xml` / `xec_keybox.xml` 的来源、权属与再分发授权**：当前仅能验证字节与有效期（`check_keybox_freshness.py`：root=google、leaf 1379 天），无法证明来源合法授权。
6. **RELEASE BLOCKER — 独立签名 / 可复现构建证明**：发布字节与源码的独立重建结果尚未提交；发布签名证书 SHA-256 已记录（`fa5d8124…0ff0`），但缺独立构建证明。

## 31466 → 31468 已关闭项

| 审计项 | 状态 | 代码/证据 |
| --- | --- | --- |
| 第三版 S-1 上传账号口令硬编码进 APK DEX | **已关闭** | 轮换 `xupload` 口令（2026-12-17 21:15 CST；旧口令登录 401，新口令 200），删除 GitHub Actions 的 `XEC_UPLOAD_USER/PASS` secrets；`BuildConfig` 不再注入；Manager 设置页运行时录入，Android Keystore AES-GCM 加密保存；新增 `scripts/check_apk_secrets.py` 并在构建/发布 job 扫描 APK/DEX。31467 旧 APK 中残留的旧口令已失效。 |
| 第三版 S-2 TEE 证明用 DN、未校验 challenge/securityLevel | **已关闭** | `TeeAttestation` 以 Google / Google RKP 根 SPKI 钉扎并逐级验签；`KeyDescription` 解析 attestationChallenge 并与本次随机 challenge 常量时间比对；`TeeEngineHealth` 要求 `securityLevel ∈ {TEE, STRONGBOX}` 且 challenge/chain/SPKI 全通过；新增固定 DER/SPKI/降级单测。真机证明链仍待设备确认。 |
| 第三版 S-3 发布合规文档/版本名/NOTICE/CHANGELOG | **已关闭** | `versionName` 改为与 tag 同口径 `v<versionCode>-<short8 sha>`（`check_version_monotonic.py` 校验 Manifest versionName==tag）；本文件重写为 31468 状态；`TEST_REPORT.md`/`ARCHITECTURE.md`/`UNRESOLVED_ISSUES.md` 补 31467/31468 基线；`THIRD_PARTY_NOTICES.md` 移除不存在的 `keychain-check.apk` 并把 `fresh-main` 改为发布线；`CHANGELOG.md` 覆盖 31457–31468；`docs/remote-module-signing.md` 去掉本机 `_scratch` 路径；`check_version_monotonic.py` 支持无 `.git` 快照的内置历史表校验。 |
| 第三版 S-4 TA daemon 默认联网拉 keybox | **已关闭** | `KeyboxConfig::default().enabled=false`；`service.sh` 首次配置显式关闭并记录日志；`keybox::fetch()` 先查 `/data/adb/tricky_store/.keybox-user-managed`、再核对 `/data/adb/ksu/.boot_gate`（unlocked=1 且 boot_id 与当前一致）才允许联网/写入；`REMOTE_PRIORITY` 从 `/data/adb/.xudc_secure/remote_priority_off` 派生，安全补丁 2 小时固定默认生效；`TA_enhanced/NOTICE.md` 同步。 |
| 第三版 M-1 管理器不在 scoop / 验机 APK 缺失 | **已决定并清理** | 产品决定：管理器自身不注入（走真实 TEE 自检），`wu.keyChain.test` 验机 APK 不再随包。已从 `target.baseline.txt` 移除 `wu.keyChain.test`，从 `more-exclude.json` 移除 `com.xecpro.kernel`，删除死代码 `addVerifierToTarget` / `setRemotePriority` 与 `target_autofill.sh`，更新文档/守卫。 |
| 第三版 M-2 exec 策略重启重放窗口 / UI 假成功 / 文案 | **已关闭（设备待验）** | `XecBootReceiver`/`BootCompletedReceiver` 在 `USER_UNLOCKED` 与 `MY_PACKAGE_REPLACED` 后台重放 `ExecPolicyStore.pushAll` + `UtsSpoofStore.pushAll`；`set()` 改为先推内核成功再写 prefs；`AppProfileScreen` 仅 `ok==true` 才显示已限制；`exec_policy.h`/`AppProfileMiuix`/strings 改为“含 `/` 必须绝对路径逐字节匹配；否则 basename（PATH）”；受限安全选项移除 `-p/--preserve-environment`。 |
| 第三版 M-3 自动 keybox 更新失败只尝试一次 | **已关闭** | `KeyboxAutoUpdater` 仅在成功检查后置 `checkedThisProcess`；FeedBlocked/Skipped/Failed 可重试（失败保留 30 分钟退避），测试覆盖拦截后重试、gate 延迟后重试、失败窗口、成功写 last_check。 |
| 第三版 M-4 更新通道缺摘要 / prerelease | **部分关闭** | `version.json` 新增 `sha256`（来自 Release digest）；`Downloader` 解析 sha256、`pickLatestApk` 跳过 prerelease；更新弹窗展示来源/摘要；下载校验与 HTTPS 站点仍受服务端限制（见下）。 |
| 第三版 M-6 keybox 跨进程锁 / 公开无 gate 入口 | **部分关闭** | `applyBytes`/`installOmkCopy` 收敛为私有/事务内路径并复核 gate；删除无调用者的公开 `installOmkCopy`；Manager 事务 shell 使用与引擎相同的 `/data/adb/tricky_store/.keybox-update.lock` flock；跨进程并发真机压测待做。 |
| 第三版 M-8 CI 触发与守卫覆盖 | **已关闭** | clippy/rustfmt/shellcheck 增加 `codex/next-31455` 触发；`host-kernel-tests` 增加 tee reliability、keybox freshness、server secrets、uapi mirror、workflows、APK secret scan 等步骤；lint baseline 注释与真实数量对齐。 |
| 第二版 R-01～R-20 | **已关闭或按原回应保留残余** | 见 [第二版审计回应](docs/audit-response-2026-12-16-v2.md) 与 [第三版审计回应](docs/audit-response-2026-12-17-v3.md) 的逐项表；R-08/R-09 的“证明挑战/默认不联网”结论在 31467 时点不完整，已在 31468 修正（本文件与 v3 文档为准）。 |
| 31461 基线历史项：Action 固定 SHA、`secrets: inherit`、Tee SELinux 规则收敛、OMY 授权版本对齐 | **已关闭** | 见 git 历史与 [第一版回应](docs/audit-response-2026-12-16.md)。 |

## 仍待设备/外部验证（不计入已通过）

- **真机**：R-01/R-02 受限 `su -c` 与失败 kill、R-05 bootstate 时序、R-06 gate、R-08 证明挑战、R-12 挂载态 su 并发、R-14 late-load hide、R-04 OMK 读取链、M-2 重启重放、M-6 跨进程锁、S-4 TA daemon 行为。
- **8 个 KMI 内核编译**：已由 CI 构建成功，行为仍需设备确认。
- **服务端 HTTPS（M-7）**：XEC Hub(:8010) / OpenList(:5244) 仍仅 HTTP，无证书/域名。R-03/R-09 失败关闭使在线登录、短码、上传、云端 keybox 刷新保持不可用；`version.json` 为 HTTP 但新增 sha256，客户端校验并跳过 prerelease。需服务端上 HTTPS 并注入 `XEC_HUB_BASE`/`XEC_UPLOAD_BASE` 后恢复。
- **M-5 UI/无障碍测试与截图**：无 androidTest/Compose 测试与 31467/31468 真机截图；需设备/模拟器补足。
- **L-1 死代码清理 / L-2 su 环境 / L-3 缓存失效 / L-7 blur 残留**：见 [第三版审计回应](docs/audit-response-2026-12-17-v3.md) 的逐项状态。
- **OMY / TA / KMI / keybox / APK 第三方组件**：见上节 6 项 RELEASE BLOCKER。

## 验证记录（本机与 CI）

- Manager：`:app:testDebugUnitTest`（数量见 TEST_REPORT）与 `:app:lintRelease` 通过；新增 S-1/S-2/M-3/M-4 单测。
- 守卫：`check_workflows.py`、`check_server_secrets.py`、`check_network_security.py`、`check_apk_secrets.py`（对 31467 旧包应失败、新包通过）、`check_keybox_freshness.py`、`test_tee_reliability.py`、`test_kernel_regressions.py`、`check_uapi_mirror.py`、`check_license_matrix.py`、`check_package_identity.py`、`check_version_monotonic.py`、`test_release_identity.py`。
- 发布：`Build XECKernelPro` 31468 run 及 27/27 jobs 结果见 [第三版审计回应](docs/audit-response-2026-12-17-v3.md)。
