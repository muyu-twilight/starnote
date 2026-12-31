package com.starnote.app

import com.starnote.app.data.BlockEntity
import com.starnote.app.data.NoteEntity
import com.starnote.app.domain.isInitialDraft
import com.starnote.app.domain.isOverdue
import com.starnote.app.domain.matchesSearch
import com.starnote.app.domain.parseSearchKeywords
import com.starnote.app.domain.sortNotes
import com.starnote.app.domain.sortTrash
import com.starnote.app.domain.trashedNotes
import com.starnote.app.domain.visibleNotes
import com.starnote.app.model.BlockType
import com.starnote.app.model.DeadlineFields
import com.starnote.app.model.DeadlineKind
import com.starnote.app.model.LocalClock
import com.starnote.app.model.NoteStatus
import com.starnote.app.model.SortMode
import com.starnote.app.model.resolveOnlyTimeDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class NoteRulesTest {

    private fun note(
        id: String,
        stars: Int = 0,
        customOrder: Long = 0,
        status: NoteStatus = NoteStatus.TODO,
        createdAt: Long = 1_000,
        updatedAt: Long = 1_000,
        deadlineDate: Long? = null,
        deadlineTime: Int? = null,
        deadlineResolvedDate: Long? = null,
        deletedAt: Long? = null,
        deleteSeq: Long? = null,
        deletedFromStatus: String? = null,
        isDraft: Boolean = false,
        title: String = "",
    ) = NoteEntity(
        id = id,
        title = title,
        stars = stars,
        status = status.name,
        customOrder = customOrder,
        createdAt = createdAt,
        updatedAt = updatedAt,
        deadlineDate = deadlineDate,
        deadlineTime = deadlineTime,
        deadlineResolvedDate = deadlineResolvedDate,
        deletedAt = deletedAt,
        deleteSeq = deleteSeq,
        deletedFromStatus = deletedFromStatus,
        isDraft = isDraft,
    )

    private fun day(year: Int, month: Int, day: Int): Long =
        LocalDate.of(year, month, day).toEpochDay()

    private fun ids(list: List<NoteEntity>) = list.map { it.id }

    private fun block(id: String, noteId: String, type: BlockType, text: String = "", checked: Boolean = false) =
        BlockEntity(id = id, noteId = noteId, type = type.name, position = 0, text = text, checked = checked)

    // ---------- 紧急程度 ----------

    @Test
    fun urgency_defaultHighToLow_withFixedDeadlineTieBreakers() {
        val noDeadline = note("noDeadline", stars = 5, customOrder = 0)
        val later = note("later", stars = 5, customOrder = 1, deadlineDate = day(2027, 1, 2))
        val earlier = note("earlier", stars = 5, customOrder = 2, deadlineDate = day(2027, 1, 1))
        val low = note("low", stars = 3, customOrder = 3, deadlineDate = day(2026, 1, 1))

        val sorted = sortNotes(listOf(noDeadline, later, earlier, low), SortMode.URGENCY, reversed = false)
        assertEquals(listOf("earlier", "later", "noDeadline", "low"), ids(sorted))
    }

    @Test
    fun urgency_reversedOnlyFlipsStars_secondaryDirectionFixed() {
        val noDeadline = note("noDeadline", stars = 5, customOrder = 0)
        val later = note("later", stars = 5, customOrder = 1, deadlineDate = day(2027, 1, 2))
        val earlier = note("earlier", stars = 5, customOrder = 2, deadlineDate = day(2027, 1, 1))
        val low = note("low", stars = 3, customOrder = 3, deadlineDate = day(2026, 1, 1))

        val sorted = sortNotes(listOf(noDeadline, later, earlier, low), SortMode.URGENCY, reversed = true)
        assertEquals(listOf("low", "earlier", "later", "noDeadline"), ids(sorted))
    }

    @Test
    fun urgency_equalDeadlineUsesCustomOrder() {
        val a = note("a", stars = 4, customOrder = 2, deadlineDate = day(2027, 1, 1))
        val b = note("b", stars = 4, customOrder = 1, deadlineDate = day(2027, 1, 1))
        val sorted = sortNotes(listOf(a, b), SortMode.URGENCY, reversed = false)
        assertEquals(listOf("b", "a"), ids(sorted))
    }

    // ---------- deadline ----------

    @Test
    fun deadline_sortedByAbsoluteEffectiveTime_noDeadlineAlwaysLast() {
        val timeOnly = note(
            "timeOnly",
            deadlineTime = 10 * 60,
            deadlineResolvedDate = day(2027, 1, 3), // 实际到期最晚，按绝对时间排最后（无 deadline 之前）
        )
        val dateOnly = note("dateOnly", deadlineDate = day(2026, 12, 31))
        val dateTime = note("dateTime", deadlineDate = day(2027, 1, 1), deadlineTime = 9 * 60)
        val none = note("none", stars = 5)

        val ascending = sortNotes(listOf(timeOnly, dateOnly, dateTime, none), SortMode.DEADLINE, reversed = false)
        assertEquals(listOf("dateOnly", "dateTime", "timeOnly", "none"), ids(ascending))

        val descending = sortNotes(listOf(timeOnly, dateOnly, dateTime, none), SortMode.DEADLINE, reversed = true)
        assertEquals(listOf("timeOnly", "dateTime", "dateOnly", "none"), ids(descending))
    }

    @Test
    fun deadline_reverseOnlyReversesTime_tiesUseUrgencyFixedAndNoDeadlineStaysLast() {
        val earlyTime = note("earlyTime", stars = 1, deadlineTime = 8 * 60, deadlineResolvedDate = day(2027, 1, 1))
        val lateTime = note("lateTime", stars = 1, deadlineTime = 9 * 60, deadlineResolvedDate = day(2027, 1, 2))
        val dateA = note("dateA", stars = 2, deadlineDate = day(2027, 1, 1), deadlineTime = 9 * 60)
        val dateB = note("dateB", stars = 5, deadlineDate = day(2027, 1, 1), deadlineTime = 9 * 60)
        val noneHigh = note("noneHigh", stars = 5, customOrder = 0)
        val noneLow = note("noneLow", stars = 1, customOrder = 1)

        val ascending = sortNotes(
            listOf(lateTime, earlyTime, dateA, dateB, noneHigh, noneLow),
            SortMode.DEADLINE,
            reversed = false,
        )
        assertEquals(listOf("earlyTime", "dateB", "dateA", "lateTime", "noneHigh", "noneLow"), ids(ascending))

        val descending = sortNotes(
            listOf(lateTime, earlyTime, dateA, dateB, noneHigh, noneLow),
            SortMode.DEADLINE,
            reversed = true,
        )
        // 所有有 deadline 的条目统一按有效到期时刻反向；同到期时刻仍按紧急程度高→低；无 deadline 始终最后。
        assertEquals(listOf("lateTime", "dateB", "dateA", "earlyTime", "noneHigh", "noneLow"), ids(descending))
    }

    @Test
    fun deadline_usesEffectiveTimeForTies() {
        // 仅日期 23:59:59 与日期+时间 23:59:00 不等；日期+时间 23:59 晚于仅日期当天 23:59:59 吗？不，早 59 秒。
        val dateOnly = note("dateOnly", deadlineDate = day(2027, 1, 1))
        val dateTime = note("dateTime", deadlineDate = day(2027, 1, 1), deadlineTime = 23 * 60 + 59)
        val sorted = sortNotes(listOf(dateOnly, dateTime), SortMode.DEADLINE, reversed = false)
        assertEquals(listOf("dateTime", "dateOnly"), ids(sorted))
    }

    // ---------- 创建/修改时间 ----------

    @Test
    fun createdAndUpdated_sortBySecondsAndTieWithCustomOrder() {
        val old = note("old", createdAt = 100, updatedAt = 300, customOrder = 0)
        val new = note("new", createdAt = 200, updatedAt = 100, customOrder = 3)
        val sameA = note("sameA", createdAt = 200, updatedAt = 150, customOrder = 2)
        val sameB = note("sameB", createdAt = 200, updatedAt = 150, customOrder = 1)
        val allLatest = note("allLatest", createdAt = 200, updatedAt = 150, customOrder = 0)

        val byCreated = sortNotes(listOf(old, new, allLatest, sameA, sameB), SortMode.CREATED, reversed = false)
        assertEquals(listOf("allLatest", "sameB", "sameA", "new", "old"), ids(byCreated))

        val byCreatedAsc = sortNotes(listOf(old, new), SortMode.CREATED, reversed = true)
        assertEquals(listOf("old", "new"), ids(byCreatedAsc))

        val byUpdated = sortNotes(listOf(old, new), SortMode.UPDATED, reversed = false)
        assertEquals(listOf("old", "new"), ids(byUpdated))

        val byUpdatedAsc = sortNotes(listOf(old, new), SortMode.UPDATED, reversed = true)
        assertEquals(listOf("new", "old"), ids(byUpdatedAsc))

        val tie = sortNotes(listOf(sameA, sameB), SortMode.UPDATED, reversed = false)
        assertEquals(listOf("sameB", "sameA"), ids(tie))
    }

    @Test
    fun customOrder_isPlainAscending_noDirection() {
        val a = note("a", customOrder = 30)
        val b = note("b", customOrder = 10)
        val c = note("c", customOrder = 20)
        assertEquals(listOf("b", "c", "a"), ids(sortNotes(listOf(a, b, c), SortMode.CUSTOM, reversed = false)))
        assertEquals(listOf("b", "c", "a"), ids(sortNotes(listOf(a, b, c), SortMode.CUSTOM, reversed = true)))
    }

    // ---------- 回收站排序 ----------

    @Test
    fun trash_newestFirst_default_andReversed() {
        val older = note("older", deletedAt = 100, deleteSeq = 1)
        val newer = note("newer", deletedAt = 200, deleteSeq = 2)
        assertEquals(listOf("newer", "older"), ids(sortTrash(listOf(older, newer), reversed = false)))
        assertEquals(listOf("older", "newer"), ids(sortTrash(listOf(older, newer), reversed = true)))
    }

    @Test
    fun trash_sameSecondLaterOperationFirst_fixedTieBreak() {
        val first = note("first", deletedAt = 100, deleteSeq = 1)
        val second = note("second", deletedAt = 100, deleteSeq = 2)
        assertEquals(listOf("second", "first"), ids(sortTrash(listOf(first, second), reversed = false)))
        // 次排序键固定，不随主方向反转。
        assertEquals(listOf("second", "first"), ids(sortTrash(listOf(first, second), reversed = true)))
    }

    @Test
    fun trashedNotes_onlyDeletedNonDrafts() {
        val active = note("active")
        val trashed = note("trashed", deletedAt = 10, deleteSeq = 1, deletedFromStatus = NoteStatus.DONE.name)
        val draft = note("draft", isDraft = true)
        assertEquals(listOf("trashed"), ids(trashedNotes(listOf(active, trashed, draft), reversed = false)))
    }

    // ---------- 搜索 ----------

    @Test
    fun parseSearchKeywords_trimsAndSplitsWhitespace() {
        assertEquals(listOf("foo", "BAR"), parseSearchKeywords("  foo \t BAR \n"))
        assertEquals(emptyList<String>(), parseSearchKeywords("   \t  "))
        assertEquals(listOf("全文", "搜索"), parseSearchKeywords(" 全文\u3000搜索 "))
        // Unicode 空白（不换行空格 U+00A0、EM SPACE U+2003、窄不换行空格 U+202F）也作为分隔
        assertEquals(listOf("foo", "bar", "baz", "qux"), parseSearchKeywords("foo\u00A0bar\u2003baz\u202Fqux"))
    }

    @Test
    fun search_allKeywordsMustMatch_acrossFieldsAndBlocks_caseInsensitive() {
        val n = note("n", title = "Hello 世界")
        val blocks = listOf(
            block("b1", "n", BlockType.TEXT, "Alpha beta"),
            block("b2", "n", BlockType.TODO, "Gamma", checked = true),
            block("b3", "n", BlockType.IMAGE),
        )
        assertTrue(matchesSearch(n, blocks, parseSearchKeywords("hello alpha gamma")))
        assertTrue(matchesSearch(n, blocks, parseSearchKeywords("世界 GAMMA")))
        assertFalse(matchesSearch(n, blocks, parseSearchKeywords("hello delta")))
        // 一个关键词不能跨字段/块拼接命中
        assertFalse(matchesSearch(n, blocks, parseSearchKeywords("世界alpha")))
        // 图片块不参与搜索
        assertFalse(matchesSearch(n, blocks, parseSearchKeywords("b3")))
    }

    @Test
    fun search_checkedAndUncheckedTodosAreBothSearched() {
        val n = note("n")
        val blocks = listOf(
            block("b1", "n", BlockType.TODO, "已完成的待办", checked = true),
            block("b2", "n", BlockType.TODO, "未勾选待办", checked = false),
        )
        assertTrue(matchesSearch(n, blocks, parseSearchKeywords("已完成")))
        assertTrue(matchesSearch(n, blocks, parseSearchKeywords("未勾选")))
    }

    @Test
    fun visibleNotes_filtersStatusExcludesDraftAndTrash_appliesSearchAndSort() {
        val todoA = note("todoA", status = NoteStatus.TODO, title = "苹果", customOrder = 1, createdAt = 100)
        val todoB = note("todoB", status = NoteStatus.TODO, title = "香蕉", customOrder = 0, createdAt = 200)
        val done = note("done", status = NoteStatus.DONE, title = "苹果", customOrder = 0)
        val trashed = note("trashed", status = NoteStatus.TODO, title = "苹果", deletedAt = 10, deleteSeq = 1)
        val draft = note("draft", status = NoteStatus.TODO, title = "苹果", isDraft = true)
        val all = listOf(todoA, todoB, done, trashed, draft)

        val defaultTodo = visibleNotes(all, emptyList(), NoteStatus.TODO, SortMode.CUSTOM, false, "")
        assertEquals(listOf("todoB", "todoA"), ids(defaultTodo))

        val searched = visibleNotes(all, emptyList(), NoteStatus.TODO, SortMode.CUSTOM, false, "苹果")
        assertEquals(listOf("todoA"), ids(searched))

        val blankSearch = visibleNotes(all, emptyList(), NoteStatus.TODO, SortMode.CUSTOM, false, "   ")
        assertEquals(listOf("todoB", "todoA"), ids(blankSearch))

        val doneByCreated = visibleNotes(all, emptyList(), NoteStatus.DONE, SortMode.CREATED, false, "")
        assertEquals(listOf("done"), ids(doneByCreated))
    }

    // ---------- 时间/仅时间解析/逾期 ----------

    @Test
    fun onlyTimeResolution_strictlyLaterIsToday_otherwiseTomorrow() {
        val now = LocalDateTime.of(2026, 12, 31, 18, 30, 45)
        val today = now.toLocalDate().toEpochDay()
        val tomorrow = now.toLocalDate().plusDays(1).toEpochDay()
        assertEquals(today, resolveOnlyTimeDate(18 * 60 + 31, now))
        assertEquals(tomorrow, resolveOnlyTimeDate(18 * 60 + 30, now)) // 相等 -> 明天
        assertEquals(tomorrow, resolveOnlyTimeDate(18 * 60 + 29, now))
        assertEquals(tomorrow, resolveOnlyTimeDate(0, now))
        assertEquals(today, resolveOnlyTimeDate(23 * 60 + 59, now))
    }

    @Test
    fun deadlineEffectiveTime_rules() {
        val d = day(2027, 1, 1)
        assertEquals(DeadlineKind.NONE, DeadlineFields().kind())
        assertNull(DeadlineFields().effectiveDeadline())
        assertNull(DeadlineFields().displayText())

        val dateOnly = DeadlineFields(deadlineDate = d)
        assertEquals(DeadlineKind.DATE_ONLY, dateOnly.kind())
        assertEquals(LocalDateTime.of(2027, 1, 1, 23, 59, 59), dateOnly.effectiveDeadline())
        assertEquals("2027-01-01", dateOnly.displayText())

        val dateTime = DeadlineFields(deadlineDate = d, deadlineTime = 8 * 60 + 5)
        assertEquals(DeadlineKind.DATE_TIME, dateTime.kind())
        assertEquals(LocalDateTime.of(2027, 1, 1, 8, 5, 0), dateTime.effectiveDeadline())
        assertEquals("2027-01-01 08:05", dateTime.displayText())

        // 仅时间：即使 resolved 日期不是今天，界面也只显示 HH:mm
        val timeOnly = DeadlineFields(
            deadlineTime = 23 * 60 + 5,
            deadlineResolvedDate = day(2027, 1, 2),
        )
        assertEquals(DeadlineKind.TIME_ONLY, timeOnly.kind())
        assertEquals(LocalDateTime.of(2027, 1, 2, 23, 5, 0), timeOnly.effectiveDeadline())
        assertEquals("23:05", timeOnly.displayText())
    }

    @Test
    fun overdue_onlyTodo_strictlyAfterEffective() {
        val d = day(2026, 12, 31)
        val dateOnly = note("dateOnly", deadlineDate = d)
        val atEnd = LocalDateTime.of(2026, 12, 31, 23, 59, 59)
        assertFalse(isOverdue(dateOnly, atEnd))
        assertTrue(isOverdue(dateOnly, atEnd.plusSeconds(1)))
        assertTrue(isOverdue(dateOnly, LocalDateTime.of(2027, 1, 1, 0, 0, 0)))

        val datedTime = note("datedTime", deadlineDate = d, deadlineTime = 18 * 60)
        assertFalse(isOverdue(datedTime, LocalDateTime.of(2026, 12, 31, 18, 0, 0)))
        assertTrue(isOverdue(datedTime, LocalDateTime.of(2026, 12, 31, 18, 0, 1)))

        val timeOnly = note("timeOnly", deadlineTime = 18 * 60, deadlineResolvedDate = d)
        assertTrue(isOverdue(timeOnly, LocalDateTime.of(2026, 12, 31, 18, 0, 1)))
        // 固定的解析日期不会因为日期推进自动改为次日：次日仍逾期
        assertTrue(isOverdue(timeOnly, LocalDateTime.of(2027, 1, 1, 8, 0)))

        // 只有待办逾期
        assertFalse(isOverdue(dateOnly.copy(status = NoteStatus.DONE.name), atEnd.plusSeconds(1)))
        assertFalse(isOverdue(dateOnly.copy(status = NoteStatus.TERMINATED.name), atEnd.plusSeconds(1)))
        // 回收站不逾期高亮
        assertFalse(isOverdue(dateOnly.copy(deletedAt = 1, deleteSeq = 1), atEnd.plusSeconds(1)))
        // 草稿不显示逾期
        assertFalse(isOverdue(dateOnly.copy(isDraft = true), atEnd.plusSeconds(1)))
    }

    @Test
    fun localClock_usesLocalWallClockLiteral_noZoneConversion() {
        // 任取本地字面量 2026-12-31 18:30:45，格式化回显必须一致（不因系统时区改变）。
        val local = LocalDateTime.of(2026, 12, 31, 18, 30, 45)
        val seconds = local.toEpochSecond(java.time.ZoneOffset.UTC)
        assertEquals("2026-12-31 18:30", LocalClock.formatSeconds(seconds))
        assertEquals(local, LocalClock.toLocalDateTime(seconds))
    }

    // ---------- 新建草稿初始状态 ----------

    @Test
    fun initialDraft_blankTitleBlankText_emptyTodoAndImageRules() {
        assertTrue(isInitialDraft("", 0, NoteStatus.TODO, DeadlineFields(), emptyList()))
        assertTrue(isInitialDraft("   \t", 0, NoteStatus.TODO, DeadlineFields(), listOf(block("t", "n", BlockType.TEXT, "   "))))

        assertFalse(isInitialDraft("标题", 0, NoteStatus.TODO, DeadlineFields(), emptyList()))
        assertFalse(isInitialDraft("", 0, NoteStatus.DONE, DeadlineFields(), emptyList()))
        assertTrue(isInitialDraft("", 0, NoteStatus.TODO, DeadlineFields(deadlineDate = day(2027, 1, 1)), emptyList()).not())
        assertTrue(isInitialDraft("", 1, NoteStatus.TODO, DeadlineFields(), emptyList()).not())
        assertFalse(isInitialDraft("", 0, NoteStatus.TODO, DeadlineFields(), listOf(block("t", "n", BlockType.TEXT, "正文"))))
        // 空白普通文本不算有效内容
        assertTrue(isInitialDraft("", 0, NoteStatus.TODO, DeadlineFields(), listOf(block("t", "n", BlockType.TEXT, " \n "))))
        // 空待办即使未勾选也算有效内容
        assertFalse(isInitialDraft("", 0, NoteStatus.TODO, DeadlineFields(), listOf(block("td", "n", BlockType.TODO, "", checked = false))))
        // 图片算有效内容
        assertFalse(
            isInitialDraft(
                "", 0, NoteStatus.TODO, DeadlineFields(),
                listOf(BlockEntity(id = "img", noteId = "n", type = BlockType.IMAGE.name, position = 0, imageId = "i")),
            )
        )
    }
}
