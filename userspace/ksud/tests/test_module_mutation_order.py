"""Check production module mutation ordering on hosts without Android."""
from pathlib import Path
import re
import unittest


SRC = Path(__file__).resolve().parents[1] / "src"
MODULE = (SRC / "module.rs").read_text(encoding="utf-8")


def body(source, name):
    return re.search(
        rf"(?ms)^(?:pub )?fn {name}\(.*?^\}}",
        source,
    ).group()


class ModuleMutationOrderTests(unittest.TestCase):
    def assert_order(self, source, *steps):
        for step in steps:
            self.assertIn(step, source)
        positions = [source.index(step) for step in steps]
        self.assertEqual(positions, sorted(positions))

    def test_install_recovers_then_checks_metamodule_under_lock(self):
        self.assert_order(
            body(MODULE, "install_module_to_system"),
            "lock_install_mutations()?",
            "recover_install_guards()?",
            "metamodule::check_install_safety()",
            "metamodule::get_metamodule_path()",
            "InstallGuard::begin(",
            "exec_install_script(",
            "install_guard.commit()?",
            "report_preinit_after_install(module_id)",
        )
        self.assertIn("regenerate_preinit()", body(MODULE, "report_preinit_after_install"))

    def test_marker_writes_recover_before_mutation(self):
        for function in ("enable_module", "disable_module", "uninstall_module", "undo_uninstall_module"):
            with self.subTest(function=function):
                self.assert_order(
                    body(MODULE, function), "lock_install_mutations()?",
                    "recover_install_guards()?", "module_path.exists()", "regenerate_preinit()",
                )

    def test_safe_mode_uses_existing_lock(self):
        startup = body((SRC / "init_event.rs").read_text(encoding="utf-8"), "on_post_fs_data")
        self.assert_order(startup, "lock_install_mutations()?", "disable_all_modules()", "recover_install_guards()")
        self.assertNotIn("lock_install_mutations()", body(MODULE, "disable_all_modules"))

    def test_refresh_and_full_removal_marker_updates_are_serialized(self):
        self.assert_order(
            body(MODULE, "refresh_preinit"), "lock_install_mutations()?",
            "recover_install_guards()?", "regenerate_preinit()",
        )
        self.assert_order(
            body((SRC / "utils.rs").read_text(encoding="utf-8"), "uninstall"),
            "lock_install_mutations()?", "recover_install_guards()?",
            "module::uninstall_all_modules()?", "module::prune_modules()?",
        )
