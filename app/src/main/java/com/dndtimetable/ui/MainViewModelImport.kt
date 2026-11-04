package com.dndtimetable.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.dndtimetable.data.db.Course
import com.dndtimetable.data.db.DndPolicy
import com.dndtimetable.data.db.Semester
import com.dndtimetable.data.db.WeekType
import com.dndtimetable.data.prefs.PeriodTable
import com.dndtimetable.di.AppGraph
import com.dndtimetable.domain.DemoNames
import com.dndtimetable.domain.ScheduleEngine
import com.dndtimetable.importx.TextImporter
import com.dndtimetable.importx.WebTableParser
import com.dndtimetable.importx.XlsxImporter
import com.dndtimetable.scheduling.ScheduleHelper
import com.dndtimetable.system.AppLog
import com.dndtimetable.system.DevClock
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 新建课程的默认免打扰策略：网络课/MOOC 默认关闭自动免打扰，其余继承全局。 */
internal fun MainViewModel.withOnlineDefault(c: Course): Course =
    if (c.dndPolicy == DndPolicy.INHERIT)
        c.copy(dndPolicy = ScheduleEngine.defaultPolicyFor(c.name, c.teacher, c.location))
    else c

/** 默认课表名：无「默认课表」用「默认课表」，否则「默认课表N」取第一个未占用的名字。 */
/** 「默认课表 / 默认课表N」去重取名（新建与导入共用）。 */
private suspend fun MainViewModel.nextDefaultName(): String {
    val names = AppGraph.db.semesterDao().allOnce().map { it.name }.toSet()
    var i = 0
    while (true) {
        val name = if (i == 0) "默认课表" else "默认课表$i"
        if (name !in names) return name
        i++
    }
}

fun MainViewModel.nextDefaultScheduleName(onResult: (String) -> Unit) = viewModelScope.launch {
    onResult(nextDefaultName())
}

/**
 * 生成指定课表（[scheduleId]，null=活动课表）的分享文字：元数据头（#名称/#开学/#周数，
 * 供 TextImporter 解析写入学期设置）+ 标准 7 列课程行（与 AI 生成格式一致，对方走「文字导入课表」）。
 * 节次时间表/特殊日期不随分享覆盖（导入方保持本地设置）。
 */
fun MainViewModel.buildShareText(scheduleId: Long? = null, onResult: (String) -> Unit) = viewModelScope.launch {
    AppLog.a("生成课表分享文字")
    val sid = scheduleId ?: ScheduleHelper.ensureDefaultSchedule()
    val sem = AppGraph.db.semesterDao().byIdOnce(sid) ?: return@launch
    val all = AppGraph.db.courseDao().allCoursesOnce(sid)
    // 演示模式：分享文字里的课名/教师/地点也用演示名（分享内容常被截图/转发；编号与 App 内一致）
    val demo = if (AppGraph.settings.demoMode.first()) DemoNames.build(all) else null
    val courses = all.filter { it.enabled }
        .sortedWith(compareBy({ it.weekday }, { it.startPeriod }, { it.startWeek }))
        .map { demo?.course(it) ?: it }
    val sb = StringBuilder()
    sb.appendLine("#dndtimetable 课表")
    sb.appendLine("#名称: ${sem.name}")
    sb.appendLine("#开学: ${LocalDate.ofEpochDay(sem.startEpochDay)}")
    sb.appendLine("#周数: ${sem.totalWeeks}")
    sb.appendLine("课程名称|星期|开始节数|结束节数|老师|地点|周数")
    courses.forEach { c ->
        val weeks = when (c.weekType) {
            WeekType.ALL -> "${c.startWeek}-${c.endWeek}"
            WeekType.ODD -> "${c.startWeek}-${c.endWeek}单"
            WeekType.EVEN -> "${c.startWeek}-${c.endWeek}双"
        }
        sb.appendLine("${c.name}|${c.weekday}|${c.startPeriod}|${c.endPeriod}|${c.teacher ?: ""}|${c.location ?: ""}|$weeks")
    }
    onResult(sb.toString())
}

/**
 * 文件导入第一步：只解析不写库，结果交给 UI 预览确认（避免解析错了还覆盖掉原课表）。
 * onResult：(解析结果, 错误信息)，二者必居其一。
 */
