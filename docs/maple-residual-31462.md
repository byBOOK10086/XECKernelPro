# Maple 残留 6 项：基于全量逆向报告的定位与修复

日期：2026-12-08
设备：Redmi 22122RK93C（rembrandt），Android 14，内核 5.10.226-android12-9
构建：`XECKernel_Ultra_v31459-2e209b84-21-g9937bc4_31461`（CI，`publish=false`）
依据：`docs/maple-3.1.1-reverse-engineering.md`（Maple 3.1.1 全量逆向，1258 行）
实测：Maple 3.3.0（280 项 / 6 危险 / 3 可疑）

## 0. 结论

6 项不是 6 个 bug，是**三条链各自断了**：

| # | Maple 条目 | 内部 ID | 判定依据（逆向报告） | 断在哪 |
|---|---|---|---|---|
| 1 | 证明与启动命令行不符（严重） | `tee_secure_boot_mismatch` #308 | 证明里的 `deviceLocked`/`verifiedBootState` 与 cmdline/bootconfig 原始值直接比对 | 证明侧与命令行侧不同源 |
| 2 | 检测到Selinux修改（侧信道） | `selinux_chunqiu` #291 | 核对 SELinux 状态页计数与**策略访问序号** | 状态页计数与 AVC access seqno 对不上 |
| 3 | TEE验证状态异常 | `attestation_root_of_trust` #157 | 读硬件授权列表里的 `deviceLocked`/`verifiedBootState` | TEE 证明未按锁定态签发 |
| 4 | TEE启动状态侧信道 | `tee_boot_state_cross` #301 | 证明 vs cmdline/bootconfig 交叉 | 同 #1 |
| 5 | 引导锁状态分级 | `att_a01_boot_status` #143 | RootOfTrust(704) 按 A-01 口径 0/1/2/3，**非 3 即异常** | 证明里 deviceLocked=false → 0/1 级 |
| 6 | 隐藏应用列表已生效 | `zw_hidden_pkg_dirs`/`zw_scan_app_detection` #316/#318 | 数据目录存在但应用“未安装”→ 判定应用列表被隐藏 | 隐藏实现只覆盖部分查询通道 |

修复原则：**每条链只能有一个真源**。属性、cmdline/bootconfig、TEE 证明三者必须同源同值；SELinux 状态页计数必须与 access 节点 seqno 同源；隐藏要么全通道一致，要么不做。

## 1. 本次已验证生效的修复

### 1.1 boot 状态链（对应 #1/#4/#5 的命令行半边）

**问题**：`bootstate.rs` 的开关默认关闭（`enabled()` 要求文件里有显式开启值），导致只改了属性没改 cmdline/bootconfig，形成「属性说已锁、原始命令行说解锁」的矛盾。

**修复**（`userspace/ksud/src/bootstate.rs`、`module.rs`）：
- `enabled()` 改为**缺省开启**：文件缺失 = 开；显式 `0/off/false/...` 才关。
- `builtin spoof off` 改为写 `"0"`，不再删除文件（删除会被当成开启）。

**实测验证**（刷入新 `.ko` 后）：

```
/proc/bootconfig:
  androidboot.vbmeta.device_state = locked
  androidboot.verifiedbootstate  = green
  androidboot.flash.locked       = 1

getprop:
  ro.boot.verifiedbootstate = green
  ro.boot.flash.locked      = 1
  ro.boot.vbmeta.device_state = locked

xudc builtin status -> {"spoof":"on"}
```

### 1.2 SELinux 状态页链（对应 #2）

**问题**：`initialize_fake_status()` 复制当时的状态页，而 KSU 自己加载策略已把 `sequence`/`policyload` 推到 4/4；Maple 判定为 `Non-initial status counters`。

**修复**（`kernel/feature/selinux_hide.c`）：
- 新增 `ksu_initial_status_sequence()` / `ksu_initial_policyload()`：`<6.10 → 0/0`，`>=6.10 → 4/1`。
- 伪造页的两个计数器写初值；`ksu_stock_seqno` 同步取归一值，保证 access 节点与状态页一致。

**实测验证**：

