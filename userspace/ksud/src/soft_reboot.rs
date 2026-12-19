use std::{
    fs::File,
    io::Write,
    os::fd::{AsRawFd, OwnedFd},
    process::{Child, Command},
    time::{Duration, Instant},
};

use anyhow::{Context, Result, bail, ensure};
use libc::_exit;
use log::{error, info, warn};
use prop_rs_android::{resetprop::ResetProp, sys_prop};
use rustix::{
    event::{PollFd, PollFlags, poll},
    fs::{MemfdFlags, Timespec, memfd_create},
    io::{Errno, FdFlags, fcntl_getfd, fcntl_setfd, read},
    pipe::{PipeFlags, pipe_with},
    process::chdir,
};

use crate::{
    assets, defs,
    init_event::{on_boot_completed, on_services, post_fs_data, run_stage},
    ksucalls,
    lifecycle::{self, Lifecycle, Restart, Stage},
    module::ScriptWait,
    utils::{self, switch_mnt_ns},
};

const WAITSYS_FD_ENV: &str = "KSU_WAITSYS_FD";

struct Waitsys {
    child: Child,
    read_fd: OwnedFd,
}

impl Waitsys {
    fn spawn() -> Result<Self> {
        let waitsys = assets::get_asset_data("waitsys").context("waitsys is not embedded")?;
        let executable_fd = memfd_create("waitsys", MemfdFlags::CLOEXEC)
            .context("failed to create waitsys memfd")?;
        let mut executable = File::from(executable_fd);
        executable
            .write_all(&waitsys)
            .context("failed to write waitsys to memfd")?;

        let (read_fd, write_fd) =
            pipe_with(PipeFlags::CLOEXEC).context("failed to create waitsys pipe")?;
        fcntl_setfd(
            &write_fd,
            fcntl_getfd(&write_fd).context("get write_fd flags")? & !FdFlags::CLOEXEC,
        )
        .context("set write_fd flags")?;

        let mut cmd = Command::new(format!("/proc/self/fd/{}", executable.as_raw_fd()));
        cmd.env(WAITSYS_FD_ENV, format!("{}", write_fd.as_raw_fd()));
        let child = cmd.spawn()?;

        drop(write_fd);
        drop(executable);
        Ok(Self { child, read_fd })
    }

    fn wait_for_signal(&self, expected: u8, timeout: Duration) -> Result<()> {
        let deadline = Instant::now() + timeout;
        loop {
            let remaining = deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                bail!("timed out waiting for signal {expected}");
            }
            let remaining = Timespec::try_from(remaining)?;
            let mut poll_fd = [PollFd::new(&self.read_fd, PollFlags::IN)];
            let ready = match poll(&mut poll_fd, Some(&remaining)) {
                Err(Errno::INTR) => continue,
                result => result,
            }?;
            if ready == 0 {
                bail!("timed out waiting for signal {expected}");
            }

            let mut signal = [0_u8; 1];
            let bytes_read = match read(&self.read_fd, &mut signal) {
                Err(Errno::INTR) => continue,
                result => result,
            }?;
            ensure!(
                bytes_read == 1,
                "waitsys pipe closed before signal {expected}"
            );
            let signal = signal[0];
            ensure!(
                signal == expected,
                "unexpected waitsys signal {signal}, expected {expected}"
            );
            return Ok(());
        }
    }

    fn terminate(&mut self) -> Result<()> {
        self.child.kill().ok();
        self.child.wait().context("wait for waitsys")?;
        Ok(())
    }
}

impl Drop for Waitsys {
    fn drop(&mut self) {
        if let Err(error) = self.terminate() {
            warn!("failed to clean up waitsys: {error:#}");
        }
    }
}

fn terminate_waitsys(waitsys: &mut Option<Waitsys>) {
    if let Some(mut waitsys) = waitsys.take()
        && let Err(error) = waitsys.terminate()
    {
        warn!("failed to clean up waitsys: {error:#}");
    }
}

const fn resetprop() -> ResetProp {
    ResetProp {
        skip_svc: true,
        persistent: false,
        persist_only: false,
        verbose: false,
        show_context: false,
        rebuild: false,
    }
}

fn reset_boot_completed() -> Result<()> {
    sys_prop::init().context("Failed to initialize system property API")?;
    let rp = resetprop();
    // Set prop value to 0 in advance to ensure resetprop -w works
    info!("reset boot complete prop to 0");
    rp.set("sys.boot_completed", "0")
        .context("Failed to set sys.boot_completed to 0")?;
    // Avoid running into rescue party
    info!("reset rashrecovery prop to 0");
    rp.set("crashrecovery.rescue_boot_count", "0")
        .context("Failed to set crashrecovery.rescue_boot_count to 0")?;
    Ok(())
}

