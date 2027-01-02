use anyhow::{Context, Result, bail};
use clap::Parser;
use std::path::PathBuf;

use android_logger::Config;
use log::{LevelFilter, error, info};

use crate::boot_patch::{BootPatchArgs, BootRestoreArgs};
use crate::lkm_image::BootPatchV2Args;
#[cfg(target_arch = "aarch64")]
use crate::susfs;
use crate::{
    apk_sign, assets, builtin, debug, defs, init_event, keybox_omk, ksu_uapi, ksucalls, module,
    module_config, sulog, utils,
};

/// KernelSU userspace cli
#[derive(Parser, Debug)]
#[command(author, version = defs::FULL_VERSION, about, long_about = None)]
struct Args {
    #[command(subcommand)]
    command: Commands,
}

#[derive(clap::Subcommand, Debug)]
enum Commands {
    /// Manage KernelSU modules
    Module {
        #[command(subcommand)]
        command: Module,
    },

    /// Manage Zygisk (standard module integration)
    #[cfg(kmi_module_bundle)]
    Zygisk {
        #[command(subcommand)]
        command: ZygiskCommand,
    },

    /// Manage the built-in boot-state spoofing switch
    Builtin {
        #[command(subcommand)]
        command: BuiltinCmd,
    },

    /// Derive or verify the EC-only OMK copy of the live keybox
    Keybox {
        #[command(subcommand)]
        command: KeyboxCmd,
    },

    /// Trigger `post-fs-data` event
    PostFsData,

    /// Trigger `service` event
    Services,

    /// Run sulog reader daemon. Not for user. Use `ksud debug sulogd` to launch daemon.
    #[command(hide = true)]
    Sulogd,

    /// Trigger `boot-complete` event
    BootCompleted,

    /// Load kernelsu.ko and execute late-load stage scripts
    LateLoad {
        /// Use adb root to execute late-load for jailbreaking by Magica
        #[arg(long, default_missing_value = "5555", num_args = 0..=1)]
        magica: Option<u16>,

        /// Pass allow_shell=1 when loading kernelsu.ko
        #[arg(long)]
        allow_shell: bool,

        /// Restore adb properties after magica late-load
        #[arg(long)]
        post_magica: bool,

        /// Specify kernel KMI version instead of auto-detection
        #[arg(long)]
        kmi: Option<String>,

        /// manager package name
        #[arg(long, default_value_t = String::from(defs::DEFAULT_PACKAGE_NAME))]
        package_name: String,
    },

    /// Emulate system reboot
    SoftReboot,

    /// Show which root form this device uses (kernel-state >= 5.10 / mount-state < 5.10)
    RootMode {
        /// print machine-readable key=value lines
        #[arg(long, default_value = "false")]
        json: bool,
    },

    /// Load a kernel module with kallsyms access
    Insmod {
        /// kernel module path
        module: PathBuf,
        /// module load parameters (e.g. key=val key2=val2)
        #[arg(trailing_var_arg = true, allow_hyphen_values = true, num_args = 0..)]
        params: Vec<String>,
    },

    /// Install KernelSU userspace component to system
    Install {
        #[arg(long, default_value = None)]
        libadbroot: Option<PathBuf>,

        #[arg(long, default_value = None)]
        data_path: Option<PathBuf>,
    },

    /// Unload KernelSU kernel module (LKM Only)
    Unload,

    /// Uninstall KernelSU modules and itself(LKM Only)
    Uninstall {
        #[arg(long, default_value_t = String::from(defs::DEFAULT_PACKAGE_NAME))]
        package_name: String,
    },

    /// SELinux policy Patch tool
    Sepolicy {
        #[command(subcommand)]
        command: Sepolicy,
    },

    /// Manage App Profiles
    Profile {
        #[command(subcommand)]
        command: Profile,
    },

    /// Manage kernel features
    Feature {
        #[command(subcommand)]
        command: Feature,
    },

    /// Patch boot or init_boot images to apply KernelSU
    BootPatch(BootPatchArgs),

    /// Restore boot or init_boot images patched by KernelSU
    BootRestore(BootRestoreArgs),

    /// Patch KernelSU into a boot image
    ///
    /// Always operates on a boot image; never selects init_boot or vendor_boot.
    BootPatchV2(BootPatchV2Args),

    /// 给 boot 镜像的 ramdisk 注入 xecinit（<5.10 挂载态 root）
    #[cfg(target_arch = "aarch64")]
    RamdiskPatch(crate::ramdisk_patch::RamdiskPatchArgs),

    /// 内部：挂载态 root 的用户态 daemon（由注入的 rc 以 root 拉起）
    #[command(name = "daemon", hide = true)]
    Daemon {
        /// 只处理一个连接就退出（自检用）
        #[arg(long, default_value_t = false)]
        once: bool,
    },

    /// 安装挂载态 root（<5.10）的用户态载荷：daemon + su 垫片 + 最小模块
    #[command(name = "install-mount-state", hide = true)]
    InstallMountState,

    /// 查看挂载态 root 的状态（工作目录 / 允许列表 / socket / 自己是否被授权）
    #[command(name = "mount-state-status", hide = true)]
    MountStateStatus,

    /// 查看挂载态 root 的授权 uid 列表
    #[command(name = "su-list", hide = true)]
    SuList,

    /// 授权某个 uid 使用挂载态 root
    #[command(name = "su-grant", hide = true)]
    SuGrant { uid: u32 },

    /// 撤销某个 uid
    #[command(name = "su-revoke", hide = true)]
    SuRevoke { uid: u32 },

    /// 内部/自检：用 magic mount 方式把 /data/adb/modules 挂到系统上
    #[command(name = "magic-mount", hide = true)]
    MagicMount {
        /// worker 镜像目录（必须在 tmpfs 上，默认 /dev/.xecpro_magic）
        #[arg(long)]
        work: Option<std::path::PathBuf>,
        /// 只列出会参与挂载的模块，不真的挂
        #[arg(long, default_value_t = false)]
        dry_run: bool,
    },

    /// Show boot information
    BootInfo {
        #[command(subcommand)]
        command: BootInfo,
    },
    /// For developers
    Debug {
        #[command(subcommand)]
        command: Debug,
    },
    /// Kernel interface
    Kernel {
        #[command(subcommand)]
        command: Kernel,
    },

    /// Resetprop - Magisk-compatible system property tool
    #[command(disable_help_flag = true)]
    Resetprop {
        /// Arguments passed to resetprop
        #[arg(trailing_var_arg = true, allow_hyphen_values = true, num_args = 0..)]
        args: Vec<String>,
    },

    /// Inspect or clear the boot transaction left behind by a flash
    BootTxn {
        #[command(subcommand)]
        command: BootTxnCmd,
    },

    /// Manage initrc injection
    Initrc {
        #[command(subcommand)]
        command: Initrc,
    },

