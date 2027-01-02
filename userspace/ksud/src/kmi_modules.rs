//! Provision the pinned Zygisk releases as ordinary, enabled modules.
//!
//! Nothing here installs into `builtin/`: both payloads are unpacked and
//! installed by their own upstream `customize.sh` through ksud's `installer.sh`
//! (`BOOTMODE=false`) into `/data/adb/modules/<id>`. They appear on the Manager's
//! module page and can be toggled, disabled, updated or uninstalled there.
//! Removing them is respected; only an external Zygisk loader triggers yield.

use anyhow::{Context, Result, bail, ensure};
use log::{info, warn};
use std::fmt::Write as _;
use std::fs::{self, DirBuilder, File, OpenOptions, Permissions};
use std::io::{self, Cursor};
use std::os::unix::fs::{DirBuilderExt, FileTypeExt, PermissionsExt};
use std::os::unix::io::AsRawFd;
use std::os::unix::net::UnixDatagram;
use std::os::unix::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::{Duration, Instant};
use zip::ZipArchive;

use crate::kmi_module_plan::{
    HMA_MODULE, HMA_STAMP, InstallDecision, LEGACY_OPT_IN_FILE, ModuleFacts, Presence,
    REZYGISK_MODULE, REZYGISK_STAMP, YIELD_MARKER, YieldAction, daemon_state_running,
    decide_provision, is_external_provider_id, is_fully_active, is_rezygisk_module_id,
    module_prop_value, monitor_health_state, reported_module_ids, strip_legacy_bridge_block,
    yield_action, zygote_state_injected,
};
use crate::{assets, defs, module, restorecon, sepolicy, utils};

const REZYGISK_ZIP: &[u8] = include_bytes!("../bundled-modules/rezygisk.zip");
const HMA_ZIP: &[u8] = include_bytes!("../bundled-modules/hma_oss_zygisk.zip");
const REZYGISK_PIN_SHA256: &str =
    "7904649b8dcaf2b060c3432df4fee302aeb1258da199d2b425335e82d49510e6";
const HMA_PIN_SHA256: &str = "fad6d3224398f09ad2fbbd52ee5328b9b38fc6ad65d751cb6a8e8acfec1fd770";
const STATE_DIR: &str = "/data/adb/ksu/kmi-modules";
const BOOT_READY: &str = "/data/adb/ksu/kmi-modules/.boot-ready";
const MANAGER_READY: &str = "/data/adb/ksu/kmi-modules/.manager-ready";
const APP_PENDING: &str = ".xec-manager-pending";
const HMA_PACKAGE: &str = "org.frknkrc44.hma_oss";
const INSTALL_TIMEOUT_SECS: u64 = 45;
const EXTRA_SEPOLICY_BEGIN: &str = "# XEC-SEPOLICY-SUPPLEMENT-BEGIN";
const EXTRA_SEPOLICY_END: &str = "# XEC-SEPOLICY-SUPPLEMENT-END";
const MONITOR_SOCKET_PATH: &str = "/data/adb/rezygisk/init_monitor";
const REZYGISK_STATE_JSON: &str = "/data/adb/rezygisk/state.json";
const SWITCH_WAIT_SECS: u64 = 8;
const RUNTIME_LOCK_FILE: &str = "/data/adb/ksu/kmi-modules/.zygisk-runtime.lock";
// ReZygisk's upstream rules are sufficient after mapping `ksu` to `xecpro`.
// Do not supplement them with `domain`, `appdomain` or `system_file` grants:
// the full activation and HMA-OSS injection path was verified with this block
// absent under SELinux enforcing. New rules must be justified by a real AVC.
const REZYGISK_EXTRA_POLICY: &str = "";
const INSTALLER_CONTENT: &str = include_str!("installer.sh");

fn missing(path: &Path) -> Result<bool> {
    match fs::symlink_metadata(path) {
        Ok(_) => Ok(false),
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(true),
        Err(error) => Err(error).with_context(|| format!("inspect {}", path.display())),
    }
}

fn mkdir(path: &Path) -> io::Result<()> {
    DirBuilder::new().recursive(true).mode(0o755).create(path)
}

fn is_enabled(path: &Path) -> bool {
    path.join("module.prop").is_file()
        && !path.join(defs::DISABLE_FILE_NAME).exists()
        && !path.join(defs::REMOVE_FILE_NAME).exists()
}

fn module_dir(id: &str) -> PathBuf {
    Path::new(defs::MODULE_DIR).join(id)
}

fn module_update_dir(id: &str) -> PathBuf {
    Path::new(defs::MODULE_UPDATE_DIR).join(id)
}

fn state_dir() -> PathBuf {
    PathBuf::from(STATE_DIR)
}

fn stamp_for(id: &str) -> &'static str {
    if id == REZYGISK_MODULE {
        REZYGISK_STAMP
    } else {
        HMA_STAMP
    }
}

fn has_loader_binary(path: &Path) -> bool {
    [
        "zygiskd",
        "zygiskd64",
        "zygiskd32",
        "zygisk-ptrace64",
        "zygisk-ptrace32",
    ]
    .iter()
    .any(|name| path.join("bin").join(name).is_file())
}

/// Like SukiSU Nova's `is_provider_module`, check both the directory name and the
/// declared `module.prop` `id=`, because providers do not always name their folder
/// after their id.
fn has_other_loader() -> Result<bool> {
    for root in [defs::MODULE_DIR, defs::MODULE_UPDATE_DIR] {
        let entries = match fs::read_dir(root) {
            Ok(entries) => entries,
            Err(error) if error.kind() == io::ErrorKind::NotFound => continue,
            Err(error) => return Err(error.into()),
        };
        for entry in entries {
            let entry = entry?;
            let dir = entry.path();
            if !dir.is_dir() || !is_enabled(&dir) {
                continue;
            }
            let dir_id = entry.file_name().to_string_lossy().into_owned();
            let prop_id = fs::read_to_string(dir.join("module.prop"))
                .ok()
                .and_then(|content| module_prop_value(&content, "id").map(str::to_owned))
                .unwrap_or_default();
            if is_rezygisk_module_id(&dir_id, &prop_id) {
                continue;
            }
            if is_external_provider_id(&dir_id, &prop_id)
                || (dir.join("zygisk").is_dir() && has_loader_binary(&dir))
            {
                info!("KMI Zygisk: external Zygisk provider '{dir_id}' ({prop_id}) detected");
                return Ok(true);
            }
        }
    }
    Ok(false)
}

fn module_facts(state: &Path, id: &str) -> Result<ModuleFacts> {
    let dir = module_dir(id);
    let installed = !missing(&dir)?;
    // Layouts from earlier builds (no sepolicy.rule) predate upstream
    // customize.sh; repair them in place while preserving user state.
    let needs_repair = installed
        && id == REZYGISK_MODULE
        && !dir.join("sepolicy.rule").is_file()
        && !dir.join(defs::REMOVE_FILE_NAME).exists();
    let stamp = !missing(&state.join(stamp_for(id)))? || !missing(&state.join(id))?;
    Ok(ModuleFacts {
        installed: Presence::of(installed),
        needs_repair: Presence::of(needs_repair),
        update_pending: Presence::of(!missing(&module_update_dir(id))?),
        // Legacy builds stamped `kmi-modules/<id>`; honour it so an uninstall
        // performed before upgrading is never re-provisioned.
        stamp: Presence::of(stamp),
        disabled: Presence::of(!missing(&dir.join(defs::DISABLE_FILE_NAME))?),
        remove: Presence::of(!missing(&dir.join(defs::REMOVE_FILE_NAME))?),
        yield_marker: Presence::of(!missing(&dir.join(YIELD_MARKER))?),
    })
}

fn apply_yield(dir: &Path, action: YieldAction) -> Result<()> {
    let disable = dir.join(defs::DISABLE_FILE_NAME);
    let marker = dir.join(YIELD_MARKER);
    // HMA-OSS is a Zygisk backend module: when our ReZygisk yields to an external
    // loader, HMA-OSS can also serve that loader instead of staying force-disabled.
    let hma_dir = module_dir(HMA_MODULE);
    let hma_yield_marker = hma_dir.join(YIELD_MARKER);
    match action {
        YieldAction::Keep => Ok(()),
        YieldAction::YieldToExternalLoader => {
            if is_enabled(dir) && !missing(&dir.join("bin")).unwrap_or(true) {
                stop_module_monitors(dir);
                stop_daemons_in_dir(dir);
            }
            if missing(&disable)? {
                File::create(&disable)?;
            }
            if missing(&marker)? {
                fs::write(&marker, b"external-loader\n")?;
            }
            if is_enabled(&hma_dir) {
                let hma_disable = hma_dir.join(defs::DISABLE_FILE_NAME);
                File::create(&hma_disable)?;
                if missing(&hma_yield_marker)? {
                    fs::write(&hma_yield_marker, b"external-loader\n")?;
                }
            }
            info!("KMI Zygisk: external Zygisk loader enabled; ReZygisk yields");
            Ok(())
        }
        YieldAction::ClearYield { reenable } => {
            if reenable && !missing(&disable)? {
                fs::remove_file(&disable)?;
                info!("KMI Zygisk: ReZygisk re-enabled");
            }
            if !missing(&marker)? {
                fs::remove_file(&marker)?;
            }
            if !missing(&hma_yield_marker)? {
                let hma_disable = hma_dir.join(defs::DISABLE_FILE_NAME);
                if !missing(&hma_disable)? {
                    fs::remove_file(&hma_disable)?;
                }
                fs::remove_file(&hma_yield_marker)?;
            }
            Ok(())
        }
    }
}

