package com.thinkcanvas.data

import android.content.SharedPreferences
import androidx.room3.Room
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

    private fun openFixture(rootDir: File): Fixture {
        val dbFile = File(rootDir, "thinkcanvas.db")
        val assetsDir = File(rootDir, "image-assets")
        val checkpointDir = File(rootDir, "image-import")
        val database = Room.databaseBuilder<CanvasDatabase>(dbFile.absolutePath)
            .setDriver(BundledSQLiteDriver())
            .build()
        val realDao = database.canvasDao()
        runBlocking { realDao.putBoard(BoardRow(id = 1L)) }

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
