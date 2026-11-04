package com.dndtimetable.domain

import com.dndtimetable.data.db.Course

/**
 * 演示模式（开发者选项）·名称映射（纯逻辑，可 JVM 单测）：
 * 把真实课表/作业数据在**显示层**替换成「演示课程N / 教师N / 演示地点N / 作业N」，
 * 用于截图、录屏、对外演示时不暴露真实课程名、教师、地点与作业名。
 *
 * 编号规则（同一份课表在所有页面/所有加载顺序下都稳定一致）：
 * - 课程按「星期 → 起始节 → 课程名 → id」排序后编号：第 1 门 → 演示课程1 … 第 n 门 → 演示课程n；
 * - 教师/地点按**首次出现顺序**编号：教师1..n / 演示地点1..n（同一位老师、同一地点共用同一个号）；
 * - 作业按传入的作业列表顺序编号：作业1..n（用「课程|作业名」做身份，与归档一致；归档/恢复不改变编号）。
 *
 * **只用于显示**：真实 [Course] 继续用于数据库读写、闹钟排程、静默执行、归档等逻辑；
 * 调用方只把本类返回的副本交给 Text/RemoteViews/通知，绝不能把「演示课程1」写回数据库。
 */
class DemoNames private constructor(
    private val courseNameById: Map<Long, String>,
    private val courseNameByRaw: Map<String, String>,
    private val courseNameByNorm: Map<String, String>,
    private val teacherByRaw: Map<String, String>,
    private val locationByRaw: Map<String, String>,
    /** 课表里没有、但作业页出现的课程名（往年课程等）：继续编号，避免真实课程名从作业页泄漏。 */
    private val extraByRaw: Map<String, String>,
    /** 课表课程数：作业页额外课程从「演示课程(n+1)」起编。 */
    private val baseCount: Int
) {
    /** 课程在显示层的副本（名称/教师/地点换成演示值，其余字段不变）；只读展示用，不要写库。 */
    fun course(c: Course): Course = c.copy(
        name = courseName(c.name),
        teacher = teacher(c.teacher),
        location = location(c.location)
    )

    /**
     * 任意课程名 → 演示课程名：先精确匹配，再按归一化名（去括号/标点/尾部省略号）匹配学习通截断名，
     * 最后查作业页额外课程；都匹配不上时原样返回（正常情况下调用方已通过 [withExtraCourses] 补全）。
     */
    fun courseName(raw: String): String {
        val key = raw.trim()
        if (key.isEmpty()) return raw
        courseNameByRaw[key]?.let { return it }
        val norm = HomeworkList.normalizeCourse(key)
        if (norm.isNotEmpty()) courseNameByNorm[norm]?.let { return it }
        extraByRaw[key]?.let { return it }
        return raw
    }

    /** 教师名 → 教师N；空值保持空。 */
    fun teacher(raw: String?): String? {
        val key = raw?.trim().orEmpty()
        if (key.isEmpty()) return raw
        return teacherByRaw[key] ?: raw
    }

    /** 地点名 → 演示地点N；空值保持空。 */
    fun location(raw: String?): String? {
        val key = raw?.trim().orEmpty()
        if (key.isEmpty()) return raw
        return locationByRaw[key] ?: raw
    }

    /**
     * 补充「课表里没有、但作业页出现」的课程（学习通里的往年课程/未导入课表的课）：
     * 继续从 n+1 编号，按拼音排序保证稳定；已能匹配（精确/归一化）的不重复编号。幂等。
     */
    fun withExtraCourses(names: Collection<String>): DemoNames {
        val extra = LinkedHashMap(extraByRaw)
        val unmatched = names.map { it.trim() }.filter { it.isNotEmpty() }
            .filter { key ->
                courseNameByRaw[key] == null && extra[key] == null &&
                    HomeworkList.normalizeCourse(key).let { norm -> norm.isEmpty() || courseNameByNorm[norm] == null }
            }
            .distinct()
            .sortedWith(Comparator { a, b -> HomeworkList.compareCourseNames(a, b) })
        unmatched.forEach { extra[it] = "演示课程${baseCount + extra.size + 1}" }
        if (extra.size == extraByRaw.size) return this
        return DemoNames(courseNameById, courseNameByRaw, courseNameByNorm, teacherByRaw, locationByRaw, extra, baseCount)
    }

    companion object {
        fun build(courses: List<Course>): DemoNames {
            // 显式排序：Room 的 allCoursesOnce 没有 ORDER BY，不能依赖数据库返回顺序
            val ordered = courses.sortedWith(compareBy({ it.weekday }, { it.startPeriod }, { it.name }, { it.id }))
            val byId = HashMap<Long, String>(ordered.size * 2)
            val byRaw = HashMap<String, String>(ordered.size * 2)
            val byNorm = HashMap<String, String>(ordered.size * 2)
            val teachers = LinkedHashMap<String, String>()
            val locations = LinkedHashMap<String, String>()
            ordered.forEachIndexed { i, c ->
                val demo = "演示课程${i + 1}"
                byId[c.id] = demo
                val raw = c.name.trim()
                if (raw.isNotEmpty()) byRaw.putIfAbsent(raw, demo)
                val norm = HomeworkList.normalizeCourse(c.name)
                if (norm.isNotEmpty()) byNorm.putIfAbsent(norm, demo)
                c.teacher?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    teachers.putIfAbsent(it, "教师${teachers.size + 1}")
                }
                c.location?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    locations.putIfAbsent(it, "演示地点${locations.size + 1}")
                }
            }
            return DemoNames(byId, byRaw, byNorm, teachers, locations, emptyMap(), ordered.size)
        }
    }
}

/**
 * 演示模式 ·作业名映射（纯逻辑，可 JVM 单测）：
 * 用「课程|作业名」作为作业身份（与 `ArchivedHomework.keyOf` 一致），按传入顺序编号成 作业1..n；
 * 同一条作业在「状态分组 / 课程分组 / 已归档」里编号一致，归档/恢复只改显示过滤，编号不变。
 */
class DemoHomeworkNames private constructor(private val titles: Map<String, String>) {

    /** 作业名 → 作业N；空标题保持原样（列表显示「（未命名作业）」）。 */
    fun title(course: String, title: String): String {
        if (title.trim().isEmpty()) return title
        return titles[ArchivedHomework.keyOf(course, title)] ?: "作业"
    }

    companion object {
        /** [items]：当前列表全部作业（含已归档、仍在列表里的，保证归档操作不改变编号）；
         *  [more]：列表里没有、只在「已归档」里的作业（补在后面继续编号）。 */
        fun build(items: List<HomeworkItem>, more: List<ArchivedHomework> = emptyList()): DemoHomeworkNames {
            val map = LinkedHashMap<String, String>()
            fun add(course: String, title: String) {
                val t = title.trim()
                if (t.isEmpty()) return
                val key = ArchivedHomework.keyOf(course, title)
                if (!map.containsKey(key)) map[key] = "作业${map.size + 1}"
            }
            items.forEach { add(it.course, it.title) }
            more.forEach { add(it.course, it.title) }
            return DemoHomeworkNames(map)
        }
    }
}