    /// 隐身入口守卫：设置→关于手机→版本号连点（默认10下）拉起管理器。
    /// 连点 5 下的原生开发者选项行为不受影响。
    #[cfg(target_os = "android")]
    Stealth {
        #[command(subcommand)]
        command: crate::stealth::StealthCli,
    },

    /// Susfs
    #[cfg(target_arch = "aarch64")]
    Susfs {
        #[command(subcommand)]
        command: Susfs,
    },
}

#[derive(clap::Subcommand, Debug)]
enum BootInfo {
    /// show current kmi version
    CurrentKmi,

    /// show supported kmi versions
    SupportedKmis,

    /// check if device is A/B capable
    IsAbDevice,

    /// show auto-selected boot partition name
    DefaultPartition,

    /// list available partitions for current or OTA toggled slot
    AvailablePartitions,

    /// show slot suffix for current or OTA toggled slot
    SlotSuffix {
        /// toggle to another slot
        #[arg(short = 'u', long, default_value = "false")]
        ota: bool,
    },
}

#[derive(clap::Subcommand, Debug)]
enum Debug {
    /// Set the manager app, kernel CONFIG_KSU_DEBUG should be enabled.
    SetManager {
        /// manager package name
        #[arg(default_value_t = String::from(defs::DEFAULT_PACKAGE_NAME))]
        apk: String,
    },

    /// Get apk size and hash
    GetSign {
        /// apk path
        apk: String,
    },

    /// Root Shell
    Su {
        /// switch to gloabl mount namespace
        #[arg(short, long, default_value = "false")]
        global_mnt: bool,
    },

    /// Get kernel version
    Version,

    /// For testing
    Test,

    /// Extract an embedded binary to a specified path
    ExtractBinary {
        /// binary name (e.g. busybox, resetprop, bootctl)
        name: String,
        /// destination file path
        path: PathBuf,
    },

    /// Process mark management
    Mark {
        #[command(subcommand)]
        command: MarkCommand,
    },

    /// Launch sulogd daemon manually
    Sulogd,

    /// Get kernel info
    Info,

    /// Print default package name
    Package,
}

#[derive(clap::Subcommand, Debug)]
enum MarkCommand {
    /// Get mark status for a process (or all)
    Get {
        /// target pid (0 for total count)
        #[arg(default_value = "0")]
        pid: i32,
    },

    /// Mark a process
    Mark {
        /// target pid (0 for all processes)
        #[arg(default_value = "0")]
        pid: i32,
    },

    /// Unmark a process
    Unmark {
        /// target pid (0 for all processes)
        #[arg(default_value = "0")]
        pid: i32,
    },

    /// Refresh mark for all running processes
    Refresh,
}

#[derive(clap::Subcommand, Debug)]
enum Sepolicy {
    /// Patch sepolicy
    Patch {
        /// sepolicy statements
        sepolicy: String,
    },

    /// Apply sepolicy from file
    Apply {
        /// sepolicy file path
        file: String,
    },

    /// Check if sepolicy statement is supported/valid
    Check {
        /// sepolicy statements
        sepolicy: String,
    },
}

#[derive(clap::Subcommand, Debug)]
enum Module {
    /// Install module <ZIP>
    Install {
        /// module zip file path
        zip: String,
    },

    /// Undo module uninstall mark <id>
    UndoUninstall {
        /// module id
        id: String,
    },

    /// Uninstall module <id>
    Uninstall {
        /// module id
        id: String,
    },

    /// enable module <id>
    Enable {
        /// module id
        id: String,
    },

    /// disable module <id>
    Disable {
        // module id
        id: String,
    },

    /// run action for module <id>
    Action {
        // module id
        id: String,
    },

    /// list all modules
    List,

    /// Internal/diagnostic: provision bundled standard Zygisk modules now
    #[cfg(kmi_module_bundle)]
    #[command(name = "zygisk-provision", hide = true)]
    ZygiskProvision,

    /// Internal/diagnostic: print ReZygisk runtime status as JSON
    #[cfg(kmi_module_bundle)]
    #[command(name = "zygisk-status", hide = true)]
    ZygiskStatus,

    /// Internal: idempotent Zygisk runtime convergence safety net
    #[cfg(kmi_module_bundle)]
    #[command(name = "zygisk-ensure", hide = true)]
    ZygiskEnsure,

    /// preinit actions run before SELinux policy is loaded
    Preinit {
        #[command(subcommand)]
        command: PreinitCmd,
    },

    /// manage module configuration
    Config {
        /// target internal module name (resolved as internal.<name>)
        #[arg(long)]
        internal: Option<String>,
        #[command(subcommand)]
        command: ModuleConfigCmd,
    },
}

/// 开机环境伪装（属性 + cmdline 回锁）的用户开关。
///
/// 位置：管理器「检测」页的开关调的就是它。`status` 输出 JSON，管理器直接解析。
#[derive(clap::Subcommand, Debug)]
enum BuiltinCmd {
    /// Print the boot-state spoofing state as JSON
    Status,

    /// Turn the boot-state spoofing (locked-view props + cmdline) on or off
    Spoof {
        /// on or off
        value: String,
    },

    /// Reconcile the boot-state locked view with live TEE health
    ///
    /// 只有引擎进程、keystore2 注入、keybox 路由与 bootloader 闸门全部就绪才
    /// 伪装成 locked；否则回退到诚实解锁视图。`--wait N` 最多等待 N 秒（开机后
    /// 后台对账使用）。
    SyncBootstate {
        /// seconds to wait for the engine to become ready (default 0)
        #[arg(long, default_value_t = 0)]
        wait: u64,
    },

    /// Print or set the bundled TEE/TS engine switch (on|off)
    ///
    /// 关掉只影响 keystore2 里那条伪造的证明链；root、模块、隐藏全部照常。
    /// 开关在开机路径上读，改完要重启才生效。
    Tee {
        /// on or off; omit to print the current state
        value: Option<String>,
    },

    /// Materialise the bundled module trees under /data/adb/ksu/builtin
    ///
    /// 这是用户显式要求的一次安装，所以**跳过**开机路径上的挂载态 / 安全模式闸门。
    Install,

    /// Install the bundled trees and (re)start the TEE engine in this session
    ///
    /// 管理器「一键修复」的入口：释放内置引擎、跑 stage 脚本、回读引擎进程与
    /// keystore2 注入。不需要刷内核，也不需要重启。
    Start,

    /// Print or set the "start the bundled engine on boot even behind a gate" switch
    ///
    /// 开机 service 阶段的四道闸门（Magisk 残留 / 安全模式 / boot 事务 / UAPI）
    /// 默认会让整个 stage 让位。这个开关打开后，只有**内置 TEE 引擎**会破例被拉起
    /// —— 引擎是纯用户态注入，不是模块，不属于"安全模式里不许加载模块"那条禁令。
    ForceBoot {
        /// on or off; omit to print the current state
        value: Option<String>,
    },

