package com.thinkcanvas.canvas

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.IntSize
import com.thinkcanvas.R
import kotlinx.coroutines.withTimeoutOrNull

internal fun CanvasInteraction.pointerModifier(
    modifier: Modifier,
    pointerGeneration: Int,
    latestIndicatorLayouts: State<List<IndicatorLayout>>,
    latestFinalizeDraft: State<() -> Unit>,
    latestCommitRegionName: State<(String) -> Unit>,
    latestBodyDp: State<Float>,
    touchSlop: Float,
    longPressMillis: Long,
    doubleTapMinTimeMillis: Long,
    doubleTapSlop: Float,
    haptic: HapticFeedback,
    panFling: PanFlingController,
): Modifier = modifier.pointerInput(board, editorSession, pointerGeneration) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        stopFling()
        val admittedGeneration = gestureGeneration
        if (admittedGeneration != pointerGeneration) {
            down.consume()
            return@awaitEachGesture
        }
        val activeDraft = editorSession.draft.value
        val activeRegion = editorSession.regionNameDraft.value
        if (activeDraft == null && activeRegion == null) return@awaitEachGesture
        if (activeDraft != null) {
            val fieldBounds = textEditorBounds ?: return@awaitEachGesture
            val toolbarBounds = editorToolbarBounds ?: return@awaitEachGesture
            if (fieldBounds.contains(down.position) || toolbarBounds.contains(down.position))
                return@awaitEachGesture
            // Keep the established text-editor finalize-only ownership unchanged.
            down.consume()
            var isTap = true
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (gestureGeneration != admittedGeneration) {
                    event.changes.forEach { it.consume() }
                    break
                }
                val active = event.changes.firstOrNull { it.id == down.id }
                if (event.changes.size != 1 || active == null ||
                    (active.position - down.position).getDistance() > touchSlop ||
                    active.uptimeMillis - down.uptimeMillis >= longPressMillis ||
                    active.position.x !in 0f..size.width.toFloat() ||
                    active.position.y !in 0f..size.height.toFloat()) isTap = false
                event.changes.forEach { it.consume() }
                if (event.changes.none { it.pressed }) {
                    // Compose cancellation can synthesize a release without a native event.
                    // Android also marks canceled pointer-up events with FLAG_CANCELED.
                    val nativeEvent = event.motionEvent
                    val cancelled = nativeEvent == null ||
                        nativeEvent.actionMasked == MotionEvent.ACTION_CANCEL ||
                        nativeEvent.flags and MotionEvent.FLAG_CANCELED != 0
                    if (isTap && !cancelled && event.type == PointerEventType.Release &&
                        active?.previousPressed == true &&
                        editorSession.draft.value?.sessionId == activeDraft.sessionId)
                        latestFinalizeDraft.value()
                    break
                }
            }
        } else {
            val region = checkNotNull(activeRegion)
            // A region outside dismissal is a finger tap. Stylus remains owned by ink.
            if (down.type != PointerType.Touch) return@awaitEachGesture
            val regionBounds = chromeBounds["regionName"] ?: return@awaitEachGesture
            if (regionBounds.contains(down.position)) return@awaitEachGesture
            down.consume()
            var isTap = true
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (gestureGeneration != admittedGeneration) {
                    event.changes.forEach { it.consume() }
                    break
                }
                val active = event.changes.firstOrNull { it.id == down.id }
                if (event.changes.size != 1 || active == null ||
                    (active.position - down.position).getDistance() > touchSlop ||
                    active.uptimeMillis - down.uptimeMillis >= longPressMillis ||
                    active.position.x !in 0f..size.width.toFloat() ||
                    active.position.y !in 0f..size.height.toFloat()) isTap = false
                // Region-name editing owns the whole outside finger sequence.
                event.changes.forEach { it.consume() }
                if (event.changes.none { it.pressed }) {
                    val nativeEvent = event.motionEvent
                    val normalUp = nativeEvent?.actionMasked == MotionEvent.ACTION_UP &&
                        nativeEvent.flags and MotionEvent.FLAG_CANCELED == 0
                    if (isTap && normalUp && event.type == PointerEventType.Release &&
                        active?.previousPressed == true &&
                        editorSession.regionNameDraft.value?.sessionId == region.sessionId)
                        latestCommitRegionName.value(region.sessionId)
                    break
                }
            }
        }
    }
}.pointerInput(board, editorSession, pointerGeneration) {
    awaitEachGesture {
        var gestureMove: MoveDragSession? = null
        try {
            val down = awaitFirstDown(requireUnconsumed = false)
            val regionSessionAtDown = editorSession.regionNameDraft.value?.sessionId
            manualGestureActive = true
            if (latestExternalBlock.value()) return@awaitEachGesture
            if (imageDraft != null || imagePickerOpen) return@awaitEachGesture
            val admittedGeneration = gestureGeneration
            if (admittedGeneration != pointerGeneration) {
                down.consume()
                return@awaitEachGesture
            }
            if (editorSession.draft.value != null) return@awaitEachGesture
            if (regionSessionAtDown != null && down.type == PointerType.Touch) {
                cancelBlankTap()
                return@awaitEachGesture
            }
            val requestedInk = down.type == PointerType.Stylus || renderedTools.ink != null
            if (chromeContains(down.position, latestIndicatorLayouts)) { cancelBlankTap(); return@awaitEachGesture }
            // Only a neutral, single-touch short release belongs to palette dismissal.
            // Editor/modal owners and every chrome control keep their existing admission.
            val paletteTap = toolsExpanded && down.type == PointerType.Touch && !requestedInk &&
                renderedTools.spatial == SpatialTool.NONE && !exitBlocked() &&
                editorSession.regionNameDraft.value == null && discardTarget == null &&
                menuTarget == null && attachmentEditor == null
            if (paletteTap) {
                cancelBlankTap()
                down.consume()
            }
            stopViewportAnimation()
            pendingHistoryFocus = null
            val previousBlankTap = blankTapBoundary.pending
            if (regionSessionAtDown != null) {
                // The region editor owns the in-flight outside gesture; discard a stale blank-tap
                // candidate so it cannot turn this pointer-down into a delayed create or zoom.
                cancelBlankTap()
            } else if (previousBlankTap != null) {
                if (!blankTapIsLive(previousBlankTap) || requestedInk) cancelBlankTap()
                else if (previousBlankTap.matchesSecondDown(down.uptimeMillis, down.position,
                    doubleTapMinTimeMillis, doubleTapTimeoutMillis, doubleTapSlop) &&
                    hits.hitCanvas(down.position).let { it.first == null && it.second == null } &&
                    canvasSize != IntSize.Zero) {
                    cancelBlankTap()
                    animateViewport(hits.viewport.doubleTapZoom(down.position.x, down.position.y,
                        latestBodyDp.value, canvasSize.width.toFloat(), canvasSize.height.toFloat()))
                    down.consume()
                    return@awaitEachGesture
                } else {
                    // Two independent taps: preserve the first action before admitting the next.
                    confirmBlankTap(previousBlankTap)
                }
            }
            // #71 owns only an editor that has actually started. Never create then cancel for zoom.
            if (editorSession.draft.value != null || saveFailed || (saving && !requestedInk))
                return@awaitEachGesture
            val (target, topId) = hits.hitCanvas(down.position)
            val targetId = target?.id ?: topId
            // 静止中の長押しタイマーと ink の経過時間には実時間を使う。
            val gestureStartUptime = SystemClock.uptimeMillis()
            val start = down.position
            var end = start
            var dragAdmitted = false
            val activeTool = renderedTools.spatial
            var drawingKind = if (down.type == PointerType.Stylus) InkKind.PEN else renderedTools.ink
            var drawingInput = if (down.type == PointerType.Stylus) InkInputType.STYLUS else InkInputType.TOUCH
            var drawingStart = gestureStartUptime
            var drawingPointer = down.id
            var drawingPoints = if (drawingKind != null)
                hits.viewport.screenToWorld(down.position.x, down.position.y).let { (x, y) ->
                    listOf(InkPoint(x, y, 0L))
                } else emptyList()
            val selectedGrip = target != null && target.id in hits.selectedIds &&
                run {
                    val (_, y) = hits.viewport.worldToScreen(target.x, target.y)
                    val height = (elementSizes[target.id]?.height ?: 48) * hits.viewport.scale
                    down.position.y > y + height
                }
            val (activeId, handle) = hits.handleAt(start, targetId)
            val gestureSnapshot = hits.snapshot
            val moveIds = CanvasSelection(hits.selectedIds).moveTargets(activeId)
            var mode = initialPointerMode(drawingKind != null, activeTool, handle, selectedGrip, paletteTap)
            var manualViewportOrigin: ViewportFocus? = null
            val panVelocity = VelocityTracker().also { it.addPointerInputChange(down) }
            val startWorld = viewport.screenToWorld(start.x, start.y).let { WorldPoint(it.first, it.second) }
            fun previewMove(pointer: Offset) {
                if (moveIds.isEmpty()) return
                if (!dragAdmitted) {
                    movePreview = moveIds to worldDragDelta(viewport, startWorld, pointer)
                    return
                }
                val owner = gestureMove ?: MoveDragSession(moveIds, startWorld, admittedGeneration,
                    regionSessionAtDown, gestureSnapshot, pointer).also { gestureMove = it; moveOwner = it }
                if (moveIsLive(owner)) {
                    owner.pointer = pointer
                    movePreview = owner.ids to worldDragDelta(viewport, owner.anchor, pointer)
                } else cancelMove(owner)
            }
            if (mode == PointerMode.Ink) inkPreview = InkPreview(drawingKind!!, drawingInput, drawingPoints)
            if (mode == PointerMode.Lasso) lassoPoints = listOf(startWorld)
            while (true) {
                val remaining = longPressMillis - (SystemClock.uptimeMillis() - gestureStartUptime)
                // Palette owns only short release; ordinary tap candidates retain pickup/handoff.
                val pendingTap = mode == PointerMode.Tap || mode == PointerMode.PaletteTap
                val event = if (pendingTap && remaining > 0) {
                    withTimeoutOrNull(remaining) { awaitPointerEvent() }
                } else if (pendingTap && remaining <= 0) null
                else awaitPointerEvent()
                if (gestureGeneration != admittedGeneration) {
                    event?.changes?.forEach { it.consume() }
                    break
                }
                if (editorSession.regionNameDraft.value?.sessionId != regionSessionAtDown) {
                    event?.changes?.forEach { it.consume() }
                    break
                }
                if (gestureMove?.let { !moveIsLive(it) } == true) {
                    gestureMove?.let(::cancelMove)
                    event?.changes?.forEach { it.consume() }
                    break
                }
                // イベントが届いた場合は、押下からのイベント時刻の差で長押しを判定する。
                val longPressChange = if (pendingTap && event != null) {
                    if (event.type == PointerEventType.Release) {
                        val native = event.motionEvent
                        if (native?.actionMasked == MotionEvent.ACTION_UP &&
                            native.flags and MotionEvent.FLAG_CANCELED == 0) {
                            event.changes.firstOrNull { change ->
                                change.id == down.id && change.previousPressed && !change.pressed
                            }
                        } else null
                    } else {
                        event.changes.singleOrNull()?.takeIf { change ->
                            change.id == down.id && change.pressed && change.type != PointerType.Stylus
                        }
                    }
                } else null
                if (pendingTap && (event == null || longPressChange?.let {
                        it.uptimeMillis - down.uptimeMillis >= longPressMillis
                    } == true)) {
                    mode = PointerMode.LongPressPending
                    // 長押し成立は視覚表示と振動で知らせる。drag の admission は touchSlop だけが決める。
                    pickupHint = when {
                        activeId == null -> resources.getString(R.string.canvas_pickup_gap)
                        activeId !in hits.selectedIds && hits.selectedIds.isNotEmpty() ->
                            resources.getString(R.string.canvas_pickup_add_to_selection)
                        activeId in hits.selectedIds && hits.selectedIds.size > 1 ->
                            resources.getString(R.string.canvas_pickup_group)
                        else -> resources.getString(R.string.canvas_pickup_menu)
                    }
                    if (activeId != null) movePreview = (if (activeId in hits.selectedIds)
                        hits.selectedIds else setOf(activeId)) to WorldPoint(0f, 0f)
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
                if (event == null) continue
                val pressed = event.changes.filter { it.pressed }
                val activeReleased = mode == PointerMode.Ink && event.changes.any { it.id == drawingPointer && !it.pressed }
                if (pressed.isEmpty() || activeReleased) {
                    if (event.type != PointerEventType.Release) break
                    val feedbackRelease = event.motionEvent?.let {
                        it.actionMasked == MotionEvent.ACTION_UP &&
                            it.flags and MotionEvent.FLAG_CANCELED == 0
                    } == true
                    if (mode == PointerMode.Pan || mode == PointerMode.Zoom) {
                        val native = event.motionEvent
                        if (native?.actionMasked == MotionEvent.ACTION_UP &&
                            native.flags and MotionEvent.FLAG_CANCELED == 0) {
                            val continued = if (mode == PointerMode.Pan && down.type == PointerType.Touch) {
                                event.changes.firstOrNull { it.id == down.id }?.let {
                                    panVelocity.addPointerInputChange(it)
                                }
                                val velocity = panVelocity.calculateVelocity()
                                panFling.start(Offset(velocity.x, velocity.y), manualViewportOrigin)
                            } else false
                            if (!continued) navigation.record(manualViewportOrigin)
                        }
                    }
                    if (mode == PointerMode.Move || mode == PointerMode.LongPressPending ||
                        mode == PointerMode.Handle && handle == HandleKind.MOVE) {
                        val native = event.motionEvent
                        if (exitBlocked() || native == null || native.actionMasked == MotionEvent.ACTION_CANCEL ||
                            native.flags and MotionEvent.FLAG_CANCELED != 0) break
                    }
                    if (mode == PointerMode.Ink || mode == PointerMode.Create || mode == PointerMode.Lasso || mode == PointerMode.Gap ||
                        mode == PointerMode.Handle && handle != HandleKind.MOVE) {
                        // Only the owned pointer's normal native release commits. CANCEL, FLAG_CANCELED and
                        // Compose's release without a native event discard the preview (Spec002).
                        val native = event.motionEvent
                        val normalRelease = native != null && native.flags and MotionEvent.FLAG_CANCELED == 0 &&
                            (native.actionMasked == MotionEvent.ACTION_UP ||
                                mode == PointerMode.Ink && native.actionMasked == MotionEvent.ACTION_POINTER_UP) &&
                            event.changes.any { it.id == drawingPointer && it.previousPressed && !it.pressed }
                        if (!normalRelease) {
                            // The gap direction banner belongs to the discarded preview.
                            if (mode == PointerMode.Gap) guidance = null
                            break
                        }
                    }
                    end = event.changes.firstOrNull { it.id == drawingPointer }?.position
                        ?: event.changes.firstOrNull()?.position ?: end
                    when (mode) {
                        PointerMode.PaletteTap -> {
                            val native = event.motionEvent
                            val release = event.changes.firstOrNull {
                                it.id == down.id && it.previousPressed && !it.pressed
                            }
                            event.changes.forEach { it.consume() }
                            if (native?.actionMasked == MotionEvent.ACTION_UP &&
                                native.flags and MotionEvent.FLAG_CANCELED == 0 && release != null &&
                                release.uptimeMillis - down.uptimeMillis < longPressMillis &&
                                (release.position - start).getDistance() <= touchSlop &&
                                release.position.x in 0f..size.width.toFloat() &&
                                release.position.y in 0f..size.height.toFloat() &&
                                !chromeContains(release.position, latestIndicatorLayouts) && toolsExpanded && !exitBlocked() &&
                                editorSession.draft.value == null && editorSession.regionNameDraft.value == null &&
                                editorSession.imageDescriptionDraft.value == null && !imagePickerOpen &&
                                discardTarget == null && menuTarget == null && attachmentEditor == null &&
                                !latestExternalBlock.value()) {
                                cancelBlankTap()
                                tools = tools.copy(expanded = false)
                                chromeBounds.remove("toolPalette")
                            }
                        }
                        PointerMode.Ink -> if (drawingKind != null && drawingPoints.isNotEmpty()) {
                            val endTime = SystemClock.uptimeMillis()
                            val (x, y) = hits.viewport.screenToWorld(end.x, end.y)
                            val last = drawingPoints.last()
                            if (last.x != x || last.y != y) drawingPoints = drawingPoints +
                                InkPoint(x, y, (endTime - drawingStart).coerceAtLeast(last.elapsedMillis))
                            val stroke = InkStroke(startedAt = drawingStart, endedAt = endTime,
                                inputType = drawingInput, points = drawingPoints)
                            board.addInkStroke(drawingKind, stroke)
                            saveSnapshot()
                        }
                        PointerMode.Tap -> {
                            val native = event.motionEvent
                            if (native == null || native.actionMasked == MotionEvent.ACTION_CANCEL ||
                                native.flags and MotionEvent.FLAG_CANCELED != 0) break
                            val release = checkNotNull(event.changes.firstOrNull {
                                it.id == down.id && it.previousPressed && !it.pressed
                            }) { "Tap release for active pointer is missing" }
                            tap(start, release.uptimeMillis, latestIndicatorLayouts)
                        }
                        PointerMode.Create -> {
                            guidance = null
                            val worldEnd = hits.viewport.screenToWorld(end.x, end.y)
                                .let { WorldPoint(it.first, it.second) }
                            val distance = (end - start).getDistance()
                            val created = when (activeTool) {
                                SpatialTool.RECTANGLE, SpatialTool.ELLIPSE, SpatialTool.REGION -> {
                                    val kind = when (activeTool) {
                                        SpatialTool.RECTANGLE -> ShapeKind.RECTANGLE
                                        SpatialTool.ELLIPSE -> ShapeKind.ELLIPSE
                                        else -> ShapeKind.REGION
                                    }
                                    val width = if (distance < touchSlop) when (kind) {
                                        ShapeKind.RECTANGLE -> 120f
                                        ShapeKind.ELLIPSE -> 110f
                                        ShapeKind.REGION -> 200f
                                    } else kotlin.math.abs(worldEnd.x - startWorld.x)
                                    val height = if (distance < touchSlop) when (kind) {
                                        ShapeKind.RECTANGLE -> 80f
                                        ShapeKind.ELLIPSE -> 80f
                                        ShapeKind.REGION -> 150f
                                    } else kotlin.math.abs(worldEnd.y - startWorld.y)
                                    val shape = board.addShape(kind,
                                        if (distance < touchSlop) startWorld.x else minOf(startWorld.x, worldEnd.x),
                                        if (distance < touchSlop) startWorld.y else minOf(startWorld.y, worldEnd.y),
                                        width, height)
                                    selection = CanvasSelection(setOf(shape.id))
                                    if (kind == ShapeKind.REGION) openRegionName(shape.id, "")
                                    true
                                }
                                SpatialTool.ARROW -> if (distance >= touchSlop) {
                                    val arrow = board.addArrow(hits.endAt(start), hits.endAt(end))
                                    if (arrow != null) {
                                        selection = CanvasSelection(setOf(arrow.id))
                                        guidance = if (arrow.from is ArrowEnd.Attached || arrow.to is ArrowEnd.Attached)
                                            resources.getString(R.string.canvas_arrow_connected) else resources.getString(R.string.canvas_arrow_created)
                                    }
                                    arrow != null
                                } else false
                                else -> false
                            }
                            if (created) {
                                if (feedbackRelease) haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                                saveSnapshot()
                            }
                            finishToolInteraction(clearGuidance = false)
                        }
                        PointerMode.Lasso -> {
                            val (x, y) = hits.viewport.screenToWorld(end.x, end.y)
                            val enclosed = hits.snapshot.visibleLassoSelection(
                                lassoPoints + WorldPoint(x, y), hits.projection,
                                hits.geometry.boundsById,
                                DetailedRenderFacts.ARROW_ENDPOINT_OFFSET_DP * this@pointerModifier.density.density /
                                    hits.viewport.scale)
                            selection = CanvasSelection(enclosed, enclosed.singleOrNull()?.takeIf { id -> board.elements.any { it.id == id } })
                            guidance = resources.getString(R.string.canvas_selected_count, selectedIds.size.toString())
                            finishToolInteraction(clearGuidance = false)
                        }
                        PointerMode.Move, PointerMode.LongPressPending -> if (activeId != null) {
                            if (dragAdmitted) {
                                val owner = gestureMove ?: break
                                if (!moveIsLive(owner)) break
                                val delta = worldDragDelta(viewport, owner.anchor, end)
                                moveOwner = null
                                val beforeSnapshot = board.snapshot()
                                if (board.moveSelection(owner.ids, delta.x, delta.y)) {
                                    val afterSnapshot = board.snapshot()
                                    val changedIds = (beforeSnapshot.texts.zip(afterSnapshot.texts)
                                        .filter { (old, new) -> old != new }.map { it.first.id } +
                                        beforeSnapshot.shapes.zip(afterSnapshot.shapes)
                                            .filter { (old, new) -> old != new }.map { it.first.id } +
                                        beforeSnapshot.arrows.zip(afterSnapshot.arrows)
                                            .filter { (old, new) -> old != new }.map { it.first.id } +
                                        beforeSnapshot.images.zip(afterSnapshot.images)
                                            .filter { (old, new) -> old != new }.map { it.first.id } +
                                        beforeSnapshot.ink.zip(afterSnapshot.ink)
                                            .filter { (old, new) -> old != new }.map { it.first.id })
                                    val transition = changedIds.firstNotNullOfOrNull { id ->
                                        val beforeRegion = beforeSnapshot.centerOf(id)
                                            ?.let { beforeSnapshot.smallestRegionAt(it)?.id }
                                        val afterRegion = afterSnapshot.centerOf(id)
                                            ?.let { afterSnapshot.smallestRegionAt(it)?.id }
                                        if (beforeRegion != afterRegion) beforeRegion to afterRegion else null
                                    }
                                    if (transition != null) {
                                        val (beforeRegion, afterRegion) = transition
                                        val id = afterRegion ?: beforeRegion
                                        val label = board.shapes.firstOrNull { it.id == id }?.name
                                            ?.takeIf { it.isNotBlank() } ?: resources.getString(R.string.canvas_target_region)
                                        guidance = if (afterRegion == null) resources.getString(R.string.canvas_region_left, label) else resources.getString(R.string.canvas_region_entered, label)
                                    }
                                    saveSnapshot()
                                }
                            } else if (activeId !in hits.selectedIds && hits.selectedIds.isNotEmpty()) {
                                selection = selection.copy(ids = hits.selectedIds + activeId)
                                guidance = resources.getString(R.string.canvas_selected_count, selectedIds.size.toString())
                            } else menuTarget = activeId
                        } else guidance = null
                        PointerMode.Handle -> if (activeId != null && handle != null) {
                            val changed = when (handle) {
                                HandleKind.MOVE -> {
                                    val owner = gestureMove
                                    if (owner != null && !moveIsLive(owner)) break
                                    val delta = worldDragDelta(viewport, startWorld, end)
                                    moveOwner = null
                                    board.moveSelection(owner?.ids ?: moveIds, delta.x, delta.y)
                                }
                                else -> board.apply(hits.previewHandle(gestureSnapshot, activeId, handle, end))
                            }
                            if (changed) {
                                if (handle == HandleKind.FROM || handle == HandleKind.TO) {
                                    guidance = resources.getString(R.string.canvas_arrow_endpoint_changed)
                                    if (feedbackRelease) haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                                }
                                saveSnapshot()
                            }
                        }
                        PointerMode.Gap -> {
                            val dx = (end.x - start.x) / hits.viewport.scale
                            val dy = (end.y - start.y) / hits.viewport.scale
                            val horizontal = kotlin.math.abs(dx) >= kotlin.math.abs(dy)
                            if (board.insertGap(startWorld, horizontal, if (horizontal) dx else dy)) {
                                guidance = resources.getString(R.string.canvas_gap_created)
                                saveSnapshot()
                            }
                        }
                        else -> Unit
                    }
                    movePreview = null
                    handlePreview = null
                    spatialPreview = null
                    gapPreview = null
                    lassoPoints = emptyList()
                    inkPreview = null
                    break
                }
                val activeStylus = pressed.firstOrNull { it.type == PointerType.Stylus }
                val handoff = pointerHandoff(activeStylus != null, drawingInput, pressed.size)
                if (handoff == PointerHandoff.Stylus) {
                    checkNotNull(activeStylus)
                    pickupHint = null
                    move = move.release(gestureMove)
                    gestureMove = null
                    movePreview = null
                    handlePreview = null
                    mode = PointerMode.Ink
                    drawingKind = InkKind.PEN
                    drawingInput = InkInputType.STYLUS
                    drawingPointer = activeStylus.id
                    drawingStart = SystemClock.uptimeMillis()
                    drawingPoints = listOf(viewport.screenToWorld(
                        activeStylus.position.x, activeStylus.position.y).let { (x, y) -> InkPoint(x, y, 0L) })
                    inkPreview = InkPreview(InkKind.PEN, InkInputType.STYLUS, drawingPoints)
                } else if (handoff == PointerHandoff.Zoom) {
                    pickupHint = null
                    panVelocity.resetTracking()
                    move = move.release(gestureMove)
                    gestureMove = null
                    mode = PointerMode.Zoom
                    inkPreview = null
                    movePreview = null
                    handlePreview = null
                    spatialPreview = null
                    gapPreview = null
                    lassoPoints = emptyList()
                    val tracked = pressed.filter { it.previousPressed }
                    if (tracked.size >= 2) {
                        val first = tracked[0]
                        val second = tracked[1]
                        val previousCenter = (first.previousPosition + second.previousPosition) / 2f
                        val center = (first.position + second.position) / 2f
                        val before = (first.previousPosition - second.previousPosition).getDistance()
                        val after = (first.position - second.position).getDistance()
                        if (before > 0f) {
                            if (manualViewportOrigin == null) manualViewportOrigin = navigation.focus()
                            viewport = viewport.zoomAt(
                                previousCenter.x, previousCenter.y, after / before,
                                center.x - previousCenter.x, center.y - previousCenter.y,
                            )
                        }
                    }
                } else {
                    val change = if (mode == PointerMode.Ink) pressed.firstOrNull { it.id == drawingPointer }
                        ?: pressed.first() else pressed.first()
                    end = change.position
                    val delta = change.position - change.previousPosition
                    if (mode == PointerMode.Tap || mode == PointerMode.PaletteTap || mode == PointerMode.Pan)
                        panVelocity.addPointerInputChange(change)
                    if ((change.position - start).getDistance() > touchSlop) {
                        if (mode == PointerMode.LongPressPending) {
                            pickupHint = null
                            if (activeId == null) gapPreview = startWorld to startWorld
                        }
                        if (mode == PointerMode.Move || mode == PointerMode.LongPressPending ||
                            mode == PointerMode.Handle && handle == HandleKind.MOVE) dragAdmitted = true
                        mode = mode.afterSlop(activeId != null)
                    }
                    when (mode) {
                        PointerMode.Ink -> {
                            val (x, y) = hits.viewport.screenToWorld(end.x, end.y)
                            val elapsed = (SystemClock.uptimeMillis() - drawingStart).coerceAtLeast(0L)
                            val last = drawingPoints.lastOrNull()
                            if (last == null || (last.x != x || last.y != y) && elapsed >= last.elapsedMillis) {
                                drawingPoints = drawingPoints + InkPoint(x, y, elapsed)
                                inkPreview = InkPreview(
                                    if (drawingInput == InkInputType.STYLUS) InkKind.PEN else drawingKind!!,
                                    drawingInput, drawingPoints)
                            }
                        }
                        PointerMode.Pan -> {
                            if (manualViewportOrigin == null) manualViewportOrigin = navigation.focus()
                            viewport = hits.viewport.pan(delta.x, delta.y)
                        }
                        PointerMode.Move -> if (activeId != null) {
                            previewMove(change.position)
                        }
                        PointerMode.Handle -> if (activeId != null && handle != null) {
                            if (handle == HandleKind.MOVE) {
                                previewMove(end)
                            } else handlePreview = hits.previewHandle(gestureSnapshot, activeId, handle, end)
                        }
                        PointerMode.Create -> {
                            val (x, y) = hits.viewport.screenToWorld(end.x, end.y)
                            spatialPreview = SpatialPreview(startWorld, WorldPoint(x, y), activeTool)
                        }
                        PointerMode.Lasso -> {
                            val (x, y) = hits.viewport.screenToWorld(end.x, end.y)
                            lassoPoints = lassoPoints + WorldPoint(x, y)
                        }
                        PointerMode.Gap -> {
                            val (x, y) = hits.viewport.screenToWorld(end.x, end.y)
                            gapPreview = startWorld to WorldPoint(x, y)
                            guidance = if (kotlin.math.abs(x - startWorld.x) >= kotlin.math.abs(y - startWorld.y))
                                resources.getString(R.string.canvas_gap_horizontal) else resources.getString(R.string.canvas_gap_vertical)
                        }
                        else -> Unit
                    }
                }
                if (mode != PointerMode.Tap) event.changes.forEach { it.consume() }
            }
        } finally {
            manualGestureActive = false
            move = move.release(gestureMove)
            clearInteractionPreviews()
        }
    }
}
