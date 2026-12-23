package com.thinkcanvas.canvas

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.thinkcanvas.R
import com.thinkcanvas.theme.CanvasPalette.Ink as ink
import com.thinkcanvas.theme.CanvasPalette.Muted as muted

private const val SELECTION_MENU_PILL_RADIUS_DP = 10f

@Composable
internal fun BoxScope.CanvasSelectionMenu(
    message: String?,
    chromeBounds: MutableMap<String, Rect>,
    saveBlocked: () -> Boolean,
    onDuplicate: (() -> Unit)?,
    onShare: () -> Unit,
) {
    val shareSelectionLabel = stringResource(R.string.canvas_share_selection)
    Row(Modifier.align(Alignment.TopCenter)
        .padding(top = if (message == null) 62.dp else 100.dp)
        .background(Color.White, RoundedCornerShape(10.dp))
        .pillBorder(SELECTION_MENU_PILL_RADIUS_DP).padding(6.dp)
        .onGloballyPositioned { chromeBounds["shareSelection"] = it.boundsInParent() }) {
        DisposableEffect(Unit) {
            onDispose { chromeBounds.remove("shareSelection") }
        }
        val enabled = !saveBlocked()
        if (onDuplicate != null) {
            EditorOption(stringResource(R.string.menu_duplicate), false, false, enabled) {
                onDuplicate()
            }
        }
        Button(onClick = onShare, enabled = enabled,
            modifier = Modifier.height(48.dp).semantics {
                contentDescription = shareSelectionLabel
                if (!enabled) disabled()
            }, shape = RoundedCornerShape(8.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color.White, contentColor = if (enabled) ink else muted),
            elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp,
                pressedElevation = 0.dp),
            contentPadding = PaddingValues(horizontal = 12.dp)) {
            Text(shareSelectionLabel, fontSize = 13.sp)
        }
    }
}
