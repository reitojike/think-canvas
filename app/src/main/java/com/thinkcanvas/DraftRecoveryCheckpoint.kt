package com.thinkcanvas

import android.os.Bundle
import android.util.AtomicFile
import com.thinkcanvas.canvas.Draft
import com.thinkcanvas.canvas.DraftRecoveryRecord
import com.thinkcanvas.canvas.TextColor
import com.thinkcanvas.canvas.TextElement
import com.thinkcanvas.canvas.TextKind
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID

/** Only task + session references cross Android's saved-instance-state transaction. */
internal data class DraftRecoveryReference(val token: String, val sessions: Map<Long, String>) {
    fun toBundle() = Bundle().apply {
        putString("token", token)
        putLongArray("boardIds", sessions.keys.toLongArray())
        putStringArrayList("sessions", ArrayList(sessions.values))
    }

    companion object {
        fun from(bundle: Bundle?): DraftRecoveryReference? {
            val token = validUuid(bundle?.getString("token"))
            val ids = bundle?.getLongArray("boardIds")
            val sessions = bundle?.getStringArrayList("sessions")
            if (token == null || ids == null || sessions == null) return null
            val matches = ids.size == sessions.size && ids.toSet().size == ids.size
            val validValues = ids.all { it > 0 } && sessions.all { validUuid(it) != null }
            return if (matches && validValues) DraftRecoveryReference(token, ids.zip(sessions).toMap()) else null
        }
    }
}

private fun validUuid(value: String?): String? = value?.takeIf {
    runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false)
}

/** One private, atomic file per task; no Room changes and no arbitrary text in a Bundle. */
internal class DraftRecoveryCheckpoint(private val directory: File, val token: String) {
    init { requireNotNull(validUuid(token)) }

    private val file = AtomicFile(File(directory, "$token.draft"))

    fun read(): Map<Long, DraftRecoveryRecord> = synchronized(ioLock) {
        DataInputStream(file.openRead()).use { input ->
            check(input.readInt() == VERSION)
            val count = input.readInt()
            check(count >= 0 && count.toLong() <= file.baseFile.length())
            buildMap {
                repeat(count) {
                    val record = readRecord(input)
                    check(put(record.boardId, record) == null)
                }
                check(input.read() == -1)
            }
        }
    }

    private fun readRecord(input: DataInputStream): DraftRecoveryRecord {
        val boardId = input.readLong()
        val id = if (input.readBoolean()) input.readUTF() else null
        val x = input.readFloat()
        val y = input.readFloat()
        val sessionId = requireNotNull(validUuid(input.readUTF()))
        val draft = Draft(id, x, y, readText(input), TextKind.valueOf(input.readUTF()),
            TextColor.valueOf(input.readUTF()), sessionId)
        val original = id?.let {
            TextElement(it, readText(input), TextKind.valueOf(input.readUTF()),
                TextColor.valueOf(input.readUTF()), x, y)
        }
        return DraftRecoveryRecord(boardId, draft, original)
    }

    private fun readText(input: DataInputStream): String {
        val length = input.readInt()
        check(length >= 0 && length.toLong() <= file.baseFile.length())
        val bytes = ByteArray(length).also { input.readFully(it) }
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    }

    fun write(records: Map<Long, DraftRecoveryRecord>) = synchronized(ioLock) {
        if (records.isEmpty()) {
            file.delete()
            return@synchronized
        }
        check(directory.isDirectory || directory.mkdirs())
        val stream = file.startWrite()
        var committed = false
        try {
            val output = DataOutputStream(stream)
            output.writeInt(VERSION)
            output.writeInt(records.size)
            records.values.forEach { writeRecord(output, it) }
            output.flush()
            file.finishWrite(stream)
            committed = true
        } finally {
            if (!committed) file.failWrite(stream)
        }
        if (read() != records) throw IOException("Draft checkpoint verification failed")
    }

    private fun writeRecord(output: DataOutputStream, record: DraftRecoveryRecord) {
        val draft = record.draft
        output.writeLong(record.boardId)
        output.writeBoolean(draft.id != null)
        draft.id?.let(output::writeUTF)
        output.writeFloat(draft.x)
        output.writeFloat(draft.y)
        output.writeUTF(draft.sessionId)
        writeText(output, draft.text)
        output.writeUTF(draft.kind.name)
        output.writeUTF(draft.color.name)
        record.original?.let {
            writeText(output, it.text)
            output.writeUTF(it.kind.name)
            output.writeUTF(it.color.name)
        }
    }

    private fun writeText(output: DataOutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.toString(Charsets.UTF_8) != text) throw IOException("Draft is not valid UTF-8")
        output.writeInt(bytes.size)
        output.write(bytes)
    }

    fun delete() = synchronized(ioLock) { file.delete() }

    fun discardOtherTasks() = synchronized(ioLock) {
        directory.listFiles()?.filter { it.isFile &&
            it.name.substringAfter('.', "") in setOf("draft", "draft.bak", "draft.new") &&
            validUuid(it.name.substringBefore('.'))?.let { owner -> owner != token } == true
        }?.forEach { it.delete() }
    }

    companion object {
        private const val VERSION = 1
        // AtomicFile is not itself thread-safe.
        private val ioLock = Any()
    }
}
