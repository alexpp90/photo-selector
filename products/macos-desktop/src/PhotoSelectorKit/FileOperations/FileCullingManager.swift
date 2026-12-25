import Foundation

/// Records the exact source URL and resulting Trash URL for a trashed file.
public struct TrashedFilePair: Sendable, Equatable {
    public let originalURL: URL
    public let trashedURL: URL

    public init(originalURL: URL, trashedURL: URL) {
        self.originalURL = originalURL
        self.trashedURL = trashedURL
    }
}

/// Errors encountered during file culling operations.
public enum FileCullingError: Error, LocalizedError, Sendable {
    case fileNotFound(URL)
    case directoryCreationFailed(URL, String)
    case moveFailed(source: URL, destination: URL, reason: String)
    case copyFailed(source: URL, destination: URL, reason: String)
    case trashFailed(url: URL, reason: String)
    /// The folder listing needed to find a photo's companions failed (H-LJ-10). Nothing was
    /// touched: acting on the photo alone would leave its RAW/JPEG twin, sidecar and edits behind.
    case companionDiscoveryFailed(url: URL, reason: String)
    case partialTrashRollbackFailed(url: URL, reason: String, remainingTrashedPairs: [TrashedFilePair])
    /// A move copied (and size-verified) a member to the destination but could not remove the original.
    /// The destination copies are kept; `unremovedSources` still exist at their original paths.
    /// `rollbackFailed` lists members that were moved and could not be put back after a later member
    /// failed (D-12): they stay in the destination folder and are part of `destinations`.
    case partialMove(destinations: [URL], unremovedSources: [URL], reason: String, rollbackFailed: [URL])

    public var errorDescription: String? {
        switch self {
        case .fileNotFound(let url):
            return "File not found at path: \(url.path)"
        case .directoryCreationFailed(let url, let reason):
            return "Failed to create directory at \(url.path): \(reason)"
        case .moveFailed(let src, let dst, let reason):
            return "Failed to move file from \(src.lastPathComponent) to \(dst.lastPathComponent): \(reason)"
        case .copyFailed(let src, let dst, let reason):
            return "Failed to copy file from \(src.lastPathComponent) to \(dst.lastPathComponent): \(reason)"
        case .companionDiscoveryFailed(let url, let reason):
            return "Could not list the folder of \(url.lastPathComponent) to find its companion files: \(reason). Nothing was changed."
        case .trashFailed(let url, let reason):
            return "Failed to move file to trash \(url.lastPathComponent): \(reason)"
        case .partialTrashRollbackFailed(let url, let reason, let remaining):
            return "Failed to move file to trash \(url.lastPathComponent): \(reason) (\(remaining.count) companion file(s) remain in Trash)"
        case .partialMove(_, let unremoved, let reason, let stranded):
            if !stranded.isEmpty {
                let names = stranded.map(\.lastPathComponent).joined(separator: ", ")
                return "Move interrupted — could not put back: \(names) (\(reason))"
            }
            let names = unremoved.map(\.lastPathComponent).joined(separator: ", ")
            return "Copied to the destination folder — original could not be removed: \(names) (\(reason))"
        }
    }
}

/// Abstraction for moving a file to the trash, enabling deterministic test injection without
/// environment-variable branches in production code.
public protocol TrashService: Sendable {
    func trash(_ url: URL) throws -> URL
}

/// Production trash implementation backed by `FileManager.default.trashItem`.
/// `@unchecked Sendable` because `FileManager` is not marked Sendable: the struct holds it in a
/// `let` and only calls `trashItem`, which the framework documents as thread-safe.
public struct SystemTrashService: TrashService, @unchecked Sendable {
    private let fileManager: FileManager

    public init(fileManager: FileManager = .default) {
        self.fileManager = fileManager
    }

    public func trash(_ url: URL) throws -> URL {
        var resultingURL: NSURL?
        do {
            try fileManager.trashItem(at: url, resultingItemURL: &resultingURL)
        } catch {
            throw FileCullingError.trashFailed(url: url, reason: error.localizedDescription)
        }
        guard let trashedURL = resultingURL as URL? else {
            throw FileCullingError.trashFailed(
                url: url,
                reason: "System trash did not return a resulting item URL."
            )
        }
        return trashedURL
    }
}

