package com.thinkcanvas.canvas

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.thinkcanvas.R
import com.thinkcanvas.theme.CanvasPalette.Ink as ink
import com.thinkcanvas.theme.CanvasPalette.Muted as muted
import com.thinkcanvas.theme.CanvasPalette.Outline as outline
import com.thinkcanvas.theme.CanvasPalette.Vermilion as vermilion

private const val VIEW_HISTORY_PILL_RADIUS_DP = 24f
private const val ZOOM_PILL_RADIUS_DP = 16f

// Launcher, viewport-history slot and zoom stay in one measured stack so opening the
// palette or a change in history availability never moves the launcher (Issue #107).
@Composable
internal fun BoxScope.CanvasEndChrome(
    paletteTop: Dp,
    tools: (@Composable ColumnScope.() -> Unit)?,
    history: (@Composable () -> Unit)?,
    zoom: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier.align(Alignment.BottomEnd).padding(top = paletteTop, end = 16.dp, bottom = 22.dp),
        horizontalAlignment = Alignment.End,
    ) {
        tools?.invoke(this)
        Spacer(Modifier.height(8.dp))
        // The slot keeps its space while history is unavailable, without a hidden hit target.
        Box(Modifier.height(48.dp), contentAlignment = Alignment.CenterEnd) { history?.invoke() }
        Spacer(Modifier.height(4.dp))
        zoom()
    }
}

@Composable
internal fun CanvasViewHistoryControl(
    canBack: Boolean,
    canForward: Boolean,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onBounds: (LayoutCoordinates) -> Unit,
) {
    val backLabel = stringResource(R.string.canvas_view_back)
    val forwardLabel = stringResource(R.string.canvas_view_forward)
    Row(
        modifier = Modifier.background(Color.White, RoundedCornerShape(24.dp))
            .pillBorder(VIEW_HISTORY_PILL_RADIUS_DP)
            .onGloballyPositioned { onBounds(it) },
    ) {
        IconButton(onClick = onBack, enabled = canBack,
            modifier = Modifier.size(48.dp).semantics { contentDescription = backLabel }) {
            Text("←", color = if (canBack) ink else muted, fontSize = 23.sp)
        }
        IconButton(onClick = onForward, enabled = canForward,
            modifier = Modifier.size(48.dp).semantics { contentDescription = forwardLabel }) {
            Text("→", color = if (canForward) ink else muted, fontSize = 23.sp)
        }
    }
}

@Composable
internal fun CanvasFitControl(enabled: Boolean, onClick: () -> Unit, onBounds: (LayoutCoordinates) -> Unit) {
    val label = stringResource(R.string.canvas_fit_all)
    Box(
        modifier = Modifier.padding(end = 4.dp).size(48.dp)
            .onGloballyPositioned { onBounds(it) }
            .background(Color.White, RoundedCornerShape(16.dp)).pillBorder(ZOOM_PILL_RADIUS_DP)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(stringResource(R.string.canvas_fit_all_short), fontSize = 11.sp,
            color = if (enabled) ink else muted, modifier = Modifier.clearAndSetSemantics { })
    }
}

@Composable
internal fun CanvasZoomControl(
    zoomText: String,
    enabled: Boolean,
    onClick: () -> Unit,
    onBounds: (LayoutCoordinates) -> Unit,
) {
    val zoomDescription = stringResource(R.string.canvas_zoom_description, zoomText)
    Box(
        // Bounds, hit target and semantics cover the whole 48dp control; padding only insets the text.
        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .onGloballyPositioned { onBounds(it) }
            .background(Color.White, RoundedCornerShape(16.dp)).pillBorder(ZOOM_PILL_RADIUS_DP)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = zoomDescription }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) { Text(zoomText, color = muted, fontSize = 11.sp) }
}

@Composable
internal fun EditorOption(label: String, active: Boolean, accent: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val selectedLabel = stringResource(R.string.selection_state_selected)
    val unselectedLabel = stringResource(R.string.unselected)
    Box(
        modifier = Modifier.size(width = if (label.length > 2) 64.dp else 48.dp, height = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) if (accent) vermilion else ink else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics {
                contentDescription = label
                stateDescription = if (active) selectedLabel else unselectedLabel
                if (!enabled) disabled()
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (!enabled) muted.copy(alpha = 0.6f)
            else if (active) Color.White
            else if (accent) vermilion
            else ink,
            fontSize = 13.sp,
        )
    }
}

internal fun Modifier.pillBorder(radius: Float): Modifier = this.then(
    Modifier.drawBehind {
        drawRoundRect(
            color = outline, cornerRadius = CornerRadius(radius.dp.toPx()),
            style = Stroke(width = 1.dp.toPx()),
        )
    },
)
