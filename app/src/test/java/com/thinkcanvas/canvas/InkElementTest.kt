package com.thinkcanvas.canvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InkElementTest {
    private fun stroke(id: String, start: Long, end: Long, x: Float) = InkStroke(
        id = id, startedAt = start, endedAt = end, inputType = InkInputType.TOUCH,
        points = listOf(InkPoint(x, 0f, 0), InkPoint(x + 10f, 10f, end - start)),
    )

    @Test
    fun groupingAndUndoArePerStrokeWhileMoveAndDeleteArePerElement() {
        val text = TextElement(id = "text", text = "固定", x = 30f, y = 40f)
        val board = BoardState(initial = listOf(text))
        assertFalse(board.addInkStroke(InkKind.PEN, stroke("one", 1_000, 1_100, 0f)))
        assertTrue(board.addInkStroke(InkKind.PEN, stroke("two", 2_600, 2_700, 20f)))
        assertEquals(1, board.ink.size)
        assertEquals(2, board.ink.single().strokes.size)
        val id = board.ink.single().id

        assertTrue(board.undo())
        assertEquals(listOf("one"), board.ink.single().strokes.map { it.id })
        assertTrue(board.redo())
        assertEquals(listOf("one", "two"), board.ink.single().strokes.map { it.id })

        assertTrue(board.moveSelection(setOf(id), 50f, -20f))
        assertEquals(50f, board.ink.single().strokes.first().points.first().x)
        assertEquals(70f, board.ink.single().strokes.last().points.first().x)
        assertEquals(text, board.elements.single())
        assertTrue(board.delete(setOf(id)))
        assertTrue(board.ink.isEmpty())
        assertTrue(board.undo())
        assertEquals(2, board.ink.single().strokes.size)
        assertEquals(text, board.elements.single())
    }

    @Test
    fun differentKindOrLateStrokeStartsNewElementAndViewportNeverMovesPoints() {
        val board = BoardState()
        board.addInkStroke(InkKind.PEN, stroke("one", 1_000, 1_100, -20f))
        board.addInkStroke(InkKind.MARKER, stroke("two", 1_200, 1_300, 10f))
        board.addInkStroke(InkKind.MARKER, stroke("three", 2_801, 2_900, 20f))
        assertEquals(3, board.ink.size)
        val before = board.snapshot()
        var viewport = Viewport()
        repeat(10) { viewport = viewport.pan(15f, -10f).zoomAt(100f, 100f, 1.1f) }
        assertEquals(before, board.snapshot())
        assertEquals(setOf(board.ink[0].id), before.lassoSelection(listOf(
            WorldPoint(-30f, -10f), WorldPoint(0f, -10f), WorldPoint(0f, 20f),
            WorldPoint(-30f, 20f),
        )))
    }

    @Test
    fun splitPreservesEveryStrokeAndOrderAndIsOneUndo() {
        val text = TextElement(id = "text", text = "固定", x = 30f, y = 40f)
        val before = InkElement("before", InkKind.MARKER, listOf(stroke("before", 0, 10, 0f)))
        val group = InkElement("group", InkKind.PEN, listOf(
            stroke("one", 1_000, 1_100, 20f), stroke("two", 1_200, 1_300, 50f)))
        val after = InkElement("after", InkKind.PEN, listOf(stroke("after", 2_000, 2_100, 80f)))
        val board = BoardState(initial = listOf(text), initialInk = listOf(before, group, after))
        val original = board.snapshot()
        assertFalse(board.splitInk("missing"))
        assertFalse(board.splitInk("before"))
        assertFalse(board.canUndo)
        assertTrue(board.splitInk("group"))
        val split = board.snapshot()
        assertEquals(before, split.ink.first())
        assertEquals(after, split.ink.last())
        val children = split.ink.subList(1, 3)
        assertEquals(group.strokes, children.map { it.strokes.single() })
        assertTrue(children.all { it.kind == group.kind })
        assertEquals(4, split.ink.map { it.id }.toSet().size)
        assertTrue(children.none { it.id == group.id })
        assertEquals(listOf(text), split.texts)
        assertTrue(board.undo())
        assertEquals(original, board.snapshot())
        assertFalse(board.canUndo)
        assertTrue(board.redo())
        assertEquals(split, board.snapshot())
        assertTrue(board.delete(setOf(children.first().id)))
        assertEquals(listOf(before, children.last(), after), board.ink)
    }

    @Test
    fun splitClosesOldGroupingWindowAndNextStrokesCanGroupNormally() {
        val board = BoardState()
        board.addInkStroke(InkKind.PEN, stroke("one", 1_000, 1_100, 0f))
        assertTrue(board.addInkStroke(InkKind.PEN, stroke("two", 1_200, 1_300, 20f)))
        assertTrue(board.splitInk(board.ink.single().id))
        val children = board.ink
        assertFalse(board.addInkStroke(InkKind.PEN, stroke("rapid", 1_400, 1_500, 40f)))
        assertEquals(children, board.ink.take(2))
        assertTrue(board.undo()) // undo only the rapid stroke
        assertTrue(board.undo()) // undo the split
        assertEquals(1, board.ink.size)
        assertTrue(board.redo())
        assertEquals(children, board.ink)
        assertFalse(board.addInkStroke(InkKind.PEN, stroke("three", 1_400, 1_500, 40f)))
        assertTrue(board.addInkStroke(InkKind.PEN, stroke("four", 1_600, 1_700, 60f)))
        assertEquals(children, board.ink.take(2))
        assertEquals(listOf("three", "four"), board.ink.last().strokes.map { it.id })
        val reopened = BoardState(initialInk = children)
        assertFalse(reopened.addInkStroke(InkKind.PEN, stroke("five", 1_400, 1_500, 90f)))
        assertEquals(children, reopened.ink.take(2))
    }

    @Test
    fun markerVisibleEdgeRemainsSelectableAtMaximumZoom() {
        val element = InkElement(kind = InkKind.MARKER, strokes = listOf(InkStroke(
            startedAt = 1_000, endedAt = 1_100, inputType = InkInputType.TOUCH,
            points = listOf(InkPoint(0f, 0f, 0), InkPoint(30f, 0f, 100)),
        )))
        val tolerance = InkKind.MARKER.hitTolerance(3f)
        assertTrue(element.hitStroke(WorldPoint(15f, 7f), tolerance))
        assertFalse(element.hitStroke(WorldPoint(15f, 20f), tolerance))
    }
}
