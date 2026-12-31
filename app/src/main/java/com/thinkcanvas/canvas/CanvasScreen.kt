package com.thinkcanvas.canvas

import android.view.WindowInsetsController
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.DontMemoize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.thinkcanvas.BoardSaveAcknowledgement
import com.thinkcanvas.BoardSaveState
import com.thinkcanvas.R
import com.thinkcanvas.board.RegionLabelSize
import com.thinkcanvas.board.fittedViewport
import com.thinkcanvas.theme.CanvasPalette
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine

private val paper = CanvasPalette.Paper
internal val editorToolbarHeight = 54.dp

@Composable
fun CanvasScreen(
    board: BoardState,
    boardName: String,
    editorSession: TextEditorSession,
    saveState: StateFlow<BoardSaveState>,
    onRequestSave: (BoardSnapshot) -> BoardSaveAcknowledgement?,
    onRetrySave: () -> Unit,
    onOpenList: () -> Unit,
    onShareSelection: (Set<String>) -> Unit,
    edgeAutoPanProfile: EdgeAutoPanProfile = EdgeAutoPanProfile.Default,
    viewportHistory: ViewportHistory? = null,
    externalInteractionBlocked: () -> Boolean = { false },
    onImportReadiness: ((Boolean, () -> Boolean) -> Unit)? = null,
    onAddImage: ((com.thinkcanvas.image.ImagePickerSource, WorldPoint, Float, Float) -> Unit)? = null,
    imageResources: com.thinkcanvas.image.ImageResources? = null,
    initialViewport: ViewportFocus? = null,
    onSaveViewport: ((ViewportFocus) -> Unit)? = null,
) {
    val toolsState = rememberSaveable(stateSaver = toolsSaver) { mutableStateOf(CanvasTools()) }
    val imagePickerOpenState = rememberSaveable { mutableStateOf(false) }
    val discardTargetState = rememberSaveable { mutableStateOf<String?>(null) }
    val memory = remember { CanvasMemory(toolsState, imagePickerOpenState, discardTargetState) }
    val navigation = viewportHistory ?: remember(board) { ViewportHistory() }
    var viewport by navigation.viewportState
    val animationBoundary = remember(navigation) { ViewportAnimationBoundary(navigation) }
    var viewportAnimating by animationBoundary.animatingState
    val currentSaveState by saveState.collectAsState()
    val latestExternalBlock = rememberUpdatedState(externalInteractionBlocked)
    val saving = currentSaveState is BoardSaveState.Running || latestExternalBlock.value()
    val saveFailed = currentSaveState is BoardSaveState.Failed
    val blankTapBoundary = remember(board, editorSession) { BlankTapBoundary() }
    // Nested chrome reports bounds in the same canvas coordinates as top-level boundsInParent.
    val canvasLayout = remember { arrayOfNulls<LayoutCoordinates>(1) }
    fun canvasBounds(coordinates: LayoutCoordinates): Rect =
        canvasLayout[0]?.takeIf { it.isAttached }?.localBoundingBoxOf(coordinates)
            ?: coordinates.boundsInParent()
    val uiScope = rememberCoroutineScope()
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val haptic = LocalHapticFeedback.current
    val focusRequester = remember { FocusRequester() }
    val windowInfo = LocalWindowInfo.current
    val inputView = LocalView.current
    val regionNameFocusRequester = remember { FocusRequester() }
    val canvasTextStyle = LocalTextStyle.current
    val regionLabelStyle = canvasTextStyle.copy(fontSize = DetailedRenderFacts.REGION_LABEL_SIZE_SP.sp)
    val searchFocusRequester = remember { FocusRequester() }
    val viewConfiguration = LocalViewConfiguration.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val touchSlop = viewConfiguration.touchSlop
    val longPressMillis = viewConfiguration.longPressTimeoutMillis
    val doubleTapTimeoutMillis = viewConfiguration.doubleTapTimeoutMillis
    val doubleTapMinTimeMillis = viewConfiguration.doubleTapMinTimeMillis
    val doubleTapSlop = android.view.ViewConfiguration.get(context).scaledDoubleTapSlop.toFloat()
    val lifecycleOwner = LocalLifecycleOwner.current
    val imeInsets = WindowInsets.ime
    val imeBottom = imeInsets.getBottom(density)
    val bodyDp = with(density) { 14.sp.toDp().value }
    val titleDp = with(density) { 15.sp.toDp().value }
    val titleTier = semanticTier(bodyDp, viewport.scale)
    val titleMinimumDp = if (titleTier == SemanticTier.FAR) 9f else 11f
    val titleLineHeightWorld = with(density) {
        (maxOf(titleDp, titleMinimumDp / viewport.scale).dp.toSp() * 1.5f).toDp().toPx()
    }
    val rawSearchMatches = if (memory.searchOpen.value) board.snapshot().searchCanvas(memory.searchQuery.value) else emptyList()
    val matchIds = rawSearchMatches.map { it.id }.toSet()
    val snapshot = board.snapshot()
    val keptIds = memory.selection.value.ids + matchIds + listOfNotNull(editorSession.regionNameDraft.value?.id)
    val initialProjection = snapshot.semanticProjection(viewport.scale, bodyDp,
        keptIds, density.density, titleDp, titleLineHeightWorld)
    val boundaryShapes = snapshot.shapes.filter { initialProjection.titleBoundary(it.id) }
    fun measureTextExtent(element: TextElement, atScale: Float,
                          keepIds: Set<String>, visibleShapes: List<ShapeElement>): TextExtent {
        val tier = semanticTier(bodyDp, atScale)
        val title = element.kind == TextKind.TITLE
        val minimumDp = when (tier) {
            SemanticTier.NEAR -> if (title) 11f else 10f
            SemanticTier.MID -> if (title) 11f else 9.5f
            SemanticTier.FAR -> if (title) 9f else 10f
        }
        val size = with(density) {
            maxOf(if (title) titleDp else bodyDp, minimumDp / atScale).dp.toSp()
        }
        val lineWorld = with(density) { (size * 1.5f).toDp().toPx() }
        val widthDp = if (title && tier != SemanticTier.NEAR && element.id !in keepIds)
            snapshot.titleAvailableWidth(element, lineWorld, visibleShapes)
                ?.let { (it / density.density).dp } ?: 166.dp
        else 166.dp
        val measured = textMeasurer.measure(
            text = AnnotatedString(element.text),
            style = canvasTextStyle.copy(fontSize = size, lineHeight = size * 1.5f,
                fontWeight = if (title) FontWeight.Bold else FontWeight.Normal),
            maxLines = if (tier == SemanticTier.NEAR) Int.MAX_VALUE else 1,
            overflow = TextOverflow.Ellipsis,
            constraints = Constraints(maxWidth = with(density) {
                widthDp.roundToPx().coerceAtLeast(0) }),
        ).size
        return TextExtent(measured.width.toFloat(), measured.height.toFloat())
    }
    val measuredTextExtents = remember(board.elements, board.shapes, viewport.scale, density,
        canvasTextStyle, memory.selection.value.ids, matchIds) {
        board.elements.associate { element ->
            element.id to measureTextExtent(element, viewport.scale, keptIds, boundaryShapes)
        }
    }
    val measuredRegionLabelSizes = remember(snapshot.shapes, memory.canvasSize.value.width, density, regionLabelStyle) {
        val labelWidth = (memory.canvasSize.value.width - 40).coerceAtLeast(1)
        snapshot.shapes.filter { it.kind == ShapeKind.REGION && it.name.isNotBlank() }
            .associate { shape ->
                val size = textMeasurer.measure(AnnotatedString(shape.name),
                    style = regionLabelStyle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    constraints = Constraints(maxWidth = labelWidth)).size
                shape.id to RegionLabelSize(size.width.toFloat(), size.height.toFloat())
            }
    }
    DisposableEffect(navigation) {
        onDispose {
            animationBoundary.active = false
            animationBoundary.stop(record = animationBoundary.fling)
        }
    }
    fun fitAllContent(): Viewport {
        var fitted = snapshot.fittedViewport(memory.canvasSize.value.width.toFloat(), memory.canvasSize.value.height.toFloat())
        for (pass in 0 until 8) {
            val approximateProjection = snapshot.semanticProjection(fitted.scale, bodyDp,
                pixelsPerDp = density.density, titleDp = titleDp)
            val visibleShapes = snapshot.shapes.filter { approximateProjection.titleBoundary(it.id) }
            val textSizes = snapshot.texts.associate { element ->
                element.id to measureTextExtent(element, fitted.scale, emptySet(), visibleShapes)
            }
            val resolvedTextBounds = textSizes.mapNotNull { (id, extent) ->
                val text = snapshot.texts.first { it.id == id }
                id to WorldBounds(text.x, text.y, text.x + extent.width, text.y + extent.height)
            }.toMap()
            val geometry = snapshot.resolveRenderedGeometry(resolvedTextBounds,
                fitted.scale, density.density)
            val displayProjection = snapshot.semanticProjection(fitted.scale, bodyDp,
                pixelsPerDp = density.density, titleDp = titleDp,
                resolvedRenderedBounds = geometry.boundsById)
            val visibleLabels = measuredRegionLabelSizes.filterKeys { id ->
                displayProjection.visible(id) && !displayProjection.farLikeRegion(id)
            }
            val next = snapshot.fittedViewport(memory.canvasSize.value.width.toFloat(), memory.canvasSize.value.height.toFloat(),
                visibleLabels, textSizes, maximumScale = fitted.scale, renderedGeometry = geometry)
            val settled = next.scale >= fitted.scale - .001f
            fitted = next
            if (settled) break
        }
        return fitted
    }
    LaunchedEffect(board, memory.canvasSize.value, density, canvasTextStyle) {
        animationBoundary.stop(record = animationBoundary.fling)
        navigation.resize(memory.canvasSize.value.width.toFloat(), memory.canvasSize.value.height.toFloat(), density.density)
        if (!navigation.initialized && memory.canvasSize.value.width > 0 && memory.canvasSize.value.height > 0) {
            if (initialViewport == null || !navigation.initializeFocus(initialViewport))
                navigation.initialize(fitAllContent())
        }
    }
    if (onSaveViewport != null) PersistViewport(navigation,
        { memory.manualGestureActive.value || viewportAnimating }, onSaveViewport)
    val resolvedTextBounds = measuredTextExtents.mapNotNull { (id, extent) ->
        val text = snapshot.texts.firstOrNull { it.id == id } ?: return@mapNotNull null
        id to WorldBounds(text.x, text.y, text.x + extent.width, text.y + extent.height)
    }.toMap()
    val renderedGeometry = remember(resolvedTextBounds, snapshot.shapes, snapshot.arrows,
        snapshot.ink, snapshot.images, viewport.scale, density.density) {
        snapshot.resolveRenderedGeometry(resolvedTextBounds, viewport.scale, density.density)
    }
    val searchMatches = rawSearchMatches.map { match ->
        val bounds = renderedGeometry.bounds(match.id)
        if (bounds == null) match else match.copy(bounds = bounds)
    }
    val currentMatch = searchMatches.getOrNull(memory.searchPosition.value)
    val projection = board.snapshot().semanticProjection(viewport.scale, bodyDp,
        keptIds, density.density, titleDp, titleLineHeightWorld,
        renderedGeometry.boundsById)
    val latestBodyDp = rememberUpdatedState(bodyDp)
    val latestHits = rememberUpdatedState(CanvasHitTesting(
        viewport, snapshot, projection, renderedGeometry, memory.selection.value.ids,
        measuredRegionLabelSizes, memory.elementSizes, density,
    ))
    val interaction = CanvasInteraction(
        latestHits = latestHits,
        board = board,
        editorSession = editorSession,
        saveState = saveState,
        onRequestSave = onRequestSave,
        onRetrySave = onRetrySave,
        onOpenList = onOpenList,
        navigation = navigation,
        animationBoundary = animationBoundary,
        blankTapBoundary = blankTapBoundary,
        uiScope = uiScope,
        density = density,
        keyboard = keyboard,
        focusManager = focusManager,
        inputView = inputView,
        resources = resources,
        doubleTapTimeoutMillis = doubleTapTimeoutMillis,
        lifecycleOwner = lifecycleOwner,
        imeInsets = imeInsets,
        imeBottom = imeBottom,
        latestExternalBlock = latestExternalBlock,
        saving = saving,
        saveFailed = saveFailed,
        latestTools = rememberUpdatedState(toolsState.value),
        memory = memory,
    )
    with(interaction) {
        val regionNameId = regionDraft?.id
        val searchNavigationGroup = remember(searchOpen) { Any() }

        if (onImportReadiness != null) {
            val latestReadiness = rememberUpdatedState(onImportReadiness)
            val readyForImport = importReady()
            SideEffect { onImportReadiness(readyForImport, ::importReady) }
            DisposableEffect(Unit) {
                onDispose { latestReadiness.value(false) { false } }
            }
        }

        val indicatorNames = remember(snapshot.texts, snapshot.shapes, snapshot.ink, snapshot.arrows, snapshot.images) {
            buildMap {
                snapshot.texts.forEach { put(it.id, it.text.take(32)) }
                snapshot.shapes.forEach { put(it.id, when (it.kind) {
                    ShapeKind.REGION -> it.name.ifBlank { resources.getString(R.string.canvas_target_region) }.take(32)
                    ShapeKind.RECTANGLE -> resources.getString(R.string.canvas_target_rectangle)
                    ShapeKind.ELLIPSE -> resources.getString(R.string.canvas_target_ellipse)
                }) }
                snapshot.ink.forEach { put(it.id, resources.getString(R.string.canvas_target_ink)) }
                snapshot.arrows.forEach { put(it.id, resources.getString(R.string.canvas_target_arrow)) }
                snapshot.images.forEach { put(it.id, it.altText.ifBlank { resources.getString(R.string.canvas_target_image) }.take(32)) }
            }
        }
        fun targetName(id: String): String = indicatorNames[id].orEmpty()

        val indicatorTargets = if (indicatorsAllowed()) buildList {
            currentMatch?.let { match -> add(IndicatorTarget(IndicatorKind.SEARCH, setOf(match.id),
                match.bounds, resources.getString(R.string.canvas_indicator_search, (searchPosition + 1).toString(), targetName(match.id)))) }
            renderedGeometry.union(selectedIds)?.let { bounds ->
                add(IndicatorTarget(IndicatorKind.SELECTION, selectedIds, bounds,
                    if (selectedIds.size == 1) resources.getString(R.string.canvas_indicator_selection_single, targetName(selectedIds.single()))
                    else resources.getString(R.string.canvas_indicator_selection_group, selectedIds.size.toString())))
            }
        } else emptyList()
        val indicatorGap = with(density) { 8.dp.toPx() }
        val topChromeKeys = setOf("board", "search", "searchButton", "guidance", "shareSelection")
        val viewControlsVisible = viewHistoryAllowed()
        val bottomChromeKeys = setOf("history", "zoom", "fitAll", "tools", "toolPalette", "viewportHistory")
        val indicatorChrome = chromeBounds.filterKeys {
            !it.startsWith("indicator:") && (it != "viewportHistory" || viewControlsVisible)
        }
        val indicatorSafeBounds = Rect(indicatorGap,
            (indicatorChrome.filterKeys { it in topChromeKeys }.values.maxOfOrNull { it.bottom } ?: 0f) + indicatorGap,
            canvasSize.width - indicatorGap,
            (indicatorChrome.filterKeys { it in bottomChromeKeys }.values.minOfOrNull { it.top }
                ?: canvasSize.height.toFloat()) - indicatorGap)
        val indicatorLayouts = offscreenIndicatorLayouts(indicatorTargets, viewport, canvasSize,
            density.density, indicatorSafeBounds, indicatorChrome.values.toList())
        val latestIndicatorLayouts = rememberUpdatedState(indicatorLayouts)

        DisposableEffect(blankTapBoundary) {
            onDispose {
                blankTapBoundary.active = false
                cancelBlankTap()
            }
        }
        LaunchedEffect(board, editorSession, blankTapBoundary) {
            snapshotFlow {
                // Observe authority changes independently of the confirmation job's final check.
                listOf(draft, regionDraft, imageDraft, imagePickerOpen, pendingImageAcknowledgement,
                    pendingDraftAcknowledgement, currentSaveState, tool, inkTool,
                    discardTarget, menuTarget, attachmentEditor, moveOwner, gestureGeneration, toolsExpanded,
                    board.snapshot(), selectedId, selectedIds, searchOpen, latestExternalBlock.value())
            }.collect {
                blankTapBoundary.pending?.let { if (!blankTapIsLive(it)) cancelBlankTap() }
            }
        }

        LaunchedEffect(moveOwner, edgeAutoPanProfile, density.density, canvasSize) {
            val owner = moveOwner ?: return@LaunchedEffect
            snapshotFlow {
                edgeAutoPanVelocity(owner.pointer, canvasSize, density.density, edgeAutoPanProfile) != Offset.Zero
            }.collectLatest { atEdge ->
                if (atEdge) {
                    var previousFrame: Long? = null
                    while (moveIsLive(owner)) {
                        withFrameNanos { frame ->
                            // Queued frames can arrive before coroutine cancellation/recomposition.
                            if (moveIsLive(owner)) {
                                val velocity = edgeAutoPanVelocity(owner.pointer, canvasSize,
                                    density.density, edgeAutoPanProfile)
                                val seconds = previousFrame?.let { edgeAutoPanFrameSeconds(frame - it) } ?: 0f
                                previousFrame = frame
                                if (velocity != Offset.Zero && seconds > 0f) {
                                    viewport = viewport.pan(velocity.x * seconds, velocity.y * seconds)
                                    movePreview = owner.ids to worldDragDelta(viewport, owner.anchor, owner.pointer)
                                }
                            }
                        }
                    }
                    cancelMove(owner)
                }
            }
        }

        // Observe guards even while the pointer is in the central, non-ticking band.
        LaunchedEffect(currentSaveState, pendingDraftAcknowledgement, draft, regionDraft,
            board.elements, board.shapes, board.arrows, board.ink, board.images, imageDraft, imagePickerOpen, discardTarget, attachmentEditor,
            menuTarget, searchOpen) {
            moveOwner?.let { if (!moveIsLive(it)) cancelMove(it) }
        }
        DisposableEffect(board, lifecycleOwner, edgeAutoPanProfile, density.density) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) {
                    invalidatePointerContinuation()
                    clearInteractionPreviews()
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                invalidatePointerContinuation()
                clearInteractionPreviews()
            }
        }

        val panFling = rememberPanFling(animationBoundary, navigation, uiScope, { stopViewportAnimation() }) {
            panFlingContext(windowInfo.isWindowFocused)
        }

        LaunchedEffect(pendingDraftAcknowledgement) {
            val acknowledgement = pendingDraftAcknowledgement ?: return@LaunchedEffect
            acknowledgement.await()
            if (pendingDraftAcknowledgement === acknowledgement) {
                closeDraft()
                pendingNewElementId = null
                pendingDraftAcknowledgement = null
            }
        }

        LaunchedEffect(pendingImageAcknowledgement) {
            val acknowledgement = pendingImageAcknowledgement ?: return@LaunchedEffect
            acknowledgement.await()
            if (pendingImageAcknowledgement === acknowledgement) {
                pendingImageAcknowledgement = null
                closeImageDescription()
            }
        }

        fun focusTarget(match: CanvasMatch, group: Any? = null) {
            if (canvasSize == IntSize.Zero) return
            val width = canvasSize.width.toFloat()
            val height = canvasSize.height.toFloat()
            val initialTarget = viewport.focusMatch(match, width, height)
            val targetMatch = board.elements.firstOrNull { it.id == match.id }?.let { element ->
                val targetTier = semanticTier(bodyDp, initialTarget.scale)
                val targetMinDp = if (targetTier == SemanticTier.FAR) 9f else 11f
                val targetLineWorld = with(density) {
                    (maxOf(titleDp, targetMinDp / initialTarget.scale).dp.toSp() * 1.5f).toDp().toPx()
                }
                val targetProjection = snapshot.semanticProjection(initialTarget.scale, bodyDp,
                    keptIds, density.density, titleDp, targetLineWorld)
                val targetShapes = snapshot.shapes.filter { targetProjection.visible(it.id) }
                val extent = measureTextExtent(element, initialTarget.scale, keptIds, targetShapes)
                match.copy(bounds = WorldBounds(element.x, element.y,
                    element.x + extent.width, element.y + extent.height))
            } ?: match
            animateViewport(viewport.focusMatch(targetMatch, width, height), group)
        }

        fun focusMatch(index: Int, group: Any? = null) {
            if (saveBlocked() || searchMatches.isEmpty()) return
            searchPosition = searchIndex(index, 0, searchMatches.size)
            focusTarget(searchMatches[searchPosition], group)
        }

        fun navigateIndicator(target: IndicatorTarget): Boolean {
            if (!indicatorsAllowed() || board.snapshot() != snapshot || latestIndicatorLayouts.value.none {
                it.target.kind == target.kind && it.target.ids == target.ids }) return false
            when (target.kind) {
                IndicatorKind.SEARCH -> {
                    val liveMatch = if (searchOpen) board.snapshot().searchCanvas(searchQuery)
                        .getOrNull(searchPosition) else null
                    if (liveMatch?.id !in target.ids) return false
                    focusMatch(searchPosition)
                }
                IndicatorKind.SELECTION -> {
                    if (selectedIds != target.ids) return false
                    val geometry = hits.geometry
                    val bounds = geometry.union(selectedIds) ?: return false
                    val text = board.elements.singleOrNull { it.id in selectedIds }
                        ?.takeIf { selectedIds.size == 1 }
                    if (text != null) focusTarget(CanvasMatch(text.id, bounds, false)) else {
                        val selectedGeometry = ResolvedRenderedGeometry(
                            geometry.boundsById.filterKeys { it in selectedIds })
                        animateViewport(board.snapshot().fittedViewport(canvasSize.width.toFloat(),
                            canvasSize.height.toFloat(), measuredRegionLabelSizes.filterKeys { it in selectedIds },
                            renderedGeometry = selectedGeometry))
                    }
                }
            }
            cancelBlankTap()
            return true
        }

        LaunchedEffect(snapshot, pendingHistoryFocus, canvasSize) {
            val request = pendingHistoryFocus ?: return@LaunchedEffect
            if (board.snapshot() != request.expected) {
                pendingHistoryFocus = null
                return@LaunchedEffect
            }
            if (snapshot != request.expected || !navigation.initialized) return@LaunchedEffect
            val ids = affectedHistoryDisplayIds(request.before, snapshot, request.beforeGeometry,
                renderedGeometry, viewport.scale, density.density)
            val geometry = historyDisplayBounds(ids, request.beforeGeometry, renderedGeometry)
            val offscreen = geometry.boundsById.any { (id, bounds) ->
                val (left, top) = viewport.worldToScreen(bounds.left, bounds.top)
                val (right, bottom) = viewport.worldToScreen(bounds.right, bounds.bottom)
                right < 0f || bottom < 0f || left > canvasSize.width || top > canvasSize.height ||
                    renderedGeometry.bounds(id) != null && !projection.visible(id)
            }
            pendingHistoryFocus = null
            if (!offscreen) return@LaunchedEffect
            val bounds = geometry.union() ?: return@LaunchedEffect
            val text = snapshot.texts.singleOrNull { it.id in ids }
                ?.takeIf { ids.size == 1 }
            if (text != null) focusTarget(CanvasMatch(text.id, bounds, false)) else
                animateViewport(snapshot.fittedViewport(canvasSize.width.toFloat(), canvasSize.height.toFloat(),
                    measuredRegionLabelSizes.filterKeys { it in ids }, renderedGeometry = geometry))
        }

        val latestFinalizeDraft = rememberUpdatedState({ finalizeDraft() })
        val latestCommitRegionName = rememberUpdatedState({ sessionId: String -> commitRegionName(sessionId) })

        suspend fun focusEditorInput(requester: FocusRequester, isCurrent: () -> Boolean) {
            if (!isCurrent()) return
            val requestJob = currentCoroutineContext().job
            pendingInputRequests.add(requestJob)
            try {
                snapshotFlow { windowInfo.isWindowFocused }.first { it }
                if (!isCurrent()) return
                requester.requestFocus()
                // Read-only editors retain focus, but cannot create an editable input connection.
                if (exitBlocked()) return
                val controller = inputView.windowInsetsController ?: return
                val ready = awaitEditorImeWindow(
                    isCurrent = { isCurrent() && !exitBlocked() },
                    awaitWindowOwnership = {
                        snapshotFlow { windowInfo.isWindowFocused && inputView.hasWindowFocus() }.first { it }
                    },
                    awaitImeControl = {
                        suspendCancellableCoroutine<Unit> { continuation ->
                            val listener = object : WindowInsetsController.OnControllableInsetsChangedListener {
                                override fun onControllableInsetsChanged(controller: WindowInsetsController, typeMask: Int) {
                                    if (continuation.isActive && typeMask and android.view.WindowInsets.Type.ime() != 0) {
                                        // Ownership is checked after the frame, independently of IME control.
                                        // Do not mutate the platform listener list during its dispatch.
                                        inputView.post { controller.removeOnControllableInsetsChangedListener(this) }
                                        continuation.resume(Unit)
                                    }
                                }
                            }
                            continuation.invokeOnCancellation {
                                controller.removeOnControllableInsetsChangedListener(listener)
                            }
                            if (continuation.isActive) controller.addOnControllableInsetsChangedListener(listener)
                        }
                    },
                    awaitFrame = {
                        withFrameNanos { }
                        // A Compose frame can precede the native window/input dispatch.
                        // Hand off to the View queue before the final ownership check and show.
                        suspendCancellableCoroutine<Unit> { continuation ->
                            val dispatch = Runnable {
                                if (continuation.isActive) continuation.resume(Unit)
                            }
                            continuation.invokeOnCancellation { inputView.removeCallbacks(dispatch) }
                            inputView.post(dispatch)
                        }
                    },
                    hasWindowFocus = { inputView.hasWindowFocus() },
                )
                if (ready) controller.show(android.view.WindowInsets.Type.ime())
            } finally {
                pendingInputRequests.remove(requestJob)
            }
        }

        val inputAllowed = currentSaveState == BoardSaveState.Idle && pendingDraftAcknowledgement == null &&
            !latestExternalBlock.value()
        LaunchedEffect(draft?.sessionId, draft?.id, draft?.x, draft?.y, discardTarget, inputAllowed) {
            val current = draft
            if (current != null && discardTarget == null) {
                val sessionId = current.sessionId
                focusEditorInput(focusRequester) {
                    editorSession.draft.value?.sessionId == sessionId && discardTarget == null
                }
            }
        }
        LaunchedEffect(searchOpen, inputAllowed) {
            if (searchOpen) {
                focusEditorInput(searchFocusRequester) {
                    searchOpen && editorSession.draft.value == null && discardTarget == null
                }
            } else chromeBounds.remove("search")
        }
        LaunchedEffect(searchOpen, searchQuery, board.elements, board.shapes, board.images) {
            // A content-history change owns this navigation, including an unchanged visible camera.
            val historyNavigation = searchHistoryNavigation
            searchHistoryNavigation = null
            if (searchOpen && historyNavigation?.first == snapshot && historyNavigation.second == searchQuery) {
                searchPosition = searchPosition.coerceIn(0, maxOf(0, searchMatches.size - 1))
                return@LaunchedEffect
            }
            if (searchOpen && searchQuery.isNotBlank() && searchMatches.isNotEmpty())
                focusMatch(0, searchNavigationGroup)
        }

        LaunchedEffect(menuTarget) { if (menuTarget == null) chromeBounds.remove("menu") }
        LaunchedEffect(regionNameId) { if (regionNameId == null) chromeBounds.remove("regionName") }
        LaunchedEffect(discardTarget, draft?.sessionId, regionDraft?.sessionId, imageDraft?.sessionId) {
            val currentTarget = draft?.let { "text:${it.sessionId}" }
                ?: regionDraft?.let { "region:${it.sessionId}" }
                ?: imageDraft?.let { "image:${it.sessionId}" }
            if (discardTarget != null && discardTarget != currentTarget) discardTarget = null
        }
        LaunchedEffect(projection.hidden, menuTarget, attachmentEditor, regionNameId) {
            if (menuTarget?.let { !projection.visible(it) } == true) menuTarget = null
            if (attachmentEditor?.first?.let { !projection.visible(it) } == true)
                attachmentEditor = null
            if (regionNameId?.let { !projection.visible(it) } == true) {
                closeRegionName()
            }
        }
        LaunchedEffect(regionDraft?.sessionId, regionNameId, discardTarget, inputAllowed) {
            val current = regionDraft
            if (regionNameId != null && current != null && discardTarget == null) {
                val sessionId = current.sessionId
                focusEditorInput(regionNameFocusRequester) {
                    editorSession.regionNameDraft.value?.sessionId == sessionId &&
                        editorSession.draft.value == null && discardTarget == null
                }
            }
        }
        LaunchedEffect(guidance, pickupHint, tool, inkTool, selectedIds) {
            if (guidance == null && pickupHint == null && tool == SpatialTool.NONE && inkTool == null && selectedIds.size <= 1)
                chromeBounds.remove("guidance")
        }
        LaunchedEffect(guidance, tool) {
            if (guidance != null && tool == SpatialTool.NONE) {
                delay(1800)
                guidance = null
            }
        }

        val hardwareInput = rememberCanvasHardwareInput(textInputActive(), selectedIds)
        fun handleWheel(input: WheelInput): Boolean {
            if (!wheelAllowed(Offset(input.x, input.y), latestIndicatorLayouts)) return false
            stopFling()
            stopViewportAnimation()
            pendingHistoryFocus = null
            cancelBlankTap()
            // 再コンポーズ前に続けて届いた回転も、navigation の現在値へ累積する。連続した回転は、
            // ほかの視点移動が入るまで表示履歴の一段階にまとめる。
            hardwareInput.wheelNavigation.apply(navigation) {
                it.wheel(input, hardwareInput.pixelsPerScrollX, hardwareInput.pixelsPerScrollY)
            }
            return true
        }

        fun handleCanvasInput(input: CanvasInput): Boolean = when (input) {
            CanvasInput.SystemBack -> { stepBack(); true }
            is CanvasInput.Key -> hardwareInput.dispatch(input.event,
                CanvasKeyContext(textInputActive(), hardwareInput.canvasFocused, selectedIds.isNotEmpty()), ::runKeyCommand)
            is CanvasInput.Wheel -> handleWheel(input.wheel)
        }
        // Back・キー・ホイールを一つの lambda で受ける。
        val canvasInput = @DontMemoize { input: CanvasInput -> handleCanvasInput(input) }
        BackHandler { canvasInput(CanvasInput.SystemBack) }

        Box(
            modifier = Modifier.fillMaxSize().background(paper).safeDrawingPadding()
                .onSizeChanged { canvasSize = it }.onPlaced { canvasLayout[0] = it }.clipToBounds()
                .canvasHardwareInput(hardwareInput, board, canvasInput)
                .semantics {
                    contentDescription = resources.getString(R.string.canvas_description)
                    customActions = listOf(
                        CustomAccessibilityAction(resources.getString(R.string.canvas_action_gap_right)) {
                            if (saveBlocked() || canvasSize == IntSize.Zero) false else {
                                val (x, y) = viewport.screenToWorld(canvasSize.width / 2f, canvasSize.height / 2f)
                                board.insertGap(WorldPoint(x, y), true, 40f).also { if (it) saveSnapshot() }
                            }
                        },
                        CustomAccessibilityAction(resources.getString(R.string.canvas_action_gap_down)) {
                            if (saveBlocked() || canvasSize == IntSize.Zero) false else {
                                val (x, y) = viewport.screenToWorld(canvasSize.width / 2f, canvasSize.height / 2f)
                                board.insertGap(WorldPoint(x, y), false, 40f).also { if (it) saveSnapshot() }
                            }
                        },
                    )
                }.let { modifier ->
                    pointerModifier(modifier, gestureGeneration, latestIndicatorLayouts, latestFinalizeDraft,
                        latestCommitRegionName, latestBodyDp, touchSlop, longPressMillis, doubleTapMinTimeMillis,
                        doubleTapSlop, haptic, panFling)
                },
        ) {
            if (board.elements.isEmpty() && board.shapes.isEmpty() && board.arrows.isEmpty() &&
                board.ink.isEmpty() && board.images.isEmpty() && draft == null) {
                Text(
                    stringResource(R.string.empty_hint), color = CanvasPalette.Hint, fontSize = 13.sp,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            CanvasContent(imageResources, measuredTextExtents, projection, matchIds, currentMatch,
                keptIds, bodyDp, titleDp, titleLineHeightWorld, focusRequester)

            if (indicatorLayouts.isNotEmpty()) {
                CanvasIndicators(indicatorLayouts, chromeBounds, ::navigateIndicator)
            }

            CanvasScreenControls(interaction, boardName, onShareSelection, onAddImage, currentSaveState,
                snapshot, projection, renderedGeometry, bodyDp, searchMatches, searchFocusRequester,
                regionNameFocusRequester, indicatorGap, topChromeKeys, viewControlsVisible,
                ::canvasBounds, { focusMatch(it) }, ::fitAllContent)
        }
    }
}

internal fun Modifier.offsetPx(x: Float, y: Float): Modifier = this.then(
    Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) },
)
