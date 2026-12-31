package com.thinkcanvas.canvas

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.thinkcanvas.BoardSaveState
import com.thinkcanvas.BoardSessionViewModel
import com.thinkcanvas.MainActivity
import com.thinkcanvas.data.BoardRow
import com.thinkcanvas.data.CanvasDatabase
import com.thinkcanvas.data.CanvasStore
import com.thinkcanvas.data.StoredBoard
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ViewportPersistenceInteractionTest {
    @get:org.junit.Rule(order = Int.MIN_VALUE)
    val failureWatcher = com.thinkcanvas.FailureWatcher()

    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store get() = CanvasStore.get(context)
    private val initial = BoardSnapshot(texts = listOf(
        TextElement(id = "viewport-first", text = "視点の検証", x = 150f, y = 240f),
        TextElement(id = "viewport-second", text = "別の位置", x = 1100f, y = 1700f),
    ))

    private fun seed() = runBlocking {
        store.boards() // Ensure the prior fixture's store operations have drained.
        val database = CanvasDatabase.open(context)
        try {
            val dao = database.canvasDao()
            dao.boards().forEach { dao.deleteBoard(it.id) }
            dao.putBoard(BoardRow(1L, "視点の最初のボード"))
            dao.replaceAll(1L, initial.texts.map { TextElementRow.fromModel(1L, it) }, emptyList(), emptyList())
        } finally { database.close() }
        showBoardOneAtStartup(context)
    }

    private fun saved() = runBlocking { checkNotNull(store.savedBoard(1L)) }

    private fun awaitCanvas() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription("キャンバス")
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
    }

    private fun <T> withActivity(block: Harness.() -> T): T =
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            awaitCanvas()
            lateinit var harness: Harness
            scenario.onActivity {
                harness = Harness(scenario, ViewModelProvider(it)[BoardSessionViewModel::class.java])
            }
            compose.waitUntil(10_000) { harness.navigation.focus() != null }
            compose.waitForIdle()
            harness.block()
        }

    private inner class Harness(val scenario: ActivityScenario<MainActivity>, val owner: BoardSessionViewModel) {
        val navigation = owner.viewportHistoryFor(1L, initial)
        val saves = AtomicInteger()

        init {
            owner.setSaveOperation { id, snapshot ->
                saves.incrementAndGet()
                store.save(id, snapshot)
            }
        }

        fun click(label: String, substring: Boolean = false) {
            compose.waitUntil(10_000) {
                compose.onAllNodesWithContentDescription(label, substring = substring)
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            compose.onNodeWithContentDescription(label, substring = substring).performClick()
            compose.waitForIdle()
        }

        private fun event(action: Int, point: Offset, downTime: Long) {
            val origin = IntArray(2)
            scenario.onActivity { it.window.decorView.getLocationOnScreen(origin) }
            val pointer = MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
            val coordinates = MotionEvent.PointerCoords().apply {
                x = point.x + origin[0]
                y = point.y + origin[1]
                pressure = 1f
                size = 1f
            }
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1,
                arrayOf(pointer), arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
            finally { event.recycle() }
        }

        fun pan(whileDown: (() -> Unit)? = null) {
            val canvas = compose.onNodeWithContentDescription("キャンバス").fetchSemanticsNode().boundsInWindow
            val start = Offset(canvas.left + canvas.width * .2f, canvas.top + canvas.height * .72f)
            val end = start + Offset(100f, 30f)
            val time = SystemClock.uptimeMillis()
            event(MotionEvent.ACTION_DOWN, start, time)
            try {
                event(MotionEvent.ACTION_MOVE, end, time)
                if (whileDown == null) Thread.sleep(180L) else whileDown()
            } finally { event(MotionEvent.ACTION_UP, end, time) }
            compose.waitForIdle()
        }

        fun unchanged(before: StoredBoard) {
            val board = owner.stateFor(1L, initial)
            assertEquals(initial, board.snapshot())
            assertEquals(before, saved())
            assertEquals(0, saves.get())
            assertFalse(board.canUndo)
            assertFalse(board.canRedo)
            assertEquals(BoardSaveState.Idle, owner.saveStateFor(1L, initial).value)
        }
    }

    private fun sameFocus(expected: ViewportFocus?, actual: ViewportFocus?) {
        val a = checkNotNull(expected)
        val b = checkNotNull(actual)
        assertEquals(a.centerX, b.centerX, 3f)
        assertEquals(a.centerY, b.centerY, 3f)
        assertEquals(a.scale, b.scale, .005f)
    }

    @Test fun lastViewportRestoresInFreshActivityAndFitDoesNotChangeContent() {
        seed()
        val before = saved()
        lateinit var previousOwner: BoardSessionViewModel
        lateinit var fit: ViewportFocus
        lateinit var last: ViewportFocus
        withActivity {
            previousOwner = owner
            fit = checkNotNull(navigation.focus())
            compose.waitUntil(10_000) { store.viewportPreferences.read(1L) == fit }
            pan {
                compose.waitUntil(5_000) { navigation.focus() != fit }
                Thread.sleep(500L) // Longer than debounce, but the gesture is still active.
                assertEquals(fit, store.viewportPreferences.read(1L))
            }
            click("倍率を切り替える、", substring = true)
            val moved = checkNotNull(navigation.focus())
            assertTrue(fit != moved)
            assertTrue(navigation.canBack)
            // A completed navigation is debounced and saved without leaving the board.
            compose.waitUntil(10_000) { store.viewportPreferences.read(1L) == moved }
            pan()
            last = checkNotNull(navigation.focus())
            scenario.moveToState(Lifecycle.State.CREATED)
            sameFocus(last, store.viewportPreferences.read(1L))
            unchanged(before)
        }
        withActivity {
            assertNotSame(previousOwner, owner)
            sameFocus(last, navigation.focus())
            assertFalse(navigation.canBack)
            assertFalse(navigation.canForward)
            click("全体へフィット")
            sameFocus(fit, navigation.focus())
            assertTrue(navigation.canBack)
            unchanged(before)
        }
    }

    @Test fun missingOrInvalidSavedViewUsesInitialFit() {
        seed()
        val expected = withActivity { navigation.focus() }
        val prefs = context.getSharedPreferences("thinkcanvas.settings", Context.MODE_PRIVATE)
        for (invalidScale in listOf("broken", "0.1", "NaN", "3.1")) {
            seed()
            val before = saved()
            val edit = prefs.edit().putFloat("viewport.1.centerX", -2800f)
                .putFloat("viewport.1.centerY", 3500f)
            if (invalidScale == "broken") edit.putString("viewport.1.scale", invalidScale)
            else edit.putFloat("viewport.1.scale", invalidScale.toFloat())
            assertTrue(edit.commit())
            withActivity {
                sameFocus(expected, navigation.focus())
                assertFalse(navigation.canBack)
                assertFalse(navigation.canForward)
                unchanged(before)
            }
        }
    }

    @Test fun boardSwitchAndDeletionKeepViewportRecordsIndependent() {
        seed()
        val before = saved()
        withActivity {
            val second = runBlocking { store.create("視点の別ボード") }
            val secondView = ViewportFocus(-200f, 330f, 1.5f)
            store.viewportPreferences.write(second.details.id, secondView)
            try {
                pan()
                val firstView = navigation.focus()
                click("ボード一覧を開く")
                click("視点の別ボード、", substring = true)
                awaitCanvas()
                val secondNavigation = owner.viewportHistoryFor(second.details.id, second.snapshot)
                compose.waitUntil(10_000) { secondNavigation.focus() != null }
                sameFocus(secondView, secondNavigation.focus())
                sameFocus(firstView, store.viewportPreferences.read(1L))

                click("ボード一覧を開く")
                click("視点の最初のボード、", substring = true)
                awaitCanvas()
                sameFocus(firstView, navigation.focus())
                assertTrue(navigation.canBack)
                unchanged(before)
                assertTrue(runBlocking { store.delete(second.details.id) })
                assertNull(store.viewportPreferences.read(second.details.id))
                sameFocus(firstView, store.viewportPreferences.read(1L))
            } finally {
                runBlocking { if (store.savedBoard(second.details.id) != null) store.delete(second.details.id) }
            }
        }
    }
}
