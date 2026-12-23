package com.thinkcanvas.data

import android.content.SharedPreferences
import androidx.room3.Room
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import com.thinkcanvas.canvas.ArrowElement
import com.thinkcanvas.canvas.ArrowEnd
import com.thinkcanvas.canvas.ShapeElement
import com.thinkcanvas.canvas.ShapeKind
import com.thinkcanvas.canvas.TextElement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.thinkcanvas.canvas.BoardSnapshot
import com.thinkcanvas.canvas.ImageElement
import com.thinkcanvas.image.ImageAssetStore
import com.thinkcanvas.image.ImageImportCheckpoint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class CanvasStoreTest {
    private class Fixture(
        val store: CanvasStore,
        val imageAssets: ImageAssetStore,
        val collectCount: AtomicInteger,
        val boardGate: AtomicReference<Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>?>,
        private val cleanup: () -> Unit,
    ) : AutoCloseable {
        override fun close() = cleanup()
    }

    private fun assetFile(rootDir: File, assetId: String): File =
        File(File(rootDir, "image-assets"), "$assetId.img")

    private fun createAssetFile(rootDir: File, assetId: String): File =
        assetFile(rootDir, assetId).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }

    private fun openFixture(
        rootDir: File,
        driver: SQLiteDriver = BundledSQLiteDriver(),
        boardCount: Int = 1,
    ): Fixture {
        val dbFile = File(rootDir, "thinkcanvas.db")
        val assetsDir = File(rootDir, "image-assets")
        val checkpointDir = File(rootDir, "image-import")
        val database = Room.databaseBuilder<CanvasDatabase>(dbFile.absolutePath)
            .setDriver(driver)
            .build()
        val realDao = database.canvasDao()
        runBlocking { for (id in 1..boardCount) realDao.putBoard(BoardRow(id = id.toLong())) }

        val collectCount = AtomicInteger(0)
        val boardGate = AtomicReference<Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>?>(null)
        val countingDao = object : CanvasDao by realDao {
            override suspend fun allImageAssetIds(): List<String> {
                collectCount.incrementAndGet()
                return realDao.allImageAssetIds()
            }

            override suspend fun boards(): List<BoardRow> {
                boardGate.getAndSet(null)?.let { (entered, release) ->
                    entered.complete(Unit)
                    release.await()
                }
                return realDao.boards()
            }
        }
        val preferences = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, _, _ -> error("SharedPreferences is not used in this test") } as SharedPreferences
        val imageAssets = ImageAssetStore(assetsDir)
        val store = CanvasStore(
            openFileDescriptor = { _, _ -> null },
            imageAssets = imageAssets,
            imageCheckpoint = ImageImportCheckpoint(checkpointDir),
            dao = countingDao,
            preferences = preferences,
        )
        runBlocking { store.boards() }
        collectCount.set(0)
        return Fixture(store, imageAssets, collectCount, boardGate) {
            database.close()
            rootDir.deleteRecursively()
        }
    }

    private fun imageElement(assetId: String = UUID.randomUUID().toString()) = ImageElement(
        assetId = assetId,
        x = 10f,
        y = 20f,
        width = 200f,
        height = 100f,
        intrinsicWidth = 400,
        intrinsicHeight = 200,
    )

    @Test
    fun listMatchesIndividualReadsInSixSelectsWithEmptyAndPopulatedBoards() {
        val selects = AtomicInteger()
        val driver = object : SQLiteDriver {
            override fun open(fileName: String): SQLiteConnection {
                val connection = BundledSQLiteDriver().open(fileName)
                return object : SQLiteConnection by connection {
                    override fun prepare(sql: String): SQLiteStatement {
                        val statement = connection.prepare(sql)
                        if (!sql.startsWith("SELECT", ignoreCase = true)) return statement
                        // Room は準備済み文を再利用するため、空の結果を含めて実行ごとの最初の step を数える。
                        return object : SQLiteStatement by statement {
                            private var started = false

                            override fun step(): Boolean {
                                if (!started) selects.incrementAndGet()
                                started = true
                                return statement.step()
                            }

                            override fun reset() {
                                statement.reset()
                                started = false
                            }
                        }
                    }
                }
            }
        }
        for (count in listOf(1, 20)) {
            val root = Files.createTempDirectory("board-list").toFile()
            openFixture(root, driver, count).use { fixture ->
                runBlocking {
                    val store = fixture.store
                    for (id in 1L until count.toLong()) {
                        val image = imageElement()
                        store.save(id, BoardSnapshot(
                            texts = listOf("後", "前").map { TextElement(text = "$id$it", x = 1f, y = 2f) },
                            shapes = listOf(ShapeElement(kind = ShapeKind.RECTANGLE,
                                x = 1f, y = 2f, width = 50f, height = 60f)),
                            arrows = listOf(ArrowElement(
                                from = ArrowEnd.Attached(image.id, 1f, .5f), to = ArrowEnd.Free(30f, 40f))),
                            images = listOf(image),
                        )).await()
                    }
                    val expected = store.boards().map { store.savedBoard(it.id) }
                    selects.set(0)
                    val listed = store.boardsWithContent()
                    assertEquals(expected, listed)
                    assertEquals(6, selects.get())
                }
            }
        }
    }

    @Test
    fun saveCollectsImagesOnceAndReclaimsUnreferencedAssets() {
        val rootDir = Files.createTempDirectory("think-canvas-store-").toFile()
        openFixture(rootDir).use { fixture ->
            runBlocking {
                val kept = imageElement()
                val staleId = UUID.randomUUID().toString()
                createAssetFile(rootDir, kept.assetId)
                createAssetFile(rootDir, staleId)

                fixture.store.save(1L, BoardSnapshot(images = listOf(kept))).await()
                fixture.store.boards()

                assertEquals(1, fixture.collectCount.get())
                assertTrue(assetFile(rootDir, kept.assetId).exists())
                assertFalse(assetFile(rootDir, staleId).exists())

                fixture.collectCount.set(0)
                fixture.store.save(1L, BoardSnapshot()).await()
                fixture.store.boards()

                assertEquals(1, fixture.collectCount.get())
                assertFalse(assetFile(rootDir, kept.assetId).exists())
            }
        }
    }

    @Test
    fun saveProtectsQueuedAssetUntilSaveCompletesAndFailedSaveReleasesPin() {
        val rootDir = Files.createTempDirectory("think-canvas-store-").toFile()
        openFixture(rootDir).use { fixture ->
            runBlocking {
                val queued = imageElement()
                createAssetFile(rootDir, queued.assetId)
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                fixture.boardGate.set(entered to release)

                val blocker = async { fixture.store.boards() }
                entered.await()

                val save = fixture.store.save(1L, BoardSnapshot(images = listOf(queued)))
                fixture.imageAssets.collect(emptySet())
                assertTrue(assetFile(rootDir, queued.assetId).exists())

                release.complete(Unit)
                blocker.await()
                save.await()
                fixture.store.boards()

                assertEquals(1, fixture.collectCount.get())
                assertTrue(assetFile(rootDir, queued.assetId).exists())

                val orphan = imageElement()
                createAssetFile(rootDir, orphan.assetId)
                fixture.collectCount.set(0)
                val failed = runCatching {
                    fixture.store.save(999L, BoardSnapshot(images = listOf(orphan))).await()
                }
                assertTrue(failed.isFailure)
                fixture.store.boards()

                assertEquals(1, fixture.collectCount.get())
                assertFalse(assetFile(rootDir, orphan.assetId).exists())
            }
        }
    }

    @Test
    fun saveShareCollectsImagesOnceOnCommitAndCancellation() {
        val rootDir = Files.createTempDirectory("think-canvas-store-").toFile()
        openFixture(rootDir).use { fixture ->
            runBlocking {
                val shared = imageElement()
                val staleId = UUID.randomUUID().toString()
                createAssetFile(rootDir, shared.assetId)
                createAssetFile(rootDir, staleId)
                val receipt = ShareImportReceiptRow(UUID.randomUUID().toString(), 1L, shared.id)

                fixture.store.saveShare(1L, BoardSnapshot(images = listOf(shared)), receipt).await()
                fixture.store.boards()

                assertEquals(1, fixture.collectCount.get())
                assertTrue(assetFile(rootDir, shared.assetId).exists())
                assertFalse(assetFile(rootDir, staleId).exists())

                val cancelledImage = imageElement()
                createAssetFile(rootDir, cancelledImage.assetId)
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                fixture.boardGate.set(entered to release)

                val blocker = async { fixture.store.boards() }
                entered.await()

                fixture.collectCount.set(0)
                val cancelReceipt = ShareImportReceiptRow(
                    UUID.randomUUID().toString(),
                    1L,
                    cancelledImage.id,
                )
                val cancelled = fixture.store.saveShare(
                    1L,
                    BoardSnapshot(images = listOf(cancelledImage)),
                    cancelReceipt,
                )
                fixture.imageAssets.collect(emptySet())
                assertTrue(assetFile(rootDir, cancelledImage.assetId).exists())

                cancelled.cancel()
                release.complete(Unit)
                blocker.await()
                fixture.store.boards()

                assertEquals(1, fixture.collectCount.get())
                assertFalse(assetFile(rootDir, cancelledImage.assetId).exists())
                assertEquals(listOf(shared), fixture.store.savedBoard(1L)?.snapshot?.images)
            }
        }
    }

    @Test
    fun withImageAssetsStillCollectsImagesWhenPinCloses() {
        val rootDir = Files.createTempDirectory("think-canvas-store-").toFile()
        openFixture(rootDir).use { fixture ->
            runBlocking {
                val orphanId = UUID.randomUUID().toString()
                createAssetFile(rootDir, orphanId)

                val result = fixture.store.withImageAssets(emptySet()) { "done" }
                fixture.store.boards()

                assertEquals("done", result)
                assertEquals(1, fixture.collectCount.get())
                assertFalse(assetFile(rootDir, orphanId).exists())
            }
        }
    }
}
