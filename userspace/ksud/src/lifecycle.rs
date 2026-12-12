//! Coordinate lifecycle calls made through the xudc and ksud entry points.
//! Receipts describe dispatched stages in one boot cycle. Failed or interrupted
//! handlers leave no receipt, so a subsequent caller can retry them.

use anyhow::{Context, Result, ensure};
use std::{
    fs::{self, DirBuilder, File, OpenOptions},
    io::{ErrorKind, Write},
    os::unix::fs::{DirBuilderExt, OpenOptionsExt},
    path::{Path, PathBuf},
};

#[derive(Clone, Copy, Debug)]
pub enum Stage {
    PostFsData,
    Services,
    ServicesClaim,
    BootCompleted,
    ServiceScripts,
    BootCompletedScripts,
}

impl Stage {
    const fn name(self) -> &'static str {
        match self {
            Self::PostFsData => "post-fs-data",
            Self::Services => "services",
            Self::ServicesClaim => "services-claim",
            Self::BootCompleted => "boot-completed",
            Self::ServiceScripts => "service-scripts",
            Self::BootCompletedScripts => "boot-completed-scripts",
        }
    }
}

#[derive(Clone, Copy)]
pub enum Restart {
    SoftReboot,
    LateLoad,
}

fn state_dir() -> PathBuf {
    // Coordination state is scoped to the running kernel. /dev remains
    // writable when the user enables partition guard's filesystem protection.
    PathBuf::from("/dev/xec-lifecycle")
}

fn open_lock(directory: &Path, name: &str) -> Result<File> {
    DirBuilder::new()
        .recursive(true)
        .mode(0o700)
        .create(directory)
        .context("create lifecycle state directory")?;
    let lock = OpenOptions::new()
        .read(true)
        .write(true)
        .create(true)
        .truncate(false)
        .mode(0o600)
        .open(directory.join(name))
        .context("open lifecycle lock")?;
    lock.lock().context("acquire lifecycle lock")?;
    Ok(lock)
}

/// Serialize explicit restarts independently of boot hooks. The restart holds
/// this lock while Android restarts, but releases the stage lock before `start`
/// so init can deliver its own hooks without waiting on the restart process.
pub fn lock_restart() -> Result<File> {
    open_lock(&state_dir(), "restart.lock")
}

pub struct Lifecycle {
    _lock: File,
    directory: PathBuf,
    boot_id: String,
    generation: u64,
    soft_reboot: bool,
}

impl Lifecycle {
    pub fn acquire() -> Result<Self> {
        let boot_id = fs::read_to_string("/proc/sys/kernel/random/boot_id")
            .context("read lifecycle boot ID")?;
        Self::acquire_at(&state_dir(), boot_id.trim())
    }

    fn acquire_at(directory: &Path, boot_id: &str) -> Result<Self> {
        ensure!(
            !boot_id.is_empty() && !boot_id.contains(['\n', '\r']),
            "invalid lifecycle boot ID"
        );
        let lock = open_lock(directory, "stage.lock")?;
        let mut lifecycle = Self {
            _lock: lock,
            directory: directory.to_path_buf(),
            boot_id: boot_id.to_owned(),
            generation: 0,
            soft_reboot: false,
        };
        match fs::read_to_string(directory.join("cycle")) {
            Ok(text) => {
                let lines: Vec<_> = text.lines().collect();
                // A new kernel boot invalidates all previous receipts, including
                // state written by an older userspace format.
                if lines.first().copied() == Some(boot_id) {
                    ensure!(lines.len() == 3, "invalid lifecycle cycle state");
                    lifecycle.generation = lines[1].parse().context("read lifecycle generation")?;
                    lifecycle.soft_reboot = match lines[2] {
                        "boot" | "late-load" => false,
                        "soft-reboot" => true,
                        _ => anyhow::bail!("invalid lifecycle cycle origin"),
                    };
                }
            }
            Err(error) if error.kind() == ErrorKind::NotFound => {}
            Err(error) => return Err(error).context("read lifecycle cycle state"),
        }
        Ok(lifecycle)
    }

    pub const fn is_soft_reboot(&self) -> bool {
        self.soft_reboot
    }

    fn receipt(&self) -> String {
        format!("{}\n{}\n", self.boot_id, self.generation)
    }

    fn publish(&self, name: &str, text: &str) -> Result<()> {
        let mut staged =
            tempfile::NamedTempFile::new_in(&self.directory).context("stage lifecycle state")?;
        staged.write_all(text.as_bytes())?;
        staged.as_file().sync_all()?;
        staged
            .persist(self.directory.join(name))
            .context("publish lifecycle state")?;
        Ok(())
    }

