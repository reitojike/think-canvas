package com.thinkcanvas.data

import com.thinkcanvas.canvas.ArrowEnd
import com.thinkcanvas.canvas.BoardSnapshot
import com.thinkcanvas.canvas.InkKind
import com.thinkcanvas.canvas.ShapeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class LargeBoardGeneratorTest {
    private val spec = LargeBoardSpec(elementCount = 1_000, inkStrokeCount = 1_003)

    @Test
    fun snapshotHasExactlyTheRequestedElementAndStrokeCounts() {
        for (case in listOf(spec, LargeBoardSpec(0, 0), LargeBoardSpec(1, 1), LargeBoardSpec(7, 12))) {
            val snapshot = LargeBoardGenerator.snapshot(case)
            assertEquals(case.label, case.elementCount, snapshot.nonInkCount())
            assertEquals(case.label, case.inkStrokeCount, snapshot.ink.sumOf { it.strokes.size })
            assertEquals(case.label, LargeBoardGenerator.inkElementCount(case.inkStrokeCount), snapshot.ink.size)
            assertTrue(case.label, snapshot.ink.all { it.strokes.size <= LargeBoardGenerator.STROKES_PER_INK_ELEMENT })
        }
    }

    @Test
    fun breakdownMixesEveryElementKind() {
        val snapshot = LargeBoardGenerator.snapshot(spec)
        assertEquals(500, snapshot.texts.size)
        assertEquals(250, snapshot.shapes.size)
        assertEquals(200, snapshot.arrows.size)
        assertEquals(50, snapshot.images.size)
        assertEquals(ShapeKind.entries.toSet(), snapshot.shapes.map { it.kind }.toSet())
        assertEquals(InkKind.entries.toSet(), snapshot.ink.map { it.kind }.toSet())
    }

    @Test
    fun sameSpecProducesSameBoardAndOtherSeedDiffers() {
        val first = LargeBoardGenerator.snapshot(spec)
        assertEquals(first, LargeBoardGenerator.snapshot(spec))
        assertNotEquals(first, LargeBoardGenerator.snapshot(spec.copy(seed = spec.seed + 1)))

        val firstRows = LargeBoardGenerator.rows(7L, first)
        val secondRows = LargeBoardGenerator.rows(7L, LargeBoardGenerator.snapshot(spec))
        assertEquals(firstRows.texts, secondRows.texts)
        assertEquals(firstRows.inkStrokes.size, secondRows.inkStrokes.size)
        // data class の equals は ByteArray を参照で比べるため、BLOB は内容で別に比べる。
        val noBlob = ByteArray(0)
        assertTrue(firstRows.inkStrokes.zip(secondRows.inkStrokes).all { (a, b) ->
            a.copy(inputs = noBlob) == b.copy(inputs = noBlob) && a.inputs.contentEquals(b.inputs)
        })
    }

    @Test
    fun identifiersAreUniqueAndArrowsPointAtExistingTargets() {
        val snapshot = LargeBoardGenerator.snapshot(spec)
        val ids = snapshot.texts.map { it.id } + snapshot.shapes.map { it.id } + snapshot.arrows.map { it.id } +
            snapshot.images.map { it.id } + snapshot.ink.map { it.id } +
            snapshot.ink.flatMap { element -> element.strokes.map { it.id } }
        assertEquals(ids.size, ids.toSet().size)

        val targets = (snapshot.texts.map { it.id } + snapshot.shapes.map { it.id } + snapshot.images.map { it.id })
            .toSet()
        val ends = snapshot.arrows.flatMap { listOf(it.from, it.to) }
        val attached = ends.filterIsInstance<ArrowEnd.Attached>()
        assertTrue(attached.all { it.targetId in targets })
        assertTrue("most arrow ends are attached", attached.size * 10 >= ends.size * 9)
        assertTrue(snapshot.arrows.all { arrow ->
            val from = arrow.from
            val to = arrow.to
            !(from is ArrowEnd.Attached && to is ArrowEnd.Attached && from.targetId == to.targetId)
        })
    }

    @Test
    fun geometryStaysInsideTheBoardWithRealisticSizes() {
        val snapshot = LargeBoardGenerator.snapshot(spec)
        val world = 0f..LargeBoardGenerator.worldSize(spec)
        snapshot.texts.forEach { assertTrue(it.x in world && it.y in world) }
        snapshot.shapes.forEach {
            assertTrue(it.x in world && it.y in world && it.x + it.width in world && it.y + it.height in world)
            assertTrue(it.width in LargeBoardGenerator.MIN_SHAPE_WIDTH..LargeBoardGenerator.MAX_SHAPE_WIDTH)
            assertTrue(it.height in LargeBoardGenerator.MIN_SHAPE_HEIGHT..LargeBoardGenerator.MAX_SHAPE_HEIGHT)
        }
        snapshot.images.forEach {
            assertTrue(it.x in world && it.y in world && it.x + it.width in world && it.y + it.height in world)
            assertTrue(maxOf(it.width, it.height) in
                LargeBoardGenerator.MIN_IMAGE_LONG_SIDE..LargeBoardGenerator.MAX_IMAGE_LONG_SIDE)
        }
        snapshot.arrows.flatMap { listOf(it.from, it.to) }.filterIsInstance<ArrowEnd.Free>()
            .forEach { assertTrue(it.x in world && it.y in world) }
    }

    @Test
    fun elementsAreSpreadAcrossTheBoardInsteadOfClustering() {
        val snapshot = LargeBoardGenerator.snapshot(spec)
        val half = LargeBoardGenerator.worldSize(spec) / 2
        val positions = snapshot.texts.map { it.x to it.y } + snapshot.shapes.map { it.x to it.y } +
            snapshot.images.map { it.x to it.y } + snapshot.ink.map { it.bounds().left to it.bounds().top }
        val quadrants = positions.groupingBy { (x, y) -> (x >= half) to (y >= half) }.eachCount()
        assertEquals(4, quadrants.size)
        // 均等なら各 25%。極端な偏りが無いことだけを確かめる。
        quadrants.values.forEach { assertTrue("quadrants=$quadrants", it * 100 >= positions.size * 15) }
    }

    @Test
    fun inkStrokesAreContinuousPointSequencesWithinOneCell() {
        val snapshot = LargeBoardGenerator.snapshot(spec)
        snapshot.ink.forEach { element ->
            val bounds = element.bounds()
            assertTrue(bounds.right - bounds.left <= LargeBoardGenerator.CELL_SIZE)
            assertTrue(bounds.bottom - bounds.top <= LargeBoardGenerator.CELL_SIZE)
            element.strokes.zipWithNext().forEach { (a, b) ->
                assertTrue("strokes in one element stay groupable", b.startedAt - a.endedAt in 0..1_500)
            }
            element.strokes.forEach { stroke ->
                assertTrue(stroke.points.size in
                    LargeBoardGenerator.MIN_POINTS_PER_STROKE..LargeBoardGenerator.MAX_POINTS_PER_STROKE)
                assertEquals(stroke.startedAt + stroke.points.last().elapsedMillis, stroke.endedAt)
                stroke.points.zipWithNext().forEach { (a, b) ->
                    assertEquals(LargeBoardGenerator.POINT_INTERVAL_MS, b.elapsedMillis - a.elapsedMillis)
                    assertTrue(hypot(b.x - a.x, b.y - a.y) <= LargeBoardGenerator.MAX_POINT_STEP + 0.001f)
                }
            }
        }
        val pointCounts = snapshot.ink.flatMap { element -> element.strokes.map { it.points.size } }
        assertTrue("point counts vary", pointCounts.toSet().size > 10)
    }

    @Test
    fun rowsMatchTheSnapshotOneToOne() {
        val snapshot = LargeBoardGenerator.snapshot(spec)
        val rows = LargeBoardGenerator.rows(42L, snapshot)
        assertEquals(snapshot.texts, rows.texts.map { it.toModel() })
        assertEquals(snapshot.shapes, rows.shapes.map { it.toModel() })
        assertEquals(snapshot.arrows, rows.arrows.map { it.toModel() })
        assertEquals(snapshot.images, rows.images.map { it.toModel() })
        assertEquals(spec.elementCount, rows.nonInkCount)
        assertEquals(spec.inkStrokeCount, rows.inkStrokes.size)
        assertTrue(rows.texts.all { it.boardId == 42L } && rows.inkStrokes.all { it.boardId == 42L })

        val strokes = snapshot.ink.flatMap { element ->
            element.strokes.mapIndexed { index, stroke -> Triple(element, index, stroke) }
        }
        rows.inkStrokes.zip(strokes).forEach { (row, expected) ->
            val (element, index, stroke) = expected
            assertEquals(stroke.id, row.id)
            assertEquals(element.id, row.groupId)
            assertEquals(index, row.sequence)
            assertEquals(element.kind.name, row.kind)
            assertEquals(stroke.inputType.name, row.inputType)
            assertEquals(LargeBoardGenerator.estimatedInkBlobBytes(stroke.points.size), row.inputs.size)
        }
    }

    private fun BoardSnapshot.nonInkCount(): Int = texts.size + shapes.size + arrows.size + images.size
}
