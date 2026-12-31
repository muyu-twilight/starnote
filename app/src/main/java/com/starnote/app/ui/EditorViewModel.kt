package com.starnote.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.starnote.app.data.BlockEntity
import com.starnote.app.data.ImageEntity
import com.starnote.app.data.ImageSource
import com.starnote.app.data.NoteRepository
import com.starnote.app.domain.isBlankTextBlock
import com.starnote.app.domain.isInitialDraft
import com.starnote.app.model.BlockType
import com.starnote.app.model.DeadlineFields
import com.starnote.app.model.LocalClock
import com.starnote.app.model.NoteStatus
import com.starnote.app.model.resolveOnlyTimeDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class FocusRequest(val blockId: String, val token: Long)

/** 图片在正文中的插入位置：块 id；若该块为普通文本块，offset 表示光标偏移。null 表示追加到末尾。 */
data class InsertAnchor(val blockId: String?, val offset: Int?)

data class EditorUiState(
    val loading: Boolean = true,
    val noteId: String? = null,
    val title: String = "",
    val stars: Int = 0,
    val status: NoteStatus = NoteStatus.TODO,
    val deadline: DeadlineFields = DeadlineFields(),
    val createdAt: Long? = null,
    val updatedAt: Long? = null,
    val blocks: List<BlockEntity> = emptyList(),
    val images: Map<String, ImageEntity> = emptyMap(),
    val isDraft: Boolean = true,
    val importing: Int = 0,
    val focusRequest: FocusRequest? = null,
)

