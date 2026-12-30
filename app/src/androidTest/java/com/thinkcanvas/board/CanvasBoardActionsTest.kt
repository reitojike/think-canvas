package com.thinkcanvas.board

import android.content.Intent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.thinkcanvas.BoardSaveState
import com.thinkcanvas.BoardSessionViewModel
import com.thinkcanvas.MainActivity
import com.thinkcanvas.canvas.BoardSnapshot
import com.thinkcanvas.canvas.TextElement
import com.thinkcanvas.canvas.InkElement
import com.thinkcanvas.canvas.InkKind
import com.thinkcanvas.canvas.InkStroke
import com.thinkcanvas.canvas.InkPoint
import com.thinkcanvas.canvas.InkInputType
import com.thinkcanvas.data.BoardRow
import com.thinkcanvas.data.CanvasDatabase
import com.thinkcanvas.data.CanvasStore
import com.thinkcanvas.data.InkStrokeRow
import com.thinkcanvas.data.TextElementRow
import com.thinkcanvas.data.showBoardOneAtStartup
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CanvasBoardActionsTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store get() = CanvasStore.get(context)
    private val initial = BoardSnapshot(texts = listOf(
        TextElement(id = "first", text = "手前の要素", x = 150f, y = 180f),
        TextElement(id = "second", text = "遠い要素", x = 650f, y = 700f),
    ), ink = listOf(InkElement("strokes", InkKind.PEN, listOf(
        InkStroke("stroke", 10L, 30L, InkInputType.TOUCH, listOf(
            InkPoint(350f, 400f, 0L), InkPoint(380f, 430f, 20L)))
    ))))

    private fun seed() = runBlocking {
        store.boards()
        com.thinkcanvas.data.resetFixtureViewports(context)
        val database = CanvasDatabase.open(context)
        try {
            val dao = database.canvasDao()
            dao.boards().forEach { dao.deleteBoard(it.id) }
            dao.putBoard(BoardRow(1L, "元の名前"))
            dao.putBoard(BoardRow(2L, "別のボード"))
            dao.replaceAll(1L, initial.texts.map { TextElementRow.fromModel(1L, it) }, emptyList(), emptyList(),
                initial.ink.flatMap { InkStrokeRow.fromModel(1L, it) })
        } finally { database.close() }
        showBoardOneAtStartup(context)
    }

    private fun awaitDescription(value: String, substring: Boolean = false) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription(value, substring = substring)
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
    }

    private fun awaitText(value: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(value).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
    }

    private fun actions() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription("ボードの操作")
                .fetchSemanticsNodes(atLeastOneRootRequired = false).singleOrNull()
                ?.config?.contains(SemanticsProperties.Disabled) == false
        }
        compose.onNodeWithContentDescription("ボードの操作").performClick()
    }

    private fun onBoard(block: (BoardSessionViewModel) -> Unit) {
        seed()
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            awaitDescription("ボード一覧を開く")
            lateinit var session: BoardSessionViewModel
            scenario.onActivity { session = ViewModelProvider(it)[BoardSessionViewModel::class.java] }
            compose.waitUntil(10_000) { session.viewportHistoryFor(1L, initial).focus() != null }
            block(session)
        }
    }

    @Test fun renameStaysOnBoardAndKeepsLiveState() = onBoard { session ->
        val state = session.stateFor(1L, initial)
        val navigation = session.viewportHistoryFor(1L, initial)
        compose.runOnUiThread {
            assertTrue(state.edit("first", "保存済み編集", com.thinkcanvas.canvas.TextKind.BODY,
                com.thinkcanvas.canvas.TextColor.INK))
            session.requestSave(1L, state.snapshot())
        }
        compose.waitUntil(10_000) { session.saveStateFor(1L, initial).value == BoardSaveState.Idle }
        val before = state.snapshot()
        val focus = navigation.focus()
        actions()
        compose.onNodeWithText("名前を変える").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("破棄する名前")
        val stale = checkNotNull(compose.onNodeWithText("保存").fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action)
        compose.onNodeWithText("キャンセル").performClick()
        actions()
        compose.onNodeWithText("名前を変える").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("  新しい名前  ")
        compose.runOnUiThread { stale() }
        compose.waitForIdle()
        assertEquals("元の名前", runBlocking { store.savedBoard(1L) }?.details?.name)
        compose.onNodeWithText("保存").performClick()
        awaitText("‹ 新しい名前")
        assertSame(state, session.stateFor(1L, initial))
        assertEquals(focus, navigation.focus())
        assertTrue(state.canUndo)
        assertEquals(before, state.snapshot())
        assertEquals("新しい名前", runBlocking { store.savedBoard(1L) }?.details?.name)
        assertEquals(before, runBlocking { store.savedBoard(1L) }?.snapshot)
        assertEquals("別のボード", runBlocking { store.savedBoard(2L) }?.details?.name)
        compose.onNodeWithContentDescription("ボード一覧を開く").performClick()
        awaitDescription("新しい名前、", substring = true)
    }

    @Test fun wholeBoardShareFromCanvasMatchesListPreviewAndPreservesContent() = onBoard { session ->
        val before = runBlocking { checkNotNull(store.savedBoard(1L)) }
        val navigation = session.viewportHistoryFor(1L, initial)
        val focus = navigation.focus()
        awaitDescription("手前の要素")
        val select = compose.onNodeWithContentDescription("手前の要素").fetchSemanticsNode()
            .config[SemanticsActions.CustomActions].first { it.label == "選択に追加" }
        compose.runOnUiThread { assertTrue(select.action()) }
        awaitDescription("選択範囲を画像で共有")
        actions()
        compose.onNodeWithText("画像で共有").performClick()
        val preview = "元の名前 の共有画像プレビュー"
        awaitDescription(preview)
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("コピー").fetchSemanticsNodes().singleOrNull()
                ?.config?.contains(SemanticsProperties.Disabled) == false
        }
        val image = compose.onNodeWithContentDescription(preview).captureToImage()
        assertTrue(image.width > 0 && image.height > 0)
        assertTrue(instrumentation.uiAutomation.performGlobalAction(
            android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
        awaitText("‹ 元の名前")
        awaitDescription("選択範囲を画像で共有")
        assertEquals(focus, navigation.focus())
        assertEquals(before, runBlocking { store.savedBoard(1L) })
        compose.onNodeWithContentDescription("ボード一覧を開く").performClick()
        awaitDescription("元の名前、", substring = true)
        compose.onNodeWithContentDescription("元の名前、", substring = true)
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
        compose.onNodeWithText("画像で共有").performClick()
        awaitDescription(preview)
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("コピー").fetchSemanticsNodes().singleOrNull()
                ?.config?.contains(SemanticsProperties.Disabled) == false
        }
        val fromList = compose.onNodeWithContentDescription(preview).captureToImage()
        assertEquals(image.width, fromList.width)
        assertEquals(image.height, fromList.height)
        assertTrue(image.asAndroidBitmap().sameAs(fromList.asAndroidBitmap()))
        assertEquals(before, runBlocking { store.savedBoard(1L) })
    }

    @Test fun pendingAndFailedSaveDisableBoardActions() = onBoard { session ->
        val pending = CompletableDeferred<Unit>()
        session.setSaveOperation { _, _ -> pending }
        compose.runOnUiThread {
            val state = session.stateFor(1L, initial)
            assertTrue(state.edit("first", "未保存", com.thinkcanvas.canvas.TextKind.BODY,
                com.thinkcanvas.canvas.TextColor.INK))
            session.requestSave(1L, state.snapshot())
        }
        compose.waitUntil(10_000) { session.saveStateFor(1L, initial).value is BoardSaveState.Running }
        compose.onNodeWithContentDescription("ボードの操作").assertIsNotEnabled()
        pending.completeExceptionally(IllegalStateException("test save failure"))
        compose.waitUntil(10_000) { session.saveStateFor(1L, initial).value is BoardSaveState.Failed }
        compose.onNodeWithContentDescription("ボードの操作").assertIsNotEnabled()
        assertEquals(initial, runBlocking { store.savedBoard(1L) }?.snapshot)
    }
}
