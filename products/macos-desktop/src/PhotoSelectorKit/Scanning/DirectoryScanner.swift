import Foundation

/// Protocol defining asynchronous folder scanning operations.
public protocol DirectoryScanning: Sendable {
    /// Streams discovered photos progressively.
    ///
    /// Contract: emissions are **append-only deltas** (each batch contains only new items, never
    /// repeats), ordered naturally by filename within each folder, folders depth-first in natural
    /// order. The first batch holds at most `firstBatchSize` items so a UI can show the first
    /// photograph after a single directory listing; later batches ramp up to `batchSize`.
    func scanStream(
        at directoryURL: URL,
        recursive: Bool,
        batchSize: Int,
        firstBatchSize: Int
    ) -> AsyncStream<[PhotoItem]>

    /// Settled result: every photo in the folder, sorted naturally by filename.
    func scanDirectory(
        at directoryURL: URL,
        recursive: Bool
    ) async throws -> [PhotoItem]
}

public extension DirectoryScanning {
    /// Constant-size batches (`firstBatchSize == batchSize`).
    func scanStream(
        at directoryURL: URL,
        recursive: Bool,
        batchSize: Int
    ) -> AsyncStream<[PhotoItem]> {
        scanStream(at: directoryURL, recursive: recursive, batchSize: batchSize, firstBatchSize: batchSize)
    }
}

/// Fast asynchronous directory scanner for SD cards (DCIM structures) and local photo folders.
///
/// Performance model: every directory is listed **exactly once** and companion grouping
/// (RAW+JPEG, `.xmp` sidecars, `<stem>-Edit.*`) is computed in memory from that listing.
/// The walk performs no per-file symlink resolution and reads no EXIF — metadata is resolved
/// lazily by the workspace after the first photographs are on screen. The previous design
/// listed the parent directory once *per file* (O(N²) syscalls), which made large SD cards
/// take tens of seconds before the first image appeared.
///
/// `@unchecked Sendable`: every stored property is an immutable `let` (`FileManager`, `UserDefaults`
/// and a `Duration`); the walk itself keeps its state in local variables of one task.
public final class DirectoryScanner: DirectoryScanning, @unchecked Sendable {

    public static let shared = DirectoryScanner()

    /// Supported extensions live in `SupportedFormats` (single source of truth).
    public static var rawExtensions: Set<String> { SupportedFormats.rawExtensions }
    public static var standardExtensions: Set<String> { SupportedFormats.bitmapExtensions }
    public static var sidecarExtensions: Set<String> { SupportedFormats.sidecarExtensions }

    /// Folder names (case-insensitive) that hold already-culled output and are never descended
    /// into, unless the folder itself is the scan root (REQ-MAC-EXIF.06).
    public static let builtInExcludedFolderNames: Set<String> = [
        "selection", "selected", "phototok_selection", "phototok_leftswipe", "jackpix_leftswipe", "rejected"
    ]

    /// Marker file written into Selection folders so custom-named destination folders remain
    /// excluded on subsequent recursive scans even if the user later renames the setting.
    public static let selectionMarkerFilename = ".photoselector-selection"

    private let fileManager: FileManager
    private let userDefaults: UserDefaults
    /// How long the full listing of the first folder may take before the first photo is taken from
    /// a streaming enumeration instead (see `EarlyFirstPhoto`).
    private let earlyFirstDelay: Duration

    public init(
        fileManager: FileManager = .default,
        userDefaults: UserDefaults = .standard,
        earlyFirstDelay: Duration = .milliseconds(50)
    ) {
        self.fileManager = fileManager
        self.userDefaults = userDefaults
        self.earlyFirstDelay = earlyFirstDelay
    }

    /// Effective excluded folder names: built-ins plus the user's custom destination folder.
    public func excludedFolderNames() -> Set<String> {
        var names = Self.builtInExcludedFolderNames
        let custom = userDefaults.cullingDestinationFolderName.trimmingCharacters(in: .whitespacesAndNewlines)
        if !custom.isEmpty {
            names.insert(custom.lowercased())
        }
        return names
    }

    /// The resolved destination folders that lie inside `root` and must not be scanned: the
    /// Selection folder Move/Copy writes to and, in custom mode, the custom base folder, even
    /// when the custom folder carries a name other than the Selection name (a photo filed there
    /// must not come back as a candidate).
    public func excludedFolderPaths(inside root: URL) -> Set<String> {
        let rootPath = Self.canonicalPath(root)
        let destination = CullingDestinationResolver.resolve(
            defaults: userDefaults, openFolderURL: root, fileManager: fileManager
        )
        var paths = Set<String>()
        for url in [destination.selectionFolderURL, destination.mode == .customFolder ? destination.baseFolderURL : nil] {
            guard let url else { continue }
            let path = Self.canonicalPath(url)
            if path != rootPath, path.hasPrefix(rootPath == "/" ? "/" : rootPath + "/") {
                paths.insert(path)
            }
        }
        return paths
    }

