@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package com.dndtimetable.ui

import com.dndtimetable.system.AppLog

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.view.View
import android.webkit.CookieManager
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
import androidx.core.content.FileProvider
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.dndtimetable.data.HomeworkCache
import com.dndtimetable.domain.HomeworkBucket
import com.dndtimetable.domain.HomeworkGroup
import com.dndtimetable.domain.HomeworkItem
import com.dndtimetable.domain.HomeworkList
import com.dndtimetable.system.DevClock
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------------- 学习通作业（只读） ----------------
private const val HOMEWORK_URL = "https://mooc1-api.chaoxing.com/work/stu-work#chaoxing-assignment"

/** 学习通 H5 是移动页：固定手机 Chrome UA（与教务导入的桌面 UA 不同）。 */
private const val HOMEWORK_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

/**
 * 学习通作业页的「继续答题」等按钮通过 App 原生桥（processOpenUrl）跳转；
 * 纯 WebView 里该桥不存在，会点了没反应。这里把桥改写成同窗口导航（只放行 http(s)）。
 */
private const val NAV_BRIDGE_JS = """(function(){
  window.processOpenUrl = function(u){ if(u && /^https?:/i.test(u)) location.href = u; };
  window.open = function(u){ if(u && /^https?:/i.test(u)) location.href = u; return null; };
})()"""

/**
 * 从「我的作业」页面提取 4 个字段 + 行内全文（含页面展示的发布日期，用于学期归属判断）。
 * - 必须**同步**返回（evaluateJavascript 不等待 Promise）；
 * - 主文档优先，取不到再试同源 iframe；页面没渲染完由 Kotlin 侧延时重试；
 * - 返回 JSON.stringify(list)，Kotlin 侧 [HomeworkList.parseJs] 解两层编码。
 */
private const val EXTRACT_JS = """(function(){
  function t(e){return e?(e.textContent||'').replace(/\s+/g,' ').trim():''}
  // 课程名补全：页面上的课程名会被截断成「《计信学院-大...》」，用课程列表 JSON 的 id→完整名映射补全。
  // 同源同步 XHR（只求快、失败就退回页面文本）；课程列表接口失败不影响作业列表本身。
  function courseMap(){
    var map={};
    try{
      var xhr=new XMLHttpRequest();
      xhr.open('GET','https://mooc1-api.chaoxing.com/mycourse/backclazzdata?view=json&mcode=',false);
      xhr.send(null);
      if(xhr.status>=200&&xhr.status<300){
        var data=JSON.parse(xhr.responseText||'{}');
        var list=(data&&data.channelList)||[];
        for(var i=0;i<list.length;i++){
          var c=list[i]&&list[i].content;if(!c)continue;
          var cs=(c.course&&c.course.data)||[];
          for(var j=0;j<cs.length;j++){var x=cs[j];if(x&&x.id&&x.name){map[String(x.id)]=x.name;}}
        }
      }
    }catch(e){}
    return map;
  }
  function rows(doc,map){
    var out=[];var rs=doc.querySelectorAll('#chaoxing-assignment-wrapper ul.nav > li');
    if(!rs.length)rs=doc.querySelectorAll('ul.nav > li');
    for(var i=0;i<rs.length;i++){
      var li=rs[i];var o=li.querySelector('div[role="option"]');if(!o)continue;
      var title=t(o.querySelector('p'));
      var raw=li.getAttribute('data')||'';
      if(!title&&raw.indexOf('taskrefId')<0)continue;
      var cid='';
      try{var u=new URL(raw,location.origin);cid=u.searchParams.get('courseId')||'';}catch(e){}
      var course=(map[cid]||t(o.querySelector('span:nth-of-type(2)')));
      out.push({title:title,status:t(o.querySelector('span:nth-of-type(1)')),
        course:course,leftTime:t(o.querySelector('.fr')),raw:raw,rowText:t(li)});
    }
    return out;
  }
  var map=courseMap();
  var list=rows(document,map);
  if(!list.length){
    try{
      var fs=document.querySelectorAll('iframe');
      for(var j=0;j<fs.length;j++){
        try{var sub=rows(fs[j].contentDocument,map);if(sub.length){list=sub;break;}}catch(e){}
      }
    }catch(e){}
  }
  return JSON.stringify(list);
})()"""

