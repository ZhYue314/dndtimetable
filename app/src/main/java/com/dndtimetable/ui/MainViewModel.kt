package com.dndtimetable.ui

import com.dndtimetable.system.AppLog

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.dndtimetable.data.BackupCodec
import com.dndtimetable.data.db.Course
import com.dndtimetable.data.db.CourseDndRule
import com.dndtimetable.data.db.DndPolicy
import com.dndtimetable.data.db.Semester
import com.dndtimetable.data.db.SpecialDate
import com.dndtimetable.data.db.WeekType
import com.dndtimetable.data.prefs.Period
import com.dndtimetable.data.prefs.PeriodRule
import com.dndtimetable.data.prefs.PeriodTable
import com.dndtimetable.data.prefs.SettingsStore
import com.dndtimetable.data.prefs.DndConfig
import com.dndtimetable.data.prefs.DndConfigCode
import com.dndtimetable.data.prefs.HomeSnapshot
import com.dndtimetable.di.AppGraph
import com.dndtimetable.system.DevClock
import com.dndtimetable.domain.HolidayRemote
import com.dndtimetable.domain.IcsExport
import com.dndtimetable.domain.LegalHolidays
import com.dndtimetable.domain.ScheduleEngine
import com.dndtimetable.domain.computeStatus
import com.dndtimetable.importx.TextImporter
import com.dndtimetable.importx.WebTableParser
import com.dndtimetable.importx.XlsxImporter
import com.dndtimetable.notify.StatusNotification
import com.dndtimetable.scheduling.AlarmScheduler
import com.dndtimetable.scheduling.ScheduleHelper
import com.dndtimetable.system.CalendarImport
import com.dndtimetable.system.DndController
import com.dndtimetable.system.DndStateStore
import com.dndtimetable.system.HolidayFetcher
import com.dndtimetable.system.MediaKeepalive
import com.dndtimetable.system.SilentExecutor
import com.dndtimetable.system.UpdateChecker
import com.dndtimetable.widget.CourseWidgetProvider
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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

data class HomeStatus(
    val dndGranted: Boolean,
    val silentNow: Boolean,
    val nextText: String?,
    val todayCourses: List<Course>,
    val tomorrowCourses: List<Course> = emptyList(),
    val currentCourse: String?,
    val hasSemester: Boolean,
    val loaded: Boolean = false,
    /** 刷新序号：refresh() 递增，使状态在权限等非 Flow 数据变化时也重发（StateFlow 按 equals 去重）。 */
    val refreshSeq: Int = 0
)

private data class Snapshot(
    val c: List<Course>, val s: Semester?, val sp: List<SpecialDate>,
    val rules: List<CourseDndRule>, val pre: Int = 0, val post: Int = 0
)

/** 首页按钮是否应「开启」：按钮 = 本 App 静音会话开关——无会话→打开（按设置模式），有会话→关闭（自动判定保留/不保留）。 */
internal fun toggleShouldStart(sessionActive: Boolean): Boolean = !sessionActive

