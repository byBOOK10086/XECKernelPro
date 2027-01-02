use anyhow::{Context, Error, Result, bail};
use rustix::fs::{Mode, OFlags, open};
use rustix::process::setpgid;
use rustix::stdio::{dup2_stderr, dup2_stdin, dup2_stdout};
use std::{
    ffi::{CStr, CString, c_char, c_void},
    fs::{File, OpenOptions, create_dir_all, remove_file},
    io::{
        ErrorKind::{AlreadyExists, NotFound},
        Write,
    },
    path::Path,
    process::Command,
};

use crate::defs::KSU_TEMP_BACKUP_DIR_NAME;
use crate::{assets, boot_patch, daemon_links, defs, ksucalls, module, restorecon};
#[allow(unused_imports)]
use std::fs::{Permissions, set_permissions};
use std::os::unix::prelude::PermissionsExt;

use std::path::PathBuf;

use crate::boot_patch::BootRestoreArgs;

use rustix::{
    process,
    thread::{LinkNameSpaceType, move_into_link_name_space},
};

type PropertyReadCallback = unsafe extern "C" fn(*mut c_void, *const c_char, *const c_char, u32);

unsafe extern "C" {
    fn __system_property_find(name: *const c_char) -> *const c_void;
    fn __system_property_read_callback(
        property_info: *const c_void,
        callback: PropertyReadCallback,
        cookie: *mut c_void,
    );
}

#[macro_export]
macro_rules! debug_select {
    ($debug:expr, $release:expr) => {{
        #[cfg(debug_assertions)]
        {
            $debug
        }
        #[cfg(not(debug_assertions))]
        {
            $release
        }
    }};
}

pub fn ensure_clean_dir(dir: impl AsRef<Path>) -> Result<()> {
    let path = dir.as_ref();
    log::debug!("ensure_clean_dir: {}", path.display());
    if path.exists() {
        log::debug!("ensure_clean_dir: {} exists, remove it", path.display());
        std::fs::remove_dir_all(path)?;
    }
    Ok(std::fs::create_dir_all(path)?)
}

pub fn ensure_file_exists<T: AsRef<Path>>(file: T) -> Result<()> {
    match File::options().write(true).create_new(true).open(&file) {
        std::result::Result::Ok(_) => Ok(()),
        Err(err) => {
            if err.kind() == AlreadyExists && file.as_ref().is_file() {
                Ok(())
            } else {
                Err(Error::from(err))
                    .with_context(|| format!("{} is not a regular file", file.as_ref().display()))
            }
        }
    }
}

pub fn ensure_dir_exists<T: AsRef<Path>>(dir: T) -> Result<()> {
    let result = create_dir_all(&dir);
    if dir.as_ref().is_dir() && result.is_ok() {
        Ok(())
    } else {
        bail!("{} is not a regular directory", dir.as_ref().display())
    }
}

pub fn ensure_binary<T: AsRef<Path>>(
    path: T,
    contents: &[u8],
    preserve_existing: bool,
) -> Result<()> {
    let path = path.as_ref();
    if contents.is_empty() {
        bail!("refusing to install empty binary: {}", path.display());
    }
    let parent = path.parent().ok_or_else(|| {
        anyhow::anyhow!("{} does not have parent directory", path.to_string_lossy())
    })?;
    ensure_dir_exists(parent)?;

    if preserve_existing {
        if let Ok(meta) = std::fs::symlink_metadata(path) {
            if meta.file_type().is_symlink() || usable_binary(path) {
                return Ok(());
            }
            if let Err(e) = remove_file(path)
                && e.kind() != NotFound
            {
                return Err(Error::from(e))
                    .with_context(|| format!("failed to unlink {}", path.display()));
            }
        }
        let mut staged = tempfile::NamedTempFile::new_in(parent)?;
        staged.write_all(contents)?;
        staged
            .as_file()
            .set_permissions(Permissions::from_mode(0o755))?;
        return match staged.persist_noclobber(path) {
            std::result::Result::Ok(_) => Ok(()),
            Err(e) if e.error.kind() == AlreadyExists => Ok(()),
            Err(e) => Err(e.into()),
        };
    }

    let mut staged = tempfile::NamedTempFile::new_in(parent)?;
    staged.write_all(contents)?;
    staged
        .as_file()
        .set_permissions(Permissions::from_mode(0o755))?;
    staged.persist(path).map_err(|e| e.error)?;
    Ok(())
}

