@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package com.dndtimetable.ui

import com.dndtimetable.system.AppLog

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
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
import androidx.core.content.FileProvider
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener

// ---------------- 学习通作业（只读） ----------------
private const val HOMEWORK_URL = "https://mooc1-api.chaoxing.com/work/stu-work#chaoxing-assignment"

/** 学习通 H5 是移动页：固定手机 Chrome UA（与教务导入的桌面 UA 不同）。 */
private const val HOMEWORK_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

// ---------------- 学习通作业：电脑版作答页（移动页没有图片/附件上传能力） ----------------

/** 电脑版作答页主域（canonical，上传 Referer 最稳）。 */
private const val PC_HOST_PRIMARY = "mooc1.chaoxing.com"

/** 电脑版作答页备用域（与移动 H5 同域，登录态最稳）。 */
private const val PC_HOST_ALT = "mooc1-api.chaoxing.com"

private const val PC_WORK_TASK_PATH = "/mooc-ans/mooc2/work/task"

/** 电脑版首页：用于探测「电脑版是否已登录」（403 通常是拒绝，不是未登录，需先确认）。 */
private const val PC_HOME_URL = "https://mooc1.chaoxing.com/"

/** 电脑版页面用桌面 UA（部分服务端会按 UA 返回不同模板）。 */
private const val PC_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

/**
 * 手机「继续答题」URL → 电脑版作答页 URL：只做参数改名 + 换域，不伪造、不改值。
 *
 * 移动：`/work/phone/doHomeWork?courseId&workId&cpi&workAnswerId&classId&enc...`
 * 电脑：`/mooc-ans/mooc2/work/task?courseId&classId&cpi&workId&answerId&enc...`
 *
 * @return 非作答页 URL / 缺关键参数时返回 null（调用方保留手机版）
 */
internal fun toPcWorkUrl(mobileUrl: String, host: String = PC_HOST_PRIMARY): String? {
    // 纯 JVM 解析（java.net.URI），方便单测；不依赖 Android Uri 桩
    val uri = runCatching { java.net.URI(mobileUrl) }.getOrNull() ?: return null
    if (!uri.path.orEmpty().endsWith("/work/phone/doHomeWork")) return null
    fun param(name: String): String? {
        val rawQuery = uri.rawQuery ?: return null
        for (pair in rawQuery.split('&')) {
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) pair.substring(0, idx) else pair
            if (key != name) continue
            val value = if (idx >= 0) pair.substring(idx + 1) else ""
            val decoded = runCatching { java.net.URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
            return decoded.takeIf { it.isNotBlank() }
        }
        return null
    }
    val courseId = param("courseId") ?: return null
    val classId = param("classId") ?: return null
    val cpi = param("cpi") ?: return null
    val workId = param("workId") ?: return null
    val enc = param("enc") ?: return null
    val answerId = param("workAnswerId") ?: "0"
    val query = listOf(
        "courseId" to courseId,
        "classId" to classId,
        "cpi" to cpi,
        "workId" to workId,
        "answerId" to answerId,
        "enc" to enc
    ).joinToString("&") { (k, v) -> k + "=" + java.net.URLEncoder.encode(v, "UTF-8") }
    return "https://" + host + PC_WORK_TASK_PATH + "?" + query
}

/** 电脑版页面类型（dowork=作答 / preview=只读 / prompt=已交报告页 / task=入口页）。 */
private fun pcPageKind(url: String): String = when {
    url.contains("/work/dowork") -> "dowork"
    url.contains("/work/preview") -> "preview"
    url.contains("/work/prompt") -> "prompt"
    url.contains("/work/task") -> "task"
    else -> "other"
}

/** URL 的 host + path（不记 query，避免日志出现参数/Cookie 相关信息）。 */
private fun urlBrief(url: String): String = runCatching {
    val uri = java.net.URI(url)
    (uri.host ?: "") + uri.path.orEmpty()
}.getOrDefault("")

/**
 * HTTP 错误页正文的脱敏摘要（去 HTML 标签、去 URL、限长 160 字）：
 * 用于定位电脑版 403 是「无权限/参数错误」还是「登录页/安全拦截」。
 */
private fun httpErrorSnippet(response: android.webkit.WebResourceResponse): String {
    val raw = runCatching {
        response.data?.use { ins ->
            val buf = ByteArray(8192)
            val n = ins.read(buf)
            if (n <= 0) "" else String(buf, 0, n, Charsets.UTF_8)
        }.orEmpty()
    }.getOrDefault("")
    if (raw.isBlank()) return ""
    var text = raw.replace(Regex("<[^>]*>"), " ")
    text = text.replace(Regex("https?://[^\\s\"'<>]+"), "[url]")
    return text.replace(Regex("\\s+"), " ").trim().take(160)
}

/**
 * 电脑版作答页的「手机布局」样式：隐藏电脑外壳、正文 100% 宽、编辑器/图片/表格自适应、
 * 底部「暂时保存/提交」操作条全宽。只在电脑版作答页注入，不影响移动页。
 */
private const val PC_MOBILE_CSS = """
html,body{max-width:100%!important;overflow-x:hidden!important;}
body{-webkit-text-size-adjust:100%!important;}
img,video,table{max-width:100%!important;}
img{height:auto!important;}
header,nav,footer,#header,#footer,.header,.footer,.nav,.navbar,.topbar,.top-bar,.mark_head,.mark_footer,.breadcrumb,.crumb,.sub_nav,.top_nav,.subNav,.topNav{display:none!important;}
[class*="downloadApp"],[class*="download-app"],[class*="appDownload"],[class*="app-download"],[class*="qrcode"]{display:none!important;}
#main,.main,.wrap,.wrapper,.container,.content,#content,.mark_content,.mark_body,.mark_table,.questionWrap,.questionWrapper,.questions,.TiMu,.questionLi,.singleQuesId,.zyContent{width:100%!important;max-width:100%!important;min-width:0!important;box-sizing:border-box!important;}
.mark_name,.TiMu .mark_name,.questionLi h3{font-size:16px!important;line-height:1.6!important;}
.answer_p,.stem_answer,.stem_answer .clearfix,.answerList,.optionList{word-break:break-word!important;overflow-wrap:anywhere!important;}
input,textarea,select{font-size:16px!important;}
textarea{min-height:120px!important;max-width:100%!important;box-sizing:border-box!important;}
.edui-editor,.edui-editor-toolbarbox,.edui-editor-iframeholder{width:100%!important;max-width:100%!important;box-sizing:border-box!important;}
.edui-toolbar{overflow-x:auto!important;overflow-y:hidden!important;white-space:nowrap!important;}
iframe[id^="ueditor"]{width:100%!important;max-width:100%!important;}
table{max-width:100%!important;}
.dnd-bar{left:0!important;right:0!important;bottom:0!important;width:100%!important;max-width:100%!important;box-sizing:border-box!important;padding:8px 12px!important;z-index:2147483000!important;display:flex!important;gap:8px!important;justify-content:flex-end!important;background:#ffffff!important;border-top:1px solid #eeeeee!important;}
.dnd-bar input,.dnd-bar button,.dnd-bar a{min-height:40px!important;font-size:16px!important;}
body.dnd-has-bar{padding-bottom:84px!important;}
.attachment,.insertAttach,.attachList{max-width:100%!important;}
"""

/**
 * 电脑版作答页注入脚本（每页注入一次）：
 * 1. 导航桥：`processOpenUrl` / `window.open` 改同窗口导航，避免新窗口被吞；
 * 2. 手机布局：写 viewport + 注入 [PC_MOBILE_CSS]，并做横向溢出修正、同源 iframe（UEditor）适配；
 * 3. 未保存检测：主文档 + 同源 iframe（UEditor 正文）+ 已插附件，供返回时决定是否弹「保存并退出」；
 * 4. 保存：只点「暂时保存」，绝不点「提交」。
 */
private const val PC_BRIDGE_JS = """(function(){
  var D = window.__dndBridge = window.__dndBridge || {};
  window.processOpenUrl = function(u){ if (u && /^https?:/i.test(u)) location.href = u; };
  window.open = function(u){ if (u && /^https?:/i.test(u)) location.href = u; return null; };
  window.close = function(){ try { window.DndBridge.exitDetail(); } catch(e){} };
  function log(s){ try { window.DndBridge.log(String(s).slice(0, 800)); } catch(e){} }
  D.pcMode = true;
  D.dirtyFlag = false;

  function docDirty(doc){
    try {
      if (!doc) return false;
      var els = doc.querySelectorAll('textarea,input');
      for (var i = 0; i < els.length; i++) {
        var el = els[i];
        var t = String(el.type || '').toLowerCase();
        if (t === 'hidden' || t === 'button' || t === 'submit' || t === 'checkbox' || t === 'radio' || t === 'file') continue;
        if (String(el.value || '').trim()) return true;
      }
      var ces = doc.querySelectorAll('[contenteditable="true"]');
      for (var j = 0; j < ces.length; j++) if (String(ces[j].textContent || '').trim()) return true;
      var ues = doc.querySelectorAll('.edui-editor iframe');
      for (var k = 0; k < ues.length; k++) {
        try {
          var b = ues[k].contentDocument && ues[k].contentDocument.body;
          if (b && String(b.innerText || b.textContent || '').trim()) return true;
        } catch(e){}
      }
      if (doc.querySelector('[module="insertAttach"], .insertAttach')) return true;
    } catch(e){}
    return false;
  }

  D.isDirty = function(){
    try {
      if (D.dirtyFlag) return true;
      if (docDirty(document)) return true;
      var fs = document.querySelectorAll('iframe');
      for (var i = 0; i < fs.length; i++) {
        try { if (docDirty(fs[i].contentDocument)) return true; } catch(e){}
      }
    } catch(e){}
    return false;
  };

  D.fit = function(){
    try {
      var vw = window.innerWidth || document.documentElement.clientWidth || 360;
      var fixed = document.querySelectorAll('.dnd-bar').length > 0;
      var all = document.body ? document.body.getElementsByTagName('*') : [];
      for (var i = 0; i < all.length; i++) {
        var el = all[i];
        if (!el || !el.offsetWidth) continue;
        var cs = null;
        try { cs = getComputedStyle(el); } catch(e){}
        if (!cs) continue;
        if (cs.position === 'fixed' && parseInt(cs.bottom || '-999', 10) <= 8 && el.offsetHeight >= 24 && el.offsetWidth >= vw * 0.5) {
          el.classList.add('dnd-bar');
          fixed = true;
        }
        if (el.offsetWidth > vw + 24 && el.tagName !== 'HTML' && el.tagName !== 'BODY' && el.style) {
          el.style.setProperty('max-width', '100%', 'important');
        }
      }
      if (fixed && document.body) document.body.classList.add('dnd-has-bar');
      var fs = document.querySelectorAll('iframe');
      for (var k = 0; k < fs.length; k++) {
        try {
          var d = fs[k].contentDocument;
          if (!d) continue;
          if (!d.getElementById('dnd-iframe-style')) {
            var st = d.createElement('style');
            st.id = 'dnd-iframe-style';
            st.textContent = 'html,body{max-width:100%!important;overflow-x:hidden!important}img,video,table{max-width:100%!important;height:auto!important}';
            (d.head || d.documentElement).appendChild(st);
          }
        } catch(e){}
      }
      return fixed;
    } catch(e){ return false; }
  };

  D.mobile = function(css){
    try {
      var m = document.querySelector('meta[name="viewport"]');
      if (!m) {
        m = document.createElement('meta');
        m.setAttribute('name', 'viewport');
        (document.head || document.documentElement).appendChild(m);
      }
      m.setAttribute('content', 'width=device-width, initial-scale=1');
      if (!document.getElementById('dnd-pc-mobile')) {
        var s = document.createElement('style');
        s.id = 'dnd-pc-mobile';
        s.textContent = css;
        (document.head || document.documentElement).appendChild(s);
      }
      setTimeout(function(){ try { D.fit(); } catch(e){} }, 800);
      setTimeout(function(){ try { D.fit(); } catch(e){} }, 2500);
      if (!D.watchTimer) {
        var n = 0;
        D.watchTimer = setInterval(function(){
          n++;
          try { D.fit(); } catch(e){}
          if (n >= 10) clearInterval(D.watchTimer);
        }, 3000);
      }
    } catch(e){ log('手机布局注入失败 ' + e); }
  };

  D.saveAndExit = function(){
    try {
      var els = document.querySelectorAll('a,button,input,span,div');
      for (var i = 0; i < els.length; i++) {
        var t = String(els[i].textContent || els[i].value || '').replace(/\s+/g, '');
        if (!t || t.length > 8) continue;
        if (t.indexOf('暂时保存') >= 0 || t.indexOf('暂存') >= 0) {
          log('PC 保存按钮 ' + t);
          try { els[i].click(); } catch(e){}
          return true;
        }
      }
      log('PC 未找到暂时保存');
    } catch(e){}
    return false;
  };

  try { log('PC 桥已注入'); } catch(e){}
})();"""

