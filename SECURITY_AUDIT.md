# XECKernelPro 后端安全审计

审计首轮 2026-12-10，第二轮与第三轮复核 2026-12-11。工作树 `codex/next-31455`，HEAD `ff509fbac15b83e7c60a3995b2aab14ca5ba2422`，`versionCode=31461`。工作树结论基于当前实现和本机测试，公开资产的来源见逐包复核。 [第三轮审计](THIRD_ROUND_AUDIT.md)

> **2026-12-16 后续处置**：本文件保留 31461 基线的历史结论。之后一轮独立审计（`审计.md`）指出的问题已逐项对照修复或登记，见 [`docs/audit-response-2026-12-16.md`](docs/audit-response-2026-12-16.md)。其中工作流 Action 固定 SHA、`secrets: inherit` 移除、Tee 载体 SELinux 规则收敛、OMY 授权记录版本对齐均已完成；OMY 对应源码/授权的外部确认仍列在回应文档的未结项中。

## 信任模型

| 边界 | 必须验证的属性 | 当前证据 |
| --- | --- | --- |
| 非特权进程 → 内核控制面 | 调用授权、结构体大小、用户缓冲区范围和失败语义 | UAPI 三份镜像一致。M9 的复制长度在分发器中受调用方容量约束。实机权限和兼容性矩阵待跑。 [分发器](kernel/supercall/dispatch.c) |
| 外部包 → 特权安装器 | 来源真实性、受限归档解包、安装失败后可恢复 | 模块 ID、安装锁和恢复日志已有实现。生产 ZIP 校验器现有 7 项 Host 回归覆盖路径穿越、链接、重复名和解压尺寸。实际发布包签名、设备端拒绝行为与失败回滚仍待验收。 [模块安装](userspace/ksud/src/module.rs) · [归档校验器](userspace/ksud/src/module_archive.rs) · [安装脚本](userspace/ksud/src/installer.sh) |
| 镜像写入 → 设备重启 | 备份完整、回读一致、回滚限定目标、独立救援 | 静态确认了写后回读及目标约束。纯决策测试覆盖后续合法刷写、A/B 槽回退、失败恢复和重试。早于 `/data` 可用的故障需独立救援。 [事务 I/O](userspace/ksud/src/boot_txn.rs) · [决策测试](TEST_REPORT.md) |
| 模块脚本 → 系统服务及持久化 | 最小权限、完整文件替换、锁覆盖、可审计状态 | 发现 Tricky Store 的通配 SELinux 授权。部分写入路径已有锁及替换机制，完整写入者清单和设备并发证据有缺口。 [SELinux 规则](userspace/ksud/builtin/tricky_store/sepolicy.rule) |
| 远程源 → CI → 发布端 → 设备 | 固定来源、隔离发布密钥、校验分发资产、客户端拒绝无效来源 | CI 对部分下载及包内条目实施 SHA-256 检查。2026-12-16 已将全部远程 Action 固定 commit SHA、移除 `secrets: inherit`（见回应文档）。服务器脚本凭据扫描通过，运行中的入口和最终客户端验签尚未验收。 [发布工作流](.github/workflows/build-xecpro.yml) · [服务端脚本](server/publish_site.py) |

## 原报告重点复核

