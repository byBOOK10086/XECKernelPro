# COLLAB-STATE — 交接与历史记录

> 本文件已脱敏并降级为**历史快照 + 交接入口**。旧版本中的本机绝对路径、一次性
> worktree/分支名、旧 run/commit 编号已移除；这些内容不再代表当前仓库状态。
> 当前状态请以仓库实际代码、`version.properties`、最近 `git log` 与 CI 结果为准。

## 交接入口（当前）

- 会话级交接：主工作区的 `_scratch/CODEX-HANDOFF-*.md`（按生成时间取最新一份）。
  该目录不随本仓库提交，属于本机草稿区。
- 历史轮次与用户诉求索引：主工作区的 `_dsh_handoff/session-*-handoff.md` 与
  `session-*-user-turns.md`（若存在）。
- 这两处都是历史快照，不是实时同步；与代码冲突时以代码为准。

## 分支与版本约定（当前）

- 公开版本号只有一个真源：仓库根 `version.properties` 的 `versionCode`。
  它同时供内核（`kernel/Kbuild`）、Manager APK（`manager/build.gradle.kts`）和
  发布 tag 使用；不要从提交数或分支名推导版本号。
- 版本号只增不减，由 `scripts/check_version_monotonic.py` 守卫。
- 构建/发版走 `.github/workflows/build-xecpro.yml` 的 `workflow_dispatch`：
  `publish=false`（默认）只出构建产物；`publish=true` 才创建 Release，tag 形如
  `v<versionCode>-<短 sha>`；`semver` 可选用于语义化 tag。
- 工作树是临时性的；不要在本文件或任何提交里记录本机绝对路径。
- 截至 2026-12-16，本工作树在分支 `codex/next-31455`，`version.properties`
  为 `versionCode=31464`（请以文件为准）。

## 历史快照（2026-11-04，路径已脱敏）

以下是旧接力页里保留下来的经验条目，只作为历史参考；其中提到的分支、run、commit
和本机脚本都可能已经失效。

### 已完成的批次（当轮）

- D4 全 KPM 移除及后续多批修复（kstorage、task_work、死码清理等）曾在一轮中完成；
  具体 commit 不再列出，请查 `git log`。

### 防误删铁律（血泪）

- `XcGlassKernel.kt`、`ObserveAsEvents.kt`、`XecPreload.kt`（manifest zygotePreloadName）、
  `DragGestureInspector.kt`（顶层 `inspectDragGestures`）、`OS3BgFrag.kt`（顶层 `OS3_BG_FRAG`）
  都**不是**死码，已各自被主 AI 撤回误判。
- `settings_themes_active`、`xec_widget_*` 被 `res/layout/xec_score_widget.xml` 与
  `res/xml/xec_score_widget_info.xml` 以 `@string/` 引用，不是死字符串。
- `kernel_profiles/*.conf`、webview CSS 资源、Lens/Vibrancy/ClearGlassShader、`KSU_SUSFS_*` Kconfig、
  `lkm_image*`/`boot_patch.rs` 的 `#[test]` 资产——都不许删。

### 探针盲区

- 常量名 ≠ 文件名（`OS3_BG_FRAG`）。
- 扩展函数接收者形态（`fun PointerInputScope.name()`）。
- 表达式体函数（`fun x() = ...`，没有花括号 → 块匹配删除会越界吞掉下一个声明）。
- 死字符串探针语料必须包含 `res/**/*.xml` 的 `@string/` 引用与 manifest 非组件属性。
- 删函数后必须回扫孤儿 KDoc/注解（`@Composable` 悬空会导致 “Expecting a top level declaration”）。

### 已固化的守卫

- `scripts/check_no_kpm.py`：全库反向守卫，已挂进 `.github/workflows/build-xecpro.yml`
  的 `guards` job。
- 旧的本地全量检查脚本（`_scratch/run_all_checks.sh`，不随仓库提交）已被上述仓库内守卫取代；
  本地复现时直接运行 `build-xecpro.yml` 的 guards 步骤对应的 `scripts/*.py`。

### 已移除的本机驱动段落

- 旧版本中关于 ZCode CDP 驱动脚本、固定调试端口、本机截图/会话 ID 的段落仅适用于当时
  那台机器，已整体删除；不要把它们当作仓库约定。
