# XECKernelPro 第三轮工程质量审计

工作树 `codex/next-31455`，基线 `ff509fbac15b83e7c60a3995b2aab14ca5ba2422`，版本码 31461，日期 2026-12-11。该分支起始时领先远端跟踪分支 2 个提交，包含既有未提交后端、内核和 Manager 修改。工作树外保存了审计前的 Git 状态、跟踪文件差异及编辑文件副本。Manager、WebUI 和第三方实现采用只读核对。 [审计基线](../../_scratch/next-31455/third-round-20261211/baseline-status.txt)

审计依据为原始桌面报告、`SECURITY_AUDIT.md`、`TEST_REPORT.md`、`UNRESOLVED_ISSUES.md`、`LICENSE-MATRIX.md` 与 `THIRD_PARTY_NOTICES.md`。两份工程提示词提供背景。原报告中的静态快照和第二轮测试仅用于定位及对照。 [原报告](../../../XECKernelPro_深度审阅报告.md) · [历史审计](SECURITY_AUDIT.md) · [许可矩阵](LICENSE-MATRIX.md) · [第三方声明](THIRD_PARTY_NOTICES.md)

## 模块清单

| 区域 | 模块和构建入口 |
| --- | --- |
| 内核和 UAPI | `kernel/{apatch,core,feature,hook,include,infra,manager,policy,preinit,runtime,selinux,sulog,supercall,tools}`，`Kbuild`、`Kconfig` 和 `uapi/`。 |
| Rust 与内置模块 | 工作区共四个 crate，`ksud`、`ksuinit`、`xecinit`、`xecsu`。其中 `ksud` 包括启动与镜像事务、内核通信、模块归档和生命周期、配置与预启动同步、root 与权限、启动日志、内置模块和 Host 镜像工具。`builtin/` 含 TA_enhanced 和 tricky_store，`bin/` 与 `bundled-modules/` 参与资源打包。 |
| 客户端、文档和站点 | `manager/app` 含 Kotlin/Compose、JNI 和客户端资源。`js/` 提供 WebUI 接口，内置模块带各自的 WebUI 产物。`website/`、`docs/`、`fastlane/` 承载站点、文档和发布元数据。 |
| 发布与检查 | `server/` 含站点生成、APK 发布、版本清单和 HTTP 入口。构建与验证另有 `.github/{workflows,scripts}`、`.cargo/`、`scripts/` 及打包工具。专项套件在 `tests/{kernel,keybox-validation,private-bootlog,module-archive,module-config}`、`userspace/ksud/tests`、Manager 与各 crate 中。 |
| 外部代码及产物 | `third_party/{OhMyKeymint,TEESimulator-RS,ghostlock,susfs4ksu-lkm,tricky-addon-enhanced}`。工作树 `artifacts/` 含 29 张 PNG、2 个 SVG 和 3 个 Python 脚本。 |

## 审计范围和覆盖

