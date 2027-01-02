"""Static regressions for bundled Zygisk standard-module integration."""

import hashlib
import pathlib
import re
import unittest
from zipfile import ZipFile


ROOT = pathlib.Path(__file__).resolve().parents[3]
KSUD_SRC = ROOT / "userspace" / "ksud" / "src"
BUNDLED = ROOT / "userspace" / "ksud" / "bundled-modules"


def function_body(source: str, signature: str) -> str:
    lines = source[source.index(signature) :].splitlines()
    for index, line in enumerate(lines[1:], start=1):
        if line == "}":
            return "\n".join(lines[: index + 1])
    raise AssertionError(f"unterminated function: {signature}")


class ZygiskStandardModuleTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.modules = (KSUD_SRC / "kmi_modules.rs").read_text(encoding="utf-8")
        cls.plan = (KSUD_SRC / "kmi_module_plan.rs").read_text(encoding="utf-8")
        cls.boot = (KSUD_SRC / "init_event.rs").read_text(encoding="utf-8")
        cls.late = (KSUD_SRC / "late_load.rs").read_text(encoding="utf-8")
        cls.cli = (KSUD_SRC / "cli.rs").read_text(encoding="utf-8")

    def test_no_opt_in_gate_and_no_builtin_install(self):
        self.assertNotIn("bundled_zygisk_enabled", self.modules)
        self.assertNotIn("if !bundled_zygisk_enabled", self.modules)
        self.assertIn('"BOOTMODE", "false"', self.modules)
        self.assertNotIn('"BOOTMODE", "true"', self.modules)
        self.assertNotIn("builtin::", self.modules)
        self.assertIn("installer.sh", self.modules)
        self.assertIn("install_module", self.modules)

    def test_installer_runs_official_customize_into_modules(self):
        # installer.sh writes MODPATH=$MODULEROOT/$MODID under modules when BOOTMODE=false
        installer = (KSUD_SRC / "installer.sh").read_text(encoding="utf-8")
        self.assertIn("local MODDIRNAME=modules", installer)
        self.assertIn("$BOOTMODE && MODDIRNAME=modules_update", installer)
        script_fn = function_body(self.modules, "fn build_installer_script(")
        self.assertIn("install_module", script_fn)
        self.assertIn("mount_partitions() { :; }", script_fn)

    def test_legacy_stamps_respected_and_manual_removal_not_reinstalled(self):
        self.assertIn("state.join(id)", self.modules)
        prod_plan = self.plan.split("#[cfg(test)]", 1)[0]
        decision = prod_plan[prod_plan.index("pub const fn decide_provision(") :]
        decision = decision[: decision.index("\n}\n")]
        self.assertIn("facts.stamp.is_present() && !facts.installed.is_present()", decision)
        self.assertIn("InstallDecision::SkipStamped", decision)
        self.assertIn("facts.remove.is_present()", decision)
        self.assertIn("facts.disabled.is_present() && !facts.yield_marker.is_present()", decision)

    def test_no_custom_selinux_bridge_and_adb_dir_private(self):
        self.assertNotIn("REZYGISK_BRIDGE_RULES", self.modules)
        self.assertIn("remove_legacy_bridge_rules", self.modules)
        self.assertIn("strip_legacy_bridge_block", self.plan)
        self.assertIn("ensure_adb_private", self.modules)
        private_fn = function_body(self.modules, "fn ensure_adb_private(")
        self.assertIn("0o700", private_fn)
        self.assertNotIn("0o011", private_fn)
        prod_plan = self.plan.split("#[cfg(test)]", 1)[0]
        self.assertNotIn("appdomain", prod_plan)
        self.assertNotIn("zygisk_file", prod_plan)

    def test_no_unaudited_supplemental_selinux_grants(self):
        policy = re.search(
            r'const REZYGISK_EXTRA_POLICY: &str = "(.*?)";', self.modules, re.S
        )
        self.assertIsNotNone(policy)
        self.assertEqual(policy.group(1), "")
        for broad_grant in (
            "allow domain zygisk_file",
            "allow appdomain system_file",
            "allow appdomain system_lib_file",
            "allow system_server system_file",
            "unix_stream_socket *",
        ):
            self.assertNotIn(broad_grant, self.modules)

    def test_boot_hook_order_before_policy_and_scripts(self):
        post_fs = self.boot[self.boot.index("pub fn post_fs_data() -> Result<bool> {") :]
        provision = post_fs.index("crate::kmi_modules::prepare_first_boot()")
        prune = post_fs.index("prune_modules()")
        policy = post_fs.index("crate::module::load_sepolicy_rule()")
        stage = post_fs.index('crate::module::exec_stage_script("post-fs-data", wait)')
        self.assertLess(provision, prune)
        self.assertLess(prune, policy)
        self.assertLess(policy, stage)

    def test_late_load_runs_full_boot_module_pipeline_and_activates_zygisk(self):
        late = self.late
        prep = late.index("crate::kmi_modules::prepare_first_boot()")
        prune = late.index("prune_modules()")
        pol = late.index("crate::module::load_sepolicy_rule()")
        clean_mon = late.index("crate::kmi_modules::prepare_rezygisk_monitor_for_late_load()")
        pfd = late.index('init_event::run_stage("post-fs-data", wait)')
        prop = late.index("crate::module::load_system_prop()")
        mount = late.index("init_event::mount_modules(defs::MODULE_DIR)")
        pmount = late.index('init_event::run_stage("post-mount", wait)')
        activate = late.index("crate::kmi_modules::ensure_rezygisk_after_late_load()")
        service = late.index('init_event::run_stage("service", ScriptWait::NoWait)')
        boot = late.index('init_event::run_stage("boot-completed", ScriptWait::NoWait)')
        self.assertLess(prune, prep)
        self.assertLess(prep, pol)
        self.assertLess(pol, clean_mon)
        self.assertLess(clean_mon, pfd)
        self.assertLess(pfd, prop)
        self.assertLess(prop, mount)
        self.assertLess(mount, pmount)
        self.assertLess(pmount, activate)
        self.assertLess(activate, service)
        self.assertLess(service, boot)
        self.assertIn("crate::kmi_modules::mark_boot_ready()", late)
        self.assertIn("crate::kmi_modules::on_boot_completed()", late)
        self.assertIn("builtin::install_builtin_modules()", late)

    def test_rezygisk_sepolicy_normalized_without_magisk_type(self):
        self.assertIn("fn normalize_rezygisk_sepolicy_text(", self.modules)
        self.assertIn("fn canonical_policy_line(", self.modules)
        self.assertIn('"xecpro"', self.modules)
        norm = function_body(self.modules, "fn canonical_policy_line(")
        self.assertIn('"magisk"', norm)
        act = function_body(self.modules, "pub fn ensure_rezygisk_after_late_load()")
        self.assertIn("activate_via_zygote_restart(&dir, tracer_name)", act)
        self.assertNotIn("SIGKILL", act)
        self.assertNotIn('"zygiskd64"', act)
        # Activation helper uses clean ctl.stop / ctl.start (never SIGKILL on zygote,
        # never ReZygisk `trace <pid>` which SIGKILLs zygote on injection failure).
        restart = function_body(self.modules, "fn restart_zygote_cleanly(")
        self.assertIn('set_android_prop("ctl.stop", "zygote")', restart)
        self.assertIn('set_android_prop("ctl.start", "zygote")', restart)
        self.assertNotIn("SIGKILL", restart)
        self.assertNotIn("libc::kill", restart)
        act_helper = function_body(self.modules, "fn activate_via_zygote_restart(")
        self.assertIn("restart_zygote_cleanly(has_secondary)", act_helper)
        self.assertIn("refresh_keystore_app_id_provider();", act_helper)
        refresh = function_body(self.modules, "fn refresh_keystore_app_id_provider()")
        self.assertIn('"sec_key_att_app_id_provider"', refresh)
        self.assertIn('set_android_prop("ctl.restart", "keystore2")', refresh)
        self.assertIn('"Service sec_key_att_app_id_provider: found"', refresh)
        self.assertIn('!text.contains("not found")', refresh)
        self.assertNotIn("out.status.success()", refresh)

    def test_activation_fails_fast_without_driver_or_second_zygote_restart(self):
        blocker = function_body(self.modules, "fn runtime_foreign_blocker(")
        self.assertIn("crate::ksucalls::probe_own_driver()", blocker)
        self.assertIn('"kernel-driver-not-ready"', blocker)
        self.assertLess(
            blocker.index("probe_own_driver()"), blocker.index("utils::is_safe_mode()")
        )
        for signature in (
            "pub fn prepare_rezygisk_monitor_for_late_load(",
            "pub fn ensure_rezygisk_after_late_load(",
            "pub fn ensure_zygisk_runtime(",
        ):
            self.assertIn("runtime_foreign_blocker()", function_body(self.modules, signature))

        activation = function_body(self.modules, "fn activate_via_zygote_restart(")
        self.assertEqual(activation.count("restart_zygote_cleanly(has_secondary)"), 1)
        self.assertIn("!init_traced_by_module(dir)", activation)
        self.assertIn("daemon_pids_in_dir(dir).is_empty()", activation)
        self.assertNotIn("retried", activation)
        self.assertNotIn("ensure_monitor_running(dir, tracer_name)", activation)

    def test_nova_mechanisms_adapted_to_standard_module(self):
        # 1. Full active requires monitor + daemon + zygote injection, corroborated
        #    by live processes and /proc/<pid>/exe ownership of init tracer.
        prod_plan = self.plan.split("#[cfg(test)]", 1)[0]
        ext_ids = prod_plan[prod_plan.index("EXTERNAL_PROVIDER_IDS"):prod_plan.index("];")]
        self.assertNotIn('"rezygisk"', ext_ids)
        for pid_name in ("zygisksu", "neozygisk", "nyazygisk", "yukizygisk", "yukisu"):
            self.assertIn(f'"{pid_name}"', ext_ids)
        self.assertIn("pub fn is_external_provider_id(", prod_plan)
        self.assertIn("pub fn is_fully_active(", prod_plan)
        self.assertIn("pub fn is_rezygisk_module_id(", prod_plan)

        # 2. UnixDatagram connect probe (not mere socket file existence).
        probe = function_body(self.modules, "fn monitor_socket_reachable()")
        self.assertIn("UnixDatagram::unbound()", probe)
        self.assertIn(".connect(socket)", probe)
        self.assertIn("is_socket()", probe)

        # 3. Process ownership by /proc/<pid>/exe, never pure comm.
        self.assertIn("fn pids_under_dir(", self.modules)
        self.assertIn("fn process_exe(", self.modules)
        exe_body = function_body(self.modules, "fn process_exe(")
        self.assertIn("/exe", exe_body)
        # Never kill zygisk-ptrace `trace` children (they hold PTRACE_O_EXITKILL on zygote).
        daemons = function_body(self.modules, "fn daemon_pids_in_dir(")
        self.assertIn('"zygiskd64"', daemons)
        self.assertNotIn('"zygisk-ptrace64"', daemons)
        mons = function_body(self.modules, "fn monitor_pids_in_dir(")
        self.assertIn('"monitor"', mons)

        # 4. Graceful init release: `ctl stop` -> wait TracerPid==0 -> `ctl exit`.
        stop = function_body(self.modules, "fn stop_module_monitors(")
        self.assertIn('"stop"', stop)
        self.assertIn('"exit"', stop)
        self.assertLess(stop.index('"stop"'), stop.index('"exit"'))
        self.assertIn("init_tracer_pid() == 0", stop)
        ctl = function_body(self.modules, "fn run_tracer_ctl(")
        self.assertIn('cmd.args(["ctl", sub])', ctl)
        self.assertIn(".current_dir(dir)", ctl)

        # Monitor readiness before zygote injection must NOT block on state.json,
        # which upstream only writes after zygiskd connects post-injection.
        ensure_mon = function_body(self.modules, "fn ensure_monitor_running(")
        self.assertIn("monitor_health_state(", ensure_mon)
        self.assertNotIn("monitor_state_is_zero(&current)", ensure_mon)

        # 5. Restarting monitor resets module.prop from .bak and clears stale socket.
        self.assertIn("reset_rezygisk_module_prop", self.modules)
        self.assertIn("module.prop.bak", self.modules)
        self.assertIn("clean_stale_monitor_files", self.modules)
        self.assertIn("stop_daemons_in_dir(dir);", self.modules)

        # 6. Yield reconciliation preserves markers while external loader is present
        #    and restores both ReZygisk and HMA-OSS when external loader is removed.
        rec = function_body(self.modules, "fn reconcile_zygisk_loader(")
        self.assertNotIn("remove_file(&marker_path)", rec)
        self.assertIn("yield_action(facts, external)", rec)
        yield_fn = function_body(self.modules, "fn apply_yield(")
        self.assertIn("hma_yield_marker", yield_fn)
        self.assertIn("HMA_MODULE", yield_fn)

        # 7. Switching with rollback and standard-module CLI wiring.
        sw = function_body(self.modules, "pub fn switch_zygisk_to(")
        self.assertIn("converge_after_switch_back", sw)
        self.assertIn("restore_external_providers", sw)
        self.assertIn("switch_to_rezygisk", sw)
        self.assertIn("Commands::Zygisk { command }", self.cli)
        self.assertIn("ZygiskCommand::Switch { target }", self.cli)
        self.assertIn("Module::ZygiskEnsure =>", self.cli)
        self.assertIn('args(["module", "zygisk-ensure"])', self.modules)

    def test_pinned_zips_match_and_are_byte_exact(self):
        expected = {
            "rezygisk": (
                506334,
                "7904649b8dcaf2b060c3432df4fee302aeb1258da199d2b425335e82d49510e6",
            ),
            "hma_oss_zygisk": (
                2597526,
                "fad6d3224398f09ad2fbbd52ee5328b9b38fc6ad65d751cb6a8e8acfec1fd770",
            ),
        }
        for module, (size, digest) in expected.items():
            data = (BUNDLED / f"{module}.zip").read_bytes()
            self.assertEqual(len(data), size)
            self.assertEqual(hashlib.sha256(data).hexdigest(), digest)
            self.assertIn(digest, self.modules)
            with ZipFile(BUNDLED / f"{module}.zip") as archive:
                prop = archive.read("module.prop").decode("utf-8")
                ids = [
                    line.split("=", 1)[1].strip()
                    for line in prop.splitlines()
                    if line.startswith("id=")
                ]
                self.assertEqual(ids, [module])
                self.assertIn("customize.sh", archive.namelist())

    def test_version_bumped_past_31495(self):
        props = (ROOT / "version.properties").read_text(encoding="utf-8")
        m = re.search(r"^versionCode=(\d+)$", props, re.M)
        self.assertIsNotNone(m)
        self.assertGreater(int(m.group(1)), 31495)

    def test_busybox_repair_and_zygisk_script_process_isolation(self):
        assets = (KSUD_SRC / "assets.rs").read_text(encoding="utf-8")
        utils = (KSUD_SRC / "utils.rs").read_text(encoding="utf-8")

        self.assertIn("usable_binary(&path) && (shared || ignore_if_exist)", assets)
        self.assertNotIn("ignore_if_exist && path.exists()", assets)
        self.assertIn("usable_binary(&ours)", assets)

        ensure_bin = function_body(utils, "pub fn ensure_binary<")
        self.assertIn("contents.is_empty()", ensure_bin)
        self.assertIn("usable_binary(path)", ensure_bin)
        self.assertIn("staged.persist(path)", ensure_bin)
        self.assertIn("pub fn usable_binary<", utils)

        installer = function_body(self.modules, "fn installer_shell(")
        self.assertIn("utils::usable_binary(&busybox)", installer)

        entry = function_body(self.modules, "fn run_module_entry_script(")
        self.assertIn("utils::usable_binary(&busybox)", entry)
        self.assertIn("module::SigchldBlock::block()", entry)
        self.assertIn("libc::SIG_SETMASK", entry)
        self.assertIn("utils::detach_process_group(true)", entry)
        self.assertIn("utils::switch_cgroups()", entry)


if __name__ == "__main__":
    unittest.main()
