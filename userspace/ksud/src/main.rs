#![deny(clippy::all, clippy::pedantic)]
#![warn(clippy::nursery)]
// derive(new) 生成的构造器固定写 `field: field`，全在 sepolicy.rs 的派生目标上，
// 无法在源头修复；也不能往 struct 上加第二个 lint 属性——derive-new 的
// collect_parent_lint_attrs 会把多个 lint 属性用逗号拼进生成代码，产生
// "expected item after attributes" 的非法 token。只能 crate 级放行。
#![allow(
    clippy::module_name_repetitions,
    clippy::cast_possible_truncation,
    clippy::cast_sign_loss,
    clippy::cast_precision_loss,
    clippy::doc_markdown,
    clippy::too_many_lines,
    clippy::cast_possible_wrap,
    clippy::large_enum_variant,
    clippy::redundant_field_names
)]

mod apk_sign;
mod assets;
// boot_txn 从兄弟模块调 boot_patch::flash_partition：crate 根声明的
// 私有模块对整棵 crate 可见，所以这里不需要动可见性；boot_patch 里对应的
// android 子模块与 flash_partition 则必须是 `pub`——clippy::redundant_pub_crate
// （nursery，本 crate 开了 warn(clippy::nursery) 且 CI 用 -Dwarnings）只放过
// `pub`，写 `pub(crate)` 会被判「inside private module」。
mod boot_patch;
#[cfg(target_os = "android")]
mod boot_txn;

