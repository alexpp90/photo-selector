package com.phototok.domain

import com.phototok.data.model.ImageItem

/**
 * Finds "related" files: same base name (stem) but different extension, e.g.
 * IMG_001.JPG and IMG_001.ARW. Pure logic so it is independent of the user's
 * file-type filter and easily unit-tested.
 */
/** One photographic shot: parent folder and lower-case stem ([RelatedFiles.shotKey]). */
typealias ShotKey = Pair<String?, String>

object RelatedFiles {

    /**
     * Sibling images of [target] within [all] (excludes [target] itself). Case-insensitive.
     * Matches only files in the same directory (when parent URIs are known) with matching stems
     * and differing, complementary extensions.
     */
    fun siblings(all: List<ImageItem>, target: ImageItem): List<ImageItem> {
        val stem = stemOf(target.fileName)
        val targetExt = PhotoExtensions.extensionOf(target.fileName)
        return all.filter { candidate ->
            candidate.uri != target.uri &&
                stemOf(candidate.fileName) == stem &&
                PhotoExtensions.extensionOf(candidate.fileName) != targetExt &&
                (target.parentUri == null || candidate.parentUri == null || candidate.parentUri == target.parentUri)
        }
    }

    /**
     * Everything that travels with [target] on a linked move, copy or delete, per the shared
     * contract `testdata/formats/companions.json`: the other photos of the shot (RAW/JPEG twin,
     * `-Edit` / `_Edit` / `-Enhanced-NR` derivatives) from [all], then the `.xmp` sidecars that
     * discovery attached to the shot. Only files in the **same parent folder** qualify: a
     * same-named file in a sibling folder is another photo. Moving a derivative therefore moves
     * its whole shot, as on Android Desktop.
     */
    fun bundleOf(all: List<ImageItem>, target: ImageItem): List<ImageItem> {
        val stem = CompanionFiles.shotStemOf(target.fileName)
        val photos = all.filter { candidate ->
            candidate.uri != target.uri &&
                candidate.parentUri == target.parentUri &&
                CompanionFiles.shotStemOf(candidate.fileName) == stem
        }
        val sidecars = (target.sidecars + photos.flatMap { it.sidecars })
            .distinctBy { it.uri }
            .filter { it.parentUri == target.parentUri }
        return photos + sidecars
    }

    /**
     * Everything a **delete** of [target] takes with it. A delete is permanent, so it is narrower
     * than [bundleOf]: swiping a derivative card (`IMG_1-Edit.tif`, `IMG_1-Enhanced-NR.dng`) deletes
     * that file and its own sidecars only. The original RAW/JPEG, the other derivatives and the
     * sidecars of the original stay, and go only when the original card is swiped.
     */
    fun deleteBundleOf(all: List<ImageItem>, target: ImageItem): List<ImageItem> {
        if (!CompanionFiles.isDerivative(target.fileName)) return bundleOf(all, target)
        return target.sidecars
            .filter { it.parentUri == target.parentUri && CompanionFiles.isOwnSidecar(target.fileName, it.fileName) }
            .distinctBy { it.uri }
    }

    /** Collapse `RAW + JPEG` pairs into a single feed entry per shot `(parentUri, stem)`:
     * - When both a processed image (JPEG / HEIC / non-RAW) and a RAW exist for the same shot,
     *   show the processed image for instant decode.
     * - When only a RAW or only a processed file exists, show it as-is.
     */
    fun collapseOnePerShot(images: List<ImageItem>): List<ImageItem> {
        if (images.isEmpty()) return emptyList()
        val byShot = LinkedHashMap<Pair<String?, String>, MutableList<ImageItem>>()
        for (image in images) {
            byShot.getOrPut(shotKey(image)) { mutableListOf() }.add(image)
        }
        return byShot.values.map { group ->
            if (group.size == 1) group[0] else group.minBy { cardRank(it) }
        }
    }

