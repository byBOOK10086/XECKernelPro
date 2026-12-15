# XECKernel Ultra 全项目审阅与优化方案（2026-12-16）

> 审阅基线：`codex/next-31455` @ `826262d2`（包含 `7c385b30`、`2ae9576c`、`db341699`、`13c1859e` 与 late-load 回归修复；对应远端 `b49c5130`，tag `v31464-b49c5130`）
> 范围：`kernel/`、`uapi/`、`userspace/`（ksud / ksuinit / builtin 脚本）、`manager/`（Kotlin + JNI）、`scripts/`、`server/`、`.github/workflows/`
> 方法：3 个只读子审阅（kernel / userspace / manager+CI）并行审查 + Lead 逐项复核 + 本轮两项紧急修复的回归测试 + 本地可执行守卫
> 边界：**无真机**；kernel C 代码本地不编译（由 CI 的 DDK/GKI job 编译，见 31464 run）；设备端行为以下文标注为准，不把静态结论当成真机通过。

---

## 0. 结论（先看这里）

**1）用户报告的“进安全模式后重启无限卡屏、更新到最新版甚至无法开机”指向分区保护（partition_guard）。** 该功能在 post-fs-data 末尾武装：把受保护分区块设备置只读、在块层拒绝原始写、并在文件层对受保护文件系统拒绝普通任务写入；同时依赖“音量下 2 秒”或“内核安全模式”作为救援。`31463` 合入的“强制关闭安全模式”（`6e7d1cee`）让 `ksu_is_safe_mode()` 恒为 false，音量下安全模式不再跳过武装，等于把最后的逃生通道也关掉了。用户要求**彻底下线分区保护**，本轮已把该功能从 kernel、UAPI、ksud、manager、测试、CI 中全部删除，并做了升级迁移：新版本启动时自动清除旧的 feature 8 启用意图和 strict 标记，**已开启的用户升级后默认关闭**。

**2）密钥签发页“请求失败”与 OMK 写入格式问题已修复（31463 / 31464）。**
- `31463`：写入链路原来只认一个写死的 `ta-enhanced` 路径（脚本/状态页却认 6 个候选）；失败统一吞成“请求失败”；“已是最新”只比较 carrier 不比较 OMK。
- `31464`：审阅发现内置/本地/用户导入候选的 EC 私钥是 PKCS#8，而 OMK 只接受带 named-curve 参数的 SEC1，原实现只删 RSA 不转格式，导致内置/本地候选“提示成功但 OMK 没更新”。现已补 PKCS#8→SEC1 转换、缺参数 SEC1 补全、算法属性归一化与 7 个单测。

**3）全项目审阅没有发现新的 P0；但存在一批 P1/P2 级风险**，主要集中在：
- shell 侧 keybox 的 seed/mirror 仍固定优先随包 `keybox-omk.xml`，与运行时选箱可能脱节（P1）；
- 用户自管箱子的“不可覆盖”承诺存在验证窗口竞态（P1）；
- 挂载态 `su_daemon` 同步处理连接，交互式 shell 会阻塞后续授权（P1）；
- 发布链路：口令经命令行传给 `apksigner` 且失败日志会回显（P1）；prerelease/debug 包可能进入“最新版”判定（P2）；`publish_site.py verify` 不校验 `version.json`（P2）；发布签名证书只打印不比对（P2）；
- 若干守卫存在“假通过/漏检”（P2），详见 §3。

---

## 1. 紧急修复：分区保护（partition_guard）整体下线

### 1.1 代码层面的失效路径（为什么卡屏/无法开机）

1. **武装点在最敏感的启动末段**：`userspace/ksud/src/init_event.rs` 的 post-fs-data 末尾调用 `init_partition_guard()`，只有 safe mode 才跳过；一旦 `.feature_config` 里残留 `partition_guard` 启用意图，之后每次正常启动都会重放武装。
2. **块层 `ALL_RAW` 无差别拒绝原始块写**：`kernel/feature/partition_guard.c` 的 `pg_block_write_denied()` 对非 zram/loop 的块设备一律拒绝写（且没有 kthread/pid1 豁免），`init`、`vold`、`modem`、`misc` 写入方、恢复/回滚路径都可能拿到 `EPERM`；`pg_update_ro_locked()` 还会对不可变分区改只读标志。
3. **文件层冻结依赖模式豁免**：`kernel/feature/partition_guard_files.c` 的 `pg_file_deny_allowed()` 只豁免 kthread 与 pid1；compatible 模式再豁免 root / manager / inode owner，strict 模式**不豁免任何调用方**。`/system`、`/vendor`、`/product`、`/` 等挂载点上一旦有系统服务不是 inode owner，就会持续收到 `EPERM`；strict 模式连 root 也拒。
4. **救援通道被削弱**：
   - `6e7d1cee`（31463）把 `ksu_is_safe_mode()` 改为恒 false（产品策略），而 `init_partition_guard()` 用 `utils::is_safe_mode()` 判断；其中 `check_kernel_safemode()` 因此永远返回 false，只剩 `persist.sys.safemode` / `ro.sys.safemode` 属性。
   - 物理救援（`partition_guard_key.c`，音量下 2 秒）只在武装后 2 分钟窗口内有效，且依赖额外 input handler 正常注册；一旦错过窗口或输入设备不可用，用户只能刷机。
