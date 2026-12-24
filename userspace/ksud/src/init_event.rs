use crate::lifecycle::{Lifecycle, Stage};
use crate::module::{ScriptWait, handle_updated_modules, prune_modules};
use crate::utils::is_safe_mode;
use crate::{
    assets, defs, ksucalls, metamodule, restorecon,
    utils::{self},
};
use anyhow::{Context, Result};
use log::{debug, error, info, warn};
use std::{path::Path, time::Instant};

fn request_fastbootd_reboot() -> bool {
    // Android init uses bootloader fastboot when dynamic partitions are disabled
    if !matches!(
        utils::getprop("ro.boot.dynamic_partitions").as_deref(),
        Some("1" | "y" | "yes" | "on" | "true")
    ) {
        info!("fastbootd rescue skipped: dynamic partitions are not enabled");
        return false;
    }

    // SAFETY: Both C strings are NUL-terminated and valid for this call
    let ret = unsafe {
        libc::__system_property_set(c"sys.powerctl".as_ptr(), c"reboot,fastboot".as_ptr())
    };
    if ret != 0 {
        warn!("failed to request fastbootd reboot ({ret}), continue normal boot");
        return false;
    }

    info!("fastbootd rescue requested, rebooting through Android init");
    true
}

pub fn on_post_fs_data() -> Result<()> {
    Lifecycle::acquire()?.run_once(Stage::PostFsData, post_fs_data)
}

