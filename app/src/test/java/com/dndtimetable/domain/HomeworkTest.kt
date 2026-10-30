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
    fun `groups 按状态分四组并用课表识别其他课程`() {
        val now = 1_700_000_000_000L
        val urgent = item(title = "急", leftTime = "剩余 5 小时")
        val pending = item(title = "缓", leftTime = "剩余 3 天")
        val expired = item(title = "过期", leftTime = "已过期")
        val done = item(title = "已完成", status = "已完成", leftTime = "剩余 2 天")
        val other = item(course = "上学期高数", title = "旧作业", status = "未提交", leftTime = "已过期")

        val groups = HomeworkList.groups(
            listOf(urgent, pending, expired, done, other), now,
            currentCourses = listOf("高等数学", "大学物理")
        )
        assertEquals(
            listOf(
                HomeworkBucket.URGENT,
                HomeworkBucket.PENDING,
                HomeworkBucket.EXPIRED,
                HomeworkBucket.DONE,
                HomeworkBucket.OTHER
            ),
            groups.map { it.bucket }
        )
        assertEquals("急", groups[0].items[0].title)
        assertEquals("过期", groups[2].items[0].title)
        assertEquals("旧作业", groups[4].items[0].title)
        // 其他课程不参与前四组，总数不变
        assertEquals(5, groups.sumOf { it.items.size })
        assertTrue(groups.take(4).none { g -> g.items.any { it.course == "上学期高数" } })
    }

    @Test
    fun `groups 有剩余时间时不看课程名直接算本学期`() {
        val start = java.time.LocalDate.of(2026, 8, 31).toEpochDay()
        val now = java.time.LocalDateTime.of(2026, 10, 23, 17, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        // 学习通课程名是「计信学院-大学物理...」、课表里没有，但有剩余时间 → 本学期待提交
        val physics = HomeworkItem("计信学院-大学物理...", "物理作业", "未提交", "剩余 2 天", "r", 0, "")
        val groups = HomeworkList.groups(
            listOf(physics), now,
            currentCourses = listOf("高等数学"),
            semesterStartEpochDay = start
        )
        assertEquals(listOf(HomeworkBucket.PENDING), groups.map { it.bucket })
    }

    @Test
    fun `groups 无剩余时间且无日期时按课表课程名兜底（不在课表归其他）`() {
        val now = 1_700_000_000_000L
        val lab = HomeworkItem("大学物理实验", "实验报告", "已完成", "", "r-lab", 0, "")
        val inTable = HomeworkItem("高等数学", "高数作业", "已完成", "", "r2", 1, "")
        val groups = HomeworkList.groups(
            listOf(lab, inTable), now,
            currentCourses = listOf("高等数学", "大学物理(下)")
        )
        assertEquals(listOf(HomeworkBucket.DONE, HomeworkBucket.OTHER), groups.map { it.bucket })
        assertEquals("高数作业", groups[0].items[0].title)
        assertEquals("大学物理实验", groups[1].items[0].course)
    }

    @Test
    fun `groups 已完成组按页面原始顺序展示`() {
        val now = 1_700_000_000_000L
        val a = HomeworkItem("高等数学", "先交的", "已完成", "", "", seq = 0)
        val b = HomeworkItem("高等数学", "后交的", "已完成", "", "", seq = 1)
        val groups = HomeworkList.groups(listOf(b, a), now, currentCourses = listOf("高等数学"))
        assertEquals(listOf("先交的", "后交的"), groups[0].items.map { it.title })
    }

    @Test
    fun `groups 课表为空时不产生其他课程组`() {
        val now = 1_700_000_000_000L
        val a = item(course = "任意课程", leftTime = "剩余 2 天")
        val b = item(course = "另一门", leftTime = "已过期")
        val groups = HomeworkList.groups(listOf(a, b), now, currentCourses = emptyList())
        assertEquals(listOf(HomeworkBucket.PENDING, HomeworkBucket.EXPIRED), groups.map { it.bucket })
        assertEquals(2, groups.sumOf { it.items.size })
    }

    @Test
    fun `groups 兼容页面截断的课程名（前缀匹配）`() {
        val now = 1_700_000_000_000L
        val truncated = item(course = "《算法设计与分...》", leftTime = "剩余 2 天")
        val groups = HomeworkList.groups(listOf(truncated), now, currentCourses = listOf("算法设计与分析"))
        assertEquals(1, groups.size)
        assertEquals(HomeworkBucket.PENDING, groups[0].bucket)
    }

    @Test
    fun `groups 组内按剩余时间升序`() {
        val now = 1_700_000_000_000L
        val far = item(title = "远", leftTime = "剩余 5 天")
        val near = item(title = "近", leftTime = "剩余 2 天")
        val groups = HomeworkList.groups(listOf(far, near), now, currentCourses = listOf("高等数学"))
        assertEquals(listOf("近", "远"), groups[0].items.map { it.title })
    }

    @Test
    fun `datesIn 解析多种日期格式`() {
        val days = HomeworkList.datesIn("发布于 2026-09-01 截止 2026/10/25 另 2026年10月26日")
        assertEquals(3, days.size)
        assertEquals(java.time.LocalDate.of(2026, 9, 1).toEpochDay(), days[0])
        assertEquals(java.time.LocalDate.of(2026, 10, 25).toEpochDay(), days[1])
        assertEquals(java.time.LocalDate.of(2026, 10, 26).toEpochDay(), days[2])
        assertTrue(HomeworkList.datesIn("").isEmpty())
    }

    @Test
    fun `groups 按开学日期过滤上学期作业（含已完成）`() {
        val start = java.time.LocalDate.of(2026, 8, 31).toEpochDay()
        val now = java.time.LocalDateTime.of(2026, 10, 23, 16, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        // 同名课程：高数在课表里，但这条是上学期（2025-06-01）的旧作业，已完成
        val oldDone = HomeworkItem("高等数学", "旧作业", "已完成", "", "", 0, "2025-06-01 已完成")
        // 本学期新作业
        val newPending = HomeworkItem("高等数学", "新作业", "未提交", "剩余 3 天", "", 1, "2026-10-20 发布")
        val groups = HomeworkList.groups(
            listOf(oldDone, newPending), now,
            currentCourses = listOf("高等数学"),
            semesterStartEpochDay = start
        )
        assertEquals(listOf(HomeworkBucket.PENDING, HomeworkBucket.OTHER), groups.map { it.bucket })
        assertEquals("旧作业", groups[1].items[0].title)
    }

    @Test
    fun `groups 无行内日期时按课表兜底`() {
        val start = java.time.LocalDate.of(2026, 8, 31).toEpochDay()
        val now = 1_700_000_000_000L
        val a = item(course = "高等数学", leftTime = "剩余 2 天", raw = "r1")
        val b = item(course = "某旧课", status = "已完成", leftTime = "", raw = "r2")
        val groups = HomeworkList.groups(
            listOf(a, b), now,
            currentCourses = listOf("高等数学"),
            semesterStartEpochDay = start
        )
        assertEquals(listOf(HomeworkBucket.PENDING, HomeworkBucket.OTHER), groups.map { it.bucket })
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

    // ---------- M96：旧学期作业过滤 ----------

    @Test
    fun `filterCurrentSemester 过滤旧日期且不在课表的作业`() {
        val start = java.time.LocalDate.of(2026, 9, 7).toEpochDay()
        val old = item(course = "上学期高数", leftTime = "", raw = "").copy(
            rowText = "2025-12-20 发布 · 2026-01-10 23:59 截止"
        )
        val currentDated = item(course = "数字电路技术基础2021", leftTime = "", raw = "").copy(
            rowText = "2026-10-28 发布 · 2026-11-10 23:59 截止"
        )
        val noDate = item(course = "某门课", leftTime = "", raw = "").copy(rowText = "")
        val kept = HomeworkList.filterCurrentSemester(
            listOf(old, currentDated, noDate), start, listOf("高等数学")
        )
        assertEquals(listOf("数字电路技术基础2021", "某门课"), kept.map { it.course })
    }

    @Test
    fun `filterCurrentSemester 课表内的课就算日期旧也保留`() {
        val start = java.time.LocalDate.of(2026, 9, 7).toEpochDay()
        val inTable = item(course = "高等数学", leftTime = "已过期", raw = "").copy(
            rowText = "2025-11-01 发布"
        )
        val kept = HomeworkList.filterCurrentSemester(listOf(inTable), start, listOf("高等数学"))
        assertEquals(1, kept.size)
    }
}
