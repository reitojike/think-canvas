package com.thinkcanvas.data

import com.thinkcanvas.canvas.ArrowElement
import com.thinkcanvas.canvas.ArrowEnd
import com.thinkcanvas.canvas.BoardSnapshot
import com.thinkcanvas.canvas.ImageElement
import com.thinkcanvas.canvas.InkElement
import com.thinkcanvas.canvas.InkInputType
import com.thinkcanvas.canvas.InkKind
import com.thinkcanvas.canvas.InkPoint
import com.thinkcanvas.canvas.InkStroke
import com.thinkcanvas.canvas.ShapeElement
import com.thinkcanvas.canvas.ShapeKind
import com.thinkcanvas.canvas.TextColor
import com.thinkcanvas.canvas.TextElement
import com.thinkcanvas.canvas.TextKind
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 大きなボードを作るための指定。
 *
 * [elementCount] は Ink 以外の要素（テキスト・図形・矢印・画像）の合計数、
 * [inkStrokeCount] は Ink の線の本数（保存時の ink_strokes の行数）です。
 */
data class LargeBoardSpec(
    val elementCount: Int,
    val inkStrokeCount: Int,
    val seed: Long = LargeBoardGenerator.DEFAULT_SEED,
) {
    init {
        require(elementCount >= 0) { "elementCount must be non-negative" }
        require(inkStrokeCount >= 0) { "inkStrokeCount must be non-negative" }
    }

    val label: String
        get() = "e${elementCount}_ink$inkStrokeCount"
}

/**
 * 性能計測用に、指定どおりの大きさの [BoardSnapshot] を決定的に作る生成器です。
 *
 * - 要素は格子状のセル（[CELL_SIZE] 四方）に1つずつ置き、セル内でずらします。
 *   要素数に応じて盤面を広げるため、要素数を増やしても密度が極端に偏りません。
 * - 内訳はテキスト 50%、図形 25%、矢印 20%、残りを画像とします。矢印は隣のセルの要素どうしを結びます。
 * - Ink は [STROKES_PER_INK_ELEMENT] 本ずつ1つの [InkElement] にまとめ、セル内を滑らかに進む点列にします。
 *   点の時間間隔は [POINT_INTERVAL_MS]、同じ要素内の線の間隔はグループ化の上限（1,500ms）未満です。
 *
 * JVM の単体テストでは androidx.ink の native ライブラリを読み込めないため、[rows] は Ink の
 * 点列を実際には符号化せず、点の数に比例した大きさの決定的なバイト列を BLOB にします。
 * BLOB の大きさは [estimatedInkBlobBytes] の近似で、実機の符号化結果とは一致しません。
 */
object LargeBoardGenerator {
    const val DEFAULT_SEED: Long = 20261229L
    const val CELL_SIZE: Float = 480f
    const val CELL_MARGIN: Float = 40f
    const val STROKES_PER_INK_ELEMENT: Int = 5
    const val MIN_POINTS_PER_STROKE: Int = 16
    const val MAX_POINTS_PER_STROKE: Int = 96
    const val POINT_INTERVAL_MS: Long = 8L
    const val MIN_POINT_STEP: Float = 1.5f
    const val MAX_POINT_STEP: Float = 4.5f
    const val MIN_SHAPE_WIDTH: Float = 120f
    const val MAX_SHAPE_WIDTH: Float = 360f
    const val MIN_SHAPE_HEIGHT: Float = 80f
    const val MAX_SHAPE_HEIGHT: Float = 240f
    const val MIN_IMAGE_LONG_SIDE: Float = 160f
    const val MAX_IMAGE_LONG_SIDE: Float = 320f
    const val INK_BLOB_HEADER_BYTES: Int = 32
    const val INK_BLOB_BYTES_PER_POINT: Int = 6