/// Manages culling file actions (Selection folder move/copy, system trash) and companion file discovery.
public final class FileCullingManager: @unchecked Sendable {

    // Why `@unchecked Sendable` is safe: every stored property is a `let`; the `FileManager` is
    // used by the one serial culling queue (or a test's own thread) and the probe is a pure function.
    private let fileManager: FileManager
    public let trashService: any TrashService
    /// Tells whether two paths are on the same volume; nil (production) asks the file system.
    /// A test injects one to exercise the cross-volume path on a single disk.
    private let sameVolumeProbe: (@Sendable (URL, URL) -> Bool)?

    public init(
        fileManager: FileManager = .default,
        trashService: any TrashService = SystemTrashService(),
        sameVolumeProbe: (@Sendable (URL, URL) -> Bool)? = nil
    ) {
        self.fileManager = fileManager
        self.trashService = trashService
        self.sameVolumeProbe = sameVolumeProbe
    }

    // MARK: - Verified move

    /// Moves `source` to `destination` (a name that does not exist yet). On one volume this is the
    /// atomic rename of `moveItem`. Across volumes `moveItem` would copy and unlink in one call, so
    /// nothing could check the copy first: here the copy is made, flushed to disk and compared with
    /// the source by size, and the source is removed only when that holds. A short or failed copy
    /// is deleted again and the source stays untouched (docs/shared/FILE_OPERATIONS.md §2).
    func moveVerified(at source: URL, to destination: URL) throws {
        guard !isOnSameVolume(source, destination) else {
            try fileManager.moveItem(at: source, to: destination)
            return
        }
        let existedBefore = fileManager.fileExists(atPath: destination.path)
        do {
            try fileManager.copyItem(at: source, to: destination)
            try flushToDisk(destination)
            let sourceSize = Self.byteSize(of: source, fileManager: fileManager)
            let copiedSize = Self.byteSize(of: destination, fileManager: fileManager)
            guard let sourceSize, let copiedSize, sourceSize == copiedSize else {
                throw IncompleteCopyError(
                    expected: sourceSize, found: copiedSize
                )
            }
        } catch {
            // Only a file this transfer created is cleaned up, never one that was already there.
            if !existedBefore { try? fileManager.removeItem(at: destination) }
            throw error
        }
        try fileManager.removeItem(at: source)
    }

    private struct IncompleteCopyError: LocalizedError {
        let expected: Int?
        let found: Int?
        var errorDescription: String? {
            "The copy on the other volume is incomplete (\(found.map(String.init) ?? "missing") of "
                + "\(expected.map(String.init) ?? "unknown") bytes); the original was kept"
        }
    }

    private static func byteSize(of url: URL, fileManager: FileManager) -> Int? {
        ((try? fileManager.attributesOfItem(atPath: url.path))?[.size] as? NSNumber)?.intValue
    }

    private func isOnSameVolume(_ first: URL, _ second: URL) -> Bool {
        if let sameVolumeProbe { return sameVolumeProbe(first, second) }
        let keys: Set<URLResourceKey> = [.volumeIdentifierKey]
        let a = try? first.resourceValues(forKeys: keys)
        let b = try? second.deletingLastPathComponent().resourceValues(forKeys: keys)
        // Unknown: keep the system's own move, as before.
        guard let idA = a?.volumeIdentifier, let idB = b?.volumeIdentifier else { return true }
        return idA.isEqual(idB)
    }

    /// Forces the copy to the device before the original goes. Only an I/O error counts as a
    /// failure: a volume that cannot flush (some network shares) is not a reason to refuse.
    private func flushToDisk(_ url: URL) throws {
        let descriptor = open(url.path, O_RDONLY)
        guard descriptor >= 0 else { return }
        defer { close(descriptor) }
        if fcntl(descriptor, F_FULLFSYNC) != 0, fsync(descriptor) != 0, errno == EIO {
            throw CocoaError(.fileWriteUnknown)
        }
    }

    // MARK: - Companion File Discovery

