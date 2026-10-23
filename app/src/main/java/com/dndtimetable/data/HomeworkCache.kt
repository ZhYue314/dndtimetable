package com.dndtimetable.data

import android.content.Context
import com.dndtimetable.domain.HomeworkItem
import com.dndtimetable.domain.HomeworkList
import com.dndtimetable.system.AppLog
import java.io.File

/**
 * 作业列表本地缓存（只读聚合结果，可随时重抓）：`filesDir/homework_cache.json`。
 *
 * 刻意不用 Room 新表：项目 versionCode 固定为 1、明确支持「降回旧版」，
 * 升 DB 版本会导致旧 APK 打开新库崩溃；这只是缓存，不值得为它承担迁移成本。
 * 该文件已在系统备份规则中排除（见 res/xml/data_extraction_rules.xml）。
 */
object HomeworkCache {
    private const val FILE = "homework_cache.json"

    fun load(ctx: Context): Pair<List<HomeworkItem>, Long>? = runCatching {
        val f = File(ctx.filesDir, FILE)
        if (!f.isFile) return null
        HomeworkList.decode(f.readText())
    }.onFailure { AppLog.w("dndtimetable", "作业缓存读取失败 ${it.javaClass.simpleName}") }
        .getOrNull()

    /** 原子写：先写临时文件再 rename，避免写一半被杀导致坏文件。 */
    fun save(ctx: Context, items: List<HomeworkItem>, fetchedAtMs: Long) {
        runCatching {
            val dir = ctx.filesDir
            val tmp = File(dir, "$FILE.tmp")
            tmp.writeText(HomeworkList.encode(items, fetchedAtMs))
            val f = File(dir, FILE)
            if (f.exists()) f.delete()
            check(tmp.renameTo(f)) { "rename failed" }
        }.onFailure { AppLog.w("dndtimetable", "作业缓存写入失败 ${it.javaClass.simpleName}") }
    }

    fun clear(ctx: Context) {
        runCatching {
            File(ctx.filesDir, FILE).delete()
            File(ctx.filesDir, "$FILE.tmp").delete()
        }
    }
}
