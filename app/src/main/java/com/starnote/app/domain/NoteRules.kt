package com.starnote.app.domain

import com.starnote.app.data.BlockEntity
import com.starnote.app.data.NoteEntity
import com.starnote.app.model.BlockType
import com.starnote.app.model.DeadlineFields
import com.starnote.app.model.DeadlineKind
import com.starnote.app.model.NoteStatus
import com.starnote.app.model.SortMode
import java.time.LocalDateTime

/**
 * 纯排序/搜索/逾期规则，与 Android 界面无关，便于单元测试。
 *
 * [reversed] 表示“相对该排序方式默认方向的反向”：
 * - 紧急程度默认高星在前；反向后低星在前
 * - deadline 默认按内部有效到期时刻由早到晚；反向后由晚到早（无 deadline 永远在最后）
 * - 创建/最后修改时间默认新在前；反向后旧在前
 */

private fun effectiveOrMax(note: NoteEntity): LocalDateTime =
    note.deadlineFields().effectiveDeadline() ?: LocalDateTime.MAX

fun sortNotes(
    notes: List<NoteEntity>,
    mode: SortMode,
    reversed: Boolean,
): List<NoteEntity> {
    val comparator: Comparator<NoteEntity> = when (mode) {
        SortMode.CUSTOM -> compareBy<NoteEntity> { it.customOrder }

        SortMode.URGENCY -> {
            // 主键：星级；默认高→低，反向低→高。
            val primary: Comparator<NoteEntity> =
                if (reversed) compareBy { it.stars } else compareByDescending { it.stars }
            // 次级规则固定方向，不随主方向反转。
            primary
                .thenBy { if (it.deadlineFields().effectiveDeadline() != null) 0 else 1 }
                .thenBy { effectiveOrMax(it) }
                .thenBy { it.customOrder }
        }

        SortMode.DEADLINE -> Comparator { a, b ->
            // 自 v1.4 起：所有有 deadline 的条目统一按内部有效到期时刻（绝对本地时间）排序。
            // 仅日期按当天 23:59:59（即 23:59）参与比较；仅时间按保存时解析出的固定本地日期与时分。
            // 无 deadline 的条目始终排在最后；主方向只反转到期时刻。
            val ea = a.deadlineFields().effectiveDeadline()
            val eb = b.deadlineFields().effectiveDeadline()
            if (ea == null && eb == null) {
                val stars = b.stars.compareTo(a.stars)
                if (stars != 0) return@Comparator stars
                return@Comparator a.customOrder.compareTo(b.customOrder)
            }
            if (ea == null) return@Comparator 1
            if (eb == null) return@Comparator -1
            val c = if (reversed) eb.compareTo(ea) else ea.compareTo(eb)
            if (c != 0) return@Comparator c
            // 同一到期时刻按紧急程度高→低（固定），再按自定义顺序。
            val stars = b.stars.compareTo(a.stars)
            if (stars != 0) return@Comparator stars
            a.customOrder.compareTo(b.customOrder)
        }

        SortMode.CREATED -> {
            val primary: Comparator<NoteEntity> =
                if (reversed) compareBy { it.createdAt } else compareByDescending { it.createdAt }
            primary.thenBy { it.customOrder }
        }

        SortMode.UPDATED -> {
            val primary: Comparator<NoteEntity> =
                if (reversed) compareBy { it.updatedAt } else compareByDescending { it.updatedAt }
            primary.thenBy { it.customOrder }
        }
    }
    return notes.sortedWith(comparator)
}

/** 回收站只按删除时间排序：默认最近删除在前；反向后最早删除在前。同一删除秒内按进入回收站的操作先后（后进入在前）固定排列。 */
fun sortTrash(
    notes: List<NoteEntity>,
    reversed: Boolean,
): List<NoteEntity> {
    val comparator: Comparator<NoteEntity> = Comparator { a, b ->
        val ta = a.deletedAt ?: Long.MIN_VALUE
        val tb = b.deletedAt ?: Long.MIN_VALUE
        val primary = if (reversed) ta.compareTo(tb) else tb.compareTo(ta)
        if (primary != 0) return@Comparator primary
        // 固定次级规则：同一删除秒内，后进入回收站（序号更大）在前。
        val sa = a.deleteSeq ?: Long.MIN_VALUE
        val sb = b.deleteSeq ?: Long.MIN_VALUE
        sb.compareTo(sa)
    }
    return notes.sortedWith(comparator)
}