class EditorViewModel(
    private val repo: NoteRepository,
    private val initialNoteId: String?,
) : ViewModel() {

    var state by mutableStateOf(EditorUiState(loading = initialNoteId != null))
        private set

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages

    private val saveMutex = Mutex()
    private var closed = false

    /** 当前焦点所在的内容块（不持久化）。 */
    var focusedBlockId: String? = null
        private set

    /** 文本块光标位置（selection.start），仅内存。 */
    private val cursorByBlock = mutableMapOf<String, Int>()

    private var focusToken = 0L

    init {
        if (initialNoteId != null) {
            viewModelScope.launch { load(initialNoteId) }
        }
    }

    private suspend fun load(noteId: String) {
        val note = repo.getNote(noteId)
        if (note == null || note.deletedAt != null) {
            state = EditorUiState(loading = false)
            _messages.tryEmit("备忘录不存在或已被删除")
            return
        }
        val blocks = repo.getBlocks(noteId)
        val images = repo.getImages(noteId).associateBy { it.id }
        state = EditorUiState(
            loading = false,
            noteId = note.id,
            title = note.title,
            stars = note.stars,
            status = runCatching { NoteStatus.valueOf(note.status) }.getOrDefault(NoteStatus.TODO),
            deadline = note.deadlineFields(),
            createdAt = note.createdAt,
            updatedAt = note.updatedAt,
            blocks = blocks,
            images = images,
            isDraft = note.isDraft,
        )
    }

    private fun hasPersistableContent(s: EditorUiState): Boolean =
        !isInitialDraft(s.title, s.stars, s.status, s.deadline, s.blocks)

    /**
     * 所有“实际修改”的统一入口：
     * - 新建页首次产生可保存内容时记录创建时间与最后修改时间（同一时刻），生成 noteId 并持久化草稿；
     * - 之后 updateTime=true 的操作刷新最后修改时间；
     * - 仅增加临时空文本块等不算实际修改的操作传入 updateTime=false。
     */
    private fun edit(updateTime: Boolean = true, transform: (EditorUiState) -> EditorUiState) {
        if (closed || state.loading) return
        val current = state
        var next = transform(current)
        val wasPersisted = current.createdAt != null
        if (!wasPersisted && !hasPersistableContent(next)) {
            // 仍可能只是临时结构（空文本块/纯空白），保留在内存，不建记录。
            state = next
            return
        }
        val now = LocalClock.nowSeconds()
        val newId = current.noteId ?: UUID.randomUUID().toString()
        next = next.copy(
            noteId = newId,
            createdAt = current.createdAt ?: now,
            updatedAt = if (!wasPersisted) now else if (updateTime) now else current.updatedAt ?: now,
        )
        state = next
        schedulePersist()
    }

    private fun schedulePersist() {
        viewModelScope.launch {
            saveMutex.withLock {
                if (closed) return@withLock
                val s = state
                persistSnapshotLocked(s, formalize = false)
            }
        }
    }

    private suspend fun persistSnapshotLocked(s: EditorUiState, formalize: Boolean) {
        val id = s.noteId ?: return
        val created = s.createdAt ?: return
        repo.saveEditorNote(
            noteId = id,
            title = s.title,
            stars = s.stars,
            status = s.status,
            createdAt = created,
            updatedAt = s.updatedAt ?: created,
            deadline = s.deadline,
            // 临时空普通文本块只保留在内存中编辑，不落库；离开页面时的清理逻辑仍会处理它们。
            blocks = s.blocks.filterNot { isBlankTextBlock(it) },
            images = s.images.values.toList(),
            isDraft = s.isDraft,
            formalize = formalize,
        )
    }

    // ---------- 退出、删除 ----------

    /** 离开编辑页：清理空白文本块；新建草稿若仍为初始状态则丢弃；否则保存/正式化。 */
    fun finishEditing(onDone: () -> Unit) {
        viewModelScope.launch {
            saveMutex.withLock {
                if (closed) return@withLock
                val before = state
                val cleanedBlocks = before.blocks.filterNot { isBlankTextBlock(it) }
                val s = if (cleanedBlocks.size != before.blocks.size) {
                    before.copy(blocks = cleanedBlocks).also { state = it }
                } else {
                    before
                }
                if (s.noteId == null || s.createdAt == null) {
                    // 没有任何持久化记录（例如只添加过临时空文本块）。
                    closed = true
                } else if (s.isDraft && isInitialDraft(s.title, s.stars, s.status, s.deadline, s.blocks)) {
                    repo.deleteNoteCompletely(s.noteId)
                    closed = true
                } else {
                    persistSnapshotLocked(s, formalize = s.isDraft)
                    closed = true
                }
            }
            withContext(Dispatchers.Main) { onDone() }
        }
    }

    /** 已有正式条目的详情页删除：先冲刷最新编辑，再移入回收站；不更新最后修改时间。 */
    fun moveCurrentToTrash(onDone: () -> Unit) {
        viewModelScope.launch {
            saveMutex.withLock {
                if (closed) return@withLock
                val s = state
                if (s.noteId != null && s.createdAt != null) {
                    if (s.isDraft) {
                        repo.deleteNoteCompletely(s.noteId)
                    } else {
                        // 清理临时空文本块并保存最新内容后再移入回收站。
                        val cleaned = s.blocks.filterNot { isBlankTextBlock(it) }
                        val cleanState = if (cleaned.size != s.blocks.size) s.copy(blocks = cleaned) else s
                        persistSnapshotLocked(cleanState, formalize = false)
                        repo.moveToTrash(s.noteId)
                    }
                }
                closed = true
            }
            withContext(Dispatchers.Main) { onDone() }
        }
    }

    // ---------- 字段编辑 ----------

    fun setTitle(value: String) {
        val cleaned = value.replace("\r", "").replace("\n", "")
        if (cleaned == state.title) return
        edit { it.copy(title = cleaned) }
    }

    fun setStars(value: Int) {
        val v = value.coerceIn(0, 5)
        if (v == state.stars) return
        edit { it.copy(stars = v) }
    }

    fun clearStars() {
        if (state.stars == 0) return
        edit { it.copy(stars = 0) }
    }

    fun setStatus(value: NoteStatus) {
        if (value == state.status) return
        edit { it.copy(status = value) }
    }

    /** 通过日期选择器确认修改日期。值未变则不算实际修改。 */
    fun setDeadlineDate(epochDay: Long) {
        if (state.deadline.deadlineDate == epochDay) return
        edit {
            it.copy(deadline = DeadlineFields(deadlineDate = epochDay, deadlineTime = it.deadline.deadlineTime, deadlineResolvedDate = null))
        }
    }

    /** 清空日期；若原本为仅时间则不成立（原日期为空时无操作）。清空后按剩余项处理并重新解析仅时间。 */
    fun clearDeadlineDate() {
        val current = state.deadline
        if (current.deadlineDate == null) return
        val time = current.deadlineTime
        edit {
            val resolved = if (time != null) resolveOnlyTimeDate(time, LocalClock.now()) else null
            it.copy(deadline = DeadlineFields(deadlineDate = null, deadlineTime = time, deadlineResolvedDate = resolved))
        }
    }

    /** 通过时间选择器确认修改时分；值未变则不算实际修改。仅时间时在保存这一刻解析今天/明天。 */
    fun setDeadlineTime(minuteOfDay: Int) {
        if (state.deadline.deadlineTime == minuteOfDay) return
        edit {
            val date = it.deadline.deadlineDate
            val resolved = if (date == null) resolveOnlyTimeDate(minuteOfDay, LocalClock.now()) else null
            it.copy(deadline = DeadlineFields(deadlineDate = date, deadlineTime = minuteOfDay, deadlineResolvedDate = resolved))
        }
    }

    fun clearDeadlineTime() {
        if (state.deadline.deadlineTime == null) return
        edit {
            it.copy(deadline = DeadlineFields(deadlineDate = it.deadline.deadlineDate, deadlineTime = null, deadlineResolvedDate = null))
        }
    }

    // ---------- 内容块 ----------

    fun onBlockFocusChanged(blockId: String, focused: Boolean) {
        if (focused) {
            focusedBlockId = blockId
        } else if (focusedBlockId == blockId) {
            focusedBlockId = null
        }
    }

    fun onCursorChanged(blockId: String, offset: Int) {
        cursorByBlock[blockId] = offset
    }

    fun consumeFocusRequest(token: Long) {
        if (state.focusRequest?.token == token) {
            state = state.copy(focusRequest = null)
        }
    }

    private fun requestFocus(blockId: String) {
        focusToken += 1
        state = state.copy(focusRequest = FocusRequest(blockId, focusToken))
    }

    private fun newBlock(type: BlockType, text: String = ""): BlockEntity = BlockEntity(
        id = UUID.randomUUID().toString(),
        noteId = state.noteId ?: "",
        type = type.name,
        position = 0,
        text = text,
    )

    fun updateBlockText(blockId: String, text: String) {
        val block = state.blocks.firstOrNull { it.id == blockId } ?: return
        if (block.text == text) return
        cursorByBlock[blockId] = cursorByBlock[blockId]?.coerceAtMost(text.length) ?: text.length
        edit {
            it.copy(blocks = it.blocks.map { b -> if (b.id == blockId) b.copy(text = text) else b })
        }
    }

    fun toggleTodo(blockId: String) {
        val block = state.blocks.firstOrNull { it.id == blockId } ?: return
        if (block.type != BlockType.TODO.name) return
        edit {
            it.copy(blocks = it.blocks.map { b -> if (b.id == blockId) b.copy(checked = !b.checked) else b })
        }
    }

    /** 待办项内回车：在当前待办之后新增下一条空白待办并聚焦。 */
    fun addTodoAfter(blockId: String) {
        val s = state
        val index = s.blocks.indexOfFirst { it.id == blockId }
        val newId = UUID.randomUUID().toString()
        val updated = s.blocks.toMutableList()
        val insertAt = if (index >= 0) index + 1 else updated.size
        updated.add(
            insertAt,
            BlockEntity(
                id = newId,
                noteId = s.noteId ?: "",
                type = BlockType.TODO.name,
                position = 0,
                text = "",
                checked = false,
            )
        )
        edit(updateTime = true) { it.copy(blocks = updated) }
        focusedBlockId = newId
        cursorByBlock[newId] = 0
        requestFocus(newId)
    }

    /** 工具栏插入文本块：在当前光标处插入；光标位于普通文本块则拆分该块，其余情况插入到焦点块之后。 */
    fun insertTextBlock() = insertBlock(BlockType.TEXT)

    /** 工具栏插入待办项块：规则同上；新增待办属于有效内容，会刷新最后修改时间。 */
    fun insertTodoBlock() = insertBlock(BlockType.TODO)

    private fun insertBlock(type: BlockType) {
        if (closed || state.loading) return
        val s = state
        val focusedId = focusedBlockId
        val index = s.blocks.indexOfFirst { it.id == focusedId }
        val newId = UUID.randomUUID().toString()
        val newBlock = BlockEntity(
            id = newId,
            noteId = s.noteId ?: "",
            type = type.name,
            position = 0,
            text = "",
            checked = false,
        )
        val updated = s.blocks.toMutableList()
        if (index >= 0 && updated[index].type == BlockType.TEXT.name) {
            val anchor = updated[index]
            val offset = (cursorByBlock[anchor.id] ?: anchor.text.length).coerceIn(0, anchor.text.length)
            val before = anchor.text.substring(0, offset)
            val after = anchor.text.substring(offset)
            updated[index] = anchor.copy(text = before)
            val insertList = mutableListOf(newBlock)
            if (after.isNotEmpty()) {
                insertList += BlockEntity(
                    id = UUID.randomUUID().toString(),
                    noteId = s.noteId ?: "",
                    type = BlockType.TEXT.name,
                    position = 0,
                    text = after,
                )
            }
            updated.addAll(index + 1, insertList)
        } else {
            val insertAt = if (index >= 0) index + 1 else updated.size
            updated.add(insertAt, newBlock)
        }
        // 仅插入空文本块本身不算实际修改正文；插入待办项算。
        edit(updateTime = type == BlockType.TODO) { it.copy(blocks = updated) }
        focusedBlockId = newId
        cursorByBlock[newId] = 0
        requestFocus(newId)
    }

    fun deleteBlock(blockId: String) {
        val block = state.blocks.firstOrNull { it.id == blockId } ?: return
        val wasBlankText = isBlankTextBlock(block)
        edit(updateTime = !wasBlankText) {
            it.copy(
                blocks = it.blocks.filterNot { b -> b.id == blockId },
                images = if (block.imageId != null) it.images - block.imageId else it.images,
            )
        }
        if (focusedBlockId == blockId) focusedBlockId = null
        cursorByBlock.remove(blockId)
    }

    /** 记录点击相册/拍照时的光标位置，供异步返回后插入图片。 */
    fun captureInsertAnchor(): InsertAnchor? {
        val s = state
        val id = focusedBlockId ?: return null
        val block = s.blocks.firstOrNull { it.id == id } ?: return null
        val offset = if (block.type == BlockType.TEXT.name) {
            (cursorByBlock[id] ?: block.text.length).coerceIn(0, block.text.length)
        } else {
            null
        }
        return InsertAnchor(block.id, offset)
    }

    /**
     * 异步导入一批图片（相册多选、拍照）。
     * 每成功一张就立即插入正文并持久化，避免导入期间返回或进程被杀导致已导入内容丢失；
     * 失败时明确提示；成功图片按选择顺序插入，原图复制、缩略图另存。
     */
    fun addImages(
        sources: List<ImageSource>,
        anchor: InsertAnchor?,
        cleanupAfter: List<File> = emptyList(),
    ) {
        if (sources.isEmpty()) {
            cleanupAfter.forEach { runCatching { it.delete() } }
            return
        }
        viewModelScope.launch {
            var failed = 0
            var previousImageBlockId: String? = null
            // 预分配 noteId，便于图片入库；若全部失败且未产生其它内容，不会留下记录。
            val noteId = state.noteId ?: UUID.randomUUID().toString().also { id ->
                state = state.copy(noteId = id)
            }
            state = state.copy(importing = state.importing + sources.size)
            try {
                for (source in sources) {
                    if (closed) break
                    val imageId = UUID.randomUUID().toString()
                    val result = repo.importImage(source, imageId, noteId)
                    state = state.copy(importing = (state.importing - 1).coerceAtLeast(0))
                    if (result.isSuccess) {
                        val image = result.getOrThrow()
                        if (closed) {
                            repo.discardImportedImage(image)
                            break
                        }
                        val blockId = UUID.randomUUID().toString()
                        val anchorForThis = previousImageBlockId?.let { InsertAnchor(it, null) } ?: anchor
                        edit(updateTime = true) { s ->
                            insertImagesIntoState(s, listOf(image to blockId), anchorForThis)
                        }
                        previousImageBlockId = blockId
                    } else {
                        failed += 1
                    }
                }
                if (!closed && failed > 0) {
                    _messages.tryEmit("有 $failed 张图片添加失败：文件无法读取、格式不支持或无法生成缩略图")
                }
            } finally {
                cleanupAfter.forEach { runCatching { it.delete() } }
            }
        }
    }

    private fun insertImagesIntoState(
        s: EditorUiState,
        added: List<Pair<ImageEntity, String>>,
        anchor: InsertAnchor?,
    ): EditorUiState {
        val blocks = s.blocks.toMutableList()
        val imageBlocks = added.map { (image, blockId) ->
            BlockEntity(
                id = blockId,
                noteId = s.noteId ?: "",
                type = BlockType.IMAGE.name,
                position = 0,
                imageId = image.id,
            )
        }
        val anchorIndex = anchor?.blockId?.let { id -> blocks.indexOfFirst { it.id == id } } ?: -1
        if (anchorIndex >= 0 && anchor != null) {
            val anchorBlock = blocks[anchorIndex]
            if (anchorBlock.type == BlockType.TEXT.name && anchor.offset != null) {
                val offset = anchor.offset.coerceIn(0, anchorBlock.text.length)
                val before = anchorBlock.text.substring(0, offset)
                val after = anchorBlock.text.substring(offset)
                blocks[anchorIndex] = anchorBlock.copy(text = before)
                val insertions = ArrayList<BlockEntity>()
                insertions += imageBlocks
                if (after.isNotEmpty()) {
                    insertions += BlockEntity(
                        id = UUID.randomUUID().toString(),
                        noteId = s.noteId ?: "",
                        type = BlockType.TEXT.name,
                        position = 0,
                        text = after,
                    )
                }
                blocks.addAll(anchorIndex + 1, insertions)
            } else {
                blocks.addAll(anchorIndex + 1, imageBlocks)
            }
        } else {
            blocks += imageBlocks
        }
        return s.copy(
            blocks = blocks,
            images = s.images + added.associate { (image, _) -> image.id to image },
        )
    }
}
