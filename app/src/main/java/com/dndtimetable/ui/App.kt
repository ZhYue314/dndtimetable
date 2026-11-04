@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.dndtimetable.ui

import com.dndtimetable.system.AppLog

import android.Manifest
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
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.dndtimetable.MainActivity
import com.dndtimetable.data.db.Course
import com.dndtimetable.data.db.Semester
import com.dndtimetable.data.db.WeekType
import com.dndtimetable.di.AppGraph
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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
internal val TopTabs: List<Screen> = listOf(Screen.Homework, Screen.Home, Screen.Courses, Screen.Settings)

// 四种转场规格预建为常量：原先每次转场都在 transitionSpec 里 new 6 个 tween + 4 个 slide，转场期间新旧两屏同时组合。
private val TRANS_TOP_FORWARD: ContentTransform =
    (slideInHorizontally(tween(280)) { w -> w } + fadeIn(tween(180))) togetherWith
        (slideOutHorizontally(tween(280)) { w -> -w / 3 } + fadeOut(tween(160)))

private val TRANS_TOP_BACK: ContentTransform =
    (slideInHorizontally(tween(280)) { w -> -w } + fadeIn(tween(180))) togetherWith
        (slideOutHorizontally(tween(280)) { w -> w / 3 } + fadeOut(tween(160)))

private val TRANS_PUSH: ContentTransform =
    (slideInHorizontally(tween(260)) { w -> -w / 4 } + fadeIn(tween(180))) togetherWith
        (slideOutHorizontally(tween(260)) { w -> w } + fadeOut(tween(160)))

private val TRANS_POP: ContentTransform =
    (slideInHorizontally(tween(260)) { w -> w } + fadeIn(tween(180))) togetherWith
        (slideOutHorizontally(tween(260)) { w -> -w / 4 } + fadeOut(tween(160)))

/**
 * 页面转场：
 * - 顶级页之间：按左右顺序横向滑入/滑出（左一页/右一页）；
 * - 进子页：从右侧推入；子页返回：从左侧轻入、旧页向右退出。
 */
private fun screenTransition(initial: Screen, target: Screen): ContentTransform {
    val i = TopTabs.indexOf(initial)
    val j = TopTabs.indexOf(target)
    return when {
        i >= 0 && j >= 0 -> if (j > i) TRANS_TOP_FORWARD else TRANS_TOP_BACK
        i < 0 && j >= 0 -> TRANS_PUSH
        else -> TRANS_POP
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
        // Android 8+ 需要用户为本应用开启「安装未知应用」；缺失时安装器会静默失败。
        // 这里先检测并引导到设置页（返回后再点一次安装即可），避免用户以为「点了没反应」。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            com.dndtimetable.system.AppLog.w("dndtimetable", "更新安装：未允许安装未知应用，跳转设置")
            android.widget.Toast.makeText(context, "请允许「安装未知应用」后重试", android.widget.Toast.LENGTH_LONG).show()
            runCatching {
                context.startActivity(
                    Intent(
                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        android.net.Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
    }.onFailure {
        com.dndtimetable.system.AppLog.w("dndtimetable", "拉起安装器失败：${it.javaClass.simpleName} ${it.message}")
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

    // 更新弹窗 / 崩溃弹窗：各自独立 composable（状态与 collect 都在 AppDialogs 内，App() 顶层不读取更新状态）
    AppUpdateDialogs(vm, guideSeen)
    AppCrashDialog()
}