# XECKernelPro 后端架构审计

> **2026-12-17 第三版审计更新（31468 基线）**：第三版《审计.md》新增/修正 S-1～S-4 与 M-1～M-8、L-1～L-8，逐项处置见 [`docs/audit-response-2026-12-17-v3.md`](docs/audit-response-2026-12-17-v3.md)；本文件保留 31461 基线的测试记录，31468 的最新验证结果见该回应与 `SECURITY_AUDIT.md`。
审计日期 2026-12-10。工作树 `codex/next-31455`，源码基线 `ff509fbac15b83e7c60a3995b2aab14ca5ba2422`，`version.properties` 中 `versionCode=31461`。

以《XECKernelPro 深度技术审阅报告》的 v31001 后快照为历史参照，结合两份工程提示词及交接记录，以当前工作树中的代码为判断依据。范围包括内核、UAPI、Android 端特权守护进程及模块生命周期、服务端发布脚本和后端 CI。Manager 的 JNI、应用包名和清单仅作为接口边界取证。Kotlin 界面、WebUI、主题与资源不在本次审计范围内。

## 当前架构

| 层 | 入口与依赖 | 数据与故障边界 |
| --- | --- | --- |
| 内核 C 和 UAPI | `kernel/supercall/dispatch.c` 分发控制请求。`uapi/supercall.h`、`kernel/include/uapi/supercall.h`、Manager JNI 侧镜像受 CI 一致性检查。 | 请求尺寸、调用身份和复制范围属于内核边界。外部调用方依赖已有命令号和结构体布局。 |
| 用户态 Rust | `userspace/ksud/src/cli.rs` 接收 Android 命令，`ksucalls.rs` 调用内核接口，`init_event.rs` 编排启动阶段。 | 内核权限与用户态策略各自生效。模块脚本运行有启动阶段的等待预算。 |
| 启动镜像与事务 | `boot_patch.rs` 负责安装和镜像处理，`boot_txn.rs` 做备份、读写与持久化，`boot_txn_decide.rs` 提供纯决策逻辑。 | 写后回读与事务目标关联。状态提交及自动回滚依赖用户态到达可访问 `/data` 的阶段。 |
| 安装与模块生命周期 | `module.rs` 和 `installer.sh` 处理外部 ZIP 与脚本，`metamodule.rs` 管理元模块，`builtin.rs` 管理内置文件和配置。 | 外部模块包是特权输入。内置资源与运行时状态有独立生命周期，文件级写入和目录级恢复需分别验证。 |
| 内置引擎与协调脚本 | `userspace/ksud/builtin/tricky_store/` 与 `TA_enhanced/` 由启动流程驱动，受隔离、配置文件、锁及第三方载荷约束。 | 启动完成事件与后台维护分开。跨目录一致性、所有写入进程的锁覆盖及异常恢复仍需运行证据。 |
| 发布与服务端 | `.github/workflows/build-xecpro.yml` 管理构建和分发。`server/publish_site.py` 编排五个发布步骤，`write_version_json.py` 生成更新元数据，`webserver_v2.ps1` 提供上传服务。 | CI 下载资产、构建输出、版本元数据和分发终端构成分段信任链。环境变量承载凭据，客户端信任及实际线上配置另行核对。 |

## 现有设计依据

- UAPI 使用镜像守卫控制漂移。在修改命令号、结构体对齐或缓冲区语义前，应同时核对内核、ksud 和 JNI 的合同。M9 的复制边界及镜像测试见 [测试报告](TEST_REPORT.md)。
- 启动事务已将决策从设备 I/O 拆出。同一份决策源码接受 Host 单测，设备验证覆盖实际分区操作、早期启动失败和恢复路径。相关入口为 [boot_txn.rs](userspace/ksud/src/boot_txn.rs) 和 [boot_txn_decide.rs](userspace/ksud/src/boot_txn_decide.rs)。
- 内置模块发布 stamp 在逐文件写入完成后才提交。stamp 包含格式版、构建版和文件数，现有快速路径还检查文件是否存在。同版同文件数的内容变化仍需独立识别。证据见 [builtin.rs](userspace/ksud/src/builtin.rs)。

## 度量基线

