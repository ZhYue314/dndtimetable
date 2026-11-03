@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.dndtimetable.ui

import com.dndtimetable.system.AppLog

import android.Manifest
import android.appwidget.AppWidgetManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Assignment
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.MultiChoiceSegmentedButtonRow
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.dndtimetable.MainActivity
import com.dndtimetable.R
import com.dndtimetable.data.BackupCodec
import com.dndtimetable.data.db.Course
import com.dndtimetable.data.db.DndPolicy
import com.dndtimetable.data.db.Semester
import com.dndtimetable.data.db.SpecialDate
import com.dndtimetable.data.db.SpecialDateType
import com.dndtimetable.data.db.WeekType
import com.dndtimetable.data.prefs.Period
import com.dndtimetable.data.prefs.PeriodRule
import com.dndtimetable.data.prefs.PeriodTable
import com.dndtimetable.data.prefs.DndConfig
import com.dndtimetable.data.prefs.DndConfigCode
import com.dndtimetable.data.prefs.SettingsStore
import com.dndtimetable.di.AppGraph
import com.dndtimetable.domain.ScheduleEngine
import com.dndtimetable.domain.courseTimeText
import com.dndtimetable.importx.ImportPrompts
import com.dndtimetable.importx.TemplateExporter
import com.dndtimetable.importx.TextImporter
import com.dndtimetable.importx.XlsxImporter
import com.dndtimetable.scheduling.AlarmScheduler
import com.dndtimetable.system.CalendarImport
import com.dndtimetable.system.CrashLog
import com.dndtimetable.system.DevClock
import com.dndtimetable.system.RomFamily
import com.dndtimetable.system.detectRomFamily
import com.dndtimetable.system.openAutoStartSettings
import com.dndtimetable.system.openBatterySettings
import com.dndtimetable.widget.CourseWidgetProvider
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed class Screen {
    object Home : Screen()
    object Courses : Screen()
    object Settings : Screen()
    object DndSettings : Screen()
    object Semester : Screen()
    object SpecialDates : Screen()
    object Permissions : Screen()
    object Notifications : Screen()
    object About : Screen()
    object Guide : Screen()
    object Backup : Screen()
    object Diagnose : Screen()
    object WebImport : Screen()
    object Homework : Screen()
    data class CourseEdit(val course: Course?) : Screen()
}

/** 顶级页顺序 = 底部导航顺序（作业在首页左侧）；切页/滑动方向都按这个顺序。 */
private val TopTabs: List<Screen> = listOf(Screen.Homework, Screen.Home, Screen.Courses, Screen.Settings)

/**
 * 页面转场：
 * - 顶级页之间：按左右顺序横向滑入/滑出（左一页/右一页）；
 * - 进子页：从右侧推入；子页返回：从左侧轻入、旧页向右退出。
 */
private fun screenTransition(initial: Screen, target: Screen): ContentTransform {
    val i = TopTabs.indexOf(initial)
    val j = TopTabs.indexOf(target)
    return when {
        i >= 0 && j >= 0 -> {
            val forward = j > i
            (slideInHorizontally(tween(280)) { w -> if (forward) w else -w } + fadeIn(tween(180))) togetherWith
                (slideOutHorizontally(tween(280)) { w -> if (forward) -w / 3 else w / 3 } + fadeOut(tween(160)))
        }
        i < 0 && j >= 0 -> {
            (slideInHorizontally(tween(260)) { w -> -w / 4 } + fadeIn(tween(180))) togetherWith
                (slideOutHorizontally(tween(260)) { w -> w } + fadeOut(tween(160)))
        }
        else -> {
            (slideInHorizontally(tween(260)) { w -> w } + fadeIn(tween(180))) togetherWith
                (slideOutHorizontally(tween(260)) { w -> -w / 4 } + fadeOut(tween(160)))
        }
    }
}

val dayNames = listOf("一", "二", "三", "四", "五", "六", "日")
val weekTypeNames = mapOf(WeekType.ALL to "每周", WeekType.ODD to "单周", WeekType.EVEN to "双周")
/** 与 domain.CourseColors 同款色板（Compose Color 视图）。 */
val palette: List<Color> = com.dndtimetable.domain.CourseColors.palette.map { Color(it) }