/// Caller must hold the lifecycle stage lock, including during soft reboot.
pub fn post_fs_data() -> Result<bool> {
    // 挂载态（<5.10）没有内核驱动：凡是"跟驱动说话"的步骤都得跳过，否则整条
    // 模块流水线会被 UAPI 校验挡在门外（那一句是 `return Ok(())`，会静默什么都不做）。
    // 反过来，挂载态也不许铺内核态的东西（`/data/adb/ksu` 那一套）。
    let mount_state = utils::is_mount_state();

    // Decide the bootloader gate from the real property area before anything
    // rewrites it (the locked-view pass below, or a vendor overlay). Capture
    // before every early return so a stale unlocked verdict can never survive
    // into a boot that skipped this function.
    crate::boot_gate::capture();
    // Remember init's Android runtime environment for `su -c` (see su.rs).
    crate::su::capture_runtime_env();

    // Resolve a pending direct-flash transaction before any module, SELinux, or
    // SUSFS work can run. A successful rollback owns this boot and must return
    // immediately.
    if !mount_state && crate::boot_txn::on_post_fs_data()? {
        warn!("boot transaction rollback completed; skipping module startup");
        return Ok(true);
    }
    if !mount_state {
        ksucalls::recover_manager_at_boot();
        if let Err(e) = ksucalls::ensure_uapi_version_matched() {
            error!("{e:#}, skip on_post_fs_data");
            return Ok(false);
        }

        ksucalls::report_post_fs_data();

        if ksucalls::check_kernel_fastbootd() && request_fastbootd_reboot() {
            return Ok(true);
        }
    }

    utils::umask(0);

    // S-02 / R-05：挂载态 (<5.10) 依赖 Magisk/外部引擎，无法用内置探针判定，
    // 沿用原有立即伪装行为。内核路径不再在 post-fs-data 抢跑：此时引擎脚本还没
    // 启动，任何“locked”属性都缺少证明链证据。这里保持诚实解锁态，等 service
    // 脚本拉起引擎后由 on_services / boot-completed 的后台对账拿到
    // `tee_ready_for_bootstate()` 肯定证据再整体应用锁定视图；失败/超时回退。
    if mount_state {
        crate::bootstate::apply_locked_view();
    } else if crate::bootstate::apply_if_ready() {
        info!("bootstate: TEE evidence already ready at post-fs-data; locked view applied");
    } else {
        info!(
            "bootstate: keeping honest unlocked view until the TEE engine, injection, keybox route and OMK copy are ready"
        );
    }

    // Re-assert the KernelSU-compatibility daemon links before anything else
    // touches the module tree. Zygisk Next / ReZygisk identify the root
    // implementation by probing the *official* daemon paths, so the mirror must
    // exist before the first module script (ZN's own included) is executed.
    if let Err(e) = utils::refresh_daemon_links() {
        warn!("refresh daemon links failed: {e}");
    }

    // Clear all temporary module configs early
    if let Err(e) = crate::module_config::clear_all_temp_configs() {
        warn!("clear temp configs failed: {e}");
    }

    if let Err(error) = catch_bootlog("logcat", &["logcat", "-b", "all"]) {
        warn!("logcat boot-log capture failed: {error:#}");
    }
    if let Err(error) = catch_bootlog("dmesg", &["dmesg", "-w", "-r"]) {
        warn!("dmesg boot-log capture failed: {error:#}");
    }

    if utils::foreign_magisk_owns_modules() {
        warn!("Mount state with Magisk: skip post-fs-data!");
        return Ok(true);
    }
    if utils::has_magisk_installed() {
        warn!("Leftover Magisk traces found on a kernel-state device; ignoring them");
    }

    let safe_mode = crate::utils::is_safe_mode();

    if safe_mode {
        // we should still ensure module directory exists in safe mode
        // because we may need to operate the module dir in safe mode
        warn!("safe mode, skip common post-fs-data.d scripts");
    } else {
        // Common scripts have their own budget; module preparation below must
        // not consume the wait budget for module post-fs-data scripts.
        let wait = ScriptWait::Until(Instant::now() + defs::BOOT_STAGE_TIMEOUT);
        if let Err(e) = crate::module::exec_common_scripts("post-fs-data.d", wait) {
            warn!("exec common post-fs-data scripts failed: {e}");
        }
    }

    let module_dir = defs::MODULE_DIR;

    assets::ensure_binaries(true).with_context(|| "Failed to extract bin assets")?;

    let module_mutation_lock = crate::module::lock_install_mutations()?;
    // Safe mode must disable the installed modules even if recovery needs
    // manual intervention. The mutation lock is already held.
    if safe_mode {
        warn!("safe mode, skip post-fs-data scripts and disable all modules!");
        if let Err(e) = crate::module::disable_all_modules() {
            warn!("disable all modules failed: {e}");
        }
        return Ok(true);
    }
    crate::module::recover_install_guards()
        .context("install recovery failed; refusing partial module startup")?;
    crate::hot_install::clean_trash();

    // Clear Zygisk Next's failure leftovers (disable + .abort_msg) so that a
    // failed daemon start on a previous boot cannot keep Zygisk disabled here.
    // Runs before the module set is enumerated / the preinit rc is refreshed.
    crate::module::clear_zygisk_failure_markers();

    if let Err(e) = handle_updated_modules() {
        warn!("handle updated modules failed: {e}");
    }

    #[cfg(kmi_module_bundle)]
    if !mount_state
        && !ksucalls::is_late_load()
        && let Err(e) = crate::kmi_modules::prepare_first_boot()
    {
        warn!("KMI bundle preparation deferred: {e:#}");
    }

    if let Err(e) = prune_modules() {
        warn!("prune modules failed: {e}");
    }

    // Install/refresh the modules this xudc build bundles (the TEE engine and
    // the TA-enhancement module) before the module set is enumerated below.
    // They land in the normal module dir, so sepolicy, preinit and the
    // post-fs-data scripts all see them on the very boot they were installed.
    // Kernel state only: in mount state Magisk owns /data/adb/modules. A
    // failure is logged and must never abort the boot.
    if !mount_state {
        match crate::builtin::install_builtin_modules() {
            Ok(()) => info!("built-in modules ready"),
            Err(e) => warn!("install built-in modules failed: {e:#}"),
        }
    }

    // SUSFS 的可加载内核模块。这条路径才是绝大多数设备走的那条：刷了带 kernelsu.ko
    // 的 boot 镜像，模块由 init 加载，ksud 只跑 post-fs-data —— 没人在那里调
    // late-load，所以 susfs .ko 必须在这里也接一次。它自己会先看 /proc/susfs_path，
    // 已经装过就跳过；装不上只记日志，绝不影响 root。
    if !mount_state {
        crate::late_load::load_susfs_lkm_for_current_kmi();
        // Provision only after the optional provider has been loaded.
        #[cfg(target_arch = "aarch64")]
        crate::susfs::provision_baseline();
    }

    // Refresh /metadata/watchdog/ksu/{modules.rc,preinit/} so the next boot's kernel hook sees the
    // current module set. Acts as a safety net when state was changed outside
    // of ksud's normal mutation commands.
    // 内核态专有：这个文件是给 KSU 内核 hook 读的，挂载态既没有内核 hook，
    // 也不该铺 `ksu` 名字的东西。
    if !mount_state && let Err(e) = crate::module::regenerate_preinit() {
        warn!("regenerate preinit failed: {e:#}");
    }

    drop(module_mutation_lock);

    if let Err(e) = restorecon::restorecon() {
        warn!("restorecon failed: {e}");
    }

    // load sepolicy.rule
    if crate::module::load_sepolicy_rule().is_err() {
        warn!("load sepolicy.rule failed");
    }

    if let Err(e) = crate::builtin::load_sepolicy_rules() {
        warn!("load built-in sepolicy rules failed: {e}");
    }

    if let Err(e) = crate::profile::apply_sepolies() {
        warn!("apply root profile sepolicy failed: {e}");
    }

    crate::feature::init_forced_features();

    // load feature config
    if is_safe_mode() {
        warn!("safe mode, skip load feature config");
    } else if let Err(e) = crate::feature::init_features() {
        warn!("init features failed: {e}");
    }

    // Start the module script budget only once preparation is complete. Asset
    // extraction, updates and policy setup can exceed the budget on a fresh
    // boot; an expired deadline launches scripts without waiting, racing mount
    // against the files those scripts prepare.
    let wait = ScriptWait::Until(Instant::now() + defs::BOOT_STAGE_TIMEOUT);

    // execute metamodule post-fs-data script first (priority)
    if let Err(e) = metamodule::exec_stage_script("post-fs-data", wait) {
        warn!("exec metamodule post-fs-data script failed: {e}");
    }

    // exec modules post-fs-data scripts
    if let Err(e) = crate::module::exec_stage_script("post-fs-data", wait) {
        warn!("exec post-fs-data scripts failed: {e}");
    }

    // The bundled engine and the enhancement tree are not modules any more: their
    // stage scripts run from /data/adb/ksu/builtin after the user modules, which is
    // exactly where they ran when they still were modules.
    if let Err(e) = crate::builtin::exec_stage_script("post-fs-data", wait) {
        warn!("exec built-in post-fs-data scripts failed: {e}");
    }

    // load system.prop
    if let Err(e) = crate::module::load_system_prop() {
        warn!("load system.prop failed: {e}");
    }

    if let Err(e) = mount_modules(module_dir) {
        warn!("mount modules failed: {e}");
    }

    run_stage("post-mount", wait);

    std::env::set_current_dir("/").with_context(|| "failed to chdir to /")?;

    #[cfg(kmi_module_bundle)]
    if !mount_state && !ksucalls::is_late_load() {
        crate::kmi_modules::mark_boot_ready();
    }

    Ok(true)
}

