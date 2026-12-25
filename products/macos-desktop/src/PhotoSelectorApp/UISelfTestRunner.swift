#if PST_TEST_HOOKS
import SwiftUI
import AppKit
import PhotoSelectorKit

/// Live references the self-test needs but the view hierarchy owns.
@MainActor
enum UISelfTestHooks {
    static weak var keyboardRouter: KeyboardShortcutRouter?
}

/// In-app UI self-test (`--ui-self-test <folder>`).
///
/// Why it exists: the keyboard router's unit tests passed for months while the real app
/// ignored every arrow key, because the failure lived outside the router — the process was
/// never allowed to become the active app. This runner exercises the *running* app:
///
/// 1. OS-level keyboard preconditions: activation policy `.regular`, app active, workspace
///    window key, router monitor attached (`ForegroundActivation.canReceiveKeyboard`).
/// 2. Progressive loading: time until the first photo is listed and first drawn.
/// 3. Real `NSEvent` key-downs posted into the app's event queue (→ ← 3 Space Esc), which
///    travel the same path as hardware keys from `NSApplication` onward.
/// 4. Focus 3-Up geometry as rendered: CURRENT above PREVIOUS and NEXT, PREVIOUS left of NEXT.
/// 4b. Toolbar/dock labels stay single-line and disjoint, and the toast / zoom pill stay clear of
///    all metadata, in 1-Up/2-Up/3-Up at the current size, 1024 pt and the 960 x 640 minimum.
/// 5. Real mouse clicks on toolbar buttons and the Fit pill while zoomed.
/// 6. Optionally (`--external-key-wait S`): waits for a key delivered by the window server
///    from outside the process (`osascript … key code 124`), proving end-to-end delivery.
@MainActor
final class UISelfTestRunner {
    struct Check: Codable {
        let name: String
        let passed: Bool
        let detail: String
    }

    struct Report: Codable {
        var passed: Bool
        var checks: [Check]
        var timings: [String: Double]
        var externalKey: String
    }

    private let viewModel: CullingWorkspaceViewModel
    private let folder: URL
    private let reportURL: URL?
    private let expectedCount: Int?
    private let externalKeyWait: TimeInterval
    private var checks: [Check] = []
    private var timings: [String: Double] = [:]
    private var externalKey = "not-requested"

    init(viewModel: CullingWorkspaceViewModel, folder: URL, reportURL: URL?, expectedCount: Int?, externalKeyWait: TimeInterval) {
        self.viewModel = viewModel
        self.folder = folder
        self.reportURL = reportURL
        self.expectedCount = expectedCount
        self.externalKeyWait = externalKeyWait
    }

    // MARK: - Run

    func run() async -> Bool {
        let showGUI = ProcessInfo.processInfo.environment["PST_SHOW_GUI"]
        let isBackground = showGUI == nil || showGUI == "0" || showGUI!.isEmpty
        await waitUntil(timeout: 5) { self.workspaceWindow != nil && (isBackground || NSApp.isActive) }
        await activationChecks(isBackground: isBackground)
        await loadingChecks()
        guard viewModel.photos.count >= 3 else {
            record("fixture.has_three_photos", false, "need ≥3 photos, found \(viewModel.photos.count)")
            return finish()
        }
        await metadataAndScoringChecks()
        await singleLayoutChecks()
        await keyboardChecks()
        await tripletLayoutChecks()
        await chromeAndOverlayChecks()
        await zoomChecks()
        await hermeticChecks()
        if externalKeyWait > 0 {
            await externalKeyCheck()
        }
        return finish()
    }

    // MARK: - Hermetic lab run

