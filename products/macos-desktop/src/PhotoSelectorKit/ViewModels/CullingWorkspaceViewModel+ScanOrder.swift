import Foundation

extension CullingWorkspaceViewModel {
    /// Puts `photos[0]` where the scan order (the files of a folder by natural name, then its
    /// subfolders) has it, assuming the rest is already in that order: a binary search and one
    /// move, not a sort of the folder. Returns false when the photo is already in place.
    func moveFirstPhotoToScanPosition() -> Bool {
        guard photos.count > 1 else { return false }
        let first = photos[0]
        var low = 1
        var high = photos.count
        while low < high {
            let mid = (low + high) / 2
            if PhotoOrdering.inScanOrder(photos[mid], first) { low = mid + 1 } else { high = mid }
        }
        guard low > 1 else { return false }
        photos.remove(at: 0)
        photos.insert(first, at: low - 1)
        return true
    }
}
