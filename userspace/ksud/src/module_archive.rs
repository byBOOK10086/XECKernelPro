use anyhow::{Context, Result, anyhow, ensure};
use std::{
    collections::HashSet,
    fs::File,
    io::{Read, Seek, SeekFrom},
    path::Path,
};

pub const MAX_MODULE_ARCHIVE_SIZE: u64 = 512 * 1024 * 1024;
pub const MAX_MODULE_PROP_SIZE: u64 = 64 * 1024;
const ZIP_CENTRAL_HEADER: [u8; 4] = *b"PK\x01\x02";

/// Find `<dir>/module.prop` inside the archive, for zips repacked with a wrapper folder.
pub fn find_nested_module_prop(archive: &zip::ZipArchive<File>) -> Option<&str> {
    archive
        .file_names()
        .find(|name| name.ends_with("/module.prop") && name.matches('/').count() == 1)
}

/// Validate the names shared by the Rust extractor and the shell installer.
pub fn validate_module_archive(
    archive: &mut zip::ZipArchive<File>,
    zip_path: &Path,
) -> Result<u64> {
    let mut paths = HashSet::new();
    let mut total = 0u64;
    let mut directory = std::io::BufReader::new(File::open(zip_path)?);
    directory.seek(SeekFrom::Start(archive.central_directory_start()))?;

    for index in 0..archive.len() {
        let entry = archive.by_index(index)?;
        // zip indexes one record per raw name. Verify the index still covers
        // each physical record in order before handing the file to BusyBox.
        ensure!(
            directory.stream_position()? == entry.central_header_start(),
            "module archive contains duplicate central directory entries"
        );
        let mut header = [0u8; 46];
        directory.read_exact(&mut header)?;
        ensure!(
            header.starts_with(&ZIP_CENTRAL_HEADER),
            "invalid ZIP central file header"
        );
        let variable_len: i64 = [28, 30, 32]
            .into_iter()
            .map(|i| i64::from(u16::from_le_bytes([header[i], header[i + 1]])))
            .sum();
        directory.seek_relative(variable_len)?;

        let name = entry.name();
        ensure!(
            !name.starts_with('/')
                && !name.contains(['\\', ':'])
                && !name.split('/').any(|part| part == ".."),
            "module archive contains unsupported path: {name}"
        );
        let path = entry
            .enclosed_name()
            .filter(|path| !path.as_os_str().is_empty())
            .with_context(|| format!("invalid module archive path: {name}"))?;
        ensure!(
            !entry.is_symlink(),
            "module archive contains unsupported symlink: {name}"
        );
        ensure!(
            paths.insert(path),
            "module archive contains duplicate path: {name}"
        );

        total = total
            .checked_add(entry.size())
            .ok_or_else(|| anyhow!("module archive uncompressed size overflow"))?;
        ensure!(
            total <= MAX_MODULE_ARCHIVE_SIZE,
            "module archive exceeds {} MiB uncompressed",
            MAX_MODULE_ARCHIVE_SIZE / (1024 * 1024)
        );
        // The size in the central directory is only a claim until decoded.
        let declared_size = entry.size();
        let actual_size = std::io::copy(&mut entry.take(declared_size + 1), &mut std::io::sink())?;
        ensure!(
            actual_size == declared_size,
            "incorrect uncompressed size for {index}"
        );
    }

    let mut signature = [0u8; 4];
    directory.read_exact(&mut signature)?;
    ensure!(
        signature != ZIP_CENTRAL_HEADER,
        "module archive contains unindexed central directory entries"
    );
    Ok(total)
}
