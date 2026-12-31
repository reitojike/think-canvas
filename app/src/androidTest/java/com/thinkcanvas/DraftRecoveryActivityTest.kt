package com.thinkcanvas

import android.content.Intent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.thinkcanvas.canvas.BoardSnapshot
import com.thinkcanvas.canvas.DraftRecoveryRecord
import com.thinkcanvas.canvas.TextColor
import com.thinkcanvas.canvas.TextElement
import com.thinkcanvas.canvas.TextKind
import com.thinkcanvas.data.BoardRow
import com.thinkcanvas.data.CanvasDatabase
import com.thinkcanvas.data.TextElementRow
import com.thinkcanvas.data.showBoardOneAtStartup
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Recreate the actual Activity with empty ViewModelStore and normal Android saved state.
 * This deterministic surrogate is distinct from the external adb am kill acceptance check. */
@RunWith(AndroidJUnit4::class)
class DraftRecoveryActivityTest {
    @get:org.junit.Rule(order = Int.MIN_VALUE)
    val failureWatcher = com.thinkcanvas.FailureWatcher()

    @get:Rule val composeRule = createEmptyComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val original = TextElement(text = "元の書きかけ検証対象", kind = TextKind.TITLE,
        color = TextColor.VERMILION, x = 120f, y = 180f)
    private val confirmation = "書きかけを復元しますか？"

    @Test
    fun freshOwnersOfferUncommittedTextAndRestoreDoesNotCommit() {
        withBoard { scenario ->
            val first = owners(scenario)
            val expected = editAndCheckpoint(scenario, "未確定の変更")
            replaceOwners(scenario)
            awaitConfirmation()
            val next = owners(scenario)
            assertNotSame(first.first, next.first)
            assertNotSame(first.second, next.second)
            scenario.onActivity {
                assertEquals(expected, next.second.pendingFor(1L))
                assertNull(next.second.pendingFor(2L))
                assertNull(next.first.textEditorFor(1L, BoardSnapshot()).draft.value)
                assertBoardUnchanged(next.first)
            }
            composeRule.onNodeWithText("復元").performClick()
            awaitEditor()
            scenario.onActivity {
                assertEquals(expected.draft, next.first.textEditorFor(1L, BoardSnapshot()).draft.value)
                assertNull(next.second.pendingFor(1L))
                assertBoardUnchanged(next.first)
            }
            composeRule.onNodeWithText("やめる").performClick()
            composeRule.waitUntil(10_000) {
                composeRule.onAllNodesWithContentDescription("テキストを編集").fetchSemanticsNodes().isEmpty()
            }
            scenario.onActivity { assertTrue(checkNotNull(next.second.reference()).sessions.isEmpty()) }
            replaceOwners(scenario)
            awaitCanvas()
            composeRule.waitForIdle()
            assertTrue(composeRule.onAllNodesWithText(confirmation).fetchSemanticsNodes().isEmpty())
            scenario.onActivity { assertBoardUnchanged(ownersOf(it).first) }
        }
    }

    @Test
    fun decliningOfferDoesNotResumeDraftOrChangeSavedContent() {
        withBoard { scenario ->
            editAndCheckpoint(scenario, "破棄する書きかけ")
            replaceOwners(scenario)
            awaitConfirmation()
            composeRule.onNodeWithText("破棄").performClick()
            composeRule.waitUntil(10_000) {
                composeRule.onAllNodesWithText(confirmation).fetchSemanticsNodes().isEmpty()
            }
            val next = owners(scenario)
            scenario.onActivity {
                assertNull(next.first.textEditorFor(1L, BoardSnapshot()).draft.value)
                assertNull(next.second.pendingFor(1L))
                assertTrue(checkNotNull(next.second.reference()).sessions.isEmpty())
                assertBoardUnchanged(next.first)
            }
            replaceOwners(scenario)
            awaitCanvas()
            composeRule.waitForIdle()
            assertTrue(composeRule.onAllNodesWithText(confirmation).fetchSemanticsNodes().isEmpty())
        }
    }

    private fun editAndCheckpoint(scenario: ActivityScenario<MainActivity>, text: String): DraftRecoveryRecord {
        composeRule.onNodeWithContentDescription(original.text).performClick()
        awaitEditor()
        composeRule.onNodeWithContentDescription("テキストを編集").performTextReplacement(text)
        composeRule.waitForIdle()
        val current = owners(scenario)
        lateinit var expected: DraftRecoveryRecord
        lateinit var reference: DraftRecoveryReference
        scenario.onActivity {
            expected = current.first.recoveryDrafts().getValue(1L)
            assertEquals(text, expected.draft.text)
            reference = checkNotNull(current.second.reference())
        }
        val file = DraftRecoveryCheckpoint(File(context.noBackupFilesDir, "editor-draft"), reference.token)
        composeRule.waitUntil(10_000) { runCatching { file.read()[1L] == expected }.getOrDefault(false) }
        return expected
    }

    private fun assertBoardUnchanged(sessions: BoardSessionViewModel) {
        val board = sessions.stateFor(1L, BoardSnapshot())
        assertEquals(listOf(original), board.elements)
        assertFalse(board.canUndo)
        assertFalse(board.canRedo)
    }

    private fun replaceOwners(scenario: ActivityScenario<MainActivity>) {
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.onActivity { it.viewModelStore.clear() }
        scenario.recreate()
        scenario.moveToState(Lifecycle.State.RESUMED)
    }

    private fun owners(scenario: ActivityScenario<MainActivity>): Pair<BoardSessionViewModel, DraftRecoveryViewModel> {
        lateinit var result: Pair<BoardSessionViewModel, DraftRecoveryViewModel>
        scenario.onActivity { result = ownersOf(it) }
        return result
    }

    private fun ownersOf(activity: MainActivity) = ViewModelProvider(activity).let {
        it[BoardSessionViewModel::class.java] to it[DraftRecoveryViewModel::class.java]
    }

    private fun awaitEditor() = composeRule.waitUntil(10_000) {
        composeRule.onAllNodesWithContentDescription("テキストを編集").fetchSemanticsNodes().singleOrNull()
            ?.config?.getOrNull(SemanticsProperties.Focused) == true
    }

    private fun awaitConfirmation() = composeRule.waitUntil(10_000) {
        composeRule.onAllNodesWithText(confirmation).fetchSemanticsNodes().size == 1
    }

    private fun awaitCanvas() = composeRule.waitUntil(10_000) {
        composeRule.onAllNodesWithContentDescription(original.text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun withBoard(block: (ActivityScenario<MainActivity>) -> Unit) {
        val seed = CanvasDatabase.open(context)
        try {
            runBlocking {
                if (seed.canvasDao().board(1L) == null) seed.canvasDao().putBoard(BoardRow())
                seed.canvasDao().replaceAll(1L, listOf(TextElementRow.fromModel(1L, original)),
                    emptyList(), emptyList())
            }
        } finally { seed.close() }
        showBoardOneAtStartup(context)
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use {
            awaitCanvas()
            block(it)
        }
    }
}