    private static func canonicalPath(_ url: URL) -> String {
        var path = url.standardizedFileURL.resolvingSymlinksInPath().path
        if path.count > 1, path.hasSuffix("/") { path.removeLast() }
        return path
    }

    /// Returns `true` when `directory` is an excluded Selection folder by name, by the
    /// `.photoselector-selection` marker file, or because it is one of `excludedPaths`.
    public static func isExcludedSubdirectory(
        _ directory: URL,
        excludedNames: Set<String>,
        excludedPaths: Set<String> = [],
        fileManager: FileManager = .default
    ) -> Bool {
        if excludedNames.contains(directory.lastPathComponent.lowercased()) {
            return true
        }
        if !excludedPaths.isEmpty, excludedPaths.contains(canonicalPath(directory)) {
            return true
        }
        let markerPath = directory.appendingPathComponent(selectionMarkerFilename).path
        return fileManager.fileExists(atPath: markerPath)
    }

    /// Progressively streams discovered photo items in batches.
    /// - Parameters:
    ///   - directoryURL: The root directory to scan.
    ///   - recursive: Whether to recurse into subdirectories.
    ///   - batchSize: Steady-state batch size.
    ///   - firstBatchSize: Size of the very first batch (use 1 to show the first photo ASAP).
    public func scanStream(
        at directoryURL: URL,
        recursive: Bool = true,
        batchSize: Int = 30,
        firstBatchSize: Int
    ) -> AsyncStream<[PhotoItem]> {
        let excluded = excludedFolderNames()
        let excludedPaths = excludedFolderPaths(inside: directoryURL)
        let early = EarlyFirstPhoto()
        let earlyDelay = earlyFirstDelay
        return AsyncStream { continuation in
            // A folder whose full listing is slow (tens of thousands of files, a network volume)
            // must not hold the first photo back: when the listing has not delivered anything after
            // `earlyFirstDelay`, one photo comes from a streaming enumeration instead. A listing
            // that finishes sooner (every normal folder) closes this path before it starts, so the
            // natural order of the first batch is untouched.
            let earlyTask = Task.detached(priority: .userInitiated) { [self, early, excluded, excludedPaths] in
                try? await Task.sleep(for: earlyDelay)
                if Task.isCancelled || early.isClosed { return }
                let root = directoryURL.standardizedFileURL.resolvingSymlinksInPath()
                guard let found = Self.quickFirstPhoto(
                    root: root, recursive: recursive, excludedNames: excluded,
                    excludedPaths: excludedPaths, fileManager: self.fileManager
                ) else { return }
                _ = early.emit(key: found.key) { continuation.yield([found.item]) }
            }
            let task = Task.detached(priority: .userInitiated) { [self, excluded, excludedPaths] in
                var batcher = ScanBatcher(firstBatchSize: firstBatchSize, batchSize: batchSize)
                let root = directoryURL.standardizedFileURL.resolvingSymlinksInPath()

                // Iterative depth-first walk: files of a folder first, then its subfolders in
                // natural order. A stack (not recursion) keeps deep DCIM trees safe.
                var pending: [URL] = [root]
                while let directory = pending.popLast() {
                    if Task.isCancelled { break }

                    let listing = Self.list(directory: directory, fileManager: self.fileManager)
                    // From here on the early path may not emit; it tells which photo it did emit.
                    let earlyKey = early.close()
                    var primaries = Self.groupPrimaryPhotos(in: listing.files)
                    if let earlyKey {
                        let directoryPath = directory.path
                        primaries.removeAll { "\(directoryPath)|\(Self.lowerStem(of: $0))" == earlyKey }
                    }

                    for primary in primaries {
                        if Task.isCancelled { break }
                        if let ready = batcher.append(PhotoItem(url: primary, status: .candidate, modificationDate: listing.modificationDates[primary])) {
                            continuation.yield(ready)
                        }
                    }
                    // Never hold items back across a (potentially slow) directory listing.
                    if let ready = batcher.flush() {
                        continuation.yield(ready)
                    }

                    if recursive {
                        var folders = listing.directories
                        // An opened Selection that keeps RAW and JPEG apart: both halves are read
                        // together, so a RAW+JPEG shot is one photo here as it was on the card.
                        if SelectionSorting.isSelectionFolder(directory, fileManager: self.fileManager) {
                            let sorted = folders.filter { SelectionSorting.isSortedFolderName($0.lastPathComponent) }
                            folders.removeAll { sorted.contains($0) }
                            let pooled = Self.listSorted(sorted, fileManager: self.fileManager)
                            folders += pooled.listing.directories
                            for primary in pooled.primaries {
                                if Task.isCancelled { break }
                                if let ready = batcher.append(PhotoItem(url: primary, status: .candidate, modificationDate: pooled.listing.modificationDates[primary])) {
                                    continuation.yield(ready)
                                }
                            }
                            if let ready = batcher.flush() { continuation.yield(ready) }
                        }
                        let subdirectories = folders
                            .filter { !Self.isExcludedSubdirectory($0, excludedNames: excluded, excludedPaths: excludedPaths, fileManager: self.fileManager) }
                            .sorted { Self.naturalOrder($0.lastPathComponent, $1.lastPathComponent) }
                        // Push in reverse so the naturally-first subfolder is visited first.
                        pending.append(contentsOf: subdirectories.reversed())
                    }
                }

                if !Task.isCancelled, let ready = batcher.flush() {
                    continuation.yield(ready)
                }
                continuation.finish()
            }

            continuation.onTermination = { @Sendable _ in
                task.cancel()
                earlyTask.cancel()
            }
        }
    }

