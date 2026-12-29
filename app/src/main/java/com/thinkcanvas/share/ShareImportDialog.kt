package com.thinkcanvas.share

import android.graphics.Bitmap

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.thinkcanvas.data.BoardRow
import com.thinkcanvas.image.ImageResourceKey
import com.thinkcanvas.image.ImageResources
import androidx.compose.ui.res.stringResource
import com.thinkcanvas.R

@Composable
fun ShareImportDialog(state: ShareImportState, boards: List<BoardRow>, destinationName: String?,
                      destinationReady: Boolean, onPick: (Long) -> Unit, onChange: () -> Unit,
                      onCreate: () -> Unit, onConfirm: () -> Unit, onCancel: () -> Unit,
                      onRetry: () -> Unit, imageResources: ImageResources) {
    if (!state.blocksCanvas || state.phase == ShareImportPhase.EMPTY) return
    val picking = state.phase == ShareImportPhase.PICKER
    val preview = state.phase == ShareImportPhase.PREVIEW
    val enabled = !state.writing
    val cancelable = (picking || preview) && enabled
    val image = state.request?.image
    val thumbnailKey = image?.let { ImageResourceKey(it.assetId, 256) }
    val revision = if (thumbnailKey != null) imageResources.revision.collectAsState().value else 0L
    val thumbnail = remember(thumbnailKey, revision) { thumbnailKey?.let(imageResources::bitmap) }
    LaunchedEffect(thumbnailKey, revision, picking, preview) {
        if (thumbnailKey != null && (preview || picking)) imageResources.ensure(thumbnailKey)
    }
    val title = when {
        picking -> R.string.share_import_pick_title
        image != null -> R.string.share_image_import_title
        else -> R.string.share_import_title
    }
    AlertDialog(
        onDismissRequest = { if (cancelable) onCancel() },
        title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (picking || preview) {
                    SharePreviewBody(checkNotNull(state.request), thumbnail,
                        thumbnailKey?.let(imageResources::failed) == true)
                    if (picking) {
                        ShareBoardPicker(boards, state.request.destinationId, enabled, onPick, onCreate)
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
                preview -> {
                    val contentReady = thumbnailKey == null || thumbnail != null
                    val targetReady = destinationReady && destinationName != null
                    TextButton(enabled = enabled && targetReady && contentReady, onClick = {
                        // A captured callback must not confirm an image whose preview was evicted.
                        if (thumbnailKey == null || imageResources.bitmap(thumbnailKey) != null) onConfirm()
                    }) { Text(stringResource(R.string.share_import_confirm)) }
                }
                state.phase == ShareImportPhase.FAILED -> TextButton(enabled = enabled,
                    onClick = onRetry) { Text(stringResource(if (state.request?.accepted == true) R.string.share_import_retry_save else R.string.retry)) }
            }
        },
        dismissButton = if (picking || preview) ({
            TextButton(enabled = enabled, onClick = onCancel) { Text(stringResource(R.string.dialog_cancel)) }
        }) else null,
    )
}


@Composable
private fun SharePreviewBody(request: ShareImportRequest, thumbnail: Bitmap?, failed: Boolean) {
    if (request.image == null) Text(request.text, Modifier.padding(bottom = 16.dp))
    else if (thumbnail != null) {
        Image(bitmap = thumbnail.asImageBitmap(),
            contentDescription = stringResource(R.string.share_image_preview_description),
            modifier = Modifier.fillMaxWidth().height(160.dp).padding(bottom = 12.dp),
            contentScale = ContentScale.Fit)
    } else {
        val message = if (failed) R.string.share_image_preview_failed else R.string.share_image_preview_loading
        Text(stringResource(message), Modifier.padding(bottom = 16.dp))
    }
}

@Composable
private fun ShareBoardPicker(boards: List<BoardRow>, destinationId: Long?, enabled: Boolean,
                             onPick: (Long) -> Unit, onCreate: () -> Unit) {
    if (boards.isEmpty()) Text(stringResource(R.string.share_import_no_boards))
    boards.forEach { board ->
        val selected = board.id == destinationId
        Row(Modifier.fillMaxWidth().semantics { this.selected = selected }
            .clickable(enabled = enabled, role = Role.RadioButton) { onPick(board.id) }
            .padding(vertical = 8.dp)) {
            RadioButton(selected, onClick = null)
            Text(board.name.ifBlank { stringResource(R.string.board_name) }, Modifier.padding(top = 12.dp))
        }
    }
    TextButton(enabled = enabled, onClick = onCreate) { Text(stringResource(R.string.board_list_new_board)) }
}
