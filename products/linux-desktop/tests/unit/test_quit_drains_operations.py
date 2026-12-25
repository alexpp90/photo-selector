"""Ctrl+Q ends the program the way closing the window does: running file operations finish first.

The real ``PhotoSelectorApplication`` runs its main loop under ``xvfb-run`` (never on the desktop).
Before the fix the quit action called ``Application.quit()`` and bypassed the window's close
request, so a Move still running on the worker was cut off when the process ended.
"""

import threading
from pathlib import Path
from unittest.mock import MagicMock

import pytest

from photo_selector_linux.core.models import CandidatePhoto, CullingActionType, CullingRecord
from photo_selector_linux.ui import application as application_module

REAL = application_module.HAS_GI and not isinstance(application_module.Gtk, MagicMock)
pytestmark = pytest.mark.skipif(not REAL, reason="needs real Gtk/Adw under a display server")


class SlowManager:
    """Takes its time per file, like a card reader: records a file only when its move finished."""

    def __init__(self):
        self.finished = []
        self.started = threading.Event()

    def move_candidate(self, photo, folder, selection_folder="Selection", **_kwargs):
        self.started.set()
        threading.Event().wait(0.4)
        self.finished.append(photo.filename)
        return CullingRecord(
            photo_id=photo.id,
            action_type=CullingActionType.MOVE,
            original_primary_path=photo.primary_path,
            affected_paths=[(photo.primary_path, folder / selection_folder / photo.filename)],
        )


def test_the_quit_action_waits_for_the_running_file_operations(tmp_path: Path):
    from gi.repository import GLib

    app = application_module.PhotoSelectorApplication("org.example.BlitzlensQuitDrain")
    manager = SlowManager()
    state = {"quit_sent": False}

    def setup() -> bool:
        win = app.window
        vm = win.viewmodel
        vm.file_manager = manager
        vm.current_folder = tmp_path
        vm.candidates = [CandidatePhoto(primary_path=tmp_path / f"IMG_{i}.JPG") for i in range(2)]
        assert vm.cull_move() and vm.cull_move()
        assert manager.started.wait(5)  # the first one is running on the worker now
        app.lookup_action("quit").activate(None)
        state["quit_sent"] = True
        return False

    def watchdog() -> bool:
        app.quit()  # a hang is a failed test, not a stuck run
        return False

    GLib.idle_add(setup)
    GLib.timeout_add_seconds(20, watchdog)
    app.run([])

    assert state["quit_sent"]
    assert manager.finished == ["IMG_0.JPG", "IMG_1.JPG"], "the process ended with operations unfinished"
