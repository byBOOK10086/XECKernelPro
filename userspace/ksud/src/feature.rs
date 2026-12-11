use crate::sulog;
use anyhow::{Context, Result, bail};
use const_format::concatcp;
use std::collections::HashMap;
use std::fs::{self, File};
use std::io::ErrorKind;
use std::path::Path;

use crate::defs;
use crate::feature_id::{FeatureId, parse_feature_id};

const FEATURE_CONFIG_PATH: &str = concatcp!(defs::WORKING_DIR, ".feature_config");
const FEATURE_CONFIG_LOCK_PATH: &str = concatcp!(defs::WORKING_DIR, ".feature_config.lock");
#[allow(clippy::unreadable_literal)]
const FEATURE_MAGIC: u32 = 0x7f4b5355;
const FEATURE_VERSION: u32 = 1;

fn on_feature_applied(feature_id: FeatureId, value: u64) {
    if feature_id == FeatureId::Sulog
        && value != 0
        && let Err(err) = sulog::ensure_sulogd_running()
    {
        log::warn!("failed to ensure sulogd is running after feature init: {err:#}");
    }
}

/// Strict mode: refuse to arm with live writable mappings and deny every caller.
fn read_partition_guard_strict(path: &Path) -> Result<bool> {
    crate::feature_config::read_partition_guard_strict(path)
}

fn partition_guard_strict_enabled() -> Result<bool> {
    read_partition_guard_strict(Path::new(defs::PARTITION_GUARD_STRICT_PATH))
}

fn set_kernel_feature(feature_id: FeatureId, value: u64) -> Result<()> {
    if feature_id == FeatureId::PartitionGuard && value != 0 {
        // A previous enable may already have armed it; do not replace the
        // live path table (the kernel intentionally returns EBUSY for that).
        if crate::ksucalls::get_feature(feature_id as u32).is_ok_and(|state| state.value != 0) {
            return Ok(());
        }
        // `1` is the boolean feature ABI and means "the complete default set";
        // any larger value is read as an explicit KSU_PARTITION_GUARD_* mask so
        // `force_feature=partition_guard:0x203` keeps its meaning instead of
        // silently arming everything.
        let mask = if value > 1 {
            if value & !crate::ksucalls::DEFAULT_PARTITION_GUARD_MASK != 0 {
                bail!(
                    "partition guard mask {value:#x} contains unknown bits (known mask {:#x})",
                    crate::ksucalls::DEFAULT_PARTITION_GUARD_MASK
                );
            }
            value
        } else {
            crate::ksucalls::DEFAULT_PARTITION_GUARD_MASK
        };
        // One SET(enabled=1) is mandatory here. The kernel rejects a
        // non-manager configure (enabled=0), and ksud runs as root, not as the
        // manager app. The authenticated manager uses its own JNI path.
        crate::ksucalls::enable_partition_guard(mask, partition_guard_strict_enabled()?)
            .context("Failed to enable partition guard")?;
        log::info!("partition guard: enabled mask {mask:#x}");
        on_feature_applied(feature_id, value);
        return Ok(());
    }
    crate::ksucalls::set_feature(feature_id as u32, value)
        .with_context(|| format!("Failed to set feature {} to {value}", feature_id.name()))?;

    on_feature_applied(feature_id, value);

    Ok(())
}

fn is_forced(id: u32) -> bool {
    crate::ksucalls::get_feature(id).is_ok_and(|state| state.forced)
}

fn load_binary_config() -> Result<HashMap<u32, u64>> {
    let path = Path::new(FEATURE_CONFIG_PATH);
    let file = match File::open(path) {
        Ok(file) => file,
        Err(error) if error.kind() == ErrorKind::NotFound => {
            log::info!("Feature config not found, using defaults");
            return Ok(HashMap::new());
        }
        Err(error) => return Err(error).context("Failed to open feature config"),
    };

    crate::feature_config::read_binary_config(file, FEATURE_MAGIC, FEATURE_VERSION)
}

// Lock the read-modify-write operation, including reads during boot-time replay.
fn lock_config() -> Result<File> {
    crate::feature_config::lock_config(Path::new(FEATURE_CONFIG_LOCK_PATH))
}

fn save_binary_config(features: &HashMap<u32, u64>) -> Result<()> {
    crate::feature_config::write_config_file(
        Path::new(FEATURE_CONFIG_PATH),
        &crate::feature_config::encode_binary_config(features, FEATURE_MAGIC, FEATURE_VERSION)?,
    )?;
    log::info!("Saved {} features to config", features.len());
    Ok(())
}

