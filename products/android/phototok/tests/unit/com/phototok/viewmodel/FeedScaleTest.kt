package com.phototok.viewmodel

import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.photoselector.core.Requirement
import com.photoselector.core.model.ExifData
import com.phototok.data.model.FolderLookup
import com.phototok.data.model.ImageItem
import com.phototok.data.model.PhoneSettings
import com.phototok.data.model.SourceSettings
import com.phototok.data.repository.ImageRepository
import com.phototok.data.repository.SettingsRepository
import com.phototok.data.source.FileOperationResult
import com.phototok.data.source.SelectionListing
import com.phototok.domain.FeedOrderMode
import com.phototok.domain.FileTypeFilter
import com.phototok.domain.FolderScanInfo
import com.phototok.domain.PhoneFeedOrdering
import com.phototok.testsupport.ScaleConditions
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Random

/**
 * Scale tests of the feed through the real [PhoneModeViewModel] and its holders, at the sizes of
 * the conditions contract (`testdata/conditions/conditions.json`): N = `pr / factor` and 4N = `pr`
 * photos, best of 3 after warm-ups, `time(4N) / time(N) <= max_ratio`.
 *
 * Main dispatcher time is what is timed: the main dispatcher is a test dispatcher run to idle on
 * the test thread, and the fake repository answers at once, so discovery, ordering, the dimension
 * pass and the state updates all run there. Its file I/O, which production runs on the I/O
 * dispatcher, is a lookup that yields, as the suspension on I/O does, so the dimension pass and the
 * discovery batches interleave as on a device ([FakeRepository.readsSuspend]). Discovery emits like
 * `LocalImageSourceImpl`: cumulative snapshots after 24 photos, then every 250, then the whole folder.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FeedScaleTest {

    private companion object {
        const val FOLDER = "content://docs/tree/root"

        /** Timings below this are scheduler noise: a sub-millisecond N must not inflate the ratio. */
        const val FLOOR_NANOS = 2_000_000L
    }

    private val dispatcher = StandardTestDispatcher()

    /** Run everything the main dispatcher has queued, as the main thread would. */
    private fun idle() = dispatcher.scheduler.advanceUntilIdle()
    private val sourceSettings = MutableStateFlow(SourceSettings())

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() {
        closeAll()
        Dispatchers.resetMain()
    }

    /** What the running measurement opened; see [closeAll]. */
    private val openScopes = ArrayList<CoroutineScope>()

    /**
     * End every view model opened so far and let go of its folder of up to 10,000 photos. MockK keeps
     * each recorded call for the life of the JVM, and the continuation of a suspending call holds the
     * view model: dozens of folders filled the heap and later tests ran out of memory. An open view
     * model would also answer the next change of [sourceSettings] inside another one's timing.
     */
    private fun closeAll() {
        openScopes.forEach { it.cancel() }
        openScopes.clear()
        idle()
        clearAllMocks() // clearing only the settings mocks leaves the mocks they returned: 370 MB instead of 77
    }

    /**
     * [readsSuspend]: a header read yields as the suspension on I/O does, so a dimension pass and
     * discovery batches interleave. Off where nothing runs alongside the pass: the dispatch per photo
     * then only adds a linear cost to both sizes.
     */
    private class FakeRepository(
        private val photos: List<ImageItem>,
        private val readsSuspend: Boolean = true,
    ) : ImageRepository {
        /** Every third photo is portrait; the header read itself is a lookup. */
        private val sizes: Map<String, Pair<Int, Int>> = photos.withIndex().associate { (i, p) ->
            p.uri to if (i % 3 == 0) (3000 to 4000) else (4000 to 3000)
        }

        override fun discoverImages(
            folderUri: Uri,
            excludedFolderNames: Set<String>,
            shuffleFirstBatch: Boolean,
        ): Flow<List<ImageItem>> = flow {
            val found = ArrayList<ImageItem>(photos.size)
            var nextEmitAt = 24
            for (photo in photos) {
                found += photo
                if (found.size >= nextEmitAt) {
                    emit(found.toList())
                    nextEmitAt = found.size + 250
                    yield() // the walk runs on the I/O dispatcher: the main thread is free between batches
                }
            }
            emit(found.toList())
        }

        override fun skippedVideoCount(folderUri: Uri) = 0
        override suspend fun prepareSourceFolder(folderUri: Uri) = "Camera"
        override suspend fun resolveFolderName(folderUri: Uri): String? = null
        override suspend fun describeFolder(folderUri: Uri) = FolderLookup()
        override suspend fun getExifData(uri: Uri): ExifData = ExifData(iso = 100)
        override suspend fun deleteImage(uri: Uri) = true
        override suspend fun moveImage(sourceUri: Uri, destFolderUri: Uri, sorting: Boolean, subfolderName: String) = true
        override suspend fun copyImage(sourceUri: Uri, destFolderUri: Uri, sorting: Boolean, subfolderName: String) = true
        override suspend fun moveImageDetailed(sourceUri: Uri, destFolderUri: Uri, sorting: Boolean, subfolderName: String) =
            FileOperationResult.success(sourceUri.toString(), null)
        override suspend fun copyImageDetailed(sourceUri: Uri, destFolderUri: Uri, sorting: Boolean, subfolderName: String) =
            FileOperationResult.success(sourceUri.toString(), null)
        override suspend fun transferBundleDetailed(
            sourceUris: List<Uri>,
            destFolderUri: Uri,
            sorting: Boolean,
            subfolderName: String,
            isMove: Boolean,
        ) = sourceUris.map { FileOperationResult.success(it.toString(), null) }
        override suspend fun getImageDimensions(uri: Uri): Pair<Int, Int> {
            if (readsSuspend) yield() // the header read suspends on the I/O dispatcher
            return sizes.getValue(uri.toString())
        }
        override suspend fun listSelectionImages(folderUri: Uri, subfolderName: String) = SelectionListing.Missing
    }

    /** A camera roll as discovered: directory order is not date order, sizes not read yet. */
    private fun photos(count: Int): List<ImageItem> {
        val rnd = Random(42)
        return (0 until count).map {
            ImageItem(
                uri = "$FOLDER/document/f$it",
                fileName = "IMG_%06d.jpg".format(it),
                fileSize = 1L,
                lastModified = rnd.nextInt(count * 50).toLong(),
                mimeType = "image/jpeg",
                parentUri = "$FOLDER/document/root",
            )
        }
    }

    private fun settingsRepository(pro: Boolean): SettingsRepository = mockk(relaxed = true) {
        every { phoneSettings } returns MutableStateFlow(PhoneSettings(proMode = pro))
        every { phoneCollectionUri } returns MutableStateFlow(null)
        every { phoneLeftSwipeUri } returns MutableStateFlow(null)
        every { lastFolderUri } returns MutableStateFlow(null)
        every { sortingEnabled } returns MutableStateFlow(false)
        every { phoneGestureTutorialTs } returns MutableStateFlow(System.currentTimeMillis())
        every { lastAppUsedTs } returns MutableStateFlow(System.currentTimeMillis())
        every { sourceSettingsFlow(any()) } returns sourceSettings
        coEvery { getFolderScanInfo(any()) } returns FolderScanInfo(0L, 0)
    }

    private fun viewModel(
        all: List<ImageItem>,
        order: FeedOrderMode,
        readsSuspend: Boolean = true,
        proFilter: FileTypeFilter? = null,
    ): PhoneModeViewModel {
        sourceSettings.value = SourceSettings(feedOrderMode = order, fileTypeFilter = proFilter ?: FileTypeFilter.ONE_PER_SHOT)
        val appScope = CoroutineScope(dispatcher)
        return PhoneModeViewModel(FakeRepository(all, readsSuspend), settingsRepository(pro = proFilter != null), appScope).also {
            openScopes += listOf(it.viewModelScope, appScope)
            idle()
        }
    }

    private fun PhoneModeViewModel.openFolder(): PhoneModeViewModel {
        selectSourceFolder(Uri.parse(FOLDER))
        idle()
        check(!uiState.value.isDiscovering) { "discovery did not finish" }
        return this
    }

    private fun opened(all: List<ImageItem>, order: FeedOrderMode) = viewModel(all, order).openFolder()

    /**
     * Best of 3 timings of [op] after 2 warm-ups, each on a fresh [setup] that is not timed. One
     * timing is the mean of [actions] in a row.
     */
    private fun <T> bestNanos(actions: Int, setup: () -> T, op: (T) -> Unit): Long {
        fun timed(): Long = (1..actions).sumOf {
            val subject = setup()
            val t0 = System.nanoTime()
            op(subject)
            (System.nanoTime() - t0).also { closeAll() }
        } / actions
        repeat(2) { timed() }
        return (1..3).minOf { timed() }
    }

    /**
     * The growth rule of the contract for [op] at N and 4N. A ratio over the limit is measured once
     * more before the test fails: a concurrent build can stall one series, a quadratic cost fails both.
     * [actionsAtN] at N take about as long as one at 4N: the best of a few short timings is often an
     * undisturbed one, the best of a few long ones hardly ever, and that alone raised the ratio past 8.
     */
    private fun <T> assertGrowth(
        what: String,
        setup: (List<ImageItem>) -> T,
        limit: Double = ScaleConditions.maxRatio,
        minAttempts: Int = 1,
        actionsAtN: Int = ScaleConditions.growthFactor,
        op: (T) -> Unit,
    ) {
        val small = photos(ScaleConditions.baseN)
        val large = photos(ScaleConditions.prPhotos)
        // The best time per size across attempts, never the best ratio: a noisy N series lowers
        // the ratio, and accepting any passing attempt let quadratic work through (Frameduel 2026-11-15).
        var ratio = Double.MAX_VALUE
        var report = ""
        var tSmall = Long.MAX_VALUE
        var tLarge = Long.MAX_VALUE
        for (attempt in 1..3) {
            tSmall = minOf(tSmall, bestNanos(actionsAtN, { setup(small) }, op))
            tLarge = minOf(tLarge, bestNanos(1, { setup(large) }, op))
            ratio = tLarge.toDouble() / maxOf(tSmall, FLOOR_NANOS)
            report = "$what: N=${small.size} ${"%.1f".format(tSmall / 1e6)} ms, " +
                "4N=${large.size} ${"%.1f".format(tLarge / 1e6)} ms, ratio ${"%.2f".format(ratio)}"
            println("SCALE $report")
            if (attempt >= minAttempts && ratio <= limit) break
        }
        assertTrue("$report, limit $limit", ratio <= limit)
    }

    /**
     * The per-event rule of the contract: a series of [op] in a folder that stays the same takes as
     * long at 4N as at N. Always measured twice: the first series at N still runs cold, and a slow N
     * lowers the ratio, which would hide work that grows with the folder.
     */
    private fun <T> assertConstantCost(what: String, setup: (List<ImageItem>) -> T, op: (T) -> Unit) =
        assertGrowth(what, setup, ScaleConditions.perEventMaxRatio, minAttempts = 2, actionsAtN = 1, op)

    // ── Time to the full list (REQ-TOK-ARCH.24 budget 3) ──────────────────────────────────

    /** Scale: pr — the whole folder streamed into a newest-first feed (the default order). */
    @Test
    @Requirement("REQ-TOK-ARCH.24", "REQ-TOK-ARCH.10", "REQ-TOK-ARCH.12")
    fun `discovering a folder grows linearly with its size`() =
        assertGrowth("discovery, newest first", { viewModel(it, FeedOrderMode.NEWEST_FIRST) }) { vm ->
            vm.openFolder()
        }

    /** Scale: pr — landscape first: discovery and the dimension pass that sizes every photo. */
    @Test
    @Requirement("REQ-TOK-ARCH.24", "REQ-TOK-ARCH.12", "REQ-TOK-FEATURE.08")
    fun `discovering a folder in landscape-first order grows linearly with its size`() =
        assertGrowth("discovery, landscape first", { viewModel(it, FeedOrderMode.ORIENTATION_THEN_NEWEST) }) { vm ->
            vm.openFolder()
            check(vm.uiState.value.images.all { it.imageWidth > 0 })
        }

    /**
     * Scale: pr — turning landscape first on in an open folder: one sort and a dimension pass over
     * every photo, applied in chunks. Each application rebuilt the whole feed per 24 photos.
     */
    @Test
    @Requirement("REQ-TOK-ARCH.24", "REQ-TOK-FEATURE.08", "REQ-TOK-ARCH.17")
    fun `sizing every photo for landscape first grows linearly with the folder`() =
        assertGrowth("dimension fill", { viewModel(it, FeedOrderMode.NEWEST_FIRST, readsSuspend = false).openFolder() }) { vm ->
            sourceSettings.value = SourceSettings(feedOrderMode = FeedOrderMode.ORIENTATION_THEN_NEWEST)
            idle()
            check(vm.uiState.value.images.all { it.imageWidth > 0 })
        }

    // ── Main-thread time per navigation (REQ-TOK-ARCH.24 budget 2) ────────────────────────

    /**
     * 100 page settles at the end of the list, each as the pager reports it: the navigation, then
     * the dwell that marks the photo seen. Each loads the neighbours' EXIF.
     */
    private fun settleLastHundred(vm: PhoneModeViewModel) {
        val size = vm.uiState.value.images.size
        for (index in size - 100 until size) {
            vm.navigateToImage(index)
            idle()
            vm.onCardDwelled(vm.uiState.value.images[index])
            idle()
        }
        check(vm.uiState.value.currentIndex == size - 1)
    }

    /** Scale: pr — one swipe costs the same in a folder of any size (F-TOK-108). */
    @Test
    @Requirement("REQ-TOK-ARCH.24")
    fun `a swipe costs the same in a small and in a large folder`() =
        assertConstantCost(
            "100 page settles at the end",
            { opened(it, FeedOrderMode.NEWEST_FIRST) },
            ::settleLastHundred,
        )

    /**
     * Scale: pr — the same in Pro, where the RAW+JPEG and the filter hint ask about the whole folder
     * on every swipe until they were shown: this folder has no pairs and matches its filter.
     */
    @Test
    @Requirement("REQ-TOK-ARCH.24")
    fun `a swipe in Pro costs the same in a small and in a large folder, whatever the filter`() {
        for (filter in listOf(FileTypeFilter.ALL, FileTypeFilter.JPG)) {
            assertConstantCost(
                "100 page settles in Pro, $filter",
                { photos ->
                    viewModel(photos, FeedOrderMode.NEWEST_FIRST, proFilter = filter).openFolder().also {
                        check(it.uiState.value.proMode && it.uiState.value.fileTypeFilter == filter)
                    }
                },
                ::settleLastHundred,
            )
        }
    }

    /** The screen keeps its RAW+JPEG marks per unfiltered list, so a swipe must not renew that list. */
    @Test
    @Requirement("REQ-TOK-ARCH.24", "REQ-TOK-ARCH.07")
    fun `a swipe leaves the folder's unfiltered list alone`() {
        val vm = opened(photos(300), FeedOrderMode.NEWEST_FIRST)
        val before = vm.uiState.value.allImages

        settleLastHundred(vm)

        assertTrue("the neighbours' EXIF was loaded", vm.uiState.value.images.last().exifData != null)
        assertSame(before, vm.uiState.value.allImages)
    }

    // ── Done with this card: Delete all (REQ-TOK-FEATURE.15) ──────────────────────────────

    /** Scale: pr — every file deleted one after the other; the feed is updated once at the end. */
    @Test
    @Requirement("REQ-TOK-FEATURE.15", "REQ-TOK-ARCH.24")
    fun `clearing a card grows linearly with the files on it`() =
        assertGrowth("delete all", { opened(it, FeedOrderMode.NEWEST_FIRST) }) { vm ->
            vm.confirmClearEntireCard()
            idle()
            check(vm.uiState.value.allImages.isEmpty())
        }

    // ── The order the faster paths must keep (REQ-TOK-FEATURE.08) ─────────────────────────

    @Test
    @Requirement("REQ-TOK-FEATURE.08")
    fun `a folder sized in many chunks is landscape first, each section newest first`() {
        val vm = opened(photos(ScaleConditions.photos("typical")), FeedOrderMode.NEWEST_FIRST)
        sourceSettings.value = SourceSettings(feedOrderMode = FeedOrderMode.ORIENTATION_THEN_NEWEST)
        idle()

        val state = vm.uiState.value
        assertTrue("every photo sized", state.images.all { it.imageWidth > 0 })
        val expected = PhoneFeedOrdering.order(state.allImages, FeedOrderMode.ORIENTATION_THEN_NEWEST)
        assertEquals(expected.images.map { it.uri }, state.images.map { it.uri })
        assertEquals(expected.portraitSectionStart, state.portraitSectionStart)
    }

    @Test
    @Requirement("REQ-TOK-FEATURE.08")
    fun `a folder opened in landscape-first order ends landscape first, each section newest first`() {
        val vm = opened(photos(ScaleConditions.photos("typical")), FeedOrderMode.ORIENTATION_THEN_NEWEST)

        val state = vm.uiState.value
        assertTrue("every photo sized", state.images.all { it.imageWidth > 0 })
        val expected = PhoneFeedOrdering.order(state.allImages, FeedOrderMode.ORIENTATION_THEN_NEWEST)
        assertEquals(expected.images.map { it.uri }, state.images.map { it.uri })
        assertEquals(expected.portraitSectionStart, state.portraitSectionStart)
    }
}
