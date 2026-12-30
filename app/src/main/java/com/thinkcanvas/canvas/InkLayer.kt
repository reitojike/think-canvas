package com.thinkcanvas.canvas

import android.content.res.Resources
import android.graphics.Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke as ComposeStroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.ink.brush.Brush
import androidx.ink.brush.InputToolType
import androidx.ink.brush.StockBrushes
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalResources
import com.thinkcanvas.R
import com.thinkcanvas.theme.CanvasPalette

data class InkPreview(val kind: InkKind, val inputType: InkInputType, val points: List<InkPoint>)

private fun inkBrush(kind: InkKind): Brush = if (kind == InkKind.PEN)
    Brush.createWithColorIntArgb(StockBrushes.marker(), CanvasPalette.INK_ARGB, kind.renderedWidthWorld(), 0.1f)
else Brush.createWithColorIntArgb(StockBrushes.marker(), CanvasPalette.MARKER_ARGB, kind.renderedWidthWorld(), 0.1f)

internal fun makeStroke(kind: InkKind, inputType: InkInputType, points: List<InkPoint>): Stroke {
    val batch = MutableStrokeInputBatch()
    val tool = if (inputType == InkInputType.STYLUS) InputToolType.STYLUS else InputToolType.TOUCH
    points.forEach { point ->
        batch.add(StrokeInput().apply {
            update(point.x, point.y, point.elapsedMillis, tool,
                StrokeInput.NO_STROKE_UNIT_LENGTH, StrokeInput.NO_PRESSURE,
                StrokeInput.NO_TILT, StrokeInput.NO_ORIENTATION)
        })
    }
    return Stroke(inkBrush(kind), batch)
}

@Composable
fun InkLayer(
    elements: List<InkElement>,
    kind: InkKind,
    viewport: Viewport,
    selected: Set<String>,
    moving: Set<String>,
    preview: InkPreview?,
    dimmed: Boolean = false,
    onSelect: (String) -> Boolean,
    onMove: (String, Float, Float) -> Boolean,
    onDelete: (String) -> Boolean,
    onSplit: ((String) -> Boolean)? = null,
) {
    val strings = LocalResources.current
    val renderer = remember { CanvasStrokeRenderer.create() }
    val prepared = remember(elements, kind) {
        elements.filter { it.kind == kind }.flatMap { element ->
            element.strokes.map { element.id to makeStroke(kind, it.inputType, it.points) }
        }
    }
    val wetStroke = remember(preview, kind) {
        preview?.takeIf { it.kind == kind && it.points.isNotEmpty() }
            ?.let { makeStroke(kind, it.inputType, it.points) }
    }
    Canvas(Modifier.fillMaxSize()) {
        val transform = Matrix().apply {
            setValues(floatArrayOf(viewport.scale, 0f, viewport.panX,
                0f, viewport.scale, viewport.panY, 0f, 0f, 1f))
        }
        val native = drawContext.canvas.nativeCanvas
        if (dimmed) native.saveLayer(null, android.graphics.Paint().apply { alpha = 64 })
        native.save()
        native.concat(transform)
        prepared.forEach { (_, stroke) -> renderer.draw(native, stroke, transform) }
        wetStroke?.let { renderer.draw(native, it, transform) }
        native.restore()
        if (dimmed) native.restore()
        elements.filter { it.kind == kind && (it.id in selected || it.id in moving) }.forEach { element ->
            val bounds = element.renderedBounds()
            val (x, y) = viewport.worldToScreen(bounds.left, bounds.top)
            val width = (bounds.right - bounds.left) * viewport.scale
            val height = (bounds.bottom - bounds.top) * viewport.scale
            drawRect(CanvasPalette.InkSelectionFill, androidx.compose.ui.geometry.Offset(x - 8f, y - 8f),
                androidx.compose.ui.geometry.Size(width + 16f, height + 16f))
            drawRect(CanvasPalette.Vermilion, androidx.compose.ui.geometry.Offset(x - 8f, y - 8f),
                androidx.compose.ui.geometry.Size(width + 16f, height + 16f),
                style = ComposeStroke(width = 1.dp.toPx()))
        }
    }
    elements.filter { it.kind == kind }.forEach { element ->
        val center = element.bounds().center
        val (x, y) = viewport.worldToScreen(center.x, center.y)
        Box(Modifier.offset { IntOffset(x.roundToInt() - 24.dp.roundToPx(),
            y.roundToInt() - 24.dp.roundToPx()) }.size(48.dp).semantics {
            contentDescription = if (kind == InkKind.PEN) strings.getString(R.string.ink_pen_description) else strings.getString(R.string.ink_marker_description)
            stateDescription = if (element.id in selected) strings.getString(R.string.selection_state_selected) else strings.getString(R.string.unselected)
            onClick(label = selectionTapLabel(strings, element.id, selected)) { onSelect(element.id) }
            customActions = inkAccessibilityActions(strings, element, onMove, onDelete, onSplit)
        })
    }
}


private const val ACCESSIBILITY_MOVE_WORLD = 16f

private fun inkAccessibilityActions(
    strings: Resources,
    element: InkElement,
    onMove: (String, Float, Float) -> Boolean,
    onDelete: (String) -> Boolean,
    onSplit: ((String) -> Boolean)?,
): List<CustomAccessibilityAction> = buildList {
    add(CustomAccessibilityAction(strings.getString(R.string.element_move_left)) {
        onMove(element.id, -ACCESSIBILITY_MOVE_WORLD, 0f)
    })
    add(CustomAccessibilityAction(strings.getString(R.string.element_move_right)) {
        onMove(element.id, ACCESSIBILITY_MOVE_WORLD, 0f)
    })
    add(CustomAccessibilityAction(strings.getString(R.string.element_move_up)) {
        onMove(element.id, 0f, -ACCESSIBILITY_MOVE_WORLD)
    })
    add(CustomAccessibilityAction(strings.getString(R.string.element_move_down)) {
        onMove(element.id, 0f, ACCESSIBILITY_MOVE_WORLD)
    })
    add(CustomAccessibilityAction(strings.getString(R.string.element_delete)) { onDelete(element.id) })
    if (element.strokes.size > 1 && onSplit != null) {
        add(CustomAccessibilityAction(strings.getString(R.string.menu_split_ink)) { onSplit(element.id) })
    }
}
