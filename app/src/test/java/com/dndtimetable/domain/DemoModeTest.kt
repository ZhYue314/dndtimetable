package com.dndtimetable.domain

import com.dndtimetable.data.db.Course
import com.dndtimetable.data.db.WeekType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 演示模式名称映射测试（开发者选项：显示层课程/教师/地点/作业编号，真实数据不变）。
 * 关键约束：编号必须与数据库返回顺序无关（Room 的 allCoursesOnce 没有 ORDER BY），
 * 且同一份数据在首页/课表/作业页/通知/小组件里编号一致。
 */
class DemoModeTest {

    private fun course(
        id: Long,
        name: String,
        weekday: Int,
        start: Int,
        teacher: String? = null,
        location: String? = null,
        enabled: Boolean = true
    ) = Course(
        id = id, name = name, weekday = weekday, startPeriod = start, endPeriod = start + 1,
        startWeek = 1, endWeek = 16, weekType = WeekType.ALL,
        teacher = teacher, location = location, enabled = enabled
    )

    private val courses = listOf(
        course(3, "计算机网络", 3, 1, teacher = "张老师", location = "S50607 实验室"),
        course(1, "高等数学（A）", 1, 1, teacher = "李老师", location = "S101"),
        course(2, "大学英语", 1, 3, teacher = "李老师", location = "S102"),
        course(4, "体育", 5, 3, teacher = "王老师", location = "S101")
    )

    @Test
    fun `课程按星期与起始节编号`() {
        val demo = DemoNames.build(courses)
        // 周一 1 节 → 演示课程1；周一 3 节 → 演示课程2；周三 → 3；周五 → 4
        assertEquals("演示课程1", demo.courseName("高等数学（A）"))
        assertEquals("演示课程2", demo.courseName("大学英语"))
        assertEquals("演示课程3", demo.courseName("计算机网络"))
        assertEquals("演示课程4", demo.courseName("体育"))
        // 按 id 取同理（课表/首页按 id 映射，即使重名也不会串号）
        assertEquals("演示课程3", demo.course(courses.first { it.id == 3L }).name)
    }

    @Test
    fun `数据库返回顺序不同时编号仍一致`() {
        val a = DemoNames.build(courses)
        val b = DemoNames.build(courses.shuffled())
        courses.forEach {
            assertEquals(a.course(it).name, b.course(it).name)
            assertEquals(a.teacher(it.teacher), b.teacher(it.teacher))
            assertEquals(a.location(it.location), b.location(it.location))
        }
    }

    @Test
    fun `教师与地点按首次出现去重编号`() {
        val demo = DemoNames.build(courses)
        // 周一 1 节先出现李老师 → 教师1；同一老师复用同一号；张老师 → 教师2；王老师 → 教师3
        assertEquals("教师1", demo.teacher("李老师"))
        assertEquals("教师2", demo.teacher("张老师"))
        assertEquals("教师3", demo.teacher("王老师"))
        // 地点同理：S101 首次出现在第 1 门课 → 演示地点1；S102 → 2；S50607 实验室 → 3
        assertEquals("演示地点1", demo.location("S101"))
        assertEquals("演示地点2", demo.location("S102"))
        assertEquals("演示地点3", demo.location("S50607 实验室"))
        assertNull(demo.teacher(null))
        assertNull(demo.location(null))
    }

    @Test
    fun `课程副本只换显示字段`() {
        val demo = DemoNames.build(courses)
        val raw = courses.first { it.id == 1L }
        val shown = demo.course(raw)
        assertEquals("演示课程1", shown.name)
        assertEquals("教师1", shown.teacher)
        assertEquals("演示地点1", shown.location)
        // 其余字段原样：写库/排程/颜色/免打扰策略都依赖它们
        assertEquals(raw.id, shown.id)
        assertEquals(raw.weekday, shown.weekday)
        assertEquals(raw.startPeriod, shown.startPeriod)
        assertEquals(raw.endPeriod, shown.endPeriod)
        assertEquals(raw.startWeek, shown.startWeek)
        assertEquals(raw.endWeek, shown.endWeek)
        assertEquals(raw.weekType, shown.weekType)
        assertEquals(raw.enabled, shown.enabled)
    }

    @Test
    fun `作业页额外课程继续编号且幂等`() {
        val demo = DemoNames.build(courses)
        // 学习通里的往年课程（课表没有）：按拼音排序后从 n+1 继续编号，避免真实课名从作业页泄漏
        val extended = demo.withExtraCourses(listOf("形势与政策", "大学物理", "形势与政策"))
        val names = listOf("形势与政策", "大学物理").map { extended.courseName(it) }
        assertTrue(names.all { it.startsWith("演示课程") })
        assertTrue(names.none { it == "形势与政策" || it == "大学物理" })
        assertEquals(2, names.distinct().size)
        // 本地课程编号不受影响
        assertEquals("演示课程1", extended.courseName("高等数学（A）"))
        // 幂等：再补一次同样的名字不会继续往后编号
        assertEquals(extended.courseName("形势与政策"), extended.withExtraCourses(listOf("形势与政策", "大学物理")).courseName("形势与政策"))
    }

    @Test
    fun `归一化课程名可匹配学习通截断名`() {
        val demo = DemoNames.build(courses)
        // 学习通可能把课程名截断成「高等数学（A）…」/带书名号，归一化后应认成同一门课
        assertEquals("演示课程1", demo.courseName("《高等数学（A）...》"))
        assertEquals("演示课程2", demo.courseName("大学英语"))
    }

    @Test
    fun `作业按列表顺序编号且归档补编不重号`() {
        val items = listOf(
            HomeworkItem(course = "高等数学（A）", title = "第一章作业", status = "未交", leftTime = "剩余 3 天"),
            HomeworkItem(course = "高等数学（A）", title = "第二章作业", status = "未交", leftTime = "剩余 4 天"),
            HomeworkItem(course = "大学英语", title = "Unit 1", status = "已完成", leftTime = "")
        )
        val archivedOnly = listOf(ArchivedHomework(course = "大学英语", title = "旧作业", archivedAt = 1L))
        val demo = DemoHomeworkNames.build(items, archivedOnly)
        assertEquals("作业1", demo.title("高等数学（A）", "第一章作业"))
        assertEquals("作业2", demo.title("高等数学（A）", "第二章作业"))
        assertEquals("作业3", demo.title("大学英语", "Unit 1"))
        assertEquals("作业4", demo.title("大学英语", "旧作业"))
        // 同一身份（课程+作业名，与归档 key 一致）编号稳定；空白标题原样返回（调用方显示「未命名作业」）
        assertEquals("作业1", demo.title("高等数学（A）", "第一章作业"))
        assertEquals("  ", demo.title("高等数学（A）", "  "))
        // 不认识的作业不泄漏真实名（回退通用「作业」）
        assertEquals("作业", demo.title("未知课程", "真实作业名"))
    }
}
