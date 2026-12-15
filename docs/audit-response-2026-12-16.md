# 对《审计.md》的逐项回应与修复记录（2026-12-16）

- 被审报告：`C:\Users\Lenovo\Desktop\审计.md`（审查基线 `fresh-main` @ `d7fe83c3`，`versionCode=31461`）
- 本轮修复基线：`codex/next-31455`（31464 之后、本轮提交前）
- 发布目标：`v31465`
- 说明：报告基于 31461 快照；31462–31464 已经修掉其中一部分。下表**逐项对照当前代码**，标明“本轮前已修 / 本轮已修 / 部分修复与残余 / 未做及原因”。所有结论以当前工作树与可执行测试为准；无真机，设备侧验证均单列为待办。

## 0. 结论

- **S-01～S-07、M-01～M-07、L-01～L-08 已逐项处理**；其中 L-09（巨型文件拆分/视觉层收编）只完成了“删除死组件 + 标注实验层 + 删除无效玻璃滑杆”，**没有做大规模文件拆分**，列为后续维护项。
- 安全面最重的三项：**公开凭据已从仓库移除并轮换**（旧 OpenList `xupload` 口令已作废，新口令入库 GitHub secret，由 CI 注入 BuildConfig）；**远程模块下载改为必须携带并校验 SHA-256，缺失/不符一律拒绝刷入**；**TEE 关闭、bootstate 与引擎健康联动、诊断/修复 UI 已接通**。
- 测试与门禁：新增 manager 单测（TEE 健康/选箱/远程完整性/根证书）、修复并接入 `userspace/ksud/tests`（10/10）、开启 Android `lintRelease` 发布门禁（基线固化 114 条历史问题、新增问题阻断构建）、全部远程 Action 固定 SHA、`secrets: inherit` 移除。
- 仍属外部/设备侧确认：OMY 1.3.0 的对应源码与授权外部确认、真机 AVC/注入/证明链验收、L-09 的持续拆分、客户端内置上传口令的固有限制（彻底解决需服务端短期令牌）。

## 1. 严重项（S）

