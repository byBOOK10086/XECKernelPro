use anyhow::{Context, Result, anyhow, bail};
use log::{info, warn};
use std::{
    fs,
    path::{Path, PathBuf},
    time::{SystemTime, UNIX_EPOCH},
};

use crate::tee_txn;

const EXTERNAL_ENGINE_DIRS: [&str; 4] = [
    "tricky_store",
    ".tricky_store",
    "oh_my_keymint",
    "ohmykeymint",
];
const OWN_COPY_MARKERS: [&str; 2] = ["系统密钥组件", "密钥证明链的本机组件"];
const TRICKY_STORE_IDS: [&str; 2] = ["tricky_store", ".tricky_store"];
const LEGACY_CONFIG_FILES: [&str; 3] = ["keybox.xml", "target.txt", "security_patch.txt"];
const DISABLE_MARKER: &str = "disable";
const DISABLE_BODY: &[u8] = b"built-in TEE engine has priority\n";
pub const SUPPRESSED_MARKER: &str = ".xudc_suppressed_by_builtin";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ExternalEngineKind {
    Marker,
    MovedBackup,
}

impl ExternalEngineKind {
    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Marker => "marker",
            Self::MovedBackup => "moved_backup",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SuppressedExternalEngine {
    pub id: String,
    pub kind: ExternalEngineKind,
    pub module_dir: PathBuf,
    pub disable_path: Option<PathBuf>,
    pub marker_path: Option<PathBuf>,
    pub backup_path: Option<PathBuf>,
    pub restorable: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RestoreStatus {
    Restored,
    Conflict,
    Failed,
}

impl RestoreStatus {
    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Restored => "restored",
            Self::Conflict => "conflict",
            Self::Failed => "failed",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RestoreOutcome {
    pub id: String,
    pub kind: ExternalEngineKind,
    pub status: RestoreStatus,
    pub reason: &'static str,
    pub detail: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct RestoreReport {
    pub outcomes: Vec<RestoreOutcome>,
}

impl RestoreReport {
    #[cfg(test)]
    pub fn is_complete_success(&self) -> bool {
        self.outcomes
            .iter()
            .all(|outcome| outcome.status == RestoreStatus::Restored)
    }

    pub fn failed_count(&self) -> usize {
        self.outcomes
            .iter()
            .filter(|outcome| outcome.status != RestoreStatus::Restored)
            .count()
    }
}

#[derive(Debug, Default)]
pub struct ExternalEngineUndo {
    files: Vec<tee_txn::FileSnapshot>,
    moved: Vec<(PathBuf, PathBuf)>,
}

impl ExternalEngineUndo {
    pub fn rollback(&self) -> Result<()> {
        let mut errors = Vec::new();
        for (original, backup) in self.moved.iter().rev() {
            if let Err(error) = restore_moved(original, backup) {
                errors.push(format!("{error:#}"));
            }
        }
        for snapshot in self.files.iter().rev() {
            if let Err(error) = snapshot.restore() {
                errors.push(format!("{error:#}"));
            }
        }
        if errors.is_empty() {
            Ok(())
        } else {
            Err(anyhow!("{}", errors.join("; ")))
        }
    }
}

pub fn yield_external_engines_with_undo(
    modules_dir: &Path,
    backup_dir: &Path,
    legacy_runtime_dir: &Path,
    tee_enabled: bool,
) -> Result<(Vec<String>, ExternalEngineUndo)> {
    yield_external_engines_with_writer(
        modules_dir,
        backup_dir,
        legacy_runtime_dir,
        tee_enabled,
        |path, bytes| fs::write(path, bytes),
    )
}

fn yield_external_engines_with_writer<W>(
    modules_dir: &Path,
    backup_dir: &Path,
    legacy_runtime_dir: &Path,
    tee_enabled: bool,
    mut write: W,
) -> Result<(Vec<String>, ExternalEngineUndo)>
where
    W: FnMut(&Path, &[u8]) -> std::io::Result<()>,
{
    let mut handled = Vec::new();
    let mut undo = ExternalEngineUndo::default();
    let outcome = yield_external_engines_into(
        modules_dir,
        backup_dir,
        legacy_runtime_dir,
        tee_enabled,
        &mut handled,
        &mut undo,
        &mut write,
    );
    match outcome {
        Ok(()) => Ok((handled, undo)),
        Err(error) => match undo.rollback() {
            Ok(()) => Err(error),
            Err(rollback_error) => {
                Err(error.context(format!("回滚外部引擎压制失败: {rollback_error:#}")))
            }
        },
    }
}

fn yield_external_engines_into<W>(
    modules_dir: &Path,
    backup_dir: &Path,
    legacy_runtime_dir: &Path,
    tee_enabled: bool,
    handled: &mut Vec<String>,
    undo: &mut ExternalEngineUndo,
    write: &mut W,
) -> Result<()>
where
    W: FnMut(&Path, &[u8]) -> std::io::Result<()>,
{
    for id in EXTERNAL_ENGINE_DIRS {
        let dir = modules_dir.join(id);
        if !dir.is_dir() || module_prop_text(&dir).is_none() {
            continue;
        }
        if is_own_engine_copy(&dir) && tee_enabled {
            preserve_legacy_config(id, &dir, legacy_runtime_dir, undo)?;
            let backup = next_backup_path(backup_dir, id);
            if let Some(parent) = backup.parent() {
                fs::create_dir_all(parent).with_context(|| format!("创建 {}", parent.display()))?;
            }
            fs::rename(&dir, &backup)
                .with_context(|| format!("移动 {} -> {}", dir.display(), backup.display()))?;
            undo.moved.push((dir.clone(), backup.clone()));
            info!(
                "our own engine copy at {} yields to the built-in one (moved to {})",
                dir.display(),
                backup.display()
            );
            handled.push(dir.display().to_string());
            continue;
        }

        let disable = dir.join(DISABLE_MARKER);
        let marker = dir.join(SUPPRESSED_MARKER);
        if marker.is_file() {
            if !disable.is_file() {
                undo.files.push(
                    tee_txn::FileSnapshot::capture(&disable)
                        .with_context(|| format!("记录 {}", disable.display()))?,
                );
                write(&disable, DISABLE_BODY)
                    .with_context(|| format!("写入 {}", disable.display()))?;
                info!(
                    "external engine module {} remains suppressed: restored disable marker",
                    dir.display()
                );
                handled.push(dir.display().to_string());
            }
            continue;
        }
        if disable.exists() {
            continue;
        }
        undo.files.push(
            tee_txn::FileSnapshot::capture(&disable)
                .with_context(|| format!("记录 {}", disable.display()))?,
        );
        undo.files.push(
            tee_txn::FileSnapshot::capture(&marker)
                .with_context(|| format!("记录 {}", marker.display()))?,
        );
        write(&disable, DISABLE_BODY).with_context(|| format!("写入 {}", disable.display()))?;
        write(&marker, b"1\n").with_context(|| format!("写入 {}", marker.display()))?;
        info!(
            "external engine module {} suppressed: the built-in engine has priority",
            dir.display()
        );
        handled.push(dir.display().to_string());
    }
    Ok(())
}

fn preserve_legacy_config(
    module_id: &str,
    legacy: &Path,
    runtime: &Path,
    undo: &mut ExternalEngineUndo,
) -> Result<()> {
    if !TRICKY_STORE_IDS.contains(&module_id) {
        return Ok(());
    }
    for name in LEGACY_CONFIG_FILES {
        let source = legacy.join(name);
        let target = runtime.join(name);
        if !source.is_file() || target.exists() {
            continue;
        }
        undo.files.push(
            tee_txn::FileSnapshot::capture(&target)
                .with_context(|| format!("记录 {}", target.display()))?,
        );
        fs::create_dir_all(runtime).with_context(|| format!("创建 {}", runtime.display()))?;
        fs::copy(&source, &target)
            .with_context(|| format!("保留旧配置 {} -> {}", source.display(), target.display()))?;
    }
    Ok(())
}

fn restore_moved(original: &Path, backup: &Path) -> Result<()> {
    match fs::symlink_metadata(backup) {
        Ok(_) => {}
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
            bail!("回滚外部引擎副本失败: 备份 {} 已不存在", backup.display());
        }
        Err(error) => return Err(error).with_context(|| format!("读取 {}", backup.display())),
    }
    if fs::symlink_metadata(original).is_ok() {
        bail!("无法恢复 {}: 目标已存在", original.display());
    }
    if let Some(parent) = original.parent() {
        fs::create_dir_all(parent).with_context(|| format!("创建 {}", parent.display()))?;
    }
    fs::rename(backup, original)
        .with_context(|| format!("恢复 {} -> {}", backup.display(), original.display()))
}

fn next_backup_path(backup_dir: &Path, id: &str) -> PathBuf {
    let stamp = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |elapsed| elapsed.as_secs());
    let candidate = backup_dir.join(format!("{id}-{stamp}"));
    if !candidate.exists() {
        return candidate;
    }
    let mut suffix = 1_u64;
    loop {
        let candidate = backup_dir.join(format!("{id}-{stamp}-{suffix}"));
        if !candidate.exists() {
            return candidate;
        }
        suffix += 1;
    }
}

fn module_prop_text(dir: &Path) -> Option<String> {
    match fs::read_to_string(dir.join("module.prop")) {
        Ok(text) => Some(text),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => None,
        Err(error) => {
            warn!("cannot read {}/module.prop: {error:#}", dir.display());
            None
        }
    }
}

fn is_own_engine_copy(dir: &Path) -> bool {
    module_prop_text(dir)
        .is_some_and(|text| OWN_COPY_MARKERS.iter().any(|marker| text.contains(marker)))
}

/// Enumerate external engine modules currently suppressed by the built-in engine.
///
/// Marker-suppressed modules keep `disable` plus [`SUPPRESSED_MARKER`]. Copies of
/// our own engine are moved below `backup_dir` as `<id>-<digits>`; those remain
/// visible here even when the original path is occupied so restore can report a
/// conflict instead of overwriting a newly installed module.
pub fn list_suppressed_external_engines(
    modules_dir: &Path,
    backup_dir: &Path,
) -> Result<Vec<SuppressedExternalEngine>> {
    let mut records = Vec::new();
    for id in EXTERNAL_ENGINE_DIRS {
        let dir = modules_dir.join(id);
        let dir_exists = match fs::symlink_metadata(&dir) {
            Ok(_) => true,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => false,
            Err(error) => {
                return Err(error).with_context(|| format!("读取 {}", dir.display()));
            }
        };
        if dir_exists && dir.is_dir() && module_prop_text(&dir).is_some() {
            let marker = dir.join(SUPPRESSED_MARKER);
            if is_regular_file(&marker)? {
                records.push(SuppressedExternalEngine {
                    id: id.to_string(),
                    kind: ExternalEngineKind::Marker,
                    module_dir: dir.clone(),
                    disable_path: Some(dir.join(DISABLE_MARKER)),
                    marker_path: Some(marker),
                    backup_path: None,
                    restorable: true,
                });
            }
        }
        if let Some(backup) = latest_backup(backup_dir, id)? {
            records.push(SuppressedExternalEngine {
                id: id.to_string(),
                kind: ExternalEngineKind::MovedBackup,
                module_dir: dir,
                disable_path: None,
                marker_path: None,
                backup_path: Some(backup),
                restorable: !dir_exists,
            });
        }
    }
    Ok(records)
}

/// Safely undo one pass of external-engine suppression.
///
/// Marker suppression removes our marker and removes `disable` only when its
/// bytes still match the body written by the built-in engine. Custom user
/// `disable` files are preserved. Moved copies are restored only when the
/// original module path is absent. Every item reports its own outcome, and a
/// marker restore rolls its file snapshots back if either removal fails.
pub fn restore_suppressed_external_engines(
    modules_dir: &Path,
    backup_dir: &Path,
) -> Result<RestoreReport> {
    restore_suppressed_external_engines_with(modules_dir, backup_dir, &mut |path| {
        fs::remove_file(path)
    })
}

fn restore_suppressed_external_engines_with(
    modules_dir: &Path,
    backup_dir: &Path,
    remove_file: &mut dyn FnMut(&Path) -> std::io::Result<()>,
) -> Result<RestoreReport> {
    let records = list_suppressed_external_engines(modules_dir, backup_dir)?;
    let mut outcomes = Vec::with_capacity(records.len());
    for record in records {
        let outcome = match record.kind {
            ExternalEngineKind::Marker => restore_marker_record(&record, remove_file),
            ExternalEngineKind::MovedBackup => restore_moved_record(&record),
        };
        outcomes.push(outcome);
    }
    Ok(RestoreReport { outcomes })
}

enum DisableState {
    Absent,
    Ours,
    Custom,
}

fn restore_marker_record(
    record: &SuppressedExternalEngine,
    remove_file: &mut dyn FnMut(&Path) -> std::io::Result<()>,
) -> RestoreOutcome {
    let (Some(marker), Some(disable)) = (
        record.marker_path.as_deref(),
        record.disable_path.as_deref(),
    ) else {
        return restore_failure(record, "incomplete_record", None);
    };
    if !record.module_dir.is_dir() || module_prop_text(&record.module_dir).is_none() {
        return restore_conflict(record, "module_missing", None);
    }
    match fs::symlink_metadata(marker) {
        Ok(metadata) if metadata.is_file() => {}
        Ok(_) => return restore_conflict(record, "marker_missing", None),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
            return restore_conflict(record, "marker_missing", None);
        }
        Err(error) => {
            return restore_failure(
                record,
                "io_error",
                Some(format!("读取 {}: {error:#}", marker.display())),
            );
        }
    }
    let disable_state = match fs::symlink_metadata(disable) {
        Ok(metadata) if metadata.is_file() => match fs::read(disable) {
            Ok(bytes) if bytes == DISABLE_BODY => DisableState::Ours,
            Ok(_) => DisableState::Custom,
            Err(error) => {
                return restore_failure(
                    record,
                    "io_error",
                    Some(format!("读取 {}: {error:#}", disable.display())),
                );
            }
        },
        Ok(_) => DisableState::Custom,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => DisableState::Absent,
        Err(error) => {
            return restore_failure(
                record,
                "io_error",
                Some(format!("读取 {}: {error:#}", disable.display())),
            );
        }
    };
    let marker_snapshot = match tee_txn::FileSnapshot::capture(marker) {
        Ok(snapshot) => snapshot,
        Err(error) => {
            return restore_failure(record, "io_error", Some(format!("{error:#}")));
        }
    };
    let disable_snapshot = match disable_state {
        DisableState::Ours => match tee_txn::FileSnapshot::capture(disable) {
            Ok(snapshot) => Some(snapshot),
            Err(error) => {
                return restore_failure(record, "io_error", Some(format!("{error:#}")));
            }
        },
        DisableState::Absent | DisableState::Custom => None,
    };

    let apply = (|| -> Result<()> {
        remove_file_with(remove_file, marker)?;
        if disable_snapshot.is_some() {
            remove_file_with(remove_file, disable)?;
        }
        Ok(())
    })();
    if let Err(error) = apply {
        let mut rollback_errors = Vec::new();
        if let Some(snapshot) = disable_snapshot.as_ref()
            && let Err(rollback_error) = snapshot.restore()
        {
            rollback_errors.push(format!("{rollback_error:#}"));
        }
        if let Err(rollback_error) = marker_snapshot.restore() {
            rollback_errors.push(format!("{rollback_error:#}"));
        }
        let detail = if rollback_errors.is_empty() {
            format!("{error:#}")
        } else {
            format!("{error:#}; rollback: {}", rollback_errors.join("; "))
        };
        return restore_failure(record, "io_error", Some(detail));
    }
    let reason = match disable_state {
        DisableState::Ours => "marker_removed_disable_removed",
        DisableState::Custom => "marker_removed_disable_kept",
        DisableState::Absent => "marker_removed_no_disable",
    };
    RestoreOutcome {
        id: record.id.clone(),
        kind: record.kind,
        status: RestoreStatus::Restored,
        reason,
        detail: None,
    }
}

fn restore_moved_record(record: &SuppressedExternalEngine) -> RestoreOutcome {
    let Some(backup) = record.backup_path.as_deref() else {
        return restore_failure(record, "incomplete_record", None);
    };
    match fs::symlink_metadata(&record.module_dir) {
        Ok(_) => return restore_conflict(record, "target_exists", None),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
        Err(error) => {
            return restore_failure(
                record,
                "io_error",
                Some(format!("读取 {}: {error:#}", record.module_dir.display())),
            );
        }
    }
    match fs::symlink_metadata(backup) {
        Ok(metadata) if metadata.is_dir() => {}
        Ok(_) => return restore_conflict(record, "backup_missing", None),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
            return restore_conflict(record, "backup_missing", None);
        }
        Err(error) => {
            return restore_failure(
                record,
                "io_error",
                Some(format!("读取 {}: {error:#}", backup.display())),
            );
        }
    }
    if let Some(parent) = record.module_dir.parent()
        && let Err(error) = fs::create_dir_all(parent)
    {
        return restore_failure(
            record,
            "io_error",
            Some(format!("创建 {}: {error:#}", parent.display())),
        );
    }
    match fs::rename(backup, &record.module_dir) {
        Ok(()) => RestoreOutcome {
            id: record.id.clone(),
            kind: record.kind,
            status: RestoreStatus::Restored,
            reason: "moved_back",
            detail: None,
        },
        Err(error) => restore_failure(
            record,
            "io_error",
            Some(format!(
                "恢复 {} -> {}: {error:#}",
                backup.display(),
                record.module_dir.display()
            )),
        ),
    }
}

