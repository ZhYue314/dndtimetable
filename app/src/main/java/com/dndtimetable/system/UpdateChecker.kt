package com.dndtimetable.system

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/**
 * 应用内更新：查最新 Release（tag 形如 v1.0 / v1.1-test），有新 APK 则下载到缓存后走系统安装。
 * 双源按序尝试（同调休表思路，先成功先用），**两个仓库（正式/测试）都走同样的双源**：
 * 1. github.com 的 latest 下载直链——302 的 Location 里就带 tag 与下载地址，不占 API 限额、国内通常更稳；
 * 2. GitHub API JSON——兜底（tag_name + assets + body 更新说明）。
 * 全失败返回 null（调用方显示「暂无更新」，不打扰）。
 * 版本规范见项目书 03-standards §1.11：正式 `X.Y`、测试 `X.Y-test`，同号时正式 > 测试。
 */
object UpdateChecker {
    /** 正式仓库。 */
    const val REPO = "ZhYue314/dndtimetable"

    /** 测试仓库（只收 X.Y-test；App 端 pickOptions 校验，不带后缀的版本会被忽略）。 */
    const val TEST_REPO = "ZhYue314/dndtimetable-test"

    private fun apiUrl(repo: String) = "https://api.github.com/repos/$repo/releases/latest"
    private fun latestApkUrl(repo: String) = "https://github.com/$repo/releases/latest/download/app-release.apk"

    data class Latest(
        val version: String,
        val apkUrl: String,
        val repo: String = REPO,
        val notes: String? = null
    ) {
        /** 测试版 = 版本号带 `-` 后缀（如 1.1-test）；标签展示与候选压制都按它判定。 */
        val isTest: Boolean get() = '-' in version
    }

    fun fetchLatest(repo: String = REPO): Latest? = fromRedirect(repo) ?: fromApi(repo)

    /** Release 更新说明（弹窗展示用）：按仓库拉，入选候选才调（best-effort，失败为 null）。 */
    fun fetchNotes(repo: String = REPO): String? = runCatching {
        HolidayFetcher.fetch(apiUrl(repo))?.let { JSONObject(it).optString("body").takeIf(String::isNotBlank) }
    }.getOrNull()

    /** 源 1：latest APK 直链不跟随重定向，取 302 的 Location（…/releases/download/<tag>/app-release.apk）。 */
    private fun fromRedirect(repo: String): Latest? = runCatching {
        val conn = URL(latestApkUrl(repo)).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 5_000
        conn.readTimeout = 5_000
        conn.setRequestProperty("User-Agent", "dndtimetable")
        val loc = try {
            if (conn.responseCode in 300..399) conn.getHeaderField("Location") else null
        } finally {
            conn.disconnect()
        }
        val tag = tagFromLocation(loc) ?: return@runCatching null
        Latest(tag.trimStart('v', 'V'), loc!!, repo)
    }.getOrNull()

    /** 从 Location 提取 tag：…/releases/download/<tag>/xxx → <tag>；不含该路径返回 null。 */
    fun tagFromLocation(loc: String?): String? {
        val marker = "/releases/download/"
        val i = loc?.indexOf(marker) ?: return null
        if (i < 0) return null
        return loc.substring(i + marker.length).substringBefore('/').ifBlank { null }
    }

    /** 源 2：GitHub API——tag_name + assets 里的 .apk 直链 + body 更新说明。 */
    private fun fromApi(repo: String): Latest? {
        val body = HolidayFetcher.fetch(apiUrl(repo)) ?: return null
        return runCatching {
            val o = JSONObject(body)
            val ver = o.optString("tag_name").trim().trimStart('v', 'V')
            val arr = o.optJSONArray("assets") ?: return null
            val apk = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                .firstOrNull { it.optString("name").endsWith(".apk") }
                ?.optString("browser_download_url")
            val notes = o.optString("body").takeIf { it.isNotBlank() }
            if (ver.isEmpty() || apk.isNullOrEmpty()) null else Latest(ver, apk, repo, notes)
        }.getOrNull()
    }

    /**
     * 版本比较：负=旧、0=同、正=新。数值核心按 '.' 分段比较（段缺失/非数字段按 0）；
     * 数值相同时 **无后缀（正式版）> 有后缀（测试版）**，都带后缀按字典序。
     * 例：1.1-test > 1.0；1.1 > 1.1-test；1.2 > 1.1-test。
     */
    fun compareVersions(a: String, b: String): Int {
        fun parse(v: String): Pair<List<Int>, String> =
            v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 } to v.substringAfter('-', "")
        val (pa, sa) = parse(a)
        val (pb, sb) = parse(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        // 数值相同：正式（无后缀）> 测试（有后缀）
        if (sa.isEmpty() != sb.isEmpty()) return if (sa.isEmpty()) 1 else -1
        return sa.compareTo(sb)
    }

    fun isNewer(latest: String, current: String): Boolean = compareVersions(latest, current) > 0

    /**
     * 弹窗候选（≤2 个，按版本降序）：
     * ① 只留比 current 新的；② 测试源只认带 `-test` 后缀的版本（测试仓库防传错，非测试版本直接忽略）；
     * ③ 正式候选存在且 ≥ 测试候选时丢弃测试候选（同号正式优先，不给用户更差的选项）。
     * 单通道内的"取最新"由 GitHub releases/latest 保证（每仓库只返回一个），前提是同仓库按号升序发布。
     */
    fun pickOptions(official: Latest?, test: Latest?, current: String): List<Latest> {
        val o = official?.takeIf { isNewer(it.version, current) }
        val t = test?.takeIf {
            it.isTest && isNewer(it.version, current) &&
                (o == null || compareVersions(it.version, o.version) > 0)
        }
        return listOfNotNull(t, o).sortedWith { x, y -> compareVersions(y.version, x.version) }
    }

    fun download(url: String, dest: File): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 30_000
            val code = conn.responseCode
            if (code != 200) {
                AppLog.w("dndtimetable", "download HTTP $code host=${hostOf(url)}")
                return false
            }
            dest.parentFile?.mkdirs()
            conn.inputStream.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
            true
        } catch (e: Exception) {
            // 失败必须留因（host + 异常）：此前只记"失败"，无法区分连不上哪一跳
            AppLog.w("dndtimetable", "download 失败 host=${hostOf(url)} ${e.javaClass.simpleName}: ${e.message}")
            dest.delete()
            false
        } finally {
            conn?.disconnect()
        }
    }

    private fun hostOf(url: String) = runCatching { URL(url).host }.getOrDefault("?")
}
