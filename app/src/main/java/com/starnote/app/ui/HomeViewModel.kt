package com.starnote.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.starnote.app.data.BlockEntity
import com.starnote.app.data.NoteEntity
import com.starnote.app.data.NoteRepository
import com.starnote.app.data.SortPreference
import com.starnote.app.domain.searchIsActive
import com.starnote.app.domain.visibleNotes
import com.starnote.app.model.NoteStatus
import com.starnote.app.model.SortMode
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class HomeViewModel(private val repo: NoteRepository) : ViewModel() {
    data class HomeData(
        val notes: List<NoteEntity> = emptyList(),
        val blocks: List<BlockEntity> = emptyList(),
    )

    data class DraftItem(
        val noteId: String,
        val title: String,
        val isNew: Boolean,
    )

    val data: StateFlow<HomeData> = combine(repo.observeNotes(), repo.observeBlocks()) { notes, blocks ->
        HomeData(notes, blocks)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeData())

    /** 首页草稿入口：未保存的新建草稿 + 已有条目的未保存修改草稿。 */
    val drafts: StateFlow<List<DraftItem>> = combine(
        repo.observeDraft(),
        repo.observeEditDrafts(),
    ) { newDraft, editDrafts ->
        buildList {
            if (newDraft != null) add(DraftItem(newDraft.id, newDraft.title, isNew = true))
            editDrafts.forEach { add(DraftItem(it.baseNoteId, it.title, isNew = false)) }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    var selectedStatus by mutableStateOf(NoteStatus.TODO)
        private set

    var searchQuery by mutableStateOf("")
        private set

    var searchVisible by mutableStateOf(false)
        private set

    var sortPrefs by mutableStateOf(
        NoteStatus.entries.associateWith { repo.sortPreferences.get(it) }
    )
        private set

    var trashReversed by mutableStateOf(repo.sortPreferences.trashReversed())
        private set

    /** 拖动期间覆盖显示顺序的条目 id 列表；为 null 表示按当前排序方式显示。 */
    var dragOrder by mutableStateOf<List<String>?>(null)
        private set

    private var dragStatus: NoteStatus? = null
    private var dragInitialOrder: List<String>? = null

    fun currentSort(status: NoteStatus = selectedStatus): SortPreference =
        sortPrefs[status] ?: SortPreference(SortMode.CUSTOM, false)

    fun selectStatus(status: NoteStatus) {
        if (selectedStatus == status) return
        dragOrder = null
        dragStatus = null
        dragInitialOrder = null
        selectedStatus = status
    }

    fun updateSearchVisible(visible: Boolean) {
        if (!visible) searchQuery = ""
        searchVisible = visible
        dragOrder = null
    }

    fun updateSearchQuery(query: String) {
        if (searchQuery != query) dragOrder = null
        searchQuery = query
    }

    /** 点击排序项：未选中则切换并采用默认方向；再次点击当前字段排序则反转主方向；自定义无方向。 */
    fun selectSort(mode: SortMode, status: NoteStatus = selectedStatus) {
        val current = currentSort(status)
        val next = when {
            mode == SortMode.CUSTOM -> SortPreference(SortMode.CUSTOM, false)
            current.mode == mode -> SortPreference(mode, !current.reversed)
            else -> SortPreference(mode, false)
        }
        if (next == current) return
        sortPrefs = sortPrefs + (status to next)
        repo.sortPreferences.set(status, next.mode, next.reversed)
        dragOrder = null
    }

    fun toggleTrashSort() {
        trashReversed = !trashReversed
        repo.sortPreferences.setTrashReversed(trashReversed)
    }

    /** 当前状态下按搜索与排序应显示的条目（拖动中采用拖动顺序）。 */
    fun displayedNotes(d: HomeData = data.value): List<NoteEntity> {
        val pref = currentSort()
        val sorted = visibleNotes(
            notes = d.notes,
            blocks = d.blocks,
            status = selectedStatus,
            mode = pref.mode,
            reversed = pref.reversed,
            query = searchQuery,
        )
        val order = dragOrder ?: return sorted
        val byId = sorted.associateBy { it.id }
        val ordered = order.mapNotNull { byId[it] }
        val remaining = sorted.filter { it.id !in order }
        return ordered + remaining
    }

    fun canDrag(): Boolean = !searchIsActive(searchQuery) && dragOrder == null

    fun startDrag(): Boolean {
        if (!canDrag()) return false
        val ids = displayedNotes().map { it.id }
        if (ids.isEmpty()) return false
        dragStatus = selectedStatus
        dragOrder = ids
        dragInitialOrder = ids
        return true
    }

    fun moveDrag(fromIndex: Int, toIndex: Int) {
        val list = dragOrder?.toMutableList() ?: return
        if (fromIndex !in list.indices || toIndex !in list.indices || fromIndex == toIndex) return
        val item = list.removeAt(fromIndex)
        list.add(toIndex, item)
        dragOrder = list
    }

    fun endDrag() {
        val order = dragOrder ?: return
        val status = dragStatus ?: selectedStatus
        val initial = dragInitialOrder
        dragStatus = null
        dragInitialOrder = null
        if (order == initial) {
            // 长按但未实际改变顺序：不固化、不切换排序方式、不写库。
            dragOrder = null
            return
        }
        viewModelScope.launch {
            if (order.isEmpty()) {
                dragOrder = null
                return@launch
            }
            // 固化当前完整显示顺序；不改最后修改时间。
            repo.applyCustomOrder(order)
            if (currentSort(status).mode != SortMode.CUSTOM) {
                val custom = SortPreference(SortMode.CUSTOM, false)
                sortPrefs = sortPrefs + (status to custom)
                repo.sortPreferences.set(status, custom.mode, custom.reversed)
            }
            // 等数据库新顺序反映到显示数据后再撤掉拖动覆盖，避免闪回旧顺序。
            withTimeoutOrNull(2_000) {
                data.first { d ->
                    val byId = d.notes.associateBy { it.id }
                    order.all { byId[it] != null } &&
                        order.zipWithNext().all { (a, b) ->
                            byId[a]!!.customOrder < byId[b]!!.customOrder
                        }
                }
            }
            dragOrder = null
        }
    }

    fun cancelDrag() {
        dragOrder = null
        dragStatus = null
        dragInitialOrder = null
    }

    fun moveToTrash(noteId: String) {
        viewModelScope.launch { repo.moveToTrash(noteId) }
    }

    fun restore(noteId: String) {
        viewModelScope.launch { repo.restoreFromTrash(noteId) }
    }

    fun permanentDelete(noteId: String) {
        viewModelScope.launch { repo.deleteNoteCompletely(noteId) }
    }

    fun emptyTrash() {
        viewModelScope.launch { repo.emptyTrash() }
    }
}
