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
    /** 正式条目是否存在尚未保存的修改（草稿模式下由 isDraft 表示未保存状态）。 */
    val dirty: Boolean = false,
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
    private var contentRevision = 0L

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
        if (!note.isDraft) {
            val draft = repo.getEditDraft(noteId)
            if (draft != null) {
                // 进程中断前对正式条目的未保存修改：从草稿表恢复，继续编辑。
                val draftBlocks = repo.getEditDraftBlocks(noteId).map { block ->
                    BlockEntity(
                        id = block.id,
                        noteId = noteId,
                        type = block.type,
                        position = block.position,
                        text = block.text,
                        checked = block.checked,
                        imageId = block.imageId,
                    )
                }
                val draftImages = repo.getEditDraftImages(noteId).map { image ->
                    ImageEntity(
                        id = image.id,
                        noteId = noteId,
                        originalFile = image.originalFile,
                        thumbFile = image.thumbFile,
                        mime = image.mime,
                        width = image.width,
                        height = image.height,
                        addedAt = image.addedAt,
                    )
                }.associateBy { it.id }
                state = EditorUiState(
                    loading = false,
                    noteId = note.id,
                    title = draft.title,
                    stars = draft.stars,
                    status = runCatching { NoteStatus.valueOf(draft.status) }.getOrDefault(NoteStatus.TODO),
                    deadline = DeadlineFields(
                        deadlineDate = draft.deadlineDate,
                        deadlineTime = draft.deadlineTime,
                        deadlineResolvedDate = draft.deadlineResolvedDate,
                    ),
                    createdAt = note.createdAt,
                    updatedAt = note.updatedAt,
                    blocks = draftBlocks,
                    images = draftImages,
                    isDraft = false,
                    dirty = true,
                )
                return
            }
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
     * - 未保存状态视为草稿：新建草稿（isDraft=true）每次实际改动自动落库为草稿；
     * - 正式条目（isDraft=false）的修改自动持久化为编辑草稿（独立草稿表），直到点击“保存”才写入正式条目；
     * - 新建页首次产生可保存内容时记录创建时间与最后修改时间（同一时刻），生成 noteId 并持久化草稿；
     * - 仅增加临时空文本块等不算实际修改的操作传入 updateTime=false。
     */
    private fun edit(updateTime: Boolean = true, transform: (EditorUiState) -> EditorUiState) {
        if (closed || state.loading) return
        val current = state
        var next = transform(current)
        val wasPersisted = current.createdAt != null
        val persistable = hasPersistableContent(next)
        if (!wasPersisted && !persistable) {
            // 仍可能只是临时结构（空文本块/纯空白），保留在内存，不建记录。
            state = next.copy(dirty = current.dirty)
            return
        }
        val now = LocalClock.nowSeconds()
        val newId = current.noteId ?: UUID.randomUUID().toString()
        val changed = updateTime || (!wasPersisted && persistable)
        next = next.copy(
            noteId = newId,
            createdAt = current.createdAt ?: now,
            updatedAt = when {
                !wasPersisted -> now
                updateTime && next.isDraft -> now
                else -> current.updatedAt ?: now
            },
            dirty = current.dirty || changed,
        )
        state = next
        if (changed) contentRevision += 1
        // 新建草稿自动落库；已有条目的修改自动写入编辑草稿表；正式条目等待“保存”按钮才提交。
        if (next.isDraft && changed && next.noteId != null && next.createdAt != null) {
            schedulePersist()
        } else if (!next.isDraft && changed && next.noteId != null && next.createdAt != null) {
            scheduleEditDraftPersist()
        }
    }

    private fun schedulePersist() {
        viewModelScope.launch {
            saveMutex.withLock {
                if (closed) return@withLock
                val s = state
                if (!s.isDraft || s.noteId == null || s.createdAt == null) return@withLock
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

    /** 把已有正式条目的未保存修改写入独立编辑草稿表（不改动正式条目）。 */
    private fun scheduleEditDraftPersist() {
        viewModelScope.launch {
            saveMutex.withLock {
                if (closed) return@withLock
                val s = state
                if (s.isDraft || !s.dirty || s.noteId == null || s.createdAt == null) return@withLock
                persistEditDraftLocked(s)
            }
        }
    }

    private suspend fun persistEditDraftLocked(s: EditorUiState) {
        val id = s.noteId ?: return
        repo.saveEditDraft(
            baseNoteId = id,
            title = s.title,
            stars = s.stars,
            status = s.status,
            deadline = s.deadline,
            blocks = s.blocks.filterNot { isBlankTextBlock(it) },
            images = s.images.values.toList(),
            savedAt = LocalClock.nowSeconds(),
        )
    }

    // ---------- 保存、退出、删除 ----------

    /** 是否处于“未保存的草稿”状态：新建草稿或正式条目有未保存修改。 */
    fun hasPendingChanges(): Boolean {
        val s = state
        if (s.loading) return false
        if (s.noteId == null || s.createdAt == null) return false
        return s.dirty || s.isDraft
    }

    /** 保存按钮是否可用。 */
    fun canSave(): Boolean {
        val s = state
        if (s.loading || s.importing > 0) return false
        if (s.noteId == null || s.createdAt == null) return false
        return s.dirty || s.isDraft
    }

    fun saveChanges() = saveChangesInternal(null)

    fun saveChangesAndExit(onExit: () -> Unit) = saveChangesInternal(onExit)

    /**
     * 点击“保存”：把当前编辑一次性写入正式条目（新草稿在此正式化），并更新最后修改时间。
     * 保存过程中若用户继续编辑，则保留这些新修改并继续保持未保存状态。
     */
    private fun saveChangesInternal(onExit: (() -> Unit)?) {
        viewModelScope.launch {
            var shouldExit = false
            saveMutex.withLock {
                if (closed) return@withLock
                val before = state
                if (before.loading) {
                    if (onExit != null) {
                        closed = true
                        shouldExit = true
                    }
                    return@withLock
                }
                val isEmptyDraft = before.isDraft && isInitialDraft(
                    before.title, before.stars, before.status, before.deadline, before.blocks,
                )
                if (before.noteId != null && before.createdAt != null && isEmptyDraft) {
                    // 曾输入后全部清空到初始状态的新建草稿：按规则丢弃，不产生空记录。
                    repo.deleteNoteCompletely(before.noteId)
                    for (image in before.images.values) {
                        if (repo.getImage(image.id) == null) repo.discardImportedImage(image)
                    }
                    state = EditorUiState(loading = false)
                    _messages.tryEmit("空白内容未保存")
                } else if (before.noteId == null || before.createdAt == null) {
                    if (onExit == null) _messages.tryEmit("没有可保存的内容")
                } else if (!before.dirty && !before.isDraft) {
                    if (onExit == null) _messages.tryEmit("没有需要保存的更改")
                } else {
                    val revBefore = contentRevision
                    val now = LocalClock.nowSeconds()
                    val cleanedBlocks = before.blocks.filterNot { isBlankTextBlock(it) }
                    val toSave = before.copy(blocks = cleanedBlocks, updatedAt = now)
                    persistSnapshotLocked(toSave, formalize = before.isDraft)
                    // 正式条目已写入，草稿中的图片与正文已合并进正式条目，清理草稿记录即可。
                    if (before.noteId != null) repo.clearEditDraft(before.noteId)
                    val editedDuringSave = contentRevision != revBefore
                    val latest = state
                    state = if (!editedDuringSave) {
                        latest.copy(
                            blocks = latest.blocks.filterNot { isBlankTextBlock(it) },
                            updatedAt = now,
                            isDraft = false,
                            dirty = false,
                        )
                    } else {
                        // 保存期间还有更新的编辑：本次已保存旧快照，新编辑仍保持未保存。
                        latest.copy(updatedAt = now, isDraft = false, dirty = true)
                    }
                    if (editedDuringSave) {
                        // 保存期间产生的新编辑继续写入独立草稿，避免进程中断时丢失。
                        scheduleEditDraftPersist()
                    }
                    _messages.tryEmit("已保存")
                }
                if (onExit != null) {
                    closed = true
                    shouldExit = true
                }
            }
            if (shouldExit && onExit != null) {
                withContext(Dispatchers.Main) { onExit() }
            }
        }
    }

    /**
     * 返回时选择“不保存”：
     * - 新建草稿彻底丢弃（含图片）；
     * - 正式条目丢弃未保存的编辑草稿，并清理本次新导入但尚未入库的图片文件。
     */
    fun discardAndExit(onExit: () -> Unit) {
        viewModelScope.launch {
            var shouldExit = false
            saveMutex.withLock {
                if (closed) return@withLock
                val s = state
                if (s.isDraft && s.noteId != null && s.createdAt != null) {
                    repo.deleteNoteCompletely(s.noteId)
                } else if (!s.isDraft && s.noteId != null) {
                    repo.deleteEditDraft(s.noteId)
                }
                for (image in s.images.values) {
                    if (repo.getImage(image.id) == null) {
                        repo.discardImportedImage(image)
                    }
                }
                closed = true
                shouldExit = true
            }
            if (shouldExit) {
                withContext(Dispatchers.Main) { onExit() }
            }
        }
    }

    /** 详情页“删除备忘录”：移入回收站（未保存修改不写入，随页面一起丢弃）；回收站中保留已保存的图片。 */
    fun moveCurrentToTrash(onDone: () -> Unit) {
        viewModelScope.launch {
            var shouldExit = false
            saveMutex.withLock {
                if (closed) return@withLock
                val s = state
                if (s.noteId != null && s.createdAt != null) {
                    if (s.isDraft) {
                        repo.deleteNoteCompletely(s.noteId)
                    } else {
                        repo.deleteEditDraft(s.noteId)
                        repo.moveToTrash(s.noteId)
                    }
                }
                // 清理本次新导入但尚未入库的图片文件。
                for (image in s.images.values) {
                    if (repo.getImage(image.id) == null) {
                        repo.discardImportedImage(image)
                    }
                }
                closed = true
                shouldExit = true
            }
            if (shouldExit) {
                withContext(Dispatchers.Main) { onDone() }
            }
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

    /** 新建块时预设的光标位置（仅内存）；没有预设时返回 null，由界面放在文本末尾。 */
    fun cursorPosition(blockId: String): Int? = cursorByBlock[blockId]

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

    /**
     * 待办项内回车：以光标为界拆分，光标后的内容成为下一条新的待办项并聚焦（光标位于新待办开头）。
     * 若光标在末尾，则新待办为空。
     */
    fun splitTodoAt(blockId: String, offset: Int) {
        val block = state.blocks.firstOrNull { it.id == blockId } ?: return
        if (block.type != BlockType.TODO.name) return
        val off = offset.coerceIn(0, block.text.length)
        splitTodoWithText(blockId, block.text.substring(0, off), block.text.substring(off))
    }

    /** 待办项内回车（由输入法直接带入换行文本时使用）：显式提供换行前后文本。 */
    fun splitTodoWithText(blockId: String, before: String, after: String) {
        val s = state
        val index = s.blocks.indexOfFirst { it.id == blockId }
        if (index < 0 || s.blocks[index].type != BlockType.TODO.name) return
        val old = s.blocks[index]
        val newId = UUID.randomUUID().toString()
        val updated = s.blocks.toMutableList()
        updated[index] = old.copy(text = before)
        updated.add(
            index + 1,
            BlockEntity(
                id = newId,
                noteId = s.noteId ?: "",
                type = BlockType.TODO.name,
                position = 0,
                text = after,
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

    /**
     * 调整待办项块在正文中的顺序：与相邻内容块交换位置（上移 delta=-1，下移 delta=+1）。
     * 属于正文实际修改，会刷新最后修改时间 / 标记未保存。
     */
    fun moveTodoBlock(blockId: String, delta: Int) {
        if (delta == 0) return
        val s = state
        val index = s.blocks.indexOfFirst { it.id == blockId }
        if (index < 0) return
        if (s.blocks[index].type != BlockType.TODO.name) return
        val target = index + delta
        if (target !in s.blocks.indices) return
        val updated = s.blocks.toMutableList()
        val moved = updated.removeAt(index)
        updated.add(target, moved)
        edit(updateTime = true) { it.copy(blocks = updated) }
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
            var afterTextBlockId: String? = null
            val anchorSnapshot = anchor?.blockId?.let { id -> state.blocks.firstOrNull { it.id == id } }
            val anchorIsText = anchorSnapshot?.type == BlockType.TEXT.name && anchor?.offset != null
            val anchorOffset = anchor?.offset?.coerceIn(0, anchorSnapshot?.text?.length ?: 0) ?: 0
            val hasTrailingText = anchorIsText && anchorSnapshot != null && anchorOffset < anchorSnapshot.text.length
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
                        if (anchorIsText && hasTrailingText && afterTextBlockId == null) {
                            val s = state
                            val imgIndex = s.blocks.indexOfFirst { it.id == blockId }
                            val next = s.blocks.getOrNull(imgIndex + 1)
                            if (next?.type == BlockType.TEXT.name) afterTextBlockId = next.id
                        }
                        previousImageBlockId = blockId
                    } else {
                        failed += 1
                    }
                }
                if (!closed && previousImageBlockId != null) {
                    if (anchorIsText) {
                        // 在文本中插入图片后，把光标移到图片之后（原光标后的文本前）；
                        // 若光标原本在文本末尾，则图片后新建一个临时空文本块并聚焦，
                        // 使用户继续输入或从工具栏插入新模块时，内容都接在图片之后。
                        val trailingId = afterTextBlockId
                        if (trailingId != null) {
                            focusedBlockId = trailingId
                            cursorByBlock[trailingId] = 0
                            requestFocus(trailingId)
                        } else {
                            val s = state
                            val imgIndex = s.blocks.indexOfFirst { it.id == previousImageBlockId }
                            if (imgIndex >= 0) {
                                val newTextId = UUID.randomUUID().toString()
                                val newText = BlockEntity(
                                    id = newTextId,
                                    noteId = s.noteId ?: "",
                                    type = BlockType.TEXT.name,
                                    position = 0,
                                    text = "",
                                )
                                val insertAt = (imgIndex + 1).coerceAtMost(s.blocks.size)
                                edit(updateTime = false) { st ->
                                    val list = st.blocks.toMutableList()
                                    list.add(insertAt.coerceAtMost(list.size), newText)
                                    st.copy(blocks = list)
                                }
                                focusedBlockId = newTextId
                                cursorByBlock[newTextId] = 0
                                requestFocus(newTextId)
                            }
                        }
                    } else {
                        // 焦点原本不在文本块（或在待办/图片后）：后续工具栏插入以最后一张图片为基准。
                        focusedBlockId = previousImageBlockId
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
