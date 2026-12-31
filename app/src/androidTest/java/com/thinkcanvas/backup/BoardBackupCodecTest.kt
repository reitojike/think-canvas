package com.thinkcanvas.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import com.thinkcanvas.test.PrSmoke
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class BoardBackupCodecTest {
    @get:org.junit.Rule(order = Int.MIN_VALUE)
    val failureWatcher = com.thinkcanvas.FailureWatcher()

    private val assetId = UUID.randomUUID().toString()
    private val imageId = UUID.randomUUID().toString()
    private val assetPath = "assets/$assetId.img"
    private val image = ImageElement(imageId, assetId, -4.5f, 9.5f, 120f, 60f, 40, 20, "画像")
    private val emptyManifest = """{"version":1,"boards":[["A",[],[],[],[],[]]]}"""
    private val imageManifest = """{"version":1,"boards":[
        ["A",[],[],[],[],[["$imageId","$assetId",0,0,2,1,2,1,""]]]]}"""

    private fun withArchive(block: (File) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("board-backup-", ".zip", context.cacheDir)
        try { block(file) } finally { file.delete() }
    }

    @PrSmoke
    @Test fun roundTripPreservesEveryElementAndSharedAsset() = withArchive { file ->
        val snapshot = BoardSnapshot(
            texts = listOf(TextElement("text", "日本語\nemoji 🧭", TextKind.TITLE, TextColor.VERMILION,
                -100.125f, 0.25f)),
            shapes = listOf(ShapeElement("shape", ShapeKind.REGION, -12.5f, 17f, 80f, 90f,
                TextColor.INK, "囲み")),
            arrows = listOf(
                ArrowElement("arrow", ArrowEnd.Attached("text", 0f, 0.75f), ArrowEnd.Attached(imageId, 1f, 1f), -0.25f),
                ArrowElement("free", ArrowEnd.Free(-3.5f, -1f), ArrowEnd.Attached("shape", 0.5f, 0f), 3f),
            ),
            ink = listOf(InkElement("group", InkKind.MARKER, listOf(
                InkStroke("stroke1", 100L, 120L, InkInputType.STYLUS,
                    listOf(InkPoint(0.5f, 1f, 0L), InkPoint(-7f, -1.25f, 20L))),
                InkStroke("stroke2", 130L, 150L, InkInputType.TOUCH, listOf(InkPoint(2f, 3f, 0L))),
            ))),
            images = listOf(image),
        )
        val boards = listOf(BackupBoard("ボード1", snapshot), BackupBoard("ボード2",
            BoardSnapshot(images = listOf(image.copy(id = UUID.randomUUID().toString())))))
        val bytes = byteArrayOf(1, 3, 7, 5)
        var reads = 0
        BoardBackupCodec.write(file.outputStream(), boards) { id ->
            assertEquals(assetId, id)
            reads++
            bytes.inputStream()
        }
        assertEquals(1, reads)
        var imports = 0
        val result = BoardBackupCodec.read(file) { id, input ->
            assertEquals(assetId, id)
            assertArrayEquals(bytes, input.readBytes())
            imports++
        }
        assertEquals(1, imports)
        assertEquals(boards, result)
    }

    @Test fun invalidArchivesFailBeforePublication() = withArchive { file ->
        val archives = listOf(
            mapOf("manifest.json" to emptyManifest, "../manifest.json" to "{}"),
            mapOf("manifest.json" to emptyManifest, assetPath to "extra"),
            mapOf("manifest.json" to imageManifest),
            mapOf("manifest.json" to emptyManifest.replace("\"version\":1", "\"version\":2")),
            mapOf("manifest.json" to emptyManifest + "{}"),
            mapOf("manifest.json" to
                """{"version":1,"boards":[["A",[["same","x","BODY","INK",0,0],
                    ["same","y","TITLE","INK",0,0]],[],[],[],[]]]}"""),
            mapOf("manifest.json" to
                """{"version":1,"boards":[["A",[],[],[["arrow",["attached","absent",0,0],["free",0,1],0]],[],[]]]}"""),
        )
        archives.forEach { entries ->
            zip(file) { out -> entries.forEach { (name, value) -> out.entry(name, value) } }
            var callbacks = 0
            assertTrue(runCatching {
                BoardBackupCodec.read(file) { _, _ -> callbacks++ }
            }.isFailure)
            assertEquals(0, callbacks)
        }
    }

    @Test fun declaredExpansionAndExportAreBounded() = withArchive { file ->
        val largeEntry = BoardBackupCodec.MAX_UNCOMPRESSED_BYTES
        zip(file) { out ->
            out.entry("manifest.json", imageManifest)
            out.putNextEntry(ZipEntry(assetPath))
            zeros(largeEntry).use { it.copyTo(out) }
            out.closeEntry()
        }
        var callbacks = 0
        assertTrue(runCatching { BoardBackupCodec.read(file) { _, _ -> callbacks++ } }
            .exceptionOrNull() is BackupLimitExceededException)
        assertEquals(0, callbacks)
        assertTrue(runCatching {
            BoardBackupCodec.write(file.outputStream(), listOf(BackupBoard("A",
                BoardSnapshot(images = listOf(image))))) { zeros(largeEntry) }
        }.exceptionOrNull() is BackupLimitExceededException)
        manifestLimits(file)
        modelLimits(file)
    }

    private fun manifestLimits(file: File) {
        val limit = BoardBackupCodec.MAX_MANIFEST_BYTES
        val nameLength = (limit - emptyManifest.length + 1).toInt()
        fun archive(length: Int) = zip(file) { out ->
            out.putNextEntry(ZipEntry("manifest.json"))
            out.write(emptyManifest.substringBefore("A").toByteArray())
            val chunk = ByteArray(64 * 1024) { 'A'.code.toByte() }
            var remaining = length
            while (remaining > 0) {
                val count = minOf(chunk.size, remaining)
                out.write(chunk, 0, count)
                remaining -= count
            }
            out.write(emptyManifest.substringAfter("A").toByteArray())
            out.closeEntry()
        }

        archive(nameLength)
        val accepted = BoardBackupCodec.read(file) { _, _ -> error("No assets") }
        assertEquals(nameLength, accepted.single().name.length)
        BoardBackupCodec.write(file.outputStream(), accepted) { error("No assets") }
        ZipFile(file).use { assertEquals(limit, it.getEntry("manifest.json").size) }

        archive(nameLength + 1)
        assertTrue(runCatching { BoardBackupCodec.read(file) { _, _ -> error("No assets") } }
            .exceptionOrNull() is BackupLimitExceededException)
        assertTrue(runCatching {
            BoardBackupCodec.write(file.outputStream(), listOf(accepted.single().copy(
                name = accepted.single().name + "A"))) { error("No assets") }
        }.exceptionOrNull() is BackupLimitExceededException)
    }

    private fun modelLimits(file: File) {
        // One board + one Ink group + one stroke + points consume the same shared budget.
        val pointCount = BoardBackupCodec.MAX_MODEL_ITEMS - 3
        fun archive(count: Int) = zip(file) { out ->
            val points = "[0,0,0],".repeat(count - 1) + "[0,0,0]"
            out.entry("manifest.json",
                """{"version":1,"boards":[["A",[],[],[],[["group","PEN",
                    [["stroke",0,0,"TOUCH",[$points]]]]],[]]]}""")
        }
        archive(pointCount)
        val accepted = BoardBackupCodec.read(file) { _, _ -> error("No assets") }
        val snapshot = accepted.single().snapshot
        val group = snapshot.ink.single()
        val stroke = group.strokes.single()
        assertEquals(pointCount, stroke.points.size)
        BoardBackupCodec.write(file.outputStream(), accepted) { error("No assets") }
        assertEquals(accepted, BoardBackupCodec.read(file) { _, _ -> error("No assets") })

        archive(pointCount + 1)
        assertTrue(runCatching { BoardBackupCodec.read(file) { _, _ -> error("No assets") } }
            .exceptionOrNull() is BackupLimitExceededException)
        val expanded = snapshot.copy(ink = listOf(group.copy(strokes = listOf(
            stroke.copy(points = stroke.points + InkPoint(0f, 0f, 0L))))))
        assertTrue(runCatching {
            BoardBackupCodec.write(file.outputStream(), listOf(BackupBoard("A", expanded))) {
                error("No assets")
            }
        }.exceptionOrNull() is BackupLimitExceededException)
    }

    @Test fun truncatedOrCorruptZipIsRejected() = withArchive { file ->
        zip(file) { out -> out.entry("manifest.json", emptyManifest) }
        val complete = file.readBytes()
        file.writeBytes(complete.copyOf(complete.size - 22))
        assertTrue(runCatching { BoardBackupCodec.read(file) { _, _ -> error("No assets") } }.isFailure)

        // Alter valid, uncompressed JSON without updating the ZIP entry CRC.
        val manifest = emptyManifest.toByteArray()
        val crc = CRC32().apply { update(manifest) }.value
        zip(file) { out ->
            out.putNextEntry(ZipEntry("manifest.json").apply {
                method = ZipEntry.STORED
                size = manifest.size.toLong()
                compressedSize = size
                this.crc = crc
            })
            out.write(manifest)
            out.closeEntry()
        }
        val corrupt = file.readBytes()
        val start = 30 + littleEndianShort(corrupt, 26) + littleEndianShort(corrupt, 28)
        val nameOffset = emptyManifest.indexOf("A")
        corrupt[start + nameOffset] = 'B'.code.toByte()
        file.writeBytes(corrupt)
        assertTrue(runCatching { BoardBackupCodec.read(file) { _, _ -> error("No assets") } }.isFailure)
    }

    private fun littleEndianShort(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 255) or ((bytes[offset + 1].toInt() and 255) shl 8)

    private fun zip(file: File, block: (ZipOutputStream) -> Unit) {
        ZipOutputStream(file.outputStream()).use(block)
    }

    private fun ZipOutputStream.entry(name: String, value: String) {
        putNextEntry(ZipEntry(name))
        write(value.toByteArray())
        closeEntry()
    }

    private fun zeros(size: Long): InputStream = object : InputStream() {
        private var remaining = size

        override fun read(): Int = if (remaining-- > 0L) 0 else -1

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (remaining <= 0L) return -1
            val count = minOf(length.toLong(), remaining).toInt()
            buffer.fill(0, offset, offset + count)
            remaining -= count
            return count
        }
    }
}
