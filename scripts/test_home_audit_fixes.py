"""Regression guards for the 31493 home-screen audit fixes."""

from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "manager/app/src/main/java/me/weishu/kernelsu"


def read(relative: str) -> str:
    return (JAVA / relative).read_text(encoding="utf-8")


class HomeAuditFixTests(unittest.TestCase):
    def test_daemon_probe_preserves_unknown(self):
        state = read("ui/screen/home/HomeUiState.kt")
        view_model = read("ui/viewmodel/HomeViewModel.kt")
        miuix = read("ui/screen/home/HomeMiuix.kt")
        suki = read("ui/screen/home/HomeSuki.kt")
        score_card = read("ui/screen/tools/XecScoreCard.kt")

        for status in ("PRESENT", "MISSING", "UNKNOWN"):
            self.assertIn(status, state)
        self.assertIn("rootDetails == null -> DaemonProbeStatus.UNKNOWN", view_model)
        self.assertIn(
            "daemonProbeStatus == DaemonProbeStatus.MISSING",
            state,
        )
        self.assertIn("showDaemonUnknownWarning", state)
        self.assertIn("home_daemon_unknown", miuix)
        self.assertIn("home_daemon_unknown", suki)
        self.assertIn("onClick = actions.onRefresh", miuix)
        self.assertIn("onClick = actions.onRefresh", suki)
        self.assertIn("DaemonProbeStatus.UNKNOWN -> \"未检测\"", score_card)

    def test_update_setting_gates_background_checks_but_manual_refresh_is_explicit(self):
        source = read("ui/viewmodel/HomeViewModel.kt")
        refresh = source[source.index("fun refresh("):source.index("private fun scheduleTeeAssessment(")]
        scheduler = source[source.index("private fun scheduleVersionCheck("):]

        self.assertIn("explicitVersionCheckPending = true", refresh)
        self.assertIn("explicitVersionCheckPending", scheduler)
        self.assertIn("settingsRepo.checkUpdate", scheduler)
        self.assertIn("if (explicitNow || settingsRepo.checkUpdate)", scheduler)

    def test_suki_home_consumes_the_same_update_state(self):
        source = read("ui/screen/home/HomeSuki.kt")
        self.assertIn("if (state.hasUpdate)", source)
        self.assertIn("SukiUpdateCard", source)
        self.assertIn("info.downloadUrl", source)
        self.assertIn("actions.onOpenUrl", source)


if __name__ == "__main__":
    unittest.main(verbosity=2)
