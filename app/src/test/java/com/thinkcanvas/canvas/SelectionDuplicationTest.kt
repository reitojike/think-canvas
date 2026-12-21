package com.thinkcanvas.canvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionDuplicationTest {
    private val first = TextElement(text = "起点", x = 10f, y = 20f)
    private val second = TextElement(text = "終点", x = 120f, y = 40f)

    @Test fun singleCopyKeepsOriginalAndCanOverlapExistingText() {
        val other = second.copy(x = 34f, y = 44f)
        val board = BoardState(listOf(first, other))
        board.duplicateSelection(setOf(first.id))
        val copy = board.elements.last()
        assertNotEquals(first.id, copy.id)
        assertEquals(listOf(first, other, first.copy(id = copy.id, x = 34f, y = 44f)), board.elements)
    }

    @Test fun multipleCopiesKeepSpacingAndUndoTogether() {
        val board = BoardState(listOf(first, second))
        board.duplicateSelection(setOf(first.id, second.id))
        assertEquals(listOf(10f, 120f, 34f, 144f), board.elements.map { it.x })
        assertEquals(4, board.elements.map { it.id }.distinct().size)
        assertTrue(board.undo())
        assertEquals(listOf(first, second), board.elements)
    }

    @Test fun nestedRegionCopiesInternalConnectionsOnceAndLeavesExternalArrowAlone() {
        val outer = ShapeElement(kind = ShapeKind.REGION, x = 0f, y = 0f, width = 100f, height = 100f)
        val inner = outer.copy(id = "inner", x = 40f)
        val outside = TextElement(text = "外", x = 300f, y = 10f)
        val link = ArrowElement(from = ArrowEnd.Attached(first.id, 1f, .5f),
            to = ArrowEnd.Attached(second.id, 0f, .5f))
        val crossing = link.copy(id = "cross", to = ArrowEnd.Attached(outside.id, 0f, .5f))
        val board = BoardState(listOf(first, second, outside), listOf(outer, inner), listOf(link, crossing))
        val before = board.snapshot()
        board.duplicateSelection(setOf(outer.id, first.id))
        val after = board.snapshot()
        assertEquals(4, after.shapes.map { it.id }.distinct().size)
        assertEquals(listOf("起点", "終点", "外", "起点", "終点"), after.texts.map { it.text })
        val copy = after.arrows.drop(2).single()
        assertNotEquals(link.id, copy.id)
        assertEquals(ArrowEnd.Attached(after.texts[3].id, 1f, .5f), copy.from)
        assertEquals(ArrowEnd.Attached(after.texts[4].id, 0f, .5f), copy.to)
        assertTrue(board.undo())
        assertEquals(before, board.snapshot())
        assertTrue(board.redo())
        assertEquals(after, board.snapshot())
    }

    @Test fun regionCopiesOnlyFreeArrowsWithBothEndsInside() {
        val region = ShapeElement(kind = ShapeKind.REGION, x = 0f, y = 0f, width = 100f, height = 100f)
        val link = ArrowElement(from = ArrowEnd.Free(10f, 20f), to = ArrowEnd.Free(80f, 40f))
        val crossing = link.copy(id = "cross", to = ArrowEnd.Free(120f, 40f))
        val board = BoardState(initialShapes = listOf(region), initialArrows = listOf(link, crossing))
        board.duplicateSelection(setOf(region.id))
        val copy = board.arrows.drop(2).single()
        assertEquals(ArrowEnd.Free(34f, 44f), copy.from)
        assertEquals(ArrowEnd.Free(104f, 64f), copy.to)
    }

    @Test fun copiedArrowCanMoveIndependentlyOfOriginalTarget() {
        val arrow = ArrowElement(from = ArrowEnd.Attached(first.id, 1f, .5f), to = ArrowEnd.Free(100f, 20f))
        val board = BoardState(listOf(first), initialArrows = listOf(arrow))
        val start = requireNotNull(board.snapshot().arrowPoints(arrow)).first
        board.duplicateSelection(setOf(arrow.id))
        val copy = board.arrows.last()
        assertEquals(ArrowEnd.Free(start.x + 24f, start.y + 24f), copy.from)
        assertEquals(ArrowEnd.Free(124f, 44f), copy.to)
        assertEquals(arrow, board.arrows.first())
    }

    @Test fun regionSelectionAlsoCopiesExplicitlySelectedArrowOutsideRegion() {
        val region = ShapeElement(kind = ShapeKind.REGION, x = 0f, y = 0f, width = 100f, height = 100f)
        val inner = ArrowElement(from = ArrowEnd.Free(10f, 20f), to = ArrowEnd.Free(80f, 40f))
        val outside = inner.copy(id = "outside", from = ArrowEnd.Free(200f, 20f), to = ArrowEnd.Free(300f, 40f))
        val board = BoardState(initialShapes = listOf(region), initialArrows = listOf(inner, outside))
        board.duplicateSelection(setOf(region.id, inner.id, outside.id))
        val copies = board.arrows.drop(2)
        assertEquals(2, copies.size)
        assertEquals(listOf(ArrowEnd.Free(34f, 44f), ArrowEnd.Free(224f, 44f)), copies.map { it.from })
        assertEquals(listOf(ArrowEnd.Free(104f, 64f), ArrowEnd.Free(324f, 64f)), copies.map { it.to })
        assertEquals(4, board.arrows.map { it.id }.distinct().size)
    }

    @Test fun copiedDetachedEndMatchesRenderedEndAtCurrentZoomAndDensity() {
        val arrow = ArrowElement(from = ArrowEnd.Attached(first.id, 1f, .5f), to = ArrowEnd.Free(100f, 20f))
        val board = BoardState(listOf(first), initialArrows = listOf(arrow))
        val start = requireNotNull(board.snapshot().arrowRenderGeometry(arrow, scale = .5f, pixelsPerDp = 3f)).start
        val defaultStart = requireNotNull(board.snapshot().arrowPoints(arrow)).first
        assertNotEquals(defaultStart, start)
        board.duplicateSelection(setOf(arrow.id), scale = .5f, pixelsPerDp = 3f)
        val copy = board.arrows.last()
        assertEquals(ArrowEnd.Free(start.x + 24f, start.y + 24f), copy.from)
        assertEquals(ArrowEnd.Free(124f, 44f), copy.to)
    }
}
