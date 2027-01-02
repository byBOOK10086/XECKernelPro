//! Android process checks and keystore2 lifecycle operations for the TEE engine.

use anyhow::{Result, bail};
use log::{debug, warn};
use std::{
    fs,
    path::Path,
    time::{Duration, Instant},
};

const INJECTION_MARKER: &str = "/data/adb/tricky_store/engine/";
const STOP_BUDGET: Duration = Duration::from_secs(8);
const KILL_BUDGET: Duration = Duration::from_secs(2);
const KEYSTORE_RESTART_BUDGET: Duration = Duration::from_secs(24);
const KEYSTORE_ATTEMPT_BUDGET: Duration = Duration::from_secs(8);
const POLL_STEP_MS: u64 = 250;

/// Kill every process left behind by the previous run of the bundled scripts.
///
/// Processes are identified by the full engine-path predicate, never by a
/// mutable comm name. The caller must not kill by process group because the
/// scripts detach into init's group.
pub fn stop_previous_run() {
    if let Err(error) = stop_engine_processes() {
        warn!("failed to stop previous engine run: {error:#}");
    }
}

pub fn stop_engine_processes() -> Result<()> {
    for attempt in 1..=2 {
        let targets = collect_engine_pids();
        if targets.is_empty() {
            return Ok(());
        }
        debug!(
            "stopping {} engine process(es), attempt {attempt}: {targets:?}",
            targets.len()
        );
        for &pid in &targets {
            if is_engine_pid(pid) {
                send_signal(pid, libc::SIGTERM);
            }
        }
        wait_for_no_engine_processes(STOP_BUDGET);

        let survivors = collect_engine_pids();
        if survivors.is_empty() {
            return Ok(());
        }
        for &pid in &survivors {
            if is_engine_pid(pid) {
                send_signal(pid, libc::SIGKILL);
            }
        }
        wait_for_no_engine_processes(KILL_BUDGET);
    }

    let remaining = collect_engine_pids();
    if remaining.is_empty() {
        Ok(())
    } else {
        bail!("OMK/TA 引擎进程在强制终止后仍存活: {remaining:?}");
    }
}

fn wait_for_no_engine_processes(budget: Duration) {
    let deadline = Instant::now() + budget;
    while Instant::now() < deadline {
        if collect_engine_pids().is_empty() {
            return;
        }
        std::thread::sleep(Duration::from_millis(POLL_STEP_MS));
    }
}

pub fn collect_engine_pids() -> Vec<i32> {
    let self_pid = std::process::id().min(i32::MAX as u32) as i32;
    proc_pids()
        .into_iter()
        .filter(|&pid| pid != self_pid && is_engine_pid(pid))
        .collect()
}

fn is_engine_pid(pid: i32) -> bool {
    if proc_is_dead(pid) {
        return false;
    }
    let cmdline = proc_bytes(pid, "cmdline").map_or_else(String::new, |bytes| {
        String::from_utf8_lossy(&bytes).into_owned()
    });
    let comm = proc_text(pid, "comm").unwrap_or_default();
    let exe = proc_link(pid, "exe").unwrap_or_default();
    let cwd = proc_link(pid, "cwd").unwrap_or_default();
    crate::engine_process::is_engine_process(&cmdline, &comm, &exe, &cwd)
}

fn is_keystore2_pid(pid: i32) -> bool {
    !proc_is_dead(pid)
        && comm_of(pid).is_some_and(|comm| crate::engine_process::is_keystore2_process(&comm))
}

fn collect_keystore2_pids() -> Vec<i32> {
    proc_pids()
        .into_iter()
        .filter(|&pid| is_keystore2_pid(pid))
        .collect()
}

fn proc_is_dead(pid: i32) -> bool {
    let path = format!("/proc/{pid}/stat");
    let stat = match fs::read_to_string(&path) {
        Ok(stat) => stat,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return true,
        Err(error) => {
            debug!("cannot inspect {path}: {error}");
            return true;
        }
    };
    stat.rsplit_once(')')
        .and_then(|(_, state)| state.split_whitespace().next())
        .is_some_and(|state| matches!(state, "Z" | "X"))
}

