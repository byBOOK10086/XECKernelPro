#!/usr/bin/env python3
"""Validate Android string catalogs for the manager.

Rules:
  * No locale may contain duplicate keys or keys absent from the base catalog.
  * The maintained Simplified Chinese catalog must cover every base key.
  * Other locales may be partial: Android falls back to English per missing key.

Exit code is non-zero when any rule is violated. Coverage of partial locales is
printed as a summary so translation debt stays visible without failing builds.
"""

from __future__ import annotations

import argparse
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_RES = REPO_ROOT / "manager" / "app" / "src" / "main" / "res"
PRIMARY_LOCALE = "values-zh-rCN"


def load_string_names(path: Path, *, translatable_only: bool = False) -> list[str]:
    root = ET.parse(path).getroot()
    names: list[str] = []
    for node in root:
        if node.tag != "string":
            continue
        if translatable_only and node.get("translatable") == "false":
            continue
        name = node.get("name")
        if not name:
            raise ValueError(f"{path}: <string> without a name attribute")
        names.append(name)
    return names


def duplicates(names: list[str]) -> list[str]:
    seen: set[str] = set()
    found: list[str] = []
    for name in names:
        if name in seen and name not in found:
            found.append(name)
        seen.add(name)
    return sorted(found)


def check_resources(res_dir: Path) -> tuple[list[str], dict[str, tuple[int, int]], int]:
    problems: list[str] = []
    base_path = res_dir / "values" / "strings.xml"
    if not base_path.is_file():
        return [f"missing base catalog: {base_path}"], {}, 0

    base_names = load_string_names(base_path)
    translatable_names = set(load_string_names(base_path, translatable_only=True))
    base_set = set(base_names)
    for name in duplicates(base_names):
        problems.append(f"values/strings.xml: duplicate key {name}")

    coverage: dict[str, tuple[int, int]] = {}
    for locale_dir in sorted(res_dir.glob("values-*")):
        catalog = locale_dir / "strings.xml"
        if not catalog.is_file():
            continue
        locale = locale_dir.name
        names = load_string_names(catalog)
        name_set = set(names)
        coverage[locale] = (len(name_set & translatable_names), len(translatable_names))

        for name in duplicates(names):
            problems.append(f"{locale}/strings.xml: duplicate key {name}")
        stale = sorted(name_set - base_set)
        if stale:
            preview = ", ".join(stale[:5])
            more = "" if len(stale) <= 5 else f" (+{len(stale) - 5} more)"
            problems.append(f"{locale}/strings.xml: stale keys not in base: {preview}{more}")
        if locale == PRIMARY_LOCALE:
            missing = sorted(translatable_names - name_set)
            if missing:
                preview = ", ".join(missing[:5])
                more = "" if len(missing) <= 5 else f" (+{len(missing) - 5} more)"
                problems.append(
                    f"{locale}/strings.xml: missing {len(missing)} base key(s): {preview}{more}"
                )
    return problems, coverage, len(translatable_names)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--res",
        type=Path,
        default=DEFAULT_RES,
        help="Android res directory (default: %(default)s)",
    )
    parser.add_argument(
        "--list-partial",
        action="store_true",
        help="Print coverage for every partial locale",
    )
    args = parser.parse_args(argv)

    try:
        problems, coverage, base_total = check_resources(args.res)
    except (OSError, ET.ParseError, ValueError) as error:
        print(f"translation catalog check failed: {error}", file=sys.stderr)
        return 1

    if problems:
        for problem in problems:
            print(f"ERROR: {problem}", file=sys.stderr)
        return 1

    primary_done, _ = coverage.get(PRIMARY_LOCALE, (0, base_total))
    partial = {k: v for k, v in coverage.items() if k != PRIMARY_LOCALE and v[0] < v[1]}
    lowest = min(partial.items(), key=lambda item: (item[1][0], item[0])) if partial else None
    print(
        f"translation catalogs OK: base={base_total}, "
        f"{PRIMARY_LOCALE}={primary_done}/{base_total} "
        f"({(primary_done / base_total * 100) if base_total else 0:.1f}%), "
        f"partial locales={len(partial)}"
        + (f", lowest={lowest[0]} {lowest[1][0]}/{lowest[1][1]}" if lowest else "")
    )
    if args.list_partial:
        for locale, (done, total) in sorted(partial.items(), key=lambda item: (item[1][0], item[0])):
            print(f"  {locale}: {done}/{total} ({done / total * 100:.1f}%)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