pub fn usable_binary<T: AsRef<Path>>(path: T) -> bool {
    let path = path.as_ref();
    std::fs::metadata(path).is_ok_and(|meta| {
        meta.is_file() && meta.len() > 0 && meta.permissions().mode() & 0o111 != 0
    })
}

unsafe extern "C" fn property_read_callback(
    cookie: *mut c_void,
    _name: *const c_char,
    value: *const c_char,
    _serial: u32,
) {
    if cookie.is_null() || value.is_null() {
        return;
    }

    let result = unsafe { &mut *cookie.cast::<Option<String>>() };
    let value = unsafe { CStr::from_ptr(value) };
    *result = Some(value.to_string_lossy().into_owned());
}

pub fn getprop(name: &str) -> Option<String> {
    let name = CString::new(name).ok()?;
    let property_info = unsafe { __system_property_find(name.as_ptr()) };
    if property_info.is_null() {
        return None;
    }

    let mut value = None;
    unsafe {
        __system_property_read_callback(
            property_info,
            property_read_callback,
            std::ptr::addr_of_mut!(value).cast(),
        );
    }
    value
}

pub fn is_safe_mode() -> bool {
    // 产品策略（XEC 内核）：安全模式恒关闭 —— kernel/runtime/ksud_integration.c 的
    // `ksu_is_safe_mode()` 直接返回 false，只保留音量下键停止输入 hook 的副作用。
    //
    // 这里**不能**再读 `persist.sys.safemode` / `ro.sys.safemode`：那是 Magisk 时代的
    // ROM 属性，部分 ROM/旧安装会残留为 1。照读的后果是 post-fs-data 走进
    // `disable_all_modules()` 并跳过全部模块启动 —— 用户看到的就是「所有模块都不生效」
    // （且 uninstall 的 remove 标记也永远不被 prune 处理）。
    //
    // 挂载态（<5.10）由 Magisk 管理模块，ksud 不参与其安全模式判断。
    if is_mount_state() {
        return false;
    }
    let safemode = ksucalls::check_kernel_safemode();
    log::info!("kernel_safemode: {safemode}");
    safemode
}

/// True only when Magisk really owns the module tree on this boot (mount state).
///
/// On a kernel-state device a leftover `/data/adb/magisk` or `magisk.db` (common
/// after migrating from Magisk) must not make ksud skip post-fs-data / service /
/// boot-completed — that would silently disable every module and block uninstall.
pub fn foreign_magisk_owns_modules() -> bool {
    is_mount_state() && has_magisk_installed()
}

pub fn switch_mnt_ns(pid: i32) -> Result<()> {
    use rustix::{
        fd::AsFd,
        fs::{Mode, OFlags, open},
    };
    let path = format!("/proc/{pid}/ns/mnt");
    let fd = open(path, OFlags::RDONLY, Mode::from_raw_mode(0))?;
    let current_dir = std::env::current_dir();
    move_into_link_name_space(fd.as_fd(), Some(LinkNameSpaceType::Mount))?;
    if let std::result::Result::Ok(current_dir) = current_dir {
        let _ = std::env::set_current_dir(current_dir);
    }
    Ok(())
}

fn switch_cgroup(grp: &str, pid: u32) {
    let path = Path::new(grp).join("cgroup.procs");
    if !path.exists() {
        return;
    }

    let fp = OpenOptions::new().append(true).open(path);
    if let std::result::Result::Ok(mut fp) = fp {
        let _ = write!(fp, "{pid}");
    }
}

pub fn switch_cgroups() {
    let pid = std::process::id();
    switch_cgroup("/acct", pid);
    switch_cgroup("/dev/cg2_bpf", pid);
    switch_cgroup("/sys/fs/cgroup", pid);

    if getprop("ro.config.per_app_memcg")
        .as_ref()
        .is_none_or(|prop| prop != "false")
    {
        switch_cgroup("/dev/memcg/apps", pid);
    }
}

pub fn umask(mask: u32) {
    process::umask(rustix::fs::Mode::from_raw_mode(mask));
}