    pub fn begin_cycle(&mut self, restart: Restart) -> Result<()> {
        let generation = self
            .generation
            .checked_add(1)
            .context("lifecycle generation exhausted")?;
        let origin = match restart {
            Restart::SoftReboot => "soft-reboot",
            Restart::LateLoad => "late-load",
        };
        self.publish(
            "cycle",
            &format!("{}\n{generation}\n{origin}\n", self.boot_id),
        )?;
        self.generation = generation;
        self.soft_reboot = matches!(restart, Restart::SoftReboot);
        Ok(())
    }

    pub fn complete(&self, stage: Stage) -> Result<()> {
        self.publish(stage.name(), &self.receipt())
    }

    fn completed(&self, stage: Stage) -> Result<bool> {
        match fs::read_to_string(self.directory.join(stage.name())) {
            Ok(receipt) => Ok(receipt == self.receipt()),
            Err(error) if error.kind() == ErrorKind::NotFound => Ok(false),
            Err(error) => Err(error).context("read lifecycle stage receipt"),
        }
    }

    /// Journal ownership before consuming the kernel's one-shot services flag.
    /// An interrupted owner can then finish dispatching even when the kernel
    /// returns false on retry. Older callers without this journal still retain
    /// ownership when they have already consumed the flag on the first call.
    pub fn run_services(
        &self,
        report: impl FnOnce() -> Result<bool>,
        dispatch: impl FnOnce() -> Result<()>,
    ) -> Result<()> {
        self.run_once(Stage::Services, || {
            let retry = self.completed(Stage::ServicesClaim)?;
            if !retry {
                self.complete(Stage::ServicesClaim)?;
            }
            match report() {
                Ok(false) if !retry => {
                    // Keep the non-owner decision if publishing the stage
                    // receipt fails. A later call must check the kernel again.
                    fs::remove_file(self.directory.join(Stage::ServicesClaim.name()))
                        .context("clear unowned services claim")?;
                    log::info!("services already started by another caller, skipping");
                    return Ok(true);
                }
                Ok(_) => {}
                Err(error) => return Err(error).context("report services to kernel"),
            }
            self.run_once(Stage::ServiceScripts, || {
                dispatch()?;
                Ok(true)
            })?;
            Ok(true)
        })
    }