    /** What one discovery batch does to a [FileTypeFilter.ONE_PER_SHOT] feed ([mergeBatchOnePerShot]). */
    data class OnePerShotMerge(
        /** The feed's cards after the batch, before the new cards are appended: a card may have been swapped. */
        val shown: List<ImageItem>,
        /** The batch's cards for shots the feed did not show yet, collapsed to one per shot. */
        val fresh: List<ImageItem>,
    )

    /**
     * Merge a progressive-discovery batch into a feed that already shows one card per shot.
     * Collapsing each batch on its own split a pair whose two files landed in different
     * batches: the JPEG became a card with the RAW + JPEG pill, and the RAW came later as a
     * card of its own (maintainer report, 2026-11-29). Here a batch file whose shot already has a
     * card joins that card instead; when it is the better card (a JPEG for a RAW shown so far)
     * it replaces the card in place, except the card at [keepUri], which the user is looking at
     * and which must not change under them. A shot whose card is gone (deleted) gets a new one.
     *
     * Linear in the batch (REQ-TOK-ARCH.24): the feed is read only when the batch has a file of a
     * shot in [shotsSeenBefore] (the shots of every file published before this batch), and then in
     * one pass that asks [keyOf] for each card, so the caller can hand in keys it already holds.
     * Rebuilding a shot index of the whole feed for every batch made discovery of 10,000 photos
     * superlinear (FeedScaleTest, ratio 7.3 against 3.4).
     */
    fun mergeBatchOnePerShot(
        shown: List<ImageItem>,
        batch: List<ImageItem>,
        keepUri: String?,
        shotsSeenBefore: Set<ShotKey>,
        keyOf: (ImageItem) -> ShotKey = ::shotKey,
    ): OnePerShotMerge {
        val collapsed = collapseOnePerShot(batch)
        val joining = if (shown.isEmpty()) emptyMap() else joiningShots(collapsed, shotsSeenBefore, keyOf)
        if (joining.isEmpty()) return OnePerShotMerge(shown, collapsed)
        var cards: MutableList<ImageItem>? = null
        val joined = HashSet<ShotKey>()
        shown.forEachIndexed { index, card ->
            val key = keyOf(card)
            val candidate = joining[key] ?: return@forEachIndexed
            if (!joined.add(key)) return@forEachIndexed
            if (card.uri != keepUri && cardRank(candidate) < cardRank(card)) {
                (cards ?: shown.toMutableList().also { cards = it })[index] = candidate
            }
        }
        val fresh = if (joined.isEmpty()) collapsed else collapsed.filter { keyOf(it) !in joined }
        return OnePerShotMerge(cards ?: shown, fresh)
    }

    /** The batch's cards whose shot [shotsSeenBefore] holds, by shot: the ones that may join a card. */
    private fun joiningShots(
        collapsed: List<ImageItem>,
        shotsSeenBefore: Set<ShotKey>,
        keyOf: (ImageItem) -> ShotKey,
    ): Map<ShotKey, ImageItem> {
        if (shotsSeenBefore.isEmpty()) return emptyMap()
        val joining = HashMap<ShotKey, ImageItem>()
        for (candidate in collapsed) {
            val key = keyOf(candidate)
            if (key in shotsSeenBefore) joining[key] = candidate
        }
        return joining
    }

    /** The card a shot shows: its JPEG (instant decode), else another processed file, else the RAW. */
    private fun cardRank(image: ImageItem): Int = when {
        PhotoExtensions.isJpeg(image.fileName) -> 0
        !PhotoExtensions.isRaw(image.fileName) -> 1
        else -> 2
    }

    /**
     * True when [target] is a processed image that has at least one RAW sibling in [all]
     * (used to render the subtle `"RAW+JPG"` indicator pill when `ONE_PER_SHOT` is active).
     */
    fun hasRawCompanion(all: List<ImageItem>, target: ImageItem): Boolean {
        if (PhotoExtensions.isRaw(target.fileName)) return false
        return siblings(all, target).any { PhotoExtensions.isRaw(it.fileName) }
    }

