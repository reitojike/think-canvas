package com.thinkcanvas

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

@Composable
internal fun DraftRecoveryDialog(onRestore: () -> Unit, onDiscard: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.draft_restore_title)) },
        text = { Text(stringResource(R.string.draft_restore_message)) },
        confirmButton = {
            TextButton(onClick = onRestore) { Text(stringResource(R.string.draft_restore_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDiscard) { Text(stringResource(R.string.draft_restore_discard)) }
        },
    )
}
