package com.thinkcanvas.data

import android.content.SharedPreferences
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.thinkcanvas.canvas.BoardSnapshot
import com.thinkcanvas.image.ImageAssetStore
import com.thinkcanvas.image.ImageImportCheckpoint
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.time.OffsetDateTime
import java.util.Locale

/**
 * 大きなボードの保存と一覧読み込みの所要時間を JVM 上で測る計測テストです。
 *
 * 速さの合格ラインでは落としません（環境で値がぶれるため）。代わりに、指定した大きさのボードを
 * 実際に保存し、読み戻した件数と内容が保存したものと一致することを確かめます。
 * 結果は標準出力の `PERF_JVM` 行と [REPORT_FILE]（TSV、追記）へ ms 単位で残し、再実行の結果と比べられます。
 *
 * 2つの層で測ります。
 * - `dao`: [CanvasStore.save] が使う [CanvasDao.replaceAll] と、[CanvasStore.boardsWithContent] が発行する
 *   6つの SELECT。Ink の行を含みます。Ink の BLOB は JVM 用の近似で、BLOB の復号は含みません。
 * - `store`: [CanvasStore.save] と [CanvasStore.boardsWithContent] をそのまま通します。JVM では
 *   androidx.ink の native ライブラリを読み込めず Ink を符号化・復号できないため、Ink を除いたボードで測ります。
 */
class BoardPersistenceBenchmarkTest {
    private data class Timing(val samplesMs: List<Double>) {
        val medianMs: Double = samplesMs.sorted().let { sorted ->
            val middle = sorted.size / 2
            if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2.0
        }
    }

    private data class ListCounts(
        val boards: Int,
        val texts: Int,
        val shapes: Int,
        val arrows: Int,
        val inkStrokes: Int,
        val inkElements: Int,
        val images: Int,
    )

    @Test
    fun benchmarkDatabaseSaveAndListReadForLargeBoards() {
        runBlocking {
            for (spec in STAGES) {
                withDatabase { database ->
                    val dao = database.canvasDao()
                    val board = dao.createBoard(spec.label)
                    val snapshot = LargeBoardGenerator.snapshot(spec)
                    val rows = LargeBoardGenerator.rows(board.id, snapshot)
                    assertEquals(spec.elementCount, rows.nonInkCount)
                    assertEquals(spec.inkStrokeCount, rows.inkStrokes.size)

                    val save = measure { replaceAll(dao, board.id, rows) }
                    val expected = ListCounts(1, rows.texts.size, rows.shapes.size, rows.arrows.size,
                        rows.inkStrokes.size, snapshot.ink.size, rows.images.size)
                    var read: ListCounts? = null
                    val listRead = measure { read = readListQueries(dao) }
                    assertEquals(expected, read)
                    assertSameRows(rows, dao, board.id)

                    record("dao", spec, snapshot, "save", save)
                    record("dao", spec, snapshot, "list_read", listRead)
                }
            }
        }
    }

    @Test
    fun benchmarkCanvasStoreSaveAndListReadForLargeBoardsWithoutInk() {
        runBlocking {
            for (spec in STAGES) {
                val elementsOnly = LargeBoardSpec(spec.elementCount, inkStrokeCount = 0, seed = spec.seed)
                val snapshot = LargeBoardGenerator.snapshot(elementsOnly)
                assertTrue(snapshot.ink.isEmpty())
                withStore { store ->
                    val save = measure { store.save(BOARD_ID, snapshot).await() }
                    var listed: List<StoredBoard> = emptyList()
                    val listRead = measure { listed = store.boardsWithContent() }

                    val loaded = listed.single().snapshot
                    assertEquals(BOARD_ID, listed.single().details.id)
                    assertSameContent(snapshot, loaded)

                    record("store", elementsOnly, snapshot, "save", save)
                    record("store", elementsOnly, snapshot, "list_read", listRead)
                }
            }
        }
    }

    private suspend fun replaceAll(dao: CanvasDao, boardId: Long, rows: BenchmarkBoardRows) {
        dao.replaceAll(boardId, rows.texts, rows.shapes, rows.arrows, rows.inkStrokes, rows.images)
    }