fn reconcile_zygisk_loader(state: &Path) -> Result<()> {
    let legacy = state.join(LEGACY_OPT_IN_FILE);
    if !missing(&legacy)? {
        let _ = fs::remove_file(&legacy);
    }
    let dir = module_dir(REZYGISK_MODULE);
    let external = has_other_loader()?;
    let facts = module_facts(state, REZYGISK_MODULE)?;
    // `yield_action` handles both directions of YIELD_MARKER: while an external
    // loader is enabled it (re)applies yield, and once none is enabled it lifts
    // only yield-marked disables (legacy default-disable markers included),
    // never a user's manual disable without a marker.
    apply_yield(&dir, yield_action(facts, external))
}

fn ensure_adb_private() -> Result<()> {
    let adb_dir = Path::new(defs::ADB_DIR);
    let meta = fs::metadata(adb_dir)?;
    let mode = meta.permissions().mode() & 0o777;
    if mode != 0o700 {
        fs::set_permissions(adb_dir, Permissions::from_mode(0o700))?;
    }
    Ok(())
}

fn verify_zip_digest(id: &str, zip_bytes: &[u8]) -> Result<()> {
    let expected = if id == REZYGISK_MODULE {
        REZYGISK_PIN_SHA256
    } else {
        HMA_PIN_SHA256
    };
    ensure!(
        sha256::digest(zip_bytes) == expected,
        "pinned {id} archive sha256 mismatch"
    );
    Ok(())
}

fn build_installer_script(id: &str, current_exe: &Path) -> String {
    let mut script = String::with_capacity(INSTALLER_CONTENT.len() + 1024);
    script.push_str(INSTALLER_CONTENT);
    script.push_str(
        "\n\n# Non-recovery module installation driven by xudc:\n\
         mount_partitions() { :; }\n\
         ui_print() { echo \"$1\"; }\n",
    );
    let _ = writeln!(
        script,
        "check_sepolicy() {{ '{}' sepolicy check \"$1\"; }}",
        current_exe.display()
    );
    if id == HMA_MODULE {
        // PackageManager is not up at post-fs-data; skip pm/settings probes in
        // customize.d. The HMA-OSS manager APK is installed by install_manager().
        script.push_str("pm() { return 1; }\nsettings() { return 1; }\n");
    }
    script.push_str("\ninstall_module\n");
    script
}

fn read_log_tail(path: &Path) -> String {
    fs::read_to_string(path)
        .unwrap_or_default()
        .lines()
        .rev()
        .take(12)
        .collect::<Vec<_>>()
        .into_iter()
        .rev()
        .collect::<Vec<_>>()
        .join(" | ")
}

fn installer_shell() -> PathBuf {
    let busybox = PathBuf::from(assets::busybox_path());
    if utils::usable_binary(&busybox) {
        busybox
    } else {
        PathBuf::from("/system/bin/sh")
    }
}

fn run_upstream_installer(state: &Path, id: &str, zip_bytes: &[u8]) -> Result<()> {
    verify_zip_digest(id, zip_bytes)?;
    mkdir(state)?;
    let staging = tempfile::Builder::new()
        .prefix(".kmi-install-")
        .permissions(Permissions::from_mode(0o700))
        .tempdir_in(state)?;

    let zip_path = staging.path().join(format!("{id}.zip"));
    fs::write(&zip_path, zip_bytes)?;
    let tmpdir = staging.path().join("tmp");
    mkdir(&tmpdir)?;
    let log_path = staging.path().join("install.log");

    let current_exe = std::env::current_exe().context("locate current xudc binary")?;
    let script = build_installer_script(id, &current_exe);

    let log_out = File::create(&log_path)?;
    let log_err = log_out.try_clone()?;
    let shell = installer_shell();
    let is_busybox = shell
        .file_name()
        .is_some_and(|name| name.to_string_lossy().contains("busybox"));
    let mut cmd = Command::new(&shell);
    if is_busybox {
        cmd.arg("sh");
    }
    cmd.arg("-c")
        .arg(&script)
        .envs(module::get_common_script_envs(Some(id)))
        .env(
            "PATH",
            format!("{}:/system/bin:/system/xbin", assets::binary_dir()),
        )
        .env("BOOTMODE", "false")
        .env("KSU", "true")
        .env("OUTFD", "1")
        .env("ZIPFILE", &zip_path)
        .env("KSU_EXPECTED_MODULE_ID", id)
        .env("KSU_INSTALL_TMPDIR", &tmpdir)
        .stdin(Stdio::null())
        .stdout(Stdio::from(log_out))
        .stderr(Stdio::from(log_err));
    unsafe {
        use std::os::unix::process::CommandExt;
        cmd.pre_exec(|| {
            libc::setpgid(0, 0);
            Ok(())
        });
    }

    let mut child = cmd
        .spawn()
        .with_context(|| format!("spawn upstream installer for {id} ({})", shell.display()))?;
    let deadline = Instant::now() + Duration::from_secs(INSTALL_TIMEOUT_SECS);
    let status = loop {
        if let Some(status) = child.try_wait()? {
            break status;
        }
        if Instant::now() >= deadline {
            unsafe {
                libc::kill(-(child.id() as i32), libc::SIGKILL);
            }
            let _ = child.wait();
            let tail = read_log_tail(&log_path);
            bail!("{id} upstream installer timed out; log: {tail}");
        }
        std::thread::sleep(Duration::from_millis(200));
    };

    if !status.success() {
        let tail = read_log_tail(&log_path);
        bail!("{id} upstream installer failed ({status}); log: {tail}");
    }
    Ok(())
}

fn copy_tree(src: &Path, dst: &Path) -> Result<()> {
    mkdir(dst)?;
    let perms = fs::metadata(src)?.permissions().mode() & 0o777;
    fs::set_permissions(dst, Permissions::from_mode(perms))?;
    for entry in fs::read_dir(src)? {
        let entry = entry?;
        let from = entry.path();
        let to = dst.join(entry.file_name());
        let meta = fs::symlink_metadata(&from)?;
        if meta.file_type().is_symlink() {
            std::os::unix::fs::symlink(fs::read_link(&from)?, &to)?;
        } else if meta.is_dir() {
            copy_tree(&from, &to)?;
        } else if meta.is_file() {
            fs::copy(&from, &to)?;
            fs::set_permissions(&to, permissions_mode(&meta))?;
        }
    }
    Ok(())
}

fn permissions_mode(meta: &fs::Metadata) -> Permissions {
    Permissions::from_mode(meta.permissions().mode() & 0o777)
}

struct ModuleBackup {
    staging: tempfile::TempDir,
    id: String,
    had_dir: bool,
    saved_hooks: Vec<(String, PathBuf)>,
}

impl ModuleBackup {
    fn create(state: &Path, id: &str) -> Result<Self> {
        let staging = tempfile::Builder::new()
            .prefix(".kmi-backup-")
            .permissions(Permissions::from_mode(0o700))
            .tempdir_in(state)?;
        let dir = module_dir(id);
        let had_dir = !missing(&dir)?;
        if had_dir {
            copy_tree(&dir, &staging.path().join(id))?;
        }
        let mut saved_hooks = Vec::new();
        for rel in [
            "post-fs-data.d/rezygisk.sh",
            "post-mount.d/rezygisk.sh",
            "post-fs-data.d/hmaoss.sh",
            "post-mount.d/hmaoss.sh",
            "boot-completed.d/hmaoss.sh",
        ] {
            let hook = Path::new(defs::ADB_DIR).join(rel);
            if !missing(&hook)? {
                let name = rel.replace('/', "_");
                let saved = staging.path().join(&name);
                fs::copy(&hook, &saved)?;
                fs::set_permissions(&saved, permissions_mode(&fs::metadata(&hook)?))?;
                saved_hooks.push((rel.to_string(), hook));
            }
        }
        Ok(Self {
            staging,
            id: id.to_string(),
            had_dir,
            saved_hooks,
        })
    }

    fn restore(&self) -> Result<()> {
        let dir = module_dir(&self.id);
        if !missing(&dir)? {
            fs::remove_dir_all(&dir)?;
        }
        if self.had_dir {
            copy_tree(&self.staging.path().join(&self.id), &dir)?;
        }
        for (rel, dest) in &self.saved_hooks {
            let name = rel.replace('/', "_");
            if let Some(parent) = dest.parent() {
                mkdir(parent)?;
            }
            let saved = self.staging.path().join(name);
            fs::copy(&saved, dest)?;
            fs::set_permissions(dest, permissions_mode(&fs::metadata(&saved)?))?;
        }
        Ok(())
    }
}

fn restore_module_contexts(dir: &Path) -> Result<()> {
    restorecon::restore_syscon(dir)?;
    for lib in ["lib", "lib64"] {
        let lib_dir = dir.join(lib);
        if lib_dir.is_dir() {
            for entry in fs::read_dir(&lib_dir)? {
                restorecon::lsetfilecon(entry?.path(), "u:object_r:system_lib_file:s0")?;
            }
            restorecon::lsetfilecon(&lib_dir, "u:object_r:system_lib_file:s0")?;
        }
    }
    Ok(())
}