pub fn restart_keystore2_without_injection() -> Result<()> {
    let old_pids = collect_keystore2_pids();
    if old_pids.is_empty() {
        return Ok(());
    }
    debug!("restarting keystore2 to unload OMK injection: old_pids={old_pids:?}");
    let mut host = AndroidKeystoreHost {
        started: Instant::now(),
    };
    let policy = crate::tee_keystore::RestartPolicy {
        stop_budget: STOP_BUDGET,
        kill_budget: KILL_BUDGET,
        restart_budget: KEYSTORE_RESTART_BUDGET,
        attempt_budget: KEYSTORE_ATTEMPT_BUDGET,
        verify_budget: KILL_BUDGET,
        initial_poll: Duration::from_millis(POLL_STEP_MS),
        max_poll: Duration::from_secs(2),
        max_nudges: 2,
    };
    crate::tee_keystore::restart_without_injection(&mut host, &policy)
}

struct AndroidKeystoreHost {
    started: Instant,
}

impl crate::tee_keystore::KeystoreHost for AndroidKeystoreHost {
    fn elapsed(&self) -> Duration {
        self.started.elapsed()
    }

    fn keystore_pids(&mut self) -> Vec<i32> {
        collect_keystore2_pids()
    }

    fn is_alive(&mut self, pid: i32) -> bool {
        is_keystore2_pid(pid)
    }

    fn signal(&mut self, pid: i32, signal: crate::tee_keystore::Signal) {
        let sig = match signal {
            crate::tee_keystore::Signal::Term => libc::SIGTERM,
            crate::tee_keystore::Signal::Kill => libc::SIGKILL,
        };
        send_signal(pid, sig);
    }

    fn verify(&mut self, pid: i32) -> crate::tee_keystore::VerifyState {
        if !is_keystore2_pid(pid) {
            return crate::tee_keystore::VerifyState::Died;
        }
        let maps = match fs::read_to_string(format!("/proc/{pid}/maps")) {
            Ok(maps) => maps,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                return crate::tee_keystore::VerifyState::Died;
            }
            Err(error) => {
                return crate::tee_keystore::VerifyState::Unreadable(format!(
                    "读取新 keystore2({pid}) 的映射失败: {error}"
                ));
            }
        };
        if crate::engine_process::contains_engine_path(&maps)
            || Path::new("/data/adb/omk/injector.payload").exists()
        {
            return crate::tee_keystore::VerifyState::Injected;
        }
        if !collect_engine_pids().is_empty() {
            return crate::tee_keystore::VerifyState::EngineRunning;
        }
        crate::tee_keystore::VerifyState::Clean
    }

    fn nudge_init(&mut self) -> bool {
        match std::process::Command::new("/system/bin/setprop")
            .args(["ctl.restart", "keystore2"])
            .stdin(std::process::Stdio::null())
            .stdout(std::process::Stdio::null())
            .stderr(std::process::Stdio::null())
            .status()
        {
            Ok(status) if status.success() => true,
            Ok(status) => {
                debug!("keystore2 restart nudge exited with {status}");
                false
            }
            Err(error) => {
                warn!("failed to request keystore2 restart: {error}");
                false
            }
        }
    }

    fn sleep(&mut self, duration: Duration) {
        std::thread::sleep(duration);
    }
}

fn send_signal(pid: i32, sig: i32) {
    // SAFETY: libc::kill accepts two integers and dereferences no pointers.
    if unsafe { libc::kill(pid, sig) } != 0 {
        let error = std::io::Error::last_os_error();
        if error.raw_os_error() != Some(libc::ESRCH) {
            warn!("failed to signal pid {pid} with {sig}: {error}");
        }
    }
}

