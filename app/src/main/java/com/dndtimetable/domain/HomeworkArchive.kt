package com.dndtimetable.domain

import org.json.JSONArray
import org.json.JSONObject

/**
 * 归档的一条作业（M100）：按「课程 + 作业名」记，不依赖详情 URL（里面的 enc 会变）。
 */
data class ArchivedHomework(
    val course: String,
    val title: String,
    /** 归档时间（毫秒），「已归档」里按新→旧排。 */
    val archivedAt: Long = 0L
) {
    val key: String get() = keyOf(course, title)

    companion object {
        fun keyOf(course: String, title: String): String = course.trim() + "|" + title.trim()
    }
}

/**
 * 作业页的归档状态（M100，纯 Kotlin，可 JVM 单测）：
 * - **手动归档课程**：整门课的作业都不再显示（课程分组和待提交/已完成/未完成里一起隐藏），课程行右滑触发；永不联网；
 * - **手动归档单条作业**：只隐藏这一条（待提交卡片右滑触发）；
 * - **自动归档课程**（M104~M106）：抓回来 0 条作业的课程默认进「已归档」（用户看不到这类课、也归档不了）。
 *   平时不联网，只每 [AUTO_RECHECK_MS]（7 天）复查一次，复查到有作业会自动恢复显示；
 *   M107：在「已归档」里**右滑可把它改成手动归档**（之后永不抓取），撤销可退回自动归档。
 * - **用户保留的空课程**（M108，`keptCourses`）：从「已归档」里恢复出来、但本身没有作业的课程；
 *   会以「0 项」的课程分组显示在列表里（否则恢复后看不到任何变化），且**不会被再次自动归档**，
 *   用户可再右滑手动归档。恢复/保持到有作业后自动清掉该标记。
 * - 几种在「已归档」里都能恢复（`restoreCourse` / `restoreItem`）；恢复后该课重新联网抓。
 *
 * 注意：归档只是「不显示」，不碰学习通数据、也不清列表缓存——恢复后立刻回到列表里。
 */
