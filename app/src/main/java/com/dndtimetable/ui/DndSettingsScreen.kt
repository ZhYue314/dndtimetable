@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.dndtimetable.ui


import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MultiChoiceSegmentedButtonRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dndtimetable.data.prefs.SettingsStore

// ---------------- 免打扰设置 ----------------
/** 从设置页拆出的免打扰参数：方式 / 课后音量 / 开启恢复时机（总开关与调度仍在设置页）。 */
@Composable
fun DndSettingsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val dndCfg by vm.dndConfig.collectAsState()
    val weekendDnd by vm.weekendDnd.collectAsState()
    val afterVolEnabled by vm.afterVolEnabled.collectAsState()
    val afterVolPercent by vm.afterVolPercent.collectAsState()
    val bufferPre by vm.bufferPre.collectAsState()
    val bufferPost by vm.bufferPost.collectAsState()
    var showBuffers by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AppHeader("免打扰设置", onBack)

        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("免打扰方式（可多选）", fontWeight = FontWeight.SemiBold)
            MultiChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(checked = dndCfg.silent, onCheckedChange = { vm.setDnd(dndCfg.copy(silent = it)) }, shape = segItemShape(index = 0, count = 3)) { Text("静音模式", fontSize = 12.sp) }
                SegmentedButton(checked = dndCfg.media, onCheckedChange = { vm.setDnd(dndCfg.copy(media = it)) }, shape = segItemShape(index = 1, count = 3)) { Text("屏蔽媒体音", fontSize = 12.sp) }
                SegmentedButton(checked = dndCfg.filter, onCheckedChange = { vm.setDnd(dndCfg.copy(filter = it)) }, shape = segItemShape(index = 2, count = 3)) { Text("免打扰模式", fontSize = 12.sp) }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("周末也自动免打扰", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("默认关：周六/周日有课也不静音；补课、调休日照常", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = weekendDnd, onCheckedChange = { vm.setWeekendDnd(it) })
            }
        } }

        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("课后音量设置", fontWeight = FontWeight.SemiBold)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(false to "回到课前", true to "指定音量").forEachIndexed { i, (custom, label) ->
                    SegmentedButton(
                        selected = if (!custom) !afterVolEnabled else afterVolEnabled,
                        onClick = { vm.setAfterClassVol(custom, afterVolPercent) },
                        shape = segItemShape(index = i, count = 2)
                    ) { Text(label) }
                }
            }
            if (afterVolEnabled) {
                Stepper(afterVolPercent, { vm.setAfterClassVol(true, it) }, min = 0, max = 100, step = 5, label = { "$it %" })
                Text("下课时把媒体音量设为指定百分比；「回到课前」则还原开机前音量。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } }

        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().clickable { showBuffers = !showBuffers }, verticalAlignment = Alignment.CenterVertically) {
                Text("免打扰提前/延后时间", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                Text(if (showBuffers) "收起" else "展开", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
            }
            if (showBuffers) {
                Text("上课开启时机", fontSize = 13.sp); Text(bufferText(bufferPre, "开启免打扰"), fontSize = 12.sp)
                Stepper(bufferPre, { vm.setBufferPre(it) }, min = SettingsStore.MIN_SEC, max = SettingsStore.MAX_SEC, label = { "$it 秒" })
                Text("下课恢复时机", fontSize = 13.sp); Text(bufferText(bufferPost, "恢复铃声"), fontSize = 12.sp)
                Stepper(bufferPost, { vm.setBufferPost(it) }, min = SettingsStore.MIN_SEC, max = SettingsStore.MAX_SEC, label = { "$it 秒" })
            }
        } }
    }
}

