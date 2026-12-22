"""A bundle whose primary file is gone is an error, never a silent success (F-BL data safety 2026-12-22).

Move, Copy and Trash used to return a record with nothing in it, so the caller reported success
(and persisted a "copied" mark) although no file had moved. A missing companion is different: the
photo itself is there, so the operation proceeds with what exists.
"""

from pathlib import Path

import pytest

from photo_selector_linux.core.file_ops import FileCullingError, FileCullingManager
from photo_selector_linux.core.models import CandidatePhoto, PhotoStatus


@pytest.mark.parametrize("op", ["move_candidate", "copy_candidate"])
def test_transfer_of_a_missing_primary_raises_and_marks_nothing(tmp_path: Path, op: str):
    raw = tmp_path / "IMG_1.ARW"
    jpg = tmp_path / "IMG_1.JPG"
    jpg.write_bytes(b"companion")  # the primary was deleted behind the app's back
    candidate = CandidatePhoto(primary_path=raw, companion_paths=[jpg])
    mgr = FileCullingManager(trash_dir=tmp_path / "Trash")

    with pytest.raises(FileCullingError, match="no longer"):
        getattr(mgr, op)(candidate, tmp_path)

    assert candidate.status == PhotoStatus.CANDIDATE
    assert jpg.read_bytes() == b"companion"  # nothing else was moved on its own
    assert not (tmp_path / "Selection").exists()


def test_trash_of_a_missing_primary_raises_and_marks_nothing(tmp_path: Path):
    raw = tmp_path / "IMG_2.ARW"
    candidate = CandidatePhoto(primary_path=raw)
    mgr = FileCullingManager(trash_dir=tmp_path / "Trash")

    with pytest.raises(FileCullingError, match="no longer"):
        mgr.trash_candidate(candidate)

    assert candidate.status == PhotoStatus.CANDIDATE


@pytest.mark.parametrize("op", ["move_candidate", "copy_candidate", "trash_candidate"])
def test_a_missing_companion_does_not_fail_the_bundle(tmp_path: Path, op: str):
    raw = tmp_path / "IMG_3.ARW"
    raw.write_bytes(b"raw")
    gone = tmp_path / "IMG_3.JPG"  # listed by the scan, deleted since
    candidate = CandidatePhoto(primary_path=raw, companion_paths=[gone])
    mgr = FileCullingManager(trash_dir=tmp_path / "Trash")

    record = (
        mgr.trash_candidate(candidate)
        if op == "trash_candidate"
        else getattr(mgr, op)(candidate, tmp_path)
    )

    assert [src for src, _ in record.affected_paths] == [raw]
    assert candidate.status != PhotoStatus.CANDIDATE


def test_a_copy_of_a_vanished_photo_tells_the_user_and_persists_no_copied_mark(tmp_path: Path):
    from photo_selector_linux.core.copy_decisions import CopyDecisionStore
    from photo_selector_linux.core.settings import SettingsStore
    from photo_selector_linux.viewmodels.culling_workspace import CullingWorkspaceViewModel

    folder = tmp_path / "card"
    folder.mkdir()
    for number in (1, 2):
        (folder / f"DSC_{number:04d}.JPG").write_bytes(b"x%d" % number)
    store = SettingsStore(path=tmp_path / "config" / "settings.json")
    store.view_order = "natural"
    vm = CullingWorkspaceViewModel(
        settings=store, file_manager=FileCullingManager(trash_dir=tmp_path / "trash")
    )
    messages = []
    vm._notification_callbacks.append(lambda v, m: messages.append((m, v.last_notification_severity)))
    vm.load_directory(folder)
    photo = vm.candidates[0]
    (folder / "DSC_0001.JPG").unlink()  # deleted behind the app's back, after the scan

    vm.cull_copy()

    assert messages[-1][1] == "error" and "DSC_0001.JPG" in messages[-1][0]
    assert photo.copied is False
    assert (vm.selected_count, vm.copied_count) == (0, 0)
    assert not CopyDecisionStore(tmp_path / "config" / "copy-decisions.json").folder_entries(
        vm.current_folder
    )


@pytest.mark.parametrize("operation", ["move_candidate", "copy_candidate"])
def test_transfer_of_a_broken_link_raises(tmp_path, operation):
    """The link is there, the photo behind it is not: nothing can be filed, so nothing is claimed."""
    link = tmp_path / "IMG_1.JPG"
    link.symlink_to(tmp_path / "gone.JPG")
    candidate = CandidatePhoto(primary_path=link)
    with pytest.raises(FileCullingError):
        getattr(FileCullingManager(), operation)(candidate, tmp_path)
    assert link.is_symlink()
