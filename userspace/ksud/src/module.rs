#[allow(clippy::wildcard_imports)]
use crate::utils::*;
use crate::{
    assets, defs, hot_install, ksucalls, metamodule,
    restorecon::{restore_syscon, setsyscon},
    sepolicy,
};

use crate::install_lock::lock_holder_is_ancestor;
use anyhow::{Context, Result, anyhow, bail, ensure};
use const_format::concatcp;
use is_executable::is_executable;
use log::{debug, error, info, warn};
use regex_lite::Regex;

use crate::defs::{MODULE_DIR, MODULE_UPDATE_DIR, UPDATE_FILE_NAME};
use crate::module::ModuleType::{Active, All};
use crate::module_archive::{
    MAX_MODULE_ARCHIVE_SIZE, MAX_MODULE_PROP_SIZE, find_nested_module_prop, validate_module_archive,
};
use std::os::unix::{fs::OpenOptionsExt, prelude::PermissionsExt, process::CommandExt};
use std::{
    collections::{BTreeMap, HashMap},
    env::var as env_var,
    fs::{File, Permissions, canonicalize, remove_dir_all, set_permissions},
    path::{Path, PathBuf},
    process::Command,
    time::Instant,
};
use std::{
    fs::{copy, rename},
    io::{Read, Write},
};

const INSTALLER_CONTENT: &str = include_str!("./installer.sh");
const INSTALL_MODULE_SCRIPT: &str = concatcp!(INSTALLER_CONTENT, "\ninstall_module\n");

/// 开机环境伪装（属性 + cmdline 回锁）是**用户开关**，默认关闭。
///
/// 它必须和"装不装 TEE 引擎"成对使用：属性说已回锁、密钥证明却还是真实 TEE 时两边
/// 矛盾，而矛盾比诚实的解锁态更容易被判成「环境异常」（原版 KernelSU 什么都不改，
/// 反而没有这种自相矛盾）。管理器检测页的第三个开关写的就是这个文件。
pub fn builtin_spoof_enabled() -> bool {
    // Single parser: bootstate::enabled() is also what the boot path executes.
    crate::bootstate::enabled()
}

/// 打开 / 关闭开机环境伪装，返回结果状态（`on` / `off`）。
pub fn builtin_set_spoof(value: &str) -> Result<&'static str> {
    let on = match value.trim().to_ascii_lowercase().as_str() {
        "1" | "on" | "true" | "yes" | "enable" | "enabled" => true,
        "0" | "off" | "false" | "no" | "disable" | "disabled" => false,
        other => bail!("未知的取值：{other}（可用 on / off）"),
    };

    let path = Path::new(defs::BOOTSTATE_FLAG_PATH);
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir)
            .with_context(|| format!("Failed to create {}", dir.display()))?;
    }
    // 关闭必须写显式的 "0"：文件缺失现在是"开启"，删文件会把开关重新打开。
    std::fs::write(path, if on { "1\n" } else { "0\n" })
        .with_context(|| format!("Failed to write {}", path.display()))?;
    if let Err(e) = restore_syscon(path) {
        warn!("label {} failed: {e}", path.display());
    }
    info!("bootstate spoof -> {}", if on { "on" } else { "off" });
    Ok(if on { "on" } else { "off" })
}

/// Validate module_id format and security
/// Module ID must match: ^[a-zA-Z][a-zA-Z0-9._-]+$
/// - Must start with a letter (a-zA-Z)
/// - Followed by one or more alphanumeric, dot, underscore, or hyphen characters
/// - Minimum length: 2 characters
pub fn validate_module_id(module_id: &str) -> Result<()> {
    let re = Regex::new(r"^[a-zA-Z][a-zA-Z0-9._-]+$")?;
    if re.is_match(module_id) {
        Ok(())
    } else {
        Err(anyhow!(
            "Invalid module ID: '{module_id}'. Must match /^[a-zA-Z][a-zA-Z0-9._-]+$/"
        ))
    }
}

/// Get common environment variables for script execution
pub fn get_common_script_envs(module_id: Option<&str>) -> Vec<(&'static str, String)> {
    let mut envs = vec![
        ("ASH_STANDALONE", "1".to_string()),
        ("KSU", "true".to_string()),
        // The kernel deliberately reports a Zygisk-Next-compatible version code
        // (KSU_COMPAT_REPORTED_VERSION) to every non-manager caller, so the live
        // value must not leak into module scripts: modules would conclude they
        // run on an ancient kernel and silently disable their modern code paths.
        // ksud and the kernel always come from the same build, so the compile
        // time code is the truthful number here.
        ("KSU_KERNEL_VER_CODE", defs::VERSION_CODE.to_string()),
        ("KSU_VER_CODE", defs::VERSION_CODE.to_string()),
        ("KSU_VER", defs::VERSION_NAME.to_string()),
        ("KSU_UAPI_VER", ksucalls::uapi_version().to_string()),
        ("KSU_RUNTIME_MODE", ksucalls::runtime_mode().to_string()),
        (
            "PATH",
            format!(
                "{}:{}",
                env_var("PATH").unwrap_or_default(),
                assets::binary_dir()
            ),
        ),
    ];

    if let Some(id) = module_id {
        if validate_module_id(id).is_ok() {
            envs.push(("KSU_MODULE", id.to_string()));
        } else {
            error!("Invalid module_id provided: {id}");
        }
    }

    if ksucalls::is_late_load() {
        envs.push(("KSU_LATE_LOAD", "1".to_string()));
    }

    envs
}

fn exec_install_script(module_file: &Path, is_metamodule: bool, module_id: &str) -> Result<()> {
    // Get install script from metamodule module
    let install_script =
        metamodule::get_install_script(is_metamodule, INSTALLER_CONTENT, INSTALL_MODULE_SCRIPT)?;

    // Per-install temp dir: nested installs must not share /dev/tmp, or the
    // inner installer's `rm -rf "$TMPDIR"` deletes the outer staging tree.
    let install_tmp = Path::new(defs::WORKING_DIR).join(format!(
        ".install-tmp-{}-{}",
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map_or(0, |d| d.as_millis())
    ));
    std::fs::create_dir_all(&install_tmp)
        .with_context(|| format!("Failed to create {}", install_tmp.display()))?;

    let result = Command::new(assets::busybox_path())
        .args(["sh", "-c", &install_script])
        .envs(get_common_script_envs(Some(module_id)))
        .env("OUTFD", "1")
        .env("ZIPFILE", module_file)
        .env("KSU_EXPECTED_MODULE_ID", module_id)
        .env("KSU_INSTALL_TMPDIR", &install_tmp)
        // ksud already refuses to install before boot_completed; the ps-based
        // probe in installer.sh can fall back to false on odd ROMs and then
        // write into the live module dir instead of modules_update.
        .env("BOOTMODE", "true")
        .status()?;
    let _ = std::fs::remove_dir_all(&install_tmp);
    ensure!(result.success(), "Module installer failed ({result})");
    Ok(())
}

// Check if Android boot is completed before installing modules
fn ensure_boot_completed() -> Result<()> {
    // ensure getprop sys.boot_completed == 1
    if getprop("sys.boot_completed").as_deref() != Some("1") {
        bail!("Android is Booting!");
    }
    Ok(())
}

#[derive(PartialEq, Eq)]
pub enum ModuleType {
    All,
    Active,
    Updated,
}

#[allow(clippy::needless_pass_by_value)]
pub fn foreach_module(
    module_type: ModuleType,
    mut f: impl FnMut(&Path) -> Result<()>,
) -> Result<()> {
    let modules_dir = Path::new(match module_type {
        ModuleType::Updated => MODULE_UPDATE_DIR,
        _ => defs::MODULE_DIR,
    });
    let dir = std::fs::read_dir(modules_dir)?;
    for entry in dir.flatten() {
        let path = entry.path();
        if !path.is_dir() {
            warn!("{} is not a directory, skip", path.display());
            continue;
        }

        if module_type == ModuleType::Updated
            && path.file_name().is_some_and(staged_install_incomplete)
        {
            continue;
        }
        if module_type == Active && path.join(defs::DISABLE_FILE_NAME).exists() {
            info!("{} is disabled, skip", path.display());
            continue;
        }
        if module_type == Active && path.join(defs::REMOVE_FILE_NAME).exists() {
            warn!("{} is removed, skip", path.display());
            continue;
        }

        f(&path)?;
    }

    Ok(())
}

fn foreach_active_module(f: impl FnMut(&Path) -> Result<()>) -> Result<()> {
    foreach_module(Active, f)
}

pub fn load_sepolicy_rule() -> Result<()> {
    foreach_active_module(|path| {
        let rule_file = path.join("sepolicy.rule");
        if !rule_file.exists() {
            return Ok(());
        }
        info!("load policy: {}", rule_file.display());

        if sepolicy::apply_file(&rule_file).is_err() {
            warn!("Failed to load sepolicy.rule for {}", rule_file.display());
        }
        Ok(())
    })?;

    Ok(())
}

