# Maple 3.5.2 审查与引擎遗留问题（2026-12-15）

日期：2026-12-15  
设备：无真机连接（本轮仅静态审查；不把静态结论当作真机通过）  
审查对象：Maple 3.5.2（`com.maple.detect`，versionCode 87，versionName 3.5.2，11,540,730 B，sha256 `7273e8f1…15ef8`）  
用户截图：2026-12-15 09:25 发送的三张图，状态栏时间分别为 15:03 / 15:28 / 15:50  
当前代码：`codex/next-31455` @ `10cc2ade`（最新正式发布仍为 `v31462-7d0680f7`，早于 `d4854891`、`6e7d1cee`、`51fb69ad`、`10cc2ade`）  
截图取证与解包缓存：`_scratch/maple-352/`（`maple352.apk`、`dexdump-d.txt`、`strings-352.txt`；`strings-352.txt` 与 `dexdump-d.txt` 均为 UTF-16LE）

## 0. 结论（先看这里）

15:50 首页是当前最新一轮结果：**全部 293 / 危险 4 / 可疑 0 / 完美 289**。四项不是同一条链，优先级也不一样：

| # | 条目 | Maple ID / 类别 | 本轮判断 | 下一步 |
|---|---|---|---|---|
| 1 | 检测到可疑应用 | `game_package_scan`（与截图描述“按风险名单核对已安装应用，展开查看命中明细”一致；`package_scan` 为同标签兄弟项） | **风险名单命中**，不是 TEE/证明链的必然结果。可能是设备上已安装的第三方风险应用（MT、GameGuardian、多开/注入框架等），也可能命中自家管理器包名；必须展开看命中明细后才能定性。 | 展开条目记录命中包名；若是 `com.xecpro.kernel` 再评估包名/规则问题；若是用户安装的第三方 App，不在 XEC 代码内“消除”。 |
| 2 | 检测到隐藏UID行为 | `hidden_uid`（**3.5.2 新增**；交叉验证；类 `LL1/a1` + `NativeBridge.nativeProbeHiddenUid`） | XEC 内核/守护当前没有 hook `getpriority`/`setpriority`；此前的 `susfs_kstat.c`/`sus_path.c` 只在注释里提到 arm64 141 是 `getpriority`，并不改写它。命中更可能来自设备上的其他模块/环境或检测器基线；**不能仅凭此项判定 XEC 隐藏了 UID**。 | 导出该项证据串（`getpriority…`/`setpriority…`、`模块行为与 Fgetpriority 行为相符`）；在“只保留内置引擎 + 禁用其他模块”环境复测；不要为它添加 getpriority hook。 |
| 3 | 检测到Selinux修改（侧信道） | **`selinux_integrity` #292**（描述“检查SELinux状态、策略授权、上下文与审计记录”与截图一致；不是只修过状态页计数器的 `selinux_chunqiu` #291） | **仍未解决，且是另一条检查**。`selinux_integrity` 同时看状态页、策略授权/类型、上下文、审计记录、查询一致性与时序；当前只有状态页计数器归一和 app UID 访问/AVC 清理，无法据此判定已覆盖它。 | 展开条目取具体证据串（例如“KernelSU策略类型”“SELinux审计记录泄露”“SELinux状态页数据异常”“SELinux策略查询环境异常”等），再按证据逐条修；不要先盲改。 |
| 4 | 检测到设备Soter服务异常 | `soter_service` #295（类 `Lcom/maple/detect/core/L8`） | 内置引擎是 OMK + TA_enhanced，**不含 Soter relay**；OMK 上游明确声明不修复厂商 RPMB/SOTER。Maple 3.5.2 会识别已知中继/Soter 固定密钥/全零密钥/解锁环境等证据；同时 15:03 截图里旧闸门已报“已有其他 TEE 伪装引擎在运行”，提示设备上可能残留了另一套 TEE 引擎/中继。 | 先确认只跑一套 TEE 引擎、卸载旧 TEESimulator/TrickyStore 模块或旧中继；再复测 Soter。不要为了消项添加伪造 Soter relay——3.5.2 已能指纹识别它。 |

另外两组截图：

- **15:03 Keybox 页**的“已有其他 TEE 伪装引擎在运行，已跳过。”来自**旧发布 31462**，不包含 `d4854891`；当前分支已删除该跳过逻辑和字符串。它同时是一条重要线索：当时设备上存在另一套 TEE 引擎/模块。
- **15:28 检测项目**里的 `Attestation 证书签名链`（`attestation_chain`）、`证明与启动命令行不符`（`tee_secure_boot_mismatch` #308）、`TEE验证无效`（`tee_key_validity`）等属于 TEE/证明链。15:50 首页已不再列出这些危险项，但截图没有版本号与完整导出记录，**不能据此宣布 TEE 链已通过**；仍需在单一引擎 + 健康 keybox 条件下按第 6 节复测。

