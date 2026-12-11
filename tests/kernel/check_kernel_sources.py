#!/usr/bin/env python3
"""Reject lexically broken kernel sources before they reach a KMI build.

The partition guard lives in kernel/ and is only compiled by the DDK/GKI build
jobs, which run far less often than this cheap check. A stray literal newline
inside a C string literal is a hard syntax error on every compiler, so catching
it here turns a silent broken push into a red check within seconds.

This is deliberately not a C parser: it only tokenises comments, string and
character literals and reports a literal that spans a raw newline or reaches
EOF. Everything else is left to the real toolchain.
"""

import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
KERNEL = os.path.join(ROOT, "kernel")
SUFFIXES = (".c", ".h")


def scan(path):
    with open(path, "r", encoding="utf-8", errors="replace", newline="") as handle:
        src = handle.read()

    problems = []
    state = "code"
    line = 1
    i = 0
    n = len(src)
    while i < n:
        ch = src[i]
        nxt = src[i + 1] if i + 1 < n else ""
        if ch == "\n":
            if state in ("str", "chr"):
                problems.append((line, "raw newline inside %s literal" % state))
            if state in ("line_comment", "str", "chr"):
                state = "code"
            line += 1
            i += 1
            continue
        if state == "code":
            if ch == "/" and nxt == "/":
                state = "line_comment"
                i += 2
                continue
            if ch == "/" and nxt == "*":
                state = "block_comment"
                i += 2
                continue
            if ch == '"':
                state = "str"
                i += 1
                continue
            if ch == "'":
                state = "chr"
                i += 1
                continue
            i += 1
            continue
        if state == "line_comment":
            i += 1
            continue
        if state == "block_comment":
            if ch == "*" and nxt == "/":
                state = "code"
                i += 2
                continue
            i += 1
            continue
        # string or character literal
        if ch == "\\":
            if nxt == "\n":
                line += 1
            i += 2
            continue
        if (state == "str" and ch == '"') or (state == "chr" and ch == "'"):
            state = "code"
            i += 1
            continue
        i += 1

    if state in ("str", "chr"):
        problems.append((line, "unterminated %s literal at EOF" % state))
    return problems


def check_guard_api():
    """Every ksu_partition_guard_* function call must resolve inside the tree.

    The file layer once called ksu_partition_guard_enabled() without any
    definition anywhere in the tree: implicit declaration on gnu11 and an
    undefined symbol at module link time, which the host tests do not see
    because they never compile partition_guard_files.c. Requiring every call in
    that namespace to be declared in the public guard header (or defined as a
    local function in one of the guard sources) makes the class of bug a red
    check instead of a kernel build failure.
    """
    header = os.path.join(KERNEL, "feature", "partition_guard.h")
    if not os.path.exists(header):
        return 0
    with open(header, "r", encoding="utf-8", errors="replace") as handle:
        declared = set(re.findall(r"ksu_partition_guard_[a-z0-9_]+", handle.read()))

    sources = []
    for dirpath, _dirnames, filenames in os.walk(KERNEL):
        for name in sorted(filenames):
            if name.endswith(SUFFIXES):
                sources.append(os.path.join(dirpath, name))

    defined = set()
    definition_re = re.compile(
        r"^[A-Za-z_][A-Za-z0-9_ \t\*]*\b(ksu_partition_guard_[a-z0-9_]+)\s*\(", re.MULTILINE
    )
    for path in sources:
        with open(path, "r", encoding="utf-8", errors="replace") as handle:
            defined.update(definition_re.findall(handle.read()))

    call_re = re.compile(r"\b(ksu_partition_guard_[a-z0-9_]+)\s*\(")
    failures = 0
    for path in sources:
        with open(path, "r", encoding="utf-8", errors="replace") as handle:
            used = set(call_re.findall(handle.read()))
        missing = sorted(used - declared - defined)
        if not missing:
            continue
        failures += 1
        rel = os.path.relpath(path, ROOT).replace(os.sep, "/")
        print("FAIL {0}: unresolved guard symbol(s): {1}".format(rel, ", ".join(missing)))
    return failures


def main():
    checked = 0
    failed = 0
    for dirpath, _dirnames, filenames in os.walk(KERNEL):
        for name in sorted(filenames):
            if not name.endswith(SUFFIXES):
                continue
            path = os.path.join(dirpath, name)
            checked += 1
            problems = scan(path)
            if not problems:
                continue
            failed += 1
            rel = os.path.relpath(path, ROOT).replace(os.sep, "/")
            for line, message in problems:
                print("FAIL {0}:{1}: {2}".format(rel, line, message))
    failed += check_guard_api()
    if failed:
        print("{0} kernel source file(s) failed the source checks".format(failed))
        return 1
    print("PASS kernel source checks ({0} files)".format(checked))
    return 0


if __name__ == "__main__":
    sys.exit(main())
