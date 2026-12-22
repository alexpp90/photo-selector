package com.photoselectortoolbox.viewmodel

import com.photoselectortoolbox.domain.guidance.SelectorHint
import android.net.Uri
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.photoselectortoolbox.data.cache.ScoreDao
import kotlinx.coroutines.yield
import com.photoselectortoolbox.domain.usecase.ScanProgress
import com.photoselectortoolbox.data.model.ScanResult
import com.photoselectortoolbox.data.cache.ScoreEntity
import com.photoselector.core.model.ExifData
import com.photoselectortoolbox.data.model.ImageDimensions
import com.photoselectortoolbox.data.model.CompanionFile
import com.photoselectortoolbox.data.model.ImageItem
import com.photoselectortoolbox.data.repository.CacheRepository
import com.photoselectortoolbox.data.repository.FileOperationResult
import com.photoselectortoolbox.data.repository.ImageRepository
import com.photoselectortoolbox.data.repository.SettingsRepository
import androidx.compose.ui.input.key.Key
import com.photoselectortoolbox.domain.curation.DeferredDeletion
import com.photoselectortoolbox.domain.curation.FileIdentity
import com.photoselectortoolbox.domain.curation.SnackbarLifetime
import com.photoselectortoolbox.domain.curation.UndoableOperation
import com.photoselectortoolbox.domain.grouping.GroupingLevel
import com.photoselectortoolbox.domain.interaction.FilingAction
import com.photoselectortoolbox.domain.session.SelectorSortOrder
import com.photoselectortoolbox.domain.usecase.ScanImagesUseCase
import com.photoselectortoolbox.ui.selector.SelectorActions
import com.photoselectortoolbox.ui.selector.handleSelectorKey
import com.photoselectortoolbox.data.model.FolderDescription
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.photoselectortoolbox.testing.en

