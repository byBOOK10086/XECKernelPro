# 对《审计.md》第二版（31466 基线）的逐项回应与修复记录

- 被审报告：`审计.md` 第二版（桌面交付，2026-12-16 08:51 CST，复核冻结基线 `codex/next-31455` @ `cb0bb83f`，`versionCode=31466`）
- 本轮修复基线：`codex/next-31455`（31466 之后）
- 发布目标：`v31467`
- 说明：第二版报告确认了第一版 S-01、S-04、S-05、S-07 已修，并新增 R-01～R-20（4 严重、10 适中、6 简易/治理）。本文件逐项对照当前代码，标明“已修 / 部分修复 / 残余与原因”。无真机，设备侧验证均单列为待办。

## 0. 结论

- **4 个严重项 R-01～R-04 均已落到代码**：
  - R-01：受限 `su -c` 的 shell 元字符/argv 绕过已在 `kernel/policy/exec_policy.c` 关闭（整串命令与尾随 argv 校验、去掉 basename 兜底、收紧受限选项语法）。
  - R-02：`execve`/`execveat` 失败且 root cred 已提交时直接 `do_exit(SIGKILL)`；SUSFS 路径用线程标志 + task_work 安全网覆盖 `bprm_execve` 提前失败。
  - R-03：恢复全局禁明文；凭据端点（Hub 登录/注册/Bearer、上传）改为仅 HTTPS 且默认未配置即失败关闭；新增 CI 守卫。
  - R-04：新增 xudc `keybox omk`/`keybox check` 派生与一致性校验；引擎 `service.sh`/`post-fs-data.sh`/`keybox-feed.sh` 统一从 live 单箱派生并镜像 OMK；健康/就绪判定要求 live+carrier+OMK 一致；发布门禁校验 `keybox-omk.xml`。
- **适中项 R-05～R-14 全部处理**（R-13 通过切换默认分支解决；R-12 为挂载态 su daemon 加每连接 worker + 并发上限；R-14 为 late-load 补 SELinux hide 初始化）。
- **简易/治理项 R-15～R-20**：R-16 文档绝对路径与 TEE 诊断弹窗组件已修；R-17 恢复了 module-archive（7/7）与 module-config（1/1）host 套件并接入 CI；R-18 手工 GKI 入口强制 digest；R-15/R-19 等仍为产品/法务/维护待办，见第 3 节。
- **用户可见影响（重要）**：因服务端 XEC Hub/OpenList 目前只有 HTTP，R-03 的失败关闭使**登录/注册、短码生成与兑换、模块/主题/背景上传暂时不可用**；R-09 的 HTTPS-only 使**云端 keybox 签发/自动更新暂停**（内置/本地箱子仍可用，随包回退箱 1380 天）。需要服务端上 HTTPS 并注入 `XEC_HUB_BASE`/`XEC_UPLOAD_BASE` 后恢复。离线 XEC2 加密码、直链、公告/索引/版本检查、镜像上的已签名直链不受影响。

## 1. 严重项

