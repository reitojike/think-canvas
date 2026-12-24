package com.thinkcanvas.data

import com.thinkcanvas.canvas.InkInputType
import com.thinkcanvas.canvas.InkKind
import com.thinkcanvas.canvas.ShapeKind
import com.thinkcanvas.canvas.TextColor
import com.thinkcanvas.canvas.TextKind
import java.util.UUID
import kotlin.random.Random

/**
 * Row bundle generated for database-level persistence benchmarks.
 */
data class BenchmarkBoardRows(
    val texts: List<TextElementRow>,
    val shapes: List<SpatialElementRow>,
    val arrows: List<ArrowElementRow>,
    val inkStrokes: List<InkStrokeRow>,
    val images: List<ImageElementRow>,
) {
    val nonInkCount: Int
        get() = texts.size + shapes.size + arrows.size + images.size

    val totalRowCount: Int
        get() = nonInkCount + inkStrokes.size
}

/**
 * Deterministic board row generator for persistence and query benchmarks.
 *
 * Ink stroke BLOBs use deterministic synthetic bytes of [DEFAULT_INK_BLOB_BYTES] so this
 * generator can run in pure JVM unit tests without Android Ink JNI binaries.
 */
object BenchmarkBoardGenerator {
    const val DEFAULT_SEED: Long = 20261224L
    const val DEFAULT_INK_BLOB_BYTES: Int = 256
    const val STROKES_PER_INK_GROUP: Int = 5

    private const val TEXT_DIVISOR = 2
    private const val SHAPE_DIVISOR = 4
    private const val ARROW_DIVISOR = 5
    private const val WORLD_SPAN = 4_000f
    private const val WORLD_OFFSET = -2_000f
    private const val MIN_SHAPE_WIDTH = 120f
    private const val SHAPE_WIDTH_SPAN = 240f
    private const val MIN_SHAPE_HEIGHT = 80f
    private const val SHAPE_HEIGHT_SPAN = 160f
    private const val IMAGE_WIDTH = 200f
    private const val IMAGE_HEIGHT = 150f
    private const val IMAGE_INTRINSIC_WIDTH = 800
    private const val IMAGE_INTRINSIC_HEIGHT = 600
    private const val ARROW_BEND_SPAN = 80f
    private const val ARROW_BEND_OFFSET = -40f
    private const val TITLE_MODULO = 5
    private const val VERMILION_MODULO = 4
    private const val MARKER_MODULO = 3
    private const val STROKE_BASE_TIME_MS = 1_000L
    private const val STROKE_STEP_MS = 200L
    private const val STROKE_DURATION_MS = 120L

    fun generate(
        boardId: Long,
        nonInkElementCount: Int,
        inkStrokeCount: Int,
        seed: Long = DEFAULT_SEED,
        inkBlobBytes: Int = DEFAULT_INK_BLOB_BYTES,
    ): BenchmarkBoardRows {
        require(nonInkElementCount >= 0) { "nonInkElementCount must be non-negative" }
        require(inkStrokeCount >= 0) { "inkStrokeCount must be non-negative" }
        require(inkBlobBytes > 0) { "inkBlobBytes must be positive" }

        val random = Random(seed)
        val textCount = nonInkElementCount / TEXT_DIVISOR
        val shapeCount = nonInkElementCount / SHAPE_DIVISOR
        val arrowCount = nonInkElementCount / ARROW_DIVISOR
        val imageCount = nonInkElementCount - textCount - shapeCount - arrowCount

        val texts = generateTexts(boardId, textCount, random)
        val shapes = generateShapes(boardId, shapeCount, random)
        val images = generateImages(boardId, imageCount, random)
        val attachableIds = texts.map { it.id } + shapes.map { it.id } + images.map { it.id }
        val arrows = generateArrows(boardId, arrowCount, attachableIds, random)
        val inkStrokes = generateInkStrokes(boardId, inkStrokeCount, inkBlobBytes, random)

        return BenchmarkBoardRows(
            texts = texts,
            shapes = shapes,
            arrows = arrows,
            inkStrokes = inkStrokes,
            images = images,
        )
    }

    fun withFirstTextMoved(rows: BenchmarkBoardRows, dx: Float, dy: Float): BenchmarkBoardRows {
        if (rows.texts.isEmpty()) return rows
        val first = rows.texts.first()
        val updatedFirst = first.copy(x = first.x + dx, y = first.y + dy)
        return rows.copy(texts = listOf(updatedFirst) + rows.texts.drop(1))
    }

