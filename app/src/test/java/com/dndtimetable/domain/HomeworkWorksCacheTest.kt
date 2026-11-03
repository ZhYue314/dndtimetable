package com.dndtimetable.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「按课程」作业列表缓存编解码（M102）纯逻辑单测。 */
class HomeworkWorksCacheTest {

    private fun work(title: String) = PcWork(
        title = title,
        status = "未交",
        leftTime = "剩余 2 天",
        raw = "https://mooc1.chaoxing.com/mooc-ans/mooc2/work/task?workId=1&enc=e",
        rowText = "row $title"
    )

    @Test
    fun `编解码往返`() {
        val now = 1_700_000_000_000L
        val entries = mapOf(
            "高等数学" to HomeworkWorksCacheCodec.Entry(now, listOf(work("作业1"), work("作业2"))),
            "大学物理" to HomeworkWorksCacheCodec.Entry(now - 1000L, emptyList())
        )
        val back = HomeworkWorksCacheCodec.decode(HomeworkWorksCacheCodec.encode(entries), ttlMs = 60_000L, nowMs = now)
        assertEquals(2, back.size)
        assertEquals(listOf("作业1", "作业2"), back["高等数学"]!!.works.map { it.title })
        assertEquals("未交", back["高等数学"]!!.works[0].status)
        assertTrue(back["大学物理"]!!.works.isEmpty())
    }

    @Test
    fun `超过 TTL 的课程被丢弃`() {
        val now = 1_700_000_000_000L
        val text = HomeworkWorksCacheCodec.encode(
            mapOf(
                "新数据" to HomeworkWorksCacheCodec.Entry(now - 1_000L, listOf(work("a"))),
                "旧数据" to HomeworkWorksCacheCodec.Entry(now - 10_000L, listOf(work("b")))
            )
        )
        val back = HomeworkWorksCacheCodec.decode(text, ttlMs = 5_000L, nowMs = now)
        assertEquals(setOf("新数据"), back.keys)
    }

    @Test
    fun `坏数据或空值返回空缓存`() {
        assertTrue(HomeworkWorksCacheCodec.decode(null, 60_000L).isEmpty())
        assertTrue(HomeworkWorksCacheCodec.decode("", 60_000L).isEmpty())
        assertTrue(HomeworkWorksCacheCodec.decode("not json", 60_000L).isEmpty())
        assertTrue(HomeworkWorksCacheCodec.decode("""{"courses":[]}""", 60_000L).isEmpty())
    }
}
