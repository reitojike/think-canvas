package com.thinkcanvas.share

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.thinkcanvas.canvas.ImageElement
import com.thinkcanvas.canvas.WorldPoint
import com.thinkcanvas.data.CanvasDatabase
import com.thinkcanvas.data.CanvasStore
import com.thinkcanvas.data.CanvasStoreDirectories
import com.thinkcanvas.image.ImageAssetStore
import com.thinkcanvas.image.ImageImportCheckpoint
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ShareImageCheckpointStoreTest {
    @get:org.junit.Rule(order = Int.MIN_VALUE)
    val failureWatcher = com.thinkcanvas.FailureWatcher()

    @Test fun startupRetainsCommittedImageUntilTaskCleared() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "share-image-roots-test-${UUID.randomUUID()}"
        val folder = File(context.cacheDir, name).apply { check(mkdir()) }
        val db = Room.databaseBuilder(context, CanvasDatabase::class.java, "$name.db")
            .setDriver(AndroidSQLiteDriver()).build()
        val images = ImageAssetStore(File(folder, "images"))
        val records = File(folder, "share-import")
        val png = png()
        val kept = images.import(png.inputStream(), UUID.randomUUID().toString())
        val abandoned = images.import(png.inputStream(), UUID.randomUUID().toString())
        val otherTask = images.import(png.inputStream(), UUID.randomUUID().toString())
        val checkpoint = ShareImportCheckpoint(records, UUID.randomUUID().toString())
        val other = ShareImportCheckpoint(records, UUID.randomUUID().toString())
        val request = ShareImportRequest(image = kept, destinationId = 7L)
        checkpoint.write(request)
        other.write(ShareImportRequest(image = otherTask))
        val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val store = CanvasStore({ _, _ -> error("Not used") }, images,
            ImageImportCheckpoint(File(folder, "image-import")), db.canvasDao(), preferences,
            directories = CanvasStoreDirectories(shareCheckpoint = records))
        try {
            // Await a queued operation so startup collection has finished.
            assertTrue(store.boards().isEmpty())
            assertEquals(kept, images.describe(kept.assetId))
            assertEquals(otherTask, images.describe(otherTask.assetId))
            assertTrue(runCatching { images.describe(abandoned.assetId) }.isFailure)

            assertEquals(request, store.prepareShareTask(checkpoint, restore = true))
            assertEquals(otherTask, images.describe(otherTask.assetId))
            assertTrue(runCatching {
                store.writeShareCheckpoint(checkpoint, request.copy(image = kept.copy(intrinsicWidth = 16)))
            }.isFailure)
            assertEquals(request, checkpoint.read())

            val placed = ImageElement.placed(kept.assetId, kept.intrinsicWidth, kept.intrinsicHeight,
                WorldPoint(40f, 20f), 100f, 100f, request.elementId)
            val accepted = request.copy(imageElement = placed)
            store.writeShareCheckpoint(checkpoint, accepted)
            assertEquals(accepted, store.prepareShareTask(checkpoint, restore = true))
            assertEquals(kept, images.describe(kept.assetId))
            store.clearShareCheckpoint(checkpoint).await()
            assertNull(checkpoint.read())
            assertTrue(runCatching { images.describe(kept.assetId) }.isFailure)
            val fresh = ShareImportCheckpoint(records, UUID.randomUUID().toString())
            assertNull(store.prepareShareTask(fresh, restore = false))
            assertTrue(runCatching { images.describe(otherTask.assetId) }.isFailure)
        } finally {
            db.close()
            context.deleteDatabase("$name.db")
            context.deleteSharedPreferences(name)
            folder.deleteRecursively()
        }
    }

    private fun png(): ByteArray = ByteArrayOutputStream().use { output ->
        val bitmap = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.RED)
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        } finally { bitmap.recycle() }
        output.toByteArray()
    }
}