/** 电脑版页面探针：判断是不是真正的作答页（题目容器数 / 标题 / 首屏文字）。 */
private const val PC_PROBE_JS = """(function(){
  try {
    var n = document.querySelectorAll('.questionLi, .TiMu, .singleQuesId').length;
    var t = String(document.title || '').slice(0, 40);
    var b = String((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').slice(0, 120);
    return JSON.stringify({ n: n, t: t, b: b });
  } catch(e) { return JSON.stringify({ n: 0, t: '', b: '' }); }
})();"""

/**
 * 学习通作业详情页（信息页 / 作答页）注入脚本，两个作用：
 *
 * 1. **导航桥**：「继续答题」等按钮调用 App 原生 `processOpenUrl`，纯 WebView 里是 no-op；
 *    这里改写成同窗口导航（只放行 http(s)）。
 * 2. **选图/附件桥**：作答页的相机按钮走学习通 App 的 JS Bridge（`jsBridge.postNotification` /
 *    `AppUtils.selectImages` / `AppUtils.openResourceMgr`），纯 WebView 里同样 no-op，所以
 *    点了没反应。这里把这些调用接到 App 自己的「文件 + 拍照」系统选择器；选完把图片按页面
 *    回调可能需要的格式回传（dataURL 兜底）。只回传用户自己选的图，不代答、不代提交。
 */
