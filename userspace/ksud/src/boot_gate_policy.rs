//! Bootloader-unlock predicate (pure, host-testable — no Android property calls).
//!
//! `ro.boot.flash.locked=0` + `ro.boot.verifiedbootstate=orange|red` is the hard
//! condition. `ro.boot.vbmeta.device_state` is **not published** by some ROMs
//! (Xiaomi Android 17, 2026-12-18 bugreport: getprop and /proc/bootconfig both
//! lack it) — its absence must not be treated as "locked", otherwise the boot
//! gate blocks the engine table forever. An explicit `locked` still vetoes.

/// Decide whether the raw boot triple describes an unlocked bootloader.
pub fn unlock_verdict(flash: &str, verified: &str, vbmeta: &str) -> bool {
    let triple = flash == "0" && matches!(verified, "orange" | "red");
    triple && (vbmeta.is_empty() || vbmeta.eq_ignore_ascii_case("unlocked"))
}

#[cfg(test)]
mod tests {
    use super::unlock_verdict;

    #[test]
    fn missing_vbmeta_is_tolerated_when_the_rest_is_unlocked() {
        assert!(unlock_verdict("0", "orange", ""));
        assert!(unlock_verdict("0", "red", ""));
        assert!(unlock_verdict("0", "orange", "unlocked"));
    }

    #[test]
    fn explicit_locked_vbmeta_or_locked_flash_still_vetoes() {
        assert!(!unlock_verdict("0", "orange", "locked"));
        assert!(!unlock_verdict("1", "orange", ""));
        assert!(!unlock_verdict("0", "green", ""));
    }
}
