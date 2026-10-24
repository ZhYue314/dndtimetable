package com.dndtimetable.ui

import com.dndtimetable.domain.PcHomeworkParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 学习通电脑版页面 HTML 解析的纯逻辑单测。 */
class HomeworkPcParserTest {

    @Test
    fun `课程列表解析课程班级与课程名`() {
        val html = """
            <div class="course">
              <a title="高等数学" href="https://mooc1.chaoxing.com/visit/stucoursemiddle?courseid=111&clazzid=222&personid=3">课程</a>
              <a href="https://mooc1.chaoxing.com/visit/stucoursemiddle?courseid=111&clazzid=222">重复入口</a>
              <a title="大学物理" href="https://mooc1.chaoxing.com/visit/stucoursemiddle?courseid=333&clazzid=444">x</a>
            </div>
        """.trimIndent()
        val courses = PcHomeworkParser.parseCourseList(html)
        assertEquals(2, courses.size)
        assertEquals("111", courses[0].courseId)
        assertEquals("222", courses[0].classId)
        assertEquals("高等数学", courses[0].name)
        assertEquals("333", courses[1].courseId)
        assertEquals("大学物理", courses[1].name)
    }

    @Test
    fun `PC课程列表li模板解析cpi与enc`() {
        val html = """
        <ul>
          <li class="course clearfix" courseId="555" clazzId="666" personId="777" enc="ffee0011">
            <div class="course-name" title="数据结构">数据结构</div>
          </li>
          <li class="course clearfix" courseid="888" clazzid="999" personid="111" title="操作系统"></li>
        </ul>
        """.trimIndent()
        val courses = PcHomeworkParser.parseCourseList(html)
        assertEquals(2, courses.size)
        assertEquals("数据结构", courses[0].name)
        assertEquals("777", courses[0].cpi)
        assertEquals("ffee0011", courses[0].enc)
        assertEquals("操作系统", courses[1].name)
        assertEquals("111", courses[1].cpi)
    }

    @Test
    fun `课程主页隐藏字段解析`() {
        val html = """<input type="hidden" name="cpi" value="999">
            <input name="workEnc" type="hidden" value="abcdef0123" />
            <input type="text" name="foo" value="bar">"""
        val map = PcHomeworkParser.parseHiddenInputs(html)
        assertEquals("999", map["cpi"])
        assertEquals("abcdef0123", map["workEnc"])
        assertEquals(null, map["foo"])
    }

    @Test
    fun `作业列表解析标题状态与详情URL`() {
        val html = """
        <ul>
          <li class="clearfix" data="https://mooc1.chaoxing.com/mooc-ans/mooc2/work/task?courseId=111&amp;classId=222&amp;cpi=999&amp;workId=555&amp;answerId=0&amp;enc=e1"
              aria-label="第一次作业 ; 未交">
            <div>剩余 2 天 3 小时</div>
          </li>
          <li data="https://mooc1.chaoxing.com/mooc-ans/mooc2/work/task?courseId=111&amp;classId=222&amp;cpi=999&amp;workId=556&amp;answerId=777&amp;enc=e2"
              aria-label="第二次作业 ; 待批阅"></li>
        </ul>
        """.trimIndent()
        val works = PcHomeworkParser.parseWorkList(html)
        assertEquals(2, works.size)
        assertEquals("第一次作业", works[0].title)
        assertEquals("未交", works[0].status)
        assertTrue(works[0].leftTime.contains("剩余"))
        assertTrue(works[0].raw.contains("courseId=111&classId=222"))
        assertTrue(works[0].raw.contains("workId=555"))
        assertEquals("待批阅", works[1].status)
        assertTrue(works[1].raw.contains("workId=556"))
    }

    @Test
    fun `登录页判断`() {
        assertTrue(
            PcHomeworkParser.isLoginPage(
                "<html><title>登录</title><form action=\"https://passport2.chaoxing.com/fanyalogin\">"
            )
        )
        assertFalse(PcHomeworkParser.isLoginPage("<html><title>作业</title><div class=q></div>"))
    }
}
