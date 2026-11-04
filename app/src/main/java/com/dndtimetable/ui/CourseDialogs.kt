@file:OptIn(ExperimentalMaterial3Api::class)

package com.dndtimetable.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MultiChoiceSegmentedButtonRow
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dndtimetable.data.db.Course
import com.dndtimetable.data.db.DndPolicy
import com.dndtimetable.data.db.Semester
import com.dndtimetable.data.db.WeekType
import com.dndtimetable.data.prefs.DndConfig
import com.dndtimetable.data.prefs.DndConfigCode
import com.dndtimetable.data.prefs.Period
import com.dndtimetable.data.prefs.PeriodTable
import com.dndtimetable.domain.DemoNames
import com.dndtimetable.domain.ScheduleEngine
import com.dndtimetable.importx.ImportPrompts
import com.dndtimetable.importx.TemplateExporter
import com.dndtimetable.importx.TextImporter
import com.dndtimetable.system.AppLog
import com.dndtimetable.system.DevClock
import java.time.LocalDate

/**
 * 「添加内容」弹窗（课表页「＋」与设置页「我的课表 → 添加」共用）。
 */
@Composable
fun AddContentDialog(
    onDismiss: () -> Unit,
    onManual: () -> Unit,
    onTextImport: () -> Unit,
    onExcelImport: () -> Unit,
    onWebImport: () -> Unit,
    onAiPrompt: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加内容") },
        text = { Column {
            Text("任选一种方式添加课程", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            TextButton({ onDismiss(); onManual() }) { Text("手动添加课程") }
            TextButton({ onDismiss(); onTextImport() }) { Text("文字导入课表") }
            TextButton({ onDismiss(); onExcelImport() }) { Text("Excel/CSV 导入课表") }
            TextButton({ onDismiss(); onWebImport() }) { Text("从教务网页导入") }
            TextButton({ onDismiss(); onAiPrompt() }) { Text("用 AI 生成课表") }
        } },
        confirmButton = {},
        dismissButton = { TextButton(onDismiss) { Text("取消") } }
    )
}

/**
 * 粘贴课程的周范围询问：仅当周 / 指定周数 / 整个学期。
 * 默认「仅当周」= 当前正在看的周（强制每周，避免来源课的单双周把当周藏掉）；
 * 另两种保留来源课的单双周属性。
 */
@Composable
fun PasteCourseDialog(
    src: Course, weekday: Int, startPeriod: Int, curWeek: Int, maxPeriod: Int, totalWeeks: Int,
    demo: DemoNames? = null,
    onDismiss: () -> Unit, onPaste: (Int, Int, WeekType) -> Unit
) {
    var mode by remember { mutableStateOf(if (totalWeeks >= 1) 0 else 1) }   // 0=仅当周 1=指定周数 2=整个学期
    var sw by remember { mutableStateOf(src.startWeek.toString()) }
    var ew by remember { mutableStateOf(src.endWeek.toString()) }
    var err by remember { mutableStateOf<String?>(null) }
    val endPeriod = (startPeriod + (src.endPeriod - src.startPeriod)).coerceAtMost(maxPeriod)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("粘贴课程") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "「${demo?.courseName(src.name) ?: src.name}」→ 周${ScheduleEngine.weekdayName(weekday)} 第$startPeriod~${endPeriod}节",
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
                Text("粘贴到哪些周？", fontSize = 13.sp)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(selected = mode == 0, enabled = totalWeeks >= 1, onClick = { mode = 0 }, shape = segItemShape(index = 0, count = 3)) { Text("仅当周", fontSize = 12.sp) }
                    SegmentedButton(selected = mode == 1, onClick = { mode = 1 }, shape = segItemShape(index = 1, count = 3)) { Text("指定周数", fontSize = 12.sp) }
                    SegmentedButton(selected = mode == 2, enabled = totalWeeks >= 1, onClick = { mode = 2 }, shape = segItemShape(index = 2, count = 3)) { Text("整个学期", fontSize = 12.sp) }
                }
                when (mode) {
                    0 -> Text("只在第 $curWeek 周出现。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    2 -> Text("第 1~$totalWeeks 周都出现。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = sw, onValueChange = { sw = it.filter(Char::isDigit) },
                            label = { Text("起始周") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = ew, onValueChange = { ew = it.filter(Char::isDigit) },
                            label = { Text("结束周") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                err?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when (mode) {
                    0 -> onPaste(curWeek, curWeek, WeekType.ALL)
                    2 -> onPaste(1, totalWeeks, src.weekType)
                    else -> {
                        val s = sw.toIntOrNull(); val e = ew.toIntOrNull()
                        if (s == null || e == null || s < 1 || e < s) { err = "周数无效"; return@TextButton }
                        onPaste(s, e, src.weekType)
                    }
                }
            }) { Text("粘贴") }
        },
        dismissButton = { TextButton(onDismiss) { Text("取消") } }
    )
}

