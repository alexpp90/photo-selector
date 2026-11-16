import Foundation

/// One tile of the filmstrip: the photo, its position and how it is marked.
public struct FilmstripTile: Identifiable {
    public let index: Int
    public let photo: PhotoItem
    public let isSelected: Bool
    public let isInComparison: Bool
    public var id: UUID { photo.id }
}

/// The tiles of the filmstrip as a lazy collection: a tile is made when it is read, so a render
/// that realises only the visible window costs the window, not the folder (REQ-MAC-PERF.03).
/// Holds the list by value (copy on write, no copy of the photos).
public struct FilmstripTileList: RandomAccessCollection {
    let photos: [PhotoItem]
    let currentIndex: Int
    let comparisonIndices: [Int]

    public var startIndex: Int { 0 }
    public var endIndex: Int { photos.count }

    public subscript(position: Int) -> FilmstripTile {
        FilmstripTile(
            index: position,
            photo: photos[position],
            isSelected: position == currentIndex,
            isInComparison: comparisonIndices.contains(position)
        )
    }
}

/// The tiles the filmstrip shows for a list of photos. Built on every render of the strip.
public enum FilmstripTiles {
    public static func make(photos: [PhotoItem], currentIndex: Int, comparisonIndices: [Int]) -> FilmstripTileList {
        FilmstripTileList(photos: photos, currentIndex: currentIndex, comparisonIndices: comparisonIndices)
    }
}

/// The filmstrip never realises more than a window of tiles around the photo on screen: a strip
/// that gave SwiftUI all 10,000 tiles to lay out and scroll to kept the main thread busy for
/// minutes at the contract size (found by `ui_smoke_test.sh --contract-size`, F-LJ-054). The photos
/// outside the window are represented by blank space of their width, so the scroll bar and
/// positions keep their meaning.
public struct FilmstripWindow {
    /// Tiles on each side of the current photo.
    public static let radius = 150
    /// Width of one hidden photo: the 64 pt tile plus the 8 pt spacing (an estimate; real tiles are 36 to 144 pt).
    public static let hiddenTileWidth: Double = 72

    public let tiles: [FilmstripTile]
    public let hiddenBefore: Int
    public let hiddenAfter: Int

    public static func make(
        photos: [PhotoItem], currentIndex: Int, comparisonIndices: [Int], radius: Int = radius
    ) -> FilmstripWindow {
        guard !photos.isEmpty else { return FilmstripWindow(tiles: [], hiddenBefore: 0, hiddenAfter: 0) }
        let centre = min(max(currentIndex, 0), photos.count - 1)
        let lower = max(0, centre - radius)
        let upper = min(photos.count - 1, centre + radius)
        let tiles = (lower...upper).map { index in
            FilmstripTile(
                index: index, photo: photos[index], isSelected: index == currentIndex,
                isInComparison: comparisonIndices.contains(index))
        }
        return FilmstripWindow(tiles: tiles, hiddenBefore: lower, hiddenAfter: photos.count - 1 - upper)
    }
}