fn finalize_rezygisk(
    dir: &Path,
    user_disabled_before: bool,
    remove_before: bool,
    update_before: bool,
) -> Result<()> {
    ensure!(
        dir.join("module.prop").is_file(),
        "rezygisk module.prop missing"
    );
    ensure!(
        dir.join("module.prop.bak").is_file(),
        "rezygisk module.prop.bak missing"
    );
    ensure!(has_loader_binary(dir), "rezygisk daemon binary missing");

    restore_module_contexts(dir)?;
    for hook in [
        Path::new(defs::ADB_DIR).join("post-fs-data.d/rezygisk.sh"),
        Path::new(defs::ADB_DIR).join("post-mount.d/rezygisk.sh"),
    ] {
        if hook.is_file() {
            fs::set_permissions(&hook, Permissions::from_mode(0o755))?;
            restorecon::setsyscon(&hook)?;
        }
    }

    let disable = dir.join(defs::DISABLE_FILE_NAME);
    if user_disabled_before && missing(&disable)? {
        File::create(&disable)?;
    }
    let remove = dir.join(defs::REMOVE_FILE_NAME);
    if remove_before && missing(&remove)? {
        File::create(&remove)?;
    }
    let update = dir.join("update");
    if update_before && missing(&update)? {
        File::create(&update)?;
    }
    remove_legacy_bridge_rules(dir)?;
    Ok(())
}

fn canonical_policy_line(line: &str) -> Option<String> {
    let stripped = line.split('#').next().unwrap_or("");
    let padded = stripped.replace('{', " { ").replace('}', " } ");
    let mut tokens: Vec<&str> = padded.split_whitespace().collect();
    if tokens.is_empty() {
        return None;
    }
    if tokens.contains(&"magisk") {
        return None;
    }
    for token in &mut tokens {
        if *token == "ksu" {
            *token = "xecpro";
        }
    }
    Some(tokens.join(" "))
}

fn normalize_rezygisk_sepolicy_text(input: &str) -> String {
    let stripped = strip_legacy_bridge_block(input);
    // Drop any previous supplement block before regenerating it.
    let without_old_supplement = if let Some(begin) = stripped.find(EXTRA_SEPOLICY_BEGIN) {
        stripped[begin..].find(EXTRA_SEPOLICY_END).map_or_else(
            || stripped[..begin].to_string(),
            |end_rel| {
                let end = begin + end_rel + EXTRA_SEPOLICY_END.len();
                format!("{}\n{}", &stripped[..begin], &stripped[end..])
            },
        )
    } else {
        stripped
    };

    let mut lines: Vec<String> = Vec::new();
    for line in without_old_supplement.lines() {
        if line.trim_start().starts_with('#') {
            let trimmed = line.trim();
            if trimmed.starts_with("# XEC-") {
                continue;
            }
            if lines.last().is_none_or(|l: &String| l.is_empty()) {
                lines.push(trimmed.to_string());
            }
            continue;
        }
        if let Some(normalized) = canonical_policy_line(line)
            && !lines.iter().any(|existing| existing == &normalized)
        {
            lines.push(normalized);
        }
    }
    while lines.last().is_some_and(String::is_empty) {
        lines.pop();
    }
    let mut out = lines.join("\n");
    out.push_str("\n\n");
    for line in REZYGISK_EXTRA_POLICY.lines() {
        if let Some(normalized) = canonical_policy_line(line)
            && !out.lines().any(|existing| existing == normalized)
        {
            out.push_str(&normalized);
            out.push('\n');
        }
    }
    out
}

fn remove_legacy_bridge_rules(dir: &Path) -> Result<()> {
    let rule_path = dir.join("sepolicy.rule");
    let current = fs::read_to_string(&rule_path).unwrap_or_default();
    let updated = normalize_rezygisk_sepolicy_text(&current);
    if updated != current {
        fs::write(&rule_path, updated.as_bytes())?;
        fs::set_permissions(&rule_path, Permissions::from_mode(0o644))?;
        restorecon::setsyscon(&rule_path)?;
    }
    if rule_path.exists() {
        sepolicy::check_rule(rule_path.to_str().context("sepolicy.rule path")?)?;
    }
    Ok(())
}

fn finalize_hma(dir: &Path) -> Result<()> {
    ensure!(
        dir.join("module.prop").is_file(),
        "hma_oss_zygisk module.prop missing"
    );
    ensure!(
        dir.join("module.prop.bak").is_file(),
        "hma module.prop.bak missing"
    );
    ensure!(dir.join("zygisk").is_dir(), "hma zygisk dir missing");
    restore_module_contexts(dir)?;
    let boot_hook = Path::new(defs::ADB_DIR).join("boot-completed.d/hmaoss.sh");
    if boot_hook.is_file() {
        fs::set_permissions(&boot_hook, Permissions::from_mode(0o755))?;
        restorecon::setsyscon(&boot_hook)?;
    }
    if missing(&dir.join(APP_PENDING))? {
        fs::write(dir.join(APP_PENDING), b"1\n")?;
    }
    Ok(())
}

fn touch_stamp(state: &Path, id: &str) -> Result<()> {
    let stamp = state.join(stamp_for(id));
    if missing(&stamp)? {
        File::create(stamp)?;
    }
    Ok(())
}

fn provision_one(state: &Path, id: &str, zip_bytes: &[u8], external_loader: bool) -> Result<()> {
    let facts = module_facts(state, id)?;
    let decision = decide_provision(facts, external_loader);
    match decision {
        InstallDecision::SkipRemoved | InstallDecision::SkipPendingUpdate => {
            info!("KMI {id}: remove/update marker present; preserving module state");
            touch_stamp(state, id)?;
            return Ok(());
        }
        InstallDecision::SkipAlreadyInstalled => {
            let dir = module_dir(id);
            if id == REZYGISK_MODULE && dir.join("sepolicy.rule").is_file() {
                remove_legacy_bridge_rules(&dir)?;
            }
            touch_stamp(state, id)?;
            return Ok(());
        }
        InstallDecision::SkipExternalLoader => {
            info!("KMI {id}: skipped because another Zygisk loader is enabled");
            return Ok(());
        }
        InstallDecision::KeepUserDisabled => {
            touch_stamp(state, id)?;
            return Ok(());
        }
        InstallDecision::SkipStamped => {
            // Previously provisioned and then removed by the user: never reinstall.
            return Ok(());
        }
        InstallDecision::Install => {}
    }

    ensure!(
        id != HMA_MODULE || (!external_loader && is_enabled(&module_dir(REZYGISK_MODULE))),
        "rezygisk not enabled for HMA-OSS"
    );

    mkdir(Path::new(defs::MODULE_DIR))?;
    let dir = module_dir(id);
    // Only preserve `disable` across an upgrade/repair if this is not a
    // default-disabled legacy marker (reconcile_zygisk_loader already lifted
    // yield-marked disables). A real manual disable without a marker is kept.
    let user_disabled_before = facts.disabled.is_present() && !facts.yield_marker.is_present();
    let remove_before = facts.remove.is_present();
    let backup = ModuleBackup::create(state, id)?;
    if let Err(error) = run_upstream_installer(state, id, zip_bytes) {
        warn!("KMI {id}: upstream installer failed, restoring previous state: {error:#}");
        if let Err(restore_err) = backup.restore() {
            warn!("KMI {id}: failed to restore backup after installer failure: {restore_err:#}");
        }
        return Err(error);
    }

    let finalize_result = if id == REZYGISK_MODULE {
        finalize_rezygisk(&dir, user_disabled_before, remove_before, false)
    } else {
        finalize_hma(&dir)
    };
    if let Err(error) = finalize_result {
        warn!("KMI {id}: layout finalization failed, restoring previous state: {error:#}");
        if let Err(restore_err) = backup.restore() {
            warn!("KMI {id}: failed to restore backup after finalization error: {restore_err:#}");
        }
        return Err(error);
    }

    touch_stamp(state, id)?;
    info!("KMI {id}: installed upstream standard module into /data/adb/modules/{id}");
    Ok(())
}

/// Shared implementation used both by the kernel boot path (inside the module
/// mutation lock) and by the diagnostic CLI entry (`module zygisk-provision`).
pub fn provision_now() -> Result<()> {
    let state = state_dir();
    mkdir(&state)?;
    if !utils::is_mount_state() {
        if let Err(error) = assets::ensure_binaries(true) {
            warn!("KMI Zygisk: ensure_binaries failed: {error:#}");
        }
        if let Err(error) = utils::refresh_daemon_links() {
            warn!("KMI Zygisk: refresh_daemon_links failed: {error:#}");
        }
    }
    reconcile_zygisk_loader(&state)?;
    let external = has_other_loader()?;
    ensure_adb_private()?;

    if let Err(error) = provision_one(&state, REZYGISK_MODULE, REZYGISK_ZIP, external) {
        warn!("KMI ReZygisk provisioning deferred: {error:#}");
    }

    let loader = module_dir(REZYGISK_MODULE);
    if is_enabled(&loader)
        && has_loader_binary(&loader)
        && !external
        && let Err(error) = provision_one(&state, HMA_MODULE, HMA_ZIP, external)
    {
        warn!("KMI HMA-OSS provisioning deferred: {error:#}");
    }
    if utils::getprop("sys.boot_completed").is_some_and(|value| value.trim() == "1") {
        try_install_manager();
    }
    Ok(())
}

/// Runs under the existing module mutation lock, before policies and scripts.
pub fn prepare_first_boot() -> Result<()> {
    provision_now()
}

pub fn mark_boot_ready() {
    let mark = || -> Result<()> {
        if manager_install_pending()? {
            mkdir(&state_dir())?;
            fs::write(BOOT_READY, module::boot_id()?)?;
        }
        Ok(())
    };
    if let Err(error) = mark() {
        warn!("KMI bundle: could not record boot readiness: {error:#}");
    }
}

fn manager_install_pending() -> Result<bool> {
    let hma = module_dir(HMA_MODULE);
    if !missing(Path::new(MANAGER_READY))? || !is_enabled(&hma) {
        return Ok(false);
    }
    let loader = module_dir(REZYGISK_MODULE);
    if !is_enabled(&loader) || !has_loader_binary(&loader) {
        return Ok(false);
    }
    if hma.join(APP_PENDING).is_file() {
        return Ok(true);
    }
    // Legacy installs had no APP_PENDING marker; fall back to their stamps.
    let state = state_dir();
    Ok(!missing(&state.join(HMA_MODULE))?
        || (!missing(&state.join(stamp_for(HMA_MODULE)))?
            && hma.join("module.prop.bak").is_file()
            && hma.join("hmaoss.sh").is_file()))
}

