import Testing
import Foundation
@testable import PhotoSelectorKit

/// Move and Copy file into `Selection/RAW` and `Selection/JPEG` (REQ-MAC-CULL.10,
/// docs/shared/FILE_OPERATIONS.md §1), and a sorted Selection still shows and handles a RAW+JPEG
/// shot as one photo.
@Suite("RAW and JPEG go to separate folders and stay one photo")
struct SelectionSortingTests {
    private let fm = FileManager.default

    private func makeFolder(_ names: [String]) throws -> URL {
        let root = fm.temporaryDirectory.standardizedFileURL.resolvingSymlinksInPath()
            .appendingPathComponent("Sorting_\(UUID().uuidString)", isDirectory: true)
        try fm.createDirectory(at: root, withIntermediateDirectories: true)
        for name in names { try Data(name.utf8).write(to: root.appendingPathComponent(name)) }
        return root
    }

    /// Every visible file under `root`, relative to it.
    private func files(in root: URL) -> Set<String> {
        let all = (fm.enumerator(atPath: root.path)?.allObjects as? [String]) ?? []
        return Set(all.filter { path in
            var isDirectory: ObjCBool = false
            _ = fm.fileExists(atPath: root.appendingPathComponent(path).path, isDirectory: &isDirectory)
            return !isDirectory.boolValue && !(path as NSString).lastPathComponent.hasPrefix(".")
        })
    }

    private func trashActor(_ root: URL) -> AsyncCullingActor {
        AsyncCullingActor(trashService: DirectoryTrashService(trashDirectory: root.appendingPathComponent(".SimulatedTrash")))
    }

    static let bundle = ["A.ARW", "A.JPG", "A.xmp", "A.ARW.xmp", "A-Edit.tif", "A-Edit.jpg", "A-Enhanced-NR.dng"]
    static let sorted: Set<String> = [
        "Selection/RAW/A.ARW", "Selection/JPEG/A.JPG", "Selection/RAW/A.xmp", "Selection/RAW/A.ARW.xmp",
        "Selection/RAW/A-Edit.tif", "Selection/RAW/A-Edit.jpg", "Selection/RAW/A-Enhanced-NR.dng",
    ]

    @Test("REQ-MAC-CULL.10: RAW to RAW/, JPEG to JPEG/, sidecars and edits with the RAW", arguments: [CullingActionType.move, .copy])
    func bundleIsSorted(action: CullingActionType) throws {
        let root = try makeFolder(Self.bundle)
        defer { try? fm.removeItem(at: root) }
        let photo = root.appendingPathComponent("A.ARW")
        let manager = FileCullingManager()
        if action == .move {
            _ = try manager.moveToSelection(photoURL: photo, rootURL: root, separatesRawAndJpeg: true)
        } else {
            _ = try manager.copyToSelection(photoURL: photo, rootURL: root, separatesRawAndJpeg: true)
        }
        #expect(files(in: root) == (action == .move ? Self.sorted : Self.sorted.union(Self.bundle)))
    }

