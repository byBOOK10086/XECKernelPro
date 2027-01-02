use anyhow::{Context, Result, anyhow, bail, ensure};
use log::warn;
use std::{
    fmt,
    fs::{self, File, OpenOptions},
    io::{Seek, SeekFrom, Write},
    path::{Component, Path, PathBuf},
    time::{SystemTime, UNIX_EPOCH},
};

#[cfg(unix)]
use std::os::unix::fs::PermissionsExt;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[cfg_attr(not(target_os = "android"), allow(dead_code))]
pub enum TeeSwitchStage {
    Lock,
    Guard,
    Stop,
    External,
    Runtime,
    Keystore,
    Trees,
    Rollback,
}

impl TeeSwitchStage {
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Lock => "lock",
            Self::Guard => "guard",
            Self::Stop => "stop",
            Self::External => "external",
            Self::Runtime => "runtime",
            Self::Keystore => "keystore",
            Self::Trees => "trees",
            Self::Rollback => "rollback",
        }
    }
}

impl fmt::Display for TeeSwitchStage {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str(self.as_str())
    }
}

#[derive(Debug)]
pub struct TeeSwitchFailure {
    pub stage: TeeSwitchStage,
    pub source: anyhow::Error,
}

impl TeeSwitchFailure {
    pub const fn new(stage: TeeSwitchStage, source: anyhow::Error) -> Self {
        Self { stage, source }
    }
}

impl fmt::Display for TeeSwitchFailure {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(
            formatter,
            "TEE switch failed at {}: {:#}",
            self.stage, self.source
        )
    }
}

impl std::error::Error for TeeSwitchFailure {
    fn source(&self) -> Option<&(dyn std::error::Error + 'static)> {
        Some(self.source.as_ref())
    }
}

#[cfg_attr(not(target_os = "android"), allow(dead_code))]
pub fn failure(stage: TeeSwitchStage, source: impl Into<anyhow::Error>) -> anyhow::Error {
    TeeSwitchFailure::new(stage, source.into()).into()
}

pub fn stage_of(error: &anyhow::Error) -> Option<TeeSwitchStage> {
    error
        .downcast_ref::<TeeSwitchFailure>()
        .map(|failure| failure.stage)
        .or_else(|| {
            error.chain().find_map(|cause| {
                cause
                    .downcast_ref::<TeeSwitchFailure>()
                    .map(|failure| failure.stage)
            })
        })
}

#[derive(Debug)]
pub struct FileSnapshot {
    path: PathBuf,
    existed: bool,
    bytes: Vec<u8>,
    mode: u32,
}

impl FileSnapshot {
    pub fn capture(path: &Path) -> Result<Self> {
        match fs::symlink_metadata(path) {
            Ok(metadata) => {
                ensure!(
                    metadata.is_file(),
                    "refusing to snapshot non-regular file {}",
                    path.display()
                );
                let bytes = fs::read(path).with_context(|| format!("读取 {}", path.display()))?;
                Ok(Self {
                    path: path.to_path_buf(),
                    existed: true,
                    bytes,
                    mode: metadata_mode(&metadata),
                })
            }
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(Self {
                path: path.to_path_buf(),
                existed: false,
                bytes: Vec::new(),
                mode: 0,
            }),
            Err(error) => Err(error).with_context(|| format!("读取 {}", path.display())),
        }
    }

    pub fn restore(&self) -> Result<()> {
        if !self.existed {
            remove_file_if_present(&self.path)?;
            return Ok(());
        }
        if let Some(parent) = self.path.parent() {
            fs::create_dir_all(parent).with_context(|| format!("创建 {}", parent.display()))?;
        }
        fs::write(&self.path, &self.bytes)
            .with_context(|| format!("恢复 {}", self.path.display()))?;
        apply_mode(&self.path, self.mode)
    }
}

#[cfg_attr(not(unix), allow(clippy::missing_const_for_fn))]
fn metadata_mode(metadata: &fs::Metadata) -> u32 {
    #[cfg(unix)]
    {
        metadata.permissions().mode()
    }
    #[cfg(not(unix))]
    {
        let _ = metadata;
        0
    }
}

#[cfg_attr(
    not(unix),
    allow(clippy::missing_const_for_fn, clippy::unnecessary_wraps)
)]
fn apply_mode(path: &Path, mode: u32) -> Result<()> {
    #[cfg(unix)]
    fs::set_permissions(path, fs::Permissions::from_mode(mode))
        .with_context(|| format!("恢复权限 {}", path.display()))?;
    #[cfg(not(unix))]
    {
        let _ = (path, mode);
    }
    Ok(())
}