    /// The first photo of the first folder that has one, found by streaming the directory instead of
    /// listing it whole: the time does not grow with the folder. Only a photo that is certainly the
    /// primary of its group is taken (no derivative, no sibling of the same stem that outranks it),
    /// so the full pass, which skips that group, never shows the same photograph twice.
    static func quickFirstPhoto(
        root: URL,
        recursive: Bool,
        excludedNames: Set<String>,
        excludedPaths: Set<String>,
        fileManager: FileManager,
        maxCandidates: Int = 200
    ) -> (item: PhotoItem, key: String)? {
        let keys: [URLResourceKey] = [.isDirectoryKey, .isRegularFileKey, .contentModificationDateKey]
        var pending: [URL] = [root]
        var tried = 0
        while let directory = pending.popLast() {
            if Task.isCancelled { return nil }
            guard let entries = fileManager.enumerator(
                at: directory,
                includingPropertiesForKeys: keys,
                options: [.skipsHiddenFiles, .skipsSubdirectoryDescendants, .skipsPackageDescendants]
            ) else { continue }
            var subdirectories: [URL] = []
            while let entry = entries.nextObject() as? URL {
                if Task.isCancelled { return nil }
                guard let values = try? entry.resourceValues(forKeys: Set(keys)) else { continue }
                if values.isDirectory == true {
                    subdirectories.append(entry)
                    continue
                }
                guard values.isRegularFile == true, isImage(entry) else { continue }
                let stem = lowerStem(of: entry)
                if editBaseStem(of: stem) != nil { continue }
                tried += 1
                if tried > maxCandidates { return nil }
                if hasOutrankingSibling(entry, in: directory, fileManager: fileManager) { continue }
                let item = PhotoItem(url: entry, status: .candidate, modificationDate: values.contentModificationDate)
                return (item, "\(directory.path)|\(stem)")
            }
            if recursive {
                let walkable = subdirectories
                    .filter { !isExcludedSubdirectory($0, excludedNames: excludedNames, excludedPaths: excludedPaths, fileManager: fileManager) }
                    // The full pass pairs these two; one of them alone cannot tell a shot's primary.
                    .filter { SelectionSorting.sortedSelection(containing: $0, fileManager: fileManager) == nil }
                    .sorted { naturalOrder($0.lastPathComponent, $1.lastPathComponent) }
                pending.append(contentsOf: walkable.reversed())
            }
        }
        return nil
    }

    /// True when another photo of the same stem would be the group's primary instead of `candidate`
    /// (a RAW beside a JPEG, or the same rank with a smaller file name). Probes the known
    /// extensions by name, so the cost does not depend on the folder size.
    static func hasOutrankingSibling(_ candidate: URL, in directory: URL, fileManager: FileManager) -> Bool {
        let stem = candidate.deletingPathExtension().lastPathComponent
        let groupKey = stem.lowercased()
        let candidateName = candidate.lastPathComponent
        let candidateRank = primaryRank(candidate, groupKey: groupKey)
        for format in SupportedFormats.all {
            for ext in format.extensions {
                for variant in [ext, ext.uppercased()] {
                    let name = "\(stem).\(variant)"
                    if name.lowercased() == candidateName.lowercased() { continue }
                    let sibling = directory.appendingPathComponent(name)
                    guard fileManager.fileExists(atPath: sibling.path) else { continue }
                    let rank = primaryRank(sibling, groupKey: groupKey)
                    if rank < candidateRank || (rank == candidateRank && name < candidateName) { return true }
                }
            }
        }
        return false
    }

