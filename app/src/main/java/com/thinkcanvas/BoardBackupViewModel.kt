package com.thinkcanvas

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.thinkcanvas.backup.BackupLimitExceededException
import com.thinkcanvas.data.CanvasStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal sealed interface BoardBackupRequest {
    data class Export(val boardIds: Set<Long>?) : BoardBackupRequest
    data object Import : BoardBackupRequest
}

internal sealed interface BoardBackupState {
    data object Idle : BoardBackupState
    data class Picking(val request: BoardBackupRequest) : BoardBackupState
    data class Running(val request: BoardBackupRequest) : BoardBackupState
    data class Completed(val importedCount: Int?) : BoardBackupState
    data class Failed(val messageRes: Int) : BoardBackupState
}

/** Owns the user's explicit picker request across rotation and the asynchronous transfer. */
class BoardBackupViewModel(application: Application, private val saved: SavedStateHandle) :
    AndroidViewModel(application) {
    internal var state: BoardBackupState by mutableStateOf(restorePicker())
        private set

    private fun restorePicker(): BoardBackupState = when (saved.get<String>("backupPicker")) {
        "export-all" -> BoardBackupState.Picking(BoardBackupRequest.Export(null))
        "export-selected" -> saved.get<LongArray>("boardIds")?.toSet()?.takeIf { it.isNotEmpty() }
            ?.let { BoardBackupState.Picking(BoardBackupRequest.Export(it)) }
            ?: BoardBackupState.Failed(R.string.board_backup_picker_failed)
        "import" -> BoardBackupState.Picking(BoardBackupRequest.Import)
        else -> BoardBackupState.Idle
    }

    internal fun begin(request: BoardBackupRequest): Boolean {
        if (state != BoardBackupState.Idle) return false
        when (request) {
            is BoardBackupRequest.Export -> {
                require(request.boardIds == null || request.boardIds.isNotEmpty())
                saved["boardIds"] = request.boardIds?.toLongArray()
                saved["backupPicker"] = if (request.boardIds == null) "export-all" else "export-selected"
            }
            BoardBackupRequest.Import -> saved["backupPicker"] = "import"
        }
        state = BoardBackupState.Picking(request)
        return true
    }

    private fun clearPicker() {
        saved.remove<String>("backupPicker")
        saved.remove<LongArray>("boardIds")
    }

    internal fun failPicker() {
        if (state !is BoardBackupState.Picking) return
        clearPicker()
        state = BoardBackupState.Failed(R.string.board_backup_picker_failed)
    }

    internal fun receive(uri: Uri?, exporting: Boolean) {
        val picking = state as? BoardBackupState.Picking ?: return
        val request = picking.request
        if ((request is BoardBackupRequest.Export) != exporting) return
        clearPicker()
        if (uri == null) state = BoardBackupState.Idle
        else transfer(request, uri)
    }

    private fun transfer(request: BoardBackupRequest, uri: Uri) {
        state = BoardBackupState.Running(request)
        viewModelScope.launch {
            val application = getApplication<Application>()
            try {
                val store = CanvasStore.get(application)
                val count = when (request) {
                    is BoardBackupRequest.Export -> {
                        store.exportBackup(request.boardIds) { application.contentResolver.openOutputStream(uri, "wt") }
                        null
                    }
                    BoardBackupRequest.Import -> store.importBackup { application.contentResolver.openInputStream(uri) }
                }
                state = BoardBackupState.Completed(count)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: BackupLimitExceededException) {
                state = BoardBackupState.Failed(
                    if (request is BoardBackupRequest.Export) R.string.board_backup_export_limit
                    else R.string.board_backup_import_limit)
            } catch (_: OutOfMemoryError) {
                state = BoardBackupState.Failed(R.string.board_backup_memory_failed)
            } catch (_: Exception) {
                state = BoardBackupState.Failed(
                    if (request is BoardBackupRequest.Export) R.string.board_backup_export_failed
                    else R.string.board_backup_import_failed)
            }
        }
    }

    internal fun consume(expected: BoardBackupState) {
        if (state == expected) {
            clearPicker()
            state = BoardBackupState.Idle
        }
    }

    internal fun failReload(completed: BoardBackupState.Completed) {
        if (state == completed) state = BoardBackupState.Failed(R.string.board_backup_reload_failed)
    }
}
