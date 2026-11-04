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
 * 学习通作业列表项（只读）：数据来自学习通**电脑版页面**（课程列表 → 课程主页 → 作业列表片段），
 * 作业详情 URL 由电脑版作业列表行直接给出（服务端生成，含有效 `enc`），App 不自己拼参数。
 *
 * 语义说明：
 * - [status] 原样保留（「未交」「未完成」「待批阅」「已完成」等），判定用 [finished]；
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

/** 作业状态分组（分组名即展示文案，顺序固定：待提交 → 已完成 → 未完成）。 */
enum class HomeworkBucket(val title: String) {
    PENDING("待提交"),
    DONE("已完成"),
    MISSED("未完成")
}

/**
 * 作业分组（M100）：状态分组（[bucket] 非空）或课程分组（[course] 非空）。
 * 作业页先按状态列三行，再按课程名逐门列出（同一门课的作业会同时出现在状态分组和课程分组里）。
 * [key] 供列表 key / 展开状态使用。
 */
data class HomeworkGroup(
    val bucket: HomeworkBucket? = null,
    val course: String = "",
    val items: List<HomeworkItem>
) {
    val key: String get() = bucket?.let { "status:" + it.name } ?: "course:$course"
    val title: String get() = bucket?.title ?: course
    val isCourse: Boolean get() = bucket == null
}

/** 作业列表的解析 / 分组 / 缓存编解码（纯 Kotlin，可 JVM 单测）。 */
object HomeworkList {

    /** 一排文案里的可能格式：绝对日期（2026-10-25 23:59 / 2026/10/25 / 2026年10月25日）。 */
    private val ABS_DATE = Regex("""(\d{4})[-/.年](\d{1,2})[-/.月](\d{1,2})日?(?:\s+(\d{1,2}):(\d{2}))?""")

