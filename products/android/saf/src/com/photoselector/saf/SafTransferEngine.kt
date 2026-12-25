package com.photoselector.saf

import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Non-destructive SAF copy and move of photographs and their companions
 * (`docs/shared/FILE_OPERATIONS.md`), shared by both Android products:
 *
 * - every member of a bundle gets the same collision-free `-N` name ([BundleNaming]); nothing
 *   is overwritten;
 * - a copy is verified (created name and byte size) before its source is deleted, and a
 *   half-written copy is removed;
 * - a source that cannot be deleted after a verified copy is a partial outcome, never a
 *   deleted copy;
 * - at most [maxConcurrentTransfers] transfers run at once, and transfers into one destination
 *   are serialised (finding D-5: no overwritten file, no second `Selection (1)` folder);
 * - an undo restores into the folder the photo came from, resolved by the provider's own
 *   document id (D-3/D-4).
 *
 * The product configures what differs ([SafTransferPolicy], [SelectionSubfolderRule]) and keeps
 * one instance for the life of the process, so the semaphore and the destination locks are
 * really shared.
 */
class SafTransferEngine(
    private val subfolderRule: SelectionSubfolderRule,
    private val policy: SafTransferPolicy,
    maxConcurrentTransfers: Int = MAX_CONCURRENT_TRANSFERS,
    /** The dispatcher the I/O runs on. Tests swap it through the property. */
    var ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** The atomic-move collaborator. Tests swap it through the property. */
    var documentMover: SafDocumentMover = DefaultSafDocumentMover,
    /**
     * Flushes a written copy to its storage (`fsync`). The default is `Os.fsync`, which reports a
     * failure as an `ErrnoException` carrying the errno ([SyncFailure] classifies it);
     * `FileDescriptor.sync()` only throws a bare `SyncFailedException` without it. Tests swap it.
     */
    var fileSync: (java.io.FileDescriptor) -> Unit = { android.system.Os.fsync(it) },
    /**
     * The document authorities that are the device's own storage (internal, SD card, USB): a
     * stream-copied move is always flushed there. Other providers (cloud, network) are flushed
     * only when the policy asks, as opening them for writing may upload the file again and a
     * sync proves nothing there. Tests swap it through the property.
     */
    var deviceStorageAuthorities: Set<String> = setOf(EXTERNAL_STORAGE_AUTHORITY),
) {
    companion object {
        private const val TAG = "SafTransferEngine"

        /** The provider of the device's own volumes (`DocumentsContract` of the system storage). */
        const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

        /**
         * The suffix of the temporary name a copy is written under until it is complete and
         * verified (H-JP-1). No photo extension, so both products' discovery ignores it; distinctive
         * enough that a cleanup of stale temporaries never touches a user's file.
         */
        internal const val PARTIAL_SUFFIX = ".photoselector-partial"

        /** Dropped into every Selection folder so scans skip it and a card is recognised as culled. */
        const val SELECTION_MARKER_FILE_NAME = ".photoselector-selection"
        const val RAW_SUBFOLDER = "RAW"
        const val JPEG_SUBFOLDER = "JPEG"
        const val MAX_CONCURRENT_TRANSFERS = 2
        private const val SINGLE_FOLDER_KEY = "TARGET"
    }

    private val transferSemaphore = Semaphore(maxConcurrentTransfers)
    private val destinationLocks = ConcurrentHashMap<String, Mutex>()

    /**
     * The Selection folder of a destination, by canonical root URI and folder name (JP-P-1).
     * URIs, not `DocumentFile`s: those hold the `Context` of the call that made them.
     */
    private val selectionDirs = ConcurrentHashMap<String, Uri>()

    private fun destinationLockFor(destinationKey: String): Mutex =
        destinationLocks.getOrPut(destinationKey) { Mutex() }

    private sealed class CopyStepResult {
        /**
         * [sourceVerified] is false when the provider did not report the source's size: the copy
         * is only known to be as long as the stream that was read, so a move must keep the source.
         */
        data class Success(val destinationFile: DocumentFile, val sourceVerified: Boolean = true) :
            CopyStepResult()
        /**
         * [strays] are copies this attempt wrote and could not remove again: they are reported to
         * the caller (AS-D-3) instead of being forgotten in the destination folder.
         */
        data class Failure(val reason: String, val strays: List<DocumentFile> = emptyList()) :
            CopyStepResult()
    }

    private data class ResolvedSource(
        val uri: Uri,
        val doc: DocumentFile?,
        val fileName: String?,
        val folderKey: String,
        val targetFolder: DocumentFile?,
    )

    // ── Transfer ─────────────────────────────────────────────────────────

    /**
     * Copy or move a companion bundle (or a single file) into the folder [destination] names,
     * using a single cursor query per target folder and one collision suffix across the bundle.
     *
     * The Selection folder is always found or created; [sorting] only decides whether `RAW/`
     * and `JPEG/` are created inside it. Returns one result per source, in order. Cancellation
     * is rethrown; any other exception fails every source with its message.
     *
     * [unresolvedSourceError] replaces the "Could not write to …" feedback when a source or the
     * destination cannot be resolved (PhotoTok's single-file move reports "Copy step failed").
     */
    suspend fun transferBundle(
        storage: SafStorage,
        sourceUris: List<Uri>,
        destination: SelectionDestination,
        sorting: Boolean,
        isMove: Boolean,
        parentDocumentId: String? = null,
        unresolvedSourceError: String? = null,
    ): List<FileOperationResult> = transferSemaphore.withPermit {
        withContext(ioDispatcher) {
            if (sourceUris.isEmpty()) return@withContext emptyList()
            fun failAll(error: String?) = sourceUris.map { uri ->
                FileOperationResult.failure(uri.toString(), error, parentDocumentId)
            }
            try {
                destinationLockFor(FolderAccessManager.canonicalUri(destination.rootUri.toString())).withLock {
                    val destRoot = storage.treeDocument(destination.rootUri)
                        ?: return@withContext failAll(
                            unresolvedSourceError ?: "Could not write to the ${destination.folderName} folder",
                        )
                    val folderName = destination.folderNameIn(destRoot)
                    val selectionDir = resolveSelectionDir(storage, destRoot, destination.rootUri, folderName)
                        ?: return@withContext failAll(
                            unresolvedSourceError ?: "Could not write to the $folderName folder",
                        )
                    if (policy.markerTiming == MarkerTiming.WHEN_FOLDER_RESOLVED) {
                        ensureSelectionMarker(storage, selectionDir)
                    }

                    val results = when (policy.bundleAtomicity) {
                        BundleAtomicity.ALL_OR_NOTHING -> executeAllOrNothing(
                            storage = storage,
                            sourceUris = sourceUris,
                            treeRootUri = destination.rootUri,
                            baseTargetFolder = selectionDir,
                            sorting = sorting,
                            targetFolderLabel = folderName,
                            isMove = isMove,
                            parentDocumentId = parentDocumentId,
                            unresolvedSourceError = unresolvedSourceError,
                        )
                        BundleAtomicity.PER_FILE -> executePerFile(
                            storage = storage,
                            sourceUris = sourceUris,
                            treeRootUri = destination.rootUri,
                            selectionDir = selectionDir,
                            sorting = sorting,
                            folderName = folderName,
                            isMove = isMove,
                            parentDocumentId = parentDocumentId,
                            unresolvedSourceError = unresolvedSourceError,
                        )
                    }
                    if (policy.markerTiming == MarkerTiming.AFTER_FIRST_TRANSFER &&
                        results.any { it.success || it.partial }
                    ) {
                        ensureSelectionMarker(storage, selectionDir)
                    }
                    results
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to transfer bundle: $sourceUris", e)
                failAll(e.message)
            }
        }
    }

    /**
     * One file, [transferBundle] semantics, except that a source which cannot be resolved fails
     * before the destination is touched: no Selection folder and no marker are created for it
     * (PhotoTok's single copy/move; its move reports [unresolvedSourceError] "Copy step failed").
     */
    suspend fun transferSingle(
        storage: SafStorage,
        sourceUri: Uri,
        destination: SelectionDestination,
        sorting: Boolean,
        isMove: Boolean,
        parentDocumentId: String? = null,
        unresolvedSourceError: String? = null,
    ): FileOperationResult {
        val resolvable = withContext(ioDispatcher) {
            try {
                storage.singleDocument(sourceUri)?.name != null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
        if (!resolvable) {
            return FileOperationResult.failure(
                sourceUri.toString(),
                unresolvedSourceError ?: "Could not write to the ${destination.folderName} folder",
                parentDocumentId,
            )
        }
        return transferBundle(
            storage, listOf(sourceUri), destination, sorting, isMove, parentDocumentId, unresolvedSourceError,
        ).single()
    }

    /** Unlink [uri]. SAF deletes have no trash behind them. */
    suspend fun delete(storage: SafStorage, uri: Uri): Boolean = withContext(ioDispatcher) {
        try {
            storage.singleDocument(uri)?.delete() ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete image: $uri", e)
            false
        }
    }

    // ── Undo ─────────────────────────────────────────────────────────────

    /**
     * Take filed photographs back out of the Selection and restore them into the folder
     * identified by [parentDocumentId] within [rootFolderUri] (or the root itself), without
     * creating a `Selection/` there.
     *
     * A copy listed in [copiesOfSurvivingOriginals] whose original still exists (a partial move)
     * is deleted rather than restored: restoring would put a duplicate next to the original. A
     * copy whose original has since disappeared is the only one left, so it is restored.
     */
    suspend fun undoMoveBundle(
        storage: SafStorage,
        destinationUris: List<String>,
        rootFolderUri: Uri,
        parentDocumentId: String?,
        copiesOfSurvivingOriginals: Map<String, String> = emptyMap(),
    ): FileOperationResult = transferSemaphore.withPermit {
        withContext(ioDispatcher) {
            val primarySource = destinationUris.firstOrNull().orEmpty()
            if (destinationUris.isEmpty()) {
                return@withContext FileOperationResult.failure(
                    sourceUri = "",
                    error = "No files to restore",
                    parentDocumentId = parentDocumentId,
                )
            }
            // Copies deleted so far, kept on every result — failures included — so the caller's
            // record shrinks with them and a retry does not meet a copy that is already gone (AS-D-4).
            val deletedCopyUris = ArrayList<String>()
            try {
                // Restoring writes into the same tree that transfers are serialised on: an undo racing
                // a move or another undo would pick the same free name (B-AD-2).
                destinationLockFor(FolderAccessManager.canonicalUri(rootFolderUri.toString())).withLock {
                    val deletableCopies = copiesOfSurvivingOriginals.filter { (_, original) ->
                        storage.singleDocument(Uri.parse(original))?.exists() == true
                    }.keys
                    var deleteFailed: String? = null
                    // Not cancellable between two copies: the results of the deleted ones must come back.
                    withContext(NonCancellable) {
                        deletableCopies.forEach { copyUri ->
                            val copy = Uri.parse(copyUri)
                            // A copy a previous attempt already deleted counts as deleted.
                            if (delete(storage, copy) || storage.singleDocument(copy)?.exists() != true) {
                                deletedCopyUris += copyUri
                            } else if (deleteFailed == null) {
                                deleteFailed = copyUri
                            }
                        }
                    }
                    deleteFailed?.let {
                        return@withContext FileOperationResult.failure(
                            sourceUri = it,
                            error = "Could not delete the copy in the destination folder",
                            parentDocumentId = parentDocumentId,
                        ).copy(deletedCopies = deletedCopyUris.toList())
                    }
                    val toRestore = destinationUris.filterNot { it in deletableCopies }
                    if (toRestore.isEmpty()) {
                        return@withContext FileOperationResult.success(
                            sourceUri = primarySource,
                            destinationUri = null,
                            destinationUris = emptyList(),
                            parentDocumentId = parentDocumentId,
                        ).copy(deletedCopies = deletedCopyUris.toList())
                    }
                    val restore = resolveRestoreFolder(storage, rootFolderUri, parentDocumentId)
                        ?: return@withContext FileOperationResult.failure(
                            sourceUri = primarySource,
                            error = "Could not resolve the original folder",
                            parentDocumentId = parentDocumentId,
                        ).copy(deletedCopies = deletedCopyUris.toList())
                    val restoreFolder = restore.folder
                    val results = executeAllOrNothing(
                        storage = storage,
                        sourceUris = toRestore.map { Uri.parse(it) },
                        treeRootUri = rootFolderUri,
                        baseTargetFolder = restoreFolder,
                        sorting = false,
                        targetFolderLabel = restoreFolder.name ?: "original folder",
                        isMove = true,
                        parentDocumentId = parentDocumentId,
                        unresolvedSourceError = null,
                    )
                    val aggregated = aggregateBundleResults(
                        primarySourceUri = primarySource,
                        results = results,
                        parentDocumentId = parentDocumentId,
                    )
                    if (restore.fellBackToRoot && aggregated.success) {
                        aggregated.copy(
                            notice = "Restored to the opened folder — the original folder no longer exists",
                            deletedCopies = deletedCopyUris.toList(),
                        )
                    } else {
                        aggregated.copy(deletedCopies = deletedCopyUris.toList())
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to undo bundle move: $destinationUris", e)
                FileOperationResult.failure(primarySource, e.message, parentDocumentId)
                    .copy(deletedCopies = deletedCopyUris.toList())
            }
        }
    }

    /**
     * One result for a whole bundle: success when every member succeeded, partial (with the
     * union of [FileOperationResult.copiesOfSurvivingOriginals]) when any member is partial,
     * failure otherwise.
     */
    fun aggregateBundleResults(
        primarySourceUri: String,
        results: List<FileOperationResult>,
        parentDocumentId: String?,
    ): FileOperationResult {
        if (results.isEmpty()) {
            return FileOperationResult.failure(primarySourceUri, "No files in bundle", parentDocumentId)
        }
        val destUris = results.mapNotNull { it.destinationUri }
        val primaryDest = destUris.firstOrNull()
        val destNames = results.filter { it.destinationUri != null }.mapNotNull { it.destinationName }
        val primaryName = results.firstOrNull { it.destinationUri != null }?.destinationName
        return when {
            results.all { it.success } -> FileOperationResult.success(
                sourceUri = primarySourceUri,
                destinationUri = primaryDest,
                destinationUris = destUris,
                parentDocumentId = parentDocumentId,
                destinationName = primaryName,
                destinationNames = destNames,
            )
            results.any { it.partial } -> FileOperationResult.partial(
                sourceUri = primarySourceUri,
                destinationUri = primaryDest ?: "",
                error = results.firstNotNullOfOrNull { it.error }
                    ?: "Copied, but the original could not be removed",
                destinationUris = destUris,
                parentDocumentId = parentDocumentId,
                destinationName = primaryName,
                destinationNames = destNames,
                copiesOfSurvivingOriginals = results
                    .filter { it.partial }
                    .fold(emptyMap()) { acc, r -> acc + r.copiesOfSurvivingOriginals },
            )
            else -> FileOperationResult.failure(
                sourceUri = primarySourceUri,
                error = results.firstNotNullOfOrNull { it.error },
                parentDocumentId = parentDocumentId,
            )
        }
    }

    /** The folder an undo restores into, and whether it had to fall back to the opened folder. */
    data class RestoreFolder(val folder: DocumentFile, val fellBackToRoot: Boolean)

    /**
     * Resolve the folder identified by [parentDocumentId] — the provider's own document id of
     * the folder the photo came from — within [rootFolderUri].
     *
     * The id is never interpreted as a path: providers such as Downloads (`msf:…`), MTP and the
     * cloud ones hand out opaque ids, so the id is passed to the provider as it is
     * (`buildDocumentUriUsingTree`). Nothing is created during a restore. When the folder no
     * longer exists, the opened folder (tree root) is used and [RestoreFolder.fellBackToRoot]
     * lets the caller tell the user.
     */
    fun resolveRestoreFolder(
        storage: SafStorage,
        rootFolderUri: Uri,
        parentDocumentId: String?,
    ): RestoreFolder? {
        val rootDoc = storage.treeDocument(rootFolderUri) ?: return null
        if (parentDocumentId.isNullOrBlank()) return RestoreFolder(rootDoc, fellBackToRoot = false)

        val treeDocId = try {
            DocumentsContract.getTreeDocumentId(rootFolderUri)
        } catch (_: Exception) {
            null
        }
        if (parentDocumentId == treeDocId) return RestoreFolder(rootDoc, fellBackToRoot = false)

        val resolved = try {
            val subUri = DocumentsContract.buildDocumentUriUsingTree(rootFolderUri, parentDocumentId)
            storage.treeDocument(subUri)?.takeIf { it.exists() && it.isDirectory }
        } catch (_: Exception) {
            null
        }
        return if (resolved != null) {
            RestoreFolder(resolved, fellBackToRoot = false)
        } else {
            RestoreFolder(rootDoc, fellBackToRoot = true)
        }
    }

    // ── Bundle strategies ────────────────────────────────────────────────

    private fun resolveSources(
        storage: SafStorage,
        sourceUris: List<Uri>,
        baseTargetFolder: DocumentFile,
        sorting: Boolean,
        targetFoldersByKey: LinkedHashMap<String, DocumentFile>,
    ): List<ResolvedSource> {
        val docs = sourceUris.map { storage.singleDocument(it) }
        val bundleNames = docs.mapNotNull { it?.name }
        return sourceUris.mapIndexed { index, uri ->
            val doc = docs[index]
            val name = doc?.name
            if (name == null) {
                ResolvedSource(uri, doc, null, SINGLE_FOLDER_KEY, null)
            } else if (sorting) {
                val subfolder = subfolderRule.subfolderFor(name, bundleNames)
                // A RAW/ or JPEG/ folder that cannot be created leaves the member without a target:
                // it fails like an unresolvable source instead of landing in the Selection root and
                // splitting a sorted bundle without a word (AS-Q-1).
                val target = targetFoldersByKey[subfolder.name]
                    ?: subfolderIn(subfolder, baseTargetFolder)?.also { targetFoldersByKey[subfolder.name] = it }
                ResolvedSource(uri, doc, name, subfolder.name, target)
            } else {
                targetFoldersByKey.getOrPut(SINGLE_FOLDER_KEY) { baseTargetFolder }
                ResolvedSource(uri, doc, name, SINGLE_FOLDER_KEY, baseTargetFolder)
            }
        }
    }

    /** One listing per target folder (a single cursor query each), by the key [resolveSources] gave it. */
    private fun listTargetFolders(
        storage: SafStorage,
        targetFoldersByKey: Map<String, DocumentFile>,
    ): Map<String, FolderListing> = targetFoldersByKey.mapValues { (_, folder) ->
        val listing = queryFolderListing(storage, folder)
        removeStaleTemporaries(storage, folder, listing)
    }

    /**
     * Delete the temporaries an earlier, interrupted copy left in [folder] (only names ending in
     * [PARTIAL_SUFFIX]) and answer the listing without them. Safe here: transfers into one
     * destination are serialised, so no live copy of this engine owns one at this point.
     */
    private fun removeStaleTemporaries(
        storage: SafStorage,
        folder: DocumentFile,
        listing: FolderListing,
    ): FolderListing {
        val stale = listing.names.filter { it.endsWith(PARTIAL_SUFFIX) }
        if (stale.isEmpty()) return listing
        val gone = stale.filter { name ->
            try {
                val doc = findChild(storage, folder, name)
                doc == null || doc.delete() || !doc.exists()
            } catch (e: Exception) {
                Log.w(TAG, "Could not remove stale temporary $name", e)
                false
            }
        }.toSet()
        return FolderListing(listing.names - gone, listing.documentIds)
    }

    /**
     * True when every member already sits in the folder it would be filed into — a Selection
     * re-filed into itself. Nothing is copied, renamed or deleted then: FILE_OPERATIONS §1,
     * self-move guard (AS-D-5). Identity is the provider's document id, never a path or a name.
     */
    private fun allMembersInPlace(
        resolvedSources: List<ResolvedSource>,
        listings: Map<String, FolderListing>,
    ): Boolean = resolvedSources.isNotEmpty() && resolvedSources.all { src ->
        val folder = src.targetFolder ?: return@all false
        val listing = listings[src.folderKey] ?: return@all false
        if (src.uri.authority != folder.uri.authority) return@all false
        val documentId = try {
            DocumentsContract.getDocumentId(src.uri)
        } catch (_: Exception) {
            null
        }
        documentId != null && documentId in listing.documentIds
    }

    private fun collisionFreeNames(
        resolvedSources: List<ResolvedSource>,
        listings: Map<String, FolderListing>,
    ): Map<String, String> {
        val existingNamesByFolder = listings.mapValues { (_, listing) -> listing.names }
        val validNames = resolvedSources.mapNotNull { it.fileName }
        val folderKeyByName = resolvedSources
            .filter { it.fileName != null }
            .associate { it.fileName!! to it.folderKey }
        return BundleNaming.resolveCollisionFreeBundleNames(
            fileNames = validNames,
            primaryStem = validNames.firstOrNull()?.let(BundleNaming::extractPrimaryStem).orEmpty(),
            existingNamesByFolder = existingNamesByFolder,
            folderForFile = { folderKeyByName[it] ?: SINGLE_FOLDER_KEY },
        )
    }

    /** [BundleAtomicity.ALL_OR_NOTHING]: stage and verify every copy, then delete every source. */
    private suspend fun executeAllOrNothing(
        storage: SafStorage,
        sourceUris: List<Uri>,
        treeRootUri: Uri,
        baseTargetFolder: DocumentFile,
        sorting: Boolean,
        targetFolderLabel: String,
        isMove: Boolean,
        parentDocumentId: String?,
        unresolvedSourceError: String?,
    ): List<FileOperationResult> {
        val targetFoldersByKey = LinkedHashMap<String, DocumentFile>()
        val resolvedSources = resolveSources(storage, sourceUris, baseTargetFolder, sorting, targetFoldersByKey)

        if (resolvedSources.any { it.doc == null || it.fileName == null || it.targetFolder == null }) {
            return resolvedSources.map { src ->
                FileOperationResult.failure(
                    sourceUri = src.uri.toString(),
                    error = unresolvedSourceError ?: "Could not write to the $targetFolderLabel folder",
                    parentDocumentId = parentDocumentId,
                )
            }
        }

        val listings = listTargetFolders(storage, targetFoldersByKey)
        if (allMembersInPlace(resolvedSources, listings)) {
            val inPlace = resolvedSources.map { it.uri.toString() }
            return inPlace.map { uri ->
                FileOperationResult.success(
                    sourceUri = uri,
                    destinationUri = uri,
                    destinationUris = inPlace,
                    parentDocumentId = parentDocumentId,
                    destinationName = resolvedSources.first { it.uri.toString() == uri }.fileName,
                    destinationNames = resolvedSources.mapNotNull { it.fileName },
                )
            }
        }
        val desiredNames = collisionFreeNames(resolvedSources, listings)

        // Single-file fast path: attempt atomic DocumentsContract.moveDocument
        // when moving without a collision rename and the provider supports it.
        if (resolvedSources.size == 1 && isMove) {
            val single = resolvedSources.single()
            val name = single.fileName!!
            val desiredName = desiredNames[name] ?: name
            val targetFolder = single.targetFolder!!
            if (desiredName == name) {
                atomicMove(storage, single.uri, treeRootUri, targetFolder)?.let { movedStr ->
                    return listOf(
                        FileOperationResult.success(
                            sourceUri = single.uri.toString(),
                            destinationUri = movedStr,
                            destinationUris = listOf(movedStr),
                            parentDocumentId = parentDocumentId,
                            destinationName = name,
                        )
                    )
                }
            }
        }

        // Phase 1: Copy and byte-verify every member of the bundle before
        // deleting any source file. If any copy fails, clean up all newly
        // created destination files from this transaction and keep all sources intact.
        val stagedCopies = ArrayList<Pair<ResolvedSource, DocumentFile>>(resolvedSources.size)
        val unverifiedSources = HashSet<Uri>()
        for (src in resolvedSources) {
            val doc = src.doc!!
            val name = src.fileName!!
            val copyResult = try {
                copyToTargetFolder(
                    storage = storage,
                    sourceUri = src.uri,
                    targetFolder = src.targetFolder!!,
                    mimeType = doc.type ?: "application/octet-stream",
                    desiredName = desiredNames[name] ?: name,
                    selectionFolderName = targetFolderLabel,
                    syncRequired = isMove,
                )
            } catch (e: Exception) {
                // Never leave staged copies behind. A cancelled caller is gone and gets no
                // report; any other failure reports the copies that could not be removed.
                val strays = removeStagedCopies(stagedCopies)
                if (e is CancellationException) throw e
                Log.e(TAG, "Failed to copy ${src.uri}", e)
                return failedBundleResults(
                    resolvedSources, e.message ?: "Could not write to the $targetFolderLabel folder",
                    strays, isMove, targetFolderLabel, parentDocumentId,
                )
            }

            when (copyResult) {
                is CopyStepResult.Failure -> {
                    val strays = removeStagedCopies(stagedCopies)
                    copyResult.strays.firstOrNull()?.let { strays[src.uri] = it }
                    return failedBundleResults(
                        sources = resolvedSources,
                        reason = copyResult.reason,
                        strays = strays,
                        isMove = isMove,
                        folderLabel = targetFolderLabel,
                        parentDocumentId = parentDocumentId,
                    )
                }
                is CopyStepResult.Success -> {
                    stagedCopies.add(src to copyResult.destinationFile)
                    if (!copyResult.sourceVerified) unverifiedSources.add(src.uri)
                }
            }
        }

        val allDestUris = stagedCopies.map { (_, destDoc) -> destDoc.uri.toString() }
        val allDestNames = stagedCopies.map { (src, destDoc) -> destDoc.name ?: src.fileName!! }
        if (!isMove) {
            return stagedCopies.map { (src, destDoc) ->
                FileOperationResult.success(
                    sourceUri = src.uri.toString(),
                    destinationUri = destDoc.uri.toString(),
                    destinationUris = allDestUris,
                    parentDocumentId = parentDocumentId,
                    destinationName = destDoc.name ?: src.fileName,
                    destinationNames = allDestNames,
                )
            }
        }

        // Phase 2: All destination copies are verified on disk. Now delete all
        // source files; if any source deletion fails, keep the verified copies
        // and report a partial outcome.
        var anyDeleteFailed = false
        val survivingOriginals = LinkedHashMap<String, String>() // destination copy -> original kept
        // Once the first source is gone the bundle must be finished: a cancellation between two
        // deletes would drop the results of the members already moved and leave the rest as
        // originals plus copies, with no undo record (AS-D-2). The caller's cancellation is
        // rethrown at the next suspension point after the bundle is whole.
        withContext(NonCancellable) {
            for ((src, destDoc) in stagedCopies) {
                // A copy whose source size the provider never reported is not proven complete:
                // the original stays (AS-D-1).
                if (!unverifiedSources.contains(src.uri) && deleteSourceAfterVerifiedCopy(storage, src.uri)) {
                    continue
                }
                anyDeleteFailed = true
                survivingOriginals[destDoc.uri.toString()] = src.uri.toString()
            }
        }

        return if (!anyDeleteFailed) {
            stagedCopies.map { (src, destDoc) ->
                FileOperationResult.success(
                    sourceUri = src.uri.toString(),
                    destinationUri = destDoc.uri.toString(),
                    destinationUris = allDestUris,
                    parentDocumentId = parentDocumentId,
                    destinationName = destDoc.name ?: src.fileName,
                    destinationNames = allDestNames,
                )
            }
        } else {
            val partialError = if (unverifiedSources.isNotEmpty()) {
                "Copied to $targetFolderLabel — original kept, its size could not be verified"
            } else {
                "Copied to $targetFolderLabel — original could not be removed"
            }
            stagedCopies.map { (src, destDoc) ->
                FileOperationResult.partial(
                    sourceUri = src.uri.toString(),
                    destinationUri = destDoc.uri.toString(),
                    error = partialError,
                    destinationUris = allDestUris,
                    parentDocumentId = parentDocumentId,
                    copiesOfSurvivingOriginals = survivingOriginals,
                    destinationName = destDoc.name ?: src.fileName,
                    destinationNames = allDestNames,
                )
            }
        }
    }

    /** [BundleAtomicity.PER_FILE]: each member is transferred on its own under the bundle's names. */
    private suspend fun executePerFile(
        storage: SafStorage,
        sourceUris: List<Uri>,
        treeRootUri: Uri,
        selectionDir: DocumentFile,
        sorting: Boolean,
        folderName: String,
        isMove: Boolean,
        parentDocumentId: String?,
        unresolvedSourceError: String?,
    ): List<FileOperationResult> {
        val targetFoldersByKey = LinkedHashMap<String, DocumentFile>()
        val resolvedSources = resolveSources(storage, sourceUris, selectionDir, sorting, targetFoldersByKey)
        val listings = listTargetFolders(storage, targetFoldersByKey)
        if (allMembersInPlace(resolvedSources, listings)) {
            return resolvedSources.map { src ->
                val uri = src.uri.toString()
                FileOperationResult.success(uri, uri, parentDocumentId = parentDocumentId, destinationName = src.fileName)
            }
        }
        val desiredNames = collisionFreeNames(resolvedSources, listings)

        // A cancellation between two members would drop the results of the members already
        // moved (AS-D-2); the members' copies cannot be cancelled anyway, so finish the bundle.
        return withContext(NonCancellable) { resolvedSources.map { src ->
            val sourceStr = src.uri.toString()
            val doc = src.doc
            val name = src.fileName
            val targetFolder = src.targetFolder
            if (doc == null || name == null || targetFolder == null) {
                FileOperationResult.failure(
                    sourceStr,
                    unresolvedSourceError ?: "Could not write to the $folderName folder",
                    parentDocumentId,
                )
            } else {
                // B-SAF-1: a member that throws fails alone. Members already moved stay
                // reported as moved, so the caller never restores a photo that has left.
                try {
                    transferOne(
                        storage = storage,
                        sourceUri = src.uri,
                        sourceDoc = doc,
                        fileName = name,
                        desiredName = desiredNames[name] ?: name,
                        treeRootUri = treeRootUri,
                        targetFolder = targetFolder,
                        selectionFolderName = folderName,
                        isMove = isMove,
                        parentDocumentId = parentDocumentId,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to transfer $sourceStr", e)
                    FileOperationResult.failure(sourceStr, e.message, parentDocumentId)
                }
            }
        } }
    }

    private suspend fun transferOne(
        storage: SafStorage,
        sourceUri: Uri,
        sourceDoc: DocumentFile,
        fileName: String,
        desiredName: String,
        treeRootUri: Uri,
        targetFolder: DocumentFile,
        selectionFolderName: String,
        isMove: Boolean,
        parentDocumentId: String?,
    ): FileOperationResult {
        val source = sourceUri.toString()

        // Attempt atomic DocumentsContract.moveDocument when moving without a
        // collision rename and the provider supports FLAG_SUPPORTS_MOVE.
        if (isMove && desiredName == fileName) {
            atomicMove(storage, sourceUri, treeRootUri, targetFolder)?.let { moved ->
                return FileOperationResult.success(source, moved, parentDocumentId = parentDocumentId, destinationName = fileName)
            }
        }

        return when (
            val copyResult = copyToTargetFolder(
                storage = storage,
                sourceUri = sourceUri,
                targetFolder = targetFolder,
                mimeType = sourceDoc.type ?: "application/octet-stream",
                desiredName = desiredName,
                selectionFolderName = selectionFolderName,
                syncRequired = isMove,
            )
        ) {
            is CopyStepResult.Failure -> {
                val stray = copyResult.strays.firstOrNull()
                if (stray == null) {
                    FileOperationResult.failure(source, copyResult.reason, parentDocumentId)
                } else {
                    failedBundleResults(
                        sources = listOf(ResolvedSource(sourceUri, sourceDoc, fileName, "", targetFolder)),
                        reason = copyResult.reason,
                        strays = mapOf(sourceUri to stray),
                        isMove = isMove,
                        folderLabel = selectionFolderName,
                        parentDocumentId = parentDocumentId,
                    ).single()
                }
            }
            is CopyStepResult.Success -> {
                val destination = copyResult.destinationFile.uri.toString()
                if (!isMove ||
                    (copyResult.sourceVerified && deleteSourceAfterVerifiedCopy(storage, sourceUri))
                ) {
                    FileOperationResult.success(
                        source, destination, parentDocumentId = parentDocumentId,
                        destinationName = copyResult.destinationFile.name ?: desiredName,
                    )
                } else {
                    // The copy is verified on disk, so never delete it when source
                    // removal fails; report a partial outcome instead. A copy whose source
                    // size the provider never reported keeps its original (AS-D-1).
                    FileOperationResult.partial(
                        sourceUri = source,
                        destinationUri = destination,
                        error = if (copyResult.sourceVerified) {
                            "Copied to $selectionFolderName — original could not be removed"
                        } else {
                            "Copied to $selectionFolderName — original kept, its size could not be verified"
                        },
                        parentDocumentId = parentDocumentId,
                        destinationName = copyResult.destinationFile.name ?: desiredName,
                    )
                }
            }
        }
    }

    /** Delete the staged copies of a failed bundle; the ones that could not be deleted, by source. */
    private fun removeStagedCopies(
        stagedCopies: List<Pair<ResolvedSource, DocumentFile>>,
    ): LinkedHashMap<Uri, DocumentFile> {
        val strays = LinkedHashMap<Uri, DocumentFile>()
        stagedCopies.forEach { (staged, destDoc) ->
            if (!cleanUpFailedCopy(destDoc)) strays[staged.uri] = destDoc
        }
        return strays
    }

    /**
     * The results of a bundle whose copy failed. Every member whose copy could not be removed
     * again ([strays], by source) is a partial result that names the stray copy and the original
     * it belongs to, so the caller can offer the undo that deletes it and tell the user the
     * copy stayed in the folder (`docs/shared/FILE_OPERATIONS.md` §4, rollback failure, AS-D-3).
     * With no stray every member simply failed.
     */
    private fun failedBundleResults(
        sources: List<ResolvedSource>,
        reason: String,
        strays: Map<Uri, DocumentFile>,
        isMove: Boolean,
        folderLabel: String,
        parentDocumentId: String?,
    ): List<FileOperationResult> {
        if (strays.isEmpty()) {
            return sources.map { member ->
                FileOperationResult.failure(member.uri.toString(), reason, parentDocumentId)
            }
        }
        val name = sources.firstOrNull()?.fileName ?: "the photo"
        val error = if (isMove) {
            "Move interrupted — copies of $name stayed in $folderLabel/ and could not be removed; " +
                "the original is untouched"
        } else {
            "Copy interrupted — some copies of $name stayed in $folderLabel/ and could not be removed"
        }
        val strayUris = strays.values.map { it.uri.toString() }
        return sources.map { member ->
            val stray = strays[member.uri]
            if (stray == null) {
                FileOperationResult.failure(member.uri.toString(), error, parentDocumentId)
            } else {
                FileOperationResult.partial(
                    sourceUri = member.uri.toString(),
                    destinationUri = stray.uri.toString(),
                    error = error,
                    destinationUris = strayUris,
                    destinationName = stray.name,
                    destinationNames = strays.values.mapNotNull { it.name },
                    parentDocumentId = parentDocumentId,
                    copiesOfSurvivingOriginals = strays.entries.associate { (source, copy) ->
                        copy.uri.toString() to source.toString()
                    },
                )
            }
        }
    }

    // ── Primitives ───────────────────────────────────────────────────────

    /** The moved document's URI when the provider moved [sourceUri] atomically, else null. */
    private fun atomicMove(
        storage: SafStorage,
        sourceUri: Uri,
        treeRootUri: Uri,
        targetFolder: DocumentFile,
    ): String? {
        val resolver = storage.contentResolver
        val sourceParentUri = resolveSourceParentUri(sourceUri, treeRootUri)
        // The mover is consulted even without a parent (it answers false), as both products did.
        if (!documentMover.canMoveDocument(resolver, sourceUri, sourceParentUri, targetFolder.uri) ||
            sourceParentUri == null
        ) {
            return null
        }
        return documentMover.moveDocument(
            contentResolver = resolver,
            sourceUri = sourceUri,
            sourceParentUri = sourceParentUri,
            targetFolderUri = targetFolder.uri,
        )?.toString()
    }

    private suspend fun deleteSourceAfterVerifiedCopy(storage: SafStorage, sourceUri: Uri): Boolean = try {
        delete(storage, sourceUri)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Failed to delete source after verified copy: $sourceUri", e)
        false
    }

    /** Drop the Selection marker into [selectionDir] (best effort; never fails a transfer). */
    internal fun ensureSelectionMarker(storage: SafStorage, selectionDir: DocumentFile) {
        try {
            if (findChild(storage, selectionDir, SELECTION_MARKER_FILE_NAME) == null) {
                selectionDir.createFile("application/octet-stream", SELECTION_MARKER_FILE_NAME)
            }
        } catch (e: Exception) {
            Log.d(TAG, "Could not create $SELECTION_MARKER_FILE_NAME in ${selectionDir.uri}: ${e.message}")
        }
    }

    /**
     * The folder [folderName] inside [destRoot], found or created. A folder that was resolved
     * before is kept per destination and only re-checked with one query for its own type, so a
     * transfer into a camera folder of thousands of photographs never lists it (JP-P-1). A
     * folder that has disappeared since is looked up again, and created when it is gone.
     */
    private fun resolveSelectionDir(
        storage: SafStorage,
        destRoot: DocumentFile,
        rootUri: Uri,
        folderName: String,
    ): DocumentFile? {
        val key = FolderAccessManager.canonicalUri(rootUri.toString()) + "\u0000" + folderName
        selectionDirs[key]?.let { cachedUri ->
            val cached = storage.treeDocument(cachedUri)?.takeIf { it.uri == cachedUri }
            if (cached != null && try { cached.isDirectory } catch (_: Exception) { false }) return cached
            selectionDirs.remove(key)
        }
        val dir = findChild(storage, destRoot, folderName) ?: destRoot.createDirectory(folderName)
        if (dir != null && dir.isDirectory) selectionDirs[key] = dir.uri
        return dir
    }

    /**
     * The child of [parent] called [name], or null. One cursor query over the children's ids and
     * names instead of `DocumentFile.findFile`, which lists the children and then asks the
     * provider for every child's name one by one (JP-P-1). Falls back to `findFile` when the
     * provider offers no cursor.
     */
    internal fun findChild(storage: SafStorage, parent: DocumentFile, name: String): DocumentFile? {
        val childrenUri = childrenUriOf(parent.uri)
        if (childrenUri != null) {
            try {
                val found = storage.contentResolver.query(
                    childrenUri,
                    arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    if (idIndex < 0 || nameIndex < 0) return@use null
                    var documentId: String? = null
                    while (documentId == null && cursor.moveToNext()) {
                        if (!cursor.isNull(nameIndex) && cursor.getString(nameIndex) == name) {
                            documentId = cursor.getString(idIndex)
                        }
                    }
                    FoundChild(documentId)
                }
                if (found != null) {
                    val documentId = found.documentId ?: return null
                    val childUri = DocumentsContract.buildDocumentUriUsingTree(parent.uri, documentId)
                    // `DocumentFile.fromTreeUri` silently answers the tree root when it does not
                    // recognise the authority as a documents provider (not visible, not registered):
                    // trust the document only when it is the one asked for.
                    storage.treeDocument(childUri)?.takeIf { it.uri == childUri }?.let { return it }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cursor lookup of $name failed in ${parent.uri}, falling back to findFile", e)
            }
        }
        return parent.findFile(name)
    }

    private class FoundChild(val documentId: String?)

    /**
     * Stream-copy [sourceUri] into [targetFolder] as [desiredName], verifying
     * both the created display name and the destination byte size before
     * reporting success.
     */
    private fun copyToTargetFolder(
        storage: SafStorage,
        sourceUri: Uri,
        targetFolder: DocumentFile,
        mimeType: String,
        desiredName: String,
        selectionFolderName: String,
        syncRequired: Boolean,
    ): CopyStepResult {
        // Written under a temporary name and renamed once complete and verified, so a copy cut
        // short (process death, card pulled) never leaves a truncated file under its final name
        // (H-JP-1). The temporary has no media type of its own: a provider adds the extension of
        // the type to a name that lacks it, which would hide the suffix.
        val temporary = targetFolder.createFile("application/octet-stream", desiredName + PARTIAL_SUFFIX)
        if (temporary != null && temporary.name == desiredName + PARTIAL_SUFFIX &&
            supportsRename(storage, temporary)
        ) {
            return copyViaTemporary(storage, sourceUri, temporary, desiredName, selectionFolderName, syncRequired)
        }
        // A provider that cannot rename (or renames the temporary on creation): copy straight to
        // the final name and remove it when the copy fails, as before.
        if (temporary != null) cleanUpFailedCopy(temporary)

        val destFile = targetFolder.createFile(mimeType, desiredName)
            ?: return CopyStepResult.Failure("Could not write to the $selectionFolderName folder")

        // Guard against a SAF provider silently auto-renaming the created file
        // (e.g. "IMG_0001 (1).CR3") on a race, which would break companion pairing.
        val actualName = destFile.name
        if (!actualName.isNullOrEmpty() && !actualName.equals(desiredName, ignoreCase = true)) {
            return failedCopy(
                destFile,
                "Provider renamed destination file to '$actualName' instead of '$desiredName'",
            )
        }
        return writeAndVerify(storage, sourceUri, destFile, selectionFolderName, syncRequired)
    }

    private fun supportsRename(storage: SafStorage, doc: DocumentFile): Boolean = try {
        storage.contentResolver.query(
            doc.uri,
            arrayOf(DocumentsContract.Document.COLUMN_FLAGS),
            null,
            null,
            null,
        )?.use { cursor ->
            val index = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS)
            index >= 0 && cursor.moveToFirst() && !cursor.isNull(index) &&
                (cursor.getInt(index) and DocumentsContract.Document.FLAG_SUPPORTS_RENAME) != 0
        } ?: false
    } catch (_: Exception) {
        false
    }

    /** Copy into [temporary], verify it, then give it the final name [desiredName]. */
    private fun copyViaTemporary(
        storage: SafStorage,
        sourceUri: Uri,
        temporary: DocumentFile,
        desiredName: String,
        selectionFolderName: String,
        syncRequired: Boolean,
    ): CopyStepResult {
        val written = writeAndVerify(storage, sourceUri, temporary, selectionFolderName, syncRequired)
        if (written !is CopyStepResult.Success) return written
        val renamed = try {
            temporary.renameTo(desiredName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not rename ${temporary.uri} to $desiredName", e)
            false
        }
        if (!renamed) return failedCopy(temporary, "Could not write to the $selectionFolderName folder")
        // The provider answers a taken name with "name (1).ext" (a writer that raced us): that
        // would break companion pairing, so the copy fails and only our document is removed.
        val actualName = temporary.name
        if (!actualName.isNullOrEmpty() && !actualName.equals(desiredName, ignoreCase = true)) {
            return failedCopy(
                temporary,
                "Provider renamed destination file to '$actualName' instead of '$desiredName'",
            )
        }
        // The first flush saved the bytes under the temporary name. The final name must be on the
        // storage too before a move removes the source: after a power cut the only copy would
        // otherwise carry the temporary name, which the next transfer cleans up.
        if (syncRequired && temporary.uri.authority in deviceStorageAuthorities) {
            try {
                syncCopy(storage.contentResolver, temporary.uri)
            } catch (e: java.io.IOException) {
                Log.e(TAG, "Could not flush the renamed copy ${temporary.uri}", e)
                return failedCopy(temporary, e.message ?: "Could not write to the $selectionFolderName folder")
            }
        }
        return CopyStepResult.Success(temporary, sourceVerified = written.sourceVerified)
    }

    /**
     * Stream [sourceUri] into [destFile] and verify the byte count; a failed copy is removed.
     *
     * The copy is flushed to its storage (`fsync`) when [syncRequired] (a move: its source is
     * removed next, so an unflushed copy must not be all that is left) or when the policy asks for
     * the destination (removable media). A real I/O failure of the flush ([SyncFailure]) fails the
     * copy: it is not verified, the source stays. A provider that cannot sync is accepted.
     */
    private fun writeAndVerify(
        storage: SafStorage,
        sourceUri: Uri,
        destFile: DocumentFile,
        selectionFolderName: String,
        syncRequired: Boolean,
    ): CopyStepResult {
        val resolver = storage.contentResolver
        val sourceSize = querySourceSize(resolver, sourceUri)
        var bytesCopied = -1L

        try {
            resolver.openInputStream(sourceUri)?.use { input ->
                resolver.openOutputStream(destFile.uri)?.use { output ->
                    bytesCopied = input.copyTo(output)
                    output.flush()
                }
            }
            if (bytesCopied >= 0L && shouldSync(destFile.uri, syncRequired)) {
                syncCopy(resolver, destFile.uri)
            }
        } catch (e: CancellationException) {
            // Never leave a half-written file in the Selection: a truncated photograph that
            // looks filed is worse than a failed move. (The caller is gone: nothing to report to.)
            cleanUpFailedCopy(destFile)
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to copy $sourceUri", e)
            return failedCopy(destFile, e.message ?: "Could not write to the $selectionFolderName folder")
        }

        if (bytesCopied < 0L) {
            // Streams could not be opened — remove the empty placeholder file.
            return failedCopy(destFile, "Could not write to the $selectionFolderName folder")
        }

        // A provider that reports no size (null, or 0 as many do) cannot vouch for the stream: the
        // copy is then only as long as what was read. Never accept an empty one, and let the
        // caller know the source was not size-verified so a move keeps it (AS-D-1).
        if (sourceSize == null && bytesCopied == 0L) {
            return failedCopy(destFile, "Copied file size mismatch")
        }
        val expectedSize = sourceSize ?: bytesCopied
        if ((sourceSize != null && bytesCopied != sourceSize) || destFile.length() != expectedSize) {
            return failedCopy(destFile, "Copied file size mismatch")
        }

        return CopyStepResult.Success(destFile, sourceVerified = sourceSize != null)
    }

    /**
     * The size the provider reports for [sourceUri], or null when it reports none (null or 0:
     * an unknown size, since no photograph is empty).
     */
    private fun querySourceSize(resolver: android.content.ContentResolver, sourceUri: Uri): Long? = try {
        resolver.query(
            sourceUri,
            arrayOf(DocumentsContract.Document.COLUMN_SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            val index = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) cursor.getLong(index) else null
        }?.takeIf { it > 0L }
    } catch (_: Exception) {
        null
    }

    /** The URI listing the children of the folder [folderUri] names, or null for a non-tree URI. */
    private fun childrenUriOf(folderUri: Uri): Uri? = try {
        DocumentsContract.buildChildDocumentsUriUsingTree(folderUri, DocumentsContract.getDocumentId(folderUri))
    } catch (_: Exception) {
        try {
            DocumentsContract.buildChildDocumentsUriUsingTree(folderUri, DocumentsContract.getTreeDocumentId(folderUri))
        } catch (_: Exception) {
            null
        }
    }

    /** The names and provider document ids of the children of one folder. */
    internal class FolderListing(val names: Set<String>, val documentIds: Set<String>)

    /**
     * List the children of [targetFolder] (display names and document ids) using a **single**
     * `ContentResolver` cursor query, falling back to [DocumentFile.listFiles] only when
     * [targetFolder] is not backed by a tree document URI.
     */
    internal fun queryFolderListing(
        storage: SafStorage,
        targetFolder: DocumentFile,
    ): FolderListing {
        val folderUri = targetFolder.uri
        val childrenUri = childrenUriOf(folderUri)

        if (childrenUri != null) {
            try {
                storage.contentResolver.query(
                    childrenUri,
                    arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    if (nameIndex >= 0) {
                        val names = LinkedHashSet<String>(cursor.count.coerceAtLeast(0))
                        val ids = HashSet<String>()
                        while (cursor.moveToNext()) {
                            if (!cursor.isNull(nameIndex)) {
                                cursor.getString(nameIndex)?.let { names.add(it) }
                            }
                            if (idIndex >= 0 && !cursor.isNull(idIndex)) {
                                cursor.getString(idIndex)?.let { ids.add(it) }
                            }
                        }
                        return FolderListing(names, ids)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cursor query for existing names failed in $folderUri, falling back to listFiles", e)
            }
        }

        return try {
            val children = targetFolder.listFiles()
            FolderListing(
                names = children.mapNotNull { it.name }.toSet(),
                documentIds = children.mapNotNull {
                    try {
                        DocumentsContract.getDocumentId(it.uri)
                    } catch (_: Exception) {
                        null
                    }
                }.toSet(),
            )
        } catch (e: Exception) {
            Log.w(TAG, "Fallback listFiles failed in $folderUri", e)
            FolderListing(emptySet(), emptySet())
        }
    }

    /**
     * Derive the parent document URI of [sourceUri] within [treeFolderUri] when
     * the document ID encodes a slash-separated relative path or sits at the
     * root of the opened tree.
     */
    internal fun resolveSourceParentUri(sourceUri: Uri, treeFolderUri: Uri): Uri? {
        val authority = sourceUri.authority ?: return null
        if (authority != treeFolderUri.authority) return null
        val sourceDocId = try {
            DocumentsContract.getDocumentId(sourceUri)
        } catch (_: Exception) {
            null
        } ?: return null

        val parentDocId = if (sourceDocId.contains('/')) {
            sourceDocId.substringBeforeLast('/')
        } else {
            try {
                DocumentsContract.getTreeDocumentId(treeFolderUri)
            } catch (_: Exception) {
                null
            }
        } ?: return null

        return try {
            DocumentsContract.buildDocumentUriUsingTree(treeFolderUri, parentDocId)
        } catch (_: Exception) {
            try {
                DocumentsContract.buildDocumentUri(authority, parentDocId)
            } catch (_: Exception) {
                null
            }
        }
    }

    /** Remove a copy that failed; false when it is still there (AS-D-3), never throws. */
    internal fun cleanUpFailedCopy(destFile: DocumentFile): Boolean = try {
        destFile.delete() || !destFile.exists()
    } catch (e: Exception) {
        Log.w(TAG, "Could not clean up failed copy: ${destFile.uri}", e)
        false
    }

    /** A move's copy is flushed on the device's own storage; any copy when the policy asks (see [deviceStorageAuthorities]). */
    private fun shouldSync(uri: Uri, syncRequired: Boolean): Boolean =
        (syncRequired && uri.authority in deviceStorageAuthorities) || policy.syncDestination(uri)

    /**
     * Flush the written copy. A provider that has no file descriptor to sync, or whose descriptor
     * cannot be synced (`EINVAL`), is accepted: there is nothing to do. A real I/O failure
     * (`EIO`, `ENOSPC`, `EDQUOT`, as an `ErrnoException`) is thrown, so the caller fails the copy
     * and keeps the source. A failure that carries no errno (a bare `SyncFailedException`, which
     * the default `Os.fsync` does not produce) cannot be told apart from "cannot sync" and is accepted.
     */
    private fun syncCopy(resolver: android.content.ContentResolver, uri: Uri) {
        try {
            resolver.openFileDescriptor(uri, "rw")?.use { pfd -> fileSync(pfd.fileDescriptor) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (SyncFailure.isRealIoFailure(e)) {
                throw java.io.IOException("The copy could not be flushed to storage", e)
            }
            Log.w(TAG, "$uri cannot be flushed; accepted", e)
        }
    }

    /** A failed copy: the half-written [destFile] is removed, or reported as a stray when it cannot be. */
    private fun failedCopy(destFile: DocumentFile, reason: String): CopyStepResult.Failure =
        if (cleanUpFailedCopy(destFile)) {
            CopyStepResult.Failure(reason)
        } else {
            CopyStepResult.Failure(reason, strays = listOf(destFile))
        }

    /**
     * The `RAW/` or `JPEG/` folder inside [selectionDir] (found or created), [selectionDir] itself
     * for [SelectionSubfolder.ROOT], or null when the subfolder cannot be created.
     */
    internal fun subfolderIn(subfolder: SelectionSubfolder, selectionDir: DocumentFile): DocumentFile? {
        fun sub(name: String): DocumentFile? =
            selectionDir.findFile(name) ?: selectionDir.createDirectory(name)
        return when (subfolder) {
            SelectionSubfolder.RAW -> sub(RAW_SUBFOLDER)
            SelectionSubfolder.JPEG -> sub(JPEG_SUBFOLDER)
            SelectionSubfolder.ROOT -> selectionDir
        }
    }
}
