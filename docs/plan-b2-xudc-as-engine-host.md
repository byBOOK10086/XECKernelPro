# 方案 B2：XUDC 作为引擎宿主（寄生式部署）

> 前置阅读：`docs/plan-b-memory-only-deployment.md`（方案 B）。
> 本文是用户提出的**更进一步**的设想：**xudc 不再只是 ksud 的改名，而是我们自有引擎的宿主（carrier）**，引擎"寄生"在 xudc 里，`/data/adb` 不留任何东西。
> 目标读者：实现工程师或 AI。

---

## 1. 用户设想（原话整理）

- XUDC **不再承担原本（ksud）的作用**，而是**承载引擎等我们自己的东西**；
- 要求 **ADB 不留东西** —— 把引擎等**全部寄生在 xudc 里**。

拆成可执行的定义：

1. `xudc` 二进制 = **引导器 + 引擎宿主 + 最小兼容层**；
2. 自有引擎（OMK/TEE、TA_enhanced、keybox、隐藏包）**以只读资源形式存在于 xudc 的 ELF 内**；
3. 运行期引擎从 **内存**（memfd）或 **tmpfs** 启动，不写 `/data/adb`；
4. `/data/adb` 对外（普通进程/检测器）应接近出厂状态。

---

## 2. 可行性判断（先说结论）

| 能力 | 可行性 | 说明 |
|---|---|---|
| 引擎二进制**嵌入** xudc | ✅ 已具备 | `rust-embed` 已把 `builtin/**` 编进二进制（`assets::BuiltinAsset`） |
| 引擎**从内存执行**（不落盘） | ✅ 可行 | `memfd_create` + 写 ELF + `fexecve`/`/proc/self/fd/N`；Android 5.10 支持 |
| OMK 需要**目录**（config/log/libs） | ⚠️ 需变通 | OMK 路径写死 `/data/misc/keystore/omk`；用**私有 mount namespace** 把 tmpfs bind 上去（真实目录保持空） |
| OMK 注入 keystore2 的 `.so` | ⚠️ 需验证 | injector 传的是路径；可用 `/proc/<pid>/fd/<n>`（memfd）或 tmpfs 路径，需实测 SELinux `execute`/`map` 权限 |
| 第三方模块（HMA/ReZygisk 等） | ❌ 不能"寄生" | 它们是**用户安装的独立模块**，有自己的脚本/二进制；只能迁移到 vault+tmpfs，或保持现状 |
| `/data/adb` **完全零残留** | ⚠️ 取决于内核 | 内核开机要读 `.allowlist`（初始命名空间）；改内核路径后可达标，见 §5 |

**结论**：自有引擎"寄生"完全可行；"ADB 什么都不留"需要**内核配合改一个路径**，否则至少保留 1 个 600 权限的单文件。

---

## 3. 架构：xudc 的三重身份

```
xudc (单二进制, 内嵌全部自有载荷)
├── ① Bootstrap：早期启动、建私有 mount namespace、准备 tmpfs/memfd
├── ② Engine Host：把内嵌的 OMK/TEE/TA 载荷以内存或 tmpfs 形式"长出来"并托管生命周期
└── ③ Compat Daemon：仅保留 root 必需能力（su 分发、模块列表、boot-patch、sepolicy）
```

**与现状的区别**：现在 xudc 是"把载荷解包到 /data/adb 的安装器"；B2 里 xudc 是"**载荷的宿主**"，载荷没有独立的磁盘存在形式。

### 3.1 引擎的三种"长出来"的方式

| 方式 | 做法 | 优点 | 风险 |
|---|---|---|---|
| **M1 memfd（最"寄生"）** | 内嵌 ELF → `memfd_create` → 写入 → `fexecve`；依赖的 `.so` 也走 memfd，用 `/proc/self/fd/N` dlopen | 磁盘零痕迹；生命周期与 xudc 绑定 | SELinux 对 anon inode 执行/映射的限制；OMK 的 `argv[0]`/`/proc/self/exe` 相关逻辑要适配 |
| **M2 tmpfs（推荐）** | 内嵌载荷解到 `/dev/.xudc_hidden/engine`（tmpfs，root-only），引擎从那里跑 | 兼容性最好；路径是真实文件；重启即消失 | 仍是"文件"，但不在 `/data/adb`，普通进程不可见 |
| **M3 静态链接** | 把 OMK 作为库链进 xudc，直接调 `run()` | 真正一体化 | OMK 是独立 Rust 工程（GLA v4），改链接方式=衍生作品，许可与维护成本高 |

**建议**：M2 为第一阶段（低风险），M1 作为第二阶段优化。文档其余部分按 M2 描述，M1 的差异点单独标注。

### 3.2 目录与命名空间

```
真实文件系统（系统命名空间，检测器可见）
  /data/adb/                     ← 只剩内核必需的 1 个文件（或改内核后为空）
  /data/misc/xec/vault.tar.zst   ← 唯一的持久化容器（状态，非引擎）

xudc 私有命名空间（只有 xudc 及其子进程可见）
  /dev/.xudc_hidden/engine/      ← tmpfs：引擎二进制、libs、config 模板
  /dev/.xudc_hidden/state/       ← tmpfs：modules、tricky_store、omk 运行态
  bind mount:
     /data/adb/modules           → state/modules
     /data/adb/tricky_store      → state/tricky_store
     /data/adb/omk               → state/omk
     /data/misc/keystore/omk     → engine/omk-runtime   ← 满足 OMK 写死路径
```

> 关键点：**引擎仍然看到它熟悉的绝对路径**，但那些路径在真实文件系统里是空的。检测器看到的 `/data/misc/keystore/omk` 也不存在或为空。

