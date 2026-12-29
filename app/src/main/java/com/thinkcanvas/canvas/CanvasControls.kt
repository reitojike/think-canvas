package com.thinkcanvas.canvas

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import androidx.annotation.StringRes
import com.thinkcanvas.R
import com.thinkcanvas.theme.CanvasPalette

enum class SpatialTool(val icon: String, @StringRes val labelRes: Int) {
    NONE("＋", R.string.tool_close),
    LASSO("⌁", R.string.tool_lasso),
    REGION("▢", R.string.tool_region),
    ARROW("↗", R.string.tool_arrow),
    ELLIPSE("◯", R.string.tool_ellipse),
    RECTANGLE("□", R.string.tool_rectangle),
}

// Palette and launcher are measured separately so the launcher keeps its anchor
// and only the palette viewport scrolls within the space above it (Issue #107).
@Composable
fun SpatialToolPalette(enabled: Boolean, onSelect: (SpatialTool) -> Unit,
                       onAccessibleAction: (SpatialTool) -> Boolean,
                       onInkSelect: (InkKind) -> Unit, onImageAdd: (() -> Unit)?,
                       modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.End) {
        if (onImageAdd != null) {
            val imageAddLabel = stringResource(R.string.tool_image_add)
            ToolRow(imageAddLabel) {
                ToolButton("▧", imageAddLabel, enabled, onClick = onImageAdd)
            }
        }
        val penLabel = stringResource(R.string.tool_pen)
        ToolRow(penLabel) { ToolButton("✎", penLabel, enabled, onClick = { onInkSelect(InkKind.PEN) }) }
        val markerLabel = stringResource(R.string.tool_marker)
        ToolRow(markerLabel) { ToolButton("▰", markerLabel, enabled, onClick = { onInkSelect(InkKind.MARKER) }) }
        listOf(SpatialTool.LASSO, SpatialTool.REGION, SpatialTool.ARROW,
            SpatialTool.ELLIPSE, SpatialTool.RECTANGLE).forEach { item ->
            val label = stringResource(item.labelRes)
            ToolRow(label) {
                ToolButton(item.icon, label, enabled,
                    actionLabel = if (item == SpatialTool.LASSO) stringResource(R.string.tool_lasso_action)
                        else stringResource(R.string.tool_create_at_center, label),
                    onAccessibleAction = { onAccessibleAction(item) }) { onSelect(item) }
            }
        }
    }
}

@Composable
fun SpatialToolLauncher(tool: SpatialTool, expanded: Boolean, enabled: Boolean, onExpand: () -> Unit,
                        modifier: Modifier = Modifier) {
    Box(modifier) {
        ToolButton(if (tool == SpatialTool.NONE) "+" else tool.icon,
            when {
                tool != SpatialTool.NONE -> "${stringResource(tool.labelRes)}${stringResource(R.string.tool_close)}"
                expanded -> stringResource(R.string.tool_palette_close)
                else -> stringResource(R.string.tool_open)
            }, enabled,
            dark = true, onClick = onExpand)
    }
}

// The 48dp button is measured before the label, so large fonts wrap the label instead.
@Composable
private fun ToolRow(label: String, button: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = Color.White, fontSize = 12.sp,
            modifier = Modifier.weight(1f, fill = false)
                .background(CanvasPalette.Ink, RoundedCornerShape(5.dp))
                .padding(horizontal = 8.dp, vertical = 5.dp))
        button()
    }
}

@Composable
private fun ToolButton(icon: String, label: String, enabled: Boolean,
                       dark: Boolean = false, actionLabel: String? = null,
                       onAccessibleAction: (() -> Boolean)? = null, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).background(if (dark) CanvasPalette.Ink else Color.White, CircleShape)
        .clickable(enabled = enabled, onClick = onClick)
        .semantics {
            contentDescription = label
            if (enabled && actionLabel != null && onAccessibleAction != null)
                customActions = listOf(CustomAccessibilityAction(actionLabel) { onAccessibleAction() })
        }, contentAlignment = Alignment.Center) {
        Text(icon, fontSize = 23.sp, color = if (dark) Color.White else CanvasPalette.Ink)
    }
}

@Composable
fun Guidance(text: String) {
    Box(Modifier.background(CanvasPalette.Ink, RoundedCornerShape(20.dp))
        .padding(horizontal = 15.dp, vertical = 9.dp)) {
        Text(text, color = Color.White, fontSize = 12.sp)
    }
}
