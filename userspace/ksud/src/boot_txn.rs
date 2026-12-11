//! Fail-closed transaction tracking for direct Android boot image flashing.
//!
//! This covers the part of a boot failure that userspace can observe: the
//! kernel and init must reach `ksud` with `/data` mounted. A bootloader or
//! pre-init failure still requires fastboot/recovery rescue.

use anyhow::{Context, Result, bail, ensure};
use log::{info, warn};
use std::collections::BTreeMap;
use std::fs::{File, OpenOptions};
use std::io::{ErrorKind, Read, Write};
use std::path::{Path, PathBuf};

use crate::{boot_patch, defs};

// 纯决策层（相位迁移、是否回滚）与文件格式/落盘分开，见文件头说明。
// 同一份文本也被 `_scratch/next-31455/boottest` 的 host harness include，
// 单测因此不需要 Android 目标就能跑。
include!("boot_txn_decide.rs");

const STATE_VERSION: &str = "3";
/// Older state files stay readable and are rewritten as the current version:
/// v1 has no `rollback_attempts`, v2 has no `unhealthy_boots`.
const STATE_VERSION_V1: &str = "1";
const STATE_VERSION_V2: &str = "2";
/// How many consecutive boots may fail to apply a rollback before the
/// transaction is abandoned (fail open, backups kept for forensics).
const MAX_ROLLBACK_ATTEMPTS: u32 = 3;
/// How many consecutive boot cycles may reach post-fs-data with the new image
/// but never reach the commit point before we conclude the flash is bad.
///
/// One is deliberately not enough: a forced reboot, a ROM whose boot-completed
/// hook never fires, or a very slow first boot would otherwise roll back a
/// perfectly good image. That false-positive class is exactly the "rescue mode
/// fires too easily" report this constant exists to close.
const MAX_UNHEALTHY_BOOTS: u32 = 2;
const MAX_RECORDS: usize = 3;
/// Boot, init_boot and vendor_boot images sit far below this on every shipping
/// device. The state file is untrusted input: a bogus size field must abort
/// the transaction instead of driving a huge allocation.
const MAX_IMAGE_SIZE: u64 = 256 * 1024 * 1024;

#[derive(Clone, Debug, PartialEq, Eq)]
struct BackupRecord {
    partition: String,
    suffix: String,
    backup_name: String,
    size: u64,
    sha256: String,
}

#[derive(Clone, Debug, PartialEq, Eq)]
struct BootTxn {
    phase: Phase,
    slot_suffix: String,
    target_partition: String,
    target_size: u64,
    target_sha256: String,
    boot_id: String,
    ota: bool,
    /// Consecutive failed rollback attempts for this transaction.
    rollback_attempts: u32,
    /// Consecutive boot cycles that started with the new image and never
    /// reached the commit point. Reset never happens: the counter is only
    /// meaningful while the phase stays Observed, and a successful commit
    /// clears the whole state file.
    unhealthy_boots: u32,
    records: Vec<BackupRecord>,
}

fn state_path() -> PathBuf {
    Path::new(defs::KSU_BACKUP_DIR).join(defs::BOOT_TXN_STATE)
}

fn state_tmp_path() -> PathBuf {
    Path::new(defs::KSU_BACKUP_DIR).join(defs::BOOT_TXN_STATE_TMP)
}

/// Serialize direct flash operations and boot-stage changes to the journal.
pub fn lock() -> Result<File> {
    std::fs::create_dir_all(defs::KSU_BACKUP_DIR)?;
    let file = OpenOptions::new()
        .read(true)
        .write(true)
        .create(true)
        .truncate(false)
        .open(Path::new(defs::KSU_BACKUP_DIR).join(".boot_txn.lock"))
        .context("open boot transaction lock")?;
    file.lock().context("lock boot transaction")?;
    Ok(file)
}

fn partition_path(partition: &str, suffix: &str) -> PathBuf {
    PathBuf::from(format!("/dev/block/by-name/{partition}{suffix}"))
}

fn validate_partition(partition: &str) -> Result<()> {
    ensure!(
        matches!(partition, "boot" | "init_boot" | "vendor_boot"),
        "invalid boot transaction partition: {partition}"
    );
    Ok(())
}

fn validate_suffix(suffix: &str) -> Result<()> {
    ensure!(
        suffix.is_empty() || suffix == "_a" || suffix == "_b",
        "invalid boot transaction slot suffix: {suffix}"
    );
    Ok(())
}

fn validate_sha256(value: &str) -> Result<()> {
    ensure!(
        value.len() == 64 && value.bytes().all(|b| b.is_ascii_hexdigit()),
        "invalid SHA-256"
    );
    Ok(())
}

fn current_boot_id() -> Result<String> {
    let value = std::fs::read_to_string("/proc/sys/kernel/random/boot_id")
        .context("read kernel boot id")?;
    let value = value.trim();
    ensure!(
        !value.is_empty() && !value.contains(['\n', '\r', '=']),
        "invalid kernel boot id"
    );
    Ok(value.to_string())
}

