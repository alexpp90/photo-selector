"""Data models for Linux Desktop photographic culling and metadata engine.

Adheres to:
- R-LINUX-META-02: Standardized ExposureMetadata data class
- R-LINUX-META-03: Formatted Optical Exposure Strip & Zero-Placeholder Invariant
- R-LINUX-SCORE-03: Compressive Sigmoid Score Mapping & Categorization
- R-LINUX-SCORE-05: Metric Omission Rule
- R-LINUX-CULL-06: Transactional Copy-Undo Safety Invariant
"""

from __future__ import annotations

import math
import time
import uuid
from dataclasses import dataclass, field
from enum import Enum
from pathlib import Path
from typing import Dict, List, Optional, Tuple


class SharpnessCategory(str, Enum):
    """Standardized sharpness classification categories (R-LINUX-SCORE-03)."""
    BLURRY = "blurry"
    ACCEPTABLE = "acceptable"
    SHARP = "sharp"

    @classmethod
    def from_score(
        cls,
        score: float,
        blurry_threshold: float = 35.0,
        sharp_threshold: float = 70.0,
    ) -> SharpnessCategory:
        """Derive category from normalized 0.0–100.0 sharpness score."""
        eff_sharp = 70.0 if sharp_threshold >= 100.0 else float(sharp_threshold)
        eff_blurry = min(float(blurry_threshold), eff_sharp)
        if score < eff_blurry:
            return cls.BLURRY
        elif score < eff_sharp:
            return cls.ACCEPTABLE
        else:
            return cls.SHARP


class PhotoStatus(str, Enum):
    """Culling lifecycle status of a candidate photo."""
    CANDIDATE = "candidate"
    SELECTED = "selected"  # Moved to Selection/
    COPIED = "copied"      # Copied to Selection/
    TRASHED = "trashed"    # Sent to FreeDesktop Trash


class CullingActionType(str, Enum):
    """Type of culling disk operation."""
    MOVE = "move"
    COPY = "copy"
    TRASH = "trash"


@dataclass(frozen=True)
class ExposureMetadata:
    """Standardized optical EXIF metadata (R-LINUX-META-02)."""
    shutter_speed: Optional[float] = None
    aperture: Optional[float] = None
    iso: Optional[int] = None
    focal_length: Optional[float] = None
    lens: Optional[str] = None
    camera_make: Optional[str] = None
    camera_model: Optional[str] = None
    is_fallback: bool = False
    #: When the shutter fired, in epoch seconds (the camera clock's wall time read as local time;
    #: ``DateTimeOriginal`` plus ``SubSecTimeOriginal``). None when the file carries none.
    captured_at: Optional[float] = None
    #: True when ``captured_at`` has a sub-second part; False means whole seconds only.
    captured_subsecond: bool = False
    #: The star rating the file itself carries (embedded XMP, then EXIF): 0..5, -1 rejected, None none.
    #: Read only (decision #32); a sidecar's rating is ``CandidatePhoto.sidecar_rating``.
    rating: Optional[int] = None

    @property
    def formatted_shutter_speed(self) -> Optional[str]:
        """Format exposure duration.

        Guards against division-by-zero, non-finite values, and bulb mode (R-LINUX-META-03).
        """
        if self.shutter_speed is None:
            return None
        if not math.isfinite(self.shutter_speed) or self.shutter_speed <= 0.0:
            return None

        t = self.shutter_speed
        if 0.0 < t < 1.0:
            denominator = int(round(1.0 / t))
            return f"1/{denominator}s"
        elif t.is_integer():
            return f"{int(t)}s"
        else:
            return f"{t:.1f}s"

    @property
    def formatted_aperture(self) -> Optional[str]:
        """Format aperture as f-number (e.g. f/2.8)."""
        if self.aperture is None or not math.isfinite(self.aperture) or self.aperture <= 0.0:
            return None
        return f"f/{self.aperture:.1f}"

    @property
    def formatted_iso(self) -> Optional[str]:
        """Format ISO sensitivity (e.g. ISO 100)."""
        if self.iso is None or self.iso <= 0:
            return None
        return f"ISO {self.iso}"

    @property
    def formatted_focal_length(self) -> Optional[str]:
        """Format focal length in millimeters (e.g. 85mm)."""
        if self.focal_length is None or not math.isfinite(self.focal_length) or self.focal_length <= 0.0:
            return None
        return f"{int(round(self.focal_length))}mm"

    @property
    def formatted_summary(self) -> str:
        """Concise optical exposure strip (R-LINUX-META-03).

        Omits missing values completely without 'Unknown' or 'N/A' placeholders.
        Returns empty string if all optical parameters are missing.
        """
        parts: List[str] = []
        if self.formatted_shutter_speed:
            parts.append(self.formatted_shutter_speed)
        if self.formatted_aperture:
            parts.append(self.formatted_aperture)
        if self.formatted_iso:
            parts.append(self.formatted_iso)
        if self.formatted_focal_length:
            parts.append(self.formatted_focal_length)
        return " · ".join(parts)