pub fn apply_config(features: &HashMap<u32, u64>) {
    log::info!("Applying feature configuration to kernel...");

    let mut applied = 0;
    for (&id, &value) in features {
        if is_forced(id) {
            log::info!("Skip feature {id}: forced by boot config");
            continue;
        }
        match FeatureId::from_u32(id) {
            Some(feature_id) => match set_kernel_feature(feature_id, value) {
                Ok(()) => {
                    log::info!("Set feature {} to {value}", feature_id.name());
                    applied += 1;
                }
                Err(e) => {
                    log::warn!("Failed to set feature {}: {e}", feature_id.name());
                }
            },
            None => match crate::ksucalls::set_feature(id, value) {
                Ok(()) => {
                    log::info!("Set feature {id} to {value}");
                    applied += 1;
                }
                Err(e) => {
                    log::warn!("Failed to set feature {id}: {e}");
                }
            },
        }
    }

    log::info!("Applied {applied} features successfully");
}

pub fn get_feature(id: &str) -> Result<()> {
    let feature_id = parse_feature_id(id)?;
    let state = crate::ksucalls::get_feature(feature_id as u32)
        .with_context(|| format!("Failed to get feature {id}"))?;

    if !state.supported {
        println!("Feature '{id}' is not supported by kernel");
        return Ok(());
    }

    println!("Feature: {} ({})", feature_id.name(), feature_id as u32);
    println!("Description: {}", feature_id.description());
    println!("Value: {}", state.value);
    println!(
        "Status: {}",
        if state.value != 0 {
            "enabled"
        } else {
            "disabled"
        }
    );
    if state.forced {
        println!("Forced: by boot config");
    }

    Ok(())
}

pub fn get_feature_config(id: &str) -> Result<()> {
    let feature_id = parse_feature_id(id)?;

    let _lock = lock_config()?;
    let features = load_binary_config()?;
    let id_u32 = feature_id as u32;

    println!("Feature: {} ({})", feature_id.name(), id_u32);
    println!("Description: {}", feature_id.description());

    if let Some(value) = features.get(&id_u32) {
        println!("Value: {value}");
        println!(
            "Status: {}",
            if *value != 0 { "enabled" } else { "disabled" }
        );
    } else {
        println!("Not set in config");
    }

    Ok(())
}

/// Persist the partition-guard enable intent without touching the kernel.
///
/// Enabling the guard can freeze filesystem writes, so the manager must write
/// the reboot intent first and only then issue the authenticated SET ioctl.
/// Disabling uses the reverse order; this command is therefore intentionally
/// limited to the boolean partition-guard feature.
pub fn persist_partition_guard_intent(id: &str, value: u64) -> Result<()> {
    let feature_id = parse_feature_id(id)?;
    if feature_id != FeatureId::PartitionGuard {
        bail!("feature '{id}' does not support persisted intent changes");
    }
    if value > 1 {
        bail!("partition_guard intent must be 0 or 1");
    }

    let _lock = lock_config()?;
    let mut features = load_binary_config()?;
    features.insert(feature_id as u32, value);
    save_binary_config(&features)?;
    println!(
        "Partition guard intent persisted: {}",
        if value != 0 { "enabled" } else { "disabled" }
    );
    Ok(())
}

pub fn set_partition_guard_strict(value: &str) -> Result<()> {
    let on = match value.trim().to_ascii_lowercase().as_str() {
        "1" | "on" | "true" | "yes" | "enable" | "enabled" => true,
        "0" | "off" | "false" | "no" | "disable" | "disabled" => false,
        other => bail!("unknown strict-mode value: {other} (use on/off)"),
    };
    let _lock = lock_config()?;
    let path = Path::new(defs::PARTITION_GUARD_STRICT_PATH);
    if on {
        crate::feature_config::write_config_file(path, b"1\n")?;
    } else {
        match fs::remove_file(path) {
            Ok(()) => crate::feature_config::sync_config_dir(
                path.parent().context("Strict-mode path has no parent")?,
            ),
            Err(error) if error.kind() == ErrorKind::NotFound => {}
            Err(error) => return Err(error.into()),
        }
    }
    println!("partition_guard strict: {}", if on { "on" } else { "off" });
    Ok(())
}