本轮代码质量改动只动高置信死代码/过期文案（见第 5 节）；未发布新 APK；未改动 keybox 材料。

## 1. 证据与边界

### 1.1 截图时间线

| 截图时间 | 页面 | 关键内容 |
|---|---|---|
| 15:03 | Keybox 签发 | 引擎运行中、`fallback=false`、当前箱子 `a462af324007`、写入目标 OMK；红色提示“已有其他 TEE 伪装引擎在运行，已跳过。” |
| 15:28 | 检测项目列表 | `Attestation 证书签名链`（严重）、`证明与启动命令行不符`（严重）、`TEE验证无效`（风险）、`Widevine设备ID读取`（可疑）、`Widevine与TEE交叉验证`（可疑）、`硬件锁定状态`（可疑）、`证书链逐级验签`（可疑）；`检测到Root权限/Selinux修改`、`运行中su进程` 通过 |
| 15:50 | 首页 | 全部 293 / 危险 4 / 可疑 0 / 完美 289；危险项：可疑应用、隐藏UID行为、Selinux修改（侧信道）、设备Soter服务异常 |

三张图没有显示构建号；按时间顺序与 31462 的行为推断，它们应来自 31462 或更早。15:03 的跳过提示只存在于 31462 及之前。

### 1.2 3.5.2 相对旧版的变化（与本轮相关的部分）

- i18n 条目：旧版 4,683 → 3.5.2 5,648，新增 991 条、移除 26 条；新增重点包括实时运行态检测（进程/触摸/GPU/绘制）、UID/包关联、`hidden_uid`、Soter 中继指纹、KernelSU 新证据字段等。
- 新出现的判据/字段（DEX 字符串）：`hidden_uid`、`KSU_ACCESS_TIMING`、`KSU_ARTIFACT_ONLY`、`KSU_DOMAIN_VALID`、`KSU_FILE_POLICY`、`KSU_FILE_VALID`、`KSU_LATE_LOADED_SYMBOL`、`KSU_PROCESS_CONTEXT`、`KSU_RUNTIME_MODE`、`KSU_RESULTS_STABLE`、`KNOWN_RELAY_CPU_ID`、`KNOWN_RELAY_SPKI` 等。`KSU_LATE_LOADED_SYMBOL` 也出现在 native 库中。
- Soter 证据串已明确指向“已知中继/固定公钥/全零密钥/原厂服务被停”：
  - `安全密钥匹配已知中继的 UID 0 ASK 公钥`
  - `安全密钥使用已知远端设备标识`
  - `安全密钥使用已知固定公钥`
  - `安全密钥返回全零设备标识` / `安全密钥返回全零签名`
  - `原厂安全服务停止时仍返回签名会话`
  - 以及 `the uid 0 ASK public key of OhMyKeymint's default Soter relay in …`、`the device behind OhMyKeymint's default Soter relay`、`the stock vendor.soter service was stopped before key preparation and after the signing session opened`（位于 Soter 包装/证据格式化类 `Lv1/d` 与检测类中）。
- 条目名变化：3.1.1 的 `TEE验证状态异常` 在 3.5.2 显示为 `TEE验证无效`（DEX 对应 `tee_key_validity`，不是 `attestation_root_of_trust`）；`Attestation证书签名链` 在 3.5.2 写作 `Attestation 证书签名链`（`attestation_chain`）。

静态审查只能确认“判据与证据串存在”；是否命中、由哪条证据命中，必须用 15:50 页面的展开详情或导出日志确认。

## 2. 15:50 首页四项

### 2.1 检测到可疑应用（`game_package_scan` / `package_scan`）

**Maple 侧**：

- 3.5.2 中“检测到可疑应用”有两个来源，共用同一标签：
  - `game_package_scan` #97：“枚举当前用户可见安装包并匹配精确风险包族”，以及“按风险名单核对已安装应用，展开查看命中明细”（截图描述与后者一致）。
  - `package_scan` #98：“按风险名单核对已安装应用，展开查看命中明细”。
- 规则资产包括 `sourced-package-rules-v1.json`（17 条精确包族：GameGuardian、XScript、sgame-peak 等）、`sourced-package-keyword-rules-v1.json`、`sourced-package-access-rules-v1.json` 与 fallback 表；DEX 内另有历史/兼容包名。

