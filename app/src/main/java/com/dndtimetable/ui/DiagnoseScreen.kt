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
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.MultiChoiceSegmentedButtonRow
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------------- 运行自检 ----------------
/**
 * 排障页：权限/调度状态一眼可见，媒体能力与模拟上下课可现场验证——
 * 面向「静音没生效，不知道卡在哪一步」的用户（不必进开发者模式）。
 */
@Composable
fun DiagnoseScreen(vm: MainViewModel, onBack: () -> Unit) {
    val home by vm.homeStatus.collectAsState()
    val schedulingEnabled by vm.schedulingEnabled.collectAsState()
    val semester by vm.semester.collectAsState()
    val context = LocalContext.current
    var mediaResult by remember { mutableStateOf<String?>(null) }
    // 调试日志（AppLog）：档位持久化在 AppLog 自身，这里只做 UI 状态
    var logLevel by remember { mutableStateOf(AppLog.level) }
    var logSize by remember { mutableStateOf(AppLog.sizeBytes()) }
    var logMsg by remember { mutableStateOf<String?>(null) }
    // MIME 必须与 .md 匹配：text/plain 会被文件选择器强制补 ".txt"（出现 .md.txt 双后缀）
    val logLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) vm.exportLog(uri) { logMsg = it; logSize = AppLog.sizeBytes() }
    }
    // 精简摘要：操作/异常逐条保留，高频系统日志按天聚合（体积约 1/8），与完整日志各自独立导出
    val logDigestLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) vm.exportDigestLog(uri) { logMsg = it; logSize = AppLog.sizeBytes() }
    }
    val exactNeeded = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val exactGranted = AlarmScheduler.canScheduleExact(context)
    val notifNeeded = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val notifGranted = !notifNeeded ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    val family = detectRomFamily()
    // 日历权限是运行时权限（系统弹窗）：请求结果写日志，与其他授权路径一起收集
    val calPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        AppLog.a("日历权限请求结果 $r")
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AppHeader("运行自检", onBack)
        Text("静音没生效时按顺序检查：权限 → 调度 → 手机实测。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // 权限自检：每项无论是否已授权都可点，直达本 ROM 的权限页——跳转路径写入日志，
        // 用于收集不同机型「授权入口在哪、走哪条 Intent、通不通」
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("权限自检", fontWeight = FontWeight.SemiBold)
            Text(
                "点任意一项直达本 ROM 的对应设置页（已授权也可点，用于验证路径）；跳转与授权结果都会写入日志。",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "后台保活无法程序化检测：${family.keepAliveHint}",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            ProbeRow("通知使用权", home.dndGranted) { openDndSettings(context) }
            if (exactNeeded) ProbeRow("精确闹钟", exactGranted) { requestExactAlarm(context) }
            if (notifNeeded) ProbeRow("通知权限", notifGranted) { openAppNotificationSettings(context) }
            ProbeRow("日历权限（导入系统日历用）", CalendarImport.hasPermission(context)) {
                if (CalendarImport.hasPermission(context)) AppLog.a("日历权限 已授予，无需请求")
                else calPermLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
            }
            ProbeRow("桌面快捷方式（固定小组件）", null) { openWidgetPermSettings(context) }
            ProbeRow("自启动 / 后台保活", null) { openAutoStartSettings(context) }
            ProbeRow("省电白名单", null) { openBatterySettings(context) }
        } }
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("调度状态", fontWeight = FontWeight.SemiBold)
            // 有效值 = 开关 && 已授权（未授权等效关闭），并区分原因方便排障
            val active = schedulingEnabled && home.dndGranted
            Text(
                when {
                    active -> "总开关：已开启"
                    !schedulingEnabled -> "总开关：已关闭（不会自动静音）"
                    else -> "总开关：未授通知使用权（等效关闭），去上面第 1 步授权"
                },
                fontSize = 13.sp,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
            Text("下次事件：${home.nextText ?: "—"}", fontSize = 13.sp)
            val sem = semester
            if (sem != null) {
                val w = ScheduleEngine.weekNumber(sem, DevClock.today())
                Text("学期：第 ${if (w > 0) w else "—"} 周 / 共 ${sem.totalWeeks} 周", fontSize = 13.sp)
            } else {
                Text("尚未设置学期", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
            }
        } }
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("手机实测", fontWeight = FontWeight.SemiBold)
            Text("「模拟上课」会按「设置 → 免打扰方式」立刻静音这台手机；点「结束模拟」恢复。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ vm.devStartCurrent() }, Modifier.weight(1f)) { Text("模拟上课") }
                OutlinedButton({ vm.endSessionNow() }, Modifier.weight(1f)) { Text("结束模拟") }
            }
            OutlinedButton({ vm.devMediaSelfCheck { mediaResult = it } }, Modifier.fillMaxWidth()) { Text("媒体屏蔽自检") }
        } }
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("调试日志", fontWeight = FontWeight.SemiBold)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(false to "关闭", true to "开启").forEachIndexed { i, (on, label) ->
                    SegmentedButton(
                        selected = (logLevel != AppLog.Level.OFF) == on,
                        onClick = {
                            val lv = if (on) AppLog.Level.ALL else AppLog.Level.OFF
                            logLevel = lv; AppLog.setLevel(context, lv)
                        },
                        shape = segItemShape(index = i, count = 2)
                    ) { Text(label, fontSize = 12.sp) }
                }
            }
            Text(
                if (logSize == 0L) "暂无日志" else "日志文件：${logSize / 1024} KB",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({
                    if (AppLog.sizeBytes() == 0L) logMsg = "暂无日志"
                    else logLauncher.launch("dndtimetable日志_${DevClock.fileStamp()}.md")
                }, Modifier.weight(1f)) { Text("导出完整日志") }
                OutlinedButton({
                    if (AppLog.sizeBytes() == 0L) logMsg = "暂无日志"
                    else logDigestLauncher.launch("dndtimetable日志摘要_${DevClock.fileStamp()}.md")
                }, Modifier.weight(1f)) { Text("导出精简摘要") }
            }
            Text(
                "精简摘要会把同类系统日志按天聚合（保留次数与首末时间），操作/异常照原样保留；" +
                    "需要精确时间点或发给开发者深挖时请导出完整日志。",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({
                    AppLog.clear(); logSize = 0; logMsg = "日志已清空"
                }, Modifier.weight(1f)) { Text("清空日志") }
            }
            logMsg?.let {
                Text(it, fontSize = 12.sp, color = if (it.startsWith("日志已")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
        } }
    }
    mediaResult?.let {
        AlertDialog(
            onDismissRequest = { mediaResult = null },
            title = { Text("媒体屏蔽自检结果") },
            text = { Text(it, fontSize = 12.sp) },
            confirmButton = { TextButton({ mediaResult = null }) { Text("知道了") } }
        )
    }
}

/**
 * 权限自检行：整行可点（已授权也可点——用于反复验证/收集本 ROM 的权限页路径，跳转记入日志）。
 * granted=null 表示系统无法检测（如保活类设置），只提供入口不显示状态。
 */
@Composable
private fun ProbeRow(title: String, granted: Boolean?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, Modifier.weight(1f), fontSize = 14.sp)
        if (granted != null) Text(
            if (granted) "已开启" else "未开启",
            fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
        )
        Text(" ›", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