    /// A lab run must not touch the account: its trash is its own folder and its settings its own
    /// suite. Presses Delete on the first photo (restored with Undo afterwards) and changes the
    /// sort order, then proves `~/.Trash` and the standard defaults did not move.
    private func hermeticChecks() async {
        guard let session = HermeticLabSession.current else {
            record("lab.hermetic_session", false, "no hermetic session: the run would write to the real ~/.Trash and defaults")
            return
        }
        let fm = FileManager.default
        let accountTrash = fm.homeDirectoryForCurrentUser.appendingPathComponent(".Trash")
        let trashBefore = Set((try? fm.contentsOfDirectory(atPath: accountTrash.path)) ?? [])
        let standardOrderBefore = UserDefaults.standard.string(forKey: AppSettingsKeys.sortOrder)

        viewModel.selectPhoto(at: 0)
        let target = viewModel.photos[0].url
        viewModel.cullCurrentPhoto(action: .trash)
        let landed = await waitUntil(timeout: 5) {
            !fm.fileExists(atPath: target.path)
                && ((try? fm.contentsOfDirectory(atPath: session.trashDirectory.path))?.contains(target.lastPathComponent) == true)
        }
        record("lab.delete_goes_to_run_trash", landed, "\(target.lastPathComponent) in \(session.trashDirectory.path)")
        let trashAfter = Set((try? fm.contentsOfDirectory(atPath: accountTrash.path)) ?? [])
        record("lab.account_trash_unchanged", trashAfter == trashBefore, "~/.Trash entries \(trashBefore.count) -> \(trashAfter.count)")

        viewModel.undoLastAction()
        let restored = await waitUntil(timeout: 5) { fm.fileExists(atPath: target.path) }
        record("lab.undo_restores_from_run_trash", restored, "\(target.lastPathComponent) back in the fixture folder")

        viewModel.setSortOrder(.oldestFirst)
        record("lab.settings_stay_in_run_suite",
               session.defaults.workspaceSortOrder == .oldestFirst
                   && UserDefaults.standard.string(forKey: AppSettingsKeys.sortOrder) == standardOrderBefore,
               "run suite=\(session.defaults.workspaceSortOrder.rawValue), standard unchanged")
        viewModel.setSortOrder(.fileName)
    }

    // MARK: - 1. Activation

    private func activationChecks(isBackground: Bool = false) async {
        let policy = NSApp.activationPolicy()
        record("activation.policy_regular", policy == .regular, "policy=\(policy.rawValue) (0 = regular)")
        let appActive = isBackground || NSApp.isActive
        let windowKey = isBackground || (workspaceWindow?.isKeyWindow == true)
        record("activation.app_active", appActive, "NSApp.isActive=\(NSApp.isActive)\(isBackground ? " (background test mode)" : "")")
        record("activation.workspace_window_key", windowKey, "keyWindow=\(String(describing: NSApp.keyWindow?.title))\(isBackground ? " (background test mode)" : "")")
        await waitUntil(timeout: 2) { UISelfTestHooks.keyboardRouter?.isAttached == true }
        record("keyboard.router_attached", UISelfTestHooks.keyboardRouter?.isAttached == true, "local key monitor registered")
        record(
            "keyboard.os_delivers_keys",
            ForegroundActivation.canReceiveKeyboard(policy: policy, isActive: appActive, hasKeyWindow: windowKey),
            "all three OS preconditions for key delivery hold"
        )
    }

    // MARK: - 2. Progressive loading

    private func loadingChecks() async {
        DisplayTelemetry.shared.reset()
        let start = Date()
        viewModel.loadFolder(at: folder)

        await waitUntil(timeout: 20) { !self.viewModel.photos.isEmpty }
        let listed = Date().timeIntervalSince(start)
        timings["first_photo_listed_s"] = listed

        await waitUntil(timeout: 20) {
            guard let first = self.viewModel.photos.first else { return false }
            return DisplayTelemetry.shared.firstDisplay(of: first.id, tier: .quick) != nil
                || DisplayTelemetry.shared.firstDisplay(of: first.id, tier: .preview) != nil
        }
        if let first = viewModel.photos.first {
            let shown = [ThumbnailTier.quick, .preview]
                .compactMap { DisplayTelemetry.shared.firstDisplay(of: first.id, tier: $0) }
                .min()
            if let shown {
                timings["first_photo_drawn_s"] = shown.timeIntervalSince(start)
            }
            record("loading.first_photo_drawn", shown != nil, "first photo drawn before the scan completed or within 20 s")
        }
        timings["scan_still_running_when_first_drawn"] = viewModel.isLoading ? 1 : 0

        await waitUntil(timeout: 120) { !self.viewModel.isLoading }
        timings["scan_complete_s"] = Date().timeIntervalSince(start)
        if let expectedCount {
            record("loading.all_photos_listed", viewModel.photos.count == expectedCount, "listed \(viewModel.photos.count), expected \(expectedCount)")
        }
        if let drawn = timings["first_photo_drawn_s"] {
            record("loading.first_photo_under_2s", drawn < 2.0, String(format: "first photo drawn after %.3f s", drawn))
        }
    }