/**
 * The selector's session behaviour: progressive loading, optimistic filing,
 * deferred deletion and the undo that follows from them.
 *
 * Robolectric rather than an emulator because everything under test here is
 * state transition — the Android surface actually needed is `Uri.parse` and a
 * `Context`. Folders are opened through [ImageRepository.openFolder], which is
 * the seam that keeps SAF's `DocumentFile` dance behind the repository — so a
 * stubbed folder name is all it takes to exercise the real discovery, merge and
 * filing code.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SelectorViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    /**
     * The application scope the ViewModel files and deletes on.
     *
     * Held by the test rather than created per ViewModel so [tearDown] can cancel
     * it. It outlives `viewModelScope` by design — that is what lets a filing
     * operation survive the screen going away — so work left running on it would
     * otherwise still be dispatching while `resetMain` swaps the dispatcher out.
     */
    private val appScope = CoroutineScope(testDispatcher)

    private val groupingEnabledFlow = MutableStateFlow(false)
    private val selectorSortOrderFlow = MutableStateFlow(SelectorSortOrder.OLDEST_FIRST)
    private val groupingLevelFlow = MutableStateFlow(GroupingLevel.TIME_FILENAME)
    private val sortingEnabledFlow = MutableStateFlow(true)
    private val lastFolderUriFlow = MutableStateFlow<String?>(null)
    private val filingActionFlow = MutableStateFlow(FilingAction.COPY)
    private val fullscreenButtonsFlow = MutableStateFlow(true)
    private val fullscreenInfoPinnedFlow = MutableStateFlow(false)
    private val overlayValuesFlow = MutableStateFlow(true)
    private val filmstripVisibleFlow = MutableStateFlow(true)
    private val detailsVisibleFlow = MutableStateFlow(true)
    private val seenFullscreenHintFlow = MutableStateFlow(true)
    private val seenNavHintFlow = MutableStateFlow(true)
    private val selectionFolderNameFlow = MutableStateFlow(FilingAction.DEFAULT_SELECTION_FOLDER)
    private val customDestinationFlow = MutableStateFlow<String?>(null)
    private val pendingDeleteJournalFlow = MutableStateFlow<Set<String>>(emptySet())
    private val pendingDeleteIdentitiesFlow = MutableStateFlow<Map<String, FileIdentity>>(emptyMap())

    /** What the provider reports for every file unless a test says otherwise. */
    private val unchanged = FileIdentity(size = 1, lastModified = 1)

    /** Discovery batches, pushed by the test to imitate progressive enumeration. */
    private val discovery = MutableSharedFlow<List<ImageItem>>(replay = 1)

    private companion object {
        const val FOLDER_URI = "content://test/folder"
        const val OTHER_FOLDER_URI = "content://test/other"
    }

    private val settingsRepository: SettingsRepository = mockk(relaxed = true) {
        every { groupingEnabled } returns groupingEnabledFlow
        every { selectorSortOrder } returns selectorSortOrderFlow
        every { groupingLevel } returns groupingLevelFlow
        every { sortingEnabled } returns sortingEnabledFlow
        every { lastFolderUri } returns lastFolderUriFlow
        every { filingAction } returns filingActionFlow
        every { fullscreenButtonsEnabled } returns fullscreenButtonsFlow
        every { fullscreenInfoPinned } returns fullscreenInfoPinnedFlow
        every { overlayValuesVisible } returns overlayValuesFlow
        every { filmstripVisible } returns filmstripVisibleFlow
        every { detailsVisible } returns detailsVisibleFlow
        every { hasSeenFullscreenGestureHint } returns seenFullscreenHintFlow
        every { hasSeenNavHint } returns seenNavHintFlow
        every { selectionFolderName } returns selectionFolderNameFlow
        every { customSelectionDestinationUri } returns customDestinationFlow
        every { pendingDeleteJournal } returns pendingDeleteJournalFlow
        every { pendingDeleteIdentities } returns pendingDeleteIdentitiesFlow
    }

    private val imageRepository: ImageRepository = mockk(relaxed = true) {
        coEvery { openFolder(any(), any()) } returns "Test Shoot"
        every { discoverImages(any()) } returns discovery
        every { canTrash(any()) } returns false
        coEvery { getExifData(any(), any()) } returns null
        coEvery { resolveDimensions(any(), any()) } returns emptyMap<String, ImageDimensions>()
        coEvery { deleteImage(any(), any()) } returns true
        coEvery { documentIdentity(any(), any()) } returns unchanged
        coEvery { moveBundle(any(), any(), any(), any()) } coAnswers {
            val ctx = firstArg<android.content.Context>()
            val item = secondArg<ImageItem>()
            val dest = thirdArg<Uri>()
            val sort = arg<Boolean>(3)
            moveImage(ctx, Uri.parse(item.uri), dest, sort).let { res ->
                if (item.parentDocumentId != null && res.parentDocumentId == null) {
                    res.copy(parentDocumentId = item.parentDocumentId)
                } else {
                    res
                }
            }
        }
        coEvery { copyBundle(any(), any(), any(), any()) } coAnswers {
            val ctx = firstArg<android.content.Context>()
            val item = secondArg<ImageItem>()
            val dest = thirdArg<Uri>()
            val sort = arg<Boolean>(3)
            copyImage(ctx, Uri.parse(item.uri), dest, sort).let { res ->
                if (item.parentDocumentId != null && res.parentDocumentId == null) {
                    res.copy(parentDocumentId = item.parentDocumentId)
                } else {
                    res
                }
            }
        }
        coEvery { undoMoveBundle(any(), any(), any(), any()) } coAnswers {
            val ctx = firstArg<android.content.Context>()
            val uris = secondArg<List<String>>()
            val root = thirdArg<Uri>()
            undoMove(ctx, Uri.parse(uris.first()), root)
        }
    }

    private val scanImagesUseCase: ScanImagesUseCase = mockk(relaxed = true)

    private val cacheRepository: CacheRepository = mockk(relaxed = true)

    private val scoreDao: ScoreDao = mockk(relaxed = true) {
        coEvery { getScore(any()) } returns null
    }

    /**
     * Fixtures keep the order they are listed in: every photo is a moment later than
     * the one built before it, and these suites run on the oldest-first order. The
     * default order (newest first) is pinned in [SelectorSortJumpViewModelTest].
     */
    private var clock = 0L

    private fun nextModified(): Long = ++clock

    private fun image(name: String) = ImageItem(
        uri = "content://test/folder/$name",
        fileName = name,
        fileSize = 1,
        lastModified = nextModified(),
        mimeType = "image/jpeg",
    )

    private val viewModels = mutableListOf<SelectorViewModel>()

    private fun buildViewModel(): SelectorViewModel {
        val viewModel = SelectorViewModel(
            imageRepository = imageRepository,
            scanImagesUseCase = scanImagesUseCase,
            cacheRepository = cacheRepository,
            settingsRepository = settingsRepository,
            scoreDao = scoreDao,
            appScope = appScope,
            context = ApplicationProvider.getApplicationContext(),
        )
        // IO hops on the test dispatcher: on Dispatchers.IO a hop resumes on Main from another
        // thread and can race `resetMain` in the teardown ("Dispatchers.Main is used concurrently
        // with setting it", SelectorSortJumpViewModelTest, CI run 41781784118).
        viewModel.ioDispatcher = testDispatcher
        viewModels.add(viewModel)
        return viewModel
    }

    private suspend fun loadFolder(vararg images: ImageItem): SelectorViewModel {
        val viewModel = buildViewModel()
        viewModel.selectFolder(Uri.parse(FOLDER_URI))
        discovery.emit(images.toList())
        return viewModel
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        appScope.cancel()
        viewModels.forEach { it.viewModelScope.cancel() }
        viewModels.clear()
        Dispatchers.resetMain()
        discovery.resetReplayCache()
    }

    // ── Progressive loading ──────────────────────────────────────────────

    @Test
    fun `a later batch appends without moving the photographer`() = runTest {
        val viewModel = loadFolder(image("a"), image("b"), image("c"))
        viewModel.navigateToImage(2)

        // Cumulative emission: the first three are in it again.
        discovery.emit(listOf(image("a"), image("b"), image("c"), image("d"), image("e")))

        val state = viewModel.uiState.value
        assertEquals(listOf("a", "b", "c", "d", "e"), state.images.map { it.fileName })
        assertEquals("c", state.currentImage?.fileName)
    }

    @Test
    fun `a frame filed away is not resurrected by the next batch`() = runTest {
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", "content://test/selection/a")

        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()
        assertEquals(listOf("b"), viewModel.uiState.value.images.map { it.fileName })

        discovery.emit(listOf(image("a"), image("b"), image("c")))

        assertEquals(listOf("b", "c"), viewModel.uiState.value.images.map { it.fileName })
    }

    @Test
    fun `enumeration is flagged while the folder is still growing`() = runTest {
        // What puts the `+` on `127 / 842+`. The total is a running total until
        // the discovery flow completes.
        val streaming = loadFolder(image("a"), image("b"))
        assertTrue(streaming.uiState.value.isEnumerating)
        assertFalse(streaming.uiState.value.isLoading)
    }

    @Test
    fun `enumeration stops being flagged once discovery completes`() = runTest {
        every { imageRepository.discoverImages(any()) } returns
            flowOf(listOf(image("a"), image("b")))

        val settled = buildViewModel()
        settled.selectFolder(Uri.parse(FOLDER_URI))

        assertFalse(settled.uiState.value.isEnumerating)
        assertEquals(2, settled.uiState.value.images.size)
    }

    @Test
    fun `selecting a new folder clears the published set so the folder is not empty`() = runTest {
        val viewModel = loadFolder(image("a"), image("b"))
        assertEquals(2, viewModel.uiState.value.images.size)

        // Same URIs, different folder. A surviving published set would
        // de-duplicate them all away and leave a silently empty screen.
        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))
        discovery.emit(listOf(image("a"), image("b")))

        assertEquals(2, viewModel.uiState.value.images.size)
        assertEquals(0, viewModel.uiState.value.currentIndex)
    }

    // ── Optimistic filing ────────────────────────────────────────────────

    @Test
    fun `a move leaves the list before the transfer completes`() = runTest {
        // The point of the change: gate the repository on a deferred and assert
        // the list has already advanced. A test that only checks the settled
        // state cannot tell optimistic from blocking.
        val transfer = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } coAnswers {
            transfer.await()
        }

        val viewModel = loadFolder(image("a"), image("b"), image("c"))
        viewModel.moveToSelection()

        assertFalse(transfer.isCompleted)
        assertEquals(listOf("b", "c"), viewModel.uiState.value.images.map { it.fileName })
        assertEquals("b", viewModel.uiState.value.currentImage?.fileName)
        assertFalse("no spinner for a filing action", viewModel.uiState.value.isLoading)
        assertEquals("Moved a · Selection", viewModel.uiState.value.snackbarMessage?.en())

        transfer.complete(FileOperationResult.success("content://test/folder/a", "content://test/sel/a"))
        assertEquals(listOf("b", "c"), viewModel.uiState.value.images.map { it.fileName })
    }

    @Test
    fun `the confirmation names the folder the photographer configured`() = runTest {
        // Guards the wiring, not the wording: SelectionActionLabels is already
        // unit-tested with a renamed folder, but every other assertion in this
        // file uses the default name, so passing a constant instead of the
        // configured value would satisfy all of them. Only a renamed folder
        // reaching the snackbar proves the ViewModel actually threads it.
        selectionFolderNameFlow.value = "Picks"
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", "content://test/sel/a")

        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()

        assertEquals("Moved a · Picks", viewModel.uiState.value.snackbarMessage?.en())
    }

    @Test
    fun `a custom destination folder is named in the confirmation and the filing hint`() = runTest {
        // REQ-AND-WORKFLOW.02 (decision of 2026-11-04): say where moved photos go.
        // The sentence names the user's folder, not only the Selection folder inside it.
        val keepers = "content://com.android.externalstorage.documents/tree/primary%3APictures%2FKeepers"
        customDestinationFlow.value = keepers
        coEvery { imageRepository.describeFolder(any(), any()) } returns FolderDescription(
            uri = keepers, displayPath = listOf("Internal storage", "Pictures", "Keepers"), name = "Keepers",
            hasPersistedGrant = true, exists = true, canWrite = true,
        )
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", "content://test/sel/a")

        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()

        assertEquals("Moved a · «Keepers › Selection»", viewModel.uiState.value.snackbarMessage?.en())
        val hint = viewModel.uiState.value.pendingHintText
        assertEquals("Moved to «Keepers › Selection»", hint!!.title.en())
        assertFalse(hint.message.en(), hint.message.en().contains("inside the shoot folder"))
    }

    /**
     * Second pass (`U-32`): opened on a Selection folder, a Copy or Move lands in the second-pass
     * folder (`Final`), and the confirmation and the filing hint say so. They said "Selection",
     * because `SelectionActionLabels.confirmation` was handed the Selection name whatever folder
     * was open (coordinator note, backlog sweep 2026-11-10).
     */
    @Test
    fun `on a second pass the confirmation names the second-pass folder`() = runTest {
        every { settingsRepository.secondarySelectionFolderName } returns MutableStateFlow("Final")
        coEvery { imageRepository.describeFolder(any(), any()) } returns FolderDescription(
            uri = FOLDER_URI, displayPath = listOf("Internal storage", "DCIM", "Selection"), name = "Selection",
            hasPersistedGrant = true, exists = true, canWrite = true, hasSelectionMarker = true,
        )
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", "content://test/folder/Final/a")

        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()

        assertEquals("Moved a · Final", viewModel.uiState.value.snackbarMessage?.en())
        assertEquals("Moved to Final", viewModel.uiState.value.pendingHintText!!.title.en())
    }

    @Test
    fun `a folder that is not a Selection folder keeps the Selection name`() = runTest {
        every { settingsRepository.secondarySelectionFolderName } returns MutableStateFlow("Final")
        coEvery { imageRepository.describeFolder(any(), any()) } returns FolderDescription(
            uri = FOLDER_URI, displayPath = listOf("DCIM", "Trip"), name = "Trip",
            hasPersistedGrant = true, exists = true, canWrite = true,
        )
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", "content://test/sel/a")

        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()

        assertEquals("Moved a · Selection", viewModel.uiState.value.snackbarMessage?.en())
    }

    @Test
    fun `back on the working folder the confirmation is the plain sentence again`() = runTest {
        val keepers = "content://com.android.externalstorage.documents/tree/primary%3APictures%2FKeepers"
        customDestinationFlow.value = keepers
        coEvery { imageRepository.describeFolder(any(), any()) } returns FolderDescription(
            uri = keepers, displayPath = listOf("Keepers"), name = "Keepers",
            hasPersistedGrant = true, exists = true, canWrite = true,
        )
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", "content://test/sel/a")
        val viewModel = loadFolder(image("a"), image("b"), image("c"))
        customDestinationFlow.value = null

        viewModel.moveToSelection()

        assertEquals("Moved a · Selection", viewModel.uiState.value.snackbarMessage?.en())
    }

    @Test
    fun `a copy keeps the frame on screen and confirms it`() = runTest {
        val transfer = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.copyImage(any(), any(), any(), any()) } coAnswers {
            transfer.await()
        }

        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.copyToSelection()

        assertEquals(listOf("a", "b"), viewModel.uiState.value.images.map { it.fileName })
        assertEquals("Copied a · Selection", viewModel.uiState.value.snackbarMessage?.en())
        transfer.complete(FileOperationResult.success("content://test/folder/a", "content://test/sel/a"))
    }

    @Test
    fun `a failed move puts the frame back where it was`() = runTest {
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.failure("content://test/folder/b", "disk full")

        val viewModel = loadFolder(image("a"), image("b"), image("c"))
        viewModel.navigateToImage(1)
        viewModel.moveToSelection()

        val state = viewModel.uiState.value
        assertEquals(listOf("a", "b", "c"), state.images.map { it.fileName })
        assertNotNull(state.error?.en())
        assertNull(state.undoOperation)
    }

    @Test
    fun `a partial move keeps the frame in the list and surfaces the partial error`() = runTest {
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.partial(
                sourceUri = "content://test/folder/b",
                destinationUri = "content://test/sel/b",
                error = "Copied to Selection — original could not be removed",
            )

        val viewModel = loadFolder(image("a"), image("b"), image("c"))
        viewModel.navigateToImage(1)
        viewModel.moveToSelection()

        val state = viewModel.uiState.value
        assertEquals(listOf("a", "b", "c"), state.images.map { it.fileName })
        assertEquals("Copied to Selection — original could not be removed", state.error?.en())
        assertNull(state.undoOperation)
    }

    @Test
    fun `a failed copy rewinds nothing, because the source never left`() = runTest {
        coEvery { imageRepository.copyImage(any(), any(), any(), any()) } returns
            FileOperationResult.failure("content://test/folder/a", "disk full")

        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.copyToSelection()

        assertEquals(listOf("a", "b"), viewModel.uiState.value.images.map { it.fileName })
    }

    // ── Folder switch while a transfer is in flight (Q-7) ────────────────

    private fun otherImage(name: String) = ImageItem(
        uri = "content://test/other/$name",
        fileName = name,
        fileSize = 1,
        lastModified = 1,
        mimeType = "image/jpeg",
    )

    private fun names(viewModel: SelectorViewModel) = viewModel.uiState.value.images.map { it.fileName }

    @Test
    fun `a move that finishes after a folder switch is undoable in its own folder only`() = runTest {
        val transfer = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } coAnswers { transfer.await() }
        coEvery { imageRepository.undoMoveBundle(any(), any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/sel/a", "content://test/folder/a")
        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()

        // The shared test flow replays its last batch to a new collector; start B clean.
        discovery.resetReplayCache()
        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))
        discovery.emit(listOf(otherImage("x"), otherImage("y")))
        transfer.complete(FileOperationResult.success("content://test/folder/a", "content://test/sel/a"))

        assertTrue(viewModel.uiState.value.undoHistory.isEmpty())
        assertEquals(listOf("x", "y"), names(viewModel))
        assertEquals(FOLDER_URI, viewModel.uiState.value.parkedUndo.folders.single())

        // Ctrl+Z in B has nothing to reverse.
        viewModel.undoLastOperation()
        assertEquals(listOf("x", "y"), names(viewModel))
        coVerify(exactly = 0) { imageRepository.undoMoveBundle(any(), any(), any(), any(), any()) }

        discovery.resetReplayCache()
        viewModel.selectFolder(Uri.parse(FOLDER_URI))
        discovery.emit(listOf(image("b")))
        assertTrue(viewModel.uiState.value.undoHistory.single() is UndoableOperation.ReverseMove)
        viewModel.undoLastOperation()

        assertEquals(listOf("a", "b"), names(viewModel))
        coVerify(exactly = 1) {
            imageRepository.undoMoveBundle(any(), listOf("content://test/sel/a"), Uri.parse(FOLDER_URI), any(), any())
        }
    }

    /**
     * Backlog 2026-11-12 (done counts): a failed undo puts the move back on screen and on the
     * stack, so the Done card's moved count and kept files go back with it; the retry takes them
     * back once.
     */
    @Test
    fun `a failed undo of a move keeps the move counted`() = runTest {
        // A document URI, as a provider hands out: kept files are keyed by its document id.
        val moved = "content://test.docs/tree/root/document/root%2FSelection%2Fa"
        val keptAs = "root/Selection/a"
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", moved)
        coEvery { imageRepository.undoMoveBundle(any(), any(), any(), any(), any()) } returnsMany listOf(
            FileOperationResult.failure(moved, "provider hiccup"),
            FileOperationResult.success(moved, "content://test/folder/a"),
        )
        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()
        assertEquals(1, viewModel.uiState.value.sessionMovedCount)

        viewModel.undoLastOperation()
        assertEquals("the move failed to go back, so it still counts", 1, viewModel.uiState.value.sessionMovedCount)
        assertEquals(setOf(keptAs), viewModel.uiState.value.sessionKeptFiles.keys)

        viewModel.undoLastOperation()
        assertEquals(0, viewModel.uiState.value.sessionMovedCount)
        assertTrue(viewModel.uiState.value.sessionKeptFiles.isEmpty())
    }

    /**
     * Safe to format (REQ-AND-WORKFLOW.02): a moved file whose destination the transfer did not
     * report as a document is recorded as unverifiable; undoing the move forgets it again, or the
     * Done card would count a photo that went back as missing.
     */
    @Test
    fun `an undone move leaves no kept file behind, whatever its destination looked like`() = runTest {
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", "content://test/sel/a")
        coEvery { imageRepository.undoMoveBundle(any(), any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/sel/a", "content://test/folder/a")
        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()
        assertEquals(1, viewModel.uiState.value.sessionKeptFiles.size)

        viewModel.undoLastOperation()

        assertEquals(0, viewModel.uiState.value.sessionMovedCount)
        assertTrue(viewModel.uiState.value.sessionKeptFiles.isEmpty())
    }

    /**
     * Backlog 2026-11-12 (done counts): a commit that kept one file (another photo is at its URI
     * now) and failed another said only the second, replacing the first; and the photo that came
     * back still counted as deleted. Committed while the folder is open: the 21st delete evicts
     * the oldest from the 20-deep stack.
     */
    @Test
    fun `a mixed commit says what it kept and what failed, and a photo that came back is not counted`() = runTest {
        coEvery { settingsRepository.addPendingDeletes(any(), any()) } coAnswers {
            pendingDeleteIdentitiesFlow.value = pendingDeleteIdentitiesFlow.value + secondArg<Map<String, FileIdentity>>()
        }
        val bundle = image("a.jpg").copy(
            companions = listOf(
                CompanionFile(uri = "content://test/folder/a.arw", fileName = "a.arw"),
                CompanionFile(uri = "content://test/folder/a.xmp", fileName = "a.xmp"),
            ),
        )
        val others = (1..21).map { image("p$it.jpg") }
        val viewModel = loadFolder(bundle, *others.toTypedArray())
        viewModel.navigateToImage(viewModel.uiState.value.images.indexOfFirst { it.fileName == "a.jpg" })
        viewModel.deleteCurrentImage()
        // Before it is committed, another photo appears at a.jpg's path, and a.xmp cannot be deleted.
        coEvery { imageRepository.documentIdentity(any(), Uri.parse("content://test/folder/a.jpg")) } returns
            FileIdentity(size = 9000, lastModified = 5)
        coEvery { imageRepository.deleteImage(any(), Uri.parse("content://test/folder/a.xmp")) } returns false

        repeat(20) { viewModel.deleteCurrentImage() }

        val state = viewModel.uiState.value
        val message = state.snackbarMessage?.en().orEmpty()
        assertTrue("the kept file is not named: $message", message.contains("Kept a.jpg"))
        assertTrue("the failure is not named: $message", message.contains("Deleted 1 of 3 files of a.jpg"))
        assertTrue("a.jpg came back", state.images.any { it.fileName == "a.jpg" })
        assertEquals("21 deletes, one came back", 20, state.sessionDeletedCount)
    }

    @Test
    fun `a failed undo of a move stays on the stack so it can be retried`() = runTest {
        val moved = "content://test/sel/a"
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", moved)
        coEvery { imageRepository.undoMoveBundle(any(), any(), any(), any(), any()) } returnsMany listOf(
            FileOperationResult.failure("content://test/sel/a", "provider hiccup"),
            FileOperationResult.success(moved, "content://test/folder/a"),
        )
        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()
        assertEquals(1, viewModel.uiState.value.undoHistory.size)

        viewModel.undoLastOperation()

        val kept = viewModel.uiState.value.undoHistory
        assertTrue("the failed undo must remain retryable", kept.singleOrNull() is UndoableOperation.ReverseMove)
        assertEquals(listOf("b"), names(viewModel))

        viewModel.undoLastOperation()

        assertEquals(listOf("a", "b"), names(viewModel))
        assertTrue(viewModel.uiState.value.undoHistory.isEmpty())
    }

    @Test
    fun `a failed or partial result after a folder switch leaves the new folder's list and messages alone`() = runTest {
        val transfer = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } coAnswers { transfer.await() }
        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()
        // The shared test flow replays its last batch to a new collector; start B clean.
        discovery.resetReplayCache()
        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))
        discovery.emit(listOf(otherImage("x"), otherImage("y")))

        transfer.complete(
            FileOperationResult.partial(
                sourceUri = "content://test/folder/a",
                destinationUri = "content://test/sel/a",
                error = "partial",
            ),
        )

        assertEquals(listOf("x", "y"), names(viewModel))
        assertNull(viewModel.uiState.value.error?.en())
        assertTrue(viewModel.uiState.value.undoHistory.isEmpty())
        // The verified copies are still the photographer's data: undoable back in folder A.
        assertEquals(1, viewModel.uiState.value.parkedUndo.historyOf(FOLDER_URI).size)
    }

    @Test
    fun `a failed move after a folder switch changes nothing in the new folder`() = runTest {
        val transfer = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } coAnswers { transfer.await() }
        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()
        // The shared test flow replays its last batch to a new collector; start B clean.
        discovery.resetReplayCache()
        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))
        discovery.emit(listOf(otherImage("x")))

        transfer.complete(FileOperationResult.failure("content://test/folder/a", "disk full"))

        assertEquals(listOf("x"), names(viewModel))
        assertNull(viewModel.uiState.value.error?.en())
        assertTrue(viewModel.uiState.value.parkedUndo.folders.isEmpty())
    }

    @Test
    fun `the rating still follows a file whose move finished after a folder switch`() = runTest {
        val transfer = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } coAnswers { transfer.await() }
        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()
        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))

        transfer.complete(FileOperationResult.success("content://test/folder/a", "content://test/sel/a"))

        coVerify(exactly = 1) { cacheRepository.moveRating("content://test/folder/a", "content://test/sel/a") }
    }

    @Test
    fun `leaving a folder keeps its finished moves, commits its pending deletes, and pins its grant`() = runTest {
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", "content://test/sel/a")
        val viewModel = loadFolder(image("a"), image("b"), image("c"))
        viewModel.moveToSelection()
        viewModel.deleteCurrentImage()
        assertEquals(2, viewModel.uiState.value.undoHistory.size)

        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))

        coVerify(exactly = 1) { imageRepository.deleteImage(any(), Uri.parse("content://test/folder/b")) }
        val parked = viewModel.uiState.value.parkedUndo.historyOf(FOLDER_URI)
        assertTrue(parked.single() is UndoableOperation.ReverseMove)
        assertTrue(viewModel.uiState.value.undoHistory.isEmpty())
        io.mockk.verify { settingsRepository.pinUndoHistoryFolders(setOf(FOLDER_URI)) }
    }

    // ── Undo availability ────────────────────────────────────────────────

    @Test
    fun `a completed move offers an undo, a copy never does`() = runTest {
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", "content://test/sel/a")
        coEvery { imageRepository.copyImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", "content://test/sel/a")

        val moved = loadFolder(image("a"), image("b"))
        moved.moveToSelection()
        assertTrue(moved.uiState.value.undoOperation is UndoableOperation.ReverseMove)

        val copied = loadFolder(image("a"), image("b"))
        copied.copyToSelection()
        // Undoing a copy could only mean deleting the file just created.
        assertNull(copied.uiState.value.undoOperation)
    }

    @Test
    fun `a move with no destination URI offers no undo`() = runTest {
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", null)

        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()

        assertNull(viewModel.uiState.value.undoOperation)
    }

    // ── Filing hint wording (AD-5) ───────────────────────────────────────

    @Test
    fun `the filing hint names the action performed, not the configured one`() = runTest {
        // Copy is configured (the fixture default) and the user presses M.
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", "content://test/sel/a")

        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()

        val hint = viewModel.uiState.value.pendingHintText
        assertNotNull(hint)
        assertTrue(hint!!.title.en(), hint.title.en().startsWith("Moved to"))
        assertTrue(hint.message.en(), hint.message.en().contains("C copies instead"))
        // And the snackbar beside it says the same verb.
        assertTrue(viewModel.uiState.value.snackbarMessage?.en()!!.startsWith("Moved "))
    }

    @Test
    fun `the filing hint names Copied when C is pressed with Move configured`() = runTest {
        filingActionFlow.value = FilingAction.MOVE
        coEvery { imageRepository.copyImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", "content://test/sel/a")

        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.copyToSelection()

        val hint = viewModel.uiState.value.pendingHintText
        assertNotNull(hint)
        assertTrue(hint!!.title.en(), hint.title.en().startsWith("Copied to"))
        assertTrue(hint.message.en(), hint.message.en().contains("M moves instead"))
    }

    // ── Maximise hint ────────────────────────────────────────────────────

    @Test
    fun `the maximise hint is raised on entering and does not outlive the maximised state`() = runTest {
        val viewModel = loadFolder(image("a"), image("b"), image("c"))

        viewModel.toggleMaximised(SelectorFrame.CURRENT)
        assertEquals(SelectorHint.MAXIMISE, viewModel.uiState.value.pendingHint)

        // Another frame is still maximised: the explanation still applies.
        viewModel.toggleMaximised(SelectorFrame.NEXT)
        assertEquals(SelectorHint.MAXIMISE, viewModel.uiState.value.pendingHint)

        // Back in three-up it would explain how to get to where the user already is.
        viewModel.toggleMaximised(SelectorFrame.NEXT)
        assertNull(viewModel.uiState.value.maximisedFrame)
        assertNull(viewModel.uiState.value.pendingHint)
    }

    @Test
    fun `Escape out of the maximised state also drops an undrawn maximise hint`() = runTest {
        val viewModel = loadFolder(image("a"), image("b"), image("c"))

        viewModel.toggleMaximised(SelectorFrame.CURRENT)
        viewModel.clearMaximised()

        assertNull(viewModel.uiState.value.pendingHint)
    }

    // ── Deferred deletion ────────────────────────────────────────────────

    @Test
    fun `a delete leaves the list at once and touches no file yet`() = runTest {
        val viewModel = loadFolder(image("a"), image("b"), image("c"))
        viewModel.deleteCurrentImage()

        val state = viewModel.uiState.value
        assertEquals(listOf("b", "c"), state.images.map { it.fileName })
        assertEquals("Deleted", state.snackbarMessage?.en())
        assertNotNull(state.pendingDeletion)
        assertTrue(state.undoOperation is UndoableOperation.RevertPendingDelete)
        coVerify(exactly = 0) { imageRepository.deleteImage(any(), any()) }
    }

    /**
     * Usability panel 2026-10-24: after one delete the counter was read as falling by two
     * ("1 / 14" to "1 / 12") while the card said "1 image deleted". The counter is
     * `images.size`, one per photo; a RAW+JPEG+XMP frame is one photo and three files, so the
     * card now counts the files and the counter falls by exactly one, in either order.
     */
    @Test
    fun `deleting a frame with companions lowers the count by one and names the files`() = runTest {
        val stacked = image("b.jpg").copy(
            companions = listOf(
                CompanionFile(uri = "content://test/folder/b.arw", fileName = "b.arw"),
                CompanionFile(uri = "content://test/folder/b.xmp", fileName = "b.xmp"),
            ),
        )
        val viewModel = loadFolder(image("a.jpg"), stacked, image("c.jpg"), image("d.jpg"))
        val before = viewModel.uiState.value.images.size
        viewModel.navigateToImage(viewModel.uiState.value.images.indexOfFirst { it.fileName == "b.jpg" })

        viewModel.deleteCurrentImage()

        val state = viewModel.uiState.value
        assertEquals(before - 1, state.images.size)
        assertEquals("Deleted 3 files", state.snackbarMessage?.en())
        assertEquals(3, state.pendingDeletion?.uris?.size)

        // A plain frame: one file, one photo, and the card does not count.
        viewModel.deleteCurrentImage()
        assertEquals(before - 2, viewModel.uiState.value.images.size)
        assertEquals("Deleted", viewModel.uiState.value.snackbarMessage?.en())
    }

    /**
     * Decision #33 (1) of 2026-11-12: the card names the photo, its companions and where they
     * went, and a screen reader hears the files spelled out. A copy says "Copied".
     */
    @Test
    fun `the filing card names the companions and the destination, on screen and spoken`() = runTest {
        val stacked = image("DSC_0003.jpg").copy(
            companions = listOf(
                CompanionFile(uri = "content://test/folder/DSC_0003.arw", fileName = "DSC_0003.arw"),
                CompanionFile(uri = "content://test/folder/DSC_0003.xmp", fileName = "DSC_0003.xmp"),
            ),
        )
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } coAnswers {
            val source = secondArg<Uri>()
            FileOperationResult.success(source.toString(), "content://test/sel/${source.lastPathSegment}")
        }
        coEvery { imageRepository.copyImage(any(), any(), any(), any()) } coAnswers {
            val source = secondArg<Uri>()
            FileOperationResult.success(source.toString(), "content://test/sel/${source.lastPathSegment}")
        }
        val viewModel = loadFolder(stacked, image("b.jpg"), image("c.jpg"))

        viewModel.moveToSelection()
        assertEquals("Moved DSC_0003 +2 · Selection", viewModel.uiState.value.snackbarMessage?.en())
        assertEquals(
            "Moved DSC_0003.jpg and 2 companion files to Selection",
            viewModel.uiState.value.snackbarSpoken?.en(),
        )

        viewModel.copyToSelection()
        assertEquals("Copied b · Selection", viewModel.uiState.value.snackbarMessage?.en())
        assertEquals("Copied b.jpg to Selection", viewModel.uiState.value.snackbarSpoken?.en())

        // Any other card carries no spoken override of its own.
        viewModel.deleteCurrentImage()
        assertEquals(null, viewModel.uiState.value.snackbarSpoken?.en())
    }

    @Test
    fun `in blurriest-first a delete lowers the count by exactly one`() = runTest {
        val viewModel = loadFolder(image("a"), image("b"), image("c"), image("d"))
        viewModel.toggleSortWorstFirst()
        val before = viewModel.uiState.value.images.size

        viewModel.deleteCurrentImage()
        assertEquals(before - 1, viewModel.uiState.value.images.size)
        viewModel.navigateNext()
        viewModel.deleteCurrentImage()
        assertEquals(before - 2, viewModel.uiState.value.images.size)
    }

    @Test
    fun `undoing a pending delete restores the frame and never deletes it`() = runTest {
        val viewModel = loadFolder(image("a"), image("b"), image("c"))
        viewModel.navigateToImage(1)
        viewModel.deleteCurrentImage()
        viewModel.undoLastOperation()

        val state = viewModel.uiState.value
        assertEquals(listOf("a", "b", "c"), state.images.map { it.fileName })
        assertNull(state.pendingDeletion)
        assertNull(state.undoOperation)
        assertNull(state.snackbarMessage?.en())
        coVerify(exactly = 0) { imageRepository.deleteImage(any(), any()) }
    }

    @Test
    fun `a second destructive action keeps both deletions in the 20-step undo stack`() = runTest {
        val viewModel = loadFolder(image("a"), image("b"), image("c"))
        viewModel.deleteCurrentImage()
        viewModel.deleteCurrentImage()

        coVerify(exactly = 0) {
            imageRepository.deleteImage(any(), any())
        }
        assertEquals(2, viewModel.uiState.value.undoHistory.size)
        assertEquals(listOf("c"), viewModel.uiState.value.images.map { it.fileName })
    }

    @Test
    fun `leaving the screen commits the deletion rather than dropping it`() = runTest {
        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.deleteCurrentImage()

        // Reaching onCleared through a folder change would also do it; this is
        // the path where viewModelScope dies, which is why the commit is on the
        // application scope.
        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))

        coVerify(exactly = 1) {
            imageRepository.deleteImage(any(), match { it.toString().endsWith("/a") })
        }
    }

    /** A shot with no JPEG: led by its `-Edit`, the RAW and the sidecars of both as companions. */
    private fun editLedShot() = image("IMG_1-Edit.tif").copy(
        companions = listOf(
            CompanionFile("content://test/folder/IMG_1.CR3", "IMG_1.CR3"),
            CompanionFile("content://test/folder/IMG_1-Edit.tif.xmp", "IMG_1-Edit.tif.xmp"),
            CompanionFile("content://test/folder/IMG_1.CR3.xmp", "IMG_1.CR3.xmp"),
        ),
    )

    @Test
    fun `deleting a frame led by an edit removes the edit and its sidecar and never the original`() = runTest {
        val viewModel = loadFolder(editLedShot(), image("IMG_2.jpg"))
        viewModel.deleteCurrentImage()

        // The shot stays, led by its RAW; nothing is on disk yet.
        assertEquals(listOf("IMG_1.CR3", "IMG_2.jpg"), viewModel.uiState.value.images.map { it.fileName })
        coVerify(exactly = 0) { imageRepository.deleteImage(any(), any()) }

        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))

        val deleted = mutableListOf<Uri>()
        coVerify { imageRepository.deleteImage(any(), capture(deleted)) }
        assertEquals(
            listOf("IMG_1-Edit.tif", "IMG_1-Edit.tif.xmp"),
            deleted.map { it.toString().substringAfterLast('/') },
        )
    }

    @Test
    fun `undoing the delete of an edit gives the whole shot back, led by the edit again`() = runTest {
        val viewModel = loadFolder(editLedShot(), image("IMG_2.jpg"))
        viewModel.deleteCurrentImage()
        viewModel.undoLastOperation()

        val restored = viewModel.uiState.value.images.first()
        assertEquals("IMG_1-Edit.tif", restored.fileName)
        assertEquals(
            listOf("IMG_1.CR3", "IMG_1-Edit.tif.xmp", "IMG_1.CR3.xmp").sorted(),
            restored.companions.map { it.fileName }.sorted(),
        )
        assertEquals(2, viewModel.uiState.value.images.size)
        coVerify(exactly = 0) { imageRepository.deleteImage(any(), any()) }
    }

    @Test
    fun `deleting the original card still takes the whole shot with its edit`() = runTest {
        val shot = image("IMG_1.jpg").copy(
            companions = listOf(
                CompanionFile("content://test/folder/IMG_1-Edit.tif", "IMG_1-Edit.tif"),
                CompanionFile("content://test/folder/IMG_1.CR3", "IMG_1.CR3"),
            ),
        )
        val viewModel = loadFolder(shot, image("IMG_2.jpg"))
        viewModel.deleteCurrentImage()
        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))

        val deleted = mutableListOf<Uri>()
        coVerify { imageRepository.deleteImage(any(), capture(deleted)) }
        assertEquals(
            listOf("IMG_1-Edit.tif", "IMG_1.CR3", "IMG_1.jpg"),
            deleted.map { it.toString().substringAfterLast('/') }.sorted(),
        )
    }

    @Test
    fun `delete is confirmed by dialog only where the file cannot be trashed`() = runTest {
        every { imageRepository.canTrash(any()) } returns false
        val saf = loadFolder(image("a"), image("b"))
        saf.requestDelete()
        assertTrue(saf.uiState.value.showDeleteConfirmation)
        assertEquals(2, saf.uiState.value.images.size)

        every { imageRepository.canTrash(any()) } returns true
        val trashing = loadFolder(image("a"), image("b"))
        trashing.requestDelete()
        assertFalse(trashing.uiState.value.showDeleteConfirmation)
        assertEquals(1, trashing.uiState.value.images.size)
    }

    // ── Snackbar ownership ───────────────────────────────────────────────

    @Test
    fun `dismissing the snackbar takes its undo with it`() = runTest {
        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.deleteCurrentImage()
        assertNotNull(viewModel.uiState.value.undoOperation)

        viewModel.dismissSnackbar()

        assertNull(viewModel.uiState.value.snackbarMessage?.en())
        assertNull(viewModel.uiState.value.undoOperation)
    }

    @Test
    fun `an error reaches the photographer through the snackbar with no undo`() = runTest {
        val viewModel = loadFolder(image("a"))
        viewModel.setError(com.photoselectortoolbox.domain.text.raw("Could not read the folder"))

        assertEquals("Could not read the folder", viewModel.uiState.value.snackbarMessage?.en())
        assertNull(viewModel.uiState.value.undoOperation)
    }

    // ── Snackbar lifetime: only a real deadline counts down ──────────────

    @Test
    fun `a move confirmation is transient, with no deadline, and still offers its undo`() = runTest {
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", "content://test/sel/a")

        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()

        val state = viewModel.uiState.value
        assertEquals(SnackbarLifetime.MOVE, state.snackbarLifetime)
                assertEquals(4_000L, state.snackbarLifetime.millis)
        assertTrue("UNDO stays on the card", state.undoOperation is UndoableOperation.ReverseMove)
    }

    @Test
    fun `a copy confirmation is transient and has no undo`() = runTest {
        coEvery { imageRepository.copyImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", "content://test/sel/a")

        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.copyToSelection()

        val state = viewModel.uiState.value
        assertEquals(SnackbarLifetime.COPY, state.snackbarLifetime)
        assertEquals(3_000L, state.snackbarLifetime.millis)
        assertNull(state.undoOperation)
    }

    @Test
    fun `a delete promises no deadline - its card offers UNDO and the undo outlives it`() = runTest {
        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.deleteCurrentImage()

        val state = viewModel.uiState.value
        assertEquals(SnackbarLifetime.DELETE, state.snackbarLifetime)
        assertTrue(state.snackbarUndoAvailable)
        assertTrue(state.snackbarMessage?.en()!!.none { it.isDigit() && it != '1' })

        viewModel.dismissSnackbar()
        viewModel.undoLastOperation()

        assertEquals(listOf("a", "b"), names(viewModel))
        coVerify(exactly = 0) { imageRepository.deleteImage(any(), any()) }
    }

    @Test
    fun `an error is transient and outlasts a confirmation`() = runTest {
        val viewModel = loadFolder(image("a"))
        viewModel.setError(com.photoselectortoolbox.domain.text.raw("Move failed: the file could not be transferred"))

        val state = viewModel.uiState.value
        assertEquals(SnackbarLifetime.ERROR, state.snackbarLifetime)
        assertTrue(state.snackbarLifetime.millis > SnackbarLifetime.MOVE.millis)
    }

    @Test
    fun `two consecutive identical moves are two messages with distinct sequence numbers`() = runTest {
        // The snackbar's timer used to be keyed on the text, and the second "Moved
        // a · Selection" is the same text: it inherited the first one's clock. The card names
        // the photo, so the two photos share a name (a second card from another folder level).
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } coAnswers {
            val source = secondArg<Uri>()
            FileOperationResult.success(source.toString(), "content://test/sel/${source.lastPathSegment}")
        }

        val twin = image("a").let { it.copy(uri = it.uri.replace("/folder/", "/folder/b/")) }
        val viewModel = loadFolder(image("a"), twin, image("c"))
        viewModel.moveToSelection()
        val first = viewModel.uiState.value
        viewModel.moveToSelection()
        val second = viewModel.uiState.value

        assertEquals(first.snackbarMessage?.en(), second.snackbarMessage?.en())
        assertTrue(
            "sequence ${first.snackbarSequence} then ${second.snackbarSequence}",
            second.snackbarSequence > first.snackbarSequence,
        )
    }

    @Test
    fun `a message replaced by a longer one for the same move is a new message`() = runTest {
        // "Moved to Selection" becomes "Moved to Selection as IMG_0001-2.jpg" once the
        // transfer reports its name; the card must get a fresh read time for it.
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", "content://test/sel/a-2")

        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()

        val state = viewModel.uiState.value
        assertTrue(state.snackbarMessage?.en()!!.contains(" as "))
        assertEquals(SnackbarLifetime.MOVE, state.snackbarLifetime)
        assertTrue("sequence ${state.snackbarSequence}", state.snackbarSequence >= 2)
        assertNotNull("the UNDO already offered stays", state.undoOperation)
    }

    @Test
    fun `info pin is off by default and a toggle is applied at once and persisted`() = runTest {
        val viewModel = loadFolder(image("a"))
        assertFalse(viewModel.uiState.value.fullscreenInfoPinned)

        viewModel.toggleFullscreenInfoPinned()
        assertTrue(viewModel.uiState.value.fullscreenInfoPinned)
        coVerify(exactly = 1) { settingsRepository.setFullscreenInfoPinned(true) }

        viewModel.toggleFullscreenInfoPinned()
        assertFalse(viewModel.uiState.value.fullscreenInfoPinned)
        coVerify(exactly = 1) { settingsRepository.setFullscreenInfoPinned(false) }
    }

    // ── Background merges must not roll back what landed while they ran ──

    @Test
    fun `a scan does not roll back the EXIF already on screen`() = runTest {
        val exif = ExifData(iso = 800, aperture = 4.0)
        coEvery { imageRepository.getExifData(any(), any()) } returns exif
        val progress = MutableSharedFlow<ScanProgress>(replay = 1)
        every { scanImagesUseCase(any(), any()) } returns progress

        val viewModel = loadFolder(image("a"))
        assertEquals(exif, viewModel.uiState.value.currentImage?.exifData)

        viewModel.startScan()
        progress.emit(
            ScanProgress(
                processed = 1,
                total = 1,
                currentFile = "a",
                scored = mapOf(
                    "content://test/folder/a" to ScanResult(
                        filePath = "content://test/folder/a",
                        sharpnessScore = 70.0,
                    )
                ),
            )
        )

        val current = viewModel.uiState.value.currentImage
        assertEquals("the scan rolled EXIF back", exif, current?.exifData)
        assertEquals(70.0, current?.scanResult?.sharpnessScore!!, 0.01)
    }

    @Test
    fun `the Scan sheet's measurements reach the scan`() = runTest {
        every { scanImagesUseCase(any(), any()) } returns MutableSharedFlow()
        val viewModel = loadFolder(image("a"))
        val noNoise = com.photoselectortoolbox.domain.scoring.ScanMeasures(noise = false)

        viewModel.startScan(noNoise)

        io.mockk.verify(exactly = 1) { scanImagesUseCase(any(), noNoise) }
    }

    @Test
    fun `nothing ticked starts no scan`() = runTest {
        every { scanImagesUseCase(any(), any()) } returns MutableSharedFlow()
        val viewModel = loadFolder(image("a"))

        viewModel.startScan(com.photoselectortoolbox.domain.scoring.ScanMeasures(false, false, false, false))

        assertFalse(viewModel.uiState.value.isScanRunning)
        io.mockk.verify(exactly = 0) { scanImagesUseCase(any(), any()) }
    }

    // ── Persisted SAF grant lifecycle ────────────────────────────────────

    @Test
    fun `startup reconciles persisted SAF grants`() = runTest {
        buildViewModel()
        coVerify(exactly = 1) { settingsRepository.reconcilePersistedGrants() }
    }

    @Test
    fun `revoked or missing folder grant sets missingGrantPrompt`() = runTest {
        coEvery { imageRepository.openFolder(any(), any()) } returns null
        val viewModel = buildViewModel()

        viewModel.selectFolder(Uri.parse(FOLDER_URI))

        val state = viewModel.uiState.value
        assertTrue(state.missingGrantPrompt)
        assertFalse(state.isLoading)
        assertNotNull(state.snackbarMessage?.en())
    }

    // ── U-04b: Bundle filing, undo to parentDocumentId, and bundle delete ─

    @Test
    fun `a move that had to add a suffix tells the user which name the file got`() = runTest {
        val item = image("IMG_0001.jpg")
        val copy = "content://test/folder/Selection/JPEG/IMG_0001-2.jpg"
        coEvery { imageRepository.moveBundle(any(), item, any(), any()) } returns
            FileOperationResult.success(item.uri, copy, listOf(copy), null)

        val viewModel = loadFolder(item, image("b.jpg"))
        viewModel.moveToSelection()

        assertEquals("Moved to Selection as IMG_0001-2.jpg", viewModel.uiState.value.snackbarMessage?.en())
    }

    @Test
    fun `a late first move does not hand its undo to the second move's card`() = runTest {
        val first = image("a")
        val second = image("b")
        val firstDone = kotlinx.coroutines.CompletableDeferred<Unit>()
        val movedA = "content://test/folder/Selection/JPEG/a.jpg"
        val movedB = "content://test/folder/Selection/JPEG/b.jpg"
        coEvery { imageRepository.moveBundle(any(), first, any(), any()) } coAnswers {
            firstDone.await()
            FileOperationResult.success(first.uri, movedA, listOf(movedA), null)
        }
        coEvery { imageRepository.moveBundle(any(), second, any(), any()) } coAnswers {
            // Never finishes in this test: the second card is on screen without its record.
            kotlinx.coroutines.CompletableDeferred<Unit>().await()
            FileOperationResult.success(second.uri, movedB, listOf(movedB), null)
        }

        val viewModel = loadFolder(first, second, image("c"))
        viewModel.moveToSelection()
        viewModel.moveToSelection()
        assertEquals("both moves are in flight", 1, viewModel.uiState.value.images.size)

        firstDone.complete(Unit)

        // The first record is on the stack, but the card on screen belongs to the second move.
        val state = viewModel.uiState.value
        assertEquals(1, state.undoHistory.size)
        assertFalse("UNDO on the second card would reverse the first move", state.snackbarUndoAvailable)
    }

    /**
     * The Done card's safe-to-format line counted only the finished transfers, so it could say
     * everything was filed while copies were still running (finding 2026-12-22).
     */
    @Test
    fun `the safe to format line says checking while a move runs and rules on it when it ends`() = runTest {
        val first = image("a")
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val movedA = "content://test.docs/tree/root/document/root%2FSelection%2Fa"
        coEvery { imageRepository.moveBundle(any(), first, any(), any()) } coAnswers {
            gate.await()
            FileOperationResult.success(first.uri, movedA, listOf(movedA), null)
        }
        val viewModel = loadFolder(first)
        viewModel.moveToSelection()

        fun lineOf(state: SelectorUiState) = state.copy(
            sourceKind = com.photoselector.core.storage.SourceKind.REMOVABLE,
            doneSelection = com.photoselectortoolbox.data.model.SelectionFolderState(
                uri = "content://test.docs/tree/root/document/root%2FSelection",
                name = "Selection",
                filesByDocumentId = mapOf("root/Selection/a" to 1L),
                onSourceVolume = false,
            ),
        ).safeToFormatLine

        assertEquals(setOf(first.uri), viewModel.uiState.value.filingsInFlight)
        assertEquals(SafeToFormatLine.Checking, lineOf(viewModel.uiState.value))

        gate.complete(Unit)

        assertTrue(viewModel.uiState.value.filingsInFlight.isEmpty())
        assertEquals(SafeToFormatLine.Safe, lineOf(viewModel.uiState.value))
    }

    @Test
    fun `a failed transfer is no longer in flight and counts as not filed`() = runTest {
        val first = image("a")
        coEvery { imageRepository.moveBundle(any(), first, any(), any()) } returns
            FileOperationResult.failure(first.uri, "no space")
        val viewModel = loadFolder(first, image("b"))

        viewModel.moveToSelection()

        assertTrue(viewModel.uiState.value.filingsInFlight.isEmpty())
        assertTrue(viewModel.uiState.value.sessionKeptFiles.isEmpty())
        assertEquals(0, viewModel.uiState.value.sessionMovedCount)
    }

    // ── B-9 / D-13: a rating follows its file ─────────────────────────────

    @Test
    fun `a rated photo keeps its rating when it is moved into the Selection and when the move is undone`() = runTest {
        val item = image("IMG_0010.jpg")
        val moved = "content://test/folder/Selection/JPEG/IMG_0010.jpg"
        val restored = "content://test/folder/IMG_0010-2.jpg"
        coEvery { imageRepository.moveBundle(any(), item, any(), any()) } returns
            FileOperationResult.success(item.uri, moved, listOf(moved), null)
        coEvery { imageRepository.undoMoveBundle(any(), listOf(moved), Uri.parse(FOLDER_URI), any(), any()) } returns
            FileOperationResult.success(moved, restored, listOf(restored), null)

        val viewModel = loadFolder(item, image("b.jpg"))
        viewModel.moveToSelection()
        coVerify { cacheRepository.moveRating(item.uri, moved) }

        viewModel.undoLastOperation()
        coVerify { cacheRepository.moveRating(moved, restored) }
        // The list item is the restored file, where the rating now lives (FD-B-11).
        val back = viewModel.uiState.value.images.single { it.uri == restored }
        assertEquals("IMG_0010-2.jpg", back.fileName)
        assertTrue(viewModel.uiState.value.images.none { it.uri == item.uri })
    }

    @Test
    fun `an undone bundle on a provider with opaque ids is listed at the new documents, companions included`() = runTest {
        val item = ImageItem(
            uri = "content://test/folder/document/msf%3A11",
            fileName = "DSC_7.JPG",
            fileSize = 1,
            lastModified = nextModified(),
            mimeType = "image/jpeg",
            companions = listOf(
                com.photoselectortoolbox.data.model.CompanionFile(uri = "content://test/folder/document/msf%3A12", fileName = "DSC_7.ARW"),
            ),
        )
        val moved = listOf("content://test/folder/document/msf%3A21", "content://test/folder/document/msf%3A22")
        val restored = listOf("content://test/folder/document/msf%3A31", "content://test/folder/document/msf%3A32")
        coEvery { imageRepository.moveBundle(any(), item, any(), any()) } returns
            FileOperationResult.success(item.uri, moved.first(), moved, null)
        coEvery { imageRepository.undoMoveBundle(any(), moved, Uri.parse(FOLDER_URI), any(), any()) } returns
            FileOperationResult.success(moved.first(), restored.first(), restored, null)

        val viewModel = loadFolder(item, image("b.jpg"))
        viewModel.moveToSelection()
        viewModel.undoLastOperation()

        val back = viewModel.uiState.value.images.single { it.fileName == "DSC_7.JPG" }
        assertEquals(restored.first(), back.uri)
        assertEquals(listOf(restored[1]), back.companions.map { it.uri })
        // An opaque id says nothing about the name: the names stay.
        assertEquals("DSC_7.JPG", back.fileName)
        assertEquals(listOf("DSC_7.ARW"), back.companions.map { it.fileName })
    }

    @Test
    fun `a partial undo shows the restored frame, says the Selection copy stayed, and pushes no retry`() = runTest {
        val item = image("IMG_0020.jpg")
        val moved = "content://test/folder/Selection/JPEG/IMG_0020.jpg"
        val restored = "content://test/folder/IMG_0020.jpg"
        coEvery { imageRepository.moveBundle(any(), item, any(), any()) } returns
            FileOperationResult.success(item.uri, moved, listOf(moved), null)
        coEvery { imageRepository.undoMoveBundle(any(), listOf(moved), Uri.parse(FOLDER_URI), any(), any()) } returns
            FileOperationResult.partial(
                sourceUri = moved,
                destinationUri = restored,
                copiesOfSurvivingOriginals = mapOf(restored to moved),
            )

        val viewModel = loadFolder(item, image("b.jpg"))
        viewModel.moveToSelection()
        viewModel.undoLastOperation()

        val state = viewModel.uiState.value
        assertTrue(state.images.any { it.uri == restored })
        assertTrue("no retry that would make a -2 duplicate", state.undoHistory.isEmpty())
        assertEquals("Restored IMG_0020.jpg — the copy in Selection could not be removed", state.snackbarMessage?.en())
        // The file in Selection still exists, so both keep the rating.
        coVerify(exactly = 1) { cacheRepository.copyRating(moved, restored) }
        coVerify(exactly = 0) { cacheRepository.moveRating(moved, restored) }
    }

    @Test
    fun `a failed undo that finishes after a folder switch is parked in its own folder and leaves the new one alone`() = runTest {
        val moved = "content://test/sel/a"
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns
            FileOperationResult.success("content://test/folder/a", moved)
        val undo = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.undoMoveBundle(any(), any(), any(), any(), any()) } coAnswers { undo.await() }
        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.moveToSelection()
        viewModel.undoLastOperation()
        discovery.resetReplayCache()
        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))
        discovery.emit(listOf(otherImage("x"), otherImage("y")))

        undo.complete(FileOperationResult.failure(moved, "provider hiccup"))

        assertEquals(listOf("x", "y"), names(viewModel))
        assertNull(viewModel.uiState.value.error?.en())
        assertTrue(viewModel.uiState.value.undoHistory.isEmpty())
        assertTrue(viewModel.uiState.value.parkedUndo.historyOf(FOLDER_URI).single() is UndoableOperation.ReverseMove)
    }

    @Test
    fun `a copy gets the rating of its original`() = runTest {
        val item = image("IMG_0011.jpg")
        val copy = "content://test/folder/Selection/JPEG/IMG_0011.jpg"
        coEvery { imageRepository.copyBundle(any(), item, any(), any()) } returns
            FileOperationResult.success(item.uri, copy, listOf(copy), null)

        val viewModel = loadFolder(item, image("b.jpg"))
        viewModel.copyToSelection()

        coVerify { cacheRepository.copyRating(item.uri, copy) }
        coVerify(exactly = 0) { cacheRepository.moveRating(any(), any()) }
    }

    @Test
    fun `a move that kept its name keeps the plain message`() = runTest {
        val item = image("IMG_0002.jpg")
        val copy = "content://test/folder/Selection/JPEG/IMG_0002.jpg"
        coEvery { imageRepository.moveBundle(any(), item, any(), any()) } returns
            FileOperationResult.success(item.uri, copy, listOf(copy), null)

        val viewModel = loadFolder(item, image("b.jpg"))
        viewModel.moveToSelection()

        assertEquals("Moved IMG_0002 · Selection", viewModel.uiState.value.snackbarMessage?.en())
    }

    @Test
    fun `an undo that restored under a suffix says so`() = runTest {
        val item = image("IMG_0003.jpg")
        val copy = "content://test/folder/Selection/JPEG/IMG_0003.jpg"
        val restored = "content://test/folder/IMG_0003-2.jpg"
        coEvery { imageRepository.moveBundle(any(), item, any(), any()) } returns
            FileOperationResult.success(item.uri, copy, listOf(copy), null)
        coEvery { imageRepository.undoMoveBundle(any(), listOf(copy), Uri.parse(FOLDER_URI), any(), any()) } returns
            FileOperationResult.success(copy, restored, listOf(restored), null)

        val viewModel = loadFolder(item, image("b.jpg"))
        viewModel.moveToSelection()
        viewModel.undoLastOperation()

        assertEquals(
            "Restored as IMG_0003-2.jpg (original name was in use)",
            viewModel.uiState.value.snackbarMessage?.en(),
        )
    }

    @Test
    fun `an undo that fell back to the opened folder tells the user`() = runTest {
        val item = image("a")
        val copy = "content://test/folder/Selection/JPEG/a.jpg"
        coEvery { imageRepository.moveBundle(any(), item, any(), any()) } returns
            FileOperationResult.success(item.uri, copy, listOf(copy), "msf:gone")
        coEvery { imageRepository.undoMoveBundle(any(), listOf(copy), Uri.parse(FOLDER_URI), "msf:gone") } returns
            FileOperationResult.success(copy, item.uri, listOf(item.uri), "msf:gone").copy(
                notice = "Restored to the opened folder — the original folder no longer exists",
            )

        val viewModel = loadFolder(item, image("b"))
        viewModel.moveToSelection()
        viewModel.undoLastOperation()

        assertEquals(
            "Restored to the opened folder — the original folder no longer exists",
            viewModel.uiState.value.snackbarMessage?.en(),
        )
    }

    @Test
    fun `a partial move keeps the photo, reports it and stays undoable so undo deletes only the surviving-original copies`() = runTest {
        val item = image("a")
        val copy = "content://test/folder/Selection/JPEG/a.jpg"
        val copies = mapOf(copy to item.uri)
        coEvery { imageRepository.moveBundle(any(), item, any(), any()) } returns
            FileOperationResult.partial(
                sourceUri = item.uri,
                destinationUri = copy,
                error = "Copied to Selection — original could not be removed",
                copiesOfSurvivingOriginals = copies,
            )
        coEvery {
            imageRepository.undoMoveBundle(any(), listOf(copy), Uri.parse(FOLDER_URI), any(), copies)
        } returns FileOperationResult.success(copy, null, emptyList())

        val viewModel = loadFolder(item, image("b"))
        viewModel.moveToSelection()

        val state = viewModel.uiState.value
        assertTrue(state.images.any { it.uri == item.uri })
        assertEquals("Copied to Selection — original could not be removed", state.snackbarMessage?.en())
        val undoOp = state.undoHistory.single() as UndoableOperation.ReverseMove
        assertEquals(copies, undoOp.copiesOfSurvivingOriginals)
        assertTrue(undoOp.slots.isEmpty())

        viewModel.undoLastOperation()

        coVerify(exactly = 1) {
            imageRepository.undoMoveBundle(any(), listOf(copy), Uri.parse(FOLDER_URI), any(), copies)
        }
        assertTrue(viewModel.uiState.value.undoHistory.isEmpty())
        assertTrue(viewModel.uiState.value.images.any { it.uri == item.uri })
    }

    // ── D-13: a verified copy of a partial move carries the rating ────────

    @Test
    fun `a partial move gives the verified copy the rating and leaves the original's alone`() = runTest {
        val item = image("IMG_0020.jpg")
        val copy = "content://test/folder/Selection/JPEG/IMG_0020.jpg"
        coEvery { imageRepository.moveBundle(any(), item, any(), any()) } returns
            FileOperationResult.partial(item.uri, copy, copiesOfSurvivingOriginals = mapOf(copy to item.uri))

        val viewModel = loadFolder(item, image("b"))
        viewModel.moveToSelection()

        coVerify(exactly = 1) { cacheRepository.copyRating(item.uri, copy) }
        coVerify(exactly = 0) { cacheRepository.moveRating(any(), any()) }
        coVerify(exactly = 0) { cacheRepository.deleteRating(any()) }
    }

    @Test
    fun `a partial bundle move whose primary did move re-keys the rating instead of copying it`() = runTest {
        val item = image("IMG_0021.jpg")
        val primary = "content://test/folder/Selection/JPEG/IMG_0021.jpg"
        val member = "content://test/folder/Selection/RAW/IMG_0021.cr3"
        coEvery { imageRepository.moveBundle(any(), item, any(), any()) } returns
            FileOperationResult.partial(
                sourceUri = item.uri,
                destinationUri = primary,
                destinationUris = listOf(primary, member),
                copiesOfSurvivingOriginals = mapOf(member to "content://test/folder/IMG_0021.cr3"),
            )

        loadFolder(item, image("b")).moveToSelection()

        coVerify(exactly = 1) { cacheRepository.moveRating(item.uri, primary) }
        coVerify(exactly = 0) { cacheRepository.copyRating(any(), any()) }
    }

    @Test
    fun `a partial move that finishes after a folder switch still carries the rating`() = runTest {
        val item = image("a")
        val copy = "content://test/sel/a"
        val transfer = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } coAnswers { transfer.await() }
        val viewModel = loadFolder(item, image("b"))
        viewModel.moveToSelection()
        discovery.resetReplayCache()
        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))
        discovery.emit(listOf(otherImage("x")))

        transfer.complete(FileOperationResult.partial(item.uri, copy))

        coVerify(exactly = 1) { cacheRepository.copyRating(item.uri, copy) }
        assertEquals(listOf("x"), names(viewModel))
    }

    @Test
    fun `undoing a partial move drops the deleted copy's rating row and never re-keys onto the original`() = runTest {
        val item = image("IMG_0022.jpg")
        val copy = "content://test/folder/Selection/JPEG/IMG_0022.jpg"
        val copies = mapOf(copy to item.uri)
        coEvery { imageRepository.moveBundle(any(), item, any(), any()) } returns
            FileOperationResult.partial(item.uri, copy, copiesOfSurvivingOriginals = copies)
        coEvery {
            imageRepository.undoMoveBundle(any(), listOf(copy), Uri.parse(FOLDER_URI), any(), copies)
        } returns FileOperationResult.success(copy, null, emptyList()).copy(deletedCopies = listOf(copy))

        val viewModel = loadFolder(item, image("b"))
        viewModel.moveToSelection()
        viewModel.undoLastOperation()

        coVerify(exactly = 1) { cacheRepository.deleteRating(copy) }
        coVerify(exactly = 0) { cacheRepository.moveRating(copy, any()) }
        coVerify(exactly = 0) { cacheRepository.deleteRating(item.uri) }
    }

    @Test
    fun `undoing a mixed partial move deletes the copy's row and still re-keys the restored primary`() = runTest {
        val item = image("IMG_0023.jpg")
        val primary = "content://test/folder/Selection/JPEG/IMG_0023.jpg"
        val member = "content://test/folder/Selection/RAW/IMG_0023.cr3"
        val restored = "content://test/folder/IMG_0023-2.jpg"
        val copies = mapOf(member to "content://test/folder/IMG_0023.cr3")
        coEvery { imageRepository.moveBundle(any(), item, any(), any()) } returns
            FileOperationResult.partial(item.uri, primary, destinationUris = listOf(primary, member), copiesOfSurvivingOriginals = copies)
        coEvery {
            imageRepository.undoMoveBundle(any(), listOf(primary, member), Uri.parse(FOLDER_URI), any(), copies)
        } returns FileOperationResult.success(primary, restored, listOf(restored)).copy(deletedCopies = listOf(member))

        val viewModel = loadFolder(item, image("b"))
        viewModel.moveToSelection()
        viewModel.undoLastOperation()

        coVerify(exactly = 1) { cacheRepository.deleteRating(member) }
        coVerify(exactly = 1) { cacheRepository.moveRating(primary, restored) }
    }

    @Test
    fun `moving a bundle records all destinationUris and parentDocumentId and undoLastOperation passes them to undoMoveBundle`() = runTest {
        val bundleItem = ImageItem(
            uri = "content://test/folder/sub/day1/IMG_0001.JPG",
            fileName = "IMG_0001.JPG",
            fileSize = 100L,
            lastModified = nextModified(),
            mimeType = "image/jpeg",
            companions = listOf(
                com.photoselectortoolbox.data.model.CompanionFile(
                    uri = "content://test/folder/sub/day1/IMG_0001.CR3",
                    fileName = "IMG_0001.CR3",
                ),
                com.photoselectortoolbox.data.model.CompanionFile(
                    uri = "content://test/folder/sub/day1/IMG_0001.CR3.xmp",
                    fileName = "IMG_0001.CR3.xmp",
                ),
            ),
            parentDocumentId = "sub/day1",
        )
        val destUris = listOf(
            "content://test/folder/Selection/JPEG/IMG_0001.JPG",
            "content://test/folder/Selection/RAW/IMG_0001.CR3",
            "content://test/folder/Selection/RAW/IMG_0001.CR3.xmp",
        )
        coEvery { imageRepository.moveBundle(any(), bundleItem, any(), any()) } returns
            FileOperationResult.success(
                sourceUri = bundleItem.uri,
                destinationUri = destUris.first(),
                destinationUris = destUris,
                parentDocumentId = "sub/day1",
            )
        coEvery { imageRepository.undoMoveBundle(any(), destUris, Uri.parse(FOLDER_URI), "sub/day1") } returns
            FileOperationResult.success(destUris.first(), bundleItem.uri, listOf(bundleItem.uri), "sub/day1")

        val viewModel = loadFolder(bundleItem, image("b"))
        viewModel.moveToSelection()

        val undoOp = viewModel.uiState.value.undoOperation as? UndoableOperation.ReverseMove
        assertNotNull(undoOp)
        assertEquals(destUris, undoOp?.destinationUris)
        assertEquals("sub/day1", undoOp?.parentDocumentId)

        viewModel.undoLastOperation()

        assertEquals(listOf("IMG_0001.JPG", "b"), viewModel.uiState.value.images.map { it.fileName })
        coVerify(exactly = 1) {
            imageRepository.undoMoveBundle(any(), destUris, Uri.parse(FOLDER_URI), "sub/day1")
        }
    }

    @Test
    fun `committing a pending deletion deletes both primary and companion URIs`() = runTest {
        val bundleItem = ImageItem(
            uri = "content://test/folder/IMG_0002.JPG",
            fileName = "IMG_0002.JPG",
            fileSize = 100L,
            lastModified = nextModified(),
            mimeType = "image/jpeg",
            companions = listOf(
                com.photoselectortoolbox.data.model.CompanionFile(
                    uri = "content://test/folder/IMG_0002.CR3",
                    fileName = "IMG_0002.CR3",
                ),
                com.photoselectortoolbox.data.model.CompanionFile(
                    uri = "content://test/folder/IMG_0002.CR3.xmp",
                    fileName = "IMG_0002.CR3.xmp",
                ),
            ),
        )

        val viewModel = loadFolder(bundleItem, image("b"))
        viewModel.deleteCurrentImage()
        // Trigger commit via folder switch.
        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))

        coVerify(exactly = 1) {
            imageRepository.deleteImage(any(), Uri.parse("content://test/folder/IMG_0002.JPG"))
        }
        coVerify(exactly = 1) {
            imageRepository.deleteImage(any(), Uri.parse("content://test/folder/IMG_0002.CR3"))
        }
        coVerify(exactly = 1) {
            imageRepository.deleteImage(any(), Uri.parse("content://test/folder/IMG_0002.CR3.xmp"))
        }
    }

    // ── U-05: 20-step undo stack, one-time per-folder confirmation, journal & Ctrl+Z ─

    @Test
    fun `confirming delete once per folder skips dialog for subsequent deletes and resets on new folder`() = runTest {
        every { imageRepository.canTrash(any()) } returns false
        val viewModel = loadFolder(image("a"), image("b"), image("c"))

        // First delete in FOLDER_URI shows confirmation dialog.
        viewModel.requestDelete()
        assertTrue(viewModel.uiState.value.showDeleteConfirmation)
        assertEquals(3, viewModel.uiState.value.images.size)

        // User confirms the dialog.
        viewModel.deleteCurrentImage()
        assertFalse(viewModel.uiState.value.showDeleteConfirmation)
        assertEquals(listOf("b", "c"), viewModel.uiState.value.images.map { it.fileName })

        // Second delete in the same folder executes immediately without showing the dialog.
        viewModel.requestDelete()
        assertFalse(viewModel.uiState.value.showDeleteConfirmation)
        assertEquals(listOf("c"), viewModel.uiState.value.images.map { it.fileName })

        // Switching to another folder resets the confirmation gate for that new folder.
        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))
        discovery.emit(listOf(image("d"), image("e")))
        viewModel.requestDelete()
        assertTrue(viewModel.uiState.value.showDeleteConfirmation)
    }

    @Test
    fun `three consecutive moves and deletes undo in LIFO order to their original slot indices`() = runTest {
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } coAnswers {
            val src = secondArg<Uri>().toString()
            val name = src.substringAfterLast('/')
            FileOperationResult.success(src, "content://test/sel/$name", listOf("content://test/sel/$name"))
        }
        coEvery { imageRepository.undoMove(any(), any(), any()) } coAnswers {
            val dest = secondArg<Uri>().toString()
            val name = dest.substringAfterLast('/')
            FileOperationResult.success(dest, "content://test/folder/$name", listOf("content://test/folder/$name"))
        }

        val viewModel = loadFolder(image("a"), image("b"), image("c"), image("d"))
        // 1. Delete "a" (slot 0) -> remaining: b, c, d
        viewModel.deleteCurrentImage()
        // 2. Move "b" (now at slot 0) -> remaining: c, d
        viewModel.moveToSelection()
        // 3. Delete "c" (now at slot 0) -> remaining: d
        viewModel.deleteCurrentImage()

        assertEquals(listOf("d"), viewModel.uiState.value.images.map { it.fileName })
        assertEquals(3, viewModel.uiState.value.undoHistory.size)

        // Undo 3 (Delete "c") -> c, d
        viewModel.undoLastOperation()
        assertEquals(listOf("c", "d"), viewModel.uiState.value.images.map { it.fileName })

        // Undo 2 (Move "b") -> b, c, d
        viewModel.undoLastOperation()
        assertEquals(listOf("b", "c", "d"), viewModel.uiState.value.images.map { it.fileName })

        // Undo 1 (Delete "a") -> a, b, c, d
        viewModel.undoLastOperation()
        assertEquals(listOf("a", "b", "c", "d"), viewModel.uiState.value.images.map { it.fileName })
        assertTrue(viewModel.uiState.value.undoHistory.isEmpty())
    }

    @Test
    fun `pushing a 21st undoable action evicts the oldest entry and commits its pending deletion to disk`() = runTest {
        val items = (1..22).map { i -> image("img_$i.jpg") }
        val viewModel = loadFolder(*items.toTypedArray())

        repeat(20) {
            viewModel.deleteCurrentImage()
        }
        assertEquals(20, viewModel.uiState.value.undoHistory.size)
        coVerify(exactly = 0) { imageRepository.deleteImage(any(), any()) }

        // 21st delete evicts img_1.jpg and commits it to disk.
        viewModel.deleteCurrentImage()
        assertEquals(20, viewModel.uiState.value.undoHistory.size)
        coVerify(exactly = 1) {
            imageRepository.deleteImage(any(), Uri.parse("content://test/folder/img_1.jpg"))
        }
    }

    @Test
    fun `failed pending delete commit restores the photo to images and reports its name in error`() = runTest {
        coEvery {
            imageRepository.deleteImage(any(), Uri.parse("content://test/folder/img_1.jpg"))
        } returns false

        val items = (1..22).map { i -> image("img_$i.jpg") }
        val viewModel = loadFolder(*items.toTypedArray())

        // Push 21 deletes so img_1.jpg is evicted and committed while still in the same folder.
        repeat(21) {
            viewModel.deleteCurrentImage()
        }

        val state = viewModel.uiState.value
        assertTrue(state.images.any { it.fileName == "img_1.jpg" })
        assertEquals("Could not delete img_1.jpg", state.error?.en())
        assertEquals("Could not delete img_1.jpg", state.snackbarMessage?.en())
    }

    @Test
    fun `a committed delete drops the cached data of every deleted file and nothing else`() = runTest {
        val viewModel = loadFolder(image("a.jpg"), image("b.jpg"))
        viewModel.deleteCurrentImage()

        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))

        coVerify(exactly = 1) { cacheRepository.forgetDeletedFile("content://test/folder/a.jpg") }
        coVerify(exactly = 0) { cacheRepository.forgetDeletedFile("content://test/folder/b.jpg") }
    }

    @Test
    fun `a bundle delete that removed some files restores what is left and says how many went`() = runTest {
        val bundle = ImageItem(
            uri = "content://test/folder/DSC_1.JPG",
            fileName = "DSC_1.JPG",
            fileSize = 1,
            lastModified = nextModified(),
            mimeType = "image/jpeg",
            companions = listOf(
                com.photoselectortoolbox.data.model.CompanionFile(uri = "content://test/folder/DSC_1.ARW", fileName = "DSC_1.ARW"),
            ),
        )
        coEvery { imageRepository.deleteImage(any(), Uri.parse("content://test/folder/DSC_1.JPG")) } returns true
        coEvery { imageRepository.deleteImage(any(), Uri.parse("content://test/folder/DSC_1.ARW")) } returns false
        val items = listOf(bundle) + (2..21).map { image("img_$it.jpg") }
        val viewModel = loadFolder(*items.toTypedArray())

        // 21 deletes: the bundle is evicted and committed while its folder is still open.
        repeat(21) { viewModel.deleteCurrentImage() }

        val state = viewModel.uiState.value
        val back = state.images.single { it.fileName == "DSC_1.ARW" }
        assertEquals("content://test/folder/DSC_1.ARW", back.uri)
        assertTrue(back.companions.isEmpty())
        assertTrue(state.images.none { it.uri == "content://test/folder/DSC_1.JPG" })
        assertEquals("Deleted 1 of 2 files of DSC_1.JPG", state.snackbarMessage?.en())
        coVerify(exactly = 1) { cacheRepository.forgetDeletedFile("content://test/folder/DSC_1.JPG") }
        coVerify(exactly = 0) { cacheRepository.forgetDeletedFile("content://test/folder/DSC_1.ARW") }
    }

    @Test
    fun `a commit that overtakes a slow journal add still leaves the journal empty`() = runTest {
        val journal = mutableSetOf<String>()
        val addGate = CompletableDeferred<Unit>()
        coEvery { settingsRepository.addPendingDeletes(any(), any()) } coAnswers {
            addGate.await()
            journal += firstArg<Collection<String>>()
        }
        coEvery { settingsRepository.removePendingDeletes(any()) } coAnswers {
            journal -= firstArg<Collection<String>>().toSet()
        }
        val viewModel = loadFolder(image("a.jpg"), image("b.jpg"))

        viewModel.deleteCurrentImage()
        // Leave at once: the commit deletes the file while the journal add is still in flight.
        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))
        addGate.complete(Unit)

        assertTrue("journal must not keep a deleted file: $journal", journal.isEmpty())
    }

    @Test
    fun `non-empty pendingDeleteJournal on startup exposes prompt and confirm or keep clears journal`() = runTest {
        val orphanUri = "content://test/folder/orphan.jpg"
        pendingDeleteJournalFlow.value = setOf(orphanUri)
        pendingDeleteIdentitiesFlow.value = mapOf(orphanUri to unchanged)

        // Case 1: Confirming deletes the journaled URI and clears the journal.
        val vmConfirm = buildViewModel()
        val prompt1 = vmConfirm.uiState.value.uncompletedDeletionsPrompt
        assertNotNull(prompt1)
        assertEquals(listOf(orphanUri), prompt1?.uris)

        vmConfirm.confirmUncompletedDeletions()
        assertNull(vmConfirm.uiState.value.uncompletedDeletionsPrompt)
        coVerify(exactly = 1) { imageRepository.deleteImage(any(), Uri.parse(orphanUri)) }
        // Only the recovered entries leave the journal; it is never wiped wholesale (D-9).
        coVerify(exactly = 1) { settingsRepository.removePendingDeletes(listOf(orphanUri)) }
        coVerify(exactly = 0) { settingsRepository.setPendingDeleteJournal(any()) }

        // Case 2: Keeping drops the recovered entries without calling deleteImage.
        val keepUri = "content://test/folder/keep.jpg"
        pendingDeleteJournalFlow.value = setOf(keepUri)
        val vmKeep = buildViewModel()
        assertNotNull(vmKeep.uiState.value.uncompletedDeletionsPrompt)

        vmKeep.keepUncompletedDeletions()
        assertNull(vmKeep.uiState.value.uncompletedDeletionsPrompt)
        coVerify(exactly = 0) { imageRepository.deleteImage(any(), Uri.parse(keepUri)) }
        coVerify(exactly = 1) { settingsRepository.removePendingDeletes(listOf(keepUri)) }
        coVerify(exactly = 0) { settingsRepository.setPendingDeleteJournal(any()) }
    }

    @Test
    fun `a failed recovery delete is reported to the user and the other entries are still processed`() = runTest {
        val bad = "content://test/folder/bad.jpg"
        val good = "content://test/folder/good.jpg"
        pendingDeleteJournalFlow.value = setOf(bad, good)
        pendingDeleteIdentitiesFlow.value = mapOf(bad to unchanged, good to unchanged)
        coEvery { imageRepository.deleteImage(any(), Uri.parse(bad)) } returns false

        val viewModel = buildViewModel()
        viewModel.confirmUncompletedDeletions()

        coVerify(exactly = 1) { imageRepository.deleteImage(any(), Uri.parse(good)) }
        val state = viewModel.uiState.value
        assertTrue(state.snackbarMessage?.en()?.contains("1 of 2") == true)
        assertTrue(state.snackbarMessage?.en()?.contains("bad.jpg") == true)
    }

    @Test
    fun `a throwing recovery delete is reported to the user`() = runTest {
        val bad = "content://test/folder/bad.jpg"
        pendingDeleteJournalFlow.value = setOf(bad)
        pendingDeleteIdentitiesFlow.value = mapOf(bad to unchanged)
        coEvery { imageRepository.deleteImage(any(), Uri.parse(bad)) } throws SecurityException("read-only card")

        val viewModel = buildViewModel()
        viewModel.confirmUncompletedDeletions()

        val message = viewModel.uiState.value.snackbarMessage?.en()
        assertTrue(message?.contains("bad.jpg") == true)
        // The exception's own text goes to the log, not to the photographer (FD-UX-4).
        assertTrue(message?.contains("read-only card") == false)
    }

    @Test
    fun `a delete is journalled with the identity the provider reports for each of its files`() = runTest {
        val recorded = mutableMapOf<String, FileIdentity>()
        coEvery { settingsRepository.addPendingDeletes(any(), any()) } coAnswers {
            recorded += secondArg<Map<String, FileIdentity>>()
        }
        coEvery { imageRepository.documentIdentity(any(), Uri.parse("content://test/folder/a.jpg")) } returns
            FileIdentity(size = 4096, lastModified = 77)
        val viewModel = loadFolder(image("a.jpg"), image("b.jpg"))

        viewModel.deleteCurrentImage()

        coVerify(exactly = 1) { settingsRepository.addPendingDeletes(listOf("content://test/folder/a.jpg"), any()) }
        assertEquals(mapOf("content://test/folder/a.jpg" to FileIdentity(4096, 77)), recorded)
    }

    @Test
    fun `an in-session commit keeps another photo that is now at a deleted URI`() = runTest {
        coEvery { settingsRepository.addPendingDeletes(any(), any()) } coAnswers {
            pendingDeleteIdentitiesFlow.value = pendingDeleteIdentitiesFlow.value + secondArg<Map<String, FileIdentity>>()
        }
        val viewModel = loadFolder(image("a.jpg"), image("b.jpg"))
        viewModel.deleteCurrentImage()
        // Before the folder is left, a refilled card puts another photo at the same path.
        coEvery { imageRepository.documentIdentity(any(), Uri.parse("content://test/folder/a.jpg")) } returns
            FileIdentity(size = 9000, lastModified = 5)

        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))

        coVerify(exactly = 0) { imageRepository.deleteImage(any(), Uri.parse("content://test/folder/a.jpg")) }
        coVerify(exactly = 0) { cacheRepository.forgetDeletedFile("content://test/folder/a.jpg") }
        coVerify(exactly = 1) { settingsRepository.removePendingDeletes(listOf("content://test/folder/a.jpg")) }
    }

    @Test
    fun `an in-session commit still deletes a file whose identity is unchanged`() = runTest {
        coEvery { settingsRepository.addPendingDeletes(any(), any()) } coAnswers {
            pendingDeleteIdentitiesFlow.value = pendingDeleteIdentitiesFlow.value + secondArg<Map<String, FileIdentity>>()
        }
        val viewModel = loadFolder(image("a.jpg"), image("b.jpg"))
        viewModel.deleteCurrentImage()

        viewModel.selectFolder(Uri.parse(OTHER_FOLDER_URI))

        coVerify(exactly = 1) { imageRepository.deleteImage(any(), Uri.parse("content://test/folder/a.jpg")) }
    }

    @Test
    fun `Delete now keeps a recovered file that is no longer the one that was deleted`() = runTest {
        val changed = "content://test/folder/IMG_0001.JPG"
        val same = "content://test/folder/IMG_0002.JPG"
        pendingDeleteJournalFlow.value = setOf(changed, same)
        pendingDeleteIdentitiesFlow.value = mapOf(changed to unchanged, same to unchanged)
        // The camera restarted its numbering: another photo now has the first one's path.
        coEvery { imageRepository.documentIdentity(any(), Uri.parse(changed)) } returns FileIdentity(9000, 5)

        val viewModel = buildViewModel()
        viewModel.confirmUncompletedDeletions()

        coVerify(exactly = 0) { imageRepository.deleteImage(any(), Uri.parse(changed)) }
        coVerify(exactly = 1) { imageRepository.deleteImage(any(), Uri.parse(same)) }
        coVerify(exactly = 0) { cacheRepository.forgetDeletedFile(changed) }
        coVerify(exactly = 1) { cacheRepository.forgetDeletedFile(same) }
        coVerify(exactly = 1) { settingsRepository.removePendingDeletes(listOf(changed, same)) }
        val message = viewModel.uiState.value.snackbarMessage?.en().orEmpty()
        assertTrue(message, message.startsWith("Kept IMG_0001.JPG"))
    }

    @Test
    fun `Delete now deletes nothing for a journal entry recorded without an identity`() = runTest {
        val legacy = "content://test/folder/IMG_0003.JPG"
        pendingDeleteJournalFlow.value = setOf(legacy)
        pendingDeleteIdentitiesFlow.value = emptyMap()

        val viewModel = buildViewModel()
        viewModel.confirmUncompletedDeletions()

        coVerify(exactly = 0) { imageRepository.deleteImage(any(), any()) }
        coVerify(exactly = 1) { settingsRepository.removePendingDeletes(listOf(legacy)) }
        assertTrue(viewModel.uiState.value.snackbarMessage?.en().orEmpty().startsWith("Kept IMG_0003.JPG"))
    }

    @Test
    fun `Ctrl+Z key event invokes undoLastOperation even after snackbar is dismissed`() = runTest {
        val viewModel = loadFolder(image("a"), image("b"))
        viewModel.deleteCurrentImage()
        assertEquals(listOf("b"), viewModel.uiState.value.images.map { it.fileName })

        // Dismiss the snackbar — snackbar undo is now null, but undoHistory still holds the operation.
        viewModel.dismissSnackbar()
        assertNull(viewModel.uiState.value.undoOperation)
        assertEquals(1, viewModel.uiState.value.undoHistory.size)

        val handled = handleSelectorKey(
            key = Key.Z,
            sheetOpen = false,
            contextMenuOpen = false,
            fullscreenOpen = false,
            maximised = false,
            actions = SelectorActions(
                onMove = {},
                onCopy = {},
                onDelete = {},
                onFullscreen = {},
                onToggleDetails = {},
                onToggleFilmstrip = {},
                onToggleOverlayValues = {},
                onShowShortcuts = {},
            ),
            onPrevious = {},
            onNext = {},
            onMaximise = {},
            onShowShortcuts = {},
            onCloseOverlays = {},
            ctrlOrMetaPressed = true,
            onUndo = viewModel::undoLastOperation,
        )

        assertTrue(handled)
        assertEquals(listOf("a", "b"), viewModel.uiState.value.images.map { it.fileName })
        assertTrue(viewModel.uiState.value.undoHistory.isEmpty())
    }
}
