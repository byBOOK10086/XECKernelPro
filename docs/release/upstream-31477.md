# Upstream synchronization: 31477

Base: local 31476 `48edd8d4`; upstream tiann/KernelSU through `aa2bf79f` (2026-12-18).
Changes are ported onto the XEC tree rather than replacing its product integration.
XEC keeps its own MIUI 8 / Miuix manager UI, so upstream manager refactors are not merged wholesale.

| Commit | Subject | Disposition |
| --- | --- | --- |
| `2a60b289` | fix(kernel): Allow logd to get root process attributes (#4019) | Ported; `kernel/selinux/rules.c` adds `logd → xecpro process getattr`. |
| `cfc60f8d` | fix(ksud): validate module_id in disable_module and clear_config (#4020) | Already present in XEC tree (both entry points already call `validate_module_id`). |
| `eeb3bbf8` | fix(ksud): don't inflate bundled binaries that already exist at boot | Already present (assets skip-if-exists logic). |
| `2a8722f4` | fix(ksud): switch to init mount namespace during late-load (#4032) | Already present (`late_load.rs` switches to init mntns). |
| `5984b158` | fix(kernel): resolve non-exported selinux symbols via kallsyms (#4030) | Ported the part XEC uses: `cap_capable` via `find_kernel_symbol_exact`, null-safe fallback to the native setxattr path. XEC's simplified `my_inode_setxattr` does not call `audit_log_n_untrustedstring` / `security_validate_transition`. |
| `9041b540` | kernel: require avc LOAD_POLICY perm for sepolicy patching (#4000) | Ported: `ksu_avc_has_perm_compat` moved to `util.h`; new `require_load_policy_perm()`; `KSU_IOCTL_SET_SEPOLICY` uses it. |
| `339c2ac7` | style: format code missed by #4000 (#4033) | Ported with #4000. |
| `7e52d278` | update ads.txt | Excluded: upstream website/ad infrastructure. |
| `b318656a` | website: add Spanish, Hindi and Bengali translations | Excluded: upstream website. |
| `6e2a78db` | fix(kernel): import ANDROID_GKI_VFS_internal namespace for android17-6.18 (#4040) | Ported (`MODULE_IMPORT_NS` for 6.13+ builds). |
| `091ed0a7` | uapi: clarify license as GPL-2.0-only WITH Linux-syscall-note | Ported to the six uapi headers (both `uapi/` and `kernel/include/uapi/`); docs changes excluded. |
| `2662265f` | ksud: Update prop-rs-android (#4046) | Ported: `Cargo.toml` rev → `f5c0e738…` + `Cargo.lock`. |
| `4fa3fc72` | kernel: disable ksud execve hook in late-load mode (#4048) | Already present (late-load init path calls `ksu_stop_ksud_execve_hook()`). |
| `3435170b` | build(deps): bump the crates group across 1 directory with 64 updates (#4044) | Not ported: lockfile/dependency churn deferred; not a functional fix. |
| `f30358bb` | docs: fix typos (#4059) | Excluded: docs. |
| `de71f67f` | feature: add volume-up fastbootd rescue (#3684) | Ported: `KSU_IOCTL_CHECK_FASTBOOTD` (ioctl 23), volume-up counter, `ksud` post-fs-data check → `sys.powerctl reboot,fastboot`. |
| `8153c346` | fix(manager): reload modules after process death (#4057) | Not ported: XEC manager module screen is a custom MIUI 8 / Miuix rework; upstream manager patches do not apply. |
| `935770ad` | manager: Stabilize module refresh and update checks | Partially ported: ksud safe-mode gate for `install_module` (narrowed to `ksucalls::check_kernel_safemode()` because XEC's `is_safe_mode()` also reads ROM props while the XEC kernel disables safe mode by policy). Manager changes excluded (UI divergence). |
| `edbc6d39` | refactor(manager): Migrate Miuix UI to HyperOS 4 glass | Excluded: XEC keeps its own MIUI 8 / Miuix UI. |
| `46f57446` | manager: Refine adaptive navigation and theme previews | Excluded (UI). |
| `5aea275e` | manager: Update Monet card colors in Miuix | Excluded (UI). |
| `69d1d662` | manager: Preserve search results during overlay exit | Excluded (UI). |
| `1eee699b` | manager: Center Miuix refresh indicators over content | Excluded (UI). |
| `fa692d22` | manager: Optimize wide navigation rail transitions | Excluded (UI). |
| `a8beee03` | manager: Render module documentation natively | Excluded (UI). |
| `68fc357f` | manager: Refine Miuix module detail card spacing | Excluded (UI). |
| `fcd6978b` | manager: Update Material3 and migrate text fields | Excluded (UI). |
| `d83cdacd` | manager: Replace AndroidSVG with a Kotlin renderer | Excluded (UI). |
| `dc37f2cf` | manager: Update Miuix and refine theme settings | Excluded (UI). |
| `825a389b` | kernel: Add UID policy snapshots and change notifications (#4067) | Not ported: large new supercall/uapi feature (XEC allowlist/policy layer is heavily customized); deferred for a dedicated port. |
| `419f6772` | manager: optimize Material color palette screen peformance | Excluded (UI). |
| `cb66e122` | manager: center the glass search cursor | Excluded (UI). |
| `fdd2012b` | manager: render embedded SVG logos in README badges | Excluded (UI). |
| `ce95174b` | feat(manager): Include apps with hasCode=false in WebUI package queries (#4077) | Not ported: XEC `AppInfo` / `KSU PM` model differs. |
| `bc3c423f` | docs: document emulated soft reboot and its script stage (#4071) | Excluded: docs. |
| `b0ebe610` | manager: Wrap README text around floated images | Excluded (UI). |
| `0bd0e288` | manager: Restrict pager navigation when unavailable | Excluded (UI). |
| `64b69190` | ksud, manager, ci: build android17-6.18 LKM per KMI generation (#4079) | Already present in XEC tree (`-kg5` / `-kg6`, `KMI_GENERATIONS`, `format_kmi`). |
| `861089b5` | fix(ksud): Reset crash recovery properties to initial state (#4081) | Ported (`crashrecovery.rescue_boot_count=0` on soft reboot). |
| `6f02d301` | refactor(kernel): Separate KSU marks from TIF_SYSCALL_TRACEPOINT (#4099) | Not ported: XEC's syscall hook manager carries custom sucompat redirect / timing-equalizer / statx logic; the refactor needs a dedicated rework + device validation. |
| `aa2bf79f` | fix(ksud): Fix GKI kernel version check logic | Already present: XEC `root_mode::is_gki_kernel` already uses `(major == 5 && minor >= 10) || major > 5`. |

## XEC-side fixes in this release

- **Nested module installs (module packs) now work.** `ksud module install` holds an exclusive
  `flock` on `/data/adb/ksu/install_guard/.lock` for the whole install, including the
  `customize.sh` run. Installer modules that flash child modules by calling
  `ksud module install` inside `customize.sh` therefore hit EAGAIN:
  `module mutation busy: Try again (os error 11)` (reported 2026-12-19 with
  `6附加模块.zip`). The installer script environment now carries
  `KSU_INSTALL_MUTATION_LOCK_HELD=1`; a nested ksud reuses the outer transaction
  (no second flock) and skips `recover_install_guards()` so it can not roll back the
  outer in-progress guard journal.
- **Safe-mode gate for module install** (from `935770ad`): `install_module` refuses with
  "Module installation is disabled in safe mode" only when the kernel says safe mode
  (XEC kernel hard-disables safe mode by product policy, so this is a no-op there).

## Validation

- Kernel host regression harness: `python scripts/test_kernel_regressions.py` — all PASS.
- `rustfmt --check` clean; `cargo test` for `userspace/ksud` — 49 pass, 1 known
  Windows tempdir permission failure (environmental, also fails without these changes).
- `scripts/check_uapi_mirror.py` — all 3 uapi mirrors byte-identical after syncing
  `manager/app/src/main/cpp/uapi/`.
- CI supplies the complete signed distribution payload; no physical device connected.
