package com.thinkcanvas.board

import androidx.compose.ui.unit.IntSize
import com.thinkcanvas.canvas.BoardSnapshot
import com.thinkcanvas.canvas.ImageElement
import org.junit.Assert.assertEquals
import org.junit.Test

class ThumbnailCacheTest {
    @Test
    fun loadedImageReplacesPlaceholderAndOnlyMatchingFramesAreReused() {
        val image = ImageElement(assetId = "8c0a9b01-94fd-404c-944d-62c1249b4d01",
            x = 0f, y = 0f, width = 100f, height = 50f,
            intrinsicWidth = 200, intrinsicHeight = 100)
        val board = BoardSnapshot(images = listOf(image))
        val size = IntSize(200, 100)
        val cache = ThumbnailCache<String>()
        var decoded: String? = null
        var draws = 0
        fun preview(snapshot: BoardSnapshot, dimensions: IntSize, density: Float, revision: Long) =
            cache.frame(snapshot, dimensions, density, revision) {
                draws++
                if (snapshot.images.isEmpty()) "空" else decoded ?: "読み込み中"
            }

        assertEquals("読み込み中", preview(board, size, 1f, 0))
        assertEquals("読み込み中", preview(board.copy(), size, 1f, 0))
        assertEquals(1, draws)
        decoded = "写真"
        assertEquals("写真", preview(board, size, 1f, 1))
        assertEquals("写真", preview(board, size, 1f, 1))
        assertEquals(2, draws)
        val larger = IntSize(400, 200)
        preview(board, larger, 1f, 1)
        preview(board, larger, 2f, 1)
        assertEquals("空", preview(BoardSnapshot(), larger, 2f, 1))
        assertEquals(5, draws)
    }
}
