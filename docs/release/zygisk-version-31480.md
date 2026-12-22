# Zygisk 识别到的 KSU 版本过低：原因与修复（31480）

## 现象

Zygisk Next / ReZygisk 的日志或模块安装脚本里把本内核识别成旧版 KernelSU，
部分功能（模块卸载、denylist/排除列表、命名空间接管）被降级或跳过。

## 原因

内核给「非管理器」调用者报告了一个**兼容窗口**版本号，而不是真实版本：

- `uapi/supercall.h`：`KSU_COMPAT_REPORTED_VERSION = 11999`
- `kernel/supercall/dispatch.c` 的 `do_get_info()` / `do_get_info_legacy()`
- `kernel/hook/prctl_compat.c` 的 `CMD_GET_VERSION`

这个值的来历：本 fork 的真实版本是 `version.properties` 的 3xxxx（当前 31480），
远超 2023 年那代 Zygisk Next 的 `MAX_KSU_VERSION = 20000`——那代只走
`prctl(0xdeadbeef, CMD_GET_VERSION)`，会把它判成 `Abnormal` 并关掉全部功能；
而 ReZygisk 的 `MIN_KSU_VERSION` 只有 10940。为了两边都过，我们统一收敛到 11999。

问题在于：现在的消费者（Zygisk Next 1.x / ReZygisk v1.0.0 的 zygiskd）已经改走
**ioctl `KSU_IOCTL_GET_INFO`**（我们的 v3 接口，`SYS_reboot` 拿 fd 后 ioctl），
这条路没有 20000 上界，但会按「KernelSU 1.0+」判最低版本；`11999` 于是被识别成
「KSU 版本太低」。

## 修复（31480）

按接口拆开，各服务一代消费者：

| 接口 | 使用者 | 报告版本 |
|---|---|---|
| `ioctl KSU_IOCTL_GET_INFO` | Zygisk Next 1.x、ReZygisk、自家 ksud/管理器 | **`KERNEL_SU_VERSION`（真实版本，当前 31480）** |
| `prctl CMD_GET_VERSION`、legacy ioctl GET_INFO / GET_VERSION | 2023 年那代 Zygisk Next | 仍为 `KSU_COMPAT_REPORTED_VERSION`（11999） |
| 管理器 | 管理器 App | 真实版本（本来就如此） |

旧接口保持 11999 是为了不被旧 ZN 判 `Abnormal`；新接口给真值后，新一代消费者
不会再把我们当「旧版 KernelSU」。

## 注意

- 这是**内核**改动，需要刷新的内核才能生效：AK3 GKI 卡刷包，或用管理器重新修补
  `init_boot`/`boot` 写入新的 LKM（`kernelsu.ko`）。只更新管理器 APK 不够。
- 若更新内核后仍报「too low」，说明该 Zygisk 版本仍走 prctl 老接口，需要把
  `KSU_COMPAT_REPORTED_VERSION` 再抬到 20000（旧 ZN 的上界判断是 `> 20000` 才
  Abnormal，理论上 20000 仍安全），届时再做一版。
- 模块脚本看到的 `KSU_KERNEL_VER_CODE` / `KSU_VER_CODE` 一直由 ksud 注入为编译期
  真实版本（`get_common_script_envs` 的注释），不受这里影响。
