@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package com.dndtimetable.ui

import com.dndtimetable.system.AppLog

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.material3.Button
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.dndtimetable.data.HomeworkCache
import com.dndtimetable.di.AppGraph
import com.dndtimetable.domain.HomeworkBucket
import com.dndtimetable.domain.HomeworkGroup
import com.dndtimetable.domain.HomeworkItem
import com.dndtimetable.domain.HomeworkList
import com.dndtimetable.domain.PcCourse
import com.dndtimetable.domain.PcHomeworkParser
import com.dndtimetable.domain.PcWork
import com.dndtimetable.system.DevClock
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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

private const val PC_HOME_URL = "https://mooc1.chaoxing.com/"

/** 课程列表（PC，HTML）：v=时间戳，size 一次拉全。 */
private const val PC_COURSE_LIST_URL =
    "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/courses/list?v=%d&start=0&size=500"
private const val PC_COURSE_LIST_URL_ALT =
    "https://mooc2-ans.chaoxing.com/visit/courses/list?v=%d&start=0&size=500"
private const val PC_COURSE_LIST_URL_ALT2 =
    "https://mooc1.chaoxing.com/mooc2-ans/visit/courselistdata?v=%d&rss=1&start=0&size=500"

/** 课程主页（PC，HTML）：含 cpi / workEnc 等隐藏字段。 */
private const val PC_COURSE_MIDDLE_URL =
    "https://mooc1.chaoxing.com/visit/stucoursemiddle?courseid=%s&clazzid=%s"

/** 作业列表（PC，返回 HTML 片段；需 X-Requested-With）。 */
private const val PC_WORK_LIST_URL =
    "https://mooc1.chaoxing.com/mooc2/work/list?courseId=%s&classId=%s&enc=%s"
private const val PC_WORK_LIST_URL_ALT =
    "https://mooc1.chaoxing.com/mooc-ans/mooc2/work/list?courseId=%s&classId=%s&enc=%s"

/** 电脑版页面用桌面 UA。 */
private const val PC_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

/**
 * 电脑版登录页（`passport2.chaoxing.com/login`）的手机布局适配。
 * 登录页本身是 PC 页面（固定宽度），这里只做「前端布局重排」：容器改自适应宽度、
 * 左栏登录表单与右栏扫码改为上下排列、输入框/按钮撑满宽度，不更换页面版本。
 */
private const val PC_LOGIN_CSS = """
html,body{width:100%!important;max-width:100%!important;height:auto!important;min-height:100%!important;overflow-x:hidden!important;overflow-y:auto!important;background:#F2F4F7!important;}
body{padding:0!important;margin:0!important;}
/* 关键：电脑版把卡片绝对定位并垂直居中（top:50%; transform），手机宽度下会裁掉上半部分 → 改回正常文档流 */
.lg-container{position:static!important;height:auto!important;min-height:100%!important;overflow:visible!important;background:#F2F4F7!important;border:0!important;padding:0 12px 24px!important;box-sizing:border-box!important;}
.lg-container .main,.main,.default-login-main{position:static!important;top:auto!important;left:auto!important;transform:none!important;margin:10px auto!important;padding:0!important;width:100%!important;max-width:420px!important;min-width:0!important;background:#ffffff!important;box-shadow:none!important;border-radius:14px!important;box-sizing:border-box!important;}
.dz-logo{display:none!important;}
.lg-top{display:none!important;}
.default-login{position:static!important;display:block!important;width:100%!important;max-width:100%!important;height:auto!important;min-height:0!important;overflow:visible!important;padding:8px 0 0!important;background:#ffffff!important;box-shadow:none!important;border-radius:14px!important;box-sizing:border-box!important;}
.default-login .left,#leftdiv{float:none!important;position:static!important;width:100%!important;max-width:100%!important;height:auto!important;padding:10px 16px 8px!important;box-sizing:border-box!important;}
.default-login .right,#rightdiv{position:static!important;float:none!important;top:auto!important;right:auto!important;bottom:auto!important;width:100%!important;max-width:100%!important;height:auto!important;padding:10px 16px 18px!important;border-left:0!important;border-top:1px dashed #F0F0F0!important;box-sizing:border-box!important;text-align:center!important;}
.default-login .right .ecode-box{width:auto!important;max-width:200px!important;margin:0 auto 10px!important;padding:12px!important;}
.default-login .right .ecode-box img{width:160px!important;height:160px!important;}
.default-login .right .tip{margin-bottom:8px!important;}
.lg-title{font-size:20px!important;margin:6px 0 18px!important;text-align:left!important;}
#loginTip{font-size:13px!important;line-height:1.5!important;}
.lg-container .lg-item{width:100%!important;line-height:normal!important;position:relative!important;margin:0 0 14px!important;}
.lg-container .lg-item input{width:100%!important;height:46px!important;box-sizing:border-box!important;border-radius:23px!important;font-size:16px!important;padding:0 24px 0 48px!important;}
.item-tel{width:100%!important;margin:0 0 14px!important;position:relative!important;}
.item-tel .tel-area{display:none!important;}
.item-tel .ipt-focus,#phone{width:100%!important;box-sizing:border-box!important;height:46px!important;border-radius:23px!important;font-size:16px!important;padding:0 24px 0 48px!important;}
.btns-box{width:100%!important;margin-top:4px!important;position:relative!important;}
.lg-container .btn-big-blue,#loginBtn{width:100%!important;height:46px!important;line-height:46px!important;margin-top:14px!important;font-size:17px!important;border-radius:23px!important;background:linear-gradient(90deg,#5B8DFF,#4A6BFF)!important;background-size:cover!important;box-shadow:none!important;}
.clearaft{width:100%!important;}
.auto-lg-next,.lg-opr-right{font-size:13px!important;}
.tips,.tipsCon{font-size:12px!important;line-height:1.7!important;text-align:center!important;}
input,textarea,select{font-size:16px!important;}
img{max-width:100%!important;height:auto!important;}
"""

/** 登录页注入：写手机 viewport + 上方布局样式（幂等），并把页面滚回顶部。 */
private const val LOGIN_ADAPT_HEAD = """(function(){try{
var m=document.querySelector('meta[name="viewport"]');
if(!m){m=document.createElement('meta');m.setAttribute('name','viewport');(document.head||document.documentElement).appendChild(m);}
m.setAttribute('content','width=device-width, initial-scale=1');
if(!document.getElementById('dnd-login-mobile')){
var s=document.createElement('style');s.id='dnd-login-mobile';s.textContent="""

private const val LOGIN_ADAPT_TAIL =
    """;(document.head||document.documentElement).appendChild(s);}
try{document.querySelectorAll('.lg-top').forEach(function(e){e.style.display='none';});}catch(e){}
var n=0;(function fix(){try{window.scrollTo(0,0);document.documentElement.scrollTop=0;if(document.body)document.body.scrollTop=0;}catch(e){}if(++n<12)setTimeout(fix,100);})();
}catch(e){}})()"""

