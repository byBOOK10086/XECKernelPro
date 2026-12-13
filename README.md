<p align="center">
  <img src="docs/assets/xec-logo.png" width="400" alt="XEC Kernel Ultra">
</p>

<h1 align="center">XEC Kernel Ultra</h1>

<p align="center">
  <b>Kernel-level root for Android, with a manager that shows what the device is really doing.</b>
</p>

<p align="center">
  <a href="README_ZH.md">简体中文</a> · <b>English</b>
</p>

<p align="center">
  <a href="https://github.com/byBOOK10086/XECKernelPro/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/byBOOK10086/XECKernelPro?label=release&style=flat-square&logo=github"></a>
  <a href="https://github.com/byBOOK10086/XECKernelPro/actions/workflows/build-xecpro.yml"><img alt="Build status" src="https://github.com/byBOOK10086/XECKernelPro/actions/workflows/build-xecpro.yml/badge.svg"></a>
  <a href="LICENSE"><img alt="License: AGPL-3.0" src="https://img.shields.io/badge/license-AGPL--3.0-2f6bff?style=flat-square"></a>
  <a href="kernel/LICENSE"><img alt="Kernel: GPL-2.0" src="https://img.shields.io/badge/kernel-GPL--2.0-64748b?style=flat-square"></a>
  <a href="https://www.android.com"><img alt="Android 12+" src="https://img.shields.io/badge/Android-12%2B-2563eb?style=flat-square"></a>
  <a href="http://42.193.123.248/"><img alt="Website" src="https://img.shields.io/badge/website-42.193.123.248-60a5fa?style=flat-square"></a>
</p>