    /** [CanvasStore.boardsWithContent] と同じ問い合わせと振り分け。Ink は復号せず、線をまとめる所までを行う。 */
    private suspend fun readListQueries(dao: CanvasDao): ListCounts {
        val boards = dao.boards()
        val texts = dao.allTexts().groupBy { it.boardId }
        val shapes = dao.allShapes().groupBy { it.boardId }
        val arrows = dao.allArrows().groupBy { it.boardId }
        val ink = dao.allInkStrokes().groupBy { it.boardId }
        val images = dao.allImages().groupBy { it.boardId }
        val snapshots = boards.map { board ->
            BoardSnapshot(
                texts = texts[board.id].orEmpty().map { it.toModel() },
                shapes = shapes[board.id].orEmpty().map { it.toModel() },
                arrows = arrows[board.id].orEmpty().map { it.toModel() },
                images = images[board.id].orEmpty().map { it.toModel() },
            )
        }
        val inkGroups = boards.flatMap { board ->
            ink[board.id].orEmpty().groupBy { it.groupId }.values.map { group -> group.sortedBy { it.sequence } }
        }
        return ListCounts(
            boards = boards.size,
            texts = snapshots.sumOf { it.texts.size },
            shapes = snapshots.sumOf { it.shapes.size },
            arrows = snapshots.sumOf { it.arrows.size },
            inkStrokes = inkGroups.sumOf { it.size },
            inkElements = inkGroups.size,
            images = snapshots.sumOf { it.images.size },
        )
    }

    /**
     * 保存した各行と、DAO から読み戻した各行を ID で突き合わせて全項目を比べる。計測区間の外で呼ぶこと。
     *
     * テキスト・図形・矢印・画像の行は値だけを持つ data class なので equals で全項目を比べる。
     * Ink の行は inputs（ByteArray）を持ち、data class の equals では配列が参照で比べられるため、
     * inputs 以外の項目は inputs を同じ空配列に置き換えた copy 同士の equals で、inputs はバイト列の内容
     * （assertArrayEquals。内部で java.util.Arrays.equals を使う）で比べる。
     */
    private suspend fun assertSameRows(expected: BenchmarkBoardRows, dao: CanvasDao, boardId: Long) {
        assertSameRowsById("texts", expected.texts, dao.allTexts().filter { it.boardId == boardId }) { it.id }
        assertSameRowsById("shapes", expected.shapes, dao.allShapes().filter { it.boardId == boardId }) { it.id }
        assertSameRowsById("arrows", expected.arrows, dao.allArrows().filter { it.boardId == boardId }) { it.id }
        assertSameRowsById("images", expected.images, dao.allImages().filter { it.boardId == boardId }) { it.id }

        val actualInk = dao.allInkStrokes().filter { it.boardId == boardId }.associateBy { it.id }
        assertEquals("inkStrokes の件数", expected.inkStrokes.size, actualInk.size)
        assertEquals("inkStrokes の ID", expected.inkStrokes.map { it.id }.toSet(), actualInk.keys)
        for (saved in expected.inkStrokes) {
            val loaded = actualInk.getValue(saved.id)
            assertEquals("inkStrokes ${saved.id} の inputs 以外の項目",
                saved.copy(inputs = NO_INPUTS), loaded.copy(inputs = NO_INPUTS))
            assertTrue("inkStrokes ${saved.id} の inputs が空", saved.inputs.isNotEmpty())
            assertArrayEquals("inkStrokes ${saved.id} の inputs", saved.inputs, loaded.inputs)
        }
    }

    private fun <T> assertSameRowsById(label: String, expected: List<T>, actual: List<T>, id: (T) -> String) {
        val actualById = actual.associateBy(id)
        assertEquals("$label の件数", expected.size, actual.size)
        assertEquals("$label の ID", expected.map(id).toSet(), actualById.keys)
        for (saved in expected) {
            assertEquals("$label ${id(saved)} の内容", saved, actualById.getValue(id(saved)))
        }
    }

    private fun assertSameContent(expected: BoardSnapshot, actual: BoardSnapshot) {
        assertEquals(expected.texts.size, actual.texts.size)
        assertEquals(expected.shapes.size, actual.shapes.size)
        assertEquals(expected.arrows.size, actual.arrows.size)
        assertEquals(expected.images.size, actual.images.size)
        assertEquals(expected.texts.toSet(), actual.texts.toSet())
        assertEquals(expected.shapes.toSet(), actual.shapes.toSet())
        assertEquals(expected.arrows.toSet(), actual.arrows.toSet())
        assertEquals(expected.images.toSet(), actual.images.toSet())
    }