fn sync_parent(path: &Path) -> Result<()> {
    if let Some(parent) = path.parent() {
        File::open(parent)
            .with_context(|| format!("open parent directory {}", parent.display()))?
            .sync_all()
            .with_context(|| format!("sync parent directory {}", parent.display()))?;
    }
    Ok(())
}

/// 刷写回读验证通过的标记文件（内容 = 目标镜像的 SHA-256）。
///
/// 为什么不把它塞进状态文件：升级期间“管理器里的新 ksud 已经刷完、设备上跑的还是
/// 旧 ksud”是常态（直接安装成功后才会把 ksud 重装到 /data），旧版解析器遇到未知
/// 字段会直接报错并让整个 post-fs-data 失败；多一个它不认识的文件则完全无害。
fn flash_marker_path() -> PathBuf {
    Path::new(defs::KSU_BACKUP_DIR).join("boot_txn.flashed")
}

fn clear_flash_marker() -> Result<()> {
    let path = flash_marker_path();
    match std::fs::remove_file(&path) {
        Ok(()) => sync_parent(&path),
        Err(error) if error.kind() == ErrorKind::NotFound => Ok(()),
        Err(error) => Err(error).context("remove boot transaction verification marker"),
    }
}

fn mark_flash_verified(sha256: &str) -> Result<()> {
    std::fs::create_dir_all(defs::KSU_BACKUP_DIR)?;
    let path = flash_marker_path();
    let temporary = path.with_extension(format!("tmp.{}", std::process::id()));
    let mut file = OpenOptions::new()
        .create(true)
        .truncate(true)
        .write(true)
        .open(&temporary)?;
    file.write_all(sha256.as_bytes())?;
    file.write_all(b"\n")?;
    file.sync_all()?;
    std::fs::rename(&temporary, &path)?;
    sync_parent(&path)
}

/// 这次事务的写入是否在刷写当时回读验证过（标记内容必须正好是本次目标镜像）。
fn flash_was_verified(state: &BootTxn) -> bool {
    !state.target_sha256.is_empty()
        && std::fs::read_to_string(flash_marker_path())
            .is_ok_and(|value| value.trim() == state.target_sha256)
}

fn serialize(state: &BootTxn) -> String {
    // 逐行组好再 join：`push_str(&format!(..))` 这种写法 clippy 判
    // format_push_string（pedantic，本 crate 是 deny），改成 Vec<String> 既过
    // lint 也不用引 std::fmt::Write（会和这里的 std::io::Write 撞名）。
    let mut lines = vec![
        format!("version={STATE_VERSION}"),
        format!("phase={}", state.phase.as_str()),
        format!("slot_suffix={}", state.slot_suffix),
        format!("target_partition={}", state.target_partition),
        format!("target_size={}", state.target_size),
        format!("target_sha256={}", state.target_sha256),
        format!("boot_id={}", state.boot_id),
        format!("ota={}", u8::from(state.ota)),
        format!("rollback_attempts={}", state.rollback_attempts),
        format!("unhealthy_boots={}", state.unhealthy_boots),
        format!("record_count={}", state.records.len()),
    ];
    for (index, record) in state.records.iter().enumerate() {
        lines.push(format!("record.{index}.partition={}", record.partition));
        lines.push(format!("record.{index}.suffix={}", record.suffix));
        lines.push(format!("record.{index}.backup={}", record.backup_name));
        lines.push(format!("record.{index}.size={}", record.size));
        lines.push(format!("record.{index}.sha256={}", record.sha256));
    }
    // 保持原来的尾随换行：解析侧按 lines() 读，不依赖行数
    lines.push(String::new());
    lines.join("\n")
}

