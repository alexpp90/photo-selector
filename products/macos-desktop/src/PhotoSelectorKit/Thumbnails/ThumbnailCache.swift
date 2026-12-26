import Foundation
import CoreGraphics

/// Thread-safe Sendable wrapper around a CoreGraphics CGImage.
/// `@unchecked Sendable` because `CGImage` is immutable once created and the wrapper only holds it
/// in a `let`.
public final class CGImageWrapper: @unchecked Sendable {
    public let image: CGImage

    public init(_ image: CGImage) {
        self.image = image
    }
}

/// Cache key uniquely identifying an image file (URL, modification date and size) and target
/// pixel downsampling tier. A file that is edited or replaced under the same name gets a new key,
/// so it never shows the thumbnail of its earlier contents.
public struct ThumbnailCacheKey: Hashable, Sendable {
    public let url: URL
    public let maxPixelSize: Int
    /// Modification time (whole milliseconds since 1970) and size in bytes at the time the key was
    /// made; nil when the file cannot be read (then every key of that file is the same).
    public let modifiedMilliseconds: Int64?
    public let fileSize: Int64?

    /// Reads the file's modification date and size with one `stat`, so call it off the main
    /// thread (the thumbnail loader does; it is an actor). Use the explicit initialiser to build a
    /// key without file access.
    public init(url: URL, maxPixelSize: Int) {
        let canonical = url.standardizedFileURL.resolvingSymlinksInPath()
        let values = try? canonical.resourceValues(forKeys: [.contentModificationDateKey, .fileSizeKey])
        self.init(
            canonicalURL: canonical,
            maxPixelSize: maxPixelSize,
            modified: values?.contentModificationDate,
            fileSize: values?.fileSize.map { Int64($0) }
        )
    }

    /// A key with a known identity: no file access.
    public init(url: URL, maxPixelSize: Int, modified: Date?, fileSize: Int64?) {
        self.init(
            canonicalURL: url.standardizedFileURL.resolvingSymlinksInPath(),
            maxPixelSize: maxPixelSize,
            modified: modified,
            fileSize: fileSize
        )
    }

    private init(canonicalURL: URL, maxPixelSize: Int, modified: Date?, fileSize: Int64?) {
        self.url = canonicalURL
        self.maxPixelSize = maxPixelSize
        self.modifiedMilliseconds = modified.map { Int64(($0.timeIntervalSince1970 * 1000).rounded(.down)) }
        self.fileSize = fileSize
    }

    /// `<path>::<tier>::<modified>::<size>`; every key of one file starts with `pathPrefix`.
    public var keyString: String {
        "\(Self.pathPrefix(of: url))\(maxPixelSize)::\(modifiedMilliseconds.map(String.init) ?? "-")::\(fileSize.map(String.init) ?? "-")"
    }

    static func pathPrefix(of url: URL) -> String {
        "\(url.standardizedFileURL.resolvingSymlinksInPath().path)::"
    }
}

/// Actor-isolated, memory-bounded cache for decoded thumbnails and preview images.
/// Uses CoreGraphics uncompressed byte cost accounting (bytesPerRow * height)
/// with a default ceiling of 512 MB and automatic OS memory pressure handling.
public actor ThumbnailCache {

    public static let shared = ThumbnailCache()

    public static let minMemoryLimitMB: Int = 256
    public static let maxMemoryLimitMB: Int = 4096

    public static let defaultMemoryLimit: Int = 512 * 1024 * 1024 // 512 MB
    public static let defaultCountLimit: Int = 300

    private let cache = NSCache<NSString, CGImageWrapper>()
    private var trackedKeys = Set<String>()

    public init(
        memoryLimitBytes: Int? = nil,
        countLimit: Int = ThumbnailCache.defaultCountLimit,
        userDefaults: UserDefaults = .standard
    ) {
        let effectiveBytes: Int
        if let memoryLimitBytes = memoryLimitBytes {
            effectiveBytes = memoryLimitBytes
        } else {
            let configuredMB = userDefaults.thumbnailCacheLimitMB
            let clampedMB = max(Self.minMemoryLimitMB, min(configuredMB, Self.maxMemoryLimitMB))
            effectiveBytes = clampedMB * 1024 * 1024
        }
        self.cache.totalCostLimit = effectiveBytes
        self.cache.countLimit = countLimit
    }

    /// Number of live cached images currently retained by the underlying NSCache.
    public var count: Int {
        trackedKeys.filter { cache.object(forKey: $0 as NSString) != nil }.count
    }

    /// Retrieves a cached image if available.
    public func image(for key: ThumbnailCacheKey) -> CGImage? {
        return cache.object(forKey: key.keyString as NSString)?.image
    }

    /// Stores an image in the cache with exact byte cost accounting.
    public func setImage(_ image: CGImage, for key: ThumbnailCacheKey) {
        let cost = image.bytesPerRow * image.height
        cache.setObject(CGImageWrapper(image), forKey: key.keyString as NSString, cost: cost)
        trackedKeys.insert(key.keyString)
    }

    /// Removes a specific cached representation.
    public func removeImage(for key: ThumbnailCacheKey) {
        cache.removeObject(forKey: key.keyString as NSString)
        trackedKeys.remove(key.keyString)
    }

    /// Removes all cached tiers of a given photo URL, whatever modification date and size they
    /// were made for.
    public func removeImages(for url: URL) {
        let prefix = ThumbnailCacheKey.pathPrefix(of: url)
        for key in trackedKeys where key.hasPrefix(prefix) {
            cache.removeObject(forKey: key as NSString)
            trackedKeys.remove(key)
        }
    }

    /// Flushes the entire cache.
    public func removeAll() {
        cache.removeAllObjects()
        trackedKeys.removeAll()
    }

    /// Dynamically sets the total cache memory limit in megabytes.
    public func setMemoryLimitMB(_ megabytes: Int) {
        cache.totalCostLimit = megabytes * 1024 * 1024
    }

    /// Dynamically sets the total cache memory limit in bytes.
    public func setMemoryLimitBytes(_ bytes: Int) {
        cache.totalCostLimit = bytes
    }
}
