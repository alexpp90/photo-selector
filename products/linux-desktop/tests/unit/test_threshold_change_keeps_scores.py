"""Changing the focus thresholds re-classifies scored photos without losing any other score."""

from pathlib import Path

from photo_selector_linux.core.models import CandidatePhoto, QualityScores
from photo_selector_linux.core.settings import SettingsStore
from photo_selector_linux.viewmodels.culling_workspace import CullingWorkspaceViewModel


def test_a_threshold_change_keeps_the_focus_grid_and_every_other_score(tmp_path: Path):
    store = SettingsStore(path=tmp_path / "settings.json")
    vm = CullingWorkspaceViewModel(settings=store)
    grid = (1.0, 2.0, 3.0, 4.0, 90.0, 6.0, 7.0, 8.0, 9.0)
    photo = CandidatePhoto(primary_path=tmp_path / "a.jpg")
    photo.scores = QualityScores(
        sharpness=50.0, noise=0.2, highlight_clipping=0.3, shadow_clipping=0.4,
        raw_variance=12.0, grid=grid,
    )
    vm.candidates = [photo]

    store.blurry_threshold = 10.0
    store.sharp_threshold = 40.0
    vm._on_settings_changed(store)

    scores = photo.scores
    assert scores.grid == grid
    assert scores.sharpest_cell == 4
    assert (scores.noise, scores.highlight_clipping, scores.shadow_clipping, scores.raw_variance) == (
        0.2, 0.3, 0.4, 12.0,
    )
    assert scores.focus_category.name == "SHARP"  # 50 is now above the sharp threshold of 40