/** 当前状态列表（已排除草稿与回收站），按搜索与排序得到显示顺序。 */
fun visibleNotes(
    notes: List<NoteEntity>,
    blocks: List<BlockEntity>,
    status: NoteStatus,
    mode: SortMode,
    reversed: Boolean,
    query: String,
): List<NoteEntity> {
    val keywords = parseSearchKeywords(query)
    val inStatus = notes.filter {
        !it.isDraft && it.deletedAt == null && it.status == status.name
    }
    val matched = if (keywords.isEmpty()) {
        inStatus
    } else {
        inStatus.filter { matchesSearch(it, blocks, keywords) }
    }
    return sortNotes(matched, mode, reversed)
}

fun trashedNotes(notes: List<NoteEntity>, reversed: Boolean): List<NoteEntity> =
    sortTrash(notes.filter { !it.isDraft && it.deletedAt != null }, reversed)

/** 先去除首尾空白，再按空白字符拆分为关键词。纯空白返回空列表（等于无搜索）。 */
fun parseSearchKeywords(query: String): List<String> {
    // 按 Unicode 空白字符切分（含 ASCII 空白、全角空格、不换行空格、各种 Unicode 空格），
    // 连续空白视为一个分隔；首尾空白自然被忽略。
    val keywords = ArrayList<String>()
    val current = StringBuilder()
    for (ch in query) {
        if (ch.isWhitespace() || Character.isSpaceChar(ch)) {
            if (current.isNotEmpty()) {
                keywords += current.toString()
                current.clear()
            }
        } else {
            current.append(ch)
        }
    }
    if (current.isNotEmpty()) keywords += current.toString()
    return keywords
}

/**
 * 每个关键词都必须命中；一个关键词可命中标题、任一普通文本块或任一待办项文字（无论是否勾选）。
 * 不同关键词可命中不同字段/块。英文不区分大小写，中文按原文匹配。图片不参与。
 */
fun matchesSearch(note: NoteEntity, blocks: List<BlockEntity>, keywords: List<String>): Boolean {
    if (keywords.isEmpty()) return true
    val fields = ArrayList<String>(1 + blocks.size)
    fields += note.title
    for (block in blocks) {
        if (block.noteId != note.id) continue
        if (block.type == BlockType.TEXT.name || block.type == BlockType.TODO.name) {
            fields += block.text
        }
    }
    return keywords.all { keyword ->
        fields.any { field -> field.contains(keyword, ignoreCase = true) }
    }
}

fun searchIsActive(query: String): Boolean = parseSearchKeywords(query).isNotEmpty()

/**
 * 只有未删除、非草稿、状态为“待办”的条目会逾期。
 * 逾期 = 手机当前本地时间严格晚于内部有效到期时刻。
 */
fun isOverdue(note: NoteEntity, now: LocalDateTime): Boolean {
    if (note.isDraft || note.deletedAt != null) return false
    if (note.status != NoteStatus.TODO.name) return false
    val effective = note.deadlineFields().effectiveDeadline() ?: return false
    return now.isAfter(effective)
}

/** 空白普通文本块（含仅空白；待办项不在此列）。 */
fun isBlankTextBlock(block: BlockEntity): Boolean =
    block.type == BlockType.TEXT.name && block.text.isBlank()

/**
 * 新建草稿是否仍全部为初始状态：
 * 标题空白、正文无有效内容（空文本块不算，空待办与图片算）、无 deadline、0 星、状态待办。
 */
fun isInitialDraft(
    title: String,
    stars: Int,
    status: NoteStatus,
    deadline: DeadlineFields,
    blocks: List<BlockEntity>,
): Boolean {
    if (title.isNotBlank()) return false
    if (stars != 0) return false
    if (status != NoteStatus.TODO) return false
    if (deadline.deadlineDate != null || deadline.deadlineTime != null) return false
    for (block in blocks) {
        when (block.type) {
            BlockType.TODO.name, BlockType.IMAGE.name -> return false
            BlockType.TEXT.name -> if (block.text.isNotBlank()) return false
        }
    }
    return true
}

/** 排序方向箭头；自定义无方向返回 null。 */
fun sortDirectionArrow(mode: SortMode, reversed: Boolean): String? = when (mode) {
    SortMode.CUSTOM -> null
    SortMode.URGENCY -> if (reversed) "↑" else "↓"
    SortMode.DEADLINE -> if (reversed) "↓" else "↑"
    SortMode.CREATED, SortMode.UPDATED -> if (reversed) "↑" else "↓"
}

/** 排序方向的可读说明，用于无障碍描述。 */
fun sortDirectionDescription(mode: SortMode, reversed: Boolean): String = when (mode) {
    SortMode.CUSTOM -> "手动顺序"
    SortMode.URGENCY -> if (reversed) "低星在前" else "高星在前"
    SortMode.DEADLINE -> if (reversed) "晚到期在前" else "早到期在前"
    SortMode.CREATED, SortMode.UPDATED -> if (reversed) "旧在前" else "新在前"
}
