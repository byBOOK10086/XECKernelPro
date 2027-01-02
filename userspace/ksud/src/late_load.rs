use anyhow::{Context, Result};
use log::{info, warn};
use rustix::cstr;
use std::os::unix::fs::PermissionsExt;
use std::{process::Command, time::Instant};

use crate::lifecycle::{self, Lifecycle, Restart, Stage};
use crate::module::{ScriptWait, handle_updated_modules, prune_modules};
use crate::{assets, defs, init_event, restorecon, utils};

fn dump_process_info(label: &str) {
    use rustix::process::{getgid, getgroups, getpid, getuid};

    let pid = getpid().as_raw_nonzero();
    let uid = getuid().as_raw();
    let gid = getgid().as_raw();
    let groups: Vec<String> = getgroups()
        .unwrap_or_default()
        .iter()
        .map(|g| g.as_raw().to_string())
        .collect();
    let selinux = std::fs::read_to_string("/proc/self/attr/current")
        .unwrap_or_else(|_| "unknown".to_string());
    let seccomp = std::fs::read_to_string("/proc/self/status")
        .ok()
        .and_then(|s| {
            s.lines()
                .find(|l| l.starts_with("Seccomp:"))
                .map(|l| l.trim().to_string())
        })
        .unwrap_or_else(|| "unknown".to_string());

    info!(
        "[{label}] pid={pid}, uid={uid}, gid={gid}, groups=[{}], selinux={}, {seccomp}",
        groups.join(","),
        selinux.trim(),
    );
}

