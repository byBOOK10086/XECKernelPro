"""Exercise the production package cache updater in an isolated directory."""

import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest


SERVICE = Path(__file__).resolve().parents[1] / "builtin" / "TA_enhanced" / "service.sh"


class PackageCacheTests(unittest.TestCase):
    def check_refresh(self, response, expected_status, expected_cache, extra_shell=""):
        shell = os.environ.get("XEC_TEST_SHELL") or shutil.which("sh")
        if not shell:
            self.skipTest("POSIX shell required (set XEC_TEST_SHELL)")

        implementation = re.search(
            r"(?ms)^refresh_system_package_cache\(\) \{.*?^\}",
            SERVICE.read_text(encoding="utf-8"),
        ).group()
        script = f"""
pm() {{
    [ "$*" = 'list packages -s' ] || return 91
    {response}
}}
{extra_shell}
{implementation}
refresh_system_package_cache cache.txt
"""
        with tempfile.TemporaryDirectory() as sandbox:
            cache = Path(sandbox) / "cache.txt"
            cache.write_bytes(b"com.example.previous\n")
            result = subprocess.run(
                [shell, "-s"], input=script, cwd=sandbox, capture_output=True,
                text=True, timeout=10,
            )
            self.assertEqual(result.returncode, expected_status, result.stderr)
            self.assertEqual(cache.read_bytes(), expected_cache)
            self.assertEqual(list(Path(sandbox).iterdir()), [cache])

    def test_success_replaces_cache_with_sorted_package_names(self):
        self.check_refresh(
            r"printf '%s\n' package:com.example.z package:com.example.a",
            0,
            b"com.example.a\ncom.example.z\n",
        )

    def test_pm_failure_with_partial_output_preserves_cache(self):
        self.check_refresh(
            r"printf '%s\n' package:com.example.partial; return 1",
            1,
            b"com.example.previous\n",
        )

    def test_empty_or_non_package_output_preserves_cache(self):
        for response in ("return 0", r"printf '%s\n' 'Error: package manager missing'"):
            with self.subTest(response=response):
                self.check_refresh(response, 1, b"com.example.previous\n")

    def test_sort_or_replace_failure_preserves_cache_and_cleans_staging(self):
        for command in ("sort", "mv"):
            with self.subTest(command=command):
                self.check_refresh(
                    r"printf '%s\n' package:com.example.new",
                    1,
                    b"com.example.previous\n",
                    f"{command}() {{ return 1; }}",
                )
