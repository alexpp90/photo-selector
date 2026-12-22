package com.photoselectortoolbox.domain.analysis

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.OpenCVLoader

/**
 * The four OpenCV users with the native library the app ships: the JVM tests replace it, so an
 * OpenCV update could change a score, or not load at all, without a red test. Every expected value
 * follows from the pixels, not from an earlier version's output.
 */
@RunWith(AndroidJUnit4::class)
class OpenCvNativeLibraryTest {

    @Before
    fun loadsTheShippedLibrary() {
        assertTrue("libopencv_java5.so does not load", OpenCVLoader.initLocal())
    }

    @Test
    fun sharpnessIsTheScoreOfTheGreyValues() {
        // OpenCV's grey is 0.299 R + 0.587 G + 0.114 B: red 76, green 150. Swapped channels give 29.
        val bars = bitmap { x, _ -> if (x / BAR % 2 == 0) Color.RED else Color.GREEN }
        val luma = ByteArray(SIZE * SIZE) { i -> (if (i % SIZE / BAR % 2 == 0) 76 else 150).toByte() }

        val expected = NoiseFloorSharpness.score(luma, SIZE, SIZE)

        assertTrue("the edges must count as sharp", expected > 0.0)
        assertEquals(expected, SharpnessAnalyzer().analyze(bars), 1e-6)
    }

    @Test
    fun aFlatImageHasNoSharpnessAndNoNoise() {
        val flat = bitmap { _, _ -> grey(128) }

        assertEquals(0.0, SharpnessAnalyzer().analyze(flat), 0.0)
        assertEquals(0.0, NoiseAnalyzer().analyze(flat), 0.0)
    }

    @Test
    fun noiseIsTheMedianDeviationOfTheLaplacian() {
        // Every pixel differs by 10 from its four neighbours: the Laplacian is +40 or -40 everywhere.
        val checkerboard = bitmap { x, y -> grey(if ((x + y) % 2 == 0) 100 else 110) }

        assertEquals(40.0 / NoiseFloorSharpness.MAD_SCALE_FACTOR, NoiseAnalyzer().analyze(checkerboard), 1e-6)
    }

    @Test
    fun clippingCountsTheWhiteAndTheBlackPixels() {
        val quarters = bitmap { x, _ -> grey(intArrayOf(255, 0, 128, 128)[x / (SIZE / 4)]) }

        val (highlight, shadow) = ClippingAnalyzer().analyzeClipping(quarters)

        assertEquals(25.0, highlight, 1e-6)
        assertEquals(25.0, shadow, 1e-6)
    }

    @Test
    fun compositionFindsADiagonalLine() = runTest {
        val diagonal = bitmap { _, _ -> Color.BLACK }
        val paint = Paint().apply {
            color = Color.WHITE
            strokeWidth = 6f
        }
        Canvas(diagonal).drawLine(20f, 20f, SIZE - 20f, SIZE - 20f, paint)

        val lines = OpenCvCompositionAnalyzer(Dispatchers.Default).analyze(diagonal).leadingLines

        assertTrue("no line found", lines.isNotEmpty())
    }

    private fun grey(value: Int) = Color.rgb(value, value, value)

    private fun bitmap(pixel: (x: Int, y: Int) -> Int): Bitmap {
        val pixels = IntArray(SIZE * SIZE) { i -> pixel(i % SIZE, i / SIZE) }
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        return bitmap
    }

    private companion object {
        const val SIZE = 512
        const val BAR = 16
    }
}
