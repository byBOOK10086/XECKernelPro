# XECKernel Ultra Agent Guide

This repository is XECKernel Ultra (XECKernelPro), an independently maintained
fork of KernelSU. It contains a kernel module, Rust userspace daemons, an
Android Manager app, built-in TEE engine payloads, and docs/web assets.

## Agent Quick Start

- For significant features or refactors, sketch a plan first and keep it updated as you work.
- Prefer `rg` for searching and keep edits ASCII unless the file already uses non-ASCII (several docs and comments here are UTF-8 Chinese).
- Run the component-specific checks below before handing work off; do not skip failing steps.
- When unsure which path to take, favor minimal-risk changes that keep kernel/userspace/Manager contracts intact.
- This file describes the repository. Task-specific handoff notes, if present, are separate and may be stale; when they conflict with the code, trust the code and say so.

## Repository Structure

```bash
/kernel/                      # Kernel module (C, GPL-2.0): Kbuild, Kconfig, Makefile
  core/init.c                 # kernelsu_init() and init/exit wiring
  supercall/                  # anon-inode driver + IOCTL dispatch and permission checks
  policy/                     # allowlist, app profiles, features, exec policy, superkey
  feature/                    # sucompat, kernel_umount, sulog, adb_root, avc_spoof, selinux_hide, uts_spoof, ...
  hook/                       # syscall/LSM/setuid hooks, patch_memory, arm64/riscv64/x86_64 backends
  manager/                    # manager identity, APK signature, package observer, throne tracker
  runtime/                    # ksud integration and boot events
  selinux/ sulog/ infra/ preinit/ apatch/ include/uapi/ tools/
/uapi/                        # UAPI headers (mirrored into kernel/include/uapi/ and manager/app/src/main/cpp/uapi/)
/userspace/ksud/              # Main Rust daemon (Cargo package/binary `xudc`), built-in module assets, tests
/userspace/ksuinit/           # Rust early-init helper
/userspace/xecinit/           # Mount-state ramdisk init payload (5.10 route)
/userspace/xecsu/             # Mount-state `su` payload
/manager/                     # Android Manager: Kotlin/Compose/Miuix + JNI in app/src/main/cpp
/server/                      # Release / update-site tooling (Python)
/website/                     # VitePress documentation site (yarn)
/js/                          # JavaScript library for module WebUI (`index.js`, `index.d.ts`)
/scripts/                     # Python guards, host regression tests and helper scripts
/tests/                       # Host test suites: kernel/, keybox-validation/, module-archive/, private-bootlog/
/third_party/                 # Vendored upstream sources/payloads (each has its own licence and UPSTREAM.md)
/docs/                        # Project reports, reviews and design notes
/.github/workflows/           # CI/CD; the main pipeline is build-xecpro.yml
/.github/scripts/             # CI helpers (Rust NDK env, built-in module staging)
/repack_apk.py, /justfile     # APK repack script and local build shortcuts
```

## Core Concepts

