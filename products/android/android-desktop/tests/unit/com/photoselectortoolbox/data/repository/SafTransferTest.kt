package com.photoselectortoolbox.data.repository

import android.app.Application
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import com.photoselector.core.reader.AndroidExifReader
import com.photoselector.core.reader.MediaStoreReader
import com.photoselectortoolbox.domain.curation.TransferSpace
import com.photoselectortoolbox.data.model.CompanionFile
import com.photoselectortoolbox.data.model.ImageItem
import com.photoselectortoolbox.data.source.LocalImageSource
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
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
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import com.photoselectortoolbox.testing.en

/**
 * Android Desktop's adapter over the shared SAF engine (`:saf`, REQ-AND-PLATFORM.06,
 * `docs/shared/FILE_OPERATIONS.md`): what the product decides — Selection folder name, the
 * second pass into `Final`, the custom Selection destination, settings failures, bundles of
 * [ImageItem]s. The engine's data-safety contract (collision-free naming, size verification,
 * partial moves, undo, D-5 locking) is tested once in `:saf`
 * (`AllOrNothingSafTransferTest`, `SafTransferContractTest`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SafTransferTest {

    /**
     * SAF-shaped [ContentProvider] backed by a temporary directory with hooks to
     * simulate provider auto-renames, truncated writes, delete failures, and
     * [Document.FLAG_SUPPORTS_MOVE].
     */
    class FakeSafDocumentsProvider : android.content.ContentProvider() {
        companion object {
            const val AUTHORITY = "com.photoselectortoolbox.test.saftransfer"
            const val ROOT_ID = "root"

            @Volatile
            var rootDir: File = File(".")

            @Volatile
            var advertiseSupportsMove: Boolean = false

            @Volatile
            var failDeletes: Boolean = false
            /** When set, only documents whose id contains this text refuse to be deleted. */
            var failDeletesMatching: String? = null

            @Volatile
            var autoRenameOnCreate: ((String) -> String)? = null

            @Volatile
            var reportedSizeOverride: ((File) -> Long?)? = null

            /** Free space the provider's root reports (`Root.COLUMN_AVAILABLE_BYTES`); null: not reported. */
            @Volatile
            var availableBytes: Long? = null

            /** Milliseconds each file creation takes, to widen race windows in concurrency tests. */
            @Volatile
            var createDelayMs: Long = 0L

            /** When true, sub-folders get provider-opaque ids ("msf:N") instead of path-like ones. */
            @Volatile
            var opaqueFolderIds: Boolean = false
            private val opaqueRegistry = java.util.concurrent.ConcurrentHashMap<String, File>()

            /** The id the provider hands out for [file] (opaque for folders when [opaqueFolderIds]). */
            fun documentIdFor(file: File): String {
                val rel = file.relativeTo(rootDir).invariantSeparatorsPath
                if (rel.isEmpty()) return ROOT_ID
                if (opaqueFolderIds && file.isDirectory) {
                    val id = "msf:" + rel.hashCode().toUInt()
                    opaqueRegistry[id] = file
                    return id
                }
                return "$ROOT_ID/$rel"
            }

            fun opaqueFileFor(id: String): File? = opaqueRegistry[id]

            val moveDocumentCalls = AtomicInteger(0)
            val childrenQueryCalls = AtomicInteger(0)

            fun reset(root: File) {
                rootDir = root
                advertiseSupportsMove = false
                failDeletes = false
                failDeletesMatching = null
                opaqueFolderIds = false
                createDelayMs = 0L
                opaqueRegistry.clear()
                autoRenameOnCreate = null
                reportedSizeOverride = null
                availableBytes = null
                moveDocumentCalls.set(0)
                childrenQueryCalls.set(0)
            }
        }

        override fun onCreate(): Boolean = true

        private fun documentIdOf(uri: Uri): String {
            val s = uri.pathSegments
            val i = s.indexOf("document")
            return if (i >= 0 && i + 1 < s.size) s[i + 1] else s[1]
        }

        private fun fileForDocId(documentId: String): File {
            opaqueFileFor(documentId)?.let { return it }
            require(documentId == ROOT_ID || documentId.startsWith("$ROOT_ID/")) {
                "Unexpected documentId: $documentId"
            }
            return if (documentId == ROOT_ID) {
                rootDir
            } else {
                File(rootDir, documentId.removePrefix("$ROOT_ID/"))
            }
        }

        private fun docIdForFile(file: File): String = documentIdFor(file)

        private fun mimeForFile(file: File): String = when {
            file.isDirectory -> Document.MIME_TYPE_DIR
            else -> MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(file.extension.lowercase())
                ?: "application/octet-stream"
        }

        private fun addRow(cursor: MatrixCursor, cols: Array<out String>, file: File) {
            val flags = buildFlags(file)
            val size = reportedSizeOverride?.invoke(file) ?: file.length()
            cursor.addRow(
                cols.map { col ->
                    when (col) {
                        Document.COLUMN_DOCUMENT_ID -> docIdForFile(file)
                        Document.COLUMN_DISPLAY_NAME -> file.name
                        Document.COLUMN_MIME_TYPE -> mimeForFile(file)
                        Document.COLUMN_SIZE -> size
                        Document.COLUMN_LAST_MODIFIED -> file.lastModified()
                        Document.COLUMN_FLAGS -> flags
                        else -> null
                    }
                }.toTypedArray<Any?>()
            )
        }

        private fun buildFlags(file: File): Int {
            var flags = Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE
            if (file.isDirectory) {
                flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
            }
            if (advertiseSupportsMove) {
                flags = flags or Document.FLAG_SUPPORTS_MOVE
            }
            return flags
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            if (uri.pathSegments == listOf("root")) {
                // The provider's roots: one, whose document is the tree root.
                val rootCols = projection ?: arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID, DocumentsContract.Root.COLUMN_DOCUMENT_ID)
                return MatrixCursor(rootCols).apply {
                    addRow(rootCols.map { col ->
                        when (col) {
                            DocumentsContract.Root.COLUMN_ROOT_ID -> ROOT_ID
                            DocumentsContract.Root.COLUMN_DOCUMENT_ID -> ROOT_ID
                            DocumentsContract.Root.COLUMN_AVAILABLE_BYTES -> availableBytes
                            else -> null
                        }
                    }.toTypedArray<Any?>())
                }
            }
            val cols = projection ?: arrayOf(
                Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE,
                Document.COLUMN_LAST_MODIFIED,
                Document.COLUMN_FLAGS,
            )
            val cursor = MatrixCursor(cols)
            val id = documentIdOf(uri)
            if (uri.pathSegments.lastOrNull() == "children") {
                childrenQueryCalls.incrementAndGet()
                val dir = fileForDocId(id)
                dir.listFiles()?.sortedBy { it.name }?.forEach { child ->
                    addRow(cursor, cols, child)
                }
            } else {
                val file = fileForDocId(id)
                if (file.exists()) {
                    addRow(cursor, cols, file)
                }
            }
            return cursor
        }

        override fun call(method: String, arg: String?, extras: android.os.Bundle?): android.os.Bundle? {
            @Suppress("DEPRECATION")
            val uri = extras?.getParcelable<Uri>("uri")
            val out = android.os.Bundle()
            return when (method) {
                "android:createDocument" -> {
                    val parentUri = requireNotNull(uri)
                    val parentDocId = documentIdOf(parentUri)
                    val mimeType = extras.getString(Document.COLUMN_MIME_TYPE) ?: "application/octet-stream"
                    val displayName = requireNotNull(extras.getString(Document.COLUMN_DISPLAY_NAME))
                    val createdId = handleCreateDocument(parentDocId, mimeType, displayName)
                    val createdUri = if (DocumentsContract.isTreeUri(parentUri)) {
                        DocumentsContract.buildDocumentUriUsingTree(parentUri, createdId)
                    } else {
                        DocumentsContract.buildDocumentUri(AUTHORITY, createdId)
                    }
                    out.putParcelable("uri", createdUri)
                    out
                }
                "android:deleteDocument" -> {
                    val targetUri = requireNotNull(uri)
                    handleDeleteDocument(documentIdOf(targetUri))
                    out
                }
                "android:moveDocument" -> {
                    val sourceUri = requireNotNull(uri)
                    @Suppress("DEPRECATION")
                    val sourceParentUri = requireNotNull(
                        extras.getParcelable<Uri>("parentUri")
                            ?: extras.getParcelable<Uri>("android.content.extra.PARENT_URI")
                    )
                    @Suppress("DEPRECATION")
                    val targetParentUri = requireNotNull(
                        extras.getParcelable<Uri>("android.content.extra.TARGET_URI")
                            ?: extras.getParcelable<Uri>("targetUri")
                    )
                    val movedId = handleMoveDocument(
                        documentIdOf(sourceUri),
                        documentIdOf(sourceParentUri),
                        documentIdOf(targetParentUri),
                    )
                    val movedUri = if (DocumentsContract.isTreeUri(targetParentUri)) {
                        DocumentsContract.buildDocumentUriUsingTree(targetParentUri, movedId)
                    } else {
                        DocumentsContract.buildDocumentUri(AUTHORITY, movedId)
                    }
                    out.putParcelable("uri", movedUri)
                    out
                }
                else -> super.call(method, arg, extras)
            }
        }

        private fun handleCreateDocument(
            parentDocumentId: String,
            mimeType: String,
            displayName: String,
        ): String {
            val parent = fileForDocId(parentDocumentId)
            val actualName = if (mimeType == Document.MIME_TYPE_DIR) {
                displayName
            } else {
                autoRenameOnCreate?.invoke(displayName) ?: displayName
            }
            val target = File(parent, actualName)
            if (createDelayMs > 0L) Thread.sleep(createDelayMs)
            if (mimeType == Document.MIME_TYPE_DIR) {
                if (!target.exists() && !target.mkdirs()) {
                    throw FileNotFoundException("Could not mkdir $target")
                }
            } else {
                target.parentFile?.mkdirs()
                if (!target.exists() && !target.createNewFile()) {
                    throw FileNotFoundException("Could not create $target")
                }
            }
            return docIdForFile(target)
        }

        private fun handleDeleteDocument(documentId: String) {
            if (failDeletes || failDeletesMatching?.let { documentId.contains(it) } == true) {
                throw SecurityException("Simulated read-only delete failure for $documentId")
            }
            val file = fileForDocId(documentId)
            if (!file.delete()) {
                throw FileNotFoundException("Could not delete $documentId")
            }
        }

        private fun handleMoveDocument(
            sourceDocumentId: String,
            sourceParentDocumentId: String,
            targetParentDocumentId: String,
        ): String {
            moveDocumentCalls.incrementAndGet()
            val src = fileForDocId(sourceDocumentId)
            val targetDir = fileForDocId(targetParentDocumentId)
            targetDir.mkdirs()
            val dest = File(targetDir, src.name)
            if (dest.exists() || !src.renameTo(dest)) {
                throw IllegalStateException("Atomic rename failed from $src to $dest")
            }
            return docIdForFile(dest)
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = fileForDocId(documentIdOf(uri))
            val pfdMode = ParcelFileDescriptor.parseMode(mode)
            return ParcelFileDescriptor.open(file, pfdMode)
        }

        override fun getType(uri: Uri): String = mimeForFile(fileForDocId(documentIdOf(uri)))
        override fun insert(uri: Uri, values: android.content.ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(
            uri: Uri,
            values: android.content.ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var rootDir: File
    private lateinit var repository: ImageRepositoryImpl
    private val selectionFolderNameFlow = MutableStateFlow("Selection")

    private val context: Context
        get() = RuntimeEnvironment.getApplication()

    private val treeUri: Uri = DocumentsContract.buildTreeDocumentUri(
        FakeSafDocumentsProvider.AUTHORITY,
        FakeSafDocumentsProvider.ROOT_ID,
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        rootDir = tmp.newFolder("shoot")
        FakeSafDocumentsProvider.reset(rootDir)
        Robolectric.buildContentProvider(FakeSafDocumentsProvider::class.java)
            .create(FakeSafDocumentsProvider.AUTHORITY)
        registerAsDocumentsProvider()

        val settingsRepository: SettingsRepository = mockk(relaxed = true) {
            every { selectionFolderName } returns selectionFolderNameFlow
        }
        repository = ImageRepositoryImpl(
            localImageSource = mockk<LocalImageSource>(relaxed = true),
            androidExifReader = AndroidExifReader(),
            mediaStoreReader = MediaStoreReader(),
            settingsRepository = settingsRepository,
            ioDispatcher = UnconfinedTestDispatcher(),
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /**
     * A real DocumentsProvider answers the `android.content.action.DOCUMENTS_PROVIDER` intent;
     * without that, `DocumentsContract.isDocumentUri` is false and `DocumentFile.fromTreeUri`
     * on a document URI silently resolves to the tree root instead of that document.
     */
    private fun registerAsDocumentsProvider() {
        val component = android.content.ComponentName(
            context.packageName,
            FakeSafDocumentsProvider::class.java.name,
        )
        val info = android.content.pm.ProviderInfo().apply {
            authority = FakeSafDocumentsProvider.AUTHORITY
            name = component.className
            packageName = component.packageName
            exported = true
            grantUriPermissions = true
            applicationInfo = context.applicationInfo
        }
        val packageManager = org.robolectric.Shadows.shadowOf(context.packageManager)
        packageManager.addOrUpdateProvider(info)
        packageManager.addIntentFilterForProvider(
            component,
            android.content.IntentFilter("android.content.action.DOCUMENTS_PROVIDER"),
        )
    }

    private fun documentUriFor(relativePath: String): Uri =
        DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            "${FakeSafDocumentsProvider.ROOT_ID}/$relativePath",
        )

    private fun settingsWith(
        primary: String = "Selection",
        secondary: String? = null,
        customDestination: String? = null,
    ): SettingsRepository = mockk(relaxed = true) {
        every { selectionFolderName } returns MutableStateFlow(primary)
        every { secondarySelectionFolderName } returns MutableStateFlow(secondary ?: "")
        every { customSelectionDestinationUri } returns MutableStateFlow(customDestination ?: "")
    }

    private fun repositoryWith(settings: SettingsRepository) = ImageRepositoryImpl(
        localImageSource = mockk<LocalImageSource>(relaxed = true),
        androidExifReader = AndroidExifReader(),
        mediaStoreReader = MediaStoreReader(),
        settingsRepository = settings,
        ioDispatcher = UnconfinedTestDispatcher(),
    )

    private fun treeUriOf(relativePath: String): Uri = DocumentsContract.buildTreeDocumentUri(
        FakeSafDocumentsProvider.AUTHORITY,
        "${FakeSafDocumentsProvider.ROOT_ID}/$relativePath",
    )

    // ── Product configuration ────────────────────────────────────────────

    // REQ-AND-PLATFORM.06
    @Test
    fun `the configured Selection folder name is used and the marker is written`() = runTest {
        File(rootDir, "IMG_0001.JPG").writeText("payload")
        val repo = repositoryWith(settingsWith(primary = "  Keepers  "))

        val result = repo.copyImage(context, documentUriFor("IMG_0001.JPG"), treeUri, sorting = true)

        assertTrue(result.success)
        assertTrue(File(rootDir, "Keepers/JPEG/IMG_0001.JPG").exists())
        assertTrue(File(rootDir, "Keepers/${ImageRepositoryImpl.SELECTION_MARKER_FILE_NAME}").exists())
    }

    // REQ-AND-PLATFORM.06: second pass — the opened folder already is a Selection folder.
    @Test
    fun `culling inside a Selection folder files into the secondary Final folder`() = runTest {
        File(rootDir, "Selection").mkdirs()
        File(rootDir, "Selection/IMG_0002.JPG").writeText("first-pass")
        val repo = repositoryWith(settingsWith(secondary = ""))

        val result = repo.copyImage(context, documentUriFor("Selection/IMG_0002.JPG"), treeUriOf("Selection"), sorting = false)

        assertTrue(result.success)
        assertEquals("first-pass", File(rootDir, "Selection/Final/IMG_0002.JPG").readText())
        assertFalse(File(rootDir, "Selection/Selection").exists())
    }

    @Test
    fun `a folder holding the Selection marker is a second pass whatever its name`() = runTest {
        File(rootDir, "Culled").mkdirs()
        File(rootDir, "Culled/${ImageRepositoryImpl.SELECTION_MARKER_FILE_NAME}").writeText("")
        File(rootDir, "Culled/IMG_0003.JPG").writeText("payload")
        val repo = repositoryWith(settingsWith(secondary = "Best"))

        val result = repo.copyImage(context, documentUriFor("Culled/IMG_0003.JPG"), treeUriOf("Culled"), sorting = false)

        assertTrue(result.success)
        assertTrue(File(rootDir, "Culled/Best/IMG_0003.JPG").exists())
    }

    // REQ-AND-WORKFLOW.02: custom destination X with X/Selection open (finding 2026-11-04).
    @Test
    fun `a move with the custom destination's own Selection folder open goes into Final, never renamed in place`() = runTest {
        File(rootDir, "Keepers/Selection").mkdirs()
        File(rootDir, "Keepers/Selection/IMG_0005.JPG").writeText("kept once")
        val repo = repositoryWith(settingsWith(customDestination = treeUriOf("Keepers").toString()))

        val result = repo.moveImage(
            context,
            documentUriFor("Keepers/Selection/IMG_0005.JPG"),
            treeUriOf("Keepers/Selection"),
            sorting = false,
        )

        assertTrue(result.success)
        assertEquals("kept once", File(rootDir, "Keepers/Selection/Final/IMG_0005.JPG").readText())
        assertFalse(File(rootDir, "Keepers/Selection/IMG_0005.JPG").exists())
        assertFalse(File(rootDir, "Keepers/Selection/IMG_0005-2.JPG").exists())
        assertFalse(File(rootDir, "Keepers/Selection/Selection").exists())
    }

    // REQ-AND-PLATFORM.06: a custom Selection destination wins and is never a second pass.
    @Test
    fun `a custom Selection destination receives the Selection folder`() = runTest {
        File(rootDir, "card").mkdirs()
        File(rootDir, "card/IMG_0004.JPG").writeText("payload")
        File(rootDir, "Selection").mkdirs()
        val repo = repositoryWith(settingsWith(customDestination = treeUriOf("Selection").toString()))

        val result = repo.moveImage(context, documentUriFor("card/IMG_0004.JPG"), treeUriOf("card"), sorting = true)

        assertTrue(result.success)
        assertEquals("payload", File(rootDir, "Selection/Selection/JPEG/IMG_0004.JPG").readText())
        assertFalse(File(rootDir, "card/IMG_0004.JPG").exists())
        assertFalse(File(rootDir, "card/Selection").exists())
    }

    @Test
    fun `a failing settings read fails every source with its message instead of throwing`() = runTest {
        File(rootDir, "IMG_0005.JPG").writeText("payload")
        val broken: SettingsRepository = mockk(relaxed = true) {
            every { selectionFolderName } returns kotlinx.coroutines.flow.flow { throw IllegalStateException("datastore corrupt") }
        }

        val result = repositoryWith(broken).moveImage(context, documentUriFor("IMG_0005.JPG"), treeUri, sorting = true)

        assertFalse(result.success)
        assertEquals("datastore corrupt", result.error)
        assertTrue(File(rootDir, "IMG_0005.JPG").exists())
    }

    // REQ-AND-PLATFORM.06 (formerly part of the mirrored CancellationException test)
    @Test
    fun `a cancelled settings read is rethrown, never swallowed into a failure`() = runTest {
        val cancelling: SettingsRepository = mockk(relaxed = true) {
            every { selectionFolderName } returns kotlinx.coroutines.flow.flow { throw CancellationException("Transfer cancelled by scope") }
        }
        try {
            repositoryWith(cancelling).copyImage(context, documentUriFor("ANY.JPG"), treeUri, sorting = true)
            fail("Expected CancellationException")
        } catch (expected: CancellationException) {
            assertEquals("Transfer cancelled by scope", expected.message)
        }
    }

    // ── Bundles of ImageItems ────────────────────────────────────────────

    // REQ-AND-PLATFORM.06, REQ-AND-PLATFORM.12
    @Test
    fun `moveBundle carries the item's parentDocumentId and undoMoveBundle restores into that folder`() = runTest {
        val subDir = File(rootDir, "sub/day1").apply { mkdirs() }
        File(subDir, "IMG_0010.JPG").writeText("jpeg")
        File(subDir, "IMG_0010.CR3").writeText("raw")
        val item = ImageItem(
            uri = documentUriFor("sub/day1/IMG_0010.JPG").toString(),
            fileName = "IMG_0010.JPG",
            fileSize = 4,
            lastModified = 1L,
            mimeType = "image/jpeg",
            companions = listOf(CompanionFile(uri = documentUriFor("sub/day1/IMG_0010.CR3").toString(), fileName = "IMG_0010.CR3")),
            parentDocumentId = "root/sub/day1",
        )

        val moved = repository.moveBundle(context, item, treeUri, sorting = true)
        assertTrue(moved.success)
        assertEquals("root/sub/day1", moved.parentDocumentId)
        assertEquals(2, moved.destinationUris.size)
        assertEquals("raw", File(rootDir, "Selection/RAW/IMG_0010.CR3").readText())

        val undone = repository.undoMoveBundle(context, moved.destinationUris, treeUri, moved.parentDocumentId)

        assertTrue(undone.success)
        assertEquals(listOf("IMG_0010.CR3", "IMG_0010.JPG"), subDir.list()!!.sorted())
    }

    @Test
    fun `undoMove restores a single file into the opened folder`() = runTest {
        File(rootDir, "IMG_0011.JPG").writeText("payload")
        val moved = repository.moveImage(context, documentUriFor("IMG_0011.JPG"), treeUri, sorting = false)

        val undone = repository.undoMove(context, Uri.parse(moved.destinationUri), treeUri)

        assertTrue(undone.success)
        assertEquals("payload", File(rootDir, "IMG_0011.JPG").readText())
    }

    // The sorting rule is Android Desktop's own (ImageFormats.selectionSubfolder).
    @Test
    fun `sorting follows ImageFormats, Lightroom edits go to RAW`() = runTest {
        listOf("IMG_0012.ARW", "IMG_0012.JPG", "IMG_0012-Edit.JPG", "IMG_0012.ARW.xmp").forEach { File(rootDir, it).writeText(it) }

        val results = repository.transferBundle(
            context, listOf("IMG_0012.ARW", "IMG_0012.JPG", "IMG_0012-Edit.JPG", "IMG_0012.ARW.xmp").map(::documentUriFor),
            treeUri, sorting = true, isMove = false,
        )

        assertTrue(results.all { it.success })
        assertTrue(File(rootDir, "Selection/RAW/IMG_0012.ARW").exists())
        assertTrue(File(rootDir, "Selection/JPEG/IMG_0012.JPG").exists())
        assertTrue(File(rootDir, "Selection/RAW/IMG_0012-Edit.JPG").exists())
        assertTrue(File(rootDir, "Selection/RAW/IMG_0012.ARW.xmp").exists())
    }

    // REQ-AND-PLATFORM.06 (FILE_OPERATIONS.md: sidecars and derivatives follow the RAW; audit C-AD-1)
    @Test
    fun `sorting files every sidecar and derivative of a RAW bundle in RAW and only the JPEG in JPEG`() = runTest {
        val names = listOf("IMG.ARW", "IMG.JPG", "IMG.xmp", "IMG.ARW.xmp", "IMG-Enhanced-NR.tif", "IMG-Enhanced-NR.jpg")
        names.forEach { File(rootDir, it).writeText(it) }

        val results = repository.transferBundle(context, names.map(::documentUriFor), treeUri, sorting = true, isMove = false)

        assertTrue(results.all { it.success })
        val selection = File(rootDir, "Selection")
        val landed = selection.walkTopDown().filter { it.isFile }
            .map { it.relativeTo(selection).invariantSeparatorsPath }.toSet() - ".photoselector-selection"
        assertEquals(names.filter { it != "IMG.JPG" }.map { "RAW/$it" }.toSet() + "JPEG/IMG.JPG", landed)
    }

    @Test
    fun `sorting files the sidecar and edit of a JPEG-only bundle in JPEG`() = runTest {
        val names = listOf("IMG.JPG", "IMG.xmp", "IMG-Edit.jpg")
        names.forEach { File(rootDir, it).writeText(it) }

        repository.transferBundle(context, names.map(::documentUriFor), treeUri, sorting = true, isMove = false)

        val selection = File(rootDir, "Selection")
        val landed = selection.walkTopDown().filter { it.isFile }
            .map { it.relativeTo(selection).invariantSeparatorsPath }.toSet() - ".photoselector-selection"
        assertEquals(names.map { "JPEG/$it" }.toSet(), landed)
    }

    @Test
    fun `without sorting a bundle lands flat in Selection`() = runTest {
        val names = listOf("IMG.ARW", "IMG.JPG", "IMG.xmp", "IMG-Enhanced-NR.tif")
        names.forEach { File(rootDir, it).writeText(it) }

        repository.transferBundle(context, names.map(::documentUriFor), treeUri, sorting = false, isMove = false)

        val selection = File(rootDir, "Selection")
        val landed = selection.walkTopDown().filter { it.isFile }
            .map { it.relativeTo(selection).invariantSeparatorsPath }.toSet() - ".photoselector-selection"
        assertEquals(names.toSet(), landed)
    }

    // REQ-AND-PLATFORM.06, REQ-AND-PLATFORM.12
    // REQ-AND-PLATFORM.06, REQ-AND-PLATFORM.12
    @Test
    fun `deleteBundle deletes primary and all companion files`() = runTest {
        val srcJpg = File(rootDir, "IMG_0012.JPG").apply { writeText("jpg") }
        val srcCr3 = File(rootDir, "IMG_0012.CR3").apply { writeText("cr3") }
        val srcXmp = File(rootDir, "IMG_0012.CR3.xmp").apply { writeText("xmp") }

        val item = ImageItem(
            uri = documentUriFor("IMG_0012.JPG").toString(),
            fileName = "IMG_0012.JPG",
            fileSize = srcJpg.length(),
            lastModified = srcJpg.lastModified(),
            mimeType = "image/jpeg",
            companions = listOf(
                CompanionFile(uri = documentUriFor("IMG_0012.CR3").toString(), fileName = "IMG_0012.CR3"),
                CompanionFile(uri = documentUriFor("IMG_0012.CR3.xmp").toString(), fileName = "IMG_0012.CR3.xmp"),
            ),
        )

        val deleted = repository.deleteBundle(context, item)

        assertTrue(deleted)
        assertFalse(srcJpg.exists())
        assertFalse(srcCr3.exists())
        assertFalse(srcXmp.exists())
    }

    // ── 1b. AD-6: lab fixture `burst-raw-jpeg` (RAW + JPEG + stem .xmp + -Edit.JPG) ─

    /** Writes the lab fixture into the folder root and groups it with the scanner's own grouping code. */
    private fun labFixtureItems(): List<ImageItem> {
        val names = (1..6).flatMap { listOf("DSC_000$it.JPG", "DSC_000$it.ARW") } +
            listOf("DSC_0003.xmp", "DSC_0003-Edit.JPG")
        val entries = names.map { name ->
            File(rootDir, name).writeText("bytes-of-$name")
            com.photoselectortoolbox.data.source.RawDirectoryEntry(
                uri = documentUriFor(name).toString(),
                fileName = name,
                fileSize = File(rootDir, name).length(),
                lastModified = 1L,
                mimeType = if (name.endsWith(".JPG")) "image/jpeg" else "application/octet-stream",
            )
        }
        return com.photoselectortoolbox.data.source.groupCompanionsInDirectory(entries, "root")
    }

    private fun labItem(stem: String): ImageItem =
        labFixtureItems().single { it.fileName == "$stem.JPG" }

    // REQ-AND-PLATFORM.06, REQ-AND-PLATFORM.12 (AD-6)
    @Test
    fun `AD-6 grouping attaches ARW, stem xmp and Edit JPG to DSC_0003 and moveBundle files all four`() = runTest {
        val item = labItem("DSC_0003")
        assertEquals(
            setOf("DSC_0003.ARW", "DSC_0003.xmp", "DSC_0003-Edit.JPG"),
            item.companions.map { it.fileName }.toSet(),
        )

        val result = repository.moveBundle(context, item, treeUri, sorting = true)

        assertTrue(result.success)
        assertEquals(4, result.destinationUris.size)
        for (n in listOf("DSC_0003.JPG", "DSC_0003.ARW", "DSC_0003.xmp", "DSC_0003-Edit.JPG")) {
            assertFalse("$n must leave the root", File(rootDir, n).exists())
        }
        assertEquals("bytes-of-DSC_0003.ARW", File(rootDir, "Selection/RAW/DSC_0003.ARW").readText())
        assertEquals("bytes-of-DSC_0003.JPG", File(rootDir, "Selection/JPEG/DSC_0003.JPG").readText())
        // Sidecar follows the bundle's RAW; -Edit.* goes to RAW per ImageFormats.selectionSubfolder.
        val landed = File(rootDir, "Selection").walkTopDown().filter { it.isFile }
            .map { it.relativeTo(File(rootDir, "Selection")).invariantSeparatorsPath }.toSet()
        assertEquals(
            setOf("RAW/DSC_0003.ARW", "JPEG/DSC_0003.JPG", "RAW/DSC_0003.xmp", "RAW/DSC_0003-Edit.JPG"),
            landed - ".photoselector-selection",
        )
        // Other frames untouched.
        assertTrue(File(rootDir, "DSC_0002.JPG").exists())
        assertTrue(File(rootDir, "DSC_0002.ARW").exists())
    }

    // REQ-AND-PLATFORM.06 (AD-6)
    @Test
    fun `AD-6 copyBundle of DSC_0003 leaves sources in place and creates all four copies`() = runTest {
        val item = labItem("DSC_0003")

        val result = repository.copyBundle(context, item, treeUri, sorting = true)

        assertTrue(result.success)
        assertEquals(4, result.destinationUris.size)
        for (n in listOf("DSC_0003.JPG", "DSC_0003.ARW", "DSC_0003.xmp", "DSC_0003-Edit.JPG")) {
            assertTrue("$n source must stay", File(rootDir, n).exists())
        }
        assertTrue(File(rootDir, "Selection/RAW/DSC_0003.ARW").exists())
        assertTrue(File(rootDir, "Selection/JPEG/DSC_0003.JPG").exists())
        assertTrue(File(rootDir, "Selection/RAW/DSC_0003.xmp").exists())
        assertTrue(File(rootDir, "Selection/RAW/DSC_0003-Edit.JPG").exists())
    }

    // REQ-AND-WORKFLOW.02: the destination's free space is checked before anything is written.
    @Test
    fun `a copy that does not fit the destination is refused and writes nothing`() = runTest {
        val item = labItem("DSC_0003")
        val needed = item.allFiles.sumOf { it.fileSize }
        assertTrue("the fixture has sizes", needed > 0)
        FakeSafDocumentsProvider.availableBytes = needed - 1

        val result = repository.copyBundle(context, item, treeUri, sorting = true)

        assertFalse(result.success)
        val refusal = TransferSpace.refusalOf(result.error)?.en().orEmpty()
        assertTrue(result.error.orEmpty(), refusal.endsWith("Nothing was copied."))
        val written = File(rootDir, "Selection").walkTopDown().filter { it.isFile }.toList()
        assertEquals("no partial copy", emptyList<File>(), written.filter { it.name != ".photoselector-selection" })
        for (n in listOf("DSC_0003.JPG", "DSC_0003.ARW", "DSC_0003.xmp", "DSC_0003-Edit.JPG")) {
            assertTrue("$n source must stay", File(rootDir, n).exists())
        }
    }

    @Test
    fun `a copy that fits goes ahead, and a provider that reports no space is not refused`() = runTest {
        val item = labItem("DSC_0003")
        FakeSafDocumentsProvider.availableBytes = item.allFiles.sumOf { it.fileSize }
        assertTrue(repository.copyBundle(context, item, treeUri, sorting = true).success)

        FakeSafDocumentsProvider.availableBytes = null
        assertTrue(repository.copyBundle(context, labItem("DSC_0002"), treeUri, sorting = true).success)
    }

    @Test
    fun `a move on the same volume needs no free space`() = runTest {
        FakeSafDocumentsProvider.availableBytes = 0

        val result = repository.moveBundle(context, labItem("DSC_0002"), treeUri, sorting = true)

        assertTrue(result.error.orEmpty(), result.success)
        assertTrue(File(rootDir, "Selection/RAW/DSC_0002.ARW").exists())
    }

    // REQ-AND-PLATFORM.06 (AD-6)
    @Test
    fun `AD-6 DSC_0002 JPG plus ARW move to Selection JPEG and RAW`() = runTest {
        val item = labItem("DSC_0002")
        assertEquals(listOf("DSC_0002.ARW"), item.companions.map { it.fileName })

        val result = repository.moveBundle(context, item, treeUri, sorting = true)

        assertTrue(result.success)
        assertFalse(File(rootDir, "DSC_0002.JPG").exists())
        assertFalse(File(rootDir, "DSC_0002.ARW").exists())
        assertTrue(File(rootDir, "Selection/JPEG/DSC_0002.JPG").exists())
        assertTrue(File(rootDir, "Selection/RAW/DSC_0002.ARW").exists())
    }

    // REQ-AND-PLATFORM.06 (AD-6)
    @Test
    fun `AD-6 stem xmp is suffixed beside its RAW on collision and undo restores all four to the root`() = runTest {
        File(rootDir, "Selection/RAW").mkdirs()
        File(rootDir, "Selection/RAW/DSC_0003.ARW").writeText("existing")
        val item = labItem("DSC_0003")

        val result = repository.moveBundle(context, item, treeUri, sorting = true)

        assertTrue(result.success)
        assertTrue(File(rootDir, "Selection/RAW/DSC_0003-2.ARW").exists())
        assertTrue(File(rootDir, "Selection/RAW/DSC_0003-2.xmp").exists())
        assertEquals("existing", File(rootDir, "Selection/RAW/DSC_0003.ARW").readText())

        val undo = repository.undoMoveBundle(context, result.destinationUris, treeUri, result.parentDocumentId)
        assertTrue(undo.success)
        assertEquals(4, undo.destinationUris.size)
        assertTrue(File(rootDir, "DSC_0003-2.xmp").exists())
        assertFalse(File(rootDir, "Selection/RAW/DSC_0003-2.xmp").exists())
    }

    // ── Where photos go: the Settings description and the transfer agree (decision of 2026-11-04) ──

    // REQ-AND-WORKFLOW.02
    @Test
    fun `describeFolder reports a resolving folder without a persisted grant as having no permission`() = runTest {
        File(rootDir, "Keepers").mkdirs()

        val description = repository.describeFolder(context, treeUriOf("Keepers"))

        assertTrue(description.exists)
        assertTrue(description.canWrite)
        assertFalse(description.hasPersistedGrant)
        assertEquals(com.photoselectortoolbox.data.model.FolderReachability.NO_PERMISSION, description.reachability)
        assertEquals("Keepers", description.name)
        assertEquals(listOf("Keepers"), description.displayPath)
    }

    @Test
    fun `describeFolder with the persisted grant is reachable`() = runTest {
        File(rootDir, "Keepers").mkdirs()
        val folder = treeUriOf("Keepers")
        com.photoselector.saf.FolderAccessManager(context)
            .takeGrant(folder, com.photoselector.saf.FolderAccessPurpose.SELECTION_TARGET)

        val description = repository.describeFolder(context, folder)

        assertTrue(description.hasPersistedGrant)
        assertTrue(description.isReachable)
    }

    @Test
    fun `describeFolder reports a deleted folder as missing, never throwing`() = runTest {
        val description = repository.describeFolder(context, treeUriOf("Gone"))

        assertFalse(description.exists)
        assertFalse(description.isReachable)
        assertNull(description.name)
        assertTrue(description.displayPath.isNotEmpty())
    }

    @Test
    fun `describeFolder finds the Selection marker with one children query`() = runTest {
        File(rootDir, "Culled").mkdirs()
        repeat(20) { File(rootDir, "Culled/IMG_$it.JPG").writeText("x") }
        File(rootDir, "Culled/${ImageRepositoryImpl.SELECTION_MARKER_FILE_NAME}").writeText("")
        File(rootDir, "Plain").mkdirs()
        FakeSafDocumentsProvider.childrenQueryCalls.set(0)

        assertTrue(repository.describeFolder(context, treeUriOf("Culled")).hasSelectionMarker)
        assertEquals(1, FakeSafDocumentsProvider.childrenQueryCalls.get())
        assertFalse(repository.describeFolder(context, treeUriOf("Plain")).hasSelectionMarker)
    }

    /**
     * The defect the transparency fixes is a label that disagrees with the file operation.
     * Agreement oracle: for each configuration the Settings preview is built from
     * [com.photoselectortoolbox.viewmodel.DestinationUiState.of] over [ImageRepositoryImpl.describeFolder],
     * then a real copy runs, and the file must land in the folder the preview named.
     */
    @Test
    fun `the Settings preview names the folder the copy lands in`() = runTest {
        data class Case(val label: String, val opened: String, val custom: String?, val sorting: Boolean)
        File(rootDir, "Trip").mkdirs()
        File(rootDir, "Trip/Selection").mkdirs()
        File(rootDir, "Keepers").mkdirs()
        File(rootDir, "Keepers/Selection").mkdirs()
        val cases = listOf(
            Case("working folder, sorted", opened = "Trip", custom = null, sorting = true),
            Case("working folder, flat", opened = "Trip", custom = null, sorting = false),
            Case("second pass", opened = "Trip/Selection", custom = null, sorting = false),
            Case("custom folder", opened = "Trip", custom = "Keepers", sorting = true),
            // Custom X with X/Selection open (finding 2026-11-04): a second pass inside it.
            Case("custom folder, its Selection open", opened = "Keepers/Selection", custom = "Keepers", sorting = false),
        )
        cases.forEachIndexed { i, case ->
            val name = "IMG_10$i.JPG"
            File(rootDir, "${case.opened}/$name").writeText(case.label)
            val customUri = case.custom?.let { treeUriOf(it).toString() }
            val repo = repositoryWith(settingsWith(customDestination = customUri))
            val openedUri = treeUriOf(case.opened)

            val state = com.photoselectortoolbox.viewmodel.DestinationUiState.of(
                settings = com.photoselectortoolbox.domain.curation.DestinationSettings(
                    customDestinationUri = customUri,
                    sortingEnabled = case.sorting,
                ),
                customFolder = customUri?.let { repo.describeFolder(context, Uri.parse(it)) },
                openedFolder = repo.describeFolder(context, openedUri),
            )
            val result = repo.copyImage(context, documentUriFor("${case.opened}/$name"), openedUri, sorting = case.sorting)
            assertTrue(case.label, result.success)

            // The preview's path below the root folder (the fake provider names the root by its folder name).
            val root = if (state.preview.isSecondPass) case.opened else case.custom ?: case.opened
            val previewRoot = root.substringAfterLast('/')
            val segments = state.preview.segments!!
            assertEquals(case.label, previewRoot, segments.dropLast(1).last())
            val landed = File(rootDir, "$root/${segments.last()}" + if (state.preview.sortsIntoRawAndJpeg) "/JPEG" else "")
            assertEquals(case.label, case.label, File(landed, name).readText())
            // Never renamed in place beside its original.
            assertFalse(case.label, File(rootDir, "${case.opened}/${name.substringBeforeLast('.')}-2.JPG").exists())
        }
    }
}