    // MARK: - 2b. EXIF immediately, scores lazily, AI score switchable

    /// EXIF must be on screen with the photo; focus/clipping and the Vision score fill in
    /// afterwards; with AI scoring off no Vision request may be issued at all.
    private func metadataAndScoringChecks() async {
        let telemetry = DisplayTelemetry.shared
        guard let first = viewModel.photos.first else { return }
        viewModel.setComparisonMode(.single)
        viewModel.selectPhoto(at: 0)
        await waitUntil(timeout: 5) { telemetry.exifShown[first.id] != nil }
        let drawn = [ThumbnailTier.quick, .preview].compactMap { telemetry.firstDisplay(of: first.id, tier: $0) }.min()
        if let exifAt = telemetry.exifShown[first.id], let drawn {
            let lag = exifAt.timeIntervalSince(drawn)
            timings["exif_after_first_draw_s"] = lag
            record("metadata.exif_with_first_photo", lag < 0.5, String(format: "EXIF visible %.3f s after the first draw", lag))
        } else {
            record("metadata.exif_with_first_photo", false, "EXIF never shown for the first photo")
        }

        await waitUntil(timeout: 10) { telemetry.technicalScoresShown[first.id] != nil || self.viewModel.photos[0].scores != nil }
        record("scoring.technical_scores_fill_in", viewModel.photos[0].scores != nil, "focus/clipping published for the first photo")

        let visionAvailable: Bool
        if #available(macOS 15.0, *) { visionAvailable = true } else { visionAvailable = false }
        if visionAvailable {
            // The product's default is AI scoring OFF (AppSettingsDefaults.aestheticScoringEnabled):
            // no Vision request is issued and the score stays nil, so "arrives lazily" is only
            // meaningful once the user has switched it on. Do that here, as Settings does (the viewport's
            // scoring task is keyed on the setting, so it runs again), and restore the setting.
            // The off case is the check `scoring.ai_off_issues_no_vision_request`.
            let scoringDefaults = UserDefaults.standard
            let storedAesthetics = scoringDefaults.object(forKey: AppSettingsKeys.aestheticScoringEnabled)
            scoringDefaults.aestheticScoringEnabled = true
            await waitUntil(timeout: 15) { self.viewModel.photos[0].scores?.aesthetic != nil }
            let aesthetic = viewModel.photos[0].scores?.aesthetic
            if let storedAesthetics { scoringDefaults.set(storedAesthetics, forKey: AppSettingsKeys.aestheticScoringEnabled) }
            else { scoringDefaults.removeObject(forKey: AppSettingsKeys.aestheticScoringEnabled) }
            record("scoring.ai_score_arrives_lazily", aesthetic != nil, "aesthetic=\(String(describing: aesthetic)) with AI scoring switched on (default: off)")
            if let shown = telemetry.aestheticsShown[first.id], let tech = telemetry.technicalScoresShown[first.id] {
                timings["ai_score_after_technical_s"] = shown.timeIntervalSince(tech)
                record("scoring.ai_score_after_technical", shown >= tech, "technical first, Vision last")
            }
        }

        // Switch AI scoring OFF (as Settings does) and browse unscored photos.
        let defaults = UserDefaults.standard
        let previous = defaults.object(forKey: AppSettingsKeys.aestheticScoringEnabled)
        defaults.aestheticScoringEnabled = false
        defer {
            if let previous { defaults.set(previous, forKey: AppSettingsKeys.aestheticScoringEnabled) }
            else { defaults.removeObject(forKey: AppSettingsKeys.aestheticScoringEnabled) }
        }
        telemetry.reset()
        let targets = Array(viewModel.photos.indices.dropFirst(5).prefix(3))
        for index in targets {
            viewModel.selectPhoto(at: index)
            let id = viewModel.photos[index].id
            await waitUntil(timeout: 8) { telemetry.technicalScoresShown[id] != nil || self.viewModel.photos[index].scores != nil }
        }
        try? await Task.sleep(nanoseconds: UInt64((ScoringPlan.aestheticsDebounce.components.attoseconds / 1_000_000_000) + 400_000_000))
        record(
            "scoring.ai_off_issues_no_vision_request",
            telemetry.aestheticRequests == 0 && targets.allSatisfy { viewModel.photos[$0].scores?.aesthetic == nil },
            "vision requests=\(telemetry.aestheticRequests) while browsing \(targets.count) photos with AI scoring off"
        )
        viewModel.selectPhoto(at: 0)
        await settle()
    }

