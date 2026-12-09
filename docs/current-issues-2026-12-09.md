# XECKernelPro 当前问题清单（详细版）

日期：2026-12-09
设备：Redmi 22122RK93C（rembrandt），Android 14，内核 5.10.226-android12-9
管理器：`v31459-2e209b84-27-g728421a`（CI 构建，versionCode 31461）
内核侧：LKM，`xudc 31459-2e209b84-27-g728421a (uapi: 7)`，SELinux 域 `u:r:xecpro:s0`
检测器：Maple 3.3.0、春秋 Native Check 4.6.5

---

## 一、总览：当前检测结果

### Maple 3.3.0：271 项 / 263 完美 / 3 可疑 / **5 危险**

| # | 项目 | 级别 | 分类 | 状态 |
|---|---|---|---|---|
| 1 | Attestation证书签名链 | **严重** | 环境状态 | 未解决 |
| 2 | 检测到TEE伪装模块 | **严重** | 第三方环境 | 未解决 |
| 3 | 检测到Selinux修改（侧信道） | 风险 | 第三方环境 | 未解决 |
| 4 | 隐藏应用列表已生效 | 风险 | 第三方环境 | 未解决 |
| 5 | TEE验证无效 | 风险 | 协议异常 | 未解决 |

### 春秋 4.6.5：6 项异常

1. USB 调试已开启（`adb_enabled=1`）—— 测试环境项
2. MT管理器(MT2文件夹)/异常文件 —— 历史残留
3. 风险应用 `me.weishu.kernelsu` —— 旧 KernelSU 管理器残留
4. **检测SELinux Policy时发现可疑问题** —— 真问题
5. Bootloader 解锁 —— 真实硬件状态
6. 启动状态异常

春秋给出的 SELinux 具体证据（`4.6.5` 可展开详情）：

```
检测到可疑 SELinux 上下文/规则关键词：
  access seqno
  system_server execmem
  zygote -> adb_data_file search
```

---

## 二、已彻底解决的问题（本轮及之前修复，真机验证）

### 2.1 boot 状态链矛盾（原 Maple 唯一「严重」项）

**原现象**：Maple 报「证明与启动命令行不符」（`tee_secure_boot_mismatch` #308），交叉验证证明声明的 `deviceLocked` 与 cmdline/bootconfig 原始值。

**根因**：`bootstate.rs` 的开关 `enabled()` 默认关闭（要求文件里有显式开启值），导致只改了属性没改 cmdline/bootconfig：
- 属性：`ro.boot.verifiedbootstate=green`（已伪装）
- bootconfig：`androidboot.verifiedbootstate = "orange"`（真实值，未伪装）

**修复**（`userspace/ksud/src/bootstate.rs`、`module.rs`）：
- `enabled()` 改为**缺省开启**：文件缺失 = 开，显式 `0/off/false/...` 才关
- `builtin spoof off` 改为写 `"0"`，不再删除文件（删除会被当成开启）

**真机验证**：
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

**结果**：该项及依赖它的 `TEE启动状态侧信道`、`TEE验证状态异常`、`引导锁状态分级` 共 4 项从 Maple 消失。

### 2.2 SELinux 状态页计数器被污染

**原现象**：Maple 报「检测到Selinux修改（侧信道）」（`selinux_chunqiu` #291），核对状态页计数与策略访问序号。

**根因**：`initialize_fake_status()` 复制运行期状态页，而 KSU 自己加载策略已把 `sequence`/`policyload` 推到 4/4，Maple 判定为 `Non-initial status counters`。

**修复**（`kernel/feature/selinux_hide.c`）：
- 新增 `ksu_initial_status_sequence()` / `ksu_initial_policyload()`
- `<6.10 → 0/0`，`>=6.10 → 4/1`
- 伪造页计数器写初值，`ksu_stock_seqno` 同步取归一值

**真机验证**：
```
root 读真实页：  1 10 1 7 1
app uid 读伪造页：1  0 1 0 1   ← legacy initial，正确
```

**注意**：Maple 的 `selinux_chunqiu` 仍报（见 3.3），说明它还有别的判据。

### 2.3 keybox 私钥格式（引擎读不了 SEC1）

**原现象**：Python 门禁全绿，设备上 `ta-enhanced keybox validate` 报 `key_match: "mismatched"`。

**根因**：`ta-enhanced` 的 Rust 解析器只认 **PKCS#8**（`BEGIN PRIVATE KEY`），而随包 keybox 用的是 SEC1（`BEGIN EC PRIVATE KEY` / `BEGIN RSA PRIVATE KEY`）。