/// Use the same mounting provider for boot and late-load. Never fall back
/// after a provider fails: it may already have mounted part of the tree.
pub fn mount_modules(module_dir: &str) -> Result<()> {
    if metamodule::active_mount_provider() {
        metamodule::exec_mount_script(module_dir)
    } else {
        if metamodule::has_metamodule() {
            warn!(
                "metamodule present but not usable (disabled or missing metamount.sh); using built-in magic mount"
            );
        }
        mount_modules_magic_fallback()
    }
}

/// 没有 metamodule 时的兜底：用内置 magic mount 引擎把 `/data/adb/modules/*` 映射到真实根
/// （Magisk 同款算法，见 `magic_mount.rs`）。
///
/// 挂上之后要做两件事，缺一不可：
/// 1. 把**每个真实树挂载点**登记进内核的 try-umount 表；
/// 2. 通知内核"模块已挂载"。
///
/// 第 1 步以前只有 metamodule 的 mount 脚本在做（`xudc umount add`），走的这条内置兜底
/// 路径没有脚本，于是内核 `kernel_umount` 在 setuid 时遍历的是一张空表 —— 非 root 应用
/// 永远不会被卸载掉这些 bind，模块挂了等于没做到"只对 root 可见"。
#[cfg(target_os = "android")]
fn mount_modules_magic_fallback() -> Result<()> {
    // MNT_DETACH：允许 busy / 有嵌套挂载时惰性 detach，与 `xudc umount add --flags 2` 同义。
    // 常量放在函数第一条语句之前：clippy::items_after_statements 不允许在语句之后再写 item。
    const MNT_DETACH: u32 = 2;

    let outcome = crate::magic_mount::mount_modules(Path::new(defs::MAGIC_WORK_DIR))?;
    if outcome.modules.is_empty() {
        info!("magic mount: 没有需要挂载的模块");
        return Ok(());
    }
    info!(
        "magic mount: 已挂载 {} 个模块: {}",
        outcome.modules.len(),
        outcome.modules.join(", ")
    );
    let mut failed = 0usize;
    for point in &outcome.mount_points {
        let path = point.to_string_lossy();
        match ksucalls::umount_list_add(&path, MNT_DETACH) {
            Ok(()) => {}
            Err(e) if is_already_registered(&e) => {
                debug!("magic mount: {path} 已经在 try-umount 表里");
            }
            Err(e) => {
                failed += 1;
                warn!("magic mount: 把 {path} 登记进 try-umount 表失败: {e}");
            }
        }
    }
    if failed > 0 {
        warn!("magic mount: {failed} 个挂载点没能登记，这些模块对非 root 应用不会被卸载");
    }
    ksucalls::report_module_mounted();
    Ok(())
}

