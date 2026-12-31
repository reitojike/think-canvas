package com.thinkcanvas.canvas

internal data class CanvasSelection(val ids: Set<String> = emptySet(), val textId: String? = null) {
    fun remove(id: String) = CanvasSelection(ids - id, textId?.takeUnless { it == id })
    fun add(id: String) = copy(ids = ids + id)
    fun moveTargets(id: String?): Set<String> =
        if (id in ids) ids.toSet() else setOfNotNull(id)
}

internal data class CanvasTools(
    val spatial: SpatialTool = SpatialTool.NONE,
    val ink: InkKind? = null,
    val expanded: Boolean = false,
) {
    fun togglePalette() = copy(expanded = !expanded)
}

internal data class CanvasMove(
    val generation: Int = 0,
    val owner: MoveDragSession? = null,
    val preview: Pair<Set<String>, WorldPoint>? = null,
    val handle: BoardSnapshot? = null,
) {
    fun invalidate() = copy(generation = generation + 1, owner = null)
    fun owns(session: MoveDragSession) = owner === session && generation == session.generation
    fun release(session: MoveDragSession?) = if (owner === session) copy(owner = null) else this
}

internal enum class PointerMode {
    Ink, Lasso, Create, Handle, Move, Tap, PaletteTap, LongPressPending, Pan, Zoom, Gap;

    fun afterSlop(hasTarget: Boolean): PointerMode = when (this) {
        Tap, PaletteTap -> Pan
        LongPressPending -> if (hasTarget) Move else Gap
        else -> this
    }
}

internal fun initialPointerMode(
    drawing: Boolean, tool: SpatialTool, handle: HandleKind?, selectedGrip: Boolean, paletteTap: Boolean,
): PointerMode = when {
    drawing -> PointerMode.Ink
    tool == SpatialTool.LASSO -> PointerMode.Lasso
    tool != SpatialTool.NONE -> PointerMode.Create
    handle != null -> PointerMode.Handle
    selectedGrip -> PointerMode.Move
    paletteTap -> PointerMode.PaletteTap
    else -> PointerMode.Tap
}

// パレット単独では表示履歴を使える。取り込みには検索や視点移動の終了も必要。
internal data class CanvasNavigationState(
    val neutral: Boolean,
    val tools: CanvasTools,
    val searching: Boolean,
    val gesturing: Boolean,
    val animating: Boolean,
) {
    val baseAllowed get() = neutral && !tools.expanded
    fun historyAllowed(hasHistory: Boolean) = neutral && hasHistory
    fun importReady(hasFocus: Boolean) = baseAllowed && !searching && !gesturing && !animating && hasFocus
}

internal enum class PointerHandoff { Stylus, Zoom, Continue }

internal fun pointerHandoff(stylusPresent: Boolean, drawingInput: InkInputType, pressedCount: Int) = when {
    stylusPresent && drawingInput != InkInputType.STYLUS -> PointerHandoff.Stylus
    !stylusPresent && pressedCount >= 2 -> PointerHandoff.Zoom
    else -> PointerHandoff.Continue
}
