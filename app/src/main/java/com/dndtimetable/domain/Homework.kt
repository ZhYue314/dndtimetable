package com.dndtimetable.domain

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONArray
import org.json.JSONObject

/**
 * 学习通「我的作业」列表项（只读）：数据来自内嵌 WebView 打开的
 * `https://mooc1-api.chaoxing.com/work/stu-work` 页面 DOM，仅取 4 个字段 + 去重键。
 *
 * 语义说明：
 * - [status] 原样保留（「未交」「未提交」「待批阅」「已完成」等），判定用 [finished]；
 * - [leftTime] 是页面上的剩余时间文案（「剩余 3 天 2 小时」「已过期」「2026-10-25 23:59」），
 *   仅用于分组/排序，解析失败不影响展示。
 */
data class HomeworkItem(
    val course: String,
    val title: String,
    val status: String,
    val leftTime: String,
    val raw: String = "",
    /** 页面原始顺序（用于「已完成」组按页面顺序展示；学习通不返回提交时间）。 */
    val seq: Int = 0,
    /** 行内完整文本（含页面可能展示的发布日期；用于按学期归属过滤）。 */
    val rowText: String = ""
) {
    /** 已完成/待批阅 = 无需再交。 */
    val finished: Boolean get() = status.contains("已完成") || status.contains("待批阅")

    /** 去重键：优先用行 data 里的 taskrefId 参数串，退化到「课程+作业名」。 */
    val key: String get() = raw.ifBlank { "$course|$title|$leftTime" }
}

/** 作业分组（分组名即展示文案）。 */
enum class HomeworkBucket(val title: String) {
    URGENT("即将截止"),
    PENDING("待提交"),
    EXPIRED("已截止"),
    DONE("已完成"),
    OTHER("其他课程")
}

data class HomeworkGroup(val bucket: HomeworkBucket, val items: List<HomeworkItem>)

/** 作业列表的解析 / 分组 / 缓存编解码（纯 Kotlin，可 JVM 单测）。 */
object HomeworkList {

    /** 一排文案里的可能格式：绝对日期（2026-10-25 23:59 / 2026/10/25 / 2026年10月25日）。 */
    private val ABS_DATE = Regex("""(\d{4})[-/.年](\d{1,2})[-/.月](\d{1,2})日?(?:\s+(\d{1,2}):(\d{2}))?""")

    /** 只取日期部分（用于学期归属判断）。 */
    private val DATE_ALL = Regex("""(\d{4})[-/.年](\d{1,2})[-/.月](\d{1,2})日?""")

    /**
     * 解析 WebView `evaluateJavascript` 的回调值。
     * 注意：JS 里 `JSON.stringify(list)` 返回的是字符串，回调值会被再编码一层（形如 `"[{...}]"`），
     * 所以先用 JSONTokener 解一层；解析失败返回空列表（页面改版/未登录都走这个分支）。
     */
    fun parseJs(raw: String?): List<HomeworkItem> {
        if (raw.isNullOrBlank() || raw == "null") return emptyList()
        val text = runCatching {
            val v = org.json.JSONTokener(raw).nextValue()
            if (v is String) v else raw
        }.getOrDefault(raw)
        return parseArray(text)
    }

