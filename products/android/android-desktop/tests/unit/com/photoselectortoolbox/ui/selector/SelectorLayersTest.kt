package com.photoselectortoolbox.ui.selector

import androidx.compose.ui.input.key.Key
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every layer over the selector takes the keys, and Escape closes them one at a time, topmost first. */
class SelectorLayersTest {

    private val each = mapOf(
        "scan sheet" to SelectorLayers(scanSheet = true),
        "sidebar menu" to SelectorLayers(moreMenu = true),
        "guide" to SelectorLayers(guide = true),
        "go to photo" to SelectorLayers(goToPhoto = true),
        "sort menu" to SelectorLayers(sortMenu = true),
        "delete prompt" to SelectorLayers(deleteConfirmation = true),
        "cloud scan prompt" to SelectorLayers(cloudScanConfirmation = true),
        "uncompleted deletions prompt" to SelectorLayers(uncompletedDeletions = true),
    )

    @Test
    fun `no layer, no overlay`() {
        val none = SelectorLayers()
        assertFalse(none.sheetOpen)
        assertFalse(none.windowOverlayOpen)
        assertNull(none.topmost())
    }

    @Test
    fun `every sheet, menu and dialog swallows the shortcuts`() {
        each.forEach { (name, layers) -> assertTrue("$name must take the keys", layers.sheetOpen) }
    }

    @Test
    fun `every layer but the guide takes the selector's focus`() {
        each.filterKeys { it != "guide" }.forEach { (name, layers) -> assertTrue("$name takes focus", layers.windowOverlayOpen) }
        assertFalse(SelectorLayers(guide = true).windowOverlayOpen)
        assertTrue(SelectorLayers(fullscreen = true).windowOverlayOpen)
        assertTrue(SelectorLayers(contextMenu = true).windowOverlayOpen)
    }

    @Test
    fun `Escape closes the topmost layer first`() {
        val all = SelectorLayers(
            scanSheet = true, fullscreen = true, moreMenu = true, guide = true, goToPhoto = true, sortMenu = true,
            contextMenu = true, deleteConfirmation = true, cloudScanConfirmation = true, uncompletedDeletions = true,
        )
        val closed = mutableListOf<SelectorLayer>()
        var layers = all
        while (true) {
            val top = layers.topmost() ?: break
            closed += top
            layers = when (top) {
                SelectorLayer.GO_TO_PHOTO -> layers.copy(goToPhoto = false)
                SelectorLayer.SORT_MENU -> layers.copy(sortMenu = false)
                SelectorLayer.MORE_MENU -> layers.copy(moreMenu = false)
                SelectorLayer.FULLSCREEN -> layers.copy(fullscreen = false)
                SelectorLayer.CONTEXT_MENU -> layers.copy(contextMenu = false)
                SelectorLayer.SCAN_SHEET -> layers.copy(scanSheet = false)
                SelectorLayer.GUIDE -> layers.copy(guide = false)
                SelectorLayer.DELETE_CONFIRMATION -> layers.copy(deleteConfirmation = false)
                SelectorLayer.CLOUD_SCAN_CONFIRMATION -> layers.copy(cloudScanConfirmation = false)
                SelectorLayer.UNCOMPLETED_DELETIONS -> layers.copy(uncompletedDeletions = false)
            }
        }

        // The enum lists the layers topmost first, each once.
        assertEquals(SelectorLayer.entries.toList(), closed)
    }

    private fun press(key: Key, layers: SelectorLayers, filed: MutableList<String>): Boolean = handleSelectorKey(
        key = key,
        sheetOpen = layers.sheetOpen,
        contextMenuOpen = layers.contextMenu,
        fullscreenOpen = layers.fullscreen,
        maximised = false,
        actions = SelectorActions({ filed += "move" }, { filed += "copy" }, { filed += "delete" }, {}, {}, {}, {}, {}),
        onPrevious = {},
        onNext = {},
        onMaximise = {},
        onShowShortcuts = {},
        onCloseOverlays = {},
    )

    @Test
    fun `a filing key under any layer does nothing, and acts on a bare selector`() {
        val filed = mutableListOf<String>()
        each.forEach { (name, layers) ->
            listOf(Key.M, Key.C, Key.Delete, Key.Backspace).forEach { key ->
                assertFalse("$key under the $name", press(key, layers, filed))
            }
        }
        assertEquals(emptyList<String>(), filed)

        listOf(SelectorLayers(contextMenu = true), SelectorLayers(fullscreen = true)).forEach { layers ->
            assertFalse(press(Key.Delete, layers, filed))
        }
        assertEquals(emptyList<String>(), filed)

        assertTrue(press(Key.Delete, SelectorLayers(), filed))
        assertEquals(listOf("delete"), filed)
    }
}