    // 以下正则/格式化器原先每次调用都 new：分组排序（O(n log n) 次比较）与每行渲染都会放大成上千个对象，提前编译复用。
    private val RE_REMAIN_DAYS = Regex("""(\d+)\s*天""")
    private val RE_REMAIN_HOURS = Regex("""(\d+)\s*小时""")
    private val RE_REMAIN_MINUTES = Regex("""(\d+)\s*分""")
    private val RE_COURSE_BRACKETS = Regex("""[（(【\[][^）)】\]]*[）)】\]]""")
    private val RE_COURSE_PUNCT = Regex("""[《》\s·・,，.。:：;；!！?？'"“”‘’—\-_/\\|]""")
    private val RE_COURSE_ELLIPSIS = Regex("""[.…]+$""")
    private val FMT_MD_HM = DateTimeFormatter.ofPattern("MM-dd HH:mm")
    private val FMT_YMD_HM = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    /** Collator 非线程安全：分组排序可能在组合期/后台线程调用，按线程缓存一份，避免每次比较都 getInstance。 */
    private val COURSE_NAME_COLLATOR = object : ThreadLocal<java.text.Collator>() {
        override fun initialValue(): java.text.Collator =
            java.text.Collator.getInstance(java.util.Locale.CHINA).apply {
                strength = java.text.Collator.PRIMARY
            }
    }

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
     * 1. 待提交：未交且还有剩余时间（含截止未知）；
     * 2. 已完成：已完成/待批阅；
     * 3. 未完成：过了截止时间还没交（页面给「已过期/已截止」或过去的绝对日期）；
     * 4~n. 课程分组：所有作业按课程名归类，**按课程名首字母（中文按拼音）排序**（M108）。
     *
     * [extraCourses]：还没有任何作业、但需要显示出来的课程（M108：用户手动恢复的「自动归档空课程」），
     * 会作为 0 项的空课程分组追加，排序规则同上。
     *
     * M101 起不再做学期过滤：学习通里全部课程的作业都显示，往年课程的作业由用户手动归档。
     */
    fun groups(
        items: List<HomeworkItem>,
        nowMs: Long = System.currentTimeMillis(),
        extraCourses: List<String> = emptyList()
    ): List<HomeworkGroup> {
        val pending = ArrayList<HomeworkItem>()
        val done = ArrayList<HomeworkItem>()
        val missed = ArrayList<HomeworkItem>()
        for (i in items) {
            val rem = remainingMinutes(i.leftTime, nowMs)
            when {
                i.finished -> done += i
                rem != null && rem < 0 -> missed += i
                else -> pending += i
            }
        }

        fun byTime(list: List<HomeworkItem>) = list.sortedWith(
            compareBy({ remainingMinutes(it.leftTime, nowMs) ?: Int.MAX_VALUE }, { it.course }, { it.title })
        )

        val statusGroups = listOfNotNull(
            HomeworkGroup(HomeworkBucket.PENDING, items = byTime(pending)).takeIf { it.items.isNotEmpty() },
            // 已完成：学习通列表不返回提交时间，只能按页面原始顺序（服务端顺序）展示
            HomeworkGroup(HomeworkBucket.DONE, items = done.sortedBy { it.seq }).takeIf { it.items.isNotEmpty() },
            HomeworkGroup(HomeworkBucket.MISSED, items = byTime(missed)).takeIf { it.items.isNotEmpty() }
        )

        // 课程分组：按课程名首字母（中文拼音）排序；组内未交的按截止时间、已完成的按页面顺序
        val byCourse = items.groupBy { it.course.trim().ifBlank { "未命名课程" } }
        val courseGroups = byCourse
            .map { (course, list) ->
                HomeworkGroup(
                    course = course,
                    items = list.filter { !it.finished }.sortedWith(
                        compareBy({ remainingMinutes(it.leftTime, nowMs) ?: Int.MAX_VALUE }, { it.title })
                    ) + list.filter { it.finished }.sortedBy { it.seq }
                )
            }
            .toMutableList()
        // 没有任何作业但需要显示的课程（用户恢复的自动归档空课程）
        for (name in extraCourses) {
            val n = name.trim()
            if (n.isBlank() || byCourse.containsKey(n)) continue
            if (courseGroups.any { it.course == n }) continue
            courseGroups += HomeworkGroup(course = n, items = emptyList())
        }
        val sortedCourses = courseGroups.sortedWith(
            Comparator { a, b -> compareCourseNames(a.course, b.course) }
        )

        return statusGroups + sortedCourses
    }

    /**
     * 课程名首字母排序（M108）：中文用 `Collator(Locale.CHINA)` 按拼音比较，
     * 非中文/相同拼音再按原字符串；比较器每次新建（`Collator` 非线程安全）。
     */
    fun compareCourseNames(a: String, b: String): Int = runCatching {
        val collator = COURSE_NAME_COLLATOR.get()!!
        val r = collator.compare(a, b)
        if (r != 0) r else a.compareTo(b)
    }.getOrDefault(a.compareTo(b))

