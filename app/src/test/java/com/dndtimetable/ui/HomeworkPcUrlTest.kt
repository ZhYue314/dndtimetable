package com.dndtimetable.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 手机「继续答题」URL → 电脑版作答页 URL 的纯逻辑单测。 */
class HomeworkPcUrlTest {

    private val mobile =
        "https://mooc1-api.chaoxing.com/mooc-ans/work/phone/doHomeWork" +
            "?courseId=266180510&workId=57343344&cpi=482931714&workAnswerId=56650494" +
            "&classId=152206765&oldWorkId=&mooc=1&msgId=0&source=0&checkIntegrity=true" +
            "&enc=1b91d2dd0dd51e56493459f2e9034cea&ios_focus_problem="

    @Test
    fun `继续答题链接转成电脑版作答页`() {
        val pc = toPcWorkUrl(mobile)
        assertEquals(
            "https://mooc1.chaoxing.com/mooc-ans/mooc2/work/task" +
                "?courseId=266180510&classId=152206765&cpi=482931714" +
                "&workId=57343344&answerId=56650494" +
                "&enc=1b91d2dd0dd51e56493459f2e9034cea",
            pc
        )
    }

    @Test
    fun `可以换备用域`() {
        val pc = toPcWorkUrl(mobile, "mooc1-api.chaoxing.com")
        assertEquals(true, pc?.startsWith("https://mooc1-api.chaoxing.com/mooc-ans/mooc2/work/task?"))
    }

    @Test
    fun `没有答题记录时 answerId 用 0`() {
        val noAnswer = mobile.replace("workAnswerId=56650494", "workAnswerId=")
        val pc = toPcWorkUrl(noAnswer)
        assertEquals(true, pc?.contains("&answerId=0&"))
    }

    @Test
    fun `非作答页或缺关键参数返回 null`() {
        assertNull(toPcWorkUrl("https://mooc1-api.chaoxing.com/work/stu-work"))
        assertNull(toPcWorkUrl(mobile.replace("enc=", "encx=")))
        assertNull(toPcWorkUrl(mobile.replace("cpi=482931714&", "")))
        assertNull(toPcWorkUrl(""))
    }
}
