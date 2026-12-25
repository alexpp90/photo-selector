import Foundation

/// Which folder inside `Selection/` a file belongs in when RAW and JPEG are kept apart
/// (docs/shared/FILE_OPERATIONS.md §1): `RAW/`, `JPEG/`, or the Selection folder itself for every
/// other format. A sidecar or an edit goes where its shot's RAW is, so a file's own type never
/// splits it from its shot.
///
/// The two folders are still one Selection: `sortedSelection(containing:)` lets the scanner and the
/// companion search pair `RAW/IMG_1.ARW` with `JPEG/IMG_1.JPG` when the keepers are opened again.
public enum SelectionSorting {
    public static let rawFolderName = "RAW"
    public static let jpegFolderName = "JPEG"
    static let folderNames = [rawFolderName, jpegFolderName]

    /// The subfolder for `file`, a member of the bundle `bundle` led by `primary`; nil = the
    /// Selection folder itself.
    public static func subfolder(for file: URL, primary: URL, bundle: [URL]) -> String? {
        if SupportedFormats.isRAW(file) { return rawFolderName }
        let isSidecar = SupportedFormats.sidecarExtensions.contains(file.pathExtension.lowercased())
        let isDerivative = DirectoryScanner.editBaseStem(of: DirectoryScanner.lowerStem(of: file))
            == DirectoryScanner.lowerStem(of: primary)
        guard isSidecar || isDerivative else { return subfolderByType(file) }
        return bundle.contains(where: SupportedFormats.isRAW) ? rawFolderName : subfolderByType(primary)
    }

    private static func subfolderByType(_ file: URL) -> String? {
        if SupportedFormats.isRAW(file) { return rawFolderName }
        return ["jpg", "jpeg"].contains(file.pathExtension.lowercased()) ? jpegFolderName : nil
    }

    /// True for a folder carrying the Selection marker file.
    static func isSelectionFolder(_ folder: URL, fileManager: FileManager) -> Bool {
        fileManager.fileExists(atPath: folder.appendingPathComponent(DirectoryScanner.selectionMarkerFilename).path)
    }

    static func isSortedFolderName(_ name: String) -> Bool {
        folderNames.contains { $0.caseInsensitiveCompare(name) == .orderedSame }
    }

    /// The Selection folder when `folder` is its `RAW/` or `JPEG/`; nil for any other folder. A
    /// folder that is merely called "RAW" on a card has no marked parent and is left alone.
    static func sortedSelection(containing folder: URL, fileManager: FileManager = .default) -> URL? {
        guard isSortedFolderName(folder.lastPathComponent) else { return nil }
        let parent = folder.deletingLastPathComponent()
        return isSelectionFolder(parent, fileManager: fileManager) ? parent : nil
    }

    /// The other one of `RAW/` and `JPEG/` when `folder` is one of them and the other exists.
    static func siblingFolder(of folder: URL, fileManager: FileManager = .default) -> URL? {
        guard let selection = sortedSelection(containing: folder, fileManager: fileManager),
              let other = folderNames.first(where: { $0.caseInsensitiveCompare(folder.lastPathComponent) != .orderedSame })
        else { return nil }
        let sibling = selection.appendingPathComponent(other, isDirectory: true)
        var isDirectory: ObjCBool = false
        return fileManager.fileExists(atPath: sibling.path, isDirectory: &isDirectory) && isDirectory.boolValue ? sibling : nil
    }

    /// Where a member of a moved bundle came from: the folder of its primary photo, except that a
    /// bundle taken out of a sorted Selection goes back to `RAW/` and `JPEG/`.
    static func originalFolder(
        ofFileNamed name: String, primary: URL, bundleNames: [String], fileManager: FileManager = .default
    ) -> URL {
        let folder = primary.deletingLastPathComponent()
        guard name != primary.lastPathComponent, siblingFolder(of: folder, fileManager: fileManager) != nil,
              let selection = sortedSelection(containing: folder, fileManager: fileManager)
        else { return folder }
        let bundle = bundleNames.map { folder.appendingPathComponent($0) }
        guard let sub = subfolder(for: folder.appendingPathComponent(name), primary: primary, bundle: bundle) else { return folder }
        return selection.appendingPathComponent(sub, isDirectory: true)
    }
}
