package com.dndtimetable.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导出精简摘要（LogDigest）纯逻辑测试。
 *
 * 回归背景：日志里 85% 的字节是 widget 渲染 / muteMedia / keepalive 这类高频重复系统日志，
 * 但排障又离不开操作时间线、失败时刻与重复次数——摘要必须"操作/异常逐条保留、
 * 高频重复按天聚合且保留次数与首末时间"，同时绝不丢无法解析的行（异常堆栈）。
 */
class LogDigestTest {

    private fun line(time: String, level: Char, msg: String) = "10-15 $time ${level}/dndtimetable: $msg"

    @Test
    fun `操作日志逐条原样保留`() {
        val body = buildString {
            appendLine("10-15 08:00:00.100 A/ACTION: 闹钟触发 kind=DND_START")
            appendLine("10-15 08:00:00.200 A/ACTION: 静音会话开始 方式=静音true/媒体true/免打扰true")
        }
        val digest = LogDigest.summarize(body)
        assertTrue(digest.contains("10-15 08:00:00.100 A/ACTION: 闹钟触发 kind=DND_START"))
        assertTrue(digest.contains("10-15 08:00:00.200 A/ACTION: 静音会话开始 方式=静音true/媒体true/免打扰true"))
    }

    @Test
    fun `高频重复按天聚合并保留次数与首末时间`() {
        val body = buildString {
            for (i in 0 until 9) {
                appendLine(line("08:00:0$i.000", 'D', "muteMedia: 输出设备=1,2,18"))
            }
        }
        val digest = LogDigest.summarize(body)
        val lines = digest.trim().lines()
        // 9 次 > RAW_KEEP_MAX(5) → 压成 1 行；保留首末时间、次数与级别
        assertEquals(1, lines.count { it.contains("muteMedia") })
        val agg = lines.first { it.contains("muteMedia") }
        assertTrue(agg.contains("×9"))
        assertTrue(agg.contains("08:00:00.000~08:00:08.000"))
        assertTrue(agg.contains("[D]"))
    }

    @Test
    fun `同一天只出现少数几次的模板逐条保留以保住精确时间`() {
        val body = buildString {
            appendLine(line("08:00:01.000", 'W', "铃声静音：本地 AudioManager 生效"))
            appendLine(line("09:00:01.000", 'W', "铃声静音：本地 AudioManager 生效"))
            appendLine(line("10:00:01.000", 'W', "铃声静音：本地 AudioManager 生效"))
        }
        val digest = LogDigest.summarize(body)
        assertEquals(3, digest.lines().count { it.contains("铃声静音") })
    }

    @Test
    fun `失败与降级类日志即使高频也逐条保留`() {
        val body = buildString {
            for (i in 0 until 12) appendLine(line("08:00:0$i.000", 'W', "铃声静音失败，降级为免打扰"))
        }
        val digest = LogDigest.summarize(body)
        assertEquals(12, digest.lines().count { it.contains("铃声静音失败") })
    }

    @Test
    fun `少数几条W级告警逐条保留（告警优先于压缩）`() {
        val body = buildString {
            for (i in 0 until 10) appendLine(line("08:00:0$i.000", 'W', "媒体屏蔽：用户手动恢复（本节内继续屏蔽）"))
        }
        val digest = LogDigest.summarize(body)
        assertEquals(10, digest.lines().count { it.contains("用户手动恢复") })
    }

    @Test
    fun `历史遗留的高频W才会聚合`() {
        val body = buildString {
            for (i in 0 until 25) appendLine(line("08:00:${i.toString().padStart(2, '0')}.000", 'W', "muteMedia: 输出设备=1,2,18"))
        }
        val digest = LogDigest.summarize(body)
        assertEquals(1, digest.lines().count { it.contains("muteMedia") })
        assertTrue(digest.contains("×25"))
    }

    @Test
    fun `E级错误永远逐条保留`() {
        val body = buildString {
            for (i in 0 until 30) appendLine(line("08:00:${i.toString().padStart(2, '0')}.000", 'E', "receiver failed"))
        }
        val digest = LogDigest.summarize(body)
        assertEquals(30, digest.lines().count { it.contains("receiver failed") })
    }

    @Test
    fun `无法解析的行原样保留（异常堆栈等）`() {
        val body = buildString {
            appendLine("10-15 08:00:00.000 A/ACTION: 启动 App")
            appendLine("java.lang.IllegalStateException: boom")
            appendLine("\tat com.dndtimetable.Foo.bar(Foo.kt:1)")
        }
        val digest = LogDigest.summarize(body)
        assertTrue(digest.contains("java.lang.IllegalStateException: boom"))
        assertTrue(digest.contains("\tat com.dndtimetable.Foo.bar(Foo.kt:1)"))
    }

    @Test
    fun `消息内数字与日期归一后不同参数可合并`() {
        val body = buildString {
            for (id in listOf(92, 98, 90, 93, 92, 98)) {
                appendLine(line("08:00:00.000", 'D', "widget 渲染 id=$id 2026-10-15 课程8节 hint=null"))
            }
        }
        val digest = LogDigest.summarize(body)
        // 6 次同模板 → 1 行聚合，且注明存在多种参数
        assertEquals(1, digest.lines().count { it.contains("widget 渲染") })
        assertTrue(digest.contains("×6"))
        assertTrue(digest.contains("种参数"))
    }

    @Test
    fun `跨天不会错误合并并带日期分组`() {
        val body = buildString {
            for (d in 14..15) {
                for (i in 0 until 6) appendLine("10-$d 08:00:0$i.000 D/dndtimetable: muteMedia: 输出设备=1,2,18")
            }
        }
        val digest = LogDigest.summarize(body)
        assertEquals(2, digest.lines().count { it.contains("muteMedia") })
        assertTrue(digest.contains("### 10-14"))
        assertTrue(digest.contains("### 10-15"))
    }

    @Test
    fun `空正文返回空串`() {
        assertEquals("", LogDigest.summarize(""))
        assertEquals("", LogDigest.summarize("\n"))
    }

    @Test
    fun `模板归一优先处理日期与时间`() {
        assertEquals(
            "widget 渲染 id=# <date> 课程#节 hint=null",
            LogDigest.templateOf("widget 渲染 id=92 2026-10-15 课程8节 hint=null")
        )
        assertEquals("排程完成 下次=<ts> 静音开始", LogDigest.templateOf("排程完成 下次=10-23 10:00 静音开始"))
    }

    @Test
    fun `区间提取首末时间且无可解析行返回null`() {
        val body = buildString {
            appendLine("10-14 16:41:59.030 A/ACTION: 启动 App")
            appendLine("not a log line")
            appendLine("10-22 18:31:09.586 A/ACTION: 回到前台")
        }
        assertEquals("10-14 16:41:59.030" to "10-22 18:31:09.586", LogDigest.firstLastTimestamps(body))
        assertNull(LogDigest.firstLastTimestamps("no timestamps here"))
    }
}
