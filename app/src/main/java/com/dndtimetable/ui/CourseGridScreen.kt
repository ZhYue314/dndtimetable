@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package com.dndtimetable.ui

import com.dndtimetable.system.AppLog

import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dndtimetable.data.db.Course
import com.dndtimetable.data.db.DndPolicy
import com.dndtimetable.data.db.WeekType
import com.dndtimetable.data.prefs.Period
import com.dndtimetable.data.prefs.PeriodTable
import com.dndtimetable.data.prefs.DndConfig
import com.dndtimetable.data.prefs.DndConfigCode
import com.dndtimetable.domain.DemoNames
import com.dndtimetable.domain.ScheduleEngine
import com.dndtimetable.domain.courseTimeText
import com.dndtimetable.importx.XlsxImporter
import com.dndtimetable.system.DevClock
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.launch

// ---------------- 课表（周网格） ----------------

@Composable
fun CourseGridScreen(
    vm: MainViewModel,
    onAdd: (Course?) -> Unit,
    onEdit: (Course) -> Unit,
    onSemesterSettings: () -> Unit,
    onWebImport: () -> Unit,
    pendingAddMenu: Boolean = false,
    onAddMenuConsumed: () -> Unit = {},
    /** 使用帮助第四页带来的待执行添加方式（manual/text/excel/web/ai），消费后置 null。 */
    pendingAddAction: String? = null,
    onAddActionConsumed: () -> Unit = {},
    sharedFile: Uri? = null,
    sharedText: String? = null,
    sharedImage: Boolean = false,
    onSharedConsumed: () -> Unit = {}
) {
    val courses by vm.courses.collectAsState()
    val semester by vm.semester.collectAsState()
    val periods by vm.periods.collectAsState()
    val dndRules by vm.dndRules.collectAsState()
    val specials by vm.specials.collectAsState()
    val weekendDnd by vm.weekendDnd.collectAsState()
    val demoNames by vm.demoNames.collectAsState()
    val context = LocalContext.current
    var importMsg by remember { mutableStateOf<String?>(null) }
    var showAddMenu by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }   // 导入前设置对话框（名称 + 覆盖/新建）
    var showImportText by remember { mutableStateOf(false) }   // 粘贴文字导入对话框（AI 生成 / 同学分享）
    var showAiPrompt by remember { mutableStateOf(false) }   // AI 提示词对话框
    var importOk by remember { mutableStateOf(false) }   // 本次导入是否成功：成功后关闭对话框回课表，取消则回「添加内容」菜单
    var importName by remember { mutableStateOf("") }
    var importIntoNew by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<Pair<String, Boolean>?>(null) }   // 待选文件时的 (名称, 是否新建)
    var sharedPendingUri by remember { mutableStateOf<Uri?>(null) }   // 分享进来待导入的文件
    var pendingFile by remember { mutableStateOf<Triple<Uri, String, Boolean>?>(null) }   // 待预览的文件 (uri, 名称, 是否新建)
    var filePreview by remember { mutableStateOf<XlsxImporter.Result?>(null) }
    var filePreviewErr by remember { mutableStateOf<String?>(null) }
    var initialText by remember { mutableStateOf("") }   // 分享进来的文字（预填导入框）
    var selected by remember { mutableStateOf<Course?>(null) }
    var selectedDate by remember { mutableStateOf<LocalDate?>(null) }   // 点开格子那一周的日期（「今日」= 那节课的那天）
    var dndTarget by remember { mutableStateOf<Course?>(null) }   // 正在设置免打扰的课程
    var dndDate by remember { mutableStateOf<LocalDate?>(null) }
    var emptySel by remember { mutableStateOf<Pair<Int, Int>?>(null) }   // 空位弹层 (weekday, startPeriod)
    var pasteAt by remember { mutableStateOf<Pair<Int, Int>?>(null) }   // 待粘贴的空位 (weekday, startPeriod)
    var deleting by remember { mutableStateOf<Course?>(null) }   // 待删除的课程（先问删哪些周）
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        val pending = pendingImport
        pendingImport = null
        if (uri != null && pending != null) {
            pendingFile = Triple(uri, pending.first, pending.second)
            filePreview = null
            filePreviewErr = null
            vm.previewFileImport(context, uri) { res, err -> filePreview = res; filePreviewErr = err }
        }
    }

    // 「添加内容」的五个动作：添加菜单与使用帮助第四页卡片共用同一入口
    fun doAddAction(action: String) {
        when (action) {
            "manual" -> onAdd(null)
            "text" -> showImportText = true
            "excel" -> {
                importName = ""
                importIntoNew = true   // 默认新建课表（避免误覆盖）
                vm.nextDefaultScheduleName { importName = it }
                showImport = true
            }
            "web" -> onWebImport()
            "ai" -> showAiPrompt = true
        }
    }

    // 使用帮助第四页点卡片：跳转过来后直接打开对应添加方式
    LaunchedEffect(pendingAddAction) {
        val action = pendingAddAction ?: return@LaunchedEffect
        AppLog.a("使用帮助 → 选择添加方式 $action")
        doAddAction(action)
        onAddActionConsumed()
    }

    // 设置页「我的课表 → 添加」跳过来：自动弹「添加内容」菜单（完整选项）
    LaunchedEffect(pendingAddMenu) {
        if (pendingAddMenu) { AppLog.a("打开 添加内容菜单(入口引导)"); showAddMenu = true; onAddMenuConsumed() }
    }

    // 分享进入：文件 → 导入前设置；文字 → 文字导入；图片 → 引导走 AI
    LaunchedEffect(sharedFile) {
        val f = sharedFile ?: return@LaunchedEffect
        importName = ""
        importIntoNew = true
        vm.nextDefaultScheduleName { importName = it }
        sharedPendingUri = f
        showImport = true
        onSharedConsumed()
    }
    LaunchedEffect(sharedText) {
        val t = sharedText ?: return@LaunchedEffect
        initialText = t
        showImportText = true
        onSharedConsumed()
    }
    LaunchedEffect(sharedImage) {
        if (!sharedImage) return@LaunchedEffect
        android.widget.Toast.makeText(context, "图片先发给大模型转成文字，再用「文字导入课表」粘贴", android.widget.Toast.LENGTH_LONG).show()
        showAiPrompt = true
        onSharedConsumed()
    }
    val colorMap = remember(courses) { assignColors(courses.filter { it.enabled }) }
    fun colorOf(c: Course): Color = colorMap[c.name] ?: palette[Math.floorMod(c.name.hashCode(), palette.size)]

    // 当前周 + 左右滑动查看其它周（限制在学期周范围内，第1周不能再往前翻）
    val baseWeek = if (semester != null) ScheduleEngine.weekNumber(semester!!, DevClock.today()) else 0
    val maxWeek = semester?.totalWeeks ?: 0
    var weekOffset by remember { mutableStateOf(0) }
    fun clampWeek(off: Int): Int =
        if (semester == null) 0 else off.coerceIn(1 - baseWeek, maxOf(1 - baseWeek, maxWeek - baseWeek))
    val week = baseWeek + weekOffset
    LaunchedEffect(week) { emptySel = null }

    // 课表页滚动层级（自上而下分层）：整页上滑 → 一层标题工具条滚出 → 二层日期表头到顶吸顶 → 课程网格在表头下单独滚动；
    // 向下滑反向：课程网格先下滑，日期表头 / 标题栏再被拉回来。
    // 网格显示回退到前前版本：行高按一屏铺满到屏幕底部（1~10 节），内容从胶囊下方经过、胶囊四周可见课表，
    // 不再强制一屏显示完全 10 节（第 9、10 节在胶囊后面，上滑 / 网格滚动可看全）。
    val today = DevClock.today()
    val density = LocalDensity.current
    val fontScale = LocalDensity.current.fontScale
    val minRowH = (44.dp * fontScale).coerceAtMost(72.dp)
    // 标题工具条 / 日期表头实测高度：用于算网格行高（一屏铺满）和底部滚动留白（标题能整块滚出）
    var titleBlockH by remember { mutableStateOf(57.dp) }
    var dayHeaderH by remember { mutableStateOf(48.dp) }
    // 周切换横滑只放在日期表头 + 课程网格上：标题/工具条区域留给顶层页面左右滑切页。
    // key 带上学期 id/baseWeek：原先 pointerInput(Unit) 会把首次组合时的 baseWeek/maxWeek 冻结在闭包里，
    // 新建/切换学期后滑动边界仍是旧值（可能翻出学期范围或第 1 周还能继续往前翻）。
    val weekSwipeMod = Modifier.pointerInput(semester?.id, baseWeek) {
        var accum = 0f
        detectHorizontalDragGestures(
            onDragStart = { accum = 0f },
            onDragEnd = {
                val from = weekOffset
                when {
                    accum < -100f -> weekOffset = clampWeek(weekOffset + 1)   // 左滑 → 下一周
                    accum > 100f -> weekOffset = clampWeek(weekOffset - 1)    // 右滑 → 上一周
                }
                if (weekOffset != from) {
                    AppLog.a("课表滑动切换周 第${baseWeek + from}周 → 第${baseWeek + weekOffset}周")
                }
            }
        ) { change, amount -> change.consume(); accum += amount }
    }
    // 当前周表头日期 + 休/班角标（与引擎同款判定，与首页/小组件口径一致）。
    // remember：任何弹窗/选中态变化导致的重组都不再重算 7 天日期与假期判定。
    val headerDates = remember(semester, week) {
        semester?.let { sm ->
            // 与周次同一锚点（第 N 周 = 该周周一..周日）：表头日期不会与星期列/课程错位
            val ws = ScheduleEngine.weekAnchor(sm).plusDays(((week - 1) * 7).toLong())
            List(7) { ws.plusDays(it.toLong()) }
        }
    }
    val headerMarks = remember(headerDates, specials) {
        headerDates?.map { d ->
            val ep = d.toEpochDay()
            when {
                ScheduleEngine.isHoliday(specials, ep) -> "休"
                ScheduleEngine.makeupFor(specials, ep) != null -> "班"
                else -> null
            }
        }
    }
    // 标题副标题（含 ICU 星期名）：remember 掉每次重组的 ICU 调用
    val headerSubtitle = remember(today) {
        "${today.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.CHINA)} $today · 左右滑动切换周"
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val pageHeight = maxHeight
        // 「前前版本」行高：一屏可用高度 / 一屏节次数——1~10 节铺满到屏幕底部，低于可读下限回落下限；
        // 11+ 节按 10 节行高继续往下排，靠整页 LazyColumn 滚动查看
        val rowsAreaH = (pageHeight - titleBlockH - dayHeaderH).coerceAtLeast(0.dp)
        val rowH = (rowsAreaH / minOf(periods.size, 10).coerceAtLeast(1)).coerceIn(minRowH, 96.dp)
        // 学期数据异步加载（null→有值会使 week 0→1），加载完成前不启用切换动画，避免首次进入闪一次侧滑
        val gridContent: @Composable (Int) -> Unit = { wk ->
            // remember：原先这段在每次重组时全量重算（7×gridDayCourses + 每课每节扫 dndRules），
            // 打开任一弹窗/点选课程/周切换动画期间都会白算一遍。
            val dates = remember(semester, wk) {
                semester?.let { sm ->
                    val ws = ScheduleEngine.weekAnchor(sm).plusDays(((wk - 1) * 7).toLong())
                    List(7) { ws.plusDays(it.toLong()) }
                }
            }
            // 按「日期」取课（网格=模板视图，放假日照常显示当天名义课）：
            // 调休日=顶上来那天的课（如 9/20 显示 10/6 的课），并记下每门课显示在第几列
            // ——调休课要画在当天那一列，而不是它原本的星期列。
            val showCourses: List<Pair<Course, Int>> = remember(dates, semester, courses, specials) {
                if (dates == null) {
                    courses.filter { it.enabled }.map { it to it.weekday }
                } else {
                    dates.flatMap { d ->
                        ScheduleEngine.gridDayCourses(semester, courses, specials, d)
                            .map { it to d.dayOfWeek.value }
                    }
                }
            }
            // 本格那天整门都不自动免打扰的课：格子上标「不静音」（日期取显示列那一天，调休日按当天判定）
            // M93：按「最终状态」判定——学期整体关闭的课，若某天/某周被单独打开过，就照常显示为要静音。
            val mutedIds = remember(showCourses, dates, dndRules, weekendDnd, specials, today) {
                showCourses.filter { (c, col) ->
                    val day = dates?.getOrNull(col - 1) ?: today
                    // 周末默认不自动免打扰 → 同样标「不静音」，让显示与排程一致（补课/调休日不算周末）
                    if (!ScheduleEngine.dndAppliesOn(specials, day, weekendDnd)) return@filter true
                    val ep = day.toEpochDay()
                    (c.startPeriod..c.endPeriod).none { ScheduleEngine.dndActive(c, dndRules, ep, it) }
                }.map { it.first.id }.toSet()
            }
            WeekGridBody(
                periods, showCourses, { colorOf(it) },
                rowH = rowH,
                onTap = { c, col ->
                    selected = c
                    // 「今日」= 点开的那一周里这节课的那天（不是日历今天；调休课即补课当天）
                    selectedDate = dates?.getOrNull(col - 1)
                },
                modifier = weekSwipeMod,
                demo = demoNames,
                emptySel = emptySel, copied = clipboardCourse,
                muted = mutedIds,
                onCellTap = { dow, p -> emptySel = if (emptySel == dow to p) null else dow to p },
                onAddAt = { dow, p ->
                    emptySel = null
                    // 默认套一个大节（两小节）：点奇数节 → n..n+1；点偶数节 → n-1..n；末节落单则向前收
                    val s = if (p % 2 == 0 || p == periods.size) (p - 1).coerceAtLeast(1) else p
                    val e = if (p % 2 == 0) p else (p + 1).coerceAtMost(periods.size)
                    onAdd(Course(id = 0, name = "", weekday = dow, startPeriod = s, endPeriod = e, startWeek = 1, endWeek = 16, weekType = WeekType.ALL, teacher = null, location = null, enabled = true))
                },
                onPasteAt = { dow, p ->
                    // 粘贴前先问贴到哪些周（此前是直接按来源课自己的周范围复制）
                    if (clipboardCourse != null) pasteAt = dow to p
                    emptySel = null
                }
            )
        }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
            // 一层：标题工具条（整页上滑时滚出）
            item(key = "title") {
                Column(
                    Modifier.fillMaxWidth()
                        .onSizeChanged { titleBlockH = with(density) { it.height.toDp() } }
                        .padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    // 标题与日期并成一块（图标行高内）：原先分成两行 + 行距，白占 ~30dp，课表区让不出来
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("第${if (week > 0) week else "—"}周", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text(
                                headerSubtitle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        IconButton(onClick = { AppLog.a("打开 添加内容菜单"); showAddMenu = true }) { Icon(Icons.Rounded.Add, contentDescription = null) }
                        IconButton(onClick = onSemesterSettings) { Icon(Icons.Rounded.Settings, contentDescription = null) }
                    }
                    importMsg?.let { Text(it, fontSize = 13.sp, color = if (it.startsWith("导入成功")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
                }
            }
            // 二层：日期表头（到顶吸顶，课程网格从它下方滚过）
            stickyHeader(key = "dayHeader") {
                WeekGridHeader(
                    dates = headerDates,
                    marks = headerMarks ?: emptyList(),
                    today = today,
                    modifier = Modifier
                        .onSizeChanged { dayHeaderH = with(density) { it.height.toDp() } }
                        .then(weekSwipeMod)
                )
            }
            // 三层：课程网格（吸顶表头下单独滚动）
            item(key = "weekGrid") {
                if (semester == null) {
                    gridContent(0)
                } else {
                    AnimatedContent(
                        targetState = week,
                        transitionSpec = {
                            val fwd = targetState > initialState
                            (slideInHorizontally { if (fwd) it else -it } togetherWith slideOutHorizontally { if (fwd) -it else it })
                        },
                        label = "weekGrid",
                        modifier = Modifier.fillMaxWidth()
                    ) { wk -> gridContent(wk) }
                }
            }
            // 底部滚动留白：标题工具条能整块滚出 + 表头到顶后课程网格还能单独再滑一段（末节能滑出胶囊）
            item(key = "scrollPad") {
                Spacer(Modifier.height(titleBlockH + 84.dp))
            }
        }
    }

    if (showAddMenu) {
        AddContentDialog(
            onDismiss = { showAddMenu = false },
            onManual = { AppLog.a("添加内容 → 手动添加课程"); doAddAction("manual") },
            onTextImport = { AppLog.a("添加内容 → 文字导入课表"); doAddAction("text") },
            onExcelImport = { AppLog.a("添加内容 → 文件导入课表"); doAddAction("excel") },
            onWebImport = { AppLog.a("添加内容 → 教务网页导入"); doAddAction("web") },
            onAiPrompt = { AppLog.a("添加内容 → AI 生成课表"); doAddAction("ai") }
        )
    }

    // AI 生成课表：文字版 / Excel 版（复制提示词、保存模板、去导入）
    if (showAiPrompt) {
        AiPromptDialog(
            onClose = { showAiPrompt = false; showAddMenu = true },
            onTextImport = { showAiPrompt = false; showImportText = true },
            onExcelImport = {
                showAiPrompt = false
                importName = ""
                importIntoNew = true
                vm.nextDefaultScheduleName { importName = it }
                showImport = true
            }
        )
    }

    // 文字导入：粘贴 AI 生成的标准格式 → 实时解析预览 → 设置名称 + 覆盖/新建
    if (showImportText) {
        ImportTextDialog(
            vm,
            maxPeriod = periods.size,
            initialText = initialText,
            onDismiss = { showImportText = false; initialText = ""; if (!importOk) showAddMenu = true; importOk = false },
            onResult = { importMsg = it; importOk = it?.startsWith("导入成功") == true }
        )
    }

    // 导入前设置：课表名称 + 覆盖当前课表 / 新建课表
    if (showImport) {
        AlertDialog(
            onDismissRequest = { showImport = false; showAddMenu = true },
            title = { Text("导入课表") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("先给课表设置名称", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(value = importName, onValueChange = { importName = it }, label = { Text("课表名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text("导入方式", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = !importIntoNew, onClick = { importIntoNew = false })
                        Column(Modifier.weight(1f)) {
                            Text("覆盖当前课表", fontWeight = FontWeight.Medium)
                            Text("「${semester?.name ?: "我的课表"}」的 ${courses.size} 门课将被清空，名称用上面输入的", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = importIntoNew, onClick = { importIntoNew = true })
                        Column(Modifier.weight(1f)) {
                            Text("新建课表", fontWeight = FontWeight.Medium)
                            Text("导入到新课表并自动切换，当前课表保持不变", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text(
                        if (sharedPendingUri != null) "将导入分享进来的文件。" else "下一步选择 .xls/.xlsx/.csv 文件（教务系统导出或大模型生成均可）。",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = importName.isNotBlank(),
                    onClick = {
                        val su = sharedPendingUri
                        if (su != null) {
                            showImport = false
                            pendingFile = Triple(su, importName.trim(), importIntoNew)
                            filePreview = null
                            filePreviewErr = null
                            vm.previewFileImport(context, su) { res, err -> filePreview = res; filePreviewErr = err }
                            sharedPendingUri = null
                        } else {
                            pendingImport = importName.trim() to importIntoNew
                            showImport = false
                            importLauncher.launch("*/*")
                        }
                    }
                ) { Text(if (sharedPendingUri != null) "导入" else "选择文件") }
            },
            dismissButton = { TextButton({ showImport = false; sharedPendingUri = null; showAddMenu = true }) { Text("取消") } }
        )
    }

    // 文件解析预览：确认门数/诊断后再写库（覆盖当前课表尤其需要）
    if (pendingFile != null && (filePreview != null || filePreviewErr != null)) {
        val res = filePreview
        AlertDialog(
            onDismissRequest = { pendingFile = null; filePreview = null; filePreviewErr = null },
            title = { Text("解析预览") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (filePreviewErr != null) {
                        Text(filePreviewErr!!, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    } else if (res != null) {
                        Text(
                            "共 ${res.courses.size} 门课" + if (res.notes.isEmpty()) "" else " + ${res.notes.size} 条无课表课程",
                            fontWeight = FontWeight.SemiBold
                        )
                        res.warnings.forEach { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                        if (res.courses.isEmpty()) {
                            Text("没有解析出课程，请换文件或改用「文字导入课表」。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            Text("免打扰时间按「节次时间表」换算，导入后请核对上课时间。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(4.dp))
                        res.courses.take(8).forEach { c ->
                            val wt = when (c.weekType) { WeekType.ODD -> "单"; WeekType.EVEN -> "双"; else -> "" }
                            Text(
                                "周${"一二三四五六日".getOrElse(c.weekday - 1) { '?' }} 第${c.startPeriod}-${c.endPeriod}节 " +
                                    "${c.name} ${c.startWeek}-${c.endWeek}周$wt",
                                fontSize = 12.sp
                            )
                        }
                        if (res.courses.size > 8) {
                            Text("…（其余 ${res.courses.size - 8} 门）", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = res != null && res.courses.isNotEmpty(),
                    onClick = {
                        val f = pendingFile
                        val r = res
                        if (f != null && r != null && r.courses.isNotEmpty()) {
                            pendingFile = null
                            filePreview = null
                            vm.commitFileImport(r, f.second, f.third) { msg -> importMsg = msg }
                        }
                    }
                ) { Text("导入") }
            },
            dismissButton = { TextButton({ pendingFile = null; filePreview = null; filePreviewErr = null }) { Text("取消") } }
        )
    }

    selected?.let { c ->
        ModalBottomSheet(onDismissRequest = { selected = null }, sheetState = rememberModalBottomSheetState()) {
            CourseDetailSheet(c, periods, demo = demoNames,
                // 演示模式下禁止进编辑页：编辑页显示/保存的是真实字段，避免把演示名或真实名写混
                onEdit = {
                    if (demoNames != null) {
                        android.widget.Toast.makeText(context, "演示模式下不可编辑课程，请先在开发者选项中关闭演示模式", android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        onEdit(c)
                    }
                },
                onDelete = { deleting = c; selected = null },
                onCopy = { clipboardCourse = c; selected = null },
                onDnd = { dndTarget = c; dndDate = selectedDate; selected = null })
        }
    }

    // 单门课的自动免打扰设置：学期 / 星期 / 今日三级
    dndTarget?.let { c ->
        CourseDndDialog(
            vm, c, semester, periods, dndDate,
            demo = demoNames,
            onClose = { dndTarget = null }
        )
    }

    // 粘贴课程：先问贴到哪些周（仅当周 / 指定周数 / 整个学期），再复制来源课
    val pasteSrc = clipboardCourse
    val pa = pasteAt
    if (pasteSrc != null && pa != null) {
        PasteCourseDialog(
            src = pasteSrc, weekday = pa.first, startPeriod = pa.second,
            curWeek = week, maxPeriod = periods.size, totalWeeks = semester?.totalWeeks ?: 0,
            demo = demoNames,
            onDismiss = { pasteAt = null },
            onPaste = { sw, ew, wt ->
                val end = (pa.second + (pasteSrc.endPeriod - pasteSrc.startPeriod)).coerceAtMost(periods.size)
                vm.addCourse(pasteSrc.copy(id = 0, weekday = pa.first, startPeriod = pa.second, endPeriod = end, startWeek = sw, endWeek = ew, weekType = wt, enabled = true))
                pasteAt = null
            }
        )
    }

    // 删除课程：同样先问删哪些周（整门 / 拆段），与粘贴的周范围选择一致
    deleting?.let { c ->
        DeleteCourseDialog(
            src = c, curWeek = week, totalWeeks = semester?.totalWeeks ?: 0,
            demo = demoNames,
            onDismiss = { deleting = null },
            onDelete = { rest ->
                when {
                    rest.isEmpty() -> vm.deleteCourse(c)                      // 整门删掉（连带清单节课免打扰规则）
                    else -> {
                        vm.updateCourse(rest[0])                             // 原地更新留下的那一段
                        rest.getOrNull(1)?.let { vm.addCourse(it) }          // 另一段新建
                    }
                }
                deleting = null
            }
        )
    }
}

private val weekGridTimeW = 38.dp   // 时间列够放「08:00」即可：窄屏把宽度让给课程格

/** 课表日期表头（月份 + 星期 + 日期 + 休/班角标）：课表页作为直顶吸顶表头使用。 */
@Composable
fun WeekGridHeader(
    dates: List<LocalDate>?,
    marks: List<String?> = emptyList(),   // 与 dates 对齐的「休/班」角标（null=普通日）
    today: LocalDate,
    modifier: Modifier = Modifier
) {
    Row(
        modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(weekGridTimeW), contentAlignment = Alignment.Center) {
            dates?.let { Text("${it[0].monthValue}月", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        dayNames.forEachIndexed { i, d ->
            val date = dates?.getOrNull(i)
            val isToday = date != null && date == today
            val mark = marks.getOrNull(i)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(d, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (isToday) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                if (date != null || mark != null) {
                    // 休/班 跟日期同一行（写在日期后面）：单独一行会把表头顶高、挤占课表区
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(top = 2.dp)
                    ) {
                        if (date != null) {
                            Box(
                                Modifier.size(24.dp)
                                    .background(if (isToday) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("${date.dayOfMonth}", fontSize = 12.sp, color = if (isToday) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (mark != null) Text(
                            mark, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                            color = if (mark == "休") MaterialTheme.colorScheme.error else Color(0xFFEF6C00),
                            modifier = Modifier.padding(start = 1.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * 课表网格内容（不含日期表头）：行高由调用方按「一屏可用高度」算好传入，网格只负责按 rowH 铺行；
 * 不再内部滚动——滚动层级由课表页 LazyColumn 统一负责（标题滚出 → 表头吸顶 → 课程网格滚动）。
 */
@Composable
fun WeekGridBody(
    // 课程 + 显示列（1..7）：通常列=课程自己的星期；调休补课日显示来源日的课时列=当天
    periods: List<Period>, courses: List<Pair<Course, Int>>, colorOf: (Course) -> Color, onTap: (Course, Int) -> Unit,
    rowH: Dp,
    modifier: Modifier = Modifier,
    emptySel: Pair<Int, Int>? = null,
    copied: Course? = null,
    /** 演示模式名称映射（null=关闭）：格子里显示的课程名/地点/教师换成演示名，真实对象仍用于点击/编辑。 */
    demo: DemoNames? = null,
    muted: Set<Long> = emptySet(),
    onCellTap: (Int, Int) -> Unit = { _, _ -> },
    onAddAt: (Int, Int) -> Unit = { _, _ -> },
    onPasteAt: (Int, Int) -> Unit = { _, _ -> }
) {
    // 机型适配：行高由调用方按一屏节次数算（下限随 fontScale 抬高，上限避免平板行高过大）
    val fontScale = LocalDensity.current.fontScale
    val totalH = rowH * periods.size
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val dayW = (maxWidth - weekGridTimeW) / 7
        // 课程名字号按格宽分档：窄屏（360dp/格 <46dp）缩小一档，宽屏放大一档，
        // 避免「格子挤、字太大」或「格子大、字太小」的机型差异；
        // 门槛刻意晚一档：同样宽度下小字号能多显示几个字（用户要求"尽量多显示课程名"）。
        val nameSize = when {
            dayW < 46.dp -> 11.sp
            dayW < 52.dp -> 12.sp
            dayW < 64.dp -> 13.sp
            else -> 14.sp
        }
        // 窄格地点用小一号：房间号（如 S50607）在整行内不被拦腰折断
        val locSize = if (dayW < 50.dp) 9.sp else 10.sp
        val density = LocalDensity.current
        val cellTap by rememberUpdatedState(onCellTap)
        // 每节起止文案（String.format）原先每节每次重组算 2 次；按 periods 记住即可。
        val periodTimeTexts = remember(periods) {
            periods.map { PeriodTable.minuteToText(it.startMin) to PeriodTable.minuteToText(it.endMin) }
        }
        Box(
            Modifier.fillMaxWidth().height(totalH)
                // key 带上 rowH/dayW/periods.size：rowH 由父级 onSizeChanged 回填，首帧后行高会变，
                // 原先 pointerInput(Unit) 冻结旧值，导致点空格子可能命中相邻节次（点错格）。
                .pointerInput(rowH, dayW, periods.size) {
                    detectTapGestures { off ->
                        val x = with(density) { off.x.toDp() }
                        val y = with(density) { off.y.toDp() }
                        val col = ((x - weekGridTimeW) / dayW).toInt()
                        val row = (y / rowH).toInt()
                        if (col in 0..6 && row in periods.indices) cellTap(col + 1, row + 1)
                    }
                }
        ) {
            // 左侧时间：节号 / 开始(加粗) / 结束 三行，行内居中。
            // 开始加深与结束区分——上一行结束(14:45)与下一行开始(14:55)字形相近，
            // 同灰度时看着像"时间叠在一起"；加节号行隔断 + 字重差异后各归各row。
            periods.forEachIndexed { i, per ->
                Column(
                    Modifier.offset(x = 0.dp, y = rowH * i).width(weekGridTimeW).height(rowH).padding(top = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val (startText, endText) = periodTimeTexts[i]
                    Text("${i + 1}", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    Text(startText, fontSize = 9.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    Text(endText, fontSize = 9.sp, color = MaterialTheme.colorScheme.outline, maxLines = 1)
                }
            }
            // 课程块（跨小节显示）：内容按块高算满——课程名优先占行，其余给「不静音/地点/教师」，
            // 放得下就分行显示、放不下合并成一行（借鉴 shiguangschedule：显式 lineHeight + 按块高定行数）。
            // 内容短时垂直居中，不留上下空档。
            courses.forEach { (c, wd) ->
                val col = wd - 1
                val rowIdx = c.startPeriod - 1
                val span = c.endPeriod - c.startPeriod + 1
                // 演示模式：格子里的文字换成演示名（地点去掉空格后半段的老规则对「演示地点N」无影响）
                val shownName = demo?.courseName(c.name) ?: c.name
                val shownTeacher = demo?.teacher(c.teacher)
                val locText = (demo?.location(c.location) ?: c.location)?.trim()?.substringBefore(' ')
                val metaItems = listOfNotNull(
                    if (c.id in muted) "不静音" else null,
                    locText,
                    shownTeacher?.trim()?.takeIf { it.isNotEmpty() }
                )
                val nameLineH = nameSize.value * fontScale * 1.3f   // 与下方 lineHeight 同系数的 dp 行高
                val metaLineH = locSize.value * fontScale * 1.4f
                val usable = rowH.value * span - 6f                 // 扣上下内边距与余量
                // 放得下 2 行课程名 + 全部信息行 → 分行细读；否则合并成一行，把高度让给课程名
                val splitMeta = metaItems.size >= 2 && usable - 2f * nameLineH >= metaItems.size * metaLineH
                val metaRows = when {
                    metaItems.isEmpty() -> emptyList()
                    splitMeta -> metaItems
                    else -> listOf(metaItems.joinToString(" "))
                }
                val nameLines = ((usable - metaRows.size * metaLineH) / nameLineH).toInt().coerceAtLeast(1)
                Box(
                    Modifier.offset(x = weekGridTimeW + dayW * col, y = rowH * rowIdx).size(dayW, rowH * span)
                        .padding(1.dp)   // 色块间 1px 间隔
                        .clip(MaterialTheme.shapes.small)
                        .background(colorOf(c).copy(alpha = 0.92f))
                        .clickable { onTap(c, wd) }.padding(horizontal = 3.dp, vertical = 2.dp)   // 横向收窄让位给课程名
                ) {
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
                        Text(
                            shownName, fontSize = nameSize, color = Color.White, fontWeight = FontWeight.SemiBold,
                            lineHeight = (nameSize.value * 1.3f).sp,
                            maxLines = nameLines,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                        metaRows.forEach { m ->
                            Text(
                                m, fontSize = locSize, color = Color.White.copy(alpha = 0.85f),
                                lineHeight = (locSize.value * 1.4f).sp,
                                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            // 空位弹层：与课表色块完全同款（整格大小、同圆角、同 1px 间隔）
            val sel = emptySel
            if (sel != null && courses.none { (c, wd) -> wd == sel.first && c.startPeriod <= sel.second && sel.second <= c.endPeriod }) {
                val col = sel.first - 1
                val rowIdx = sel.second - 1
                Box(
                    Modifier.offset(x = weekGridTimeW + dayW * col, y = rowH * rowIdx).size(dayW, rowH)
                        .padding(1.dp)
                        .background(MaterialTheme.colorScheme.primary, MaterialTheme.shapes.small)
                        .clickable { onAddAt(sel.first, sel.second) },
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(22.dp)) }
                if (copied != null) {
                    // 粘贴块放下一格；最后一行则放上一格
                    val prow = if (rowIdx + 1 < periods.size) rowIdx + 1 else rowIdx - 1
                    if (prow >= 0) {
                        Box(
                            Modifier.offset(x = weekGridTimeW + dayW * col, y = rowH * prow).size(dayW, rowH)
                                .padding(1.dp)
                                .background(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.shapes.small)
                                .clickable { onPasteAt(sel.first, sel.second) },
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Rounded.ContentCopy, null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(20.dp)) }
                    }
                }
            }
        }
    }
}

@Composable
fun CourseDetailSheet(
    c: Course, periods: List<Period>,
    demo: DemoNames? = null,
    onEdit: () -> Unit, onDelete: () -> Unit, onCopy: () -> Unit,
    onDnd: () -> Unit
) {
    val muted = c.dndPolicy == DndPolicy.OFF
    // 演示模式：详情里显示的课名/教师/地点换成演示值（回调仍用真实对象，编辑/删除不受影响）
    val shownName = demo?.courseName(c.name) ?: c.name
    val shownTeacher = demo?.teacher(c.teacher)
    val shownLocation = demo?.location(c.location)
    Column(Modifier.fillMaxWidth().padding(24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(shownName, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onCopy) { Text("复制") }
            TextButton(onDelete) { Text("删除", color = MaterialTheme.colorScheme.error) }
            TextButton(onEdit) { Text("编辑") }
        }
        HorizontalDivider()
        InfoRow(Icons.Rounded.DateRange, "第${c.startWeek}~${c.endWeek}周 · ${weekTypeNames[c.weekType]}")
        InfoRow(Icons.Rounded.NotificationsActive, "第${c.startPeriod}~${c.endPeriod}节  ${courseTimeText(c, periods)}")
        shownTeacher?.let { InfoRow(Icons.Rounded.Person, it) }
        shownLocation?.let { InfoRow(Icons.Rounded.Place, it) }
        HorizontalDivider()
        // 单门课免打扰设置：整体策略 + 本节课/本周课/本学期课三级开关
        Row(Modifier.fillMaxWidth().clickable { onDnd() }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (muted) Icons.Rounded.Notifications else Icons.Rounded.NotificationsOff,
                null, Modifier.width(30.dp),
                tint = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
            )
            Column(Modifier.weight(1f)) {
                Text("自动免打扰", fontWeight = FontWeight.Medium)
                Text(dndSummary(c), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("设置 ›", color = MaterialTheme.colorScheme.primary, fontSize = 13.sp)
        }
        Spacer(Modifier.height(12.dp))
    }
}

/** 课程详情里的免打扰状态一句话。 */
fun dndSummary(c: Course): String = when (c.dndPolicy) {
    DndPolicy.OFF -> "已关闭（本节课不上课时静音）"
    DndPolicy.CUSTOM -> "单独方式：" + DndConfigCode.label(DndConfigCode.decode(c.dndCode) ?: DndConfig())
    DndPolicy.INHERIT -> "跟随设置里的免打扰方式"
}

@Composable
fun InfoRow(icon: ImageVector, text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.width(30.dp), tint = MaterialTheme.colorScheme.primary)
        Text(text, fontSize = 15.sp)
    }
}