**实证**（同一个箱子只改私钥编码）：
```
SEC1：  ok:false  key_match:"mismatched"
        errors:["private key present but unparseable (encrypted PKCS#8, ...)"]
PKCS#8：ok:true   key_match:"matched"   leaf_days_left:1388
```

**修复**：
- `userspace/ksud/builtin/tricky_store/keybox.xml`、`manager/app/src/main/assets/xec_keybox.xml` 私钥转 PKCS#8
- `scripts/check_keybox_freshness.py` 增加硬校验：私钥不是 `BEGIN PRIVATE KEY` 直接判错

### 2.4 检测器默认覆盖

`userspace/ksud/builtin/tricky_store/target.baseline.txt` 补入 `com.maple.detect`、`com.chunqiunativecheck`，避免新装机检测工具拿到真实 TEE 证明。

---

## 三、未解决的问题（逐项详述）

### 3.1 Attestation证书签名链（严重 · 环境状态）

**Maple 内部 ID**：`att_a05_chain_verify` / `attestation_chain`（逆向报告 L599、L1360）

**判定逻辑**（逆向报告原文）：
> 逐级验证返回证书有效期与签名；校验叶证书 → 中间证书 → Google 根证书；锚点缺失即 `attestation_anchor_missing`。

**当前状态**：
设备上的 keybox 已通过验证（`ok: true`、`chain_valid: true`、`root_type: google_rkp`），但 Maple 仍报。

**已知的关键事实**：
1. 随包 Yurikey58 箱子的 **EC 链是断的**（`chain_valid: false`、`chain_len: 3`、`hop 0→1` 验签失败），只有 RSA 链完整（`chain_len: 4`）
2. 我成功构造了一份 **EC 链完整的 RPK 箱子**（来自 `evoker.qzz.io` 的 `evokerrkey67`，叶子 2026-12-16 到期），设备验证通过：
   ```
   ok: true
   leaf_days_left: 6
   chain_valid: true
   root_type: google_rkp
   key_match: matched
   ```
3. 但换上这份后 Maple 结果**没有变化**（仍 5 项）

**推测原因**：
- Maple 可能对证书链的**中间证书数量/顺序**有严格要求（我们的箱子是 4 段：leaf → Droid CA3 → Droid CA2 → Key Attestation CA1）
- 或它检查的是 `attestationApplicationId` 里的 OS patch level 与系统属性是否一致（`att_a03_patch_level`）
- 或叶证书的 `KeyUsage` / `KeyPurpose` 与授权列表不符

**下一步需要做的**：
1. 抓取 Maple 实际请求到的 attestation 证书链原文（可通过 hook `KeyStore.getCertificateChain` 或抓 keystore2 日志）
2. 逐字段比对：链长、每段 subject/issuer、KeyUsage、attestationApplicationId、patch level
3. 对照逆向报告 §4.8.2 的 9 个子项逐条核验

---

### 3.2 检测到TEE伪装模块（严重 · 第三方环境）

**Maple 内部 ID**：`tee_module`（逆向报告 L1327）

**判定逻辑**：
> 检查硬件证明、密钥授权与证书读写中的伪装特征。

**相关的兄弟条目**（逆向报告 §4.8.3，共 14 项）：
| 条目 | 检测逻辑 |
|---|---|
| `tee_placeholder_keymint` | 声明 TEE/StrongBox 级却返回软件级证明 |
| `tee_module_hash_semantics` | KeyMint 4 级证明必须有 `MODULE_HASH`，缺失/长度异常即判 |
| `tee_device_identifiers` | 未请求 ID 证明却携带 SERIAL/IMEI/MEID 标签 |
| `tee_keyusage_purpose` | 叶证书 X.509 `KeyUsage` 与授权列表 `KeyPurpose`(tag 1) 比对 |
| `tee_sigalg_issuer` | 叶证书签名算法与签发者公钥算法一致性 |
| `tee_creation_time_semantics` | 密钥创建时间与证明时间语义（模拟器常为固定时间） |

**当前使用的引擎**：OhMyKeymint（OMK）1.3.0-7742865，源码在 `third_party/OhMyKeymint/src`（Rust）。

**为什么这是难点**：
- 这是对「模拟 KeyMint 实现」的**行为指纹**检测，不是数据问题
- 要修必须改 OMK 的 Rust 源码，重新交叉编译（`cargo ndk`），再走 CI 出包
- 涉及：`src/keymaster/keymint_device.rs`（`SetBootInfo` / `SetAdditionalAttestationInfo`）、`src/plat/vbmeta.rs`（`resolve_vb_key` / `compute_vbmeta_public_key_digest`）

