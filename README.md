<p align="center">
  <img src="docs/assets/xec-logo.png" width="400" alt="XEC Kernel Ultra">
</p>

<h1 align="center">XEC Kernel Ultra</h1>

<p align="center">
  <b>Kernel-level root with an attestation engine at its core.</b>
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

XECKernel Ultra is an independently maintained fork of [KernelSU](https://github.com/tiann/KernelSU). It pairs kernel-level root, modules, app profiles and SUSFS with an engine-first userspace stack: the **Oh My Keymint (OMK)** KeyMint carrier and **TA_enhanced**, a validated keybox pool, detector routing and an `xudc` daemon that brings them up. The Jetpack Compose / Miuix manager reports what the device is actually doing instead of hiding it. Kernel, daemon and manager are built from source in CI; Oh My Keymint is carried as an unmodified vendored engine payload under its own licence, and a few upstream helper binaries are vendored as documented in [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

## Engine first

| Capability | What you actually get |
|---|---|
| **TEE engine (OMK + TA_enhanced)** | The built-in `tricky_store` tree carries Oh My Keymint (`keymint`, `inject`, `daemon`; unmodified payload, checksum-verified) and `TA_enhanced` carries `ta-enhanced` and `resetprop-rs`, built from the vendored sources in CI; both are embedded in `xudc`. The engine injects KeyMint into `keystore2`; the manager exposes health, diagnostics, restart/repair and the engine WebUI. An existing third-party TEE engine no longer blocks keybox issuance or engine start. |
| **Keybox pool and issuance** | Collects built-in and on-device boxes; validates structure, chain signatures, key match, expiry, Google root and revocation; derives one EC-only SEC1 OMK copy from the live box so the carrier and OMK never diverge. Cloud fetch/issue and scheduled refresh require an explicitly configured `https://` feed (HTTP feeds are refused by default; the bundled pool ends with a long-lived fallback box). |
| **Attestation consistency** | Boot-state spoofing, property/cmdline/bootconfig views, keybox health routing, SELinux/AVC hygiene and detections that only receive an injected proof when the active keybox passes health checks. Source builds also hide late-load/SID symbols and force-disable safe mode. |
| **Kernel and root** | Kernel-level `su`, allowlist and per-app profiles, module system, SUSFS compiled into our GKI images (or staged as a loadable module for LKM mode), plus LKM, KernelPatch and Magisk mount-state routes. |
| **Manager** | One dock for Device, Superuser, Modules and Settings, a Tools page with XEC Score, keybox pool, engine WebUI and stealth entry, module backup/restore, theme store and custom backgrounds. |
| **KMI / LKM matrix** | One `kernelsu.ko` per KMI and GKI images with root and SUSFS built in — see the table below. |

### Engine architecture

- **Payloads** — `xudc` embeds two built-in modules under `/data/adb/ksu/builtin/`: `tricky_store` (OMK) and `TA_enhanced`. CI stages them with [`.github/scripts/build-builtin-modules.sh`](.github/scripts/build-builtin-modules.sh); OMK payloads are verified against their upstream `.sha256` files and TA is built from source.
- **Keybox** — The live keybox and detector scope are kept in `/data/misc/keystore/omk/` (`keybox.xml`, `injector.toml`); `target.txt` remains the source of truth and is translated into the engine's `scoop`. `xudc keybox omk` derives the OMK copy from the live box and `xudc keybox check` verifies live/carrier/OMK consistency. Verifier packages are routed through the engine only when the selected box passes chain/root/expiry checks; otherwise they are removed instead of receiving a broken proof.
- **Boundaries** — OMK is a userspace KeyMint/attestation engine, not a hardware TEE. It does not repair vendor RPMB/SOTER provisioning, and the built-in engine path does not ship a SOTER relay. An unlocked bootloader stays unlocked, and SOTER/banking checks may still notice the environment. Real-device validation is still required for current source changes; see [`docs/maple-3.5.2-review-2026-12-15.md`](docs/maple-3.5.2-review-2026-12-15.md).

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
| `android17-6.18` | ✅ | ✅ |

`android17-6.18` also has GKI AnyKernel3 packages on the website (built by the synced AnyKernel3 pipeline — 5 packages as of 2026-12-19), alongside its LKM builds. `android17-6.18` is built per KMI generation — `android17-6.18-kg5` and `android17-6.18-kg6` — because the two kernel families differ in `task_struct` / `selinux_state` layout; ksud and the manager read the generation from the kernel release string. The shipped manager APK is `arm64-v8a`; `x86_64` payloads are still built for emulator use.

## Screenshots

The previous screenshots were taken from build 31413 and no longer match the current flat-panel UI (MIUI 8 rework, OMK labels, TEE diagnostics entry). They have been removed rather than left as misleading product material; fresh real-device screenshots will be added after the next device validation pass. The `artifacts/sukisu-layer-*.png` files are design mockups for the experimental Suki layer, not device screenshots.

## Install

| Route | Fits | How it works |
|---|---|---|
| **GKI kernel with root built in** | GKI 2.0 devices, kernel 5.10 – 6.18 (8 GKI images) | Flash the AnyKernel3 zip from a custom recovery or from the manager. It replaces the kernel only and keeps your ramdisk; `CONFIG_KSU` and SUSFS are compiled in. Back up `boot` first. |
| **LKM — `kernelsu.ko`** | GKI 2.0 devices that keep their kernel | The manager patches the boot partition (`init_boot` where the device has one) with the `kernelsu.ko` matching your KMI (9 builds across 8 KMIs; `android17-6.18` is split into `-kg5` / `-kg6`), and also accepts a local LKM file you supply. When boot cannot be touched, use the documented external late-load flow with a matching module; the manager never silently turns a file operation into a partition flash. |
| **KernelPatch** | non-GKI kernels below 5.10 | The manager patches a boot image with KPatch-Next 0.13.5-2 (`kptools` + `kpimg`); you flash the result yourself with fastboot or a recovery. The manager only produces the image — module loading stays on the KernelSU side. |
| **Magisk mount state** | non-GKI kernels below 5.10 with no KSU driver | The manager drives Magisk's official `boot_patch.sh`. After flashing, root, modules and Zygisk come from Magisk, and the manager works as its front-end. Step-by-step guide: [`docs/mount-state-root-guide.md`](docs/mount-state-root-guide.md). |

## Download

- **GitHub Releases** — [latest release](https://github.com/byBOOK10086/XECKernelPro/releases/latest): manager APK, nine `kernelsu.ko` builds, `xudc`, `ksuinit`, and the externally distributed module zips.
- **Website** — [42.193.123.248](http://42.193.123.248/): China-friendly mirror of the same artifacts, plus the GKI AnyKernel3 builds.
- **In-app updates** — the manager reads the project server's `/apk/version.json` instead of the GitHub API, so checking for updates does not require GitHub to be reachable.

The current version is **v31496** (`versionCode=31496` in `version.properties`; see the Release page for the exact tag/sha and [CHANGELOG.md](CHANGELOG.md) for per-release notes). The v31468 baseline addressed the third audit: upload credentials are no longer compiled into the APK (the leaked password was rotated, the old GitHub secrets removed, the account is entered at runtime in Settings and stored with an Android Keystore AES-GCM key; `scripts/check_apk_secrets.py` scans APK/DEX in CI); TEE attestation now pins the Google / Google RKP root SPKI, verifies the chain, checks the 32-byte challenge and requires TEE/StrongBox security levels; the TA daemon no longer fetches keybox data by default and re-checks `.keybox-user-managed` and the real `.boot_gate` before any network/write; `versionName` matches the release tag; and the audit's M/L items (exec-policy boot replay, `su` environment reset, auto-update retries, version.json sha256, CI triggers, dead-code cleanup) are addressed. **The XEC Hub and OpenList servers still only serve plaintext HTTP, so online login/short-code/upload remains intentionally unavailable until HTTPS endpoints are configured. The keybox feed policy is HTTPS-only: the legacy HTTP keybox mirror URLs in `CloudLinks` are rejected with `feed-https_required` and are never fetched in plaintext; bundled/offline keyboxes keep working, and automatic cloud keybox refresh resumes once those URLs are replaced with HTTPS endpoints.** Details and residuals are in the [third audit response](docs/audit-response-2026-12-17-v3.md).

## Build from source

Requirements: JDK 21, Android SDK 37.0 + Build-Tools 37.0.0, NDK `29.0.14206865`, CMake 3.22.1, and a Rust toolchain with `cargo-ndk`.

```sh
# 1. Stage kernel payloads (kernelsu.ko per KMI, the SUSFS module, ksuinit,
#    xecinit, xecsu) into userspace/ksud/bin/<abi>/ before building xudc.
#    CI does this from the kernel jobs first; a local build has to do the same.

# 2. Stage the built-in engine payloads: build TA_enhanced from source, verify OMK
#    against its upstream checksums, and copy both into userspace/ksud/builtin/.
bash .github/scripts/build-builtin-modules.sh

# 3. userspace daemon — RustEmbed packs everything staged above at compile time
cargo ndk -t arm64-v8a build --release --manifest-path userspace/ksud/Cargo.toml

# 4. The manager loads the daemon as libxeccli.so
mkdir -p manager/app/src/main/jniLibs/arm64-v8a
cp userspace/ksud/target/aarch64-linux-android/release/xudc \
   manager/app/src/main/jniLibs/arm64-v8a/libxeccli.so

cd manager && ./gradlew :app:assembleDebug
```

CI (`.github/workflows/build-xecpro.yml`) builds the nine `kernelsu.ko` builds (the SUSFS loadable module is built per KMI generation too), `xudc`, `ksuinit`, `xecinit` and the manager, then repacks and signs with the brand key. Debug builds are debuggable and signed with the same key — use them on test devices only.

## Translations

English (`values/strings.xml`) and Simplified Chinese (`values-zh-rCN/strings.xml`, maintained at full key parity) are the primary catalogs. Other `values-*` locales are upstream/community partial translations and fall back to English per missing key; they are not machine-filled. `python3 scripts/check_translations.py` (run by CI) rejects duplicate keys, stale keys absent from the base catalog, and any missing Simplified Chinese key, while reporting per-locale coverage (`--list-partial` prints every partial locale).

## Detection, Play Integrity, and what we do not claim

- **Root is detectable.** Kernel-level root leaves kernel-side traces; SUSFS and the TEE engine reduce them, they do not erase them.
- **We do not claim that any device "passes all detection".** Play Integrity and app-level attestation verdicts are decided server-side, by Google and by each app, and they change without notice.
- **A keybox is a certificate, not a pass.** Boxes expire and can be revoked; CI refuses to ship a stale bundled box, and a fresh box still guarantees nothing about a verdict.
- **The engine makes an attestation chain internally consistent; it does not change the device.** An unlocked bootloader stays an unlocked bootloader, and vendor SOTER/RPMB state is not repaired.
- Everything here is a system-level modification. Back up first, expect Play Integrity and banking apps to notice, and accept that a mistake can brick the device.

## Documentation

- [Audit response and remediation (2026-12-16)](docs/audit-response-2026-12-16.md)
- [Second audit response (2026-12-16, 31466 baseline)](docs/audit-response-2026-12-16-v2.md)
- [Third audit response (2026-12-17, 31467 baseline)](docs/audit-response-2026-12-17-v3.md)
- [Remote module signing and one-tap flashing boundary](docs/remote-module-signing.md)
- [Project-wide review and optimization plan (2026-12-16)](docs/project-review-2026-12-16.md)
- [Maple 3.5.2 review and open engine issues](docs/maple-3.5.2-review-2026-12-15.md)
- [TEE integration reliability](docs/tee-reliability-plan.md)
- [Mount-state / Magisk route on kernels below 5.10](docs/mount-state-root-guide.md)
- [Changelog](CHANGELOG.md)
- [Third-party notices](THIRD_PARTY_NOTICES.md) and [license matrix](LICENSE-MATRIX.md)

## Credits and licensing

XECKernel Ultra stands on other people's work. Every upstream, its licence and — where vendored — the exact revision is listed in [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md): KernelSU, KPatch-Next, susfs4ksu, GhostLock, Oh My Keymint (GLA v4, unmodified payload), TEESimulator-RS, Tricky Addon Enhanced, Magisk (payload, GPL-3.0), HMA-OSS, LSPosed, miuix, and the KernelSU-Next module backup feature.

- **Project licence** — our own code, `server/` included: **AGPL-3.0-or-later** ([`LICENSE`](LICENSE)).
- **Kernel side** — GPL-2.0 ([`kernel/LICENSE`](kernel/LICENSE)), distributed as a separate work.
- **Files derived from `tiann/KernelSU`** under `manager/`, `userspace/`, `uapi/` and `website/` — GPL-3.0 ([`LICENSE-GPL-3.0`](LICENSE-GPL-3.0)), combined with the AGPL-3.0 work under AGPL-3.0 §13.
- **Oh My Keymint** — upstream payload is distributed unmodified under its own GLA v4 and naming licence; it is not relicensed under AGPL/GPL and is aggregated as a separate work.

The per-directory breakdown — every vendored component, and the upstream module we deliberately do not vendor — is in [`LICENSE-MATRIX.md`](LICENSE-MATRIX.md). App icon and logo art: **明风ouo**, used under a CC licence. Thank you.