/// 是否**真的**装了 Magisk（决定要不要把模块流水线让给 Magisk）。
///
/// 判定只能基于"Magisk 自己的东西"，**绝不能看 `which magisk`**，也绝不能只看
/// `/data/adb/magisk` 这个目录本身：目录存在不等于装了 Magisk（空目录、残留目录、
/// 别人往里面放的文件都算），一旦误判就会跳过整条模块流水线、管理器还会显示
/// "因与 Magisk 有冲突，所有模块不可用" —— 这是把自己锁死。
///
/// 铁证二选一：
/// * `/data/adb/magisk.db` —— magiskd 的策略库，只有真跑过 Magisk 才会有；
/// * `/data/adb/magisk/{magisk64,magisk32,magiskinit,magiskboot}` —— Magisk 自己的二进制。
pub fn has_magisk_installed() -> bool {
    if Path::new("/data/adb/magisk.db").exists() {
        return true;
    }
    let dir = PathBuf::from(defs::ADB_DIR).join("magisk");
    ["magisk64", "magisk32", "magiskinit", "magiskboot"]
        .iter()
        .any(|name| dir.join(name).exists())
}

/// 抹掉旧版内核态（LKM/GKI）在设备上留下的 Magisk 模仿痕迹。
///
/// 产品硬约束（用户裁决）：**内核态设备上不允许出现任何 Magisk 的东西；挂载态设备上
/// 不允许出现任何内核态（LKM/GKI）的东西 —— 两个 root 形态完全独立。**
///
/// 曾经的"Magisk 兼容层"会往设备上放三种货真价实的 Magisk 指纹：
/// 1. `bin/magisk` 调用名（软链到我们的 daemon）；
/// 2. `/data/adb/magisk/` 目录（哪怕里面只有我们一个标记文件）；
/// 3. `magisk --path` 建出来的 `/debug_ramdisk/.magisk`、`/sbin/.magisk`。
///
/// 只要其中任意一条在，Zygisk Next 这类按"root 实现"探测的组件就会在同一台设备上
/// 同时看到 Magisk 和 KernelSU，直接判成"检测到多个 root 实现"并停摆 —— 兼容层
/// 本身已经从代码里整体删除，这里负责把**已经装过旧版的设备**收干净。
///
/// 只删确证属于我们的残留：真 Magisk 的任何一个铁证存在时立刻返回，绝不碰别人的东西。
pub fn purge_magisk_impersonation() {
    if has_magisk_installed() {
        return;
    }

    // 1) `bin/magisk` 调用名：只在它确实指向我们自己的 daemon 时才删，
    //    免得误删用户/其他工具自己放的东西。
    //    模式位置写全路径 `std::result::Result::Ok`：本文件 `use anyhow::...Ok`，
    //    裸 `Ok(..)` 会被解析成函数调用（E0532），而 `.ok()` + `Some(..)` 又会被
    //    `clippy::match_result_ok` 判冗余（`-Dwarnings` 下编译失败）。全路径两头都满足。
    let link = PathBuf::from(defs::BINARY_DIR).join("magisk");
    if let std::result::Result::Ok(target) = std::fs::read_link(&link) {
        let daemon = Path::new(defs::DAEMON_PATH);
        if target.as_path() == daemon || target.file_name() == daemon.file_name() {
            let _ = std::fs::remove_file(&link);
        }
    }

    // 2) `/data/adb/magisk/`：我们只往里放过一个标记文件。删掉标记后目录若为空
    //    就删目录（`remove_dir` 遇到非空目录会失败，正好当保险）。
    let dir = PathBuf::from(defs::ADB_DIR).join("magisk");
    let marker = dir.join(defs::MAGISK_LEGACY_MARKER);
    if marker.exists() {
        let _ = std::fs::remove_file(&marker);
    }
    let _ = std::fs::remove_dir(&dir);

    // 3) `magisk --path` 当过的 MAGISTMP：只删空目录，里面有任何真实文件都不动。
    for tmp in ["/debug_ramdisk/.magisk", "/sbin/.magisk"] {
        let _ = std::fs::remove_dir(tmp);
    }

    // 4) Zygisk Next / ReZygisk 判定"这台设备有 Magisk"的**真正**依据是这四个位置：
    //    `/sbin/{magisk,magisk32,magisk64}` 与 `/debug_ramdisk/{magisk,magisk32,magisk64}`
    //    （见 ReZygisk `zygiskd/src/root_impl/magisk.c`：命中即执行 `magisk -V`，
    //    版本够新就算一家 Supported，再叠上 KernelSU 就是 Multiple → 停摆）。
    //    真 Magisk 在那儿放的是真二进制；我们只删**指向自己 daemon 的软链**，
    //    其余形态（真文件、指向别处的链接）一律不碰。
    let daemon = Path::new(defs::DAEMON_PATH);
    for probe in [
        "/sbin/magisk",
        "/sbin/magisk32",
        "/sbin/magisk64",
        "/debug_ramdisk/magisk",
        "/debug_ramdisk/magisk32",
        "/debug_ramdisk/magisk64",
    ] {
        let path = Path::new(probe);
        let std::result::Result::Ok(target) = std::fs::read_link(path) else {
            continue;
        };
        if target.as_path() == daemon || target.file_name() == daemon.file_name() {
            let _ = std::fs::remove_file(path);
        }
    }
}

