package com.thinkcanvas.backup

import com.thinkcanvas.canvas.BoardSnapshot
import com.thinkcanvas.canvas.isCanonicalUuid
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class BackupBoard(val name: String, val snapshot: BoardSnapshot)

class BackupLimitExceededException(message: String) : IllegalArgumentException(message)

/** Portable format version is independent of the Room database schema. */
object BoardBackupCodec {
    const val MAX_UNCOMPRESSED_BYTES = 64L * 1024 * 1024
    // Allow ZIP headers and incompressible data, but bound staging as well.
    const val MAX_ARCHIVE_BYTES = 72L * 1024 * 1024
    const val MAX_MANIFEST_BYTES = 8L * 1024 * 1024
    const val MAX_MODEL_ITEMS = 100_000
    const val VERSION = 1
    private const val MANIFEST = "manifest.json"
    private const val MAX_ENTRIES = 10_000

    private fun assetPath(assetId: String): String {
        require(isCanonicalUuid(assetId))
        return "assets/$assetId.img"
    }

    /** Stage in a caller-owned private temporary file; never extract archive paths to disk. */
    fun stage(input: InputStream, file: File) {
        file.outputStream().use { output ->
            copyWithin(input, output, ByteBudget(MAX_ARCHIVE_BYTES))
        }
    }

    /** Owns and closes output. Includes each referenced asset only once. */
    fun write(output: OutputStream, boards: List<BackupBoard>, openAsset: (String) -> InputStream) {
        validateBackupBoards(boards)
        val budget = ByteBudget(MAX_UNCOMPRESSED_BYTES)
        val assets = assetIds(boards)
        if (assets.size >= MAX_ENTRIES) throw BackupLimitExceededException("Too many backup entries")
        ZipOutputStream(BudgetOutput(output, ByteBudget(MAX_ARCHIVE_BYTES))).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST))
            writeBackupManifest(BudgetOutput(BudgetOutput(zip, budget), ByteBudget(MAX_MANIFEST_BYTES)), boards)
            zip.closeEntry()
            assets.forEach { id ->
                zip.putNextEntry(ZipEntry(assetPath(id)))
                openAsset(id).use { input -> copyWithin(input, zip, budget) }
                zip.closeEntry()
            }
        }
    }

    /** Opens a complete ZIP (including central directory). Callback must consume the entire asset. */
    fun read(archive: File, importAsset: (String, InputStream) -> Unit): List<BackupBoard> {
        require(archive.isFile && archive.length() > 0)
        if (archive.length() > MAX_ARCHIVE_BYTES) throw BackupLimitExceededException("Backup is too large")
        return ZipFile(archive).use { zip ->
            val entries = entries(zip)
            val budget = ByteBudget(MAX_UNCOMPRESSED_BYTES)
            val boards = checkedEntry(zip, requireNotNull(entries[MANIFEST]), budget) {
                readBackupManifest(it)
            }
            validateBackupBoards(boards)
            val assets = assetIds(boards).associateBy(::assetPath)
            require(entries.keys == assets.keys + MANIFEST) { "Unexpected or missing backup asset" }
            assets.forEach { (path, id) ->
                checkedEntry(zip, entries.getValue(path), budget) { input ->
                    importAsset(id, input)
                }
            }
            boards
        }
    }

    private fun entries(zip: ZipFile): Map<String, ZipEntry> {
        val entries = mutableMapOf<String, ZipEntry>()
        val budget = ByteBudget(MAX_UNCOMPRESSED_BYTES)
        val enumeration = zip.entries()
        while (enumeration.hasMoreElements()) {
            if (entries.size >= MAX_ENTRIES) throw BackupLimitExceededException("Too many backup entries")
            val entry = enumeration.nextElement()
            require(!entry.isDirectory && allowedPath(entry.name)) { "Invalid backup path" }
            require(entries.put(entry.name, entry) == null) { "Duplicate backup entry" }
            require(entry.size >= 0 && entry.crc >= 0)
            if (entry.name == MANIFEST && entry.size > MAX_MANIFEST_BYTES)
                throw BackupLimitExceededException("Manifest is too large")
            budget.consume(entry.size)
        }
        return entries
    }

    private fun allowedPath(path: String): Boolean {
        if (path == MANIFEST) return true
        val id = path.removePrefix("assets/").removeSuffix(".img")
        return isCanonicalUuid(id) && path == assetPath(id)
    }

    private fun assetIds(boards: List<BackupBoard>): Set<String> =
        boards.flatMap { it.snapshot.images }.map { it.assetId }.toSet()

    private fun <T> checkedEntry(zip: ZipFile, entry: ZipEntry, budget: ByteBudget,
                                 consume: (InputStream) -> T): T =
        zip.getInputStream(entry).use { raw ->
            val input = EntryInput(raw, budget, entry.size)
            val result = consume(input)
            require(input.read() == -1) { "Incomplete backup entry" }
            require(input.size == entry.size && input.crc.value == entry.crc) { "Invalid backup entry" }
            result
        }
}

private class ByteBudget(private val limit: Long) {
    private var consumed = 0L

    fun consume(count: Long) {
        require(count >= 0)
        if (count > limit - consumed) throw BackupLimitExceededException("Backup is too large")
        consumed += count
    }
}

private class EntryInput(private val raw: InputStream, private val budget: ByteBudget,
                         private val declaredSize: Long) : InputStream() {
    val crc = CRC32()
    var size = 0L
        private set

    override fun read(): Int {
        val value = raw.read()
        if (value >= 0) {
            budget.consume(1)
            require(size < declaredSize) { "Invalid backup entry size" }
            crc.update(value)
            size++
        }
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = raw.read(buffer, offset, length)
        if (count > 0) {
            budget.consume(count.toLong())
            require(count.toLong() <= declaredSize - size) { "Invalid backup entry size" }
            crc.update(buffer, offset, count)
            size += count
        }
        return count
    }
}

private class BudgetOutput(private val raw: OutputStream, private val budget: ByteBudget) : OutputStream() {
    override fun write(value: Int) {
        budget.consume(1)
        raw.write(value)
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        budget.consume(length.toLong())
        raw.write(buffer, offset, length)
    }

    override fun flush() = raw.flush()
    override fun close() = raw.close()
}

private fun copyWithin(input: InputStream, output: OutputStream, budget: ByteBudget) {
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val count = input.read(buffer)
        if (count == -1) return
        require(count > 0) { "Empty stream read" }
        budget.consume(count.toLong())
        output.write(buffer, 0, count)
    }
}