fn package_command() -> Command {
    let mut command = Command::new("/system/bin/timeout");
    command.args(["30", "/system/bin/cmd", "package"]);
    command
}

fn install_manager() -> Result<()> {
    if !manager_install_pending()? {
        return Ok(());
    }
    let installed = package_command()
        .args(["path", "--user", "0", HMA_PACKAGE])
        .output()?;
    if !installed.status.success() || !installed.stdout.starts_with(b"package:") {
        // Stream the original APK to PackageManager; it cannot read /data/adb.
        let mut zip = ZipArchive::new(Cursor::new(HMA_ZIP))?;
        let mut apk = zip.by_name("manager.apk")?;
        let mut install = package_command()
            .args(["install", "--user", "0", "-S", &apk.size().to_string()])
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()?;
        let result = io::copy(
            &mut apk,
            &mut install.stdin.take().context("no install stdin")?,
        );
        let output = install.wait_with_output()?;
        ensure!(
            output.status.success(),
            "PackageManager: {}{}",
            String::from_utf8_lossy(&output.stdout),
            String::from_utf8_lossy(&output.stderr)
        );
        result?;
        info!("KMI bundle: HMA-OSS manager installed for Android user 0");
    }
    if missing(Path::new(MANAGER_READY))? {
        mkdir(&state_dir())?;
        File::create(MANAGER_READY)?;
    }
    let pending = module_dir(HMA_MODULE).join(APP_PENDING);
    if !missing(&pending)? {
        let _ = fs::remove_file(pending);
    }
    Ok(())
}

fn try_install_manager() {
    if let Err(error) = install_manager() {
        warn!("KMI bundle: HMA-OSS manager installation deferred: {error:#}");
    }
}

pub fn on_boot_completed() {
    if utils::is_safe_mode()
        || utils::foreign_magisk_owns_modules()
        || module::module_startup_blocked()
    {
        return;
    }
    try_install_manager();
    // SukiSU Nova's `ensure_armed()` safety net for a full boot, spawned detached
    // so an idempotent check never delays `boot-completed` and never touches a
    // zygote that is already serving our modules.
    spawn_runtime_ensure("boot-completed");
}

fn spawn_runtime_ensure(source: &str) {
    let daemon = Path::new(defs::DAEMON_PATH);
    if !daemon.is_file() {
        return;
    }
    let spawned = unsafe {
        Command::new(daemon)
            .args(["module", "zygisk-ensure"])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .process_group(0)
            .pre_exec(|| {
                utils::switch_cgroups();
                Ok(())
            })
            .spawn()
    };
    match spawned {
        Ok(child) => info!(
            "KMI Zygisk: scheduled runtime ensure ({source}, pid {})",
            child.id()
        ),
        Err(error) => warn!("KMI Zygisk: could not spawn runtime ensure ({source}): {error}"),
    }
}

/// Serialize runtime mutations across `boot-completed`, `late-load` and manual
/// `zygisk-ensure` / `zygisk switch` invocations. `flock` is released on `File`
/// drop and never inherited across `exec` (`O_CLOEXEC`).
fn acquire_runtime_lock() -> Option<File> {
    let file = OpenOptions::new()
        .read(true)
        .write(true)
        .create(true)
        .truncate(false)
        .open(RUNTIME_LOCK_FILE)
        .ok()?;
    let rc = unsafe { libc::flock(file.as_raw_fd(), libc::LOCK_EX) };
    if rc != 0 {
        warn!("KMI Zygisk: flock failed: {}", io::Error::last_os_error());
        return None;
    }
    Some(file)
}

fn tracer_binary_name() -> Option<&'static str> {
    let base = module_dir(REZYGISK_MODULE).join("bin");
    if base.join("zygisk-ptrace64").is_file() {
        Some("zygisk-ptrace64")
    } else if base.join("zygisk-ptrace32").is_file() {
        Some("zygisk-ptrace32")
    } else {
        None
    }
}

fn current_tracer_abi(tracer_name: &str) -> &'static str {
    if tracer_name.ends_with("64") {
        "64"
    } else {
        "32"
    }
}

fn init_tracer_pid() -> u32 {
    fs::read_to_string("/proc/1/status")
        .unwrap_or_default()
        .lines()
        .find_map(|line| line.strip_prefix("TracerPid:")?.trim().parse().ok())
        .unwrap_or(0)
}

/// `/proc/<pid>/exe` for a live process (ignores zombie/no-exe processes and
/// strips the kernel's `" (deleted)"` suffix from replaced binaries).
fn process_exe(pid: i32) -> Option<PathBuf> {
    let target = fs::read_link(format!("/proc/{pid}/exe")).ok()?;
    let raw = target.to_string_lossy();
    let cleaned = raw.strip_suffix(" (deleted)").unwrap_or(&raw);
    Some(PathBuf::from(cleaned))
}

fn process_alive(pid: i32) -> bool {
    process_exe(pid).is_some()
}

fn init_tracer_exe() -> Option<(u32, PathBuf)> {
    let pid = init_tracer_pid();
    if pid == 0 {
        return None;
    }
    let exe = process_exe(pid as i32)?;
    Some((pid, exe))
}

/// Whether the process holding ptrace on init is our own module's tracer, matched
/// by executable path rather than `comm` (which external providers share).
fn init_traced_by_module(dir: &Path) -> bool {
    if init_tracer_pid() == 0 {
        return false;
    }
    init_tracer_exe().is_some_and(|(_, exe)| exe.starts_with(dir))
}

/// SukiSU Nova's `socket_reachable()`: socket inodes outlive their owner, so a
/// `connect` on a `SOCK_DGRAM` socket is what proves a live listener owns it.
/// Unlike `zygisk-ptrace64 ctl ...`, a zero-byte datagram connect delivers no
/// command byte, so the monitor's epoll loop is not woken with garbage input.
fn monitor_socket_reachable() -> bool {
    let socket = Path::new(MONITOR_SOCKET_PATH);
    if !fs::symlink_metadata(socket).is_ok_and(|meta| meta.file_type().is_socket()) {
        return false;
    }
    UnixDatagram::unbound()
        .and_then(|sock| sock.connect(socket))
        .is_ok()
}

fn read_runtime_prop(dir: &Path) -> String {
    fs::read_to_string(dir.join("module.prop")).unwrap_or_default()
}

fn read_state_json() -> String {
    fs::read_to_string(REZYGISK_STATE_JSON).unwrap_or_default()
}

/// Processes started from `dir` matched by `/proc/<pid>/exe`, like SukiSU Nova's
/// `provider_pids()` — immune to `comm` renames (`zn-daemon`), `execveat`, or
/// identically named monitors from external providers.
fn pids_under_dir(dir: &Path) -> Vec<i32> {
    let self_pid = std::process::id() as i32;
    let mut pids = Vec::new();
    if let Ok(entries) = fs::read_dir("/proc") {
        for entry in entries.flatten() {
            let Some(pid) = entry
                .file_name()
                .to_str()
                .and_then(|s| s.parse::<i32>().ok())
            else {
                continue;
            };
            if pid == self_pid {
                continue;
            }
            if process_exe(pid).is_some_and(|exe| exe.starts_with(dir)) {
                pids.push(pid);
            }
        }
    }
    pids.sort_unstable();
    pids
}

fn cmdline_args(pid: i32) -> Vec<String> {
    fs::read(format!("/proc/{pid}/cmdline"))
        .ok()
        .map_or_default(|raw| {
            raw.split(|b| *b == 0)
                .filter(|part| !part.is_empty())
                .map(|part| String::from_utf8_lossy(part).into_owned())
                .collect()
        })
}

/// Only real long-lived monitor processes (`argv[1] == "monitor"`), never the
/// short-lived `trace <pid>` injectors that hold `PTRACE_O_EXITKILL` on zygote.
fn monitor_pids_in_dir(dir: &Path) -> Vec<i32> {
    pids_under_dir(dir)
        .into_iter()
        .filter(|pid| {
            cmdline_args(*pid)
                .get(1)
                .is_some_and(|arg| arg == "monitor")
        })
        .collect()
}

/// Main daemons and companions (`zygiskd64` / `zygiskd32` / `zygiskd`), matched by
/// executable file name. Excludes `zygisk-ptrace*` `trace` children so stopping a
/// daemon never triggers `PTRACE_O_EXITKILL` on zygote.
fn daemon_pids_in_dir(dir: &Path) -> Vec<i32> {
    pids_under_dir(dir)
        .into_iter()
        .filter(|pid| {
            process_exe(*pid).is_some_and(|exe| {
                matches!(
                    exe.file_name()
                        .unwrap_or_default()
                        .to_string_lossy()
                        .as_ref(),
                    "zygiskd64" | "zygiskd32" | "zygiskd"
                )
            })
        })
        .collect()
}

fn run_tracer_ctl(dir: &Path, tracer_name: &str, sub: &str) -> bool {
    let mut cmd = Command::new(dir.join("bin").join(tracer_name));
    cmd.args(["ctl", sub])
        .current_dir(dir)
        .env_remove("ZYGISK_ENABLED")
        .envs(module::get_common_script_envs(Some(REZYGISK_MODULE)))
        .env(
            "PATH",
            format!("/system/bin:/system/xbin:{}", crate::assets::binary_dir()),
        )
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    cmd.status().is_ok_and(|s| s.success())
}

