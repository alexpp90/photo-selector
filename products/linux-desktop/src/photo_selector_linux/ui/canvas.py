"""Responsive culling canvas supporting 1-Up, 2-Up, and 3-Up Focus Mode.

Adheres to:
- R-LINUX-UI-03: Viewport Canvas Area Allocation (>85% of total window area)
- R-LINUX-UI-04: 1-Up Single View Mode
- R-LINUX-UI-05: 2-Up Side-by-Side Comparison Mode
- R-LINUX-UI-06: 3-Up Focus Mode (One-over-Two)
- R-LINUX-UI-07: BoundarySlotPane Indicators
- R-LINUX-UI-08: 1:1 Actual-Pixel Zoom Toggle
"""

from __future__ import annotations

from typing import Any, Callable, Dict, List, Optional, Tuple

try:
    import gi
    gi.require_version("Gtk", "4.0")
    from gi.repository import Gdk, Gtk
    HAS_GI = True
except (ImportError, ValueError):
    HAS_GI = False
    Gdk = Gtk = None

from photo_selector_linux.ui.boundary_slot import BoundarySlotPane
from photo_selector_linux.ui.info_hud import InfoHUD, build_copied_glyph
from photo_selector_linux.ui.canvas_states import build_state_hero, state_key
from photo_selector_linux.ui.layout import (
    Rect,
    FRAME_CHROME,
    can_fit_1to1_development,
    three_up_plan,
)
from photo_selector_linux.ui.pan import PanGroup, pointer_focus
from photo_selector_linux.ui.three_up_panel import ThreeUpPanel
from photo_selector_linux.ui.sharp_outline import HAS_GI as HAS_OUTLINE, cell_focus, sharpest_of
if HAS_OUTLINE:
    from photo_selector_linux.ui.sharp_outline import SharpAreaOutline
from photo_selector_linux.ui.photo_loader import PhotoTextureLoader
from photo_selector_linux.ui.styling import (
    get_candidate_companion_badges,
    get_slot_role_label,
)


ROLE_GLYPHS = {
    "PREVIOUS": ("go-previous-symbolic", "Previous photo"),
    "NEXT": ("go-next-symbolic", "Next photo"),
}