    /// Asynchronously scans the directory and returns all photo candidates,
    /// sorted naturally by filename (e.g. IMG_2 before IMG_10).
    public func scanDirectory(
        at directoryURL: URL,
        recursive: Bool = true
    ) async throws -> [PhotoItem] {
        var allItems: [PhotoItem] = []
        for await batch in scanStream(at: directoryURL, recursive: recursive, batchSize: 50, firstBatchSize: 50) {
            try Task.checkCancellation()
            allItems.append(contentsOf: batch)
        }

        return allItems.sorted {
            $0.filename.localizedStandardCompare($1.filename) == .orderedAscending
        }
    }

    // MARK: - Directory listing

    struct DirectoryListing {
        var files: [URL] = []
        var directories: [URL] = []
        /// Modification date per file, prefetched with the listing.
        var modificationDates: [URL: Date] = [:]
    }

    /// Lists one directory with prefetched resource values (one syscall batch per folder).
    static func list(directory: URL, fileManager: FileManager) -> DirectoryListing {
        let keys: [URLResourceKey] = [.isDirectoryKey, .isRegularFileKey, .isSymbolicLinkKey, .contentModificationDateKey]
        guard let entries = try? fileManager.contentsOfDirectory(
            at: directory,
            includingPropertiesForKeys: keys,
            options: [.skipsHiddenFiles]
        ) else {
            return DirectoryListing() // Unreadable folder: skip, never fatal.
        }

        var listing = DirectoryListing()
        listing.files.reserveCapacity(entries.count)
        for entry in entries {
            guard let values = try? entry.resourceValues(forKeys: Set(keys)) else { continue }
            if values.isDirectory == true {
                listing.directories.append(entry)
            } else if values.isRegularFile == true {
                listing.files.append(entry)
                if let date = values.contentModificationDate { listing.modificationDates[entry] = date }
            } else if values.isSymbolicLink == true {
                // Rare: a symlinked file. Resolve once; symlinked folders are not followed
                // (avoids cycles, matches FileManager.enumerator semantics).
                let resolved = entry.resolvingSymlinksInPath()
                if (try? resolved.resourceValues(forKeys: [.isRegularFileKey]))?.isRegularFile == true {
                    listing.files.append(entry)
                }
            }
        }
        return listing
    }

    /// The photos of a Selection's `RAW/` and `JPEG/` (`folders`), grouped across the two and
    /// returned in scan order: folder by folder, natural name order inside each.
    static func listSorted(_ folders: [URL], fileManager: FileManager) -> (primaries: [URL], listing: DirectoryListing) {
        var all = DirectoryListing()
        for folder in folders {
            let one = list(directory: folder, fileManager: fileManager)
            all.files += one.files
            all.directories += one.directories
            all.modificationDates.merge(one.modificationDates) { first, _ in first }
        }
        let byFolder = Dictionary(grouping: groupPrimaryPhotos(in: all.files)) { $0.deletingLastPathComponent().lastPathComponent }
        let primaries = byFolder.keys.sorted(by: naturalOrder).flatMap { byFolder[$0] ?? [] }
        return (primaries, all)
    }

    // MARK: - Companion grouping (pure, in-memory)

    /// Groups the files of **one directory** into photographs and returns the primary URL of
    /// each, in natural filename order.
    ///
    /// - Same stem, different extension (RAW+JPEG, `.xmp`) form one photograph.
    /// - `<stem>-Edit*` / `<stem>_edit*` / `<stem>-Enhanced-NR*` derivatives join `<stem>` when that capture exists.
    /// - Primary preference: original capture over derivative, RAW over rendered, then name.
    /// - Sidecars alone (orphan `.xmp`) never produce a photograph.
    public static func groupPrimaryPhotos(in files: [URL]) -> [URL] {
        let images = files.filter { isImage($0) }
        guard !images.isEmpty else { return [] }

        let captureStems = Set(images.map { lowerStem(of: $0) })

        var groups: [String: [URL]] = [:]
        for image in images {
            let stem = lowerStem(of: image)
            let key = editBaseStem(of: stem).flatMap { captureStems.contains($0) ? $0 : nil } ?? stem
            groups[key, default: []].append(image)
        }

        let primaries: [URL] = groups.map { key, members in
            members.min { lhs, rhs in
                let lhsRank = primaryRank(lhs, groupKey: key)
                let rhsRank = primaryRank(rhs, groupKey: key)
                if lhsRank != rhsRank { return lhsRank < rhsRank }
                return lhs.lastPathComponent < rhs.lastPathComponent
            }!
        }

        return primaries.sorted { naturalOrder($0.lastPathComponent, $1.lastPathComponent) }
    }

