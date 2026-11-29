package com.phototok.domain

import com.photoselector.core.Requirement
import com.phototok.testsupport.ScaleConditions
import com.phototok.data.model.ImageItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RelatedFilesTest {

    private fun img(name: String) = ImageItem(
        uri = "content://photos/$name",
        fileName = name,
        fileSize = 1L,
        lastModified = 1L,
        mimeType = null,
    )

    @Test
    @Requirement("REQ-TOK-ARCH.07")
    fun `matches same stem different extension and excludes self`() {
        val jpg = img("IMG_001.JPG")
        val all = listOf(jpg, img("IMG_001.ARW"), img("IMG_002.JPG"))

        val siblings = RelatedFiles.siblings(all, jpg).map { it.fileName }

        assertEquals(listOf("IMG_001.ARW"), siblings)
    }

    @Test
    fun `stem match is case insensitive`() {
        val raw = img("img_001.arw")
        val all = listOf(raw, img("IMG_001.JPG"))

        val siblings = RelatedFiles.siblings(all, raw).map { it.fileName }

        assertEquals(listOf("IMG_001.JPG"), siblings)
    }

    @Test
    fun `no siblings when names differ`() {
        val a = img("A.JPG")
        val all = listOf(a, img("B.ARW"), img("C.JPG"))

        assertTrue(RelatedFiles.siblings(all, a).isEmpty())
    }

    @Test
    fun `multiple siblings of same stem are all returned`() {
        val jpg = img("shot.jpg")
        val all = listOf(jpg, img("shot.arw"), img("shot.dng"), img("other.jpg"))

        val siblings = RelatedFiles.siblings(all, jpg).map { it.fileName }.toSet()

        assertEquals(setOf("shot.arw", "shot.dng"), siblings)
    }

    @Test
    fun `does not match files with same stem but identical extension`() {
        val jpg1 = img("photo.jpg")
        val jpg2 = ImageItem(
            uri = "content://photos/subfolder/photo.jpg",
            fileName = "photo.jpg",
            fileSize = 2L,
            lastModified = 2L,
            mimeType = null,
        )
        val all = listOf(jpg1, jpg2)

        assertTrue(RelatedFiles.siblings(all, jpg1).isEmpty())
    }

    @Test
    fun `does not match files from different parent directories`() {
        val jpg = ImageItem(
            uri = "content://photos/day1/shot.jpg",
            fileName = "shot.jpg",
            fileSize = 1L,
            lastModified = 1L,
            mimeType = null,
            parentUri = "content://tree/day1",
        )
        val rawDifferentFolder = ImageItem(
            uri = "content://photos/day2/shot.raw",
            fileName = "shot.raw",
            fileSize = 2L,
            lastModified = 2L,
            mimeType = null,
            parentUri = "content://tree/day2",
        )
        val rawSameFolder = ImageItem(
            uri = "content://photos/day1/shot.raw",
            fileName = "shot.raw",
            fileSize = 3L,
            lastModified = 3L,
            mimeType = null,
            parentUri = "content://tree/day1",
        )
        val all = listOf(jpg, rawDifferentFolder, rawSameFolder)

        val siblings = RelatedFiles.siblings(all, jpg).map { it.uri }
        assertEquals(listOf(rawSameFolder.uri), siblings)
    }

    @Test
    fun `hasRawJpegPairs detects matching RAW and JPEG files`() {
        val mixed = listOf(img("shot_01.jpg"), img("shot_01.arw"), img("shot_02.jpg"))
        assertTrue(RelatedFiles.hasRawJpegPairs(mixed))

        val jpegsOnly = listOf(img("shot_01.jpg"), img("shot_02.jpg"))
        org.junit.Assert.assertFalse(RelatedFiles.hasRawJpegPairs(jpegsOnly))

        val rawsOnly = listOf(img("shot_01.arw"), img("shot_02.cr2"))
        org.junit.Assert.assertFalse(RelatedFiles.hasRawJpegPairs(rawsOnly))

        val differentStems = listOf(img("shot_01.jpg"), img("shot_02.arw"))
        org.junit.Assert.assertFalse(RelatedFiles.hasRawJpegPairs(differentStems))
    }

    @Test
    fun `hasFilterMismatch is false for FileTypeFilter ALL or empty list`() {
        val images = listOf(img("shot_01.jpg"), img("shot_02.jpg"))
        org.junit.Assert.assertFalse(RelatedFiles.hasFilterMismatch(images, FileTypeFilter.ALL))
        org.junit.Assert.assertFalse(RelatedFiles.hasFilterMismatch(emptyList(), FileTypeFilter.RAW))
    }

    @Test
    fun `hasFilterMismatch is false when folder contains paired RAW and JPEG of same photos`() {
        // Shooting RAW+JPEG means every photo has a RAW counterpart, so filtering to RAW only
        // shows all photos without hiding unique shots — no hint required.
        val paired = listOf(
            img("shot_01.jpg"), img("shot_01.arw"),
            img("shot_02.jpg"), img("shot_02.arw"),
            img("shot_03.jpg"), img("shot_03.arw"),
        )
        org.junit.Assert.assertFalse(RelatedFiles.hasFilterMismatch(paired, FileTypeFilter.RAW))
        org.junit.Assert.assertFalse(RelatedFiles.hasFilterMismatch(paired, FileTypeFilter.JPG))
    }

    @Test
    fun `hasFilterMismatch is true when majority of unique photos do not match filter`() {
        // 1 photo is RAW (and paired with JPEG), 4 photos are JPEG only.
        // Total unique photos = 5. Matching RAW = 1. Unmatched = 4. 4 > 1 -> true.
        val majorityJpeg = listOf(
            img("shot_01.arw"), img("shot_01.jpg"),
            img("shot_02.jpg"),
            img("shot_03.jpg"),
            img("shot_04.jpg"),
            img("shot_05.jpg"),
        )
        assertTrue(RelatedFiles.hasFilterMismatch(majorityJpeg, FileTypeFilter.RAW))
        org.junit.Assert.assertFalse(RelatedFiles.hasFilterMismatch(majorityJpeg, FileTypeFilter.JPG))
    }

    @Test
    fun `hasFilterMismatch is true when zero photos match filter`() {
        val allJpeg = listOf(img("shot_01.jpg"), img("shot_02.jpg"), img("shot_03.jpg"))
        assertTrue(RelatedFiles.hasFilterMismatch(allJpeg, FileTypeFilter.RAW))

        val allRaw = listOf(img("shot_01.arw"), img("shot_02.cr2"))
        assertTrue(RelatedFiles.hasFilterMismatch(allRaw, FileTypeFilter.JPG))
    }

    @Test
    fun `hasFilterMismatch is false when matching photos outnumber unmatched photos`() {
        // 3 RAW photos, 1 JPEG photo (unpaired).
        // Total = 4. Matching RAW = 3. Unmatched = 1. 1 is not > 3 -> false.
        val mostlyRaw = listOf(
            img("shot_01.arw"),
            img("shot_02.arw"),
            img("shot_03.arw"),
            img("shot_04.jpg"),
        )
        org.junit.Assert.assertFalse(RelatedFiles.hasFilterMismatch(mostlyRaw, FileTypeFilter.RAW))
        assertTrue(RelatedFiles.hasFilterMismatch(mostlyRaw, FileTypeFilter.JPG))
    }

    @Test
    fun `hasRawJpegPairs only pairs files in the same folder`() {
        fun inDir(name: String, dir: String) = img(name).copy(uri = "content://photos/$dir/$name", parentUri = "content://photos/$dir")

        val acrossFolders = listOf(inDir("DSC_0001.ARW", "a"), inDir("DSC_0001.JPG", "b"))
        org.junit.Assert.assertFalse(RelatedFiles.hasRawJpegPairs(acrossFolders))

        val sameFolder = listOf(inDir("DSC_0001.ARW", "a"), inDir("DSC_0001.JPG", "a"))
        assertTrue(RelatedFiles.hasRawJpegPairs(sameFolder))
    }

    @Test
    fun `collapseOnePerShot prefers JPEG over RAW in same folder and keeps unpaired items`() {
        val raw1 = img("DSC_0001.ARW")
        val jpg1 = img("DSC_0001.JPG")
        val raw2 = img("DSC_0002.ARW")
        val jpg3 = img("DSC_0003.JPG")
        val all = listOf(raw1, jpg1, raw2, jpg3)

        val collapsed = RelatedFiles.collapseOnePerShot(all)

        assertEquals(listOf("DSC_0001.JPG", "DSC_0002.ARW", "DSC_0003.JPG"), collapsed.map { it.fileName })
    }

    @Test
    fun `hasRawCompanion returns true for JPEG with RAW sibling`() {
        val raw = img("DSC_0001.ARW")
        val jpg = img("DSC_0001.JPG")
        val soloJpg = img("DSC_0002.JPG")
        val all = listOf(raw, jpg, soloJpg)

        assertTrue(RelatedFiles.hasRawCompanion(all, jpg))
        org.junit.Assert.assertFalse(RelatedFiles.hasRawCompanion(all, raw))
        org.junit.Assert.assertFalse(RelatedFiles.hasRawCompanion(all, soloJpg))
    }

    @Test
    fun `preferredShareItem returns JPEG companion when sharing RAW`() {
        val raw = img("DSC_0001.ARW")
        val jpg = img("DSC_0001.JPG")
        val soloRaw = img("DSC_0002.ARW")
        val all = listOf(raw, jpg, soloRaw)

        val preferred = RelatedFiles.preferredShareItem(all = all, target = raw)
        assertEquals(jpg, preferred)

        val preferredSolo = RelatedFiles.preferredShareItem(all = all, target = soloRaw)
        assertEquals(soloRaw, preferredSolo)
    }

    private fun withSidecars(photo: ImageItem, vararg sidecarNames: String) =
        photo.copy(sidecars = sidecarNames.map { img(it) })

    @Test
    fun `a delete of a derivative takes only itself and its own sidecars`() {
        val xmps = arrayOf("IMG_1.xmp", "IMG_1.CR3.xmp", "IMG_1-Edit.xmp", "IMG_1-Edit.tif.xmp", "IMG_1_Edit.xmp")
        val edit = withSidecars(img("IMG_1-Edit.tif"), *xmps)
        val raw = withSidecars(img("IMG_1.CR3"), *xmps)
        val all = listOf(edit, raw, img("IMG_1.JPG"))

        val bundle = RelatedFiles.deleteBundleOf(all, edit).map { it.fileName }

        assertEquals(listOf("IMG_1-Edit.xmp", "IMG_1-Edit.tif.xmp"), bundle)
    }

    @Test
    fun `a delete of an original still takes its derivatives and every sidecar of the shot`() {
        val xmps = arrayOf("IMG_1.xmp", "IMG_1-Edit.xmp")
        val raw = withSidecars(img("IMG_1.CR3"), *xmps)
        val edit = withSidecars(img("IMG_1-Edit.tif"), *xmps)
        val jpg = withSidecars(img("IMG_1.JPG"), *xmps)

        val bundle = RelatedFiles.deleteBundleOf(listOf(raw, edit, jpg), raw).map { it.fileName }

        assertEquals(setOf("IMG_1-Edit.tif", "IMG_1.JPG", "IMG_1.xmp", "IMG_1-Edit.xmp"), bundle.toSet())
        assertEquals(bundle.size, bundle.toSet().size)
    }

    @Test
    fun `a derivative without sidecars deletes alone`() {
        val edit = img("DSC_0007_Enhanced-NR.dng")
        val all = listOf(edit, img("DSC_0007.ARW"))

        assertTrue(RelatedFiles.deleteBundleOf(all, edit).isEmpty())
    }

    @Test
    @Requirement("REQ-TOK-ARCH.07")
    fun `rawCompanionUris agrees with hasRawCompanion photo by photo`() {
        fun at(name: String, parent: String?) = img(name).copy(uri = "content://photos/$parent/$name", parentUri = parent)
        val all = listOf(
            at("DSC_0001.ARW", "a"), at("DSC_0001.JPG", "a"), // a pair
            at("dsc_0002.nef", "a"), at("DSC_0002.HEIC", "a"), // a pair, case differs
            at("DSC_0003.ARW", "a"), at("DSC_0003.JPG", "b"), // same name, other folder: no pair
            at("DSC_0004.DNG", null), at("DSC_0004.JPG", "b"), // unknown parent pairs with any folder
            at("DSC_0005.JPG", "a"), at("DSC_0005-Edit.JPG", "a"), // edits only, no RAW
            at("DSC_0006.ARW", "a"), // a lone RAW
            at("DSC_0007.ARW", "a"), at("DSC_0007.ARW", "b"), at("DSC_0007.JPG", "b"),
        )
        // The feed may show a subset (format filter, one per shot): the RAWs are still looked up in all.
        for (shown in listOf(all, all.filterNot { PhotoExtensions.isRaw(it.fileName) }, all.take(3))) {
            val expected = shown.filter { RelatedFiles.hasRawCompanion(all, it) }.map { it.uri }.toSet()
            assertEquals(expected, RelatedFiles.rawCompanionUris(shown, all))
        }
        assertEquals(
            setOf("a/DSC_0001.JPG", "a/DSC_0002.HEIC", "b/DSC_0004.JPG", "b/DSC_0007.JPG").map { "content://photos/$it" }.toSet(),
            RelatedFiles.rawCompanionUris(all, all),
        )
    }

    /**
     * Scale: pr. The "RAW+JPG" pill set of a camera roll full of RAW+JPEG pairs (the shape that froze
     * the feed per swipe, F-TOK-098): the same call at N and 4N photos grows linearly.
     */
    @Test
    @Requirement("REQ-TOK-ARCH.07")
    fun `rawCompanionUris grows linearly with the folder`() {
        fun roll(photos: Int): List<ImageItem> = (0 until photos).map {
            val stem = "DSC_${it / 2}"
            val name = if (it % 2 == 0) "$stem.ARW" else "$stem.JPG"
            img(name).copy(uri = "content://photos/card/$name", parentUri = "card")
        }
        val small = roll(ScaleConditions.baseN)
        val large = roll(ScaleConditions.prPhotos)
        val tSmall = ScaleConditions.bestNanos { repeat(20) { RelatedFiles.rawCompanionUris(small, small) } }
        val tLarge = ScaleConditions.bestNanos { repeat(20) { RelatedFiles.rawCompanionUris(large, large) } }
        assertEquals(large.size / 2, RelatedFiles.rawCompanionUris(large, large).size)
        val ratio = tLarge.toDouble() / tSmall
        println("SCALE rawCompanionUris N=${small.size}: ${tSmall / 1_000_000} ms, 4N=${large.size}: ${tLarge / 1_000_000} ms, ratio=$ratio")
        assertTrue("4N took ${"%.1f".format(ratio)}x N, limit ${ScaleConditions.maxRatio}", ratio <= ScaleConditions.maxRatio)
    }

    // ── One card per shot across discovery batches (maintainer report 2026-11-29) ──

    /** The merge as discovery calls it: every shot of [shown] was published by an earlier batch. */
    private fun merge(shown: List<ImageItem>, batch: List<ImageItem>, keepUri: String?) =
        RelatedFiles.mergeBatchOnePerShot(shown, batch, keepUri, shown.map(RelatedFiles::shotKey).toSet())

    @Test
    @Requirement("REQ-TOK-FEATURE.11")
    fun `a RAW in a later batch joins the JPEG card it pairs with`() {
        val jpg = img("IMG_1.JPG")
        val shown = listOf(jpg, img("IMG_2.JPG"))

        val merge = merge(shown, listOf(img("IMG_1.ARW"), img("IMG_3.ARW")), keepUri = null)

        assertEquals(shown, merge.shown)
        assertEquals(listOf("IMG_3.ARW"), merge.fresh.map { it.fileName })
    }

    @Test
    fun `a JPEG in a later batch replaces the RAW card of its shot in place`() {
        val shown = listOf(img("IMG_1.ARW"), img("IMG_2.JPG"))

        val merge = merge(shown, listOf(img("img_1.jpg")), keepUri = "content://photos/IMG_2.JPG")

        assertEquals(listOf("img_1.jpg", "IMG_2.JPG"), merge.shown.map { it.fileName })
        assertTrue(merge.fresh.isEmpty())
    }

    @Test
    fun `the card the user is looking at is never swapped under them`() {
        val raw = img("IMG_1.ARW")

        val merge = merge(listOf(raw), listOf(img("IMG_1.JPG")), keepUri = raw.uri)

        assertEquals(listOf(raw), merge.shown)
        assertTrue("the JPEG still joins the shot, no second card", merge.fresh.isEmpty())
    }

    @Test
    fun `a same-named file in another folder is another shot and gets its own card`() {
        fun inDir(name: String, dir: String) = img(name).copy(uri = "content://photos/$dir/$name", parentUri = "content://photos/$dir")
        val shown = listOf(inDir("DSC_1.JPG", "a"))

        val merge = merge(shown, listOf(inDir("DSC_1.ARW", "b"), inDir("DSC_1.ARW", "a")), keepUri = null)

        assertEquals(shown, merge.shown)
        assertEquals(listOf("content://photos/b/DSC_1.ARW"), merge.fresh.map { it.uri })
    }

    @Test
    fun `a batch of pairs on an empty feed collapses within itself`() {
        val merge = merge(emptyList(), listOf(img("IMG_1.ARW"), img("IMG_1.JPG")), keepUri = null)

        assertEquals(listOf("IMG_1.JPG"), merge.fresh.map { it.fileName })
    }

    @Test
    fun `a twin whose card was deleted gets a card of its own`() {
        val gone = img("IMG_1.JPG")
        val shown = listOf(img("IMG_2.JPG"))

        val merge = RelatedFiles.mergeBatchOnePerShot(
            shown,
            listOf(img("IMG_1.ARW")),
            keepUri = null,
            shotsSeenBefore = setOf(RelatedFiles.shotKey(gone), RelatedFiles.shotKey(shown[0])),
        )

        assertEquals(shown, merge.shown)
        assertEquals(listOf("IMG_1.ARW"), merge.fresh.map { it.fileName })
    }

    @Test
    @Requirement("REQ-TOK-ARCH.24")
    fun `a batch of new shots never reads the feed, so discovery stays linear`() {
        val shown = (1..1000).map { img("IMG_$it.JPG") }
        var keysAsked = 0
        val batch = listOf(img("NEW_1.ARW"), img("NEW_1.JPG"))

        val merge = RelatedFiles.mergeBatchOnePerShot(
            shown,
            batch,
            keepUri = null,
            shotsSeenBefore = setOf(RelatedFiles.shotKey(shown[0])),
            keyOf = { keysAsked++; RelatedFiles.shotKey(it) },
        )

        assertEquals(listOf("NEW_1.JPG"), merge.fresh.map { it.fileName })
        assertTrue("asked only for the batch's card, not the feed's 1000 ($keysAsked)", keysAsked <= batch.size)
    }
}
