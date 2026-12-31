package com.starnote.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.starnote.app.data.NoteEntity
import com.starnote.app.domain.trashedNotes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashScreen(
    vm: HomeViewModel,
    onBack: () -> Unit,
) {
    val data by vm.data.collectAsStateWithLifecycle()
    val list = trashedNotes(data.notes, vm.trashReversed)
    var pendingDelete by remember { mutableStateOf<NoteEntity?>(null) }
    var showEmptyDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("回收站") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(onClick = { vm.toggleTrashSort() }) {
                        Text(
                            text = "排序：删除时间 " + if (vm.trashReversed) "↑" else "↓",
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "默认最近删除在前；再次点击“删除时间”可切换为最早删除在前。回收站不自动清理。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                TextButton(
                    onClick = { showEmptyDialog = true },
                    enabled = list.isNotEmpty(),
                ) {
                    Text("清空回收站")
                }
            }
            if (list.isEmpty()) {
                EmptyHint(text = "回收站为空", modifier = Modifier.padding(top = 80.dp))
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(list, key = { it.id }) { note ->
                        TrashCard(
                            note = note,
                            onRestore = { vm.restore(note.id) },
                            onAskPermanentDelete = { pendingDelete = note },
                        )
                    }
                }
            }
        }
    }

    val toDelete = pendingDelete
    if (toDelete != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("彻底删除？") },
            text = { Text("此操作不可恢复，将永久删除该备忘录及其全部图片和缩略图。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.permanentDelete(toDelete.id)
                        pendingDelete = null
                    },
                ) { Text("彻底删除") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }

    if (showEmptyDialog) {
        AlertDialog(
            onDismissRequest = { showEmptyDialog = false },
            title = { Text("清空回收站？") },
            text = {
                Text("将永久删除回收站中的全部 ${list.size} 条备忘录及其图片和缩略图，此操作不可恢复。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showEmptyDialog = false
                        vm.emptyTrash()
                    },
                ) { Text("清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showEmptyDialog = false }) { Text("取消") }
            },
        )
    }
}