fn restore_conflict(
    record: &SuppressedExternalEngine,
    reason: &'static str,
    detail: Option<String>,
) -> RestoreOutcome {
    RestoreOutcome {
        id: record.id.clone(),
        kind: record.kind,
        status: RestoreStatus::Conflict,
        reason,
        detail,
    }
}

fn restore_failure(
    record: &SuppressedExternalEngine,
    reason: &'static str,
    detail: Option<String>,
) -> RestoreOutcome {
    RestoreOutcome {
        id: record.id.clone(),
        kind: record.kind,
        status: RestoreStatus::Failed,
        reason,
        detail,
    }
}

fn remove_file_with(
    remove_file: &mut dyn FnMut(&Path) -> std::io::Result<()>,
    path: &Path,
) -> Result<()> {
    match remove_file(path) {
        Ok(()) => Ok(()),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(error) => Err(error).with_context(|| format!("删除 {}", path.display())),
    }
}

fn is_regular_file(path: &Path) -> Result<bool> {
    match fs::symlink_metadata(path) {
        Ok(metadata) => Ok(metadata.is_file()),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(false),
        Err(error) => Err(error).with_context(|| format!("读取 {}", path.display())),
    }
}

fn latest_backup(backup_dir: &Path, id: &str) -> Result<Option<PathBuf>> {
    let entries = match fs::read_dir(backup_dir) {
        Ok(entries) => entries,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(None),
        Err(error) => {
            return Err(error).with_context(|| format!("读取 {}", backup_dir.display()));
        }
    };
    let mut candidates = Vec::new();
    for entry in entries {
        let entry = entry.with_context(|| format!("读取 {}", backup_dir.display()))?;
        let Some(name) = entry.file_name().to_str().map(str::to_string) else {
            continue;
        };
        if !is_backup_name(id, &name) {
            continue;
        }
        let path = entry.path();
        let metadata = match fs::symlink_metadata(&path) {
            Ok(metadata) => metadata,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => continue,
            Err(error) => {
                return Err(error).with_context(|| format!("读取 {}", path.display()));
            }
        };
        if !metadata.is_dir() {
            continue;
        }
        let modified = metadata.modified().unwrap_or(UNIX_EPOCH);
        candidates.push((modified, name, path));
    }
    candidates.sort_by(|left, right| left.0.cmp(&right.0).then_with(|| left.1.cmp(&right.1)));
    Ok(candidates.pop().map(|(_, _, path)| path))
}