- **supercall**: Kernel-side IOCTL interface exposed by the `[xecpro_driver]` anon-inode (shown as `anon_inode:[xecpro_driver]` in `/proc/self/fd`; `[xecpro_driver_su]` for an `su` session) created in `kernel/supercall/supercall.c`. The FD is installed by the reboot kprobe in that file, or by the `50_add_susfs` reboot hook routed through `ksu_handle_sys_reboot()` in `kernel/supercall/dispatch.c`, and re-installed for privileged processes by `kernel/hook/setuid_hook.c`. `ksu_supercall_handle_ioctl()` in `kernel/supercall/dispatch.c` dispatches commands (allowlist/app-profile, feature toggles, sepolicy, exec policy, superkey, ...); permission predicates live in `kernel/supercall/perm.c`. Commands and structs are declared in `uapi/supercall.h` and mirrored to `kernel/include/uapi/supercall.h` and `manager/app/src/main/cpp/uapi/supercall.h` (`scripts/check_uapi_mirror.py` enforces that the three copies stay byte-identical). Rust userspace reaches it through `userspace/ksud/src/ksucalls.rs` (finds/installs the FD and wraps IOCTLs; bindgen bindings are generated from `userspace/ksud/src/ksu_uapi.h` and included by `userspace/ksud/src/ksu_uapi.rs`), while Manager's JNI bridge (`manager/app/src/main/cpp/ksu.cc`, with `Java_*` entry points in `manager/app/src/main/cpp/jni.cc`) mirrors the same IOCTLs and Kotlin exposes them through `manager/app/src/main/java/me/weishu/kernelsu/Natives.kt`.
- **module**: A flashable ZIP unpacked by `userspace/ksud/src/module.rs` into `/data/adb/modules/` (paths in `userspace/ksud/src/defs.rs`), with per-stage lifecycle scripts (for example the `post-fs-data`, `service` and `boot-completed` stages) executed by `userspace/ksud/src/init_event.rs` (stage locking in `userspace/ksud/src/lifecycle.rs`). The Manager surfaces module state from ksud in `manager/app/src/main/java/me/weishu/kernelsu/ui/viewmodel/ModuleViewModel.kt` and `manager/app/src/main/java/me/weishu/kernelsu/ui/screen/module/ModuleScreen.kt`. Built-in modules live under `userspace/ksud/builtin/` (`tricky_store`, `TA_enhanced`), are embedded into `xudc` via `rust-embed` (`userspace/ksud/src/assets.rs`, installed by `userspace/ksud/src/builtin.rs`) into `/data/adb/ksu/builtin/`, and run as built-ins rather than user-visible modules.
- **metamodule**: A module whose `module.prop` sets `metamodule=1` (or `true`). `userspace/ksud/src/metamodule.rs` resolves it via `/data/adb/metamodule` or by scanning modules, maintains the `/data/adb/metamodule` symlink (`ensure_symlink` / `remove_symlink`), gates installs while the metamodule is unstable (`check_install_safety`), and runs its `metamount.sh` / `metainstall.sh` / `metauninstall.sh` hooks (script names in `userspace/ksud/src/defs.rs`). Metamodule stage scripts run before regular modules in `userspace/ksud/src/init_event.rs`; without a metamodule, ksud falls back to the built-in magic mount (`userspace/ksud/src/magic_mount.rs`). The Manager models metamodules in `manager/app/src/main/java/me/weishu/kernelsu/data/model/Module.kt`, `manager/app/src/main/java/me/weishu/kernelsu/ui/viewmodel/ModuleViewModel.kt`, and `manager/app/src/main/java/me/weishu/kernelsu/ui/screen/module/ModuleMiuix.kt`. There is no in-repo metamodule payload anymore; users install their own.
- **app profile**: Per-app policy `struct app_profile` declared in `uapi/app_profile.h` (kernel mirror `kernel/include/uapi/app_profile.h`). Kernel-side storage, persistence and default root/non-root profiles are in `kernel/policy/allowlist.c` (`ksu_get_app_profile`, `ksu_set_app_profile`, `ksu_uid_should_umount`); escalation applies them in `kernel/policy/app_profile.c` (`escape_with_root_profile`, `ksu_app_profile_init`). IOCTLs `KSU_IOCTL_GET_APP_PROFILE` / `KSU_IOCTL_SET_APP_PROFILE` are handled in `kernel/supercall/dispatch.c`; Manager consumes them via `get_app_profile` / `set_app_profile` in `manager/app/src/main/cpp/ksu.cc` and Kotlin `Natives.Profile` in `manager/app/src/main/java/me/weishu/kernelsu/Natives.kt`. XECKernelPro additions include restricted `su -c` exec policy (`kernel/policy/exec_policy.c`, `KSU_IOCTL_GET_EXEC_POLICY` / `KSU_IOCTL_SET_EXEC_POLICY`) and the superkey guard (`kernel/policy/superkey.c`, `KSU_FEATURE_SUPERKEY_GUARD`).
- **sucompat**: Exec/FS compatibility layer that reroutes `/system/bin/su` to the `xudc` daemon (`KSUD_PATH`, `/data/adb/xudc`) for allowed UIDs, keeping legacy "call su to root" flows working. The implementation is `kernel/feature/sucompat.c`; the `KSU_FEATURE_SU_COMPAT` toggle (`uapi/feature.h`) is registered there and managed through `kernel/policy/feature.c`. On LKM builds, hook entry points are wired by `kernel/hook/syscall_hook_manager.c` (tracepoint/dispatcher registration) and `kernel/hook/syscall_event_bridge.c` (the `ksu_hook_*` handlers), with the arch-specific syscall-hook backends under `kernel/hook/arm64/`, `kernel/hook/riscv64/`, and `kernel/hook/x86_64/`; on SUSFS builds the `50_add_susfs` base-kernel hooks (`ksu_handle_execveat_init` and friends) provide the entry points. The Manager toggles it through `Natives.isSuEnabled()` / `Natives.setSuEnabled()` in `manager/app/src/main/java/me/weishu/kernelsu/Natives.kt`, backed by `is_su_enabled` / `set_su_enabled` in `manager/app/src/main/cpp/ksu.cc`.
- **allowlist**: Kernel-managed list of UIDs permitted for root, persisted at `/data/adb/ksu/.allowlist` with default root/non-root profiles. Core logic is in `kernel/policy/allowlist.c` / `kernel/policy/allowlist.h` (hash-table + kref/RCU storage, persistence, default profile cache) and is initialized from `kernel/core/init.c` (`ksu_allowlist_init`). Supercall handlers in `kernel/supercall/dispatch.c` expose list getters, grant/deny checks and "should umount modules" decisions. Manager reads and edits it through the JNI calls in `manager/app/src/main/cpp/ksu.cc` and the Kotlin `Natives` facade in `manager/app/src/main/java/me/weishu/kernelsu/Natives.kt`.
- **TEE engine carrier**: The runtime attestation engine is the unmodified Oh My Keymint payload under `third_party/OhMyKeymint/module` (source snapshot in `third_party/OhMyKeymint/src`), carried by the built-in `tricky_store` tree in `userspace/ksud/builtin/tricky_store`; `TA_enhanced` lives in `userspace/ksud/builtin/TA_enhanced`. `xudc` embeds these built-in trees and extracts them to `/data/adb/ksu/builtin/`. Do not modify the vendored OMY payload or relicense it; read `third_party/OhMyKeymint/UPSTREAM.md`, `third_party/OhMyKeymint/AUTHORIZATION.md`, and `LICENSE-MATRIX.md` first.