    /// Finds all companion files associated with the specified primary photo file in the same directory.
    /// Includes RAW+JPEG pairs, XMP sidecars, and Lightroom edits (-Edit.*).
    ///
    /// Display-only callers use this: when the folder cannot be listed it returns the photo alone.
    /// Anything that moves, copies or trashes uses `discoverCompanions(for:)`, which throws instead.
    /// - Parameter photoURL: The primary photo file URL.
    /// - Returns: An array of URLs including the primary photo and all discovered companions.
    public func findCompanionFiles(for photoURL: URL) -> [URL] {
        (try? discoverCompanions(for: photoURL)) ?? [photoURL]
    }

    /// Companion discovery that reports a failed folder listing (`companionDiscoveryFailed`)
    /// rather than pretending the photo has none (H-LJ-10).
    ///
    /// A companion is a regular file next to the photo: the same stem with a photo or sidecar
    /// extension, `<file>.xmp`, or a derivative whose stem is the photo's stem plus exactly
    /// `-Edit` / `_Edit` / `-Enhanced-NR` / `_Enhanced-NR` (and an optional `-N`). A folder, a
    /// `.mov` or an `-editorial` file that merely shares the stem is not one (H-LJ-5;
    /// `testdata/formats/companions.json`).
    public func discoverCompanions(for photoURL: URL) throws -> [URL] {
        // Resolve the *folder* only: a symlinked photo's companions are its neighbours in the
        // folder being culled, not the files next to the link target.
        let parentDir = photoURL.standardizedFileURL.deletingLastPathComponent().resolvingSymlinksInPath()
        let canonicalPrimary = parentDir.appendingPathComponent(photoURL.lastPathComponent)
        // (folder to list, folder the companions are named in). In a Selection that keeps RAW and
        // JPEG apart the other half of the shot is in the sibling folder.
        let baseDir = photoURL.deletingLastPathComponent()
        var folders = [(listed: parentDir, named: baseDir)]
        if let sibling = SelectionSorting.siblingFolder(of: parentDir, fileManager: fileManager) {
            folders.append((
                listed: sibling,
                named: baseDir.deletingLastPathComponent().appendingPathComponent(sibling.lastPathComponent, isDirectory: true)
            ))
        }
        var contents: [(file: URL, named: URL)] = []
        do {
            for folder in folders {
                contents += try fileManager.contentsOfDirectory(
                    at: folder.listed,
                    includingPropertiesForKeys: [.isDirectoryKey],
                    options: [.skipsHiddenFiles]
                ).map { (file: $0, named: folder.named) }
            }
        } catch {
            throw FileCullingError.companionDiscoveryFailed(url: photoURL, reason: error.localizedDescription)
        }

        let primaryFilename = canonicalPrimary.lastPathComponent
        let stemLower = canonicalPrimary.deletingPathExtension().lastPathComponent.lowercased()
        let dotXmp = primaryFilename.lowercased() + ".xmp"

        var companions = Set<URL>()

        for (rawCandidate, namedFolder) in contents {
            let candidateName = rawCandidate.lastPathComponent
            if candidateName == primaryFilename { continue }
            // A folder never travels with a photo, whatever it is called.
            if (try? rawCandidate.resourceValues(forKeys: [.isDirectoryKey]))?.isDirectory == true { continue }
            let candidateNameLower = candidateName.lowercased()
            let candidateStemLower = rawCandidate.deletingPathExtension().lastPathComponent.lowercased()
            let candidateURL = namedFolder.appendingPathComponent(candidateName)

            // 1. Same stem, a photo or sidecar extension (DSC0001.ARW -> DSC0001.JPG, DSC0001.xmp).
            //    Any other extension (a video, a text file) shares the name, not the shot.
            if candidateStemLower == stemLower, Self.isCompanionExtension(rawCandidate) {
                companions.insert(candidateURL)
                continue
            }

            // 2. Full filename + .xmp sidecar (DSC0001.ARW.xmp)
            if candidateNameLower == dotXmp {
                companions.insert(candidateURL)
                continue
            }

            // 3. Lightroom edits and Enhanced-NR derivatives (DSC0001-Edit.tif, DSC0001-Edit.xmp,
            //    DSC0001-Enhanced-NR.dng); "DSC0001-Editorial.jpg" is another photo.
            if DirectoryScanner.editBaseStem(of: candidateStemLower) == stemLower {
                companions.insert(candidateURL)
            }
        }

        // Primary first, then companions by name; the path decides between two of one name (one in
        // `RAW/`, one in `JPEG/`), so every call lists them in the same order.
        let others = companions.sorted { ($0.lastPathComponent, $0.path) < ($1.lastPathComponent, $1.path) }
        return [photoURL] + others
    }