5. **失败回滚不是跨启动的**：`pg_hold_mapping_refs`、只读标志与钩子只存在于当次内核内存；但持久化意图在 `.feature_config`，所以坏状态会“每次开机重来”，表现为无限卡第一屏。

> 说明：以上为静态代码证据与用户现象一致的机理链。设备侧 `dmesg` / `.engine.log` / `feature_config` 未取到，无法逐条复现到具体设备；但该功能已按用户要求整体删除，不再有重现路径。

### 1.2 本轮删除范围（`2ae9576c`）

| 层 | 变更 |
|---|---|
| Kernel | 删除 `kernel/feature/partition_guard.c`、`partition_guard.h`、`partition_guard_files.c`、`partition_guard_key.c`（约 2.4k 行）；`kernel/Kbuild`、`kernel/core/init.c` 移除编译与 init/exit 调用 |
| Kernel UAPI | `feature.h` 删除 `KSU_FEATURE_PARTITION_GUARD = 8` 并保留 id 8 为 retired（`KSU_FEATURE_MAX` 仍为 8，stale 配置不再匹配）；`sulog.h` 删除 `KSU_SULOG_EVENT_PARTITION_GUARD = 4`；`supercall.h` 删除 ioctl 117/118、`KSU_PARTITION_GUARD_*` 宏与 `ksu_partition_guard_cmd`（UAPI 版本保持 7，原因见文件注释）；三份镜像同步更新 |
| Kernel dispatch/sulog | `kernel/supercall/dispatch.c` 删除 2 个 handler、ioctl 表项与 superkey 守卫判断中的 PG 项；`kernel/sulog/event.c/.h` 删除只被 PG 使用的 `ksu_sulog_emit_kernel_event()`；`kernel/policy/feature.c` 删除 feature 名注册 |
| ksud | 删除 `feature persist` / `feature strict` 子命令、`persist_partition_guard_intent()`、`set_partition_guard_strict()`、`init_partition_guard()`、`apply_partition_guard_intent()`、`enable_partition_guard()`、`DEFAULT_PARTITION_GUARD_MASK`、`PARTITION_GUARD_STRICT_PATH`、strict 读取与测试；`FeatureId::PartitionGuard` 移除并保留 id 8 空洞；`save_config` 与 `init_features` 不再特殊对待 PG；`sulog.rs` 移除事件 4 名称 |
| 升级迁移 | `init_features()` 启动时：`features.remove(8)` + 删除 `.partition_guard_strict`，并在有变更时重写 `.feature_config`；`save_config()` 同样丢弃 id 8；旧 `force_feature=partition_guard:...` 在 kernel 侧按无效项跳过（`parse_feature_id` 拒绝 8 与旧名），不会阻止加载 |
| Manager | 删除 `Natives.PartitionGuardState` / `getPartitionGuard` / `setPartitionGuardEnabled` / `getPartitionGuardStatus`；删除 `SettingsRepository` 枚举与 3 个方法、`SettingsRepositoryImpl` 实现、`SettingsUiState`/`SettingsViewModel`/`SettingsScreen` 接线；删除 JNI `getPartitionGuard`/`setPartitionGuardEnabled` 与 `ksu.cc/.h` 实现；删除 11 条 `settings_partition_guard*` 字符串（en/zh）并重建主题文本目录（1420→1415 键）；删除 Miuix/Suki 两处“已下线”注释 |
| 测试/CI | 删除 `tests/kernel/partition_guard_{key,uapi}_test.c`、`host_tests.txt`、`run_host_tests.py`、`tests/kernel/stubs/`（仅被 PG 测试使用）；`check_kernel_sources.py` 移除 guard API 检查；`host-kernel-tests.yml` 移除 host 测试步骤，保留词法检查与 SELinux 回归 |

### 1.3 “已开启用户默认关闭”的保证

- **新内核**：压根没有 partition_guard 代码与 handler；feature id 8 越界无效，ioctl 117/118 已不存在（老 manager 调用会失败并显示不支持，不会武装）。
- **新 xudc**：不再发送 PG ioctl；启动时清除 `.feature_config` 中的 id 8 与 `.partition_guard_strict`；即使旧 boot 镜像 cmdline 里还有 `force_feature=partition_guard:...`，内核按无效项跳过，不阻塞启动。
- **新 manager**：无入口、无 JNI 调用、无“启用意图”写入。
- **交叉版本**：即使用户只刷了新内核（旧 APK 仍在），旧 xudc 的 `enable_partition_guard()` 也会因 ioctl 被移除而失败并只记日志，启动继续；只更新 APK（旧内核仍在）时新 xudc 不再重放意图，旧内核的 guard 也不会被武装。

### 1.4 本轮验证

- `tests/kernel/check_kernel_sources.py`：PASS（173 files）
- `scripts/test_kernel_regressions.py`：全部 PASS
- `scripts/check_uapi_mirror.py`：3 份 supercall.h 逐字节一致（14960 B）；feature.h / sulog.h 三份副本也一致
- `cargo ndk -t arm64-v8a check / clippy -- -D warnings / cargo fmt --check`：全部通过
- manager `:app:testDebugUnitTest --offline`：`BUILD SUCCESSFUL`（新增 keybox 测试 7/7）
- `check_workflows.py`（18 个 workflow）、`check_no_kpm.py`、`check_detection_strings.py`、`check_license_matrix.py`、`check_keybox_freshness.py`、`check_package_identity.py`、`check_server_secrets.py`、`test_release_identity.py`、`check_version_monotonic.py`：全部 exit 0
- **CI/发布**：`Build XECKernelPro` run `49613530503` **26/26 jobs 成功**（8 KMI LKM、GKI 相关、manager/JNI、ksud、repack、release）；首次 run `49611835426` 因补 late-load 修复主动取消。发布 `v31464-b49c5130`（release id `483714655`，13 个资产，APK 24,770,060 B，sha256 `f9e1ee5b…2fc0`）。
- **待真机确认**：升级后不再卡屏、旧配置被清除、密钥签发页成功写入两条链路。

