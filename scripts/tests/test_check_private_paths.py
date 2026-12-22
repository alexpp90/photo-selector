"""Unit tests for scripts/check_private_paths.py."""

from __future__ import annotations

from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPTS_DIR = Path(__file__).resolve().parents[1]
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import check_private_paths as cpp  # noqa: E402


class ViolationsTest(unittest.TestCase):
    def test_claude_outputs_is_denied(self):
        found = cpp.violations(["Claude outputs/x", "Claude outputs/history-rewrite/a.txt"])
        self.assertEqual(len(found), 2)

    def test_traceability_script_is_denied(self):
        found = cpp.violations(["scripts/verify_requirements_traceability.py"])
        self.assertEqual(len(found), 1)

    def test_reviews_and_handover_are_denied(self):
        found = cpp.violations([
            "docs/reviews/CHANGE_REVIEW_2026-10-21.md",
            "docs/reviews/audit-2026-10-21/summary.md",
            "docs/handover/audit-2026-10-21/handoff.md",
            "docs/handover/notes.txt",
        ])
        self.assertEqual(len(found), 4)
        for f in found:
            self.assertIn("maintainer reviews and handover material", f)

    def test_public_paths_pass(self):
        self.assertEqual(cpp.violations(["README.md", "docs/shared/FILE_OPERATIONS.md"]), [])

    def test_similar_names_are_not_denied(self):
        self.assertEqual(cpp.violations([
            "docs/Claude outputs.md",
            "Claude outputs.md",
            "docs/reviews.md",
            "docs/handover.md",
        ]), [])


# Built from two halves so this file does not carry the marker it tests.
MARK = "[US" "ER"


class MarkerViolationsTest(unittest.TestCase):
    def test_marker_with_a_date_is_denied_with_its_line(self):
        files = {"a.kt": f"x\n// ({MARK} 2026-11-12] decision #16)\n".encode()}
        found = cpp.marker_violations(list(files), files.__getitem__)
        self.assertEqual(len(found), 1)
        self.assertTrue(found[0].startswith("a.kt:2 "))

    def test_bare_and_ellipsis_markers_are_denied(self):
        files = {"a.md": f"by {MARK}] requirements".encode(), "b.py": f"the {MARK} …] ones".encode()}
        self.assertEqual(len(cpp.marker_violations(list(files), files.__getitem__)), 2)

    def test_plain_references_pass(self):
        files = {
            "a.kt": b"// decision #16 of 2026-11-12, REQ-AND-RATING.01",
            "b.txt": b"USER_MARK, [USERNAME], user report 2026-11-03",
            "c.png": b"\x89PNG\x00\xff",
        }
        self.assertEqual(cpp.marker_violations(list(files), files.__getitem__), [])

    def test_this_repository_is_clean(self):
        paths = cpp.list_paths(staged=False)
        self.assertEqual(cpp.marker_violations(paths, lambda p: cpp.read_blob(p, staged=False)), [])


class GitignoreTest(unittest.TestCase):
    def test_claude_outputs_is_ignored(self):
        repo = Path(__file__).resolve().parents[2]
        out = subprocess.run(
            ["git", "-C", str(repo), "check-ignore", "-q", "Claude outputs/x"], check=False
        )
        self.assertEqual(out.returncode, 0)


class TrackedFixtureTest(unittest.TestCase):
    def test_gate_fails_when_claude_outputs_is_tracked(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            subprocess.run(["git", "init", "-q", str(repo)], check=True)
            (repo / "Claude outputs").mkdir()
            (repo / "Claude outputs" / "x").write_text("secret")
            subprocess.run(["git", "-C", str(repo), "add", "-f", "."], check=True)
            original = cpp.REPO_ROOT
            cpp.REPO_ROOT = repo
            try:
                found = cpp.violations(cpp.list_paths(staged=False))
            finally:
                cpp.REPO_ROOT = original
            self.assertEqual(len(found), 1)
            self.assertIn("Claude outputs/x", found[0])

    def test_staged_marker_fails_the_staged_check(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            subprocess.run(["git", "init", "-q", str(repo)], check=True)
            (repo / "Note.kt").write_text(f"// {MARK} 2026-11-04]: quoted words\n")
            subprocess.run(["git", "-C", str(repo), "add", "."], check=True)
            (repo / "Note.kt").write_text("// clean in the work tree, not in the index\n")
            original = cpp.REPO_ROOT
            cpp.REPO_ROOT = repo
            try:
                staged = cpp.list_paths(staged=True)
                found = cpp.marker_violations(staged, lambda p: cpp.read_blob(p, staged=True))
            finally:
                cpp.REPO_ROOT = original
            self.assertEqual(found, ["Note.kt:1  (maintainer requirement marker: cite the decision or REQ id instead)"])


if __name__ == "__main__":
    unittest.main()
