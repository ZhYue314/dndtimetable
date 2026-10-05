package com.dndtimetable.widget

import com.dndtimetable.domain.ScheduleEngine
import java.time.LocalDate

/**
 * 小组件条目标签（纯逻辑，可 JVM 单测）。
 *
 * 背景（已修 bug）：第二区取"从明天起第一个有课日"（最多 7 天）以避免空白，周五时周六无课会取到周日，
 * 但标签此前写死「明日」——出现"周日课程标着明日"的错误。现按**真实天差**给标签：
 * - +1 天 → 明日；+2 天 → 后天；≥3 天 → 具体日期（M.d）；
 * - 今天已上完的课 → 已上；今天的未上/进行中 → 无标签。
 */
internal fun courseTagLabel(dayOffset: Int, isPast: Boolean, date: LocalDate?): String? = when {
    dayOffset == 1 -> "明日"
    dayOffset == 2 -> "后天"
    dayOffset >= 3 -> date?.let { "${it.monthValue}.${it.dayOfMonth}" } ?: "未排课"
    isPast -> "已上"
    else -> null
}

/**
 * 今天无课时要不要列出（未来某天的）课：只有「明天有课」才列（条目带「明日」标）；
 * 更远的有课日只给「下次上课」提示不列课——放假期间曾把节后的课当列表显示，
 * 与首页「今天没有课」矛盾（用户报的 bug）。
 */
internal fun listCourses(todayEmpty: Boolean, nextDayOffset: Int): Boolean =
    !todayEmpty || nextDayOffset == 1

/** 空态第二行：下一个有课日（null = 近期无课）→「下次上课 M.d 周X」；无课返回 null。 */
internal fun nextClassHint(date: LocalDate?): String? = date?.let {
    "下次上课 ${it.monthValue}.${it.dayOfMonth} 周${ScheduleEngine.weekdayName(it.dayOfWeek.value)}"
}