---

## 2. 密钥签发页修复（31463 + 31464）

### 2.1 `7c385b30`（31463）

**问题**：页面失败原因全部折叠成 `keybox_web_failed`（“请求失败”），且 `KeyboxPoolRepository` 只认 `/data/adb/.xudc_secure/ta-enhanced/bin/ta-enhanced` 一条路径；`applyBytes()` 以 `>/dev/null 2>&1` 吞掉输出、异常直接冒泡到最外层 `runCatching`；`issueLatest()` 的“已是最新”只比较 carrier 的 sha，不比较 OMK 引擎实际读取的副本。

**改动**：
1. `TA_ENHANCED_CANDIDATES`（6 条候选，与 `engineconf.sh::_ta_enhanced_bin()` 一致）+ `taResolveShell()` / `taResolveCommand()`；写入与 WebUI 状态查询共用同一套候选。
2. `applyDetailed()` 返回固定失败码：`stale-candidate`、`carrier:<stage>`、`omk:<stage>`；`applyBytes()` 输出固定 `stage=` 标记（`ta-missing`、`no-timeout`、`config-get`、`config-invalid`、`config-set-off`、`set-custom`、`marker`、`job`），`installOmkCopy()` 输出 `mkdir`/`cp-carrier`/`chmod-carrier`/`cp-tmp`/`chown`/`chmod`/`mv`；**不输出任何密钥/证书/daemon 原文**。
3. 异常兜底：`KeyboxCloudIssue` 捕获 `applyDetailed` 异常 → `exception:<Class>` 并 `Log.e`；失败分支全部落 `KeyboxCloudIssue` 日志（含 `error`）。
4. “已是最新”改为同时校验 carrier（`sha256(ecOnly)`）与 OMK（`sha256(ecOnlySec1)`）；`liveKeyboxState` 增加 `omkSha256`。
5. WebUI 失败原因映射为可操作文案（新增 5 条 en/zh 字符串：`keybox_web_failed_ta/verify/config/omk/stale`），保留 `no-candidate` 原文案。
6. 测试：`KeyboxPoolRepositoryTest`（EC-only/PKCS#8、SEC1→PKCS#8、候选路径、过期候选）。

### 2.2 `db341699`（31464，审阅发现后补修）

**问题（review-manager P1）**：OMK 的 `import_sec1_private_key()` 要求 SEC1 且必须带 `[0] parameters`（named-curve OID）；而随包/本地/用户导入候选是 PKCS#8。原 `ecOnlySec1Xml()` 只剥 RSA，不做 PKCS#8→SEC1，导致这些候选 Apply 后 UI 报成功、OMK 实际退回旧箱/模板。另外 `validate()` 接受 `algorithm="EC"/"ECDSA"` 等大小写变体，但后续正则只匹配小写。

**改动**：
1. `normalizeEcPrivateKeySec1()`：PKCS#8 提取内层 ECPrivateKey，从叶证书 SPKI 的 AlgorithmIdentifier 取曲线 OID，补成 `[0] EXPLICIT` 参数；SEC1 缺参数时同样补全；SEC1 已有参数则原样保留。
2. `validate()` 序列化时把 `Key` 的 `algorithm` 小写归一；`normalizeEcPrivateKey()` / `normalizeEcPrivateKeySec1()` 同时接受 `ec` / `ecdsa`。
3. 测试新增 `bundledPkcs8BecomesOmkSec1WithCurveParameters`（逐字节校验 version+privateKey 未变、参数标记在场）与 `sec1WithoutCurveParametersGetsThemRestored`（去参数后再补回与原 DER 完全一致）。

### 2.3 密钥签发链路仍存在的风险（本轮未改，已列入优化方案）

- **在线吊销与离线判定不一致**：manager 的 `validate()` 不查吊销；`ta-enhanced set-custom` 会在线拉 Google status（12s 超时、失败回退内置表）。若云端箱被在线吊销而内置表未收录，用户会看到“箱子未通过引擎校验”，候选不会被跳过。建议 manager 在选择候选阶段调用 `ta-enhanced keybox validate`（或带吊销表的本地校验）并在失败时尝试下一候选。
- **并发 apply 无互斥**：启动自动更新、WebUI 手动签发、刷机后自动签发可能同时进入 `apply()`；两套“carrier job + OMK job”交错会造成 carrier 与 OMK 裂脑。建议对象级 `Mutex` 串行化，或合并成单个 root 脚本并在末尾校验两份哈希。
- **shell 侧 OMK 来源问题**（见 §3.2 #1/#2）：自动选箱/拉取后，`post-fs-data.sh` 与 `service.sh` 仍优先随包 `keybox-omk.xml`，可能让 OMK 停留旧箱；与 manager 的“双写”语义不一致。