fn wait_for_boot_completed(
    timeout: Duration,
    mut read_property: impl FnMut() -> Option<String>,
) -> Result<()> {
    let deadline = Instant::now() + timeout;
    loop {
        if read_property().is_some_and(|value| value.trim() == "1") {
            return Ok(());
        }
        let remaining = deadline.saturating_duration_since(Instant::now());
        ensure!(
            !remaining.is_zero(),
            "timed out waiting for sys.boot_completed=1"
        );
        std::thread::sleep(remaining.min(Duration::from_millis(100)));
    }
}

pub fn soft_reboot() -> Result<()> {
    // check it avoid user click "soft_reboot" in manager when version mismatch
    // 但这里不能只记一行日志就 `Ok(())`：退出码 0 会让管理器把"模块已装好、正在软重启"
    // 当成成功，而实际上什么都没发生（挂载态没有 KSU 驱动，UAPI 永远对不上 → 静默空转）。
    // 返回真错误：CLI 非 0 退出，管理器那边据此退回真重启（见 KsuCli.kt::reboot）。
    if let Err(e) = ksucalls::ensure_uapi_version_matched() {
        error!("soft_reboot unavailable: {e:#}");
        bail!("soft_reboot 需要 KernelSU 驱动；本机没有（挂载态 root 走官方 Magisk）: {e:#}");
    }

    utils::daemonize_with(true, || -> Result<()> {
        switch_mnt_ns(1)?;
        chdir("/")?;
        Ok(())
    })?;

    let _restart_lock = lifecycle::lock_restart()?;
    let mut lifecycle = Lifecycle::acquire()?;
    lifecycle.begin_cycle(Restart::SoftReboot)?;

    info!("emulating soft_reboot!");
    if let Err(e) = reset_boot_completed() {
        warn!("reset boot completed failed: {e}");
    }
    run_stage(
        "emulated-soft-reboot",
        ScriptWait::Until(Instant::now() + defs::EMULATED_SOFT_REBOOT_TIMEOUT),
    );

    let mut waitsys = match Waitsys::spawn() {
        Ok(waitsys) => Some(waitsys),
        Err(error) => {
            warn!("failed to start waitsys: {error:#}");
            None
        }
    };
    let wait_after_stop = waitsys.as_ref().is_some_and(|waitsys| {
        if let Err(error) = waitsys.wait_for_signal(1, defs::WAITSYS_READY_TIMEOUT) {
            warn!("waitsys failed to collect services: {error:#}");
            false
        } else {
            true
        }
    });
    if !wait_after_stop {
        terminate_waitsys(&mut waitsys);
    }

    info!("stop");
    let status = Command::new("stop").status().context("stop failed")?;
    if !status.success() {
        warn!("stop exited with status: {status}");
    }

    if let Some(waitsys) = waitsys.as_ref()
        && let Err(error) = waitsys.wait_for_signal(2, defs::WAITSYS_STOP_TIMEOUT)
    {
        warn!("waitsys failed while waiting for services to stop: {error:#}");
    }
    terminate_waitsys(&mut waitsys);

    info!("post-fs-data");
    let post_fs_data_result = lifecycle.run_once(Stage::PostFsData, post_fs_data);
    // init can synchronously deliver services while Android starts. Release
    // the stage lock before `start`, retaining the explicit-restart lock.
    drop(lifecycle);
    info!("start");
    let status = Command::new("start").status().context("start failed")?;
    if !status.success() {
        warn!("start exited with status: {status}");
    }
    // Attempt to restart Android even if module preparation failed.
    post_fs_data_result?;
    info!("services");
    let services_result = on_services();
    if let Err(error) = &services_result {
        warn!("services failed during soft reboot: {error:#}");
    }
    info!("waiting for boot complete");
    wait_for_boot_completed(Duration::from_secs(30), || {
        utils::getprop("sys.boot_completed")
    })?;
    on_boot_completed()?;
    services_result?;

    unsafe {
        _exit(0);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn boot_wait_requires_value_one() -> Result<()> {
        let mut properties = [None, Some("0"), Some("2"), Some("1")].into_iter();
        wait_for_boot_completed(Duration::from_secs(2), || {
            properties.next().flatten().map(str::to_owned)
        })?;
        assert_eq!(properties.next(), None);
        Ok(())
    }

    #[test]
    fn boot_wait_reports_timeout() {
        let result = wait_for_boot_completed(Duration::ZERO, || Some("0".to_owned()));
        assert_eq!(
            result.unwrap_err().to_string(),
            "timed out waiting for sys.boot_completed=1",
        );
    }
}