## Component Workflows

### Kernel (`kernel/`, `uapi/`)

- Kernel changes are C-only (GPL-2.0); keep interfaces aligned with supercall, allowlist/app-profile and feature contracts in userspace/Manager.
- If you alter IOCTLs, profiles or UAPI structs, update `uapi/*.h` and both mirrors (`kernel/include/uapi/`, `manager/app/src/main/cpp/uapi/`), the ksud wrappers/bindings (`userspace/ksud/src/ksucalls.rs`, `userspace/ksud/src/ksu_uapi.h`), and the Manager JNI/Kotlin side (`manager/app/src/main/cpp/ksu.cc`, `manager/app/src/main/cpp/jni.cc`, `manager/app/src/main/java/me/weishu/kernelsu/Natives.kt`).
- Run before handoff: `python3 scripts/check_uapi_mirror.py`, `python3 tests/kernel/check_kernel_sources.py`, `python3 scripts/test_kernel_regressions.py`, and `cd kernel && make check-format` (CI pins clang-format 23.1.2).
- Kernel builds run in CI (`.github/workflows/build-lkm.yml`, `build-susfs-lkm.yml`, `build-susfs-gki.yml`, `ddk-lkm.yml`, `ddk-susfs-lkm.yml`, `host-kernel-tests.yml`); local kernel compilation needs the matching DDK/toolchain, so do not assume a host `make` is sufficient.

### Userspace Rust (`userspace/ksud`, `userspace/ksuinit`, `userspace/xecinit`, `userspace/xecsu`)

- Workspace members are declared in root `Cargo.toml`; the daemon package and binary are named `xudc`, not `ksud`.
- After changing Rust code, run the Android checks (NDK env set, see `.github/scripts/setup-rust-build.sh`): `cargo ndk -t arm64-v8a check -p xudc`, `cargo ndk -t arm64-v8a clippy -p xudc -- -D warnings`, and `cargo fmt --all --check`.
- CI also runs `cargo clippy --target aarch64-linux-android --release` and `cargo clippy --target x86_64-linux-android --release` with `RUSTFLAGS=-Dwarnings` (`.github/workflows/clippy.yml`), `cargo fmt --all --check` (`.github/workflows/rustfmt.yml`), and the `cargo ndk` checks above (`.github/workflows/ksud.yml`).
- The daemon binary used by the Manager is `target/aarch64-linux-android/release/xudc`; copy it to `manager/app/src/main/jniLibs/arm64-v8a/libxeccli.so` (git-ignored). `just bm` performs this copy and builds a debug manager using `cross`; `README.md` documents the `cargo ndk` build path.
- Built-in module assets under `userspace/ksud/builtin/` are compiled in with `rust-embed`; stage/update them before building `xudc`, and `bash -n` any shell script you touch. CI stages them via `.github/scripts/build-builtin-modules.sh`.

### Android Manager (`manager/`)

