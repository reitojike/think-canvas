package com.thinkcanvas.data

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import com.thinkcanvas.board.duplicated
import com.thinkcanvas.backup.BackupBoard
import com.thinkcanvas.backup.BackupModelBudget
import com.thinkcanvas.backup.BoardBackupCodec
import com.thinkcanvas.canvas.ArrowEnd
import com.thinkcanvas.canvas.BoardSnapshot
import com.thinkcanvas.share.executeShareOperation
import com.thinkcanvas.share.ShareImportCheckpoint
import com.thinkcanvas.share.ShareImportRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import com.thinkcanvas.image.ImageAsset
import com.thinkcanvas.image.ImageAssetStore
import com.thinkcanvas.image.ImageImportCheckpoint
import com.thinkcanvas.image.ImageImportRequest
import com.thinkcanvas.image.ImportedImageAsset

class ImageAssetReader internal constructor(private val decodeOperation: (String, Int) -> Bitmap) {
    fun decode(assetId: String, requestedSide: Int): Bitmap = decodeOperation(assetId, requestedSide)
}

data class StoredBoard(val details: BoardRow, val snapshot: BoardSnapshot)

internal data class CanvasStoreDirectories(val backup: File? = null, val shareCheckpoint: File? = null)

class CanvasStore internal constructor(
    private val openFileDescriptor: (Uri, CancellationSignal) -> ParcelFileDescriptor?,
    private val imageAssets: ImageAssetStore,
    private val imageCheckpoint: ImageImportCheckpoint,
    private val dao: CanvasDao,
    private val preferences: SharedPreferences,
    private val directories: CanvasStoreDirectories = CanvasStoreDirectories(),
) {
    private constructor(context: Context) : this(
        openFileDescriptor = { uri, cancellation ->
            context.contentResolver.openFileDescriptor(uri, "r", cancellation)
        },
        imageAssets = ImageAssetStore(File(context.filesDir, "image-assets"), Semaphore(1)),
        imageCheckpoint = ImageImportCheckpoint(File(context.filesDir, "image-import")),
        dao = CanvasDatabase.open(context).canvasDao(),
        preferences = context.getSharedPreferences("thinkcanvas.settings", Context.MODE_PRIVATE),
        directories = CanvasStoreDirectories(context.cacheDir, File(context.filesDir, "share-import")),
    )

    internal val viewportPreferences = BoardViewportPreferences(preferences)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val operations = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init { scope.launch {
        runCatching {
            imageAssets.sweepStaging()
            directories.backup?.listFiles()?.filter { it.isFile && it.name.startsWith("board-backup-") &&
                it.name.endsWith(".zip") }?.forEach { it.delete() }
            collectImages()
        }
        for (operation in operations) operation()
    } }

    /** Publication is immediate; only the following collector touches disk. */
    fun setSessionImageRoots(owner: String, assets: Set<String>) {
        imageAssets.setOwnerRoots(owner, assets)
        submit { collectImages() }
    }

    private suspend fun collectImages() {
        // Cleanup cannot turn an otherwise durable board save into Failed.
        runCatching {
            val shareRoots = directories.shareCheckpoint?.let { ShareImportCheckpoint.retainedAssetIds(it) }.orEmpty()
            imageAssets.collect(dao.allImageAssetIds().toSet(), imageCheckpoint.retainedAssetIds() + shareRoots)
        }
    }

    private fun pinImages(assets: Set<String>) = imageAssets.pin(assets) { submit { collectImages() } }

    /** Save paths release the pin and run collectImages() synchronously once in finally. */
    private fun pinImagesForSave(snapshot: BoardSnapshot) =
        imageAssets.pin(snapshot.images.map { it.assetId }.toSet())

    fun importImage(uri: Uri): Deferred<ImportedImageAsset> {
        val result = CompletableDeferred<ImportedImageAsset>()
        val id = UUID.randomUUID().toString()
        val pin = pinImages(setOf(id))
        val cancellation = CancellationSignal()
        val stream = AtomicReference<InputStream?>()
        result.invokeOnCompletion { error ->
            if (error != null) {
                cancellation.cancel()
                runCatching { stream.getAndSet(null)?.close() }
                pin.close()
            }
        }
        check(operations.trySend {
            try {
                if (result.isCancelled) throw kotlinx.coroutines.CancellationException()
                val descriptor = openFileDescriptor(uri, cancellation)
                    ?: error("画像を開けません")
                val input = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
                stream.set(input)
                if (result.isCancelled) input.close()
                val asset = input.use { imageAssets.import(it, id) { result.isCancelled } }
                stream.compareAndSet(input, null)
                if (!result.complete(ImportedImageAsset(asset, pin))) pin.close()
            } catch (error: Throwable) { pin.close(); result.completeExceptionally(error) }
            finally { runCatching { stream.getAndSet(null)?.close() }; collectImages() }
        }.isSuccess)
        return result
    }

    suspend fun prepareImageTask(token: String): ImageImportRequest? = submit {
        imageCheckpoint.discardOtherTasks(token)
        imageCheckpoint.read(token).also { collectImages() }
    }.await()

    suspend fun writeImageCheckpoint(token: String, request: ImageImportRequest?) = submit {
        request?.accepted?.let { image ->
            val actual = imageAssets.describe(image.assetId)
            check(actual.intrinsicWidth == image.intrinsicWidth && actual.intrinsicHeight == image.intrinsicHeight)
        }
        imageCheckpoint.write(token, request)
        collectImages()
    }.await()

    fun clearImageCheckpoint(token: String): Deferred<Unit> = submit {
        imageCheckpoint.write(token, null)
        collectImages()
    }

    suspend fun <T> withImageAssets(assets: Set<String>, block: (ImageAssetReader) -> T): T {
        val pin = pinImages(assets)
        val active = AtomicBoolean(true)
        try {
            submit { assets.forEach { imageAssets.describe(it) } }.await()
            val reader = ImageAssetReader { id, side ->
                check(active.get() && id in assets)
                imageAssets.decode(id, side)
            }
            return withContext(Dispatchers.IO) { block(reader) }
        } finally { active.set(false); pin.close() }
    }

    private fun <T> submit(block: suspend () -> T): Deferred<T> {
        val result = CompletableDeferred<T>()
        check(operations.trySend {
            try { result.complete(block()) }
            catch (error: Throwable) { result.completeExceptionally(error) }
        }.isSuccess)
        return result
    }

    private suspend fun read(board: BoardRow): StoredBoard = StoredBoard(board, BoardSnapshot(
        texts = dao.elements(board.id).map { it.toModel() },
        shapes = dao.spatialElements(board.id).map { it.toModel() },
        arrows = dao.arrows(board.id).map { it.toModel() },
        ink = InkStrokeRow.toElements(dao.inkStrokes(board.id)),
        images = dao.images(board.id).map { it.toModel() },
    ))

    suspend fun restore(): StoredBoard? = submit {
        val initial = dao.boards()
        if (!preferences.getBoolean("initialized", false)) {
            val first = if (initial.isEmpty()) {
                BoardRow().also { dao.putBoard(it) }
            } else initial.firstOrNull { it.id == 1L } ?: initial.first()
            val settings = preferences.edit().putBoolean("initialized", true)
                .putLong("lastOpenedBoardId", first.id)
            if (initial.isEmpty()) settings.putLong("guideEligibleBoardId", first.id)
            check(settings.commit()) { "利用状態を保存できません" }
            collectImages()
        }
        val wantedId = preferences.getLong("lastOpenedBoardId", -1)
        val selected = dao.board(wantedId)
        if (selected == null && wantedId != -1L)
            preferences.edit().remove("lastOpenedBoardId").commit()
        selected?.let { read(it) }
    }.await()

    suspend fun boards(): List<BoardRow> = submit { dao.boards() }.await()

    /** Sharing must not trigger the normal launcher's first-board creation. */
    suspend fun lastOpenedBoard(): StoredBoard? = submit {
        dao.board(preferences.getLong("lastOpenedBoardId", -1))?.let { read(it) }
    }.await()

    suspend fun shareReceipt(requestId: String): ShareImportReceiptRow? =
        submit { dao.shareReceipt(requestId) }.await()

    /** Auxiliary task cleanup uses the existing IO actor and never alters board content. */
    suspend fun prepareShareTask(record: ShareImportCheckpoint, restore: Boolean): ShareImportRequest? = submit {
        try {
            if (restore) record.read()?.also { validateShareImage(it) }
            else {
                record.write(null)
                record.discardOtherTasks()
                null
            }
        } finally { collectImages() }
    }.await()

    suspend fun writeShareCheckpoint(record: ShareImportCheckpoint, request: ShareImportRequest?) = submit {
        try {
            request?.let { validateShareImage(it) }
            record.write(request)
        } finally { collectImages() }
    }.await()

    fun clearShareCheckpoint(record: ShareImportCheckpoint): Deferred<Unit> = submit {
        try { record.write(null) } finally { collectImages() }
    }

    private fun validateShareImage(request: ShareImportRequest) {
        request.image?.let { check(imageAssets.describe(it.assetId) == it) }
    }

    suspend fun boardsWithContent(): List<StoredBoard> = submit {
        val boards = dao.boards()
        val texts = dao.allTexts().groupBy { it.boardId }
        val shapes = dao.allShapes().groupBy { it.boardId }
        val arrows = dao.allArrows().groupBy { it.boardId }
        val ink = dao.allInkStrokes().groupBy { it.boardId }
        val images = dao.allImages().groupBy { it.boardId }
        boards.map { board ->
            StoredBoard(board, BoardSnapshot(
                texts = texts[board.id].orEmpty().map { it.toModel() },
                shapes = shapes[board.id].orEmpty().map { it.toModel() },
                arrows = arrows[board.id].orEmpty().map { it.toModel() },
                ink = InkStrokeRow.toElements(ink[board.id].orEmpty()),
                images = images[board.id].orEmpty().map { it.toModel() },
            ))
        }
    }.await()

    /** Read and archive only committed content on the same actor as board writes and image collection. */
    suspend fun exportBackup(boardIds: Set<Long>?, openOutput: () -> OutputStream?) = submit {
        val boards = dao.boards().filter { boardIds == null || it.id in boardIds }
        require(boards.isNotEmpty() && (boardIds == null || boards.size == boardIds.size))
        val budget = BackupModelBudget()
        val backup = buildList {
            boards.forEach { board ->
                val item = BackupBoard(board.name, read(board).snapshot)
                budget.consumeBoard(item)
                add(item)
            }
        }
        val archive = File.createTempFile("board-backup-", ".zip", directories.backup)
        try {
            archive.outputStream().use { output ->
                BoardBackupCodec.write(output, backup, imageAssets::openOriginal)
            }
            requireNotNull(openOutput()).use { output ->
                archive.inputStream().use { it.copyTo(output) }
            }
        } finally { archive.delete() }
        Unit
    }.await()

    /** Images are validated before a single transaction publishes all remapped boards. */
    suspend fun importBackup(openInput: () -> InputStream?): Int = submit {
        val assets = mutableMapOf<String, ImageAsset>()
        val archive = File.createTempFile("board-backup-", ".zip", directories.backup)
        try {
            requireNotNull(openInput()).use { input -> BoardBackupCodec.stage(input, archive) }
            val boards = BoardBackupCodec.read(archive) { oldId, bytes ->
                assets[oldId] = imageAssets.import(bytes, UUID.randomUUID().toString())
            }
            val prepared = boards.map { board ->
                val snapshot = board.snapshot.duplicated()
                val remapped = snapshot.copy(images = snapshot.images.map { image ->
                    val asset = assets.getValue(image.assetId)
                    require(asset.intrinsicWidth == image.intrinsicWidth &&
                        asset.intrinsicHeight == image.intrinsicHeight)
                    image.copy(assetId = asset.assetId)
                })
                validateSnapshot(remapped)
                board.name to remapped
            }
            dao.createBoardsWithSnapshots(prepared).size
        } finally {
            archive.delete()
            // Serialized collector removes imported assets on validation/DB rollback; committed references survive.
            collectImages()
        }
    }.await()

    suspend fun savedBoard(boardId: Long): StoredBoard? = submit {
        dao.board(boardId)?.let { read(it) }
    }.await()

    suspend fun open(boardId: Long): StoredBoard? = submit {
        dao.board(boardId)?.let { board ->
            check(preferences.edit().putLong("lastOpenedBoardId", boardId).commit()) {
                "利用状態を保存できません"
            }
            read(board)
        }
    }.await()

    suspend fun create(name: String = BoardNames.DEFAULT_NAME): StoredBoard = submit {
        val board = dao.createBoard(name)
        check(preferences.edit().putLong("lastOpenedBoardId", board.id).commit()) {
            "利用状態を保存できません"
        }
        read(board)
    }.await()

    suspend fun rename(boardId: Long, name: String): Boolean = submit {
        dao.renameBoard(boardId, name, System.currentTimeMillis()) == 1
    }.await()

    suspend fun duplicate(boardId: Long): StoredBoard? = submit {
        dao.board(boardId)?.let { source ->
            val snapshot = read(source).snapshot.duplicated()
            val name = (source.name.ifBlank { BoardNames.DEFAULT_NAME }) + BoardNames.DUPLICATE_SUFFIX
            val result = dao.createBoardWithSnapshot(name, snapshot)
            read(result)
        }
    }.await()

    suspend fun delete(boardId: Long): Boolean = submit {
        val removed = dao.deleteBoard(boardId)
        if (removed) {
            val settings = preferences.edit()
            viewportPreferences.remove(boardId, settings)
            if (preferences.getLong("lastOpenedBoardId", -1) == boardId)
                settings.remove("lastOpenedBoardId")
            if (preferences.getLong("guideEligibleBoardId", -1) == boardId)
                settings.remove("guideEligibleBoardId")
            check(settings.commit()) { "利用状態を保存できません" }
            collectImages()
        }
        removed
    }.await()

    fun save(boardId: Long, snapshot: BoardSnapshot): Deferred<Unit> {
        validateSnapshot(snapshot)
        val pin = pinImagesForSave(snapshot)
        return submit {
            try { dao.replaceAll(boardId,
                snapshot.texts.map { TextElementRow.fromModel(boardId, it) },
                snapshot.shapes.map { SpatialElementRow.fromModel(boardId, it) },
                snapshot.arrows.map { ArrowElementRow.fromModel(boardId, it) },
                snapshot.ink.flatMap { InkStrokeRow.fromModel(boardId, it) },
                snapshot.images.map { ImageElementRow.fromModel(boardId, it) })
            } finally { pin.close(); collectImages() }
        }
    }

    fun saveShare(boardId: Long, snapshot: BoardSnapshot, receipt: ShareImportReceiptRow): Deferred<Unit> {
        require(receipt.boardId == boardId)
        validateSnapshot(snapshot)
        val result = CompletableDeferred<Unit>()
        val pin = pinImagesForSave(snapshot)
        check(operations.trySend {
            try { executeShareOperation(result) {
                dao.replaceAllForShare(receipt,
                    snapshot.texts.map { TextElementRow.fromModel(boardId, it) },
                    snapshot.shapes.map { SpatialElementRow.fromModel(boardId, it) },
                    snapshot.arrows.map { ArrowElementRow.fromModel(boardId, it) },
                    snapshot.ink.flatMap { InkStrokeRow.fromModel(boardId, it) },
                    snapshot.images.map { ImageElementRow.fromModel(boardId, it) })
            } } finally { pin.close(); collectImages() }
        }.isSuccess)
        return result
    }

    private fun validateSnapshot(snapshot: BoardSnapshot) {
        val targets = (snapshot.texts.map { it.id } + snapshot.shapes.map { it.id } + snapshot.images.map { it.id }).toSet()
        require(snapshot.arrows.all { arrow ->
            listOf(arrow.from, arrow.to).all { it !is ArrowEnd.Attached || it.targetId in targets }
        }) { "矢印の接続先が見つかりません" }
    }

    // 既存の単一ボード画面は読み書きとも ID 1 に固定する。複数ボードは ID 指定 API を使う。
    suspend fun load(): BoardSnapshot {
        val restored = restore()
        return if (restored?.details?.id == 1L) restored.snapshot
        else savedBoard(1L)?.snapshot ?: BoardSnapshot()
    }
    fun save(snapshot: BoardSnapshot): Deferred<Unit> = save(1L, snapshot)

    fun shouldShowGuide(boardId: Long, snapshot: BoardSnapshot): Boolean =
        !preferences.getBoolean("guideDismissed", false) &&
            preferences.getLong("guideEligibleBoardId", -1) == boardId &&
            snapshot.texts.isEmpty() && snapshot.shapes.isEmpty() &&
            snapshot.arrows.isEmpty() && snapshot.ink.isEmpty() && snapshot.images.isEmpty()

    suspend fun dismissGuide() = submit {
        check(preferences.edit().putBoolean("guideDismissed", true)
            .remove("guideEligibleBoardId").commit()) { "利用状態を保存できません" }
    }.await()

    companion object {
        @Volatile private var instance: CanvasStore? = null

        fun get(context: Context): CanvasStore = instance ?: synchronized(this) {
            instance ?: CanvasStore(context.applicationContext).also { instance = it }
        }
    }
}
