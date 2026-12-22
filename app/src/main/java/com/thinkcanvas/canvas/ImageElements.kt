package com.thinkcanvas.canvas

import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.thinkcanvas.image.ImageDecodePolicy
import com.thinkcanvas.image.ImageResourceKey
import com.thinkcanvas.image.ImageResources
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalResources
import com.thinkcanvas.R
import com.thinkcanvas.theme.CanvasPalette

private const val DIMMED_IMAGE_ALPHA = 0.25f
private const val DIMMED_BITMAP_ALPHA = 64
private const val CURRENT_MATCH_FILL_ALPHA = 0.14f
private const val OTHER_MATCH_FILL_ALPHA = 0.08f
private const val OTHER_MATCH_STROKE_ALPHA = 0.7f
private const val CURRENT_MATCH_STROKE_DP = 2f
private const val OTHER_MATCH_STROKE_DP = 1.5f

@Composable
fun ImageElements(snapshot: BoardSnapshot, viewport: Viewport, projection: SemanticProjection,
                  selected: Set<String>, canvasSize: IntSize, resources: ImageResources?, enabled: Boolean,
                  onSelect: (String) -> Boolean, onAdd: (String) -> Boolean, onRemove: (String) -> Boolean,
                  onMove: (String, Float, Float) -> Boolean, onResize: (String, Float) -> Boolean,
                  onDelete: (String) -> Boolean, onDescribe: (String) -> Boolean,
                  moving: Set<String> = emptySet(),
                  searchMatches: Set<String> = emptySet(),
                  currentMatchId: String? = null,
                  searching: Boolean = false) {
    val strings = LocalResources.current
    val density = LocalDensity.current
    val visible = snapshot.images.filter { image ->
        val (x, y) = viewport.worldToScreen(image.x, image.y)
        projection.visible(image.id) && x <= canvasSize.width && y <= canvasSize.height &&
            x + image.width * viewport.scale >= 0f && y + image.height * viewport.scale >= 0f
    }
    val keys = visible.associate { image ->
        val side = when (projection.tier) {
            SemanticTier.FAR -> 256
            SemanticTier.MID -> 1024
            SemanticTier.NEAR -> (maxOf(image.width, image.height) * viewport.scale).toInt()
        }
        image.id to ImageResourceKey(image.assetId, ImageDecodePolicy.bucket(side))
    }
    val revision = resources?.revision?.collectAsState()?.value ?: 0L
    LaunchedEffect(keys, resources) { keys.values.forEach { resources?.ensure(it) } }
    Canvas(Modifier.fillMaxSize()) {
        // Read the revision during draw; nodes never own a Bitmap in Compose state.
        @Suppress("UNUSED_VARIABLE") val frame = revision
        visible.forEach { image ->
            val (x, y) = viewport.worldToScreen(image.x, image.y)
            val width = image.width * viewport.scale
            val height = image.height * viewport.scale
            val bitmap = keys[image.id]?.let { resources?.bitmap(it) }
            val pickedUp = image.id in moving
            val matched = image.id in searchMatches
            val currentMatch = image.id == currentMatchId
            val dimmed = searching && !matched && image.id !in selected && !pickedUp
            if (bitmap == null) {
                val alpha = if (dimmed) DIMMED_IMAGE_ALPHA else 1f
                drawRect(CanvasPalette.ImagePlaceholder.copy(alpha = alpha), Offset(x, y), Size(width, height))
                drawLine(CanvasPalette.Muted.copy(alpha = alpha), Offset(x, y), Offset(x + width, y + height))
                drawLine(CanvasPalette.Muted.copy(alpha = alpha), Offset(x + width, y), Offset(x, y + height))
            } else {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    if (dimmed) alpha = DIMMED_BITMAP_ALPHA
                }
                drawContext.canvas.nativeCanvas.drawBitmap(bitmap, null, RectF(x, y, x + width, y + height), paint)
            }
            if (matched) {
                val fillAlpha = if (currentMatch) CURRENT_MATCH_FILL_ALPHA else OTHER_MATCH_FILL_ALPHA
                val strokeColor = if (currentMatch) CanvasPalette.Vermilion
                    else CanvasPalette.Vermilion.copy(alpha = OTHER_MATCH_STROKE_ALPHA)
                val strokeDp = if (currentMatch) CURRENT_MATCH_STROKE_DP else OTHER_MATCH_STROKE_DP
                drawRect(CanvasPalette.Vermilion.copy(alpha = fillAlpha), Offset(x, y), Size(width, height))
                drawRect(strokeColor, Offset(x, y), Size(width, height), style = Stroke(strokeDp.dp.toPx()))
            }
            if (pickedUp) drawRect(CanvasPalette.Vermilion.copy(alpha = .06f), Offset(x, y), Size(width, height))
            if (pickedUp || image.id in selected) drawRect(CanvasPalette.Vermilion, Offset(x, y), Size(width, height),
                style = Stroke((if (pickedUp) 2.dp else 1.5.dp).toPx()))
        }
    }
    visible.forEach { image ->
        val (x, y) = viewport.worldToScreen(image.x + image.width / 2f, image.y + image.height / 2f)
        Box(Modifier.offset { IntOffset(x.roundToInt() - 24.dp.roundToPx(), y.roundToInt() - 24.dp.roundToPx()) }
            .size(48.dp).semantics {
                contentDescription = image.altText.ifBlank { strings.getString(R.string.image_description_fallback) } +
                    if (keys[image.id]?.let { resources?.failed(it) } == true) strings.getString(R.string.image_load_failed_suffix) else ""
                stateDescription = if (image.id in selected) strings.getString(R.string.selection_state_selected) else strings.getString(R.string.unselected)
                if (!enabled) disabled()
                else {
                    onClick(label = selectionTapLabel(strings, image.id, selected)) { onSelect(image.id) }
                    customActions = listOf(
                        if (image.id in selected) CustomAccessibilityAction(strings.getString(R.string.canvas_remove_from_selection)) { onRemove(image.id) }
                        else CustomAccessibilityAction(strings.getString(R.string.canvas_add_to_selection)) { onAdd(image.id) },
                        CustomAccessibilityAction(strings.getString(R.string.element_move_left)) { onMove(image.id, -16f, 0f) },
                        CustomAccessibilityAction(strings.getString(R.string.element_move_right)) { onMove(image.id, 16f, 0f) },
                        CustomAccessibilityAction(strings.getString(R.string.element_move_up)) { onMove(image.id, 0f, -16f) },
                        CustomAccessibilityAction(strings.getString(R.string.element_move_down)) { onMove(image.id, 0f, 16f) },
                        CustomAccessibilityAction(strings.getString(R.string.element_enlarge)) { onResize(image.id, 1.2f) },
                        CustomAccessibilityAction(strings.getString(R.string.element_shrink)) { onResize(image.id, 1f / 1.2f) },
                        CustomAccessibilityAction(strings.getString(R.string.canvas_edit_alt_text)) { onDescribe(image.id) },
                        CustomAccessibilityAction(strings.getString(R.string.element_delete)) { onDelete(image.id) },
                    )
                }
            })
        if (image.id in selected) {
            val (handleX, handleY) = viewport.worldToScreen(image.x + image.width, image.y + image.height)
            Box(Modifier.offset { IntOffset(handleX.roundToInt() - 24.dp.roundToPx(), handleY.roundToInt() - 24.dp.roundToPx()) }
                .size(48.dp).semantics {
                    contentDescription = strings.getString(R.string.image_resize_handle)
                    if (!enabled) disabled() else onClick { onResize(image.id, 1.2f) }
                }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(12.dp).background(CanvasPalette.Vermilion, CircleShape))
            }
        }
    }
}
