//! Install-time unlock audit.
//!
//! The bundled attestation engine only makes sense on an **unlocked** device: a
//! locked device already reports a verified, green, locked boot state, so
//! injecting a spoofed chain cannot improve anything and only creates a
//! contradiction. This module captures the *original* unlock state before
//! [`crate::bootstate::apply`] rewrites the property and cmdline view, then the
//! caller gates the bundled engine:
//!
//! * unlocked -> engine stays enabled; a switch this audit turned off earlier
//!   is removed again (a switch the user turned off is left alone)
//! * locked   -> `/data/adb/ksu/.tee_engine_off` is written, so the normal
//!   install path neither installs nor runs the two TEE trees
//!
//! Sources, in order: `/proc/bootconfig`, `/proc/cmdline`, then the properties.
//! The decision is memoised per boot (`boot_id`) so a later call cannot read the
//! already-spoofed values and flip it.

use crate::defs;
use log::{info, warn};
use prop_rs_android::sys_prop;
use std::fs;
use std::path::Path;

const AUDIT_FILE: &str = ".unlock_audit";
const BOOT_ID_PATH: &str = "/proc/sys/kernel/random/boot_id";
const CMDLINE_PATH: &str = "/proc/cmdline";
const BOOTCONFIG_PATH: &str = "/proc/bootconfig";

const BOOT_VERIFIED: &str = "androidboot.verifiedbootstate";
const BOOT_FLASH_LOCKED: &str = "androidboot.flash.locked";
const BOOT_DEVICE_STATE: &str = "androidboot.vbmeta.device_state";
const PROP_VERIFIED: &str = "ro.boot.verifiedbootstate";
const PROP_FLASH_LOCKED: &str = "ro.boot.flash.locked";
const PROP_DEVICE_STATE: &str = "ro.boot.vbmeta.device_state";

/// The result of one audit, persisted so later phases and diagnostics agree.
#[derive(Debug, Clone, Default)]
pub struct Audit {
    pub boot_id: String,
    pub unlocked: bool,
    /// `bootconfig`, `cmdline`, `property`, or `unknown`.
    pub source: String,
    pub verified_boot_state: Option<String>,
    pub flash_locked: Option<String>,
    pub vbmeta_device_state: Option<String>,
    /// True when *this audit* wrote the engine-off switch, so a later unlock can
    /// remove it without overriding a user choice.
    pub auto_switch: bool,
}

fn audit_path() -> std::path::PathBuf {
    Path::new(defs::WORKING_DIR).join(AUDIT_FILE)
}

/// Read one boot parameter from a bootconfig or cmdline text.
///
/// `/proc/cmdline` is a single line of `key=value` tokens; `/proc/bootconfig`
/// uses one `key = value` pair per line.
fn param(text: &str, key: &str) -> Option<String> {
    for line in text.lines() {
        for token in line.split_whitespace() {
            if let Some((name, value)) = token.split_once('=') {
                if name.trim() != key {
                    continue;
                }
                let value = value.trim().trim_matches('"');
                if !value.is_empty() {
                    return Some(value.to_string());
                }
            }
        }
        // bootconfig: "androidboot.verifiedbootstate = orange"
        if line.contains(" = ")
            && let Some((name, rest)) = line.split_once('=')
            && name.trim() == key
        {
            let value = rest.trim().trim_matches('"');
            if !value.is_empty() {
                return Some(value.to_string());
            }
        }
    }
    None
}

fn prop(key: &str) -> Option<String> {
    let _ = sys_prop::init();
    sys_prop::get(key).filter(|value| !value.is_empty())
}

fn pick(
    bootconfig: &str,
    cmdline: &str,
    boot_key: &str,
    prop_key: &str,
) -> Option<(String, &'static str)> {
    if let Some(value) = param(bootconfig, boot_key) {
        return Some((value, "bootconfig"));
    }
    if let Some(value) = param(cmdline, boot_key) {
        return Some((value, "cmdline"));
    }
    prop(prop_key).map(|value| (value, "property"))
}

fn is_unlocked_signal(kind: &str, value: &str) -> bool {
    match kind {
        "verifiedbootstate" => value.eq_ignore_ascii_case("orange"),
        "flash_locked" => value == "0",
        "device_state" => value.eq_ignore_ascii_case("unlocked"),
        _ => false,
    }
}

fn decide(verified: Option<&str>, flash_locked: Option<&str>, device_state: Option<&str>) -> bool {
    let signals = [
        ("verifiedbootstate", verified),
        ("flash_locked", flash_locked),
        ("device_state", device_state),
    ];
    signals
        .iter()
        .filter_map(|(kind, value)| value.map(|value| (*kind, value)))
        .any(|(kind, value)| is_unlocked_signal(kind, value))
}

