package com.thinkcanvas.board

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Image
import com.thinkcanvas.R
import com.thinkcanvas.theme.CanvasPalette

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareSheet(
    title: String,
    bitmap: Bitmap?,
    message: String?,
    busy: Boolean,
    onSave: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ink = CanvasPalette.Ink
    val previewDescription = stringResource(R.string.share_preview_description, title)
    ModalBottomSheet(onDismissRequest = { if (!busy) onDismiss() },
        containerColor = Color.White,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.share_title), color = ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(title.ifBlank { stringResource(R.string.board_name) }, color = CanvasPalette.Muted, fontSize = 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 12.dp))
            }
            Box(Modifier.fillMaxWidth().height(218.dp)
                .background(CanvasPalette.Paper, RoundedCornerShape(12.dp))
                .border(1.dp, CanvasPalette.CardBorder, RoundedCornerShape(12.dp))
                .semantics { contentDescription = previewDescription },
                contentAlignment = Alignment.Center) {
                when {
                    bitmap != null -> Image(bitmap.asImageBitmap(), contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().height(216.dp))
                    message != null -> Text(message, color = CanvasPalette.Muted, fontSize = 13.sp)
                    else -> CircularProgressIndicator(color = ink)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(Triple(stringResource(R.string.share_save), onSave,
                    stringResource(R.string.share_save_description)),
                    Triple(stringResource(R.string.share_copy), onCopy,
                        stringResource(R.string.share_copy_description)),
                    Triple(stringResource(R.string.share_other_apps), onShare,
                        stringResource(R.string.share_other_apps_description)))
                    .forEach { (label, action, description) ->
                        Button(onClick = action, enabled = bitmap != null && !busy,
                            modifier = Modifier.weight(1f).height(48.dp)
                                .semantics { contentDescription = description },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CanvasPalette.Toolbar, contentColor = ink)) {
                            Text(label, fontSize = 12.sp, maxLines = 1)
                        }
                    }
            }
        }
    }
}