class CanvasView(Gtk.Box if HAS_GI else object):
    """Responsive culling canvas managing image viewports and comparison modes."""

    def __init__(self, viewmodel, loader=None):
        self.viewmodel = viewmodel
        self.is_1to1_zoom: bool = False
        self.hud_enabled: bool = True
        self.rendered_slots: List[Dict[str, Any]] = []
        self.viewport_width: int = 1440
        self.viewport_height: int = 810
        self.last_three_up_geometry: Optional[Tuple[Rect, Optional[Rect], Optional[Rect]]] = None
        self.three_up_layout_rects: Dict[str, Rect] = {}
        self.pan_group = PanGroup()
        #: Width / height of the active photo once known; the 3-Up split follows it.
        self._active_aspect: float = 1.5
        self.three_up_panel = None
        self._slot_photos: Dict[str, Any] = {}
        self._sharp_pills: Dict[str, Any] = {}
        self._neighbour_1to1_offset: Optional[int] = None
        self._last_index: int = getattr(viewmodel, "current_index", 0)
        self._last_mode: int = getattr(viewmodel, "comparison_mode", 1)
        self.last_prefetch_indices: List[int] = []
        self.hud = InfoHUD(viewmodel=self.viewmodel)
        #: The window wires these; the state cards call them (Open Folder…, Show in Files).
        self.open_folder_callback: Optional[Callable[[], None]] = None
        self.show_in_files_callback: Optional[Callable[[], None]] = None
        self.open_recent_callback: Optional[Callable[[Any], None]] = None
        self._hero_key: Optional[Tuple] = None
        self._active_image_area = None
        initial_max_mb = getattr(viewmodel, "cache_limit_mb", 512.0)
        initial_blurry = getattr(viewmodel, "blurry_threshold", 35.0)
        initial_sharp = getattr(viewmodel, "sharp_threshold", 70.0)
        if loader is not None:
            self.loader = loader
        else:
            self.loader = (
                PhotoTextureLoader(
                    max_mb=initial_max_mb,
                    blurry_threshold=initial_blurry,
                    sharp_threshold=initial_sharp,
                )
                if HAS_GI
                else None
            )
        self._loaded_folder = None

        if HAS_GI:
            super().__init__(orientation=Gtk.Orientation.VERTICAL)
            # The viewport takes keyboard focus once a folder is shown, so header buttons do not
            # hold it and swallow Space (R-LINUX-UI-08).
            self.set_focusable(True)
            self.set_hexpand(True)
            self.set_vexpand(True)
            self.add_css_class("studio-dark-surface")

            self.overlay = Gtk.Overlay()
            self.overlay.set_hexpand(True)
            self.overlay.set_vexpand(True)
            self.append(self.overlay)

            # Container for slot panes
            self.slots_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=12)
            self.slots_box.set_homogeneous(True)
            self.slots_box.set_hexpand(True)
            self.slots_box.set_vexpand(True)
            self.overlay.set_child(self.slots_box)

            # The Info HUD is re-parented into the active slot's image overlay on every render.

        self.viewmodel.connect("state-changed", self._on_state_changed)
        self._render_view()
        self._prefetch_neighbours()

    @property
    def linked_pan(self) -> Tuple[float, float]:
        """The shared 100 % position, 0..1 of each pane's scroll range (``ui/pan.py``)."""
        return self.pan_group.pan

    @linked_pan.setter
    def linked_pan(self, value: Tuple[float, float]) -> None:
        self.pan_group.pan = (float(value[0]), float(value[1]))

    @property
    def pan_offset(self) -> Tuple[float, float]:
        return self.linked_pan

    def pan_by(self, dx: int, dy: int) -> bool:
        """Shift+arrows (plan 2.1): move the 100 % view by 20 % of the viewport, all panes together.
        False when the view is not zoomed, so the key navigates instead."""
        if not self.is_1to1_zoom:
            return False
        return self.pan_group.step(dx, dy)

    def toggle_zoom(self, focus: Optional[Tuple[float, float]] = None) -> None:
        """Toggle 100% 1:1 pixel zoom across 1-Up, 2-Up, and 3-Up modes (Space) (R-LINUX-UI-08).

        ``focus`` (0..1 of the photo) is where a double-click zooms in; without it the view opens
        on the sharpest area the score found, else the centre.
        """
        self.is_1to1_zoom = not self.is_1to1_zoom
        if self.is_1to1_zoom:
            # 100 % opens on the sharpest area the score found, else the centre (plan 2.1, 2.3b).
            photo = self.viewmodel.current_photo
            cell = photo.scores.sharpest_cell if photo is not None and photo.scores is not None else None
            self.pan_group.focus = focus if focus is not None else (cell_focus(cell) if cell is not None else None)
        if not self.is_1to1_zoom:
            self._neighbour_1to1_offset = None
            self.pan_group.reset()
            if self.loader is not None:
                self.loader.evict_full_resolution()
        self._render_view()

    def reset_zoom(self) -> None:
        """Reset zoom back to fit-to-window and reclaim full-res buffers (Escape) (R-LINUX-CACHE-03)."""
        if self.is_1to1_zoom:
            self.is_1to1_zoom = False
            self._neighbour_1to1_offset = None
            self.pan_group.reset()
            if self.loader is not None:
                self.loader.evict_full_resolution()
            self._render_view()

    def set_linked_pan(self, pan_x: float, pan_y: float) -> None:
        """Synchronize normalized (0.0..1.0) pan offsets across panes in 1:1 mode (U-07b)."""
        cx = max(0.0, min(1.0, float(pan_x)))
        cy = max(0.0, min(1.0, float(pan_y)))
        self.pan_group.set_pan(cx, cy)
        for slot in self.rendered_slots:
            if slot.get("type") == "photo":
                slot["pan_offset"] = self.linked_pan

    def request_neighbour_1to1(
        self,
        slot_offset: int,
        width: int = 6000,
        height: int = 4000,
    ) -> bool:
        """Develop a 3-Up neighbour (-1 or +1) at 1:1 on demand within memory budget (U-07b).

        Ensures at most two full-resolution 1:1 panes (active top + one neighbour) are held at once.
        """
        if not self.is_1to1_zoom or slot_offset not in (-1, 1):
            return False
        candidates = self.viewmodel.candidates
        idx = self.viewmodel.current_index
        target_idx = idx + slot_offset
        if not (0 <= target_idx < len(candidates)):
            return False

        cache_max_bytes = (
            self.loader.cache.max_bytes
            if self.loader is not None
            else int(getattr(self.viewmodel, "cache_limit_mb", 512.0) * 1024 * 1024)
        )
        # Active top pane occupies 1 slot; if another neighbour had 1:1, evict it first so active_1to1_count == 1.
        if self._neighbour_1to1_offset is not None and self._neighbour_1to1_offset != slot_offset:
            self._neighbour_1to1_offset = None
            if self.loader is not None and 0 <= idx < len(candidates):
                self.loader.evict_full_resolution({candidates[idx].primary_path})

        active_count = 1 if self._neighbour_1to1_offset is None else 2
        if self._neighbour_1to1_offset != slot_offset and not can_fit_1to1_development(
            width=width,
            height=height,
            cache_max_bytes=cache_max_bytes,
            active_1to1_count=active_count,
        ):
            return False

        self._neighbour_1to1_offset = slot_offset
        if self.loader is not None and 0 <= idx < len(candidates):
            keep = {candidates[idx].primary_path, candidates[target_idx].primary_path}
            self.loader.evict_full_resolution(keep)
        self._render_view()
        return True

    def toggle_hud(self) -> None:
        """Toggle floating Info HUD visibility (I) (R-LINUX-UI-09)."""
        self.hud_enabled = not self.hud_enabled
        if hasattr(self, "hud"):
            self.hud.set_hud_enabled(self.hud_enabled)
        self._apply_footer_visibility()

    def _apply_footer_visibility(self) -> None:
        """The info card names the file and its score; the active caption says it only while the
        card is off (one place per fact)."""
        outline = getattr(self, "_active_outline", None)
        if outline is not None and self.viewmodel.current_photo is not None:
            self._sync_outline(outline, self.viewmodel.current_photo)
        footer = getattr(self, "_active_footer", None)
        if footer is not None:
            # Opacity, not visibility: the photo keeps the same size with the card on and off.
            footer.set_opacity(0.0 if self.hud_enabled else 1.0)

    def _on_state_changed(self, vm) -> None:
        if self.loader is not None:
            self.loader.set_limit_mb(getattr(vm, "cache_limit_mb", 512.0))
            self.loader.blurry_threshold = float(getattr(vm, "blurry_threshold", 35.0))
            self.loader.sharp_threshold = float(getattr(vm, "sharp_threshold", 70.0))

        if vm.current_folder != self._loaded_folder:
            # A new folder invalidates every decoded texture of the previous one.
            self._loaded_folder = vm.current_folder
            self._last_index = 0
            self._neighbour_1to1_offset = None
            if self.loader is not None:
                self.loader.clear()
        elif vm.comparison_mode != self._last_mode or vm.current_index != self._last_index:
            self._neighbour_1to1_offset = None
            if self.loader is not None:
                if self.is_1to1_zoom and vm.current_photo is not None:
                    self.loader.evict_full_resolution({vm.current_photo.primary_path})
                else:
                    self.loader.evict_full_resolution()

        self._last_mode = vm.comparison_mode
        self._render_view()
        self._prefetch_neighbours()

    def _prefetch_neighbours(self) -> None:
        """Prefetch asymmetric sliding window: [i-2..i+3] forward, [i-3..i+2] backward (R-LINUX-CACHE-02)."""
        candidates = self.viewmodel.candidates
        count = len(candidates)
        if count == 0:
            self.last_prefetch_indices = []
            self._last_index = 0
            return

        idx = max(0, min(count - 1, self.viewmodel.current_index))
        moving_forward = idx >= self._last_index
        if moving_forward:
            start = max(0, idx - 2)
            stop = min(count, idx + 4)
        else:
            start = max(0, idx - 3)
            stop = min(count, idx + 3)

        self.last_prefetch_indices = list(range(start, stop))
        self._last_index = idx

        if self.loader is not None:
            keep_paths = [candidates[i].primary_path for i in self.last_prefetch_indices]
            self.loader.evict_outside_window(keep_paths)
            for i in self.last_prefetch_indices:
                if i != idx:
                    self.loader.prefetch(candidates[i])

    def _build_slot_descriptor(
        self,
        candidate,
        is_active: bool,
        slot_offset: int,
        allow_1to1: bool = False,
        position: Optional[str] = None,
        rect: Optional[Rect] = None,
    ) -> Dict[str, Any]:
        role = get_slot_role_label(
            self.viewmodel.comparison_mode,
            slot_offset,
            is_active=is_active,
        )
        badges = get_candidate_companion_badges(candidate)
        desc: Dict[str, Any] = {
            "type": "photo",
            "role": role,
            "is_active": is_active,
            "slot_offset": slot_offset,
            "filename": candidate.filename,
            "badges": badges,
            "zoom_1to1": allow_1to1,
            "pan_offset": self.linked_pan,
            "css_classes": ["card-pane", "accent-border"] if is_active else ["card-pane", "card-pane-inactive"],
        }
        if position is not None:
            desc["position"] = position
        if rect is not None:
            desc["rect"] = rect
        return desc

    def _detach_hud(self) -> None:
        """Unparent the single HUD from the slot that held it before slots are rebuilt."""
        parent = self.hud.get_parent()
        if parent is not None:
            parent.remove_overlay(self.hud)
        self._active_image_area = None

    def _attach_hud(self) -> None:
        """Anchor the HUD inside the active slot's image area (R-LINUX-UI-09)."""
        if self._active_image_area is not None:
            self._active_image_area.add_overlay(self.hud)

    def _render_view(self) -> None:
        mode = self.viewmodel.comparison_mode
        candidates = self.viewmodel.candidates
        idx = self.viewmodel.current_index
        count = len(candidates)
        self.rendered_slots = []

        if count == 0 or self.viewmodel.canvas_state != "photos":
            self.hud.update_photo(None)
            if HAS_GI:
                key = state_key(self.viewmodel)
                if key == self._hero_key and self.slots_box.get_first_child() is not None:
                    return  # nothing about the state changed: keep the card (and its spinner) as is
                self._hero_key = key
                self._detach_hud()
                while child := self.slots_box.get_first_child():
                    self.slots_box.remove(child)
                self.slots_box.append(self._create_empty_state())
            return
        self._hero_key = None

        self.hud.update_photo(candidates[idx])

        if mode == 1:
            self.slots_box.set_homogeneous(True) if HAS_GI else None
            desc = self._build_slot_descriptor(
                candidates[idx],
                is_active=True,
                slot_offset=0,
                allow_1to1=self.is_1to1_zoom,
            )
            self.rendered_slots.append(desc)
        elif mode == 2:
            self.slots_box.set_homogeneous(True) if HAS_GI else None
            self.rendered_slots.append(
                self._build_slot_descriptor(
                    candidates[idx],
                    is_active=True,
                    slot_offset=0,
                    allow_1to1=self.is_1to1_zoom,
                )
            )
            if idx + 1 < count:
                self.rendered_slots.append(
                    self._build_slot_descriptor(
                        candidates[idx + 1],
                        is_active=False,
                        slot_offset=1,
                        allow_1to1=self.is_1to1_zoom and self._neighbour_1to1_offset == 1,
                    )
                )
            else:
                self.rendered_slots.append({"type": "boundary", "slot_type": "last"})
        elif mode == 3:
            plan = three_up_plan(
                self.viewport_width, self.viewport_height, self._active_aspect, int(idx > 0) + int(idx < count - 1)
            )
            top_rect = plan.top_picture
            bl_rect = plan.neighbour_pictures[0] if idx > 0 else None
            br_rect = plan.neighbour_pictures[-1] if idx < count - 1 else None
            self.last_three_up_geometry = (top_rect, bl_rect, br_rect)
            self.three_up_layout_rects = {
                "top": top_rect,
                "bottom_left": bl_rect,
                "bottom_right": br_rect,
            }

            if idx > 0:
                self.rendered_slots.append(
                    self._build_slot_descriptor(
                        candidates[idx - 1],
                        is_active=False,
                        slot_offset=-1,
                        allow_1to1=self.is_1to1_zoom and self._neighbour_1to1_offset == -1,
                        position="bottom-left",
                        rect=bl_rect,
                    )
                )

            self.rendered_slots.append(
                self._build_slot_descriptor(
                    candidates[idx],
                    is_active=True,
                    slot_offset=0,
                    allow_1to1=self.is_1to1_zoom,
                    position="top",
                    rect=top_rect,
                )
            )

            if idx < count - 1:
                self.rendered_slots.append(
                    self._build_slot_descriptor(
                        candidates[idx + 1],
                        is_active=False,
                        slot_offset=1,
                        allow_1to1=self.is_1to1_zoom and self._neighbour_1to1_offset == 1,
                        position="bottom-right",
                        rect=br_rect,
                    )
                )
            # A missing first or last photo has no slot: nothing is drawn for it (decision #30).

        if not HAS_GI:
            return

        # Clear existing GTK slot children
        self.pan_group.clear()
        self._slot_photos, self._sharp_pills = {}, {}
        self._detach_hud()
        while child := self.slots_box.get_first_child():
            self.slots_box.remove(child)

        if mode == 1:
            slot = self._create_photo_slot(
                candidates[idx],
                is_active=True,
                slot_offset=0,
                allow_1to1=self.is_1to1_zoom,
            )
            self.slots_box.append(slot)

        elif mode == 2:
            champ_slot = self._create_photo_slot(
                candidates[idx],
                is_active=True,
                slot_offset=0,
                allow_1to1=self.is_1to1_zoom,
            )
            self.slots_box.append(champ_slot)

            if idx + 1 < count:
                challenger_slot = self._create_photo_slot(
                    candidates[idx + 1],
                    is_active=False,
                    slot_offset=1,
                    allow_1to1=self.is_1to1_zoom and self._neighbour_1to1_offset == 1,
                )
                self.slots_box.append(challenger_slot)
            else:
                end_slot = BoundarySlotPane(slot_type="last")
                end_slot.set_name("slot_next")
                self.slots_box.append(end_slot)

        elif mode == 3:
            # One over two (UD-4, decision #30): the solver (``layout.three_up_plan``) sets the split
            # from the real canvas size; a missing first or last photo has no frame at all.
            top_slot = self._create_photo_slot(
                candidates[idx],
                is_active=True,
                slot_offset=0,
                allow_1to1=self.is_1to1_zoom,
            )
            neighbour_slots = []
            if idx > 0:
                neighbour_slots.append(self._create_photo_slot(
                    candidates[idx - 1],
                    is_active=False,
                    slot_offset=-1,
                    allow_1to1=self.is_1to1_zoom and self._neighbour_1to1_offset == -1,
                ))
            if idx < count - 1:
                neighbour_slots.append(self._create_photo_slot(
                    candidates[idx + 1],
                    is_active=False,
                    slot_offset=1,
                    allow_1to1=self.is_1to1_zoom and self._neighbour_1to1_offset == 1,
                ))
            panel = ThreeUpPanel()
            panel.set_name("three_up_panel")
            panel.set_aspect(self._active_aspect)
            panel.top_floor = self._active_frame_floor
            panel.set_frames(top_slot, neighbour_slots)
            self.three_up_panel = panel
            self.slots_box.append(panel)

        self._attach_hud()

    def set_state_card_actions(self, open_folder, show_in_files, open_recent=None) -> None:
        """Wire the buttons of the state cards and redraw a card that was built without them."""
        self.open_folder_callback = open_folder
        self.show_in_files_callback = show_in_files
        self.open_recent_callback = open_recent
        self._hero_key = None
        if not self.viewmodel.candidates:
            self._render_view()

    def _create_empty_state(self):
        """The hero of the current state (start, reading, nothing to cull, done)."""
        return build_state_hero(
            self.viewmodel,
            on_open_folder=self.open_folder_callback,
            on_show_in_files=self.show_in_files_callback,
            on_open_recent=self.open_recent_callback,
        )

    def _create_photo_slot(
        self,
        candidate,
        is_active: bool = False,
        slot_offset: int = 0,
        allow_1to1: bool = False,
    ):
        desc = self._build_slot_descriptor(
            candidate,
            is_active=is_active,
            slot_offset=slot_offset,
            allow_1to1=allow_1to1,
        )
        frame = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=4)
        slot_name = (
            "slot_previous" if slot_offset < 0 else "slot_current" if slot_offset == 0 else "slot_next"
        )
        frame.set_name(slot_name)
        for cls_name in desc["css_classes"]:
            frame.add_css_class(cls_name)

        # Header badge row (Role pill + 1:1 Zoom pill + Companion badges)
        badge_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        badge_box.set_halign(Gtk.Align.CENTER)

        if candidate.copied and self.viewmodel.comparison_mode != 1:  # the 1-Up card carries it
            badge_box.append(build_copied_glyph(candidate))

        if self.viewmodel.comparison_mode != 1:  # in 1-Up the only photo is the active one: no pill
            badge_box.append(self._role_pill(desc["role"], is_active))

        if allow_1to1:
            zoom_pill = Gtk.Label(label="1:1 PIXEL ZOOM")
            zoom_pill.add_css_class("zoom-indicator-pill")
            badge_box.append(zoom_pill)

        for badge_text, badge_css in desc["badges"]:
            comp_pill = Gtk.Label(label=badge_text)
            comp_pill.add_css_class(badge_css)
            badge_box.append(comp_pill)

        # "Sharpest" marks the sharpest of the frames on screen (plan 2.3c); shown once scores are in.
        if self.viewmodel.comparison_mode != 1:
            sharp_pill = Gtk.Label(label="Sharpest")
            sharp_pill.set_name(f"{slot_name}_sharpest")
            sharp_pill.add_css_class("sharpest-pill")
            sharp_pill.set_tooltip_text("Sharpest area of the photos on screen")
            sharp_pill.set_visible(False)
            badge_box.append(sharp_pill)
            self._sharp_pills[candidate.id] = sharp_pill
        self._slot_photos[candidate.id] = candidate

        frame.append(badge_box)

        # Image view — decoded off the main loop (RAW via its embedded preview)
        picture = Gtk.Picture()
        picture.set_hexpand(True)
        picture.set_vexpand(True)
        picture.set_can_shrink(True)
        picture.set_keep_aspect_ratio(True)
        picture.set_name(f"{slot_name}_image")

        image_area = Gtk.Overlay()
        image_area.set_hexpand(True)
        image_area.set_vexpand(True)
        if is_active:
            self._active_image_area = image_area
        status = Gtk.Spinner()
        status.set_halign(Gtk.Align.CENTER)
        status.set_valign(Gtk.Align.CENTER)
        status.set_size_request(32, 32)
        status.start()
        image_area.add_overlay(status)
        outline = None
        if is_active and not allow_1to1 and HAS_OUTLINE:
            outline = SharpAreaOutline()
            image_area.add_overlay(outline)
            self._active_outline = outline

        if allow_1to1:
            scrolled = Gtk.ScrolledWindow()
            scrolled.set_hexpand(True)
            scrolled.set_vexpand(True)
            picture.set_can_shrink(False)
            scrolled.set_child(picture)
            image_area.set_child(scrolled)
            self.pan_group.add(scrolled, is_active)
            self._make_draggable(scrolled)
        else:
            image_area.set_child(picture)
        if is_active:
            self._make_double_click_zoom(image_area, picture)
        frame.append(image_area)

        # Footer row: File name label + compact score badge (if computed)
        footer_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        footer_box.set_halign(Gtk.Align.CENTER)

        lbl = Gtk.Label(label=candidate.filename)
        lbl.set_ellipsize(3)  # PANGO_ELLIPSIZE_MIDDLE
        lbl.set_max_width_chars(36)
        lbl.add_css_class("optical-strip-secondary")
        footer_box.append(lbl)

        self._append_score_badge(footer_box, candidate)
        frame.append(footer_box)
        if slot_offset != 0:
            self._make_frame_clickable(frame, slot_offset)
        if is_active:
            self._active_footer = footer_box
            self._apply_footer_visibility()

        self.loader.request(
            candidate,
            lambda texture: self._on_texture_ready(
                candidate, picture, image_area, status, footer_box, texture, outline
            ),
            full_size=allow_1to1,
        )

        return frame

    def _make_draggable(self, scrolled) -> None:
        """Drag the zoomed photo with the pointer (mouse or touchpad button 1); the panes of 2-Up
        and 3-Up follow, and the view stops at the photo's edge.

        The sequence is claimed only once the pointer has moved past the drag threshold, so a plain
        click still reaches the neighbour's click-to-activate gesture. A touchscreen is left to the
        scrolled window's own kinetic scrolling (two movers would double the distance).
        """
        drag = Gtk.GestureDrag()
        drag.set_name("pointer-pan")  # the scrolled window has drag gestures of its own
        drag.set_button(1)
        scrolled.set_cursor_from_name("grab")
        moving = {"on": False, "claimed": False}

        def begin(gesture, _x, _y) -> None:
            device = gesture.get_device()
            touch = device is not None and device.get_source() == Gdk.InputSource.TOUCHSCREEN
            moving["claimed"] = False
            moving["on"] = not touch and self.is_1to1_zoom and self.pan_group.drag_begin()

        def update(gesture, dx, dy) -> None:
            if not moving["on"]:
                return
            if not moving["claimed"]:
                threshold = Gtk.Settings.get_default().get_property("gtk-dnd-drag-threshold")
                if abs(dx) < threshold and abs(dy) < threshold:
                    return
                moving["claimed"] = True
                gesture.set_state(Gtk.EventSequenceState.CLAIMED)
            self.pan_group.drag_to(dx, dy)

        drag.connect("drag-begin", begin)
        drag.connect("drag-update", update)
        scrolled.add_controller(drag)

    def _make_double_click_zoom(self, image_area, picture) -> None:
        """Double-click the active photo: zoom to 100 % at the pointer, or back to Fit when zoomed."""
        click = Gtk.GestureClick()
        click.set_name("double-click-zoom")
        click.set_button(1)

        def released(_gesture, n_press, x, y) -> None:
            if n_press != 2:
                return
            if self.is_1to1_zoom:
                self.reset_zoom()
                return
            paintable = picture.get_paintable()
            width = paintable.get_intrinsic_width() if paintable is not None else 0
            height = paintable.get_intrinsic_height() if paintable is not None else 0
            if width <= 0 or height <= 0:
                return  # nothing decoded yet: there is no photo under the pointer to zoom into
            self.toggle_zoom(
                focus=pointer_focus(x, y, image_area.get_width(), image_area.get_height(), width / height)
            )

        click.connect("released", released)
        image_area.add_controller(click)

    def _make_frame_clickable(self, frame, slot_offset: int) -> None:
        """Click a neighbour to make it the active photo (plan 2.6)."""
        click = Gtk.GestureClick()
        click.connect(
            "released",
            lambda _g, _n, _x, _y: self.viewmodel.nav_previous() if slot_offset < 0 else self.viewmodel.nav_next(),
        )
        frame.add_controller(click)
        frame.set_cursor_from_name("pointer")

    @staticmethod
    def _role_pill(role: str, is_active: bool):
        """ACTIVE is a word; PREVIOUS and NEXT are arrows, never the letters P/N that read as keys.

        [USER 2026-11-12] decision #33 (3): the glyph is ``go-previous-symbolic`` / ``go-next-symbolic``
        with the spoken name "Previous photo" / "Next photo".
        """
        if is_active or role not in ROLE_GLYPHS:
            pill = Gtk.Label(label=role)
            pill.add_css_class("active-pill" if is_active else "slot-role-pill")
            return pill
        icon, spoken = ROLE_GLYPHS[role]
        pill = Gtk.Image.new_from_icon_name(icon)
        pill.set_pixel_size(16)
        pill.add_css_class("slot-role-pill")
        pill.set_tooltip_text(spoken)
        pill.update_property([Gtk.AccessibleProperty.LABEL], [spoken])
        return pill

    @staticmethod
    def _append_score_badge(footer_box, candidate) -> None:
        """Compact focus score pill; scores are computed during the first decode."""
        if candidate.scores is None or footer_box.has_css_class("has-score-badge"):
            return
        cat = candidate.scores.focus_category.value
        score_pill = Gtk.Label(label=f"{candidate.scores.formatted_sharpness}")
        score_pill.add_css_class(f"score-badge-{cat}")
        footer_box.append(score_pill)
        footer_box.add_css_class("has-score-badge")

    def _active_frame_floor(self) -> int:
        """The least height the active frame needs for the info card inside it (3-Up's smallest window)."""
        if not self.hud_enabled or not self.hud.get_visible():
            return 0
        return self.hud.measure(Gtk.Orientation.VERTICAL, -1).natural + FRAME_CHROME + 16

    def _sync_outline(self, outline, candidate) -> None:
        """The outline of the sharpest area shows with the info card, once the photo has a grid."""
        if outline is None:
            return
        scores = candidate.scores
        cell = scores.sharpest_cell if scores is not None else None
        outline.set_area(cell)
        outline.set_visible(self.hud_enabled and cell is not None)

    def _refresh_sharpest_marks(self) -> None:
        winner = sharpest_of(list(self._slot_photos.values()))
        for photo_id, pill in self._sharp_pills.items():
            pill.set_visible(winner is not None and winner.id == photo_id)

    def _on_texture_ready(self, candidate, picture, image_area, status, footer_box, texture, outline=None) -> None:
        status.stop()
        image_area.remove_overlay(status)
        if texture is not None:
            picture.set_paintable(texture)
        else:
            unavailable = Gtk.Label(label=f"Cannot display {candidate.filename}")
            unavailable.add_css_class("optical-strip-secondary")
            unavailable.set_halign(Gtk.Align.CENTER)
            unavailable.set_valign(Gtk.Align.CENTER)
            image_area.add_overlay(unavailable)
        self._append_score_badge(footer_box, candidate)
        if texture is not None and outline is not None and texture.get_height() > 0:
            outline.set_area(None, texture.get_width() / texture.get_height())
            self._active_aspect = texture.get_width() / texture.get_height()
            if self.three_up_panel is not None and self.viewmodel.comparison_mode == 3:
                self.three_up_panel.set_aspect(self._active_aspect)
        self._sync_outline(outline, candidate)
        self._refresh_sharpest_marks()
        # EXIF and scores come with the first decode; refresh the HUD once they are known.
        if candidate is self.viewmodel.current_photo:
            self.hud.update_photo(candidate)
            if self.three_up_panel is not None and self.viewmodel.comparison_mode == 3:
                self.three_up_panel.queue_resize()  # the card grew (score, sharpest area, burst)
