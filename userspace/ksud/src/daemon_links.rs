use std::{
    fs,
    io::{self, ErrorKind},
    os::unix::fs::symlink,
    path::{Path, PathBuf},
};

pub fn create_alias(daemon: &Path, alias: &Path) -> io::Result<()> {
    if let Some(parent) = alias.parent() {
        fs::create_dir_all(parent)?;
    }
    match symlink(daemon, alias) {
        Err(error) if error.kind() == ErrorKind::AlreadyExists => Ok(()),
        result => result,
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Entry {
    Missing,
    Alias,
    Independent,
}

fn inspect(daemon: &Path, alias: &Path) -> io::Result<Entry> {
    match fs::read_link(alias) {
        Ok(target) if points_to_daemon(daemon, alias, &target) => Ok(Entry::Alias),
        Ok(_) => Ok(Entry::Independent),
        Err(error) if error.kind() == ErrorKind::NotFound => Ok(Entry::Missing),
        Err(error) if error.kind() == ErrorKind::InvalidInput => Ok(Entry::Independent),
        Err(error) => Err(error),
    }
}

fn points_to_daemon(daemon: &Path, alias: &Path, target: &Path) -> bool {
    if target == daemon {
        return true;
    }
    // Resolve the containing directory without following the last component.
    // A direct alias continues to belong to xudc when the binary is absent.
    if target.file_name() != daemon.file_name() {
        return false;
    }
    let Some((daemon_parent, alias_parent)) = daemon.parent().zip(alias.parent()) else {
        return false;
    };
    let target = alias_parent.join(target);
    target
        .parent()
        .and_then(|parent| parent.canonicalize().ok())
        .zip(daemon_parent.canonicalize().ok())
        .is_some_and(|(target_dir, daemon_dir)| target_dir == daemon_dir)
}

pub fn is_independent(daemon: &Path, alias: &Path) -> io::Result<bool> {
    Ok(inspect(daemon, alias)? == Entry::Independent)
}

pub fn remove_alias(daemon: &Path, alias: &Path) -> io::Result<()> {
    if inspect(daemon, alias)? != Entry::Alias {
        return Ok(());
    }
    match fs::remove_file(alias) {
        Err(error) if error.kind() == ErrorKind::NotFound => Ok(()),
        result => result,
    }
}

pub fn ensure_owned_alias(daemon: &Path, alias: &Path) -> io::Result<()> {
    if let Some(parent) = alias.parent() {
        fs::create_dir_all(parent)?;
    }
    match fs::symlink_metadata(alias) {
        Ok(meta) if !meta.file_type().is_symlink() => return Ok(()),
        Ok(_) => {
            if fs::read_link(alias).is_ok_and(|target| points_to_daemon(daemon, alias, &target)) {
                return Ok(());
            }
        }
        Err(error) if error.kind() == ErrorKind::NotFound => {}
        Err(error) => return Err(error),
    }

    let parent = alias.parent().unwrap_or_else(|| Path::new("."));
    let temp_dir = tempfile::Builder::new()
        .prefix(".daemon-link-")
        .tempdir_in(parent)?;
    let replacement = temp_dir.path().join("alias");
    symlink(daemon, &replacement)?;
    fs::rename(&replacement, alias)
}

pub fn ensure_bin_links_to_daemon(daemon: &Path, bin_dir: &Path) -> io::Result<()> {
    for name in ["ksud", "resetprop"] {
        ensure_owned_alias(daemon, &bin_dir.join(name))?;
    }
    Ok(())
}

#[cfg(target_os = "android")]
pub fn reconcile_own_bin_links_if_ours() -> io::Result<()> {
    if !crate::ksucalls::probe_own_driver() {
        return Ok(());
    }
    let daemon = PathBuf::from(crate::defs::DAEMON_PATH);
    if !daemon.exists() {
        return Ok(());
    }
    ensure_bin_links_to_daemon(&daemon, Path::new(crate::defs::BINARY_DIR))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn creates_missing_alias_and_recognizes_owned_link() -> io::Result<()> {
        let root = tempfile::tempdir()?;
        let daemon = root.path().join("xudc");
        let alias = root.path().join("bin/ksud");
        fs::write(&daemon, b"xudc")?;
        assert!(!is_independent(&daemon, &alias)?);
        create_alias(&daemon, &alias)?;
        create_alias(&daemon, &alias)?;
        assert_eq!(fs::read_link(&alias)?, daemon);
        assert!(!is_independent(&daemon, &alias)?);
        Ok(())
    }

    #[test]
    fn preserves_independent_daemon() -> io::Result<()> {
        let root = tempfile::tempdir()?;
        let daemon = root.path().join("xudc");
        let alias = root.path().join("ksud");
        fs::write(&alias, b"independent ksud")?;
        create_alias(&daemon, &alias)?;
        assert_eq!(fs::read(&alias)?, b"independent ksud");
        assert!(is_independent(&daemon, &alias)?);
        Ok(())
    }

    #[test]
    fn preserves_independent_dangling_link() -> io::Result<()> {
        let root = tempfile::tempdir()?;
        let daemon = root.path().join("xudc");
        let alias = root.path().join("ksud");
        let independent = root.path().join("other/ksud");
        symlink(&independent, &alias)?;
        create_alias(&daemon, &alias)?;
        assert_eq!(fs::read_link(&alias)?, independent);
        assert!(is_independent(&daemon, &alias)?);
        Ok(())
    }

    #[test]
    fn recognizes_relative_aliases_even_with_the_daemon_absent() -> io::Result<()> {
        let root = tempfile::tempdir()?;
        let daemon = root.path().join("xudc");
        let historical_alias = root.path().join("ksud");
        let bin_dir = root.path().join("ksu/bin");
        let current_alias = bin_dir.join("ksud");
        fs::create_dir_all(bin_dir)?;
        symlink("xudc", &historical_alias)?;
        symlink("../../xudc", &current_alias)?;

        for alias in [&historical_alias, &current_alias] {
            assert!(!is_independent(&daemon, alias)?);
            remove_alias(&daemon, alias)?;
            assert_eq!(
                fs::symlink_metadata(alias).unwrap_err().kind(),
                ErrorKind::NotFound
            );
        }
        Ok(())
    }

    #[test]
    fn preserves_foreign_executable_with_the_same_filename() -> io::Result<()> {
        let root = tempfile::tempdir()?;
        let daemon = root.path().join("xudc");
        let foreign = root.path().join("other/xudc");
        let alias = root.path().join("ksud");
        fs::create_dir(root.path().join("other"))?;
        fs::write(&foreign, b"independent executable")?;
        symlink("other/xudc", &alias)?;

        assert!(is_independent(&daemon, &alias)?);
        remove_alias(&daemon, &alias)?;
        assert_eq!(fs::read(&alias)?, b"independent executable");
        Ok(())
    }

    #[test]
    fn repoints_symlink_from_external_daemon_to_own_daemon() -> io::Result<()> {
        let root = tempfile::tempdir()?;
        let daemon = root.path().join("xudc");
        let external = root.path().join("ksud");
        let bin_dir = root.path().join("bin");
        fs::create_dir_all(&bin_dir)?;
        fs::write(&daemon, b"xudc")?;
        fs::write(&external, b"external ksud")?;
        symlink(&external, bin_dir.join("ksud"))?;
        symlink(&external, bin_dir.join("resetprop"))?;

        ensure_bin_links_to_daemon(&daemon, &bin_dir)?;

        assert_eq!(fs::read_link(bin_dir.join("ksud"))?, daemon);
        assert_eq!(fs::read_link(bin_dir.join("resetprop"))?, daemon);
        assert_eq!(fs::read(&external)?, b"external ksud");
        assert!(!is_independent(&daemon, &bin_dir.join("ksud"))?);
        Ok(())
    }

    #[test]
    fn owned_alias_keeps_regular_file_and_creates_missing_link() -> io::Result<()> {
        let root = tempfile::tempdir()?;
        let daemon = root.path().join("xudc");
        let regular = root.path().join("ksud");
        let missing = root.path().join("bin/ksud");
        fs::write(&regular, b"standalone binary")?;

        ensure_owned_alias(&daemon, &regular)?;
        assert_eq!(fs::read(&regular)?, b"standalone binary");
        ensure_owned_alias(&daemon, &missing)?;
        assert_eq!(fs::read_link(&missing)?, daemon);
        ensure_owned_alias(&daemon, &missing)?;
        Ok(())
    }
}
