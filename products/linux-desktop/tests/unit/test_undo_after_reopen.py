"""Undo of a Copy after the folder was reopened clears the mark on the photo the list shows now."""

from pathlib import Path

from photo_selector_linux.core.file_ops import FileCullingManager
from photo_selector_linux.core.settings import SettingsStore
from photo_selector_linux.viewmodels.culling_workspace import CullingWorkspaceViewModel

TOTAL = 4


def _vm(tmp_path: Path):
    folder = tmp_path / "card"
    folder.mkdir()
    for number in range(1, TOTAL + 1):
        (folder / f"DSC_{number:04d}.JPG").write_bytes(b"x%d" % number)
    store = SettingsStore(path=tmp_path / "config" / "settings.json")
    store.view_order = "natural"
    vm = CullingWorkspaceViewModel(
        settings=store, file_manager=FileCullingManager(trash_dir=tmp_path / "trash")
    )
    vm.load_directory(folder)
    return vm, folder


def test_undo_of_a_copy_after_reopening_clears_the_mark_of_the_listed_photo(tmp_path: Path):
    vm, folder = _vm(tmp_path)
    assert vm.cull_copy()
    old_photo = vm.candidates[0]

    vm.load_directory(folder)  # reopened: new photo objects, the decision restored from disk
    listed = vm.candidates[0]
    assert listed is not old_photo and listed.copied
    assert (vm.selected_count, vm.copied_count) == (1, 1)

    assert vm.undo()

    assert listed.copied is False
    assert (vm.selected_count, vm.copied_count) == (0, 0)
    assert vm.remaining_count == TOTAL
    assert not (folder / "Selection" / "DSC_0001.JPG").exists()
    # and the decision is gone for the next session too
    vm.load_directory(folder)
    assert vm.candidates[0].copied is False
