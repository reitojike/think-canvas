package com.thinkcanvas.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.thinkcanvas.backup.BackupBoard
import com.thinkcanvas.backup.BoardBackupCodec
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
import com.thinkcanvas.canvas.TextElement
import com.thinkcanvas.image.ImageAssetStore
import com.thinkcanvas.image.ImageImportCheckpoint
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BoardBackupPersistenceTest {
    @get:org.junit.Rule(order = Int.MIN_VALUE)
    val failureWatcher = com.thinkcanvas.FailureWatcher()

    @Test fun exportsSelectedOrAllAndRestoresContentWithNewIds() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "backup-test-${UUID.randomUUID()}"
        val folder = File(context.cacheDir, name).apply { check(mkdir()) }
        val db = Room.databaseBuilder(context, CanvasDatabase::class.java, "$name.db")
            .setDriver(AndroidSQLiteDriver()).build()
        val dao = db.canvasDao()
        val images = ImageAssetStore(File(folder, "images"))
        val assetBytes = ByteArrayOutputStream().also { output ->
            val bitmap = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)
            try { bitmap.eraseColor(Color.RED); check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) }
            finally { bitmap.recycle() }
        }.toByteArray()
        val sourceAsset = images.import(assetBytes.inputStream(), UUID.randomUUID().toString())
        val text = TextElement(text = "Synthetic text", x = -32.5f, y = 8f)
        val shape = ShapeElement(kind = ShapeKind.REGION, x = 10f, y = 20f, width = 90f, height = 50f,
            name = "Synthetic region")
        val image = ImageElement(assetId = sourceAsset.assetId, x = 15f, y = 8f, width = 40f, height = 20f,
            intrinsicWidth = 8, intrinsicHeight = 4, altText = "Synthetic image")
        val arrow = ArrowElement(from = ArrowEnd.Attached(text.id, .5f, .6f),
            to = ArrowEnd.Attached(image.id, 1f, .2f), bend = 4.5f)
        val stroke = InkStroke(startedAt = 100, endedAt = 180, inputType = InkInputType.STYLUS,
            points = listOf(InkPoint(-12f, 1f, 0), InkPoint(20f, 9f, 80)))
        val ink = InkElement(kind = InkKind.PEN, strokes = listOf(stroke))
        val source = BoardSnapshot(listOf(text), listOf(shape), listOf(arrow), listOf(ink), listOf(image))
        val first = dao.createBoardWithSnapshot("synthetic A", source)
        val second = dao.createBoardWithSnapshot("synthetic B", BoardSnapshot())
        val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val store = CanvasStore({ _, _ -> error("Not used") }, images,
            ImageImportCheckpoint(File(folder, "checkpoint")), dao, preferences,
            CanvasStoreDirectories(backup = folder))
        try {
            val selected = ByteArrayOutputStream()
            store.exportBackup(setOf(first.id)) { selected }
            val all = ByteArrayOutputStream()
            store.exportBackup(null) { all }
            assertEquals(2, store.boards().size)
            assertEquals(1, store.importBackup { selected.toByteArray().inputStream() })
            val copies = store.boardsWithContent().filter { it.details.id !in setOf(first.id, second.id) }
            assertEquals(1, copies.size)
            val restored = copies.single().snapshot
            assertRemapped(source, restored)
            images.openOriginal(restored.images.single().assetId).use { assertArrayEquals(assetBytes, it.readBytes()) }
            assertEquals(2, store.importBackup { all.toByteArray().inputStream() })
            assertEquals(5, store.boards().size)
            assertEquals(source, store.savedBoard(first.id)?.snapshot)
            assertEquals(BoardSnapshot(), store.savedBoard(second.id)?.snapshot)
            assertRollback(store, image, assetBytes, all.toByteArray(), File(folder, "images"))
            assertTrue(preferences.all.isEmpty())
        } finally {
            db.close()
            context.deleteDatabase("$name.db")
            context.deleteSharedPreferences(name)
            folder.deleteRecursively()
        }
    }

    private suspend fun assertRollback(store: CanvasStore, image: ImageElement, assetBytes: ByteArray,
                                       archive: ByteArray, imageDirectory: File) {
        val before = store.boardsWithContent()
        val beforeFiles = imageDirectory.list()?.toSet()
        assertTrue(runCatching { store.importBackup { archive.copyOf(8).inputStream() } }.isFailure)
        assertEquals(before, store.boardsWithContent())
        assertEquals(beforeFiles, imageDirectory.list()?.toSet())
        val invalidImage = image.copy(intrinsicWidth = 16, intrinsicHeight = 8)
        val invalid = ByteArrayOutputStream()
        BoardBackupCodec.write(invalid, listOf(BackupBoard("invalid", BoardSnapshot(images = listOf(invalidImage))))) {
            assetBytes.inputStream()
        }
        assertTrue(runCatching { store.importBackup { invalid.toByteArray().inputStream() } }.isFailure)
        assertEquals(before, store.boardsWithContent())
        assertEquals(beforeFiles, imageDirectory.list()?.toSet())
    }

    private fun assertRemapped(source: BoardSnapshot, restored: BoardSnapshot) {
        val text = source.texts.single()
        val shape = source.shapes.single()
        val image = source.images.single()
        val arrow = source.arrows.single()
        val ink = source.ink.single()
        val stroke = ink.strokes.single()
        assertEquals(listOf(1, 1, 1, 1, 1), listOf(restored.texts.size, restored.shapes.size,
            restored.arrows.size, restored.ink.size, restored.images.size))
        assertNotEquals(text.id, restored.texts.single().id)
        assertNotEquals(shape.id, restored.shapes.single().id)
        assertNotEquals(image.id, restored.images.single().id)
        assertNotEquals(arrow.id, restored.arrows.single().id)
        assertNotEquals(ink.id, restored.ink.single().id)
        assertNotEquals(stroke.id, restored.ink.single().strokes.single().id)
        assertNotEquals(image.assetId, restored.images.single().assetId)
        assertEquals(text, restored.texts.single().copy(id = text.id))
        assertEquals(shape, restored.shapes.single().copy(id = shape.id))
        assertEquals(image, restored.images.single().copy(id = image.id, assetId = image.assetId))
        assertEquals(ink, restored.ink.single().copy(id = ink.id,
            strokes = restored.ink.single().strokes.map { it.copy(id = stroke.id) }))
        assertEquals(arrow.copy(id = restored.arrows.single().id,
            from = (arrow.from as ArrowEnd.Attached).copy(targetId = restored.texts.single().id),
            to = (arrow.to as ArrowEnd.Attached).copy(targetId = restored.images.single().id)),
            restored.arrows.single())
    }
}
