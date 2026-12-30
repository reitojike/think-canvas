package com.thinkcanvas.canvas

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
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
    @get:Rule val rule = createEmptyComposeRule()

    @Test
    fun longPressSplitCreatesSeparateSelectableLines() = withGroup { board, saved, _ ->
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
    fun accessibilitySplitUsesSameSaveBoundaryAndDisappearsForSingleLines() = withGroup { board, saved, saveState ->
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

    private fun withGroup(block: (BoardState, MutableList<BoardSnapshot>, MutableStateFlow<BoardSaveState>) -> Unit) {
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
        val navigation = ViewportHistory()
        val metrics = context.resources.displayMetrics
        navigation.resize(metrics.widthPixels.toFloat(), metrics.heightPixels.toFloat(), metrics.density)
        navigation.initialize(Viewport(scale = metrics.density))
        try {
            scenario.onActivity { activity -> activity.setContent { MaterialTheme {
                CanvasScreen(board, "Ink split", TextEditorSession(), saveState,
                    { saves.add(it); null }, {}, {}, {}, viewportHistory = navigation)
            } } }
            rule.waitForIdle()
            block(board, saves, saveState)
        } finally {
            scenario.close()
        }
    }
}