    /// Inspect or restore external engine modules suppressed by the built-in engine
    External {
        #[command(subcommand)]
        command: ExternalEngineCmd,
    },
}

#[derive(clap::Subcommand, Debug)]
enum ExternalEngineCmd {
    /// Print suppressed external engine modules as JSON
    Status,

    /// Safely restore every suppressed external engine module as JSON
    Restore,
}

/// EC-only OMK derivation for the engine copy of the live keybox.
#[derive(clap::Subcommand, Debug)]
enum KeyboxCmd {
    /// Derive the EC-only SEC1 OMK copy from a single-box keybox XML
    ///
    /// Strips RSA `<Key>` entries and rewrites the EC private key as SEC1 with
    /// `[0]` named-curve parameters derived from the leaf certificate. Multi-box
    /// pools and non-EC boxes are rejected with a fixed reason token.
    Omk {
        /// source keybox XML
        src: PathBuf,
        /// destination OMK XML (written atomically)
        dst: PathBuf,
    },

    /// Check live, carrier and engine OMK copies agree
    ///
    /// Exits 0 only when the OMK derived from `<live>` is byte-identical to both
    /// `<carrier>` and `<target>`. Prints only fixed markers and SHA-256 digests
    /// (never key material).
    Check {
        /// live keybox (source of truth)
        live: PathBuf,
        /// carrier OMK copy (`/data/adb/tricky_store/keybox-omk.xml`)
        carrier: PathBuf,
        /// engine OMK copy (`/data/misc/keystore/omk/keybox.xml`)
        target: PathBuf,
    },
}

#[derive(clap::Subcommand, Debug)]
enum PreinitCmd {
    /// show per-module preinit state for the next boot
    Status,
    /// re-enable preinit after it was disabled by repeated failed boots
    Reset,
}

#[cfg(kmi_module_bundle)]
#[derive(clap::Subcommand, Debug)]
enum ZygiskCommand {
    /// Enable ReZygisk module and hand over to it now
    On,
    /// Yield ReZygisk to an external Zygisk provider (stop monitor and daemon)
    Off,
    /// Print ReZygisk runtime status JSON (monitor, daemon, zygote, fullyActive)
    Status,
    /// Report installed Zygisk providers and current serving implementation
    Info,
    /// Switch live between `rezygisk` (or `builtin`) and an installed provider id
    Switch {
        /// `rezygisk` or the id of an installed Zygisk provider module
        #[arg(default_value = "rezygisk")]
        target: String,
    },
    /// Idempotently verify and restore a healthy Zygisk runtime
    Ensure,
    /// Provision bundled ReZygisk and HMA-OSS standard modules now
    Provision,
}

#[derive(clap::Subcommand, Debug)]
enum ModuleConfigCmd {
    /// Get a config value
    Get {
        /// config key
        key: String,
    },

    /// Set a config value
    Set {
        /// config key
        key: String,
        /// config value (omit to read from stdin)
        value: Option<String>,
        /// read value from stdin (default if value not provided)
        #[arg(long)]
        stdin: bool,
        /// use temporary config (cleared on reboot)
        #[arg(short, long)]
        temp: bool,
    },

    /// List all config entries
    List,

    /// Delete a config entry
    Delete {
        /// config key
        key: String,
        /// delete from temporary config
        #[arg(short, long)]
        temp: bool,
    },

    /// Clear all config entries
    Clear {
        /// clear temporary config
        #[arg(short, long)]
        temp: bool,
    },
}

#[derive(clap::Subcommand, Debug)]
enum Profile {
    /// get root profile's selinux policy of <package-name>
    GetSepolicy {
        /// package name
        package: String,
    },

    /// set root profile's selinux policy of <package-name> to <profile>
    SetSepolicy {
        /// package name
        package: String,
        /// policy statements
        policy: String,
    },

    /// get template of <id>
    GetTemplate {
        /// template id
        id: String,
    },

    /// set template of <id> to <template string>
    SetTemplate {
        /// template id
        id: String,
        /// template string
        template: String,
    },

    /// delete template of <id>
    DeleteTemplate {
        /// template id
        id: String,
    },

    /// list all templates
    ListTemplates,
}

#[derive(clap::Subcommand, Debug)]
enum Feature {
    /// Get feature value and support status
    Get {
        /// Feature ID or name (su_compat, kernel_umount, sulog, adb_root, selinux_hide, shell_su_adb_only)
        id: String,
        /// Read from config file
        #[arg(long, default_value_t = false)]
        config: bool,
    },

    /// Set feature value
    Set {
        /// Feature ID or name
        id: String,
        /// Feature value (0=disable, 1=enable)
        value: u64,
    },

    /// List all available features
    List,

    /// Check feature status (supported/unsupported/managed/forced)
    Check {
        /// Feature ID or name (su_compat, kernel_umount, sulog, adb_root, selinux_hide, shell_su_adb_only)
        id: String,
    },

    /// Load configuration from file and apply to kernel
    Load,

    /// Save current kernel feature states to file
    Save,
}

#[derive(clap::Subcommand, Debug)]
enum Kernel {
    /// Nuke ext4 sysfs
    NukeExt4Sysfs {
        /// mount point
        mnt: String,
    },
    /// Manage umount list
    Umount {
        #[command(subcommand)]
        command: UmountOp,
    },
    /// Notify that module is mounted
    NotifyModuleMounted,
}

#[derive(clap::Subcommand, Debug)]
enum UmountOp {
    /// Add mount point to umount list
    Add {
        /// mount point path
        mnt: String,
        /// umount flags (default: 0, MNT_DETACH: 2)
        #[arg(short, long, default_value = "0")]
        flags: u32,
    },
    /// Delete mount point from umount list
    Del {
        /// mount point path
        mnt: String,
    },
    /// Wipe all entries from umount list
    Wipe,
}

#[derive(clap::Subcommand, Debug)]
enum Initrc {
    /// Regenerate preinit rc file and preinit dirs
    Refresh,
}

#[derive(clap::Subcommand, Debug)]
enum BootTxnCmd {
    /// Clear a stuck boot transaction (root only). Use when every flash is
    /// rejected with "a boot transaction is already pending".
    Clear,
}

