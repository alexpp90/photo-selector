package com.phototok.viewmodel

import android.net.Uri
import com.photoselector.core.Requirement
import com.phototok.R
import com.phototok.data.model.ImageItem
import com.phototok.data.source.FileOperationResult
import com.phototok.data.model.PhoneSettings
import com.phototok.data.model.SourceSettings
import com.phototok.data.repository.ImageRepository
import com.phototok.data.repository.SettingsRepository
import com.phototok.domain.CollectionAction
import com.phototok.domain.FeedOrderMode
import com.phototok.domain.FirstRunHint
import com.phototok.domain.FolderScanInfo
import com.phototok.domain.OptimisticFeed
import com.phototok.domain.PhoneFeedOrdering
import com.phototok.domain.PhotoFolders
import com.phototok.domain.SwipeAction
import com.phototok.domain.SwipeRightVerb
import com.photoselector.core.storage.SourceKind
import com.phototok.domain.UiText
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.verify
import io.mockk.just
import io.mockk.mockk
import io.mockk.clearMocks
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.slot
import io.mockk.Runs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import com.photoselector.core.storage.ExternalVolume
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneModeViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    private val phoneSettingsFlow = MutableStateFlow(PhoneSettings())
    private val collectionUriFlow = MutableStateFlow<String?>(null)
    private val leftSwipeUriFlow = MutableStateFlow<String?>(null)
    private val lastFolderUriFlow = MutableStateFlow<String?>(null)
    private val sortingEnabledFlow = MutableStateFlow(true)
    // A recent timestamp so the gesture tutorial stays hidden during tests.
    private val gestureTutorialTsFlow = MutableStateFlow(System.currentTimeMillis())
    private val lastAppUsedTsFlow = MutableStateFlow(System.currentTimeMillis())

    private val settingsRepository: SettingsRepository = mockk(relaxed = true) {
        every { phoneSettings } returns phoneSettingsFlow
        every { phoneCollectionUri } returns collectionUriFlow
        every { phoneLeftSwipeUri } returns leftSwipeUriFlow
        every { lastFolderUri } returns lastFolderUriFlow
        every { sortingEnabled } returns sortingEnabledFlow
        every { phoneGestureTutorialTs } returns gestureTutorialTsFlow
        every { lastAppUsedTs } returns lastAppUsedTsFlow
        coEvery { getFolderScanInfo(any()) } returns FolderScanInfo(0L, 0)
    }

    private val imageRepository: ImageRepository = mockk(relaxed = true) {
        coEvery { prepareSourceFolder(any()) } returns "Photos"
        coEvery { resolveFolderName(any()) } returns null
        coEvery { getExifData(any()) } returns null
        coEvery { getImageDimensions(any()) } returns Pair(0, 0)
        // The view model reads the detailed result; existing tests still stub the Boolean API.
        coEvery { copyImageDetailed(any(), any(), any(), any()) } coAnswers {
            val src = firstArg<Uri>()
            if (copyImage(src, secondArg(), thirdArg(), arg(3))) {
                FileOperationResult.success(src.toString(), null)
            } else {
                FileOperationResult.failure(src.toString(), null)
            }
        }
        coEvery { moveImageDetailed(any(), any(), any(), any()) } coAnswers {
            val src = firstArg<Uri>()
            if (moveImage(src, secondArg(), thirdArg(), arg(3))) {
                FileOperationResult.success(src.toString(), null)
            } else {
                FileOperationResult.failure(src.toString(), null)
            }
        }
        // The bundle seam answers member by member from the per-file stubs, unless a test overrides it.
        coEvery { transferBundleDetailed(any(), any(), any(), any(), any()) } coAnswers {
            val sources = firstArg<List<Uri>>()
            val isMove = arg<Boolean>(4)
            sources.map { src ->
                if (isMove) moveImageDetailed(src, secondArg(), thirdArg(), arg(3))
                else copyImageDetailed(src, secondArg(), thirdArg(), arg(3))
            }
        }
    }

    private fun image(name: String, modified: Long) = ImageItem(
        uri = "content://photos/$name",
        fileName = name,
        fileSize = 1,
        lastModified = modified,
        mimeType = "image/jpeg",
        imageWidth = 100,
        imageHeight = 50,
    )

    private fun buildViewModel(): PhoneModeViewModel = PhoneModeViewModel(
        imageRepository = imageRepository,
        settingsRepository = settingsRepository,
        appScope = CoroutineScope(testDispatcher),
    )

    private fun loadFolder(vararg images: ImageItem): PhoneModeViewModel {
        every { imageRepository.discoverImages(any()) } returns flowOf(images.toList())
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        return viewModel
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `typed settings flow propagates into ui state`() = runTest {
        val viewModel = buildViewModel()

        phoneSettingsFlow.value = PhoneSettings(
            collectionAction = CollectionAction.MOVE,
            leftSwipeAction = SwipeAction.COPY,
            moveRelatedFiles = true,
            recentPathsCount = 5,
        )

        val state = viewModel.uiState.value
        assertEquals(CollectionAction.MOVE, state.collectionAction)
        assertEquals(SwipeAction.COPY, state.leftSwipeAction)
        assertTrue(state.moveRelatedFiles)
        assertEquals(5, state.recentPathsCount)
    }

    @Test
    fun `selectSourceFolder loads images and records the folder`() = runTest {
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))

        val state = viewModel.uiState.value
        assertEquals(2, state.images.size)
        assertEquals("Photos", state.sourceFolderName)
        assertFalse(state.isLoading)
        assertNull(state.error)
        coVerify { settingsRepository.addRecentPath("content://tree/photos", "Photos") }
    }

    @Test
    fun `selectRecentPath re-opens the folder like a fresh selection`() = runTest {
        every { imageRepository.discoverImages(any()) } returns
            flowOf(listOf(image("IMG_001.JPG", 1)))
        val viewModel = buildViewModel()

        viewModel.selectRecentPath(
            com.phototok.data.model.RecentPath("content://tree/recent", "Recent")
        )

        val state = viewModel.uiState.value
        assertEquals("content://tree/recent", state.sourceFolderUri)
        assertEquals(1, state.images.size)
        coVerify { settingsRepository.addRecentPath("content://tree/recent", "Photos") }
    }

    @Test
    fun `selectSourceFolder reports inaccessible folders and sets missingGrantPrompt`() = runTest {
        coEvery { imageRepository.prepareSourceFolder(any()) } returns null
        val viewModel = buildViewModel()

        coVerify(exactly = 1) { settingsRepository.reconcilePersistedGrants() }
        // A previous process's queued deletions are dropped before the grants are reconciled, or
        // the journal would keep pinning the folder they were in.
        coVerifyOrder {
            settingsRepository.discardStalePendingDeletes()
            settingsRepository.reconcilePersistedGrants()
        }

        viewModel.selectSourceFolder(Uri.parse("content://tree/gone"))

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertNotNull(state.error)
        assertTrue(state.missingGrantPrompt)
        assertNull(state.sourceFolderUri)
    }

    @Test
    fun `move to collection with partial failure keeps failed file and reports counts`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(
            collectionAction = CollectionAction.MOVE,
            moveRelatedFiles = true,
        )
        // Sibling pair (same stem) plus one unrelated file.
        val jpg = image("IMG_001.jpg", 1)
        val arw = image("IMG_001.arw", 2)
        val other = image("IMG_002.jpg", 3)
        coEvery {
            imageRepository.moveImage(match { it.toString().endsWith(".jpg") }, any(), any(), any())
        } returns true
        coEvery {
            imageRepository.moveImage(match { it.toString().endsWith(".arw") }, any(), any(), any())
        } returns false
        val viewModel = loadFolder(jpg, arw, other)
        val current = viewModel.uiState.value.images[viewModel.uiState.value.currentIndex]
        // Only exercise the sibling-pair case (current must be part of the pair).
        if (!current.fileName.startsWith("IMG_001")) {
            viewModel.navigateToImage(
                viewModel.uiState.value.images.indexOfFirst { it.fileName.startsWith("IMG_001") }
            )
        }

        viewModel.addToCollection()

        val state = viewModel.uiState.value
        val feedback = state.lastActionFeedback
        assertNotNull(feedback)
        assertTrue(feedback!!.isError)
        assertEquals(UiText.of(R.string.error_moved_some, 1, 2, UiText.raw(PhotoFolders.SELECTION)), feedback.message)
        // Only the successfully moved file left the feed.
        assertTrue(state.images.any { it.fileName == "IMG_001.arw" })
        assertFalse(state.images.any { it.fileName == "IMG_001.jpg" })
        assertTrue(state.images.any { it.fileName == "IMG_002.jpg" })
    }

    @Test
    fun `copy to collection reports success without removing files`() = runTest {
        coEvery { imageRepository.copyImage(any(), any(), any(), any()) } returns true
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))

        viewModel.addToCollection()

        val state = viewModel.uiState.value
        assertEquals(UiText.of(R.string.snackbar_copied, UiText.raw(PhotoFolders.SELECTION)), state.lastActionFeedback?.message)
        assertFalse(state.lastActionFeedback?.isError == true)
        assertEquals(2, state.images.size)
    }

    @Test
    fun `requestDelete is revertable and revert restores the feed`() = runTest {
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))

        viewModel.requestDelete()
        assertNotNull(viewModel.uiState.value.pendingDelete)
        assertEquals(1, viewModel.uiState.value.images.size)

        viewModel.revertDelete()
        assertNull(viewModel.uiState.value.pendingDelete)
        assertEquals(2, viewModel.uiState.value.images.size)
        coVerify(exactly = 0) { imageRepository.deleteImage(any()) }
    }

    @Test
    fun `a delete says so and offers Undo, which restores the photo`() = runTest {
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))

        viewModel.requestDelete()

        val feedback = viewModel.uiState.value.lastActionFeedback
        assertEquals(UiText.of(R.string.snackbar_photo_deleted), feedback?.message)
        assertTrue("the delete snackbar carries Undo", feedback?.offersUndoDelete == true)
        assertFalse(feedback?.isError == true)
    }

    // ── Swipe left → Direct Delete Confirmation (REQ-TOK-GESTURE.03, review JP-T-1) ──

    @Test
    fun `a delete swipe with the confirmation on asks first and deletes nothing yet`() = runTest {
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))

        viewModel.onSwipeLeft()

        val state = viewModel.uiState.value
        assertTrue("the dialog is requested", state.confirmDeleteRequested)
        assertNull(state.pendingDelete)
        assertEquals(2, state.images.size)
    }

    @Test
    fun `Delete in the dialog deletes, Don't ask turns the prompt off`() = runTest {
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))
        viewModel.onSwipeLeft()

        viewModel.confirmDelete(dontAskAgain = true)

        assertFalse(viewModel.uiState.value.confirmDeleteRequested)
        assertNotNull(viewModel.uiState.value.pendingDelete)
        coVerify(exactly = 1) { settingsRepository.setSourceDirectDeleteConfirmEnabled(SourceKind.PHONE_LIBRARY, false) }
    }

    @Test
    fun `Don't ask on an SD card turns the prompt off for the card, not for the phone`() = runTest {
        perSourceSettings(removable = SourceSettings(swipeLeftVerb = SwipeAction.DELETE, directDeleteConfirmEnabled = true))
        val viewModel = buildViewModel()
        openFolder(sdTree, image("a.jpg", 20), image("b.jpg", 10), viewModel = viewModel)
        advanceUntilIdle()
        viewModel.onSwipeLeft()
        assertTrue(viewModel.uiState.value.confirmDeleteRequested)

        viewModel.confirmDelete(dontAskAgain = true)
        advanceUntilIdle()

        coVerify(exactly = 1) { settingsRepository.setSourceDirectDeleteConfirmEnabled(SourceKind.REMOVABLE, false) }
        coVerify(exactly = 0) { settingsRepository.setSourceDirectDeleteConfirmEnabled(SourceKind.PHONE_LIBRARY, any()) }
        coVerify(exactly = 0) { settingsRepository.setPhoneDirectDeleteConfirmEnabled(any()) }
    }

    @Test
    fun `after Pro off turned a move into a delete, the first delete asks although Don't ask is saved`() = runTest {
        every { settingsRepository.shouldAskDeleteOnce() } returns true
        perSourceSettings(removable = SourceSettings(swipeLeftVerb = SwipeAction.DELETE, directDeleteConfirmEnabled = false))
        val viewModel = buildViewModel()
        openFolder(sdTree, image("a.jpg", 20), image("b.jpg", 10), viewModel = viewModel)
        advanceUntilIdle()

        viewModel.onSwipeLeft()

        val state = viewModel.uiState.value
        assertTrue("the dialog is shown before anything is deleted", state.confirmDeleteRequested)
        assertNull(state.pendingDelete)
        assertEquals(2, state.images.size)
        viewModel.cancelDelete()
        verify(exactly = 1) { settingsRepository.clearAskDeleteOnce() }
    }

    @Test
    fun `the landing's Pro switch names the last-used source and offers Undo when its swipes change`() = runTest {
        val message = UiText.of(R.string.snackbar_pro_off_left_delete)
        coEvery { settingsRepository.setProMode(false, any()) } returns message
        perSourceSettings(removable = SourceSettings(swipeLeftVerb = SwipeAction.MOVE))
        val viewModel = buildViewModel()
        openFolder(sdTree, image("a.jpg", 20), viewModel = viewModel)
        advanceUntilIdle()
        viewModel.goBackToLanding()

        viewModel.setProMode(false)
        advanceUntilIdle()

        coVerify { settingsRepository.setProMode(false, SourceKind.REMOVABLE) }
        val feedback = viewModel.uiState.value.lastActionFeedback
        assertEquals(message, feedback?.message)
        assertTrue("the snackbar offers Undo", feedback?.offersUndoProOff == true)
    }

    @Test
    fun `Cancel in the dialog deletes nothing and keeps asking`() = runTest {
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))
        viewModel.onSwipeLeft()

        viewModel.cancelDelete()

        assertFalse(viewModel.uiState.value.confirmDeleteRequested)
        assertNull(viewModel.uiState.value.pendingDelete)
        assertEquals(2, viewModel.uiState.value.images.size)
        coVerify(exactly = 0) { settingsRepository.setSourceDirectDeleteConfirmEnabled(any(), any()) }
    }

    @Test
    fun `with the confirmation off a delete swipe deletes at once`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(directDeleteConfirmEnabled = false)
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))

        viewModel.onSwipeLeft()

        assertFalse(viewModel.uiState.value.confirmDeleteRequested)
        assertNotNull(viewModel.uiState.value.pendingDelete)
    }

    @Test
    fun `finalizePendingDelete deletes via the repository`() = runTest {
        coEvery { imageRepository.deleteImage(any()) } returns true
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))

        viewModel.requestDelete()
        viewModel.finalizePendingDelete()

        assertNull(viewModel.uiState.value.pendingDelete)
        coVerify(exactly = 1) { imageRepository.deleteImage(any()) }
    }

    @Test
    fun `a folder switch keeps the old folder's grant pinned until its deferred deletes finish (D-TOK-4)`() = runTest {
        val pins = mutableListOf<Set<String>>()
        every { settingsRepository.pinUndoHistoryFolders(any()) } answers { pins.add(firstArg()) }
        val gate = CompletableDeferred<Boolean>()
        coEvery { imageRepository.deleteImage(any()) } coAnswers { gate.await() }
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))
        viewModel.requestDelete()
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(image("c.jpg", 3)))

        viewModel.selectSourceFolder(Uri.parse("content://tree/other"))

        assertEquals("grant held while the deletes run", setOf("content://tree/photos"), pins.last())
        coVerify(exactly = 0) { settingsRepository.releaseFolderGrantIfUnreferenced(any()) }

        gate.complete(true)

        assertEquals("unpinned once they finished", emptySet<String>(), pins.last())
        coVerify(exactly = 1) { settingsRepository.releaseFolderGrantIfUnreferenced("content://tree/photos") }
    }

    @Test
    fun `navigateToImage moves to the page`() = runTest {
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))

        viewModel.navigateToImage(1)

        assertEquals(1, viewModel.uiState.value.currentIndex)
    }

    // ── One-time action explanations ─────────────────────────────────────

    @Test
    fun `swipes show no first-run hint - the guide explains them once`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.COPY, leftSwipeAction = SwipeAction.DELETE)
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2), image("c.jpg", 3))

        viewModel.addToCollection()
        assertNull(viewModel.uiState.value.firstRunHint)
        viewModel.requestDelete()
        assertNull(viewModel.uiState.value.firstRunHint)

        phoneSettingsFlow.value = PhoneSettings(leftSwipeAction = SwipeAction.MOVE)
        val moving = loadFolder(image("d.jpg", 1), image("e.jpg", 2))
        moving.performLeftSwipeCopyOrMove()
        assertNull(moving.uiState.value.firstRunHint)
        coVerify(exactly = 0) { settingsRepository.markFirstRunHintSeen(FirstRunHint.SWIPE_RIGHT) }
    }

    @Test
    fun `a hint explains the action once and marks it seen`() = runTest {
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))

        viewModel.maybeShowFirstRunHint(FirstRunHint.TAP_HUD)

        val hint = viewModel.uiState.value.firstRunHint
        assertNotNull(hint)
        assertEquals(FirstRunHint.TAP_HUD, hint!!.hint)
        assertEquals(UiText.of(R.string.hint_title_tap_hud), hint.title)
        coVerify { settingsRepository.markFirstRunHintSeen(FirstRunHint.TAP_HUD) }
    }

    @Test
    fun `a hint fires only once per action`() = runTest {
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))

        viewModel.maybeShowFirstRunHint(FirstRunHint.TAP_HUD)
        assertNotNull(viewModel.uiState.value.firstRunHint)

        viewModel.dismissFirstRunHint()
        viewModel.maybeShowFirstRunHint(FirstRunHint.TAP_HUD)

        assertNull(viewModel.uiState.value.firstRunHint)
    }

    @Test
    fun `hints already persisted as seen never fire`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(
            seenFirstRunHints = setOf(FirstRunHint.TAP_HUD.key),
        )
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))

        viewModel.maybeShowFirstRunHint(FirstRunHint.TAP_HUD)

        assertNull(viewModel.uiState.value.firstRunHint)
        coVerify(exactly = 0) { settingsRepository.markFirstRunHintSeen(any()) }
    }

    @Test
    fun `no hint is shown while the full tutorial is up`() = runTest {
        gestureTutorialTsFlow.value = 0L // forces the tutorial to show
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))
        assertTrue(viewModel.uiState.value.showGestureTutorial)

        viewModel.maybeShowFirstRunHint(FirstRunHint.TAP_HUD)

        assertNull(viewModel.uiState.value.firstRunHint)
    }

    @Test
    fun `controls guide can be opened and closed`() = runTest {
        val viewModel = buildViewModel()

        assertFalse(viewModel.uiState.value.showControlsGuide)
        viewModel.showControlsGuide()
        assertTrue(viewModel.uiState.value.showControlsGuide)
        viewModel.hideControlsGuide()
        assertFalse(viewModel.uiState.value.showControlsGuide)
    }

    // ── Optimistic copy / move (the swipe must not wait for I/O) ─────────

    @Test
    fun `copy advances to the next photo before the copy finishes`() = runTest {
        val gate = CompletableDeferred<Boolean>()
        coEvery { imageRepository.copyImage(any(), any(), any(), any()) } coAnswers { gate.await() }
        val viewModel = loadFolder(image("a.jpg", 2), image("b.jpg", 1))

        viewModel.addToCollection()

        // The next photo is already on screen while the copy is still in flight.
        assertEquals(1, viewModel.uiState.value.currentIndex)
        assertNull(viewModel.uiState.value.lastActionFeedback)

        gate.complete(true)
        advanceUntilIdle()
        assertEquals(UiText.of(R.string.snackbar_copied, UiText.raw(PhotoFolders.SELECTION)), viewModel.uiState.value.lastActionFeedback?.message)
        assertEquals(2, viewModel.uiState.value.images.size)
    }

    @Test
    fun `move removes the photo from the feed before the move finishes`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        val gate = CompletableDeferred<Boolean>()
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } coAnswers { gate.await() }
        val viewModel = loadFolder(image("a.jpg", 2), image("b.jpg", 1))
        val moved = viewModel.uiState.value.images[0].fileName

        viewModel.addToCollection()

        // Gone from the feed immediately; the transfer is still running.
        assertEquals(1, viewModel.uiState.value.images.size)
        assertFalse(viewModel.uiState.value.images.any { it.fileName == moved })
        assertNull(viewModel.uiState.value.lastActionFeedback)

        gate.complete(true)
        advanceUntilIdle()
        assertEquals(UiText.of(R.string.snackbar_moved, UiText.raw(PhotoFolders.SELECTION)), viewModel.uiState.value.lastActionFeedback?.message)
        assertEquals(1, viewModel.uiState.value.images.size)
    }

    @Test
    fun `a failed move puts the photo back into the feed`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns false
        val viewModel = loadFolder(image("a.jpg", 3), image("b.jpg", 2), image("c.jpg", 1))
        val target = viewModel.uiState.value.images[0].fileName

        viewModel.addToCollection()

        val state = viewModel.uiState.value
        assertEquals(3, state.images.size)
        assertTrue("a failed move must not lose the photo", state.images.any { it.fileName == target })
        assertEquals(target, state.images[0].fileName)
        assertTrue(state.lastActionFeedback?.isError == true)
    }

    @Test
    fun `a move that throws puts the photo back into the feed`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        coEvery {
            imageRepository.moveImage(any(), any(), any(), any())
        } throws IllegalStateException("card removed")
        val viewModel = loadFolder(image("a.jpg", 2), image("b.jpg", 1))
        val target = viewModel.uiState.value.images[0].fileName

        viewModel.addToCollection()

        val state = viewModel.uiState.value
        assertEquals(2, state.images.size)
        assertTrue(state.images.any { it.fileName == target })
        assertTrue(state.lastActionFeedback?.isError == true)
    }

    @Test
    fun `a failed copy does not rewind the feed`() = runTest {
        // A copy leaves the source in place, so there is nothing to restore — the
        // user should stay on the photo they advanced to.
        coEvery { imageRepository.copyImage(any(), any(), any(), any()) } returns false
        val viewModel = loadFolder(image("a.jpg", 2), image("b.jpg", 1))

        viewModel.addToCollection()

        val state = viewModel.uiState.value
        assertEquals(2, state.images.size)
        assertEquals(1, state.currentIndex)
        assertTrue(state.lastActionFeedback?.isError == true)
    }

    @Test
    fun `copy on the last photo stays put instead of running off the end`() = runTest {
        coEvery { imageRepository.copyImage(any(), any(), any(), any()) } returns true
        val viewModel = loadFolder(image("a.jpg", 2), image("b.jpg", 1))
        viewModel.navigateToImage(1)

        viewModel.addToCollection()

        assertEquals(1, viewModel.uiState.value.currentIndex)
    }

    // ── Progressive discovery of large folders ───────────────────────────

    @Test
    fun `the viewer opens on the first batch while discovery continues`() = runTest {
        val discovery = MutableSharedFlow<List<ImageItem>>(extraBufferCapacity = 8)
        every { imageRepository.discoverImages(any()) } returns discovery
        val viewModel = buildViewModel()

        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isLoading)

        discovery.emit(listOf(image("a.jpg", 3), image("b.jpg", 2)))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(2, state.images.size)
        assertFalse("the user must be able to swipe already", state.isLoading)
        assertTrue("the count is still growing", state.isDiscovering)
    }

    @Test
    fun `after the user swiped later batches are appended without reordering the visible feed`() = runTest {
        val discovery = MutableSharedFlow<List<ImageItem>>(extraBufferCapacity = 8)
        every { imageRepository.discoverImages(any()) } returns discovery
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))

        val first = listOf(image("old_a.jpg", 10), image("old_b.jpg", 20))
        discovery.emit(first)
        advanceUntilIdle()
        viewModel.navigateToImage(1) // the user has taken over
        val orderAfterFirstBatch = viewModel.uiState.value.images.map { it.fileName }

        // Cumulative emission: the same two files plus two *newer* ones. A global
        // re-sort would put the newer files first and yank the feed under the user.
        discovery.emit(first + listOf(image("new_a.jpg", 900), image("new_b.jpg", 800)))
        advanceUntilIdle()

        val names = viewModel.uiState.value.images.map { it.fileName }
        assertEquals(4, names.size)
        assertEquals(orderAfterFirstBatch, names.take(2))
        assertEquals(listOf("new_a.jpg", "new_b.jpg"), names.drop(2))
        assertEquals(1, viewModel.uiState.value.currentIndex)
    }

    @Test
    @Requirement("REQ-TOK-FEATURE.11")
    fun `one card per shot holds when a pair's RAW arrives in a later batch`() = runTest {
        // Maintainer report 2026-11-29: a card with the RAW + JPEG pill, then its RAW as a card of its own.
        phoneSettingsFlow.value = PhoneSettings(fileTypeFilter = com.phototok.domain.FileTypeFilter.ONE_PER_SHOT)
        val discovery = MutableSharedFlow<List<ImageItem>>(extraBufferCapacity = 8)
        every { imageRepository.discoverImages(any()) } returns discovery
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))

        val first = listOf(image("IMG_1.JPG", 20), image("IMG_2.JPG", 10))
        discovery.emit(first)
        advanceUntilIdle()
        discovery.emit(first + listOf(image("IMG_1.ARW", 20), image("IMG_2.ARW", 10), image("IMG_3.ARW", 5)))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("IMG_1.JPG", "IMG_2.JPG", "IMG_3.ARW"), state.images.map { it.fileName })
        assertEquals("every file is known for linked swipes", 5, state.allImages.size)
    }

    @Test
    fun `before any swipe a newer later batch moves the newest photo to index 0`() = runTest {
        val discovery = MutableSharedFlow<List<ImageItem>>(extraBufferCapacity = 8)
        every { imageRepository.discoverImages(any()) } returns discovery
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))

        val first = listOf(image("old_a.jpg", 10), image("old_b.jpg", 20))
        discovery.emit(first)
        advanceUntilIdle()
        assertEquals("old_b.jpg", viewModel.uiState.value.images[0].fileName)

        discovery.emit(first + listOf(image("new_a.jpg", 900), image("new_b.jpg", 800)))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(
            listOf("new_a.jpg", "new_b.jpg", "old_b.jpg", "old_a.jpg"),
            state.images.map { it.fileName },
        )
        assertEquals(0, state.currentIndex)
    }

    @Test
    fun `a newer photo arriving after a swipe is appended and does not move the viewed photo`() = runTest {
        val discovery = MutableSharedFlow<List<ImageItem>>(extraBufferCapacity = 8)
        every { imageRepository.discoverImages(any()) } returns discovery
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))

        val first = listOf(image("a.jpg", 30), image("b.jpg", 20))
        discovery.emit(first)
        advanceUntilIdle()
        viewModel.navigateToImage(1) // b.jpg
        discovery.emit(first + listOf(image("z_new.jpg", 99)))
        advanceUntilIdle()
        // append-only after a swipe: z_new is at the end, b.jpg still on screen
        assertEquals("z_new.jpg", viewModel.uiState.value.images.last().fileName)
        assertEquals("b.jpg", viewModel.uiState.value.images[viewModel.uiState.value.currentIndex].fileName)
    }

    @Test
    fun `a photo removed during discovery is not resurrected by the next batch`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns true
        val discovery = MutableSharedFlow<List<ImageItem>>(extraBufferCapacity = 8)
        every { imageRepository.discoverImages(any()) } returns discovery
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))

        val first = listOf(image("a.jpg", 20), image("b.jpg", 10))
        discovery.emit(first)
        advanceUntilIdle()
        val moved = viewModel.uiState.value.images[0].fileName
        viewModel.addToCollection()
        assertFalse(viewModel.uiState.value.images.any { it.fileName == moved })

        discovery.emit(first + listOf(image("c.jpg", 5)))
        advanceUntilIdle()

        val names = viewModel.uiState.value.images.map { it.fileName }
        assertFalse("the moved photo must stay gone", names.contains(moved))
        assertTrue(names.contains("c.jpg"))
    }

    @Test
    fun `a fresh load stays on the newest photo while batches arrive`() = runTest {
        val discovery = MutableSharedFlow<List<ImageItem>>(extraBufferCapacity = 8)
        every { imageRepository.discoverImages(any()) } returns discovery
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))

        val first = (1..3).map { image("b1_$it.jpg", it.toLong()) }
        discovery.emit(first)
        advanceUntilIdle()
        assertEquals(0, viewModel.uiState.value.currentIndex)

        discovery.emit(first + (4..8).map { image("b2_$it.jpg", it.toLong()) })
        advanceUntilIdle()
        assertEquals(0, viewModel.uiState.value.currentIndex)
        assertEquals("b2_8.jpg", viewModel.uiState.value.images[0].fileName)
    }

    @Test
    fun `swiping during discovery keeps batches append-only`() = runTest {
        val discovery = MutableSharedFlow<List<ImageItem>>(extraBufferCapacity = 8)
        every { imageRepository.discoverImages(any()) } returns discovery
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))

        val first = (1..3).map { image("b1_$it.jpg", it.toLong()) }
        discovery.emit(first)
        advanceUntilIdle()
        viewModel.navigateToImage(1) // the user takes over
        val viewed = viewModel.uiState.value.images[1].fileName

        discovery.emit(first + (4..9).map { image("b2_$it.jpg", it.toLong()) })
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.currentIndex)
        assertEquals(viewed, viewModel.uiState.value.images[1].fileName)
    }

    @Test
    fun `a reopened folder keeps the photo on screen when discovery ends after a swipe`() = runTest {
        // 2026-11-29 (Galaxy S25 Ultra, newest-first RAW + JPEG folder): a reopened folder whose
        // enumeration was still running when the user swiped jumped to another photo once it ended.
        // Batches after the swipe are appended; the final newest-first sort reorders the feed, and
        // the resume branch kept the index instead of the photo.
        coEvery { settingsRepository.getFolderScanInfo("content://tree/photos") } returns FolderScanInfo(
            maxLastModified = 100L,
            fileCount = 9,
            lastViewedUri = image("b1_2.jpg", 2).uri,
            lastViewedIndex = 1,
        )
        val discovery = Channel<List<ImageItem>>(Channel.UNLIMITED)
        every { imageRepository.discoverImages(any()) } returns discovery.consumeAsFlow()
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))

        discovery.send((1..3).map { image("b1_$it.jpg", it.toLong()) })
        advanceUntilIdle()
        viewModel.navigateToImage(2) // the user takes over
        val viewed = viewModel.uiState.value.images[2].uri

        // Newer photos in a later batch: appended after the swipe, sorted to the top at the end.
        discovery.send((1..3).map { image("b1_$it.jpg", it.toLong()) } + (4..9).map { image("b2_$it.jpg", it.toLong()) })
        advanceUntilIdle()
        assertEquals(viewed, viewModel.uiState.value.images[viewModel.uiState.value.currentIndex].uri)

        discovery.close()
        advanceUntilIdle()
        val state = viewModel.uiState.value
        assertFalse(state.isDiscovering)
        assertEquals("b2_9.jpg", state.images.first().fileName) // the feed is sorted again
        assertEquals("the photo on screen stays", viewed, state.images[state.currentIndex].uri)
    }

    @Test
    fun `selecting another folder does not prepend the previous folder's photos`() = runTest {
        val viewModel = loadFolder(image("first_a.jpg", 2), image("first_b.jpg", 1))
        assertEquals(2, viewModel.uiState.value.images.size)

        every { imageRepository.discoverImages(any()) } returns
            flowOf(listOf(image("second_a.jpg", 5)))
        viewModel.selectSourceFolder(Uri.parse("content://tree/other"))

        val names = viewModel.uiState.value.images.map { it.fileName }
        assertEquals(listOf("second_a.jpg"), names)
    }

    @Test
    fun `isDiscovering clears when enumeration completes`() = runTest {
        val viewModel = loadFolder(image("a.jpg", 1))

        assertFalse(viewModel.uiState.value.isDiscovering)
        assertFalse(viewModel.uiState.value.isLoading)
    }

    @Test
    fun `folder with raw and jpeg pairs triggers raw jpeg suggestion`() = runTest {
        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(proMode = true)
        val viewModel = loadFolder(
            image("photo1.jpg", 10),
            image("photo1.raw", 10),
        )

        assertTrue(viewModel.uiState.value.showRawJpegSuggestion)
    }

    @Test
    fun `dismissing raw jpeg suggestion hides it and marks hint seen`() = runTest {
        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(proMode = true)
        val viewModel = loadFolder(
            image("photo1.jpg", 10),
            image("photo1.raw", 10),
        )

        assertTrue(viewModel.uiState.value.showRawJpegSuggestion)
        viewModel.dismissRawJpegSuggestion()

        assertFalse(viewModel.uiState.value.showRawJpegSuggestion)
        coVerify { settingsRepository.markFirstRunHintSeen(FirstRunHint.RAW_JPEG_PAIRS) }
    }

    @Test
    fun `dismissing raw jpeg suggestion leaves settings unchanged (don't change settings)`() = runTest {
        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(proMode = true)
        val viewModel = loadFolder(
            image("photo1.jpg", 10),
            image("photo1.raw", 10),
        )

        assertTrue(viewModel.uiState.value.showRawJpegSuggestion)
        viewModel.dismissRawJpegSuggestion()

        assertFalse(viewModel.uiState.value.showRawJpegSuggestion)
        coVerify { settingsRepository.markFirstRunHintSeen(FirstRunHint.RAW_JPEG_PAIRS) }
        coVerify(exactly = 0) { settingsRepository.setPhoneFileTypeFilter(any()) }
        coVerify(exactly = 0) { settingsRepository.setPhoneMoveRelatedFiles(any()) }
    }

    @Test
    fun `applying raw jpeg filter updates settings and hides suggestion`() = runTest {
        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(proMode = true)
        val viewModel = loadFolder(
            image("photo1.jpg", 10),
            image("photo1.raw", 10),
        )

        viewModel.applyRawJpegFilter(com.phototok.domain.FileTypeFilter.RAW)

        assertFalse(viewModel.uiState.value.showRawJpegSuggestion)
        coVerify { settingsRepository.setPhoneFileTypeFilter(com.phototok.domain.FileTypeFilter.RAW) }
        coVerify { settingsRepository.markFirstRunHintSeen(FirstRunHint.RAW_JPEG_PAIRS) }
    }

    // JP-UI-1: a choice made over the feed belongs to the open folder's source kind, as in Settings.

    @Test
    fun `one photo per shot chosen over an SD card is stored for the card, not for the phone`() = runTest {
        val viewModel = buildViewModel()
        openFolder(sdTree, image("photo1.jpg", 10), image("photo1.raw", 10), viewModel = viewModel)
        advanceUntilIdle()

        viewModel.applyRawJpegFilter(com.phototok.domain.FileTypeFilter.ONE_PER_SHOT)

        coVerify { settingsRepository.setSourceFileTypeFilter(SourceKind.REMOVABLE, com.phototok.domain.FileTypeFilter.ONE_PER_SHOT) }
        coVerify { settingsRepository.setSourceMoveRelatedFiles(SourceKind.REMOVABLE, true) }
        coVerify(exactly = 0) { settingsRepository.setPhoneFileTypeFilter(any()) }
        coVerify(exactly = 0) { settingsRepository.setPhoneMoveRelatedFiles(any()) }
    }

    @Test
    fun `linking RAW and JPEG over a camera is stored for the camera, not for the phone`() = runTest {
        val viewModel = buildViewModel()
        openFolder(
            "content://com.android.mtp.documents/tree/65537",
            image("photo1.jpg", 10),
            image("photo1.raw", 10),
            viewModel = viewModel,
        )
        advanceUntilIdle()

        viewModel.enableMoveRelatedFiles()

        coVerify { settingsRepository.setSourceMoveRelatedFiles(SourceKind.CAMERA_MTP, true) }
        coVerify(exactly = 0) { settingsRepository.setPhoneMoveRelatedFiles(any()) }
    }

    @Test
    fun `a filter chosen over a cloud folder goes to the phone settings it follows`() = runTest {
        val viewModel = buildViewModel()
        openFolder(
            "content://com.google.android.apps.docs.storage/tree/acc%3D1%3Bdoc%3Dabc",
            image("photo1.jpg", 10),
            image("photo1.raw", 10),
            viewModel = viewModel,
        )
        advanceUntilIdle()
        assertEquals(SourceKind.CLOUD_OTHER, viewModel.uiState.value.sourceKind)

        viewModel.applyRawJpegFilter(com.phototok.domain.FileTypeFilter.JPG)

        coVerify { settingsRepository.setPhoneFileTypeFilter(com.phototok.domain.FileTypeFilter.JPG) }
        coVerify(exactly = 0) { settingsRepository.setSourceFileTypeFilter(SourceKind.CLOUD_OTHER, any()) }
    }

    @Test
    fun `enabling move related files updates settings and hides suggestion`() = runTest {
        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(proMode = true)
        val viewModel = loadFolder(
            image("photo1.jpg", 10),
            image("photo1.raw", 10),
        )

        viewModel.enableMoveRelatedFiles()

        assertFalse(viewModel.uiState.value.showRawJpegSuggestion)
        coVerify { settingsRepository.setPhoneMoveRelatedFiles(true) }
        coVerify { settingsRepository.markFirstRunHintSeen(FirstRunHint.RAW_JPEG_PAIRS) }
    }

    @Test
    fun `folder with filter mismatch triggers filter mismatch hint`() = runTest {
        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(
            proMode = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.RAW,
        )
        val viewModel = loadFolder(
            image("photo1.jpg", 10),
            image("photo2.jpg", 20),
            image("photo3.jpg", 30),
            image("photo4.raw", 40),
        )

        val hint = viewModel.uiState.value.firstRunHint
        assertNotNull(hint)
        assertEquals(FirstRunHint.FILTER_MISMATCH, hint!!.hint)
        assertEquals(UiText.of(R.string.hint_title_filter_raw), hint.title)
        assertEquals(UiText.of(R.string.hint_body_filter_mostly_jpeg), hint.message)
        assertEquals(UiText.of(R.string.action_show_all), hint.actionLabel)
        coVerify { settingsRepository.markFirstRunHintSeen(FirstRunHint.FILTER_MISMATCH) }
    }

    @Test
    fun `folder with raw and jpeg pairs does not trigger filter mismatch hint`() = runTest {
        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(
            proMode = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.RAW,
        )
        val viewModel = loadFolder(
            image("photo1.jpg", 10),
            image("photo1.raw", 10),
            image("photo2.jpg", 20),
            image("photo2.raw", 20),
        )

        val hint = viewModel.uiState.value.firstRunHint
        assertNull(hint)
    }

    @Test
    fun `show all action on filter mismatch hint switches filter to all and marks hint seen`() = runTest {
        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(
            proMode = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.RAW,
        )
        val viewModel = loadFolder(
            image("photo1.jpg", 10),
            image("photo2.jpg", 20),
            image("photo3.jpg", 30),
            // One RAW stays in the feed: a folder the filter hides entirely is the landing's to explain.
            image("photo4.raw", 40),
        )

        val hint = viewModel.uiState.value.firstRunHint
        assertNotNull(hint)
        assertNotNull(hint!!.onAction)

        hint.onAction!!.invoke()

        assertNull(viewModel.uiState.value.firstRunHint)
        coVerify { settingsRepository.setPhoneFileTypeFilter(com.phototok.domain.FileTypeFilter.ALL) }
        coVerify { settingsRepository.markFirstRunHintSeen(FirstRunHint.FILTER_MISMATCH) }
    }

    @Test
    fun `dismissing filter mismatch hint hides it and marks hint seen`() = runTest {
        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(
            proMode = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.RAW,
        )
        val viewModel = loadFolder(
            image("photo1.jpg", 10),
            image("photo2.jpg", 20),
            image("photo3.jpg", 30),
            // One RAW stays in the feed: a folder the filter hides entirely is the landing's to explain.
            image("photo4.raw", 40),
        )

        assertNotNull(viewModel.uiState.value.firstRunHint)
        viewModel.dismissFirstRunHint()

        assertNull(viewModel.uiState.value.firstRunHint)
        coVerify { settingsRepository.markFirstRunHintSeen(FirstRunHint.FILTER_MISMATCH) }
    }

    @Test
    @Requirement("REQ-TOK-FEATURE.09")
    fun `reloadSourceFolder re-scans images and lands on the latest photo`() = runTest {
        val img1 = image("photo1.jpg", 10)
        val img2 = image("photo2.jpg", 20)
        val img3 = image("photo3.jpg", 30)
        val viewModel = loadFolder(img1, img2, img3)
        viewModel.navigateToImage(1) // viewing img2

        // Simulate reload returning updated list including an older photo
        val imgNew = image("photo0.jpg", 5)
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(imgNew, img1, img2, img3))

        viewModel.reloadSourceFolder()
        advanceUntilIdle()

        // Images are newest first: photo3 (30), photo2 (20), photo1 (10), photo0 (5)
        val names = viewModel.uiState.value.images.map { it.fileName }
        assertEquals(listOf("photo3.jpg", "photo2.jpg", "photo1.jpg", "photo0.jpg"), names)
        // Reload always goes to the latest photo, not back to the one that was on screen.
        assertEquals(0, viewModel.uiState.value.currentIndex)
        assertEquals(img3.uri, viewModel.uiState.value.images[viewModel.uiState.value.currentIndex].uri)
    }

    @Test
    @Requirement("REQ-TOK-FEATURE.09")
    fun `reloadSourceFolder with new photos goes straight to the newest without a dialog`() = runTest {
        val img1 = image("photo1.jpg", 10)
        val img2 = image("photo2.jpg", 20)
        val viewModel = loadFolder(img1, img2)
        viewModel.navigateToImage(1) // img1 (oldest)

        val imgNew = image("photo3.jpg", 30)
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(img1, img2, imgNew))

        viewModel.reloadSourceFolder()
        advanceUntilIdle()

        assertNull("an explicit Reload never asks", viewModel.uiState.value.reloadPrompt)
        assertEquals(0, viewModel.uiState.value.currentIndex)
        assertEquals(imgNew.uri, viewModel.uiState.value.images[0].uri)
        // Reload never shows a snackbar.
        assertNull(viewModel.uiState.value.lastActionFeedback)
        // The scan info is persisted for the landing position.
        coVerify {
            settingsRepository.setFolderScanInfo(
                any(),
                match { it.maxLastModified == 30L && it.fileCount == 3 && it.lastViewedUri == imgNew.uri && it.lastViewedIndex == 0 },
            )
        }
    }

    @Test
    @Requirement("REQ-TOK-FEATURE.09")
    fun `reloadSourceFolder with no new photos still goes to the latest without a snackbar`() = runTest {
        val img1 = image("photo1.jpg", 10)
        val img2 = image("photo2.jpg", 20)
        val viewModel = loadFolder(img1, img2)
        viewModel.navigateToImage(1)

        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(img1, img2))

        viewModel.reloadSourceFolder()
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.reloadPrompt)
        assertEquals(0, viewModel.uiState.value.currentIndex)
        assertEquals(img2.uri, viewModel.uiState.value.images[0].uri)
        assertNull("no \"No new photos\" snackbar", viewModel.uiState.value.lastActionFeedback)
    }

    @Test
    @Requirement("REQ-TOK-FEATURE.09")
    fun `reloadSourceFolder puts the newest photo at position 1 even after it was seen`() = runTest {
        val img1 = image("photo1.jpg", 10)
        val img2 = image("photo2.jpg", 20)
        val img3 = image("photo3.jpg", 30)
        val img4 = image("photo4.jpg", 40)
        val viewModel = loadFolder(img1, img2, img3, img4)
        // The two newest photos were looked at, so an unseen-first feed would start at photo2.
        viewModel.onCardDwelled(img4)
        viewModel.onCardDwelled(img3)
        viewModel.navigateToImage(1)

        val gate = CompletableDeferred<Unit>()
        every { imageRepository.discoverImages(any()) } returns kotlinx.coroutines.flow.flow {
            emit(listOf(img1, img2, img3))
            gate.await()
            emit(listOf(img1, img2, img3, img4))
        }
        viewModel.reloadSourceFolder()
        advanceUntilIdle()

        // While the rescan streams in, the first batch is newest-first too.
        assertEquals(listOf("photo3.jpg", "photo2.jpg", "photo1.jpg"), viewModel.uiState.value.images.map { it.fileName })
        assertEquals(0, viewModel.uiState.value.currentIndex)

        gate.complete(Unit)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("photo4.jpg", "photo3.jpg", "photo2.jpg", "photo1.jpg"), state.images.map { it.fileName })
        assertEquals("1/total", 0, state.currentIndex)
        assertEquals(img4.uri, state.images[state.currentIndex].uri)
        assertNull(state.reloadPrompt)
        assertNull(state.lastActionFeedback)
    }

    @Test
    @Requirement("REQ-TOK-FEATURE.08")
    fun `reopening a folder keeps the newest photo at position 1 even after it was seen`() = runTest {
        val img1 = image("photo1.jpg", 10)
        val img2 = image("photo2.jpg", 20)
        val img3 = image("photo3.jpg", 30)
        val viewModel = loadFolder(img1, img2, img3)
        viewModel.onCardDwelled(img3)
        viewModel.reloadSourceFolder()
        advanceUntilIdle()
        assertEquals(listOf("photo3.jpg", "photo2.jpg", "photo1.jpg"), viewModel.uiState.value.images.map { it.fileName })

        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        advanceUntilIdle()

        assertEquals(listOf("photo3.jpg", "photo2.jpg", "photo1.jpg"), viewModel.uiState.value.images.map { it.fileName })
    }

    @Test
    @Requirement("REQ-TOK-FEATURE.09")
    fun `reloadSourceFolder in shooting order lands on the last photo`() = runTest {
        every { settingsRepository.sourceSettingsFlow(any()) } returns
            flowOf(SourceSettings(feedOrderMode = FeedOrderMode.SHOOTING))
        val img1 = image("photo1.jpg", 10)
        val img2 = image("photo2.jpg", 20)
        val viewModel = loadFolder(img1, img2)
        assertEquals(listOf("photo1.jpg", "photo2.jpg"), viewModel.uiState.value.images.map { it.fileName })

        val imgNew = image("photo3.jpg", 30)
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(img1, img2, imgNew))
        viewModel.navigateToImage(0)

        viewModel.reloadSourceFolder()
        advanceUntilIdle()

        assertEquals(listOf("photo1.jpg", "photo2.jpg", "photo3.jpg"), viewModel.uiState.value.images.map { it.fileName })
        assertEquals(2, viewModel.uiState.value.currentIndex)
        assertNull(viewModel.uiState.value.reloadPrompt)
    }

    @Test
    @Requirement("REQ-TOK-FEATURE.09")
    fun `reloadSourceFolder keeps the place of a user who swiped while the rescan was running`() = runTest {
        val img1 = image("photo1.jpg", 10)
        val img2 = image("photo2.jpg", 20)
        val img3 = image("photo3.jpg", 30)
        val viewModel = loadFolder(img1, img2, img3)

        val gate = CompletableDeferred<Unit>()
        every { imageRepository.discoverImages(any()) } returns kotlinx.coroutines.flow.flow {
            emit(listOf(img1, img2, img3))
            gate.await()
            emit(listOf(img1, img2, img3, image("photo4.jpg", 40)))
        }
        viewModel.reloadSourceFolder()
        advanceUntilIdle()
        assertTrue("the rescan is still running", viewModel.uiState.value.isDiscovering)
        viewModel.navigateToImage(2) // the user takes over and looks at photo1
        assertEquals(img1.uri, viewModel.uiState.value.images[2].uri)

        gate.complete(Unit)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isDiscovering)
        assertNull(state.reloadPrompt)
        assertEquals("the viewed photo stays on screen", img1.uri, state.images[state.currentIndex].uri)
    }

    @Test
    @Requirement("REQ-TOK-FEATURE.09")
    fun `reloadSourceFolder records the scan so a later reopen does not announce the photos it showed`() = runTest {
        val img1 = image("photo1.jpg", 10)
        val img2 = image("photo2.jpg", 20)
        val viewModel = loadFolder(img1, img2)
        val imgNew = image("photo3.jpg", 30)
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(img1, img2, imgNew))
        viewModel.reloadSourceFolder()
        advanceUntilIdle()

        // What Reload persisted is what a later reopen compares against.
        coVerify { settingsRepository.setFolderScanInfo(any(), match { it.maxLastModified == 30L && it.fileCount == 3 }) }
    }

    @Test
    fun `selectSourceFolder on previously opened folder with new photos prompts to continue or start with newest`() = runTest {
        val img1 = image("photo1.jpg", 10)
        val img2 = image("photo2.jpg", 20)
        val img3 = image("photo3.jpg", 30)
        val img4 = image("photo4.jpg", 40)

        // Folder previously had max timestamp 20L (img2 & img1), user left off at img2
        coEvery { settingsRepository.getFolderScanInfo("content://tree/photos") } returns FolderScanInfo(
            maxLastModified = 20L,
            fileCount = 2,
            lastViewedUri = img2.uri,
            lastViewedIndex = 0,
        )
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(img1, img2, img3, img4))

        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        advanceUntilIdle()

        // Newest-first feed: [img4(40), img3(30), img2(20), img1(10)]
        // User left off at img2 (now index 2), and 2 newer photos (img4, img3) were added
        val prompt = viewModel.uiState.value.reloadPrompt
        assertNotNull(prompt)
        assertEquals(2, prompt?.newCount)
        assertEquals(0, prompt?.firstNewIndex)
        assertEquals(2, prompt?.resumeIndex)
        assertEquals(4, prompt?.totalCount)
        assertEquals(2, viewModel.uiState.value.currentIndex)
        assertEquals(img2.uri, viewModel.uiState.value.images[viewModel.uiState.value.currentIndex].uri)

        // Choosing Start with Newest jumps to index 0 (img4)
        viewModel.confirmReloadJumpToLatest()
        advanceUntilIdle()
        assertEquals(0, viewModel.uiState.value.currentIndex)
        assertEquals(img4.uri, viewModel.uiState.value.images[viewModel.uiState.value.currentIndex].uri)
        assertNull(viewModel.uiState.value.reloadPrompt)
    }

    @Test
    fun `selectSourceFolder on a fresh folder starts on the newest photo without prompt`() = runTest {
        val viewModel = loadFolder(image("a.jpg", 10), image("c.jpg", 30), image("b.jpg", 20))

        assertEquals(listOf("c.jpg", "b.jpg", "a.jpg"), viewModel.uiState.value.images.map { it.fileName })
        assertEquals(0, viewModel.uiState.value.currentIndex)
        assertNull(viewModel.uiState.value.reloadPrompt)
    }

    @Test
    fun `selectSourceFolder on previously opened folder with no new photos resumes silently`() = runTest {
        val img1 = image("photo1.jpg", 10)
        val img2 = image("photo2.jpg", 20)
        val img3 = image("photo3.jpg", 30)

        coEvery { settingsRepository.getFolderScanInfo("content://tree/photos") } returns FolderScanInfo(
            maxLastModified = 30L,
            fileCount = 3,
            lastViewedUri = img2.uri,
            lastViewedIndex = 1,
        )
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(img1, img2, img3))

        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        advanceUntilIdle()

        // No dialog and no snackbar: the user is simply back at img2 (index 1).
        assertNull(viewModel.uiState.value.reloadPrompt)
        assertNull(viewModel.uiState.value.lastActionFeedback)
        assertEquals(1, viewModel.uiState.value.currentIndex)
        assertEquals(img2.uri, viewModel.uiState.value.images[1].uri)
        coVerify {
            settingsRepository.setFolderScanInfo(
                "content://tree/photos",
                match { it.lastViewedUri == img2.uri && it.lastViewedIndex == 1 },
            )
        }
    }

    @Test
    fun `onCleared finalizes pending delete on appScope`() = runTest {
        coEvery { imageRepository.deleteImage(any()) } returns true
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))

        viewModel.requestDelete()
        assertNotNull(viewModel.uiState.value.pendingDelete)

        viewModel.onCleared()
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.pendingDelete)
        coVerify(exactly = 1) { imageRepository.deleteImage(Uri.parse("content://photos/b.jpg")) }
    }

    @Test
    fun `performLeftSwipeCopyOrMove routes to default LEFT_SWIPE subfolder when left folder uri is not set`() = runTest {
        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(
            leftSwipeAction = SwipeAction.COPY,
        )
        leftSwipeUriFlow.value = null
        coEvery { imageRepository.copyImage(any(), any(), any(), any()) } returns true

        val viewModel = loadFolder(image("a.jpg", 1))
        viewModel.performLeftSwipeCopyOrMove()
        advanceUntilIdle()

        coVerify {
            imageRepository.copyImage(
                sourceUri = Uri.parse("content://photos/a.jpg"),
                destFolderUri = Uri.parse("content://tree/photos"),
                sorting = true,
                subfolderName = com.phototok.domain.PhotoFolders.LEFT_SWIPE,
            )
        }
    }

    @Test
    fun `toggleExifOverlay updates settings repository`() = runTest {
        coEvery { settingsRepository.setPhoneShowExifOverlay(any()) } just Runs
        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(proMode = true)
        val viewModel = buildViewModel()

        viewModel.toggleExifOverlay()
        advanceUntilIdle()

        coVerify { settingsRepository.setPhoneShowExifOverlay(true) }
    }

    @Test
    fun `goBackToLanding finalizes delete and clears state`() = runTest {
        coEvery { imageRepository.deleteImage(any()) } returns true
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))

        viewModel.requestDelete()
        viewModel.goBackToLanding()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.images.isEmpty())
        assertNull(viewModel.uiState.value.pendingDelete)
        coVerify(exactly = 1) { imageRepository.deleteImage(Uri.parse("content://photos/b.jpg")) }
    }

    // Lab 2026-11-06 (2026-11-06-explore-tok, step 26): the double-tap hint covered the landing.
    @Test
    @Requirement("REQ-TOK-GESTURE.05")
    fun `goBackToLanding drops the feed's first-run hint, which stays seen`() = runTest {
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2))
        viewModel.maybeShowFirstRunHint(FirstRunHint.DOUBLE_TAP_ZOOM)
        assertNotNull(viewModel.uiState.value.firstRunHint)

        viewModel.goBackToLanding()
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.firstRunHint)
        // Seen when shown, exactly like a dismissed hint: it does not come back on the next feed.
        assertTrue(FirstRunHint.DOUBLE_TAP_ZOOM.key in viewModel.uiState.value.seenFirstRunHints)
        coVerify(exactly = 1) { settingsRepository.markFirstRunHintSeen(FirstRunHint.DOUBLE_TAP_ZOOM) }
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        viewModel.maybeShowFirstRunHint(FirstRunHint.DOUBLE_TAP_ZOOM)
        assertNull(viewModel.uiState.value.firstRunHint)
    }

    @Test
    @Requirement("REQ-TOK-GESTURE.05")
    fun `opening another folder drops the previous folder's hint`() = runTest {
        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(
            proMode = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.RAW,
        )
        // Mostly JPEGs: the RAW filter hides most of the folder and the hint explains it.
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2), image("c.jpg", 3), image("z.raw", 4))
        assertEquals(FirstRunHint.FILTER_MISMATCH, viewModel.uiState.value.firstRunHint?.hint)

        every { imageRepository.discoverImages(any()) } returns
            flowOf(listOf(image("d.raw", 1), image("e.raw", 2)))
        viewModel.selectSourceFolder(Uri.parse("content://tree/raws"))
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.images.size)
        assertNull(viewModel.uiState.value.firstRunHint)
    }

    /**
     * F-TOK-086: a folder the filter hides entirely is explained by the landing ("3 hidden by
     * filter", Show all) on every visit; the one-off hint is neither shown nor used up there.
     */
    @Test
    @Requirement("REQ-TOK-FEATURE.04", "REQ-TOK-GESTURE.05")
    fun `a filter hiding every photo is told by the landing, every visit, and Show all lifts it`() = runTest {
        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(
            proMode = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.RAW,
        )
        val viewModel = loadFolder(image("a.jpg", 1), image("b.jpg", 2), image("c.jpg", 3))
        val state = viewModel.uiState.value
        assertTrue(state.images.isEmpty())
        assertEquals(com.phototok.domain.FileTypeFilter.RAW, state.filterHidingEveryPhoto)
        assertEquals(UiText.of(R.string.empty_hidden_by_filter, 3), state.emptyFolderMessage)
        assertNull("no one-off hint over the landing", state.firstRunHint)
        coVerify(exactly = 0) { settingsRepository.markFirstRunHintSeen(FirstRunHint.FILTER_MISMATCH) }

        // A second visit says the same.
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        advanceUntilIdle()
        assertEquals(UiText.of(R.string.empty_hidden_by_filter, 3), viewModel.uiState.value.emptyFolderMessage)

        coEvery { settingsRepository.setPhoneFileTypeFilter(any()) } answers {
            phoneSettingsFlow.value = phoneSettingsFlow.value.copy(fileTypeFilter = firstArg())
        }
        viewModel.showAllFormats()
        advanceUntilIdle()
        coVerify { settingsRepository.setPhoneFileTypeFilter(com.phototok.domain.FileTypeFilter.ALL) }
        assertEquals(3, viewModel.uiState.value.images.size)
        assertNull(viewModel.uiState.value.emptyFolderMessage)
        assertNull(viewModel.uiState.value.filterHidingEveryPhoto)
    }

    @Test
    @Requirement("REQ-TOK-FEATURE.04")
    fun `a truly empty folder still says it has no photos`() = runTest {
        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(
            proMode = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.RAW,
        )
        val viewModel = loadFolder()
        val state = viewModel.uiState.value
        assertNull(state.filterHidingEveryPhoto)
        assertEquals(R.string.empty_folder, (state.emptyFolderMessage as UiText.Res).id)
    }

    @Test
    @Requirement("REQ-TOK-GESTURE.05")
    fun `an unmounted card drops the feed's first-run hint`() = runTest {
        val monitor = com.phototok.data.source.VolumeMonitor()
        val viewModel = PhoneModeViewModel(
            imageRepository = imageRepository,
            settingsRepository = settingsRepository,
            appScope = CoroutineScope(testDispatcher),
            seenRepository = com.phototok.data.repository.SeenRepository(),
            favouritesRepository = com.phototok.data.repository.FavouritesRepository(),
            statsRepository = com.phototok.data.repository.StatsRepository(),
            volumeMonitor = monitor,
        )
        every { imageRepository.discoverImages(any()) } returns
            flowOf(listOf(image("a.jpg", 20), image("b.jpg", 10)))
        viewModel.selectSourceFolder(Uri.parse("content://com.android.externalstorage.documents/tree/1A2B-3C4D%3ADCIM"))
        viewModel.maybeShowFirstRunHint(FirstRunHint.TAP_HUD)
        assertNotNull(viewModel.uiState.value.firstRunHint)

        monitor.notifyVolumeUnmounted("1A2B-3C4D")
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.images.isEmpty())
        assertNull(viewModel.uiState.value.firstRunHint)
    }

    @Test
    @Requirement("REQ-TOK-GESTURE.05")
    fun `a gesture hint without a feed is neither shown nor marked seen`() = runTest {
        val viewModel = buildViewModel()

        viewModel.maybeShowFirstRunHint(FirstRunHint.TAP_HUD)

        assertNull(viewModel.uiState.value.firstRunHint)
        coVerify(exactly = 0) { settingsRepository.markFirstRunHintSeen(any()) }
    }

    @Test
    fun `dimension loading updates dimensions and regroups by orientation`() = runTest {
        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(
            sortByOrientation = true,
            randomizeOrder = false,
        )
        val img1 = ImageItem("content://photos/p.jpg", "p.jpg", 1, 100, "image/jpeg", 0, 0)
        val img2 = ImageItem("content://photos/l.jpg", "l.jpg", 1, 200, "image/jpeg", 0, 0)
        coEvery { imageRepository.getImageDimensions(Uri.parse(img1.uri)) } returns Pair(3000, 4000) // Portrait
        coEvery { imageRepository.getImageDimensions(Uri.parse(img2.uri)) } returns Pair(4000, 3000) // Landscape

        val viewModel = loadFolder(img1, img2)
        advanceUntilIdle()

        val images = viewModel.uiState.value.images
        assertEquals(2, images.size)
        // Landscape comes first when sortByOrientation is active
        assertEquals("l.jpg", images[0].fileName)
        assertEquals("p.jpg", images[1].fileName)
        assertEquals(4000, images[0].imageWidth)
        assertEquals(3000, images[0].imageHeight)
        assertEquals(1, viewModel.uiState.value.portraitSectionStart)
    }

    private fun unmeasured(name: String, modified: Long) = image(name, modified).copy(imageWidth = 0, imageHeight = 0)

    @Test
    fun `a dimension read that is cancelled by the restart is read again, not marked resolved`() = runTest {
        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(sortByOrientation = true, randomizeOrder = false)
        val a = unmeasured("a.jpg", 30)
        val b = unmeasured("b.jpg", 20)
        val gate = CompletableDeferred<Pair<Int, Int>>()
        var readsOfA = 0
        coEvery { imageRepository.getImageDimensions(Uri.parse(a.uri)) } coAnswers {
            if (readsOfA++ == 0) gate.await() else Pair(4000, 3000)
        }
        coEvery { imageRepository.getImageDimensions(Uri.parse(b.uri)) } returns Pair(4000, 3000)
        val finish = CompletableDeferred<Unit>()
        every { imageRepository.discoverImages(any()) } returns kotlinx.coroutines.flow.flow {
            emit(listOf(a, b))
            finish.await()
        }
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        advanceUntilIdle()
        assertEquals("the first read of a is still pending", 1, readsOfA)

        finish.complete(Unit) // the end of discovery restarts the dimension pass and cancels the pending read
        advanceUntilIdle()

        assertEquals("a was read again after the restart", 2, readsOfA)
        val images = viewModel.uiState.value.images
        assertEquals(listOf(4000, 4000), images.map { it.imageWidth })
    }

    @Test
    fun `the default feed opens no photo to measure it`() = runTest {
        val viewModel = loadFolder(unmeasured("a.jpg", 30), unmeasured("b.jpg", 20), unmeasured("c.jpg", 10))
        advanceUntilIdle()

        coVerify(exactly = 0) { imageRepository.getImageDimensions(any()) }
        assertEquals(3, viewModel.uiState.value.images.size)
    }

    @Test
    fun `the file details measure only the photo they show`() = runTest {
        coEvery { imageRepository.getImageDimensions(any()) } returns Pair(4000, 3000)
        val viewModel = loadFolder(unmeasured("a.jpg", 30), unmeasured("b.jpg", 20), unmeasured("c.jpg", 10))
        advanceUntilIdle()

        viewModel.loadDimensionsOfCurrent()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(4000, state.images[state.currentIndex].imageWidth)
        assertEquals(listOf(4000, 0, 0), state.images.map { it.imageWidth })
        coVerify(exactly = 1) { imageRepository.getImageDimensions(any()) }
    }

    @Test
    fun `turning landscape first on measures the folder then`() = runTest {
        coEvery { imageRepository.getImageDimensions(any()) } returns Pair(4000, 3000)
        val viewModel = loadFolder(unmeasured("a.jpg", 30), unmeasured("b.jpg", 20))
        advanceUntilIdle()
        coVerify(exactly = 0) { imageRepository.getImageDimensions(any()) }

        phoneSettingsFlow.value = phoneSettingsFlow.value.copy(sortByOrientation = true)
        advanceUntilIdle()

        coVerify(exactly = 2) { imageRepository.getImageDimensions(any()) }
        assertEquals(listOf(4000, 4000), viewModel.uiState.value.images.map { it.imageWidth })
    }

    @Test
    fun `switching folders mid-walk stops the old walk from adding to the feed`() = runTest {
        val folderA = MutableSharedFlow<List<ImageItem>>(extraBufferCapacity = 8)
        val folderB = MutableSharedFlow<List<ImageItem>>(extraBufferCapacity = 8)
        every { imageRepository.discoverImages(match { it.toString() == "content://tree/a" }) } returns folderA
        every { imageRepository.discoverImages(match { it.toString() == "content://tree/b" }) } returns folderB
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/a"))
        folderA.tryEmit(listOf(image("a1.jpg", 30)))
        assertEquals(listOf("a1.jpg"), viewModel.uiState.value.images.map { it.fileName })
        assertTrue("folder A is still being walked", viewModel.uiState.value.isDiscovering)

        viewModel.selectSourceFolder(Uri.parse("content://tree/b"))
        folderB.tryEmit(listOf(image("b1.jpg", 20)))
        // The old walk finds more files after the switch: none of them may reach the feed.
        folderA.tryEmit(listOf(image("a1.jpg", 30), image("a2.jpg", 10)))
        folderB.tryEmit(listOf(image("b1.jpg", 20), image("b2.jpg", 5)))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("b1.jpg", "b2.jpg"), state.images.map { it.fileName })
        assertEquals(listOf("b1.jpg", "b2.jpg"), state.allImages.map { it.fileName })
        assertEquals("content://tree/b", state.sourceFolderUri)
        assertEquals("the old walk has no collector left", 0, folderA.subscriptionCount.value)
    }

    @Test
    fun `scrolling through feed does not finalize pending delete`() = runTest {
        val viewModel = loadFolder(image("a.jpg", 3), image("b.jpg", 2), image("c.jpg", 1))

        viewModel.requestDelete()
        assertNotNull(viewModel.uiState.value.pendingDelete)

        // Navigate to remaining photos
        viewModel.navigateToImage(1)
        advanceUntilIdle()

        // Pending delete must remain available across scrolls
        assertNotNull("pending delete must not be finalized by vertical scroll", viewModel.uiState.value.pendingDelete)
    }

    @Test
    fun `empty folder sets emptyFolderMessage and selecting new folder clears it`() = runTest {
        val viewModel = loadFolder()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.images.isEmpty())
        assertNotNull(state.emptyFolderMessage)
        assertTrue(state.emptyFolderMessage is UiText.Res && (state.emptyFolderMessage as UiText.Res).id == R.string.empty_folder)

        // Selecting a folder with photos clears the emptyFolderMessage
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(image("photo.jpg", 1)))
        viewModel.selectSourceFolder(Uri.parse("content://tree/new_photos"))
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.emptyFolderMessage)
    }

    @Test
    fun `gesture tutorial fires when app was not used for 7 days`() = runTest {
        val now = System.currentTimeMillis()
        gestureTutorialTsFlow.value = now - 14 * 24 * 60 * 60 * 1000L // dismissed 2 weeks ago
        lastAppUsedTsFlow.value = now - 8 * 24 * 60 * 60 * 1000L // last used 8 days ago (> 7 days)

        val viewModel = loadFolder(image("a.jpg", 1))
        advanceUntilIdle()

        assertTrue("tutorial should fire after 7 days of inactivity", viewModel.uiState.value.showGestureTutorial)
    }

    @Test
    fun `gesture tutorial does not fire when app was used recently`() = runTest {
        val now = System.currentTimeMillis()
        gestureTutorialTsFlow.value = now - 14 * 24 * 60 * 60 * 1000L // dismissed 2 weeks ago
        lastAppUsedTsFlow.value = now - 2 * 24 * 60 * 60 * 1000L // last used 2 days ago (< 7 days)

        val viewModel = loadFolder(image("a.jpg", 1))
        advanceUntilIdle()

        assertFalse("tutorial should NOT fire for active user", viewModel.uiState.value.showGestureTutorial)
    }

    @Test
    fun `selectCameraFolder opens directly when permission exists`() = runTest {
        coEvery { imageRepository.prepareSourceFolder(match { it.toString().contains("DCIM") }) } returns "Camera"
        var pickerLaunched = false
        val viewModel = buildViewModel()

        viewModel.selectCameraFolder { pickerLaunched = true }
        advanceUntilIdle()

        assertFalse(pickerLaunched)
        assertTrue(viewModel.uiState.value.sourceFolderUri?.contains("DCIM") == true)
    }

    @Test
    fun `selectCameraFolder launches fallback picker when permission not yet granted`() = runTest {
        coEvery { imageRepository.prepareSourceFolder(match { it.toString().contains("DCIM") }) } returns null
        var pickerLaunched = false
        var launchedUri: Uri? = null
        val viewModel = buildViewModel()

        viewModel.selectCameraFolder { uri ->
            pickerLaunched = true
            launchedUri = uri
        }
        advanceUntilIdle()

        assertTrue(pickerLaunched)
        assertNotNull(launchedUri)
        assertTrue(launchedUri.toString().contains("DCIM"))
    }

    @Test
    fun `selectCameraFolder opens the picker on the camera folder as a document URI`() = runTest {
        coEvery { imageRepository.prepareSourceFolder(any()) } returns null
        var launchedUri: Uri? = null
        val viewModel = buildViewModel()

        viewModel.selectCameraFolder { launchedUri = it }
        advanceUntilIdle()

        // A bare tree URI is ignored as EXTRA_INITIAL_URI and the picker reopens its last location.
        val uri = requireNotNull(launchedUri)
        assertEquals("com.android.externalstorage.documents", uri.authority)
        assertEquals(listOf("document", "primary:DCIM/Camera"), uri.pathSegments)
    }

    @Test
    fun `selectCameraFolder checks the grant on the camera tree URI`() = runTest {
        val checked = mutableListOf<Uri>()
        coEvery { imageRepository.prepareSourceFolder(capture(checked)) } returns null
        val viewModel = buildViewModel()

        viewModel.selectCameraFolder { }
        advanceUntilIdle()

        assertEquals(listOf("tree", "primary:DCIM/Camera"), checked.single().pathSegments)
    }

    @Test
    fun `selectRemovableVolume opens the picker on the card's DCIM as a document URI`() = runTest {
        coEvery { imageRepository.prepareSourceFolder(any()) } returns null
        var launchedUri: Uri? = null
        val viewModel = buildViewModel()
        val card = ExternalVolume(
            description = "SD card",
            path = "/storage/1234-ABCD",
            isRemovable = true,
            isPrimary = false,
            uuid = "1234-ABCD",
        )

        viewModel.selectRemovableVolume(card) { launchedUri = it }
        advanceUntilIdle()

        assertEquals(listOf("document", "1234-ABCD:DCIM"), requireNotNull(launchedUri).pathSegments)
    }

    @Test
    fun `a partial move keeps the photo in the feed and says the original could not be removed`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        coEvery {
            imageRepository.moveImageDetailed(any(), any(), any(), any())
        } answers {
            FileOperationResult.partial(
                sourceUri = firstArg<Uri>().toString(),
                destinationUri = "content://tree/photos/Selection/a.jpg",
            )
        }
        val viewModel = loadFolder(image("a.jpg", 2), image("b.jpg", 1))

        viewModel.addToCollection()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("a.jpg", "b.jpg"), state.images.map { it.fileName })
        assertEquals(
            UiText.of(R.string.error_move_partial, UiText.raw(PhotoFolders.SELECTION)),
            state.lastActionFeedback?.message,
        )
        assertTrue(state.lastActionFeedback?.isError == true)
    }

    @Test
    fun `a bundle move with one partial member restores only the member that stayed behind`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(
            collectionAction = CollectionAction.MOVE,
            moveRelatedFiles = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.ALL,
        )
        val jpg = image("IMG_001.jpg", 30)
        val arw = image("IMG_001.arw", 20)
        val other = image("IMG_002.jpg", 10)
        coEvery {
            imageRepository.moveImageDetailed(match { it.toString() == jpg.uri }, any(), any(), any())
        } returns FileOperationResult.success(jpg.uri, "content://tree/photos/Selection/IMG_001.jpg")
        coEvery {
            imageRepository.moveImageDetailed(match { it.toString() == arw.uri }, any(), any(), any())
        } returns FileOperationResult.partial(arw.uri, "content://tree/photos/Selection/IMG_001.arw")
        val viewModel = loadFolder(jpg, arw, other)

        viewModel.addToCollection()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("IMG_001.arw", "IMG_002.jpg"), state.images.map { it.fileName })
        assertEquals(listOf("IMG_001.arw", "IMG_002.jpg"), state.allImages.map { it.fileName })
        assertTrue(state.lastActionFeedback?.isError == true)
    }

    @Test
    fun `requestDelete with moveRelatedFiles removes sibling from visible feed under ALL filter and revert restores both`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(
            moveRelatedFiles = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.ALL,
        )
        val jpg = image("IMG_001.jpg", 30)
        val arw = image("IMG_001.arw", 20)
        val other = image("IMG_002.jpg", 10)
        val viewModel = loadFolder(jpg, arw, other)

        assertEquals(listOf("IMG_001.jpg", "IMG_001.arw", "IMG_002.jpg"), viewModel.uiState.value.images.map { it.fileName })

        viewModel.requestDelete()

        assertEquals(listOf("IMG_002.jpg"), viewModel.uiState.value.images.map { it.fileName })
        assertEquals(listOf("IMG_002.jpg"), viewModel.uiState.value.allImages.map { it.fileName })
        assertEquals(0, viewModel.uiState.value.currentIndex)

        viewModel.revertDelete()

        assertEquals(listOf("IMG_001.jpg", "IMG_001.arw", "IMG_002.jpg"), viewModel.uiState.value.images.map { it.fileName })
        assertEquals(listOf("IMG_001.jpg", "IMG_001.arw", "IMG_002.jpg"), viewModel.uiState.value.allImages.map { it.fileName })
        assertEquals(0, viewModel.uiState.value.currentIndex)
    }

    private fun shot(name: String, parent: String, vararg sidecarNames: String) = image(name, 10).copy(
        uri = "$parent/$name",
        parentUri = parent,
        sidecars = sidecarNames.map { image(it, 0).copy(uri = "$parent/$it", parentUri = parent, mimeType = null) },
    )

    @Test
    fun `a linked delete takes derivatives and sidecars, journals them and revert brings back only photos`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(
            moveRelatedFiles = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.ALL,
        )
        val p = "content://tree/photos"
        val xmps = arrayOf("IMG_1.xmp", "IMG_1.CR3.xmp")
        val raw = shot("IMG_1.CR3", p, *xmps).copy(lastModified = 30)
        val edit = shot("IMG_1-Edit.tif", p, *xmps).copy(lastModified = 20)
        val other = shot("IMG_2.CR3", p).copy(lastModified = 10)
        coEvery { imageRepository.deleteImage(any()) } returns true
        val viewModel = loadFolder(raw, edit, other)

        viewModel.requestDelete()

        assertEquals(listOf("IMG_2.CR3"), viewModel.uiState.value.images.map { it.fileName })
        val journaled = slot<Set<String>>()
        coVerify { settingsRepository.setPersistedPendingDeleteUris(capture(journaled)) }
        assertEquals(
            setOf("IMG_1.CR3", "IMG_1-Edit.tif", "IMG_1.xmp", "IMG_1.CR3.xmp").map { "$p/$it" }.toSet(),
            journaled.captured,
        )

        viewModel.revertDelete()

        val state = viewModel.uiState.value
        assertEquals(listOf("IMG_1.CR3", "IMG_1-Edit.tif", "IMG_2.CR3"), state.images.map { it.fileName })
        assertEquals(listOf("IMG_1.CR3", "IMG_1-Edit.tif", "IMG_2.CR3"), state.allImages.map { it.fileName })
        coVerify(exactly = 0) { imageRepository.deleteImage(any()) }

        viewModel.requestDelete()
        viewModel.finalizePendingDelete()
        advanceUntilIdle()

        for (name in listOf("IMG_1.CR3", "IMG_1-Edit.tif", "IMG_1.xmp", "IMG_1.CR3.xmp")) {
            coVerify(exactly = 1) { imageRepository.deleteImage(Uri.parse("$p/$name")) }
        }
        coVerify(exactly = 0) { imageRepository.deleteImage(Uri.parse("$p/IMG_2.CR3")) }
    }

    @Test
    fun `swiping a derivative left deletes only that file and its own sidecars, never the original`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(
            moveRelatedFiles = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.ALL,
        )
        val p = "content://tree/photos"
        val xmps = arrayOf("IMG_1.xmp", "IMG_1.CR3.xmp", "IMG_1-Edit.xmp", "IMG_1-Edit.tif.xmp")
        val edit = shot("IMG_1-Edit.tif", p, *xmps).copy(lastModified = 40)
        val raw = shot("IMG_1.CR3", p, *xmps).copy(lastModified = 30)
        val jpg = shot("IMG_1.JPG", p, *xmps).copy(lastModified = 20)
        val other = shot("IMG_2.CR3", p).copy(lastModified = 10)
        coEvery { imageRepository.deleteImage(any()) } returns true
        val viewModel = loadFolder(edit, raw, jpg, other)
        assertEquals("IMG_1-Edit.tif", viewModel.uiState.value.images[viewModel.uiState.value.currentIndex].fileName)

        viewModel.requestDelete()
        val journaled = slot<Set<String>>()
        coVerify { settingsRepository.setPersistedPendingDeleteUris(capture(journaled)) }
        assertEquals(
            setOf("IMG_1-Edit.tif", "IMG_1-Edit.xmp", "IMG_1-Edit.tif.xmp").map { "$p/$it" }.toSet(),
            journaled.captured,
        )
        viewModel.finalizePendingDelete()
        advanceUntilIdle()

        for (name in listOf("IMG_1-Edit.tif", "IMG_1-Edit.xmp", "IMG_1-Edit.tif.xmp")) {
            coVerify(exactly = 1) { imageRepository.deleteImage(Uri.parse("$p/$name")) }
        }
        for (name in listOf("IMG_1.CR3", "IMG_1.JPG", "IMG_1.xmp", "IMG_1.CR3.xmp", "IMG_2.CR3")) {
            coVerify(exactly = 0) { imageRepository.deleteImage(Uri.parse("$p/$name")) }
        }
        assertEquals(listOf("IMG_1.CR3", "IMG_1.JPG", "IMG_2.CR3"), viewModel.uiState.value.allImages.map { it.fileName })
    }

    @Test
    fun `a linked move takes the sidecars too and sidecars never enter the feed`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(
            collectionAction = CollectionAction.MOVE,
            moveRelatedFiles = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.ALL,
        )
        val p = "content://tree/photos"
        val raw = shot("IMG_1.CR3", p, "IMG_1.xmp")
        val jpg = shot("IMG_1.JPG", p, "IMG_1.xmp")
        val other = shot("IMG_2.CR3", p)
        coEvery { imageRepository.moveImageDetailed(any(), any(), any(), any()) } coAnswers {
            FileOperationResult.success(firstArg<Uri>().toString(), "content://tree/photos/Selection/x")
        }
        val viewModel = loadFolder(raw, jpg, other)

        viewModel.addToCollection()
        advanceUntilIdle()

        assertEquals(listOf("IMG_2.CR3"), viewModel.uiState.value.images.map { it.fileName })
        assertTrue(viewModel.uiState.value.allImages.none { it.fileName.endsWith(".xmp") })
        for (name in listOf("IMG_1.CR3", "IMG_1.JPG", "IMG_1.xmp")) {
            coVerify(exactly = 1) { imageRepository.moveImageDetailed(Uri.parse("$p/$name"), any(), any(), any()) }
        }
        coVerify(exactly = 0) { imageRepository.moveImageDetailed(Uri.parse("$p/IMG_2.CR3"), any(), any(), any()) }
    }

    @Test
    fun `a multi-file shot moves through the bundle seam and a single file per file`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(
            collectionAction = CollectionAction.MOVE,
            moveRelatedFiles = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.ALL,
        )
        val p = "content://tree/photos"
        val raw = shot("IMG_1.CR3", p, "IMG_1.xmp").copy(lastModified = 30)
        val lone = shot("IMG_2.CR3", p).copy(lastModified = 10)
        coEvery { imageRepository.moveImageDetailed(any(), any(), any(), any()) } coAnswers {
            FileOperationResult.success(firstArg<Uri>().toString(), "content://tree/photos/Selection/x")
        }
        coEvery { imageRepository.transferBundleDetailed(any(), any(), any(), any(), any()) } coAnswers {
            firstArg<List<Uri>>().map { FileOperationResult.success(it.toString(), "content://tree/photos/Selection/x") }
        }
        val viewModel = loadFolder(raw, lone)

        viewModel.addToCollection()
        advanceUntilIdle()

        coVerify(exactly = 1) {
            imageRepository.transferBundleDetailed(
                listOf(Uri.parse("$p/IMG_1.CR3"), Uri.parse("$p/IMG_1.xmp")), any(), any(), any(), true,
            )
        }
        coVerify(exactly = 0) { imageRepository.moveImageDetailed(Uri.parse("$p/IMG_1.CR3"), any(), any(), any()) }

        viewModel.addToCollection()
        advanceUntilIdle()

        coVerify(exactly = 1) { imageRepository.moveImageDetailed(Uri.parse("$p/IMG_2.CR3"), any(), any(), any()) }
        coVerify(exactly = 1) { imageRepository.transferBundleDetailed(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a partial bundle result puts back only the member still in the source`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(
            collectionAction = CollectionAction.MOVE,
            moveRelatedFiles = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.ALL,
        )
        val p = "content://tree/photos"
        val raw = shot("IMG_1.CR3", p, "IMG_1.xmp").copy(lastModified = 30)
        val jpg = shot("IMG_1.JPG", p, "IMG_1.xmp").copy(lastModified = 20)
        val other = shot("IMG_2.CR3", p).copy(lastModified = 10)
        coEvery { imageRepository.transferBundleDetailed(any(), any(), any(), any(), any()) } returns listOf(
            FileOperationResult.success(raw.uri, "d1"),
            FileOperationResult.partial(jpg.uri, "d2"),
            FileOperationResult.success("$p/IMG_1.xmp", "d3"),
        )
        val viewModel = loadFolder(raw, jpg, other)

        viewModel.addToCollection()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("IMG_1.JPG", "IMG_2.CR3"), state.images.map { it.fileName })
        assertTrue(state.allImages.none { it.fileName.endsWith(".xmp") })
        assertTrue(state.lastActionFeedback?.isError == true)
    }

    @Test
    fun `a bundle whose later member failed keeps the moved member out of the feed and reports it (B-SAF-1)`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(
            collectionAction = CollectionAction.MOVE,
            moveRelatedFiles = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.ALL,
        )
        val p = "content://tree/photos"
        val raw = shot("IMG_1.CR3", p, "IMG_1.xmp").copy(lastModified = 30)
        val jpg = shot("IMG_1.JPG", p, "IMG_1.xmp").copy(lastModified = 20)
        val other = shot("IMG_2.CR3", p).copy(lastModified = 10)
        coEvery { imageRepository.transferBundleDetailed(any(), any(), any(), any(), any()) } returns listOf(
            FileOperationResult.success(raw.uri, "d1"),
            FileOperationResult.failure(jpg.uri, "Simulated provider failure"),
            FileOperationResult.failure("$p/IMG_1.xmp", "Simulated provider failure"),
        )
        val viewModel = loadFolder(raw, jpg, other)

        viewModel.addToCollection()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("IMG_1.JPG", "IMG_2.CR3"), state.images.map { it.fileName })
        val feedback = state.lastActionFeedback
        assertTrue(feedback?.isError == true)
        assertEquals(
            UiText.of(R.string.error_moved_some, 1, 3, UiText.raw(PhotoFolders.SELECTION)),
            feedback?.message,
        )
    }

    @Test
    fun `a linked delete never reaches into a sibling folder with the same stem`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(
            moveRelatedFiles = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.ALL,
        )
        val a = shot("IMG_1.CR3", "content://tree/photos/a", "IMG_1.xmp").copy(lastModified = 20)
        val b = shot("IMG_1.CR3", "content://tree/photos/b", "IMG_1.xmp").copy(lastModified = 10)
        coEvery { imageRepository.deleteImage(any()) } returns true
        val viewModel = loadFolder(a, b)

        viewModel.requestDelete()
        viewModel.finalizePendingDelete()
        advanceUntilIdle()

        assertEquals(listOf(b.uri), viewModel.uiState.value.images.map { it.uri })
        coVerify(exactly = 1) { imageRepository.deleteImage(Uri.parse(a.uri)) }
        coVerify(exactly = 1) { imageRepository.deleteImage(Uri.parse("content://tree/photos/a/IMG_1.xmp")) }
        coVerify(exactly = 0) { imageRepository.deleteImage(Uri.parse(b.uri)) }
        coVerify(exactly = 0) { imageRepository.deleteImage(Uri.parse("content://tree/photos/b/IMG_1.xmp")) }
    }

    @Test
    fun `finalizePendingDelete restores photo and reports error when deleteImage returns false`() = runTest {
        coEvery { imageRepository.deleteImage(any()) } returns false
        val viewModel = loadFolder(image("a.jpg", 20), image("b.jpg", 10))

        viewModel.requestDelete()
        assertEquals(listOf("b.jpg"), viewModel.uiState.value.images.map { it.fileName })

        viewModel.finalizePendingDelete()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("a.jpg", "b.jpg"), state.images.map { it.fileName })
        assertEquals(listOf("a.jpg", "b.jpg"), state.allImages.map { it.fileName })
        assertTrue(state.lastActionFeedback?.isError == true)
        assertEquals(UiText.of(R.string.error_delete_one, "a.jpg"), state.lastActionFeedback?.message)
    }

    @Test
    fun `finalizePendingDelete restores photo and reports cause when deleteImage throws`() = runTest {
        coEvery { imageRepository.deleteImage(any()) } throws SecurityException("read-only SD card")
        val viewModel = loadFolder(image("a.jpg", 20), image("b.jpg", 10))

        viewModel.requestDelete()
        viewModel.finalizePendingDelete()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("a.jpg", "b.jpg"), state.images.map { it.fileName })
        assertTrue(state.lastActionFeedback?.isError == true)
        assertEquals(UiText.of(R.string.error_delete_one, "a.jpg"), state.lastActionFeedback?.message)
    }

    @Test
    fun `finalizePendingDelete on partial linked delete failure restores only failed sibling and reports partial error`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(
            moveRelatedFiles = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.ALL,
        )
        val jpg = image("IMG_001.jpg", 30)
        val arw = image("IMG_001.arw", 20)
        val other = image("IMG_002.jpg", 10)
        coEvery { imageRepository.deleteImage(Uri.parse(jpg.uri)) } returns true
        coEvery { imageRepository.deleteImage(Uri.parse(arw.uri)) } returns false

        val viewModel = loadFolder(jpg, arw, other)
        viewModel.requestDelete()
        viewModel.finalizePendingDelete()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("IMG_001.arw", "IMG_002.jpg"), state.images.map { it.fileName })
        assertEquals(listOf("IMG_001.arw", "IMG_002.jpg"), state.allImages.map { it.fileName })
        assertTrue(state.lastActionFeedback?.isError == true)
        assertEquals(UiText.of(R.string.error_delete_some, 1, 2), state.lastActionFeedback?.message)
    }

    @Test
    fun `a failed delete commit after the folder changed reports the error and leaves the new feed alone`() = runTest {
        val gate = CompletableDeferred<Boolean>()
        coEvery { imageRepository.deleteImage(any()) } coAnswers { gate.await() }
        val viewModel = loadFolder(image("a.jpg", 20), image("b.jpg", 10))

        viewModel.requestDelete()
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(image("x.jpg", 5)))
        viewModel.selectSourceFolder(Uri.parse("content://tree/other"))
        advanceUntilIdle()

        gate.complete(false)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("x.jpg"), state.images.map { it.fileName })
        assertEquals(listOf("x.jpg"), state.allImages.map { it.fileName })
        assertTrue(state.lastActionFeedback?.isError == true)
        assertEquals(UiText.of(R.string.error_delete_one, "a.jpg"), state.lastActionFeedback?.message)
    }

    @Test
    fun `a move that fails after the folder switched does not put the photo into the new feed`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        val gate = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.moveImageDetailed(any(), any(), any(), any()) } coAnswers { gate.await() }
        val viewModel = loadFolder(image("a.jpg", 20), image("b.jpg", 10))

        viewModel.addToCollection()
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(image("x.jpg", 5)))
        viewModel.selectSourceFolder(Uri.parse("content://tree/other"))
        advanceUntilIdle()

        gate.complete(FileOperationResult.failure("content://photos/a.jpg", null))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("x.jpg"), state.images.map { it.fileName })
        assertEquals(listOf("x.jpg"), state.allImages.map { it.fileName })
        assertTrue("the outcome of the user's action is still reported", state.lastActionFeedback?.isError == true)
    }

    @Test
    fun `a move that throws after the folder switched does not put the photo into the new feed`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        val gate = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.moveImageDetailed(any(), any(), any(), any()) } coAnswers {
            gate.await()
            throw IllegalStateException("boom")
        }
        val viewModel = loadFolder(image("a.jpg", 20), image("b.jpg", 10))

        viewModel.addToCollection()
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(image("x.jpg", 5)))
        viewModel.selectSourceFolder(Uri.parse("content://tree/other"))
        advanceUntilIdle()

        gate.complete(FileOperationResult.failure("content://photos/a.jpg", null))
        advanceUntilIdle()

        assertEquals(listOf("x.jpg"), viewModel.uiState.value.images.map { it.fileName })
        assertTrue(viewModel.uiState.value.lastActionFeedback?.isError == true)
    }

    @Test
    fun `a move that fails after the card was unmounted does not repopulate the feed`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        val gate = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.moveImageDetailed(any(), any(), any(), any()) } coAnswers { gate.await() }
        val monitor = com.phototok.data.source.VolumeMonitor()
        val viewModel = PhoneModeViewModel(
            imageRepository = imageRepository,
            settingsRepository = settingsRepository,
            appScope = CoroutineScope(testDispatcher),
            seenRepository = com.phototok.data.repository.SeenRepository(),
            favouritesRepository = com.phototok.data.repository.FavouritesRepository(),
            statsRepository = com.phototok.data.repository.StatsRepository(),
            volumeMonitor = monitor,
        )
        every { imageRepository.discoverImages(any()) } returns
            flowOf(listOf(image("a.jpg", 20), image("b.jpg", 10)))
        viewModel.selectSourceFolder(Uri.parse("content://com.android.externalstorage.documents/tree/1A2B-3C4D%3ADCIM"))
        assertEquals(2, viewModel.uiState.value.images.size)

        viewModel.addToCollection()
        monitor.notifyVolumeUnmounted("1A2B-3C4D")
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.images.isEmpty())

        gate.complete(FileOperationResult.failure("content://photos/a.jpg", null))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.images.isEmpty())
        assertTrue(viewModel.uiState.value.allImages.isEmpty())
    }

    @Test
    fun `a move that fails in the same folder still puts the photo back after a late result`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        val gate = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.moveImageDetailed(any(), any(), any(), any()) } coAnswers { gate.await() }
        val viewModel = loadFolder(image("a.jpg", 20), image("b.jpg", 10))

        viewModel.addToCollection()
        assertEquals(listOf("b.jpg"), viewModel.uiState.value.images.map { it.fileName })

        gate.complete(FileOperationResult.failure("content://photos/a.jpg", null))
        advanceUntilIdle()

        assertEquals(listOf("a.jpg", "b.jpg"), viewModel.uiState.value.images.map { it.fileName })
    }

    @Test
    fun `a card clear finishing after the folder switched leaves the new feed alone but the deletions stand`() = runTest {
        val gate = CompletableDeferred<Boolean>()
        coEvery { imageRepository.deleteImage(any()) } coAnswers { gate.await() }
        val viewModel = loadFolder(image("a.jpg", 20), image("b.jpg", 10))

        viewModel.confirmClearEntireCard()
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(image("x.jpg", 5)))
        viewModel.selectSourceFolder(Uri.parse("content://tree/other"))
        advanceUntilIdle()

        gate.complete(true)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("x.jpg"), state.images.map { it.fileName })
        assertEquals(listOf("x.jpg"), state.allImages.map { it.fileName })
        assertFalse(state.cardClearComplete)
        assertNull(state.emptyFolderMessage)
        assertEquals(0, state.cardClearStep)
        coVerify(exactly = 1) { imageRepository.deleteImage(match { it.toString() == "content://photos/a.jpg" }) }
        coVerify(exactly = 1) { imageRepository.deleteImage(match { it.toString() == "content://photos/b.jpg" }) }
    }

    @Test
    fun `delete all waits for discovery and deletes nothing while the card is still being read`() = runTest {
        val gate = CompletableDeferred<Unit>()
        every { imageRepository.discoverImages(any()) } returns kotlinx.coroutines.flow.flow {
            emit(listOf(image("a.jpg", 20), image("b.jpg", 10)))
            gate.await()
            emit(listOf(image("a.jpg", 20), image("b.jpg", 10), image("c.jpg", 5)))
        }
        coEvery { imageRepository.deleteImage(any()) } returns true
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        advanceUntilIdle()
        assertTrue("the scan is still running", viewModel.uiState.value.isDiscovering)
        assertFalse("Delete all is not offered mid-scan", viewModel.uiState.value.cardClearReady)

        viewModel.confirmClearEntireCard()
        advanceUntilIdle()

        coVerify(exactly = 0) { imageRepository.deleteImage(any()) }
        assertEquals(listOf("a.jpg", "b.jpg"), viewModel.uiState.value.allImages.map { it.fileName })
        assertFalse(viewModel.uiState.value.cardClearComplete)

        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.cardClearReady)
        assertEquals(3, viewModel.uiState.value.cardClearFileCount)
    }

    @Test
    fun `delete all counts every file it deletes, hidden companions and sidecars included`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(fileTypeFilter = com.phototok.domain.FileTypeFilter.ONE_PER_SHOT)
        val p = "content://tree/photos"
        val a = shot("IMG_1.JPG", p, "IMG_1.xmp").copy(lastModified = 30)
        val aRaw = shot("IMG_1.CR3", p, "IMG_1.xmp").copy(lastModified = 30)
        val b = shot("IMG_2.JPG", p).copy(lastModified = 20)
        val bRaw = shot("IMG_2.CR3", p).copy(lastModified = 20)
        coEvery { imageRepository.deleteImage(any()) } returns true
        val viewModel = loadFolder(a, aRaw, b, bRaw)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("two cards in the feed", 2, state.images.size)
        assertEquals("the dialog counts the five files that go", 5, state.cardClearFileCount)

        viewModel.confirmClearEntireCard()
        advanceUntilIdle()

        for (f in listOf(a, aRaw, b, bRaw)) coVerify(exactly = 1) { imageRepository.deleteImage(Uri.parse(f.uri)) }
        coVerify(exactly = 1) { imageRepository.deleteImage(Uri.parse("$p/IMG_1.xmp")) }
        assertTrue(viewModel.uiState.value.cardClearComplete)
        assertTrue(viewModel.uiState.value.allImages.isEmpty())
    }

    @Test
    fun `delete all that leaves files behind does not claim the card is cleared`() = runTest {
        val a = image("a.jpg", 20)
        val b = image("b.jpg", 10)
        coEvery { imageRepository.deleteImage(Uri.parse(a.uri)) } returns true
        coEvery { imageRepository.deleteImage(Uri.parse(b.uri)) } returns false
        val viewModel = loadFolder(a, b)

        viewModel.confirmClearEntireCard()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.cardClearComplete)
        assertNull(state.emptyFolderMessage)
        assertEquals("only the file still on the card stays in the feed", listOf("b.jpg"), state.images.map { it.fileName })
        assertEquals(listOf("b.jpg"), state.allImages.map { it.fileName })
        assertTrue(state.lastActionFeedback?.isError == true)
        assertEquals(UiText.of(R.string.error_delete_some, 1, 2), state.lastActionFeedback?.message)
    }

    @Test
    fun `Delete all reports its progress and Cancel after file 3 of 10 leaves 7 files and the card not cleared`() = runTest {
        val images = (1..10).map { image("f$it.jpg", 100L - it) }
        val onDisk = images.map { it.uri }.toMutableSet()
        val gates = List(10) { CompletableDeferred<Boolean>() }
        var calls = 0
        coEvery { imageRepository.deleteImage(any()) } coAnswers {
            val ok = gates[calls++].await()
            if (ok) onDisk.remove(firstArg<Uri>().toString())
            ok
        }
        val viewModel = loadFolder(*images.toTypedArray())
        advanceUntilIdle()

        viewModel.confirmClearEntireCard()
        runCurrent()
        assertEquals(3, viewModel.uiState.value.cardClearStep)
        assertEquals(CardClearProgress(done = 0, total = 10), viewModel.uiState.value.cardClearProgress)
        gates[0].complete(true)
        runCurrent()
        gates[1].complete(true)
        runCurrent()
        assertEquals(2, viewModel.uiState.value.cardClearProgress?.done)
        assertEquals("the feed is changed once, at the end", 10, viewModel.uiState.value.allImages.size)

        // File 3 is being deleted when Cancel is pressed: it finishes, file 4 never starts.
        viewModel.cancelClearEntireCard()
        assertEquals(true, viewModel.uiState.value.cardClearProgress?.cancelling)
        gates[2].complete(true)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        coVerify(exactly = 3) { imageRepository.deleteImage(any()) }
        assertEquals(7, onDisk.size)
        assertEquals(7, state.allImages.size)
        assertNull(state.cardClearProgress)
        assertEquals(0, state.cardClearStep)
        assertFalse("a cancelled run did not clear the card", state.cardClearComplete)
        assertNull(state.emptyFolderMessage)
        assertEquals(UiText.of(R.string.snackbar_deleted_left, 3, 7), state.lastActionFeedback?.message)
        assertFalse("a cancel is the user's choice, not an error", state.lastActionFeedback?.isError == true)
        assertEquals("Delete all can run again on what is left", 7, state.cardClearFileCount)
        assertTrue(state.cardClearReady)
    }

    @Test
    fun `Cancel when Delete all is not running does nothing`() = runTest {
        coEvery { imageRepository.deleteImage(any()) } returns true
        val viewModel = loadFolder(image("a.jpg", 2), image("b.jpg", 1))
        advanceUntilIdle()

        viewModel.cancelClearEntireCard()
        assertNull(viewModel.uiState.value.cardClearProgress)
        viewModel.confirmClearEntireCard()
        advanceUntilIdle()

        coVerify(exactly = 2) { imageRepository.deleteImage(any()) }
        assertTrue(viewModel.uiState.value.cardClearComplete)
        assertEquals(UiText.of(R.string.snackbar_deleted_count, 2), viewModel.uiState.value.lastActionFeedback?.message)
    }

    @Test
    fun `a second Delete all while one runs starts nothing`() = runTest {
        val gate = CompletableDeferred<Boolean>()
        coEvery { imageRepository.deleteImage(any()) } coAnswers { gate.await() }
        val viewModel = loadFolder(image("a.jpg", 2), image("b.jpg", 1))
        advanceUntilIdle()

        viewModel.confirmClearEntireCard()
        viewModel.confirmClearEntireCard()
        gate.complete(true)
        advanceUntilIdle()

        coVerify(exactly = 1) { imageRepository.deleteImage(Uri.parse("content://photos/a.jpg")) }
        coVerify(exactly = 1) { imageRepository.deleteImage(Uri.parse("content://photos/b.jpg")) }
        assertTrue(viewModel.uiState.value.cardClearComplete)
    }

    @Test
    fun `a photo's sidecar goes just before it, and one deleted before a cancel is not counted again`() = runTest {
        val p = "content://tree/photos"
        val a = shot("IMG_1.JPG", p, "IMG_1.xmp").copy(lastModified = 30)
        val b = shot("IMG_2.JPG", p).copy(lastModified = 20)
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(a, b))
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse(p))
        advanceUntilIdle()
        assertEquals(
            listOf("$p/IMG_1.xmp", "$p/IMG_1.JPG", "$p/IMG_2.JPG"),
            viewModel.uiState.value.cardClearTargets.map { it.uri },
        )
        coEvery { imageRepository.deleteImage(any()) } coAnswers {
            // Cancel while the sidecar is being deleted: the photo stays, without its sidecar.
            viewModel.cancelClearEntireCard()
            true
        }

        viewModel.confirmClearEntireCard()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        coVerify(exactly = 1) { imageRepository.deleteImage(Uri.parse("$p/IMG_1.xmp")) }
        assertEquals(listOf("IMG_1.JPG", "IMG_2.JPG"), state.allImages.map { it.fileName })
        assertEquals("the deleted sidecar is not offered again", 2, state.cardClearFileCount)
        assertEquals(UiText.of(R.string.snackbar_deleted_left, 1, 2), state.lastActionFeedback?.message)
    }

    @Test
    fun `a copy into a custom location names the Selection folder the file lands in, not the location`() = runTest {
        perSourceSettings(
            removable = SourceSettings(swipeRightVerb = SwipeRightVerb.COPY, collectionUri = sdSelection),
        )
        val viewModel = buildViewModel()
        openFolder(sdTree, image("card.jpg", 5), viewModel = viewModel)
        advanceUntilIdle()
        assertEquals("Keepers", viewModel.uiState.value.collectionFolderName)

        viewModel.addToCollection()
        advanceUntilIdle()

        // The file is in Keepers/Selection/, so the message and the guide say Selection.
        assertEquals(PhotoFolders.SELECTION, viewModel.uiState.value.collectionLabel)
        assertEquals(
            UiText.of(R.string.snackbar_copied, UiText.raw(PhotoFolders.SELECTION)),
            viewModel.uiState.value.lastActionFeedback?.message,
        )
    }

    @Test
    fun `a folder whose name the provider does not report is named from its document id, never in English`() = runTest {
        perSourceSettings(
            removable = SourceSettings(swipeRightVerb = SwipeRightVerb.COPY, swipeLeftVerb = SwipeAction.MOVE, leftSwipeUri = sdRejects),
        )
        coEvery { imageRepository.resolveFolderName(Uri.parse(sdRejects)) } returns null
        val viewModel = buildViewModel()
        openFolder(sdTree, image("card.jpg", 5), viewModel = viewModel)
        advanceUntilIdle()

        assertEquals("Rejects", viewModel.uiState.value.leftSwipeFolderName)
    }

    private val sdTree = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3ADCIM"
    private val sdSelection = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3AKeepers"
    private val sdRejects = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3ARejects"
    private val phoneTree = "content://com.android.externalstorage.documents/tree/primary%3ADCIM"

    private fun perSourceSettings(
        removable: SourceSettings,
        phone: SourceSettings = SourceSettings(swipeRightVerb = SwipeRightVerb.MOVE, swipeLeftVerb = SwipeAction.COPY),
    ) {
        every { settingsRepository.sourceSettingsFlow(any()) } answers {
            flowOf(if (firstArg<SourceKind>() == SourceKind.REMOVABLE) removable else phone)
        }
        coEvery { imageRepository.resolveFolderName(Uri.parse(sdSelection)) } returns "Keepers"
        coEvery { imageRepository.resolveFolderName(Uri.parse(sdRejects)) } returns "Rejects"
        coEvery { imageRepository.moveImageDetailed(any(), any(), any(), any()) } coAnswers {
            FileOperationResult.success(firstArg<Uri>().toString(), null)
        }
        coEvery { imageRepository.copyImageDetailed(any(), any(), any(), any()) } coAnswers {
            FileOperationResult.success(firstArg<Uri>().toString(), null)
        }
    }

    @Test
    fun `a favourite shows no snackbar, the lit badge says it, and removing one is confirmed`() = runTest {
        perSourceSettings(removable = SourceSettings(swipeRightVerb = SwipeRightVerb.FAVOURITE))
        val viewModel = buildViewModel()
        openFolder(sdTree, image("a.jpg", 20), image("b.jpg", 10), viewModel = viewModel)
        advanceUntilIdle()

        viewModel.addToCollection()
        assertNull("swipe right ★: no snackbar", viewModel.uiState.value.lastActionFeedback)

        viewModel.toggleCurrentFavourite()
        assertNull("menu Favourite: no snackbar", viewModel.uiState.value.lastActionFeedback)
        viewModel.toggleCurrentFavourite()
        assertEquals(UiText.of(R.string.snackbar_favourite_removed), viewModel.uiState.value.lastActionFeedback?.message)
    }

    private fun openFolder(uri: String, vararg images: ImageItem, viewModel: PhoneModeViewModel) {
        every { imageRepository.discoverImages(any()) } returns flowOf(images.toList())
        viewModel.selectSourceFolder(Uri.parse(uri))
    }

    @Test
    fun `the Selection folder of an SD card does not catch the phone photos you swipe right next`() = runTest {
        perSourceSettings(
            removable = SourceSettings(swipeRightVerb = SwipeRightVerb.MOVE, collectionUri = sdSelection),
        )
        val viewModel = buildViewModel()
        openFolder(sdTree, image("card.jpg", 5), viewModel = viewModel)
        advanceUntilIdle()
        assertEquals(sdSelection, viewModel.uiState.value.collectionFolderUri)
        assertEquals("Keepers", viewModel.uiState.value.collectionFolderName)

        openFolder(phoneTree, image("a.jpg", 20), image("b.jpg", 10), viewModel = viewModel)
        advanceUntilIdle()
        val state = viewModel.uiState.value
        assertNull("the phone has no folder of its own", state.collectionFolderUri)
        assertEquals("", state.collectionFolderName)

        viewModel.addToCollection()
        advanceUntilIdle()

        coVerify(exactly = 1) {
            imageRepository.moveImageDetailed(Uri.parse("content://photos/a.jpg"), Uri.parse(phoneTree), any(), PhotoFolders.SELECTION)
        }
        coVerify(exactly = 0) {
            imageRepository.moveImageDetailed(any(), Uri.parse(sdSelection), any(), any())
        }
        assertEquals(
            "the snackbar names the folder the photo went to, not the card's",
            UiText.of(R.string.snackbar_moved, UiText.raw(PhotoFolders.SELECTION)),
            viewModel.uiState.value.lastActionFeedback?.message,
        )
    }

    @Test
    fun `the left-swipe folder of an SD card does not catch the phone photos either`() = runTest {
        perSourceSettings(
            removable = SourceSettings(swipeLeftVerb = SwipeAction.COPY, leftSwipeUri = sdRejects),
        )
        val viewModel = buildViewModel()
        openFolder(sdTree, image("card.jpg", 5), viewModel = viewModel)
        advanceUntilIdle()
        assertEquals(sdRejects, viewModel.uiState.value.leftSwipeFolderUri)
        assertEquals("Rejects", viewModel.uiState.value.leftSwipeFolderName)

        openFolder(phoneTree, image("a.jpg", 20), image("b.jpg", 10), viewModel = viewModel)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.leftSwipeFolderUri)

        viewModel.performLeftSwipeCopyOrMove()
        advanceUntilIdle()

        coVerify(exactly = 0) { imageRepository.copyImageDetailed(any(), Uri.parse(sdRejects), any(), any()) }
        coVerify(exactly = 1) {
            imageRepository.copyImageDetailed(Uri.parse("content://photos/a.jpg"), Uri.parse(phoneTree), any(), PhotoFolders.LEFT_SWIPE)
        }
    }

    @Test
    fun `the phone folder you set in Settings does not capture the keepers of an open SD card`() = runTest {
        perSourceSettings(removable = SourceSettings(swipeRightVerb = SwipeRightVerb.COPY))
        val viewModel = buildViewModel()
        openFolder(sdTree, image("card.jpg", 5), viewModel = viewModel)
        advanceUntilIdle()

        collectionUriFlow.value = "content://com.android.externalstorage.documents/tree/primary%3APhoneSelection"
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.collectionFolderUri)
        viewModel.addToCollection()
        advanceUntilIdle()
        coVerify(exactly = 1) {
            imageRepository.copyImageDetailed(any(), Uri.parse(sdTree), any(), PhotoFolders.SELECTION)
        }
    }

    @Test
    fun `a failed move rolling back does not undo a delete swiped while it ran`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        val gate = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.moveImageDetailed(any(), any(), any(), any()) } coAnswers { gate.await() }
        val viewModel = loadFolder(image("a.jpg", 30), image("b.jpg", 20), image("c.jpg", 10))
        viewModel.addToCollection() // a leaves the feed at once; b is on screen
        assertEquals(listOf("b.jpg", "c.jpg"), viewModel.uiState.value.images.map { it.fileName })

        // The rollback runs on the application scope; a swipe lands while it computes the new lists.
        mockkObject(OptimisticFeed)
        var swiped = false
        every { OptimisticFeed.restore(any(), any(), any(), any(), any()) } answers {
            if (!swiped) {
                swiped = true
                viewModel.requestDelete() // b
            }
            callOriginal()
        }
        try {
            gate.complete(FileOperationResult.failure("content://photos/a.jpg", null))
            advanceUntilIdle()
        } finally {
            unmockkObject(OptimisticFeed)
        }

        val state = viewModel.uiState.value
        assertTrue("the swipe really happened during the rollback", swiped)
        assertEquals("a is back, b stays gone while it waits for Undo", listOf("a.jpg", "c.jpg"), state.images.map { it.fileName })
        assertEquals(listOf("a.jpg", "c.jpg"), state.allImages.map { it.fileName })
        assertEquals(listOf("b.jpg"), state.undoStack.map { it.image.fileName })
    }

    @Test
    fun `a move taking its photo out of the feed does not drop a batch merged meanwhile`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        coEvery { imageRepository.moveImageDetailed(any(), any(), any(), any()) } coAnswers {
            FileOperationResult.success(firstArg<Uri>().toString(), null)
        }
        val a = image("a.jpg", 30)
        val b = image("b.jpg", 20)
        val c = image("c.jpg", 10)
        val batches = MutableSharedFlow<List<ImageItem>>(extraBufferCapacity = 8)
        every { imageRepository.discoverImages(any()) } returns batches
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        batches.tryEmit(listOf(a, b))
        assertEquals(listOf("a.jpg", "b.jpg"), viewModel.uiState.value.images.map { it.fileName })

        // The discovery of the next batch lands while the removal computes the new lists.
        mockkObject(PhoneFeedOrdering)
        var merged = false
        every { PhoneFeedOrdering.portraitSplit(any(), any()) } answers {
            if (!merged) {
                merged = true
                Thread { batches.tryEmit(listOf(a, b, c)) }.also { it.start() }.join()
            }
            callOriginal()
        }
        try {
            viewModel.addToCollection()
        } finally {
            unmockkObject(PhoneFeedOrdering)
        }

        assertTrue("the batch really landed during the removal", merged)
        assertEquals(listOf("b.jpg", "c.jpg"), viewModel.uiState.value.images.map { it.fileName })
        assertEquals(listOf("b.jpg", "c.jpg"), viewModel.uiState.value.allImages.map { it.fileName })
    }

    private fun viewModelWithJournal(journal: com.phototok.domain.CardTransferJournal) = PhoneModeViewModel(
        imageRepository = imageRepository,
        settingsRepository = settingsRepository,
        appScope = CoroutineScope(testDispatcher),
        seenRepository = com.phototok.data.repository.SeenRepository(),
        favouritesRepository = com.phototok.data.repository.FavouritesRepository(),
        statsRepository = com.phototok.data.repository.StatsRepository(),
        volumeMonitor = com.phototok.data.source.VolumeMonitor(),
        cardTransferJournal = journal,
    )

    @Test
    fun `what was copied off a card is still counted after the process was killed`() = runTest {
        perSourceSettings(removable = SourceSettings(swipeRightVerb = SwipeRightVerb.COPY, collectionUri = phoneTree))
        val dir = java.nio.file.Files.createTempDirectory("journal_vm").toFile()
        try {
            val file = java.io.File(dir, "card_transfer_journal.tsv")
            val first = viewModelWithJournal(com.phototok.domain.CardTransferJournal(file))
            openFolder(sdTree, image("a.jpg", 20), image("b.jpg", 10), viewModel = first)
            advanceUntilIdle()
            first.addToCollection()
            advanceUntilIdle()
            first.navigateToImage(1)
            first.addToCollection()
            advanceUntilIdle()
            first.openCardDoneSheet()
            assertEquals(2, first.uiState.value.cardCopiedCount)

            // The process is gone; a new view model reads the journal file again.
            val second = viewModelWithJournal(com.phototok.domain.CardTransferJournal(file))
            openFolder(sdTree, image("a.jpg", 20), image("b.jpg", 10), viewModel = second)
            advanceUntilIdle()
            second.openCardDoneSheet()

            assertEquals(2, second.uiState.value.cardCopiedCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a Pro copy into the card's own Selection folder is not counted as copied off the card`() = runTest {
        perSourceSettings(removable = SourceSettings(swipeRightVerb = SwipeRightVerb.COPY))
        val viewModel = viewModelWithJournal(com.phototok.domain.CardTransferJournal())
        openFolder(sdTree, image("a.jpg", 20), image("b.jpg", 10), viewModel = viewModel)
        advanceUntilIdle()
        viewModel.addToCollection()
        advanceUntilIdle()
        coVerify { imageRepository.copyImageDetailed(any(), Uri.parse(sdTree), any(), PhotoFolders.SELECTION) }

        viewModel.openCardDoneSheet()
        assertEquals(0, viewModel.uiState.value.cardCopiedCount)
    }

    private fun favouriteMoveSetup(move: Boolean, result: (Uri) -> FileOperationResult): Triple<PhoneModeViewModel, com.phototok.data.repository.FavouritesRepository, ImageItem> {
        phoneSettingsFlow.value = PhoneSettings(
            collectionAction = if (move) CollectionAction.MOVE else CollectionAction.COPY,
            moveRelatedFiles = false,
        )
        coEvery { imageRepository.moveImageDetailed(any(), any(), any(), any()) } coAnswers { result(firstArg()) }
        coEvery { imageRepository.copyImageDetailed(any(), any(), any(), any()) } coAnswers { result(firstArg()) }
        val a = image("a.jpg", 20)
        val b = image("b.jpg", 10)
        val (viewModel, favourites) = favouritesViewModel(
            com.phototok.data.repository.FakeMediaStoreFavourites(index = emptyMap()),
            a,
            b,
        )
        viewModel.toggleCurrentFavourite()
        assertTrue(favourites.isFavourite(a.uri))
        return Triple(viewModel, favourites, a)
    }

    private val a2Selection = "content://photos/Selection/a.jpg"

    @Test
    fun `a favourite follows its photo into the Selection folder on a move`() = runTest {
        val (viewModel, favourites, a) = favouriteMoveSetup(move = true) { FileOperationResult.success(it.toString(), a2Selection) }

        viewModel.addToCollection()
        advanceUntilIdle()

        assertTrue("the moved photo is still a favourite", favourites.isFavourite(a2Selection))
        assertFalse(favourites.isFavourite(a.uri))
    }

    @Test
    fun `a copy of a favourite is a favourite too and the original stays one`() = runTest {
        val (viewModel, favourites, a) = favouriteMoveSetup(move = false) { FileOperationResult.success(it.toString(), a2Selection) }

        viewModel.addToCollection()
        advanceUntilIdle()

        assertTrue(favourites.isFavourite(a2Selection))
        assertTrue(favourites.isFavourite(a.uri))
    }

    @Test
    fun `a move that only half worked gives the verified copy the favourite and keeps the original's`() = runTest {
        val (viewModel, favourites, a) = favouriteMoveSetup(move = true) { FileOperationResult.partial(it.toString(), a2Selection) }

        viewModel.addToCollection()
        advanceUntilIdle()

        assertTrue(favourites.isFavourite(a2Selection))
        assertTrue(favourites.isFavourite(a.uri))
    }

    @Test
    fun `a failed move leaves the favourite where it was`() = runTest {
        val (viewModel, favourites, a) = favouriteMoveSetup(move = true) { FileOperationResult.failure(it.toString(), null) }

        viewModel.addToCollection()
        advanceUntilIdle()

        assertTrue(favourites.isFavourite(a.uri))
        assertFalse(favourites.isFavourite(a2Selection))
    }

    @Test
    fun `a Pro user's Selection folder name is where swipe right, copy and move file the photo`() = runTest {
        every { settingsRepository.sourceSettingsFlow(any()) } returns
            flowOf(SourceSettings(swipeRightVerb = SwipeRightVerb.COPY, selectionSubfolder = "Keepers"))
        coEvery { imageRepository.copyImageDetailed(any(), any(), any(), any()) } coAnswers {
            FileOperationResult.success(firstArg<Uri>().toString(), null)
        }
        coEvery { imageRepository.moveImageDetailed(any(), any(), any(), any()) } coAnswers {
            FileOperationResult.success(firstArg<Uri>().toString(), null)
        }
        every { imageRepository.discoverImages(any(), any(), any()) } returns
            flowOf(listOf(image("a.jpg", 40), image("b.jpg", 30), image("c.jpg", 20)))
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        assertEquals("Keepers", viewModel.uiState.value.selectionSubfolderName)

        viewModel.addToCollection()
        viewModel.copyCurrentToSelection()
        viewModel.moveCurrentToSelection()
        advanceUntilIdle()

        for (name in listOf("a.jpg", "b.jpg")) {
            coVerify(exactly = 1) {
                imageRepository.copyImageDetailed(Uri.parse("content://photos/$name"), any(), any(), "Keepers")
            }
        }
        coVerify(exactly = 1) {
            imageRepository.moveImageDetailed(Uri.parse("content://photos/c.jpg"), any(), any(), "Keepers")
        }
        coVerify(exactly = 0) { imageRepository.copyImageDetailed(any(), any(), any(), PhotoFolders.SELECTION) }
        assertEquals(
            "the snackbar names the folder",
            UiText.of(R.string.snackbar_moved, UiText.raw("Keepers")),
            viewModel.uiState.value.lastActionFeedback?.message,
        )
    }

    @Test
    fun `without a typed name photos still land in Selection`() = runTest {
        every { settingsRepository.sourceSettingsFlow(any()) } returns flowOf(SourceSettings(swipeRightVerb = SwipeRightVerb.COPY))
        val viewModel = loadFolder(image("a.jpg", 40), image("b.jpg", 30))

        viewModel.addToCollection()
        advanceUntilIdle()

        coVerify(exactly = 1) {
            imageRepository.copyImageDetailed(Uri.parse("content://photos/a.jpg"), any(), any(), PhotoFolders.SELECTION)
        }
    }

    @Test
    fun `an SD card import is flat unless the one File Sorting setting is on`() = runTest {
        perSourceSettings(removable = SourceSettings(swipeRightVerb = SwipeRightVerb.COPY))
        sortingEnabledFlow.value = false
        val viewModel = buildViewModel()
        openFolder(sdTree, image("a.jpg", 20), image("b.jpg", 10), viewModel = viewModel)
        advanceUntilIdle()

        viewModel.addToCollection()
        advanceUntilIdle()
        coVerify(exactly = 1) {
            imageRepository.copyImageDetailed(Uri.parse("content://photos/a.jpg"), any(), false, PhotoFolders.SELECTION)
        }

        sortingEnabledFlow.value = true
        viewModel.addToCollection()
        advanceUntilIdle()
        coVerify(exactly = 1) {
            imageRepository.copyImageDetailed(Uri.parse("content://photos/b.jpg"), any(), true, PhotoFolders.SELECTION)
        }
    }

    @Test
    fun `a copy into a provider with opaque document ids does not claim a new name`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.COPY)
        coEvery { imageRepository.copyImageDetailed(any(), any(), any(), any()) } coAnswers {
            FileOperationResult.success(
                firstArg<Uri>().toString(),
                "content://com.android.providers.media.documents/document/msf%3A123",
            )
        }
        val viewModel = loadFolder(image("a.jpg", 20), image("b.jpg", 10))

        viewModel.addToCollection()
        advanceUntilIdle()

        assertEquals(
            UiText.of(R.string.snackbar_copied, UiText.raw(PhotoFolders.SELECTION)),
            viewModel.uiState.value.lastActionFeedback?.message,
        )
    }

    private fun viewModelWithSeen(seen: com.phototok.data.repository.SeenRepository) = PhoneModeViewModel(
        imageRepository = imageRepository,
        settingsRepository = settingsRepository,
        appScope = CoroutineScope(testDispatcher),
        seenRepository = seen,
        favouritesRepository = com.phototok.data.repository.FavouritesRepository(),
        statsRepository = com.phototok.data.repository.StatsRepository(),
        volumeMonitor = com.phototok.data.source.VolumeMonitor(),
    )

    @Test
    fun `a swipe counts the new card instead of fingerprinting the whole feed`() = runTest {
        val seen = io.mockk.spyk(com.phototok.data.repository.SeenRepository())
        val viewModel = viewModelWithSeen(seen)
        every { imageRepository.discoverImages(any()) } returns flowOf(
            (1..40).map { image("p$it.jpg", 1000L - it) },
        )
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        advanceUntilIdle()
        val before = viewModel.uiState.value.seenCountInFolder
        io.mockk.clearMocks(seen, answers = false, recordedCalls = true)

        repeat(3) { i ->
            viewModel.navigateToImage(i)
            viewModel.onCardDwelled(viewModel.uiState.value.images[i])
        }

        io.mockk.verify(exactly = 0) { seen.countSeen(any(), any()) }
        assertEquals(before + 3, viewModel.uiState.value.seenCountInFolder)
    }

    @Test
    fun `batches of a newest-first feed do not ask for the seen set`() = runTest {
        val seen = io.mockk.spyk(com.phototok.data.repository.SeenRepository())
        val viewModel = viewModelWithSeen(seen)
        val batches = MutableSharedFlow<List<ImageItem>>(extraBufferCapacity = 8)
        every { imageRepository.discoverImages(any()) } returns batches
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        val all = (1..30).map { image("p$it.jpg", 1000L - it) }
        batches.tryEmit(all.take(10))
        batches.tryEmit(all.take(20))
        batches.tryEmit(all)
        assertEquals(30, viewModel.uiState.value.images.size)

        io.mockk.verify(exactly = 0) { seen.filterSeenUris(any(), any()) }
    }

    @Test
    fun `a Pro user's own Selection folder is excluded from the scan by name`() = runTest {
        every { settingsRepository.sourceSettingsFlow(any()) } returns
            flowOf(SourceSettings(selectionSubfolder = "Keepers"))
        every { imageRepository.discoverImages(any(), any(), any()) } returns flowOf(listOf(image("a.jpg", 10)))
        val viewModel = buildViewModel()

        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        advanceUntilIdle()

        io.mockk.verify { imageRepository.discoverImages(Uri.parse("content://tree/photos"), setOf("Keepers"), false) }
    }

    @Test
    fun `the default Selection folder needs no extra exclusion`() {
        assertEquals(emptySet<String>(), PhotoFolders.extraOutputNames("Selection"))
        assertEquals(emptySet<String>(), PhotoFolders.extraOutputNames("  selection "))
        assertEquals(setOf("Keepers"), PhotoFolders.extraOutputNames(" Keepers "))
        assertEquals(emptySet<String>(), PhotoFolders.extraOutputNames(""))
    }

    @Test
    fun `a photo deleted while a rescan listed it again does not stay in the new feed`() = runTest {
        val gate = CompletableDeferred<Boolean>()
        coEvery { imageRepository.deleteImage(any()) } coAnswers { gate.await() }
        val a = image("a.jpg", 20)
        val b = image("b.jpg", 10)
        val viewModel = loadFolder(a, b)

        viewModel.requestDelete()
        viewModel.finalizePendingDelete() // the unlink is running on the application scope
        // A rescan of the same folder starts before it finishes and still sees the file.
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(a, b))
        viewModel.reloadSourceFolder()
        advanceUntilIdle()
        assertEquals(listOf("a.jpg", "b.jpg"), viewModel.uiState.value.images.map { it.fileName })

        gate.complete(true)
        advanceUntilIdle()

        assertEquals(listOf("b.jpg"), viewModel.uiState.value.images.map { it.fileName })
        assertEquals(listOf("b.jpg"), viewModel.uiState.value.allImages.map { it.fileName })
    }

    @Test
    fun `a card clear finishing after an unmount does not mark the card as cleared`() = runTest {
        val gate = CompletableDeferred<Boolean>()
        coEvery { imageRepository.deleteImage(any()) } coAnswers { gate.await() }
        val monitor = com.phototok.data.source.VolumeMonitor()
        val viewModel = PhoneModeViewModel(
            imageRepository = imageRepository,
            settingsRepository = settingsRepository,
            appScope = CoroutineScope(testDispatcher),
            seenRepository = com.phototok.data.repository.SeenRepository(),
            favouritesRepository = com.phototok.data.repository.FavouritesRepository(),
            statsRepository = com.phototok.data.repository.StatsRepository(),
            volumeMonitor = monitor,
        )
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(image("a.jpg", 20)))
        viewModel.selectSourceFolder(Uri.parse("content://com.android.externalstorage.documents/tree/1A2B-3C4D%3ADCIM"))

        viewModel.confirmClearEntireCard()
        monitor.notifyVolumeUnmounted("1A2B-3C4D")
        advanceUntilIdle()
        gate.complete(true)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.cardClearComplete)
        assertNull(state.emptyFolderMessage)
        assertEquals(0, state.cardClearStep)
        coVerify(exactly = 1) { imageRepository.deleteImage(any()) }
    }

    @Test
    fun `a move that had to add a suffix tells the user which name the file got`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        coEvery {
            imageRepository.moveImageDetailed(any(), any(), any(), any())
        } answers {
            FileOperationResult.success(
                firstArg<Uri>().toString(),
                "content://tree/photos/Selection/a-2.jpg",
                destinationName = "a-2.jpg",
            )
        }
        val viewModel = loadFolder(image("a.jpg", 2), image("b.jpg", 1))

        viewModel.addToCollection()
        advanceUntilIdle()

        assertEquals(UiText.of(R.string.snackbar_moved_renamed, "a-2.jpg"), viewModel.uiState.value.lastActionFeedback?.message)
    }

    @Test
    fun `a copy renamed to -2 behind an opaque document id names the file the engine wrote (H-JP-2)`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.COPY)
        val written = "content://com.android.providers.media.documents/document/msf%3A123"
        coEvery {
            imageRepository.copyImageDetailed(any(), any(), any(), any())
        } answers {
            FileOperationResult.success(firstArg<Uri>().toString(), written, destinationName = "a-2.jpg")
        }
        val viewModel = loadFolder(image("a.jpg", 2), image("b.jpg", 1))

        viewModel.addToCollection()
        advanceUntilIdle()

        assertEquals(UiText.of(R.string.snackbar_copied_renamed, "a-2.jpg"), viewModel.uiState.value.lastActionFeedback?.message)
    }

    @Test
    fun `a destination uri that looks suffixed is not taken for a rename when the engine kept the name`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        coEvery {
            imageRepository.moveImageDetailed(any(), any(), any(), any())
        } answers {
            FileOperationResult.success(
                firstArg<Uri>().toString(),
                "content://tree/photos/Selection/a-2.jpg",
                destinationName = "a.jpg",
            )
        }
        val viewModel = loadFolder(image("a.jpg", 2), image("b.jpg", 1))

        viewModel.addToCollection()
        advanceUntilIdle()

        assertEquals(UiText.of(R.string.snackbar_moved, UiText.raw(PhotoFolders.SELECTION)), viewModel.uiState.value.lastActionFeedback?.message)
    }

    @Test
    fun `a move that kept its name keeps the plain message`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        coEvery {
            imageRepository.moveImageDetailed(any(), any(), any(), any())
        } answers {
            FileOperationResult.success(
                firstArg<Uri>().toString(),
                "content://tree/photos/Selection/a.jpg",
            )
        }
        val viewModel = loadFolder(image("a.jpg", 2), image("b.jpg", 1))

        viewModel.addToCollection()
        advanceUntilIdle()

        assertEquals(UiText.of(R.string.snackbar_moved, UiText.raw(PhotoFolders.SELECTION)), viewModel.uiState.value.lastActionFeedback?.message)
    }

    // ── System favourites (MediaStore IS_FAVORITE, U-17) ──────────────────────

    private fun mediaOf(image: ImageItem) = "content://media/external/images/media/${image.fileName.hashCode().toUInt()}"

    private fun favouritesViewModel(
        gateway: com.phototok.data.repository.FakeMediaStoreFavourites,
        vararg images: ImageItem,
    ): Pair<PhoneModeViewModel, com.phototok.data.repository.FavouritesRepository> {
        val favourites = com.phototok.data.repository.FavouritesRepository(
            store = com.phototok.data.repository.FavouritesStore(storeFile = null),
            mediaStore = gateway,
        ).also { it.ioDispatcher = testDispatcher }
        val viewModel = PhoneModeViewModel(
            imageRepository = imageRepository,
            settingsRepository = settingsRepository,
            appScope = CoroutineScope(testDispatcher),
            seenRepository = com.phototok.data.repository.SeenRepository(),
            favouritesRepository = favourites,
            statsRepository = com.phototok.data.repository.StatsRepository(),
            volumeMonitor = com.phototok.data.source.VolumeMonitor(),
        )
        every { imageRepository.discoverImages(any()) } returns flowOf(images.toList())
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        return viewModel to favourites
    }

    @Test
    fun `favourites wait in the queue while the user swipes and leave with the feed`() = runTest {
        val a = image("a.jpg", 20)
        val b = image("b.jpg", 10)
        val gateway = com.phototok.data.repository.FakeMediaStoreFavourites(
            index = mapOf(a.uri to mediaOf(a), b.uri to mediaOf(b)),
        )
        val (viewModel, favourites) = favouritesViewModel(gateway, a, b)
        advanceUntilIdle()

        viewModel.toggleCurrentFavourite()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.favourites.isFavourite(a.uri))
        assertFalse("not synced yet", viewModel.uiState.value.favourites.isSynced(a.uri))
        assertNull("no system activity mid-feed for one favourite", viewModel.uiState.value.pendingIntentSenderRequest)

        viewModel.goBackToLanding()
        val request = viewModel.uiState.value.pendingIntentSenderRequest
        assertNotNull(request)
        assertEquals(listOf(mediaOf(a)), request!!.batch.mediaUris)
        assertTrue(request.batch.favourite)

        viewModel.onSystemFavouriteRequestLaunched(request)
        assertNull("launched once", viewModel.uiState.value.pendingIntentSenderRequest)
        gateway.apply(request.batch.mediaUris, true)
        viewModel.onLaunchedFavouriteRequestResult(accepted = true)
        advanceUntilIdle()

        assertTrue(favourites.snapshot.value.isSynced(a.uri))
        assertEquals(0, favourites.sendablePendingCount())
        assertNull(viewModel.uiState.value.pendingIntentSenderRequest)
    }

    @Test
    fun `a declined request stays queued and comes back at the next flush point, not after every swipe`() = runTest {
        val photos = (1..60).map { image("p$it.jpg", 1000L - it) }
        val gateway = com.phototok.data.repository.FakeMediaStoreFavourites(index = photos.associate { it.uri to mediaOf(it) })
        val (viewModel, favourites) = favouritesViewModel(gateway, *photos.toTypedArray())
        advanceUntilIdle()

        repeat(PhoneModeViewModel.FAVOURITE_FLUSH_THRESHOLD) { i ->
            viewModel.navigateToImage(i)
            viewModel.toggleCurrentFavourite()
            advanceUntilIdle()
        }
        val full = viewModel.uiState.value.pendingIntentSenderRequest
        assertNotNull("a full queue flushes", full)
        viewModel.onSystemFavouriteRequestLaunched(full!!)
        viewModel.onLaunchedFavouriteRequestResult(accepted = false)
        advanceUntilIdle()
        assertEquals(PhoneModeViewModel.FAVOURITE_FLUSH_THRESHOLD, favourites.sendablePendingCount())

        viewModel.navigateToImage(30)
        viewModel.toggleCurrentFavourite()
        advanceUntilIdle()
        assertNull("one more favourite does not ask again", viewModel.uiState.value.pendingIntentSenderRequest)

        viewModel.onSelectionViewerOpened()
        val retry = viewModel.uiState.value.pendingIntentSenderRequest
        assertNotNull("the next flush point retries", retry)
        assertEquals(PhoneModeViewModel.FAVOURITE_FLUSH_THRESHOLD + 1, retry!!.batch.mediaUris.size)
    }

    @Test
    fun `a RAW companion gets the same flag and un-favouriting a synced pair clears both`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(
            moveRelatedFiles = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.ALL,
        )
        val jpg = image("IMG_001.jpg", 30)
        val arw = image("IMG_001.arw", 20)
        val gateway = com.phototok.data.repository.FakeMediaStoreFavourites(
            index = mapOf(jpg.uri to mediaOf(jpg), arw.uri to mediaOf(arw)),
        )
        val (viewModel, favourites) = favouritesViewModel(gateway, jpg, arw)
        advanceUntilIdle()

        viewModel.toggleCurrentFavourite()
        advanceUntilIdle()
        viewModel.goBackToLanding()
        val add = viewModel.uiState.value.pendingIntentSenderRequest!!
        assertEquals(setOf(mediaOf(jpg), mediaOf(arw)), add.batch.mediaUris.toSet())
        viewModel.onSystemFavouriteRequestLaunched(add)
        gateway.apply(add.batch.mediaUris, true)
        viewModel.onLaunchedFavouriteRequestResult(accepted = true)
        advanceUntilIdle()

        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.favourites.isSynced(arw.uri))
        viewModel.navigateToImage(0)
        viewModel.toggleCurrentFavourite()
        advanceUntilIdle()
        viewModel.goBackToLanding()
        val clear = viewModel.uiState.value.pendingIntentSenderRequest!!
        assertFalse(clear.batch.favourite)
        assertEquals(setOf(mediaOf(jpg), mediaOf(arw)), clear.batch.mediaUris.toSet())
        assertTrue(favourites.snapshot.value.favourites.isEmpty())
    }

    /** What travels with a photo is looked up in an index of the folder: it must follow every change of the folder. */
    @Test
    @Requirement("REQ-TOK-ARCH.24", "REQ-TOK-ARCH.07")
    fun `a RAW that arrives late, or comes back with an undo, still travels with its JPEG`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(
            moveRelatedFiles = true,
            fileTypeFilter = com.phototok.domain.FileTypeFilter.ALL,
        )
        val jpg = image("IMG_001.jpg", 30)
        val arw = image("IMG_001.arw", 20)
        val other = image("IMG_002.jpg", 10)
        val (viewModel, favourites) = favouritesViewModel(com.phototok.data.repository.FakeMediaStoreFavourites(index = emptyMap()))
        val discovery = MutableSharedFlow<List<ImageItem>>(extraBufferCapacity = 8)
        every { imageRepository.discoverImages(any()) } returns discovery
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        fun toggled(): Set<String> {
            viewModel.toggleCurrentFavourite()
            return favourites.snapshot.value.favourites.toSet()
        }

        discovery.emit(listOf(jpg, other))
        advanceUntilIdle()
        assertEquals(setOf(jpg.uri), toggled())
        assertEquals(emptySet<String>(), toggled())

        discovery.emit(listOf(jpg, other, arw))
        advanceUntilIdle()
        assertEquals("the RAW of a later batch", setOf(jpg.uri, arw.uri), toggled())
        assertEquals(emptySet<String>(), toggled())

        viewModel.requestDelete()
        assertEquals("the photo now on screen travels alone", setOf(other.uri), toggled())
        assertEquals(emptySet<String>(), toggled())
        viewModel.revertDelete()
        assertEquals("both files are back", setOf(jpg.uri, arw.uri), toggled())
    }

    @Test
    fun `opening a folder shows favourites set in another app`() = runTest {
        val a = image("a.jpg", 20)
        val b = image("b.jpg", 10)
        val gateway = com.phototok.data.repository.FakeMediaStoreFavourites(
            index = mapOf(a.uri to mediaOf(a), b.uri to mediaOf(b)),
            initialFlags = mapOf(mediaOf(b) to true),
        )
        val (viewModel, _) = favouritesViewModel(gateway, a, b)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.favourites.isFavourite(b.uri))
        assertTrue(viewModel.uiState.value.favourites.isSynced(b.uri))
        assertFalse(viewModel.uiState.value.favourites.isFavourite(a.uri))
        viewModel.goBackToLanding()
        assertNull("nothing to send", viewModel.uiState.value.pendingIntentSenderRequest)
    }

    /**
     * REQ-TOK-FEATURE.23 (decision of 2026-11-04): the destination Settings shows is where a copy
     * lands. The feed's copy and Settings' row take their tree and subfolder from one resolution,
     * for a custom folder and for the default inside the source folder.
     */
    @Test
    @Requirement("REQ-TOK-FEATURE.23")
    fun `Settings shows the folder a swipe-right copy lands in`() = runTest {
        val source = "content://com.android.externalstorage.documents/tree/primary%3ADCIM%2FCamera"
        val custom = "content://com.android.externalstorage.documents/tree/primary%3APictures%2FPicks"
        for (customUri in listOf(custom, null)) {
            clearMocks(imageRepository, answers = false, recordedCalls = true, childMocks = false, verificationMarks = true, exclusionRules = false)
            phoneSettingsFlow.value = phoneSettingsFlow.value.copy(proMode = true, collectionAction = CollectionAction.COPY)
            collectionUriFlow.value = customUri
            every { imageRepository.discoverImages(any()) } returns flowOf(listOf(image("a.jpg", 1)))
            val viewModel = buildViewModel()
            viewModel.selectSourceFolder(Uri.parse(source))
            advanceUntilIdle()

            viewModel.addToCollection()
            advanceUntilIdle()
            val dest = slot<Uri>()
            val subfolder = slot<String>()
            // A single photo (no companions) goes through the per-file copy.
            coVerify { imageRepository.copyImageDetailed(any(), capture(dest), any(), capture(subfolder)) }

            val shown = com.phototok.viewmodel.SettingsUiState(
                collectionUri = customUri,
                sourceFolderUri = source,
                browsedSourceKind = com.photoselector.core.storage.SourceKind.PHONE_LIBRARY,
                selectionFolderName = viewModel.uiState.value.selectionSubfolderName,
            ).selectionDestination
            assertEquals("tree for custom=$customUri", dest.captured.toString(), shown.treeUri)
            assertEquals("subfolder for custom=$customUri", subfolder.captured, shown.subfolder)
            assertEquals(customUri != null, shown.custom)
        }
    }

    @Test
    fun `returning to the landing shows this session's figures, and opening a folder starts a new session`() = runTest {
        val viewModel = viewModelWithJournal(com.phototok.domain.CardTransferJournal())
        openFolder(phoneTree, image("a.jpg", 20), image("b.jpg", 10), viewModel = viewModel)
        advanceUntilIdle()
        viewModel.addToCollection()
        advanceUntilIdle()
        viewModel.goBackToLanding()

        val state = viewModel.uiState.value
        assertTrue(state.showSessionStats)
        val line = com.phototok.domain.LandingStats.line(state.celebrationsEnabled, state.showSessionStats, state.feedStatsBaseline, state.cullingStats)
        assertTrue("session line: $line", line?.isSession == true)
        assertTrue(line!!.figures.reviewed >= 1)
        assertEquals(1, line.figures.selected)
        assertNull(
            "Milestones off: no line",
            com.phototok.domain.LandingStats.line(false, state.showSessionStats, state.feedStatsBaseline, state.cullingStats),
        )

        openFolder(phoneTree, image("c.jpg", 5), viewModel = viewModel)
        advanceUntilIdle()
        assertFalse("tapping a source ends the session line", viewModel.uiState.value.showSessionStats)
    }

    @Test
    fun `a folder with no photos but videos reports the videos it hides`() = runTest {
        every { imageRepository.skippedVideoCount(any()) } returns 2
        val viewModel = buildViewModel()
        openFolder(phoneTree, viewModel = viewModel)
        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.hiddenVideoCount)

        openFolder(phoneTree, image("a.jpg", 20), viewModel = viewModel)
        advanceUntilIdle()
        assertEquals("a folder with photos says nothing about videos", 0, viewModel.uiState.value.hiddenVideoCount)
    }

    // ── Card choices wait for transfers still running (data safety) ───────

    @Test
    fun `delete all deletes nothing while a copy off the card is still running`() = runTest {
        val gate = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.copyImageDetailed(any(), any(), any(), any()) } coAnswers { gate.await() }
        coEvery { imageRepository.deleteImage(any()) } returns true
        val viewModel = loadFolder(image("a.jpg", 20), image("b.jpg", 10))

        viewModel.addToCollection()
        assertEquals(1, viewModel.uiState.value.pendingTransfers)
        assertFalse("Delete all is not offered while a copy runs", viewModel.uiState.value.cardClearReady)

        viewModel.confirmClearEntireCard()
        advanceUntilIdle()
        coVerify(exactly = 0) { imageRepository.deleteImage(any()) }
        assertEquals(0, viewModel.uiState.value.cardClearStep)

        gate.complete(FileOperationResult.success("content://photos/a.jpg", null))
        advanceUntilIdle()
        assertEquals(0, viewModel.uiState.value.pendingTransfers)
        assertTrue(viewModel.uiState.value.cardClearReady)
        viewModel.confirmClearEntireCard()
        advanceUntilIdle()
        coVerify(exactly = 2) { imageRepository.deleteImage(any()) }
    }

    @Test
    fun `keep all says safe to unplug only once the copies are done`() = runTest {
        val gate = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.copyImageDetailed(any(), any(), any(), any()) } coAnswers { gate.await() }
        val viewModel = loadFolder(image("a.jpg", 20), image("b.jpg", 10))
        viewModel.openCardDoneSheet()
        viewModel.addToCollection()

        viewModel.keepAllFilesOnCard()
        assertNull("no unplug message while a copy runs", viewModel.uiState.value.lastActionFeedback)
        assertTrue("the sheet stays", viewModel.uiState.value.showCardDoneSheet)

        gate.complete(FileOperationResult.success("content://photos/a.jpg", null))
        advanceUntilIdle()
        viewModel.keepAllFilesOnCard()
        assertEquals(UiText.of(R.string.snackbar_safe_to_unplug), viewModel.uiState.value.lastActionFeedback?.message)
    }

    @Test
    fun `an empty card does not say safe to unplug while a move is still running`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        val gate = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.moveImageDetailed(any(), any(), any(), any()) } coAnswers { gate.await() }
        val viewModel = loadFolder(image("a.jpg", 20))
        viewModel.addToCollection()
        assertTrue(viewModel.uiState.value.cardClearTargets.isEmpty())

        viewModel.confirmClearEntireCard()
        assertNull(viewModel.uiState.value.lastActionFeedback)
        assertFalse(viewModel.uiState.value.cardClearComplete)
    }

    @Test
    fun `a running copy still holds the card choices after a folder switch, and a throwing copy releases them`() = runTest {
        val gate = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.copyImageDetailed(any(), any(), any(), any()) } coAnswers { gate.await() }
        val viewModel = loadFolder(image("a.jpg", 20), image("b.jpg", 10))
        viewModel.addToCollection()
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(image("x.jpg", 5)))
        viewModel.selectSourceFolder(Uri.parse("content://tree/other"))
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.pendingTransfers)
        assertFalse(viewModel.uiState.value.cardClearReady)

        gate.completeExceptionally(java.io.IOException("boom"))
        advanceUntilIdle()
        assertEquals(0, viewModel.uiState.value.pendingTransfers)
        assertTrue(viewModel.uiState.value.cardClearReady)
    }

    @Test
    fun `delete rejects waits for a running copy`() = runTest {
        val gate = CompletableDeferred<FileOperationResult>()
        coEvery { imageRepository.copyImageDetailed(any(), any(), any(), any()) } coAnswers { gate.await() }
        val viewModel = loadFolder(image("a.jpg", 20), image("b.jpg", 10), image("c.jpg", 5))
        viewModel.addToCollection()
        viewModel.confirmDelete(dontAskAgain = false)
        assertNotNull(viewModel.uiState.value.pendingDelete)

        viewModel.deleteQueuedRejectsOnCard()
        advanceUntilIdle()

        coVerify(exactly = 0) { imageRepository.deleteImage(any()) }
        assertNotNull("the rejects stay queued", viewModel.uiState.value.pendingDelete)
    }

    // ── The dialog acts on the photo it was opened for (data safety) ──────

    @Test
    fun `a batch arriving while the delete dialog is open does not change which photo is deleted`() = runTest {
        val discovery = MutableSharedFlow<List<ImageItem>>(extraBufferCapacity = 8)
        every { imageRepository.discoverImages(any()) } returns discovery
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        val first = listOf(image("old_a.jpg", 10), image("old_b.jpg", 20))
        discovery.emit(first)
        advanceUntilIdle()
        assertEquals("old_b.jpg", viewModel.uiState.value.images[0].fileName)

        viewModel.onSwipeLeft()
        assertTrue(viewModel.uiState.value.confirmDeleteRequested)
        discovery.emit(first + listOf(image("new_a.jpg", 900), image("new_b.jpg", 800)))
        advanceUntilIdle()
        viewModel.confirmDelete(dontAskAgain = false)

        val state = viewModel.uiState.value
        assertEquals("the photo the dialog was opened for", "old_b.jpg", state.pendingDelete?.image?.fileName)
        assertEquals(setOf("new_a.jpg", "new_b.jpg", "old_a.jpg"), state.images.map { it.fileName }.toSet())
    }

    @Test
    fun `when the photo is gone by the time Delete is tapped nothing else is deleted`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns true
        val viewModel = loadFolder(image("a.jpg", 20), image("b.jpg", 10))
        viewModel.onSwipeLeft()
        assertTrue(viewModel.uiState.value.confirmDeleteRequested)
        viewModel.addToCollection() // moves a.jpg away while the dialog is open
        advanceUntilIdle()
        assertEquals(listOf("b.jpg"), viewModel.uiState.value.images.map { it.fileName })

        viewModel.confirmDelete(dontAskAgain = false)

        assertNull(viewModel.uiState.value.pendingDelete)
        assertEquals(listOf("b.jpg"), viewModel.uiState.value.images.map { it.fileName })
    }

    @Test
    fun `a photo moved away while the feed settles does not come back`() = runTest {
        phoneSettingsFlow.value = PhoneSettings(collectionAction = CollectionAction.MOVE)
        coEvery { imageRepository.moveImage(any(), any(), any(), any()) } returns true
        lateinit var viewModel: PhoneModeViewModel
        // The settle suspends on settings writes after it read the feed: the user acts there.
        coEvery { settingsRepository.setFolderScanInfo(any(), any()) } coAnswers {
            if (viewModel.uiState.value.images.size == 2) viewModel.addToCollection()
        }
        every { imageRepository.discoverImages(any()) } returns flowOf(listOf(image("a.jpg", 20), image("b.jpg", 10)))
        viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        advanceUntilIdle()

        assertEquals(listOf("b.jpg"), viewModel.uiState.value.images.map { it.fileName })
        assertEquals(0, viewModel.uiState.value.currentIndex)
    }

    @Test
    fun `opening the long-press menu freezes the order, so a later batch cannot change the photo it acts on`() = runTest {
        val discovery = MutableSharedFlow<List<ImageItem>>(extraBufferCapacity = 8)
        every { imageRepository.discoverImages(any()) } returns discovery
        val viewModel = buildViewModel()
        viewModel.selectSourceFolder(Uri.parse("content://tree/photos"))
        val first = listOf(image("old_a.jpg", 10), image("old_b.jpg", 20))
        discovery.emit(first)
        advanceUntilIdle()

        viewModel.onActionMenuOpened()
        discovery.emit(first + listOf(image("new_a.jpg", 900)))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("old_b.jpg", state.images[state.currentIndex].fileName)
        assertEquals("new_a.jpg", state.images.last().fileName)
    }
}
