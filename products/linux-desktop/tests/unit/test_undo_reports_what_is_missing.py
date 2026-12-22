"""Undo says what it could not restore instead of counting a vanished file as restored."""

from pathlib import Path

import pytest

from photo_selector_linux.core.file_ops import FileCullingError, FileCullingManager
from photo_selector_linux.core.models import CandidatePhoto, PhotoStatus


def _bundle(tmp_path: Path):
    raw = tmp_path / "IMG_9.ARW"
    jpg = tmp_path / "IMG_9.JPG"
    raw.write_bytes(b"raw")
    jpg.write_bytes(b"jpg")
    return CandidatePhoto(primary_path=raw, companion_paths=[jpg]), raw, jpg


def test_move_undo_with_a_companion_gone_from_the_selection_reports_it(tmp_path: Path):
    candidate, raw, jpg = _bundle(tmp_path)
    mgr = FileCullingManager()
    record = mgr.move_candidate(candidate, tmp_path)
    (tmp_path / "Selection" / "IMG_9.JPG").unlink()  # the user deleted it from the Selection

    assert mgr.undo_culling(record, candidate) is True

    assert raw.read_bytes() == b"raw"
    assert not jpg.exists()
    assert [p.name for p in record.not_restored] == ["IMG_9.JPG"]
    assert candidate.status == PhotoStatus.CANDIDATE


def test_move_undo_with_the_photo_gone_from_the_selection_fails_and_says_which(tmp_path: Path):
    candidate, raw, jpg = _bundle(tmp_path)
    mgr = FileCullingManager()
    record = mgr.move_candidate(candidate, tmp_path)
    (tmp_path / "Selection" / "IMG_9.ARW").unlink()

    with pytest.raises(FileCullingError, match="IMG_9.ARW") as raised:
        mgr.undo_culling(record, candidate)

    assert jpg.read_bytes() == b"jpg"  # what is there still goes home
    assert candidate.status == PhotoStatus.SELECTED  # never "undone" while the photo is not back
    assert getattr(raised.value, "unrecoverable", False) is True


def test_a_retried_move_undo_does_not_count_a_restored_member_as_missing(tmp_path: Path):
    candidate, raw, jpg = _bundle(tmp_path)
    mgr = FileCullingManager()
    record = mgr.move_candidate(candidate, tmp_path)
    assert mgr.undo_culling(record, candidate) is True
    assert record.not_restored == []
    assert raw.exists() and jpg.exists()


def test_copy_undo_reports_a_replica_that_was_already_gone(tmp_path: Path):
    candidate, raw, jpg = _bundle(tmp_path)
    mgr = FileCullingManager()
    record = mgr.copy_candidate(candidate, tmp_path)
    (tmp_path / "Selection" / "IMG_9.JPG").unlink()

    assert mgr.undo_culling(record, candidate) is True

    assert raw.exists() and jpg.exists()  # the originals are never touched
    assert [p.name for p in record.not_restored] == ["IMG_9.JPG"]
    assert not (tmp_path / "Selection" / "IMG_9.ARW").exists()


def _session(tmp_path: Path):
    from photo_selector_linux.core.settings import SettingsStore
    from photo_selector_linux.viewmodels.culling_workspace import CullingWorkspaceViewModel

    folder = tmp_path / "card"
    folder.mkdir()
    for number in (1, 2):
        (folder / f"DSC_{number:04d}.JPG").write_bytes(b"x%d" % number)
        (folder / f"DSC_{number:04d}.ARW").write_bytes(b"r%d" % number)
    store = SettingsStore(path=tmp_path / "config" / "settings.json")
    store.view_order = "natural"
    vm = CullingWorkspaceViewModel(
        settings=store, file_manager=FileCullingManager(trash_dir=tmp_path / "trash")
    )
    messages = []
    vm._notification_callbacks.append(lambda _vm, message: messages.append((message, _vm.last_notification_severity)))
    vm.load_directory(folder)
    return vm, folder, messages


def test_the_view_model_names_what_undo_could_not_restore(tmp_path: Path):
    vm, folder, messages = _session(tmp_path)
    assert vm.cull_move()
    selection = folder / "Selection"
    victim = next(p for p in selection.iterdir() if p.suffix == ".JPG")
    victim.unlink()

    assert vm.undo()

    message, severity = messages[-1]
    assert victim.name in message and "not restored" in message
    assert severity == "stranded"


def test_an_undo_of_a_vanished_photo_is_reported_and_does_not_block_older_undos(tmp_path: Path):
    vm, folder, messages = _session(tmp_path)
    assert vm.cull_move()  # photo 1
    assert vm.cull_move()  # photo 2
    selection = folder / "Selection"
    for gone in selection.glob("DSC_0002.*"):
        gone.unlink()

    assert not vm.undo()  # the newest: nothing of it is left
    assert messages[-1][0].startswith("Could not undo move")
    assert len(vm.undo_stack) == 1  # the failed record is not kept in front of the older one

    assert vm.undo()  # the older one still works
    assert (folder / "DSC_0001.ARW").exists() and (folder / "DSC_0001.JPG").exists()
