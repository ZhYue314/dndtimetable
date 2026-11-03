package com.dndtimetable.domain

import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 学习通作业列表的纯逻辑单测：JSON 解析、剩余时间、课程匹配、分组、缓存编解码。 */
class HomeworkTest {

    private fun item(
        course: String = "高等数学",
        title: String = "第3章作业",
        status: String = "未提交",
        leftTime: String = "剩余 3 天",
        raw: String = ""
    ) = HomeworkItem(course, title, status, leftTime, raw)

    @Test
    fun `parseJs 解两层编码并解析字段`() {
        val inner = """[{"course":"高等数学","title":"第3章作业","status":"未提交","leftTime":"剩余 3 天 2 小时","raw":"x?taskrefId=1&courseId=2"}]"""
        // evaluateJavascript 的回调是「JSON 字符串的 JSON 编码」
        val raw = JSONObject.quote(inner)
        val list = HomeworkList.parseJs(raw)
        assertEquals(1, list.size)
        assertEquals("高等数学", list[0].course)
        assertEquals("第3章作业", list[0].title)
        assertEquals("未提交", list[0].status)
        assertEquals("剩余 3 天 2 小时", list[0].leftTime)
    }

    @Test
    fun `parseJs 空与异常输入返回空列表`() {
        assertTrue(HomeworkList.parseJs(null).isEmpty())
        assertTrue(HomeworkList.parseJs("null").isEmpty())
        assertTrue(HomeworkList.parseJs("\"[]\"").isEmpty())
        assertTrue(HomeworkList.parseJs("not-json").isEmpty())
    }

    @Test
    fun `parseArray 丢弃空行并按去重键合并`() {
        val json = """[
            {"course":"高数","title":"作业A","status":"未提交","leftTime":"剩余 1 天","raw":"r1"},
            {"course":"","title":"","status":"","leftTime":"","raw":""},
            {"course":"高数","title":"作业A","status":"未提交","leftTime":"剩余 1 天","raw":"r1"}
        ]"""
        val list = HomeworkList.parseArray(json)
        assertEquals(1, list.size)
        assertEquals("作业A", list[0].title)
    }

    @Test
    fun `remainingMinutes 解析相对文案与过期`() {
        val now = 1_700_000_000_000L
        assertEquals(3 * 1440 + 2 * 60, HomeworkList.remainingMinutes("剩余 3 天 2 小时", now))
        assertEquals(200, HomeworkList.remainingMinutes("3小时20分", now))
        assertEquals(-1, HomeworkList.remainingMinutes("已过期", now))
        assertEquals(-1, HomeworkList.remainingMinutes("已截止", now))
        assertNull(HomeworkList.remainingMinutes("", now))
        assertNull(HomeworkList.remainingMinutes("待批阅", now))
    }

    @Test
    fun `remainingMinutes 解析绝对日期并按本机时区换算`() {
        val zone = ZoneId.systemDefault()
        val now = LocalDateTime.of(2026, 10, 24, 0, 0).atZone(zone).toInstant().toEpochMilli()
        val target = LocalDateTime.of(2026, 10, 25, 23, 59).atZone(zone).toInstant().toEpochMilli()
        assertEquals(((target - now) / 60_000L).toInt(), HomeworkList.remainingMinutes("2026-10-25 23:59", now))
        // 只有日期无时刻 → 当天 23:59
        assertEquals(((target - now) / 60_000L).toInt(), HomeworkList.remainingMinutes("2026-10-25", now))
    }

    @Test
    fun `normalizeCourse 去书名号括号标点与截断省略号`() {
        assertEquals("算法设计与分析", HomeworkList.normalizeCourse("《算法设计与分析》"))
        assertEquals("算法设计与分", HomeworkList.normalizeCourse("《算法设计与分...》"))
        assertEquals("大学体育iii", HomeworkList.normalizeCourse("大学体育III（武术男1班）"))
        assertEquals("java程序设计", HomeworkList.normalizeCourse("JAVA程序设计"))
    }

    @Test
    fun `groups 状态分组：待提交 已完成 未完成`() {
        val now = 1_700_000_000_000L
        val soon = item(title = "急", leftTime = "剩余 5 小时")
        val pending = item(title = "缓", leftTime = "剩余 3 天")
        val missed = item(title = "过期", leftTime = "已过期")
        val done = item(title = "做完", status = "已完成", leftTime = "剩余 2 天")

        val groups = HomeworkList.groups(listOf(soon, pending, missed, done), now)
        assertEquals(
            listOf(HomeworkBucket.PENDING, HomeworkBucket.DONE, HomeworkBucket.MISSED),
            groups.map { it.bucket }.take(3)
        )
        // 待提交按剩余时间升序（5 小时 < 3 天）
        assertEquals(listOf("急", "缓"), groups[0].items.map { it.title })
        assertEquals(listOf("过期"), groups[2].items.map { it.title })
    }

    @Test
    fun `groups 状态分组之后按课程名分组（首字母拼音排序）`() {
        val now = 1_700_000_000_000L
        val a = HomeworkItem("高等数学", "第十次作业", "已完成", "", "r1", 0, "")
        val b = HomeworkItem("高等数学", "第十一次作业", "未提交", "剩余 3 天", "r2", 1, "")
        val c = HomeworkItem("大学物理", "实验报告", "已完成", "", "r3", 2, "")
        val groups = HomeworkList.groups(listOf(a, b, c), now)
        val courses = groups.filter { it.isCourse }
        // M108：课程分组按课程名首字母（中文拼音）排序 → 大学物理(d) 在 高等数学(g) 前
        assertEquals(listOf("大学物理", "高等数学"), courses.map { it.course })
        // 课程分组里未交的排前面
        assertEquals(listOf("第十一次作业", "第十次作业"), courses[1].items.map { it.title })
        assertEquals("course:高等数学", courses[1].key)
        assertEquals("高等数学", courses[1].title)
    }

