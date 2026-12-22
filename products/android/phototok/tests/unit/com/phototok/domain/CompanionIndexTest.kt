package com.phototok.domain

import com.photoselector.core.Requirement
import com.phototok.data.model.ImageItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The index answers exactly as [RelatedFiles] does over the whole list. */
class CompanionIndexTest {

    private fun at(name: String, parent: String?, sidecars: List<ImageItem> = emptyList()) = ImageItem(
        uri = "content://photos/$parent/$name",
        fileName = name,
        fileSize = 1L,
        lastModified = 1L,
        mimeType = null,
        parentUri = parent,
        sidecars = sidecars,
    )

    private val sidecar = at("DSC_0001.xmp", "a")

    private val mixed = listOf(
        at("DSC_0001.ARW", "a", listOf(sidecar)), at("DSC_0010.JPG", "a"), at("DSC_0001.JPG", "a", listOf(sidecar)),
        at("dsc_0002.nef", "a"), at("DSC_0002.HEIC", "a"), // case differs
        at("DSC_0003.ARW", "a"), at("DSC_0003.JPG", "b"), // same name, other folder
        at("DSC_0004.DNG", null), at("DSC_0004.JPG", "b"), at("DSC_0004.JPG", null), // unknown folder
        at("DSC_0005.JPG", "a"), at("DSC_0005-Edit.tif", "a"), at("DSC_0005_Enhanced-NR.dng", "a"), // derivatives
        at("DSC_0006.ARW", "a"), // alone
        at("DSC_0001-Edit.tif", "a"),
    )

    @Test
    @Requirement("REQ-TOK-ARCH.07", "REQ-TOK-ARCH.24")
    fun `the files that travel with a photo are the same as from the whole list, in the same order`() {
        val index = CompanionIndex(mixed)

        for (target in mixed) {
            assertEquals(target.uri, RelatedFiles.bundleOf(mixed, target), index.bundleOf(target))
        }
        assertEquals(3, index.bundleOf(mixed.first()).size) // JPEG, edit and the shared sidecar
    }

    @Test
    fun `a photo that is not in the list still finds its shot`() {
        val target = at("DSC_0005.CR3", "a")

        assertEquals(RelatedFiles.bundleOf(mixed, target), CompanionIndex(mixed).bundleOf(target))
        assertTrue(CompanionIndex(mixed).bundleOf(at("DSC_9999.JPG", "a")).isEmpty())
    }

    @Test
    fun `the folder-wide hints are the same as from the whole list`() {
        val jpegs = mixed.filter { PhotoExtensions.isJpeg(it.fileName) }
        for (list in listOf(mixed, jpegs, mixed.take(1), emptyList())) {
            val index = CompanionIndex(list)
            assertEquals(RelatedFiles.hasRawJpegPairs(list), index.hasRawJpegPairs)
            // Twice: the second answer is the remembered one, and each filter has its own.
            repeat(2) {
                for (filter in FileTypeFilter.entries) {
                    assertEquals("$filter", RelatedFiles.hasFilterMismatch(list, filter), index.hasFilterMismatch(filter))
                }
            }
        }
    }
}
