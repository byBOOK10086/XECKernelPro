//! Pure process-identification rules for the bundled TEE/TS engine.
//!
//! The runtime probes live in `builtin.rs`, which is Android-only. Keeping the
//! matching rules here lets host tests pin the exact process shapes without
//! depending on `/proc` or Android.

/// Runtime paths that identify processes belonging to the bundled attestation
/// chain. Matching by path keeps unrelated processes named `keymint`,
/// `supervisor` or `TEESimulator` out of the shutdown set.
pub const ENGINE_MARKERS: [&str; 10] = [
    "/data/adb/ksu/builtin",
    "/data/adb/tricky_store",
    "/data/adb/.xudc_secure/ta-enhanced",
    "/data/adb/modules/tricky_store",
    "/data/adb/modules/.tricky_store",
    "/data/adb/modules/oh_my_keymint",
    "/data/adb/modules/ohmykeymint",
    "/data/adb/omk/keymint",
    "/data/adb/omk/inject",
    "/data/adb/omk/injector",
];

/// Whether a process snapshot belongs to the bundled engine or its carrier.
pub fn is_engine_process(cmdline: &str, comm: &str, exe: &str, cwd: &str) -> bool {
    contains_engine_path(cmdline)
        || contains_engine_path(exe)
        || contains_engine_path(cwd)
        || comm.trim() == "TEESimulator"
}

/// Whether a process is Android's keystore2 daemon.
pub fn is_keystore2_process(comm: &str) -> bool {
    comm.trim() == "keystore2"
}

/// Whether text contains a complete engine path rather than a lookalike prefix.
pub fn contains_engine_path(text: &str) -> bool {
    ENGINE_MARKERS
        .iter()
        .any(|marker| mentions_path(text, marker))
}

fn mentions_path(text: &str, marker: &str) -> bool {
    text.match_indices(marker).any(|(start, _)| {
        let before_ok = text[..start]
            .chars()
            .next_back()
            .is_none_or(is_before_boundary);
        let after_ok = text[start + marker.len()..]
            .chars()
            .next()
            .is_none_or(is_after_boundary);
        before_ok && after_ok
    })
}

const fn is_before_boundary(ch: char) -> bool {
    ch.is_whitespace() || matches!(ch, '\0' | '\'' | '"' | '=' | '(' | '<' | '>' | '`' | ';')
}

const fn is_after_boundary(ch: char) -> bool {
    ch.is_whitespace()
        || matches!(
            ch,
            '\0' | '/' | '\'' | '"' | ')' | ']' | ';' | '&' | '|' | '<' | '>'
        )
}

#[cfg(test)]
mod tests {
    use super::{is_engine_process, is_keystore2_process};

    #[test]
    fn matches_runtime_path_in_cmdline() {
        assert!(is_engine_process(
            "/system/bin/sh\0/data/adb/tricky_store/engine/daemon\0",
            "daemon",
            "/system/bin/sh",
            "/data/adb/tricky_store/engine",
        ));
    }

    #[test]
    fn matches_staged_binary_by_exe_or_cwd() {
        assert!(is_engine_process(
            "keymint",
            "keymint",
            "/data/adb/tricky_store/engine/libs/arm64-v8a/keymint",
            "/",
        ));
        assert!(is_engine_process(
            "inject",
            "inject",
            "/data/adb/omk/inject",
            "/",
        ));
        assert!(is_engine_process(
            "keymint",
            "keymint",
            "/data/adb/omk/keymint",
            "/data/adb/modules/oh_my_keymint",
        ));
    }

    #[test]
    fn matches_legacy_java_daemon_by_comm() {
        assert!(is_engine_process("TEESimulator", "TEESimulator", "", ""));
    }

    #[test]
    fn ignores_unrelated_processes_with_similar_names() {
        assert!(!is_engine_process(
            "/system/bin/supervisor",
            "supervisor",
            "/system/bin/supervisor",
            "/",
        ));
        assert!(!is_engine_process(
            "/system/bin/keymint-helper",
            "keymint-helper",
            "/system/bin/keymint-helper",
            "/data/local/tmp",
        ));
        assert!(!is_engine_process(
            "/system/bin/sh\0-c\0cat /data/adb/omk/injector.payload",
            "sh",
            "/system/bin/sh",
            "/",
        ));
        assert!(!is_engine_process(
            "/data/adb/tricky_store_other/engine/daemon",
            "daemon",
            "/data/adb/tricky_store_other/engine/daemon",
            "/",
        ));
    }

    #[test]
    fn keystore2_is_not_an_engine_process() {
        assert!(!is_engine_process(
            "/apex/com.android.keystore/bin/keystore2",
            "keystore2",
            "/apex/com.android.keystore/bin/keystore2",
            "/",
        ));
        assert!(is_keystore2_process("keystore2\n"));
        assert!(!is_keystore2_process("keystore"));
    }
}
