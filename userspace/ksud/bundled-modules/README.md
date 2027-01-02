# KMI module payloads

The Android xudc build can embed two independent upstream module release ZIPs.
Run `python3 .github/scripts/stage-kmi-modules.py` at the repository root to
populate this directory before compiling xudc. The device does not fetch
anything. On Android 10 or newer, a normal kernel-state boot installs ReZygisk
and HMA-OSS as **standard modules** into `/data/adb/modules/<id>` by running
their own upstream `customize.sh` through ksud's `installer.sh` with
`BOOTMODE=false`, before module policies and boot scripts run. ReZygisk is
enabled by default and immediately usable (nothing is placed in `builtin/`).
Both modules appear on the Manager's module page and support enable/disable,
update and uninstall like any user module. User disable and uninstall are
respected (an uninstall is never re-provisioned automatically). If the user
installs a different external Zygisk loader (e.g. Zygisk Next), ReZygisk
automatically yields (`disable` plus an ownership marker) and is re-enabled
when that loader is removed. External providers are recognised by both directory
name and `module.prop` `id=` (matching SukiSU Nova's provider id list, excluding
our own `rezygisk`), and HMA-OSS yields alongside ReZygisk and recovers with it.

Runtime lifecycle management adapts SukiSU Nova's state checks and handover
discipline to ReZygisk's real interfaces as a standard module:

- `is_fully_active` requires monitor process + `UnixDatagram` `connect()` probe +
  init `TracerPid` owned by this module's directory, `state.json` monitor `"0"`,
  daemon `state: 1` (with live `zygiskd` process), zygote injected (with zygote
  process alive) and `module.prop` status all agreeing.
- Processes are matched by `/proc/<pid>/exe` under the module directory, never by
  `comm` alone. Only `zygiskd*` daemons are signalled during daemon cleanup —
  never `zygisk-ptrace` `trace` children (they hold `PTRACE_O_EXITKILL` on zygote).
- Monitor shutdown sends `zygisk-ptrace ctl stop`, waits for PID 1 `TracerPid` to
  reach 0, then `ctl exit` (`monitor.c`'s `exit` alone does not detach init).
  Monitor restart stops leftover daemons before `post-fs-data.sh` wipes
  `/data/adb/rezygisk`, removes stale `init_monitor` socket and old `state.json`
  only when unreachable, restores `module.prop` from `module.prop.bak`, and
  issues `ctl start` to flush fresh status immediately.
- Zygote activation uses clean `ctl.stop`/`ctl.start` (never SIGKILL, avoiding
  ReZygisk's 5-restarts-in-30s crash breaker) and refreshes `keystore2` once
  `sec_key_att_app_id_provider` is registered after a restart.
- An `flock`-guarded `zygisk-ensure` safety net runs detached at `boot-completed`
  and from `xudc zygisk ensure` / Manager's HMA-OSS screen. When the runtime is
  already fully active it is a strict no-op. `xudc zygisk switch <id|rezygisk>`
  hands over between standard modules and rolls back on failure.

ReZygisk's `sepolicy.rule` is normalised for KernelSU's policy
(`ksu` tokens mapped to `xecpro`, nonexistent `magisk` type rules removed, plus
the minimal `zygisk_file` socket/daemon rules ReZygisk needs on a kernel where
the root domain is `xecpro`), and `/data/adb` stays at mode 0700 with
`selinux_hide` hiding those policy additions from ordinary apps. After
Android finishes booting, PackageManager installs the bundled HMA-OSS manager
for user 0 if it isn't already installed. Only the XECKernel userspace carries
these payloads; a standalone kernel or `kernelsu.ko` does not.

| Module | Release | Corresponding source |
| --- | --- | --- |
| ReZygisk | [v1.0.0](https://github.com/PerformanC/ReZygisk/releases/tag/v1.0.0) | [333d423cde1a959958d9fce380bd017cf6c1cf64](https://github.com/PerformanC/ReZygisk/tree/333d423cde1a959958d9fce380bd017cf6c1cf64), including the submodules pinned by that tree |
| HMA-OSS | [oss-177](https://github.com/frknkrc44/HMA-OSS/releases/tag/oss-177) | [0f4618be83c034c3a4935f4c33825c948ce171b3](https://github.com/frknkrc44/HMA-OSS/tree/0f4618be83c034c3a4935f4c33825c948ce171b3), including the submodules pinned by that tree |

The archives are byte-for-byte upstream releases. The manager APK carries
the [upstream notices and license texts](../../../manager/app/src/main/assets/kmi-modules/NOTICE.md).
The repository's build workflows verify both ZIPs in the repacked APK.
License compatibility: this project's AGPL-3.0 license is GPLv3/AGPLv3-compatible
under AGPL-3.0 section 13, matching ReZygisk (AGPL-3.0 declared / GPLv3 LICENSE)
and HMA-OSS (AGPL-3.0). Upstream archives are distributed byte-for-byte
unmodified as separate modules with their own license texts and source links.
