package com.photoselectortoolbox.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Test

/** Which transfers the Done card's safe-to-format line still waits for ([withFilingStarted]). */
class FilingsInFlightTest {

    @Test
    fun `a transfer ends only itself`() {
        val state = SelectorUiState().withFilingStarted("a").withFilingStarted("b").withFilingEnded("a")

        assertEquals(setOf("b"), state.filingsInFlight)
    }

    @Test
    fun `a late result from before the folder was opened again does not end a running transfer`() {
        // "old" started, the folder was closed and opened again (nothing in flight), "new" started.
        val reopened = SelectorUiState().withFilingStarted("new")

        assertEquals(setOf("new"), reopened.withFilingEnded("old").filingsInFlight)
    }
}