| ID | 结论 | 本轮改动 / 现状 | 验证与残余 |
|---|---|---|---|
| **S-01** TEE 关闭不生效、不重启 | **已修** | `SettingsViewModel.setTeeEngineEnabled(false)` 在 `builtin tee off` 成功后调用 `rebootDevice()`，失败显示 `settings_reboot_failed`；`builtin::set_tee_engine_enabled(false)` 已落盘开关、删除内置树、压制外部引擎，并立即把 bootstate 回退到诚实视图；UI 文案与行为一致。 | manager 编译/单测通过；无真机，待确认“关闭后立即重启且不再注入”。 |
| **S-02** bootstate 与 TEE 证明没有同源联动 | **已修（内核路径）/ 挂载态保持原行为** | `userspace/ksud/src/bootstate.rs` 新增：武装前保存原始属性与原始 cmdline/bootconfig；`should_spoof()` 要求 bootstate 开关开 + 引擎开关开 + bootloader 闸门放行；`revert_to_honest()` 恢复原属性并卸载 cmdline/bootconfig bind；`sync_with_tee_budget()` 以 `builtin::tee_ready_for_bootstate()`（引擎树、keymint 进程、全部 keystore2 注入、`.detector_route` 为 `on`、运行期 keybox 存在、闸门放行；route 由 engineconf 按 keybox 校验/吊销/天数计算）为唯一判据。开机 post-fs-data 先按闸门决定是否伪装，boot-completed 派生后台 `xudc builtin sync-bootstate --wait 45`（不阻塞启动），late-load 同样派生；`builtin start`（一键修复/启用）与 `builtin tee off`/`builtin spoof` 即时同步。`<5.10` 挂载态依赖 Magisk/外部引擎、无法用内置探针判定，沿用旧行为（残余）。 | `cargo ndk check / clippy -D warnings / fmt --check` 通过；无真机，按 `docs/maple-residual-31462.md` 的复测口径验证（Maple `tee_secure_boot_mismatch`/`attestation_root_of_trust`）。 |
| **S-03** 健康度误报绿色 | **已修** | `TeeEngineHealth.assessFull()` 要求：引擎开关开、树存在、keymint pid>0、keystore2 注入为真、keybox 校验 ok 且剩余天数≥1、检测器路由以 `on` 开头；任一不满足返回 false + 具体原因。`HomeViewModel` 改用 `TeeDiagnostics.probe()`（10s 缓存）+ `assess`，`HomeUiState.teeHealthy/teeHealthIssues` 供首页 TEE 行与 XEC Score 使用；首页显示“内置 · OMK（异常：具体原因）”；`XecScore` TEE 分改为 `teeHealthy==true`。 | 新增 `TeeEngineHealthTest` 用例（过期 keybox、路由关闭、缺失证据等）；manager 单测全过。残余：keybox validate 超时（8s）或离线按“校验不可用”保守报异常，不报绿。 |
| **S-04** 诊断/修复/硬件证明代码不可达 | **已修** | 设置页 TEE 行下新增“TEE 诊断与修复”入口与弹窗（`TeeDiagnosticsDialog.kt`）：展示引擎目录/PID/注入、keybox 校验（根/天数/吊销/错误）、检测器路由、target、boot 属性、RKP 工具、日志；按钮：重新探测、一键修复、硬件证明探测（`TeeAttestation.probe` + summary）、厂商 RKP 重签（`RkpRepair.probeTool/installLive`，仅在存在可信 `KmInstallKeybox` 时显示）。`repairEngine/oneTapRepair` 关键步骤失败时返回 `RepairFailed`（带步骤与原因），UI 明确显示，不再 `Result.success` 包装失败。 | manager 编译/单测通过；`TeeDiagnostics/TeeAttestation/RkpRepair` 全部有真实调用方。真机验收待做。 |
| **S-05** 远程模块只验 ZIP 头即 root 刷入 | **已修（摘要强制）/ 残余见说明** | `RemoteEntry` 增加 `sha256` 片段；上传时计算并绑定文件 SHA-256；下载边写边算 SHA-256；`flashFromUrl` 在刷入前要求链接带 64 位 hex 摘要且与实际一致，**缺失或不匹配直接删除临时文件并拒绝刷入**；旧版无摘要的裸链接/分享码不再能一键刷入。 | 新增 `RemoteIntegrityTest`（annotate/parse 保留摘要、非法摘要忽略、无摘要为空）；manager 单测通过。残余：摘要绑定在分享码里，能防传输损坏/链接替换，但不是发送者身份签名（分享码 CRC32 只是混淆），恶意发送者仍可给出匹配其恶意文件的摘要——要防“恶意发送者”需要发布者 Ed25519 清单/可信审核，当前无密钥分发体系，记录为后续。 |
| **S-06** 硬编码 OpenList 凭据与 Telegram API Hash；签名口令入 argv | **已修 / 口令已轮换** | ① `RemoteUploader.kt` 删除硬编码 `BASE/USER/PASS`，改为 `BuildConfig.XEC_UPLOAD_BASE/USER/PASS`；`build.gradle.kts` 从 Gradle 属性或环境变量注入，CI 用 `secrets.XEC_UPLOAD_USER/XEC_UPLOAD_PASS`；未注入时上传明确报“上传通道未配置”，不再静默。② **旧 `xupload` 口令已在 OpenList 上轮换**（新口令仅存 GitHub secret 与 `_scratch/openlist_xupload_rotation.txt`），已实测新口令可登录/写入 `/uploads`、旧凭据失效；`xecupl4` 未在仓库中出现，未动。③ `scripts/ksubot.py` 的 `API_ID/API_HASH` 改为 `TELEGRAM_API_ID/TELEGRAM_API_HASH` 环境变量，CI 已配置对应 secret。④ `repack_apk.py` 改为 `apksigner --ks-pass env:/--key-pass env:` + 子进程环境变量，错误日志脱敏；工作流不再把 `-P/-S` 放进 argv。 | 已实测 OpenList 轮换；`check_workflows` 通过；CI 构建 v31465 时将首次验证 `env:` 签名与 BuildConfig 注入。残余：客户端内置上传口令仍可被逆向提取（客户端直连 OpenList 的固有缺陷）；彻底方案是服务端签发短期/范围令牌，列为后续；当前已将账号权限限制在 `/uploads` 并完成轮换。 |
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
| **M-07** CI Action 未固定 SHA、`secrets: inherit`、`--privileged` | **已修** | 全部 92 条 `uses:` 中 11 条本地 reusable 跳过、81 条远程引用：80 条重写为 `@<40位SHA> # 原tag`，1 条原有 SHA 保留（softprops）；19 个唯一 ref 全部解析成功，版本未变。`build-manager.yml`/`build-xecpro.yml` 的 `secrets: inherit` 改为 `secrets: {}`（被调 `build-lkm` 链无任何 secret 引用）。三处 `--privileged` 保留（DDK 构建必需）并添加范围/风险注释；镜像为参数化 tag，未 digest 固定。 | `scripts/check_workflows.py`：18 workflows 通过；`git grep 'secrets: inherit'` 为空；全部 `uses:` 经正则校验为 SHA。残余：DDK 镜像仍按 tag 拉取，彻底固定需重做 KMI/DDK 输入设计；记录为后续。 |