| 项目 | 本轮结论 | 余项与依据 |
| --- | --- | --- |
| S1、S10、M18 远程安装来源与授权 | 静态证据不足以确认原报告的端到端描述适用于当前版本。已定位部分供应链哈希检查。 | 逐项核对实际发布包、签名者、权限授予策略及请求拒绝行为。 [发布工作流](.github/workflows/build-xecpro.yml) |
| S2、S4、S9 证书信任及配置并发 | 证书校验 Host 套件有 32 项通过。资产新鲜度仅有离线脚本结果。脚本可见部分锁保护。 | 设备端真实证书信任、撤销、失败处理和全写入者覆盖待验证。仓库内随包材料须确认来源与分发依据。 [校验测试入口](tests/keybox-validation/lib.rs) · [测试报告](TEST_REPORT.md) |
| S3、S7、S12 内置模块生命周期 | 当前源码可见禁用状态处理和运行树移除路径。旧 XOR store 机制已移除。第二轮确认 stamp 的 SHA-256 绑定嵌入资产路径和字节摘要，可识别同版同文件数的包内变化。 | stamp 相同时快速路径检查设备文件是否存在。M10 本地同长度损坏、断电恢复、禁用跨重启及降级范围仍待设备验证。 [内置安装](userspace/ksud/src/builtin.rs) |
| S5、M9 分区安全和复制边界 | 当前加载器残留检查退出 0。保留的启动镜像安装路径有事务处理。`list_try_umount` 在复制前比较调用方容量，空间不足返回 `-ENOSPC`。当前工作树对 `buf_size=0` 返回 `-EINVAL`，基线提交对此值按 4096 字节处理。 | 分别验收旧调用方零容量兼容、当前镜像写入和原报告的分区保护卡启动症状。 [加载器守卫](scripts/check_no_kpm.py) · [分发器](kernel/supercall/dispatch.c) |
| M2、TEE-13 最小权限 | 31461 基线规则包含 `file *`、`dir *`、`sock_file *`、`process *`；2026-12-16 已收敛为具体权限集并移除 `shell_data_file` / `platform_app` 整类授权。 | 仍需真机 AVC 验收确认无遗漏拒绝。 [SELinux 规则](userspace/ksud/builtin/tricky_store/sepolicy.rule) |
| M6 ZIP 与符号链接 | 当前实现包含模块 ID、安装事务和归档路径、链接、重名、解压尺寸校验。直接包含生产校验器的 7 项 Host 回归全部通过。 | 设备端安装与失败清理、实际包签名和外部来源拒绝仍需验收。 [归档校验器](userspace/ksud/src/module_archive.rs) · [测试报告](TEST_REPORT.md) |
| M8、L11、L12 质量门禁 | CI 已包含 Host C、Rust、UAPI 及许可证守卫，原报告的“仅格式检查”已过时。当前可见浮动 Action tag 和 ShellCheck 对 TA_enhanced 的目录排除。 | 核对受影响发布提交的 CI 运行记录，补本地改动脚本的覆盖。 [后端构建](.github/workflows/build-xecpro.yml) · [ShellCheck](.github/workflows/shellcheck.yml) |

## P0-B 供应链与对应源码

以下为 2026-12-10 仓库级审阅。`PARTIAL` 表示已有部分仓库证据。逐包结果见下方第二轮复核。

| 组件或义务 | 状态 | 已有证据 | 缺口 |
| --- | --- | --- | --- |
| 项目原创代码、KernelSU 派生代码与内核 | PARTIAL | 许可证矩阵分别记录项目原创 AGPL-3.0-or-later、用户态上游 GPL-3.0 和内核 GPL-2.0。本地矩阵检查退出 0。 | 未按具体发布资产核对许可证随包和对应源码可获得性。 [许可证矩阵](LICENSE-MATRIX.md) |
| Oh My Keymint 独立载荷 | PARTIAL | 仓库记录上游版本、独立聚合、原许可证及维护者授权陈述。 | 待核对选定发布包的实际字节、许可、署名及再分发范围。超出当前陈述的用途需适用授权。 [授权记录](third_party/OhMyKeymint/AUTHORIZATION.md) · [第三方声明](THIRD_PARTY_NOTICES.md) |
| TEESimulator-RS、`classes.dex`、`libTEESimulator.so` 和 LSPlt | PARTIAL | 存在 TEESimulator-RS 源码快照及 LSPlt 来源记录。当前声明将部分条目标为历史实现，实际构建还存在独立模块包。 | 按各发布渠道确认是否携带，逐一建立载荷、构建配方、许可文本和对应源码关系。 [第三方声明](THIRD_PARTY_NOTICES.md) · [发布工作流](.github/workflows/build-xecpro.yml) |
| TA_enhanced 与 `resetprop-rs` | PARTIAL | 存在上游代码快照与第三方声明。仓库内有生命周期脚本。 | 核对发出字节、准确源码、构建配方和本地变更。 [第三方声明](THIRD_PARTY_NOTICES.md) |
| 其他第三方载荷及发布资产 | PARTIAL | 工作流对部分下载、缓存及打包条目设置 SHA-256。 | 汇总所有标记为发布的包，列出组件、摘要、固定上游、许可和授权。存在适用签名的组件还需上游签名或可信发布证明。 [发布工作流](.github/workflows/build-xecpro.yml) |
| 独立签名、可复现构建与再分发授权 | WAITING_EXTERNAL | 仓库已有来源与部分授权陈述。 | 发布字节对应的上游证据与独立重建结果尚未提交。本轮未读取私人授权材料。 [未决问题](UNRESOLVED_ISSUES.md) |

