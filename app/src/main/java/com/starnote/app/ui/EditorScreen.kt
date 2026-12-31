package com.starnote.app.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import com.starnote.app.data.BlockEntity
import com.starnote.app.data.ImageEntity
import com.starnote.app.data.ImageSource
import com.starnote.app.data.NoteRepository
import com.starnote.app.model.BlockType
import com.starnote.app.model.LocalClock
import com.starnote.app.model.NoteStatus
import com.starnote.app.ui.theme.StarColors
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    vm: EditorViewModel,
    repo: NoteRepository,
    onExit: () -> Unit,
) {
    val state = vm.state
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val focusers = remember { mutableMapOf<String, FocusRequester>() }
    val scrollState = rememberScrollState()

    var viewerImage by remember { mutableStateOf<ImageEntity?>(null) }
    var pendingAnchor by remember { mutableStateOf<InsertAnchor?>(null) }
    var cameraTempFile by remember { mutableStateOf<File?>(null) }
    var showExitDialog by remember { mutableStateOf(false) }
    var pendingBlockDeleteId by remember { mutableStateOf<String?>(null) }
    var showDeleteNoteDialog by remember { mutableStateOf(false) }
    // 属性折叠区：新建时默认展开；打开已有备忘录（查看/编辑）时默认收起。
    var detailsExpanded by remember { mutableStateOf(true) }
    LaunchedEffect(state.loading) {
        if (!state.loading) detailsExpanded = state.isDraft
    }

    val pickImages = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            vm.addImages(uris.map { ImageSource.FromUri(it) }, pendingAnchor)
        }
        pendingAnchor = null
    }

    val takePicture = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { success ->
        val temp = cameraTempFile
        cameraTempFile = null
        if (success && temp != null && temp.exists()) {
            vm.addImages(
                sources = listOf(ImageSource.FromFile(temp)),
                anchor = pendingAnchor,
                cleanupAfter = listOf(temp),
            )
        } else {
            runCatching { temp?.delete() }
        }
        pendingAnchor = null
    }

    val attemptExit: () -> Unit = {
        if (vm.hasPendingChanges()) {
            showExitDialog = true
        } else {
            vm.discardAndExit(onExit)
        }
    }
    BackHandler(enabled = true) { attemptExit() }

    LaunchedEffect(Unit) {
        vm.messages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    val focusRequest = state.focusRequest
    LaunchedEffect(focusRequest?.token) {
        if (focusRequest != null) {
            runCatching { focusers[focusRequest.blockId]?.requestFocus() }
            vm.consumeFocusRequest(focusRequest.token)
        }
    }

    if (state.loading) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }
        return
    }

    fun launchCamera() {
        pendingAnchor = vm.captureInsertAnchor()
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val temp = File(dir, "capture_${System.currentTimeMillis()}.jpg")
        cameraTempFile = temp
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", temp)
        runCatching { takePicture.launch(uri) }.onFailure {
            cameraTempFile = null
            pendingAnchor = null
            runCatching { temp.delete() }
            scope.launch { snackbarHostState.showSnackbar("无法打开相机应用") }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when {
                            state.isDraft -> "新建备忘录"
                            state.dirty -> "编辑备忘录 *"
                            else -> "编辑备忘录"
                        }
                    )
                },
                navigationIcon = {
                    IconButton(onClick = attemptExit) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(
                        onClick = { vm.saveChanges() },
                        enabled = vm.canSave(),
                    ) {
                        Text("保存")
                    }
                },
            )
        },
        bottomBar = {
            EditorToolbar(
                importing = state.importing,
                onText = { vm.insertTextBlock() },
                onTodo = { vm.insertTodoBlock() },
                onPickImages = {
                    pendingAnchor = vm.captureInsertAnchor()
                    pickImages.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                onTakePhoto = { launchCamera() },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            if (state.importing > 0) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
                Text(
                    text = "正在处理图片…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(4.dp))
            OutlinedTextField(
                value = state.title,
                onValueChange = vm::setTitle,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("标题") },
                singleLine = true,
                textStyle = MaterialTheme.typography.titleLarge,
            )

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .clickable { detailsExpanded = !detailsExpanded }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "属性与截止时间",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (detailsExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (detailsExpanded) "收起属性" else "展开属性",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (detailsExpanded) {
                Column(modifier = Modifier.padding(top = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("紧急程度", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.width(12.dp))
                        StarRow(
                            stars = state.stars,
                            interactive = true,
                            onStarClick = { vm.setStars(it) },
                            starSize = 30,
                        )
                        Spacer(Modifier.weight(1f))
                        if (state.stars > 0) {
                            TextButton(onClick = { vm.clearStars() }) { Text("清除") }
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    Text("状态", style = MaterialTheme.typography.titleSmall)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        NoteStatus.entries.forEach { status ->
                            FilterChip(
                                selected = state.status == status,
                                onClick = { vm.setStatus(status) },
                                label = { Text(status.label) },
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    Text("截止时间（deadline）", style = MaterialTheme.typography.titleSmall)
                    DeadlineRows(
                        deadline = state.deadline,
                        onPickDate = {
                            showDatePicker(context, state.deadline.deadlineDate) { epochDay ->
                                vm.setDeadlineDate(epochDay)
                            }
                        },
                        onPickTime = {
                            showTimePicker(context, state.deadline.deadlineTime) { minuteOfDay ->
                                vm.setDeadlineTime(minuteOfDay)
                            }
                        },
                        onClearDate = { vm.clearDeadlineDate() },
                        onClearTime = { vm.clearDeadlineTime() },
                    )

                    if (state.createdAt != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "创建时间：${LocalClock.formatSeconds(state.createdAt)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "最后修改时间：${LocalClock.formatSeconds(state.updatedAt ?: state.createdAt)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))
            Text("正文", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))

            if (state.blocks.isEmpty()) {
                Text(
                    text = "正文为空。可用下方工具栏在光标处插入文本、待办或图片。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            }

            state.blocks.forEachIndexed { index, block ->
                key(block.id) {
                    when (block.type) {
                        BlockType.TEXT.name -> TextBlockItem(
                            block = block,
                            vm = vm,
                            focusRequester = focusers.getOrPut(block.id) { FocusRequester() },
                            onRequestDelete = { pendingBlockDeleteId = block.id },
                        )
                        BlockType.TODO.name -> TodoBlockItem(
                            block = block,
                            vm = vm,
                            focusRequester = focusers.getOrPut(block.id) { FocusRequester() },
                            canMoveUp = index > 0,
                            canMoveDown = index < state.blocks.lastIndex,
                            onMoveUp = { vm.moveTodoBlock(block.id, -1) },
                            onMoveDown = { vm.moveTodoBlock(block.id, 1) },
                            onRequestDelete = { pendingBlockDeleteId = block.id },
                        )
                        BlockType.IMAGE.name -> ImageBlockItem(
                            block = block,
                            image = block.imageId?.let { state.images[it] },
                            repo = repo,
                            onOpen = { image -> viewerImage = image },
                            onDelete = { pendingBlockDeleteId = block.id },
                        )
                    }
                }
            }

            if (!state.isDraft && state.createdAt != null) {
                Spacer(Modifier.height(28.dp))
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = { showDeleteNoteDialog = true },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("删除备忘录")
                }
                Text(
                    text = "删除后移入回收站，不会立即永久删除。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (showExitDialog) {
        AlertDialog(
            onDismissRequest = { showExitDialog = false },
            title = { Text("有未保存的更改") },
            text = { Text("返回前是否保存更改？选择“不保存”将丢弃本次修改。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showExitDialog = false
                        vm.saveChangesAndExit(onExit)
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            showExitDialog = false
                            vm.discardAndExit(onExit)
                        },
                    ) { Text("不保存") }
                    TextButton(onClick = { showExitDialog = false }) { Text("取消") }
                }
            },
        )
    }

    val blockToDelete = pendingBlockDeleteId?.let { id -> state.blocks.firstOrNull { it.id == id } }
    if (blockToDelete != null) {
        val message = when (blockToDelete.type) {
            BlockType.TEXT.name -> "确定删除这个文本块吗？"
            BlockType.TODO.name -> "确定删除这个待办项吗？"
            BlockType.IMAGE.name -> "确定删除这张图片吗？对应的应用内副本与缩略图将被清理。"
            else -> "确定删除这个内容块吗？"
        }
        AlertDialog(
            onDismissRequest = { pendingBlockDeleteId = null },
            title = { Text("删除内容块") },
            text = { Text(message) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingBlockDeleteId = null
                        vm.deleteBlock(blockToDelete.id)
                    },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingBlockDeleteId = null }) { Text("取消") }
            },
        )
    }

    if (showDeleteNoteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteNoteDialog = false },
            title = { Text("移入回收站？") },
            text = { Text("确定删除这条备忘录吗？删除后可在回收站恢复。未保存的修改将被丢弃。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteNoteDialog = false
                        vm.moveCurrentToTrash(onExit)
                    },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteNoteDialog = false }) { Text("取消") }
            },
        )
    }

    val imageToView = viewerImage
    if (imageToView != null) {
        ImageViewerDialog(
            originalFile = repo.originalFile(imageToView),
            onDismiss = { viewerImage = null },
        )
    }
}

@Composable
private fun DeadlineRows(
    deadline: com.starnote.app.model.DeadlineFields,
    onPickDate: () -> Unit,
    onPickTime: () -> Unit,
    onClearDate: () -> Unit,
    onClearTime: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text("日期", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(48.dp))
        val date = deadline.deadlineDate
        if (date != null) {
            Text(
                text = LocalClock.formatDate(date),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f).clickable(onClick = onPickDate),
            )
            IconButton(onClick = onClearDate) {
                Icon(Icons.Filled.Close, contentDescription = "清除日期")
            }
        } else {
            TextButton(onClick = onPickDate) { Text("选择日期") }
            Spacer(Modifier.weight(1f))
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text("时间", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(48.dp))
        val time = deadline.deadlineTime
        if (time != null) {
            Text(
                text = LocalClock.formatTime(time),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f).clickable(onClick = onPickTime),
            )
            IconButton(onClick = onClearTime) {
                Icon(Icons.Filled.Close, contentDescription = "清除时间")
            }
        } else {
            TextButton(onClick = onPickTime) { Text("选择时间") }
            Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun EditorToolbar(
    importing: Int,
    onText: () -> Unit,
    onTodo: () -> Unit,
    onPickImages: () -> Unit,
    onTakePhoto: () -> Unit,
) {
    Surface(tonalElevation = 3.dp, shadowElevation = 4.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.navigationBars.union(WindowInsets.ime).only(WindowInsetsSides.Bottom)
                )
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onText, enabled = importing == 0) { Text("文本") }
            TextButton(onClick = onTodo, enabled = importing == 0) { Text("待办") }
            TextButton(onClick = onPickImages, enabled = importing == 0) { Text("相册") }
            TextButton(onClick = onTakePhoto, enabled = importing == 0) { Text("拍照") }
        }
    }
}