**已确认的配置**（设备 `/data/misc/keystore/omk/config.toml`）：
```toml
[trust]
boot_patchlevel = "auto"
device_locked = true
os_patchlevel = "auto"
os_version = "auto"
security_patch = "auto"
vb_hash = "auto"
vb_key = "auto"
vendor_patchlevel = "auto"
verified_boot_state = true
```

配置本身是对的，问题在实现行为。

---

### 3.3 检测到Selinux修改（侧信道）（风险 · 第三方环境）

**Maple 内部 ID**：`selinux_chunqiu` #291

**判定逻辑**：
> 核对 Selinux 状态页计数与策略访问序号。

**已修部分**：状态页计数（见 2.2），真机验证 `1 0 1 0 1`。

**未修部分**：**策略访问序号**（access seqno）。逆向报告 §4.4.2 说明这项通过「查询行为/耗时/返回形态」推断策略是否被篡改：

- 依赖 `SelinuxPolicyOracleService`（独立进程）
- `nativeProbeSelinuxStatusAbiIsolated`、`nativeProbeSelinuxAttrTimingIsolated`、`nativeProbeSelinuxProcAttrIsolated`、`nativeProbeSelinuxStatusPageIsolated`
- `nativeProbeSidtabConsistency(Isolated)` —— 枚举 sidtab 条目一致性

**春秋的对应证据**（更具体）：
```
access seqno
system_server execmem
zygote -> adb_data_file search
```

这三条是春秋在**导出当前 policy 后搜索关键词**得到的。我们的 `kernel/selinux/rules.c` 确实注入了：
```c
static const char * const audit_targets[] = {
    "domain", "selinuxfs", KERNEL_SU_FILE, "adb_data_file", "binderfs_logs",
};
```
`adb_data_file` 出现在 policy 里 → 被春秋/Maple 抓到。

**下一步需要做的**：
1. 从 `rules.c` 移除或改名 `adb_data_file` 这个可识别关键词（改用通用属性或运行时解析）
2. 处理 `system_server execmem` 规则（可能来自 KSU 的 `ksu_allow(db, KERNEL_SU_DOMAIN, ALL, ALL, ALL)`）
3. 核对 access 节点的 seqno 是否与状态页一致（`my_write_access` 已做，但可能还有别的读取路径）

---

### 3.4 隐藏应用列表已生效（风险 · 第三方环境）

**Maple 内部 ID**：`zw_hidden_pkg_dirs` #316、`zw_scan_app_detection` #318

**判定逻辑**：
> `zw_hidden_pkg_dirs`：检查黑名单应用数据目录是否存在但应用未安装（可能被隐藏应用列表隐藏）
> `zw_scan_app_detection`：核对零宽字符命名目录内列出的应用包名

**根因**：隐藏只做了 PackageManager 层，`/data/data/<pkg>`、`/data/media/<uid>` 等目录仍在。检测器直接遍历目录即可发现「目录存在但包不在列表」。

**下一步需要做的**：
1. 隐藏应用时同步处理数据目录可见性（改名/移动/权限），或改用不产生目录的隐藏方式
2. 所有查询通道（`pm list packages`、`PackageManager`、`packages.xml`、目录枚举）返回一致集合
3. **做不到全通道一致时宁可不隐藏** —— 隐藏的价值低于「不一致」被识别的代价

---

### 3.5 春秋的环境类异常（非代码问题）

| 项 | 处理方式 |
|---|---|
| USB 调试已开启 | 测试完成后关闭 `adb` 即可 |
| MT管理器(MT2文件夹)/异常文件 | 清理 `/sdcard/MT2` 等残留目录 |
| 风险应用 `me.weishu.kernelsu` | 卸载旧 KernelSU 管理器：`adb uninstall me.weishu.kernelsu` |
| Bootloader 解锁 | 硬件真实状态（`ro.boot.verifiedbootstate=orange` 底层），属性已伪装但 TEE 侧仍可能泄露 |

---

## 四、keybox 供应链问题（本次最重要的发现）

### 4.1 问题：找不到「根正确 + 链完整 + 未过期」的箱子

本轮验证过的所有候选：

