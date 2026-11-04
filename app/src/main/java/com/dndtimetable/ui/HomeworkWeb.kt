package com.dndtimetable.ui

import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.JsResult
import androidx.core.content.FileProvider
import com.dndtimetable.system.AppLog
import java.io.File
import org.json.JSONObject

/**
 * 电脑版登录页（`passport2.chaoxing.com/login`）的手机布局适配。
 * 登录页本身是 PC 页面（固定宽度），这里只做「前端布局重排」：容器改自适应宽度、
 * 左栏登录表单与右栏扫码改为上下排列、输入框/按钮撑满宽度，不更换页面版本。
 */
internal const val PC_LOGIN_CSS = """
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
internal const val LOGIN_ADAPT_HEAD = """(function(){try{
var m=document.querySelector('meta[name="viewport"]');
if(!m){m=document.createElement('meta');m.setAttribute('name','viewport');(document.head||document.documentElement).appendChild(m);}
m.setAttribute('content','width=device-width, initial-scale=1');
if(!document.getElementById('dnd-login-mobile')){
var s=document.createElement('style');s.id='dnd-login-mobile';s.textContent="""

internal const val LOGIN_ADAPT_TAIL =
    """;(document.head||document.documentElement).appendChild(s);}
try{document.querySelectorAll('.lg-top').forEach(function(e){e.style.display='none';});}catch(e){}
var n=0;(function fix(){try{window.scrollTo(0,0);document.documentElement.scrollTop=0;if(document.body)document.body.scrollTop=0;}catch(e){}if(++n<12)setTimeout(fix,100);})();
}catch(e){}})()"""

/** 电脑版页面的「手机布局」样式：隐藏电脑外壳、正文 100% 宽、编辑器/图片/表格自适应、底部操作条全宽。 */
internal const val PC_MOBILE_CSS = """*{-webkit-tap-highlight-color:transparent!important;}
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
internal const val PC_BRIDGE_JS = """(function(){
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
internal const val PC_PROBE_JS = """(function(){
  try {
    var n = document.querySelectorAll('.questionLi, .TiMu, .singleQuesId').length;
    var t = String(document.title || '').slice(0, 40);
    return JSON.stringify({ n: n, t: t });
  } catch(e) { return JSON.stringify({ n: 0, t: '' }); }
})();"""

/** 电脑版页面类型（dowork=作答 / preview=只读 / prompt=已交报告页 / task=入口页）。 */
internal fun pcPageKind(url: String): String = when {
    url.contains("/work/dowork") -> "dowork"
    url.contains("/work/preview") -> "preview"
    url.contains("/work/prompt") -> "prompt"
    url.contains("/work/task") -> "task"
    else -> "other"
}

/** URL 的 host + path（日志脱敏：不记 query）。 */
internal fun urlBrief(url: String): String = runCatching {
    val uri = java.net.URI(url)
    (uri.host ?: "") + uri.path.orEmpty()
}.getOrDefault("")

// ---------------- 电脑版数据：HTTP 抓取（带 WebView 同一套 Cookie） ----------------

/** 电脑版登录页地址（登录完成后会跳回 refer）。 */
internal fun pcLoginUrl(refer: String): String {
    val ref = java.net.URLEncoder.encode(refer, "UTF-8")
    return "https://passport2.chaoxing.com/login?refer=" + ref + "&fid=0&newversion=true&_blank=0"
}

// ---------------- 详情页选文件：系统选择器（页面自己的 <input type=file> 用） ----------------

/** 「选择来源」弹窗参数。 */
internal data class PickPrompt(
    val kind: String,       // image / file
    val multiple: Boolean
)

/** 拍照 Intent + 输出临时文件（FileProvider 指向 cache/share/）。 */
internal fun buildCameraCapture(context: android.content.Context): Pair<Intent, File>? = runCatching {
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
internal fun buildAlbumIntent(multiple: Boolean): Intent = Intent(Intent.ACTION_GET_CONTENT).apply {
    addCategory(Intent.CATEGORY_OPENABLE)
    type = "image/*"
    if (multiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
}

/** 文件选择 Intent：默认任何文件；图片类请求传 image 通配类型，只让选图片。 */
internal fun buildFileIntent(mime: String = "*/*"): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
    addCategory(Intent.CATEGORY_OPENABLE)
    type = mime
}

/**
 * 电脑版页面里的「下载附件 / 下载原图」：用系统 DownloadManager 带登录 Cookie 下载到
 * 应用专属下载目录（不需要存储权限），完成后通知栏可直接打开。
 */
internal fun enqueuePcDownload(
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
internal class JsConfirmState(val message: String, val result: JsResult)

/** WebView 当前 URL 的线程安全快照（JS 接口在子线程回调，不能直接读 WebView）。 */
internal class UrlHolder {
    @Volatile
    var value: String = ""
}

/** 学习通电脑版页面可调用的原生能力；只响应 chaoxing 域。 */
internal class DndJsBridge(
    private val currentUrl: () -> String,
    private val onLog: (String) -> Unit,
    private val onToast: (String) -> Unit,
    private val onExit: () -> Unit,
    private val onHideKeyboard: () -> Unit,
    private val onSubmitted: () -> Unit
) {
    private fun trusted(): Boolean {
        // 严格按 host 判断：`contains("chaoxing.com")` 会被
        // https://evil.example/?ref=chaoxing.com 这类地址命中；且 JS 桥对页面内所有 frame 可见，
        // 只校验主框架 URL 不能证明调用方可信，至少要把 host 收紧到学习通域名。
        val host = runCatching { android.net.Uri.parse(currentUrl()).host }.getOrNull()?.lowercase() ?: return false
        return host == "chaoxing.com" || host.endsWith(".chaoxing.com")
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

/** 登录页注入脚本（HEAD + 转义后的 CSS + TAIL）：CSS 转义只做一次，避免每次注入前重新 quote ~8KB。 */
internal val PC_LOGIN_ADAPT_JS: String by lazy {
    LOGIN_ADAPT_HEAD + JSONObject.quote(PC_LOGIN_CSS) + LOGIN_ADAPT_TAIL
}

/**
 * 作答页注入资源（dnd.css ~40KB + dnd.js ~116KB）。
 * 原先每次注入（进作答页 / 提交后跳转 / 只读预览页）都在主线程从 assets 读盘并拼接 ~160KB 字符串，
 * 是详情页首帧最明显的一次性卡顿；资源随 APK 恒定、进程内不会失效，读一次缓存即可。
 */
internal class PcPageAssets(val css: String, val quotedCss: String, val js: String)

private var pcPageCssCache: String? = null
private var pcPageJsCache: String? = null
private var pcPageCssQuotedCache: String? = null

internal fun loadPcPageAssets(context: android.content.Context): PcPageAssets {
    var css = pcPageCssCache
    if (css == null) {
        css = runCatching {
            context.assets.open("homework/dnd.css").bufferedReader().use { it.readText() }
        }.getOrDefault("")
        if (css.isNotBlank()) pcPageCssCache = css   // 读取失败不缓存，下次仍可重试
    }
    var js = pcPageJsCache
    if (js == null) {
        js = runCatching {
            context.assets.open("homework/dnd.js").bufferedReader().use { it.readText() }
        }.getOrDefault("")
        if (js.isNotBlank()) pcPageJsCache = js
    }
    val quoted = if (css.isBlank()) "" else (pcPageCssQuotedCache ?: JSONObject.quote(css).also { pcPageCssQuotedCache = it })
    return PcPageAssets(css, quoted, js)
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
internal fun requestDetailHighRefreshRate(ctx: android.content.Context, on: Boolean) {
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