    @Test
    fun `groups 空课程分组：恢复出来的无作业课程以 0 项显示`() {
        val now = 1_700_000_000_000L
        val a = HomeworkItem("数据结构", "实验一", "已完成", "", "r1", 0, "")
        val groups = HomeworkList.groups(listOf(a), now, extraCourses = listOf("贵州省情", "数据结构"))
        val courses = groups.filter { it.isCourse }
        // 空课程按首字母排序（贵州 g 在 数据 s 前），已有的课程不会重复加
        assertEquals(listOf("贵州省情", "数据结构"), courses.map { it.course })
        assertTrue(courses[0].items.isEmpty())
        assertEquals(1, courses[1].items.size)
    }

    @Test
    fun `groups 有剩余时间的未交作业进待提交`() {
        val now = java.time.LocalDateTime.of(2026, 10, 23, 17, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        // 学习通课程名是「计信学院-大学物理...」、课表里没有，但有剩余时间 → 本学期待提交
        val physics = HomeworkItem("计信学院-大学物理...", "物理作业", "未提交", "剩余 2 天", "r", 0, "")
        val groups = HomeworkList.groups(listOf(physics), now)
        assertEquals(HomeworkBucket.PENDING, groups[0].bucket)
    }

    @Test
    fun `groups 已完成组按页面原始顺序展示`() {
        val now = 1_700_000_000_000L
        val a = HomeworkItem("高等数学", "先交的", "已完成", "", "", seq = 0)
        val b = HomeworkItem("高等数学", "后交的", "已完成", "", "", seq = 1)
        val groups = HomeworkList.groups(listOf(b, a), now)
        assertEquals(HomeworkBucket.DONE, groups[0].bucket)
        assertEquals(listOf("先交的", "后交的"), groups[0].items.map { it.title })
    }

    @Test
    fun `groups 组内按剩余时间升序`() {
        val now = 1_700_000_000_000L
        val far = item(title = "远", leftTime = "剩余 5 天")
        val near = item(title = "近", leftTime = "剩余 2 天")
        val groups = HomeworkList.groups(listOf(far, near), now)
        assertEquals(listOf("近", "远"), groups[0].items.map { it.title })
    }

    @Test
    fun `dueText 由剩余时间推算截止时间`() {
        val zone = java.time.ZoneId.systemDefault()
        val now = java.time.LocalDateTime.of(2026, 10, 23, 17, 0).atZone(zone).toInstant().toEpochMilli()
        val remMin = 2 * 1440 + 3 * 60
        val expected = java.time.Instant.ofEpochMilli(now + remMin * 60_000L)
            .atZone(zone)
            .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm"))
        assertEquals(expected, HomeworkList.dueText("剩余 2 天 3 小时", now))
        // 绝对日期直接可算
        assertEquals("10-25 23:59", HomeworkList.dueText("2026-10-25 23:59", now))
        assertNull(HomeworkList.dueText("已过期", now))
        assertNull(HomeworkList.dueText("", now))
    }

    @Test
    fun `encode decode 往返保留字段与抓取时间`() {
        val list = listOf(
            item(raw = "r1"),
            item(title = "作业B", status = "待批阅", leftTime = "2026-10-30 23:59").copy(seq = 3)
        )
        val text = HomeworkList.encode(list, 123_456L)
        val decoded = HomeworkList.decode(text)
        assertEquals(2, decoded!!.first.size)
        assertEquals(123_456L, decoded.second)
        assertEquals("作业B", decoded.first[1].title)
        assertEquals("待批阅", decoded.first[1].status)
        assertEquals(3, decoded.first[1].seq)
    }

    @Test
    fun `decode 损坏数据返回 null`() {
        assertNull(HomeworkList.decode(null))
        assertNull(HomeworkList.decode(""))
        assertNull(HomeworkList.decode("not json"))
    }

    // ---------- M101：不再做学期过滤，学习通里所有课程的作业都显示 ----------

    @Test
    fun `groups 课程分组包含传入的全部课程（往年课程也在）`() {
        val now = 1_700_000_000_000L
        val oldDone = HomeworkItem("数据结构", "第三章 特殊线性表", "已完成", "", "r-old", 0, "已完成")
        val oldNoDeadline = HomeworkItem("数据结构", "实验三：表达式求值", "待批阅", "", "r-old2", 1, "")
        val current = HomeworkItem(
            "数字电子技术基础(2021)", "根据38译码器，分析功能", "未交", "剩余168小时5分", "r-cur", 2, ""
        )
        val groups = HomeworkList.groups(listOf(oldDone, oldNoDeadline, current), now)
        // M108：课程分组按课程名首字母（拼音）排序 → 数据结构(shuju) 在 数字电子技术基础(shuzi) 前
        assertEquals(
            listOf("数据结构", "数字电子技术基础(2021)"),
            groups.filter { it.isCourse }.map { it.course }
        )
        // 状态分组里往年课程的已完成作业也在（待批阅算已完成）
        val status = groups.filter { !it.isCourse }
        assertEquals(3, status.sumOf { it.items.size })
        assertEquals(2, status.first { it.bucket == HomeworkBucket.DONE }.items.size)
        assertEquals(1, status.first { it.bucket == HomeworkBucket.PENDING }.items.size)
    }
}