@Composable
private fun TextBlockItem(
    block: BlockEntity,
    vm: EditorViewModel,
    focusRequester: FocusRequester,
    onRequestDelete: () -> Unit,
) {
    val initialCursor = remember(block.id) {
        (vm.cursorPosition(block.id) ?: block.text.length).coerceIn(0, block.text.length)
    }
    var value by remember(block.id) {
        mutableStateOf(TextFieldValue(block.text, TextRange(initialCursor)))
    }
    LaunchedEffect(block.text) {
        if (value.text != block.text) {
            value = TextFieldValue(block.text, TextRange(block.text.length))
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top,
    ) {
        BasicTextField(
            value = value,
            onValueChange = { new ->
                value = new
                vm.onCursorChanged(block.id, new.selection.start)
                vm.updateBlockText(block.id, new.text)
            },
            modifier = Modifier
                .weight(1f)
                .focusRequester(focusRequester)
                .onFocusChanged { vm.onBlockFocusChanged(block.id, it.isFocused) },
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            decorationBox = { innerTextField ->
                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    if (value.text.isEmpty()) {
                        Text(
                            text = "输入正文（回车换行）",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    innerTextField()
                }
            },
        )
        IconButton(onClick = onRequestDelete) {
            Icon(Icons.Filled.Delete, contentDescription = "删除文本块")
        }
    }
}

@Composable
private fun TodoBlockItem(
    block: BlockEntity,
    vm: EditorViewModel,
    focusRequester: FocusRequester,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val initialCursor = remember(block.id) {
        (vm.cursorPosition(block.id) ?: block.text.length).coerceIn(0, block.text.length)
    }
    var value by remember(block.id) {
        mutableStateOf(TextFieldValue(block.text, TextRange(initialCursor)))
    }
    LaunchedEffect(block.text) {
        if (value.text != block.text) {
            value = TextFieldValue(block.text, TextRange(block.text.length))
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = block.checked,
            onCheckedChange = { vm.toggleTodo(block.id) },
        )
        BasicTextField(
            value = value,
            onValueChange = { new ->
                val newlineIndex = new.text.indexOf('\n')
                if (newlineIndex >= 0) {
                    // 回车位置后的内容成为下一条待办；若输入法带入了多个字符也按换行拆分。
                    val before = new.text.substring(0, newlineIndex)
                    value = TextFieldValue(before, TextRange(before.length))
                    vm.splitTodoWithText(
                        blockId = block.id,
                        before = before,
                        after = new.text.substring(newlineIndex + 1),
                    )
                } else {
                    value = new
                    vm.onCursorChanged(block.id, new.selection.start)
                    vm.updateBlockText(block.id, new.text)
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(
                onNext = {
                    vm.splitTodoAt(block.id, value.selection.start.coerceIn(0, value.text.length))
                }
            ),
            modifier = Modifier
                .weight(1f)
                .focusRequester(focusRequester)
                .onFocusChanged { vm.onBlockFocusChanged(block.id, it.isFocused) }
                .onPreviewKeyEvent { event ->
                    if ((event.key == Key.Enter || event.key == Key.NumPadEnter) &&
                        event.type == KeyEventType.KeyDown
                    ) {
                        vm.splitTodoAt(block.id, value.selection.start.coerceIn(0, value.text.length))
                        true
                    } else {
                        false
                    }
                },
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            decorationBox = { innerTextField ->
                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    if (value.text.isEmpty()) {
                        Text(
                            text = "待办事项（回车新增下一条）",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    innerTextField()
                }
            },
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            TodoMoveButton(up = true, enabled = canMoveUp, onClick = onMoveUp)
            TodoMoveButton(up = false, enabled = canMoveDown, onClick = onMoveDown)
        }
        IconButton(onClick = onRequestDelete) {
            Icon(Icons.Filled.Close, contentDescription = "删除待办项")
        }
    }
}

@Composable
private fun TodoMoveButton(up: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val tint = if (enabled) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
    }
    Box(
        modifier = Modifier
            .clickable(enabled = enabled, onClick = onClick)
            .padding(4.dp),
    ) {
        Icon(
            imageVector = if (up) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
            contentDescription = if (up) "上移待办项" else "下移待办项",
            tint = tint,
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
private fun ImageBlockItem(
    block: BlockEntity,
    image: ImageEntity?,
    repo: NoteRepository,
    onOpen: (ImageEntity) -> Unit,
    onDelete: () -> Unit,
) {
    if (image == null) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "图片不可用",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDelete) {
                Icon(Icons.Filled.Delete, contentDescription = "删除图片块")
            }
        }
        return
    }
    val ratio = (image.width.toFloat() / image.height.toFloat()).coerceIn(0.55f, 2.2f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        AsyncImage(
            model = repo.thumbFile(image),
            contentDescription = "正文图片，点击全屏查看",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(ratio)
                .clickable { onOpen(image) },
        )
        IconButton(
            onClick = onDelete,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .background(Color.Black.copy(alpha = 0.45f), CircleShape),
        ) {
            Icon(Icons.Filled.Close, contentDescription = "删除图片块", tint = Color.White)
        }
    }
}

private fun showDatePicker(context: Context, currentEpochDay: Long?, onPicked: (Long) -> Unit) {
    val initial = currentEpochDay?.let { LocalDate.ofEpochDay(it) } ?: LocalDate.now()
    DatePickerDialog(
        context,
        { _, year, month, dayOfMonth ->
            onPicked(LocalDate.of(year, month + 1, dayOfMonth).toEpochDay())
        },
        initial.year,
        initial.monthValue - 1,
        initial.dayOfMonth,
    ).show()
}

private fun showTimePicker(context: Context, currentMinute: Int?, onPicked: (Int) -> Unit) {
    val now = LocalTime.now()
    val hour = currentMinute?.let { it / 60 } ?: now.hour
    val minute = currentMinute?.let { it % 60 } ?: now.minute
    TimePickerDialog(
        context,
        { _, hourOfDay, minuteOfHour -> onPicked(hourOfDay * 60 + minuteOfHour) },
        hour,
        minute,
        true,
    ).show()
}
