package com.thinkcanvas.share

import com.thinkcanvas.R
import android.net.Uri
import com.thinkcanvas.canvas.ImageElement
import com.thinkcanvas.data.CanvasStore
import com.thinkcanvas.image.ImportedImageAsset
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.thinkcanvas.BoardSaveAcknowledgement
import com.thinkcanvas.BoardSaveState
import com.thinkcanvas.canvas.WorldPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

internal sealed interface IncomingShare {
    data class Text(val value: String) : IncomingShare
    data class Image(val uri: Uri) : IncomingShare
}

/** Task-local admission and durable checkpoint; it never owns a second board writer. */
class ShareImportViewModel : ViewModel() {
    var state by mutableStateOf(ShareImportState())
        private set
    var noticeMessageRes by mutableStateOf<Int?>(null)
        private set
    var taskToken = UUID.randomUUID().toString()
        private set
    private var checkpoint: ShareImportCheckpoint? = null
    private var store: CanvasStore? = null
    private var copying: Deferred<ImportedImageAsset>? = null
    private var initialization: Job? = null
    private var initialized = false
    private var watchedRequestId: String? = null

    fun initialize(directory: File, restored: Boolean, savedToken: String?, initialText: String?) =
        initialize(directory, restored, savedToken, initialText?.let { IncomingShare.Text(it) }, null)

    internal fun initialize(directory: File, restored: Boolean, savedToken: String?, incoming: IncomingShare?,
                            store: CanvasStore?) {
        if (initialized) return
        initialized = true
        this.store = store
        val validSaved = ShareImportCheckpoint.validToken(savedToken)
        taskToken = if (restored && validSaved != null) validSaved else taskToken
        val record = ShareImportCheckpoint(directory, taskToken)
        checkpoint = record
        initialization = viewModelScope.launch {
            try {
                restoreOrReceive(record, restored, validSaved, incoming)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A missing/corrupt restored record must never replay the old launch Intent.
                state = ShareImportState(ShareImportPhase.EMPTY)
                noticeMessageRes = R.string.share_restore_failed
            }
        }
    }

    private suspend fun restoreOrReceive(record: ShareImportCheckpoint, restored: Boolean, validSaved: String?,
                                         incoming: IncomingShare?) {
        val existing = prepareCheckpoint(record, restored && validSaved != null)
        if (!restored && incoming is IncomingShare.Image) {
            receiveImage(incoming.uri)
            return
        }
        val request = if (!restored && incoming is IncomingShare.Text)
            ShareImportRequest(text = incoming.value).also { writeCheckpoint(it) } else existing
        state = when {
            request == null -> ShareImportState(ShareImportPhase.EMPTY)
            request.accepted -> ShareImportState(ShareImportPhase.OPENING, request, restoredUncertain = true)
            else -> ShareImportState(ShareImportPhase.DEFERRED, request)
        }
        if (restored && validSaved == null) noticeMessageRes = R.string.share_restore_failed
    }

    private suspend fun prepareCheckpoint(record: ShareImportCheckpoint, restore: Boolean): ShareImportRequest? {
        val owner = store
        return if (owner != null) owner.prepareShareTask(record, restore)
        else withContext(Dispatchers.IO) {
            if (restore) record.read()
            else {
                record.write(null)
                record.discardOtherTasks()
                null
            }
        }
    }

    private fun canReceive() = initialized && state.phase == ShareImportPhase.EMPTY && !state.writing

    suspend fun awaitInitialized() { initialization?.join() }

    fun consumeNotice() { noticeMessageRes = null }

    /** Wait for outstanding atomic IO before erasing a finishing task's private body. */
    fun finishTask(clearRecord: (ShareImportCheckpoint) -> Unit) {
        val record = checkpoint ?: return
        val scopeJob = checkNotNull(viewModelScope.coroutineContext[Job])
        copying?.cancel()
        scopeJob.invokeOnCompletion { clearRecord(record) }
        viewModelScope.cancel()
    }

    fun receive(text: String): Boolean {
        if (!canReceive()) return false
        val request = ShareImportRequest(text = text)
        persist(ShareImportState(ShareImportPhase.DEFERRED, request), request)
        return true
    }

    fun receive(uri: Uri): Boolean {
        if (!canReceive() || store == null) return false
        state = ShareImportState(ShareImportPhase.DEFERRED, writing = true)
        viewModelScope.launch { receiveImage(uri) }
        return true
    }