pub fn set_feature(id: &str, value: u64) -> Result<()> {
    let feature_id = parse_feature_id(id)?;

    if let Ok(state) = crate::ksucalls::get_feature(feature_id as u32)
        && state.forced
    {
        bail!(
            "Feature '{}' is forced to {} by boot config. Direct modification is not allowed.",
            feature_id.name(),
            state.value
        );
    }

    // Check if this feature is managed by any module
    if let Ok(managed_features_map) = crate::module::get_managed_features() {
        // Find which modules manage this feature
        let managing_modules: Vec<&String> = managed_features_map
            .iter()
            .filter(|(_, features)| features.iter().any(|f| f == feature_id.name()))
            .map(|(module_id, _)| module_id)
            .collect();

        if !managing_modules.is_empty() {
            // Feature is managed, check if caller is an authorized module
            let caller_module = std::env::var("KSU_MODULE").unwrap_or_default();

            if caller_module.is_empty() || !managing_modules.contains(&&caller_module) {
                bail!(
                    "Feature '{}' is managed by module(s): {}. Direct modification is not allowed.",
                    feature_id.name(),
                    managing_modules
                        .iter()
                        .map(|s| s.as_str())
                        .collect::<Vec<_>>()
                        .join(", ")
                );
            }

            log::info!(
                "Module '{caller_module}' is setting managed feature '{}'",
                feature_id.name()
            );
        }
    }

    set_kernel_feature(feature_id, value)?;

    println!(
        "Feature '{}' set to {value} ({})",
        feature_id.name(),
        if value != 0 { "enabled" } else { "disabled" }
    );

    Ok(())
}

pub fn list_features() {
    println!("Available Features:");
    println!("{}", "=".repeat(80));

    // Get managed features from modules
    let managed_features_map = crate::module::get_managed_features().unwrap_or_default();

    // Build a reverse map: feature_name -> Vec<module_id>
    let mut feature_to_modules: HashMap<String, Vec<String>> = HashMap::new();
    for (module_id, feature_list) in &managed_features_map {
        for feature_name in feature_list {
            feature_to_modules
                .entry(feature_name.clone())
                .or_default()
                .push(module_id.clone());
        }
    }

    for feature_id in &FeatureId::ALL {
        let id = *feature_id as u32;
        let state = crate::ksucalls::get_feature(id).unwrap_or_default();

        let status = if !state.supported {
            "NOT_SUPPORTED".to_string()
        } else if state.value != 0 {
            format!("ENABLED ({})", state.value)
        } else {
            "DISABLED".to_string()
        };

        let managed_by = feature_to_modules.get(feature_id.name());
        let managed_mark = if state.forced {
            " [FORCED]"
        } else if managed_by.is_some() {
            " [MODULE_MANAGED]"
        } else {
            ""
        };

        println!(
            "[{}] {} (ID={}){}",
            status,
            feature_id.name(),
            id,
            managed_mark
        );
        println!("    {}", feature_id.description());

        if let Some(modules) = managed_by {
            println!(
                "    ⚠️  Managed by module(s): {} (forced to 0 on initialization)",
                modules.join(", ")
            );
        }

        println!();
    }
}

pub fn load_config_and_apply() -> Result<()> {
    let _lock = lock_config()?;
    let features = load_binary_config()?;

    if features.is_empty() {
        println!("No features found in config file");
        return Ok(());
    }

    apply_config(&features);
    println!("Feature configuration loaded and applied");
    Ok(())
}

pub fn save_config() -> Result<()> {
    // Keep persisted values of forced features, they are in effect again once
    // the boot config no longer forces them.
    let _lock = lock_config()?;
    let mut features = load_binary_config()?;

    for feature_id in &FeatureId::ALL {
        if *feature_id == FeatureId::PartitionGuard {
            // The guard is boot-scoped: a physical safe-mode bypass or a
            // disabled runtime must not overwrite the user's next-boot intent.
            log::info!("Preserving persisted partition guard intent");
            continue;
        }
        let id = *feature_id as u32;
        if let Ok(state) = crate::ksucalls::get_feature(id)
            && state.supported
            && !state.forced
        {
            let value = state.value;
            features.insert(id, value);
            log::info!("Saved feature {} = {}", feature_id.name(), value);
        }
    }

    save_binary_config(&features)?;
    println!(
        "Current feature states saved to config file ({} features)",
        features.len()
    );
    Ok(())
}

