package com.starnote.app.ui

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.starnote.app.data.NoteEntity
import com.starnote.app.domain.isOverdue
import com.starnote.app.domain.searchIsActive
import com.starnote.app.domain.sortDirectionArrow
import com.starnote.app.domain.sortDirectionDescription
import com.starnote.app.model.NoteStatus
import com.starnote.app.model.SortMode
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    vm: HomeViewModel,
    onOpenNote: (String) -> Unit,
    onNewNote: () -> Unit,
    onOpenTrash: () -> Unit,
) {
    val data by vm.data.collectAsStateWithLifecycle()
    val drafts by vm.drafts.collectAsStateWithLifecycle()
    val now = rememberLocalNow()
    val dark = isSystemInDarkTheme()
    val list = vm.displayedNotes(data)
    val pref = vm.currentSort()
    val searchActive = searchIsActive(vm.searchQuery)
    var sortMenuExpanded by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var pendingDeleteNote by remember { mutableStateOf<NoteEntity?>(null) }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("星笺") },
                    actions = {
                        IconButton(onClick = { vm.updateSearchVisible(!vm.searchVisible) }) {
                            Icon(
                                imageVector = if (vm.searchVisible) Icons.Filled.Close else Icons.Filled.Search,
                                contentDescription = if (vm.searchVisible) "关闭搜索" else "搜索",
                            )
                        }
                        TextButton(onClick = onOpenTrash) {
                            Text("回收站", color = MaterialTheme.colorScheme.onSurface)
                        }
                    },
                )
                if (vm.searchVisible) {
                    OutlinedTextField(
                        value = vm.searchQuery,
                        onValueChange = vm::updateSearchQuery,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        placeholder = { Text("搜索当前列表（标题、正文、待办）") },
                        singleLine = true,
                        trailingIcon = {
                            if (vm.searchQuery.isNotEmpty()) {
                                IconButton(onClick = { vm.updateSearchQuery("") }) {
                                    Icon(Icons.Filled.Close, contentDescription = "清空搜索词")
                                }
                            }
                        },
                    )
                }
            }
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    val newDraft = drafts.firstOrNull { it.isNew }
                    if (newDraft != null) onOpenNote(newDraft.noteId) else onNewNote()
                },
            ) {
                Icon(Icons.Filled.Add, contentDescription = "新建备忘录")
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            PrimaryTabRow(selectedTabIndex = NoteStatus.entries.indexOf(vm.selectedStatus)) {
                NoteStatus.entries.forEach { status ->
                    Tab(
                        selected = vm.selectedStatus == status,
                        onClick = { vm.selectStatus(status) },
                        text = { Text(status.label) },
                    )
                }
            }

            drafts.forEach { item ->
                Card(
                    onClick = { onOpenNote(item.noteId) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                ) {
                    Text(
                        text = if (item.isNew) {
                            "有未完成的草稿，点击继续编辑"
                        } else {
                            "有未保存的草稿，点击继续编辑：${item.title.ifBlank { "无标题" }}"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    val arrow = sortDirectionArrow(pref.mode, pref.reversed)
                    TextButton(onClick = { sortMenuExpanded = true }) {
                        Text(
                            text = "排序：${pref.mode.label}" + if (arrow != null) " $arrow" else "",
                        )
                    }
                    DropdownMenu(
                        expanded = sortMenuExpanded,
                        onDismissRequest = { sortMenuExpanded = false },
                    ) {
                        SortMode.entries.forEach { mode ->
                            val selected = mode == pref.mode
                            val modeArrow = if (selected) sortDirectionArrow(mode, pref.reversed) else null
                            DropdownMenuItem(
                                text = { Text(mode.label + if (modeArrow != null) "  $modeArrow" else "") },
                                leadingIcon = {
                                    if (selected) {
                                        Icon(Icons.Filled.Check, contentDescription = "当前排序")
                                    } else {
                                        Spacer(Modifier.size(24.dp))
                                    }
                                },
                                onClick = {
                                    vm.selectSort(mode)
                                    sortMenuExpanded = false
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "再次点击当前排序方式可反转方向",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            onClick = {},
                            enabled = false,
                        )
                    }
                }
                Text(
                    text = when {
                        searchActive -> "搜索中 · 不能拖动排序"
                        pref.mode == SortMode.CUSTOM -> "长按卡片拖动排序"
                        else -> "长按卡片拖动后可固化为自定义顺序"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }

            if (list.isEmpty()) {
                EmptyHint(
                    text = if (searchActive) {
                        "没有匹配的备忘录"
                    } else {
                        "还没有${vm.selectedStatus.label}备忘录"
                    },
                    modifier = Modifier.fillMaxSize().wrapContentHeightCentered(),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(list, key = { it.id }) { note ->
                        val isDragging = draggingId == note.id
                        val overdue = isOverdue(note, now)
                        NoteCard(
                            note = note,
                            overdue = overdue,
                            onClick = { onOpenNote(note.id) },
                            onDelete = { pendingDeleteNote = note },
                            modifier = Modifier
                                .zIndex(if (isDragging) 1f else 0f)
                                .graphicsLayer {
                                    translationY = if (isDragging) dragOffset else 0f
                                }
                                .pointerInput(note.id, searchActive) {
                                    if (searchActive) return@pointerInput
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            if (vm.startDrag()) {
                                                draggingId = note.id
                                                dragOffset = 0f
                                            }
                                        },
                                        onDragCancel = {
                                            if (draggingId == note.id) {
                                                draggingId = null
                                                dragOffset = 0f
                                                vm.endDrag()
                                            }
                                        },
                                        onDragEnd = {
                                            if (draggingId == note.id) {
                                                draggingId = null
                                                dragOffset = 0f
                                                vm.endDrag()
                                            }
                                        },
                                        onDrag = { change, dragAmount ->
                                            if (draggingId == note.id) {
                                                change.consume()
                                                dragOffset += dragAmount.y
                                                val layoutInfo = listState.layoutInfo
                                                val draggedInfo = layoutInfo.visibleItemsInfo
                                                    .firstOrNull { it.key == note.id }
                                                if (draggedInfo != null) {
                                                    val currentIndex = draggedInfo.index
                                                    val neighbor = if (dragOffset > 0f) {
                                                        layoutInfo.visibleItemsInfo.firstOrNull { it.index == currentIndex + 1 }
                                                    } else {
                                                        layoutInfo.visibleItemsInfo.firstOrNull { it.index == currentIndex - 1 }
                                                    }
                                                    if (neighbor != null) {
                                                        val distance = if (dragOffset > 0f) {
                                                            neighbor.offset - draggedInfo.offset
                                                        } else {
                                                            draggedInfo.offset - neighbor.offset
                                                        }.toFloat()
                                                        if (distance > 0f && abs(dragOffset) > distance / 2f) {
                                                            vm.moveDrag(currentIndex, neighbor.index)
                                                            dragOffset += if (dragOffset > 0f) -distance else distance
                                                        }
                                                    }
                                                }
                                            } else {
                                                change.consume()
                                            }
                                        },
                                    )
                                },
                        )
                    }
                }
            }
        }
    }

    val noteToDelete = pendingDeleteNote
    if (noteToDelete != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteNote = null },
            title = { Text("移入回收站？") },
            text = { Text("确定删除这条备忘录吗？删除后可在回收站恢复。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteNote = null
                        vm.moveToTrash(noteToDelete.id)
                    },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteNote = null }) { Text("取消") }
            },
        )
    }
}

private fun Modifier.wrapContentHeightCentered(): Modifier = this.then(
    Modifier.padding(top = 80.dp)
)
