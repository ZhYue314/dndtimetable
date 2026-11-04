@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.dndtimetable.ui


import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ---------------- 通知管理 ----------------
@Composable
fun NotificationsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val tplSmallBreak by vm.tplSmallBreak.collectAsState()
    val tplBigBreak by vm.tplBigBreak.collectAsState()
    val tplReminder by vm.tplReminder.collectAsState()
    val tplInClass by vm.tplInClass.collectAsState()
    val notifyReminder by vm.notifyReminder.collectAsState()
    val notifySmallBreak by vm.notifySmallBreak.collectAsState()
    val notifyBigBreak by vm.notifyBigBreak.collectAsState()
    val notifyInClass by vm.notifyInClass.collectAsState()
    val noticeLeadMin by vm.noticeLeadMin.collectAsState()
    val periodRuleState by vm.periodRule.collectAsState()
    val breakMin = periodRuleState.breakMin
    val bigBreakMin = periodRuleState.bigBreakMin
    val titlePre by vm.titlePre.collectAsState()
    val titleBreak by vm.titleBreak.collectAsState()
    val titleInClass by vm.titleInClass.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AppHeader("通知管理", onBack)
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NotifyRow(checked = notifyReminder, onToggle = { vm.setNotifyReminder(it) }, label = "上课前提醒", desc = "上课前 $noticeLeadMin 分钟通知")
            if (notifyReminder) Stepper(noticeLeadMin, { vm.setNoticeLeadMin(it) }, min = 0, max = 120, step = 5, label = { if (it == 0) "关闭" else "$it 分钟" })
            OutlinedTextField(value = tplReminder, onValueChange = { vm.setTplReminder(it) }, label = { Text("上课前提醒文案") }, modifier = Modifier.fillMaxWidth(), enabled = notifyReminder, textStyle = LocalTextStyle.current.copy(fontSize = 13.sp))
            NoticeTitleField(titlePre, { vm.setTitlePre(it) }, "上课前提示语", enabled = notifyReminder)
        } }
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NotifyRow(checked = notifySmallBreak, onToggle = { vm.setNotifySmallBreak(it) }, label = "小课间（同大节内，${breakMin} 分钟）", desc = "课间休息时通知")
            OutlinedTextField(value = tplSmallBreak, onValueChange = { vm.setTplSmallBreak(it) }, label = { Text("小课间文案") }, modifier = Modifier.fillMaxWidth(), enabled = notifySmallBreak, textStyle = LocalTextStyle.current.copy(fontSize = 13.sp))
            NoticeTitleField(titleBreak, { vm.setTitleBreak(it) }, "课间提示语", enabled = notifyInClass || notifySmallBreak)
        } }
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NotifyRow(checked = notifyBigBreak, onToggle = { vm.setNotifyBigBreak(it) }, label = "大课间（大节之间，${bigBreakMin} 分钟）", desc = "大节之间/午休/晚课前休息时通知")
            OutlinedTextField(value = tplBigBreak, onValueChange = { vm.setTplBigBreak(it) }, label = { Text("大课间文案") }, modifier = Modifier.fillMaxWidth(), enabled = notifyBigBreak, textStyle = LocalTextStyle.current.copy(fontSize = 13.sp))
            NoticeTitleField(titleBreak, { vm.setTitleBreak(it) }, "课间提示语", enabled = notifyBigBreak)
        } }
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NotifyRow(checked = notifyInClass, onToggle = { vm.setNotifyInClass(it) }, label = "上课期间（静音中）", desc = "常驻状态通知")
            OutlinedTextField(value = tplInClass, onValueChange = { vm.setTplInClass(it) }, label = { Text("上课期间文案") }, modifier = Modifier.fillMaxWidth(), enabled = notifyInClass, textStyle = LocalTextStyle.current.copy(fontSize = 13.sp))
            NoticeTitleField(titleInClass, { vm.setTitleInClass(it) }, "上课中提示语", enabled = notifyInClass)
        } }
        Text("占位符：{课程} {教室} {时间}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun NoticeTitleField(value: String, onChange: (String) -> Unit, label: String, enabled: Boolean) {
    OutlinedTextField(value = value, onValueChange = onChange, label = { Text(label) }, modifier = Modifier.fillMaxWidth(), enabled = enabled, textStyle = LocalTextStyle.current.copy(fontSize = 13.sp))
}