    private const val TEXT_PERCENT = 50
    private const val SHAPE_PERCENT = 25
    private const val ARROW_PERCENT = 20
    private const val PERCENT = 100
    private const val TITLE_EVERY = 6
    private const val VERMILION_EVERY = 5
    private const val FREE_END_EVERY = 10
    private const val MARKER_EVERY = 3
    private const val STYLUS_PERCENT = 70
    private const val BEND_SPAN = 120f
    private const val MAX_HEADING_TURN = 0.35f
    private const val STROKE_GAP_MIN_MS = 200
    private const val STROKE_GAP_MAX_MS = 900
    private const val ELEMENT_GAP_MS = 3_000L
    private const val BASE_TIME_MS = 1_000L
    private const val FULL_TURN = 6.2831855f

    private val TEXT_BODIES = listOf(
        "要点",
        "次に確かめること",
        "前提: 利用者は片手で端末を持っている",
        "この案の弱点と、それを補う別案を並べて比べる",
        "会議で出た論点を三つにまとめ、根拠と反論をそれぞれ書き出しておく。期限は来週。",
    )
    private val IMAGE_SOURCES = listOf(4032 to 3024, 3024 to 4032, 1920 to 1080, 1080 to 1920, 1200 to 1200)

    fun snapshot(spec: LargeBoardSpec): BoardSnapshot {
        val random = Random(spec.seed)
        val counts = Counts(spec)
        val worldSize = worldSize(spec)
        val cells = Cells(counts.cellSlots, random)
        val texts = List(counts.texts) { text(it, cells.next(), random) }
        val shapes = List(counts.shapes) { shape(it, cells.next(), random) }
        val images = List(counts.images) { image(it, cells.next(), random) }
        val ink = List(counts.inkElements) { index ->
            val strokes = minOf(STROKES_PER_INK_ELEMENT, spec.inkStrokeCount - index * STROKES_PER_INK_ELEMENT)
            inkElement(index, strokes, cells.next(), random)
        }
        val targets = (texts.map { Target(it.id, it.x, it.y) } +
            shapes.map { Target(it.id, it.x, it.y) } +
            images.map { Target(it.id, it.x, it.y) }).sortedWith(compareBy({ it.y }, { it.x }))
        val arrows = List(counts.arrows) { arrow(it, targets, worldSize, random) }
        return BoardSnapshot(texts = texts, shapes = shapes, arrows = arrows, ink = ink, images = images)
    }

    /** [CanvasStore.save] と同じ行への変換。Ink の BLOB だけは JVM 用の近似（クラスの説明を参照）。 */
    fun rows(boardId: Long, snapshot: BoardSnapshot): BenchmarkBoardRows = BenchmarkBoardRows(
        texts = snapshot.texts.map { TextElementRow.fromModel(boardId, it) },
        shapes = snapshot.shapes.map { SpatialElementRow.fromModel(boardId, it) },
        arrows = snapshot.arrows.map { ArrowElementRow.fromModel(boardId, it) },
        inkStrokes = snapshot.ink.flatMap { element ->
            element.strokes.mapIndexed { index, stroke ->
                InkStrokeRow(stroke.id, boardId = boardId, groupId = element.id, sequence = index,
                    kind = element.kind.name, startedAt = stroke.startedAt, endedAt = stroke.endedAt,
                    inputType = stroke.inputType.name, inputs = syntheticInkBlob(stroke))
            }
        },
        images = snapshot.images.map { ImageElementRow.fromModel(boardId, it) },
    )

    fun inkElementCount(inkStrokeCount: Int): Int =
        (inkStrokeCount + STROKES_PER_INK_ELEMENT - 1) / STROKES_PER_INK_ELEMENT

    fun estimatedInkBlobBytes(pointCount: Int): Int = INK_BLOB_HEADER_BYTES + pointCount * INK_BLOB_BYTES_PER_POINT

    /** 盤面の一辺の長さ（ワールド座標）。すべての要素と点はこの正方形 [0, worldSize] の中に置かれる。 */
    fun worldSize(spec: LargeBoardSpec): Float = cellsPerSide(Counts(spec).cellSlots) * CELL_SIZE