使用工作站已有的 PowerShell `7.6.9` 和 Git for Windows `2.55.0.windows.5`。统计 Git 已跟踪文件中的物理文本行，包含注释和空行。路径、扩展名和排除规则如下，未跟踪内容、前端代码和构建输出均不计入。执行日期与提交同页首。

| 范围 | 扩展名 | 文件数 | 物理行 |
| --- | --- | ---: | ---: |
| `kernel/` | `c h S sh` | 181 | 31,962 |
| `uapi/` | `h` | 6 | 587 |
| `userspace/ksud/src/` | `rs h S sh` | 51 | 25,454 |
| `userspace/ksud/src/`，仅 Rust | `rs` | 47 | 24,699 |
| `userspace/ksud/builtin/` | `sh xml txt json prop rule md` | 54 | 8,383 |
| `server/`，仅 Python | `py` | 3 | 1,283 |
| `scripts/` | `py sh` | 18 | 2,538 |
| `tests/` | `c h py rs toml txt` | 31 | 1,943 |

```powershell
$scopes = [ordered]@{
    'kernel' = '\.(c|h|s|sh)$'
    'uapi' = '\.h$'
    'userspace/ksud/src' = '\.(rs|h|s|sh)$'
    'userspace/ksud/builtin' = '\.(sh|xml|txt|json|prop|rule|md)$'
    'server' = '\.py$'
    'scripts' = '\.(py|sh)$'
    'tests' = '\.(c|h|py|rs|toml|txt)$'
}
foreach ($scope in $scopes.Keys) {
    $files = @(git ls-files -- $scope | Where-Object {
        $_ -match $scopes[$scope] -and $_ -notmatch '/(target|build)/'
    })
    $lines = 0
    foreach ($file in $files) {
        $lines += @(Get-Content -LiteralPath $file).Count
    }
    Write-Output "$scope $($files.Count) $lines"
}
$rust = @(git ls-files -- userspace/ksud/src | Where-Object { $_ -match '\.rs$' })
($rust | ForEach-Object { @(Get-Content -LiteralPath $_).Count } | Measure-Object -Sum).Sum
```

历史报告的 Rust 37 文件、16,485 行与内核 C/H 108 文件、17,398 行来自旧快照。当前表固定了目录和扩展名，内核一行涵盖汇编与 Shell，原始统计脚本未随报告提供，因此无法把数量差异归因到特定重构。仍沿用物理行口径逐文件核对，`lkm_image.rs` 为 3,172 → 3,301，`module.rs` 为 1,384 → 1,665，`dispatch.c` 为 1,233 → 1,487。全仓总行数、Kotlin 19.4% 重复率和历史注释率仅作原报告记录。

| 度量 | 口径与结果 |
| --- | --- |
| Rust、C 风格 | 已有 rustup Clippy `0.1.100` 和本机 clang-format `18.1.8`。本阶段未运行完整 Android lint 和内核格式检查。执行入口按仓库的 `.github/workflows/clippy.yml` 和 `.github/workflows/clang-format.yml`。 |
| 重复率、死代码 | 当前未测得可比较的重复率或死代码数量。`tokei` 和 `detekt` 不在本机 PATH，Kotlin 度量在前端范围。 |
| 依赖 | 人工按入口和调用链核对上方六个组件层，未做全项目依赖图或循环依赖计数。 |

## 后续目标

| 阶段 | 后端目标 | 可验收条件 |
| --- | --- | --- |
| P0-A | 审核特权包安装的输入边界，补齐权限隔离与启动恢复证据。 | 拒绝未授权输入，故障可区分，设备矩阵中的分区与服务行为可验证。 |
| P0-B | 对齐发布 BOM、对应源码、许可证、授权和上游来源。 | 每个实际分发单元能追溯到源码或获准的独立载荷，发布记录可独立复核。 |
| P1 | 梳理安装、镜像处理及内置模块状态的所有权，固定 UAPI 兼容合同。 | 关键状态有可机器读取的诊断证据，重试与故障分支受回归覆盖。 |
| P2 | 扩展后端构建、产物及跨设备验收门禁。 | CI 和设备记录均绑定源码提交与产物摘要，更新、重启和恢复有一致的证据格式。 |
