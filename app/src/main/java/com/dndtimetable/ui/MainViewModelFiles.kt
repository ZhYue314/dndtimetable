package com.dndtimetable.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.dndtimetable.data.BackupCodec
import com.dndtimetable.di.AppGraph
import com.dndtimetable.domain.IcsExport
import com.dndtimetable.scheduling.ScheduleHelper
import com.dndtimetable.system.AppLog
import com.dndtimetable.system.CalendarImport
import com.dndtimetable.system.DevClock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---- 全量备份 / 恢复（JSON 文件；换机迁移） ----

/** 导出：汇总全部课表/课程/特殊日期/规则/节次表，写出 JSON 到用户选择的文件（SAF）。 */
fun MainViewModel.exportBackup(uri: Uri, onResult: (String) -> Unit) = viewModelScope.launch {
    AppLog.a("导出备份文件")
    try {
        val snap = BackupCodec.Snapshot(
            activeScheduleId = AppGraph.settings.getActiveScheduleId(),
            schedules = AppGraph.db.semesterDao().allOnce(),
            courses = AppGraph.db.courseDao().allOnceAll(),
            specials = AppGraph.db.specialDateDao().allOnceAll(),
            rules = AppGraph.db.courseDndRuleDao().allOnceAll(),
            periods = AppGraph.settings.getDefaultPeriods(),
            periodRule = AppGraph.settings.getPeriodRule(),
            dndConfig = AppGraph.settings.dndConfig.first(),
            schedulePeriods = AppGraph.settings.allPeriodOverrides()
        )
        val text = BackupCodec.encode(snap)
        val ok = withContext(Dispatchers.IO) {
            getApplication<Application>().contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } != null
        }
        val msg = if (ok) "已导出：${snap.schedules.size} 个课表 · ${snap.courses.size} 门课程 · ${snap.specials.size} 条假期/调休" else "无法写入所选文件"
        AppLog.a("导出备份结果 $msg")
        onResult(msg)
    } catch (e: Exception) {
        AppLog.a("导出备份失败 ${e.message}")
        onResult(e.message ?: "导出失败")
    }
}

/** 导出调试日志（完整原文，运行自检页「调试日志」）：old+当前日志拼成文本，写到用户选择的文件。 */
fun MainViewModel.exportLog(uri: Uri, onResult: (String) -> Unit) = exportLogText(uri, digest = false, onResult)

/** 导出调试日志（精简摘要，体积约为原文 1/8）：操作/异常逐条保留，其余按天聚合，见 AppLog.exportDigestText。 */
fun MainViewModel.exportDigestLog(uri: Uri, onResult: (String) -> Unit) = exportLogText(uri, digest = true, onResult)

internal fun MainViewModel.exportLogText(uri: Uri, digest: Boolean, onResult: (String) -> Unit) = viewModelScope.launch {
    AppLog.a(if (digest) "导出精简日志" else "导出日志文件")
    val text = withContext(Dispatchers.IO) {
        if (digest) AppLog.exportDigestText() else AppLog.exportText()
    }
    if (text.isEmpty()) { AppLog.a("导出日志结果 暂无日志"); onResult("暂无日志"); return@launch }
    val ok = withContext(Dispatchers.IO) {
        runCatching {
            getApplication<Application>().contentResolver.openOutputStream(uri)?.use {
                it.write(text.toByteArray())
            } != null
        }.getOrDefault(false)
    }
    AppLog.a("导出日志结果 ${if (ok) "成功" else "无法写入所选文件"}（${if (digest) "精简摘要" else "完整"}）")
    onResult(if (ok) "日志已导出" else "无法写入所选文件")
}

/** 恢复第一步：只解析不写库，交给 UI 预览（与导入同一原则：确认后才动数据）。 */
fun MainViewModel.previewBackup(context: Context, uri: Uri, onResult: (BackupCodec.Snapshot?, String?) -> Unit) {
    viewModelScope.launch {
        AppLog.a("选择备份文件（恢复预览）")
        try {
            val text = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: throw Exception("无法读取文件")
            }
            val snap = BackupCodec.decode(text)
            AppLog.a("备份解析成功 ${snap.schedules.size}课表/${snap.courses.size}课程/${snap.specials.size}假期")
            onResult(snap, null)
        } catch (e: Exception) {
            AppLog.a("备份解析失败 ${e.message}")
            onResult(null, e.message ?: "备份解析失败")
        }
    }
}