pub fn run(package_name: &String, kmi: Option<String>, allow_shell: bool) -> Result<()> {
    utils::daemonize(false)?;
    info!("late-load command triggered!");
    dump_process_info("late-load start");

    // 1. Detect the KMI once: both the KernelSU module and the optional SUSFS
    // module are embedded per KMI, so the lookup key is shared.
    let kmi = kmi.map_or_else(
        || crate::boot_patch::get_current_kmi().context("Failed to detect current KMI version"),
        Ok,
    )?;
    info!("Detected KMI: {kmi}");

    // 2. Check if KernelSU is already loaded
    if crate::ksucalls::probe_own_driver() {
        info!("Own XEC driver already loaded, skip loading ko");
    } else if ksuinit::has_kernelsu() {
        anyhow::bail!(
            "A foreign KernelSU driver is active; refusing XEC late-load or routing through it"
        );
    } else {
        // 3. Get kernelsu.ko from embedded assets
        let ko_name = format!("{kmi}_kernelsu.ko");
        let ko_data = assets::get_asset_data(&ko_name)
            .with_context(|| format!("Failed to get {ko_name} from assets"))?;

        // 4. Load kernelsu.ko from memory with manual relocation
        info!("Loading kernelsu.ko for KMI {kmi}...");
        // bundled flag is meaningless in jailbreak mode since we can't flash boot to update it.
        let params = if allow_shell {
            cstr!("allow_shell=1")
        } else {
            cstr!("")
        };
        ksuinit::load_module(&ko_data, params).context("Failed to load kernelsu.ko")?;
        info!("kernelsu.ko loaded successfully!");
        dump_process_info("after load_module");
    }

    crate::ksucalls::recover_manager_at_boot();

    // 4b. SUSFS：随 xudc 发布的第三方 LKM（third_party/susfs4ksu-lkm）。
    //
    // 顺序是硬要求：必须排在 kernelsu.ko 之后。它的 susfs_hide_syms 会过滤
    // /proc/kallsyms，而我们的符号解析是加载时做的；反过来先装会让后面的解析失败。
    //
    // 失败一律降级：SUSFS 是增强功能，装不上不能影响 root 通道。
    load_susfs_lkm(&kmi);

    // We need to reset stdin/stdout/stderr; otherwise, sending file descriptors via cmd transactions
    // will be blocked by SELinux because its fsec->sid is still u:r:su:s0 instead of u:r:ksu:s0.
    utils::reset_std()?;

    // Late-load inherits the caller's (usually an app's) mount namespace, so the
    // module/data paths resolved from it can be the wrong view (issue #4032).
    // Switch to init's namespace before touching anything on disk.
    utils::switch_mnt_ns(1).context("Failed to switch to init mount namespace")?;

    let _restart_lock = lifecycle::lock_restart()?;
    let mut lifecycle = Lifecycle::acquire()?;
    lifecycle.begin_cycle(Restart::LateLoad)?;

    utils::umask(0);

    // Decide the bootloader gate before anything below reads or rewrites the
    // boot-state view: the install step removes the engine trees on a locked
    // gate, and the boot-state pass below overwrites the properties.
    crate::boot_gate::capture();

    if let Err(e) = crate::module_config::clear_all_temp_configs() {
        warn!("clear temp configs failed: {e}");
    }

    utils::install(None, None).context("Failed to install ksud")?;

    // 2026-11-17 真机反馈「越狱用户自动关闭 TEE 引擎」：late-load 不经过
    // `on_post_data_fs`，而内置树**只在那里装**。于是越狱设备上
    // /data/adb/ksu/builtin/{tricky_store,TA_enhanced} 一直是空的，service 阶段无脚本
    // 可跑，keystore2 永远不被注入 —— 表现就是"引擎自己关了"。这里按开机同款步骤补装。
    if let Err(e) = crate::builtin::install_builtin_modules() {
        warn!("install built-in modules failed during late-load: {e:#}");
    }

    let module_mutation_lock = crate::module::lock_install_mutations()?;
    crate::module::recover_install_guards().context("late-load install recovery failed")?;
    crate::hot_install::clean_trash();

    // Late-load bypasses on_post_data_fs, so apply the same direct-flash
    // transaction guard before any module startup work.
    if crate::boot_txn::on_post_fs_data()? {
        warn!("boot transaction rollback completed during late-load; skipping module startup");
        return Ok(());
    }

    // Module stage scripts run through the bundled busybox, so extract the bin
    // assets here too: late-load activates the kernel without a patched
    // init_boot and therefore never runs on_post_fs_data.
    if let Err(e) = utils::refresh_daemon_links() {
        warn!("late-load refresh_daemon_links failed: {e:#}");
    }
    if let Err(e) = assets::ensure_binaries(true) {
        warn!("Failed to extract bin assets: {e}");
    }

    // Drop Zygisk Next's failure leftovers before its stage scripts run, so a
    // previously failed daemon start cannot keep Zygisk disabled this boot.
    crate::module::clear_zygisk_failure_markers();

    // R-05：late-load 同样不在引擎启动前抢跑伪装。此刻常驻引擎尚未由下面的
    // service 阶段拉起，先保持诚实解锁态；末尾的后台对账拿到
    // `tee_ready_for_bootstate()` 证据后再应用锁定视图，失败/超时保持诚实态。
    if crate::bootstate::apply_if_ready() {
        info!("late-load: TEE evidence already ready; locked view applied");
    } else {
        info!(
            "late-load: keeping honest unlocked view until the TEE engine, injection, keybox route and OMK copy are ready"
        );
    }

    // SUSFS baseline (kernel-support probe; no-op on kernels without SUSFS).
    #[cfg(target_arch = "aarch64")]
    crate::susfs::provision_baseline();

    // 5. Handle module updates
    if let Err(e) = handle_updated_modules() {
        warn!("handle updated modules failed: {e}");
    }

    if let Err(e) = prune_modules() {
        warn!("prune modules failed: {e}");
    }

    #[cfg(kmi_module_bundle)]
    if !utils::is_mount_state()
        && !utils::is_safe_mode()
        && !utils::foreign_magisk_owns_modules()
        && let Err(e) = crate::kmi_modules::prepare_first_boot()
    {
        warn!("KMI bundle preparation deferred during late-load: {e:#}");
    }

    drop(module_mutation_lock);

    if let Err(e) = restorecon::restorecon() {
        warn!("restorecon failed: {e}");
    }

    // 6. Load SELinux rules
    if crate::module::load_sepolicy_rule().is_err() {
        warn!("load sepolicy.rule failed");
    }

    // 内置树自己的 sepolicy.rule 与开机路径同款：少了它，引擎在 keystore2 里的
    // 注入会被 SELinux 拒掉，而日志上只看到"注入没生效"。
    if let Err(e) = crate::builtin::load_sepolicy_rules() {
        warn!("load built-in sepolicy rules failed during late-load: {e}");
    }

    if let Err(e) = crate::profile::apply_sepolies() {
        warn!("apply root profile sepolicy failed: {e}");
    }

    // 7. Initialize features
    crate::feature::init_forced_features();
    if let Err(e) = crate::feature::init_features() {
        warn!("init features failed: {e}");
    }

    let wait = ScriptWait::Until(Instant::now() + defs::BOOT_STAGE_TIMEOUT);

    // late-load bypasses init's post-fs-data hook, so module post-fs-data.d hooks
    // and module post-fs-data.sh scripts (including ReZygisk's monitor launcher)
    // have never run yet. Run the exact boot stage sequence before mounting.
    #[cfg(kmi_module_bundle)]
    crate::kmi_modules::prepare_rezygisk_monitor_for_late_load();
    lifecycle.run_once(Stage::PostFsData, || {
        init_event::run_stage("post-fs-data", wait);
        Ok(true)
    })?;

    // 8. Execute late-load stage scripts with a shared boot deadline
    init_event::run_stage("late-load", wait);

    // 9. Load system.prop
    if let Err(e) = crate::module::load_system_prop() {
        warn!("load system.prop failed: {e}");
    }

    // 10. Mount modules using the same provider selection as normal boot.
    if let Err(e) = init_event::mount_modules(defs::MODULE_DIR) {
        warn!("mount modules failed: {e}");
    }

    // 11. Execute post-mount stage scripts using the same deadline
    init_event::run_stage("post-mount", wait);

    // Activate the bundled Zygisk runtime now that module policies, post-fs-data
    // hooks, system.prop and module mounts are all in place, so zygote only needs
    // one clean restart and new apps immediately see mounted module files.
    #[cfg(kmi_module_bundle)]
    crate::kmi_modules::ensure_rezygisk_after_late_load();

    // 12. Execute service stage scripts (non-blocking)
    lifecycle.run_once(Stage::ServiceScripts, || {
        init_event::run_stage("service", ScriptWait::NoWait);
        Ok(true)
    })?;

    // 13. Execute boot-completed stage scripts (non-blocking)
    lifecycle.run_once(Stage::BootCompletedScripts, || {
        init_event::run_stage("boot-completed", ScriptWait::NoWait);
        Ok(true)
    })?;

    #[cfg(kmi_module_bundle)]
    {
        crate::kmi_modules::mark_boot_ready();
        crate::kmi_modules::on_boot_completed();
    }

    // Late-load has its own preparation path. Keep the normal init hooks
    // available, with only the shared service/boot scripts marked as dispatched.
    drop(lifecycle);

    // 14. Late load happens after the normal boot-completed hook, so the boot
    // readers may already hold the kernel/logcat buffers: scrub the marked
    // AVC/root traces here too instead of waiting for the next boot.
    crate::bootlog_scrub::spawn();

    // 15. 与开机路径同款：引擎 service 脚本是异步拉起的，后台等待有界时间后
    // 再确认 TEE 健康并保持/回退 bootstate，避免在引擎尚未就绪时误判。
    crate::bootstate::spawn_sync_after_boot(45);

    // 16. Restart Manager so it gets a fresh ksu fd from the newly loaded kernel module
    info!("Restarting KernelSU Manager {package_name}...");
    let _ = Command::new("am")
        .args(["force-stop", package_name])
        .status();
    let _ = Command::new("am")
        .args([
            "start",
            "-n",
            &format!("{package_name}/com.xecpro.kernel.XecMainActivity"),
        ])
        .status();

    Ok(())
}

