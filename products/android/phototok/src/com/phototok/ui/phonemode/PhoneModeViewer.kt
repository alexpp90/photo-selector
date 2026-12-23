package com.phototok.ui.phonemode

import androidx.compose.foundation.layout.FlowRow
import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lens
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import coil.imageLoader
import coil.request.Disposable
import com.phototok.image.FeedImageRequests
import com.photoselector.core.model.ExifData
import com.phototok.data.model.ImageItem
import com.phototok.domain.CaptureDate
import com.phototok.domain.CollectionAction
import com.phototok.domain.FavouritesSnapshot
import com.phototok.domain.FirstRunHint
import com.phototok.domain.SeenStore
import com.phototok.domain.SwipeAction
import com.phototok.ui.components.SwipeActionIcons
import com.phototok.R
import com.phototok.domain.PhotoFolders
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.phototok.domain.SwipeLabels
import com.phototok.ui.asString
import com.phototok.domain.SwipeRightVerb
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Opacity of the idle edge hints. They sit on a dark pill now, so they can be clearly visible
 * without competing with the photo (40 % on a 40 % disc was too faint, review JP-UX-3).
 */
private const val PEEK_ALPHA = 0.85f

/** Glyph for the configured swipe-right verb. */
private fun swipeRightIcon(verb: SwipeRightVerb): ImageVector = SwipeActionIcons.right(verb)

/** Glyph for the configured swipe-left action. */
private fun leftSwipeIcon(action: SwipeAction): ImageVector = SwipeActionIcons.left(action)

/**
 * Full-screen TikTok-style vertical-pager image viewer.
 *
 * - Swipe up/down → navigate images
 * - Swipe right → add to collection or toggle favourite (green check / star flash)
 * - Swipe left → delete (card rotates, pulsing trash indicator)
 * - Single tap → toggle HUD overlay
 * - Long press → Share / Open in another app / Show file details
 * - Gradient vignettes for readability
 *
 * When [readOnly] is true (selection-folder preview) the horizontal add/delete
 * gestures and their indicators are disabled — only vertical paging + HUD remain.
 */