fn proc_pids() -> Vec<i32> {
    let entries = match fs::read_dir("/proc") {
        Ok(entries) => entries,
        Err(error) => {
            warn!("cannot enumerate /proc: {error}");
            return Vec::new();
        }
    };
    let mut out = Vec::new();
    for entry in entries {
        let entry = match entry {
            Ok(entry) => entry,
            Err(error) => {
                debug!("cannot read one /proc entry: {error}");
                continue;
            }
        };
        let file_name = entry.file_name();
        if let Some(pid) = file_name.to_str().and_then(|text| text.parse::<i32>().ok()) {
            out.push(pid);
        }
    }
    out
}

fn proc_bytes(pid: i32, name: &str) -> Option<Vec<u8>> {
    let path = format!("/proc/{pid}/{name}");
    match fs::read(&path) {
        Ok(bytes) => Some(bytes),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => None,
        Err(error) => {
            debug!("cannot read {path}: {error}");
            None
        }
    }
}

fn proc_text(pid: i32, name: &str) -> Option<String> {
    let path = format!("/proc/{pid}/{name}");
    match fs::read_to_string(&path) {
        Ok(text) => Some(text.trim().to_string()),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => None,
        Err(error) => {
            debug!("cannot read {path}: {error}");
            None
        }
    }
}

fn proc_link(pid: i32, name: &str) -> Option<String> {
    let path = format!("/proc/{pid}/{name}");
    match fs::read_link(&path) {
        Ok(target) => Some(target.to_string_lossy().into_owned()),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => None,
        Err(error) => {
            debug!("cannot read {path}: {error}");
            None
        }
    }
}

fn comm_of(pid: i32) -> Option<String> {
    proc_text(pid, "comm")
}

fn pids_by_comm(name: &str) -> Vec<i32> {
    proc_pids()
        .into_iter()
        .filter(|&pid| comm_of(pid).is_some_and(|comm| comm == name))
        .collect()
}

pub fn pid_by_comm(name: &str) -> Option<i32> {
    pids_by_comm(name).into_iter().next()
}

pub fn wait_for_comm(name: &str, budget: Duration) -> Option<i32> {
    let deadline = Instant::now() + budget;
    loop {
        if let Some(pid) = pid_by_comm(name) {
            return Some(pid);
        }
        if Instant::now() >= deadline {
            return None;
        }
        std::thread::sleep(Duration::from_millis(POLL_STEP_MS));
    }
}

fn injector_payload() -> String {
    match fs::read_to_string("/data/adb/omk/injector.payload") {
        Ok(payload) => payload,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => String::new(),
        Err(error) => {
            warn!("cannot read injector payload while checking injection: {error}");
            String::new()
        }
    }
}

/// Whether every live keystore2 instance carries the injected engine library.
pub fn injection_present() -> bool {
    let payload = injector_payload();
    let keystore_pids = collect_keystore2_pids();
    !keystore_pids.is_empty()
        && keystore_pids
            .into_iter()
            .all(|pid| keystore_pid_injected(pid, &payload))
}

/// Whether at least one live keystore2 instance still carries an OMK mapping.
pub fn any_keystore_injected() -> bool {
    let payload = injector_payload();
    collect_keystore2_pids()
        .into_iter()
        .any(|pid| keystore_pid_injected(pid, &payload))
}

fn keystore_pid_injected(pid: i32, payload: &str) -> bool {
    let path = format!("/proc/{pid}/maps");
    let maps = match fs::read_to_string(&path) {
        Ok(maps) => maps,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return false,
        Err(error) => {
            debug!("cannot verify keystore2({pid}) mappings: {error}");
            return false;
        }
    };
    crate::engine_process::contains_engine_path(&maps)
        || maps.contains(INJECTION_MARKER)
        || payload.lines().any(|line| {
            let mut fields = line.split_whitespace();
            fields.next().and_then(|value| value.parse::<i32>().ok()) == Some(pid)
                && fields
                    .next()
                    .is_some_and(|identity| maps.contains(identity))
        })
}

pub fn wait_for_injection(budget: Duration) -> bool {
    let deadline = Instant::now() + budget;
    loop {
        if injection_present() {
            return true;
        }
        if Instant::now() >= deadline {
            return false;
        }
        std::thread::sleep(Duration::from_millis(POLL_STEP_MS));
    }
}
