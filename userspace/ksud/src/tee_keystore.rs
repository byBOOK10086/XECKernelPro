use anyhow::{Result, anyhow, bail};
use log::warn;
use std::time::Duration;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Signal {
    Term,
    Kill,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum VerifyState {
    Clean,
    Died,
    Injected,
    EngineRunning,
    Unreadable(String),
}

pub trait KeystoreHost {
    fn elapsed(&self) -> Duration;
    fn keystore_pids(&mut self) -> Vec<i32>;
    fn is_alive(&mut self, pid: i32) -> bool;
    fn signal(&mut self, pid: i32, signal: Signal);
    fn verify(&mut self, pid: i32) -> VerifyState;
    fn nudge_init(&mut self) -> bool;
    fn sleep(&mut self, duration: Duration);
}

#[derive(Debug, Clone, Copy)]
pub struct RestartPolicy {
    pub stop_budget: Duration,
    pub kill_budget: Duration,
    pub restart_budget: Duration,
    pub attempt_budget: Duration,
    pub verify_budget: Duration,
    pub initial_poll: Duration,
    pub max_poll: Duration,
    pub max_nudges: usize,
}

#[derive(Debug, Clone)]
pub struct Backoff {
    next: Duration,
    max: Duration,
}

impl Backoff {
    pub const fn new(initial: Duration, max: Duration) -> Self {
        Self { next: initial, max }
    }

    pub const fn reset(&mut self, initial: Duration) {
        self.next = initial;
    }

    pub fn next_delay(&mut self) -> Duration {
        let delay = self.next.min(self.max);
        self.next = self.next.saturating_mul(2).min(self.max);
        delay
    }
}

fn wait_until<H, F>(host: &mut H, deadline: Duration, backoff: &mut Backoff, mut ready: F) -> bool
where
    H: KeystoreHost,
    F: FnMut(&mut H) -> bool,
{
    loop {
        if ready(host) {
            return true;
        }
        let now = host.elapsed();
        if now >= deadline {
            return false;
        }
        let delay = backoff.next_delay().min(deadline.saturating_sub(now));
        if delay.is_zero() {
            return false;
        }
        host.sleep(delay);
    }
}

fn verify_new<H: KeystoreHost>(
    host: &mut H,
    pid: i32,
    policy: &RestartPolicy,
    backoff: &mut Backoff,
) -> VerifyState {
    let deadline = host.elapsed() + policy.verify_budget;
    loop {
        let state = host.verify(pid);
        if state != VerifyState::Clean {
            return state;
        }
        let now = host.elapsed();
        if now >= deadline {
            return VerifyState::Clean;
        }
        let delay = backoff.next_delay().min(deadline.saturating_sub(now));
        if delay.is_zero() {
            return VerifyState::Clean;
        }
        host.sleep(delay);
    }
}

/// Restart keystore2 without leaving an injected mapping behind.
///
/// Old processes get a bounded SIGTERM grace period, then bounded SIGKILL
/// retries. Replacement startup is polled with exponential backoff and nudged
/// through Android init when it stalls; a replacement that dies during the
/// stability window is retried within the same total budget.
///
/// # Errors
///
/// Returns an error when the old process cannot be stopped, no clean
/// replacement starts before the retry budget is exhausted, or the replacement
/// is still injected or accompanied by a respawned engine process.
pub fn restart_without_injection<H: KeystoreHost>(
    host: &mut H,
    policy: &RestartPolicy,
) -> Result<()> {
    let old_pids = host.keystore_pids();
    if old_pids.is_empty() {
        return Ok(());
    }
    for pid in &old_pids {
        if host.is_alive(*pid) {
            host.signal(*pid, Signal::Term);
        }
    }

    let mut backoff = Backoff::new(policy.initial_poll, policy.max_poll);
    let stop_deadline = host.elapsed() + policy.stop_budget;
    let stopped = wait_until(host, stop_deadline, &mut backoff, |host| {
        old_pids.iter().all(|&pid| !host.is_alive(pid))
    });
    if !stopped {
        let kill_deadline = host.elapsed() + policy.kill_budget;
        loop {
            let alive: Vec<i32> = old_pids
                .iter()
                .copied()
                .filter(|&pid| host.is_alive(pid))
                .collect();
            if alive.is_empty() {
                break;
            }
            for &pid in &alive {
                host.signal(pid, Signal::Kill);
            }
            let now = host.elapsed();
            if now >= kill_deadline {
                bail!("旧 keystore2 进程在 SIGKILL 重试后仍未退出: {alive:?}");
            }
            let delay = backoff.next_delay().min(kill_deadline.saturating_sub(now));
            if delay.is_zero() {
                bail!("旧 keystore2 进程在 SIGKILL 重试后仍未退出: {alive:?}");
            }
            host.sleep(delay);
        }
    }

    let mut seen = old_pids;
    let restart_deadline = host.elapsed() + policy.restart_budget;
    let mut nudges = 0_usize;
    let mut last_failure = "keystore2 未由 Android init 重新拉起";
    loop {
        let attempt_deadline = (host.elapsed() + policy.attempt_budget).min(restart_deadline);
        backoff.reset(policy.initial_poll);
        let mut pending_error: Option<anyhow::Error> = None;
        let mut clean = false;
        let mut died = false;
        loop {
            if let Some(pid) = host
                .keystore_pids()
                .into_iter()
                .find(|pid| !seen.contains(pid))
            {
                match verify_new(host, pid, policy, &mut backoff) {
                    VerifyState::Clean => {
                        clean = true;
                        break;
                    }
                    VerifyState::Died => {
                        seen.push(pid);
                        died = true;
                        break;
                    }
                    VerifyState::Injected => {
                        pending_error = Some(anyhow!("新 keystore2 进程仍被 OMK 注入"));
                        break;
                    }
                    VerifyState::EngineRunning => {
                        pending_error = Some(anyhow!("keystore2 重启后检测到 OMK 进程重新拉起"));
                        break;
                    }
                    VerifyState::Unreadable(message) => {
                        pending_error = Some(anyhow!(message));
                        break;
                    }
                }
            }
            let now = host.elapsed();
            if now >= attempt_deadline {
                break;
            }
            let delay = backoff
                .next_delay()
                .min(attempt_deadline.saturating_sub(now));
            if delay.is_zero() {
                break;
            }
            host.sleep(delay);
        }
        if clean {
            return Ok(());
        }
        if let Some(error) = pending_error {
            return Err(error);
        }
        if died {
            last_failure = "新 keystore2 进程在关闭 OMK 后未保持运行";
        }
        if host.elapsed() >= restart_deadline || nudges >= policy.max_nudges {
            bail!(
                "{last_failure}（重启预算 {} 秒，已重试 {nudges} 次启动）",
                policy.restart_budget.as_secs()
            );
        }
        nudges += 1;
        if !host.nudge_init() {
            warn!("failed to nudge Android init to restart keystore2 (retry {nudges})");
        }
    }
}

#[cfg(test)]
mod tests {
    use super::{
        Backoff, KeystoreHost, RestartPolicy, Signal, VerifyState, restart_without_injection,
    };
    use std::{
        collections::{HashMap, VecDeque},
        time::Duration,
    };

    #[derive(Default)]
    struct FakeHost {
        clock: Duration,
        pids: Vec<i32>,
        sigterm_works: bool,
        sigkill_works: bool,
        signals: Vec<(i32, Signal)>,
        verify_scripts: HashMap<i32, VecDeque<VerifyState>>,
        nudges: usize,
        nudge_ok: bool,
        nudge_spawns: VecDeque<Option<i32>>,
        spawn_events: Vec<(Duration, i32)>,
        sleeps: Vec<Duration>,
    }

    impl FakeHost {
        fn apply_spawn_events(&mut self) {
            let mut pending = Vec::new();
            for (at, pid) in std::mem::take(&mut self.spawn_events) {
                if at <= self.clock {
                    if !self.pids.contains(&pid) {
                        self.pids.push(pid);
                    }
                } else {
                    pending.push((at, pid));
                }
            }
            self.spawn_events = pending;
        }
    }

    impl KeystoreHost for FakeHost {
        fn elapsed(&self) -> Duration {
            self.clock
        }

        fn keystore_pids(&mut self) -> Vec<i32> {
            self.pids.clone()
        }

        fn is_alive(&mut self, pid: i32) -> bool {
            self.pids.contains(&pid)
        }

        fn signal(&mut self, pid: i32, signal: Signal) {
            self.signals.push((pid, signal));
            if signal == Signal::Term && self.sigterm_works {
                self.pids.retain(|&candidate| candidate != pid);
            }
            if signal == Signal::Kill && self.sigkill_works {
                self.pids.retain(|&candidate| candidate != pid);
            }
        }

        fn verify(&mut self, pid: i32) -> VerifyState {
            if !self.pids.contains(&pid) {
                return VerifyState::Died;
            }
            let script = self
                .verify_scripts
                .entry(pid)
                .or_insert_with(|| VecDeque::from([VerifyState::Clean]));
            if script.len() > 1 {
                script.pop_front().unwrap_or(VerifyState::Died)
            } else {
                script.front().cloned().unwrap_or(VerifyState::Died)
            }
        }

        fn nudge_init(&mut self) -> bool {
            self.nudges += 1;
            if let Some(Some(pid)) = self.nudge_spawns.pop_front()
                && !self.pids.contains(&pid)
            {
                self.pids.push(pid);
            }
            self.nudge_ok
        }

        fn sleep(&mut self, duration: Duration) {
            self.clock += duration;
            self.sleeps.push(duration);
            self.apply_spawn_events();
        }
    }

    fn policy() -> RestartPolicy {
        RestartPolicy {
            stop_budget: Duration::from_secs(8),
            kill_budget: Duration::from_secs(2),
            restart_budget: Duration::from_secs(24),
            attempt_budget: Duration::from_secs(8),
            verify_budget: Duration::from_secs(2),
            initial_poll: Duration::from_millis(250),
            max_poll: Duration::from_secs(2),
            max_nudges: 2,
        }
    }

    fn host_with_old(pid: i32) -> FakeHost {
        let mut host = FakeHost::default();
        host.pids.push(pid);
        host.sigterm_works = true;
        host.nudge_ok = true;
        host
    }

    #[test]
    fn backoff_is_bounded() {
        let mut backoff = Backoff::new(Duration::from_millis(250), Duration::from_secs(2));
        let delays: Vec<_> = (0..6).map(|_| backoff.next_delay()).collect();
        assert_eq!(
            delays,
            vec![
                Duration::from_millis(250),
                Duration::from_millis(500),
                Duration::from_secs(1),
                Duration::from_secs(2),
                Duration::from_secs(2),
                Duration::from_secs(2),
            ]
        );
    }

    #[test]
    fn replacement_spawned_by_init_is_verified_clean() {
        let mut host = host_with_old(10);
        host.verify_scripts
            .insert(11, VecDeque::from([VerifyState::Clean]));
        host.spawn_events.push((Duration::from_secs(1), 11));

        restart_without_injection(&mut host, &policy()).expect("restart");

        assert_eq!(host.nudges, 0);
        assert_eq!(host.signals, vec![(10, Signal::Term)]);
        assert!(
            host.sleeps
                .iter()
                .all(|&delay| delay <= Duration::from_secs(2))
        );
    }

    #[test]
    fn slow_init_is_nudged_after_bounded_wait() {
        let mut host = host_with_old(10);
        host.verify_scripts
            .insert(101, VecDeque::from([VerifyState::Clean]));
        host.nudge_spawns.push_back(Some(101));

        restart_without_injection(&mut host, &policy()).expect("restart");

        assert_eq!(host.nudges, 1);
        assert!(host.clock >= Duration::from_secs(8));
        assert!(host.clock <= Duration::from_secs(11));
    }

    #[test]
    fn dying_replacement_is_retried() {
        let mut host = host_with_old(10);
        host.verify_scripts
            .insert(101, VecDeque::from([VerifyState::Died]));
        host.verify_scripts
            .insert(102, VecDeque::from([VerifyState::Clean]));
        host.nudge_spawns.extend([Some(101), Some(102)]);

        restart_without_injection(&mut host, &policy()).expect("restart");

        assert_eq!(host.nudges, 2);
        assert_eq!(host.clock, Duration::from_secs(10));
    }

    #[test]
    fn stuck_old_process_fails_after_kill_retries() {
        let mut host = host_with_old(10);
        host.sigterm_works = false;
        host.sigkill_works = false;

        let error = restart_without_injection(&mut host, &policy()).expect_err("must fail");

        assert!(format!("{error:#}").contains("旧 keystore2"), "{error:#}");
        let kills = host
            .signals
            .iter()
            .filter(|(_, signal)| *signal == Signal::Kill)
            .count();
        assert!(kills >= 2, "kills={kills}");
        assert_eq!(host.clock, Duration::from_secs(10));
    }

    #[test]
    fn injected_replacement_fails_immediately() {
        let mut host = host_with_old(10);
        host.verify_scripts
            .insert(101, VecDeque::from([VerifyState::Injected]));
        host.nudge_spawns.push_back(Some(101));

        let error = restart_without_injection(&mut host, &policy()).expect_err("must fail");

        assert!(format!("{error:#}").contains("仍被 OMK 注入"), "{error:#}");
        assert_eq!(host.nudges, 1);
        assert_eq!(host.clock, Duration::from_secs(8));
    }

    #[test]
    fn respawned_engine_fails_immediately() {
        let mut host = host_with_old(10);
        host.verify_scripts
            .insert(101, VecDeque::from([VerifyState::EngineRunning]));
        host.nudge_spawns.push_back(Some(101));

        let error = restart_without_injection(&mut host, &policy()).expect_err("must fail");

        assert!(
            format!("{error:#}").contains("OMK 进程重新拉起"),
            "{error:#}"
        );
        assert_eq!(host.nudges, 1);
    }

    #[test]
    fn unreadable_maps_fails_with_context() {
        let mut host = host_with_old(10);
        host.verify_scripts.insert(
            101,
            VecDeque::from([VerifyState::Unreadable(
                "读取新 keystore2(101) 的映射失败: permission denied".to_string(),
            )]),
        );
        host.nudge_spawns.push_back(Some(101));

        let error = restart_without_injection(&mut host, &policy()).expect_err("must fail");

        assert!(
            format!("{error:#}").contains("读取新 keystore2"),
            "{error:#}"
        );
    }

    #[test]
    fn repeated_deaths_stop_after_retry_limit() {
        let mut host = host_with_old(10);
        host.verify_scripts
            .insert(101, VecDeque::from([VerifyState::Died]));
        host.verify_scripts
            .insert(102, VecDeque::from([VerifyState::Died]));
        host.nudge_spawns.extend([Some(101), Some(102)]);

        let error = restart_without_injection(&mut host, &policy()).expect_err("must fail");

        assert!(format!("{error:#}").contains("未保持运行"), "{error:#}");
        assert_eq!(host.nudges, 2);
        assert_eq!(host.clock, Duration::from_secs(8));
    }

    #[test]
    fn unresponsive_init_uses_whole_budget_then_fails() {
        let mut host = host_with_old(10);
        host.nudge_ok = false;

        let error = restart_without_injection(&mut host, &policy()).expect_err("must fail");

        let text = format!("{error:#}");
        assert!(text.contains("未由 Android init 重新拉起"), "{text}");
        assert!(text.contains("24 秒"), "{text}");
        assert_eq!(host.nudges, 2);
        assert_eq!(host.clock, Duration::from_secs(24));
    }
}