fn wait_until_secs(mut condition: impl FnMut() -> bool, secs: u64) -> bool {
    let deadline = Instant::now() + Duration::from_secs(secs);
    loop {
        if condition() {
            return true;
        }
        if Instant::now() >= deadline {
            return condition();
        }
        std::thread::sleep(Duration::from_millis(100));
    }
}

fn signal_all(pids: &[i32], signal: i32) {
    for &pid in pids {
        unsafe {
            libc::kill(pid, signal);
        }
    }
}

fn reap_children() {
    unsafe { while libc::waitpid(-1, std::ptr::null_mut(), libc::WNOHANG) > 0 {} }
}

/// Gracefully release init from our module's monitor(s) and exit the monitor.
///
/// Verified against ReZygisk `monitor.c` and `main.c`:
/// - `ctl <sub>` sends one `uint8_t` over `SOCK_DGRAM` (`start`=1, `stop`=2,
///   `exit`=3) to `<TMP_PATH>/init_monitor`.
/// - `STOP` sets `STOPPING`, sends `PTRACE_INTERRUPT` to init, and the SIGCHLD
///   handler answers `PTRACE_EVENT_STOP` with `PTRACE_DETACH` and sets `STOPPED`
///   (`state` `"2"`). `EXIT` only sets `EXITING` and stops epoll — it does NOT
///   detach init by itself.
/// - So we always issue `ctl stop`, wait for PID 1 `TracerPid` to drop to 0, and
///   only then issue `ctl exit` (with SIGTERM/SIGKILL fallback strictly on our
///   own `argv[1]=="monitor"` pids found via `/proc/<pid>/exe`). Never touch
///   `trace` children here: they hold `PTRACE_O_EXITKILL` on zygote.
/// - `monitor.c` never sets `PTRACE_O_EXITKILL` on init, so exiting a monitor
///   cannot kill PID 1.
fn stop_module_monitors(dir: &Path) {
    if monitor_pids_in_dir(dir).is_empty() && !monitor_socket_reachable() {
        return;
    }
    for tracer_name in ["zygisk-ptrace64", "zygisk-ptrace32"] {
        if dir.join("bin").join(tracer_name).is_file() {
            let _ = run_tracer_ctl(dir, tracer_name, "stop");
            break;
        }
    }
    let _ = wait_until_secs(|| init_tracer_pid() == 0, 4);
    for tracer_name in ["zygisk-ptrace64", "zygisk-ptrace32"] {
        if dir.join("bin").join(tracer_name).is_file() {
            let _ = run_tracer_ctl(dir, tracer_name, "exit");
            break;
        }
    }
    let _ = wait_until_secs(|| monitor_pids_in_dir(dir).is_empty(), 3);
    for signal in [libc::SIGTERM, libc::SIGKILL] {
        let pids = monitor_pids_in_dir(dir);
        if pids.is_empty() {
            break;
        }
        signal_all(&pids, signal);
        let _ = wait_until_secs(|| monitor_pids_in_dir(dir).is_empty(), 2);
    }
    reap_children();
}

/// Stop our daemon (`zygiskd64`/`zygiskd32`) and companion processes by
/// executable file name, never touching `trace` children, zygote or apps.
fn stop_daemons_in_dir(dir: &Path) {
    for signal in [libc::SIGTERM, libc::SIGKILL] {
        let victims = daemon_pids_in_dir(dir);
        if victims.is_empty() {
            break;
        }
        signal_all(&victims, signal);
        let timeout = if signal == libc::SIGTERM { 5 } else { 2 };
        let _ = wait_until_secs(|| !victims.iter().any(|pid| process_alive(*pid)), timeout);
    }
    reap_children();
}

/// Reset `module.prop` from `module.prop.bak` like upstream `rezygisk.sh` does so
/// `prepare_environment()` in a new monitor reads the pristine `description=`
/// instead of appending after our previous runtime status text.
fn reset_rezygisk_module_prop(dir: &Path) {
    let bak = dir.join("module.prop.bak");
    if bak.is_file()
        && let Err(error) = fs::copy(&bak, dir.join("module.prop"))
    {
        warn!("KMI Zygisk: failed to reset module.prop from .bak: {error}");
    }
}

/// Remove stale socket inodes from dead monitors/daemons (never remove a socket
/// whose monitor is still reachable). `monitor.c` `rezygiskd_listener_init()`
/// binds `init_monitor` without unlinking first — so stale `init_monitor` sockets
/// from an exited monitor MUST be removed before starting a new one, otherwise
/// `bind()` fails with `EADDRINUSE` after init was already seized.
fn clean_stale_monitor_files() {
    if monitor_socket_reachable() || !monitor_pids_in_dir(&module_dir(REZYGISK_MODULE)).is_empty() {
        return;
    }
    let socket = Path::new(MONITOR_SOCKET_PATH);
    if fs::symlink_metadata(socket).is_ok_and(|meta| meta.file_type().is_socket()) {
        let _ = fs::remove_file(socket);
    }
    // Old monitor is gone: drop its last status snapshot so `is_fully_active()`
    // never reads pre-restart `monitor.state`/`zygote` values from disk.
    let state_file = Path::new(REZYGISK_STATE_JSON);
    if state_file.is_file() {
        let _ = fs::remove_file(state_file);
    }
}

fn run_module_entry_script(dir: &Path, script_name: &str) -> Result<bool> {
    let script = dir.join(script_name);
    if !script.is_file() {
        return Ok(false);
    }
    let busybox = PathBuf::from(crate::assets::busybox_path());
    let mut cmd = if utils::usable_binary(&busybox) {
        let mut c = Command::new(busybox);
        c.arg("sh");
        c
    } else {
        Command::new("/system/bin/sh")
    };
    cmd.arg(&script)
        .current_dir(dir)
        .env_remove("ZYGISK_ENABLED")
        .envs(module::get_common_script_envs(Some(REZYGISK_MODULE)))
        .env(
            "PATH",
            format!("/system/bin:/system/xbin:{}", crate::assets::binary_dir()),
        )
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    let sigchld = module::SigchldBlock::block().context("block SIGCHLD")?;
    let original_sigmask = sigchld.previous_mask();
    unsafe {
        cmd.pre_exec(move || {
            if libc::sigprocmask(
                libc::SIG_SETMASK,
                &raw const original_sigmask,
                std::ptr::null_mut(),
            ) != 0
            {
                return Err(io::Error::last_os_error());
            }
            utils::detach_process_group(true);
            utils::switch_cgroups();
            Ok(())
        });
    }
    let status = cmd
        .status()
        .with_context(|| format!("spawn {}", script.display()))?;
    drop(sigchld);
    Ok(status.success())
}

fn run_module_post_fs_data(dir: &Path) -> bool {
    match run_module_entry_script(dir, "post-fs-data.sh") {
        Ok(true) => true,
        Ok(false) => {
            warn!("KMI Zygisk: module post-fs-data.sh returned failure");
            false
        }
        Err(error) => {
            warn!("KMI Zygisk: module post-fs-data.sh failed: {error:#}");
            false
        }
    }
}

/// SukiSU Nova's `start_provider()` script replay, adapted to ReZygisk: replay
/// `post-fs-data.sh` to start the monitor, then `service.sh` (which is a no-op for
/// upstream ReZygisk but keeps other standard modules consistent).
fn replay_module_scripts(dir: &Path) -> bool {
    reset_rezygisk_module_prop(dir);
    let pfd_ok = run_module_post_fs_data(dir);
    let svc_ok = match run_module_entry_script(dir, "service.sh") {
        Ok(ok) => ok,
        Err(error) => {
            warn!("KMI Zygisk: replay service.sh failed: {error:#}");
            false
        }
    };
    pfd_ok || svc_ok
}

fn find_zygote_pid(tracer_name: &str) -> Option<i32> {
    let target = if tracer_name.ends_with("64") {
        "zygote64"
    } else {
        "zygote"
    };
    let entries = fs::read_dir("/proc").ok()?;
    for entry in entries.flatten() {
        let Some(pid) = entry
            .file_name()
            .to_str()
            .and_then(|s| s.parse::<i32>().ok())
        else {
            continue;
        };
        let args = cmdline_args(pid);
        let Some(argv0) = args.first() else {
            continue;
        };
        let base = argv0.rsplit('/').next().unwrap_or("");
        if base == target {
            return Some(pid);
        }
    }
    None
}

/// Process start time (field 22 `starttime` of `/proc/<pid>/stat`, in clock ticks
/// since boot). Used to verify zygote was actually (re)started after a handover
/// instead of trusting a sticky `zygote_injected` flag on the monitor.
fn process_start_ticks(pid: i32) -> Option<u64> {
    let stat = fs::read_to_string(format!("/proc/{pid}/stat")).ok()?;
    // comm is wrapped in parentheses and may contain spaces; split after ')'.
    let after = stat.rsplit_once(") ")?.1;
    // Fields after comm start at field 3 (state), so starttime (field 22) is index 19.
    after.split_whitespace().nth(19)?.parse().ok()
}

fn has_secondary_zygote() -> bool {
    prop_set("init.svc.zygote_secondary")
        || utils::getprop("ro.zygote").is_some_and(|v| v.trim() == "zygote64_32")
}

fn restart_zygote_cleanly(has_secondary: bool) {
    if has_secondary {
        set_android_prop("ctl.stop", "zygote_secondary");
    }
    set_android_prop("ctl.stop", "zygote");
    std::thread::sleep(Duration::from_secs(2));
    set_android_prop("ctl.start", "zygote");
    if has_secondary {
        set_android_prop("ctl.start", "zygote_secondary");
    }
}