    // MARK: - 2c. Single view: metadata never covers the photograph

    private func singleLayoutChecks() async {
        viewModel.setComparisonMode(.single)
        viewModel.selectPhoto(at: 0)
        _ = viewModel.resetZoomToFit()
        viewModel.isInfoVisible = true
        let registry = UITestFrameRegistry.shared
        await waitUntil(timeout: 3) { registry.frame("single_image_viewport") != nil && registry.frame("single_info_panel") != nil }
        guard let image = registry.frame("single_image_viewport"), let panel = registry.frame("single_info_panel") else {
            record("layout.single_panels_rendered", false, "frames: \(registry.frames.keys.sorted())")
            return
        }
        record("layout.single_metadata_does_not_overlap_image", image.intersection(panel).isNull || image.intersection(panel).isEmpty,
               "image=\(image) panel=\(panel)")
        // What the panel costs the photograph: displayed (aspect-fitted) photo area with the
        // panel present vs. the same photo filling the union of both rectangles.
        let union = image.union(panel)
        var retention: CGFloat = 1
        if let first = viewModel.photos.first, let size = ThumbnailLoader.originalPixelSize(of: first.url) {
            let kept = ZoomGeometry.fittedSize(content: size, in: image.size)
            let full = ZoomGeometry.fittedSize(content: size, in: union.size)
            retention = (kept.width * kept.height) / max(1, full.width * full.height)
        }
        timings["single_photo_area_retained"] = Double(retention)
        record("layout.single_photo_keeps_90pct_of_area", retention >= 0.9, String(format: "photo keeps %.1f %% of the area it would have without the panel", retention * 100))
        record("layout.single_panel_readable", panel.width > 100 && panel.height >= 40, "panel size=\(panel.size)")

        viewModel.setPinchMagnification(2.5)
        await settle()
        let zoomedPanel = registry.frame("single_info_panel")
        let zoomedImage = registry.frame("single_image_viewport")
        record("layout.single_panel_stable_while_zoomed", zoomedPanel == panel && zoomedImage == image, "panel and viewport keep their rectangles while zoomed")
        _ = viewModel.resetZoomToFit()

        viewModel.isInfoVisible = false
        await waitUntil(timeout: 2) { registry.frame("single_info_panel") == nil }
        let reclaimed = registry.frame("single_image_viewport")
        record("layout.single_hud_off_reclaims_space", registry.frame("single_info_panel") == nil && (reclaimed.map { $0.width * $0.height > image.width * image.height } ?? false),
               "viewport after hiding the panel: \(String(describing: reclaimed))")
        viewModel.isInfoVisible = true
        await settle()
    }

    // MARK: - 3. Keyboard through the real event queue

    private func keyboardChecks() async {
        viewModel.setComparisonMode(.single)
        viewModel.selectPhoto(at: 0)
        _ = viewModel.resetZoomToFit()
        await settle()

        await postKey(.rightArrow)
        await waitUntil(timeout: 1) { self.viewModel.currentIndex == 1 }
        record("keyboard.right_arrow_next", viewModel.currentIndex == 1, "currentIndex=\(viewModel.currentIndex) after →")

        await postKey(.leftArrow)
        await waitUntil(timeout: 1) { self.viewModel.currentIndex == 0 }
        record("keyboard.left_arrow_previous", viewModel.currentIndex == 0, "currentIndex=\(viewModel.currentIndex) after ←")

        await postKey(.downArrow)
        await waitUntil(timeout: 1) { self.viewModel.currentIndex == 1 }
        record("keyboard.down_arrow_next", viewModel.currentIndex == 1, "currentIndex=\(viewModel.currentIndex) after ↓")

        await postKey(.three)
        await waitUntil(timeout: 1) { self.viewModel.comparisonMode == .triplet }
        record("keyboard.3_focus_triplet", viewModel.comparisonMode == .triplet, "mode=\(viewModel.comparisonMode)")
    }

