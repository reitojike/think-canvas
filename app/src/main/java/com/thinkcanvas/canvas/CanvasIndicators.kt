package com.thinkcanvas.canvas

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.thinkcanvas.theme.CanvasPalette.Ink as ink
import com.thinkcanvas.theme.CanvasPalette.Vermilion as vermilion

private const val INDICATOR_PILL_RADIUS_DP = 24f

@Composable
internal fun CanvasIndicators(
    indicatorLayouts: List<IndicatorLayout>,
    chromeBounds: MutableMap<String, Rect>,
    navigateIndicator: (IndicatorTarget) -> Boolean,
) {
    Box(Modifier.fillMaxSize().semantics { isTraversalGroup = true }) {
        indicatorLayouts.forEach { layout ->
            key(layout.target.kind) {
                val boundsKey = "indicator:${layout.target.kind}"
                DisposableEffect(boundsKey) {
                    onDispose { chromeBounds.remove(boundsKey) }
                }
                Box(Modifier.offsetPx(layout.touchBounds.left, layout.touchBounds.top)
                    .size(48.dp).clip(CircleShape).background(Color.White)
                    .pillBorder(INDICATOR_PILL_RADIUS_DP)
                    .clickable(role = Role.Button, onClickLabel = layout.target.description) {
                        navigateIndicator(layout.target)
                    }
                    .semantics {
                        contentDescription = layout.target.description
                        traversalIndex = layout.target.kind.ordinal.toFloat()
                    }
                    .onGloballyPositioned { chromeBounds[boundsKey] = it.boundsInParent() },
                    contentAlignment = Alignment.Center) {
                    Text("➜", color = if (layout.target.kind == IndicatorKind.SEARCH) vermilion else ink,
                        fontSize = 22.sp, modifier = Modifier
                            .graphicsLayer { rotationZ = layout.angleDegrees }
                            .clearAndSetSemantics { })
                }
            }
        }
    }
}