    /** 解析 JSON 数组文本；空标题且空课程的行丢弃，按 [HomeworkItem.key] 去重。 */
    fun parseArray(json: String?): List<HomeworkItem> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            val out = ArrayList<HomeworkItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val title = o.optString("title").trim()
                val course = o.optString("course").trim()
                if (title.isEmpty() && course.isEmpty()) continue
                out += HomeworkItem(
                    course = course,
                    title = title,
                    status = o.optString("status").trim(),
                    leftTime = o.optString("leftTime").trim(),
                    raw = o.optString("raw").trim(),
                    seq = i,
                    rowText = o.optString("rowText").trim()
                )
            }
            out.distinctBy { it.key }
        }.getOrDefault(emptyList())
    }

    /**
     * 分组（空组不返回，顺序固定）：
     * 即将截止（≤24h 未交）→ 待提交（>24h/截止未知 未交）→ 已截止（未交但已过期）
     * → 已完成（已完成/待批阅）→ 其他课程（非本学期课程，全部状态都放这里）。
     *
     * 学期归属判定（按「是否还在提交期内」优先）：
     * 1. 行内有剩余时间（未过期）→ 本学期（有剩余时间说明是新布置的作业，不依赖课程名）；
     * 2. 无剩余时间但有行内日期：全部早于「开学日−7 天」→ 其他课程；有学期内日期 → 本学期；
     * 3. 无剩余时间也无日期：课表课程名比较（归一后全等；页面截断允许短名≥5 字、长度差≤2 的前缀匹配）；
     * 4. 课表与开学日都没有 → 不做「其他课程」分组。
     *
     * @param currentCourses 当前课表的课程名（为空表示无法判断、不产生「其他课程」组）
     * @param semesterStartEpochDay 本学期开学日的 epochDay（为空表示无法判断）
     */
    fun groups(
        items: List<HomeworkItem>,
        nowMs: Long = System.currentTimeMillis(),
        currentCourses: Collection<String> = emptyList(),
        semesterStartEpochDay: Long? = null
    ): List<HomeworkGroup> {
        val names = currentCourses.mapNotNull { normalizeCourse(it).takeIf(String::isNotBlank) }
        val canDetect = names.isNotEmpty() || semesterStartEpochDay != null
        val (other, mine) = if (!canDetect) {
            emptyList<HomeworkItem>() to items
        } else {
            items.partition { !isCurrentSemesterItem(it, nowMs, semesterStartEpochDay, names) }
        }

        val urgent = ArrayList<HomeworkItem>()
        val pending = ArrayList<HomeworkItem>()
        val expired = ArrayList<HomeworkItem>()
        val done = ArrayList<HomeworkItem>()
        for (i in mine) {
            val rem = remainingMinutes(i.leftTime, nowMs)
            when {
                i.finished -> done += i
                rem != null && rem < 0 -> expired += i
                rem != null && rem <= 1440 -> urgent += i
                else -> pending += i
            }
        }

        fun byTime(list: List<HomeworkItem>) = list.sortedWith(
            compareBy({ remainingMinutes(it.leftTime, nowMs) ?: Int.MAX_VALUE }, { it.course }, { it.title })
        )

        return listOfNotNull(
            HomeworkGroup(HomeworkBucket.URGENT, byTime(urgent)).takeIf { it.items.isNotEmpty() },
            HomeworkGroup(HomeworkBucket.PENDING, byTime(pending)).takeIf { it.items.isNotEmpty() },
            HomeworkGroup(HomeworkBucket.EXPIRED, byTime(expired)).takeIf { it.items.isNotEmpty() },
            // 已完成：学习通列表不返回提交时间，只能按页面原始顺序（服务端顺序）展示
            HomeworkGroup(HomeworkBucket.DONE, done.sortedBy { it.seq }).takeIf { it.items.isNotEmpty() },
            HomeworkGroup(HomeworkBucket.OTHER, other.sortedWith(compareBy({ it.course }, { it.title })))
                .takeIf { it.items.isNotEmpty() }
        )
    }

    /**
     * 本学期课程判定：
     * 有剩余时间（未过期）→ 新布置作业，直接算本学期；
     * 否则再看行内日期（全部早于开学日−7 天 = 上学期遗留）；无日期才用课表课程名比较。
     */
    private fun isCurrentSemesterItem(
        item: HomeworkItem,
        nowMs: Long,
        semesterStartEpochDay: Long?,
        tableNames: List<String>
    ): Boolean {
        // 1) 有剩余时间 = 还在提交期内，说明是新布置的本学期作业（不依赖课程名）
        val rem = remainingMinutes(item.leftTime, nowMs)
        if (rem != null && rem >= 0) return true

        // 2) 无剩余时间：行内日期能判断时以日期为准
        if (semesterStartEpochDay != null) {
            val dates = (datesIn(item.rowText) + datesIn(item.leftTime)).distinct()
            if (dates.isNotEmpty()) {
                return dates.any { it >= semesterStartEpochDay - 7 }
            }
        }

        // 3) 无日期：作业课程名与课表课程名比较
        val c = normalizeCourse(item.course)
        if (c.isBlank()) return true
        if (tableNames.isEmpty()) return true   // 无法比较时不做归并
        return matchesCourse(item.course, tableNames)
    }

    /** 从文案里提取所有日期（epochDay）：2026-10-25 / 2026/10/25 / 2026年10月25日。 */
    fun datesIn(text: String): List<Long> {
        if (text.isBlank()) return emptyList()
        return DATE_ALL.findAll(text).mapNotNull { m ->
            runCatching {
                LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
                    .toEpochDay()
            }.getOrNull()
        }.toList()
    }

    /** 未完成且截止时间已过（含「已过期/已截止/已结束」文案与过去的绝对日期）。 */
    fun isExpired(item: HomeworkItem, nowMs: Long): Boolean {
        if (item.finished) return false
        val rem = remainingMinutes(item.leftTime, nowMs) ?: return false
        return rem < 0
    }

    /**
     * 由「剩余时间」文案推算展示用截止时间（精确到分钟）。
     * 文案只有天/小时/分钟粒度，所以推算值是近似值；解析失败或已过期无法推算时返回 null。
     */
    fun dueText(leftTime: String, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String? {
        val rem = remainingMinutes(leftTime, nowMs, zone) ?: return null
        if (rem < 0) return null
        return runCatching {
            val due = Instant.ofEpochMilli(nowMs + rem * 60_000L).atZone(zone)
            val nowYear = Instant.ofEpochMilli(nowMs).atZone(zone).year
            val fmt = if (due.year == nowYear) {
                DateTimeFormatter.ofPattern("MM-dd HH:mm")
            } else {
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            }
            due.format(fmt)
        }.getOrNull()
    }

    /**
     * 课程名归一：去括号内容、标点/空白、书名号，去尾部省略号并小写。
     * 页面上的课程名可能被服务端截断成「《算法设计与分...》」，这里去掉「...」后用前缀匹配。
     */
    fun normalizeCourse(name: String): String {
        var s = name.trim()
        s = s.replace(Regex("""[（(【\[][^）)】\]]*[）)】\]]"""), "")
        s = s.replace(Regex("""[《》\s·・,，.。:：;；!！?？'"“”‘’—\-_/\\|]"""), "")
        s = s.replace(Regex("""[.…]+$"""), "")
        return s.lowercase()
    }

    /**
     * 课程是否属于当前课表：归一后**全等**才直接算匹配；前缀匹配只用于「页面截断」场景，
     * 且要求短名 ≥5 字、长度差 ≤2（避免「大学物理实验」被「大学物理」误匹配）。
     */
    private fun matchesCourse(course: String, normalized: List<String>): Boolean {
        val c = normalizeCourse(course)
        if (c.length < 2) return true
        return normalized.any { n ->
            if (n.length < 2) return@any false
            if (c == n) return@any true
            val short = if (c.length <= n.length) c else n
            val long = if (c.length <= n.length) n else c
            short.length >= 5 && long.length - short.length <= 2 && long.startsWith(short)
        }
    }

    /**
     * 剩余时间文案 → 分钟数：`剩余 3 天 2 小时`=4440、`3小时20分`=200、`已过期`=-1、
     * 绝对日期（`2026-10-25 23:59`）按本机时区换算（无时刻按当天 23:59）；
     * 无法识别返回 null（不参与紧急/过期判定）。
     */
    fun remainingMinutes(leftTime: String, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Int? {
        val text = leftTime.trim()
        if (text.isEmpty()) return null
        if (text.contains("过期") || text.contains("已结束") || text.contains("已截止")) return -1

        ABS_DATE.find(text)?.let { m ->
            runCatching {
                val date = LocalDate.of(
                    m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()
                )
                val time = if (m.groupValues[4].isEmpty()) LocalTime.of(23, 59)
                else LocalTime.of(m.groupValues[4].toInt(), m.groupValues[5].toInt())
                val target = LocalDateTime.of(date, time).atZone(zone).toInstant().toEpochMilli()
                return ((target - nowMs) / 60_000L).toInt()
            }
        }

        var minutes = 0
        var matched = false
        Regex("""(\d+)\s*天""").find(text)?.let { minutes += it.groupValues[1].toInt() * 1440; matched = true }
        Regex("""(\d+)\s*小时""").find(text)?.let { minutes += it.groupValues[1].toInt() * 60; matched = true }
        Regex("""(\d+)\s*分""").find(text)?.let { minutes += it.groupValues[1].toInt(); matched = true }
        return if (matched) minutes else null
    }

    /** 列表缓存编码（带抓取时间，供页面显示「更新于」）。 */
    fun encode(items: List<HomeworkItem>, fetchedAtMs: Long): String = JSONObject().apply {
        put("version", 1)
        put("fetchedAt", fetchedAtMs)
        put("items", JSONArray().apply {
            items.forEach { i ->
                put(JSONObject().apply {
                    put("course", i.course)
                    put("title", i.title)
                    put("status", i.status)
                    put("leftTime", i.leftTime)
                    put("raw", i.raw)
                    put("seq", i.seq)
                    put("rowText", i.rowText)
                })
            }
        })
    }.toString()

    /** 解码缓存；格式损坏返回 null（调用方按「无缓存」处理，不抛异常）。 */
    fun decode(text: String?): Pair<List<HomeworkItem>, Long>? {
        if (text.isNullOrBlank()) return null
        return runCatching {
            val root = JSONObject(text)
            val arr = root.optJSONArray("items") ?: JSONArray()
            val out = ArrayList<HomeworkItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out += HomeworkItem(
                    course = o.optString("course"),
                    title = o.optString("title"),
                    status = o.optString("status"),
                    leftTime = o.optString("leftTime"),
                    raw = o.optString("raw"),
                    seq = o.optInt("seq", 0),
                    rowText = o.optString("rowText")
                )
            }
            out to root.optLong("fetchedAt", 0L)
        }.getOrNull()
    }
}