---

## 3. 全项目审阅发现（按模块）

> 标记说明：**[已修]** 本轮已处理；**[待办]** 已复核属实、未在本轮改；**[待复核]** 来自子审阅、本轮未逐行复现。
> 行号以当前工作树为准；文档/测试类行号可能随后续修改偏移。

### 3.1 Kernel / UAPI

**最高优先（P0，建议下一个版本立即处理，均为子审阅静态发现 + Lead 抽检复核，尚未真机验证）**

| # | 级别 | 位置 | 问题 | 建议 |
|---|---|---|---|---|
| K1 | **P0** | `kernel/feature/sucompat.c:286-313`（SUSFS 同型 `:443-456`） | `escape_with_root_profile()` 已把 uid 切到 0/xecpro 后才调用 `ksu_syscall_table[__NR_execveat](regs)`；exec 失败（如非法 envp 返回 `-EFAULT`）时错误分支只恢复寄存器/关闭 fd，**调用进程保持 root 返回用户态** | 失败时回滚 cred/seccomp/mountns，或直接 `do_exit(SIGKILL)`；绝不能以 root 状态返回用户态；补失败路径单测/伪故障注入 |
| K2 | **P0** | `kernel/policy/exec_policy.c:67-168` | 受限 su 白名单只取 `-c` 命令串首个空格前 token 并做 basename 匹配，ksud 却把整串交给 `sh -c`：`su -c "/system/bin/pm ; /data/local/tmp/evil"` 可命中 `/system/bin/pm` 后执行任意 root 命令；规则含 `/` 时 basename 也允许 `/data/local/tmp/id` 命中 `/system/bin/id` | 先按 argv 直接 exec、不经 shell；无法避免时拒绝命令串中的 shell 元字符/换行/制表符；规则含 `/` 时只做全路径精确匹配；补白名单单测（当前无） |

**P1**

| # | 级别 | 位置 | 问题 | 状态/建议 |
|---|---|---|---|---|
| K3 | P1 | `kernel/runtime/ksud_integration.c:718-740`、`kernel/core/init.c:208-252`、`kernel/supercall/dispatch.c:225-240` | late-load 跳过 `ksu_ksud_init()`，`stop_input_hook_work` 从未 `INIT_WORK`；`6e7d1cee` 后 `ksu_is_safe_mode()` 无条件调用 `ksu_stop_input_hook_runtime()`，而 `CHECK_SAFEMODE` 是 `always_allow`，manager 读取安全模式即对全零 work `schedule_work()` → `work->func == NULL` | **[已修 826262d2]** 非 SUSFS 的 `ksu_stop_input_hook_runtime()` 在 `xec_late_loaded` 时直接返回（late-load 没有 input kprobe 可停） |
| K4 | P1 | `kernel/feature/selinux_hide.c:904-915`、`kernel/core/init.c:208-238` | late-load 只初始化 fake status 与 status-open hook，从未调用 `ksu_selinux_hide_enable()`（后者只在 second_stage/post-fs-data/feature_set 触发）；late-load 又跳过 post-fs-data 与 feature 重放，默认配置为空 → 只伪装状态页，context/access/xattr/setprocattr 过滤未安装 | late 分支在 `apply_kernelsu_rules()/cache_sid()` 后调用 `ksu_selinux_hide_handle_post_fs_data()` 或抽出的 enable helper，并补 late-load 测试 |

**P2（子审阅发现；本轮未逐条运行时复核，落地前按当前代码确认）**

| # | 级别 | 位置 | 问题 | 建议 |
|---|---|---|---|---|
| K5 | P2 | `kernel/feature/selinux_hide.c:911-945`、`kernel/hook/lsm_hook.c` | `ksu_selinux_hide_exit()` 在 late-load / enable 前失败时 `ksu_selinux_hide_running=false`，仍可能 `__free_page(fake_status)` 且留下 status-open 补丁；已 mmap 的 fd 可触发 page UAF；open 补丁残留时后续打开会跳到已卸载代码 | exit 无条件恢复所有补丁槽；无法确认无映射时宁可不释放该页；用引用计数或 SRCU |
| K6 | P2 | `kernel/hook/lsm_hook.c:470-491`、`kernel/feature/selinux_hide.c:722-801` | unhook 把 `hook->original`/`orig_*` 清零，`synchronize_rcu()` 不能等待不在 RCU 读区的 LSM 回调；在途 `my_setprocattr`/`my_inode_setxattr` 读到 NULL 会空函数调用 | 入口先取局部 original 快照；卸载用 SRCU/等待在途调用后再清空 |
| K7 | P2 | `kernel/feature/selinux_hide.c:324-345` | `setprocattr` 只处理 `"current"`，`exec`/`fscreate`/`keycreate`/`sockcreate` 回落 native，应用写 `u:r:xecpro:s0` 与 stock `-EINVAL` 的差异成为隐藏类型探针 | 对所有 context 类 setprocattr 过滤 hidden type |
| K8 | P2 | `kernel/feature/avc_spoof.c:89-108,160-200` | tsid 命中 ours 时无条件替换为 file 对象 context，未按 tclass 区分；process/fd/binder 类会生成畸形 AVC | 从 regs 取 tclass，仅 file/dir/lnk 等对象类替换 object SID |
| K9 | P2 | `kernel/manager/pkg_observer.c:203-225` | `fsnotify_alloc_group()` 失败返回 `ERR_PTR`，调用方忽略返回值，exit 无条件 `fsnotify_put_group(g)` | 失败置 NULL 并检查 `IS_ERR_OR_NULL` |
| K10 | P2 | `kernel/runtime/ksud_integration.c:742-752`、`kernel/runtime/boot_event.c:32-33` | normal LKM 的 `on_post_fs_data` 已调度 work 注销 input kprobe，exit 未 `cancel_work_sync()` 又无条件 unregister；`stop_init_rc_hook()` 仍是 TODO；`register_kprobe` 失败被忽略 | `cancel_work_sync` + 注销状态跟踪；补 rc hook teardown；检查注册失败 |
| K11 | P2 | `kernel/supercall/dispatch.c:155-211`、`kernel/runtime/boot_event.c:18-37` | `post_fs_data_lock`/`boot_complete_lock`/`services_started`/`done` 均为普通静态 bool；并发 root 上报可重复进入 `on_post_fs_data()`，二次 `ksu_observer_init()` 覆盖全局 group/泄漏 | 改 `atomic_cmpxchg` 或 mutex |

