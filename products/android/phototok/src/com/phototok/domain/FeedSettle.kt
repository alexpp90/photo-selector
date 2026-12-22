package com.phototok.domain

import com.phototok.data.model.ImageItem

/**
 * The end of a folder scan sorts the whole feed from a snapshot it took first, then suspends on
 * settings writes before it publishes the result. The user keeps working in that gap: a delete or
 * move takes a photo out, a rollback or Revert puts one back, a swipe changes the photo on screen,
 * dimension loading fills in sizes. [reconcile] applies the sorted order to the feed as it is now
 * instead of replacing the feed with the snapshot (same class as F-TOK-112, which fixed the
 * resume prompt).
 */
object FeedSettle {

    /** The feed to publish: [images] in the sorted order, and where the viewer is in it. */
    data class Result(
        val images: List<ImageItem>,
        val currentIndex: Int,
        /** False when nothing changed in the gap, so the caller keeps the sorted result's own split. */
        val changed: Boolean,
    )

    /**
     * @param sorted the final order computed from the snapshot, and [sortedIndex] the photo it chose to show
     * @param readAllUris every URI of the feed when the snapshot was taken, [readViewedUri] the photo on screen then
     * @param nowImages the feed now, [nowAll] all its photos and [nowIndex] the photo on screen
     */
    fun reconcile(
        sorted: List<ImageItem>,
        sortedIndex: Int,
        readAllUris: Set<String>,
        readViewedUri: String?,
        nowImages: List<ImageItem>,
        nowAll: List<ImageItem>,
        nowIndex: Int,
    ): Result {
        val nowByUri = nowAll.associateBy { it.uri }
        val nowUris = nowByUri.keys
        val gone = readAllUris.filterTo(HashSet()) { it !in nowUris }
        val sortedUris = HashSet<String>(sorted.size).also { set -> sorted.forEach { set += it.uri } }
        // Back in the feed since the snapshot: not in it, not in the sorted list.
        val extras = nowImages.filter { it.uri !in readAllUris && it.uri !in sortedUris }
        val viewedNow = nowImages.getOrNull(nowIndex)?.uri
        val unchanged = gone.isEmpty() && extras.isEmpty() && viewedNow == readViewedUri
        if (unchanged) {
            return Result(sorted.map { nowByUri[it.uri] ?: it }, sortedIndex, changed = false)
        }
        val merged = mergeInto(sorted, gone, extras, nowImages, nowByUri)
        val target = if (viewedNow != readViewedUri) viewedNow else sorted.getOrNull(sortedIndex)?.uri
        val index = target?.let { uri -> merged.indexOfFirst { it.uri == uri } }?.takeIf { it >= 0 }
            ?: nowIndex.coerceIn(0, (merged.size - 1).coerceAtLeast(0))
        return Result(merged, index, changed = true)
    }

    /** [sorted] without the photos in [gone], their now-instances, and each of [extras] after its predecessor. */
    private fun mergeInto(
        sorted: List<ImageItem>,
        gone: Set<String>,
        extras: List<ImageItem>,
        nowImages: List<ImageItem>,
        nowByUri: Map<String, ImageItem>,
    ): ArrayList<ImageItem> {
        val merged = ArrayList<ImageItem>(sorted.size + extras.size)
        for (item in sorted) if (item.uri !in gone) merged += nowByUri[item.uri] ?: item
        for (extra in extras) {
            val before = nowImages.take(nowImages.indexOfFirst { it.uri == extra.uri })
                .asReversed()
                .firstNotNullOfOrNull { prev -> merged.indexOfFirst { it.uri == prev.uri }.takeIf { it >= 0 } }
            merged.add((before?.plus(1)) ?: 0, extra)
        }
        return merged
    }
}