## 发布判断

按 P0-B 口径，缺少对应源码、适用许可或必要授权的发布资产为 `RELEASE BLOCKER`。第二轮复核确认本发布还存在标签与产物源码不对应的阻断。仓库许可证矩阵静态检查退出 0。

第二轮 Windows Host 工作树 33 通过、2 失败，含 fixture 隔离复跑 34 通过、1 失败。模块归档 7/7、启动事务 14/14，Android arm64 API 26 调试构建同机复现。既有 P0-A 风险仍按真机验收条件判断。预览包导航已通过，分区写入、冷启动、回滚、安装失败清理及 M11/M12/TEE-12 后端验收待执行。 [测试报告](TEST_REPORT.md#2026-12-11-第二轮实测) · [未决问题](UNRESOLVED_ISSUES.md)

第三轮通过离线回归确认发布入口可拒绝与 GitHub 资产摘要不符的 APK，以及 OpenList 上传业务错误。生产镜像待验收，P0-B 继续为 `RELEASE BLOCKER`。真机启动、分区和权限验收仍属 `WAITING_DEVICE`。 [本轮实测](TEST_REPORT.md#2026-12-11-第三轮实测) · [验收条件](UNRESOLVED_ISSUES.md#第三轮缺陷与验收条件)

## 第二轮发布资产复核

2026-12-11 检查工作树 `artifacts/`，含 29 个 PNG、2 个 SVG、3 个 Python 脚本。逐包审计对象采用 GitHub 公开发布 `v31461-fb0b331f`，13/13 个实际资产的大小和 SHA-256 均一致。逐文件清单覆盖 APK 315 项、TA ZIP 52 项、TEE ZIP 22 项，合计 389 项，并记录路径、大小和摘要。 [实发页](https://github.com/byBOOK10086/XECKernelPro/releases/tag/v31461-fb0b331f) · [文件清单](../../_scratch/next-31455/review-20261211/release-31461/inventory.json) · [摘要复核](../../_scratch/next-31455/review-20261211/release-digests.log)

### P0-B 新增 RELEASE BLOCKER

标签指向 `a31667e16216e895f69854b6028cdb291e32af63`，其中 `versionCode=31443`，GitHub 自动生成的源码归档随此标签生成。APK 实测版本码为 31461。成功的主构建 `47782520154` 和独立 LKM 构建 `47784206318` 均报告 `head_sha=fb0b331f9943257e567177e7b567fbae6efdb79f`，该源码的版本码为 31461。两个运行分别列出 35、16 个未过期的带摘要 artifact，代表性下载请求在未认证状态返回 HTTP 401。正式分发需要按包提供指向正确源码的稳定入口，并用可验证的产物摘要或构建证明闭合对应关系。 [标签证据](../../_scratch/next-31455/review-20261211/tag-31461.json) · [主构建](https://github.com/byBOOK10086/XECKernelPro/actions/runs/47782520154) · [独立 LKM 构建](https://github.com/byBOOK10086/XECKernelPro/actions/runs/47784206318) · [构建源码](https://github.com/byBOOK10086/XECKernelPro/tree/fb0b331f9943257e567177e7b567fbae6efdb79f)

### 逐包组件清单与再分发依据

下表内核版本取自 ELF `vermagic`，八个模块均为 arm64，`name=kernelsu`、`license=GPL`。仓库以 GPL-2.0 分发内核模块，需逐 KMI 对应到 KernelSU 派生代码、实际 GKI/DDK 源修订、配置、补丁、符号版本及构建脚本，并保留许可证和适用对应源码的获取方式。下表的证据缺口均归入 P0-B。 [模块元数据](../../_scratch/next-31455/review-20261211/release-lkm-modinfo.log) · [内核许可](kernel/LICENSE) · [KMI 构建配方](.github/workflows/ddk-lkm.yml)

| 发布资产 | 组件版本及来源证据 | 对应源码、许可证及分发状态 |
| --- | --- | --- |
| `aarch64-android12-5.10_kernelsu.ko` | KernelSU 模块，`5.10.252-dirty` | GPL-2.0。RELEASE BLOCKER，需闭合该 KMI 的构建及对应源码证据。 |
| `aarch64-android13-5.10_kernelsu.ko` | KernelSU 模块，`5.10.245` | GPL-2.0。RELEASE BLOCKER，需闭合该 KMI 的构建及对应源码证据。 |
| `aarch64-android13-5.15_kernelsu.ko` | KernelSU 模块，`5.15.202-android13-5.15.202_r00-dirty` | GPL-2.0。RELEASE BLOCKER，需闭合该 KMI 的构建及对应源码证据。 |
| `aarch64-android14-5.15_kernelsu.ko` | KernelSU 模块，`5.15.202-dirty` | GPL-2.0。RELEASE BLOCKER，需闭合该 KMI 的构建及对应源码证据。 |
| `aarch64-android14-6.1_kernelsu.ko` | KernelSU 模块，`6.1.166-dirty` | GPL-2.0。RELEASE BLOCKER，需闭合该 KMI 的构建及对应源码证据。 |
| `aarch64-android15-6.6_kernelsu.ko` | KernelSU 模块，`6.6.127-4k-g46a034eca005-dirty` | GPL-2.0。RELEASE BLOCKER，需闭合该 KMI 的构建及对应源码证据。 |
| `aarch64-android16-6.12_kernelsu.ko` | KernelSU 模块，`6.12.76-4k` | GPL-2.0。RELEASE BLOCKER，需闭合该 KMI 的构建及对应源码证据。 |
| `aarch64-android17-6.18_kernelsu.ko` | KernelSU 模块，`6.18.32-4k-g47cc22554442-dirty` | GPL-2.0。RELEASE BLOCKER，需闭合该 KMI 的构建及对应源码证据。 |
| `xudc` | 主构建树 `userspace/ksud`，crate 0.1.0，项目构建 31461。与 APK 内 `libxeccli.so` 的 strip 关系已验证。 | 按仓库矩阵核对原创 AGPL-3.0-or-later 和 KernelSU 派生 GPL-3.0。RELEASE BLOCKER，锁定 Rust 传递依赖、内嵌资产、构建输入及对应源码获取路径。 [配方](.github/workflows/ksud.yml) · [许可矩阵](LICENSE-MATRIX.md) |
| `ksuinit` | 主构建树 `userspace/ksuinit`，crate 2.0.0，单独 arm64 作业。 | 仓库矩阵将 KernelSU 派生用户态代码列为 GPL-3.0。RELEASE BLOCKER，需对应于产物的源码、Rust 依赖实际修订、工具链及构建记录。 [配方](.github/workflows/ksuinit.yml) · [许可矩阵](LICENSE-MATRIX.md) |
| `XECKernel_Ultra_v31459-2e209b84-13-gfb0b331_31461-release.apk` | `com.xecpro.kernel` / 31461，APK v2 校验通过，签名证书 SHA-256 `fa5d8124d7cab09325427209f2414d147455cd34ad12a4421308fc925b6f0ff0`。 | RELEASE BLOCKER，需补齐 APK 组件所适用的对应源码、许可证及分发依据。具体组件见下表。 |
| `XECKernelPro-TA-module.zip` | `v5.53.1` / `50058`，52 个文件中 50 个与构建树一致，另两个文件是构建的 `ta-enhanced` 和 `resetprop-rs`。 | RELEASE BLOCKER，待明确组件构建、逐项随包许可证和 WebUI 资源来源。 |
| `XECKernelPro-TEE-module.zip` | `v7.1.0-omk1.3.0` / `701`，22/22 个文件与构建树一致，`engine/` 8/8 与 OMY 快照一致。 | RELEASE BLOCKER，需 OMY 完整对应源码及适用分发条件的证明，另需随包敏感资产权属与授权证据。 |

下表以实发包的字节和固定修订为依据。仓库路径、脚本声明及上游摘要只能证明已明确对应的部分。构建树逐文件比对见 [组件对照](../../_scratch/next-31455/review-20261211/release-31461/component-comparisons.json)。

| 包及组件 | 实际版本、来源与许可证证据 | 尚欠的对应源码或再分发证明 |
| --- | --- | --- |
| APK · 管理器 DEX、资源、`libxcnative.so`、`libadbroot.so` | 构建 31461，JNI 源目标映射到 Manager CMake。原创及上游派生分别按 AGPL-3.0-or-later、GPL-3.0 核对。 [CMake](manager/app/src/main/cpp/CMakeLists.txt) · [矩阵](LICENSE-MATRIX.md) | RELEASE BLOCKER。需主构建树的完整对应源码、Gradle 解析依赖清单与许可、资源来源和分发依据。 |
| APK · `libxeccli.so` 及 Rust 内嵌资产 | 使用同版 NDK `llvm-strip --strip-all` 处理发布 `xudc` 后与 APK 条目逐字节一致。HMA、ReZygisk 有许可材料，发布 APK 外层未见独立检测工具 APK。 | RELEASE BLOCKER。需从 Rust 嵌入输入或 CI 清单确认实际携带的模块与二进制并逐项核对。许可文件本身无法证实组件是否内嵌。 |
| APK · Magisk 载荷 | v30.7，9 个条目与已校验的上游 APK 逐字节一致，包括脚本、stub APK 和原生工具。上游 GPL-3.0。 [Magisk v30.7](https://github.com/topjohnwu/Magisk/releases/tag/v30.7) | RELEASE BLOCKER。需按实际条目交付相应许可证、版权声明和准确对应源码，核对载荷内的许可证义务。 |
| APK · KPatch-Next `kpimg` 与 `libxecimgtool.so` | `0.13.5-2`，GPL-2.0。`kpimg` 与固定 SHA-256 一致。经过上游摘要校验的 `kptools-android` 经 `llvm-strip --strip-unneeded` 后与 APK 条目逐字节一致。 [上游](https://github.com/KernelSU-Next/KPatch-Next) · [第三方声明](THIRD_PARTY_NOTICES.md) | RELEASE BLOCKER。需对应源码、strip 配方及 GPL-2.0 分发材料。 |
| APK · `assets/main.jar` | DEX 包含 `com.topjohnwu.superuser.internal.RootServerMain`。Gradle 声明 libsu 6.0.0，上游 Apache-2.0。 [libsu](https://github.com/topjohnwu/libsu) | RELEASE BLOCKER。需确证实际解析修订、制品摘要、LICENSE 和适用 NOTICE。 |
| APK · GhostLock `libghostlock.so` | vendor 固定 `4ebc726b9001d79f3c374c917d51569e310df6bc`，Apache-2.0。汇总 NOTICE 仍指向旧修订 `67215cfe`。 [来源](third_party/ghostlock/UPSTREAM.md) · [第三方声明](THIRD_PARTY_NOTICES.md) | RELEASE BLOCKER。需把发布字节与实际构建修订关联并补齐准确署名、许可和适用 NOTICE。 |
| APK · `assets/xec_keybox.xml` | SHA-256 与构建树一致。 | RELEASE BLOCKER。来源、权属、许可证及本次分发范围的授权待证实。 |
| TA ZIP · 脚本、配置、WebUI 与字体资源 | 模块 `v5.53.1`。具备构建树的文件级匹配。仓库按 GPL-3.0 声明 TA_enhanced，包中只有 `NOTICE.md`。 [来源](third_party/tricky-addon-enhanced/UPSTREAM.md) | RELEASE BLOCKER。需按独立组件补充源码、WebUI 真实源版本、字体和资源许可及分发依据。 |
| TA ZIP · `ta-enhanced` | crate 5.53.1，vendor 记录上游 `v5.53.1` / `5c5e49751dd844ea446c7250f09082dc61489f81`，GPL-3.0。包内 NOTICE 仍给出较早基线 `v5.27.0` / `1951ba02…`。 [vendor 记录](third_party/tricky-addon-enhanced/UPSTREAM.md) | RELEASE BLOCKER。需对账 NOTICE、实际构建配方和对应源码，并补独立的 GPL 许可文本与获取方式。 |
| TA ZIP · `resetprop-rs` | `resetprop-cli` 0.2.0，vendor 固定 `4646d28a2de49c139025abc5f6d0357cd863320d`，MIT。 [vendor 记录](third_party/tricky-addon-enhanced/UPSTREAM.md) | RELEASE BLOCKER。需生成物摘要和构建关联，并确认提供 MIT 许可证与版权声明。 |
| TA ZIP · `aapt` | 与 vendored 字节一致，仓库声明 AOSP / Apache-2.0。 | RELEASE BLOCKER。准确构建修订、来源制品及适用 LICENSE/NOTICE 尚待确认。 |
| TEE ZIP · carrier 脚本及配置 | `v7.1.0-omk1.3.0`，构建树 `userspace/ksud/builtin/tricky_store`，仓库记录 GPL-3.0。 | RELEASE BLOCKER。需对应源码入口、完整适用许可和构建关联。 |
| TEE ZIP · OMY 引擎及 AOSP 组件 | `1.3.0-7742865` / `7742865b40643c8ae0f66e03f2f77f8c23b6acfc`，上游 artifact `14707335448` 的 API 元数据带 SHA-256 `8991387df497c2b0feb1a61f101d1cfc5513a859c54633358a45ef65a642d8c8`，未认证下载返回 401。ZIP 包含 GLA v4、命名许可、AOSP 许可证和 NOTICE。 [上游元数据](../../_scratch/next-31455/review-20261211/omy-upstream-artifact.json) · [公开授权记录](third_party/OhMyKeymint/AUTHORIZATION.md) | RELEASE BLOCKER。GLA v4 §3 允许满足条件的非商业分发，§4(4) 要求原版及修改版编译件的完整对应源码及明确获取方式。2026-12-16 已把授权记录范围对齐到当前内置的 `1.3.0-7742865`（初始集成 1.2.6），并补充上游 release/artifact 与仓库内 `src/` 快照的对应关系；该记录仍是维护者陈述，外部授权确认与对应源码获取方式需在发布前保留。 |
| TEE ZIP · `keybox.xml` | 与构建树文件一致。 | RELEASE BLOCKER。来源、权属、许可证及本次分发授权待证实。 |

闭环材料包括与正式资产一一对应的源码入口、源码及构建输入记录、可访问的 CI 制品或签名构建证明、实际解析依赖清单及完整适用许可证。GPL-2.0、GPL-3.0 与 AGPL-3.0 组件分别核对版权与许可声明、对应源码及适用的提供方式。MIT、Apache-2.0 组件分别核对版权、许可证和适用 NOTICE。来源或授权未确定的组件需要补证，或在后续发布中移除或替换并重新审计。当前结论覆盖上述公开发布，待发布的新包和其他分发渠道须以其实际制品重新核验。
