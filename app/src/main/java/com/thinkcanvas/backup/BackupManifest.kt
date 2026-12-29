// Keep the paired tuple readers and writers together so version 1 field order stays auditable.
@file:Suppress("TooManyFunctions")

package com.thinkcanvas.backup

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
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
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter

/**
 * Version 1 manifest: {"version":1,"boards":[board,...]}.
 * Board tuple: [name,texts,shapes,arrows,ink,images]. The element tuples below
 * define the wire fields explicitly (not database rows or reflected class names).
 */
internal fun writeBackupManifest(output: OutputStream, boards: List<BackupBoard>) {
    val writer = JsonWriter(OutputStreamWriter(output, Charsets.UTF_8.newEncoder()))
    writer.beginObject()
    writer.name("version").value(BoardBackupCodec.VERSION.toLong())
    writer.name("boards").items(boards, JsonWriter::board)
    writer.endObject()
    writer.flush()
}

internal fun readBackupManifest(input: InputStream): List<BackupBoard> {
    val reader = JsonReader(InputStreamReader(input, Charsets.UTF_8.newDecoder()))
    reader.beginObject()
    val budget = BackupModelBudget()
    var version: Int? = null
    var boards: List<BackupBoard>? = null
    while (reader.hasNext()) {
        when (reader.nextName()) {
            "version" -> {
                require(version == null)
                version = reader.integer()
                require(version == BoardBackupCodec.VERSION) { "Unsupported backup version" }
            }
            "boards" -> {
                require(boards == null)
                boards = reader.items(budget) { board(budget) }
            }
            else -> error("Unexpected manifest field")
        }
    }
    reader.endObject()
    require(reader.peek() == JsonToken.END_DOCUMENT && version == BoardBackupCodec.VERSION)
    return requireNotNull(boards)
}

private fun JsonWriter.board(board: BackupBoard) {
    val snapshot = board.snapshot
    tuple {
        value(board.name)
        items(snapshot.texts, JsonWriter::text)
        items(snapshot.shapes, JsonWriter::shape)
        items(snapshot.arrows, JsonWriter::arrow)
        items(snapshot.ink, JsonWriter::ink)
        items(snapshot.images, JsonWriter::image)
    }
}

private fun JsonReader.board(budget: BackupModelBudget): BackupBoard = tuple {
    val name = string()
    BackupBoard(name, BoardSnapshot(
        texts = items(budget, decode = JsonReader::text),
        shapes = items(budget, decode = JsonReader::shape),
        arrows = items(budget, decode = JsonReader::arrow),
        ink = items(budget) { ink(budget) },
        images = items(budget, decode = JsonReader::image),
    ))
}

private fun JsonWriter.text(text: TextElement) = tuple {
    value(text.id); value(text.text); value(text.kind.name); value(text.color.name); point(text.x, text.y)
}

private fun JsonReader.text(): TextElement = tuple {
    TextElement(string(), string(), TextKind.valueOf(string()), TextColor.valueOf(string()), float(), float())
}

private fun JsonWriter.shape(shape: ShapeElement) = tuple {
    value(shape.id); value(shape.kind.name); point(shape.x, shape.y); point(shape.width, shape.height)
    value(shape.color.name); value(shape.name)
}

private fun JsonReader.shape(): ShapeElement = tuple {
    ShapeElement(string(), ShapeKind.valueOf(string()), float(), float(), float(), float(),
        TextColor.valueOf(string()), string())
}

private fun JsonWriter.arrow(arrow: ArrowElement) = tuple {
    value(arrow.id); end(arrow.from); end(arrow.to); value(arrow.bend.toDouble())
}

private fun JsonReader.arrow(): ArrowElement = tuple {
    ArrowElement(string(), end(), end(), float())
}

private fun JsonWriter.end(end: ArrowEnd) = tuple {
    when (end) {
        is ArrowEnd.Free -> { value("free"); point(end.x, end.y) }
        is ArrowEnd.Attached -> { value("attached"); value(end.targetId); point(end.u, end.v) }
    }
}

private fun JsonReader.end(): ArrowEnd = tuple {
    when (string()) {
        "free" -> ArrowEnd.Free(float(), float())
        "attached" -> ArrowEnd.Attached(string(), float(), float())
        else -> error("Unknown arrow end")
    }
}

private fun JsonWriter.ink(ink: InkElement) = tuple {
    value(ink.id); value(ink.kind.name); items(ink.strokes, JsonWriter::stroke)
}

private fun JsonReader.ink(budget: BackupModelBudget): InkElement = tuple {
    InkElement(string(), InkKind.valueOf(string()), items(budget) { stroke(budget) })
}

private fun JsonWriter.stroke(stroke: InkStroke) = tuple {
    value(stroke.id); value(stroke.startedAt); value(stroke.endedAt); value(stroke.inputType.name)
    items(stroke.points, JsonWriter::inkPoint)
}

