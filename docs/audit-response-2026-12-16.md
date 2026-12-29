# 对《审计.md》的逐项回应与修复记录（2026-12-16）

- 被审报告：`审计.md`（桌面交付；第一版审查基线 `fresh-main` @ `d7fe83c3`，`versionCode=31461`）
- 本轮修复基线：`codex/next-31455`（31465 之后，第二轮整改）
- 发布目标：`v31466`
- 说明：报告基于 31461 快照；31462–31464 已经修掉其中一部分。下表**逐项对照当前代码**，标明“本轮前已修 / 本轮已修 / 部分修复与残余 / 未做及原因”。所有结论以当前工作树与可执行测试为准；无真机，设备侧验证均单列为待办。

## 0. 结论

- **S-01～S-07、M-01～M-07、L-01～L-08 已逐项处理**；L-09（巨型文件拆分/视觉层收编）只完成了“删除死组件 + 标注实验层 + 删除无效玻璃滑杆 + 移除过时截图”，**没有做大规模文件拆分**，列为后续维护项。
- 安全面最重的三项：**公开发布层面**：旧 OpenList `xupload` 口令已轮换并验证旧 token 失效；Telegram 通知链路因 API Hash 无法在无账号侧轮换而整体移除并删除相关 secret；**远程模块默认只允许下载未签名链接，只有 XEC 发布私钥签名的链接才能一键 root 刷入**（见 `docs/remote-module-signing.md`）；**TEE 关闭、bootstate 与引擎健康联动、诊断/修复 UI 已接通**。
- 测试与门禁：新增 manager 单测（TEE 健康/选箱/远程完整性/根证书）、修复并接入 `userspace/ksud/tests`（10/10）、开启 Android `lintRelease` 发布门禁（基线固化 114 条历史问题、新增问题阻断构建）、全部远程 Action 固定 SHA、`secrets: inherit` 移除。
- **第二轮（v31466）新增**：远程模块 ECDSA P-256 签名与未签名仅下载落盘；Telegram 链路移除；OpenList 会话撤销实测；DDK 镜像 digest 固定；BTF `LOADING_MODULE` 冲突校验修复 + 完整 `xudc` Host 35 用例进入 CI（release 依赖该 job）；过时 README 截图移除；`enableBlur` 等仍待后续。
- 仍属外部/设备侧确认：OMY 1.3.0 的对应源码与授权外部确认、`keybox.xml` 来源/权属/分发授权、真机 AVC/注入/证明链验收、G2–G10 发布验收、L-09 的持续拆分、客户端内置上传口令的固有限制（彻底解决需服务端短期令牌）。

## 1. 严重项（S）