**XEC 侧**：

- 正式版包名是 `com.xecpro.kernel`（`manager/app/build.gradle.kts` 的 `defaultManagerPackageName`），不是 `me.weishu.kernelsu`；后者只是源码命名空间/历史 KernelSU 包名。
- 在 3.5.2 的 `dexdump-d.txt` 中能搜到 `me.weishu.kernelsu`（13 处，属于旧 KernelSU/管理器包名相关规则），但**搜不到 `com.xecpro.kernel`**；因此静态上不能把该项归因于自家管理器。测试设备上安装的 MT、GameGuardian、XScript、LSPosed/HMA 或其他风险/多开应用更可能命中。
- 如果实际展开命中 `com.xecpro.kernel`，需要另做产品决策（例如包名与旧 KernelSU 规则的关系、发布包与规则匹配），这不在本轮代码清理范围。

**结论**：该项先按“环境/已安装应用”处理；**不是引擎修复项**，也不应通过改检测规则来“消项”。

### 2.2 检测到隐藏UID行为（`hidden_uid`，3.5.2 新增）

**Maple 侧**：

- 新条目 ID：`hidden_uid`；类 `LL1/a1`，调用 `NativeBridge.nativeProbeHiddenUid()`，把 native 返回的协议串交给 `LL1/a1.c(String)` 解析。
- 协议行包含 `UIDP`、`GP`、`SP`、`END`，证据字段包括 `getpriority_state`、`setpriority_state`、`fgp_result`、`getpriority_root`、`getpriority_system`、`setpriority_system`、`getpriority_checked`、`setpriority_checked`。
- 证据串（3.5.2 i18n）：
  - `getpriority：UID=0查询正常，UID=1000返回{0}`
  - `getpriority：系统UID查询正常，10000–19999范围排除自身后已检查{0}个UID，未发现其他应用UID的有效优先级响应`
  - `setpriority：UID=1000返回ESRCH（目标不存在）`
  - `setpriority：UID=1000返回EPERM，10000–19999范围排除自身后已检查{0}个UID，均未返回其他应用UID的EPERM存在性响应`
  - 条目证据：`观测到与Fgetpriority行为相符的模块`
- 含义：它用 `getpriority`/`setpriority` 对 UID 0、1000 和 10000–19999 的响应形态做存在性/一致性探测；若响应与预期不符（尤其是“找不到其他应用 UID 的有效响应”），就猜有模块在隐藏 UID。

**XEC 侧**：

- 当前 `kernel/`、`userspace/`、内置引擎脚本中**没有** `getpriority`/`setpriority` 的 hook、syscall 表改写或过滤；`third_party/susfs4ksu-lkm` 只在注释里用“arm64 141 是 getpriority”来区分 ABI，`susfs_kstat.c`/`sus_path.c` 不拦截它。
- 因此 XEC 本身没有“隐藏 UID”的代码路径。若该条命中，优先排查：
  1. 测试设备上其他常驻模块（LSPosed、Zygisk、HMA、多开/隐藏类模块）或厂商/root 方案对 `getpriority`/`setpriority` 的处理；
  2. 检测器自身在 Android 14/该设备的 UID 集合/基线（例如目标 App 进程都不在运行、UID 不存在，`setpriority` 返回 ESRCH 是正常的）；
  3. 旧版引擎/模块残留。
- **不建议**为它添加“让 getpriority 返回预期值”的内核钩子：那会引入新的可检测面，也会破坏 POSIX 语义。应先拿到该项的 native 协议/展开证据，再决定是否值得修。

### 2.3 检测到Selinux修改（侧信道）（`selinux_integrity` #292）

**Maple 侧**：

- 3.5.2 中 `selinux_integrity`（类 `LL1/n3`）覆盖的检查远多于 `selinux_chunqiu`（类 `LL1/l3`）：
  - SELinux 状态：enforcing/permissive/disabled、状态页、文件系统异常；
  - 策略授权/类型：策略能力、特权策略域、`KernelSU策略类型`（明确列有“KernelSU策略类型”证据串）；
  - 上下文：`getenforce`、`/proc/self/attr`、sysfs、进程上下文异常；
  - 审计：`SELinux审计记录泄露`、`AuditPatch模块残留`、`SELinux审计出现Root进程特征`；
  - 查询一致性/时序：查询环境/服务异常、策略类型查询不稳定/视图不一致、策略查询不一致、上下文访问时序异常、状态页访问/映射异常、策略版本偏低/严重弱化/限制被放宽等。