/// 内核 `add_try_umount` 对已登记的同一路径返回 `-EEXIST`，`ksuctl` 会把它转成错误串。
/// 重复登记不是失败：表里已经有这个路径，正是我们要的状态。
#[cfg(target_os = "android")]
fn is_already_registered(e: &anyhow::Error) -> bool {
    let text = format!("{e:#}").to_ascii_lowercase();
    text.contains("file exists") || text.contains("eexist")
}

#[cfg(not(target_os = "android"))]
fn mount_modules_magic_fallback() -> Result<()> {
    Ok(())
}

pub fn run_stage(stage: &str, wait: ScriptWait) {
    utils::umask(0);
    if crate::module::module_startup_blocked() {
        warn!(
            "module startup blocked for this boot after install recovery failure; skipping {stage}"
        );
        return;
    }

    // 安全闸门：只有真正解锁（flash.locked=0 + verifiedbootstate=orange/red +
    // vbmeta=unlocked）才允许引擎表运行；未解锁（含免解/环境隐藏TEE/临时）时
    // 所有引擎关闭，SUSFS 不在引擎表里、不受影响。
    if stage == "service" && !crate::boot_gate::engines_allowed() {
        info!("bootloader gate: locked -> engine table disabled (SUSFS unaffected)");
    }

    // 「引擎强制拉起」：内置 TEE 引擎是纯用户态 ptrace 注入，不是内核模块，不属于
    // "安全模式里不许加载模块"那条禁令；真正由 Magisk 接管模块的挂载态设备也走这里
    // （内置引擎本来就会让外部副本让位）。所以 service 阶段只要引擎开关是开的、载荷
    // 确定可执行，就在安全模式 / 挂载态 Magisk 时直接拉起 —— 不再要求 force-boot 标记。
    //
    // 2026-12-25：这里只认 `foreign_magisk_owns_modules()`（挂载态 + 真 Magisk），
    // 不再认 `has_magisk_installed()`。内核态设备上遗留的 `/data/adb/magisk*` 残留
    // 过去会命中此分支并在拉起内置引擎后直接 return，导致所有用户模块的 service.sh
    // 整轮被跳过（与 post-fs-data 的 31479 修复口径不一致）。
    //
    // 未命中闸门时走下面的正常路径（`builtin::exec_stage_script("service")`）；
    // 这里不能重复拉一次：`start_tee_engine` 会先停掉上一轮再起，紧接着的
    // exec_stage_script 又会拉一份，结果是两份 supervisor 互相打架。
    if stage == "service"
        && crate::builtin::tee_engine_enabled()
        && crate::boot_gate::engines_allowed()
        && (utils::foreign_magisk_owns_modules() || utils::is_safe_mode())
    {
        match crate::builtin::engine_executable() {
            Ok(()) => {
                warn!(
                    "service stage gated (magisk/safe-mode): force-starting the bundled TEE engine"
                );
                match crate::builtin::start_tee_engine(false) {
                    Ok(report) => info!(
                        "forced engine start: pid={} injected={}",
                        report.engine_pid, report.injected
                    ),
                    Err(error) => warn!("forced engine start failed: {error:#}"),
                }
            }
            Err(error) => {
                warn!("bundled TEE engine not executable, skip forced start: {error:#}");
            }
        }
        return;
    }

    if crate::utils::is_safe_mode() {
        warn!("safe mode, skip {stage} scripts");
        return;
    }

    if utils::foreign_magisk_owns_modules() {
        warn!("Mount state with Magisk: skip {stage}");
        return;
    }

    if let Err(e) = crate::module::exec_common_scripts(&format!("{stage}.d"), wait) {
        warn!("Failed to exec common {stage} scripts: {e}");
    }

    // execute metamodule stage script first (priority)
    if let Err(e) = metamodule::exec_stage_script(stage, wait) {
        warn!("Failed to exec metamodule {stage} script: {e}");
    }

    // execute regular modules stage scripts
    if let Err(e) = crate::module::exec_stage_script(stage, wait) {
        warn!("Failed to exec {stage} scripts: {e}");
    }

    // built-in trees run after the modules at the same stage
    if let Err(e) = crate::builtin::exec_stage_script(stage, wait) {
        warn!("Failed to exec built-in {stage} scripts: {e}");
    }
}

