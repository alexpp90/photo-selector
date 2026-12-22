package com.phototok.ui.phonemode

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A rotation re-parents the feed viewer instead of rebuilding it (2026-11-29: on a Galaxy S25 Ultra
 * the feed jumped to an older photo when the phone was turned to landscape). The pager here stands
 * in for [PhoneModeViewer]'s: it must be the same pager on the same page after each switch, without
 * being told the page again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-port-xxhdpi")
class FeedViewerHostTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun rotationKeepsThePagerAndItsPage() {
        var landscape by mutableStateOf(false)
        val pagers = mutableListOf<PagerState>()
        rule.setContent {
            FeedViewerHost(
                landscape = landscape,
                leftPanel = { Box(Modifier.width(72.dp).fillMaxHeight().testTag("left")) },
                rightPanel = { Box(Modifier.width(72.dp).fillMaxHeight().testTag("right")) },
            ) { _ ->
                // initialPage 0 on purpose: a rebuilt pager would come back on page 0, not page 7.
                val state = rememberPagerState(initialPage = 0, pageCount = { 40 })
                if (pagers.lastOrNull() !== state) pagers += state
                VerticalPager(state = state, modifier = Modifier.fillMaxSize().testTag("pager")) { page ->
                    Box(Modifier.fillMaxSize().testTag("page-$page"))
                }
            }
        }
        rule.waitForIdle()
        runBlocking { pagers.last().scrollToPage(7) }
        rule.waitForIdle()

        landscape = true
        rule.waitForIdle()
        rule.onNodeWithTag("left").assertIsDisplayed()
        rule.onNodeWithTag("page-7").assertIsDisplayed()
        assertEquals("one pager across portrait and landscape", 1, pagers.size)
        assertEquals(7, pagers.single().currentPage)

        landscape = false
        rule.waitForIdle()
        rule.onNodeWithTag("page-7").assertIsDisplayed()
        assertSame(pagers.first(), pagers.last())
        assertEquals("one pager after rotating back", 1, pagers.size)
        assertEquals(7, pagers.single().currentPage)
    }
}