---

## 4. 引擎宿主生命周期（xudc 侧）

1. `init` 拉起 xudc（`/data/adb/xudc` 或迁移后的 `/data/misc/xec/xudc`）；
2. `unshare(CLONE_NEWNS)` + `make-rprivate`；
3. 建 tmpfs（`/dev/.xudc_hidden`，size 按载荷体积 + 余量，例如 256 MB）；
4. 从 ELF 内嵌资源解出 engine 树（M2）或准备 memfd（M1）；
5. bind mount 到 §3.2 的路径；
6. 启动引擎：`spawn engine/keymint --config ...`（子进程继承命名空间）；
7. 健康检查：`fallback=false`、注入标记（`/proc/<keystore2>/maps` 含引擎 .so）；
8. 崩溃重启：指数退避，最多 N 次；全部失败则只记录，不影响 root 功能；
9. 退出/关机：销毁 tmpfs（无残留），状态按需写 vault。

---

## 5. 内核侧改动（"ADB 零残留"的关键）

| 文件 | 改动 |
|---|---|
| `kernel/policy/allowlist.c` | `.allowlist` 路径 `/data/adb/ksu/.allowlist` → `/data/misc/xec/allowlist`（新路径优先，旧路径兜底） |
| `kernel/apatch/auth.c`、`suallow.c`、`compat.c` | `/data/adb/ap/*` → `/data/misc/xec/ap/*` |
| `kernel/ksu.c` 初始化 | 同步新路径 |

不改内核 → 至少保留 `/data/adb/ksu/.allowlist`（0600，无目录结构），其余可清零。

---

## 6. 需要改的文件（xudc 侧）

| 文件 | 改动 |
|---|---|
| `src/defs.rs` | 路径全部改为 `EngineRoot`（tmpfs）/`VaultRoot`；`ADB_DIR` 仅保留内核兼容最小文件 |
| **新增** `src/host.rs` | 引擎宿主：内嵌资源的解包/memfd、spawn、健康检查、重启策略 |
| **新增** `src/ns.rs` | unshare、tmpfs、bind mount、标签恢复（方案 B 已有设计，直接复用） |
| `src/builtin.rs` | 解包目标 `/data/adb/ksu/builtin` → `EngineRoot`；不再写 `/data/adb/tricky_store` |
| `src/assets.rs` | 资源读取接口改为"直接提供给 host"，不再以安装包形式落盘 |
| `src/main.rs` | 启动顺序：ns → host → compat daemon；退出时清理 |
| `src/module.rs` | 模块安装/启停写入 `state/modules`（tmpfs）+ 提交 vault（若允许第三方模块） |
| `src/susfs_module.rs` | 生成物写 tmpfs，不再写 `/data/adb/modules` |

---

## 7. 第三方模块怎么办（必须明确）

B2 的"寄生"只覆盖**我们自有的引擎与载荷**。用户自行安装的模块（HMA、ReZygisk、LSPosed…）有三种处理：

| 选项 | 说明 |
|---|---|
| **S1 保持现状** | 仍落 `/data/adb/modules`（无法避免，它们是用户资产） |
| **S2 迁到 vault + tmpfs** | 与自有载荷同样处理；模块脚本路径不变；需要模块格式兼容层 |
| **S3 禁止外部模块** | 只允许 xudc 内嵌的"插件包"，生态封闭 |

建议默认 **S2**（兼顾干净与兼容），把"是否允许外部模块"做成开关。

---

## 8. 验收标准

1. `adb shell`（非 root）/ 检测器遍历 `/data/adb`：无 `tricky_store`、`omk`、`modules`、`ksu/builtin`；
2. TEE：`fallback=false`、keystore2 已注入；
3. 重启后：引擎自动恢复、keybox 状态保持（vault）；
4. root 功能全绿：su、模块启停、boot-patch、SUSFS、软重启；
5. 卸载/停用后：tmpfs 自动销毁，无残留进程与文件。

---

## 9. 风险清单

| 风险 | 影响 | 缓解 |
|---|---|---|
| memfd 执行被 SELinux 拒绝（`anon_inode`） | 引擎起不来 | 先走 M2 tmpfs；M1 需实测并补 `xecpro` 域规则 |
| OMK 依赖 `/proc/self/exe` 或 argv[0] | 引擎行为异常 | 启动时把 argv[0] 指向真实路径（tmpfs） |
| 命名空间与厂商 init 冲突 | 开机失败 | 启动自检 + 回退旧布局 |
| 引擎升级需要重编 xudc | 发版耦合 | 保留"外部引擎目录"覆盖开关（调试用） |
| 第三方模块迁移破坏兼容 | 用户模块失效 | 先只搬自有载荷，第三方用 S1 过渡 |

---

## 10. 实施顺序（给执行者）

1. **T1** `ns.rs` + tmpfs + bind mount 骨架（不改业务路径，只验证可行性）；
2. **T2** `host.rs`：把 tricky_store/OMK 载荷从 `builtin/` 解到 tmpfs 并启动（M2）；
3. **T3** 把 `/data/adb/tricky_store`、`/data/adb/omk` 切到 tmpfs 视图，验证 `fallback=false`；
4. **T4** 内核 allowlist/ap 路径迁移 + 兼容兜底；
5. **T5** 迁移旧布局到 vault，验证回滚；
6. **T6** M1（memfd）实验分支，仅在有 SELinux 规则保障后启用；
7. **T7** 第三方模块 S2 迁移（可选）；
8. **T8** 全量回归 + Maple/春秋复测。

每步独立可回退；T2 完成即可先让"自有引擎不落 `/data/adb`"，T4 完成后 `/data/adb` 才真正干净。