private const val DETAIL_BRIDGE_JS = """(function(){
  var D = window.__dndBridge = window.__dndBridge || {};
  // ---- 1. 导航桥 ----
  // 「继续答题」给出的是移动版作答页 URL：移动页只有拍照桥、没有图片/附件上传能力，
  // 这里交给原生转成电脑版作答页打开（电脑页有图片/附件按钮 + 预览，打不开会自动回退）。
  window.processOpenUrl = function(u){
    if (!u || !/^https?:/i.test(u)) return;
    try { if (String(u).indexOf('/work/phone/doHomeWork') >= 0) { window.DndBridge.openPcWork(u); return; } } catch(e){}
    location.href = u;
  };
  window.open = function(u){
    if (!u || !/^https?:/i.test(u)) return null;
    try { if (String(u).indexOf('/work/phone/doHomeWork') >= 0) { window.DndBridge.openPcWork(u); return null; } } catch(e){}
    location.href = u;
    return null;
  };
  window.close = function(){ try { window.DndBridge.exitDetail(); } catch(e){} };
  if (D.ready) { try { D.patch(); } catch(e){} return; }
  D.ready = true;
  D.busy = false;
  D.lastReq = null;
  D.curReq = null;
  D.imageCb = null;
  D.cbSrc = '';
  D.chooserAt = 0;
  D.fileInputAt = 0;
  D.seen = {};
  D.attempts = null;
  D.attemptIndex = 0;

  function log(s){ try { window.DndBridge.log(String(s).slice(0, 1400)); } catch(e){} }
  function toast(s){ try { window.DndBridge.toast(String(s).slice(0, 60)); } catch(e){} }

  function isImage(name){ return /CHOOSE_IMAGE|TAKE_PHOTO|PICK_IMAGE|CHOOSE_PHOTO|OPEN_CAMERA|GET_PHOTO|SELECT_IMAGE|PHOTO|CAMERA/i.test(String(name || '')); }
  function isFile(name){ return /FILEINPUTTYPE|CHOOSE_FILE|OPEN_FILE|FILE_MANAGER|PICK_FILE/i.test(String(name || '')); }

  // 记录页面回调源码（下一步若还不对，日志里能直接看到页面要什么字段）
  function noteCb(name, cb){
    try {
      if (typeof cb !== 'function') return;
      D.cbName = String(name || '');
      var src = '';
      try { src = String(cb); } catch(e){ src = ''; }
      D.cbSrc = (D.cbSrc ? D.cbSrc + '\n' : '') + src;
      if (D.cbSrc.length > 4000) D.cbSrc = D.cbSrc.slice(-4000);
      log('回调源码[' + (D.cbName || '-') + '] ' + src.replace(/\s+/g, ' ').slice(0, 320));
    } catch(e){}
  }

  // ---- 2. 选图/附件桥 ----
  D.requestPick = function(name, fileMode){
    if (D.busy) { log('重复请求已忽略'); return; }
    D.busy = true;
    D.lastReq = { name: String(name || ''), fileMode: !!fileMode };
    log('选图请求 ' + (name || '-') + (fileMode ? ' file' : ' image'));
    try { window.DndBridge.pickFile(fileMode ? 'file' : 'image'); }
    catch(e){ D.busy = false; log('原生选择器不可用'); toast('无法打开选择器'); }
  };

  D.dirtyFlag = false;
  // 是否已经作答（有输入文字/已选附件）；没有作答时返回不再弹「保存并退出」
  D.isDirty = function(){
    try {
      if (D.dirtyFlag) return true;
      var els = document.querySelectorAll('textarea,input');
      for (var i = 0; i < els.length; i++) {
        var el = els[i];
        var t = String(el.type || '').toLowerCase();
        if (t === 'hidden' || t === 'button' || t === 'submit' || t === 'checkbox' || t === 'radio' || t === 'file') continue;
        if (String(el.value || '').trim()) return true;
      }
      var ces = document.querySelectorAll('[contenteditable="true"]');
      for (var j = 0; j < ces.length; j++) { if (String(ces[j].textContent || '').trim()) return true; }
    } catch(e){}
    return false;
  };

  D.pageSig = function(){
    var n = 0;
    try { n += document.body ? document.body.innerHTML.length : 0; } catch(e){}
    try {
      var els = document.querySelectorAll('textarea,input');
      for (var i = 0; i < els.length; i++) n += (els[i].value || '').length;
      var imgs = document.querySelectorAll('img');
      var loaded = 0;
      for (var i = 0; i < imgs.length; i++) {
        try { if (imgs[i].complete && imgs[i].naturalWidth > 0) loaded++; } catch(e){}
      }
      n += loaded * 1000;
    } catch(e){}
    return n;
  };

  // 真正加载成功的图片数（用于判断「真实上传」是否成功，裂图不算）
  D.loadedImgs = function(){
    var loaded = 0;
    try {
      var imgs = document.querySelectorAll('img');
      for (var i = 0; i < imgs.length; i++) {
        try { if (imgs[i].complete && imgs[i].naturalWidth > 0) loaded++; } catch(e){}
      }
    } catch(e){}
    return loaded;
  };

  // 从页面回调源码里找它读的字段名（如 res.imageUrl / obj.data.url），回传时把这些字段都塞进去
  D.srcInfo = function(){
    var fields = {}, values = {};
    try {
      var src = D.cbSrc || '';
      var m = src.match(/\.[A-Za-z_$][A-Za-z0-9_$]*/g) || [];
      for (var i = 0; i < m.length; i++) {
        var k = m[i].slice(1);
        if (/^(length|slice|split|substring|substr|indexOf|replace|trim|charAt|toLowerCase|toUpperCase|push|join|map|forEach|filter|toString|valueOf|apply|call|toFixed|concat|startsWith|endsWith|includes|json|text|then|catch|append|html|attr|addClass|removeClass|show|hide|val|css|find|click|on|off|prepend|after|before|remove|empty)$/.test(k)) continue;
        fields[k] = k === 'status' ? true : (k === 'code' || k === 'errno' ? 0 : '');
      }
      // 回调里的比较字面量（如 res.code == 200 / data.status === '1'）按真实值回填
      var re = /(?:\.[A-Za-z_$][A-Za-z0-9_$]*|\[['"][A-Za-z_$][A-Za-z0-9_$]*['"]\])\s*(?:===|==|!==|!=)\s*('(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*"|-?\d+(?:\.\d+)?|true|false)/g;
      var mm;
      while ((mm = re.exec(src)) !== null) {
        var seg = mm[0];
        var fk = (seg.match(/[A-Za-z_$][A-Za-z0-9_$]*(?=\s*(?:===|==|!==|!=))/) || [])[0];
        var cv = mm[1];
        if (!fk) continue;
        if (cv === 'true') { values[fk] = true; }
        else if (cv === 'false') { values[fk] = false; }
        else if (/^-?\d+(?:\.\d+)?$/.test(cv)) { values[fk] = parseFloat(cv); }
        else { values[fk] = cv.replace(/^['"]|['"]$/g, ''); }
      }
    } catch(e){}
    return { fields: fields, values: values };
  };

  D.buildRich = function(url, meta){
    meta = meta || {};
    var name = meta.name || 'image.jpg';
    var mime = meta.mime || 'image/jpeg';
    var obj = {
      imageUrl: url, imagePath: url, url: url, path: url, fileUrl: url, filePath: url,
      src: url, localPath: url, image: url, img: url, previewUrl: url, downloadUrl: url,
      data: url, value: url,
      imageUrls: [url], urls: [url], images: [url], imgs: [url], paths: [url], files: [url], list: [url],
      name: name, fileName: name, originalName: name, origName: name,
      size: meta.size || 0, type: mime, mime: mime, suffix: 'jpg', ext: 'jpg',
      base64: meta.base64 || '', imageBase64: meta.base64 || '',
      status: true, success: true, code: 0, errno: 0, msg: '', message: ''
    };
    var info = D.srcInfo();
    for (var f in info.fields) { if (!(f in obj)) obj[f] = info.fields[f]; }
    for (var v in info.values) {
      if (/^(data|url|imageUrl|imagePath|path|fileUrl|filePath|src|localPath)$/.test(v)) continue;
      obj[v] = info.values[v];
    }
    return obj;
  };

  D.makeHybrid = function(obj, url){
    var text = JSON.stringify(obj);
    var s = new String(text);
    for (var k in obj) { try { s[k] = obj[k]; } catch(e){} }
    s.forEach = function(fn){ try { [url].forEach(fn); } catch(e){} };
    s.map = function(fn){ try { return [url].map(fn); } catch(e){ return []; } };
    s.toJSON = function(){ return obj; };
    return s;
  };

  D.callPage = function(value){
    var req = D.curReq || {};
    var names = ['CLIENT_CHOOSE_IMAGE_RESULT', 'CLIENT_FILEINPUTTYPE'];
    if (req.name && names.indexOf(String(req.name) + '_RESULT') < 0) names.unshift(String(req.name) + '_RESULT');
    var hit = '';
    var any = false;
    // 优先走 jsBridge 已注册的回调（页面自己 bind 的）
    if (window.jsBridge && typeof jsBridge.trigger === 'function') {
      for (var n = 0; n < names.length; n++) {
        var nm = names[n];
        var list = null;
        try { list = jsBridge.callbackDict ? jsBridge.callbackDict[nm] : null; } catch(e){}
        if (!list || !list.length) continue;
        try { jsBridge.trigger(nm, value); any = true; hit = hit || nm; } catch(e) { log('回调异常 ' + nm); }
      }
    }
    // 没有注册回调，再用我们接管时拿到的 callback
    if (!any && typeof D.imageCb === 'function') {
      try { D.imageCb(value); hit = 'direct'; } catch(e) { log('直接回调异常'); }
    }
    return hit;
  };

  // 页面回调格式未知：按「字符串/对象/嵌套/数组」多种形态逐个试，页面 DOM 变了就停
  D.withOk = function(rich){
    var o = JSON.parse(JSON.stringify(rich));
    o.code = 200;
    o.status = 1;
    o.success = true;
    o.errno = 0;
    if (o.data && typeof o.data === 'object') { o.data.code = 200; o.data.status = 1; }
    return o;
  };

  D.withDataArray = function(rich, url, meta){
    var o = JSON.parse(JSON.stringify(rich));
    var one = { url: url, imageUrl: url, imagePath: url, path: url, name: (meta && meta.name) || 'image.jpg', size: (meta && meta.size) || 0, type: (meta && meta.mime) || 'image/jpeg' };
    o.data = [one];
    o.list = [one];
    return o;
  };

  D.buildAttempts = function(url, res){
    var meta = { name: res.name, size: res.size, mime: res.mime };
    var rich = D.buildRich(url, meta);
    var nested = JSON.parse(JSON.stringify(rich));
    nested.data = { url: url, imageUrl: url, imagePath: url, path: url, fileUrl: url, name: meta.name || 'image.jpg', size: meta.size || 0, type: meta.mime || 'image/jpeg' };
    var b64 = (res && res.base64) ? String(res.base64) : '';
    var fm = { name: (meta && meta.name) || 'image.png', size: (meta && meta.size) || 0, type: (meta && meta.mime) || 'image/png', mime: (meta && meta.mime) || 'image/png', suffix: 'png', ext: 'png' };
    function withFields(extra) {
      var o = {};
      for (var a in fm) o[a] = fm[a];
      for (var b in extra) o[b] = extra[b];
      return o;
    }
    var imgDirect = { tag: 'img-handler-direct', action: function(){
      // 页面 imgUploadHandler 读的是 data.url；只传字符串会插入空 src 的裂图，仅作兜底
      try { window.imgUploadHandler({ fileType: 'jpeg', url: url }); } catch(e){ log('imgUploadHandler 直接调用异常 ' + e); }
    } };
    // 页面真实上传路径：相机回调本身就是 uploadFile(file, 'png', imgUploadHandler)，
    // 其中 file 需要 {data: 纯 base64, name}（不是 dataURL 字符串）。
    var realUpload = { tag: 'upload-file', action: function(){
      try {
        var type = 'jpeg';
        var mm = String(meta.mime || 'image/jpeg');
        if (mm.indexOf('/') > 0) type = mm.split('/')[1];
        if (type === 'jpg') type = 'jpeg';
        log('uploadFile 真实上传 type=' + type + ' b64=' + b64.length);
        window.uploadFile({ data: b64, name: (meta.name || ('dnd.' + type)) }, type, function(data){
          try { log('uploadFile 回调 ' + (typeof data) + ' ' + (data && data.url ? ('url=' + String(data.url).slice(0, 80)) : '无url')); } catch(e0){}
          try { window.imgUploadHandler && window.imgUploadHandler(data); } catch(e1){ log('imgUploadHandler 异常 ' + e1); }
        });
      } catch(e) { log('uploadFile 调用异常 ' + e); }
    } };
    var filesVariants = [realUpload, imgDirect];
    try {
      filesVariants = [
        realUpload,
        imgDirect,
        { tag: 'files-url', value: { camera: false, files: [url] } },
        { tag: 'files-data', value: { camera: false, files: [withFields({ data: url, url: url, base64: b64 })] } },
        { tag: 'files-b64', value: { camera: false, files: [withFields({ base64: b64, data: b64, content: b64 })] } },
        { tag: 'files-path', value: { camera: false, files: [withFields({ path: url, localPath: url, imageUrl: url, fileUrl: url })] } },
        { tag: 'files-dataurl', value: { camera: false, files: [withFields({ dataUrl: url, dataURL: url, src: url })] } },
        { tag: 'camera-files', value: { camera: false, files: [url], paths: [url], imageUrls: [url], urls: [url] } }
      ];
    } catch(e){}
    var list = filesVariants.concat([
      { tag: 'hybrid', value: D.makeHybrid(rich, url) },
      { tag: 'json', value: JSON.stringify(rich) },
      { tag: 'object', value: rich },
      { tag: 'json-nested', value: JSON.stringify(nested) },
      { tag: 'object-nested', value: nested },
      { tag: 'json-data-array', value: JSON.stringify(D.withDataArray(rich, url, meta)) },
      { tag: 'object-data-array', value: D.withDataArray(rich, url, meta) },
      { tag: 'json-ok', value: JSON.stringify(D.withOk(rich)) },
      { tag: 'object-ok', value: D.withOk(rich) },
      { tag: 'url', value: url },
      { tag: 'array', value: [url] },
      { tag: 'array-object', value: [{ url: url, imageUrl: url, path: url, name: meta.name || 'image.jpg', size: meta.size || 0 }] }
    ]);
    // 页面若走浏览器上传（读 File/Blob），给一个真实 File 对象
    try {
      if (res && res.base64) {
        var f = D.makeFile(res.base64, meta);
        if (f) list.unshift({ tag: 'file', value: f });
      }
    } catch(e){}
    return list;
  };

  D.tryNext = function(){
    if (!D.attempts || D.attemptIndex >= D.attempts.length) {
      D.attempts = null;
      try { D.cleanBroken(D.beforeImgs); } catch(e){}
      log('全部回传格式均未生效');
      toast('已选择文件，但页面未接受该格式');
      return;
    }
    var item = D.attempts[D.attemptIndex++];
    var hit = '';
    if (item.action) {
      try { item.action(); hit = 'action'; } catch(e){ log('尝试异常 ' + item.tag); }
    } else {
      hit = D.callPage(item.value);
    }
    log('回传尝试 ' + item.tag + (hit ? (' -> ' + hit) : '（页面无回调）'));
    setTimeout(function(){
      var changed = Math.abs(D.pageSig() - D.attemptBefore) > 8;
      // 真实上传是异步的：等 2.6s，并且以「真正加载成功的图片数增加」算成功
      if (item.tag === 'upload-file') {
        try { if (D.loadedImgs() > D.beforeLoaded) changed = true; } catch(e){}
      }
      if (changed) {
        D.attempts = null;
        try { D.cleanBroken(D.beforeImgs); } catch(e){}
        log('页面已更新，生效格式 ' + item.tag);
        toast('已插入图片');
        return;
      }
      D.tryNext();
    }, item.tag === 'upload-file' ? 3500 : 500);
  };

  // 按回调源码猜「它期待什么形态」，优先试最可能的格式，减少无效调用
  D.orderAttempts = function(list){
    try {
      var src = D.cbSrc || '';
      var jsonFirst = /JSON\.parse/.test(src);
      var strFirst = /typeof[^;\n]{0,40}['"]string['"]/.test(src);
      var filesFirst = /uploadFile|object\.files|\.files\b/i.test(src);
      function score(tag){
        // 页面自己的真实上传永远优先（成功率高、能显示/预览）
        if (tag === 'upload-file') return -5;
        if (filesFirst) {
          if (tag.indexOf('files') === 0) return 0;
          if (tag === 'camera-files') return 1;
          if (tag === 'img-handler-direct') return 2;
          return 3;
        }
        if (strFirst) return tag === 'url' ? 0 : (tag === 'json' ? 1 : (tag === 'hybrid' ? 2 : 3));
        if (jsonFirst) {
          if (tag === 'json' || tag.indexOf('json') === 0) return 0;
          if (tag === 'hybrid') return 1;
          if (tag.indexOf('object') === 0) return 2;
          return 3;
        }
        if (tag === 'hybrid') return 0;
        if (tag === 'json') return 1;
        if (tag === 'object') return 2;
        return 3;
      }
      return list.slice().sort(function(a, b){ return score(a.tag) - score(b.tag); });
    } catch(e){ return list; }
  };

  D.snapImgs = function(){
    var m = {};
    try {
      var imgs = document.querySelectorAll('img');
      for (var i = 0; i < imgs.length; i++) { try { m[imgs[i].src] = 1; } catch(e){} }
    } catch(e){}
    return m;
  };

  D.cleanBroken = function(before){
    try {
      var imgs = document.querySelectorAll('img');
      for (var i = 0; i < imgs.length; i++) {
        var im = imgs[i];
        var src = '';
        try { src = im.src || ''; } catch(e){}
        if (before && before[src]) continue;
        var ok = false;
        try { ok = im.complete && im.naturalWidth > 0; } catch(e){}
        // 只隐藏 dataURL 裂图；服务端图片可能还在加载，不能误隐藏
        if (!ok && src.indexOf('data:') === 0) { try { im.style.display = 'none'; } catch(e2){} }
      }
    } catch(e){}
  };

  D.onPick = function(jsonStr){
    D.busy = false;
    var res = {};
    try { res = JSON.parse(jsonStr || '{}') || {}; } catch(e){}
    var url = res.dataUrl || res.url || '';
    try { if (!res.base64 && res.dataUrl) { var ci = res.dataUrl.indexOf('base64,'); if (ci > 0) res.base64 = res.dataUrl.slice(ci + 7); } } catch(e){}
    D.curReq = D.lastReq;
    D.lastReq = null;
    if (!url) { log('取消选图'); return; }
    log('选图结果 ' + (res.name || '-') + ' ' + (res.size || 0) + 'B');
    D.dirtyFlag = true;
    D.beforeLoaded = D.loadedImgs();
    D.attemptBefore = D.pageSig();
    D.beforeImgs = D.snapImgs();
    D.attemptIndex = 0;
    D.attempts = D.orderAttempts(D.buildAttempts(url, res));
    D.tryNext();
  };

  D.makeFile = function(b64, meta){
    try {
      var bin = atob(String(b64 || ''));
      var len = bin.length;
      if (!len) return null;
      var arr = new Uint8Array(len);
      for (var i = 0; i < len; i++) arr[i] = bin.charCodeAt(i);
      return new File([arr], (meta && meta.name) || 'file', { type: (meta && (meta.mime || meta.type)) || 'application/octet-stream' });
    } catch(e){ return null; }
  };

  // 给排查用：把可能跟保存/提交/退出/上传相关的全局函数名列出来
  D.dumpFns = function(){
    try {
      var hits = [];
      for (var k in window) {
        try { if (typeof window[k] === 'function' && /save|submit|exit|back|upload|img|photo|file|answer|draft|recorder|voice/i.test(k)) hits.push(k); } catch(e){}
      }
      if (hits.length) log('页面函数 ' + hits.slice(0, 24).join(','));
      if (hits.length > 24) log('页面函数(续) ' + hits.slice(24, 48).join(','));
    } catch(e){}
  };

  // 打印页面自己的上传函数源码（手机页把「图片上传」交给页面 JS，契约在源码里）
  D.dumpUploadFns = function(){
    try {
      var names = ['uploadFile', 'imgUploadHandler', 'uploadImage', 'uploadImg', 'upload'];
      var found = false;
      for (var i = 0; i < names.length; i++) {
        try {
          var f = window[names[i]];
          if (typeof f === 'function') {
            found = true;
            log('函数源码[' + names[i] + '] ' + String(f).replace(/\s+/g, ' ').slice(0, 1400));
          }
        } catch(e){}
      }
      if (!found) {
        try {
          var scripts = document.getElementsByTagName('script');
          for (var s = 0; s < scripts.length; s++) {
            var txt = String((scripts[s] && scripts[s].textContent) || '');
            var idx = txt.indexOf('function uploadFile');
            if (idx >= 0) { log('内联uploadFile ' + txt.slice(idx, idx + 600).replace(/\s+/g, ' ')); break; }
          }
        } catch(e2){}
      }
    } catch(e){}
  };

  // 退出前尝试保存（页面自己的保存按钮/函数），随后通知原生退出
  D.saveAndExit = function(){
    log('保存并退出：开始');
    var saved = '';
    try {
      var names = [];
      for (var k in window) {
        try { if (typeof window[k] === 'function' && /^(save|saveWork|saveAnswer|saveDraft|saveData|baocun)/i.test(k)) names.push(k); } catch(e){}
      }
      for (var i = 0; i < names.length && !saved; i++) {
        try { window[names[i]](); saved = names[i]; log('调用保存函数 ' + names[i]); } catch(e){ log('保存函数失败 ' + names[i]); }
      }
      if (!saved) {
        var els = document.querySelectorAll('button,input[type=button],input[type=submit],a,span,div');
        for (var j = 0; j < els.length; j++) {
          var t = String(els[j].textContent || els[j].value || '').trim();
          if (t === '保存' || t === '保存作业' || t === '暂存' || t === '保存并退出') { els[j].click(); saved = 'click:' + t; log('点击保存按钮 ' + t); break; }
        }
      }
    } catch(e){}
    log('保存动作 ' + (saved ? ('已触发(' + saved + ')') : '未找到，直接退出'));
    setTimeout(function(){ try { window.DndBridge.exitDetail(); } catch(e){} }, 700);
  };

  D.onNative = function(name, info){
    try {
      if (isImage(name) || isFile(name)) { D.requestPick(name, isFile(name) && !isImage(name)); return; }
      if (/OPEN_URL|OPENURL/i.test(String(name || ''))) {
        var u = info && (info.url || info.webUrl);
        if (u && /^https?:/i.test(u)) location.href = u;
      }
    } catch(e){}
  };

  D.patch = function(){
    // 记录页面注册的图片回调（同时不影响原逻辑）
    try {
      if (window.jsBridge && typeof jsBridge.bind === 'function' && !jsBridge.__dndBindPatched) {
        var origBind = jsBridge.bind;
        jsBridge.bind = function(cbName, cb){
          try { if (/CHOOSE_IMAGE_RESULT|IMAGE_RESULT|FILEINPUTTYPE|SELECT_RES/i.test(String(cbName || ''))) noteCb(cbName, cb); } catch(e){}
          return origBind.apply(jsBridge, arguments);
        };
        jsBridge.__dndBindPatched = true;
      }
      // 页面可能在注入前就 bind 好了图片回调：把已有回调的源码也记下来
      if (!D.scanned && window.jsBridge && jsBridge.callbackDict) {
        D.scanned = true;
        for (var ck in jsBridge.callbackDict) {
          if (/CHOOSE_IMAGE_RESULT|IMAGE_RESULT|FILEINPUTTYPE|SELECT_RES/i.test(ck)) {
            var arr = jsBridge.callbackDict[ck] || [];
            for (var ci = 0; ci < arr.length; ci++) noteCb(ck, arr[ci]);
          }
        }
      }
    } catch(e){}
    try {
      if (window.jsBridge && typeof jsBridge.postNotification === 'function' && !jsBridge.__dndPatched) {
        var orig = jsBridge.postNotification;
        jsBridge.postNotification = function(name, info){
          try {
            var key = String(name || '');
            if (key && !D.seen[key]) { D.seen[key] = 1; log('页面通知 ' + key); }
          } catch(e){}
          try { if (isImage(name) || isFile(name)) { D.requestPick(name, isFile(name) && !isImage(name)); return; } } catch(e){}
          try { if (/CHOOSE_VIDEO|TAKE_VIDEO|PICK_VIDEO|VIDEO_CAPTURE/i.test(String(name || ''))) { D.requestPick(name, true); return; } } catch(e){}
          try { if (/VOICE_RECORD|SPEECH_RECOGNIZER|START_RECORD|AUDIO_RECORD/i.test(String(name || ''))) { toast('暂不支持录音，请改用「文件」上传'); return; } } catch(e){}
          try {
            if (/DISPLAY_MESSAGE|SHOW_MESSAGE|CLIENT_TOAST/i.test(String(name || ''))) {
              var dm = info && (info.message || info.msg || info.text || info.content);
              toast(dm ? String(dm) : '页面提示');
              return;
            }
          } catch(e){}
          try {
            if (/EXIT_LEVEL|CLOSE_VIEW|EXIT_APP|BACK_HOME|CLIENT_FINISH|CLIENT_EXIT|CLOSE_WEBVIEW/i.test(String(name || ''))) {
              log('页面请求退出 ' + String(name || ''));
              try { window.DndBridge.exitDetail(); } catch(e){}
              return;
            }
          } catch(e){}
          try {
            if (/OPEN_URL|OPENURL/i.test(String(name || ''))) {
              var ou = info && (info.url || info.webUrl);
              if (ou && /^https?:/i.test(ou)) { location.href = ou; return; }
            }
          } catch(e){}
          try { return orig.apply(jsBridge, arguments); } catch(e){ return undefined; }
        };
        jsBridge.__dndPatched = true;
        log('已接管 jsBridge');
      }
    } catch(e){}
    try {
      if (typeof window.uploadFile === 'function' && !window.uploadFile.__dndWrapped) {
        var origUpload = window.uploadFile;
        try { log('函数源码[uploadFile] ' + String(origUpload).replace(/\s+/g, ' ').slice(0, 2200)); } catch(e0){}
        window.uploadFile = function(file, suffix, cb){
          try { log('uploadFile 入参 ' + (typeof file) + ' ' + JSON.stringify(file).slice(0, 240)); } catch(e){}
          try { return origUpload.apply(window, arguments); } catch(e){ log('uploadFile 异常 ' + e); throw e; }
        };
        window.uploadFile.__dndWrapped = true;
        log('已包裹 uploadFile');
      }
      if (typeof window.imgUploadHandler === 'function' && !window.imgUploadHandler.__dndWrapped) {
        var origImgH = window.imgUploadHandler;
        try { log('函数源码[imgUploadHandler] ' + String(origImgH).replace(/\s+/g, ' ').slice(0, 2200)); } catch(e1){}
        window.imgUploadHandler = function(u){
          try {
            var desc = (typeof u === 'string') ? u.slice(0, 140) : JSON.stringify(u).slice(0, 240);
            log('imgUploadHandler 入参 ' + (typeof u) + ' ' + desc);
          } catch(e2){}
          return origImgH.apply(window, arguments);
        };
        window.imgUploadHandler.__dndWrapped = true;
        log('已包裹 imgUploadHandler');
      }
    } catch(e){}
    try {
      if (!window.androidjsbridge) {
        window.androidjsbridge = { postNotification: function(name, info){ try { D.onNative(name, info); } catch(e){} } };
      }
      // 只把 isReady 置真（不调用 setDevice：那会触发页面自己的 _jsBridgeReady 初始化）
      if (window.jsBridge && !jsBridge.__dndReady) {
        jsBridge.isReady = true;
        jsBridge.__dndReady = true;
        log('已标记桥就绪');
      }
    } catch(e){}
    try {
      var A = window.AppUtils;
      if (A) {
        if (typeof A.isChaoXingStudy === 'function' && !A.__dndEnv) {
          A.isChaoXingStudy = function(){ return true; };
          A.__dndEnv = true;
          log('已声明学习通环境');
        }
        if (!A.__dndVer) {
          if (typeof A.isNewVersionNew === 'function') A.isNewVersionNew = function(){ return true; };
          if (typeof A.isNewVersion === 'function') A.isNewVersion = function(){ return true; };
          A.__dndVer = true;
        }
      }
      var proto = null;
      try {
        proto = (typeof A === 'function' && A.prototype) ? A.prototype : (A ? Object.getPrototypeOf(A) : null);
      } catch(e3){ proto = null; }
      if (proto) {
        var p = proto;
        if (typeof p.selectImages === 'function' && !p.selectImages.__dnd) {
          p.selectImages = function(tips, cb){ noteCb('selectImages', cb); if (typeof cb === 'function') D.imageCb = cb; D.requestPick('CLIENT_CHOOSE_IMAGE', false); };
          p.selectImages.__dnd = true;
          log('已接管 AppUtils.selectImages');
        }
        if (typeof p.selectMultiImages === 'function' && !p.selectMultiImages.__dnd) {
          p.selectMultiImages = function(tips, cb){ noteCb('selectMultiImages', cb); if (typeof cb === 'function') D.imageCb = cb; D.requestPick('CLIENT_CHOOSE_IMAGE', false); };
          p.selectMultiImages.__dnd = true;
        }
        if (typeof p.openResourceMgr === 'function' && !p.openResourceMgr.__dnd) {
          p.openResourceMgr = function(type, cb){ noteCb('openResourceMgr', cb); if (typeof cb === 'function') D.imageCb = cb; var t = String(type || ''); D.requestPick('CLIENT_FILEINPUTTYPE', t.indexOf('image') < 0); };
          p.openResourceMgr.__dnd = true;
          log('已接管 AppUtils.openResourceMgr');
        }
        if (typeof p.clientSelectRes === 'function' && !p.clientSelectRes.__dnd) {
          p.clientSelectRes = function(option, cb){ noteCb('clientSelectRes', cb); if (typeof cb === 'function') D.imageCb = cb; D.requestPick('CLIENT_SELECT_RES', false); };
          p.clientSelectRes.__dnd = true;
        }
        if (typeof p.clientMessageDisplay === 'function' && !p.clientMessageDisplay.__dnd) {
          p.clientMessageDisplay = function(message){ try { toast(String(message || '').slice(0, 60)); } catch(e){} };
          p.clientMessageDisplay.__dnd = true;
          log('已接管 AppUtils.clientMessageDisplay');
        }
        if (typeof p.openUrl === 'function' && !p.openUrl.__dnd) {
          p.openUrl = function(option){ try { var u = option && (option.webUrl || option.url); if (u && /^https?:/i.test(u)) location.href = u; } catch(e5){} };
          p.openUrl.__dnd = true;
        }
      }
    } catch(e){}
  };

  // 兜底：相机图标没走桥（或桥名不匹配）时，按 class/alt/src 关键词捕捉点击
  try {
    document.addEventListener('click', function(ev){
      try {
        if (ev.target && ev.target.tagName === 'INPUT' && ev.target.type === 'file') { D.fileInputAt = Date.now(); return; }
        var lab = ev.target && ev.target.closest ? ev.target.closest('label') : null;
        if (lab && lab.querySelector && lab.querySelector('input[type=file]')) { D.fileInputAt = Date.now(); return; }
      } catch(e){}
      var sig = '';
      var sigNode = ev.target;
      for (var j = 0; j < 4 && sigNode && sigNode.nodeType === 1; j++, sigNode = sigNode.parentNode) {
        var cn = sigNode.className;
        if (cn && typeof cn !== 'string') cn = cn.baseVal || '';
        sig += ' ' + (sigNode.id || '') + ' ' + (cn || '') + ' ' + (sigNode.src || '');
        if (sigNode.getAttribute) sig += ' ' + (sigNode.getAttribute('alt') || '') + ' ' + (sigNode.getAttribute('title') || '') + ' ' + (sigNode.getAttribute('onclick') || '');
      }
      try {
        var stxt = String((ev.target && (ev.target.textContent || ev.target.value)) || '').trim().slice(0, 12);
        if (/提交|交卷/.test(stxt)) log('点击提交 ' + stxt + ' ' + String((ev.target && ev.target.outerHTML) || '').slice(0, 160));
      } catch(e){}
      if (!/camera|photo|paizhao|chooseimg|addimg|upload|add-img|img-add|拍照|上传/i.test(sig)) return;
      var beforeReq = D.lastReq;
      setTimeout(function(){
        if (D.lastReq !== beforeReq || D.busy) return;
        if (Date.now() - D.chooserAt < 900 || Date.now() - D.fileInputAt < 900) return;
        D.requestPick('click-fallback', false);
      }, 600);
    }, true);
  } catch(e){}

  D.patch();
  setTimeout(function(){ try { D.dumpFns(); } catch(e){} }, 1500);
  setTimeout(function(){ try { D.dumpFns(); } catch(e){} }, 4500);
  setTimeout(function(){ try { D.dumpUploadFns(); } catch(e){} }, 2000);
  setTimeout(function(){ try { D.dumpUploadFns(); } catch(e){} }, 6000);
  var tries = 0;
  var timer = setInterval(function(){ D.patch(); if (++tries > 20) clearInterval(timer); }, 500);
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

// ---------------- 详情页选图/附件：系统选择器 + 回传 ----------------

// ---------------- 详情页选图/附件：App 自己的「选择来源」+ 回传 ----------------

/** 选文件请求来自哪里：页面真实的 <input type=file>，还是学习通 App 原生桥。 */
private enum class PickTarget { WEB_INPUT, BRIDGE }

/** 「选择来源」弹窗的请求参数。 */
private data class PickPrompt(
    val target: PickTarget,
    val kind: String,       // image / file
    val mime: String,
    val multiple: Boolean
)

/** 拍照 Intent + 输出临时文件（FileProvider 指向 cache/share/）。 */
private fun buildCameraCapture(context: android.content.Context): Pair<Intent, File>? = runCatching {
    val dir = File(context.cacheDir, "share").apply { mkdirs() }
    val f = File(dir, "capture_${System.currentTimeMillis()}.jpg")
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
    val cam = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
        putExtra(MediaStore.EXTRA_OUTPUT, uri)
        addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    cam to f
}.getOrNull()

/** 相册（图片）选择 Intent。 */
private fun buildAlbumIntent(multiple: Boolean): Intent = Intent(Intent.ACTION_GET_CONTENT).apply {
    addCategory(Intent.CATEGORY_OPENABLE)
    type = "image/*"
    if (multiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
}

/** 文件选择 Intent：默认任何文件；图片类请求传 image 通配类型，只让选图片。 */
private fun buildFileIntent(mime: String = "*/*"): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
    addCategory(Intent.CATEGORY_OPENABLE)
    type = mime
}

/**
 * 电脑版页面里的「下载附件 / 下载原图」：用系统 DownloadManager 带登录 Cookie 下载到
 * 应用专属下载目录（不需要存储权限），完成后通知栏可直接打开。
 * 移动版页面不走这里（移动页附件能力本就没有）。
 */
private fun enqueuePcDownload(
    context: android.content.Context,
    url: String,
    contentDisposition: String?,
    mimeType: String?
) {
    val name = runCatching {
        android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType)
    }.getOrDefault("chaoxing_download")
    runCatching {
        val cookie = CookieManager.getInstance().getCookie(url)
        val request = android.app.DownloadManager.Request(Uri.parse(url)).apply {
            setTitle(name)
            setDescription("学习通作业附件")
            mimeType?.takeIf { it.isNotBlank() }?.let { setMimeType(it) }
            if (!cookie.isNullOrBlank()) addRequestHeader("Cookie", cookie)
            addRequestHeader("User-Agent", PC_UA)
            setNotificationVisibility(
                android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            )
            setDestinationInExternalFilesDir(
                context,
                android.os.Environment.DIRECTORY_DOWNLOADS,
                name
            )
        }
        val dm = context.getSystemService(android.content.Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
        val id = dm.enqueue(request)
        AppLog.a("作业 PC 开始下载 id=$id")
    }.onFailure {
        AppLog.w("dndtimetable", "作业 PC 下载失败 ${it.message?.take(60)}")
    }
}

/** `<input type=file accept>` → 选择器 MIME（学习通页面常用 image 通配类型，偶尔是 `.jpg,.png` 这类扩展名）。 */
internal fun normalizeAcceptMime(types: Array<String>?): String {
    val raw = types?.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    if (raw.isEmpty()) return "*/*"
    val parts = raw.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
    if (parts.isEmpty()) return "*/*"
    if (parts.size == 1) {
        val one = parts.first()
        return if (one.contains("/")) one else mimeFromExt(one)
    }
    return when {
        parts.all { it.startsWith("image/") || mimeFromExt(it) == "image/*" } -> "image/*"
        parts.all { it.startsWith("video/") || mimeFromExt(it) == "video/*" } -> "video/*"
        parts.all { it.startsWith("audio/") || mimeFromExt(it) == "audio/*" } -> "audio/*"
        else -> "*/*"
    }
}

internal fun mimeFromExt(token: String): String = when (token.trimStart('.')) {
    "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif" -> "image/*"
    "pdf" -> "application/pdf"
    "doc", "docx" -> "application/msword"
    "xls", "xlsx" -> "application/vnd.ms-excel"
    "ppt", "pptx" -> "application/vnd.ms-powerpoint"
    "txt", "csv" -> "text/plain"
    "mp4", "mov", "avi", "mkv" -> "video/*"
    "mp3", "wav", "m4a", "aac" -> "audio/*"
    "zip", "rar", "7z" -> "application/zip"
    else -> "*/*"
}

/** 解码并按最长边缩放；失败返回 null（调用方再退回原始字节）。 */
private fun decodeScaledBitmap(
    resolver: android.content.ContentResolver,
    uri: Uri,
    maxDim: Int
): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching { resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= maxDim || bounds.outHeight / (sample * 2) >= maxDim) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val bmp = runCatching {
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }.getOrNull() ?: return null
    val longest = maxOf(bmp.width, bmp.height)
    if (longest <= maxDim) return bmp
    val scale = maxDim.toFloat() / longest
    val w = (bmp.width * scale).toInt().coerceAtLeast(1)
    val h = (bmp.height * scale).toInt().coerceAtLeast(1)
    val scaled = runCatching { Bitmap.createScaledBitmap(bmp, w, h, true) }.getOrNull() ?: return bmp
    if (scaled !== bmp) bmp.recycle()
    return scaled
}

/** 限长读取；超过 limit 返回 null（避免把超大文件塞进 evaluateJavascript）。 */
private fun readAllLimited(resolver: android.content.ContentResolver, uri: Uri, limit: Int): ByteArray? {
    val input = resolver.openInputStream(uri) ?: return null
    input.use { ins ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val n = ins.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}

/**
 * 把用户选中的文件编码成页面回传用的 dataURL JSON：图片先缩放到 ≤1600px 再压 JPEG，
 * 保证 evaluateJavascript 传参不超限；非图片文件限制在 3MB 内。
 */
private fun encodePickedFile(context: android.content.Context, uri: Uri, kind: String): JSONObject? {
    val resolver = context.contentResolver
    val mimeRaw = runCatching { resolver.getType(uri) }.getOrNull().orEmpty()
    val isImage = mimeRaw.startsWith("image/") || kind == "image"
    var mime = mimeRaw.ifBlank { if (isImage) "image/jpeg" else "application/octet-stream" }
    var bytes: ByteArray? = null
    if (isImage) {
        val plans = listOf(1600 to 82, 1280 to 74, 1024 to 66)
        for ((dim, quality) in plans) {
            val bmp = runCatching { decodeScaledBitmap(resolver, uri, dim) }.getOrNull() ?: break
            val out = ByteArrayOutputStream()
            val ok = runCatching { bmp.compress(Bitmap.CompressFormat.JPEG, quality, out) }.getOrDefault(false)
            bmp.recycle()
            val data = out.toByteArray()
            if (ok && data.isNotEmpty() && (data.size <= 900_000 || dim == plans.last().first)) {
                bytes = data
                mime = "image/jpeg"
                break
            }
        }
    }
    if (bytes == null) {
        val limit = if (isImage) 6 * 1024 * 1024 else 3 * 1024 * 1024
        bytes = runCatching { readAllLimited(resolver, uri, limit) }.getOrNull()
    }
    val data = bytes ?: return null
    if (data.isEmpty()) return null
    val b64 = Base64.encodeToString(data, Base64.NO_WRAP)
    val name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        ?: if (isImage) "image.jpg" else "file"
    return JSONObject().apply {
        put("dataUrl", "data:$mime;base64,$b64")
        put("name", name)
        put("mime", mime)
        put("size", data.size)
    }
}

/** 页面 JS confirm 的待处理对话框（必须且只能回调一次 confirm/cancel）。 */
private class JsConfirmState(val message: String, val result: JsResult)

/** WebView 当前 URL 的线程安全快照（JS 接口在子线程回调，不能直接读 WebView）。 */
private class UrlHolder {
    @Volatile
    var value: String = ""
}

/** 学习通页面可调用的原生能力；只响应 chaoxing 域，避免被其它网页滥用。 */
private class DndJsBridge(
    private val currentUrl: () -> String,
    private val onPick: (String) -> Unit,
    private val onLog: (String) -> Unit,
    private val onToast: (String) -> Unit,
    private val onExit: () -> Unit,
    private val onPcWork: (String) -> Unit
) {
    private fun trusted(): Boolean = currentUrl().contains("chaoxing.com")

    @JavascriptInterface
    fun pickFile(kind: String?) {
        if (!trusted()) return
        onPick(if (kind == "file") "file" else "image")
    }

    @JavascriptInterface
    fun log(msg: String?) {
        if (!trusted()) return
        onLog(msg.orEmpty())
    }

    @JavascriptInterface
    fun toast(msg: String?) {
        if (!trusted()) return
        onToast(msg.orEmpty())
    }

    /** 页面要求退出（保存并退出 / 提交成功后关闭作答页）。 */
    @JavascriptInterface
    fun exitDetail() {
        if (!trusted()) return
        onExit()
    }

    /** 「继续答题」的移动版 URL → 原生打开电脑版作答页（失败会回退移动版）。 */
    @JavascriptInterface
    fun openPcWork(url: String?) {
        if (!trusted() || url.isNullOrBlank()) return
        onPcWork(url.take(4096))
    }
}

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
    val density = LocalDensity.current
    val imeBottomPx by ImeSettledState.bottomPx
    // 键盘高度变化用 200ms 过渡：不再「先被键盘盖住、再整块跳上来」
    val imeBottomDp by animateDpAsState(
        targetValue = with(density) { imeBottomPx.toDp() },
        animationSpec = tween(durationMillis = 200),
        label = "imeBottom"
    )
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
    // 电脑版作答页（移动页只有拍照桥）：成功用电脑页，失败自动回退手机版
    var pcMode by remember { mutableStateOf(false) }
    var pcReady by remember { mutableStateOf(false) }
    var pcAttemptHost by remember { mutableStateOf(0) }
    var pcFallbackUrl by remember { mutableStateOf("") }
    var pcProbeSeq by remember { mutableStateOf(0) }
    // 403 降级阶段：0/1=主域PC/移动UA；2/3=备用域PC/移动UA；4/6=探测登录态；5/7=登录后重试；9=放弃
    var pcPhase by remember { mutableStateOf(0) }
    var pcLoginToasted by remember { mutableStateOf(false) }
    // WebView 默认 UA（诊断用：对比「不伪装桌面 UA」时是否还会被 403）
    var wsDefaultUa by remember { mutableStateOf("") }
    // 只有用户手动点刷新/重试时才提示成功/失败（自动加载不打扰）
    var manualRefresh by remember { mutableStateOf(false) }

    fun toast(msg: String) {
        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    // 网页里的「拍照/图片/附件」入口：统一弹 App 自己的「选择来源」弹窗（拍照/相册/文件）
    var fileChooserCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    var pendingCaptureFile by remember { mutableStateOf<File?>(null) }
    // 作答页相机按钮/加号走学习通 App 原生桥：拦截后弹「选择来源」，选完再回传页面
    var bridgePickKind by remember { mutableStateOf<String?>(null) }
    var pendingBridgeCapture by remember { mutableStateOf<File?>(null) }
    var pickPrompt by remember { mutableStateOf<PickPrompt?>(null) }
    // 作答中返回：先问「保存并退出 / 不保存 / 取消」（学习通 App 的行为）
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

    /** 把桥接选择器的结果回传给页面（uri=null 表示取消）。图片先压成 dataURL 再注入。 */
    fun deliverBridgePick(uri: Uri?, kind: String, cleanup: File?) {
        val wv = webRef
        fun resetJs() {
            runCatching { wv?.evaluateJavascript("window.__dndBridge && window.__dndBridge.onPick('{}')", null) }
        }
        if (uri == null) {
            cleanup?.let { runCatching { it.delete() } }
            AppLog.a("作业 选图取消")
            resetJs()
            return
        }
        scope.launch(Dispatchers.IO) {
            val payload = runCatching { encodePickedFile(context, uri, kind) }.getOrNull()
            cleanup?.let { runCatching { it.delete() } }
            withContext(Dispatchers.Main) {
                if (payload == null) {
                    AppLog.w("dndtimetable", "作业 选图读取失败")
                    toast("读取文件失败")
                    resetJs()
                } else if (kind == "image" && !payload.optString("mime").startsWith("image/")) {
                    AppLog.a("作业 选图非图片，已拒绝 mime=${payload.optString("mime")}")
                    toast("该位置只支持图片文件")
                    resetJs()
                } else {
                    AppLog.a("作业 选图回传 ${payload.optInt("size")}B")
                    val js = "window.__dndBridge && window.__dndBridge.onPick(" +
                        JSONObject.quote(payload.toString()) + ")"
                    runCatching { wv?.evaluateJavascript(js, null) }
                }
            }
        }
    }

    /** 作答页相机按钮触发的选择器（文件 + 拍照双入口，选完回传页面）。 */
    val bridgePickLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val kind = bridgePickKind ?: "image"
        val capture = pendingBridgeCapture
        bridgePickKind = null
        pendingBridgeCapture = null
        val picked = runCatching {
            WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        }.getOrNull()
        var uri = picked?.firstOrNull()
        if (uri == null && result.resultCode == Activity.RESULT_OK && capture != null) {
            val hasData = runCatching { capture.length() > 0L }.getOrDefault(false)
            if (hasData) {
                uri = runCatching {
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", capture)
                }.getOrNull()
            }
        }
        deliverBridgePick(uri, kind, capture)
    }

    /** 取消未完成的选择（恢复页面/WebView 的回调状态）。 */
    fun cancelPick(prompt: PickPrompt?) {
        pickPrompt = null
        if (prompt == null) return
        if (prompt.target == PickTarget.WEB_INPUT) {
            pendingCaptureFile?.let { runCatching { it.delete() } }
            pendingCaptureFile = null
            fileChooserCallback?.onReceiveValue(null)
            fileChooserCallback = null
        } else {
            bridgePickKind = null
            pendingBridgeCapture?.let { runCatching { it.delete() } }
            pendingBridgeCapture = null
            runCatching {
                webRef?.evaluateJavascript("window.__dndBridge && window.__dndBridge.onPick('{}')", null)
            }
        }
    }

    /** 把选择器结果交给对应的接收方（页面 file input / 学习通桥）。 */
    fun launchToTarget(target: PickTarget, intent: Intent): Boolean {
        val ok = runCatching {
            when (target) {
                PickTarget.WEB_INPUT -> fileChooserLauncher.launch(intent)
                PickTarget.BRIDGE -> bridgePickLauncher.launch(intent)
            }
        }.isSuccess
        if (!ok) {
            AppLog.w("dndtimetable", "作业 选择器启动失败")
            toast("无法打开选择器")
        }
        return ok
    }

    /** 「选择来源」弹窗里的某一项：拍照 / 相册 / 文件。 */
    fun launchPickSource(source: String) {
        val p = pickPrompt ?: return
        pickPrompt = null
        when (source) {
            "camera" -> {
                val cam = buildCameraCapture(context)
                if (cam == null) {
                    toast("无法打开相机")
                    cancelPick(p)
                    return
                }
                val (intent, f) = cam
                when (p.target) {
                    PickTarget.WEB_INPUT -> pendingCaptureFile = f
                    PickTarget.BRIDGE -> pendingBridgeCapture = f
                }
                if (!launchToTarget(p.target, intent)) cancelPick(p)
            }
            "album" -> if (!launchToTarget(p.target, buildAlbumIntent(p.multiple))) cancelPick(p)
            else -> {
                val fileMime = if (p.kind == "image") "image/*" else "*/*"
                if (!launchToTarget(p.target, buildFileIntent(fileMime))) cancelPick(p)
            }
        }
    }

    /** 学习通作答页的相机/加号按钮触发的选文件请求：先弹「选择来源」。 */
    fun startBridgePick(kind: String) {
        pickPrompt?.let { cancelPick(it) }
        AppLog.a("作业 选图入口 kind=$kind")
        bridgePickKind = kind
        pickPrompt = PickPrompt(
            target = PickTarget.BRIDGE,
            kind = kind,
            mime = if (kind == "file") "*/*" else "image/*",
            multiple = false
        )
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
        // 信息页是移动版：确保 UA/电脑版状态复位
        pcMode = false
        pcReady = false
        pcAttemptHost = 0
        pcPhase = 0
        pcFallbackUrl = ""
        webRef?.settings?.userAgentString = HOMEWORK_UA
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
        pcMode = false
        pcReady = false
        pcAttemptHost = 0
        pcPhase = 0
        pcFallbackUrl = ""
        webRef?.settings?.userAgentString = HOMEWORK_UA
        jsDialog?.result?.let { runCatching { it.cancel() } }
        jsDialog = null
        AppLog.a("作业 退出详情")
        if (reloadList) {
            loading = true
            loadFailed = false
            hashForced = false
            webRef?.loadUrl(HOMEWORK_URL)
        }
    }

    /** 返回：没作答就直接退出；作答页写过内容才弹「保存并退出 / 不保存 / 取消」。 */
    fun requestExit() {
        if (!detailMode) return
        val wv = webRef
        val u = wv?.url.orEmpty()
        val answerPage = u.contains("/work/phone/doHomeWork") || u.contains("/work/dowork") ||
            u.contains("/work/preview")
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

    /** 保存并退出：让页面先执行自己的保存（保存按钮/保存函数），随后退出到列表。 */
    fun saveAndExit() {
        exitPrompt = false
        if (!detailMode) return
        AppLog.a("作业 保存并退出")
        val waitMs = if (pcMode) 2500L else 1600L
        runCatching {
            webRef?.evaluateJavascript("window.__dndBridge && window.__dndBridge.saveAndExit()", null)
        }
        // 页面 JS 保存后会调 exitDetail；这里再兜底一次，避免页面没有保存入口时卡住
        scope.launch {
            delay(waitMs)
            if (detailMode) exitDetail(true)
        }
    }

    fun discardAndExit() {
        exitPrompt = false
        AppLog.a("作业 不保存退出")
        webRef?.stopLoading()
        exitDetail(true)
    }

    // ---------------- 电脑版作答页：手机布局注入 / 换域 / 回退 ----------------

    /** 给电脑版页面注入「手机布局 + 桥脚本」（桥里已包含样式注入与 iframe 适配）。 */
    fun injectPcPage(view: WebView) {
        val js = PC_BRIDGE_JS + "\ntry { window.__dndBridge.mobile(" + JSONObject.quote(PC_MOBILE_CSS) + "); } catch(e){}"
        view.evaluateJavascript(js, null)
        AppLog.a("作业 PC 手机布局已注入")
    }

    /** 记录两个域的 Cookie 情况（只记数量和 cookie 名，不记值），用于判断电脑版登录态。 */
    fun logPcCookies(tag: String) {
        val cm = CookieManager.getInstance()
        for (host in listOf(PC_HOST_PRIMARY, PC_HOST_ALT)) {
            val raw = runCatching { cm.getCookie("https://" + host + "/") }.getOrNull().orEmpty()
            val names = raw.split(';').map { it.trim().substringBefore('=') }.filter { it.isNotBlank() }
            AppLog.a("作业 PC Cookie[$host] n=${names.size} 标记=$tag")
            if (names.isNotEmpty()) AppLog.a("作业 PC CookieNames[$host] ${names.take(30).joinToString(",")}")
        }
    }

    /** 电脑版不可用：切回现有手机版作答页（保底不退化，手机页原来的桥逻辑仍在）。 */
    fun fallbackToMobile(reason: String) {
        if (!pcMode) return
        val target = pcFallbackUrl
        pcMode = false
        pcReady = false
        pcPhase = 0
        AppLog.a("作业 PC 回退手机版 原因=$reason")
        webRef?.settings?.userAgentString = HOMEWORK_UA
        if (target.isBlank()) {
            webRef?.stopLoading()
            exitDetail(true)
            return
        }
        toast("已切换为手机版页面")
        webRef?.stopLoading()
        webRef?.loadUrl(target)
    }

    /** 主域登录态/模板异常时，在备用域（与移动页同域）重试一次。 */
    fun retryPcAltHost(): Boolean {
        if (pcAttemptHost != 0 || pcFallbackUrl.isBlank()) return false
        val altUrl = toPcWorkUrl(pcFallbackUrl, PC_HOST_ALT) ?: return false
        pcAttemptHost = 1
        pcPhase = 2
        pcReady = false
        detailLoading = true
        webRef?.settings?.userAgentString = PC_UA
        AppLog.a("作业 PC 换备用域重试")
        webRef?.stopLoading()
        webRef?.loadUrl(altUrl)
        return true
    }

    /** 按「域名 + UA + 阶段」加载电脑版入口页（403 降级链共用）。 */
    fun loadPcTask(host: String, ua: String, phase: Int) {
        if (!pcMode) return
        val pcUrl = toPcWorkUrl(pcFallbackUrl, host)
        if (pcUrl == null) {
            fallbackToMobile("电脑版入口不可用")
            return
        }
        pcPhase = phase
        pcAttemptHost = if (host == PC_HOST_PRIMARY) 0 else 1
        pcReady = false
        detailLoading = true
        AppLog.a("作业 PC 尝试 host=$host phase=$phase ua=${if (ua == PC_UA) "PC" else "MOBILE"}")
        webRef?.settings?.userAgentString = ua
        webRef?.stopLoading()
        webRef?.loadUrl(pcUrl)
    }

    /** 探测电脑版是否已登录：加载电脑版首页（未登录会在 onPageFinished 的登录分支停住让用户登录）。 */
    fun loadPcHome(ua: String, phase: Int) {
        if (!pcMode) return
        pcPhase = phase
        pcAttemptHost = 0
        pcReady = false
        detailLoading = true
        AppLog.a("作业 PC 探测登录态 phase=$phase ua=${if (ua == PC_UA) "PC" else "MOBILE"}")
        webRef?.settings?.userAgentString = ua
        webRef?.stopLoading()
        webRef?.loadUrl(PC_HOME_URL)
    }

    /**
     * 用原生 HTTP（带同一套 Cookie）对照探测电脑版：区分「服务端拒绝请求」与「WebView 被拦」。
     * 只记录状态码 / host+path / 错误页摘要，不记录 URL 参数与 Cookie 值。
     */
    fun probePcHttp(mobileUrl: String) {
        val pcUrl = toPcWorkUrl(mobileUrl, PC_HOST_PRIMARY) ?: return
        val altUrl = toPcWorkUrl(mobileUrl, PC_HOST_ALT) ?: return
        val defaultUa = wsDefaultUa.ifBlank { HOMEWORK_UA }
        val cm = CookieManager.getInstance()
        scope.launch(Dispatchers.IO) {
            fun probe(name: String, url: String, ua: String, referer: String?) {
                runCatching {
                    val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 6000
                        readTimeout = 6000
                        instanceFollowRedirects = false
                        setRequestProperty("User-Agent", ua)
                        setRequestProperty(
                            "Accept",
                            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
                        )
                        val ck = runCatching { cm.getCookie(url) }.getOrNull().orEmpty()
                        if (ck.isNotBlank()) setRequestProperty("Cookie", ck)
                        if (!referer.isNullOrBlank()) setRequestProperty("Referer", referer)
                    }
                    val code = conn.responseCode
                    val loc = conn.getHeaderField("Location").orEmpty()
                    var raw = ""
                    if (code >= 400) {
                        raw = runCatching {
                            conn.errorStream?.use { ins ->
                                val b = ByteArray(4096)
                                val n = ins.read(b)
                                if (n <= 0) "" else String(b, 0, n, Charsets.UTF_8)
                            }
                        }.getOrNull().orEmpty()
                    }
                    runCatching { conn.disconnect() }
                    val text = raw.replace(Regex("<[^>]*>"), " ")
                        .replace(Regex("https?://[^\\s\"'<>]+"), "[url]")
                        .replace(Regex("\\s+"), " ").trim().take(100)
                    val locBrief = if (loc.isBlank()) "" else urlBrief(loc)
                    AppLog.a("作业 PC HTTP探测 $name = $code loc=$locBrief text=$text")
                }.onFailure {
                    AppLog.w("dndtimetable", "作业 PC HTTP探测 $name 异常 ${it.message?.take(40)}")
                }
            }
            probe("主域首页+PCUA", PC_HOME_URL, PC_UA, null)
            probe("主域首页+移动UA", PC_HOME_URL, HOMEWORK_UA, null)
            probe("主域首页+默认UA", PC_HOME_URL, defaultUa, null)
            probe("主域首页+PCUA+Referer", PC_HOME_URL, PC_UA, PC_HOME_URL)
            probe("主域作业页+PCUA", pcUrl, PC_UA, PC_HOME_URL)
            probe("主域作业页+移动UA", pcUrl, HOMEWORK_UA, PC_HOME_URL)
            probe("备用域首页+PCUA", "https://" + PC_HOST_ALT + "/", PC_UA, null)
            probe("备用域作业页+PCUA", altUrl, PC_UA, "https://" + PC_HOST_ALT + "/")
            probe("移动列表页+移动UA", HOMEWORK_URL, HOMEWORK_UA, null)
        }
    }

    /** 打开电脑版作答页：主域/备用域 × PC/移动 UA 逐级尝试，全失败再探测登录态/回退手机版。 */
    fun openPcWork(mobileUrl: String) {
        if (toPcWorkUrl(mobileUrl, PC_HOST_PRIMARY) == null) {
            AppLog.a("作业 PC 转换失败，保留手机版")
            return
        }
        pcMode = true
        pcReady = false
        pcPhase = 0
        pcAttemptHost = 0
        pcFallbackUrl = mobileUrl
        AppLog.a("作业 PC 打开")
        logPcCookies("打开")
        probePcHttp(mobileUrl)
        loadPcTask(PC_HOST_PRIMARY, PC_UA, 0)
        // 兜底：电脑页长时间没就绪就回退手机版，避免卡在加载中（含用户手动登录时间）
        webRef?.postDelayed({
            if (pcMode && !pcReady && detailLoading) fallbackToMobile("加载超时")
        }, 20_000)
    }

    /** 入口页/未知页：探针确认是否真的可用；不能用就换域/回退。 */
    fun probePcPage(view: WebView, reason: String) {
        val seq = ++pcProbeSeq
        view.evaluateJavascript(PC_PROBE_JS) { raw ->
            if (!pcMode || pcReady || seq != pcProbeSeq) return@evaluateJavascript
            val text: String? = runCatching {
                val v = JSONTokener(raw ?: "").nextValue()
                if (v is String) v else raw
            }.getOrNull()
            val info = text?.let { runCatching { JSONObject(it) }.getOrNull() }
            val qn = info?.optInt("n") ?: 0
            val title = info?.optString("t").orEmpty()
            AppLog.a("作业 PC 探针 q=$qn title=${title.take(16)}")
            if (qn > 0) {
                pcReady = true
                detailLoading = false
                AppLog.a("作业 PC 页类型=${pcPageKind(urlHolder.value)}")
                injectPcPage(view)
            } else if (!retryPcAltHost()) {
                fallbackToMobile(reason)
            }
        }
    }

    /**
     * 详情内返回：默认退出到原生列表（不再 goBack）。
     * 作答页会先弹「保存并退出 / 不保存 / 取消」；信息页直接退出。
     * 列表在隐藏的 WebView 里后台刷新（拿最新提交状态），所以不会闪学习通页面。
     */
    fun detailBack() {
        if (!detailMode) return
        requestExit()
    }

    BackHandler(enabled = detailMode && !exitPrompt) { detailBack() }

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
        if (wsDefaultUa.isBlank()) wsDefaultUa = settings.userAgentString.orEmpty()
        settings.userAgentString = HOMEWORK_UA
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        // 学习通作答页的相机/加号走 App 原生 JS Bridge：把「选图/附件」请求接到 App 自己的「选择来源」
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        addJavascriptInterface(
            DndJsBridge(
                currentUrl = { urlHolder.value },
                onPick = { kind -> mainHandler.post { startBridgePick(kind) } },
                onLog = { msg -> AppLog.a("作业桥 ${msg.take(2000)}") },
                onToast = { msg -> mainHandler.post { toast(msg.take(80)) } },
                onExit = { mainHandler.post { if (detailMode) exitDetail(true) } },
                onPcWork = { mobileUrl -> mainHandler.post { openPcWork(mobileUrl) } }
            ),
            "DndBridge"
        )
        // 电脑版页面里点附件/图片的「下载」：交给系统下载器（带 Cookie，通知栏可打开）
        setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            if (pcMode && url.startsWith("http")) {
                enqueuePcDownload(ctx, url, contentDisposition, mimeType)
            }
        }
        webChromeClient = object : WebChromeClient() {
            /**
             * 页面里真正的 `<input type=file>`（附件/图片）走这里：弹 App 自己的「选择来源」
             * （拍照 / 相册 / 文件），accept 与多选跟随页面声明。
             */
            override fun onShowFileChooser(
                webView: WebView,
                callback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                pickPrompt?.let { cancelPick(it) }
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = callback
                // 告诉页面「系统选择器已经弹了」，避免注入脚本的兜底再弹一次
                runCatching {
                    webView.evaluateJavascript(
                        "window.__dndBridge && (window.__dndBridge.chooserAt = Date.now())", null
                    )
                }
                val params = fileChooserParams
                val mime = normalizeAcceptMime(params?.acceptTypes)
                val multiple = params?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                AppLog.a("作业 fileChooser mime=$mime capture=${params?.isCaptureEnabled == true} multiple=$multiple")
                pendingCaptureFile = null
                pickPrompt = PickPrompt(
                    target = PickTarget.WEB_INPUT,
                    kind = if (mime.startsWith("image/")) "image" else "file",
                    mime = mime,
                    multiple = multiple
                )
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
                urlHolder.value = url
                // 详情态里导航回列表页：立刻切回原生列表，避免闪一下学习通「我的作业」页面
                if (detailMode && !detailLoading && url.contains("chaoxing-assignment")) {
                    detailMode = false
                    AppLog.a("作业 详情返回列表")
                    loading = true
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                CookieManager.getInstance().flush()
                urlHolder.value = url
                if (url.contains("passport2.chaoxing.com") || url.contains("/login")) {
                    if (pcMode && !pcReady) {
                        // 电脑版需要登录：停在登录页，让用户登录一次（登录后自动回电脑版入口）
                        AppLog.a("作业 PC 遇到登录页 phase=$pcPhase")
                        detailLoading = false
                        loginNeeded = true
                        loading = false
                        loadFailed = false
                        if (!pcLoginToasted) {
                            pcLoginToasted = true
                            toast("请登录一次电脑版")
                        }
                        return
                    }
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
                        // 旧列表页迟到的加载完成（刚点开详情 / 退出详情时后台刷新列表）：
                        // 只要当前地址已不在列表页就忽略，别把详情踢回列表
                        if (detailLoading) return
                        if (!view.url.orEmpty().contains("chaoxing-assignment")) return
                        // 网页自己回到了列表：退出详情并重新加载列表拿最新状态
                        detailMode = false
                        detailLoading = false
                        AppLog.a("作业 详情返回列表")
                        loading = true
                        hashForced = false
                        view.loadUrl(HOMEWORK_URL)
                    } else if (pcMode) {
                        if (pcPhase == 4 || pcPhase == 6) {
                            // 电脑版登录态探测页（首页/个人空间）加载完成：非作业页 = 已登录，回入口页重试
                            if (pcPageKind(url) == "other") {
                                AppLog.a("作业 PC 电脑版已登录 phase=$pcPhase host=" + urlBrief(url))
                                if (pcPhase == 4) {
                                    loadPcTask(PC_HOST_PRIMARY, PC_UA, 5)
                                } else {
                                    loadPcTask(PC_HOST_PRIMARY, HOMEWORK_UA, 7)
                                }
                            }
                            return
                        }
                        // 电脑版作答页：识别页面类型；就绪则注入手机布局，否则换域/回退手机版
                        val kind = pcPageKind(url)
                        when (kind) {
                            "dowork", "preview", "prompt" -> {
                                pcReady = true
                                detailLoading = false
                                AppLog.a("作业 PC 页类型=$kind host=" + urlBrief(url))
                                injectPcPage(view)
                            }
                            "task" -> view.postDelayed({
                                // 入口页可能还在 JS 跳转：稍等，仍停在入口页再判定（403 降级链中不重复探测）
                                if (pcMode && !pcReady && (pcPhase == 0 || pcPhase == 5 || pcPhase == 7) &&
                                    pcPageKind(urlHolder.value) == "task"
                                ) {
                                    probePcPage(view, "任务页未跳转")
                                }
                            }, 2500)
                            else -> {
                                // 作答页之后的其它页面（提交结果/附件预览等）：保持当前页面，不改动
                                if (pcReady) {
                                    AppLog.a("作业 PC 其它页面")
                                } else {
                                    view.postDelayed({
                                        if (pcMode && !pcReady) probePcPage(view, "未知页面")
                                    }, 800)
                                }
                            }
                        }
                    } else {
                        detailLoading = false
                        // 注入详情页桥：导航桥（继续答题）+ 选图/附件桥（作答页相机按钮）
                        view.evaluateJavascript(DETAIL_BRIDGE_JS) {
                            AppLog.a("作业 详情桥已注入")
                        }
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
                    if (pcMode && !pcReady) {
                        fallbackToMobile("加载失败 ${error.errorCode}")
                        return
                    }
                    loading = false
                    detailLoading = false
                    loadFailed = true
                    AppLog.w("dndtimetable", "作业 页面加载失败 code=${error.errorCode}")
                }
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: android.webkit.WebResourceResponse
            ) {
                if (!request.isForMainFrame || !pcMode || pcReady) return
                if (errorResponse.statusCode < 400) return
                AppLog.a(
                    "作业 PC HTTP ${errorResponse.statusCode} mime=${errorResponse.mimeType ?: "?"} " +
                        "host=${urlBrief(urlHolder.value)} text=${httpErrorSnippet(errorResponse)}"
                )
                logPcCookies("HTTP${errorResponse.statusCode}")
                when (pcPhase) {
                    0 -> loadPcTask(PC_HOST_PRIMARY, HOMEWORK_UA, 1)
                    1 -> loadPcTask(PC_HOST_ALT, PC_UA, 2)
                    2 -> loadPcTask(PC_HOST_ALT, HOMEWORK_UA, 3)
                    3 -> loadPcHome(PC_UA, 4)
                    4 -> loadPcHome(HOMEWORK_UA, 6)
                    5 -> loadPcTask(PC_HOST_ALT, PC_UA, 7)
                    else -> {
                        AppLog.a("作业 PC 全部尝试被拒 phase=$pcPhase HTTP=${errorResponse.statusCode}")
                        pcPhase = 9
                        fallbackToMobile("电脑版 HTTP ${errorResponse.statusCode}")
                    }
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
                pcMode = false
                pcReady = false
                pcPhase = 0
                pcFallbackUrl = ""
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = null
                pendingCaptureFile = null
                pendingBridgeCapture = null
                bridgePickKind = null
                jsDialog?.result?.let { runCatching { it.cancel() } }
                jsDialog = null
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

    // 键盘：动画期间不 resize（跟手），动画结束由 ImeSettledState 给最终高度、只 resize 一次，
    // 既不会逐帧重排软件层 WebView，动画结束后光标位置也正确。
    Column(Modifier.fillMaxSize()) {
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
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .padding(bottom = imeBottomDp)
        ) {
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
                    pendingCaptureFile?.let { runCatching { it.delete() } }
                    pendingCaptureFile = null
                    pendingBridgeCapture?.let { runCatching { it.delete() } }
                    pendingBridgeCapture = null
                    bridgePickKind = null
                    pickPrompt = null
                    jsDialog?.result?.let { runCatching { it.cancel() } }
                    jsDialog = null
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

    // 「选择来源」：底部面板（拍照 / 相册 / 文件；文件可选 docx、java、c、视频、音频等任意文件）
    val prompt = pickPrompt
    if (prompt != null) {
        ModalBottomSheet(
            onDismissRequest = { cancelPick(prompt) },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            dragHandle = null,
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

    // 作答中返回：底部面板（保存并退出 / 不保存 / 取消，对齐学习通 App）
    if (exitPrompt) {
        ModalBottomSheet(
            onDismissRequest = { exitPrompt = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            dragHandle = null,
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

/** 底部面板标题（学习通 App 风格：灰字居中）。 */
@Composable
private fun SheetTitle(text: String) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 14.dp),
        textAlign = TextAlign.Center,
        fontSize = 15.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** 底部面板整行选项（上下细分隔线、居中、可点）。 */
@Composable
private fun SheetRow(text: String, color: Color = Color.Unspecified, onClick: () -> Unit) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
    Text(
        text,
        Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 16.dp),
        textAlign = TextAlign.Center,
        fontSize = 17.sp,
        color = if (color == Color.Unspecified) MaterialTheme.colorScheme.onSurface else color
    )
}

private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

private fun formatTime(epochMs: Long): String =
    runCatching {
        Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(TIME_FMT)
    }.getOrDefault("—")
