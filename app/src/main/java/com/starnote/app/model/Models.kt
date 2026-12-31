package com.starnote.app.model

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 三种状态；名称写入数据库，顺序也用于界面上的状态标签。 */
enum class NoteStatus(val label: String) {
    TODO("待办"),
    DONE("已完成"),
    TERMINATED("已终止"),
}

enum class BlockType {
    TEXT,
    TODO,
    IMAGE,
}

enum class DeadlineKind {
    NONE,
    DATE_ONLY,
    TIME_ONLY,
    DATE_TIME,
}

/** 三种状态列表可选的排序方式。回收站只有删除时间一种，不在此枚举中。 */
enum class SortMode(val label: String) {
    CUSTOM("自定义"),
    URGENCY("紧急程度"),
    DEADLINE("deadline"),
    CREATED("创建时间"),
    UPDATED("最后修改时间"),
}

/**
 * 时间口径：全部使用手机本地日期、时间的字面值，不做时区换算。
 *
 * 创建/最后修改/删除时间内部精确到秒：把本地日期时间直接按 UTC 偏移线性化为“本地秒”。
 * 这样系统时区改变不会重新解释已记录的时间，符合“不做时区换算”的要求。
 */
object LocalClock {
    private val dateTimeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.CHINA)
    private val dateFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.CHINA)
    private val timeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)

    fun now(): LocalDateTime = LocalDateTime.now()

    /** 当前手机本地时间的“本地秒”。 */
    fun nowSeconds(): Long = now().toEpochSecond(ZoneOffset.UTC)

    fun toLocalDateTime(seconds: Long): LocalDateTime =
        LocalDateTime.ofEpochSecond(seconds, 0, ZoneOffset.UTC)

    fun formatSeconds(seconds: Long): String =
        toLocalDateTime(seconds).format(dateTimeFormatter)

    fun formatDate(epochDay: Long): String = LocalDate.ofEpochDay(epochDay).format(dateFormatter)

    fun formatTime(minuteOfDay: Int): String =
        LocalDate.ofEpochDay(0).atTime(minuteOfDay / 60, minuteOfDay % 60).format(timeFormatter)
}

/** deadline 的持久化字段：用户选择的日期（epochDay）、时分（分钟数），以及仅时间解析出的固定本地日期。 */
data class DeadlineFields(
    val deadlineDate: Long? = null,
    val deadlineTime: Int? = null,
    val deadlineResolvedDate: Long? = null,
) {
    fun kind(): DeadlineKind = when {
        deadlineDate != null && deadlineTime != null -> DeadlineKind.DATE_TIME
        deadlineDate != null -> DeadlineKind.DATE_ONLY
        deadlineTime != null -> DeadlineKind.TIME_ONLY
        else -> DeadlineKind.NONE
    }

    /** 内部有效到期时刻（手机本地日期时间）。无 deadline 或仅时间缺少解析日期时为 null。 */
    fun effectiveDeadline(): LocalDateTime? {
        val time = deadlineTime
        return when (kind()) {
            DeadlineKind.NONE -> null
            DeadlineKind.DATE_ONLY -> LocalDate.ofEpochDay(deadlineDate!!).atTime(23, 59, 59)
            DeadlineKind.TIME_ONLY -> {
                val resolved = deadlineResolvedDate ?: return null
                LocalDate.ofEpochDay(resolved).atTime(time!! / 60, time % 60, 0)
            }
            DeadlineKind.DATE_TIME ->
                LocalDate.ofEpochDay(deadlineDate!!).atTime(time!! / 60, time % 60, 0)
        }
    }

    /** 卡片/详情页的显示文字；无 deadline 返回 null。 */
    fun displayText(): String? = when (kind()) {
        DeadlineKind.NONE -> null
        DeadlineKind.DATE_ONLY -> LocalClock.formatDate(deadlineDate!!)
        DeadlineKind.TIME_ONLY -> LocalClock.formatTime(deadlineTime!!)
        DeadlineKind.DATE_TIME ->
            "${LocalClock.formatDate(deadlineDate!!)} ${LocalClock.formatTime(deadlineTime!!)}"
    }
}

/**
 * 仅时间 deadline 在“保存这一刻”的解析规则：
 * 所选时分严格晚于当前本地时分 -> 今天；否则（等于或早于）-> 明天。
 * 返回固定的本地到期日期（epochDay）。
 */
fun resolveOnlyTimeDate(selectedMinuteOfDay: Int, now: LocalDateTime = LocalDateTime.now()): Long {
    val nowMinute = now.hour * 60 + now.minute
    val date = if (selectedMinuteOfDay > nowMinute) now.toLocalDate() else now.toLocalDate().plusDays(1)
    return date.toEpochDay()
}

fun minuteOfDay(hour: Int, minute: Int): Int = hour * 60 + minute

fun hourOf(minuteOfDay: Int): Int = minuteOfDay / 60

fun minuteOf(minuteOfDay: Int): Int = minuteOfDay % 60