/// Extract the module id from a module script path.
fn extract_module_id(path: &Path) -> Option<String> {
    path.strip_prefix(defs::MODULE_DIR)
        .or_else(|_| path.strip_prefix(crate::builtin::ROOT))
        .ok()
        .and_then(|p| p.components().next())
        .and_then(|c| c.as_os_str().to_str())
        .map(ToString::to_string)
}

#[derive(Clone, Copy)]
pub enum ScriptWait {
    NoWait,
    Forever,
    Until(Instant),
}

pub struct SigchldBlock {
    set: libc::sigset_t,
    previous: libc::sigset_t,
}

impl SigchldBlock {
    pub(crate) fn block() -> std::io::Result<Self> {
        // Initialize both sets before passing them to libc.
        let mut set = unsafe { std::mem::zeroed() };
        let mut previous = unsafe { std::mem::zeroed() };
        unsafe {
            libc::sigemptyset(&raw mut set);
            libc::sigaddset(&raw mut set, libc::SIGCHLD);
            if libc::sigprocmask(libc::SIG_BLOCK, &raw const set, &raw mut previous) != 0 {
                return Err(std::io::Error::last_os_error());
            }
        }
        Ok(Self { set, previous })
    }

    pub const fn previous_mask(&self) -> libc::sigset_t {
        self.previous
    }

    fn wait_until(&self, pid: libc::pid_t, deadline: Instant) -> std::io::Result<bool> {
        loop {
            // Only reap the script being waited for. Other children can also send SIGCHLD.
            let result = unsafe { libc::waitpid(pid, std::ptr::null_mut(), libc::WNOHANG) };
            if result == pid {
                return Ok(true);
            }
            if result < 0 {
                let error = std::io::Error::last_os_error();
                if error.raw_os_error() == Some(libc::EINTR) {
                    continue;
                }
                return Err(error);
            }

            let remaining = deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return Ok(false);
            }
            let timeout = libc::timespec {
                tv_sec: remaining.as_secs() as libc::time_t,
                tv_nsec: remaining.subsec_nanos().into(),
            };
            // SIGCHLD stays blocked between waitpid and sigtimedwait to avoid lost wakeups.
            if unsafe {
                libc::sigtimedwait(
                    &raw const self.set,
                    std::ptr::null_mut(),
                    &raw const timeout,
                )
            } < 0
            {
                let error = std::io::Error::last_os_error();
                match error.raw_os_error() {
                    Some(libc::EAGAIN) => return Ok(false),
                    Some(libc::EINTR) => {}
                    _ => return Err(error),
                }
            }
        }
    }
}

impl Drop for SigchldBlock {
    fn drop(&mut self) {
        // Restore the parent's signal mask on success, timeout, and every error path.
        if unsafe {
            libc::sigprocmask(
                libc::SIG_SETMASK,
                &raw const self.previous,
                std::ptr::null_mut(),
            )
        } != 0
        {
            warn!(
                "Failed to restore signal mask: {}",
                std::io::Error::last_os_error()
            );
        }
    }
}

/// Run a module/common script.
///
/// Forwards to [`exec_script_with`] with an unmodified command; the module-id
/// extraction and mount-state aware busybox live there, upstream's `configure`
/// hook stays available to callers.
pub fn exec_script<T: AsRef<Path>>(path: T, wait: ScriptWait) -> Result<()> {
    exec_script_with(path, wait, |_| {})
}

/// Like `exec_script`, letting the caller adjust the command before it is spawned.
pub fn exec_script_with<T: AsRef<Path>>(
    path: T,
    wait: ScriptWait,
    configure: impl FnOnce(&mut Command),
) -> Result<()> {
    info!("exec {}", path.as_ref().display());

    let module_id = extract_module_id(path.as_ref());

    // Validate and log module_id extraction
    let validated_module_id = module_id
        .as_ref()
        .and_then(|id| match validate_module_id(id) {
            Ok(()) => {
                debug!("Module ID extracted from script path: '{id}'");
                Some(id.as_str())
            }
            Err(e) => {
                warn!(
                    "Invalid module ID '{id}' extracted from script path '{}': {e}",
                    path.as_ref().display(),
                );
                None
            }
        });

    if module_id.is_none() {
        debug!(
            "Failed to extract module_id from script path '{}'. Script will run without KSU_MODULE environment variable.",
            path.as_ref().display()
        );
    }

    let sigchld = SigchldBlock::block().context("Failed to block SIGCHLD")?;
    let original_sigmask = sigchld.previous;
    let mut command = Command::new(assets::busybox_path());
    unsafe {
        command.pre_exec(move || {
            if libc::sigprocmask(
                libc::SIG_SETMASK,
                &raw const original_sigmask,
                std::ptr::null_mut(),
            ) != 0
            {
                return Err(std::io::Error::last_os_error());
            }
            detach_process_group(true);
            // ignore the error?
            switch_cgroups();
            Ok(())
        })
    };
    command
        .current_dir(path.as_ref().parent().unwrap())
        .arg("sh")
        .arg(path.as_ref())
        .envs(get_common_script_envs(validated_module_id));
    configure(&mut command);

    let result = match wait {
        ScriptWait::NoWait => command.spawn().map(|_| ()),
        ScriptWait::Forever => command.status().map(|_| ()),
        ScriptWait::Until(deadline) => command.spawn().and_then(|child| {
            // Once the shared deadline has passed, launch later scripts without waiting.
            if deadline > Instant::now()
                && !sigchld.wait_until(child.id() as libc::pid_t, deadline)?
            {
                warn!("Timed out waiting for script: {}", path.as_ref().display());
            }
            Ok(())
        }),
    };
    result.map_err(|e| anyhow!("Failed to exec {}: {e}", path.as_ref().display()))
}

pub fn exec_stage_script(stage: &str, wait: ScriptWait) -> Result<()> {
    let metamodule_dir = metamodule::get_metamodule_path().and_then(|path| canonicalize(path).ok());

    foreach_active_module(|module| {
        if metamodule_dir.as_ref().is_some_and(|meta_dir| {
            canonicalize(module).is_ok_and(|resolved| resolved == *meta_dir)
        }) {
            return Ok(());
        }

        let script_path = module.join(format!("{stage}.sh"));
        if !script_path.exists() {
            return Ok(());
        }

        exec_script(&script_path, wait)
    })?;

    Ok(())
}

pub fn exec_common_scripts(dir: &str, wait: ScriptWait) -> Result<()> {
    let script_dir = Path::new(defs::ADB_DIR).join(dir);
    if !script_dir.exists() {
        info!("{} not exists, skip", script_dir.display());
        return Ok(());
    }

    let dir = std::fs::read_dir(&script_dir)?;
    for entry in dir.flatten() {
        let path = entry.path();

        if !is_executable(&path) {
            warn!("{} is not executable, skip", path.display());
            continue;
        }

        exec_script(path, wait)?;
    }

    Ok(())
}

pub fn load_system_prop() -> Result<()> {
    foreach_active_module(|module| {
        let system_prop = module.join("system.prop");
        if !system_prop.exists() {
            return Ok(());
        }
        info!("load {} system.prop", module.display());

        crate::resetprop::load_system_prop_file(&system_prop)?;

        Ok(())
    })?;

    Ok(())
}

pub fn prune_modules() -> Result<()> {
    foreach_module(All, |module| {
        if !module.join(defs::REMOVE_FILE_NAME).exists() {
            return Ok(());
        }

        info!("remove module: {}", module.display());

        // Execute metamodule's metauninstall.sh first
        let module_id = module.file_name().and_then(|n| n.to_str()).unwrap_or("");

        // Check if this is a metamodule
        let is_metamodule =
            read_module_prop(module).is_ok_and(|props| metamodule::is_metamodule(&props));

        if is_metamodule {
            info!("Removing metamodule symlink");
            if let Err(e) = metamodule::remove_symlink() {
                warn!("Failed to remove metamodule symlink: {e}");
            }
        } else if let Err(e) = metamodule::exec_metauninstall_script(module_id) {
            warn!("Failed to exec metamodule uninstall for {module_id}: {e}");
        }

        // Then execute module's own uninstall.sh
        let uninstaller = module.join("uninstall.sh");
        if uninstaller.exists()
            && let Err(e) = exec_script(uninstaller, ScriptWait::Forever)
        {
            warn!("Failed to exec uninstaller: {e}");
        }

        // Clear module configs before removing module directory
        if let Err(e) = crate::module_config::clear_module_configs(module_id) {
            warn!("Failed to clear configs for {module_id}: {e}");
        }

        // Finally remove the module directory
        if let Err(e) = remove_dir_all(module) {
            warn!("Failed to remove {}: {e}", module.display());
        }

        // 同步清掉激活备份，否则下次 recovery 会把旧模块 rename 回来。
        let activation_backup = Path::new(INSTALL_GUARD_ROOT)
            .join(".activation")
            .join(module_id);
        if guard_exists(&activation_backup).unwrap_or(false)
            && let Err(e) = remove_dir_all(&activation_backup)
        {
            warn!("Failed to drop activation backup for {module_id}: {e}");
        }

        Ok(())
    })?;

    // collect remaining modules, if none, clean up metamodule record
    let remaining_modules: Vec<_> = std::fs::read_dir(defs::MODULE_DIR)?
        .filter_map(std::result::Result::ok)
        .filter(|entry| entry.path().join("module.prop").exists())
        .collect();

    if remaining_modules.is_empty() {
        info!("no remaining modules.");
    }

    Ok(())
}