    private fun cellsPerSide(slots: Int): Int = maxOf(1, ceil(sqrt(slots.toDouble())).toInt())

    private class Counts(spec: LargeBoardSpec) {
        val texts = spec.elementCount * TEXT_PERCENT / PERCENT
        val shapes = spec.elementCount * SHAPE_PERCENT / PERCENT
        val arrows = spec.elementCount * ARROW_PERCENT / PERCENT
        val images = spec.elementCount - texts - shapes - arrows
        val inkElements = inkElementCount(spec.inkStrokeCount)

        /** 矢印はセルを使わず、ほかの要素を結ぶ。 */
        val cellSlots = texts + shapes + images + inkElements
    }

    private class Cell(val left: Float, val top: Float)

    private data class Target(val id: String, val x: Float, val y: Float)

    /** 格子のセルを決定的な順でシャッフルして1つずつ割り当てる。 */
    private class Cells(slots: Int, random: Random) {
        private val perSide = cellsPerSide(slots)
        private val order = (0 until perSide * perSide).shuffled(random)
        private var cursor = 0

        fun next(): Cell {
            val index = order[cursor++]
            return Cell((index % perSide) * CELL_SIZE, (index / perSide) * CELL_SIZE)
        }
    }

    private fun Random.between(min: Float, max: Float): Float = min + nextFloat() * (max - min)

    private fun Random.uuid(): String = UUID(nextLong(), nextLong()).toString()

    private fun Cell.jittered(random: Random, width: Float, height: Float): Pair<Float, Float> {
        val freeX = (CELL_SIZE - 2 * CELL_MARGIN - width).coerceAtLeast(0f)
        val freeY = (CELL_SIZE - 2 * CELL_MARGIN - height).coerceAtLeast(0f)
        return (left + CELL_MARGIN + random.nextFloat() * freeX) to (top + CELL_MARGIN + random.nextFloat() * freeY)
    }

    private fun text(index: Int, cell: Cell, random: Random): TextElement {
        val (x, y) = cell.jittered(random, MIN_SHAPE_WIDTH, MIN_SHAPE_HEIGHT)
        return TextElement(
            id = random.uuid(),
            text = "${TEXT_BODIES[random.nextInt(TEXT_BODIES.size)]} #$index",
            kind = if (index % TITLE_EVERY == 0) TextKind.TITLE else TextKind.BODY,
            color = if (index % VERMILION_EVERY == 0) TextColor.VERMILION else TextColor.INK,
            x = x,
            y = y,
        )
    }

    private fun shape(index: Int, cell: Cell, random: Random): ShapeElement {
        val kind = ShapeKind.entries[index % ShapeKind.entries.size]
        val width = random.between(MIN_SHAPE_WIDTH, MAX_SHAPE_WIDTH)
        val height = random.between(MIN_SHAPE_HEIGHT, MAX_SHAPE_HEIGHT)
        val (x, y) = cell.jittered(random, width, height)
        return ShapeElement(
            id = random.uuid(),
            kind = kind,
            x = x,
            y = y,
            width = width,
            height = height,
            color = TextColor.entries[index % TextColor.entries.size],
            name = if (kind == ShapeKind.REGION) "領域 #$index" else "",
        )
    }

    private fun image(index: Int, cell: Cell, random: Random): ImageElement {
        val (intrinsicWidth, intrinsicHeight) = IMAGE_SOURCES[random.nextInt(IMAGE_SOURCES.size)]
        val longSide = random.between(MIN_IMAGE_LONG_SIDE, MAX_IMAGE_LONG_SIDE)
        val intrinsicLong = maxOf(intrinsicWidth, intrinsicHeight).toFloat()
        val width = longSide * (intrinsicWidth / intrinsicLong)
        val height = longSide * (intrinsicHeight / intrinsicLong)
        val (x, y) = cell.jittered(random, width, height)
        return ImageElement(
            id = random.uuid(),
            assetId = random.uuid(),
            x = x,
            y = y,
            width = width,
            height = height,
            intrinsicWidth = intrinsicWidth,
            intrinsicHeight = intrinsicHeight,
            altText = "画像 #$index",
        )
    }

