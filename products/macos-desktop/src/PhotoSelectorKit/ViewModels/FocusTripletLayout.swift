import CoreGraphics

/// Geometry of the **Focus 3-Up** comparison mode: one-over-two.
///
/// ```
/// ┌──────────────────────────────┐
/// │            CURRENT           │  ← full width, `currentRowShare` of the height
/// ├──────────────┬───────────────┤
/// │   PREVIOUS   │     NEXT      │  ← two equal halves of the remaining height
/// └──────────────┴───────────────┘
/// ```
///
/// Most photographs are landscape, so in a wide window height is the limit: the captions then stand
/// beside the photos (`caption`). Three landscape frames in a row are width-bound and
/// leave the current photo no larger than its neighbours; stacking the current frame on top
/// gives it the full canvas width while the previous/next frames stay readable underneath,
/// in chronological left-to-right order. This is the single source of truth for the
/// arrangement — the SwiftUI view only consumes these rectangles (REQ-MAC-LAYOUT.02).
public struct FocusTripletLayout: Equatable, Sendable {

    /// Where a slot shows its badge, file name, scores and EXIF. They never cover the photo
    /// (REQ-MAC-LAYOUT.05); the question is only which side of it pays for them.
    public enum CaptionPlacement: Equatable, Sendable {
        /// Header row above the photo, EXIF row below it.
        case stacked
        /// A column left of the photo. In a wide window height is what limits every photo, so the
        /// caption takes the width that would stay empty.
        case side
    }

    /// Default share of the usable height given to the current (top) row.
    public static let currentRowShare: CGFloat = 0.6
    /// Width of the caption column of `.side`.
    public static let captionWidth: CGFloat = 168
    /// Height of the header and EXIF rows of `.stacked` together.
    static let stackedCaptionHeight: CGFloat = 58
    /// The 4 pt gutter for the frame and the focus reticle, on both sides of the photo.
    static let imageGutter: CGFloat = 8
    /// The arrangement is solved for a 3:2 photo, not for the photos on screen, so it never changes
    /// from one photo to the next.
    static let referenceAspect: CGFloat = 1.5
    /// Widest photo the centred group of `.side` keeps room for before it gives up centring.
    static let widestCentredAspect: CGFloat = 2

    public let current: CGRect
    public let previous: CGRect
    public let next: CGRect
    /// One answer for all three slots.
    public let caption: CaptionPlacement

    public init(
        canvas: CGSize,
        spacing: CGFloat = 6,
        currentRowShare: CGFloat = FocusTripletLayout.currentRowShare
    ) {
        let width = max(0, canvas.width)
        let usableHeight = max(0, canvas.height - spacing)
        let share = min(max(currentRowShare, 0.5), 0.8)
        let halfWidth = max(0, (width - spacing) / 2)

        func rows(_ caption: CaptionPlacement) -> (top: CGFloat, area: CGFloat) {
            var top = (usableHeight * share).rounded(.down)
            // A row taller than its photo can use (tall windows) hands the surplus to the other row.
            let topNeed = Self.neededHeight(width: width, caption: caption).rounded(.up)
            let bottomNeed = Self.neededHeight(width: halfWidth, caption: caption).rounded(.up)
            if topNeed < top {
                top = max(topNeed, min(top, usableHeight - bottomNeed))
            } else if bottomNeed < usableHeight - top {
                top = min(topNeed, usableHeight - bottomNeed)
            }
            let area = Self.referenceArea(slot: CGSize(width: width, height: top), caption: caption)
                + 2 * Self.referenceArea(slot: CGSize(width: halfWidth, height: usableHeight - top), caption: caption)
            return (top, area)
        }
        let side = rows(.side), stacked = rows(.stacked)
        self.caption = side.area > stacked.area ? .side : .stacked
        let topHeight = side.area > stacked.area ? side.top : stacked.top
        let bottomHeight = usableHeight - topHeight
        let bottomY = topHeight + spacing

        self.current = CGRect(x: 0, y: 0, width: width, height: topHeight)
        self.previous = CGRect(x: 0, y: bottomY, width: halfWidth, height: bottomHeight)
        self.next = CGRect(x: halfWidth + spacing, y: bottomY, width: halfWidth, height: bottomHeight)
    }

    /// The space a photo gets inside a slot of `size`.
    public static func imageSize(slot size: CGSize, caption: CaptionPlacement) -> CGSize {
        switch caption {
        case .side:
            return CGSize(width: max(0, size.width - captionWidth - imageGutter), height: max(0, size.height - imageGutter))
        case .stacked:
            return CGSize(width: max(0, size.width - imageGutter), height: max(0, size.height - stackedCaptionHeight - imageGutter))
        }
    }

    /// Empty space left and right of "caption column + photo" in a wide `.side` slot, so the group
    /// sits in the middle instead of the caption far from its photo. Never narrows a photo up to 2:1.
    public static func sideInset(slot size: CGSize) -> CGFloat {
        let room = imageSize(slot: size, caption: .side)
        return max(0, (room.width - room.height * widestCentredAspect) / 2).rounded(.down)
    }

    private static func referenceArea(slot: CGSize, caption: CaptionPlacement) -> CGFloat {
        fittedArea(aspectRatio: referenceAspect, in: CGRect(origin: .zero, size: imageSize(slot: slot, caption: caption)))
    }

    /// Slot height at which the reference photo becomes as wide as the slot lets it.
    private static func neededHeight(width: CGFloat, caption: CaptionPlacement) -> CGFloat {
        let chrome = imageGutter + (caption == .stacked ? stackedCaptionHeight : 0)
        return imageSize(slot: CGSize(width: width, height: 0), caption: caption).width / referenceAspect + chrome
    }

    /// Largest area an image of `aspectRatio` (width / height) occupies when aspect-fitted
    /// into `rect`.
    public static func fittedArea(aspectRatio: CGFloat, in rect: CGRect) -> CGFloat {
        let size = ZoomGeometry.fittedSize(
            content: CGSize(width: aspectRatio, height: 1),
            in: rect.size
        )
        return size.width * size.height
    }
}