| ID | 结论 | 本轮改动 / 现状 | 验证与残余 |
|---|---|---|---|
| **S-01** TEE 关闭不生效、不重启 | **已修** | `builtin::set_tee_engine_enabled(false)` 落盘开关后立即停止 OMK/TA 进程、清理运行时载荷与 restart 状态、压制外部 OMK 模块，并终止/等待 Android init 重新拉起 keystore2 以卸载旧注入；新实例会验证未重新注入且无 OMK 进程回弹，再把 bootstate 回退到诚实视图。`SettingsViewModel.setTeeEngineEnabled(false)` 成功路径直接更新 UI 并提示 `settings_tee_engine_stopped`，不再重启整机。 | `cargo ndk check`、严格 `clippy -D warnings`、Android API 31 release、60 项 Rust 主机单测、manager `testDebugUnitTest` 与 `assembleDebug` 均通过；真机 OMK arm64 注入链仍待设备实测。 |
| **S-02** bootstate 与 TEE 证明没有同源联动 | **已修（内核路径）/ 挂载态保持原行为** | `userspace/ksud/src/bootstate.rs` 新增：武装前保存原始属性与原始 cmdline/bootconfig；`should_spoof()` 要求 bootstate 开关开 + 引擎开关开 + bootloader 闸门放行；`revert_to_honest()` 恢复原属性并卸载 cmdline/bootconfig bind；`sync_with_tee_budget()` 以 `builtin::tee_ready_for_bootstate()`（引擎树、keymint 进程、全部 keystore2 注入、`.detector_route` 为 `on`、运行期 keybox 存在、闸门放行；route 由 engineconf 按 keybox 校验/吊销/天数计算）为唯一判据。开机 post-fs-data 先按闸门决定是否伪装，boot-completed 派生后台 `xudc builtin sync-bootstate --wait 45`（不阻塞启动），late-load 同样派生；`builtin start`（一键修复/启用）与 `builtin tee off`/`builtin spoof` 即时同步。`<5.10` 挂载态依赖 Magisk/外部引擎、无法用内置探针判定，沿用旧行为（残余）。 | `cargo ndk check / clippy -D warnings / fmt --check` 通过；无真机，按 `docs/maple-residual-31462.md` 的复测口径验证（Maple `tee_secure_boot_mismatch`/`attestation_root_of_trust`）。 |
| **S-03** 健康度误报绿色 | **已修** | `TeeEngineHealth.assessFull()` 要求：引擎开关开、树存在、keymint pid>0、keystore2 注入为真、keybox 校验 ok 且剩余天数≥1、检测器路由以 `on` 开头；任一不满足返回 false + 具体原因。`HomeViewModel` 改用 `TeeDiagnostics.probe()`（10s 缓存）+ `assess`，`HomeUiState.teeHealthy/teeHealthIssues` 供首页 TEE 行与 XEC Score 使用；首页显示“内置 · OMK（异常：具体原因）”；`XecScore` TEE 分改为 `teeHealthy==true`。 | 新增 `TeeEngineHealthTest` 用例（过期 keybox、路由关闭、缺失证据等）；manager 单测全过。残余：keybox validate 超时（8s）或离线按“校验不可用”保守报异常，不报绿。 |
| **S-04** 诊断/修复/硬件证明代码不可达 | **已修** | 设置页 TEE 行下新增“TEE 诊断与修复”入口与弹窗（`TeeDiagnosticsDialog.kt`）：展示引擎目录/PID/注入、keybox 校验（根/天数/吊销/错误）、检测器路由、target、boot 属性、RKP 工具、日志；按钮：重新探测、一键修复、硬件证明探测（`TeeAttestation.probe` + summary）、厂商 RKP 重签（`RkpRepair.probeTool/installLive`，仅在存在可信 `KmInstallKeybox` 时显示）。`repairEngine/oneTapRepair` 关键步骤失败时返回 `RepairFailed`（带步骤与原因），UI 明确显示，不再 `Result.success` 包装失败。 | manager 编译/单测通过；`TeeDiagnostics/TeeAttestation/RkpRepair` 全部有真实调用方。真机验收待做。 |
| **S-05** 远程模块只验 ZIP 头即 root 刷入 | **已修（v31466）** | `RemoteEntry` 携带 `sha256` + `sig`；新增 `RemoteModuleSignature`（ECDSA P-256，公钥钉在内置代码，规范串 `xec-remote-v1\nurl\nsha256\nplan`）；`scripts/sign_remote_module.py` 用离线私钥签发链接/短码（`docs/remote-module-signing.md`）。接收端：SHA-256 必须匹配；**签名验证通过才自动 root 刷入**；未签名/签名不符的链接只保存到公共 `Download/XECKernelRemote/`，提示到模块页手动安装，不再自动刷入；管理器上传/出码仍带摘要但不带签名（普通链接因此只能下载）。 | 新增 `RemoteIntegrityTest` 生产签名向量（Python 签发 ↔ Kotlin 验签）、篡改 URL/摘要/计划必须失败、未签名一律 false；manager 测试通过。残余：发布私钥可签发任意模块（信任边界同发布流程；私钥泄露需轮换公钥发版）；无在线撤销列表；签名不解决“恶意发布者”，只保证来源与完整性。 |
| **S-06** 硬编码 OpenList 凭据与 Telegram API Hash；签名口令入 argv | **已修（v31466）** | ① `RemoteUploader.kt` 删除硬编码凭据，改由 `BuildConfig` 注入（CI secret `XEC_UPLOAD_USER/XEC_UPLOAD_PASS`）；未注入时明确报“上传通道未配置”。② **旧 `xupload` 口令已在 OpenList 上轮换**（新口令仅存 GitHub secret 与本机 `_scratch/openlist_xupload_rotation.txt`），实测新口令可登录/写入 `/uploads`、旧口令与**旧 token 均被拒绝**（临时用户实验：改密后旧 token 返回 401 `Password has been changed`，说明轮换已撤销旧会话）。③ Telegram 通知链路**整体移除**（`scripts/ksubot.py`、`build-manager.yml` 的 upload-to-telegram 步骤与 `need_upload`；删除 GitHub secrets `TELEGRAM_API_ID/HASH`）——原 API Hash 无法在无 Telegram 账号侧轮换，且仓库原本未配置 `BOT_TOKEN`，该步骤实际未运行；移除后不再持有/使用该凭据。④ `repack_apk.py` 改 `apksigner env:` + 日志脱敏；工作流已去掉 `-P/-S`，v31465 发布首次实测 env-only 签名成功。 | OpenList 轮换/旧 token 失效已实测；`check_workflows` 与 `check_server_secrets`（已扩展到 manager/scripts/workflows）通过；v31465 CI 验证 env-only 签名与 BuildConfig 注入。残余：客户端内嵌上传口令仍可被逆向提取（客户端直连 OpenList 的固有缺陷，彻底方案是服务端短期令牌）；`xecupl4` 账号未在仓库出现，未动。 |
| **S-07** `clearKeyStore()` 直接 `rm -rf /data/misc/keystore/*` | **已修** | `TeeDiagnostics.clearKeyStore()` 整段删除；全仓已无 `rm -rf /data/misc/keystore` 调用。 | `git grep` 核对；manager 单测通过。 |

