package com.thinkcanvas.canvas

import android.content.res.Resources
import android.view.View
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.thinkcanvas.BoardSaveAcknowledgement
import com.thinkcanvas.BoardSaveState
import com.thinkcanvas.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

internal class BlankTapBoundary {
    var active = true
    var pending: BlankTap? = null
    var confirmation: Job? = null
}

internal data class HistoryFocusRequest(
    val before: BoardSnapshot,
    val expected: BoardSnapshot,
    val beforeGeometry: ResolvedRenderedGeometry,
)

internal class CanvasMemory(
    val toolsState: MutableState<CanvasTools>,
    val imagePickerOpenState: MutableState<Boolean>,
    val discardTargetState: MutableState<String?>,
) {
    val selection = mutableStateOf(CanvasSelection())
    val move = mutableStateOf(CanvasMove())
    val pendingHistoryFocus = mutableStateOf<HistoryFocusRequest?>(null)
    val inkPreview = mutableStateOf<InkPreview?>(null)
    val spatialPreview = mutableStateOf<SpatialPreview?>(null)
    val lassoPoints = mutableStateOf<List<WorldPoint>>(emptyList())
    val gapPreview = mutableStateOf<Pair<WorldPoint, WorldPoint>?>(null)
    val menuTarget = mutableStateOf<String?>(null)
    val attachmentEditor = mutableStateOf<Pair<String, HandleKind>?>(null)
    val guidance = mutableStateOf<String?>(null)
    val pickupHint = mutableStateOf<String?>(null)
    val canvasSize = mutableStateOf(IntSize.Zero)
    val manualGestureActive = mutableStateOf(false)
    val searchOpen = mutableStateOf(false)
    val searchQuery = mutableStateOf("")
    val searchHistoryNavigation = mutableStateOf<Pair<BoardSnapshot, String>?>(null)
    val searchPosition = mutableStateOf(0)
    val elementSizes = mutableStateMapOf<String, IntSize>()
    val chromeBounds = mutableStateMapOf<String, Rect>()
    val textEditorBounds = mutableStateOf<Rect?>(null)
    val editorToolbarBounds = mutableStateOf<Rect?>(null)
    val pendingInputRequests = mutableSetOf<Job>()
}

internal val toolsSaver = listSaver<CanvasTools, Any>(
    save = { listOf(it.spatial.name, it.ink?.name.orEmpty(), it.expanded) },
    restore = {
        CanvasTools(SpatialTool.valueOf(it[0] as String),
            (it[1] as String).takeIf(String::isNotEmpty)?.let(InkKind::valueOf), it[2] as Boolean)
    },
)

