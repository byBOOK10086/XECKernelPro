#!/usr/bin/env python3
"""Build and run the host-side kernel unit tests in tests/kernel.

Each *_test.c is compiled standalone against tests/kernel/stubs, which provide a
minimal set of Linux kernel declarations. The production sources are included by
the tests themselves, so failures reflect the shipped code rather than a copy.

Usage:  python3 tests/kernel/run_host_tests.py [--cc CC]
Exit code 0 only when every test builds and passes.
"""

import argparse
import glob
import os
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
STUBS = os.path.join(HERE, "stubs")
MANIFEST = os.path.join(HERE, "host_tests.txt")


def load_manifest():
    if not os.path.exists(MANIFEST):
        return []
    names = []
    with open(MANIFEST, "r", encoding="utf-8") as handle:
        for line in handle:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            names.append(os.path.join(HERE, line))
    return names


def pick_cc(explicit):
    if explicit:
        return explicit
    env = os.environ.get("CC")
    if env:
        return env
    for name in ("cc", "gcc", "clang"):
        found = shutil.which(name)
        if found:
            return found
    return None


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--cc", default=None)
    args = parser.parse_args()

    cc = pick_cc(args.cc)
    if not cc:
        print("FAIL no C compiler found (set CC)")
        return 1

    tests = load_manifest()
    if not tests:
        print("FAIL no tests listed in host_tests.txt")
        return 1

    failures = 0
    with tempfile.TemporaryDirectory() as tmp:
        for src in tests:
            name = os.path.splitext(os.path.basename(src))[0]
            exe = os.path.join(tmp, name + (".exe" if os.name == "nt" else ""))
            cmd = [
                cc,
                "-std=c11",
                "-Wall",
                "-Wextra",
                "-Werror",
                # Kernel code legitimately has unused callback parameters.
                "-Wno-unused-parameter",
                "-I",
                STUBS,
                "-I",
                ROOT,
                "-I",
                os.path.join(ROOT, "kernel"),
                "-o",
                exe,
                src,
            ]
            built = subprocess.run(cmd, capture_output=True, text=True)
            if built.returncode != 0:
                print("FAIL build {0}\n{1}".format(name, built.stderr.strip()))
                failures += 1
                continue
            ran = subprocess.run([exe], capture_output=True, text=True)
            if ran.returncode != 0:
                print("FAIL run {0}\n{1}{2}".format(name, ran.stdout, ran.stderr))
                failures += 1
                continue
            print("PASS {0}".format(name))

    if failures:
        print("{0} test(s) failed".format(failures))
        return 1
    print("all host tests passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
