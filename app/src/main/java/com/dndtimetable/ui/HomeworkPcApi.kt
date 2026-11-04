package com.dndtimetable.ui

import android.webkit.CookieManager
import com.dndtimetable.data.HomeworkWorksCache
import com.dndtimetable.di.AppGraph
import com.dndtimetable.domain.HomeworkArchiveState
import com.dndtimetable.domain.HomeworkItem
import com.dndtimetable.domain.HomeworkList
import com.dndtimetable.domain.HomeworkWorksCacheCodec
import com.dndtimetable.domain.PcCourse
import com.dndtimetable.domain.PcHomeworkParser
import com.dndtimetable.domain.PcWork
import com.dndtimetable.system.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val PC_HOME_URL = "https://mooc1.chaoxing.com/"

/** 课程列表（PC，HTML）：v=时间戳，size 一次拉全。 */
private const val PC_COURSE_LIST_URL =
    "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/courses/list?v=%d&start=0&size=500"
private const val PC_COURSE_LIST_URL_ALT =
    "https://mooc2-ans.chaoxing.com/visit/courses/list?v=%d&start=0&size=500"
private const val PC_COURSE_LIST_URL_ALT2 =
    "https://mooc1.chaoxing.com/mooc2-ans/visit/courselistdata?v=%d&rss=1&start=0&size=500"

/** 电脑版页面用桌面 UA。 */
internal const val PC_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

