# XECKernelPro 第三轮缺陷修复记录

分支 `codex/next-31455`，基线 `ff509fbac15b83e7c60a3995b2aab14ca5ba2422`。修复范围为后端、对应回归与审计交付。

## P1 模块配置并发写入丢数据

`module_config.rs::set_config_value` 和 `delete_config_value` 分开读取、修改和保存，两个调用可基于同一旧快照更新。原先 `save_config` 还给同种配置固定的临时文件名，会被并发写入截断或提前重命名。开机与卸载清理也是同一个文件集的写入者。 [生产代码](userspace/ksud/src/module_config.rs)

用 Host harness 在临时目录并发执行 16 个正常配置命令，修前复现重命名源文件缺失。修后所有写入者用配置根下稳定的锁，覆盖读取到持久化替换，清理同样串行。临时文件唯一并在原目录原子替换。读者以打开结果处理文件不存在并维持原有配置格式。实测 1/1，验证两种配置分别有 8 个新键，清除临时配置后持久状态完整，最后卸载清理可见。Harness 在 Host 使用临时路径与模块 ID 桩，执行真实存储与锁代码。 [修前日志](../../_scratch/next-31455/third-round-20261211/config-before-retry.log) · [修后日志](../../_scratch/next-31455/third-round-20261211/config-after.log) · [测试入口](tests/module-config/lib.rs)

## P1 安装状态检查位于锁外

`module.rs::install_module_to_system` 原先先读取元模块状态，再获取锁、恢复旧事务和启动新写入。其他安装可以在两者之间改变状态，普通标记操作也能与日志恢复重叠。手动 preinit 刷新可以基于过时的模块集生成配置。 [生产代码](userspace/ksud/src/module.rs)

将恢复、安装约束检查、脚本、事务完成和 preinit 更新置于同一锁范围。单模块停用、启用、移除、撤销移除和手动刷新也先取得锁并恢复。整套卸载的标记与 prune 阶段进锁。安全模式已持锁，可在不能恢复时执行禁用。重构沿用原有非阻塞 flock 失败语义。 [CLI](userspace/ksud/src/cli.rs) · [卸载](userspace/ksud/src/utils.rs)

`test_module_mutation_order.py` 运行 4 项结构门禁，覆盖旧检查顺序、漏锁入口、安全模式持锁与全量卸载的标记阶段。Android arm64 编译通过。设备的两进程竞争、热安装中断和外部 root 脚本仍需测试。整套卸载后半段会删工作目录和锁目录，也须单独验证。 [回归](userspace/ksud/tests/test_module_mutation_order.py) · [日志](../../_scratch/next-31455/third-round-20261211/backend.log)

## P1 发布错误 APK 或误报上传完成

`publish_site.py::step_apk` 原先仅比对缓存长度，下载摘要只打印。镜像查询结果不会阻止写清单，普通上传判断遗漏 HTTP 响应中的 OpenList 业务码。`write_version_json.py::main` 也只比较镜像大小。结果是更新清单可指向错误文件或错误地报告写入成功。 [发布入口](server/publish_site.py) · [清单入口](server/write_version_json.py)

两个入口均要求 GitHub 资产 SHA-256，写清单前从公开 APK 下载地址回读并验证完整字节。主入口对缓存和下载都做相同校验。缓存替换使用同目录下的独立临时文件。`ol_put` 要求 HTTP 2xx 且 JSON 业务码为 200。保留客户端清单字段。镜像入口新增一次完整回读，HTTP 服务的端到端真实性和生产可达性仍按独立验收跟踪。 [离线回归](server/test_publish_site.py)

7 项用例覆盖同长度坏缓存/下载/镜像、缺摘要、两类上传阶段的业务错误和清单入口成功。修前 1 项通过，6 项失败，其中一个用例的两个子场景各失败，故 unittest 汇总 7 个失败事件。修后 7/7。使用临时目录和测试字节，所有 HTTP 调用均在测试中替换。 [修前日志](../../_scratch/next-31455/third-round-20261211/publisher-before.log) · [修后日志](../../_scratch/next-31455/third-round-20261211/publisher.log)

## P2 M12 启动等待提前完成并漏检末次属性

`TA_enhanced/service.sh::wait_for_boot_completed` 将 `getprop -w` 的成功退出直接视为属性等于 1，原轮询只在睡眠前查询，因此最后一个 5 秒周期内变为 1 时仍返回失败。现提前检查属性，等待后重新读取，并覆盖第 60 秒。仍使用原有 120 秒命令参数和 60 秒轮询预算。 [等待函数](userspace/ksud/builtin/TA_enhanced/service.sh)

生产 Shell 函数的 4 项离线回归使用合成属性和可控时钟，修前 2 项失败，修后 4/4。设备上的属性命令兼容、调度额外开销及开机流程待验证。 [测试入口](userspace/ksud/tests/test_ta_boot_wait.py) · [修前日志](../../_scratch/next-31455/third-round-20261211/backend-before.log) · [修后日志](../../_scratch/next-31455/third-round-20261211/backend.log)

## P2 M13 系统应用缓存被包管理器失败清空

