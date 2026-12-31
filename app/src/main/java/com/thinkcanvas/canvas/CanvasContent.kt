package com.thinkcanvas.canvas

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.thinkcanvas.R
import com.thinkcanvas.theme.CanvasPalette

private val ink = CanvasPalette.Ink
private val vermilion = CanvasPalette.Vermilion
private val muted = CanvasPalette.Muted
private val textEditorWidth = 166.dp
private val textEditorMaxHeight = 150.dp

@Composable
internal fun CanvasInteraction.CanvasContent(
    imageResources: com.thinkcanvas.image.ImageResources?,
    measuredTextExtents: Map<String, TextExtent>,
    projection: SemanticProjection,
    matchIds: Set<String>,
    currentMatch: CanvasMatch?,
    keptIds: Set<String>,
    bodyDp: Float,
    titleDp: Float,
    titleLineHeightWorld: Float,
    focusRequester: FocusRequester,
) {
    val selectedLabel = stringResource(R.string.selection_state_selected)
    val unselectedLabel = stringResource(R.string.unselected)
    val editLabel = stringResource(R.string.edit)
    val moveUpLabel = stringResource(R.string.move_up)
    val moveDownLabel = stringResource(R.string.move_down)
    val moveLeftLabel = stringResource(R.string.move_left)
    val moveRightLabel = stringResource(R.string.move_right)
    val moveElementLabel = stringResource(R.string.move_element)
    val newTextLabel = stringResource(R.string.new_text)
    val editTextLabel = stringResource(R.string.edit_text)

    val sourceSnapshot = board.snapshot()
    val movingPreview = movePreview
    val pendingGap = gapPreview
    val displaySnapshot = when {
        handlePreview != null -> handlePreview!!
        movingPreview != null -> movingPreview.let { (ids, delta) ->
            sourceSnapshot.translatedSelection(ids, delta.x, delta.y)
        }
        pendingGap != null -> pendingGap.let { (start, end) ->
            val dx = end.x - start.x
            val dy = end.y - start.y
            val horizontal = kotlin.math.abs(dx) >= kotlin.math.abs(dy)
            sourceSnapshot.withGap(start, horizontal, if (horizontal) dx else dy)
        }
        else -> sourceSnapshot
    }
    val ghostIds = if (pendingGap == null) emptySet() else {
        (displaySnapshot.texts.filterIndexed { index, it -> it != sourceSnapshot.texts[index] }.map { it.id } +
            displaySnapshot.shapes.filterIndexed { index, it -> it != sourceSnapshot.shapes[index] }.map { it.id } +
            displaySnapshot.images.filterIndexed { index, it -> it != sourceSnapshot.images[index] }.map { it.id }).toSet()
    }
    val movingIds = movingPreview?.first ?: emptySet()
    val displayTextBounds = displaySnapshot.texts.mapNotNull { text ->
        val extent = measuredTextExtents[text.id] ?: return@mapNotNull null
        text.id to WorldBounds(text.x, text.y, text.x + extent.width, text.y + extent.height)
    }.toMap()
    val displayGeometry = displaySnapshot.resolveRenderedGeometry(displayTextBounds,
        viewport.scale, density.density)
    val displayProjection = displaySnapshot.semanticProjection(viewport.scale, bodyDp,
        keptIds + movingIds, density.density, titleDp, titleLineHeightWorld,
        displayGeometry.boundsById)
    val displayBoundaryShapes = displaySnapshot.shapes.filter { displayProjection.titleBoundary(it.id) }
    ImageElements(displaySnapshot, viewport, displayProjection, selectedIds, canvasSize,
        imageResources, enabled = indicatorsAllowed() && !searchOpen, moving = movingIds,
        searchMatches = matchIds, currentMatchId = currentMatch?.id,
        searching = searchOpen && searchQuery.isNotBlank(),
        onSelect = { id -> admitImageAction(id) && activateNonText(id) },
        onAdd = { id -> if (!admitImageAction(id) || id in selectedIds) false else {
            selection = CanvasSelection(selectedIds + id); true
        } },
        onRemove = { id -> if (admitImageAction(id)) removeSelection(id) else false },
        onMove = { id, dx, dy -> if (!admitImageAction(id)) false else
            board.moveSelection(if (id in selectedIds) selectedIds else setOf(id), dx, dy)
                .also { if (it) saveSnapshot() } },
        onResize = { id, factor -> if (!admitImageAction(id)) false else {
            val image = board.images.first { it.id == id }
            board.resizeImage(id, image.width * factor, image.height * factor).also { if (it) saveSnapshot() }
        } },
        onDelete = { id -> if (!admitImageAction(id)) false else board.delete(setOf(id)).also {
            if (it) { selection = CanvasSelection(); saveSnapshot() }
        } },
        onDescribe = { id -> if (admitImageAction(id)) openImageDescription(id) else false })
    InkLayer(displaySnapshot.ink.filter { displayProjection.visible(it.id) }, InkKind.MARKER,
        viewport, selectedIds, movingIds, inkPreview, dimmed = searchOpen && searchQuery.isNotBlank(),
        onSelect = { id -> activateNonText(id) },
        onSplit = if (selectedIds.size <= 1) ::splitInkGroup else null,
        onMove = ::moveElement,
        onDelete = ::deleteElement)
    SpatialElements(displaySnapshot, viewport, selectedIds, movingIds, spatialPreview, lassoPoints,
        gapPreview, ghostIds, displayProjection, matchIds, currentMatch?.id,
        searchOpen && searchQuery.isNotBlank(), canvasSize.width,
        onHandle = { id, kind -> applyHandleAction(id, kind, displayGeometry) },
        onConnect = { id, kind ->
            if (saveBlocked() || board.arrows.none { it.id == id }) false else {
                attachmentEditor = id to kind
                true
            }
        },
        onSelect = { id -> activateNonText(id) },
        onAdd = { id ->
            if (saveBlocked() || id in selectedIds) false else {
                selection = selection.add(id)
                guidance = resources.getString(R.string.canvas_selected_count, selectedIds.size.toString())
                true
            }
        },
        onRemove = { id -> removeSelection(id) },
        onRename = { id ->
            val shape = board.shapes.firstOrNull { it.id == id && it.kind == ShapeKind.REGION }
            if (shape == null || saveBlocked()) false else {
                openRegionName(id, shape.name)
                true
            }
        },
        onColor = { id ->
            val shape = board.shapes.firstOrNull { it.id == id && it.kind != ShapeKind.REGION }
            if (shape == null || saveBlocked()) false else
                board.updateShape(id, color = if (shape.color == TextColor.INK)
                    TextColor.VERMILION else TextColor.INK).also { if (it) saveSnapshot() }
        },
        onMove = ::moveElement,
        onDelete = ::deleteElement,
        onReverse = { id ->
            if (saveBlocked()) false else board.updateArrow(id, reverse = true).also {
                if (it) saveSnapshot()
            }
        },
        renderedBounds = displayGeometry.boundsById)

    attachmentEditor?.takeIf { displayProjection.visible(it.first) }?.let { (arrowId, endKind) ->
        board.arrows.firstOrNull { it.id == arrowId }?.let { arrow ->
            ArrowAttachmentDialog(board.snapshot(), projection, arrow, endKind,
                onDismiss = { attachmentEditor = null },
                onAttach = { end ->
                    if (saveBlocked() || !projection.visible(end.targetId)) false else {
                        val current = if (endKind == HandleKind.FROM) arrow.from else arrow.to
                        if (current == end) return@ArrowAttachmentDialog true
                        val changed = if (endKind == HandleKind.FROM)
                            board.updateArrow(arrowId, from = end)
                        else board.updateArrow(arrowId, to = end)
                        if (changed) saveSnapshot()
                        changed
                    }
                },
            )
        }
    }

    displaySnapshot.texts.forEach { element ->
        if (displayProjection.visible(element.id) && draft?.id != element.id &&
            pendingNewElementId != element.id) {
            val title = element.kind == TextKind.TITLE
            val tier = displayProjection.tier
            val availableWorld = if (title && tier != SemanticTier.NEAR)
                displaySnapshot.titleAvailableWidth(element, titleLineHeightWorld,
                    displayBoundaryShapes) else null
            val availableDp = availableWorld?.takeUnless { element.id in selectedIds || element.id in matchIds }
                ?.let { with(density) { it.toDp() } }
            val (screenX, screenY) = viewport.worldToScreen(element.x, element.y)
            val selected = element.id in selectedIds
            val moving = element.id in movingIds
            val framed = selected || moving
            val elementActionsEnabled = !saveBlocked()
            val baseSize = if (title) 15.sp else 14.sp
            val minimumDp = when (tier) {
                SemanticTier.NEAR -> if (title) 11f else 10f
                SemanticTier.MID -> if (title) 11f else 9.5f
                SemanticTier.FAR -> if (title) 9f else 10f
            }
            val visibleSize = with(density) {
                maxOf(baseSize.toDp().value, minimumDp / viewport.scale).dp.toSp()
            }
            val faded = searchOpen && searchQuery.isNotBlank() &&
                element.id !in matchIds && !framed
            val tierAlpha = if (!title && tier == SemanticTier.MID)
                1f - .55f * displayProjection.midProgress
            else if (title && tier == SemanticTier.FAR) .55f else 1f
            val elementColor = (if (element.color == TextColor.INK) ink else vermilion)
                .copy(alpha = if (faded) .25f else tierAlpha)
            Text(
                text = element.text,
                color = if (element.id in ghostIds) vermilion.copy(alpha = .65f)
                    else elementColor,
                fontSize = visibleSize,
                lineHeight = visibleSize * 1.5f,
                maxLines = if (tier == SemanticTier.NEAR) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis,
                fontWeight = if (title) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.offsetPx(screenX, screenY)
                    .graphicsLayer {
                        scaleX = viewport.scale
                        scaleY = viewport.scale
                        transformOrigin = TransformOrigin(0f, 0f)
                        shadowElevation = if (moving) 8.dp.toPx() else 0f
                    }
                    .widthIn(max = if (tier == SemanticTier.NEAR) 166.dp else availableDp ?: 166.dp)
                    .then(if (element.id in matchIds) Modifier
                        .background(vermilion.copy(alpha = if (element.id == currentMatch?.id) .32f else .14f))
                        .drawBehind {
                            if (element.id == currentMatch?.id) drawRect(vermilion,
                                style = Stroke(2.dp.toPx()))
                        } else Modifier)
                    .then(if (framed) Modifier.selectionFrame(moving) else Modifier)
                    .onSizeChanged { elementSizes[element.id] = it }
                    .semantics {
                        contentDescription = element.text
                        stateDescription = if (selected) selectedLabel else unselectedLabel
                        if (elementActionsEnabled) {
                            if (elementPrimaryActionAllowed()) {
                                val primaryLabel = when (textPrimaryAction(element.id, selectedIds)) {
                                    TextPrimaryAction.EDIT -> editLabel
                                    TextPrimaryAction.ADD_TO_SELECTION -> resources.getString(R.string.canvas_add_to_selection)
                                    TextPrimaryAction.REMOVE_FROM_SELECTION -> resources.getString(R.string.canvas_remove_from_selection)
                                }
                                onClick(label = primaryLabel) { activateText(element.id) }
                            }
                            customActions = listOf(
                                if (element.id in selectedIds)
                                    CustomAccessibilityAction(resources.getString(R.string.canvas_remove_from_selection)) { removeSelection(element.id) }
                                else CustomAccessibilityAction(resources.getString(R.string.canvas_add_to_selection)) {
                                    if (saveBlocked()) false else {
                                        selection = selection.add(element.id)
                                        guidance = resources.getString(R.string.canvas_selected_count, selectedIds.size.toString())
                                        true
                                    }
                                },
                                CustomAccessibilityAction(moveUpLabel) { nudge(element.id, 0f, -NUDGE_STEP) },
                                CustomAccessibilityAction(moveDownLabel) { nudge(element.id, 0f, NUDGE_STEP) },
                                CustomAccessibilityAction(moveLeftLabel) { nudge(element.id, -NUDGE_STEP, 0f) },
                                CustomAccessibilityAction(moveRightLabel) { nudge(element.id, NUDGE_STEP, 0f) },
                            )
                        } else {
                            disabled()
                        }
                    },
            )
            if (selected && draft == null) {
                val size = elementSizes[element.id] ?: IntSize(160, 48)
                val gripX = screenX + size.width * viewport.scale / 2f - with(density) { 24.dp.toPx() }
                val gripY = screenY + size.height * viewport.scale + with(density) { 2.dp.toPx() }
                Box(
                    modifier = Modifier.offsetPx(gripX, gripY).size(48.dp)
                        .semantics {
                            contentDescription = moveElementLabel
                            if (!elementActionsEnabled) disabled()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(30.dp).background(vermilion, CircleShape), contentAlignment = Alignment.Center) {
                        Text("✥", color = Color.White, fontSize = 17.sp)
                    }
                }
            }
        }
    }

    draft?.let { current ->
        DisposableEffect(editorSession) {
            onDispose { textEditorBounds = null; editorToolbarBounds = null }
        }
        val (worldScreenX, worldScreenY) = viewport.worldToScreen(current.x, current.y)
        // IME avoidance owns only field presentation, never the world camera or draft position.
        // safeDrawingPadding already excludes the IME; reserve the actual toolbar and scaled field.
        val maxX = (canvasSize.width - with(density) {
            textEditorWidth.toPx() * viewport.scale
        }).coerceAtLeast(0f)
        val maxY = (canvasSize.height - with(density) {
            editorToolbarHeight.toPx() + textEditorMaxHeight.toPx() * viewport.scale
        }).coerceAtLeast(0f)
        val screenX = if (imeBottom > 0) worldScreenX.coerceIn(0f, maxX) else worldScreenX
        val screenY = if (imeBottom > 0) worldScreenY.coerceIn(0f, maxY) else worldScreenY
        BasicTextField(
            value = current.text,
            onValueChange = {
                traceDismissal("valueChange.enter", current.sessionId)
                if (!latestExternalBlock.value()) writeTracedDraft("valueChange", current.copy(text = it))
                else traceDismissal("valueChange.externalRejected", current.sessionId)
            },
            readOnly = saveBlocked(),
            textStyle = TextStyle(
                color = if (current.color == TextColor.INK) ink else vermilion,
                fontSize = if (current.kind == TextKind.TITLE) 15.sp else 14.sp,
                lineHeight = if (current.kind == TextKind.TITLE) 22.sp else 21.sp,
                fontWeight = if (current.kind == TextKind.TITLE) FontWeight.Bold else FontWeight.Normal,
            ),
            cursorBrush = SolidColor(vermilion),
            modifier = Modifier.offsetPx(screenX, screenY)
                .graphicsLayer {
                    scaleX = viewport.scale
                    scaleY = viewport.scale
                    transformOrigin = TransformOrigin(0f, 0f)
                }
                .width(textEditorWidth)
                .heightIn(max = textEditorMaxHeight)
                .background(vermilion.copy(alpha = 0.07f), RoundedCornerShape(3.dp))
                .drawBehind { drawLine(vermilion, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
                .onGloballyPositioned { textEditorBounds = it.boundsInParent() }
                .padding(horizontal = 4.dp, vertical = 3.dp)
                .focusRequester(focusRequester)
                .semantics { contentDescription = if (current.id == null) newTextLabel else editTextLabel },
            decorationBox = { inner ->
                Box {
                    if (current.text.isEmpty()) Text(stringResource(R.string.write_hint), color = muted, fontSize = 14.sp)
                    inner()
                }
            },
        )
    }

    InkLayer(displaySnapshot.ink.filter { displayProjection.visible(it.id) }, InkKind.PEN,
        viewport, selectedIds, movingIds, inkPreview, dimmed = searchOpen && searchQuery.isNotBlank(),
        onSelect = { id -> activateNonText(id) },
        onSplit = if (selectedIds.size <= 1) ::splitInkGroup else null,
        onMove = ::moveElement,
        onDelete = ::deleteElement)
}

private fun Modifier.selectionFrame(solid: Boolean = false): Modifier = this.then(
    Modifier.background(vermilion.copy(alpha = 0.06f), RoundedCornerShape(3.dp))
        .drawBehind {
            drawRoundRect(
                color = vermilion,
                cornerRadius = CornerRadius(3.dp.toPx()),
                style = Stroke(
                    width = 1.dp.toPx(),
                    pathEffect = if (solid) null else PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())),
                ),
            )
        }.padding(6.dp),
)
