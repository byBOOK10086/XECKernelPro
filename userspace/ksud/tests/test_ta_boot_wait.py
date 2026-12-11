"""Exercise the actual wait function with deterministic property reads."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import unittest


SERVICE = Path(__file__).resolve().parents[1] / "builtin" / "TA_enhanced" / "service.sh"


class BootWaitTests(unittest.TestCase):
    def run_wait(self, initial, wait_status, transition, expected, seconds):
        shell = os.environ.get("XEC_TEST_SHELL") or shutil.which("sh")
        if not shell:
            self.skipTest("POSIX shell required (set XEC_TEST_SHELL)")
        function = re.search(
            r"(?ms)^wait_for_boot_completed\(\) \{.*?^\}",
            SERVICE.read_text(encoding="utf-8"),
        ).group()
        script = r"""
elapsed=0
getprop() {
    [ "$1" = sys.boot_completed ] || exit 91
    if [ "$elapsed" -ge "$transition" ]; then
        printf '1\n'
    else
        printf '%s\n' "$initial"
    fi
}
timeout() {
    [ "$*" = '120 getprop -w sys.boot_completed' ] || exit 92
    return "$wait_status"
}
sleep() {
    elapsed=$((elapsed + $1))
}
"""
        script += function + """
initial=$1
wait_status=$2
transition=$3
wait_for_boot_completed
printf '%s %s\\n' "$?" "$elapsed"
"""
        # A property probe runs inside command substitution, so the fake clock
        # advances only when the outer wait function calls sleep.
        result = subprocess.run(
            [shell, "-s", "--", initial, str(wait_status), str(transition)],
            input=script, capture_output=True, text=True, check=True, timeout=10,
        )
        self.assertEqual(result.stdout.strip(), f"{expected} {seconds}")

    def test_already_complete(self):
        self.run_wait("1", 0, 100, 0, 0)

    def test_false_success_falls_back(self):
        self.run_wait("0", 0, 10, 0, 10)

    def test_fallback_accepts_final_boundary(self):
        self.run_wait("0", 255, 60, 0, 60)

    def test_missing_property_times_out(self):
        self.run_wait("", 255, 65, 1, 60)