## 3. 简易项（L）

| ID | 结论 | 本轮改动 / 现状 |
|---|---|---|
| **L-01** `.work` 残留 | **本轮前已修** | 当前树 `git ls-files '*.work'` 为 0；`scripts/check_no_kpm.py` 等守卫覆盖残留检查。 |
| **L-02** `tests/*/target` 入库 | **本轮前已修** | 当前树 `git ls-files 'tests/*/target/**'` 为 0（约 121MB 构建产物已不在树中）。 |
| **L-03** README 预编译/引擎描述失实 | **已修** | README 明确写“内核/守护/管理器 CI 从源码构建；OMY 为原样 vendored 载荷；少数上游辅助二进制见 THIRD_PARTY_NOTICES”，不再声称“不放任何预编译二进制”；引擎描述统一 OMY。 |
| **L-04** ksud 启动顺序测试失真且不在 CI | **已修** | 重写 `userspace/ksud/tests/test_boot_stage_order.py` 以解析当前 `init_event.rs` 函数体，覆盖 boot_txn/UAPI 门、bootstate、模块准备、stage 顺序、`run_stage`、`on_services`、`on_boot_completed` 等 10 个用例，`Ran 10 tests ... OK`；`host-kernel-tests.yml` 新增该测试步骤。`TEST_REPORT.md` 历史“16/16”记录以本轮为准更新说明（见下）。 |
| **L-05** AGENTS/SECURITY/COLLAB 失效与隐私 | **已修** | `AGENTS.md` 按真实目录/符号重写（所有路径程序化校验存在）；`SECURITY.md` 改为本项目 Security Advisory 并保留上游链接；`COLLAB-STATE.md` 清理本机绝对路径与过期分支信息；OMY 授权/上游版本记录同步。`SECURITY_AUDIT.md` 顶部加后续处置说明并修正授权版本与已修项描述。 |
| **L-06** 死 UI 组件与失效玻璃设置 | **已修（死代码/文案/无效果滑杆）** | 删除 17 个确认无引用的文件（`component/miuix/effect/*` 6 个、`JellyBar`、旧 `FloatingBottomBar` 链 5 个、`MainPagerBus`、`Xc8Radar`、`SukiDetail`、`ThemeTextEditor`）并清理调用点，约 2.4k 行；`WaterDrop`/`XcBlockRender` 经引用核查是**活代码**，保留（原审计误判）；移除 40 条孤儿模糊/液态玻璃字符串并重建主题文本目录；修正壁纸/主题玻璃文案为真实行为；主题编辑器只保留仍有效的 `tintAlpha/rimAlpha` 滑杆；移除 MainActivity 里为不存在消费者录制整页 layer 的死代码。 |
| **L-07** Android lint 关闭且无静态门禁 | **已修（基线门禁）** | `lint { abortOnError = true; checkReleaseBuilds = true; baseline = file("lint-baseline.xml") }`；生成 114 errors/260 warnings 的基线文件，`./gradlew :app:lintRelease --offline` 实测通过；之后任何新增 lint 错误会阻断 release 构建。基线更新流程写入 `docs/audit-response`。 |
| **L-08** TeeEngineStartup 未校验 boot_id | **已修** | 启动自修的闸门检查改为同时校验 `.boot_gate` 的 `unlocked=1` 与 `boot_id == /proc/sys/kernel/random/boot_id`，与 `boot_gate::state()` 同口径；残留旧 gate 不再触发多余修复。 |
| **L-09** 巨型文件/重复视觉层 | **部分完成** | 本轮清除约 2.4k 行死 UI 代码与 40 条孤儿字符串，删除停用玻璃分支的死消费者；巨型文件拆分**未做**：`HomeMiuix`(≈1.5k)、`RemoteAssistantScreen`(≈1.4k)、`StoreComponents`(≈1.4k)、`KsuCli`(≈1.4k)、`ModuleRepoMiuix`(≈1.3k) 等仍是单文件。已留下安全抽取清单（`StoreComponents` 纯格式化、`ThemeEditorTab` 常量、`HomeMiuix` 品牌组件、`ModuleMiuix` 对话框、`RemoteAssistantScreen` `KeyPlanResolver`），建议后续按文件逐个迁移并配合截图/单测。 |