    private fun arrow(index: Int, targets: List<Target>, worldSize: Float, random: Random): ArrowElement {
        val id = random.uuid()
        val bend = random.between(-BEND_SPAN / 2, BEND_SPAN / 2)
        if (targets.size < 2) {
            val from = ArrowEnd.Free(random.between(0f, CELL_SIZE), random.between(0f, CELL_SIZE))
            val to = ArrowEnd.Free(random.between(0f, CELL_SIZE), random.between(0f, CELL_SIZE))
            return ArrowElement(id, from, to, bend)
        }
        val source = targets[index % targets.size]
        val destination = targets[(index + 1) % targets.size]
        val from = ArrowEnd.Attached(source.id, random.nextFloat(), random.nextFloat())
        val to = if (index % FREE_END_EVERY == FREE_END_EVERY - 1) {
            ArrowEnd.Free(
                (source.x + random.between(0f, CELL_SIZE)).coerceAtMost(worldSize),
                (source.y + random.between(0f, CELL_SIZE)).coerceAtMost(worldSize),
            )
        } else {
            ArrowEnd.Attached(destination.id, random.nextFloat(), random.nextFloat())
        }
        return ArrowElement(id, from, to, bend)
    }

    private fun inkElement(index: Int, strokeCount: Int, cell: Cell, random: Random): InkElement {
        val id = random.uuid()
        val kind = if (index % MARKER_EVERY == 0) InkKind.MARKER else InkKind.PEN
        val inputType = if (random.nextInt(PERCENT) < STYLUS_PERCENT) InkInputType.STYLUS else InkInputType.TOUCH
        var startedAt = BASE_TIME_MS + index * ELEMENT_GAP_MS * STROKES_PER_INK_ELEMENT
        val strokes = List(strokeCount) {
            stroke(cell, startedAt, inputType, random).also { stroke ->
                startedAt = stroke.endedAt + random.nextInt(STROKE_GAP_MIN_MS, STROKE_GAP_MAX_MS)
            }
        }
        return InkElement(id, kind, strokes)
    }

    /** セル内を、向きを少しずつ変えながら進む点列。セルの端では内側へ折り返す。 */
    private fun stroke(cell: Cell, startedAt: Long, inputType: InkInputType, random: Random): InkStroke {
        val id = random.uuid()
        val minX = cell.left + CELL_MARGIN
        val minY = cell.top + CELL_MARGIN
        val maxX = cell.left + CELL_SIZE - CELL_MARGIN
        val maxY = cell.top + CELL_SIZE - CELL_MARGIN
        var x = random.between(minX, maxX)
        var y = random.between(minY, maxY)
        var heading = random.nextFloat() * FULL_TURN
        val pointCount = random.nextInt(MIN_POINTS_PER_STROKE, MAX_POINTS_PER_STROKE + 1)
        val points = List(pointCount) { pointIndex ->
            if (pointIndex > 0) {
                heading += random.between(-MAX_HEADING_TURN, MAX_HEADING_TURN)
                val step = random.between(MIN_POINT_STEP, MAX_POINT_STEP)
                val nextX = x + cos(heading) * step
                val nextY = y + sin(heading) * step
                if (nextX !in minX..maxX || nextY !in minY..maxY) heading += FULL_TURN / 2
                x = nextX.coerceIn(minX, maxX)
                y = nextY.coerceIn(minY, maxY)
            }
            InkPoint(x, y, pointIndex * POINT_INTERVAL_MS)
        }
        return InkStroke(id, startedAt, startedAt + points.last().elapsedMillis, inputType, points)
    }

    private fun syntheticInkBlob(stroke: InkStroke): ByteArray =
        Random(stroke.id.hashCode()).nextBytes(estimatedInkBlobBytes(stroke.points.size))
}