#[cfg(target_arch = "aarch64")]
#[derive(clap::Subcommand, Debug)]
enum Susfs {
    /// Get SUSFS Status
    Status,
    /// Get SUSFS Version
    Version,
    /// Get SUSFS Variant
    Variant,
    /// Get SUSFS enabled Features
    Features,
    /// Spoof kernel uname
    SetUname {
        /// kernel release string
        release: String,
        /// kernel version string
        version: String,
    },
    /// Spoof /proc/bootconfig (GKI) or /proc/cmdline (non-GKI) from a file
    SetCmdlineOrBootconfig {
        /// path to the fake cmdline/bootconfig file (< 8 KiB)
        path: String,
    },
    /// Enable or disable SUSFS kernel log
    EnableLog {
        /// 0 to disable, 1 to enable
        enabled: u32,
    },
    /// Enable or disable AVC log spoofing
    EnableAvcLogSpoofing {
        /// 0 to disable, 1 to enable
        enabled: u32,
    },
    /// Hide SUS mounts for non-su processes
    HideSusMntsForNonSuProcs {
        /// 0 to disable, 1 to enable
        enabled: u32,
    },
    /// Add open redirect
    AddOpenRedirect {
        /// target path
        target: String,
        /// redirected path
        redirected: String,
        /// uid scheme
        uid_scheme: u32,
    },
    /// Add SUS map
    AddSusMap {
        /// library path
        path: String,
    },
    /// Add SUS path
    AddSusPath {
        /// path to add
        path: String,
    },
    /// Add SUS loop path
    AddSusPathLoop {
        /// path to add
        path: String,
    },
    /// Add SUS kstat
    AddSusKstat {
        /// path to add
        path: String,
    },
    /// Update SUS kstat
    UpdateSusKstat {
        /// path to update
        path: String,
    },
    /// Update SUS kstat full clone
    UpdateSusKstatFullClone {
        /// path to update
        path: String,
    },
    /// Add SUS kstat statically
    AddSusKstatStatically {
        /// path
        path: String,
        /// ino
        ino: u64,
        /// dev
        dev: u64,
        /// nlink
        nlink: u32,
        /// size
        size: u64,
        /// atime sec
        atime_sec: i64,
        /// atime nsec
        atime_nsec: u64,
        /// mtime sec
        mtime_sec: i64,
        /// mtime nsec
        mtime_nsec: u64,
        /// ctime sec
        ctime_sec: i64,
        /// ctime nsec
        ctime_nsec: u64,
        /// blocks
        blocks: u64,
        /// blksize
        blksize: i64,
    },
    /// Manage the SuSFS Magisk auto-start module
    Module {
        #[cfg(target_arch = "aarch64")]
        #[clap(subcommand)]
        command: SusfsModuleCmd,
    },
    /// Manage SuSFS persistent configuration
    Config {
        #[cfg(target_arch = "aarch64")]
        #[clap(subcommand)]
        command: SusfsConfigCmd,
    },
}

/// susfs module subcommands
#[cfg(target_arch = "aarch64")]
#[derive(clap::Subcommand, Debug)]
pub enum SusfsModuleCmd {
    /// Install (or reinstall) the SuSFS auto-start module from saved config
    Install,
    /// Remove the SuSFS auto-start module
    Remove,
    /// Check if the module is installed
    Status,
}

/// susfs config subcommands
#[cfg(target_arch = "aarch64")]
#[derive(clap::Subcommand, Debug)]
pub enum SusfsConfigCmd {
    /// Get a config value by key
    Get {
        /// Config key (e.g. sus_paths, enable_log)
        key: String,
    },
    /// Set a config value
    Set {
        /// Config key
        key: String,
        /// Config value (use empty string to clear a multi-value key)
        value: String,
    },
    /// Remove a config key
    Remove {
        /// Config key
        key: String,
    },
    /// Clear all config values
    Clear,
    /// Reset all config keys to defaults
    Reset,
    /// List all config key=value pairs (one per line)
    List,
}

/// 自研挂载态（`xecinit` 注入 + `xecsu` + magic mount）那些入口的闸门。
///
/// 产品硬约束（用户裁决）：5.10 以下的挂载态 root 只走**官方 Magisk**。自研那套留在仓库里
/// 做实验，但只要设备上已经有官方 Magisk，它就必须退场 —— 否则同一台机器上会多跑一套
/// root 实现，Zygisk Next / ReZygisk 按"root 实现"探测时会判成
/// `Multiple root implementations` 直接停摆。
///
/// **只在"没有 KSU 驱动 + 装了官方 Magisk"时拦**。这几个命令里 `daemon` / `su-list` /
/// `su-grant` / `su-revoke` / `magic-mount` 在内核态是正常功能：一台内核态设备上另装官方
/// Magisk 是既有的"两套 root 并存"冲突（模块页会报出来），但它的 KSU 侧功能必须照常可用，
/// 否则等于因为装了 Magisk 就把内核态设备的 root 管理整套弄坏。判据用驱动是否应答
/// （`ksucalls::get_version() > 0`，与管理器 `Natives.version > 0` 同一口径）——
/// 注意不能只看内核版本：<5.10 + KPatch 驱动的设备内核版本同样 <5.10，但它是内核态。
///
/// Magisk 的判据复用 `utils::has_magisk_installed()`（`/data/adb/magisk.db`，或 Magisk
/// 自己的 `magisk64/magisk32/magiskinit/magiskboot`）：不看 `which magisk`，也不看
/// `/data/adb/magisk` 目录本身（空目录、残留目录都会把自己锁死）。
fn deny_self_developed_mount_state(op: &str) -> Result<()> {
    if ksucalls::get_version() > 0 {
        // 内核态：这些命令是正常功能，不在这里拦。
        return Ok(());
    }
    if !utils::has_magisk_installed() {
        return Ok(());
    }
    bail!(
        "{op}：本机已经装了官方 Magisk，自研挂载态 root 退场 —— 5.10 以下的挂载态请走官方 \
         Magisk 路线（管理器安装页选「Magisk 修补（5.10 以下的内核）」），两套 root 不会共存"
    )
}