fn parse_state(data: &str) -> Result<BootTxn> {
    let mut fields = BTreeMap::new();
    for (line_number, line) in data.lines().enumerate() {
        let (key, value) = line.split_once('=').ok_or_else(|| {
            anyhow::anyhow!("malformed boot transaction line {}", line_number + 1)
        })?;
        ensure!(
            !key.is_empty() && !value.contains('\0'),
            "malformed boot transaction field"
        );
        ensure!(
            fields.insert(key.to_string(), value.to_string()).is_none(),
            "duplicate boot transaction field: {key}"
        );
    }

    let version = fields
        .remove("version")
        .context("boot transaction version missing")?;
    let legacy_v1 = version == STATE_VERSION_V1;
    ensure!(
        version == STATE_VERSION || legacy_v1 || version == STATE_VERSION_V2,
        "unsupported boot transaction version: {version}"
    );
    let phase_value = fields
        .remove("phase")
        .context("boot transaction phase missing")?;
    let phase = Phase::parse(&phase_value)
        .ok_or_else(|| anyhow::anyhow!("unknown boot transaction phase: {phase_value}"))?;
    let slot_suffix = fields
        .remove("slot_suffix")
        .context("boot transaction slot missing")?;
    validate_suffix(&slot_suffix)?;
    let target_partition = fields
        .remove("target_partition")
        .context("boot transaction target missing")?;
    validate_partition(&target_partition)?;
    let target_size = fields
        .remove("target_size")
        .context("boot transaction target size missing")?
        .parse::<u64>()?;
    let target_sha256 = fields
        .remove("target_sha256")
        .context("boot transaction target hash missing")?;
    if !target_sha256.is_empty() {
        validate_sha256(&target_sha256)?;
    }
    let boot_id = fields
        .remove("boot_id")
        .context("boot transaction boot id missing")?;
    ensure!(
        !boot_id.is_empty() && !boot_id.contains(['\n', '\r', '=']),
        "invalid boot transaction boot id"
    );
    let ota = match fields
        .remove("ota")
        .context("boot transaction ota flag missing")?
        .as_str()
    {
        "0" => false,
        "1" => true,
        value => bail!("invalid boot transaction ota flag: {value}"),
    };
    let record_count = fields
        .remove("record_count")
        .context("boot transaction record count missing")?
        .parse::<usize>()?;
    ensure!(
        record_count > 0 && record_count <= MAX_RECORDS,
        "invalid boot transaction record count"
    );

    let mut records = Vec::with_capacity(record_count);
    for index in 0..record_count {
        let prefix = format!("record.{index}.");
        let partition = fields
            .remove(&format!("{prefix}partition"))
            .with_context(|| format!("missing {prefix}partition"))?;
        validate_partition(&partition)?;
        let suffix = fields
            .remove(&format!("{prefix}suffix"))
            .with_context(|| format!("missing {prefix}suffix"))?;
        validate_suffix(&suffix)?;
        ensure!(
            suffix == slot_suffix,
            "boot transaction record slot mismatch"
        );
        let backup_name = fields
            .remove(&format!("{prefix}backup"))
            .with_context(|| format!("missing {prefix}backup"))?;
        ensure!(
            backup_name.starts_with(defs::BOOT_TXN_BACKUP_PREFIX)
                && !backup_name.contains('/')
                && !backup_name.contains('\\'),
            "invalid boot transaction backup name"
        );
        let size = fields
            .remove(&format!("{prefix}size"))
            .with_context(|| format!("missing {prefix}size"))?
            .parse::<u64>()?;
        let sha256 = fields
            .remove(&format!("{prefix}sha256"))
            .with_context(|| format!("missing {prefix}sha256"))?;
        validate_sha256(&sha256)?;
        records.push(BackupRecord {
            partition,
            suffix,
            backup_name,
            size,
            sha256,
        });
    }
    let rollback_attempts = match fields.remove("rollback_attempts") {
        Some(value) => value.parse::<u32>()?,
        None if legacy_v1 => 0,
        None => bail!("boot transaction rollback counter missing"),
    };
    // Absent in v1/v2 files: those transactions never tolerated a missed commit,
    // so they start at zero and get the new behaviour from here on.
    let unhealthy_boots = match fields.remove("unhealthy_boots") {
        Some(value) => value.parse::<u32>()?,
        None => 0,
    };
    ensure!(
        fields.is_empty(),
        "unknown boot transaction fields: {:?}",
        fields.keys().collect::<Vec<_>>()
    );
    ensure!(
        records
            .iter()
            .any(|record| record.partition == target_partition),
        "target backup record missing"
    );

    Ok(BootTxn {
        phase,
        slot_suffix,
        target_partition,
        target_size,
        target_sha256,
        boot_id,
        ota,
        rollback_attempts,
        unhealthy_boots,
        records,
    })
}

fn load_state() -> Result<Option<BootTxn>> {
    let path = state_path();
    if !path.exists() {
        return Ok(None);
    }
    let data =
        std::fs::read_to_string(&path).with_context(|| format!("read {}", path.display()))?;
    Ok(Some(parse_state(&data)?))
}

fn save_state(state: &BootTxn) -> Result<()> {
    std::fs::create_dir_all(defs::KSU_BACKUP_DIR)?;
    let tmp = state_tmp_path();
    let path = state_path();
    let mut file = OpenOptions::new()
        .create(true)
        .truncate(true)
        .write(true)
        .open(&tmp)?;
    file.write_all(serialize(state).as_bytes())?;
    file.sync_all()?;
    std::fs::rename(&tmp, &path)?;
    sync_parent(&path)
}

fn clear_state() -> Result<()> {
    let path = state_path();
    if path.exists() {
        std::fs::remove_file(&path)?;
        sync_parent(&path)?;
    }
    let tmp = state_tmp_path();
    let _ = std::fs::remove_file(tmp);
    // 写入验证标记只对“这一次事务”有意义，事务结束必须一起清掉，否则下一次刷写
    // （哪怕是同一个镜像）会拿着上一笔的标记误判“写入已验证”。
    if let Err(error) = clear_flash_marker() {
        warn!("boot transaction: failed to clear verification marker: {error:#}");
    }
    Ok(())
}