| 模块 | 本轮检查 | 尚缺证据 |
| --- | --- | --- |
| 内核控制面与授权 | `kernel/supercall` 的匿名 FD 分配、失败释放、分发器逐命令授权和 M9 容量检查。对照 `kernel/apatch`、`manager`、`policy`、`selinux` 现有 Host 测试，覆盖普通权限、root 和兼容模式的部分分支。 [FD 入口](kernel/supercall/supercall.c) · [命令分发](kernel/supercall/dispatch.c) | 完整 Android UID/SELinux/构建变体矩阵。内核配置、hook 和设备生命周期只抽查了调用边界。 |
| 内核启动、分区和持久化 | `kernel/core`、`runtime`、`preinit`、`feature`、`hook`、`infra`、`sulog`、`tools` 纳入源码检查。追踪 `boot_patch`、`boot_txn`、`boot_txn_decide`、预启动目录及 late-load 的事务落点。 [事务 I/O](userspace/ksud/src/boot_txn.rs) · [预启动同步](userspace/ksud/src/preinit.rs) | 真实分区写入、回读、断电、切槽、冷启动和独立恢复均为 `WAITING_DEVICE`。各子目录的全部生命周期、锁及指针未穷举。 |
| 模块、归档、状态变更及配置 | `module_archive` 校验到解包/脚本入口，`module`、`metamodule`、`installer.sh`、`hot_install`、`preinit`、`module_config` 的更新、删除与开机清理。区分 ksud 入口和 root 模块脚本等独立写入者。 [模块状态](userspace/ksud/src/module.rs) · [归档校验](userspace/ksud/src/module_archive.rs) · [配置存储](userspace/ksud/src/module_config.rs) | 原生安装互斥、脚本中止、安装树恢复和外部写者矩阵待验收。 |
| Android 守护进程及 Host 工具 | `userspace/ksud` 的 `su_daemon`、`ksucalls`、`feature_config`、LKM/BTF、启动流程及相关测试。盘点 workspace 的 `ksuinit`、`xecinit`、`xecsu`，核对启动与请求交界。 [su 守护](userspace/ksud/src/su_daemon.rs) · [工作区](Cargo.toml) | 挂载态守护套接字可达性和阻塞恢复、各 init/client crate 的专项运行与完整并发验证。 |
| 内置模块、TEE 及 Shell | `builtin.rs` 的 stamp 和目录恢复，TA_enhanced 与 Tricky Store 的启动、配置文件、权限和日志。检查原有证书用例边界。 [内置树准备](userspace/ksud/src/builtin.rs) · [Shell](userspace/ksud/builtin/TA_enhanced/service.sh) | 原生锁、停机条件、受信任来源和证明一致性。第三方源码无完整逐函数审阅。 |
| 发布、CI、许可及构建 | `server` 的 APK 缓存、上传、下载回读和版本清单，CI、UAPI、许可守卫，以及 `artifacts/` 现有内容。第三方清单包括 GhostLock、OhMyKeymint、susfs4ksu-lkm、TEESimulator-RS、tricky-addon-enhanced 及历史 APK、LKM 和工具嵌入件。 [发布入口](server/publish_site.py) · [CI](.github/workflows/build-xecpro.yml) · [逐包历史证据](SECURITY_AUDIT.md#第二轮发布资产复核) | 无本轮上线或正式发布包。实服接口、生产 https 和签名链、对应源码及授权状态尚待确认。 |
| Manager、WebUI、站点及文档 | 只读检查远程调用、备份和明文流量策略、页面入口、旧资源引用，以及 `website`、`js`、`docs`、`fastlane` 的职责。 [Manifest](manager/app/src/main/AndroidManifest.xml) · [Gradle](manager/app/build.gradle.kts) | Manager 与 WebUI 的全量语言、性能指标、页面兼容和端到端用例未测。审计期间另有 6 个 Manager 文件字节变化及 3 个新增文件，详见工作树外摘要。本轮补丁均在后端及审计文档。 [前](../../_scratch/next-31455/third-round-20261211/manager-before.txt) · [后](../../_scratch/next-31455/third-round-20261211/manager-after.txt) |

### 原有回归的有效性

- **归档 7 项**直接调用生产归档解析与验证，覆盖正常及单层包装 ZIP、危险路径、规范化后重名、链接、超限尺寸、实际解码尺寸错误和未索引中央目录记录。生产安装使用同一私有副本继续解包并传给脚本。测试边界止于归档判定，设备侧安装中止后旧版本与活动树的实际状态仍需核验。 [归档用例](tests/module-archive/lib.rs) · [安装调用](userspace/ksud/src/module.rs)
- **启动事务 14 项**直接调用生产决策，覆盖各阶段恢复、同次启动、后继镜像、切槽和未可读目标。测试输入为已归纳的观察值，断言决策动作。事务日志刷盘、备份有效性与块设备副作用由 I/O 层承担，需设备验收。 [启动决策](userspace/ksud/src/boot_txn_decide.rs) · [事务 I/O](userspace/ksud/src/boot_txn.rs)

## 新缺陷与未决风险

| 严重级别 | 状态 | 结论 |
| --- | --- | --- |
| P1 | `CONFIRMED_FIXED` | 模块配置更新可丢失，临时与持久配置的并发写入争用固定临时文件。生产代码在独立 Host 测试中重现，修后保留双方各 8 个键，清理结果可验证。Android 断电持久性为 `WAITING_DEVICE`。 [修复与复现](BUG_FIX_REPORT.md) |
| P1 | `CONFIRMED_FIXED` | 两个发布入口曾按大小接受镜像字节错误，上传业务错误也可能被视为完成。现对缓存、下载和公开镜像回读比对发布 SHA-256，上传成功还需业务码 200。生产镜像与相应 API 的运行验收为 `WAITING_EXTERNAL`。 [修复与复现](BUG_FIX_REPORT.md) |
| P1 | `CONFIRMED_FIXED` · `WAITING_DEVICE` | 一般模块安装与元模块状态检查同锁，普通标记命令及手动 preinit 刷新纳入互斥范围。本轮验证的是调用顺序和 Android 编译。设备多进程争用、全量卸载后半段及第三方写入者仍需单独验收。 [修复与复现](BUG_FIX_REPORT.md) |
| P2 | `CONFIRMED_FIXED` · `WAITING_DEVICE` | M12 等待函数曾把命令成功当作开机完成，并漏查最后一次轮询。生产函数离线回归重现两种错误后通过。 [修复与复现](BUG_FIX_REPORT.md) |
| P1 | `POTENTIAL_RISK` · `WAITING_DEVICE` | `su_daemon.rs::run_daemon` 串行处理连接，`handle_client` 先收请求体再执行 UID 授权。慢连接可能影响后续合法请求。能否由普通应用到达该挂载态 socket 取决于目录权限和 SELinux。按正常授权和拒绝路径测响应预算，再决定授权提前、读超时和并发策略，避免误伤已有客户端。 [守护进程](userspace/ksud/src/su_daemon.rs) |
| P1 | `POTENTIAL_RISK` · `WAITING_DEVICE` | hot install 和开机目录切换包含多次 rename/清理。失败窗口需要设备回归界定，尤其是新目录已就位而备份清理失败，以及中断后旧树与日志的恢复。重试验收必须同时核对 live、staging、backup 和 preinit。 [热安装](userspace/ksud/src/hot_install.rs) · [开机激活](userspace/ksud/src/module.rs) |
| P2 | `CONFIRMED_FIXED` · `WAITING_DEVICE` | M13 开机后包管理器失败导致 WebUI 系统应用缓存清空的缺陷已修，旧快照保留。另一处 `system_app` 首次填充仍在等待前，属于 `POTENTIAL_RISK`，需验收首次运行和包管理器晚就绪。 [修复与复现](BUG_FIX_REPORT.md) |
| P2 | `CONFIRMED_BUG`（测试契约） | Host 的 BTF 测试期望拒绝冲突 `LOADING_MODULE` 值，生产转换当前不消费该枚举。补 fixture 后用例仍失败。生产影响尚未确认，需用受支持的 BTF 样本明确实际 ABI 契约，再确定拒绝规则。 [转换及测试](userspace/ksud/src/lkm_image_btf.rs) |
| P2 | `POTENTIAL_RISK` · `WAITING_DEVICE` | M9 当前代码对短缓冲拒绝复制，同时将零容量改为 `-EINVAL`。HEAD 仍有 4096 字节回退。需锁定旧客户端的零容量实际用法和短/等长边界，确认兼容策略后处理。 [分发器](kernel/supercall/dispatch.c) |
| P0-B | `RELEASE BLOCKER` · `WAITING_EXTERNAL` | 第二轮记录的 13 个资产和摘要仍是最近的逐包发布证据。标签与实发构建源码错位，且对应源码、许可证或再分发依据有缺口。本轮 `artifacts/` 只有截图、概念稿与辅助文件，无可替代的正式包。许可守卫通过仅覆盖仓库声明。 [供应链证据](SECURITY_AUDIT.md#第二轮发布资产复核) |

## 原报告逐项复核

| 编号 | 当前证据与裁定 |
| --- | --- |
| S1、S10、M18 | 旧 hidepack 路径在当前搜索范围未找到。部分 CI 下载已有 pin，仍须追客户端当下的明文更新、签名、来源和特权安装链。远程 API 与全域 cleartext 仍有静态证据。发布摘要修复只覆盖服务端入口。 |
| S2、S4、S9 | 证书验证和部分候选写入锁、原子替换已有实现。不可信候选、密钥来源授权、多写入者和断网恢复仍有 `WAITING_DEVICE` / `WAITING_EXTERNAL`。 |
| S3、S11 | 内置禁用与旧路径清理有现行分支。当前真机的禁用持久性、卸载、降级和旧副本清理尚未验证。 |
| S5 | 备份、事务阶段、写后回读与回滚决策已实现。纯决策 14/14。分区保护配置与真实启动失败、恢复及断电另验。 |
| S6 | 目前 vendored 源码与构建入口部分可查。对应源码和授权证据缺口沿用 P0-B。 |
| S7 | 旧 XOR 存储已被当前内置资源安装路径替代。资源内容和设备持久化状态依据当前实现复核。 |
| S8 | Manager/WebUI 仅只读。当前设备端的真实配置入口、页面和信息消费证据待补。 |
| S12、M10、M19 | SHA-256 stamp 覆盖编译时路径和字节，同版本同文件数换包可从实现识别。stamp 匹配后本地文件检查依赖存在性，损坏或断电恢复及运行副本一致性仍待专项。 |
| M1 | Manager 远程 HTTP、全域明文策略与 `allowBackup=true` 现行。凭据实际写入、备份排除和外部传输作用域仍须按调用链验证。 |
| M2 | Tricky Store SELinux 通配规则仍可见。需现场核验有效权限和必要性。 |
| M3 | 现有配置保护和替换控制已覆盖部分入口。不同引擎和外部写入者并存需按设备验证用户配置覆盖边界。 |
| M4 | TA_enhanced 启动脚本已有日志目录辅助逻辑，Tricky Store 当前也有日志点。开机实际日志可达性及失败诊断未验收。 |
| M5 | 当前仍需把状态文件生产者、读取者及旧路径使用情况按配置验证，保留潜在死管道结论。 |
| M6 | 直接复跑生产归档校验器 7/7。实际脚本、解包、拒绝和安装回退需真机。 |
| M7 | 构建脚本有 Git 失败回退。干净无 Git 源码包仍未验证。 |
| M8 | CI 已有内核 Host、私有启动日志和 Manager 单测。完整 Rust Host、归档、启动事务及新增用例的持续门禁仍有缺口。 |
| M9 | 容量拒绝与零容量兼容差异参见上表。 |
| M11 | 当前 wrapper 有轮询和预算。早期属性值缺失、超时与后继阶段须真机验收。 |
| M12 | 两个可达判断缺陷已修。ROM 兼容及真实启动仍待设备。 |
| M13 | 开机后缓存失败清空已修。另一处 `system_app` 仍在等待前首建，需用设备证据确认晚就绪时的影响。 |
| M14 | 未获得现版本计数准确性的动态证据。保留 Shell 子进程计数与日志对应检查。 |
| M15、M16 | 密度/字体缩放及语言完整度属于只读前端审计。原报告数量与性能数据未复测。 |
| M17 | installer 兼容函数和可刷 ZIP 分支仍有代码。删除前须覆盖完整入口与间接调用。 |
| M20、M21 | 旧延迟函数已简化为立即返回，MainActivity 现有 NavDisplay 转场。一次性预组合的首帧成本仍需实测。 |
| L1、L2、L3 | 旧 PATH 项仍可见。文件权限需按当前文件和有效目录策略核查。当前扫描未追到原 hbk 的 `/dev/random` 行，不继承旧阻塞结论。 |
| L4、L5、L6、L7、L8、L9 | Kotlin 资源、设计令牌、注解、旧设计文档和装配壳属于前端质量项。当前未完整重算与逐资源验证。 |
| L10 | 属性匹配仍需按现行函数调用与正则转义行为复核。 |
| L11、L12 | CI 仍有浮动 Actions 标签。现工作树将 TA_enhanced 加入 error 级 ShellCheck，完整级别尚有诊断。 |
| L13、L14、L15 | 更新日志组织、重复目录创建和属性规则都是维护项。保留候选，清理前需先验证命令用途及运行入口。 |
| L16 | 启动编排存在独立阶段预算与顺序门禁。设备实际时间预算和仓库其余 TODO 未穷举。 |
| TEE-1 至 TEE-8 | 分别追踪 S4、S3、S2、S8、S12、S9、S11、S6。其中 TEE-8 为 P0-B。 |
| TEE-9、TEE-10、TEE-11 | 当前脚本仍有多目录、多来源和独立写入路径。以运行中的配置归属及受信任来源判据做隔离验收。 |
| TEE-12 | `WAITING_DEVICE`。用可信验证器和真实证明比对当前设备基线。 |
| TEE-13、TEE-14 | 分别并入 M2 与 L1–L3。 |
| Q1、Q8 | 部分 CI 门禁真实存在，release lint 关闭。仍缺全量回归矩阵、质量 lint 与依赖审计证据。 |
| Q2、Q3 | 重复率未以同口径重算。LKM 镜像、模块生命周期与 Manager 页面依然有大文件。BTF、归档和事务决策已有独立文件。继续分拆需明确边界及回归收益。 |
| Q4、Q5 | M13 包缓存失败保留旧文件并告警。明文传输、备份与 SELinux 安全默认值仍待验收。 |
| Q6、Q7 | 部分资产已绑定哈希，浮动 tag 与发布源码错位依旧。文档路径与行为一致性审计尚无全仓门禁。 |
| U1、U2 | `getColorsCss()` 已被 Java 文件处理器调用，旧零引用判断过时。导航多入口成本待运行指标。 |
| U3、U4、U5、U6、U7 | KPM 原界面路径未在本轮当前入口搜索中复现。其余转场、超时、密度及手势为只读候选，缺设备测量。 |
| U8、U9、U10 | Rust/Shell 函数名契约仍依赖脚本拼接，改名失败行为需被测试。后台镜像循环、更新工作流及其当前活跃消费者需逐配置核实，当前证据不足以删除。 |
| U11、U12 | resetprop 链接现在先创建临时链接再替换，匹配时跳过。三份 19094 字节 UAPI 镜像一致。 |
| 死代码、退役 KPM、重复管线与资源 | Rust 旧符号中若干已消失，仍见 `join_paths` 和 Rust 的 `get_current_time` 定义。Shell 搜索仍见 `detect_language`、`setup_flashable`、`check_sepolicy`、`request_zip_size_check` 定义。检查未穷举动态入口，保留 feature、资源与脚本。两条发布工作流仍需关注相同工作重复和产物漂移。 |

原报告的 B 级标准尚无达标证据。仍缺同口径重复率、线上安全默认值、全链路设备回归和供应链验收。当前可以进行本机回归及独立设备验证，正式发布由 P0-B 阻断。 [本轮实测](TEST_REPORT.md#2026-12-11-第三轮实测) · [后续验收](UNRESOLVED_ISSUES.md#第三轮缺陷与验收条件)
