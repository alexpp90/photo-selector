package com.photoselectortoolbox.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.photoselectortoolbox.MainActivity
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import com.photoselectortoolbox.str
import com.photoselectortoolbox.R

/**
 * Instrumented tests for navigation between screens.
 * Verifies that tapping navigation items shows the correct screen content.
 *
 * These tests run on an emulator or real Android device.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class NavigationTest {

    // Outermost: the activity must start in the expanded geometry these tests assert.
    @get:Rule(order = 0)
    val geometryRule = WindowGeometryRule()

    @get:Rule(order = 1)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun enableAccessibilityChecks() {
        composeRule.enableAccessibilityChecks()
    }

    @ExpandedWindow
    @Test
    fun selectorScreenIsDefaultDestination() {
        composeRule.waitUntil(timeoutMillis = 15000) {
            composeRule.onAllNodesWithText(str(R.string.empty_select_folder), substring = false, ignoreCase = true)
                .fetchSemanticsNodes().isNotEmpty() ||
            composeRule.onAllNodesWithText("Select photos folder", substring = false, ignoreCase = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        dismissGestureTutorialIfShown()
        requireExpandedLayout()
        composeRule.onNodeWithText(str(R.string.dialog_body_choose_shoot_folder), substring = true, ignoreCase = true)
            .assertIsDisplayed()
    }

    @ExpandedWindow
    @Test
    fun navigateToStatistics() {
        composeRule.waitUntil(timeoutMillis = 15000) {
            composeRule.onAllNodesWithText(str(R.string.empty_select_folder), substring = false, ignoreCase = true)
                .fetchSemanticsNodes().isNotEmpty() ||
            composeRule.onAllNodesWithText("Select photos folder", substring = false, ignoreCase = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        dismissGestureTutorialIfShown()
        requireExpandedLayout()

        // Tap on the Statistics nav item
        composeRule.onNodeWithTag("nav_statistics").performClick()

        composeRule.waitForIdle()

        // Statistics screen should show its empty state description
        composeRule.onNodeWithText(str(R.string.dialog_body_stats_select_folder), substring = true, ignoreCase = true)
            .assertIsDisplayed()
    }

    @ExpandedWindow
    @Test
    fun navigateToDuplicates() {
        composeRule.waitUntil(timeoutMillis = 15000) {
            composeRule.onAllNodesWithText(str(R.string.empty_select_folder), substring = false, ignoreCase = true)
                .fetchSemanticsNodes().isNotEmpty() ||
            composeRule.onAllNodesWithText("Select photos folder", substring = false, ignoreCase = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        dismissGestureTutorialIfShown()
        requireExpandedLayout()

        // Dupes sits behind Tools (decision #18 of 2026-11-12).
        composeRule.onNodeWithTag("nav_tools").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_duplicates").performClick()

        composeRule.waitForIdle()

        // Duplicates screen should show its empty state description
        composeRule.onNodeWithText(str(R.string.dialog_body_dupes_select_folder), substring = true, ignoreCase = true)
            .assertIsDisplayed()
    }

    @ExpandedWindow
    @Test
    fun navigateToSettings() {
        composeRule.waitUntil(timeoutMillis = 15000) {
            composeRule.onAllNodesWithText(str(R.string.empty_select_folder), substring = false, ignoreCase = true)
                .fetchSemanticsNodes().isNotEmpty() ||
            composeRule.onAllNodesWithText("Select photos folder", substring = false, ignoreCase = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        dismissGestureTutorialIfShown()
        requireExpandedLayout()

        composeRule.onNodeWithTag("nav_settings").performClick()

        composeRule.waitForIdle()

        // Settings screen should show unique settings text
        composeRule.onNodeWithText(str(R.string.label_analysis_threads), substring = true, ignoreCase = true)
            .assertExists()
    }

    @ExpandedWindow
    @Test
    fun navigateBackToSelector() {
        composeRule.waitUntil(timeoutMillis = 15000) {
            composeRule.onAllNodesWithText(str(R.string.empty_select_folder), substring = false, ignoreCase = true)
                .fetchSemanticsNodes().isNotEmpty() ||
            composeRule.onAllNodesWithText("Select photos folder", substring = false, ignoreCase = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        dismissGestureTutorialIfShown()
        requireExpandedLayout()

        // Navigate away first
        composeRule.onNodeWithTag("nav_settings").performClick()
        composeRule.waitForIdle()

        // Navigate back to Selector
        composeRule.onNodeWithTag("nav_selector").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(str(R.string.dialog_body_choose_shoot_folder), substring = true, ignoreCase = true)
            .assertIsDisplayed()
    }

    /**
     * Every test here carries [ExpandedWindow], so [WindowGeometryRule] has made the window
     * expanded; this fails, instead of returning, when the sidebar layout is not on screen. The
     * tests used to return after one assertion on CI's phone-class emulator and passed there
     * without checking any navigation (FD-UI-9).
     */
    private fun requireExpandedLayout() {
        val widthDp = composeRule.activity.resources.configuration.screenWidthDp
        assertTrue("the window must be expanded (>= 840 dp) but it is $widthDp dp wide", widthDp >= 840)
        assertTrue(
            "the expanded layout is on screen",
            composeRule.onAllNodesWithText(str(R.string.empty_select_folder), substring = false, ignoreCase = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
    }

    private fun dismissGestureTutorialIfShown() {
        if (composeRule.onAllNodes(hasText(str(R.string.action_got_it), ignoreCase = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onAllNodes(hasText(str(R.string.action_got_it), ignoreCase = true), useUnmergedTree = true).onFirst().performClick()
            composeRule.waitUntil(timeoutMillis = 15000) {
                composeRule.onAllNodes(hasText(str(R.string.action_got_it), ignoreCase = true), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
            }
        }
        if (composeRule.onAllNodes(hasText(str(R.string.title_gestures), ignoreCase = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onAllNodes(hasText(str(R.string.title_gestures), ignoreCase = true), useUnmergedTree = true).onFirst().performClick()
        }
    }
}