@Composable
fun PhoneModeViewer(
    images: List<ImageItem>,
    currentIndex: Int,
    portraitSectionStart: Int,
    onNavigate: (Int) -> Unit,
    onAddToCollection: () -> Unit,
    onRequestDelete: () -> Unit,
    leftSwipeAction: SwipeAction = SwipeAction.DELETE,
    leftSwipeFolderName: String = "",
    collectionAction: CollectionAction = CollectionAction.DEFAULT,
    swipeRightVerb: SwipeRightVerb = SwipeRightVerb.fromCollectionAction(collectionAction),
    collectionFolderName: String = "",
    showExifOverlay: Boolean = true,
    showPageCounter: Boolean = true,
    /**
     * Fades out the EXIF card and page counter, e.g. while a first-run hint or the controls
     * guide covers the bottom of the screen.
     */
    bottomHudSuppressed: Boolean = false,
    /**
     * True while the controls guide is up: hides the favourite / RAW+JPG badges under the top bar
     * and the idle swipe edge hints, where the guide puts its callouts, so they do not show
     * through the guide's scrim next to the callout text.
     */
    topBadgesSuppressed: Boolean = false,
    /** True while the folder is still being enumerated (page count still grows). */
    isDiscovering: Boolean = false,
    readOnly: Boolean = false,
    isCloudSource: Boolean = false,
    rawCompanionUris: Set<String> = emptySet(),
    favourites: FavouritesSnapshot = FavouritesSnapshot(),
    onCardDwelled: (ImageItem) -> Unit = {},
    onShareCurrentPhoto: () -> Unit = {},
    onOpenWithCurrentPhoto: () -> Unit = {},
    /** Long-press "Favourite" / "Remove favourite"; null hides the item (read-only viewers). */
    onToggleFavourite: (() -> Unit)? = null,
    /** The lit ★ chip opens the Favourites list (Selection viewer); null in the read-only viewer. */
    onOpenFavourites: (() -> Unit)? = null,
    /** Long-press "Copy" into the Selection folder (REQ-TOK-GESTURE.03); null hides the item. */
    onCopyToSelection: (() -> Unit)? = null,
    /** Long-press "Move" into the Selection folder; null hides the item (read-only, cloud). */
    onMoveToSelection: (() -> Unit)? = null,
    onFirstRunHint: (FirstRunHint) -> Unit = {},
    /** The file details opened for the current photo: the feed does not measure photos by default. */
    onFileDetailsOpened: () -> Unit = {},
    /** The long-press menu or the details dialog opened: the feed must not re-sort under it. */
    onActionMenuOpened: () -> Unit = {},
    /**
     * False while a swipe right cannot copy yet (a Casual card import still waiting for the phone's
     * camera folder grant): the card snaps back and no "copied" flash is played for nothing.
     */
    collectionReady: Boolean = true,
) {
    if (images.isEmpty()) return
    val collectionReadyNow by rememberUpdatedState(collectionReady)

    val pagerState = rememberPagerState(
        initialPage = currentIndex,
        pageCount = { images.size },
    )

    var isZoomed by remember { mutableStateOf(false) }
    var showLongPressMenu by remember { mutableStateOf(false) }
    var showFileDetailsDialog by remember { mutableStateOf(false) }

    // ── Prefetch into Coil caches, weighted toward the scroll direction ──
    // Most pages ahead of the user, few behind; a page that leaves the window (the user turned
    // round) has its pending request cancelled so the decoders work on the new direction first.
    val context = LocalContext.current
    val prefetchAhead = if (isCloudSource) PrefetchWindow.CLOUD_AHEAD else PrefetchWindow.AHEAD
    val prefetchBehind = if (isCloudSource) PrefetchWindow.CLOUD_BEHIND else PrefetchWindow.BEHIND
    // Keyed by URI and page size: a rotation re-warms the window at the new size.
    val prefetches = remember { mutableMapOf<String, Disposable>() }
    var pageSize by remember { mutableStateOf(IntSize.Zero) }
    DisposableEffect(Unit) {
        onDispose {
            prefetches.values.forEach { it.dispose() }
            prefetches.clear()
        }
    }
    val scrollingBackward = pagerState.lastScrolledBackward
    LaunchedEffect(pagerState.currentPage, scrollingBackward, images, prefetchAhead, prefetchBehind, pageSize) {
        // Before the first layout there is no page size to decode for; prefetch nothing yet.
        if (pageSize.width <= 0 || pageSize.height <= 0) return@LaunchedEffect
        val wanted = PrefetchWindow.pages(
            center = pagerState.currentPage,
            pageCount = images.size,
            backward = scrollingBackward,
            ahead = prefetchAhead,
            behind = prefetchBehind,
        ).map { images[it].uri }
        val sizeTag = "@${pageSize.width}x${pageSize.height}"
        val wantedKeys = wanted.map { it + sizeTag }
        val stale = prefetches.keys - wantedKeys.toSet()
        stale.forEach { prefetches.remove(it)?.dispose() }
        wanted.zip(wantedKeys).forEach { (uri, key) ->
            // A finished request is re-enqueued: a memory-cache hit is free, an evicted photo is decoded again.
            if (prefetches[key]?.isDisposed != false) {
                val request = FeedImageRequests.prefetch(
                    context,
                    android.net.Uri.parse(uri),
                    pageWidthPx = pageSize.width,
                    pageHeightPx = pageSize.height,
                )
                prefetches[key] = context.imageLoader.enqueue(request)
            }
        }
    }

    // Sync pager → ViewModel. Only a settle that ends a scroll is reported. The pager is keyed
    // by URI, so when the list changes (delete, Revert, discovery) it re-indexes itself to
    // follow the visible photo and `settledPage` changes *without* any scroll; the ViewModel has
    // already chosen the index in that case and must not be overwritten (TOK-2).
    val currentOnNavigate by rememberUpdatedState(onNavigate)
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.isScrollInProgress }
            .collect { scrolling ->
                if (!scrolling) {
                    // `settledPage` is updated as the scroll stops; read it a frame later.
                    withFrameNanos { }
                    if (!pagerState.isScrollInProgress) currentOnNavigate(pagerState.settledPage)
                }
            }
    }

    // U-15: 500ms dwell timer on settledPage marks photo as seen
    val currentOnCardDwelled by rememberUpdatedState(onCardDwelled)
    LaunchedEffect(pagerState.settledPage, images, readOnly) {
        if (!readOnly) {
            val page = pagerState.settledPage
            val item = images.getOrNull(page)
            if (item != null) {
                delay(SeenStore.SEEN_DWELL_MS)
                if (pagerState.settledPage == page) {
                    currentOnCardDwelled(item)
                }
            }
        }
    }

    // Sync ViewModel → pager. A copy advances the index from the ViewModel, so an
    // adjacent step is animated and reads as the swipe the user just made; larger
    // jumps (position restore, index shifts after a delete) and list-only changes (Revert
    // re-inserting the photo under the pager) snap. It waits one frame so the URI-keyed pager
    // has applied its key-follow before currentPage is compared with the ViewModel's index. A list
    // replaced while a swipe is still gliding (a neighbour's camera data) must not take the swipe
    // back: the ViewModel learns the new page when it settles.
    var lastSyncedIndex by remember { mutableIntStateOf(currentIndex) }
    LaunchedEffect(currentIndex, images) {
        val indexChanged = currentIndex != lastSyncedIndex
        lastSyncedIndex = currentIndex
        withFrameNanos { }
        val page = pagerState.currentPage
        if (page != currentIndex && currentIndex in images.indices) {
            if (indexChanged && abs(currentIndex - page) == 1) {
                pagerState.animateScrollToPage(currentIndex)
            } else if (indexChanged || !pagerState.isScrollInProgress) {
                pagerState.scrollToPage(currentIndex)
            }
        }
    }

    // Collection flash feedback
    var showCollectionFlash by remember { mutableStateOf(false) }
    LaunchedEffect(showCollectionFlash) {
        if (showCollectionFlash) {
            delay(900)
            showCollectionFlash = false
        }
    }

    var showLeftSwipeFlash by remember { mutableStateOf(false) }
    LaunchedEffect(showLeftSwipeFlash) {
        if (showLeftSwipeFlash) {
            delay(900)
            showLeftSwipeFlash = false
        }
    }

    val maxPageSeen = remember(images) { mutableStateOf(currentIndex) }
    val startPage = remember(images) { currentIndex }
    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage > maxPageSeen.value) {
            maxPageSeen.value = pagerState.currentPage
        }
        // No hint on the first page change: the user just watched it happen, and the
        // controls guide already shows up/down (explain once, REQ-TOK-UX.04).
        isZoomed = false
    }
    val showFloatingPeeks = maxPageSeen.value < 3

    // HUD visibility toggle (single tap)
    var hudVisible by remember { mutableStateOf(true) }
    val hudAlpha by animateFloatAsState(
        targetValue = if (hudVisible) 1f else 0f,
        animationSpec = tween(300),
        label = "hud", // ui-text: ignore animation debug label
    )

    val bottomHudFade by animateFloatAsState(
        targetValue = if (bottomHudSuppressed) 0f else 1f,
        animationSpec = tween(200),
        label = "bottom-hud", // ui-text: ignore animation debug label
    )
    val bottomHudAlpha = hudAlpha * bottomHudFade

    val colors = MaterialTheme.colorScheme
    val currentImage = images.getOrNull(pagerState.currentPage)
    val shareLabel = stringResource(R.string.action_share)
    val openWithLabel = stringResource(R.string.action_open_with)
    val detailsLabel = stringResource(R.string.action_details)
    val currentIsFavourite = currentImage?.let { favourites.isFavourite(it.uri) } == true
    val favouriteLabel = stringResource(if (currentIsFavourite) R.string.action_unfavourite else R.string.action_favourite)
    // The menu names where the photo goes: `Jackpix` on the phone for a Casual card, else the
    // Selection subfolder the copy writes into (never "Favourites": a copy is not a favourite).
    val menuFolder = collectionFolderName.ifBlank { PhotoFolders.SELECTION }
    val copyLabel = stringResource(R.string.label_copy_to, menuFolder)
    val moveLabel = stringResource(R.string.label_move_to, menuFolder)
    val copySpoken = stringResource(R.string.cd_copy_to, menuFolder)
    val moveSpoken = stringResource(R.string.cd_move_to, menuFolder)

    // The swipe actions, shared by the drag gesture and the accessibility actions so both take
    // the same path (the delete confirmation included). They read the newest callbacks: the drag
    // detector is installed once per page and must not keep the first composition's lambdas.
    val currentOnAddToCollection by rememberUpdatedState(onAddToCollection)
    val currentOnRequestDelete by rememberUpdatedState(onRequestDelete)
    val currentLeftSwipeAction by rememberUpdatedState(leftSwipeAction)
    val swipeRight: () -> Unit = {
        currentOnAddToCollection()
        if (collectionReadyNow) showCollectionFlash = true
    }
    val swipeLeft: () -> Unit = {
        currentOnRequestDelete()
        if (currentLeftSwipeAction != SwipeAction.DELETE) {
            showLeftSwipeFlash = true
        }
    }
    // TalkBack cannot drag a card, so each configured swipe is also a custom action named like
    // the mid-swipe indicator's spoken text ("Copy to Selection", "Delete photo"). A favourite
    // swipe is already covered by the Favourite action when that is offered.
    val swipeRightActionLabel = SwipeLabels.rightDescription(swipeRightVerb, collectionFolderName).asString()
    val swipeLeftActionLabel = SwipeLabels.leftDescription(leftSwipeAction, leftSwipeFolderName).asString()
    val offerSwipeRightAction = !readOnly &&
        !(swipeRightVerb == SwipeRightVerb.FAVOURITE && onToggleFavourite != null)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .semantics {
                customActions = listOfNotNull(
                    if (offerSwipeRightAction) {
                        CustomAccessibilityAction(swipeRightActionLabel) {
                            swipeRight()
                            true
                        }
                    } else {
                        null
                    },
                    if (!readOnly) {
                        CustomAccessibilityAction(swipeLeftActionLabel) {
                            swipeLeft()
                            true
                        }
                    } else {
                        null
                    },
                ) + listOf(
                    CustomAccessibilityAction(shareLabel) {
                        onShareCurrentPhoto()
                        true
                    },
                    CustomAccessibilityAction(openWithLabel) {
                        onOpenWithCurrentPhoto()
                        true
                    },
                    CustomAccessibilityAction(detailsLabel) {
                        onActionMenuOpened()
                        showFileDetailsDialog = true
                        true
                    },
                ) + listOfNotNull(
                    onToggleFavourite?.let { toggle ->
                        CustomAccessibilityAction(favouriteLabel) {
                            toggle()
                            true
                        }
                    },
                )
            },
    ) {
        VerticalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { pageSize = it }
                .testTag("viewer.photo"),
            userScrollEnabled = !isZoomed,
            key = { images[it].uri },
            beyondViewportPageCount = if (isCloudSource) 1 else 2,
        ) { page ->
            val pageItem = images[page]
            ImagePage(
                image = pageItem,
                pageIndex = page,
                totalCount = images.size,
                isOrientationDivider = portraitSectionStart in 1 until images.size && page == portraitSectionStart,
                showExifOverlay = showExifOverlay,
                showPageCounter = showPageCounter,
                isDiscovering = isDiscovering,
                hudAlpha = hudAlpha,
                bottomHudAlpha = bottomHudAlpha,
                readOnly = readOnly,
                showFloatingPeeks = showFloatingPeeks,
                hasRawCompanion = pageItem.uri in rawCompanionUris,
                topBadgesSuppressed = topBadgesSuppressed,
                isFavourite = favourites.isFavourite(pageItem.uri),
                isFavouriteSynced = favourites.isSynced(pageItem.uri),
                onOpenFavourites = if (readOnly) null else onOpenFavourites,
                onFirstRunHint = onFirstRunHint,
                onSingleTap = {
                    hudVisible = !hudVisible
                    if (!readOnly) onFirstRunHint(FirstRunHint.TAP_HUD)
                },
                onLongPress = {
                    onActionMenuOpened()
                    showLongPressMenu = true
                },
                onSwipeLeftDelete = swipeLeft,
                onSwipeRightCollect = swipeRight,
                leftSwipeAction = leftSwipeAction,
                leftSwipeFolderName = leftSwipeFolderName,
                swipeRightVerb = swipeRightVerb,
                collectionFolderName = collectionFolderName,
                isActive = page == pagerState.currentPage,
                onZoomChanged = { zoomed ->
                    if (page == pagerState.currentPage) {
                        isZoomed = zoomed
                    }
                }
            )
        }

        // ── Long-press action menu (U-13) ────────────────────────────
        Box(modifier = Modifier.align(Alignment.Center)) {
            DropdownMenu(
                expanded = showLongPressMenu,
                onDismissRequest = { showLongPressMenu = false },
            ) {
                DropdownMenuItem(
                    text = { Text(shareLabel) },
                    leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                    onClick = {
                        showLongPressMenu = false
                        onShareCurrentPhoto()
                    },
                )
                DropdownMenuItem(
                    text = { Text(openWithLabel) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null) },
                    onClick = {
                        showLongPressMenu = false
                        onOpenWithCurrentPhoto()
                    },
                )
                if (onToggleFavourite != null) {
                    DropdownMenuItem(
                        text = { Text(favouriteLabel) },
                        leadingIcon = {
                            Icon(if (currentIsFavourite) Icons.Default.StarBorder else Icons.Default.Star, contentDescription = null)
                        },
                        onClick = {
                            showLongPressMenu = false
                            onToggleFavourite()
                        },
                        modifier = Modifier.testTag("menu_toggle_favourite"),
                    )
                }
                if (onCopyToSelection != null) {
                    DropdownMenuItem(
                        text = { Text(copyLabel, modifier = Modifier.clearAndSetSemantics { contentDescription = copySpoken }) },
                        leadingIcon = { Icon(SwipeActionIcons.right(SwipeRightVerb.COPY), contentDescription = null) },
                        onClick = {
                            showLongPressMenu = false
                            onCopyToSelection()
                        },
                        modifier = Modifier.testTag("menu_copy_to_selection"),
                    )
                }
                if (onMoveToSelection != null) {
                    DropdownMenuItem(
                        text = { Text(moveLabel, modifier = Modifier.clearAndSetSemantics { contentDescription = moveSpoken }) },
                        leadingIcon = { Icon(SwipeActionIcons.right(SwipeRightVerb.MOVE), contentDescription = null) },
                        onClick = {
                            showLongPressMenu = false
                            onMoveToSelection()
                        },
                        modifier = Modifier.testTag("menu_move_to_selection"),
                    )
                }
                DropdownMenuItem(
                    text = { Text(detailsLabel) },
                    leadingIcon = { Icon(Icons.Default.Info, contentDescription = null) },
                    onClick = {
                        showLongPressMenu = false
                        showFileDetailsDialog = true
                    },
                )
            }
        }

        if (showFileDetailsDialog && currentImage != null) {
            LaunchedEffect(currentImage.uri) { onFileDetailsOpened() }
            AlertDialog(
                onDismissRequest = { showFileDetailsDialog = false },
                title = { Text(currentImage.fileName) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (currentImage.imageWidth > 0 && currentImage.imageHeight > 0) {
                            Text(stringResource(R.string.label_resolution, currentImage.imageWidth, currentImage.imageHeight))
                        }
                        Text(stringResource(R.string.label_file_size, currentImage.fileSize / 1024))
                        currentImage.mimeType?.let { Text(it) }
                        if (currentImage.uri in rawCompanionUris) {
                            Text(stringResource(R.string.label_raw_jpeg_pair))
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showFileDetailsDialog = false }) {
                        Text(stringResource(R.string.action_close))
                    }
                },
            )
        }

        // ── Collection / Favourite flash (centered glyph with glow) ────
        val collectionFlashColor = swipeCueColors(colors, leftIsDelete = true).rightAccent
        AnimatedVisibility(
            visible = showCollectionFlash,
            modifier = Modifier.align(Alignment.Center),
            enter = scaleIn(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
            exit = scaleOut(tween(300)) + fadeOut(tween(300)),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(120.dp)
                        .clip(CircleShape)
                        .background(collectionFlashColor.copy(alpha = 0.15f))
                        .border(1.dp, collectionFlashColor.copy(alpha = 0.3f), CircleShape),
                )
                Icon(
                    imageVector = swipeRightIcon(swipeRightVerb),
                    contentDescription = SwipeLabels.rightDescription(
                        swipeRightVerb,
                        collectionFolderName,
                    ).asString(),
                    tint = collectionFlashColor.copy(alpha = 0.9f),
                    modifier = Modifier
                        .size(72.dp)
                        .shadow(20.dp, CircleShape, ambientColor = collectionFlashColor),
                )
            }
        }

        // ── Left Swipe flash (centered copy/move glyph with glow) ────
        AnimatedVisibility(
            visible = showLeftSwipeFlash,
            modifier = Modifier.align(Alignment.Center),
            enter = scaleIn(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
            exit = scaleOut(tween(300)) + fadeOut(tween(300)),
        ) {
            Box(contentAlignment = Alignment.Center) {
                val primaryColor = MaterialTheme.colorScheme.primary
                Box(
                    modifier = Modifier
                        .size(120.dp)
                        .clip(CircleShape)
                        .background(primaryColor.copy(alpha = 0.15f))
                        .border(1.dp, primaryColor.copy(alpha = 0.3f), CircleShape),
                )
                Icon(
                    imageVector = leftSwipeIcon(leftSwipeAction),
                    contentDescription = SwipeLabels.leftDescription(
                        leftSwipeAction,
                        leftSwipeFolderName,
                    ).asString(),
                    tint = primaryColor.copy(alpha = 0.9f),
                    modifier = Modifier
                        .size(72.dp)
                        .shadow(20.dp, CircleShape, ambientColor = primaryColor),
                )
            }
        }
    }
}

