package com.thinkcanvas

import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.thinkcanvas.canvas.Draft
import com.thinkcanvas.canvas.DraftRecoveryRecord
import com.thinkcanvas.canvas.TextColor
import com.thinkcanvas.canvas.TextElement
import com.thinkcanvas.canvas.TextKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DraftRecoveryCheckpointTest {
    @get:org.junit.Rule(order = Int.MIN_VALUE)
    val failureWatcher = com.thinkcanvas.FailureWatcher()

    @Test
    fun taskReferencesStaySmallWhileDraftAndOriginalRoundTrip() = withDirectory { directory ->
        val token = UUID.randomUUID().toString()
        val original = TextElement(text = "元の文字", kind = TextKind.TITLE, color = TextColor.INK,
            x = -128.25f, y = 2048.5f)
        val changed = DraftRecoveryRecord(1, Draft(original.id, original.x, original.y,
            "変更した文字🎭".repeat(12_000), TextKind.BODY, TextColor.VERMILION), original)
        val new = DraftRecoveryRecord(2, Draft(null, 22f, -40f, "新規", TextKind.TITLE), null)
        val records = mapOf(1L to changed, 2L to new)
        val checkpoint = DraftRecoveryCheckpoint(directory, token)
        checkpoint.write(records)
        val reference = DraftRecoveryReference(token, records.mapValues { it.value.draft.sessionId })
        val parcel = Parcel.obtain()
        try {
            reference.toBundle().writeToParcel(parcel, 0)
            assertTrue(parcel.dataSize() < 1024)
            parcel.setDataPosition(0)
            val saved = DraftRecoveryReference.from(parcel.readBundle(javaClass.classLoader))
            assertEquals(reference, saved)
        } finally { parcel.recycle() }
        assertEquals(records, DraftRecoveryCheckpoint(directory, token).read())
    }

    @Test
    fun freshTaskAndTerminalClearNeverExposePreviousDraft() = withDirectory { directory ->
        val old = DraftRecoveryCheckpoint(directory, UUID.randomUUID().toString())
        val record = DraftRecoveryRecord(1, Draft(null, 20f, 15f, "old task"), null)
        old.write(mapOf(1L to record))
        val current = DraftRecoveryCheckpoint(directory, UUID.randomUUID().toString())
        assertTrue(runCatching { current.read() }.isFailure)
        current.discardOtherTasks()
        assertFalse(File(directory, "${old.token}.draft").exists())
        current.write(mapOf(1L to record))
        current.write(emptyMap())
        assertTrue(runCatching { current.read() }.isFailure)
        assertTrue(directory.listFiles()?.isEmpty() == true)
    }

    @Test
    fun truncatedOrUnknownFormatIsRejected() = withDirectory { directory ->
        val owner = DraftRecoveryCheckpoint(directory, UUID.randomUUID().toString())
        val record = DraftRecoveryRecord(1, Draft(null, 20f, 15f, "private"), null)
        owner.write(mapOf(1L to record))
        val file = File(directory, "${owner.token}.draft")
        val bytes = file.readBytes()
        file.writeBytes(bytes.copyOf(bytes.size - 1))
        assertTrue(runCatching { owner.read() }.isFailure)
        file.writeBytes(bytes.also { it[3] = 0x7f })
        assertTrue(runCatching { owner.read() }.isFailure)
    }

    private fun withDirectory(block: (File) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "draft-recovery-test-${UUID.randomUUID()}")
        assertTrue(directory.mkdir())
        try { block(directory) }
        finally {
            directory.listFiles().orEmpty().forEach { assertTrue(it.delete()) }
            assertTrue(directory.delete())
        }
    }
}
