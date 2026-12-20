package com.thinkcanvas.board

import com.thinkcanvas.canvas.BoardSnapshot
import com.thinkcanvas.canvas.ImageElement
import com.thinkcanvas.canvas.ShapeElement
import com.thinkcanvas.canvas.ShapeKind
import com.thinkcanvas.canvas.TextElement
import com.thinkcanvas.data.BoardRow
import com.thinkcanvas.data.StoredBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardSearchTest {
    private val untitled = "無題のボード"

    private fun board(id: Long, name: String, snapshot: BoardSnapshot = BoardSnapshot()) =
        StoredBoard(BoardRow(id = id, name = name, updatedAt = 1_000L - id), snapshot)

    private fun text(value: String) = TextElement(text = value, x = 0f, y = 0f)

    private fun shape(kind: ShapeKind, name: String) =
        ShapeElement(kind = kind, x = 0f, y = 0f, width = 100f, height = 80f, name = name)

    private val boards = listOf(
        board(3, "企画メモ"),
        board(2, "週次", BoardSnapshot(texts = listOf(text("Release Plan の確認")))),
        board(1, "", BoardSnapshot(shapes = listOf(shape(ShapeKind.REGION, "Ideas")))),
    )

    @Test fun matchesBoardNameTextAndRegionNameIgnoringCase() {
        assertEquals(listOf(3L), boards.searchBoards("企画", untitled).map { it.details.id })
        assertEquals(listOf(2L), boards.searchBoards("release plan", untitled).map { it.details.id })
        assertEquals(listOf(1L), boards.searchBoards("IDEAS", untitled).map { it.details.id })
    }

    @Test fun keepsListOrderInsteadOfRankingMatches() {
        val ordered = listOf(
            board(5, "後で見る", BoardSnapshot(texts = listOf(text("案")))),
            board(4, "案の一覧"),
            board(6, "別件", BoardSnapshot(shapes = listOf(shape(ShapeKind.REGION, "案")))),
        )
        assertEquals(listOf(5L, 4L, 6L), ordered.searchBoards("案", untitled).map { it.details.id })
    }

    @Test fun blankQueryReturnsEveryBoardInOriginalOrder() {
        assertEquals(boards, boards.searchBoards("", untitled))
        assertEquals(boards, boards.searchBoards("   ", untitled))
    }

    @Test fun trimsQueryLikeInBoardSearch() {
        assertEquals(listOf(3L), boards.searchBoards("  企画  ", untitled).map { it.details.id })
    }

    @Test fun blankBoardNameMatchesDisplayedUntitledName() {
        assertEquals(listOf(1L), boards.searchBoards("無題", untitled).map { it.details.id })
    }

    @Test fun ignoresNamesOfNonRegionShapesAndImageAltText() {
        val others = listOf(
            board(7, "a", BoardSnapshot(shapes = listOf(shape(ShapeKind.RECTANGLE, "隠れ名")))),
            board(8, "b", BoardSnapshot(images = listOf(ImageElement(
                assetId = "8c0a9b01-94fd-404c-944d-62c1249b4d01", x = 0f, y = 0f,
                width = 10f, height = 10f, intrinsicWidth = 10, intrinsicHeight = 10,
                altText = "隠れ名")))),
        )
        assertTrue(others.searchBoards("隠れ名", untitled).isEmpty())
    }

    @Test fun noMatchReturnsEmpty() {
        assertTrue(boards.searchBoards("存在しない語", untitled).isEmpty())
    }
}