/** 从 URL query 里取参数（只用于 cpi/enc 等参数，不写日志）。 */
private fun queryParam(url: String?, name: String): String? {
    if (url.isNullOrBlank()) return null
    val rawQuery = runCatching { java.net.URI(url).rawQuery }.getOrNull() ?: return null
    for (pair in rawQuery.split('&')) {
        val idx = pair.indexOf('=')
        val key = if (idx >= 0) pair.substring(0, idx) else pair
        if (key != name) continue
        val value = if (idx >= 0) pair.substring(idx + 1) else ""
        return runCatching { java.net.URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
            .takeIf { it.isNotBlank() }
    }
    return null
}

/** 一次 PC HTTP 请求的结果（[antispider] 表示被学习通反爬验证页拦截）。 */
private class PcHttpResult(
    val code: Int,
    val body: String,
    val finalUrl: String,
    val antispider: Boolean = false
)

/** 数据拉取结果：列表 / 需要登录 / 需要人机验证 / 其它错误。 */
internal class PcHomeworkResult(
    val items: List<HomeworkItem>? = null,
    val loginNeeded: Boolean = false,
    val antispider: Boolean = false,
    val antispiderUrl: String = "",
    val error: String? = null,
    /** 只处理了部分课程（被限流或本轮请求配额用完）：刷新时与旧列表按课程合并，不丢已有条目。 */
    val partial: Boolean = false,
    /** 本轮实际处理到的课程名（合并时替换这些课程的旧数据，其它课程沿用旧列表）。 */
    val processedCourses: Set<String> = emptySet(),
    /** 本轮成功处理的课程 → 作业条数（M104：0 条 = 没作业，可自动归档；>0 = 有新作业，可自动恢复）。 */
    val processedWorks: Map<String, Int> = emptyMap(),
    /** 中途被反爬限流（partial 的一种）。 */
    val limited: Boolean = false,
    /** 本轮请求配额用完，剩余课程留到下一次刷新。 */
    val capped: Boolean = false
)

/** 单门课的 enc 参数缓存（避免每次都打开课程页，减少请求触发反爬）。 */
private class PcEncCacheEntry(
    val cpi: String,
    val courseEnc: String,
    val workEnc: String,
    val shellUrl: String,
    val at: Long
)

internal class PcWorksCacheEntry(val at: Long, val works: List<PcWork>)

private class PcCourseWorks(
    val works: List<PcWork>,
    val antispider: Boolean = false,
    val antispiderUrl: String = "",
    /** 来自缓存（这轮没发请求，不占请求配额、不用等间隔）。 */
    val fromCache: Boolean = false,
    /** 这次「成功拿到了作业列表」（含 0 条）；false = 请求失败/页面异常，不能据此判断「这门课没作业」。 */
    val ok: Boolean = true
)

private val pcEncCache = java.util.concurrent.ConcurrentHashMap<String, PcEncCacheEntry>()

/**
 * 作业列表缓存（M102/M103）：
 * - [pcWorksCache]：key = `courseId|classId`（同一门课名可能对应多个班级/学期，必须用 id 区分，否则会互相覆盖、丢作业）；
 * - [pcWorksCacheByName]：key = 课程名，只由「整表缓存预热」写入，作为重启后还没拿到课程 id 时的兜底；
 *   同名课程（同一门课出现在多个班级）不使用名称兜底，必须各自联网抓，避免少抓。
 */
internal val pcWorksCache = java.util.concurrent.ConcurrentHashMap<String, PcWorksCacheEntry>()
internal val pcWorksCacheByName = java.util.concurrent.ConcurrentHashMap<String, PcWorksCacheEntry>()
private const val PC_ENC_TTL_MS = 6 * 3600_000L     // 课程 enc/workEnc：6 小时内复用（M95 全课程抓取后减少请求）
private const val PC_WORKS_TTL_MS = 30 * 60_000L    // 作业列表：30 分钟内复用；抓取失败（反爬/网络）的课不入缓存，下次刷新会重试
                                                    // （提交后会主动清缓存，保证状态立刻刷新）
private const val PC_COURSE_LIST_POST_URL = "https://mooc1-1.chaoxing.com/visit/courselistdata"

private fun pcCourseKey(course: PcCourse): String = course.courseId + "|" + course.classId

// ---------------- 课程参数（cpi/enc/workEnc）缓存落盘（M95） ----------------
// 以前这些参数只缓存在内存里，App 每次重启都要把每门课的课程页重新请求一遍（每门 2~3 个请求），
// 课程一多就很容易触发学习通反爬。落盘后重启也能复用，只发「作业列表」1 个请求/课程。

private var pcEncCacheLoaded = false

private fun pcEncPrefs(): android.content.SharedPreferences? = runCatching {
    AppGraph.appContext.getSharedPreferences("pc_enc_cache", android.content.Context.MODE_PRIVATE)
}.getOrNull()

private fun ensurePcEncCacheLoaded() {
    if (pcEncCacheLoaded) return
    pcEncCacheLoaded = true
    runCatching {
        val raw = pcEncPrefs()?.getString("data", null) ?: return
        val o = JSONObject(raw)
        val now = System.currentTimeMillis()
        o.keys().forEach { k ->
            val a = o.optJSONArray(k) ?: return@forEach
            val at = a.optLong(4)
            if (now - at <= PC_ENC_TTL_MS && a.optString(2).isNotBlank()) {
                pcEncCache[k] = PcEncCacheEntry(a.optString(0), a.optString(1), a.optString(2), a.optString(3), at)
            }
        }
        if (pcEncCache.isNotEmpty()) AppLog.a("作业PC 课程参数缓存恢复 ${pcEncCache.size} 门")
    }
}

private fun persistPcEncCache() {
    runCatching {
        val sp = pcEncPrefs() ?: return
        val now = System.currentTimeMillis()
        val o = JSONObject()
        pcEncCache.entries.forEach { (k, v) ->
            if (now - v.at > PC_ENC_TTL_MS) return@forEach
            o.put(k, org.json.JSONArray().put(v.cpi).put(v.courseEnc).put(v.workEnc).put(v.shellUrl).put(v.at))
        }
        sp.edit().putString("data", o.toString()).apply()
    }
}

// ---------------- M102：作业请求节流（反爬主要靠「少发请求 + 别扎堆」） ----------------

/** 自动刷新最小间隔：页面反复进出/左右滑动切页时不再每次都抓一遍。 */
internal const val HW_AUTO_REFRESH_MIN_MS = 10 * 60_000L

/** 触发反爬（202）后的冷却时间：期间自动刷新一律不发请求，手动刷新可立即重试。 */
internal const val HW_ANTI_COOLDOWN_MS = 15 * 60_000L

/** 每轮刷新「真正发请求」的课程上限：剩下的留到下一次刷新（旧列表照常显示，不丢数据）。 */
private const val HW_MAX_NET_COURSES_PER_PASS = 10

/** 同一轮里两门课之间的间隔（毫秒）：学习通对短时间内的连续请求非常敏感。 */
private const val HW_NET_COURSE_GAP_MS = 1_800L

private var hwAntiCooldownUntil = -1L   // -1 = 还没从磁盘读过

private fun hwThrottlePrefs(): android.content.SharedPreferences? = runCatching {
    AppGraph.appContext.getSharedPreferences("homework_throttle", android.content.Context.MODE_PRIVATE)
}.getOrNull()

internal fun hwAntiCooldownRemainingMs(nowMs: Long): Long {
    if (hwAntiCooldownUntil < 0L) {
        hwAntiCooldownUntil = hwThrottlePrefs()?.getLong("anti_until", 0L) ?: 0L
    }
    return (hwAntiCooldownUntil - nowMs).coerceAtLeast(0L)
}

internal fun hwSetAntiCooldown(untilMs: Long) {
    hwAntiCooldownUntil = untilMs
    hwThrottlePrefs()?.edit()?.putLong("anti_until", untilMs)?.apply()
}

internal fun hwClearAntiCooldown() {
    hwAntiCooldownUntil = 0L
    hwThrottlePrefs()?.edit()?.remove("anti_until")?.apply()
}

// ---------------- M102：作业列表「按课程」缓存落盘（M102 用课程名，M103 起加课程 id 键） ----------------
// 以前作业列表缓存只在内存里，App 每次重启都要把 27 门课重新抓一遍（每门 2 个请求），
// 学习通很快就 202。落盘后重启也能复用，真正需要请求的课程再按配额分批抓。

private var pcWorksCacheLoaded = false

internal fun ensurePcWorksCacheLoaded() {
    if (pcWorksCacheLoaded) return
    pcWorksCacheLoaded = true
    runCatching {
        val restored = HomeworkWorksCache.load(AppGraph.appContext, PC_WORKS_TTL_MS)
        restored.forEach { (key, e) ->
            val entry = PcWorksCacheEntry(e.at, e.works)
            when {
                key.startsWith("id:") -> pcWorksCache[key.removePrefix("id:")] = entry
                key.startsWith("name:") -> pcWorksCacheByName[key.removePrefix("name:")] = entry
                else -> pcWorksCacheByName[key] = entry   // M102 旧格式：key 直接是课程名
            }
        }
        if (restored.isNotEmpty()) {
            AppLog.a("作业PC 作业缓存恢复 ${pcWorksCache.size} 门（按 id）/ ${pcWorksCacheByName.size} 门（按课名）")
        }
    }
}

private fun persistPcWorksCache() {
    runCatching {
        val now = System.currentTimeMillis()
        val snapshot = HashMap<String, HomeworkWorksCacheCodec.Entry>()
        pcWorksCache.forEach { (key, e) ->
            if (now - e.at <= PC_WORKS_TTL_MS) snapshot["id:$key"] = HomeworkWorksCacheCodec.Entry(e.at, e.works)
        }
        pcWorksCacheByName.forEach { (name, e) ->
            if (now - e.at <= PC_WORKS_TTL_MS) snapshot["name:$name"] = HomeworkWorksCacheCodec.Entry(e.at, e.works)
        }
        HomeworkWorksCache.save(AppGraph.appContext, snapshot)
    }
}

/**
 * 用上次的整表缓存预热「按课名」作业缓存（M102）：列表缓存里的条目按课程名归组塞进去，
 * 30 分钟内重启 App 就完全不用再请求各门课的作业列表，只发 1 个课程列表请求。
 * M103：只当作名称兜底；同名多班级的课程不使用它（必须分别抓，否则会少作业）。
 */
internal fun seedWorksCacheFromItems(items: List<HomeworkItem>, fetchedAtMs: Long) {
    if (fetchedAtMs <= 0L) return
    val now = System.currentTimeMillis()
    if (now - fetchedAtMs > PC_WORKS_TTL_MS) return
    var n = 0
    items.groupBy { it.course.trim() }.forEach { (course, list) ->
        if (course.isBlank() || pcWorksCacheByName.containsKey(course)) return@forEach
        pcWorksCacheByName[course] = PcWorksCacheEntry(
            fetchedAtMs,
            list.map { i -> PcWork(i.title, i.status, i.leftTime, i.raw, i.rowText) }
        )
        n++
    }
    if (n > 0) {
        AppLog.a("作业PC 作业缓存预热 $n 门（用 ${((now - fetchedAtMs) / 60_000).coerceAtLeast(0)} 分钟前的列表）")
    }
}

/** 从课程页 HTML 里取 workEnc（隐藏域或内联字符串两种写法）。 */
private fun extractWorkEnc(body: String): String? {
    if (body.isBlank()) return null
    return PcHomeworkParser.parseHiddenInputs(body)["workEnc"]?.takeIf { it.isNotBlank() }
        ?: Regex("""(?:id|name)="workEnc"[^>]*value="([^"]+)"""", RegexOption.IGNORE_CASE)
            .find(body)?.groupValues?.get(1)
        ?: Regex("""value="([^"]+)"[^>]*(?:id|name)="workEnc"""", RegexOption.IGNORE_CASE)
            .find(body)?.groupValues?.get(1)
}

private fun isAntiSpider(code: Int, finalUrl: String, body: String): Boolean =
    code == 202 || finalUrl.contains("antispiderShowVerify") ||
        body.contains("antispiderShowVerify") || body.contains("antispider")

/** 用系统 HTTP 请求电脑版页面（Cookie 取 WebView 的 CookieManager，等同浏览器登录态）。 */
private suspend fun pcHttpGet(
    url: String,
    referer: String? = null,
    xhr: Boolean = false
): PcHttpResult? = withContext(Dispatchers.IO) {
    runCatching {
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 12_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", PC_UA)
            setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            setRequestProperty("Accept-Encoding", "identity")
            val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
            if (cookie.isNotBlank()) setRequestProperty("Cookie", cookie)
            if (xhr) setRequestProperty("X-Requested-With", "XMLHttpRequest")
            if (!referer.isNullOrBlank()) setRequestProperty("Referer", referer)
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        val finalUrl = conn.url.toString()
        runCatching { conn.disconnect() }
        val anti = isAntiSpider(code, finalUrl, body)
        AppLog.a("作业PC GET ${urlBrief(url)} -> $code len=${body.length} final=${urlBrief(finalUrl)} anti=$anti")
        PcHttpResult(code, body, finalUrl, anti)
    }.onFailure {
        AppLog.w("dndtimetable", "作业PC GET ${urlBrief(url)} 异常 ${it.message?.take(60)}")
    }.getOrNull()
}

/** 用系统 HTTP POST 表单请求电脑版页面（Cookie 同上）。 */
private suspend fun pcHttpPost(
    url: String,
    form: Map<String, String>,
    referer: String? = null
): PcHttpResult? = withContext(Dispatchers.IO) {
    runCatching {
        val encoded = form.entries.joinToString("&") { (k, v) ->
            java.net.URLEncoder.encode(k, "UTF-8") + "=" + java.net.URLEncoder.encode(v, "UTF-8")
        }.toByteArray(Charsets.UTF_8)
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 8_000
            readTimeout = 12_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", PC_UA)
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            setRequestProperty("Accept-Encoding", "identity")
            val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
            if (cookie.isNotBlank()) setRequestProperty("Cookie", cookie)
            if (!referer.isNullOrBlank()) setRequestProperty("Referer", referer)
        }
        conn.outputStream.use { it.write(encoded) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        val finalUrl = conn.url.toString()
        runCatching { conn.disconnect() }
        val anti = isAntiSpider(code, finalUrl, body)
        AppLog.a("作业PC POST ${urlBrief(url)} -> $code len=${body.length} final=${urlBrief(finalUrl)} anti=$anti")
        PcHttpResult(code, body, finalUrl, anti)
    }.onFailure {
        AppLog.w("dndtimetable", "作业PC POST ${urlBrief(url)} 异常 ${it.message?.take(60)}")
    }.getOrNull()
}

/** 拉取电脑版全部作业：课程列表 → 每门课的课程主页（cpi/workEnc）→ 作业列表片段。 */
internal suspend fun fetchPcHomework(
    courseNames: List<String>,
    archivedCourses: Set<String> = emptySet(),
    autoArchivedCourses: Map<String, Long> = emptyMap()
): PcHomeworkResult = withContext(Dispatchers.IO) {
    ensurePcEncCacheLoaded()     // M95：先从磁盘恢复课程参数缓存，减少每门课的页面请求
    ensurePcWorksCacheLoaded()   // M102：作业列表缓存也落盘了，重启后命中的课程不用再请求
    var courses: List<PcCourse> = emptyList()
    var loginSeen = false
    var antiSeen: PcHttpResult? = null
    var lastError: String? = null
    // 主路径：PC 课程列表接口（POST，返回 <li class="course …" courseId/clazzId/personId/enc>）
    val posted = pcHttpPost(
        PC_COURSE_LIST_POST_URL,
        mapOf(
            "courseType" to "1",
            "courseFolderId" to "0",
            "courseFolderSize" to "-1",
            "digest" to "_all"
        ),
        referer = "https://mooc1.chaoxing.com/"
    )
    if (posted != null) {
        if (posted.antispider) antiSeen = posted
        else if (posted.finalUrl.contains("passport2.") || PcHomeworkParser.isLoginPage(posted.body)) {
            loginSeen = true
        } else {
            courses = PcHomeworkParser.parseCourseList(posted.body)
            if (courses.isEmpty()) {
                lastError = "课程列表解析为空(POST code=${posted.code} len=${posted.body.length})"
            }
        }
    }
    // 兜底：GET 课程列表
    if (courses.isEmpty() && !loginSeen && antiSeen == null) {
        val stamp = System.currentTimeMillis()
        val courseUrls = listOf(
            PC_COURSE_LIST_URL.format(stamp),
            PC_COURSE_LIST_URL_ALT.format(stamp),
            PC_COURSE_LIST_URL_ALT2.format(stamp)
        )
        for (u in courseUrls) {
            val r = pcHttpGet(u, referer = "https://mooc1.chaoxing.com/") ?: continue
            if (r.antispider) {
                antiSeen = r
                break
            }
            if (r.finalUrl.contains("passport2.") || PcHomeworkParser.isLoginPage(r.body)) {
                loginSeen = true
                continue
            }
            val parsed = PcHomeworkParser.parseCourseList(r.body)
            if (parsed.isNotEmpty()) {
                courses = parsed
                break
            }
            lastError = "课程列表解析为空(code=${r.code} len=${r.body.length})"
        }
    }
    if (antiSeen != null) {
        AppLog.w("dndtimetable", "作业PC 触发人机验证 final=${urlBrief(antiSeen.finalUrl)}")
        return@withContext PcHomeworkResult(
            antispider = true,
            antispiderUrl = antiSeen.finalUrl.ifBlank { "https://mooc1.chaoxing.com/antispiderShowVerify.ac" }
        )
    }
    if (courses.isEmpty()) {
        // 拿不到课程列表时兜底判断登录态：没有 chaoxing 的 _uid Cookie 就当作需要登录
        if (!loginSeen) {
            val cookie = runCatching {
                CookieManager.getInstance().getCookie(PC_HOME_URL)
            }.getOrNull().orEmpty()
            if (!cookie.contains("_uid")) loginSeen = true
        }
        AppLog.w("dndtimetable", "作业PC 课程列表失败 login=$loginSeen err=$lastError")
        return@withContext PcHomeworkResult(
            loginNeeded = loginSeen,
            error = if (loginSeen) null else (lastError ?: "课程列表请求失败")
        )
    }
    // M102：不再并发抢请求。排序规则：课表匹配的课优先（首屏内容最先出），其余课程按缓存最旧优先；
    // 然后串行抓，缓存命中的课不发请求也不等待；每轮最多真正请求 HW_MAX_NET_COURSES_PER_PASS 门，
    // 剩下的用旧缓存兜底、留到下一次刷新（QPS 压低后学习通就不再 202）。
    val normalized = courseNames.map { HomeworkList.normalizeCourse(it) }.filter { it.isNotBlank() }
    fun matched(name: String): Boolean {
        val n = HomeworkList.normalizeCourse(name)
        if (n.length < 2) return false
        return normalized.any { t ->
            if (t.length < 2) return@any false
            if (t == n) return@any true
            (t.length >= 4 && n.length >= 4 && (t.contains(n) || n.contains(t)))
        }
    }
    // M95：不再按课名过滤——学习通里所有课程的作业都要显示（课表名对不上的课也要抓）。
    // 旧学期的课作业不会变，落盘缓存 30 分钟内直接复用；需要联网的课按「每轮 10 门」分批补。
    // M103：已经归档的课程（整门课进了「已归档」）**不再联网抓**——只用现有缓存补上条目，
    // 既不浪费请求，也不影响「已归档」里的「当前 N 项」和恢复课程后的列表。
    // M106：自动归档（没作业）的课程默认也不抓，但每 7 天复查一次（复查到有作业会自动恢复显示）。
    val manualArchived = archivedCourses.map { it.trim() }.filter { it.isNotBlank() }.toSet()
    val autoArchived = autoArchivedCourses.mapKeys { it.key.trim() }.filterKeys { it.isNotBlank() }.keys
    val nowCheck = System.currentTimeMillis()
    val autoDue = autoArchivedCourses.mapKeys { it.key.trim() }
        .filterValues { nowCheck - it >= HomeworkArchiveState.AUTO_RECHECK_MS }.keys
    fun skipCourse(name: String): Boolean {
        val n = name.trim()
        return n in manualArchived || (n in autoArchived && n !in autoDue)
    }
    // 学习通课程列表里可能有多条同名课程（同一门课的不同班级/学期），缓存/预热都按 id 优先区分
    val nameCounts = courses.groupingBy { it.name.trim() }.eachCount()
    fun uniqueName(name: String): Boolean = (nameCounts[name.trim()] ?: 0) <= 1
    val matchedCourses = courses.filter { matched(it.name) }
    val matchedKeys = matchedCourses.map { pcCourseKey(it) }.toSet()
    val nowAt = System.currentTimeMillis()
    fun cacheAge(c: PcCourse): Long {
        val e = pcWorksCache[pcCourseKey(c)] ?: pcWorksCacheByName[c.name.trim()]
        return e?.let { nowAt - it.at } ?: Long.MAX_VALUE
    }
    val ordered = matchedCourses.sortedBy { cacheAge(it) } +
        courses.filter { pcCourseKey(it) !in matchedKeys }.sortedBy { cacheAge(it) }
    val archivedCoursesToFill = ordered.filter { skipCourse(it.name) }
    val activeCourses = ordered.filter { !skipCourse(it.name) }
    AppLog.a(
        "作业PC 课程：全部 ${courses.size} 门（课表匹配 ${matchedCourses.size} 门，其余 ${courses.size - matchedCourses.size} 门，" +
            "已归档跳过 ${archivedCoursesToFill.size} 门：手动 ${manualArchived.size} 个课名 / 自动 ${autoArchived.size} 个课名，" +
            "7 天复查 ${autoDue.size} 门）"
    )
    val out = ArrayList<HomeworkItem>()
    var seq = 0
    var partial = false
    var limited = false
    var capped = false
    var antiUrl = ""
    var netCourses = 0
    val processed = LinkedHashSet<String>()
    val processedWorks = LinkedHashMap<String, Int>()
    fun addWorks(course: PcCourse, works: List<PcWork>) {
        for (w in works) {
            out += HomeworkItem(
                course = course.name,
                title = w.title,
                status = w.status,
                leftTime = w.leftTime,
                raw = w.raw,
                seq = seq++,
                rowText = w.rowText
            )
        }
    }
    // 归档课程：只取现有缓存（内存/落盘都算），一个请求都不发
    for (course in archivedCoursesToFill) {
        val cached = pcWorksCache[pcCourseKey(course)]
            ?: pcWorksCacheByName[course.name.trim()]?.takeIf { uniqueName(course.name) }
        cached?.let { addWorks(course, it.works) }
    }
    for (course in activeCourses) {
        if (netCourses >= HW_MAX_NET_COURSES_PER_PASS) {
            capped = true
            break
        }
        val result = fetchCourseWorks(course, allowNameFallback = uniqueName(course.name))
        if (!result.fromCache) netCourses++
        if (result.antispider) {
            partial = true
            limited = true
            antiUrl = result.antispiderUrl
            AppLog.w("dndtimetable", "作业PC 抓取中途触发人机验证（本轮已请求 $netCourses 门）")
            break
        }
        if (!result.fromCache) delay(HW_NET_COURSE_GAP_MS)   // 请求之间强制拉开间隔，别扎堆
        addWorks(course, result.works)
        processed += course.name
        if (result.ok) {
            // 同名多班合并统计：任意一条有作业就算「有作业」，避免把有作业的课误自动归档
            val old = processedWorks[course.name.trim()]
            val count = result.works.size
            processedWorks[course.name.trim()] = if (old == null) count else kotlin.math.max(old, count)
        }
    }
    val items = out.distinctBy { it.key }
    AppLog.a(
        "作业PC 列表：处理 ${processed.size}/${activeCourses.size} 门（归档跳过 ${archivedCoursesToFill.size} 门，本轮请求 $netCourses 门），" +
            "作业 ${items.size} 项" +
            when {
                limited -> "（限流中断）"
                capped -> "（配额用完，余下下次补齐）"
                else -> ""
            }
    )
    if (items.isEmpty() && limited) {
        // 一门都没抓到还遇到反爬：才走「安全验证」流程
        return@withContext PcHomeworkResult(
            antispider = true,
            antispiderUrl = antiUrl.ifBlank { "https://mooc1.chaoxing.com/antispiderShowVerify.ac" }
        )
    }
    PcHomeworkResult(
        items = items,
        partial = partial || capped,
        processedCourses = processed,
        processedWorks = processedWorks,
        limited = limited,
        capped = capped,
        antispiderUrl = antiUrl
    )
}

/**
 * 单门课：先打开课程入口页拿到 cpi + 课程级 enc，再打开老版课程主页取 `workEnc`，
 * 最后请求作业列表（新版接口需要 `stuenc(课程enc) + enc(workEnc)`）。
 * enc 与作业列表都做短时缓存，减少重复请求。
 *
 * M103：缓存主键改成 `courseId|classId`（课名相同的不同班级/学期不能互相覆盖）；
 * [allowNameFallback] 只在「整表缓存预热」有同名唯一课程时生效。
 */
private suspend fun fetchCourseWorks(
    course: PcCourse,
    allowNameFallback: Boolean = false
): PcCourseWorks {
    val key = pcCourseKey(course)
    val nameKey = course.name.trim()
    val now0 = System.currentTimeMillis()
    pcWorksCache[key]?.let {
        if (now0 - it.at < PC_WORKS_TTL_MS) return PcCourseWorks(it.works, fromCache = true)
    }
    if (allowNameFallback) {
        pcWorksCacheByName[nameKey]?.let {
            if (now0 - it.at < PC_WORKS_TTL_MS) return PcCourseWorks(it.works, fromCache = true)
        }
    }
    val now = System.currentTimeMillis()
    var encEntry = pcEncCache[key]?.takeIf { now - it.at < PC_ENC_TTL_MS }
    if (encEntry == null) {
        var cpi = course.cpi
        var courseEnc = course.enc
        var shellUrl = ""
        var shellBody = ""
        if (cpi.isBlank() || courseEnc.isBlank()) {
            val entryUrl = "https://mooc1.chaoxing.com/visit/stucoursemiddle?courseid=" + course.courseId +
                "&clazzid=" + course.classId + "&pageHeader=6&ismooc2=1"
            val entry = pcHttpGet(entryUrl, referer = PC_COURSE_LIST_POST_URL) ?: return PcCourseWorks(emptyList(), ok = false)
            if (entry.antispider) return PcCourseWorks(emptyList(), true, entry.finalUrl)
            if (PcHomeworkParser.isLoginPage(entry.body)) return PcCourseWorks(emptyList(), ok = false)
            cpi = cpi.ifBlank { queryParam(entry.finalUrl, "cpi").orEmpty() }
            courseEnc = courseEnc.ifBlank { queryParam(entry.finalUrl, "enc").orEmpty() }
            shellUrl = entry.finalUrl
            shellBody = entry.body
        }
        if (cpi.isBlank() || courseEnc.isBlank()) return PcCourseWorks(emptyList(), ok = false)
        // M95：入口页里通常已经带了 workEnc（隐藏域），这时就不再请求课程主页，少一个请求/课程
        var workEnc = extractWorkEnc(shellBody)
        if (workEnc.isNullOrBlank()) {
            val shell = pcHttpGet(
                "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/stu?courseid=" + course.courseId +
                    "&clazzid=" + course.classId + "&cpi=" + cpi + "&enc=" + courseEnc +
                    "&t=" + System.currentTimeMillis() + "&pageHeader=6&v=0&hideHead=0",
                referer = shellUrl.ifBlank { PC_COURSE_LIST_POST_URL }
            )
            if (shell != null) {
                if (shell.antispider) return PcCourseWorks(emptyList(), true, shell.finalUrl)
                shellBody += "\n" + shell.body
                if (shellUrl.isBlank()) shellUrl = shell.finalUrl
                workEnc = extractWorkEnc(shellBody)
            }
        }
        val hidden = PcHomeworkParser.parseHiddenInputs(shellBody)
        cpi = cpi.ifBlank { hidden["cpi"].orEmpty() }
        courseEnc = courseEnc.ifBlank { hidden["enc"].orEmpty() }
        AppLog.a(
            "作业PC 课程页 ${course.name.take(12)}: cpi=${if (cpi.isBlank()) "无" else "有"} " +
                "enc=${if (courseEnc.isBlank()) "无" else "有"} " +
                "workEnc=${if (workEnc.isNullOrBlank()) "无" else "有"}"
        )
        if (workEnc.isNullOrBlank()) return PcCourseWorks(emptyList(), ok = false)
        encEntry = PcEncCacheEntry(cpi, courseEnc, workEnc, shellUrl, now)
        pcEncCache[key] = encEntry
        persistPcEncCache()   // 落盘，App 重启后不用再逐门请求课程页（M95）
    }
    // 作业列表：先按已验证可用的组合请求一次；失败再换一条备用路径（不再逐个试 8 种组合）
    val paths = listOf(
        "https://mooc1.chaoxing.com/mooc2/work/list",
        "https://mooc1.chaoxing.com/mooc-ans/mooc2/work/list"
    )
    for (path in paths) {
        val q = StringBuilder("courseId=").append(course.courseId).append("&classId=").append(course.classId)
        if (encEntry.cpi.isNotBlank()) q.append("&cpi=").append(encEntry.cpi)
        q.append("&ut=s")
        q.append("&stuenc=").append(java.net.URLEncoder.encode(encEntry.courseEnc, "UTF-8"))
        q.append("&enc=").append(java.net.URLEncoder.encode(encEntry.workEnc, "UTF-8"))
        val r = pcHttpGet(path + "?" + q, referer = encEntry.shellUrl, xhr = true) ?: continue
        if (r.antispider) {
            AppLog.w("dndtimetable", "作业PC 作业列表触发人机验证 ${urlBrief(r.finalUrl)}")
            return PcCourseWorks(emptyList(), true, r.finalUrl)
        }
        if (r.code in 200..299) {
            val works = if (r.body.contains("work/task")) PcHomeworkParser.parseWorkList(r.body) else emptyList()
            AppLog.a("作业PC 作业列表 ${urlBrief(path)} -> ${r.code} 作业 ${works.size} 项")
            pcWorksCache[key] = PcWorksCacheEntry(System.currentTimeMillis(), works)
            persistPcWorksCache()   // M102：落盘，App 重启后 30 分钟内不用再抓这门课
            return PcCourseWorks(works)
        }
    }
    return PcCourseWorks(emptyList(), ok = false)
}
