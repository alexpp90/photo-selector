package com.phototok.domain

import com.phototok.data.model.ImageItem

/**
 * What a swipe asks about the whole folder [images] (unfiltered): the files that travel with one
 * photo, and the two folder-wide hints. Each answer is worked out once per list and then looked up,
 * so a swipe costs the same in a folder of any size (REQ-TOK-ARCH.24, F-TOK-108).
 *
 * The rules are [RelatedFiles]'; this class only narrows the list they read to one shot. It holds
 * for exactly this list: a batch, a move, a delete or an undo makes a new list and needs a new index.
 * Main thread only.
 */
class CompanionIndex(val images: List<ImageItem>) {

    /** Every photo of one shot, original and derivatives, in the order of [images]. */
    private val shots: Map<ShotKey, List<ImageItem>> by lazy(LazyThreadSafetyMode.NONE) {
        images.groupBy(::bundleKey)
    }

    private val filterMismatches = HashMap<FileTypeFilter, Boolean>()

    /** [RelatedFiles.hasRawJpegPairs] of the folder. */
    val hasRawJpegPairs: Boolean by lazy(LazyThreadSafetyMode.NONE) { RelatedFiles.hasRawJpegPairs(images) }

    /** [RelatedFiles.hasFilterMismatch] of the folder. */
    fun hasFilterMismatch(filter: FileTypeFilter): Boolean =
        filterMismatches.getOrPut(filter) { RelatedFiles.hasFilterMismatch(images, filter) }

    /** [RelatedFiles.bundleOf] for [target] within the folder. */
    fun bundleOf(target: ImageItem): List<ImageItem> =
        RelatedFiles.bundleOf(shots[bundleKey(target)].orEmpty(), target)

    /** What [RelatedFiles.bundleOf] compares: the folder and the stem all files of a shot share. */
    private fun bundleKey(image: ImageItem): ShotKey =
        image.parentUri to CompanionFiles.shotStemOf(image.fileName)
}
