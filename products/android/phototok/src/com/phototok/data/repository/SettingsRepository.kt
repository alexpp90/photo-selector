package com.phototok.data.repository

import android.content.Context
import android.net.Uri
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.photoselector.core.storage.SourceKind
import com.photoselector.saf.FolderAccessManager
import com.photoselector.saf.FolderAccessPurpose
import com.phototok.data.model.AppSettings
import com.phototok.data.model.PhoneSettings
import com.phototok.data.model.RecentPath
import com.phototok.data.model.SourceSettings
import com.phototok.domain.CollectionAction
import com.phototok.domain.FeedOrderMode
import com.phototok.domain.FileTypeFilter
import com.phototok.domain.FirstRunHint
import com.phototok.domain.FolderScanInfo
import com.phototok.domain.ProModePolicy
import com.phototok.domain.UiText
import com.phototok.domain.SwipeAction
import com.phototok.domain.SwipeRightVerb
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** An unreadable settings file starts over empty instead of crashing every launch (JP-B-20). */
internal fun settingsCorruptionHandler() = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler<Preferences> {
    androidx.datastore.preferences.core.emptyPreferences()
}

internal val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "phototok_settings",
    corruptionHandler = settingsCorruptionHandler(),
    // Schema migration runs before the first read or write, so no reader sees an unmigrated store.
    produceMigrations = { SettingsRepository.dataStoreMigrations },
)

