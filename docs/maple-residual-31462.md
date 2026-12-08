# Maple 2.8.2 残留 6 项：定位与 KMI 侧修复方案

日期：2026-12-08
设备：Redmi 22122RK93C（rembrandt），Android 14，内核 5.10.226-android12-9
环境：XECKernel Ultra v31461（LKM，CI 构建 `2655982b`），ksud/xudc `31459-2e209b84-17-g2655982`，uapi 7
SELinux：Enforcing；SUSFS：v2.3.0 GKI-LKM 已启用；TEE：内置 TEESimulator

## 0. 结论摘要

Maple 从 KernelSU Next 上的 **8 危险 / 7 可疑** 降到 **6 危险 / 3 可疑**。
`检测到Root权限/Selinux修改`、`Magisk检测`、`运行中su进程` 已转为「通过」。

剩余 6 项不是六个独立 bug，而是**两条链没有打通**：

1. **启动态链**：属性被改写为「已回锁」，但 `/proc/bootconfig` 与 `/proc/cmdline` 仍是真实解锁值。
   → 直接触发 `证明与启动命令行不符`（唯一「严重」）、`引导锁状态分级`、`TEE启动状态侧信道`。
2. **SELinux 状态页链**：伪造状态页沿用了运行期已被 KSU 策略加载推高的计数器。
   → 触发 `检测到Selinux修改（侧信道）`。

另外 `TEE验证状态异常` 属于 TEE 证明链与属性链的口径差异；`隐藏应用列表已生效` 属于隐藏策略本身可被枚举。

修复原则：**一条链只允许一个真源，开关必须整体开/关**。否则「属性说锁了、命令行说没锁」比「诚实地解锁」更容易被判异常（本仓库 2026-10-16 的历史结论）。

---

## 1. `证明与启动命令行不符`（严重 · 交叉验证）

### 现象
Maple 判定「不经信任前置，直接比对证明声明的 dev…（deviceLocked/verifiedBootState）与启动命令行」。

### 实测证据（本机 root 采集）

```
# 属性视图（已被伪装）
ro.boot.verifiedbootstate = green
ro.boot.flash.locked      = 1
ro.boot.vbmeta.device_state = locked
ro.boot.veritymode        = enforcing

# 原始 bootconfig（未被伪装）
androidboot.vbmeta.device_state = "unlocked"
androidboot.verifiedbootstate  = "orange"
androidboot.veritymode         = "enforcing"

# 原始 cmdline：不含任何 androidboot.* 条目（Xiaomi 走 bootconfig）

# 伪装 staging 目录不存在
/dev/.xudc_hidden/bootparams: No such file or directory
mount | grep bootparams → 空
```

### 根因
`userspace/ksud/src/bootstate.rs` 有两半：

- `apply()`：改写 `LOCKED_PROPS`（属性视图）
- `apply_bootparam_overlay()`：把重写后的 `/proc/cmdline`、`/proc/bootconfig` bind 到 `OVERLAY_DIR = /dev/.xudc_hidden/bootparams`

但整个 `bootstate` 由 `BOOTSTATE_FLAG_PATH` 单一开关控制，**默认关闭**（`enabled()` 注释：2026-10-16 因「只改属性会与真实 TEE 矛盾」而默认关）。

本机实测：`xudc builtin status → {"spoof":"off"}`，因此第二半从未执行。
而 TA_enhanced 的 `bootstate.sh` 仍在 post-fs-data 改属性 → 只改了一半，形成必然矛盾。

### 修复（KMI/ksud 侧）
1. `bootstate::enabled()` 的缺省语义改为 **ON**（仅在显式关闭时返回 false）。理由：现在 TEE 引擎随包内置且默认启用（`builtin tee → on`），属性半 + cmdline 半 + 证明半可以同时成立。
2. `apply_bootparam_overlay()` 必须校验 bind 结果：读回 `/proc/bootconfig` 确认目标键已是 locked/green；失败时**回滚属性半**（否则又回到「只改一半」的矛盾态），并在日志明示。
3. 开关的单一真源：TA_enhanced `bootstate.sh` 不再独立改这组属性，改为调用 `xudc bootstate apply`，避免两套 list 漂移。

验收：`/proc/bootconfig` 中 `verifiedbootstate = "green"`、`device_state = "locked"`、`flash.locked = "1"`，且属性同名键一致。