data class HomeworkArchiveState(
    /** 课程名 → 显示名（目前值=键，留作以后改名用）。 */
    val courses: Map<String, String> = emptyMap(),
    /** 作业 key（课程|作业名）→ 归档信息。 */
    val items: Map<String, ArchivedHomework> = emptyMap(),
    /** 自动归档（抓回来 0 条作业）的课程名 → 最近一次确认「没作业」的时间（毫秒），用于 7 天复查计时。 */
    val autoCourses: Map<String, Long> = emptyMap(),
    /** 用户从「已归档」恢复出来、但还没作业的课程名 → 课程名（M108：以 0 项课程分组显示，不再被自动归档）。 */
    val keptCourses: Map<String, String> = emptyMap()
) {
    val isEmpty: Boolean get() = courses.isEmpty() && items.isEmpty() && autoCourses.isEmpty()

    /** 「已归档」条目总数（课程 + 作业）。 */
    val count: Int get() = courses.size + autoCourses.size + items.size

    fun archivedItemKey(item: HomeworkItem): String = ArchivedHomework.keyOf(item.course, item.title)

    /** 这门课是否被归档（手动或自动）。 */
    fun isCourseArchived(name: String): Boolean {
        val n = name.trim()
        return courses.containsKey(n) || autoCourses.containsKey(n)
    }

    fun isAutoArchived(name: String): Boolean = autoCourses.containsKey(name.trim())

    /** 这门课是否手动归档（手动归档永不联网、也永不自动恢复）。 */
    fun isManualArchived(name: String): Boolean = courses.containsKey(name.trim())

    /** 这门课是否是「用户保留的空课程」（M108：恢复出来的空课程，避免又被自动归档）。 */
    fun isKept(name: String): Boolean = keptCourses.containsKey(name.trim())

    /** 用户保留的空课程名（用于列表里显示 0 项课程分组）。 */
    fun keptCourseNames(): List<String> = keptCourses.keys.toList()

    /** 这条作业是否被归档（课程整门归档 / 自动归档 或 单独归档）。 */
    fun isArchived(item: HomeworkItem): Boolean =
        isCourseArchived(item.course) || items.containsKey(archivedItemKey(item))

    /** 过滤掉归档的课程/作业。 */
    fun filter(list: List<HomeworkItem>): List<HomeworkItem> = list.filter { !isArchived(it) }

    fun archiveCourse(name: String): HomeworkArchiveState {
        val n = name.trim()
        if (n.isBlank()) return this
        return copy(
            courses = courses + (n to n),
            autoCourses = autoCourses - n,
            keptCourses = keptCourses - n
        )
    }

    /**
     * 恢复课程：手动归档和自动归档都去掉；如果这门课之前是自动归档的（=确认没作业），
     * 记入 [keptCourses]——恢复后以「0 项」课程分组显示（M108），且不会再被自动归档。
     */
    fun restoreCourse(name: String): HomeworkArchiveState {
        val n = name.trim()
        if (n.isBlank()) return this
        val wasAuto = autoCourses.containsKey(n)
        return copy(
            courses = courses - n,
            autoCourses = autoCourses - n,
            keptCourses = if (wasAuto) keptCourses + (n to n) else keptCourses - n
        )
    }

    /** 用户保留的空课程：从某个时刻起一直显示在列表里（即使 0 项作业）。 */
    fun keepCourse(name: String): HomeworkArchiveState {
        val n = name.trim()
        if (n.isBlank() || courses.containsKey(n) || autoCourses.containsKey(n)) return this
        return copy(keptCourses = keptCourses + (n to n))
    }

    /** 取消「用户保留」标记（该课有作业了 / 被归档了）。 */
    fun unkeepCourse(name: String): HomeworkArchiveState = copy(keptCourses = keptCourses - name.trim())

    /**
     * 自动归档「没作业的课程」（M104/M106）：手动归档过的不动；用户保留的空课程不动；
     * 已自动归档的**刷新时间**（7 天复查计时重新开始）。
     */
    fun archiveCourseAuto(name: String, at: Long = System.currentTimeMillis()): HomeworkArchiveState {
        val n = name.trim()
        if (n.isBlank() || courses.containsKey(n) || keptCourses.containsKey(n)) return this
        return copy(autoCourses = autoCourses + (n to at))
    }

    /** 去掉自动归档标记（恢复课程时用；之后该课会重新联网抓）。 */
    fun restoreAutoCourse(name: String): HomeworkArchiveState = copy(autoCourses = autoCourses - name.trim())

    /**
     * 「自动归档 → 手动归档」的撤销（M107）：退回自动归档状态，重新按 7 天复查。
     * 正向转换直接用 [archiveCourse]（它会把该课从 autoCourses 移到 courses）。
     */
    fun revertManualizeToAuto(name: String, at: Long = System.currentTimeMillis()): HomeworkArchiveState {
        val n = name.trim()
        if (n.isBlank()) return this
        return copy(courses = courses - n, autoCourses = autoCourses + (n to at))
    }

    /** 到点该复查的自动归档课程（距上次确认「没作业」已满 [AUTO_RECHECK_MS]）；手动归档的永不复查。 */
    fun autoCoursesDue(nowMs: Long = System.currentTimeMillis()): Set<String> =
        autoCourses.filterValues { nowMs - it >= AUTO_RECHECK_MS }.keys

    fun archiveItem(item: HomeworkItem): HomeworkArchiveState = archiveItem(item.course, item.title)

    /** 按课程名 + 作业名归档（撤销「恢复」时用，不需要原来那条 [HomeworkItem]）。 */
    fun archiveItem(course: String, title: String): HomeworkArchiveState {
        val t = title.trim()
        val c = course.trim()
        if (t.isBlank()) return this
        val a = ArchivedHomework(c, t, System.currentTimeMillis())
        return copy(items = items + (a.key to a))
    }

    fun restoreItem(key: String): HomeworkArchiveState = copy(items = items - key)

    /**
     * 清空全部归档（「已归档」里的「全部恢复」）。
     * M108：保留 [keptCourses] 不动——它们本来就没归档，清掉的话下一轮会被自动归档回去。
     */
    fun clear(): HomeworkArchiveState = HomeworkArchiveState(keptCourses = keptCourses)

    /** 合并归档（撤销「全部恢复」时把当时被清掉的归档加回来）。 */
    operator fun plus(other: HomeworkArchiveState): HomeworkArchiveState = HomeworkArchiveState(
        courses + other.courses,
        items + other.items,
        autoCourses + other.autoCourses,
        keptCourses + other.keptCourses
    )

    /** 所有被归档的课程名（手动 + 自动），供抓取时跳过。 */
    fun allArchivedCourseNames(): Set<String> = courses.keys + autoCourses.keys

    /** 「已归档」里课程条目显示「当前抓到 N 项」：按还没被过滤的完整列表统计。 */
    fun courseItemCount(list: List<HomeworkItem>, course: String): Int =
        list.count { it.course.trim() == course.trim() }

    /**
     * 「已归档」条目（M108 起**自动归档的课程排在手动归档的上面**，各自按课程名首字母/拼音排序；作业按新→旧），
     * 供列表渲染。
     */
    fun historyCourses(): List<String> =
        HomeworkList.sortCourseNames(autoCourses.keys) + HomeworkList.sortCourseNames(courses.keys)

    fun historyItems(): List<ArchivedHomework> = items.values.sortedByDescending { it.archivedAt }

    fun encode(): String = JSONObject().apply {
        put("version", 3)
        put("courses", JSONArray().apply { courses.keys.forEach { put(it) } })
        put("autoCourses", JSONArray().apply {
            autoCourses.forEach { (name, at) ->
                put(JSONObject().apply { put("course", name); put("at", at) })
            }
        })
        put("keptCourses", JSONArray().apply { keptCourses.keys.forEach { put(it) } })
        put("items", JSONArray().apply {
            items.values.forEach { a ->
                put(JSONObject().apply {
                    put("course", a.course)
                    put("title", a.title)
                    put("at", a.archivedAt)
                })
            }
        })
    }.toString()

    companion object {
        /** 自动归档课程（没作业）的复查间隔（M106）：7 天抓一次，能发现老师后来布置的作业，又不会频繁请求。 */
        const val AUTO_RECHECK_MS: Long = 7L * 24 * 3600_000L

        /** 解析落盘内容；坏数据按「没有归档」处理（不影响列表显示）。 */
        fun decode(text: String?): HomeworkArchiveState {
            if (text.isNullOrBlank()) return HomeworkArchiveState()
            return runCatching {
                val root = JSONObject(text)
                val courses = LinkedHashMap<String, String>()
                root.optJSONArray("courses")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val n = arr.optString(i).trim()
                        if (n.isNotBlank()) courses[n] = n
                    }
                }
                val autoCourses = LinkedHashMap<String, Long>()
                root.optJSONArray("autoCourses")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val n = o.optString("course").trim()
                        if (n.isNotBlank() && !courses.containsKey(n)) {
                            autoCourses[n] = o.optLong("at", 0L)
                        }
                    }
                }
                val keptCourses = LinkedHashMap<String, String>()
                root.optJSONArray("keptCourses")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val n = arr.optString(i).trim()
                        if (n.isNotBlank() && !courses.containsKey(n) && !autoCourses.containsKey(n)) {
                            keptCourses[n] = n
                        }
                    }
                }
                val items = LinkedHashMap<String, ArchivedHomework>()
                root.optJSONArray("items")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val a = ArchivedHomework(
                            course = o.optString("course").trim(),
                            title = o.optString("title").trim(),
                            archivedAt = o.optLong("at", 0L)
                        )
                        if (a.title.isNotBlank()) items[a.key] = a
                    }
                }
                HomeworkArchiveState(courses, items, autoCourses, keptCourses)
            }.getOrDefault(HomeworkArchiveState())
        }
    }
}