    /** 按首字母（中文拼音）排序一份课程名列表（M108，供「已归档」等列表复用）。 */
    fun sortCourseNames(names: Collection<String>): List<String> =
        names.toList().sortedWith(Comparator { a, b -> compareCourseNames(a, b) })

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
            val fmt = if (due.year == nowYear) FMT_MD_HM else FMT_YMD_HM
            due.format(fmt)
        }.getOrNull()
    }

    /**
     * 课程名归一：去括号内容、标点/空白、书名号，去尾部省略号并小写。
     * 页面上的课程名可能被服务端截断成「《算法设计与分...》」，这里去掉「...」后用前缀匹配。
     */
    fun normalizeCourse(name: String): String {
        var s = name.trim()
        s = s.replace(RE_COURSE_BRACKETS, "")
        s = s.replace(RE_COURSE_PUNCT, "")
        s = s.replace(RE_COURSE_ELLIPSIS, "")
        return s.lowercase()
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
        RE_REMAIN_DAYS.find(text)?.let { minutes += it.groupValues[1].toInt() * 1440; matched = true }
        RE_REMAIN_HOURS.find(text)?.let { minutes += it.groupValues[1].toInt() * 60; matched = true }
        RE_REMAIN_MINUTES.find(text)?.let { minutes += it.groupValues[1].toInt(); matched = true }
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

// ---------------- 学习通电脑版（PC）页面解析（纯 Kotlin，可 JVM 单测） ----------------

/** 电脑版课程列表解析结果（cpi=personId；enc=课程级加密串，部分模板在列表行上就有）。 */
data class PcCourse(
    val courseId: String,
    val classId: String,
    val name: String,
    val cpi: String = "",
    val enc: String = ""
)

/** 电脑版作业列表行（[raw] 即该作业的电脑版详情页 URL，由服务端生成）。 */
data class PcWork(
    val title: String,
    val status: String,
    val leftTime: String,
    val raw: String,
    val rowText: String
)

/**
 * 「按课程」作业列表缓存的编解码（M102，纯 Kotlin，可 JVM 单测）。
 *
 * 作业列表缓存以前只在内存里，App 每次重启都要把每门课重新请求一遍（约 2 个请求/课程），
 * 课程多了就很容易被学习通 202 反爬。落盘后重启也能复用，只需要补充真正过期的课程。
 * key = 缓存键（M103 起为 `id:courseId|classId` 或 `name:课程名`），value = 抓取时间 + 该课程的作业列表。
 */
object HomeworkWorksCacheCodec {

    private const val VERSION = 1

    data class Entry(val at: Long, val works: List<PcWork>)

    fun encode(entries: Map<String, Entry>): String = JSONObject().apply {
        put("version", VERSION)
        put("courses", JSONArray().apply {
            entries.forEach { (name, e) ->
                put(JSONObject().apply {
                    put("course", name)
                    put("at", e.at)
                    put("works", JSONArray().apply {
                        e.works.forEach { w ->
                            put(
                                JSONArray()
                                    .put(w.title).put(w.status).put(w.leftTime).put(w.raw).put(w.rowText)
                            )
                        }
                    })
                })
            }
        })
    }.toString()

    /** 解码并丢掉超过 [ttlMs] 的课程；坏数据按「没有缓存」处理（不影响列表显示）。 */
    fun decode(text: String?, ttlMs: Long, nowMs: Long = System.currentTimeMillis()): Map<String, Entry> {
        if (text.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(text)
            val arr = root.optJSONArray("courses") ?: return emptyMap()
            val out = LinkedHashMap<String, Entry>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("course").trim()
                val at = o.optLong("at", 0L)
                if (name.isBlank() || at <= 0L || nowMs - at > ttlMs) continue
                val wArr = o.optJSONArray("works") ?: JSONArray()
                val works = ArrayList<PcWork>(wArr.length())
                for (j in 0 until wArr.length()) {
                    val a = wArr.optJSONArray(j) ?: continue
                    works += PcWork(
                        title = a.optString(0),
                        status = a.optString(1),
                        leftTime = a.optString(2),
                        raw = a.optString(3),
                        rowText = a.optString(4)
                    )
                }
                out[name] = Entry(at, works)
            }
            out
        }.getOrDefault(emptyMap())
    }
}

/**
 * 学习通电脑版页面的 HTML 解析：
 * 1. [parseCourseList]：`mooc2-ans/visit/courses/list` 课程列表 → 课程/班级 id + 课程名；
 * 2. [parseHiddenInputs]：课程主页（`visit/stucoursemiddle`）里的隐藏字段 → `cpi` / `workEnc`；
 * 3. [parseWorkList]：作业列表片段（`mooc2/work/list` 返回的 `<ul><li data=…>`）→ 作业 + 详情 URL；
 * 4. [isLoginPage]：判断响应是否登录页（会话失效）。
 */
object PcHomeworkParser {

