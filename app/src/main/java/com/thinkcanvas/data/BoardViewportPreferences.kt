package com.thinkcanvas.data

import android.content.SharedPreferences
import com.thinkcanvas.canvas.ViewportFocus

/** UI-only state. All three values are written in one preferences edit. */
internal class BoardViewportPreferences(private val preferences: SharedPreferences) {
    fun read(boardId: Long): ViewportFocus? = try {
        ViewportFocus(
            preferences.getFloat(key(boardId, "centerX"), Float.NaN),
            preferences.getFloat(key(boardId, "centerY"), Float.NaN),
            preferences.getFloat(key(boardId, "scale"), Float.NaN),
        ).takeIf { it.valid() }
    } catch (_: ClassCastException) { null }

    fun write(boardId: Long, focus: ViewportFocus) {
        if (!focus.valid() || read(boardId) == focus) return
        preferences.edit()
            .putFloat(key(boardId, "centerX"), focus.centerX)
            .putFloat(key(boardId, "centerY"), focus.centerY)
            .putFloat(key(boardId, "scale"), focus.scale)
            .apply()
    }

    fun remove(boardId: Long, editor: SharedPreferences.Editor) {
        editor.remove(key(boardId, "centerX"))
            .remove(key(boardId, "centerY"))
            .remove(key(boardId, "scale"))
    }

    private fun key(boardId: Long, field: String) = "viewport.$boardId.$field"
}