- 3.1.1 报告 §4.4.2 也把 `selinux_integrity` 描述为“策略查询环境/服务/授权/时序异常 + 策略视图不一致 + 审计记录泄露 + KernelSU 策略类型”等组合。

**XEC 侧与为什么“改过还红”**：

- `kernel/feature/selinux_hide.c` 能做的是：app UID（`>=10000`）的 `access`/`context` 写入清洗、状态页伪造（`initialize_fake_status`，`<6.10` 归一到 0/0，`>=6.10` 归一到 4/1）、`ksu_stock_seqno` 同步、`setprocattr`/`inode_setxattr` 等；默认开启（`ksu_selinux_hide_enabled = true`）。
- 之前 `docs/maple-residual-31462.md` 的修复针对的是 **`selinux_chunqiu` 的“状态页计数 vs access 序号”**；15:50 截图描述对应的是 **`selinux_integrity`**，所以“计数器已归一”不足以让它转绿。
- 高风险未覆盖项（需设备证据确认，不是断言）：
  1. **策略类型/审计**：`KernelSU策略类型`、`SELinux审计记录泄露`。如果检测器能通过其 isolated/oracle 服务读到策略中的 `xecpro`/KSU 相关类型，或仍能读到 AVC/audit 记录，命中与状态页计数无关。
  2. **状态页/策略视图**：`SELinux状态页数据异常`、`SELinux策略视图不一致`、`SELinux策略查询不一致`。状态页伪造只覆盖 app UID 的读取；若 oracle 以不同 UID/路径读取，或同一 UID 的多次读取/不同接口返回不一致，仍可能命中。
  3. **时序侧信道**：`SELinux上下文访问时序异常`、`SELinux策略查询环境异常`；`selinux_hide` 的 hook 路径可能造成冷/热路径差异。
- 15:50 截图只显示“第三方环境 / 风险”，没有子证据；**必须在真机展开该项**才能知道是上述哪一条（或多条）。本轮不盲改 SELinux 内核策略/钩子。

**真机取证重点**（见第 6 节）：展开条目记录证据串；同时抓取 app 视角与 root 视角的 `/sys/fs/selinux/status`、`access`、`policyvers`、`/proc/self/attr/*`、`/sys/fs/selinux/avc/*`、`dmesg`/`logcat` 中的 AVC；并检查策略中是否含 `xecpro`/`ksu` 类型。

### 2.4 检测到设备Soter服务异常（`soter_service` #295）

**Maple 侧**：

- 类 `Lcom/maple/detect/core/L8` 负责 Soter 检查，证据串包括：
  - `Soter 服务不可用`、`安全密钥准备失败`、`安全签名会话建立失败`、`设备缺少预期的 Soter 服务与可用生物认证`；
  - `设备安全认证环境不可信 疑似解锁设备`；
  - `安全密钥匹配已知中继的 UID 0 ASK 公钥`、`安全密钥使用已知远端设备标识`、`安全密钥使用已知固定公钥`、`安全密钥返回全零设备标识`、`安全密钥返回全零签名`；
  - `原厂安全服务停止时仍返回签名会话`、`安全密钥计数异常`、`两类安全密钥的设备标识不一致`、`安全密钥所属应用与当前应用不一致`。
- 另在 Soter 包装类 `Lv1/d`/`Lv1/i` 中出现“the device behind OhMyKeymint's default Soter relay”“the stock vendor.soter service was stopped…”等证据文本。也就是说，3.5.2 已把**已知 Soter 中继/固定密钥/全零密钥/停原厂服务**列为指纹。

**XEC 侧与可能原因**：

- 当前内置运行期引擎是 **Oh My Keymint 1.3.0-7742865**（`third_party/OhMyKeymint/module`，`module/daemon`、`keymint`、`inject`），载体是 `tricky_store` + `TA_enhanced`；内置链路**没有 Soter relay**。`third_party/OhMyKeymint/UPSTREAM.md` 明确写着“不修复厂商 RPMB/SOTER”。
- 因此该项命中优先考虑：
  1. **设备/环境真实状态**：解锁 bootloader 后，厂商 Soter TA 的安全认证/密钥准备可能确实失败，Maple 报“设备安全认证环境不可信 疑似解锁设备”或“Soter 服务不可用”。这不是引擎能“修”的硬件/厂商状态；
  2. **残留的旧 TEE 引擎/模块**：15:03 截图旧闸门已报“已有其他 TEE 伪装引擎在运行”，可能设备上同时装了旧 TEESimulator-RS/TrickyStore 或旧 OMK；TEESimulator-RS 仓库里有 `SoterProcessSupervisor`/`SoterServiceInterceptor`（固定中继、`TEESIM-SOTER-0001` 等），容易命中 3.5.2 的已知中继/固定公钥证据；
  3. 旧版 XEC 或其它模块把 `soterserver` 停了却在返回会话。