/** 恢复第二步：覆盖当前全部数据（事务里先清后写，避免写一半）。 */
fun MainViewModel.applyBackup(snap: BackupCodec.Snapshot, onResult: (String) -> Unit) = viewModelScope.launch {
    AppLog.a("恢复备份 ${snap.schedules.size} 课表/${snap.courses.size} 课程")
    try {
        AppGraph.db.withTransaction {
            AppGraph.db.courseDao().deleteEverything()
            AppGraph.db.specialDateDao().deleteEverything()
            AppGraph.db.courseDndRuleDao().deleteEverything()
            AppGraph.db.semesterDao().deleteAll()
            snap.schedules.forEach { AppGraph.db.semesterDao().insert(it) }
            snap.courses.forEach { AppGraph.db.courseDao().insert(it) }
            AppGraph.db.specialDateDao().insertAll(snap.specials)
            AppGraph.db.courseDndRuleDao().insertAll(snap.rules)
        }
        AppGraph.settings.setDefaultPeriods(snap.periods)
        snap.schedulePeriods.forEach { (id, list) -> AppGraph.settings.setPeriodsFor(id, list) }
        AppGraph.settings.setPeriodRule(snap.periodRule.durMin, snap.periodRule.breakMin, snap.periodRule.bigBreakMin)
        AppGraph.settings.setDndConfig(snap.dndConfig)
        AppGraph.settings.setActiveScheduleId(snap.activeScheduleId)
        runCatching { ScheduleHelper.seedBuiltinHolidays(AppGraph.db.semesterDao().byIdOnce(snap.activeScheduleId)) }
        refresh()
        val msg = "已恢复：${snap.schedules.size} 个课表 · ${snap.courses.size} 门课程 · ${snap.specials.size} 条假期/调休"
        AppLog.a("恢复备份结果 $msg")
        onResult(msg)
    } catch (e: Exception) {
        AppLog.a("恢复备份失败 ${e.message}")
        onResult(e.message ?: "恢复失败")
    }
}

/** 导出活动课表为 .ics（系统日历可直接导入；按实际口径展开，含放假跳过与调休补课）。 */
fun MainViewModel.exportIcs(uri: Uri, onResult: (String) -> Unit) = viewModelScope.launch {
    AppLog.a("导出 .ics 日历文件")
    try {
        val sid = ScheduleHelper.ensureDefaultSchedule()
        val sem = AppGraph.db.semesterDao().byIdOnce(sid) ?: throw Exception("请先设置学期")
        val courses = AppGraph.db.courseDao().allCoursesOnce(sid)
        if (courses.none { it.enabled }) throw Exception("当前课表还没有课程")
        val text = IcsExport.build(
            sem, courses, AppGraph.db.specialDateDao().allOnce(sid), AppGraph.settings.getPeriodsFor(sid),
            ZoneId.systemDefault(), Instant.ofEpochMilli(DevClock.nowMs())
        )
        val ok = withContext(Dispatchers.IO) {
            getApplication<Application>().contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } != null
        }
        val n = text.split("BEGIN:VEVENT").size - 1
        val msg = if (ok) "已导出 $n 节课" else "无法写入所选文件"
        AppLog.a("导出 .ics 结果 $msg")
        onResult(msg)
    } catch (e: Exception) {
        AppLog.a("导出 .ics 失败 ${e.message}")
        onResult(e.message ?: "导出失败")
    }
}

// ---- 一键导入系统日历 ----

/** 可写日历列表（调用前 UI 已确保拿到日历权限）。 */
fun MainViewModel.loadCalendars(onResult: (List<CalendarImport.Cal>) -> Unit) = viewModelScope.launch {
    onResult(withContext(Dispatchers.IO) { runCatching { CalendarImport.calendars(getApplication()) }.getOrDefault(emptyList()) })
}

/** 一键把当前课表写入系统日历：先清上次导入的（防重复），remindMin>0 时每节课提前提醒。 */
fun MainViewModel.importToCalendar(calendarId: Long, remindMin: Int, onResult: (String) -> Unit) = viewModelScope.launch {
    AppLog.a("导入系统日历 calendarId=$calendarId 提前$remindMin 分钟")
    try {
        val sid = ScheduleHelper.ensureDefaultSchedule()
        val sem = AppGraph.db.semesterDao().byIdOnce(sid) ?: throw Exception("请先设置学期")
        val courses = AppGraph.db.courseDao().allCoursesOnce(sid)
        if (courses.none { it.enabled }) throw Exception("当前课表还没有课程")
        val events = IcsExport.expand(
            sem, courses, AppGraph.db.specialDateDao().allOnce(sid),
            AppGraph.settings.getPeriodsFor(sid), ZoneId.systemDefault()
        )
        if (events.isEmpty()) throw Exception("按当前学期展开后没有课程")
        val n = withContext(Dispatchers.IO) { CalendarImport.replaceAll(getApplication(), calendarId, events, remindMin) }
        val msg = "已导入 $n 节课到日历" + if (remindMin > 0) "（提前 $remindMin 分钟提醒）" else ""
        AppLog.a("导入系统日历结果 $msg")
        onResult(msg)
    } catch (e: Exception) {
        AppLog.a("导入系统日历失败 ${e.message}")
        onResult(e.message ?: "导入失败")
    }
}

/** 从系统日历移除本 App 导入的课程事件。 */
fun MainViewModel.removeFromCalendar(onResult: (String) -> Unit) = viewModelScope.launch {
    AppLog.a("移除系统日历中的课表")
    try {
        val n = withContext(Dispatchers.IO) { CalendarImport.removeAll(getApplication()) }
        val msg = if (n > 0) "已移除 $n 节课" else "没有本 App 导入的日历事件"
        AppLog.a("移除系统日历结果 $msg")
        onResult(msg)
    } catch (e: Exception) {
        AppLog.a("移除系统日历失败 ${e.message}")
        onResult(e.message ?: "移除失败")
    }
}
