package com.thinkcanvas.canvas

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.annotation.StringRes
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.thinkcanvas.R

private enum class AttachmentAnchor(val u: Float, val v: Float, @StringRes val labelRes: Int) {
    LEFT(0f, .5f, R.string.arrow_anchor_left),
    RIGHT(1f, .5f, R.string.arrow_anchor_right),
    TOP(.5f, 0f, R.string.arrow_anchor_top),
    BOTTOM(.5f, 1f, R.string.arrow_anchor_bottom),
}

@Composable
fun ArrowAttachmentDialog(
    snapshot: BoardSnapshot,
    projection: SemanticProjection,
    arrow: ArrowElement,
    endKind: HandleKind,
    onDismiss: () -> Unit,
    onAttach: (ArrowEnd.Attached) -> Boolean,
) {
    val strings = LocalResources.current
    val targets = snapshot.texts.filter { projection.visible(it.id) }.mapIndexed { index, text ->
        text.id to strings.getString(R.string.arrow_target_text, (index + 1).toString(), text.text.lineSequence().first().take(24))
    } + snapshot.shapes.filter { projection.visible(it.id) }.mapIndexed { index, shape ->
        val kind = when (shape.kind) {
            ShapeKind.RECTANGLE -> strings.getString(R.string.shape_kind_rectangle)
            ShapeKind.ELLIPSE -> strings.getString(R.string.shape_kind_ellipse)
            ShapeKind.REGION -> strings.getString(R.string.shape_kind_region)
        }
        shape.id to "$kind ${index + 1}${shape.name.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""}"
    } + snapshot.images.filter { projection.visible(it.id) }.mapIndexed { index, image ->
        image.id to strings.getString(R.string.arrow_target_image, (index + 1).toString(),
            image.altText.ifBlank { strings.getString(R.string.image_description_fallback) }.take(24))
    }
    val current = (if (endKind == HandleKind.FROM) arrow.from else arrow.to) as? ArrowEnd.Attached
    var selectedTarget by remember(arrow.id, endKind, targets) {
        mutableStateOf(current?.targetId?.takeIf { id -> targets.any { it.first == id } }
            ?: targets.firstOrNull()?.first)
    }
    var selectedAnchor by remember(arrow.id, endKind) {
        mutableStateOf(if (current == null) AttachmentAnchor.RIGHT else
            AttachmentAnchor.entries.minByOrNull { anchor ->
                kotlin.math.abs(anchor.u - current.u) + kotlin.math.abs(anchor.v - current.v)
            } ?: AttachmentAnchor.RIGHT)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (endKind == HandleKind.FROM) R.string.arrow_attach_start_title else R.string.arrow_attach_end_title)) },
        text = {
            Column {
                Text(stringResource(R.string.arrow_attach_target))
                if (targets.isEmpty()) Text(stringResource(R.string.arrow_attach_no_targets))
                Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                    targets.forEach { (id, label) ->
                        Row(Modifier.fillMaxWidth().clickable { selectedTarget = id }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = selectedTarget == id, onClick = null)
                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Text(stringResource(R.string.arrow_attach_anchor), modifier = Modifier.padding(top = 12.dp))
                AttachmentAnchor.entries.forEach { anchor ->
                    Row(Modifier.fillMaxWidth().clickable { selectedAnchor = anchor }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = selectedAnchor == anchor, onClick = null)
                        Text(stringResource(anchor.labelRes))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val id = selectedTarget ?: return@TextButton
                if (onAttach(ArrowEnd.Attached(id, selectedAnchor.u, selectedAnchor.v))) onDismiss()
            }, enabled = selectedTarget != null) { Text(stringResource(R.string.arrow_attach_confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) } },
    )
}
