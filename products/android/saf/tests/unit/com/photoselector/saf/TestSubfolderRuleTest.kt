package com.photoselector.saf

import com.photoselector.core.format.RawExtensions
import org.junit.Assert.assertEquals
import org.junit.Test

/** The harness has no RAW list of its own: it sorts exactly the extensions `:core` calls RAW. */
class TestSubfolderRuleTest {

    @Test
    fun `every RAW extension of the core table is sorted into RAW`() {
        for (extension in RawExtensions.ALL) {
            assertEquals(extension, SelectionSubfolder.RAW, TestSubfolderRule.subfolderFor("IMG_0001.$extension", emptyList()))
        }
    }

    @Test
    fun `a JPEG is sorted into JPEG and an unknown type stays in the root`() {
        assertEquals(SelectionSubfolder.JPEG, TestSubfolderRule.subfolderFor("IMG_0001.JPG", emptyList()))
        assertEquals(SelectionSubfolder.ROOT, TestSubfolderRule.subfolderFor("IMG_0001.txt", emptyList()))
    }
}
