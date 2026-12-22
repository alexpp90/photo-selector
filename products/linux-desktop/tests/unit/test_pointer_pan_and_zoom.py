"""Drag to pan and double-click to zoom in the 100 % view (plan 2.1's pointer part).

The geometry is pure (``ui/pan.py``); the gestures run on the real canvas under ``xvfb-run`` by
emitting the gesture signals, and one test drives a real pointer through the X server.
"""

import shutil
import subprocess
from unittest.mock import MagicMock

import pytest

from photo_selector_linux.ui import pan
from photo_selector_linux.ui import window as window_module

REAL = window_module.HAS_GI and not isinstance(window_module.Gtk, MagicMock)
real_only = pytest.mark.skipif(not REAL, reason="needs real Gtk under a display server")


def test_a_drag_moves_the_view_against_the_pointer_and_stops_at_the_photo_edge():
    assert pan.dragged_value(1000.0, 100.0, 0.0, 3000.0, 1000.0) == 900.0  # pulled right: view moves left
    assert pan.dragged_value(1000.0, -100.0, 0.0, 3000.0, 1000.0) == 1100.0
    assert pan.dragged_value(50.0, 500.0, 0.0, 3000.0, 1000.0) == 0.0  # not past the left edge
    assert pan.dragged_value(1900.0, -500.0, 0.0, 3000.0, 1000.0) == 2000.0  # nor the right one
    assert pan.dragged_value(0.0, 80.0, 0.0, 500.0, 1000.0) == 0.0  # photo smaller than the view


def test_the_pointer_position_is_found_in_the_fitted_photo_not_in_the_bars():
    # A 3:2 photo in a 1200 x 1000 area: 1200 x 800 shown, 100 px bars above and below.
    assert pan.pointer_focus(600, 500, 1200, 1000, 1.5) == pytest.approx((0.5, 0.5))
    assert pan.pointer_focus(0, 100, 1200, 1000, 1.5) == pytest.approx((0.0, 0.0))
    assert pan.pointer_focus(1200, 900, 1200, 1000, 1.5) == pytest.approx((1.0, 1.0))
    assert pan.pointer_focus(300, 10, 1200, 1000, 1.5) == pytest.approx((0.25, 0.0))  # in the bar: its edge
    # A tall photo in a wide area: bars left and right.
    assert pan.pointer_focus(600, 500, 1200, 1000, 0.5) == pytest.approx((0.5, 0.5))
    assert pan.pointer_focus(350, 0, 1200, 1000, 0.5) == pytest.approx((0.0, 0.0))
    assert pan.pointer_focus(5, 5, 0, 0, 1.5) == pan.CENTRE


@pytest.fixture
def zoomed(tmp_path):
    from PIL import Image

    import gtk_layout_probe as probe
    from photo_selector_linux.core.settings import SettingsStore
    probe.set_text_scale(1.0)

    root = tmp_path / "shoot"
    root.mkdir()
    for number in (1, 2, 3):
        Image.new("RGB", (3000, 2000), (number * 40, 90, 120)).save(root / f"DSC_000{number}.JPG")
    settings = SettingsStore(path=tmp_path / "settings.json", auto_load=False)
    settings.view_order = "natural"
    win = window_module.MainWindow(settings=settings)
    win.viewmodel.load_directory(root)
    assert probe.pump(until=lambda: len(win.viewmodel.candidates) == 3 and not win.viewmodel.is_scanning)
    probe.show_at(win, (1366, 768))
    yield win, probe
    win.destroy()
    probe.pump(0.1)


def _ranges(win):
    return [(v.get_hadjustment(), v.get_vadjustment()) for v in win.canvas_view.pan_group._views]


def _sized(win, panes):
    ranges = _ranges(win)
    return len(ranges) == panes and all(h.get_upper() > h.get_page_size() + 1 for h, _v in ranges)


def _controllers(widget, kind):
    found = widget.observe_controllers()
    return [c for c in (found.get_item(i) for i in range(found.get_n_items())) if isinstance(c, kind)]