**已核对未见问题**：UAPI 三份镜像一致；supercall 输入边界（`list_try_umount`/`lookup_symbols`/allowlist 长度/`rules.c` 字符串游标）未见越界；`allowlist.c` kref/RCU、`apk_sign.c` v2 解析边界、`lsm_hook.c` hook 链记账未见明显问题。

### 3.2 Userspace / shell

| # | 级别 | 位置 | 问题 | 建议 |
|---|---|---|---|---|
| U1 | **P1** | `userspace/ksud/builtin/tricky_store/post-fs-data.sh:64-74` | `seed_keybox()` 先取 `$RUNTIME/keybox.xml`，只有该文件缺失时才退回 `$MODPATH/keybox-omk.xml`；正常 boot 有 live `keybox.xml`（随包是 EC+RSA PKCS#8），会把含 RSA 的箱子写进 OMK（OMK 1.3.0 拒收 RSA，退回模板） | 固定优先 `$RUNTIME/keybox-omk.xml` → `$MODPATH/keybox-omk.xml`；仅当 live 经确认是 EC-only/SEC1 时才允许用 live 播种 |
| U2 | **P1** | `userspace/ksud/builtin/tricky_store/service.sh:276-296` | `_mirror_keybox_unlocked()` 永远先取 `$RUNTIME/keybox-omk.xml`，否则随包 `$MODPATH/keybox-omk.xml`；因随包必有，live 实际永远轮不到。`select_keybox_from_pool`/拉取换箱后 OMK 仍是静态箱；只放 `keybox.xml` + marker 的用户自管导入会被忽略；旧 runtime omk 会永久遮蔽后续选择 | 选箱/拉取成功后同步生成 EC-only SEC1 的 runtime omk；marker 且仅 live 时从 live 派生；回退随包池时清理旧 runtime omk |
| U3 | **P1** | `userspace/ksud/builtin/tricky_store/keybox-feed.sh:519-630` + `KeyboxPoolRepository.kt` | 选择器只在入口检查 `.keybox-user-managed`/所有权，随后逐箱 `ta validate` 可能耗时数十秒，`mv` 前不复查 marker/live sha；manager 的 `set-custom` 成功后才写 marker 且不取 `keybox.lock` | 锁内、`mv` 前重读 marker 与 live sha，变化则 `custom-preserved`；manager 写入也取同一锁（或写 `pending` 文件） |
| U4 | **P1** | `userspace/ksud/src/su_daemon.rs:276-330` | accept 循环同步 `handle_client()`；`spawn_root` 会等子命令退出才回包。交互式 shell 不退出时整个挂载态 root daemon 被阻塞，其他应用无法再获 root | 每连接独立线程/辅助进程等待并回包，主循环继续 accept；限制并发与生命周期 |
| U5 | P2 | `userspace/ksud/builtin/tricky_store/engine-gate.sh:48-54`、`service.sh:307-324` | 仅 `flash.locked=1 && verifiedbootstate=green` 判锁，`yellow/red/空` 放行；`.boot_gate` 报 locked 时仍可能退回属性判定；gate 拒绝后 `select_keybox_from_pool || install_last_box_from_pool` 仍运行，可能改写 live | 优先按当前 boot_id 的 `.boot_gate` 裁定，缺文件时要求完整 unlocked 三件套；`ENGINE_ALLOWED=0` 时不做选择/安装 |
| U6 | P2 | `userspace/ksud/builtin/tricky_store/keybox-feed.sh:86-121,174` | `_host=${_host%%:*}` 不处理 userinfo，`http://42.193.123.248:5244@evil.example/x` 可绕过明文白名单；busybox wget 无下载上限，1MB 检查在整包落盘后 | 严格解析 authority 并拒绝 `@`（或精确前缀匹配）；curl 用 `--max-filesize`，wget 用 `dd`/限额流式截断 |
| U7 | P2 | `scripts/check_keybox_freshness.py:333-356` + `keybox-omk.xml` | 发布门禁只查 `keybox.xml` 与 manager 资产，镜像给 OMK 的 `keybox-omk.xml` 从未验有效期/吊销/EC-only/SEC1/参数；`facts.root` 按 key 循环覆盖，混合根只取最后一个 | 给 `keybox-omk.xml` 加 OMK 专用门禁（SEC1+参数+EC-only+Google 根+天数+denylist）；按 key 保存 root 并要求全部 Google |
| U8 | P2 | `userspace/ksud/src/builtin.rs:454-473` + `TA_enhanced/service.sh:171` | TA service 每轮删除 `$MODPATH/module.prop`，而它是内嵌资产；`install_module` 因此每轮判定缺文件并整棵重写（覆盖用户改动）；stamp 不含 mode，旧文件从不清理 | 不删 `module.prop`（或从完整性检查排除）；stamp 纳入 mode 并清理不再随包的旧文件 |
| U9 | P2 | `userspace/ksud/src/{module.rs,builtin.rs,init_event.rs,su.rs,bootlog_scrub.rs}` | `pre_exec` 中调用 `detach_process_group`→`ksuctl`（全局 Mutex + 文件 I/O）、`switch_cgroups`（getprop/分配/写文件）、`switch_mnt_ns`（open/getcwd/setns），非 async-signal-safe，存在 fork 后死锁风险 | spawn 前预开 driver/cgroup/mnt fd；`pre_exec` 仅做 raw ioctl/setpgid/write/setns |
| U10 | P2 | `userspace/ksud/builtin/tricky_store/service.sh:469,531-566` + `engineconf.sh` | capture worker（45s）与 15s sync worker 锁名不同，都读改写 `target.txt`/`.detector_route`；`merge_baseline` 原地 append 与 `apply_detector_routing` 的 tmp+mv 交错可能丢条目 | target 的所有写入者共用一把锁；append 改为临时文件+原子读改写 |
| U11 | P2 | `userspace/ksud/src/bootlog_scrub.sh:15-24` | `dmesg -C` 无条件清空全部内核日志，与注释“只清含标记缓冲区”不符，丢失无关取证 | 先匹配标记，命中后才 `dmesg -C` |

