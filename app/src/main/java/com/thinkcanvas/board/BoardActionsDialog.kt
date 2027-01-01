package com.thinkcanvas.board

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.thinkcanvas.R

@Composable
internal fun BoardActionsDialog(name: String, onRename: (String) -> Unit, onShare: () -> Unit,
                                onDismiss: () -> Unit) {
    var renaming by remember { mutableStateOf(false) }
    var value by remember { mutableStateOf(name) }
    if (renaming) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.board_action_rename)) },
            text = {
                TextField(value, onValueChange = { value = it },
                    placeholder = { Text(stringResource(R.string.board_rename_placeholder)) }, singleLine = true)
            },
            confirmButton = { TextButton(onClick = { onRename(value) }) {
                Text(stringResource(R.string.board_rename_save))
            } },
            dismissButton = { TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.board_action_cancel))
            } },
        )
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(name.ifBlank { stringResource(R.string.board_name) }) },
            text = {
                Column {
                    TextButton(onClick = { renaming = true }) { Text(stringResource(R.string.board_action_rename)) }
                    TextButton(onClick = onShare) { Text(stringResource(R.string.board_action_share)) }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.board_action_cancel)) } },
        )
    }
}
