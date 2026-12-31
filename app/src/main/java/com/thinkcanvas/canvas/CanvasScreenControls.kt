package com.thinkcanvas.canvas

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.thinkcanvas.BoardSaveState
import com.thinkcanvas.R
import com.thinkcanvas.theme.CanvasPalette
import kotlin.math.roundToInt

private val ink = CanvasPalette.Ink
private val vermilion = CanvasPalette.Vermilion
private val muted = CanvasPalette.Muted
private val outline = CanvasPalette.Outline
private val toolbar = CanvasPalette.Toolbar
private val inkSplitMenuWidth = 160.dp
private val inkSplitMenuHeight = 120.dp
private val inkSplitOtherControlsWidth = 156.dp
private val inkSplitMinControlWidth = 48.dp

@Composable
internal fun BoxScope.CanvasScreenControls(
    interaction: CanvasInteraction,
    boardName: String,
    onShareSelection: (Set<String>) -> Unit,
    onAddImage: ((com.thinkcanvas.image.ImagePickerSource, WorldPoint, Float, Float) -> Unit)?,
    currentSaveState: BoardSaveState,
    snapshot: BoardSnapshot,
    projection: SemanticProjection,
    renderedGeometry: ResolvedRenderedGeometry,
    bodyDp: Float,
    searchMatches: List<CanvasMatch>,
    searchFocusRequester: FocusRequester,
    regionNameFocusRequester: FocusRequester,
    indicatorGap: Float,
    topChromeKeys: Set<String>,
    viewControlsVisible: Boolean,
    canvasBounds: (LayoutCoordinates) -> Rect,
    focusMatch: (Int) -> Unit,
    fitAllContent: () -> Viewport,
) {
    with(interaction) {
        val regionNameId = regionDraft?.id
        val regionName = regionDraft?.name.orEmpty()
        val selectLabel = stringResource(R.string.select)
        val undoLabel = stringResource(R.string.undo)
        val redoLabel = stringResource(R.string.redo)
        val regionNameLabel = stringResource(R.string.region_name)

        if (draft == null) {
            if (searchOpen) {
                Row(Modifier.align(Alignment.TopCenter).fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, top = 8.dp)
                    .height(44.dp).background(Color.White, RoundedCornerShape(24.dp))
                    .pillBorder(24f).padding(horizontal = 4.dp)
                    .onGloballyPositioned { chromeBounds["search"] = it.boundsInParent() },
                    verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(searchQuery, onValueChange = {
                        if (!latestExternalBlock.value()) {
                            cancelBlankTap()
                            searchQuery = it
                            searchPosition = 0
                        }
                    }, singleLine = true,
                        textStyle = TextStyle(color = ink, fontSize = 15.sp),
                        cursorBrush = SolidColor(vermilion),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {
                            focusMatch(searchIndex(searchPosition, 1, searchMatches.size))
                        }),
                        modifier = Modifier.weight(1f).padding(start = 12.dp)
                            .focusRequester(searchFocusRequester)
                            .semantics { contentDescription = resources.getString(R.string.canvas_search_field) },
                        decorationBox = { inner ->
                            Box {
                                if (searchQuery.isEmpty()) Text(stringResource(R.string.canvas_search_field), color = muted, fontSize = 15.sp)
                                inner()
                            }
                        })
                    if (searchQuery.isNotBlank()) Text(
                        if (searchMatches.isEmpty()) stringResource(R.string.canvas_search_none) else "${searchPosition + 1} / ${searchMatches.size}",
                        color = muted, fontSize = 12.sp,
                        modifier = Modifier.semantics { contentDescription =
                            if (searchMatches.isEmpty()) resources.getString(R.string.canvas_search_none) else resources.getString(R.string.canvas_search_position, (searchPosition + 1).toString(), searchMatches.size.toString()) })
                    IconButton(onClick = { focusMatch(searchIndex(searchPosition, -1, searchMatches.size)) },
                        enabled = searchMatches.isNotEmpty(), modifier = Modifier.size(44.dp)
                            .semantics { contentDescription = resources.getString(R.string.canvas_search_previous) }) {
                        Text("‹", color = ink, fontSize = 24.sp)
                    }
                    IconButton(onClick = { focusMatch(searchIndex(searchPosition, 1, searchMatches.size)) },
                        enabled = searchMatches.isNotEmpty(), modifier = Modifier.size(44.dp)
                            .semantics { contentDescription = resources.getString(R.string.canvas_search_next) }) {
                        Text("›", color = ink, fontSize = 24.sp)
                    }
                    IconButton(onClick = {
                        cancelBlankTap()
                        searchOpen = false; searchQuery = ""; searchPosition = 0; hideEditorIme()
                    }, modifier = Modifier.size(44.dp).semantics { contentDescription = resources.getString(R.string.canvas_search_close) }) {
                        Text("×", color = ink, fontSize = 22.sp)
                    }
                }
            } else {
            Box(
                modifier = Modifier.align(Alignment.TopStart).padding(start = 14.dp, top = 8.dp)
                    .height(44.dp).background(Color.White, RoundedCornerShape(24.dp))
                    .pillBorder(24f).padding(horizontal = 14.dp)
                    .clickable(enabled = !saveBlocked() && draft == null && regionNameId == null) {
                        cancelBlankTap()
                        onOpenList()
                    }
                    .semantics { contentDescription = resources.getString(R.string.canvas_open_board_list) }
                    .onGloballyPositioned { chromeBounds["board"] = it.boundsInParent() },
                contentAlignment = Alignment.Center,
            ) { Text("‹ $boardName", color = ink, fontSize = 13.sp, fontWeight = FontWeight.Bold) }

            if (inkTool == null) IconButton(onClick = { openSearch() },
                modifier = Modifier.align(Alignment.TopEnd).padding(end = 14.dp, top = 8.dp)
                .size(44.dp).background(Color.White, CircleShape).pillBorder(22f)
                .onGloballyPositioned { chromeBounds["searchButton"] = it.boundsInParent() }
                .semantics { contentDescription = resources.getString(R.string.canvas_search_open) }) {
                Text("⌕", color = ink, fontSize = 25.sp)
            }
            }

            if (inkTool != null) {
                Row(Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 14.dp)
                    .background(Color.White, RoundedCornerShape(24.dp)).pillBorder(24f)
                    .padding(horizontal = 4.dp)
                    .onGloballyPositioned { chromeBounds["ink"] = it.boundsInParent() },
                    verticalAlignment = Alignment.CenterVertically) {
                    EditorOption(stringResource(R.string.tool_pen), inkTool == InkKind.PEN, false, !saveBlocked()) {
                        if (!saveBlocked()) tools = tools.copy(ink = InkKind.PEN)
                    }
                    EditorOption(stringResource(R.string.tool_marker), inkTool == InkKind.MARKER, true, !saveBlocked()) {
                        if (!saveBlocked()) tools = tools.copy(ink = InkKind.MARKER)
                    }
                    EditorOption(stringResource(R.string.cancel_short), false, false, true) { finishToolInteraction() }
                }
            } else chromeBounds.remove("ink")

            Row(
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = 16.dp)
                    .background(Color.White, RoundedCornerShape(24.dp)).pillBorder(24f)
                    .onGloballyPositioned { chromeBounds["history"] = it.boundsInParent() },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { editHistory(redo = false) },
                    enabled = board.canUndo && !saveBlocked(),
                    modifier = Modifier.size(48.dp).semantics { contentDescription = undoLabel },
                ) { Text("↶", color = if (board.canUndo && !saveBlocked()) ink else muted.copy(alpha = 0.4f), fontSize = 25.sp) }
                Box(Modifier.width(1.dp).height(20.dp).background(outline))
                IconButton(
                    onClick = { editHistory(redo = true) },
                    enabled = board.canRedo && !saveBlocked(),
                    modifier = Modifier.size(48.dp).semantics { contentDescription = redoLabel },
                ) { Text("↷", color = if (board.canRedo && !saveBlocked()) ink else muted.copy(alpha = 0.4f), fontSize = 25.sp) }
            }
            val zoomText = "${(viewport.scale * 100).roundToInt()}%  ${when (projection.tier) {
                SemanticTier.NEAR -> resources.getString(R.string.canvas_tier_near)
                SemanticTier.MID -> resources.getString(R.string.canvas_tier_mid)
                SemanticTier.FAR -> resources.getString(R.string.canvas_tier_far)
            }}"
            val paletteTop = with(density) {
                ((chromeBounds.filterKeys { it in topChromeKeys }.values.maxOfOrNull { it.bottom } ?: 0f) +
                    indicatorGap).toDp()
            }
            CanvasEndChrome(paletteTop, tools = if (inkTool != null) null else { {
                if (toolsExpanded) {
                    DisposableEffect(Unit) {
                        onDispose { chromeBounds.remove("toolPalette") }
                    }
                    SpatialToolPalette(!saveBlocked(),
                        modifier = Modifier.weight(1f, fill = false).padding(bottom = 8.dp)
                            .onGloballyPositioned { chromeBounds["toolPalette"] = canvasBounds(it) }
                            .verticalScroll(rememberScrollState()),
                        onSelect = {
                            if (!saveBlocked()) {
                                finishToolInteraction()
                                tools = CanvasTools(spatial = it)
                                guidance = resources.getString(R.string.canvas_tool_place, resources.getString(it.labelRes))
                            }
                        },
                        onAccessibleAction = { item -> createWithTool(item, projection, renderedGeometry) }, onInkSelect = { kind ->
                            if (!saveBlocked()) {
                                finishToolInteraction()
                                tools = CanvasTools(ink = kind)
                                selection = CanvasSelection()
                            }
                        }, onImageAdd = if (onAddImage == null) null else {
                            {
                                if (!saveBlocked()) {
                                    finishToolInteraction()
                                    if (importReady()) imagePickerOpen = true
                                }
                            }
                        })
                }
                SpatialToolLauncher(tool, expanded = toolsExpanded, enabled = !saveBlocked(), onExpand = {
                    if (!saveBlocked()) {
                        cancelBlankTap()
                        if (tool == SpatialTool.NONE) {
                            invalidatePointerContinuation()
                            tools = tools.togglePalette()
                        } else finishToolInteraction()
                    }
                }, modifier = Modifier.onGloballyPositioned { chromeBounds["tools"] = canvasBounds(it) })
                DisposableEffect(Unit) {
                    onDispose { chromeBounds.remove("tools") }
                }
            } }, history = if (!viewControlsVisible) null else { {
                DisposableEffect(navigation) {
                    onDispose { chromeBounds.remove("viewportHistory") }
                }
                CanvasViewHistoryControl(navigation.canBack, navigation.canForward,
                    onBack = { restoreView(forward = false) }, onForward = { restoreView(forward = true) },
                    onBounds = { chromeBounds["viewportHistory"] = canvasBounds(it) })
            } }, zoom = {
                DisposableEffect(Unit) { onDispose { chromeBounds.remove("fitAll") } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CanvasFitControl(fitAllAllowed(), onClick = {
                        if (fitAllAllowed() && canvasSize != IntSize.Zero && board.snapshot() == snapshot) {
                            invalidatePointerContinuation()
                            animateViewport(fitAllContent())
                        }
                    }, onBounds = { chromeBounds["fitAll"] = canvasBounds(it) })
                    CanvasZoomControl(zoomText, !saveBlocked(), onClick = {
                        if (!saveBlocked() && canvasSize != IntSize.Zero) animateViewport(viewport.cycleZoom(bodyDp,
                            canvasSize.width.toFloat(), canvasSize.height.toFloat()))
                    }, onBounds = { chromeBounds["zoom"] = canvasBounds(it) })
                }
            })

            val message = if (inkTool != null) resources.getString(R.string.canvas_ink_hint) else pickupHint ?: guidance ?: when (tool) {
                SpatialTool.NONE -> if (selectedIds.size > 1) resources.getString(R.string.canvas_selected_count, selectedIds.size.toString()) else null
                SpatialTool.LASSO -> resources.getString(R.string.canvas_lasso_hint)
                SpatialTool.ARROW -> resources.getString(R.string.canvas_arrow_hint)
                else -> resources.getString(R.string.canvas_shape_hint, resources.getString(tool.labelRes))
            }
            if (message != null) {
                Box(Modifier.align(Alignment.TopCenter).padding(top = 62.dp)
                    .semantics { if (pickupHint != null) liveRegion = LiveRegionMode.Polite }
                    .onGloballyPositioned { chromeBounds["guidance"] = it.boundsInParent() }) {
                    Guidance(message)
                }
            }

            fun duplicate(ids: Set<String>) {
                if (saveBlocked()) return
                cancelBlankTap()
                if (board.duplicateSelection(ids, renderedGeometry.boundsById, viewport.scale,
                        density.density)) saveSnapshot()
                menuTarget = null
                guidance = null
            }

            if (selectedIds.isNotEmpty() && draft == null && regionNameId == null && imageDraft == null) {
                CanvasSelectionMenu(
                    message,
                    chromeBounds,
                    ::saveBlocked,
                    onDuplicate = if (selectedIds.size > 1) {
                        { duplicate(selectedIds) }
                    } else {
                        null
                    },
                    onShare = {
                        cancelBlankTap()
                        onShareSelection(selectedIds.toSet())
                    },
                )
            }

            menuTarget?.takeIf(projection::visible)?.let { id ->
                val center = renderedGeometry.bounds(id)?.center
                    ?: board.snapshot().centerOf(id) ?: WorldPoint(0f, 0f)
                val (anchorX, anchorY) = viewport.worldToScreen(center.x, center.y)
                val menuX = anchorX.coerceIn(8f, maxOf(8f, canvasSize.width - with(density) { 320.dp.toPx() }))
                val splitAvailable = selectedIds.size <= 1 && board.ink.any { it.id == id && it.strokes.size > 1 }
                val menuHeight = if (splitAvailable) inkSplitMenuHeight else 70.dp
                val menuY = (anchorY + with(density) { 22.dp.toPx() })
                    .coerceIn(8f, maxOf(8f, canvasSize.height - with(density) { menuHeight.toPx() }))
                Row(Modifier.align(Alignment.TopStart).offsetPx(menuX, menuY)
                    .background(Color.White, RoundedCornerShape(10.dp))
                    .pillBorder(10f).padding(6.dp)
                    .onGloballyPositioned { chromeBounds["menu"] = it.boundsInParent() }) {
                    if (board.arrows.any { it.id == id }) {
                        EditorOption(stringResource(R.string.menu_reverse), false, false, enabled = !saveBlocked()) {
                            if (saveBlocked()) return@EditorOption
                            if (board.updateArrow(id, reverse = true)) saveSnapshot()
                            menuTarget = null
                        }
                    } else if (board.shapes.any { it.id == id }) {
                        if (board.shapes.any { it.id == id && it.kind != ShapeKind.REGION }) {
                            EditorOption(stringResource(R.string.menu_color), false, true,
                                enabled = !saveBlocked()) {
                                if (saveBlocked()) return@EditorOption
                                val shape = board.shapes.first { it.id == id }
                                if (board.updateShape(id, color = if (shape.color == TextColor.INK)
                                    TextColor.VERMILION else TextColor.INK)) saveSnapshot()
                                menuTarget = null
                            }
                        }
                        if (board.shapes.any { it.id == id && it.kind == ShapeKind.REGION }) {
                            EditorOption(stringResource(R.string.menu_name), false, false, enabled = !saveBlocked()) {
                                if (saveBlocked()) return@EditorOption
                                openRegionName(id, board.shapes.first { it.id == id }.name)
                                menuTarget = null
                            }
                        }
                    } else if (splitAvailable) {
                        // Three 48dp actions + 12dp row padding keep their existing touch targets.
                        val availableWidth = with(density) { (canvasSize.width - menuX - 8f).toDp() }
                        val splitWidth = (availableWidth - inkSplitOtherControlsWidth)
                            .coerceIn(inkSplitMinControlWidth, inkSplitMenuWidth)
                        TextButton(enabled = !saveBlocked(), onClick = { splitInkGroup(id) },
                            modifier = Modifier.widthIn(max = splitWidth)) {
                            Text(stringResource(R.string.menu_split_ink))
                        }
                    } else if (board.images.any { it.id == id }) {
                        TextButton(enabled = !saveBlocked(), onClick = { openImageDescription(id) }) {
                            Text(stringResource(R.string.canvas_edit_alt_text))
                        }
                    } else if (board.elements.any { it.id == id }) {
                        EditorOption(selectLabel, false, false, enabled = !exitBlocked()) {
                            if (exitBlocked()) return@EditorOption
                            cancelBlankTap()
                            selection = CanvasSelection(setOf(id), id)
                            menuTarget = null
                        }
                        EditorOption(stringResource(R.string.edit), false, false, enabled = !saveBlocked()) {
                            if (saveBlocked()) return@EditorOption
                            val element = board.elements.first { it.id == id }
                            writeTracedDraft("existingMenu", Draft(id, element.x, element.y, element.text, element.kind, element.color))
                            menuTarget = null
                        }
                    }
                    EditorOption(stringResource(R.string.menu_duplicate), false, false, enabled = !saveBlocked()) {
                        duplicate(if (id in selectedIds) selectedIds else setOf(id))
                    }
                    EditorOption(stringResource(R.string.menu_delete), false, true, enabled = !saveBlocked()) {
                        if (saveBlocked()) return@EditorOption
                        if (board.delete(if (id in selectedIds) selectedIds else setOf(id))) saveSnapshot()
                        selection = CanvasSelection(); menuTarget = null
                    }
                    EditorOption(stringResource(R.string.menu_close), false, false, enabled = true) { menuTarget = null }
                }
            }

            val editingRegionId = regionNameId?.takeIf(projection::visible)
            if (editingRegionId != null) {
                Row(Modifier.align(Alignment.Center).background(Color.White, RoundedCornerShape(10.dp))
                    .pillBorder(10f).padding(8.dp).onGloballyPositioned {
                        chromeBounds["regionName"] = it.boundsInParent()
                    }, verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(regionName, onValueChange = {
                        if (!latestExternalBlock.value()) {
                            cancelBlankTap()
                            regionDraft = regionDraft?.copy(name = it)
                        }
                    },
                        singleLine = true, modifier = Modifier.width(140.dp).padding(8.dp)
                            .focusRequester(regionNameFocusRequester)
                            .semantics { contentDescription = regionNameLabel },
                        decorationBox = { inner ->
                            Box {
                                if (regionName.isEmpty()) Text(stringResource(R.string.region_name_hint), color = muted)
                                inner()
                            }
                        })
                    EditorOption(stringResource(R.string.done), false, true, enabled = !saveBlocked()) {
                        if (saveBlocked()) return@EditorOption
                        regionDraft?.let { commitRegionName(it.sessionId) }
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier.align(Alignment.BottomCenter).imePadding().fillMaxWidth().height(editorToolbarHeight)
                    .onGloballyPositioned { editorToolbarBounds = it.boundsInParent() }
                    .background(toolbar)
                    .drawBehind { drawLine(outline, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx()) }
                    .padding(horizontal = 8.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val editingEnabled = !saveBlocked()
                EditorOption(stringResource(R.string.title_kind), draft!!.kind == TextKind.TITLE, false, enabled = editingEnabled) {
                    if (!saveBlocked()) writeTracedDraft("title", draft?.copy(kind = TextKind.TITLE))
                }
                EditorOption(stringResource(R.string.body_kind), draft!!.kind == TextKind.BODY, false, enabled = editingEnabled) {
                    if (!saveBlocked()) writeTracedDraft("body", draft?.copy(kind = TextKind.BODY))
                }
                EditorOption(stringResource(R.string.vermilion_short), draft!!.color == TextColor.VERMILION, true, enabled = editingEnabled) {
                    if (!saveBlocked()) writeTracedDraft("color", draft?.copy(
                        color = if (draft?.color == TextColor.VERMILION) TextColor.INK else TextColor.VERMILION,
                    ))
                }
                EditorOption(stringResource(R.string.cancel_short), false, false, enabled = editingEnabled) {
                    traceDismissal("cancel.toolbarCallback")
                    cancelDraft()
                }
                EditorOption(stringResource(if (saveFailed) R.string.retry else R.string.done), false, true, enabled = !saving) { commitDraft() }
            }
        }
        if (imagePickerOpen) {
            fun choose(source: com.thinkcanvas.image.ImagePickerSource) {
                if (!imagePickerOpen || saveBlocked()) return
                imagePickerOpen = false
                if (!importReady() || canvasSize == IntSize.Zero) return
                val (x, y) = viewport.screenToWorld(canvasSize.width / 2f, canvasSize.height / 2f)
                onAddImage?.invoke(source, WorldPoint(x, y), canvasSize.width / viewport.scale,
                    canvasSize.height / viewport.scale)
            }
            CanvasImagePickerDialog(::saveBlocked, ::choose,
                onDismiss = { if (!saveBlocked()) imagePickerOpen = false })
        }
        imageDraft?.let { editing ->
            val sameEditor = { editorSession.imageDescriptionDraft.value?.sessionId == editing.sessionId &&
                discardTarget == null }
            ImageDescriptionDialog(editing, editable = !saveBlocked() && pendingImageAcknowledgement == null && discardTarget == null,
                cancellable = !exitBlocked() && discardTarget == null, completable = !saving && discardTarget == null,
                failed = saveFailed,
                onChange = { if (sameEditor() && !saveBlocked() && pendingImageAcknowledgement == null)
                    imageDraft = imageDraft?.copy(text = it) },
                onComplete = {
                    if (sameEditor() && !latestExternalBlock.value()) {
                        if (pendingImageAcknowledgement != null && saveFailed) onRetrySave()
                        else if (!saveBlocked() && pendingImageAcknowledgement == null) {
                            val currentDraft = editorSession.imageDescriptionDraft.value
                            val current = board.images.firstOrNull { it.id == currentDraft?.id }
                            if (currentDraft != null && current != null && current.altText == currentDraft.original) {
                                if (board.describeImage(currentDraft.id, currentDraft.text))
                                    pendingImageAcknowledgement = onRequestSave(board.snapshot())
                                else closeImageDescription()
                            }
                        }
                    }
                },
                onCancel = { if (sameEditor() && !exitBlocked()) closeImageDescription() },
                onDismiss = {
                    if (sameEditor()) editorSession.imageDescriptionDraft.value?.let { current ->
                        requestEditorExit("image:${current.sessionId}", current.changed, ::closeImageDescription)
                    }
                })
        }
        val currentEditorTarget = draft?.let { "text:${it.sessionId}" }
            ?: regionDraft?.let { "region:${it.sessionId}" }
            ?: imageDraft?.let { "image:${it.sessionId}" }
        if (discardTarget != null && discardTarget == currentEditorTarget) {
            val target = discardTarget
            CanvasDiscardDialog(::exitBlocked, ::dismissDiscardConfirmation, onDiscard = {
                if (!exitBlocked()) {
                    when (target) {
                        editorSession.draft.value?.let { "text:${it.sessionId}" } -> cancelDraft()
                        editorSession.regionNameDraft.value?.let { "region:${it.sessionId}" } -> closeRegionName()
                        editorSession.imageDescriptionDraft.value?.let { "image:${it.sessionId}" } -> closeImageDescription()
                    }
                }
            })
        }
        if (currentSaveState is BoardSaveState.Running || saveFailed) {
            val saveFailedLabel = stringResource(R.string.save_failed)
            Box(
                modifier = Modifier.align(Alignment.TopEnd)
                    .padding(top = if (inkTool != null) 70.dp else 8.dp, end = 8.dp)
                    .height(44.dp)
                    .then(if (saveFailed && draft == null) Modifier.clickable { onRetrySave() } else Modifier)
                    .semantics {
                        if (saveFailed && draft == null) contentDescription = saveFailedLabel
                    }
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(if (saveFailed) R.string.save_failed else R.string.saving),
                    color = if (saveFailed) vermilion else muted,
                    fontSize = 12.sp,
                )
            }
        }
    }
}
