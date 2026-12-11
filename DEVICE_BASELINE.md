# 真机基线

2026-12-11 检测到一台在线 ADB 设备。命令和输出均以 `<device>` 代替序列号。

| 项目 | 实测 |
| --- | --- |
| 型号 | 22122RK93C，设备代号 rembrandt |
| Android | 14，API 34，arm64-v8a |
| 内核 | 5.10.226-android12-9-00047-g4968e29b7f92-ab12786767 |
| Build Fingerprint | Redmi/rembrandt/rembrandt:14/UP1A.231005.007/OS2.0.25.0.UMMCNXM:user/release-keys |
| 系统报告的安全补丁级别 | 2025-11-01 |
| Bootloader 属性 | flash.locked=1，verifiedbootstate=green，vbmeta.device_state=locked。属性与用户描述不一致，实际 Bootloader 状态待独立验证 |
| 身份 | ADB shell UID 2000。su -c id 返回 UID 0、u:r:xecpro:s0 |
| SELinux | Enforcing |
| 启动与槽位 | sys.boot_completed=1，活动槽 _b，bootctl 返回 1。两个槽位均报可启动。槽 b 标记成功，槽 a 查询退出 70 |
| 存储 | 根挂载 erofs 只读，/data 为 f2fs 读写。设备 df 的 data 相关行报告约 93 GiB 可用 |
| 已装 Manager | com.xecpro.kernel，31461，v31459-2e209b84-27-g728421a。启动入口可解析。采集时进程未运行 |
| 已装 APK SHA-256 | 38c285d4175bd98a6c0a0c168231289f757fcbca6ad1015db4d6c8def6850658 |
| 模块目录 | 2 个活动目录，禁用和删除标记均为 0。更新目录无暂存模块 |
| Root 策略 | 仅确认 ADB Shell 的现有 Root 授权。Manager 和普通应用的授权、拒绝、撤销仍待验收 |

[ADB 基线](../../_scratch/next-31455/release-qualification-20261211/device-readonly.json) · [恢复只读记录](DEVICE_RECOVERY_RECORD.md)
