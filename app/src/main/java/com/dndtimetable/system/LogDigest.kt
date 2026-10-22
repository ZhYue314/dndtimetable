package com.dndtimetable.system

/**
 * 导出日志的「精简摘要」纯逻辑（不依赖 Android，可在 JVM 单测）。
 *
 * 目标：**在不丢排障关键信息的前提下**压缩重复内容——
 * - ACTION 操作日志、E 级错误逐条原样保留（用户路径 / 授权 / 设置变更 / 闹钟/会话时间线是排障第一现场）；
 * - 含「失败 / 降级 / 不支持 / 自愈 / 回滚 …」等关键词的日志逐条原样保留（异常不能被平均掉）；
 * - 其余 D/W 日志按「同一天 + 同一消息模板」聚合：压成 1 行，但保留**次数、首末时间、参数种类数**，
 *   频次异常（如某接口被重复断言 40 次）依然一眼能看出来；
 * - 同一天只出现少数几次的模板仍逐条保留——聚合只针对真正高频的重复，尽量保住精确时间；
 *   W 级阈值更高（W 通常很少且每条都值得看，只有历史遗留的高频 W 才聚合）；
 * - 无法解析的行（异常堆栈、其它进程写入）原样保留，**绝不丢内容**。
 *
 * 完整原文仍由「导出日志」提供；本类只生成附加的压缩视图。
 */
object LogDigest {

    /** 同一天同一 D 级模板出现次数 ≤ 该值时逐条保留（只聚合真正高频的重复）。 */
    const val RAW_KEEP_MAX = 5

    /** W 级阈值更高：W 是"值得看一眼"的告警，正常一天只有几条；历史遗留的高频 W 才聚合。 */
    private const val RAW_KEEP_MAX_W = 20

    /** 行格式：`MM-dd HH:mm:ss.SSS 级别/tag: 消息`（与 AppLog 写入格式一致）。 */
    private val LINE = Regex("""^(\d{2}-\d{2}) (\d{2}:\d{2}:\d{2}\.\d{3}) ([A-Z])/([^:]+): (.*)$""")
    private val PREFIX = Regex("""^(\d{2}-\d{2}) (\d{2}:\d{2}:\d{2}\.\d{3})""")

    /** 需要逐条保留的关键词：失败/降级/异常/自愈类。 */
    private val NOTABLE = Regex("失败|异常|错误|无法|降级|超时|不支持|拒绝|崩溃|重启=true|自愈|回滚|孤儿|残留")

    /** 消息里的日期/时间要优先于裸数字归一，否则 `2026-10-14` 会被拆成多个占位符。 */
    private val MSG_DATE = Regex("""\d{4}-\d{2}-\d{2}""")
    private val MSG_TS = Regex("""\d{2}-\d{2} \d{2}:\d{2}(:\d{2})?""")
    private val DIGITS = Regex("""\d+""")

    private data class Parsed(
        val day: String,
        val time: String,
        val level: Char,
        val tag: String,
        val msg: String,
        val raw: String
    )

    private data class GroupKey(val day: String, val level: Char, val tag: String, val template: String)

    private class GroupAgg {
        var count = 0
        var firstTime = ""
        var lastTime = ""
        var firstMsg = ""
        val variants = LinkedHashSet<String>()
    }

    /** 把一段原始日志正文压成摘要视图。无法解析的行原样保留；正文为空返回空串。 */
    fun summarize(body: String): String {
        val rows = body.split('\n').let { if (it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it }
        if (rows.isEmpty()) return ""
        val parsed = rows.map(::parse)
        val counts = HashMap<GroupKey, Int>()
        val aggs = HashMap<GroupKey, GroupAgg>()

        for ((index, p) in parsed.withIndex()) {
            // 统计所有非 ACTION 行：A/E 与关键词行虽然逐条输出，但计数不影响（这些行不会被聚合）
            if (p == null || p.level == 'A') continue
            val key = keyOf(p)
            counts[key] = (counts[key] ?: 0) + 1
            val agg = aggs.getOrPut(key) { GroupAgg() }
            if (agg.count == 0) {
                agg.firstTime = p.time
                agg.firstMsg = p.msg
            }
            agg.count++
            agg.lastTime = p.time
            agg.variants.add(p.msg)
        }

        val out = StringBuilder(body.length / 6 + 256)
        var currentDay: String? = null
        val emitted = HashSet<GroupKey>()
        for ((index, p) in parsed.withIndex()) {
            val line = rows[index]
            if (p == null) {
                // 异常堆栈/其它写入：原样保留，绝不丢
                if (line.isNotEmpty()) out.appendLine(line)
                continue
            }
            if (p.day != currentDay) {
                currentDay = p.day
                if (out.isNotEmpty()) out.appendLine()
                out.appendLine("### ${p.day}")
            }
            val key = keyOf(p)
            if (keepRaw(p) || (counts[key] ?: 0) <= rawKeepMaxFor(p.level)) {
                out.appendLine(p.raw)
                continue
            }
            if (!emitted.add(key)) continue   // 每组只在首次出现处输出一行聚合
            val agg = aggs.getValue(key)
            val range = if (agg.firstTime == agg.lastTime) agg.firstTime else "${agg.firstTime}~${agg.lastTime}"
            val variants = if (agg.variants.size > 1) "（${agg.variants.size} 种参数）" else ""
            out.appendLine("${p.day} $range ×${agg.count} [${p.level}] ${agg.firstMsg}$variants")
        }
        if (out.isEmpty()) return ""
        return out.toString().trimEnd('\n') + "\n"
    }

    /** 正文首/末条日志的时间（用于导出头部的「日志区间」）。没有可解析行返回 null。 */
    fun firstLastTimestamps(body: String): Pair<String, String>? {
        var first: String? = null
        var last: String? = null
        for (line in body.lineSequence()) {
            val m = PREFIX.find(line) ?: continue
            val ts = "${m.groupValues[1]} ${m.groupValues[2]}"
            if (first == null) first = ts
            last = ts
        }
        return if (first != null && last != null) first!! to last!! else null
    }

    /** 消息模板归一：消息内日期 → `<date>`、时间 → `<ts>`、其余数字 → `#`。 */
    fun templateOf(msg: String): String {
        var s = MSG_DATE.replace(msg, "<date>")
        s = MSG_TS.replace(s, "<ts>")
        return DIGITS.replace(s, "#")
    }

    /** 是否为需要逐条保留的关键词日志（失败/降级/自愈等）。 */
    fun isNotable(msg: String): Boolean = NOTABLE.containsMatchIn(msg)

    private fun parse(line: String): Parsed? {
        val m = LINE.matchEntire(line) ?: return null
        return Parsed(
            day = m.groupValues[1],
            time = m.groupValues[2],
            level = m.groupValues[3][0],
            tag = m.groupValues[4],
            msg = m.groupValues[5],
            raw = line
        )
    }

    private fun keyOf(p: Parsed) = GroupKey(p.day, p.level, p.tag, templateOf(p.msg))

    private fun rawKeepMaxFor(level: Char): Int = if (level == 'W') RAW_KEEP_MAX_W else RAW_KEEP_MAX

    /** A 操作日志、E 错误与关键词日志一律逐条保留。 */
    private fun keepRaw(p: Parsed): Boolean = p.level == 'A' || p.level == 'E' || isNotable(p.msg)
}
