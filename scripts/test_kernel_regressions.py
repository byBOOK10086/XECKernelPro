#!/usr/bin/env python3
"""Run host regressions against selected C functions extracted from the kernel.

Kernel services are mocked; these tests check authorization and conversion
semantics, not device latency, LSM integration, or real SELinux policy loading.
"""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]


def function(path: str, name: str) -> str:
    source = (ROOT / path).read_text(encoding="utf-8")
    # A prototype cannot match: declarations end in ';' before the opening '{'.
    pattern = rf"^[\w \t*]+\b{re.escape(name)}\s*\([^;{{]*\)\s*\{{"
    match = re.search(pattern, source, re.MULTILINE)
    if not match:
        raise ValueError(f"Cannot find definition of {name} in {path}")
    start = source.index("{", match.start())
    # Ignore braces in comments and string/character literals.
    tokens = re.compile(r'/\*.*?\*/|//[^\n]*|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|[{}]', re.S)
    depth = 0
    for token in tokens.finditer(source, start):
        if token.group() == "{":
            depth += 1
        elif token.group() == "}":
            depth -= 1
            if depth == 0:
                line = source.count("\n", 0, match.start()) + 1
                return f'#line {line} "{path}"\n' + source[match.start():token.end()] + "\n"
    raise ValueError(f"Unclosed definition of {name}")


CASES = {
    "selinux_audit": [
        ("kernel/selinux/sepolicy.c", "ksu_exists"),
        ("kernel/selinux/sepolicy.c", "ksu_dontaudit"),
        ("kernel/selinux/sepolicy.c", "ksu_set_original_types"),
        ("kernel/selinux/sepolicy.c", "ksu_type_is_original"),
        ("kernel/selinux/rules.c", "apply_app_audit_rules"),
    ],
    "selinux_context": [
        ("kernel/selinux/sepolicy.c", "ksu_set_original_types"),
        ("kernel/selinux/sepolicy.c", "ksu_advance_original_types"),
        ("kernel/selinux/sepolicy.c", "ksu_type_is_original"),
        ("kernel/feature/selinux_hide.c", "string_to_context_struct"),
        ("kernel/feature/selinux_hide.c", "security_context_to_sid_with_policy"),
        ("kernel/feature/selinux_hide.c", "backup_string_to_context_struct"),
        ("kernel/feature/selinux_hide.c", "security_context_to_sid_live"),
    ],
    "selinux_view": [
        ("kernel/feature/selinux_hide.c", "ksu_hidden_type"),
        ("kernel/feature/selinux_hide.c", "ksu_context_has_hidden_type"),
        ("kernel/feature/selinux_hide.c", "ksu_buffer_has_hidden_context"),
    ],
    "selinux_write_op": [
        ("kernel/feature/selinux_hide.c", "hide_patch_write_op"),
        ("kernel/feature/selinux_hide.c", "hide_restore_write_op"),
    ],
    "selinux_stock_oracle": [
        ("kernel/feature/selinux_hide.c", "ksu_stock_parse_context"),
        ("kernel/feature/selinux_hide.c", "ksu_stock_map_class"),
        ("kernel/feature/selinux_hide.c", "ksu_scrub_tracer_pid"),
    ],
    "avc_spoof": [
        ("kernel/feature/avc_spoof.c", "avc_sid_is_ours"),
        ("kernel/feature/avc_spoof.c", "avc_spoof_sid"),
    ],
    "legacy_supercalls": [
        ("kernel/supercall/supercall.c", "reboot_handler_pre"),
        ("kernel/hook/prctl_compat.c", "ksu_hook_prctl"),
        ("kernel/supercall/dispatch.c", "ksu_handle_sys_reboot"),
    ],
    "apatch_auth": [
        ("kernel/apatch/auth.c", "sc_key_equal"),
        ("kernel/apatch/auth.c", "sc_auth_set_key"),
        ("kernel/apatch/auth.c", "sc_cred_of"),
    ],
    "susfs_supercalls": [
        ("third_party/susfs4ksu-lkm/kernel/susfs_supercall.c", "reboot_wrapper"),
        ("third_party/susfs4ksu-lkm/kernel/susfs_supercall.c", "reboot_pre"),
    ],
    "manager_rescan": [
        ("kernel/manager/pkg_observer.c", "ksu_maybe_rescan_manager"),
    ],
    "exec_policy": [
        ("kernel/policy/exec_policy.c", "cmd_char_is_forbidden"),
        ("kernel/policy/exec_policy.c", "copy_arg_exact"),
        ("kernel/policy/exec_policy.c", "scan_command_arg"),
        ("kernel/policy/exec_policy.c", "exec_policy_flag_is_safe"),
        ("kernel/policy/exec_policy.c", "token_matches"),
        ("kernel/policy/exec_policy.c", "lookup_entry"),
        ("kernel/policy/exec_policy.c", "ksu_exec_policy_is_restricted"),
        ("kernel/policy/exec_policy.c", "ksu_exec_policy_allows_argv"),
    ],
    "sucompat_failure": [
        ("kernel/feature/sucompat.c", "ksu_su_escape_begin"),
        ("kernel/feature/sucompat.c", "ksu_su_escape_end"),
        ("kernel/feature/sucompat.c", "ksu_sucompat_should_kill_on_failed_exec"),
        ("kernel/feature/sucompat.c", "ksu_su_escape_work_fn"),
        ("kernel/feature/sucompat.c", "ksu_su_escape_track"),
        ("kernel/feature/sucompat.c", "ksu_su_escape_untrack"),
        ("kernel/feature/sucompat.c", "ksu_sucompat_post_exec_action"),
        ("kernel/feature/sucompat.c", "ksu_handle_post_execveat_sucompat"),
    ],
}