/** 应用内更新阶段。 */
enum class UpdatePhase { IDLE, CHECKING, READY, LATEST, FAILED, DOWNLOADING }

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val dnd = DndController(app)
    private val dndStateStore = DndStateStore(app)   // 复用实例：phoneQuiet() 每 2s 都要读一次

    /** 首帧快照（上次渲染数据）：冷启动直接填充，避免闪「还没有课程」卡片/空网格。 */
    private val boot: HomeSnapshot.Data? = HomeSnapshot.load(app)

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

    /** 更新弹窗的一个候选（0~2 个：正式/测试各一，按版本降序）。 */
    data class UpdateOption(
        val version: String,
        /** 更新说明（弹窗展示；拉取失败为 null）。 */
        val notes: String? = null,
        /** 来源仓库（构造下载地址、补拉说明、日志用）。 */
        val repo: String = UpdateChecker.REPO,
        val isTest: Boolean = false,
        /** 清单给的 APK 大小/哈希（下载后校验，GitHub 源没有则为 null）。 */
        val size: Long? = null,
        val sha256: String? = null
    )

    /** 应用更新检查状态（启动延时静默查；有新版本弹更新窗，关于页「检查更新」行展示并触发下载安装）。 */
    data class UpdateState(
        val phase: UpdatePhase = UpdatePhase.IDLE,
        /** 当前已安装版本（弹窗展示"当前版本"）。 */
        val current: String? = null,
        val options: List<UpdateOption> = emptyList(),
        /** 检查序号：每次 checkUpdate 递增。弹窗按它重置"本次已关闭"——手动点检查更新能重新弹。 */
        val checkSeq: Int = 0,
        /** 下载进度 0f..1f（仅 DOWNLOADING 阶段有意义；服务器没给总大小时为 null → 显示不确定进度条）。 */
        val progress: Float? = null
    )

    private val _updateState = MutableStateFlow(UpdateState())
    val updateState: StateFlow<UpdateState> = _updateState

    /**
     * 三项权限的 UI 快照：refresh()（每次 onResume / 授权返回必走）统一重查后下发。
     * 各权限页直接收集它，不再在组合里各自 checkSelfPermission——授权返回刷新有日志保证，状态必达。
     */
    data class PermUi(val dnd: Boolean = false, val exact: Boolean = false, val notif: Boolean = false)
    private val _perm = MutableStateFlow(PermUi())
    val perm: StateFlow<PermUi> = _perm

    /** 更新弹窗点「关闭」记录的版本集合：集合内的版本不再提示，更新的版本出现后重新提示。 */
    val updateDismissed: StateFlow<Set<String>> = AppGraph.settings.updateDismissed
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())
    fun dismissUpdate(versions: List<String>) {
        if (versions.isEmpty()) return
        AppLog.a("关闭更新弹窗 版本 ${versions.joinToString()}（不再提示）")
        viewModelScope.launch { AppGraph.settings.addUpdateDismissed(versions) }
    }

    /** 清除跳过记录并立即重查（checkSeq+1 重置弹窗隐藏态）：被「跳过此版本」屏蔽的版本重新可弹。 */
    fun clearDismissedUpdates() {
        AppLog.a("清除更新跳过记录")
        viewModelScope.launch {
            AppGraph.settings.clearUpdateDismissed()
            checkUpdate()
        }
    }

    /** 获取测试版（开发者模式开关，独立于 devEnabled）：开启后更新检查同时查测试仓库。 */
    val betaOptIn: StateFlow<Boolean> = AppGraph.settings.betaOptIn
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    fun setBetaOptIn(b: Boolean) = viewModelScope.launch {
        AppLog.a("获取测试版 $b")
        AppGraph.settings.setBetaOptIn(b)
        checkUpdate()   // 切换通道立即重查：弹窗/关于页马上反映新候选
    }

    /** 作业页渲染层（M94 实验 → M95 默认硬件）：本机实测硬件层可用、滚动更顺；白屏时在开发者选项关掉。 */
    val hwAccelWeb: StateFlow<Boolean> = AppGraph.settings.hwAccelWeb
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    fun setHwAccelWeb(b: Boolean) = viewModelScope.launch {
        AppLog.a("作业页硬件加速 $b")
        AppGraph.settings.setHwAccelWeb(b)
    }

    fun checkUpdate() {
        if (_updateState.value.phase == UpdatePhase.CHECKING) return
        val seq = _updateState.value.checkSeq + 1
        _updateState.value = UpdateState(UpdatePhase.CHECKING, _updateState.value.current, checkSeq = seq)
        AppLog.a("检查更新")
        viewModelScope.launch {
            val app = getApplication<Application>()
            val current = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }
                .getOrNull() ?: "?"
            // 必须直读 DataStore：betaOptIn 是 stateIn 占位初值 false，没人订阅过时 .value 不可信
            val beta = runCatching { AppGraph.settings.betaOptIn.first() }.getOrDefault(false)
            // 两通道并行查：清单（Pages）优先、失败回落 GitHub 双源；弹窗不串行等两次网络
            val (official, test) = coroutineScope {
                val o = async(Dispatchers.IO) {
                    UpdateChecker.fetchManifest() ?: UpdateChecker.fetchLatest()
                }
                val t = if (beta) async(Dispatchers.IO) {
                    UpdateChecker.fetchManifest(test = true) ?: UpdateChecker.fetchLatest(UpdateChecker.TEST_REPO)
                } else null
                o.await() to t?.await()
            }
            val picked = UpdateChecker.pickOptions(official, test, current)
            // 立即落 READY（源 2 自带说明、源 1 无说明也先弹）：弹窗不等更新说明
            var opts = picked.map {
                UpdateOption(it.version, it.notes, it.repo, it.isTest, it.size, it.sha256)
            }
            _updateState.value = when {
                official == null && test == null -> UpdateState(UpdatePhase.FAILED, current, checkSeq = seq)
                opts.isEmpty() -> UpdateState(UpdatePhase.LATEST, current, checkSeq = seq)
                else -> UpdateState(UpdatePhase.READY, current, opts, seq)
            }
            AppLog.a(
                "检查更新结果 ${_updateState.value.phase} 当前=$current 测试通道=$beta " +
                    "候选=[${opts.joinToString { "${it.version}${if (it.isTest) "(测试)" else "(正式)"}" }}]"
            )
            // 缺说明的候选后台并行补拉，原位回填（弹窗已出，说明随后出现；期间又开了新一轮检查则放弃）
            if (opts.any { it.notes == null }) {
                opts = withContext(Dispatchers.IO) {
                    coroutineScope {
                        opts.map { o ->
                            async {
                                if (o.notes != null) o
                                else o.copy(notes = runCatching { UpdateChecker.fetchNotes(o.repo) }.getOrNull())
                            }
                        }.awaitAll()
                    }
                }
                val cur = _updateState.value
                if (cur.phase == UpdatePhase.READY && cur.checkSeq == seq) {
                    _updateState.value = cur.copy(options = opts)
                }
            }
        }
    }

    /** 下载选中候选的 APK 到缓存 share/ 目录（FileProvider 已放行该路径），完成后回调文件供调用方拉起安装。 */
    fun downloadUpdate(opt: UpdateOption, onDone: (File?) -> Unit) {
        val st = _updateState.value
        if (st.phase != UpdatePhase.READY || st.options.isEmpty()) { onDone(null); return }
        _updateState.value = st.copy(phase = UpdatePhase.DOWNLOADING, progress = 0f)
        AppLog.a("下载更新 ${opt.version}")
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                val dest = File(File(getApplication<Application>().cacheDir, "share").apply { mkdirs() },
                    "免打扰课表-${opt.version}.apk")
                // 下载候选链（固定顺序）：① Pages ② gh-proxy 镜像 ③ GitHub Release 直链。
                // 每个候选最多 5s 连接 + 20s 空闲，失败/校验不符就换下一个。
                val candidates = UpdateChecker.downloadCandidates(opt.repo, opt.version)
                var file: File? = null
                for (u in candidates) {
                    AppLog.a("下载尝试 ${u.substringAfter("://").substringBefore("/")}")
                    // 进度只在 DOWNLOADING 阶段回写；每 2% 更新一次，避免 StateFlow 高频抖动
                    var lastPct = -2
                    val onProgress: (Long, Long) -> Unit = { read, total ->
                        if (total > 0 && _updateState.value.phase == UpdatePhase.DOWNLOADING) {
                            val pct = ((read * 100) / total).toInt()
                            if (pct >= lastPct + 2) {
                                lastPct = pct
                                _updateState.value = _updateState.value.copy(
                                    progress = (read.toFloat() / total).coerceIn(0f, 1f)
                                )
                            }
                        }
                    }
                    if (!UpdateChecker.download(
                            u,
                            dest,
                            connectTimeoutMs = 5_000,
                            readTimeoutMs = 20_000,
                            onProgress = onProgress
                        )
                    ) continue
                    if (!UpdateChecker.verify(dest, opt.size, opt.sha256)) { dest.delete(); continue }
                    file = dest
                    break
                }
                file
            }
            _updateState.value = if (file != null) st else UpdateState(UpdatePhase.FAILED, st.current)
            AppLog.a("下载更新结果 ${if (file != null) "成功" else "失败"} ${opt.version}")
            onDone(file)
        }
    }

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
    /** 手机当前是否安静：免打扰开启（含部分系统手动免打扰读回 UNKNOWN 的情形）、非响铃（静音/震动）或本 app 正在会话中。 */
    private fun phoneQuiet(): Boolean =
        dnd.isSilentNow() ||
            (dnd.isAccessGranted() && dnd.currentFilter() == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) ||
            dnd.currentRingerMode() != AudioManager.RINGER_MODE_NORMAL ||
            dndStateStore.loadFilter() != null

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
                            weekendDnd = weekendDnd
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
            ScheduleHelper.scheduleNext(getApplication())
            _dndOn.value = phoneQuiet()
            logPermissionChanges()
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
    fun duplicateCourse(c: Course) = viewModelScope.launch {
        AppLog.a("复制课程 ${c.name}")
        AppGraph.db.courseDao().insert(withOnlineDefault(c).copy(id = 0, scheduleId = activeScheduleId.value)); refresh()
    }

    /** 新建课程的默认免打扰策略：网络课/MOOC 默认关闭自动免打扰，其余继承全局。 */
    private fun withOnlineDefault(c: Course): Course =
        if (c.dndPolicy == DndPolicy.INHERIT)
            c.copy(dndPolicy = ScheduleEngine.defaultPolicyFor(c.name, c.teacher, c.location))
        else c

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

    /** 总开关：关闭时恢复系统状态并撤掉全部调度。 */
    fun setSchedulingEnabled(b: Boolean) = viewModelScope.launch {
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

    /** 默认课表名：无「默认课表」用「默认课表」，否则「默认课表N」取第一个未占用的名字。 */
    /** 「默认课表 / 默认课表N」去重取名（新建与导入共用）。 */
    private suspend fun nextDefaultName(): String {
        val names = AppGraph.db.semesterDao().allOnce().map { it.name }.toSet()
        var i = 0
        while (true) {
            val name = if (i == 0) "默认课表" else "默认课表$i"
            if (name !in names) return name
            i++
        }
    }

    fun nextDefaultScheduleName(onResult: (String) -> Unit) = viewModelScope.launch {
        onResult(nextDefaultName())
    }

    /**
     * 生成指定课表（[scheduleId]，null=活动课表）的分享文字：元数据头（#名称/#开学/#周数，
     * 供 TextImporter 解析写入学期设置）+ 标准 7 列课程行（与 AI 生成格式一致，对方走「文字导入课表」）。
     * 节次时间表/特殊日期不随分享覆盖（导入方保持本地设置）。
     */
    fun buildShareText(scheduleId: Long? = null, onResult: (String) -> Unit) = viewModelScope.launch {
        AppLog.a("生成课表分享文字")
        val sid = scheduleId ?: ScheduleHelper.ensureDefaultSchedule()
        val sem = AppGraph.db.semesterDao().byIdOnce(sid) ?: return@launch
        val courses = AppGraph.db.courseDao().allCoursesOnce(sid).filter { it.enabled }
            .sortedWith(compareBy({ it.weekday }, { it.startPeriod }, { it.startWeek }))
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

    // ---- 全量备份 / 恢复（JSON 文件；换机迁移） ----

    /** 导出：汇总全部课表/课程/特殊日期/规则/节次表，写出 JSON 到用户选择的文件（SAF）。 */
    fun exportBackup(uri: Uri, onResult: (String) -> Unit) = viewModelScope.launch {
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
    fun exportLog(uri: Uri, onResult: (String) -> Unit) = exportLogText(uri, digest = false, onResult)

    /** 导出调试日志（精简摘要，体积约为原文 1/8）：操作/异常逐条保留，其余按天聚合，见 AppLog.exportDigestText。 */
    fun exportDigestLog(uri: Uri, onResult: (String) -> Unit) = exportLogText(uri, digest = true, onResult)

    private fun exportLogText(uri: Uri, digest: Boolean, onResult: (String) -> Unit) = viewModelScope.launch {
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
    fun previewBackup(context: Context, uri: Uri, onResult: (BackupCodec.Snapshot?, String?) -> Unit) {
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
    fun applyBackup(snap: BackupCodec.Snapshot, onResult: (String) -> Unit) = viewModelScope.launch {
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
    fun exportIcs(uri: Uri, onResult: (String) -> Unit) = viewModelScope.launch {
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
    fun loadCalendars(onResult: (List<CalendarImport.Cal>) -> Unit) = viewModelScope.launch {
        onResult(withContext(Dispatchers.IO) { runCatching { CalendarImport.calendars(getApplication()) }.getOrDefault(emptyList()) })
    }

    /** 一键把当前课表写入系统日历：先清上次导入的（防重复），remindMin>0 时每节课提前提醒。 */
    fun importToCalendar(calendarId: Long, remindMin: Int, onResult: (String) -> Unit) = viewModelScope.launch {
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
    fun removeFromCalendar(onResult: (String) -> Unit) = viewModelScope.launch {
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

    // ---- 开发者模式 ----
    fun setDevEnabled(b: Boolean) = viewModelScope.launch {
        AppGraph.settings.setDevEnabled(b)
        if (!b) {
            AppGraph.settings.setDevOffsetMin(0)   // 关闭时时间偏移归零，避免"看不见的模拟时间"
            refresh()
        }
    }
    fun setDevOffsetMin(v: Int) = viewModelScope.launch { AppGraph.settings.setDevOffsetMin(v); refresh() }

    /** 从活动课表挑一门课填模板（开发者模拟不挑时机，有课就用真实数据）。 */
    private suspend fun fillWithCourse(tpl: String, useEndTime: Boolean): String {
        val periods = AppGraph.settings.getActivePeriods()
        val c = AppGraph.db.courseDao()
            .allCoursesOnce(ScheduleHelper.ensureDefaultSchedule())
            .filter { it.enabled }
            .minByOrNull { it.weekday * 100 + it.startPeriod }
        val name = c?.name ?: "测试课程"
        val room = c?.location ?: "测试教室"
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

    /** 开发者：按指定静音配置模拟上课开启（临时切换，结束后还原设置）。 */
    fun devStartAs(silent: Boolean, media: Boolean, filter: Boolean) = viewModelScope.launch {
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
    fun devShowSmallBreak() = viewModelScope.launch {
        AppLog.a("开发者模拟 小课间通知")
        val app = getApplication<Application>()
        SilentExecutor.end(app)   // 课间=下课：解除静音，还原到课前状态
        StatusNotification.devShowStatus(app, AppGraph.settings.titleBreak.first(), fillWithCourse(AppGraph.settings.tplSmallBreak.first(), useEndTime = false))
        _dndOn.value = phoneQuiet()
    }
    fun devShowBigBreak() = viewModelScope.launch {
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
                val conflicts = AppGraph.db.courseDao().allCoursesOnce(activeScheduleId.value)
                    .filter { it.enabled && it.endPeriod > target }
                if (conflicts.isNotEmpty()) {
                    val names = conflicts.map { it.name }.distinct()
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
        viewModelScope.launch {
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

    /**
     * 文件导入第一步：只解析不写库，结果交给 UI 预览确认（避免解析错了还覆盖掉原课表）。
     * onResult：(解析结果, 错误信息)，二者必居其一。
     */
    fun previewFileImport(context: Context, uri: Uri, onResult: (XlsxImporter.Result?, String?) -> Unit) {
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
    fun previewWebTables(json: String, onResult: (XlsxImporter.Result?, String?) -> Unit) {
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

    /** 教务网页导入：上次使用的网址。 */
    val jiaowuUrl: StateFlow<String> = AppGraph.settings.jiaowuUrl
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")
    fun setJiaowuUrl(v: String) = viewModelScope.launch { AppGraph.settings.setJiaowuUrl(v) }

    /** 自检/排障：立即结束当前静音会话并恢复（与下课还原同一路径）。 */
    fun endSessionNow() = viewModelScope.launch {
        AppLog.a("手动结束静音会话")
        SilentExecutor.end(getApplication())
        _dndOn.value = phoneQuiet()
        StatusNotification.update(getApplication())
        refresh()
    }

    /** 文件导入第二步：预览确认后写库（覆盖/新建由 UI 选定，见 importParsed）。 */
    fun commitFileImport(res: XlsxImporter.Result, name: String, intoNew: Boolean, onResult: (String?) -> Unit) {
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
    fun importFromText(text: String, name: String, intoNew: Boolean, onResult: (String?) -> Unit) {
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
    private fun withWarnings(msg: String, warnings: List<String>): String =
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
    private suspend fun importParsed(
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
        AppGraph.db.courseDao().deleteAllOf(sid)   // 覆盖语义：清空目标课表后写入，避免重复（一键导入=替换课表）
        AppGraph.db.courseDndRuleDao().deleteAllOf(sid)
        courses.forEach { AppGraph.db.courseDao().insert(withOnlineDefault(it).copy(id = 0, scheduleId = sid)) }
        notes.forEach { nm ->
            AppGraph.db.courseDao().insert(
                Course(name = nm, weekday = 1, startPeriod = 1, endPeriod = 1,
                    startWeek = 1, endWeek = 1, weekType = WeekType.ALL, enabled = false, scheduleId = sid)
            )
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
}
