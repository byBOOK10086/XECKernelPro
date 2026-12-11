# 设备失败与未完成项

| 观察 | 影响与后续验收 |
| --- | --- |
| getprop -w 退出 255，invalid option -- w | 当前 ROM 不支持该调用。M12 需以真实启动时间线验收轮询分支 |
| 槽 a 的 is-slot-marked-successful 退出 70 | 槽 a 可启动标志存在，成功启动证据缺失。与本次槽 b 观察一起纳入救援前置 |
| Bootloader 只读属性报告 locked / green | 源码存在改写启动属性的路径。实际状态须从独立入口确认，避免把运行态属性作为刷写授权依据 |
| 当前 ROM 的 /data/adb/modules 与 /data/adb/ksu 为 0777，标签 adb_data_file | 父目录 /data/adb 为 root:root 0700。普通 ADB Shell 读取父目录被拒，对两个子目录的只读可写性探测均退出 1。其他调用域和业务写入者的权限矩阵仍待验证 |
| Tricky Store 静态策略含 file、dir、sock_file、process 通配 | P1 潜在风险。需要真实操作对应的最小权限与合法操作回归；当前 AVC 样本不足以闭环 |
| 候选 APK、生产模块安装失败恢复及真机刷写 | 见验收矩阵。当前连接支持只读和隔离安装，P0-A 仍开放 |

[实际命令与返回](DEVICE_TEST_LOG.md) · [目录权限探测](../../_scratch/next-31455/release-qualification-20261211/device-path-access.json) · [设备验收](DEVICE_ACCEPTANCE.md)
