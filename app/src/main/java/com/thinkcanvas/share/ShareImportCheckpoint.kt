package com.thinkcanvas.share

import android.util.AtomicFile
import com.thinkcanvas.canvas.ImageElement
import com.thinkcanvas.canvas.WorldPoint
import com.thinkcanvas.image.ImageAsset
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID

/** A task reference, never a payload inbox. All methods run outside the UI thread. */
class ShareImportCheckpoint internal constructor(
    private val directory: File, val token: String, private val file: AtomicFile,
) {
    constructor(directory: File, token: String) : this(directory, token, AtomicFile(File(directory, "$token.pending")))
    init { requireNotNull(validToken(token)) }

    fun read(): ShareImportRequest? = synchronized(ioLock) { readRecord() }

    private fun readRecord(imageOnly: Boolean = false): ShareImportRequest? =
        DataInputStream(file.openRead()).use { input ->
            val version = input.readInt()
            check(version == TEXT_VERSION || version == VERSION)
            if (!input.readBoolean()) {
                check(input.read() == -1)
                return@use null
            }
            if (imageOnly && version == TEXT_VERSION) return@use null
            val requestId = input.readUTF()
            val elementId = input.readUTF()
            val request = if (version == TEXT_VERSION) {
                readLegacyText(input, requestId, elementId)
            } else {
                val kind = input.readUnsignedByte()
                check(kind == TEXT || kind == IMAGE)
                if (imageOnly && kind == TEXT) return@use null
                readPayload(input, requestId, elementId, kind)
            }
            check(input.read() == -1)
            request
        }

    private fun readLegacyText(input: DataInputStream, requestId: String, elementId: String): ShareImportRequest {
        val text = readText(input)
        val destination = readDestination(input)
        return ShareImportRequest(requestId, elementId, text, destination, readPosition(input))
    }

    private fun readPayload(input: DataInputStream, requestId: String, elementId: String,
                            kind: Int): ShareImportRequest {
        val destination = readDestination(input)
        if (kind == TEXT) {
            return ShareImportRequest(requestId, elementId, readText(input), destination, readPosition(input))
        }
        val image = ImageAsset(input.readUTF(), input.readInt(), input.readInt())
        val placed = if (input.readBoolean()) ImageElement(elementId, image.assetId,
            input.readFloat(), input.readFloat(), input.readFloat(), input.readFloat(),
            image.intrinsicWidth, image.intrinsicHeight) else null
        return ShareImportRequest(requestId = requestId, elementId = elementId, destinationId = destination,
            image = image, imageElement = placed)
    }

    private fun readText(input: DataInputStream): String {
        val length = input.readInt()
        // A corrupt private record must not allocate an arbitrary attacker-sized buffer.
        check(length >= 0 && length.toLong() <= file.baseFile.length())
        val bytes = ByteArray(length).also { input.readFully(it) }
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    }

    private fun readDestination(input: DataInputStream): Long? =
        if (input.readBoolean()) input.readLong() else null

    private fun readPosition(input: DataInputStream): WorldPoint? =
        if (input.readBoolean()) WorldPoint(input.readFloat(), input.readFloat()) else null

    fun write(request: ShareImportRequest?): Unit = synchronized(ioLock) {
        val textBytes = request?.takeIf { it.image == null }?.text?.toByteArray(Charsets.UTF_8)
        if (request != null && request.image == null && textBytes?.toString(Charsets.UTF_8) != request.text)
            throw IOException("共有本文をUTF-8で保持できません")
        check(directory.isDirectory || directory.mkdirs())
        val stream = file.startWrite()
        try {
            val output = DataOutputStream(stream)
            output.writeInt(VERSION)
            output.writeBoolean(request != null)
            if (request != null) writePayload(output, request, textBytes)
            output.flush()
            stream.fd.sync()
            file.finishWrite(stream)
        } catch (error: Throwable) {
            file.failWrite(stream)
            throw error
        }
        if (readRecord() != request)
            throw IOException("共有状態が保存内容へ反映されません")
    }

    private fun writePayload(output: DataOutputStream, request: ShareImportRequest, textBytes: ByteArray?) {
        output.writeUTF(request.requestId)
        output.writeUTF(request.elementId)
        output.writeByte(if (request.image == null) TEXT else IMAGE)
        output.writeBoolean(request.destinationId != null)
        request.destinationId?.let { output.writeLong(it) }
        val image = request.image
        if (image == null) {
            val bytes = checkNotNull(textBytes)
            output.writeInt(bytes.size)
            output.write(bytes)
            output.writeBoolean(request.position != null)
            request.position?.let { output.writeFloat(it.x); output.writeFloat(it.y) }
        } else {
            output.writeUTF(image.assetId)
            output.writeInt(image.intrinsicWidth)
            output.writeInt(image.intrinsicHeight)
            output.writeBoolean(request.imageElement != null)
            request.imageElement?.let {
                output.writeFloat(it.x); output.writeFloat(it.y)
                output.writeFloat(it.width); output.writeFloat(it.height)
            }
        }
    }

    fun discardOtherTasks() = discardOtherTasks(directory, token)

    companion object {
        private const val TEXT_VERSION = 1
        private const val VERSION = 2
        private const val TEXT = 0
        private const val IMAGE = 1
        // AtomicFile has no locking; all owners and task cleanup share this IO boundary.
        private val ioLock = Any()

        fun validToken(value: String?): String? = value?.takeIf {
            runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false)
        }

        private fun ownedToken(file: File): String? =
            if (file.name.endsWith(".pending") || file.name.endsWith(".pending.bak") ||
                file.name.endsWith(".pending.new")) validToken(file.name.substringBefore('.')) else null

        fun discardOtherTasks(directory: File, currentToken: String): Unit = synchronized(ioLock) {
            requireNotNull(validToken(currentToken))
            directory.listFiles()?.filter { it.isFile &&
                ownedToken(it)?.let { owner -> owner != currentToken } == true }?.forEach { it.delete() }
        }

        /** Only committed or recoverable image records root assets, not uncommitted staging records. */
        fun retainedAssetIds(directory: File): Set<String> = synchronized(ioLock) {
            directory.listFiles().orEmpty().asSequence()
                .filter { it.isFile && !it.name.endsWith(".new") }
                .mapNotNull(::ownedToken).distinct()
                .mapNotNull { token ->
                    runCatching { ShareImportCheckpoint(directory, token).readRecord(imageOnly = true)?.image?.assetId }
                        .getOrNull()
                }.toSet()
        }
    }
}
