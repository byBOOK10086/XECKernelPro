<p align="center">
  <img src="docs/assets/xec-logo.png" width="400" alt="XEC Kernel Ultra">
</p>

<h1 align="center">XEC Kernel Ultra</h1>

<p align="center">
  <b>内核级 Root，以证明引擎为核心。</b>
</p>

<p align="center">
  <b>简体中文</b> · <a href="README.md">English</a>
</p>

<p align="center">
  <a href="https://github.com/byBOOK10086/XECKernelPro/releases/latest"><img alt="最新版本" src="https://img.shields.io/github/v/release/byBOOK10086/XECKernelPro?label=release&style=flat-square&logo=github"></a>
  <a href="https://github.com/byBOOK10086/XECKernelPro/actions/workflows/build-xecpro.yml"><img alt="构建状态" src="https://github.com/byBOOK10086/XECKernelPro/actions/workflows/build-xecpro.yml/badge.svg"></a>
  <a href="LICENSE"><img alt="许可证：AGPL-3.0" src="https://img.shields.io/badge/license-AGPL--3.0-2f6bff?style=flat-square"></a>
  <a href="kernel/LICENSE"><img alt="内核：GPL-2.0" src="https://img.shields.io/badge/kernel-GPL--2.0-64748b?style=flat-square"></a>
  <a href="https://www.android.com"><img alt="Android 12+" src="https://img.shields.io/badge/Android-12%2B-2563eb?style=flat-square"></a>
  <a href="http://42.193.123.248/"><img alt="官网" src="https://img.shields.io/badge/website-42.193.123.248-60a5fa?style=flat-square"></a>
</p>