// 画面の再構成ごとに環境を受け取り、継続中の入力とは同じ状態を共有する。
internal class CanvasInteraction(
    latestHits: State<CanvasHitTesting>,
    val board: BoardState,
    val editorSession: TextEditorSession,
    val saveState: StateFlow<BoardSaveState>,
    val onRequestSave: (BoardSnapshot) -> BoardSaveAcknowledgement?,
    val onRetrySave: () -> Unit,
    val onOpenList: () -> Unit,
    val navigation: ViewportHistory,
    val animationBoundary: ViewportAnimationBoundary,
    val blankTapBoundary: BlankTapBoundary,
    val uiScope: CoroutineScope,
    val density: Density,
    val keyboard: SoftwareKeyboardController?,
    val focusManager: FocusManager,
    val inputView: View,
    val resources: Resources,
    val doubleTapTimeoutMillis: Long,
    val lifecycleOwner: LifecycleOwner,
    val imeInsets: WindowInsets,
    val imeBottom: Int,
    val latestExternalBlock: State<() -> Boolean>,
    val saving: Boolean,
    val saveFailed: Boolean,
    latestTools: State<CanvasTools>,
    val memory: CanvasMemory,
) {
    val renderedTools by latestTools
    val hits by latestHits
    var viewport by navigation.viewportState
    var selection by memory.selection
    val selectedIds get() = selection.ids
    val selectedId get() = selection.textId
    var tools by memory.toolsState
    val tool get() = tools.spatial
    val inkTool get() = tools.ink
    val toolsExpanded get() = tools.expanded
    var move by memory.move
    val gestureGeneration get() = move.generation
    var pendingHistoryFocus by memory.pendingHistoryFocus
    var inkPreview by memory.inkPreview
    var spatialPreview by memory.spatialPreview
    var lassoPoints by memory.lassoPoints
    var gapPreview by memory.gapPreview
    var menuTarget by memory.menuTarget
    var attachmentEditor by memory.attachmentEditor
    var imagePickerOpen by memory.imagePickerOpenState
    var imageDraft by editorSession.imageDescriptionDraft
    var pendingImageAcknowledgement by editorSession.pendingImageAcknowledgement
    var regionDraft by editorSession.regionNameDraft
    var discardTarget by memory.discardTargetState
    var guidance by memory.guidance
    var pickupHint by memory.pickupHint
    var draft by editorSession.draft
    var canvasSize by memory.canvasSize
    var manualGestureActive by memory.manualGestureActive
    var viewportAnimating by animationBoundary.animatingState
    var pendingDraftAcknowledgement by editorSession.pendingDraftAcknowledgement
    var pendingNewElementId by editorSession.pendingNewElementId
    var searchOpen by memory.searchOpen
    var searchQuery by memory.searchQuery
    var searchHistoryNavigation by memory.searchHistoryNavigation
    var searchPosition by memory.searchPosition
    val elementSizes = memory.elementSizes
    val chromeBounds = memory.chromeBounds
    var textEditorBounds by memory.textEditorBounds
    var editorToolbarBounds by memory.editorToolbarBounds
    val pendingInputRequests = memory.pendingInputRequests
    var movePreview: Pair<Set<String>, WorldPoint>?
        get() = move.preview
        set(value) { move = move.copy(preview = value) }
    var moveOwner: MoveDragSession?
        get() = move.owner
        set(value) { move = move.copy(owner = value) }
    var handlePreview: BoardSnapshot?
        get() = move.handle
        set(value) { move = move.copy(handle = value) }

    fun traceDismissal(event: String, capturedSession: String? = null) {
        editorSession.dismissalTrace?.let { trace ->
            trace("$event owner=${System.identityHashCode(editorSession)} session=${draft?.sessionId} " +
                "captured=$capturedSession save=${saveState.value.dismissalTracePhase()} " +
                "ack=${pendingDraftAcknowledgement?.let { System.identityHashCode(it) }}")
        }
    }
    fun writeTracedDraft(source: String, value: Draft?) {
        if (editorSession.dismissalTrace == null) {
            draft = value
            return
        }
        val previous = draft?.sessionId
        draft = value
        traceDismissal("write:$source old=$previous new=${value?.sessionId}")
    }
    fun saveBlocked(): Boolean = saveState.value != BoardSaveState.Idle || latestExternalBlock.value()

    fun stopViewportAnimation(record: Boolean = true) {
        animationBoundary.stop(record)
    }
    fun stopFling() { animationBoundary.stopFling() }

    // An expanded palette alone suppresses indicators and import, not viewport history (Issue #107).
    fun neutralNavigationAllowed(allowedMenuTarget: String? = null): Boolean = saveState.value == BoardSaveState.Idle &&
        editorSession.pendingDraftAcknowledgement.value == null &&
        editorSession.draft.value == null && editorSession.regionNameDraft.value == null &&
        editorSession.imageDescriptionDraft.value == null && editorSession.pendingImageAcknowledgement.value == null &&
        !imagePickerOpen &&
        discardTarget == null && (menuTarget == null || menuTarget == allowedMenuTarget) && attachmentEditor == null &&
        tool == SpatialTool.NONE && inkTool == null && moveOwner == null && movePreview == null &&
        handlePreview == null && spatialPreview == null && lassoPoints.isEmpty() &&
        gapPreview == null && inkPreview == null && imeInsets.getBottom(density) == 0

    private fun navigationState() = CanvasNavigationState(
        neutralNavigationAllowed(), tools, searchOpen, manualGestureActive, viewportAnimating,
    )

    fun baseNavigationAllowed(): Boolean = navigationState().baseAllowed
    fun indicatorsAllowed(): Boolean = !latestExternalBlock.value() && baseNavigationAllowed()
    fun fitAllAllowed(): Boolean = animationBoundary.active && navigation.initialized &&
        !latestExternalBlock.value() && neutralNavigationAllowed()
    fun viewHistoryAllowed(): Boolean = !latestExternalBlock.value() &&
        navigationState().historyAllowed(navigation.canBack || navigation.canForward)
    fun importReady(): Boolean = navigationState().importReady(navigation.focus() != null)

    fun chromeContains(point: Offset, latestIndicatorLayouts: State<List<IndicatorLayout>>): Boolean =
        chromeBounds.any { (key, bounds) -> !key.startsWith("indicator:") &&
            (key != "viewportHistory" || viewHistoryAllowed()) &&
            (key != "toolPalette" || toolsExpanded && inkTool == null) &&
            bounds.contains(point) } ||
            indicatorsAllowed() && latestIndicatorLayouts.value.any { it.touchBounds.contains(point) }

    fun hideEditorIme() {
        pendingInputRequests.toList().forEach { it.cancel() }
        val controller = inputView.windowInsetsController
        if (controller != null) controller.hide(android.view.WindowInsets.Type.ime())
        else keyboard?.hide()
    }

    fun cancelBlankTap() {
        stopFling()
        blankTapBoundary.pending = null
        blankTapBoundary.confirmation?.cancel()
        blankTapBoundary.confirmation = null
    }

    fun blankTapIsLive(pending: BlankTap): Boolean = blankTapBoundary.active &&
        pending.generation == gestureGeneration &&
        lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
        editorSession.draft.value == null && editorSession.regionNameDraft.value == pending.regionDraft &&
        editorSession.imageDescriptionDraft.value == null && !imagePickerOpen &&
        editorSession.pendingImageAcknowledgement.value == null &&
        editorSession.pendingDraftAcknowledgement.value == null && !saveBlocked() &&
        tool == SpatialTool.NONE && inkTool == null && toolsExpanded == pending.toolsExpanded && discardTarget == null &&
        menuTarget == null && attachmentEditor == null && moveOwner == null &&
        board.snapshot() == pending.content && selectedId == pending.selectedId &&
        selectedIds == pending.selectedIds && searchOpen == pending.searchOpen

    fun confirmBlankTap(pending: BlankTap) {
        if (blankTapBoundary.pending !== pending) return
        val live = blankTapIsLive(pending)
        cancelBlankTap()
        if (!live) return
        if (selectedIds.isNotEmpty()) {
            selection = CanvasSelection()
            guidance = null
        }
        else if (!searchOpen) writeTracedDraft("confirmedBlank", Draft(null, pending.world.x, pending.world.y))
    }

    fun clearEditorFocus() {
        hideEditorIme()
        focusManager.clearFocus(force = true)
        cancelBlankTap()
    }

    fun closeDraft() {
        traceDismissal("close.enter")
        clearEditorFocus()
        textEditorBounds = null
        editorToolbarBounds = null
        discardTarget = null
        writeTracedDraft("close", null)
        traceDismissal("close.exit")
    }

    fun openRegionName(id: String, name: String) {
        cancelBlankTap()
        regionDraft = RegionNameDraft(id, name)
    }

    fun closeRegionName() {
        clearEditorFocus()
        chromeBounds.remove("regionName")
        regionDraft = null
        discardTarget = null
    }

    fun exitBlocked(): Boolean = saveBlocked() ||
        editorSession.pendingDraftAcknowledgement.value != null ||
        editorSession.pendingImageAcknowledgement.value != null

    fun closeImageDescription() {
        clearEditorFocus()
        imageDraft = null
        discardTarget = null
    }

    fun openImageDescription(id: String): Boolean {
        val image = board.images.firstOrNull { it.id == id } ?: return false
        if (saveBlocked() || draft != null || regionDraft != null || imageDraft != null ||
            attachmentEditor != null || imagePickerOpen || pendingDraftAcknowledgement != null) return false
        cancelBlankTap()
        menuTarget = null
        imageDraft = ImageDescriptionDraft(image.id, image.altText)
        return true
    }

    fun requestEditorExit(target: String, changed: Boolean, close: () -> Unit) {
        if (exitBlocked()) return
        if (changed) {
            clearEditorFocus()
            discardTarget = target
        } else close()
    }

    fun clearInteractionPreviews() {
        pickupHint = null
        movePreview = null
        handlePreview = null
        spatialPreview = null
        gapPreview = null
        lassoPoints = emptyList()
        inkPreview = null
    }

    fun invalidatePointerContinuation() {
        pickupHint = null
        // Back can arrive after DOWN, before a preview exists or recomposition runs.
        move = move.invalidate()
        cancelBlankTap()
    }

    fun moveIsLive(owner: MoveDragSession): Boolean = move.owns(owner) &&
        editorSession.regionNameDraft.value?.sessionId == owner.regionSessionIdAtDown &&
        !exitBlocked() && owner.hasSameContent(board) &&
        editorSession.draft.value == null &&
        editorSession.imageDescriptionDraft.value == null && !imagePickerOpen &&
        discardTarget == null && attachmentEditor == null && menuTarget == null && !searchOpen

    fun cancelMove(owner: MoveDragSession) {
        if (moveOwner === owner) {
            invalidatePointerContinuation()
            movePreview = null
        }
    }

    fun clearToolInteraction(clearGuidance: Boolean) {
        clearInteractionPreviews()
        tools = CanvasTools()
        if (clearGuidance) guidance = null
        chromeBounds.remove("ink")
        if (clearGuidance) chromeBounds.remove("guidance")
    }

    fun finishToolInteraction(clearGuidance: Boolean = true) {
        invalidatePointerContinuation()
        clearToolInteraction(clearGuidance)
    }

    fun dismissDiscardConfirmation() {
        invalidatePointerContinuation()
        discardTarget = null
    }

    fun cancelDraft() {
        traceDismissal("cancel.enter")
        if (saveState.value != BoardSaveState.Idle || pendingDraftAcknowledgement != null) {
            traceDismissal("cancel.rejected")
            return
        }
        traceDismissal("cancel.accepted")
        closeDraft()
    }

    fun animateViewport(target: Viewport, group: Any? = null, record: Boolean = true) {
        cancelBlankTap()
        stopViewportAnimation()
        pendingHistoryFocus = null
        val origin = viewport
        animationBoundary.origin = if (record) navigation.focus() else null
        animationBoundary.group = group
        val generation = animationBoundary.generation
        viewportAnimating = true
        animationBoundary.job = uiScope.launch {
            try {
                animate(0f, 1f, animationSpec = tween(340)) { fraction, _ ->
                    viewport = Viewport(
                        (origin.scale + (target.scale - origin.scale) * fraction).coerceIn(.15f, 3f),
                        origin.panX + (target.panX - origin.panX) * fraction,
                        origin.panY + (target.panY - origin.panY) * fraction,
                    )
                }
                if (generation == animationBoundary.generation) {
                    // Float interpolation can round below the legal minimum on its final frame.
                    // A completed navigation must restore the exact target before history observes it.
                    viewport = target
                    val historyOrigin = animationBoundary.origin
                    animationBoundary.origin = null
                    navigation.record(historyOrigin, animationBoundary.group)
                    animationBoundary.group = null
                }
            } finally {
                if (generation == animationBoundary.generation) viewportAnimating = false
            }
        }
    }

    fun saveSnapshot(closeDraft: Boolean = false) {
        if (closeDraft && pendingDraftAcknowledgement != null) return
        cancelBlankTap()
        val acknowledgement = onRequestSave(board.snapshot())
        if (closeDraft) pendingDraftAcknowledgement = acknowledgement
    }

    fun commitRegionName(expectedSessionId: String) {
        if (exitBlocked()) return
        val current = editorSession.regionNameDraft.value ?: return
        if (current.sessionId != expectedSessionId) return
        if (board.updateShape(current.id, name = current.name)) saveSnapshot()
        closeRegionName()
    }

    fun editHistory(redo: Boolean) {
        if (exitBlocked() || !(if (redo) board.canRedo else board.canUndo)) return
        stopViewportAnimation()
        val before = board.snapshot()
        val beforeGeometry = hits.geometry
        if (!(if (redo) board.redo() else board.undo())) return
        val after = board.snapshot()
        val searchedContentChanged = searchOpen && (before.texts != after.texts ||
            before.shapes != after.shapes || before.images != after.images)
        if (searchedContentChanged) searchHistoryNavigation = after to searchQuery
        selection = CanvasSelection()
        pendingHistoryFocus = HistoryFocusRequest(before, after, beforeGeometry)
        saveSnapshot()
    }

    fun restoreView(forward: Boolean) {
        if (!animationBoundary.active || !viewHistoryAllowed() ||
            !(if (forward) navigation.canForward else navigation.canBack)) return
        stopViewportAnimation()
        pendingHistoryFocus = null
        val target = if (forward) navigation.forward() else navigation.back()
        if (target != null) {
            invalidatePointerContinuation()
            cancelBlankTap()
            animateViewport(target, record = false)
        }
    }

    fun stepBack() {
        stopFling()
        if (imeBottom > 0) {
            invalidatePointerContinuation()
            hideEditorIme()
        } else if (!exitBlocked()) {
            val currentDraft = editorSession.draft.value
            val currentRegion = editorSession.regionNameDraft.value
            val hadPickup = pickupHint != null
            // Preserve preview/selection until the existing priority chooses one stage.
            invalidatePointerContinuation()
            when {
                discardTarget != null -> discardTarget = null
                imageDraft != null -> requestEditorExit("image:${imageDraft!!.sessionId}",
                    imageDraft!!.changed, ::closeImageDescription)
                imagePickerOpen -> imagePickerOpen = false
                currentDraft != null -> requestEditorExit("text:${currentDraft.sessionId}",
                    currentDraft.hasUncommittedChanges(board.elements.firstOrNull { it.id == currentDraft.id }),
                    ::closeDraft)
                currentRegion != null -> requestEditorExit("region:${currentRegion.sessionId}",
                    currentRegion.hasUncommittedChanges, ::closeRegionName)
                menuTarget != null -> { menuTarget = null; chromeBounds.remove("menu") }
                searchOpen -> {
                    searchOpen = false; searchQuery = ""; searchPosition = 0
                    stopViewportAnimation()
                    clearEditorFocus()
                    chromeBounds.remove("search")
                }
                tool != SpatialTool.NONE || inkTool != null || spatialPreview != null ||
                    inkPreview != null || movePreview != null || handlePreview != null ||
                    gapPreview != null || lassoPoints.isNotEmpty() || hadPickup -> clearToolInteraction(true)
                toolsExpanded -> tools = tools.copy(expanded = false)
                selectedIds.isNotEmpty() -> {
                    selection = CanvasSelection(); guidance = null
                }
                else -> onOpenList()
            }
        }
    }

    fun elementPrimaryActionAllowed(): Boolean = !exitBlocked() &&
        editorSession.draft.value == null && editorSession.regionNameDraft.value == null &&
        editorSession.imageDescriptionDraft.value == null && !imagePickerOpen &&
        discardTarget == null && attachmentEditor == null && menuTarget == null &&
        renderedTools.ink == null && renderedTools.spatial == SpatialTool.NONE

    fun removeSelection(id: String): Boolean {
        stopFling()
        if (saveBlocked()) return false
        if (id !in selectedIds) return false
        selection = selection.remove(id)
        guidance = resources.getString(R.string.canvas_selected_count, selectedIds.size.toString())
        return true
    }

    fun activateText(id: String): Boolean {
        if (!elementPrimaryActionAllowed() || !hits.projection.visible(id)) return false
        val element = board.elements.firstOrNull { it.id == id } ?: return false
        stopFling()
        cancelBlankTap()
        val currentIds = hits.selectedIds
        when (textPrimaryAction(id, currentIds)) {
            TextPrimaryAction.EDIT -> {
                selection = CanvasSelection(setOf(id), id)
                writeTracedDraft("existingTap", Draft(id, element.x, element.y,
                    element.text, element.kind, element.color))
            }
            TextPrimaryAction.ADD_TO_SELECTION -> {
                selection = selection.copy(ids = currentIds + id)
                guidance = resources.getString(R.string.canvas_selected_count, selectedIds.size.toString())
            }
            TextPrimaryAction.REMOVE_FROM_SELECTION -> removeSelection(id)
        }
        return true
    }

    fun splitInkGroup(id: String): Boolean {
        val ownerActive = blankTapBoundary.active && animationBoundary.active &&
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        val idle = neutralNavigationAllowed(allowedMenuTarget = id) && !manualGestureActive
        val available = selectedIds.size <= 1 && hits.projection.visible(id) && !saveBlocked()
        val admitted = ownerActive && idle && available
        return if (admitted && board.splitInk(id)) {
            stopFling()
            invalidatePointerContinuation()
            selection = CanvasSelection()
            menuTarget = null
            guidance = null
            saveSnapshot()
            true
        } else false
    }

    fun activateNonText(id: String): Boolean {
        if (!elementPrimaryActionAllowed() || !hits.projection.visible(id)) return false
        val region = board.shapes.firstOrNull { it.id == id && it.kind == ShapeKind.REGION }
        stopFling()
        cancelBlankTap()
        // FAR region navigation retains priority over selection toggling.
        if (region != null && hits.projection.farLikeRegion(id) && canvasSize != IntSize.Zero) {
            animateViewport(hits.viewport.fitRegion(region,
                canvasSize.width.toFloat(), canvasSize.height.toFloat(), density.density))
        } else if (selectedIds.size > 1) {
            if (id in selectedIds) return removeSelection(id)
            selection = selection.add(id)
            guidance = resources.getString(R.string.canvas_selected_count, selectedIds.size.toString())
        } else if (id in selectedIds && region != null) {
            openRegionName(id, region.name)
        } else {
            selection = CanvasSelection(setOf(id))
        }
        return true
    }

    fun tap(point: Offset, eventUptimeMillis: Long?, latestIndicatorLayouts: State<List<IndicatorLayout>>) {
        stopFling()
        if (editorSession.draft.value != null || exitBlocked()) return
        if (chromeContains(point, latestIndicatorLayouts)) return
        val (element, spatial) = hits.hitCanvas(point)
        if (renderedTools.ink != null) return
        if (element == null && spatial == null) {
            if (eventUptimeMillis == null || tool != SpatialTool.NONE) return
            cancelBlankTap()
            val (x, y) = hits.viewport.screenToWorld(point.x, point.y)
            val pending = BlankTap(eventUptimeMillis, point, WorldPoint(x, y), gestureGeneration,
                board.snapshot(), selectedId, selectedIds.toSet(), searchOpen, editorSession.regionNameDraft.value,
                toolsExpanded)
            blankTapBoundary.pending = pending
            blankTapBoundary.confirmation = uiScope.launch {
                delay(doubleTapTimeoutMillis)
                confirmBlankTap(pending)
            }
        } else if (element == null && spatial != null) {
            activateNonText(spatial)
        } else if (element != null) activateText(element.id)
    }

    fun moveElement(id: String, dx: Float, dy: Float): Boolean {
        if (saveBlocked() || !board.moveSelection(selection.moveTargets(id), dx, dy)) return false
        saveSnapshot()
        return true
    }

    fun deleteElement(id: String): Boolean {
        if (saveBlocked() || !board.delete(setOf(id))) return false
        selection = CanvasSelection()
        saveSnapshot()
        return true
    }

    fun applyHandleAction(id: String, kind: HandleKind, displayGeometry: ResolvedRenderedGeometry): Boolean {
        return if (saveBlocked()) false else {
            val changed = when (kind) {
                HandleKind.MOVE -> board.moveSelection(setOf(id), 16f, 0f)
                HandleKind.RESIZE -> board.shapes.firstOrNull { it.id == id }?.let {
                    board.resizeShape(id, it.width + 16f, it.height + 16f)
                } ?: false
                HandleKind.FROM, HandleKind.TO -> board.arrows.firstOrNull { it.id == id }?.let { arrow ->
                    val end = board.snapshot().detachedEnd(arrow, kind == HandleKind.FROM,
                        DetailedRenderFacts.ARROW_ENDPOINT_OFFSET_DP * density.density /
                            viewport.scale, displayGeometry.boundsById)
                    if (end == null) false else if (kind == HandleKind.FROM)
                        board.updateArrow(id, from = end)
                    else board.updateArrow(id, to = end)
                } ?: false
                HandleKind.BEND -> board.arrows.firstOrNull { it.id == id }?.let {
                    board.updateArrow(id, bend = it.bend + 16f)
                } ?: false
            }
            if (changed) saveSnapshot()
            changed
        }
    }

    fun nudgeIds(ids: Set<String>, dx: Float, dy: Float): Boolean {
        stopFling()
        val moved = !saveBlocked() && board.moveSelection(ids, dx, dy)
        if (moved) saveSnapshot()
        return moved
    }

    fun nudge(id: String, dx: Float, dy: Float): Boolean {
        if (board.elements.none { it.id == id }) return false
        return nudgeIds(if (id in selectedIds) selectedIds else setOf(id), dx, dy)
    }

    fun textInputActiveExceptSearch(): Boolean = listOf(editorSession.draft.value,
        editorSession.regionNameDraft.value, editorSession.imageDescriptionDraft.value).any { it != null }
    fun textInputActive(): Boolean = searchOpen || textInputActiveExceptSearch()
    // 進行中のポインター操作が要素や表示領域を持つ間は、キーとホイールで割り込まない。
    fun pointerIdle(): Boolean = !manualGestureActive &&
        listOf(moveOwner, movePreview, handlePreview).all { it == null }

    // タッチのパン・ピンチと同じ受理条件。検索中のパン・ズームは Spec004 FR-014 に従い許可する。
    fun wheelAllowed(position: Offset, latestIndicatorLayouts: State<List<IndicatorLayout>>): Boolean = navigation.initialized && !saveBlocked() &&
        !imagePickerOpen && !textInputActiveExceptSearch() && pointerIdle() && !chromeContains(position, latestIndicatorLayouts)

    fun imageActionAllowed(id: String): Boolean = !latestExternalBlock.value() &&
        baseNavigationAllowed() && !searchOpen && !manualGestureActive && !viewportAnimating && board.images.any { it.id == id }
    fun admitImageAction(id: String): Boolean {
        if (!imageActionAllowed(id)) return false
        cancelBlankTap()
        return true
    }

    fun commitDraft() {
        if (latestExternalBlock.value()) return
        if (pendingDraftAcknowledgement != null) {
            if (saveFailed) onRetrySave()
            return
        }
        if (saving) return
        if (saveFailed) {
            onRetrySave()
            return
        }
        val current = draft ?: return
        val changed = if (current.id == null) {
            val created = board.create(current.text, current.kind, current.color, current.x, current.y)
            pendingNewElementId = created?.id
            created != null
        } else board.edit(current.id, current.text, current.kind, current.color)
        if (changed) saveSnapshot(closeDraft = true)
        else {
            closeDraft()
        }
    }

    fun finalizeDraft() {
        if (saveBlocked() || pendingDraftAcknowledgement != null) return
        val current = draft ?: return
        if (current.id == null && current.text.isEmpty()) cancelDraft()
        else commitDraft()
    }

    fun openSearch() {
        if (saveBlocked() || searchOpen || listOf(draft, inkTool).any { it != null }) return
        finishToolInteraction()
        searchOpen = true; searchQuery = ""; searchPosition = 0
        selection = CanvasSelection()
    }

    // Spec001/004/007: ハードウェアキーボードとホイールは既存の操作経路だけを呼ぶ。

    fun runKeyCommand(command: CanvasKeyCommand) {
        when (command) {
            CanvasKeyCommand.Undo -> editHistory(redo = false)
            CanvasKeyCommand.Redo -> editHistory(redo = true)
            CanvasKeyCommand.OpenSearch -> openSearch()
            CanvasKeyCommand.Back -> stepBack()
            is CanvasKeyCommand.Nudge -> if (pointerIdle()) nudgeIds(selectedIds, command.dx, command.dy)
            CanvasKeyCommand.DeleteSelection -> if (pointerIdle() && !saveBlocked() && board.delete(selectedIds)) {
                saveSnapshot(); selection = CanvasSelection(); menuTarget = null
            }
        }
    }
}