// Kernels before this UAPI only look for modules.rc under /metadata/watchdog and /metadata.
const PREINIT_VOLD_UAPI_VERSION: u32 = 6;

// Prefer /metadata/vold/ when the kernel reads it, else /metadata/watchdog/, else /metadata.
pub fn preinit_ksu_dir() -> &'static str {
    if ksucalls::get_info().uapi_version >= PREINIT_VOLD_UAPI_VERSION
        && Path::new("/metadata/vold").is_dir()
    {
        defs::PREINIT_DIR_VOLD
    } else if Path::new("/metadata/watchdog").is_dir() {
        defs::PREINIT_DIR_WATCHDOG
    } else {
        defs::PREINIT_DIR_DEFAULT
    }
}

/// SELinux context to label the preinit files with, matching the host dir so
/// init's restorecon does not fight us.
pub fn preinit_con(dir: &str) -> &'static str {
    if dir == defs::PREINIT_DIR_VOLD {
        defs::VOLD_METADATA_FILE_CON
    } else {
        defs::METADATA_FILE_CON
    }
}

fn collect_rc_files<P: AsRef<Path>>(
    dir: P,
    mod_id: Option<&str>,
    out: &mut dyn Write,
) -> Result<()> {
    let dir = dir.as_ref();
    let Ok(entries) = std::fs::read_dir(dir) else {
        return Ok(());
    };
    let mut entries: Vec<_> = entries.flatten().collect();
    entries.sort_by_key(std::fs::DirEntry::file_name);
    for entry in entries {
        let path = entry.path();
        let Ok(meta) = entry.metadata() else { continue };
        if meta.is_file() && path.extension().and_then(|s| s.to_str()) == Some("rc") {
            if let Some(mod_id) = mod_id {
                writeln!(out, "# === from {mod_id}:{} ===", path.display())?;
            } else {
                // Although the rc file itself is not executable, we still use its executable bit as a switch.
                if !is_executable(&path) {
                    continue;
                }
                writeln!(out, "# === from {} ===", path.display())?;
            }
            let content = std::fs::read(&path)
                .with_context(|| format!("Failed to read rc {}", path.display()))?;
            out.write_all(&content)?;
            writeln!(out)?;
        }
    }
    Ok(())
}

/// Enabled modules for the next boot, by id. modules_update/ wins over modules/, and a disabled or
/// removed module is skipped even if the other dir has an enabled copy.
fn next_boot_modules() -> BTreeMap<String, PathBuf> {
    let mut modules: BTreeMap<String, Option<PathBuf>> = BTreeMap::new();
    for src_dir in [defs::MODULE_UPDATE_DIR, defs::MODULE_DIR] {
        let Ok(entries) = std::fs::read_dir(src_dir) else {
            continue;
        };
        for entry in entries.flatten() {
            let module_path = entry.path();
            if !module_path.is_dir() {
                continue;
            }
            let Some(id) = module_path.file_name().and_then(|s| s.to_str()) else {
                continue;
            };
            if src_dir == MODULE_UPDATE_DIR && staged_install_incomplete(std::ffi::OsStr::new(id)) {
                continue;
            }
            let id = id.to_string();
            if module_path.join(defs::DISABLE_FILE_NAME).exists()
                || module_path.join(defs::REMOVE_FILE_NAME).exists()
            {
                modules.insert(id, None);
                continue;
            }
            modules.entry(id).or_insert(Some(module_path));
        }
    }
    modules
        .into_iter()
        .filter_map(|(id, path)| path.map(|path| (id, path)))
        .collect()
}

/// Rebuild PREINITDIR/modules.rc by concatenating *.rc from every enabled
/// module. The kernel-side read hook splices this file into init.rc on the
/// next boot.
fn regenerate_preinit_rc(
    preinit_str: &str,
    modules: &BTreeMap<String, PathBuf>,
    con: &str,
) -> Result<()> {
    let preinit_dir = Path::new(preinit_str);
    std::fs::create_dir_all(preinit_dir)
        .with_context(|| format!("Failed to create {}", preinit_dir.display()))?;

    let tmp_path_buf = preinit_dir.join(defs::MODULES_RC_TMP_FILE);
    let out_path_buf = preinit_dir.join(defs::MODULES_RC_FILE);
    let tmp_path = tmp_path_buf.as_path();
    let out_path = out_path_buf.as_path();

    {
        let mut tmp = File::create(tmp_path)
            .with_context(|| format!("Failed to create {}", tmp_path.display()))?;

        // collect common initrc first
        collect_rc_files(Path::new(defs::ADB_DIR).join("initrc.d"), None, &mut tmp)?;
        // `next_boot_modules()` covers `/data/adb/modules` + `modules_update`
        // (a fresh install wins on an id collision; disabled/removed modules are
        // skipped).
        for (id, path) in modules {
            collect_rc_files(
                path.join(defs::MODULE_INIT_RC_DIR),
                Some(id.as_str()),
                &mut tmp,
            )?;
        }
        tmp.sync_all()?;
    }

    std::fs::rename(tmp_path, out_path).with_context(|| {
        format!(
            "Failed to rename {} -> {}",
            tmp_path.display(),
            out_path.display()
        )
    })?;

    // SELinux label so the kernel's filp_open in init context can read it.
    if let Err(e) = crate::restorecon::lsetfilecon(out_path, con) {
        debug!("set context on {} failed: {e}", out_path.display());
    }

    Ok(())
}

/// Rebuild what the kernel picks up from the preinit partition on the next boot: modules.rc and
/// the modules' preinit dirs.
pub fn regenerate_preinit() -> Result<()> {
    let preinit_str = preinit_ksu_dir();
    let con = preinit_con(preinit_str);
    // The candidates we are not using this boot; clean any leftover from them.
    let stale_strs: Vec<&str> = [
        defs::PREINIT_DIR_VOLD,
        defs::PREINIT_DIR_WATCHDOG,
        defs::PREINIT_DIR_DEFAULT,
    ]
    .into_iter()
    .filter(|d| *d != preinit_str)
    .collect();
    let modules = next_boot_modules();

    let rc = regenerate_preinit_rc(preinit_str, &modules, con);
    // Clear stale modules.rc at the other candidate paths.
    for stale in &stale_strs {
        std::fs::remove_file(Path::new(stale).join(defs::MODULES_RC_FILE)).ok();
    }

    let stale_dirs: Vec<&Path> = stale_strs.iter().map(Path::new).collect();
    let preinit = crate::preinit::sync(
        Path::new(preinit_str),
        &stale_dirs,
        &modules,
        con,
        crate::ksucalls::is_preinit_supported(),
    );
    rc.and(preinit)
}

pub fn refresh_preinit() -> Result<()> {
    let _mutation_lock = lock_install_mutations()?;
    recover_install_guards()?;
    regenerate_preinit()
}

// External to MODPATH, which installer.sh deletes. Caller serializes mutations.
const INSTALL_GUARD_ROOT: &str = "/data/adb/ksu/install_guard";

pub struct InstallMutationLock(Option<std::fs::File>);

fn ancestor_holds_install_lock() -> bool {
    std::fs::OpenOptions::new()
        .read(true)
        .open(Path::new(INSTALL_GUARD_ROOT).join(".lock"))
        .is_ok_and(|file| lock_holder_is_ancestor(&file))
}