### 3.3 Manager（Kotlin / JNI）

| # | 级别 | 位置 | 问题 | 状态/建议 |
|---|---|---|---|---|
| M1 | **P1** | `KeyboxPoolRepository.kt:636-700` | 内置/本地候选 PKCS#8 不转 SEC1 导致 OMK 不更新 | **[已修]** `db341699` + 3 个新单测 |
| M2 | **P1** | `repack_apk.py:160-164,392-417`；`.github/workflows/build-xecpro.yml:720-730` | 签名口令经 `--ks-pass pass:...` 进入命令行，`run_cmd` 失败把整条命令拼进异常/日志；平时进程列表可见 | **[待办]** 口令走 env（`apksigner` 支持 `--ks-pass env:VAR`），`run_cmd` 对参数脱敏；本地可加单测验证脱敏 |
| M3 | P2 | `KeyboxPoolRepository.kt:370-380,500-510,650-700` | 算法大小写/引号变体可进池但后续正则只认小写 | **[部分已修]** 序列化折叠小写 + 正则接受 `ec/ecdsa`；建议进一步去正则、用 XML 树编辑 |
| M4 | P2 | `KeyboxPoolRepository.kt:606-625`；`KeyboxAutoUpdater.kt:94-130`；`KeyboxCloudIssue.kt:30+` | apply 由两个独立 root job 组成且无互斥；并发自动/手动签发可能 carrier 与 OMK 裂脑 | **[待办]** 对象级 `Mutex` 或合并单脚本 + 双哈希确认 |
| M5 | P2 | `KsuCli.kt`（`flashModule`/`writeLkmFile`/`installBoot`） | `cacheDir/module.zip` 固定名且无 try/finally；`writeLkmFile` 对 null 流返回固定临时名（可能复用旧文件）；提前返回/异常路径不删临时 boot/lkm | **[待办]** 唯一临时文件 + null 即抛 + try/finally 清理 |
| M6 | P2 | `KeyboxWebUIActivity.kt:164-205`；`KsuCli.kt` 刷写链路 | WebUI `run()` 用无超时 `fastCmd`（含 `ta-enhanced keybox health`）；`flashWithIO`/`installBoot` 未走 `EXEC_TIMEOUT_MS`，坏 shell 会永久卡住 worker 与 `busy` | **[待办]** 统一走 `KsuCli.runCapture/runCli` 或加总超时/watchdog |
| M7 | P2 | `KeyboxAutoUpdater.kt:84-96` | 先置 `checkedThisProcess=true`；`fetchCloudCandidates` 失败/无候选仍写 `last_check`，开机早期一次失败会抑制默认 6 小时的重试 | **[待办]** 有候选/完成决策后再写 `last_check`，失败走短重试；先判 autoEnabled |
| M8 | P2 | `Downloader.kt:182-198`；`server/publish_site.py:103-113`；`server/gen_site.py`；`repack_apk.py` 资产正则 | 三处只排除 `draft`，不排除 `prerelease`；正则接受 `-debug.apk`，而 CI 会把 SemVer alpha/beta/rc 标为 prerelease | **[待办]** 统一跳过 prerelease；只接受 `-release.apk`（含 APK_VERSION / site 过滤） |
| M9 | P2 | `server/publish_site.py:317-342,283`；`server/README.md` | `step_verify` 不拉 `/apk/version.json` 断言版本码/链接；`build/deploy` 对页面缺 tag/APK 只 print 不 raise；README 称 deploy 会备份但脚本无备份 | **[待办]** verify 拉 version.json 并断言；缺 needle 直接失败；补备份或改文档 |
| M10 | P2 | `scripts/check_package_identity.py:63-73`；`scripts/check_server_secrets.py:21-29`；`scripts/check_license_matrix.py:82-92` | 子串匹配让 `com.xecpro.kernel.pr` 也算命中；密钥正则匹配不到 `XEC_OPENLIST_PASS=`/`XEC_GH_TOKEN=` 与无引号 `.env`；许可矩阵只验文件存在/相等不验正文 | **[待办]** 整行/边界正则 + 负例测试；禁止非 `.env.example` 的 env 文件；校验 OMY 许可正文 |
| M11 | P2 | `scripts/check_keybox_freshness.py:333-356` | 混合根箱子（EC 非 Google + RSA Google）可被最后一个 key 的 root 判定通过，反向误杀 | **[待办]** 按 key 保存 roots，要求全部 Google/Google RKP 或直接拒绝混合根 |
| M12 | P2 | `.github/workflows/build-xecpro.yml:995-998`；`scripts/check_version_monotonic.py:92-100` | 发布身份只验 HEAD/version/包名/versionCode/debuggable；`apksigner verify --print-certs` 只打印不比对证书 | **[待办]** 固化品牌证书 SHA-256（常量或 secret）并在 release 前断言 |

