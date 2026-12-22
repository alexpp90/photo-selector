package com.photoselectortoolbox.ui.selector

/** A menu, sheet or dialog drawn over the selector, topmost first in [SelectorLayers.topmost]. */
internal enum class SelectorLayer {
    GO_TO_PHOTO,
    SORT_MENU,
    MORE_MENU,
    FULLSCREEN,
    CONTEXT_MENU,
    SCAN_SHEET,
    GUIDE,
    DELETE_CONFIRMATION,
    CLOUD_SCAN_CONFIRMATION,
    UNCOMPLETED_DELETIONS,
}

/**
 * Which layers are over the selector right now, in one place. Every layer that is open takes the
 * keys: a key that reaches the selector while one is up must not file or delete the photo behind
 * it (the sidebar menu and the cloud-scan dialog used to be missing, so Delete acted on the photo
 * behind them), and Escape closes one layer per press, topmost first.
 */
internal data class SelectorLayers(
    val scanSheet: Boolean = false,
    val fullscreen: Boolean = false,
    val moreMenu: Boolean = false,
    val guide: Boolean = false,
    val goToPhoto: Boolean = false,
    val sortMenu: Boolean = false,
    val contextMenu: Boolean = false,
    val deleteConfirmation: Boolean = false,
    val cloudScanConfirmation: Boolean = false,
    val uncompletedDeletions: Boolean = false,
) {
    /**
     * A sheet, menu or dialog that takes every key but Escape. The fullscreen viewer and the context
     * menu do too; the key handler asks for those two itself.
     */
    val sheetOpen: Boolean
        get() = scanSheet || guide || goToPhoto || sortMenu || moreMenu || deleteConfirmation || cloudScanConfirmation || uncompletedDeletions

    /** A layer that takes focus from the selector's key handler; the guide does not. */
    val windowOverlayOpen: Boolean
        get() = scanSheet || fullscreen || goToPhoto || sortMenu || moreMenu || contextMenu ||
            deleteConfirmation || cloudScanConfirmation || uncompletedDeletions

    /** The layer one Escape (or Back) closes, or null when none is open. */
    fun topmost(): SelectorLayer? = when {
        goToPhoto -> SelectorLayer.GO_TO_PHOTO
        sortMenu -> SelectorLayer.SORT_MENU
        moreMenu -> SelectorLayer.MORE_MENU
        fullscreen -> SelectorLayer.FULLSCREEN
        contextMenu -> SelectorLayer.CONTEXT_MENU
        scanSheet -> SelectorLayer.SCAN_SHEET
        guide -> SelectorLayer.GUIDE
        deleteConfirmation -> SelectorLayer.DELETE_CONFIRMATION
        cloudScanConfirmation -> SelectorLayer.CLOUD_SCAN_CONFIRMATION
        uncompletedDeletions -> SelectorLayer.UNCOMPLETED_DELETIONS
        else -> null
    }
}