pub fn lock_install_mutations() -> Result<InstallMutationLock> {
    use std::os::{fd::AsRawFd, unix::fs::OpenOptionsExt};
    std::fs::create_dir_all(INSTALL_GUARD_ROOT)?;
    let file = std::fs::OpenOptions::new()
        .read(true)
        .write(true)
        .create(true)
        .truncate(false)
        .mode(0o600)
        .custom_flags(libc::O_NOFOLLOW | libc::O_CLOEXEC)
        .open(Path::new(INSTALL_GUARD_ROOT).join(".lock"))?;
    if unsafe { libc::flock(file.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) } == 0 {
        return Ok(InstallMutationLock(Some(file)));
    }
    let err = std::io::Error::last_os_error();
    // Nested install: an installer module's customize.sh called `ksud module
    // install` while the outer ksud install (our ancestor) still holds the flock.
    if lock_holder_is_ancestor(&file) {
        return Ok(InstallMutationLock(None));
    }
    anyhow::bail!("module mutation busy: {err}");
}
impl Drop for InstallMutationLock {
    fn drop(&mut self) {
        use std::os::fd::AsRawFd;
        let Some(file) = self.0.as_ref() else {
            return;
        };
        if unsafe { libc::flock(file.as_raw_fd(), libc::LOCK_UN) } != 0 {
            warn!("module unlock failed: {}", std::io::Error::last_os_error());
        }
    }
}
const INSTALL_META: [&str; 4] = ["module.prop", "disable", "remove", "update"];
const HOT_SWAP: &str = "hot-swap";
const HOT_LIVE: &str = "hot-live";
fn guard_exists(path: &Path) -> Result<bool> {
    match std::fs::symlink_metadata(path) {
        Ok(_) => Ok(true),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(false),
        Err(e) => Err(e.into()),
    }
}
fn retire_guard(dir: &Path) -> Result<()> {
    let old_live = dir.join(HOT_LIVE);
    if guard_exists(&old_live)? {
        let id = dir.file_name().and_then(std::ffi::OsStr::to_str);
        hot_install::stash(&old_live, id.context("invalid hot install journal name")?)?;
    }
    let gc = dir.with_file_name(format!(
        ".gc-{}",
        dir.file_name().unwrap().to_string_lossy()
    ));
    ensure!(
        !guard_exists(&gc)?,
        "unresolved guard cleanup: {}",
        gc.display()
    );
    rename(dir, &gc)?;
    remove_dir_all(gc)?;
    Ok(())
}
fn restore_hot_swap(dir: &Path, stage: &Path, live: &Path) -> Result<()> {
    let marker = dir.join(HOT_SWAP);
    if !guard_exists(&marker)? {
        return Ok(());
    }
    let old_live = dir.join(HOT_LIVE);
    // A missing stage means the new tree already moved into the live path.
    // Undo that rename before putting the old live tree back.
    if !guard_exists(stage)? {
        rename(live, stage).context("return interrupted hot install to staging")?;
    }
    if guard_exists(&old_live)? {
        ensure!(
            !guard_exists(live)?,
            "unexpected live tree during hot install recovery"
        );
        rename(old_live, live).context("restore old hot install tree")?;
    }
    sync_hot_swap_dirs(dir, stage, live)?;
    std::fs::remove_file(marker)?;
    File::open(dir)?.sync_all()?;
    Ok(())
}

fn sync_hot_swap_dirs(dir: &Path, stage: &Path, live: &Path) -> Result<()> {
    File::open(dir)?.sync_all()?;
    File::open(stage.parent().context("missing module staging parent")?)?.sync_all()?;
    File::open(live.parent().context("missing live module parent")?)?.sync_all()?;
    Ok(())
}

fn restore_install_guard(dir: &Path, stage: &Path, live: &Path) -> Result<()> {
    if guard_exists(&dir.join("done"))? || !guard_exists(&dir.join("prepared"))? {
        return retire_guard(dir);
    }
    // Older versions did not record the location of a displaced live tree.
    ensure!(
        !guard_exists(&dir.join("hot"))? || guard_exists(stage)?,
        "interrupted hot install; preserving live, backup and journal for manual recovery"
    );
    restore_hot_swap(dir, stage, live)?;
    let pending = dir.join("pending");
    if guard_exists(&pending)? {
        if guard_exists(stage)? {
            remove_dir_all(stage)?;
        }
        rename(pending, stage)?;
    } else if !guard_exists(&dir.join("had-pending"))? && guard_exists(stage)? {
        remove_dir_all(stage)?;
    }
    if guard_exists(&dir.join("had-live"))? {
        ensure!(live.is_dir(), "old live missing; retaining install journal");
        for name in INSTALL_META {
            let dst = live.join(name);
            if guard_exists(&dir.join(name))? {
                ensure!(
                    !std::fs::symlink_metadata(&dst).is_ok_and(|m| m.file_type().is_symlink()),
                    "live metadata symlink"
                );
                copy(dir.join(name), dst)?;
            } else if guard_exists(&dst)? {
                std::fs::remove_file(dst)?;
            }
        }
    } else if guard_exists(live)? {
        // Never recursively delete a custom installer-created live tree.
        ensure!(
            std::fs::read_dir(live)?.all(|e| e.is_ok_and(|e| INSTALL_META
                .iter()
                .any(|n| e.file_name() == std::ffi::OsStr::new(n)))),
            "unexpected live payload; retaining install journal"
        );
        for name in INSTALL_META {
            if guard_exists(&live.join(name))? {
                std::fs::remove_file(live.join(name))?;
            }
        }
        std::fs::remove_dir(live)?;
    }
    retire_guard(dir)
}
struct InstallGuard {
    dir: PathBuf,
    stage: PathBuf,
    live: PathBuf,
    done: bool,
}
impl InstallGuard {
    fn begin(id: &str, stage: PathBuf, live: PathBuf) -> Result<Self> {
        std::fs::create_dir_all(INSTALL_GUARD_ROOT)?;
        let dir = Path::new(INSTALL_GUARD_ROOT).join(id);
        std::fs::create_dir(&dir).context("unresolved install journal; recover before retry")?;
        let guard = Self {
            dir,
            stage,
            live,
            done: false,
        };
        if guard_exists(&guard.stage)? {
            ensure_file_exists(guard.dir.join("had-pending"))?;
        }
        if guard_exists(&guard.live)? {
            ensure_file_exists(guard.dir.join("had-live"))?;
            for name in INSTALL_META {
                let src = guard.live.join(name);
                if guard_exists(&src)? {
                    ensure!(
                        std::fs::symlink_metadata(&src)?.is_file(),
                        "non-file module metadata"
                    );
                    copy(src, guard.dir.join(name))?;
                }
            }
        }
        ensure_file_exists(guard.dir.join("prepared"))?;
        if guard_exists(&guard.stage)? {
            rename(&guard.stage, guard.dir.join("pending"))?;
        }
        Ok(guard)
    }
    fn commit(&mut self) -> Result<()> {
        let hot_swap = guard_exists(&self.dir.join(HOT_SWAP))?;
        ensure_file_exists(self.dir.join("done"))?;
        self.done = true;
        if hot_swap {
            File::open(&self.dir)?.sync_all()?;
        }
        // Failure here leaves a done journal, safe for later cleanup.
        if let Err(e) = retire_guard(&self.dir) {
            warn!("installed successfully; guard cleanup deferred: {e:#}");
        }
        Ok(())
    }

    fn swap_hot(&self) -> Result<()> {
        ensure!(
            self.stage.is_dir(),
            "staged hot install directory disappeared"
        );
        let marker = self.dir.join(HOT_SWAP);
        ensure_file_exists(&marker)?;
        File::open(&self.dir)?.sync_all()?;
        if guard_exists(&self.live)? {
            rename(&self.live, self.dir.join(HOT_LIVE)).context("save old hot install tree")?;
            sync_hot_swap_dirs(&self.dir, &self.stage, &self.live)?;
        }
        rename(&self.stage, &self.live).context("activate staged hot install")?;
        sync_hot_swap_dirs(&self.dir, &self.stage, &self.live)
    }
}
impl Drop for InstallGuard {
    fn drop(&mut self) {
        if !self.done
            && let Err(e) = restore_install_guard(&self.dir, &self.stage, &self.live)
        {
            warn!("install rollback retained for recovery: {e:#}");
        }
    }
}