EXEC_POLICY_CONSTANTS = {
    "EXEC_POLICY_CMD_MAX": ("kernel/policy/exec_policy.c", 4096),
    "EXEC_POLICY_MAX_ARGV": ("kernel/policy/exec_policy.c", 32),
    "KSU_EXEC_POLICY_MAX": ("uapi/supercall.h", 8),
    "KSU_EXEC_POLICY_PATH": ("uapi/supercall.h", 96),
}


def assert_exec_policy_constants() -> None:
    """The host fixture duplicates the policy constants; keep them in sync."""
    for name, (path, value) in EXEC_POLICY_CONSTANTS.items():
        source = (ROOT / path).read_text(encoding="utf-8")
        pattern = rf"#define\s+{name}\s+{value}\b"
        assert re.search(pattern, source), f"{name} drifted from {value} in {path}"
    source = (ROOT / "kernel/policy/exec_policy.c").read_text(encoding="utf-8")
    shell = re.search(r'#define\s+EXEC_POLICY_DEFAULT_SHELL\s+"([^"]+)"', source)
    assert shell and shell.group(1) == "/system/bin/sh", "EXEC_POLICY_DEFAULT_SHELL drifted"


def assert_rezygisk_sepolicy_rules() -> None:
    source = (ROOT / "userspace/ksud/src/kmi_modules.rs").read_text(encoding="utf-8")
    block = re.search(
        r'const REZYGISK_EXTRA_POLICY: &str = r"(.*?)";\n',
        source,
        re.DOTALL,
    )
    assert block, "ReZygisk supplemental policy block is missing"
    rules = block.group(1)
    assert "allow zygote adb_data_file dir search" in rules
    assert "allow zygote system_file dir search" in rules
    assert "allow zygote system_lib_file dir search" in rules
    assert "allow zygote zygote process { execmem ptrace }" in rules
    assert "zygote self" not in rules
    assert not any(
        "sock_file" in line and "connectto" in line for line in rules.splitlines()
    ), "connectto is a unix socket permission, not a sock_file permission"


