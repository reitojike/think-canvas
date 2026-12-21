package com.thinkcanvas.board

import com.thinkcanvas.canvas.ArrowElement
import com.thinkcanvas.canvas.ArrowEnd
import com.thinkcanvas.canvas.BoardSnapshot
import com.thinkcanvas.canvas.InkElement
import com.thinkcanvas.canvas.InkInputType
import com.thinkcanvas.canvas.InkKind
import com.thinkcanvas.canvas.InkPoint
import com.thinkcanvas.canvas.InkStroke
import com.thinkcanvas.canvas.ShapeElement
import com.thinkcanvas.canvas.ShapeKind
import com.thinkcanvas.canvas.TextElement
import androidx.compose.material3.SnackbarHostState
import com.thinkcanvas.canvas.ImageElement
import com.thinkcanvas.data.BoardRow
import com.thinkcanvas.data.StoredBoard
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardDeletionTest {
    @Test fun undoRestoresAllContentAndOrder() = runBlocking {
        val text = TextElement(id = "text", text = "考え", x = -12f, y = 44f)
        val shape = ShapeElement(id = "shape", kind = ShapeKind.REGION,
            x = 2f, y = 5f, width = 220f, height = 130f, name = "まとまり")
        val arrow = ArrowElement(id = "arrow", from = ArrowEnd.Attached("text", .2f, .8f),
            to = ArrowEnd.Attached("shape", .5f, .5f), bend = 14f)
        val stroke = InkStroke(id = "stroke", startedAt = 0, endedAt = 1,
            inputType = InkInputType.STYLUS,
            points = listOf(InkPoint(10f, 20f, 0), InkPoint(20f, 30f, 1)))
        val ink = InkElement(id = "ink", kind = InkKind.MARKER, strokes = listOf(stroke))
        val image = ImageElement(assetId = "8c0a9b01-94fd-404c-944d-62c1249b4d01",
            x = 0f, y = 0f, width = 10f, height = 10f, intrinsicWidth = 10, intrinsicHeight = 10)
        val snapshot = BoardSnapshot(listOf(text), listOf(shape), listOf(arrow), listOf(ink), listOf(image))
        val target = StoredBoard(BoardRow(1, "消す", 20), snapshot)
        val other = StoredBoard(BoardRow(2, "残す", 10), BoardSnapshot())
        val boards = mutableListOf(target, other)
        val host = SnackbarHostState()
        val deletion = launch(start = CoroutineStart.UNDISPATCHED) {
            host.resolveBoardDeletion(1, "削除", "元に戻す") { id -> boards.removeAll { it.details.id == id } }
        }
        assertEquals(listOf(other), boards.excludingPendingDeletion(1))
        assertEquals(emptyList<StoredBoard>(), boards.excludingPendingDeletion(1).searchBoards("考え", "無題"))
        checkNotNull(host.currentSnackbarData).performAction()
        deletion.join()
        assertEquals(listOf(target, other), boards.excludingPendingDeletion(null))
    }

    @Test fun dismissalCommitsOnlyTheSelectedBoardOnce() = runBlocking {
        val deleted = mutableListOf<Long>()
        val host = SnackbarHostState()
        val deletion = launch(start = CoroutineStart.UNDISPATCHED) {
            host.resolveBoardDeletion(42, "削除", "元に戻す") { deleted.add(it) }
        }
        assertEquals(emptyList<Long>(), deleted)
        checkNotNull(host.currentSnackbarData).dismiss()
        deletion.join()
        assertEquals(listOf(42L), deleted)
    }

    @Test fun restoredPendingDeletionOfAlreadyDeletedBoardIsCleared() = runBlocking {
        val deleted = mutableListOf<Long>()
        val host = SnackbarHostState()
        val remaining = listOf(StoredBoard(BoardRow(2, "残す", 10), BoardSnapshot()))
        val deletion = launch(start = CoroutineStart.UNDISPATCHED) {
            host.resolvePendingBoardDeletion(42, remaining, "削除", "元に戻す") { deleted.add(it) }
        }
        assertNull(host.currentSnackbarData)
        assertTrue(deletion.isCompleted)
        deletion.join()
        assertEquals(emptyList<Long>(), deleted)
    }

    @Test fun restoredPendingDeletionOfExistingBoardResumesSnackbar() = runBlocking {
        val deleted = mutableListOf<Long>()
        val host = SnackbarHostState()
        val target = StoredBoard(BoardRow(42, "消す", 20), BoardSnapshot())
        val other = StoredBoard(BoardRow(2, "残す", 10), BoardSnapshot())
        val deletion = launch(start = CoroutineStart.UNDISPATCHED) {
            host.resolvePendingBoardDeletion(42, listOf(target, other), "削除", "元に戻す") { deleted.add(it) }
        }
        assertEquals("元に戻す", checkNotNull(host.currentSnackbarData).visuals.actionLabel)
        assertEquals(emptyList<Long>(), deleted)
        checkNotNull(host.currentSnackbarData).dismiss()
        deletion.join()
        assertEquals(listOf(42L), deleted)
    }
}