fn staged_install_incomplete(id: &std::ffi::OsStr) -> bool {
    let dir = Path::new(INSTALL_GUARD_ROOT).join(id);
    guard_exists(&dir).unwrap_or(true) && !guard_exists(&dir.join("done")).unwrap_or(false)
}
fn recover_install_guards_inner() -> Result<()> {
    std::fs::create_dir_all(INSTALL_GUARD_ROOT)?;
    let mut entries: Vec<_> = std::fs::read_dir(INSTALL_GUARD_ROOT)?
        .filter_map(std::result::Result::ok)
        .collect();
    entries.sort_by_key(std::fs::DirEntry::file_name);

    // 1) `.gc-*` 只是待清理的墓碑：先独立清掉，避免它们让后面的 journal 恢复
    //    在 `retire_guard()` 的 ensure 上失败（旧实现按 readdir 顺序，可能永远清不掉）。
    for entry in &entries {
        let id = entry.file_name();
        if id.to_string_lossy().starts_with(".gc-")
            && entry.file_type()?.is_dir()
            && let Err(e) = remove_dir_all(entry.path())
        {
            warn!(
                "remove guard tombstone {} failed: {e}",
                entry.path().display()
            );
        }
    }

    // 2) `.activation` 是三态恢复，绝不能无条件 rename 回去 —— 那会让用户刚卸载
    //    的模块在下次开机“复活”（旧备份没有 remove 标记）。
    for entry in &entries {
        if entry.file_name() != ".activation" || !entry.file_type()?.is_dir() {
            continue;
        }
        for old in std::fs::read_dir(entry.path())? {
            let old = old?;
            let live = Path::new(MODULE_DIR).join(old.file_name());
            let staged = Path::new(MODULE_UPDATE_DIR).join(old.file_name());
            if guard_exists(&live)? {
                // 新 live 已在：旧备份只是上一次激活没删干净的残留。
                if let Err(e) = remove_dir_all(old.path()) {
                    warn!(
                        "drop stale activation backup {} failed: {e}",
                        old.path().display()
                    );
                }
            } else if guard_exists(&staged)? {
                // live 缺失但还有待激活的 staged：把旧 live 还原，保留 staged 下次重试。
                if let Err(e) = rename(old.path(), &live) {
                    warn!(
                        "restore activation backup {} failed: {e}",
                        old.path().display()
                    );
                }
            } else if let Err(e) = remove_dir_all(old.path()) {
                // live 和 staged 都不在：模块已被卸载，备份不能复活。
                warn!(
                    "drop orphan activation backup {} failed: {e}",
                    old.path().display()
                );
            }
        }
    }

    // 3) 普通 journal：逐条恢复，坏一条不影响其它模块。
    let mut first_error: Option<anyhow::Error> = None;
    for entry in &entries {
        let id = entry.file_name();
        if id == ".lock" || id == ".activation" || id.to_string_lossy().starts_with(".gc-") {
            continue;
        }
        if !entry.file_type()?.is_dir() {
            warn!(
                "unexpected install journal entry: {}",
                entry.path().display()
            );
            continue;
        }
        let result =
            validate_module_id(id.to_str().context("non-UTF8 install journal")?).and_then(|()| {
                restore_install_guard(
                    &entry.path(),
                    &Path::new(MODULE_UPDATE_DIR).join(&id),
                    &Path::new(MODULE_DIR).join(&id),
                )
            });
        if let Err(e) = result {
            warn!(
                "recover install journal {} failed: {e:#}",
                entry.path().display()
            );
            if first_error.is_none() {
                first_error = Some(e);
            }
        }
    }
    first_error.map_or_else(
        || Ok(()),
        |error| Err(error.context("some install journals could not be recovered")),
    )
}
const STARTUP_BLOCK: &str = "/data/adb/ksu/.module-startup-block";
pub fn boot_id() -> Result<String> {
    let id = std::fs::read_to_string("/proc/sys/kernel/random/boot_id")?;
    ensure!(!id.trim().is_empty(), "empty boot id");
    Ok(id.trim().to_owned())
}
/// A malformed or unreadable marker fails closed. Missing means no known failure.
pub fn module_startup_blocked() -> bool {
    match std::fs::read_to_string(STARTUP_BLOCK) {
        Ok(marker) => boot_id().map_or(true, |current| {
            marker.trim().is_empty() || marker.trim() == current
        }),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => false,
        Err(_) => true,
    }
}
/// Caller holds the module mutation lock. Publish a conservative block before
/// recovery, then remove it only after recovery has completed successfully.
pub fn recover_install_guards() -> Result<()> {
    use std::io::Write;
    use std::os::unix::fs::OpenOptionsExt;
    if ancestor_holds_install_lock() {
        // A nested install runs inside the outer install transaction whose
        // guard journal is still active; recovering now would roll it back.
        return Ok(());
    }
    std::fs::create_dir_all(INSTALL_GUARD_ROOT)?;
    let id = boot_id()?;
    let mut marker = std::fs::OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .mode(0o600)
        .custom_flags(libc::O_NOFOLLOW)
        .open(STARTUP_BLOCK)?;
    marker.write_all(id.as_bytes())?;
    marker.sync_all()?;
    recover_install_guards_inner()?;
    std::fs::remove_file(STARTUP_BLOCK)?;
    Ok(())
}
fn activate_updated_module(stage: &Path, live: &Path) -> Result<()> {
    let backup = Path::new(INSTALL_GUARD_ROOT).join(".activation");
    std::fs::create_dir_all(&backup)?;
    let backup = backup.join(live.file_name().context("module without id")?);
    if guard_exists(&backup)? {
        if guard_exists(live)? {
            // 上一次激活已把新树放进 live，备份只是没删掉；丢掉它继续。
            remove_dir_all(&backup).context("drop stale activation backup")?;
        } else {
            rename(&backup, live).context("restore previous module from activation backup")?;
        }
    }
    let had_live = guard_exists(live)?;
    if had_live {
        rename(live, &backup)?;
    }
    if let Err(error) = rename(stage, live) {
        if had_live {
            rename(&backup, live).with_context(|| {
                format!("activation failed: {error}; restoring old module also failed")
            })?;
        }
        return Err(error.into());
    }
    if had_live {
        remove_dir_all(backup)?;
    }
    Ok(())
}

pub fn handle_updated_modules() -> Result<()> {
    let modules_root = Path::new(MODULE_DIR);
    foreach_module(ModuleType::Updated, |updated_module| {
        if !updated_module.is_dir() {
            return Ok(());
        }

        if let Some(name) = updated_module.file_name() {
            let module_dir = modules_root.join(name);
            // Preserve the "remove" marker so a pending uninstall still takes
            // effect, but do NOT carry over the "disable" marker: the installer
            // (installer.sh + Rust cleanup) explicitly clears it, and carrying
            // it forward makes freshly-flashed modules appear "disabled by
            // default" — the user's #1 complaint about ZY modules.
            if guard_exists(&module_dir.join(defs::REMOVE_FILE_NAME))? {
                ensure_file_exists(updated_module.join(defs::REMOVE_FILE_NAME))?;
            }
            if let Err(e) = activate_updated_module(updated_module, &module_dir) {
                // One broken journal must not block activating the other modules;
                // keep it for the next recovery pass instead.
                warn!("activate module {} failed: {e:#}", name.to_string_lossy());
            }
        }
        Ok(())
    })?;
    Ok(())
}

/// Zygisk Next's own persistent directory (its runtime state, not a module).
const ZYGISK_STATE_DIR: &str = "/data/adb/zygisksu";

/// Remove the failure leftovers a Zygisk Next style module writes when its
/// daemon cannot start.
///
/// `disable` + `.abort_msg` **together** are the signature of an aborted
/// daemon start and get self-healed here. A `disable` marker that stands alone
/// is a *user* decision (manager toggle) and is deliberately respected —
/// recovery from a bad boot must not silently re-enable what the user switched
/// off on purpose. An `.abort_msg` without `disable` is kept as a diagnostic.
pub fn clear_zygisk_failure_markers() {
    // Directory ids that look like Zygisk Next (`zygisksu`, `Zygisk-Next`, ...)
    // are matched on the substring "ygisk", which covers both spellings.
    for root in [defs::MODULE_DIR, defs::MODULE_UPDATE_DIR] {
        let Ok(entries) = std::fs::read_dir(root) else {
            continue;
        };
        for entry in entries.flatten() {
            let name = entry.file_name();
            if name.to_string_lossy().contains("ygisk") {
                clear_zygisk_markers_in(&entry.path());
            }
        }
    }

    // Zygisk Next also stores a copy of these markers outside the module tree.
    clear_zygisk_markers_in(Path::new(ZYGISK_STATE_DIR));
}

/// Self-heal the abort signature (`disable` + `.abort_msg`) in one directory.
fn clear_zygisk_markers_in(dir: &Path) {
    let abort_path = dir.join(defs::ABORT_MSG_FILE_NAME);
    let aborted = std::fs::symlink_metadata(&abort_path).is_ok_and(|meta| meta.is_file());
    if !aborted {
        return;
    }
    for marker in [defs::DISABLE_FILE_NAME, defs::ABORT_MSG_FILE_NAME] {
        let path = dir.join(marker);
        // `symlink_metadata` deliberately: a symlink is not a real marker.
        let is_real_file = std::fs::symlink_metadata(&path).is_ok_and(|meta| meta.is_file());
        if !is_real_file {
            continue;
        }
        match std::fs::remove_file(&path) {
            Ok(()) => info!("Cleared stale Zygisk marker: {}", path.display()),
            Err(e) => warn!("Failed to remove {}: {e}", path.display()),
        }
    }
}