- 当前分支移除 foreign TEE 跳过只保证“不再因为检测到别的引擎而跳过 keybox”，**并不会卸载/停用另一套引擎**。若两套并存，TEE/Soter 都可能继续报。
- **不建议**添加 Soter relay 来“消项”：3.5.2 明确对中继/固定公钥/全零密钥做指纹，伪造反而更易命中，也与“不修复厂商 SOTER”的边界冲突。

## 3. 15:28 TEE/证明项与 15:03 Keybox 跳过

### 3.1 条目映射

| 15:28 显示 | 3.5.2 内部 ID / 类 | 说明 |
|---|---|---|
| Attestation 证书签名链 | `attestation_chain`（`LL1/E`/`LL1/y1`） | 逐级验证返回证书有效期与签名；链/根/叶异常时命中 |
| 证明与启动命令行不符 | `tee_secure_boot_mismatch` #308 | 证明里的 `deviceLocked`/`verifiedBootState` 与 cmdline/bootconfig 原始值直接比对；只有证明侧与命令行侧同源才能过 |
| TEE验证无效 | `tee_key_validity` | 生成证明密钥并核对签名能力/证明证书匹配；与 keybox/引擎实际签发链相关 |
| 硬件锁定状态 | `att_a02_device_locked` #144 | 读 RootOfTrust(704) 的 `deviceLocked` |
| 证书链逐级验签 | `att_a05_chain_verify` #147 | 逐张验签 + 有效期 + 链顶是否重签 |
| Widevine设备ID读取 | `drm_unique_id` #170 | 读取 deviceUniqueId，与 Key Attestation 环境交叉 |
| Widevine与TEE交叉验证 | `drm_level` #169 | Widevine 安全级别 vs Key Attestation 硬件级别 |

**注意**：3.1.1 的 `TEE验证状态异常`（`attestation_root_of_trust`）在 3.5.2 中不再是这个显示名；截图里的“TEE验证无效”对应 `tee_key_validity`，排查时不要混用 ID。

### 3.2 与 Keybox 旧跳过提示的关系

- 15:03 的“已有其他 TEE 伪装引擎在运行，已跳过”来自 `_gate_foreign_tee`（扫描 keymint 的 exe 路径与 `/data/adb/modules/*/module.prop`）。它在 15:03 已经认为存在另一套 TEE 引擎/模块。
- 15:28 的 TEE/证明项与“keybox 被跳过或链不可用”是同一类症状的两端：
  - keybox 被跳过 → 引擎仍可能用旧箱/内置箱或回退到真实 TEE；
  - 证明侧 `deviceLocked=false` 与已伪装成 locked 的 cmdline 不一致 → `tee_secure_boot_mismatch`、`att_a02`、`att_a05`、`tee_key_validity` 一起红；
  - Widevine 交叉项通常跟随证明链/安全级别异常。
- 当前分支 `d4854891` 已移除该跳过逻辑；`manager` 和 `engine-gate.sh` 的旧文案/死字符串也已在第 5 节清理。`31462` 仍含旧逻辑，所以 15:03 截图不代表当前分支。
- 但**移除跳过不等于问题消失**：如果设备上真的并存另一套 TEE 引擎，两套注入仍会冲突；如果运行期选中的 keybox 仍是过期主箱（上游 Yurikey72 叶子 2026-12-01 已过期），`engineconf.sh` 的验机路由仍会判 off，检测工具会拿到真实 TEE。
- 2026-12-15 的镜像与随包检查：`yurikey` 与 `xec` 上传回读一致；上游主箱 Yurikey72 已过期，回退 Yurikey58 叶子 2030-09-26 仍可用。当前随包 `keybox.xml`/`keybox-omk.xml` 已是单箱回退箱（`check_keybox_freshness.py`：1 个 ecdsa,rsa 箱，1381 天），云端 `xec` feed 仍含过期主箱+回退箱；仍需在真机确认 `select_keybox_from_pool` 落到可用箱，且 `_route_decision` 不为 `off`。
- 当前内核侧 `bootstate` 默认开启，`51fb69ad` 把 `ksu_late_loaded`/`ksu_file_sid` 改名为 `xec_late_loaded`/`xec_file_sid` 以应对 3.5.2 的 kallsyms 新词条；`6e7d1cee` 强制关闭 safe mode。这些改动均未在真机复测。