/** 页面日志名：课程编辑区分「新建/编辑(课名)」，其余用类名（导出日志还原路径用）。 */
private fun screenName(s: Screen): String = when (s) {
    is Screen.CourseEdit -> s.course?.let { "课程编辑(${it.name})" } ?: "课程编辑(新建)"
    else -> s.javaClass.simpleName
}

/** 课程复制剪贴板（内存态，跨页面共享）。 */
var clipboardCourse by mutableStateOf<Course?>(null)

/** 拉起系统安装器安装已下载的 APK（更新弹窗与关于页「检查更新」共用）。 */
fun installApk(context: Context, f: File) {
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
    }
}

@Composable
fun App(
    activity: MainActivity,
    vm: MainViewModel,
    sharedFile: Uri? = null,
    sharedText: String? = null,
    sharedImage: Boolean = false,
    onShareConsumed: () -> Unit = {}
) {
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    var semesterFrom by remember { mutableStateOf<Screen>(Screen.Home) }   // 课表设置页返回目标
    var specialDatesFrom by remember { mutableStateOf<Screen>(Screen.Settings) }   // 假期设置页返回目标
    var coursesFrom by remember { mutableStateOf<Screen>(Screen.Home) }   // 课表页返回目标
    var permissionsFrom by remember { mutableStateOf<Screen>(Screen.About) }   // 权限页返回目标
    var guideFrom by remember { mutableStateOf<Screen>(Screen.Home) }   // 引导页返回目标
    // 「我的课表 → 添加」：跳到课表页并自动弹「添加内容」菜单（完整选项，含手动添加）
    var pendingAddMenu by remember { mutableStateOf(false) }
    // 使用帮助第四页点卡片：跳到课表页并直接打开对应添加方式（manual/text/excel/web/ai）
    var pendingAddAction by remember { mutableStateOf<String?>(null) }
    // 作业详情态：全屏 WebView 打开学习通官方作业页时，隐藏悬浮底栏并暂停顶层横滑
    var homeworkDetailOpen by remember { mutableStateOf(false) }
    // 引导页当前步骤：rememberSaveable——去系统设置授权被杀进程后返回，仍回到离开时那一页
    var guidePage by rememberSaveable { mutableStateOf(0) }
    val settingsScroll = rememberScrollState()   // 设置页滚动位置：跨二级页返回时保持
    val guideSeen by vm.guideSeen.collectAsState()
    val appContext = LocalContext.current
    var crashText by remember { mutableStateOf<String?>(null) }
    // 上次崩溃留的日志：启动弹一次，复制或关闭即删除
    LaunchedEffect(Unit) { crashText = CrashLog.read(appContext) }
    // 操作日志：记录每次页面跳转（来源 → 目标），导出日志可完整还原浏览路径
    LaunchedEffect(Unit) {
        var prev: Screen? = null
        snapshotFlow { screen }.collect { s ->
            if (s != prev) {
                AppLog.a("页面 ${prev?.let { screenName(it) } ?: "-"} → ${screenName(s)}")
                prev = s
            }
        }
    }
    // 首次启动（未看过引导）自动进入新手引导；已看过则保持当前页面
    LaunchedEffect(guideSeen) { if (!guideSeen) screen = Screen.Guide }
    // 通知权限弹窗时机：看过引导的老用户进入即弹（保持原「启动即弹」行为）；首次进引导不弹，
    // 翻到第 2 页「授予权限」时再弹。guideSeen 的 stateIn 初始占位是 true（防老用户闪引导），
    // 真值要读 DataStore；notifAsked 保证会话内只弹一次。
    val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { /* 结果忽略，功能可回退 */ }
    var notifAsked by remember { mutableStateOf(false) }
    fun askNotifPermission() {
        if (notifAsked) return
        notifAsked = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            appContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            AppLog.a("请求通知权限 POST_NOTIFICATIONS")
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LaunchedEffect(Unit) { if (AppGraph.settings.guideSeen.first()) askNotifPermission() }
    // 离开作业页时复位详情态（防底栏被误藏）
    LaunchedEffect(screen) { if (screen != Screen.Homework) homeworkDetailOpen = false }
    LaunchedEffect(guidePage) { if (guidePage == 1) askNotifPermission() }
    // 过完引导 = 走到最后一页（第 4 页）：下次启动不再自动弹；中途返回/退出不标记（下次继续弹）。
    // 手动从设置进「使用帮助」也走同一标记，但它本来就是已完成引导才会到达的入口，无副作用。
    LaunchedEffect(guidePage) { if (guidePage == guideTitles.lastIndex) vm.setGuideSeen(true) }
    // 其他 App 分享进来：直接到课表页处理导入
    LaunchedEffect(sharedFile, sharedText, sharedImage) {
        if (sharedFile != null || sharedText != null || sharedImage) {
            coursesFrom = Screen.Home
            screen = Screen.Courses
        }
    }
    // 系统返回：侧滑返回 / 返回键 按页面层级返回
    when (val s = screen) {
        is Screen.CourseEdit -> androidx.activity.compose.BackHandler { screen = Screen.Courses }
        is Screen.Semester -> androidx.activity.compose.BackHandler { screen = semesterFrom }
        is Screen.SpecialDates -> androidx.activity.compose.BackHandler { screen = specialDatesFrom }
        is Screen.Permissions -> androidx.activity.compose.BackHandler { screen = permissionsFrom }
        is Screen.Notifications -> androidx.activity.compose.BackHandler { screen = Screen.Settings }
        is Screen.About -> androidx.activity.compose.BackHandler { screen = Screen.Settings }
        is Screen.Backup -> androidx.activity.compose.BackHandler { screen = Screen.Settings }
        is Screen.Diagnose -> androidx.activity.compose.BackHandler { screen = Screen.Settings }
        is Screen.WebImport -> androidx.activity.compose.BackHandler { screen = Screen.Courses }
        is Screen.Homework -> androidx.activity.compose.BackHandler { screen = Screen.Home }
        is Screen.Courses -> androidx.activity.compose.BackHandler { screen = coursesFrom }
        is Screen.Settings -> androidx.activity.compose.BackHandler { screen = Screen.Home }
    is Screen.DndSettings -> androidx.activity.compose.BackHandler { screen = Screen.Settings }
        is Screen.Guide -> androidx.activity.compose.BackHandler {
            screen = guideFrom   // 中途返回不标记完成：下次启动继续弹（走到最后一页才标记）
        }
        else -> {}
    }
    Scaffold { padding ->
        // 顶级页左右滑切换（顺序 = 底部导航：作业 / 首页 / 课表 / 设置）。
        // 课表页把周日手势限制在网格区域，标题/工具条区域留给这里切页面，避免与「切周」抢手势。
        // 作业页（M101）：只接管「左滑切下一页」；右滑不消费，交给列表里的「右滑归档」。
        val swipeThreshold = with(LocalDensity.current) { 96.dp.toPx() }
        fun switchPage(by: Int) {
            val idx = TopTabs.indexOfFirst { it == screen }
            val targetIdx = idx + by
            if (idx >= 0 && targetIdx in TopTabs.indices) {
                val target = TopTabs[targetIdx]
                AppLog.a("页面滑动切换 ${screenName(screen)} → ${screenName(target)}")
                if (target == Screen.Courses) coursesFrom = Screen.Home
                screen = target
            }
        }
        val swipeMod = if (screen in TopTabs && !homeworkDetailOpen) {
            Modifier.pointerInput(screen) {
                if (screen == Screen.Homework) {
                    // 作业页：手动判方向——左滑切下一页（消费事件），右滑一律不消费，交给列表行的「右滑归档」
                    val touchSlop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var total = 0f
                        var claimed = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            total += change.positionChangeIgnoreConsumed().x
                            if (!claimed) {
                                if (kotlin.math.abs(total) > touchSlop) {
                                    if (total < 0f) claimed = true else return@awaitEachGesture   // 右滑：不接管
                                }
                            } else {
                                change.consume()
                            }
                        }
                        if (claimed && total < -swipeThreshold) switchPage(1)
                    }
                } else {
                    var total = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { total = 0f },
                        onDragEnd = {
                            if (kotlin.math.abs(total) > swipeThreshold) {
                                switchPage(if (total < 0f) 1 else -1)   // 左滑→右一页，右滑→左一页
                            }
                        }
                    ) { change, amount -> change.consume(); total += amount }
                }
            }
        } else {
            Modifier
        }
        Box(Modifier.padding(padding).fillMaxSize()) {
            AnimatedContent(
                targetState = screen,
                transitionSpec = { screenTransition(initialState, targetState) },
                modifier = Modifier.fillMaxSize().then(swipeMod),
                label = "screen"
            ) { s ->
            when (s) {
                is Screen.Home -> HomeScreen(vm, onGotoSemester = { semesterFrom = Screen.Home; screen = Screen.Semester }, onGotoPermissions = { permissionsFrom = Screen.Home; screen = Screen.Permissions }, onGotoCourses = { coursesFrom = Screen.Home; pendingAddMenu = true; screen = Screen.Courses }, onHomework = { screen = Screen.Homework })
                is Screen.Courses -> CourseGridScreen(
                    vm,
                    onAdd = { screen = Screen.CourseEdit(it) },
                    onEdit = { screen = Screen.CourseEdit(it) },
                    onSemesterSettings = { semesterFrom = Screen.Courses; screen = Screen.Semester },
                    onWebImport = { screen = Screen.WebImport },
                    pendingAddMenu = pendingAddMenu,
                    onAddMenuConsumed = { pendingAddMenu = false },
                    pendingAddAction = pendingAddAction,
                    onAddActionConsumed = { pendingAddAction = null },
                    sharedFile = sharedFile,
                    sharedText = sharedText,
                    sharedImage = sharedImage,
                    onSharedConsumed = onShareConsumed
                )
                is Screen.CourseEdit -> CourseEditScreen(vm, s.course, onBack = { screen = Screen.Courses })
                is Screen.Settings -> SettingsScreen(
                    vm,
                    onSemesterSettings = { semesterFrom = Screen.Settings; screen = Screen.Semester },
                    onSpecialDates = { specialDatesFrom = Screen.Settings; screen = Screen.SpecialDates },
                    onDndSettings = { screen = Screen.DndSettings },
                    onNotifications = { screen = Screen.Notifications },
                    onAbout = { screen = Screen.About },
                    onGuide = { guideFrom = Screen.Settings; guidePage = 0; screen = Screen.Guide },
                    onBackup = { screen = Screen.Backup },
                    onDiagnose = { screen = Screen.Diagnose },
                    scrollState = settingsScroll
                )
                is Screen.DndSettings -> DndSettingsScreen(vm, onBack = { screen = Screen.Settings })
                is Screen.Semester -> SemesterScreen(
                    vm,
                    onBack = { screen = semesterFrom },
                    onSpecialDates = { specialDatesFrom = Screen.Semester; screen = Screen.SpecialDates },
                    onAddSchedule = { coursesFrom = Screen.Semester; pendingAddMenu = true; screen = Screen.Courses }
                )
                is Screen.SpecialDates -> SpecialDatesScreen(vm, onBack = { screen = specialDatesFrom })
                is Screen.Notifications -> NotificationsScreen(vm, onBack = { screen = Screen.Settings })
                is Screen.About -> AboutScreen(vm, onBack = { screen = Screen.Settings }, onPermissions = { permissionsFrom = Screen.About; screen = Screen.Permissions })
                is Screen.Permissions -> PermissionsScreen(vm, onBack = { screen = permissionsFrom })
                is Screen.Backup -> BackupScreen(vm, onBack = { screen = Screen.Settings })
                is Screen.Diagnose -> DiagnoseScreen(vm, onBack = { screen = Screen.Settings })
                is Screen.WebImport -> WebImportScreen(vm, onBack = { screen = Screen.Courses })
                is Screen.Homework -> HomeworkScreen(
                    vm,
                    onDetailOpenChange = { homeworkDetailOpen = it }
                )
                is Screen.Guide -> GuideScreen(
                    vm,
                    page = guidePage,
                    onPageChange = { AppLog.a("引导 翻到第 ${it + 1} 页"); guidePage = it },
                    onDone = { screen = guideFrom },
                    // 引导完成标记统一在「走到最后一页」时写（见上方 LaunchedEffect(guidePage)）
                    onGotoCourses = { coursesFrom = Screen.Guide; screen = Screen.Courses },
                    // 末页「去添加课表」（还没有课程时）：同上 + 自动弹「添加内容」菜单
                    onAddCourses = { coursesFrom = Screen.Guide; pendingAddMenu = true; screen = Screen.Courses },
                    // 第四页五张卡片：跳课表页并直接进入对应添加方式
                    onPickAction = { act -> coursesFrom = Screen.Guide; pendingAddAction = act; screen = Screen.Courses }
                )
            }
        }
            if (screen in TopTabs && !homeworkDetailOpen) {
                // 悬浮底栏：不占整宽、不铺背景，内容从下方滚过
                FloatingNavBar(
                    selected = screen,
                    onSelect = { target ->
                        if (target != screen) AppLog.a("底栏切换 → ${screenName(target)}")
                        if (target == Screen.Courses) coursesFrom = Screen.Home
                        screen = target
                    },
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .padding(start = 40.dp, end = 40.dp, bottom = 20.dp)
                )
            }
        }
    }

    // 更新弹窗：正式/测试两源合并出 0~2 个候选（按版本降序），两个时单选切换、按钮跟随选中项。
    // 关闭语义：「关闭」/点外面 = 仅本次（不屏蔽，下次检查/启动照弹）；「跳过此版本」才写屏蔽集合。
    // updHidden 按 checkSeq 记忆：每次 checkUpdate 递增 → 手动点「检查更新」弹窗重新出现。
    // 没看完引导（guideSeen=false）时屏蔽记录不生效，每次启动照弹（与引导同一套"没看完再进"逻辑）。
    val up by vm.updateState.collectAsState()
    val updDismissed by vm.updateDismissed.collectAsState()
    var updHidden by remember(up.checkSeq) { mutableStateOf(false) }
    val shownOptions = if (!guideSeen) up.options else up.options.filterNot { it.version in updDismissed }
    var updSelected by remember { mutableStateOf<String?>(null) }
    val selectedOpt = shownOptions.find { it.version == updSelected } ?: shownOptions.firstOrNull()
    // 下载期间弹窗保持打开并显示进度条；完成/失败后在 onDone 里关闭再拉起安装器
    val downloading = up.phase == UpdatePhase.DOWNLOADING
    if ((up.phase == UpdatePhase.READY || downloading) && !updHidden && selectedOpt != null) {
        AlertDialog(
            onDismissRequest = { if (!downloading) updHidden = true },   // 下载中不允许点外面关闭
            title = { Text(if (downloading) "正在下载更新" else "发现新版本") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("当前版本 v${up.current ?: "?"}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    shownOptions.forEach { opt ->
                        val sel = opt.version == selectedOpt.version
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = !downloading) { updSelected = opt.version },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (shownOptions.size > 1) {
                                RadioButton(selected = sel, onClick = { updSelected = opt.version }, enabled = !downloading)
                            }
                            Text(
                                "v${opt.version}（${if (opt.isTest) "测试版" else "正式版"}）",
                                fontSize = 14.sp,
                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                    HorizontalDivider()
                    Text(
                        selectedOpt.notes ?: "（本次更新暂无更新说明）",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (downloading) {
                        Spacer(Modifier.height(4.dp))
                        val p = up.progress
                        if (p != null) {
                            LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().height(6.dp))
                            Text(
                                "下载中 ${(p * 100).toInt()}%",
                                fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp))
                            Text("下载中…", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !downloading,
                    onClick = {
                        AppLog.a("更新弹窗 点击更新 ${selectedOpt.version}")
                        vm.downloadUpdate(selectedOpt) { f ->
                            updHidden = true
                            if (f != null) installApk(appContext, f)
                        }
                    }
                ) { Text(if (downloading) "更新中…" else "更新 v${selectedOpt.version}") }
            },
            dismissButton = {
                Row {
                    // 跳过 = 屏蔽本次展示的版本（更新版本出现后重新提示）
                    TextButton(
                        enabled = !downloading,
                        onClick = {
                            updHidden = true
                            vm.dismissUpdate(shownOptions.map { it.version })
                        }
                    ) { Text("跳过此版本") }
                    // 关闭 = 仅本次
                    TextButton(enabled = !downloading, onClick = { updHidden = true }) { Text("关闭") }
                }
            }
        )
    }

    crashText?.let { text ->
        AlertDialog(
            onDismissRequest = { CrashLog.clear(appContext); crashText = null },
            title = { Text("上次运行异常退出") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("复制下面的信息发给作者可帮忙定位；关闭后不再提示。", fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(text.take(6000), fontSize = 11.sp)
                }
            },
            confirmButton = {
                TextButton({
                    val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("dndtimetable crash", text))
                    CrashLog.clear(appContext); crashText = null
                }) { Text("复制并关闭") }
            },
            dismissButton = { TextButton({ CrashLog.clear(appContext); crashText = null }) { Text("关闭") } }
        )
    }
}