pub fn check_feature(id: &str) -> Result<()> {
    let feature_id = parse_feature_id(id)?;

    // Forced by boot config takes precedence over module management
    if crate::ksucalls::get_feature(feature_id as u32).is_ok_and(|state| state.forced) {
        println!("forced");
        return Ok(());
    }

    // Check if this feature is managed by any module
    let managed_features_map = crate::module::get_managed_features().unwrap_or_default();
    let is_managed = managed_features_map
        .values()
        .any(|features| features.iter().any(|f| f == feature_id.name()));

    if is_managed {
        println!("managed");
        return Ok(());
    }

    // Check if the feature is supported by kernel
    let state = crate::ksucalls::get_feature(feature_id as u32)
        .with_context(|| format!("Failed to get feature {id}"))?;

    if state.supported {
        println!("supported");
    } else {
        println!("unsupported");
    }

    Ok(())
}

/// Forced features are applied by the kernel itself, only do the userspace part.
/// Runs regardless of safe mode and the persisted config, as the kernel applies
/// them in both cases.
pub fn init_forced_features() {
    for feature_id in FeatureId::ALL {
        if let Ok(state) = crate::ksucalls::get_feature(feature_id as u32)
            && state.forced
        {
            log::info!(
                "Feature '{}' is forced to {} by boot config, skip loading",
                feature_id.name(),
                state.value
            );
            on_feature_applied(feature_id, state.value);
        }
    }
}

/// Arm the full partition guard at the very end of post-fs-data, after every
/// /data writer has finished. The remaining features keep their existing order.
pub fn init_partition_guard() {
    // The persisted value is either the boolean intent (1) or an explicit
    // KSU_PARTITION_GUARD_* mask; both must be replayed, otherwise a subset
    // configured through `feature set partition_guard 0x203` would silently arm
    // the full default set on the next boot.
    if crate::utils::is_safe_mode() {
        log::warn!("partition guard: safe mode leaves protected partitions writable for this boot");
        return;
    }
    if let Err(error) = apply_partition_guard_intent() {
        log::error!("failed to arm partition guard at end of post-fs-data: {error:#}");
    }
}

fn apply_partition_guard_intent() -> Result<()> {
    let _lock = lock_config()?;
    let features = load_binary_config()?;
    let id = FeatureId::PartitionGuard as u32;
    if let Some(&value) = features.get(&id)
        && value != 0
        && !is_forced(id)
    {
        set_kernel_feature(FeatureId::PartitionGuard, value)?;
    }
    Ok(())
}

pub fn init_features() -> Result<()> {
    log::info!("Initializing features from config...");

    let lock = lock_config()?;
    let mut features = load_binary_config()?;
    let original_count = features.len();

    // Get managed features from active modules and skip them during init
    if let Ok(managed_features_map) = crate::module::get_managed_features() {
        if !managed_features_map.is_empty() {
            log::info!(
                "Found {} modules managing features",
                managed_features_map.len()
            );

            // Build a set of all managed feature IDs to skip
            for (module_id, feature_list) in &managed_features_map {
                log::info!(
                    "Module '{module_id}' manages {} feature(s)",
                    feature_list.len()
                );

                for feature_name in feature_list {
                    if let Ok(feature_id) = parse_feature_id(feature_name) {
                        let feature_id_u32 = feature_id as u32;
                        // Remove managed features from config, let modules control them
                        if features.remove(&feature_id_u32).is_some() {
                            log::info!(
                                "  - Skipping managed feature '{feature_name}' (controlled by module: {module_id})",
                            );
                        } else {
                            log::info!(
                                "  - Feature '{feature_name}' is managed by module '{module_id}', skipping",
                            );
                        }
                    } else {
                        log::warn!(
                            "  - Unknown managed feature '{feature_name}' from module '{module_id}', ignoring",
                        );
                    }
                }
            }
        }
    } else {
        log::warn!(
            "Failed to get managed features from modules, continuing with normal initialization"
        );
    }

    if features.is_empty() {
        log::info!("No features to apply, skipping initialization");
        return Ok(());
    }

    // PartitionGuard is armed by init_partition_guard() at the very end of
    // post-fs-data. Applying it here would freeze /data before module install,
    // preinit regeneration and builtin setup finish. Keep the original map
    // (including the guard intent) for the save below.
    let mut features_to_apply = features.clone();
    if features_to_apply
        .remove(&(FeatureId::PartitionGuard as u32))
        .is_some()
    {
        log::info!("partition guard deferred until all /data writers finish");
    }

    if features_to_apply.is_empty() {
        log::info!("No non-deferred features to apply");
        return Ok(());
    }

    apply_config(&features_to_apply);

    let saved = if features.len() == original_count {
        Ok(())
    } else {
        save_binary_config(&features)
    };
    drop(lock);
    saved
}
