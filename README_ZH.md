<p align="center">
  <img src="docs/assets/xec-logo.png" width="400" alt="XEC Kernel Ultra">
</p>

<h1 align="center">XEC Kernel Ultra</h1>

<p align="center">
  <b>内核级 Root，管理器把设备的真实状态摆在第一眼。</b>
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

XECKernel Ultra 是 [KernelSU](https://github.com/tiann/KernelSU) 的独立维护分支：内核级 `su`、模块系统、App Profile、内置 TEE 引擎、SUSFS，以及一个用 Jetpack Compose / Miuix 写的、把设备健康状态摆出来而不是藏起来的管理器。内核与用户态全部由 CI 从源码构建，仓库里不放任何预编译二进制。

## 为什么是 XEC

| 能力 | 你实际拿到的东西 |
|---|---|
| **XEC Score** | 确定性、纯本地的健康评分。九项检查——Root、SELinux、SUSFS、TEE 注入、守护进程、LKM、UAPI、稳定性、运行模式——合计 100 分，评 S/A/B/C/D。卡片会把每一项都列出来，分数可解释，不是玄学。桌面小组件读的也是它。 |
| **把状态说清楚的管理器** | 一条底栏四个去处（设备、超级用户、模块、设置），外加一个工具页：评分、密钥箱池、引擎 WebUI、隐身入口、指纹自检。验证不了的事情，管理器不会替它背书。 |
| **模块备份与恢复** | 把 `/data/adb/modules`（以及超级用户授权表）打成 tar；恢复时先落 `modules_update`，不想要这次恢复，不重启就自动作废。 |
| **TEE 引擎 + 密钥箱池** | 内置 TEESimulator-RS，检测页带开关、诊断和修复路径。密钥箱池会汇总内置、设备上已有和联网下载的箱子，校验证书有效期，选中即应用。 |
| **SUSFS** | 编译进我们的 GKI 内核镜像；LKM 形态的设备则由 `xudc` 守护在开机时加载独立的 SUSFS 模块补上。 |
| **KMI / LKM 矩阵** | 每个 KMI 一份从源码构建的 `kernelsu.ko`，外加内置 Root 与 SUSFS 的 GKI 镜像——见下表。 |
| **主题** | 主题商城、编辑器、配色盘与自定义背景（`.xectheme` 主题包），在管理器里就能投稿发布。 |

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
| `android17-6.18` | ✅ | — |

`android17-6.18` 暂时没有 GKI 镜像：susfs4ksu 没有 `gki-android17-6.18` 分支，所以这条内核走 LKM（或晚加载）而不是整颗内核镜像。发布的管理器 APK 只有 `arm64-v8a`；`x86_64` 载荷仍会构建，供模拟器使用。

## 截图

| 设备 | 模块 |
|:---:|:---:|
| <img src="docs/assets/screenshots/home.webp" width="290" alt="设备页与 XEC Score"> | <img src="docs/assets/screenshots/modules.webp" width="290" alt="模块列表"> |
| XEC Score、运行模式与系统信息 | 模块列表与逐个模块的开关 |

<sub>真机截图，取自 2026-11-09 的 31413 构建。界面仍在调整，新版本细节可能不同——这些不是示意图。</sub>

## 安装

| 路线 | 适合 | 怎么走 |
|---|---|---|
| **GKI 内核（内置 Root）** | GKI 2.0 设备，内核 5.10 – 6.12（7 个 KMI） | 用第三方 Recovery 或管理器刷 AnyKernel3 卡刷包；只替换内核、保留原 ramdisk，`CONFIG_KSU` 与 SUSFS 已编译进去。刷前先备份 `boot`。 |
| **LKM —— `kernelsu.ko`** | 想保留原内核的 GKI 2.0 设备 | 管理器用与你 KMI 匹配的 `kernelsu.ko`（共 8 个）修补 boot 分区（设备有 `init_boot` 就修它），也支持自备 LKM 文件。boot 完全不能动时，提权页会用临时 root shell 晚加载同一份模块，不刷分区。 |
| **KernelPatch** | 5.10 以下的非 GKI 内核 | 管理器用 KPatch-Next 0.13.5-2（`kptools` + `kpimg`）把镜像打好补丁，产物由你自己用 fastboot 或 Recovery 刷入。管理器只负责出镜像，模块加载仍在 KernelSU 这一侧。 |
| **Magisk 挂载态** | 5.10 以下、没有 KSU 驱动的非 GKI 内核 | 管理器驱动 Magisk 官方的 `boot_patch.sh`。刷完之后 root、模块、Zygisk 都由 Magisk 提供，管理器只是它的前端。分步说明见 [`docs/mount-state-root-guide.md`](docs/mount-state-root-guide.md)。 |

## 下载

- **GitHub Releases** —— [最新版本](https://github.com/byBOOK10086/XECKernelPro/releases/latest)：管理器 APK、八份 `kernelsu.ko`、`xudc`、`ksuinit`，以及外部分发的模块 zip。
- **官网** —— [42.193.123.248](http://42.193.123.248/)：同一批产物的国内镜像，另有 GKI AnyKernel3 卡刷包。

管理器的检查更新可以直接读项目服务器的 `/apk/version.json`，不依赖 GitHub 可达。

## 从源码构建

环境要求：JDK 21、Android SDK 37.0 + Build-Tools 37.0.0、NDK `29.0.14206865`、CMake 3.22.1，以及带 `cargo-ndk` 的 Rust 工具链。

```sh
# 1. 用户态守护：这个 crate 产出的二进制叫 `xudc`
cargo ndk -t arm64-v8a build --release --manifest-path userspace/ksud/Cargo.toml

# 2. 守护会把载荷（每个 KMI 的 kernelsu.ko、SUSFS 模块、ksuinit、xecinit、
#    xecsu）在编译期嵌进自己；CI 先从内核 job 取产物放进
#    userspace/ksud/bin/<abi>/，本地构建也要先做这一步。

# 3. 管理器把它当 libxeccli.so 加载
mkdir -p manager/app/src/main/jniLibs/arm64-v8a
cp userspace/ksud/target/aarch64-linux-android/release/xudc \
   manager/app/src/main/jniLibs/arm64-v8a/libxeccli.so

cd manager && ./gradlew :app:assembleDebug
```

CI（`.github/workflows/build-xecpro.yml`）会构建八份 `kernelsu.ko`、SUSFS 可加载模块、`xudc`、`ksuinit`、`xecinit` 与管理器，然后重新打包并用品牌密钥签名。debug 包是 debuggable 的、签名与正式版相同，只适合测试设备。

## 检测、Play Integrity，以及我们不承诺的事

- **Root 一定可被检测。** 内核级 root 会在内核侧留下痕迹；SUSFS 与 TEE 引擎只是减少痕迹，不是抹除。
- **我们不宣称任何设备「过全检测」。** Play Integrity 与应用自建的证明结论由服务端裁定，规则随时会变。
- **密钥箱是证书，不是通行证。** 箱子会过期、会被吊销；CI 会拒绝把过期的内置箱子打进包，但新鲜的箱子也不保证任何结论。
- **TEE 注入只让证明链自洽，不改变设备本身。** BL 解锁的设备仍然是解锁设备。
- 这是系统级改动：先备份，接受 Play Integrity 与银行类应用会察觉，也接受操作失误可能变砖。

## 致谢与许可证

XECKernel Ultra 建立在别人的工作之上。每个上游项目、其许可证以及（vendor 进来的）确切版本都列在 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)：KernelSU、KPatch-Next、susfs4ksu、GhostLock、TEESimulator-RS、Tricky Addon Enhanced、Magisk（载荷，GPL-3.0）、HMA-OSS、LSPosed、miuix，以及 KernelSU-Next 的模块备份特性。

- **本项目许可证** —— 我们自己的代码（含 `server/`）：**AGPL-3.0-or-later**（[`LICENSE`](LICENSE)）。
- **内核侧** —— GPL-2.0（[`kernel/LICENSE`](kernel/LICENSE)），按独立作品分发。
- **源自 `tiann/KernelSU` 的文件** —— `manager/`、`userspace/`、`uapi/`、`website/` 下的派生文件为 GPL-3.0（[`LICENSE-GPL-3.0`](LICENSE-GPL-3.0)），与 AGPL-3.0 部分依 AGPL-3.0 §13 组合分发。

逐目录的完整矩阵——包括每个 vendor 组件、以及本项目刻意不 vendor 的上游模块——见 [`LICENSE-MATRIX.md`](LICENSE-MATRIX.md)。应用图标与 Logo 美术：**明风ouo**，依 CC 协议授权使用，在此致谢。

## 相关文档

- [使用与安装说明](docs/README_CN.md)
- [5.10 以下：挂载态 / Magisk 路线](docs/mount-state-root-guide.md)
- [更新日志](CHANGELOG.md)
- [第三方署名与许可证](THIRD_PARTY_NOTICES.md)
