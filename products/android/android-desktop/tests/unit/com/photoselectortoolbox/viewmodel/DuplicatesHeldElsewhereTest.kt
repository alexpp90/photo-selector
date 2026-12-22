package com.photoselectortoolbox.viewmodel

import android.content.Context
import android.net.Uri
import com.photoselectortoolbox.data.model.DuplicateGroup
import com.photoselectortoolbox.data.model.ImageItem
import com.photoselectortoolbox.data.repository.CacheRepository
import com.photoselectortoolbox.data.repository.HeldDeleteCommitter
import com.photoselectortoolbox.data.repository.ImageRepository
import com.photoselectortoolbox.data.repository.SettingsRepository
import com.photoselectortoolbox.domain.curation.FileIdentity
import com.photoselectortoolbox.domain.duplicates.DuplicateDetectionProgress
import com.photoselectortoolbox.domain.usecase.FindDuplicatesUseCase
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A copy the cull holds back (deleted, undoable, not yet on disk) counts as gone on the Dupes
 * screen, and comes back when the cull undoes it; a copy deleted on the Dupes screen stays deleted
 * while a scan still reports it. In every order of actions across the two screens at least one
 * copy of each photograph survives.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DuplicatesHeldElsewhereTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val appScope = CoroutineScope(SupervisorJob() + dispatcher)
    private val repository = mockk<ImageRepository>(relaxed = true)
    private val settings = mockk<SettingsRepository>(relaxed = true)
    private val cache = mockk<CacheRepository>(relaxed = true)
    private val useCase = mockk<FindDuplicatesUseCase>()
    private val context = mockk<Context>(relaxed = true)

    /** What the cull (or this screen) has journalled as held. */
    private val journal = MutableStateFlow<Set<String>>(emptySet())
    private val progress = MutableSharedFlow<DuplicateDetectionProgress>(extraBufferCapacity = 16)
    private val deletedUris = mutableListOf<String>()

    private fun photo(name: String) = ImageItem(
        uri = "content://test/$name",
        fileName = name,
        fileSize = 10,
        lastModified = 1,
        mimeType = "image/jpeg",
    )

    private val a = photo("a.jpg")
    private val b = photo("b.jpg")
    private val c = photo("c.jpg")
    private val threeCopies = DuplicateGroup("h", listOf(a.uri, b.uri, c.uri))
    private val twoCopies = DuplicateGroup("h", listOf(a.uri, b.uri))

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { settings.pendingDeleteJournal } returns journal
        coEvery { repository.openFolder(any(), any()) } returns "Folder"
        coEvery { repository.discoverAllImages(any()) } returns listOf(a, b, c)
        val uri = slot<Uri>()
        coEvery { repository.deleteImage(any(), capture(uri)) } answers {
            deletedUris += uri.captured.toString()
            true
        }
        coEvery { repository.documentIdentity(any(), any()) } returns FileIdentity(10, 1)
        every { useCase.invoke(any()) } returns progress
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = DuplicatesViewModel(
        useCase,
        repository,
        HeldDeleteCommitter(repository, cache, settings, context),
        appScope,
        context,
        settings,
    ).also { it.selectFolder(Uri.parse("content://test/folder")) }

    private fun emit(group: DuplicateGroup, processed: Int = 1) {
        progress.tryEmit(DuplicateDetectionProgress(processed, 3, listOf(group)))
    }

    private fun DuplicatesViewModel.files() = uiState.value.duplicateGroups.flatMap { it.files }

    @Test
    fun `a copy the cull holds is not offered`() {
        journal.value = setOf(a.uri)
        val vm = viewModel()
        vm.startScan()
        emit(threeCopies)

        assertEquals(listOf(b.uri, c.uri), vm.files())
    }

    @Test
    fun `the other copy of a pair whose twin the cull holds cannot be deleted`() {
        journal.value = setOf(a.uri)
        val vm = viewModel()
        vm.startScan()
        emit(twoCopies)

        assertTrue("one copy left is no duplicate", vm.uiState.value.duplicateGroups.isEmpty())
        vm.toggleSelection(b.uri)
        vm.deleteSelected()
        assertEquals(emptyList<String>(), deletedUris)
        assertEquals(0, vm.uiState.value.undoableDeleteCount)
    }

    @Test
    fun `one of three held by the cull is gone and the Dupes delete keeps the last one`() {
        journal.value = setOf(a.uri)
        val vm = viewModel()
        vm.startScan()
        emit(threeCopies)

        vm.toggleSelection(b.uri)
        vm.toggleSelection(c.uri)

        assertEquals("the last copy left stays unticked", setOf(b.uri), vm.uiState.value.selectedForDeletion)
        vm.deleteSelected()
        assertTrue(vm.uiState.value.duplicateGroups.isEmpty())
    }

    @Test
    fun `a cull delete during the scan hides the copy from later progress`() {
        val vm = viewModel()
        vm.startScan()
        emit(threeCopies)
        assertEquals(listOf(a.uri, b.uri, c.uri), vm.files())

        journal.value = setOf(a.uri)
        assertEquals(listOf(b.uri, c.uri), vm.files())
        emit(threeCopies, processed = 2)
        assertEquals(listOf(b.uri, c.uri), vm.files())
    }

    @Test
    fun `a copy comes back when the cull undoes its delete`() {
        journal.value = setOf(a.uri)
        val vm = viewModel()
        vm.startScan()
        emit(threeCopies)

        journal.value = emptySet()

        assertEquals(listOf(a.uri, b.uri, c.uri), vm.files())
    }

    @Test
    fun `a copy deleted here during the scan stays deleted when progress reports it again`() {
        val vm = viewModel()
        vm.startScan()
        emit(threeCopies)
        vm.toggleSelection(b.uri)
        vm.deleteSelected()
        assertEquals(listOf(a.uri, c.uri), vm.files())

        emit(threeCopies, processed = 2)

        assertEquals(listOf(a.uri, c.uri), vm.files())
    }

    @Test
    fun `a copy deleted here and already on disk stays deleted when progress reports it again`() =
        runTest(dispatcher) {
            val vm = viewModel()
            vm.startScan()
            emit(threeCopies)
            vm.toggleSelection(b.uri)
            vm.deleteSelected()
            vm.onScreenLeft()
            vm.awaitCommits()
            assertTrue(b.uri in deletedUris)

            emit(threeCopies, processed = 2)

            assertEquals(listOf(a.uri, c.uri), vm.files())
        }

    @Test
    fun `undo here brings the copy back while the journal still names it`() {
        val vm = viewModel()
        vm.startScan()
        emit(threeCopies)
        vm.toggleSelection(b.uri)
        vm.deleteSelected()
        // The journal write has landed; the undo's release has not yet.
        journal.value = setOf(b.uri)
        val released = CompletableDeferred<Unit>()
        coEvery { settings.removePendingDeletes(any()) } coAnswers {
            released.await()
            journal.value = emptySet()
        }

        vm.undoDelete()
        assertEquals(listOf(a.uri, b.uri, c.uri), vm.files())

        released.complete(Unit)
        assertEquals(listOf(a.uri, b.uri, c.uri), vm.files())
    }

    @Test
    fun `a copy held here and another held by the cull leave one copy`() {
        val vm = viewModel()
        vm.startScan()
        emit(threeCopies)
        vm.toggleSelection(b.uri)
        vm.deleteSelected()
        journal.value = setOf(b.uri, c.uri)

        assertTrue("one copy left is no duplicate", vm.uiState.value.duplicateGroups.isEmpty())
        vm.toggleSelection(a.uri)
        vm.deleteSelected()
        assertEquals(emptyList<String>(), deletedUris)
    }

    @Test
    fun `a ticked copy the cull then holds is unticked`() {
        val vm = viewModel()
        vm.startScan()
        emit(threeCopies)
        vm.toggleSelection(a.uri)

        journal.value = setOf(a.uri)

        assertEquals(emptySet<String>(), vm.uiState.value.selectedForDeletion)
    }
}