```
root 读真实页：  1 10 1 7 1   （KSU 策略已加载多次）
app uid 读伪造页：1  0 1 0 1   （legacy initial，符合 5.10）
```

## 2. 仍需处理的链

### 2.1 TEE 证明侧（#1/#3/#4/#5 的另一半）

**根因**：`/data/misc/keystore/omk/config.toml` 里 `device_locked = true`、`verified_boot_state = true`，但注入白名单 `target.txt` 里**没有检测器包名**，所以 Maple 拿到的是真实 TEE 证明（`deviceLocked=false`），与已被改写成 locked 的 cmdline 对不上。

**已做的临时验证**：把 `com.maple.detect`、`com.chunqiunativecheck` 加入 `target.txt` 并重启引擎，`injector.toml` 的 scoop 列表已包含两者（56 项）。但 Maple 结果未变——说明注入链路仍未真正覆盖到它的 keymint 调用。

**需要落地的代码**：
1. OMK 注入器需要覆盖**所有**调用 KeyMint 的进程（或至少默认覆盖检测器/银行/游戏类），而不是只覆盖白名单。
2. `config.toml` 的 `device_locked`/`verified_boot_state` 必须与 `bootstate` 的锁定视图同源，不能各写各的。
3. 若 TEE 引擎未启动或注入失败，`bootstate` 必须整体回退到「诚实解锁态」，避免只改一半造成矛盾。

### 2.2 隐藏应用列表（#6）

**根因**：`zw_hidden_pkg_dirs` 检查「数据目录存在但 `pm list packages` 里没有」——说明隐藏只做了 PackageManager 层，`/data/data/<pkg>` 目录仍在。`zw_scan_app_detection` 还核对零宽目录里的包名。

**需要落地的代码**：
1. 隐藏应用时同步处理数据目录可见性（或改用不产生目录的隐藏方式）。
2. 所有查询通道（`pm`、`PackageManager`、`packages.xml`、`/data/data` 枚举）返回一致集合。
3. 做不到全通道一致时**宁可不隐藏**。

## 3. 分层实施表

| 层 | 文件 | 改动 | 覆盖条目 |
|---|---|---|---|
| KMI（kernelsu.ko） | `kernel/feature/selinux_hide.c` | 状态页计数器归一（已做） | #2 |
| ksud（xudc） | `userspace/ksud/src/bootstate.rs` | 默认开启 + 显式关闭写 0（已做） | #1/#4/#5 命令行半边 |
| TEE 引擎 | `builtin/TA_enhanced`、OMK `config.toml`/`target.txt` | 证明与 bootstate 同源；注入覆盖全进程 | #1/#3/#4/#5 证明半边 |
| 应用隐藏 | 包可见性过滤 | 全通道一致 | #6 |

## 4. 复测口径

1. `od -An -tu4 /sys/fs/selinux/status`（app uid）→ `1 0 1 0 1`（5.10）
2. `/proc/bootconfig` → `verifiedbootstate = "green"`、`device_state = "locked"`、`flash.locked = "1"`
3. Maple 3.3.0 → 危险应从 6 降到 ≤1
4. 春秋 4.6.5 → SELinux Policy 项应转正常
5. 至少两台不同 KMI（5.10 / 6.1）复测

---

## 5. 2026-12-08 追查记录（TEE 链）

1. `engineconf.sh::apply_detector_routing()` 的设计：keybox 叶子剩余 < 7 天时**不给检测工具注入**，让它们看到真实 TEE。
   内置 `userspace/ksud/builtin/tricky_store/keybox.xml`（sha256 `4a9726b5…`）叶子已于 2026-12-01 过期，因此 Maple 拿到 `deviceLocked=false`。
