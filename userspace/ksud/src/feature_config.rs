use std::collections::HashMap;
use std::fs::{self, File, OpenOptions};
use std::io::{ErrorKind, Read, Write};
use std::path::Path;

/// Decode the existing little-endian feature-config format.
pub fn read_binary_config(
    mut file: impl Read,
    expected_magic: u32,
    expected_version: u32,
) -> anyhow::Result<HashMap<u32, u64>> {
    let mut magic_buf = [0u8; 4];
    file.read_exact(&mut magic_buf)
        .context("Failed to read magic")?;
    let magic = u32::from_le_bytes(magic_buf);
    anyhow::ensure!(
        magic == expected_magic,
        "Invalid feature config magic: expected 0x{expected_magic:08x}, got 0x{magic:08x}"
    );

    let mut version_buf = [0u8; 4];
    file.read_exact(&mut version_buf)
        .context("Failed to read version")?;
    let version = u32::from_le_bytes(version_buf);
    if version != expected_version {
        log::warn!("Feature config version mismatch: expected {expected_version}, got {version}");
    }

    let mut count_buf = [0u8; 4];
    file.read_exact(&mut count_buf)
        .context("Failed to read count")?;
    let count = u32::from_le_bytes(count_buf);
    let mut features = HashMap::new();
    for _ in 0..count {
        let mut id_buf = [0u8; 4];
        let mut value_buf = [0u8; 8];
        file.read_exact(&mut id_buf)
            .context("Failed to read feature id")?;
        file.read_exact(&mut value_buf)
            .context("Failed to read feature value")?;
        features.insert(u32::from_le_bytes(id_buf), u64::from_le_bytes(value_buf));
    }
    log::info!("Loaded {} features from config", features.len());
    Ok(features)
}

/// Encode the existing little-endian feature-config format.
pub fn encode_binary_config(
    features: &HashMap<u32, u64>,
    magic: u32,
    version: u32,
) -> anyhow::Result<Vec<u8>> {
    let mut data = Vec::new();
    data.extend_from_slice(&magic.to_le_bytes());
    data.extend_from_slice(&version.to_le_bytes());
    data.extend_from_slice(&u32::try_from(features.len())?.to_le_bytes());
    for (&id, &value) in features {
        data.extend_from_slice(&id.to_le_bytes());
        data.extend_from_slice(&value.to_le_bytes());
    }
    Ok(data)
}

/// Lock all feature-config readers and read-modify-write operations.
pub fn lock_config(path: &Path) -> anyhow::Result<File> {
    let parent = path.parent().context("Feature config lock has no parent")?;
    fs::create_dir_all(parent).context("Failed to create feature config directory")?;
    let lock = OpenOptions::new()
        .read(true)
        .write(true)
        .create(true)
        .truncate(false)
        .open(path)
        .context("Failed to open feature config lock")?;
    lock.lock().context("Failed to lock feature config")?;
    Ok(lock)
}

/// Atomically replace one config file, then request a parent-directory sync.
pub fn write_config_file(path: &Path, data: &[u8]) -> anyhow::Result<()> {
    let parent = path.parent().context("Feature config path has no parent")?;
    let mut file = tempfile::NamedTempFile::new_in(parent)
        .with_context(|| format!("Failed to create temporary file for {}", path.display()))?;
    file.write_all(data)?;
    file.as_file().sync_all()?;
    file.persist(path)
        .with_context(|| format!("Failed to replace {}", path.display()))?;
    sync_config_dir(parent);
    Ok(())
}

pub fn sync_config_dir(path: &Path) {
    if let Ok(directory) = File::open(path) {
        let _ = directory.sync_all();
    }
}

pub fn read_partition_guard_strict(path: &Path) -> anyhow::Result<bool> {
    match fs::read_to_string(path) {
        Ok(value) => match value.trim().to_ascii_lowercase().as_str() {
            "1" | "on" | "true" | "yes" | "enable" | "enabled" => Ok(true),
            "0" | "off" | "false" | "no" | "disable" | "disabled" => Ok(false),
            _ => anyhow::bail!("invalid partition guard strict-mode marker"),
        },
        Err(error) if error.kind() == ErrorKind::NotFound => Ok(false),
        Err(error) => Err(error).context("Failed to read partition guard strict-mode marker"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const MAGIC: u32 = 0x7f4b5355;
    const VERSION: u32 = 1;

    #[test]
    fn feature_config_round_trips_without_changing_its_wire_format() {
        let config = HashMap::from([(0, 0), (8, 0x203), (u32::MAX, u64::MAX)]);
        let bytes = encode_binary_config(&config, MAGIC, VERSION).unwrap();
        assert_eq!(
            read_binary_config(bytes.as_slice(), MAGIC, VERSION).unwrap(),
            config
        );
    }

    #[test]
    fn feature_config_rejects_invalid_magic_and_truncated_records() {
        assert!(read_binary_config([0u8; 12].as_slice(), MAGIC, VERSION).is_err());
        let mut truncated = Vec::new();
        truncated.extend_from_slice(&MAGIC.to_le_bytes());
        truncated.extend_from_slice(&VERSION.to_le_bytes());
        truncated.extend_from_slice(&1u32.to_le_bytes());
        truncated.extend_from_slice(&7u32.to_le_bytes());
        assert!(read_binary_config(truncated.as_slice(), MAGIC, VERSION).is_err());
    }

    #[test]
    fn atomic_config_replacement_round_trips_and_leaves_no_temporary_file() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join(".feature_config");
        let config = HashMap::from([(8, 1)]);
        let bytes = encode_binary_config(&config, MAGIC, VERSION).unwrap();
        write_config_file(&path, &bytes).unwrap();
        assert_eq!(
            read_binary_config(File::open(&path).unwrap(), MAGIC, VERSION).unwrap(),
            config
        );
        assert_eq!(
            fs::read_dir(directory.path()).unwrap().count(),
            1,
            "atomic replacement leaves no sibling temporary files"
        );
    }

    #[test]
    fn strict_marker_distinguishes_absent_valid_and_corrupt_values() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join(".partition_guard_strict");
        assert!(!read_partition_guard_strict(&path).unwrap());
        fs::write(&path, b"enabled\n").unwrap();
        assert!(read_partition_guard_strict(&path).unwrap());
        fs::write(&path, b"disabled\n").unwrap();
        assert!(!read_partition_guard_strict(&path).unwrap());
        fs::write(&path, b"corrupt\n").unwrap();
        assert!(read_partition_guard_strict(&path).is_err());
    }

    #[test]
    fn feature_config_lock_excludes_concurrent_writers() {
        let directory = tempfile::tempdir().unwrap();
        let lock_path = directory.path().join(".feature_config.lock");
        let _lock = lock_config(&lock_path).unwrap();
        let contender = OpenOptions::new()
            .read(true)
            .write(true)
            .open(&lock_path)
            .unwrap();
        assert!(matches!(
            contender.try_lock(),
            Err(std::fs::TryLockError::WouldBlock)
        ));
    }
}
use anyhow::Context;