## 4. 本轮已落地的代码质量优化

目标：清理引擎/Keybox 链路的死代码与过期文案，不改变预期行为，不碰 keybox 材料。

| 文件 | 清理内容 | 原因/验证 |
|---|---|---|
| `manager/app/src/main/res/values/strings.xml`、`values-zh-rCN/strings.xml` | 删除 `keybox_web_gate_foreign`；删除从未被 WebUI 消费的 `keybox_web_intro`；`settings_keybox_issue_summary` 由“三道闸”改为“两道闸” | 旧 foreign TEE 闸门已删；`gateForeign` 无消费者；`intro` 在 HTML/JS 中无 `data-label`；实际只剩 root + bootloader 两道闸 |
| `manager/app/src/main/assets/theme-text-keys.json`、`res/raw/theme_text_keep.xml` | 删除 `keybox_web_gate_foreign`、`keybox_web_intro` 两个键及 keep 引用 | 主题键表与资源定义保持一致；校验后无缺失键 |
| `manager/app/src/main/java/me/weishu/kernelsu/ui/webui/KeyboxWebUIActivity.kt` | `labels()` 仅保留 WebUI/JS 实际读取的字段（移除 `intro`、`saved`、`updated`、`latest`、`noCandidate`、`gateNoRoot`、`gateBoot`、`gateForeign`）；KDoc 改为两道闸 | 这些字段没有任何 `data-label` 或 `labels.*` 消费者；消息仍由 native `message` 生成 |
| `manager/.../KeyboxWebUIActivity.kt`、`KeyboxCloudIssue.kt`、`KsuCli.kt` | `status()` 移除 JS 未读取的 `feed`/`root` 字段；`Result.Installed` 移除未读取的 `source`；`KsuCli` 旧“三道墙”注释改为“两道闸” | 逐项核对 HTML/JS/调用方后确认无消费者；不改变签发逻辑 |
| `manager/app/src/main/java/me/weishu/kernelsu/ui/util/KeyboxGate.kt`、`KeyboxCloudIssue.kt` | 修正“只拦 root 和别的 TEE 正在跑”“三道闸”等过期注释/Kdoc，只保留当前 root + bootloader 语义 | 与 `engine-gate.sh`、UI 摘要一致 |
| `userspace/ksud/builtin/tricky_store/engine-gate.sh` | 删除已无调用的 `engine_gate_block_or_pass`；头注释从“三类状态”改为“两类”；删除第 3 节历史说明 | `engine_gate_block_or_pass` 全仓无调用；`engine_gate_check` 仍被 `post-fs-data.sh` 与 `service.sh` 使用 |
| `userspace/ksud/builtin/tricky_store/service.sh` | 只调用一次 `engine_gate_check` 并复用输出，避免首轮失败时重复执行 | 行为等价，少一次冗余探测 |
| `userspace/ksud/builtin/tricky_store/post-fs-data.sh` | 同步“免解锁/伪回锁”两类注释 | 与当前闸门一致 |
| `README.md`、`README_ZH.md` | 引擎优先重写；把“内置 TEESimulator-RS”改为真实的 OMK + TA_enhanced；补 OMK 上游署名；修正构建步骤顺序；加入 Maple 3.5.2 审查链接、最新发布与未发布分支边界 | 见原子事实核对：当前运行期引擎是 OMK；8 个 LKM / 7 个 GKI 镜像；正式版 `31462` |
| `server/gen_site.py`、`server/www/index.html` | 官网引擎优先改版、XECKernel Ultra 品牌、7 大 GKI KMI、动态最新版、清理过时文案 | 与 README/实际引擎对齐；生产生成器已同步，线上站点已更新并验证（31462、97 个 GKI 包、7 个 KMI） |
| `manager/.../strings.xml`、`HomeMiuix.kt`、`HomeSuki.kt` | 首页 TEE 引擎文案由“内置 · TEESimulator”改为“内置 · OMK”，与运行期引擎一致 | 用户可见引擎名必须与 OMK 载体一致 |
| `userspace/ksud/builtin/README.md`、`THIRD_PARTY_NOTICES.md` | 修正“当前内置 TEESimulator-RS / 1.2.6”旧描述：运行期 OMK 1.3.0-7742865，TEESimulator-RS 仅脚本/外部分发来源；内置树不落盘旧 TEESimulator 产物 | 合规与产品命名准确性；`check_license_matrix.py` 通过 |

