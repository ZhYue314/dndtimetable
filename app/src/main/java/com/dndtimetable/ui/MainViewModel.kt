package com.dndtimetable.ui

import com.dndtimetable.system.AppLog

import android.app.Application
import android.app.NotificationManager
import android.media.AudioManager
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dndtimetable.data.db.Course
import com.dndtimetable.data.db.CourseDndRule
import com.dndtimetable.data.db.DndPolicy
import com.dndtimetable.data.db.Semester
import com.dndtimetable.data.db.SpecialDate
import com.dndtimetable.data.prefs.Period
import com.dndtimetable.data.prefs.PeriodRule
import com.dndtimetable.data.prefs.PeriodTable
import com.dndtimetable.data.prefs.SettingsStore
import com.dndtimetable.data.prefs.DndConfig
import com.dndtimetable.data.prefs.DndConfigCode
import com.dndtimetable.data.prefs.HomeSnapshot
import com.dndtimetable.di.AppGraph
import com.dndtimetable.domain.DemoNames
import com.dndtimetable.domain.HolidayRemote
import com.dndtimetable.domain.LegalHolidays
import com.dndtimetable.domain.ScheduleEngine
import com.dndtimetable.domain.computeStatus
import com.dndtimetable.notify.StatusNotification
import com.dndtimetable.scheduling.AlarmScheduler
import com.dndtimetable.scheduling.ScheduleHelper
import com.dndtimetable.system.DndController
import com.dndtimetable.system.DndStateStore
import com.dndtimetable.system.HolidayFetcher
import com.dndtimetable.system.MediaKeepalive
import com.dndtimetable.system.SilentExecutor
import com.dndtimetable.widget.CourseWidgetProvider
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val dnd = DndController(app)
    private val dndStateStore = DndStateStore(app)   // 复用实例：phoneQuiet() 每 2s 都要读一次

    /** 首帧快照（上次渲染数据）：冷启动直接填充，避免闪「还没有课程」卡片/空网格。 */
    private val boot: HomeSnapshot.Data? = HomeSnapshot.load(app)

    /** 冷启动首帧的演示模式开关与名称映射（来自启动快照）：首帧就按演示名显示，不闪真实课名。 */
    private val bootDemo: Boolean = boot?.demoMode == true
    private val bootDemoNames: DemoNames? = boot?.takeIf { it.demoMode }?.let { DemoNames.build(it.courses) }

    /** 刷新信号：refresh() 递增后并入 homeStatus，让从系统设置返回时权限状态立即重算（权限授权无广播可监听）。 */
    private val refreshTick = MutableStateFlow(0)

    init {
        // 查更新：1s 起查（首帧约几百毫秒已落定，不抢启动关键期）；结果只进 updateState，静默
        viewModelScope.launch {
            delay(1_000)
            runCatching { checkUpdate() }
        }
        viewModelScope.launch {
            val sid = ScheduleHelper.ensureDefaultSchedule()   // 首次启动/迁移后保证有活动课表
            // 老用户升级：开学日期归一到周一（空课表）、补种内置节假日/调休日、网络课默认不静音（都幂等）
            runCatching { ScheduleHelper.normalizeScheduleAnchors() }
            runCatching { ScheduleHelper.seedBuiltinHolidays(AppGraph.db.semesterDao().byIdOnce(sid)) }
            runCatching { backfillOnlineCourseDnd(sid) }
            runCatching { refreshHolidayTable() }   // 自托管节假日表：静默拉取，失败回退内置表
        }
    }

    internal val _updateState = MutableStateFlow(UpdateState())
    val updateState: StateFlow<UpdateState> = _updateState

    private val _perm = MutableStateFlow(PermUi())
    val perm: StateFlow<PermUi> = _perm

    /** 更新弹窗点「关闭」记录的版本集合：集合内的版本不再提示，更新的版本出现后重新提示。 */
    val updateDismissed: StateFlow<Set<String>> = AppGraph.settings.updateDismissed
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    /** 获取测试版（开发者模式开关，独立于 devEnabled）：开启后更新检查同时查测试仓库。 */
    val betaOptIn: StateFlow<Boolean> = AppGraph.settings.betaOptIn
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** 作业页渲染层（M94 实验 → M95 默认硬件）：本机实测硬件层可用、滚动更顺；白屏时在开发者选项关掉。 */
    val hwAccelWeb: StateFlow<Boolean> = AppGraph.settings.hwAccelWeb
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    /**
     * 拉取自托管节假日 JSON（[HolidayRemote.sourceUrls]：主源 + jsDelivr 镜像按序试）：成功则缓存到 filesDir、
     * 注入 [LegalHolidays]、重新播种特殊日期（未被用户改过的内置行会同步到新日期）并重排闹钟。
     * 任何一步失败都不影响现有数据（缓存/内置表兜底）。返回是否同步成功。
     */
    private suspend fun refreshHolidayTable(): Boolean {
        val urls = HolidayRemote.sourceUrls()
        if (urls.isEmpty()) return false
        val json = withContext(Dispatchers.IO) { HolidayFetcher.fetchFirst(urls) } ?: return false
        val table = HolidayRemote.parse(json)
        if (table.isEmpty()) return false
        withContext(Dispatchers.IO) {
            runCatching { File(getApplication<Application>().filesDir, HolidayRemote.CACHE_FILE).writeText(json) }
        }
        LegalHolidays.installRemote(table)
        ScheduleHelper.seedBuiltinHolidays(AppGraph.db.semesterDao().byIdOnce(ScheduleHelper.ensureDefaultSchedule()))
        ScheduleHelper.scheduleNext(getApplication())
        return true
    }

    /** 特殊日期页「立即同步节假日」：多源拉取 → 缓存 → 注入 → 重新播种 → 重排，回调结果文案。 */
    fun syncHolidays(onResult: (String) -> Unit) = viewModelScope.launch {
        val ok = runCatching { refreshHolidayTable() }.getOrDefault(false)
        AppLog.a("手动同步节假日 成功=$ok")
        onResult(
            if (ok) "已同步：放假与调休已更新"
            else "同步失败，仍用内置/缓存表"
        )
    }

    val activeScheduleId: StateFlow<Long> = AppGraph.settings.activeScheduleId
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), boot?.scheduleId?.takeIf { it > 0 } ?: 1L)
    val schedules: StateFlow<List<Semester>> = AppGraph.db.semesterDao().all()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val courses: StateFlow<List<Course>> = activeScheduleId
        .flatMapLatest { AppGraph.db.courseDao().allCourses(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), boot?.courses ?: emptyList())
    /** 演示模式（开发者选项）：只换显示层名称，真实数据/写库/排程不变；首帧用启动快照，避免闪真实课名。 */
    val demoMode: StateFlow<Boolean> = AppGraph.settings.demoMode
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), bootDemo)
    /** 当前活动课表的演示名称映射（演示模式关闭 = null）；首帧同样来自启动快照。 */
    val demoNames: StateFlow<DemoNames?> = combine(AppGraph.settings.demoMode, courses) { on, list ->
        if (on) DemoNames.build(list) else null
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), bootDemoNames)
    val semester: StateFlow<Semester?> = activeScheduleId
        .flatMapLatest { AppGraph.db.semesterDao().byId(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), boot?.semester)
    val specials: StateFlow<List<SpecialDate>> = activeScheduleId
        .flatMapLatest { AppGraph.db.specialDateDao().all(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), boot?.specials ?: emptyList())
    /** 单节课免打扰规则（本学期/本周/本节课三级）；随活动课表切换。初值用快照：课表页「不静音」角标首帧即出。
     *  Eagerly：VM 创建即查 Room（十几 ms），把可能过期的快照值刷成最新——人从首页点到课表页之前就绪。 */
    val dndRules: StateFlow<List<CourseDndRule>> = activeScheduleId
        .flatMapLatest { AppGraph.db.courseDndRuleDao().all(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, boot?.dndRules ?: emptyList())
    val bufferPre: StateFlow<Int> = AppGraph.settings.bufferPre
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val bufferPost: StateFlow<Int> = AppGraph.settings.bufferPost
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val afterVolEnabled: StateFlow<Boolean> = AppGraph.settings.afterClassVolEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val afterVolPercent: StateFlow<Int> = AppGraph.settings.afterClassVolPercent
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 50)
    val dndConfig: StateFlow<DndConfig> = AppGraph.settings.dndConfig
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DndConfig())
    /** 周末是否也自动免打扰（默认关；补课/调休日照常）。初值用快照，避免首帧与设置不一致。 */
    val weekendDnd: StateFlow<Boolean> = AppGraph.settings.weekendDnd
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), boot?.weekendDnd ?: false)
    val statusNotif: StateFlow<Boolean> = AppGraph.settings.statusNotif
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val notifyReminder: StateFlow<Boolean> = AppGraph.settings.notifyReminder
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val notifySmallBreak: StateFlow<Boolean> = AppGraph.settings.notifySmallBreak
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val notifyBigBreak: StateFlow<Boolean> = AppGraph.settings.notifyBigBreak
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val notifyInClass: StateFlow<Boolean> = AppGraph.settings.notifyInClass
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val noticeLeadMin: StateFlow<Int> = AppGraph.settings.noticeLeadMin
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 20)
    val schedulingEnabled: StateFlow<Boolean> = AppGraph.settings.schedulingEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    /** 新手引导是否已看过（默认 true，避免老用户升级后闪一下引导页）。 */
    val guideSeen: StateFlow<Boolean> = AppGraph.settings.guideSeen
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    /** 兼容模式（开发者选项）：强制降音量屏蔽，面向"静音标记谎报成功"的 ROM。 */
    val forceZeroVolume: StateFlow<Boolean> = AppGraph.settings.forceZeroVolume
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val devEnabled: StateFlow<Boolean> = AppGraph.settings.devEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val devOffsetMin: StateFlow<Int> = AppGraph.settings.devOffsetMin
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val tplSmallBreak: StateFlow<String> = AppGraph.settings.tplSmallBreak
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SettingsStore.DEFAULT_TPL_SMALL)
    val tplBigBreak: StateFlow<String> = AppGraph.settings.tplBigBreak
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SettingsStore.DEFAULT_TPL_BIG)
    val tplReminder: StateFlow<String> = AppGraph.settings.tplReminder
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SettingsStore.DEFAULT_TPL_REMINDER)
    val tplInClass: StateFlow<String> = AppGraph.settings.tplInClass
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SettingsStore.DEFAULT_TPL_IN_CLASS)
    val titlePre: StateFlow<String> = AppGraph.settings.titlePre
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SettingsStore.DEFAULT_TITLE_PRE)
    val titleBreak: StateFlow<String> = AppGraph.settings.titleBreak
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SettingsStore.DEFAULT_TITLE_BREAK)
    val titleInClass: StateFlow<String> = AppGraph.settings.titleInClass
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SettingsStore.DEFAULT_TITLE_IN_CLASS)
    /** 当前课表的节次表（每张课表独立；没覆盖过的课表回退全局默认）。首帧用快照，避免网格闪一次默认作息。 */
    val periods: StateFlow<List<Period>> = activeScheduleId
        .flatMapLatest { AppGraph.settings.periodsFor(it) }
        .stateIn(
            viewModelScope, SharingStarted.WhileSubscribed(5000),
            boot?.periods?.takeIf { it.isNotEmpty() } ?: PeriodTable.DEFAULT
        )
    val periodRule: StateFlow<PeriodRule> = AppGraph.settings.periodRule
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PeriodRule(45, 10, 20))
    /**
     * 手机当前是否安静：免打扰开启（含部分系统手动免打扰读回 UNKNOWN 的情形）、非响铃（静音/震动）或本 app 正在会话中。
     * 合并成「1 次授权检查 + 1 次过滤器 + 1 次铃声模式」：原实现 isSilentNow 内部检查一次、外层再检查一次，
     * 2s 轮询时每次多 2~3 次 binder 调用（前两项等价于「已授权且过滤器不是全部允许」）。
     */
    private fun phoneQuiet(): Boolean {
        val granted = dnd.isAccessGranted()
        val filter = dnd.currentFilter()
        return (granted && filter != NotificationManager.INTERRUPTION_FILTER_ALL) ||
            dnd.currentRingerMode() != AudioManager.RINGER_MODE_NORMAL ||
            dndStateStore.loadFilter() != null
    }

    private val _dndOn = MutableStateFlow(phoneQuiet())
    /**
     * 前台轮询系统静音/免打扰状态（用户在快速设置/音量键改完后首页立刻反映）。
     * merge + WhileSubscribed 门控：UI 不在收集（App 退后台）时停止 2s 轮询，
     * 不产生无谓唤醒（与「不常驻，仅闹钟唤醒」的耗电目标一致）；按钮/刷新仍直接更新 _dndOn 即时生效。
     */
    val dndOn: StateFlow<Boolean> = merge(
        flow {
            var last: Boolean? = null
            while (true) {
                val q = phoneQuiet()
                // 只记变化（用户在快捷开关/音量键改的静音状态）：还原「用户当时做了什么」
                if (last != null && last != q) {
                    AppLog.a("系统静音状态 ${if (last) "静音" else "正常"} → ${if (q) "静音" else "正常"}")
                }
                last = q
                emit(q)
                delay(2000)
            }
            // 轮询是 4 次系统 IPC，放 IO 线程：不占主线程帧（StateFlow 发射线程安全）
        }.flowOn(Dispatchers.IO),
        _dndOn
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), _dndOn.value)

    // 首页数据合并 Room 原始 Flow：首次发射即真实数据，避免 stateIn 初始值（空列表/无学期）造成的"未加载"闪现
    val homeStatus: StateFlow<HomeStatus> = combine(
        activeScheduleId.flatMapLatest { AppGraph.db.courseDao().allCourses(it) },
        activeScheduleId.flatMapLatest { AppGraph.db.semesterDao().byId(it) },
        activeScheduleId.flatMapLatest { AppGraph.db.specialDateDao().all(it) },
        activeScheduleId.flatMapLatest { AppGraph.db.courseDndRuleDao().all(it) }
    ) { c, s, sp, rules -> Snapshot(c, s, sp, rules) }
        .combine(AppGraph.settings.bufferPre) { snap, pre -> snap.copy(pre = pre) }
        .combine(AppGraph.settings.bufferPost) { snap, post -> snap.copy(post = post) }
        .combine(periods) { snap, periods -> snap to periods }
        .combine(AppGraph.settings.periodRule) { (snap, periods), rule -> Triple(snap, periods, rule) }
        .combine(AppGraph.settings.devOffsetMin) { triple, offsetMin -> triple to offsetMin }
        .combine(AppGraph.settings.weekendDnd) { state, weekendDnd -> state to weekendDnd }
        .combine(refreshTick) { combined, tick ->
            // 兜底必须放在「每次 tick 的计算内部」：若放到流末尾用 .catch，Flow 会被终结，
            // 一次异常后首页状态将永久停止更新（与防崩溃意图相反）。
            try {
                val (state, weekendDnd) = combined
                val (triple, offsetMin) = state
                val (snap, periods, rule) = triple
                // 直接用发射出的偏移构造"现在"，避免与全局时钟同步的时序竞争
                val now = Instant.now().plusSeconds(offsetMin * 60L)
                val zone = ZoneId.systemDefault()
                val today = now.atZone(zone).toLocalDate()
                val todayCourses = ScheduleEngine.activeDayCourses(snap.s, snap.c, snap.sp, today)
                val tomorrowCourses = ScheduleEngine.activeDayCourses(snap.s, snap.c, snap.sp, today.plusDays(1))
                val lead = AppGraph.settings.noticeLeadMin.first()
                val st = computeStatus(snap.s, snap.c, snap.sp, periods, zone, now, snap.pre, snap.post, lead, rule, snap.rules, weekendDnd)
                // 快照编码+写盘是 I/O，放 IO 线程：它是每次 refresh/数据变化都要跑的热路径，别卡主线程
                withContext(Dispatchers.IO) {
                    runCatching {   // 供下次冷启动首帧使用（首页 + 课表页）
                        // 演示开关按落盘值再读一次（不取 StateFlow 当前值）：避免切换瞬间把旧值写进快照，
                        // 导致下次冷启动首帧用错演示/真实名称
                        val demoNow = AppGraph.settings.demoMode.first()
                        HomeSnapshot.save(
                            getApplication(),
                            HomeSnapshot.Data(
                                today = todayCourses,
                                tomorrow = tomorrowCourses,
                                nextText = st.nextText,
                                currentCourse = st.currentCourse,
                                hasSemester = snap.s != null,
                                scheduleId = snap.s?.id ?: activeScheduleId.value,
                                courses = snap.c,
                                semester = snap.s,
                                periods = periods,
                                specials = snap.sp,
                                dndRules = snap.rules,
                                weekendDnd = weekendDnd,
                                demoMode = demoNow
                            )
                        )
                    }
                }
                HomeStatus(
                    dndGranted = dnd.isAccessGranted(),
                    silentNow = st.silentNow,
                    nextText = st.nextText,
                    todayCourses = todayCourses.sortedBy { it.startPeriod },
                    tomorrowCourses = tomorrowCourses.sortedBy { it.startPeriod },
                    currentCourse = st.currentCourse,
                    hasSemester = snap.s != null,
                    loaded = true,
                    refreshSeq = tick
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 数据异常（如恢复坏备份后的越界日期）→ 本帧回退到快照/空态，流保持存活，下次刷新可恢复
                AppLog.e("dndtimetable", "首页状态计算失败", e)
                initialHome()
            }
        }
        // 整条重算链（引擎×3 + 状态计算 + 权限 IPC）放 Default 线程：主线程只收结果做组合
        .flowOn(Dispatchers.Default)
        .stateIn(
            viewModelScope, SharingStarted.WhileSubscribed(5000),
            initialHome()  // 快照优先：杀掉后台再进时首帧即完整页面（DB 加载完无缝刷新）
        )

    /** 首帧数据：上次快照优先，无快照则置空等 DB（首次安装）。 */
    private fun initialHome(): HomeStatus {
        val snap = boot
        return if (snap != null) {
            HomeStatus(dnd.isAccessGranted(), false, snap.nextText, snap.today, snap.tomorrow, snap.currentCourse, snap.hasSemester, true)
        } else {
            HomeStatus(dnd.isAccessGranted(), false, null, emptyList(), emptyList(), null, true, false)
        }
    }

    fun refresh() {
        refreshTick.value++
        viewModelScope.launch(Dispatchers.IO) {
            // 任何一步失败都不能让协程崩掉（否则开机/授权返回/回前台瞬间闪退）
            runCatching { ScheduleHelper.scheduleNext(getApplication()) }
                .onFailure { AppLog.e("dndtimetable", "刷新调度失败", it) }
            runCatching {
                _dndOn.value = phoneQuiet()
                logPermissionChanges()
            }.onFailure { AppLog.e("dndtimetable", "刷新状态失败", it) }
        }
    }

    /**
     * 权限状态快照：与上次不同才记一条操作日志（首次进 App 记初始状态；用户从系统设置
     * 返回后授权结果变化也会留痕）——导出日志即可看到「用户是否授权了」。
     */
    private var permSnap: String? = null
    private fun logPermissionChanges() {
        val ctx = getApplication<Application>()
        val dndOk = dnd.isAccessGranted()
        val exactOk = AlarmScheduler.canScheduleExact(ctx)
        val notif = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        _perm.value = PermUi(dnd = dndOk, exact = exactOk, notif = notif)
        val s = "通知使用权=$dndOk 精确闹钟=$exactOk 通知权限=$notif"
        if (s != permSnap) {
            permSnap = s
            AppLog.a("授权结果 $s")
        }
    }

    fun addCourse(c: Course) = viewModelScope.launch {
        AppLog.a("添加课程 ${c.name}")
        AppGraph.db.courseDao().insert(withOnlineDefault(c).copy(scheduleId = activeScheduleId.value)); refresh()
    }
    fun updateCourse(c: Course) = viewModelScope.launch {
        AppLog.a("修改课程 ${c.name}")
        AppGraph.db.courseDao().update(c.copy(scheduleId = activeScheduleId.value)); refresh()
    }
    fun deleteCourse(c: Course) = viewModelScope.launch {
        AppLog.a("删除课程 ${c.name}")
        AppGraph.db.courseDao().delete(c)
        AppGraph.db.courseDndRuleDao().deleteOfCourse(c.id)   // 连带清掉它的单节课免打扰规则
        refresh()
    }

    /**
     * 老数据一次性回填：把「网络课/MOOC」课程的整体策略补成 OFF（默认不自动免打扰）。
     * 已明确设置过（OFF/CUSTOM）的课程不动；用 DataStore 标记保证只跑一次，用户改回来不会被再次改掉。
     */
    private suspend fun backfillOnlineCourseDnd(sid: Long) {
        if (AppGraph.settings.onlineDndBackfilled()) return
        val dao = AppGraph.db.courseDao()
        dao.allCoursesOnce(sid).filter { it.dndPolicy == DndPolicy.INHERIT && ScheduleEngine.isOnlineCourse(it) }
            .forEach { dao.update(it.copy(dndPolicy = DndPolicy.OFF)) }
        AppGraph.settings.setOnlineDndBackfilled(true)
    }

    fun saveSemester(startEpochDay: Long, totalWeeks: Int) = viewModelScope.launch {
        AppLog.a("保存学期 ${LocalDate.ofEpochDay(startEpochDay)} 共$totalWeeks 周")
        val dao = AppGraph.db.semesterDao()
        val id = ScheduleHelper.ensureDefaultSchedule()
        // 学期锚点归一到周一：第 N 周必须是整周（周一..周日），否则周次与网格列错位
        val anchor = ScheduleEngine.anchorStart(LocalDate.ofEpochDay(startEpochDay)).toEpochDay()
        val cur = dao.byIdOnce(id)
        if (cur != null) dao.update(cur.copy(startEpochDay = anchor, totalWeeks = totalWeeks))
        else dao.insert(Semester(id = id, startEpochDay = anchor, totalWeeks = totalWeeks))
        runCatching { ScheduleHelper.seedBuiltinHolidays(dao.byIdOnce(id)) }   // 学期变更后补种假期
        refresh()
    }

    /** 切换活动课表。 */
    fun switchSchedule(id: Long) = viewModelScope.launch {
        AppGraph.settings.setActiveScheduleId(id)
        refresh()
    }

    fun renameSchedule(id: Long, name: String) = viewModelScope.launch {
        AppLog.a("重命名课表 id=$id → $name")
        val cur = AppGraph.db.semesterDao().byIdOnce(id) ?: return@launch
        AppGraph.db.semesterDao().update(cur.copy(name = name))
    }

    /** 删除非活动课表（含其课程、特殊日期与单节课免打扰规则）。 */
    fun deleteSchedule(id: Long) = viewModelScope.launch {
        if (id == activeScheduleId.value) return@launch
        AppLog.a("删除课表 id=$id")
        AppGraph.db.semesterDao().delete(id)
        AppGraph.db.courseDao().deleteAllOf(id)
        AppGraph.db.specialDateDao().deleteAllOf(id)
        AppGraph.db.courseDndRuleDao().deleteAllOf(id)
        AppGraph.settings.clearPeriodsFor(id)
        refresh()
    }
    fun addSpecial(s: SpecialDate) = viewModelScope.launch {
        AppLog.a("添加特殊日期 ${s.type} ${LocalDate.ofEpochDay(s.epochDay)}")
        AppGraph.db.specialDateDao().insert(s.copy(scheduleId = activeScheduleId.value)); refresh()
    }
    fun deleteSpecial(s: SpecialDate) = viewModelScope.launch {
        AppLog.a("删除特殊日期 ${s.type} ${LocalDate.ofEpochDay(s.epochDay)}")
        AppGraph.db.specialDateDao().delete(s); refresh()
    }

    // ---- 单门课的自动免打扰（本学期 / 本周 / 本节课三级） ----

    /** 课程整体策略（继承全局 / 关闭 / 单独方式）。 */
    fun setCourseDndPolicy(c: Course, policy: DndPolicy, custom: DndConfig? = null) = viewModelScope.launch {
        AppLog.a("课程 ${c.name} 免打扰策略=$policy")
        val updated = c.copy(
            dndPolicy = policy,
            dndCode = if (policy == DndPolicy.CUSTOM) DndConfigCode.encode(custom ?: DndConfig()) else null
        )
        AppGraph.db.courseDao().update(updated)
        refresh()
    }

    /** 打开/关闭某段日期（+可选节次）内该课的自动免打扰，用于「本节课/本周课/本学期课」三个层级。 */
    fun setCourseDndRange(
        c: Course, dateStart: Long, dateEnd: Long,
        periodStart: Int? = null, periodEnd: Int? = null, on: Boolean
    ) = viewModelScope.launch {
        AppLog.a("课程 ${c.name} 单节课免打扰规则 on=$on")
        val dao = AppGraph.db.courseDndRuleDao()
        // 同范围已有规则 → 直接改开关，避免重复行；否则插入一条新规则
        val exist = dao.allOnce(activeScheduleId.value).firstOrNull {
            it.courseId == c.id && it.dateStart == dateStart && it.dateEnd == dateEnd &&
                it.periodStart == periodStart && it.periodEnd == periodEnd
        }
        if (exist != null) dao.setEnabled(exist.id, on)
        else dao.insert(
            CourseDndRule(
                scheduleId = activeScheduleId.value, courseId = c.id,
                dateStart = dateStart, dateEnd = dateEnd,
                periodStart = periodStart, periodEnd = periodEnd, enabled = on
            )
        )
        refresh()
    }

    /** 内置法定节假日开关：关 = 该假期不拦截免打扰。 */
    fun setSpecialEnabled(s: SpecialDate, on: Boolean) =
        viewModelScope.launch {
            AppLog.a("特殊日期开关 ${s.name ?: s.type}=$on")
            AppGraph.db.specialDateDao().update(s.copy(enabled = on)); refresh()
        }

    /** 修改特殊日期（含内置节假日的日期调整）。 */
    fun updateSpecial(s: SpecialDate) =
        viewModelScope.launch {
            AppLog.a("修改特殊日期 ${s.type} ${LocalDate.ofEpochDay(s.epochDay)}")
            AppGraph.db.specialDateDao().update(s); refresh()
        }

    fun setBufferPre(v: Int) = viewModelScope.launch { AppGraph.settings.setBufferPre(v); refresh() }
    fun setBufferPost(v: Int) = viewModelScope.launch { AppGraph.settings.setBufferPost(v); refresh() }
    fun setAfterClassVol(enabled: Boolean, percent: Int) = viewModelScope.launch {
        AppGraph.settings.setAfterClassVol(enabled, percent); refresh()
    }
    fun setDnd(cfg: DndConfig) = viewModelScope.launch { AppGraph.settings.setDndConfig(cfg); refresh() }
    fun setWeekendDnd(b: Boolean) = viewModelScope.launch { AppGraph.settings.setWeekendDnd(b); refresh() }
    fun setStatusNotif(b: Boolean) = viewModelScope.launch { AppGraph.settings.setStatusNotif(b); refresh() }
    fun setNotifyReminder(b: Boolean) = viewModelScope.launch { AppGraph.settings.setNotifyReminder(b); refresh() }
    fun setNotifySmallBreak(b: Boolean) = viewModelScope.launch { AppGraph.settings.setNotifySmallBreak(b); refresh() }
    fun setNotifyBigBreak(b: Boolean) = viewModelScope.launch { AppGraph.settings.setNotifyBigBreak(b); refresh() }
    fun setNotifyInClass(b: Boolean) = viewModelScope.launch { AppGraph.settings.setNotifyInClass(b); refresh() }
    fun setNoticeLeadMin(v: Int) = viewModelScope.launch { AppGraph.settings.setNoticeLeadMin(v); refresh() }

    /**
     * 总开关：关闭时恢复系统状态并撤掉全部调度。
     * 走 IO：`SilentExecutor.end()` 内部为铃声/媒体读回校验带 250ms×N 等待，不能压在主线程上（会卡首帧/点击）。
     */
    fun setSchedulingEnabled(b: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        AppGraph.settings.setSchedulingEnabled(b)
        if (!b) SilentExecutor.end(getApplication())
        refresh()
    }
    fun setTplSmallBreak(v: String) = viewModelScope.launch { AppGraph.settings.setTplSmallBreak(v); refresh() }
    fun setTplBigBreak(v: String) = viewModelScope.launch { AppGraph.settings.setTplBigBreak(v); refresh() }
    fun setTplReminder(v: String) = viewModelScope.launch { AppGraph.settings.setTplReminder(v); refresh() }
    fun setTplInClass(v: String) = viewModelScope.launch { AppGraph.settings.setTplInClass(v); refresh() }
    fun setTitlePre(v: String) = viewModelScope.launch { AppGraph.settings.setTitlePre(v); refresh() }
    fun setTitleBreak(v: String) = viewModelScope.launch { AppGraph.settings.setTitleBreak(v); refresh() }
    fun setTitleInClass(v: String) = viewModelScope.launch { AppGraph.settings.setTitleInClass(v); refresh() }
    /** 标记新手引导已看（「开始使用」或返回时调用）。 */
    fun setGuideSeen(b: Boolean) = viewModelScope.launch {
        AppGraph.settings.setGuideSeen(b)
    }
    /** 兼容模式开关（开发者选项）：强制降音量屏蔽。 */
    fun setForceZeroVolume(b: Boolean) = viewModelScope.launch {
        AppGraph.settings.setForceZeroVolume(b)
        refresh()
    }

    /**
     * 开发者：媒体屏蔽自检——探测本机静音能力的真实行为（很多 ROM 会"谎报成功"）。
     * 依次尝试 setStreamMute(true) / adjustStreamVolume(ADJUST_MUTE)，各读取回值，
     * 最后**恢复探测前的音量与静音状态**（不影响用户当前状态），把结论交给 Toast/日志。
     */
    fun devMediaSelfCheck(onResult: (String) -> Unit) = viewModelScope.launch {
        val app = getApplication<Application>()
        val audio = app.getSystemService(AudioManager::class.java)
        val beforeVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val beforeMute = audio.isStreamMute(AudioManager.STREAM_MUSIC)
        val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val devs = runCatching {
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }.joinToString(",")
        }.getOrDefault("?")
        val muteReadback1 = runCatching {
            audio.setStreamMute(AudioManager.STREAM_MUSIC, true)
            audio.isStreamMute(AudioManager.STREAM_MUSIC)
        }.getOrDefault(false)
        runCatching { audio.setStreamMute(AudioManager.STREAM_MUSIC, false) }
        val muteReadback2 = runCatching {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
            audio.isStreamMute(AudioManager.STREAM_MUSIC)
        }.getOrDefault(false)
        // 复原探测前状态（避免自检把用户的音量/静音改掉）
        runCatching {
            audio.setStreamMute(AudioManager.STREAM_MUSIC, beforeMute)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, beforeVol, 0)
        }
        val msg = "输出设备=$devs｜音量 $beforeVol/$maxVol｜探测前静音=$beforeMute\n" +
            "setStreamMute 读回=$muteReadback1｜ADJUST_MUTE 读回=$muteReadback2\n" +
            if (muteReadback1 || muteReadback2) "读回均表示支持 → 请播放音乐确认是否真的无声；若仍有声请开启「强制降音量屏蔽」"
            else "本机不支持静音标记 → 已自动降音量兜底（可开启「强制降音量屏蔽」固定该行为）"
        AppLog.w("dndtimetable", "媒体屏蔽自检: " + msg.replace("\n", " | "))
        AppLog.a("开发者 媒体屏蔽自检")
        onResult(msg)
    }

    // ---- 开发者模式 ----
    fun setDevEnabled(b: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        AppGraph.settings.setDevEnabled(b)
        if (!b) {
            AppGraph.settings.setDevOffsetMin(0)   // 关闭时时间偏移归零，避免"看不见的模拟时间"
            // 演示模式入口只在开发者选项里：关闭开发者模式时一并关掉，避免"关不掉、又看不到开关"
            if (AppGraph.settings.demoMode.first()) {
                AppGraph.settings.setDemoMode(false)
                AppLog.a("演示模式 随开发者模式关闭")
                runCatching { StatusNotification.update(getApplication()) }
                CourseWidgetProvider.updateAll(getApplication())
            }
            refresh()
        }
    }
    fun setDevOffsetMin(v: Int) = viewModelScope.launch { AppGraph.settings.setDevOffsetMin(v); refresh() }

    /**
     * 演示模式开关（开发者选项）：课程/教师/地点/作业名在显示层换成「演示课程N/教师N/演示地点N/作业N」。
     * 只影响显示，真实数据不变；切换后立即刷新常驻通知与桌面小组件，避免它们还挂着旧名称。
     */
    fun setDemoMode(b: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        AppGraph.settings.setDemoMode(b)
        AppLog.a("演示模式 ${if (b) "开启" else "关闭"}")
        runCatching { StatusNotification.update(getApplication()) }
        CourseWidgetProvider.updateAll(getApplication())
        refresh()
    }

    /** 从活动课表挑一门课填模板（开发者模拟不挑时机，有课就用真实数据；演示模式下换成演示名）。 */
    private suspend fun fillWithCourse(tpl: String, useEndTime: Boolean): String {
        val periods = AppGraph.settings.getActivePeriods()
        val all = AppGraph.db.courseDao().allCoursesOnce(ScheduleHelper.ensureDefaultSchedule())
        val demo = if (AppGraph.settings.demoMode.first()) DemoNames.build(all) else null
        val c = all.filter { it.enabled }.minByOrNull { it.weekday * 100 + it.startPeriod }
        val name = c?.let { demo?.courseName(it.name) ?: it.name } ?: "测试课程"
        val room = c?.let { demo?.location(it.location) } ?: "测试教室"
        val t = if (c == null) "10:00" else {
            val min = if (useEndTime) periods.getOrNull(c.endPeriod - 1)?.endMin ?: 0
            else periods.getOrNull(c.startPeriod - 1)?.startMin ?: 0
            PeriodTable.minuteToText(min)
        }
        return tpl.replace("{课程}", name).replace("{教室}", room).replace("{时间}", t)
    }

    /** 开发者：按设置页勾选的静音配置模拟上课开启。 */
    fun devStartCurrent() = viewModelScope.launch {
        val cfg = AppGraph.settings.dndConfig.first()
        devStartAs(cfg.silent, cfg.media, cfg.filter)
    }

    /** 开发者：按指定静音配置模拟上课开启（临时切换，结束后还原设置）。走 IO：SilentExecutor 内有读回等待。 */
    fun devStartAs(silent: Boolean, media: Boolean, filter: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        AppLog.a("开发者模拟 上课开启 silent=$silent media=$media filter=$filter")
        val app = getApplication<Application>()
        val text = fillWithCourse(AppGraph.settings.tplInClass.first(), useEndTime = true)
        val saved = AppGraph.settings.dndConfig.first()
        AppGraph.settings.setDndConfig(DndConfig(silent, media, filter))
        SilentExecutor.start(app)
        AppGraph.settings.setDndConfig(saved)   // 还原（SilentExecutor 已读完配置）
        StatusNotification.devShowStatus(app, AppGraph.settings.titleInClass.first(), text)
        _dndOn.value = phoneQuiet()
    }
    fun devShowSmallBreak() = viewModelScope.launch(Dispatchers.IO) {
        AppLog.a("开发者模拟 小课间通知")
        val app = getApplication<Application>()
        SilentExecutor.end(app)   // 课间=下课：解除静音，还原到课前状态
        StatusNotification.devShowStatus(app, AppGraph.settings.titleBreak.first(), fillWithCourse(AppGraph.settings.tplSmallBreak.first(), useEndTime = false))
        _dndOn.value = phoneQuiet()
    }
    fun devShowBigBreak() = viewModelScope.launch(Dispatchers.IO) {
        AppLog.a("开发者模拟 大课间通知")
        val app = getApplication<Application>()
        SilentExecutor.end(app)
        StatusNotification.devShowStatus(app, AppGraph.settings.titleBreak.first(), fillWithCourse(AppGraph.settings.tplBigBreak.first(), useEndTime = false))
        _dndOn.value = phoneQuiet()
    }
    fun devTestReminder() = viewModelScope.launch {
        AppLog.a("开发者模拟 课前提醒通知")
        StatusNotification.devShowReminder(getApplication())
    }

    // ---- 以下为开发者调试入口：全部复用生产链路（不另写平行实现）----

    /** 刷新状态通知：与闹钟触发后同一条 [StatusNotification.update]。 */
    fun devRefreshNotif() = viewModelScope.launch {
        AppLog.a("开发者 刷新状态通知")
        StatusNotification.update(getApplication())
    }

    /** 刷新小组件：与 scheduleNext 收尾同一条 [CourseWidgetProvider.updateAll]。 */
    fun devRefreshWidget() = viewModelScope.launch {
        AppLog.a("开发者 刷新小组件")
        CourseWidgetProvider.updateAll(getApplication())
    }

    /** 模拟划后台：与服务 onTaskRemoved 完全同一条 [MediaKeepalive.healAfterSwipe]；返回是否触发。 */
    fun devSimulateSwipe(onDone: (Boolean) -> Unit) = viewModelScope.launch {
        AppLog.a("开发者 模拟划后台")
        onDone(MediaKeepalive.healAfterSwipe(getApplication()))
    }

    /** 孤儿自愈：音量归零残留 + DND 策略残留（scheduleNext 每次也跑，这里可单独触发）。 */
    fun devHealOrphans() = viewModelScope.launch {
        AppLog.a("开发者 孤儿自愈")
        runCatching { SilentExecutor.healOrphanZeroedVolume(getApplication()) }
        runCatching { SilentExecutor.healOrphanDndPolicy(getApplication()) }
    }
    fun setPeriods(list: List<Period>) = viewModelScope.launch {
        AppGraph.settings.setPeriodsFor(activeScheduleId.value, list); refresh()
    }

    /**
     * 调整节次数（[PeriodTable.MIN_PERIODS]..[PeriodTable.MAX_PERIODS]）：
     * 增加时新增节按当前规则顺延（新大节的第一节接大课间）；减少时若当前课表仍有课程用到被删的节次则拒绝，
     * 避免课程留在库里却因为超出节次表而在网格上消失。结果通过 onResult 回给 UI（null = 无需提示）。
     */
    fun setPeriodCount(count: Int, onResult: (String?) -> Unit = {}) {
        viewModelScope.launch {
            val cur = AppGraph.settings.getActivePeriods()
            val target = count.coerceIn(PeriodTable.MIN_PERIODS, PeriodTable.MAX_PERIODS)
            if (target == cur.size) { onResult(null); return@launch }
            if (target < cur.size) {
                val all = AppGraph.db.courseDao().allCoursesOnce(activeScheduleId.value)
                val conflicts = all.filter { it.enabled && it.endPeriod > target }
                if (conflicts.isNotEmpty()) {
                    // 演示模式：提示里的课程名也换成演示名（本对话框是可见文案）
                    val demo = if (AppGraph.settings.demoMode.first()) DemoNames.build(all) else null
                    val names = conflicts.map { demo?.courseName(it.name) ?: it.name }.distinct()
                    val shown = names.take(6).joinToString("、") + if (names.size > 6) " 等${names.size}门" else ""
                    onResult(
                        "有 ${names.size} 门课用到第 ${target + 1} 节及以后：$shown，" +
                            "先在课表里把它们改到 $target 节以内再减节数"
                    )
                    return@launch
                }
            }
            val next = PeriodTable.extend(cur, target, AppGraph.settings.getPeriodRule())
            if (next.size == cur.size) return@launch
            AppGraph.settings.setPeriodsFor(activeScheduleId.value, next)
            refresh()
            onResult(if (next.size > cur.size) "已增加到 ${next.size} 节" else "已减少到 ${next.size} 节")
            if (next.size != cur.size) AppLog.a("节次调整 ${cur.size}节 → ${next.size}节")
        }
    }

    /** 逐节更新：仅改某一节的时间与静音开关（读改写合并进单次 DataStore.edit，快速连点不丢写）。 */
    fun updatePeriod(index: Int, startMin: Int, endMin: Int, auto: Boolean) = viewModelScope.launch {
        AppGraph.settings.updatePeriod(activeScheduleId.value, index, startMin, endMin, auto)
        refresh()
    }

    /** 改某节「开始」时间：结束=开始+节时长，其后所有节次平移相同差值（原子，见 SettingsStore）。 */
    fun updatePeriodStart(index: Int, h: Int, m: Int) = viewModelScope.launch {
        AppGraph.settings.updatePeriodStart(activeScheduleId.value, index, h, m, AppGraph.settings.getPeriodRule().durMin)
        refresh()
    }

    fun setPeriodRule(durMin: Int, breakMin: Int, bigBreakMin: Int) =
        viewModelScope.launch { AppGraph.settings.setPeriodRule(durMin, breakMin, bigBreakMin) }

    fun toggleDndNow() {
        val app = getApplication<Application>()
        // 走 IO：start()/end() 内部为铃声/媒体读回校验带 250ms×N 等待（部分 ROM 最坏约 2s），
        // 放在主线程会让首页按钮点下去像卡住；通知/StateFlow 写入本身线程安全。
        viewModelScope.launch(Dispatchers.IO) {
            // 按钮 = 本 App 静音会话开关：无会话→打开（按设置的静音方式），有会话→关闭。
            // 关闭时保留/不保留由课前状态自动判定（手动免打扰→保留；手动静音/正常→全部关闭）。
            val store = DndStateStore(app)
            val sessionActive = store.loadFilter() != null && !store.isSessionStale()
            val started = toggleShouldStart(sessionActive)
            AppLog.a("首页按钮 手动免打扰=${if (started) "开启" else "关闭"}")
            AppLog.w(
                "dndtimetable", "toggleDndNow: start=$started sessionActive=$sessionActive quiet=${phoneQuiet()} filter=${dnd.currentFilter()} ringer=${dnd.currentRingerMode()}"
            )
            if (started) {
                // 用户主动开启：清除"手动关闭抑制"，恢复自动静音
                store.clearManualSuppress()
                SilentExecutor.start(app)
            } else {
                // 用户主动关闭：抑制到本节静音窗口结束，避免下一次事件（scheduleNext / DND_START 闹钟）
                // 又把静音自动拉起来（用户反馈的"关了又自己打开"）；下一节窗口恢复自动。
                val until = ScheduleHelper.currentWindowEndMs(app)
                    ?: (System.currentTimeMillis() + 10 * 60_000L)   // 不在窗口内（如课间手动关）：抑制 10 分钟
                store.saveManualSuppressUntil(until)
                AppLog.w("dndtimetable", "toggleDndNow: 手动关闭，抑制自动静音至 $until")
                SilentExecutor.end(app)
            }
            _dndOn.value = phoneQuiet()
            StatusNotification.update(app)
        }
    }

    /** 教务网页导入：上次使用的网址。 */
    val jiaowuUrl: StateFlow<String> = AppGraph.settings.jiaowuUrl
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    /** 自检/排障：立即结束当前静音会话并恢复（与下课还原同一路径）。走 IO：end() 内有读回等待。 */
    fun endSessionNow() = viewModelScope.launch(Dispatchers.IO) {
        AppLog.a("手动结束静音会话")
        SilentExecutor.end(getApplication())
        _dndOn.value = phoneQuiet()
        StatusNotification.update(getApplication())
        refresh()
    }
}