/** 从 URL query 里取参数（只用于 cpi/enc 等参数，不写日志）。 */
private fun queryParam(url: String?, name: String): String? {
    if (url.isNullOrBlank()) return null
    val rawQuery = runCatching { java.net.URI(url).rawQuery }.getOrNull() ?: return null
    for (pair in rawQuery.split('&')) {
        val idx = pair.indexOf('=')
        val key = if (idx >= 0) pair.substring(0, idx) else pair
        if (key != name) continue
        val value = if (idx >= 0) pair.substring(idx + 1) else ""
        return runCatching { java.net.URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
            .takeIf { it.isNotBlank() }
    }
    return null
}

/** 电脑版页面的「手机布局」样式：隐藏电脑外壳、正文 100% 宽、编辑器/图片/表格自适应、底部操作条全宽。 */
private const val PC_MOBILE_CSS = """*{-webkit-tap-highlight-color:transparent!important;}
html,body{width:100%!important;max-width:100%!important;overflow-x:hidden!important;background:#f5f6f8!important;}
body{-webkit-text-size-adjust:100%!important;font-size:15.5px!important;color:#333333!important;padding:10px 0 100px!important;box-sizing:border-box!important;}
img,video{max-width:100%!important;height:auto!important;border-radius:6px!important;}
table{width:100%!important;max-width:100%!important;table-layout:fixed!important;}
header,nav,footer,#header,#footer,.header,.footer,.nav,.navbar,.topbar,.top-bar,.mark_head,.mark_footer,.mark_title,.breadcrumb,.crumb,.sub_nav,.top_nav,.subNav,.topNav,.rightNav,.sidebar,.aside,.paddingTop,.pcHeader,.pc-header{display:none!important;}
[class*="downloadApp"],[class*="download-app"],[class*="appDownload"],[class*="app-download"],[class*="qrcode"]{display:none!important;}
.questionLi,.TiMu,.singleQuesId,.mark_content,.mark_body,.questions,.questionWrap,.questionWrapper{width:100%!important;max-width:100%!important;min-width:0!important;box-sizing:border-box!important;margin:0 0 14px!important;padding:0!important;background:#ffffff!important;border-radius:12px!important;overflow:hidden!important;}
.questionLi:first-child,.TiMu:first-child{margin-top:0!important;}
.mark_name,.TiMu .mark_name,.questionLi h3{font-size:16.5px!important;line-height:1.7!important;font-weight:600!important;color:#171717!important;margin:0!important;padding:16px 16px 10px!important;background:#ffffff!important;}
.qtContent,.stem_answer,.answerList,.optionList{width:100%!important;box-sizing:border-box!important;font-size:15.5px!important;line-height:1.85!important;color:#333333!important;padding:0 16px!important;word-break:break-word!important;overflow-wrap:anywhere!important;}
.stem_answer .clearfix,.answerList>li,.optionList>li{display:block!important;width:100%!important;box-sizing:border-box!important;margin:10px 0!important;padding:12px 14px!important;background:#f7f9fc!important;border:1px solid #e8eef7!important;border-radius:10px!important;font-size:15.5px!important;line-height:1.7!important;min-height:46px!important;}
.stem_answer .clearfix:active,.answerList>li:active,.optionList>li:active{background:#eef4ff!important;}
.num_option{display:inline-block!important;min-width:26px!important;height:26px!important;line-height:26px!important;text-align:center!important;border-radius:50%!important;background:#e8f0ff!important;color:#3A6FF7!important;font-weight:600!important;margin-right:8px!important;font-size:14px!important;}
.answer_p{display:inline!important;}
.edui-editor{width:calc(100vw - 32px)!important;max-width:calc(100vw - 32px)!important;margin:12px auto!important;padding:0!important;border:0!important;border-radius:10px!important;overflow:hidden!important;box-shadow:none!important;background:#ffffff!important;box-sizing:border-box!important;}
.edui-editor-toolbarbox,.edui-toolbar{position:static!important;top:auto!important;height:auto!important;max-height:none!important;overflow:visible!important;white-space:normal!important;background:#f8fafd!important;border:1px solid #e8eef7!important;border-bottom:0!important;border-radius:10px 10px 0 0!important;box-sizing:border-box!important;}
.edui-toolbar>div{float:none!important;display:inline-block!important;vertical-align:middle!important;}
.edui-editor-iframeholder{width:100%!important;max-width:100%!important;height:260px!important;min-height:260px!important;border:1px solid #e8eef7!important;border-radius:0 0 10px 10px!important;box-sizing:border-box!important;overflow:hidden!important;background:#ffffff!important;}
.edui-editor-iframeholder iframe,iframe[id^="ueditor"]{display:block!important;width:100%!important;height:258px!important;min-height:258px!important;border:0!important;background:#ffffff!important;}
textarea,input[type="text"],input[type="number"],input[type="password"]{width:calc(100vw - 32px)!important;max-width:calc(100vw - 32px)!important;box-sizing:border-box!important;margin:10px auto 16px!important;padding:10px 14px!important;font-size:16px!important;line-height:1.6!important;color:#222222!important;background:#ffffff!important;border:1px solid #dbe3ef!important;border-radius:10px!important;min-height:48px!important;}
textarea{min-height:150px!important;}
textarea[style*="display:none"],textarea[style*="display: none"]{display:none!important;}
input[type="hidden"]{display:none!important;}
[module="insertAttach"],.insertAttach,.attachList,.attachment{max-width:calc(100vw - 32px)!important;margin:10px auto!important;padding:10px 12px!important;background:#f7f9fc!important;border:1px solid #e8eef7!important;border-radius:10px!important;box-sizing:border-box!important;}
.dnd-qnav{position:fixed!important;top:0!important;left:0!important;right:0!important;z-index:9999!important;display:flex!important;gap:8px!important;align-items:center!important;padding:8px 12px!important;background:#ffffff!important;border-bottom:1px solid #e8eef7!important;box-shadow:0 2px 8px rgba(0,0,0,0.04)!important;overflow-x:auto!important;box-sizing:border-box!important;}
.dnd-qnav-title{flex:0 0 auto!important;font-size:13px!important;color:#888888!important;margin-right:2px!important;}
.dnd-qnav a,.dnd-qnav button,.dnd-qnav span:not(.dnd-qnav-title),.dnd-qnav li{flex:0 0 auto!important;display:inline-block!important;min-width:36px!important;height:34px!important;line-height:34px!important;text-align:center!important;border:1px solid #d6e0f5!important;border-radius:17px!important;color:#3A6FF7!important;font-size:15px!important;background:#ffffff!important;text-decoration:none!important;list-style:none!important;margin:0!important;padding:0 8px!important;}
.dnd-qnav li a{display:block!important;color:#3A6FF7!important;text-decoration:none!important;line-height:34px!important;}
body.dnd-has-qnav{padding-top:62px!important;}
.dnd-submit{position:fixed!important;right:16px!important;bottom:24px!important;z-index:9999!important;min-width:104px!important;height:48px!important;line-height:48px!important;text-align:center!important;border-radius:24px!important;background:linear-gradient(90deg,#5B8DFF,#4A6BFF)!important;color:#ffffff!important;font-size:17px!important;font-weight:600!important;box-shadow:0 6px 16px rgba(58,111,247,0.35)!important;cursor:pointer!important;letter-spacing:1px!important;}
body.dnd-popup-open .dnd-submit{display:none!important;}
.fix-bottom,.bottomBar,.bottom-bar,.submitBar,.sub_btn,.bottom_btn{left:0!important;right:0!important;bottom:0!important;width:100%!important;max-width:100%!important;box-sizing:border-box!important;padding:8px 12px!important;z-index:9000!important;display:flex!important;gap:8px!important;justify-content:flex-end!important;background:#ffffff!important;border-top:1px solid #eef2f8!important;}
/* 网页弹层改为手机底部弹层 */
.dnd-popup{position:fixed!important;left:12px!important;right:12px!important;top:auto!important;bottom:0!important;width:auto!important;max-width:100%!important;max-height:80vh!important;overflow-y:auto!important;background:#ffffff!important;border-radius:16px 16px 0 0!important;box-shadow:0 -6px 24px rgba(0,0,0,0.18)!important;padding:18px 16px 24px!important;box-sizing:border-box!important;z-index:2147482000!important;}
.dnd-popup *{max-width:100%!important;box-sizing:border-box!important;}
.dnd-popup .dnd-popup-ok,.dnd-popup .dnd-popup-cancel{display:block!important;width:100%!important;min-height:46px!important;line-height:46px!important;margin:8px 0 0!important;text-align:center!important;font-size:17px!important;border-radius:23px!important;border:0!important;box-sizing:border-box!important;}
.dnd-popup .dnd-popup-ok{background:linear-gradient(90deg,#5B8DFF,#4A6BFF)!important;color:#ffffff!important;}
.dnd-popup .dnd-popup-cancel{background:#f2f4f7!important;color:#555555!important;}
/* 深色模式 */
.dnd-dark,body.dnd-dark{background:#121212!important;color:#e6e6e6!important;}
.dnd-dark body{background:#121212!important;color:#e6e6e6!important;}
.dnd-dark .questionLi,.dnd-dark .TiMu,.dnd-dark .singleQuesId,.dnd-dark .mark_content,.dnd-dark .mark_body,.dnd-dark .questions{background:#1e1e1e!important;color:#e6e6e6!important;}
.dnd-dark .mark_name,.dnd-dark .TiMu .mark_name,.dnd-dark .questionLi h3{background:#1e1e1e!important;color:#f2f2f2!important;}
.dnd-dark .qtContent,.dnd-dark .stem_answer,.dnd-dark .answerList,.dnd-dark .optionList{color:#dddddd!important;}
.dnd-dark .stem_answer .clearfix,.dnd-dark .answerList>li,.dnd-dark .optionList>li{background:#262626!important;border-color:#333333!important;color:#eeeeee!important;}
.dnd-dark .num_option{background:#2a3a5a!important;color:#8fb2ff!important;}
.dnd-dark .edui-editor{background:#1e1e1e!important;border-color:#333333!important;}
.dnd-dark .edui-editor-toolbarbox,.dnd-dark .edui-toolbar{background:#262626!important;border-color:#333333!important;}
.dnd-dark .edui-editor-iframeholder{border-color:#333333!important;background:#1e1e1e!important;}
.dnd-dark textarea,.dnd-dark input[type="text"]{background:#1e1e1e!important;border-color:#333333!important;color:#eeeeee!important;}
.dnd-dark [module="insertAttach"],.dnd-dark .insertAttach,.dnd-dark .attachList{background:#262626!important;border-color:#333333!important;color:#eeeeee!important;}
.dnd-dark .dnd-qnav{background:#1b1b1b!important;border-color:#2c2c2c!important;}
.dnd-dark .dnd-qnav a,.dnd-dark .dnd-qnav li{border-color:#3a4a66!important;color:#8fb2ff!important;background:#232323!important;}
.dnd-dark .dnd-popup{background:#242424!important;color:#eeeeee!important;}
.dnd-dark .dnd-popup .dnd-popup-cancel{background:#333333!important;color:#cccccc!important;}
.dnd-dark .edui-toolbar .edui-btn,.dnd-dark .edui-toolbar .edui-combox,.dnd-dark .edui-toolbar .edui-splitbutton,.dnd-dark .edui-toolbar .edui-dialog{filter:invert(0.88) brightness(1.15)!important;}
.dnd-dark .edui-editor-body{background:#1e1e1e!important;color:#e0e0e0!important;}
.dnd-dark .edui-editor iframe{background:#1e1e1e!important;}
.dnd-dark .questionLi,.dnd-dark .TiMu{color:#e6e6e6!important;}"""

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
          el.style.setProperty('max-width', 'calc(100% - 8px)', 'important');
        }
      }
      if (fixed && document.body) document.body.classList.add('dnd-has-bar');
      try {
        var eds = document.querySelectorAll('.edui-editor');
        var cw = document.documentElement.clientWidth || window.innerWidth || 360;
        for (var q = 0; q < eds.length; q++) {
          eds[q].style.setProperty('width', (cw - 32) + 'px', 'important');
          eds[q].style.setProperty('max-width', (cw - 32) + 'px', 'important');
          eds[q].style.setProperty('margin-left', 'auto', 'important');
          eds[q].style.setProperty('margin-right', 'auto', 'important');
        }
      } catch(e){}
      var fs = document.querySelectorAll('iframe');
      for (var k = 0; k < fs.length; k++) {
        try {
          var d = fs[k].contentDocument;
          if (!d) continue;
          if (!d.getElementById('dnd-iframe-style')) {
            var st = d.createElement('style');
            st.id = 'dnd-iframe-style';
            st.textContent = 'html,body{max-width:100%!important;overflow-x:hidden!important}' +
              (window.__dndDark ? 'html,body{background:#1e1e1e!important;color:#e0e0e0!important}body{color:#e0e0e0!important}' : '') +
              'body{min-height:200px!important}img,video,table{max-width:100%!important;height:auto!important}';
            (d.head || d.documentElement).appendChild(st);
          }
        } catch(e){}
      }
      return fixed;
    } catch(e){ return false; }
  };

  // ---- 跨（同源）iframe 查找：提交按钮/题号导航可能在子 iframe 里 ----
  D.docs = function(){
    var docs = [document];
    try {
      var fs = document.querySelectorAll('iframe');
      for (var i = 0; i < fs.length; i++) {
        try { var d = fs[i].contentDocument; if (d && d.body) docs.push(d); } catch(e){}
      }
    } catch(e){}
    return docs;
  };

  D.injectDocStyle = function(d){
    try {
      if (!d || d.getElementById('dnd-ui-style')) return;
      var st = d.createElement('style');
      st.id = 'dnd-ui-style';
      st.textContent = '.dnd-qnav{position:fixed!important;top:0!important;left:0!important;right:0!important;z-index:2147483000!important;display:flex!important;gap:6px!important;align-items:center!important;padding:6px 10px!important;background:#ffffff!important;border-bottom:1px solid #eeeeee!important;overflow-x:auto!important;box-sizing:border-box!important}.dnd-qnav-title{flex:0 0 auto!important;font-size:13px!important;color:#888888!important}.dnd-qnav a,.dnd-qnav button,.dnd-qnav span:not(.dnd-qnav-title),.dnd-qnav li{flex:0 0 auto!important;display:inline-block!important;min-width:38px!important;height:34px!important;line-height:32px!important;text-align:center!important;border:1px solid #d6e0f5!important;border-radius:17px!important;color:#3A6FF7!important;font-size:15px!important;background:#ffffff!important;text-decoration:none!important;list-style:none!important;margin:0!important;padding:0 6px!important}.dnd-qnav li a{display:block!important;color:#3A6FF7!important;text-decoration:none!important;line-height:32px!important}body.dnd-has-qnav{padding-top:52px!important}.dnd-submit{position:fixed!important;right:20px!important;bottom:36px!important;z-index:2147483000!important;min-width:88px!important;height:46px!important;line-height:46px!important;text-align:center!important;border-radius:23px!important;background:linear-gradient(90deg,#5B8DFF,#4A6BFF)!important;color:#ffffff!important;font-size:17px!important;box-shadow:0 4px 12px rgba(58,111,247,0.35)!important;cursor:pointer!important;';
      (d.head || d.documentElement).appendChild(st);
    } catch(e){}
  };

  D.ensureQnav = function(){
    try {
      var docs = D.docs();
      for (var di = 0; di < docs.length; di++) {
        var d = docs[di];
        if (!d || !d.body || d.getElementById('dnd-qnav')) continue;
        var best = null, bestCount = 0;
        var cands = d.querySelectorAll('div,ul,ol,section');
        for (var i = 0; i < cands.length; i++) {
          var el = cands[i];
          if (el === d.body) continue;
          var kids = el.children;
          if (!kids || kids.length < 2 || kids.length > 30) continue;
          var cnt = 0;
          for (var j = 0; j < kids.length; j++) {
            if (/^\d{1,3}$/.test(String(kids[j].textContent || '').replace(/\s+/g, ''))) cnt++;
          }
          if (cnt < 2) continue;
          var cls = String(el.className || '') + ' ' + String(el.id || '');
          var looksNav = /number|nav|sheet|topic|question/i.test(cls);
          if (!looksNav && !(el.querySelector('a') || el.querySelector('button'))) continue;
          if (cnt > bestCount) { best = el; bestCount = cnt; }
        }
        if (!best) continue;
        D.injectDocStyle(d);
        var host = best.parentNode;
        var bar = d.createElement('div');
        bar.id = 'dnd-qnav';
        bar.className = 'dnd-qnav';
        var title = d.createElement('span');
        title.className = 'dnd-qnav-title';
        title.textContent = '题目';
        bar.appendChild(title);
        while (best.firstChild) bar.appendChild(best.firstChild);
        d.body.insertBefore(bar, d.body.firstChild);
        if (host && host !== d.body) host.style.display = 'none';
        d.body.classList.add('dnd-has-qnav');
        log('题号导航已置顶 doc=' + di + ' count=' + bestCount);
        return true;
      }
      // 未找到时输出候选容器（tag + class + 数字子元素数），便于下一轮精确适配
      var dump = [];
      var docs2 = D.docs();
      for (var di2 = 0; di2 < docs2.length; di2++) {
        var dd = docs2[di2];
        if (!dd || !dd.body) continue;
        var cs = dd.querySelectorAll('div,ul,ol,section');
        for (var ii = 0; ii < cs.length && dump.length < 6; ii++) {
          var ee = cs[ii];
          var kk = ee.children;
          if (!kk) continue;
          var num = 0;
          for (var jj = 0; jj < kk.length; jj++) {
            if (/^\d{1,3}$/.test(String(kk[jj].textContent || '').replace(/\s+/g, ''))) num++;
          }
          if (num >= 2) dump.push('doc' + di2 + ':' + ee.tagName + '.' + String(ee.className || '').slice(0, 30) + ' n=' + num);
        }
      }
      log('题号导航未找到 候选 ' + dump.join(' | '));
    } catch(e) { log('题号导航异常 ' + e); }
    return false;
  };

  D.adaptPopups = function(){
    try {
      if (!document.body) return;
      var best = null, bestZ = 0;
      var all = document.body.querySelectorAll('div,section');
      for (var i = 0; i < all.length; i++) {
        var el = all[i];
        var cs = null;
        try { cs = getComputedStyle(el); } catch(e){ continue; }
        if (!cs || cs.position !== 'fixed') continue;
        var z = parseInt(cs.zIndex || '0', 10); if (isNaN(z) || z < 100) continue;
        if (el.offsetWidth < window.innerWidth * 0.6 || el.offsetHeight < 60) continue;
        var txt = String(el.innerText || '');
        if (txt.indexOf('确定') < 0 && txt.indexOf('确认') < 0 && txt.indexOf('取消') < 0) continue;
        if (z > bestZ) { best = el; bestZ = z; }
      }
      if (!best) { document.body.classList.remove('dnd-popup-open'); return; }
      if (!best.classList.contains('dnd-popup')) {
        best.classList.add('dnd-popup');
        var els = best.querySelectorAll('a,button,span,div,input');
        for (var k = 0; k < els.length; k++) {
          var e = els[k];
          var t = String(e.textContent || e.value || '').replace(/\s+/g, '');
          if (t === '确定' || t === '确认' || t === '提交' || t === '确认提交') e.classList.add('dnd-popup-ok');
          else if (t === '取消' || t === '关闭') e.classList.add('dnd-popup-cancel');
        }
        var cancels = best.querySelectorAll('.dnd-popup-cancel');
        for (var c = 0; c < cancels.length; c++) {
          cancels[c].addEventListener('click', function(){
            setTimeout(function(){ try { if (best && best.style) best.style.display = 'none'; document.body.classList.remove('dnd-popup-open'); } catch(e){} }, 350);
          });
        }
        log('已适配网页弹层 z=' + bestZ);
      }
      document.body.classList.add('dnd-popup-open');
    } catch(e) { log('弹层适配异常 ' + e); }
  };

  D.ensureSubmit = function(){
    try {
      var docs = D.docs();
      for (var di = 0; di < docs.length; di++) {
        var d = docs[di];
        if (!d || !d.body || d.getElementById('dnd-submit')) continue;
        var el = null;
        var cands = d.querySelectorAll('a,button,input,span,div');
        for (var i = 0; i < cands.length; i++) {
          var e = cands[i];
          var t = String(e.textContent || e.value || '').replace(/\s+/g, '');
          var oc = (e.getAttribute && e.getAttribute('onclick')) || '';
          var cls = String(e.className || '') + '#' + String(e.id || '');
          var looksSubmit = oc.indexOf('btnBlueSubmit') >= 0 || oc.indexOf('submit') >= 0 ||
            /completeBtn|submitBtn|btnSubmit|btnSubmitWork/i.test(cls) ||
            t === '提交' || t === '提交作业' || t === '交卷';
          if (looksSubmit && (e.tagName === 'A' || e.tagName === 'BUTTON' || e.tagName === 'INPUT' || oc)) {
            el = e; break;
          }
        }
        if (!el) continue;
        D.injectDocStyle(d);
        var cap = d.createElement('div');
        cap.id = 'dnd-submit';
        cap.className = 'dnd-submit';
        cap.textContent = '提交';
        cap.onclick = function(ev){ try { if (ev) ev.stopPropagation(); el.click(); setTimeout(function(){ try { D.adaptPopups(); } catch(e){} }, 500); } catch(e){} };
        d.body.appendChild(cap);
        try { el.style.display = 'none'; } catch(e){}
        log('提交按钮已改为悬浮胶囊 doc=' + di + ' tag=' + el.tagName + ' cls=' + String(el.className || '').slice(0, 40));
        return true;
      }
      log('提交按钮未找到');
    } catch(e) { log('提交胶囊异常 ' + e); }
    return false;
  };

  D.diag = function(){
    try {
      var docs = D.docs();
      log('页面结构 docs=' + docs.length);
      for (var di = 0; di < docs.length; di++) {
        var d = docs[di];
        if (!d || !d.body) continue;
        var subs = [];
        var els = d.querySelectorAll('a,button,input');
        for (var i = 0; i < els.length && subs.length < 6; i++) {
          var e = els[i];
          var t = String(e.textContent || e.value || '').replace(/\s+/g, '').slice(0, 10);
          if (t.indexOf('提交') >= 0 || t.indexOf('保存') >= 0 || t.indexOf('暂存') >= 0) {
            subs.push(e.tagName + '.' + String(e.className || '').slice(0, 30) + '#' + String(e.id || '') + '=' + t);
          }
        }
        if (subs.length) log('doc' + di + ' 按钮候选 ' + subs.join(' | '));
      }
    } catch(e) { log('结构诊断异常 ' + e); }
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
      try { D.fit(); } catch(e){}
      setTimeout(function(){ try { D.fit(); } catch(e){} }, 800);
      setTimeout(function(){ try { D.fit(); D.ensureQnav(); D.ensureSubmit(); } catch(e){} }, 2500);
      setTimeout(function(){ try { D.diag(); D.ensureQnav(); D.ensureSubmit(); } catch(e){} }, 5000);
      var popN = 0;
      D.popTimer = setInterval(function(){ try { D.adaptPopups(); } catch(e){} if (++popN >= 40) clearInterval(D.popTimer); }, 1500);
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
    return JSON.stringify({ n: n, t: t });
  } catch(e) { return JSON.stringify({ n: 0, t: '' }); }
})();"""

/** 电脑版页面类型（dowork=作答 / preview=只读 / prompt=已交报告页 / task=入口页）。 */
private fun pcPageKind(url: String): String = when {
    url.contains("/work/dowork") -> "dowork"
    url.contains("/work/preview") -> "preview"
    url.contains("/work/prompt") -> "prompt"
    url.contains("/work/task") -> "task"
    else -> "other"
}

/** URL 的 host + path（日志脱敏：不记 query）。 */
private fun urlBrief(url: String): String = runCatching {
    val uri = java.net.URI(url)
    (uri.host ?: "") + uri.path.orEmpty()
}.getOrDefault("")

// ---------------- 电脑版数据：HTTP 抓取（带 WebView 同一套 Cookie） ----------------

/** 电脑版登录页地址（登录完成后会跳回 refer）。 */
private fun pcLoginUrl(refer: String): String {
    val ref = java.net.URLEncoder.encode(refer, "UTF-8")
    return "https://passport2.chaoxing.com/login?refer=" + ref + "&fid=0&newversion=true&_blank=0"
}

/** 一次 PC HTTP 请求的结果（[antispider] 表示被学习通反爬验证页拦截）。 */
private class PcHttpResult(
    val code: Int,
    val body: String,
    val finalUrl: String,
    val antispider: Boolean = false
)

/** 数据拉取结果：列表 / 需要登录 / 需要人机验证 / 其它错误。 */
private class PcHomeworkResult(
    val items: List<HomeworkItem>? = null,
    val loginNeeded: Boolean = false,
    val antispider: Boolean = false,
    val antispiderUrl: String = "",
    val error: String? = null,
    /** 抓取中途触发反爬：items 只是部分课程的结果（M95：刷新时按「合并」处理，不把已有条目丢掉）。 */
    val partial: Boolean = false
)

/** 单门课的 enc 参数缓存（避免每次都打开课程页，减少请求触发反爬）。 */
private class PcEncCacheEntry(
    val cpi: String,
    val courseEnc: String,
    val workEnc: String,
    val shellUrl: String,
    val at: Long
)

private class PcWorksCacheEntry(val at: Long, val works: List<PcWork>)

private class PcCourseWorks(
    val works: List<PcWork>,
    val antispider: Boolean = false,
    val antispiderUrl: String = ""
)

private val pcEncCache = java.util.concurrent.ConcurrentHashMap<String, PcEncCacheEntry>()
private val pcWorksCache = java.util.concurrent.ConcurrentHashMap<String, PcWorksCacheEntry>()
private const val PC_ENC_TTL_MS = 6 * 3600_000L     // 课程 enc/workEnc：6 小时内复用（M95 全课程抓取后减少请求）
private const val PC_WORKS_TTL_MS = 30 * 60_000L    // 作业列表：30 分钟内复用；抓取失败（反爬/网络）的课不入缓存，下次刷新会重试
                                                    // （提交后会主动清缓存，保证状态立刻刷新）
private const val PC_COURSE_LIST_POST_URL = "https://mooc1-1.chaoxing.com/visit/courselistdata"

private fun pcCourseKey(course: PcCourse): String = course.courseId + "|" + course.classId

// ---------------- 课程参数（cpi/enc/workEnc）缓存落盘（M95） ----------------
// 以前这些参数只缓存在内存里，App 每次重启都要把每门课的课程页重新请求一遍（每门 2~3 个请求），
// 课程一多就很容易触发学习通反爬。落盘后重启也能复用，只发「作业列表」1 个请求/课程。

private var pcEncCacheLoaded = false

private fun pcEncPrefs(): android.content.SharedPreferences? = runCatching {
    AppGraph.appContext.getSharedPreferences("pc_enc_cache", android.content.Context.MODE_PRIVATE)
}.getOrNull()

private fun ensurePcEncCacheLoaded() {
    if (pcEncCacheLoaded) return
    pcEncCacheLoaded = true
    runCatching {
        val raw = pcEncPrefs()?.getString("data", null) ?: return
        val o = JSONObject(raw)
        val now = System.currentTimeMillis()
        o.keys().forEach { k ->
            val a = o.optJSONArray(k) ?: return@forEach
            val at = a.optLong(4)
            if (now - at <= PC_ENC_TTL_MS && a.optString(2).isNotBlank()) {
                pcEncCache[k] = PcEncCacheEntry(a.optString(0), a.optString(1), a.optString(2), a.optString(3), at)
            }
        }
        if (pcEncCache.isNotEmpty()) AppLog.a("作业PC 课程参数缓存恢复 ${pcEncCache.size} 门")
    }
}

private fun persistPcEncCache() {
    runCatching {
        val sp = pcEncPrefs() ?: return
        val now = System.currentTimeMillis()
        val o = JSONObject()
        pcEncCache.entries.forEach { (k, v) ->
            if (now - v.at > PC_ENC_TTL_MS) return@forEach
            o.put(k, org.json.JSONArray().put(v.cpi).put(v.courseEnc).put(v.workEnc).put(v.shellUrl).put(v.at))
        }
        sp.edit().putString("data", o.toString()).apply()
    }
}

/** 从课程页 HTML 里取 workEnc（隐藏域或内联字符串两种写法）。 */
private fun extractWorkEnc(body: String): String? {
    if (body.isBlank()) return null
    return PcHomeworkParser.parseHiddenInputs(body)["workEnc"]?.takeIf { it.isNotBlank() }
        ?: Regex("""(?:id|name)="workEnc"[^>]*value="([^"]+)"""", RegexOption.IGNORE_CASE)
            .find(body)?.groupValues?.get(1)
        ?: Regex("""value="([^"]+)"[^>]*(?:id|name)="workEnc"""", RegexOption.IGNORE_CASE)
            .find(body)?.groupValues?.get(1)
}

private fun isAntiSpider(code: Int, finalUrl: String, body: String): Boolean =
    code == 202 || finalUrl.contains("antispiderShowVerify") ||
        body.contains("antispiderShowVerify") || body.contains("antispider")

/** 用系统 HTTP 请求电脑版页面（Cookie 取 WebView 的 CookieManager，等同浏览器登录态）。 */
private suspend fun pcHttpGet(
    url: String,
    referer: String? = null,
    xhr: Boolean = false
): PcHttpResult? = withContext(Dispatchers.IO) {
    runCatching {
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 12_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", PC_UA)
            setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            setRequestProperty("Accept-Encoding", "identity")
            val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
            if (cookie.isNotBlank()) setRequestProperty("Cookie", cookie)
            if (xhr) setRequestProperty("X-Requested-With", "XMLHttpRequest")
            if (!referer.isNullOrBlank()) setRequestProperty("Referer", referer)
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        val finalUrl = conn.url.toString()
        runCatching { conn.disconnect() }
        val anti = isAntiSpider(code, finalUrl, body)
        AppLog.a("作业PC GET ${urlBrief(url)} -> $code len=${body.length} final=${urlBrief(finalUrl)} anti=$anti")
        PcHttpResult(code, body, finalUrl, anti)
    }.onFailure {
        AppLog.w("dndtimetable", "作业PC GET ${urlBrief(url)} 异常 ${it.message?.take(60)}")
    }.getOrNull()
}

/** 用系统 HTTP POST 表单请求电脑版页面（Cookie 同上）。 */
private suspend fun pcHttpPost(
    url: String,
    form: Map<String, String>,
    referer: String? = null
): PcHttpResult? = withContext(Dispatchers.IO) {
    runCatching {
        val encoded = form.entries.joinToString("&") { (k, v) ->
            java.net.URLEncoder.encode(k, "UTF-8") + "=" + java.net.URLEncoder.encode(v, "UTF-8")
        }.toByteArray(Charsets.UTF_8)
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 8_000
            readTimeout = 12_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", PC_UA)
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            setRequestProperty("Accept-Encoding", "identity")
            val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
            if (cookie.isNotBlank()) setRequestProperty("Cookie", cookie)
            if (!referer.isNullOrBlank()) setRequestProperty("Referer", referer)
        }
        conn.outputStream.use { it.write(encoded) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        val finalUrl = conn.url.toString()
        runCatching { conn.disconnect() }
        val anti = isAntiSpider(code, finalUrl, body)
        AppLog.a("作业PC POST ${urlBrief(url)} -> $code len=${body.length} final=${urlBrief(finalUrl)} anti=$anti")
        PcHttpResult(code, body, finalUrl, anti)
    }.onFailure {
        AppLog.w("dndtimetable", "作业PC POST ${urlBrief(url)} 异常 ${it.message?.take(60)}")
    }.getOrNull()
}

/** 拉取电脑版全部作业：课程列表 → 每门课的课程主页（cpi/workEnc）→ 作业列表片段。 */
private suspend fun fetchPcHomework(courseNames: List<String>): PcHomeworkResult = withContext(Dispatchers.IO) {
    ensurePcEncCacheLoaded()   // M95：先从磁盘恢复课程参数缓存，减少每门课的页面请求
    var courses: List<PcCourse> = emptyList()
    var loginSeen = false
    var antiSeen: PcHttpResult? = null
    var lastError: String? = null
    // 主路径：PC 课程列表接口（POST，返回 <li class="course …" courseId/clazzId/personId/enc>）
    val posted = pcHttpPost(
        PC_COURSE_LIST_POST_URL,
        mapOf(
            "courseType" to "1",
            "courseFolderId" to "0",
            "courseFolderSize" to "-1",
            "digest" to "_all"
        ),
        referer = "https://mooc1.chaoxing.com/"
    )
    if (posted != null) {
        if (posted.antispider) antiSeen = posted
        else if (posted.finalUrl.contains("passport2.") || PcHomeworkParser.isLoginPage(posted.body)) {
            loginSeen = true
        } else {
            courses = PcHomeworkParser.parseCourseList(posted.body)
            if (courses.isEmpty()) {
                lastError = "课程列表解析为空(POST code=${posted.code} len=${posted.body.length})"
            }
        }
    }
    // 兜底：GET 课程列表
    if (courses.isEmpty() && !loginSeen && antiSeen == null) {
        val stamp = System.currentTimeMillis()
        val courseUrls = listOf(
            PC_COURSE_LIST_URL.format(stamp),
            PC_COURSE_LIST_URL_ALT.format(stamp),
            PC_COURSE_LIST_URL_ALT2.format(stamp)
        )
        for (u in courseUrls) {
            val r = pcHttpGet(u, referer = "https://mooc1.chaoxing.com/") ?: continue
            if (r.antispider) {
                antiSeen = r
                break
            }
            if (r.finalUrl.contains("passport2.") || PcHomeworkParser.isLoginPage(r.body)) {
                loginSeen = true
                continue
            }
            val parsed = PcHomeworkParser.parseCourseList(r.body)
            if (parsed.isNotEmpty()) {
                courses = parsed
                break
            }
            lastError = "课程列表解析为空(code=${r.code} len=${r.body.length})"
        }
    }
    if (antiSeen != null) {
        AppLog.w("dndtimetable", "作业PC 触发人机验证 final=${urlBrief(antiSeen.finalUrl)}")
        return@withContext PcHomeworkResult(
            antispider = true,
            antispiderUrl = antiSeen.finalUrl.ifBlank { "https://mooc1.chaoxing.com/antispiderShowVerify.ac" }
        )
    }
    if (courses.isEmpty()) {
        // 拿不到课程列表时兜底判断登录态：没有 chaoxing 的 _uid Cookie 就当作需要登录
        if (!loginSeen) {
            val cookie = runCatching {
                CookieManager.getInstance().getCookie(PC_HOME_URL)
            }.getOrNull().orEmpty()
            if (!cookie.contains("_uid")) loginSeen = true
        }
        AppLog.w("dndtimetable", "作业PC 课程列表失败 login=$loginSeen err=$lastError")
        return@withContext PcHomeworkResult(
            loginNeeded = loginSeen,
            error = if (loginSeen) null else (lastError ?: "课程列表请求失败")
        )
    }
    // 只抓「课表里有的课」+ 少量其它课，避免几十门历史课程把首屏拖到几十秒
    val normalized = courseNames.map { HomeworkList.normalizeCourse(it) }.filter { it.isNotBlank() }
    fun matched(name: String): Boolean {
        val n = HomeworkList.normalizeCourse(name)
        if (n.length < 2) return false
        return normalized.any { t ->
            if (t.length < 2) return@any false
            if (t == n) return@any true
            (t.length >= 4 && n.length >= 4 && (t.contains(n) || n.contains(t)))
        }
    }
    // M95：不再按课名过滤。学习通网页端「我的作业」本身就只列本学期课程；课程列表里的其它课程
    // 可能是「课表名和学习通课名对不上」的本学期课（如课表「数字电路逻辑设计」/ 学习通
    // 「数字电路技术基础2021」），旧逻辑只抓「匹配到的课」，这类课的作业就会时有时无。
    // 现在：课表匹配到的课排前面、并发抓（快）；其余课程紧接着串行抓（慢一点，尽量别触发反爬）。
    // 全部抓完才返回；中途触发反爬就返回已抓到的部分（partial=true，刷新时与旧列表合并，不会消失）。
    val matchedCourses = courses.filter { matched(it.name) }
    val matchedKeys = matchedCourses.map { pcCourseKey(it) }.toSet()
    val others = courses.filter { pcCourseKey(it) !in matchedKeys }
    AppLog.a("作业PC 课程：全部 ${courses.size} 门（课表匹配 ${matchedCourses.size} 门，其余 ${others.size} 门）")
    val out = ArrayList<HomeworkItem>()
    var seq = 0
    var partial = false
    var antiUrl = ""
    fun addWorks(course: PcCourse, works: List<PcWork>) {
        for (w in works) {
            out += HomeworkItem(
                course = course.name,
                title = w.title,
                status = w.status,
                leftTime = w.leftTime,
                raw = w.raw,
                seq = seq++,
                rowText = w.rowText
            )
        }
    }
    // 阶段 1：课表匹配到的课，并发 2（首屏内容尽快出）
    matchedLoop@ for (chunk in matchedCourses.chunked(2)) {
        val part = coroutineScope {
            chunk.map { c -> async(Dispatchers.IO) { c to fetchCourseWorks(c) } }.awaitAll()
        }
        var hitAnti = false
        for ((course, result) in part) {
            if (result.antispider) {
                hitAnti = true
                antiUrl = result.antispiderUrl
                continue
            }
            addWorks(course, result.works)
        }
        if (hitAnti) {
            partial = true
            break@matchedLoop
        }
        delay(150)
    }
    // 阶段 2：其余课程串行抓，间隔拉长（M95 真机实测：一段短时间打太多请求就会 202 反爬）；
    // 阶段 1 被反爬打断时不再继续，等下次刷新重试（已抓到的课程结果会缓存，下次只重试没抓到的）。
    if (!partial) {
        for (course in others) {
            val result = fetchCourseWorks(course)
            if (result.antispider) {
                partial = true
                antiUrl = result.antispiderUrl
                break
            }
            addWorks(course, result.works)
            delay(1200)
        }
    }
    val items = out.distinctBy { it.key }
    if (partial) AppLog.w("dndtimetable", "作业PC 抓取中途触发人机验证：先返回已抓到 ${items.size} 项")
    AppLog.a(
        "作业PC 列表：课程 ${matchedCourses.size + others.size} 门，作业 ${items.size} 项" +
            if (partial) "（部分）" else ""
    )
    if (items.isEmpty() && partial) {
        // 一门都没抓到还遇到反爬：才走「安全验证」流程
        return@withContext PcHomeworkResult(
            antispider = true,
            antispiderUrl = antiUrl.ifBlank { "https://mooc1.chaoxing.com/antispiderShowVerify.ac" }
        )
    }
    PcHomeworkResult(items = items, partial = partial)
}

/**
 * 单门课：先打开课程入口页拿到 cpi + 课程级 enc，再打开老版课程主页取 `workEnc`，
 * 最后请求作业列表（新版接口需要 `stuenc(课程enc) + enc(workEnc)`）。
 * enc 与作业列表都做短时缓存，减少重复请求。
 */
private suspend fun fetchCourseWorks(course: PcCourse): PcCourseWorks {
    val key = pcCourseKey(course)
    pcWorksCache[key]?.let {
        if (System.currentTimeMillis() - it.at < PC_WORKS_TTL_MS) return PcCourseWorks(it.works)
    }
    val now = System.currentTimeMillis()
    var encEntry = pcEncCache[key]?.takeIf { now - it.at < PC_ENC_TTL_MS }
    if (encEntry == null) {
        var cpi = course.cpi
        var courseEnc = course.enc
        var shellUrl = ""
        var shellBody = ""
        if (cpi.isBlank() || courseEnc.isBlank()) {
            val entryUrl = "https://mooc1.chaoxing.com/visit/stucoursemiddle?courseid=" + course.courseId +
                "&clazzid=" + course.classId + "&pageHeader=6&ismooc2=1"
            val entry = pcHttpGet(entryUrl, referer = PC_COURSE_LIST_POST_URL) ?: return PcCourseWorks(emptyList())
            if (entry.antispider) return PcCourseWorks(emptyList(), true, entry.finalUrl)
            if (PcHomeworkParser.isLoginPage(entry.body)) return PcCourseWorks(emptyList())
            cpi = cpi.ifBlank { queryParam(entry.finalUrl, "cpi").orEmpty() }
            courseEnc = courseEnc.ifBlank { queryParam(entry.finalUrl, "enc").orEmpty() }
            shellUrl = entry.finalUrl
            shellBody = entry.body
        }
        if (cpi.isBlank() || courseEnc.isBlank()) return PcCourseWorks(emptyList())
        // M95：入口页里通常已经带了 workEnc（隐藏域），这时就不再请求课程主页，少一个请求/课程
        var workEnc = extractWorkEnc(shellBody)
        if (workEnc.isNullOrBlank()) {
            val shell = pcHttpGet(
                "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/stu?courseid=" + course.courseId +
                    "&clazzid=" + course.classId + "&cpi=" + cpi + "&enc=" + courseEnc +
                    "&t=" + System.currentTimeMillis() + "&pageHeader=6&v=0&hideHead=0",
                referer = shellUrl.ifBlank { PC_COURSE_LIST_POST_URL }
            )
            if (shell != null) {
                if (shell.antispider) return PcCourseWorks(emptyList(), true, shell.finalUrl)
                shellBody += "\n" + shell.body
                if (shellUrl.isBlank()) shellUrl = shell.finalUrl
                workEnc = extractWorkEnc(shellBody)
            }
        }
        val hidden = PcHomeworkParser.parseHiddenInputs(shellBody)
        cpi = cpi.ifBlank { hidden["cpi"].orEmpty() }
        courseEnc = courseEnc.ifBlank { hidden["enc"].orEmpty() }
        AppLog.a(
            "作业PC 课程页 ${course.name.take(12)}: cpi=${if (cpi.isBlank()) "无" else "有"} " +
                "enc=${if (courseEnc.isBlank()) "无" else "有"} " +
                "workEnc=${if (workEnc.isNullOrBlank()) "无" else "有"}"
        )
        if (workEnc.isNullOrBlank()) return PcCourseWorks(emptyList())
        encEntry = PcEncCacheEntry(cpi, courseEnc, workEnc, shellUrl, now)
        pcEncCache[key] = encEntry
        persistPcEncCache()   // 落盘，App 重启后不用再逐门请求课程页（M95）
    }
    // 作业列表：先按已验证可用的组合请求一次；失败再换一条备用路径（不再逐个试 8 种组合）
    val paths = listOf(
        "https://mooc1.chaoxing.com/mooc2/work/list",
        "https://mooc1.chaoxing.com/mooc-ans/mooc2/work/list"
    )
    for (path in paths) {
        val q = StringBuilder("courseId=").append(course.courseId).append("&classId=").append(course.classId)
        if (encEntry.cpi.isNotBlank()) q.append("&cpi=").append(encEntry.cpi)
        q.append("&ut=s")
        q.append("&stuenc=").append(java.net.URLEncoder.encode(encEntry.courseEnc, "UTF-8"))
        q.append("&enc=").append(java.net.URLEncoder.encode(encEntry.workEnc, "UTF-8"))
        val r = pcHttpGet(path + "?" + q, referer = encEntry.shellUrl, xhr = true) ?: continue
        if (r.antispider) {
            AppLog.w("dndtimetable", "作业PC 作业列表触发人机验证 ${urlBrief(r.finalUrl)}")
            return PcCourseWorks(emptyList(), true, r.finalUrl)
        }
        if (r.code in 200..299) {
            val works = if (r.body.contains("work/task")) PcHomeworkParser.parseWorkList(r.body) else emptyList()
            AppLog.a("作业PC 作业列表 ${urlBrief(path)} -> ${r.code} 作业 ${works.size} 项")
            pcWorksCache[key] = PcWorksCacheEntry(System.currentTimeMillis(), works)
            return PcCourseWorks(works)
        }
    }
    return PcCourseWorks(emptyList())
}

// ---------------- 详情页选文件：系统选择器（页面自己的 <input type=file> 用） ----------------

/** 「选择来源」弹窗参数。 */
private data class PickPrompt(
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

/** 页面 JS confirm 的待处理对话框（必须且只能回调一次 confirm/cancel）。 */
private class JsConfirmState(val message: String, val result: JsResult)

/** WebView 当前 URL 的线程安全快照（JS 接口在子线程回调，不能直接读 WebView）。 */
private class UrlHolder {
    @Volatile
    var value: String = ""
}

/** 学习通电脑版页面可调用的原生能力；只响应 chaoxing 域。 */
private class DndJsBridge(
    private val currentUrl: () -> String,
    private val onLog: (String) -> Unit,
    private val onToast: (String) -> Unit,
    private val onExit: () -> Unit,
    private val onHideKeyboard: () -> Unit,
    private val onSubmitted: () -> Unit
) {
    private fun trusted(): Boolean = currentUrl().contains("chaoxing.com")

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

    /** 收起软键盘（提交确认弹层用：先等键盘收干净再显示）。 */
    @JavascriptInterface
    fun hideKeyboard() {
        if (!trusted()) return
        onHideKeyboard()
    }

    /** 作业刚提交完成（页面跳到 /work/prompt）：清掉列表短时缓存，返回列表时立刻是新状态（M93）。 */
    @JavascriptInterface
    fun markSubmitted() {
        if (!trusted()) return
        onSubmitted()
    }
}

/** 从任意 Context 找到宿主 Activity（Compose 的 LocalContext 常是 ContextThemeWrapper）。 */
private fun activityOf(ctx: android.content.Context): Activity? {
    var c: android.content.Context? = ctx
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * 详情页期间让系统把刷新率提到最高（M93）：作答页滚动/动画更跟手；退出详情恢复默认，不长期耗电。
 * 用「屏幕支持的最高刷新率对应的显示模式」+ preferredRefreshRate 两个提示；系统或省电模式可以忽略。
 */
private fun requestDetailHighRefreshRate(ctx: android.content.Context, on: Boolean) {
    val act = activityOf(ctx) ?: return
    runCatching {
        val lp = act.window.attributes
        if (on) {
            @Suppress("DEPRECATION")
            val display = act.windowManager.defaultDisplay
            val best = display?.supportedModes?.maxByOrNull { it.refreshRate }
            if (best != null) {
                lp.preferredDisplayModeId = best.modeId
                lp.preferredRefreshRate = best.refreshRate
            } else {
                lp.preferredRefreshRate = 120f
            }
        } else {
            lp.preferredDisplayModeId = 0      // 0 = 跟随系统
            lp.preferredRefreshRate = 0f
        }
        act.window.attributes = lp
    }
}

/** 作业列表/详情加载时的旋转刷新图标（M93）：不加载时完全不动画，避免常驻重绘。 */
@Composable
private fun SpinningRefreshIcon(spinning: Boolean, tint: Color) {
    if (!spinning) {
        Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = tint, modifier = Modifier.size(20.dp))
        return
    }
    val spin = rememberInfiniteTransition(label = "refresh-spin")
    val angle by spin.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "refresh-angle"
    )
    Icon(
        Icons.Rounded.Refresh,
        contentDescription = "刷新中",
        tint = tint,
        modifier = Modifier.size(20.dp).rotate(angle)
    )
}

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
    val courses by vm.courses.collectAsState()
    val semester by vm.semester.collectAsState()
    val courseNames = remember(courses) { courses.map { it.name } }
    val semesterStart = semester?.startEpochDay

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
    var loadFailed by remember { mutableStateOf(false) }
    var webRef by remember { mutableStateOf<WebView?>(null) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedReady by remember { mutableStateOf(false) }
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
        val js = LOGIN_ADAPT_HEAD + JSONObject.quote(PC_LOGIN_CSS) + LOGIN_ADAPT_TAIL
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
    fun refresh(notify: Boolean = false) {
        if (refreshing) return
        refreshing = true
        loading = true
        loadFailed = false
        manualRefresh = notify
        scope.launch {
            // 取当前课表课程名（首次组合时课程可能还没加载完，这里直接读 StateFlow 最新值）
            val names = vm.courses.value.map { it.name }
            val result = fetchPcHomework(names)
            refreshing = false
            when {
                result.items != null -> {
                    // M95：抓取中途被反爬打断时只拿到一部分课程，和旧列表合并——否则刚出现的课
                    // （如「课表名≠学习通课名」的课）会在刷新后消失。
                    val base = result.items
                    val merged = if (result.partial) {
                        (base + items).distinctBy { it.key }.sortedWith(compareBy({ it.seq }))
                    } else base
                    // M96：过滤掉「日期全部早于开学日−7 天且不在课表里」的旧学期作业（历史课程带出来的）
                    val shown = HomeworkList.filterCurrentSemester(merged, semesterStart, courseNames)
                    items = shown
                    val now = DevClock.nowMs()
                    fetchedAt = now
                    loading = false
                    loginNeeded = false
                    loadFailed = false
                    scope.launch(Dispatchers.IO) { HomeworkCache.save(context, shown, now) }
                    AppLog.a(
                        "作业 拉取成功 ${shown.size} 条" +
                            if (result.partial) "（部分，已与旧列表合并）" else "" +
                                if (shown.size != merged.size) "（过滤旧学期 ${merged.size - shown.size} 条）" else ""
                    )
                    if (manualRefresh) {
                        manualRefresh = false
                        val added = shown.size - base.size
                        toast(
                            when {
                                result.partial -> "已刷新 ${shown.size} 项（部分课程被限流，稍后再刷新补齐）"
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
                    AppLog.a("作业 需要安全验证")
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
            refresh()
            return
        }
        AppLog.a("作业 打开作答页 ${item.title.take(20)}")
        detailTitle = item.title.ifBlank { "作业详情" }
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
        val css = runCatching {
            context.assets.open("homework/dnd.css").bufferedReader().use { it.readText() }
        }.getOrDefault("")
        val js = runCatching {
            context.assets.open("homework/dnd.js").bufferedReader().use { it.readText() }
        }.getOrDefault("")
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
            JSONObject.quote(css) + ";(document.head||document.documentElement).appendChild(st);}" +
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
        val cached = withContext(Dispatchers.IO) { HomeworkCache.load(context) }
        cached?.let { (list, at) ->
            val pcOnly = list.filter { it.raw.contains("/work/") }
            if (pcOnly.isNotEmpty()) {
                items = pcOnly
                fetchedAt = at
            }
        }
        loading = true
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
    // 每分钟重算一次分组即可（避免每次重组都扫列表）
    val groups = remember(items, courseNames, semesterStart, nowMs / 60_000L) {
        HomeworkList.groups(
            HomeworkList.filterCurrentSemester(items, semesterStart, courseNames),
            nowMs, courseNames, semesterStart
        )
    }
    LaunchedEffect(groups, loading) {
        if (!expandedReady && items.isNotEmpty()) {
            expandedReady = true
            groups.firstOrNull()?.let { expanded = setOf(it.bucket.name) }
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
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val self = this
        addJavascriptInterface(
            DndJsBridge(
                currentUrl = { urlHolder.value },
                onLog = { msg -> AppLog.a("作业桥 ${msg.take(2000)}") },
                onToast = { msg -> mainHandler.post { toast(msg.take(80)) } },
                onExit = { mainHandler.post { if (detailMode) exitDetail(true) } },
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
                            mime = mime,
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

            /** 详情页标题跟随页面。 */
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
                    AppLog.a("作业 安全验证完成，稍后重试拉取")
                    view.postDelayed({ refresh() }, 1500)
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
                    refresh()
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
                    refresh(notify = true)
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
                    onToggle = { toggleGroup(it) },
                    onRefresh = { refresh(notify = true) },
                    onOpenBrowser = { openInBrowser() },
                    onOpenDetail = { openDetail(it) }
                )
            }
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
                        if (loading) "正在读取作业…" else "没读到作业列表",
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
