package com.photoselectortoolbox.viewmodel

/**
 * The photos whose copy or move has started and has no result yet, so the Done card's
 * safe-to-format line ([DoneSelection]) says "checking" instead of a verdict that only counts the
 * transfers that finished: files still being written are not in the Selection yet. A transfer that
 * fails ends without being kept ([SelectorUiState.sessionKeptFiles]), so it counts as not filed.
 * They are kept by URI, not as a number: the late result of a transfer from before the folder was
 * opened again must not end one that is still running.
 */
internal fun SelectorUiState.withFilingStarted(photoUri: String): SelectorUiState =
    copy(filingsInFlight = filingsInFlight + photoUri)

internal fun SelectorUiState.withFilingEnded(photoUri: String): SelectorUiState =
    copy(filingsInFlight = filingsInFlight - photoUri)