XECKernel Ultra is an independently maintained fork of [KernelSU](https://github.com/tiann/KernelSU): kernel-level `su`, a module system, per-app profiles, a built-in TEE engine, SUSFS, and a Jetpack Compose / Miuix manager that reports device health instead of hiding it. Kernel and userspace are built from source in CI. The bundled Oh My Keymint payload uses the upstream binaries and includes their corresponding source and licences.

## Why XEC

| Capability | What you actually get |
|---|---|
| **XEC Score** | A deterministic, local-only health score. Nine checks — root, SELinux, SUSFS, TEE injection, daemon, LKM, UAPI, stability, running mode — add up to 100 points and a S/A/B/C/D rank. The card lists every check, so the number is explainable instead of magic. It also drives the home-screen widget. |
| **A manager that reports state** | One dock with four destinations (Device, Superuser, Modules, Settings) and a Tools page for the score, the keybox pool, the engine WebUI, the stealth entry and a fingerprint self-check. No hidden corners: what the manager cannot verify, it does not claim. |
| **Module backup & restore** | Pack `/data/adb/modules` (and the superuser allowlist) into a tar, restore into `modules_update`. A restore you dislike is cancelled by simply not rebooting. |
| **TEE engine + keybox pool** | Oh My Keymint 1.3.0-7742865 is built in, with engine switches, diagnostics and a repair path in the manager. The keybox pool collects the built-in, on-device and downloaded boxes, validates certificate chains, and applies the selected box. |
| **SUSFS** | Compiled into our GKI kernel images; LKM-mode devices get it from a loadable SUSFS module that the `xudc` daemon stages at boot. |
| **KMI / LKM matrix** | One `kernelsu.ko` per KMI, built from source, plus GKI images with root and SUSFS compiled in — matrix below. |
| **Themes** | Theme store, editor, colour palette and custom backgrounds (`.xectheme` packs), published from inside the manager. |

## KMI and LKM support

| KMI | `kernelsu.ko` (LKM) | GKI image (root + SUSFS built in) |
|---|:---:|:---:|
| `android12-5.10` | ✅ | ✅ |
| `android13-5.10` | ✅ | ✅ |
| `android13-5.15` | ✅ | ✅ |
| `android14-5.15` | ✅ | ✅ |
| `android14-6.1` | ✅ | ✅ |
| `android15-6.6` | ✅ | ✅ |
| `android16-6.12` | ✅ | ✅ |
| `android17-6.18` | ✅ | — |

There is no `android17-6.18` GKI image yet: susfs4ksu publishes no `gki-android17-6.18` branch, so that kernel is served by the LKM (or by late-load) instead of a full kernel image. The shipped manager APK is `arm64-v8a`; `x86_64` payloads are still built for emulator use.

## Screenshots

| Device | Modules |
|:---:|:---:|
| <img src="docs/assets/screenshots/home.webp" width="290" alt="Device page with XEC Score"> | <img src="docs/assets/screenshots/modules.webp" width="290" alt="Module list"> |
| XEC Score, running mode and system information | Module list with per-module switches |

<sub>Real device screenshots from build 31413 (2026-11-09). The UI is still moving, so a newer build can differ in details — these are not mockups.</sub>

## Install

| Route | Fits | How it works |
|---|---|---|
| **GKI kernel with root built in** | GKI 2.0 devices, kernel 5.10 – 6.12 (7 KMIs) | Flash the AnyKernel3 zip from a custom recovery or from the manager. It replaces the kernel only and keeps your ramdisk; `CONFIG_KSU` and SUSFS are compiled in. Back up `boot` first. |
| **LKM — `kernelsu.ko`** | GKI 2.0 devices that keep their kernel | The manager patches the boot partition (`init_boot` where the device has one) with the `kernelsu.ko` matching your KMI (8 available), and also accepts a local LKM file you supply. When boot cannot be touched at all, the Privilege page late-loads the same module through a temporary root shell instead of flashing. |
| **KernelPatch** | non-GKI kernels below 5.10 | The manager patches a boot image with KPatch-Next 0.13.5-2 (`kptools` + `kpimg`); you flash the result yourself with fastboot or a recovery. The manager only produces the image — module loading stays on the KernelSU side. |
| **Magisk mount state** | non-GKI kernels below 5.10 with no KSU driver | The manager drives Magisk's official `boot_patch.sh`. After flashing, root, modules and Zygisk come from Magisk, and the manager works as its front-end. Step-by-step guide: [`docs/mount-state-root-guide.md`](docs/mount-state-root-guide.md). |

## Download

- **GitHub Releases** — [latest release](https://github.com/byBOOK10086/XECKernelPro/releases/latest): manager APK, eight `kernelsu.ko`, `xudc`, `ksuinit`, and the externally distributed module zips.
- **Website** — [42.193.123.248](http://42.193.123.248/): China-friendly mirror of the same artifacts, plus the GKI AnyKernel3 builds.

The in-app updater can read the project server's `/apk/version.json` instead of the GitHub API, so checking for updates does not require GitHub to be reachable.

## Build from source

Requirements: JDK 21, Android SDK 37.0 + Build-Tools 37.0.0, NDK `29.0.14206865`, CMake 3.22.1, and a Rust toolchain with `cargo-ndk`.

```sh
# 1. userspace daemon — the crate ships its binary under the name `xudc`
cargo ndk -t arm64-v8a build --release --manifest-path userspace/ksud/Cargo.toml

# 2. the daemon embeds its payloads (kernelsu.ko per KMI, the SUSFS module,
#    ksuinit, xecinit, xecsu) from userspace/ksud/bin/<abi> at compile time.
#    CI stages them from the kernel jobs first; a local build has to do the same.

# 3. the manager loads that daemon as libxeccli.so
mkdir -p manager/app/src/main/jniLibs/arm64-v8a
cp userspace/ksud/target/aarch64-linux-android/release/xudc \
   manager/app/src/main/jniLibs/arm64-v8a/libxeccli.so

cd manager && ./gradlew :app:assembleDebug
```

CI (`.github/workflows/build-xecpro.yml`) builds the eight `kernelsu.ko`, the SUSFS loadable module, `xudc`, `ksuinit`, `xecinit` and the manager, then repacks and signs with the brand key. Debug builds are debuggable and signed with the same key — use them on test devices only.

## Detection, Play Integrity, and what we do not claim

- **Root is detectable.** Kernel-level root leaves kernel-side traces; SUSFS and the TEE engine reduce them, they do not erase them.
- **We do not claim that any device "passes all detection".** Play Integrity and app-level attestation verdicts are decided server-side, by Google and by each app, and they change without notice.
- **A keybox is a certificate, not a pass.** Boxes expire and can be revoked; CI refuses to ship a stale bundled box, but a fresh box still guarantees nothing about a verdict.
- **TEE injection makes an attestation chain internally consistent; it does not change what the device is.** An unlocked bootloader stays an unlocked bootloader.
- Everything here is a system-level modification. Back up first, expect Play Integrity and banking apps to notice, and accept that a mistake can brick the device.

## Credits and licensing

XECKernel Ultra stands on other people's work. Every upstream, its licence and — where vendored — the exact revision is listed in [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md): KernelSU, KPatch-Next, susfs4ksu, GhostLock, TEESimulator-RS, Tricky Addon Enhanced, Magisk (payload, GPL-3.0), HMA-OSS, LSPosed, miuix, and the KernelSU-Next module backup feature.

- **Project licence** — our own code, `server/` included: **AGPL-3.0-or-later** ([`LICENSE`](LICENSE)).
- **Kernel side** — GPL-2.0 ([`kernel/LICENSE`](kernel/LICENSE)), distributed as a separate work.
- **Files derived from `tiann/KernelSU`** under `manager/`, `userspace/`, `uapi/` and `website/` — GPL-3.0 ([`LICENSE-GPL-3.0`](LICENSE-GPL-3.0)), combined with the AGPL-3.0 work under AGPL-3.0 §13.

The per-directory breakdown — every vendored component, and the upstream module we deliberately do not vendor — is in [`LICENSE-MATRIX.md`](LICENSE-MATRIX.md). App icon and logo art: **明风ouo**, used under a CC licence. Thank you.

---

<sub>Chinese, with the long-form technical notes: [`README_ZH.md`](README_ZH.md).</sub>