/**
 * 学习通作业页（只读聚合）：
 * WebView 打开学习通「我的作业」页 → 用户自己登录（仅首次）→ 注入同步 JS 取
 * 课程/作业/状态/剩余时间/行内日期 → 本地 JSON 缓存 + 分组展示。
 *
 * 滚动/吸顶：标题栏随内容滚走；已展开分组的标题在滚过顶部后**层叠吸附**在顶部
 * （待提交、已完成可同时吸顶）；新分组标题吸附后自动展开；点击标题可收起。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HomeworkScreen(
    vm: MainViewModel,
    onDetailOpenChange: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val courses by vm.courses.collectAsState()
    val semester by vm.semester.collectAsState()
    val courseNames = remember(courses) { courses.map { it.name } }
    val semesterStart = semester?.startEpochDay

    var items by remember { mutableStateOf<List<HomeworkItem>>(emptyList()) }
    var fetchedAt by remember { mutableStateOf(0L) }
    var loading by remember { mutableStateOf(true) }
    var loginNeeded by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    var webRef by remember { mutableStateOf<WebView?>(null) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    var hashForced by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedReady by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    // 详情态：复用同一个 WebView 全屏展示学习通官方作业页（信息页/作答页），不改写页面内容
    var detailMode by remember { mutableStateOf(false) }
    var detailTitle by remember { mutableStateOf("") }
    var detailUrl by remember { mutableStateOf("") }
    var detailLoading by remember { mutableStateOf(false) }
    var detailMenuOpen by remember { mutableStateOf(false) }
    // 只有用户手动点刷新/重试时才提示成功/失败（自动加载不打扰）
    var manualRefresh by remember { mutableStateOf(false) }

    // 网页里的「拍照/图片/附件」入口：给「选择文件 + 拍照」双入口
    var fileChooserCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    var pendingCaptureFile by remember { mutableStateOf<File?>(null) }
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
    LaunchedEffect(detailMode) { onDetailOpenChange(detailMode) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { onDetailOpenChange(false) }
    }

    LaunchedEffect(Unit) {
        AppLog.a("作业 打开页面")
        val cached = withContext(Dispatchers.IO) { HomeworkCache.load(context) }
        cached?.let { (list, at) ->
            items = list
            fetchedAt = at
            loading = true
        }
    }

    fun toast(msg: String) {
        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    fun extract(view: WebView, attempt: Int) {
        view.evaluateJavascript(EXTRACT_JS) { raw ->
            val list = HomeworkList.parseJs(raw)
            if (list.isNotEmpty()) {
                val now = DevClock.nowMs()
                items = list
                fetchedAt = now
                loading = false
                loginNeeded = false
                loadFailed = false
                scope.launch(Dispatchers.IO) { HomeworkCache.save(context, list, now) }
                AppLog.a("作业 拉取成功 ${list.size} 条")
                if (manualRefresh) {
                    manualRefresh = false
                    toast("已刷新 ${list.size} 项")
                }
            } else if (attempt < 2) {
                // 页面可能还没渲染完（SPA/慢网）：延时重试两次
                view.postDelayed({ extract(view, attempt + 1) }, 700)
            } else {
                loading = false
                loadFailed = true
                AppLog.w("dndtimetable", "作业 页面未解析出列表（可能改版或登录失效）")
                if (manualRefresh) {
                    manualRefresh = false
                    toast("刷新失败，请检查网络或登录")
                }
            }
        }
    }

    fun refresh(notify: Boolean = false) {
        loading = true
        loadFailed = false
        hashForced = false
        manualRefresh = notify
        webRef?.reload()
    }

    fun openInBrowser() {
        AppLog.a("作业 用浏览器打开")
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(HOMEWORK_URL))) }
    }

    fun logout() {
        CookieManager.getInstance().removeAllCookies(ValueCallback {
            CookieManager.getInstance().flush()
            HomeworkCache.clear(context)
            items = emptyList()
            fetchedAt = 0L
            loading = false
            loginNeeded = true
            loadFailed = false
            hashForced = false
            webRef?.loadUrl(HOMEWORK_URL)
            AppLog.a("作业 退出登录并清除本地缓存")
        })
    }

    /** 详情页用浏览器打开（登录态在浏览器里可能没有，仅兜底）。 */
    fun openDetailInBrowser() {
        val u = webRef?.url ?: detailUrl
        AppLog.a("作业 详情用浏览器打开")
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }
    }

    /** 打开学习通官方作业页：直接用列表行缓存的 raw（移动版信息页，可再进作答页）。 */
    fun openDetail(item: HomeworkItem) {
        val raw = item.raw.trim()
        if (!(raw.startsWith("http://") || raw.startsWith("https://"))) {
            AppLog.w("dndtimetable", "作业详情 raw 不可用，刷新列表后重试")
            refresh()
            toast("列表数据较旧，请稍后重试")
            return
        }
        AppLog.a("作业 打开详情 ${item.title.take(20)}")
        detailTitle = item.title.ifBlank { "作业详情" }
        detailUrl = raw
        detailLoading = true
        detailMode = true
        hashForced = true   // 详情态禁止「补 hash 回列表」逻辑
        webRef?.stopLoading()
        webRef?.loadUrl(raw)
    }

    /** 退出详情并回列表（reloadList=false 表示当前页面已是列表，不必重复加载）。 */
    fun exitDetail(reloadList: Boolean = true) {
        if (!detailMode) return
        detailMode = false
        detailLoading = false
        detailUrl = ""
        AppLog.a("作业 退出详情")
        if (reloadList) {
            loading = true
            loadFailed = false
            hashForced = false
            webRef?.loadUrl(HOMEWORK_URL)
        }
    }

    /** 详情内返回：优先走网页历史；已回到列表则退出详情并刷新。 */
    fun detailBack() {
        val wv = webRef
        if (wv == null) {
            exitDetail(false)
            return
        }
        val u = wv.url.orEmpty()
        if (u.contains("chaoxing-assignment")) {
            exitDetail(false)
            refresh()
            return
        }
        // 网页历史上一页就是列表页：直接回原生列表，不 goBack（避免闪一下「我的作业」）
        val prevUrl = runCatching {
            val hist = wv.copyBackForwardList()
            if (hist != null && hist.currentIndex > 0) hist.getItemAtIndex(hist.currentIndex - 1)?.url else null
        }.getOrNull()
        if (!prevUrl.isNullOrBlank() && prevUrl.contains("chaoxing-assignment")) {
            exitDetail(true)
            return
        }
        if (wv.canGoBack()) {
            detailLoading = false   // 允许回到列表页完成后自动退出详情
            wv.goBack()
        } else {
            exitDetail(true)
        }
    }

    BackHandler(enabled = detailMode) { detailBack() }

    fun toggleGroup(name: String) {
        expanded = if (name in expanded) expanded - name else expanded + name
    }

    val nowMs = DevClock.nowMs()
    // 每分钟重算一次分组即可（避免每次重组都扫列表）
    val groups = remember(items, courseNames, semesterStart, nowMs / 60_000L) {
        HomeworkList.groups(items, nowMs, courseNames, semesterStart)
    }
    LaunchedEffect(groups, loading) {
        if (!expandedReady && items.isNotEmpty()) {
            expandedReady = true
            groups.firstOrNull()?.let { expanded = setOf(it.bucket.name) }
        }
    }

    fun buildWebView(ctx: android.content.Context): WebView = WebView(ctx).apply {
        // HyperOS 4/Android 17 硬件层会让整个窗口变白：软件层渲染（与教务网页导入一致）
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.userAgentString = HOMEWORK_UA
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        webChromeClient = object : WebChromeClient() {
            /**
             * 作答页的「拍照」输入默认只会拉起相机；这里改成「选择文件 + 拍照」双入口，
             * 用户可以直接从相册/文件里选（页面要求多张时也支持多选）。
             */
            override fun onShowFileChooser(
                webView: WebView,
                callback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = callback
                return try {
                    val params = fileChooserParams
                    val accept = params?.acceptTypes?.firstOrNull { it.isNotBlank() } ?: "*/*"
                    val mime = accept.takeIf { it.contains("/") } ?: "*/*"
                    val pick = Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = mime
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params?.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
                    }
                    val chooser = Intent.createChooser(pick, null)
                    if (params?.isCaptureEnabled == true || mime.startsWith("image/")) {
                        val dir = File(context.cacheDir, "share").apply { mkdirs() }
                        val f = File(dir, "capture_${System.currentTimeMillis()}.jpg")
                        pendingCaptureFile = f
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                        val cam = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                            putExtra(MediaStore.EXTRA_OUTPUT, uri)
                            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(cam))
                    } else {
                        pendingCaptureFile = null
                    }
                    fileChooserLauncher.launch(chooser)
                    true
                } catch (e: Throwable) {
                    pendingCaptureFile = null
                    fileChooserCallback = null
                    callback.onReceiveValue(null)
                    AppLog.w("dndtimetable", "作业 选择文件失败 ${e.javaClass.simpleName}")
                    false
                }
            }

            /** 详情页标题跟随后者（列表页标题会覆盖成「作业」，不采用）。 */
            override fun onReceivedTitle(view: WebView, title: String?) {
                if (detailMode && !title.isNullOrBlank() && title != "作业") detailTitle = title
            }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url.toString()
                // 页面内只放行 http(s)；intent://、chaoxing:// 等交给系统/忽略，避免跳出本页
                return !(u.startsWith("http://") || u.startsWith("https://"))
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                // 详情态里导航回列表页：立刻切回原生列表，避免闪一下学习通「我的作业」页面
                if (detailMode && !detailLoading && url.contains("chaoxing-assignment")) {
                    detailMode = false
                    AppLog.a("作业 详情返回列表")
                    loading = true
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                CookieManager.getInstance().flush()
                if (url.contains("passport2.chaoxing.com") || url.contains("/login")) {
                    loginNeeded = true
                    loading = false
                    loadFailed = false
                    detailLoading = false
                    AppLog.a("作业 需要登录")
                    if (manualRefresh) {
                        manualRefresh = false
                        toast("登录已过期，请重新登录")
                    }
                    return
                }
                if (!url.contains("chaoxing.com")) return
                loginNeeded = false
                if (detailMode) {
                    if (url.contains("chaoxing-assignment")) {
                        // 旧列表页迟到的加载完成（刚点开详情时）：忽略，别把详情踢回列表
                        if (detailLoading) return
                        // 网页自己回到了列表：退出详情并重新加载列表拿最新状态
                        detailMode = false
                        detailLoading = false
                        AppLog.a("作业 详情返回列表")
                        loading = true
                        hashForced = false
                        view.loadUrl(HOMEWORK_URL)
                    } else {
                        detailLoading = false
                        // 学习通页面的「继续答题」等按钮走 App 原生桥，改写成同窗口导航
                        view.evaluateJavascript(NAV_BRIDGE_JS) {}
                    }
                    return
                }
                // 登录回跳的 refer 不带锚点：补一次带 #chaoxing-assignment 的加载再抓
                if (!hashForced && !url.contains("chaoxing-assignment")) {
                    hashForced = true
                    view.loadUrl(HOMEWORK_URL)
                    return
                }
                extract(view, 0)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    loading = false
                    detailLoading = false
                    loadFailed = true
                    AppLog.w("dndtimetable", "作业 页面加载失败 code=${error.errorCode}")
                }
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
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = null
                view.destroy()
                webRef = null
                return true
            }
        }
        webRef = this
        loadUrl(HOMEWORK_URL)
    }

    val header: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "作业",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            IconButton({ refresh(notify = true) }, Modifier.size(40.dp)) {
                Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = MaterialTheme.colorScheme.primary)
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

    Column(Modifier.fillMaxSize().imePadding()) {
        if (detailMode) {
            detailHeader()
            if (detailLoading) {
                LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            }
        } else if (loginNeeded) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                header()
                Text("请先登录学习通", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (!detailMode && !loginNeeded) {
                HomeworkListBody(
                    header = header,
                    groups = groups,
                    expanded = expanded,
                    loading = loading,
                    nowMs = nowMs,
                    onToggle = { toggleGroup(it) },
                    onRefresh = { refresh(notify = true) },
                    onOpenBrowser = { openInBrowser() },
                    onOpenDetail = { openDetail(it) }
                )
            }
            // 同一个 WebView 实例：列表态收成 1dp 仍保持 attach（0dp 在部分 ROM 不渲染）；登录/详情态全屏。
            // 详情加载中先隐藏（避免闪一下学习通「我的作业」列表），加载完再显示。
            AndroidView(
                factory = { ctx -> buildWebView(ctx) },
                update = { wv ->
                    wv.visibility = if (detailMode && detailLoading) View.INVISIBLE else View.VISIBLE
                },
                onRelease = { wv ->
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = null
                    CookieManager.getInstance().flush()
                    wv.destroy()
                },
                modifier = when {
                    detailMode || loginNeeded -> Modifier.fillMaxSize()
                    // 放右下角，避免顶部出现一条 1dp 的 WebView 线
                    else -> Modifier.align(Alignment.BottomStart).size(1.dp)
                }
            )
        }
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

/**
 * 列表主体：分组标题单层吸顶——当前浏览到哪个分组，哪个分组的标题就固定在顶部；
 * 下一分组标题滚动到顶部时替换它。不自动展开，点击标题才展开/收起。
 */
@Composable
private fun HomeworkListBody(
    header: @Composable () -> Unit,
    groups: List<HomeworkGroup>,
    expanded: Set<String>,
    loading: Boolean,
    nowMs: Long,
    onToggle: (String) -> Unit,
    onRefresh: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenDetail: (HomeworkItem) -> Unit
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp)
    ) {
        item(key = "header") { header() }
        if (groups.isEmpty()) {
            item(key = "empty") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    Text(
                        if (loading) "正在打开学习通…" else "没读到作业列表",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp
                    )
                    if (!loading) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button({ onRefresh() }) { Text("重试") }
                            OutlinedButton({ onOpenBrowser() }) { Text("用浏览器打开") }
                        }
                    }
                }
            }
        } else {
            groups.forEach { group ->
                val open = group.bucket.name in expanded
                stickyHeader(key = "gh_${group.bucket.name}") {
                    HomeworkGroupHeader(
                        group = group,
                        expanded = open,
                        onToggle = { onToggle(group.bucket.name) }
                    )
                }
                item(key = "gc_${group.bucket.name}") {
                    AnimatedVisibility(
                        visible = open,
                        enter = expandVertically(animationSpec = tween(200)),
                        exit = shrinkVertically(animationSpec = tween(160))
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(bottom = 4.dp)
                        ) {
                            group.items.forEach { HomeworkRow(it, group.bucket, nowMs, onOpenDetail) }
                        }
                    }
                }
            }
        }
    }
}

