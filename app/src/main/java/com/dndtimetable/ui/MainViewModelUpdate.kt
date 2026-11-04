package com.dndtimetable.ui

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.dndtimetable.di.AppGraph
import com.dndtimetable.system.AppLog
import com.dndtimetable.system.UpdateChecker
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun MainViewModel.dismissUpdate(versions: List<String>) {
    if (versions.isEmpty()) return
    AppLog.a("关闭更新弹窗 版本 ${versions.joinToString()}（不再提示）")
    viewModelScope.launch { AppGraph.settings.addUpdateDismissed(versions) }
}

/** 清除跳过记录并立即重查（checkSeq+1 重置弹窗隐藏态）：被「跳过此版本」屏蔽的版本重新可弹。 */
fun MainViewModel.clearDismissedUpdates() {
    AppLog.a("清除更新跳过记录")
    viewModelScope.launch {
        AppGraph.settings.clearUpdateDismissed()
        checkUpdate()
    }
}

fun MainViewModel.setBetaOptIn(b: Boolean) = viewModelScope.launch {
    AppLog.a("获取测试版 $b")
    AppGraph.settings.setBetaOptIn(b)
    checkUpdate()   // 切换通道立即重查：弹窗/关于页马上反映新候选
}

fun MainViewModel.setHwAccelWeb(b: Boolean) = viewModelScope.launch {
    AppLog.a("作业页硬件加速 $b")
    AppGraph.settings.setHwAccelWeb(b)
}

fun MainViewModel.checkUpdate() {
    if (_updateState.value.phase == UpdatePhase.CHECKING) return
    val seq = _updateState.value.checkSeq + 1
    _updateState.value = UpdateState(UpdatePhase.CHECKING, _updateState.value.current, checkSeq = seq)
    AppLog.a("检查更新")
    viewModelScope.launch {
        val app = getApplication<Application>()
        val current = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }
            .getOrNull() ?: "?"
        // 必须直读 DataStore：betaOptIn 是 stateIn 占位初值 false，没人订阅过时 .value 不可信
        val beta = runCatching { AppGraph.settings.betaOptIn.first() }.getOrDefault(false)
        // 两通道并行查：清单（Pages）优先、失败回落 GitHub 双源；弹窗不串行等两次网络
        val (official, test) = coroutineScope {
            val o = async(Dispatchers.IO) {
                UpdateChecker.fetchManifest() ?: UpdateChecker.fetchLatest()
            }
            val t = if (beta) async(Dispatchers.IO) {
                UpdateChecker.fetchManifest(test = true) ?: UpdateChecker.fetchLatest(UpdateChecker.TEST_REPO)
            } else null
            o.await() to t?.await()
        }
        val picked = UpdateChecker.pickOptions(official, test, current)
        // 立即落 READY（源 2 自带说明、源 1 无说明也先弹）：弹窗不等更新说明
        var opts = picked.map {
            UpdateOption(it.version, it.notes, it.repo, it.isTest, it.size, it.sha256)
        }
        _updateState.value = when {
            official == null && test == null -> UpdateState(UpdatePhase.FAILED, current, checkSeq = seq)
            opts.isEmpty() -> UpdateState(UpdatePhase.LATEST, current, checkSeq = seq)
            else -> UpdateState(UpdatePhase.READY, current, opts, seq)
        }
        AppLog.a(
            "检查更新结果 ${_updateState.value.phase} 当前=$current 测试通道=$beta " +
                "候选=[${opts.joinToString { "${it.version}${if (it.isTest) "(测试)" else "(正式)"}" }}]"
        )
        // 缺说明的候选后台并行补拉，原位回填（弹窗已出，说明随后出现；期间又开了新一轮检查则放弃）
        if (opts.any { it.notes == null }) {
            opts = withContext(Dispatchers.IO) {
                coroutineScope {
                    opts.map { o ->
                        async {
                            if (o.notes != null) o
                            else o.copy(notes = runCatching { UpdateChecker.fetchNotes(o.repo) }.getOrNull())
                        }
                    }.awaitAll()
                }
            }
            val cur = _updateState.value
            if (cur.phase == UpdatePhase.READY && cur.checkSeq == seq) {
                _updateState.value = cur.copy(options = opts)
            }
        }
    }
}

/** 下载选中候选的 APK 到缓存 share/ 目录（FileProvider 已放行该路径），完成后回调文件供调用方拉起安装。 */
fun MainViewModel.downloadUpdate(opt: UpdateOption, onDone: (File?) -> Unit) {
    val st = _updateState.value
    if (st.phase != UpdatePhase.READY || st.options.isEmpty()) { onDone(null); return }
    _updateState.value = st.copy(phase = UpdatePhase.DOWNLOADING, progress = 0f)
    AppLog.a("下载更新 ${opt.version}")
    viewModelScope.launch {
        val file = withContext(Dispatchers.IO) {
            val dest = File(File(getApplication<Application>().cacheDir, "share").apply { mkdirs() },
                "免打扰课表-${opt.version}.apk")
            // 下载候选链（固定顺序）：① Pages ② gh-proxy 镜像 ③ GitHub Release 直链。
            // 每个候选最多 5s 连接 + 20s 空闲，失败/校验不符就换下一个。
            val candidates = UpdateChecker.downloadCandidates(opt.repo, opt.version)
            var file: File? = null
            for (u in candidates) {
                AppLog.a("下载尝试 ${u.substringAfter("://").substringBefore("/")}")
                // 进度只在 DOWNLOADING 阶段回写；每 2% 更新一次，避免 StateFlow 高频抖动
                var lastPct = -2
                val onProgress: (Long, Long) -> Unit = { read, total ->
                    if (total > 0 && _updateState.value.phase == UpdatePhase.DOWNLOADING) {
                        val pct = ((read * 100) / total).toInt()
                        if (pct >= lastPct + 2) {
                            lastPct = pct
                            _updateState.value = _updateState.value.copy(
                                progress = (read.toFloat() / total).coerceIn(0f, 1f)
                            )
                        }
                    }
                }
                if (!UpdateChecker.download(
                        u,
                        dest,
                        connectTimeoutMs = 5_000,
                        readTimeoutMs = 20_000,
                        onProgress = onProgress
                    )
                ) continue
                if (!UpdateChecker.verify(dest, opt.size, opt.sha256)) { dest.delete(); continue }
                file = dest
                break
            }
            file
        }
        _updateState.value = if (file != null) st else UpdateState(UpdatePhase.FAILED, st.current)
        AppLog.a("下载更新结果 ${if (file != null) "成功" else "失败"} ${opt.version}")
        onDone(file)
    }
}
