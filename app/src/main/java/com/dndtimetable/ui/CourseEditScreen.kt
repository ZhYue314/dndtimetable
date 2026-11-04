@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.dndtimetable.ui


import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dndtimetable.data.db.Course
import com.dndtimetable.data.db.DndPolicy
import com.dndtimetable.data.db.WeekType
import com.dndtimetable.domain.ScheduleEngine

// ---------------- 课程编辑 ----------------
@Composable
fun CourseEditScreen(vm: MainViewModel, course: Course?, onBack: () -> Unit) {
    val isAdd = course == null || course.id == 0L   // 空位加号会传预填模板（id=0）
    var name by remember { mutableStateOf(course?.name ?: "") }
    var weekday by remember { mutableStateOf(course?.weekday ?: 1) }
    var startPeriod by remember { mutableStateOf(course?.startPeriod ?: 1) }
    var endPeriod by remember { mutableStateOf(course?.endPeriod ?: 2) }
    var startWeek by remember { mutableStateOf(course?.startWeek?.toString() ?: "1") }
    var endWeek by remember { mutableStateOf(course?.endWeek?.toString() ?: "16") }
    var weekType by remember { mutableStateOf(course?.weekType ?: WeekType.ALL) }
    var teacher by remember { mutableStateOf(course?.teacher ?: "") }
    var location by remember { mutableStateOf(course?.location ?: "") }
    var enabled by remember { mutableStateOf(course?.enabled ?: true) }
    var error by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (isAdd) "添加课程" else "编辑课程", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("课程名") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = teacher, onValueChange = { teacher = it }, label = { Text("教师（可选）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = location, onValueChange = { location = it }, label = { Text("地点（可选）") }, singleLine = true, modifier = Modifier.fillMaxWidth())

        Text("星期", fontWeight = FontWeight.SemiBold)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            dayNames.forEachIndexed { i, w -> SegmentedButton(selected = weekday == i + 1, onClick = { weekday = i + 1 }, shape = segItemShape(index = i, count = dayNames.size)) { Text(w) } }
        }

        Text("节次（第几节到第几节）", fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton({ if (startPeriod > 1) startPeriod -= 1 }, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("－") }
            Text("第 $startPeriod 节", Modifier.widthIn(min = 96.dp), fontWeight = FontWeight.Bold, maxLines = 1)
            OutlinedButton({ startPeriod += 1 }, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("＋") }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton({ if (endPeriod > startPeriod) endPeriod -= 1 }, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("－") }
            Text("第 $endPeriod 节", Modifier.widthIn(min = 96.dp), fontWeight = FontWeight.Bold, maxLines = 1)
            OutlinedButton({ endPeriod += 1 }, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("＋") }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(value = startWeek, onValueChange = { startWeek = it.filter(Char::isDigit) }, label = { Text("起始周") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
            OutlinedTextField(value = endWeek, onValueChange = { endWeek = it.filter(Char::isDigit) }, label = { Text("结束周") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
        }

        Text("周类型", fontWeight = FontWeight.SemiBold)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf(WeekType.ALL to "每周", WeekType.ODD to "单周", WeekType.EVEN to "双周").forEachIndexed { i, (t, label) -> SegmentedButton(selected = weekType == t, onClick = { weekType = t }, shape = segItemShape(index = i, count = 3)) { Text(label) } }
        }

        Row(verticalAlignment = Alignment.CenterVertically) { Text("启用", Modifier.weight(1f)); Switch(checked = enabled, onCheckedChange = { enabled = it }) }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button({
                if (name.isBlank()) { error = "请填写课程名"; return@Button }
                val sw = startWeek.toIntOrNull(); val ew = endWeek.toIntOrNull()
                if (sw == null || ew == null || ew < sw) { error = "周数无效"; return@Button }
                val c = Course(id = course?.id ?: 0, name = name.trim(), weekday = weekday, startPeriod = startPeriod, endPeriod = endPeriod, startWeek = sw, endWeek = ew, weekType = weekType, teacher = teacher.trim().ifEmpty { null }, location = location.trim().ifEmpty { null }, enabled = enabled)
                if (isAdd) {
                    // 新建：网络课/MOOC 自动默认「不自动免打扰」，其余跟随全局（详见 MainViewModel.withOnlineDefault）
                    vm.addCourse(c)
                } else {
                    // 编辑：保留用户已有的免打扰策略；原来跟随全局的再按课程名重新判定一次
                    val policy = course!!.dndPolicy.let {
                        if (it == DndPolicy.INHERIT) ScheduleEngine.defaultPolicyFor(c.name, c.teacher, c.location) else it
                    }
                    vm.updateCourse(c.copy(dndPolicy = policy, dndCode = course.dndCode))
                }
                onBack()
            }, Modifier.weight(1f)) { Text("保存") }
            if (!isAdd) { OutlinedButton({ vm.deleteCourse(course!!); onBack() }, Modifier.weight(1f)) { Text("删除") } }
        }
    }
}