XECKernel Ultra 是 [KernelSU](https://github.com/tiann/KernelSU) 的独立维护分支：内核级 `su`、模块、App Profile、SUSFS，加上一套引擎优先的用户态栈——内置 **Oh My Keymint（OMK）** KeyMint 载体与 **TA_enhanced**、经过校验的密钥箱池、检测项路由，以及负责把这一切拉起来的 `xudc` 守护进程。Jetpack Compose / Miuix 管理器把设备实际在跑什么摆出来，而不是藏起来。内核、守护与管理器由 CI 从源码构建；Oh My Keymint 作为原样 vendored 引擎载荷按其自身许可分发，另有少数上游辅助二进制随仓库携带（见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)）。

## 引擎优先

| 能力 | 你实际拿到的东西 |
|---|---|
| **TEE 引擎（OMK + TA_enhanced）** | 内置 `tricky_store` 树携带 Oh My Keymint（`keymint`、`inject`、`daemon`；原样载荷，按上游校验和核对），`TA_enhanced` 携带 `ta-enhanced` 与 `resetprop-rs`（由 CI 从 vendored 源码构建）；两者都嵌进 `xudc`。引擎把 KeyMint 注入 `keystore2`；管理器提供健康度、诊断、重启/修复与引擎 WebUI。已有第三方 TEE 引擎不再阻止密钥箱签发或引擎启动。 |
| **密钥箱池与签发** | 汇总内置与设备上已有箱子；校验结构、链签名、私钥配对、有效期、Google 根与吊销；从 live 单箱统一派生 EC-only SEC1 的 OMK 副本，载体与 OMK 不再分叉。云端拉取/签发与定时刷新必须显式配置 `https://` feed（默认拒绝明文 HTTP；随包池以长期回退箱收尾）。 |
| **证明一致性** | 启动状态伪装、属性/cmdline/bootconfig 三视图一致、密钥箱健康度路由、SELinux/AVC 清理，以及只有当前箱子通过健康检查时才让检测项拿到注入证明。源码构建还会隐藏 late-load/SID 符号并强制关闭安全模式。 |
| **内核与 Root** | 内核级 `su`、白名单与逐应用配置、模块系统、编译进 GKI 镜像的 SUSFS（LKM 模式则加载独立模块），以及 LKM、KernelPatch、Magisk 挂载态三条路线。 |
| **管理器** | 一条底栏四个去处（设备、超级用户、模块、设置），工具页含 XEC Score、密钥箱池、引擎 WebUI 与隐身入口，另有模块备份/恢复、主题商城与自定义背景。 |
| **KMI / LKM 矩阵** | 每个 KMI 一份 `kernelsu.ko`，外加内置 Root 与 SUSFS 的 GKI 镜像——见下表。 |

### 引擎结构

- **载荷** —— `xudc` 在 `/data/adb/ksu/builtin/` 下嵌入两个内置模块：`tricky_store`（OMK）与 `TA_enhanced`。CI 用 [`.github/scripts/build-builtin-modules.sh`](.github/scripts/build-builtin-modules.sh) 落盘：OMK 载荷按上游 `.sha256` 校验，TA 从源码构建。
- **密钥箱** —— 实时箱子与检测作用域落在 `/data/misc/keystore/omk/`（`keybox.xml`、`injector.toml`）；`target.txt` 仍是唯一真源，会被翻译成引擎的 `scoop`。`xudc keybox omk` 从 live 单箱派生 OMK 副本，`xudc keybox check` 校验 live/载体/OMK 三份一致。只有选中的箱子通过链/根/有效期检查，检测工具才会被路由进引擎；否则直接移除，而不是递出一份坏证明。
- **边界** —— OMK 是用户态 KeyMint/证明引擎，不是硬件 TEE。它不修复厂商 RPMB/SOTER 注入，内置引擎链路也不携带 SOTER 中继。解锁的 bootloader 仍然是解锁设备，SOTER/银行类检查仍可能察觉环境。当前源码改动仍需真机验证；见 [`docs/maple-3.5.2-review-2026-12-15.md`](docs/maple-3.5.2-review-2026-12-15.md)。

## KMI 与 LKM 支持

| KMI | `kernelsu.ko`（LKM） | GKI 镜像（内置 Root + SUSFS） |
|---|:---:|:---:|
| `android12-5.10` | ✅ | ✅ |
| `android13-5.10` | ✅ | ✅ |
| `android13-5.15` | ✅ | ✅ |
| `android14-5.15` | ✅ | ✅ |
| `android14-6.1` | ✅ | ✅ |
| `android15-6.6` | ✅ | ✅ |
| `android16-6.12` | ✅ | ✅ |
| `android17-6.18` | ✅ | ✅ |

`android17-6.18` 在官网也有 GKI AnyKernel3 卡刷包（由同步后的 AnyKernel3 流水线构建，2026-12-19 共 5 个），与它的 LKM 构建并存。`android17-6.18` 按 KMI generation 分两份构建 —— `android17-6.18-kg5` 与 `android17-6.18-kg6` —— 两代内核的 `task_struct` / `selinux_state` 布局不同；ksud 与管理器会从内核版本串里解析 generation 并选对应模块。发布的管理器 APK 只有 `arm64-v8a`；`x86_64` 载荷仍会构建，供模拟器使用。

## 截图

旧版截图取自 2026-11-09 的 31413 构建，已与当前的扁平化界面（MIUI 8 换装、OMK 文案、TEE 诊断入口）明显不符；为避免误导已移除，将在下一次真机验证后补上新版实机截图。`artifacts/sukisu-layer-*.png` 是实验性 Suki 层的设计稿，不是实机截图。

## 安装

| 路线 | 适合 | 怎么走 |
|---|---|---|
| **GKI 内核（内置 Root）** | GKI 2.0 设备，内核 5.10 – 6.18（8 个 GKI 镜像） | 用第三方 Recovery 或管理器刷 AnyKernel3 卡刷包；只替换内核、保留原 ramdisk，`CONFIG_KSU` 与 SUSFS 已编译进去。刷前先备份 `boot`。 |
| **LKM —— `kernelsu.ko`** | 想保留原内核的 GKI 2.0 设备 | 管理器用与你 KMI 匹配的 `kernelsu.ko`（8 个 KMI 共 9 份构建，`android17-6.18` 分 `-kg5` / `-kg6`）修补 boot 分区（设备有 `init_boot` 就修它），也支持自备 LKM 文件。boot 完全不能动时，请按版本说明使用匹配模块的外部晚加载流程；管理器不会把文件修补操作静默变成分区刷写。 |
| **KernelPatch** | 5.10 以下的非 GKI 内核 | 管理器用 KPatch-Next 0.13.5-2（`kptools` + `kpimg`）把镜像打好补丁，产物由你自己用 fastboot 或 Recovery 刷入。管理器只负责出镜像，模块加载仍在 KernelSU 这一侧。 |
| **Magisk 挂载态** | 5.10 以下、没有 KSU 驱动的非 GKI 内核 | 管理器驱动 Magisk 官方的 `boot_patch.sh`。刷完之后 root、模块、Zygisk 都由 Magisk 提供，管理器只是它的前端。分步说明见 [`docs/mount-state-root-guide.md`](docs/mount-state-root-guide.md)。 |

## 下载

- **GitHub Releases** —— [最新版本](https://github.com/byBOOK10086/XECKernelPro/releases/latest)：管理器 APK、八份 `kernelsu.ko`、`xudc`、`ksuinit`，以及外部分发的模块 zip。
- **官网** —— [42.193.123.248](http://42.193.123.248/)：同一批产物的国内镜像，另有 GKI AnyKernel3 卡刷包。
- **应用内更新** —— 管理器检查更新直接读项目服务器的 `/apk/version.json`，不依赖 GitHub 可达。

当前版本是 **v31496**（`version.properties` 中 `versionCode=31496`；具体 tag/sha 见 Release 页面，逐版说明见 [CHANGELOG.md](CHANGELOG.md)）。v31468 针对第三版审计：上传账号口令不再编入 APK（已轮换 31467 泄露口令并删除旧 GitHub secrets，账号改为在「设置 → 上传账号」运行时录入、Android Keystore AES-GCM 加密保存；`scripts/check_apk_secrets.py` 在 CI 扫描 APK/DEX）；TEE 证明改为钉扎 Google / Google RKP 根 SPKI 并逐级验签，校验 32 字节挑战，要求 TEE/StrongBox 安全级别；TA daemon 默认不再联网拉 keybox，且任何联网/写入前复核 `.keybox-user-managed` 与真实 `.boot_gate`；`versionName` 与发布 tag 对齐；并处理审计 M/L 项（exec 策略开机重放、`su` 环境清理、自动更新重试、version.json sha256、CI 触发、死代码清理等）。**XEC Hub 与 OpenList 服务端目前仍只提供明文 HTTP，因此在线登录/短码/上传在配置 HTTPS 端点前仍明确不可用。密钥箱 feed 策略现已只允许 HTTPS：`CloudLinks` 中的历史明文 keybox 镜像地址会被拦截为 `feed-https_required`，不会再发起明文请求；随包/离线密钥箱继续可用，替换为 HTTPS 地址后自动云端换箱即可恢复。** 详见[第三版审计回应](docs/audit-response-2026-12-17-v3.md)。

## 从源码构建

环境要求：JDK 21、Android SDK 37.0 + Build-Tools 37.0.0、NDK `29.0.14206865`、CMake 3.22.1，以及带 `cargo-ndk` 的 Rust 工具链。

```sh
# 1. 先把内核产物（每个 KMI 的 kernelsu.ko、SUSFS 模块、ksuinit、xecinit、
#    xecsu）放进 userspace/ksud/bin/<abi>/。CI 先从内核 job 取产物，本地构建
#    也要先做这一步。

# 2. 落盘内置引擎载荷：从源码构建 TA_enhanced，按上游校验和核对 OMK，
#    再把两者拷进 userspace/ksud/builtin/。
bash .github/scripts/build-builtin-modules.sh

# 3. 用户态守护：RustEmbed 会在编译期把上面落盘的载荷全部嵌进 `xudc`
cargo ndk -t arm64-v8a build --release --manifest-path userspace/ksud/Cargo.toml

# 4. 管理器把它当 libxeccli.so 加载
mkdir -p manager/app/src/main/jniLibs/arm64-v8a
cp userspace/ksud/target/aarch64-linux-android/release/xudc \
   manager/app/src/main/jniLibs/arm64-v8a/libxeccli.so

cd manager && ./gradlew :app:assembleDebug
```

CI（`.github/workflows/build-xecpro.yml`）会构建八份 `kernelsu.ko`、SUSFS 可加载模块、`xudc`、`ksuinit`、`xecinit` 与管理器，然后重新打包并用品牌密钥签名。debug 包是 debuggable 的、签名与正式版相同，只适合测试设备。

## 翻译

英文（`values/strings.xml`）与简体中文（`values-zh-rCN/strings.xml`，保持全键对齐）是主语言目录。其余 `values-*` 语言为上游/社区的部分翻译，缺失键逐条回退英文，不做机器填充。`python3 scripts/check_translations.py`（CI 执行）会拒绝重复键、基线已不存在的陈旧键以及任何缺失的简体中文键，并报告各语言覆盖率（`--list-partial` 可列出所有部分翻译）。

## 检测、Play Integrity，以及我们不承诺的事

- **Root 一定可被检测。** 内核级 root 会在内核侧留下痕迹；SUSFS 与 TEE 引擎只是减少痕迹，不是抹除。
- **我们不宣称任何设备「过全检测」。** Play Integrity 与应用自建的证明结论由服务端裁定，规则随时会变。
- **密钥箱是证书，不是通行证。** 箱子会过期、会被吊销；CI 会拒绝把过期的内置箱子打进包，但新鲜的箱子也不保证任何结论。
- **引擎只让证明链自洽，不改变设备本身。** BL 解锁的设备仍然是解锁设备，厂商 SOTER/RPMB 状态也不会被修复。
- 这是系统级改动：先备份，接受 Play Integrity 与银行类应用会察觉，也接受操作失误可能变砖。

## 文档

- [审计回应与整改记录（2026-12-16）](docs/audit-response-2026-12-16.md)
- [第二版审计回应（2026-12-16，31466 基线）](docs/audit-response-2026-12-16-v2.md)
- [第三版审计回应（2026-12-17，31467 基线）](docs/audit-response-2026-12-17-v3.md)
- [远程模块签名与一键刷入边界](docs/remote-module-signing.md)
- [全项目审阅与优化方案（2026-12-16）](docs/project-review-2026-12-16.md)
- [Maple 3.5.2 审查与待处理引擎问题](docs/maple-3.5.2-review-2026-12-15.md)
- [TEE 集成可靠性](docs/tee-reliability-plan.md)
- [5.10 以下：挂载态 / Magisk 路线](docs/mount-state-root-guide.md)
- [更新日志](CHANGELOG.md)
- [第三方署名与许可证](THIRD_PARTY_NOTICES.md) 与 [许可证矩阵](LICENSE-MATRIX.md)

## 致谢与许可证

XECKernel Ultra 建立在别人的工作之上。每个上游项目、其许可证以及（vendor 进来的）确切版本都列在 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)：KernelSU、KPatch-Next、susfs4ksu、GhostLock、Oh My Keymint（GLA v4，原样载荷）、TEESimulator-RS、Tricky Addon Enhanced、Magisk（载荷，GPL-3.0）、HMA-OSS、LSPosed、miuix，以及 KernelSU-Next 的模块备份特性。

- **本项目许可证** —— 我们自己的代码（含 `server/`）：**AGPL-3.0-or-later**（[`LICENSE`](LICENSE)）。
- **内核侧** —— GPL-2.0（[`kernel/LICENSE`](kernel/LICENSE)），按独立作品分发。
- **源自 `tiann/KernelSU` 的文件** —— `manager/`、`userspace/`、`uapi/`、`website/` 下的派生文件为 GPL-3.0（[`LICENSE-GPL-3.0`](LICENSE-GPL-3.0)），与 AGPL-3.0 部分依 AGPL-3.0 §13 组合分发。
- **Oh My Keymint** —— 上游载荷按其自身的 GLA v4 与命名许可原样分发，不按 AGPL/GPL 重新许可，作为独立作品聚合。

逐目录的完整矩阵——包括每个 vendor 组件、以及本项目刻意不 vendor 的上游模块——见 [`LICENSE-MATRIX.md`](LICENSE-MATRIX.md)。应用图标与 Logo 美术：**明风ouo**，依 CC 协议授权使用，在此致谢。
