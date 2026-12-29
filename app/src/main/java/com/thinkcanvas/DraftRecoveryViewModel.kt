package com.thinkcanvas

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.thinkcanvas.canvas.DraftRecoveryRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Recovery is a task-scoped offer, never a saved-board mutation or a save retry. */
internal class DraftRecoveryViewModel(private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO) : ViewModel() {
    private var pending by mutableStateOf<Map<Long, DraftRecoveryRecord>>(emptyMap())
    private var flushGeneration by mutableIntStateOf(0)
    private var initialization: Job? = null
    private var checkpoint: DraftRecoveryCheckpoint? = null
    private var initialReference: DraftRecoveryReference? = null
    private var ready = false
    private lateinit var boardSessions: BoardSessionViewModel
    var noticeMessageRes by mutableStateOf<Int?>(null)
        private set

    fun initialize(directory: File, saved: DraftRecoveryReference?, sessions: BoardSessionViewModel) {
        if (checkpoint != null) return
        boardSessions = sessions
        initialReference = saved
        val owner = DraftRecoveryCheckpoint(directory, saved?.token ?: UUID.randomUUID().toString())
        checkpoint = owner
        initialization = viewModelScope.launch {
            pending = load(owner, saved)
            ready = true
            viewModelScope.launch { observe(owner) }
        }
    }

    private suspend fun load(owner: DraftRecoveryCheckpoint, saved: DraftRecoveryReference?) =
        try {
            withContext(ioDispatcher) {
                owner.discardOtherTasks()
                if (saved == null || saved.sessions.isEmpty()) {
                    owner.delete()
                    emptyMap()
                } else owner.read().filter { (boardId, record) ->
                    saved.sessions[boardId] == record.draft.sessionId
                }
            }.also {
                if (saved != null && it.keys != saved.sessions.keys) noticeMessageRes = R.string.draft_restore_failed
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            noticeMessageRes = R.string.draft_restore_failed
            emptyMap()
        }

    private data class Update(val records: Map<Long, DraftRecoveryRecord>, val flush: Int)

    private val records get() = pending + boardSessions.recoveryDrafts()

    private suspend fun observe(owner: DraftRecoveryCheckpoint) {
        var last = Update(emptyMap(), 0)
        snapshotFlow { Update(records, flushGeneration) }.collectLatest { next ->
            val removed = last.records.any { (id, record) ->
                next.records[id]?.draft?.sessionId != record.draft.sessionId
            }
            if (!removed && next.flush == last.flush) delay(DEBOUNCE_MS)
            try {
                withContext(ioDispatcher) { owner.write(next.records) }
                last = next
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                noticeMessageRes = R.string.draft_checkpoint_failed
            }
        }
    }

    suspend fun awaitInitialized() { initialization?.join() }

    fun flush() { flushGeneration++ }

    fun reference(): DraftRecoveryReference? {
        val owner = checkpoint ?: return null
        return if (!ready) initialReference ?: DraftRecoveryReference(owner.token, emptyMap())
        else DraftRecoveryReference(owner.token, records.mapValues { it.value.draft.sessionId })
    }

    fun pendingFor(boardId: Long): DraftRecoveryRecord? = pending[boardId]

    fun validateBoard(boardId: Long) {
        val offer = pending[boardId] ?: return
        if (!boardSessions.canRestoreDraft(offer)) {
            resolve(offer, restore = false)
            noticeMessageRes = R.string.draft_restore_failed
        }
    }

    fun resolve(offer: DraftRecoveryRecord, restore: Boolean) {
        if (pending[offer.boardId] != offer) return
        if (restore && !boardSessions.restoreDraft(offer)) noticeMessageRes = R.string.draft_restore_failed
        pending -= offer.boardId
        flush()
    }

    fun consumeNotice() { noticeMessageRes = null }

    fun finishTask() {
        val owner = checkpoint ?: return
        viewModelScope.coroutineContext[Job]?.invokeOnCompletion { owner.delete() }
        viewModelScope.cancel()
    }

    private companion object { const val DEBOUNCE_MS = 400L }
}