fn install_module_to_system(zip: &str) -> Result<()> {
    ensure_boot_completed()?;

    // print banner
    println!(include_str!("banner"));

    assets::ensure_binaries(false).with_context(|| "Failed to extract assets")?;

    // first check if working dir is usable
    ensure_dir_exists(defs::WORKING_DIR).with_context(|| "Failed to create working dir")?;
    ensure_dir_exists(assets::binary_dir()).with_context(|| "Failed to create bin dir")?;

    // read the module_id from zip, if failed it will return early.
    // Validate and install from the same private copy, including the shell phase.
    let stage = tempfile::Builder::new()
        .prefix(".module-install-")
        .permissions(Permissions::from_mode(0o700))
        .tempdir_in(defs::WORKING_DIR)
        .context("Failed to create private module archive directory")?;
    let zip_path = stage.path().join("module.zip");
    let source = File::options()
        .read(true)
        .custom_flags(libc::O_NONBLOCK)
        .open(zip)
        .with_context(|| format!("Failed to open module zip {zip}"))?;
    ensure!(
        source.metadata()?.is_file(),
        "module zip must be a regular file"
    );
    let size = std::io::copy(
        &mut source.take(MAX_MODULE_ARCHIVE_SIZE + 1),
        &mut File::create(&zip_path)?,
    )?;
    ensure!(
        size <= MAX_MODULE_ARCHIVE_SIZE,
        "module zip exceeds {} MiB",
        MAX_MODULE_ARCHIVE_SIZE / (1024 * 1024)
    );
    let mut archive = zip::ZipArchive::new(File::open(&zip_path)?)?;
    let zip_uncompressed_size = validate_module_archive(&mut archive, &zip_path)?;
    let entry_name = if archive.index_for_name("module.prop").is_some() {
        "module.prop".to_owned()
    } else {
        // A zip repacked with a wrapper folder keeps module.prop one level down; accept
        // that before giving up. If it is genuinely absent, say which entries the archive
        // does have - the bare "specified file not found in archive" is unactionable.
        if let Some(found) = find_nested_module_prop(&archive) {
            info!("module.prop is at {found}, not at the archive root");
            found.to_owned()
        } else {
            let listing = archive.file_names().take(12).collect::<Vec<_>>().join(", ");
            bail!(
                "this zip has no module.prop at its root, so it is not a module package\n\
                 first entries: {listing}"
            );
        }
    };
    let mut buffer = Vec::new();
    archive
        .by_name(&entry_name)?
        .take(MAX_MODULE_PROP_SIZE + 1)
        .read_to_end(&mut buffer)?;
    ensure!(
        buffer.len() as u64 <= MAX_MODULE_PROP_SIZE,
        "module.prop exceeds 64 KiB"
    );

    let module_prop = parse_module_prop(&buffer);
    info!("module prop: {module_prop:?}");

    let Some(module_id) = module_prop.get("id") else {
        bail!("module id not found in module.prop!");
    };
    let module_id = module_id.trim();
    // Validate module_id format
    validate_module_id(module_id)
        .with_context(|| format!("Invalid module ID in module.prop: '{module_id}'"))?;

    // Check if this module is a metamodule
    let is_metamodule = metamodule::is_metamodule(&module_prop);

    let _install_lock = lock_install_mutations()?;
    ensure_dir_exists(defs::MODULE_UPDATE_DIR)?;
    setsyscon(defs::MODULE_UPDATE_DIR)?;
    recover_install_guards()?;

    // Check if it's safe to install regular module
    if !is_metamodule && let Err(is_disabled) = metamodule::check_install_safety() {
        println!("\n❌ Installation Blocked");
        println!("┌────────────────────────────────");
        println!("│ A metamodule with custom installer is active");
        println!("│");
        if is_disabled {
            println!("│ Current state: Disabled");
            println!("│ Action required: Re-enable or uninstall it, then reboot");
        } else {
            println!("│ Current state: Pending changes");
            println!("│ Action required: Reboot to apply changes first");
        }
        println!("└─────────────────────────────────\n");
        bail!("Metamodule installation blocked");
    }

    // All modules (including metamodules) are installed to MODULE_UPDATE_DIR
    let updated_dir = Path::new(defs::MODULE_UPDATE_DIR).join(module_id);

    if is_metamodule {
        info!("Installing metamodule: {module_id}");

        // Check if there's already a metamodule installed
        if let Some(existing_path) = metamodule::get_metamodule_path() {
            let existing_id = read_module_prop(&existing_path)
                .ok()
                .and_then(|m| m.get("id").cloned())
                .unwrap_or_else(|| "unknown".to_string());

            if existing_id != module_id {
                println!("\n❌ Installation Failed");
                println!("┌────────────────────────────────");
                println!("│ A metamodule is already installed");
                println!("│   Current metamodule: {existing_id}");
                println!("│");
                println!("│ Only one metamodule can be active at a time.");
                println!("│");
                println!("│ To install this metamodule:");
                println!("│   1. Uninstall the current metamodule");
                println!("│   2. Reboot your device");
                println!("│   3. Install the new metamodule");
                println!("└─────────────────────────────────\n");
                bail!("Cannot install multiple metamodules");
            }
        }
    }

    info!(
        "zip uncompressed size: {}",
        humansize::format_size(zip_uncompressed_size, humansize::DECIMAL)
    );
    println!(
        "- Module size: {}",
        humansize::format_size(zip_uncompressed_size, humansize::DECIMAL)
    );

    let live_dir = Path::new(MODULE_DIR).join(module_id);
    let mut install_guard = InstallGuard::begin(module_id, updated_dir.clone(), live_dir)?;
    // Prepare target directory
    println!("- Installing to {}", updated_dir.display());
    ensure_clean_dir(&updated_dir)?;
    info!("target dir: {}", updated_dir.display());

    // Extract zip to target directory
    println!("- Extracting module files");
    archive.extract(&updated_dir)?;
    // Only installer.sh may request a hot install, not a file shipped in the zip
    std::fs::remove_file(updated_dir.join(defs::HOT_INSTALL_MARKER)).ok();

    // Set permission and selinux context for $MOD/system
    let module_system_dir = updated_dir.join("system");
    if module_system_dir.exists() {
        set_permissions(&module_system_dir, Permissions::from_mode(0o755))?;
        restore_syscon(&module_system_dir)?;
    }

    // Execute install script
    println!("- Running module installer");
    exec_install_script(&zip_path, is_metamodule, module_id)?;

    if let Some(request) = hot_install::take_request(&updated_dir) {
        println!("- Hot install requested");
        match hot_install::check(module_id, is_metamodule, &request)
            .and_then(|script| install_guard.swap_hot().map(|()| script))
        {
            Ok(script) => {
                install_guard.commit()?;
                hot_install::finish(module_id, script);
                println!("- Module installed successfully, no reboot required!");
                info!("Module {module_id} installed successfully!");
                report_preinit_after_install(module_id);
                return Ok(());
            }
            Err(error) => {
                restore_hot_swap(
                    &install_guard.dir,
                    &install_guard.stage,
                    &install_guard.live,
                )
                .with_context(|| format!("recover failed hot install ({error:#})"))?;
                println!("- Hot install skipped: {error:#}");
                println!("- Reboot to apply the module");
            }
        }
    }

    let module_dir = Path::new(MODULE_DIR).join(module_id);
    // A metamodule doing its own hot install may have moved the marker into the live dir
    std::fs::remove_file(module_dir.join(defs::HOT_INSTALL_MARKER)).ok();
    ensure_dir_exists(&module_dir)?;

    // Clear stale control markers from both the freshly extracted payload and
    // the currently active module dir, so that flashing a module always leaves
    // it enabled:
    //   * installer.sh only removes $NVBASE/modules/$MODID/{disable,remove}
    //     (the active dir) and never touches $MODPATH, so a zip shipping a
    //     root level "disable" file would carry it into the active dir when
    //     the payload is activated on the next boot.
    //   * if customize.sh aborted before installer.sh reached that cleanup,
    //     markers left over from a previous install survive here and
    //     handle_updated_modules() then re-creates them for the new version.
    for dir in [module_dir.as_path(), updated_dir.as_path()] {
        for marker in [defs::DISABLE_FILE_NAME, defs::REMOVE_FILE_NAME] {
            let path = dir.join(marker);
            if path.exists() {
                if let Err(e) = std::fs::remove_file(&path) {
                    warn!("Failed to remove {}: {e}", path.display());
                } else {
                    info!("Cleared stale marker: {}", path.display());
                }
            }
        }
    }

    copy(
        updated_dir.join("module.prop"),
        module_dir.join("module.prop"),
    )?;
    ensure_file_exists(module_dir.join(UPDATE_FILE_NAME))?;

    // Create symlink for metamodule
    if is_metamodule {
        println!("- Creating metamodule symlink");
        metamodule::ensure_symlink(&module_dir)?;
    }

    install_guard.commit()?;
    println!("- Module installed successfully!");
    info!("Module {module_id} installed successfully!");

    report_preinit_after_install(module_id);
    Ok(())
}