    // URI grants may be temporary. Copy immediately, but do not interrupt an existing editor.
    // The asset is pinned until the durable checkpoint becomes its owner.
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun receiveImage(uri: Uri) {
        var submitted: Deferred<ImportedImageAsset>? = null
        try {
            submitted = checkNotNull(store).importImage(uri)
            copying = submitted
            submitted.await().use { imported ->
                val request = ShareImportRequest(image = imported.asset)
                writeCheckpoint(request)
                state = ShareImportState(ShareImportPhase.DEFERRED, request)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            state = ShareImportState(ShareImportPhase.EMPTY)
            noticeMessageRes = R.string.share_image_invalid
        } finally {
            submitted?.let { result ->
                result.cancel()
                if (result.isCompleted && !result.isCancelled)
                    runCatching { result.getCompleted().close() }
            }
            copying = null
        }
    }

    private suspend fun writeCheckpoint(request: ShareImportRequest?) {
        val record = checkNotNull(checkpoint)
        val owner = store
        if (owner != null) owner.writeShareCheckpoint(record, request)
        else withContext(Dispatchers.IO) { record.write(request) }
    }

    override fun onCleared() { copying?.cancel(); super.onCleared() }

    fun present(candidateId: Long?) {
        val current = state
        if (current.phase != ShareImportPhase.DEFERRED || current.writing) return
        val request = checkNotNull(current.request).copy(destinationId =
            current.request.destinationId ?: candidateId)
        val phase = if (request.destinationId == null) ShareImportPhase.PICKER else ShareImportPhase.PREVIEW
        persist(current.copy(phase = phase, request = request), request, onFailure = { fail() })
    }

    fun pickBoard(boardId: Long) {
        val current = state
        if (current.phase != ShareImportPhase.PICKER || current.writing) return
        val request = checkNotNull(current.request).copy(destinationId = boardId)
        persist(current.copy(phase = ShareImportPhase.PREVIEW, request = request), request)
    }

    fun showPicker() {
        if (state.phase == ShareImportPhase.PREVIEW && !state.writing)
            state = state.copy(phase = ShareImportPhase.PICKER)
    }

    fun confirm(expected: ShareImportRequest? = state.request): Boolean {
        val ready = state.phase == ShareImportPhase.PREVIEW && !state.writing && state.request?.destinationId != null
        if (!ready || state.request != expected) return false
        state = state.copy(phase = ShareImportPhase.OPENING)
        return true
    }

    fun accept(position: WorldPoint, viewportSize: Pair<Float, Float>? = null) {
        val current = state
        if (current.phase != ShareImportPhase.OPENING || current.writing) return
        val request = checkNotNull(current.request)
        if (request.accepted) state = current.copy(phase = ShareImportPhase.ACCEPTED)
        else {
            val image = request.image
            val accepted = if (image == null) request.copy(position = position) else {
                val (width, height) = viewportSize ?: return
                request.copy(imageElement = ImageElement.placed(image.assetId, image.intrinsicWidth,
                    image.intrinsicHeight, position, width, height, request.elementId))
            }
            persist(current.copy(phase = ShareImportPhase.ACCEPTED, request = accepted), accepted,
                onFailure = { state = current.copy(phase = ShareImportPhase.PREVIEW) })
        }
    }

    fun missingDestination() {
        val current = state
        if (current.request?.accepted == true) fail()
        else if (current.request != null) {
            val request = current.request.copy(destinationId = null)
            persist(current.copy(phase = ShareImportPhase.PICKER, request = request), request,
                onFailure = { fail() })
            noticeMessageRes = R.string.share_target_missing
        }
    }

    fun fail() {
        if (state.request != null) state = state.copy(phase = ShareImportPhase.FAILED, writing = false)
    }

    fun retryOpening() {
        if (state.phase == ShareImportPhase.FAILED && watchedRequestId == null)
            state = state.copy(phase = if (state.request?.accepted == true)
                ShareImportPhase.OPENING else ShareImportPhase.DEFERRED)
    }

    fun cancel() {
        if (state.phase !in setOf(ShareImportPhase.PREVIEW, ShareImportPhase.PICKER,
                ShareImportPhase.DEFERRED) || state.writing) return
        persist(ShareImportState(ShareImportPhase.EMPTY), null)
    }

    fun completeFromReceipt() {
        if (state.request != null && !state.writing)
            persist(ShareImportState(ShareImportPhase.EMPTY), null, onFailure = { fail() })
    }

    fun observeSave(acknowledgement: BoardSaveAcknowledgement, saveState: StateFlow<BoardSaveState>) {
        val current = state
        val requestId = current.request?.requestId ?: return
        if (watchedRequestId == requestId) return
        watchedRequestId = requestId
        state = current.copy(phase = if (saveState.value is BoardSaveState.Failed)
            ShareImportPhase.FAILED else ShareImportPhase.SAVING)
        viewModelScope.launch {
            coroutineScope {
                val observer = launch {
                    saveState.collect { saved ->
                        if (state.request?.requestId == requestId) {
                            when (saved) {
                                is BoardSaveState.Failed -> state = state.copy(phase = ShareImportPhase.FAILED)
                                is BoardSaveState.Running -> state = state.copy(phase = ShareImportPhase.SAVING)
                                BoardSaveState.Idle -> Unit
                            }
                        }
                    }
                }
                try {
                    acknowledgement.await()
                    writeCheckpoint(null)
                    if (state.request?.requestId == requestId) {
                        state = ShareImportState(ShareImportPhase.EMPTY)
                        noticeMessageRes = if (current.request.image == null) R.string.share_text_imported
                            else R.string.share_image_imported
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The content may already be durable. Receipt reconciliation precedes any retry.
                    if (state.request?.requestId == requestId) fail()
                } finally {
                    observer.cancel()
                    watchedRequestId = null
                }
            }
        }
    }

    private fun persist(next: ShareImportState, request: ShareImportRequest?,
                        onFailure: (() -> Unit)? = null) {
        val before = state
        state = next.copy(writing = true)
        viewModelScope.launch {
            try {
                writeCheckpoint(request)
                state = next.copy(writing = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state = before.copy(writing = false)
                onFailure?.invoke()
                noticeMessageRes = R.string.share_prepare_failed
            }
        }
    }
}
