package com.thinkcanvas.board

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.thinkcanvas.R
import com.thinkcanvas.data.StoredBoard
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import com.thinkcanvas.theme.CanvasPalette

private val paper = CanvasPalette.Paper
private val ink = CanvasPalette.Ink
private val muted = CanvasPalette.Muted
private val vermilion = CanvasPalette.Vermilion

@Composable
private fun displayName(name: String) = name.ifBlank { stringResource(R.string.board_name) }

@Composable
private fun editedDate(epochMillis: Long): String {
    val zone = ZoneId.systemDefault()
    val date = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    if (date == today) return stringResource(R.string.board_list_today)
    // 年の境界は暦年で判定する。前年以前のボードだけ年を付ける。
    val pattern = if (date.year < today.year) R.string.board_list_edited_date_with_year_pattern
    else R.string.board_list_edited_date_pattern
    return date.format(DateTimeFormatter.ofPattern(stringResource(pattern), Locale.JAPAN))
}

@Composable
private fun BoardSearchField(query: String, matchCount: Int, onQueryChange: (String) -> Unit,
                             onClose: () -> Unit) {
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    val fieldDescription = stringResource(R.string.board_list_search_field)
    val closeDescription = stringResource(R.string.board_list_search_close)
    val countText = stringResource(R.string.board_list_search_count, matchCount.toString())
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp).height(44.dp)
        .border(1.dp, CanvasPalette.CardBorder, RoundedCornerShape(12.dp)),
        verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(query, onValueChange = onQueryChange, singleLine = true,
            textStyle = TextStyle(color = ink, fontSize = 15.sp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            modifier = Modifier.weight(1f).padding(start = 12.dp).focusRequester(focusRequester)
                .semantics { contentDescription = fieldDescription },
            decorationBox = { inner ->
                Box {
                    if (query.isEmpty()) Text(fieldDescription, color = muted, fontSize = 15.sp)
                    inner()
                }
            })
        if (query.isNotBlank()) Text(countText, color = muted, fontSize = 12.sp,
            modifier = Modifier.padding(start = 8.dp).semantics {
                liveRegion = LiveRegionMode.Polite
            })
        TextButton(onClick = { focusManager.clearFocus(); onClose() },
            modifier = Modifier.size(44.dp).semantics { contentDescription = closeDescription }) {
            Text("×", color = ink, fontSize = 18.sp)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun BoardListScreen(
    boards: List<StoredBoard>,
    onOpen: (Long) -> Unit,
    onCreate: () -> Unit,
    onRename: (Long, String) -> Unit,
    onDuplicate: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onShare: (Long) -> Unit,
    onHelp: () -> Unit,
    onBackupExport: (Set<Long>?) -> Unit,
    onBackupImport: () -> Unit,
    backupBusy: Boolean = false,
    externalInteractionBlocked: () -> Boolean = { false },
    onImportReadiness: ((Boolean, () -> Boolean) -> Unit)? = null,
    imageResources: com.thinkcanvas.image.ImageResources? = null,
) {
    var selectedId by remember { mutableStateOf<Long?>(null) }
    var renaming by remember { mutableStateOf(false) }
    var renameValue by remember { mutableStateOf("") }
    var deleteId by remember { mutableStateOf<Long?>(null) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var pendingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var backupDialog by rememberSaveable { mutableStateOf(false) }
    var backupIds by rememberSaveable { mutableStateOf(longArrayOf()) }
    val host = remember { SnackbarHostState() }
    val message = stringResource(R.string.board_deleted)
    val undo = stringResource(R.string.board_delete_undo)
    val commit by rememberUpdatedState(onDelete)
    val currentBoards by rememberUpdatedState(boards)
    fun blocked() = pendingId != null || externalInteractionBlocked()
    LaunchedEffect(pendingId) {
        val id = pendingId ?: return@LaunchedEffect
        host.resolvePendingBoardDeletion(id, currentBoards, message, undo) { commit(it) }
        pendingId = null
    }
    val available = remember(boards, pendingId) { boards.excludingPendingDeletion(pendingId) }
    val untitledName = stringResource(R.string.board_name)
    val visibleBoards = remember(available, searchOpen, searchQuery, untitledName) {
        if (searchOpen) available.searchBoards(searchQuery, untitledName) else available
    }
    val selected = boards.firstOrNull { it.details.id == selectedId }
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    fun importReady(): Boolean = pendingId == null && selectedId == null && !renaming && deleteId == null &&
        !backupDialog && imeInsets.getBottom(density) == 0
    if (onImportReadiness != null) {
        val latestReadiness = rememberUpdatedState(onImportReadiness)
        val readyForImport = importReady()
        SideEffect { onImportReadiness(readyForImport, ::importReady) }
        DisposableEffect(Unit) { onDispose { latestReadiness.value(false) { false } } }
    }

    Box(Modifier.fillMaxSize().background(paper).safeDrawingPadding()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 10.dp, top = 14.dp,
                bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.board_list_title), color = ink, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f))
                if (available.isNotEmpty() && !searchOpen) {
                    val searchOpenDescription = stringResource(R.string.board_list_search_open)
                    TextButton(enabled = !backupBusy, onClick = { if (!backupBusy) searchOpen = true },
                        modifier = Modifier.height(44.dp).semantics { contentDescription = searchOpenDescription }) {
                        Text(stringResource(R.string.board_list_search), color = muted, fontSize = 13.sp)
                    }
                }
                TextButton(enabled = pendingId == null && !backupBusy, onClick = onHelp,
                    modifier = Modifier.height(44.dp)) {
                    Text(stringResource(R.string.board_list_help), color = muted, fontSize = 13.sp)
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.End) {
                if (backupBusy) Text(stringResource(R.string.board_backup_running), color = muted,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                else TextButton(enabled = !blocked(), onClick = {
                    if (!blocked()) {
                        backupIds = longArrayOf()
                        backupDialog = true
                    }
                }) { Text(stringResource(R.string.board_backup_title), color = ink) }
            }
            if (available.isNotEmpty() && searchOpen) BoardSearchField(searchQuery, visibleBoards.size,
                onQueryChange = { searchQuery = it },
                onClose = { searchOpen = false; searchQuery = "" })
            if (available.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.board_list_empty), color = muted)
                }
            } else if (visibleBoards.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.board_list_search_none), color = muted)
                }
            } else {
                LazyVerticalGrid(columns = GridCells.Fixed(2),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 16.dp, end = 16.dp, top = 4.dp, bottom = 110.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(22.dp)) {
                    items(visibleBoards, key = { it.details.id }) { board ->
                        val name = displayName(board.details.name)
                        val edited = editedDate(board.details.updatedAt)
                        val cardDescription = stringResource(R.string.board_list_card_description, name, edited)
                        val cardActionsLabel = stringResource(R.string.board_list_card_actions, name)
                        Column(Modifier.fillMaxWidth().combinedClickable(
                            enabled = !blocked(),
                            onClick = { if (!blocked()) onOpen(board.details.id) },
                            onLongClick = { if (!blocked()) selectedId = board.details.id },
                        ).semantics {
                            contentDescription = cardDescription
                            onLongClick(label = cardActionsLabel) {
                                if (blocked()) false
                                else { selectedId = board.details.id; true }
                            }
                        }) {
                            BoardThumbnail(board.snapshot, Modifier.fillMaxWidth().height(132.dp)
                                .border(1.dp, CanvasPalette.CardBorder, RoundedCornerShape(14.dp)), imageResources)
                            Spacer(Modifier.height(8.dp))
                            Text(name, color = ink, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 2.dp))
                            Text(edited, color = muted, fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 2.dp))
                        }
                    }
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(2) }) {
                        Text(stringResource(R.string.board_list_long_press_hint), color = CanvasPalette.Hint,
                            fontSize = 11.sp, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
        }
        SnackbarHost(host, Modifier.align(Alignment.BottomCenter).padding(bottom = 82.dp))
        val newBoardDescription = stringResource(R.string.board_list_new_board)
        Box(Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = 18.dp)
            .size(58.dp).background(ink, RoundedCornerShape(18.dp))
            .clickable(enabled = !blocked()) { if (!blocked()) onCreate() }
            .semantics { contentDescription = newBoardDescription }, contentAlignment = Alignment.Center) {
            Text("＋", color = paper, fontSize = 26.sp)
        }
    }

    if (selected != null) ModalBottomSheet(onDismissRequest = { selectedId = null; renaming = false },
        containerColor = Color.White, shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)) {
        Column(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
            Text(displayName(selected.details.name), color = muted, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 22.dp, end = 22.dp, bottom = 8.dp))
            if (renaming) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextField(renameValue, onValueChange = { if (!blocked()) renameValue = it },
                        placeholder = { Text(stringResource(R.string.board_rename_placeholder)) }, singleLine = true,
                        modifier = Modifier.weight(1f).height(56.dp))
                    Button(onClick = {
                        if (!blocked()) {
                            onRename(selected.details.id, renameValue.trim())
                            selectedId = null; renaming = false
                        }
                    }, modifier = Modifier.padding(start = 10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = ink)) { Text(stringResource(R.string.board_rename_save)) }
                }
            } else {
                listOf(R.string.board_action_rename, R.string.board_action_duplicate,
                    R.string.board_action_share, R.string.board_action_delete,
                    R.string.board_action_cancel).forEach { action ->
                    Text(stringResource(action),
                        color = if (action == R.string.board_action_delete) vermilion else ink,
                        fontSize = 15.sp, modifier = Modifier.fillMaxWidth().height(52.dp)
                            .clickable(role = if (action == R.string.board_action_share) Role.Button else null) {
                                if (!blocked()) {
                                    when (action) {
                                        R.string.board_action_rename -> {
                                            renameValue = selected.details.name; renaming = true
                                        }
                                        R.string.board_action_duplicate -> { onDuplicate(selected.details.id); selectedId = null }
                                        R.string.board_action_share -> { onShare(selected.details.id); selectedId = null }
                                        R.string.board_action_delete -> { deleteId = selected.details.id; selectedId = null }
                                        else -> selectedId = null
                                    }
                                }
                            }.padding(start = 22.dp, top = 15.dp))
                }
            }
        }
    }

    if (backupDialog) {
        val listDescription = stringResource(R.string.board_backup_selection)
        val selectedBoards = available.filter { it.details.id in backupIds }
        AlertDialog(onDismissRequest = { backupDialog = false },
            title = { Text(stringResource(R.string.board_backup_title)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 320.dp).semantics { contentDescription = listDescription }) {
                    item { Text(stringResource(R.string.board_backup_description)) }
                    if (available.isNotEmpty()) {
                        item {
                            TextButton(enabled = !blocked(), onClick = {
                                if (!blocked()) {
                                    backupDialog = false
                                    onBackupExport(null)
                                }
                            }) { Text(stringResource(R.string.board_backup_export_all)) }
                        }
                    }
                    item {
                        TextButton(enabled = !blocked(), onClick = {
                            if (!blocked()) {
                                backupDialog = false
                                onBackupImport()
                            }
                        }) { Text(stringResource(R.string.board_backup_import)) }
                    }
                    items(available, key = { it.details.id }) { board ->
                        val id = board.details.id
                        val checked = id in backupIds
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                            value = checked, role = Role.Checkbox, enabled = !blocked(),
                            onValueChange = { checkedNow ->
                                backupIds = if (checkedNow) backupIds + id
                                else backupIds.filterNot { it == id }.toLongArray()
                            }),
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = checked, onCheckedChange = null,
                                modifier = Modifier.padding(end = 12.dp))
                            Column(Modifier.padding(vertical = 6.dp)) {
                                Text(displayName(board.details.name))
                                Text(editedDate(board.details.updatedAt), fontSize = 12.sp, color = muted)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = selectedBoards.isNotEmpty() && !blocked(), onClick = {
                    if (!blocked()) {
                        backupDialog = false
                        onBackupExport(selectedBoards.map { it.details.id }.toSet())
                    }
                }) { Text(stringResource(R.string.board_backup_export_selected)) }
            },
            dismissButton = {
                TextButton(onClick = { backupDialog = false }) {
                    Text(stringResource(R.string.dialog_cancel))
                }
            })
    }

    val deleting = boards.firstOrNull { it.details.id == deleteId }
    if (deleting != null) AlertDialog(
        onDismissRequest = { deleteId = null },
        title = { Text(stringResource(R.string.board_delete_title)) },
        text = { Text(stringResource(R.string.board_delete_message, displayName(deleting.details.name))) },
        confirmButton = { TextButton(onClick = {
            if (!blocked()) { pendingId = deleting.details.id; deleteId = null }
        }) { Text(stringResource(R.string.board_delete_confirm), color = vermilion) } },
        dismissButton = { TextButton(onClick = { deleteId = null }) { Text(stringResource(R.string.board_delete_cancel)) } },
    )
}

internal fun List<StoredBoard>.excludingPendingDeletion(id: Long?): List<StoredBoard> =
    if (id == null) this else filterNot { it.details.id == id }

/**
 * 保存状態から復元した保留中の削除は、対象がまだ一覧にあるときだけ Snackbar を再開する。
 * バックグラウンド中に期限切れで削除が確定した後にプロセスが復元された場合は、
 * Snackbar を出さず、同じ ID の削除も再び始めない。
 */
internal suspend fun SnackbarHostState.resolvePendingBoardDeletion(
    id: Long,
    boards: List<StoredBoard>,
    message: String,
    undo: String,
    commit: (Long) -> Unit,
) {
    if (boards.none { it.details.id == id }) return
    resolveBoardDeletion(id, message, undo, commit)
}

internal suspend fun SnackbarHostState.resolveBoardDeletion(
    id: Long,
    message: String,
    undo: String,
    commit: (Long) -> Unit,
) {
    val result = showSnackbar(message, undo, withDismissAction = true, duration = SnackbarDuration.Long)
    if (result == SnackbarResult.Dismissed) commit(id)
}
