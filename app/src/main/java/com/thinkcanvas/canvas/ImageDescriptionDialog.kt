package com.thinkcanvas.canvas

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.UUID
import androidx.compose.ui.res.stringResource
import com.thinkcanvas.R

internal data class ImageDescriptionDraft(val id: String, val text: String,
    val original: String = text, val sessionId: String = UUID.randomUUID().toString()) {
    val changed: Boolean get() = text != original
}

@Composable
internal fun ImageDescriptionDialog(draft: ImageDescriptionDraft, editable: Boolean,
                                    cancellable: Boolean, completable: Boolean, failed: Boolean,
                                    onChange: (String) -> Unit, onComplete: () -> Unit,
                                    onCancel: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.canvas_edit_alt_text)) },
        text = {
            Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.image_description_help))
                TextField(draft.text, onValueChange = onChange, enabled = editable,
                    label = { Text(stringResource(R.string.image_description_label)) })
                if (failed) Text(stringResource(R.string.image_description_save_failed))
            }
        }, confirmButton = {
            TextButton(onClick = onComplete, enabled = completable) { Text(stringResource(if (failed) R.string.retry else R.string.done)) }
        }, dismissButton = {
            TextButton(onClick = onCancel, enabled = cancellable) { Text(stringResource(R.string.dialog_cancel)) }
        })
}