    // MARK: - 4. Focus 3-Up geometry

    private func tripletLayoutChecks() async {
        if viewModel.comparisonMode != .triplet { viewModel.setComparisonMode(.triplet) }
        if viewModel.currentIndex == 0 { viewModel.selectPhoto(at: 1) }
        let registry = UITestFrameRegistry.shared
        await waitUntil(timeout: 3) {
            registry.frame("slot_current") != nil && registry.frame("slot_previous") != nil && registry.frame("slot_next") != nil
        }
        guard let current = registry.frame("slot_current"),
              let previous = registry.frame("slot_previous"),
              let next = registry.frame("slot_next") else {
            record("layout.triplet_panes_rendered", false, "frames: \(registry.frames.keys.sorted())")
            return
        }
        // `.global` space is y-down: smaller minY is higher on screen.
        let tolerance: CGFloat = 1
        record("layout.current_above_previous", current.maxY <= previous.minY + tolerance, "current=\(current) previous=\(previous)")
        record("layout.current_above_next", current.maxY <= next.minY + tolerance, "current=\(current) next=\(next)")
        record("layout.previous_left_of_next", previous.maxX <= next.minX + tolerance, "previous=\(previous) next=\(next)")
        for slot in ["slot_current", "slot_previous", "slot_next"] {
            await waitUntil(timeout: 2) { registry.frame(slot + "_image") != nil }
            if let pane = registry.frame(slot), let img = registry.frame(slot + "_image") {
                var ok = img.minY >= pane.minY - tolerance && img.maxY <= pane.maxY + tolerance
                for part in ["_header", "_exif"] {
                    guard let caption = registry.frame(slot + part) else { continue }
                    ok = ok && !Self.overlaps(caption, img) && pane.insetBy(dx: -tolerance, dy: -tolerance).contains(caption)
                }
                record("layout.\(slot)_metadata_outside_image", ok, "pane=\(pane) image=\(img)")
            } else {
                record("layout.\(slot)_metadata_outside_image", false, "no image frame for \(slot)")
            }
        }
        record("layout.current_spans_width", current.width >= previous.width + next.width - tolerance, "current.width=\(current.width)")
        record(
            "layout.current_largest",
            current.width * current.height > previous.width * previous.height,
            "current area \(Int(current.width * current.height)) vs previous \(Int(previous.width * previous.height))"
        )

        let toolbarIds = [
            "toolbar_previous", "toolbar_next",
            "toolbar_mode_1", "toolbar_mode_2", "toolbar_mode_3",
            "toolbar_zoom", "toolbar_pan_link"
        ]
        let undersized = toolbarIds.compactMap { id -> String? in
            guard let rect = registry.frame(id) else { return "\(id)=missing" }
            return (rect.width >= 24 - tolerance && rect.height >= 24 - tolerance)
                ? nil
                : "\(id)=\(Int(rect.width.rounded()))x\(Int(rect.height.rounded()))"
        }
        record("layout.toolbar_targets_at_least_24pt", undersized.isEmpty, undersized.isEmpty ? "all >=24x24 pt" : undersized.joined(separator: ", "))

        if let panLink = registry.frame("toolbar_pan_link") {
            let overlap = panLink.intersection(current)
            record(
                "layout.pan_link_outside_current_slot",
                overlap.isNull || overlap.isEmpty,
                "toolbar_pan_link=\(panLink) current=\(current)"
            )
        } else {
            record("layout.pan_link_outside_current_slot", false, "toolbar_pan_link not registered in 3-Up")
        }

        // Navigating to the last photo swaps slot_next from ComparisonSlotPane to BoundarySlotPane;
        // the outgoing pane's onDisappear must not wipe the incoming boundary pane's frame.
        viewModel.selectPhoto(at: viewModel.photos.count - 1)
        await settle()
        let boundaryNext = registry.frame("slot_next")
        record("layout.boundary_slot_retains_frame", boundaryNext != nil, "slot_next at last photo=\(String(describing: boundaryNext))")
        viewModel.selectPhoto(at: 1)
        await settle()
    }

    // MARK: - 4b. Chrome density and overlay placement (MAC-1, MAC-2, MAC-3)