    /**
     * The URIs of the photos in [shown] for which [hasRawCompanion] holds against [all], in one
     * pass over each list. The feed asks this for the whole folder whenever its photo lists
     * change, so it must stay linear: calling [hasRawCompanion] per photo scans [all] once per
     * photo, and with a camera roll of a few thousand photos that froze the feed for seconds on
     * every swipe (reported on a Poco F3; measured on Pixel 4a and Moto G77, 2026-11-15).
     */
    fun rawCompanionUris(shown: List<ImageItem>, all: List<ImageItem>): Set<String> {
        val rawParentsByStem = HashMap<String, MutableList<String?>>()
        for (item in all) {
            if (PhotoExtensions.isRaw(item.fileName)) {
                rawParentsByStem.getOrPut(stemOf(item.fileName)) { mutableListOf() }.add(item.parentUri)
            }
        }
        if (rawParentsByStem.isEmpty()) return emptySet()
        val uris = HashSet<String>()
        for (target in shown) {
            if (PhotoExtensions.isRaw(target.fileName)) continue
            val rawParents = rawParentsByStem[stemOf(target.fileName)] ?: continue
            // Same rule as [siblings]: an unknown parent on either side does not separate them.
            if (rawParents.any { target.parentUri == null || it == null || it == target.parentUri }) {
                uris.add(target.uri)
            }
        }
        return uris
    }

    /**
     * For sharing (`U-13`): if [target] is part of a RAW+JPEG pair, return the processed
     * companion (JPEG/HEIC); if [target] is already processed or a lone RAW, return [target].
     */
    fun preferredShareItem(all: List<ImageItem>, target: ImageItem): ImageItem {
        if (!PhotoExtensions.isRaw(target.fileName)) return target
        val sibs = siblings(all, target)
        return sibs.firstOrNull { PhotoExtensions.isJpeg(it.fileName) }
            ?: sibs.firstOrNull { !PhotoExtensions.isRaw(it.fileName) }
            ?: target
    }

    /**
     * Checks if [images] contains both RAW and JPEG formats of the same photo
     * (matching stem in the same parent folder, with at least one RAW and at least one
     * JPEG extension). Camera names such as DSC_0001 repeat across folders, so a RAW in
     * one folder and a same-named JPEG in another are not a pair.
     */
    fun hasRawJpegPairs(images: List<ImageItem>): Boolean {
        val byStem = images.groupBy { shotKey(it) }
        return byStem.values.any { group ->
            val hasRaw = group.any { PhotoExtensions.isRaw(it.fileName) }
            val hasJpeg = group.any { PhotoExtensions.isJpeg(it.fileName) }
            hasRaw && hasJpeg
        }
    }

    /**
     * Checks if the majority of unique photos (stems) in [images] do NOT match [filter].
     *
     * Photos with matching RAW and JPEG pairs of the same shot are considered matching
     * if either format satisfies the filter (e.g. shooting RAW+JPEG does not trigger a warning
     * when filtered to RAW only or JPEG only).
     */
    fun hasFilterMismatch(images: List<ImageItem>, filter: FileTypeFilter): Boolean {
        if (filter == FileTypeFilter.ALL || filter == FileTypeFilter.ONE_PER_SHOT || images.isEmpty()) return false
        val byStem = images.groupBy { shotKey(it) }
        val matchingCount = byStem.values.count { group ->
            when (filter) {
                FileTypeFilter.ALL, FileTypeFilter.ONE_PER_SHOT -> true
                FileTypeFilter.RAW -> group.any { PhotoExtensions.isRaw(it.fileName) }
                FileTypeFilter.JPG -> group.any { PhotoExtensions.isJpeg(it.fileName) }
            }
        }
        val unmatchedCount = byStem.size - matchingCount
        return unmatchedCount > matchingCount
    }

    /** One photographic shot: same parent folder and same case-insensitive stem. */
    fun shotKey(image: ImageItem): ShotKey = image.parentUri to stemOf(image.fileName)

    private fun stemOf(fileName: String): String =
        fileName.substringBeforeLast('.').lowercase()
}
