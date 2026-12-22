package com.phototok.ui.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.photoselector.core.Requirement
import com.phototok.ui.theme.PhotoTokTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Every row of a Settings radio group is a 48 x 48 dp target (REQ-TOK-UX.03). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h800dp-xxhdpi")
class SettingsRadioGroupTouchTargetTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Requirement("REQ-TOK-UX.03")
    fun everyRadioRowIsAtLeast48dpInBothAxes() {
        rule.setContent {
            PhotoTokTheme {
                Box(Modifier.width(360.dp)) {
                    SettingsRadioGroup(
                        title = "Format",
                        options = listOf(1 to "All", 2 to "RAW", 3 to "JPEG"),
                        selected = 1,
                        onSelect = {},
                    )
                }
            }
        }
        rule.waitForIdle()
        val density = rule.density.density
        val rows = rule.onAllNodes(isSelectable()).fetchSemanticsNodes()
        assertEquals(3, rows.size)
        rows.forEach { row ->
            val b = row.boundsInRoot
            assertTrue("row is ${b.width / density} x ${b.height / density} dp", b.width >= 48f * density - 0.5f && b.height >= 48f * density - 0.5f)
        }
    }

    @Test
    fun noUiTextIsUpperCasedWithoutALocale() {
        val dir = File("src/com/phototok")
        assertTrue("run from the :phototok module directory: ${dir.absolutePath}", dir.isDirectory)
        val offenders = dir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> f.readLines().withIndex().filter { it.value.contains(".uppercase()") }.map { "${f.name}:${it.index + 1}" } }
            .toList()
        assertEquals("uppercase() without a locale: $offenders", emptyList<String>(), offenders)
    }
}