pub fn install_module(zip: &str) -> Result<()> {
    ksucalls::ensure_uapi_version_matched()?;
    // XEC kernel hard-disables safe mode by product policy (ksu_is_safe_mode() is a
    // no-op). Only ask the kernel so a ROM-level persist.sys.safemode prop can never
    // block module installation here.
    ensure!(
        !ksucalls::check_kernel_safemode(),
        "Module installation is disabled in safe mode"
    );
    install_module_to_system(zip).inspect_err(|e| println!("- Error: {e}"))
}

fn report_preinit_after_install(module_id: &str) {
    if let Err(e) = regenerate_preinit() {
        warn!("regenerate preinit failed: {e:#}");
    }
    if let Some((state, message)) = crate::preinit::status_of(module_id)
        && state != "ok"
    {
        println!("! preinit will not take effect: {state} {message}");
    }
}

pub fn undo_uninstall_module(id: &str) -> Result<()> {
    validate_module_id(id)?;
    let _mutation_lock = lock_install_mutations()?;
    recover_install_guards()?;

    let module_path = Path::new(defs::MODULE_DIR).join(id);
    if !module_path.exists() {
        // A module that was installed but not activated yet lives only in
        // modules_update. "Undo uninstall" on it means clearing a remove marker
        // there (or succeeding as a no-op when there is none).
        let pending = Path::new(MODULE_UPDATE_DIR).join(id);
        ensure!(pending.is_dir(), "Module {id} not found");
        let remove_file = pending.join(defs::REMOVE_FILE_NAME);
        if remove_file.exists() {
            std::fs::remove_file(&remove_file)
                .with_context(|| format!("Failed to delete remove file for module '{id}'"))?;
            info!("Removed the remove mark for pending module {id}");
        }
        return Ok(());
    }

    // Remove the remove mark
    let remove_file = module_path.join(defs::REMOVE_FILE_NAME);
    if remove_file.exists() {
        std::fs::remove_file(&remove_file)
            .with_context(|| format!("Failed to delete remove file for module '{id}'"))?;
        info!("Removed the remove mark for module {id}");
    }

    if let Err(e) = regenerate_preinit() {
        warn!("regenerate preinit failed: {e:#}");
    }

    Ok(())
}

pub fn uninstall_module(id: &str) -> Result<()> {
    validate_module_id(id)?;
    let _mutation_lock = lock_install_mutations()?;
    recover_install_guards()?;

    let module_path = Path::new(defs::MODULE_DIR).join(id);
    if !module_path.exists() {
        // Pending install (modules_update) never activated: drop it right away
        // instead of failing with "Module not found" until the next reboot.
        let pending = Path::new(MODULE_UPDATE_DIR).join(id);
        if pending.is_dir() {
            remove_dir_all(&pending)
                .with_context(|| format!("Failed to remove pending module '{id}'"))?;
            info!("Removed pending module {id} from the update dir");
            if let Err(e) = regenerate_preinit() {
                warn!("regenerate preinit failed: {e:#}");
            }
            return Ok(());
        }
        bail!("Module {id} not found");
    }

    // Mark for removal. `create_new` + O_NOFOLLOW: a module must not be able to
    // plant a symlink named `remove` and make us truncate an arbitrary root file.
    let remove_file = module_path.join(defs::REMOVE_FILE_NAME);
    ensure_file_exists(remove_file).with_context(|| "Failed to create remove file")?;

    // 卸载后旧激活备份不能把模块“复活”。
    let activation_backup = Path::new(INSTALL_GUARD_ROOT).join(".activation").join(id);
    if guard_exists(&activation_backup).unwrap_or(false) {
        let _ = remove_dir_all(&activation_backup);
    }

    info!("Module {id} marked for removal");

    if let Err(e) = regenerate_preinit() {
        warn!("regenerate preinit failed: {e:#}");
    }

    Ok(())
}

pub fn run_action(id: &str) -> Result<()> {
    validate_module_id(id)?;
    ksucalls::ensure_uapi_version_matched()?;

    let action_script_path = format!("/data/adb/modules/{id}/action.sh");
    exec_script(&action_script_path, ScriptWait::Forever)
}

pub fn enable_module(id: &str) -> Result<()> {
    validate_module_id(id)?;
    let _mutation_lock = lock_install_mutations()?;
    recover_install_guards()?;

    let module_path = Path::new(defs::MODULE_DIR).join(id);
    ensure!(module_path.exists(), "Module {id} not found");

    let disable_path = module_path.join(defs::DISABLE_FILE_NAME);
    if disable_path.exists() {
        std::fs::remove_file(&disable_path).with_context(|| {
            format!("Failed to remove disable file: {}", disable_path.display())
        })?;
        info!("Module {id} enabled");
    }

    if let Err(e) = regenerate_preinit() {
        warn!("regenerate preinit failed: {e:#}");
    }

    Ok(())
}

pub fn disable_module(id: &str) -> Result<()> {
    validate_module_id(id)?;
    let _mutation_lock = lock_install_mutations()?;
    recover_install_guards()?;

    let module_path = Path::new(defs::MODULE_DIR).join(id);
    ensure!(module_path.exists(), "Module {id} not found");

    let disable_path = module_path.join(defs::DISABLE_FILE_NAME);
    ensure_file_exists(disable_path)?;

    // A user-disabled module must survive the Zygisk self-heal at next boot,
    // which re-enables anything carrying the abort signature (`disable` +
    // `.abort_msg`). Dropping a leftover `.abort_msg` here marks this disable
    // as an explicit user decision. The marker is Zygisk-owned; no KernelSU
    // module system uses it.
    let abort_path = module_path.join(defs::ABORT_MSG_FILE_NAME);
    if abort_path.is_file() {
        let _ = std::fs::remove_file(&abort_path);
    }

    info!("Module {id} disabled");

    if let Err(e) = regenerate_preinit() {
        warn!("regenerate preinit failed: {e:#}");
    }

    Ok(())
}

/// Safe mode holds the mutation lock and may proceed even if recovery failed.
pub fn disable_all_modules() -> Result<()> {
    mark_all_modules(defs::DISABLE_FILE_NAME)?;
    if let Err(e) = regenerate_preinit() {
        warn!("regenerate preinit failed: {e:#}");
    }
    Ok(())
}

/// Caller holds the mutation lock through marking and pruning.
pub fn uninstall_all_modules() -> Result<()> {
    info!("Uninstalling all modules");
    mark_all_modules(defs::REMOVE_FILE_NAME)?;
    if let Err(e) = regenerate_preinit() {
        warn!("regenerate preinit failed: {e:#}");
    }
    Ok(())
}

fn mark_all_modules(flag_file: &str) -> Result<()> {
    // we assume the module dir is already mounted
    let dir = std::fs::read_dir(defs::MODULE_DIR)?;
    for entry in dir.flatten() {
        let path = entry.path();
        let flag = path.join(flag_file);
        if let Err(e) = ensure_file_exists(flag) {
            warn!("Failed to mark module: {}: {e}", path.display());
        }
    }

    Ok(())
}

/// Parse module.prop content into a key-value map.
///
/// Uses plain `key=value` line parsing (split on the first '='), which is
/// more tolerant than java_properties for values containing spaces, parens or
/// commas (e.g. `version=1.3.4 (746-d1b76b3-release)`, `author=5ec1cff, Nullptr`).
fn parse_module_prop(content: &[u8]) -> HashMap<String, String> {
    let text = String::from_utf8_lossy(content);
    let mut prop_map: HashMap<String, String> = HashMap::new();
    for line in text.lines() {
        let line = line.trim();
        if line.is_empty() || line.starts_with('#') || line.starts_with('!') {
            continue;
        }
        let Some((key, value)) = line.split_once('=') else {
            continue;
        };
        prop_map.insert(key.trim().to_string(), value.trim().to_string());
    }
    prop_map
}

/// Read module.prop from the given module path and return as a HashMap
pub fn read_module_prop(module_path: &Path) -> Result<HashMap<String, String>> {
    let module_prop = module_path.join("module.prop");
    ensure!(
        module_prop.exists(),
        "module.prop not found in {}",
        module_path.display()
    );

    let content = std::fs::read(&module_prop)
        .with_context(|| format!("Failed to read module.prop: {}", module_prop.display()))?;

    Ok(parse_module_prop(&content))
}

/// Resolve a module icon path to an absolute on-disk path
fn resolve_module_icon_path(
    module_prop_map: &mut HashMap<String, String>,
    key: &str,
    module_path: &Path,
) {
    if let Some(icon_value) = module_prop_map.get(key) {
        let icon_value = icon_value.trim();
        if icon_value.is_empty() {
            return;
        }
        let path = std::path::Path::new(icon_value);
        if path.is_absolute() {
            log::warn!(
                "Rejected {} with absolute path for module {}: {}",
                key,
                module_prop_map.get("id").map_or("", String::as_str),
                icon_value
            );
            return;
        }
        let has_parent = path
            .components()
            .any(|c| matches!(c, std::path::Component::ParentDir));
        if has_parent {
            log::warn!(
                "Rejected {} with parent traversal for module {}: {}",
                key,
                module_prop_map.get("id").map_or("", String::as_str),
                icon_value
            );
            return;
        }
        let candidate = module_path.join(path);
        if candidate.exists() && candidate.is_file() {
            if let Some(s) = candidate.to_str() {
                module_prop_map.insert(key.to_owned(), s.to_string());
            }
        } else {
            log::debug!(
                "{} not found for module {}: {}",
                key,
                module_prop_map.get("id").map_or("", String::as_str),
                candidate.display()
            );
        }
    }
}

