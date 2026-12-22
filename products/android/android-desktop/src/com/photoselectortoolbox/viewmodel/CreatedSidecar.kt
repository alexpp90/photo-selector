package com.photoselectortoolbox.viewmodel

import com.photoselectortoolbox.data.model.CompanionFile

/**
 * The photo in the open list with [sidecar] among its companions, once a rating write created it
 * (REQ-AND-RATING.01). Without it a later move or delete takes the photo and leaves its `.xmp`
 * behind, and an undo restores a photo that does not know it. A photo no longer in the list is
 * left alone: its filing already took what it knew.
 */
internal fun SelectorUiState.withCompanion(photoUri: String, sidecar: CompanionFile): SelectorUiState =
    copy(
        images = images.map { image ->
            if (image.uri == photoUri && image.companions.none { it.uri == sidecar.uri }) {
                image.copy(companions = image.companions + sidecar)
            } else {
                image
            }
        },
    )