/**
 * A single page in the vertical pager.
 * Handles horizontal-drag gestures: swipe-left = delete, swipe-right = add to collection / favourite.
 */
@Composable
private fun ImagePage(
    image: ImageItem,
    pageIndex: Int,
    totalCount: Int,
    isOrientationDivider: Boolean,
    showExifOverlay: Boolean,
    showPageCounter: Boolean,
    isDiscovering: Boolean,
    hudAlpha: Float,
    bottomHudAlpha: Float,
    readOnly: Boolean,
    showFloatingPeeks: Boolean,
    hasRawCompanion: Boolean,
    topBadgesSuppressed: Boolean,
    isFavourite: Boolean,
    isFavouriteSynced: Boolean = false,
    leftSwipeAction: SwipeAction,
    leftSwipeFolderName: String,
    swipeRightVerb: SwipeRightVerb,
    collectionFolderName: String,
    isActive: Boolean,
    onZoomChanged: (Boolean) -> Unit,
    onSingleTap: () -> Unit,
    onLongPress: () -> Unit,
    onSwipeLeftDelete: () -> Unit,
    onSwipeRightCollect: () -> Unit,
    onFirstRunHint: (FirstRunHint) -> Unit = {},
    onOpenFavourites: (() -> Unit)? = null,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val coroutineScope = rememberCoroutineScope()

    var horizontalDragOffset by remember { mutableFloatStateOf(0f) }
    val actionThreshold = 200f
    val swipeProgress = (abs(horizontalDragOffset) / actionThreshold).coerceIn(0f, 1f)
    val isSwipingLeft = horizontalDragOffset < -40f   // delete
    val isSwipingRight = horizontalDragOffset > 40f    // collect

    val isZoomed = scale > 1.05f

    LaunchedEffect(isZoomed) {
        onZoomChanged(isZoomed)
    }

    LaunchedEffect(isActive) {
        if (!isActive) {
            scale = 1f
            offset = Offset.Zero
        }
    }

    // A new page size (a rotation: the viewer is kept, see FeedViewerHost) un-zooms the photo: the
    // pan offset is in pixels of the old size and could leave the photo off screen.
    LaunchedEffect(size) {
        scale = 1f
        offset = Offset.Zero
    }

    suspend fun animateReset() {
        val startScale = scale
        val startOffset = offset
        androidx.compose.animation.core.animate(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = spring(stiffness = Spring.StiffnessMediumLow)
        ) { progress, _ ->
            scale = startScale + (1f - startScale) * progress
            offset = startOffset + (Offset.Zero - startOffset) * progress
        }
    }

    suspend fun animateZoomTo(targetScale: Float, targetOffset: Offset) {
        val startScale = scale
        val startOffset = offset
        androidx.compose.animation.core.animate(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = spring(stiffness = Spring.StiffnessMediumLow)
        ) { progress, _ ->
            scale = startScale + (targetScale - startScale) * progress
            offset = startOffset + (targetOffset - startOffset) * progress
        }
    }

    val currentOnSingleTap by rememberUpdatedState(onSingleTap)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentOnSwipeLeft by rememberUpdatedState(onSwipeLeftDelete)
    val currentOnSwipeRight by rememberUpdatedState(onSwipeRightCollect)
    val currentOnFirstRunHint by rememberUpdatedState(onFirstRunHint)

    val colors = MaterialTheme.colorScheme
    val cues = swipeCueColors(colors, SwipeLabels.leftIsDestructive(leftSwipeAction))
    val pageContext = LocalContext.current
    val cueMotion = remember { cueMotionEnabled(pageContext) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { size = it }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { currentOnSingleTap() },
                    onLongPress = { currentOnLongPress() },
                    onDoubleTap = { centroid ->
                        val width = size.width
                        val height = size.height
                        if (width > 0 && height > 0) {
                            currentOnFirstRunHint(FirstRunHint.DOUBLE_TAP_ZOOM)
                            if (scale > 1.05f) {
                                coroutineScope.launch { animateReset() }
                            } else {
                                val centroidFromCenter = centroid - Offset(width / 2f, height / 2f)
                                val targetScale = 2.5f
                                val targetOffset = centroidFromCenter * (1f - targetScale)
                                val maxOffsetX = ((targetScale - 1f) * width) / 2f
                                val maxOffsetY = ((targetScale - 1f) * height) / 2f
                                val boundedTargetOffset = Offset(
                                    x = targetOffset.x.coerceIn(-maxOffsetX, maxOffsetX),
                                    y = targetOffset.y.coerceIn(-maxOffsetY, maxOffsetY)
                                )
                                coroutineScope.launch { animateZoomTo(targetScale, boundedTargetOffset) }
                            }
                        }
                    }
                )
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    val width = size.width
                    val height = size.height

                    if (width > 0 && height > 0) {
                        do {
                            val event = awaitPointerEvent()
                            val pointerCount = event.changes.size
                            if (pointerCount > 1) {
                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                val centroid = event.calculateCentroid()

                                if (zoom != 1f || pan != Offset.Zero) {
                                    val oldScale = scale
                                    val newScale = (scale * zoom).coerceIn(0.7f, 6f)
                                    val centroidFromCenter = centroid - Offset(width / 2f, height / 2f)

                                    val targetOffset = centroidFromCenter - (centroidFromCenter - offset) * (newScale / oldScale) + pan
                                    val maxOffsetX = (maxOf(0f, newScale - 1f) * width) / 2f
                                    val maxOffsetY = (maxOf(0f, newScale - 1f) * height) / 2f

                                    scale = newScale
                                    offset = Offset(
                                        x = targetOffset.x.coerceIn(-maxOffsetX, maxOffsetX),
                                        y = targetOffset.y.coerceIn(-maxOffsetY, maxOffsetY)
                                    )

                                    event.changes.forEach { it.consume() }
                                }
                            } else if (pointerCount == 1 && scale > 1.05f) {
                                val canceled = event.changes.any { it.isConsumed }
                                if (!canceled) {
                                    val change = event.changes.first()
                                    val dragAmount = change.position - change.previousPosition
                                    if (dragAmount != Offset.Zero) {
                                        val maxOffsetX = ((scale - 1f) * width) / 2f
                                        val maxOffsetY = ((scale - 1f) * height) / 2f
                                        offset = Offset(
                                            x = (offset.x + dragAmount.x).coerceIn(-maxOffsetX, maxOffsetX),
                                            y = (offset.y + dragAmount.y).coerceIn(-maxOffsetY, maxOffsetY)
                                        )
                                        change.consume()
                                    }
                                }
                            }
                        } while (event.changes.any { it.pressed })

                        if (scale < 1.05f) {
                            coroutineScope.launch { animateReset() }
                        } else if (scale > 4f) {
                            coroutineScope.launch {
                                val maxOffsetX = ((4f - 1f) * width) / 2f
                                val maxOffsetY = ((4f - 1f) * height) / 2f
                                val boundedOffset = Offset(
                                    x = offset.x.coerceIn(-maxOffsetX, maxOffsetX),
                                    y = offset.y.coerceIn(-maxOffsetY, maxOffsetY)
                                )
                                animateZoomTo(4f, boundedOffset)
                            }
                        }
                    }
                }
            },
    ) {
        // ── Image with swipe gestures (rotation + translation) ───────
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .graphicsLayer {
                    translationX = horizontalDragOffset
                    rotationZ = 2f * swipeProgress * (if (horizontalDragOffset < 0f) -1f else 1f)
                    alpha = 1f - swipeProgress * 0.3f
                }
                .then(
                    if (readOnly || isZoomed) Modifier else Modifier.pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                if (horizontalDragOffset < -actionThreshold) {
                                    currentOnSwipeLeft()
                                } else if (horizontalDragOffset > actionThreshold) {
                                    currentOnSwipeRight()
                                }
                                horizontalDragOffset = 0f
                            },
                            onDragCancel = { horizontalDragOffset = 0f },
                            onHorizontalDrag = { _, dragAmount ->
                                horizontalDragOffset += dragAmount
                            },
                        )
                    }
                ),
            contentAlignment = Alignment.Center,
        ) {
            val parsedUri = remember(image.uri) { android.net.Uri.parse(image.uri) }
            val configuration = LocalConfiguration.current
            val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            SubcomposeAsyncImage(
                model = parsedUri,
                contentDescription = image.fileName,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
                    .then(
                        if (!isLandscape) {
                            Modifier.padding(top = 64.dp, bottom = 80.dp)
                        } else {
                            Modifier
                        }
                    ),
                contentScale = ContentScale.Fit,
                loading = {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        androidx.compose.material3.CircularProgressIndicator(
                            color = colors.primary
                        )
                    }
                }
            )
        }

        // ── Gradient vignettes for readability ───────────────────────
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.25f)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent),
                    ),
                ),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.33f)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f)),
                    ),
                ),
        )

        // ── Collection / Favourite indicator (right-swipe) ───────────
        if (!readOnly && isSwipingRight) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(96.dp)
                            .clip(CircleShape)
                            .background(cues.rightContainer.copy(alpha = 0.25f)),
                    )
                    Box(
                        modifier = Modifier
                            .size((64 + 16 * swipeProgress).dp)
                            .shadow(
                                elevation = (20 * swipeProgress).dp,
                                shape = CircleShape,
                                ambientColor = cues.rightContainer.copy(alpha = 0.4f),
                            )
                            .clip(CircleShape)
                            .background(cues.rightContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = swipeRightIcon(swipeRightVerb),
                            contentDescription = SwipeLabels.rightDescription(
                                swipeRightVerb,
                                collectionFolderName,
                            ).asString(),
                            tint = cues.rightContent,
                            modifier = Modifier.size((28 + 8 * swipeProgress).dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = SwipeLabels.rightLabel(swipeRightVerb).asString().uppercase(Locale.current.platformLocale),
                    style = MaterialTheme.typography.labelLarge.copy(letterSpacing = 3.sp),
                    color = cues.rightAccent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(cues.cueScrim)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }

        // ── Left Swipe Action indicator (pulsing indicator with glow) ───────────────
        if (!readOnly && isSwipingLeft) {
            val pulseTransition = rememberInfiniteTransition(label = "left-swipe-pulse") // ui-text: ignore animation debug label
            val pulseScaleAnimated by pulseTransition.animateFloat(
                initialValue = 1f,
                targetValue = 1.1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(1000, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "left-swipe-scale", // ui-text: ignore animation debug label
            )
            val pulseScale = if (cueMotion) pulseScaleAnimated else 1f

            val icon = leftSwipeIcon(leftSwipeAction)
            val color = cues.leftAccent
            val containerColor = cues.leftContainer
            val onContainerColor = cues.leftContent
            val labelText = SwipeLabels.leftLabel(leftSwipeAction).asString().uppercase(Locale.current.platformLocale)
            val contentDesc = SwipeLabels.leftDescription(leftSwipeAction, leftSwipeFolderName).asString()

            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size((96 * pulseScale).dp)
                            .clip(CircleShape)
                            .background(containerColor.copy(alpha = 0.3f)),
                    )
                    Box(
                        modifier = Modifier
                            .size((64 + 16 * swipeProgress).dp)
                            .shadow(
                                elevation = (20 * swipeProgress).dp,
                                shape = CircleShape,
                                ambientColor = color.copy(alpha = 0.4f),
                            )
                            .clip(CircleShape)
                            .background(containerColor),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = contentDesc,
                            tint = onContainerColor,
                            modifier = Modifier.size((28 + 8 * swipeProgress).dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = labelText,
                    style = MaterialTheme.typography.labelLarge.copy(
                        letterSpacing = 3.sp,
                    ),
                    color = color,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(cues.cueScrim)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }

        // ── Navigation peeks (subtle idle hints on left/right edges with direction arrows) ──
        // Not under the controls guide: the guide draws its own swipe callouts at the same edges.
        if (!readOnly && showFloatingPeeks && !isZoomed && !isSwipingLeft && !isSwipingRight && hudAlpha > 0.5f &&
            !topBadgesSuppressed
        ) {
            val peekTransition = rememberInfiniteTransition(label = "peeks") // ui-text: ignore animation debug label
            val trashPeekOffsetAnimated by peekTransition.animateFloat(
                initialValue = 12f,
                targetValue = -4f,
                animationSpec = infiniteRepeatable(
                    animation = tween(1500, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "trash-peek-offset", // ui-text: ignore animation debug label
            )
            val keepPeekOffsetAnimated by peekTransition.animateFloat(
                initialValue = -12f,
                targetValue = 4f,
                animationSpec = infiniteRepeatable(
                    animation = tween(1500, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "keep-peek-offset", // ui-text: ignore animation debug label
            )
            // Each hint drifts toward its own edge. Remove animations: they stand still.
            val trashPeekOffset = if (cueMotion) trashPeekOffsetAnimated else 0f
            val keepPeekOffset = if (cueMotion) keepPeekOffsetAnimated else 0f

            // Each mark sits on the side the photo moves toward (usability panel 2026-10-24: the bin at
            // the right edge, with delete a swipe left, sent two personas the wrong way): delete (or
            // the left-swipe folder) at the left edge, the swipe-right target at the right edge.
            val icon = leftSwipeIcon(leftSwipeAction)
            val color = cues.leftAccent
            val contentDesc = stringResource(
                R.string.cd_peek_left,
                SwipeLabels.leftDescription(leftSwipeAction, leftSwipeFolderName).asString(),
            )

            Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = trashPeekOffset.dp)
                    .graphicsLayer { alpha = hudAlpha * PEEK_ALPHA }
                    .clip(RoundedCornerShape(24.dp))
                    .background(cues.cueScrim)
                    .testTag("viewer.peek_left"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = contentDesc,
                        tint = color,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = null,
                    tint = color,
                    modifier = Modifier.size(16.dp),
                )
            }

            Row(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .offset(x = keepPeekOffset.dp)
                    .graphicsLayer { alpha = hudAlpha * PEEK_ALPHA }
                    .clip(RoundedCornerShape(24.dp))
                    .background(cues.cueScrim)
                    .testTag("viewer.peek_right"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    tint = cues.rightAccent,
                    modifier = Modifier.size(16.dp),
                )
                Box(
                    modifier = Modifier
                        .size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = swipeRightIcon(swipeRightVerb),
                        contentDescription = stringResource(
                            R.string.cd_peek_right,
                            SwipeLabels.rightDescription(swipeRightVerb, collectionFolderName).asString(),
                        ),
                        tint = cues.rightAccent,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        // ── Orientation section divider ──────────────────────────────
        if (isOrientationDivider) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 8.dp)
                    .graphicsLayer { alpha = hudAlpha },
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = colors.primaryContainer.copy(alpha = 0.85f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ScreenRotation,
                            contentDescription = null,
                            tint = colors.onPrimaryContainer,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.label_portrait_section),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onPrimaryContainer,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }

        // ── Persistent Favourite badge + RAW+JPG badge (top-start below app bar) ──
        if ((isFavourite || hasRawCompanion) && hudAlpha > 0f && !topBadgesSuppressed) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .testTag("viewer.badges")
                    .statusBarsPadding()
                    // Read-only (Selection viewer) is full screen in landscape: clear of a left
                    // navigation bar/cutout. The feed's landscape viewer sits between the side
                    // panels, which already inset, so it must not inset twice.
                    .then(if (readOnly) Modifier.horizontalSafeDrawingPadding() else Modifier)
                    .padding(start = 16.dp, top = 56.dp)
                    .graphicsLayer { alpha = hudAlpha },
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isFavourite) {
                    FavouriteBadge(synced = isFavouriteSynced, onOpen = onOpenFavourites)
                }
                if (hasRawCompanion) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = colors.secondaryContainer.copy(alpha = 0.85f),
                    ) {
                        Text(
                            text = stringResource(R.string.chip_raw_jpg),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSecondaryContainer,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }

        // ── Bottom HUD: EXIF card (start) and page counter (end) in ONE row, so a wide
        // card (large font scale) shrinks instead of running under the counter ─────────
        val exifForRow = if (showExifOverlay) image.exifData else null
        if (bottomHudAlpha > 0f && (exifForRow != null || showPageCounter)) {
            ViewerBottomHudRow(
                exif = exifForRow,
                fileName = image.fileName,
                showPageCounter = showPageCounter,
                pageIndex = pageIndex,
                totalCount = totalCount,
                isDiscovering = isDiscovering,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 100.dp)
                    .graphicsLayer { alpha = bottomHudAlpha },
            )
        }
    }
}

/** The portrait bottom HUD: the EXIF card at the start and the page counter at the end. */
@Composable
internal fun ViewerBottomHudRow(
    exif: ExifData?,
    fileName: String,
    showPageCounter: Boolean,
    pageIndex: Int,
    totalCount: Int,
    isDiscovering: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        if (exif != null) {
            ExifOverlay(
                exif = exif,
                fileName = fileName,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(end = 8.dp),
            )
        } else {
            Spacer(modifier = Modifier.width(0.dp))
        }
        if (showPageCounter) {
            PageCounterPill(
                pageIndex = pageIndex,
                total = totalCount,
                isDiscovering = isDiscovering,
            )
        }
    }
}

/**
 * The position pill "n / m" ("n / m+" while the folder is still being enumerated). One composable
 * for the portrait HUD and the landscape right panel, tagged `viewer.counter` on the Surface with
 * the Text as its direct child: the lab reads the position from that shape, and exactly one node
 * carries the tag per screen (the landscape feed passes `showPageCounter = false` to the viewer).
 */
@Composable
internal fun PageCounterPill(
    pageIndex: Int,
    total: Int,
    isDiscovering: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.testTag("viewer.counter"),
        shape = RoundedCornerShape(50),
        color = colors.surfaceContainerHigh.copy(alpha = 0.8f),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            colors.outline.copy(alpha = 0.2f),
        ),
    ) {
        Text(
            text = stringResource(
                if (isDiscovering) R.string.label_page_counter_more else R.string.label_page_counter,
                pageIndex + 1,
                total,
            ),
            style = MaterialTheme.typography.labelMedium,
            color = colors.primary,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

// ── Glassmorphic EXIF overlay ────────────────────────────────────────────

/** EXIF `DateTimeOriginal` formatted for the current locale, or null when the photo has none. */
@Composable
internal fun rememberCaptureDate(dateTimeOriginal: String?): String? {
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    return remember(dateTimeOriginal, locale) { CaptureDate.format(dateTimeOriginal, locale) }
}

@Composable
internal fun ExifOverlay(
    exif: ExifData,
    fileName: String,
    modifier: Modifier = Modifier,
) {
    val items = buildList {
        exif.iso?.let { add("ISO $it") }
        exif.shutterSpeed?.let { speed ->
            val formatted = if (speed < 1.0 && speed > 0.0) "1/${(1.0 / speed).toInt()}s" else "${speed}s"
            add(formatted)
        }
        exif.aperture?.let { add("f/%.1f".format(java.util.Locale.US, it)) }
        exif.focalLength?.let { add("${it.toInt()}mm") }
    }
    val captureDate = rememberCaptureDate(exif.dateTimeOriginal)
    if (items.isEmpty() && exif.lens == "Unknown" && captureDate == null) return

    val colors = MaterialTheme.colorScheme

    Surface(
        modifier = modifier.testTag("viewer.info"),
        shape = RoundedCornerShape(12.dp),
        color = colors.surfaceContainerLowest.copy(alpha = 0.5f),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            colors.outlineVariant.copy(alpha = 0.3f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // When it was taken, first: the camera's wall clock in the user's locale (F-TOK-028).
            if (captureDate != null) {
                Text(
                    text = captureDate,
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurface,
                    modifier = Modifier.testTag("viewer.info.date"),
                )
            }
            Text(
                // The name as it is on disk: upper-casing misstated names such as dsc_0001.arw.
                text = fileName,
                style = MaterialTheme.typography.labelLarge.copy(letterSpacing = 1.sp),
                color = colors.onSurface.copy(alpha = 0.7f),
                // Wraps at large font scales; never loses its middle (REQ-TOK-UX.05, lab 2026-10-24
                // "IMG_202…00.JPG" at 2.0). A file name is a value, not words: it may break anywhere.
                modifier = Modifier.testTag("viewer.info.file_name"),
            )

            if (items.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.PhotoCamera,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = colors.primary,
                    )
                    // Each value is one unbreakable token; at font scale 2.0 they flow onto a
                    // second line instead of breaking inside "f/2.8" (REQ-TOK-UX.05).
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items.forEachIndexed { i, item ->
                            Text(
                                text = if (i == 0) item else "· $item",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }

            if (exif.lens != "Unknown") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Lens,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = colors.tertiary,
                    )
                    Text(
                        text = exif.lens,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant.copy(alpha = 0.7f),
                        // Wraps at large font scales instead of losing the aperture (lab
                        // 2026-11-10, "PSTLab 35mm F1…" at 2.0), like the landscape panel.
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * The favourite badge under the top bar (`U-17`). A filled star means the system favourite flag
 * (MediaStore `IS_FAVORITE`) is set too; an outlined star means the favourite is only in Jackpix
 * for now (not synced yet, a source MediaStore does not index, or Android 10 and older).
 */
@Composable
internal fun FavouriteBadge(synced: Boolean, onOpen: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val stateDescription = stringResource(
        if (synced) R.string.cd_favourite_in_system else R.string.cd_favourite_only_here,
    )
    val openLabel = stringResource(R.string.cd_open_favourites)
    // The lit chip is where people look for their favourites (usability panel 2026-10-24): a tap
    // opens the Favourites list. Its look is unchanged (decision #33 (2) of 2026-11-12); the
    // 48 dp target reaches beyond the small pill.
    val open = if (onOpen == null) Modifier else Modifier
        .minimumInteractiveComponentSize()
        .clickable(onClickLabel = openLabel, role = Role.Button, onClick = onOpen)
    Surface(
        shape = RoundedCornerShape(50),
        color = colors.primaryContainer.copy(alpha = 0.85f),
        modifier = Modifier
            .then(open)
            .testTag(if (synced) "viewer.favourite_badge.synced" else "viewer.favourite_badge.local")
            .semantics(mergeDescendants = true) { this.stateDescription = stateDescription },
    ) {
        Row(
            modifier = Modifier.padding(start = 8.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (synced) Icons.Default.Star else Icons.Default.StarBorder,
                contentDescription = null,
                tint = colors.onPrimaryContainer,
                // Scales with the label, so the cue stays readable at large font sizes.
                modifier = Modifier.size(with(LocalDensity.current) { MaterialTheme.typography.labelSmall.fontSize.toDp() } + 3.dp),
            )
            Text(
                text = stringResource(R.string.chip_favourite),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onPrimaryContainer,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}