fn copy_backup(source: &Path, backup_name: &str) -> Result<(u64, String)> {
    let destination = Path::new(defs::KSU_BACKUP_DIR).join(backup_name);
    let input =
        File::open(source).with_context(|| format!("open backup source {}", source.display()))?;
    ensure!(
        input.metadata()?.len() <= MAX_IMAGE_SIZE,
        "backup source {} exceeds the supported image size",
        source.display()
    );
    let mut output = tempfile::NamedTempFile::new_in(defs::KSU_BACKUP_DIR)?;
    // A block device may report zero in st_size. Bound the actual copy too.
    let size = std::io::copy(&mut input.take(MAX_IMAGE_SIZE + 1), &mut output)?;
    ensure!(
        (1..=MAX_IMAGE_SIZE).contains(&size),
        "invalid backup size for {}",
        source.display()
    );
    output.as_file().sync_all()?;
    output.persist(&destination)?;
    sync_parent(&destination)?;
    let actual_size = std::fs::metadata(&destination)?.len();
    ensure!(
        actual_size == size,
        "backup size changed while writing {backup_name}"
    );
    let hash = sha256::try_digest(&destination).context("hash boot transaction backup")?;
    Ok((size, hash))
}

fn read_prefix_hash(path: &Path, size: u64) -> Result<String> {
    ensure!(
        size <= MAX_IMAGE_SIZE,
        "boot image size {size} exceeds the supported limit"
    );
    let size_usize = usize::try_from(size).context("boot image is too large for verification")?;
    let input = File::open(path).with_context(|| format!("open partition {}", path.display()))?;
    let mut bytes = Vec::with_capacity(size_usize);
    input.take(size).read_to_end(&mut bytes)?;
    ensure!(
        bytes.len() == size_usize,
        "partition {} is shorter than expected",
        path.display()
    );
    Ok(sha256::digest(&bytes))
}

fn backup_name(partition: &str, suffix: &str) -> String {
    let slot = if suffix.is_empty() {
        "current"
    } else {
        &suffix[1..]
    };
    format!("{}{slot}_{partition}", defs::BOOT_TXN_BACKUP_PREFIX)
}

/// Build a new journal from durable snapshots while the previous journal
/// remains available for recovery.
fn prepare_state(
    slot_suffix: &str,
    target_partition: &str,
    ota: bool,
    previous: Option<&BootTxn>,
    patched_image: &[u8],
) -> Result<BootTxn> {
    let target_size = patched_image.len() as u64;
    ensure!(
        (1..=MAX_IMAGE_SIZE).contains(&target_size),
        "invalid patched boot image size: {target_size}"
    );
    let boot_id = current_boot_id()?;
    let mut partitions = vec!["boot", "init_boot"];
    if target_partition == "vendor_boot" {
        partitions.push("vendor_boot");
    }
    let mut records = Vec::new();
    for partition in partitions {
        let path = partition_path(partition, slot_suffix);
        if !path.exists() {
            continue;
        }
        // 上一笔未确认事务已经为同一分区/槽位留了备份，且文件仍然完好：沿用它。
        // 这份备份是“刷写前那一刻的镜像”，也就是最后一份已知能开机的状态；重新
        // 从当前分区拷，会把回滚目标换成上次刚写进去、从未启动验证过的镜像。
        if let Some(record) = previous.and_then(|state| {
            state
                .records
                .iter()
                .find(|record| record.partition == partition && record.suffix == slot_suffix)
        }) {
            ensure!(
                backup_record_intact(record),
                "invalid pending boot transaction backup {}",
                record.backup_name
            );
            records.push(record.clone());
            continue;
        }
        let name = backup_name(partition, slot_suffix);
        let (size, sha256) = copy_backup(&path, &name)?;
        records.push(BackupRecord {
            partition: partition.to_string(),
            suffix: slot_suffix.to_string(),
            backup_name: name,
            size,
            sha256,
        });
    }
    let target = records
        .iter()
        .find(|record| record.partition == target_partition)
        .context("target partition is not available")?;
    ensure!(
        target_size <= target.size,
        "patched image size {target_size} exceeds the target capacity {}",
        target.size
    );
    Ok(BootTxn {
        phase: Phase::Armed,
        slot_suffix: slot_suffix.to_string(),
        target_partition: target_partition.to_string(),
        target_size,
        target_sha256: sha256::digest(patched_image),
        boot_id,
        ota,
        rollback_attempts: 0,
        unhealthy_boots: 0,
        records,
    })
}

