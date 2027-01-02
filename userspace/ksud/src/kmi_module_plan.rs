//! Pure planning and policy text for the bundled standard Zygisk modules.

pub const REZYGISK_MODULE: &str = "rezygisk";
#[cfg_attr(not(all(target_os = "android", kmi_module_bundle)), allow(dead_code))]
pub const HMA_MODULE: &str = "hma_oss_zygisk";
#[cfg_attr(not(all(target_os = "android", kmi_module_bundle)), allow(dead_code))]
pub const LEGACY_OPT_IN_FILE: &str = ".enable-zygisk";
#[cfg_attr(not(all(target_os = "android", kmi_module_bundle)), allow(dead_code))]
pub const YIELD_MARKER: &str = ".xec-yielded-zygisk";
#[cfg_attr(not(all(target_os = "android", kmi_module_bundle)), allow(dead_code))]
pub const REZYGISK_STAMP: &str = ".rezygisk-official-v1";
#[cfg_attr(not(all(target_os = "android", kmi_module_bundle)), allow(dead_code))]
pub const HMA_STAMP: &str = ".hma-oss-official-v1";

const LEGACY_BRIDGE_BEGIN: &str = "# XEC-BRIDGE-BEGIN";
const LEGACY_BRIDGE_END: &str = "# XEC-BRIDGE-END";

/// Standalone Zygisk implementations we yield to when they are installed and enabled.
///
/// Mirrors the provider ids tracked by SukiSU Nova (`zygisksu`, `neozygisk`,
/// `nyazygisk`, `yukizygisk`, `yukisu`) plus the Zygisk Next aliases already
/// recognised here. Our own `rezygisk` is deliberately absent: it is the
/// standard module this bundle manages, never an "external" provider.
pub const EXTERNAL_PROVIDER_IDS: &[&str] = &[
    "zygisksu",
    "zygisknext",
    "neozygisk",
    "nyazygisk",
    "yukizygisk",
    "yukisu",
    "admirepowered",
    "zygisk_on_ksu",
    "onyxzygisk",
];

/// Whether either the directory name or the declared `module.prop` `id=` names an
/// external Zygisk provider (matched case-insensitively like SukiSU Nova).
pub fn is_external_provider_id(dir_id: &str, prop_id: &str) -> bool {
    let matches = |candidate: &str| {
        let lower = candidate.trim().to_ascii_lowercase();
        EXTERNAL_PROVIDER_IDS.contains(&lower.as_str())
    };
    matches(dir_id) || (!prop_id.trim().is_empty() && matches(prop_id))
}

/// Whether a module directory/prop pair refers to our own ReZygisk module, even if
/// its directory on disk was renamed.
pub fn is_rezygisk_module_id(dir_id: &str, prop_id: &str) -> bool {
    dir_id == REZYGISK_MODULE || prop_id == REZYGISK_MODULE
}

/// Read one `key=value` entry from a `module.prop` body, ignoring comments.
pub fn module_prop_value<'a>(content: &'a str, key: &str) -> Option<&'a str> {
    content.lines().find_map(|line| {
        let line = line.trim();
        if line.is_empty() || line.starts_with('#') {
            return None;
        }
        let (k, v) = line.split_once('=')?;
        (k.trim() == key).then(|| v.trim())
    })
}

fn find_json_object<'a>(text: &'a str, key: &str) -> Option<&'a str> {
    let needle = format!("\"{key}\"");
    let pos = text.find(&needle)?;
    let after_key = &text[pos + needle.len()..];
    let colon = after_key.find(':')?;
    let open_rel = after_key[colon + 1..].find('{')?;
    let body = &after_key[colon + 1 + open_rel..];
    let mut depth = 0usize;
    for (idx, ch) in body.char_indices() {
        match ch {
            '{' => depth += 1,
            '}' => {
                depth = depth.saturating_sub(1);
                if depth == 0 {
                    return body.get(..=idx);
                }
            }
            _ => {}
        }
    }
    None
}

