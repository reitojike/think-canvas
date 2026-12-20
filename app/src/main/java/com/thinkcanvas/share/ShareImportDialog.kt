package com.thinkcanvas.share

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.thinkcanvas.data.BoardRow
import androidx.compose.ui.res.stringResource
import com.thinkcanvas.R

@Composable
fun ShareImportDialog(state: ShareImportState, boards: List<BoardRow>, destinationName: String?,
                      destinationReady: Boolean, onPick: (Long) -> Unit, onChange: () -> Unit,
                      onCreate: () -> Unit, onConfirm: () -> Unit, onCancel: () -> Unit,
                      onRetry: () -> Unit) {
    if (!state.blocksCanvas || state.phase == ShareImportPhase.EMPTY) return
    val picking = state.phase == ShareImportPhase.PICKER
    val preview = state.phase == ShareImportPhase.PREVIEW
    val enabled = !state.writing
    val cancelable = (picking || preview) && enabled
    AlertDialog(
        onDismissRequest = { if (cancelable) onCancel() },
        title = { Text(stringResource(if (picking) R.string.share_import_pick_title else R.string.share_import_title)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (picking || preview) {
                    Text(checkNotNull(state.request).text, Modifier.padding(bottom = 16.dp))
                    if (picking) {
                        if (boards.isEmpty()) Text(stringResource(R.string.share_import_no_boards))
                        boards.forEach { board ->
                            val selected = board.id == state.request.destinationId
                            Row(Modifier.fillMaxWidth().semantics { this.selected = selected }
                                .clickable(enabled = enabled, role = Role.RadioButton) { onPick(board.id) }
                                .padding(vertical = 8.dp)) {
                                RadioButton(selected, onClick = null)
                                Text(board.name.ifBlank { stringResource(R.string.board_name) }, Modifier.padding(top = 12.dp))
                            }
                        }
                        TextButton(enabled = enabled, onClick = onCreate) { Text(stringResource(R.string.board_list_new_board)) }
                    } else {
                        Text(stringResource(R.string.share_import_destination,
                            destinationName?.ifBlank { stringResource(R.string.board_name) }
                                ?: stringResource(R.string.share_import_destination_loading)))
                        TextButton(enabled = enabled, onClick = onChange) { Text(stringResource(R.string.share_import_change_destination)) }
                    }
                } else Text(when (state.phase) {
                    ShareImportPhase.FAILED -> stringResource(R.string.share_import_failed)
                    ShareImportPhase.SAVING -> stringResource(R.string.share_import_saving)
                    else -> stringResource(R.string.share_import_preparing)
                })
            }
        },
        confirmButton = {
            when {
                preview -> TextButton(enabled = enabled && destinationReady && destinationName != null,
                    onClick = onConfirm) { Text(stringResource(R.string.share_import_confirm)) }
                state.phase == ShareImportPhase.FAILED -> TextButton(enabled = enabled,
                    onClick = onRetry) { Text(stringResource(if (state.request?.accepted == true) R.string.share_import_retry_save else R.string.retry)) }
            }
        },
        dismissButton = if (picking || preview) ({
            TextButton(enabled = enabled, onClick = onCancel) { Text(stringResource(R.string.dialog_cancel)) }
        }) else null,
    )
}