    /// `false` means the handler deferred the stage, for example because the
    /// driver is unavailable or Android has not completed boot yet.
    pub fn run_once(&self, stage: Stage, action: impl FnOnce() -> Result<bool>) -> Result<()> {
        if self.completed(stage)? {
            log::info!(
                "{} already dispatched in this lifecycle cycle",
                stage.name()
            );
            return Ok(());
        }
        if action()? {
            self.complete(stage)?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{fs::TryLockError, os::unix::fs::PermissionsExt, process::Command};

    #[test]
    fn successful_stage_runs_once_across_entry_points() -> Result<()> {
        let root = tempfile::tempdir()?;
        {
            let lifecycle = Lifecycle::acquire_at(root.path(), "boot-one")?;
            lifecycle.run_once(Stage::PostFsData, || Ok(true))?;
        }
        let lifecycle = Lifecycle::acquire_at(root.path(), "boot-one")?;
        lifecycle.run_once(Stage::PostFsData, || panic!("stage dispatched twice"))?;
        lifecycle.run_once(Stage::Services, || Ok(true))?;
        Ok(())
    }

    #[test]
    fn script_receipt_keeps_failed_boot_finalization_retryable() -> Result<()> {
        let root = tempfile::tempdir()?;
        let lifecycle = Lifecycle::acquire_at(root.path(), "boot-one")?;
        lifecycle.run_once(Stage::BootCompleted, || {
            lifecycle.run_once(Stage::BootCompletedScripts, || Ok(true))?;
            // A failed transaction commit must not finish the entire hook.
            Ok(false)
        })?;
        assert!(!root.path().join("boot-completed").exists());
        lifecycle.run_once(Stage::BootCompleted, || {
            lifecycle.run_once(Stage::BootCompletedScripts, || {
                panic!("scripts dispatched twice")
            })?;
            Ok(true)
        })?;
        assert!(root.path().join("boot-completed").exists());
        Ok(())
    }

    #[test]
    fn service_retry_survives_a_consumed_kernel_flag() -> Result<()> {
        let root = tempfile::tempdir()?;
        {
            let lifecycle = Lifecycle::acquire_at(root.path(), "boot-one")?;
            assert!(
                lifecycle
                    .run_services(|| Ok(true), || anyhow::bail!("dispatch interrupted"))
                    .is_err()
            );
            assert!(!root.path().join("services").exists());
        }
        let lifecycle = Lifecycle::acquire_at(root.path(), "boot-one")?;
        let mut dispatched = false;
        lifecycle.run_services(
            || Ok(false),
            || {
                dispatched = true;
                Ok(())
            },
        )?;
        assert!(dispatched);
        lifecycle.run_services(
            || panic!("completed services reported twice"),
            || panic!("services dispatched twice"),
        )?;
        Ok(())
    }

    #[test]
    fn service_report_failure_can_retry_without_suppressing_dispatch() -> Result<()> {
        let root = tempfile::tempdir()?;
        let lifecycle = Lifecycle::acquire_at(root.path(), "boot-one")?;
        assert!(
            lifecycle
                .run_services(
                    || anyhow::bail!("driver unavailable"),
                    || panic!("scripts ran before a successful report"),
                )
                .is_err()
        );
        assert!(!root.path().join("services").exists());
        lifecycle.run_services(|| Ok(true), || Ok(()))?;
        assert!(root.path().join("service-scripts").exists());
        Ok(())
    }

    #[test]
    fn services_claimed_by_an_older_caller_are_preserved() -> Result<()> {
        let root = tempfile::tempdir()?;
        let lifecycle = Lifecycle::acquire_at(root.path(), "boot-one")?;
        lifecycle.run_services(
            || Ok(false),
            || panic!("services owned by the older caller were dispatched again"),
        )?;
        assert!(root.path().join("services").exists());
        assert!(!root.path().join("service-scripts").exists());
        Ok(())
    }

    #[test]
    fn failed_receipt_for_an_older_caller_does_not_grant_ownership() -> Result<()> {
        let root = tempfile::tempdir()?;
        let lifecycle = Lifecycle::acquire_at(root.path(), "boot-one")?;
        let receipt = root.path().join(Stage::Services.name());
        let result = lifecycle.run_services(
            || {
                // Prevent the final receipt rename after the kernel reports
                // that services were already started by another caller.
                fs::create_dir(&receipt)?;
                Ok(false)
            },
            || panic!("services owned by the older caller were dispatched again"),
        );
        assert!(result.is_err());
        fs::remove_dir(receipt)?;
        lifecycle.run_services(
            || Ok(false),
            || panic!("receipt retry dispatched the older caller's services"),
        )?;
        assert!(lifecycle.completed(Stage::Services)?);
        Ok(())
    }

    #[test]
    fn state_directory_locks_and_receipts_are_private() -> Result<()> {
        let root = tempfile::tempdir()?;
        let directory = root.path().join("state");
        let mut lifecycle = Lifecycle::acquire_at(&directory, "boot-one")?;
        lifecycle.begin_cycle(Restart::SoftReboot)?;
        lifecycle.complete(Stage::PostFsData)?;
        assert_eq!(
            fs::metadata(&directory)?.permissions().mode() & 0o777,
            0o700
        );
        for name in ["stage.lock", "cycle", "post-fs-data"] {
            assert_eq!(
                fs::metadata(directory.join(name))?.permissions().mode() & 0o777,
                0o600,
                "unexpected permissions for {name}",
            );
        }
        Ok(())
    }

    #[test]
    fn deferred_failed_and_interrupted_stages_can_retry() -> Result<()> {
        let root = tempfile::tempdir()?;
        {
            let lifecycle = Lifecycle::acquire_at(root.path(), "boot-one")?;
            lifecycle.run_once(Stage::PostFsData, || Ok(false))?;
            assert!(
                lifecycle
                    .run_once(Stage::PostFsData, || anyhow::bail!("prepare failed"))
                    .is_err()
            );
            assert!(!root.path().join("post-fs-data").exists());
            // Dropping the owner before completion must release its lock.
        }
        let lifecycle = Lifecycle::acquire_at(root.path(), "boot-one")?;
        lifecycle.run_once(Stage::PostFsData, || Ok(true))?;
        Ok(())
    }

    #[test]
    fn new_boot_invalidates_receipts_and_restart_origin() -> Result<()> {
        let root = tempfile::tempdir()?;
        {
            let mut lifecycle = Lifecycle::acquire_at(root.path(), "boot-one")?;
            lifecycle.begin_cycle(Restart::SoftReboot)?;
            lifecycle.complete(Stage::BootCompleted)?;
        }
        let lifecycle = Lifecycle::acquire_at(root.path(), "boot-two")?;
        assert!(!lifecycle.is_soft_reboot());
        lifecycle.run_once(Stage::BootCompleted, || Ok(true))?;
        assert_eq!(
            fs::read_to_string(root.path().join("boot-completed"))?,
            "boot-two\n0\n"
        );
        Ok(())
    }

    #[test]
    fn explicit_restarts_rearm_all_stages_in_the_same_boot() -> Result<()> {
        let root = tempfile::tempdir()?;
        {
            let mut lifecycle = Lifecycle::acquire_at(root.path(), "boot-one")?;
            lifecycle.complete(Stage::PostFsData)?;
            lifecycle.complete(Stage::Services)?;
            lifecycle.complete(Stage::BootCompleted)?;
            lifecycle.begin_cycle(Restart::SoftReboot)?;
            lifecycle.run_once(Stage::PostFsData, || Ok(true))?;
            lifecycle.run_once(Stage::Services, || Ok(true))?;
            lifecycle.run_once(Stage::BootCompleted, || Ok(true))?;
        }
        let mut lifecycle = Lifecycle::acquire_at(root.path(), "boot-one")?;
        assert!(lifecycle.is_soft_reboot());
        lifecycle.run_once(Stage::BootCompleted, || panic!("stage dispatched twice"))?;
        lifecycle.begin_cycle(Restart::LateLoad)?;
        assert!(!lifecycle.is_soft_reboot());
        lifecycle.run_once(Stage::Services, || Ok(true))?;
        assert_eq!(
            fs::read_to_string(root.path().join("services"))?,
            "boot-one\n2\n"
        );
        Ok(())
    }

    #[test]
    fn stage_lock_is_exclusive_and_restart_lock_is_independent() -> Result<()> {
        let root = tempfile::tempdir()?;
        let lifecycle = Lifecycle::acquire_at(root.path(), "boot-one")?;
        let competitor = File::open(root.path().join("stage.lock"))?;
        assert!(matches!(
            competitor.try_lock(),
            Err(TryLockError::WouldBlock)
        ));
        let _restart = open_lock(root.path(), "restart.lock")?;
        drop(lifecycle);
        competitor.try_lock()?;
        Ok(())
    }

    #[test]
    fn lifecycle_process_worker() -> Result<()> {
        let Some(directory) = std::env::var_os("XEC_TEST_LIFECYCLE_DIR") else {
            return Ok(());
        };
        let directory = Path::new(&directory);
        let lifecycle = Lifecycle::acquire_at(directory, "boot-one")?;
        if std::env::var_os("XEC_TEST_LIFECYCLE_CRASH").is_some() {
            // Exercise process exit with an acquired lock and no receipt.
            std::process::exit(17);
        }
        lifecycle.run_services(
            || {
                let reported = directory.join("kernel-services");
                let first = !reported.try_exists()?;
                fs::write(reported, "reported")?;
                if std::env::var_os("XEC_TEST_LIFECYCLE_REPORT_CRASH").is_some() {
                    // Simulate exit after the kernel has consumed its flag.
                    std::process::exit(17);
                }
                Ok(first)
            },
            || {
                let mut calls = OpenOptions::new()
                    .create(true)
                    .append(true)
                    .open(directory.join("calls"))?;
                writeln!(calls, "{}", std::process::id())?;
                Ok(())
            },
        )
    }

    #[test]
    fn concurrent_processes_dispatch_once_and_recover_after_owner_exit() -> Result<()> {
        let root = tempfile::tempdir()?;
        let executable = std::env::current_exe()?;
        let mut worker = Command::new(&executable);
        worker
            .args(["--exact", "lifecycle::tests::lifecycle_process_worker"])
            .env("XEC_TEST_LIFECYCLE_DIR", root.path())
            .stdout(std::process::Stdio::null());
        assert_eq!(
            worker.env("XEC_TEST_LIFECYCLE_CRASH", "1").status()?.code(),
            Some(17)
        );
        worker.env_remove("XEC_TEST_LIFECYCLE_CRASH");
        assert_eq!(
            worker
                .env("XEC_TEST_LIFECYCLE_REPORT_CRASH", "1")
                .status()?
                .code(),
            Some(17)
        );
        worker.env_remove("XEC_TEST_LIFECYCLE_REPORT_CRASH");
        let mut children = Vec::new();
        for _ in 0..6 {
            children.push(worker.spawn()?);
        }
        for mut child in children {
            assert!(child.wait()?.success());
        }
        assert_eq!(
            fs::read_to_string(root.path().join("calls"))?
                .lines()
                .count(),
            1
        );
        Ok(())
    }
}
