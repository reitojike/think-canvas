package com.thinkcanvas.data

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Locale

class ReplaceAllBenchmarkTest {
    private data class BenchmarkCase(
        val label: String,
        val nonInkElements: Int,
        val inkStrokes: Int,
    )

    private data class TimingStats(
        val samplesMs: List<Double>,
        val medianMs: Double,
    ) {
        fun formatSamples(): String =
            samplesMs.joinToString(", ") { String.format(Locale.US, "%.2f", it) }

        fun formatMedian(): String = String.format(Locale.US, "%.2f", medianMs)
    }

    private data class BreakdownStats(
        val clearAll: TimingStats,
        val putNonInk: TimingStats,
        val putInk: TimingStats,
        val setUpdatedAt: TimingStats,
    )

    @Test
    fun generatorIsDeterministicAndProducesValidRows() {
        val first = BenchmarkBoardGenerator.generate(boardId = 1L, nonInkElementCount = 100, inkStrokeCount = 100)
        val second = BenchmarkBoardGenerator.generate(boardId = 1L, nonInkElementCount = 100, inkStrokeCount = 100)
        assertEquals(first.texts, second.texts)
        assertEquals(first.shapes, second.shapes)
        assertEquals(first.arrows, second.arrows)
        assertEquals(first.images, second.images)
        assertEquals(first.inkStrokes.size, second.inkStrokes.size)
        assertTrue(first.inkStrokes.zip(second.inkStrokes).all { (a, b) ->
            a.id == b.id && a.groupId == b.groupId && a.inputs.contentEquals(b.inputs)
        })
        assertEquals(100, first.nonInkCount)
        assertEquals(200, first.totalRowCount)
        first.texts.forEach { it.toModel() }
        first.shapes.forEach { it.toModel() }
        first.arrows.forEach { it.toModel() }
        first.images.forEach { it.toModel() }
    }

    @Test
    fun benchmarkReplaceAllWithBoardIdIndex() {
        runBlocking {
            withTempDatabase(dropBoardIndices = false) { dbFile, database ->
                assertBoardIndicesState(dbFile, expectedPresent = true)
                logEnvironmentHeader("WITH_BOARD_ID_INDEX (schema v5)", dbFile)
                for (case in CORE_CASES) {
                    val stats = measureSingleBoardReplaceAll(database.canvasDao(), case)
                    logCaseResult("indexed", case, stats)
                }
            }
        }
    }

    @Test
    fun benchmarkReplaceAllWithoutBoardIdIndexComparison() {
        runBlocking {
            withTempDatabase(dropBoardIndices = true) { dbFile, database ->
                assertBoardIndicesState(dbFile, expectedPresent = false)
                logEnvironmentHeader("WITHOUT_BOARD_ID_INDEX (test DB indices dropped)", dbFile)
                for (case in CORE_CASES) {
                    val stats = measureSingleBoardReplaceAll(database.canvasDao(), case)
                    logCaseResult("no_index", case, stats)
                }
            }
        }
    }

    @Test
    fun benchmarkMultiBoardIndexImpact() {
        runBlocking {
            val targetCase = BenchmarkCase("multi_target100_ink100_bg10000", 100, 100)
            withTempDatabase(dropBoardIndices = false) { dbFile, database ->
                assertBoardIndicesState(dbFile, expectedPresent = true)
                val stats = measureMultiBoardReplaceAll(database.canvasDao(), targetCase)
                logCaseResult("multi_indexed", targetCase, stats)
            }
            withTempDatabase(dropBoardIndices = true) { dbFile, database ->
                assertBoardIndicesState(dbFile, expectedPresent = false)
                val stats = measureMultiBoardReplaceAll(database.canvasDao(), targetCase)
                logCaseResult("multi_no_index", targetCase, stats)
            }
        }
    }