    private static func isCompanionExtension(_ url: URL) -> Bool {
        SupportedFormats.isPhoto(url) || SupportedFormats.sidecarExtensions.contains(url.pathExtension.lowercased())
    }

    // MARK: - Collision-Free Bundle Naming

    /// Applies a numeric collision suffix (`-2`, `-3`, …) to a primary or companion filename
    /// while preserving companion pairing for standard files, double-extension `.xmp` sidecars,
    /// and Lightroom/Capture One `-Edit` / `_Edit` derivatives.
    ///
    /// Examples for `primaryStem = "IMG_0001"`, `suffix = 2`:
    /// - `"IMG_0001.CR3"` -> `"IMG_0001-2.CR3"`
    /// - `"IMG_0001.JPG"` -> `"IMG_0001-2.JPG"`
    /// - `"IMG_0001.xmp"` -> `"IMG_0001-2.xmp"`
    /// - `"IMG_0001.CR3.xmp"` -> `"IMG_0001-2.CR3.xmp"`
    /// - `"IMG_0001-Edit.tif"` -> `"IMG_0001-2-Edit.tif"`
    /// - `"IMG_0001_Edit.tif"` -> `"IMG_0001-2_Edit.tif"`
    /// - `"IMG_0001-Edit.xmp"` -> `"IMG_0001-2-Edit.xmp"`
    public static func suffixedCompanionFilename(
        _ filename: String,
        primaryStem: String,
        suffix: Int
    ) -> String {
        if !primaryStem.isEmpty,
           let prefixRange = filename.range(of: primaryStem, options: [.caseInsensitive, .anchored]) {
            let stemPart = filename[prefixRange]
            let remainder = filename[prefixRange.upperBound...]
            if remainder.isEmpty || remainder.first == "." || remainder.first == "-" || remainder.first == "_" {
                return "\(stemPart)-\(suffix)\(remainder)"
            }
        }

        let ext = (filename as NSString).pathExtension
        let base = (filename as NSString).deletingPathExtension
        return ext.isEmpty ? "\(filename)-\(suffix)" : "\(base)-\(suffix).\(ext)"
    }

    private func isSameCanonicalFile(_ a: URL, _ b: URL) -> Bool {
        let canonicalA = a.standardizedFileURL.resolvingSymlinksInPath()
        let canonicalB = b.standardizedFileURL.resolvingSymlinksInPath()
        return (a.standardizedFileURL.path == b.standardizedFileURL.path)
            || (canonicalA.path.caseInsensitiveCompare(canonicalB.path) == .orderedSame)
    }