pub fn on_services() -> Result<()> {
    let lifecycle = Lifecycle::acquire()?;
    if let Err(e) = ksucalls::ensure_uapi_version_matched() {
        error!("{e:#}, skip on_services");
        return Ok(());
    }

    lifecycle.run_services(ksucalls::report_services, || {
        info!("on_services triggered!");
        run_stage("service", ScriptWait::NoWait);
        // R-05：service 脚本已异步拉起引擎；立刻派生后台对账，通常能在
        // boot-completed 之前拿到证据并切换 locked 视图，同时不阻塞服务阶段。
        if !utils::is_mount_state() && crate::bootstate::should_spoof() {
            crate::bootstate::spawn_sync_after_boot(45);
        }
        Ok(())
    })
}

pub fn on_boot_completed() -> Result<()> {
    let lifecycle = Lifecycle::acquire()?;
    lifecycle.run_once(Stage::BootCompleted, || {
        run_boot_completed(!lifecycle.is_soft_reboot(), &lifecycle)
    })
}

// The persisted lifecycle origin applies to init hooks as well as the explicit
// soft-reboot caller. Both must skip boot transaction commit in that cycle.
fn run_boot_completed(commit_boot_txn: bool, lifecycle: &Lifecycle) -> Result<bool> {
    if utils::getprop("sys.boot_completed").is_none_or(|value| value.trim() != "1") {
        warn!("Android has not completed boot; keeping module boot guards armed");
        return Ok(false);
    }
    // 检测器会读 dmesg/logcat 里的 boot 期 avc:/root 痕迹。清洗必须在下面
    // 任何 early return（尤其是 UAPI 不匹配 —— 只升级管理器、内核还是旧版时
    // 必走这条）之前启动，否则 boot 期残留的 u:r:xecpro 拒绝记录会一直留着。
    crate::bootlog_scrub::spawn();

    // 挂载态没有内核驱动：boot 事务与 UAPI 校验都跳过，但 boot-completed 阶段
    // 脚本必须照跑（模块靠它收尾）。
    let mount_state = utils::is_mount_state();
    let mut boot_txn_committed = true;
    #[cfg(kmi_module_bundle)]
    let mut install_kmi_manager = false;
    if !mount_state {
        if commit_boot_txn {
            // 拆成"先取结果、再判 Err"两步：写成 `if commit_boot_txn { if let Err(..) }`
            // 会被 clippy::collapsible_if 判为可合并，而 let-chain 依赖更新的 edition，
            // 这里用中间绑定保持语义不变且不触发该 lint。
            let committed = crate::boot_txn::commit_boot_success();
            #[cfg(kmi_module_bundle)]
            {
                install_kmi_manager = committed.is_ok();
            }
            if let Err(e) = committed {
                // Keep the failed transaction armed for rollback, but still
                // deliver the lifecycle hook to modules already started.
                error!("boot transaction commit failed: {e:#}; transaction remains pending");
                boot_txn_committed = false;
            }
        }

        ksucalls::recover_manager_at_boot();
        ksucalls::finish_manager_recovery();
        if let Err(e) = ksucalls::ensure_uapi_version_matched() {
            error!("{e:#}, skip on_boot_completed");
            return Ok(false);
        }

        ksucalls::report_boot_complete();

        // 开机完成后对账：后台进程等待引擎启动（有界 45s），就绪则保持/恢复
        // locked 视图，失败则回退诚实解锁态；不阻塞 boot-completed 脚本。
        crate::bootstate::spawn_sync_after_boot(45);
    }
    info!("on_boot_completed triggered!");

    crate::preinit::on_boot_completed();

    // 隐身入口守卫开机自启：配置在就拉起（失败不影响启动流程）。
    if let Err(e) = crate::stealth::on_boot() {
        error!("stealth entrance: {e:#}");
    }

    lifecycle.run_once(Stage::BootCompletedScripts, || {
        run_stage("boot-completed", ScriptWait::NoWait);
        Ok(true)
    })?;

    #[cfg(kmi_module_bundle)]
    if install_kmi_manager && !ksucalls::is_late_load() {
        crate::kmi_modules::on_boot_completed();
    }
    // Leave finalization retryable after a failed transaction commit. The
    // independent script receipt prevents that retry from launching scripts twice.
    Ok(boot_txn_committed)
}

