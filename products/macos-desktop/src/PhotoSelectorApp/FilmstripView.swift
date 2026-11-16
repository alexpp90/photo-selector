import SwiftUI
import PhotoSelectorKit

/// Compact bottom filmstrip / scrubber view (<= 12% window height).
/// Supports smooth horizontal scrolling, auto-scroll centering on navigation,
/// status badges, and focus quality dots.
public struct FilmstripView: View {
    public let photos: [PhotoItem]
    public let currentIndex: Int
    public let comparisonIndices: [Int]
    public let onSelectPhoto: (Int) -> Void

    public init(
        photos: [PhotoItem],
        currentIndex: Int,
        comparisonIndices: [Int],
        onSelectPhoto: @escaping (Int) -> Void
    ) {
        self.photos = photos
        self.currentIndex = currentIndex
        self.comparisonIndices = comparisonIndices
        self.onSelectPhoto = onSelectPhoto
    }

    public var body: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                let window = FilmstripWindow.make(photos: photos, currentIndex: currentIndex, comparisonIndices: comparisonIndices)
                LazyHStack(spacing: 8) {
                    if window.hiddenBefore > 0 {
                        Color.clear.frame(width: Double(window.hiddenBefore) * FilmstripWindow.hiddenTileWidth, height: 64)
                    }
                    ForEach(window.tiles) { tile in
                        FilmstripThumbnailTile(
                            photo: tile.photo,
                            isSelected: tile.isSelected,
                            isInComparison: tile.isInComparison,
                            onTap: { onSelectPhoto(tile.index) }
                        )
                        .id(tile.photo.id)
                    }
                    if window.hiddenAfter > 0 {
                        Color.clear.frame(width: Double(window.hiddenAfter) * FilmstripWindow.hiddenTileWidth, height: 64)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 6)
            }
            .background(Color.lensjetCanvas)
            .overlay(
                Rectangle()
                    .frame(height: 0.5)
                    .foregroundStyle(Color.white.opacity(0.1)),
                alignment: .top
            )
            .onChange(of: currentIndex) { _, newIndex in
                if photos.indices.contains(newIndex) {
                    MotionPolicy.animate(.easeInOut(duration: 0.2)) {
                        proxy.scrollTo(photos[newIndex].id, anchor: .center)
                    }
                }
            }
        }
        .preferredColorScheme(.dark)
    }
}

@MainActor
final class FilmstripTileState: ObservableObject {
    @Published var thumbnailImage: CGImage?
}

/// An individual thumbnail tile within the filmstrip with proportional true-aspect ratio.
public struct FilmstripThumbnailTile: View {
    public let photo: PhotoItem
    public let isSelected: Bool
    public let isInComparison: Bool
    public let onTap: () -> Void

    @StateObject private var state = FilmstripTileState()
    @AppStorage(AppSettingsKeys.sharpnessBlurryThreshold)
    private var blurryBelow: Double = AppSettingsDefaults.sharpnessBlurryThreshold
    @AppStorage(AppSettingsKeys.sharpnessAcceptableThreshold)
    private var sharpFrom: Double = AppSettingsDefaults.sharpnessAcceptableThreshold
    private var bands: SharpnessBands { SharpnessBands(blurryBelow: blurryBelow, sharpFrom: sharpFrom) }

    private var tileWidth: CGFloat {
        if let cgImage = state.thumbnailImage, cgImage.height > 0 {
            let ratio = CGFloat(cgImage.width) / CGFloat(cgImage.height)
            let clampedRatio = max(0.56, min(2.4, ratio))
            return max(36.0, min(144.0, 64.0 * clampedRatio))
        }
        return 64.0
    }

    public var body: some View {
        let width = tileWidth
        Button(action: onTap) {
            ZStack(alignment: .topTrailing) {
                // Background & Thumbnail (Proportional aspect ratio, .fit to preserve framing)
                ZStack {
                    Color.lensjetPanel

                    if let cgImage = state.thumbnailImage {
                        Image(decorative: cgImage, scale: 1.0)
                            .resizable()
                            .aspectRatio(contentMode: .fit)
                    } else {
                        ProgressView()
                            .scaleEffect(0.6)
                            .tint(.secondary)
                    }
                }
                .frame(width: width, height: 64)
                .clipShape(RoundedRectangle(cornerRadius: 6))

                // Culling Status Icon (Top-Right)
                if photo.status != .candidate {
                    statusIcon(for: photo.status)
                        .padding(3)
                }

                // Sharpness Dot (Bottom-Right)
                if let scores = photo.scores {
                    VStack {
                        Spacer()
                        HStack {
                            Spacer()
                            Circle()
                                .fill(sharpnessColor(for: scores.category(in: bands)))
                                .frame(width: 6, height: 6)
                                .padding(4)
                        }
                    }
                }

                // Selection border (system accent for the selected photo)
                RoundedRectangle(cornerRadius: 6)
                    .strokeBorder(
                        isSelected ? Color.lensjetSelection : (isInComparison ? Color.lensjetComparison.opacity(0.8) : Color.white.opacity(0.08)),
                        lineWidth: isSelected ? 2.5 : (isInComparison ? 1.5 : 0.5)
                    )
            }
            .frame(width: width, height: 64)
        }
        .buttonStyle(.plain)
        .focusable(false)
        .task(id: photo.id) {
            state.thumbnailImage = await ThumbnailLoader.shared.loadThumbnail(
                for: photo.url,
                maxPixelSize: ThumbnailTier.filmstrip.rawValue,
                priority: .utility
            )
        }
    }

    @ViewBuilder
    private func statusIcon(for status: PhotoStatus) -> some View {
        switch status {
        case .candidate:
            EmptyView()
        case .selected:
            Image(systemName: "checkmark.circle.fill")
                .font(.system(size: 13))
                .foregroundStyle(Color.lensjetMove)
                .background(Circle().fill(Color.black))
        case .copied:
            Image(systemName: "doc.on.doc.fill")
                .font(.system(size: 11))
                .foregroundStyle(Color.lensjetCopy)
                .background(Circle().fill(Color.black))
        case .trashed:
            Image(systemName: "trash.fill")
                .font(.system(size: 11))
                .foregroundStyle(Color.lensjetTrash)
                .background(Circle().fill(Color.black))
        }
    }

    private func sharpnessColor(for category: SharpnessCategory) -> Color {
        switch category {
        case .sharp: return Color.lensjetSharp
        case .acceptable: return Color.lensjetAcceptable
        case .blurry: return Color.lensjetBlurry
        }
    }
}