fn remove_file_if_present(path: &Path) -> Result<()> {
    match fs::remove_file(path) {
        Ok(()) => Ok(()),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(error) => Err(error).with_context(|| format!("删除 {}", path.display())),
    }
}

fn remove_dir_if_present(path: &Path) -> Result<()> {
    match fs::remove_dir_all(path) {
        Ok(()) => Ok(()),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(error) => Err(error).with_context(|| format!("清理 {}", path.display())),
    }
}

fn lexists(path: &Path) -> bool {
    fs::symlink_metadata(path).is_ok()
}

#[derive(Debug)]
pub struct TeeTransaction {
    root: PathBuf,
    marker: PathBuf,
    manifest: PathBuf,
    next_index: usize,
    entries: Vec<(PathBuf, PathBuf)>,
}

impl TeeTransaction {
    pub fn new(parent: &Path) -> Result<Self> {
        fs::create_dir_all(parent).with_context(|| format!("创建 {}", parent.display()))?;
        recover_transactions(parent)?;
        let nonce = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map_or(0, |elapsed| elapsed.as_nanos());
        let root = parent.join(format!(".tee-switch-txn-{}-{nonce}", std::process::id()));
        let marker = parent.join(format!(
            ".tee-switch-cleanup-{}-{nonce}.pending",
            std::process::id()
        ));
        fs::create_dir(&root).with_context(|| format!("创建 {}", root.display()))?;
        let manifest = root.join("manifest");
        OpenOptions::new()
            .create(true)
            .append(true)
            .open(&manifest)
            .with_context(|| format!("创建 {}", manifest.display()))?;
        Ok(Self {
            root,
            marker,
            manifest,
            next_index: 0,
            entries: Vec::new(),
        })
    }

    pub fn stage(&mut self, original: &Path) -> Result<bool> {
        match fs::symlink_metadata(original) {
            Ok(_) => {}
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(false),
            Err(error) => {
                return Err(error).with_context(|| format!("读取 {}", original.display()));
            }
        }
        ensure!(
            !self
                .entries
                .iter()
                .any(|(existing, _)| existing == original),
            "路径已被暂存: {}",
            original.display()
        );
        let staged = self.root.join(format!("item-{}", self.next_index));
        let mut manifest = OpenOptions::new()
            .read(true)
            .write(true)
            .open(&self.manifest)
            .with_context(|| format!("打开 {}", self.manifest.display()))?;
        let manifest_len = manifest
            .metadata()
            .with_context(|| format!("读取 {}", self.manifest.display()))?
            .len();
        manifest
            .seek(SeekFrom::End(0))
            .with_context(|| format!("定位 {}", self.manifest.display()))?;
        writeln!(manifest, "{}\t{}", original.display(), self.next_index)
            .with_context(|| format!("写入 {}", self.manifest.display()))?;
        manifest.sync_all()?;
        if let Err(error) = fs::rename(original, &staged) {
            let revert = manifest
                .set_len(manifest_len)
                .and_then(|()| manifest.sync_all())
                .with_context(|| format!("回退 {}", self.manifest.display()));
            if let Err(manifest_error) = revert {
                warn!("{manifest_error:#}");
            }
            return Err(error)
                .with_context(|| format!("暂存 {} -> {}", original.display(), staged.display()));
        }
        drop(manifest);
        self.entries.push((original.to_path_buf(), staged));
        self.next_index += 1;
        Ok(true)
    }

    pub fn rollback(&mut self) -> Result<()> {
        let mut first_error: Option<anyhow::Error> = None;
        for (original, staged) in self.entries.iter().rev() {
            if !lexists(staged) {
                continue;
            }
            if lexists(original) {
                first_error.get_or_insert_with(|| {
                    anyhow!(
                        "cannot restore {}: destination already exists",
                        original.display()
                    )
                });
                continue;
            }
            if let Some(parent) = original.parent()
                && let Err(error) = fs::create_dir_all(parent)
            {
                first_error.get_or_insert_with(|| {
                    anyhow!(error).context(format!("创建 {}", parent.display()))
                });
                continue;
            }
            if let Err(error) = fs::rename(staged, original) {
                first_error.get_or_insert_with(|| {
                    anyhow!(error).context(format!(
                        "恢复 {} -> {}",
                        staged.display(),
                        original.display()
                    ))
                });
            }
        }
        if let Some(error) = first_error {
            return Err(error);
        }
        self.entries.clear();
        if let Err(error) = remove_dir_if_present(&self.root) {
            warn!(
                "rolled back TEE switch transaction but could not remove {}: {error:#}",
                self.root.display()
            );
        }
        Ok(())
    }

