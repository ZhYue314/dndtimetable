@file:OptIn(ExperimentalMaterial3Api::class)

package com.dndtimetable.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dndtimetable.system.AppLog
import com.dndtimetable.system.CrashLog

/**
 * 更新弹窗（正式/测试两源合并候选）：更新状态收集、弹窗状态与按钮语义都封装在这里，
 * App() 顶层不再 collectAsState，避免下载进度每次变化都重组整个导航壳。
 * 关闭语义 / 跳过屏蔽 / guideSeen 过滤 / checkSeq 重置语义均与原实现一致。
 */
@Composable
fun AppUpdateDialogs(vm: MainViewModel, guideSeen: Boolean) {
    val appContext = LocalContext.current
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
}

/**
 * 上次运行异常退出（崩溃日志）弹窗：首次组合时读一次日志，复制或关闭即删除。
 */
@Composable
fun AppCrashDialog() {
    val appContext = LocalContext.current
    var crashText by remember { mutableStateOf<String?>(null) }
    // 上次崩溃留的日志：启动弹一次，复制或关闭即删除
    LaunchedEffect(Unit) { crashText = CrashLog.read(appContext) }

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
