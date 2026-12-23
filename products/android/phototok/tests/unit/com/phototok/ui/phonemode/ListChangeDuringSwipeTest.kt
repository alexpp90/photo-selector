package com.phototok.ui.phonemode

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import com.photoselector.core.Requirement
import com.photoselector.core.model.ExifData
import com.phototok.ui.theme.PhotoTokTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A swipe is never taken back because the photo list was replaced under the finger (2026-12-23, Moto
 * G77, 3,000 photos: 2 of the first 10 swipes snapped back). The camera data of a neighbour arrives
 * at any moment and makes a new list with the same photos in the same order; when that happened
 * after the finger was lifted and the page was still gliding, the viewer went back to the old photo.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h851dp-port-xxhdpi")
class ListChangeDuringSwipeTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var images by mutableStateOf(PhoneScreenHarness.PHOTOS)
    private var index by mutableIntStateOf(0)

    private fun show() {
        rule.setContent {
            PhotoTokTheme {
                PhoneModeViewer(
                    images = images,
                    currentIndex = index,
                    portraitSectionStart = -1,
                    onNavigate = { index = it },
                    onAddToCollection = {},
                    onRequestDelete = {},
                )
            }
        }
        rule.waitForIdle()
    }

    private fun cameraDataArrives() {
        images = images.toMutableList().also { it[1] = it[1].copy(exifData = ExifData()) }
        rule.mainClock.advanceTimeBy(100)
    }

    private fun settle() {
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
    }

    @Test
    @Requirement("REQ-TOK-GESTURE.01")
    fun cameraDataArrivingUnderTheFingerKeepsTheSwipe() {
        show()
        rule.onRoot().performTouchInput {
            down(Offset(centerX, height * 0.85f))
            repeat(10) { moveBy(Offset(0f, -height * 0.07f)) }
        }
        cameraDataArrives()
        rule.onRoot().performTouchInput {
            moveBy(Offset(0f, -height * 0.02f))
            up()
        }
        settle()
        assertEquals("the swipe reached the next photo", 1, index)
    }

    @Test
    @Requirement("REQ-TOK-GESTURE.01")
    fun cameraDataArrivingWhileThePageStillMovesKeepsTheSwipe() {
        show()
        rule.mainClock.autoAdvance = false
        rule.onRoot().performTouchInput {
            down(Offset(centerX, height * 0.85f))
            repeat(10) { moveBy(Offset(0f, -height * 0.07f)) }
            up()
        }
        rule.mainClock.advanceTimeBy(48)
        cameraDataArrives()
        rule.mainClock.autoAdvance = true
        settle()
        assertEquals("the swipe reached the next photo", 1, index)
    }

    @Test
    fun aJumpOfTheFeedStillMovesARestingPager() {
        show()
        index = 2
        settle()
        cameraDataArrives()
        settle()
        assertEquals(2, index)
    }
}