    /// Resolves collision-free destination URLs in `selectionDir` for all existing files in `targets`,
    /// each in its `RAW/` or `JPEG/` subfolder when `separatesRawAndJpeg`.
    /// If any non-self target collides at its unsuffixed destination name, the entire bundle receives
    /// the lowest integer suffix `N >= 2` for which every member's destination path is free.
    private func resolveBundleDestinations(
        for targets: [URL],
        primary: URL,
        in selectionDir: URL,
        separatesRawAndJpeg: Bool
    ) -> [(source: URL, destination: URL, isSelfTransfer: Bool)] {
        let existingTargets = targets.filter { fileManager.fileExists(atPath: $0.path) }
        guard !existingTargets.isEmpty else { return [] }
        let primaryStem = primary.deletingPathExtension().lastPathComponent
        func folder(for file: URL) -> URL {
            guard separatesRawAndJpeg,
                  let sub = SelectionSorting.subfolder(for: file, primary: primary, bundle: existingTargets) else { return selectionDir }
            return selectionDir.appendingPathComponent(sub, isDirectory: true)
        }

        var initialItems: [(source: URL, unsuffixedDestination: URL, isSelfTransfer: Bool)] = []
        var hasCollision = false

        for target in existingTargets {
            let unsuffixedDest = folder(for: target).appendingPathComponent(target.lastPathComponent)
            let isSelf = isSameCanonicalFile(target, unsuffixedDest)
            if !isSelf && fileManager.fileExists(atPath: unsuffixedDest.path) {
                hasCollision = true
            }
            initialItems.append((source: target, unsuffixedDestination: unsuffixedDest, isSelfTransfer: isSelf))
        }

        guard hasCollision else {
            return withoutSharedDestinations(initialItems.map {
                (source: $0.source, destination: $0.unsuffixedDestination, isSelfTransfer: $0.isSelfTransfer)
            })
        }

        var suffix = 2
        while true {
            let allFree = initialItems.allSatisfy { item in
                if item.isSelfTransfer { return true }
                let suffixedName = Self.suffixedCompanionFilename(
                    item.source.lastPathComponent,
                    primaryStem: primaryStem,
                    suffix: suffix
                )
                let candidateDest = folder(for: item.source).appendingPathComponent(suffixedName)
                return !fileManager.fileExists(atPath: candidateDest.path)
            }
            if allFree {
                break
            }
            suffix += 1
        }

        return withoutSharedDestinations(initialItems.map { item in
            if item.isSelfTransfer {
                return (source: item.source, destination: item.unsuffixedDestination, isSelfTransfer: true)
            }
            let suffixedName = Self.suffixedCompanionFilename(
                item.source.lastPathComponent,
                primaryStem: primaryStem,
                suffix: suffix
            )
            let dest = folder(for: item.source).appendingPathComponent(suffixedName)
            return (source: item.source, destination: dest, isSelfTransfer: false)
        })
    }

    /// Two members can carry one name when they come from `RAW/` and `JPEG/` of an opened Selection
    /// (an `A.xmp` in each). The second gets its own numeric suffix, or the transfer could never run.
    private func withoutSharedDestinations(
        _ plan: [(source: URL, destination: URL, isSelfTransfer: Bool)]
    ) -> [(source: URL, destination: URL, isSelfTransfer: Bool)] {
        var taken = Set<String>()
        return plan.map { item in
            var destination = item.destination
            var suffix = 2
            while taken.contains(destination.path.lowercased())
                || (destination != item.destination && fileManager.fileExists(atPath: destination.path)) {
                let name = item.destination.lastPathComponent as NSString
                destination = item.destination.deletingLastPathComponent()
                    .appendingPathComponent("\(name.deletingPathExtension)-\(suffix).\(name.pathExtension)")
                suffix += 1
            }
            taken.insert(destination.path.lowercased())
            return (source: item.source, destination: destination, isSelfTransfer: item.isSelfTransfer)
        }
    }

    // MARK: - Move to Selection

    /// Marker filename placed inside any Selection folder created or used as a destination.
    public static let selectionMarkerFilename = DirectoryScanner.selectionMarkerFilename

    /// Writes an empty `.photoselector-selection` marker file inside `selectionDir` if not already present.
    private func writeSelectionMarkerIfNeeded(in selectionDir: URL) {
        let markerURL = selectionDir.appendingPathComponent(Self.selectionMarkerFilename)
        if !fileManager.fileExists(atPath: markerURL.path) {
            try? Data().write(to: markerURL, options: .atomic)
        }
    }

    /// Creates the folders a transfer writes into (`RAW/`, `JPEG/`) before the first file is touched.
    private func createFolders(of destinations: [URL]) throws {
        for folder in Set(destinations.map { $0.deletingLastPathComponent() }) {
            var isDirectory: ObjCBool = false
            if fileManager.fileExists(atPath: folder.path, isDirectory: &isDirectory), isDirectory.boolValue { continue }
            do {
                try fileManager.createDirectory(at: folder, withIntermediateDirectories: true)
            } catch {
                throw FileCullingError.directoryCreationFailed(folder, error.localizedDescription)
            }
        }
    }