/// Capture (or load) this boot's audit decision.
pub fn capture() -> Audit {
    let boot_id = fs::read_to_string(BOOT_ID_PATH).unwrap_or_default();
    let boot_id = boot_id.trim().to_string();

    // Same boot: the recorded decision wins. Re-reading here would see the
    // locked-view rewrite this audit is supposed to run in front of.
    let cached_same_boot = load().filter(|cached| !boot_id.is_empty() && cached.boot_id == boot_id);
    if let Some(cached) = cached_same_boot {
        return cached;
    }

    let bootconfig = fs::read_to_string(BOOTCONFIG_PATH).unwrap_or_default();
    let cmdline = fs::read_to_string(CMDLINE_PATH).unwrap_or_default();

    let verified = pick(&bootconfig, &cmdline, BOOT_VERIFIED, PROP_VERIFIED);
    let locked = pick(&bootconfig, &cmdline, BOOT_FLASH_LOCKED, PROP_FLASH_LOCKED);
    let state = pick(&bootconfig, &cmdline, BOOT_DEVICE_STATE, PROP_DEVICE_STATE);

    let source = verified
        .as_ref()
        .or(locked.as_ref())
        .or(state.as_ref())
        .map_or_else(
            || "unknown".to_string(),
            |(_, source)| (*source).to_string(),
        );

    let audit = Audit {
        boot_id,
        unlocked: decide(
            verified.as_ref().map(|(value, _)| value.as_str()),
            locked.as_ref().map(|(value, _)| value.as_str()),
            state.as_ref().map(|(value, _)| value.as_str()),
        ),
        source,
        verified_boot_state: verified.map(|(value, _)| value),
        flash_locked: locked.map(|(value, _)| value),
        vbmeta_device_state: state.map(|(value, _)| value),
        auto_switch: false,
    };
    persist(&audit);
    audit
}

/// Persist `audit` to `<WORKING_DIR>/.unlock_audit` (best effort).
pub fn persist(audit: &Audit) {
    let body = format!(
        "boot_id={}\nunlocked={}\nsource={}\nverifiedbootstate={}\nflash_locked={}\nvbmeta_device_state={}\nauto_switch={}\n",
        audit.boot_id,
        u8::from(audit.unlocked),
        audit.source,
        audit.verified_boot_state.as_deref().unwrap_or(""),
        audit.flash_locked.as_deref().unwrap_or(""),
        audit.vbmeta_device_state.as_deref().unwrap_or(""),
        u8::from(audit.auto_switch),
    );
    let path = audit_path();
    if let Some(parent) = path.parent()
        && let Err(error) = fs::create_dir_all(parent)
    {
        warn!("unlock audit: cannot create {}: {error}", parent.display());
        return;
    }
    if let Err(error) = fs::write(&path, body) {
        warn!("unlock audit: cannot write {}: {error}", path.display());
    }
}

/// Load the persisted audit, if any.
pub fn load() -> Option<Audit> {
    let text = fs::read_to_string(audit_path()).ok()?;
    let mut audit = Audit::default();
    for line in text.lines() {
        let Some((key, value)) = line.split_once('=') else {
            continue;
        };
        let value = value.trim();
        match key.trim() {
            "boot_id" => audit.boot_id = value.to_string(),
            "unlocked" => audit.unlocked = value == "1",
            "source" => audit.source = value.to_string(),
            "verifiedbootstate" => {
                if !value.is_empty() {
                    audit.verified_boot_state = Some(value.to_string());
                }
            }
            "flash_locked" => {
                if !value.is_empty() {
                    audit.flash_locked = Some(value.to_string());
                }
            }
            "vbmeta_device_state" => {
                if !value.is_empty() {
                    audit.vbmeta_device_state = Some(value.to_string());
                }
            }
            "auto_switch" => audit.auto_switch = value == "1",
            _ => {}
        }
    }
    Some(audit)
}

/// One-line summary for logs and the CLI.
pub fn describe(audit: &Audit) -> String {
    format!(
        "unlocked={} source={} verifiedbootstate={} flash_locked={} vbmeta_device_state={} auto_switch={}",
        u8::from(audit.unlocked),
        audit.source,
        audit.verified_boot_state.as_deref().unwrap_or("unknown"),
        audit.flash_locked.as_deref().unwrap_or("unknown"),
        audit.vbmeta_device_state.as_deref().unwrap_or("unknown"),
        u8::from(audit.auto_switch),
    )
}

/// Capture and log, for call sites that only need the side effect.
pub fn capture_and_log() -> Audit {
    let audit = capture();
    if audit.unlocked {
        info!("unlock audit: device is unlocked ({})", describe(&audit));
    } else {
        info!(
            "unlock audit: device is locked/unknown ({})",
            describe(&audit)
        );
    }
    audit
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_cmdline_tokens() {
        let text =
            "console=ttyMSM0 androidboot.verifiedbootstate=orange androidboot.flash.locked=0";
        assert_eq!(param(text, BOOT_VERIFIED).as_deref(), Some("orange"));
        assert_eq!(param(text, BOOT_FLASH_LOCKED).as_deref(), Some("0"));
        assert_eq!(param(text, BOOT_DEVICE_STATE), None);
    }

    #[test]
    fn parses_bootconfig_pairs() {
        let text = "androidboot.verifiedbootstate = green\nandroidboot.flash.locked = 1\n";
        assert_eq!(param(text, BOOT_VERIFIED).as_deref(), Some("green"));
        assert_eq!(param(text, BOOT_FLASH_LOCKED).as_deref(), Some("1"));
    }

    #[test]
    fn unlock_signals() {
        assert!(decide(Some("orange"), Some("0"), Some("unlocked")));
        assert!(decide(Some("orange"), None, None));
        assert!(decide(None, Some("0"), None));
        assert!(!decide(Some("green"), Some("1"), Some("locked")));
        assert!(!decide(None, None, None));
    }
}