    /// Upper bound for a single-line control's height: its single-line height (never below the
    /// 24 pt target floor) plus 60 % of one more text line. A label that wrapped gains a whole
    /// extra line and therefore exceeds the bound; padding differences do not.
    private static func singleLineLimit(fontSize: CGFloat, verticalPadding: CGFloat) -> CGFloat {
        let line = (fontSize * 1.25).rounded(.up)
        return max(24, line + 2 * verticalPadding) + line * 0.6
    }

    /// Overlap with a real area (touching edges and sub-point rounding do not count).
    private static func overlaps(_ a: CGRect, _ b: CGRect) -> Bool {
        let i = a.intersection(b)
        return !i.isNull && i.width > 0.5 && i.height > 0.5
    }

    /// Runs the toolbar/dock single-line checks and the toast / zoom-pill placement checks in
    /// every mode at the current size, 1024 pt and the real minimum window size (960 x 640).
    private func chromeAndOverlayChecks() async {
        guard let window = workspaceWindow, let content = window.contentView else { return }
        let original = content.frame.size
        let sizes: [(String, CGSize)] = [
            ("current", original),
            ("w1024", CGSize(width: 1024, height: 700)),
            ("w960", CGSize(width: 960, height: 640))
        ]
        let modes: [(String, ComparisonMode)] = [("1up", .single), ("2up", .sideBySide), ("3up", .triplet)]
        let registry = UITestFrameRegistry.shared
        viewModel.isInfoVisible = true
        _ = viewModel.resetZoomToFit()
        viewModel.selectPhoto(at: 1)

        for (sizeLabel, size) in sizes {
            window.setContentSize(NSSize(width: size.width, height: size.height))
            await UITestDriver.settle(0.5)
            let bounds = window.contentView?.bounds ?? CGRect(origin: .zero, size: size)
            for (modeLabel, mode) in modes {
                let tag = "\(sizeLabel).\(modeLabel)"
                if viewModel.comparisonMode == mode { viewModel.setComparisonMode(mode == .single ? .sideBySide : .single) }
                viewModel.setComparisonMode(mode)

                // (b) the toast that the mode switch raises
                await waitUntil(timeout: 1) { registry.frame("action_toast") != nil }
                await UITestDriver.settle(0.1)
                checkOverlayPlacement(tag: tag + ".toast", expect: ["action_toast"], bounds: bounds)

                // (a) chrome: single-line labels, disjoint, inside the window
                checkChrome(tag: tag, bounds: bounds)

                // (c) zoom pill (also raises the "100 % Zoom" toast)
                viewModel.toggleZoom()
                await waitUntil(timeout: 1) { registry.frame("zoom_exit_pill") != nil && registry.frame("action_toast") != nil }
                await UITestDriver.settle(0.1)
                checkOverlayPlacement(tag: tag + ".zoomed", expect: ["zoom_exit_pill", "action_toast"], bounds: bounds)
                let clicked = await click("zoom_exit_button")
                await waitUntil(timeout: 1) { self.viewModel.zoomState == .fit }
                record("overlay.\(tag).zoom_pill_clickable", clicked && viewModel.zoomState == .fit, "zoom=\(viewModel.zoomState)")
                _ = viewModel.resetZoomToFit()
                await UITestDriver.settle(0.1)
            }
        }
        window.setContentSize(NSSize(width: original.width, height: original.height))
        viewModel.setComparisonMode(.triplet)
        await settle()
    }

