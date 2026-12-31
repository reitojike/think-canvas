package com.thinkcanvas.share

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.content.FileProvider
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.thinkcanvas.BoardSaveState
import com.thinkcanvas.BoardSessionViewModel
import com.thinkcanvas.MainActivity
import com.thinkcanvas.canvas.BoardSnapshot
import com.thinkcanvas.canvas.Draft
import com.thinkcanvas.canvas.TextElement
import com.thinkcanvas.data.BoardRow
import com.thinkcanvas.data.CanvasDatabase
import com.thinkcanvas.data.CanvasStore
import com.thinkcanvas.data.ImageElementRow
import com.thinkcanvas.data.ShareImportReceiptRow
import com.thinkcanvas.data.TextElementRow
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** MainActivity receives a synthetic FileProvider URI; no personal image or actual share sheet is needed. */
@RunWith(AndroidJUnit4::class)
class ShareImageImportInteractionTest {
    @get:org.junit.Rule(order = Int.MIN_VALUE)
    val failureWatcher = com.thinkcanvas.FailureWatcher()

    @get:Rule val composeRule = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val note = TextElement(id = "share-image-baseline", text = "保存済みの考え", x = 140f, y = 210f)

    private fun withImageSource(valid: Boolean = true, block: (Uri, File) -> Unit) {
        val directory = File(context.cacheDir, "board-images")
        check(directory.isDirectory || directory.mkdirs())
        val file = File.createTempFile("share-test-", ".png", directory)
        try {
            if (valid) {
                val bitmap = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(android.graphics.Color.RED)
                    file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { bitmap.recycle() }
            } else file.writeText("not an image")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.share", file)
            block(uri, file)
        } finally { file.delete() }
    }