const OFFICIAL_DAEMON_PATHS: [&str; 2] =
    [defs::OFFICIAL_DAEMON_PATH, defs::OFFICIAL_DAEMON_LINK_PATH];

pub fn independent_ksud_path() -> Result<Option<&'static str>> {
    let daemon = Path::new(defs::DAEMON_PATH);
    for path in OFFICIAL_DAEMON_PATHS {
        if daemon_links::is_independent(daemon, Path::new(path))
            .with_context(|| format!("failed to inspect {path}"))?
        {
            return Ok(Some(path));
        }
    }
    Ok(None)
}

fn link_ksud_to_bin() -> Result<()> {
    let daemon = Path::new(defs::DAEMON_PATH);
    if !daemon.try_exists()? {
        return Ok(());
    }

    daemon_links::create_alias(daemon, Path::new(defs::DAEMON_LINK_PATH))
        .context("failed to create the xudc binary link")?;
    if independent_ksud_path()?.is_none() {
        for path in OFFICIAL_DAEMON_PATHS {
            daemon_links::create_alias(daemon, Path::new(path))
                .with_context(|| format!("failed to link {path} -> {}", daemon.display()))?;
        }
    }
    Ok(())
}

/// 当前设备是不是**挂载态**（<5.10 的非 GKI 内核）？
///
/// 非 Android 构建（CI 里的 x86_64 检查）没有内核版本可读，一律按内核态处理 ——
/// 内核态那条路才是"什么额外东西都不铺"的安全默认值。
///
/// 写 `pub` 而不是 `pub(crate)`：外层模块是 crate 根的私有模块，`pub(crate)`
/// 会被 `clippy::redundant_pub_crate` 判成冗余（`-Dwarnings` 下直接编译失败，
/// `boot_patch.rs` 与 `main.rs` 里各留过一条同样的注释）。
pub fn is_mount_state() -> bool {
    #[cfg(target_os = "android")]
    {
        crate::root_mode::current() == crate::root_mode::RootMode::MountState
    }
    #[cfg(not(target_os = "android"))]
    {
        false
    }
}

/// Re-assert the KernelSU-compatibility daemon links.
///
/// `install()` already creates them, but they live on `/data`, so anything that
/// wipes `/data/adb` (flashing a new boot image without reinstalling, cleaner
/// apps, manual `rm`) silently removes them and every Zygisk consumer goes back
/// to reporting "no KernelSU". The boot path calls this before any module script
/// runs so the official layout is guaranteed to be in place first.
pub fn refresh_daemon_links() -> Result<()> {
    // 挂载态设备不铺内核态的布局：`/data/adb/ksu/bin/{ksud,xudc}` 正是 Zygisk Next
    // 这类组件用来判定"内核态 root"的指纹，挂载态设备上一个都不许出现（反之亦然）。
    if is_mount_state() {
        return Ok(());
    }

    link_ksud_to_bin()?;
    if let Err(error) = daemon_links::reconcile_own_bin_links_if_ours() {
        log::warn!("failed to reconcile own bin links: {error}");
    }

    // 同一时刻把旧版 Magisk 兼容层的残留收干净：兼容层会在 `bin/` 下装一个
    // `magisk` 调用名、在 `/data/adb/magisk/` 放标记，这两样都会让 Zygisk Next
    // 在同一台设备上同时看到 Magisk 与 KernelSU，直接判成"多个 root 实现"停摆。
    purge_magisk_impersonation();
    Ok(())
}

