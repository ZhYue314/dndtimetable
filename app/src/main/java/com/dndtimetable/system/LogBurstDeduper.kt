package com.dndtimetable.system

/**
 * 写入端「连续相同日志」折叠（纯逻辑，可 JVM 单测）。
 *
 * 目的：直接在**落盘时**减少日志量——连续出现的完全相同日志（level/tag/消息全等，且间隔 ≤ [windowMs]）
 * 只写第一条，后续重复计数；run 结束时补一条省略说明（重复次数 + 首末时间）。
 *
 * 边界（刻意保守）：
 * - **只折叠内容完全相同的行**，不做消息模板/参数级合并——参数不同的日志在写入端保持逐条可查，
 *   真正需要"按模板聚合"的视图放在导出摘要（[LogDigest]）里，且完整原文仍可导出；
 * - ACTION 操作日志与 E 级错误由调用方（AppLog）豁免，不参与折叠；
 * - 窗口用「与上一条同内容日志的间隔」判定，正常穿插的其它日志不会把不同时间段的重复误合并。
 *
 * 崩溃时只会丢失"正在计数中的重复条数"（首条已正常落盘），不会丢首条日志。
 */
internal class LogBurstDeduper(private val windowMs: Long = 2_000L) {

    internal data class Repeat(
        val level: Char,
        val tag: String,
        val msg: String,
        /** 该 run 的总出现次数（含已写出的第一条）。 */
        val count: Int,
        val firstTs: Long,
        val lastTs: Long
    )

    private var level: Char = ' '
    private var tag: String = ""
    private var msg: String = ""
    private var firstTs = 0L
    private var lastTs = 0L
    private var count = 0

    /**
     * 输入一行：返回 (上一条 run 的收尾统计, 本行是否被折叠)。
     * 收尾统计非空 = 调用方需要先补写一条「连续重复 N 次已合并」。
     */
    fun accept(nowMs: Long, level: Char, tag: String, msg: String): Pair<Repeat?, Boolean> {
        if (count > 0 && level == this.level && tag == this.tag && msg == this.msg &&
            nowMs - lastTs in 0..windowMs
        ) {
            count++
            lastTs = nowMs
            return null to true
        }
        val repeat = flush()
        this.level = level
        this.tag = tag
        this.msg = msg
        firstTs = nowMs
        lastTs = nowMs
        count = 1
        return repeat to false
    }

    /** 收尾当前 run；总次数 ≤ 1 时返回 null（无需省略说明）。 */
    fun flush(): Repeat? {
        if (count <= 1) {
            count = 0
            return null
        }
        val r = Repeat(level, tag, msg, count, firstTs, lastTs)
        count = 0
        return r
    }

    /** 丢弃当前 run（清空日志/切换档位时调用，不补写说明）。 */
    fun reset() {
        count = 0
    }
}
