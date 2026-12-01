#!/usr/bin/env python3
"""Generates CHANGELOG.md from the fastlane changelogs.

Each release writes its user-facing notes to
fastlane/metadata/android/en-US/changelogs/<versionCode>.txt (versionCode =
MAJOR * 10000 + MINOR * 100 + PATCH, see app/build.gradle). CHANGELOG.md is the
same text, newest first, so it is never edited by hand.

Usage, from anywhere in the repo:
    uv run --no-project python scripts/changelog.py          # rewrite CHANGELOG.md
    uv run --no-project python scripts/changelog.py --check  # exit 1 if it is stale

Standard library only: CI runs it with the runner's python3.
"""

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CHANGELOGS = ROOT / "fastlane" / "metadata" / "android" / "en-US" / "changelogs"
OUTPUT = ROOT / "CHANGELOG.md"

HEADER = """# Changelog

What changed in each LR Reader release, newest first. The GitHub Releases
carry the same notes in English and Chinese, with the APK.

This file is generated from `fastlane/metadata/android/en-US/changelogs/` by
`scripts/changelog.py`; edit those files, not this one. Releases before {oldest}
have no entry.
"""


def version_name(code: int) -> str:
    return f"{code // 10000}.{code // 100 % 100}.{code % 100}"


def strip_version_prefix(line: str, name: str) -> str:
    """Drops a leading "2.5.0: " or "2.0: " that repeats the section heading."""
    short = name[: -len(".0")] if name.endswith(".0") else name
    for prefix in (name, short):
        if line.startswith(prefix + ":"):
            rest = line[len(prefix) + 1 :].strip()
            return rest[:1].upper() + rest[1:]
    return line


def render_entry(text: str, name: str) -> str:
    """Turns a changelog file into Markdown: "- " lines into a list, other lines into paragraphs."""
    lines = [line.rstrip() for line in text.splitlines() if line.strip()]
    # A few early files bullet with "•"; render them as the "- " list the rest use.
    lines = ["- " + line[2:] if line.startswith("• ") else line for line in lines]
    if lines:
        lines[0] = strip_version_prefix(lines[0], name)
    blocks: list[str] = []
    for line in lines:
        if line.startswith("- ") and blocks and blocks[-1].startswith("- "):
            blocks[-1] += "\n" + line
        else:
            blocks.append(line)
    return "\n\n".join(blocks)


def generate() -> str:
    entries = []
    for path in CHANGELOGS.glob("*.txt"):
        if re.fullmatch(r"\d+", path.stem):
            entries.append((int(path.stem), path))
    entries.sort(reverse=True)
    sections = [HEADER.format(oldest=version_name(entries[-1][0]))]
    for code, path in entries:
        name = version_name(code)
        body = render_entry(path.read_text(encoding="utf-8"), name)
        sections.append(f"## {name}\n\n{body}\n")
    return "\n".join(sections)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--check", action="store_true", help="fail if CHANGELOG.md is not up to date")
    args = parser.parse_args()
    expected = generate()
    if args.check:
        current = OUTPUT.read_text(encoding="utf-8") if OUTPUT.exists() else ""
        if current != expected:
            print(
                "CHANGELOG.md does not match the fastlane changelogs. "
                "Run: uv run --no-project python scripts/changelog.py",
                file=sys.stderr,
            )
            return 1
        print("CHANGELOG.md is up to date")
        return 0
    with OUTPUT.open("w", encoding="utf-8", newline="\n") as out:
        out.write(expected)
    print(f"wrote {OUTPUT.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
