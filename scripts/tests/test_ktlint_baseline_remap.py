"""ktlint_baseline_remap.py: a baselined finding keeps its entry when lines move above it."""

from __future__ import annotations

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import ktlint_baseline_remap as remap_tool  # noqa: E402

MODULE = "products/android/app"
BASELINE = f"{MODULE}/config/ktlint-baseline.xml"
SOURCE = f"{MODULE}/src/A.kt"
SHARED = "products/android/tests-shared/S.kt"


def baseline(*files: tuple[str, list[int]]) -> str:
    out = ['<?xml version="1.0" encoding="utf-8"?>', '<baseline version="1.0">']
    for name, lines in files:
        out.append(f'    <file name="{name}">')
        out += [f'        <error line="{n}" column="1" source="standard:indent" />' for n in lines]
        out.append("    </file>")
    return "\n".join([*out, "</baseline>"]) + "\n"


class RemapTest(unittest.TestCase):
    def setUp(self) -> None:
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.write(SOURCE, "one\ntwo\nthree\nfour\n")
        self.write(SHARED, "s1\ns2\n")
        self.write(BASELINE, baseline(("../tests-shared/S.kt", [2]), ("src/A.kt", [2, 4])))
        self.git("init", "-q", "-b", "main")
        self.git("add", ".")
        self.git("-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-q", "-m", "base")

    def git(self, *args: str) -> None:
        subprocess.run(["git", *args], cwd=self.root, check=True, capture_output=True)

    def write(self, path: str, text: str) -> None:
        target = self.root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")

    def run_tool(self, *args: str) -> int:
        return remap_tool.main(["--base", "HEAD", *args], root=self.root)

    def read(self) -> str:
        return (self.root / BASELINE).read_text(encoding="utf-8")

    def test_untouched_code_changes_nothing(self) -> None:
        before = self.read()
        self.assertEqual(self.run_tool(), 0)
        self.assertEqual(self.read(), before)

    def test_lines_added_above_move_the_entries(self) -> None:
        self.write(SOURCE, "new\none\ntwo\nthree\nnew\nfour\n")
        self.write(SHARED, "new\ns1\ns2\n")
        self.assertEqual(self.run_tool("--check"), 1)
        self.assertEqual(self.run_tool(), 0)
        self.assertEqual(self.read(), baseline(("../tests-shared/S.kt", [3]), ("src/A.kt", [3, 6])))
        self.assertEqual(self.run_tool("--check"), 0)

    def test_a_changed_line_loses_its_entry(self) -> None:
        self.write(SOURCE, "one\nchanged\nthree\nfour\n")
        self.run_tool()
        self.assertEqual(self.read(), baseline(("../tests-shared/S.kt", [2]), ("src/A.kt", [4])))

    def test_a_deleted_file_leaves_the_baseline(self) -> None:
        (self.root / SOURCE).unlink()
        self.run_tool()
        self.assertEqual(self.read(), baseline(("../tests-shared/S.kt", [2])))

    def test_an_unknown_base_is_an_error(self) -> None:
        self.assertEqual(remap_tool.main(["--base", "no-such-commit"], root=self.root), 2)


if __name__ == "__main__":
    unittest.main()