    pub fn commit(&mut self) -> Result<()> {
        if let Err(error) = write_cleanup_marker(&self.marker, &self.root) {
            let marker_error = error.context(format!("写入 {}", self.marker.display()));
            return match self.rollback() {
                Ok(()) => Err(marker_error.context("TEE 切换提交标记写入失败，已回滚暂存内容")),
                Err(rollback_error) => Err(marker_error.context(format!(
                    "TEE 切换提交标记写入失败，回滚也未完成: {rollback_error:#}"
                ))),
            };
        }
        self.entries.clear();
        finish_committed_transaction(&self.marker, &self.root, remove_dir_if_present);
        Ok(())
    }
}

fn write_cleanup_marker(marker: &Path, root: &Path) -> Result<()> {
    let parent = marker
        .parent()
        .ok_or_else(|| anyhow!("cleanup marker has no parent: {}", marker.display()))?;
    let file_name = marker
        .file_name()
        .ok_or_else(|| anyhow!("cleanup marker has no file name: {}", marker.display()))?;
    let mut temp_name = file_name.to_os_string();
    temp_name.push(".tmp");
    let temp = parent.join(temp_name);
    {
        let mut file = File::create(&temp).with_context(|| format!("创建 {}", temp.display()))?;
        writeln!(file, "{}", root.display()).with_context(|| format!("写入 {}", temp.display()))?;
        file.sync_all()
            .with_context(|| format!("同步 {}", temp.display()))?;
    }
    if let Err(error) = fs::rename(&temp, marker) {
        let _ = fs::remove_file(&temp);
        return Err(error).with_context(|| format!("写入 {}", marker.display()));
    }
    if let Ok(parent_dir) = File::open(parent) {
        let _ = parent_dir.sync_all();
    }
    Ok(())
}

fn finish_committed_transaction(
    marker: &Path,
    root: &Path,
    cleanup: impl FnOnce(&Path) -> Result<()>,
) {
    match cleanup(root) {
        Ok(()) => {
            if let Err(error) = remove_file_if_present(marker) {
                warn!(
                    "failed to remove TEE switch cleanup marker {}: {error:#}",
                    marker.display()
                );
            }
        }
        Err(error) => {
            warn!(
                "TEE switch transaction {} committed; cleanup deferred: {error:#}",
                root.display()
            );
        }
    }
}

pub fn recover_transactions(parent: &Path) -> Result<()> {
    let entries = match fs::read_dir(parent) {
        Ok(entries) => entries,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(()),
        Err(error) => return Err(error).with_context(|| format!("读取 {}", parent.display())),
    };
    let mut paths = Vec::new();
    for entry in entries {
        let entry = entry.with_context(|| format!("读取 {}", parent.display()))?;
        paths.push(entry.path());
    }

    for marker in paths.iter().filter(|path| {
        path.file_name()
            .and_then(|name| name.to_str())
            .is_some_and(|name| {
                name.starts_with(".tee-switch-cleanup-") && name.ends_with(".pending")
            })
    }) {
        let target =
            fs::read_to_string(marker).with_context(|| format!("读取 {}", marker.display()))?;
        let target = PathBuf::from(target.trim());
        ensure!(
            target.parent() == Some(parent)
                && target
                    .file_name()
                    .and_then(|name| name.to_str())
                    .is_some_and(|name| name.starts_with(".tee-switch-txn-")),
            "invalid cleanup target in {}",
            marker.display()
        );
        remove_dir_if_present(&target)?;
        remove_file_if_present(marker)?;
    }

    for root in paths.iter().filter(|path| {
        path.file_name()
            .and_then(|name| name.to_str())
            .is_some_and(|name| name.starts_with(".tee-switch-txn-"))
    }) {
        recover_incomplete(root)?;
    }
    Ok(())
}