/** 分组栏：标题在左，数量与展开指示（› 旋转）在右；作为吸附头时铺满整行背景。 */
@Composable
private fun HomeworkGroupHeader(group: HomeworkGroup, expanded: Boolean, onToggle: () -> Unit) {
    val rotation by animateFloatAsState(if (expanded) 90f else 0f, label = "groupChevron")
    Row(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .clickable { onToggle() }
            .padding(horizontal = 2.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(group.bucket.title, Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("${group.items.size} 项", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.size(6.dp))
        Text("›", fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.rotate(rotation))
    }
}

@Composable
private fun HomeworkRow(
    item: HomeworkItem,
    bucket: HomeworkBucket,
    nowMs: Long,
    onOpen: (HomeworkItem) -> Unit
) {
    Card(
        Modifier.fillMaxWidth().clickable { onOpen(item) },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.title.ifBlank { "（未命名作业）" },
                    Modifier.weight(1f),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                when (bucket) {
                    HomeworkBucket.URGENT -> Text("即将截止", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                    HomeworkBucket.PENDING -> Text("未交", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    HomeworkBucket.EXPIRED -> Text("已截止", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> Unit
                }
            }
            val sub = listOfNotNull(
                item.course.takeIf { it.isNotBlank() },
                item.status.takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            if (sub.isNotBlank()) {
                Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (item.leftTime.isNotBlank()) {
                val due = HomeworkList.dueText(item.leftTime, nowMs)
                Text(
                    if (due != null) "${item.leftTime} · 截止 $due" else item.leftTime,
                    fontSize = 12.sp,
                    color = if (bucket == HomeworkBucket.URGENT) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

private fun formatTime(epochMs: Long): String =
    runCatching {
        Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(TIME_FMT)
    }.getOrDefault("—")
