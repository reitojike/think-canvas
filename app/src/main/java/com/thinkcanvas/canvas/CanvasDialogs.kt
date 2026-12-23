package com.thinkcanvas.canvas

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.thinkcanvas.R

@Composable
internal fun CanvasImagePickerDialog(
    saveBlocked: () -> Boolean,
    choose: (com.thinkcanvas.image.ImagePickerSource) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.canvas_image_add_title)) },
        text = { Text(stringResource(R.string.canvas_image_add_message)) },
        confirmButton = { Column {
            TextButton(onClick = { choose(com.thinkcanvas.image.ImagePickerSource.PHOTO) },
                enabled = !saveBlocked()) { Text(stringResource(R.string.canvas_image_add_photos)) }
            TextButton(onClick = { choose(com.thinkcanvas.image.ImagePickerSource.FILE) },
                enabled = !saveBlocked()) { Text(stringResource(R.string.canvas_image_add_files)) }
        } },
        dismissButton = { TextButton(onClick = onDismiss) {
            Text(stringResource(R.string.canvas_image_add_cancel)) } })
}

@Composable
internal fun CanvasDiscardDialog(
    exitBlocked: () -> Boolean,
    dismissDiscardConfirmation: () -> Unit,
    onDiscard: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { dismissDiscardConfirmation() },
        title = { Text(stringResource(R.string.discard_edit_title)) },
        confirmButton = {
            TextButton(enabled = !exitBlocked(), onClick = onDiscard) { Text(stringResource(R.string.discard_edit)) }
        },
        dismissButton = {
            TextButton(onClick = { dismissDiscardConfirmation() }) {
                Text(stringResource(R.string.continue_edit))
            }
        },
    )
}