| 候选 | 根 | EC 链 | 私钥 | 叶子有效期 | 可用 |
|---|---|---|---|---|---|
| 随包 Yurikey58 | Google Hardware | ❌ 断链（hop 0→1 失败） | ✅ | 2030-09-26 | ❌ |
| Yurikey72（上游 main/key） | Google RKP | ✅ 4 段 | ✅ | **2026-12-01 已过期** | ❌ |
| spectre-feed box-TAKR-47 | Google RKP | ✅ | ✅ | 2026-12-04 已过期 | ❌ |
| spectre-feed box-TAKR-48 | Google RKP | ✅ | ✅ | 2026-12-08 04:11 已过期 | ❌ |
| 用户提供的 keybox.xml（AOSP 软件根） | AOSP Test Root | ❌ | ✅ | 2030-04-26 | ❌ |
| 用户提供的 keybox(1).xml | ? | ? | ✅ | ? | ❌ XML 解析失败 |
| **evokerrkey67（本轮构造成功）** | **Google RKP** | **✅ 4 段** | **✅ matched** | **2026-12-16** | **✅ 可用** |

### 4.2 找到的箱子源

`wanghao12hhh/keybox-auto` 模块 → 上游索引 `https://evoker.qzz.io/keys.json`

索引里 63 份箱子，筛出 6 份「未过期 + 未吊销 + 链完整」：

| 文件 | 到期 | 根 | 评分 |
|---|---|---|---|
| `keys/faf7f0fa3dc2d5c0.xml`（evokerrkey67） | 2026-12-16 | Google RKP | 3 绿 / 0 红 |
| `keys/c84b1c81c5d9d965.xml`（68） | 2026-12-14 | Google RKP | 3 / 0 |
| `keys/07e58d4083a5f2f6.xml`（66） | 2026-12-14 | Google RKP | 3 / 0 |
| `keys/8cf1cbc6838f96c9.xml`（64） | 2026-12-13 | Google RKP | 3 / 0 |
| `keys/cf065189f28f11af.xml`（65） | 2026-12-13 | Google RKP | 3 / 0 |
| `keys/0a6df74a19646fce.xml`（63） | 2026-12-10 | Google RKP | 3 / 0 |

### 4.3 关键发现：ta-enhanced 的 XML 解析器有隐藏要求

**现象**：直接使用 evoker 的原始 keybox 文件 → `Error: keybox XML parse failed`

**排查过程**（全部试过，都失败）：
1. 原始文件直推 → parse failed
2. 私钥转 PKCS#8 → parse failed
3. 补 `encoding="UTF-8"` 声明 → parse failed
4. `</Certificate>` 与 `-----END CERTIFICATE-----` 同行 → parse failed
5. 整段 `<CertificateChain>` 替换 → parse failed
6. 逐个证书位置替换 → **全部能解析**（说明单个证书格式没问题）
7. 4 段链整体替换 → parse failed

**成功方案**：**必须使用现有工作箱子的外层结构**（`<AndroidAttestation>` + `<Keybox>` + `<Key algorithm>` 缩进格式），只替换内部的 `<PrivateKey>` 和 `<CertificateChain>` 内容。

构造脚本核心逻辑：
```python
# 1. 以能通过的工作箱子为骨架
work = open("userspace/ksud/builtin/tricky_store/keybox.xml").read()
new  = open("kb-new.xml").read()

# 2. 新私钥转 PKCS#8
npk = re.search(r"<PrivateKey[^>]*>.*?</PrivateKey>", new, re.S).group()
key = load_pem_private_key(...)
pem = key.private_bytes(..., PrivateFormat.PKCS8, ...)

# 3. 新证书链（4 段，用正确的正则只匹配 Certificate 元素）
ncerts = re.findall(r'<Certificate format="pem">.*?</Certificate>', nchain, re.S)

# 4. 替换进骨架
out = work.replace(work_privatekey, npk2, 1)
out = out.replace(work_chain, new_chain, 1)
```

**注意踩坑**：`re.findall(r"<Certificate[^>]*>...")` 会误匹配 `<CertificateChain>`，必须用 `<Certificate format="pem">` 精确匹配。

**验证结果**：
```
ok: true
leaf_days_left: 6
chain_valid: true
root_type: google_rkp
key_match: matched
（两个密钥条目都是 ok:true, matched）
```

设备路由：`on days=6-expiring root=google_rkp`

---

## 五、基础设施问题

### 5.1 网络：raw.githubusercontent.com 被重置

| 目标 | 状态 |
|---|---|
| `github.com` | ✅ 通 |
| `api.github.com` | ✅ 通 |
| `gh-proxy.com` | ✅ 通 |
| `raw.githubusercontent.com` 直连 | ❌ `WinError 10054` 连接重置 |

