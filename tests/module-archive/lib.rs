#[cfg(test)]
#[allow(dead_code)]
#[path = "../../userspace/ksud/src/module_archive.rs"]
pub mod module_archive;

#[cfg(test)]
mod tests {
    use std::{
        fs::{File, OpenOptions},
        io::{Seek, SeekFrom, Write},
    };

    use tempfile::TempDir;
    use zip::{ZipArchive, ZipWriter, write::SimpleFileOptions};

    use crate::module_archive::{
        MAX_MODULE_ARCHIVE_SIZE, find_nested_module_prop, validate_module_archive,
    };

    fn write_archive<F>(build: F) -> (TempDir, std::path::PathBuf)
    where
        F: FnOnce(&mut ZipWriter<File>),
    {
        let directory = TempDir::new_in(std::env::current_dir().unwrap()).unwrap();
        let path = directory.path().join("module.zip");
        let file = File::create(&path).unwrap();
        let mut archive = ZipWriter::new(file);
        build(&mut archive);
        archive.finish().unwrap();
        (directory, path)
    }

    fn add_file(archive: &mut ZipWriter<File>, name: &str, bytes: &[u8]) {
        archive
            .start_file(name, SimpleFileOptions::default())
            .unwrap();
        archive.write_all(bytes).unwrap();
    }

    fn validate(path: &std::path::Path) -> anyhow::Result<u64> {
        let mut archive = ZipArchive::new(File::open(path)?)?;
        validate_module_archive(&mut archive, path)
    }

    #[test]
    fn accepts_regular_and_single_wrapper_module_prop() {
        let (_root_dir, root) = write_archive(|archive| {
            add_file(archive, "module.prop", b"id=valid\n");
            add_file(archive, "system/bin/tool", b"payload");
        });
        let mut archive = ZipArchive::new(File::open(&root).unwrap()).unwrap();
        assert_eq!(find_nested_module_prop(&archive), None);
        assert_eq!(validate_module_archive(&mut archive, &root).unwrap(), 16);

        let (_wrapped_dir, wrapped) = write_archive(|archive| {
            add_file(archive, "package/module.prop", b"id=valid\n");
        });
        let archive = ZipArchive::new(File::open(&wrapped).unwrap()).unwrap();
        assert_eq!(find_nested_module_prop(&archive), Some("package/module.prop"));
    }

    #[test]
    fn rejects_unsafe_paths() {
        for path_name in ["../escape", "/absolute", "C:/drive", "folder\\escape"] {
            let (_directory, path) = write_archive(|archive| add_file(archive, path_name, b"x"));
            assert!(validate(&path).is_err(), "accepted unsafe path {path_name}");
        }
    }

    #[test]
    fn rejects_duplicate_normalized_paths() {
        let (_directory, path) = write_archive(|archive| {
            add_file(archive, "same", b"first");
            add_file(archive, "./same", b"second");
        });
        assert!(validate(&path).is_err());
    }

    #[test]
    fn rejects_unindexed_central_directory_entries() {
        let (_directory, path) = write_archive(|archive| {
            add_file(archive, "first", b"one");
            add_file(archive, "second", b"two");
        });
        let mut bytes = std::fs::read(&path).unwrap();
        let eocd = bytes
            .windows(4)
            .rposition(|signature| signature == b"PK\x05\x06")
            .unwrap();
        bytes[eocd + 8..eocd + 10].copy_from_slice(&1u16.to_le_bytes());
        bytes[eocd + 10..eocd + 12].copy_from_slice(&1u16.to_le_bytes());
        bytes[eocd + 12..eocd + 16].copy_from_slice(&51u32.to_le_bytes());
        std::fs::write(&path, bytes).unwrap();

        let mut archive = ZipArchive::new(File::open(&path).unwrap()).unwrap();
        let error = validate_module_archive(&mut archive, &path).unwrap_err();
        assert!(
            error.to_string().contains("unindexed central directory entries"),
            "unexpected validation error: {error:#}"
        );
    }

    #[test]
    fn rejects_symlink_entries() {
        let (_directory, path) = write_archive(|archive| {
            archive
                .add_symlink("link", "target", SimpleFileOptions::default())
                .unwrap();
        });
        assert!(validate(&path).is_err());
    }

    #[test]
    fn rejects_claimed_uncompressed_size_over_the_limit() {
        let (_directory, path) = write_archive(|archive| add_file(archive, "small", b"x"));
        let mut archive = ZipArchive::new(File::open(&path).unwrap()).unwrap();
        let central_header = archive.by_index(0).unwrap().central_header_start();
        let mut file = OpenOptions::new().write(true).open(&path).unwrap();
        file.seek(SeekFrom::Start(central_header + 24)).unwrap();
        file.write_all(&((MAX_MODULE_ARCHIVE_SIZE + 1) as u32).to_le_bytes())
            .unwrap();

        assert!(validate(&path).is_err());
    }

    #[test]
    fn rejects_declared_size_that_does_not_match_decoded_bytes() {
        let (_directory, path) = write_archive(|archive| add_file(archive, "small", b"x"));
        let mut archive = ZipArchive::new(File::open(&path).unwrap()).unwrap();
        let central_header = archive.by_index(0).unwrap().central_header_start();
        let mut file = OpenOptions::new().write(true).open(&path).unwrap();
        file.seek(SeekFrom::Start(central_header + 24)).unwrap();
        file.write_all(&0u32.to_le_bytes()).unwrap();

        assert!(validate(&path).is_err());
    }
}