    private fun generateTexts(boardId: Long, count: Int, random: Random): List<TextElementRow> =
        List(count) { index ->
            TextElementRow(
                id = nextUuid(random),
                boardId = boardId,
                text = "要素 #$index: 思考メモの本文テキスト",
                kind = if (index % TITLE_MODULO == 0) TextKind.TITLE.name else TextKind.BODY.name,
                color = if (index % VERMILION_MODULO == 0) TextColor.VERMILION.name else TextColor.INK.name,
                x = nextCoord(random),
                y = nextCoord(random),
            )
        }

    private fun generateShapes(boardId: Long, count: Int, random: Random): List<SpatialElementRow> {
        val kinds = ShapeKind.entries
        val colors = TextColor.entries
        return List(count) { index ->
            val kind = kinds[index % kinds.size]
            SpatialElementRow(
                id = nextUuid(random),
                boardId = boardId,
                kind = kind.name,
                x = nextCoord(random),
                y = nextCoord(random),
                width = MIN_SHAPE_WIDTH + random.nextFloat() * SHAPE_WIDTH_SPAN,
                height = MIN_SHAPE_HEIGHT + random.nextFloat() * SHAPE_HEIGHT_SPAN,
                color = colors[index % colors.size].name,
                name = if (kind == ShapeKind.REGION) "領域 #$index" else "",
            )
        }
    }

    private fun generateImages(boardId: Long, count: Int, random: Random): List<ImageElementRow> =
        List(count) { index ->
            ImageElementRow(
                id = nextUuid(random),
                boardId = boardId,
                assetId = nextUuid(random),
                x = nextCoord(random),
                y = nextCoord(random),
                width = IMAGE_WIDTH,
                height = IMAGE_HEIGHT,
                intrinsicWidth = IMAGE_INTRINSIC_WIDTH,
                intrinsicHeight = IMAGE_INTRINSIC_HEIGHT,
                altText = "画像 #$index",
            )
        }

    private fun generateArrows(
        boardId: Long,
        count: Int,
        attachableIds: List<String>,
        random: Random,
    ): List<ArrowElementRow> = List(count) { index ->
        val attachFrom = attachableIds.isNotEmpty()
        val attachTo = attachableIds.size > 1 && index % 2 == 0
        val fromTarget = if (attachFrom) attachableIds[index % attachableIds.size] else null
        val toTarget = if (attachTo) attachableIds[(index + 1) % attachableIds.size] else null
        ArrowElementRow(
            id = nextUuid(random),
            boardId = boardId,
            fromTargetId = fromTarget,
            fromU = if (attachFrom) random.nextFloat() else null,
            fromV = if (attachFrom) random.nextFloat() else null,
            fromX = if (attachFrom) null else nextCoord(random),
            fromY = if (attachFrom) null else nextCoord(random),
            toTargetId = toTarget,
            toU = if (attachTo) random.nextFloat() else null,
            toV = if (attachTo) random.nextFloat() else null,
            toX = if (attachTo) null else nextCoord(random),
            toY = if (attachTo) null else nextCoord(random),
            bend = ARROW_BEND_OFFSET + random.nextFloat() * ARROW_BEND_SPAN,
        )
    }

    private fun generateInkStrokes(
        boardId: Long,
        count: Int,
        inkBlobBytes: Int,
        random: Random,
    ): List<InkStrokeRow> {
        if (count == 0) return emptyList()
        val groupCount = (count + STROKES_PER_INK_GROUP - 1) / STROKES_PER_INK_GROUP
        val groupIds = List(groupCount) { nextUuid(random) }
        return List(count) { index ->
            val groupIndex = index / STROKES_PER_INK_GROUP
            val startedAt = STROKE_BASE_TIME_MS + index * STROKE_STEP_MS
            InkStrokeRow(
                id = nextUuid(random),
                boardId = boardId,
                groupId = groupIds[groupIndex],
                sequence = index % STROKES_PER_INK_GROUP,
                kind = if (groupIndex % MARKER_MODULO == 0) InkKind.MARKER.name else InkKind.PEN.name,
                startedAt = startedAt,
                endedAt = startedAt + STROKE_DURATION_MS,
                inputType = if (index % 2 == 0) InkInputType.STYLUS.name else InkInputType.TOUCH.name,
                inputs = random.nextBytes(inkBlobBytes),
            )
        }
    }

    private fun nextCoord(random: Random): Float = WORLD_OFFSET + random.nextFloat() * WORLD_SPAN

    private fun nextUuid(random: Random): String = UUID(random.nextLong(), random.nextLong()).toString()
}
