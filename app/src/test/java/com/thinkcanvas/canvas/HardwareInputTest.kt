package com.thinkcanvas.canvas

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spec001/004/007: ハードウェアキーボードとマウスホイールの割り当て。 */
class HardwareInputTest {
    private val canvas = CanvasKeyContext(textInputActive = false, canvasFocused = true, hasSelection = true)
    private val ctrl = CanvasKeyModifiers(ctrl = true)
    private val ctrlShift = CanvasKeyModifiers(ctrl = true, shift = true)
    private val none = CanvasKeyModifiers()

    @Test fun ctrlZUndoesAndCtrlShiftZRedoes() {
        assertEquals(CanvasKeyCommand.Undo, canvasKeyCommand(KeyEvent.KEYCODE_Z, ctrl, canvas))
        assertEquals(CanvasKeyCommand.Redo, canvasKeyCommand(KeyEvent.KEYCODE_Z, ctrlShift, canvas))
        // 修飾キーなしの Z はキャンバス操作にしない。
        assertNull(canvasKeyCommand(KeyEvent.KEYCODE_Z, none, canvas))
    }

    @Test fun ctrlFOpensSearchWithOrWithoutSelection() {
        assertEquals(CanvasKeyCommand.OpenSearch, canvasKeyCommand(KeyEvent.KEYCODE_F, ctrl, canvas))
        assertEquals(CanvasKeyCommand.OpenSearch, canvasKeyCommand(KeyEvent.KEYCODE_F, ctrl,
            canvas.copy(hasSelection = false, canvasFocused = false)))
        assertNull(canvasKeyCommand(KeyEvent.KEYCODE_F, ctrlShift, canvas))
    }

    @Test fun escapeStepsBackEvenWhenAButtonHasFocus() {
        assertEquals(CanvasKeyCommand.Back, canvasKeyCommand(KeyEvent.KEYCODE_ESCAPE, none, canvas))
        assertEquals(CanvasKeyCommand.Back, canvasKeyCommand(KeyEvent.KEYCODE_ESCAPE, none,
            canvas.copy(canvasFocused = false, hasSelection = false)))
        assertNull(canvasKeyCommand(KeyEvent.KEYCODE_ESCAPE, CanvasKeyModifiers(shift = true), canvas))
    }

    @Test fun arrowsNudgeBySameStepAsAccessibilityMove() {
        assertEquals(16f, NUDGE_STEP)
        assertEquals(CanvasKeyCommand.Nudge(0f, -16f), canvasKeyCommand(KeyEvent.KEYCODE_DPAD_UP, none, canvas))
        assertEquals(CanvasKeyCommand.Nudge(0f, 16f), canvasKeyCommand(KeyEvent.KEYCODE_DPAD_DOWN, none, canvas))
        assertEquals(CanvasKeyCommand.Nudge(-16f, 0f), canvasKeyCommand(KeyEvent.KEYCODE_DPAD_LEFT, none, canvas))
        assertEquals(CanvasKeyCommand.Nudge(16f, 0f), canvasKeyCommand(KeyEvent.KEYCODE_DPAD_RIGHT, none, canvas))
        // Shift などで移動量を変える新しい規則は持たない。
        assertNull(canvasKeyCommand(KeyEvent.KEYCODE_DPAD_RIGHT, CanvasKeyModifiers(shift = true), canvas))
        assertNull(canvasKeyCommand(KeyEvent.KEYCODE_DPAD_RIGHT, ctrl, canvas))
    }

    @Test fun arrowsLeaveFocusNavigationAloneWithoutSelectionOrCanvasFocus() {
        assertNull(canvasKeyCommand(KeyEvent.KEYCODE_DPAD_UP, none, canvas.copy(hasSelection = false)))
        assertNull(canvasKeyCommand(KeyEvent.KEYCODE_DPAD_UP, none, canvas.copy(canvasFocused = false)))
    }

    @Test fun activeTextInputDisablesEveryCanvasShortcut() {
        val typing = canvas.copy(textInputActive = true)
        listOf(KeyEvent.KEYCODE_Z to ctrl, KeyEvent.KEYCODE_Z to ctrlShift, KeyEvent.KEYCODE_F to ctrl,
            KeyEvent.KEYCODE_ESCAPE to none, KeyEvent.KEYCODE_DPAD_LEFT to none,
            KeyEvent.KEYCODE_DPAD_RIGHT to none, KeyEvent.KEYCODE_DEL to none,
            KeyEvent.KEYCODE_FORWARD_DEL to none).forEach { (key, modifiers) ->
            assertNull("$key", canvasKeyCommand(key, modifiers, typing))
        }
    }

