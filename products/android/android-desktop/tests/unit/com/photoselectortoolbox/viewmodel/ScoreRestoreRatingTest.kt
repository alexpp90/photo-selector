package com.photoselectortoolbox.viewmodel

import com.photoselector.core.model.ExifData
import com.photoselectortoolbox.data.model.ImageItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Unknown" and "0" are different ratings: a cleared one is the photographer's decision. */
class ScoreRestoreRatingTest {

    private fun photo(rating: Int = 0, decided: Boolean = false, fileRating: Int? = null) = ImageItem(
        uri = "content://test/a.jpg",
        fileName = "a.jpg",
        fileSize = 1,
        lastModified = 1,
        mimeType = "image/jpeg",
        exifData = fileRating?.let { ExifData(rating = it) },
        rating = rating,
        ratingDecided = decided,
    )

    @Test
    fun `a stored cleared rating replaces the rating the file carries and is a decision`() {
        val restored = ScoreRestore.withRatings(
            listOf(photo(rating = 3, fileRating = 3)),
            userRatings = mapOf("content://test/a.jpg" to 0),
            restoredRatings = mapOf("content://test/a.jpg" to 3),
        ).single()

        assertEquals(0, restored.rating)
        assertTrue(restored.ratingDecided)
    }

    @Test
    fun `a rating the photographer set meanwhile survives a restore read before it`() {
        val cleared = photo(rating = 0, decided = true, fileRating = 3)

        val restored = ScoreRestore.withRatings(
            listOf(cleared),
            userRatings = mapOf("content://test/a.jpg" to 3),
            restoredRatings = mapOf("content://test/a.jpg" to 3),
        ).single()

        assertEquals(cleared, restored)
    }

    @Test
    fun `the file's EXIF fills in an unknown rating only`() {
        val exif = ExifData(rating = 4)

        assertEquals(4, photo().withExif(exif).rating)
        assertEquals(0, photo(rating = 0, decided = true).withExif(exif).rating)
        assertEquals(2, photo(rating = 2, decided = true).withExif(exif).rating)
        assertFalse(photo().withExif(exif).ratingDecided)
    }
}
