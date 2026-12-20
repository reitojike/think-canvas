package com.thinkcanvas.canvas

import android.content.res.Resources
import com.thinkcanvas.R

internal fun selectionTapLabel(
    strings: Resources,
    id: String,
    selectedIds: Set<String>,
    singleLabel: String = strings.getString(R.string.select),
): String = when {
    selectedIds.size <= 1 -> singleLabel
    id in selectedIds -> strings.getString(R.string.canvas_remove_from_selection)
    else -> strings.getString(R.string.canvas_add_to_selection)
}