#: How far (score points) the best of the nine areas must be above the median area to be named.
AREA_STANDS_OUT: float = 5.0


@dataclass(frozen=True)
class QualityScores:
    """Photographic optical quality metrics (R-LINUX-SCORE-01 to R-LINUX-SCORE-04)."""
    sharpness: float
    noise: float
    highlight_clipping: float
    shadow_clipping: float
    raw_variance: Optional[float] = None
    category_override: Optional[SharpnessCategory] = field(default=None, repr=False, compare=False)
    blurry_threshold: float = field(default=35.0, repr=False, compare=False)
    sharp_threshold: float = field(default=70.0, repr=False, compare=False)
    #: Sharpness of the 3 x 3 areas of the photo, row by row (``scoring.evaluate_focus_grid``);
    #: None for scores made before the grid existed. ``sharpness`` itself is the centre's.
    grid: Optional[Tuple[float, ...]] = field(default=None, repr=False, compare=False)
    focus_category: SharpnessCategory = field(init=False)

    def __post_init__(self):
        cat = self.category_override or SharpnessCategory.from_score(
            self.sharpness,
            blurry_threshold=self.blurry_threshold,
            sharp_threshold=self.sharp_threshold,
        )
        object.__setattr__(self, "focus_category", cat)

    @property
    def sharpest_cell(self) -> Optional[int]:
        """Index (0..8, row by row) of the sharpest area, or None without a grid or when no area
        stands out: the best must beat the middle area (the median) by ``AREA_STANDS_OUT`` points,
        so a flat or evenly sharp photo points nowhere. The first wins a tie."""
        grid = self.grid
        if not grid:
            return None
        best = max(range(len(grid)), key=lambda i: (grid[i], -i))
        median = sorted(grid)[len(grid) // 2]
        return best if grid[best] - median >= AREA_STANDS_OUT else None

    @property
    def sharpest_area_score(self) -> float:
        """The best area's score, or the headline sharpness when there is no grid."""
        return max(self.grid) if self.grid else self.sharpness

    @property
    def formatted_sharpness(self) -> str:
        return f"{self.sharpness:.1f}"

    @property
    def formatted_noise(self) -> str:
        return f"{self.noise:.1f}"

    @property
    def formatted_highlight_clipping(self) -> str:
        return f"{self.highlight_clipping:.1f}%"

    @property
    def formatted_shadow_clipping(self) -> str:
        return f"{self.shadow_clipping:.1f}%"


@dataclass
class CandidatePhoto:
    """Represents a primary candidate image and its bound companion files."""
    primary_path: Path
    id: str = field(default_factory=lambda: str(uuid.uuid4()))
    companion_paths: List[Path] = field(default_factory=list)
    exif: Optional[ExposureMetadata] = None
    scores: Optional[QualityScores] = None
    status: PhotoStatus = PhotoStatus.CANDIDATE
    _file_size: Optional[int] = field(default=None, repr=False)
    #: Modification time (epoch seconds) of the primary file, read with its size while scanning;
    #: what "newest first" and "oldest first" order by. 0.0 when it could not be read.
    modified_at: float = field(default=0.0, repr=False)
    # Human-readable names for paths whose on-disk name differs, e.g. Google Drive mounted
    # through GVFS exposes files under opaque IDs ("1aW85w…") without an extension.
    display_names: Dict[Path, str] = field(default_factory=dict, repr=False)
    #: Copied to Selection/ and so decided (``[USER 2026-11-12]`` decision #29): the photo stays in
    #: the list, counts once under Selected, is not Remaining, and Move/Copy file nothing again.
    copied: bool = field(default=False, repr=False, compare=False)
    #: Where the copy went (its full path) and when, once known: the tooltip of the Copied mark.
    copied_to: Optional[str] = field(default=None, repr=False, compare=False)
    copied_at: Optional[float] = field(default=None, repr=False, compare=False)
    #: ``xmp:Rating`` of the sidecar, read with the metadata (decision #32); None when there is none.
    sidecar_rating: Optional[int] = field(default=None, repr=False, compare=False)
    #: True once the sidecar was looked at, so it is read once.
    sidecar_checked: bool = field(default=False, repr=False, compare=False)

    def name_of(self, path: Path) -> str:
        """User-facing filename of one of this candidate's files."""
        return self.display_names.get(path, path.name)

    @property
    def capture_time(self) -> Optional[float]:
        """When the shutter fired (EXIF), or None until the metadata is read or when the file has none."""
        return self.exif.captured_at if self.exif is not None else None

    @property
    def order_time(self) -> float:
        """What "newest first" and "oldest first" order by: the capture time, else the file time."""
        captured = self.capture_time
        return captured if captured is not None else self.modified_at

    @property
    def rating(self) -> Optional[int]:
        """The rating to show: the sidecar's, else the file's own; None when there is none."""
        embedded = self.exif.rating if self.exif is not None else None
        return self.sidecar_rating if self.sidecar_rating is not None else embedded

    @property
    def path(self) -> Path:
        """Primary path alias for candidate photo."""
        return self.primary_path

    @property
    def filename(self) -> str:
        return self.name_of(self.primary_path)

    @property
    def stem(self) -> str:
        return Path(self.filename).stem

    @property
    def extension(self) -> str:
        """Lower-case extension of the user-facing filename, without the dot."""
        return Path(self.filename).suffix.lstrip(".").lower()

    @property
    def all_paths(self) -> List[Path]:
        """All files associated with this candidate (primary + companions)."""
        return [self.primary_path] + [p for p in self.companion_paths if p.resolve() != self.primary_path.resolve()]

    @property
    def companion_path(self) -> Optional[Path]:
        """First non-primary companion path (e.g. JPEG pair or first companion)."""
        for p in self.companion_paths:
            if p.resolve() != self.primary_path.resolve():
                return p
        return None

    @property
    def sidecar_path(self) -> Optional[Path]:
        """Bound .xmp sidecar metadata file if present."""
        for p in self.companion_paths:
            if Path(self.name_of(p)).suffix.lower() == ".xmp":
                return p
        return None

    @property
    def file_size(self) -> int:
        """Byte size of the primary candidate file on disk."""
        if self._file_size is not None:
            return self._file_size
        try:
            self._file_size = self.primary_path.stat().st_size
            return self._file_size
        except OSError:
            return 0

    @file_size.setter
    def file_size(self, val: int) -> None:
        self._file_size = val


@dataclass
class CullingRecord:
    """Audit record capturing affected files for atomic undo (R-LINUX-CULL-06/07)."""
    photo_id: str
    action_type: CullingActionType
    original_primary_path: Path
    affected_paths: List[Tuple[Path, Path]]  # [(original_source, target_destination), ...]
    previous_status: PhotoStatus = PhotoStatus.CANDIDATE
    trash_info_paths: Dict[Path, Path] = field(default_factory=dict)  # {original_path: trashinfo_path}
    # Sources of a MOVE whose verified copy exists in `affected_paths` but which could not be
    # removed (read-only card). Empty for a complete operation; non-empty marks it partial.
    unremoved_sources: List[Path] = field(default_factory=list)
    # Destination members a failed rollback or cleanup left behind in `Selection/` (D-12): they are
    # in `affected_paths`, so undo moves them back (MOVE) or deletes them (COPY). Non-empty marks
    # the record partial; the operation itself did not complete.
    stranded: List[Path] = field(default_factory=list)
    # Members an undo found missing from the Selection (the user removed them): they are not
    # restored, and the undo says so instead of counting them as restored. Set by `undo_culling`.
    not_restored: List[Path] = field(default_factory=list)
    timestamp: float = field(default_factory=time.time)
    id: str = field(default_factory=lambda: str(uuid.uuid4()))