    private suspend fun measure(block: suspend () -> Unit): Timing {
        repeat(WARMUP_ITERATIONS) { block() }
        return Timing(List(MEASURED_ITERATIONS) {
            val start = System.nanoTime()
            block()
            (System.nanoTime() - start) / NANOS_PER_MILLI
        })
    }

    private suspend fun withDatabase(block: suspend (CanvasDatabase) -> Unit) {
        val dir = Files.createTempDirectory("think-canvas-perf-dao-").toFile()
        val database = Room.databaseBuilder<CanvasDatabase>(File(dir, "perf.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .build()
        try {
            block(database)
        } finally {
            database.close()
            dir.deleteRecursively()
        }
    }

    private suspend fun withStore(block: suspend (CanvasStore) -> Unit) {
        val dir = Files.createTempDirectory("think-canvas-perf-store-").toFile()
        val database = Room.databaseBuilder<CanvasDatabase>(File(dir, "thinkcanvas.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .build()
        try {
            val dao = database.canvasDao()
            dao.putBoard(BoardRow(id = BOARD_ID))
            val preferences = Proxy.newProxyInstance(
                SharedPreferences::class.java.classLoader,
                arrayOf(SharedPreferences::class.java),
            ) { _, _, _ -> error("SharedPreferences is not used in this benchmark") } as SharedPreferences
            val store = CanvasStore(
                openFileDescriptor = { _, _ -> null },
                imageAssets = ImageAssetStore(File(dir, "image-assets")),
                imageCheckpoint = ImageImportCheckpoint(File(dir, "image-import")),
                dao = dao,
                preferences = preferences,
            )
            // 起動時の画像回収を計測の前に終わらせる。
            store.boards()
            block(store)
        } finally {
            database.close()
            dir.deleteRecursively()
        }
    }

    private fun record(layer: String, spec: LargeBoardSpec, snapshot: BoardSnapshot, metric: String, timing: Timing) {
        val inkPoints = snapshot.ink.sumOf { element -> element.strokes.sumOf { it.points.size } }
        val fields = linkedMapOf(
            "run_at" to RUN_AT,
            "layer" to layer,
            "stage" to spec.label,
            "elements" to spec.elementCount.toString(),
            "ink_strokes" to spec.inkStrokeCount.toString(),
            "ink_elements" to snapshot.ink.size.toString(),
            "ink_points" to inkPoints.toString(),
            "metric" to metric,
            "median_ms" to format(timing.medianMs),
            "min_ms" to format(timing.samplesMs.min()),
            "max_ms" to format(timing.samplesMs.max()),
            "runs_ms" to timing.samplesMs.joinToString(",") { format(it) },
            "warmup" to WARMUP_ITERATIONS.toString(),
            "java" to System.getProperty("java.version"),
            "os" to "${System.getProperty("os.name")}/${System.getProperty("os.arch")}",
            "cpus" to Runtime.getRuntime().availableProcessors().toString(),
        )
        println("PERF_JVM " + fields.entries.joinToString(" ") { (key, value) -> "$key=$value" })
        REPORT_FILE.parentFile?.mkdirs()
        if (!REPORT_FILE.exists()) REPORT_FILE.writeText(fields.keys.joinToString("\t") + "\n")
        REPORT_FILE.appendText(fields.values.joinToString("\t") + "\n")
    }

    private fun format(value: Double): String = String.format(Locale.US, "%.2f", value)

    companion object {
        private const val BOARD_ID = 1L
        private const val WARMUP_ITERATIONS = 2
        private const val MEASURED_ITERATIONS = 5
        private const val NANOS_PER_MILLI = 1_000_000.0
        private val NO_INPUTS = ByteArray(0)

        /** Gradle の単体テストは module のディレクトリで動くため、app/build/reports/perf に残る。 */
        private val REPORT_FILE = File("build/reports/perf/board-persistence-jvm.tsv")
        private val RUN_AT: String = OffsetDateTime.now().toString()

        private val STAGES = listOf(
            LargeBoardSpec(elementCount = 100, inkStrokeCount = 100),
            LargeBoardSpec(elementCount = 1_000, inkStrokeCount = 1_000),
            LargeBoardSpec(elementCount = 5_000, inkStrokeCount = 5_000),
        )
    }
}
