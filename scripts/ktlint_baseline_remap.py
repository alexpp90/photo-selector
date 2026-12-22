#!/usr/bin/env python3
"""ktlint_baseline_remap.py — move the ktlint baselines' line numbers along with an edit.

ktlint's baseline names a finding by line number, so a line added above a baselined finding makes
`ktlintCheck` report code nobody touched. This script takes each Android module's baseline as it
was at the merge base with `origin/main` and moves every entry to where its line is now. An entry
whose line was itself changed or deleted is dropped: that line is new code and has to be clean.
It never adds a finding.

Usage (from anywhere in the repository, before `./gradlew ktlintCheck`):
    python3 scripts/ktlint_baseline_remap.py                  # rewrite the baselines in place
    python3 scripts/ktlint_baseline_remap.py --check          # exit 1 if a baseline needs it
    python3 scripts/ktlint_baseline_remap.py --base <commit>  # another starting point
"""

from __future__ import annotations

import argparse
import difflib
import posixpath
import re
import subprocess
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
BASELINES = "products/android/*/config/ktlint-baseline.xml"

FILE_RE = re.compile(r'^\s*<file name="([^"]+)">\s*$')
ERROR_RE = re.compile(r'^(\s*<error line=")(\d+)(".*)$')
FILE_END = "</file>"


def line_map(old: list[str], new: list[str]) -> dict[int, int]:
    """1-based old line -> 1-based new line, for the lines that are still there unchanged."""
    mapping: dict[int, int] = {}
    matcher = difflib.SequenceMatcher(None, old, new, autojunk=False)
    for start_old, start_new, size in matcher.get_matching_blocks():
        for offset in range(size):
            mapping[start_old + offset + 1] = start_new + offset + 1
    return mapping


def remap(baseline: str, mapping_for) -> str:
    """`baseline` with every entry moved; `mapping_for(name)` gives a file's line map, None if it is unchanged."""
    out: list[str] = []
    header: str | None = None
    entries: list[str] = []
    mapping: dict[int, int] | None = None
    for line in baseline.splitlines():
        file_match = FILE_RE.match(line)
        if file_match:
            header, entries, mapping = line, [], mapping_for(file_match.group(1))
        elif header is None:
            out.append(line)
        elif line.strip() == FILE_END:
            if entries:
                out += [header, *entries, line]
            header = None
        else:
            error = ERROR_RE.match(line)
            if error is None or mapping is None:
                entries.append(line)
            elif int(error.group(2)) in mapping:
                entries.append(f"{error.group(1)}{mapping[int(error.group(2))]}{error.group(3)}")
    return "\n".join(out) + "\n"


def git(root: Path, *args: str) -> str | None:
    """stdout of a git command, None when it fails (a path the commit does not have)."""
    result = subprocess.run(["git", *args], cwd=root, capture_output=True, text=True, check=False)
    return result.stdout if result.returncode == 0 else None


def remapped_baseline(root: Path, baseline: Path, base: str) -> str | None:
    """The baseline as it should read now, None when `base` does not have it."""
    old_baseline = git(root, "show", f"{base}:{baseline.relative_to(root).as_posix()}")
    if old_baseline is None:
        return None
    module = baseline.parents[1].relative_to(root).as_posix()

    def mapping_for(name: str) -> dict[int, int] | None:
        path = posixpath.normpath(posixpath.join(module, name))
        old = git(root, "show", f"{base}:{path}")
        if old is None:
            return None
        current = root / path
        new = current.read_text(encoding="utf-8") if current.is_file() else ""
        return None if new == old else line_map(old.splitlines(), new.splitlines())

    return remap(old_baseline, mapping_for)


def main(argv: list[str] | None = None, root: Path = REPO_ROOT) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--base", help="commit the baselines are taken from (default: merge base with origin/main)")
    parser.add_argument("--check", action="store_true", help="change nothing, exit 1 if a baseline is out of step")
    args = parser.parse_args(argv)

    base = args.base or (git(root, "merge-base", "HEAD", "origin/main") or "").strip()
    if not base or git(root, "rev-parse", "--verify", f"{base}^{{commit}}") is None:
        print(f"✘ no such commit to start from: {base or 'merge base with origin/main'}", file=sys.stderr)
        return 2

    stale = 0
    for baseline in sorted(root.glob(BASELINES)):
        wanted = remapped_baseline(root, baseline, base)
        if wanted is None or wanted == baseline.read_text(encoding="utf-8"):
            continue
        stale += 1
        name = baseline.relative_to(root).as_posix()
        if args.check:
            print(f"✘ {name} is out of step with the code: run python3 scripts/ktlint_baseline_remap.py")
        else:
            baseline.write_text(wanted, encoding="utf-8")
            print(f"✔ {name} moved to the current lines")
    if not stale:
        print("✔ ktlint baselines match the code")
    return 1 if args.check and stale else 0


if __name__ == "__main__":
    sys.exit(main())
