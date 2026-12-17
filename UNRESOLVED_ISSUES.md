# XECKernelPro 后端未决问题

> **2026-12-17 第三版审计更新（31468 基线）**：第三版《审计.md》新增/修正 S-1～S-4 与 M-1～M-8、L-1～L-8，逐项处置见 [`docs/audit-response-2026-12-17-v3.md`](docs/audit-response-2026-12-17-v3.md)；本文件保留 31461 基线的测试记录，31468 的最新验证结果见该回应与 `SECURITY_AUDIT.md`。
首轮审计 2026-12-10，第二轮复核 2026-12-11。工作树 `codex/next-31455`，HEAD `ff509fbac15b83e7c60a3995b2aab14ca5ba2422`，`versionCode=31461`。问题编号沿用桌面的《XECKernelPro 深度技术审阅报告》。 [本轮实测](TEST_REPORT.md#2026-12-11-第二轮实测)

## 优先级与验收条件

| 优先级 | 原报告项 | 当前证据与影响 | 验收条件 |
| --- | --- | --- | --- |
| P0-A | S1、S10、M6、M18 | 特权安装的端到端拒绝行为尚未确认。部分 CI 下载已校验哈希，安装入口已有锁与日志。模块 ZIP 校验器的 Host 回归 7 项通过，设备上的特权安装拒绝与失败回滚仍未验证。 [安装实现](userspace/ksud/src/module.rs) · [归档校验器](userspace/ksud/src/module_archive.rs) · [发布工作流](.github/workflows/build-xecpro.yml) | 对实际发布包验证来源、包身份、权限范围。归档和更新拒绝未经信任或越界的内容，失败后无部分安装。 |
| P0-A | S5，分区保护卡启动症状 | 已核对启动事务源码与 14 项纯决策测试，本机 harness 实测 14 passed，0 failed。真实分区写入、回读、设备回滚和独立救援未执行。 [事务实现](userspace/ksud/src/boot_txn.rs) · [测试记录](TEST_REPORT.md) | 在支持的设备组合上核对目标分区、备份完整性、冷启动和回退。保留 ROM、KMI、槽位及对应产物证据。 |
| P0-A | S3、S11 | 内置禁用和移除分支存在。历史报告的卸载、降级和异常自删除问题缺当前设备证据。 [内置安装](userspace/ksud/src/builtin.rs) | 验证禁用在重启后持续生效，失败可诊断，恢复不会覆盖其他已安装模块。 |
| P0-A | M2、L2、TEE-13、TEE-14 | 规则存在通配授权，敏感材料文件权限与目录属主仍需按运行态确认。 [SELinux 规则](userspace/ksud/builtin/tricky_store/sepolicy.rule) | 以具体操作为单位核对最小权限，验证未授权访问被拒绝并确认正常服务启动。 |
| P0-A | S2、S4、S9、M3、TEE-9/10/11 | 部分代码具有锁和原子替换，部分离线与合成输入测试已过。设备上的全写入者覆盖、跨模块配置归属、备份与恢复仍缺证据。 [内置模块](userspace/ksud/builtin/) · [可靠性测试](scripts/test_tee_reliability.py) | 在原生锁环境和设备上验证互斥、断网、进程中止后的状态完整性及告警。确认敏感资产来源并防止任何不受信任的候选被安装。 |
| P0-A，设备验收 | M11、M12 | M11 现有等待预算和超时日志。M12 在后台先限时调用 `getprop -w`，失败后有限轮询。已在当前 ROM 确认 `getprop -w` 返回 255，报告 `invalid option -- w`。设备端实际开机阶段与其他 ROM 的等待行为仍未验证。 [M11 脚本](userspace/ksud/builtin/TA_enhanced/prop.sh) · [M12 脚本](userspace/ksud/builtin/TA_enhanced/service.sh) | 按验收表记录属性值、耗时、返回、超时和后续阶段。覆盖 `getprop -w` 返回 0 时属性仍非 `1` 的分支。 |
| P0-A，设备验收 | TEE-12 | 系统补丁级别与硬件安全状态及证书证明的实际一致性未知。 | 在同一受控设备和构建上对比可信采集结果，记录差异与校验决定。此证据用于受影响的状态一致性与证明验收。 |
| P0-B | S6、TEE-8、L11 | 公开发布 13/13 个资产与 GitHub 摘要一致。发现发布标签指向 31443，APK 与构建记录对应 31461。各包的对应源码和上游构建关联、相关许可及分发授权仍有缺口。部分 Action 使用浮动 tag。 [逐包审计](SECURITY_AUDIT.md#第二轮发布资产复核) | 为实发字节提供可验证的正确源码与构建关联。补齐每个组件的许可证、适用 NOTICE 和必要授权，或对缺少依据的组件移除或替换后复验。 |
| P1 | S12、M10、M19 | 当前 stamp 的 SHA-256 绑定资产路径与编译时字节摘要，能识别同版同文件数的包内变化。stamp 匹配时只检查设备文件存在。设备本地同长度损坏、断电恢复和日志仍缺验证。 [内置安装](userspace/ksud/src/builtin.rs) | 分别验收包内更新、设备文件损坏和安装中断。验证可诊断、可重试并按预期恢复。 |
| P1 | Windows Host BTF 测试契约 | `rejects_conflicting_loading_module_values` 两次实测均返回 `Ok(KernelBtf)`。测试与转换代码自 `12fd189e` 未改，实际设备影响和平台特异性待验证。 [实测与分析](TEST_REPORT.md#历史失败与修复复核) | 明确生产转换契约及是否应拒绝冲突枚举值。按契约校验修复并在受支持平台跑完整 Host 套件。 |
| 环境性问题 | Windows Host LKM fixture | 工作树缺 CI 暂存的 Android 12 / 5.10 模块。原运行 33 通过、2 失败，隔离副本中补入已验证的发布模块后 34 通过、1 失败，发布布局测试恢复通过。 [日志](TEST_REPORT.md#2026-12-11-第二轮实测) | 在标准 Host 验证流程中提供与源码对应、摘要固定的 fixture，明确缺失时的准备步骤。 |
| P1 | M4、M5、M13、M14、L3、L10、L14 | 启动日志、状态消费、早期包清单、Shell 计数、随机源和脚本清理需针对当前可执行链复核。现有 Tricky Store 启动脚本包含日志目录创建。 [模块脚本](userspace/ksud/builtin/tricky_store/service.sh) | 对每个问题记录当前生产者与消费者，按启动阶段验证日志、错误、清单和计数，标注已废弃路径。 |
| P2 | M7、M8、L12、L16 | Rust 构建有读取 Git 失败时的版本回退。无 Git 的源码包构建未执行。CI 已有功能回归，Windows 仍缺部分 Linux 测试证据；TA_enhanced 仍在 ShellCheck 排除列表。启动代码已有阶段等待预算。 [构建配置](userspace/ksud/build.rs) · [ShellCheck](.github/workflows/shellcheck.yml) · [启动编排](userspace/ksud/src/init_event.rs) | 优先补 Linux 私有启动日志、sanitizer、原生锁及无 Git 的源码包构建结果，再逐项核对剩余静态质量缺口。 |

## 发布状态

- `RELEASE BLOCKER`，P0-B 新增发布标签与构建源码错位，现有来源、许可证与分发授权缺口继续阻塞正式发布。已完成逐包资产盘点和可获取证据核验。 [供应链清单](SECURITY_AUDIT.md#第二轮发布资产复核)
- `待真机验收`，分区写入、冷启动、设备回滚、安装失败清理、M11/M12 与 TEE-12。ADB 基线已采集，MiuiX 独立预览包导航通过。M12 已完成命令能力探测。 [设备验收表](TEST_REPORT.md#后端真机验收清单)
- `本机无法运行`，私有启动日志 Linux 特性、ASan/UBSan 和原生锁用例。下一条可复现命令及确切失败点已记录。 [Host 与 Simulation](TEST_REPORT.md#host-与-simulation)

## 历史缺陷跟踪

以下索引列出原报告全部 49 个编号在本次交付中的落点。未逐项验证的条目保留原编号，避免把旧快照结论套到现版本。

| 编号 | 本轮记录 |
| --- | --- |
| S1、S2、S3、S4、S5、S6、S7、S9、S10、S11、S12 | 已纳入上方事项或 [安全审计](SECURITY_AUDIT.md)。S7 旧 XOR store 已由当前内置安装实现取代。 |
| S8 | WebUI 可达性属于前端范围，后端状态可观测性按 M5、M19 跟踪。 |
| M1 | Manager 凭据存储属于前端范围。服务端凭据扫描已过，远程传输按 S1 跟踪。 |
| M2、M3、M4、M5、M6、M7、M8、M10、M11、M12、M13、M14、M18、M19 | 已纳入上方事项。 |
| M9 | 源码可见复制前容量检查，UAPI 守卫通过。设备上的边界与兼容行为仍待测。 [安全审计](SECURITY_AUDIT.md) |
| M15、M16、M20、M21 | 前端布局、文案与转场，本轮范围外。 |
| M17 | 未裁定 Magisk 兼容分支的可达性。删除前需要按受支持的安装环境证明分支不可达。 |
| L1、L15 | 旧脚本路径和属性规则尚未逐条核实，保留为后端待复核项。 |
| L2、L3、L10、L11、L12、L14、L16 | 已纳入上方事项。 |
| L4、L5、L6、L7、L8、L9 | 前端及其设计记录，本轮范围外。 |
| L13 | 发布日志组织方式，本轮保留现状。 |

可进入非发布验证。当前工作树的归档测试 7/7、启动事务 14/14，Android arm64 API 26 调试构建在本机两次一致。分区写入验收要求确认可恢复的设备和 ROM/KMI 组合、明确分区及槽位、保留设备外哈希备份、验证独立恢复路径并取得用户针对该操作的授权。正式发布仍受 P0-B 阻塞。

## 第三轮缺陷与验收条件

| 项目 | 状态 | 责任边界与验收条件 |
| --- | --- | --- |
| P0-B 供应链 | `RELEASE BLOCKER` · `WAITING_EXTERNAL` | 发布负责人需按实际资产逐包提供匹配源码与构建记录、许可证和分发授权。先修正实际发布标签指向与 APK 构建的对应关系。已有代码修复和许可守卫结果不解除发布阻断。 [供应链清单](SECURITY_AUDIT.md#第二轮发布资产复核) |
| P0-A 启动与安装权限 | `WAITING_DEVICE` | 设备验收需运行确认身份和摘要的构建。对分区写入、冷启动、设备回退及安装中断使用第二轮验收表。核对救援路径后，按授权的设备和目标分区执行写入。 [设备验收表](TEST_REPORT.md#后端真机验收清单) |
| P1 模块配置 | `CONFIRMED_FIXED` · `WAITING_DEVICE` | Host 16 路写入与磁盘副作用断言通过。设备端验证新老进程并存、配置文件权限、进程中止和断电后可读性，核对不同作用域配置不串写。全量卸载移除根目录时另验。 [修复](BUG_FIX_REPORT.md) |
| P1 模块安装与标记 | `CONFIRMED_FIXED` · `WAITING_DEVICE` | 模块入口顺序与 Android 编译通过。实机并发执行两个无害安装与标记操作，确认忙状态可重试、只保留预期元模块、日志恢复后的状态与 preinit 一致。全量卸载后半段、hot install 切换、独立脚本写入者仍是 `POTENTIAL_RISK`。 [第三轮报告](THIRD_ROUND_AUDIT.md) |
| P1 APK 镜像发布 | `CONFIRMED_FIXED` · `WAITING_EXTERNAL` | 离线 7/7。发布负责人用独立镜像确认 OpenList 业务响应、公开 APK 回读与版本清单，核对服务端明文传输、访问控制、签名信任链和发布重试。 [测试](TEST_REPORT.md#2026-12-11-第三轮实测) |
| P1 挂载态 root 守护 | `POTENTIAL_RISK` · `WAITING_DEVICE` | Android 维护者验证 SELinux、目录和 socket 的有效权限，确认合法请求与普通连接的响应预算及恢复，依据结果调整授权顺序和连接时限。 [调用链](userspace/ksud/src/su_daemon.rs) |
| P2 M12 启动等待 | `CONFIRMED_FIXED` · `WAITING_DEVICE` | Shell 离线 4/4。保留 M11、M12、TEE-12 验收表，用实际开机阶段和受支持 ROM 采集属性、超时和后续任务证据。 [设备验收表](TEST_REPORT.md#后端真机验收清单) |
| P2 M13 包清单 | `CONFIRMED_FIXED` · `WAITING_DEVICE` | 离线验证包管理器失败保留上一次缓存。设备侧核对缓存权限、写入失败告警和 WebUI 应用列表，单独验证 `system_app` 首次填充早于包管理器就绪的 `POTENTIAL_RISK`。 [修复记录](BUG_FIX_REPORT.md) |
| P2 M9 零容量兼容 | `POTENTIAL_RISK` · `WAITING_DEVICE` | 兼容负责人确认旧调用者是否依赖默认 4096 容量，保留显式容量保护，测试短、等长、零值和错误指针分支。 [安全审计](SECURITY_AUDIT.md) |
| P2 BTF 测试契约 | `CONFIRMED_BUG`（测试契约） | 补 fixture 后完整 Host 仍有此失败。模块工具维护者用受支持镜像样本确定枚举是否应参与 ABI 验证。生产影响未证实。 [本轮失败](TEST_REPORT.md#历史失败复核) |
| Host fixture 及 Linux 专项 | `WAITING_EXTERNAL` | 摘要已核对的资产恢复隔离版 fixture 用例，标准 CI 仍需提供与源码对应的 Android 12/5.10 fixture。Linux 私有启动日志和 sanitizer 需在能够运行该用例的 Linux 环境重跑。 [测试报告](TEST_REPORT.md#2026-12-11-第三轮实测) |

本节状态反映第三轮实测。前文保留第二轮据以制定验收的记录。可进入非发布验证，正式发布仍受 P0-B 阻断。

## 2026-12-11 正式发布资格验收未决项

| 类别 | 状态与后续验收 |
| --- | --- |
| P0-A 启动与权限 | 部分通过。已核对双槽六份分区备份的全量摘要，并在真机完成 `boot_b` 原件 fastboot 写回、后端直刷、启动提交及持久化回滚状态恢复。发布候选镜像、真实 A/B 自动回退、断电中断、Root 授权链和 SELinux 最小权限仍待验收。 [设备矩阵](DEVICE_ACCEPTANCE.md) |
| P0-B 供应链 | RELEASE BLOCKER · WAITING_EXTERNAL。13 个资产摘要和 389 个条目已记录。仍需逐 KMI 和 APK/ZIP 对应源码、准确构建输入、OMY 适用分发条件与敏感资产授权。 [供应链](RELEASE_COMPONENT_INVENTORY.md) · [授权](REDISTRIBUTION_AUTHORIZATION.md) |
| P1 历史标签与源码错位 | 历史标签错位已重新证实。新发布路径本地守卫回归已过，CI 端发布与产物对应待验证。当前 versionCode=31461 与已公开版本冲突。 [源码](SOURCE_PROVENANCE.md) · [修复](BUG_FIX_REPORT.md) |
| 目录模式与 SELinux | POTENTIAL_RISK。子目录 0777，父目录 root:root 0700，普通 ADB Shell 无可写权限。其他调用域及实际授权仍待验证。 [设备观察](DEVICE_FAILURES.md) |
| Windows Host | 33/35。本轮复现标准工作树 fixture 缺失与 BTF 契约失败。此前隔离 fixture 34/35，BTF 仍缺受支持样本和契约裁定。 [实测](TEST_REPORT.md#2026-12-11-正式发布资格实测) |
| 现装与候选验收 | 隔离安装和升级已通过。需在正式候选字节可用后确认签名、安装路径、恢复条件和安装许可。 [设备日志](DEVICE_TEST_LOG.md) |
| CI 与独立镜像 | WAITING_EXTERNAL。需真实 CI 运行、工件对应和独立镜像业务验收。 [门禁](RELEASE_QUALIFICATION_REPORT.md) |

## 2026-12-11 后端真机回归后剩余项

- 热安装目录切换与普通安装失败恢复已修复并实测。旧版已留下、且缺少旧树位置的热安装日志仍需按现场文件辨认。安装时拒绝并发禁用、启用与禁用及卸载标记与撤销均通过。最后一次卸载重启后，ADB、fastboot 和 Windows 均未识别到手机，启动清理与测试夹具状态待恢复连接后复查。全量卸载仍待验收。 [测试记录](TEST_REPORT.md#2026-12-11-后端真机回归)
- 挂载态备用守护已修复 stdio 描述符回收、进程环境传递及收发超时。5.10 真机只验证了本地 socket 与子进程用例。低于 5.10 的 init、应用 UID 授权、SELinux 可达性以及并发请求仍待同型设备验证。 [修复记录](BUG_FIX_REPORT.md#2026-12-11-真机后端修复)