fn replace_daemon_binary(
    source: &Path,
    destination: &Path,
    prepare: impl FnOnce(&Path) -> Result<()>,
) -> Result<()> {
    let parent = destination.parent().context("daemon path has no parent")?;
    let staged = tempfile::NamedTempFile::new_in(parent).context("stage daemon binary")?;
    std::fs::copy(source, staged.path()).context("copy daemon binary")?;
    prepare(staged.path())?;
    staged.as_file().sync_all().context("sync daemon binary")?;
    staged
        .persist(destination)
        .context("replace daemon binary")?;
    Ok(())
}

pub fn install(libadbroot: Option<PathBuf>, data_path: Option<PathBuf>) -> Result<()> {
    // 两个 root 形态互斥：内核态安装会铺 `/data/adb/xudc` + `/data/adb/ksu/bin/*`
    // 这一整套 KernelSU 布局（Zygisk Next 之类正是按它认定"内核态 root"），
    // 挂载态设备（<5.10）绝不能出现它们。挂载态的用户态部分走
    // `xudc install-mount-state`（只写 `/data/adb/xecpro`）。
    if is_mount_state() {
        bail!(
            "这台设备是挂载态 root（<5.10 非 GKI 内核），不走内核态安装路径：\
             请用 `xudc install-mount-state`，两个形态不会共存"
        );
    }

    ensure_dir_exists(defs::ADB_DIR)?;
    replace_daemon_binary(
        // The running executable can be the same file as the install target.
        Path::new("/proc/self/exe"),
        Path::new(defs::DAEMON_PATH),
        |path| restorecon::lsetfilecon(path, restorecon::KSU_CON),
    )?;
    // install binary assets
    assets::ensure_binaries(false).with_context(|| "Failed to extract assets")?;

    link_ksud_to_bin()?;

    // 安装新版本时就把旧版 Magisk 兼容层的残留收干净，不必等到下次重启：
    // 装完新 APK 立刻是干净的，Zygisk Next 下一次探测就能正常工作。
    purge_magisk_impersonation();

    if let Some(libadbroot) = libadbroot {
        ensure_dir_exists(defs::LIBRARY_DIR)?;
        let _ = std::fs::remove_file(defs::LIBADBROOT_PATH);
        let _ = std::fs::copy(libadbroot, defs::LIBADBROOT_PATH);
    }

    if let Some(data_path) = data_path {
        let backup_path = data_path.join(KSU_TEMP_BACKUP_DIR_NAME);
        if backup_path.is_dir() {
            for ent in backup_path.read_dir()? {
                let ent = ent?;
                if ent.file_type().is_ok_and(|v| v.is_file()) {
                    let name = ent.file_name().to_string_lossy().to_string();
                    let target = format!("{}{name}", defs::KSU_BACKUP_DIR);
                    let migratable = name.starts_with(defs::KSU_BACKUP_FILE_PREFIX)
                        || name.starts_with(defs::BOOT_TXN_BACKUP_PREFIX)
                        || name == defs::BOOT_TXN_STATE
                        || name == defs::BOOT_TXN_STATE_TMP;
                    if migratable && std::fs::rename(ent.path(), &target).is_err() {
                        std::fs::copy(ent.path(), &target).with_context(|| {
                            format!("failed to move {} -> {target}", ent.path().display())
                        })?;
                        log::info!("move boot backup {name}");
                    }
                }
            }
            std::fs::remove_dir_all(&backup_path)?;
        }
    }

    Ok(())
}