def assert_sucompat_failure_wiring() -> None:
    """R-02 wiring: both exec-failure paths must terminate after a root escape.

    The compiled fixture above tests the decision helpers; this check keeps the
    actual kernel call sites wired to them.
    """
    source = (ROOT / "kernel/feature/sucompat.c").read_text(encoding="utf-8")
    lkm = function("kernel/feature/sucompat.c", "ksu_handle_execve_sucompat_common")
    assert "ksu_su_escape_begin(&escape)" in lkm
    assert "ksu_su_escape_end(&escape)" in lkm
    syscall_at = lkm.index("ksu_syscall_table[__NR_execveat](regs);")
    failure = lkm[syscall_at:]
    if_at = failure.index("if (ret < 0)")
    else_at = failure.index("} else {", if_at)
    failure_branch = failure[if_at:else_at]
    assert "ksu_sucompat_should_kill_on_failed_exec(escaped)" in failure_branch
    assert "do_exit(SIGKILL)" in failure_branch

    post = function("kernel/feature/sucompat.c", "ksu_handle_post_execveat_sucompat")
    assert "test_and_clear_thread_flag(TIF_KSU_SU_ESCAPE_PENDING)" in post
    assert "ksu_su_escape_untrack()" in post
    assert "ksu_sucompat_post_exec_action(escape_pending, *retval)" in post
    assert "do_exit(SIGKILL)" in post

    # SUSFS pre-hook: only an actual credential change is tracked, and failure
    # to install the safety net fails closed instead of continuing unguarded.
    tracking_check = "ksu_sucompat_should_kill_on_failed_exec(escaped) && ksu_su_escape_track()"
    assert tracking_check in source


def assert_late_load_selinux_hide_wiring() -> None:
    """R-14: late-load must enable the SELinux hiding surface after rules/SIDs.

    Normal boot enables it from on_post_fs_data(), which late-load never runs;
    the late-load init branch has to call the dedicated helper itself.
    """
    header = (ROOT / "kernel/feature/selinux_hide.h").read_text(encoding="utf-8")
    assert "void ksu_selinux_hide_handle_late_load();" in header
    hide = function("kernel/feature/selinux_hide.c", "ksu_selinux_hide_handle_late_load")
    assert "ksu_selinux_hide_enable()" in hide
    assert "ksu_avc_spoof_init()" in hide
    assert "ksu_selinux_hide_running = true" in hide

    init = (ROOT / "kernel/core/init.c").read_text(encoding="utf-8")
    late_start = init.index("if (xec_late_loaded) {")
    late_end = init.index("} else {", late_start)
    late_branch = init[late_start:late_end]
    order = (
        "apply_kernelsu_rules();",
        "cache_sid();",
        "ksu_selinux_hide_handle_late_load();",
    )
    positions = [late_branch.index(statement) for statement in order]
    assert positions == sorted(positions), "late-load SELinux hide must run after rules/SIDs"
    assert "ksu_avc_spoof_init();" not in late_branch, (
        "late-load must enable avc_spoof through the shared helper, not twice"
    )


def assert_bootstate_early_window_wiring() -> None:
    """R-05: post-fs-data must not spoof locked before the TEE evidence chain is ready."""
    init = (ROOT / "userspace/ksud/src/init_event.rs").read_text(encoding="utf-8")

    def rust_fn(source: str, signature: str) -> str:
        lines = source[source.index(signature):].splitlines()
        for index, line in enumerate(lines[1:], start=1):
            if line == "}":
                return "\n".join(lines[: index + 1])
        raise AssertionError(f"unterminated Rust function: {signature}")

    post = rust_fn(init, "pub fn post_fs_data() -> Result<bool> {")
    assert "crate::bootstate::apply()" not in post
    assert "crate::bootstate::harden_readability()" not in post
    assert "crate::bootstate::apply_bootparam_overlay()" not in post
    assert post.index("if mount_state {") < post.index("crate::bootstate::apply_locked_view()")
    assert post.index("crate::bootstate::apply_locked_view()") < post.index(
        "crate::bootstate::apply_if_ready()"
    )
    services = rust_fn(init, "pub fn on_services() -> Result<()> {")
    assert services.index('run_stage("service", ScriptWait::NoWait)') < services.index(
        "crate::bootstate::spawn_sync_after_boot(45)"
    )
    late = (ROOT / "userspace/ksud/src/late_load.rs").read_text(encoding="utf-8")
    assert "crate::bootstate::apply()" not in late
    assert late.index("crate::bootstate::apply_if_ready()") < late.index(
        "crate::bootstate::spawn_sync_after_boot(45)"
    )
    assert "spawn_sync_after_boot" in init


