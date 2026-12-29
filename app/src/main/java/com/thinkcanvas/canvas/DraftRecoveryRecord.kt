package com.thinkcanvas.canvas

import kotlin.math.abs

/** Text not yet submitted to BoardSession's existing save owner. */
internal data class DraftRecoveryRecord(
    val boardId: Long,
    val draft: Draft,
    val original: TextElement?,
) {
    init {
        require(boardId > 0 && draft.x.isFinite() && draft.y.isFinite())
        require(draft.id == original?.id)
        require(original == null || original.x == draft.x && original.y == draft.y)
        require(draft.hasUncommittedChanges(original))
    }

    fun matches(board: BoardState): Boolean =
        draft.id == null || board.elements.firstOrNull { it.id == draft.id } == original
}

internal fun TextEditorSession.unsubmittedDraft(boardId: Long, board: BoardState): DraftRecoveryRecord? {
    val editing = draft.value ?: return null
    val original = editing.id?.let { id -> board.elements.firstOrNull { it.id == id } }
    val submitted = pendingDraftAcknowledgement.value != null || pendingNewElementId.value != null
    val validPosition = editing.x.isFinite() && editing.y.isFinite() &&
        (original == null || (editing.x to editing.y) == (original.x to original.y))
    val validOriginal = editing.id == original?.id && editing.hasUncommittedChanges(original)
    val validRecord = validPosition && validOriginal && boardId > 0
    return if (!submitted && validRecord)
        DraftRecoveryRecord(boardId, editing, original) else null
}

/** Explicit restoration may reveal an off-screen draft without moving the element or adding history. */
internal fun ViewportHistory.revealRestoredDraft(draft: Draft) {
    val center = focus() ?: return
    val size = worldSize() ?: return
    val dx = draft.x - center.centerX
    val dy = draft.y - center.centerY
    if (abs(dx) > size.first / 2f || abs(dy) > size.second / 2f) {
        val view = viewportState.value
        val target = view.pan(-dx * view.scale, -dy * view.scale)
        if (target.panX.isFinite() && target.panY.isFinite()) viewportState.value = target
    }
}
