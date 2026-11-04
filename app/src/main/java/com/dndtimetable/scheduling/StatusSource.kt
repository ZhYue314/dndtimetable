package com.dndtimetable.scheduling

import android.content.Context
import com.dndtimetable.data.prefs.DndConfig
import com.dndtimetable.di.AppGraph
import com.dndtimetable.system.DevClock
import com.dndtimetable.domain.DemoNames
import com.dndtimetable.domain.Status
import com.dndtimetable.domain.computeStatus
import java.time.ZoneId
import kotlinx.coroutines.flow.first

object StatusSource {
    suspend fun load(context: Context): Status {
        val sid = AppGraph.settings.getActiveScheduleId()
        val semester = AppGraph.db.semesterDao().byIdOnce(sid)
        val courses = AppGraph.db.courseDao().allCoursesOnce(sid)
        val specials = AppGraph.db.specialDateDao().allOnce(sid)
        val rules = AppGraph.db.courseDndRuleDao().allOnce(sid)
        val periods = AppGraph.settings.getActivePeriods()
        val rule = AppGraph.settings.periodRule.first()
        val pre = AppGraph.settings.bufferPre.first()
        val post = AppGraph.settings.bufferPost.first()
        val lead = AppGraph.settings.noticeLeadMin.first()
        // 演示模式：状态里的课名/地点换成演示名（通知与前台服务卡都读这里）。
        // 刻意在 computeStatus **之后**替换：引擎照常用真实课程计算窗口/事件（去重依赖课程内容），
        // 只改最终展示字段，不改变任何排程与静音语义。
        val status = computeStatus(
            semester, courses, specials, periods, ZoneId.systemDefault(),
            DevClock.now(), pre, post, lead, rule, rules, AppGraph.settings.weekendDnd.first()
        )
        val demo = if (AppGraph.settings.demoMode.first()) DemoNames.build(courses) else null
        if (demo == null) return status
        return status.copy(
            currentCourse = status.currentCourse?.let { demo.courseName(it) },
            nextCourseName = status.nextCourseName?.let { demo.courseName(it) },
            nextCourseRoom = demo.location(status.nextCourseRoom)
        )
    }

    /**
     * 上课时实际使用的静音方式：若当前正在上的课单独指定了方式（[Status.currentCourseDnd]）则用它，
     * 否则用全局设置。DND_START 闹钟在**上课时刻**触发，此时该课的静音窗口恰好打开，故能正确取到。
     */
    suspend fun effectiveDndConfig(context: Context): DndConfig {
        val global = AppGraph.settings.dndConfig.first()
        return runCatching { load(context).currentCourseDnd }.getOrNull() ?: global
    }
}
