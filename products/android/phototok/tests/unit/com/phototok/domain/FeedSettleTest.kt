package com.phototok.domain

import com.phototok.data.model.ImageItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedSettleTest {

    private fun img(name: String, width: Int = 0) = ImageItem(
        uri = "content://p/$name",
        fileName = name,
        fileSize = 1,
        lastModified = 1,
        mimeType = "image/jpeg",
        imageWidth = width,
        imageHeight = 0,
    )

    private fun names(r: FeedSettle.Result) = r.images.map { it.fileName }

    private val a = img("a")
    private val b = img("b")
    private val c = img("c")

    @Test
    fun `nothing changed in the gap publishes the sorted order unchanged`() {
        val r = FeedSettle.reconcile(
            sorted = listOf(c, a, b), sortedIndex = 1,
            readAllUris = setOf(a.uri, b.uri, c.uri), readViewedUri = a.uri,
            nowImages = listOf(a, b, c), nowAll = listOf(a, b, c), nowIndex = 0,
        )
        assertEquals(listOf("c", "a", "b"), names(r))
        assertEquals(1, r.currentIndex)
        assertFalse(r.changed)
    }

    @Test
    fun `a photo removed in the gap does not come back and the viewer follows its photo`() {
        val r = FeedSettle.reconcile(
            sorted = listOf(c, a, b), sortedIndex = 1,
            readAllUris = setOf(a.uri, b.uri, c.uri), readViewedUri = a.uri,
            nowImages = listOf(b, c), nowAll = listOf(b, c), nowIndex = 0, // a was moved away, b is on screen
        )
        assertEquals(listOf("c", "b"), names(r))
        assertEquals("the photo now on screen", 1, r.currentIndex)
        assertTrue(r.changed)
    }

    @Test
    fun `a photo put back in the gap is kept next to its predecessor`() {
        // The snapshot was taken while a was out of the feed (deleted); Revert put it back.
        val r = FeedSettle.reconcile(
            sorted = listOf(c, b), sortedIndex = 0,
            readAllUris = setOf(b.uri, c.uri), readViewedUri = c.uri,
            nowImages = listOf(a, b, c), nowAll = listOf(a, b, c), nowIndex = 0,
        )
        assertEquals(listOf("a", "c", "b"), names(r))
        assertEquals("the restored photo is on screen", 0, r.currentIndex)
    }

    @Test
    fun `sizes loaded in the gap are kept`() {
        val sized = a.copy(imageWidth = 4000)
        val r = FeedSettle.reconcile(
            sorted = listOf(a, b), sortedIndex = 0,
            readAllUris = setOf(a.uri, b.uri), readViewedUri = a.uri,
            nowImages = listOf(sized, b), nowAll = listOf(sized, b), nowIndex = 0,
        )
        assertEquals(4000, r.images.first().imageWidth)
    }
}