fun MainViewModel.previewFileImport(context: Context, uri: Uri, onResult: (XlsxImporter.Result?, String?) -> Unit) {
    viewModelScope.launch {
        AppLog.a("文件导入：选择文件解析预览")
        try {
            val maxPeriod = PeriodTable.MAX_PERIODS   // 按上限解析；超出当前节次表的课在导入确认时自动扩容（importParsed）
            // 文件完全没写周次时，按当前学期周数兜底，而不是只导入第 1 周
            val weeks = AppGraph.db.semesterDao().byIdOnce(ScheduleHelper.ensureDefaultSchedule())?.totalWeeks ?: 20
            // 解压 xlsx + DOM 解析是 I/O+CPU，放 IO 线程，导入预览不卡 UI
            val parsed = withContext(Dispatchers.IO) { XlsxImporter.import(context, uri, maxPeriod, weeks) }
            AppLog.a("文件解析结果 ${parsed.courses.size}门课 ${parsed.notes.size}条备注 警告=${parsed.warnings.joinToString("；")}")
            onResult(parsed, null)
        } catch (e: Exception) {
            AppLog.a("文件解析失败 ${e.message}")
            onResult(null, e.message ?: "导入失败")
        }
    }
}

/**
 * 教务网页导入：WebView 抓到的 DOM 表格网格 JSON（[table][row][col]）→ 逐表解析取最优，
 * 先预览后写库（与文件导入同流程）。
 */
fun MainViewModel.previewWebTables(json: String, onResult: (XlsxImporter.Result?, String?) -> Unit) {
    viewModelScope.launch {
        AppLog.a("教务网页导入：解析表格")
        try {
            val maxPeriod = PeriodTable.MAX_PERIODS   // 按上限解析；超出当前节次表的课在导入确认时自动扩容（importParsed）
            val weeks = AppGraph.db.semesterDao().byIdOnce(ScheduleHelper.ensureDefaultSchedule())?.totalWeeks ?: 20
            // 整页表格 JSON 解析是 CPU 活，放 IO 线程
            val result = withContext(Dispatchers.IO) {
                val tables = WebTableParser.parse(json) ?: throw Exception("页面数据读取失败，请重试")
                if (tables.isEmpty()) throw Exception("未找到表格：先登录并进入「个人课表」页，再点导入")
                val r = WebTableParser.parseAll(tables, maxPeriod, weeks)
                AppLog.a("网页解析结果 ${tables.size}张表 → ${r.courses.size}门课；警告=${r.warnings}")
                r
            }
            onResult(result, null)
        } catch (e: Exception) {
            AppLog.a("网页解析失败 ${e.message}")
            onResult(null, e.message ?: "解析失败")
        }
    }
}

fun MainViewModel.setJiaowuUrl(v: String) = viewModelScope.launch { AppGraph.settings.setJiaowuUrl(v) }

/** 文件导入第二步：预览确认后写库（覆盖/新建由 UI 选定，见 importParsed）。 */
fun MainViewModel.commitFileImport(res: XlsxImporter.Result, name: String, intoNew: Boolean, onResult: (String?) -> Unit) {
    viewModelScope.launch {
        AppLog.a("文件导入：确认写入 intoNew=$intoNew name=$name")
        val result = try {
            withWarnings(importParsed(res.courses, res.notes, name, intoNew), res.warnings)
        } catch (e: Exception) {
            e.message ?: "导入失败"
        }
        AppLog.a("文件导入结果 $result")
        refresh()
        onResult(result)
    }
}

/**
 * 从粘贴文字导入课表（AI 生成的标准格式，格式见 TextImporter）。
 * 与 xlsx 同一流程：先解析，识别不到课程或解析失败都不写库。
 */
fun MainViewModel.importFromText(text: String, name: String, intoNew: Boolean, onResult: (String?) -> Unit) {
    viewModelScope.launch {
        AppLog.a("文字导入课表 intoNew=$intoNew name=$name")
        val result = try {
            val res = TextImporter.parse(text, PeriodTable.MAX_PERIODS)
            if (res.courses.isEmpty()) {
                "未识别到课程：需「课程名|星期|开始节|结束节|老师|地点|周数」格式"
            } else {
                withWarnings(importParsed(res.courses, emptyList(), name, intoNew, res.meta), res.warnings) +
                    if (res.badLines.isEmpty()) "" else "；${res.badLines.size} 行无法识别，已跳过"
            }
        } catch (e: Exception) {
            e.message ?: "导入失败"
        }
        AppLog.a("文字导入结果 $result")
        refresh()
        onResult(result)
    }
}

/** 解析诊断（少了哪些课、为什么）附在结果后面，让用户看得见而不是被静默丢课。零课程时也要给原因。 */
internal fun MainViewModel.withWarnings(msg: String, warnings: List<String>): String =
    if ((msg.startsWith("导入成功") || msg.startsWith("未识别到课程")) && warnings.isNotEmpty())
        msg + "；" + warnings.joinToString("；")
    else msg

