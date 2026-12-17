# XECKernelPro 后端测试报告

> **2026-12-17 第三版审计更新（31468 基线）**：第三版《审计.md》新增/修正 S-1～S-4 与 M-1～M-8、L-1～L-8，逐项处置见 [`docs/audit-response-2026-12-17-v3.md`](docs/audit-response-2026-12-17-v3.md)；本文件保留 31461 基线的测试记录，31468 的最新验证结果见该回应与 `SECURITY_AUDIT.md`。
执行日期 2026-12-10。工作树 `codex/next-31455`，源码 `ff509fbac15b83e7c60a3995b2aab14ca5ba2422`，仓库版本号 31461。命令从工作树根目录执行。测试覆盖源码和本机独立 harness。

> **2026-12-16 更新**：以下为 31461 基线的历史记录。后续处置：`partition_guard` 已整体下线，其 host tests 与 `tests/kernel/run_host_tests.py` 已删除；`userspace/ksud/tests` 已按当前源码重写为 10 个用例并接入 `host-kernel-tests.yml`（10/10 OK）；`check_uapi_mirror` 现为 3 份 14,960 B；Android `lintRelease` 已作为发布门禁开启（基线见 `manager/app/lint-baseline.xml`）。逐项整改见 [`docs/audit-response-2026-12-16.md`](docs/audit-response-2026-12-16.md)。

## 环境

Windows x64，PowerShell 7.6.9，Python 3.11.0，Git for Windows 2.55.0.windows.5，MinGW-w64 GCC 16.2.0。默认 Rust 为 nightly 1.100.0 MSVC。两个可移植 Rust 套件成功使用本机 GNU stable 1.99.1 和离线依赖缓存复跑，`CARGO_TARGET_DIR` 指向系统临时目录。Windows 环境缺 MSVC `link.exe` 和 GNU ASan/UBSan 链接库。

## 静态检查

| 命令 | 观测结果 | 证据来源 |
| --- | --- | --- |
| `python scripts/check_no_kpm.py` | 退出 0，当前检查范围内未发现已退役加载器残留 | [脚本](scripts/check_no_kpm.py) |
| `python scripts/check_uapi_mirror.py` | 退出 0，内核、公共 UAPI、JNI 三份镜像逐字节一致，各 19,094 字节 | [脚本](scripts/check_uapi_mirror.py) |
| `python scripts/check_license_matrix.py` | 退出 0，许可证矩阵静态检查通过 | [脚本](scripts/check_license_matrix.py) |
| `python scripts/check_server_secrets.py` | 退出 0，扫描规则未发现服务端明文凭据 | [脚本](scripts/check_server_secrets.py) |
| `python scripts/check_keybox_freshness.py` | 退出 0，两份内置资产均报告 `root=google`、`valid_now=True`、`leaf_days_left=1386`。结果属于该脚本的离线检查口径 | [脚本](scripts/check_keybox_freshness.py) |
| `python scripts/check_package_identity.py` | 退出 0，包标识的静态交叉检查通过 | [脚本](scripts/check_package_identity.py) |
| `python scripts/check_ghostlock_profiles.py` | 退出 0，profile 索引和资产引用一致 | [脚本](scripts/check_ghostlock_profiles.py) |
| `python scripts/check_workflows.py` | 退出 0，18 个工作流通过 YAML 与作业结构检查 | [脚本](scripts/check_workflows.py) |
| `python scripts/check_detection_strings.py` | 退出 0，已有静态守卫通过，检查包含 Android Manifest | [脚本](scripts/check_detection_strings.py) |
| `python tests/kernel/check_kernel_sources.py` | 退出 0，扫描 177 个内核 C/H 文件 | [脚本](tests/kernel/check_kernel_sources.py) |

## Host 与 Simulation