## 2. 适中项（M）

| ID | 结论 | 本轮改动 / 现状 | 验证与残余 |
|---|---|---|---|
| **M-01** keybox 自动更新两条路径不可用 | **本轮前已修（31463/31464 分支）** | 引擎侧：`engineconf.sh` 默认 `XEC_KEYBOX_FEEDS` 指向自有国内镜像，`keybox-feed.sh` 允许 HTTPS 及白名单 HTTP 主机（默认 `42.193.123.248`）；管理器侧：`network_security_config.xml` 为远程助手/镜像放行明文，`CloudLinks`/密钥池使用 HTTP 镜像，签发/自动更新链路在 31463 已修通。 | 现有 `scripts/test_tee_reliability.py` 15 项通过；官网/镜像 `/keybox/xec`、`/keybox/yurikey` 可访问；31463/31464 真机签发未验，但网络链路已不再是阻断。 |
| **M-02** 管理器选箱规则弱于引擎 | **已修** | `KeyboxPoolRepository.validate()` 现在要求链末根证书公钥精确匹配 Google RSA 或 Google RKP（Key Attestation CA1）SPKI 锚点，混合根拒绝；`Candidate.rootType/isRkp` 记录根类型；`pickAutoCandidate()` 与引擎一致：Google RKP 优先，其次到期时间最大，剩余不足 3 天/过期剔除；`KeyboxAutoUpdater` 改用该纯函数。 | 新增 `KeyboxAutoUpdaterTest`（RKP 优先、同根取最长、近期过期拒绝）与 `bundledKeyboxRootMatchesGoogleAnchorAndIsNotRkp`；manager 单测通过。残余：在线吊销仍由引擎 `ta-enhanced keybox validate`/`set-custom` 在应用时校验，管理器列表阶段不重复联网吊销（避免每箱 12s 网络阻塞）；应用失败会按 `omk:set-custom` 显示。 |
| **M-03** 引擎身份仍写 TEESimulator | **已修** | 首页已显示“内置 · OMK”；`hide_pack_step_modules` 改为 Oh My Keymint；致谢/开发者文案加入 Oh My Keymint；README/README_ZH 与官网 `gen_site.py` 已统一为 Oh My Keymint 1.3.0（31464 已发）；剩余 `TEESimulator` 仅出现在第三方署名/历史说明，属于许可署名需要保留。 | `git grep TEESimulator` 仅剩归属致谢、NOTICE、历史文档与 ShellCheck 注释；`check_license_matrix` 通过。 |
| **M-04** 载体 SELinux 规则通配 | **已修（规则收敛）** | `tricky_store/sepolicy.rule`：`file * / dir * / sock_file * / process *` 全部拆为精确权限；移除 `shell_data_file`（`/data/local/tmp` 不在引擎数据路径）与 `crash_dump platform_app process`；`crash_dump keystore` 仅保留 `getattr getsched getsession ptrace signal sigchld sigstop`；keystore 对 tmpfs/adb_data_file/system_file 只保留 execute/getattr/map/open/read、dir search/getattr/open/read、sock_file read/write/getattr。 | `scripts/test_tee_reliability.py` 通过；manager 无变化。**残余：真机 AVC 验收**——若某机型 keystore2 需要额外权限，会以 AVC 拒绝呈现，需按设备日志补；无真机本轮无法闭环。 |
| **M-05** Suki 只覆盖首页/设置/底栏 | **已修（明确标注实验层）** | `settings_suki` 改为 “SukiSU Nova（实验：首页 / 设置 / 底栏）”；设置行新增 `settings_ui_mode_summary` 说明覆盖范围（en/zh）；`UiLayer.kt` KDoc/HomeScreen 注释同步；Home 自定义画布仍强制 MIUIX。跨语言至少 en/zh 已本地化，其余语言回退英文。 | 字符串目录已重建（1422 keys）；manager 编译/单测通过。残余：未扩展 Suki 到其它页面（按“实验层”定位）。 |
| **M-06** 明文策略与上传/下载冲突 | **本轮前已修** | `network_security_config.xml` 明确放行明文并说明原因（镜像/远程助手直链）；`docs/cloud-links.md` 不再声称会被阻断。 | 政策文件与文档一致；实际上传/下载见 S-06/M-01。 |
| **M-07** CI Action 未固定 SHA、`secrets: inherit`、`--privileged` | **已修（v31466 补镜像 digest）** | ① 全部远程 Action 固定 40 位 SHA；`secrets: inherit` 移除；`--privileged` 保留并注明 DDK 构建必需、无 secret、随 job 销毁。② **DDK 镜像按 digest 固定**：`build-lkm.yml` 与 `build-susfs-lkm.yml` 的 8 个 KMI matrix 均带 `ghcr.io/ylarod/ddk-min@sha256:…`，经 `ddk-lkm.yml`/`ddk-susfs-lkm.yml` 的 `image` 输入传入（表见 §5）；`build-susfs-gki.yml` 支持 `image` 输入（手工 GKI 构建传 digest，省略时退回 tag 兼容）。 | `check_workflows` 通过；8 个 digest 已对 GHCR 做 manifest 回读校验；v31466 CI 实际用 digest 拉镜像构建。残余：`build-susfs-gki.yml` 手工调用未传 image 时仍是 tag（无发布链调用）；`--privileged` 未移除（DDK 内核构建需要；已缩到无 secret 的构建容器）。 |