    @Test
    fun benchmarkMaxCaseBreakdown() {
        runBlocking {
            withTempDatabase(dropBoardIndices = false) { dbFile, database ->
                assertBoardIndicesState(dbFile, expectedPresent = true)
                val maxCase = CORE_CASES.last()
                val breakdown = measureBreakdown(database.canvasDao(), maxCase)
                println(
                    "BENCH_BREAKDOWN case=${maxCase.label} note=separate_dao_transactions " +
                        "clear_median_ms=${breakdown.clearAll.formatMedian()} " +
                        "clear_runs_ms=[${breakdown.clearAll.formatSamples()}] " +
                        "put_non_ink_median_ms=${breakdown.putNonInk.formatMedian()} " +
                        "put_non_ink_runs_ms=[${breakdown.putNonInk.formatSamples()}] " +
                        "put_ink_median_ms=${breakdown.putInk.formatMedian()} " +
                        "put_ink_runs_ms=[${breakdown.putInk.formatSamples()}] " +
                        "set_updated_at_median_ms=${breakdown.setUpdatedAt.formatMedian()} " +
                        "set_updated_at_runs_ms=[${breakdown.setUpdatedAt.formatSamples()}]",
                )
            }
        }
    }

    private suspend fun measureSingleBoardReplaceAll(dao: CanvasDao, case: BenchmarkCase): TimingStats {
        val board = dao.createBoard(case.label)
        val initial = BenchmarkBoardGenerator.generate(
            boardId = board.id,
            nonInkElementCount = case.nonInkElements,
            inkStrokeCount = case.inkStrokes,
            seed = BenchmarkBoardGenerator.DEFAULT_SEED + case.nonInkElements + case.inkStrokes,
        )
        executeReplaceAll(dao, board.id, initial)

        val stats = runTimedIterations(board.id, dao, initial)
        assertPersistedCounts(dao, board.id, initial)
        assertTrue(dao.deleteBoard(board.id))
        return stats
    }

    private suspend fun measureMultiBoardReplaceAll(dao: CanvasDao, targetCase: BenchmarkCase): TimingStats {
        val backgroundBoards = List(BACKGROUND_BOARD_COUNT) { idx ->
            val bgBoard = dao.createBoard("bg-$idx")
            val bgRows = BenchmarkBoardGenerator.generate(
                boardId = bgBoard.id,
                nonInkElementCount = BACKGROUND_NON_INK_PER_BOARD,
                inkStrokeCount = BACKGROUND_INK_PER_BOARD,
                seed = BenchmarkBoardGenerator.DEFAULT_SEED + 10_000L + idx,
            )
            executeReplaceAll(dao, bgBoard.id, bgRows)
            bgBoard.id to bgRows
        }

        val targetBoard = dao.createBoard(targetCase.label)
        val initial = BenchmarkBoardGenerator.generate(
            boardId = targetBoard.id,
            nonInkElementCount = targetCase.nonInkElements,
            inkStrokeCount = targetCase.inkStrokes,
            seed = BenchmarkBoardGenerator.DEFAULT_SEED + 20_000L,
        )
        executeReplaceAll(dao, targetBoard.id, initial)

        val stats = runTimedIterations(targetBoard.id, dao, initial)
        assertPersistedCounts(dao, targetBoard.id, initial)
        for ((bgId, bgRows) in backgroundBoards) {
            assertPersistedCounts(dao, bgId, bgRows)
        }
        return stats
    }

    private suspend fun runTimedIterations(
        boardId: Long,
        dao: CanvasDao,
        initial: BenchmarkBoardRows,
    ): TimingStats {
        var current = initial
        repeat(WARMUP_ITERATIONS) { step ->
            current = BenchmarkBoardGenerator.withFirstTextMoved(current, dx = 1f, dy = step.toFloat())
            executeReplaceAll(dao, boardId, current)
        }
        val previousUpdatedAt = requireNotNull(dao.board(boardId)).updatedAt

        val samplesMs = MutableList(MEASURED_ITERATIONS) { 0.0 }
        for (iteration in 0 until MEASURED_ITERATIONS) {
            current = BenchmarkBoardGenerator.withFirstTextMoved(current, dx = 1f, dy = 0.5f)
            val elapsedNs = measureElapsedNanos {
                executeReplaceAll(dao, boardId, current)
            }
            samplesMs[iteration] = elapsedNs / NANOS_PER_MILLI
        }

        val finalUpdatedAt = requireNotNull(dao.board(boardId)).updatedAt
        assertTrue(finalUpdatedAt > previousUpdatedAt)
        assertEquals(current.texts.first().x, dao.elements(boardId).first().x)
        return toTimingStats(samplesMs)
    }

