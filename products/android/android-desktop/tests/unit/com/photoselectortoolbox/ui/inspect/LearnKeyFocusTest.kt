package com.photoselectortoolbox.ui.inspect

import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.photoselector.core.Requirement
import com.photoselectortoolbox.data.model.ImageItem
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Learn takes its keys when the window comes back (`FD-UI-10`): focus is claimed on entry and again
 * every time the window's focus changes, as on the selector, so the first key after a window
 * switch is not lost. Learn has no undoable action (a rating is set again, never undone; there is
 * no delete or filing here), so Ctrl+Z has nothing to route to.
 */
@Requirement("REQ-AND-INSPECT.01")
@OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33], qualifiers = "w1280dp-h800dp-xhdpi")
class LearnKeyFocusTest {

    @get:Rule
    val rule = createComposeRule()

    private val photo = ImageItem(
        uri = "content://test/folder/a.jpg",
        fileName = "a.jpg",
        fileSize = 1,
        lastModified = 1,
        mimeType = "image/jpeg",
    )

    private var windowFocused by mutableStateOf(true)
    private val windowInfo = object : WindowInfo {
        override val isWindowFocused: Boolean get() = windowFocused
    }
    private val rated = mutableListOf<Int>()

    private fun host() {
        rule.setContent {
            CompositionLocalProvider(LocalWindowInfo provides windowInfo) {
                InspectScreenContent(
                    currentImage = photo,
                    images = listOf(photo),
                    currentIndex = 0,
                    windowSizeClass = WindowSizeClass.calculateFromSize(DpSize(1280.dp, 800.dp)),
                    onNavigateToSelector = {},
                    onSelectImage = {},
                    onPrevious = {},
                    onNext = {},
                    onSetRating = { _, rating -> rated += rating },
                )
            }
        }
        rule.waitForIdle()
    }

    private fun press(key: Key) {
        rule.onNodeWithTag("inspect_screen").performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    @Test
    fun `a key is handled on entry`() {
        host()
        rule.onNodeWithTag("inspect_screen").assertIsFocused()

        press(Key.Three)

        assertEquals(listOf(3), rated)
    }

    @Test
    fun `a key is handled after the window lost and regained focus`() {
        host()
        windowFocused = false
        rule.waitForIdle()
        // Something inside the screen holds the focus, as after a click on it. (clearFocus would
        // prove nothing: Compose gives the focus straight back to the screen.)
        rule.onAllNodes(isFocusable() and hasAnyAncestor(hasTestTag("inspect_screen"))).onFirst().requestFocus()
        rule.waitForIdle()
        rule.onNodeWithTag("inspect_screen").assertIsNotFocused()

        windowFocused = true
        rule.waitForIdle()
        rule.onNodeWithTag("inspect_screen").assertIsFocused()
        press(Key.Four)

        assertEquals("the first key after the window came back is not lost", listOf(4), rated)
    }
}
