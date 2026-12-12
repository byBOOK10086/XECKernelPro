# 方案 B：纯内存部署（ADB / 普通进程看不到落盘文件）设计说明

> 目标读者：接手实现的工程师或 AI。本文只描述**要改成什么样、改哪些文件、怎么验收**，不包含实现代码。
> 仓库：XECKernelPro（KernelSU 分支），分支 `codex/next-31455`。

---

## 1. 背景与目标

当前所有"集成"组件（TEE 引擎、隐藏包、keybox、模块）都**以文件形式落在 `/data/adb`**：

- `ksud`（本仓库二进制名 `xudc`）用 `rust-embed` 把内置模块编进二进制；
- 首次运行 / 每次开机时把它们解包到 `/data/adb/tricky_store`、`/data/adb/omk`、`/data/adb/modules/<id>` 等；
- 检测器（Maple、春秋、文件管理器、`adb shell` 下的普通进程）能直接看到这些目录和 `module.prop` / `sepolicy.rule`。

**方案 B 的目标**：功能完全不变的前提下，让**系统命名空间里的普通进程**（检测器、文件管理器、非 root 的 adb shell）看到的 `/data/adb` 接近出厂状态；所有引擎/模块文件只存在于**私有 mount namespace 的 tmpfs** 里，持久化数据放进**单个加密容器**。

### 验收标准（硬性）

1. 普通 App / 非 root adb shell 遍历 `/data/adb`：看不到 `tricky_store`、`omk`、`modules/<xec 内置 id>`、`ksu/builtin` 等目录；
2. Maple「隐藏应用列表已生效」「检测到 Selinux 修改（侧信道）」中的**文件类证据**消失；
3. 功能回归全绿：root 授权、模块安装/启停、TEE 引擎注入（`fallback=false`）、keybox 生效、SUSFS、软重启、boot-patch；
4. 断电/重启后状态不丢（模块列表、keybox、设置、日志按策略保留）。

---

## 2. 现状落盘清单（必须全部处理）

| 路径 | 谁写 | 谁读 | 说明 |
|---|---|---|---|
| `/data/adb/xudc` | 安装器 / 管理器 | init、管理器 | 守护本体（软链 `/data/adb/ksu/bin/ksud`）|
| `/data/adb/ksu/` | xudc | xudc | 工作目录：`bin/`、`lib/`、`log/`、`profile/`、`.ksurc`、`.bootstate` |
| `/data/adb/ksu/.allowlist` | 内核 / xudc | **内核（开机只读一次）** | 授权表，内核路径写死 |
| `/data/adb/ksu/builtin/` | xudc（rust-embed 解包） | xudc、模块脚本 | 内置模块树 |
| `/data/adb/modules/`、`/data/adb/modules_update/` | xudc | xudc、模块脚本 | 模块本体 |
| `/data/adb/tricky_store/` | xudc builtin | OMK/TA 引擎、管理器 | 引擎、keybox、target.txt、日志 |
| `/data/adb/omk/` | xudc builtin | OMK | 重启标记、payload |
| `/data/adb/ap/`（APatch 兼容） | 内核 / xudc | 内核 | `superkey`、`su_path`、`package_config` |
| `/data/adb/magisk*`（若存在） | 第三方 | 兼容逻辑 | 只读探测 |
| `/dev/.xudc_hidden/` | xudc | xudc | 已是 tmpfs，用于 bootparams overlay |

内核侧硬编码路径（必须一起改，否则内核看不到 tmpfs）：`/data/adb/ksu/.allowlist`、`/data/adb/ap/*`。

---

## 3. 总体设计

### 3.1 三层结构

```
┌─────────────────────────────────────────────────────────────┐
│ 持久层 Vault（唯一落盘物）                                   │
│   /data/misc/xec/vault.tar.zst     （root:root 0600，        │
│                                     SELinux xecpro_data_file）│
│   内容：modules/、tricky_store/、omk/、ksu/profile/、日志策略 │
└─────────────────────────────────────────────────────────────┘
             ▲ 开机解包 / 关机(或定时)打包
             │
┌─────────────────────────────────────────────────────────────┐
│ 运行时层 tmpfs（/dev/.xudc_hidden/root）                     │
│   modules/  tricky_store/  omk/  ksu/  builtin/              │
│   由 xudc 在私有 mount namespace 里 bind 到 /data/adb/*      │
└─────────────────────────────────────────────────────────────┘
             ▲ 只有 xudc 及其子进程（模块脚本、引擎、su 会话）能看到
             │
┌─────────────────────────────────────────────────────────────┐
│ 系统命名空间（默认）                                         │
│   /data/adb  ← 只剩必要的最小文件（见 3.4）                  │
│   检测器 / 文件管理器 / adb shell 看到的就是这一层           │
└─────────────────────────────────────────────────────────────┘
```