fn list_module(path: &str) -> Vec<HashMap<String, String>> {
    // Load all module configs once to minimize I/O overhead
    let all_configs = match crate::module_config::get_all_module_configs() {
        Ok(configs) => configs,
        Err(e) => {
            warn!("Failed to load module configs: {e}");
            HashMap::new()
        }
    };

    let preinit_states = crate::preinit::module_states();

    // first check enabled modules
    let dir = std::fs::read_dir(path);
    let Ok(dir) = dir else {
        return Vec::new();
    };

    let mut modules: Vec<HashMap<String, String>> = Vec::new();

    for entry in dir.flatten() {
        let path = entry.path();
        info!("path: {}", path.display());

        if !path.join("module.prop").exists() {
            continue;
        }

        let mut module_prop_map = match read_module_prop(&path) {
            Ok(prop) => prop,
            Err(e) => {
                warn!("Failed to read module.prop for {}: {e}", path.display());
                continue;
            }
        };

        // If id is missing or empty, use directory name as fallback
        if !module_prop_map.contains_key("id") || module_prop_map["id"].is_empty() {
            if let Some(id) = entry.file_name().to_str() {
                info!("Use dir name as module id: {id}");
                module_prop_map.insert("id".to_owned(), id.to_owned());
            } else {
                info!("Failed to get module id from dir name");
                continue;
            }
        }

        // Always materialize name/author/version/versionCode/description so the
        // manager never renders "Unknown" for a module whose module.prop omits
        // them (or had them rewritten/truncated by customize.sh). The fallback
        // name is computed up-front: calling module_prop_map.get() inside an
        // entry() closure would conflict with the mutable borrow entry() holds.
        let fallback_name = module_prop_map.get("id").cloned().unwrap_or_default();
        module_prop_map
            .entry("name".to_owned())
            .or_insert(fallback_name);
        module_prop_map.entry("author".to_owned()).or_default();
        module_prop_map.entry("version".to_owned()).or_default();
        module_prop_map
            .entry("versionCode".to_owned())
            .or_insert_with(|| "0".to_owned());
        module_prop_map.entry("description".to_owned()).or_default();

        // Add enabled, update, remove, web, action flags
        let enabled = !path.join(defs::DISABLE_FILE_NAME).exists();
        let update = path.join(defs::UPDATE_FILE_NAME).exists();
        let remove = path.join(defs::REMOVE_FILE_NAME).exists();
        let web = path.join(defs::MODULE_WEB_DIR).exists();
        let action = path.join(defs::MODULE_ACTION_SH).exists();
        let need_mount = path.join("system").exists() && !path.join("skip_mount").exists();

        module_prop_map.insert("enabled".to_owned(), enabled.to_string());
        module_prop_map.insert("update".to_owned(), update.to_string());
        module_prop_map.insert("remove".to_owned(), remove.to_string());
        module_prop_map.insert("web".to_owned(), web.to_string());
        module_prop_map.insert("action".to_owned(), action.to_string());
        module_prop_map.insert("mount".to_owned(), need_mount.to_string());
        if let Some(state) = module_prop_map
            .get("id")
            .and_then(|id| preinit_states.get(id.as_str()))
        {
            module_prop_map.insert("preinit".to_owned(), state.clone());
        }

        resolve_module_icon_path(&mut module_prop_map, "actionIcon", &path);
        resolve_module_icon_path(&mut module_prop_map, "webuiIcon", &path);

        // Apply module config overrides and extract managed features
        if let Some(module_id) = module_prop_map.get("id")
            && let Some(config) = all_configs.get(module_id.as_str())
        {
            // Apply override.description
            if let Some(desc) = config.get("override.description") {
                module_prop_map.insert("description".to_owned(), desc.clone());
            }

            // Extract managed features from manage.* config entries
            let managed_features: Vec<String> = config
                .iter()
                .filter_map(|(k, v)| {
                    if k.starts_with("manage.") && crate::module_config::parse_bool_config(v) {
                        k.strip_prefix("manage.")
                            .map(std::string::ToString::to_string)
                    } else {
                        None
                    }
                })
                .collect();

            if !managed_features.is_empty() {
                module_prop_map.insert("managedFeatures".to_owned(), managed_features.join(","));
            }
        }

        modules.push(module_prop_map);
    }

    modules
}

pub fn list_modules() -> Result<()> {
    let modules = list_module(defs::MODULE_DIR);
    println!("{}", serde_json::to_string_pretty(&modules)?);
    Ok(())
}

/// Get all managed features from active modules
/// Modules declare managed features via config system (manage.<feature>=true)
/// Returns: HashMap<ModuleId, Vec<ManagedFeature>>
pub fn get_managed_features() -> Result<HashMap<String, Vec<String>>> {
    let mut managed_features_map: HashMap<String, Vec<String>> = HashMap::new();

    foreach_active_module(|module_path| {
        // Get module ID
        let Some(module_id) = module_path.file_name().and_then(|n| n.to_str()) else {
            warn!(
                "Failed to get module id from path: {}",
                module_path.display()
            );
            return Ok(());
        };

        // Read module config
        let config = match crate::module_config::merge_configs(module_id) {
            Ok(c) => c,
            Err(e) => {
                warn!("Failed to merge configs for module '{module_id}': {e}");
                return Ok(()); // Skip this module
            }
        };

        // Extract manage.* config entries
        let mut feature_list = Vec::new();
        for (key, value) in &config {
            if key.starts_with("manage.") {
                // Parse feature name
                if let Some(feature_name) = key.strip_prefix("manage.")
                    && crate::module_config::parse_bool_config(value)
                {
                    feature_list.push(feature_name.to_string());
                }
            }
        }

        if !feature_list.is_empty() {
            managed_features_map.insert(module_id.to_string(), feature_list);
        }

        Ok(())
    })?;

    Ok(managed_features_map)
}

#[cfg(test)]
mod install_guard_tests {
    use super::*;

    fn interrupted_hot_install(moves: u8, had_live: bool, had_pending: bool) -> Result<()> {
        let fixture = tempfile::tempdir()?;
        let stage_parent = fixture.path().join("staging");
        let live_parent = fixture.path().join("modules");
        let dir = fixture.path().join("journal");
        let live = live_parent.join("sample");
        let stage = stage_parent.join("sample");
        for path in [&dir, &stage, &live] {
            std::fs::create_dir_all(path)?;
        }
        ensure_file_exists(dir.join("prepared"))?;
        ensure_file_exists(dir.join(HOT_SWAP))?;
        std::fs::write(stage.join("payload"), "new")?;
        std::fs::write(live.join("module.prop"), "new metadata")?;
        if had_live {
            ensure_file_exists(dir.join("had-live"))?;
            std::fs::write(dir.join("module.prop"), "old metadata")?;
            std::fs::write(live.join("payload"), "old live")?;
        }
        if had_pending {
            ensure_file_exists(dir.join("had-pending"))?;
            let pending = dir.join("pending");
            std::fs::create_dir(&pending)?;
            std::fs::write(pending.join("payload"), "old pending")?;
        }
        if moves >= 1 {
            rename(&live, dir.join(HOT_LIVE))?;
        }
        if moves == 2 {
            rename(&stage, &live)?;
        }

        restore_install_guard(&dir, &stage, &live)?;
        assert!(!dir.exists());
        if had_live {
            assert_eq!(std::fs::read_to_string(live.join("payload"))?, "old live");
            assert_eq!(
                std::fs::read_to_string(live.join("module.prop"))?,
                "old metadata"
            );
        } else {
            assert!(!live.exists());
        }
        if had_pending {
            assert_eq!(
                std::fs::read_to_string(stage.join("payload"))?,
                "old pending"
            );
        } else {
            assert!(!stage.exists());
        }
        Ok(())
    }

    #[test]
    fn hot_install_recovery_before_first_rename() -> Result<()> {
        interrupted_hot_install(0, true, true)
    }

    #[test]
    fn hot_install_recovery_between_renames() -> Result<()> {
        interrupted_hot_install(1, true, true)
    }

    #[test]
    fn hot_install_recovery_after_activation() -> Result<()> {
        interrupted_hot_install(2, true, true)
    }

    #[test]
    fn hot_install_recovery_after_first_install() -> Result<()> {
        interrupted_hot_install(2, false, false)
    }
}