def _drag_gesture(scrolled):
    from gi.repository import Gtk

    (gesture,) = [g for g in _controllers(scrolled, Gtk.GestureDrag) if g.get_name() == "pointer-pan"]
    return gesture


def _decoded(win, probe) -> bool:
    """Wait until the active photo is on screen: a double-click before that has nothing to zoom into."""
    def ready() -> bool:
        pictures = [w for w in probe.walk(win.canvas_view) if w.get_name() == "slot_current_image"]
        area = win.canvas_view._active_image_area
        return bool(pictures) and pictures[0].get_paintable() is not None and area.get_width() > 100
    return probe.pump(until=ready)


def _double_click_gesture(win):
    from gi.repository import Gtk

    (gesture,) = [
        g for g in _controllers(win.canvas_view._active_image_area, Gtk.GestureClick)
        if g.get_name() == "double-click-zoom"
    ]
    return gesture


@real_only
def test_dragging_the_zoomed_photo_pans_it_inside_its_edges(zoomed):
    win, probe = zoomed
    canvas = win.canvas_view
    canvas.toggle_zoom()
    assert probe.pump(until=lambda: _sized(win, 1))
    scrolled = canvas.pan_group._views[0]
    h, v = _ranges(win)[0]
    h0, v0 = h.get_value(), v.get_value()
    drag = _drag_gesture(scrolled)

    drag.emit("drag-begin", 300.0, 200.0)
    drag.emit("drag-update", -120.0, -60.0)  # the pointer pulls the photo left and up
    assert h.get_value() == pytest.approx(h0 + 120.0, abs=1)
    assert v.get_value() == pytest.approx(v0 + 60.0, abs=1)
    drag.emit("drag-update", -90000.0, -90000.0)  # far beyond the photo
    assert h.get_value() == pytest.approx(h.get_upper() - h.get_page_size(), abs=1)
    assert v.get_value() == pytest.approx(v.get_upper() - v.get_page_size(), abs=1)
    drag.emit("drag-update", 90000.0, 90000.0)
    assert (h.get_value(), v.get_value()) == (h.get_lower(), v.get_lower())
    assert win.viewmodel.current_index == 0  # a drag never navigates
    assert canvas.linked_pan == (0.0, 0.0)  # and it is the shared position now


@real_only
def test_a_small_wobble_is_not_a_drag_and_the_panes_of_2_up_follow_a_real_one(zoomed):
    win, probe = zoomed
    canvas = win.canvas_view
    win.viewmodel.set_comparison_mode(2)
    canvas.toggle_zoom()
    assert probe.pump(until=lambda: _sized(win, 1))
    assert canvas.request_neighbour_1to1(1) is True
    assert probe.pump(until=lambda: _sized(win, 2))
    (h1, _v1), (h2, _v2) = _ranges(win)
    start = h1.get_value()
    drag = _drag_gesture(canvas.pan_group._views[0])

    drag.emit("drag-begin", 10.0, 10.0)
    drag.emit("drag-update", 2.0, 1.0)  # under the drag threshold: a click that wobbled
    assert h1.get_value() == start
    drag.emit("drag-update", -150.0, 0.0)
    assert h1.get_value() == pytest.approx(start + 150.0, abs=1)
    assert h2.get_value() == pytest.approx(h1.get_value(), abs=4)  # the other pane moved with it


@real_only
def test_no_drag_is_attached_to_a_fitted_photo_and_the_view_does_not_move(zoomed):
    from gi.repository import Gtk

    win, probe = zoomed
    assert win.canvas_view.pan_group._views == []
    area = win.canvas_view._active_image_area
    assert [g for g in _controllers(area.get_child(), Gtk.GestureDrag) if g.get_name() == "pointer-pan"] == []


