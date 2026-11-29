package com.phototok.ui.phonemode

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color

/**
 * The feed viewer in the portrait layout (the viewer alone, the bars float over it) or the
 * landscape layout (side panels left and right of it), as one composition that only moves.
 *
 * The viewer is movable content, so a rotation re-parents it instead of disposing the portrait
 * viewer and composing a new one. The pager, its position and everything else the viewer remembers
 * stay as they were. Before, each layout called the viewer itself, so every rotation built a new
 * pager from the ViewModel's index, and when that index was not the photo on screen the feed could
 * jump to another photo.
 */
@Composable
internal fun FeedViewerHost(
    landscape: Boolean,
    leftPanel: @Composable () -> Unit,
    rightPanel: @Composable () -> Unit,
    viewer: @Composable (landscape: Boolean) -> Unit,
) {
    val currentViewer by rememberUpdatedState(viewer)
    val movableViewer = remember {
        movableContentOf { isLandscape: Boolean -> currentViewer(isLandscape) }
    }
    if (landscape) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            leftPanel()
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clipToBounds(),
            ) {
                movableViewer(true)
            }
            rightPanel()
        }
    } else {
        movableViewer(false)
    }
}