    @Test("REQ-MAC-CULL.10: without a RAW, sidecar and edit follow the JPEG; other formats stay in the Selection folder")
    func noRaw() throws {
        let root = try makeFolder(["B.JPG", "B.xmp", "B-Edit.tif", "C.HEIC", "C.xmp"])
        defer { try? fm.removeItem(at: root) }
        for name in ["B.JPG", "C.HEIC"] {
            _ = try FileCullingManager().moveToSelection(photoURL: root.appendingPathComponent(name), rootURL: root, separatesRawAndJpeg: true)
        }
        #expect(files(in: root) == [
            "Selection/JPEG/B.JPG", "Selection/JPEG/B.xmp", "Selection/JPEG/B-Edit.tif", "Selection/C.HEIC", "Selection/C.xmp",
        ])
        #expect(!fm.fileExists(atPath: root.appendingPathComponent("Selection/RAW").path), "no empty folder")
    }

    @Test("REQ-MAC-CULL.10: a name taken in one subfolder suffixes the whole bundle in both")
    func collisionIsBundleWide() throws {
        let root = try makeFolder(["A.ARW", "A.JPG"])
        defer { try? fm.removeItem(at: root) }
        let jpegs = root.appendingPathComponent("Selection/JPEG", isDirectory: true)
        try fm.createDirectory(at: jpegs, withIntermediateDirectories: true)
        try Data("OLD".utf8).write(to: jpegs.appendingPathComponent("A.JPG"))
        _ = try FileCullingManager().moveToSelection(photoURL: root.appendingPathComponent("A.ARW"), rootURL: root, separatesRawAndJpeg: true)
        #expect(files(in: root) == ["Selection/JPEG/A.JPG", "Selection/JPEG/A-2.JPG", "Selection/RAW/A-2.ARW"])
        #expect(try String(contentsOf: jpegs.appendingPathComponent("A.JPG"), encoding: .utf8) == "OLD")
    }

    @Test("REQ-MAC-CULL.10: Undo brings every file home", arguments: [CullingActionType.move, .copy])
    func undo(action: CullingActionType) async throws {
        let root = try makeFolder(Self.bundle)
        defer { try? fm.removeItem(at: root) }
        let actor = AsyncCullingActor()
        let job = CullingJob(
            photoID: UUID(), actionType: action, primaryURL: root.appendingPathComponent("A.ARW"), rootURL: root,
            separatesRawAndJpeg: true)
        let record = try #require(try await actor.enqueue(job))
        _ = try await actor.undo(record: record)
        #expect(files(in: root) == Set(Self.bundle))
    }

    @Test("REQ-MAC-CULL.10: the setting is on by default and off files flat")
    @MainActor
    func setting() async throws {
        for (stored, expected) in [(nil, "Selection/JPEG/A.JPG"), (false, "Selection/A.JPG")] as [(Bool?, String)] {
            let root = try makeFolder(["A.JPG"])
            let suite = "com.photoselector.tests.sorting.\(UUID().uuidString)"
            let defaults = UserDefaults(suiteName: suite)!
            defer {
                try? fm.removeItem(at: root)
                defaults.removePersistentDomain(forName: suite)
            }
            if let stored { defaults.separateRawAndJpegFolders = stored }
            let vm = CullingWorkspaceViewModel(userDefaults: defaults)
            vm.setPhotos([PhotoItem(url: root.appendingPathComponent("A.JPG"))], rootURL: root)
            vm.cullCurrentPhoto(action: .copy)
            let deadline = Date().addingTimeInterval(10)
            while Date() < deadline, vm.cardCullSummary.inFlightCount > 0 { try await Task.sleep(nanoseconds: 10_000_000) }
            #expect(files(in: root) == ["A.JPG", expected])
        }
    }

    // MARK: The keepers opened again

    /// A Selection with a RAW+JPEG shot, a RAW alone and a JPEG alone.
    private func makeSortedSelection() throws -> (root: URL, selection: URL) {
        let root = try makeFolder(["A.ARW", "A.JPG", "B.ARW", "C.JPG"])
        for name in ["A.ARW", "B.ARW", "C.JPG"] {
            _ = try FileCullingManager().moveToSelection(photoURL: root.appendingPathComponent(name), rootURL: root, separatesRawAndJpeg: true)
        }
        return (root, root.appendingPathComponent("Selection", isDirectory: true))
    }

    @Test("REQ-MAC-CULL.10: an opened Selection shows a RAW+JPEG shot once")
    func scanPairsAcrossFolders() async throws {
        let (root, selection) = try makeSortedSelection()
        defer { try? fm.removeItem(at: root) }
        let photos = try await DirectoryScanner().scanDirectory(at: selection)
        #expect(photos.map(\.filename) == ["A.ARW", "B.ARW", "C.JPG"])
        #expect(DirectoryScanner.quickFirstPhoto(
            root: selection, recursive: true, excludedNames: [], excludedPaths: [], fileManager: fm) == nil,
            "the early first photo never shows one half of a shot")
    }

    @Test("REQ-MAC-CULL.10: Trash in an opened Selection takes both halves, Undo puts each in its own folder")
    func trashAndUndoAcrossFolders() async throws {
        let (root, selection) = try makeSortedSelection()
        defer { try? fm.removeItem(at: root) }
        let before = files(in: selection)
        let actor = trashActor(root)
        let job = CullingJob(
            photoID: UUID(), actionType: .trash, primaryURL: selection.appendingPathComponent("RAW/A.ARW"), rootURL: selection)
        let record = try #require(try await actor.enqueue(job))
        #expect(files(in: selection) == ["RAW/B.ARW", "JPEG/C.JPG"])
        _ = try await actor.undo(record: record)
        #expect(files(in: selection) == before)
    }

    @Test("REQ-MAC-CULL.10: a move out of an opened Selection is undone into RAW/ and JPEG/")
    func moveOutAndUndo() async throws {
        let (root, selection) = try makeSortedSelection()
        defer { try? fm.removeItem(at: root) }
        let before = files(in: selection)
        let elsewhere = root.appendingPathComponent("SSD", isDirectory: true)
        try fm.createDirectory(at: elsewhere, withIntermediateDirectories: true)
        let actor = AsyncCullingActor()
        let job = CullingJob(
            photoID: UUID(), actionType: .move, primaryURL: selection.appendingPathComponent("RAW/A.ARW"), rootURL: elsewhere,
            separatesRawAndJpeg: true)
        let record = try #require(try await actor.enqueue(job))
        #expect(files(in: elsewhere) == ["Selection/RAW/A.ARW", "Selection/JPEG/A.JPG"])
        _ = try await actor.undo(record: record)
        #expect(files(in: selection) == before)
    }

    @Test("REQ-MAC-CULL.10: a hand-placed sidecar, even one named like another, moves out and comes back to its own folder")
    func moveOutKeepsEachOrigin() async throws {
        let (root, selection) = try makeSortedSelection()
        defer { try? fm.removeItem(at: root) }
        for path in ["RAW/A.xmp", "JPEG/A.xmp", "JPEG/A-Edit.tif"] {
            try Data(path.utf8).write(to: selection.appendingPathComponent(path))
        }
        let before = files(in: selection)
        let elsewhere = root.appendingPathComponent("SSD", isDirectory: true)
        try fm.createDirectory(at: elsewhere, withIntermediateDirectories: true)
        let actor = AsyncCullingActor()
        let job = CullingJob(
            photoID: UUID(), actionType: .move, primaryURL: selection.appendingPathComponent("RAW/A.ARW"), rootURL: elsewhere,
            separatesRawAndJpeg: true)
        let record = try #require(try await actor.enqueue(job))
        #expect(files(in: elsewhere).count == 5, "nothing is lost to the shared name")
        try fm.removeItem(at: selection.appendingPathComponent("RAW/B.ARW"))
        _ = try await actor.undo(record: record)
        #expect(files(in: selection) == before.subtracting(["RAW/B.ARW"]))
        for path in ["RAW/A.xmp", "JPEG/A.xmp"] {
            #expect(try String(contentsOf: selection.appendingPathComponent(path), encoding: .utf8) == path)
        }
    }

    @Test("REQ-MAC-CULL.10: RAW and JPEG folders on a card, outside a Selection, are not paired")
    func plainFoldersAreLeftAlone() throws {
        let root = try makeFolder([])
        defer { try? fm.removeItem(at: root) }
        for path in ["RAW/A.ARW", "JPEG/A.JPG"] {
            let url = root.appendingPathComponent(path)
            try fm.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try Data(path.utf8).write(to: url)
        }
        #expect(FileCullingManager().findCompanionFiles(for: root.appendingPathComponent("RAW/A.ARW")).count == 1)
    }

    @Test("REQ-MAC-CULL.10: Selection/RAW opened on its own refuses Move and Copy")
    func openedSubfolderIsTheSelection() throws {
        let (root, selection) = try makeSortedSelection()
        defer { try? fm.removeItem(at: root) }
        let resolved = CullingDestinationResolver.resolve(
            mode: .workingFolder, folderName: "Selection", customFolderURL: nil,
            openFolderURL: selection.appendingPathComponent("RAW", isDirectory: true))
        #expect(resolved.problem == .openedFolderIsSelection)
    }

    @Test("REQ-MAC-CULL.09: a copy in RAW/ or JPEG/ still marks its photo as copied after a reopen")
    func copiesInSubfoldersCount() throws {
        let (root, selection) = try makeSortedSelection()
        defer { try? fm.removeItem(at: root) }
        #expect(CopiedDecisions.existingCopies(recorded: ["A.ARW|1", "C.JPG|2", "D.JPG|3"], selectionFolder: selection) == ["A.ARW|1", "C.JPG|2"])
    }
}