/// Monitor active + daemon active + zygote injected (SukiSU Nova's three-part
/// `is_fully_active()` predicate), checked against ReZygisk's real runtime files,
/// plus live process corroboration so stale text files alone never pass.
fn is_runtime_fully_active(dir: &Path, tracer_name: &str) -> bool {
    let monitor_alive = !monitor_pids_in_dir(dir).is_empty() && monitor_socket_reachable();
    let init_traced = init_traced_by_module(dir);
    let daemon_alive = !daemon_pids_in_dir(dir).is_empty();
    let zygote_running = find_zygote_pid(tracer_name).is_some();
    daemon_alive
        && zygote_running
        && is_fully_active(
            &read_runtime_prop(dir),
            &read_state_json(),
            tracer_name,
            monitor_alive,
            init_traced,
        )
}

fn runtime_foreign_blocker() -> Option<&'static str> {
    if utils::is_mount_state() {
        return Some("mount-state");
    }
    if !crate::ksucalls::probe_own_driver() {
        return Some("kernel-driver-not-ready");
    }
    if utils::is_safe_mode() {
        return Some("safe-mode");
    }
    if utils::foreign_magisk_owns_modules() {
        return Some("foreign-magisk");
    }
    if module::module_startup_blocked() {
        return Some("module-startup-blocked");
    }
    None
}

fn ensure_monitor_running(dir: &Path, tracer_name: &str) -> bool {
    let monitor_ok = monitor_health_state(
        &read_runtime_prop(dir),
        &read_state_json(),
        !monitor_pids_in_dir(dir).is_empty(),
        monitor_socket_reachable(),
        init_traced_by_module(dir),
    );
    let init_tracer = init_tracer_pid();
    let foreign_init_owner = init_tracer != 0 && !init_traced_by_module(dir);

    if !monitor_ok || foreign_init_owner {
        info!(
            "KMI Zygisk: monitor not healthy, restarting cleanly (foreign_init_owner={foreign_init_owner})"
        );
        stop_module_monitors(dir);
        stop_daemons_in_dir(dir);
        if init_tracer_pid() != 0 {
            warn!(
                "KMI Zygisk: init is traced by a non-module tracer {:?}; refusing to steal init",
                init_tracer_exe()
            );
            return false;
        }
        clean_stale_monitor_files();
        reset_rezygisk_module_prop(dir);
        if !run_module_post_fs_data(dir) {
            warn!("KMI Zygisk: post-fs-data.sh returned failure during monitor start");
        }
        let started = wait_until_secs(
            || {
                monitor_socket_reachable()
                    && init_traced_by_module(dir)
                    && !monitor_pids_in_dir(dir).is_empty()
            },
            SWITCH_WAIT_SECS,
        );
        if !started {
            warn!(
                "KMI Zygisk: monitor did not attach to init within {SWITCH_WAIT_SECS}s (socket_reachable={}, init_tracer={})",
                monitor_socket_reachable(),
                init_tracer_pid()
            );
            return false;
        }
    }

    // Also covers: monitor alive but previously `ctl stop`-ed (re-SEIZEs init),
    // and freshly started monitor (START with TRACING calls `update_status(NULL)`
    // to immediately write a fresh `module.prop` and `state.json`).
    if monitor_socket_reachable() {
        let _ = run_tracer_ctl(dir, tracer_name, "start");
    }
    // Upstream only writes state.json once zygiskd connects (after zygote is
    // injected), so monitor readiness here checks live process + socket connect
    // + init ptrace + `Monitor: ✅` in module.prop rather than state.json.
    wait_until_secs(
        || {
            monitor_health_state(
                &read_runtime_prop(dir),
                &read_state_json(),
                !monitor_pids_in_dir(dir).is_empty(),
                monitor_socket_reachable(),
                init_traced_by_module(dir),
            )
        },
        6,
    )
}

/// Called right before running the `post-fs-data` stage during late-load so the
/// module's own `post-fs-data.sh` starts the only monitor on the device.
pub fn prepare_rezygisk_monitor_for_late_load() {
    if runtime_foreign_blocker().is_some() {
        return;
    }
    let dir = module_dir(REZYGISK_MODULE);
    if !is_enabled(&dir) || tracer_binary_name().is_none() {
        return;
    }
    stop_module_monitors(&dir);
    stop_daemons_in_dir(&dir);
    if init_tracer_pid() == 0 {
        clean_stale_monitor_files();
    }
}

fn set_android_prop(prop: &str, value: &str) {
    let _ = Command::new("/system/bin/setprop")
        .args([prop, value])
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status();
}

fn prop_set(prop: &str) -> bool {
    utils::getprop(prop).is_some_and(|v| !v.trim().is_empty())
}

// libkeystore-attestation-application-id.so 用进程内静态 guard 单例缓存
// sec_key_att_app_id_provider 的 Binder 代理。重启 zygote/system_server 后，boot
// 早期启动的旧 keystore2 仍持有指向旧 system_server 的失效句柄（或首次解析时新服务
// 尚未注册），证明扩展 attestationApplicationId 会退化为 UnknownPackage、签名摘要
// 为空，触发 Maple 等检测的 TEE spoofing / app identity mismatch。待新 system_server
// 注册该服务后优雅重启 keystore2，让它重新绑定正确的服务实例。
fn refresh_keystore_app_id_provider() {
    let ready_deadline = Instant::now() + Duration::from_secs(20);
    let mut service_ready = false;
    while Instant::now() < ready_deadline {
        if utils::getprop("sys.boot_completed").as_deref() == Some("1")
            && let Ok(out) = Command::new("/system/bin/service")
                .args(["check", "sec_key_att_app_id_provider"])
                .stdin(Stdio::null())
                .stderr(Stdio::null())
                .output()
        {
            let text = String::from_utf8_lossy(&out.stdout);
            // `service check` exits 0 even when the output says `not found`;
            // accept only an explicit `Service ...: found` line.
            if text.contains("Service sec_key_att_app_id_provider: found")
                && !text.contains("not found")
            {
                service_ready = true;
                break;
            }
        }
        std::thread::sleep(Duration::from_millis(500));
    }
    if !service_ready {
        warn!("KMI Zygisk: sec_key_att_app_id_provider not ready; skip keystore2 refresh");
        return;
    }

    set_android_prop("ctl.restart", "keystore2");
    let svc_deadline = Instant::now() + Duration::from_secs(5);
    while Instant::now() < svc_deadline {
        if utils::getprop("init.svc.keystore2").as_deref() == Some("running") {
            info!("KMI Zygisk: refreshed keystore2 app-id provider binding");
            return;
        }
        std::thread::sleep(Duration::from_millis(250));
    }
    warn!("KMI Zygisk: keystore2 restart did not report running within timeout");
}

/// Restart zygote cleanly (never SIGKILL) and wait until the new zygote process is
/// running AND `is_runtime_fully_active()` confirms monitor + daemon + injection.
/// Never relies on ReZygisk's `trace <pid>` (which SIGKILLs zygote on failure and
/// does not replay injection into already-forked app processes).
fn activate_via_zygote_restart(dir: &Path, tracer_name: &str) -> bool {
    let has_secondary = has_secondary_zygote();
    let old_start_ticks = find_zygote_pid(tracer_name).and_then(process_start_ticks);
    info!("KMI Zygisk: restarting zygote cleanly for module injection");
    restart_zygote_cleanly(has_secondary);

    let start = Instant::now();
    let deadline = start + Duration::from_secs(45);
    while Instant::now() < deadline {
        let new_zygote_running = find_zygote_pid(tracer_name)
            .and_then(process_start_ticks)
            .is_some_and(|ticks| Some(ticks) != old_start_ticks);
        if new_zygote_running && is_runtime_fully_active(dir, tracer_name) {
            info!(
                "KMI Zygisk: ReZygisk fully active ({})",
                module_prop_value(&read_runtime_prop(dir), "description").unwrap_or("")
            );
            refresh_keystore_app_id_provider();
            return true;
        }
        // ReZygisk detaches init when its daemon exits or injection fails. A
        // second zygote restart at this point cannot repair that failure and
        // adds another full Android restart to the boot path.
        if new_zygote_running
            && !monitor_pids_in_dir(dir).is_empty()
            && !init_traced_by_module(dir)
            && daemon_pids_in_dir(dir).is_empty()
        {
            warn!(
                "KMI Zygisk: monitor stopped tracing without a daemon; aborting activation without a second zygote restart"
            );
            break;
        }
        std::thread::sleep(Duration::from_secs(1));
    }
    warn!(
        "KMI Zygisk: ReZygisk activation timed out; description={} state={}",
        module_prop_value(&read_runtime_prop(dir), "description").unwrap_or("missing"),
        read_state_json().replace('\n', " ")
    );
    refresh_keystore_app_id_provider();
    false
}

/// Late-load runs after zygote is already up: upstream `post-fs-data.sh` only
/// starts the monitor, which intercepts *future* forks from init. Restart the
/// zygote service cleanly (never SIGKILL, which makes ReZygisk treat it as a
/// zygote crash and stop injecting) while the monitor traces init.
pub fn ensure_rezygisk_after_late_load() {
    if let Some(reason) = runtime_foreign_blocker() {
        info!("KMI Zygisk: skip late-load activation ({reason})");
        return;
    }
    let _guard = acquire_runtime_lock();
    let _ = reconcile_zygisk_loader(&state_dir());
    let dir = module_dir(REZYGISK_MODULE);
    if !is_enabled(&dir) {
        info!("KMI Zygisk: ReZygisk module disabled; skip late-load activation");
        return;
    }
    let Some(tracer_name) = tracer_binary_name() else {
        warn!("KMI Zygisk: zygisk-ptrace binary missing");
        return;
    };
    if is_runtime_fully_active(&dir, tracer_name) {
        info!("KMI Zygisk: ReZygisk already fully active after stage scripts");
        refresh_keystore_app_id_provider();
        return;
    }
    if !ensure_monitor_running(&dir, tracer_name) {
        warn!("KMI Zygisk: monitor failed to attach to init");
        return;
    }
    let _ = activate_via_zygote_restart(&dir, tracer_name);
}