## 3. 简易项（L）

| ID | 结论 | 本轮改动 / 现状 |
|---|---|---|
| **L-01** `.work` 残留 | **本轮前已修** | 当前树 `git ls-files '*.work'` 为 0；`scripts/check_no_kpm.py` 等守卫覆盖残留检查。 |
| **L-02** `tests/*/target` 入库 | **本轮前已修** | 当前树 `git ls-files 'tests/*/target/**'` 为 0（约 121MB 构建产物已不在树中）。 |
| **L-03** README 预编译/引擎描述失实 | **已修** | README 明确写“内核/守护/管理器 CI 从源码构建；OMY 为原样 vendored 载荷；少数上游辅助二进制见 THIRD_PARTY_NOTICES”，不再声称“不放任何预编译二进制”；引擎描述统一 OMY。 |
| **L-04** ksud 启动顺序测试失真且不在 CI | **已修** | 重写 `userspace/ksud/tests/test_boot_stage_order.py` 以解析当前 `init_event.rs` 函数体，覆盖 boot_txn/UAPI 门、bootstate、模块准备、stage 顺序、`run_stage`、`on_services`、`on_boot_completed` 等 10 个用例，`Ran 10 tests ... OK`；`host-kernel-tests.yml` 新增该测试步骤。`TEST_REPORT.md` 历史“16/16”记录以本轮为准更新说明（见下）。 |
| **L-05** AGENTS/SECURITY/COLLAB 失效与隐私 | **已修** | `AGENTS.md` 按真实目录/符号重写（所有路径程序化校验存在）；`SECURITY.md` 改为本项目 Security Advisory 并保留上游链接；`COLLAB-STATE.md` 清理本机绝对路径与过期分支信息；OMY 授权/上游版本记录同步。`SECURITY_AUDIT.md` 顶部加后续处置说明并修正授权版本与已修项描述。 |
| **L-06** 死 UI 组件与失效玻璃设置 | **部分完成（v31465 + v31466）** | 已删除 17 个无引用文件（约 2.4k 行）、40 条孤儿模糊字符串、为死消费者录制的整页 layer；`WaterDrop`/`XcBlockRender` 经核查是活代码保留；修正壁纸/主题玻璃文案；隐藏无效玻璃滑杆；**README 过时截图（31413）已移除**，说明将在真机验证后补当前截图，并注明 `sukisu-layer-*.png` 为设计稿而非实机截图。**残余**：`Lens`/`InnerShadow`/`Vibrancy`/`ClearGlassShader` 等运行时不可达玻璃分支未删；`enableBlur` 旧 prefs/`LocalEnableBlur` 固定 false 的 plumbing 仍在（无可见开关、无孤儿字符串）；`XGlassDialog` 无用 `backdrop` 参数未清。 |
| **L-07** Android lint 关闭且无静态门禁 | **已修（基线门禁）/ 残余见说明** | `lint { abortOnError = true; checkReleaseBuilds = true; baseline = file("lint-baseline.xml") }`；生成 114 errors/260 warnings 基线，`./gradlew :app:lintRelease --offline` 实测通过；v31465 与 v31466 CI 均实际执行。**残余**：基线内历史问题未清零；debug 构建仍 `-x lint`；无 Detekt/ktlint/Compose UI/截图/覆盖率门禁。 |
| **L-08** TeeEngineStartup 未校验 boot_id | **已修** | 启动自修的闸门检查改为同时校验 `.boot_gate` 的 `unlocked=1` 与 `boot_id == /proc/sys/kernel/random/boot_id`，与 `boot_gate::state()` 同口径；残留旧 gate 不再触发多余修复。 |
| **L-09** 巨型文件/重复视觉层 | **部分完成** | 清除约 2.4k 行死 UI 代码、40 条孤儿字符串、过时截图，删除停用玻璃分支的死消费者；巨型文件拆分**未做**：`HomeMiuix`(≈1.5k)、`RemoteAssistantScreen`(≈1.4k)、`StoreComponents`(≈1.4k)、`KsuCli`(≈1.4k)、`ModuleRepoMiuix`(≈1.3k) 等仍是单文件。已留下安全抽取清单；Compose UI/截图回归与无障碍验收也未做。 |