    // 解析热路径上的正则/属性正则全部提前编译：原先每条 <li>/每门课都会 new 数个 Regex（一次列表解析上千个对象）。
    private val ATTR_REGEX_CACHE =
        java.util.concurrent.ConcurrentHashMap<String, Triple<Regex, Regex, Regex>>()
    private val RE_TITLE_60 = Regex("""title="([^"]{2,60})"""")
    private val RE_TITLE_40 = Regex("""title="([^"]{2,40})"""")
    private val RE_ANCHOR = Regex(
        """<a\b([^>]*)>([\s\S]*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val RE_COURSE_ID = Regex("""courseid=(\d+)""", RegexOption.IGNORE_CASE)
    private val RE_CLAZZ_ID = Regex("""clazzid=(\d+)""", RegexOption.IGNORE_CASE)
    private val RE_INPUT = Regex("""<input\b([^>]*)>""", RegexOption.IGNORE_CASE)
    private val RE_LI = Regex(
        """<li\b([^>]*)>([\s\S]*?)</li>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val RE_REMAIN_DHM = Regex("""剩余\s*[\d ]+\s*天(?:[\d ]+小时)?(?:[\d ]+分)?""")
    private val RE_REMAIN_HM = Regex("""剩余\s*[\d ]+小时(?:[\d ]+分)?""")
    private val RE_ABS_DATE = Regex("""\d{4}[-/.年]\d{1,2}[-/.月]\d{1,2}日?(?:\s+\d{1,2}:\d{2})?""")
    private val RE_LOGIN_TITLE = Regex("""<title>\s*登录""")
    private val RE_SCRIPT = Regex("""<script[\s\S]*?</script>""", RegexOption.IGNORE_CASE)
    private val RE_STYLE = Regex("""<style[\s\S]*?</style>""", RegexOption.IGNORE_CASE)
    private val RE_TAG = Regex("<[^>]*>")
    private val RE_WS = Regex("""\s+""")

    private fun attrRegex(name: String): Triple<Regex, Regex, Regex> = ATTR_REGEX_CACHE.getOrPut(name) {
        val n = Regex.escape(name)
        Triple(
            Regex("""\b$n\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE),
            Regex("""\b$n\s*=\s*'([^']*)'""", RegexOption.IGNORE_CASE),
            Regex("""\b$n\s*=\s*([^\s>]+)""", RegexOption.IGNORE_CASE)
        )
    }

    private fun attr(tag: String, name: String): String? {
        val (dq, sq, bare) = attrRegex(name)
        dq.find(tag)?.let { return it.groupValues[1] }
        sq.find(tag)?.let { return it.groupValues[1] }
        bare.find(tag)?.let { return it.groupValues[1] }
        return null
    }

    /** HTML → 纯文本（去脚本/样式/标签、解常用实体、压缩空白）。 */
    fun htmlToText(html: String): String = html
        .replace(RE_SCRIPT, " ")
        .replace(RE_STYLE, " ")
        .replace(RE_TAG, " ")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace(RE_WS, " ")
        .trim()

    /**
     * 课程列表 HTML → 课程。兼容两种模板：
     * 1. PC 课程列表接口（POST `visit/courselistdata`）返回的 `<li class="course …" courseId=… clazzId=… personId=… enc=…>`；
     * 2. 旧模板：`<a href="…stucoursemiddle?courseid=…&clazzid=…">课程名</a>`。
     */
    fun parseCourseList(html: String): List<PcCourse> {
        val out = ArrayList<PcCourse>()
        // 模板 1：<li class="course …">
        var from = 0
        while (true) {
            val idx = html.indexOf("<li class=\"course ", from)
            if (idx < 0) break
            val end = html.indexOf("</li>", idx).let { if (it < 0) html.length else it }
            val chunk = html.substring(idx, end)
            from = end + 5
            val courseId = attr(chunk, "courseId")?.takeIf { it.isNotBlank() } ?: continue
            val classId = attr(chunk, "clazzId")?.takeIf { it.isNotBlank() } ?: continue
            val cpi = attr(chunk, "personId").orEmpty()
            val enc = attr(chunk, "enc").orEmpty()
            var name = attr(chunk, "title")?.takeIf { it.isNotBlank() } ?: ""
            if (name.isBlank()) {
                name = RE_TITLE_60
                    .findAll(chunk).map { it.groupValues[1].trim() }.firstOrNull { it.isNotBlank() }.orEmpty()
            }
            if (name.isBlank()) continue
            out += PcCourse(courseId, classId, name, cpi, enc)
        }
        // 模板 2：旧版课程列表链接
        for (m in RE_ANCHOR.findAll(html)) {
            val attrs = m.groupValues[1]
            val inner = m.groupValues[2]
            val url = attr(attrs, "href") ?: attr(attrs, "data-url") ?: continue
            if (url.isBlank()) continue
            val courseId = RE_COURSE_ID.find(url)?.groupValues?.get(1) ?: continue
            val classId = RE_CLAZZ_ID.find(url)?.groupValues?.get(1) ?: continue
            if (out.any { it.courseId == courseId && it.classId == classId }) continue
            var name = attr(attrs, "title")?.takeIf { it.isNotBlank() }
                ?: attr(attrs, "data-title")?.takeIf { it.isNotBlank() }
                ?: htmlToText(inner)
            if (name.isBlank() || name == "课程" || name == "进入课程") {
                val win = html.substring(
                    (m.range.first - 300).coerceAtLeast(0),
                    (m.range.last + 300).coerceAtMost(html.length)
                )
                name = RE_TITLE_40
                    .findAll(win)
                    .map { it.groupValues[1].trim() }
                    .firstOrNull { it.isNotBlank() && it != "课程" && it != "进入课程" }
                    ?: name
            }
            if (name.isBlank()) continue
            out += PcCourse(courseId, classId, name)
        }
        return out.distinctBy { it.courseId + "|" + it.classId }
    }

    /** 课程主页 HTML → 隐藏字段（`cpi` / `workEnc` / `enc` 等）。 */
    fun parseHiddenInputs(html: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (m in RE_INPUT.findAll(html)) {
            val attrs = m.groupValues[1]
            if (!attr(attrs, "type").equals("hidden", ignoreCase = true)) continue
            val name = attr(attrs, "name")?.trim().orEmpty()
            if (name.isBlank()) continue
            out[name] = attr(attrs, "value").orEmpty()
        }
        return out
    }

    /** 作业列表 HTML 片段 → 作业（`<li data="…work/task?…" aria-label="作业名 ; 状态">`）。 */
    fun parseWorkList(html: String): List<PcWork> {
        val out = ArrayList<PcWork>()
        for (m in RE_LI.findAll(html)) {
            val attrs = m.groupValues[1]
            val inner = m.groupValues[2]
            val raw = (attr(attrs, "data") ?: attr(attrs, "data-url") ?: attr(attrs, "data-href"))
                .orEmpty().trim()
                .replace("&amp;", "&")
            if (!raw.contains("/work/")) continue
            val text = htmlToText(inner)
            val aria = attr(attrs, "aria-label").orEmpty().replace("&nbsp;", " ")
            val parts = aria.split(';', '；').map { it.trim() }.filter { it.isNotEmpty() }
            val title = parts.firstOrNull()?.takeIf { it.isNotBlank() } ?: text.take(40).trim()
            if (title.isBlank()) continue
            val status = parts.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?: listOf("待批阅", "未完成", "未交", "已完成").firstOrNull { text.contains(it) }.orEmpty()
            val leftTime = RE_REMAIN_DHM.find(text)?.value
                ?: RE_REMAIN_HM.find(text)?.value
                ?: RE_ABS_DATE.find(text)?.value
                ?: ""
            out += PcWork(title = title, status = status, leftTime = leftTime, raw = raw, rowText = text)
        }
        return out.distinctBy { it.raw }
    }

    /** 响应体是否学习通登录页（会话失效时课程/作业页面会被跳到登录）。 */
    fun isLoginPage(html: String): Boolean =
        html.contains("passport2.chaoxing.com") || html.contains("fanyalogin") ||
            RE_LOGIN_TITLE.containsMatchIn(html)
}