pub fn run() -> Result<()> {
    android_logger::init_once(
        Config::default()
            .with_max_level(crate::debug_select!(LevelFilter::Trace, LevelFilter::Info))
            .with_tag("KernelSU"),
    );

    ksucalls::setup_sigsys_handler();

    // the kernel executes su with argv[0] = "su" and replace it with us
    let arg0 = std::env::args().next().unwrap_or_default();
    if arg0 == "su" || arg0.ends_with("/su") {
        return crate::su::root_shell();
    }

    if arg0.ends_with("resetprop") {
        let all_args: Vec<String> = std::env::args().collect();
        crate::resetprop::resetprop_main(&all_args)
    }

    // 这里曾经有一个 `magisk` 多调用名（Magisk 兼容层）。已整体删除：
    // 内核态设备上不允许出现任何 Magisk 的东西（`magisk` 调用名、`/data/adb/magisk`、
    // `magisk --path` 的 MAGISTMP），否则 Zygisk Next 会在同一台设备上同时看到
    // Magisk 与 KernelSU，直接判成"检测到多个 root 实现"停摆。
    // 详见 `userspace/ksud/src/utils.rs::purge_magisk_impersonation`。

    let cli = Args::parse();

    log::info!("command: {:?}", cli.command);

    let result = match cli.command {
        Commands::PostFsData => init_event::on_post_fs_data(),
        Commands::BootCompleted => init_event::on_boot_completed(),

        Commands::SoftReboot => crate::soft_reboot::soft_reboot(),

        Commands::RootMode { json } => {
            let mode = crate::root_mode::current();
            let (major, minor, patch) = crate::root_mode::kernel_version()?;
            // 两侧闸门各试一次：这就是"这台设备现在到底能走哪条路"的直接证据。
            // 必需：mount 那一路的判定曾经带上补丁号，4 系内核在这里永远是 false
            // （4.19.200 → 误判 GKI → 一键嵌入 KPatch 被自己拒掉）。
            let kernel_state_ok = crate::root_mode::ensure_kernel_state("探测").is_ok();
            let mount_state_ok = crate::root_mode::ensure_mount_state("探测").is_ok();
            if json {
                println!("mode={}", mode.as_str());
                println!("kernel={major}.{minor}.{patch}");
                println!("gki={}", crate::root_mode::is_gki_kernel());
                println!("kernel_state_ok={kernel_state_ok}");
                println!("mount_state_ok={mount_state_ok}");
            } else {
                println!("{}", mode.describe());
                println!(
                    "内核版本 {major}.{minor}.{patch}（GKI={}）",
                    crate::root_mode::is_gki_kernel()
                );
                println!(
                    "可用路线：内核态={} · 挂载态={}（挂载态的 root 由官方 Magisk 提供）",
                    if kernel_state_ok {
                        "可用"
                    } else {
                        "不可用"
                    },
                    if mount_state_ok {
                        "可用"
                    } else {
                        "不可用"
                    },
                );
                println!(
                    "互斥规则：5.10+ 只走内核态（内置 KSU / LKM），5.10 以下只走挂载态（root 由官方 Magisk 提供），不会共存"
                );
            }
            Ok(())
        }

        Commands::Insmod { module, params } => debug::insmod(&module, &params),

        #[cfg(kmi_module_bundle)]
        Commands::Zygisk { command } => {
            utils::switch_mnt_ns(1)?;
            match command {
                ZygiskCommand::On => {
                    crate::kmi_modules::switch_zygisk_to("rezygisk")?;
                    println!("true");
                    Ok(())
                }
                ZygiskCommand::Off => {
                    crate::kmi_modules::disable_zygisk_runtime()?;
                    println!("true");
                    Ok(())
                }
                ZygiskCommand::Status => crate::kmi_modules::print_zygisk_status(),
                ZygiskCommand::Info => crate::kmi_modules::print_zygisk_providers(),
                ZygiskCommand::Switch { target } => {
                    crate::kmi_modules::switch_zygisk_to(&target)?;
                    println!("true");
                    Ok(())
                }
                ZygiskCommand::Ensure => {
                    let active = crate::kmi_modules::ensure_zygisk_runtime();
                    println!("{active}");
                    Ok(())
                }
                ZygiskCommand::Provision => crate::kmi_modules::prepare_first_boot(),
            }
        }

        Commands::Builtin { command } => match command {
            BuiltinCmd::Status => {
                let spoof = if module::builtin_spoof_enabled() {
                    "on"
                } else {
                    "off"
                };
                println!("{}", serde_json::json!({ "spoof": spoof }));
                Ok(())
            }
            BuiltinCmd::Spoof { value } => {
                let state = module::builtin_set_spoof(&value)?;
                crate::bootstate::sync_with_tee();
                println!("spoof={state}");
                Ok(())
            }
            BuiltinCmd::SyncBootstate { wait } => {
                crate::bootstate::sync_with_tee_budget(std::time::Duration::from_secs(wait));
                println!(
                    "bootstate_sync=done wait={wait} spoof={}",
                    if module::builtin_spoof_enabled() {
                        "on"
                    } else {
                        "off"
                    }
                );
                Ok(())
            }
            BuiltinCmd::Tee { value } => {
                match value {
                    // 不带参数 = 查询
                    None => {
                        println!(
                            "{}",
                            if builtin::tee_engine_enabled() {
                                "on"
                            } else {
                                "off"
                            }
                        );
                    }
                    Some(raw) => {
                        let enabled = match raw.trim().to_ascii_lowercase().as_str() {
                            "on" | "1" | "true" | "enable" => true,
                            "off" | "0" | "false" | "disable" => false,
                            other => bail!("unknown TEE switch '{other}', expected on or off"),
                        };
                        match builtin::set_tee_engine_enabled(enabled) {
                            Ok(now) => println!("tee={}", if now { "on" } else { "off" }),
                            Err(error) => {
                                if let Some(stage) = crate::tee_txn::stage_of(&error) {
                                    println!("tee_error={}", stage.as_str());
                                }
                                return Err(error);
                            }
                        }
                    }
                }
                Ok(())
            }
            BuiltinCmd::Install => {
                let report = builtin::install_builtin_modules_forced()?;
                println!("modules={}", report.modules);
                println!("rewritten={}", report.rewritten);
                Ok(())
            }
            BuiltinCmd::Start => {
                let report = builtin::start_tee_engine(true)?;
                println!("engine_dir={}", report.engine_dir);
                println!("modules={}", report.install.modules);
                println!("rewritten={}", report.install.rewritten);
                for run in &report.scripts {
                    println!(
                        "script={}/{} spawned={}",
                        run.module,
                        run.stage,
                        u8::from(run.spawned)
                    );
                }
                println!("engine_pid={}", report.engine_pid);
                println!("injected={}", u8::from(report.injected));
                // 产品策略：内置引擎优先，外部副本让位。把让位结果打出来，管理器
                // 才能在"以前不起、现在起了"时解释清楚发生了什么。
                for dir in &report.yielded {
                    println!("yielded={dir}");
                }
                Ok(())
            }
            BuiltinCmd::ForceBoot { value } => {
                match value {
                    None => {
                        println!(
                            "{}",
                            if builtin::force_boot_enabled() {
                                "on"
                            } else {
                                "off"
                            }
                        );
                    }
                    Some(raw) => {
                        let enabled = match raw.trim().to_ascii_lowercase().as_str() {
                            "on" | "1" | "true" | "enable" => true,
                            "off" | "0" | "false" | "disable" => false,
                            other => {
                                bail!("unknown force-boot switch '{other}', expected on or off")
                            }
                        };
                        let now = builtin::set_force_boot(enabled)?;
                        println!("force_boot={}", if now { "on" } else { "off" });
                    }
                }
                Ok(())
            }
            BuiltinCmd::External { command } => match command {
                ExternalEngineCmd::Status => {
                    let records = builtin::list_suppressed_external_engines()?;
                    let suppressed: Vec<_> = records
                        .iter()
                        .map(|record| {
                            serde_json::json!({
                                "id": record.id,
                                "kind": record.kind.as_str(),
                                "module_dir": record.module_dir.display().to_string(),
                                "disable_path": record.disable_path.as_ref().map(|path| path.display().to_string()),
                                "marker_path": record.marker_path.as_ref().map(|path| path.display().to_string()),
                                "backup_path": record.backup_path.as_ref().map(|path| path.display().to_string()),
                                "restorable": record.restorable,
                            })
                        })
                        .collect();
                    println!("{}", serde_json::json!({ "suppressed": suppressed }));
                    Ok(())
                }
                ExternalEngineCmd::Restore => {
                    let report = builtin::restore_suppressed_external_engines()?;
                    let outcomes: Vec<_> = report
                        .outcomes
                        .iter()
                        .map(|outcome| {
                            serde_json::json!({
                                "id": outcome.id,
                                "kind": outcome.kind.as_str(),
                                "status": outcome.status.as_str(),
                                "reason": outcome.reason,
                                "detail": outcome.detail,
                            })
                        })
                        .collect();
                    println!(
                        "{}",
                        serde_json::json!({
                            "failed": report.failed_count(),
                            "outcomes": outcomes,
                        })
                    );
                    Ok(())
                }
            },
        },

        Commands::Keybox { command } => match command {
            KeyboxCmd::Omk { src, dst } => {
                let raw = std::fs::read(&src).with_context(|| format!("read {}", src.display()))?;
                let std::result::Result::Ok(text) = std::str::from_utf8(&raw) else {
                    println!("keybox_omk=failed reason=invalid-utf8");
                    bail!("keybox_omk=failed reason=invalid-utf8");
                };
                match keybox_omk::derive_omk_details(text) {
                    std::result::Result::Ok(derived) => {
                        keybox_omk::write_atomic(&dst, derived.xml.as_bytes())
                            .with_context(|| format!("write {}", dst.display()))?;
                        println!(
                            "keybox_omk=ok bytes={} rsa_removed={} key_converted={} algorithm={} sha256={}",
                            derived.xml.len(),
                            derived.rsa_removed,
                            u8::from(derived.key_converted),
                            derived.algorithm,
                            sha256::digest(derived.xml.as_bytes())
                        );
                        Ok(())
                    }
                    Err(error) => {
                        println!("keybox_omk=failed reason={}", error.reason());
                        bail!("keybox_omk=failed reason={}", error.reason())
                    }
                }
            }
            KeyboxCmd::Check {
                live,
                carrier,
                target,
            } => {
                let live_bytes =
                    std::fs::read(&live).with_context(|| format!("read {}", live.display()))?;
                let carrier_bytes = std::fs::read(&carrier).unwrap_or_default();
                let target_bytes = std::fs::read(&target).unwrap_or_default();
                match keybox_omk::consistency(&live_bytes, &carrier_bytes, &target_bytes) {
                    std::result::Result::Ok(report) => {
                        if report.is_consistent() {
                            println!("keybox_check=ok sha256={}", report.derived_sha256);
                            Ok(())
                        } else {
                            println!(
                                "keybox_check=mismatch carrier={} target={} derived_sha256={} carrier_sha256={} target_sha256={}",
                                if report.carrier_matches {
                                    "match"
                                } else {
                                    "mismatch"
                                },
                                if report.target_matches {
                                    "match"
                                } else {
                                    "mismatch"
                                },
                                report.derived_sha256,
                                report.carrier_sha256,
                                report.target_sha256,
                            );
                            bail!("keybox_check=mismatch")
                        }
                    }
                    Err(error) => {
                        println!("keybox_check=derive-failed reason={}", error.reason());
                        bail!("keybox_check=derive-failed reason={}", error.reason())
                    }
                }
            }
        },

        Commands::Module { command } => {
            utils::switch_mnt_ns(1)?;
            match command {
                Module::Install { zip } => module::install_module(&zip),
                Module::UndoUninstall { id } => module::undo_uninstall_module(&id),
                Module::Uninstall { id } => module::uninstall_module(&id),
                Module::Enable { id } => module::enable_module(&id),
                Module::Disable { id } => module::disable_module(&id),
                Module::Action { id } => module::run_action(&id),
                Module::List => module::list_modules(),
                #[cfg(kmi_module_bundle)]
                Module::ZygiskProvision => crate::kmi_modules::prepare_first_boot(),
                #[cfg(kmi_module_bundle)]
                Module::ZygiskStatus => crate::kmi_modules::print_zygisk_status(),
                #[cfg(kmi_module_bundle)]
                Module::ZygiskEnsure => {
                    crate::kmi_modules::ensure_zygisk_runtime();
                    Ok(())
                }
                Module::Preinit { command } => match command {
                    PreinitCmd::Status => {
                        crate::preinit::print_status();
                        Ok(())
                    }
                    PreinitCmd::Reset => crate::preinit::reset_bootcount(),
                },
                Module::Config { internal, command } => {
                    let module_id = match internal {
                        Some(internal_name) => format!("internal.{internal_name}"),
                        None => std::env::var("KSU_MODULE").map_err(|_| {
                            anyhow::anyhow!(
                                "This command must be run in the context of a module or passed --internal <name>"
                            )
                        })?,
                    };
                    crate::module::validate_module_id(&module_id)?;

                    match command {
                        ModuleConfigCmd::Get { key } => {
                            // Use merge_configs to respect priority (temp overrides persist)
                            let config = module_config::merge_configs(&module_id)?;
                            match config.get(&key) {
                                Some(value) => {
                                    println!("{value}");
                                    Ok(())
                                }
                                None => anyhow::bail!("Key '{key}' not found"),
                            }
                        }
                        ModuleConfigCmd::Set {
                            key,
                            value,
                            stdin,
                            temp,
                        } => {
                            // Validate key at CLI layer for better user experience
                            module_config::validate_config_key(&key)?;

                            // Read value from stdin or argument
                            let value_str = match value {
                                Some(v) if !stdin => v,
                                _ => {
                                    // Read from stdin
                                    use std::io::Read;
                                    let mut buffer = String::new();
                                    std::io::stdin()
                                        .read_to_string(&mut buffer)
                                        .context("Failed to read from stdin")?;
                                    buffer
                                }
                            };

                            // Validate value
                            module_config::validate_config_value(&value_str)?;

                            let config_type = if temp {
                                module_config::ConfigType::Temp
                            } else {
                                module_config::ConfigType::Persist
                            };
                            module_config::set_config_value(
                                &module_id,
                                &key,
                                &value_str,
                                config_type,
                            )
                        }
                        ModuleConfigCmd::List => {
                            let config = module_config::merge_configs(&module_id)?;
                            if config.is_empty() {
                                println!("No config entries found");
                            } else {
                                for (key, value) in config {
                                    println!("{key}={value}");
                                }
                            }
                            Ok(())
                        }
                        ModuleConfigCmd::Delete { key, temp } => {
                            let config_type = if temp {
                                module_config::ConfigType::Temp
                            } else {
                                module_config::ConfigType::Persist
                            };
                            module_config::delete_config_value(&module_id, &key, config_type)
                        }
                        ModuleConfigCmd::Clear { temp } => {
                            let config_type = if temp {
                                module_config::ConfigType::Temp
                            } else {
                                module_config::ConfigType::Persist
                            };
                            module_config::clear_config(&module_id, config_type)
                        }
                    }
                }
            }
        }
        Commands::Install {
            libadbroot,
            data_path,
        } => utils::install(libadbroot, data_path),
        Commands::Unload => crate::unload::unload(),
        Commands::Uninstall { package_name } => utils::uninstall(&package_name),
        Commands::Sepolicy { command } => match command {
            Sepolicy::Patch { sepolicy } => crate::sepolicy::live_patch(&sepolicy),
            Sepolicy::Apply { file } => crate::sepolicy::apply_file(file),
            Sepolicy::Check { sepolicy } => crate::sepolicy::check_rule(&sepolicy),
        },
        Commands::LateLoad {
            magica,
            allow_shell,
            post_magica,
            kmi,
            package_name,
        } => {
            if let Some(port) = magica {
                return crate::magica::run(port, &package_name, allow_shell).map_err(|e| {
                    error!("Error running magica: {e}");
                    e
                });
            }
            let result = crate::late_load::run(&package_name, kmi, allow_shell);
            if post_magica {
                info!("Restoring adb properties (post-magica cleanup)...");
                if let Err(e) = crate::magica::disable_adb_root() {
                    error!("disable adb root failed: {e}");
                }
            }
            result
        }
        Commands::Services => {
            if ksucalls::get_version() <= 0 {
                info!("KernelSU not available, exiting services");
                std::process::exit(0);
            }
            init_event::on_services()
        }
        Commands::Sulogd => sulog::run_sulogd(),
        Commands::Profile { command } => match command {
            Profile::GetSepolicy { package } => crate::profile::get_sepolicy(&package),
            Profile::SetSepolicy { package, policy } => {
                crate::profile::set_sepolicy(&package, policy)
            }
            Profile::GetTemplate { id } => crate::profile::get_template(&id),
            Profile::SetTemplate { id, template } => crate::profile::set_template(&id, template),
            Profile::DeleteTemplate { id } => crate::profile::delete_template(&id),
            Profile::ListTemplates => crate::profile::list_templates(),
        },

        Commands::Feature { command } => match command {
            Feature::Get { id, config } => {
                if config {
                    crate::feature::get_feature_config(&id)
                } else {
                    crate::feature::get_feature(&id)
                }
            }
            Feature::Set { id, value } => crate::feature::set_feature(&id, value),
            Feature::List => {
                crate::feature::list_features();
                Ok(())
            }
            Feature::Check { id } => crate::feature::check_feature(&id),
            Feature::Load => crate::feature::load_config_and_apply(),
            Feature::Save => crate::feature::save_config(),
        },

        Commands::Debug { command } => match command {
            Debug::SetManager { apk } => debug::set_manager(&apk),
            Debug::GetSign { apk } => {
                let sign = apk_sign::get_apk_signature(&apk)?;
                println!("size: {:#x}, hash: {}", sign.0, sign.1);
                Ok(())
            }
            Debug::Version => {
                println!("Kernel Version: {}", ksucalls::get_version());
                Ok(())
            }
            Debug::Su { global_mnt } => crate::su::grant_root(global_mnt),
            Debug::Test => assets::ensure_binaries(false),
            Debug::ExtractBinary { name, path } => {
                let data = assets::get_asset_data(&name)?;
                utils::ensure_binary(&path, &data, false)
            }
            Debug::Mark { command } => match command {
                MarkCommand::Get { pid } => debug::mark_get(pid),
                MarkCommand::Mark { pid } => debug::mark_set(pid),
                MarkCommand::Unmark { pid } => debug::mark_unset(pid),
                MarkCommand::Refresh => debug::mark_refresh(),
            },
            Debug::Sulogd => sulog::ensure_sulogd_running(),
            Debug::Info => {
                let info = ksucalls::get_info();
                println!("version: {}", info.version);
                println!("flags: 0x{:x}", info.flags);
                println!("uapi_version: {}", info.uapi_version);
                println!("features: 0x{:x}", info.features);
                println!("lkm: {}", ksucalls::is_lkm());
                println!(
                    "bundled: {}",
                    (info.flags & ksu_uapi::KSU_GET_INFO_FLAG_BUNDLED) != 0
                );
                println!("late_load: {}", ksucalls::is_late_load());
                println!("runtime_mode: {}", ksucalls::runtime_mode());
                println!(
                    "pr_build: {}",
                    (info.flags & ksu_uapi::KSU_GET_INFO_FLAG_PR_BUILD) != 0
                );
                Ok(())
            }
            Debug::Package => {
                println!("{}", defs::DEFAULT_PACKAGE_NAME);
                Ok(())
            }
        },

        Commands::BootPatch(boot_patch) => crate::boot_patch::patch(boot_patch),

        Commands::BootInfo { command } => match command {
            BootInfo::CurrentKmi => {
                let kmi = crate::boot_patch::get_current_kmi()?;
                println!("{kmi}");
                // return here to avoid printing the error message
                return Ok(());
            }
            BootInfo::SupportedKmis => {
                let kmi = crate::assets::list_supported_kmi();
                for kmi in &kmi {
                    println!("{kmi}");
                }
                return Ok(());
            }
            BootInfo::IsAbDevice => {
                let val = crate::utils::getprop("ro.build.ab_update")
                    .unwrap_or_else(|| String::from("false"));
                let is_ab = val.trim().to_lowercase() == "true";
                println!("{}", if is_ab { "true" } else { "false" });
                return Ok(());
            }
            BootInfo::DefaultPartition => {
                let kmi = crate::boot_patch::get_current_kmi().unwrap_or_else(|_| String::new());
                let name = crate::boot_patch::choose_boot_partition(&kmi, false, &None);
                println!("{name}");
                return Ok(());
            }
            BootInfo::SlotSuffix { ota } => {
                let suffix = crate::boot_patch::get_slot_suffix(ota);
                println!("{suffix}");
                return Ok(());
            }
            BootInfo::AvailablePartitions => {
                let parts = crate::boot_patch::list_available_partitions();
                for p in &parts {
                    println!("{p}");
                }
                return Ok(());
            }
        },
        Commands::BootRestore(boot_restore) => crate::boot_patch::restore(boot_restore),
        Commands::BootPatchV2(patch) => crate::lkm_image::patch_boot(&patch),
        #[cfg(target_arch = "aarch64")]
        Commands::RamdiskPatch(ramdisk_args) => {
            // 自研注入器（xecinit + xecsu）：设备上已有官方 Magisk 时退场，
            // 否则会往同一台机器上再塞一套 root（见 deny_self_developed_mount_state）。
            deny_self_developed_mount_state("ramdisk-patch")?;
            crate::ramdisk_patch::patch_ramdisk(&ramdisk_args)
        }
        Commands::Daemon { once } => {
            deny_self_developed_mount_state("daemon")?;
            crate::su_daemon::run_daemon(once)
        }
        Commands::InstallMountState => {
            deny_self_developed_mount_state("install-mount-state")?;
            crate::su_daemon::install()
        }
        Commands::MountStateStatus => {
            deny_self_developed_mount_state("mount-state-status")?;
            crate::su_daemon::self_test()
        }
        Commands::SuList => {
            deny_self_developed_mount_state("su-list")?;
            crate::su_daemon::su_list();
            Ok(())
        }
        Commands::SuGrant { uid } => {
            deny_self_developed_mount_state("su-grant")?;
            crate::su_daemon::su_grant(uid)
        }
        Commands::SuRevoke { uid } => {
            deny_self_developed_mount_state("su-revoke")?;
            crate::su_daemon::su_revoke(uid)
        }
        Commands::MagicMount { work, dry_run } => {
            deny_self_developed_mount_state("magic-mount")?;
            crate::magic_mount::cli_magic_mount(work, dry_run)
        }
        Commands::Resetprop { args } => {
            let mut full_args = vec!["resetprop".to_string()];
            full_args.extend(args);
            crate::resetprop::resetprop_main(&full_args)
        }

        Commands::Kernel { command } => match command {
            Kernel::NukeExt4Sysfs { mnt } => ksucalls::nuke_ext4_sysfs(&mnt),
            Kernel::Umount { command } => match command {
                UmountOp::Add { mnt, flags } => ksucalls::umount_list_add(&mnt, flags),
                UmountOp::Del { mnt } => ksucalls::umount_list_del(&mnt),
                UmountOp::Wipe => ksucalls::umount_list_wipe(),
            },
            Kernel::NotifyModuleMounted => {
                ksucalls::report_module_mounted();
                Ok(())
            }
        },
        Commands::BootTxn { command } => match command {
            BootTxnCmd::Clear => crate::boot_txn::clear().map(|had| {
                if had {
                    println!("cleared the pending boot transaction");
                } else {
                    println!("no boot transaction was pending");
                }
            }),
        },
        Commands::Initrc { command } => match command {
            Initrc::Refresh => module::refresh_preinit(),
        },
        #[cfg(target_os = "android")]
        Commands::Stealth { command } => crate::stealth::handle(command),
        #[cfg(target_arch = "aarch64")]
        Commands::Susfs { command } => match command {
            Susfs::Status => {
                println!("{}", susfs::get_susfs_status());
                Ok(())
            }
            Susfs::Version => {
                println!("{}", susfs::get_susfs_version());
                Ok(())
            }
            Susfs::Variant => {
                println!("{}", susfs::get_susfs_variant());
                Ok(())
            }
            Susfs::Features => {
                println!("{}", susfs::get_susfs_features());
                Ok(())
            }
            Susfs::SetUname { release, version } => susfs::set_uname(&release, &version),
            Susfs::SetCmdlineOrBootconfig { path } => susfs::set_cmdline_or_bootconfig(&path),
            Susfs::EnableLog { enabled } => susfs::enable_log(enabled != 0),
            Susfs::EnableAvcLogSpoofing { enabled } => susfs::enable_avc_log_spoofing(enabled != 0),
            Susfs::HideSusMntsForNonSuProcs { enabled } => {
                susfs::hide_sus_mnts_for_non_su_procs(enabled != 0)
            }
            Susfs::AddOpenRedirect {
                target,
                redirected,
                uid_scheme,
            } => susfs::add_open_redirect(&target, &redirected, uid_scheme),
            Susfs::AddSusMap { path } => susfs::add_sus_map(&path),
            Susfs::AddSusPath { path } => susfs::add_sus_path(&path),
            Susfs::AddSusPathLoop { path } => susfs::add_sus_path_loop(&path),
            Susfs::AddSusKstat { path } => susfs::add_sus_kstat(&path),
            Susfs::UpdateSusKstat { path } => susfs::update_sus_kstat(&path),
            Susfs::UpdateSusKstatFullClone { path } => susfs::update_sus_kstat_full_clone(&path),
            Susfs::AddSusKstatStatically {
                path,
                ino,
                dev,
                nlink,
                size,
                atime_sec,
                atime_nsec,
                mtime_sec,
                mtime_nsec,
                ctime_sec,
                ctime_nsec,
                blocks,
                blksize,
            } => susfs::add_sus_kstat_statically(
                &path, ino, dev, nlink, size, atime_sec, atime_nsec, mtime_sec, mtime_nsec,
                ctime_sec, ctime_nsec, blocks, blksize,
            ),
            Susfs::Module { command } => {
                use crate::{susfs_config, susfs_module};
                match command {
                    SusfsModuleCmd::Install => {
                        susfs_config::set(susfs_config::KEY_AUTO_START_ENABLED, "true")?;
                        susfs_module::install_module()?;
                        println!("SuSFS module installed successfully");
                    }
                    SusfsModuleCmd::Remove => {
                        susfs_module::remove_module()?;
                        susfs_config::set(susfs_config::KEY_AUTO_START_ENABLED, "false")?;
                        println!("SuSFS module removed successfully");
                    }
                    SusfsModuleCmd::Status => {
                        if susfs_module::is_module_installed() {
                            println!("installed");
                        } else {
                            println!("not installed");
                        }
                    }
                }
                Ok(())
            }
            Susfs::Config { command } => {
                use crate::{susfs_config, susfs_module};
                std::fs::create_dir_all(defs::WORKING_DIR)?;
                let config_lock = std::fs::File::options()
                    .create(true)
                    .truncate(false)
                    .read(true)
                    .write(true)
                    .open(std::path::Path::new(defs::WORKING_DIR).join(".susfs_config.lock"))?;
                config_lock.lock()?;
                match command {
                    SusfsConfigCmd::Get { key } => {
                        println!("{}", susfs_config::get(&key)?);
                    }
                    SusfsConfigCmd::Set { key, value } => {
                        let previous = susfs_config::load_config()?;
                        susfs_config::set(&key, &value)?;
                        if let Err(error) = susfs_module::sync_module_from_config() {
                            susfs_config::save_config(&previous).context(
                                "Failed to roll back SUSFS config after module sync failure",
                            )?;
                            return Err(error);
                        }
                        println!("ok");
                    }
                    SusfsConfigCmd::Remove { key } => {
                        susfs_config::remove(&key)?;
                        susfs_module::sync_module_from_config()?;
                        println!("ok");
                    }
                    SusfsConfigCmd::Clear => {
                        susfs_config::clear()?;
                        susfs_module::sync_module_from_config()?;
                        println!("ok");
                    }
                    SusfsConfigCmd::Reset => {
                        susfs_config::reset_to_defaults()?;
                        susfs_module::sync_module_from_config()?;
                        println!("ok");
                    }
                    SusfsConfigCmd::List => {
                        println!("{}", susfs_config::export_json()?);
                    }
                }
                Ok(())
            }
        },
    };

    if let Err(e) = &result {
        log::error!("Error: {e:?}");
    }
    result
}
