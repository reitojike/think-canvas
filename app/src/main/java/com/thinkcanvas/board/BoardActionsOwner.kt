package com.thinkcanvas.board

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class BoardActionsRequest(val boardId: Long)

/** A dialog instance owns one request, even if the same board's dialog is opened again. */
internal class BoardActionsOwner {
    var current by mutableStateOf<BoardActionsRequest?>(null)
        private set

    fun open(boardId: Long) {
        if (current == null) current = BoardActionsRequest(boardId)
    }

    fun retire(request: BoardActionsRequest): Boolean {
        if (current !== request) return false
        current = null
        return true
    }
}