/// Idempotent runtime safety net (SukiSU Nova's `ensure_armed()`): converge a
/// missing/stuck monitor, zygote or daemon without touching a healthy runtime.
pub fn ensure_zygisk_runtime() -> bool {
    if let Some(reason) = runtime_foreign_blocker() {
        info!("KMI Zygisk: ensure skipped ({reason})");
        return false;
    }
    let _guard = acquire_runtime_lock();
    let _ = reconcile_zygisk_loader(&state_dir());
    let dir = module_dir(REZYGISK_MODULE);
    if !is_enabled(&dir) {
        info!("KMI Zygisk: ReZygisk disabled or yielded; ensure is a no-op");
        return false;
    }
    let Some(tracer_name) = tracer_binary_name() else {
        warn!("KMI Zygisk: zygisk-ptrace binary missing");
        return false;
    };
    if is_runtime_fully_active(&dir, tracer_name) {
        return true;
    }
    if !ensure_monitor_running(&dir, tracer_name) {
        warn!("KMI Zygisk: ensure could not establish a healthy monitor");
        return false;
    }
    // Monitor is healthy but zygote/daemon chain isn't: one clean zygote restart.
    activate_via_zygote_restart(&dir, tracer_name)
}

/// Disable ReZygisk's runtime cleanly (equivalent to `disable` + releasing init).
///
/// # Errors
/// Fails when writing the module's `disable` flag fails.
pub fn disable_zygisk_runtime() -> Result<()> {
    let _guard = acquire_runtime_lock();
    let dir = module_dir(REZYGISK_MODULE);
    if !dir.join("module.prop").is_file() {
        bail!("ReZygisk module is not installed");
    }
    stop_module_monitors(&dir);
    stop_daemons_in_dir(&dir);
    reset_rezygisk_module_prop(&dir);
    File::create(dir.join(defs::DISABLE_FILE_NAME))?;
    Ok(())
}

fn is_provider_module_dir(dir: &Path) -> bool {
    let dir_id = dir
        .file_name()
        .map_or_else(String::new, |s| s.to_string_lossy().into_owned());
    let content = read_runtime_prop(dir);
    let prop_id = module_prop_value(&content, "id").unwrap_or("");
    !is_rezygisk_module_id(&dir_id, prop_id)
        && (is_external_provider_id(&dir_id, prop_id)
            || (dir.join("zygisk").is_dir() && has_loader_binary(dir)))
}

fn external_provider_dirs() -> Vec<PathBuf> {
    let mut out = Vec::new();
    for root in [defs::MODULE_DIR, defs::MODULE_UPDATE_DIR] {
        if let Ok(entries) = fs::read_dir(root) {
            for entry in entries.flatten() {
                let path = entry.path();
                if path.is_dir() && is_provider_module_dir(&path) {
                    out.push(path);
                }
            }
        }
    }
    out.sort();
    out
}

fn lift_yield_markers(dir: &Path) {
    let marker = dir.join(YIELD_MARKER);
    if !missing(&marker).unwrap_or(true) {
        let _ = fs::remove_file(&marker);
        let disable = dir.join(defs::DISABLE_FILE_NAME);
        if !missing(&disable).unwrap_or(true) {
            let _ = fs::remove_file(&disable);
        }
    }
}

/// Stop an external provider's processes cleanly (its own `ctl stop` first when
/// it ships a ReZygisk-compatible tracer, then SIGTERM by `/proc/<pid>/exe`).
fn stop_external_provider(dir: &Path) {
    for tracer in ["zygisk-ptrace64", "zygisk-ptrace32"] {
        let path = dir.join("bin").join(tracer);
        if path.is_file() {
            let _ = Command::new(&path)
                .args(["ctl", "stop"])
                .current_dir(dir)
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .status();
            break;
        }
    }
    let _ = wait_until_secs(|| init_tracer_pid() == 0, 3);
    for signal in [libc::SIGTERM, libc::SIGKILL] {
        let victims = pids_under_dir(dir);
        if victims.is_empty() {
            break;
        }
        signal_all(&victims, signal);
        let _ = wait_until_secs(|| !victims.iter().any(|pid| process_alive(*pid)), 3);
    }
    reap_children();
}

/// SukiSU Nova's `switch_to_provider()` / `switch_to_builtin()` adapted to
/// standard modules in `/data/adb/modules`. Failures roll back to the previously
/// serving implementation.
///
/// # Errors
/// Returns an error when the target provider is missing/invalid and could not
/// take over, or when ReZygisk could not be activated (after rolling back).
pub fn switch_zygisk_to(target: &str) -> Result<()> {
    let _guard = acquire_runtime_lock();
    if target == REZYGISK_MODULE || target == "builtin" {
        return switch_to_rezygisk();
    }
    let target_dir = find_module_dir_by_id(target)
        .with_context(|| format!("Zygisk provider {target} is not installed"))?;
    // If this provider was previously yielded by our own switch mechanism, lift
    // that yield so `switch` works in both directions.
    lift_yield_markers(&target_dir);
    if !is_enabled(&target_dir) {
        bail!("{target} is disabled or marked for removal");
    }
    if !has_start_script(&target_dir) {
        bail!("{target} has no Zygisk start script");
    }

    let dir = module_dir(REZYGISK_MODULE);
    let dir_id = target_dir
        .file_name()
        .unwrap_or_default()
        .to_string_lossy()
        .into_owned();
    let was_our_enabled = is_enabled(&dir);
    let running_others: Vec<PathBuf> = external_provider_dirs()
        .into_iter()
        .filter(|path| path != &target_dir && is_enabled(path) && !pids_under_dir(path).is_empty())
        .collect();

    // Park other external providers so two loaders never ptrace init at once.
    for other in external_provider_dirs() {
        if other != target_dir && is_enabled(&other) {
            stop_external_provider(&other);
            let _ = mark_yield(&other);
        }
    }

    apply_yield(&dir, YieldAction::YieldToExternalLoader)?;

    if start_external_provider(&target_dir) {
        info!("KMI Zygisk: switched from ReZygisk to {dir_id}");
        return Ok(());
    }

    warn!("KMI Zygisk: {dir_id} did not start a process; rolling back to ReZygisk");
    stop_external_provider(&target_dir);
    let _ = mark_yield(&target_dir);
    restore_external_providers(&running_others);
    apply_yield(
        &dir,
        YieldAction::ClearYield {
            reenable: was_our_enabled,
        },
    )?;
    if was_our_enabled {
        let _ = converge_after_switch_back(&dir);
    }
    bail!("{dir_id} did not take over Zygisk; previous implementation restored")
}

fn mark_yield(dir: &Path) -> Result<()> {
    File::create(dir.join(defs::DISABLE_FILE_NAME))?;
    File::create(dir.join(YIELD_MARKER))?;
    Ok(())
}

fn switch_to_rezygisk() -> Result<()> {
    if let Some(reason) = runtime_foreign_blocker() {
        bail!("cannot switch to ReZygisk right now ({reason})");
    }
    let dir = module_dir(REZYGISK_MODULE);
    if !dir.join("module.prop").is_file() {
        bail!("ReZygisk module is not installed");
    }
    let others: Vec<PathBuf> = external_provider_dirs()
        .into_iter()
        .filter(|path| is_enabled(path) || !missing(&path.join(YIELD_MARKER)).unwrap_or(true))
        .collect();
    let running_others: Vec<PathBuf> = others
        .iter()
        .filter(|path| !pids_under_dir(path).is_empty())
        .cloned()
        .collect();

    if is_enabled(&dir)
        && let Some(tracer_name) = tracer_binary_name()
        && is_runtime_fully_active(&dir, tracer_name)
        && running_others.is_empty()
    {
        info!("KMI Zygisk: ReZygisk already fully active; nothing to switch");
        return Ok(());
    }

    let tracer_name = tracer_binary_name().context("ReZygisk zygisk-ptrace binary missing")?;
    for other in &others {
        if !pids_under_dir(other).is_empty() {
            stop_external_provider(other);
        }
        mark_yield(other)?;
    }

    stop_module_monitors(&dir);
    stop_daemons_in_dir(&dir);
    apply_yield(&dir, YieldAction::ClearYield { reenable: true })?;
    let disable = dir.join(defs::DISABLE_FILE_NAME);
    if !missing(&disable)? {
        fs::remove_file(&disable)?;
    }

    if init_tracer_pid() != 0 && !init_traced_by_module(&dir) {
        warn!(
            "KMI Zygisk: another process holds ptrace on init ({:?}); cannot attach cleanly",
            init_tracer_exe()
        );
        restore_external_providers(&running_others);
        bail!("another Zygisk monitor still holds ptrace on init; previous providers restored");
    }

    if !replay_module_scripts(&dir) || !ensure_monitor_running(&dir, tracer_name) {
        restore_external_providers(&running_others);
        bail!("ReZygisk monitor failed to start after switch");
    }
    let has_secondary = has_secondary_zygote();
    restart_zygote_cleanly(has_secondary);
    if !wait_until_secs(|| is_runtime_fully_active(&dir, tracer_name), 40) {
        warn!("KMI Zygisk: ReZygisk did not inject zygote after switch; rolling back");
        stop_module_monitors(&dir);
        stop_daemons_in_dir(&dir);
        restore_external_providers(&running_others);
        bail!("ReZygisk did not inject zygote after switch; previous providers restored");
    }
    refresh_keystore_app_id_provider();
    Ok(())
}