### 3.4 测试 / 工程流程 / 文档

- 本轮删除了仅服务于 partition_guard 的 `tests/kernel/run_host_tests.py` 与 `stubs/`；后续若再引入独立 kernel host 单测，建议重新建立轻量 harness，或在 `scripts/test_kernel_regressions.py` 中按函数抽取方式补充。
- `scripts/check_workflows.py` 依赖 PyYAML，而本机内置 Python 无 PyYAML（需系统 Python 3.11）；CI 的 ubuntu runner 有 PyYAML，无影响，但本地复现需注意。
- 发布脚本目前散落在 `_scratch/`（push API、dispatch、watch、site refresh/deploy、release publish），依赖镜像站凭据与“绕过 github.com:443”等本机特例；建议整理成 `scripts/release/` 下的**无凭据**工具（从环境/密钥库读取），并把操作步骤写进 `docs/`，减少对单一工作站的依赖。
- `TEST_REPORT.md`、`SECURITY_AUDIT.md`、`UNRESOLVED_ISSUES.md` 为历史快照，仍保留 partition guard 相关记录；本次未改写历史报告，仅在 `docs/maple-3.5.2-review-2026-12-15.md` 标注下线事实。建议以后每轮发布更新一份带日期的审阅记录（如本文），历史文件只追加更正说明。
- 版本/更新链路：`check_version_monotonic.py` 只对比本仓库 numeric tags 与 release APK 文件名；SemVer tag（`v2.x.y`）路径未纳入同一护栏，建议在 release 工作流补一条“SemVer 与 versionCode 单调性”联合检查。

---

## 4. 优化方案与落地路线

### 4.1 P0（本轮已交付，随 31464 发布）

| 项 | 内容 | 验收 |
|---|---|---|
| P0-1 | 删除 partition guard 全链路 + 升级清理（feature 8 / strict marker / force_feature 无效跳过） | 无任何 guard 引用；旧配置启动后被清除；新内核/新 xudc/新 manager 任意组合不武装 |
| P0-2 | keybox 签发：TA 多路径、分阶段失败码、异常兜底、OMK 一致性、UI 原因文案 | 7 个单测通过；页面不再只有“请求失败” |
| P0-3 | keybox OMK SEC1 转换（PKCS#8→SEC1 + 缺参数补全 + 算法归一化） | 新单测通过；内置/本地/云端候选 OMK 输入均为带参数 SEC1 |

### 4.2 下一版本 P0（安全，建议先于功能迭代）

1. **K1 sucompat 失败回滚**（`sucompat.c`）：exec 失败时回滚 cred 或直接 `do_exit(SIGKILL)`，不允许带 root 返回用户态；加伪故障/单测。
2. **K2 受限 su 白名单加固**（`exec_policy.c`）：拒绝 shell 元字符；规则含 `/` 时只做全路径匹配；优先直接 argv exec；补白名单/绕过用例单测。

### 4.3 P1（建议下一迭代优先，1–2 天）

1. **统一 keybox 双写语义（U1/U2/U3）**：抽一个 shell/manager 共用的“EC-only SEC1 派生 + 原子镜像 + marker/lock”流程；`post-fs-data.sh`、`service.sh`、`keybox-feed.sh`、manager 全部走同一入口，并在 `mv` 前复查 marker/live sha。
2. **`su_daemon` 并发化（U4）**：accept 循环 + 每连接线程/子进程；加并发上限、子进程超时回收与请求鉴权测试。
3. **发布口令与签名（M2/M12）**：`repack_apk.py` 改用 `env:` 传口令并脱敏 `run_cmd`；CI 固定证书 SHA-256；补 `repack_apk.py` 参数脱敏单测。
4. **更新源过滤（M8）**：manager `pickLatestApk` / site / publish 三处统一 `!draft && !prerelease && -release.apk`；加回归测试（`Downloader` 已有 `ReleaseScanTest`，扩展即可）。
5. **签发并发（M4）**：`KeyboxPoolRepository` 对象级 `Mutex` 串行 `applyDetailed`；或把两条 root job 合成一条，并校验两文件哈希。