**影响**：
- `keybox_mirror.py all` 失败：`all mirrors failed for yurikey (fetch failed: https://raw.githubusercontent.com/Yurii0307/yurikey/main/key)`
- 需要走 `gh-proxy.com` 前缀

**建议**：把 `keybox_mirror.py` 的 mirror 列表里 `gh-proxy.com` 提到首位。

### 5.2 版本号

`version.properties` 当前 `versionCode=31461`。

`scripts/check_version_monotonic.py` 要求发布版必须 **> 已发布最大值**（当前最高是 `v31461-fb0b331f`），所以**下次发版必须 bump 到 31462+**。

本次 CI 构建用 `publish=false`，不触发该守卫。

### 5.3 构建链路

- 本地 debug 构建**不打包 KMI `.ko`**，必须走 CI 才有 `assets/kmi-modules/`
- CI workflow：`.github/workflows/build-xecpro.yml`，`workflow_dispatch` 输入 `publish=false`
- 已修复的守卫：`Theme editor catalog stays in sync`（新增字符串需重新生成 `theme-text-keys.json`）
- clippy 严格模式：`#![deny(clippy::all, clippy::pedantic)]`，任何 warning 都会 fail；`cargo fmt` 后必须 `git diff --exit-code` 通过

### 5.4 boot 打补丁的坑

`ksud boot-patch` 默认把输出写到当前工作目录，从 `/` 或只读目录执行会报：
```
Patch Error: write out new boot failed
Caused by: Read-only file system (os error 30)
```

**必须显式指定**：`ksud boot-patch -b /sdcard/boot.img --out /sdcard/Download --out-name patched.img`

---

## 六、修复优先级建议

| 优先级 | 项目 | 预估工作量 | 阻塞条件 |
|---|---|---|---|
| P0 | keybox 换新（4.3 的方案已跑通） | 已完成，需固化进仓库 | 箱子每 1~2 周过期，需要自动化 |
| P0 | keybox 自动刷新（用 gh-proxy + evoker 索引） | 1~2 小时 | 无 |
| P1 | SELinux 侧信道（3.3）：移除 `adb_data_file` 关键词 | 2~4 小时 | 需改 `kernel/selinux/rules.c` + 重新编译 |
| P1 | Attestation 证书链（3.1）：抓取实际链比对 | 2~4 小时 | 需 hook 或日志抓取 |
| P2 | TEE 伪装模块（3.2）：改 OMK Rust 源码 | 1~2 天 | 需 `cargo ndk` + CI |
| P2 | 隐藏应用列表（3.4）：全通道一致 | 1 天 | 需改 PackageManager hook |
| P3 | 环境清理（3.5） | 10 分钟 | 无 |

---

## 七、复现命令速查

```bash
# 设备状态
adb shell su -c 'cat /data/adb/tricky_store/.detector_route'
adb shell su -c '/data/adb/ksu/builtin/TA_enhanced/bin/arm64-v8a/ta-enhanced keybox health'
adb shell su -c '/data/adb/ksu/builtin/TA_enhanced/bin/arm64-v8a/ta-enhanced keybox validate'

# SELinux 状态页（root 真实值 vs app 伪造值）
adb shell su -c 'od -An -tu4 /sys/fs/selinux/status'
adb shell su -c 'su 10200 -c "od -An -tu4 /sys/fs/selinux/status"'

# boot 状态一致性
adb shell su -c 'cat /proc/bootconfig | grep -E "verifiedbootstate|device_state|flash.locked"'
adb shell getprop ro.boot.verifiedbootstate

# 引擎重启
adb shell su -c 'touch /data/adb/omk/restart.all'

# 获取新鲜 keybox
curl -s 'https://evoker.qzz.io/keys.json' | python -m json.tool
curl -o kb.xml 'https://evoker.qzz.io/keys/faf7f0fa3dc2d5c0.xml'

# 刷 boot
adb shell su -c '/data/adb/ksu/bin/ksud boot-patch -b /sdcard/boot.img --out /sdcard/Download --out-name patched.img'
adb reboot bootloader && fastboot flash boot_b patched.img && fastboot reboot
```

---

## 八、相关文档

- `docs/maple-3.1.1-reverse-engineering.md` —— Maple 3.1.1 全量逆向（1258 行，325 个检测条目）
- `docs/maple-residual-31462.md` —— 本轮修复的详细证据链
- 本文档 —— 当前所有未解决问题的完整清单