    /// Moves the primary photo and all associated companion files to `<rootURL>/Selection/`.
    /// Never overwrites existing files: if any bundle member collides in `Selection/`, the entire
    /// bundle receives a shared numeric suffix (`-2`, `-3`, …).
    /// - Parameters:
    ///   - photoURL: The primary photo URL to move.
    ///   - rootURL: The root album / SD card directory.
    ///   - separatesRawAndJpeg: File into `RAW/` and `JPEG/` inside the Selection folder (`SelectionSorting`).
    /// - Returns: The list of destination file URLs moved into the Selection folder.
    public func moveToSelection(
        photoURL: URL,
        rootURL: URL,
        destinationFolderName: String = AppSettingsDefaults.cullingDestinationFolderName,
        separatesRawAndJpeg: Bool = false
    ) throws -> [URL] {
        guard fileManager.fileExists(atPath: photoURL.path) else {
            throw FileCullingError.fileNotFound(photoURL)
        }
        // List the folder before touching anything: when it cannot be read the photo's companions
        // are unknown, and the action refuses rather than leave them behind (H-LJ-10).
        let targets = try discoverCompanions(for: photoURL)

        let selectionDir = CullingDestinationResolver.selectionFolder(in: rootURL, named: destinationFolderName)
        if !fileManager.fileExists(atPath: selectionDir.path) {
            do {
                try fileManager.createDirectory(at: selectionDir, withIntermediateDirectories: true)
            } catch {
                throw FileCullingError.directoryCreationFailed(selectionDir, error.localizedDescription)
            }
        }
        writeSelectionMarkerIfNeeded(in: selectionDir)

        let resolvedPlan = resolveBundleDestinations(
            for: targets,
            primary: photoURL,
            in: selectionDir,
            separatesRawAndJpeg: separatesRawAndJpeg
        )
        try createFolders(of: resolvedPlan.map(\.destination))

        var movedURLs: [URL] = []
        var movedPairs: [(source: URL, destination: URL)] = []
        // Members whose verified copy is at the destination while the original could not be removed.
        var unremovedPairs: [(source: URL, destination: URL)] = []
        var firstUnremovedReason: String?

        for item in resolvedPlan {
            // Guard against self-move: if target already resides at destination,
            // preserve the file without deletion or redundant filesystem move.
            if item.isSelfTransfer {
                movedURLs.append(item.destination)
                continue
            }

            do {
                try moveVerified(at: item.source, to: item.destination)
                movedURLs.append(item.destination)
                movedPairs.append((source: item.source, destination: item.destination))
            } catch {
                // A cross-volume move that copied the file but could not remove the original
                // leaves a verified copy. That copy is never deleted to force a rollback
                // (docs/shared/FILE_OPERATIONS.md §4): keep it and report a partial result.
                if hasVerifiedCopyWithSurvivingSource(source: item.source, destination: item.destination) {
                    movedURLs.append(item.destination)
                    unremovedPairs.append((source: item.source, destination: item.destination))
                    firstUnremovedReason = firstUnremovedReason ?? error.localizedDescription
                    continue
                }
                // Roll back all previously moved companion files in this transaction. A member that
                // cannot be put back stays in the destination folder; it is reported, never dropped.
                var stranded: [URL] = []
                for pair in movedPairs.reversed() {
                    if fileManager.fileExists(atPath: pair.destination.path) {
                        do {
                            try moveVerified(at: pair.destination, to: pair.source)
                        } catch {
                            stranded.append(pair.destination)
                        }
                    }
                }
                if !stranded.isEmpty || !unremovedPairs.isEmpty {
                    let keep = Set((stranded + unremovedPairs.map(\.destination)).map(\.path))
                    throw FileCullingError.partialMove(
                        destinations: movedURLs.filter { keep.contains($0.path) },
                        unremovedSources: unremovedPairs.map(\.source),
                        reason: error.localizedDescription,
                        rollbackFailed: stranded.reversed()
                    )
                }
                throw FileCullingError.moveFailed(
                    source: item.source,
                    destination: item.destination,
                    reason: error.localizedDescription
                )
            }
        }

        if !unremovedPairs.isEmpty {
            throw FileCullingError.partialMove(
                destinations: movedURLs,
                unremovedSources: unremovedPairs.map(\.source),
                reason: firstUnremovedReason ?? "the original could not be removed",
                rollbackFailed: []
            )
        }
        return movedURLs
    }

    /// True when `destination` (a name that did not exist before this move) holds a complete copy of
    /// `source` — same non-zero byte size — and `source` is still there.
    private func hasVerifiedCopyWithSurvivingSource(source: URL, destination: URL) -> Bool {
        guard fileManager.fileExists(atPath: source.path),
              fileManager.fileExists(atPath: destination.path),
              let sourceSize = (try? fileManager.attributesOfItem(atPath: source.path))?[.size] as? NSNumber,
              let destinationSize = (try? fileManager.attributesOfItem(atPath: destination.path))?[.size] as? NSNumber
        else { return false }
        return sourceSize.intValue > 0 && sourceSize == destinationSize
    }