**验证**：

- `bash -n` 通过：`engine-gate.sh`、`engineconf.sh`、`keybox-feed.sh`、`post-fs-data.sh`、`service.sh`。
- `theme-text-keys.json` 与 `resources/raw/theme_text_keep.xml` 解析通过；主题键在所有 `values*` 资源中无缺失；`keybox_web_*` 字符串与主题键一致。
- Manager `:app:testDebugUnitTest`：`BUILD SUCCESSFUL`（仅既有的 deprecated statusBarColor/navigationBarColor 警告）。
- `scripts/test_kernel_regressions.py`：SELinux audit/context/view、avc_spoof、legacy supercalls、apatch_auth、SUSFS、manager_rescan 等全部 PASS。
- `scripts/test_tee_reliability.py`：16 项中 15 通过、1 项因本机无 native flock 跳过；`scripts/check_keybox_freshness.py` 通过（回退箱 1381 天）；`scripts/check_license_matrix.py` 通过；`scripts/check_server_secrets.py` 通过。
- 官网：本地预览与生产生成均成功；生产 `/apk/version.json` 为 31462；线上首页含 31462、7 个 KMI、97 个 GKI 包；新 APK 直链 HEAD 200 / 25,032,204 B。
- 未跑真机；以上均为离线/主机/线上静态验证。
- 说明：`shellcheck -x -S warning` 对 `local` 的 SC3043 等告警来自既有 POSIX sh 写法（Android mksh 支持 `local`），本轮未改动该约定。

**有意保留、未当死代码删除**：

- `third_party/TEESimulator-RS` 及其 Soter 代码：仍是 vendored 上游/外部分发模块来源，受 GPL-3.0 约束；不是当前内置运行期引擎，但不能按“未引用”删除。
- `keybox_web_gate_no_root`/`keybox_web_gate_boot` 字符串：仍用于 `KeyboxGate.Skip` 的 native 消息；只删了未消费的 JSON labels 字段。
- `keybox_web_saved`/`updated`/`latest`/`no_candidate` 等字符串：仍由 native 消息使用，不能因删 labels 字段而删资源。
- 安全模式相关分支：`ksu_is_safe_mode()` 强制返回 false 是产品策略开关。原先调用它的 `partition_guard.c` 已于 2026-12-16 随分区保护功能整体下线并删除（见 `docs/project-review-2026-12-16.md`）。
- TEESimulator-RS 的 Soter relay 代码保留在 vendor 树，但**未接入内置引擎**；不要为了消 Soter 项重新启用它（见 §2.4）。

## 5. 更广的死代码/无用代码审计结论

本轮没有做全仓大规模删除，原因：Kotlin/Compose、Rust `rust-embed`、shell `source`、Kernel 符号导出/测试存在大量动态引用，误删风险高。已做的高置信核对：

1. **主题/字符串**：`theme-text-keys.json` 1,420 个键，全部能在 `manager/app/src/main/res/values*/` 找到定义；`keybox_web_*` 26 个字符串全部有引用（native 或 WebUI）。删除的 `keybox_web_gate_foreign`/`keybox_web_intro` 是唯一无消费者的两个。
2. **Keybox WebUI labels**：HTML 的 `data-label` 与 JS 的 `labels.*` 逐项核对，未消费字段已清；保留字段全部有消费者。
3. **engine-gate.sh**：函数调用图确认 `engine_gate_block_or_pass` 仅定义、无调用，已删；其余 `_gate_*`/`engine_gate_check` 均被本模块脚本调用。
4. **脚本调用点**：`engine_gate_check` 被 `post-fs-data.sh`/`service.sh` 调用；`engine-gate.sh` 被两处 `source`；均已复核。
5. **文档/注释过期**：代码中不再残留 `gate_foreign`/`gateForeign`/`keybox_web_gate_foreign`/`keybox_web_intro`/`engine_gate_block_or_pass`/“三道闸”/“别的 TEE 在跑”等字样（历史文档 `docs/` 中的旧记录保留为历史证据，不在本轮全部改写）。

后续若要继续“无死代码”清理，建议以编译告警（Kotlin unused / clippy / shellcheck）和调用图逐文件确认，优先处理 engine/keybox/manager 之外的历史兼容分支，不要一次性删除 vendored 上游或动态加载代码。

## 6. 真机复测清单（设备恢复后按顺序执行）

> 前置：先构建包含当前分支 `d4854891`/`6e7d1cee`/`51fb69ad`/`10cc2ade` 的测试包；**不要用 31462 复测旧行为**。只保留一套 TEE 引擎；先备份 boot/keybox。

