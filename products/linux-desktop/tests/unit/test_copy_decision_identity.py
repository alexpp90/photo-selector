"""A stored Copy decision names one file: path, size and modification time (data safety 2026-12-22).

A different photo under the same relative name and the same size (a camera counter that rolled
over, a reused card) must never show as already copied. Records written before the modification
time was stored are accepted only when the copy in the Selection proves the identity.
"""

import json
import os
from pathlib import Path

from photo_selector_linux.core.copy_decisions import CopyDecisionStore, photo_key
from photo_selector_linux.core.file_ops import FileCullingManager
from photo_selector_linux.core.settings import SettingsStore
from photo_selector_linux.viewmodels.culling_workspace import CullingWorkspaceViewModel

TOTAL = 3


def _session(tmp_path: Path):
    folder = tmp_path / "card"
    folder.mkdir(exist_ok=True)
    for number in range(1, TOTAL + 1):
        path = folder / f"DSC_{number:04d}.JPG"
        if not path.exists():
            path.write_bytes(b"x%d" % number)
            os.utime(path, (1_700_000_000 + number, 1_700_000_000 + number))
    store = SettingsStore(path=tmp_path / "config" / "settings.json")
    store.view_order = "natural"
    vm = CullingWorkspaceViewModel(
        settings=store, file_manager=FileCullingManager(trash_dir=tmp_path / "trash")
    )
    vm.load_directory(folder)
    return vm, folder


def _store_path(tmp_path: Path) -> Path:
    return tmp_path / "config" / "copy-decisions.json"


def test_a_new_photo_with_the_same_name_and_size_is_not_copied(tmp_path: Path):
    vm, folder = _session(tmp_path)
    assert vm.cull_copy()
    # The card was reused: another photo, same name, same size (two bytes), another time.
    first = folder / "DSC_0001.JPG"
    first.write_bytes(b"y1")
    os.utime(first, (1_800_000_000, 1_800_000_000))

    again, _ = _session(tmp_path)

    assert [c.copied for c in again.candidates] == [False] * TOTAL
    assert again.selected_count == 0 and again.copied_count == 0


def test_the_same_file_stays_copied_after_reopening(tmp_path: Path):
    vm, _folder = _session(tmp_path)
    assert vm.cull_copy()
    again, _ = _session(tmp_path)
    assert [c.copied for c in again.candidates] == [True, False, False]
    assert json.loads(_store_path(tmp_path).read_text())  # the new record carries the time
    entry = next(iter(next(iter(json.loads(_store_path(tmp_path).read_text()).values())).values()))
    assert entry["mtime"] == 1_700_000_001


def _legacy_record(tmp_path: Path, folder: Path, destination: "Path | None", size: int) -> None:
    """A record as written before the modification time was stored."""
    store = CopyDecisionStore(_store_path(tmp_path))
    store.record(folder.resolve(), photo_key(folder.resolve(), (folder / "DSC_0001.JPG").resolve()), size, destination)
    data = json.loads(_store_path(tmp_path).read_text())
    for entries in data.values():
        for entry in entries.values():
            entry.pop("mtime", None)
    _store_path(tmp_path).write_text(json.dumps(data))


def test_a_legacy_record_is_kept_when_the_copy_in_the_selection_proves_the_file(tmp_path: Path):
    vm, folder = _session(tmp_path)
    selection = folder / "Selection"
    selection.mkdir()
    copy = selection / "DSC_0001.JPG"
    copy.write_bytes(b"x1")
    os.utime(copy, (1_700_000_001, 1_700_000_001))  # a copy keeps the source's time
    _legacy_record(tmp_path, folder, copy, 2)

    again, _ = _session(tmp_path)

    assert [c.copied for c in again.candidates] == [True, False, False]


def test_a_legacy_record_is_dropped_when_the_copy_does_not_match_the_file(tmp_path: Path):
    vm, folder = _session(tmp_path)
    selection = folder / "Selection"
    selection.mkdir()
    copy = selection / "DSC_0001.JPG"
    copy.write_bytes(b"x1")
    os.utime(copy, (1_600_000_000, 1_600_000_000))  # another photo's copy
    _legacy_record(tmp_path, folder, copy, 2)

    again, _ = _session(tmp_path)

    assert [c.copied for c in again.candidates] == [False] * TOTAL
    assert not CopyDecisionStore(_store_path(tmp_path)).folder_entries(again.current_folder)


def test_a_legacy_record_without_a_destination_is_not_a_claim(tmp_path: Path):
    _vm, folder = _session(tmp_path)
    _legacy_record(tmp_path, folder, None, 2)

    again, _ = _session(tmp_path)

    assert [c.copied for c in again.candidates] == [False] * TOTAL
