package com.dndtimetable.data

import android.content.Context
import com.dndtimetable.domain.HomeworkWorksCacheCodec
import com.dndtimetable.system.AppLog
import java.io.File

/**
 * 「按课程」作业列表缓存（M102）：`filesDir/homework_works_cache.json`。
 *
 * 与整表缓存 [HomeworkCache] 的区别：整表缓存用于「进页面立刻显示上次列表」，
 * 这里的 per-course 缓存用于**避免重复请求学习通**——命中（默认 30 分钟内）的课程不再发请求，
 * App 重启后也不用把每门课重新抓一遍。键由 `HomeworkWorksCacheCodec` 决定
 * （M103 起 `id:courseId|classId` 为主、`name:课程名` 为兜底）。和 [HomeworkCache] 一样只留在本机，
 * 已在系统备份规则中排除。
 */
object HomeworkWorksCache {
    private const val FILE = "homework_works_cache.json"

    fun load(ctx: Context, ttlMs: Long): Map<String, HomeworkWorksCacheCodec.Entry> = runCatching {
        val f = File(ctx.filesDir, FILE)
        if (!f.isFile) return emptyMap()
        HomeworkWorksCacheCodec.decode(f.readText(), ttlMs)
    }.onFailure { AppLog.w("dndtimetable", "作业课程缓存读取失败 ${it.javaClass.simpleName}") }
        .getOrDefault(emptyMap())

    /** 原子写：先写临时文件再 rename，避免写一半被杀导致坏文件。 */
    fun save(ctx: Context, entries: Map<String, HomeworkWorksCacheCodec.Entry>) {
        runCatching {
            val dir = ctx.filesDir
            val tmp = File(dir, "$FILE.tmp")
            tmp.writeText(HomeworkWorksCacheCodec.encode(entries))
            val f = File(dir, FILE)
            if (f.exists()) f.delete()
            check(tmp.renameTo(f)) { "rename failed" }
        }.onFailure { AppLog.w("dndtimetable", "作业课程缓存写入失败 ${it.javaClass.simpleName}") }
    }

    fun clear(ctx: Context) {
        runCatching {
            File(ctx.filesDir, FILE).delete()
            File(ctx.filesDir, "$FILE.tmp").delete()
        }
    }
}