fn is_backup_name(id: &str, name: &str) -> bool {
    let Some(rest) = name
        .strip_prefix(id)
        .and_then(|rest| rest.strip_prefix('-'))
    else {
        return false;
    };
    !rest.is_empty()
        && rest
            .split('-')
            .all(|part| !part.is_empty() && part.bytes().all(|byte| byte.is_ascii_digit()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io;

    fn module(root: &Path, id: &str, prop: &str) -> PathBuf {
        let dir = root.join(id);
        fs::create_dir_all(&dir).expect("module dir");
        fs::write(dir.join("module.prop"), prop).expect("module.prop");
        dir
    }

    fn roots(temp: &tempfile::TempDir) -> (PathBuf, PathBuf, PathBuf) {
        (
            temp.path().join("modules"),
            temp.path().join("backup"),
            temp.path().join("runtime"),
        )
    }

    #[test]
    fn restores_disable_when_marker_already_present() {
        let temp = tempfile::tempdir().expect("tempdir");
        let (modules, backup, runtime) = roots(&temp);
        let dir = module(
            &modules,
            "tricky_store",
            "id=tricky_store\nname=third-party\n",
        );
        let marker = dir.join(SUPPRESSED_MARKER);
        fs::write(&marker, b"1\n").expect("marker");

        let (handled, undo) =
            yield_external_engines_with_undo(&modules, &backup, &runtime, true).expect("yield");
        assert_eq!(handled.len(), 1);
        assert!(dir.join(DISABLE_MARKER).is_file());
        assert_eq!(fs::read(&marker).expect("marker"), b"1\n");

        undo.rollback().expect("rollback");
        assert!(!dir.join(DISABLE_MARKER).exists());
        assert_eq!(fs::read(&marker).expect("marker"), b"1\n");
    }

    #[test]
    fn rollback_removes_newly_created_disable_and_marker() {
        let temp = tempfile::tempdir().expect("tempdir");
        let (modules, backup, runtime) = roots(&temp);
        let dir = module(
            &modules,
            "oh_my_keymint",
            "id=oh_my_keymint\nname=third-party\n",
        );

        let (handled, undo) =
            yield_external_engines_with_undo(&modules, &backup, &runtime, true).expect("yield");
        assert_eq!(handled.len(), 1);
        assert!(dir.join(DISABLE_MARKER).is_file());
        assert!(dir.join(SUPPRESSED_MARKER).is_file());

        undo.rollback().expect("rollback");
        assert!(!dir.join(DISABLE_MARKER).exists());
        assert!(!dir.join(SUPPRESSED_MARKER).exists());
    }

    #[test]
    fn marker_write_failure_rolls_back_disable() {
        let temp = tempfile::tempdir().expect("tempdir");
        let (modules, backup, runtime) = roots(&temp);
        let dir = module(
            &modules,
            "tricky_store",
            "id=tricky_store\nname=third-party\n",
        );

        let result =
            yield_external_engines_with_writer(&modules, &backup, &runtime, true, |path, bytes| {
                if path.file_name().and_then(|name| name.to_str()) == Some(SUPPRESSED_MARKER) {
                    return Err(io::Error::new(
                        io::ErrorKind::PermissionDenied,
                        "marker blocked",
                    ));
                }
                fs::write(path, bytes)
            });

        assert!(result.is_err());
        assert!(!dir.join(DISABLE_MARKER).exists());
        assert!(!dir.join(SUPPRESSED_MARKER).exists());
    }

    #[test]
    fn later_module_failure_restores_earlier_module() {
        let temp = tempfile::tempdir().expect("tempdir");
        let (modules, backup, runtime) = roots(&temp);
        let first = module(
            &modules,
            "tricky_store",
            "id=tricky_store\nname=third-party\n",
        );
        let second = module(
            &modules,
            "oh_my_keymint",
            "id=oh_my_keymint\nname=third-party\n",
        );

        let result =
            yield_external_engines_with_writer(&modules, &backup, &runtime, true, |path, bytes| {
                if path.parent() == Some(second.as_path())
                    && path.file_name().and_then(|name| name.to_str()) == Some(SUPPRESSED_MARKER)
                {
                    return Err(io::Error::new(
                        io::ErrorKind::PermissionDenied,
                        "marker blocked",
                    ));
                }
                fs::write(path, bytes)
            });

        assert!(result.is_err());
        assert!(!first.join(DISABLE_MARKER).exists());
        assert!(!first.join(SUPPRESSED_MARKER).exists());
        assert!(!second.join(DISABLE_MARKER).exists());
        assert!(!second.join(SUPPRESSED_MARKER).exists());
    }

    #[test]
    fn own_copy_move_and_preserved_config_are_reversible() {
        let temp = tempfile::tempdir().expect("tempdir");
        let (modules, backup, runtime) = roots(&temp);
        let dir = module(
            &modules,
            "tricky_store",
            "id=tricky_store\nname=系统密钥组件\n",
        );
        fs::write(dir.join("keybox.xml"), b"<keybox/>").expect("legacy config");

        let (handled, undo) =
            yield_external_engines_with_undo(&modules, &backup, &runtime, true).expect("yield");
        assert_eq!(handled.len(), 1);
        assert!(!dir.exists());
        let backups: Vec<_> = fs::read_dir(&backup)
            .expect("backup dir")
            .flatten()
            .map(|entry| entry.path())
            .collect();
        assert_eq!(backups.len(), 1);
        assert_eq!(
            fs::read(runtime.join("keybox.xml")).expect("runtime config"),
            b"<keybox/>"
        );

        undo.rollback().expect("rollback");
        assert!(dir.is_dir());
        assert_eq!(
            fs::read(dir.join("keybox.xml")).expect("restored config"),
            b"<keybox/>"
        );
        assert!(!backups[0].exists());
        assert!(!runtime.join("keybox.xml").exists());
    }

    #[test]
    fn lists_marker_and_moved_backup_suppressions() {
        let temp = tempfile::tempdir().expect("tempdir");
        let (modules, backup, runtime) = roots(&temp);
        module(
            &modules,
            "tricky_store",
            "id=tricky_store\nname=third-party\n",
        );
        module(
            &modules,
            "oh_my_keymint",
            "id=oh_my_keymint\nname=系统密钥组件\n",
        );

        yield_external_engines_with_undo(&modules, &backup, &runtime, true).expect("yield");
        let records = list_suppressed_external_engines(&modules, &backup).expect("list");
        assert_eq!(records.len(), 2);
        let marker = records
            .iter()
            .find(|record| record.id == "tricky_store")
            .expect("marker record");
        assert_eq!(marker.kind, ExternalEngineKind::Marker);
        assert!(marker.restorable);
        assert!(marker.marker_path.as_deref().is_some_and(Path::is_file));
        let moved = records
            .iter()
            .find(|record| record.id == "oh_my_keymint")
            .expect("moved record");
        assert_eq!(moved.kind, ExternalEngineKind::MovedBackup);
        assert!(moved.restorable);
        assert!(moved.backup_path.as_deref().is_some_and(Path::is_dir));
    }

    #[test]
    fn restore_marker_removes_generated_disable_and_marker() {
        let temp = tempfile::tempdir().expect("tempdir");
        let (modules, backup, runtime) = roots(&temp);
        let dir = module(
            &modules,
            "tricky_store",
            "id=tricky_store\nname=third-party\n",
        );
        yield_external_engines_with_undo(&modules, &backup, &runtime, true).expect("yield");

        let report = restore_suppressed_external_engines(&modules, &backup).expect("restore");
        assert!(report.is_complete_success(), "{report:?}");
        assert_eq!(report.outcomes.len(), 1);
        assert_eq!(report.outcomes[0].reason, "marker_removed_disable_removed");
        assert!(!dir.join(DISABLE_MARKER).exists());
        assert!(!dir.join(SUPPRESSED_MARKER).exists());
        assert!(dir.join("module.prop").is_file());
        assert_eq!(
            list_suppressed_external_engines(&modules, &backup).expect("relist"),
            Vec::new()
        );
    }

    #[test]
    fn restore_marker_preserves_user_custom_disable() {
        let temp = tempfile::tempdir().expect("tempdir");
        let (modules, backup, runtime) = roots(&temp);
        let dir = module(
            &modules,
            "tricky_store",
            "id=tricky_store\nname=third-party\n",
        );
        yield_external_engines_with_undo(&modules, &backup, &runtime, true).expect("yield");
        fs::write(dir.join(DISABLE_MARKER), b"my own reason\n").expect("custom disable");

        let report = restore_suppressed_external_engines(&modules, &backup).expect("restore");
        assert!(report.is_complete_success(), "{report:?}");
        assert_eq!(report.outcomes[0].reason, "marker_removed_disable_kept");
        assert!(!dir.join(SUPPRESSED_MARKER).exists());
        assert_eq!(
            fs::read(dir.join(DISABLE_MARKER)).expect("custom disable kept"),
            b"my own reason\n"
        );
    }

    #[test]
    fn restore_moved_backup_reinstalls_original_module() {
        let temp = tempfile::tempdir().expect("tempdir");
        let (modules, backup, runtime) = roots(&temp);
        let dir = module(
            &modules,
            "oh_my_keymint",
            "id=oh_my_keymint\nname=系统密钥组件\n",
        );
        fs::write(dir.join("payload"), b"payload\n").expect("payload");
        yield_external_engines_with_undo(&modules, &backup, &runtime, true).expect("yield");
        assert!(!dir.exists());

        let report = restore_suppressed_external_engines(&modules, &backup).expect("restore");
        assert!(report.is_complete_success(), "{report:?}");
        assert_eq!(report.outcomes[0].reason, "moved_back");
        assert_eq!(
            fs::read(dir.join("payload")).expect("restored payload"),
            b"payload\n"
        );
        assert_eq!(
            list_suppressed_external_engines(&modules, &backup).expect("relist"),
            Vec::new()
        );
    }

    #[test]
    fn restore_moved_backup_refuses_to_overwrite_new_module() {
        let temp = tempfile::tempdir().expect("tempdir");
        let (modules, backup, runtime) = roots(&temp);
        module(
            &modules,
            "oh_my_keymint",
            "id=oh_my_keymint\nname=系统密钥组件\n",
        );
        yield_external_engines_with_undo(&modules, &backup, &runtime, true).expect("yield");
        let replacement = module(&modules, "oh_my_keymint", "id=oh_my_keymint\nname=new\n");
        fs::write(replacement.join("marker"), b"new module\n").expect("new marker");

        let report = restore_suppressed_external_engines(&modules, &backup).expect("restore");
        assert!(!report.is_complete_success());
        assert_eq!(report.outcomes[0].status, RestoreStatus::Conflict);
        assert_eq!(report.outcomes[0].reason, "target_exists");
        assert_eq!(
            fs::read(replacement.join("marker")).expect("new module kept"),
            b"new module\n"
        );
        let backups: Vec<_> = fs::read_dir(&backup)
            .expect("backup dir")
            .flatten()
            .collect();
        assert_eq!(backups.len(), 1);
    }

    #[test]
    fn partial_restore_failure_rolls_back_only_failed_module() {
        let temp = tempfile::tempdir().expect("tempdir");
        let (modules, backup, runtime) = roots(&temp);
        let first = module(
            &modules,
            "tricky_store",
            "id=tricky_store\nname=third-party\n",
        );
        let second = module(
            &modules,
            "oh_my_keymint",
            "id=oh_my_keymint\nname=third-party\n",
        );
        yield_external_engines_with_undo(&modules, &backup, &runtime, true).expect("yield");

        let report = restore_suppressed_external_engines_with(&modules, &backup, &mut |path| {
            if path == first.join(DISABLE_MARKER) {
                return Err(io::Error::new(io::ErrorKind::PermissionDenied, "blocked"));
            }
            fs::remove_file(path)
        })
        .expect("restore");

        assert_eq!(report.failed_count(), 1);
        let failed = report
            .outcomes
            .iter()
            .find(|outcome| outcome.id == "tricky_store")
            .expect("failed outcome");
        assert_eq!(failed.status, RestoreStatus::Failed);
        assert!(first.join(SUPPRESSED_MARKER).is_file());
        assert_eq!(
            fs::read(first.join(DISABLE_MARKER)).expect("disable kept"),
            DISABLE_BODY
        );
        let restored = report
            .outcomes
            .iter()
            .find(|outcome| outcome.id == "oh_my_keymint")
            .expect("restored outcome");
        assert_eq!(restored.status, RestoreStatus::Restored);
        assert!(!second.join(SUPPRESSED_MARKER).exists());
        assert!(!second.join(DISABLE_MARKER).exists());
    }
}