    // MARK: - Copy to Selection

    /// Copies the primary photo and all associated companion files to `<rootURL>/Selection/`.
    /// Never overwrites existing files: if any bundle member collides in `Selection/`, the entire
    /// bundle receives a shared numeric suffix (`-2`, `-3`, …).
    /// - Parameters:
    ///   - photoURL: The primary photo URL to copy.
    ///   - rootURL: The root album / SD card directory.
    ///   - separatesRawAndJpeg: File into `RAW/` and `JPEG/` inside the Selection folder (`SelectionSorting`).
    /// - Returns: The list of destination file URLs copied into the Selection folder.
    public func copyToSelection(
        photoURL: URL,
        rootURL: URL,
        destinationFolderName: String = AppSettingsDefaults.cullingDestinationFolderName,
        separatesRawAndJpeg: Bool = false
    ) throws -> [URL] {
        guard fileManager.fileExists(atPath: photoURL.path) else {
            throw FileCullingError.fileNotFound(photoURL)
        }
        // List the folder before touching anything: when it cannot be read the photo's companions
        // are unknown, and the action refuses rather than leave them behind (H-LJ-10).
        let targets = try discoverCompanions(for: photoURL)

        let selectionDir = CullingDestinationResolver.selectionFolder(in: rootURL, named: destinationFolderName)
        if !fileManager.fileExists(atPath: selectionDir.path) {
            do {
                try fileManager.createDirectory(at: selectionDir, withIntermediateDirectories: true)
            } catch {
                throw FileCullingError.directoryCreationFailed(selectionDir, error.localizedDescription)
            }
        }
        writeSelectionMarkerIfNeeded(in: selectionDir)

        let resolvedPlan = resolveBundleDestinations(
            for: targets,
            primary: photoURL,
            in: selectionDir,
            separatesRawAndJpeg: separatesRawAndJpeg
        )
        try createFolders(of: resolvedPlan.map(\.destination))

        var copiedURLs: [URL] = []
        var copiedDestinations: [URL] = []

        for item in resolvedPlan {
            // Guard against self-copy: if target already resides at destination,
            // preserve the file without deletion or redundant filesystem copy.
            if item.isSelfTransfer {
                copiedURLs.append(item.destination)
                continue
            }

            do {
                try fileManager.copyItem(at: item.source, to: item.destination)
                copiedURLs.append(item.destination)
                copiedDestinations.append(item.destination)
            } catch {
                // Clean up a partial destination file created by this failed copy itself, but never
                // a file that another writer put on the wanted name between name resolution and the
                // create: that is what a "file exists" failure means, and it is not ours to delete.
                if !Self.isFileExistsError(error), fileManager.fileExists(atPath: item.destination.path) {
                    try? fileManager.removeItem(at: item.destination)
                }
                for createdDestination in copiedDestinations.reversed() {
                    if fileManager.fileExists(atPath: createdDestination.path) {
                        // Clean up companion replica created earlier in this failed copy transaction itself
                        try? fileManager.removeItem(at: createdDestination)
                    }
                }
                throw FileCullingError.copyFailed(
                    source: item.source,
                    destination: item.destination,
                    reason: error.localizedDescription
                )
            }
        }

        return copiedURLs
    }

    /// True when `error` says the destination name was already taken (`EEXIST` / Cocoa "file exists").
    static func isFileExistsError(_ error: Error) -> Bool {
        let ns = error as NSError
        if ns.domain == NSCocoaErrorDomain, ns.code == NSFileWriteFileExistsError { return true }
        if ns.domain == NSPOSIXErrorDomain, ns.code == Int(EEXIST) { return true }
        if let underlying = ns.userInfo[NSUnderlyingErrorKey] as? NSError, underlying !== ns {
            return isFileExistsError(underlying)
        }
        return false
    }

    // MARK: - Move to Trash

