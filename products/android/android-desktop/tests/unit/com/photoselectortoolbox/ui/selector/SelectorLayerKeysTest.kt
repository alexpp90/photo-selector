package com.photoselectortoolbox.ui.selector

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.photoselector.core.Requirement
import com.photoselectortoolbox.data.cache.ScoreDao
import com.photoselectortoolbox.data.model.ImageDimensions
import com.photoselectortoolbox.data.model.ImageItem
import com.photoselectortoolbox.data.repository.CacheRepository
import com.photoselectortoolbox.data.repository.ImageRepository
import com.photoselectortoolbox.data.repository.SettingsRepository
import com.photoselectortoolbox.domain.grouping.GroupingLevel
import com.photoselectortoolbox.domain.guidance.SelectorHint
import com.photoselectortoolbox.domain.interaction.FilingAction
import com.photoselectortoolbox.domain.usecase.ScanImagesUseCase
import com.photoselectortoolbox.ui.fit.installNoImageLoader
import com.photoselectortoolbox.ui.fit.removeNoImageLoader
import com.photoselectortoolbox.ui.theme.PhotoSelectorToolboxTheme
import com.photoselectortoolbox.viewmodel.SelectorViewModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * A key that reaches the selector while a menu or dialog is over it must not file or delete the
 * photo behind it (REQ-AND-LAYOUT.25): the sidebar's menu and the cloud-scan dialog were the two
 * layers [SelectorLayers] did not know. Through the real screen and view model, with a real key.
 */
@Requirement("REQ-AND-LAYOUT.25")
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalMaterial3WindowSizeClassApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-xhdpi")
class SelectorLayerKeysTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val testDispatcher = UnconfinedTestDispatcher()
    private val appScope = CoroutineScope(testDispatcher)
    private val discovery = Channel<List<ImageItem>>(Channel.UNLIMITED)

    private val settingsRepository: SettingsRepository = mockk(relaxed = true) {
        every { selectorSortOrder } returns MutableStateFlow(SettingsRepository.DEFAULT_SELECTOR_SORT_ORDER)
        every { groupingEnabled } returns MutableStateFlow(false)
        every { groupingLevel } returns MutableStateFlow(GroupingLevel.TIME_FILENAME)
        every { sortingEnabled } returns MutableStateFlow(true)
        every { lastFolderUri } returns MutableStateFlow<String?>(null)
        every { filingAction } returns MutableStateFlow(FilingAction.MOVE)
        every { fullscreenButtonsEnabled } returns MutableStateFlow(true)
        every { fullscreenInfoPinned } returns MutableStateFlow(false)
        every { overlayValuesVisible } returns MutableStateFlow(true)
        every { filmstripVisible } returns MutableStateFlow(false)
        every { detailsVisible } returns MutableStateFlow(true)
        every { hasSeenFullscreenGestureHint } returns MutableStateFlow(true)
        every { hasSeenNavHint } returns MutableStateFlow(true)
        every { seenHints } returns MutableStateFlow(SelectorHint.entries.toSet())
        every { selectionFolderName } returns MutableStateFlow(FilingAction.DEFAULT_SELECTION_FOLDER)
        every { pendingDeleteJournal } returns MutableStateFlow<Set<String>>(emptySet())
    }

    private val imageRepository: ImageRepository = mockk(relaxed = true) {
        coEvery { openFolder(any(), any()) } returns "Trip"
        every { canTrash(any()) } returns true
        coEvery { getExifData(any(), any()) } returns null
        coEvery { resolveDimensions(any(), any()) } returns emptyMap<String, ImageDimensions>()
    }

    private lateinit var viewModel: SelectorViewModel

    private fun photo(name: String, modified: Long) = ImageItem(
        uri = "content://test/folder/$name",
        fileName = name,
        fileSize = 1,
        lastModified = modified,
        mimeType = "image/jpeg",
        imageWidth = 1500,
        imageHeight = 1000,
    )

    private fun host(folder: String = "content://test/folder") {
        installNoImageLoader(ApplicationProvider.getApplicationContext())
        Dispatchers.setMain(testDispatcher)
        every { imageRepository.discoverImages(any()) } returns discovery.receiveAsFlow()
        viewModel = SelectorViewModel(
            imageRepository = imageRepository,
            scanImagesUseCase = mockk<ScanImagesUseCase>(relaxed = true),
            cacheRepository = mockk<CacheRepository>(relaxed = true),
            settingsRepository = settingsRepository,
            scoreDao = mockk<ScoreDao>(relaxed = true) { coEvery { getScore(any()) } returns null },
            appScope = appScope,
            context = ApplicationProvider.getApplicationContext(),
        ).also { it.ioDispatcher = testDispatcher }
        viewModel.selectFolder(Uri.parse(folder))
        discovery.trySend(listOf(photo("A.JPG", 3_000), photo("B.JPG", 2_000), photo("C.JPG", 1_000)))
        discovery.close()
        rule.setContent {
            PhotoSelectorToolboxTheme {
                SelectorScreen(
                    windowSizeClass = WindowSizeClass.calculateFromSize(DpSize(1280.dp, 800.dp)),
                    viewModel = viewModel,
                )
            }
        }
        rule.waitUntil(5_000) { tagExists("selector.frame.current") }
    }

    @After
    fun tearDown() {
        removeNoImageLoader()
        appScope.cancel()
        if (this::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private fun tagExists(tag: String) =
        rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun pressKey(key: Key) {
        rule.onNodeWithTag("selector_root", useUnmergedTree = true).performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    private fun assertNothingWasDoneToThePhoto() {
        val state = viewModel.uiState.value
        assertEquals(3, state.images.size)
        assertFalse("no delete prompt behind the layer", state.showDeleteConfirmation)
        assertTrue("nothing was filed", state.undoHistory.isEmpty())
        assertEquals(0, state.sessionMovedCount)
    }

    @Test
    fun `a filing key while the sidebar menu is open files nothing`() {
        host()
        rule.onNodeWithTag("sidebar_more", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertTrue("the menu is open", tagExists("menu_scan"))

        pressKey(Key.M)
        pressKey(Key.Delete)
        pressKey(Key.C)

        assertNothingWasDoneToThePhoto()
    }

    @Test
    fun `a filing key while the cloud scan dialog is open files nothing`() {
        host(folder = "content://com.example.cloud/tree/x")
        viewModel.startScan()
        rule.waitForIdle()
        assertTrue("the dialog is open", viewModel.uiState.value.showCloudScanConfirmation)

        pressKey(Key.M)
        pressKey(Key.Delete)

        assertNothingWasDoneToThePhoto()
        assertTrue("and the dialog is still there", viewModel.uiState.value.showCloudScanConfirmation)
    }

    @Test
    fun `Escape closes the cloud scan dialog and nothing else`() {
        host(folder = "content://com.example.cloud/tree/x")
        viewModel.startScan()
        rule.waitForIdle()

        pressKey(Key.Escape)

        assertFalse(viewModel.uiState.value.showCloudScanConfirmation)
        assertEquals("the scan did not start", false, viewModel.uiState.value.isScanRunning)
        assertEquals(3, viewModel.uiState.value.images.size)
    }

    @Test
    fun `Escape closes the sidebar menu`() {
        host()
        rule.onNodeWithTag("sidebar_more", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertTrue(tagExists("menu_scan"))

        pressKey(Key.Escape)

        assertFalse("one Escape closes the menu", tagExists("menu_scan"))
        assertNull(viewModel.uiState.value.error)
    }
}
