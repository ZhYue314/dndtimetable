package com.dndtimetable.system

import org.json.JSONObject

/**
 * 自托管更新清单（update.json / update-test.json，托管在 Cloudflare Pages）：
 * ```json
 * {"version":"1.1.05-test","notes":"…","size":1997298,"sha256":"…"}
 * ```
 * 下载地址由发版约定推导（见 [UpdateChecker.downloadCandidates]），清单只负责版本/说明/校验值。
 * 解析失败或缺 version → 返回 null（调用方回落 GitHub 双源）；`urls` 等其它字段忽略。
 */
object UpdateManifest {
    data class Parsed(
        val version: String,
        val notes: String? = null,
        val size: Long? = null,
        val sha256: String? = null
    )

    fun parse(json: String): Parsed? = runCatching {
        val o = JSONObject(json)
        val version = o.optString("version").trim().trimStart('v', 'V')
        if (version.isBlank()) return null
        val sha = o.optString("sha256").trim().lowercase()
        Parsed(
            version = version,
            notes = o.optString("notes").ifBlank { null },
            size = o.optLong("size").takeIf { it > 0 },
            sha256 = sha.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
        )
    }.getOrNull()
}
