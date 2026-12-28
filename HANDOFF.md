# HANDOFF

## 当前总目标与验收标准
根据 C:\Users\Lenovo\Desktop\审计.md 优化 XECKernelPro 首页状态与更新流程，修复 N-35、N-36、N-37，并通过静态回归和 Android Kotlin 编译。验收标准是三态守护组件状态不误导、关闭自动更新后不发后台请求、Suki 与 Miuix 首页消费同一更新状态，且编译成功。

## 已完成改动清单
- `manager/app/src/main/java/me/weishu/kernelsu/ui/screen/home/HomeUiState.kt`
  - 增加 `DaemonProbeStatus` 的 PRESENT/MISSING/UNKNOWN 三态。
  - 仅在明确 MISSING 时显示重装告警，UNKNOWN 显示重试提示。
- `manager/app/src/main/java/me/weishu/kernelsu/ui/viewmodel/HomeViewModel.kt`
  - root 探测失败保留 UNKNOWN，不再将 `rootDetails == null` 映射为缺失。
  - 区分自动版本检查与用户主动刷新，设置关闭时跳过自动网络请求。
- `manager/app/src/main/java/me/weishu/kernelsu/ui/screen/home/HomeMiuix.kt`
  - 增加未知守护状态的可重试提示。
  - 手动刷新获得的更新不会因自动检查开关关闭而被隐藏。
- `manager/app/src/main/java/me/weishu/kernelsu/ui/screen/home/HomeSuki.kt`
  - 增加与 Miuix 同源的更新卡、下载入口和未知守护状态提示。
- `manager/app/src/main/java/me/weishu/kernelsu/ui/screen/tools/XecScoreCard.kt`
  - 评分卡把 UNKNOWN 显示为“未检测”，避免显示为离线。
- `manager/app/src/main/res/values/strings.xml`
- `manager/app/src/main/res/values-zh-rCN/strings.xml`
  - 增加未知守护状态文案。
- `scripts/test_home_audit_fixes.py`
  - 增加 N-35/N-36/N-37 回归守卫。
- 已提交：`15891b8 manager: close home audit regressions`

## 已运行验证与真实结果
- `python -B -X utf8 -m unittest scripts.test_home_audit_fixes scripts.test_startup_perf scripts.test_ci_coverage scripts.test_privilege_ui_removed scripts.test_server_metadata -v`
  - 24 项通过。
- `python -B -X utf8 -m unittest test_release_identity -v`（在 `scripts` 目录）
  - 12 项通过。
- XML 解析 `values/strings.xml` 与 `values-zh-rCN/strings.xml`
  - 通过。
- `git diff --check`
  - 通过。
- `$env:ANDROID_HOME='C:\Android\Sdk'; $env:ANDROID_SDK_ROOT='C:\Android\Sdk'; .\gradlew.bat :app:compileDebugKotlin --no-daemon --console=plain`
  - `BUILD SUCCESSFUL`。
- 完整 `python -m unittest discover -s scripts -p 'test_*.py'`
  - 75 项中除 1 个环境相关导入失败外，其余通过。失败是 `test_stealth_gesture` 临时 Rust 测试调用 `rustc` 时缺少 MSVC `link.exe`，与本次改动无关。
- 远端同步未完成：`git fetch newrepo codex/next-31455` 因 `github.com:443` 连接失败。基线为审计固定快照 `5ccd1de`，原始仓库的未提交改动未被覆盖。

## 未完成事项与下一步第一条指令
1. 如需继续处理审计中的 N-15、G1/G2、N-19、N-38/N-43，先执行 `git -C . status --short --branch` 并读取本文件与 `审计.md`。
2. 远端网络恢复后执行 `git fetch newrepo codex/next-31455`，比较远端 SHA 与基线，禁止直接覆盖原 `KernelSU-main`。
3. 若要做真机验证，连接设备后执行 `adb devices`，再按审计矩阵记录机型、Android/KMI、提交和结果。

## 关键约束与已排雷结论
- 修改在 `C:\Users\Lenovo\Desktop\kernelSU\_audit_work\XECKernelPro-58a7564d521ea9394e0e5a160eba6f1a94e3b49e0.work` 的独立 Git 副本完成。
- 原始 `C:\Users\Lenovo\Desktop\kernelSU\KernelSU-main` 位于 `upstream-sync`，有 40 项未提交改动，未执行覆盖式 pull 或 reset。
- 回滚基线分支为 `audit-fixes-base`，指向提交 `5ccd1de`。
- 未写入真实 API Key、Token、密码或私钥。
- 没有设备连接，未执行 APK 安装、重启、TEE 证明或真机 UI/无障碍验收。