pub fn uninstall(package_name: &str) -> Result<()> {
    let daemon = Path::new(defs::DAEMON_PATH);
    if let Some(path) = independent_ksud_path()? {
        bail!("cannot uninstall shared KernelSU state while {path} is independently managed");
    }
    if Path::new(defs::MODULE_DIR).exists() {
        let _mutation_lock = module::lock_install_mutations()?;
        module::recover_install_guards()?;
        println!("- Uninstall modules..");
        module::uninstall_all_modules()?;
        module::prune_modules()?;
    }
    // The fork deliberately restores the stock image *before* wiping
    // `WORKING_DIR`: the stock backup (`ksu_backup_*`) lives there. Upstream's
    // only change in this function is dropping the new vold preinit dir too, so
    // that one removal is ported into the fork's (later) removal block below.
    println!("- Restore boot image..");
    boot_patch::restore(BootRestoreArgs {
        boot: None,
        flash: true,
        out: None,
        out_name: None,
    })?;
    println!("- Removing directories..");
    // Drop the KernelSU-compatibility links first, but only when they are ours
    // (never touch a genuine official `ksud` binary).
    for path in OFFICIAL_DAEMON_PATHS {
        if let Err(error) = daemon_links::remove_alias(daemon, Path::new(path)) {
            log::warn!("failed to remove daemon alias {path}: {error}");
        }
    }
    std::fs::remove_dir_all(defs::WORKING_DIR).ok();
    std::fs::remove_file(defs::DAEMON_PATH).ok();
    std::fs::remove_dir_all(defs::MODULE_DIR).ok();
    std::fs::remove_dir_all(defs::PREINIT_DIR_VOLD).ok();
    std::fs::remove_dir_all(defs::PREINIT_DIR_WATCHDOG).ok();
    std::fs::remove_dir_all(defs::PREINIT_DIR_DEFAULT).ok();
    println!("- Uninstall KernelSU manager..");
    Command::new("pm")
        .args(["uninstall", package_name])
        .spawn()?;
    println!("- Rebooting in 5 seconds..");
    std::thread::sleep(std::time::Duration::from_secs(5));
    Command::new("reboot").spawn()?;
    Ok(())
}

pub fn reset_std() -> Result<()> {
    let null_fd = open("/dev/null", OFlags::RDWR, Mode::empty())?;
    dup2_stdin(&null_fd)?;
    dup2_stdout(&null_fd)?;
    dup2_stderr(&null_fd)?;
    Ok(())
}

pub fn daemonize_with<F: FnOnce() -> Result<()>>(use_init_pgrp: bool, configure: F) -> Result<()> {
    if !create_daemon_impl(use_init_pgrp, configure)? {
        unsafe { libc::_exit(0) }
    }
    Ok(())
}

pub fn daemonize(use_init_pgrp: bool) -> Result<()> {
    daemonize_with(use_init_pgrp, || Ok(()))
}

pub fn create_daemon(use_init_pgrp: bool) -> Result<bool> {
    create_daemon_with(use_init_pgrp, || Ok(()))
}

pub fn create_daemon_with<F: FnOnce() -> Result<()>>(
    use_init_pgrp: bool,
    configure: F,
) -> Result<bool> {
    create_daemon_impl(use_init_pgrp, configure)
}

fn create_daemon_impl<F: FnOnce() -> Result<()>>(
    use_init_pgrp: bool,
    configure: F,
) -> Result<bool> {
    unsafe {
        let pid = libc::fork();
        if pid < 0 {
            bail!("fork error {}", std::io::Error::last_os_error());
        } else if pid > 0 {
            let mut status: i32 = -1;
            loop {
                if libc::waitpid(pid, &raw mut status, 0) < 0 {
                    if *libc::__errno() != libc::EINTR {
                        libc::_exit(1);
                    }
                } else {
                    break;
                }
            }
            if !libc::WIFEXITED(status) || libc::WEXITSTATUS(status) != 0 {
                bail!("child exited with unexpected status {status}")
            }
            return Ok(false);
        }
    }

    let do_configure = || -> Result<()> {
        detach_process_group(use_init_pgrp);
        switch_cgroups();
        configure()?;
        reset_std()?;

        unsafe {
            let pid = libc::fork();
            if pid < 0 {
                bail!("fork error {}", std::io::Error::last_os_error());
            } else if pid > 0 {
                libc::_exit(0);
            }
        }
        Ok(())
    };

    if let Err(e) = do_configure() {
        log::error!("failed to configure daemon: {e:?}");
        unsafe {
            libc::_exit(1);
        }
    }

    Ok(true)
}