/// Flash the partition selected by the caller, which holds the journal lock.
pub fn flash(path: &Path, ota: bool, force: bool, patched_image: &[u8]) -> Result<()> {
    let name = path
        .file_name()
        .and_then(|name| name.to_str())
        .context("invalid boot device")?;
    let (partition, suffix) = ["_a", "_b"]
        .into_iter()
        .find_map(|suffix| {
            name.strip_suffix(suffix)
                .map(|partition| (partition, suffix))
        })
        .unwrap_or((name, ""));
    validate_partition(partition)?;
    ensure!(
        path == partition_path(partition, suffix),
        "unexpected boot device path: {}",
        path.display()
    );
    let previous = load_state()?;
    ensure!(
        previous.is_none() || force,
        "a boot transaction is already pending (reboot to confirm it, or flash with --force)"
    );
    let state = prepare_state(suffix, partition, ota, previous.as_ref(), patched_image)?;
    let device = boot_patch::open_flash_partition(path)?;
    save_state(&state)?;
    if let Err(error) = clear_flash_marker() {
        // No image bytes have been written. Put the previous journal back.
        previous
            .as_ref()
            .map_or_else(clear_state, save_state)
            .with_context(|| {
                format!("restore the boot transaction after marker cleanup failed: {error:#}")
            })?;
        return Err(error);
    }
    println!("- Boot transaction armed (rollback snapshot: {name})");

    let result = boot_patch::write_flash_partition(&device, patched_image)
        .and_then(|()| verify_flash(&state));
    drop(device);
    if let Err(error) = result {
        // The running kernel is still available. Restore before the device can
        // reboot into a short or corrupt image.
        let recovery = if target_matches_backup(&state) {
            clear_state()
        } else {
            restore(&state)
        };
        return match recovery {
            Ok(()) => Err(error.context("boot flash failed; rollback image verified on disk")),
            Err(recovery) => Err(error.context(format!(
                "boot flash failed; immediate recovery failed: {recovery:#}"
            ))),
        };
    }
    mark_flash_verified(&state.target_sha256)?;
    println!("- Boot transaction write verified");
    Ok(())
}

/// 刷写落盘之后回读分区，确认写进去的确实是我们算过哈希的那份镜像。
///
/// WHY：下一次开机只能看到“分区里现在是什么”。没有这份回读证据，“分区内容 !=
/// 刷写镜像”既可能是我们的写入失败/写了一半（必须回滚），也可能是之后用户又刷了
/// 别的内核（绝不能回滚）。两种情况处置相反，而写入成功与否在闪存上事后无法分辨
/// —— 只能在刷写当时把它记下来，交给 [`decide`] 的 `write_verified` 使用。
///
fn verify_flash(state: &BootTxn) -> Result<()> {
    let actual = read_prefix_hash(&target_path(state), state.target_size)
        .context("read back the flashed boot image")?;
    ensure!(
        actual == state.target_sha256,
        "write verification failed for {}{}",
        state.target_partition,
        state.slot_suffix
    );
    Ok(())
}

/// Slot suffix the *running* kernel booted from ("_a" / "_b" / "").
///
/// Read from the kernel command line instead of asking the bootloader: on an
/// A/B device whose freshly flashed slot failed to boot, the bootloader falls
/// back to the other slot, and only the cmdline tells us that happened.
///
/// 命令行走不到时（bootconfig 设备、部分 MTK 只把 slot 放在 bootconfig 里）退回
/// `ro.boot.slot_suffix`：它也是 init 从**这一次启动**的 bootconfig 解出来的，和
/// 刷写时 `get_slot_suffix` 读的是同一个来源，所以比较是自洽的。两者都拿不到就
/// 按非 A/B 处理（`slot_fallback = false`，宁可漏判回退也不误判）。
fn current_slot_suffix() -> String {
    if let Ok(cmdline) = std::fs::read_to_string("/proc/cmdline") {
        for token in cmdline.split_whitespace() {
            if let Some(value) = token.strip_prefix("androidboot.slot_suffix=") {
                let value = value.trim();
                if !value.is_empty() {
                    return value.to_string();
                }
            }
        }
    }
    crate::utils::getprop("ro.boot.slot_suffix")
        .unwrap_or_default()
        .trim()
        .to_string()
}