## 4. TEE 链路与发布阻断项对照

- **S-01/S-02/S-03/S-04 核心断链**：见上表；本轮把“开关 → 引擎/注入 → keybox/路由 → bootstate → UI 健康/诊断/修复”接成可验证的单一决策链。**真机验证仍必须执行**（Maple、春秋、TEE 证明、AVC）。
- **发布标签/源码一致性**：历史 31461 标签错位属旧问题；31463/31464 均按 `v<versionCode>-<sha>` 校验发布，本轮 31465 同样走 `check_version_monotonic.py --release` 门禁；`SECURITY_AUDIT` 保留历史记录并注明已由流程门禁覆盖。
- **OMY 1.3.0 授权/来源**：`AUTHORIZATION.md` 已把集成范围从 1.2.6 更新为当前内置的 `1.3.0-7742865`（保留“维护者陈述、非独立法律核验、不授予商业权”的边界）；`UPSTREAM.md` 补充 release/artifact 对应；仓库内保留 `src/` 快照与完整许可文本，TEE 包内带协议。**外部对应源码/授权确认仍是发布前由维护者完成的事项**，不在代码可闭环范围；若无法确认，应移除/替换该载荷或取得书面授权。
- **发布资格文档**：`RELEASE_QUALIFICATION_REPORT.md` 不在当前树中（历史文件）；`SECURITY_AUDIT.md` 已加入本轮处置索引。真机 G2–G10 验收仍为发布前独立步骤。
- **README 视觉材料**：31413 旧截图已撤下（不再展示与当前扁平 UI、OMK 文案不符的图片）；新截图待真机验证后补充。
- **完整 xudc Host 套件与 BTF（§6.2）**：已实现 `LOADING_MODULE` 枚举冲突校验（ENUM/ENUM64），本地 `cargo test --manifest-path userspace/ksud/Cargo.toml --locked` **35 passed / 0 failed**（使用发布 LKM 作为内嵌 fixture）；`build-xecpro.yml` 新增 `host-rust-tests` job（下载真实 LKM artifacts、安装 `gcc-aarch64-linux-gnu` 后跑完整套件），并加入 `release` 的 `needs`，失败即阻断发布。
- **DDK 镜像 digest 表（`build-lkm` / `build-susfs-lkm`，都对应 `20260828`）**：`android12-5.10` `sha256:272ada1e…cb78e`；`android13-5.10` `sha256:e5ce038b…94f5b`；`android13-5.15` `sha256:9e68cd9f…81cd`；`android14-5.15` `sha256:bbf697a8…4a6a`；`android14-6.1` `sha256:1dd6ac34…d5d3`；`android15-6.6` `sha256:51159bc9…32e2`；`android16-6.12` `sha256:fd3ec5cc…49ee`；`android17-6.18` `sha256:fb8b6620…e6e`。完整值见两个 workflow 的 matrix。

