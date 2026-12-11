# 发布资格验收报告

2026-12-11，codex/next-31455，HEAD ff509fbac15b83e7c60a3995b2aab14ca5ba2422。最终资格为 **BLOCKED**。P0-A、P0-B 未关闭，31461 已公开使用。本轮未达到正式 RC 构建前置条件。

| 门禁 | 状态 | 当前证据与退出条件 |
| --- | --- | --- |
| G1 源码完整性 | PASS | 分支、提交、版本和未提交状态已记录。候选建立前仍需冻结实际源码和构建输入 |
| G2 工程质量 | BLOCKED | 完整 Windows Host 33/35。隔离 fixture 的第三轮证据为 34/35。本轮仍有 BTF 契约失败，重建可信标准 fixture 前完整测试未达门禁 |
| G3 安全边界 | BLOCKED | 真机 Root 与 Enforcing 已观察。Manager 授权链、M9 行为、SELinux 最小权限待验收 |
| G4 模块安全 | BLOCKED | 归档 7/7，配置并发 1/1。真机生产安装失败以及生命周期未闭环 |
| G5 启动安全 | BLOCKED | 启动事务 Host 14/14，真机分区只读。冷启动、回读、回退及独立救援缺证据 |
| G6 供应链 | BLOCKED | 历史 13 资产、389 条目已核对。实际对应源码、许可证和授权缺失 |
| G7 构建一致性 | BLOCKED | 实发标签与构建提交不同。已修复工作流配置与本地守卫，真实 CI、候选构建和完整产物证明待验证 |
| G8 APK 验收 | NOT_TESTED | 历史 APK 已验签和读取 Manifest。待正式候选字节、正式签名及静态复核 |
| G9 真机运行 | BLOCKED | 同设备隔离安装、启动、重启进程、升级与卸载通过。待候选的系统联调与稳定性 |
| G10 发布链 | BLOCKED | 发布脚本离线 7/7。待验证 GitHub 目标标签、实际资产摘要与 OpenList 独立镜像 |

## 证据索引

- [实测和未执行项](TEST_REPORT.md) · [修复与改动](BUG_FIX_REPORT.md) · [风险和后续条件](UNRESOLVED_ISSUES.md)
- [设备基线](DEVICE_BASELINE.md) · [设备验收](DEVICE_ACCEPTANCE.md) · [日志和测试 APK](DEVICE_TEST_LOG.md) · [失败项](DEVICE_FAILURES.md) · [救援条件](DEVICE_RECOVERY_RECORD.md)
- [历史资产](RELEASE_COMPONENT_INVENTORY.md) · [SBOM](SBOM.json) · [许可证](THIRD_PARTY_LICENSE_AUDIT.md) · [来源](SOURCE_PROVENANCE.md) · [分发授权](REDISTRIBUTION_AUTHORIZATION.md)

后续需要同时取得 P0-B 逐资产证明、独立恢复证据及版本冲突处理。正式候选需使用超过已公开最大值的 versionCode、全新标签和可信签名，并用相同 SHA-256 的 APK 做最终真机验收。