**关键机制：私有 mount namespace。**
`xudc` 在启动早期调用 `unshare(CLONE_NEWNS)`（或 `clone` + `MS_PRIVATE`），在**自己的命名空间**里把 tmpfs 目录 bind mount 到 `/data/adb/modules`、`/data/adb/tricky_store`、`/data/adb/omk`、`/data/adb/ksu` 上。之后：

- xudc fork 出来的所有进程（模块脚本、`su`、引擎、OMK keymint）**继承这个命名空间**，路径一切照旧；
- 系统其余进程在**初始命名空间**，看到的是真实（近乎空）的 `/data/adb`。

> 这是本方案的核心：**不改任何模块脚本的绝对路径**，靠命名空间隔离视图，而不是靠"隐藏"（susfs）。

### 3.2 持久层（Vault）

- 位置：`/data/misc/xec/`（root-only，SELinux 新建类型 `xecpro_data_file`，只有 `xecpro` 域可读写）。
- 格式：`tar` + `zstd`（可选 AES-256-GCM，密钥存内核 keyring 或 `vault.key` 同目录 0600）。
- 写入策略（避免频繁 IO）：
  - 模块安装/卸载/启停 → 立即提交；
  - `tricky_store` / `omk` 配置变更 → 提交（debounce 5s）；
  - 日志 → 默认不持久化，只在 `/data/misc/xec/log/` 保留最近 N 天（可配置）。
- 原子性：先写 `vault.tar.zst.tmp`，`fsync` 后 `rename`；保留 `vault.tar.zst.bak` 一份。

### 3.3 开机流程（xudc 侧）

1. `init` 拉起 `xudc`（路径见 3.4）；
2. `unshare(CLONE_NEWNS)` + `mount --make-rprivate /`；
3. 在 `/dev/.xudc_hidden/root` 建 tmpfs（`mode=0755,size=512m`），按 vault 内容解包；
4. 依次 `mount --bind` 到 `/data/adb/{ksu,modules,modules_update,tricky_store,omk}`（目标目录先创建空目录，属主/标签与现网一致）；
5. 把内核需要的**最小文件**写到初始命名空间的固定路径（见 3.4）；
6. 执行原有的 `post-fs-data` / `service` / `boot-completed` 流程（子进程天然继承命名空间）；
7. 关机/定时（`boot-completed` 后每 30s 检查脏标记）提交 vault。

### 3.4 初始命名空间必须保留的最小文件（不可回避）

| 文件 | 原因 | 处理 |
|---|---|---|
| `/data/adb/ksu/.allowlist` | **内核开机只读一次**，且内核运行在初始命名空间 | 见下方"内核路径改造"；若暂不改内核，则保留这一个 600 文件（体积小、无目录结构） |
| `/data/adb/ap/{superkey,su_path,package_config}` | APatch 兼容层 | 同上；建议一并迁移 |
| `/data/adb/xudc` | init 与服务脚本需要固定路径 | 可选：放到 `/data/misc/xec/xudc` 并改所有引用；或保留单文件 |

**内核路径改造（推荐）**：把 `kernel/policy/allowlist.c` 等处的 `/data/adb/ksu/.allowlist` 改为 `/data/misc/xec/allowlist`，`/data/adb/ap/*` 改为 `/data/misc/xec/ap/*`。这样 `/data/adb` 可以做到**完全无我们痕迹**。
> 注意：内核读的是**初始命名空间**路径，不能指向 tmpfs（xudc 私有命名空间内核看不到）。

---

## 4. 组件改造清单

### 4.1 ksud（`userspace/ksud`，二进制名 `xudc`）

| 文件 | 改动 |
|---|---|
| `src/defs.rs` | 去掉 `ADB_DIR` 直写常量：引入 `RuntimeRoot`（tmpfs 根）与 `VaultRoot`；`MODULE_DIR` 等改为 `runtime_root()/modules/`；`DAEMON_PATH` 改为可配置 |
| **新增** `src/vault.rs` | 打包/解包（tar+zstd）、原子提交、`dirty` 标记、`vault.key` 管理 |
| **新增** `src/ns.rs` | `unshare` / tmpfs 挂载 / bind mount / 标签恢复；提供 `is_private_ns()` 自检 |
| `src/main.rs` | 启动早期调用 `ns::setup()` + `vault::restore()`；退出前 `vault::commit()` |
| `src/init_event.rs` | 脚本执行前确保在工作命名空间内；记录执行结果到 tmpfs 日志 |
| `src/builtin.rs` | 解包目标从 `/data/adb/...` 改为 `runtime_root()/...`；`INJECTION_MARKER` 等常量同步 |
| `src/module.rs` | 安装/卸载/启停全部改为"写 tmpfs → 提交 vault"；`MODULE_UPDATE_DIR` 逻辑不变 |
| `src/assets.rs` | daemon 安装目标路径改为 vault/`/data/misc/xec` |
| `src/susfs_module.rs` | 生成模块时把 `/data/adb/modules/susfs_manager` 改为 runtime 路径（注意脚本里仍按 MODPATH 相对路径） |
| `src/ksucalls.rs` | `.allowlist` 路径与内核保持一致（见 3.4） |

