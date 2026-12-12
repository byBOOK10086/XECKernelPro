use std::{
    fs,
    io::{self, ErrorKind},
    os::unix::fs::symlink,
    path::Path,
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

pub fn is_independent(daemon: &Path, alias: &Path) -> io::Result<bool> {
    match fs::read_link(alias) {
        Ok(target) => Ok(target != daemon),
        Err(error) if error.kind() == ErrorKind::NotFound => Ok(false),
        Err(error) if error.kind() == ErrorKind::InvalidInput => Ok(true),
        Err(error) => Err(error),
    }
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
}
