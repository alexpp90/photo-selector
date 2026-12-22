package com.photoselectortoolbox.viewmodel

/**
 * Copies and moves are counted from the moment they start to the moment they have a result, so
 * the Done card's safe-to-format line ([DoneSelection]) says "checking" instead of a verdict that
 * only counts the transfers that finished: files still being written are not in the Selection yet.
 * A transfer that fails ends without being kept ([SelectorUiState.sessionKeptFiles]), so it counts
 * as not filed. A result that comes after the folder was left finds a fresh count and stays at 0.
 */
internal fun SelectorUiState.withFilingStarted(): SelectorUiState = copy(filingsInFlight = filingsInFlight + 1)

internal fun SelectorUiState.withFilingEnded(): SelectorUiState = copy(filingsInFlight = (filingsInFlight - 1).coerceAtLeast(0))