    @Test fun altAndMetaCombinationsAreNotCanvasShortcuts() {
        assertNull(canvasKeyCommand(KeyEvent.KEYCODE_Z, CanvasKeyModifiers(ctrl = true, alt = true), canvas))
        assertNull(canvasKeyCommand(KeyEvent.KEYCODE_F, CanvasKeyModifiers(ctrl = true, meta = true), canvas))
        assertNull(canvasKeyCommand(KeyEvent.KEYCODE_ESCAPE, CanvasKeyModifiers(alt = true), canvas))
    }

    @Test fun arrowNudgeMovesWholeSelectionAndUndoesInOneStep() {
        val first = TextElement(id = "a", text = "一", x = 10f, y = 20f)
        val second = TextElement(id = "b", text = "二", x = 100f, y = 20f)
        val other = TextElement(id = "c", text = "三", x = 300f, y = 20f)
        val shape = ShapeElement(id = "s", kind = ShapeKind.RECTANGLE, x = 0f, y = 100f, width = 50f, height = 40f)
        val board = BoardState(listOf(first, second, other), listOf(shape))
        val selection = setOf("a", "b", "s")
        val command = canvasKeyCommand(KeyEvent.KEYCODE_DPAD_RIGHT, none, canvas) as CanvasKeyCommand.Nudge
        assertTrue(board.moveSelection(selection, command.dx, command.dy))
        assertEquals(listOf(26f, 116f, 300f), board.elements.map { it.x })
        assertEquals(16f, board.shapes.single().x)
        assertTrue(board.undo())
        assertEquals(listOf(first, second, other), board.elements)
        assertEquals(listOf(shape), board.shapes)
    }

    @Test fun backspaceAndDeleteDeleteSelectionWhenCanvasHasFocus() {
        assertEquals(CanvasKeyCommand.DeleteSelection, canvasKeyCommand(KeyEvent.KEYCODE_DEL, none, canvas))
        assertEquals(CanvasKeyCommand.DeleteSelection, canvasKeyCommand(KeyEvent.KEYCODE_FORWARD_DEL, none, canvas))
    }

    @Test fun deleteIsNotAssignedWithoutSelectionOrCanvasFocus() {
        listOf(KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL).forEach { key ->
            assertNull("$key", canvasKeyCommand(key, none, canvas.copy(hasSelection = false)))
            // ボタンなどにフォーカスがある間は、選択中の要素を消さない。
            assertNull("$key", canvasKeyCommand(key, none, canvas.copy(canvasFocused = false)))
        }
    }

    @Test fun deleteWithModifiersIsNotAssigned() {
        listOf(KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL).forEach { key ->
            listOf(CanvasKeyModifiers(shift = true), ctrl, ctrlShift, CanvasKeyModifiers(alt = true),
                CanvasKeyModifiers(meta = true)).forEach { modifiers ->
                assertNull("$key $modifiers", canvasKeyCommand(key, modifiers, canvas))
            }
        }
    }

    @Test fun deleteRemovesWholeSelectionAndUndoesInOneStep() {
        val first = TextElement(id = "a", text = "一", x = 10f, y = 20f)
        val other = TextElement(id = "c", text = "三", x = 300f, y = 20f)
        val shape = ShapeElement(id = "s", kind = ShapeKind.RECTANGLE, x = 0f, y = 100f, width = 50f, height = 40f)
        val board = BoardState(listOf(first, other), listOf(shape))
        val before = board.snapshot()
        val selection = setOf("a", "s")
        assertEquals(CanvasKeyCommand.DeleteSelection, canvasKeyCommand(KeyEvent.KEYCODE_FORWARD_DEL, none, canvas))
        assertTrue(board.delete(selection))
        // 選択外の要素は残る。
        assertEquals(listOf(other), board.elements)
        assertTrue(board.shapes.isEmpty())
        // 1回の押下は1つの Undo 単位で、選択全体が戻る。
        assertTrue(board.undo())
        assertEquals(before, board.snapshot())
        assertTrue(!board.canUndo)
    }

    @Test fun plainWheelPansInScrollDirectionWithoutChangingScale() {
        val view = Viewport(scale = 1.5f, panX = 40f, panY = -20f)
        val down = view.wheel(WheelInput(200f, 300f, scrollX = 0f, scrollY = 1f, ctrl = false), 48f, 64f)
        assertEquals(Viewport(1.5f, 40f, -84f), down)
        val right = view.wheel(WheelInput(200f, 300f, scrollX = 2f, scrollY = 0f, ctrl = false), 48f, 64f)
        assertEquals(Viewport(1.5f, -56f, -20f), right)
    }

