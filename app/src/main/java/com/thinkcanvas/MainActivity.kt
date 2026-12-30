package com.thinkcanvas

import android.graphics.Bitmap
import android.content.Intent
import android.os.Bundle
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.withStateAtLeast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.lifecycleScope
import com.thinkcanvas.board.BoardActionsDialog
import com.thinkcanvas.board.BoardActionsOwner
import com.thinkcanvas.board.BoardImageRenderer
import com.thinkcanvas.board.BoardListScreen
import com.thinkcanvas.board.ExportTypography
import com.thinkcanvas.board.GuideSheet
import com.thinkcanvas.board.GuideViewModel
import com.thinkcanvas.board.ImageDelivery
import com.thinkcanvas.board.ShareSheet
import com.thinkcanvas.board.planShare
import com.thinkcanvas.canvas.BoardSnapshot
import com.thinkcanvas.canvas.BoardState
import com.thinkcanvas.canvas.CanvasScreen
import com.thinkcanvas.data.CanvasStore
import com.thinkcanvas.data.StoredBoard
import com.thinkcanvas.data.BoardRow
import com.thinkcanvas.data.ShareImportReceiptRow
import com.thinkcanvas.canvas.WorldPoint
import com.thinkcanvas.share.IncomingShare
import com.thinkcanvas.share.ShareImportDialog
import com.thinkcanvas.share.ShareImportPhase
import com.thinkcanvas.share.ShareImportViewModel
import com.thinkcanvas.share.sharedPlainText
import com.thinkcanvas.share.loadSharePreviewIfReady
import com.thinkcanvas.share.loadShareBoardsIfCurrent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import com.thinkcanvas.theme.CanvasPalette

private data class ShareDialogState(
    val requestId: Long,
    val title: String,
    val bitmap: Bitmap? = null,
    val message: String? = null,
)

private sealed interface Page {
    data object Loading : Page
    data object List : Page
    data class Board(val id: Long, val name: String, val state: BoardState) : Page
}

class MainActivity : ComponentActivity() {
    private var navigationTargetIsList = false
    private lateinit var shareImports: ShareImportViewModel
    private lateinit var activeBoardSessions: BoardSessionViewModel
    private lateinit var draftRecovery: DraftRecoveryViewModel
    private lateinit var imageImports: com.thinkcanvas.image.ImageImportViewModel
    private var photoImageRequestId: String? = null
    private var fileImageRequestId: String? = null

    @Suppress("DEPRECATION")
    private fun incomingText(intent: Intent): String? = try {
        sharedPlainText(intent.action, intent.type, intent.extras?.get(Intent.EXTRA_TEXT))
    } catch (_: RuntimeException) { null }

    @Suppress("DEPRECATION")
    private fun incomingImage(intent: Intent): Uri? = try {
        if (intent.action != Intent.ACTION_SEND ||
            intent.type !in setOf("image/jpeg", "image/png", "image/webp")) null
        else (intent.extras?.get(Intent.EXTRA_STREAM) as? Uri)?.takeIf { uri ->
            uri.scheme == "content" && (intent.clipData?.let {
                it.itemCount == 1 && (it.getItemAt(0).uri == null || it.getItemAt(0).uri == uri)
            } ?: true)
        }
    } catch (_: RuntimeException) { null }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Admission uses this delivery directly; the original task launch Intent stays unchanged.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (intent.action !in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) return
        val text = incomingText(intent)
        val image = incomingImage(intent)
        val message = when {
            text == null && image == null -> getString(R.string.share_import_unsupported)
            !(if (text != null) shareImports.receive(text) else shareImports.receive(checkNotNull(image))) ->
                getString(R.string.share_import_busy)
            else -> getString(R.string.share_import_received)
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        if (isFinishing && ::draftRecovery.isInitialized) draftRecovery.finishTask()
        if (isFinishing && ::shareImports.isInitialized && ::activeBoardSessions.isInitialized) {
            val request = shareImports.state.request
            if (request?.accepted == true)
                activeBoardSessions.cancelShareImport(checkNotNull(request.destinationId), request.requestId)
            val store = CanvasStore.get(applicationContext)
            shareImports.finishTask { record -> store.clearShareCheckpoint(record) }
            if (::imageImports.isInitialized)
                imageImports.finishTask(activeBoardSessions) { token -> store.clearImageCheckpoint(token) }
        }
        super.onDestroy()
    }