@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val folderAccessManager: FolderAccessManager,
) {

    constructor(context: Context) : this(context, FolderAccessManager(context))

    companion object {
        private const val TAG = "SettingsRepository"
        const val CURRENT_SCHEMA_VERSION = 3

        internal val KEY_SETTINGS_SCHEMA_VERSION = intPreferencesKey("settings_schema_version")
        internal val KEY_PRO_MODE = booleanPreferencesKey("pro_mode")
        internal val KEY_PRO_MODE_EVER_ENABLED = booleanPreferencesKey("pro_mode_ever_enabled")

        /** The tree the Casual SD/camera import copies into (the phone's camera folder), once granted. */
        internal val KEY_CASUAL_CAMERA_TARGET_URI = stringPreferencesKey("casual_camera_target_uri")
        private val KEY_SELECTION_FOLDER_NAME = stringPreferencesKey("selection_folder_name")
        private val KEY_SORTING_ENABLED = booleanPreferencesKey("sorting_enabled")
        private val KEY_LAST_FOLDER_URI = stringPreferencesKey("last_folder_uri")

        private val KEY_COLLECTION_ACTION = stringPreferencesKey("collection_action")
        private val KEY_COLLECTION_URI = stringPreferencesKey("collection_uri")
        private val KEY_LEFT_SWIPE_ACTION = stringPreferencesKey("left_swipe_action")
        private val KEY_LEFT_SWIPE_URI = stringPreferencesKey("left_swipe_uri")
        private val KEY_DIRECT_DELETE_CONFIRM = booleanPreferencesKey("direct_delete_confirm")
        private val KEY_SORT_BY_ORIENTATION = booleanPreferencesKey("sort_by_orientation")
        private val KEY_RANDOMIZE_ORDER = booleanPreferencesKey("randomize_order")
        private val KEY_GESTURE_TUTORIAL_TS = longPreferencesKey("gesture_tutorial_ts")
        private val KEY_FILE_TYPE_FILTER = stringPreferencesKey("file_type_filter")
        private val KEY_SHOW_EXIF_OVERLAY = booleanPreferencesKey("show_exif_overlay")
        private val KEY_MOVE_RELATED_FILES = booleanPreferencesKey("move_related_files")
        private val KEY_RECENT_PATHS_ENABLED = booleanPreferencesKey("recent_paths_enabled")
        private val KEY_RECENT_PATHS_COUNT = intPreferencesKey("recent_paths_count")
        private val KEY_RECENT_PATHS = stringPreferencesKey("recent_paths")
        private val KEY_SEEN_FIRST_RUN_HINTS = stringSetPreferencesKey("seen_first_run_hints")
        private val KEY_LAST_APP_USED_TS = longPreferencesKey("last_app_used_ts")
        private val KEY_CELEBRATIONS_ENABLED = booleanPreferencesKey("celebrations_enabled")
        private val KEY_CLOUD_INHERITS_PHONE = booleanPreferencesKey("cloud_inherits_phone")
        private val KEY_PERSISTED_PENDING_DELETE_URIS = stringSetPreferencesKey("persisted_pending_delete_uris")

        const val DEFAULT_SELECTION_FOLDER_NAME = "Selection"
        const val DEFAULT_SORTING_ENABLED = false
        const val DEFAULT_RECENT_PATHS_COUNT = 3
        private const val MAX_STORED_RECENT_PATHS = RecentPathCodec.MAX_STORED

        private fun SourceKind.keyPrefix(): String = when (this) {
            SourceKind.PHONE_LIBRARY -> "phone"
            SourceKind.REMOVABLE -> "removable"
            SourceKind.CAMERA_MTP -> "camera_mtp"
            SourceKind.CLOUD_OTHER -> "cloud"
        }

        internal fun swipeRightVerbKey(kind: SourceKind) =
            stringPreferencesKey("source_${kind.keyPrefix()}_swipe_right_verb")

        internal fun swipeLeftVerbKey(kind: SourceKind) =
            stringPreferencesKey("source_${kind.keyPrefix()}_swipe_left_verb")

        internal fun feedOrderKey(kind: SourceKind) =
            stringPreferencesKey("source_${kind.keyPrefix()}_feed_order")

        internal fun fileTypeFilterKey(kind: SourceKind) =
            stringPreferencesKey("source_${kind.keyPrefix()}_file_type_filter")

        internal fun moveRelatedFilesKey(kind: SourceKind) =
            booleanPreferencesKey("source_${kind.keyPrefix()}_move_related_files")

        internal fun collectionUriKey(kind: SourceKind) =
            stringPreferencesKey("source_${kind.keyPrefix()}_collection_uri")

        internal fun leftSwipeUriKey(kind: SourceKind) =
            stringPreferencesKey("source_${kind.keyPrefix()}_left_swipe_uri")

        internal fun directDeleteConfirmKey(kind: SourceKind) =
            booleanPreferencesKey("source_${kind.keyPrefix()}_direct_delete_confirm")

        // ── Schema migration ──────────────────────────────────────────────

        /**
         * Brings the stored preferences to [CURRENT_SCHEMA_VERSION]. Idempotent, additive and
         * non-destructive: a key is only ever added, never deleted or overwritten, so removed or
         * legacy keys stay readable and nothing a user set is lost on update.
         *
         * - below 2: the legacy flat keys reach the PHONE per-source keys ([migrateLegacyKeysToPhone]);
         * - below 3: `pro_mode` is decided once ([migrateToV3]).
         */
        internal fun applyMigrations(prefs: MutablePreferences) {
            val currentVersion = prefs[KEY_SETTINGS_SCHEMA_VERSION] ?: 0
            if (currentVersion >= CURRENT_SCHEMA_VERSION) return
            if (currentVersion < 2) migrateLegacyKeysToPhone(prefs)
            if (currentVersion < 3) migrateToV3(prefs)
            prefs[KEY_SETTINGS_SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
        }

        /**
         * The v1 to v2 step (it never ran in production before schema 3): every legacy flat key that
         * exists is copied into the PHONE per-source key, but only where that key is absent.
         * Absent keys are not seeded (reads fall back to the same code defaults) and the legacy
         * keys are kept.
         */
        internal fun migrateLegacyKeysToPhone(prefs: MutablePreferences) {
            val phone = SourceKind.PHONE_LIBRARY
            prefs[KEY_COLLECTION_ACTION]?.let { legacy ->
                if (prefs[swipeRightVerbKey(phone)] == null) {
                    prefs[swipeRightVerbKey(phone)] = CollectionAction.fromKey(legacy).toSwipeRightVerb().key
                }
            }
            prefs[KEY_LEFT_SWIPE_ACTION]?.let { legacy ->
                if (prefs[swipeLeftVerbKey(phone)] == null) {
                    prefs[swipeLeftVerbKey(phone)] = SwipeAction.fromKey(legacy).key
                }
            }
            val legacySort = prefs[KEY_SORT_BY_ORIENTATION]
            val legacyRandom = prefs[KEY_RANDOMIZE_ORDER]
            if ((legacySort != null || legacyRandom != null) && prefs[feedOrderKey(phone)] == null) {
                prefs[feedOrderKey(phone)] = FeedOrderMode.fromLegacy(
                    randomize = legacyRandom ?: false,
                    sortByOrientation = legacySort ?: false,
                ).key
            }
            prefs[KEY_FILE_TYPE_FILTER]?.let { legacy ->
                if (prefs[fileTypeFilterKey(phone)] == null) {
                    prefs[fileTypeFilterKey(phone)] = FileTypeFilter
                        .fromKey(legacy, SourceSettings.defaultFor(phone).fileTypeFilter).key
                }
            }
            prefs[KEY_MOVE_RELATED_FILES]?.let { legacy ->
                if (prefs[moveRelatedFilesKey(phone)] == null) prefs[moveRelatedFilesKey(phone)] = legacy
            }
            prefs[KEY_COLLECTION_URI]?.let { legacy ->
                if (prefs[collectionUriKey(phone)] == null) prefs[collectionUriKey(phone)] = legacy
            }
            prefs[KEY_LEFT_SWIPE_URI]?.let { legacy ->
                if (prefs[leftSwipeUriKey(phone)] == null) prefs[leftSwipeUriKey(phone)] = legacy
            }
        }

        /**
         * The v2 to v3 step: decide `pro_mode` once, so nothing changes for an existing user.
         * A user who already runs on non-Casual values, or who has used an SD card or camera,
         * starts in Pro mode (and the one-time Pro defaults are marked as applied, so no value
         * is touched); everyone else, including a fresh install, starts in Casual. An existing
         * `pro_mode` is never overwritten.
         */
        internal fun migrateToV3(prefs: MutablePreferences) {
            if (prefs[KEY_PRO_MODE] != null) return
            val startInPro = ProModePolicy.shouldStartInPro(storedProSettingsOf(prefs))
            prefs[KEY_PRO_MODE] = startInPro
            if (startInPro) prefs[KEY_PRO_MODE_EVER_ENABLED] = true
        }

        /** The Pro-only values as stored (ungated), for the migration decision. */
        internal fun storedProSettingsOf(prefs: Preferences): ProModePolicy.StoredProSettings =
            ProModePolicy.StoredProSettings(
                perKind = listOf(
                    SourceKind.PHONE_LIBRARY,
                    SourceKind.REMOVABLE,
                    SourceKind.CAMERA_MTP,
                    SourceKind.CLOUD_OTHER,
                ).associateWith { storedSourceSettingsOf(prefs, it) },
                cloudInheritsPhone = prefs[KEY_CLOUD_INHERITS_PHONE] ?: true,
                selectionFolderName = prefs[KEY_SELECTION_FOLDER_NAME] ?: DEFAULT_SELECTION_FOLDER_NAME,
                sortingEnabled = prefs[KEY_SORTING_ENABLED] ?: DEFAULT_SORTING_ENABLED,
                showExifOverlay = prefs[KEY_SHOW_EXIF_OVERLAY] ?: false,
                recentPathsEnabled = prefs[KEY_RECENT_PATHS_ENABLED] ?: true,
                recentPathsCount = prefs[KEY_RECENT_PATHS_COUNT] ?: DEFAULT_RECENT_PATHS_COUNT,
                hasCardOrCameraRecent = RecentPathCodec.decode(prefs[KEY_RECENT_PATHS])
                    .any { it.kind == SourceKind.REMOVABLE || it.kind == SourceKind.CAMERA_MTP },
            )

        /**
         * Runs [applyMigrations] before the DataStore's first read or write, so no reader ever sees an
         * unmigrated store and a Pro user never flashes through Casual.
         */
        internal val dataStoreMigrations: List<DataMigration<Preferences>> get() = listOf(schemaMigration)

        internal val schemaMigration = object : DataMigration<Preferences> {
            override suspend fun shouldMigrate(currentData: Preferences): Boolean =
                (currentData[KEY_SETTINGS_SCHEMA_VERSION] ?: 0) < CURRENT_SCHEMA_VERSION

            override suspend fun migrate(currentData: Preferences): Preferences =
                currentData.toMutablePreferences().also { applyMigrations(it) }

            override suspend fun cleanUp() = Unit
        }

        // ── Effective (gated) readers ─────────────────────────────────────

        /** Pro mode as stored; a missing key is [ProModePolicy.DEFAULT_PRO_MODE] (Casual). */
        internal fun proModeOf(prefs: Preferences): Boolean =
            prefs[KEY_PRO_MODE] ?: ProModePolicy.DEFAULT_PRO_MODE

        /** The per-source settings exactly as stored (code defaults for absent keys), no gate. */
        internal fun storedSourceSettingsOf(prefs: Preferences, kind: SourceKind): SourceSettings {
            val def = SourceSettings.defaultFor(kind)
            return SourceSettings(
                swipeRightVerb = SwipeRightVerb.fromKey(
                    prefs[swipeRightVerbKey(kind)],
                    def.swipeRightVerb,
                ),
                swipeLeftVerb = prefs[swipeLeftVerbKey(kind)]
                    ?.let { SwipeAction.fromKey(it) }
                    ?: def.swipeLeftVerb,
                feedOrderMode = FeedOrderMode.fromKey(
                    prefs[feedOrderKey(kind)],
                    def.feedOrderMode,
                ),
                fileTypeFilter = FileTypeFilter.fromKey(
                    prefs[fileTypeFilterKey(kind)],
                    def.fileTypeFilter,
                ),
                moveRelatedFiles = prefs[moveRelatedFilesKey(kind)] ?: def.moveRelatedFiles,
                directDeleteConfirmEnabled = prefs[directDeleteConfirmKey(kind)]
                    ?: prefs[KEY_DIRECT_DELETE_CONFIRM]
                    ?: def.directDeleteConfirmEnabled,
                collectionUri = prefs[collectionUriKey(kind)],
                leftSwipeUri = prefs[leftSwipeUriKey(kind)],
            )
        }

        /** The settings that act for [kind]: stored in Pro mode, Casual otherwise (cloud inherits phone). */
        internal fun sourceSettingsOf(prefs: Preferences, kind: SourceKind): SourceSettings {
            val pro = proModeOf(prefs)
            val inherits = ProModePolicy.effectiveCloudInheritsPhone(
                prefs[KEY_CLOUD_INHERITS_PHONE] ?: true,
                pro,
            )
            val effectiveKind = if (kind == SourceKind.CLOUD_OTHER && inherits) SourceKind.PHONE_LIBRARY else kind
            val effective = ProModePolicy.effective(storedSourceSettingsOf(prefs, effectiveKind), effectiveKind, pro)
            // A Casual card import keeps its own subfolder; every other source files into the
            // configured Selection folder name (Pro) or `Selection` (Casual).
            if (effective.importToPhoneCamera) return effective
            return effective.copy(
                selectionSubfolder = ProModePolicy.effectiveSelectionFolderName(
                    prefs[KEY_SELECTION_FOLDER_NAME] ?: DEFAULT_SELECTION_FOLDER_NAME,
                    pro,
                ),
            )
        }

        internal fun appSettingsOf(prefs: Preferences): AppSettings {
            val pro = proModeOf(prefs)
            return AppSettings(
                selectionFolderName = ProModePolicy.effectiveSelectionFolderName(
                    prefs[KEY_SELECTION_FOLDER_NAME] ?: DEFAULT_SELECTION_FOLDER_NAME,
                    pro,
                ),
                sortingEnabled = ProModePolicy.effectiveSortingEnabled(
                    prefs[KEY_SORTING_ENABLED] ?: DEFAULT_SORTING_ENABLED,
                    pro,
                ),
                directDeleteConfirmEnabled = prefs[KEY_DIRECT_DELETE_CONFIRM] ?: true,
                showExifOverlay = ProModePolicy.effectiveShowExifOverlay(prefs[KEY_SHOW_EXIF_OVERLAY] ?: false, pro),
                recentPathsEnabled = ProModePolicy.effectiveRecentPathsEnabled(
                    prefs[KEY_RECENT_PATHS_ENABLED] ?: true,
                    pro,
                ),
                recentPathsCount = ProModePolicy.effectiveRecentPathsCount(
                    prefs[KEY_RECENT_PATHS_COUNT] ?: DEFAULT_RECENT_PATHS_COUNT,
                    pro,
                ),
                recentPaths = RecentPathCodec.decode(prefs[KEY_RECENT_PATHS]),
                seenFirstRunHints = prefs[KEY_SEEN_FIRST_RUN_HINTS] ?: emptySet(),
                celebrationsEnabled = prefs[KEY_CELEBRATIONS_ENABLED] ?: true,
                cloudInheritsPhone = ProModePolicy.effectiveCloudInheritsPhone(
                    prefs[KEY_CLOUD_INHERITS_PHONE] ?: true,
                    pro,
                ),
                proMode = pro,
            )
        }

        /**
         * Map raw preferences to the typed settings snapshot. Companion-level and
         * internal so the mapping is unit-testable without a DataStore instance. Every value is
         * the effective one (see [ProModePolicy]); `proMode` says which mode it is.
         */
        internal fun phoneSettingsOf(prefs: Preferences): PhoneSettings {
            val pro = proModeOf(prefs)
            val casual = ProModePolicy.casualSourceSettings(SourceKind.PHONE_LIBRARY)
            val fileTypeFilter = if (pro) FileTypeFilter.fromKey(prefs[KEY_FILE_TYPE_FILTER]) else casual.fileTypeFilter
            return PhoneSettings(
                collectionAction = if (pro) CollectionAction.fromKey(prefs[KEY_COLLECTION_ACTION]) else casual.collectionAction,
                directDeleteConfirmEnabled = prefs[KEY_DIRECT_DELETE_CONFIRM] ?: true,
                sortByOrientation = if (pro) prefs[KEY_SORT_BY_ORIENTATION] ?: false else casual.sortByOrientation,
                randomizeOrder = if (pro) prefs[KEY_RANDOMIZE_ORDER] ?: false else casual.randomizeOrder,
                fileTypeFilter = fileTypeFilter,
                leftSwipeAction = if (pro) SwipeAction.fromKey(prefs[KEY_LEFT_SWIPE_ACTION]) else casual.swipeLeftVerb,
                showExifOverlay = ProModePolicy.effectiveShowExifOverlay(prefs[KEY_SHOW_EXIF_OVERLAY] ?: false, pro),
                moveRelatedFiles = if (pro) {
                    ProModePolicy.effectiveMoveRelatedFiles(prefs[KEY_MOVE_RELATED_FILES] ?: false, fileTypeFilter)
                } else {
                    casual.moveRelatedFiles
                },
                recentPathsEnabled = ProModePolicy.effectiveRecentPathsEnabled(
                    prefs[KEY_RECENT_PATHS_ENABLED] ?: true,
                    pro,
                ),
                recentPathsCount = ProModePolicy.effectiveRecentPathsCount(
                    prefs[KEY_RECENT_PATHS_COUNT] ?: DEFAULT_RECENT_PATHS_COUNT,
                    pro,
                ),
                recentPaths = RecentPathCodec.decode(prefs[KEY_RECENT_PATHS]),
                seenFirstRunHints = prefs[KEY_SEEN_FIRST_RUN_HINTS] ?: emptySet(),
                celebrationsEnabled = prefs[KEY_CELEBRATIONS_ENABLED] ?: true,
                cloudInheritsPhone = ProModePolicy.effectiveCloudInheritsPhone(
                    prefs[KEY_CLOUD_INHERITS_PHONE] ?: true,
                    pro,
                ),
                proMode = pro,
                phoneSourceSettings = sourceSettingsOf(prefs, SourceKind.PHONE_LIBRARY),
                removableSourceSettings = sourceSettingsOf(prefs, SourceKind.REMOVABLE),
                cameraMtpSourceSettings = sourceSettingsOf(prefs, SourceKind.CAMERA_MTP),
                cloudSourceSettings = sourceSettingsOf(prefs, SourceKind.CLOUD_OTHER),
            )
        }

        /** Phone-slot collection URI (flat key first, then the per-source key); gated in Casual. */
        internal fun phoneCollectionUriOf(prefs: Preferences): String? =
            if (proModeOf(prefs)) {
                prefs[KEY_COLLECTION_URI] ?: prefs[collectionUriKey(SourceKind.PHONE_LIBRARY)]
            } else {
                null
            }

        /** Phone-slot left-swipe folder URI; gated in Casual. */
        internal fun phoneLeftSwipeUriOf(prefs: Preferences): String? =
            if (proModeOf(prefs)) {
                prefs[KEY_LEFT_SWIPE_URI] ?: prefs[leftSwipeUriKey(SourceKind.PHONE_LIBRARY)]
            } else {
                null
            }
    }

    /**
     * All simple phone-mode settings as one typed flow. DataStore already emits a
     * single Preferences snapshot, so this needs no combine and no positional casts.
     */
    val phoneSettings: Flow<PhoneSettings> = context.dataStore.data.map { prefs ->
        phoneSettingsOf(prefs)
    }

    /** App-wide settings snapshot flow. */
    val appSettings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        appSettingsOf(prefs)
    }

    /** Per-source-kind settings flow (`U-10`). */
    fun sourceSettingsFlow(kind: SourceKind): Flow<SourceSettings> =
        context.dataStore.data.map { prefs ->
            sourceSettingsOf(prefs, kind)
        }

    /** Selection folder name that acts: the stored one in Pro mode, `Selection` in Casual. */
    val selectionFolderName: Flow<String> = context.dataStore.data.map { prefs ->
        ProModePolicy.effectiveSelectionFolderName(
            prefs[KEY_SELECTION_FOLDER_NAME] ?: DEFAULT_SELECTION_FOLDER_NAME,
            proModeOf(prefs),
        )
    }

    /** Whether transfers sort into RAW/JPEG subfolders: the stored choice in Pro mode, off in Casual. */
    val sortingEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        ProModePolicy.effectiveSortingEnabled(
            prefs[KEY_SORTING_ENABLED] ?: DEFAULT_SORTING_ENABLED,
            proModeOf(prefs),
        )
    }

    /** Pro mode on? A fresh install is Casual ([ProModePolicy.DEFAULT_PRO_MODE]). */
    val proMode: Flow<Boolean> = context.dataStore.data.map { prefs -> proModeOf(prefs) }

    val lastFolderUri: Flow<String?> = context.dataStore.data.map { prefs ->
        prefs[KEY_LAST_FOLDER_URI]
    }

    val celebrationsEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_CELEBRATIONS_ENABLED] ?: true
    }

    val cloudInheritsPhone: Flow<Boolean> = context.dataStore.data.map { prefs ->
        ProModePolicy.effectiveCloudInheritsPhone(prefs[KEY_CLOUD_INHERITS_PHONE] ?: true, proModeOf(prefs))
    }

    val persistedPendingDeleteUris: Flow<Set<String>> = context.dataStore.data.map { prefs ->
        prefs[KEY_PERSISTED_PENDING_DELETE_URIS] ?: emptySet()
    }

    suspend fun setPersistedPendingDeleteUris(uris: Set<String>) {
        context.dataStore.edit { prefs ->
            if (uris.isEmpty()) {
                prefs.remove(KEY_PERSISTED_PENDING_DELETE_URIS)
            } else {
                prefs[KEY_PERSISTED_PENDING_DELETE_URIS] = uris
            }
        }
    }

    /**
     * Switch Pro mode. The `pro_mode` flag and every write [ProModePolicy.transition] asks for are
     * applied in one DataStore edit, so readers never see a half-switched state. Stored Pro values
     * are never rewritten or erased.
     *
     * [openKind] is the source that is open or was last used: the message then says what its
     * swipes do now, and a left swipe that turns into a delete asks once ([shouldAskDeleteOnce]).
     *
     * @return the snackbar message naming the visible change, or null when the mode did not change.
     */
    suspend fun setProMode(enabled: Boolean, openKind: SourceKind? = null): UiText? {
        var message: UiText? = null
        context.dataStore.edit { prefs ->
            val settingsKind = openKind?.let { kind ->
                val inherits = prefs[KEY_CLOUD_INHERITS_PHONE] ?: true
                if (kind == SourceKind.CLOUD_OTHER && inherits) SourceKind.PHONE_LIBRARY else kind
            }
            val stored = settingsKind?.let { storedSourceSettingsOf(prefs, it) }
            val transition = ProModePolicy.transition(
                currentlyPro = proModeOf(prefs),
                targetPro = enabled,
                everEnabled = prefs[KEY_PRO_MODE_EVER_ENABLED] ?: false,
                stored = stored,
                kind = settingsKind,
            )
            if (transition.proMode) {
                askDeleteOnce = false
            } else if (proModeOf(prefs) && ProModePolicy.leftTurnsIntoDelete(stored, settingsKind)) {
                askDeleteOnce = true
            }
            prefs[KEY_PRO_MODE] = transition.proMode
            transition.writes.forEach { write ->
                when (write) {
                    is ProModePolicy.ProModeWrite.ShowExifOverlay -> prefs[KEY_SHOW_EXIF_OVERLAY] = write.enabled
                    is ProModePolicy.ProModeWrite.RecentPathsCount -> prefs[KEY_RECENT_PATHS_COUNT] = write.count
                    ProModePolicy.ProModeWrite.EverEnabled -> prefs[KEY_PRO_MODE_EVER_ENABLED] = true
                }
            }
            message = transition.message
        }
        return message
    }

    /** Set while the first delete after "Pro off" turned a copy or move into a delete is due; not persisted. */
    @Volatile
    private var askDeleteOnce = false

    /** The next left-swipe delete asks even with "Don't ask" saved (see [setProMode]). */
    fun shouldAskDeleteOnce(): Boolean = askDeleteOnce

    /** The delete dialog that [shouldAskDeleteOnce] asked for was answered. */
    fun clearAskDeleteOnce() {
        askDeleteOnce = false
    }

    /** The folder tree granted for the Casual SD/camera import (the phone's camera folder), if any. */
    val casualCameraTargetUri: Flow<String?> = context.dataStore.data.map { prefs ->
        prefs[KEY_CASUAL_CAMERA_TARGET_URI]
    }

    /**
     * Remember [uri] as the Casual import target and hold its grant under a durable purpose
     * ([FolderAccessPurpose.SELECTION_TARGET], which reconciliation derives from the stored key),
     * so a restart never releases it.
     */
    suspend fun setCasualCameraTarget(uri: String) {
        var previousUri: String? = null
        var referencedAfter: Map<FolderAccessPurpose, Set<String>> = emptyMap()
        context.dataStore.edit { prefs ->
            previousUri = prefs[KEY_CASUAL_CAMERA_TARGET_URI]
            prefs[KEY_CASUAL_CAMERA_TARGET_URI] = uri
            referencedAfter = referencedUrisByPurpose(prefs)
        }
        folderAccessManager.syncReferences(referencedAfter)
        folderAccessManager.takeGrant(Uri.parse(uri), FolderAccessPurpose.SELECTION_TARGET)
        val old = previousUri
        if (old != null && old != uri) {
            folderAccessManager.releaseIfUnreferenced(old, referencedAfter.values.flatten().toSet())
        }
    }

    suspend fun setCelebrationsEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[KEY_CELEBRATIONS_ENABLED] = enabled
        }
    }

    suspend fun setSwipeRightVerb(kind: SourceKind, verb: SwipeRightVerb) {
        context.dataStore.edit { prefs ->
            prefs[swipeRightVerbKey(kind)] = verb.key
            if (kind == SourceKind.PHONE_LIBRARY && verb != SwipeRightVerb.FAVOURITE) {
                prefs[KEY_COLLECTION_ACTION] = verb.toCollectionAction().key
            }
        }
    }

    suspend fun setSwipeLeftVerb(kind: SourceKind, verb: SwipeAction) {
        context.dataStore.edit { prefs ->
            prefs[swipeLeftVerbKey(kind)] = verb.key
            if (kind == SourceKind.PHONE_LIBRARY) {
                prefs[KEY_LEFT_SWIPE_ACTION] = verb.key
            }
        }
    }

    suspend fun setFeedOrderMode(kind: SourceKind, mode: FeedOrderMode) {
        context.dataStore.edit { prefs ->
            prefs[feedOrderKey(kind)] = mode.key
            if (kind == SourceKind.PHONE_LIBRARY) {
                prefs[KEY_RANDOMIZE_ORDER] = mode.isRandomized
                prefs[KEY_SORT_BY_ORIENTATION] = mode.isSortByOrientation
            }
        }
    }

    suspend fun setFileTypeFilter(kind: SourceKind, filter: FileTypeFilter) {
        context.dataStore.edit { prefs ->
            prefs[fileTypeFilterKey(kind)] = filter.key
            if (kind == SourceKind.PHONE_LIBRARY) {
                prefs[KEY_FILE_TYPE_FILTER] = filter.key
            }
        }
    }

    suspend fun setMoveRelatedFiles(kind: SourceKind, enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[moveRelatedFilesKey(kind)] = enabled
            if (kind == SourceKind.PHONE_LIBRARY) {
                prefs[KEY_MOVE_RELATED_FILES] = enabled
            }
        }
    }

    suspend fun setCollectionUri(kind: SourceKind, uri: String?) {
        var previousUri: String? = null
        var referencedAfter: Map<FolderAccessPurpose, Set<String>> = emptyMap()
        context.dataStore.edit { prefs ->
            val key = collectionUriKey(kind)
            previousUri = prefs[key] ?: if (kind == SourceKind.PHONE_LIBRARY) prefs[KEY_COLLECTION_URI] else null
            if (uri != null) {
                prefs[key] = uri
                if (kind == SourceKind.PHONE_LIBRARY) prefs[KEY_COLLECTION_URI] = uri
            } else {
                prefs.remove(key)
                if (kind == SourceKind.PHONE_LIBRARY) prefs.remove(KEY_COLLECTION_URI)
            }
            referencedAfter = referencedUrisByPurpose(prefs)
        }
        folderAccessManager.syncReferences(referencedAfter)
        if (uri != null) {
            folderAccessManager.takeGrant(Uri.parse(uri), FolderAccessPurpose.SELECTION_TARGET)
        }
        val old = previousUri
        if (old != null && old != uri) {
            folderAccessManager.releaseIfUnreferenced(old, referencedAfter.values.flatten().toSet())
        }
    }

    suspend fun setLeftSwipeUri(kind: SourceKind, uri: String?) {
        var previousUri: String? = null
        var referencedAfter: Map<FolderAccessPurpose, Set<String>> = emptyMap()
        context.dataStore.edit { prefs ->
            val key = leftSwipeUriKey(kind)
            previousUri = prefs[key] ?: if (kind == SourceKind.PHONE_LIBRARY) prefs[KEY_LEFT_SWIPE_URI] else null
            if (uri != null) {
                prefs[key] = uri
                if (kind == SourceKind.PHONE_LIBRARY) prefs[KEY_LEFT_SWIPE_URI] = uri
            } else {
                prefs.remove(key)
                if (kind == SourceKind.PHONE_LIBRARY) prefs.remove(KEY_LEFT_SWIPE_URI)
            }
            referencedAfter = referencedUrisByPurpose(prefs)
        }
        folderAccessManager.syncReferences(referencedAfter)
        if (uri != null) {
            folderAccessManager.takeGrant(Uri.parse(uri), FolderAccessPurpose.LEFT_SWIPE_TARGET)
        }
        val old = previousUri
        if (old != null && old != uri) {
            folderAccessManager.releaseIfUnreferenced(old, referencedAfter.values.flatten().toSet())
        }
    }

    suspend fun setSourceSwipeRightVerb(kind: SourceKind, verb: SwipeRightVerb) =
        setSwipeRightVerb(kind, verb)

    suspend fun setSourceFeedOrder(kind: SourceKind, mode: FeedOrderMode) =
        setFeedOrderMode(kind, mode)

    suspend fun setSourceCollectionUri(kind: SourceKind, uri: String?) =
        setCollectionUri(kind, uri)

    suspend fun setSourceFileTypeFilter(kind: SourceKind, filter: FileTypeFilter) =
        setFileTypeFilter(kind, filter)

    suspend fun setSourceMoveRelatedFiles(kind: SourceKind, enabled: Boolean) =
        setMoveRelatedFiles(kind, enabled)

    suspend fun setSourceLeftSwipeAction(kind: SourceKind, action: SwipeAction) =
        setSwipeLeftVerb(kind, action)

    suspend fun setSourceLeftSwipeUri(kind: SourceKind, uri: String?) =
        setLeftSwipeUri(kind, uri)

    /**
     * Confirm delete is per source (REQ-TOK-GESTURE.03): the choice is stored under [kind]'s own key,
     * which [storedSourceSettingsOf] reads before the flat key. The phone also writes the flat key
     * (read by the phone-slot flows and by every source without a choice of its own); before it
     * changes, each other source without its own key keeps the value it had, so a phone choice
     * never changes an SD card or camera. A cloud folder follows the phone's settings.
     */
    suspend fun setSourceDirectDeleteConfirmEnabled(kind: SourceKind, enabled: Boolean) {
        context.dataStore.edit { prefs ->
            val target = if (kind == SourceKind.CLOUD_OTHER && (prefs[KEY_CLOUD_INHERITS_PHONE] ?: true)) {
                SourceKind.PHONE_LIBRARY
            } else {
                kind
            }
            if (target == SourceKind.PHONE_LIBRARY) {
                SourceKind.entries.filter { it != SourceKind.PHONE_LIBRARY }.forEach { other ->
                    if (prefs[directDeleteConfirmKey(other)] == null) {
                        prefs[directDeleteConfirmKey(other)] = storedSourceSettingsOf(prefs, other).directDeleteConfirmEnabled
                    }
                }
                prefs[KEY_DIRECT_DELETE_CONFIRM] = enabled
            }
            prefs[directDeleteConfirmKey(target)] = enabled
        }
    }

    suspend fun removeFolderSeenProgress(folderUri: String) {
        context.dataStore.edit { prefs ->
            prefs.remove(folderSeenCountKey(folderUri))
            prefs.remove(folderTotalCountKey(folderUri))
        }
    }

    suspend fun setSelectionFolderName(name: String) {
        context.dataStore.edit { prefs ->
            prefs[KEY_SELECTION_FOLDER_NAME] = name
        }
    }

    suspend fun setSortingEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[KEY_SORTING_ENABLED] = enabled
        }
    }

    suspend fun setLastFolderUri(uri: String?) {
        var previousUri: String? = null
        var referencedAfter: Map<FolderAccessPurpose, Set<String>> = emptyMap()
        context.dataStore.edit { prefs ->
            previousUri = prefs[KEY_LAST_FOLDER_URI]
            if (uri != null) {
                prefs[KEY_LAST_FOLDER_URI] = uri
            } else {
                prefs.remove(KEY_LAST_FOLDER_URI)
            }
            referencedAfter = referencedUrisByPurpose(prefs)
        }
        folderAccessManager.syncReferences(referencedAfter)
        if (uri != null) {
            folderAccessManager.takeGrant(Uri.parse(uri), FolderAccessPurpose.SOURCE)
        }
        val old = previousUri
        if (old != null && old != uri) {
            folderAccessManager.releaseIfUnreferenced(old, referencedAfter.values.flatten().toSet())
        }
    }

    // ── Collection & browsing settings ──────────────────────────────────

    /** Action to perform when adding a photo to the collection. */
    val phoneCollectionAction: Flow<CollectionAction> = context.dataStore.data.map { prefs ->
        phoneSettingsOf(prefs).collectionAction
    }

    /** Optional custom collection target folder URI. */
    val phoneCollectionUri: Flow<String?> = context.dataStore.data.map { prefs ->
        phoneCollectionUriOf(prefs)
    }

    /** Action to perform on a left swipe. */
    val phoneLeftSwipeAction: Flow<SwipeAction> = context.dataStore.data.map { prefs ->
        phoneSettingsOf(prefs).leftSwipeAction
    }

    /** Optional custom left swipe target folder URI. */
    val phoneLeftSwipeUri: Flow<String?> = context.dataStore.data.map { prefs ->
        phoneLeftSwipeUriOf(prefs)
    }

    /** Whether to show direct delete confirmation dialog (default true). */
    val phoneDirectDeleteConfirmEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_DIRECT_DELETE_CONFIRM] ?: true
    }

    /** Sort images horizontal-first, then vertical (default false; base order is by date). */
    val phoneSortByOrientation: Flow<Boolean> = context.dataStore.data.map { prefs ->
        phoneSettingsOf(prefs).sortByOrientation
    }

    /** Randomize picture order (default false). */
    val phoneRandomizeOrder: Flow<Boolean> = context.dataStore.data.map { prefs ->
        phoneSettingsOf(prefs).randomizeOrder
    }

    /** Timestamp (millis) when gesture tutorial was last shown. 0 = never. */
    val phoneGestureTutorialTs: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[KEY_GESTURE_TUTORIAL_TS] ?: 0L
    }

    /** File-type filter applied to the feed. */
    val phoneFileTypeFilter: Flow<FileTypeFilter> = context.dataStore.data.map { prefs ->
        phoneSettingsOf(prefs).fileTypeFilter
    }

    /** Whether to show EXIF stats overlay (default false; Pro mode only, so always false in Casual). */
    val phoneShowExifOverlay: Flow<Boolean> = context.dataStore.data.map { prefs ->
        ProModePolicy.effectiveShowExifOverlay(prefs[KEY_SHOW_EXIF_OVERLAY] ?: false, proModeOf(prefs))
    }

    /** Whether collection/delete actions also affect same-name sibling files (default false). */
    val phoneMoveRelatedFiles: Flow<Boolean> = context.dataStore.data.map { prefs ->
        phoneSettingsOf(prefs).moveRelatedFiles
    }

    /** Whether to show the recent-folders list on the landing screen (default true). */
    val phoneRecentPathsEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        ProModePolicy.effectiveRecentPathsEnabled(prefs[KEY_RECENT_PATHS_ENABLED] ?: true, proModeOf(prefs))
    }

    /** How many recent folders to show on the landing screen (default 3). */
    val phoneRecentPathsCount: Flow<Int> = context.dataStore.data.map { prefs ->
        ProModePolicy.effectiveRecentPathsCount(
            prefs[KEY_RECENT_PATHS_COUNT] ?: DEFAULT_RECENT_PATHS_COUNT,
            proModeOf(prefs),
        )
    }

    /** Most-recently-used source folders, newest first. */
    val phoneRecentPaths: Flow<List<RecentPath>> = context.dataStore.data.map { prefs ->
        RecentPathCodec.decode(prefs[KEY_RECENT_PATHS])
    }

    /** Keys of the one-time action explanations the user has already seen. */
    val phoneSeenFirstRunHints: Flow<Set<String>> = context.dataStore.data.map { prefs ->
        prefs[KEY_SEEN_FIRST_RUN_HINTS] ?: emptySet()
    }

    /** Timestamp (millis) when the app was last opened/used. 0 = never recorded. */
    val lastAppUsedTs: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[KEY_LAST_APP_USED_TS] ?: 0L
    }

    suspend fun recordAppUsed(timestamp: Long = System.currentTimeMillis()) {
        context.dataStore.edit { prefs ->
            prefs[KEY_LAST_APP_USED_TS] = timestamp
        }
    }

    /** Record that [hint] has been shown, so it never fires again. */
    suspend fun markFirstRunHintSeen(hint: FirstRunHint) {
        context.dataStore.edit { prefs ->
            prefs[KEY_SEEN_FIRST_RUN_HINTS] = (prefs[KEY_SEEN_FIRST_RUN_HINTS] ?: emptySet()) + hint.key
        }
    }

    /**
     * Bring back every one-time explanation *and* the full gesture tutorial,
     * so the app behaves like a fresh install as far as guidance is concerned.
     */
    suspend fun resetFirstRunHints() {
        context.dataStore.edit { prefs ->
            prefs.remove(KEY_SEEN_FIRST_RUN_HINTS)
            prefs[KEY_GESTURE_TUTORIAL_TS] = 0L
        }
    }

    suspend fun setPhoneCollectionAction(action: CollectionAction) {
        context.dataStore.edit { prefs ->
            prefs[KEY_COLLECTION_ACTION] = action.key
            prefs[swipeRightVerbKey(SourceKind.PHONE_LIBRARY)] = action.toSwipeRightVerb().key
        }
    }

    suspend fun setPhoneCollectionUri(uri: String?) {
        setCollectionUri(SourceKind.PHONE_LIBRARY, uri)
    }

    suspend fun setPhoneLeftSwipeAction(action: SwipeAction) {
        context.dataStore.edit { prefs ->
            prefs[KEY_LEFT_SWIPE_ACTION] = action.key
            prefs[swipeLeftVerbKey(SourceKind.PHONE_LIBRARY)] = action.key
        }
    }

    suspend fun setPhoneLeftSwipeUri(uri: String?) {
        setLeftSwipeUri(SourceKind.PHONE_LIBRARY, uri)
    }

    suspend fun setPhoneDirectDeleteConfirmEnabled(enabled: Boolean) =
        setSourceDirectDeleteConfirmEnabled(SourceKind.PHONE_LIBRARY, enabled)

    suspend fun setPhoneSortByOrientation(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[KEY_SORT_BY_ORIENTATION] = enabled
            val randomize = prefs[KEY_RANDOMIZE_ORDER] ?: false
            prefs[feedOrderKey(SourceKind.PHONE_LIBRARY)] =
                FeedOrderMode.fromLegacy(randomize, enabled).key
        }
    }

    suspend fun setPhoneRandomizeOrder(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[KEY_RANDOMIZE_ORDER] = enabled
            val sortByOrientation = prefs[KEY_SORT_BY_ORIENTATION] ?: false
            prefs[feedOrderKey(SourceKind.PHONE_LIBRARY)] =
                FeedOrderMode.fromLegacy(enabled, sortByOrientation).key
        }
    }

    suspend fun setPhoneGestureTutorialTs(ts: Long) {
        context.dataStore.edit { prefs -> prefs[KEY_GESTURE_TUTORIAL_TS] = ts }
    }

    suspend fun setPhoneFileTypeFilter(filter: FileTypeFilter) {
        context.dataStore.edit { prefs ->
            prefs[KEY_FILE_TYPE_FILTER] = filter.key
            prefs[fileTypeFilterKey(SourceKind.PHONE_LIBRARY)] = filter.key
        }
    }

    suspend fun setPhoneShowExifOverlay(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[KEY_SHOW_EXIF_OVERLAY] = enabled }
    }

    suspend fun setPhoneMoveRelatedFiles(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[KEY_MOVE_RELATED_FILES] = enabled
            prefs[moveRelatedFilesKey(SourceKind.PHONE_LIBRARY)] = enabled
        }
    }

    suspend fun setPhoneRecentPathsEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[KEY_RECENT_PATHS_ENABLED] = enabled }
    }

    suspend fun setPhoneRecentPathsCount(count: Int) {
        context.dataStore.edit { prefs -> prefs[KEY_RECENT_PATHS_COUNT] = count.coerceAtLeast(1) }
    }

    /**
     * Record a folder as recently used, moving it to the front and de-duplicating.
     * Folders evicted from the recents list also get their scan info (and any retired
     * last-position key) removed and their persisted SAF grant released if no other
     * purpose still references the URI.
     */
    suspend fun addRecentPath(uri: String, name: String) {
        val parsed = android.net.Uri.parse(uri)
        val kind = if (parsed.authority?.contains('.') == true) {
            com.photoselector.core.storage.SourceKindClassifier.classify(parsed)
        } else {
            SourceKind.PHONE_LIBRARY
        }
        val volUuid = com.photoselector.core.storage.SourceKindClassifier.extractRemovableUuid(parsed)
        addRecentPath(uri, name, kind, volUuid)
    }

    suspend fun addRecentPath(
        uri: String,
        name: String,
        kind: SourceKind,
        volumeUuid: String? = null,
    ) {
        var evictedUris: List<String> = emptyList()
        var referencedAfter: Map<FolderAccessPurpose, Set<String>> = emptyMap()
        context.dataStore.edit { prefs ->
            val current = RecentPathCodec.decode(prefs[KEY_RECENT_PATHS])
            val updated = RecentPathCodec.add(current, uri, name, MAX_STORED_RECENT_PATHS, kind, volumeUuid)
            evictedUris = RecentPathCodec.evictedUris(current, updated)
            evictedUris.forEach { evictedUri ->
                prefs.remove(folderPositionKey(evictedUri))
                prefs.remove(legacyFolderPositionKey(evictedUri))
                prefs.remove(folderScanMaxTimeKey(evictedUri))
                prefs.remove(folderScanCountKey(evictedUri))
                prefs.remove(folderScanLastUriKey(evictedUri))
                prefs.remove(folderScanLastIndexKey(evictedUri))
                prefs.remove(folderSeenCountKey(evictedUri))
                prefs.remove(folderTotalCountKey(evictedUri))
            }
            prefs[KEY_RECENT_PATHS] = RecentPathCodec.encode(updated)
            referencedAfter = referencedUrisByPurpose(prefs)
        }
        folderAccessManager.syncReferences(referencedAfter)
        folderAccessManager.recordReference(uri, FolderAccessPurpose.RECENT_FOLDER)
        val allRemaining = referencedAfter.values.flatten().toSet()
        for (evictedUri in evictedUris) {
            folderAccessManager.releaseIfUnreferenced(evictedUri, allRemaining)
        }
    }

    /**
     * Reconcile OS persisted URI grants against the URIs currently referenced in
     * DataStore, releasing any orphaned grants from earlier sessions.
     */
    /** Remove [uris] from the persisted pending-delete queue, leaving entries queued meanwhile alone. */
    suspend fun removePersistedPendingDeleteUris(uris: Collection<String>) {
        if (uris.isEmpty()) return
        context.dataStore.edit { prefs ->
            val updated = (prefs[KEY_PERSISTED_PENDING_DELETE_URIS] ?: emptySet()) - uris.toSet()
            if (updated.isEmpty()) {
                prefs.remove(KEY_PERSISTED_PENDING_DELETE_URIS)
            } else {
                prefs[KEY_PERSISTED_PENDING_DELETE_URIS] = updated
            }
        }
    }

    /**
     * Release the persisted grant of [folderUri] now if nothing references it any more — called after
     * the deletions queued in a folder that was left have been committed.
     */
    suspend fun releaseFolderGrantIfUnreferenced(folderUri: String) {
        val prefs = context.dataStore.data.first()
        val referenced = referencedUrisByPurpose(prefs)
        folderAccessManager.syncReferences(referenced)
        folderAccessManager.releaseIfUnreferenced(folderUri, referenced.values.flatten().toSet())
    }

    /**
     * Keep the grants of the folders whose deletions are still on the undo stack or still being
     * carried out; an empty set unpins.
     */
    fun pinUndoHistoryFolders(folderUris: Set<String>) {
        folderAccessManager.pin(FolderAccessPurpose.UNDO_HISTORY, folderUris)
    }

    private val stalePendingDeletesDiscarded = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Once per process start: forget the queued deletions an earlier process left behind. Deletions
     * wait in memory (undo stack) and are only journaled to hold their folder's grant; a process that
     * died with some queued deleted nothing, the photos are simply still in their folder, so an
     * entry found at start is stale. Without this a kill pinned the folder's grant for good (the
     * OS allows 128 grants on API < 30). Later calls in the same process do nothing: by then the
     * journal belongs to live view models.
     */
    suspend fun discardStalePendingDeletes() {
        if (!stalePendingDeletesDiscarded.compareAndSet(false, true)) return
        context.dataStore.edit { prefs -> prefs.remove(KEY_PERSISTED_PENDING_DELETE_URIS) }
    }

    suspend fun reconcilePersistedGrants(): Set<String> {
        val prefs = context.dataStore.data.first()
        return folderAccessManager.reconcilePersistedGrants(referencedUrisByPurpose(prefs))
    }

    internal fun referencedUrisByPurpose(prefs: Preferences): Map<FolderAccessPurpose, Set<String>> {
        val source = prefs[KEY_LAST_FOLDER_URI]?.let(::setOf).orEmpty()
        // Gated (Casual) custom folders and per-source custom destinations stay referenced: their grants wait for return.
        val perSourceSelection = SourceKind.entries.mapNotNull { prefs[collectionUriKey(it)] }
        val selection = (listOfNotNull(prefs[KEY_COLLECTION_URI], prefs[KEY_CASUAL_CAMERA_TARGET_URI]) + perSourceSelection).toSet()
        val perSourceLeftSwipe = SourceKind.entries.mapNotNull { prefs[leftSwipeUriKey(it)] }
        val leftSwipe = (listOfNotNull(prefs[KEY_LEFT_SWIPE_URI]) + perSourceLeftSwipe).toSet()
        val recents = RecentPathCodec.decode(prefs[KEY_RECENT_PATHS])
            .mapTo(LinkedHashSet()) { it.uri }
        // Queued deletions still need the grant of the folder they live in (finding D-10).
        val pendingDeletes = prefs[KEY_PERSISTED_PENDING_DELETE_URIS].orEmpty()
        return mapOf(
            FolderAccessPurpose.SOURCE to source,
            FolderAccessPurpose.SELECTION_TARGET to selection,
            FolderAccessPurpose.LEFT_SWIPE_TARGET to leftSwipe,
            FolderAccessPurpose.RECENT_FOLDER to recents,
            FolderAccessPurpose.PENDING_DELETE_JOURNAL to pendingDeletes,
        )
    }

    // ── Legacy per-folder last position keys (cleaned up on eviction/clear) ──

    /** Keyed by the full URI. */
    private fun folderPositionKey(folderUri: String) =
        intPreferencesKey("folder_pos_v2_$folderUri")

    /** Older hashCode-based key. */
    private fun legacyFolderPositionKey(folderUri: String) =
        intPreferencesKey("folder_pos_${folderUri.hashCode()}")

    // ── Per-folder scan info, resume position & seen progress ───────────

    private fun folderScanMaxTimeKey(folderUri: String) =
        longPreferencesKey("folder_scan_time_v1_$folderUri")

    private fun folderScanCountKey(folderUri: String) =
        intPreferencesKey("folder_scan_count_v1_$folderUri")

    private fun folderScanLastUriKey(folderUri: String) =
        stringPreferencesKey("folder_scan_last_uri_v1_$folderUri")

    private fun folderScanLastIndexKey(folderUri: String) =
        intPreferencesKey("folder_scan_last_idx_v1_$folderUri")

    private fun folderSeenCountKey(folderUri: String) =
        intPreferencesKey("folder_seen_count_v1_$folderUri")

    private fun folderTotalCountKey(folderUri: String) =
        intPreferencesKey("folder_total_count_v1_$folderUri")

    suspend fun setFolderScanInfo(folderUri: String, info: FolderScanInfo) {
        context.dataStore.edit { prefs ->
            prefs[folderScanMaxTimeKey(folderUri)] = info.maxLastModified
            prefs[folderScanCountKey(folderUri)] = info.fileCount
            if (info.lastViewedUri != null) {
                prefs[folderScanLastUriKey(folderUri)] = info.lastViewedUri
            }
            if (info.lastViewedUri != null || info.lastViewedIndex > 0) {
                prefs[folderScanLastIndexKey(folderUri)] = info.lastViewedIndex
            }
        }
    }

    suspend fun setFolderLastPosition(
        folderUri: String,
        lastViewedUri: String?,
        lastViewedIndex: Int,
    ) {
        context.dataStore.edit { prefs ->
            if (lastViewedUri != null) {
                prefs[folderScanLastUriKey(folderUri)] = lastViewedUri
            } else {
                prefs.remove(folderScanLastUriKey(folderUri))
            }
            prefs[folderScanLastIndexKey(folderUri)] = lastViewedIndex
        }
    }

    suspend fun getFolderScanInfo(folderUri: String): FolderScanInfo {
        val prefs = context.dataStore.data.first()
        val maxTime = prefs[folderScanMaxTimeKey(folderUri)] ?: 0L
        val count = prefs[folderScanCountKey(folderUri)] ?: 0
        val lastUri = prefs[folderScanLastUriKey(folderUri)]
        val lastIdx = prefs[folderScanLastIndexKey(folderUri)] ?: 0
        return FolderScanInfo(
            maxLastModified = maxTime,
            fileCount = count,
            lastViewedUri = lastUri,
            lastViewedIndex = lastIdx,
        )
    }

    suspend fun setFolderSeenProgress(folderUri: String, seenCount: Int, totalCount: Int) {
        context.dataStore.edit { prefs ->
            prefs[folderSeenCountKey(folderUri)] = seenCount.coerceAtLeast(0)
            prefs[folderTotalCountKey(folderUri)] = totalCount.coerceAtLeast(0)
        }
    }

    suspend fun getFolderSeenProgress(folderUri: String): Pair<Int, Int> {
        val prefs = context.dataStore.data.first()
        val seen = prefs[folderSeenCountKey(folderUri)] ?: 0
        val total = prefs[folderTotalCountKey(folderUri)] ?: 0
        return seen to total
    }

    val folderSeenProgressMap: Flow<Map<String, Pair<Int, Int>>> = context.dataStore.data.map { prefs ->
        val recents = RecentPathCodec.decode(prefs[KEY_RECENT_PATHS])
        recents.associate { path ->
            val seen = prefs[folderSeenCountKey(path.uri)] ?: 0
            val total = prefs[folderTotalCountKey(path.uri)] ?: 0
            path.uri to (seen to total)
        }
    }

    /** Clear per-folder scan metadata, resume positions, seen progress, and any retired last-position keys. */
    suspend fun clearFolderPositions() {
        context.dataStore.edit { prefs ->
            val keysToRemove = prefs.asMap().keys.filter {
                it.name.startsWith("folder_pos_") ||
                    it.name.startsWith("folder_scan_") ||
                    it.name.startsWith("folder_seen_") ||
                    it.name.startsWith("folder_total_")
            }
            keysToRemove.forEach { prefs.remove(it) }
        }
    }

    /** Clear image caches (Coil memory and disk) and all per-folder scan info. */
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    suspend fun clearCache() {
        try {
            coil.Coil.imageLoader(context).memoryCache?.clear()
            coil.Coil.imageLoader(context).diskCache?.clear()
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Failed to clear Coil cache", e)
        }
        clearFolderPositions()
    }
}