// Android-only: removes boot-time AVC/root traces from dmesg and logcat once
// boot-completed fires and again after the boot-log capture window closes.
#[cfg(target_os = "android")]
mod bootlog_scrub;
// Android-only: the host-side boot-image patcher has no property area and no
// sepolicy engine, so the module is gated exactly like its call sites.
#[cfg(target_os = "android")]
mod bootstate;
// Android-only: decides whether the bootloader is genuinely unlocked before the
// boot-state pass rewrites the property view, and gates the engine table on it.
#[cfg(target_os = "android")]
mod boot_gate;
// 纯判据：不依赖 Android 属性区，host 测试也能跑（见 boot_gate_policy::tests）。
#[cfg(any(target_os = "android", test))]
mod boot_gate_policy;
// Bundled module trees (builtin/) are installed into /data/adb/modules on the
// kernel-state boot path; the whole module is Android-only because it uses the
// Android module layout and unix permission bits.
#[cfg(target_os = "android")]
mod builtin;
#[cfg(target_os = "android")]
mod cli;
#[cfg(not(target_os = "android"))]
mod cli_non_android;
#[cfg(target_os = "android")]
mod daemon_links;
#[cfg(target_os = "android")]
mod debug;
mod defs;
#[cfg(target_os = "android")]
mod feature;
#[cfg(target_os = "android")]
mod feature_config;
#[cfg(target_os = "android")]
mod stealth;
#[cfg(target_os = "android")]
mod tee_runtime;
// Upstream's ksu_config support: `feature.rs` imports `crate::feature_id`, and
// `cli.rs` reaches `crate::soft_reboot`, so both must be declared here even
// though this file is otherwise our side of the merge.
//
// feature_id 不能跟着 feature 一起 gate 在 android：boot_patch.rs（host 上也要
// 编，见 module 头注释 "which also runs on the host"）无条件 import 它，gate 住
// 就会让 aarch64-unknown-linux-musl / apple-darwin / windows-gnu 三条 host 构建
// 全部 E0432（clippy 那次 CI 的 build-ksud-extra 就是死在这）。
mod feature_id;
#[cfg(target_os = "android")]
mod hot_install;
#[cfg(target_os = "android")]
mod init_event;
mod install_lock;
#[cfg(any(test, all(target_os = "android", kmi_module_bundle)))]
mod kmi_module_plan;
#[cfg(all(target_os = "android", kmi_module_bundle))]
mod kmi_modules;
// EC-only OMK derivation / consistency check (R-04). Also compiled for host
// tests so the PKCS#8/SEC1 conversion is covered without an Android device.
#[cfg(any(target_os = "android", test))]
mod keybox_omk;
// Process-shape predicates shared by the Android shutdown path and host tests.
#[cfg(any(target_os = "android", test))]
mod engine_process;
// Transaction journal for the built-in TEE/TS engine switch. Android uses it
// during shutdown; host tests cover the staging and recovery rules.
#[cfg(any(target_os = "android", test))]
mod tee_external;
#[cfg(any(target_os = "android", test))]
mod tee_txn;
// Bounded restart state machine for keystore2; Android supplies the /proc host
// and host tests drive the retry/backoff rules with a virtual clock.
#[cfg(any(target_os = "android", test))]
mod tee_keystore;
// SuSFS is Android-only: it reaches into `crate::utils`,
// `crate::defs::WORKING_DIR` and the libc-backed susfs helpers, none of which
// exist for the host-side (macOS / musl) boot-image patcher builds. Keep both
// conditions so `cargo build` for `aarch64-apple-darwin` stays green.
#[cfg(target_os = "android")]
mod ksucalls;
#[cfg(target_os = "android")]
mod late_load;
#[cfg(target_os = "android")]
mod lifecycle;
mod lkm_image;
mod lkm_image_btf;
mod magic_mount;
#[cfg(target_os = "android")]
mod magica;
#[cfg(target_os = "android")]
mod metamodule;
#[cfg(target_os = "android")]
mod module;
#[cfg(target_os = "android")]
mod module_archive;
#[cfg(target_os = "android")]
mod module_config;
#[cfg(target_os = "android")]
mod preinit;
#[cfg(target_os = "android")]
mod private_bootlog;
#[cfg(target_os = "android")]
mod profile;
#[cfg(all(target_arch = "aarch64", target_os = "android"))]
mod ramdisk_patch;
#[cfg(target_os = "android")]
mod resetprop;
#[cfg(target_os = "android")]
mod restorecon;
#[cfg(target_os = "android")]
mod su_daemon;
// root 形态判定（内核态 vs 挂载态）的单一闸门：所有会改变 root 形态的操作都要过它
#[cfg(target_os = "android")]
mod root_mode;
#[cfg(target_os = "android")]
mod sepolicy;
#[cfg(target_os = "android")]
mod soft_reboot;
#[cfg(target_os = "android")]
mod su;
#[cfg(target_os = "android")]
mod sulog;
#[cfg(all(target_os = "android", any(target_arch = "aarch64", test)))]
mod susfs;
#[cfg(all(target_os = "android", any(target_arch = "aarch64", test)))]
mod susfs_config;
#[cfg(all(target_os = "android", any(target_arch = "aarch64", test)))]
mod susfs_module;
#[cfg(target_os = "android")]
mod unload;
#[cfg(target_os = "android")]
mod utils;

#[cfg(target_os = "android")]
#[allow(nonstandard_style, unused, unsafe_op_in_unsafe_fn)]
mod ksu_uapi;

/// 非 root 身份启动时（典型场景：libsu 以 app uid 拉起
/// `libxeccli.so debug su` 去建立 root shell），内核 audit 的 `comm=` 会直接
/// 写出 APK 内的二进制名，检测器读 dmesg/logcat 就能确认 XEC 管理器存在。
/// 在进入任何业务逻辑前把 comm 改成中性的 `sh`：su 客户端本来就以 shell
/// 名义出现，ksud 内部没有任何依赖自身 comm 的逻辑，root 后功能不受影响。
#[cfg(target_os = "android")]
fn mask_unprivileged_comm() {
    if rustix::process::getuid().as_raw() != 0 {
        let name = b"sh\0";
        unsafe {
            libc::prctl(libc::PR_SET_NAME, name.as_ptr(), 0, 0, 0);
        }
    }
}

fn main() -> anyhow::Result<()> {
    #[cfg(target_os = "android")]
    {
        mask_unprivileged_comm();
        cli::run()
    }
    #[cfg(not(target_os = "android"))]
    {
        cli_non_android::run()
    }
}