/**
 * 删除课程的周范围询问：仅当周 / 指定周数 / 整个学期（与 [PasteCourseDialog] 同一套选择项）。
 * 「整个学期」= 这门课的全部周（整行删掉）；「指定周数」预填这门课自己的周范围。
 * 删掉一部分时由 [ScheduleEngine.minusWeeks] 把原课拆成前后两段，删满则整行删除；
 * 范围里没删到任何一周（周次不相交、或单双周对不上）时给红字提示，不静默什么都不做。
 */
@Composable
fun DeleteCourseDialog(
    src: Course, curWeek: Int, totalWeeks: Int,
    demo: DemoNames? = null,
    onDismiss: () -> Unit, onDelete: (List<Course>) -> Unit
) {
    var mode by remember { mutableStateOf(if (totalWeeks >= 1) 0 else 1) }   // 0=仅当周 1=指定周数 2=整个学期
    var sw by remember { mutableStateOf(src.startWeek.toString()) }
    var ew by remember { mutableStateOf(src.endWeek.toString()) }
    var err by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除课程") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "「${demo?.courseName(src.name) ?: src.name}」→ 周${ScheduleEngine.weekdayName(src.weekday)} 第${src.startPeriod}~${src.endPeriod}节 · 第${src.startWeek}~${src.endWeek}周",
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
                Text("删除哪些周？", fontSize = 13.sp)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(selected = mode == 0, enabled = totalWeeks >= 1, onClick = { mode = 0 }, shape = segItemShape(index = 0, count = 3)) { Text("仅当周", fontSize = 12.sp) }
                    SegmentedButton(selected = mode == 1, onClick = { mode = 1 }, shape = segItemShape(index = 1, count = 3)) { Text("指定周数", fontSize = 12.sp) }
                    SegmentedButton(selected = mode == 2, enabled = totalWeeks >= 1, onClick = { mode = 2 }, shape = segItemShape(index = 2, count = 3)) { Text("整个学期", fontSize = 12.sp) }
                }
                when (mode) {
                    0 -> Text("只删第 $curWeek 周这一次，前后周次保留。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    2 -> Text("这门课的第 1~$totalWeeks 周全部删除。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = sw, onValueChange = { sw = it.filter(Char::isDigit) },
                            label = { Text("起始周") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = ew, onValueChange = { ew = it.filter(Char::isDigit) },
                            label = { Text("结束周") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                err?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val (s, e) = when (mode) {
                    0 -> curWeek to curWeek
                    2 -> 1 to totalWeeks
                    else -> {
                        val a = sw.toIntOrNull() ?: -1
                        val b = ew.toIntOrNull() ?: -1
                        if (a < 1 || b < a) { err = "周数无效"; return@TextButton }
                        a to b
                    }
                }
                val rest = ScheduleEngine.minusWeeks(src, s, e)
                // 原样返回 = 一周都没删掉（周次不相交 / 单双周对不上，如调休日点到来源周的课）
                if (rest.size == 1 && rest[0] == src) { err = "第 $s~$e 周这门课没有课（周次或单双周对不上）"; return@TextButton }
                onDelete(rest)
            }) { Text("删除", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onDismiss) { Text("取消") } }
    )
}

