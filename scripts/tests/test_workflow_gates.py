"""The required CI gate jobs pass only when every job they wait for succeeded or was skipped.

The gates once listed the results that fail (``failure``, ``cancelled``). GitHub also reports
``abandoned`` for a job cut off at its time limit, so a pull request whose macOS tests never
finished got a green required check. A gate therefore names what passes, never what fails.
The shell step of every gate is taken from the workflow file and run here as it is.
"""

from __future__ import annotations

import os
from pathlib import Path
import re
import subprocess
import textwrap
import unittest

WORKFLOWS = Path(__file__).resolve().parents[2] / ".github" / "workflows"
GATED = ("android.yml", "desktop.yml", "linux.yml", "macos.yml")


def gate_script(text: str) -> str:
    """The ``run: |`` body of the workflow's ``gate`` job."""
    job = re.search(r"^  gate:\n(.*?)(?=^  \S|\Z)", text, re.S | re.M)
    if job is None:
        raise AssertionError("no gate job")
    body = re.search(r"^        run: \|\n((?:          .*\n?|\n)+)", job.group(1), re.M)
    if body is None:
        raise AssertionError("the gate job has no run block")
    return textwrap.dedent(body.group(1))


def gate_passes(script: str, results: str) -> bool:
    # GitHub runs a `run:` block with `bash -e`.
    done = subprocess.run(
        ["bash", "-e", "-c", script],
        env={"PATH": os.environ["PATH"], "RESULTS": results},
        capture_output=True,
        timeout=30,
        check=False,
    )
    return done.returncode == 0


class GateJobs(unittest.TestCase):
    def test_every_gate_is_covered(self) -> None:
        with_gate = {
            path.name for path in WORKFLOWS.glob("*.yml") if re.search(r"^  gate:$", path.read_text(), re.M)
        }
        self.assertEqual(with_gate, set(GATED))

    def test_success_and_skipped_pass(self) -> None:
        for name in GATED:
            script = gate_script((WORKFLOWS / name).read_text())
            for results in ("success", "success success success", "success skipped skipped"):
                with self.subTest(workflow=name, results=results):
                    self.assertTrue(gate_passes(script, results))

    def test_any_other_result_fails(self) -> None:
        for name in GATED:
            script = gate_script((WORKFLOWS / name).read_text())
            for bad in ("failure", "cancelled", "abandoned", "timed_out", "a-result-added-later"):
                for results in (f"success {bad}", f"{bad} success", bad):
                    with self.subTest(workflow=name, results=results):
                        self.assertFalse(gate_passes(script, results))

    def test_no_result_at_all_fails(self) -> None:
        for name in GATED:
            script = gate_script((WORKFLOWS / name).read_text())
            with self.subTest(workflow=name):
                self.assertFalse(gate_passes(script, ""))


if __name__ == "__main__":
    unittest.main()
