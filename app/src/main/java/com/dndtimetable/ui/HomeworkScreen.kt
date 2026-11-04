@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package com.dndtimetable.ui

import com.dndtimetable.system.AppLog
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.View
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.dndtimetable.data.HomeworkArchiveStore
import com.dndtimetable.data.HomeworkCache
import com.dndtimetable.data.HomeworkWorksCache
import com.dndtimetable.domain.ArchivedHomework
import com.dndtimetable.domain.DemoHomeworkNames
import com.dndtimetable.domain.DemoNames
import com.dndtimetable.domain.HomeworkArchiveState
import com.dndtimetable.domain.HomeworkBucket
import com.dndtimetable.domain.HomeworkItem
import com.dndtimetable.domain.HomeworkList
import com.dndtimetable.system.DevClock
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener

// ---------------- 学习通作业：纯电脑网页端（数据与作答全部走 PC 页面） ----------------
//
// 数据：课程列表 → 课程主页隐藏字段（cpi/workEnc）→ 作业列表片段（PC 服务端渲染 HTML），
//       作业详情 URL 直接取列表行的 data 属性（服务端生成，含有效 enc，App 不自己拼参数）。
// 作答：WebView 打开电脑版作答页（自带图片/附件上传、预览、暂时保存、提交），
//       App 只负责：手机布局重排、系统文件选择、下载接管、退出确认、页面提示转原生。