| 层级 | 执行命令 | 观测结果与边界 |
| --- | --- | --- |
| Host C | `python tests/kernel/run_host_tests.py` | 退出 0，`partition_guard_uapi_test`、`partition_guard_key_test` 通过。 [Host 入口](tests/kernel/run_host_tests.py) |
| Host C | `python scripts/test_kernel_regressions.py` | 退出 0，抽取的内核相关函数在本机测试入口通过。 [回归入口](scripts/test_kernel_regressions.py) |
| Host C，带 sanitizer | `python scripts/test_kernel_regressions.py --sanitize` | 链接中止，缺少 `-lasan` 和 `-lubsan`。Linux CI 有对应步骤。 [CI 步骤](.github/workflows/build-xecpro.yml) |
| Simulation，启动顺序 | `python -m unittest discover -s userspace/ksud/tests -p 'test_*.py'` | 退出 0，4 项通过。覆盖启动阶段的源码顺序断言。 [测试](userspace/ksud/tests/test_boot_stage_order.py) |
| Simulation，TEE 模块载体 | `python scripts/test_tee_reliability.py` | 退出 0，16 项中通过 15 项，因 `native flock unavailable` 跳过 1 项。 [测试](scripts/test_tee_reliability.py) |
| Host Rust，启动事务纯决策 | 见下方命令 | 退出 0，`14 passed; 0 failed`。使用工作区已有 harness 直接包含当前源码。 [断言](userspace/ksud/src/boot_txn_decide.rs) |
| Host Rust，模块归档安全边界 | `cargo +stable-x86_64-pc-windows-gnu test --manifest-path tests/module-archive/Cargo.toml --locked --offline` | 退出 0，`7 passed; 0 failed`。直接包含生产校验器，覆盖正常/包装目录、路径穿越、规范化重名、未索引中央目录记录、符号链接、声明解压尺寸超限及声明/实际解压字节不一致。 [Harness](tests/module-archive/lib.rs) · [校验器](userspace/ksud/src/module_archive.rs) |
| Host Rust，证书校验 | `cargo +stable-x86_64-pc-windows-gnu test --manifest-path tests/keybox-validation/Cargo.toml --locked --offline` | 退出 0，`32 passed; 0 failed`，覆盖链完整性、失效和撤销等校验。测试使用合成输入，默认 MSVC 尝试缺 `link.exe`。 [测试入口](tests/keybox-validation/lib.rs) |
| Host Rust，私有启动日志 | `cargo +stable-x86_64-pc-windows-gnu test --manifest-path tests/private-bootlog/Cargo.toml --locked --offline` | 退出 101，`std::os::unix`、`std::os::fd` 和 `openat` 等接口在 Windows 目标不可用。默认 MSVC 尝试缺 `link.exe`。 [测试入口](tests/private-bootlog/lib.rs) |
| Host Rust，现有手势回归 | `python scripts/test_stealth_gesture.py` | 测试编译因缺 `link.exe` 中止，未取得断言结果。 [CI 步骤](.github/workflows/build-xecpro.yml) |

启动事务测试命令。harness 位于主工作区的 `_scratch`，使用 `include!` 引入本次工作树的决策源码。

```powershell
$env:CARGO_TARGET_DIR = Join-Path ([System.IO.Path]::GetTempPath()) ('xec-phase0-boottest-' + [guid]::NewGuid().ToString('N'))
cargo +stable-x86_64-pc-windows-gnu test --manifest-path ../_scratch/next-31455/boottest/Cargo.toml --locked --offline
```

## Device 与产物矩阵

| 场景 | 本轮状态 | 需留存的证据 |
| --- | --- | --- |
| 启动镜像写入与恢复 | 未执行 | KMI/GKI、A/B 槽、预期目标分区、备份与回读摘要、启动成功和受控回退结果。 |
| 分区保护与冷启动 | 未执行 | 设备和 ROM、开关状态、正常启动及异常路径的日志、恢复是否成功。 |
| 内置模块开关与故障恢复 | 未执行 | 多次冷启动结果、禁用状态持久化及失败原因、Android 侧锁覆盖。 |
| M11、M12 启动等待 | 未执行 | Android 版本及 ROM、工具可用性、等待耗时、达到预算时的日志和后续阶段状态。 |
| TEE-12 与证书信任 | 未执行 | 可信采集的系统补丁级别、实际安全状态、设备端证书链及校验日志，留存脱敏证据。 |
| Android/内核构建、Linux CI 与实发包 | 本轮未执行 | 源码 SHA、作业结果、产物摘要、构建环境、发布包的组件及对应源码。 |
| 性能 | 未测量 | 固定设备、ROM、工作负载及冷启动采样次数的原始结果。 |

Linux 的下一条回归命令为 `cargo test --manifest-path tests/private-bootlog/Cargo.toml --locked` 和 `python scripts/test_kernel_regressions.py --sanitize`。要取得原生锁证据，另需在具备 `flock` 的环境执行 `python scripts/test_tee_reliability.py`。这些命令分别验证文件系统行为、C 内存安全回归和锁用例。

## 后端修复后的复核记录

执行日期为 2026-12-10，工作树为 `codex/next-31455`。以下结果对应本次修复后的当前工作树源码。