/**
 * 课表写入共用逻辑（xlsx / 文字导入）：
 *   intoNew=false → 覆盖当前课表：清空其课程后写入，名称改为 name；
 *   intoNew=true  → 新建课表：继承当前学期设置，导入后切换为活动课表。
 * [meta]（文字导入的分享头）带开学日期/总周数时一并写入学期设置（归一到周一）。
 * 返回成功信息或错误信息。
 */
internal suspend fun MainViewModel.importParsed(
    courses: List<Course>, notes: List<String>, name: String, intoNew: Boolean,
    meta: TextImporter.ShareMeta? = null
): String {
    // 一门课都没解析出来时绝不写库：否则「覆盖当前课表」会先清空原课表再提示「导入成功：0 门课」
    if (courses.isEmpty()) {
        return "未识别到课程：请用 .xls/.xlsx/.csv 文件，或改用「文字导入课表」"
    }
    val displayName = name.ifBlank { "我的课表" }
    val metaStart = meta?.startEpochDay?.let { ScheduleEngine.anchorStart(LocalDate.ofEpochDay(it)).toEpochDay() }
    val metaWeeks = meta?.totalWeeks
    val dao = AppGraph.db.semesterDao()
    val cur = dao.byIdOnce(ScheduleHelper.ensureDefaultSchedule())
    val sid = if (intoNew) {
        // 新课表的节次表默认复制当前课表（每张课表独立；导入的学校作息不同再单独改）
        val inheritedPeriods = AppGraph.settings.getActivePeriods()
        val nid = dao.insert(
            Semester(
                name = displayName,
                startEpochDay = metaStart ?: cur?.startEpochDay ?: DevClock.today().toEpochDay(),
                totalWeeks = metaWeeks ?: cur?.totalWeeks ?: 20
            )
        )
        AppGraph.settings.setPeriodsFor(nid, inheritedPeriods)
        AppGraph.settings.setActiveScheduleId(nid)
        nid
    } else {
        if (cur != null) {
            val updated = cur.copy(
                name = displayName,
                startEpochDay = metaStart ?: cur.startEpochDay,
                totalWeeks = metaWeeks ?: cur.totalWeeks
            )
            if (updated != cur) dao.update(updated)
        }
        cur?.id ?: ScheduleHelper.ensureDefaultSchedule()
    }
    // 课表带的节次超出当前节次表（如 11-12 节）：导入确认时自动扩容，新节按规则顺延时间，免得先手动调节数再重导
    val need = courses.maxOf { it.endPeriod }
    val curPeriods = AppGraph.settings.getPeriodsFor(sid)
    val expanded = need > curPeriods.size
    if (expanded) AppGraph.settings.setPeriodsFor(sid, PeriodTable.extend(curPeriods, need, AppGraph.settings.getPeriodRule()))
    // 覆盖导入 = 先删旧再写新：必须放在事务里，否则中途失败/进程被杀会丢原课表
    AppGraph.db.withTransaction {
        AppGraph.db.courseDao().deleteAllOf(sid)
        AppGraph.db.courseDndRuleDao().deleteAllOf(sid)
        courses.forEach { AppGraph.db.courseDao().insert(withOnlineDefault(it).copy(id = 0, scheduleId = sid)) }
        notes.forEach { nm ->
            AppGraph.db.courseDao().insert(
                Course(name = nm, weekday = 1, startPeriod = 1, endPeriod = 1,
                    startWeek = 1, endWeek = 1, weekType = WeekType.ALL, enabled = false, scheduleId = sid)
            )
        }
    }
    runCatching { ScheduleHelper.seedBuiltinHolidays(AppGraph.db.semesterDao().byIdOnce(sid)) }   // 导入课表时播种法定节假日（幂等，仅一次）
    // 导入明细逐门落日志：「导入成功但课表显示不对」时，对着日志核对每门课的星期/节次/周次即可定位
    AppLog.a("导入明细 目标课表=$sid「$displayName」 intoNew=$intoNew 共${courses.size}门 节次表=${curPeriods.size}节${if (expanded) "→${need}节" else ""}")
    courses.forEach { c ->
        AppLog.a(
            "导入明细 ${c.name}｜周${ScheduleEngine.weekdayName(c.weekday)} 第${c.startPeriod}-${c.endPeriod}节 " +
                "第${c.startWeek}-${c.endWeek}周${weekTypeNames[c.weekType]}｜师=${c.teacher ?: "-"} 地=${c.location ?: "-"}｜启用=${c.enabled}"
        )
    }
    notes.forEach { nm -> AppLog.a("导入明细 备注行(未启用) $nm") }
    return "导入成功：${courses.size} 门课" +
        (if (expanded) " · 节次表自动扩到 $need 节" else "") +
        if (notes.isEmpty()) "" else " · ${notes.size} 条备注"
}