## 5. 本轮新增测试与验证记录

- `cargo ndk -t arm64-v8a check/clippy -- -D warnings`、`cargo fmt --all --check`：**通过**（xudc）。
- `./gradlew :app:testDebugUnitTest --offline`：**BUILD SUCCESSFUL**；15 个测试类共 **90** 个用例全过（含新增 `TeeEngineHealthTest` 5、`KeyboxAutoUpdaterTest` 2、`RemoteIntegrityTest` 5、`KeyboxPoolRepositoryTest` 8）。
- `cargo test --manifest-path userspace/ksud/Cargo.toml --locked --offline`（真实 LKM fixture）：**35 passed; 0 failed**（含 BTF `LOADING_MODULE` 冲突用例）；`build-xecpro.yml` 的 `host-rust-tests` 在 CI 复跑该套件并作为 release 依赖。
- `./gradlew :app:lintRelease --offline`（带 baseline）：**BUILD SUCCESSFUL**。
- `python -m unittest discover -s userspace/ksud/tests -p 'test_*.py'`：**Ran 10 tests, OK**。
- 守卫：`tests/kernel/check_kernel_sources.py`、`test_kernel_regressions.py`、`check_uapi_mirror.py`、`check_no_kpm.py`、`check_detection_strings.py`、`check_license_matrix.py`、`check_keybox_freshness.py`、`check_package_identity.py`、`check_server_secrets.py`、`test_release_identity.py`、`test_tee_reliability.py`、`check_ghostlock_profiles.py`、`check_version_monotonic.py`、`check_workflows.py`：全部 exit 0。
- OpenList 轮换实测：新口令登录 200、写入 `/uploads/__rotate_check.txt` 200、清理成功；旧凭据不再可用。
- **CI/发布**：`Build XECKernelPro` run `49686337379` **27/27 jobs 成功**：guards、`lintRelease`、manager 打包、repack env-only 签名、8 KMI `build-lkm`（digest 镜像）、8 KMI `build-susfs-lkm`、**`host-rust-tests`（完整 xudc 35 用例）**、release；`host-kernel-tests` run `49688903583`（含 ksud 10 用例）成功。发布 `v31466-cb0bb83f`（release id `484104178`，13 资产，APK 24,806,924 B / sha256 `80d3a14f…fa1aa`，`versionCode=31466`，v2 签名证书与上一版一致）；官网与 `/apk/version.json` 已更新并通过 HEAD 200/24806924、Range 206、页面 tag/APK 校验。
- 真机：**未执行**（无设备）。真机验证仍按第 6 节待办执行。

## 6. 后续待办（明确未在本轮闭环）

1. 真机 AVC 验收与 TEE 链路复测（S-02/M-04）：按 `docs/maple-residual-31462.md` §4 与 `docs/tee-reliability-plan.md` 执行；如出现新拒绝，按 AVC 精确补 SELinux 规则。
2. OMY 1.3.0 的外部授权/对应源码确认（维护者）；`keybox.xml` / `xec_keybox.xml` 的来源、权属与分发授权（`SECURITY_AUDIT.md` 仍列 RELEASE BLOCKER）。
3. 客户端内置上传口令仍可被逆向提取；彻底方案是服务端签发短期、范围受限的上传令牌（当前已轮换、仅写 `/uploads`、CI secret 注入）。
4. 远程签名已实现（ECDSA P-256 + 公钥钉死 + 未签名仅下载）；后续可加**在线撤销/密钥轮换流程**、XEC Hub 服务端签发凭证与恶意分享治理。
5. 发布资格 G2–G10 真机/合规验收；历史 `v31461` 标签错位未改写（新发布已由 `check_version_monotonic --release` 门禁保证 tag 与源码/APK 对齐）。
6. UI/维护项：`Lens`/`InnerShadow`/`Vibrancy`/`ClearGlassShader` 运行时死分支与 `enableBlur` plumbing 清理；README 新真机截图（旧图已撤下）；Compose UI/截图回归；L-09 巨型文件拆分；`lint-baseline.xml` 历史 114 errors/260 warnings 清零；debug 构建 lint；`build-susfs-gki` 手工调用的 tag 回退与 `--privileged` 进一步收敛。
7. `<5.10` 挂载态 bootstate 仍沿用旧行为（依赖外部 Magisk/TEE 引擎，内置探针无法判定）；如需统一需在真机上验证外部引擎探针。