`TA_enhanced/service.sh` 的开机后维护将包管理器输出直接交给 `sed | sort`，并将输出重定向到 WebUI 的系统应用缓存。包管理器失败时，旧文件已经被截断，管道仍可能返回成功。在临时目录执行原管道并使 `pm` 返回 1，实测管道返回 0，缓存变为 0 字节。 [生产入口](userspace/ksud/builtin/TA_enhanced/service.sh) · [修前日志](../../_scratch/next-31455/third-round-20261211/m13-before.log)

`refresh_system_package_cache` 检查包管理器退出状态和有效输出，在同目录独立临时文件完成排序后原子替换。写入、排序或替换失败时保留现有缓存，清理临时文件并记录告警。生产函数离线回归 4/4，覆盖成功、包管理器失败但产生部分结果、空或无效输出，以及排序和替换失败。另一处 `system_app` 的首次填充仍需用设备启动样本验证。 [生产函数](userspace/ksud/builtin/TA_enhanced/service.sh) · [回归](userspace/ksud/tests/test_ta_package_cache.py) · [修后日志](../../_scratch/next-31455/third-round-20261211/backend-m13-final.log)

## 本轮文件

| 用途 | 文件 |
| --- | --- |
| Rust 后端 | [module.rs](userspace/ksud/src/module.rs) · [module_config.rs](userspace/ksud/src/module_config.rs) · [cli.rs](userspace/ksud/src/cli.rs) · [utils.rs](userspace/ksud/src/utils.rs) |
| Shell | [service.sh](userspace/ksud/builtin/TA_enhanced/service.sh) · [本地修改声明](userspace/ksud/builtin/TA_enhanced/NOTICE.md) |
| 发布后端 | [publish_site.py](server/publish_site.py) · [write_version_json.py](server/write_version_json.py) |
| 回归 | [test_publish_site.py](server/test_publish_site.py) · [test_module_mutation_order.py](userspace/ksud/tests/test_module_mutation_order.py) · [test_ta_boot_wait.py](userspace/ksud/tests/test_ta_boot_wait.py) · [test_ta_package_cache.py](userspace/ksud/tests/test_ta_package_cache.py) · [module-config harness](tests/module-config/lib.rs) · [Cargo.toml](tests/module-config/Cargo.toml) · [Cargo.lock](tests/module-config/Cargo.lock) |
| 文档 | [THIRD_ROUND_AUDIT.md](THIRD_ROUND_AUDIT.md) · [BUG_FIX_REPORT.md](BUG_FIX_REPORT.md) · [TEST_REPORT.md](TEST_REPORT.md) · [UNRESOLVED_ISSUES.md](UNRESOLVED_ISSUES.md) · [SECURITY_AUDIT.md](SECURITY_AUDIT.md) |

## 2026-12-11 发布资格验收改动

| 等级与位置 | 触发、根因及影响 | 修复和验证 |
| --- | --- | --- |
| P1 .github/workflows/build-xecpro.yml，Publish GitHub Release | 历史 Release 创建时无目标提交。实测标签码 31443，构建与 APK 31461，公开源码归档指错提交 | 绑定 github.sha，固定发布 Action 修订。分支手动发布入口显式要求 publish，发布作业串行并禁止覆盖已存在资产。工作流 YAML 和脚本语法已验证，GitHub 端待验证 |
| P1 scripts/check_version_monotonic.py | 同码已存在 SemVer Release 时，原只解析数字标签。Git 查询失败返回 0。可通过静态守卫发布无法升级的版本 | 查询分页 Release 列表的 APK 版本。Git 失败中止。已有目标标签或 Release、错误 checkout、APK 包名或版本不匹配、调试 APK 拒绝发布。上传前验签并计算摘要。适用回归见 scripts/test_release_identity.py |

代码改动为 .github/workflows/build-xecpro.yml、scripts/check_version_monotonic.py、scripts/test_release_identity.py。版本冲突未改动，等候候选冻结时选择严格递增的版本码。保护重复标签带来一个操作变化，已存在草稿或同名标签时当前发布入口会中止，需审核已有 Release 后再处理。Workflow 并发锁覆盖此工作流发布作业。外部操作者与其他工作流仍需要独立协调。

[本地回归](../../_scratch/next-31455/release-qualification-20261211/release-identity-unit.log) · [历史标签证据](SOURCE_PROVENANCE.md) · [发布 Action 输入定义](https://github.com/softprops/action-gh-release/blob/88b783939ccdbabad21b9a37510aed7fad5f2e60/action.yml)

## 2026-12-11 真机后端修复

- 热安装升级移动旧 live 目录后中断时，旧版 `initrc refresh` 报 `old live missing; retaining install journal` 并保留模块启动阻断标记。修复后，事务先记录切换阶段和旧目录位置。提交前中断恢复旧目录、元数据及既有待更新目录，提交后将旧目录移入延迟清理区。可选脚本在提交后执行。 [模块事务](userspace/ksud/src/module.rs) · [热安装](userspace/ksud/src/hot_install.rs)
- 挂载态备用守护用 `OwnedFd` 持有传入的 stdio，父进程在等待前关闭副本。为请求收发设置 5 秒超时，修复 `execve` 环境数组的空指针终止及被信号打断时的等待。已在 Android 上执行 socket FD 传递、子进程环境、stdio 和退出码回归。挂载态应用授权仍需适用设备验证。 [守护进程](userspace/ksud/src/su_daemon.rs)
