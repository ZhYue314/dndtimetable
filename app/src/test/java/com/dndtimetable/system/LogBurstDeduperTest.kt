package com.dndtimetable.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 写入端「连续相同日志」折叠测试。
 *
 * 约束：只折叠内容完全相同的连续日志（参数不变），保证落盘信息不因去重而失真；
 * 参数不同的同类日志不合并（那属于导出摘要的职责，且原始日志仍完整可查）。
 */
class LogBurstDeduperTest {

    @Test
    fun `连续相同日志被折叠并保留次数与首末时间`() {
        val d = LogBurstDeduper(windowMs = 2_000)
        var r = d.accept(1_000, 'D', "dndtimetable", "muteMedia: 输出设备=1,2,18")
        assertFalse(r.second)
        assertNull(r.first)
        r = d.accept(1_500, 'D', "dndtimetable", "muteMedia: 输出设备=1,2,18")
        assertTrue(r.second)
        r = d.accept(2_000, 'D', "dndtimetable", "muteMedia: 输出设备=1,2,18")
        assertTrue(r.second)

        val repeat = d.flush()
        assertEquals(3, repeat?.count)
        assertEquals(1_000L, repeat?.firstTs)
        assertEquals(2_000L, repeat?.lastTs)
    }

    @Test
    fun `不同消息到达时先返回上一条的折叠统计`() {
        val d = LogBurstDeduper()
        d.accept(1_000, 'D', "t", "a")
        d.accept(1_200, 'D', "t", "a")
        val r = d.accept(1_300, 'D', "t", "b")
        assertEquals(2, r.first?.count)
        assertFalse(r.second)
    }

    @Test
    fun `间隔超过窗口视为新run且单条不产生省略说明`() {
        val d = LogBurstDeduper(windowMs = 2_000)
        assertFalse(d.accept(1_000, 'D', "t", "a").second)
        val r = d.accept(5_000, 'D', "t", "a")   // 间隔 4s > 2s
        assertFalse(r.second)
        assertNull(r.first)                        // 上一条 run 只有 1 条 → 无需说明
        assertNull(d.flush())                      // 本条也只有 1 条
    }

    @Test
    fun `交替出现的不同内容不会被合并`() {
        val d = LogBurstDeduper()
        assertFalse(d.accept(1_000, 'D', "t", "a").second)
        assertFalse(d.accept(1_100, 'D', "t", "b").second)
        assertFalse(d.accept(1_200, 'D', "t", "a").second)
        assertFalse(d.accept(1_300, 'D', "t", "b").second)
        assertNull(d.flush())
    }

    @Test
    fun `tag或级别不同不合并`() {
        val d = LogBurstDeduper()
        assertFalse(d.accept(1_000, 'D', "t", "same").second)
        assertFalse(d.accept(1_100, 'W', "t", "same").second)
        assertFalse(d.accept(1_200, 'D', "other", "same").second)
        assertNull(d.flush())
    }

    @Test
    fun `reset丢弃当前run`() {
        val d = LogBurstDeduper()
        d.accept(1_000, 'D', "t", "a")
        d.accept(1_100, 'D', "t", "a")
        d.reset()
        assertNull(d.flush())
        // reset 后同样内容重新起 run
        assertFalse(d.accept(2_000, 'D', "t", "a").second)
    }
}