### 4.4 P2（质量与守卫加固，2–3 天）

- K4–K11：late-load selinux_hide、unhook/exit 生命周期、setprocattr、avc_spoof tclass、pkg_observer ERR_PTR、input-hook teardown、boot 事件原子化。
- U5–U11：engine gate 语义、URL 白名单解析、OMK 箱子门禁、TA `module.prop` 循环、`pre_exec` 安全化、target 锁、`dmesg -C` 条件化。
- M5–M7、M9–M11：临时文件与超时、auto-updater 节流、publish verify、守卫正则与混合根。
- 恢复 kernel host 单测机制（用于纯函数/状态机：safe mode、feature 解析、boot gate 等），避免每次靠 DDK 才能发现问题。

### 4.5 流程建议（Persistent / 长期任务模式）

1. **状态文件**：每轮长任务维护 `docs/review-YYYY-MM-DD.md` + 交接要点（改动、验证、未验证、下一步），避免跨会话重做。
2. **修复顺序固定**：先复现/证据 → 最小修复 → 回归测试 → 守卫/CI → 提交/推送 → 发布/站点 → 真机验证清单。
3. **升级兼容矩阵**：任何删除/改 ABI 的改动都按“新内核+旧 APK / 旧内核+新 APK / 全新 / 纯升级”四象限验证；本次 guard 删除已按此核对。
4. **真机恢复预案**：发布说明里给出手动恢复路径（fastboot 刷 boot/init_boot、recovery 刷 AnyKernel3、LKM 重新修补），不依赖应用内 rescue。
5. **观测性**：keybox 链路已有 `.engine.log`/`Log.e` 固定码；建议统一前缀与文档表（`KeyboxWebUI`、`KeyboxCloudIssue`、`KeyboxPoolRepository`），便于 logcat 收集。

### 4.6 发布后真机验证清单（建议按序）

1. 升级到 31464（保留旧 `.feature_config` 中 `partition_guard=1` 的设备）：正常开机、不再卡第一屏；`xudc feature get 8` 报未知/无效；`/data/adb/ksu/.feature_config` 不再含 id 8；`.partition_guard_strict` 被删除。
2. 密钥签发页：点击“立即拉取并签发” → 成功/已是最新；`/data/adb/tricky_store/keybox.xml` 与 `/data/misc/keystore/omk/keybox.xml` 更新；`ta-enhanced keybox health` 为 ok；检查日志无 `KeyboxCloudIssue apply failed`。
3. 密钥池对话框应用内置/本地 PKCS#8 箱子 → OMK 不再退回模板（`fallback=false`）。
4. 音量下安全模式行为确认（按产品策略当前强制关闭；guard 已不存在，不再影响开机）。

---

## 5. 本轮实际验证记录

| 检查 | 结果 |
|---|---|
| `cargo ndk -t arm64-v8a check` / `clippy -- -D warnings` / `fmt --check` | 全过（GNU 工具链 + `KSU_LKM_BOOTSTRAP_OBJECT` + NDK `LIBCLANG_PATH`） |
| manager `:app:testDebugUnitTest --offline` | `BUILD SUCCESSFUL`；`KeyboxPoolRepositoryTest` 7/7 |
| `tests/kernel/check_kernel_sources.py` | PASS（173 files） |
| `scripts/test_kernel_regressions.py` | 全部 PASS |
| `scripts/check_uapi_mirror.py` | OK（3 × 14960 B；feature.h/sulog.h 三份亦一致） |
| `scripts/check_workflows.py` | OK（18 workflows） |
| `check_no_kpm.py` / `check_detection_strings.py` / `check_license_matrix.py` / `check_keybox_freshness.py` / `check_package_identity.py` / `check_server_secrets.py` / `test_release_identity.py` / `check_version_monotonic.py` | 全部 exit 0 |
| 远端推送 | XECKernelPro `7354e87f`、xecpro 同步（API replay，树一致） |
| CI `Build XECKernelPro` run `49613530503` | 26/26 job 成功（release job 等待并复用了 `b49c5130` 的 build-lkm run `49617663848`） |
| GitHub Release | `v31464-b49c5130`（id `483714655`，draft=false，13 assets）；APK `XECKernel_Ultra_v31463-5456ef49-5-gb49c5130_31464-release.apk` 24,770,060 B / sha256 `f9e1ee5b53220a8235db67edec2212cb32f0c41da6b56bbb960b9d4cf40d2fc0` |
| 真机 | **未执行**（当前无设备连接） |

---

## 6. 审阅范围与边界

- 审阅覆盖：全部 `kernel/` C 源与 UAPI 三份镜像、`userspace/ksud` Rust 与 builtin shell、`manager` Kotlin/JNI/资源、`scripts/` Python 守卫与测试、`server/` 站点生成/发布、`.github/workflows/`、`repack_apk.py`。
- 未覆盖：`third_party/` 上游源码逐行审阅（只核对许可/打包边界）、`website/` 文档站内容、真机/模拟器运行、真实 OpenList/GitHub 发布链路（本轮发布时实际走了一遍，但异常分支未演练）。
- 文中子审阅发现已由 Lead 抽样复核；标注 **[待复核]** 的条目来自子审阅、本轮未逐行复现，落地前请以当前代码再确认行号与行为。