    @Test fun ctrlWheelZoomsAroundPointerAndKeepsThatWorldPointUnderIt() {
        val view = Viewport(scale = 1f, panX = 30f, panY = 10f)
        val anchor = view.screenToWorld(200f, 300f)
        val zoomedIn = view.wheel(WheelInput(200f, 300f, 0f, scrollY = -1f, ctrl = true), 48f, 64f)
        assertEquals(1.1f, zoomedIn.scale, 1e-5f)
        val (x, y) = zoomedIn.worldToScreen(anchor.first, anchor.second)
        assertEquals(200f, x, 1e-3f)
        assertEquals(300f, y, 1e-3f)
        val zoomedOut = view.wheel(WheelInput(200f, 300f, 0f, scrollY = 1f, ctrl = true), 48f, 64f)
        assertTrue(zoomedOut.scale < 1f)
        // 横方向だけの回転は Ctrl ありでも表示を変えない。
        assertEquals(view, view.wheel(WheelInput(200f, 300f, 3f, 0f, ctrl = true), 48f, 64f))
    }

    @Test fun ctrlWheelStaysWithinExistingZoomRange() {
        val near = Viewport(scale = 2.9f).wheel(WheelInput(0f, 0f, 0f, -10f, ctrl = true), 48f, 64f)
        assertEquals(3f, near.scale)
        val far = Viewport(scale = .2f).wheel(WheelInput(0f, 0f, 0f, 10f, ctrl = true), 48f, 64f)
        assertEquals(.15f, far.scale)
    }

    @Test fun keyRepeatDoesNotRunTheCommandAgainAndIsConsumedUntilKeyUp() {
        val presses = CanvasKeyPresses()
        val run = mutableListOf<CanvasKeyCommand>()
        val back = { CanvasKeyCommand.Back }
        assertTrue(presses.down(KeyEvent.KEYCODE_ESCAPE, 0, back) { run += it })
        // Esc を押し続けても、ツール終了・選択解除・一覧への移動を1回の押下で重ねて進めない。
        repeat(5) { i -> assertTrue(presses.down(KeyEvent.KEYCODE_ESCAPE, i + 1, back) { run += it }) }
        assertTrue(presses.up(KeyEvent.KEYCODE_ESCAPE))
        assertEquals(listOf<CanvasKeyCommand>(CanvasKeyCommand.Back), run)
        // 離したあとの次の押下は新しい1回として実行する。
        assertTrue(presses.down(KeyEvent.KEYCODE_ESCAPE, 0, back) { run += it })
        assertEquals(2, run.size)
    }

