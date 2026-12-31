package com.thinkcanvas.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import org.junit.Assert.*
import org.junit.Test

class CanvasInteractionStateTest {
    @Test fun selectionKeepsTextFocusUntilThatTextIsRemoved() {
        val original = CanvasSelection(setOf("text"), "text")
        val group = original.add("shape")
        assertEquals(original, group.remove("shape"))
        assertEquals(CanvasSelection(setOf("shape")), group.remove("text"))
        assertEquals(group.ids, group.moveTargets("shape"))
        assertEquals(setOf("other"), group.moveTargets("other"))
        assertTrue(group.moveTargets(null).isEmpty())
    }

    @Test fun stalePointerCannotReleaseNewOwnerAndBackKeepsPreviewForPriorityCheck() {
        fun session() = MoveDragSession(setOf("a"), WorldPoint(0f, 0f), 3, null, BoardSnapshot(), Offset.Zero)
        val owner = session()
        val move = CanvasMove(3, owner, owner.ids to WorldPoint(1f, 2f))
        assertTrue(move.owns(owner))
        assertFalse(move.owns(session()))
        assertSame(move, move.release(session()))
        assertNull(move.release(owner).owner)
        val invalidated = move.invalidate()
        assertNull(invalidated.owner)
        assertEquals(move.preview, invalidated.preview)
        assertFalse(invalidated.copy(owner = owner).owns(owner))
    }

    @Test fun pointerPriorityReservesPaletteDismissalForOrdinaryTaps() {
        fun mode(drawing: Boolean, tool: SpatialTool, handle: HandleKind?, grip: Boolean) =
            initialPointerMode(drawing, tool, handle, grip, paletteTap = true)
        assertEquals(PointerMode.Ink, mode(true, SpatialTool.LASSO, HandleKind.MOVE, true))
        assertEquals(PointerMode.Lasso, mode(false, SpatialTool.LASSO, HandleKind.MOVE, true))
        assertEquals(PointerMode.Create, mode(false, SpatialTool.ARROW, HandleKind.MOVE, true))
        assertEquals(PointerMode.Handle, mode(false, SpatialTool.NONE, HandleKind.MOVE, true))
        assertEquals(PointerMode.Move, mode(false, SpatialTool.NONE, null, true))
        assertEquals(PointerMode.PaletteTap, mode(false, SpatialTool.NONE, null, false))
        assertEquals(PointerMode.Tap, initialPointerMode(false, SpatialTool.NONE, null, false, false))
    }

    @Test fun dragAfterLongPressUsesTargetAtDown() {
        assertEquals(PointerMode.Pan, PointerMode.PaletteTap.afterSlop(true))
        assertEquals(PointerMode.Pan, PointerMode.Tap.afterSlop(false))
        assertEquals(PointerMode.Move, PointerMode.LongPressPending.afterSlop(true))
        assertEquals(PointerMode.Gap, PointerMode.LongPressPending.afterSlop(false))
        assertEquals(PointerMode.Handle, PointerMode.Handle.afterSlop(false))
    }

    @Test fun hitTestingUsesRenderedOrderVisibilityAndSelectedHandles() {
        val text = TextElement("text", "title", x = 0f, y = 0f)
        val shape = ShapeElement("shape", ShapeKind.RECTANGLE, 0f, 0f, 100f, 80f)
        val snapshot = BoardSnapshot(listOf(text), listOf(shape))
        val hit = CanvasHitTesting(Viewport(), snapshot, snapshot.semanticProjection(1f, 14f),
            snapshot.resolveRenderedGeometry(emptyMap(), 1f, 1f), emptySet(), emptyMap(), emptyMap(), Density(1f))
        val point = Offset(20f, 20f)
        assertEquals(text to null, hit.hitCanvas(point))
        val hidden = hit.copy(projection = hit.projection.copy(hidden = setOf(text.id)))
        assertEquals(null to shape.id, hidden.hitCanvas(point))
        val corner = Offset(100f, 80f)
        assertEquals(text.id to null, hit.handleAt(corner, text.id))
        assertEquals(shape.id to HandleKind.RESIZE, hit.copy(selectedIds = setOf(shape.id)).handleAt(corner, text.id))
    }

    @Test fun paletteBlocksImportButKeepsHistoryAndSearchOnlyBlocksImport() {
        val idle = CanvasNavigationState(true, CanvasTools(), false, false, false)
        val palette = idle.copy(tools = idle.tools.togglePalette())
        assertTrue(idle.importReady(true))
        assertFalse(idle.importReady(false))
        assertTrue(palette.historyAllowed(true))
        assertFalse(palette.importReady(true))
        assertFalse(idle.copy(searching = true).importReady(true))
        assertFalse(idle.copy(gesturing = true).importReady(true))
        assertFalse(idle.copy(animating = true).importReady(true))
        assertFalse(idle.copy(neutral = false).historyAllowed(true))
        assertFalse(idle.historyAllowed(false))
    }

    @Test fun stylusTakesOverTouchButKeepsAnExistingStroke() {
        assertEquals(PointerHandoff.Stylus, pointerHandoff(true, InkInputType.TOUCH, 2))
        assertEquals(PointerHandoff.Continue, pointerHandoff(true, InkInputType.STYLUS, 2))
        assertEquals(PointerHandoff.Zoom, pointerHandoff(false, InkInputType.TOUCH, 2))
        assertEquals(PointerHandoff.Continue, pointerHandoff(false, InkInputType.TOUCH, 1))
    }
}
