package com.thinkcanvas.canvas

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.thinkcanvas.BoardSaveState
import com.thinkcanvas.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InkSplitMenuTest {
    @get:org.junit.Rule(order = Int.MIN_VALUE)
    val failureWatcher = com.thinkcanvas.FailureWatcher()

    @get:Rule val rule = createEmptyComposeRule()

    @Test
    fun longPressSplitCreatesSeparateSelectableLines() = withGroup { board, saved, _, _ ->
        // The group center is the shared endpoint of the two contiguous strokes.
        rule.onAllNodesWithContentDescription("ペンの線").onFirst().performTouchInput { longClick() }
        rule.waitForIdle()
        rule.onNodeWithText("まとまりを分ける").assertExists().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("まとまりを分ける").assertDoesNotExist()
        assertEquals(2, rule.onAllNodesWithContentDescription("ペンの線").fetchSemanticsNodes().size)
        assertEquals(listOf("one", "two"), board.ink.map { it.strokes.single().id })
        assertEquals(listOf(board.snapshot()), saved)
    }

    @Test
    fun accessibilitySplitUsesSameSaveBoundaryAndDisappearsForSingleLines() = withGroup { board, saved, saveState, _ ->
        val actions = rule.onAllNodesWithContentDescription("ペンの線").onFirst()
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val split = actions.single { it.label == "まとまりを分ける" }.action
        rule.runOnUiThread {
            saveState.value = BoardSaveState.Running(board.snapshot())
            assertFalse(split())
            saveState.value = BoardSaveState.Failed(board.snapshot())
            assertFalse(split())
            assertEquals(1, board.ink.size)
            assertTrue(saved.isEmpty())
            saveState.value = BoardSaveState.Idle
            assertTrue(split())
        }
        rule.waitForIdle()
        val nodes = rule.onAllNodesWithContentDescription("ペンの線").fetchSemanticsNodes()
        assertEquals(2, nodes.size)
        assertTrue(nodes.all { node ->
            node.config[SemanticsActions.CustomActions].none { it.label == "まとまりを分ける" }
        })
        assertEquals(listOf(board.snapshot()), saved)
    }

    @Test
    fun staleSplitActionCannotMutateAfterReplacementCanvas() = withGroup { board, saved, _, scenario ->
        val oldAction = splitAction()
        val original = board.snapshot()
        val replacement = BoardState(initialInk = board.ink)
        val replacementSaves = mutableListOf<BoardSnapshot>()
        val replacementEditor = TextEditorSession()
        scenario.onActivity { activity -> activity.setContent { MaterialTheme {
            CanvasScreen(replacement, "Ink split", replacementEditor, MutableStateFlow(BoardSaveState.Idle),
                { replacementSaves.add(it); null }, {}, {}, {})
        } } }
        rule.waitForIdle()
        val replacementAction = splitAction()
        rule.runOnUiThread {
            assertFalse(oldAction())
            assertEquals(original, board.snapshot())
            assertEquals(original, replacement.snapshot())
            assertTrue(saved.isEmpty())
            assertTrue(replacementSaves.isEmpty())
            assertTrue(replacementAction())
        }
        rule.waitForIdle()
        assertEquals(2, replacement.ink.size)
        assertEquals(1, replacementSaves.size)
    }

    @Test
    fun splitMenuKeepsAllActionsReachableWithLargeText() = withGroup(narrow = true) { board, _, _, _ ->
        rule.onAllNodesWithContentDescription("ペンの線").onFirst().performTouchInput { longClick() }
        rule.waitForIdle()
        val canvas = rule.onAllNodesWithContentDescription("キャンバス").onFirst().fetchSemanticsNode().boundsInRoot
        val labels = listOf("まとまりを分ける", "複製", "削除", "閉じる")
        val bounds = labels.map { rule.onNodeWithText(it).fetchSemanticsNode().boundsInRoot }
        assertTrue(bounds.all { it.width > 0f && it.height > 0f && it.left >= canvas.left && it.right <= canvas.right })
        assertTrue(bounds.zipWithNext().all { (left, right) -> left.right <= right.left })
        rule.onNodeWithText(labels.first()).performClick()
        rule.waitForIdle()
        assertEquals(2, board.ink.size)
    }

    private fun splitAction(): () -> Boolean = rule.onAllNodesWithContentDescription("ペンの線").onFirst()
        .fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == "まとまりを分ける" }.action

    private fun withGroup(
        narrow: Boolean = false,
        block: (
            BoardState,
            MutableList<BoardSnapshot>,
            MutableStateFlow<BoardSaveState>,
            ActivityScenario<MainActivity>,
        ) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scenario = ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java))
        val group = InkElement("group", InkKind.PEN, listOf(
            InkStroke("one", 100, 200, InkInputType.TOUCH,
                listOf(InkPoint(50f, 250f, 0), InkPoint(100f, 250f, 100))),
            InkStroke("two", 220, 320, InkInputType.TOUCH,
                listOf(InkPoint(100f, 250f, 0), InkPoint(150f, 250f, 100))),
        ))
        val board = BoardState(initialInk = listOf(group))
        val saves = mutableListOf<BoardSnapshot>()
        val saveState = MutableStateFlow<BoardSaveState>(BoardSaveState.Idle)
        val editor = TextEditorSession()
        val navigation = ViewportHistory()
        val metrics = context.resources.displayMetrics
        navigation.resize(metrics.widthPixels.toFloat(), metrics.heightPixels.toFloat(), metrics.density)
        navigation.initialize(Viewport(scale = metrics.density))
        try {
            scenario.onActivity { activity -> activity.setContent { MaterialTheme {
                if (narrow) {
                    CompositionLocalProvider(LocalDensity provides Density(metrics.density, 2f)) {
                        Box(Modifier.width(320.dp).fillMaxHeight()) {
                            CanvasScreen(board, "Ink split", editor, saveState,
                                { saves.add(it); null }, {}, {}, {}, viewportHistory = navigation)
                        }
                    }
                } else {
                    CanvasScreen(board, "Ink split", editor, saveState,
                        { saves.add(it); null }, {}, {}, {}, viewportHistory = navigation)
                }
            } } }
            rule.waitForIdle()
            block(board, saves, saveState, scenario)
        } finally {
            scenario.close()
        }
    }
}
