use anyhow::Result;
use rust_embed::RustEmbed;

#[cfg(target_os = "android")]
mod android {
    use crate::assets::Asset;
    use crate::daemon_links;
    use crate::defs::{BINARY_DIR, DAEMON_PATH};
    use crate::utils::{ensure_binary, independent_ksud_path};
    use const_format::concatcp;
    use std::{fs, os::unix::fs::symlink, path::Path};

    pub const RESETPROP_PATH: &str = concatcp!(BINARY_DIR, "resetprop");
    pub const BUSYBOX_PATH: &str = concatcp!(BINARY_DIR, "busybox");
    pub const BOOTCTL_PATH: &str = concatcp!(BINARY_DIR, "bootctl");
    /// 真 Magisk 的目录：挂载态（方案甲）设备上它才是"我们的邻居"。
    const MAGISK_DIR: &str = "/data/adb/magisk";

    /// 模块脚本/安装器该用哪个 bin 目录？
    ///
    /// 内核态（5.10+）用 KernelSU 的既有布局 `/data/adb/ksu/bin`；挂载态（<5.10）
    /// 优先用我们自己的 `/data/adb/xecpro/bin`。
    ///
    /// 但挂载态的**正式路线现在是 Magisk**（方案甲，管理器跑官方 `boot_patch.sh`）：
    /// 那种设备上 `/data/adb/xecpro/bin` 根本不会存在（没人跑 `install-mount-state`），
    /// 而真 Magisk 自带 `/data/adb/magisk`。所以这里做一次**只对挂载态生效**的探测：
    /// 有我们自己的就用它，没有就退到 Magisk 的目录。内核态照旧返回原值，一行不变。
    pub fn binary_dir() -> String {
        if !crate::utils::is_mount_state() {
            return BINARY_DIR.trim_end_matches('/').to_string();
        }
        if std::path::Path::new(crate::defs::XECPRO_BIN_DIR).is_dir() {
            return crate::defs::XECPRO_BIN_DIR.to_string();
        }
        MAGISK_DIR.to_string()
    }

    /// 挂载态下 busybox 的路径（随 [`binary_dir`] 的探测结果走）。
    pub fn busybox_path() -> String {
        if !crate::utils::is_mount_state() {
            return BUSYBOX_PATH.to_string();
        }
        let ours = format!("{}/busybox", crate::defs::XECPRO_BIN_DIR);
        if std::path::Path::new(&ours).is_file() {
            return ours;
        }
        format!("{MAGISK_DIR}/busybox")
    }

    pub fn ensure_binaries(ignore_if_exist: bool) -> anyhow::Result<()> {
        // 挂载态设备不铺 `/data/adb/ksu/bin/*`：那是内核态的布局与指纹。
        // 挂载态自己的工具（xudc / su 垫片 / busybox）由 `xudc install-mount-state`
        // 铺到 `/data/adb/xecpro/bin`，两边井水不犯河水。
        if crate::utils::is_mount_state() {
            return Ok(());
        }

        let shared = independent_ksud_path()?.is_some();
        for file in Asset::iter() {
            if file == "ksuinit" || file == "waitsys" || file.ends_with(".ko") {
                // don't extract internal executables and kernel modules
                continue;
            }
            let path = Path::new(BINARY_DIR).join(file.as_ref());
            // Asset::get() inflates the embedded (compressed) file on every
            // call. This runs at each boot in post-fs-data, before any module
            // script, so skip the inflation entirely when the binary is there.
            if (shared && fs::symlink_metadata(&path).is_ok()) || (ignore_if_exist && path.exists())
            {
                continue;
            }
            let asset =
                Asset::get(&file).ok_or_else(|| anyhow::anyhow!("asset not found: {file}"))?;
            ensure_binary(path, &asset.data, shared)?;
        }

        let daemon = Path::new(DAEMON_PATH);
        if shared {
            daemon_links::create_alias(daemon, Path::new(RESETPROP_PATH))?;
            return Ok(());
        }
        if fs::read_link(RESETPROP_PATH).is_ok_and(|target| target == daemon) {
            return Ok(());
        }

        // Keep the existing entry usable until its replacement is ready.
        let temp_dir = tempfile::Builder::new()
            .prefix(".resetprop-")
            .tempdir_in(BINARY_DIR)?;
        let replacement = temp_dir.path().join("resetprop");
        symlink(daemon, &replacement)?;
        fs::rename(replacement, RESETPROP_PATH)?;

        Ok(())
    }
}

#[cfg(target_os = "android")]
pub use android::*;

#[cfg(all(target_arch = "x86_64", target_os = "android"))]
#[derive(RustEmbed)]
#[folder = "bin/x86_64"]
struct Asset;

#[cfg(all(target_arch = "aarch64", target_os = "android"))]
#[derive(RustEmbed)]
#[folder = "bin/aarch64"]
struct Asset;

#[cfg(all(target_arch = "riscv64", target_os = "android"))]
#[derive(RustEmbed)]
#[folder = "bin/riscv64"]
struct Asset;

// If not Android, ie. macos, linux, windows, include all architectures.
#[cfg(not(target_os = "android"))]
#[derive(RustEmbed)]
#[folder = "bin"]
struct Asset;

#[allow(unused)]
pub fn get_asset_data(name: &str) -> Result<std::borrow::Cow<'static, [u8]>> {
    let asset = Asset::get(name).ok_or_else(|| anyhow::anyhow!("asset not found: {name}"))?;
    Ok(asset.data)
}

pub fn get_asset(name: &str) -> Result<Box<dyn AsRef<[u8]>>> {
    let asset = Asset::get(name).ok_or_else(|| anyhow::anyhow!("asset not found: {name}"))?;
    Ok(Box::new(asset.data))
}

/// The module trees under `builtin/` shipped inside xudc itself.
///
/// One tree for every Android ABI: CI currently only builds aarch64 payloads
/// (`build-builtin-modules.sh`), so the x86_64 build embeds the same files on
/// purpose. A host build has no use for them and skips the embed entirely.
#[cfg(target_os = "android")]
#[derive(RustEmbed)]
#[folder = "builtin/"]
#[exclude = "**/*.work"]
pub struct BuiltinAsset;

#[cfg(target_os = "android")]
#[derive(RustEmbed)]
#[folder = "builtin/"]
#[exclude = "**/*.work"]
#[metadata_only = true]
struct BuiltinAssetMetadata;

#[cfg(target_os = "android")]
pub fn get_builtin_asset_hash(name: &str) -> Result<[u8; 32]> {
    let asset = BuiltinAssetMetadata::get(name)
        .ok_or_else(|| anyhow::anyhow!("built-in asset metadata not found: {name}"))?;
    Ok(asset.metadata.sha256_hash())
}

#[cfg(target_os = "android")]
pub fn list_builtin_assets() -> std::vec::Vec<std::string::String> {
    let mut list = Vec::new();
    for file in BuiltinAsset::iter() {
        list.push(file.into_owned());
    }
    list
}

#[cfg(target_os = "android")]
pub fn get_builtin_asset(name: &str) -> Result<std::vec::Vec<u8>> {
    let asset = BuiltinAsset::get(name)
        .ok_or_else(|| anyhow::anyhow!("builtin asset not found: {name}"))?;
    Ok(asset.data.into_owned())
}

pub fn list_supported_kmi() -> std::vec::Vec<std::string::String> {
    let mut list = Vec::new();
    for file in Asset::iter() {
        // kmi_name = "xxx_kernelsu.ko"
        if let Some(kmi) = file.strip_suffix("_kernelsu.ko") {
            list.push(kmi.to_string());
        }
    }
    list
}