| 项目 | 执行结果 |
| --- | --- |
| Rust 格式 | `cargo +stable-x86_64-pc-windows-gnu fmt --all -- --check` 退出 0。 |
| Android arm64 API 26 检查 | `cargo +stable-x86_64-pc-windows-gnu ndk -t arm64-v8a -P 26 check -p xudc --locked --offline` 退出 0。使用 NDK 29.0.14206865，Windows 临时目录指向工作树下的 harness 构建目录。 |
| Android arm64 API 26 Clippy | `cargo +stable-x86_64-pc-windows-gnu ndk -t arm64-v8a -P 26 clippy -p xudc --locked --offline -- -D warnings` 退出 0。 |
| Android arm64 API 26 调试构建 | `cargo +stable-x86_64-pc-windows-gnu ndk -t arm64-v8a -P 26 build -p xudc --locked --offline` 退出 0。产物 `target/aarch64-linux-android/debug/xudc` 为 106,679,696 字节。`KSU_LKM_BOOTSTRAP_OBJECT` 使用此前从当前 `lkm_image_bootstrap.S` 汇编并由构建脚本校验过的对象；自动汇编路径此前报告 `unable to make temporary file: Permission denied`，本轮仍未验证该主机上的自动汇编路径。 |
| 启动事务纯决策测试 | 使用上方 boottest 命令直接测试当前 `boot_txn_decide.rs`，14 passed，0 failed。复跑结果仍为 14 passed，0 failed。boottest Clippy `-D warnings` 退出 0。 |
| 模块归档安全边界测试 | `cargo +stable-x86_64-pc-windows-gnu test --manifest-path tests/module-archive/Cargo.toml --locked --offline`，7 passed，0 failed。 |
| 分区保护配置测试 | 临时 Host harness 直接包含当前 `feature_config.rs`，5 passed，0 failed。覆盖格式往返、损坏输入、原子替换、严格标记和并发锁。 |
| 启动顺序测试 | `python -m unittest discover -s userspace/ksud/tests -p 'test_*.py'`，4 passed，0 failed。 |
| 内核回归 | `python scripts/test_kernel_regressions.py` 退出 0，输出的各项用例均为 PASS。 |
| UAPI 镜像与差异格式 | `python scripts/check_uapi_mirror.py` 退出 0，三份镜像 19,094 字节逐字节相同。`git diff --check` 退出 0。 |
| 设备状态 | `adb devices` 当前没有连接设备，分区写入、冷启动、启动回滚及设备端严格模式未执行。 |

完整 Host crate suite 本次未重跑。此前在 Windows 的观测为 33 项通过、2 项失败，一项依赖缺失的未跟踪 `.ko` fixture，另一项 BTF 冲突用例在 Windows 上的结果与测试预期不同。

## 2026-12-11 第二轮实测

工作树 `codex/next-31455`，HEAD `ff509fbac15b83e7c60a3995b2aab14ca5ba2422`，测试包含当前未提交的后端修改。上文为 2026-12-10 历史记录。以下命令从工作树根目录运行，证据保存在本机 [review-20261211](../../_scratch/next-31455/review-20261211)。