// A collector is provisional until its private log rotation is published. If
// publication fails, stop its whole process group before reaping the leader.
struct PendingBootlog {
    child: std::process::Child,
    committed: bool,
}

impl Drop for PendingBootlog {
    fn drop(&mut self) {
        if self.committed {
            return;
        }
        let group_stopped = libc::pid_t::try_from(self.child.id()).is_ok_and(|group| {
            // SAFETY: Command::process_group(0) created a group led by this
            // unreaped child, whose PID cannot be reused before wait().
            unsafe { libc::kill(-group, libc::SIGKILL) == 0 }
        });
        if !group_stopped
            && let Err(error) = self.child.kill()
            && error.raw_os_error() != Some(libc::ESRCH)
        {
            warn!("failed to stop unpublished boot-log collector: {error}");
        }
        if let Err(error) = self.child.wait() {
            warn!("failed to reap unpublished boot-log collector: {error}");
        }
    }
}

fn catch_bootlog(logname: &str, command: &[&str]) -> Result<()> {
    use std::os::unix::process::CommandExt;
    use std::process::Stdio;

    let mut args = vec!["-s", "9", defs::BOOTLOG_TIMEOUT];
    args.extend_from_slice(command);
    // timeout -s 9 30s logcat > boot.log
    let mut collector =
        crate::private_bootlog::start_rotated(Path::new(defs::LOG_DIR), logname, |bootlog| {
            let child = unsafe {
                std::process::Command::new("timeout")
                    .process_group(0)
                    .pre_exec(|| {
                        utils::switch_cgroups();
                        Ok(())
                    })
                    .args(args)
                    .stdout(Stdio::from(bootlog))
                    .spawn()?
            };
            Ok(PendingBootlog {
                child,
                committed: false,
            })
        })
        .with_context(|| format!("failed to start private {logname} boot-log capture"))?;
    collector.committed = true;
    Ok(())
}
