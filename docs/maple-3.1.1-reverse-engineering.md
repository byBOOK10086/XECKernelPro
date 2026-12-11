# MapleDetect（com.maple.detect）3.1.1 检测能力逆向分析报告

> 分析对象：`MapleDetect-3.1.1.apk`（com.maple.detect，versionCode 79）
> 分析方式：APK 静态逆向（aapt2 / dexdump / jadx 单类反编译 / 资产解析 / 原生库字符串与符号分析 / 与 3.0.0 版本对照）
> 报告定位：防守方视角的“检测能力全景图 + 实现方法拆解”，用于评估该反作弊/环境检测产品的覆盖面与强度。


## 目录

- [0. 摘要](#0.-摘要)
- [1. 样本与工程信息](#1.-样本与工程信息)
  - [1.1 基本属性](#1.1-基本属性)
  - [1.2 权限](#1.2-权限)
  - [1.3 组件](#1.3-组件)
- [2. 架构总览](#2.-架构总览)
  - [2.1 启动与进程模型](#2.1-启动与进程模型)
  - [2.2 检测引擎与注册表](#2.2-检测引擎与注册表)
  - [2.3 结果模型](#2.3-结果模型)
  - [2.4 扫描调度与条目目录（I1.H0）](#2.4-扫描调度与条目目录i1.h0)
  - [2.5 双档位与调度策略](#2.5-双档位与调度策略)
- [3. 检测方法论总览](#3.-检测方法论总览)
  - [3.1 技术谱系](#3.1-技术谱系)
  - [3.2 18 个类别](#3.2-18-个类别)
- [4. 分主题检测方法详解](#4.-分主题检测方法详解)
  - [4.1 Root 与 Root 管理器](#4.1-root-与-root-管理器)
    - [4.1.1 root（Root 框架特征，类 C2，入口 detectUltra）](#4.1.1-rootroot-框架特征类-c2入口-detectultra)
    - [4.1.2 Root 管理器发现与身份](#4.1.2-root-管理器发现与身份)
    - [4.1.3 Root 获取侧信道](#4.1.3-root-获取侧信道)
  - [4.2 开发者选项与进程能力（enhanced，类 p0）](#4.2-开发者选项与进程能力enhanced类-p0)
  - [4.3 Hook 框架与注入](#4.3-hook-框架与注入)
    - [4.3.1 hook（Hook 框架与调用栈，类 d1）](#4.3.1-hookhook-框架与调用栈类-d1)
    - [4.3.2 lsposed（LSPosed 运行时特征，类 E1，入口 detectDaily）](#4.3.2-lsposedlsposed-运行时特征类-e1入口-detectdaily)
    - [4.3.3 zygisk（Zygisk 注入环境，类 n4）](#4.3.3-zygiskzygisk-注入环境类-n4)
    - [4.3.4 runtime_context（Java 运行时上下文，类 Q2）](#4.3.4-runtime_contextjava-运行时上下文类-q2)
    - [4.3.5 runtime_framework（ClassLoader 与动态代理，类 S2）](#4.3.5-runtime_frameworkclassloader-与动态代理类-s2)
    - [4.3.6 runtime_injection（Native 注入映像归因，类 h1）](#4.3.6-runtime_injectionnative-注入映像归因类-h1)
    - [4.3.7 memory（内存映射与 Inline Hook，类 I1）](#4.3.7-memory内存映射与-inline-hook类-i1)
    - [4.3.8 signal（信号处理器完整性，类 q3）](#4.3.8-signal信号处理器完整性类-q3)
    - [4.3.9 hardware_breakpoints（硬件断点，类 Y0）](#4.3.9-hardware_breakpoints硬件断点类-y0)
    - [4.3.10 art_method_hook / self_binary / art_jni_table_source](#4.3.10-art_method_hook--self_binary--art_jni_table_source)
  - [4.4 SELinux 体系](#4.4-selinux-体系)
    - [4.4.1 selinux（SELinux 状态与策略，类 i3）](#4.4.1-selinuxselinux-状态与策略类-i3)
    - [4.4.2 selinux_integrity（SELinux 完整性侧信道，类 l3）](#4.4.2-selinux_integrityselinux-完整性侧信道类-l3)
    - [4.4.3 SIDTab / AVC / devpts / binder](#4.4.3-sidtab--avc--devpts--binder)
  - [4.5 挂载与文件系统](#4.5-挂载与文件系统)
    - [4.5.1 mount（挂载命名空间，类 K1）](#4.5.1-mount挂载命名空间类-k1)
    - [4.5.2 挂载一致性与其他组](#4.5.2-挂载一致性与其他组)
  - [4.6 属性与指纹](#4.6-属性与指纹)
    - [4.6.1 property（Bootloader 与构建属性，类 s2）](#4.6.1-propertybootloader-与构建属性类-s2)
    - [4.6.2 property_cross（机型与补丁交叉验证，类 r2）](#4.6.2-property_cross机型与补丁交叉验证类-r2)
    - [4.6.3 cross_source（多源属性交叉，类 N1）](#4.6.3-cross_source多源属性交叉类-n1)
    - [4.6.4 prop_context（属性上下文，类 n2）](#4.6.4-prop_context属性上下文类-n2)
    - [4.6.5 oem_context（OEM 与动态分区，类 U1）](#4.6.5-oem_contextoem-与动态分区类-u1)
    - [4.6.6 duck（PIF 残留与原生接口）](#4.6.6-duckpif-残留与原生接口)
  - [4.7 模拟器、云手机与虚拟化](#4.7-模拟器云手机与虚拟化)
    - [4.7.1 emulator（模拟器特征，类 W）](#4.7.1-emulator模拟器特征类-w)
    - [4.7.2 cloud_service（云手机环境，类 H）](#4.7.2-cloud_service云手机环境类-h)
    - [4.7.3 虚拟化与多开容器](#4.7.3-虚拟化与多开容器)
  - [4.8 Key Attestation 与 TEE](#4.8-key-attestation-与-tee)
    - [4.8.1 key_attestation（引导锁与硬件锁定状态，类 w1，14 项）](#4.8.1-key_attestation引导锁与硬件锁定状态类-w114-项)
    - [4.8.2 attestation（Key Attestation 状态，类 F，9 项）](#4.8.2-attestationkey-attestation-状态类-f9-项)
    - [4.8.3 tee_anomaly（TEE 授权标签，类 Y3，14 项）](#4.8.3-tee_anomalytee-授权标签类-y314-项)
    - [4.8.4 keymint_authorization（KeyMint 授权与 TEE 伪装，类 A1）](#4.8.4-keymint_authorizationkeymint-授权与-tee-伪装类-a1)
    - [4.8.5 其他 TEE 相关](#4.8.5-其他-tee-相关)
  - [4.9 ACE（腾讯反作弊）专项](#4.9-ace腾讯反作弊专项)
    - [4.9.1 条目清单（70 项）](#4.9.1-条目清单70-项)
    - [4.9.2 检测方法](#4.9.2-检测方法)
    - [4.9.3 扫描目录（I1.H0 的 99 条）](#4.9.3-扫描目录i1.h0-的-99-条)
  - [4.10 进程、内存与时间侧信道](#4.10-进程内存与时间侧信道)
  - [4.11 网络端点与 Socket](#4.11-网络端点与-socket)
    - [4.11.1 endpoints（类 Z）](#4.11.1-endpoints类-z)
    - [4.11.2 网络视图](#4.11.2-网络视图)
  - [4.12 应用、签名与安装来源](#4.12-应用签名与安装来源)
  - [4.13 GPU、渲染、输入与媒体](#4.13-gpu渲染输入与媒体)
  - [4.14 系统服务与独立进程](#4.14-系统服务与独立进程)
- [5. 原生层（libmapledetect.so）](#5.-原生层libmapledetect.so)
  - [5.1 结构与加载](#5.1-结构与加载)
  - [5.2 关键探针与证据](#5.2-关键探针与证据)
  - [5.3 实现特征](#5.3-实现特征)
- [6. 数据资产](#6.-数据资产)
- [7. 加固与反分析](#7.-加固与反分析)
- [8. 3.0.0 → 3.1.1 版本差异](#8.-3.0.0--3.1.1-版本差异)
- [9. 对抗与缓解建议（研究/合规视角）](#9.-对抗与缓解建议研究合规视角)
- [10. 结论](#10.-结论)
- [附录 A　检测注册表（82 个完整组 + 23 个基础组）](#附录-a检测注册表82-个完整组--23-个基础组)
- [附录 B　325 项主目录检测条目全表](#附录-b325-项主目录检测条目全表)
- [附录 B-2　3.1 源码额外发现的 12 个检测条目（未收录于 3.0 目录）](#附录-b-23.1-源码额外发现的-12-个检测条目未收录于-3.0-目录)
- [附录 C　JNI 原生探针清单](#附录-cjni-原生探针清单)
- [附录 D　逆向覆盖率与产物清单](#附录-d逆向覆盖率与产物清单)

---

# 0. 摘要

MapleDetect 是一款面向 Android 游戏反作弊与环境检测的独立 App（中文名“Maple检测”，包名 `com.maple.detect`）。3.1.1 相比 3.0.0 在**主目录检测项集合上完全一致（325 项，ID 未变）**；本次源码级复核另发现 **12 个未收录于 3.0 目录的细分子条目**（`attestation_*` 6 项、`ace_cloud_*`/`ace_driver_*` 6 项），实际条目数为 **至少 337 项**。主要变化集中在：

1. **原生层能力扩张**：`libmapledetect.so` 通过 `RegisterNatives` 注册了 **120 个 JNI 探针**，覆盖 SELinux SIDTab 一致性、Binder ioctl 路径核对、netlink diag、perf/硬件断点、内核模块、supercall 时延等内核级观测；Java 侧实际调用 98 个。
2. **“契约/视图”类检测大量引入**：3.1 新增 `*_contracts`、`*_views`、`sidechannels` 等 30 余个检测组（如 `process_boundary_contracts`、`residency_sidechannels`、`parent_page_observers`、`kernel_observation_contracts`），用“同源多视图比对”替代单点特征匹配。
3. **ACE（腾讯 ACE 反作弊）专项深化**：`com.maple.detect.core.c9` 等类包含 80+ 方法、660+ 字符串，围绕 ACE 的 `libace.*`、`libtersafe`、`libGameSec` 做进程视图、内存完整性、GOT 表、执行时序、JIT cache 等检测。
4. **资产化规则表**：云手机/模拟器规则（`environment-rules-v1.json`，2 个规则集）、来源包访问规则（137 + 147 条）、关键字规则（31 条）、以及 640 KB 的 `package_padding.bin`。

核心结论：

- **条目规模**：3.0 目录口径 325 项；3.1 源码新增确认 12 项（`attestation_*` 子项 6、`ace_cloud_*`/`ace_driver_*` 6），另有约 40 个候选 id 待归类，实际条目数至少 337、可能接近 370–380（详见附录 D）。

- **覆盖面**：18 个类别（ROOT/HOOK/SELINUX/MOUNT/EMULATOR/PROPERTY/PROCESS/RESIDUE/APPS/MEMORY/CPU/GPU/DRM/RENDER/INPUT/MONO/GAME_MEMORY/UNLOCK_FREE_DEVICE）、至少 337 个条目（325 主目录 + 12 源码新增）、82 个完整检测组 + 23 个基础检测组。
- **技术深度**：从 Java 层（ClassLoader、动态代理、异常处理器、线程栈）到 Native 层（maps、linker、dl_iterate_phdr、inline hook、信号处理器）再到内核接口（SELinux 策略、Binder、netlink、perf_event、procfs 视图），形成“三层交叉验证”。
- **检测哲学**：3.1 明显转向“**多源一致性**”——同一事实用 Java API、/proc、/sys、native syscall、binder 调用、时钟侧信道等多种来源读取并比对，单点 Hook 难以全部覆盖。
- **对抗难度**：中高。纯用户态隐藏（如 Shamiko、Zygisk 隐藏）只能覆盖部分；SELinux 策略/SIDTab、Binder ioctl、supercall 时延等检测需要内核或 hypervisor 级对抗。

---

# 1. 样本与工程信息

## 1.1 基本属性

| 项目 | 值 |
|---|---|
| 包名 | `com.maple.detect` |
| 应用名 | Maple Detect / Maple检测 |
| versionName | 3.1.1 |
| versionCode | 79 |
| minSdkVersion | 28（Android 9） |
| targetSdkVersion | 35（Android 15） |
| compileSdkVersion | 35 |
| APK 大小 | 11,540,730 字节（约 11.0 MB） |
| APK SHA-256 | `575C1540C0F7A09A4A58BAB72B54F08878B855E12CC908089671125CB4D84A38` |
| 签名者 | `CN=Maple, O=Maple, C=CN` |
| 证书 SHA-256 | `30bafb57e3604afe93da13a1285516e043feb82b56a861a157b53ccaa27c3506` |
| DEX | 单 `classes.dex`，5,638,328 字节 |
| 类/方法/字段/字符串 | 4,986 类 / 21,603 方法 / 18,965 字段 / 32,973 字符串 |
| 原生库 | `lib/arm64-v8a/libmapledetect.so`（2,377,336 B）、`armeabi-v7a`（1,607,680 B）、`x86`（2,742,364 B）、`x86_64`（2,554,008 B） |
| 加固 | 未见整体加壳；代码经 R8 混淆（类名短化、资源文件名短化），字符串以中文为主明文存放 |

## 1.2 权限

```
android.permission.INTERNET
android.permission.ACCESS_NETWORK_STATE
android.permission.BLUETOOTH            (maxSdkVersion=30)
android.permission.USE_BIOMETRIC
android.permission.READ_EXTERNAL_STORAGE (maxSdkVersion=32)
android.permission.WRITE_EXTERNAL_STORAGE(maxSdkVersion=28)
android.permission.QUERY_ALL_PACKAGES
android.permission.POST_NOTIFICATIONS
com.maple.detect.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION
com.soter.permission.ACCESS_SOTER_KEYSTORE
com.asus.msa.SupplementaryDID.ACCESS
freemme.permission.msa
```

> 说明：`QUERY_ALL_PACKAGES` 是“扫描已安装应用/多开容器”的前提；`com.soter.permission.*`、`com.asus.msa.*`、`freemme.permission.msa` 分别对应腾讯 Soter 密钥库、华硕 MSA/移动安全联盟 OAID 体系的跨进程访问。

## 1.3 组件

| 类型 | 名称 | 说明 |
|---|---|---|
| Activity | `com.maple.detect.MainActivity` | 唯一导出 Activity，检测主界面 |
| Service | `com.maple.detect.core.SelinuxPolicyOracleService` | SELinux 策略 oracle（独立进程） |
| Service | `com.maple.detect.core.SelinuxPolicyZygotePreload` | Zygote 预加载辅助 |
| Service | `com.maple.detect.core.IsolatedRuntimeBaselineService` | 隔离进程运行时基线 |
| Service | `com.maple.detect.core.TeeModuleService` | TEE/KeyMint 模块探测 |
| Service | `com.maple.detect.core.SoterRuntimeService` | Soter 业务链探测 |
| Service | `com.maple.detect.core.ThanoxRuntimeService` | 颂拓（Thanox）运行时探测 |
| Service | `com.maple.detect.core.MediaProbeService` | MediaDrm/DRM 探测 |
| Service | `com.maple.detect.core.DuckSelinuxAuditService` | DuckDetector SELinux 审计（Eltavine SDK） |
| Service | `com.maple.detect.core.DuckSelinuxTimingService` | SELinux 审计时延测量 |
| Service | `com.eltavine.duckdetector.capability.selinuxpolicy.data.SelinuxContextValidityCarrierService` | 第三方 SDK 载体服务 |
| Receiver | `androidx.profileinstaller.ProfileInstallReceiver` | Baseline Profile 安装 |
| Provider | `androidx.profileinstaller.ProfileInstallerInitializer` | 同上 |

> 关键发现：`com.eltavine.duckdetector.*` 是**第三方 SELinux 审计 SDK（DuckDetector）**，说明 MapleDetect 在 SELinux 策略一致性上直接集成了外部能力。

---

# 2. 架构总览

## 2.1 启动与进程模型

```
MapleApplication.onCreate()
 ├─ Application.getProcessName() / Process.isIsolated()
 ├─ 注册全局 UncaughtExceptionHandler（记录 "MapleDetect" 日志）
 ├─ 若为主进程 或 runtime_baseline 进程：
 │    └─ C1.f9823a.b()            // 核心引擎初始化（C1 = core 包门面）
 └─ 主进程：启动 "maple-attestation-warmup" 守护线程
      └─ 预热的正是 Key Attestation/TEE 链路（避免首屏卡顿）
```

- **进程隔离**：主进程做 UI 与汇总；SELinux oracle、TEE、Soter、Thanox、MediaDrm、隔离基线等分别运行在独立 Service 进程（`android:process` 拆分），使“跨进程视图”检测成为可能。
- **预热**：`maple-attestation-warmup` 线程说明 Key Attestation 的证书链校验与 TEE 调用耗时较高，需要提前预热。

## 2.2 检测引擎与注册表

检测入口是一张集中注册表 `J1.T0`（3.1.1 共 **105 条**：82 条完整模式 + 23 条基础模式）。每条记录形如：

```java
new o0("hook", new Q0(0, d1.a, d1.class, "detect", "detect()Ljava/util/List;", 0, 11))
//  组ID      包装器   实例    实现类      入口方法        超时/优先级参数
```

- `o0`：检测组描述符（组 ID + 检测器包装器）。
- `Q0/P0/R0/S0`：不同签名的反射/直接调用包装器，统一 `detect()/detectDaily()/detectUltra()` 返回 `List<DetectionItem>`。
- 参数中的两个整数为**优先级/超时档位**（不同包装器语义不同），决定组间调度顺序。

基础模式（`basic`）只注册 23 个轻量组（root、apps、enhanced、mount_basic、selinux_basic、property_basic、device_property_cross、process_basic、runtime_context、runtime_framework、runtime_injection、endpoints_basic、oem_context、duck_basic、attestation、tee_anomaly、key_attestation、environment_trace、environment_consistency、root_manager_discovery、mount_parity、process_baseline、tee_sidechannel），用于快速扫描/低配设备。

## 2.3 结果模型

`C1.b`（DetectionItem）字段：

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | String | 条目 ID（如 `magisk`、`selinux_policy`） |
| `category` | `C1.f` | 18 类：ROOT / UNLOCK_FREE_DEVICE / HOOK / SELINUX / MOUNT / EMULATOR / PROPERTY / PROCESS / RESIDUE / APPS / MEMORY / CPU / GPU / DRM / RENDER / INPUT / MONO / GAME_MEMORY |
| `name` | String | 中文名称（如“Magisk 特征”） |
| `description` | String | 说明 |
| `status` | `C1.e` | PENDING / RUNNING / DETECTED / NOT_DETECTED / ERROR / SKIPPED |
| `severity` | `C1.i` | SAFE / INFO / LOW / MEDIUM / HIGH / CRITICAL（对应中文：安全/信息/低风险/中风险/高风险/严重） |
| `details` | List | 明细（字符串或键值对） |
| `evidence` | Map | 证据键值（路径、属性、PID、哈希等） |
| `causeCategory` | `C1.a` | 归因：ENVIRONMENT / USER_CONFIGURATION / THIRD_PARTY / PROTOCOL_VIOLATION / CROSS_VALIDATION |

## 2.4 扫描调度与条目目录（I1.H0）

`I1.H0` 内置一张 **99 条**的“扫描条目目录”，每条定义：

```java
b(序号, 条目ID, 展示名, 模块标签, 超时(ms), 级别枚举)
// 例：b(1, "game_ace_thread_comm", "检测到注入器线程特征", "process_self", 1000L, ...)
```

- **模块标签**：`process_self`、`runtime_process`、`zygisk_runtime`、`frida_runtime`、`java_debugger` 等，用于把条目路由到对应检测器。
- **超时**：100 ms～30 s（常见 1 s / 2 s / 5 s / 10 s / 15 s），说明每个条目都有独立执行预算，超时即 SKIPPED（避免单条卡死整体）。
- **优先级集合**：`I1.H0.f3925a`（4 条最高优先：`privileged_terminal_activity`、`game_zygisk_module_injection`、`zygisk_maps_injection`、`kernel_jitcache_signature`）；`f3926b`（26 条“强证据”）；`f3927c`（8 条“内存脏页/可执行映射”证据），用于结果加权与快速判定。

## 2.5 双档位与调度策略

- 完整模式：执行全部 82 个注册组，覆盖全部 325 个条目。
- 基础模式：只执行 23 个轻量组，去掉重原生/重 IO 的组（如 avc、sidtab、TEE 交叉），面向低端机/云手机快速出结果。
- 组间按注册表的包装器参数（优先级/超时档位）调度；单个条目超时即标记 SKIPPED，不阻塞整体。

---

# 3. 检测方法论总览

## 3.1 技术谱系

| 层面 | 主要手段 | 代表条目/组 |
|---|---|---|
| Java/ART | ClassLoader 链、动态代理、异常处理器、线程栈、方法/字段反射、JNI 表 | `runtime_classloader_chain`、`runtime_dynamic_proxy`、`lsposed_bridge_fields`、`art_jni_table_source` |
| Native | `/proc/self/maps`、`dl_iterate_phdr`、linker 符号、inline hook 扫描、信号处理器、memfd、匿名可执行映射 | `nativeCheckInlineHooks`、`nativeCheckDlIteratePhdr`、`game_maps_rwx`、`memfd` |
| 内核接口 | SELinux 状态/策略/SIDTab、Binder ioctl、netlink diag、perf_event、procfs 视图、syscall 时延 | `selinux_policy`、`binder_ioctl_parity`、`nativeProbeNetlinkDiag`、`root_ksu_syscall_timing` |
| 文件系统 | 挂载命名空间、overlay、路径存在性、多路径仲裁、文件系统类型 | `mount_namespace`、`overlay_debug`、`root_path_suppliers`、`path_quorum` |
| 属性/指纹 | `ro.*`/`persist.*` 属性、cmdline、auxv、Build 交叉、PIF 残留 | `bootloader_state`、`xsrc_buildprop_props`、`prop_area_integrity` |
| 密码学 | Key Attestation 证书链、StrongBox、Soter/KeyMint 授权标签、TEE 语义 | `att_a05_chain_verify`、`tee_placeholder_keymint`、`soter_service` |
| 时序/侧信道 | 系统调用耗时、SELinux 查询耗时、supercall 时延、页驻留、父进程页观察 | `nativeProbeSupercallLatencyIsolated`、`residency_sidechannels`、`parent_page_observers` |
| 数据资产 | 云手机/模拟器规则、来源包访问规则、签名表、关键字 | `environment-rules-v1.json`、`sourced-package-*-v1.json` |

## 3.2 18 个类别

| 类别 | 覆盖内容 | 代表条目 |
|---|---|---|
| ROOT | Root 框架、管理器、su 路径、策略泄露、获取侧信道 | `magisk`、`kernelsu`、`apatch`、`root_ksu_syscall_timing` |
| UNLOCK_FREE_DEVICE | 免解锁设备/工程机 | `unlock_free_device` 相关 |
| HOOK | Xposed/LSPosed/Zygisk/Riru/Substrate/Frida/inline hook/JNI 表 | `frida`、`saurik_maps_literal`、`lsposed_bridge_fields`、`art_jni_table_source` |
| SELINUX | 状态、策略、SIDTab、AVC、devpts、完整性侧信道 | `selinux_policy`、`selinux_integrity`、`selinux_chunqiu` |
| MOUNT | 挂载命名空间、overlay、隐藏挂载、路径仲裁 | `mount_namespace`、`root_mounts`、`overlay_debug` |
| EMULATOR | 模拟器/NEMU/转译环境 | `emulator_cpu`、`emulator_properties`、`gpu_emulation` |
| PROPERTY | 属性、cmdline、机型/补丁交叉、OEM、PIF | `bootloader_state`、`prop_fingerprint_cross`、`oem_rom_context` |
| PROCESS | 进程完整性、fd、TracerPid、进程谱系 | `tracer_pid`、`fd_scan`、`process_boundary_tracer` |
| RESIDUE | 卸载残留、PIF/Shamiko 残留 | `residue_*`、`duck_*` |
| APPS | 可疑应用、多开容器、签名 | `package_scan`、`app_signature_self` |
| MEMORY | maps、inline hook、RWX/memfd、页驻留 | `game_maps_rwx`、`anon_exec_mapping_named`、`residency_sidechannels` |
| CPU | CPU 拓扑/频率/指令集 | `cpu_topology_cv`、`cpu_frequency_cv` |
| GPU | GPU 渲染/驱动/内核绘制 | `gpu_emulation`、`gpu_kernel_draw` |
| DRM | MediaDrm/Widevine | `mediadrm_*` |
| RENDER | EGL/Vulkan/SurfaceFlinger | `egl_*`、`vulkan_*` |
| INPUT | 输入事件/无障碍 | `framework_context_integrity` |
| MONO | 单体/打包完整性 | `apk_physical_layout` |
| GAME_MEMORY | ACE 专项内存与进程视图 | `game_ace_*`、`ace_*` |

> 说明：3.0 版本提取的条目元数据中约 99 项的 category/severity 以混淆枚举常量表达，未能静态还原，因此本报告不逐项标注严重度；完整 ID/名称/说明见附录 B。

# 4. 分主题检测方法详解

> 本章按检测主题拆解 82 个完整组的关键实现。每组给出：注册信息、覆盖条目、关键证据（源码字符串/路径/属性/JNI）、判定逻辑与实现要点。
> 未特别说明时，“实现类”指 `J1.*` 包下的检测器类；“native”指 `libmapledetect.so` 中的 JNI 探针。

---

## 4.1 Root 与 Root 管理器

### 4.1.1 `root`（Root 框架特征，类 `C2`，入口 `detectUltra`）

覆盖条目（6）：`magisk`、`kernelsu`、`apatch`、`root_processes`、`root_properties`、`privisolated_root_selinux`。

关键证据与实现：

- **路径族**：`/data/adb/magisk`、`/data/adb/apatch`、`/data/adb/ap`、`/dev/.magisk`、`/data/adb/modules`、`/data/adb/ksu`、`/data/adb/ksud`。
- **多源确认**：APatch/KernelPatch 需要“**多源 APatch/KernelPatch 证据**”同时成立（路径 + 属性 + 内核模块 + supercall 时延），单一来源不直接判定。
- **内核侧**：`/proc/modules`（`nativeProbeKernelModuleTokens` 匹配 KernelSU/APatch 模块令牌）、`nativeScanProcForRoot`：从特权隔离进程**跨 PID** 核验 Root 挂载视图与专用 SELinux 域；证据串“从特权隔离进程跨PID核验Root挂载视图与专用SELinux域”。
- **时序侧信道**：`nativeProbeSupercallLatencyIsolated` 测量隔离进程的 supercall（KernelSU 的 syscall 入口）往返时延，正常内核与 KSU/APatch 内核存在稳定差异。实现上当 `supercall 键长时序比 > 3.0`（key 侧 >3000 ns 且显著高于空调用）时输出“信息: supercall 键长时序比: …”，该信号仅作辅助证据，需与路径/内核模块证据共同成立才判定 APatch（源码 `J1.C2.a()` 可见 `f12037a > 3000` 阈值判断）。
- **隔离进程覆盖率**：读取受限时输出“隔离进程覆盖不完整: 可读=… 拒绝=… 消失=…”并降级为“探测受限”，避免误报。

### 4.1.2 Root 管理器发现与身份

- `root_manager_discovery` / `root_manager_identity`（完整 + 基础模式均有）：
  - 枚举已安装包，匹配 Magisk（`com.topjohnwu.magisk`）、KernelSU（`me.weishu.kernelsu`）、APatch（`me.bmax.apatch`）、Shamiko/隐藏管理器、以及“随机包名重打包管理器”的图标/Activity/签名指纹；
  - `root-path-configuration-v1.properties` 内置 Magisk 路径：`/data/data/com.topjohnwu.magisk`、`/data/data/com.topjohnwu.magisk2`（用于检测“二次安装/分身管理器”）。
- `root_policy_leak`：读取 SELinux 策略中属于 Root 框架的 domain/type（如 `magisk`、`ksu`、`su`），策略文件 `/sys/fs/selinux/policy` 通常应用不可读，因此配合 oracle 服务与 native 查询。
- `hidden_root_env`：扫描“隐藏 Root 环境与工具路径”（`/data/local/tmp`、`/dev/*`、`/system/xbin/su`、`/sbin/su` 等）。
- `susfs_probe`：通过 `nativeProbeSusfsUidHook` 检查 SUSFS 的 uid hook（SUSFS 通过 hook `setresuid` 等实现 uid 隐藏）。
- `kernel_channel`：探测内核私有接口与隐藏挂载（KernelSU 的 `/data/adb/ksu`、`prctl` 通道、`/proc/kallsyms` 访问模式）。

### 4.1.3 Root 获取侧信道

- `root_acquisition_sidechannel`（类 `B2`）：条目 `root_ksu_syscall_timing`，`nativeProbeRootSyscallTiming` 对“获取 root 权限”的 syscall（如 `setuid(0)`、`open("/data/adb")`）做多轮计时，检测 KSU 内核 hook 带来的稳定延迟特征。
- 与 `syscall_timing`（类 `T3`）配合：对一组敏感 syscall（`getuid`、`openat`、`faccessat`、`stat`）做基线偏移检测。

---

## 4.2 开发者选项与进程能力（`enhanced`，类 `p0`）

覆盖“开发者选项、ADB、进程能力、调试开关”类条目（该组不直接构造条目，由辅助检测器产出；以下为按其名称与注册表标注归纳的检测点）：

- `Settings.Global.ADB_ENABLED`、`DEVELOPMENT_SETTINGS_ENABLED`、`Settings.Secure.ADB_ENABLED`；
- `ro.debuggable`、`ro.secure`、`service.adb.root`；
- `ActivityManager.isRunningInTestHarness()`、`Debug.isDebuggerConnected()`、`ApplicationInfo.FLAG_DEBUGGABLE`；
- 进程能力：`Process.myUid()` 与 `/proc/self/status` 的 `CapEff`（能力位）比对，检测被赋予 `CAP_SYS_ADMIN` 等异常能力的应用进程。

---

## 4.3 Hook 框架与注入

### 4.3.1 `hook`（Hook 框架与调用栈，类 `d1`）

覆盖条目（7）：`frida`、`magisk`、`saurik_maps_literal`、`substrate`、`xposed_lsposed`、`zygisk_riru`、`zygote_frame_dup`。

| 条目 | 检测方法 | 关键证据 |
|---|---|---|
| `frida` | 文件 + 映像 + 线程名 + 端口四路 | `/data/local/tmp/frida-gadget.so`、“当前进程加载了Frida/Gum映像”、`/proc/self/fd` 句柄、线程名 `gum-js-loop`/`gmain`/`pool-spawner` |
| `substrate` | maps 中出现 Substrate 路径 | `saurik_maps_literal`：maps 中出现 Substrate 相关路径（如 `/system/lib/libsubstrate.so`、`/data/local/tmp/libsubstrate.so`） |
| `xposed_lsposed` | maps + ClassLoader + 线程栈 | “maps中发现Xposed/LSPosed”、`/data/misc/lsposed`、`/data/adb/lspd`、外部 Xposed 模块 APK 加载告警 |
| `zygisk_riru` | 路径 + 进程 + fd | `/data/misc/riru`、`/data/adb/riru`、`/system/zygisk_magic`、rirud 守护进程 |
| `zygote_frame_dup` | 启动栈帧重复 | “启动栈帧重复”：多次启动后 `ZygoteInit.main`/`Application.onCreate` 帧在同一线程栈中出现多次（注入器重入特征） |
| `magisk` | 进程与路径 | magiskd/magisk 进程、`/data/adb/magisk` |

### 4.3.2 `lsposed`（LSPosed 运行时特征，类 `E1`，入口 `detectDaily`）

覆盖（6）：`lsposed_all_thread_stack`、`lsposed_bridge_fields`、`lsposed_class_loading`、`lsposed_hook_callback`、`lsposed_runtime_artifacts`、`lsposed_stack_enhanced`。

- **全线程栈扫描**：遍历 `/proc/self/task/*/stack` 与 Java 线程栈，查找 `LSPosed`/`de.robv.android.xposed` 相关帧（`lsposed_all_thread_stack`）。
- **桥接字段**：反射检查 `LSPosedBridge`、`XposedBridge`、`XposedHelpers` 的静态字段/方法是否被替换（`lsposed_bridge_fields`）。
- **类加载**：检查 ClassLoader 链中是否出现 LSPosed 的 `InMemoryDexClassLoader`/模块 APK（`lsposed_class_loading`）。
- **Hook 回调**：检测 `XposedBridge.handleHookedMethod` 调用栈或回调表（`lsposed_hook_callback`）。
- **ART 运行时产物**：`lsposed_runtime_artifacts`：dex2oat 产物、`/data/misc/profiles`、oat/vdex 指纹；`lsposed_mount_sidechannel` 另组检测 `lsposed_dex2oat_mount`（挂载点出现 LSPosed 的 dex2oat 临时挂载）。

### 4.3.3 `zygisk`（Zygisk 注入环境，类 `n4`）

覆盖（7）：`magisk`、`zygisk_daemons`、`zygisk_enhanced_env`、`zygisk_maps_injection`、`zygisk_namespace`、`zygisk_threads`、`zygisk_tracer_pid`。

- **环境变量**：`ZYGISK_ENABLED`、`magisk.process`（`getprop`/环境双读）。
- **进程**：`ps -T -p $$ 2>/dev/null || ps -A 2>/dev/null` 扫描 `zygiskd`、`magiskd`、`rirud`。
- **maps**：`/proc/self/maps` 中出现 Zygisk/模块装载路径（`/data/adb/modules/*/zygisk/*.so`、`/debug_ramdisk/*`）。
- **线程名**：`/proc/self/task/*/comm` 含 `zygisk`/`magisk`/`riru`/`xposed` 痕迹。
- **TracerPid**：`/proc/self/status` 的 `TracerPid` 非 0（被 ptrace 注入/调试）。
- **命名空间**：扫描 maps 中经 `/data/adb` 等受限路径加载的 SO，规避 linker namespace 绕过。

### 4.3.4 `runtime_context`（Java 运行时上下文，类 `Q2`）

覆盖（8）：`apatch`、`frida`、`java_debugger`、`kernel_security_context`、`kernelsu`、`magisk`、`runtime_cgroup_context`、`runtime_environment`。

- 读取 `/proc/self/{cmdline,cgroup,maps,mountinfo,fd}`、`/proc/bootconfig`；
- 检查 cgroup 中的精确 Root/Hook 标记（`runtime_cgroup_context`）；
- 扫描启动参数中的解锁、Root、安全降级标志（`flash.locked=0`、`verifiedbootstate=orange/red`、`vbmeta.device_state=unlocked`）；
- `java_debugger`：`Debug.isDebuggerConnected()` + `ActivityThread` 调试标志。

### 4.3.5 `runtime_framework`（ClassLoader 与动态代理，类 `S2`）

覆盖（7）：`frida`、`runtime_classloader_chain`、`runtime_dynamic_proxy`、`runtime_exception_handler`、`runtime_framework_maps`、`runtime_thread_stacks`、`runtime_vendor_framework`。

- **ClassLoader 链**：`getClassLoader()` 逐级 `getParent()`，检查 `PathClassLoader`/`DexClassLoader`/`InMemoryDexClassLoader` 的 dex 路径是否含 `/data/adb`、`/data/local/tmp`、模块 APK。
- **动态代理**：对 `Application`、`ClassLoader`、`PackageManager` 三个关键对象做 `Proxy.isProxyClass()`/`getInvocationHandler()` 检查（“对Application、ClassLoader与PackageManager三个关键对象核验是否被java.lang.reflect.Proxy代理”）。
- **异常处理器**：读取 `Thread.getDefaultUncaughtExceptionHandler()`，检查是否被替换为第三方（`runtime_exception_handler`）。
- **线程栈**：`/proc/self/task/*/stack` 与 Java 栈双读，扫描 Hook 框架类（`runtime_thread_stacks`）。
- **厂商框架**：`runtime_vendor_framework` 检查 OEM 私有框架/服务（`org.matrix.vector`、`com.oplus.*` 等）与虚拟运行环境类。
- Native：`nativeFindSystemClass`、`nativeProbeActivityManagerProxy`、`nativeQuerySystemServices` 从 native 侧查 Binder 代理是否为动态代理。

### 4.3.6 `runtime_injection`（Native 注入映像归因，类 `h1`）

基础模式保留组。核心：`nativeCheckDlIteratePhdr`（遍历 `dl_iterate_phdr` 结果，找无文件后备的匿名可执行段与异常 SO）与 `nativeScanRuntimeInjection`（遍历 `/proc/self/maps` 找注入映像）。

判定要点：
- 匿名可执行映射（无 `pathname` 的 `r-xp`/`rwxp`）；
- `/memfd:`、`/dev/ashmem`、`(deleted)` 的映射；
- 加载路径不在系统白名单（`/system`、`/vendor`、`/apex`、`/data/app`）内的 SO；
- SO 的 ELF 头与文件系统内容哈希不一致（`nativeProbeElfArchitecture` 辅助）。

### 4.3.7 `memory`（内存映射与 Inline Hook，类 `I1`）

覆盖条目由 `I1.H0` 条目目录与 `I1.*` 检测器产生：`game_maps_rwx`、`game_maps_memfd`、`game_maps_jit_anomaly`、`game_maps_ashmem`、`game_maps_deleted`、`dup_core_threads`、`anon_exec_mapping_named` 等。

检测方法：
- `/proc/self/maps` 全量解析：RWX 段、memfd、ashmem、deleted、JIT cache 异常；
- `nativeCheckInlineHooks`：对关键 libc/ART 函数做 prologue 字节比对（x86/arm64 的 `mov`/`ldr`/`b` 跳转特征）；
- `nativeCheckAnonymousExec`：匿名可执行映射；
- `nativeCheckMemfd`：`memfd_create` 产生的可执行文件描述符；
- `game_smaps_dirty`：`/proc/self/smaps` 的 `Shared_Dirty`/`Private_Dirty` 异常。

### 4.3.8 `signal`（信号处理器完整性，类 `q3`）

- `nativeCheckSignalHandlers`：比对 `sigaction` 表（`SIGSEGV`、`SIGILL`、`SIGTRAP`、`SIGABRT`）的处理函数是否指向非系统库（Hook/反调试框架常接管这些信号）；
- 检查 `SIGSYS`/`SIGSEGV` handler 的 `SA_SIGINFO` 标志与 `si_code` 行为。

### 4.3.9 `hardware_breakpoints`（硬件断点，类 `Y0`）

- `nativeProbeHardwareBreakpoints`：通过 `perf_event_open`（`PERF_TYPE_BREAKPOINT`）或 `PTRACE_PEEKUSER` 检查调试寄存器 DR0-DR7 是否被设置（游戏外挂/调试器常用硬件断点）。

### 4.3.10 `art_method_hook` / `self_binary` / `art_jni_table_source`

- `art_method_hook`（条目 `art_method_hook` 等）：检查 `ArtMethod` 的 entry_point 是否被替换、`JNI` 函数表（`JNINativeInterface`）指针是否越界/指向非 libart 区域；
- `self_binary`（条目 `self_module_crc`）：读取自身 `libmapledetect.so` 的 maps 段与磁盘文件做 CRC 比对，检测被 patch；
- `art_jni_table_source`：从 native 侧读 JNI 表来源（`nativeProbeJniTableSource`）。

---

## 4.4 SELinux 体系

### 4.4.1 `selinux`（SELinux 状态与策略，类 `i3`）

覆盖（4）：`selinux_context`、`selinux_policy`、`selinux_prev_domain`、`selinux_state`。

- **状态**：读 `/sys/fs/selinux/enforce`、`/sys/fs/selinux/policyvers`、`/proc/self/attr/current`；
- **策略**：`/sys/fs/selinux/policy`（普通应用通常不可读，读失败时输出“普通应用无权读取SELinux策略文件”，并以 native `nativeCheckSelinuxPolicy` 与 oracle 服务补充）；
- **域**：当前进程的 SELinux 域是否命中 Root 框架类型（`magisk`、`ksu`、`su`、`privisolated`），证据串“重要: 当前进程运行在Root框架SELinux域”；
- **前域**：`/proc/self/attr/prev`（切换前的域），用于识别“先 su 后切回”的进程；
- **一致性**：策略状态页与策略上下文视图交叉，证据串“已核对策略状态页与策略上下文视图，未发现策略被替换的迹象”。

### 4.4.2 `selinux_integrity`（SELinux 完整性侧信道，类 `l3`）

覆盖（2）：`selinux_chunqiu`、`selinux_integrity`。这是 3.1 的重点：**通过“查询行为/耗时/返回形态”推断策略是否被篡改**，而非读策略内容。

- 依赖独立服务 `SelinuxPolicyOracleService`（单独进程）+ `DuckSelinuxAuditService`/`DuckSelinuxTimingService`（Eltavine DuckDetector SDK）+ native `nativeProbeEnvironmentProfiles`；
- 检测项包括：
  - 策略查询环境/服务/授权/时序异常；
  - 策略视图不一致（`selinux_policy_view` 类）；
  - 策略版本偏低、策略被弱化/放宽；
  - **审计记录泄露**（`selinux_chunqiu`：AVC 审计日志被读取/泄露）；
  - `KernelSU策略类型`（策略中出现 KSU 自定义类型）。
- 证据串示例：“SELinux策略查询环境异常”、“SELinux策略严重弱化”、“SELinux策略版本偏低”、“SELinux审计记录泄露”、“检测到Selinux修改（侧信道）”。

### 4.4.3 SIDTab / AVC / devpts / binder

| 组 | 方法 | JNI |
|---|---|---|
| `avc_domain_leak` | 读 `/sys/fs/selinux/avc` 或 dmesg 中的 AVC 拒绝记录，推断域/策略 | — |
| `selinux_integrity`（SIDTab 部分） | 枚举 `sidtab` 条目一致性（策略内存结构被篡改时 SID 映射不一致） | `nativeProbeSidtabConsistency(Isolated)` |
| `devpts` | `/dev/pts/*` 的 SELinux 标签（`adb`/`shell` 域），检测终端/调试通道 | `nativeProbeDevptsLabels` |
| `binder_ioctl_parity` | 对同一 Binder 事务分别走 Java Binder、`ioctl(BINDER_WRITE_READ)`、`/dev/binder` 直读三条路径，比对结果（Hook Binder 代理会暴露） | `nativeProbeBinderIoctlParity` |
| `selinux_sidechannel`（模拟） | 策略查询耗时突增/超时，疑似 TEE 模拟或策略替换 | `nativeProbeSelinuxStatusAbiIsolated`、`nativeProbeSelinuxAttrTimingIsolated`、`nativeProbeSelinuxProcAttrIsolated`、`nativeProbeSelinuxStatusPageIsolated` |

---

## 4.5 挂载与文件系统

### 4.5.1 `mount`（挂载命名空间，类 `K1`）

覆盖（3）：`mount_namespace`、`overlay_debug`、`root_mounts`。

- **命名空间**：比较 `/proc/self/ns/mnt` 与 `/proc/1/ns/mnt` 的 inode（不同即独立挂载命名空间）；输出“Mount命名空间独立隔离”或“与init共享”；
- **Root 挂载**：`/proc/self/mountinfo` 中匹配 magisk/ksu/apatch 路径、`/debug_ramdisk`、`overlay` 的 lower/upper 组合；
- **debug_ramdisk**：`/debug_ramdisk/force_adb`、`/debug_ramdisk/adb_debug.prop`、`/debug_ramdisk/userdebug_plat_sepolicy.cil`；
- **Overlay**：`/proc/filesystems` 是否支持 overlayfs，结合 mountinfo 中 overlay 挂载做告警；
- **硬件身份覆盖**：“/proc/cpuinfo与soc0 serial_number共享同一挂载来源，符合批量硬件身份覆盖”（云手机批量伪造机型的关键证据）；
- Native：`nativeScanMounts`、`nativeScanMountinfo`。

### 4.5.2 挂载一致性与其他组

| 组 | 方法 |
|---|---|
| `mount_parity` | Java `File`/`Os.stat` + `/proc/self/mountinfo` + native `statfs` 三路对照，检测“Java 层被 Hook 隐藏挂载” |
| `path_quorum` | 同一路径经 `File.exists`、`Os.access`、`Os.lstat` 三路探测，结果分歧即视为路径过滤 Hook（`nativeProbePathQuorum`） |
| `root_path_suppliers` | `nativeProbeRootPathSuppliers`：检查 `/system/bin/su`、`/sbin/su` 等路径的“供给者”（哪个进程/挂载提供了该路径） |
| `hidden_root_env` | 遍历 `/data/local/tmp`、`/dev`、`/system/xbin` 等目录，检测隐藏的 Root 工具 |
| `filesystems` | `nativeCheckFilesystems`：检查异常文件系统类型（如 `overlay` 落在系统分区、`tmpfs` 挂载在 `/system`） |

---

## 4.6 属性与指纹

### 4.6.1 `property`（Bootloader 与构建属性，类 `s2`）

覆盖（4）：`bootloader_state`、`build_integrity`、`debug_security`、`property_consistency`。

- **Bootloader**：`ro.boot.flash.locked`、`ro.boot.verifiedbootstate`（green/yellow/orange/red）、`ro.boot.vbmeta.device_state`；
- **构建**：`ro.build.tags`（test-keys/dev-keys/release-keys）、`ro.build.type`（user/userdebug/eng）、`ro.build.fingerprint`、`ro.build.version.security_patch`；
- **调试安全**：`ro.secure`、`ro.debuggable`、`service.adb.root`；
- **一致性**：`getprop` 与 native `nativeReadProperties`（直接读属性区）双路比对；
- Native：`nativeParseCmdline`（解析 `/proc/cmdline` 中的 `androidboot.*`）。

### 4.6.2 `property_cross`（机型与补丁交叉验证，类 `r2`）

覆盖（4）：`prop_build_tags_cross`、`prop_fingerprint_cross`、`prop_multi_source`、`prop_security_patch_cross`。

- `ro.build.fingerprint` 与 `ro.product.*`（brand/model/device/manufacturer）交叉，检测“机型伪造但指纹未同步”；
- `ro.build.version.security_patch` 与 `ro.build.version.sdk` 的兼容性（补丁日期晚于系统版本等）；
- 多源：`getprop`、`/system/build.prop`、`/vendor/build.prop`、`/odm/etc/build.prop`、native 属性区。

### 4.6.3 `cross_source`（多源属性交叉，类 `N1`）

覆盖（3）：`xsrc_buildprop_props`、`xsrc_path_probe`、`xsrc_proc_read`。

- **三路路径探测**：同一敏感路径经 `java.io.File.exists`、`Os.lstat`、`Os.access` 三条独立路径观测，结果分歧即判定“至少一条被 Hook（典型为只拦截 Java 层以隐藏 Root 文件）”；
- **proc 双路读取**：`/proc/self/maps`、`/proc/self/mounts` 的 Java 读与 native 读比对，动态 maps 变化被排除；
- **build.prop 文件 vs 属性区**：读取各分区 build.prop 与运行时属性区比对。

### 4.6.4 `prop_context`（属性上下文，类 `n2`）

覆盖（3）：`prop_area_integrity`、`prop_context_emulator`、`prop_context_listing`。

- 属性区（`/dev/__properties__`）的可读性与格式一致性；
- 模拟器上下文：`ro.kernel.qemu`、`ro.hardware`（goldfish/ranchu）、`ro.product.cpu.abi` 等组合；
- 属性列表完整性：`getprop` 全量输出与 native `nativeReadAllProperties` 比对条目数。

### 4.6.5 `oem_context`（OEM 与动态分区，类 `U1`）

覆盖（2）：`oem_partition_context`、`oem_rom_context`。

- 识别 Oplus/一加（`ro.oxygen.version`）、MIUI（`ro.miui.ui.version.name`）、ColorOS（`ro.build.version.oplusrom`）等 ROM；
- 动态分区：`/dev/block/dm-*`、`/apex/`、EROFS、OEM Overlay；
- 说明串：“OEM Overlay/APEX/EROFS/dm-*本身均不判定为Root”，仅用于校准挂载判断（避免误报）。

### 4.6.6 `duck`（PIF 残留与原生接口）

`duck`/`duck_basic` 组对应 **Play Integrity Fix（PIF）残留** 与 DuckDetector 原生接口：
- 属性：`ro.pif.*`、`ro.duck.*`（`nativeReadPifProperties`）；
- 文件：`/data/adb/modules/playintegrityfix`、`pif.json`、`/data/adb/pif*`；
- 原生接口：`nativeCheckDuckRuntime` 检查 DuckDetector 运行时（是否被集成/篡改）。

---

## 4.7 模拟器、云手机与虚拟化

### 4.7.1 `emulator`（模拟器特征，类 `W`）

覆盖（3）：`emulator_cpu`、`emulator_properties`、`gpu_emulation`。

- **NEMU（网易 MuMu）专项**：内置大量路径指纹，如：
  - `/system/app/nemu-cloner/`、`/system/bin/nemuVM-nemu-service`、`/system/lib/nemuguest.ko`、`/system/lib/nemusf.ko`、`/system/bin/nemuupdater`；
  - `/init.ttVM_x86.rc`、`/system/framework/nemu-apache-http.jar`、`boot-nemu-apache-http.oat/art/vdex`；
  - `/system/app/nemu-vapi-android-pack/`、`/system/app/nemu-vinput-pack/`、`/system/priv-app/TiantianIME/`；
  - `/system/lib/arm`、`/vendor/lib/arm`（x86 宿主中的 ARM 转译库）。
- **CPU**：`ro.product.cpu.abi`、`/proc/cpuinfo` 的 Hardware/processor 字段、ARM 转译（houdini/nativebridge）特征；
- **GPU**：`gpu_emulation`：渲染器字符串（`SwiftShader`、`goldfish`、`ranchu`）、EGL/Vulkan 设备枚举异常。

### 4.7.2 `cloud_service`（云手机环境，类 `H`）

- `nativeProbeCloudService`：探测云手机厂商的服务/属性（如 `ro.xxx.cloud`、云机特有的 `persist.*` 属性、`/system/cloud*` 路径）。
- 规则资产：`environment-rules-v1.json` 的 `cpfc.zip` 规则集，包含厂商画像（`DuoDuoYun` 多多云等）与匹配特征：
  ```json
  {"name":"DuoDuoYun","displayName":"多多云","type":1,
   "features":[{"mode":"match_part","percent":7,
     "leaves":[{"type":3,"key":"A","value":"/system/lib64/libImgDealForDdy.so","label":"多多云特征路径"},
               {"type":3,"key":"A","value":"/sdcard/ddydownsize/","label":"..."}]}]}
  ```
  规则支持 `match_part`/`percent`/`type` 等匹配模式，可按“部分匹配 + 命中比例”评分。

### 4.7.3 虚拟化与多开容器

| 组 | 方法 |
|---|---|
| `virtual_runtime_contracts`（`l4`） | `nativeProbeVirtualRuntimeContracts`：检查 VirtualApp/双开框架的类、进程、数据目录 |
| `application_identity_views`（`n`） | `nativeProbeApplicationIdentity`：同一应用的多身份视图（包名/UID/签名/sourceDir）比对 |
| `package_visibility`（`Z1`） | 应用可见性：`PackageManager` 可见包列表 vs `pm list packages` vs native 扫描，检测隐藏应用/双开 |
| `process_lineage`（`m2`） | `uid_map`/`gid_map`、`NSpid` 层级、`/proc/self/ns/user`：非初始用户/PID 命名空间即容器/云手机特征；dataDir/APK 路径是否在系统规定位置 |
| `sandbox_boundary`（`Y2`） | `nativeProbeSandboxBoundary(Target)`：应用沙箱可访问路径边界，检测被放宽的 DAC/SELinux 边界 |
| `sourced-package-*` 规则 | 见第 6 章：对“来源包/重打包/多开容器”的特征表（137+147 条） |

---


## 4.8 Key Attestation 与 TEE

这是 MapleDetect 技术含量最高的部分：不再依赖属性/文件特征，而是**主动向 Keystore/TEE 申请一份可验证的密钥证明（Key Attestation）**，再用 X.509 扩展做密码学判定。

### 4.8.1 `key_attestation`（引导锁与硬件锁定状态，类 `w1`，14 项）

条目（14）：`att_a01_boot_status`、`att_a02_device_locked`、`att_a03_patch_level`、`att_a04_boot_hash`、`att_a05_chain_verify`、`att_a06_revocation`、`att_a07_cert_metadata`、`att_a08_strongbox`、`att_a09_device_id`、`att_a10_challenge`、`attestation_anchor_missing`、`attestation_device_props_mismatch`、`attestation_strongbox_unavailable`、`tee_key_description_strict_parse`。

实现要点：

1. **生成证明密钥**：`KeyGenParameterSpec` 声明 `setAttestationChallenge(random)`，算法 EC/RSA；生成失败按错误码判定认证能力（“生成一次证明密钥，按返回的错误码判定认证能力”）。
2. **解析 KeyDescription 扩展（OID 1.3.6.1.4.1.11129.2.1.17）**：
   - `RootOfTrust`（tag 704）：`verifiedBootKey`、`deviceLocked`、`verifiedBootState`、`verifiedBootHash`；
   - 按固定口径给出 **A-01 四级引导锁状态（0/1/2/3）**：“解析RootOfTrust(704)并按A-01口径给出0/1/2/3四级引导锁状态，非3级即异常”；
   - `deviceLocked=false` → “重要: 证明声明deviceLocked=false，引导处于解锁状态”；
   - 已锁但验证未通过 → “已锁但引导验证未通过”。
3. **证书链**：`att_a05_chain_verify` 校验叶证书 → 中间证书 → Google 根证书；锚点缺失即 `attestation_anchor_missing`。
4. **挑战/公钥绑定**：`att_a10_challenge` 验证证书中的 challenge 与本次随机 Nonce 一致，且叶公钥属于本次生成的一次性密钥（“验证返回证书中的挑战与本次随机Nonce一致”、“验证证书叶公钥属于本次生成的一次性密钥”）。
5. **吊销**：`att_a06_revocation` 比对内置吊销名单，联网时补充 Google 吊销列表（“已比对本机内置吊销名单…本次已联网补充吊销名单”）。
6. **StrongBox**：`att_a08_strongbox` 只读核对 `StrongBox` 能力声明，不强制生成密钥（避免部分设备报错）。
7. **超时保护**：证明采集超过 20 秒即跳过（“证明采集超过20秒，本次跳过”）。

### 4.8.2 `attestation`（Key Attestation 状态，类 `F`，9 项）

条目（9）：`attestation_aosp_root`、`attestation_available`、`attestation_patch_levels`、`attestation_revocation`、`attestation_root_of_trust`、`boot_hash_consistency`、`boot_properties`、`knox_warranty`、`strongbox_key_generation`。

- `attestation_aosp_root`：证书链是否能锚定到 AOSP 根（非 Google 根即“密钥证明来源异常”）；
- `attestation_patch_levels`：`attestationApplicationId` 中的 OS patch level 与系统属性比对；
- `knox_warranty`：三星设备读取 Knox warranty bit（`ro.boot.warranty_bit`）；
- `boot_hash_consistency`：`verifiedBootHash` 与 `ro.boot.vbmeta.digest` 一致性。

此外，`J1.F.detect()` 还会返回 6 个细分子条目：`attestation_challenge`（随机挑战）、`attestation_chain`（证书签名链）、`attestation_key_binding`（密钥绑定）、`attestation_trust_anchor`（受信根）、`attestation_security_level`（Software/TEE/StrongBox 安全级别）、`keymint_security_level`（KeyMint 密钥安全级别）；它们与 `attestation_available` 一起构成“可用性 + 分量校验”的双层输出（源码 `J1.F.detect()` 的 `Q1.o.U(bVar5, a3, a4, a5, a6, ...)` 可见）。

### 4.8.3 `tee_anomaly`（TEE 授权标签，类 `Y3`，14 项）

条目（14）：`tee_app_id_challenge`、`tee_boot_state_cross`、`tee_certificate_unavailable`、`tee_chain_consistency`、`tee_creation_time_semantics`、`tee_device_identifiers`、`tee_keyusage_purpose`、`tee_module_hash_semantics`、`tee_oversized_challenge`、`tee_placeholder_keymint`、`tee_secure_boot_mismatch`、`tee_sigalg_issuer`、`tee_tag_expectation`、`tee_vendor_patch_cross`。

这一组专门针对 **TEE 模拟器（TEESimulator-RS 等）** 与“占位 KeyMint”：

| 条目 | 检测逻辑 | 证据串 |
|---|---|---|
| `tee_placeholder_keymint` | 声明 TEE/StrongBox 级却返回软件级证明；“两级安全级别不一致” | “重要: 两级安全级别不一致，疑似占位KeyMint仍输出密钥”、“重要: 声明TEE/StrongBox级却只有…” |
| `tee_module_hash_semantics` | KeyMint 4 级证明必须有 `MODULE_HASH`，缺失/长度异常即判 | “核验KeyMint 4级证明中的MODULE_HASH标签”、“重要: KeyMint 4级证明缺少MODULE_HASH”、“重要: MODULE_HASH长度异常:” |
| `tee_device_identifiers` | 未请求 ID 证明却携带 SERIAL/IMEI/MEID 等设备标识标签 | “检测未请求ID证明时attestation却携带SERIAL/IMEI/MEID等设备标识标签” |
| `tee_keyusage_purpose` | 叶证书 X.509 `KeyUsage` 与授权列表 `KeyPurpose`（tag 1）比对 | “比对叶证书X.509 KeyUsage与授权列表KeyPurpose(标签1)” |
| `tee_sigalg_issuer` | 叶证书签名算法与签发者公钥算法（EC/RSA）一致性 | “比对叶证书签名算法与签发者公钥算法(EC/RSA)是否相符” |
| `tee_creation_time_semantics` | 密钥创建时间与证明时间语义（模拟器常为固定时间） | — |
| `tee_boot_state_cross` / `tee_secure_boot_mismatch` | 证明中的启动状态与 cmdline/bootconfig 原始启动状态交叉 | “比对可信硬件证明与cmdline/bootconfig原始启动状态” |
| `tee_app_id_challenge` | 证书未忠实地回显随机挑战，却携带 `ATTESTATION_APPLICATION_ID(709)` | “检测证书未忠实回显随机挑战却携带ATTESTATION_APPLICATION_ID(709)” |
| `tee_chain_consistency` | 链中各级安全级别一致性 | — |

处置建议（App 内置文案）：“卸载TEE模拟类模块(TEESimulator-RS等)后重启，或回锁引导(BL)后重试”。

### 4.8.4 `keymint_authorization`（KeyMint 授权与 TEE 伪装，类 `A1`）

条目 `keymint_authorization`：

- 生成声明了 `PURPOSE_ENCRYPT/DECRYPT` 或 `PURPOSE_SIGN/VERIFY` 的密钥，然后**故意执行未授权用法**（如用 encrypt-only 密钥做签名），正常 KeyMint 必须拒绝（`KeyProperties` 边界）；
- 若未授权用法被接受 → “提示: 密钥参数未被真正执行，可能是模拟器 TEE 或被修改的 KeyMint 实现”，条目判为 `keymint_authorization`（“检测到TEE伪装”）。

### 4.8.5 其他 TEE 相关

- `tee_module`（类 `f4`）：`nativeEnableTeeReflection`，探测 TEE 模块（`/dev/tee0`、`/dev/teepriv0`）与厂商 TEE 服务；
- `soter_service`：通过 `com.soter.permission.ACCESS_SOTER_KEYSTORE` 与独立 `SoterRuntimeService` 走腾讯 Soter 业务链（设备安全认证、密钥准备、签名会话），核对“设备安全认证 → 密钥准备 → 签名会话”三阶段是否可信；
- `tee_sidechannel`（基础模式）：策略查询时延/返回形态判断 TEE 是否被模拟。

---

## 4.9 ACE（腾讯反作弊）专项

MapleDetect 集成了针对 **腾讯 ACE（Anti-Cheat Expert）** 运行时的检测，共 **70 个** `ace_*`/`game_*` 条目（64 个主目录条目 + 6 个 3.1 源码新增的云运行/驱动条目），核心实现类 `com.maple.detect.core.c9`（80+ 方法、660+ 字符串），并配合 native `nativeProbeAce*` 系列与 `I1.H0` 的 99 条扫描目录。

### 4.9.1 条目清单（70 项）

| 条目 ID | 名称 | 条目 ID | 名称 |
|---|---|---|---|
| `ace_houdini_translation` | 应用兼容转译环境 | `ace_misc_memory_access` | 检测到进程内存异常访问 |
| `ace_cloud_artifacts` | 虚拟运行环境特征 | `ace_cloud_properties` | 云运行环境属性 |
| `ace_cloud_correlation` | 云运行环境交叉验证 | `ace_cloud_system_service` | 云运行系统服务 |
| `ace_driver_nodes` | 可疑驱动设备节点 | `ace_driver_modules` | 可疑驱动模块 |
| `game_accessibility` | 无障碍服务检测 | `game_ace_fd_exec` | 检测到注入文件与执行映射关联 |
| `game_ace_inline_opcode` | 检测到原生函数入口修改 | `game_ace_process_identity` | 检测到进程身份异常 |
| `game_ace_thread_comm` | 检测到注入器线程特征 | `game_adb_debugging` | ADB调试检测 |
| `game_anti_debug` | 反调试/信号检测 | `game_bind_mounts` | Bind Mount专项检测 |
| `game_build_cross` | Build属性交叉 | `game_cacerts` | Cacerts挂载检测 |
| `game_capabilities` | Linux能力检测 | `game_classloader_chain` | ClassLoader链检测 |
| `game_developer_options` | 开发者选项检测 | `game_egl_draw_hook` | EGL绘制层注入检测 |
| `game_env_markers` | 环境变量标记 | `game_fd_scan` | 文件描述符扫描 |
| `game_fp_segments` | Fingerprint 分段分析 | `game_frida_files` | Frida文件检测 |
| `game_frida_processes` | Frida进程检测 | `game_high_risk_correlation` | 高危三源组合校验 |
| `game_hook_libs_linker` | Hook库枚举检测 | `game_injected_libs` | 注入库检测(maps) |
| `game_inmemory_dex` | InMemoryDEX检测 | `game_input_device_injection` | 虚拟输入设备检测 |
| `game_ld_library_path` | 动态库路径检测 | `game_linker_symbols` | Linker符号检测 |
| `game_magisk_env` | Magisk环境残留 | `game_maps_ashmem` | ASHMEM异常检测 |
| `game_maps_deleted` | Deleted映射检测 | `game_maps_jit_anomaly` | JIT段异常检测 |
| `game_maps_memfd` | 检测到异常匿名内存注入 | `game_maps_rwx` | Maps RWX段检测 |
| `game_mem_info` | 内存总量检测 | `game_mount_ns` | Mount命名空间 |
| `game_mt_activity` | MT管理器Activity检测 | `game_native_bridge` | Native Bridge检测 |
| `game_native_bridge_linker` | Native Bridge检测 | `game_oem_unlock` | OEM解锁检测 |
| `game_overlay_mounts` | Overlay挂载检测 | `game_package_scan` | 检测到可疑应用 |
| `game_parasite_lsposed` | LSPosed Parasite模式 | `game_rw_system` | 系统分区RW检测 |
| `game_seccomp` | Seccomp状态检测 | `game_selinux_anomaly` | SELinux上下文异常 |
| `game_shadowhook_dobby` | ShadowHook/Dobby检测 | `game_signal_handler_integrity` | 游戏信号处理器完整性 |
| `game_smaps_dirty` | SMAPS页面异常 | `game_stack_probe` | Stack Trace检测 |
| `game_storage_info` | 存储空间检测 | `game_unlock_free_artifacts` | KernelSU越狱持久化工件 |
| `game_unlock_free_device` | 检测到KernelSU特征 | `game_unlock_free_kernel_module` | KernelSU活动LKM |
| `game_unlock_free_kernel_policy` | KernelSU内核与SELinux标记 | `game_unlock_free_magica_process` | Magica瞬时进程 |
| `game_unlock_free_magica_transaction` | Magica启动事务窗口 | `game_unlock_free_manager_capability` | KernelSU越狱能力组件 |
| `game_unlock_free_mounts` | KernelSU Metamodule挂载 | `game_xposed_class` | Xposed Class加载检测 |
| `game_zygisk_env` | Zygisk环境检测 | `game_zygisk_module_injection` | Zygisk模块注入(maps) |
| `game_zygisk_prev_selinux` | Zygisk SELinux上下文 | `game_zygisk_processes` | Zygisk进程检测 |

### 4.9.2 检测方法

1. **进程视图**（`ace_process_views` 组，类 `h`）：`nativeProbeAceProcessViews` + `nativeCollectProcessViews`，用 `/proc`、`ps`、`ActivityManager`、native `getpid/getppid` 多视图核对进程身份；`game_ace_process_identity`、`game_ace_thread_comm`（线程名 `comm` 中出现注入器命名）。
2. **内存完整性**（`ace_memory` 组 + `I1`）：`game_maps_rwx`、`game_maps_memfd`（`/memfd:`、`/memfd:jit-cache`）、`game_maps_jit_anomaly`、`game_maps_ashmem`、`game_smaps_dirty`（`Shared_Dirty` 异常）、`ace_got_integrity`（GOT 表项是否被改写到非白名单模块）、`ace_module_code`（模块代码段哈希）。
3. **执行时序**（`ace_execution` 组，类 `K`）：`nativeProbeAceExecutionIntegrity`、`nativeProbeAceMemoryIntegrity`，测量关键函数（`art::Invoke`、`dlopen`、`pthread_create`）调用时序分布，检测 inline hook 引入的抖动。
4. **本地特征**（`ace_local` 组，类 `b`）：`nativeProbeAceLocalChecks`，检测 Zygisk 模块本地特征、`runtime_zygisk_components`。
5. **辅助侧信道**（`ace_misc_sidechannels` 组，类 `e`）：`nativeProbeAceMiscSidechannels(Selected)`。
6. **高危组合**（`game_high_risk_correlation`）：三源（进程 + 内存 + SELinux）同时命中才升级为高危，降低单点误报。
7. **Native 侧**：`nativeProbeAceEnvironment`、`nativeProbeAceExecutionIntegrity`、`nativeProbeAceMemoryIntegrity`、`nativeProbeAceMiscSidechannels`、`nativeProbeAceLocalChecks`、`nativeProbeAceProcessViews`，均在 `libmapledetect.so` 中实现，且带 `Selected` 变体（按需裁剪探测项，降低耗时）。
8. **ACE 库识别**：`c9` 内置 ACE 相关库名/符号（`libace.so`、`libtersafe.so`、`libGameSec.so`、`libanogs.so`）与特征串，用于判断“是否在 ACE 保护进程内运行”以及“ACE 自身是否被篡改”。

### 4.9.3 扫描目录（I1.H0 的 99 条）

- 条目按模块标签路由：`runtime_process`（11）、`runtime_framework`（7）、`maps`（5）、`runtime_injection`（5）、`hook_runtime`（5）、`lsposed`（5）、`endpoints`（5）、`native_realtime`（4）、`ace_memory`（4）、`hook_attribution`（4）、`art_methods`（4）、`process_self`（3）等；
- 每条有独立超时（100 ms～30 s，常见 5–15 s），结果状态机为 PENDING→RUNNING→DETECTED/NOT_DETECTED/ERROR/SKIPPED；
- 三组优先级集合（4 / 26 / 8 条）用于“快路径判定”：`privileged_terminal_activity`、`game_zygisk_module_injection`、`zygisk_maps_injection`、`kernel_jitcache_signature` 等命中即优先出结论。

---

## 4.10 进程、内存与时间侧信道

| 组（类） | 条目/方法 | 说明 |
|---|---|---|
| `process`（`k2`） | `apatch`、`fd_scan`、`frida`、`kernelsu`、`magisk`、`suspicious_processes`、`tracer_pid` | 进程枚举 + `/proc/self/fd` 句柄扫描（“检测打开的可疑文件描述符”）+ `TracerPid`（Java 与 native 双读，`nativeCheckTracerPid`）+ `nativeScanProcForRoot` 跨 PID 核验 |
| `process_boundary_contracts`（`j2`） | `nativeProbeProcessBoundaryContracts(Selected)` | 进程边界一致性：UID/PID/PPID/命名空间/安全上下文多视图契约比对 |
| `process_lineage`（`m2`） | `lineage_data_dir`、`lineage_pid_namespace`、`lineage_root_pivot`、`lineage_uid_tuple`、`lineage_user_namespace` | `uid_map/gid_map`、`NSpid`、`/proc/self/ns/{pid,user}`；`lineage_root_pivot` 检测 `/proc/1/root` 视角的数据目录（容器 pivot） |
| `process_baseline`（基础模式） | 隔离进程基线 | 记录并比对隔离进程的 `/proc` 视图基线 |
| `parent_page_observers`（`a2`） | `nativeProbeParentPageObservers` | 父进程页观察：检测父进程注入/内存共享 |
| `residency_sidechannels` | `nativeProbeResidencySidechannels`、`nativeResidencyObservation` | 页驻留侧信道：对敏感页做重复访问/驻留统计，检测“被读时隐藏、不读时恢复”的 Root 隐藏方案 |
| `syscall_timing`（`T3`） | `nativeProbeSyscallTiming` | 关键 syscall 时延基线 |
| `clock_integrity`（`l`） | `nativeReadKernelClockNs`、`nativeReadClockSourceViews`、`nativeReadObservationClockSources` | 内核时钟源一致性（CLOCK_MONOTONIC/BOOTTIME/REALTIME 偏差），检测时间加速/冻结（云手机常见） |
| `kernel_observation_contracts` | `nativeProbeKernelObservationContracts(Selected)` | 内核观测契约：`/proc` 与 syscall 结果一致性 |
| `runtime_provenance_contracts`（`V2`） | `nativeReadRuntimeProvenanceContracts` | 调用来源归属：JNI 调用来源、Binder 调用方 UID |
| `debug_environment`（`O`） | `nativeProbeDebugEnvironment` | JDWP、ptrace、`/proc/self/status` 调试标志 |
| `application_identity_views`（`n`） | `nativeProbeApplicationIdentity` | 包名/UID/签名/sourceDir 多视图 |
| `sandbox_boundary`（`Y2`） | `application_sandbox_boundary` | `nativeProbeSandboxBoundary(Target)`：应用私有目录访问边界 |
| `package_visibility`（`Z1`） | `application_visibility_views` | 应用可见性视图 |
| `environment_path_views`（`f0`） | `nativeProbeEnvironmentPathViews`、`nativeProbeProcessAttribution`、`nativeProbeProcessOriginContracts`、`nativeProbeSourcedEnvironmentContracts` | 环境路径视图与进程来源 |
| `kernel_channel`（`n1`） | `kernel_jitcache_signature`、`kernel_mount_source`、`kernel_ns_timestamp`、`kernel_prctl_page` | `nativeProbeKernelChannel`：JIT 代码映射前 16 KB 的内核注入模块签名、内核挂载来源、命名空间时间戳、prctl 页观察 |
| `kernel_hardening` | 内核加固姿态（`CONFIG_*`、`kptr_restrict`、`dmesg_restrict`） | — |

---

## 4.11 网络端点与 Socket

### 4.11.1 `endpoints`（类 `Z`）

覆盖（3）：`frida_candidate_ports`、`frida_protocol`、`scene_port_pairs`。

- **端口枚举**：解析 `/proc/self/net/tcp`、`tcp6`、`udp`、`udp6`，找 LISTEN 状态的本地端口；
- **端点确认**：native `nativeSnapshotSelfSockets` 枚举自身 FD 并用 `getsockname`/`SO_ACCEPTCONN` 确认 TCP 端点；
- **协议探针**：对实际开放的候选端点发送**有界 D-Bus AUTH 请求**，观察返回（“仅对实际开放的候选端点发送有界D-Bus AUTH请求”、“返回有界D-Bus AUTH拒绝响应；兼容协议不等同Frida身份”）；
- **Scene 端口对**：`scene_port_pairs` 检测 Scene 类工具的调试端口对；
- **ADB 端口**：`adb_candidate_ports` 检测 5555/5556 等候选端口。

### 4.11.2 网络视图

- `network_route_views`（`S1`）：`nativeReadNetworkRouteViews` 读路由表，检测 VPN/代理/云手机虚拟网卡；
- `network_interface_views`（`R1`）：`nativeReadNetworkInterfaceViews`，接口名/MTU/MAC 异常（云手机常见 `eth0` 伪造、`wlan0` 缺失）。

---

## 4.12 应用、签名与安装来源

| 组（类） | 条目 | 方法 |
|---|---|---|
| `apps`（`q`） | `package_scan` | 枚举已安装包，结合 `sourced-package-*` 规则（17 条 + 11 条 fallback + 31 条关键字）识别 GameGuardian、MT 管理器、多开容器、注入框架 |
| `app_integrity`（`l`） | `app_apk_location`、`app_debuggable`、`app_install_source`、`app_signature_self` | APK 是否位于 `/data/app`、`/system/app`、`/vendor/app`、`/product/app`；`FLAG_DEBUGGABLE`；安装来源包名（侧载判定）；自身签名 SHA-256 与多签名者 |
| `apk_physical_layout`（`j`） | `apk_physical_layout`、`apk_metadata_missing` | ZIP 中央目录结构、entry 顺序、压缩方式、对齐、padding（与 `package_padding.bin` 呼应），检测重打包/二次签名 |
| `application_identity_views`（`n`） | 多视图身份 | 包名/UID/签名/sourceDir 交叉 |
| `package_visibility`（`Z1`） | `application_visibility_views` | 隐藏应用/双开检测 |
| `game_package_scan` | 可疑应用 | ACE 视角的包扫描 |

补充条目：
- `zw_adb_sh_scripts`（`/data/adb` 下 `.sh` 脚本残留）、`zw_blacklist_pkg_dirs`（`Android/data`、`obb`、`sandbox` 下的黑名单应用数据目录）、`zw_hidden_pkg_dirs`（数据目录存在但应用未安装 → 应用列表被隐藏）、`zw_scan_app_detection`（**零宽字符命名的隐藏应用列表**，核对其中包名是否命中三方工具/Root 黑名单）、`zw_kernel_driver_modules`（外挂内核驱动）；
- `system_xposed_module`：扫描系统预置 APK 的 `META-INF/xposed` 与 `assets/xposed_init` 清单；
- `thanox_runtime`：颂拓（Thanox）运行时特征；
- `vivo_property_consistency`：vivo 机型属性一致性（机型伪装）。

**规则资产细节**（第 6 章详述）：
- `sourced-package-rules-v1.json`：17 条具名规则，如 `GameGuardian`（`GGuardian603X-8012`），含 `manifest_sizes`、`required_tokens`（Base64）、`required_keys`（32 位哈希）；
- `sourced-package-access-rules-v1.json`：137 条 + 147 条 fallback；
- `sourced-package-keyword-rules-v1.json`：31 条（`Vaexp`、`AiYou`、`SKJ` 等），用 `required_keys` 哈希匹配。

---

## 4.13 GPU、渲染、输入与媒体

| 组（类） | 条目 | 方法 |
|---|---|---|
| `gpu_kernel_draw` | 内核绘制特征 | `nativeProbeGpuKernelDraw`、`nativeRealtimeGpuProbe`、`/proc/ged`（MTK GPU 调度节点） |
| `emulator.gpu_emulation` | GPU 模拟 | EGL/Vulkan 渲染器字符串、`nativeProbeEgl`、`nativeEnumerateVulkanDevices` |
| `native_environment`（`Q1`） | EGL/Vulkan 环境 | `nativeProbeEgl`、`nativeEnumerateVulkanDevices`、`nativeProbeLocalEnvironment` |
| `input_event_integrity`（`k1`） | `framework_context_integrity` | `nativeProbeInputEventViews`：输入事件来源/设备视图一致性，检测虚拟输入设备（`game_input_device_injection`） |
| `MediaProbeService` | MediaDrm/DRM | 独立进程探测 Widevine 安全级别与 ID |
| `realtime`（game.realtime） | Vivo/iQOO 实时服务 | `RealtimeServiceBridge`、`RealtimeVivoDenied/Malformed`、`nativeRealtimeLookupService`、`nativeRealtimeObserveCandidates`、`nativeRealtimeProbe`、`nativeRealtimeGedQuery` |
| `RENDER` 类别 | 渲染管线 | 与 EGL/Vulkan 探针配合，未见独立注册的 RENDER 检测组 |

---

## 4.14 系统服务与独立进程

| 服务 | 作用 |
|---|---|
| `SelinuxPolicyOracleService` | 独立进程提供 SELinux 策略查询（普通应用无权限时的“oracle”） |
| `SelinuxPolicyZygotePreload` | 在 zygote 预加载阶段准备策略查询环境 |
| `DuckSelinuxAuditService` / `DuckSelinuxTimingService` | Eltavine DuckDetector：策略审计 + 时延测量 |
| `IsolatedRuntimeBaselineService` | 隔离进程运行时基线（`process_baseline` 组） |
| `TeeModuleService` | TEE 模块探测（`tee_module`） |
| `SoterRuntimeService` | 腾讯 Soter 业务链（`soter_service`） |
| `ThanoxRuntimeService` | 颂拓（Thanox）运行时检测（`thanox_runtime` 组，`checkThanoxRuntime`） |
| `MediaProbeService` | MediaDrm/Widevine 探测 |
| `SelinuxContextValidityCarrierService` | DuckDetector 载体服务 |

这些服务共同支撑“**跨进程/跨域视图**”检测：主进程无法读取的数据（策略、TEE、DRM），由独立进程读取后回传，既绕开 SELinux 限制，又形成“多来源交叉”。

---

# 5. 原生层（libmapledetect.so）

## 5.1 结构与加载

- 4 个 ABI，arm64 版本 2,377,336 字节；`JNI_OnLoad` 中调用 `RegisterNatives`（库内字符串：“JNI_OnLoad: RegisterNatives failed for %d methods”），因此**符号表不可见**，只能通过 `NativeBridge` 的 120 个 `native` 声明反推。
- 120 个 JNI 方法中，Java 侧实际调用 98 个（附录 C）；其余 22 个为预留/条件调用（如 `nativeEnableTeeReflection`、`nativeReadPifProperties`）。
- `NativeBridge.isAvailable()` 以 `System.loadLibrary` 成功与否作为降级开关；失败时相关条目输出“Native库不可用，xxx结果未知”。

## 5.2 关键探针与证据

| 能力 | JNI | 库内证据串 |
|---|---|---|
| SELinux 状态页 | `nativeCheckSelinuxState`/`nativeProbeSelinuxStatusPageIsolated` | `/sys/fs/selinux/status`、`/sys/fs/selinux/class/process/index` |
| 策略加载 | `nativeCheckSelinuxPolicy` | `/sys/fs/selinux/load`、`/sys/fs/selinux/policy` |
| SIDTab | `nativeProbeSidtabConsistency(Isolated)` | `/sys/fs/selinux/ss/sidtab_hash_stats` |
| AVC | `nativeProbeAvcLookup(Isolated)` | `/sys/fs/selinux/avc/cache_stats` |
| Binder 路径 | `nativeProbeBinderIoctlParity` | `/dev/binder`、`adbd -> adbroot binder`、`system_server -> droidspacesd binder` |
| maps/注入 | `nativeScanMaps`、`nativeReadAnalysisMaps` | `/proc/self/task/`、`/memfd:/jit-cache`、`/memfd:jit-zygote-cache`、`/memfd:jit-cache (deleted)` |
| linker | `nativeCheckDlIteratePhdr`、`nativeFindSystemClass` | `dl_iterate_phdr` |
| 进程 | `nativeCheckTracerPid`、`nativeScanProcForRoot` | `/proc/thread-self/status`、`/proc/thread-self/attr/current` |
| GPU | `nativeProbeGpuKernelDraw`、`nativeRealtimeGedQuery` | `/proc/ged` |
| 内核 | `nativeCheckKernelModules`、`nativeCheckSuPaths`、`nativeCheckLdLibraryPath` | `/proc/kallsyms`、`/proc/modules` |
| 调试 | `nativeProbeHardwareBreakpoints` | `prctl`（`PR_SET_DUMPABLE` 等） |

## 5.3 实现特征

- **隔离（Isolated）变体**：大量 `*Isolated` 方法（`nativeProbeSidtabConsistencyIsolated`、`nativeProbeSupercallLatencyIsolated`、`nativeProbeAvcLookupIsolated`、`nativeProbeSelinux*Isolated`）在独立进程/独立线程中执行，避免被主进程的 Hook 影响，也避免污染时序。
- **Selected 变体**：`nativeProbeAceMiscSidechannelsSelected`、`nativeProbeProcessBoundaryContractsSelected`、`nativeProbeKernelObservationContractsSelected` 等按位图选择探测子项，平衡耗时。
- **契约化返回**：几乎所有 JNI 返回 `String`（JSON），由 Java 侧解析为条目与证据，便于统一结果模型。

# 6. 数据资产

| 资产 | 大小 | 内容与用途 |
|---|---|---|
| `environment-rules-v1.json` | 97,284 B | 云手机/模拟器规则：`sets` 2 组（8 + 10 个 vendor），`builtin` 8 类（identityProperties、cphProperties、cphPaths、enginePaths、engineProperties、phoneProperties、rockchipPaths、rockchipProperties）。规则形如 `{"name":"DuoDuoYun","displayName":"多多云","type":1,"features":[{"mode":"match_part","percent":7,"leaves":[{"type":3,"key":"A","value":"/system/lib64/libImgDealForDdy.so"}]}]}` |
| `sourced-package-rules-v1.json` | 13,967 B | 17 条具名规则 + 11 条 fallback；含 `manifest_sizes`、`required_tokens`（Base64）、`required_keys`（32 位哈希），用于识别 GameGuardian 等外挂/工具 |
| `sourced-package-access-rules-v1.json` | 60,307 B | 137 条访问规则 + 147 条 fallback（源自某规则表 offset 1004704，skipped index 108） |
| `sourced-package-access-fallback-v1.json` | 31,059 B | 147 条 fallback 规则单独成表 |
| `sourced-package-keyword-rules-v1.json` | 6,069 B | 31 条关键字规则（`Vaexp`、`AiYou`、`SKJ` 等），`required_keys` 哈希匹配 |
| `tiny-manager-signers.bin` | 91,360 B | 管理器/工具签名指纹库（二进制） |
| `root-path-configuration-v1.properties` | 104 B | Magisk 路径：`/data/data/com.topjohnwu.magisk`、`/data/data/com.topjohnwu.magisk2` |
| `package_padding.bin` | 640,454 B | APK 物理布局填充样本/对照数据（配合 `apk_physical_layout`） |
| `i18n/en-01..12.json` | 约 640 KB | 中英对照（12 个分片，每片 362 条左右；`en-12` 190 KB 为长文本） |
| `dexopt/baseline.prof`、`baseline.profm` | 4,680 / 612 B | Baseline Profile，优化启动 |

# 7. 加固与反分析

1. **代码混淆**：R8 全量混淆，类名短化（`J1.C2`、`I1.H0`），资源文件名短化（`res/BW.xml`）；但**中文字符串明文**保留（这是逆向的主要突破口）。
2. **JNI 隐藏符号**：`RegisterNatives` 动态注册，`nm`/`readelf` 看不到导出符号；`JNI_OnLoad` 失败仅降级不崩溃。
3. **自身完整性**：`self_binary`/`self_module_crc` 读取自身 `.so` 的 maps 段与磁盘 CRC 比对；`nativeProbeSelfGuardParity` 检查自身关键函数是否被 Hook。
4. **反调试**：`TracerPid`（Java + native 双读）、`Debug.isDebuggerConnected`、硬件断点（`nativeProbeHardwareBreakpoints`）、信号处理器完整性（`nativeCheckSignalHandlers`）、`prctl(PR_SET_DUMPABLE)` 状态。
5. **防御性 ZIP 解析**：`ApkZipLimit`、`InvalidApkZip`、`UnsupportedApkZip` 三个异常类，说明扫描外部 APK 时对 ZIP 大小/entry 数/压缩比设限，防止 zip bomb。
6. **进程隔离**：敏感探测放在独立 Service 进程，降低被目标进程 Hook 的概率。
7. **超时与降级**：每个条目独立超时（100 ms–30 s），失败输出“未评估/结果未知”而非崩溃，保证在受限环境（云手机、SELinux 严格模式）仍能出报告。

# 8. 3.0.0 → 3.1.1 版本差异

| 维度 | 3.0.0 | 3.1.1 | 说明 |
|---|---|---|---|
| 检测条目 | 325（主目录） | 325（主目录）+ 12 源码新增 | **主目录 ID 完全一致，名称全部保留**（325 个名称在 3.1 dex 字符串中逐字命中）；另发现 12 个未在 3.0 目录中的子条目 |
| 条目描述 | — | 17 项改写 | 集中在 `game_*`（ECA 实证口径），如 `game_anti_debug`、`game_capabilities`、`game_ld_library_path` |
| 注册表 | 242 条扁平记录（含包装器重复） | 105 条组级登记（82 完整 + 23 基础） | 结构收敛，增加基础模式 |
| 检测组 | — | 新增 `process_boundary_contracts`、`residency_sidechannels`、`parent_page_observers`、`runtime_provenance_contracts`、`kernel_observation_contracts`、`environment_profiles`、`application_identity_views`、`package_visibility`、`debug_environment`、`environment_path_views`、`ace_process_views`、`tee_module`、`keymint_authorization`、`root_acquisition_sidechannel`、`root_policy_leak`、`lsposed_mount_sidechannel`、`lsposed_runtime_invariants`、`cross_source`、`prop_context`、`app_integrity`、`clock_integrity`、`process_lineage`、`art_method_hook`、`kernel_hardening`、`self_binary`、`image_artifact`、`susfs_probe`、`kernel_channel`、`gpu_kernel_draw`、`avc_domain_leak`、`path_quorum`、`binder_ioctl_parity`、`environment_trace`、`environment_consistency`、`root_manager_discovery`、`root_manager_identity`、`thanox_runtime`、`mount_parity`、`process_baseline`、`tee_sidechannel` | 3.1 的核心增量：**契约/视图/侧信道** |
| 原生层 | — | 120 JNI（98 使用） | 新增 SIDTab、Binder ioctl、netlink、perf、supercall 时延、ACE 系列 |
| 资产 | 环境规则、签名表 | 新增 `sourced-package-*` 四表（137+147+31+17 条） | 应用/工具识别能力增强 |

# 9. 对抗与缓解建议（研究/合规视角）

> 以下仅用于安全研究、合规测试与产品加固评估。

1. **Root 隐藏**：单靠 Shamiko/Zygisk 隐藏不足，需同时处理：
   - supercall/syscall 时延（`root_ksu_syscall_timing`）；
   - 内核模块令牌（`nativeProbeKernelModuleTokens`）；
   - SELinux 域与策略类型（`selinux`、`selinux_integrity`）；
   - 挂载命名空间与路径三路探测（`mount`、`path_quorum`、`cross_source`）；
   - 页驻留/父进程页观察（`residency_sidechannels`、`parent_page_observers`）。
2. **TEE 模拟**：需覆盖证书链锚点、`MODULE_HASH`、`RootOfTrust` 四级状态、`KeyUsage/KeyPurpose`、授权边界测试（`keymint_authorization`）；仅伪造属性无法通过。
3. **Hook 框架**：需覆盖全线程栈、JNI 表来源、inline hook（prologue 字节）、信号处理器、动态代理（Application/ClassLoader/PackageManager）、`dl_iterate_phdr` 视图。
4. **云手机/模拟器**：需同时处理属性、挂载（`/proc/cpuinfo` 与 `soc0` 同源）、身份视图（UID/PID/namespace）、环境规则（`environment-rules-v1.json` 的 18 个 vendor 画像）与网络接口/路由视图。
5. **检测规避评估**：可用 `basic` 模式（23 组）与 `full` 模式（82 组）的差异，评估“低成本隐藏”能骗过哪一档。

# 10. 结论

MapleDetect 3.1.1 是目前公开可见的、覆盖最完整的 Android 环境检测 App 之一：

- **广度**：至少 337 个条目（325 主目录 + 12 源码新增）、82 个检测组、18 个类别，覆盖 Root、Hook、SELinux、挂载、属性、模拟器、云手机、TEE、ACE、GPU、输入、DRM。
- **深度**：从 Java 反射到 native JNI（120 个探针）再到内核接口（SIDTab、AVC、Binder、netlink、perf、supercall），并引入**时序/驻留/父进程页**等侧信道。
- **方法论**：3.1 的核心是“**同源多视图 + 契约一致性 + 侧信道**”，单点 Hook 很难全部覆盖；TEE 部分已具备“密码学证明 + 语义校验”能力，可识别 TEESimulator 类方案。
- **工程化**：独立进程 oracle、条目级超时、基础/完整双档位、资产化规则表，说明其面向“大规模设备兼容性”做了充分打磨。

对防守方（游戏/金融 App）而言，该产品的检测矩阵可作为**反作弊能力基线**参考；对研究方而言，其条目 ID 与证据串是理解 Android 环境检测技术谱系的极佳样本。

---

# 附录 A　检测注册表（82 个完整组 + 23 个基础组）

> 表内“本类条目”指该检测器类自身构造的检测条目；标 `—` 表示条目由其调用的子检测器/辅助类产出。

| 模式 | 组 ID | 中文名称 | 实现类 | 入口方法 | 本类条目 |
|---|---|---|---|---|---|
| 完整 | `root` | Root框架特征 | `C2` | `detectUltra` | 6：`apatch`, `kernelsu`, `magisk`, `privisolated_root_selinux`, `root_processes`, `root_properties` |
| 完整 | `enhanced` | 开发者选项与进程能力 | `p0` | `detect` | — |
| 完整 | `hook` | Hook框架与调用栈 | `d1` | `detect` | 7：`frida`, `magisk`, `saurik_maps_literal`, `substrate`, `xposed_lsposed`, `zygisk_riru`, `zygote_frame_dup` |
| 完整 | `lsposed` | LSPosed运行时特征 | `E1` | `detectDaily` | 6：`lsposed_all_thread_stack`, `lsposed_bridge_fields`, `lsposed_class_loading`, `lsposed_hook_callback`, `lsposed_runtime_artifacts`, `lsposed_stack_enhanced` |
| 完整 | `zygisk` | Zygisk注入环境 | `n4` | `detect` | 7：`magisk`, `zygisk_daemons`, `zygisk_enhanced_env`, `zygisk_maps_injection`, `zygisk_namespace`, `zygisk_threads`, `zygisk_tracer_pid` |
| 完整 | `selinux` | SELinux状态与策略 | `i3` | `detect` | 4：`selinux_context`, `selinux_policy`, `selinux_prev_domain`, `selinux_state` |
| 完整 | `selinux_integrity` | SELinux完整性侧信道 | `l3` | `detect` | 2：`selinux_chunqiu`, `selinux_integrity` |
| 完整 | `mount` | 挂载命名空间 | `K1` | `detect` | 3：`mount_namespace`, `overlay_debug`, `root_mounts` |
| 完整 | `emulator` | 模拟器特征 | `W` | `detectDaily` | 3：`emulator_cpu`, `emulator_properties`, `gpu_emulation` |
| 完整 | `property` | Bootloader与构建属性 | `s2` | `detect` | 4：`bootloader_state`, `build_integrity`, `debug_security`, `property_consistency` |
| 完整 | `property_cross` | 机型与补丁交叉验证 | `r2` | `detect` | 4：`prop_build_tags_cross`, `prop_fingerprint_cross`, `prop_multi_source`, `prop_security_patch_cross` |
| 完整 | `process` | 进程完整性 | `k2` | `detect` | 7：`apatch`, `fd_scan`, `frida`, `kernelsu`, `magisk`, `suspicious_processes`, `tracer_pid` |
| 完整 | `runtime_context` | Java运行时上下文 | `Q2` | `detect` | 8：`apatch`, `frida`, `java_debugger`, `kernel_security_context`, `kernelsu`, `magisk`, `runtime_cgroup_context`, `runtime_environment` |
| 完整 | `runtime_framework` | ClassLoader与动态代理 | `S2` | `detect` | 8：`frida`, `runtime_activity_manager_proxy`, `runtime_classloader_chain`, `runtime_dynamic_proxy`, `runtime_exception_handler`, `runtime_framework_maps`, `runtime_thread_stacks`, `runtime_vendor_framework` |
| 完整 | `runtime_injection` | Native注入映像归因 | `h1` | `detect` | — |
| 完整 | `endpoints` | 网络端点与Socket | `Z` | `detect` | 3：`frida_candidate_ports`, `frida_protocol`, `scene_port_pairs` |
| 完整 | `oem_context` | OEM与动态分区环境 | `U1` | `detect` | 2：`oem_partition_context`, `oem_rom_context` |
| 完整 | `apps` | 可疑应用特征 | `q` | `detectUltra` | 1：`package_scan` |
| 完整 | `attestation` | Key Attestation状态 | `F` | `detect` | 9：`attestation_aosp_root`, `attestation_available`, `attestation_patch_levels`, `attestation_revocation`, `attestation_root_of_trust`, `boot_hash_consistency`, `boot_properties`, `knox_warranty`, `strongbox_key_generation` |
| 完整 | `duck` | PIF残留与原生接口 | `c.v` | `—` | — |
| 完整 | `memory` | 内存映射与Inline Hook | `I1` | `detect` | — |
| 完整 | `signal` | 信号处理器完整性 | `q3` | `detect` | — |
| 完整 | `hardware_breakpoints` | 硬件断点 | `Y0` | `detect` | — |
| 完整 | `cloud_service` | 云手机环境特征 | `H` | `detect` | — |
| 完整 | `native_environment` | 原生模块与EGL环境 | `Q1` | `detect` | — |
| 完整 | `local_environment` | 本地运行环境 | `H1.Q0` | `—` | — |
| 完整 | `network_route_views` | 网络路由视图 | `S1` | `detect` | 1：`network_route_views` |
| 完整 | `parent_page_observers` | 进程执行视图侧信道 | `a2` | `detect` | — |
| 完整 | `runtime_provenance_contracts` | 调用来源归属 | `V2` | `detect` | — |
| 完整 | `residency_sidechannels` | 内存页驻留侧信道 | `H1.R0` | `—` | — |
| 完整 | `process_boundary_contracts` | 进程边界一致性 | `j2` | `detect` | — |
| 完整 | `sandbox_boundary` | 应用沙箱访问边界 | `Y2` | `detect` | 1：`application_sandbox_boundary` |
| 完整 | `kernel_observation_contracts` | 系统接口视图 | `H1.Q0` | `—` | — |
| 完整 | `root_path_suppliers` | Root路径供给特征 | `H1.Q0` | `—` | — |
| 完整 | `environment_profiles` | 环境画像比对 | `H1.Q0` | `—` | — |
| 完整 | `virtual_runtime_contracts` | 虚拟化与多开容器 | `l4` | `detect` | — |
| 完整 | `application_identity_views` | 应用身份多视图 | `n` | `detect` | — |
| 完整 | `package_visibility` | 应用可见性 | `Z1` | `detect` | 1：`application_visibility_views` |
| 完整 | `debug_environment` | 调试环境特征 | `O` | `detect` | 1：`debug_environment` |
| 完整 | `environment_path_views` | 环境路径视图 | `f0` | `detect` | — |
| 完整 | `ace_process_views` | PID、UID与GPU视图 | `h` | `detect` | 1：`process_visibility_anomaly` |
| 完整 | `ace_local` | Zygisk模块本地特征 | `b` | `detect` | 1：`runtime_zygisk_components` |
| 完整 | `ace_memory` | 内存页特征 | `H1.O0` | `—` | — |
| 完整 | `apk_physical_layout` | 安装包物理结构 | `j` | `detect` | — |
| 完整 | `ace_execution` | 执行链路时序 | `K` | `detect` | — |
| 完整 | `syscall_timing` | 系统调用时延侧信道 | `T3` | `detect` | — |
| 完整 | `ace_misc_sidechannels` | 辅助侧信道 | `e` | `detect` | — |
| 完整 | `input_event_integrity` | 输入事件视图 | `k1` | `detect` | 1：`framework_context_integrity` |
| 完整 | `network_interface_views` | 网络接口视图 | `R1` | `detect` | — |
| 完整 | `hidden_root_env` | 隐藏Root环境与工具路径 | `H1.Q0` | `—` | — |
| 完整 | `tee_anomaly` | TEE授权标签 | `Y3` | `detect` | 14：`tee_app_id_challenge`, `tee_boot_state_cross`, `tee_certificate_unavailable`, `tee_chain_consistency`, `tee_creation_time_semantics`, `tee_device_identifiers`, `tee_keyusage_purpose`, `tee_module_hash_semantics`, `tee_oversized_challenge`, `tee_placeholder_keymint` … |
| 完整 | `tee_module` | TEE模块特征 | `f4` | `detect` | 1：`tee_module` |
| 完整 | `soter_service` | Soter业务链 | `c.w` | `—` | — |
| 完整 | `keymint_authorization` | KeyMint授权与TEE伪装 | `A1` | `detect` | 1：`keymint_authorization` |
| 完整 | `key_attestation` | 引导锁与硬件锁定状态 | `w1` | `detect` | 14：`att_a01_boot_status`, `att_a02_device_locked`, `att_a03_patch_level`, `att_a04_boot_hash`, `att_a05_chain_verify`, `att_a06_revocation`, `att_a07_cert_metadata`, `att_a08_strongbox`, `att_a09_device_id`, `att_a10_challenge` … |
| 完整 | `root_acquisition_sidechannel` | Root获取侧信道 | `B2` | `detect` | 1：`root_ksu_syscall_timing` |
| 完整 | `root_policy_leak` | Root策略泄露 | `L2` | `detect` | — |
| 完整 | `lsposed_mount_sidechannel` | LSPosed挂载侧信道 | `G1` | `detect` | 1：`lsposed_dex2oat_mount` |
| 完整 | `lsposed_runtime_invariants` | Linker与ART桥接归属 | `H1` | `detect` | 1：`lsposed_bridge_ownership` |
| 完整 | `cross_source` | 多源属性交叉验证 | `N1` | `detect` | 3：`xsrc_buildprop_props`, `xsrc_path_probe`, `xsrc_proc_read` |
| 完整 | `prop_context` | 属性上下文 | `n2` | `detect` | 3：`prop_area_integrity`, `prop_context_emulator`, `prop_context_listing` |
| 完整 | `app_integrity` | 应用签名与安装来源 | `l` | `detect` | 4：`app_apk_location`, `app_debuggable`, `app_install_source`, `app_signature_self` |
| 完整 | `clock_integrity` | 内核时钟一致性 | `l` | `detect` | 4：`app_apk_location`, `app_debuggable`, `app_install_source`, `app_signature_self` |
| 完整 | `process_lineage` | 进程谱系与命名空间 | `m2` | `detect` | 5：`lineage_data_dir`, `lineage_pid_namespace`, `lineage_root_pivot`, `lineage_uid_tuple`, `lineage_user_namespace` |
| 完整 | `art_method_hook` | ART方法本地化 | `R0` | `—` | — |
| 完整 | `kernel_hardening` | 内核加固姿态 | `R0` | `—` | — |
| 完整 | `self_binary` | 自身二进制完整性 | `R0` | `—` | — |
| 完整 | `image_artifact` | 移植镜像产物 | `R0` | `—` | — |
| 完整 | `susfs_probe` | SUSFS内核钩子 | `R0` | `—` | — |
| 完整 | `kernel_channel` | 内核私有接口与隐藏挂载 | `H1.O0` | `—` | — |
| 完整 | `gpu_kernel_draw` | 内核绘制特征 | `R0` | `—` | — |
| 完整 | `avc_domain_leak` | SELinux域日志侧信道 | `R0` | `—` | — |
| 完整 | `path_quorum` | 多路径存在性核对 | `R0` | `—` | — |
| 完整 | `binder_ioctl_parity` | Binder调用路径 | `R0` | `—` | — |
| 完整 | `environment_trace` | 环境痕迹追踪 | `R0` | `—` | — |
| 完整 | `environment_consistency` | 环境一致性交叉 | `R0` | `—` | — |
| 完整 | `root_manager_discovery` | Root管理器发现 | `R0` | `—` | — |
| 完整 | `root_manager_identity` | Root管理器身份 | `H1.O0` | `—` | — |
| 完整 | `thanox_runtime` | Thanox运行时 | `R0` | `—` | — |
| 完整 | `mount_parity` | 挂载视图对照 | `R0` | `—` | — |
| 完整 | `process_baseline` | 隔离进程基线 | `R0` | `—` | — |
| 完整 | `tee_sidechannel` | TEE模拟侧信道 | `R0` | `—` | — |
| 基础 | `root` | Root框架特征 | `S0` | `—` | — |
| 基础 | `apps` | 可疑应用特征 | `S0` | `—` | — |
| 基础 | `enhanced` | 开发者选项与进程能力 | `S0` | `—` | — |
| 基础 | `mount_basic` | 挂载命名空间 | `S0` | `—` | — |
| 基础 | `selinux_basic` | SELinux状态与策略 | `S0` | `—` | — |
| 基础 | `property_basic` | Bootloader与构建属性 | `I1.E0` | `—` | — |
| 基础 | `device_property_cross` | 设备信息交叉验证 | `c.t` | `—` | — |
| 基础 | `process_basic` | 进程完整性 | `P0` | `—` | — |
| 基础 | `runtime_context` | Java运行时上下文 | `P0` | `—` | — |
| 基础 | `runtime_framework` | ClassLoader与动态代理 | `P0` | `—` | — |
| 基础 | `runtime_injection` | Native注入映像归因 | `P0` | `—` | — |
| 基础 | `endpoints_basic` | 网络端点与Socket | `P0` | `—` | — |
| 基础 | `oem_context` | OEM与动态分区环境 | `P0` | `—` | — |
| 基础 | `duck_basic` | PIF残留与原生接口 | `c.u` | `—` | — |
| 基础 | `attestation` | Key Attestation状态 | `P0` | `—` | — |
| 基础 | `tee_anomaly` | TEE授权标签 | `P0` | `—` | — |
| 基础 | `key_attestation` | 引导锁与硬件锁定状态 | `P0` | `—` | — |
| 基础 | `environment_trace` | 环境痕迹追踪 | `P0` | `—` | — |
| 基础 | `environment_consistency` | 环境一致性交叉 | `P0` | `—` | — |
| 基础 | `root_manager_discovery` | Root管理器发现 | `P0` | `—` | — |
| 基础 | `mount_parity` | 挂载视图对照 | `P0` | `—` | — |
| 基础 | `process_baseline` | 隔离进程基线 | `P0` | `—` | — |
| 基础 | `tee_sidechannel` | TEE模拟侧信道 | `P0` | `—` | — |

# 附录 B　325 项主目录检测条目全表

| # | 条目 ID | 名称 | 说明 | 实现类 |
|---|---|---|---|---|
| 1 | `kernel_prctl_page` | 内核私有接口探针 | 以私有选项触发 prctl，观察调用者内存页是否被内核换入 | `LJ1/n1;` |
| 2 | `kernelsu_traits` | 检测到KernelSU特征 | 通过侧信道等稳定手段判定KernelSU存在 | `LJ1/h2;` |
| 3 | `path_quorum_existence` | 设备取得Root权限/免解痕迹 | 多路确认KernelSU、LSPosed、TEE模拟与Root框架路径是否存在 | `LJ1/e2;` |
| 4 | `privisolated_root_selinux` | 检测到Root权限/Selinux修改 | 从特权隔离进程跨PID核验Root挂载视图与专用SELinux域 | — |
| 5 | `susfs_uid_hook` | 内核setresuid行为探针 | 子进程中发起setresuid，观察内核是按标准返回EPERM还是直接终止调用者(SUSFS类Hook特征) | `LJ1/P3;` |
| 6 | `zygisk_maps_injection` | Zygisk模块注入检测 | 扫描maps中/data/adb、libzygisk、zygisk_lsposed路径 | `LJ1/n4;` |
| 7 | `adb_candidate_ports` | ADB端点主动探测 | 主动连接IPv4/IPv6回环上的5037/5555端口 | `LJ1/c;` |
| 8 | `art_framework_method_native` | 框架方法本地化 | 反射检查常被Hook的框架方法是否被改写为native | `LJ1/s;` |
| 9 | `art_jni_table_source` | JNI函数表归属 | 核对JNI函数表与关键槽位是否仍由运行时库承载 | `LJ1/s;` |
| 10 | `art_method_native_self` | 自身方法本地化 | 反射检查本应用检测器方法是否被改写为native(方法级Hook的直接特征) | `LJ1/s;` |
| 11 | `dex_source_missing` | 检测到dex来源文件缺失 | 反射ClassLoader的dexElements，核对每个dex来源文件是否存在 | `LJ1/W1;` |
| 12 | `game_frida_files` | Frida文件检测 | 扫描ECA 11条Frida特征文件黑名单路径 | `LH1/C;` |
| 13 | `game_hook_libs_linker` | Hook库枚举检测 | dl_iterate_phdr范围检测已知Hook库(Dobby/ShadowHook/Pine等) | `LH1/G;` |
| 14 | `path_quorum_contradiction` | 路径证据互斥 | 同一路径在不同内核取证方式下结论矛盾，说明其中一条读取路径被拦截 | `LJ1/e2;` |
| 15 | `path_quorum_java_native` | Java与Native路径视图分歧 | 比较java.io.File与native多路仲裁对同一路径的结论(检测只Hook Java层的隐藏手法) | `LJ1/e2;` |
| 16 | `runtime_dynamic_proxy` | 动态代理类检测 | 对Application、ClassLoader与PackageManager三个关键对象核验是否被java.lang.reflect.Proxy代理 | `LJ1/S2;` |
| 17 | `runtime_thread_stacks` | 线程调用栈框架检测 | 扫描当前进程线程栈中的精确Hook类 | `LJ1/S2;` |
| 18 | `runtime_zygisk_components` | 检测到Zygisk模块特征 | 检查Zygisk加载组件与上一SELinux安全上下文中的注入特征 | `LJ1/b;` |
| 19 | `saurik_maps_literal` | Substrate映射字面量 | maps 中出现 Substrate 特征路径 | `LJ1/d1;` |
| 20 | `shadowhook` | ShadowHook检测 | 检测ShadowHook注入框架(ECA H1) | `LJ1/g3;` |
| 21 | `stacktrace_native_flag` | 栈回溯方法被替换 | Throwable.getStackTrace 在真机为 Java 方法；被框架替换后会变成 native | `LJ1/c1;` |
| 22 | `xposed_cache_attribution` | Xposed缓存定向归因 | 反射读取 Xposed 内部 hook 缓存，定位被篡改的具体字段 | `LJ1/c1;` |
| 23 | `xposed_jar_mapping` | Xposed桥接包已映射 | 进程内已映射 XposedBridge.jar（按 .jar 后缀过滤，避免 odex/vdex 同名误判） | `LJ1/c1;` |
| 24 | `xsrc_path_probe` | 路径存在性三路核对 | 同一敏感路径经java.io.File、Os.lstat、Os.access三条独立路径观测并比较结果 | `LJ1/N1;` |
| 25 | `zygote_frame_dup` | 启动栈帧重复 | 正常进程栈中 ZygoteInit 只出现一次；出现两次说明栈被注入框架拼接 | `LJ1/d1;` |
| 26 | `avc_domain_leak` | SELinux域日志侧信道 | 触发 procfs 跨域访问，从拒绝日志核对目标进程的SELinux域 | `LF1/l3;` |
| 27 | `hardening_selinux_interface` | SELinux接口姿态 | 核对/sys/fs/selinux/enforce与/proc/self/attr/current的可读性与内容自洽 | `LJ1/s1;` |
| 28 | `root_policy_leak` | 设备取得Root权限/免解 | 检查SELinux策略中的Root与Hook框架授权侧信道 | `LF1/l3;` |
| 29 | `selinux_context` | SELinux上下文检测 | 检测当前进程SELinux安全上下文 | `LJ1/i3;` |
| 30 | `selinux_prev_domain` | 上一次SELinux域检测 | 核对进程上一次SELinux域是否落在应用基线之外 | `LJ1/i3;` |
| 31 | `selinux_state` | SELinux状态检测 | 多源SELinux状态验证(enforce文件+Native+App Zygote状态页) | `LJ1/i3;` |
| 32 | `game_mount_ns` | Mount命名空间 | 核对进程挂载视图及文件系统类型 | `LH1/N0;` |
| 33 | `game_overlay_mounts` | Overlay挂载检测 | 检测系统分区上的overlay文件系统(隐藏root特征) | `LH1/N0;` |
| 34 | `kernel_mount_source` | 隐藏框架挂载源 | 核对挂载源、挂载点与挂载列表中的隐藏框架特征 | `LJ1/n1;` |
| 35 | `lsposed_dex2oat_mount` | LSPosed编译器挂载侧信道 | 检查ART编译器文件是否被独立替换挂载 | `LJ1/G1;` |
| 36 | `mount_namespace` | Mount命名空间 | 检测Mount命名空间隔离(与init共享=可疑) | — |
| 37 | `prop_context_emulator` | 模拟器属性上下文 | 记录/dev/__properties__下qemu/goldfish/ranchu属性上下文声明 | `LJ1/n2;` |
| 38 | `prop_context_listing` | 属性上下文目录枚举 | 枚举/dev/__properties__下的属性上下文并记录模拟器相关策略声明 | `LJ1/n2;` |
| 39 | `runtime_vendor_framework` | 检测到虚拟运行环境特征 | 检查实际可访问的虚拟环境框架类与专有系统服务 | `LJ1/S2;` |
| 40 | `attestation_aosp_root` | 密钥证明来源异常 | 核对证明链是否锚定到正式根，以及证明由硬件还是软件实现 | `LJ1/F;` |
| 41 | `attestation_revocation` | TEE证书无效 | 对照 Google 吊销名单核验 TEE 证明链中的设备证书是否已被吊销 | `LJ1/F;` |
| 42 | `build_property_divergence` | 检测到Java字段与属性不一致 | 比对Build静态字段与运行时属性区的同一机型键 | `LJ1/L3;` |
| 43 | `framework_context_integrity` | 检测到运行环境信息回读异常 | 核对输入设备、系统配置和当前页面的实际运行身份 | `LJ1/k1;` |
| 44 | `kernel_security_context` | 内核启动安全上下文 | 扫描明确的解锁、Root框架与安全降级启动参数 | `LJ1/Q2;` |
| 45 | `prop_area_integrity` | 属性区可读性核对 | 核对属性区serial/property_info可读性与属性读取是否自洽(检测属性区伪装) | `LJ1/n2;` |
| 46 | `property_consistency` | 属性一致性检查 | 验证关键设备标识属性完整性 | `LJ1/s2;` |
| 47 | `tee_app_id_challenge` | 无挑战APPLICATION_ID | 检测证书未忠实回显随机挑战却携带ATTESTATION_APPLICATION_ID(709) | `LJ1/Y3;` |
| 48 | `tee_chain_consistency` | Attestation链结构一致性 | 检测声明硬件级证明但证书链长异常短(伪造链特征) | `LJ1/Y3;` |
| 49 | `tee_creation_time_semantics` | TEE密钥创建时间 | 核验证明中的密钥创建时间与当前扫描时刻 | `LJ1/Y3;` |
| 50 | `tee_keyusage_purpose` | KeyUsage与KeyPurpose一致性 | 比对叶证书X.509 KeyUsage与授权列表KeyPurpose(标签1) | `LJ1/Y3;` |
| 51 | `tee_placeholder_keymint` | KeyMint占位层级不一致 | 检测attestation与KeyMint安全级别不一致(占位/伪硬件KeyMint特征) | `LJ1/Y3;` |
| 52 | `tee_sigalg_issuer` | 签名算法与签发钥一致性 | 比对叶证书签名算法与签发者公钥算法(EC/RSA)是否相符 | `LJ1/Y3;` |
| 53 | `tee_tag_expectation` | TEE授权标签对照 | 枚举teeEnforced授权标签，比对预期值并标记软件专属/未知OEM标签 | `LJ1/Y3;` |
| 54 | `tee_vendor_patch_cross` | Vendor补丁级别交叉验证 | 比对硬件证明Vendor补丁级别(718)与ro.vendor.build.security_patch | `LJ1/Y3;` |
| 55 | `third_party_accessibility` | 检测到侧载的第三方无障碍服务 | 枚举已安装无障碍服务并筛出非系统、非商店安装的包 | `LJ1/W3;` |
| 56 | `usb_adb_config_without_daemon` | 检测到ADB配置与守护进程不一致 | 交叉USB功能配置与init.svc.adbd服务状态 | `LJ1/W3;` |
| 57 | `vintf_nonstandard_hal` | 检测到VINTF清单含非标准HAL | 解析VINTF清单的HAL声明并匹配ROM/Root/Hook相关名称 | — |
| 58 | `xsrc_buildprop_props` | build.prop与属性区交叉验证 | 读取各分区build.prop文件并与运行时属性区比对跨分区语义稳定的构建姿态 | `LJ1/N1;` |
| 59 | `xsrc_fingerprint_decompose` | Fingerprint分量交叉验证 | 将ro.build.fingerprint拆解为8个分量并与各自独立属性逐一比对 | `LJ1/O1;` |
| 60 | `clock_boot_epoch` | 开机时刻一致性 | 比较/proc/stat btime与(当前墙钟-开机运行时长)推出的开机时刻 | `LH1/l;` |
| 61 | `clock_kernel_cross` | 内核时钟交叉验证 | 核对同一时间源的系统读数与内核读数，检测用户态时间源篡改 | `LH1/l;` |
| 62 | `clock_source_divergence` | 检测到时钟源推进异常（侧信道） | 比较系统时钟与内核原始单调时钟的推进比例，检测时间源篡改 | `LH1/l;` |
| 63 | `data_dir_redirect` | 检测到应用数据目录被重定向 | 比较数据目录绝对路径与规范路径是否被符号链接改写 | `LJ1/l1;` |
| 64 | `duplicate_core_threads` | 检测到核心线程重复 | 检查ART核心线程名是否在同一进程内重复出现 | `LJ1/i1;` |
| 65 | `frida_thread_names` | 检测到注入器线程名 | 枚举进程内原生线程名并匹配Frida/注入器专属线程 | `LJ1/i1;` |
| 66 | `game_ace_process_identity` | 检测到进程身份异常 | 检查进程启动身份与当前应用是否一致 | `LH1/i0;` |
| 67 | `hardening_aslr_personality` | ASLR个性标志 | 读取/proc/self/personality，检测进程是否被关闭地址随机化(ADDR_NO_RANDOMIZE) | `LJ1/s1;` |
| 68 | `hardening_kernel_config` | 内核配置暴露 | 检测/proc/config.gz是否可读(量产内核通常不暴露该接口) | `LJ1/s1;` |
| 69 | `hardening_signal_disposition` | 信号处置procfs视图 | 读取/proc/self/status的SigBlk/SigIgn/SigCgt掩码，检测反调试相关信号被异常屏蔽 | `LJ1/s1;` |
| 70 | `hardening_sysctl_posture` | 内核加固参数 | 读取randomize_va_space/kptr_restrict/dmesg_restrict/perf_event_paranoid加固参数 | `LJ1/s1;` |
| 71 | `lineage_data_dir` | 数据目录归属一致性 | 按运行时uid推算userId并核对dataDir与APK路径是否落在系统规定位置(检测虚拟化多开) | `LJ1/m2;` |
| 72 | `lineage_pid_namespace` | PID命名空间嵌套 | 读取/proc/self/status的NSpid字段数，判断进程是否位于嵌套PID命名空间 | `LJ1/m2;` |
| 73 | `lineage_uid_tuple` | 进程身份四元组 | 核对/proc/self/status的Uid/Gid四元组是否全等(Zygote派生进程的必然特征) | `LJ1/m2;` |
| 74 | `lineage_user_namespace` | 用户命名空间映射 | 读取/proc/self/uid_map与gid_map，判断进程是否位于非初始用户命名空间 | `LJ1/m2;` |
| 75 | `network_route_views` | 检测到网络路由视图异常（侧信道） | 核对网络路由与本机目标查路结果的稳定视图 | `LF1/l3;` |
| 76 | `process_boundary_path` | 检测到路径视图异常（侧信道） | 核对应用数据目录与系统链接请求的实际响应 | `LJ1/b2;` |
| 77 | `process_boundary_tracer` | 检测到调试关系异常 | 复核进程线程的实际调试附加关系 | `LJ1/b2;` |
| 78 | `process_name_cmdline_mismatch` | 检测到进程名与启动参数不一致 | 比对Application进程名与/proc/self/cmdline | `LJ1/W2;` |
| 79 | `seccomp_filter_absent` | 检测到Seccomp过滤器缺失 | 读取/proc/self/status判断系统调用过滤是否启用 | `LJ1/b3;` |
| 80 | `self_exe_host` | 宿主可执行文件 | 读取/proc/self/exe，核对承载进程的宿主是否为系统app_process | `LJ1/f3;` |
| 81 | `thread_creation_delay` | 检测到线程创建时延异常（侧信道） | 检查原生线程创建接口是否出现持续阻滞 | `LJ1/b2;` |
| 82 | `tracer_pid_attached` | 检测到进程被调试器附加 | 解析/proc/self/status的TracerPid判断是否被ptrace附加 | `LJ1/l1;` |
| 83 | `hidden_root_paths` | 外挂/Root工具路径清单 | 扫描stryker/AppRetention/luckys/HyperCeiler/mount_mask/resetprop等已知外挂痕迹 | — |
| 84 | `local_tmp_inode` | 临时目录inode检测 | 检测/data/local/tmp inode是否高于10000 | `LH1/Q0;` |
| 85 | `local_tmp_perms` | 临时目录权限检测 | 检测/data/local/tmp 权限是否被改离默认0771 | — |
| 86 | `path_quorum_devpts` | 终端环境痕迹检测 | 核对伪终端设备的属主与安全标签是否落在Root框架域 | `LJ1/e2;` |
| 87 | `rom_framework_artifacts` | 检测到第三方ROM系统组件 | 检查LineageOS等第三方ROM预置的framework与overlay产物 | — |
| 88 | `rom_overlay_install_hooks` | 检测到第三方ROM叠加层与安装钩子 | 检查addon.d、install-recovery.sh与系统分区overlay目录(目录仅作上下文) | — |
| 89 | `sdcard_boot_images` | 系统镜像残留检测 | 在应用可访问的共享存储范围内有界扫描boot镜像与根目录xml文件 | `LJ1/g3;` |
| 90 | `sdcard_sh_scripts` | 异常sh文件快速扫描 | 在应用可访问的共享存储范围内有界扫描.sh文件 | `LJ1/g3;` |
| 91 | `system_preinstalled_injection` | 检测到系统预置注入组件 | 枚举/system、/system_ext、/product 预置应用目录并匹配注入类组件名 | `LJ1/U3;` |
| 92 | `apk_metadata_missing` | 检测到安装记录与APK文件不符 | 核对每个已安装包sourceDir的APK是否存在且非空 | `LJ1/W3;` |
| 93 | `app_apk_location` | APK安装路径核对 | 核对自身APK是否位于系统规定的安装目录(检测异常加载/虚拟化运行) | `LJ1/l;` |
| 94 | `app_debuggable` | 应用可调试标志 | 检查本应用是否被打上可调试标志(重打包/注入常见特征) | `LJ1/l;` |
| 95 | `app_install_source` | 应用安装来源 | 读取本应用的安装来源包名，识别侧载/非商店安装 | `LJ1/l;` |
| 96 | `application_visibility_views` | 检测到应用可见性异常 | 核对同一用户下应用查询、实际UID与安装启动状态的一致性 | `LJ1/Z1;` |
| 97 | `game_package_scan` | 检测到可疑应用 | 枚举当前用户可见安装包并匹配精确风险包族 | `LH1/f0;` |
| 98 | `package_scan` | 检测到可疑应用 | 按风险名单核对已安装应用，展开查看命中明细 | `LJ1/q;` |
| 99 | `package_signature_mismatch` | 检测到签名不符的应用 | 已安装包签名与已知签名库不一致，可能是同名重打包 | `LJ1/Y1;` |
| 100 | `package_uid_channel_mismatch` | 检测到应用列表通道不一致 | 比对PackageManager与pm子进程对同一uid的包清单 | `LJ1/l1;` |
| 101 | `root_manager_derived_action` | 管理器派生入口探测 | 按应用自身声明的管理入口与链接方案探测，不依赖包名名单 | `LJ1/G2;` |
| 102 | `root_manager_identity` | 检测到Root管理器 | 识别Root管理器及改名后的管理器身份，不代表Root权限已启用 | `LF1/l3;` |
| 103 | `sourced_package_install_view` | 检测到应用安装视图异常（侧信道） | 检查应用私有目录与安装信息是否一致 | `Lcom/maple/detect/core/g7;` |
| 104 | `access_probe` | 路径存在性直调校验 | 同一路径用 File.exists 与 Os.access 各判一次；不一致说明文件 API 被干预 | `LJ1/P0;` |
| 105 | `anon_exec_mapping_named` | 检测到注入器命名的匿名可执行段 | 在maps中查找带注入器命名的匿名可执行映射 | `LJ1/W2;` |
| 106 | `deleted_code_handle` | 检测到已删除注入代码文件句柄 | 检查已删除代码句柄与注入命名、Root路径或跨应用可执行映射的关联 | — |
| 107 | `external_exec_mapping` | 检测到外部目录可执行映射 | 查找从/data/local/tmp或/sdcard加载的可执行段 | `LJ1/i1;` |
| 108 | `external_library_source` | 检测到库文件来自非预期目录 | 查找从应用库目录与系统库目录之外映射的可执行so | `LJ1/i1;` |
| 109 | `foreign_app_exec_mapping` | 检测到其他应用目录的可执行映射 | 查找从其他应用数据目录映射的可执行段 | `LJ1/W2;` |
| 110 | `graphics_call_provenance` | 检测到图形调用来源异常 | 检查实际图形接口调用链中的模块来源 | `LJ1/b2;` |
| 111 | `kernel_jitcache_signature` | JIT缓存注入签名 | 在本进程 JIT 缓存映射的前 16 KB 内核对注入模块入口签名 | `LJ1/n1;` |
| 112 | `maps_exec_unbacked` | 非文件支撑可执行映射 | 统计可执行且无文件路径的映射，排除vdso与ART JIT代码缓存基线 | `LJ1/P0;` |
| 113 | `maps_shadow_read` | 映射读取双通道校验 | 对 /proc/self/maps 做进程内与子进程两次独立读取，稳定映射指纹不一致说明读取被干预 | — |
| 114 | `memfd` | 检测到异常匿名内存注入 | 叠加可执行+匿名+非ART/JIT三条件检测memfd注入 | `LJ1/P0;` |
| 115 | `memfd_injector_name` | 检测到注入器命名的memfd | 在maps中查找名称含注入器特征的memfd映射 | `LJ1/W3;` |
| 116 | `self_apk_mapping` | 自身APK映射一致性 | 核对maps中映射的本应用APK路径与sourceDir+分包集合是否一致 | `LJ1/f3;` |
| 117 | `self_module_crc` | 自身模块完整性校验 | 比对libmapledetect.so已映射可执行代码页与磁盘同路径文件的长度与CRC32，并核对ELF节表 | `LJ1/f3;` |
| 118 | `self_native_lib_origin` | 自身native库来源 | 核对libmapledetect.so的映射路径是否位于本应用的native库目录 | `LJ1/f3;` |
| 119 | `cpu_features_cv` | CPU特性校验 | ARM扩展特性分析 | `LH1/X;` |
| 120 | `cpu_gpu_cross_cv` | CPU+GPU交叉验证 | CPU厂商与GPU厂商的硬件兼容性 | `Lcom/maple/detect/core/c9;` |
| 121 | `cpu_identity_cv` | 芯片身份识别 |  | — |
| 122 | `cpu_topology_cv` | CPU拓扑 | 核心数与频率分布 | `LH1/X;` |
| 123 | `game_build_cross` | Build属性交叉 | 设备Build完整属性验证 | `LH1/S0;` |
| 124 | `game_fp_segments` | Fingerprint 分段分析 | fingerprint不可用 | `LH1/S0;` |
| 125 | `game_mem_info` | 内存总量检测 | MemTotal/MemAvailable机型指纹(ECA C1-C2实证) | `LH1/S0;` |
| 126 | `game_storage_info` | 存储空间检测 | TotalMem/FreeSpace设备画像(ECA C3实证) | `LH1/S0;` |
| 127 | `hardware_validation_cv` | 硬件交叉验证报告 |  | — |
| 128 | `driver_verify_cv` | GPU Driver验证 | GPU驱动栈一致性 | `Lcom/maple/detect/core/c9;` |
| 129 | `gpu_identity_cv` | GPU识别 |  | — |
| 130 | `gpu_sysfs_cross_cv` | GPU sysfs交叉验证 | sysfs/设备节点与maps驱动交叉验证 | `Lcom/maple/detect/core/c9;` |
| 131 | `vulkan_cv` | Vulkan物理GPU直枚举 | 调用vkEnumeratePhysicalDevices/vkGetPhysicalDeviceProperties并与其他GPU来源交叉验证 | `Lcom/maple/detect/core/c9;` |
| 132 | `gpu_kernel_draw` | 检测到可疑内核绘制 | 只读核对KGSL绘制提交与Root执行域进程的GPU活动，识别内核级绘制覆盖层 | `LF1/l3;` |
| 133 | `game_input_device_injection` | 虚拟输入设备检测 | 按虚拟输入定义路径、触摸注入符号、输入设备属性与外设枚举四路证据核验虚拟输入 | `LH1/S0;` |
| 134 | `virtual_input_devices` | 检测到虚拟输入设备 | 枚举输入设备并匹配模拟器/虚拟输入设备的名称特征 | `LJ1/l1;` |
| 135 | `game_ace_fd_exec` | 检测到注入文件与执行映射关联 | 核对文件句柄与内存执行映射中的注入证据 | `LH1/i0;` |
| 136 | `ace_houdini_translation` | 应用兼容转译环境 | 交叉检查兼容层文件、系统配置与当前进程映射 | `LH1/P0;` |
| 137 | `ace_misc_memory_access` | 检测到进程内存异常访问 | 观察进程内存访问与内存页驻留变化 | `Lcom/maple/detect/core/A;` |
| 138 | `apatch` | APatch检测 | 多源APatch/KernelPatch证据确认 | `LH1/e0;` |
| 139 | `apk_physical_layout` | 检测到安装包结构异常 | 检查本应用安装包的文件区域与目录引用是否存在结构冲突 | `LF1/l3;` |
| 140 | `app_signature_self` | 应用签名自校验 | 读取本应用签名证书SHA-256指纹供与官方指纹核对(检测重打包) | `LJ1/l;` |
| 141 | `application_sandbox_boundary` | 检测到应用沙箱访问边界异常 | 检查独立应用私有目录的实际访问隔离 | `LJ1/Y2;` |
| 142 | `art_bootclass_loader_owner` | 引导类加载归属 | 核对android./java.前缀的核心类是否仍由引导类加载器加载(检测核心类被影子化) | `LJ1/s;` |
| 143 | `att_a01_boot_status` | 引导锁状态分级 | 解析RootOfTrust(704)并按A-01口径给出0/1/2/3四级引导锁状态，非3级即异常 | `LJ1/w1;` |
| 144 | `att_a02_device_locked` | 硬件锁定状态 | 读取RootOfTrust第2元素deviceLocked，区分字段缺失与false | `LJ1/w1;` |
| 145 | `att_a03_patch_level` | 系统版本与补丁级别 | 读取证明中的osVersion与OS补丁级别，并与本机运行时交叉比对；Vendor/Boot补丁只上报原值 | `LJ1/w1;` |
| 146 | `att_a04_boot_hash` | Verified Boot哈希 | 读取RootOfTrust第4元素verifiedBootHash并识别全0/全A占位值 | `LJ1/w1;` |
| 147 | `att_a05_chain_verify` | 证书链逐级验签 | 从链尾向链首逐张用上级公钥验签，单独核验有效期，并比对链顶是否被重签 | `LJ1/w1;` |
| 148 | `att_a06_revocation` | 证书吊销名单 | 用链上每张证书的序列号比对随包与在线吊销名单(反keybox) | `LJ1/w1;` |
| 149 | `att_a07_cert_metadata` | 证书链元数据 | 逐张输出Serial/Issuer/Subject/NotAfter/SigAlg，并判定叶证书是否被当作终端实体使用 | `LJ1/w1;` |
| 150 | `att_a08_strongbox` | StrongBox硬件级证明 | 声明支持StrongBox时实测申请一次StrongBox后端密钥，并核验证明安全级别 | `LJ1/w1;` |
| 151 | `att_a09_device_id` | ID证明能力 | 声明ID证明能力时实测一次带设备属性的证明密钥，仅记录能力矛盾 | — |
| 152 | `att_a10_challenge` | 随机挑战回填 | 用32字节随机挑战生成密钥，回读扩展第4元素比对是否被忠实回填 | `LJ1/w1;` |
| 153 | `attestation_anchor_missing` | 证明链未锚定正式根 | 链签名有效且声明TEE级安全，但无法锚定到内置正式根 | `LJ1/w1;` |
| 154 | `attestation_available` | Android Key Attestation可用性 | 生成一次性EC密钥并读取Android Attestation扩展 | — |
| 155 | `attestation_device_props_mismatch` | 证明设备属性与系统不符 | TEE证明中声明的品牌/设备/产品/厂商与本机运行时取值（含厂商/分区别名）不一致 | `LJ1/w1;` |
| 156 | `attestation_patch_levels` | Attested安全补丁级别 | 读取硬件证明的OS、Vendor与Boot补丁级别并与运行时交叉验证 | `LJ1/F;` |
| 157 | `attestation_root_of_trust` | TEE验证状态异常 | 读取硬件强制授权列表中的deviceLocked与verifiedBootState | `LJ1/F;` |
| 158 | `attestation_strongbox_unavailable` | 声明StrongBox但生成失败 | 声明StrongBox能力时只读核对，不生成密钥 | `LJ1/w1;` |
| 159 | `avb_partition_props` | 检测到分区验证属性异常 | 按分区校验AVB verified/root_digest/hash_alg自洽性 | — |
| 160 | `binder_ioctl_parity` | Binder调用路径一致性 | 比较当前进程经libc与直接系统调用读取Binder协议版本的结果 | `LF1/l3;` |
| 161 | `boot_hash_consistency` | Boot哈希一致性 | 比较硬件RootOfTrust Boot Hash与运行时vbmeta digest | `LJ1/F;` |
| 162 | `boot_properties` | Bootloader属性扫描 | 按属性语义检查当前锁定、Verified Boot与dm-verity状态 | `LJ1/F;` |
| 163 | `bootloader_state` | Bootloader状态检测 | 多源验证Bootloader锁定状态(属性+Native+cmdline) | `LJ1/s2;` |
| 164 | `build_integrity` | 构建完整性检测 | 检测ROM构建类型(正式/测试/工程) | `LJ1/s2;` |
| 165 | `cloud_service` | 云运行服务验证 | 核验本机云运行服务的实际响应 | `LF1/l3;` |
| 166 | `cpu_frequency_cv` | CPU频率校验 | 频率真实性验证 (current > max = 异常) | `Lcom/maple/detect/core/c9;` |
| 167 | `debug_environment` | 检测到调试环境特征 | 检查调试线程、暂停状态和调试服务文件 | `LF1/l3;` |
| 168 | `debug_security` | 安全模式检测 | 检测调试/ADB Root状态 | `LJ1/s2;` |
| 169 | `drm_level` | Widevine与TEE交叉验证 | 交叉核对Widevine安全级别与受信Android Key Attestation硬件级别 | — |
| 170 | `drm_unique_id` | Widevine设备ID读取 | 读取deviceUniqueId，并以独立Key Attestation说明设备环境；两类证据不作密码学绑定 | — |
| 171 | `emulator_cpu` | CPU模拟器特征 | 检测CPU信息中的模拟器特征(goldfish/ranchu/vbox) | `LJ1/W;` |
| 172 | `emulator_paths` | 模拟器路径检测 |  | — |
| 173 | `emulator_properties` | 模拟器属性检测 | 检测系统属性+cmdline中的模拟器特征 | `LJ1/W;` |
| 174 | `endpoint_source_coverage` | 当前网络命名空间表覆盖 | 报告当前network namespace的/proc表可见性，不代表设备全局Socket覆盖 | — |
| 175 | `fd_scan` | FD扫描 | 检测打开的可疑文件描述符 | `LJ1/k2;` |
| 176 | `fingerprint_component_consistency` | Fingerprint分量一致性检测 | 拆解ro.build.fingerprint各分量并与独立属性逐一比对 | `LF1/l3;` |
| 177 | `frida` | Frida检测 | 检测Frida动态插桩(路径+端口+maps+进程) | `LF1/l3;` |
| 178 | `frida_candidate_ports` | 检测到调试端口特征 | 核对本机调试端口状态与回环连接响应 | `LJ1/Z;` |
| 179 | `frida_protocol` | Frida兼容协议探针 | 仅对实际开放的候选端点发送有界D-Bus AUTH请求 | `LJ1/Z;` |
| 180 | `game_accessibility` | 无障碍服务检测 | 检测自动化/脚本工具无障碍服务(ECA Luna实证) | `LH1/S0;` |
| 181 | `game_ace_inline_opcode` | 检测到原生函数入口修改 | 校验关键原生函数归属与入口跨模块跳转 | `LH1/i0;` |
| 182 | `game_ace_thread_comm` | 检测到注入器线程特征 | 检查当前进程线程名称是否包含明确的注入工具特征 | `LH1/i0;` |
| 183 | `game_adb_debugging` | ADB调试检测 | 检查USB调试+ADB over WiFi状态 | `LH1/S0;` |
| 184 | `game_anti_debug` | 反调试/信号检测 | 检查TracerPid+调试注入库(ECA S1-S8实证) | `LH1/C;` |
| 185 | `game_bind_mounts` | Bind Mount专项检测 | 检测系统分区及CPU/SoC身份文件的独立覆盖挂载 | `LH1/e0;` |
| 186 | `game_cacerts` | Cacerts挂载检测 | 检测cacerts重复挂载(证书劫持特征)(Launch方法) | `LH1/N0;` |
| 187 | `game_capabilities` | Linux能力检测 | CapEff/CapPrm提升检测(ECA等级实证§8.1) | `LH1/w;` |
| 188 | `game_classloader_chain` | ClassLoader链检测 | 遍历ClassLoader parent链搜索Hook注入 | — |
| 189 | `game_developer_options` | 开发者选项检测 | 检查开发者选项开关状态 | `LH1/S0;` |
| 190 | `game_egl_draw_hook` | EGL绘制层注入检测 | 解析libEGL的eglSwapBuffers/eglGetCurrentContext归属模块与入口序言，识别绘制层注入 | `LH1/F;` |
| 191 | `game_env_markers` | 环境变量标记 | 检测MAGISK_INJ_/LD_PRELOAD等Root环境标记 | `LH1/K;` |
| 192 | `game_fd_scan` | 文件描述符扫描 | 检测指向magisk/zygisk的打开文件描述符 | `LH1/K;` |
| 193 | `game_frida_processes` | Frida进程检测 | ps扫描frida-server/gadget/helper进程 | `LH1/N0;` |
| 194 | `game_high_risk_correlation` | 高危三源组合校验 | 要求云机特征、TEE证明失败与挂钩点篡改三类独立证据同时成立 | `LH1/V0;` |
| 195 | `game_injected_libs` | 注入库检测(maps) | basename+路径过滤检测恶意库注入 | `LH1/K;` |
| 196 | `game_inmemory_dex` | InMemoryDEX检测 | 核对实际应用ClassLoader链中的内存DEX载入器 | — |
| 197 | `game_ld_library_path` | 动态库路径检测 | LD_LIBRARY_PATH/LD_PRELOAD篡改(ECA实证J1-J3) | `LH1/G;` |
| 198 | `game_linker_symbols` | Linker符号检测 | dl_iterate_phdr/loader_shared_globals(ECA实证J4-J5) | — |
| 199 | `game_magisk_env` | Magisk环境残留 | 检查/proc/self/environ中MAGISK_INJ_/MAGISKTMP(ECA实证) | — |
| 200 | `game_maps_ashmem` | ASHMEM异常检测 | 检测非Dalvik ASHMEM内存段 | `LH1/I;` |
| 201 | `game_maps_deleted` | Deleted映射检测 | 检测已删除但仍执行的(deleted)映射(ECA a_v行197) | `LH1/I;` |
| 202 | `game_maps_jit_anomaly` | JIT段异常检测 | 检测非标准JIT内存段(ECA a_v行201-204) | `LH1/I;` |
| 203 | `game_maps_memfd` | 检测到异常匿名内存注入 | 排除精确ART JIT名称后检测未知可执行deleted memfd | `LH1/I;` |
| 204 | `game_maps_rwx` | Maps RWX段检测 | 扫描maps中可读写执行段(ECA核心反注入实证) | `LH1/I;` |
| 205 | `game_mt_activity` | MT管理器Activity检测 | 验证MT管理器应用入口组件 | `LH1/T0;` |
| 206 | `game_native_bridge` | Native Bridge检测 | 检测ro.dalvik.vm.native.bridge(libriru注入标识) | `LH1/S0;` |
| 207 | `game_native_bridge_linker` | Native Bridge检测 | ro.dalvik.vm.native.bridge注入(Zygisk/Riru) | `LH1/G;` |
| 208 | `game_oem_unlock` | OEM解锁检测 | 检测sys.oem_unlock_allowed OEM解锁状态 | `LH1/S0;` |
| 209 | `game_parasite_lsposed` | LSPosed Parasite模式 | 检测非Magisk的LSPosed寄生模式(/data/system/lspd/) | `LH1/N0;` |
| 210 | `game_rw_system` | 系统分区RW检测 | 检测系统分区是否被以读写模式挂载 | `LH1/N0;` |
| 211 | `game_seccomp` | Seccomp状态检测 | 检查seccomp沙箱是否被禁用 | `LH1/w;` |
| 212 | `game_selinux_anomaly` | SELinux上下文异常 | 检测attr/prev/sockcreate中的Zygisk注射标记 | `LH1/K;` |
| 213 | `game_shadowhook_dobby` | ShadowHook/Dobby检测 | maps扫描ShadowHook/Dobby内联钩子框架(ECA实证) | `LH1/C;` |
| 214 | `game_signal_handler_integrity` | 游戏信号处理器完整性 | 检查当前游戏式进程环境的异常信号Hook与注入处理器 | `LH1/A0;` |
| 215 | `game_smaps_dirty` | SMAPS页面异常 | 检测系统库代码段Private_Dirty(Zygisk unhook特征) | `LH1/K;` |
| 216 | `game_stack_probe` | Stack Trace检测 | 抛出异常扫描调用栈中的Hook框架 | `LH1/F;` |
| 217 | `game_unlock_free_artifacts` | KernelSU越狱持久化工件 | 以openat四态检查ksud、策略、功能配置与metamodule精确路径 | — |
| 218 | `game_unlock_free_device` | 检测到KernelSU特征 | 验证KernelSU Late-load模式，并关联Root证据与锁定Verified Boot状态 | `LH1/V0;` |
| 219 | `game_unlock_free_kernel_module` | KernelSU活动LKM | 精确检查活动模块名与KernelSU sysfs对象，不使用宽泛ksu子串 | — |
| 220 | `game_unlock_free_kernel_policy` | KernelSU内核与SELinux标记 | 有界检查当前官方Late-load全局符号与ksu_file策略类型 | — |
| 221 | `game_unlock_free_magica_process` | Magica瞬时进程 | 有界扫描可见ksud/libksud.so的late-load --magica/--post-magica命令 | — |
| 222 | `game_unlock_free_magica_transaction` | Magica启动事务窗口 | 关联官方临时ADB属性组合与回环5555端点，不以单个调试属性定性 | — |
| 223 | `game_unlock_free_manager_capability` | KernelSU越狱能力组件 | 检查官方默认包中的Magica组件、libksud与内嵌KMI LKM资源 | — |
| 224 | `game_unlock_free_mounts` | KernelSU Metamodule挂载 | 按官方约定精确匹配mountinfo的source=KSU，并比较自身与init视图 | — |
| 225 | `game_xposed_class` | Xposed Class加载检测 | 核对已加载框架类与Hook属性 | `LH1/F;` |
| 226 | `game_zygisk_env` | Zygisk环境检测 | 检查Zygisk环境变量与系统属性(ECA+AnyCheck实证) | `LH1/S0;` |
| 227 | `game_zygisk_module_injection` | Zygisk模块注入(maps) | 检测/data/adb/modules/*/zygisk/*注入 | `LH1/K;` |
| 228 | `game_zygisk_prev_selinux` | Zygisk SELinux上下文 | 检查/proc/self/attr/prev中Zygisk注入痕迹(AnyCheck实证) | `LH1/S0;` |
| 229 | `game_zygisk_processes` | Zygisk进程检测 | ps扫描zygiskd/zn-daemon/zygisk_gadget进程 | `LH1/S0;` |
| 230 | `gpu_emulation` | GPU模拟检测 | 检测GPU虚拟化/模拟特征(Duck EGL probe参考) | `LJ1/W;` |
| 231 | `hardware_breakpoints` | 检测到硬件断点 | 检查本应用线程中已启用的硬件执行断点与访问观察点 | `LF1/l3;` |
| 232 | `image_artifact_paths` | 移植镜像产物检测 | 按x86产物/native-bridge双库/power_supply/boot残留/Intel固件/本地化键位六族核验镜像是否被移植 | — |
| 233 | `inline_hooks` | Inline Hook检测 | 检测函数内联Hook/代码篡改(Native探针，≥2符号命中才升级) | `LJ1/P0;` |
| 234 | `input_event_integrity` | 检测到输入事件视图异常 | 检查本应用收到的按键和触摸事件是否一致 | `LF1/l3;` |
| 235 | `java_debugger` | Java调试器状态 | 通过Android Runtime API检查当前进程调试状态 | `LJ1/Q2;` |
| 236 | `kernel_ns_timestamp` | 检测到命名空间创建时间异常（侧信道） | 比对挂载与网络命名空间的建立时间 | `LJ1/n1;` |
| 237 | `kernel_observation_interface_views` | 检测到系统接口视图异常 | 对照系统事件接口与内核接口的实际响应 | `LJ1/g3;` |
| 238 | `kernel_path_metadata_views` | 检测到路径元数据视图异常（侧信道） | 核对同一文件对象在系统接口与内核接口中的元数据 | `LJ1/g3;` |
| 239 | `kernel_root_version_props` | 检测到内核级Root框架属性 | 读取KernelSU/APatch/KPatch内核态版本属性 | — |
| 240 | `kernelsu` | KernelSU检测 | 多源KernelSU证据确认(ECA G2-G3) | `LJ1/C2;` |
| 241 | `keymint_authorization` | 检测到TEE伪装 | 核验 KeyMint 是否按密钥声明拒绝未授权的加密/签名用法 | `LF1/l3;` |
| 242 | `knox_warranty` | Knox Warranty检测 | 检测Samsung Knox历史e-fuse状态 | `LJ1/F;` |
| 243 | `lineage_root_pivot` | 根目录与进程文件视图 | 核对进程根目录及同一文件的访问视图，检测根目录重定向与对象身份异常 | `LJ1/m2;` |
| 244 | `lsposed_all_thread_stack` | 全场线程栈扫描 | 扫描所有线程的调用栈中Hook框架痕迹 | `LJ1/E1;` |
| 245 | `lsposed_bridge_fields` | XposedBridge字段检测 | 反射检测XposedBridge.disableHooks/callbacks/version | `LJ1/E1;` |
| 246 | `lsposed_bridge_ownership` | ART桥接归属 | 核验运行时Hook桥接类及其ClassLoader归属 | — |
| 247 | `lsposed_class_loading` | LSPosed Class加载检测 | 尝试Class.forName加载Xposed/LSPosed已知类 | `LJ1/E1;` |
| 248 | `lsposed_data_dirs` | LSPosed数据目录 | 扫描LSPosed config/module/manager数据目录 | `LH1/S0;` |
| 249 | `lsposed_hook_callback` | Hook回调检测 | 检查UncaughtExceptionHandler是否被Hook框架设置 | `LJ1/E1;` |
| 250 | `lsposed_linker_bridge` | Linker桥接符号 | 核验动态链接器中的Hook桥接符号 | — |
| 251 | `lsposed_runtime_artifacts` | LSPosed运行时残留 | 扫描当前进程FD中的LSPosed运行时痕迹 | `LJ1/E1;` |
| 252 | `lsposed_stack_enhanced` | Stack Trace增强检测 | 抛异常扫描调用栈中所有Hook框架 | `LJ1/E1;` |
| 253 | `magisk` | Magisk检测 | 多源Magisk证据确认(路径+属性+进程+Shell) | `LJ1/C2;` |
| 254 | `magisk_init_service` | 检测到Magisk服务注册 | 读取init.svc.magisk服务状态与ro.magisk.hide对抗开关 | `LJ1/x2;` |
| 255 | `native_egl_environment` | 检测到EGL环境异常 | 检查图形接口及图形追踪接口的代码来源 | `LJ1/g3;` |
| 256 | `network_interface_views` | 检测到网络接口视图异常 | 核对同一网络接口在不同读取通道中的名称视图 | `LF1/l3;` |
| 257 | `oem_partition_context` | 动态分区环境 | 识别OEM Overlay/APEX/EROFS/dm动态分区基线 | `LJ1/U1;` |
| 258 | `oem_rom_context` | OEM运行环境 | 识别Oplus/一加/小米ROM上下文以校准挂载判断 | `LJ1/U1;` |
| 259 | `oplus_property_consistency` | 机型伪装检测 | 设备标识与OPPO区域属性一致性 | `LH1/P0;` |
| 260 | `overlay_debug` | Debug/Overlay检测 | 检测debug_ramdisk和overlayfs能力 | `LJ1/K1;` |
| 261 | `parent_process_execution_views` | 检测到进程执行视图异常（侧信道） | 检查实际模块执行过程中的进程身份、执行权限与系统视图一致性 | `LJ1/b2;` |
| 262 | `partition_fingerprint_consistency` | 分区指纹一致性检测 | 核对ODM与vendor构建指纹的构建姿态段 | `LH1/g1;` |
| 263 | `private_memory_page_state` | 检测到内存页状态异常（侧信道） | 检查实际模块私有代码页与对应文件内容的一致性 | `LJ1/b2;` |
| 264 | `process_visibility_anomaly` | 检测到进程可见性异常（侧信道） | 核对进程目录与系统接口的可见性 | `LJ1/h;` |
| 265 | `prop_build_tags_cross` | Build.TAGS交叉 | JVM vs getprop vs PropertyUtil Build.TAGS比较 | `LJ1/r2;` |
| 266 | `prop_fingerprint_cross` | Fingerprint交叉验证 | JVM vs getprop vs PropertyUtil fingerprint比较 | `LJ1/r2;` |
| 267 | `prop_multi_source` | 检测到伪装机型 | Java SystemProperties/Build与Native属性区回调读取交叉比较 | `LJ1/r2;` |
| 268 | `prop_security_patch_cross` | 安全补丁交叉验证 | JVM vs getprop安全补丁日期比较(检测resetprop) | `LJ1/r2;` |
| 269 | `rom_custom_version_props` | 检测到第三方ROM特征 | 读取LineageOS/AOSPA/crDroid等10个第三方ROM版本属性 | — |
| 270 | `root_cmdline_features` | 检测到异常进程特征 | 检查可见进程命令行中的特定工具特征 | `LJ1/b2;` |
| 271 | `root_ksu_syscall_timing` | 设备取得Root权限/免解 | 探测旧版KernelSU兼容系统调用插桩的稳定时延差异 | `LJ1/B2;` |
| 272 | `root_mounts` | Root挂载检测 | 扫描Root挂载及CPU/SoC身份文件的独立覆盖挂载 | `LJ1/K1;` |
| 273 | `root_processes` | Root进程检测 | 扫描运行中的Root守护进程 | `LJ1/C2;` |
| 274 | `root_properties` | Root属性检测 | 检测解锁/调试相关系统属性 | `LJ1/C2;` |
| 275 | `runtime_activity_manager_proxy` | 检测到系统服务被动态代理 | 检查ActivityManager服务对象的动态代理身份 | — |
| 276 | `runtime_cgroup_context` | 进程Cgroup上下文 | 检查当前进程控制组中的精确Root/Hook标记 | `LJ1/Q2;` |
| 277 | `runtime_classloader_chain` | ClassLoader链上下文 | 检查当前应用ClassLoader类型与路径标记 | `LJ1/S2;` |
| 278 | `runtime_environment` | 运行时环境变量 | 检查当前进程继承的Root/Hook注入路径 | `LJ1/Q2;` |
| 279 | `runtime_exception_handler` | 异常处理器归属 | 检查默认UncaughtExceptionHandler是否属于已知Hook框架 | `LJ1/S2;` |
| 280 | `runtime_framework_maps` | 检测到运行时框架特征 | 检查应用资源路径与当前进程可执行映射中的注入框架特征 | `LJ1/S2;` |
| 281 | `runtime_injection_anonymous_code` | 匿名执行代码检测 | 验证匿名ELF、RWX、memfd与deleted执行映射 | `LH1/h1;` |
| 282 | `runtime_injection_art_baseline` | 隔离进程ART差分 | 与通常不进入应用级Hook作用域的isolatedProcess比较ART代码页 | `LH1/h1;` |
| 283 | `runtime_injection_art_dirty` | ART私有脏页 | 检测libart.so可执行段Copy-on-Write修改 | `LH1/h1;` |
| 284 | `runtime_injection_art_disk` | ART代码页磁盘校验 | 逐块比较libart.so内存代码页与只读系统文件 | `LH1/h1;` |
| 285 | `runtime_injection_critical_code` | 关键Native代码页完整性 | 校验linker/libc/android_runtime与检测器自身可执行代码页 | `LH1/h1;` |
| 286 | `runtime_injection_native_images` | Native注入映像归因 | 检测具名、匿名隐藏ELF与JNI函数表Hook | `LH1/h1;` |
| 287 | `runtime_injection_summary` | 当前进程内存注入结论 | 关联映像、匿名代码、ART磁盘与隔离进程差分 | `LH1/h1;` |
| 288 | `runtime_method_identity` | 检测到系统方法身份异常 | 核对系统方法的实际解析结果与接口声明是否一致 | `LJ1/b2;` |
| 289 | `runtime_signal_source` | 检测到信号处理器来源异常 | 核对内存访问信号的实际处理模块来源 | `LJ1/b2;` |
| 290 | `scene_port_pairs` | Scene端口对主动探测 | 主动连接IPv4/IPv6回环上的Scene特征端口对 | `LJ1/a0;` |
| 291 | `selinux_chunqiu` | 检测到Selinux修改（侧信道） | 核对Selinux状态页计数与策略访问序号 | `LJ1/l3;` |
| 292 | `selinux_integrity` | 检测到Selinux修改（侧信道） | 检查SELinux状态、策略授权、上下文与审计记录 | `LJ1/l3;` |
| 293 | `selinux_policy` | SELinux策略检测 | 检测SELinux策略文件完整性 | `LJ1/i3;` |
| 294 | `signal_handler_integrity` | 信号处理器完整性 | 检查关键异常信号处理器是否指向匿名或可疑注入模块 | `LJ1/P0;` |
| 295 | `soter_service` | 检测到设备Soter服务异常 | 检查 Soter 服务连通性、密钥准备、签名会话及安全密钥响应 | `LF1/l3;` |
| 296 | `strongbox_key_generation` | StrongBox能力声明 | 读取设备StrongBox能力声明，不在扫描进程内提交压力密钥请求 | — |
| 297 | `substrate` | Substrate检测 | 检测Cydia Substrate框架 | `LJ1/d1;` |
| 298 | `suspicious_processes` | 异常进程检测 | 扫描运行中的Root/Hook相关进程 | `LJ1/k2;` |
| 299 | `syscall_timing` | 检测到Syscall系统接口调用时延异常（侧信道） | 检查系统接口响应与调用时延是否异常 | `LF1/l3;` |
| 300 | `system_xposed_module` | 检测到系统预置Xposed模块 | 扫描系统预置APK内的META-INF/xposed与assets/xposed_init清单 | — |
| 301 | `tee_boot_state_cross` | TEE启动状态侧信道 | 比对可信硬件证明与cmdline/bootconfig原始启动状态 | `LJ1/Y3;` |
| 302 | `tee_certificate_unavailable` | TEE证明不可用（损坏/伪装） | 核对TEE证明链能否取得并解析：取不到或解析失败即判无效TEE，TEESimulator-RS一类模拟实现的典型表现就是链无效 | `LJ1/Y3;` |
| 303 | `tee_device_identifiers` | TEE设备标识标签 | 检测未请求ID证明时attestation却携带SERIAL/IMEI/MEID等设备标识标签 | `LJ1/Y3;` |
| 304 | `tee_key_description_strict_parse` | 证明扩展严格解析 | 按固定规则解析证明的KeyDescription扩展，字段或授权标签不合规即报 | `LJ1/w1;` |
| 305 | `tee_module` | 检测到TEE伪装模块 | 检查硬件证明、密钥授权与证书读写中的伪装特征 | `LF1/l3;` |
| 306 | `tee_module_hash_semantics` | 检测到TrickStore或类似模块 | 核验KeyMint 4级证明中的MODULE_HASH标签 | `LJ1/Y3;` |
| 307 | `tee_oversized_challenge` | 证明挑战长度异常 | 核对证明回填的attestationChallenge长度与本次请求是否一致(正常恒为32字节) | — |
| 308 | `tee_secure_boot_mismatch` | 证明与启动命令行不符 | 不经信任前置，直接比对证明声明的deviceLocked/verifiedBootState与cmdline原始状态 | `LJ1/Y3;` |
| 309 | `thanox_runtime` | 检测到Thanox运行特征 | 检查Thanox的运行特征 | `LF1/l3;` |
| 310 | `tracer_pid` | 调试器检测 | 检测ptrace调试器连接(TracerPid) | `LJ1/k2;` |
| 311 | `vivo_property_consistency` | 机型伪装检测 | 设备标识与vivo系统属性一致性 | `LH1/P0;` |
| 312 | `xposed_lsposed` | Xposed/LSPosed检测 | 检测Xposed/LSPosed注入框架 | `LJ1/d1;` |
| 313 | `xsrc_proc_read` | proc读取双路核对 | 对稳定的proc快照分别用java.io.File与Os.open读取，排除采样期间自然变化后比较内容 | `LJ1/N1;` |
| 314 | `zw_adb_sh_scripts` | data/adb脚本残留检测 | 快速检测/data/adb下是否存在.sh脚本 | `LH1/Q0;` |
| 315 | `zw_blacklist_pkg_dirs` | 黑名单包名目录检测 | 检查Android/data、obb、sandbox下是否存在黑名单应用数据目录 | `LH1/Q0;` |
| 316 | `zw_hidden_pkg_dirs` | 黑名单目录隐藏应用检测 | 检查黑名单应用数据目录是否存在但应用未安装(可能被隐藏应用列表隐藏) | — |
| 317 | `zw_kernel_driver_modules` | 内核外挂驱动检测 | 检查已加载内核模块与驱动加载目录是否存在外挂驱动 | `LH1/Q0;` |
| 318 | `zw_scan_app_detection` | 检测到隐藏应用列表（零宽） | 核对零宽字符命名目录内列出的应用包名：是否命中三方工具/Root黑名单，以及是否被系统隐藏 | — |
| 319 | `zw_sdcard_sh_scripts` | 外置存储脚本快速扫描 | 在共享存储范围内快速扫描.sh脚本 | `LH1/Q0;` |
| 320 | `zygisk_daemons` | Zygisk守护进程 | ps扫描zygiskd/magiskd/rirud守护进程 | `LJ1/n4;` |
| 321 | `zygisk_enhanced_env` | Zygisk环境检测 | 检测Zygisk环境变量+Magisk进程标记 | `LJ1/n4;` |
| 322 | `zygisk_namespace` | Zygisk Namespace检测 | 扫描maps中/data/adb等受限路径加载的SO(linker namespace绕过) | `LJ1/n4;` |
| 323 | `zygisk_riru` | Zygisk/Riru检测 | 检测Zygisk/Riru进程注入(ECA G14-G16) | `LJ1/d1;` |
| 324 | `zygisk_threads` | Zygisk线程检测 | 扫描线程名中Zygisk/Magisk/Riru/Xposed痕迹 | `LJ1/n4;` |
| 325 | `zygisk_tracer_pid` | TracerPid检测 | 检测ptrace调试/Zygisk注入留下的TracerPid | `LJ1/n4;` |

# 附录 B-2　3.1 源码额外发现的 12 个检测条目（未收录于 3.0 目录）

| 条目 ID | 名称 | 说明 | 实现类 |
|---|---|---|---|
| `ace_cloud_artifacts` | 虚拟运行环境特征 | 检查云运行组件、虚拟手机通道与虚拟化组件 | `H1.P0` |
| `ace_cloud_properties` | 云运行环境属性 | 检查CPH、CloudAppEngine与云手机系统属性 | `H1.P0` |
| `ace_cloud_correlation` | 云运行环境交叉验证 | 核对同一云运行环境的文件与系统属性 | `H1.P0` |
| `ace_cloud_system_service` | 云运行系统服务 | 检查云运行环境的专有系统服务 | `H1.P0` |
| `ace_driver_nodes` | 可疑驱动设备节点 | 检查已知可疑驱动的设备节点 | `H1.P0` |
| `ace_driver_modules` | 可疑驱动模块 | 检查已知可疑内核模块 | `H1.P0` |
| `attestation_challenge` | Attestation随机挑战 | 验证返回证书中的挑战与本次随机Nonce一致 | `J1.F` |
| `attestation_chain` | Attestation证书签名链 | 逐级验证返回证书有效期与签名 | `J1.F` |
| `attestation_key_binding` | Attestation密钥绑定 | 验证证书叶公钥属于本次生成的一次性密钥 | `J1.F` |
| `attestation_trust_anchor` | Attestation受信根 | 验证完整链或省略根的返回链可连接到内置Google Attestation根 | `J1.F` |
| `attestation_security_level` | Attestation安全级别 | 区分Software、TEE与StrongBox密钥实现 | `J1.F` |
| `keymint_security_level` | KeyMint密钥安全级别 | 区分Software、TEE与StrongBox密钥实现 | `J1.F` |

# 附录 C　JNI 原生探针清单

`NativeBridge` 声明了 120 个 JNI 方法（对应 libmapledetect.so 的 RegisterNatives 表），其中 98 个被 Java 检测器实际调用：

| JNI 方法 | 功能归类 | 调用方 |
|---|---|---|
| `nativeProbeAceEnvironment` | ACE/游戏 | LH1/P0; |
| `nativeProbeAceExecutionIntegrity` | ACE/游戏 | LJ1/a; |
| `nativeProbeAceLocalChecks` | ACE/游戏 | LJ1/b; |
| `nativeProbeAceMemoryIntegrity` | ACE/游戏 | LI1/E0; |
| `nativeProbeAceMiscSidechannelsSelected` | ACE/游戏 | LJ1/e; |
| `nativeEnumerateVulkanDevices` | GPU/渲染实时 | Lcom/maple/detect/core/n7; |
| `nativeProbeEgl` | GPU/渲染实时 | LH1/F;,LJ1/Q0; |
| `nativeProbeGpuKernelDraw` | GPU/渲染实时 | LJ1/U0; |
| `nativeRealtimeGedQuery` | GPU/渲染实时 | LI1/E0; |
| `nativeRealtimeGpuProbe` | GPU/渲染实时 | LI1/Q2; |
| `nativeRealtimeLookupService` | GPU/渲染实时 | LI1/Z3; |
| `nativeRealtimeObserveCandidates` | GPU/渲染实时 | LI1/Q2; |
| `nativeRealtimeProbe` | GPU/渲染实时 | LI1/Q2; |
| `nativeProbeKernelChannel` | Root/内核 | LJ1/n1; |
| `nativeProbeKernelModuleTokens` | Root/内核 | LJ1/C2; |
| `nativeProbeKernelObservationContractsSelected` | Root/内核 | LJ1/g3; |
| `nativeProbeKernelResponses` | Root/内核 | LH1/O0; |
| `nativeProbeRootPathSuppliers` | Root/内核 | Lcom/maple/detect/core/g7; |
| `nativeProbeRootPaths` | Root/内核 | Lcom/maple/detect/core/S4; |
| `nativeProbeRootRuntimeMarkers` | Root/内核 | LJ1/b2;,LJ1/b; |
| `nativeProbeRootSyscallTiming` | Root/内核 | LJ1/B2; |
| `nativeProbeSupercallLatencyIsolated` | Root/内核 | LJ1/C2;,LJ1/h2; |
| `nativeProbeSupplementalMappingContracts` | Root/内核 | LJ1/b2; |
| `nativeProbeSusfsUidHook` | Root/内核 | LJ1/P3; |
| `nativeScanProcForRoot` | Root/内核 | LJ1/C2;,LJ1/b2;,LJ1/k2;,Lcom/maple/detect/core/n7; |
| `nativeCheckSelinuxPolicy` | SELinux/策略 | LJ1/i3; |
| `nativeCheckSelinuxState` | SELinux/策略 | LJ1/i3; |
| `nativeCollectDuckSelinux` | SELinux/策略 | Lcom/eltavine/duckdetector/capability/selinuxpolicy/data/M;,Lcom/maple/detect/core/DuckSelinuxAuditService;,Lo1/a; |
| `checkThanoxRuntime` | Thanox | Lcom/maple/detect/core/ThanoxRuntimeService; |
| `INSTANCE` | 其他 | LH1/A0;,LH1/F;,LH1/G;,LH1/I;,LH1/L0;,LH1/N0;,LH1/O0;,LH1/P0;,LH1/Q0;,LH1/R0;,LH1/S0;,LH1/T0;,LH1/U0;,LH1/e0;,LH1/h1;,LH1/i0;,LH1/l;,LH1/m1;,LH1/w1;,LI1/B3;,LI1/C0;,LI1/F0;,LI1/Z3;,LI1/d2;,LI1/k5;,LI1/n3;,LI1/t3;,LJ1/B2;,LJ1/C2;,LJ1/D;,LJ1/F3;,LJ1/H1;,LJ1/H;,LJ1/J3;,LJ1/K1;,LJ1/M1;,LJ1/N0;,LJ1/O;,LJ1/P0;,LJ1/P3;,LJ1/Q0;,LJ1/R1;,LJ1/R2;,LJ1/S1;,LJ1/S2;,LJ1/U0;,LJ1/V2;,LJ1/Y0;,LJ1/Y2;,LJ1/Z;,LJ1/a2;,LJ1/a;,LJ1/b2;,LJ1/b;,LJ1/c;,LJ1/d;,LJ1/e2;,LJ1/e;,LJ1/f0;,LJ1/g3;,LJ1/h2;,LJ1/h;,LJ1/i3;,LJ1/j2;,LJ1/k2;,LJ1/l3;,LJ1/l4;,LJ1/m2;,LJ1/n1;,LJ1/n;,LJ1/s2;,LJ1/s;,Lcom/eltavine/duckdetector/capability/selinuxpolicy/data/M;,Lcom/maple/detect/core/B1;,Lcom/maple/detect/core/DuckSelinuxAuditService;,Lcom/maple/detect/core/IsolatedRuntimeBaselineService$binder$1;,Lcom/maple/detect/core/NativeBridge;,Lcom/maple/detect/core/S4;,Lcom/maple/detect/core/ThanoxRuntimeService;,Lcom/maple/detect/core/Z2;,Lcom/maple/detect/core/c9;,Lcom/maple/detect/core/g7;,Lcom/maple/detect/core/i0;,Lcom/maple/detect/core/k9;,Lcom/maple/detect/core/n7;,Lcom/maple/detect/core/r6;,Lcom/maple/detect/core/tee/k;,Lo1/a;,Lo1/e; |
| `isAvailable` | 其他 | LH1/A0;,LH1/F;,LH1/G;,LH1/I;,LH1/L0;,LH1/N0;,LH1/O0;,LH1/P0;,LH1/Q0;,LH1/R0;,LH1/S0;,LH1/T0;,LH1/U0;,LH1/e0;,LH1/h1;,LH1/i0;,LH1/l;,LH1/m1;,LH1/w1;,LI1/C0;,LI1/F0;,LI1/Z3;,LJ1/B2;,LJ1/C2;,LJ1/D;,LJ1/F3;,LJ1/H1;,LJ1/H;,LJ1/K1;,LJ1/M1;,LJ1/N0;,LJ1/O;,LJ1/P0;,LJ1/P3;,LJ1/Q0;,LJ1/R1;,LJ1/R2;,LJ1/S1;,LJ1/S2;,LJ1/U0;,LJ1/V2;,LJ1/Y0;,LJ1/Y2;,LJ1/Z;,LJ1/a2;,LJ1/a;,LJ1/b2;,LJ1/b;,LJ1/c;,LJ1/d;,LJ1/e2;,LJ1/e;,LJ1/f0;,LJ1/g3;,LJ1/h;,LJ1/j2;,LJ1/k2;,LJ1/l3;,LJ1/l4;,LJ1/m2;,LJ1/n1;,LJ1/n;,LJ1/s;,Lcom/eltavine/duckdetector/capability/selinuxpolicy/data/M;,Lcom/maple/detect/core/B1;,Lcom/maple/detect/core/DuckSelinuxAuditService;,Lcom/maple/detect/core/IsolatedRuntimeBaselineService$binder$1;,Lcom/maple/detect/core/NativeBridge;,Lcom/maple/detect/core/S4;,Lcom/maple/detect/core/ThanoxRuntimeService;,Lcom/maple/detect/core/Z2;,Lcom/maple/detect/core/c9;,Lcom/maple/detect/core/g7;,Lcom/maple/detect/core/k9;,Lcom/maple/detect/core/n7;,Lcom/maple/detect/core/tee/k;,Lo1/e; |
| `nativeCheckDlIteratePhdr` | 其他 | LH1/G;,LH1/S0;,LJ1/H1;,LJ1/Q0; |
| `nativeCheckDuckRuntime` | 其他 | LI1/E0; |
| `nativeEnableTeeReflection` | 其他 | Lcom/maple/detect/core/tee/k; |
| `nativeProbeContainerProfiles` | 其他 | LJ1/g3; |
| `nativeProbeDevptsLabels` | 其他 | LJ1/e2; |
| `nativeProbeHardwareBreakpoints` | 其他 | LJ1/Y0; |
| `nativeProbeInputEventViews` | 其他 | Lcom/maple/detect/core/Z2; |
| `nativeProbeRuntimeExecutionChannels` | 其他 | LJ1/R2; |
| `nativeProbeSelfGuardParity` | 其他 | LH1/U0; |
| `nativeProbeVirtualRuntimeContracts` | 其他 | LJ1/l4; |
| `nativeReadAllProperties` | 其他 | LH1/w1; |
| `nativeReadAnalysisMaps` | 其他 | LH1/I; |
| `nativeReadDeviceProperties` | 其他 | Lcom/maple/detect/core/c9; |
| `nativeReadProperties` | 其他 | LJ1/s2; |
| `nativeReadRuntimeProvenanceContracts` | 其他 | LJ1/V2; |
| `nativeScanMaps` | 其他 | LJ1/P0; |
| `nativeSnapshotUnlockFreeEvidence` | 其他 | LH1/m1; |
| `nativeCheckAnonymousExec` | 内存/注入 | LJ1/P0; |
| `nativeCheckInlineHooks` | 内存/注入 | LH1/S0;,LH1/i0;,LJ1/P0; |
| `nativeScanRuntimeInjection` | 内存/注入 | LH1/h1;,Lcom/maple/detect/core/B1; |
| `nativeFindSystemClass` | 包/系统服务 | LJ1/S2;,LJ1/g3; |
| `nativeProbeActivityManagerProxy` | 包/系统服务 | LJ1/S2; |
| `nativeProbeApplicationIdentity` | 包/系统服务 | LJ1/n; |
| `nativeProbeCloudService` | 包/系统服务 | LJ1/H; |
| `nativeProbeJniTableSource` | 包/系统服务 | LJ1/s; |
| `nativeProbeSourcedPackageAccess` | 包/系统服务 | LJ1/F3; |
| `nativeProbeSourcedPackageErrorAccess` | 包/系统服务 | LJ1/J3; |
| `nativeQuerySystemServices` | 包/系统服务 | LH1/P0;,LJ1/S2;,LJ1/g3; |
| `nativeParseCmdline` | 属性/环境 | LJ1/s2; |
| `nativeProbeDebugEnvironment` | 属性/环境 | LJ1/O; |
| `nativeProbeElfArchitecture` | 属性/环境 | LJ1/Q0; |
| `nativeProbeEnvironmentProfiles` | 属性/环境 | LJ1/b;,LJ1/g3;,LJ1/l3; |
| `nativeProbeLocalEnvironmentSelected` | 属性/环境 | LJ1/g3; |
| `nativeProbeSourceEnvironment` | 属性/环境 | LJ1/c; |
| `nativeProbeSourcedEnvironmentContracts` | 属性/环境 | LJ1/f0; |
| `nativeReadAuxv` | 属性/环境 | LH1/G; |
| `nativeReadPifProperties` | 属性/环境 | LI1/E0; |
| `nativeCheckMemfd` | 文件系统/挂载 | LJ1/P0; |
| `nativeProbeEnvironmentPathViews` | 文件系统/挂载 | LJ1/f0; |
| `nativeProbeFilesystemViews` | 文件系统/挂载 | LH1/N0;,LJ1/M1; |
| `nativeProbeMappingFileProfiles` | 文件系统/挂载 | Lcom/maple/detect/core/i4; |
| `nativeProbePathQuorum` | 文件系统/挂载 | LJ1/e2; |
| `nativeProbeProcessFileViews` | 文件系统/挂载 | LJ1/m2; |
| `nativeProbeZeroWidthScan` | 文件系统/挂载 | LH1/Q0; |
| `nativeScanMounts` | 文件系统/挂载 | LH1/e0;,LJ1/K1; |
| `nativeProbeSyscallTiming` | 时间/侧信道 | LH1/O0;,LI1/F0; |
| `nativeReadKernelClockNs` | 时间/侧信道 | LH1/l; |
| `nativeReadObservationClockSources` | 时间/侧信道 | LH1/l; |
| `nativeProbeBinderIoctlParity` | 网络/IPC | LJ1/D; |
| `nativeProbeNetlinkBoundaryIsolated` | 网络/IPC | LJ1/h2; |
| `nativeProbeNetlinkDiag` | 网络/IPC | LH1/U0; |
| `nativeReadNetworkInterfaceViews` | 网络/IPC | LJ1/R1; |
| `nativeReadNetworkRouteViews` | 网络/IPC | LJ1/S1; |
| `nativeSnapshotSelfSockets` | 网络/IPC | LJ1/Z; |
| `nativeCheckSignalHandlers` | 进程/内存/调试 | LH1/A0;,LJ1/P0; |
| `nativeCheckTracerPid` | 进程/内存/调试 | LJ1/k2; |
| `nativeCollectProcessViews` | 进程/内存/调试 | LI1/B3;,LI1/Q2;,Lcom/maple/detect/core/i0;,Lcom/maple/detect/core/r6; |
| `nativeMemoryAccessObservation` | 进程/内存/调试 | LI1/Q2;,Lcom/maple/detect/core/c9; |
| `nativeProbeParentPageObservers` | 进程/内存/调试 | LJ1/a2; |
| `nativeProbeProcessAttribution` | 进程/内存/调试 | LJ1/f0; |
| `nativeProbeProcessBoundaryContracts` | 进程/内存/调试 | LJ1/j2; |
| `nativeProbeProcessBoundaryContractsSelected` | 进程/内存/调试 | LJ1/Z;,LJ1/j2; |
| `nativeProbeProcessOriginContracts` | 进程/内存/调试 | LJ1/f0; |
| `nativeProbeResidencySidechannels` | 进程/内存/调试 | LI1/C0;,LJ1/c; |
| `nativeProbeSandboxBoundaryTarget` | 进程/内存/调试 | LJ1/Y2; |
| `nativeProbeThreadCreation` | 进程/内存/调试 | LH1/O0;,LI1/C0; |
| `nativeResidencyObservation` | 进程/内存/调试 | LI1/Q2; |

# 附录 D　逆向覆盖率与产物清单

| 维度 | 覆盖情况 | 产物 |
|---|---|---|
| DEX 全量枚举 | 4,986 个类 / 21,603 个方法 / 18,965 个字段 / 32,973 个字符串，100% 枚举 | `parsed/dex-classes.txt`、`dex-methods.tsv`、`dex-fields.tsv`、`dex-strings.txt`、`dexdump-utf8.txt` |
| 关键类反编译 | 163 个类输出为 Java（覆盖 105 个注册组检测器、全部独立 Service、TEE/Duck/Thanox/MediaDrm 等）；97 个完全干净，64 个含 jadx 局部错误但方法体已恢复，2 个仍失败 | `single/*.java`、`single_bad/*.java` |
| 方法级事实 | 3,019 个类提取了 item/native/string 事实（覆盖 325 主目录条目与 98 个被调用 JNI） | `parsed/dex-method-facts.jsonl`、`native-callers.tsv` |
| 原生库 | 120 个 JNI 声明、98 个实际调用、4,472 条字符串、209 个动态符号；**未做指令级反汇编** | `parsed/libmapledetect-*.txt` |
| 数据资产 | environment-rules、sourced-package 四表、tiny-manager-signers、package_padding、i18n 12 件、dexopt 全部解析 | `parsed/environment-rules.tsv`、`sourced-*.tsv` |
| 条目体系 | 325 主目录 + 12 项已确认新增 = 至少 337；另有约 40 个候选 id 待归类（见下），实际可能接近 370–380 | 附录 A/B/B-2 |

**候选条目 id（部分，需运行时或进一步类型分析确认）**：`privileged_terminal_activity`、`analysis_tool_environment`、`anonymous_exec`、`runtime_framework_classes`、`tee_shell_subject`、`tee_crldp_self_reference`、`tee_leaf_ca_shape`、`tee_mixed_purpose_key`、`hidden_app_list`、`root_manager_surface`、`mount_view_parity`、`property_inode_sidechannel`、`sourced_file_view`、`virtual_runtime_contract`、`self_tcp_socket_inventory` 等。

**未覆盖/剩余盲区**：① 其余约 4,750 个类未逐类输出 Java（多为混淆工具/数据类，但其方法签名与字符串已在 dexdump 层全量枚举）；② `libmapledetect.so` 仅做字符串/符号级分析，未做 ARM64 指令级反汇编；③ 2 个类（`J1.W3` 等）jadx 仍失败。