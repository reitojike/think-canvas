package com.thinkcanvas.canvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import androidx.compose.ui.platform.LocalResources
import com.thinkcanvas.R
import com.thinkcanvas.theme.CanvasPalette

private val inkColor = CanvasPalette.Ink
private val redColor = CanvasPalette.Vermilion

data class SpatialPreview(
    val start: WorldPoint,
    val end: WorldPoint,
    val tool: SpatialTool,
)

@Composable
fun SpatialElements(
    snapshot: BoardSnapshot,
    viewport: Viewport,
    selected: Set<String>,
    moving: Set<String>,
    preview: SpatialPreview?,
    lasso: List<WorldPoint>,
    gap: Pair<WorldPoint, WorldPoint>?,
    ghostIds: Set<String>,
    projection: SemanticProjection,
    searchMatches: Set<String>,
    currentMatchId: String?,
    searching: Boolean,
    canvasWidthPx: Int,
    onHandle: (String, HandleKind) -> Boolean,
    onConnect: (String, HandleKind) -> Boolean,
    onSelect: (String) -> Boolean,
    onAdd: (String) -> Boolean,
    onRemove: (String) -> Boolean,
    onRename: (String) -> Boolean,
    onColor: (String) -> Boolean,
    onMove: (String, Float, Float) -> Boolean,
    onDelete: (String) -> Boolean,
    onReverse: (String) -> Boolean,
    renderedBounds: Map<String, WorldBounds> = emptyMap(),
) {
    val strings = LocalResources.current
    val density = LocalDensity.current
    Canvas(Modifier.fillMaxSize()) {
        fun screen(p: WorldPoint): Offset {
            val (x, y) = viewport.worldToScreen(p.x, p.y)
            return Offset(x, y)
        }
        snapshot.shapes.filter { projection.visible(it.id) }.forEach { shape ->
            val b = shape.bounds()
            val topLeft = screen(WorldPoint(b.left, b.top))
            val width = shape.width * viewport.scale
            val height = shape.height * viewport.scale
            val color = if (shape.id == currentMatchId) redColor
                else if (shape.id in searchMatches) redColor.copy(alpha = .7f)
                else if (shape.id in ghostIds) redColor.copy(alpha = .65f)
                else if (shape.color == TextColor.VERMILION) redColor else inkColor
            val displayColor = if (searching && shape.id !in searchMatches && shape.id !in selected)
                color.copy(alpha = .25f)
            else if (shape.id in projection.outlineShapes) color.copy(alpha = .4f)
            else color
            val farLike = shape.kind == ShapeKind.REGION && projection.farLikeRegion(shape.id)
            val style = Stroke(width = if (shape.kind == ShapeKind.REGION)
                DetailedRenderFacts.REGION_STROKE_DP.dp.toPx()
                else DetailedRenderFacts.SHAPE_STROKE_DP.dp.toPx(),
                pathEffect = if (shape.kind == ShapeKind.REGION && !farLike)
                    PathEffect.dashPathEffect(floatArrayOf(DetailedRenderFacts.REGION_DASH_ON_DP.dp.toPx(),
                        DetailedRenderFacts.REGION_DASH_OFF_DP.dp.toPx())) else null)
            if (farLike) drawRoundRect(displayColor.copy(alpha = .055f), topLeft,
                androidx.compose.ui.geometry.Size(width, height),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                    DetailedRenderFacts.REGION_CORNER_RADIUS_DP.dp.toPx()))
            if (shape.kind == ShapeKind.ELLIPSE) {
                drawOval(displayColor, topLeft = topLeft, size = androidx.compose.ui.geometry.Size(width, height), style = style)
            } else {
                drawRoundRect(displayColor, topLeft = topLeft,
                    size = androidx.compose.ui.geometry.Size(width, height),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(if (shape.kind == ShapeKind.REGION)
                        DetailedRenderFacts.REGION_CORNER_RADIUS_DP.dp.toPx()
                        else DetailedRenderFacts.RECTANGLE_CORNER_RADIUS_DP.dp.toPx()),
                    style = style)
            }
            if (shape.id in selected || shape.id in moving) {
                drawRect(redColor.copy(alpha = .06f), topLeft, androidx.compose.ui.geometry.Size(width, height))
                drawRect(redColor, topLeft, androidx.compose.ui.geometry.Size(width, height),
                    style = Stroke(if (shape.id in moving) 2.dp.toPx() else 1.dp.toPx(),
                        pathEffect = if (shape.id in moving) null else
                            PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))))
            }
        }
        snapshot.arrows.filter { projection.visible(it.id) }.forEach { arrow ->
            val geometry = snapshot.arrowRenderGeometry(arrow, viewport.scale, density.density,
                renderedBounds)
                ?: return@forEach
            val start = screen(geometry.start)
            val end = screen(geometry.end)
            val control = screen(geometry.control)
            val path = Path().apply {
                moveTo(start.x, start.y)
                quadraticTo(control.x, control.y, end.x, end.y)
            }
            val arrowColor = inkColor.copy(alpha = when {
                searching && arrow.id !in selected -> .25f
                projection.tier == SemanticTier.FAR -> .3f
                projection.tier == SemanticTier.MID -> 1f - .5f * projection.midProgress
                else -> 1f
            })
            drawPath(path, arrowColor, style = Stroke(DetailedRenderFacts.ARROW_STROKE_DP.dp.toPx()))
            val head = Path().apply {
                moveTo(end.x, end.y)
                val left = screen(geometry.headLeft)
                val right = screen(geometry.headRight)
                lineTo(left.x, left.y)
                lineTo(right.x, right.y)
                close()
            }
            drawPath(head, arrowColor)
            if (arrow.id in selected || arrow.id in moving) {
                listOf(start to arrow.from, end to arrow.to).forEach { (point, endpoint) ->
                    drawCircle(redColor, 7.dp.toPx(), point)
                    if (endpoint is ArrowEnd.Free) drawCircle(Color.White, 4.dp.toPx(), point)
                }
                val middle = screen(geometry.control)
                val diamond = Path().apply {
                    moveTo(middle.x, middle.y - 7.dp.toPx())
                    lineTo(middle.x + 7.dp.toPx(), middle.y)
                    lineTo(middle.x, middle.y + 7.dp.toPx())
                    lineTo(middle.x - 7.dp.toPx(), middle.y)
                    close()
                }
                drawPath(diamond, redColor)
            }
        }
        preview?.let { p ->
            val a = screen(p.start)
            val b = screen(p.end)
            when (p.tool) {
                SpatialTool.RECTANGLE, SpatialTool.REGION -> {
                    val left = minOf(a.x, b.x)
                    val top = minOf(a.y, b.y)
                    drawRect(redColor.copy(alpha = .12f), Offset(left, top),
                        androidx.compose.ui.geometry.Size(kotlin.math.abs(a.x - b.x), kotlin.math.abs(a.y - b.y)))
                    drawRect(redColor, Offset(left, top),
                        androidx.compose.ui.geometry.Size(kotlin.math.abs(a.x - b.x), kotlin.math.abs(a.y - b.y)),
                        style = Stroke(2.dp.toPx()))
                }
                SpatialTool.ELLIPSE -> drawOval(redColor, topLeft = Offset(minOf(a.x, b.x), minOf(a.y, b.y)),
                    size = androidx.compose.ui.geometry.Size(kotlin.math.abs(a.x - b.x), kotlin.math.abs(a.y - b.y)),
                    style = Stroke(2.dp.toPx()))
                SpatialTool.ARROW -> drawLine(redColor, a, b, 2.dp.toPx())
                SpatialTool.LASSO -> drawLine(redColor, a, b, 2.dp.toPx())
                SpatialTool.NONE -> Unit
            }
        }
        if (lasso.size > 1) {
            val path = Path().apply {
                val first = screen(lasso.first())
                moveTo(first.x, first.y)
                lasso.drop(1).forEach { val p = screen(it); lineTo(p.x, p.y) }
            }
            drawPath(path, redColor, style = Stroke(2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 4.dp.toPx()))))
        }
        gap?.let { (a, b) ->
            val start = screen(a)
            val end = screen(b)
            drawCircle(redColor.copy(alpha = .16f), 16.dp.toPx(), start)
            drawCircle(redColor, 4.dp.toPx(), start)
            val horizontal = kotlin.math.abs(end.x - start.x) >= kotlin.math.abs(end.y - start.y)
            val stripe = 8.dp.toPx()
            if (horizontal) {
                val left = minOf(start.x, end.x)
                val width = kotlin.math.abs(end.x - start.x)
                drawRect(redColor.copy(alpha = .13f), Offset(left, 0f),
                    androidx.compose.ui.geometry.Size(width, size.height))
                var y = -size.width
                while (y < size.height) {
                    drawLine(redColor.copy(alpha = .35f), Offset(left, y),
                        Offset(left + width, y + width), 1.dp.toPx())
                    y += stripe
                }
            } else {
                val top = minOf(start.y, end.y)
                val height = kotlin.math.abs(end.y - start.y)
                drawRect(redColor.copy(alpha = .13f), Offset(0f, top),
                    androidx.compose.ui.geometry.Size(size.width, height))
                var x = -size.height
                while (x < size.width) {
                    drawLine(redColor.copy(alpha = .35f), Offset(x, top),
                        Offset(x + height, top + height), 1.dp.toPx())
                    x += stripe
                }
            }
        }
    }
    snapshot.shapes.filter { it.kind == ShapeKind.REGION && it.name.isNotBlank() && projection.visible(it.id) }
        .forEach { shape ->
        val farLike = projection.farLikeRegion(shape.id)
        val (x, y) = viewport.worldToScreen(shape.x + if (farLike) 0f
            else DetailedRenderFacts.REGION_LABEL_LEFT_WORLD,
            shape.y + if (farLike) 0f else -DetailedRenderFacts.REGION_LABEL_TOP_WORLD)
        val labelColor = if (shape.id == currentMatchId) redColor else if (searching && shape.id !in searchMatches)
            inkColor.copy(alpha = .25f) else inkColor
        if (farLike) {
            val width = with(density) { (shape.width * viewport.scale).toDp() }
            val height = with(density) { (shape.height * viewport.scale).toDp() }
            Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                .width(width).height(height), contentAlignment = Alignment.Center) {
                Text(shape.name, color = labelColor, fontSize = 18.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { contentDescription = strings.getString(R.string.region_label_description, shape.name) })
            }
        } else Text(shape.name, color = labelColor,
            fontSize = DetailedRenderFacts.REGION_LABEL_SIZE_SP.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                .widthIn(max = with(density) { (canvasWidthPx - 40).coerceAtLeast(1).toDp() })
                .background(CanvasPalette.Paper).semantics { contentDescription = strings.getString(R.string.region_label_description, shape.name) })
    }
    snapshot.shapes.filter { projection.visible(it.id) }.forEach { shape ->
        val (x, y) = viewport.worldToScreen(shape.x + shape.width / 2f, shape.y + shape.height / 2f)
        val kind = when (shape.kind) {
            ShapeKind.RECTANGLE -> strings.getString(R.string.shape_kind_rectangle)
            ShapeKind.ELLIPSE -> strings.getString(R.string.shape_kind_ellipse)
            ShapeKind.REGION -> strings.getString(R.string.shape_kind_region)
        }
        Box(Modifier.offset { IntOffset(x.roundToInt() - 24.dp.roundToPx(),
            y.roundToInt() - 24.dp.roundToPx()) }.size(48.dp).semantics {
            contentDescription = if (shape.name.isBlank()) kind else strings.getString(R.string.element_named_description, kind, shape.name)
            stateDescription = if (shape.id in selected) strings.getString(R.string.selection_state_selected) else strings.getString(R.string.unselected)
            val primaryLabel = if (shape.kind == ShapeKind.REGION && projection.farLikeRegion(shape.id))
                strings.getString(R.string.element_go_to_region)
            else selectionTapLabel(strings, shape.id, selected,
                if (shape.kind == ShapeKind.REGION && shape.id in selected) strings.getString(R.string.element_rename_region) else strings.getString(R.string.select))
            onClick(label = primaryLabel) { onSelect(shape.id) }
            customActions = listOf(
                if (shape.id in selected) CustomAccessibilityAction(strings.getString(R.string.canvas_remove_from_selection)) { onRemove(shape.id) }
                else CustomAccessibilityAction(strings.getString(R.string.canvas_add_to_selection)) { onAdd(shape.id) },
                CustomAccessibilityAction(strings.getString(R.string.element_move_left)) { onMove(shape.id, -16f, 0f) },
                CustomAccessibilityAction(strings.getString(R.string.element_move_right)) { onMove(shape.id, 16f, 0f) },
                CustomAccessibilityAction(strings.getString(R.string.element_move_up)) { onMove(shape.id, 0f, -16f) },
                CustomAccessibilityAction(strings.getString(R.string.element_move_down)) { onMove(shape.id, 0f, 16f) },
                CustomAccessibilityAction(strings.getString(R.string.element_enlarge)) { onHandle(shape.id, HandleKind.RESIZE) },
                if (shape.kind == ShapeKind.REGION)
                    CustomAccessibilityAction(strings.getString(R.string.element_rename_region)) { onRename(shape.id) }
                else CustomAccessibilityAction(strings.getString(R.string.element_change_color)) { onColor(shape.id) },
                CustomAccessibilityAction(strings.getString(R.string.element_delete)) { onDelete(shape.id) },
            )
        })
    }
    snapshot.arrows.filter { projection.visible(it.id) }.forEach { arrow ->
        val point = snapshot.arrowRenderGeometry(arrow, viewport.scale, density.density,
            renderedBounds)?.control ?: return@forEach
        val (x, y) = viewport.worldToScreen(point.x, point.y)
        Box(Modifier.offset { IntOffset(x.roundToInt() - 24.dp.roundToPx(),
            y.roundToInt() - 24.dp.roundToPx()) }.size(48.dp).semantics {
            contentDescription = strings.getString(R.string.element_arrow)
            stateDescription = if (arrow.id in selected) strings.getString(R.string.selection_state_selected) else strings.getString(R.string.unselected)
            onClick(label = selectionTapLabel(strings, arrow.id, selected)) { onSelect(arrow.id) }
            customActions = listOf(
                if (arrow.id in selected) CustomAccessibilityAction(strings.getString(R.string.canvas_remove_from_selection)) { onRemove(arrow.id) }
                else CustomAccessibilityAction(strings.getString(R.string.canvas_add_to_selection)) { onAdd(arrow.id) },
                CustomAccessibilityAction(strings.getString(R.string.element_move_left)) { onMove(arrow.id, -16f, 0f) },
                CustomAccessibilityAction(strings.getString(R.string.element_move_right)) { onMove(arrow.id, 16f, 0f) },
                CustomAccessibilityAction(strings.getString(R.string.element_move_up)) { onMove(arrow.id, 0f, -16f) },
                CustomAccessibilityAction(strings.getString(R.string.element_move_down)) { onMove(arrow.id, 0f, 16f) },
                CustomAccessibilityAction(strings.getString(R.string.arrow_free_start)) { onHandle(arrow.id, HandleKind.FROM) },
                CustomAccessibilityAction(strings.getString(R.string.arrow_free_end)) { onHandle(arrow.id, HandleKind.TO) },
                CustomAccessibilityAction(strings.getString(R.string.arrow_connect_start)) { onConnect(arrow.id, HandleKind.FROM) },
                CustomAccessibilityAction(strings.getString(R.string.arrow_connect_end)) { onConnect(arrow.id, HandleKind.TO) },
                CustomAccessibilityAction(strings.getString(R.string.arrow_bend)) { onHandle(arrow.id, HandleKind.BEND) },
                CustomAccessibilityAction(strings.getString(R.string.arrow_reverse)) { onReverse(arrow.id) },
                CustomAccessibilityAction(strings.getString(R.string.element_delete)) { onDelete(arrow.id) },
            )
        })
    }
    snapshot.shapes.filter { it.id in selected }.forEach { shape ->
        val (x, y) = viewport.worldToScreen(shape.x + shape.width, shape.y + shape.height)
        Handle(x, y, strings.getString(R.string.handle_resize)) { onHandle(shape.id, HandleKind.RESIZE) }
        val (moveX, moveY) = viewport.worldToScreen(shape.x + shape.width / 2f,
            shape.y + shape.height + 14f)
        Handle(moveX, moveY, strings.getString(R.string.handle_move)) { onHandle(shape.id, HandleKind.MOVE) }
    }
    snapshot.arrows.filter { it.id in selected }.forEach { arrow ->
        snapshot.arrowRenderGeometry(arrow, viewport.scale, density.density, renderedBounds)
            ?.let { geometry ->
            val a = geometry.start
            val b = geometry.end
            val (ax, ay) = viewport.worldToScreen(a.x, a.y)
            val (bx, by) = viewport.worldToScreen(b.x, b.y)
            Handle(ax, ay, strings.getString(R.string.arrow_connect_start)) { onConnect(arrow.id, HandleKind.FROM) }
            Handle(bx, by, strings.getString(R.string.arrow_connect_end)) { onConnect(arrow.id, HandleKind.TO) }
        }
        snapshot.arrowRenderGeometry(arrow, viewport.scale, density.density, renderedBounds)
            ?.let { geometry ->
            val c = geometry.control
            val (x, y) = viewport.worldToScreen(c.x, c.y)
            Handle(x, y, strings.getString(R.string.handle_bend)) { onHandle(arrow.id, HandleKind.BEND) }
        }
    }
}

enum class HandleKind { MOVE, RESIZE, FROM, TO, BEND }

@Composable
private fun Handle(x: Float, y: Float, label: String, onClick: () -> Unit) {
    Box(Modifier.offset { IntOffset(x.roundToInt() - 24.dp.roundToPx(), y.roundToInt() - 24.dp.roundToPx()) }
        .size(48.dp).semantics {
            contentDescription = label
            onClick(label = label) { onClick(); true }
        },
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(12.dp).background(redColor, CircleShape))
    }
}
