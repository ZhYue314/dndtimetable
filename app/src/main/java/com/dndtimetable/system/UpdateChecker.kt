package com.dndtimetable.system

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.json.JSONObject

/**
 * 应用内更新：查最新版本（tag 形如 v1.0 / v1.1-test），有新 APK 则下载到缓存后走系统安装。
 * 源 0（首选）：自托管更新清单 [MANIFEST_BASE]/update.json——一个请求拿到版本、说明和多镜像直链，
 * 国内经 Cloudflare Pages CDN 下载（比被墙的 github.com 直链快一个数量级）。
 * 源 1/2（清单缺失时兜底）：github.com latest 302 取 tag → GitHub API JSON（tag_name/assets/body）。
 * 全失败返回 null（调用方显示「暂无更新」，不打扰）。
 * 版本规范见项目书 03-standards §1.11：正式 `X.Y`、测试 `X.Y-test`，同号时正式 > 测试。
 */
object UpdateChecker {
    /** 正式仓库。 */
    const val REPO = "ZhYue314/dndtimetable"

    /** 测试仓库（只收 X.Y-test；App 端 pickOptions 校验，不带后缀的版本会被忽略）。 */
    const val TEST_REPO = "ZhYue314/dndtimetable-test"

    /** 更新清单/APK 根地址（Cloudflare Pages 项目域名，末尾不带 /）；空白 = 关闭 Pages 源。 */
    const val MANIFEST_BASE = "https://dndtimetable.pages.dev"

    private fun apiUrl(repo: String) = "https://api.github.com/repos/$repo/releases/latest"
    private fun latestApkUrl(repo: String) = "https://github.com/$repo/releases/latest/download/app-release.apk"

    data class Latest(
        val version: String,
        val repo: String = REPO,
        val notes: String? = null,
        /** 清单给的 APK 大小/哈希（下载后校验；GitHub 源没有则为 null）。 */
        val size: Long? = null,
        val sha256: String? = null
    ) {
        /** 测试版 = 版本号带 `-` 后缀（如 1.1-test）；标签展示与候选压制都按它判定。 */
        val isTest: Boolean get() = '-' in version
    }

    fun fetchLatest(repo: String = REPO): Latest? = fromRedirect(repo) ?: fromApi(repo)

    /** 清单地址；[MANIFEST_BASE] 未配置时返回 null（功能关闭）。 */
    private fun manifestUrl(test: Boolean): String? {
        val base = MANIFEST_BASE.trim().trimEnd('/')
        return if (base.isEmpty()) null else base + if (test) "/update-test.json" else "/update.json"
    }

    /** 源 0：自托管清单——版本/说明/大小/哈希一次拿全；失败返回 null 由调用方回落 GitHub。 */
    fun fetchManifest(test: Boolean = false): Latest? {
        val url = manifestUrl(test) ?: return null
        val parsed = HolidayFetcher.fetch(url)?.let(UpdateManifest::parse) ?: return null
        return Latest(parsed.version, if (test) TEST_REPO else REPO, parsed.notes, parsed.size, parsed.sha256)
    }

    /** Pages 上的 APK 直链（发版脚本约定路径 `/apk/v<版本>/app-release.apk`）；未配置根地址返回 null。 */
    private fun pagesApkUrl(version: String): String? {
        val base = MANIFEST_BASE.trim().trimEnd('/')
        return if (base.isEmpty()) null else "$base/apk/v$version/app-release.apk"
    }

    /** 下载候选链（固定顺序）：① Pages → ② gh-proxy 镜像 → ③ GitHub Release 直链。 */
    fun downloadCandidates(repo: String, version: String): List<String> = listOfNotNull(
        pagesApkUrl(version),
        "https://gh-proxy.com/https://github.com/$repo/releases/download/v$version/app-release.apk",
        "https://github.com/$repo/releases/download/v$version/app-release.apk"
    )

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
        Latest(tag.trimStart('v', 'V'), repo)
    }.getOrNull()

    /** 从 Location 提取 tag：…/releases/download/<tag>/xxx → <tag>；不含该路径返回 null。 */
    fun tagFromLocation(loc: String?): String? {
        val marker = "/releases/download/"
        val i = loc?.indexOf(marker) ?: return null
        if (i < 0) return null
        return loc.substring(i + marker.length).substringBefore('/').ifBlank { null }
    }

    /** 源 2：GitHub API——tag_name + body 更新说明（资产存在性做校验，下载地址由约定构造）。 */
    private fun fromApi(repo: String): Latest? {
        val body = HolidayFetcher.fetch(apiUrl(repo)) ?: return null
        return runCatching {
            val o = JSONObject(body)
            val ver = o.optString("tag_name").trim().trimStart('v', 'V')
            val arr = o.optJSONArray("assets") ?: return null
            val hasApk = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                .any { it.optString("name").endsWith(".apk") }
            val notes = o.optString("body").takeIf { it.isNotBlank() }
            if (ver.isEmpty() || !hasApk) null else Latest(ver, repo, notes)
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
        // 规范 §1.11：同一 X.Y 下正式版（无后缀）压过测试版，即使测试版多出第三段
        // （如 1.2 > 1.2.01-test；否则测试用户永远收不到该正式版，见 P1-19）。
        if (sa.isEmpty() != sb.isEmpty() && pa.size >= 2 && pb.size >= 2 &&
            pa[0] == pb[0] && pa[1] == pb[1]
        ) return if (sa.isEmpty()) 1 else -1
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

    fun download(
        url: String,
        dest: File,
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 30_000,
        /** 下载进度回调（已写字节, 总字节；服务器未给 Content-Length 时 total = -1）。 */
        onProgress: ((Long, Long) -> Unit)? = null
    ): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            val code = conn.responseCode
            if (code != 200) {
                AppLog.w("dndtimetable", "download HTTP $code host=${hostOf(url)}")
                return false
            }
            dest.parentFile?.mkdirs()
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                dest.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var read = 0L
                    var n = input.read(buf)
                    while (n >= 0) {
                        if (n > 0) {
                            output.write(buf, 0, n)
                            read += n
                            onProgress?.invoke(read, total)
                        }
                        n = input.read(buf)
                    }
                }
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

    /** 清单给了 size/sha256 时校验（防半包/镜像给错包）；两项都缺省视为通过（GitHub 源没有这些字段）。 */
    fun verify(file: File, size: Long?, sha256: String?): Boolean {
        if (!file.isFile) return false
        if (size != null && file.length() != size) {
            AppLog.w("dndtimetable", "校验失败：大小 ${file.length()} != $size")
            return false
        }
        if (sha256 == null) return true
        val actual = sha256Of(file)
        if (actual != sha256) AppLog.w("dndtimetable", "校验失败：sha256 ${actual ?: "?"} != $sha256")
        return actual == sha256
    }

    private fun sha256Of(file: File): String? = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            var n = input.read(buf)
            while (n > 0) {
                md.update(buf, 0, n)
                n = input.read(buf)
            }
        }
        md.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }.getOrNull()

    private fun hostOf(url: String) = runCatching { URL(url).host }.getOrDefault("?")
}