/**
 * 单门课的自动免打扰设置（需求：每节课都能单独设置是否开启免打扰）：
 * - 学期：整门课关闭/恢复自动免打扰；
 * - 星期：逐周切换（某周不上/不需静音）；
 * - 今日：点开的那节课所在那一天（[targetDate]），按大节（两小节并一开关）切换。
 * 三级都是**抑制**语义：关掉之后该范围内不自动静音、也不发上下课通知，课表照常显示。
 */
@Composable
fun CourseDndDialog(
    vm: MainViewModel,
    courseArg: Course,
    semester: Semester?,
    periods: List<Period>,
    targetDate: LocalDate?,
    demo: DemoNames? = null,
    onClose: () -> Unit
) {
    val rules by vm.dndRules.collectAsState()
    val custom by vm.dndConfig.collectAsState()
    val allCourses by vm.courses.collectAsState()
    // 取最新的课程对象：否则改完策略后对话框仍拿旧快照，开关看起来"点了没反应"
    val course = allCourses.firstOrNull { it.id == courseArg.id } ?: courseArg
    var level by remember { mutableStateOf(0) }   // 0=学期 1=星期 2=今日
    val today = DevClock.today()
    val totalWeeks = semester?.totalWeeks ?: 0
    val curWeek = semester?.let { ScheduleEngine.weekNumber(it, today) } ?: 0

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("免打扰设置") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(demo?.courseName(course.name) ?: course.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf("学期", "星期", "今日").forEachIndexed { i, label ->
                        SegmentedButton(selected = level == i, onClick = { level = i }, shape = segItemShape(index = i, count = 3)) { Text(label, fontSize = 12.sp) }
                    }
                }
                when (level) {
                    0 -> {
                        Text("整门课是否在上课时自动免打扰。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("自动免打扰", fontSize = 14.sp)
                                Text("关闭后这门课不静音（课表与通知照常）", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(
                                checked = course.dndPolicy != DndPolicy.OFF,
                                onCheckedChange = { on ->
                                    // 打开 = 跟随全局设置；要单独指定方式就点下面的按钮
                                    vm.setCourseDndPolicy(course, if (on) DndPolicy.INHERIT else DndPolicy.OFF)
                                }
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        if (course.dndPolicy == DndPolicy.OFF) {
                            Text("关闭期间，仍可在「星期」「今日」里单独打开某一周/某一天。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("这门课单独用哪种方式（不改全局设置）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        MultiChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            val cur = DndConfigCode.decode(course.dndCode) ?: DndConfig()
                            SegmentedButton(
                                checked = course.dndPolicy == DndPolicy.CUSTOM && cur.silent,
                                onCheckedChange = { vm.setCourseDndPolicy(course, DndPolicy.CUSTOM, cur.copy(silent = it)) },
                                shape = segItemShape(index = 0, count = 3)
                            ) { Text("静音", fontSize = 11.sp) }
                            SegmentedButton(
                                checked = course.dndPolicy == DndPolicy.CUSTOM && cur.media,
                                onCheckedChange = { vm.setCourseDndPolicy(course, DndPolicy.CUSTOM, cur.copy(media = it)) },
                                shape = segItemShape(index = 1, count = 3)
                            ) { Text("屏蔽媒体音", fontSize = 11.sp) }
                            SegmentedButton(
                                checked = course.dndPolicy == DndPolicy.CUSTOM && cur.filter,
                                onCheckedChange = { vm.setCourseDndPolicy(course, DndPolicy.CUSTOM, cur.copy(filter = it)) },
                                shape = segItemShape(index = 2, count = 3)
                            ) { Text("免打扰", fontSize = 11.sp) }
                        }
                        Text(
                            if (course.dndPolicy == DndPolicy.CUSTOM) "已单独指定：${DndConfigCode.label(DndConfigCode.decode(course.dndCode) ?: DndConfig())}"
                            else "当前跟随设置（${DndConfigCode.label(custom)}）",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    1 -> {
                        if (semester == null || totalWeeks < 1) {
                            Text("尚未设置学期，无法按周切换。", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                        } else {
                            Text("点方块切换该周：浅色=自动免打扰，描边=不静音（如这周不上课/在家上网课）。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (course.dndPolicy == DndPolicy.OFF) {
                                Text("本学期已关闭自动免打扰；点某一周可以把那一周单独打开（课表角标会同步）。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            // 已过去的周不再显示（没必要关），从本周起列出；每行 5 个方块，本周的块显示「本周」
                            val from = curWeek.coerceIn(1, totalWeeks)
                            if (from > 1) Text("只显示第 $from 周起；更早的周已过去。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            // 该周最终是否自动免打扰（M93）：整周规则以最后一条为准；没有规则时看学期策略，
                            // 这样「学期关闭 + 单独打开某周」时方块显示与实际排程一致。
                            fun weekOn(wk: Int): Boolean {
                                val r = ScheduleEngine.weekRange(semester, wk) ?: return false
                                var st: Boolean? = null
                                rules.forEach {
                                    if (it.courseId == course.id && it.periodStart == null && it.periodEnd == null &&
                                        it.dateStart <= r.endInclusive && it.dateEnd >= r.start
                                    ) st = it.enabled
                                }
                                return when (st) {
                                    true -> false
                                    false -> true
                                    else -> course.dndPolicy != DndPolicy.OFF
                                }
                            }
                            (from..totalWeeks).toList().chunked(5).forEach { rowWks ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    rowWks.forEach { wk ->
                                        val on = weekOn(wk)
                                        Box(
                                            Modifier
                                                .weight(1f)
                                                .height(48.dp)
                                                .padding(horizontal = 3.dp)
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(
                                                    if (on) MaterialTheme.colorScheme.primaryContainer
                                                    else MaterialTheme.colorScheme.surfaceContainerHighest
                                                )
                                                .border(
                                                    1.dp,
                                                    if (on) Color.Transparent else MaterialTheme.colorScheme.outlineVariant,
                                                    RoundedCornerShape(14.dp)
                                                )
                                                .clickable {
                                                    val range = ScheduleEngine.weekRange(semester, wk) ?: return@clickable
                                                    // 传「当前是否开启」：开着 → 写抑制规则关掉；关着（含学期关闭）→ 写恢复规则打开
                                                    vm.setCourseDndRange(course, range.start, range.endInclusive, null, null, on)
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                if (wk == curWeek) "本周" else "$wk",
                                                fontSize = if (wk == curWeek) 11.sp else 14.sp,
                                                fontWeight = if (wk == curWeek) FontWeight.SemiBold else FontWeight.Medium,
                                                color = if (on) MaterialTheme.colorScheme.onPrimaryContainer
                                                else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    // 末行不足 5 个：占位保持列对齐
                                    repeat(5 - rowWks.size) { Spacer(Modifier.weight(1f).height(48.dp)) }
                                }
                            }
                        }
                    }
                    else -> {
                        // 「今日」= 点开的那节课的那天（点格子时传入的日期），不是日历今天
                        val day = targetDate ?: today
                        val ep = day.toEpochDay()
                        val dayLabel = if (day == today) "今天"
                        else "${day.monthValue}月${day.dayOfMonth}日 周${ScheduleEngine.weekdayName(ScheduleEngine.weekdayOf(day))}"
                        Text("$dayLabel 这节课是否自动免打扰（两小节并为一个开关）。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (course.dndPolicy == DndPolicy.OFF) {
                            Text("本学期已关闭自动免打扰；在这里打开可以只给这一天单独恢复。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        // 大节 = 相邻两小节（1-2、3-4…）：末节若落单则单独成组
                        (course.startPeriod..course.endPeriod).chunked(2).forEach { group ->
                            val p0 = group.first()
                            val p1 = group.last()
                            // 最终是否自动免打扰（M93）：学期关闭可被这一天的恢复规则覆盖
                            val active = group.all { ScheduleEngine.dndActive(course, rules, ep, it) }
                            val timeText = run {
                                val s = periods.getOrNull(p0 - 1)?.startMin
                                val e = periods.getOrNull(p1 - 1)?.endMin
                                if (s != null && e != null) "${PeriodTable.minuteToText(s)}–${PeriodTable.minuteToText(e)}" else ""
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        if (p0 == p1) "第$p0 节 $timeText" else "第$p0–$p1 节 $timeText",
                                        fontSize = 13.sp, fontWeight = FontWeight.Medium
                                    )
                                    Text(if (active) "自动" else "不静音", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(
                                    checked = active,
                                    onCheckedChange = { vm.setCourseDndRange(course, ep, ep, p0, p1, active) }
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("完成") } }
    )
}

/**
 * AI 生成课表（文字版 / Excel 版）：复制提示词给豆包等大模型（附上课表截图），
 * 文字版把生成结果粘贴导入，Excel 版保存模板后让大模型按模板生成 .xlsx 再选文件导入。
 */
@Composable
fun AiPromptDialog(
    onClose: () -> Unit,
    onTextImport: () -> Unit,
    onExcelImport: () -> Unit
) {
    val context = LocalContext.current
    var excel by remember { mutableStateOf(false) }   // false=文字版 true=Excel 版
    fun copy(label: String, text: String) {
        AppLog.a("复制 AI 提示词 label=$label")
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
                android.widget.Toast.makeText(context, "已复制", android.widget.Toast.LENGTH_SHORT).show()
    }
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(TemplateExporter.MIME)
    ) { uri ->
        if (uri != null) {
            AppLog.a("保存 AI 导入模板 .xlsx")
            runCatching { TemplateExporter.writeTo(context, uri) }
                .onSuccess { android.widget.Toast.makeText(context, "模板已保存", android.widget.Toast.LENGTH_SHORT).show() }
                .onFailure { android.widget.Toast.makeText(context, "保存失败：${it.message}", android.widget.Toast.LENGTH_SHORT).show() }
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("用 AI 生成课表") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "把课表（截图/文字/教务系统导出）发给豆包等大模型，转成 App 能识别的标准格式。",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(selected = !excel, onClick = { excel = false }, shape = segItemShape(index = 0, count = 2)) { Text("文字版") }
                    SegmentedButton(selected = excel, onClick = { excel = true }, shape = segItemShape(index = 1, count = 2)) { Text("Excel 版") }
                }
                if (!excel) {
                    Text(
                        "1. 复制下面的提示词\n2. 打开大模型，发送提示词 + 你的课表（有教务系统导出文件就发文件，截图也行；文件识别更准）\n" +
                            "3. 复制它生成的结果，回来点「去粘贴导入」",
                        fontSize = 12.sp
                    )
                    OutlinedButton({ copy("dndtimetable 提示词", ImportPrompts.TEXT) }, Modifier.fillMaxWidth()) {
                        Text("复制文字版提示词")
                    }
                    Button({ onTextImport() }, Modifier.fillMaxWidth()) { Text("去粘贴导入") }
                } else {
                    Text(
                        "1. 保存标准模板 .xlsx 到手机\n2. 复制提示词，把提示词、模板、课表（图片/Excel）一起发给大模型；不传模板就用「直接生成」版\n" +
                            "3. 回来点「去导入 Excel 文件」选择生成的文件",
                        fontSize = 12.sp
                    )
                    OutlinedButton({ copy("dndtimetable Excel 提示词", ImportPrompts.EXCEL) }, Modifier.fillMaxWidth()) {
                        Text("复制直接生成提示词")
                    }
                    OutlinedButton({ copy("dndtimetable 模板提示词", ImportPrompts.EXCEL_TEMPLATE) }, Modifier.fillMaxWidth()) {
                        Text("复制模板版提示词（配模板用）")
                    }
                    OutlinedButton({ saveLauncher.launch(TemplateExporter.FILE_NAME) }, Modifier.fillMaxWidth()) {
                        Text("保存 Excel 模板")
                    }
                    Button({ onExcelImport() }, Modifier.fillMaxWidth()) { Text("去导入 Excel 文件") }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClose) { Text("关闭") } }
    )
}

/**
 * 文字导入对话框：与 Excel 导入同一界面（名称 + 覆盖/新建），
 * 粘贴 AI 生成或同学分享的标准格式文字，实时解析预览（课程明细 + 无法识别行 + 分享头元数据），确认后导入。
 */
@Composable
fun ImportTextDialog(
    vm: MainViewModel,
    maxPeriod: Int,
    initialText: String = "",
    onDismiss: () -> Unit,
    onResult: (String?) -> Unit
) {
    var text by remember { mutableStateOf(initialText) }
    var importName by remember { mutableStateOf("") }
    var importIntoNew by remember { mutableStateOf(true) }   // 默认新建课表
    val parsed = remember(text, maxPeriod) { TextImporter.parse(text, maxPeriod) }
    // 分享头带课表名则直接用它；否则退回默认名（用户已手动改过则不动）
    LaunchedEffect(parsed.meta?.name) {
        val metaName = parsed.meta?.name
        if (!metaName.isNullOrBlank()) importName = metaName
        else vm.nextDefaultScheduleName { if (importName.isBlank()) importName = it }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("文字导入课表") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("先给课表设置名称", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(value = importName, onValueChange = { importName = it }, label = { Text("课表名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("导入方式", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = !importIntoNew, onClick = { importIntoNew = false })
                    Column(Modifier.weight(1f)) {
                        Text("覆盖当前课表", fontWeight = FontWeight.Medium)
                        Text("当前课表的课程将被清空，名称改为上面输入的名字", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = importIntoNew, onClick = { importIntoNew = true })
                    Column(Modifier.weight(1f)) {
                        Text("新建课表", fontWeight = FontWeight.Medium)
                        Text("导入到新课表并自动切换，当前课表保持不变", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("粘贴课表文字（大模型生成 / 同学分享）") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp, max = 140.dp),
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp)
                )
                parsed.meta?.let { m ->
                    val bits = listOfNotNull(
                        m.name,
                        m.startEpochDay?.let { "开学 ${LocalDate.ofEpochDay(it)}" },
                        m.totalWeeks?.let { "共 ${it} 周" }
                    )
                    if (bits.isNotEmpty()) Text(
                        "分享信息：" + bits.joinToString(" · ") + "（将写入学期设置）",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.primary
                    )
                }
                if (text.isNotBlank()) {
                    val badCount = parsed.badLines.size
                    Text(
                        "识别到 ${parsed.courses.size} 门课" + if (badCount > 0) "，$badCount 行无法识别" else "",
                        fontSize = 13.sp,
                        color = if (parsed.courses.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                    if (parsed.courses.isNotEmpty()) {
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 150.dp)) {
                            items(parsed.courses) { c ->
                                val wt = when (c.weekType) {
                                    WeekType.ODD -> "单"
                                    WeekType.EVEN -> "双"
                                    WeekType.ALL -> ""
                                }
                                Text(
                                    "${dayNames[c.weekday - 1]} ${c.startPeriod}-${c.endPeriod}节 · ${c.startWeek}-${c.endWeek}$wt 周 · ${c.name}",
                                    fontSize = 11.sp, maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    parsed.badLines.take(3).forEach {
                        Text(
                            "无法识别：$it", fontSize = 11.sp, color = MaterialTheme.colorScheme.error,
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = importName.isNotBlank() && parsed.courses.isNotEmpty(),
                onClick = {
                    vm.importFromText(text, importName, importIntoNew) { msg ->
                        onResult(msg)
                        if (msg?.startsWith("导入成功") == true) onDismiss()
                    }
                }
            ) { Text("导入") }
        },
        dismissButton = { TextButton(onDismiss) { Text("取消") } }
    )
}
