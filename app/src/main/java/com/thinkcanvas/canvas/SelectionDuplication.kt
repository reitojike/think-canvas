package com.thinkcanvas.canvas

import com.thinkcanvas.board.duplicated

private const val COPY_OFFSET = 24f

fun BoardState.duplicateSelection(
    ids: Set<String>,
    renderedBounds: Map<String, WorldBounds> = emptyMap(),
): Boolean {
    val source = snapshot()
    val targets = source.withRegionContents(ids)
    val regions = shapes.filter { it.id in targets && it.kind == ShapeKind.REGION }
    fun inside(end: ArrowEnd) = when (end) {
        is ArrowEnd.Attached -> end.targetId in targets
        is ArrowEnd.Free -> regions.any { it.bounds().contains(WorldPoint(end.x, end.y)) }
    }
    val links = arrows.mapNotNull { arrow ->
        when {
            regions.isNotEmpty() -> arrow.takeIf { inside(it.from) && inside(it.to) }
            arrow.id !in ids -> null
            else -> source.copyableArrow(arrow, targets, renderedBounds)
        }
    }
    val selection = BoardSnapshot(
        texts = elements.filter { it.id in targets },
        shapes = shapes.filter { it.id in targets },
        arrows = links,
        ink = ink.filter { it.id in targets },
        images = images.filter { it.id in targets },
    )
    val copies = selection.translatedSelection(targets + links.map { it.id }, COPY_OFFSET, COPY_OFFSET).duplicated()
    return apply(BoardSnapshot(elements + copies.texts, shapes + copies.shapes, arrows + copies.arrows,
        ink + copies.ink, images + copies.images))
}

// 単独で選んだ矢印は、複製しない接続先から端を離して位置を保つ。
private fun BoardSnapshot.copyableArrow(
    arrow: ArrowElement,
    targets: Set<String>,
    renderedBounds: Map<String, WorldBounds>,
): ArrowElement? {
    fun end(value: ArrowEnd, from: Boolean) =
        if (value is ArrowEnd.Attached && value.targetId !in targets)
            detachedEnd(arrow, from, renderedBounds = renderedBounds)
        else value
    val from = end(arrow.from, true)
    val to = end(arrow.to, false)
    return if (from != null && to != null) arrow.copy(from = from, to = to) else null
}
