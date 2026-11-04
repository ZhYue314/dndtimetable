@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.dndtimetable.ui


import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dndtimetable.data.db.Course
import com.dndtimetable.data.prefs.Period
import com.dndtimetable.domain.courseTimeText
import com.dndtimetable.scheduling.AlarmScheduler
import com.dndtimetable.system.DevClock
import java.time.ZoneId

// ---------------- 首页 ----------------
@Composable
fun HomeScreen(vm: MainViewModel, onGotoSemester: () -> Unit, onGotoPermissions: () -> Unit, onGotoCourses: () -> Unit, onHomework: () -> Unit) {
    val home by vm.homeStatus.collectAsState()
    val dndOn by vm.dndOn.collectAsState()
    val periods by vm.periods.collectAsState()
    val courses by vm.courses.collectAsState()
    val demoNames by vm.demoNames.collectAsState()
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    var nowMs by remember { mutableStateOf(DevClock.nowMs()) }
    // 演示模式：列表/当前课程在显示层换成演示课名（教师/地点随 Course 副本一起换）；真实数据仍用于排程。
    val todayCourses = remember(home.todayCourses, demoNames) {
        demoNames?.let { d -> home.todayCourses.map { d.course(it) } } ?: home.todayCourses
    }
    val tomorrowCourses = remember(home.tomorrowCourses, demoNames) {
        demoNames?.let { d -> home.tomorrowCourses.map { d.course(it) } } ?: home.tomorrowCourses
    }
    val currentCourseText = home.currentCourse?.let { demoNames?.courseName(it) ?: it }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("免打扰课表", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            // 数据未就绪时整页留白，避免"下次：—/课程列表空/未添加课表"等空状态整块闪入再被真实数据覆盖
            if (home.loaded) {
                banner(!home.dndGranted, "未授予通知使用权，无法自动免打扰", onGotoPermissions, "去授权")
                banner(!AlarmScheduler.canScheduleExact(context), "未开启精确闹钟，上下课可能延迟数分钟", onGotoPermissions, "去开启")
                banner(!home.hasSemester, "请先设置学期开始日期与总周数", onGotoSemester, "设置学期")

            val heroBg = if (dndOn) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer
            val heroOn = if (dndOn) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
            val heroDim = if (dndOn) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f) else MaterialTheme.colorScheme.onSurfaceVariant
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = heroBg)) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (dndOn) Icons.Rounded.NotificationsOff else Icons.Rounded.Notifications, null, Modifier.size(22.dp), tint = if (dndOn) heroOn else MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(if (dndOn) "静音中" else "正常模式", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = heroOn)
                        Spacer(Modifier.weight(1f))
                        Text("下次：${home.nextText ?: "—"}", fontSize = 12.sp, color = heroDim, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    Text("当前课程", color = heroDim, fontSize = 13.sp)
                    Text(currentCourseText ?: "无课中", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = heroOn)
                }
            }

            val byCourse = todayCourses.map { c -> c to isCourseNow(c, periods, nowMs) }
            val upcoming = byCourse.filter { it.second != CourseWhen.PAST }.sortedBy { it.first.startPeriod }
            val past = byCourse.filter { it.second == CourseWhen.PAST }.sortedBy { it.first.startPeriod }
            val allDone = todayCourses.isNotEmpty() && past.size == todayCourses.size

            val todayBlock: @Composable () -> Unit = {
                Text("今日课程（${todayCourses.size}）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (todayCourses.isEmpty()) {
                    Text("今天没有课。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    (upcoming + past).forEach { (c, when_) -> CourseCard(c, when_, periods) }
                }
            }
            val tomorrowBlock: @Composable () -> Unit = {
                Text("明日课程（${tomorrowCourses.size}）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (tomorrowCourses.isEmpty()) {
                    Text("明天没有课。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    tomorrowCourses.forEach { c -> CourseCard(c, null, periods) }
                }
            }
            if (courses.none { it.enabled }) {
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("还没有课程", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text("添加或导入课表后，才会按上课时间自动免打扰。", fontSize = 13.sp, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f))
                        // 单个按钮靠右（项目书 03-standards §1.9）
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            Button(onGotoCourses) { Text("去添加课表") }
                        }
                    }
                }
            } else {
                if (allDone) { tomorrowBlock(); todayBlock() } else { todayBlock(); tomorrowBlock() }
            }
            }
        }

        FloatingActionButton(onClick = { vm.toggleDndNow(); nowMs = DevClock.nowMs() }, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 96.dp)) {
            Icon(if (dndOn) Icons.Rounded.Notifications else Icons.Rounded.NotificationsOff, contentDescription = null)
        }
    }
}

/** 同课同色；不同课尽量不同色；相邻（同天上下相触或相邻天同节次）绝不相同。（与小组件共用 domain.CourseColors） */
fun assignColors(courses: List<Course>): Map<String, Color> =
    com.dndtimetable.domain.CourseColors.assign(courses).mapValues { Color(it.value) }

enum class CourseWhen { UPCOMING, CURRENT, PAST }

fun isCourseNow(c: Course, periods: List<Period>, nowMs: Long): CourseWhen {
    val zone = ZoneId.systemDefault()
    val today = DevClock.today(zone)
    val dayStart = today.atStartOfDay(zone).toInstant().toEpochMilli()
    val s = dayStart + (periods.getOrNull(c.startPeriod - 1)?.startMin ?: 0) * 60000L
    val e = dayStart + (periods.getOrNull(c.endPeriod - 1)?.endMin ?: 0) * 60000L
    return when {
        nowMs >= e -> CourseWhen.PAST
        nowMs >= s -> CourseWhen.CURRENT
        else -> CourseWhen.UPCOMING
    }
}

/** when_=null 表示非当日（如明日课程），不显示上课中/已上完状态。 */
@Composable
fun CourseCard(c: Course, when_: CourseWhen?, periods: List<Period>) {
    val gray = when_ == CourseWhen.PAST
    val live = when_ == CourseWhen.CURRENT
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = when {
                live -> MaterialTheme.colorScheme.primaryContainer
                gray -> MaterialTheme.colorScheme.surfaceVariant
                else -> MaterialTheme.colorScheme.surfaceContainer
            }
        )
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.name, fontWeight = FontWeight.SemiBold, color = if (gray) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                if (live) {
                    Icon(Icons.Rounded.NotificationsOff, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    Spacer(Modifier.width(4.dp))
                    Text("上课中", fontSize = 11.sp, color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.SemiBold)
                } else if (gray) Text("已上完", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                "${courseTimeText(c, periods)} · 第${c.startWeek}~${c.endWeek}周 · ${weekTypeNames[c.weekType]}",
                color = if (live) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp
            )
            if (c.teacher != null || c.location != null) {
                Text(
                    "${c.teacher ?: ""}${if (c.teacher != null && c.location != null) " · " else ""}${c.location ?: ""}",
                    color = if (live) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.6f) else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
fun banner(show: Boolean, text: String, action: () -> Unit, label: String) {
    if (!show) return
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Row(Modifier.padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Warning, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onErrorContainer)
            Spacer(Modifier.width(10.dp))
            Text(text, Modifier.weight(1f), color = MaterialTheme.colorScheme.onErrorContainer, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            TextButton(action) { Text(label) }
        }
    }
}

