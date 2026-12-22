package com.phototok.ui.phonemode

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.photoselector.core.Requirement
import com.phototok.R
import com.phototok.data.model.ImageItem
import com.phototok.ui.theme.PhotoTokTheme
import com.phototok.viewmodel.SelectionViewerTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Share and Open with in the Selection viewer (read-only): the long-press menu and the TalkBack
 * actions call the handlers the screen wires to the photo on screen; before, both were no-ops there.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h851dp-port-xxhdpi")
class SelectionViewerShareTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val photos = (1..2).map {
        ImageItem(
            uri = "content://photos/$it.jpg",
            fileName = "$it.jpg",
            fileSize = 1,
            lastModified = it.toLong(),
            mimeType = "image/jpeg",
            imageWidth = 100,
            imageHeight = 50,
        )
    }

    private var shares = 0
    private var opens = 0

    private fun show() {
        rule.setContent {
            PhotoTokTheme {
                SelectionFolderViewer(
                    images = photos,
                    currentIndex = 0,
                    folderName = "Selection",
                    activeTab = SelectionViewerTab.SELECTION,
                    showTabs = false,
                    favouriteCount = 0,
                    selectionCount = 2,
                    showExifOverlay = false,
                    onSelectTab = {},
                    onShareBatch = {},
                    onShareCurrentPhoto = { shares++ },
                    onOpenWithCurrentPhoto = { opens++ },
                    onCopyFavouritesToFolder = {},
                    onNavigate = {},
                    onClose = {},
                )
            }
        }
        rule.waitForIdle()
    }

    private fun openMenu() {
        rule.onAllNodes(hasTestTag("viewer.photo")).onFirst().performTouchInput { longClick() }
        rule.waitUntil(5_000) {
            rule.onAllNodes(hasText(rule.activity.getString(R.string.action_share))).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    @Requirement("REQ-TOK-GESTURE.03")
    fun longPressShareAndOpenWithReachTheHandlers() {
        show()
        openMenu()
        rule.onAllNodes(hasText(rule.activity.getString(R.string.action_share))).onFirst().performClick()
        assertEquals(1, shares)

        openMenu()
        rule.onAllNodes(hasText(rule.activity.getString(R.string.action_open_with))).onFirst().performClick()
        assertEquals(1, opens)
    }

    @Test
    @Requirement("REQ-TOK-GESTURE.03")
    fun talkBackActionsReachTheHandlers() {
        show()
        val root = rule.onAllNodes(hasTestTag("viewer.photo")).onFirst().fetchSemanticsNode()
        val actions = generateSequence(root) { it.parent }
            .mapNotNull { it.config.getOrNull(SemanticsActions.CustomActions) }
            .first()
        val share = actions.single { it.label == rule.activity.getString(R.string.action_share) }
        val open = actions.single { it.label == rule.activity.getString(R.string.action_open_with) }
        rule.runOnUiThread { share.action(); open.action() }
        assertTrue(shares == 1 && opens == 1)
    }
}