    private fun imageIntent(uri: Uri) = Intent(context, MainActivity::class.java)
        .setAction(Intent.ACTION_SEND).setType("image/png")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .apply { clipData = ClipData.newRawUri("synthetic share", uri) }
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    private inner class Harness(val scenario: ActivityScenario<MainActivity>, val database: CanvasDatabase) {
        val sessions: BoardSessionViewModel = run {
            lateinit var result: BoardSessionViewModel
            scenario.onActivity { result = ViewModelProvider(it)[BoardSessionViewModel::class.java] }
            result
        }
        val board get() = sessions.stateFor(1L, BoardSnapshot())
        fun imports(): ShareImportViewModel {
            lateinit var result: ShareImportViewModel
            scenario.onActivity { result = ViewModelProvider(it)[ShareImportViewModel::class.java] }
            return result
        }
        fun rows(boardId: Long = 1) = runBlocking { database.canvasDao().elements(boardId) }
        fun imageRows(boardId: Long = 1): List<ImageElementRow> = runBlocking { database.canvasDao().images(boardId) }

        fun sendWarm(intent: Intent) {
            val delivered = AtomicBoolean(false)
            val listener = Consumer<Intent> { delivered.set(true) }
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it; it.addOnNewIntentListener(listener) }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            try {
                instrumentation.runOnMainSync { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                composeRule.waitUntil(10_000) {
                    var resumed = false
                    scenario.onActivity { resumed = it.lifecycle.currentState == Lifecycle.State.RESUMED }
                    delivered.get() && resumed
                }
            } finally {
                instrumentation.runOnMainSync { activity.removeOnNewIntentListener(listener) }
            }
        }

        fun awaitImagePreview(name: String = "一つ目") {
            composeRule.waitUntil(10_000) {
                composeRule.onAllNodesWithContentDescription("共有画像のプレビュー")
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            composeRule.onNodeWithContentDescription("共有画像のプレビュー").performScrollTo().assertIsDisplayed()
            awaitText("取り込み先: $name")
            awaitPhase(ShareImportPhase.PREVIEW)
            composeRule.onNodeWithText("取り込む").assertIsEnabled()
        }

        fun awaitPicker() {
            awaitText("取り込み先を選択")
            awaitPhase(ShareImportPhase.PICKER)
        }

        fun awaitPhase(phase: ShareImportPhase) {
            composeRule.waitUntil(10_000) {
                val state = imports().state
                state.phase == phase && !state.writing
            }
            composeRule.waitForIdle()
        }

        fun awaitEmpty() = awaitPhase(ShareImportPhase.EMPTY)
        fun confirm() { composeRule.onNodeWithText("取り込む").performClick() }

        fun assertImageDeferred() {
            assertEquals(ShareImportPhase.DEFERRED, imports().state.phase)
            assertTrue(imageRows().isEmpty())
            assertTrue(composeRule.onAllNodesWithText("取り込む").fetchSemanticsNodes().isEmpty())
        }
    }

    private fun awaitText(text: String) {
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithText(text)
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun withBoards(launchIntent: Intent = Intent(context, MainActivity::class.java),
                           block: Harness.() -> Unit) {
        runBlocking { CanvasStore.get(context).boards() }
        com.thinkcanvas.data.resetFixtureViewports(context)
        val database = CanvasDatabase.open(context)
        try {
            runBlocking {
                val dao = database.canvasDao()
                dao.boards().forEach { dao.deleteBoard(it.id) }
                dao.putBoard(BoardRow(1, "一つ目", 1))
                dao.putBoard(BoardRow(2, "二つ目", 2))
                dao.replaceAll(1, listOf(TextElementRow.fromModel(1, note)), emptyList(), emptyList())
            }
            val settings = context.getSharedPreferences("thinkcanvas.settings", Context.MODE_PRIVATE).edit()
                .putBoolean("initialized", true).putBoolean("guideDismissed", true).putLong("lastOpenedBoardId", 1)
            assertTrue(settings.commit())
            ActivityScenario.launch<MainActivity>(launchIntent).use { scenario -> Harness(scenario, database).block() }
        } finally { database.close() }
    }

    @Test fun sharedImagePreviewDestinationAndReceiptSurviveRecreation() = withImageSource { uri, file ->
        withBoards(launchIntent = imageIntent(uri)) {
            awaitImagePreview()
            assertTrue(imageRows().isEmpty()); assertTrue(imageRows(2).isEmpty())
            val request = checkNotNull(imports().state.request)
            assertTrue(file.delete()) // The private validated asset, not the temporary grant, must survive.
            val owner = imports()
            // A detached Compose clickable cannot be invoked; exercise the same request guard as its UI callback.
            fun staleConfirm() = scenario.onActivity { assertFalse(owner.confirm(request)) }
            composeRule.onNodeWithText("取り込み先を変更").performScrollTo().performClick()
            awaitPicker()
            staleConfirm()
            assertEquals(ShareImportPhase.PICKER, imports().state.phase)
            assertTrue(imageRows().isEmpty()); assertTrue(imageRows(2).isEmpty())
            composeRule.onNodeWithText("二つ目").performScrollTo().performClick()
            awaitImagePreview("二つ目")
            staleConfirm()
            assertEquals(ShareImportPhase.PREVIEW, imports().state.phase)
            assertEquals(2L, imports().state.request?.destinationId)
            assertTrue(imageRows().isEmpty()); assertTrue(imageRows(2).isEmpty())
            scenario.recreate()
            awaitImagePreview("二つ目")
            assertEquals(request.requestId, imports().state.request?.requestId)
            var saves = 0
            scenario.onActivity { sessions.setShareSaveOperation { id, snapshot, receipt ->
                saves++; CanvasStore.get(context).saveShare(id, snapshot, receipt)
            } }
            confirm(); awaitEmpty()
            val saved = imageRows(2).single().toModel()
            assertEquals(request.elementId, saved.id)
            assertEquals(8, saved.intrinsicWidth); assertEquals(4, saved.intrinsicHeight)
            assertEquals(2f, saved.width / saved.height, .001f)
            assertTrue(imageRows().isEmpty())
            assertEquals(listOf(note), rows().map { it.toModel() })
            assertTrue(rows(2).isEmpty())
            val receipt = runBlocking { database.canvasDao().shareReceipt(request.requestId) }
            assertEquals(ShareImportReceiptRow(request.requestId, 2L, saved.id), receipt)
            assertEquals(1, saves)
            scenario.recreate(); awaitEmpty()
            assertEquals(saved, imageRows(2).single().toModel())
            val target = sessions.stateFor(2, BoardSnapshot())
            assertTrue(target.canUndo)
            composeRule.onNodeWithContentDescription("戻す").performClick()
            composeRule.waitUntil(10_000) { imageRows(2).isEmpty() }
            assertFalse(target.canUndo); assertTrue(target.canRedo)
            assertEquals(receipt, runBlocking { database.canvasDao().shareReceipt(request.requestId) })
            // Simulate the durable receipt / UI completion gap even after Undo removed the element.
            val checkpoint = ShareImportCheckpoint(File(context.filesDir, "share-import"), imports().taskToken)
            runBlocking {
                CanvasStore.get(context).writeShareCheckpoint(checkpoint,
                    request.copy(destinationId = 2L, imageElement = saved))
            }
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate(); awaitEmpty()
            assertTrue(imageRows(2).isEmpty())
            assertEquals(receipt, runBlocking { database.canvasDao().shareReceipt(request.requestId) })
        }
    }

    @Test fun sharedImageDefersUntilEditAndSaveComplete() = withImageSource { uri, _ ->
        withBoards {
            awaitText("‹ 一つ目")
            val editor = sessions.textEditorFor(1, BoardSnapshot())
            scenario.onActivity { editor.draft.value = Draft(null, 60f, 100f, "画像共有の前の編集中") }
            composeRule.waitUntil(10_000) {
                composeRule.onAllNodesWithContentDescription("完了")
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            sendWarm(imageIntent(uri))
            composeRule.waitUntil(10_000) {
                val state = imports().state
                state.phase == ShareImportPhase.DEFERRED && !state.writing
            }
            assertEquals("画像共有の前の編集中", editor.draft.value?.text)
            assertImageDeferred()
            val gate = CompletableDeferred<Unit>()
            scenario.onActivity { sessions.setSaveOperation { _, _ -> gate } }
            try {
                composeRule.onNodeWithContentDescription("完了").performClick()
                composeRule.waitUntil(10_000) {
                    sessions.saveStateFor(1, BoardSnapshot()).value is BoardSaveState.Running
                }
                assertImageDeferred()
                gate.completeExceptionally(IllegalStateException("synthetic first save failure"))
                composeRule.waitUntil(10_000) {
                    sessions.saveStateFor(1, BoardSnapshot()).value is BoardSaveState.Failed
                }
                awaitText("再試行")
                assertImageDeferred()
                assertEquals(listOf(note), rows().map { it.toModel() })
                scenario.onActivity { sessions.setSaveOperation { id, snapshot ->
                    CanvasStore.get(context).save(id, snapshot)
                } }
                composeRule.onNodeWithText("再試行").performSemanticsAction(SemanticsActions.OnClick) { click ->
                    composeRule.runOnUiThread { assertTrue(click()) }
                }
                awaitImagePreview()
                confirm(); awaitEmpty()
                assertEquals(1, imageRows().size)
                assertEquals(2, rows().size)
            } finally { gate.cancel() }
        }
    }

    @Test fun invalidImageAndMultipleShareDoNotImport() = withImageSource(valid = false) { forged, _ ->
        withImageSource { valid, _ ->
            withBoards {
                awaitText("‹ 一つ目")
                sendWarm(imageIntent(forged))
                awaitEmpty()
                val multiple = imageIntent(valid).setAction(Intent.ACTION_SEND_MULTIPLE)
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(valid, forged))
                sendWarm(multiple)
                awaitEmpty()
                assertTrue(imageRows().isEmpty()); assertTrue(imageRows(2).isEmpty())
                assertEquals(listOf(note), rows().map { it.toModel() })
                assertFalse(board.canUndo)
                assertTrue(composeRule.onAllNodesWithText("取り込む").fetchSemanticsNodes().isEmpty())
            }
        }
    }

}