    override fun onStop() {
        if (::draftRecovery.isInitialized) draftRecovery.flush()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::draftRecovery.isInitialized) {
            draftRecovery.flush()
            outState.putBundle("draftRecovery", draftRecovery.reference()?.toBundle())
        }
        outState.putBoolean("navigationTargetIsList", navigationTargetIsList)
        if (::shareImports.isInitialized) outState.putString("shareTaskToken", shareImports.taskToken)
        if (::imageImports.isInitialized) outState.putString("imageTaskToken", imageImports.taskToken)
        outState.putString("photoImageRequestId", photoImageRequestId)
        outState.putString("fileImageRequestId", fileImageRequestId)
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        navigationTargetIsList = savedInstanceState?.getBoolean("navigationTargetIsList") == true
        val transparent = android.graphics.Color.TRANSPARENT
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(transparent, transparent),
            navigationBarStyle = SystemBarStyle.light(transparent, transparent),
        )
        val store = CanvasStore.get(this)
        val boardSessions = ViewModelProvider(this)[BoardSessionViewModel::class.java]
        activeBoardSessions = boardSessions
        draftRecovery = ViewModelProvider(this)[DraftRecoveryViewModel::class.java]
        draftRecovery.initialize(File(noBackupFilesDir, "editor-draft"),
            DraftRecoveryReference.from(savedInstanceState?.getBundle("draftRecovery")), boardSessions)
        boardSessions.setSaveOperation { boardId, snapshot -> store.save(boardId, snapshot) }
        boardSessions.setShareSaveOperation { boardId, snapshot, receipt -> store.saveShare(boardId, snapshot, receipt) }
        boardSessions.setImageRootsOperation(store::setSessionImageRoots)
        shareImports = ViewModelProvider(this)[ShareImportViewModel::class.java]
        val historyLaunch = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        val restoringTask = savedInstanceState != null || historyLaunch
        imageImports = ViewModelProvider(this)[com.thinkcanvas.image.ImageImportViewModel::class.java]
        imageImports.initialize(store, savedInstanceState?.getString("imageTaskToken"))
        photoImageRequestId = savedInstanceState?.getString("photoImageRequestId")
        fileImageRequestId = savedInstanceState?.getString("fileImageRequestId")
        val imageResources = com.thinkcanvas.image.ImageResources.get(store)
        val initialShareAttempt = intent.action in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)
        val initialShare = if (restoringTask) null else (
            incomingText(intent)?.let { IncomingShare.Text(it) }
                ?: incomingImage(intent)?.let { IncomingShare.Image(it) })
        shareImports.initialize(File(filesDir, "share-import"), restoringTask,
            savedInstanceState?.getString("shareTaskToken"), initialShare, store)
        val boardListActions = ViewModelProvider(this)[BoardListActionViewModel::class.java]
        val boardBackup = ViewModelProvider(this)[BoardBackupViewModel::class.java]
        val page = mutableStateOf<Page>(Page.Loading)
        val cards = mutableStateOf<List<StoredBoard>>(emptyList())
        val guide = ViewModelProvider(this)[GuideViewModel::class.java]
        val transientPending = mutableStateOf(false)
        val errorMessage = mutableStateOf<String?>(null)
        val startupLoadFailed = mutableStateOf(false)
        val shareDialog = mutableStateOf<ShareDialogState?>(null)
        val shareBusy = mutableStateOf(false)
        val boardActionsOwner = BoardActionsOwner()
        val boardActionBusy = mutableStateOf(false)
        val importBoards = mutableStateOf<List<BoardRow>>(emptyList())
        val canvasReady = mutableStateOf(false)
        val listReady = mutableStateOf(true)
        val canvasOwnerId = mutableStateOf<Long?>(null)
        var canvasNeutralGuard: (() -> Boolean)? = null
        var listNeutralGuard: (() -> Boolean)? = null
        var shareRequestId = 0L

        fun notice(message: String) = Toast.makeText(this@MainActivity, message,
            Toast.LENGTH_SHORT).show()

        if (!restoringTask && initialShareAttempt && initialShare == null)
            notice(getString(R.string.share_import_unsupported))

        val shareResult = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()) {
            notice(getString(R.string.share_menu_closed))
        }
        val photoPicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            val requestId = photoImageRequestId
            photoImageRequestId = null
            imageImports.receive(requestId, com.thinkcanvas.image.ImagePickerSource.PHOTO, uri)
        }
        val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val requestId = fileImageRequestId
            fileImageRequestId = null
            imageImports.receive(requestId, com.thinkcanvas.image.ImagePickerSource.FILE, uri)
        }

        val backupExportPicker = registerForActivityResult(
            ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            boardBackup.receive(uri, exporting = true)
        }
        val backupImportPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            boardBackup.receive(uri, exporting = false)
        }

        fun dismissShare() {
            // 公開済み Bitmap は Compose の描画が参照し得るため、解放は GC に任せる。
            shareDialog.value = null
        }

        fun showShare(title: String, snapshot: BoardSnapshot, typography: ExportTypography,
                      selectedIds: Set<String>? = null) {
            val request = ++shareRequestId
            dismissShare()
            shareDialog.value = ShareDialogState(request, title)
            lifecycleScope.launch {
                try {
                    val plan = withContext(Dispatchers.Default) {
                        val bounds = BoardImageRenderer.renderedBounds(snapshot, typography)
                        planShare(snapshot, selectedIds, bounds, typography)
                    }
                    val bitmap = store.withImageAssets(snapshot.images.filter { it.id in plan.includedIds }
                        .map { it.assetId }.toSet()) { BoardImageRenderer.render(plan, it) }
                    if (shareDialog.value?.requestId == request)
                        shareDialog.value = ShareDialogState(request, title, bitmap)
                    // この render 結果は shareDialog に公開されていない。
                    else bitmap.recycle()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: IllegalArgumentException) {
                    if (shareDialog.value?.requestId == request)
                        shareDialog.value = ShareDialogState(request, title,
                            message = error.message ?: getString(R.string.share_image_create_failed))
                } catch (_: OutOfMemoryError) {
                    if (shareDialog.value?.requestId == request)
                        shareDialog.value = ShareDialogState(request, title,
                            message = getString(R.string.share_image_too_large))
                } catch (error: Exception) {
                    if (shareDialog.value?.requestId == request)
                        shareDialog.value = ShareDialogState(request, title,
                            message = error.message ?: getString(R.string.share_image_create_failed))
                }
            }
        }

        fun deliver(kind: Int) {
            if (shareBusy.value) return
            val bitmap = shareDialog.value?.bitmap ?: return
            shareBusy.value = true
            lifecycleScope.launch {
                try {
                    val bytes = ImageDelivery.png(bitmap)
                    when (kind) {
                        0 -> {
                            ImageDelivery.saveToPhotos(this@MainActivity, bytes)
                            dismissShare()
                            notice(getString(R.string.share_image_saved))
                        }
                        1 -> {
                            val uri = ImageDelivery.cacheUri(this@MainActivity, bytes)
                            ImageDelivery.copy(this@MainActivity, uri)
                            dismissShare()
                            notice(getString(R.string.share_image_copied))
                        }
                        else -> {
                            val uri = ImageDelivery.cacheUri(this@MainActivity, bytes)
                            shareResult.launch(ImageDelivery.shareIntent(this@MainActivity, uri))
                            dismissShare()
                            notice(getString(R.string.share_menu_opened))
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: OutOfMemoryError) {
                    errorMessage.value = getString(R.string.share_image_out_of_memory)
                } catch (error: Exception) {
                    errorMessage.value = error.message ?: getString(R.string.share_image_deliver_failed)
                } finally {
                    shareBusy.value = false
                }
            }
        }

        fun openBoard(stored: StoredBoard) {
            navigationTargetIsList = false
            page.value = Page.Board(stored.details.id, stored.details.name,
                boardSessions.stateFor(stored.details.id, stored.snapshot))
            draftRecovery.validateBoard(stored.details.id)
            val noImport = shareImports.state.request == null &&
                imageImports.state.phase == com.thinkcanvas.image.ImageImportPhase.IDLE
            if (draftRecovery.pendingFor(stored.details.id) == null && noImport &&
                store.shouldShowGuide(stored.details.id, stored.snapshot)) guide.show()
        }

        suspend fun showList(preserveGuide: Boolean = false) {
            cards.value = store.boardsWithContent()
            navigationTargetIsList = true
            if (!preserveGuide) guide.dismiss()
            page.value = Page.List
        }

        fun performTransient(action: suspend () -> Unit) {
            if (transientPending.value) return
            transientPending.value = true
            lifecycleScope.launch {
                try {
                    action()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    errorMessage.value = error.message ?: getString(R.string.operation_failed)
                } finally {
                    transientPending.value = false
                }
            }
        }

        fun listTransferBusy() = boardListActions.state.value != BoardListActionState.Idle ||
            boardBackup.state != BoardBackupState.Idle

        fun admitListOperation(start: () -> Unit) {
            val importBlocked = shareImports.state.blocksCanvas || imageImports.state.blocksCanvas
            if (importBlocked || transientPending.value || listTransferBusy()) return
            start()
        }

        fun dismissListActionFailure() {
            val failed = boardListActions.state.value as? BoardListActionState.Failed
            if (failed == null) {
                errorMessage.value = null
                startupLoadFailed.value = false
                return
            }
            if (transientPending.value) {
                errorMessage.value = failed.message
                return
            }
            transientPending.value = true
            lifecycleScope.launch {
                try {
                    val restoredCards = store.boardsWithContent()
                    lifecycle.withStateAtLeast(Lifecycle.State.STARTED) {
                        if (boardListActions.state.value == failed) {
                            cards.value = restoredCards
                            navigationTargetIsList = true
                            guide.dismiss()
                            page.value = Page.List
                            boardListActions.acknowledgeFailure(failed)
                            errorMessage.value = null
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    errorMessage.value = error.message ?: getString(R.string.board_list_load_failed)
                } finally {
                    transientPending.value = false
                }
            }
        }

        fun retryStartupLoad() {
            if (transientPending.value) return
            errorMessage.value = null
            startupLoadFailed.value = false
            performTransient {
                try {
                    showList()
                } catch (error: Exception) {
                    startupLoadFailed.value = true
                    navigationTargetIsList = true
                    page.value = Page.List
                    throw error
                }
            }
        }

        setContent {
            val listActionState = boardListActions.state.value
            val backupState = boardBackup.state
            val importState = shareImports.state
            val imageState = imageImports.state
            fun draftOffer() = (page.value as? Page.Board)?.let { draftRecovery.pendingFor(it.id) }
            fun draftOfferBlocksCanvas() = draftOffer() != null &&
                !shareImports.state.blocksCanvas && !imageImports.state.blocksCanvas
            val recoveryOffer = draftOffer()
            fun baseImportReady(ignoreImage: Boolean = false): Boolean {
                if (draftOfferBlocksCanvas()) return false
                if (!ignoreImage && imageImports.state.blocksCanvas) return false
                val dialogVisible = guide.state.visible || errorMessage.value != null || shareDialog.value != null ||
                    boardActionsOwner.current != null || boardActionBusy.value
                if (dialogVisible || transientPending.value || shareBusy.value) return false
                if (listTransferBusy()) return false
                return when (val shown = page.value) {
                    is Page.Board -> canvasOwnerId.value == shown.id && canvasNeutralGuard?.invoke() == true
                    Page.List -> listNeutralGuard?.invoke() ?: listReady.value
                    Page.Loading -> false
                }
            }
            LaunchedEffect(imageState.phase, imageState.request?.requestId, imageState.launchNeeded,
                page.value, canvasReady.value, canvasOwnerId.value, transientPending.value,
                guide.state.visible, errorMessage.value, shareDialog.value, shareBusy.value,
                boardActionsOwner.current, boardActionBusy.value,
                listActionState, backupState, recoveryOffer) {
                val request = imageImports.state.request ?: return@LaunchedEffect
                try {
                    when (imageImports.state.phase) {
                        com.thinkcanvas.image.ImageImportPhase.PICKER -> {
                            if (imageImports.consumeLaunch(request.requestId)) {
                                when (request.source) {
                                    com.thinkcanvas.image.ImagePickerSource.PHOTO -> {
                                        photoImageRequestId = request.requestId
                                        photoPicker.launch(androidx.activity.result.PickVisualMediaRequest(
                                            ActivityResultContracts.PickVisualMedia.ImageOnly))
                                    }
                                    com.thinkcanvas.image.ImagePickerSource.FILE -> {
                                        fileImageRequestId = request.requestId
                                        filePicker.launch(arrayOf("image/jpeg", "image/png", "image/webp"))
                                    }
                                }
                            }
                        }
                        com.thinkcanvas.image.ImageImportPhase.ACCEPTED -> {
                            if (page.value == Page.Loading) return@LaunchedEffect
                            val receipt = store.shareReceipt(request.requestId)
                            if (receipt != null) {
                                check(receipt.boardId == request.boardId && receipt.elementId == request.elementId)
                                imageImports.completeFromReceipt(request.requestId)
                                return@LaunchedEffect
                            }
                            if (shareImports.state.blocksCanvas || !baseImportReady(ignoreImage = true)) return@LaunchedEffect
                            val candidate = page.value
                            val stored = store.savedBoard(request.boardId)
                            if (stored == null) {
                                imageImports.rejectUnavailableDestination(request.requestId)
                                return@LaunchedEffect
                            }
                            if (page.value !== candidate || !baseImportReady(ignoreImage = true) ||
                                imageImports.state.phase != com.thinkcanvas.image.ImageImportPhase.ACCEPTED ||
                                imageImports.state.request?.requestId != request.requestId) return@LaunchedEffect
                            val shown = candidate as? Page.Board
                            if (shown?.id != request.boardId) {
                                if (imageImports.state.manualRetry) openBoard(stored) else imageImports.fail(request.requestId)
                                return@LaunchedEffect
                            }
                            val ack = boardSessions.requestImageImport(shown.id, shown.state.snapshot(),
                                ShareImportReceiptRow(request.requestId, shown.id, request.elementId),
                                checkNotNull(request.accepted)) ?: return@LaunchedEffect
                            imageImports.observeSave(ack, boardSessions.saveStateFor(shown.id, shown.state.snapshot()))
                        }
                        else -> Unit
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { imageImports.fail(request.requestId) }
            }
            LaunchedEffect(draftRecovery.noticeMessageRes) {
                draftRecovery.noticeMessageRes?.let { notice(getString(it)); draftRecovery.consumeNotice() }
            }
            LaunchedEffect(shareImports.noticeMessageRes) {
                shareImports.noticeMessageRes?.let { notice(getString(it)); shareImports.consumeNotice() }
            }
            LaunchedEffect(importState.phase, importState.request?.requestId,
                importState.request?.destinationId, importState.writing, imageState.phase, imageState.hidden, page.value,
                canvasReady.value, canvasOwnerId.value, listReady.value, transientPending.value, guide.state.visible,
                errorMessage.value, shareDialog.value, shareBusy.value,
                boardActionsOwner.current, boardActionBusy.value, listActionState, backupState, recoveryOffer) {
                val request = shareImports.state.request ?: return@LaunchedEffect
                if (shareImports.state.writing) return@LaunchedEffect
                try {
                    if (shareImports.state.phase == ShareImportPhase.DEFERRED ||
                        shareImports.state.phase == ShareImportPhase.OPENING) {
                        val receipt = store.shareReceipt(request.requestId)
                        if (receipt != null) {
                            check(receipt.elementId == request.elementId)
                            // An old preview's candidate is not the accepted destination authority.
                            check(!request.accepted || receipt.boardId == request.destinationId)
                            shareImports.completeFromReceipt()
                            return@LaunchedEffect
                        }
                    }
                    when (shareImports.state.phase) {
                        ShareImportPhase.DEFERRED -> {
                            val candidatePage = page.value
                            loadSharePreviewIfReady(
                                isReady = { page.value === candidatePage &&
                                    shareImports.state.phase == ShareImportPhase.DEFERRED &&
                                    shareImports.state.request?.requestId == request.requestId &&
                                    !shareImports.state.writing && baseImportReady() },
                                loadBoards = { store.boards() },
                                candidateId = { (candidatePage as? Page.Board)?.id ?:
                                    store.lastOpenedBoard()?.details?.id },
                                present = { boards, candidate ->
                                    importBoards.value = boards
                                    shareImports.present(candidate)
                                },
                            )
                        }
                        ShareImportPhase.PREVIEW, ShareImportPhase.PICKER -> {
                            val lookupState = shareImports.state
                            loadShareBoardsIfCurrent(
                                isCurrent = { shareImports.state === lookupState },
                                loadBoards = { store.boards() },
                            ) { boards ->
                                importBoards.value = boards
                                if (lookupState.phase == ShareImportPhase.PREVIEW &&
                                    boards.none { it.id == lookupState.request?.destinationId })
                                    shareImports.missingDestination()
                            }
                        }
                        ShareImportPhase.OPENING -> {
                            if (page.value == Page.Loading || transientPending.value) return@LaunchedEffect
                            val destination = request.destinationId ?: return@LaunchedEffect
                            val shown = page.value as? Page.Board
                            if (shown?.id != destination) {
                                val stored = store.open(destination)
                                if (stored == null) shareImports.missingDestination() else openBoard(stored)
                            } else if (baseImportReady()) {
                                val history = boardSessions.viewportHistoryFor(shown.id, shown.state.snapshot())
                                val focus = history.focus() ?: return@LaunchedEffect
                                shareImports.accept(WorldPoint(focus.centerX, focus.centerY), history.worldSize())
                            }
                        }
                        ShareImportPhase.ACCEPTED -> {
                            val shown = page.value as? Page.Board ?: return@LaunchedEffect
                            if (shown.id != request.destinationId) return@LaunchedEffect
                            val receipt = ShareImportReceiptRow(request.requestId, shown.id, request.elementId)
                            val image = request.imageElement
                            val acknowledgement = if (image != null)
                                boardSessions.requestImageImport(shown.id, shown.state.snapshot(), receipt, image,
                                    restoreUncertain = importState.restoredUncertain)
                            else boardSessions.requestShareImport(shown.id, shown.state.snapshot(), receipt,
                                request.element(), restoreUncertain = importState.restoredUncertain)
                            if (acknowledgement == null) return@LaunchedEffect
                            shareImports.observeSave(acknowledgement,
                                boardSessions.saveStateFor(shown.id, shown.state.snapshot()))
                        }
                        else -> Unit
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { shareImports.fail() }
            }
            LaunchedEffect(listActionState) {
                when (val current = listActionState) {
                    is BoardListActionState.Running -> page.value = Page.Loading
                    is BoardListActionState.Completed -> when (val outcome = current.outcome) {
                        is BoardListActionOutcome.OpenBoard -> {
                            lifecycle.withStateAtLeast(Lifecycle.State.STARTED) {
                                if (boardListActions.state.value == current) {
                                    openBoard(outcome.board)
                                    if (current.action == BoardListAction.Create &&
                                        shareImports.state.phase == ShareImportPhase.PICKER)
                                        shareImports.pickBoard(outcome.board.details.id)
                                    boardListActions.consume(current)
                                }
                            }
                        }
                        BoardListActionOutcome.ReloadList -> {
                            val restoredCards = try {
                                store.boardsWithContent()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                lifecycle.withStateAtLeast(Lifecycle.State.STARTED) {
                                    if (boardListActions.state.value == current) {
                                        boardListActions.failContinuation(current,
                                            error.message ?: getString(R.string.board_list_load_failed))
                                    }
                                }
                                return@LaunchedEffect
                            }
                            lifecycle.withStateAtLeast(Lifecycle.State.STARTED) {
                                if (boardListActions.state.value == current) {
                                    cards.value = restoredCards
                                    navigationTargetIsList = true
                                    guide.dismiss()
                                    page.value = Page.List
                                    if (current.action is BoardListAction.Delete) {
                                        boardSessions.discard(current.action.boardId)
                                        draftRecovery.pendingFor(current.action.boardId)?.let {
                                            draftRecovery.resolve(it, restore = false)
                                        }
                                    }
                                    boardListActions.consume(current)
                                }
                            }
                        }
                    }
                    is BoardListActionState.Failed -> errorMessage.value = current.message
                    BoardListActionState.Idle -> Unit
                }
            }
            LaunchedEffect(backupState) {
                val completed = backupState as? BoardBackupState.Completed ?: return@LaunchedEffect
                try {
                    if (completed.importedCount != null) cards.value = store.boardsWithContent()
                    lifecycle.withStateAtLeast(Lifecycle.State.STARTED) {
                        if (boardBackup.state == completed) {
                            if (completed.importedCount != null) {
                                navigationTargetIsList = true
                                page.value = Page.List
                                notice(getString(R.string.board_backup_import_done, completed.importedCount))
                            } else notice(getString(R.string.board_backup_export_done))
                            boardBackup.consume(completed)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    boardBackup.failReload(completed)
                }
            }
            MaterialTheme(colorScheme = lightColorScheme(
                primary = CanvasPalette.Ink,
                secondary = CanvasPalette.Vermilion,
                background = CanvasPalette.Paper,
                surface = CanvasPalette.Paper,
            )) {
                val shareTypography = ExportTypography.from(LocalDensity.current,
                    LocalTextStyle.current)
                androidx.compose.runtime.DisposableEffect(Unit) {
                    onDispose { dismissShare() }
                }
                when (val current = page.value) {
                    Page.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.loading_board))
                    }
                    Page.List -> BoardListScreen(cards.value,
                        imageResources = imageResources,
                        externalInteractionBlocked = { shareImports.state.blocksCanvas || imageImports.state.blocksCanvas ||
                            boardBackup.state != BoardBackupState.Idle },
                        backupBusy = backupState is BoardBackupState.Running,
                        onBackupExport = { ids -> admitListOperation {
                            if (boardBackup.begin(BoardBackupRequest.Export(ids))) {
                                try { backupExportPicker.launch("thinkcanvas-backup.zip") }
                                catch (_: RuntimeException) { boardBackup.failPicker() }
                            }
                        } },
                        onBackupImport = { admitListOperation {
                            if (boardBackup.begin(BoardBackupRequest.Import)) {
                                try {
                                    backupImportPicker.launch(arrayOf("application/zip", "application/octet-stream"))
                                } catch (_: RuntimeException) { boardBackup.failPicker() }
                            }
                        } },
                        onImportReadiness = { ready, guard ->
                            if (page.value == Page.List) { listReady.value = ready; listNeutralGuard = guard }
                        },
                        onOpen = { id -> admitListOperation {
                            boardListActions.start(BoardListAction.Open(id))
                        } },
                        onCreate = { admitListOperation {
                            boardListActions.start(BoardListAction.Create)
                        } },
                        onRename = { id, name ->
                            admitListOperation {
                                boardListActions.start(BoardListAction.Rename(id, name))
                            }
                        },
                        onDuplicate = { id ->
                            admitListOperation {
                                boardListActions.start(BoardListAction.Duplicate(id))
                            }
                        },
                        onDelete = { id -> admitListOperation {
                            boardListActions.start(BoardListAction.Delete(id))
                        } },
                        onShare = { id -> admitListOperation {
                            performTransient {
                                val stored = store.savedBoard(id) ?: error("ボードが見つかりません")
                                showShare(stored.details.name, stored.snapshot, shareTypography)
                            }
                        } },
                        onHelp = { if (!shareImports.state.blocksCanvas && !imageImports.state.blocksCanvas &&
                            boardBackup.state == BoardBackupState.Idle) guide.show() },
                    )
                    is Page.Board -> key(current.id) {
                        CanvasScreen(current.state,
                            boardName = current.name.ifBlank { stringResource(R.string.board_name) },
                            editorSession = boardSessions.textEditorFor(current.id, current.state.snapshot()),
                            viewportHistory = boardSessions.viewportHistoryFor(current.id, current.state.snapshot()),
                            initialViewport = remember(current.id) { store.viewportPreferences.read(current.id) },
                            onSaveViewport = { focus -> store.viewportPreferences.write(current.id, focus) },
                            imageResources = imageResources,
                            externalInteractionBlocked = { shareImports.state.blocksCanvas || imageImports.state.blocksCanvas ||
                                draftOfferBlocksCanvas() || boardActionsOwner.current != null ||
                                boardActionBusy.value || (page.value as? Page.Board)?.id != current.id },
                            onAddImage = { source, center, width, height ->
                                if (imageImports.state.phase == com.thinkcanvas.image.ImageImportPhase.FAILED)
                                    imageImports.showFailure()
                                else if (!shareImports.state.blocksCanvas && baseImportReady())
                                    imageImports.begin(source, current.id, center, width, height)
                            },
                            onImportReadiness = { ready, guard ->
                                if ((page.value as? Page.Board)?.id == current.id) {
                                    canvasOwnerId.value = current.id
                                    canvasNeutralGuard = guard
                                    canvasReady.value = ready
                                }
                            },
                            saveState = boardSessions.saveStateFor(current.id, current.state.snapshot()),
                            onRequestSave = { snapshot -> boardSessions.requestSave(current.id, snapshot) },
                            onRetrySave = { if (!shareImports.state.blocksCanvas) boardSessions.retrySave(current.id) },
                            onOpenList = {
                                val importBlocked = shareImports.state.blocksCanvas || imageImports.state.blocksCanvas
                                val actionBlocked = transientPending.value || boardActionsOwner.current != null ||
                                    boardActionBusy.value
                                fun sessionReady(): Boolean {
                                    val state = boardSessions.saveStateFor(current.id, current.state.snapshot()).value
                                    return state == BoardSaveState.Idle && listActionState == BoardListActionState.Idle
                                }
                                if (!importBlocked && !actionBlocked && sessionReady()) {
                                    navigationTargetIsList = true
                                    page.value = Page.Loading
                                    performTransient {
                                        try { showList() }
                                        catch (error: Exception) {
                                            navigationTargetIsList = false
                                            page.value = current
                                            throw error
                                        }
                                    }
                                }
                            },
                            onBoardActions = {
                                val ownsPage = page.value === current &&
                                    lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                                if (!shareImports.state.blocksCanvas && baseImportReady() && ownsPage)
                                    boardActionsOwner.open(current.id)
                            },
                            onShareSelection = { ids ->
                                val importBlocked = shareImports.state.blocksCanvas || imageImports.state.blocksCanvas
                                val actionBlocked = boardActionsOwner.current != null || boardActionBusy.value
                                if (!importBlocked && !actionBlocked) performTransient {
                                    val stored = store.savedBoard(current.id)
                                        ?: error("ボードが見つかりません")
                                    showShare(stored.details.name, stored.snapshot, shareTypography, ids)
                                }
                            },
                            )
                    }
                }
                if (imageState.phase == com.thinkcanvas.image.ImageImportPhase.FAILED && !imageState.hidden) {
                    AlertDialog(onDismissRequest = { imageImports.hideFailure() }, title = { Text(stringResource(R.string.image_import_failed_title)) },
                        text = { Text(stringResource(imageState.messageRes)) },
                        confirmButton = { TextButton(onClick = {
                            val shown = page.value as? Page.Board
                            val request = imageImports.state.request
                            val savingFailed = shown != null && shown.id == request?.boardId &&
                                boardSessions.saveStateFor(shown.id, shown.state.snapshot()).value is BoardSaveState.Failed
                            if (savingFailed || baseImportReady(ignoreImage = true)) imageImports.retry(boardSessions)
                        }) { Text(stringResource(if (imageState.request?.accepted == null) R.string.image_import_pick_again else R.string.retry)) } },
                        dismissButton = { TextButton(onClick = { imageImports.hideFailure() }) { Text(stringResource(R.string.dialog_close)) } })
                }
                val shownBoard = page.value as? Page.Board
                val boardActionsRequest = boardActionsOwner.current
                if (shownBoard != null && boardActionsRequest != null && boardActionsRequest.boardId == shownBoard.id) {
                    fun savedBoardReady(): Boolean {
                        val snapshot = shownBoard.state.snapshot()
                        val editor = boardSessions.textEditorFor(shownBoard.id, snapshot)
                        return page.value === shownBoard &&
                            boardSessions.saveStateFor(shownBoard.id, snapshot).value == BoardSaveState.Idle &&
                            editor.draft.value == null && editor.regionNameDraft.value == null &&
                            editor.imageDescriptionDraft.value == null &&
                            editor.pendingDraftAcknowledgement.value == null &&
                            editor.pendingImageAcknowledgement.value == null
                    }
                    fun submitBoardAction(name: String?) {
                        val ownsRequest = page.value === shownBoard &&
                            boardActionsOwner.current === boardActionsRequest &&
                            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                        if (!ownsRequest) return
                        val busy = transientPending.value || boardActionBusy.value
                        val importBlocked = shareImports.state.blocksCanvas || imageImports.state.blocksCanvas
                        val ready = !busy && !importBlocked && savedBoardReady()
                        if (!ready || !boardActionsOwner.retire(boardActionsRequest)) return
                        boardActionBusy.value = true
                        performTransient {
                            try {
                                if (name != null) {
                                    check(store.rename(shownBoard.id, name.trim())) {
                                        getString(R.string.operation_failed)
                                    }
                                    if (page.value === shownBoard) page.value = shownBoard.copy(name = name.trim())
                                } else {
                                    val admittedSnapshot = shownBoard.state.snapshot()
                                    val stored = store.savedBoard(shownBoard.id)
                                        ?: error(getString(R.string.operation_failed))
                                    // The saved board is the renderer authority. Compare the live session before
                                    // and after the serialized read, not persisted/encoded Ink float geometry.
                                    check(savedBoardReady() && admittedSnapshot == shownBoard.state.snapshot()) {
                                        getString(R.string.operation_failed)
                                    }
                                    showShare(stored.details.name, stored.snapshot, shareTypography)
                                }
                            } finally { boardActionBusy.value = false }
                        }
                    }
                    key(boardActionsRequest) {
                        BoardActionsDialog(shownBoard.name,
                            onRename = { submitBoardAction(it) },
                            onShare = { submitBoardAction(null) },
                            onDismiss = { boardActionsOwner.retire(boardActionsRequest) })
                    }
                }
                val noOtherDialog = !guide.state.visible && errorMessage.value == null &&
                    shareDialog.value == null && boardActionsOwner.current == null && !boardActionBusy.value
                val recoveryReady = !transientPending.value && listActionState == BoardListActionState.Idle &&
                    backupState == BoardBackupState.Idle
                val canShowRecovery = noOtherDialog && recoveryReady
                if (canShowRecovery && recoveryOffer != null && draftOfferBlocksCanvas()) {
                    DraftRecoveryDialog(
                        onRestore = {
                            if (draftOffer() == recoveryOffer && draftOfferBlocksCanvas())
                                draftRecovery.resolve(recoveryOffer, restore = true)
                        },
                        onDiscard = {
                            if (draftOffer() == recoveryOffer && draftOfferBlocksCanvas())
                                draftRecovery.resolve(recoveryOffer, restore = false)
                        },
                    )
                }
                val canShowShare = noOtherDialog && !imageState.blocksCanvas && backupState == BoardBackupState.Idle
                if (canShowShare && !draftOfferBlocksCanvas()) {
                    ShareImportDialog(importState, importBoards.value,
                    imageResources = imageResources,
                    destinationName = importBoards.value.firstOrNull { it.id == importState.request?.destinationId }?.name,
                    destinationReady = baseImportReady(),
                    onPick = { if (shareImports.state.phase == ShareImportPhase.PICKER &&
                        boardListActions.state.value == BoardListActionState.Idle && !transientPending.value)
                        shareImports.pickBoard(it) },
                    onChange = { shareImports.showPicker() },
                    onCreate = {
                        if (shareImports.state.phase == ShareImportPhase.PICKER && !shareImports.state.writing &&
                            boardListActions.state.value == BoardListActionState.Idle && !transientPending.value)
                            boardListActions.start(BoardListAction.Create)
                    },
                    onConfirm = { if (baseImportReady()) shareImports.confirm(importState.request) },
                    onCancel = { shareImports.cancel() },
                    onRetry = {
                        val request = shareImports.state.request
                        if (shareImports.state.phase == ShareImportPhase.FAILED) {
                            request?.destinationId?.let { boardSessions.retrySave(it) }
                            shareImports.retryOpening()
                        }
                    })
                }
                shareDialog.value?.let { sharing ->
                    ShareSheet(sharing.title, sharing.bitmap, sharing.message, shareBusy.value,
                        onSave = { deliver(0) },
                        onCopy = { deliver(1) },
                        onShare = { deliver(2) },
                        onDismiss = { if (!shareBusy.value) dismissShare() })
                }
                if (guide.state.visible) GuideSheet(
                    saving = { guide.state.saving },
                    onStart = guide::start,
                    onDismiss = guide::dismiss,
                )
                if (backupState is BoardBackupState.Failed) {
                    AlertDialog(onDismissRequest = { boardBackup.consume(backupState) },
                        title = { Text(stringResource(R.string.operation_failed)) },
                        text = { Text(stringResource(backupState.messageRes)) },
                        confirmButton = { TextButton(onClick = { boardBackup.consume(backupState) }) {
                            Text(stringResource(R.string.dialog_close))
                        } })
                }
                (errorMessage.value ?: guide.state.error)?.let { message ->
                    fun dismissFailure() {
                        if (errorMessage.value != null) dismissListActionFailure()
                        else guide.acknowledgeFailure()
                    }
                    AlertDialog(onDismissRequest = { dismissFailure() },
                        title = { Text(stringResource(R.string.operation_failed)) },
                        text = { Text(message) },
                        confirmButton = { TextButton(onClick = { dismissFailure() }) {
                            Text(stringResource(if (startupLoadFailed.value) R.string.failure_to_list else R.string.dialog_close))
                        } },
                        dismissButton = if (startupLoadFailed.value) ({
                            TextButton(onClick = { retryStartupLoad() }) { Text(stringResource(R.string.retry)) }
                        }) else null,
                    )
                }
            }
        }

        if (boardListActions.state.value == BoardListActionState.Idle) {
            performTransient {
                try {
                    shareImports.awaitInitialized()
                    draftRecovery.awaitInitialized()
                    if (navigationTargetIsList) showList(preserveGuide = true)
                    else {
                        val restored = if (shareImports.state.request != null || initialShareAttempt)
                            store.lastOpenedBoard() else store.restore()
                        if (restored == null) showList(preserveGuide = true) else openBoard(restored)
                    }
                } catch (error: Exception) {
                    startupLoadFailed.value = true
                    navigationTargetIsList = true
                    page.value = Page.List
                    throw error
                }
            }
        }
    }
}