- Requirements (see `manager/README.md`): JDK 21, Android SDK 37.0 + Build-Tools 37.0.0, NDK `29.0.14206865`, CMake 3.22.1, and the `libxeccli.so` daemon binary.
- A runtime APK needs `manager/app/src/main/jniLibs/arm64-v8a/libxeccli.so`; build `xudc` first. A UI-only compile (`./gradlew :app:compileDebugKotlin`) does not need the daemon binary.
- From `manager/`, run `./gradlew :app:testDebugUnitTest` and `./gradlew :app:assembleDebug` (or `./gradlew :app:assembleRelease`). Brand/release packaging and signing happen in CI.
- JNI lives in `manager/app/src/main/cpp/` (`jni.cc`, `ksu.cc`, `ksu.h`, `adbroot.cc`, `CMakeLists.txt`); Kotlin entry points include `manager/app/src/main/java/me/weishu/kernelsu/Natives.kt` and `manager/app/src/main/java/me/weishu/kernelsu/ui/viewmodel/ModuleViewModel.kt`.

### Website (`website/`)

- VitePress site; `website/yarn.lock` is the lockfile and `.github/workflows/deploy-website.yml` uses `yarn install --frozen-lockfile` then `yarn docs:build`.

```bash
cd website
yarn install --frozen-lockfile
yarn docs:build
```

### JavaScript Web UI (`js/`)

- `js/` ships the module WebUI library (`index.js`, `index.d.ts`, package name `kernelsu`); there is no build step or lockfile. Keep JS and typings in sync and read `js/README.md` before changing the API.

### Release and CI (`scripts/`, `server/`, `.github/workflows/build-xecpro.yml`)

- The main pipeline is `.github/workflows/build-xecpro.yml` (`workflow_dispatch`). Its `guards` job runs repository checks under `scripts/` (for example `check_no_kpm.py`, `check_uapi_mirror.py`, `check_workflows.py`, `check_license_matrix.py`, `check_package_identity.py`, `check_keybox_freshness.py`, `check_detection_strings.py`, `check_ghostlock_profiles.py`, `check_server_secrets.py`, `test_kernel_regressions.py`, `test_release_identity.py`, `test_tee_reliability.py`, `test_stealth_gesture.py`, and, on publish, `check_version_monotonic.py`); run whichever guards touch your change.
- Public `versionCode` comes only from `version.properties` (read by `kernel/Kbuild`, `manager/build.gradle.kts`, and the release workflow). Never derive it from git commit counts or branch names; `scripts/check_version_monotonic.py` guards monotonicity.
- `publish=false` (default) builds artifacts only; `publish=true` creates a Release with tag `v<versionCode>-<short sha>` (the `semver` input can override the tag format). `server/publish_site.py`, `server/write_version_json.py`, and `server/gen_site.py` handle the self-hosted update site and its version metadata.

## Common Pitfalls

- Only one metamodule can be active; keep meta hooks in sync with ksud expectations in `userspace/ksud/src/metamodule.rs`.
- UAPI headers are hand-mirrored across three paths (`uapi/`, `kernel/include/uapi/`, `manager/app/src/main/cpp/uapi/`); CI enforces byte equality for `uapi/supercall.h`, so keep the other UAPI headers in sync too.
- Manager JNI mirrors every supercall; kernel or ksud API changes must be reflected in `manager/app/src/main/cpp/ksu.cc`, `manager/app/src/main/cpp/jni.cc`, and `manager/app/src/main/java/me/weishu/kernelsu/Natives.kt` to avoid runtime drift.
- The daemon directory is `userspace/ksud`, but its Cargo package/binary is `xudc`; there is no `ksud` build artifact in this tree. The Manager loads it as `libxeccli.so`.
- Do not skip the Android-target Rust checks; plain host `cargo check` will not validate Android targets.
- `version.properties` is the only source for the public versionCode; do not recompute it from commits.
- `third_party/OhMyKeymint/` is unmodified upstream under GLA v4 + the Oh My Keymint License; do not edit its `module/` or `src/` or relicense it under AGPL/GPL.
- Manager runtime APKs need `libxeccli.so`; UI-only compilation does not.

## Git Commit

- Mirror existing history style: `<scope>: <summary>` with a short lowercase scope tied to the touched area (e.g., `kernel`, `ksud`, `manager`, `docs`, `scripts`, `tests`, `release`, `tee`). Keep the summary concise, sentence case, and avoid trailing period.
- Prefer one scope; if multiple areas change, pick the primary one rather than chaining scopes. For doc-only changes use `docs:`; for multi-lang string updates use `translations:` if that matches log history.
- Keep subject lines brief (target ≤72 chars), no body unless necessary. If referencing a PR/issue, append `(#1234)` at the end as seen in history.
- Before committing, glance at recent `git log --oneline` to stay consistent with current prefixes and capitalization used in this repo.
