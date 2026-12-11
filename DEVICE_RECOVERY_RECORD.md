# 启动与恢复记录

## 只读结果

活动槽 _b。bootctl get-current-slot 返回 1。槽位 0、1 的 is-slot-bootable 均退出 0。is-slot-marked-successful 对 0 退出 70，对 1 退出 0。标准路径 boot_txn.state 和其 .tmp 文件均未出现，其他备份位置与备份内容待确认。

| 分区 | 槽 a | 槽 b |
| --- | ---: | ---: |
| boot | 67,108,864 字节，sdc43 | 67,108,864 字节，sdc72 |
| vendor_boot | 67,108,864 字节，sdc44 | 67,108,864 字节，sdc73 |
| vbmeta | 8,388,608 字节，sdc14 | 8,388,608 字节，sdc17 |
| init_boot / recovery | 探测路径无块设备 | 探测路径无块设备 |

[实际命令](../../_scratch/next-31455/release-qualification-20261211/device-recovery-readonly.json) · [分区容量](../../_scratch/next-31455/release-qualification-20261211/device-package-probe.json)

## 2026-12-11 真机写入与恢复

- 在 `rembrandt` 的独立 Bootloader fastboot 确认 `unlocked: yes`、活动槽 `b`、`boot_b` 容量 67,108,864 字节。双槽 boot、vendor_boot 和 vbmeta 共六份完整原件已保存在 `D:\XECKernel-backend-20261211\partitions`。设备侧与主机侧的全量 SHA-256 均一致。
- fastboot 将 `boot_b` 的原件写回原分区。写入成功后重启，启动 ID 变化，设备从 `_b` 完成启动。回读 SHA-256 为 `4cb24317839d44f55898a5c4b7a17c407a22e0d5cff03addbc4c6eb269ddf6dc`。SELinux 为 Enforcing，已授权的 ADB Shell 可调用 `su`。
- Android 候选 `xudc` 通过正式 `boot-patch --no-install --partition boot --kmi android12-5.10 --flash` 路径刷写。先确认预览镜像和分区原件逐字节相同。刷后读取 `armed` 状态、确认回读标记与分区摘要。重启后现装的启动钩子清除了事务及标记。
- 重新建立同一字节的事务，将测试事务相位设为 `rolling_back` 后重启。启动后事务、回读标记与损坏日志均不存在，分区全文和回滚快照的 SHA-256 仍匹配。logcat 未采集到回滚完成行。恢复手机上原有历史事务备份后再次重启，设备正常进入 `_b`，分区哈希和 Enforcing 状态通过复查。
- 仍待验收的场景包括内容有实际变化的发布候选、启动失败触发的 A/B 自动回退及断电中断。记录与校验清单位于 `D:\XECKernel-backend-20261211`。