fn restore(state: &BootTxn) -> Result<()> {
    let mut rolling = state.clone();
    rolling.phase = Phase::RollingBack;
    rolling.rollback_attempts = state.rollback_attempts.saturating_add(1);
    if rolling.rollback_attempts > MAX_ROLLBACK_ATTEMPTS {
        // Fail open: the backups are unusable or the partition refuses the
        // write, so retrying on every boot would brick the device into a
        // permanent rollback loop and lock out every future flash. Drop the
        // transaction, keep the backups for post-mortem, and say so loudly.
        clear_state()?;
        let kept: Vec<&str> = state
            .records
            .iter()
            .map(|record| record.backup_name.as_str())
            .collect();
        bail!(
            "boot transaction abandoned after {} failed rollback attempts; \
             backups kept in {}: {}",
            rolling.rollback_attempts,
            defs::KSU_BACKUP_DIR,
            kept.join(", ")
        );
    }
    save_state(&rolling)?;
    // 一次直接安装只写一个分区，prepare 却会同时给 boot/init_boot（以及 vendor_boot）
    // 留快照。还原只能写回**目标分区**：其余分区从 prepare 出来就没被我们碰过，把它们
    // 一起写回只会在“刷完 init_boot 之后又用 AK3 刷了 boot”这类场景里，用旧备份盖掉
    // 第三方刚写进去的新内核。备份文件本身留在磁盘上，供取证。
    let record = target_record(state).context("target backup record missing")?;
    let backup = Path::new(defs::KSU_BACKUP_DIR).join(&record.backup_name);
    ensure!(
        backup.is_file(),
        "missing boot transaction backup {}",
        backup.display()
    );
    ensure!(
        (1..=MAX_IMAGE_SIZE).contains(&record.size),
        "invalid boot transaction record size"
    );
    let backup_size = std::fs::metadata(&backup)
        .with_context(|| format!("stat boot transaction backup {}", backup.display()))?
        .len();
    ensure!(
        backup_size == record.size,
        "boot transaction backup {} has an unexpected size",
        backup.display()
    );
    let mut bytes = Vec::new();
    File::open(&backup)?
        .take(record.size + 1)
        .read_to_end(&mut bytes)?;
    let hash = sha256::digest(&bytes);
    ensure!(
        bytes.len() as u64 == record.size && hash == record.sha256,
        "corrupt boot transaction backup {}",
        backup.display()
    );
    let partition = partition_path(&record.partition, &record.suffix);
    let device = boot_patch::open_flash_partition(&partition)?;
    boot_patch::write_flash_partition(&device, &bytes)?;
    drop(device);
    drop(bytes);
    let restored = read_prefix_hash(&partition, record.size)?;
    ensure!(
        restored == record.sha256,
        "restored partition hash mismatch: {}",
        record.partition
    );
    clear_state()
}

/// 目标分区路径（事务记录里的名字 + 槽位）。
fn target_path(state: &BootTxn) -> PathBuf {
    partition_path(&state.target_partition, &state.slot_suffix)
}

/// 备份文件是否仍然是 prepare 时那一份（大小 + SHA-256 都对得上）。
///
/// force 重建事务时用它决定“上一笔未确认事务的备份还能不能当回滚基线”。
fn backup_record_intact(record: &BackupRecord) -> bool {
    let backup = Path::new(defs::KSU_BACKUP_DIR).join(&record.backup_name);
    (1..=MAX_IMAGE_SIZE).contains(&record.size)
        && std::fs::metadata(&backup).is_ok_and(|meta| meta.len() == record.size)
        && sha256::try_digest(&backup).is_ok_and(|hash| hash == record.sha256)
}

/// 目标分区开头 `target_size` 字节的哈希，读不出来返回 None。
fn current_target_hash(state: &BootTxn) -> Option<String> {
    if state.target_size == 0 {
        return None;
    }
    read_prefix_hash(&target_path(state), state.target_size).ok()
}

/// 事务为**目标分区**留下的那份 prepare 备份记录。
fn target_record(state: &BootTxn) -> Option<&BackupRecord> {
    state.records.iter().find(|record| {
        record.partition == state.target_partition && record.suffix == state.slot_suffix
    })
}

/// 目标分区是不是原封不动地还是 prepare 备份里的旧镜像。
///
/// 比较长度取**备份自己的 size**，不能取 `target_size`：补丁后的镜像通常比原厂镜像
/// 大，用 `target_size` 去读备份会“文件比预期短”而永远判不出“写入没落盘”。
fn target_matches_backup(state: &BootTxn) -> bool {
    target_record(state).is_some_and(|record| {
        read_prefix_hash(&target_path(state), record.size).is_ok_and(|hash| hash == record.sha256)
    })
}

/// 把“分区里现在到底是什么”一次性读出来交给纯决策层。
///
/// `include_backup` 只在 Armed 需要：那里要用“分区仍是 prepare 备份”识别“写入未落盘”。
/// 先比新镜像再比旧镜像：命中新镜像时（Observe）不必再花一次分区读取。
fn probe_target(state: &BootTxn, include_backup: bool) -> TargetProbe {
    let current = current_target_hash(state);
    // 空哈希（旧版状态文件）不能当成“匹配”，否则会把未知内容判成成功。
    let matches_armed =
        !state.target_sha256.is_empty() && current.as_deref() == Some(state.target_sha256.as_str());
    let still_installed = if state.target_sha256.is_empty() {
        None
    } else {
        current.as_ref().map(|hash| hash == &state.target_sha256)
    };
    TargetProbe {
        matches_armed,
        matches_backup: include_backup && !matches_armed && target_matches_backup(state),
        still_installed,
    }
}

/// 状态文件解析失败时的逃生路径：保留现场、清掉状态、让这次开机继续。
///
/// 不能让它每开一次机就失败一次：`on_post_fs_data` 的错误会终止整个模块流水线，
/// 而 `boot-txn clear` 自己也要先解析状态文件 —— 一个坏文件会把用户锁死在“没有
/// 模块、也清不掉”的状态里。状态都解析不了时本来也无法执行回滚，隔离是唯一安全动作。
fn quarantine_state() -> Result<()> {
    let path = state_path();
    if path.exists() {
        let kept = Path::new(defs::KSU_BACKUP_DIR).join("boot_txn.state.corrupt");
        let _ = std::fs::remove_file(&kept);
        match std::fs::rename(&path, &kept) {
            Ok(()) => warn!(
                "boot transaction: kept the unreadable state file as {}",
                kept.display()
            ),
            Err(error) => {
                warn!(
                    "boot transaction: could not keep the unreadable state file ({error}); removing it"
                );
                std::fs::remove_file(&path)?;
            }
        }
        sync_parent(&path)?;
    }
    clear_state()
}