    /// Sends the primary photo and all associated companion files to the macOS system trash,
    /// returning the exact `(originalURL, trashedURL)` pairs for non-destructive undo.
    /// If trashing a companion fails mid-bundle, previously trashed members are rolled back
    /// using non-overwriting `moveItem` (with collision-free suffixing if the original path
    /// became occupied). If any rollback itself fails, throws `.partialTrashRollbackFailed`
    /// carrying the remaining trashed pairs so the caller preserves the undo entry.
    public func moveToTrashWithPairs(photoURL: URL, rejectsFolder: URL? = nil) throws -> [TrashedFilePair] {
        guard fileManager.fileExists(atPath: photoURL.path) else {
            throw FileCullingError.fileNotFound(photoURL)
        }
        // A reject goes into the Rejected folder when the user chose that; the undo is the same.
        let trashService: any TrashService = rejectsFolder.map {
            RejectedFolderService(folder: $0, fileManager: fileManager)
        } ?? self.trashService

        let targets = try discoverCompanions(for: photoURL)
        let primaryStem = photoURL.deletingPathExtension().lastPathComponent
        var trashedPairs: [TrashedFilePair] = []

        for target in targets {
            guard fileManager.fileExists(atPath: target.path) else { continue }
            do {
                let res = try trashService.trash(target)
                trashedPairs.append(TrashedFilePair(originalURL: target, trashedURL: res))
            } catch {
                let remainingTrashed = rollbackTrashedPairs(
                    trashedPairs,
                    primaryStem: primaryStem
                )
                if !remainingTrashed.isEmpty {
                    let reason = (error as? FileCullingError)?.errorDescription ?? error.localizedDescription
                    throw FileCullingError.partialTrashRollbackFailed(
                        url: target,
                        reason: reason,
                        remainingTrashedPairs: remainingTrashed
                    )
                }
                if let cullingError = error as? FileCullingError {
                    throw cullingError
                }
                throw FileCullingError.trashFailed(url: target, reason: error.localizedDescription)
            }
        }

        return trashedPairs
    }

    /// Sends the primary photo and all associated companion files to the macOS system trash.
    /// - Parameter photoURL: The primary photo URL to trash.
    /// - Returns: The list of resulting URLs in the trash.
    public func moveToTrash(photoURL: URL) throws -> [URL] {
        try moveToTrashWithPairs(photoURL: photoURL).map(\.trashedURL)
    }

    /// Rolls back already-trashed companion files to their own folders without overwriting any
    /// newly created files at their original paths, and returns any `TrashedFilePair`s whose
    /// rollback failed (meaning those files remain in the Trash and must stay undoable).
    private func rollbackTrashedPairs(
        _ pairs: [TrashedFilePair],
        primaryStem: String
    ) -> [TrashedFilePair] {
        guard !pairs.isEmpty else { return [] }

        let anyOccupied = pairs.contains { fileManager.fileExists(atPath: $0.originalURL.path) }
        let targetDestinations: [URL]
        if !anyOccupied {
            targetDestinations = pairs.map(\.originalURL)
        } else {
            var suffix = 2
            while true {
                let allFree = pairs.allSatisfy { pair in
                    let suffixedName = Self.suffixedCompanionFilename(
                        pair.originalURL.lastPathComponent,
                        primaryStem: primaryStem,
                        suffix: suffix
                    )
                    let candidateDest = pair.originalURL.deletingLastPathComponent().appendingPathComponent(suffixedName)
                    return !fileManager.fileExists(atPath: candidateDest.path)
                }
                if allFree {
                    break
                }
                suffix += 1
            }
            targetDestinations = pairs.map { pair in
                let suffixedName = Self.suffixedCompanionFilename(
                    pair.originalURL.lastPathComponent,
                    primaryStem: primaryStem,
                    suffix: suffix
                )
                return pair.originalURL.deletingLastPathComponent().appendingPathComponent(suffixedName)
            }
        }

        var remainingInReverse: [TrashedFilePair] = []
        for (pair, restoreDest) in zip(pairs, targetDestinations).reversed() {
            guard fileManager.fileExists(atPath: pair.trashedURL.path) else { continue }
            do {
                try fileManager.moveItem(at: pair.trashedURL, to: restoreDest)
            } catch {
                remainingInReverse.append(pair)
            }
        }
        return remainingInReverse.reversed()
    }
}