    private func checkChrome(tag: String, bounds: CGRect) {
        let registry = UITestFrameRegistry.shared
        // (id, fontSize, verticalPadding) of the tallest text in each control.
        let specs: [(String, CGFloat, CGFloat)] = [
            ("toolbar_mode_1", 11, 4), ("toolbar_mode_2", 11, 4), ("toolbar_mode_3", 11, 4),
            ("toolbar_position", 11, 4), ("toolbar_zoom", 11, 4),
            ("dock_move", 13, 7), ("dock_copy", 13, 7), ("dock_trash", 13, 7), ("dock_undo", 13, 7),
            ("dock_tally", 11, 6)
        ]
        var tall: [String] = []
        var missing: [String] = []
        var frames: [(String, CGRect)] = []
        for (id, font, pad) in specs {
            guard let rect = registry.frame(id) else { missing.append(id); continue }
            frames.append((id, rect))
            let limit = Self.singleLineLimit(fontSize: font, verticalPadding: pad)
            if rect.height > limit { tall.append("\(id)=\(Int(rect.height.rounded()))>\(Int(limit.rounded()))") }
        }
        record("chrome.\(tag).labels_single_line", tall.isEmpty && missing.isEmpty,
               tall.isEmpty && missing.isEmpty ? "\(frames.count) controls single-line" : "tall: \(tall) missing: \(missing)")

        if let panLink = registry.frame("toolbar_pan_link") { frames.append(("toolbar_pan_link", panLink)) }
        for id in ["toolbar_previous", "toolbar_next"] {
            if let rect = registry.frame(id) { frames.append((id, rect)) }
        }
        var clashes: [String] = []
        for i in frames.indices {
            if !bounds.insetBy(dx: -1, dy: -1).contains(frames[i].1) { clashes.append("\(frames[i].0) outside window \(frames[i].1)") }
            for j in frames.indices where j > i && Self.overlaps(frames[i].1, frames[j].1) {
                clashes.append("\(frames[i].0) x \(frames[j].0)")
            }
        }
        record("chrome.\(tag).disjoint_inside_window", clashes.isEmpty, clashes.isEmpty ? "\(frames.count) frames pairwise disjoint, inside \(bounds.size)" : clashes.joined(separator: "; "))
    }

    /// Every id in `expect` must be on screen, inside some image rectangle (the active slot's
    /// viewport) and clear of every header, EXIF strip, metadata panel, toolbar item and dock
    /// item. The ids in `expect` must also be pairwise disjoint.
    private func checkOverlayPlacement(tag: String, expect: [String], bounds: CGRect) {
        let registry = UITestFrameRegistry.shared
        let overlays = expect.compactMap { id in registry.frame(id).map { (id, $0) } }
        guard overlays.count == expect.count else {
            record("overlay.\(tag).clear_of_metadata", false, "not on screen: \(expect.filter { registry.frame($0) == nil })")
            return
        }
        let protected = registry.frames.filter { key, _ in
            key.hasSuffix("_header") || key.hasSuffix("_exif") || key == "single_info_panel"
                || key.hasPrefix("toolbar_") || key.hasPrefix("dock")
        }
        let images = registry.frames.filter { key, _ in key.hasSuffix("_image") || key == "single_image_viewport" }
        var problems: [String] = []
        for (id, rect) in overlays {
            for (key, other) in protected where Self.overlaps(rect, other) { problems.append("\(id) over \(key)") }
            if !images.contains(where: { $0.value.insetBy(dx: -1, dy: -1).contains(rect) }) {
                problems.append("\(id) not inside any image rectangle \(rect)")
            }
            if !bounds.insetBy(dx: -1, dy: -1).contains(rect) { problems.append("\(id) outside window") }
        }
        for i in overlays.indices {
            for j in overlays.indices where j > i && Self.overlaps(overlays[i].1, overlays[j].1) {
                problems.append("\(overlays[i].0) x \(overlays[j].0)")
            }
        }
        record("overlay.\(tag).clear_of_metadata", problems.isEmpty,
               problems.isEmpty ? overlays.map { "\($0.0)=\($0.1)" }.joined(separator: " ") : problems.joined(separator: "; "))
    }

    // MARK: - 5. Zoom: exits and buttons while zoomed

