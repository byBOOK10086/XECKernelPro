//! Pure helpers for the module install mutation lock.
//!
//! Kept outside `module` (which is `cfg(target_os = "android")`) so the host
//! test suite compiles and runs these units on every platform. Only
//! `parent_pid_of` touches `/proc`, and only when actually called.

/// Linux `dev_t` → (major, minor), same encoding as glibc's `major()`/`minor()`
/// and the kernel's `MAJOR()`/`MINOR()` that `/proc/locks` prints.
#[cfg(any(unix, test))]
const fn dev_major_minor(dev: u64) -> (u32, u32) {
    let major = ((dev >> 8) & 0xfff) | ((dev >> 32) & 0xffff_f000);
    let minor = (dev & 0xff) | ((dev >> 12) & 0xffff_ff00);
    (major as u32, minor as u32)
}

/// Parses `/proc/locks` for the PIDs holding a WRITE FLOCK on the given dev:ino.
/// A FLOCK line looks like:
/// `1: FLOCK  ADVISORY  WRITE 1234 08:01:1234567 0 EOF`
#[cfg(any(unix, test))]
fn flock_holders(locks: &str, dev_major: u32, dev_minor: u32, inode: u64) -> Vec<u32> {
    let mut holders = Vec::new();
    for line in locks.lines() {
        let fields: Vec<&str> = line.split_whitespace().collect();
        if fields.len() < 8 || fields[1] != "FLOCK" || fields[3] != "WRITE" {
            continue;
        }
        let mut dev_ino = fields[5].split(':');
        let (Some(major), Some(minor), Some(ino)) =
            (dev_ino.next(), dev_ino.next(), dev_ino.next())
        else {
            continue;
        };
        let matches = u32::from_str_radix(major, 16).ok() == Some(dev_major)
            && u32::from_str_radix(minor, 16).ok() == Some(dev_minor)
            && ino.parse::<u64>().ok() == Some(inode);
        if !matches {
            continue;
        }
        if let Ok(pid) = fields[4].parse::<u32>() {
            holders.push(pid);
        }
    }
    holders
}

#[cfg(unix)]
fn parent_pid_of(pid: u32) -> Option<u32> {
    let stat = std::fs::read_to_string(format!("/proc/{pid}/stat")).ok()?;
    // `comm` may contain spaces/parentheses: only fields after the LAST ')' are
    // reliable (`state ppid ...`).
    let after_comm = stat.rsplit_once(')')?.1;
    let mut fields = after_comm.split_whitespace();
    let _state = fields.next()?;
    fields.next()?.parse::<u32>().ok()
}

#[cfg(any(unix, test))]
fn ancestor_is_holder(
    holders: &[u32],
    current_pid: u32,
    parent_of: impl Fn(u32) -> Option<u32>,
) -> bool {
    // Strict ancestors only: the current process must never count as its own
    // "outer install". `recover_install_guards()` runs *after*
    // `lock_install_mutations()` has taken the flock, so /proc/locks names this
    // very pid; treating self as an ancestor would skip recovery forever and
    // leave interrupted install journals / half-installed modules stuck.
    let mut pid = match parent_of(current_pid) {
        Some(parent) if parent != current_pid => parent,
        _ => return false,
    };
    for _ in 0..64 {
        if holders.contains(&pid) {
            return true;
        }
        if pid <= 1 {
            break;
        }
        match parent_of(pid) {
            Some(parent) if parent != pid => pid = parent,
            _ => break,
        }
    }
    false
}

/// True only when an actual ancestor of this process owns the FLOCK on `file`
/// (same dev + inode). There is no environment-variable shortcut: a root process
/// could forge one, or a leftover child could inherit it into an unrelated later
/// install. Re-entrancy is therefore limited to "the outer ksud install that is
/// currently waiting on this process's script".
#[cfg(unix)]
pub fn lock_holder_is_ancestor(file: &std::fs::File) -> bool {
    use std::os::unix::fs::MetadataExt;
    let Ok(meta) = file.metadata() else {
        return false;
    };
    let Ok(locks) = std::fs::read_to_string("/proc/locks") else {
        return false;
    };
    let (major, minor) = dev_major_minor(meta.dev());
    let holders = flock_holders(&locks, major, minor, meta.ino());
    ancestor_is_holder(&holders, std::process::id(), parent_pid_of)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dev_major_minor_matches_kernel_encoding() {
        // makedev(8, 1) = (8 << 8) | 1; high bits encode major >= 4096.
        assert_eq!(dev_major_minor((8 << 8) | 1), (8, 1));
        assert_eq!(dev_major_minor((259 << 8) | 7), (259, 7));
        // major >= 4096 lives in the high 32 bits; minor >= 256 in bits 12+.
        let major: u64 = 0x1234_5678;
        let minor: u64 = 0x2ab;
        let dev = ((major & 0xfff) << 8)
            | (minor & 0xff)
            | ((major & !0xfff) << 32)
            | ((minor & !0xff) << 12);
        assert_eq!(dev_major_minor(dev), (major as u32, minor as u32));
    }

    #[test]
    fn flock_holders_match_dev_and_inode() {
        let locks = "1: FLOCK  ADVISORY  WRITE 1234 08:01:1234567 0 EOF\n\
                     2: FLOCK  ADVISORY  WRITE 99 08:01:1234568 0 EOF\n\
                     3: FLOCK  ADVISORY  WRITE 77 08:02:1234567 0 EOF\n\
                     4: FLOCK  ADVISORY  READ 55 08:01:1234567 0 EOF\n\
                     5: POSIX  ADVISORY  WRITE 66 08:01:1234567 0 EOF\n";
        assert_eq!(flock_holders(locks, 8, 1, 1_234_567), vec![1234]);
        assert_eq!(flock_holders(locks, 8, 2, 1_234_567), vec![77]);
        assert_eq!(flock_holders(locks, 8, 1, 42), Vec::<u32>::new());
    }

    #[test]
    fn ancestor_is_holder_walks_strict_ancestors_only() {
        // 100 -> 50 -> 20 -> 1; 20 and 50 are ancestors, 30 and 100 are not.
        let parent_of = |pid: u32| match pid {
            100 => Some(50),
            50 => Some(20),
            20 => Some(1),
            _ => None,
        };
        assert!(ancestor_is_holder(&[20], 100, parent_of));
        assert!(ancestor_is_holder(&[50], 100, parent_of));
        // Self-holding is never "an ancestor": recover_install_guards() must
        // still run after lock_install_mutations() took the lock itself (N-24).
        assert!(!ancestor_is_holder(&[100], 100, parent_of));
        assert!(!ancestor_is_holder(&[30], 100, parent_of));
        assert!(!ancestor_is_holder(&[20], 1, parent_of));
        // A malformed /proc chain (self-parent, cycle) must terminate.
        assert!(!ancestor_is_holder(&[7], 100, |_| Some(100)));
        assert!(!ancestor_is_holder(&[7], 100, |_| None));
    }
}