/**
 * 学习通作业页（纯电脑版）：
 * 1. 数据：用 WebView 的登录 Cookie 直接请求电脑版页面（课程列表 → 课程主页 → 作业列表片段）；
 * 2. 作答：WebView 打开电脑版作答页（图片/附件上传、预览、暂时保存、提交都是页面自身能力）；
 * 3. App 只做手机布局重排、系统文件选择、下载接管、退出确认、提示转原生。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HomeworkScreen(
    vm: MainViewModel,
    onDetailOpenChange: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val imeBottomPx by ImeSettledState.bottomPx
    val darkTheme = androidx.compose.foundation.isSystemInDarkTheme()
    // 作业页渲染层（M94 实验项）：默认软件层；开发者选项里可切硬件层
    val hwAccelWeb by vm.hwAccelWeb.collectAsState()
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var items by remember { mutableStateOf<List<HomeworkItem>>(emptyList()) }
    var fetchedAt by remember { mutableStateOf(0L) }
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    // M95：全部课程都要抓（含课名对不上的），每轮刷新最多 27 门；课程级 enc 缓存久一点、
    // 作业列表缓存 10 分钟内复用，避免频繁刷新把学习通反爬点着（提交后会主动清作业缓存）
    var loginNeeded by remember { mutableStateOf(false) }
    // 学习通反爬人机验证（antispiderShowVerify）：在页面里让用户完成验证后自动重试
    var verificationNeeded by remember { mutableStateOf(false) }
    var verificationUrl by remember { mutableStateOf("") }
    // M102：被抓到限流（但还有旧数据）时不强占整屏，只在列表顶部给一条「去验证」提示
    var verifyHint by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    var webRef by remember { mutableStateOf<WebView?>(null) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedReady by remember { mutableStateOf(false) }
    var historyOpen by remember { mutableStateOf(false) }
    // M100：归档（整门课程 / 单条作业）——存 homework_archive，刷新/清缓存都不清，历史行可恢复
    var archive by remember { mutableStateOf(HomeworkArchiveState()) }

    // 演示模式（开发者选项）：课名/作业名在显示层换成「演示课程N / 作业N」，真实数据仍用于抓取/归档/恢复。
    // 作业页还会出现课表里没有的课程（往年课程等）→ 继续编号；编号在状态分组/课程分组/历史里保持一致。
    val baseDemo by vm.demoNames.collectAsState()
    val demo = remember(baseDemo, items, archive) {
        baseDemo?.withExtraCourses(
            items.map { it.course } + archive.allArchivedCourseNames() + archive.keptCourseNames()
        )
    }
    val demoHomework = remember(demo, items, archive) {
        if (demo == null) null else DemoHomeworkNames.build(items, archive.historyItems())
    }
    // WebViewClient 只创建一次、回调里拿不到最新组合值：用 rememberUpdatedState 让标题防覆盖判定始终读到当前开关
    val demoTitleMasked by rememberUpdatedState(demo != null)

    /** 保存归档状态（M100：落盘 homework_archive；刷新/清缓存都不清）。 */
    fun persistArchive(next: HomeworkArchiveState) {
        archive = next
        scope.launch(Dispatchers.IO) { HomeworkArchiveStore.save(context, next) }
    }
    val snackbarHostState = remember { SnackbarHostState() }
    var menuOpen by remember { mutableStateOf(false) }
    // 详情态：复用同一个 WebView 全屏展示学习通电脑版作答页
    var detailMode by remember { mutableStateOf(false) }
    var detailTitle by remember { mutableStateOf("") }
    var detailUrl by remember { mutableStateOf("") }
    var detailLoading by remember { mutableStateOf(false) }
    var detailReady by remember { mutableStateOf(false) }
    // 每次新开作业：第一页就绪后清一次 WebView 历史，避免返回键滚回「上一次打开的作业」页面（M92）
    var detailHistoryClear by remember { mutableStateOf(false) }
    var detailMenuOpen by remember { mutableStateOf(false) }
    var probeSeq by remember { mutableIntStateOf(0) }
    // 登录是在作答页触发时：登录完成后要回到刚才的作答页
    var loginResumeDetail by remember { mutableStateOf(false) }
    // 自动打开登录页的节流时间（避免「登录后仍读取失败 → 再弹登录页」循环）
    var lastLoginOpenAt by remember { mutableStateOf(0L) }
    // 只有用户手动点刷新/重试时才提示成功/失败（自动加载不打扰）
    var manualRefresh by remember { mutableStateOf(false) }

    fun toast(msg: String) {
        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    // 网页里的「拍照/图片/附件」入口：统一弹 App 自己的「选择来源」弹窗（拍照/相册/文件）
    var fileChooserCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    var pendingCaptureFile by remember { mutableStateOf<File?>(null) }
    var pickPrompt by remember { mutableStateOf<PickPrompt?>(null) }
    // 作答中返回：先问「保存并退出 / 不保存 / 取消」
    var exitPrompt by remember { mutableStateOf(false) }
    // 页面 JS confirm（提交确认/退出确认等）转成 App 原生对话框
    var jsDialog by remember { mutableStateOf<JsConfirmState?>(null) }
    val urlHolder = remember { UrlHolder() }
    val fileChooserLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val cb = fileChooserCallback
        fileChooserCallback = null
        val captureFile = pendingCaptureFile
        pendingCaptureFile = null
        if (cb != null) {
            val picked = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
            val captureUri = captureFile?.let { f ->
                runCatching {
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                }.getOrNull()
            }
            val fromCamera = picked.isNullOrEmpty() &&
                result.resultCode == Activity.RESULT_OK &&
                result.data?.data == null &&
                captureUri != null &&
                runCatching { captureFile?.length() ?: 0L > 0L }.getOrDefault(false)
            if (fromCamera) {
                cb.onReceiveValue(arrayOf(captureUri!!))
            } else {
                if (captureFile != null) runCatching { captureFile.delete() }
                cb.onReceiveValue(picked)
            }
        } else if (captureFile != null) {
            runCatching { captureFile.delete() }
        }
    }

    /** 取消未完成的选择（恢复页面/WebView 的回调状态）。 */
    fun cancelPick(prompt: PickPrompt?) {
        pickPrompt = null
        if (prompt == null) return
        pendingCaptureFile?.let { runCatching { it.delete() } }
        pendingCaptureFile = null
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
    }

    /** 「选择来源」弹窗里的某一项：拍照 / 相册 / 文件。 */
    fun launchPickSource(source: String) {
        val p = pickPrompt ?: return
        pickPrompt = null
        val intent = when (source) {
            "camera" -> {
                val cam = buildCameraCapture(context)
                if (cam == null) {
                    toast("无法打开相机")
                    cancelPick(p)
                    return
                }
                pendingCaptureFile = cam.second
                cam.first
            }
            "album" -> buildAlbumIntent(p.multiple)
            else -> buildFileIntent(if (p.kind == "image") "image/*" else "*/*")
        }
        val ok = runCatching { fileChooserLauncher.launch(intent) }.isSuccess
        if (!ok) {
            AppLog.w("dndtimetable", "作业 选择器启动失败")
            toast("无法打开选择器")
            cancelPick(p)
        }
    }

    /** 给电脑版登录页注入手机布局（PC 页面，只重排前端样式，不换手机版页面）。 */
    fun injectLoginPage(view: WebView) {
        // CSS 转义只做一次（PC_LOGIN_ADAPT_JS 懒加载缓存）：原先每次注入都要重新 quote ~8KB CSS
        val js = PC_LOGIN_ADAPT_JS
        view.evaluateJavascript(js, null)
        view.postDelayed({ runCatching { view.evaluateJavascript(js, null) } }, 600)
        AppLog.a("作业 登录页手机布局已注入")
    }

    /** 打开学习通登录页（电脑版页面 + 手机布局适配；登录完成后自动刷新列表或回到作答页）。 */
    fun openLogin() {
        val wv = webRef ?: return
        if (wv.url.orEmpty().contains("passport2.chaoxing.com")) return
        AppLog.a("作业 打开电脑版登录页")
        wv.settings.userAgentString = PC_UA
        loginResumeDetail = detailMode && detailUrl.isNotBlank()
        wv.loadUrl(pcLoginUrl(PC_HOME_URL))
    }

    /** 打开反爬人机验证页（用户在页面里完成验证后会自动重试拉取）。 */
    fun openVerification() {
        val wv = webRef ?: return
        if (wv.url.orEmpty().contains("antispider")) return
        AppLog.a("作业 打开安全验证页")
        wv.settings.userAgentString = PC_UA
        wv.loadUrl(verificationUrl.ifBlank { "https://mooc1.chaoxing.com/antispiderShowVerify.ac" })
    }

    /** 拉取电脑版作业列表（PC 接口；失败区分「需要登录 / 需要人机验证 / 网络或页面异常」）。 */
    fun refresh(notify: Boolean = false, force: Boolean = false) {
        if (refreshing) return
        val nowWall = System.currentTimeMillis()
        // M102 自动刷新节流：10 分钟内刚成功更新过就只显示缓存——左右滑切页/反复进出作业页很频繁，
        // 以前每次进来都把全部课程重抓一遍，学习通很快就 202 反爬。
        if (!notify && !force && items.isNotEmpty() && fetchedAt > 0 && nowWall - fetchedAt < HW_AUTO_REFRESH_MIN_MS) {
            loading = false
            AppLog.a("作业 跳过自动刷新（${((nowWall - fetchedAt) / 60_000).coerceAtLeast(0)} 分钟前刚更新）")
            return
        }
        // M102 反爬冷却：自动刷新不硬打（手动刷新=用户明确要试，照常放行，撞到验证页再处理）。
        if (!notify && !force) {
            val coolLeft = hwAntiCooldownRemainingMs(nowWall)
            if (coolLeft > 0) {
                loading = false
                loadFailed = false
                AppLog.a("作业 反爬冷却中，跳过自动刷新（剩 ${coolLeft / 1000}s）")
                return
            }
        }
        refreshing = true
        loading = true
        loadFailed = false
        manualRefresh = notify
        scope.launch {
            // 取当前课表课程名（首次组合时课程可能还没加载完，这里直接读 StateFlow 最新值）
            val names = vm.courses.value.map { it.name }
            // M103/M104：手动归档的课程永不抓；自动归档（没作业）的课程默认也不抓，只按 24h 周期复查
            val manualArchived = archive.courses.keys
            val result = fetchPcHomework(names, manualArchived, archive.autoCourses)
            refreshing = false
            when {
                result.items != null -> {
                    // M102：只处理了一部分课程时（反爬中断或本轮请求配额用完），按课程合并：
                    // 这次处理到的课程用新数据，没处理到的沿用旧列表，绝不丢条目。
                    // M103：归档课程不联网，条目不进 base 时用旧列表兜住（历史里「当前 N 项」不丢）。
                    val base = result.items
                    val archivedCourseNames = archive.allArchivedCourseNames().map { it.trim() }.toSet()
                    val merged = if (result.partial) {
                        val kept = items.filter {
                            it.course !in result.processedCourses && it.course.trim() !in archivedCourseNames
                        }
                        (base + kept).distinctBy { it.key }
                    } else {
                        val baseCourses = base.map { it.course.trim() }.toSet()
                        val kept = items.filter {
                            it.course.trim() in archivedCourseNames && it.course.trim() !in baseCourses
                        }
                        (base + kept).distinctBy { it.key }
                    }
                    // M101：不再按学期/是否在课表里筛选，学习通里所有课程的作业都显示；
                    // 往年课程的作业由用户在列表里手动归档（右滑）后进「历史」。
                    val shown = merged
                    items = shown
                    val now = DevClock.nowMs()
                    fetchedAt = now
                    // M104/M106：没作业的课程自动进「已归档」（平时不联网，每 7 天复查一次）；
                    // 复查到有作业 → 自动恢复显示；仍没作业 → 刷新确认时间（下一次 7 天后再查）。
                    // 手动归档的课程不会被自动归档改写。
                    val autoAt = System.currentTimeMillis()
                    var nextArchive = archive
                    var autoAdded = 0
                    var autoRefreshed = 0
                    var autoRestored = 0
                    var keptCleared = 0
                    result.processedWorks.forEach { (name, count) ->
                        val key = name.trim()
                        if (key.isBlank() || archive.isManualArchived(key)) return@forEach
                        if (count > 0) {
                            if (archive.isAutoArchived(key)) {
                                nextArchive = nextArchive.restoreAutoCourse(key)
                                autoRestored++
                            }
                            if (archive.isKept(key)) {
                                nextArchive = nextArchive.unkeepCourse(key)   // 有作业了：恢复成正常课程
                                keptCleared++
                            }
                        } else if (archive.isKept(key)) {
                            // M108：用户保留的空课程——继续显示在列表里，不再自动归档
                        } else if (archive.isAutoArchived(key)) {
                            nextArchive = nextArchive.archiveCourseAuto(key, autoAt)   // 复查仍没作业：重置 7 天计时
                            autoRefreshed++
                        } else {
                            nextArchive = nextArchive.archiveCourseAuto(key, autoAt)
                            autoAdded++
                        }
                    }
                    if (autoAdded > 0 || autoRefreshed > 0 || autoRestored > 0 || keptCleared > 0) {
                        persistArchive(nextArchive)
                        AppLog.a(
                            "作业 自动归档 ${autoAdded} 门无作业课程 / 复查仍无作业 ${autoRefreshed} 门 / " +
                                "自动恢复 ${autoRestored} 门有新作业的课程 / 保留课程转正常 ${keptCleared} 门"
                        )
                    }
                    loading = false
                    loginNeeded = false
                    loadFailed = false
                    if (!result.partial) {
                        hwClearAntiCooldown()
                        verifyHint = false
                    } else if (result.limited) {
                        // 被限流但还有旧数据：不抢整屏，只提示「去验证」，冷却期间自动刷新不再硬打
                        hwSetAntiCooldown(System.currentTimeMillis() + HW_ANTI_COOLDOWN_MS)
                        verifyHint = true
                        verificationUrl = result.antispiderUrl.ifBlank {
                            "https://mooc1.chaoxing.com/antispiderShowVerify.ac"
                        }
                    }
                    scope.launch(Dispatchers.IO) { HomeworkCache.save(context, shown, now) }
                    AppLog.a(
                        "作业 拉取成功 ${shown.size} 条" +
                            if (result.partial) "（部分 ${result.processedCourses.size} 门，已与旧列表合并）" else ""
                    )
                    if (manualRefresh) {
                        manualRefresh = false
                        val added = shown.size - base.size
                        toast(
                            when {
                                result.limited -> "已刷新 ${shown.size} 项（部分课程被限流，稍后再刷新补齐）"
                                result.capped -> "已刷新 ${shown.size} 项（其余课程分批补齐中）"
                                added > 0 -> "已刷新 ${shown.size} 项（本次补 ${added} 项）"
                                else -> "已刷新 ${shown.size} 项"
                            }
                        )
                    }
                }
                result.loginNeeded -> {
                    loading = false
                    loginNeeded = true
                    verificationNeeded = false
                    loadFailed = false
                    manualRefresh = false
                    AppLog.a("作业 需要登录")
                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastLoginOpenAt > 6000L) {
                        lastLoginOpenAt = nowMs
                        openLogin()
                    } else {
                        toast("登录后仍无法读取作业，请稍后重试")
                    }
                }
                result.antispider -> {
                    loading = false
                    loadFailed = false
                    loginNeeded = false
                    verificationNeeded = true
                    verificationUrl = result.antispiderUrl.ifBlank {
                        "https://mooc1.chaoxing.com/antispiderShowVerify.ac"
                    }
                    manualRefresh = false
                    hwSetAntiCooldown(System.currentTimeMillis() + HW_ANTI_COOLDOWN_MS)
                    AppLog.a("作业 需要安全验证（自动刷新冷却 ${HW_ANTI_COOLDOWN_MS / 60_000} 分钟）")
                    openVerification()
                }
                else -> {
                    loading = false
                    loadFailed = true
                    manualRefresh = false
                    AppLog.w("dndtimetable", "作业 列表拉取失败 ${result.error}")
                    if (notify) toast("刷新失败，请检查网络或登录")
                }
            }
        }
    }

    fun openInBrowser() {
        AppLog.a("作业 用浏览器打开")
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PC_HOME_URL))) }
    }

    fun logout() {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        CookieManager.getInstance().removeAllCookies(ValueCallback {
            CookieManager.getInstance().flush()
            handler.post {
                HomeworkCache.clear(context)
                pcWorksCache.clear()
                pcWorksCacheByName.clear()
                scope.launch(Dispatchers.IO) { HomeworkWorksCache.clear(context) }
                hwClearAntiCooldown()
                items = emptyList()
                fetchedAt = 0L
                loading = false
                loginNeeded = true
                verificationNeeded = false
                loadFailed = false
                webRef?.settings?.userAgentString = PC_UA
                openLogin()
                AppLog.a("作业 退出登录并清除本地缓存")
            }
        })
    }

    /** 详情页用浏览器打开（登录态在浏览器里可能没有，仅兜底）。 */
    fun openDetailInBrowser() {
        val u = webRef?.url ?: detailUrl
        AppLog.a("作业 详情用浏览器打开")
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }
    }

    /** 打开电脑版作答页：作业详情 URL 直接来自电脑版列表行（服务端生成，含有效 enc）。 */
    fun openDetail(item: HomeworkItem) {
        val raw = item.raw.trim()
        if (!raw.startsWith("http") || !raw.contains("/work/")) {
            AppLog.w("dndtimetable", "作业 详情 URL 不可用（列表数据较旧）")
            toast("列表数据较旧，请刷新后重试")
            refresh(force = true)
            return
        }
        AppLog.a("作业 打开作答页 ${item.title.take(20)}")
        detailTitle = demoHomework?.title(item.course, item.title) ?: item.title.ifBlank { "作业详情" }
        detailUrl = raw
        detailLoading = true
        detailReady = false
        detailMode = true
        detailHistoryClear = true
        webRef?.settings?.userAgentString = PC_UA
        webRef?.stopLoading()
        webRef?.loadUrl(raw)
    }

    /** 退出详情并回列表（提交/保存后刷新一次状态；当前页面已是列表则不必重复加载）。 */
    fun exitDetail(refreshList: Boolean = true) {
        if (!detailMode) return
        detailMode = false
        detailLoading = false
        detailReady = false
        detailHistoryClear = false
        detailUrl = ""
        probeSeq++
        jsDialog?.result?.let { runCatching { it.cancel() } }
        jsDialog = null
        AppLog.a("作业 退出详情")
        if (refreshList) refresh()
    }

    /** 轮询新前端是否已回填完答案（编辑器就绪），再回调 onReady 显示页面。 */
    fun pollDndReady(view: WebView, n: Int, onReady: (() -> Unit)?) {
        if (!detailMode) return
        val probe = "(function(){try{return !!(window.__dndBridge&&window.__dndBridge.isReady&&window.__dndBridge.isReady());}catch(e){return false;}})()"
        view.evaluateJavascript(probe) { raw ->
            val ok = raw?.trim()?.trim('"') == "true"
            if (ok || n >= 24) {
                AppLog.a("作业 新前端就绪 n=$n ok=$ok")
                onReady?.invoke()
            } else {
                view.postDelayed({ runCatching { pollDndReady(view, n + 1, onReady) } }, 120)
            }
        }
    }

    /** 旧版兜底：电脑版页面 + 手机布局重排（只读预览页/结构不匹配时使用）。 */
    fun injectLegacyPcPage(view: WebView, onReady: (() -> Unit)? = null) {
        val dark = if (darkTheme) "true" else "false"
        val js = PC_BRIDGE_JS +
            "\ntry { window.__dndDark = " + dark + "; document.documentElement.classList.toggle('dnd-dark', " + dark + "); } catch(e){}" +
            "\ntry { window.__dndBridge.mobile(" + JSONObject.quote(PC_MOBILE_CSS) + "); } catch(e){}" +
            "\ntry { window.__dndBridge.ensureQnav(); window.__dndBridge.ensureSubmit(); } catch(e){}" +
            "\n!!(document.getElementById('dnd-pc-mobile'))"
        view.evaluateJavascript(js) { raw ->
            AppLog.a("作业 PC 手机布局已注入 ready=${raw?.trim()}")
            onReady?.invoke()
        }
    }

    /**
     * 给作答页注入全新手机前端：
     * 1. 先注入自写样式（assets/homework/dnd.css，只作用于 #dnd-app，与电脑版页面样式互不影响）；
     * 2. 再注入自写脚本（assets/homework/dnd.js）：读页面数据 → 重新渲染一套手机 UI →
     *    作答内容同步回页面自己的 UEditor / 隐藏 input，提交与保存仍调用页面自己的函数；
     * 3. 页面结构不匹配（如只读预览页）时回退到旧版「电脑版页面 + 手机布局」方案。
     */
    fun injectPcPage(view: WebView, onReady: (() -> Unit)? = null) {
        val dark = if (darkTheme) "true" else "false"
        // dnd.css/dnd.js 共约 156KB：进程内只读一次并缓存（原实现每次注入都在主线程读盘 + 重新拼接）
        val assets = loadPcPageAssets(context)
        val css = assets.css
        val js = assets.js
        if (css.isBlank() || js.isBlank()) {
            AppLog.w("dndtimetable", "作业 新前端资源缺失，回退旧布局")
            injectLegacyPcPage(view, onReady)
            return
        }
        // viewport + 样式（样式只会在 html.dnd-ps 下生效）
        val bootstrap = "(function(){try{" +
            "var m=document.querySelector('meta[name=\"viewport\"]');" +
            "if(!m){m=document.createElement('meta');m.setAttribute('name','viewport');" +
            "(document.head||document.documentElement).appendChild(m);}" +
            "m.setAttribute('content','width=device-width, initial-scale=1');" +
            "var st=document.getElementById('dnd-ps-css');" +
            "if(!st){st=document.createElement('style');st.id='dnd-ps-css';st.textContent=" +
            assets.quotedCss + ";(document.head||document.documentElement).appendChild(st);}" +
            "return true;}catch(e){return false;}})()"
        view.evaluateJavascript(bootstrap, null)
        val bootJs = js + "\n;(function(){try{return !!(window.__dndBridge&&window.__dndBridge.boot({dark:" +
            dark + "}));}catch(e){return false;}})()"
        view.evaluateJavascript(bootJs) { raw ->
            val ok = raw?.trim()?.trim('"') == "true"
            AppLog.a("作业 新前端注入 ok=$ok")
            if (!ok) {
                injectLegacyPcPage(view, onReady)
                return@evaluateJavascript
            }
            pollDndReady(view, 0, onReady)
        }
    }

    /** 新开作业的第一页就绪后清空 WebView 历史（只清一次），防止返回键退回到上一次作业的页面（M92）。 */
    fun clearDetailHistoryOnce(view: WebView) {
        if (!detailHistoryClear) return
        detailHistoryClear = false
        runCatching { view.clearHistory() }
        AppLog.a("作业 详情页清空 WebView 历史")
    }

    /** 作答页不可用：提示并回列表（不再回退手机网页端）。 */
    fun failDetail(reason: String) {
        AppLog.w("dndtimetable", "作业 作答页打开失败 原因=$reason")
        toast("作答页打开失败，请刷新后重试")
        webRef?.stopLoading()
        exitDetail(true)
    }

    /** 入口页/未知页：探针确认是否真的加载出题目。 */
    fun probeDetailPage(view: WebView) {
        val seq = ++probeSeq
        view.evaluateJavascript(PC_PROBE_JS) { raw ->
            if (!detailMode || detailReady || seq != probeSeq) return@evaluateJavascript
            val text: String? = runCatching {
                val v = JSONTokener(raw ?: "").nextValue()
                if (v is String) v else raw
            }.getOrNull()
            val info = text?.let { runCatching { JSONObject(it) }.getOrNull() }
            val qn = info?.optInt("n") ?: 0
            val title = info?.optString("t").orEmpty()
            AppLog.a("作业 PC 探针 q=$qn title=${title.take(16)}")
            if (qn > 0) {
                detailReady = true
                injectPcPage(view) {
                    clearDetailHistoryOnce(view)
                    view.postDelayed({ if (detailMode) detailLoading = false }, 250)
                }
            } else if (urlHolder.value.contains("/work/view") || urlHolder.value.contains("/work/prompt")) {
                // 已提交作业的只读页（查看详情）：没有题目容器也按手机布局注入，不要当成失败踢回列表
                detailReady = true
                AppLog.a("作业 PC 只读页 host=${urlBrief(urlHolder.value)}")
                injectPcPage(view) {
                    clearDetailHistoryOnce(view)
                    view.postDelayed({ if (detailMode) detailLoading = false }, 250)
                }
            } else {
                failDetail("页面无可作答内容")
            }
        }
    }

    /** 返回：没作答直接退出；作答页写过内容才弹「保存并退出 / 不保存 / 取消」。 */
    fun requestExit() {
        if (!detailMode) return
        val wv = webRef
        val u = wv?.url.orEmpty()
        val answerPage = u.contains("/work/dowork") || u.contains("/work/task") || u.contains("/work/preview") ||
            u.contains("/work/prompt") || u.contains("/work/view")
        // 附件/外链等非作答页：返回键先回到作答页，不整个退出作业
        if (!answerPage && wv != null && wv.canGoBack()) {
            wv.stopLoading()
            wv.goBack()
            return
        }
        if (answerPage && wv != null) {
            wv.evaluateJavascript("window.__dndBridge ? window.__dndBridge.isDirty() : true") { raw ->
                val dirty = raw?.trim()?.trim('"') == "true"
                if (dirty) {
                    exitPrompt = true
                } else {
                    webRef?.stopLoading()
                    exitDetail(true)
                }
            }
            // 兜底：JS 回调没回来（页面卡住/渲染进程异常）也要能退出
            wv.postDelayed({
                if (detailMode && !exitPrompt) {
                    webRef?.stopLoading()
                    exitDetail(true)
                }
            }, 600)
        } else {
            webRef?.stopLoading()
            exitDetail(true)
        }
    }

    /** 保存并退出：让电脑版页面先执行自己的「暂时保存」，随后退出到列表。 */
    fun saveAndExit() {
        exitPrompt = false
        if (!detailMode) return
        AppLog.a("作业 保存并退出")
        runCatching {
            webRef?.evaluateJavascript("window.__dndBridge && window.__dndBridge.saveAndExit()", null)
        }
        scope.launch {
            delay(2500)
            if (detailMode) exitDetail(true)
        }
    }

    fun discardAndExit() {
        exitPrompt = false
        AppLog.a("作业 不保存退出")
        webRef?.stopLoading()
        exitDetail(true)
    }

    fun detailBack() {
        if (!detailMode) return
        requestExit()
    }

    LaunchedEffect(detailMode) {
        onDetailOpenChange(detailMode)
        // 详情页期间请求高刷新率（作答页滚动更跟手），退出恢复默认（M93）
        requestDetailHighRefreshRate(context, detailMode)
    }

    // 渲染层切换（M94 实验开关）：改了开发者选项后立刻生效；软件层也能把「白屏」救回来
    LaunchedEffect(hwAccelWeb, webRef) {
        val wv = webRef ?: return@LaunchedEffect
        runCatching {
            wv.setLayerType(if (hwAccelWeb) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_SOFTWARE, null)
            AppLog.a("作业 WebView 渲染层=${if (hwAccelWeb) "硬件" else "软件"}")
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { onDetailOpenChange(false) }
    }

    // 首次进入：先显示上次缓存（只认电脑版 URL 的缓存，旧的手机版缓存丢弃），再拉电脑版数据
    LaunchedEffect(Unit) {
        AppLog.a("作业 打开页面")
        archive = withContext(Dispatchers.IO) { HomeworkArchiveStore.load(context) }
        if (!archive.isEmpty) {
            AppLog.a("作业 归档恢复：课程 ${archive.courses.size} 门 / 作业 ${archive.items.size} 条")
        }
        val cached = withContext(Dispatchers.IO) { HomeworkCache.load(context) }
        cached?.let { (list, at) ->
            val pcOnly = list.filter { it.raw.contains("/work/") }
            if (pcOnly.isNotEmpty()) {
                items = pcOnly
                fetchedAt = at
                // M102：把整表缓存按课程拆进「按课程」缓存，这样重启后只发 1 个课程列表请求，
                // 不用再把每门课的作业列表重新请求一遍（那正是反爬的主要来源）。
                withContext(Dispatchers.IO) {
                    ensurePcWorksCacheLoaded()
                    seedWorksCacheFromItems(pcOnly, at)
                }
            }
        }
        loading = true
        // 上次会话被限流、冷却还没过：进来就提示「去验证」（否则只能看到旧数据且不知道原因）
        if (hwAntiCooldownRemainingMs(System.currentTimeMillis()) > 0L) verifyHint = true
        refresh()
    }

    // 需要登录时：把 WebView 切到电脑版登录页（登录完成后 onPageFinished 会自动刷新列表）
    LaunchedEffect(loginNeeded, webRef) {
        if (!loginNeeded) return@LaunchedEffect
        if (webRef == null) return@LaunchedEffect
        if (!detailMode) openLogin()
    }

    // 需要人机验证时：把 WebView 切到 antispider 验证页（验证完成后自动重试拉取）
    LaunchedEffect(verificationNeeded, webRef) {
        if (!verificationNeeded) return@LaunchedEffect
        if (webRef == null) return@LaunchedEffect
        if (!detailMode) openVerification()
    }

    // 键盘弹出：不改 WebView 高度（避免键盘上方出现一条背景层盖住内容）。
    // 键盘动画开始即拿到估算目标高度：页面与键盘同时滚动避让（M80）；收起时清掉底部预留空间。
    val imeTargetPx by ImeSettledState.imeTargetPx
    LaunchedEffect(imeTargetPx, ImeSettledState.imeAnimDurationMs.value, detailMode, webRef) {
        if (!detailMode) return@LaunchedEffect
        val wv = webRef ?: return@LaunchedEffect
        val cssIme = (imeTargetPx / context.resources.displayMetrics.density).toInt()
        val dur = ImeSettledState.imeAnimDurationMs.value
        val js = "(function(){try{" +
            "if(window.__dndBridge&&window.__dndBridge.ensureCaretVisible){" +
            "window.__dndBridge.ensureCaretVisible($cssIme,true,$dur);return;}" +
            "if(" + cssIme + "<=0)return;" +
            "var a=document.activeElement;if(!a)return;" +
            "if(a.tagName==='IFRAME'){a.scrollIntoView({block:'center'});return;}" +
            "if(a.scrollIntoView)a.scrollIntoView({block:'center'});}catch(e){}})()"
        runCatching { wv.evaluateJavascript(js, null) }
    }
    // 键盘动画结束后用最终高度校准一次（估算偏差大才瞬移，避免二次跳动）
    LaunchedEffect(imeBottomPx, detailMode) {
        if (!detailMode || imeBottomPx <= 0) return@LaunchedEffect
        val cssIme = (imeBottomPx / context.resources.displayMetrics.density).toInt()
        val js = "(function(){try{if(window.__dndBridge&&window.__dndBridge.ensureCaretVisible)" +
            "window.__dndBridge.ensureCaretVisible($cssIme,false,0);}catch(e){}})()"
        runCatching { webRef?.evaluateJavascript(js, null) }
    }

    BackHandler(enabled = detailMode && !exitPrompt) { detailBack() }

    // 深浅色切换：同步给网页前端（新前端 / 旧兜底都实现 theme）
    LaunchedEffect(darkTheme) {
        val wv = webRef ?: return@LaunchedEffect
        val js = "try{if(window.__dndBridge&&window.__dndBridge.theme)window.__dndBridge.theme(" +
            (if (darkTheme) "true" else "false") + ");}catch(e){}"
        runCatching { wv.evaluateJavascript(js, null) }
    }

    fun toggleGroup(name: String) {
        expanded = if (name in expanded) expanded - name else expanded + name
    }

    val nowMs = DevClock.nowMs()
    // M101：不做学期过滤，只按归档状态隐藏 → 分组（每分钟重算一次即可，避免每次重组都扫列表）
    val visibleItems = remember(items, archive) { archive.filter(items) }
    // M108：用户从「已归档」恢复出来、但本身没作业的课程 → 以「0 项」课程分组显示（否则恢复后看不到变化）
    val keptEmptyCourses = remember(archive) {
        archive.keptCourseNames().filter { !archive.isCourseArchived(it) }
    }
    val groups = remember(visibleItems, keptEmptyCourses, nowMs / 60_000L) {
        HomeworkList.groups(visibleItems, nowMs, keptEmptyCourses)
    }
    // 首次进入自动展开「待提交」（没有待提交就不展开，避免一屏已完成）
    LaunchedEffect(groups.size, items.isNotEmpty()) {
        if (!expandedReady && items.isNotEmpty()) {
            expandedReady = true
            groups.firstOrNull { it.bucket == HomeworkBucket.PENDING }?.let { expanded = setOf(it.key) }
            // 首次出数据时回到顶部（分组展开会让首屏从中间开始，连「作业」标题都被顶掉）
            runCatching { listState.scrollToItem(0) }
        }
    }
    val historyCourses = remember(archive) { archive.historyCourses() }
    val historyItems = remember(archive) { archive.historyItems() }
    val historyAutoCourses = remember(archive) { archive.autoCourses.keys }
    val historyCounts = remember(historyCourses, items) {
        historyCourses.associateWith { archive.courseItemCount(items, it) }
    }

    /**
     * 归档/恢复后弹「撤销」提示（Snackbar Short = 4s，满足「至少 1s」）。
     * M102：撤销改成「做一次反向操作」而不是回滚整个状态快照——排队中的旧提示即使晚点被点，
     * 也只会把自己那一条反向恢复，不会把之后的新归档一起抹掉。
     */
    fun snackWithUndo(message: String, undo: () -> Unit) {
        scope.launch {
            val r = snackbarHostState.showSnackbar(message, actionLabel = "撤销", duration = SnackbarDuration.Short)
            if (r == SnackbarResult.ActionPerformed) undo()
        }
    }

    fun archiveCourse(name: String) {
        if (name.isBlank()) return
        persistArchive(archive.archiveCourse(name))
        AppLog.a("作业 归档课程 ${name.take(20)}")
        snackWithUndo("已归档课程「${(demo?.courseName(name) ?: name).take(12)}」") {
            persistArchive(archive.restoreCourse(name))
            AppLog.a("作业 撤销归档课程 ${name.take(20)}")
        }
    }

    fun archiveHomework(item: HomeworkItem) {
        if (item.title.isBlank()) return
        persistArchive(archive.archiveItem(item))
        AppLog.a("作业 归档作业 ${item.course.take(12)} / ${item.title.take(20)}")
        snackWithUndo("已归档「${(demoHomework?.title(item.course, item.title) ?: item.title).take(14)}」") {
            persistArchive(archive.restoreItem(archive.archivedItemKey(item)))
            AppLog.a("作业 撤销归档作业 ${item.title.take(20)}")
        }
    }

    fun restoreCourse(name: String) {
        val wasAuto = archive.isAutoArchived(name)
        persistArchive(archive.restoreCourse(name))
        AppLog.a("作业 恢复课程 ${name.take(20)}")
        snackWithUndo("已恢复课程「${(demo?.courseName(name) ?: name).take(12)}」") {
            persistArchive(
                if (wasAuto) archive.revertManualizeToAuto(name) else archive.archiveCourse(name)
            )
            AppLog.a("作业 撤销恢复课程 ${name.take(20)}")
        }
    }

    /**
     * M107：自动归档的课程（没作业）右滑改成**手动归档**——之后不再抓取、也不再 7 天复查；
     * 撤销则退回自动归档状态（重新按 7 天复查）。
     */
    fun manualizeAutoCourse(name: String) {
        if (name.isBlank()) return
        persistArchive(archive.archiveCourse(name))
        AppLog.a("作业 自动归档转手动归档 ${name.take(20)}")
        snackWithUndo("已改为手动归档「${(demo?.courseName(name) ?: name).take(12)}」") {
            persistArchive(archive.revertManualizeToAuto(name))
            AppLog.a("作业 撤销手动归档 ${name.take(20)}")
        }
    }

    fun restoreHomework(a: ArchivedHomework) {
        persistArchive(archive.restoreItem(a.key))
        AppLog.a("作业 恢复作业 ${a.key.take(30)}")
        snackWithUndo("已恢复「${(demoHomework?.title(a.course, a.title) ?: a.title).take(14)}」") {
            persistArchive(archive.archiveItem(a.course, a.title))
            AppLog.a("作业 撤销恢复作业 ${a.key.take(30)}")
        }
    }

    fun restoreAllArchived() {
        if (archive.isEmpty) return
        val before = archive
        persistArchive(archive.clear())
        AppLog.a("作业 恢复全部归档：课程 ${before.courses.size} 门 / 作业 ${before.items.size} 条")
        snackWithUndo("已恢复全部归档") {
            persistArchive(archive + before)
            AppLog.a("作业 撤销恢复全部归档")
        }
    }

    fun buildWebView(ctx: android.content.Context): WebView = WebView(ctx).apply {
        // 默认硬件层（M95：用户实测本机可用、滚动更顺）；旧版 HyperOS 4 曾因硬件层整窗白屏，
        // 现在保留开发者选项开关，白屏时可回退软件层。
        setLayerType(if (hwAccelWeb) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_SOFTWARE, null)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.userAgentString = PC_UA
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        // 作业/作答页全为学习通 https 页面：混合内容一律不加载，避免 http 子资源被中间人替换
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val self = this
        addJavascriptInterface(
            DndJsBridge(
                currentUrl = { urlHolder.value },
                onLog = { msg -> AppLog.a("作业桥 ${msg.take(2000)}") },
                onToast = { msg -> mainHandler.post { toast(msg.take(80)) } },
                // 页面请求退出时走与返回键相同的脏检查：未保存的作答不能因页面信号被静默丢弃
                onExit = { mainHandler.post { if (detailMode) requestExit() } },
                onHideKeyboard = {
                    mainHandler.post {
                        runCatching {
                            val imm = ctx.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                                as? android.view.inputmethod.InputMethodManager
                            imm?.hideSoftInputFromWindow(self.windowToken, 0)
                        }
                    }
                },
                onSubmitted = {
                    mainHandler.post {
                        // 提交后状态变化：清掉作业列表短时缓存，返回列表时立刻按新状态拉取（M93）
                        pcWorksCache.clear()
                        pcWorksCacheByName.clear()
                        scope.launch(Dispatchers.IO) { HomeworkWorksCache.clear(ctx) }
                        fetchedAt = 0L
                        AppLog.a("作业 已提交，清理列表缓存")
                    }
                }
            ),
            "DndBridge"
        )
        // 电脑版页面里点附件/图片的「下载」：交给系统下载器（带 Cookie，通知栏可打开）
        setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            if (url.startsWith("http")) enqueuePcDownload(ctx, url, contentDisposition, mimeType)
        }
        webChromeClient = object : WebChromeClient() {
            /**
             * 页面里真正的 `<input type=file>`（图片/附件上传）走这里：弹 App 自己的「选择来源」
             * （拍照 / 相册 / 文件），accept 与多选跟随页面声明；选完由页面自己上传。
             */
            override fun onShowFileChooser(
                webView: WebView,
                callback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                pickPrompt?.let { cancelPick(it) }
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = callback
                val params = fileChooserParams
                val mime = normalizeAcceptMime(params?.acceptTypes)
                val multiple = params?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                AppLog.a("作业 fileChooser mime=$mime capture=${params?.isCaptureEnabled == true} multiple=$multiple")
                pendingCaptureFile = null
                // 先收起键盘并让网页失焦：否则「选择来源」面板会从键盘上方（屏幕中间）滑出，
                // 关闭面板后已收起的键盘还会再弹回来（2026-10-25 用户反馈）
                runCatching {
                    val imm = ctx.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                        as? android.view.inputmethod.InputMethodManager
                    imm?.hideSoftInputFromWindow(webView.windowToken, 0)
                    (ctx as? Activity)?.currentFocus?.let { imm?.hideSoftInputFromWindow(it.windowToken, 0) }
                    webView.clearFocus()
                    webView.evaluateJavascript(
                        "(function(){try{var a=document.activeElement;if(a&&a.blur)a.blur();}catch(e){}})()",
                        null
                    )
                }
                // 等键盘收起动画基本结束再出面版，避免面板从屏幕中间往下滑
                webView.postDelayed({
                    if (detailMode) {
                        pickPrompt = PickPrompt(
                            kind = if (mime.startsWith("image/")) "image" else "file",
                            multiple = multiple
                        )
                    } else {
                        fileChooserCallback?.onReceiveValue(null)
                        fileChooserCallback = null
                    }
                }, 180)
                return true
            }

            /** 页面 alert（提交成功/失败等提示）转成 App Toast。 */
            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                if (!message.isNullOrBlank()) toast(message.take(200))
                runCatching { result?.confirm() }
                return true
            }

            /** 页面 confirm（如「确认提交作业？」）转成 App 原生对话框。 */
            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                if (message.isNullOrBlank() || result == null) return false
                jsDialog?.result?.let { runCatching { it.cancel() } }
                jsDialog = JsConfirmState(message, result)
                return true
            }

            /** 页面 prompt：不支持输入，提示后取消，避免页面卡住。 */
            override fun onJsPrompt(
                view: WebView?, url: String?, message: String?, defaultValue: String?, result: JsPromptResult?
            ): Boolean {
                if (!message.isNullOrBlank()) toast(message.take(120))
                runCatching { result?.cancel() }
                return true
            }

            /** 页面 beforeunload：系统默认会弹「确认离开」对话框（重新进入作答页时会闪出来），直接允许离开。 */
            override fun onJsBeforeUnload(
                view: WebView?, url: String?, message: String?, result: JsResult?
            ): Boolean {
                AppLog.a("作业 beforeunload 自动离开")
                runCatching { result?.confirm() }
                return true
            }

            /** 详情页标题跟随页面；演示模式下页面标题是真实作业名，不覆盖已替换的演示标题。 */
            override fun onReceivedTitle(view: WebView, title: String?) {
                if (detailMode && !demoTitleMasked && !title.isNullOrBlank() && title != "作业") detailTitle = title
            }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url.toString()
                // 页面内只放行 http(s)；intent://、chaoxing:// 等交给系统/忽略，避免跳出本页
                return !(u.startsWith("http://") || u.startsWith("https://"))
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                urlHolder.value = url
                // 详情页内的主框架跳转（提交后跳到 /work/prompt、点「修改答案」回作答页等）：
                // 加载期间先把 WebView 藏起来，等新前端注入完成再显示，
                // 否则会先闪一下电脑版原生页面（M91 用户反馈）。
                if (detailMode) detailLoading = true
            }

            override fun onPageFinished(view: WebView, url: String) {
                CookieManager.getInstance().flush()
                urlHolder.value = url
                if (verificationNeeded) {
                    if (url.contains("antispider")) {
                        AppLog.a("作业 等待安全验证")
                        return
                    }
                    verificationNeeded = false
                    hwClearAntiCooldown()   // 验证通过了：清冷却，立刻重试（不等 15 分钟）
                    AppLog.a("作业 安全验证完成，稍后重试拉取")
                    view.postDelayed({ refresh(force = true) }, 1500)
                    return
                }
                if (url.contains("passport2.chaoxing.com") || url.contains("/login")) {
                    loginNeeded = true
                    loading = false
                    loadFailed = false
                    detailLoading = false
                    view.scrollTo(0, 0)
                    injectLoginPage(view)
                    AppLog.a("作业 需要登录")
                    if (manualRefresh) {
                        manualRefresh = false
                        toast("登录已过期，请重新登录")
                    }
                    return
                }
                if (!url.contains("chaoxing.com")) {
                    if (detailMode) detailLoading = false
                    return
                }
                val wasLogin = loginNeeded
                loginNeeded = false
                if (wasLogin) view.scrollTo(0, 0)
                if (loginResumeDetail) {
                    loginResumeDetail = false
                    val target = detailUrl
                    if (detailMode && target.isNotBlank()) {
                        AppLog.a("作业 登录完成，继续作答页")
                        detailLoading = true
                        detailReady = false
                        view.settings.userAgentString = PC_UA
                        view.loadUrl(target)
                    }
                    return
                }
                if (detailMode) {
                    when (pcPageKind(url)) {
                        "dowork", "preview", "prompt" -> {
                            detailReady = true
                            AppLog.a("作业 PC 页类型=${pcPageKind(url)} host=${urlBrief(url)}")
                            injectPcPage(view) {
                                clearDetailHistoryOnce(view)
                                view.postDelayed({ if (detailMode) detailLoading = false }, 250)
                            }
                        }
                        "task" -> view.postDelayed({
                            // 入口页可能还在服务端跳转：稍等，仍停在入口页再判定
                            if (detailMode && !detailReady && pcPageKind(urlHolder.value) == "task") {
                                probeDetailPage(view)
                            } else if (detailMode) {
                                detailLoading = false
                            }
                        }, 2500)
                        else -> {
                            if (detailReady) {
                                // 「查看详情」（/work/view）等非作答页：
                                // 从附件/文档预览返回时也要重新注入新前端，否则会显示电脑版原始页面（M92）
                                AppLog.a("作业 PC 其它页面 host=${urlBrief(url)}")
                                if (urlHolder.value.contains("/work/view")) {
                                    injectPcPage(view) {
                                        clearDetailHistoryOnce(view)
                                        view.postDelayed({ if (detailMode) detailLoading = false }, 120)
                                    }
                                } else {
                                    injectLegacyPcPage(view) {
                                        view.postDelayed({ if (detailMode) detailLoading = false }, 120)
                                    }
                                }
                            } else {
                                view.postDelayed({
                                    if (detailMode && !detailReady) probeDetailPage(view)
                                }, 800)
                            }
                        }
                    }
                    return
                }
                // 列表态：刚完成登录（从登录页回到 chaoxing 页面）→ 自动刷新电脑版数据
                if (wasLogin) {
                    AppLog.a("作业 登录完成，刷新列表")
                    refresh(force = true)
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                if (detailMode) {
                    AppLog.w("dndtimetable", "作业 作答页加载失败 code=${error.errorCode}")
                    failDetail("网络错误 ${error.errorCode}")
                    return
                }
                loading = false
                loadFailed = true
                AppLog.w("dndtimetable", "作业 页面加载失败 code=${error.errorCode}")
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: android.webkit.WebResourceResponse
            ) {
                if (!request.isForMainFrame || !detailMode || detailReady) return
                if (errorResponse.statusCode < 400) return
                AppLog.a("作业 作答页 HTTP ${errorResponse.statusCode} host=${urlBrief(urlHolder.value)}")
                failDetail("HTTP ${errorResponse.statusCode}")
            }

            override fun onRenderProcessGone(
                view: WebView,
                detail: android.webkit.RenderProcessGoneDetail
            ): Boolean {
                AppLog.w("dndtimetable", "作业 WebView 渲染进程异常退出")
                loading = false
                loadFailed = true
                detailLoading = false
                detailMode = false
                detailReady = false
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = null
                pendingCaptureFile = null
                pickPrompt = null
                jsDialog?.result?.let { runCatching { it.cancel() } }
                jsDialog = null
                view.destroy()
                webRef = null
                return true
            }
        }
        webRef = this
    }

    val header: @Composable () -> Unit = {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "作业",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                IconButton({ refresh(notify = true) }, Modifier.size(40.dp)) {
                    // 首屏加载 / 刷新 / 后台补抓期间都转，点下去能立刻确认
                    SpinningRefreshIcon(
                        spinning = loading || refreshing,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                Box {
                    IconButton({ menuOpen = true }, Modifier.size(40.dp)) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = "更多")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(if (fetchedAt > 0) "更新于 ${formatTime(fetchedAt)}" else "尚未更新", fontSize = 12.sp) },
                            enabled = false,
                            onClick = {}
                        )
                        DropdownMenuItem(
                            text = { Text("用浏览器打开") },
                            onClick = { menuOpen = false; openInBrowser() }
                        )
                        DropdownMenuItem(
                            text = { Text("退出登录", color = MaterialTheme.colorScheme.error) },
                            onClick = { menuOpen = false; showLogoutDialog = true }
                        )
                    }
                }
            }
            // M102：被学习通限流时给一条轻提示（不强占整屏），点「去验证」再进人机验证页
            if (verifyHint && !verificationNeeded && !loginNeeded) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "部分课程被学习通限流，数据可能不是最新",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton({
                        AppLog.a("作业 用户点击去验证")
                        verificationNeeded = true
                    }) { Text("去验证", fontSize = 13.sp) }
                }
            }
        }
    }

    /** 详情态顶栏：返回 + 标题 +（低频）用浏览器打开。 */
    val detailHeader: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton({ detailBack() }, Modifier.size(40.dp)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
            }
            Text(
                detailTitle.ifBlank { "作业详情" },
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Box {
                IconButton({ detailMenuOpen = true }, Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "更多")
                }
                DropdownMenu(expanded = detailMenuOpen, onDismissRequest = { detailMenuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("用浏览器打开") },
                        onClick = { detailMenuOpen = false; openDetailInBrowser() }
                    )
                }
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (detailMode) {
            detailHeader()
            if (detailLoading) {
                LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            }
        } else if (verificationNeeded) {
            // 反爬人机验证：只保留一行轻量标题 + 重试按钮，整屏给验证页
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("安全验证", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                IconButton({
                    verificationNeeded = false
                    hwClearAntiCooldown()   // 用户手动重试：不等冷却
                    refresh(notify = true, force = true)
                }, Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "重试", tint = MaterialTheme.colorScheme.primary)
                }
            }
        } else if (loginNeeded) {
            // 登录态：只保留一行轻量标题（登录页本身自带完整 UI，不再叠「作业」大标题与说明文案）
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("登录学习通", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                IconButton({ webRef?.reload() }, Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
        Box(
            Modifier.weight(1f).fillMaxWidth()
        ) {
            if (!detailMode && !loginNeeded && !verificationNeeded) {
                HomeworkListBody(
                    header = header,
                    groups = groups,
                    expanded = expanded,
                    loading = loading,
                    nowMs = nowMs,
                    listState = listState,
                    historyCourses = historyCourses,
                    historyItems = historyItems,
                    historyCounts = historyCounts,
                    historyAutoCourses = historyAutoCourses,
                    historyOpen = historyOpen,
                    demo = demo,
                    demoHomework = demoHomework,
                    onToggle = { toggleGroup(it) },
                    onToggleHistory = { historyOpen = !historyOpen },
                    onRefresh = { refresh(notify = true) },
                    onOpenBrowser = { openInBrowser() },
                    onOpenDetail = { openDetail(it) },
                    onArchiveCourse = { archiveCourse(it) },
                    onArchiveItem = { archiveHomework(it) },
                    onRestoreCourse = { restoreCourse(it) },
                    onRestoreItem = { restoreHomework(it) },
                    onManualizeAutoCourse = { manualizeAutoCourse(it) },
                    onRestoreAll = { restoreAllArchived() }
                )
            }
            // 归档/恢复的提示（带「撤销」）：贴底但要避开悬浮底栏（列表底部预留 96dp）
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 16.dp, end = 16.dp, bottom = 104.dp)
            )
            // 同一个 WebView 实例：列表态收成 1dp 仍保持 attach（0dp 在部分 ROM 不渲染）；登录/详情态全屏。
            // 详情加载中先隐藏，加载完再显示。
            AndroidView(
                factory = { ctx -> buildWebView(ctx) },
                update = { wv ->
                    wv.visibility = if (detailMode && detailLoading) View.INVISIBLE else View.VISIBLE
                },
                onRelease = { wv ->
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = null
                    pendingCaptureFile?.let { runCatching { it.delete() } }
                    pendingCaptureFile = null
                    pickPrompt = null
                    jsDialog?.result?.let { runCatching { it.cancel() } }
                    jsDialog = null
                    CookieManager.getInstance().flush()
                    wv.destroy()
                },
                modifier = when {
                    detailMode || loginNeeded || verificationNeeded -> Modifier.fillMaxSize()
                    // 放右下角，避免顶部出现一条 1dp 的 WebView 线
                    else -> Modifier.align(Alignment.BottomStart).size(1.dp)
                }
            )
        }
    }

    // 「选择来源」：底部面板（拍照 / 相册 / 文件）
    val prompt = pickPrompt
    if (prompt != null) {
        ModalBottomSheet(
            onDismissRequest = { cancelPick(prompt) },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            dragHandle = null,
            contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
        ) {
            SheetTitle(if (prompt.kind == "file") "选择文件" else "选择图片来源")
            if (prompt.kind != "file") {
                SheetRow("拍照") { launchPickSource("camera") }
                SheetRow("从相册选择") { launchPickSource("album") }
                SheetRow("选择文件（图片）") { launchPickSource("file") }
            } else {
                SheetRow("选择文件（任意格式）") { launchPickSource("file") }
            }
            SheetRow("取消") { cancelPick(prompt) }
            Spacer(Modifier.height(20.dp))
        }
    }

    // 作答中返回：底部面板（保存并退出 / 不保存 / 取消）
    if (exitPrompt) {
        ModalBottomSheet(
            onDismissRequest = { exitPrompt = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            dragHandle = null,
            contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
        ) {
            SheetTitle("是否退出答题？")
            SheetRow("保存并退出") { saveAndExit() }
            SheetRow("不保存", color = MaterialTheme.colorScheme.error) { discardAndExit() }
            SheetRow("取消") { exitPrompt = false }
            Spacer(Modifier.height(20.dp))
        }
    }

    // 页面 confirm（提交确认/退出确认等）转成 App 原生对话框
    val jsDlg = jsDialog
    if (jsDlg != null) {
        AlertDialog(
            onDismissRequest = {
                jsDialog = null
                runCatching { jsDlg.result.cancel() }
            },
            title = { Text("学习通提示") },
            text = { Text(jsDlg.message) },
            confirmButton = {
                TextButton({
                    jsDialog = null
                    runCatching { jsDlg.result.confirm() }
                }) { Text("确定") }
            },
            dismissButton = {
                TextButton({
                    jsDialog = null
                    runCatching { jsDlg.result.cancel() }
                }) { Text("取消") }
            }
        )
    }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text("退出学习通登录") },
            text = {
                Text(
                    "将清除本机学习通登录态与作业缓存。注意：会同时退出「教务网页导入」的登录（两者共用 WebView 登录态）。",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton({
                    showLogoutDialog = false
                    logout()
                }) { Text("退出") }
            },
            dismissButton = { TextButton({ showLogoutDialog = false }) { Text("取消") } }
        )
    }
}