def assert_exec_policy_and_su_env_hardening() -> None:
    """M-2/L-2: restricted su must not preserve caller env/PATH; boot replay
    must push persisted policies before the UI is opened, and failed pushes
    must not be persisted or shown as applied."""
    kernel = (ROOT / "kernel/policy/exec_policy.c").read_text(encoding="utf-8")
    safe = re.search(r"safe_flags\[\]\s*=\s*\{(.*?)\};", kernel, re.S)
    assert safe, "exec_policy safe_flags array not found"
    assert '"-p"' not in safe.group(1), "-p must not be a safe flag for restricted su"
    assert '"--preserve-environment"' not in safe.group(1), (
        "--preserve-environment must not be a safe flag for restricted su"
    )
    header = (ROOT / "kernel/policy/exec_policy.h").read_text(encoding="utf-8")
    assert "absolute path" in header and "basename" in header, (
        "exec_policy.h must document the absolute-path vs basename matching rule"
    )

    su = (ROOT / "userspace/ksud/src/su.rs").read_text(encoding="utf-8")
    assert "\n        command.env_clear();\n" in su, "su.rs must call command.env_clear()"
    assert "// command = command.env_clear();" not in su, "env_clear must not be commented out"
    assert 'const SAFE_PATH: &str = "/system/bin:/system/xbin:/data/adb/ksu/bin:/data/adb/xudc/bin";' in su
    assert 'command.env("PATH", SAFE_PATH);' in su
    # su -c clears the caller environment, then restores the trusted Android
    # runtime snapshot (BOOTCLASSPATH etc.) so svc/am/cmd keep working.
    shell = su[su.index("fn root_shell") : su.index("fn print_usage") if su.index("fn print_usage") > su.index("fn root_shell") else len(su)]
    assert "command.env_clear();" in shell, "root_shell must clear the caller environment"
    assert "apply_runtime_env(&mut command);" in shell, "root_shell must restore the runtime env snapshot"
    assert "capture_runtime_env" in su and "RUNTIME_ENV_KEYS" in su
    # grant_root execs sh directly for the Manager root shell (libsu starts
    # app_process from it): it must keep the caller's runtime environment.
    grant = su[su.index("pub fn grant_root") : su.index("fn print_usage")]
    assert "command.env_clear();" not in grant, "grant_root must not clear the manager runtime env"
    assert "add_path_to_env(defs::BINARY_DIR)?;" in grant
    init_event = (ROOT / "userspace/ksud/src/init_event.rs").read_text(encoding="utf-8")
    assert "crate::su::capture_runtime_env();" in init_event

    manager = ROOT / "manager/app/src/main/java"
    boot_replay = (manager / "me/weishu/kernelsu/privilege/BootReplay.kt").read_text(encoding="utf-8")
    assert "ExecPolicyStore.pushAll" in boot_replay and "UtsSpoofStore.pushAll" in boot_replay
    assert "goAsync()" in boot_replay, "BootReplay must keep the receiver alive with goAsync()"
    assert "newSingleThreadExecutor" in boot_replay, "BootReplay must run off the receiver main thread"

    boot = (manager / "me/weishu/kernelsu/magica/BootCompletedReceiver.java").read_text(encoding="utf-8")
    assert "BootReplay.replayFromReceiver(this, context)" in boot
    assert boot.index("BootReplay.replayFromReceiver") < boot.index("boolean autoJailbreak"), (
        "USER_UNLOCKED replay must happen before the auto_jailbreak early return"
    )
    receiver = (manager / "com/xecpro/kernel/XecBootReceiver.kt").read_text(encoding="utf-8")
    assert "Intent.ACTION_USER_UNLOCKED" in receiver and "Intent.ACTION_MY_PACKAGE_REPLACED" in receiver
    assert "BootReplay.replayFromReceiver(this, context)" in receiver

    for name in ("ExecPolicyStore.kt", "UtsSpoofStore.kt"):
        source = (manager / "me/weishu/kernelsu/privilege" / name).read_text(encoding="utf-8")
        set_start = source.index("fun set(")
        set_end = source.index("fun get(", set_start)
        body = source[set_start:set_end]
        assert "if (!push(" in body, f"{name}.set must push to the kernel first"
        persist = re.search(r"prefs\(context\)\.edit(?:\s*\{|\()", body)
        assert persist is not None, f"{name}.set must persist through SharedPreferences"
        assert body.index("if (!push(") < persist.start(), (
            f"{name}.set must only persist prefs after the kernel accepted the push"
        )

    screen = (
        manager / "me/weishu/kernelsu/ui/screen/appprofile/AppProfileScreen.kt"
    ).read_text(encoding="utf-8")
    assert "else if (!ExecPolicyStore.set(" in screen, "UI must only apply state on ExecPolicyStore.set success"
    assert "else if (!UtsSpoofStore.set(" in screen, "UI must only apply state on UtsSpoofStore.set success"
    miuix = (
        manager / "me/weishu/kernelsu/ui/screen/appprofile/AppProfileMiuix.kt"
    ).read_text(encoding="utf-8")
    assert "绝对路径" in miuix and "basename" in miuix, "AppProfileMiuix must document the matching rule"

    strings_en = (ROOT / "manager/app/src/main/res/values/strings.xml").read_text(encoding="utf-8")
    strings_zh = (ROOT / "manager/app/src/main/res/values-zh-rCN/strings.xml").read_text(encoding="utf-8")
    assert "absolute path" in strings_en and "basename" in strings_en
    assert "绝对路径" in strings_zh and "basename" in strings_zh


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sanitize", action="store_true", help="Enable ASan and UBSan (Linux CI)")
    args = parser.parse_args()
    cc = os.environ.get("CC") or shutil.which("gcc") or shutil.which("clang")
    if not cc:
        raise SystemExit("A host C compiler (gcc or clang) is required")
    assert_exec_policy_constants()
    assert_sucompat_failure_wiring()
    assert_late_load_selinux_hide_wiring()
    assert_bootstate_early_window_wiring()
    assert_exec_policy_and_su_env_hardening()
    with tempfile.TemporaryDirectory(prefix="xec-kernel-regressions-") as directory:
        out = Path(directory)
        for case, functions in CASES.items():
            fixture = (ROOT / "tests/kernel" / f"{case}_test.c").read_text(encoding="utf-8")
            extracted = "\n".join(function(path, name) for path, name in functions)
            assert fixture.count("/* KERNEL_FUNCTIONS */") == 1
            source = fixture.replace("/* KERNEL_FUNCTIONS */", extracted + f'\n#line 1 "{case}_fixture"\n')
            cfile = out / f"{case}.c"
            cfile.write_text(source, encoding="utf-8", newline="\n")
            variants = [False, True] if case == "legacy_supercalls" else [False]
            for open_abi in variants:
                name = case + ("_open_abi" if open_abi else "")
                executable = out / (name + (".exe" if os.name == "nt" else ""))
                flags = ["-std=gnu11", "-O2", "-Wall", "-Wextra", "-Werror",
                         "-Wno-unused-parameter", "-Wno-sign-compare"]
                if open_abi:
                    flags.append("-DCONFIG_KSU_OPEN_LEGACY_ABI=1")
                if os.name == "nt" and case == "legacy_supercalls":
                    # Windows is LLP64. These entry tests never dereference the
                    # mocked user pointer; ABI/layout checks belong to KMI builds.
                    flags.append("-Wno-int-to-pointer-cast")
                if args.sanitize:
                    flags += ["-fsanitize=address,undefined", "-fno-omit-frame-pointer"]
                if case == "manager_rescan":
                    flags.append("-pthread")
                subprocess.run([cc, *flags, str(cfile), "-o", str(executable)], check=True, timeout=60)
                subprocess.run([str(executable)], check=True, timeout=30)
                print(f"PASS: {name}", flush=True)


if __name__ == "__main__":
    main()