    @Test fun heldArrowNudgesOnceSoOnePressStaysOneUndoUnit() {
        val presses = CanvasKeyPresses()
        val board = BoardState(listOf(TextElement(id = "a", text = "一", x = 10f, y = 20f)))
        val resolve = { canvasKeyCommand(KeyEvent.KEYCODE_DPAD_RIGHT, none, canvas) }
        val nudge = { command: CanvasKeyCommand ->
            command as CanvasKeyCommand.Nudge
            assertTrue(board.moveSelection(setOf("a"), command.dx, command.dy))
        }
        (0..10).forEach { assertTrue(presses.down(KeyEvent.KEYCODE_DPAD_RIGHT, it, resolve, nudge)) }
        assertTrue(presses.up(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(26f, board.elements.single().x)
        assertTrue(board.undo())
        assertTrue(!board.canUndo)
    }

    @Test fun unassignedPressAndItsRepeatAndKeyUpAreLeftToTheSystem() {
        val presses = CanvasKeyPresses()
        var runs = 0
        val noSelection = { canvasKeyCommand(KeyEvent.KEYCODE_DPAD_UP, none, canvas.copy(hasSelection = false)) }
        assertTrue(!presses.down(KeyEvent.KEYCODE_DPAD_UP, 0, noSelection) { runs++ })
        // 押下の途中で割り当てが生じても、リピートでは実行しない。
        val assigned = { canvasKeyCommand(KeyEvent.KEYCODE_DPAD_UP, none, canvas) }
        assertTrue(!presses.down(KeyEvent.KEYCODE_DPAD_UP, 1, assigned) { runs++ })
        assertTrue(!presses.up(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(0, runs)
    }

    @Test fun pressWhoseKeyUpWasMissedDoesNotBlockTheNextPress() {
        val presses = CanvasKeyPresses()
        var runs = 0
        val back = { CanvasKeyCommand.Back }
        assertTrue(presses.down(KeyEvent.KEYCODE_ESCAPE, 0, back) { runs++ })
        // KeyUp が届かないまま次の最初の押下が来ても、新しい1回として実行する。
        assertTrue(presses.down(KeyEvent.KEYCODE_ESCAPE, 0, back) { runs++ })
        assertEquals(2, runs)
    }

    @Test fun wheelEventsBeforeRecompositionAccumulateOnTheCurrentViewport() {
        val history = wheelHistory()
        val wheel = WheelViewportNavigation()
        val down = WheelInput(200f, 100f, 0f, 1f, ctrl = false)
        // 再コンポーズを挟まずに続けて届いた2目盛りは、どちらも反映される。
        wheel.apply(history) { it.wheel(down, 48f, 64f) }
        wheel.apply(history) { it.wheel(down, 48f, 64f) }
        assertEquals(Viewport(1f, 0f, -128f), history.viewportState.value)
        val zoom = WheelInput(200f, 100f, 0f, -1f, ctrl = true)
        wheel.apply(history) { it.wheel(zoom, 48f, 64f) }
        wheel.apply(history) { it.wheel(zoom, 48f, 64f) }
        assertEquals(1.21f, history.viewportState.value.scale, 1e-5f)
    }

    @Test fun continuousWheelIsOneHistoryStep() {
        val history = wheelHistory()
        val start = history.focus()!!
        val wheel = WheelViewportNavigation()
        repeat(4) { _ -> wheel.apply(history) { it.wheel(WheelInput(0f, 0f, 0f, 1f, ctrl = false), 48f, 64f) } }
        assertTrue(history.canBack)
        history.viewportState.value = history.back()!!
        assertNear(start, history.focus()!!)
        assertTrue(!history.canBack)
    }

    @Test fun smallWheelDeltasKeepTheStartAndRecordTheAccumulatedMove() {
        val history = wheelHistory()
        val start = history.focus()!!
        val wheel = WheelViewportNavigation()
        // タッチパッドの小数の scrollDelta。1回分（0.64px）は近似一致の閾値（2dp）未満だが、合計は 64px。
        repeat(100) { _ -> wheel.apply(history) { it.wheel(WheelInput(0f, 0f, 0f, .01f, ctrl = false), 48f, 64f) } }
        assertEquals(-64f, history.viewportState.value.panY, 1e-2f)
        assertTrue(history.canBack)
        history.viewportState.value = history.back()!!
        assertNear(start, history.focus()!!)
        assertTrue(!history.canBack)
    }

    @Test fun smallZoomDeltasKeepTheStartAndRecordTheAccumulatedZoom() {
        val history = wheelHistory()
        val wheel = WheelViewportNavigation()
        // 1回分は倍率の近似一致（1%）未満の変化。
        repeat(30) { _ -> wheel.apply(history) { it.wheel(WheelInput(200f, 100f, 0f, -.05f, ctrl = true), 48f, 64f) } }
        assertTrue(history.viewportState.value.scale > 1.1f)
        assertTrue(history.canBack)
        assertEquals(1f, history.back()!!.scale, 1e-5f)
    }

    @Test fun otherViewportMoveStartsANewWheelSegment() {
        val history = wheelHistory()
        val wheel = WheelViewportNavigation()
        repeat(100) { _ -> wheel.apply(history) { it.wheel(WheelInput(0f, 0f, 0f, .01f, ctrl = false), 48f, 64f) } }
        // ほかの経路（タッチのパンなど）の視点移動を挟む。
        val beforePan = history.focus()
        history.viewportState.value = history.viewportState.value.pan(0f, -300f)
        history.record(beforePan)
        val afterPan = history.focus()!!
        repeat(100) { _ -> wheel.apply(history) { it.wheel(WheelInput(0f, 0f, 0f, .01f, ctrl = false), 48f, 64f) } }
        // 後の回転の区間はパン後の位置から始まり、パンの区間を上書きしない。
        history.viewportState.value = history.back()!!
        assertNear(afterPan, history.focus()!!)
        history.viewportState.value = history.back()!!
        assertNear(beforePan!!, history.focus()!!)
    }

    private fun assertNear(expected: ViewportFocus, actual: ViewportFocus) {
        assertEquals(expected.centerX, actual.centerX, 1e-3f)
        assertEquals(expected.centerY, actual.centerY, 1e-3f)
        assertEquals(expected.scale, actual.scale, 1e-5f)
    }

    private fun wheelHistory() = ViewportHistory().also {
        it.resize(400f, 200f, density = 1f)
        it.initialize(Viewport())
    }

    @Test fun wheelChangesOnlyTheViewNotSavedWorldCoordinates() {
        val text = TextElement(id = "t", text = "配置", x = 12f, y = 34f)
        val board = BoardState(listOf(text))
        val before = board.snapshot()
        var view = Viewport()
        repeat(10) {
            view = view.wheel(WheelInput(100f, 100f, 1f, 1f, ctrl = it % 2 == 0), 48f, 64f)
        }
        assertEquals(before, board.snapshot())
        assertTrue(!board.canUndo)
    }
}