@real_only
def test_a_double_click_zooms_in_at_the_pointer_and_a_second_one_returns_to_fit(zoomed):
    win, probe = zoomed
    canvas = win.canvas_view
    assert _decoded(win, probe)
    area = canvas._active_image_area
    width, height = area.get_width(), area.get_height()
    click = _double_click_gesture(win)

    click.emit("released", 1, 5.0, 5.0)  # one click: nothing
    assert canvas.is_1to1_zoom is False

    click.emit("released", 2, width * 0.02, height * 0.02)  # the top left corner
    assert canvas.is_1to1_zoom is True
    assert probe.pump(until=lambda: _sized(win, 1))
    h, v = _ranges(win)[0]
    centre_h, centre_v = (h.get_upper() - h.get_page_size()) / 2, (v.get_upper() - v.get_page_size()) / 2
    assert h.get_value() < centre_h * 0.3 and v.get_value() < centre_v * 0.3  # opened near the corner, not the centre

    click = _double_click_gesture(win)  # the slots were rebuilt for the zoom
    click.emit("released", 2, 50.0, 50.0)
    assert canvas.is_1to1_zoom is False
    assert canvas.linked_pan == (0.5, 0.5)


@real_only
def test_a_double_click_on_the_bottom_right_zooms_into_that_corner(zoomed):
    win, probe = zoomed
    canvas = win.canvas_view
    assert _decoded(win, probe)
    area = canvas._active_image_area
    _double_click_gesture(win).emit("released", 2, area.get_width() * 0.98, area.get_height() * 0.98)
    assert probe.pump(until=lambda: _sized(win, 1))
    h, v = _ranges(win)[0]
    assert h.get_value() > (h.get_upper() - h.get_page_size()) * 0.7
    assert v.get_value() > (v.get_upper() - v.get_page_size()) * 0.7


@real_only
@pytest.mark.skipif(shutil.which("xdotool") is None, reason="needs xdotool to drive a real pointer")
def test_a_real_pointer_drag_pans_a_neighbour_without_making_it_active(zoomed):
    """Through the X server: press, move, release over the neighbour of 2-Up while zoomed."""
    import os

    if os.environ.get("PST_SHOW_GUI") == "1" or not os.environ.get("DISPLAY"):
        pytest.skip("needs a private X server")
    win, probe = zoomed
    canvas = win.canvas_view
    win.viewmodel.set_comparison_mode(2)
    canvas.toggle_zoom()
    assert probe.pump(until=lambda: _sized(win, 1))
    assert canvas.request_neighbour_1to1(1) is True
    assert probe.pump(until=lambda: _sized(win, 2))
    neighbour = canvas.pan_group._views[1]
    h2 = neighbour.get_hadjustment()
    start = h2.get_value()
    ok, point = neighbour.compute_point(win, __import__("gi").repository.Graphene.Point().init(40, 40))
    assert ok

    def xdo(*args):
        subprocess.run(["xdotool", *args], check=True, timeout=10)

    # Xvfb has no window manager: the window sits where its first map put it.
    out = subprocess.run(
        ["xdotool", "search", "--onlyvisible", "--name", ".*"], capture_output=True, text=True, timeout=10
    )
    assert out.returncode == 0
    geometry = subprocess.run(
        ["xdotool", "getwindowgeometry", "--shell", out.stdout.split()[-1]], capture_output=True, text=True, timeout=10
    ).stdout
    fields = dict(line.split("=") for line in geometry.split())
    x0, y0 = int(fields["X"]), int(fields["Y"])
    px, py = x0 + int(point.x), y0 + int(point.y)
    xdo("mousemove", str(px), str(py))
    probe.pump(0.1)
    xdo("mousedown", "1")
    probe.pump(0.1)
    for step in range(1, 9):
        xdo("mousemove", str(px - step * 20), str(py))
        probe.pump(0.05)
    xdo("mouseup", "1")
    probe.pump(0.2)

    assert h2.get_value() > start + 40  # the photo followed the pointer
    assert win.viewmodel.current_index == 0  # and the release was not a click on the neighbour