fn recover_incomplete(root: &Path) -> Result<()> {
    let manifest = root.join("manifest");
    let contents = match fs::read_to_string(&manifest) {
        Ok(contents) => contents,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
            return remove_dir_if_present(root);
        }
        Err(error) => return Err(error).with_context(|| format!("读取 {}", manifest.display())),
    };
    let mut records = Vec::new();
    for line in contents.lines() {
        let Some((original, index)) = line.split_once('\t') else {
            bail!("invalid tee switch manifest line: {line:?}");
        };
        ensure!(
            !index.is_empty() && index.bytes().all(|byte| byte.is_ascii_digit()),
            "invalid staged item index: {index:?}"
        );
        let original = PathBuf::from(original);
        ensure_manifest_path(&original)?;
        records.push((original, root.join(format!("item-{index}"))));
    }
    for (original, staged) in records.into_iter().rev() {
        if !lexists(&staged) {
            continue;
        }
        if lexists(&original) {
            warn!(
                "cannot recover {}: destination already exists; keeping current state",
                original.display()
            );
            continue;
        }
        if let Some(parent) = original.parent() {
            fs::create_dir_all(parent).with_context(|| format!("创建 {}", parent.display()))?;
        }
        fs::rename(&staged, &original)
            .with_context(|| format!("恢复 {} -> {}", staged.display(), original.display()))?;
    }
    remove_dir_if_present(root)
}

