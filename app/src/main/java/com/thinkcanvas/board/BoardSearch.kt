package com.thinkcanvas.board

import com.thinkcanvas.canvas.searchCanvas
import com.thinkcanvas.data.StoredBoard

/**
 * ボード一覧の横断検索。ボード名、文字の内容、囲み名を大文字小文字を区別せずに照合する。
 * 文字と囲み名の照合はボード内検索 [searchCanvas] と同じ規則を使い（画像の代替テキストは除外）、
 * 結果は入力の順（一覧の最終編集順）を保つ。名前が空のボードは一覧に表示する名前
 * [untitledName] で照合する。
 */
fun List<StoredBoard>.searchBoards(query: String, untitledName: String): List<StoredBoard> {
    val term = query.trim()
    if (term.isEmpty()) return this
    return filter { board ->
        board.details.name.ifBlank { untitledName }.contains(term, ignoreCase = true) ||
            board.snapshot.searchCanvas(term, includeImages = false).isNotEmpty()
    }
}
