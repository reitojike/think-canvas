package com.thinkcanvas.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.thinkcanvas.board.RegionLabelSize

// 描画済みの座標系で判定する。要素サイズは配置時に更新される。
internal data class CanvasHitTesting(
    val viewport: Viewport,
    val snapshot: BoardSnapshot,
    val projection: SemanticProjection,
    val geometry: ResolvedRenderedGeometry,
    val selectedIds: Set<String>,
    val regionLabelSizes: Map<String, RegionLabelSize>,
    val elementSizes: Map<String, IntSize>,
    val density: Density,
) {
    fun hitTest(point: Offset): TextElement? {
        val view = viewport
        return snapshot.texts.asReversed().firstOrNull { element ->
            if (!projection.visible(element.id)) return@firstOrNull false
            val (x, y) = view.worldToScreen(element.x, element.y)
            val size = elementSizes[element.id] ?: IntSize(160, 48)
            val width = maxOf(size.width * view.scale, with(density) { 44.dp.toPx() })
            val height = maxOf(size.height * view.scale, with(density) { 44.dp.toPx() })
            val inText = point.x in x..(x + width) && point.y in y..(y + height)
            val gripCenter = x + size.width * view.scale / 2f
            val gripRadius = with(density) { 24.dp.toPx() }
            val inGrip = element.id in selectedIds &&
                point.x in (gripCenter - gripRadius)..(gripCenter + gripRadius) &&
                point.y in (y + size.height * view.scale)..(y + size.height * view.scale + gripRadius * 2f)
            inText || inGrip
        }
    }

    fun hitInk(point: Offset, kind: InkKind): String? {
        val view = viewport
        val (wx, wy) = view.screenToWorld(point.x, point.y)
        val world = WorldPoint(wx, wy)
        return snapshot.ink.asReversed().firstOrNull { element ->
            projection.visible(element.id) && element.kind == kind &&
                element.hitStroke(world, kind.hitTolerance(view.scale))
        }?.id
    }

    fun hitSpatial(point: Offset): String? {
        val view = viewport
        val (wx, wy) = view.screenToWorld(point.x, point.y)
        val world = WorldPoint(wx, wy)
        snapshot.arrows.asReversed().firstOrNull { arrow ->
            projection.visible(arrow.id) &&
            snapshot.distanceToArrow(world, arrow,
                DetailedRenderFacts.ARROW_ENDPOINT_OFFSET_DP * density.density / view.scale,
                geometry.boundsById) <= 12f / view.scale
        }?.let { return it.id }
        val visibleShapes = snapshot.shapes.asReversed().filter { projection.visible(it.id) }
        visibleShapes.firstOrNull { shape ->
            val (nameX, nameY) = view.worldToScreen(
                shape.x + DetailedRenderFacts.REGION_LABEL_LEFT_WORLD,
                shape.y - DetailedRenderFacts.REGION_LABEL_TOP_WORLD)
            val labelSize = regionLabelSizes[shape.id]
            val minimumLabelTarget = with(density) { 48.dp.toPx() }
            val nameHit = shape.kind == ShapeKind.REGION && shape.name.isNotBlank() &&
                labelSize != null && point.x in nameX..(nameX + maxOf(minimumLabelTarget, labelSize.width)) &&
                point.y in nameY..(nameY + maxOf(minimumLabelTarget, labelSize.height))
            shape.hitStroke(world, 12f / view.scale) || nameHit
        }?.let { return it.id }
        visibleShapes.firstOrNull { it.kind != ShapeKind.REGION &&
            it.bounds().contains(world) }?.let { return it.id }
        return visibleShapes.filter { it.kind == ShapeKind.REGION &&
            projection.farLikeRegion(it.id) && it.bounds().contains(world) }
            .minByOrNull { it.bounds().area }?.id
    }

    fun hitCanvas(point: Offset): Pair<TextElement?, String?> {
        hitInk(point, InkKind.PEN)?.let { return null to it }
        hitTest(point)?.let { return it to null }
        hitSpatial(point)?.let { return null to it }
        hitInk(point, InkKind.MARKER)?.let { return null to it }
        val (x, y) = viewport.screenToWorld(point.x, point.y)
        return null to snapshot.images.asReversed().firstOrNull {
            projection.visible(it.id) && it.bounds().contains(WorldPoint(x, y))
        }?.id
    }

    fun endAt(point: Offset): ArrowEnd {
        val (x, y) = viewport.screenToWorld(point.x, point.y)
        val world = WorldPoint(x, y)
        val target = hitTest(point)?.id ?: snapshot.shapes.asReversed()
            .firstOrNull { projection.visible(it.id) &&
                (it.containsInterior(world) || it.hitStroke(world, 12f / viewport.scale)) }?.id
            ?: snapshot.images.asReversed().firstOrNull {
                projection.visible(it.id) && it.bounds().contains(world) }?.id
        val bounds = target?.let { snapshot.boundsOf(it,
            geometry.boundsById) }
        return if (target != null && bounds != null) ArrowEnd.Attached(
            target, ((x - bounds.left) / (bounds.right - bounds.left)).coerceIn(0f, 1f),
            ((y - bounds.top) / (bounds.bottom - bounds.top)).coerceIn(0f, 1f),
        ) else ArrowEnd.Free(x, y)
    }

    fun previewHandle(source: BoardSnapshot, id: String, kind: HandleKind, point: Offset): BoardSnapshot {
        val (x, y) = viewport.screenToWorld(point.x, point.y)
        return when (kind) {
            HandleKind.MOVE -> source
            HandleKind.RESIZE -> source.copy(shapes = source.shapes.map { shape ->
                if (shape.id == id) shape.copy(width = (x - shape.x).coerceAtLeast(40f),
                    height = (y - shape.y).coerceAtLeast(30f)) else shape
            }, images = source.images.map { image ->
                if (image.id == id) image.resized(x - image.x, y - image.y) else image
            })
            HandleKind.FROM, HandleKind.TO -> source.copy(arrows = source.arrows.map { arrow ->
                if (arrow.id != id) arrow else if (kind == HandleKind.FROM)
                    arrow.copy(from = endAt(point)) else arrow.copy(to = endAt(point))
            })
            HandleKind.BEND -> source.copy(arrows = source.arrows.map { arrow ->
                if (arrow.id != id) arrow else {
                    val points = source.arrowPoints(arrow,
                        DetailedRenderFacts.ARROW_ENDPOINT_OFFSET_DP * density.density /
                            viewport.scale,
                        geometry.boundsById)
                    if (points == null) arrow else {
                        val dx = points.second.x - points.first.x
                        val dy = points.second.y - points.first.y
                        val length = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
                        val middle = WorldPoint((points.first.x + points.second.x) / 2f,
                            (points.first.y + points.second.y) / 2f)
                        val bend = (-(x - middle.x) * dy + (y - middle.y) * dx) / length
                        arrow.copy(bend = if (kotlin.math.abs(bend) < 8f) 0f else bend)
                    }
                }
            })
        }
    }

    fun handleAt(start: Offset, fallback: String?): Pair<String?, HandleKind?> {
        var targetId = fallback
        var handle: HandleKind? = null
        if (selectedIds.isNotEmpty()) {
            val radius = with(density) { 24.dp.toPx() }
            snapshot.shapes.filter { it.id in selectedIds }.firstOrNull { shape ->
                val (x, y) = viewport.worldToScreen(shape.x + shape.width, shape.y + shape.height)
                (start - Offset(x, y)).getDistance() <= radius
            }?.let { shape -> targetId = shape.id; handle = HandleKind.RESIZE }
            snapshot.images.filter { it.id in selectedIds }.firstOrNull { image ->
                val (x, y) = viewport.worldToScreen(image.x + image.width, image.y + image.height)
                (start - Offset(x, y)).getDistance() <= radius
            }?.let { image -> if (handle == null) { targetId = image.id; handle = HandleKind.RESIZE } }
            snapshot.shapes.filter { it.id in selectedIds }.firstOrNull { shape ->
                val (x, y) = viewport.worldToScreen(shape.x + shape.width / 2f,
                    shape.y + shape.height + 14f)
                (start - Offset(x, y)).getDistance() <= radius
            }?.let { shape -> if (handle == null) { targetId = shape.id; handle = HandleKind.MOVE } }
            snapshot.arrows.filter { it.id in selectedIds }.forEach { arrow ->
                snapshot.arrowPoints(arrow,
                    DetailedRenderFacts.ARROW_ENDPOINT_OFFSET_DP * density.density /
                        viewport.scale,
                    geometry.boundsById)?.let { (a, b) ->
                    val (ax, ay) = viewport.worldToScreen(a.x, a.y)
                    val (bx, by) = viewport.worldToScreen(b.x, b.y)
                    if ((start - Offset(ax, ay)).getDistance() <= radius) {
                        targetId = arrow.id; handle = HandleKind.FROM
                    } else if ((start - Offset(bx, by)).getDistance() <= radius) {
                        targetId = arrow.id; handle = HandleKind.TO
                    }
                }
                snapshot.arrowControl(arrow,
                    DetailedRenderFacts.ARROW_ENDPOINT_OFFSET_DP * density.density /
                        viewport.scale,
                    geometry.boundsById)?.let { c ->
                    val (x, y) = viewport.worldToScreen(c.x, c.y)
                    if ((start - Offset(x, y)).getDistance() <= radius) {
                        targetId = arrow.id; handle = HandleKind.BEND
                    }
                }
            }
        }
        return targetId to handle
    }
}