fn load_state_or_quarantine() -> Result<Option<BootTxn>> {
    match load_state() {
        Ok(state) => Ok(state),
        Err(error) => {
            warn!(
                "boot transaction: cannot read the state file ({error:#}); quarantining it and continuing this boot"
            );
            quarantine_state()?;
            Ok(None)
        }
    }
}

/// Handle the earliest reachable boot stage. Returns true when a rollback was
/// performed; callers must then stop before provisioning or running modules.
pub fn on_post_fs_data() -> Result<bool> {
    if !state_path().try_exists()? {
        return Ok(false);
    }
    let _lock = lock()?;
    let Some(mut state) = load_state_or_quarantine()? else {
        return Ok(false);
    };
    let boot_id = current_boot_id()?;
    // A/B fallback: the bootloader switched away from the slot we flashed, so the
    // new image never booted. Checked before any hash: the target slot still
    // holds exactly what we wrote, which is why trusting it would be a fake
    // success.
    let running_suffix = current_slot_suffix();
    let slot_fallback = !state.slot_suffix.is_empty()
        && !running_suffix.is_empty()
        && running_suffix != state.slot_suffix;
    // 同一次启动里的重复触发（软重启 / late-load）不做判定，也就不必读分区 ——
    // Armed 只在那一次真正的重启后才需要哈希，Observed 也只在“又错过一次 commit”
    // 时才需要确认分区里还是不是我们的镜像。
    let same_boot = state.boot_id == boot_id;
    let probe = match state.phase {
        Phase::Armed if !same_boot => probe_target(&state, true),
        Phase::Observed if !same_boot => probe_target(&state, false),
        _ => TargetProbe::unknown(),
    };
    // 回读标记只在 Armed 有意义：它回答“我们那次写入到底落盘
    // 没有”。有标记时内容不符 = 之后又有别人刷写；没标记时才可能是写了一半。
    let write_verified = state.phase == Phase::Armed && flash_was_verified(&state);
    // 判定全部收敛到 boot_txn_decide.rs（host 单测覆盖同一份代码）。
    match decide(BootFacts {
        phase: state.phase,
        txn_boot_id: &state.boot_id,
        current_boot_id: &boot_id,
        slot_fallback,
        write_verified,
        probe,
        unhealthy_boots: state.unhealthy_boots,
        max_unhealthy_boots: MAX_UNHEALTHY_BOOTS,
    }) {
        Decision::None => Ok(false),
        Decision::Observe => {
            state.phase = Phase::Observed;
            state.boot_id = boot_id;
            save_state(&state)?;
            Ok(false)
        }
        Decision::CountUnhealthy => {
            // The previous boot started on the new image and never reached the
            // commit point. That is a warning, not yet a verdict: a forced
            // reboot, a slow first boot or a ROM whose boot-completed hook never
            // fires all land here with a perfectly good image installed. Roll
            // back only after MAX_UNHEALTHY_BOOTS consecutive such cycles.
            state.unhealthy_boots = state.unhealthy_boots.saturating_add(1);
            warn!(
                "boot transaction: boot {} never reached the commit point ({}/{} before rollback)",
                state.boot_id, state.unhealthy_boots, MAX_UNHEALTHY_BOOTS
            );
            state.boot_id = boot_id;
            save_state(&state)?;
            Ok(false)
        }
        Decision::Drop => {
            // 事务已经失效：分区里不是我们的镜像（之后又被刷过），或者我们的写入
            // 压根没落盘（分区仍是备份里的旧镜像）。两种情况下写回备份都只会
            // 覆盖更新的/本来就正确的镜像，所以只清状态、不碰分区。
            match state.phase {
                Phase::Prepared => {
                    info!("boot transaction: discarding an interrupted preflight transaction");
                }
                Phase::Armed if write_verified => warn!(
                    "boot transaction: {}{} no longer holds the image whose write was verified (a later flash superseded it); dropping the transaction without touching the partition",
                    state.target_partition, state.slot_suffix
                ),
                Phase::Armed => warn!(
                    "boot transaction: the flash never landed (the target still holds the pre-flash image); dropping the transaction without touching the partition"
                ),
                _ => warn!(
                    "boot transaction: the target image is no longer ours (a later flash superseded it); dropping the transaction without touching the partition"
                ),
            }
            clear_state()?;
            Ok(false)
        }
        Decision::Restore => {
            match state.phase {
                Phase::Armed | Phase::Observed if slot_fallback => warn!(
                    "boot transaction: running from slot {running_suffix:?} but the flash targeted {:?}; restoring the flashed slot",
                    state.slot_suffix
                ),
                Phase::Armed => warn!(
                    "boot transaction: target partition holds neither the flashed image nor the backup; restoring the pre-flash image"
                ),
                Phase::Observed => warn!(
                    "boot transaction: {} consecutive boots never reached the commit point, rolling back",
                    state.unhealthy_boots.saturating_add(1)
                ),
                Phase::Prepared | Phase::RollingBack => {}
            }
            restore(&state)?;
            Ok(true)
        }
    }
}

