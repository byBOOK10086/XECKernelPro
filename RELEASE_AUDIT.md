# XECKernelPro 正式发布审计

2026-12-11。工作树 codex/next-31455，HEAD ff509fbac15b83e7c60a3995b2aab14ca5ba2422，versionCode 31461。工作树包括已存在的未提交前后端修改。本轮生产代码修改集中于 GitHub 发布工作流和守卫。

## 生产链检查

| 执行链 | 当前证据 | 门禁缺口 |
| --- | --- | --- |
| 外部 ZIP → 解包 → 脚本 → 安装锁 → 模块持久化 | 生产校验器 7 项 Host 回归通过。安装锁、提交和恢复链已在第三轮追踪 | 实际 Android 安装失败回滚、所有写入者、stamp 同长度损坏、跨重启状态仍需验证 |
| Android 应用 → Manager → Root 服务 → 内核 UAPI | 真机 shell 和 Root 可区分，三份 UAPI 镜像一致。M9 静态检查显示请求容量小于写回范围时拒绝。零值语义相对基线改变，仓库三份头和内核分发器有定义，未找到现行仓库调用端 | 旧客户端范围、授权拒绝/撤销、SELinux 最小规则及普通应用运行覆盖 |
| 启动镜像目标 → 事务 → 分区写入 → 冷启动/恢复 | 14 项决策测试通过。真机确认分区映射和槽位，槽 a 缺成功启动标志 | 需独立救援验证、匹配镜像、完整外部备份和明确批准 |
| 源码 → CI → 标签 → APK/ZIP/KO | 证实历史标签和构建 SHA 不匹配。新守卫检查提交、远端标签、历史版本、APK Manifest、签名和摘要 | 守卫尚待 GitHub 真实流水线验证。仍有其他浮动引用、供货资产证据缺口。CI 对独立 LKM 按 head_sha 匹配，分支前移时仍可能等待超时 |
| GitHub → OpenList → 客户端 | 离线发布脚本 7 项通过，包含摘要拒绝、业务错误和回读 | 真实发布端鉴权、重复、断网及公开回读待独立环境验证 |

## 新发现及严重等级

- P1 发布身份守卫。历史发版可让 GitHub 用默认分支创建标签，代码版本和公开标签在实发中已错位。旧版本守卫未比较 SemVer 发布资产，Git 查询失败仍退出 0。现有版本 31461 已被占用。补丁及本地回归完成，生产验收待执行。 [实际修复](BUG_FIX_REPORT.md)
- 设备权限观察。/data/adb/ksu 和 /data/adb/modules 为 0777，父目录 /data/adb 为 root:root 0700。普通 ADB Shell 对两个目录的可写性探测均被拒。完整应用域矩阵仍待取证。 [真机观察](DEVICE_FAILURES.md)
- P0-A 设备安全验收仍阻断。当前运行态报告 locked，活动槽 b，槽 a 没有成功启动标志。未核验独立救援。 [恢复记录](DEVICE_RECOVERY_RECORD.md)
- P0-B 供应链仍阻断。历史包字节已盘点。OMY 1.3.0、两份敏感资产、逐 KMI 对应源码及依赖构建图存在证据缺口。 [供应链清单](RELEASE_COMPONENT_INVENTORY.md) · [授权](REDISTRIBUTION_AUTHORIZATION.md)

[门禁登记](RELEASE_QUALIFICATION_REPORT.md) · [本轮测试](TEST_REPORT.md) · [未决项](UNRESOLVED_ISSUES.md)