fn converge_after_switch_back(dir: &Path) -> bool {
    let Some(tracer_name) = tracer_binary_name() else {
        return false;
    };
    if is_runtime_fully_active(dir, tracer_name) {
        return true;
    }
    if !ensure_monitor_running(dir, tracer_name) {
        return false;
    }
    activate_via_zygote_restart(dir, tracer_name)
}

fn restore_external_providers(dirs: &[PathBuf]) {
    for dir in dirs {
        lift_yield_markers(dir);
        replay_external_provider(dir);
    }
}

fn find_module_dir_by_id(id: &str) -> Option<PathBuf> {
    for root in [defs::MODULE_DIR, defs::MODULE_UPDATE_DIR] {
        let direct = Path::new(root).join(id);
        if direct.join("module.prop").is_file() {
            return Some(direct);
        }
        if let Ok(entries) = fs::read_dir(root) {
            for entry in entries.flatten() {
                let path = entry.path();
                if path.is_dir()
                    && let Ok(content) = fs::read_to_string(path.join("module.prop"))
                    && module_prop_value(&content, "id") == Some(id)
                {
                    return Some(path);
                }
            }
        }
    }
    None
}

const PROVIDER_START_SCRIPTS: [&str; 3] = ["zygisk-init.sh", "post-fs-data.sh", "service.sh"];

fn has_start_script(dir: &Path) -> bool {
    PROVIDER_START_SCRIPTS
        .iter()
        .any(|name| dir.join(name).is_file())
}

/// SukiSU Nova's `start_provider()` + `replay_service()` with process check.
fn start_external_provider(dir: &Path) -> bool {
    let entry = PROVIDER_START_SCRIPTS[..2]
        .iter()
        .map(|name| dir.join(name))
        .find(|path| path.is_file());
    if let Some(script) = entry {
        let _ = run_external_script(dir, &script);
        if wait_until_secs(|| !pids_under_dir(dir).is_empty(), SWITCH_WAIT_SECS) {
            return true;
        }
    }
    // Some providers start their daemon from `service.sh` rather than the entry
    // script; also try when no entry script existed at all.
    if replay_external_service(dir) {
        return wait_until_secs(|| !pids_under_dir(dir).is_empty(), SWITCH_WAIT_SECS);
    }
    false
}

fn replay_external_service(dir: &Path) -> bool {
    let service = dir.join("service.sh");
    if !service.is_file() {
        return false;
    }
    run_external_script(dir, &service).is_ok()
}

fn replay_external_provider(dir: &Path) {
    let mut started = false;
    for name in PROVIDER_START_SCRIPTS {
        let script = dir.join(name);
        if script.is_file() {
            let _ = run_external_script(dir, &script);
            if name == "service.sh" {
                started = true;
            } else if wait_until_secs(|| !pids_under_dir(dir).is_empty(), SWITCH_WAIT_SECS) {
                started = true;
                break;
            }
        }
    }
    if !started {
        replay_external_service(dir);
    }
}

fn run_external_script(dir: &Path, script: &Path) -> Result<()> {
    info!("KMI Zygisk: exec provider script {}", script.display());
    module::exec_script_with(script, module::ScriptWait::NoWait, |cmd| {
        cmd.env_remove("ZYGISK_ENABLED").current_dir(dir).env(
            "PATH",
            format!("/system/bin:/system/xbin:{}", crate::assets::binary_dir()),
        );
    })
}

/// JSON status inspired by SukiSU Nova's `zygisk status`, backed by ReZygisk's real
/// runtime state (monitor process + socket connect + init ptrace + `state.json`
/// daemon/zygote flags + `module.prop` description).
pub fn zygisk_status_json() -> serde_json::Value {
    let dir = module_dir(REZYGISK_MODULE);
    let installed = dir.join("module.prop").is_file();
    let enabled = is_enabled(&dir);
    let tracer_name = tracer_binary_name().unwrap_or("zygisk-ptrace64");
    let state = read_state_json();
    let prop = read_runtime_prop(&dir);
    let monitor_procs = monitor_pids_in_dir(&dir);
    let daemon_procs = daemon_pids_in_dir(&dir);
    let monitor_socket_ok = monitor_socket_reachable();
    let init_traced_ours = init_traced_by_module(&dir);
    let monitor_active = monitor_health_state(
        &prop,
        &state,
        !monitor_procs.is_empty(),
        monitor_socket_ok,
        init_traced_ours,
    );
    let abi = current_tracer_abi(tracer_name);
    let daemon_active = !daemon_procs.is_empty() && daemon_state_running(&state, abi);
    let zygote_injected = zygote_state_injected(&state, abi);
    let fully_active = enabled && daemon_active && is_runtime_fully_active(&dir, tracer_name);
    let external_loader = has_other_loader().unwrap_or(false);

    serde_json::json!({
        "installed": installed,
        "enabled": enabled,
        "yielded": dir.join(YIELD_MARKER).is_file(),
        "externalLoader": external_loader,
        "mode": "standard-module",
        "moduleDir": dir,
        "monitor": {
            "running": !monitor_procs.is_empty(),
            "pids": monitor_procs,
            "socketReachable": monitor_socket_ok,
            "tracesInit": init_traced_ours,
            "initTracerPid": init_tracer_pid(),
            "initTracerExe": init_tracer_exe().map(|(_, p)| p.to_string_lossy().into_owned()),
            "state": if monitor_active { "tracing" } else { "stopped" },
            "active": monitor_active,
        },
        "daemon": {
            "running": !daemon_procs.is_empty(),
            "pids": daemon_procs,
            "abi": abi,
            "active": daemon_active,
        },
        "zygote": {
            "abi": abi,
            "injected": zygote_injected,
            "pid": find_zygote_pid(tracer_name),
        },
        "modules": reported_module_ids(&state),
        "version": module_prop_value(&prop, "version").unwrap_or(""),
        "versionCode": module_prop_value(&prop, "versionCode").unwrap_or(""),
        "description": module_prop_value(&prop, "description").unwrap_or(""),
        "fullyActive": fully_active,
    })
}

/// Print runtime status JSON for ReZygisk.
///
/// # Errors
/// Fails only if JSON serialization fails.
pub fn print_zygisk_status() -> Result<()> {
    let value = zygisk_status_json();
    println!("{}", serde_json::to_string_pretty(&value)?);
    Ok(())
}

/// Print JSON list of installed Zygisk provider modules (directory and `id=`).
///
/// # Errors
/// Fails only if JSON serialization fails.
pub fn print_zygisk_providers() -> Result<()> {
    let mut providers = Vec::new();
    let mut paths: Vec<PathBuf> = external_provider_dirs();
    paths.push(module_dir(REZYGISK_MODULE));
    paths.sort();
    paths.dedup();
    for path in paths {
        if !path.join("module.prop").is_file() {
            continue;
        }
        let dir_id = path
            .file_name()
            .map_or_else(String::new, |s| s.to_string_lossy().into_owned());
        let content = read_runtime_prop(&path);
        let prop_id = module_prop_value(&content, "id").unwrap_or("").to_owned();
        let effective_id = if prop_id.is_empty() {
            dir_id.clone()
        } else {
            prop_id
        };
        providers.push(serde_json::json!({
            "dirId": dir_id,
            "id": effective_id,
            "name": module_prop_value(&content, "name").unwrap_or(""),
            "version": module_prop_value(&content, "version").unwrap_or(""),
            "enabled": is_enabled(&path),
            "running": !pids_under_dir(&path).is_empty(),
        }));
    }
    println!(
        "{}",
        serde_json::to_string_pretty(&serde_json::Value::Array(providers))?
    );
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rezygisk_sepolicy_normalization_is_idempotent_and_magisk_free() {
        let input = "# comment\nallow zygote ksu dir search\nallow zygote magisk lnk_file read\nallow zygote ksu dir search\n";
        let once = normalize_rezygisk_sepolicy_text(input);
        let twice = normalize_rezygisk_sepolicy_text(&once);
        assert_eq!(once, twice);
        assert!(once.contains("allow zygote xecpro dir search"));
        assert!(
            !once
                .lines()
                .any(|l| l.split_whitespace().any(|t| t == "ksu" || t == "magisk"))
        );
        assert!(!once.contains("allow domain"));
        assert!(!once.contains("allow appdomain"));
        assert!(!once.contains(EXTRA_SEPOLICY_BEGIN));
        assert!(!once.contains("sock_file { read write open getattr connectto }"));
        assert!(!once.contains("zygote self"));
        assert!(once.contains("allow zygote adb_data_file dir search"));
        assert!(sepolicy::check_rule(&once).is_ok());
    }

    #[test]
    fn monitor_and_status_parsers_match_runtime_formats() {
        use crate::kmi_module_plan::{monitor_state_is_zero, rezygisk_prop_ok};
        assert!(monitor_state_is_zero("{\"monitor\":{\"state\":\"0\"}}"));
        assert!(monitor_state_is_zero("{\"monitor\": {\"state\": 0}}"));
        assert!(!monitor_state_is_zero("{\"monitor\":{\"state\":\"1\"}}"));
        assert!(rezygisk_prop_ok(
            "description=[Monitor: ✅, ReZygisk 64-bit: ✅] Standalone",
            "zygisk-ptrace64"
        ));
        assert!(!rezygisk_prop_ok(
            "description=[Monitor: ❌, ReZygisk 64-bit: ❌] Standalone",
            "zygisk-ptrace64"
        ));
    }
}