fn ensure_manifest_path(path: &Path) -> Result<()> {
    ensure!(
        path.is_absolute(),
        "tee switch manifest path is not absolute: {}",
        path.display()
    );
    ensure!(
        path.components().all(|component| matches!(
            component,
            Component::Prefix(_) | Component::RootDir | Component::Normal(_)
        )),
        "tee switch manifest path is not normalized: {}",
        path.display()
    );
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn snapshot_restores_existing_and_absent_files() {
        let temp = tempfile::tempdir().expect("tempdir");
        let existing = temp.path().join("disable");
        let absent = temp.path().join("marker");
        fs::write(&existing, b"old\n").expect("write existing");

        let existing_snapshot = FileSnapshot::capture(&existing).expect("snapshot existing");
        let absent_snapshot = FileSnapshot::capture(&absent).expect("snapshot absent");
        fs::write(&existing, b"new\n").expect("overwrite existing");
        fs::write(&absent, b"created\n").expect("create absent");

        existing_snapshot.restore().expect("restore existing");
        absent_snapshot.restore().expect("restore absent");
        assert_eq!(fs::read(&existing).expect("read existing"), b"old\n");
        assert!(!absent.exists());
    }

    #[test]
    fn rollback_restores_files_and_directories() {
        let temp = tempfile::tempdir().expect("tempdir");
        let parent = temp.path().join("ksu");
        let file = parent.join("state");
        let tree = parent.join("engine");
        fs::create_dir_all(&tree).expect("tree");
        fs::write(&file, b"state\n").expect("state");
        fs::write(tree.join("payload"), b"payload\n").expect("payload");

        let mut txn = TeeTransaction::new(&parent).expect("txn");
        assert!(txn.stage(&file).expect("stage file"));
        assert!(txn.stage(&tree).expect("stage tree"));
        assert!(!file.exists());
        assert!(!tree.exists());

        txn.rollback().expect("rollback");
        assert_eq!(fs::read(&file).expect("restored state"), b"state\n");
        assert_eq!(
            fs::read(tree.join("payload")).expect("restored payload"),
            b"payload\n"
        );
    }

    #[test]
    fn commit_discards_staged_payload() {
        let temp = tempfile::tempdir().expect("tempdir");
        let parent = temp.path().join("ksu");
        let file = parent.join("state");
        fs::create_dir_all(&parent).expect("parent");
        fs::write(&file, b"state\n").expect("state");

        let mut txn = TeeTransaction::new(&parent).expect("txn");
        assert!(txn.stage(&file).expect("stage"));
        txn.commit().expect("commit");
        assert!(!file.exists());
        let leftovers: Vec<_> = fs::read_dir(&parent)
            .expect("read dir")
            .flatten()
            .map(|entry| entry.file_name())
            .collect();
        assert!(leftovers.is_empty(), "{leftovers:?}");
    }

    #[test]
    fn recovery_restores_incomplete_transaction() {
        let temp = tempfile::tempdir().expect("tempdir");
        let parent = temp.path().join("ksu");
        let root = parent.join(".tee-switch-txn-test");
        let original = parent.join("restored");
        fs::create_dir_all(&root).expect("root");
        fs::write(&original, b"old\n").expect("original");
        fs::write(root.join("item-0"), b"old\n").expect("staged");
        fs::remove_file(&original).expect("move");
        fs::write(
            root.join("manifest"),
            format!("{}\t0\n", original.display()),
        )
        .expect("manifest");

        recover_transactions(&parent).expect("recover");
        assert_eq!(fs::read(&original).expect("restored"), b"old\n");
        assert!(!root.exists());
    }

    #[test]
    fn recovery_honors_committed_cleanup_marker() {
        let temp = tempfile::tempdir().expect("tempdir");
        let parent = temp.path().join("ksu");
        let root = parent.join(".tee-switch-txn-test");
        let marker = parent.join(".tee-switch-cleanup-test.pending");
        fs::create_dir_all(&root).expect("root");
        fs::write(root.join("item-0"), b"stale\n").expect("staged");
        fs::write(&marker, format!("{}\n", root.display())).expect("marker");

        recover_transactions(&parent).expect("recover");
        assert!(!root.exists());
        assert!(!marker.exists());
    }

    #[test]
    fn stage_error_exposes_stage_name() {
        let error: anyhow::Error =
            TeeSwitchFailure::new(TeeSwitchStage::Keystore, anyhow!("restart failed")).into();
        assert_eq!(stage_of(&error), Some(TeeSwitchStage::Keystore));
    }

    #[test]
    fn commit_marker_failure_rolls_back_staged_files() {
        let temp = tempfile::tempdir().expect("tempdir");
        let parent = temp.path().join("ksu");
        let file = parent.join("state");
        fs::create_dir_all(&parent).expect("parent");
        fs::write(&file, b"state\n").expect("state");

        let mut txn = TeeTransaction::new(&parent).expect("txn");
        assert!(txn.stage(&file).expect("stage"));
        let marker = txn.marker.clone();
        let root = txn.root.clone();
        fs::create_dir(&marker).expect("block marker");

        let error = txn.commit().expect_err("commit must fail");
        assert!(error.to_string().contains("提交标记"), "{error:#}");
        assert_eq!(fs::read(&file).expect("restored"), b"state\n");
        assert!(!root.exists());
        fs::remove_dir(&marker).expect("cleanup marker dir");
    }

    #[test]
    fn stage_rename_failure_drops_uncommitted_manifest_record() {
        let temp = tempfile::tempdir().expect("tempdir");
        let parent = temp.path().join("ksu");
        let file = parent.join("state");
        fs::create_dir_all(&parent).expect("parent");
        fs::write(&file, b"state\n").expect("state");

        let mut txn = TeeTransaction::new(&parent).expect("txn");
        fs::create_dir(txn.root.join("item-0")).expect("blocker");
        assert!(txn.stage(&file).is_err());
        assert_eq!(fs::read_to_string(&txn.manifest).expect("manifest"), "");
        assert_eq!(txn.next_index, 0);
        assert!(file.exists());
        txn.rollback().expect("rollback");
    }

    #[test]
    fn committed_cleanup_failure_is_deferred_without_failing() {
        let temp = tempfile::tempdir().expect("tempdir");
        let parent = temp.path().join("ksu");
        let root = parent.join(".tee-switch-txn-test");
        let marker = parent.join(".tee-switch-cleanup-test.pending");
        fs::create_dir_all(&root).expect("root");
        fs::write(root.join("item-0"), b"stale\n").expect("staged");
        fs::write(&marker, format!("{}\n", root.display())).expect("marker");

        finish_committed_transaction(&marker, &root, |_| Err(anyhow!("busy")));
        assert!(root.exists());
        assert!(marker.exists());

        recover_transactions(&parent).expect("recover");
        assert!(!root.exists());
        assert!(!marker.exists());
    }

    #[test]
    fn recovery_keeps_current_path_when_destination_exists() {
        let temp = tempfile::tempdir().expect("tempdir");
        let parent = temp.path().join("ksu");
        let root = parent.join(".tee-switch-txn-test");
        let original = parent.join("live");
        fs::create_dir_all(&root).expect("root");
        fs::write(root.join("item-0"), b"staged\n").expect("staged");
        fs::write(&original, b"new\n").expect("live");
        fs::write(
            root.join("manifest"),
            format!("{}\t0\n", original.display()),
        )
        .expect("manifest");

        recover_transactions(&parent).expect("recover");
        assert_eq!(fs::read(&original).expect("live"), b"new\n");
        assert!(!root.exists());
    }

    #[test]
    fn recovery_rejects_parent_traversal_in_manifest() {
        let temp = tempfile::tempdir().expect("tempdir");
        let parent = temp.path().join("ksu");
        let root = parent.join(".tee-switch-txn-test");
        fs::create_dir_all(&root).expect("root");
        fs::write(root.join("item-0"), b"staged\n").expect("staged");
        fs::write(root.join("manifest"), "../escape\t0\n").expect("manifest");

        assert!(recover_transactions(&parent).is_err());
        assert!(root.exists());
    }
}