| ID | 结论 | 本轮改动 | 验证与残余 |
|---|---|---|---|
| **R-01** 受限 `su -c` 元字符绕过 | **已修** | `exec_policy.c`：拒绝控制字符与 `; \| & $ \` ( ) < > { } [ ] * ? ~ ! # \` 等 shell 元字符；命令串分块扫描且禁止截断；规则含 `/` 必须是绝对路径并逐字节匹配（删除 basename 兜底），无 `/` 才按 PATH basename；受限 UID 只接受 `su [安全选项] -c <命令> [参数...]`，拒绝 `-s` 非默认 shell、`-Z/-g/-G`、`--command*`、`user executable` 等绕过形态；尾随 argv 一并做字符集校验。 | 新增 host C fixture `tests/kernel/exec_policy_test.c` 与 `scripts/test_kernel_regressions.py` 的 `exec_policy` 用例：允许单命令/参数、分号/管道/换行/Tab/重定向/glob/引号 token、尾随 argv 注入、basename 混淆、相对规则、`-s`/`--command`/user-executable 绕过、95 字节边界与超长限制全部通过。**残余**：继承环境（`LD_PRELOAD` 等）与无 `/` 规则的 PATH 仍由调用方控制，彻底方案是受限模式直接 exec 白名单程序而非 `sh -c`；`exec_policy.h`/manager 提示文案仍描述旧口径（文档项）；真机验证待做。 |
| **R-02** exec 失败后保留 root cred | **已修** | `sucompat.c`：`ksu_su_escape_begin/end` 用 `get_cred` 固定旧 cred 并检测是否真的 commit；LKM 路径 `execveat` 返回 `<0` 且 cred 已变更时恢复 fd/寄存器后 `do_exit(SIGKILL)`；SUSFS 路径在 pre-hook 设置 `TIF_KSU_SU_ESCAPE_PENDING` 并排队 `TWA_RESUME` task_work，post-hook 失败时 `do_exit(SIGKILL)`，`bprm_execve` 提前失败未进 post-hook 时由 task_work 在返回用户态前 kill；`PF_EXITING` 防递归。已 root 调用方与 `TIF_KSU_DISABLE_ESCAPE_WITH_ROOT` 不触发 kill。 | 新增 `tests/kernel/sucompat_failure_test.c` 与 `sucompat_failure` 用例覆盖 cred 变更检测、LKM kill 决策、SUSFS track/untrack/task_work、post-hook 成功/失败/PF_EXITING；`scripts/test_kernel_regressions.py` 全 11 组通过。`do_exit` 在 5.10/5.15 为 `EXPORT_SYMBOL_GPL`，6.1+/6.12 非导出但仓库 LKM 装载链（xudc insmod/preinit runner）通过 `KSU_IOCTL_LOOKUP_SYMBOLS`/kallsyms 绑定非导出符号（`kernel/tools/check_symbol.c` 只要求符号存在于 vmlinux）。**残余**：本机无 DDK 构建，8 个 KMI 需 CI 编译验证 `do_exit`/`task_work_cancel`/`get_cred` 绑定与行为；`--sanitize` 本机因 MinGW 缺 libasan 不能跑（Linux CI 覆盖）。 |
| **R-03** 全局明文 + 凭据走 HTTP | **已修（失败关闭）** | `network_security_config.xml`：`base-config cleartextTrafficPermitted="false"`，仅精确主机 `42.193.123.248`（`includeSubdomains="false"`）用于非敏感只读 GET。`RemoteApi` 删除硬编码 HTTP 基址，改读 `BuildConfig.XEC_HUB_BASE`；`RemoteEndpointPolicy.requireHttpsBase` 校验非空/HTTPS/合法 authority（拒绝 userinfo/query/fragment/非法端口）；`register/login/me/share/redeem` 在建立连接前失败关闭。`RemoteUploader` 默认空、仅 HTTPS、`isConfigured()`/`requireConfigured()`。`build.gradle.kts` 注入非 HTTPS 基址时构建失败；`RemoteAssistantScreen` 不再把“未配置/网络异常”误判为登录过期。新增 `scripts/check_network_security.py` 并接入 `build-xecpro.yml` guards 与 `host-kernel-tests.yml`。 | 单测：`RemoteEndpointPolicyTest` 5、`RemoteUploadPolicyTest` 5；CI 守卫自测 14 个变异用例。`docs/cloud-links.md` 已写明策略与用户影响。**残余**：服务端仍只监听 HTTP（无证书/域名），故登录/上传/短码在线功能默认不可用；上传仍是长期账号口令，服务端短期 token 未实现；需服务端上 HTTPS 后注入两个基址并移除明文例外。 |
| **R-04** live/OMK keybox 双真源 | **已修** | ① 新增 `userspace/ksud/src/keybox_omk.rs`：从 live 单箱派生 OMK（去 RSA、PKCS#8→SEC1、补 `[0]` named-curve 参数、保留其余字节；EC-only SEC1 文档派生为自身）；CLI `xudc keybox omk <src> <dst>` 与 `xudc keybox check <live> <carrier> <target>`（输出固定 `keybox_omk=`/`keybox_check=` 标记，不含密钥材料）。② `service.sh` `_mirror_keybox_unlocked` 在锁内从 live 派生，原子写 `$RUNTIME/keybox-omk.xml` 并镜像 `/data/misc/keystore/omk/keybox.xml`（1017:1017 0600）；多箱/派生失败才回退随包/运行期副本并对齐 runtime；`post-fs-data.sh` 单箱 live 优先派生；`keybox-feed.sh` 的 select/refresh/install_last/feed_recover 事务统一重生成 OMK，镜像失败回滚 live+marker。③ `builtin::tee_ready_for_bootstate()` 要求 live/carrier/OMK 三份与派生结果一致。④ `scripts/check_keybox_freshness.py` 增加 `keybox-omk.xml` 专用门禁（EC-only、SEC1+参数、Google 根、有效期、denylist、单箱）并按 key 累计根（混合根失败）。⑤ manager `TeeDiagnostics.probe` 读取 live/carrier/OMK 哈希并优先调用 xudc `keybox check`，旧 xudc 时退回 carrier==OMK + 本地校验；`TeeEngineHealth` 要求 OMK 一致才健康；`KeyboxPoolRepository` 加对象级 Mutex 串行 carrier+OMK 事务并做事务内 gate 复核。 | Rust：`keybox_omk` 10 个单测（含 manager 同款字节一致性、PKCS#8→SEC1、多箱拒绝、原子写），全量 host 45 passed；Python：`test_keybox_omk.py` 16 项 + `test_tee_reliability.py` 24 项 + `ksud/tests` 29 项通过；`check_keybox_freshness.py` 通过。**残余**：manager 仍用 Kotlin 派生（有字节一致测试但未来格式化改动可能分叉，可改为调用 `xudc keybox omk`）；旧版 xudc 设备回退运行期 OMK；跨进程（manager 与引擎 shell）仍各有锁，极端交错下短暂不一致会被健康检查发现；真机 OMY 读取/AVC/属主待验。 |

## 2. 适中项

| ID | 结论 | 本轮改动 / 残余 |
|---|---|---|
| **R-05** 开机早期 bootstate 抢跑（45s 窗口） | **已修** | `bootstate.rs` 新增 `apply_locked_view()`/`apply_if_ready()`；`init_event.rs` post-fs-data 内核路径不再 apply，只调用 `apply_if_ready()`（未就绪即保持诚实解锁）；`on_services` 在 service 脚本拉起后立刻 `spawn_sync_after_boot(45)`；`late_load.rs` 同样先诚实、末尾同步；挂载态保留旧行为。测试：`test_boot_stage_order.py` 11 项 + `test_kernel_regressions.py` 源码接线断言。**残余**：service 启动到引擎就绪之间仍可能等待最多 45s（此前窗口从 post-fs-data 起更长）；失败时立即回退；真机时序待验。 |
| **R-06** KeyboxGate 读被伪装的 ro.boot.* | **已修** | `KeyboxGate` 完全移除 `SystemProperties` 读取，改为 root shell 读 `/data/adb/ksu/.boot_gate` 与当前 boot_id，纯函数 `parseGate`/`evaluateGate`：ALLOWED 仅当 boot_id 匹配、`unlocked=1` 且原始三元组一致；缺失/陈旧/矛盾/无 root 全部失败关闭。`KeyboxCloudIssue`、`KsuCli`、`TeeEngineStartup` 统一使用。`KeyboxGateTest` 10 项。**残余**：旧 xudc/无 gate 的设备一律跳过写入；真机验证待做。 |
| **R-07** 自动更新绕过 gate | **已修** | `KeyboxAutoUpdater.maybeUpdate` 先过 HTTPS feed 策略与真实 gate，被拦返回 `Outcome.Skipped`/`FeedBlocked` 并记 `last_outcome`/logcat；`KeyboxPoolRepository.applyDetailed` 内部再次复核 gate（单测可注入），无绕过路径；`KeyboxWebUIActivity`/`KeyboxPoolDialog`/`HomeScreen` 接入状态展示。 |
| **R-08** 健康度不是一次成功证明 | **已修** | `TeeAttestation.probeCached()` 90s 缓存；`TeeEngineHealth.assessAttestation()` 仅在 `ok && error==null && deviceLocked==true && verifiedBootState==VERIFIED && googleRoot && chainSize>=2` 时通过，否则给出 `PROOF_PENDING/FAILED/UNVERIFIED/DEVICE_UNLOCKED/BOOT_UNVERIFIED/ROOT_UNTRUSTED/CHAIN_SHORT`；HomeViewModel 刷新时并发探测（8s 超时 + 异常兜底），XEC Score 只在 `teeHealthy==true` 给 TEE 分。`TeeEngineHealthTest` 8 项、`TeeAttestationCacheTest` 5 项。**残余**：KeyStore 阻塞调用无法被 `withTimeoutOrNull` 强制中断，单轮可能超过 8s；真机证明链待验。 |
| **R-09** HTTP keybox 源无签名 + URL 白名单绕过 | **已修（引擎 + 管理器）** | 引擎：`XEC_KEYBOX_FEEDS` 与 `XEC_KEYBOX_HTTP_HOSTS` 默认空（默认不联网，随包回退箱仍有效）；严格 URL 解析（仅 http/https、拒绝 userinfo `@`/空白/控制字符/反斜杠/畸形端口/非法主机，`set -f` 防 glob）；HTTPS 需显式设置 feed；HTTP 需同时显式设置 feed 与精确白名单（`host` 或 `host:port`）。管理器：新增 `KeyboxFeedPolicy`，云端 keybox 拉取/签发仅允许 HTTPS，`CloudLinks.KEYBOX_URLS` 的现有 HTTP 镜像会被跳过并显示原因；内置/本地池不受影响。`test_tee_reliability.py` 24 项、`KeyboxFeedPolicyTest` 5 项。**残余**：HTTPS feed 内容仍无签名清单（仅 TLS），R-04 的派生一致性降低错箱风险但不防“有效但恶意”箱；需运维提供 HTTPS + 签名清单/固定摘要。 |
| **R-10** 远程模块无发布者签名 | **v31466 已修** | 见上一轮记录：ECDSA P-256 发布签名 + SHA-256；未签名仅保存 `Download/XECKernelRemote/`，不自动刷入；`RemoteIntegrityTest` 5 项。 |
| **R-11** Keybox Apply 无并发互斥 | **已修（进程内）** | `KeyboxPoolRepository` 对象级 `Mutex`：`applyDetailed`/`applyBytes`/`installOmkCopy` 公开入口各自加锁、内部 `*Locked` 无嵌套；carrier+OMK 串行，自动/手动/WebUI 共用。`KeyboxPoolRepositoryTest` 新增并发串行测试（gate 回调最大并发=1）。**残余**：与引擎 shell 的跨进程 flock 仍是两把锁，manager 两段 root job 之间理论上可被引擎穿插（健康检查会报 out of sync，下次 Apply/mirror 收敛）；彻底方案是合并单 root 事务 + 共享锁。 |
| **R-12** 挂载态 su daemon 单线程阻塞 | **已修** | `su_daemon.rs`：accept 后每连接派生 worker 线程（命名 `xecpro-su-client`），`ClientSlots` 限制 32 并发，满员立即回 `BUSY=126`（xecsu 按普通退出码处理）；`once` 模式保持同步单请求；新增 `client_slots_bound_concurrency_and_release` 单测。**残余**：线程上限固定 32；连接级 5s 读写超时保留；未做真机/挂载态并发验证。 |
| **R-13** 默认分支滞后（fresh-main 仍 31461） | **已修（切换默认分支）** | 远端 `fresh-main` 与开发线是分叉历史（非快进，直接合并有 16 个文件冲突且会回退 31462+ 修复）；按报告“或把默认分支切换到最新发布分支”的建议，将默认分支切换为 `codex/next-31455`（31467 发布线），README 固定标注发布线/分支；不再把 `fresh-main` 当发布线。**残余**：旧 `fresh-main` 分支保留为历史（未删除/未强推覆盖）；如未来要保留该名字，需单独做一次以新线为准的合并并重跑全部测试。 |
| **R-14** late-load 未初始化 SELinux hide | **已修** | `selinux_hide.c/.h` 新增 `ksu_selinux_hide_handle_late_load()`（在 `apply_kernelsu_rules()`/`cache_sid()` 之后启用 hide + AVC spoof，处理 `fake_status`）；`kernel/core/init.c` late-load 分支用该 helper 替换单独 `ksu_avc_spoof_init()`；`test_kernel_regressions.py` 新增源码接线断言。**残余**：本机无内核构建，需 DDK/GKI 编译与真机 AVC/检测器验证。 |

## 3. 简易 / 治理项

| ID | 结论 | 本轮改动 / 残余 |
|---|---|---|
| **R-15** Suki 仅部分页面 + 巨型文件 | **部分完成（未变）** | Suki 维持“实验层”标注；巨型文件（HomeMiuix/RemoteAssistantScreen/StoreComponents/KsuCli/ModuleRepoMiuix 等）未拆分；本轮新增的 `TeeDiagnosticsDialog` 已迁到统一 `XDialog`/Miuix 组件（R-16），但 Suki 层走统一玻璃浮层而非 Suki 专属卡片。 |
| **R-16** 文档本机绝对路径 + 截图缺失 + 诊断弹窗风格 | **大部分已修** | 删除 `docs/remote-module-signing.md`、`TEST_REPORT.md`、`docs/audit-response-2026-12-16.md` 中的本机绝对路径；`TeeDiagnosticsDialog` 从 Material3 `AlertDialog` 迁到 `XDialog` + `XDialogTitle` + Miuix 组件，并展示 OMK 状态/哈希；旧 31413 截图已撤下，新真机截图待设备验证后补。**残余**：无当前版本真机截图；无 Compose UI/截图回归（R-17）。 |
| **R-17** lint 基线、缺 UI 测试、被删 host 套件 | **部分完成** | 恢复 `tests/module-archive`（7/7 通过）与 `tests/module-config`（1/1 通过）并接入 `build-xecpro.yml` 的 `host-rust-tests`；`xudc` 完整 host 45 项、`scripts/test_kernel_regressions.py` 11 组（含新 host C fixture）进入 CI；`.gitignore` 忽略 `tests/*/target`。**残余**：`lint-baseline.xml` 114 errors/260 warnings 未清零；debug 构建仍 `-x lint`；无 Compose UI/仪器/截图测试；`tests/kernel/run_host_tests.py` 已删（由 `test_kernel_regressions.py` 的 host C 用例覆盖，但不再单独有 2/2 入口）。 |
| **R-18** `--privileged` 与手工 GKI tag 回退 | **部分完成** | 8 个 KMI 发布链已固定 digest；`build-susfs-gki.yml` 的 `image` 改为必填，手工 GKI 也强制 `image@sha256`；`--privileged` 保留 3 处（DDK 内核构建需要，已缩到无 secret 的构建容器并注释）。**残余**：`--privileged` 未移除；`ddk-lkm.yml`/`ddk-susfs-lkm.yml` 仍保留 tag 回退公式以兼容无 image 的旧手工调用（发布链传 digest）。 |
| **R-19** OMY 外部授权/对应源码 | **残余（维护者/法务）** | 仓库记录仍为维护者陈述、非独立核验；本轮未新增外部授权文件。发布前需维护者补齐外部确认，否则移除/替换载荷。 |
| **R-20** WaterDrop/XcBlockRender 误判更正 | **已确认** | 上一版已更正并保留这两个活代码组件；本轮未改动。 |

## 4. 本轮新增/更新的验证记录

- **kernel**：`python scripts/test_kernel_regressions.py` → 11 组全过（新增 `exec_policy`、`sucompat_failure`；源码接线断言覆盖 R-02/R-05/R-14）；`tests/kernel/check_kernel_sources.py`（173 文件）、`check_uapi_mirror.py`（3 份 14,960 B）、`check_no_kpm.py` 通过。`--sanitize` 本机 MinGW 缺 libasan 无法链接，交由 Linux CI。
- **xudc**：`cargo test --manifest-path userspace/ksud/Cargo.toml --locked --offline` → **45 passed / 0 failed**（含 `keybox_omk` 10 项、BTF 冲突、su_daemon slots）；`cargo ndk -t arm64-v8a clippy -- -D warnings`、`cargo fmt --all --check` 通过。
- **manager**：`.\gradlew.bat :app:testDebugUnitTest :app:lintRelease --offline` → **BUILD SUCCESSFUL**；**132 tests, 0 failed**；lintRelease 0 error（2 个既有 `UseKtx` warning，基线外但非阻断；baseline 内 113 errors/257 warnings/2 hints 仍过滤）。
- **Python host 套件**：`userspace/ksud/tests` 29 OK；`scripts/test_tee_reliability.py` 24 OK（1 skip：本机无 native flock）；`check_keybox_freshness.py` 通过（含 `keybox-omk.xml` 门禁，1380 天）；`tests/module-archive` 7/7、`tests/module-config` 1/1。
- **守卫**：`check_workflows.py`（18）、`check_server_secrets.py`（514 文件）、`check_network_security.py`、`check_no_kpm.py`、`check_detection_strings.py`、`check_license_matrix.py`、`check_package_identity.py`、`check_ghostlock_profiles.py`、`check_version_monotonic.py`、`test_release_identity.py` 全部通过；`git diff --check` 干净。
- **发布**：`v31467-321d0897`（release id `484309687`，13 资产，APK 24,860,172 B / sha256 `5d3f360a…fe5eb`，`versionCode=31467`）；`Build XECKernelPro` run `49724445164` **27/27 jobs 成功**（含 `host-rust-tests`、module-archive/module-config、lintRelease、8 KMI digest 构建、release）；`host-kernel-tests` 在 `b49acf25` 上成功；默认分支已切换为 `codex/next-31455`；官网与 `/apk/version.json` 已更新为 31467，并通过 HEAD 200/24,860,172、Range 206、页面 tag/APK 校验。

## 5. 明确未闭环 / 需要你侧或设备

1. **服务端 HTTPS**：XEC Hub（:8010）、OpenList（:5244）仍是明文 HTTP；R-03/R-09 修复后登录/上传/短码与云端 keybox 更新默认不可用。需要部署证书、注入 `XEC_HUB_BASE`/`XEC_UPLOAD_BASE`，再移除 `42.193.123.248` 明文例外。
2. **真机验证**：R-01/R-02 受限 su 绕过与失败 kill、R-05 启动时序、R-06 gate 各状态、R-08 证明挑战、R-12 挂载态并发、R-14 late-load 隐藏/AVC、R-04 OMK 读取链均需真机；8 个 KMI 的 kernel 编译需 CI。
3. **法务/供应链**：OMY 1.3.0 外部授权与对应源码；`keybox.xml`/`xec_keybox.xml` 来源/权属/分发授权（`SECURITY_AUDIT.md` 仍列 RELEASE BLOCKER）；发布资格 G2–G10。
4. **产品/维护**：Compose UI/截图/无障碍测试与当前真机截图；L-09 巨型文件拆分；lint 基线清零；Suki 是否正式化；跨进程 keybox 单事务；`exec_policy.h`/manager 提示文案更新；`<5.10` 挂载态 bootstate 旧行为。
5. **上传凭据**：仍为长期账号口令（已轮换、CI secret 注入、仅 `/uploads`）；服务端短期 token 未实现。