    static func isImage(_ url: URL) -> Bool {
        SupportedFormats.isPhoto(url)
    }

    static func isRAW(_ url: URL) -> Bool {
        SupportedFormats.isRAW(url)
    }

    static func lowerStem(of url: URL) -> String {
        url.deletingPathExtension().lastPathComponent.lowercased()
    }

    /// `"dsc0001-edit-2"` / `"dsc0001-enhanced-nr"` → `"dsc0001"`; `nil` when the stem is not a derivative.
    /// The marker must end the stem, optionally followed by `-N` / `_N`: `"dsc0001-editorial"` is
    /// another photo, not an edit of `dsc0001` (H-LJ-5).
    static func editBaseStem(of lowerStem: String) -> String? {
        let markers = ["-edit", "_edit", "-enhanced-nr", "_enhanced-nr"]
        var best: String?
        for marker in markers {
            var searchRange = lowerStem.startIndex..<lowerStem.endIndex
            while let found = lowerStem.range(of: marker, range: searchRange) {
                let base = String(lowerStem[..<found.lowerBound])
                let rest = lowerStem[found.upperBound...]
                let numbered = rest.count > 1 && (rest.first == "-" || rest.first == "_")
                    && rest.dropFirst().allSatisfy(\.isASCII) && rest.dropFirst().allSatisfy(\.isNumber)
                if !base.isEmpty, rest.isEmpty || numbered {
                    if let current = best, current.count <= base.count {} else { best = base }
                    break
                }
                searchRange = found.upperBound..<lowerStem.endIndex
            }
        }
        return best
    }

    /// Lower is better: 0 = original RAW, 1 = original rendered, 2 = derivative RAW, 3 = derivative.
    static func primaryRank(_ url: URL, groupKey: String) -> Int {
        let isDerivative = lowerStem(of: url) != groupKey
        return (isDerivative ? 2 : 0) + (isRAW(url) ? 0 : 1)
    }

    static func naturalOrder(_ lhs: String, _ rhs: String) -> Bool {
        lhs.localizedStandardCompare(rhs) == .orderedAscending
    }
}

/// Batch sizing policy for progressive emission: a tiny first batch, then a quick ramp
/// (×4) up to the steady-state size. Pure value type so the policy is unit-testable.
public struct ScanBatcher: Sendable {
    public let batchSize: Int
    private(set) var currentLimit: Int
    private var buffer: [PhotoItem] = []

    public init(firstBatchSize: Int, batchSize: Int) {
        self.batchSize = max(1, batchSize)
        self.currentLimit = max(1, min(firstBatchSize, self.batchSize))
    }

    /// Appends an item; returns a full batch when the current limit is reached.
    public mutating func append(_ item: PhotoItem) -> [PhotoItem]? {
        buffer.append(item)
        guard buffer.count >= currentLimit else { return nil }
        return emit()
    }

    /// Emits whatever is buffered (or `nil` when empty).
    public mutating func flush() -> [PhotoItem]? {
        buffer.isEmpty ? nil : emit()
    }

    private mutating func emit() -> [PhotoItem] {
        let out = buffer
        buffer.removeAll(keepingCapacity: true)
        currentLimit = min(batchSize, currentLimit * 4)
        return out
    }
}

/// Hand-over between the full listing and the early first photo of `DirectoryScanner.scanStream`.
/// The early path may emit only while the full pass has not started emitting; once the full pass
/// has listed its first folder it closes this object and learns which photo was already emitted
/// (`"<folder path>|<lower-cased stem>"`) so that photo's group is skipped.
final class EarlyFirstPhoto: @unchecked Sendable {  // every field is read and written under `lock`
    private let lock = NSLock()
    private var closed = false
    private var emittedKey: String?

    var isClosed: Bool { lock.withLock { closed } }

    /// Runs `body` (the stream yield) and records `key`, unless the full pass already closed this.
    func emit(key: String, yielding body: () -> Void) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard !closed else { return false }
        emittedKey = key
        body()
        return true
    }

    /// The full pass has its first listing: no early photo can follow. Returns the key of the one
    /// that was emitted before, if any.
    func close() -> String? {
        lock.lock()
        defer { lock.unlock() }
        closed = true
        return emittedKey
    }
}