pub fn detach_process_group(use_init_pgrp: bool) {
    if use_init_pgrp {
        if let Err(e) = ksucalls::set_init_pgrp() {
            log::error!("failed to switch to init group: {e:?}");
        } else {
            return;
        }
    }
    if let Err(e2) = setpgid(None, None) {
        log::error!("failed to set process group: {e2:?}");
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn daemon_upgrade_keeps_existing_entry_until_ready() -> Result<()> {
        let dir = tempfile::tempdir()?;
        let daemon = dir.path().join("xudc");
        let alias = dir.path().join("ksud");
        let source = dir.path().join("new-xudc");
        std::fs::write(&daemon, b"old")?;
        std::os::unix::fs::symlink(&daemon, &alias)?;
        std::fs::write(&source, b"new")?;
        std::fs::set_permissions(&source, Permissions::from_mode(0o755))?;

        let result = replace_daemon_binary(&source, &daemon, |_| bail!("prepare failed"));
        assert_eq!(result.unwrap_err().to_string(), "prepare failed");
        assert_eq!(std::fs::read(&alias)?, b"old");
        assert_eq!(std::fs::read_dir(dir.path())?.count(), 3);

        replace_daemon_binary(&source, &daemon, |staged| {
            assert_eq!(std::fs::read(staged)?, b"new");
            assert_eq!(std::fs::read(&alias)?, b"old");
            Ok(())
        })?;
        assert_eq!(std::fs::read(&alias)?, b"new");
        assert_eq!(
            std::fs::metadata(&daemon)?.permissions().mode() & 0o777,
            0o755
        );
        assert_eq!(std::fs::read_link(&alias)?, daemon);

        replace_daemon_binary(&daemon, &daemon, |_| Ok(()))?;
        assert_eq!(std::fs::read(&alias)?, b"new");
        Ok(())
    }

    #[test]
    fn shared_binary_install_preserves_existing_entries() -> Result<()> {
        let dir = tempfile::tempdir()?;
        let binary = dir.path().join("bin/tool");
        ensure_binary(&binary, b"original", true)?;
        ensure_binary(&binary, b"replacement", true)?;
        assert_eq!(std::fs::read(&binary)?, b"original");
        assert_eq!(
            std::fs::metadata(&binary)?.permissions().mode() & 0o777,
            0o755
        );

        let missing = dir.path().join("external-tool");
        let link = dir.path().join("bin/link");
        std::os::unix::fs::symlink(&missing, &link)?;
        ensure_binary(&link, b"replacement", true)?;
        assert_eq!(std::fs::read_link(&link)?, missing);
        Ok(())
    }

    #[test]
    fn ensure_binary_rejects_empty_contents() -> Result<()> {
        let dir = tempfile::tempdir()?;
        let binary = dir.path().join("bin/empty-tool");
        let error = ensure_binary(&binary, b"", false).unwrap_err();
        assert!(error.to_string().contains("empty binary"));
        assert!(!binary.exists());
        Ok(())
    }

    #[test]
    fn ensure_binary_repairs_empty_existing_regular_file() -> Result<()> {
        let dir = tempfile::tempdir()?;
        let binary = dir.path().join("bin/busybox");
        std::fs::create_dir_all(binary.parent().unwrap())?;
        std::fs::write(&binary, b"")?;
        ensure_binary(&binary, b"replacement", true)?;
        assert_eq!(std::fs::read(&binary)?, b"replacement");
        assert!(usable_binary(&binary));
        Ok(())
    }

    #[test]
    fn usable_binary_rejects_missing_empty_and_non_executable_files() -> Result<()> {
        let dir = tempfile::tempdir()?;
        let empty = dir.path().join("empty");
        let plain = dir.path().join("plain");
        let executable = dir.path().join("executable");
        std::fs::write(&empty, b"")?;
        std::fs::write(&plain, b"data")?;
        std::fs::write(&executable, b"data")?;
        set_permissions(&executable, Permissions::from_mode(0o755))?;
        assert!(!usable_binary(dir.path().join("missing")));
        assert!(!usable_binary(&empty));
        assert!(!usable_binary(&plain));
        assert!(usable_binary(&executable));
        Ok(())
    }
}