fn json_int_field(object: &str, key: &str) -> Option<i64> {
    let needle = format!("\"{key}\"");
    let pos = object.find(&needle)?;
    let after = &object[pos + needle.len()..];
    let colon = after.find(':')?;
    let value = after[colon + 1..].trim_start();
    let value = value.strip_prefix('"').unwrap_or(value);
    let digits: String = value
        .chars()
        .take_while(|ch| ch.is_ascii_digit() || *ch == '-')
        .collect();
    digits.parse().ok()
}

/// Monitor is actively tracing init (`state == 0` in ReZygisk's `state.json`).
pub fn monitor_state_is_zero(state_json: &str) -> bool {
    find_json_object(state_json, "monitor").and_then(|obj| json_int_field(obj, "state")) == Some(0)
}

/// Daemon process for `abi` (`"64"` or `"32"`) reported running in `state.json`.
pub fn daemon_state_running(state_json: &str, abi: &str) -> bool {
    find_json_object(state_json, "rezygiskd")
        .and_then(|rezygiskd| find_json_object(rezygiskd, abi))
        .and_then(|obj| json_int_field(obj, "state"))
        == Some(1)
}

/// Zygote for `abi` reported as injected in `state.json`.
pub fn zygote_state_injected(state_json: &str, abi: &str) -> bool {
    find_json_object(state_json, "zygote").and_then(|zygote| json_int_field(zygote, abi)) == Some(1)
}

/// Module ids reported as loaded by the running ReZygisk daemon.
pub fn reported_module_ids(state_json: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    let Some(rezygiskd) = find_json_object(state_json, "rezygiskd") else {
        return out;
    };
    let mut rest = rezygiskd;
    while let Some(pos) = rest.find("\"modules\"") {
        let after = &rest[pos + "\"modules\"".len()..];
        let Some(open) = after.find('[') else {
            break;
        };
        let Some(close) = after[open + 1..].find(']') else {
            break;
        };
        for piece in after[open + 1..open + 1 + close].split(',') {
            let item = piece.trim().trim_matches('"').trim();
            if !item.is_empty() && !out.iter().any(|seen| seen == item) {
                out.push(item.to_owned());
            }
        }
        rest = &after[open + 1 + close + 1..];
    }
    out
}

/// SukiSU Nova's `is_fully_active()` rule mapped onto ReZygisk's real signals:
/// monitor process + socket + init ptrace + `state.json` tracing, daemon running
/// for the ABI, and that zygote reported injected (with the live `module.prop`
/// description corroborating it).
pub fn is_fully_active(
    prop: &str,
    state_json: &str,
    tracer_name: &str,
    monitor_alive: bool,
    init_traced: bool,
) -> bool {
    if !monitor_alive || !init_traced || !monitor_state_is_zero(state_json) {
        return false;
    }
    let abi = if tracer_name.ends_with("64") {
        "64"
    } else {
        "32"
    };
    if !daemon_state_running(state_json, abi) || !zygote_state_injected(state_json, abi) {
        return false;
    }
    rezygisk_prop_ok(prop, tracer_name)
}

/// Whether `module.prop`'s live status line agrees the monitor and ABI are up.
pub fn rezygisk_prop_ok(prop: &str, tracer_name: &str) -> bool {
    let Some(desc) = module_prop_value(prop, "description") else {
        return false;
    };
    if desc.contains('❌') || desc.contains('⛔') || desc.contains('⚠') || desc.contains('⏳')
    {
        return false;
    }
    let needs_64 = tracer_name.ends_with("64");
    (!needs_64 || desc.contains("ReZygisk 64-bit: ✅"))
        && (needs_64 || desc.contains("ReZygisk 32-bit: ✅"))
        && desc.contains("Monitor: ✅")
}

