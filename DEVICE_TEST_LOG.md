# 设备测试日志

执行日期 2026-12-11。日志文件记录参数、返回码、输出和断言。ADB 序列号已替换。

| 过程 | 实测 |
| --- | --- |
| 启动与分区能力 | adb shell getprop sys.boot_completed 返回 1。getprop -w 返回 255，stderr 为 getprop: invalid option -- w。分区容量、槽位和事务日志存在性检查完成 |
| SELinux | 首次采样 1800 条最近日志中 70 条 AVC，28 条关键词命中。稍后的普通 ADB 日志窗口提取到 24 条相同的 untrusted_app 对 shell_test_data_file 的目录 search 拒绝，不能覆盖项目权限矩阵 |
| 隔离 Android 包 | 同一一次性签名的两个版本，包名 org.xecpro.qualification.probe20261211。签名证书 SHA-256 为 15ad0beb48a8956d5fc1496fad596deb933efb260be7f4a88ed2a6a15a20df17 |
| 安装与运行 | adb install 返回 Success，设备端 SHA-256 等于版本 1。am start -W 返回 Status: ok，记录启动日志和私有数据。am force-stop 后 pidof 无进程，重启后读取到原数据 |
| 更新 | adb install -r 返回 Success，设备端 SHA-256 等于版本 2。启动后仍能读取原私有数据 |
| 清理 | adb uninstall 返回 Success。pm path 返回 1，run-as 返回 unknown package。现有 XECKernelPro APK 前后 SHA-256 相同 |
| 断言 | 22 项通过 |

| 测试产物 | SHA-256 |
| --- | --- |
| [probe-1.apk](../../_scratch/next-31455/release-qualification-20261211/device-package-probe/probe-1.apk) | 3b74513e1a0aec124b777106cbecf260b44e336c67de6e142570cca802e3d36f |
| [probe-2.apk](../../_scratch/next-31455/release-qualification-20261211/device-package-probe/probe-2.apk) | 130723b7238423191b01378df4559324323a2bed28905bb4f38859f48e32d199 |

[ADB 逐命令日志](../../_scratch/next-31455/release-qualification-20261211/device-package-probe.json) · [采集和构建脚本](../../_scratch/next-31455/release-qualification-20261211/device-package-probe.py) · [AVC 聚合与槽位查询](../../_scratch/next-31455/release-qualification-20261211/device-recovery-readonly.json)
