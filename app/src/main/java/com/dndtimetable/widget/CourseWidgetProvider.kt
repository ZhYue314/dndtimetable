package com.dndtimetable.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.RemoteViews
import com.dndtimetable.MainActivity
import com.dndtimetable.R
import com.dndtimetable.data.db.Semester
import com.dndtimetable.data.prefs.PeriodTable
import com.dndtimetable.di.AppGraph
import com.dndtimetable.domain.ScheduleEngine
import com.dndtimetable.domain.Status
import com.dndtimetable.scheduling.ScheduleHelper
import com.dndtimetable.scheduling.StatusSource
import com.dndtimetable.system.AppLog
import com.dndtimetable.system.DevClock
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 单一可缩放小组件，按「格子数」（min 宽/高，约 70dp/格）选择布局：
 * - 1×1      widget_small：状态图标 + 下次时间
 * - n×1      widget_row   ：横条（当前/下一节大字）
 * - 1×n      文字描述条目：头部 + 课程名（可换行）/地址（仅字母数字）/时间段 多条
 * - 2×n      窄式条目：色条 + 课程名/教室 老师/时间段（图2 样式）
 * - n×m(n≥3) 宽式条目：色条 + 课程名/教室 老师，右侧两行时间（图3 样式）
 * 内容按「今天 + 明天」双区展示：今天的课没上完 → 上今天下明天；今天全上完 → 上明天下今天
 * （与 App 首页「今天/明天课程」一致）；今天无课：明天有课则列明天的课（带「明日」标），
 * 再远的有课日不列课、只显示「今日无课 + 下次上课 M.d 周X」（与首页「今天没有课」口径一致，
 * 修掉放假期间小组件列出节后课程、看起来像今天有课的 bug）。
 */
class CourseWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        // 兜底重排（P1-10 看门狗）：小组件按 updatePeriodMillis 每 30 分钟唤起一次，
        // 趁机恢复被「强制停止/异常」清掉的闹钟——桌上有小组件即自愈，无需手动打开 App。
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { ScheduleHelper.scheduleNext(context.applicationContext) }
        }
        requestRender(context, ids.toList())
    }

    override fun onEnabled(context: Context) {
        updateAll(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle
    ) {
        requestRender(context, listOf(appWidgetId))
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        // 删除后清掉指纹与待渲染，避免 id 被系统复用时误判「内容未变」而漏渲染
        appWidgetIds.forEach {
            lastFingerprint.remove(it)
            pendingIds.remove(it)
        }
    }

    companion object {
        private const val TAG = "dndtimetable"
        private const val CELL_DP = 70     // 每格大约 70dp（含边距）
        private const val CELL_OFFSET = 30 // 系统公式 minSize = 70*格数 - 30

        private const val STATE_PAST = 0
        private const val STATE_CURRENT = 1
        private const val STATE_UPCOMING = 2

        private data class Timeline(
            val startMin: Int, val endMin: Int, val name: String,
            val room: String?, val teacher: String?,
            val dayOffset: Int = 0,            // 相对今天的天数：0=今天、1=明日、2=后天、≥3=具体日期
            val isPast: Boolean = false        // 今天已上完的课 → 时间前显示「已上」（与日期标签同款样式）
        )

        private data class WidgetData(
            val status: Status,
            val semester: Semester?,
            val timeline: List<Timeline>,   // 已排序：今天区 + 第二区（今天未上完：上今天下第二；全上完：上第二下今天）
            val colorMap: Map<String, Int>, // 课程名 → 色值（与 App 课表同算法同色）
            val nowMs: Long,
            val today: LocalDate,           // 头部日期（今天）
            val nextDayDate: LocalDate?,    // 第二区日期（≥3 天时标签显示 M.d）
            /** 今天无课且明天也没课：空态第二行「下次上课 M.d 周X」；null = 近期无课。 */
            val hint: String? = null,
            /** 演示模式：窄文字版地址不做「只取字母数字」，直接显示演示地点名。 */
            val demoMode: Boolean = false
        )

        /** dp → 格子数（≥1）。系统报告 minSize 约 70*格数-30。 */
        private fun cellCount(dp: Int): Int = ((dp + CELL_OFFSET) / CELL_DP).coerceAtLeast(1)

        /**
         * 列表条目（课程）数：按高度格数加成（条目行高已压缩，尽量填满不留大片空白）。
         * - 1×n 文字条目（无时间行、课程名可两行）：1×2→2、1×3→4、1×4→6、1×5→8（优先保证条目数）；
         * - 2 格高：2×2 显示 2 节；宽 ≥3 格（3×2/4×2/5×2）显示 3 节；
         * - 3 格高：4 节（2×3）；宽 ≥3 格 5 节（3×3+）；
         * - 4 格高：5 节（2×4）；宽 ≥3 格 6 节（3×4+）；
         * - ≥5 格高：7 节（2×5）；宽 ≥3 格 8 节（3×5+）。
         */
        private fun listEntries(cw: Int, ch: Int): Int = when {
            cw == 1 -> when {
                ch <= 2 -> 2
                ch == 3 -> 4
                ch == 4 -> 6
                else -> 8
            }
            ch <= 2 -> if (cw >= 3) 3 else 2
            ch == 3 -> if (cw >= 3) 5 else 4
            ch == 4 -> if (cw >= 3) 6 else 5
            else -> if (cw >= 3) 8 else 7
        }

        /** 条目样式：1 格宽 = 窄文字（无列表）；2 格宽 = 窄式（色条+三行）；≥3 格宽 = 宽式（右侧时间）。 */
        private fun rowLayout(cw: Int): Int = when {
            cw == 1 -> R.layout.widget_narrow_text_row
            cw == 2 -> R.layout.widget_course_row
            else -> R.layout.widget_course_row_wide
        }

        private const val MERGE_WINDOW_MS = 80L

        /**
         * 渲染调度：系统 onUpdate（每 30 分钟）、排程回调、固定小组件、尺寸变化等多路请求先并入待渲染集合，
         * 合并窗口结束后串行渲染一次；同一 id 内容指纹未变则跳过 updateAppWidget、也不写日志。
         * 旧实现每次请求都并发 launch 一次渲染并记一条日志（实测 8 天 5,305 条渲染日志、冗余 2,054 次，
         * 同一 id 单秒最多被渲染 7 次）——既吵，也会让桌面重复刷新。
         */
        private val renderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val pendingIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()
        private val drainScheduled = AtomicBoolean(false)
        private val lastFingerprint = ConcurrentHashMap<Int, String>()

        fun updateAll(context: Context) {
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app)
            val ids = manager.getAppWidgetIds(ComponentName(app, CourseWidgetProvider::class.java))
            requestRender(app, ids.toList())
        }

        private fun requestRender(context: Context, ids: List<Int>) {
            if (ids.isEmpty()) return
            ids.forEach { pendingIds.add(it) }
            if (drainScheduled.compareAndSet(false, true)) {
                renderScope.launch { drain(context.applicationContext) }
            }
        }

        private suspend fun drain(context: Context) {
            try {
                delay(MERGE_WINDOW_MS)   // 合并同一事件里的多路刷新请求（如排程 + 通知 + 尺寸变化）
                val ids = pendingIds.toList()
                pendingIds.removeAll(ids.toSet())
                if (ids.isEmpty()) return
                val manager = AppWidgetManager.getInstance(context)
                // 4 个小组件实例共用同一份数据：一批只查一次库/一次状态
                val data = runCatching { loadData(context) }.getOrNull()
                if (data == null) {
                    ids.forEach { AppLog.d(TAG, "widget 渲染失败 id=$it") }
                    return
                }
                val configKey = context.resources.configuration.hashCode()
                ids.forEach { renderOne(context, manager, it, data, configKey) }
            } finally {
                drainScheduled.set(false)
                // 渲染期间又有新请求（resize/下一事件）→ 再跑一轮，避免丢更新
                if (pendingIds.isNotEmpty() && drainScheduled.compareAndSet(false, true)) {
                    renderScope.launch { drain(context) }
                }
            }
        }

        private fun renderOne(
            context: Context, manager: AppWidgetManager, id: Int, data: WidgetData, configKey: Int
        ) {
            val opts = runCatching { manager.getAppWidgetOptions(id) }.getOrNull()
            val cw = cellCount(opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 110) ?: 110)
            val ch = cellCount(opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110) ?: 110)
            val layoutId = when {
                cw == 1 && ch == 1 -> R.layout.widget_small
                ch == 1 -> R.layout.widget_row             // n×1 横条
                else -> R.layout.widget_large              // 1×n / 2×n / n×m：头部 + 课程列表
            }
            val fingerprint = fingerprint(cw, ch, layoutId, data, configKey)
            if (lastFingerprint[id] == fingerprint) return   // 内容没变：不重复渲染、不写日志

            val ok = runCatching {
                val views = RemoteViews(context.packageName, layoutId)
                when (layoutId) {
                    R.layout.widget_small -> fillSmall(views, data)
                    R.layout.widget_row -> fillRow(views, data)
                    else -> {
                        fillHeader(views, data)
                        fillRows(context, views, data, entries = listEntries(cw, ch), rowLayout = rowLayout(cw))
                    }
                }
                val open = PendingIntent.getActivity(
                    context, 1, Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                views.setOnClickPendingIntent(R.id.widget_root, open)
                manager.updateAppWidget(id, views)
            }.isSuccess
            if (ok) {
                lastFingerprint[id] = fingerprint
                // 只在"内容真的变了、真的推给桌面"时留痕：查「第二天小组件显示了什么」依然够用
                AppLog.d(TAG, "widget 渲染 id=$id ${data.today} 课程${data.timeline.size}节 hint=${data.hint}")
            } else {
                AppLog.d(TAG, "widget 渲染失败 id=$id")
            }
        }

        /** 内容指纹：只含影响桌面显示的数据（不含 nowMs 等每刻都变的量），用于跳过无变化的重复渲染。 */
        private fun fingerprint(cw: Int, ch: Int, layoutId: Int, data: WidgetData, configKey: Int): String {
            val sb = StringBuilder(256)
            sb.append(cw).append('x').append(ch).append('|').append(layoutId).append('|').append(configKey)
            sb.append('|').append(data.status.silentNow).append('|').append(data.status.nextClock)
            sb.append('|').append(data.semester?.name).append('|').append(data.today).append('|').append(data.nextDayDate)
            sb.append('|').append(data.hint)
            data.timeline.forEach { t ->
                sb.append('|').append(t.startMin).append(',').append(t.endMin).append(',').append(t.name)
                    .append(',').append(t.room).append(',').append(t.teacher)
                    .append(',').append(t.dayOffset).append(',').append(t.isPast)
                    .append(',').append(data.colorMap[t.name])
            }
            return sb.toString()
        }

        private suspend fun loadData(context: Context): WidgetData {
            val status = StatusSource.load(context)
            val sid = AppGraph.settings.getActiveScheduleId()
            val semester = AppGraph.db.semesterDao().byIdOnce(sid)
            val courses = AppGraph.db.courseDao().allCoursesOnce(sid)
            val specials = AppGraph.db.specialDateDao().allOnce(sid)
            val periods = AppGraph.settings.getActivePeriods()
            val zone = ZoneId.systemDefault()
            val now = DevClock.now()
            val nowMs = now.toEpochMilli()
            val today = now.atZone(zone).toLocalDate()

            // 演示模式：小组件里的课程名/地点/教师换成演示名（与 App 课表共用 DemoNames 编号）。
            // 时间线先用真实课程算（去重/排序依赖课程内容），再把展示字段换掉，不影响「今天/明天」判定。
            val demo = if (AppGraph.settings.demoMode.first()) com.dndtimetable.domain.DemoNames.build(courses) else null
            val shownCourses = if (demo != null) courses.map { demo.course(it) } else courses

            val todayTl = maskTimeline(buildTimeline(semester, courses, specials, periods, zone, today), demo)
            val todayDayStart = today.atStartOfDay(zone).toInstant().toEpochMilli()
            val hasUnfinishedToday = todayTl.any { stateOf(it, todayDayStart, nowMs) != STATE_PAST }

            // 第二区：明天有课用明天；否则向后找最近有课日（最多 7 天；标签按真实天差显示
            // 「明日 / 后天 / M.d」——此前的 bug 是周五取到周日却仍标「明日」）
            val nextDay = (1..7L).map { today.plusDays(it) }
                .firstOrNull { buildTimeline(semester, courses, specials, periods, zone, it).isNotEmpty() }
            val nextTl = maskTimeline(
                nextDay?.let { buildTimeline(semester, courses, specials, periods, zone, it) } ?: emptyList(),
                demo
            )
            val nextDayOffset = nextDay?.let { it.toEpochDay() - today.toEpochDay() }?.toInt() ?: 0

            // 今天无课：只列明天的课（带「明日」标）；更远的有课日改为「今日无课 + 下次上课」提示
            val show = listCourses(todayTl.isEmpty(), nextDayOffset)
            val seq = if (!show) emptyList() else {
                val todaySeq = if (hasUnfinishedToday) orderToday(todayTl, todayDayStart, nowMs) else todayTl
                // 归属显式标记：今天区 dayOffset=0（已上完 → isPast=true 显示「已上」）、
                // 第二区 dayOffset=1/2/≥3（显示「明日/后天/M.d」）；不做相等性推断
                val todayMarked = todaySeq.map {
                    it.copy(dayOffset = 0, isPast = stateOf(it, todayDayStart, nowMs) == STATE_PAST)
                }
                val nextMarked = nextTl.map { it.copy(dayOffset = nextDayOffset, isPast = false) }
                if (hasUnfinishedToday) todayMarked + nextMarked else nextMarked + todayMarked
            }
            val hint = if (show) null else nextClassHint(nextDay)
            // 与 App 课表同算法配色：全量启用课程 → 课程名 → 色值
            val colorMap = com.dndtimetable.domain.CourseColors.assign(shownCourses.filter { it.enabled })
            return WidgetData(status, semester, seq, colorMap, nowMs, today, nextDay, hint, demoMode = demo != null)
        }

        /** 今天的展示序列：未上课（按时间序）→ 当前课 → 已上课（按时间序）。例：1,2,3 —— 开课前 1,2,3；第 1 节中 2,3,1。 */
        private fun orderToday(today: List<Timeline>, dayStart: Long, nowMs: Long): List<Timeline> =
            today.filter { stateOf(it, dayStart, nowMs) == STATE_UPCOMING } +
                today.filter { stateOf(it, dayStart, nowMs) == STATE_CURRENT } +
                today.filter { stateOf(it, dayStart, nowMs) == STATE_PAST }

        private fun buildTimeline(
            semester: Semester?,
            courses: List<com.dndtimetable.data.db.Course>,
            specials: List<com.dndtimetable.data.db.SpecialDate>,
            periods: List<com.dndtimetable.data.prefs.Period>,
            zone: ZoneId, date: LocalDate
        ): List<Timeline> = ScheduleEngine.activeDayCourses(semester, courses, specials, date)
            .sortedBy { it.startPeriod }
            .map { c ->
                Timeline(
                    startMin = periods.getOrNull(c.startPeriod - 1)?.startMin ?: 0,
                    endMin = periods.getOrNull(c.endPeriod - 1)?.endMin ?: 0,
                    name = c.name,
                    room = c.location,
                    teacher = c.teacher
                )
            }

        private fun stateOf(it: Timeline, dayStart: Long, nowMs: Long): Int {
            val s = dayStart + it.startMin * 60_000L
            val e = dayStart + it.endMin * 60_000L
            return when {
                nowMs < s -> STATE_UPCOMING
                nowMs < e -> STATE_CURRENT
                else -> STATE_PAST
            }
        }

        /** 演示模式：只替换时间线里要显示的课名/地点/教师，时间与「今天/明日」归属保持不变。 */
        private fun maskTimeline(list: List<Timeline>, demo: com.dndtimetable.domain.DemoNames?): List<Timeline> =
            if (demo == null) list else list.map {
                it.copy(
                    name = demo.courseName(it.name),
                    room = demo.location(it.room),
                    teacher = demo.teacher(it.teacher)
                )
            }

        private fun titleText(data: WidgetData): String =
            if (data.status.silentNow) "静音中" else data.semester?.name ?: "免打扰课表"

        private fun dateText(data: WidgetData): String {
            val cn = arrayOf("一", "二", "三", "四", "五", "六", "日")[data.today.dayOfWeek.value - 1]
            val week = data.semester?.let { ScheduleEngine.weekNumber(it, data.today) } ?: 0
            val md = "${data.today.monthValue}.${data.today.dayOfMonth}"
            return if (week > 0) "$md 第${week}周 周$cn" else "$md 周$cn"
        }

        /** 课程色条颜色：与 App 课表同算法（CourseColors.assign），同名同色。 */
        private fun courseColor(data: WidgetData, name: String): Int =
            data.colorMap[name] ?: com.dndtimetable.domain.CourseColors.palette[Math.floorMod(name.hashCode(), com.dndtimetable.domain.CourseColors.palette.size)]

        /** 地址只显示字母数字部分（如 "s50609 xx实验室" → "s50609"）；无则返回 null。 */
        private fun shortRoom(room: String?): String? {
            if (room == null) return null
            return room.split(" ", "　", "、")
                .firstOrNull { it.isNotEmpty() && it.all { ch -> ch.isLetterOrDigit() && ch.code < 128 } }
        }

        private fun fillSmall(views: RemoteViews, data: WidgetData) {
            views.setTextViewText(R.id.widget_status, if (data.status.silentNow) "🔕" else "🔔")
            // 空态：今天没课也没明天的课 → 「下次上课 M.d 周X」（10sp 保证 1×1 内单行放下）；否则「近期无课」
            val empty = data.timeline.isEmpty()
            val emptyText = data.hint ?: "近期无课"
            views.setTextViewText(R.id.widget_next_time, if (empty) emptyText else data.status.nextClock ?: "—")
            views.setTextViewTextSize(R.id.widget_next_time, TypedValue.COMPLEX_UNIT_SP, if (empty) 10f else 11f)
        }

        /** n×1 横条：头部（课表名/日期）+ 左课程名·教室 + 右时间两行；空态整块居中显示「近期无课」。 */
        private fun fillRow(views: RemoteViews, data: WidgetData) {
            views.setTextViewText(R.id.widget_row_title, titleText(data))
            views.setTextViewText(R.id.widget_row_date, dateText(data))
            val e = data.timeline.firstOrNull()
            // reapply 可能复用已渲染的视图树，两个分支都要显式回置 gravity
            views.setInt(R.id.widget_row_course, "setGravity", if (e == null) Gravity.CENTER else Gravity.TOP)
            if (e != null) {
                // 条目带日期标志（明日/后天/M.d/已上）：挤在课名前，放假/跨天时不会被当成今天的课
                val tag = courseTagLabel(e.dayOffset, e.isPast, data.nextDayDate)?.let { "$it " } ?: ""
                views.setTextViewText(R.id.widget_row_course, tag + e.name)
                views.setTextViewText(R.id.widget_row_room, e.room ?: "")
                views.setTextViewText(R.id.widget_row_time_start, PeriodTable.minuteToText(e.startMin))
                views.setTextViewText(R.id.widget_row_time_end, PeriodTable.minuteToText(e.endMin))
            } else {
                views.setTextViewText(R.id.widget_row_course, if (data.hint != null) "今日无课" else "近期无课")
                views.setTextViewText(R.id.widget_row_room, data.hint ?: "")
                views.setTextViewText(R.id.widget_row_time_start, "")
                views.setTextViewText(R.id.widget_row_time_end, "")
            }
        }

        /** 列表布局头部：课表名 + 日期（课程列表承担全部展示，不再用大字「下一节」区）。 */
        private fun fillHeader(views: RemoteViews, data: WidgetData) {
            views.setTextViewText(R.id.widget_title, titleText(data))
            views.setTextViewText(R.id.widget_date, dateText(data))
            views.setViewVisibility(R.id.widget_next_course, View.GONE)
            views.setViewVisibility(R.id.widget_next_room, View.GONE)
            views.setViewVisibility(R.id.widget_next_time, View.GONE)
        }

        /**
         * 课程列表：按尺寸取条目数（今天未上完：上今天下明天；全上完：上明天下今天），
         * 条目样式按宽度：1 格=窄文字（课程名/短地址/时间）、2 格=窄式色条、≥3 格=宽式右侧时间。
         */
        private fun fillRows(
            context: Context, views: RemoteViews, data: WidgetData,
            entries: Int, rowLayout: Int
        ) {
            views.removeAllViews(R.id.widget_courses)
            val items = data.timeline.take(entries.coerceAtLeast(1))
            if (items.isEmpty()) {
                // 空态：列表区居中「今日无课 + 下次上课」两行（或「近期无课」）；文本显式回置（reapply 复用视图树）
                views.setViewVisibility(R.id.widget_courses, View.VISIBLE)
                val empty = RemoteViews(views.getPackage(), R.layout.widget_empty)
                empty.setTextViewText(R.id.widget_empty, data.hint?.let { "今日无课\n$it" } ?: "近期无课")
                views.addView(R.id.widget_courses, empty)
                return
            }
            views.setViewVisibility(R.id.widget_courses, View.VISIBLE)
            val textStyle = rowLayout == R.layout.widget_narrow_text_row
            items.forEach { it ->
                val row = RemoteViews(views.getPackage(), rowLayout)
                // 日期标志（明日/后天/M.d/已上）：窄版没有时间行可挤，放课名前
                val tag = courseTagLabel(it.dayOffset, it.isPast, data.nextDayDate)?.let { "$it " } ?: ""
                if (textStyle) {
                    // 1×n 文字版：课程名（可两行）+ 地址（仅字母数字），无时间行（挤空间给更多条目）
                    // 演示模式：演示地点名不是「S50607」这类可缩写地址，直接显示整段，保证地点也有演示名
                    row.setTextViewText(R.id.widget_narrow_name, tag + it.name)
                    row.setTextViewText(R.id.widget_narrow_addr, shortRoom(it.room) ?: if (data.demoMode) it.room.orEmpty() else "")
                } else {
                    row.setInt(R.id.widget_bar, "setBackgroundColor", courseColor(data, it.name))
                    row.setTextViewText(R.id.widget_course_name, it.name)
                    val meta = listOfNotNull(it.room, it.teacher).joinToString(" ")
                    row.setTextViewText(R.id.widget_course_meta, meta)
                    if (rowLayout == R.layout.widget_course_row_wide) {
                        // 标签：第二区按真实天差（明日/后天/M.d，强调蓝）；今日已上完 → 「已上」（红）；其余无
                        val tag = courseTagLabel(it.dayOffset, it.isPast, data.nextDayDate)
                        row.setViewVisibility(R.id.widget_tomorrow_tag, if (tag != null) View.VISIBLE else View.GONE)
                        if (tag != null) {
                            row.setTextViewText(R.id.widget_tomorrow_tag, tag)
                            row.setTextColor(
                                R.id.widget_tomorrow_tag,
                                if (it.isPast) context.getColor(R.color.widget_done) else context.getColor(R.color.widget_accent)
                            )
                        }
                        row.setTextViewText(R.id.widget_course_time_start, PeriodTable.minuteToText(it.startMin))
                        row.setTextViewText(R.id.widget_course_time_end, PeriodTable.minuteToText(it.endMin))
                    } else {
                        val prefix = courseTagLabel(it.dayOffset, it.isPast, data.nextDayDate)?.let { "$it " } ?: ""
                        row.setTextViewText(
                            R.id.widget_course_time,
                            "$prefix${PeriodTable.minuteToText(it.startMin)} - ${PeriodTable.minuteToText(it.endMin)}"
                        )
                    }
                }
                views.addView(R.id.widget_courses, row)
            }
        }
    }
}