    private suspend fun measureBreakdown(dao: CanvasDao, case: BenchmarkCase): BreakdownStats {
        val board = dao.createBoard("breakdown-${case.label}")
        val rows = BenchmarkBoardGenerator.generate(
            boardId = board.id,
            nonInkElementCount = case.nonInkElements,
            inkStrokeCount = case.inkStrokes,
            seed = BenchmarkBoardGenerator.DEFAULT_SEED + 30_000L,
        )
        executeReplaceAll(dao, board.id, rows)

        val clearSamples = mutableListOf<Double>()
        val putNonInkSamples = mutableListOf<Double>()
        val putInkSamples = mutableListOf<Double>()
        val updatedAtSamples = mutableListOf<Double>()

        repeat(WARMUP_ITERATIONS + MEASURED_ITERATIONS) { iteration ->
            val clearNs = measureElapsedNanos { clearAllTables(dao, board.id) }
            if (iteration == WARMUP_ITERATIONS) {
                assertEquals(0, dao.elements(board.id).size)
                assertEquals(0, dao.inkStrokes(board.id).size)
            }
            val putNonInkNs = measureElapsedNanos { putNonInkTables(dao, rows) }
            val putInkNs = measureElapsedNanos { dao.putInkStrokes(rows.inkStrokes) }
            val updatedAtNs = measureElapsedNanos { dao.setUpdatedAt(board.id, dao.nextUpdateTime()) }

            if (iteration >= WARMUP_ITERATIONS) {
                clearSamples += clearNs / NANOS_PER_MILLI
                putNonInkSamples += putNonInkNs / NANOS_PER_MILLI
                putInkSamples += putInkNs / NANOS_PER_MILLI
                updatedAtSamples += updatedAtNs / NANOS_PER_MILLI
            }
        }
        assertPersistedCounts(dao, board.id, rows)
        return BreakdownStats(
            clearAll = toTimingStats(clearSamples),
            putNonInk = toTimingStats(putNonInkSamples),
            putInk = toTimingStats(putInkSamples),
            setUpdatedAt = toTimingStats(updatedAtSamples),
        )
    }

    private suspend fun executeReplaceAll(dao: CanvasDao, boardId: Long, rows: BenchmarkBoardRows) {
        dao.replaceAll(
            boardId = boardId,
            elements = rows.texts,
            spatialElements = rows.shapes,
            arrows = rows.arrows,
            inkStrokes = rows.inkStrokes,
            images = rows.images,
        )
    }

    private suspend fun clearAllTables(dao: CanvasDao, boardId: Long) {
        dao.clearElements(boardId)
        dao.clearSpatialElements(boardId)
        dao.clearArrows(boardId)
        dao.clearInkStrokes(boardId)
        dao.clearImages(boardId)
    }

    private suspend fun putNonInkTables(dao: CanvasDao, rows: BenchmarkBoardRows) {
        dao.putElements(rows.texts)
        dao.putSpatialElements(rows.shapes)
        dao.putArrows(rows.arrows)
        dao.putImages(rows.images)
    }

    private suspend fun assertPersistedCounts(dao: CanvasDao, boardId: Long, expected: BenchmarkBoardRows) {
        assertEquals(expected.texts.size, dao.elements(boardId).size)
        assertEquals(expected.shapes.size, dao.spatialElements(boardId).size)
        assertEquals(expected.arrows.size, dao.arrows(boardId).size)
        assertEquals(expected.inkStrokes.size, dao.inkStrokes(boardId).size)
        assertEquals(expected.images.size, dao.images(boardId).size)
    }