1. **单一引擎**：
   - `ps -A | grep -iE 'keymint|teesim|soter'`；对每个命中读取 `readlink /proc/<pid>/exe`，确认只有 `/data/adb/tricky_store/engine/...` 或厂商原生 keymint；
   - 检查 `/data/adb/modules/` 是否有旧 TEESimulator/TrickyStore/其他 keybox 模块；禁用/移除后重启；
   - 确认没有旧 Soter relay（尤其曾装过 TEESimulator-RS 的设备）。
2. **Keybox 页**：
   - 打开设置 → Keybox 签发：不再出现“已有其他 TEE 伪装引擎…”；记录引擎状态、`fallback`、箱子 sha、天数、写入目标；
   - `ta-enhanced keybox health`；确认随包/选中的是可用箱（Yurikey58，叶子 2030-09-26），而不是云端池里已过期的 Yurikey72；
   - 确认 `fallback=false`、`injector.toml` 的 scoop 含检测工具、`.keybox-feed.status` 正常。
3. **TEE/证明链（15:28 项）**：
   - 检查 `/proc/bootconfig`、`/proc/cmdline`、`getprop` 的 `verifiedbootstate/device_state/flash.locked` 与证明声明一致；
   - 复测 Maple 的 `attestation_chain`、`tee_secure_boot_mismatch`、`tee_key_validity`、`att_a02/a05`、Widevine 两项；
   - 若仍有红项，导出该项证据串与 `ta-enhanced keybox validate`、`engine` 日志。
4. **SELinux（`selinux_integrity`）**：
   - 展开 Maple 项，**记录具体命中证据**（如 `KernelSU策略类型`、`SELinux审计记录泄露`、`SELinux状态页数据异常`、`SELinux策略查询异常` 等）；
   - 抓取：`getenforce`；app/isolated 视角的 `/sys/fs/selinux/status`、`/sys/fs/selinux/access`、`policyvers`、`/proc/self/attr/current`；root 视角对照；`/sys/fs/selinux/avc/*`；`dmesg | grep -i avc`；`logcat -b events | grep -i avc`；
   - 检查策略中是否存在 `xecpro`/KSU 类型（`sesearch`/`sepolicy-analyze`），确认 `selinux_hide` 覆盖范围。
5. **隐藏 UID（`hidden_uid`）**：
   - 展开条目并导出 native 协议/证据串；记录是 `getpriority` 还是 `setpriority` 侧、UID 0/1000/10000–19999 的返回值；
   - 在“仅内置引擎、无其他模块”的设备上复测；检查 `/proc/kallsyms` 是否有 `Fgetpriority`/可疑 UID hook 模块；确认当前 XEC 未 hook 这两个 syscall。
6. **Soter（`soter_service`）**：
   - 展开条目，记录是“服务不可用/密钥准备失败/签名会话失败/解锁环境/已知中继/固定密钥/全零密钥”中的哪一条；
   - 在单一引擎 + 无旧中继条件下复测；对照“关闭内置引擎、回到 stock”的 Soter 状态。若 stock 在解锁 BL 下同样失败，这是真实环境状态；不要用假 relay 掩盖。
7. **可疑应用**：
   - 展开记录命中包名；若非 `com.xecpro.kernel`，属于用户安装应用，记录即可；若命中自家包名，单独评估包名/规则（不要删检测规则）。
8. **回归**：
   - 春秋 Native Check、DuckDetector、KeyAttestation、银行类 App 抽样；
   - manager `:app:testDebugUnitTest`；`python scripts/test_kernel_regressions.py`；keybox freshness / tee reliability 脚本；`bash -n`。
9. **验证记录**：把每项“证据串 + 设备状态 + 构建号”写回本文件或新开 `docs/maple-3.5.2-revalidation.md`；没有真机记录前，不把上述项标记为已修复。

## 7. 优先级

1. **P0（引擎）**：确认单一 TEE 引擎、清理旧模块/中继；确认可用 keybox 与 `fallback=false`；复测 TEE/证明链与 Soter。15:03 的旧跳过提示已在当前分支修复，但 31462 不含。
2. **P1（SELinux/UID）**：拿到 `selinux_integrity` 与 `hidden_uid` 展开证据后，按证据修；不要盲加 hook/伪造 Soter relay。
3. **P2（应用与产品）**：处理“可疑应用”命中包名；评估是否需要在 release note 说明 Soter/解锁设备边界。
4. **P3（发布）**：真机通过后再把当前分支发成新版本，并同步官网/`version.json`。