/// Monitor readiness before zygote injection.
///
/// Upstream ReZygisk only creates `state.json` after `zygiskd` connects and
/// reports `root_impl` (i.e. after zygote has been injected). Requiring
/// `state.json` before restarting zygote deadlocks activation, so monitor
/// health is judged from the live process, reachable socket, ptrace ownership
/// of init and `module.prop`'s `Monitor: ✅` line. `state.json` may either be
/// absent or still report `state == 0` (never a stopping/stopped state).
pub fn monitor_health_state(
    prop: &str,
    state_json: &str,
    monitor_process_alive: bool,
    socket_reachable: bool,
    init_traced: bool,
) -> bool {
    if !monitor_process_alive || !socket_reachable || !init_traced {
        return false;
    }
    if module_prop_value(prop, "description").is_none_or(|desc| !desc.contains("Monitor: ✅")) {
        return false;
    }
    state_json.is_empty() || monitor_state_is_zero(state_json)
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum Presence {
    #[default]
    Absent,
    Present,
}

impl Presence {
    #[cfg_attr(not(all(target_os = "android", kmi_module_bundle)), allow(dead_code))]
    pub const fn of(value: bool) -> Self {
        if value { Self::Present } else { Self::Absent }
    }

    pub const fn is_present(self) -> bool {
        matches!(self, Self::Present)
    }
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct ModuleFacts {
    pub installed: Presence,
    pub needs_repair: Presence,
    pub update_pending: Presence,
    pub stamp: Presence,
    pub disabled: Presence,
    pub remove: Presence,
    pub yield_marker: Presence,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum InstallDecision {
    SkipRemoved,
    SkipPendingUpdate,
    SkipAlreadyInstalled,
    SkipExternalLoader,
    KeepUserDisabled,
    SkipStamped,
    Install,
}

pub const fn decide_provision(facts: ModuleFacts, external_loader: bool) -> InstallDecision {
    if facts.remove.is_present() {
        return InstallDecision::SkipRemoved;
    }
    if facts.update_pending.is_present() {
        return InstallDecision::SkipPendingUpdate;
    }
    if facts.installed.is_present() && !facts.needs_repair.is_present() {
        return InstallDecision::SkipAlreadyInstalled;
    }
    if external_loader {
        return InstallDecision::SkipExternalLoader;
    }
    if facts.stamp.is_present() && !facts.installed.is_present() {
        return InstallDecision::SkipStamped;
    }
    if facts.disabled.is_present() && !facts.yield_marker.is_present() {
        return InstallDecision::KeepUserDisabled;
    }
    InstallDecision::Install
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum YieldAction {
    #[default]
    Keep,
    YieldToExternalLoader,
    ClearYield {
        reenable: bool,
    },
}

pub const fn yield_action(facts: ModuleFacts, external_loader: bool) -> YieldAction {
    if external_loader {
        if facts.installed.is_present()
            && (!facts.disabled.is_present() || facts.yield_marker.is_present())
        {
            YieldAction::YieldToExternalLoader
        } else {
            YieldAction::Keep
        }
    } else if facts.yield_marker.is_present() {
        YieldAction::ClearYield {
            reenable: facts.disabled.is_present(),
        }
    } else {
        YieldAction::Keep
    }
}

pub fn strip_legacy_bridge_block(existing: &str) -> String {
    let Some(start) = existing.find(LEGACY_BRIDGE_BEGIN) else {
        return existing.to_string();
    };
    let Some(end_rel) = existing[start..].find(LEGACY_BRIDGE_END) else {
        return existing.to_string();
    };
    let end = start + end_rel + LEGACY_BRIDGE_END.len();
    let head = existing[..start].trim_end_matches('\n');
    let tail = existing[end..].trim_start_matches('\n');
    let mut out = String::new();
    out.push_str(head);
    if !tail.is_empty() {
        if !head.is_empty() {
            out.push('\n');
        }
        out.push_str(tail);
    }
    if !out.is_empty() && !out.ends_with('\n') {
        out.push('\n');
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fresh_install_without_opt_in_provisions_rezygisk() {
        assert_eq!(
            decide_provision(ModuleFacts::default(), false),
            InstallDecision::Install
        );
    }

    #[test]
    fn remove_stamp_and_manual_disable_are_respected() {
        let facts = ModuleFacts {
            remove: Presence::Present,
            ..ModuleFacts::default()
        };
        assert_eq!(decide_provision(facts, false), InstallDecision::SkipRemoved);
        let facts = ModuleFacts {
            stamp: Presence::Present,
            ..ModuleFacts::default()
        };
        assert_eq!(decide_provision(facts, false), InstallDecision::SkipStamped);
        let facts = ModuleFacts {
            disabled: Presence::Present,
            ..ModuleFacts::default()
        };
        assert_eq!(
            decide_provision(facts, false),
            InstallDecision::KeepUserDisabled
        );
    }

    #[test]
    fn legacy_incomplete_install_is_repaired_without_losing_user_disable() {
        let facts = ModuleFacts {
            installed: Presence::Present,
            needs_repair: Presence::Present,
            disabled: Presence::Present,
            yield_marker: Presence::Present,
            ..ModuleFacts::default()
        };
        assert_eq!(decide_provision(facts, false), InstallDecision::Install);
        assert_eq!(
            decide_provision(facts, true),
            InstallDecision::SkipExternalLoader
        );
    }

    #[test]
    fn update_pending_and_external_loader_are_preserved() {
        let facts = ModuleFacts {
            update_pending: Presence::Present,
            ..ModuleFacts::default()
        };
        assert_eq!(
            decide_provision(facts, false),
            InstallDecision::SkipPendingUpdate
        );
        assert_eq!(
            decide_provision(ModuleFacts::default(), true),
            InstallDecision::SkipExternalLoader
        );
        let active = ModuleFacts {
            installed: Presence::Present,
            ..ModuleFacts::default()
        };
        assert_eq!(
            yield_action(active, true),
            YieldAction::YieldToExternalLoader
        );
        let user_off = ModuleFacts {
            disabled: Presence::Present,
            ..active
        };
        assert_eq!(yield_action(user_off, true), YieldAction::Keep);
        let yielded = ModuleFacts {
            disabled: Presence::Present,
            yield_marker: Presence::Present,
            ..active
        };
        assert_eq!(
            yield_action(yielded, true),
            YieldAction::YieldToExternalLoader
        );
        assert_eq!(
            yield_action(yielded, false),
            YieldAction::ClearYield { reenable: true }
        );
        assert_eq!(
            yield_action(
                ModuleFacts {
                    yield_marker: Presence::Present,
                    ..active
                },
                false
            ),
            YieldAction::ClearYield { reenable: false }
        );
    }

    #[test]
    fn legacy_bridge_block_is_stripped_without_touching_upstream_rules() {
        let upstream = "# header\nallow zygote tmpfs file *\n";
        assert_eq!(strip_legacy_bridge_block(upstream), upstream);
        let polluted = "allow zygote tmpfs file *\n\n# XEC-BRIDGE-BEGIN\nallow appdomain zygisk_file sock_file *\n# XEC-BRIDGE-END\nallow custom type file read\n";
        let cleaned = strip_legacy_bridge_block(polluted);
        assert_eq!(
            cleaned,
            "allow zygote tmpfs file *\nallow custom type file read\n"
        );
        assert!(!cleaned.contains("appdomain"));
        assert_eq!(strip_legacy_bridge_block(&cleaned), cleaned);
    }

    #[test]
    fn external_provider_ids_exclude_own_rezygisk_and_match_both_id_fields() {
        assert!(is_external_provider_id("zygisksu", ""));
        assert!(is_external_provider_id("renamed-dir", "ZygiskNext"));
        assert!(is_external_provider_id("NYAZYGISK", ""));
        assert!(is_external_provider_id("", "yukizygisk"));
        assert!(is_external_provider_id("neozygisk", ""));
        assert!(!is_external_provider_id("rezygisk", ""));
        assert!(!is_external_provider_id("custom-dir", "rezygisk"));
        assert!(!is_external_provider_id("hma_oss_zygisk", "hma_oss_zygisk"));
        assert!(is_rezygisk_module_id("renamed-dir", "rezygisk"));
        assert!(is_rezygisk_module_id("rezygisk", ""));
        assert!(!is_rezygisk_module_id("zygisksu", "zygisksu"));
    }

    #[test]
    fn monitor_health_before_zygote_injection_does_not_require_state_json() {
        let pre_inject_prop = "description=[Monitor: ✅] Standalone implementation of Zygisk.\n";
        assert!(monitor_health_state(pre_inject_prop, "", true, true, true));
        assert!(monitor_health_state(
            pre_inject_prop,
            r#"{"monitor":{"state":"0"}}"#,
            true,
            true,
            true
        ));
        assert!(!monitor_health_state(
            pre_inject_prop,
            r#"{"monitor":{"state":"3"}}"#,
            true,
            true,
            true
        ));
        assert!(!monitor_health_state(
            "description=[Monitor: ⛔] Standalone",
            "",
            true,
            true,
            true
        ));
        assert!(!monitor_health_state(
            pre_inject_prop,
            "",
            false,
            true,
            true
        ));
        assert!(!monitor_health_state(
            pre_inject_prop,
            "",
            true,
            false,
            true
        ));
        assert!(!monitor_health_state(
            pre_inject_prop,
            "",
            true,
            true,
            false
        ));
    }

    #[test]
    fn prop_and_state_json_parsers_follow_rezygisk_runtime_formats() {
        let prop = "id=rezygisk\n# description=fake\ndescription=[Monitor: ✅, ReZygisk 64-bit: ✅] Standalone\n";
        assert_eq!(
            module_prop_value(prop, "description"),
            Some("[Monitor: ✅, ReZygisk 64-bit: ✅] Standalone")
        );
        assert!(rezygisk_prop_ok(prop, "zygisk-ptrace64"));
        assert!(!rezygisk_prop_ok(
            "description=[Monitor: ⛔, ReZygisk 64-bit: ❌] Standalone",
            "zygisk-ptrace64"
        ));
        assert!(!rezygisk_prop_ok("id=rezygisk", "zygisk-ptrace64"));

        let state = r#"{
  "root": "KernelSU Next",
  "monitor": { "state": "0" },
  "rezygiskd": {
    "64": { "state": 1, "modules": ["hma_oss_zygisk", "other_mod", "hma_oss_zygisk"] },
    "32": { "state": 0, "modules": [] }
  },
  "zygote": { "64": 1 }
}"#;
        assert!(monitor_state_is_zero(state));
        assert!(daemon_state_running(state, "64"));
        assert!(!daemon_state_running(state, "32"));
        assert!(zygote_state_injected(state, "64"));
        assert!(!zygote_state_injected(state, "32"));
        assert_eq!(
            reported_module_ids(state),
            vec!["hma_oss_zygisk", "other_mod"]
        );
        assert!(is_fully_active(prop, state, "zygisk-ptrace64", true, true));
        assert!(!is_fully_active(
            prop,
            state,
            "zygisk-ptrace64",
            false,
            true
        ));
        assert!(!is_fully_active(
            prop,
            state,
            "zygisk-ptrace64",
            true,
            false
        ));

        let stopped =
            r#"{"monitor":{"state":"3"},"rezygiskd":{"64":{"state":1}},"zygote":{"64":1}}"#;
        assert!(!is_fully_active(
            prop,
            stopped,
            "zygisk-ptrace64",
            true,
            true
        ));
    }
}