/** 悬浮底部导航：胶囊 + 项目同款 14dp 圆角方形选中块（覆盖图标与文字）。 */
@Composable
private fun FloatingNavBar(selected: Screen, onSelect: (Screen) -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth().height(58.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp,
        shadowElevation = 8.dp
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val itemWidth = maxWidth / TopTabs.size
            val selectedIndex = TopTabs.indexOf(selected).coerceAtLeast(0)
            // 选中块单实例：切换 tab 时平滑滑到目标区间（底栏滑动切页也跟着滑）
            val indicatorOffset by animateDpAsState(
                targetValue = itemWidth * selectedIndex,
                animationSpec = tween(260, easing = FastOutSlowInEasing),
                label = "navIndicator"
            )
            // 四边留白一致（各 4dp）：选中块略小于胶囊，且不贴左/右/上/下任何一边
            Box(
                Modifier.offset(x = indicatorOffset)
                    .width(itemWidth)
                    .fillMaxHeight()
                    .padding(4.dp)
                    .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(14.dp))
            )
            val latest = rememberUpdatedState(selected)
            Row(
                Modifier.fillMaxSize().pointerInput(itemWidth) {
                    // 底栏横向滑动切页：手指在哪个 tab 区间就切到哪个
                    detectHorizontalDragGestures(
                        onDragStart = {},
                        onDragEnd = {}
                    ) { change, _ ->
                        val idx = (change.position.x / itemWidth.toPx()).toInt()
                            .coerceIn(0, TopTabs.lastIndex)
                        val target = TopTabs[idx]
                        if (target != latest.value) onSelect(target)
                    }
                },
                verticalAlignment = Alignment.CenterVertically
            ) {
                TopTabs.forEach { tab ->
                    val sel = tab == selected
                    Box(
                        Modifier.weight(1f).fillMaxHeight().clickable { onSelect(tab) },
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                tabIcon(tab), contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = if (sel) MaterialTheme.colorScheme.onSecondaryContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                tabLabel(tab), fontSize = 10.sp,
                                color = if (sel) MaterialTheme.colorScheme.onSecondaryContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun tabLabel(tab: Screen): String = when (tab) {
    Screen.Homework -> "作业"
    Screen.Home -> "首页"
    Screen.Courses -> "课表"
    else -> "设置"
}

private fun tabIcon(tab: Screen): ImageVector = when (tab) {
    Screen.Homework -> Icons.AutoMirrored.Rounded.Assignment
    Screen.Home -> Icons.Rounded.Home
    Screen.Courses -> Icons.Rounded.DateRange
    else -> Icons.Rounded.Settings
}