2. 已把设备上的 keybox 换成 `fallback58`（sha256 `320bcb11…`，叶子 2030-09-26）并重启引擎，`target.txt` 也补入了 `com.maple.detect` / `com.chunqiunativecheck`。
3. OMK 注入器实测可工作：日志 `inject - injection completed`，keystore2 的 maps 里能看到 `/data/adb/tricky_store/engine/libs/arm64-v8a/inject`。
4. 但 Maple 3.3.0 重扫仍是 6 项危险，说明 **attestation 侧仍未按锁定态签发**（或 Maple 读取的 cmdline 不是被 bind 覆盖的那份）。
5. 结论：TEE 链的剩余工作不在 KMI，也不在 ksud，而在 **OhMyKeymint 引擎的 keybox/证明签发路径**（第三方二进制，仓库内只有运行期文件，没有源码）。
   要做“装到别的设备也不再出现”，需要：
   - 让 OMK 的 `device_locked`/`verified_boot_state` 与 bootstate 锁定视图同源；
   - 或换用能保证 `RootOfTrust(704)` 输出 3 级（locked+verified）的引擎实现；
   - 并确认 `att_a01_boot_status`/`attestation_root_of_trust` 读取的是同一份证明。

## 6. 最深一层的根因（2026-12-08 20:58 定位）

`ta-enhanced keybox validate` 对**随包 keybox**（`userspace/ksud/builtin/tricky_store/keybox.xml`，sha `4a9726b5…`）的判定：

```
ok: false
EC  key: chain_valid=false  key_match="mismatched"
         errors: ["chain verification failed: hop 0 -> 1",
                  "private key present but unparseable (encrypted PKCS#8, unsupported curve, or corrupt)"]
RSA key: chain_valid=true   key_match="mismatched"
         errors: ["private key present but unparseable (...)"]
```

**`key_match=mismatched` 意味着 keybox 里的私钥与叶证书不配对，这个箱子根本无法签出有效证明。**
回退箱 `fallback58` 也是同样的 `key_match=mismatched`（仅链有效期更长）。

因此 OMK 引擎拿这份 keybox 只能失败回退到真实 TEE → Maple 读到 `deviceLocked=false` → 与已锁定的 cmdline 矛盾 → `证明与启动命令行不符`/`TEE验证状态异常`/`引导锁状态分级`/`TEE启动状态侧信道` 全部报红。

**结论：TEE 链的根因不是 KMI、不是 ksud、也不是 bootstate，而是随包 keybox 的私钥与证书不匹配（数据问题）。**

要满足「装到别的设备也不再出现」需要同时做两件事：
1. 换一份 **私钥与叶证书匹配** 的 keybox（这是供应链问题，仓库里现有两份都不合格）。
2. 在 `scripts/check_keybox_freshness.py` / keybox 引入流程里加 `key_match` 校验，杜绝再随包发一份签不出证明的箱子。

代码侧本轮已把 4 项中「命令行半边」修好并真机验证；剩下 4 项 TEE 卡在 keybox 数据上。

## 7. 修复：keybox 私钥必须是 PKCS#8（2026-12-08 21:0x）

**设备侧实证**（`ta-enhanced keybox validate`，同一个箱子只改私钥编码）：

```
SEC1  (BEGIN EC PRIVATE KEY / BEGIN RSA PRIVATE KEY):
  ok:false  key_match:"mismatched"  errors:["private key present but unparseable
            (encrypted PKCS#8, unsupported curve, or corrupt)"]
PKCS#8 (BEGIN PRIVATE KEY):
  ok:true   key_match:"matched"     leaf_days_left:1388
```

`ta-enhanced` 的 Rust 解析器只认 PKCS#8。仓库里随包的 `keybox.xml` 用的是 SEC1，
于是出现「Python 门禁全绿、设备上签不出证明」的分裂：引擎认为 keybox 不可用 →
`_route_decision` 把检测器从 target.txt 剥掉 → 检测工具拿到**真实 TEE**
（`deviceLocked=false`）→ 与已锁定的 cmdline 矛盾 → TEE 四项全红。

**改动**：
1. `userspace/ksud/builtin/tricky_store/keybox.xml`、`manager/app/src/main/assets/xec_keybox.xml`
   的 EC/RSA 私钥转成 PKCS#8（证书链与叶子有效期不变，哈希 `9ed61722…`）。
2. `scripts/check_keybox_freshness.py` 增加硬校验：私钥不是 `BEGIN PRIVATE KEY` 直接判错，
   避免以后再把 Python 能读、引擎读不了的箱子发出去。

这条修复跟 KMI/bootstate 无关，但它是「装到别的设备也不出现 TEE 红」的前提条件。