private fun JsonReader.stroke(budget: BackupModelBudget): InkStroke = tuple {
    InkStroke(string(), long(), long(), InkInputType.valueOf(string()), items(budget, decode = JsonReader::inkPoint))
}

private fun JsonWriter.inkPoint(point: InkPoint) = tuple {
    point(point.x, point.y); value(point.elapsedMillis)
}

private fun JsonReader.inkPoint(): InkPoint = tuple { InkPoint(float(), float(), long()) }

private fun JsonWriter.image(image: ImageElement) = tuple {
    value(image.id); value(image.assetId); point(image.x, image.y); point(image.width, image.height)
    value(image.intrinsicWidth.toLong()); value(image.intrinsicHeight.toLong()); value(image.altText)
}

private fun JsonReader.image(): ImageElement = tuple {
    ImageElement(string(), string(), float(), float(), float(), float(), integer(), integer(), string())
}

private fun JsonWriter.point(x: Float, y: Float) {
    value(x.toDouble()); value(y.toDouble())
}

private inline fun JsonWriter.tuple(fields: JsonWriter.() -> Unit) {
    beginArray()
    fields()
    endArray()
}

private inline fun <T> JsonReader.tuple(fields: JsonReader.() -> T): T {
    beginArray()
    val result = fields()
    endArray()
    return result
}

private fun <T> JsonWriter.items(items: List<T>, encode: JsonWriter.(T) -> Unit) = tuple {
    items.forEach { encode(it) }
}

private fun <T> JsonReader.items(budget: BackupModelBudget, decode: JsonReader.() -> T): List<T> = tuple {
    buildList {
        while (hasNext()) {
            budget.consume()
            add(decode())
        }
    }
}

internal class BackupModelBudget {
    private var remaining = BoardBackupCodec.MAX_MODEL_ITEMS

    fun consume(count: Int = 1) {
        require(count >= 0)
        if (count > remaining) throw BackupLimitExceededException("Too many backup items")
        remaining -= count
    }

    /** Count a saved board before adding it to the export list. */
    fun consumeBoard(board: BackupBoard) {
        consume()
        val snapshot = board.snapshot
        listOf(snapshot.texts.size, snapshot.shapes.size, snapshot.arrows.size,
            snapshot.ink.size, snapshot.images.size).forEach { consume(it) }
        snapshot.ink.forEach { group ->
            consume(group.strokes.size)
            group.strokes.forEach { consume(it.points.size) }
        }
    }
}

/** Preflight before allocating any validation maps or writing the archive. */
private fun requireBackupModelBudget(boards: List<BackupBoard>) {
    val budget = BackupModelBudget()
    boards.forEach(budget::consumeBoard)
}

private fun JsonReader.string(): String {
    require(peek() == JsonToken.STRING)
    return nextString()
}

private fun JsonReader.float(): Float {
    require(peek() == JsonToken.NUMBER)
    return nextDouble().toFloat().also { require(it.isFinite()) }
}

private fun JsonReader.long(): Long {
    require(peek() == JsonToken.NUMBER)
    return nextLong()
}

private fun JsonReader.integer(): Int {
    require(peek() == JsonToken.NUMBER)
    return nextInt()
}

internal fun validateBackupBoards(boards: List<BackupBoard>) {
    require(boards.isNotEmpty()) { "No boards in backup" }
    requireBackupModelBudget(boards)
    val dimensions = mutableMapOf<String, Pair<Int, Int>>()
    boards.forEach { board ->
        validateSnapshot(board.snapshot)
        board.snapshot.images.forEach { image ->
            val size = image.intrinsicWidth to image.intrinsicHeight
            require(dimensions.getOrPut(image.assetId) { size } == size) { "Inconsistent image dimensions" }
        }
    }
}

private fun validateSnapshot(snapshot: BoardSnapshot) {
    val ids = snapshot.texts.map { it.id } + snapshot.shapes.map { it.id } +
        snapshot.arrows.map { it.id } + snapshot.ink.map { it.id } + snapshot.images.map { it.id }
    val strokeIds = snapshot.ink.flatMap { it.strokes }.map { it.id }
    require(ids.all { it.isNotBlank() } && ids.toSet().size == ids.size)
    require(strokeIds.all { it.isNotBlank() } && strokeIds.toSet().size == strokeIds.size)
    require(snapshot.texts.all { it.x.isFinite() && it.y.isFinite() })
    require(snapshot.shapes.all { (it.x + it.width).isFinite() && (it.y + it.height).isFinite() })
    val targets = (snapshot.texts.map { it.id } + snapshot.shapes.map { it.id } +
        snapshot.images.map { it.id }).toSet()
    require(snapshot.arrows.all { arrow ->
        listOf(arrow.from, arrow.to).all { it !is ArrowEnd.Attached || it.targetId in targets }
    }) { "Unknown arrow target" }
}