| 项目 | 本轮命令与实测结果 | 证据 |
| --- | --- | --- |
| Windows GNU 完整 `xudc` Host crate suite | `cargo +stable-x86_64-pc-windows-gnu test -p xudc --locked --offline`。工作树 **33 通过、2 失败**，退出 101。隔离源码副本添加已核对发布摘要的 `android12-5.10_kernelsu.ko` fixture 后，同一命令 **34 通过、1 失败**，退出 101。 | [工作树](../../_scratch/next-31455/review-20261211/windows-host.log) · [含 fixture](../../_scratch/next-31455/review-20261211/windows-host-fixture-rerun.log) |
| 模块归档 | `cargo +stable-x86_64-pc-windows-gnu test --manifest-path tests/module-archive/Cargo.toml --locked --offline`，**7/7**。 | [日志](../../_scratch/next-31455/review-20261211/module-archive.log) |
| 启动事务 harness | 按上文 boottest 命令在隔离 `CARGO_TARGET_DIR` 执行，**14/14**。 | [日志](../../_scratch/next-31455/review-20261211/boottest.log) |
| 启动顺序 | `python -m unittest discover -s userspace/ksud/tests -p 'test_*.py'`，**4/4**。 | [日志](../../_scratch/next-31455/review-20261211/boot-order.log) |
| 内核回归与源码 | `python scripts/test_kernel_regressions.py` 通过 **9 组**。`python tests/kernel/check_kernel_sources.py` 扫描 **177** 个 C/H 文件，退出 0。 | [回归](../../_scratch/next-31455/review-20261211/kernel-regressions.log) · [源码检查](../../_scratch/next-31455/review-20261211/kernel-sources.log) |
| UAPI 与许可证矩阵 | `python scripts/check_uapi_mirror.py` 证实 **3** 份镜像逐字节一致，各 **19,094** 字节。`python scripts/check_license_matrix.py` 退出 0，覆盖仓库静态声明。 | [UAPI](../../_scratch/next-31455/review-20261211/uapi.log) · [许可矩阵](../../_scratch/next-31455/review-20261211/license-matrix.log) |
| 格式、差异与 Android 检查 | `cargo +stable-x86_64-pc-windows-gnu fmt --all -- --check`、`git diff --check` 均退出 0。`cargo +stable-x86_64-pc-windows-gnu ndk -t arm64-v8a -P 26 check -p xudc --locked --offline` 及同参数 `clippy -p xudc --locked --offline -- -D warnings` 均退出 0。 | [fmt / check / Clippy 退出码](../../_scratch/next-31455/review-20261211/android-check-status.log) |
| Android arm64 API 26 构建 | `cargo +stable-x86_64-pc-windows-gnu ndk -t arm64-v8a -P 26 build -p xudc --locked --offline` 在两个新 `CARGO_TARGET_DIR` 中成功执行，详见下方。 | [第一次](../../_scratch/next-31455/review-20261211/android-build-1.log) · [第二次](../../_scratch/next-31455/review-20261211/android-build-2.log) |
| 公开发布资产 | 对 `v31461-fb0b331f` 的 **13/13** 个正式资产核对大小和 SHA-256，均与 GitHub 发布记录匹配。APK 签名验证通过，源码标签错位仍阻塞发布。 | [摘要复核](../../_scratch/next-31455/review-20261211/release-digests.log) · [发布审计](SECURITY_AUDIT.md#第二轮发布资产复核) |

### 历史失败与修复复核

- **已修复并复测通过**。模块归档校验和启动事务决策的本机 harness 分别通过 7/7、14/14。当前 S12 stamp 源码将资产路径和编译时字节摘要计入 SHA-256，可识别同版本同文件数的包内变化。对应的真机行为及 M10 设备文件完整性待验收。 [内置模块实现](userspace/ksud/src/builtin.rs)
- **环境性失败**。`embedded_module_uses_release_asset_layout` 在原工作树缺少 CI 暂存的 `userspace/ksud/bin/aarch64/android12-5.10_kernelsu.ko`。隔离副本补入已校验摘要的发布模块后通过。原工作树复跑保留该失败结果。 [工作树日志](../../_scratch/next-31455/review-20261211/windows-host.log) · [fixture 对照](../../_scratch/next-31455/review-20261211/windows-host-fixture-rerun.log)
- **仍然存在，P1**。`rejects_conflicting_loading_module_values` 在两次运行都得到 `Ok(KernelBtf)`，断言要求拒绝。`lkm_image_btf.rs` 自导入提交 `12fd189e` 起无变化，当前生产转换验证布局和函数 ABI。既有实现与测试契约不一致，平台特异性及设备影响尚未证实。 [用例](userspace/ksud/src/lkm_image_btf.rs) · [未决问题](UNRESOLVED_ISSUES.md)
- **新增回归**。上述已执行套件未观察到由当前改动引入的失败。Linux 私有启动日志、ASan/UBSan、原生锁及设备后端行为本轮未执行，继续按各自验证条件跟踪。 [先前 Host 环境记录](#host-与-simulation)

### Android 构建复现条件

同一 Windows 主机、GNU stable 工具链、NDK `29.0.14206865`、`LIBCLANG_PATH=C:\Program Files\IDA Professional 9.4`，将 `TEMP`、`TMP`、`TMPDIR` 指向可写的本机目录。两个干净目标目录均由构建脚本从 `lkm_image_bootstrap.S` 汇编，`KSU_LKM_BOOTSTRAP_OBJECT` 和 `KSU_LKM_BOOTSTRAP_CC` 均未设置。两个目标目录内实际生成的 `out/lkm_image_bootstrap.o` 和调试 `xudc` 的 SHA-256 分别一致。正式发布配置的独立重建未执行。 [第一次构建](../../_scratch/next-31455/review-20261211/android-build-1.log) · [第二次构建](../../_scratch/next-31455/review-20261211/android-build-2.log)

| 输出 | 两次构建的 SHA-256 |
| --- | --- |
| `lkm_image_bootstrap.o` | `7a2413658bd047d7047c2274459b83750e9189388b306a4fc22eacd205f20d95` |
| `xudc` | `2ebaca2448b938db1c3114ebd3f231d2697222c07a75c0ad8af39726bf71223a` |

### ADB 基线与 MiuiX 验证

- `adb devices -l` 确认目标在线。ADB 查询得到 `22122RK93C`、Android 14、`OS2.0.25.0.UMMCNXM`、`arm64-v8a`、`_b` 槽、内核 `5.10.226-android12-9-00047-g4968e29b7f92-ab12786767`、Verified Boot `green`、flash lock `1`、`uid=2000(shell)` 和 `2025-11-01` 系统安全补丁级别。这些是 ADB 观测值。 [基线](../../_scratch/next-31455/review-20261211/adb-read-only.txt)
- **MiuiX 导航通过**。独立调试包 `com.xecpro.kernel.miuixpreview` 从设置进入「界面风格 → MiuiX」，页面显示 `MiuiX` 标题和关闭按钮。顶部关闭与系统返回分别经重新进页验证，两次均回到设置。设备 APK SHA-256 与本机预览包一致，结果覆盖该调试包。 [导航记录](../../_scratch/next-31455/review-20261211/miuix-navigation.log) · [页面结构](../../_scratch/next-31455/review-20261211/miuix-page.xml) · [设备摘要](../../_scratch/next-31455/review-20261211/miuix-device-apk.log)
- **M12 命令探测已执行**。设备在 `sys.boot_completed=1` 时，`/system/bin/timeout` 可用，`timeout 3 getprop -w sys.boot_completed` 报 `invalid option -- w`，退出 255。已确认当前 ROM 的该调用会进入兼容分支。启动期间的轮询、总耗时及后台任务可达性尚未执行。 [ADB 输出](../../_scratch/next-31455/review-20261211/adb-getprop-capability.log)

### 后端真机验收清单

以下各项均为待执行的验收。试验前用 `adb devices -l` 明确目标，记录 ROM、内核/KMI、A/B 槽、构建 SHA、安装包摘要和实际权限。涉及分区写入、切槽和恢复的操作，先取得用户对指定设备和目标分区的授权，并在受控设备上确认不依赖当前 Android 启动的救援路径。保留设备外备份和 SHA-256，记录触发停止与恢复的条件。

| 验收项 | 设备状态与前置条件 | 执行与留存证据 | 失败判据 |
| --- | --- | --- | --- |
| S5 真实分区写入与保护 | 可恢复的专用设备，明确 ROM/KMI、授权目标分区及槽位，镜像、备份和恢复路径已核对。 | 先核对只读分区布局、目标映射和备份摘要。授权后通过正常安装入口写入一次，校验目标回读和未授权分区的前后摘要，留存事务阶段、`boot_id` 与保护状态。 | 目标不符、备份不可读、回读不一致、触及其他分区、保护规则拒绝受支持的正常启动或出现启动异常。 |
| 冷启动 | 使用已核对构建的可恢复设备，能从独立路径收集启动失败证据，已记录关机前状态。 | 关机再通电，核对 `boot_id` 已变化、A/B 槽、`sys.boot_completed`、`adb wait-for-device` 时间点和启动阶段日志。对内置模块禁用及重试状态分组重复。 | 启动卡住、异常切槽、未达到事先约定的时间预算、禁用丢失、内置树只有部分文件或日志缺失。 |
| S5 设备回滚 | 满足真实写入前置条件。独立恢复介质可用，已备份所有明确目标，建立计划内失败与停止条件。 | 通过受控测试触发事务回退，核对回滚阶段、写回目标和同一范围的备份/回读摘要，验证恢复后能冷启动。另验证遭后续合法写入替换的目标不会被陈旧事务覆盖。 | 错槽写入、备份或回读不一致、反复回滚、后续合法写入被覆盖、无法从独立路径恢复。 |
| S1/S10/M6/M18 安装失败清理 | 专用测试设备与无功能测试模块，备份旧模块树和清单，具备观察 staging 及活动目录所需的授权。 | 分别用无害的无效归档和受控安装中止触发失败，比较安装前后的活动版本、 staging 目录、锁、日志与重试结果。 | 部分安装进入活动树、旧版本或邻接模块受损、临时状态或锁遗留导致重试失败、失败未被报告。 |
| S12/M10 内置文件一致性 | 专用测试模块，记录旧 stamp 和文件摘要，具有恢复备份。 | 分别验证同版本同文件数的包内字节变更、stamp 匹配时单个设备文件同长度损坏，以及受控中止后的再次启动。保留前后摘要、stamp 和重试日志。 | 包内更新未识别，半写入树被视为完整，重试后仍不一致，或把已损坏文件报告为经过完整性校验。 |
| M11 `prop.sh` 等待 | 可控启动测试环境，独立测试等待函数。记录 `getprop` 可用性和 `RESETPROP_WAIT_MAX`。 | 用测试输入覆盖 `0 → 1`、一直 `0`、空值、已经为 `1`。留存值序列、时间、返回码、超时日志以及后续阶段。当前 wrapper 在值为 `0` 时每秒轮询，默认 180 秒。空值立即结束，超时后脚本记录告警并继续。 | 等待无上限、超时报错却无日志、后续阶段被阻塞、空值被当作系统已完成的证据，或等待分支写入该属性。 |
| M12 `service.sh` 后台等待 | 核对 ROM 的 `timeout`、`getprop` 能力，并在可控环境记录属性状态变化。 | 验证属性已为 `1`、延后转为 `1`、一直为 `0` 或缺失、命令不支持 `-w` 和 `-w` 返回成功时属性仍非 `1`。记录后台任务、退出状态和日志，检查 120 秒等待加最多 60 秒轮询的标称预算及命令/调度开销。 | 阻塞启动主路径、超限后无诊断、属性未到 `1` 却被判为启动完成、兼容分支不工作。 |
| TEE-12 证明一致性 | 同一受控设备、构建与挑战会话，预先建立可信的硬件和补丁级别基线，验证器有独立可信根及撤销信息。 | 比较 ADB 只读信息与独立验证的硬件证明，校验新鲜挑战、证书链和已知基线。记录脱敏的验证结论、补丁级别、Verified Boot 状态与差异拒绝原因。 | 证明缺失或不可验证、挑战不匹配、已撤销证书被接受、硬件与系统基线冲突却被接受。 |

## 2026-12-11 第三轮实测

分支 `codex/next-31455`，HEAD `ff509fbac15b83e7c60a3995b2aab14ca5ba2422`，带工作树后端修复。下表为第三轮重新运行。历史两轮证据保留在前文。

| 检查 | 结果 |
| --- | --- |
| Windows GNU 完整 Rust Host | `cargo +stable-x86_64-pc-windows-gnu test -p xudc --locked --offline -j 2`，配置 NDK 与隔离可写临时目录后 **33 通过、2 失败**，退出 101。隔离源码副本补入已核对摘要的 fixture 后 **34 通过、1 失败**，退出 101。两次测试前的构建尝试因 GCC 依赖或 AArch64 汇编器环境中止。 [工作树](../../_scratch/next-31455/third-round-20261211/host-rust-final.log) · [含 fixture](../../_scratch/next-31455/third-round-20261211/host-fixture-final.log) |
| 模块归档、启动事务、证书 | **7/7、14/14、32/32**。归档与事务 harness 继续包含生产源码。7 项覆盖归档解析和约束，14 项覆盖启动恢复决策。二者对设备实际解包、块设备、文件持久性与断电恢复仍需验收。 [归档](../../_scratch/next-31455/third-round-20261211/archive.log) · [事务](../../_scratch/next-31455/third-round-20261211/boot-txn.log) · [证书](../../_scratch/next-31455/third-round-20261211/certificate.log) |
| 配置存储 Rust harness | **1/1**。`cargo +stable-x86_64-pc-windows-gnu test --offline --locked --manifest-path tests/module-config/Cargo.toml`。使用可写的 `TEMP` 与 `TMP`。修前 16 路并发出现临时文件重命名错误，修后验证双方最终内容及清理。 [修前](../../_scratch/next-31455/third-round-20261211/config-before-retry.log) · [修后](../../_scratch/next-31455/third-round-20261211/config-after.log) |
| 后端 Python 与 Shell 模拟 | **16/16**。`python -m unittest discover -s userspace/ksud/tests -p 'test_*.py'`，Windows 的 `XEC_TEST_SHELL` 为 Git Bash。启动顺序、模块写入顺序、M12 生产等待函数和 M13 生产缓存函数各 4 项。后三组是本轮新增。 [日志](../../_scratch/next-31455/third-round-20261211/backend-m13-final.log) |
| 发布 Python 测试 | **7/7**。`python -m unittest discover -s server -p 'test_publish_site.py'`。测试替换所有网络调用并验证上传路径和字节。 [日志](../../_scratch/next-31455/third-round-20261211/publisher-final.log) |
| Host C 与内核 | `python tests/kernel/run_host_tests.py` **2/2**。`python scripts/test_kernel_regressions.py` **9 组通过**。 [Host C](../../_scratch/next-31455/third-round-20261211/host-c.log) · [内核回归](../../_scratch/next-31455/third-round-20261211/kernel-regressions.log) |
| UAPI、源码、许可、凭据和旧加载器守卫 | `python scripts/check_uapi_mirror.py`、`python tests/kernel/check_kernel_sources.py`、`python scripts/check_license_matrix.py`、`python scripts/check_server_secrets.py`、`python scripts/check_no_kpm.py` 均通过。UAPI 三份、19094 字节，内核 177 个 C/H 文件。 [守卫日志](../../_scratch/next-31455/third-round-20261211/guard.log) · [旧加载器](../../_scratch/next-31455/third-round-20261211/legacy-guard.log) |
| Shell 静态 | `bash -n` 退出 0。ShellCheck 0.11.0 对最终脚本及第三轮执行的现有 CI TA_enhanced 范围按 `--shell=sh --severity=error` 均退出 0。最终脚本按完整级别退出 1，记录了 SC1091、SC2034、SC3043。 [最终脚本](../../_scratch/next-31455/third-round-20261211/m13-shellcheck-status.txt) · [诊断](../../_scratch/next-31455/third-round-20261211/m13-shellcheck-full.log) · [CI 范围](../../_scratch/next-31455/third-round-20261211/shellcheck-status.txt) |
| 格式与差异 | workspace 和新增 harness 的 `cargo fmt --check`、`git diff --check` 均退出 0。 [退出码](../../_scratch/next-31455/third-round-20261211/final-format-status.txt) |
| Android arm64 API 26 | NDK 29.0.14206865，`cargo +stable-x86_64-pc-windows-gnu ndk -t arm64-v8a -P 26 <check\|clippy\|build> -p xudc --locked --offline`，Clippy 附 `-- -D warnings`。三项均退出 0。使用可写临时目录和 IDA libclang。M13 最终源码的增量、全新目标目录调试构建均通过，`xudc` SHA-256 一致。全新目录实际自动生成的 AArch64 汇编对象与增量目录中的对象摘要一致。正式发布构建未执行。 [编译检查](../../_scratch/next-31455/third-round-20261211/m13-android-check.log) · [Clippy](../../_scratch/next-31455/third-round-20261211/m13-android-clippy.log) · [全新目标目录](../../_scratch/next-31455/third-round-20261211/m13-android-second.log) · [构建摘要](../../_scratch/next-31455/third-round-20261211/m13-android-status.txt) |
| ADB 只读基线 | 设备已连接，Android API 34，内核 `5.10.226-android12-9-00047-g4968e29b7f92-ab12786767`，`sys.boot_completed=1`。本轮未运行新构建的设备启动链、安装回滚或分区写入。 [环境日志](../../_scratch/next-31455/third-round-20261211/environment.log) |
| Linux 专项试跑 | 在 Windows 运行 `python scripts/test_kernel_regressions.py --sanitize`，因链接器缺少 `libasan` 和 `libubsan` 未进入测试。在 Windows 运行 `cargo test --manifest-path tests/private-bootlog/Cargo.toml --locked`，因目标缺少 Unix API 未进入测试。两项在 Linux 重跑为 `WAITING_EXTERNAL`。 [sanitizer](../../_scratch/next-31455/third-round-20261211/host-sanitizers.log) · [私有启动日志](../../_scratch/next-31455/third-round-20261211/private-bootlog.log) |

### 历史失败复核

- `embedded_module_uses_release_asset_layout` 在原工作树缺少 CI 暂存的 `aarch64/android12-5.10_kernelsu.ko`。补入已核对摘要的 fixture 后该用例通过，确认为环境准备缺项。 [工作树](../../_scratch/next-31455/third-round-20261211/host-rust-final.log) · [隔离复跑](../../_scratch/next-31455/third-round-20261211/host-fixture-final.log)
- `rejects_conflicting_loading_module_values` 仍返回 `Ok(KernelBtf)`，生产端保留布局与函数 ABI 校验，当前转换结果没有枚举字段。该测试约定与实现不一致，是否改变受支持镜像行为需要实际样本厘清。两项断言保留。 [测试源码](userspace/ksud/src/lkm_image_btf.rs)

设备验收沿用上表。新增两进程安装竞争、更新与热安装恢复、配置清理与崩溃、原生锁/权限矩阵。发布脚本需要独立镜像环境验证实际 OpenList 响应、镜像完整回读和客户端信任链。P0-B 保持 `RELEASE BLOCKER`。 [未决项](UNRESOLVED_ISSUES.md#第三轮缺陷与验收条件)

## 2026-12-11 正式发布资格实测

运行在 Windows，分支 codex/next-31455。Git 2.55.0、Python 3.11.0、Rust/Cargo 1.99.1 GNU、JDK 21.0.12.1、Gradle 9.7.1、Android Platform Tools 37.0.1、Build Tools 37.0.0、NDK 29.0.14206865、NDK LLVM/Clang 21.0.0、ShellCheck 0.11.0。SDK 位于 C:/Android/Sdk，ADB 使用 C:/adb/platform-tools/adb.exe。

| 测试 | 本轮实际结果 |
| --- | --- |
| Host Kernel C、内核定向回归 | 退出 0。Host C 清单 2/2。内核源检查 177 个文件通过。 [Host](../../_scratch/next-31455/release-qualification-20261211/run_host_tests.log) · [内核回归](../../_scratch/next-31455/release-qualification-20261211/test_kernel_regressions.log) |
| Windows 完整 Rust Host | cargo +stable-x86_64-pc-windows-gnu test -p xudc --locked --offline -j 2，33 通过、2 失败，退出 101。缺 .ko fixture 与 BTF 冲突枚举均复现。第三轮的 34/35 为此前隔离 fixture 证据。 [本轮](../../_scratch/next-31455/release-qualification-20261211/rust-retry-2.log) |
| 模块归档、启动事务 | 7/7、14/14。 [归档](../../_scratch/next-31455/release-qualification-20261211/rust-1.log) · [事务](../../_scratch/next-31455/release-qualification-20261211/rust-4.log) |
| 模块配置、Keybox 校验回归 | 1/1、32/32。首次运行因系统临时目录权限失败。通过工作区 TEMP/TMP 重跑，Keybox 新鲜度脚本另退出 0。 [模块配置](../../_scratch/next-31455/release-qualification-20261211/rust-retry-0.log) · [证书](../../_scratch/next-31455/release-qualification-20261211/rust-retry-1.log) |
| 格式、Clippy、镜像、静态守卫 | Rustfmt、Android arm64 API 26 Clippy -D warnings、git diff --check、UAPI 三镜像、许可证矩阵、服务端凭据、残留加载器均退出 0。UAPI 各 19,094 字节。 [Clippy](../../_scratch/next-31455/release-qualification-20261211/android-clippy.log) |
| Shell 和工作流 | TA_enhanced 的 8 个跟踪脚本按 --shell=sh --severity=error 退出 0。18 个工作流结构检查通过，release 的 6 个脚本块通过 bash -n。 [ShellCheck](../../_scratch/next-31455/release-qualification-20261211/shellcheck-ta.log) · [YAML](../../_scratch/next-31455/release-qualification-20261211/check_workflows.log) |
| 发布入口 | server 发布单测 7/7，发布身份守卫 9/9。当前 31461 的严格递增守卫退出 1，符合已发布版本的门禁。生产上传未执行。 [镜像单测](../../_scratch/next-31455/release-qualification-20261211/publish-unit.log) · [身份单测](../../_scratch/next-31455/release-qualification-20261211/release-identity-unit.log) · [版本冲突](../../_scratch/next-31455/release-qualification-20261211/check_version_monotonic.log) |
| Android 构建 | Android arm64 本轮完成 Clippy 编译检查。Gradle releaseRuntimeClasspath 离线解析成功。正式候选打包及新的全量 Android 链接未执行。第三轮全新目标目录链接和自动汇编属于历史证据。 [Gradle](../../_scratch/next-31455/release-qualification-20261211/gradle-dependencies.log) |
| 历史 APK | aapt2 Manifest 和 badging 退出 0，com.xecpro.kernel 31461，minSdk 31，targetSdk 37，arm64。apksigner v2 校验通过。导出入口见 Manifest 日志。13/13 个历史实发资产摘要匹配。 [Manifest](../../_scratch/next-31455/release-qualification-20261211/historical-manifest.log) · [验签](../../_scratch/next-31455/release-qualification-20261211/historical-apksigner.log) |
| 真实设备 | ADB Shell、Root、SELinux、分区和槽位完成只读检查。隔离 APK 实测 22 项断言通过，含实际安装字节、启动、进程重启、升级和卸载。 [设备报告](DEVICE_TEST_LOG.md) |

未执行的项目包括候选 Release 构建、候选真机安装、真实分区写入/回读、冷启动/回退、真实安装失败清理、生产权限矩阵及独立 OpenList 上传。Linux ASan/UBSan 与私有启动日志仍沿用上一轮的环境限制。 [当前门禁](RELEASE_QUALIFICATION_REPORT.md)


## 2026-12-11 后端真机回归

工作树为 codex/next-31455，基线 ff509fbac15b83e7c60a3995b2aab14ca5ba2422，包含本轮未提交修改。设备为 rembrandt（22122RK93C），Android 14 / OS2.0.25.0.UMMCNXM，内核 5.10，活动槽 _b。最终 Android arm64 API 26 调试构建为 xudc-final，主机与手机临时副本 SHA-256 一致，均为 3de6512f85763382fc575a33e1cff1fc2c5d623bf64372456ac2eb80aabf9204。原始证据位于 D:/XECKernel-backend-20261211。

| 检查 | 观测结果 | 原始证据 |
| --- | --- | --- |
| Android 构建和检查 | check、生产目标 Clippy（-D warnings）、编译、测试编译、Rustfmt 及 git diff --check 均通过。额外 Clippy --all-targets 仍报 feature_config.rs 中两项测试 lint 及 lkm_image.rs 中一项测试 lint。 | check.log、clippy.log、build.log、test-build.log、fmt.log、clippy-all-targets.log |
| 真机定向测试 | 19/19，含启动事务决策 14/14、模块事务四个中断点 4/4、备用守护的本地 socket、stdio、子进程环境和退出码 1/1。备用守护完整授权链需低于 5.10 的挂载态设备验收。 | boot_txn-tests-device.log、module-install_guard_tests-device.log、su_daemon-tests-device.log |
| 热安装 CLI | 修前在旧 live 目录移走后中断会保留日志及模块启动阻断标记。最终二进制通过中断恢复并核对原 live、元数据、原待更新目录，另通过安装失败回滚、正常热升级及提交后脚本执行。 | module-baseline.txt、module-final.txt |
| 模块生命周期 | 最终二进制运行安装脚本期间，并发禁用立即报告 module mutation busy。释放安装后热安装完成，禁用、启用、标记卸载和撤销标记均通过。再次标记卸载后执行 adb reboot，等待 100 秒仍未重新连入，ADB 与 fastboot 均无设备，Windows PnP 同样未枚举到设备。最后一次重启只运行测试模块的卸载标记，未调用分区写入。启动清理及现场状态待连接后核实。 | module-lifecycle.txt、device-usb-status.txt |
| 分区备份、fastboot 与 Android 写入 | 双槽 boot、vendor_boot、vbmeta 六份完整备份均核对整分区摘要。fastboot 将原件刷回 boot_b，同槽重启成功。Android 通过 boot-patch 走正式写入路径，写入逐字节相同的镜像，回读标记和重启提交均通过。阶段结束时 boot_b 摘要与原件一致，SELinux 为 Enforcing，现装启动钩子完成提交。 | partitions/sha256.json、fastboot-writeback.txt、android-boot-txn.txt |
| 持久化回滚恢复 | xudc-final 建立同字节启动事务，人工推进到 rolling_back 并重启。检查确认事务和标记消失，快照与分区摘要一致。logcat 未采集到回滚完成行。历史事务备份已恢复，后续一次正常重启核对了 boot_b 与 Enforcing。真实启动失败自动切槽、断电中断和内容变化的发布候选待验。 | android-boot-rollback.txt |

[真机验收矩阵](DEVICE_ACCEPTANCE.md) · [启动与恢复](DEVICE_RECOVERY_RECORD.md) · [修复记录](BUG_FIX_REPORT.md#2026-12-11-真机后端修复)