    private suspend fun withTempDatabase(
        dropBoardIndices: Boolean,
        block: suspend (File, CanvasDatabase) -> Unit,
    ) {
        val dir = Files.createTempDirectory("think-canvas-replace-all-bench-").toFile()
        val dbFile = File(dir, "bench.db")
        try {
            if (dropBoardIndices) {
                val initDb = openDatabase(dbFile)
                initDb.canvasDao().boards()
                initDb.close()
                BundledSQLiteDriver().open(dbFile.absolutePath).use { raw ->
                    for (table in INDEXED_TABLES) {
                        raw.execSQL("DROP INDEX index_${table}_boardId")
                    }
                }
            }
            val database = openDatabase(dbFile)
            try {
                // Room initializes tables/indices lazily on first query.
                database.canvasDao().boards()
                block(dbFile, database)
            } finally {
                database.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun openDatabase(dbFile: File): CanvasDatabase =
        Room.databaseBuilder<CanvasDatabase>(dbFile.absolutePath)
            .setDriver(BundledSQLiteDriver())
            .build()

    private fun assertBoardIndicesState(dbFile: File, expectedPresent: Boolean) {
        BundledSQLiteDriver().open(dbFile.absolutePath).use { db ->
            for (table in INDEXED_TABLES) {
                db.prepare("PRAGMA index_info(index_${table}_boardId)").use { stmt ->
                    if (expectedPresent) {
                        assertTrue("Expected boardId index on $table", stmt.step())
                        assertEquals("boardId", stmt.getText(2))
                    } else {
                        assertFalse("Expected no boardId index on $table", stmt.step())
                    }
                }
            }
        }
    }

    private fun logEnvironmentHeader(label: String, dbFile: File) {
        BundledSQLiteDriver().open(dbFile.absolutePath).use { db ->
            val userVersion = querySingleText(db, "PRAGMA user_version")
            val journalMode = querySingleText(db, "PRAGMA journal_mode")
            val synchronous = querySingleText(db, "PRAGMA synchronous")
            val deletePlan = queryDeletePlan(db)
            println(
                "BENCH_ENV mode=$label user_version=$userVersion journal_mode=$journalMode " +
                    "synchronous=$synchronous delete_plan=[$deletePlan] " +
                    "warmup=$WARMUP_ITERATIONS runs=$MEASURED_ITERATIONS " +
                    "ink_blob_bytes=${BenchmarkBoardGenerator.DEFAULT_INK_BLOB_BYTES}",
            )
        }
    }

    private fun querySingleText(db: androidx.sqlite.SQLiteConnection, sql: String): String =
        db.prepare(sql).use { stmt -> if (stmt.step()) stmt.getText(0) else "unknown" }

    private fun queryDeletePlan(db: androidx.sqlite.SQLiteConnection): String =
        db.prepare("EXPLAIN QUERY PLAN DELETE FROM text_elements WHERE boardId = 1").use { stmt ->
            val plans = mutableListOf<String>()
            while (stmt.step()) {
                plans += stmt.getText(EXPLAIN_DETAIL_COLUMN)
            }
            plans.joinToString(" | ")
        }

    private fun logCaseResult(mode: String, case: BenchmarkCase, stats: TimingStats) {
        println(
            "BENCH_RESULT mode=$mode case=${case.label} non_ink=${case.nonInkElements} " +
                "ink=${case.inkStrokes} total_rows=${case.nonInkElements + case.inkStrokes} " +
                "median_ms=${stats.formatMedian()} runs_ms=[${stats.formatSamples()}]",
        )
    }

    private inline fun measureElapsedNanos(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return System.nanoTime() - start
    }

    private fun toTimingStats(samplesMs: List<Double>): TimingStats {
        val sorted = samplesMs.sorted()
        val middle = sorted.size / 2
        val median = if (sorted.size % 2 == 1) {
            sorted[middle]
        } else {
            (sorted[middle - 1] + sorted[middle]) / 2.0
        }
        return TimingStats(samplesMs = samplesMs, medianMs = median)
    }

    companion object {
        private const val WARMUP_ITERATIONS = 2
        private const val MEASURED_ITERATIONS = 5
        private const val NANOS_PER_MILLI = 1_000_000.0
        private const val EXPLAIN_DETAIL_COLUMN = 3
        private const val BACKGROUND_BOARD_COUNT = 4
        private const val BACKGROUND_NON_INK_PER_BOARD = 1_250
        private const val BACKGROUND_INK_PER_BOARD = 1_250

        private val INDEXED_TABLES = listOf(
            "text_elements",
            "spatial_elements",
            "arrow_elements",
            "ink_strokes",
            "image_elements",
        )

        private val CORE_CASES = listOf(
            BenchmarkCase("e100_ink0", nonInkElements = 100, inkStrokes = 0),
            BenchmarkCase("e100_ink100", nonInkElements = 100, inkStrokes = 100),
            BenchmarkCase("e1000_ink0", nonInkElements = 1_000, inkStrokes = 0),
            BenchmarkCase("e1000_ink1000", nonInkElements = 1_000, inkStrokes = 1_000),
            BenchmarkCase("e5000_ink0", nonInkElements = 5_000, inkStrokes = 0),
            BenchmarkCase("e5000_ink5000", nonInkElements = 5_000, inkStrokes = 5_000),
        )
    }
}