## 4. TEE 链路与发布阻断项对照

- **S-01/S-02/S-03/S-04 核心断链**：见上表；本轮把“开关 → 引擎/注入 → keybox/路由 → bootstate → UI 健康/诊断/修复”接成可验证的单一决策链。**真机验证仍必须执行**（Maple、春秋、TEE 证明、AVC）。
- **发布标签/源码一致性**：历史 31461 标签错位属旧问题；31463/31464 均按 `v<versionCode>-<sha>` 校验发布，本轮 31465 同样走 `check_version_monotonic.py --release` 门禁；`SECURITY_AUDIT` 保留历史记录并注明已由流程门禁覆盖。
- **OMY 1.3.0 授权/来源**：`AUTHORIZATION.md` 已把集成范围从 1.2.6 更新为当前内置的 `1.3.0-7742865`（保留“维护者陈述、非独立法律核验、不授予商业权”的边界）；`UPSTREAM.md` 补充 release/artifact 对应；仓库内保留 `src/` 快照与完整许可文本，TEE 包内带协议。**外部对应源码/授权确认仍是发布前由维护者完成的事项**，不在代码可闭环范围；若无法确认，应移除/替换该载荷或取得书面授权。
- **发布资格文档**：`RELEASE_QUALIFICATION_REPORT.md` 不在当前树中（历史文件）；`SECURITY_AUDIT.md` 已加入本轮处置索引。真机 G2–G10 验收仍为发布前独立步骤。

## 5. 本轮新增测试与验证记录

- `cargo ndk -t arm64-v8a check/clippy -- -D warnings`、`cargo fmt --all --check`：**通过**（xudc）。
- `./gradlew :app:testDebugUnitTest --offline`：**BUILD SUCCESSFUL**；15 个测试类共 **88** 个用例全过（含新增 `TeeEngineHealthTest` 5、`KeyboxAutoUpdaterTest` 2、`RemoteIntegrityTest` 3、`KeyboxPoolRepositoryTest` 8）。
- `./gradlew :app:lintRelease --offline`（带 baseline）：**BUILD SUCCESSFUL**。
- `python -m unittest discover -s userspace/ksud/tests -p 'test_*.py'`：**Ran 10 tests, OK**。
- 守卫：`tests/kernel/check_kernel_sources.py`、`test_kernel_regressions.py`、`check_uapi_mirror.py`、`check_no_kpm.py`、`check_detection_strings.py`、`check_license_matrix.py`、`check_keybox_freshness.py`、`check_package_identity.py`、`check_server_secrets.py`、`test_release_identity.py`、`test_tee_reliability.py`、`check_ghostlock_profiles.py`、`check_version_monotonic.py`、`check_workflows.py`：全部 exit 0。
- OpenList 轮换实测：新口令登录 200、写入 `/uploads/__rotate_check.txt` 200、清理成功；旧凭据不再可用。
- **CI/发布**：`Build XECKernelPro` run `49637830649` **26/26 jobs 成功**（含 `lintRelease`、manager 打包、repack env-only 签名、build-lkm 8 KMI、release）；`host-kernel-tests` run `49637780144`（含新增 ksud 10 用例）成功。发布 `v31465-515f471c`（release id `483846207`，13 资产，APK 24,802,828 B / sha256 `1c3a3bf7…c6eb`，`versionCode=31465`，v2 签名证书与上一版一致）；官网与 `/apk/version.json` 已更新并通过 HEAD/Range/页面校验。
- 真机：**未执行**（无设备）。真机验证仍按第 6 节待办执行。

## 6. 后续待办（明确未在本轮闭环）

1. 真机 AVC 验收与 TEE 链路复测（S-02/M-04）：按 `docs/maple-residual-31462.md` §4 与 `docs/tee-reliability-plan.md` 执行；如出现新拒绝，按 AVC 精确补 SELinux 规则。
2. OMY 1.3.0 的外部授权/对应源码确认（维护者）。
3. 服务端短期上传令牌（替代客户端内置口令，彻底解决 APK 可提取凭据）。
4. 远程模块分享的发布者签名（Ed25519 清单）与恶意分享治理；当前已强制 SHA-256 完整性但非身份签名。
5. DDK 构建镜像 digest 固定；`lint-baseline.xml` 逐步清零旧告警；L-09 大文件拆分与 Compose 截图回归。