**兼容层**：所有对外命令（`module`、`boot-patch`、`feature`…）的参数与输出格式保持不变，管理器无感。

### 4.2 kernel

| 文件 | 改动 |
|---|---|
| `kernel/policy/allowlist.c`（及 `kernel/ksu.c` 初始化） | 授权表路径改为 `/data/misc/xec/allowlist` |
| `kernel/apatch/*`（`auth.c`、`suallow.c`、`compat.c`） | `/data/adb/ap/*` → `/data/misc/xec/ap/*` |
| `kernel/selinux/rules.c` | 无需改动（KERNEL_SU_FILE 路径与标签不变） |

### 4.3 Manager（`manager/app`）

- 任何直接拼 `/data/adb/...` 的读写都改为**调用 xudc 子命令**（新增 `xudc keybox import --stdin`、`xudc config get/set` 之类），不要绕过命名空间直接写文件；
- 管理器自身（非 root 进程）不能读 tmpfs，状态查询统一走 xudc CLI 输出 JSON；
- `KeyboxAutoInstall` / `KeyboxIssueScreen` 改为调用 `xudc keybox ...`；
- `TeeDiagnostics` 等只读探测同样走 CLI。

### 4.4 脚本与第三方载荷

- `userspace/ksud/builtin/tricky_store/*.sh`：`$MODPATH`、`/data/adb/tricky_store` 保持不变（因为脚本运行在私有命名空间里）；
- `sepolicy.rule` 的标签需要覆盖 tmpfs 路径（`xecpro_file`），确保 `keystore` 能执行引擎二进制；
- OhMyKeymint / TEESimulator 等预编译载荷不改。

---

## 5. 迁移（现网升级）

1. 首次启动新 xudc：检测到旧布局（`/data/adb/tricky_store` 等存在且无 vault）；
2. 打包全部旧目录 → `vault.tar.zst`；
3. 校验（文件数 + sha256 + 关键文件抽样）；
4. 删除旧目录（保留 `.allowlist` 到新内核路径或旧位置，取决于内核是否已升级）；
5. 重建命名空间视图，重启引擎；
6. 失败回滚：`vault` 不删除，`/data/misc/xec/ROLLBACK` 标记存在时按旧布局还原。

**发布顺序**：先发内核（支持新路径，同时兼容旧路径兜底）→ 再发 xudc（开始迁移）。避免内核读不到 allowlist。

---

## 6. 测试矩阵

| 用例 | 预期 |
|---|---|
| 普通 App 遍历 `/data/adb` | 无 `tricky_store`/`omk`/`modules` 目录 |
| `adb shell ls /data/adb`（非 root） | 同上（只有最小文件） |
| 模块安装 → 重启 → 列表 | 模块仍在、可启停 |
| TEE 引擎 | `fallback=false`，keymint 进程在跑 |
| 模块脚本读写 `$MODPATH` | 正常（在私有 ns 内） |
| `su -c ls /data/adb` | 与普通进程一致（除最小文件） |
| 断电模拟（`reboot -f` 前 kill） | vault 不损坏，最多丢最后一次未提交变更 |
| 回滚演练 | 恢复旧布局成功 |

---

## 7. 风险

| 风险 | 缓解 |
|---|---|
| mount namespace 在部分厂商 init 上不可用 | 启动时自检；失败则回退旧布局（打日志，不阻断开机） |
| 内核早于 xudc 读 allowlist | 内核保留旧路径兜底 + 新路径优先 |
| 模块脚本假设 `/data/adb` 真实存在 | 私有 ns 内路径一致，理论上无感；实测逐个模块验证 |
| SELinux 标签（tmpfs → `xecpro_file`） | 启动时 `restorecon` + 显式 `chcon`；sepolicy.rule 补规则 |
| 日志/崩溃丢失 | 崩溃前同步写 `/data/misc/xec/log/` |

---

## 8. 给实现者的任务拆分（建议顺序）

1. **T1**：`ns.rs` 骨架 + 启动自检（不改任何路径，只验证 unshare/mount 可用）；
2. **T2**：`vault.rs` 打包/解包 + 单测（在 `/data/local/tmp` 上跑）；
3. **T3**：`defs.rs` 路径抽象 + `builtin.rs` 改写到 tmpfs（先只搬 `tricky_store`）；
4. **T4**：bind mount 到 `/data/adb`，验证模块脚本与引擎正常；
5. **T5**：内核路径迁移（allowlist/ap）+ 兼容兜底；
6. **T6**：迁移旧布局 + 回滚开关；
7. **T7**：管理器改为全走 CLI；
8. **T8**：全量回归 + 检测器复测（Maple/春秋）。

每步都要能独立回退；T3 之前不得合并到发布分支。