/// Clear a stuck boot transaction (root only).
///
/// This is the escape hatch for a transaction whose rollback keeps failing:
/// without it `prepare()` rejects every later flash with "already pending" and
/// there is no way back short of editing /data/adb by hand.
/// Returns whether a transaction was actually present.
pub fn clear() -> Result<bool> {
    #[cfg(target_os = "android")]
    {
        use rustix::process::getuid;
        ensure!(getuid().as_raw() == 0, "boot-txn clear requires root");
    }
    let _lock = lock()?;
    // 故意不解析状态文件：它可能正是坏到需要被清掉的那一份（解析失败会让 clear
    // 自己也失败，用户就彻底没有逃生门了）。
    let had = state_path().exists();
    clear_state()?;
    Ok(had)
}

/// `sys.boot_completed` is the property init sets immediately before it fires
/// the `boot_completed` trigger, so reading it here is a cheap cross-check that
/// we really are at the end of a boot rather than racing an early event.
fn boot_completed_property() -> bool {
    crate::utils::getprop("sys.boot_completed").is_some_and(|value| value.trim() == "1")
}

/// A boot that reaches `boot_completed` with no zygote running has no Android
/// userspace at all: the flash "worked" far enough for init to finish while the
/// system server never came up. `comm` is capped at 15 bytes by the kernel, so
/// matching the prefix is enough -- no /proc parsing edge cases and no
/// dependence on a shell. `system_server` is accepted as well: the second stage
/// zygote is named `zygote`/`zygote64` on AOSP, but a ROM that renames the
/// process must not lose its transaction over a naming detail (that would be a
/// false rollback of a perfectly healthy boot).
fn zygote_alive() -> bool {
    let Ok(entries) = std::fs::read_dir("/proc") else {
        return false;
    };
    entries.flatten().any(|entry| {
        let name = entry.file_name();
        if !name
            .to_str()
            .is_some_and(|name| name.bytes().all(|byte| byte.is_ascii_digit()))
        {
            return false;
        }
        std::fs::read_to_string(entry.path().join("comm")).is_ok_and(|comm| {
            let comm = comm.trim_end();
            comm.starts_with("zygote") || comm.starts_with("system_server")
        })
    })
}

/// Commit a boot only after `sys.boot_completed` has reached the normal hook.
pub fn commit_boot_success() -> Result<()> {
    if !state_path().try_exists()? {
        return Ok(());
    }
    let _lock = lock()?;
    let Some(state) = load_state()? else {
        return Ok(());
    };
    let boot_id = current_boot_id()?;
    ensure!(
        state.phase == Phase::Observed,
        "boot transaction was not observed successfully"
    );
    ensure!(
        state.boot_id == boot_id,
        "boot transaction belongs to another boot"
    );
    // Committing is what makes an armed flash permanent, so it demands two
    // independent signals instead of the single hook that fired. If either is
    // missing we deliberately leave the transaction in Observed: the next boot
    // counts it as an unhealthy cycle and, after MAX_UNHEALTHY_BOOTS of them,
    // rolls back. Committing on a boot that never produced a usable system
    // would strand the user with a broken image and no way back.
    ensure!(
        boot_completed_property(),
        "sys.boot_completed is not set; refusing to commit"
    );
    ensure!(
        zygote_alive(),
        "no zygote process; system server never started, refusing to commit"
    );
    if state.ota {
        // WHY 不再让 mark-boot-successful 的失败挡住 commit：这一步失败通常不是
        // 镜像的问题（bootctl 缺失 / HAL 不响应），而“保留 Observed 等下次开机”
        // 的既定行为是两次没 commit 就写回旧镜像 —— 等于因为一个 slot 元数据工具
        // 失败，把每次都能正常开机的内核换回旧的。启动已经用 zygote + 属性两条
        // 证据证明是健康的，事务到此完成；slot 标记失败单独告警，留着新镜像，
        // 用户下次还能切回来。
        match std::process::Command::new(crate::assets::BOOTCTL_PATH)
            .arg("mark-boot-successful")
            .status()
        {
            Ok(status) if status.success() => {}
            Ok(status) => warn!(
                "boot transaction: bootctl mark-boot-successful exited with {status}; keeping the verified image and clearing the transaction anyway"
            ),
            Err(error) => warn!(
                "boot transaction: could not run bootctl mark-boot-successful ({error}); keeping the verified image and clearing the transaction anyway"
            ),
        }
    }
    clear_state()
}