---

## 2. `检测到Selinux修改（侧信道）`（风险 · 第三方环境）

### 现象
Maple 读取 SELinux 状态页，判定计数器不是「初始状态」。

### 实测证据

```
# od -An -tu4 /sys/fs/selinux/status  （应用 uid 读到的是伪造页）
1 4 1 4 1
# version=1  sequence=4  enforcing=1  policyload=4  deny_unknown=1
```

Maple 内部字符串（`_scratch/selinux-31455` 提取）：

```
Legacy initial status counters
Modern initial status counters
Non-initial status counters: sequence=
Enforcing (paradox)
policyloadSeqnoStatusSequence / policyloadSeqnoStatusPolicyload
```

即：Maple 按内核代际期望一组「初始」计数器；`sequence=4 / policyload=4` 落入 `Non-initial`。

### 根因
`kernel/feature/selinux_hide.c::initialize_fake_status()`

当前实现（L1 stock-view 层）是「复制当时状态页」：

```c
struct selinux_kernel_status *status = page_address(selinux_state.status_page);
ksu_stock_seqno = status->sequence;
...
memcpy(new_status, status, sizeof(*status));   // 连 sequence/policyload 一起抄
```

注释假设「initialize_fake_status() 在 apply_kernelsu_rules() 之前调用，所以 status 还是 stock 值」。
实测不成立：KSU 加载策略（以及厂商策略重载）已经把 `sequence`/`policyload` 推到 4。伪造页忠实复制了**已污染**的值。

历史版本曾按内核版本写死初始值（≥6.10 → sequence=4, policyload=1；否则 0,0），在改用「复制 stock」后被移除，这正是一次回归。

### 修复（KMI 侧）
在 `initialize_fake_status()` 中把两个计数器归一化为该内核代的初始形态，而不是复制：

- `LINUX_VERSION_CODE >= KERNEL_VERSION(6,10,0)`：`sequence = 4`, `policyload = 1`（modern initial）
- 否则：`sequence = 0`, `policyload = 0`（legacy initial）

其余字段（version / enforcing / deny_unknown）保持 stock 拷贝，`enforcing` 强制为 1。
同时保留 `ksu_stock_seqno` 的真实值仅用于 access 节点的委派逻辑，不写进伪造页。

风险控制：如果未来某个 vendor 内核的初始值与上述不同，Maple 只会回到当前状态（被标记为 non-initial），不会比现在更差；因此这是严格改进。

验收：应用 uid 读取的 5 个 u32 为 `1 0 1 0 1`（5.10）或 `1 4 1 1 1`（≥6.10）。

---

## 3. `TEE验证状态异常`（风险 · 环境状态）

### 现象
Maple 读取「硬件强制授权列表中的 deviceL…（deviceLocked）」，与当前环境不符。

### 根因
TEE 证明由内置 TEESimulator/TA_enhanced 生成，其 `deviceLocked` 取值来自注入时的设备真实状态或配置，而属性/命令行被另一套逻辑改写。
三方（属性、bootconfig、证明）没有共享同一份「锁定态」输入。

### 修复（TA + KMI 协同）
1. TA_enhanced 生成证明时的 `deviceLocked`、`verifiedBootState`、`bootloaderLocked` 统一从 **bootstate 的锁定视图**读取（与 `LOCKED_PROPS` 同源），不再各自探测。
2. 若 TEE 引擎未启动或注入失败，则 `bootstate` 必须整体保持关闭（回到诚实解锁态），避免「证明说真实、属性说已锁」。

验收：证明中的 `deviceLocked=true` 与 `ro.boot.*`、`/proc/bootconfig` 三者一致。

---

## 4. `TEE启动状态侧信道`（风险 · 交叉验证）

### 现象
「比对可信硬件证明与 cmdline/bo…（bootconfig）」。

与 #1 同源：cmdline 半未生效时，证明侧任何「已锁」声明都会与 bootconfig 的 `orange/unlocked` 冲突。

### 修复
同 #1（打通 bootconfig 重写）+ #3（证明与属性同源）。该项应随 #1 一起消失。

---

## 5. `引导锁状态分级`（风险 · 环境状态）