internal fun CanvasInteraction.panFlingContext(windowFocused: Boolean) =
    PanFlingContext(board, editorSession, board.snapshot(), selectedIds, canvasSize, density.density,
        animationBoundary.active && windowFocused &&
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && !exitBlocked() &&
            draft == null && regionDraft == null && imageDraft == null && !imagePickerOpen &&
            discardTarget == null && menuTarget == null && attachmentEditor == null && !searchOpen &&
            tool == SpatialTool.NONE && inkTool == null && !toolsExpanded && moveOwner == null &&
            canvasSize != IntSize.Zero)

internal fun CanvasInteraction.createWithTool(
    item: SpatialTool,
    projection: SemanticProjection,
    renderedGeometry: ResolvedRenderedGeometry,
): Boolean {
    return if (saveBlocked() || canvasSize == IntSize.Zero) false else {
        val (x, y) = viewport.screenToWorld(
            canvasSize.width / 2f, canvasSize.height / 2f)
        val created = when (item) {
            SpatialTool.RECTANGLE, SpatialTool.ELLIPSE, SpatialTool.REGION -> {
                val kind = when (item) {
                    SpatialTool.RECTANGLE -> ShapeKind.RECTANGLE
                    SpatialTool.ELLIPSE -> ShapeKind.ELLIPSE
                    else -> ShapeKind.REGION
                }
                val width = if (kind == ShapeKind.REGION) 200f else if (kind == ShapeKind.RECTANGLE) 120f else 110f
                val height = if (kind == ShapeKind.REGION) 150f else 80f
                val shape = board.addShape(kind, x - width / 2f, y - height / 2f, width, height)
                selection = CanvasSelection(setOf(shape.id))
                if (kind == ShapeKind.REGION) openRegionName(shape.id, "")
                saveSnapshot()
                true
            }
            SpatialTool.ARROW -> {
                val arrow = board.addArrow(ArrowEnd.Free(x - 60f, y), ArrowEnd.Free(x + 60f, y))
                if (arrow != null) {
                    selection = CanvasSelection(setOf(arrow.id))
                    saveSnapshot()
                }
                arrow != null
            }
            SpatialTool.LASSO -> {
                val (left, top) = viewport.screenToWorld(0f, 0f)
                val (right, bottom) = viewport.screenToWorld(
                    canvasSize.width.toFloat(), canvasSize.height.toFloat())
                val enclosed = board.snapshot().visibleLassoSelection(listOf(
                    WorldPoint(left, top), WorldPoint(right, top),
                    WorldPoint(right, bottom), WorldPoint(left, bottom),
                ), projection, renderedGeometry.boundsById,
                    DetailedRenderFacts.ARROW_ENDPOINT_OFFSET_DP * density.density /
                        viewport.scale)
                selection = CanvasSelection(enclosed)
                guidance = resources.getString(R.string.canvas_selected_count, selectedIds.size.toString())
                true
            }
            SpatialTool.NONE -> false
        }
        if (created) finishToolInteraction(clearGuidance = false)
        created
    }
}