/// 供开机路径（`init_event` 的 post-fs-data）调用。
///
/// late-load 只是"晚加载/jailbreak"那条路；绝大多数用户是刷了带 `kernelsu.ko` 的
/// boot 镜像，开机时内核模块由 init 加载，ksud 跑的是 post-fs-data —— 那条路上
/// 没人调 late-load，所以必须在 post-fs-data 里也接一次，否则 SUSFS 永远不会出现。
///
/// 已经加载过（`/proc/susfs_path` 存在）就直接返回，重复调用是安全的。
pub fn load_susfs_lkm_for_current_kmi() {
    if std::path::Path::new("/proc/susfs_path").exists() {
        info!("SUSFS already present, skip the boot-path load");
        return;
    }
    match crate::boot_patch::get_current_kmi() {
        Ok(kmi) => load_susfs_lkm(&kmi),
        Err(error) => warn!("cannot detect KMI for the SUSFS module: {error:#}"),
    }
}

/// 加载 SUSFS 的可加载内核模块（若这一 KMI 带了那份载荷）。
///
/// 它是 `third_party/susfs4ksu-lkm` 编出来的独立 .ko，由我们自己的内置装载器从
/// xudc 的资源里取出并加载 —— 不走模块体系，设备上不会有可停用/可删除的模块。
///
/// **必须在 kernelsu.ko 之后**：它的 `susfs_hide_syms` 会过滤 `/proc/kallsyms`
/// 和 `/proc/modules`，而我们的符号解析发生在内核模块初始化时。
///
/// 任何失败都只记日志：SUSFS 是增强能力，装不上不能影响 root 通道。
fn load_susfs_lkm(kmi: &str) {
    #[cfg(target_arch = "aarch64")]
    if !crate::susfs::is_enabled() {
        info!("SUSFS: disabled by user setting, skip bundled LKM");
        return;
    }
    // 已经有人装过（内置内核，或这一轮已经加载）就不要叠第二份。
    if std::path::Path::new("/proc/susfs_path").exists() {
        info!("SUSFS already present, skip loading the bundled module");
        return;
    }

    let name = format!("{kmi}_susfs_guard_lkm.ko");
    let Ok(data) = assets::get_asset_data(&name) else {
        // x86_64 的 xudc 不带这份载荷，这是正常情况。
        info!("no bundled {name}, skipping SUSFS");
        return;
    };

    info!("Loading {name}...");
    // expose_proc=1 才会建 /proc/susfs_* 控制节点，ksud 靠这些节点下发规则。
    // 三个 su 域参数都必须是我们自己的域：上游默认值是 `u:r:ksu:s0`（SukiSU
    // 变体），在本树上解析失败会让 sus_mount / avc spoof / open_redirect 分别
    // 以 -EINVAL 退化（真机日志里就是 `secctx_to_secid(u:r:ksu:s0) failed -22`）。
    // 它们是三个独立的 module_param，必须逐个给，不能共用。
    let params = [
        "expose_proc=1".to_string(),
        "su_ctx=u:r:xecpro:s0".to_string(),
        "avc_su_ctx=u:r:xecpro:s0".to_string(),
        "or_su_ctx=u:r:xecpro:s0".to_string(),
    ];

    // 主路径：落盘后走 ksud 自己的 insmod —— 它会用 KSU_IOCTL_LOOKUP_SYMBOLS
    // （或 /proc/kallsyms 兜底）解析这个模块的未定义符号。susfs 引用了大量非导出
    // 的内核符号，纯内存装载器不解析这些就会 `Unknown symbol`。
    let path = std::path::Path::new(defs::BINARY_DIR).join(&name);
    let written = (|| -> Result<()> {
        std::fs::create_dir_all(defs::BINARY_DIR)?;
        std::fs::write(&path, data.as_ref())?;
        std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o600))?;
        Ok(())
    })();

    if let Err(error) = &written {
        warn!("cannot stage {name} to {}: {error:#}", path.display());
    }

    if written.is_ok() && crate::debug::insmod(&path, &params).is_ok() {
        info!("{name} loaded successfully (insmod)");
        return;
    }

    // 兜底：内存装载。late-load 这条路上驱动刚起来、ksucalls 可能还没拿到 fd，
    // 那时 insmod 会失败，但纯内存装载不需要驱动。
    match ksuinit::load_module(
        &data,
        cstr!(
            "expose_proc=1 su_ctx=u:r:xecpro:s0 avc_su_ctx=u:r:xecpro:s0 or_su_ctx=u:r:xecpro:s0"
        ),
    ) {
        Ok(()) => info!("{name} loaded successfully (in-memory)"),
        Err(error) => warn!("failed to load {name}: {error:#}"),
    }
}