### 现象
「解析 RootOfTrust(704) 并…」，按 RootOfTrust 字段分级判定引导锁状态。

### 根因
RootOfTrust 的 `deviceLocked` / `verifiedBootState` 由 TEE 证明携带；与 #1/#3 同一条链。
本机硬件真实为 unlocked/orange，属性伪装为 green/locked，证明若仍输出真实值即冲突。

### 修复
同 #3。修好后该项与 `TEE验证状态异常` 应同时转「通过」。

---

## 6. `隐藏应用列表已生效`（风险 · 第三方环境）

### 现象
「核对敏感应用在不同查询方式下的可见性是…」——不同查询路径返回的应用集合不一致，反而证明「有东西被隐藏」。

### 根因
隐藏实现只覆盖部分查询通道（如 `pm list packages` 被过滤，但 `cmd package` / `dumpsys package` / `/data/system/packages.xml` 或 `PackageManager` 其他 API 仍可见），集合差异被枚举出来。

### 修复
1. 统一过滤面：`PackageManagerService` 的 `getInstalledPackages` / `getInstalledApplications` / `queryIntentActivities` / `getPackageInfo` 走同一套可见性判定；文件层 `/data/system/packages.xml` 的读取同样过滤。
2. 若做不到全通道一致，**宁可不隐藏**（保持集合一致）。隐藏的价值低于「不一致」被识别的代价。

验收：三种查询路径（shell pm、app 侧 PackageManager、直接读 packages.xml）返回的包集合一致。

---

## 7. 实施顺序与分层

| 层 | 文件 | 改动 | 影响面 |
|---|---|---|---|
| KMI（kernelsu.ko） | `kernel/feature/selinux_hide.c` | 状态页计数器归一化 | 所有 KMI/设备，随 .ko 生效 |
| ksud（xudc，随 APK） | `userspace/ksud/src/bootstate.rs` | 默认 ON + bind 校验 + 失败回滚 | 所有设备 |
| TA 内置模块 | `userspace/ksud/builtin/TA_enhanced/**` | 证明字段从 bootstate 视图取；移除独立属性改写 | 所有设备 |
| 内核/框架 | 包可见性过滤 | 统一查询通道 | 需按 ROM 适配，风险最高，最后做 |

前两项是本次要落地的最小闭环：**只改 KMI + ksud，就能让 #1/#2/#4/#5 转好**；#3 需要 TA 同源；#6 单独排期。

## 8. 验收清单

1. 刷入新 `.ko` 后：
   - `od -An -tu4 /sys/fs/selinux/status` → `1 0 1 0 1`（本机 5.10）
   - `/proc/bootconfig` → `verifiedbootstate = "green"`、`device_state = "locked"`、`flash.locked = "1"`
   - 属性同名键一致
2. Maple：`危险` 应从 6 降到 ≤2（仅剩 #6 与可能的 TEE 细节）
3. 春秋：SELinux Policy 项应从异常转正常
4. 至少两台不同 KMI 设备复测（5.10 / 6.1），确认不是单机特调

---

## 9. 本次已落地的改动

| 文件 | 改动 | 对应问题 |
|---|---|---|
| `kernel/feature/selinux_hide.c` | 新增 `ksu_initial_status_sequence()` / `ksu_initial_policyload()`；伪造状态页按内核代际写初值（<6.10 → 0/0，≥6.10 → 4/1）；`ksu_stock_seqno` 同步取归一值，保证 access 节点与状态页一致 | #2 `检测到Selinux修改（侧信道）` |
| `userspace/ksud/src/bootstate.rs` | `enabled()` 缺省语义改为 **开启**（文件缺失 = 开），只有显式 `0/off/...` 才关闭；注释说明与 2026-10-16 旧取舍的差异 | #1 #4 #5（属性与 cmdline 必须同开同关） |
| `userspace/ksud/src/module.rs` | `builtin spoof off` 改为写入 `"0"`，不再删除开关文件（否则删除=重新开启） | #1 开关语义 |

这两处随 `kernelsu.ko`（KMI 模块）与 `xudc`（ksud）一起发布，所有设备安装后自动生效，不需要每台机器单独调参。

### 待做

- TA_enhanced 证明字段改为从 bootstate 锁定视图取（#3/#5 的证明侧）。
- 包可见性统一过滤（#6）。