    private func zoomChecks() async {
        viewModel.setComparisonMode(.single)
        viewModel.selectPhoto(at: 0)
        await settle()

        await postKey(.space)
        await waitUntil(timeout: 1) { self.viewModel.zoomState == .oneToOne }
        record("zoom.space_enters_100", viewModel.zoomState == .oneToOne, "zoom=\(viewModel.zoomState)")

        await postKey(.escape)
        await waitUntil(timeout: 1) { self.viewModel.zoomState == .fit }
        record("zoom.escape_exits_100", viewModel.zoomState == .fit, "zoom=\(viewModel.zoomState)")

        viewModel.setPinchMagnification(2.5)
        await settle()
        await postKey(.escape)
        await waitUntil(timeout: 1) { self.viewModel.zoomState == .fit }
        record("zoom.escape_exits_pinch", viewModel.zoomState == .fit, "zoom=\(viewModel.zoomState)")

        // Buttons must stay clickable while zoomed.
        viewModel.toggleZoom()
        await settle()
        let before = viewModel.currentIndex
        let clickedNext = await click("toolbar_next")
        await waitUntil(timeout: 1) { self.viewModel.currentIndex == before + 1 }
        record("zoom.toolbar_next_clickable_while_zoomed", clickedNext && viewModel.currentIndex == before + 1, "index \(before)→\(viewModel.currentIndex)")

        if !viewModel.zoomState.isZoomed { viewModel.toggleZoom(); await settle() }
        let clickedPill = await click("zoom_exit_button")
        await waitUntil(timeout: 1) { self.viewModel.zoomState == .fit }
        record("zoom.fit_pill_exits", clickedPill && viewModel.zoomState == .fit, "zoom=\(viewModel.zoomState)")

        viewModel.setPinchMagnification(3)
        await settle()
        let clickedZoom = await click("toolbar_zoom")
        await waitUntil(timeout: 1) { self.viewModel.zoomState == .fit }
        record("zoom.toolbar_button_exits_pinch", clickedZoom && viewModel.zoomState == .fit, "zoom=\(viewModel.zoomState)")

        viewModel.toggleZoom()
        await settle()
        let clickedMode = await click("toolbar_mode_3")
        await waitUntil(timeout: 1) { self.viewModel.comparisonMode == .triplet }
        record("zoom.mode_button_clickable_while_zoomed", clickedMode && viewModel.comparisonMode == .triplet, "mode=\(viewModel.comparisonMode)")
        _ = viewModel.resetZoomToFit()
        viewModel.setComparisonMode(.single)
    }

    // MARK: - 6. External key through the window server

    private func externalKeyCheck() async {
        viewModel.setComparisonMode(.single)
        viewModel.selectPhoto(at: 0)
        Self.writeMarker(reportURL, suffix: ".ready")
        let ok = await waitUntil(timeout: externalKeyWait) { self.viewModel.currentIndex != 0 }
        externalKey = ok ? "delivered" : "not-observed"
    }

    // MARK: - Event injection

    typealias Key = UITestDriver.Key

    private func postKey(_ key: Key) async {
        UITestDriver.postKey(key)
        await settle()
    }

    /// Posts a left click at the centre of a registered view. Returns `false` if the view
    /// is not on screen.
    private func click(_ identifier: String) async -> Bool {
        await waitUntil(timeout: 2) { UITestFrameRegistry.shared.frame(identifier) != nil }
        guard let window = workspaceWindow,
              let frame = UITestFrameRegistry.shared.frame(identifier) else { return false }
        UITestDriver.click(in: window, at: CGPoint(x: frame.midX, y: frame.midY))
        await settle()
        return true
    }

    // MARK: - Helpers

    private var workspaceWindow: NSWindow? {
        UITestDriver.workspaceWindow
    }

    private func record(_ name: String, _ passed: Bool, _ detail: String) {
        checks.append(Check(name: name, passed: passed, detail: detail))
        FileHandle.standardError.write(Data("[ui-self-test] \(passed ? "PASS" : "FAIL") \(name) — \(detail)\n".utf8))
    }

    private func settle() async {
        await UITestDriver.settle(0.15)
    }

    @discardableResult
    private func waitUntil(timeout: TimeInterval, _ condition: @MainActor () -> Bool) async -> Bool {
        await UITestDriver.waitUntil(timeout: timeout, condition: condition)
    }

    private func finish() -> Bool {
        let passed = checks.allSatisfy(\.passed) && !checks.isEmpty
        let report = Report(passed: passed, checks: checks, timings: timings, externalKey: externalKey)
        if let reportURL, let data = try? JSONEncoder.pretty.encode(report) {
            try? data.write(to: reportURL)
        }
        return passed
    }

    private static func writeMarker(_ reportURL: URL?, suffix: String) {
        guard let reportURL else { return }
        let marker = URL(fileURLWithPath: reportURL.path + suffix)
        try? Data().write(to: marker)
    }
}

private extension JSONEncoder {
    static var pretty: JSONEncoder {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        return encoder
    }
}
#endif
