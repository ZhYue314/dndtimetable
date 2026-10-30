/* =====================================================================
 * 作业作答页 · 全新前端（手机版）
 * 设计：不再改写电脑版页面样式，而是按页面数据重新渲染一套独立的手机 UI
 * 数据：从 #fanyaMarking / form#submitForm 里读出题目、选项、编辑器 id
 * 作答：所有编辑都同步回页面自己的 UEditor / 隐藏 input，提交和保存调用
 *       页面自己的 submitValidate() / saveWork()，校验与提示仍然是页面的
 * 附件：走页面 UEditor 的 fileUrl 上传接口，内容按学习通官方 attach-iframe
 *       结构写回 UEditor（module="insertAttach"），预览沿用页面自己的读接口
 * ===================================================================== */
(function () {
  'use strict';
  var W = window;
  var DOC = document;
  var D = W.__dndBridge = W.__dndBridge || {};
  var S = null;               // 运行时状态
  var READY_TIMEOUT = 5000;
  var SYNC_DELAY = 320;       // 简答内容写回 UEditor 的去抖（毫秒）
  var BLANK_DELAY = 300;
  /* 动效基准（M87）：页面所有动画共用一个时长/缓动，避免「有的快有的慢、有的卡一下」。
     CSS 侧的 --dnd-anim / --dnd-ease 是同一组值；TAP 只用于按压/选中这类小反馈。 */
  var ANIM = 260;
  var ANIM_AFTER = ANIM + 20;   // 等 CSS 过渡真正走完再收尾（去掉类、量高度）
  var EASE_CSS = 'cubic-bezier(.33,1,.68,1)';
  var TAP = 120;
  var MAX_FILE = 500 * 1024 * 1024;   // 与页面附件上传限制一致
  var COLORS = ['#16181d', '#e5484d', '#e6a23c', '#12a150', '#3b6ef6', '#a855f7'];

  /* ---------------- 小工具 ---------------- */
  function txt(e) { return e ? String(e.textContent || '').replace(/\s+/g, ' ').trim() : ''; }
  function esc(s) {
    return String(s == null ? '' : s)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }
  function norm(s) { return String(s == null ? '' : s).replace(/\u00a0/g, ' ').replace(/\s+/g, ' ').trim(); }
  function log(m) { try { DndBridge.log(String(m).slice(0, 380)); } catch (e) { } }
  function hasClass(el, c) { return !!(el && el.classList && el.classList.contains(c)); }
  function ue(id) { try { return (W.UE && W.UE.getEditor) ? W.UE.getEditor(id) : null; } catch (e) { return null; } }
  function editorReady(id) { var ed = ue(id); return !!(ed && (ed.isReady || ed.body)); }
  function readEditor(id) {
    var ed = ue(id);
    if (ed) { try { if (ed.isReady || ed.body) return String(ed.getContent() || ''); } catch (e) { } }
    var ta = DOC.getElementById(id);
    return ta ? String(ta.value || '') : '';
  }
  function writeEditor(id, html) {
    var ed = ue(id);
    if (ed) { try { ed.setContent(html || '', false); return true; } catch (e) { } }
    var ta = DOC.getElementById(id);
    if (ta) ta.value = html || '';
    return false;
  }
  function plain(html) {
    if (!html) return '';
    var d = DOC.createElement('div');
    d.innerHTML = String(html);
    return norm(d.textContent || '');
  }
  function emptyHTML(h) { return norm(plain(h)) === '' && !/<img|<video|<table|<iframe/i.test(h || ''); }
  function byId(id) { return DOC.getElementById(id); }
  function qsa(sel, root) { return Array.prototype.slice.call((root || DOC).querySelectorAll(sel)); }
  function extOf(name) { var m = String(name || '').match(/\.([a-z0-9]{1,8})$/i); return m ? m[1].toLowerCase() : ''; }
  /** 与页面 attachment 对话框一致的字节格式（1.23K / 4.56M）。 */
  function fmtSize(n) {
    n = Number(n) || 0;
    if (n <= 0) return '';
    if (n < 1024) return n + 'B';
    if (n < 1024 * 1024) return (n / 1024).toFixed(2) + 'K';
    if (n < 1024 * 1024 * 1024) return (n / (1024 * 1024)).toFixed(2) + 'M';
    return (n / (1024 * 1024 * 1024)).toFixed(2) + 'G';
  }
  function showToast(msg) { try { DndBridge.toast(String(msg).slice(0, 80)); } catch (e) { } }

  /* ---------------- 读取页面数据 ---------------- */
  function parseQuestion(qEl) {
    var qid = String(qEl.id || '').replace(/^question/, '');
    var h3 = qEl.querySelector('h3.mark_name');
    var typeSpan = h3 ? h3.querySelector('span.colorShallow') : null;
    var label = typeSpan ? txt(typeSpan).replace(/^[（(]/, '').replace(/[)）]$/, '') : '';
    var parts = label.split(/[,，]/);
    var rec = {
      qid: qid, el: qEl, no: 0, idx: 0,
      typeCode: (function () { var e = byId('answertype' + qid); return e ? parseInt(e.value, 10) : -1; })(),
      typeName: norm(parts[0]) || '题目',
      score: norm(parts[1] || ''),
      stem: '', kind: 'unknown',
      options: [], blanks: [], editorId: '', att: [],
      answerInput: byId('answer' + qid),
      ui: {}
    };
    if (h3) {
      var clone = h3.cloneNode(true);
      var sp = clone.querySelector('span.colorShallow');
      if (sp && sp.parentNode) sp.parentNode.removeChild(sp);
      var first = clone.firstChild;
      if (first && first.nodeType === 3) first.nodeValue = first.nodeValue.replace(/^\s*\d+\s*[.、．]\s*/, '');
      var m = txt(h3).match(/^\s*(\d+)\s*[.、．]/);
      rec.no = m ? parseInt(m[1], 10) : 0;
      rec.stem = String(clone.innerHTML || '').trim();
    }
    if (!rec.stem) rec.stem = '<p>' + esc(txt(qEl)) + '</p>';

    var optEls = qEl.querySelectorAll('.stem_answer .answerBg');
    var tas = qsa('.stem_answer textarea[id^=answer]', qEl);
    var rows = qsa('.stem_answer .Answer', qEl);

    if (optEls.length) {
      rec.kind = 'choice';
      Array.prototype.forEach.call(optEls, function (o) {
        // 单选题用 .num_option；**多选题的字母/取值在 .num_option_dx 上**（页面 addMultipleChoice 也用这个类），
        // 只认 .num_option 会让多选题的 data 全为空 → 选完不算选中、也不会高亮（M88 用户反馈）
        var num = o.querySelector('.num_option') || o.querySelector('.num_option_dx');
        var pay = o.querySelector('.answer_p');
        rec.options.push({
          el: o,
          data: num ? String(num.getAttribute('data') || '') : '',
          letter: num ? txt(num) : '',
          html: pay ? pay.innerHTML : '<p>' + esc(txt(o)) + '</p>',
          text: pay ? txt(pay) : txt(o)
        });
      });
      if (rec.typeCode === 3) {
        rec.options.forEach(function (o) { o.letter = (o.data === 'true') ? '✓' : '✗'; });
      }
    } else if (rows.length) {
      rec.kind = 'blank';
      Array.prototype.forEach.call(rows, function (r, i) {
        var ta = r.querySelector('textarea[id^=answer]');
        var lab = r.querySelector('.tiankong');
        rec.blanks.push({ no: i + 1, label: lab ? txt(lab) : ('第' + (i + 1) + '空'), editorId: ta ? ta.id : '' });
      });
      if (!rec.blanks.filter(function (b) { return b.editorId; }).length && tas.length) {
        rec.kind = 'essay';
        rec.editorId = tas[0].id;
        rec.blanks = [];
      }
    } else if (tas.length) {
      rec.kind = (tas.length > 1) ? 'blank' : 'essay';
      if (rec.kind === 'essay') {
        rec.editorId = tas[0].id;
      } else {
        tas.forEach(function (t, i) {
          rec.blanks.push({ no: i + 1, label: '第' + (i + 1) + '空', editorId: t.id });
        });
      }
    }
    return rec;
  }

  function parsePage() {
    var root = byId('fanyaMarking');
    var form = byId('submitForm');
    if (!root || !form) return null;
    var m = {
      title: txt(root.querySelector('h2.mark_title')) || '作业作答',
      meta: [], sections: [], all: []
    };
    var info = root.querySelector('.infoHead');
    if (info) {
      Array.prototype.forEach.call(info.children, function (c) {
        if (c.tagName === 'SPAN' || c.tagName === 'P') {
          var t = txt(c).replace(/\s+/g, ' ');
          if (t) m.meta.push(t);
        }
      });
    }
    Array.prototype.forEach.call(form.children, function (node) {
      if (!node || node.nodeType !== 1 || !hasClass(node, 'whiteDiv')) return;
      var sec = { title: '', questions: [] };
      Array.prototype.forEach.call(node.children, function (ch) {
        if (!ch || ch.nodeType !== 1) return;
        if (hasClass(ch, 'type_tit')) { sec.title = txt(ch); return; }
        if (hasClass(ch, 'questionLi')) {
          var q = parseQuestion(ch);
          if (q) { sec.questions.push(q); m.all.push(q); }
        }
      });
      if (!sec.title) {
        var prev = node.previousElementSibling;
        while (prev) {
          if (prev.nodeType === 1 && hasClass(prev, 'type_tit')) { sec.title = txt(prev); break; }
          prev = prev.previousElementSibling;
        }
      }
      if (sec.questions.length) m.sections.push(sec);
    });
    if (!m.all.length) return null;
    m.all.forEach(function (q, i) { q.idx = i; q.no = q.no || (i + 1); });
    return m;
  }

  /* ---------------- 「已提交」结果页（/work/prompt，M91） ---------------- */
  /**
   * 提交后学习通会跳到 /work/prompt，页面只有「分数/提交时间 + 一个按钮」（已批阅是
   * 「查看详情」，未批阅是「修改答案」）。电脑版这套样式在手机深色模式下会变成
   * 「白卡片 + 黑底」，用户反馈显示错乱（M91）。这里把这几个字段读出来，重画成 App 风格。
   * 注意只认 /work/prompt，避免影响其它页面。
   */
  function parsePromptPage() {
    try {
      var cen = DOC.querySelector('.workCen');
      var timeEl = DOC.querySelector('.subTime');
      if (!cen && !timeEl) return null;      // 只认 /work/prompt 这套「作业结果」结构
      // 「查看详情」只读页（/work/view）也带 .workCen，但它是完整题目列表，不能当成结果页
      if (DOC.querySelector('.questionLi, .TiMu, .singleQuesId')) return null;
      var scoreEl = DOC.querySelector('.subSucess');
      var acts = [];
      function pushAct(el) {
        if (!el || (el.closest && el.closest('#dnd-app'))) return;
        var label = norm(txt(el) || el.getAttribute('value') || '');
        if (!label || label.length > 14) return;
        if (!el.getAttribute('onclick') && el.tagName.toUpperCase() !== 'A') return;
        for (var i = 0; i < acts.length; i++) if (acts[i].label === label) return;
        acts.push({ label: label, el: el });
      }
      var box = DOC.querySelector('.workBtn');
      if (box) qsa('[onclick],a,button', box).forEach(pushAct);
      if (!acts.length) {
        // 兜底：按钮不在 .workBtn 里时，按文案只收结果页那几个动作，避免误收页面别处的链接
        var known = /^(修改答案|查看详情|查看作业|查看答案|重做|重做作业|重新作答)$/;
        qsa('[onclick]', DOC.body).forEach(function (el) {
          if (known.test(norm(txt(el) || el.getAttribute('value') || ''))) pushAct(el);
        });
      }
      var d = {
        time: timeEl ? norm(txt(timeEl)) : '',
        score: scoreEl ? norm(txt(scoreEl)) : '',
        acts: acts.slice(0, 2)
      };
      if (!d.time && !d.score && !d.acts.length) return null;
      return d;
    } catch (e) { return null; }
  }

  /** 已提交页：垂直居中的卡片（本 WebView 里 vh=0，高度用 JS 写 px）。 */
  function applyDoneHeight() {
    try {
      var app = byId('dnd-app');
      if (app && hasClass(app, 'dnd-app-done')) {
        app.style.minHeight = Math.max(320, W.innerHeight || 640) + 'px';
      }
    } catch (e) { }
  }

  function buildPromptPage(d) {
    DOC.documentElement.classList.add('dnd-ps', 'dnd-donepage');
    var app = DOC.createElement('div');
    app.id = 'dnd-app';
    app.className = 'dnd-app-done';
    var actsHTML = d.acts.map(function (a, i) {
      return '<button class="dnd-done-btn' + (i === 0 ? ' is-primary' : '') +
        '" data-i="' + i + '">' + esc(a.label) + '</button>';
    }).join('');
    app.innerHTML = '<div class="dnd-done-card">' +
      '<div class="dnd-done-ico">✓</div>' +
      '<h2 class="dnd-done-title">' + (d.score ? '作业已批阅' : '作业已提交') + '</h2>' +
      (d.time ? '<p class="dnd-done-time">' + esc(d.time) + '</p>' : '') +
      (d.score ? '<p class="dnd-done-score">' + esc(d.score) + '</p>' : '') +
      (actsHTML ? '<div class="dnd-done-acts">' + actsHTML + '</div>' : '') +
      '<button class="dnd-done-back" id="dnd-done-back">返回作业列表</button>' +
      '</div>';
    DOC.body.appendChild(app);
    S = {
      m: null, recs: [], ready: true, doneState: true, prompt: d,
      navCells: null, toolsFor: null, scrollRAF: 0, navRAF: 0, jumpLock: 0,
      toolsGrow: 0, toolsBaseH: 0, toolsPanelH: 0, navScrollLeft: 0, toolColor: '',
      sheetTimer: 0, sheetHideTimer: 0, caretAt: 0, caretFor: null
    };
    S.app = app;
    applyDoneHeight();
    W.addEventListener('resize', applyDoneHeight);
    qsa('.dnd-done-btn', app).forEach(function (btn) {
      btn.addEventListener('click', function () {
        var a = d.acts[parseInt(btn.getAttribute('data-i'), 10)];
        if (!a || !a.el) return;
        // 直接触发页面自己的按钮（修改答案 = doWork()，查看详情 = viewWork()），不自己拼 URL
        try { a.el.click(); } catch (e) { log('新前端 已提交页动作异常 ' + e); }
      });
    });
    var back = byId('dnd-done-back');
    if (back) back.addEventListener('click', function () {
      try { if (W.DndBridge && W.DndBridge.exitDetail) W.DndBridge.exitDetail(); } catch (e) { }
    });
    // 刚提交完：让 App 清掉作业列表的短时缓存，返回列表时立刻拉到新状态（M93）
    try { if (W.DndBridge && W.DndBridge.markSubmitted) W.DndBridge.markSubmitted(); } catch (e) { }
    log('新前端 已提交页 时间=' + (d.time || '-') + ' 分数=' + (d.score || '-') + ' 动作=' + d.acts.length);
  }

  /* ---------------- 「查看详情」只读预览页（/work/view，M92） ---------------- */
  /**
   * 已交作业的「查看详情」页：没有 #submitForm（不能作答），但 #fanyaMarking 里是
   * 「题目 + 我的答案 + 正确答案 + 得分」。以前这种页会回退到「电脑版页面 + 手机布局」，
   * 电脑版白底/黑字在深色模式下显示错乱（用户反馈：预览界面是原始网页样式）。
   * 这里把题目/答案读出来，重画成和作答页同款的只读卡片。
   */
  function parseViewPage() {
    try {
      var root = byId('fanyaMarking');
      if (!root) return null;
      if (byId('submitForm')) return null;                 // 可作答页交给 parsePage
      if (!root.querySelector('.questionLi')) return null; // 没题目结构：不接管
      var titleEl = root.querySelector('h2.mark_title');
      var v = {
        title: titleEl ? norm(txt(titleEl)) : '作业详情',
        meta: [], score: '', sections: [], all: []
      };
      var info = root.querySelector('.infoHead');
      if (info) {
        Array.prototype.forEach.call(info.children, function (c) {
          if (c.tagName === 'SPAN' || c.tagName === 'P') {
            var t = norm(txt(c));
            if (t) v.meta.push(t);
          }
        });
      }
      var scoreEl = root.querySelector('span.resultNum') || root.querySelector('.resultNum');
      if (scoreEl) v.score = norm(txt(scoreEl));

      var idx = 0;
      function parseViewQuestion(el) {
        var qid = String(el.id || '').replace(/^question/, '');
        var h3 = el.querySelector('h3.mark_name');
        var typeSpan = h3 ? h3.querySelector('span.colorShallow') : null;
        var label = typeSpan ? norm(txt(typeSpan)).replace(/^[（(]/, '').replace(/[)）]$/, '') : '';
        var parts = label.split(/[,，]/);
        var rec = {
          idx: idx, id: qid, no: idx + 1,
          typeName: (parts[0] || '题目').trim(),
          score: (parts[1] || '').trim(),
          stem: '', stemAtts: [], ans: '', ansAtts: [], ansEmpty: true,
          myScore: '', right: '', rightAtts: []
        };
        idx++;
        if (h3) {
          var nm = norm(txt(h3)).match(/^\s*(\d+)\s*[.、．]/);
          if (nm) rec.no = parseInt(nm[1], 10);
        }
        // 题干：优先 .qtContent（Word 富文本都在里面），否则用 h3 去掉类型标签
        var stemEl = h3 ? h3.querySelector('.qtContent') : null;
        var stemSrc = '';
        if (stemEl) {
          stemSrc = stemEl.innerHTML;
        } else if (h3) {
          var clone = h3.cloneNode(true);
          var sp = clone.querySelector('span.colorShallow');
          if (sp && sp.parentNode) sp.parentNode.removeChild(sp);
          qsa('.aiAssistant', clone).forEach(function (b) { if (b.parentNode) b.parentNode.removeChild(b); });
          stemSrc = clone.innerHTML;
        }
        if (stemSrc) {
          var s = splitEssayHTML(stemSrc);
          rec.stem = tidyRich(s.html);
          rec.stemAtts = s.atts;
        }
        // 我的答案 + 本题得分
        var ansDl = el.querySelector('.mark_answer dl.mark_fill.colorDeep') ||
          el.querySelector('.mark_answer dl.mark_fill');
        if (ansDl) {
          var sc = ansDl.querySelector('.mark_score .totalScore') || ansDl.querySelector('.totalScore');
          if (sc) rec.myScore = norm(txt(sc));
          var dd = ansDl.querySelector('dd.stuAnswerContent') || ansDl.querySelector('dd');
          if (dd) {
            var a = splitEssayHTML(dd.innerHTML);
            rec.ans = tidyRich(a.html);
            rec.ansAtts = a.atts;
          }
        }
        rec.ansEmpty = !hasAnswer(rec.ans) && !(rec.ansAtts && rec.ansAtts.length);
        // 正确答案（老师填了才会显示）
        var rightDD = el.querySelector('dd.rightAnswerContent') ||
          el.querySelector('.mark_answer dl.mark_fill.colorGreen dd');
        if (rightDD) {
          var rr = splitEssayHTML(rightDD.innerHTML);
          rec.right = tidyRich(rr.html);
          rec.rightAtts = rr.atts;
        }
        return rec;
      }
      function pushSec(title, qEls) {
        if (!qEls.length) return;
        var sec = { title: title, questions: [] };
        qEls.forEach(function (qEl) {
          var q = parseViewQuestion(qEl);
          sec.questions.push(q);
          v.all.push(q);
        });
        v.sections.push(sec);
      }
      var items = qsa('.mark_item', root);
      if (items.length) {
        items.forEach(function (item) {
          pushSec(norm(txt(item.querySelector('h2.type_tit') || null)), qsa('.questionLi', item));
        });
      }
      if (!v.all.length) pushSec('', qsa('.questionLi', root));
      if (!v.all.length) return null;
      return v;
    } catch (e) { return null; }
  }

  /** 只读页附件行（复用附件条样式，点一下走页面原来的附件读取接口）。 */
  function viewAttsHTML(list, bag) {
    if (!list || !list.length) return '';
    var html = '<div class="dnd-atts dnd-view-atts"><div class="dnd-atts-title">附件</div>';
    list.forEach(function (a) {
      var i = bag.all.length;
      bag.all.push(a);
      html += '<div class="dnd-attach" data-i="' + i + '">' +
        '<span class="dnd-attach-ico">📎</span>' +
        '<span class="dnd-attach-info"><b>' + esc(a.name) + '</b><i>' +
        esc(String(a.type || 'file').toUpperCase() + (a.size ? ' · ' + a.size : '')) +
        '</i></span></div>';
    });
    return html + '</div>';
  }

  /** 只读题卡：题干 / 我的答案（含得分）/ 正确答案 / 附件。 */
  function viewCardHTML(q, bag) {
    var html = '<section class="dnd-card dnd-vq" data-q="' + q.idx + '">' +
      '<div class="dnd-qhead">' +
      '<span class="dnd-no">' + q.no + '</span>' +
      '<span class="dnd-tag">' + esc(q.typeName) + '</span>' +
      (q.score ? '<span class="dnd-score">' + esc(q.score) + '</span>' : '') +
      '</div>' +
      '<div class="dnd-stem">' + (q.stem || '<p class="dnd-vq-empty">（题干为空）</p>') + '</div>' +
      viewAttsHTML(q.stemAtts, bag) +
      '<div class="dnd-vq-ans">' +
      '<div class="dnd-vq-label"><span>我的答案</span>' +
      (q.myScore ? '<b class="dnd-vq-got">' + esc(q.myScore) + '</b>' : '') + '</div>' +
      (q.ansEmpty
        ? '<p class="dnd-vq-empty">未作答</p>'
        : '<div class="dnd-stem dnd-vq-rich">' + q.ans + '</div>' + viewAttsHTML(q.ansAtts, bag)) +
      '</div>';
    var hasRight = hasAnswer(q.right) || (q.rightAtts && q.rightAtts.length);
    if (hasRight) {
      html += '<div class="dnd-vq-right">' +
        '<div class="dnd-vq-label"><span>正确答案</span></div>' +
        '<div class="dnd-stem dnd-vq-rich">' + (q.right || '') + '</div>' +
        viewAttsHTML(q.rightAtts, bag) +
        '</div>';
    }
    return html + '</section>';
  }

  function buildViewPage(v) {
    DOC.documentElement.classList.add('dnd-ps', 'dnd-viewpage');
    var app = DOC.createElement('div');
    app.id = 'dnd-app';
    app.className = 'dnd-app-view';
    var chips = v.meta.map(function (t) { return '<span class="dnd-chip">' + esc(t) + '</span>'; }).join('');
    if (v.score) chips += '<span class="dnd-chip is-brand">得分 <b>' + esc(v.score) + '</b></span>';
    var bag = { all: [] };
    var html = '<div class="dnd-hero">' +
      '<h1 class="dnd-hero-title">' + esc(v.title) + '</h1>' +
      (chips ? '<div class="dnd-hero-meta">' + chips + '</div>' : '') +
      '</div>';
    v.sections.forEach(function (sec) {
      if (sec.title) html += '<div class="dnd-sec">' + esc(sec.title) + '</div>';
      sec.questions.forEach(function (q) { html += viewCardHTML(q, bag); });
    });
    app.innerHTML = html;
    DOC.body.appendChild(app);
    S = {
      m: v, recs: [], cards: [], done: {}, active: 0, snap: '', ready: true, viewState: true,
      navCells: null, toolsFor: null, scrollRAF: 0, navRAF: 0, jumpLock: 0,
      toolsGrow: 0, toolsBaseH: 0, toolsPanelH: 0, navScrollLeft: 0, toolColor: '',
      sheetTimer: 0, sheetHideTimer: 0, caretAt: 0, caretFor: null
    };
    S.app = app;
    qsa('.dnd-view-atts .dnd-attach', app).forEach(function (btn) {
      btn.addEventListener('click', function () {
        var a = bag.all[parseInt(btn.getAttribute('data-i'), 10)];
        if (a) previewAttach(a);
      });
    });
    lazyImages(app);
    log('新前端 只读预览页 题目=' + v.all.length + ' 得分=' + (v.score || '-'));
  }

  /* ---------------- 渲染 ---------------- */
  function heroHTML(m) {
    var chips = m.meta.map(function (t) { return '<span class="dnd-chip">' + esc(t) + '</span>'; }).join('');
    return '<div class="dnd-hero">' +
      '<h1 class="dnd-hero-title">' + esc(m.title) + '</h1>' +
      (chips ? '<div class="dnd-hero-meta">' + chips + '</div>' : '') +
      '</div>';
  }

  function stickyHTML(m) {
    var items = '';
    var lastSec = null;
    m.sections.forEach(function (sec) {
      if (lastSec !== null) items += '<div class="dnd-nav-sep"></div>';
      lastSec = sec;
      sec.questions.forEach(function (q) {
        // 3 位数（100+）字号略小，保证在任何屏宽下都放得下（M94）
        items += '<button class="dnd-nav-item' + (String(q.no).length >= 3 ? ' is3' : '') +
          '" data-q="' + q.idx + '">' + q.no + '</button>';
      });
    });
    return '<div class="dnd-sticky" id="dnd-sticky">' +
      '<div class="dnd-progress" id="dnd-progress">' +
      '<span class="dnd-progress-text" id="dnd-prog"><b>0</b> / ' + m.all.length + '</span>' +
      '<div class="dnd-progress-bar"><i id="dnd-prog-bar"></i></div>' +
      '<button class="dnd-navopen" id="dnd-nav-open" aria-label="展开全部题号">题号<b>▾</b></button>' +
      '</div>' +
      '<div class="dnd-nav" id="dnd-nav">' + items + '</div>' +
      '</div>';
  }

  function optionHTML(q, o, i) {
    return '<button class="dnd-opt" data-q="' + q.idx + '" data-o="' + i + '">' +
      '<span class="dnd-let">' + esc(o.letter || String.fromCharCode(65 + i)) + '</span>' +
      '<span class="dnd-otext">' + (o.html || '') + '</span>' +
      '</button>';
  }

  function editorHTML(q) {
    return '<div class="dnd-ed" data-q="' + q.idx + '">' +
      '<div class="dnd-edbar">' +
      '<button class="dnd-edb" data-cmd="bold" aria-label="加粗"><span style="font-weight:800">B</span></button>' +
      '<button class="dnd-edb" data-cmd="italic" aria-label="斜体"><span style="font-style:italic;font-family:Georgia,serif">I</span></button>' +
      '<button class="dnd-edb" data-cmd="underline" aria-label="下划线"><span style="text-decoration:underline">U</span></button>' +
      '<div class="dnd-eddiv"></div>' +
      '<button class="dnd-edb" data-cmd="insertUnorderedList" aria-label="无序列表"><span class="dnd-ico">≡</span></button>' +
      '<button class="dnd-edb is-wide" data-act="image">图片</button>' +
      '<button class="dnd-edb is-wide" data-act="file">文件</button>' +
      '<button class="dnd-edb dnd-edmore" data-act="more" aria-label="更多工具"><span class="dnd-ico">⋯</span></button>' +
      '<span class="dnd-edcnt" data-cnt>0 字</span>' +
      '</div>' +
      '<div class="dnd-edbody" contenteditable="true" data-ph="在这里输入答案，支持加粗、列表、插入图片和文件"></div>' +
      '<div class="dnd-atts" hidden></div>' +
      '<div class="dnd-up" hidden><i></i></div>' +
      '</div>';
  }

  function answerHTML(q) {
    if (q.kind === 'choice') {
      return '<div class="dnd-opts">' + q.options.map(function (o, i) { return optionHTML(q, o, i); }).join('') + '</div>';
    }
    if (q.kind === 'blank') {
      return '<div class="dnd-blanks">' + q.blanks.map(function (b, i) {
        return '<div class="dnd-blank" data-q="' + q.idx + '" data-b="' + i + '">' +
          '<span class="dnd-blank-no">' + esc(b.label) + '</span>' +
          '<input type="text" data-q="' + q.idx + '" data-b="' + i + '" placeholder="填写答案" />' +
          '</div>';
      }).join('') + '</div>';
    }
    if (q.kind === 'essay') return editorHTML(q);
    return '<div class="dnd-unknown">' +
      '<p>该题型暂不支持手机前端作答。</p>' +
      '<button class="dnd-alt" data-act="original">用原页面作答</button>' +
      '</div>';
  }

  function cardHTML(q) {
    return '<section class="dnd-card" id="dnd-q-' + q.idx + '" data-q="' + q.idx + '">' +
      '<div class="dnd-qhead">' +
      '<span class="dnd-no">' + q.no + '</span>' +
      '<span class="dnd-tag">' + esc(q.typeName) + '</span>' +
      (q.score ? '<span class="dnd-score">' + esc(q.score) + '</span>' : '') +
      '<span class="dnd-state">✓</span>' +
      '</div>' +
      '<div class="dnd-stem">' + q.stem + '</div>' +
      answerHTML(q) +
      '</section>';
  }

  function listHTML(m) {
    var out = '';
    m.sections.forEach(function (sec) {
      if (sec.title) out += '<div class="dnd-sec">' + esc(sec.title) + '</div>';
      sec.questions.forEach(function (q) { out += cardHTML(q); });
    });
    return out;
  }

  function sheetHTML() {
    return '<div class="dnd-sheet" id="dnd-sheet" hidden>' +
      '<div class="dnd-sheet-mask"></div>' +
      '<div class="dnd-sheet-panel">' +
      '<div class="dnd-sheet-title">提交作业</div>' +
      '<div class="dnd-sheet-text" id="dnd-sheet-text"></div>' +
      '<button class="dnd-sheet-ok" id="dnd-sheet-ok">确认提交</button>' +
      '<button class="dnd-sheet-cancel" id="dnd-sheet-cancel">取消</button>' +
      '</div>' +
      '</div>';
  }

  function toolsHTML() {
    var tiles = [
      ['ol', '1.', '有序列表'],
      ['strike', 'S', '删除线'],
      ['clear', 'Tx', '清除格式'],
      ['table', '▦', '插入表格'],
      ['left', '⇤', '左对齐'],
      ['center', '↔', '居中'],
      ['right', '⇥', '右对齐'],
      ['undo', '↶', '撤销'],
      ['redo', '↷', '重做'],
      ['smaller', 'A−', '字号小'],
      ['bigger', 'A+', '字号大']
    ];
    var grid = tiles.map(function (t) {
      var style = t[0] === 'strike' ? ' style="text-decoration:line-through"' : '';
      return '<button class="dnd-tool" data-tool="' + t[0] + '">' +
        '<b' + style + '>' + t[1] + '</b><i>' + t[2] + '</i></button>';
    }).join('');
    var colors = COLORS.map(function (c) {
      return '<button class="dnd-color" data-color="' + c + '" style="background:' + c + '"></button>';
    }).join('');
    // 内联展开的工具条（不再用固定弹层：避免键盘/软层下定位异常）
    return '<div class="dnd-toolsrow" id="dnd-toolsrow" hidden>' +
      '<div class="dnd-toolgrid">' + grid + '</div>' +
      '<div class="dnd-colorrow"><span class="dnd-colorlab">颜色</span>' + colors + '</div>' +
      '</div>';
  }

  function fabHTML() {
    return '<div class="dnd-fabbar">' +
      '<button class="dnd-fab dnd-fab-save" id="dnd-save">保存</button>' +
      '<button class="dnd-fab dnd-fab-submit" id="dnd-submit">提交</button>' +
      '</div>';
  }

  /* ---------------- 作答状态 ---------------- */
  function choiceValue(r) { return r.answerInput ? String(r.answerInput.value || '') : ''; }
  function choiceSelected(r) {
    var v = norm(choiceValue(r));
    if (!v) return {};
    var map = {};
    if (r.typeCode === 3) {
      r.options.forEach(function (o, i) { if (o.data === v) map[i] = true; });
      return map;
    }
    v.split('').forEach(function (ch) {
      r.options.forEach(function (o, i) { if (o.data === ch || o.letter === ch) map[i] = true; });
    });
    return map;
  }

  function recAnswered(r) {
    if (r.kind === 'choice') return norm(choiceValue(r)) !== '';
    if (r.kind === 'blank') {
      if (!r.blanks.length) return false;
      return r.blanks.some(function (b) { return hasAnswer(readEditor(b.editorId)); });
    }
    if (r.kind === 'essay') {
      if (r.att && r.att.some(function (a) { return !a.uploading; })) return true;
      return r.ui.body ? hasAnswer(r.ui.body.innerHTML) : hasAnswer(readEditor(r.editorId));
    }
    return false;
  }

  function paintChoice(r) {
    var sel = choiceSelected(r);
    Object.keys(r.ui.opts || {}).forEach(function (k) {
      var on = !!sel[k];
      r.ui.opts[k].classList.toggle('is-on', on);
    });
  }

  function paintDone(r, force) {
    if (!r || typeof r.idx !== 'number') return;
    var done = force === undefined ? recAnswered(r) : force;
    var card = r.ui && r.ui.card;
    if (card) card.classList.toggle('is-done', done);
    var chip = r.ui && r.ui.nav;
    if (chip) chip.classList.toggle('is-done', done);
    if (S && S.done) S.done[r.idx] = done;
    if (S && S.navCells && S.navCells[r.idx]) {
      S.navCells[r.idx].classList.toggle('is-done', done);
    }
  }

  function updateProgress() {
    var done = 0;
    S.recs.forEach(function (r) { if (S.done[r.idx]) done++; });
    var total = S.recs.length || 1;
    var p = byId('dnd-prog');
    if (p) p.innerHTML = '<b>' + done + '</b> / ' + S.recs.length;
    var bar = byId('dnd-prog-bar');
    if (bar) bar.style.width = Math.round(done * 100 / total) + '%';
  }

  /* ---------------- 编辑器同步 ---------------- */
  function editorCount(r) {
    if (!r.ui || !r.ui.body) return;
    var body = r.ui.body;
    var n = String(body.textContent || '').replace(/\s+/g, '').length;
    var imgs = body.querySelectorAll('img').length;
    var atts = (r.att || []).filter(function (a) { return !a.uploading; }).length;
    var s = n + ' 字' + (imgs ? (' · ' + imgs + ' 图') : '') + (atts ? (' · ' + atts + ' 附件') : '');
    if (r.ui.cnt && r.ui.cnt.textContent !== s) r.ui.cnt.textContent = s;
  }

  function normalizeHTML(body) {
    if (!body) return '';
    var c = body.cloneNode(true);
    Array.prototype.slice.call(c.children).forEach(function (ch) {
      if (ch.tagName === 'DIV' || ch.tagName === 'P') {
        if (!ch.firstChild && ch.children.length === 0) { ch.parentNode.removeChild(ch); return; }
      }
    });
    // 顶层 div 换成 p，贴近 UEditor 的输出格式
    Array.prototype.slice.call(c.children).forEach(function (ch) {
      if (ch.tagName === 'DIV') {
        var p = DOC.createElement('p');
        while (ch.firstChild) p.appendChild(ch.firstChild);
        ch.parentNode.replaceChild(p, ch);
      }
    });
    return c.innerHTML;
  }

  /* ---------------- 附件 ---------------- */

  /** 官方附件 iframe 的 HTML（与页面 uploadCommon.js 的 addFileToEditor 一致）。 */
  function ueAttachHTML(a) {
    var type = String(a.type || extOf(a.name) || 'file').replace(/^\./, '').toLowerCase();
    var obj = { objectid: a.obj, name: a.name, type: type, size: a.size || '' };
    var b64 = '';
    try { b64 = W.btoa(encodeURIComponent(JSON.stringify(obj))); } catch (e) { }
    return '<p><br></p><div class="editor-iframe" contenteditable="false">' +
      '<iframe frameborder="0" scrolling="no" src="/ananas/common-modules/attachment/insertCloud.html" ' +
      'class="attach-iframe" module="insertAttach" objectid="' + esc(a.obj) + '" filename="' + esc(a.name) + '" ' +
      'filetype="' + esc(type) + '" filesize="' + esc(a.size || '') + '" name="' + esc(b64) + '" ' +
      'style="display: block; max-width: 620px; width: 100%; height: 74px;"></iframe></div><p><br></p>';
  }

  function attFromIframe(ifr) {
    var obj = String(ifr.getAttribute('objectid') || '');
    var name = String(ifr.getAttribute('filename') || '') || '附件';
    var type = String(ifr.getAttribute('filetype') || '').replace(/^\./, '').toLowerCase();
    var size = String(ifr.getAttribute('filesize') || '');
    if (!obj && !name) return null;
    return { obj: obj, name: name, type: type || extOf(name) || 'file', size: size, uploading: false };
  }

  /** UEditor 内容 → 手机编辑区 HTML + 附件列表（附件不参与 contenteditable）。 */
  function splitEssayHTML(html) {
    var wrap = DOC.createElement('div');
    wrap.innerHTML = String(html || '');
    var atts = [];
    qsa('iframe[module="insertAttach"], iframe.attach-iframe', wrap).forEach(function (ifr) {
      var a = attFromIframe(ifr);
      if (a) atts.push(a);
    });
    qsa('.editor-iframe', wrap).forEach(function (el) {
      // 只处理包裹附件 iframe 的容器（音频/笔记等其它 iframe 原样保留）
      if (!el.querySelector('iframe[module="insertAttach"], iframe.attach-iframe')) return;
      // 官方附件 HTML 前后各有一个占位的 <p><br></p>，显示时一并清掉，避免出现空行
      var prev = el.previousElementSibling, next = el.nextElementSibling;
      [prev, next].forEach(function (p) {
        if (!p || p.tagName !== 'P') return;
        if (p.querySelector('img,iframe,table,video')) return;
        if (norm(p.textContent) === '') { if (p.parentNode) p.parentNode.removeChild(p); }
      });
      if (el.parentNode) el.parentNode.removeChild(el);
    });
    // 兜底：旧版附件链接（href 里带 objectId）
    qsa('a', wrap).forEach(function (a) {
      var href = String(a.getAttribute('href') || '');
      var m = href.match(/objectId=([^&]+)/);
      if (!m) return;
      var obj = decodeURIComponent(m[1]);
      if (atts.some(function (x) { return x.obj === obj; })) return;
      var name = txt(a) || '附件';
      atts.push({ obj: obj, name: name, type: extOf(name) || 'file', size: '', uploading: false });
      if (a.parentNode) a.parentNode.removeChild(a);
    });
    return { html: wrap.innerHTML, atts: atts };
  }

  /** 只读预览用：删掉 Word 粘贴带出来的一堆空段（<p><br></p>），否则行距被撑成两倍。 */
  function tidyRich(html) {
    try {
      var d = DOC.createElement('div');
      d.innerHTML = String(html || '');
      qsa('p', d).forEach(function (p) {
        if (p.querySelector('img,iframe,table,video,hr')) return;
        if (norm(p.textContent) !== '') return;
        if (p.parentNode) p.parentNode.removeChild(p);
      });
      return d.innerHTML;
    } catch (e) { return String(html || ''); }
  }

  function ueEssayHTML(r) {    var html = normalizeHTML(r.ui.body);
    (r.att || []).forEach(function (a) {
      if (a.uploading || !a.obj) return;
      html += ueAttachHTML(a);
    });
    return html;
  }

  function syncEssay(r) {
    if (!r.ui || !r.ui.body) return;
    var html = ueEssayHTML(r);
    if (html === (r.ui.lastHtml || '')) return;
    r.ui.lastHtml = html;
    writeEditor(r.editorId, html);
  }

  function syncBlank(r, b) {
    if (!b.editorId) return;
    var v = b.input ? String(b.input.value || '') : '';
    writeEditor(b.editorId, v ? '<p>' + esc(v) + '</p>' : '');
  }

  function flushAll() {
    S.recs.forEach(function (r) {
      if (r.kind === 'essay') syncEssay(r);
      if (r.kind === 'blank') (r.ui.inputs || []).forEach(function (b) { syncBlank(r, b); });
    });
  }

  function snapshot() {
    return JSON.stringify(S.recs.map(function (r) {
      if (r.kind === 'choice') return norm(choiceValue(r));
      if (r.kind === 'blank') return r.blanks.map(function (b) { return norm(plain(readEditor(b.editorId))); }).join('\u0001');
      if (r.kind === 'essay') return String(readEditor(r.editorId) || '').replace(/\s+/g, ' ').trim();
      return '';
    }));
  }

  /** 有内容（文字或图片/附件）才算作答。 */
  function hasAnswer(html) {
    return norm(plain(html)) !== '' || /<img|<video|<table|insertAttach/i.test(html || '');
  }

  /* ---------------- 上传（图片 / 附件，都走页面自己的接口） ---------------- */
  function showUp(r, msg, kind) {
    if (!r || !r.ui || !r.ui.up) return;
    r.ui.up.hidden = !msg;
    r.ui.up.classList.toggle('is-err', kind === 'err');
    var i = r.ui.up.querySelector('i') || r.ui.up;
    i.textContent = msg || '';
  }

  function editorImageUrl(r) {
    var ed = ue(r.editorId);
    try {
      if (ed && ed.getOpt) {
        var u = String(ed.getOpt('imageUrl') || '');
        if (u) return u;
      }
    } catch (e) { }
    try { if (W.UEDITOR_CONFIG && W.UEDITOR_CONFIG.imageUrl) return String(W.UEDITOR_CONFIG.imageUrl); } catch (e) { }
    return '';
  }

  function editorFileUrl(r) {
    var ed = ue(r.editorId);
    try {
      if (ed && ed.getOpt) {
        var u = String(ed.getOpt('fileUrl') || '');
        if (u) return u;
      }
    } catch (e) { }
    try { if (W.UEDITOR_CONFIG && W.UEDITOR_CONFIG.fileUrl) return String(W.UEDITOR_CONFIG.fileUrl); } catch (e) { }
    return '';
  }

  function hiddenValue(id, globalKey) {
    var el = byId(id);
    if (el && String(el.value || '').length) return String(el.value);
    try { if (W[globalKey]) return String(W[globalKey]); } catch (e) { }
    return '';
  }

  /** 页面附件对话框会在 fileUrl 追加的上传校验参数（source/enc2/t/uid）。 */
  function upQuery() {
    var enc = hiddenValue('uploadEnc', 'uploadEnc');
    var t = hiddenValue('uploadTimeStamp', 'currentTime');
    var uid = hiddenValue('userId', 'uid');
    if (!enc && !t && !uid) return '';
    return 'source=1&enc2=' + encodeURIComponent(enc) + '&t=' + encodeURIComponent(t) + '&uid=' + encodeURIComponent(uid);
  }

  function objectIdFromUrl(url) {
    var m = String(url || '').match(/objectId=([^&]+)/);
    return m ? decodeURIComponent(m[1]) : '';
  }

  /** 服务端返回的相对地址 → 绝对地址（附件 read 接口用）。 */
  function absUrl(u) {
    u = String(u || '');
    if (!u) return '';
    if (/^https?:/i.test(u)) return u;
    if (u.charAt(0) === '/') return W.location.protocol + '//' + W.location.host + u;
    return W.location.protocol + '//' + W.location.host + '/' + u;
  }

  function saveRange(r) {
    try {
      var sel = W.getSelection ? W.getSelection() : null;
      if (!sel || !sel.rangeCount) return;
      var rg = sel.getRangeAt(0);
      if (r.ui.body && r.ui.body.contains(rg.startContainer)) r.ui.range = rg.cloneRange();
    } catch (e) { }
  }

  /** 打开系统文件选择器前先收起键盘/焦点：避免收起键盘时原生选择面板从屏幕中间滑出、
   *  以及关闭面板后已收起的键盘又弹回来。 */
  function blurActiveElement() {
    try { if (DOC.activeElement && DOC.activeElement.blur) DOC.activeElement.blur(); } catch (e) { }
  }

  /** 隐藏 file input 用视口内 1px 透明元素，避免离屏元素把 WebView 横向滚动/闪屏。 */
  function hiddenFileInputStyle() {
    return 'position:fixed;left:50%;top:50%;width:1px;height:1px;margin:0;padding:0;border:0;' +
      'opacity:0.02;pointer-events:none;z-index:-1;';
  }

  /**
   * 打开系统选择器前后守住页面滚动位置：键盘收放/原生面板会让 WebView 自己跳位
   * （用户反馈：107 题点图片/文件会跳到 52 题）。用户没选文件（取消）时恢复原位。
   */
  function keepScrollAroundPicker(keepY, isPicked) {
    var restore = function () {
      try {
        if (isPicked && isPicked()) return;
        var y = W.scrollY || DOC.documentElement.scrollTop || 0;
        if (Math.abs(y - keepY) > 16) { cancelScrollAnim(); W.scrollTo(0, keepY); }
      } catch (e) { }
    };
    setTimeout(restore, 800);
    setTimeout(restore, 1600);
    var onFocus = function () {
      W.removeEventListener('focus', onFocus);
      setTimeout(restore, 100);
    };
    try { W.addEventListener('focus', onFocus); } catch (e) { }
    setTimeout(function () { try { W.removeEventListener('focus', onFocus); } catch (e) { } }, 20000);
  }

  function pickImage(r) {
    var keepY = W.scrollY || DOC.documentElement.scrollTop || 0;
    var picked = false;
    blurActiveElement();
    try { W.scrollTo(0, keepY); } catch (e) { }
    var inp = DOC.createElement('input');
    inp.type = 'file';
    inp.accept = 'image/*';
    inp.style.cssText = hiddenFileInputStyle();
    DOC.body.appendChild(inp);
    setTimeout(function () { if (inp.parentNode) inp.parentNode.removeChild(inp); }, 90000);
    inp.addEventListener('change', function () {
      picked = true;
      var f = inp.files && inp.files[0];
      var url = editorImageUrl(r);
      var parent = inp.parentNode;
      if (parent) parent.removeChild(inp);
      if (!f) return;
      if (!url) { showUp(r, '当前页面不支持上传图片', 'err'); return; }
      showUp(r, '图片上传中…', '');
      var fd = new FormData();
      fd.append('upfile', f, f.name || 'image.png');
      fetch(url, { method: 'POST', body: fd, credentials: 'include' })
        .then(function (res) { return res.json(); })
        .then(function (json) {
          if (json && (json.state === 'SUCCESS' || json.state === 'success') && json.url) {
            var ok = insertImage(r, json.url);
            showUp(r, ok ? '图片已插入' : '图片插入失败，请重试', ok ? '' : 'err');
            if (ok) setTimeout(function () { showUp(r, '', ''); }, 1500);
            log('新前端 图片上传成功 insert=' + ok);
          } else {
            showUp(r, '图片上传失败，请重试', 'err');
            log('新前端 图片上传失败 ' + String((json && json.state) || '').slice(0, 40));
          }
        })
        .catch(function () {
          showUp(r, '图片上传失败，请检查网络', 'err');
          log('新前端 图片上传异常');
        });
    });
    inp.click();
    keepScrollAroundPicker(keepY, function () { return picked; });
  }

  function pickFile(r) {
    var keepY = W.scrollY || DOC.documentElement.scrollTop || 0;
    var picked = false;
    blurActiveElement();
    try { W.scrollTo(0, keepY); } catch (e) { }
    var inp = DOC.createElement('input');
    inp.type = 'file';
    inp.style.cssText = hiddenFileInputStyle();
    DOC.body.appendChild(inp);
    setTimeout(function () { if (inp.parentNode) inp.parentNode.removeChild(inp); }, 90000);
    inp.addEventListener('change', function () {
      picked = true;
      var f = inp.files && inp.files[0];
      var parent = inp.parentNode;
      if (parent) parent.removeChild(inp);
      if (!f) return;
      uploadAttachment(r, f);
    });
    inp.click();
    keepScrollAroundPicker(keepY, function () { return picked; });
  }

  function uploadAttachment(r, f) {
    var base = editorFileUrl(r);
    if (!base) { showUp(r, '当前页面不支持上传文件', 'err'); return; }
    var size = f.size || 0;
    if (size > MAX_FILE) { showUp(r, '文件超过 500MB，无法上传', 'err'); return; }
    var pending = {
      obj: '', name: f.name || '附件', type: extOf(f.name) || 'file',
      size: fmtSize(size), uploading: true
    };
    r.att = r.att || [];
    r.att.push(pending);
    renderAtts(r);
    showUp(r, '文件上传中…', '');
    log('新前端 文件上传开始 type=' + pending.type);
    var url = base;
    var q = upQuery();
    if (q) url += (url.indexOf('?') > -1 ? '&' : '?') + q;
    var fd = new FormData();
    fd.append('upfile', f, f.name || 'attachment');
    fetch(url, { method: 'POST', body: fd, credentials: 'include' })
      .then(function (res) { return res.json(); })
      .then(function (json) {
        if (json && (json.state === 'SUCCESS' || json.state === 'success') && json.url) {
          pending.obj = objectIdFromUrl(json.url) || String(json.objectid || '');
          pending.url = absUrl(json.url);
          pending.uploading = false;
          pending.name = json.original || json.title || pending.name;
          var ft = String(json.fileType || '').replace(/^\./, '').toLowerCase();
          pending.type = ft || extOf(pending.name) || pending.type;
          pending.size = fmtSize(json.size || size) || pending.size;
          renderAtts(r);
          syncEssay(r);
          editorCount(r);
          paintDone(r);
          updateProgress();
          showUp(r, '文件已上传', '');
          setTimeout(function () { showUp(r, '', ''); }, 1500);
          log('新前端 文件上传成功 obj=' + (pending.obj ? 'Y' : 'N'));
        } else {
          r.att = r.att.filter(function (a) { return a !== pending; });
          renderAtts(r);
          var why = json && json.state ? String(json.state).slice(0, 30) : '';
          showUp(r, '文件上传失败' + (why ? '：' + why : '，请重试'), 'err');
          log('新前端 文件上传失败 ' + why);
        }
      })
      .catch(function () {
        r.att = r.att.filter(function (a) { return a !== pending; });
        renderAtts(r);
        showUp(r, '文件上传失败，请检查网络', 'err');
        log('新前端 文件上传异常');
      });
  }

  /** 附件读接口：优先用上传返回的 url；read 接口 302 到下载地址，交给 WebView/下载器处理。 */
  function attReadUrl(a) {
    if (!a) return '';
    var base = absUrl(a.url);
    if (!base) {
      if (!a.obj) return '';
      base = W.location.protocol + '//' + W.location.host +
        '/ueditorupload/read?objectId=' + encodeURIComponent(a.obj);
    }
    var u = base;
    if (u.indexOf('fileOriName=') < 0) {
      u += (u.indexOf('?') > -1 ? '&' : '?') + 'fileOriName=' + encodeURIComponent(a.name || '附件');
    }
    try {
      var noDl = W.ATTACH__NO_DOWNLOAD_PATH;
      var allowEl = byId('allowDownloadAttachment');
      var allow = allowEl ? String(allowEl.value || '0') : '0';
      if (noDl && String(noDl).length > 0 && allow === '0') u = u.replace('/ueditorupload/read', String(noDl));
    } catch (e) { }
    return u;
  }

  function previewAttach(a) {
    var url = attReadUrl(a);
    if (!url) { showToast('附件地址缺失'); return; }
    log('新前端 打开附件');
    // 同窗口导航：read 接口返回 302 + Content-Disposition，由 App 的 DownloadListener 接管下载
    try {
      W.location.href = url;
    } catch (e) {
      var form = DOC.createElement('form');
      form.method = 'POST';
      form.action = url;
      form.style.display = 'none';
      form.target = '';
      DOC.body.appendChild(form);
      try { form.submit(); } catch (e2) { showToast('无法打开附件'); }
      setTimeout(function () { if (form.parentNode) form.parentNode.removeChild(form); }, 30000);
    }
  }

  /* ---------------- 附件条渲染 ---------------- */
  function renderAtts(r) {
    if (!r.ui || !r.ui.atts) return;
    var box = r.ui.atts;
    var list = r.att || [];
    if (!list.length) { box.hidden = true; box.innerHTML = ''; return; }
    box.hidden = false;
    var html = '<div class="dnd-atts-title">附件</div>';
    list.forEach(function (a, i) {
      html += '<div class="dnd-attach' + (a.uploading ? ' is-up' : '') + '" data-i="' + i + '">' +
        '<span class="dnd-attach-ico">' + (a.uploading ? '↑' : '📎') + '</span>' +
        '<span class="dnd-attach-info"><b>' + esc(a.name) + '</b><i>' +
        (a.uploading ? '上传中…' : esc(String(a.type || 'file').toUpperCase() + (a.size ? ' · ' + a.size : ''))) +
        '</i></span>' +
        (a.uploading ? '' : '<span class="dnd-attach-del" data-del="' + i + '">×</span>') +
        '</div>';
    });
    box.innerHTML = html;
  }

  /* ---------------- 图片插入 ---------------- */
  function insertHTML(r, html) {
    var body = r.ui.body;
    if (!body) return;
    body.focus();
    try {
      if (r.ui.range) {
        var sel = W.getSelection();
        sel.removeAllRanges();
        sel.addRange(r.ui.range);
      }
    } catch (e) { }
    try { DOC.execCommand('insertHTML', false, html); } catch (e) {
      body.insertAdjacentHTML('beforeend', html);
    }
    r.ui.range = null;
    syncEssay(r);
    editorCount(r);
    paintDone(r);
    updateProgress();
  }

  /**
   * 插入一个 DOM 节点到编辑区光标处（用 Range API，不依赖 execCommand，
   * 从系统文件选择器返回后 execCommand 有可能静默失效）。
   * noFocus=true 时不抢焦点（选完图片/文件返回后不重新唤起键盘）。
   */
  function insertNode(r, node, noFocus) {
    var body = r.ui.body;
    if (!body) return false;
    var sel = W.getSelection ? W.getSelection() : null;
    var range = null;
    try {
      if (!noFocus) body.focus();
      if (r.ui.range && body.contains(r.ui.range.startContainer)) range = r.ui.range;
      if (!range) {
        range = DOC.createRange();
        range.selectNodeContents(body);
        range.collapse(false);
      }
      var lastNode = (node.nodeType === 11) ? node.lastChild : node;
      range.deleteContents();
      range.insertNode(node);
      if (lastNode && !noFocus) {
        var after = DOC.createRange();
        after.setStartAfter(lastNode);
        after.collapse(true);
        if (sel) { sel.removeAllRanges(); sel.addRange(after); }
      }
      r.ui.range = null;
      return true;
    } catch (e) {
      log('新前端 插入异常 ' + e);
      try { body.appendChild(node); return true; } catch (e2) { return false; }
    }
  }

  function insertImage(r, url) {
    if (!url) return false;
    var img = DOC.createElement('img');
    img.src = url;
    img.setAttribute('data-dnd-img', '1');
    img.onerror = function () { showUp(r, '图片已上传但显示失败（服务器拒绝预览），不影响提交', 'err'); };
    img.onload = function () {
      try { img.scrollIntoView({ block: 'nearest' }); } catch (e) { }
    };
    var p = DOC.createElement('p');
    p.appendChild(DOC.createElement('br'));
    var frag = DOC.createDocumentFragment();
    frag.appendChild(img);
    frag.appendChild(p);
    var ok = insertNode(r, frag, true);
    syncEssay(r);
    editorCount(r);
    paintDone(r);
    updateProgress();
    return ok;
  }

  /* ---------------- 工具条（在编辑区内部展开，不用固定弹层） ---------------- */
  var TOOL_CMD = {
    ol: 'insertOrderedList', strike: 'strikeThrough', clear: 'removeFormat',
    left: 'justifyLeft', center: 'justifyCenter', right: 'justifyRight',
    undo: 'undo', redo: 'redo'
  };

  /** 颜色选中环：记住最近一次选的色，重开工具条时仍能看出当前选的是哪个（M85）。 */
  function markToolColor(hex) {
    if (S) S.toolColor = hex || '';
    var row = byId('dnd-toolsrow');
    if (!row) return;
    qsa('.dnd-color', row).forEach(function (b) {
      b.classList.toggle('is-sel', !!hex && b.getAttribute('data-color') === hex);
    });
  }

  /**
   * 工具条「随键盘上移/回落」的动画参数：时长取系统键盘动画时长、曲线用 easeOutCubic 的近似，
   * 和 smoothScrollTo 的答题框让位滚动完全一致，这样两者不会各动各的（M85）。
   */
  function setToolsTransition(dur) {
    var row = byId('dnd-toolsrow');
    if (!row) return;
    var d = Math.round(Number(dur) || 0);
    if (!d) d = ANIM;
    d = Math.max(160, Math.min(600, d));
    row.style.transition = 'opacity ' + TAP + 'ms ease, transform ' + d + 'ms ' + EASE_CSS;
  }

  function closeTools() {
    var row = byId('dnd-toolsrow');
    if (!row) return;
    var wasOpen = !row.hidden && row.classList.contains('is-open');
    row.classList.remove('is-open');
    var r = S && S.toolsFor;
    if (r && r.ui && r.ui.body) saveRange(r);
    if (S) { S.toolsFor = null; S.toolsPanelH = 0; }
    // 键盘已经收起时主动让网页失焦：否则布局收起后系统可能又把键盘唤起（M83）
    if (S && !S.ime) {
      try { if (DOC.activeElement && DOC.activeElement.blur) DOC.activeElement.blur(); } catch (e) { }
    }
    setTimeout(function () {
      if (!row.classList.contains('is-open')) row.hidden = true;
    }, ANIM_AFTER);
    // 关工具条时答题框要滑回键盘正上方（M85）：和工具条收起同一帧、同一时长开始，
    // 所以看起来是「一起回落」，而不是工具条没了、答题框还停在半空。
    if (wasOpen && S && S.ime > 0) {
      var dur = Math.max(160, Math.min(600, S.imeAnimDur || ANIM));
      setToolsTransition(dur);
      try { D.ensureCaretVisible(S.ime, true, dur); } catch (e) { }
    }
    invalidateTops();
  }

  /**
   * 工具条改为「键盘上方的悬浮条」（M84）：不再插入编辑区内部撑高布局，
   * 所以不会把答题框挤到键盘下面；位置随 `--dnd-ime` 跟随键盘，答题框滚到工具条上方。
   * M85：整条上移改用 transform 平移（不再改 bottom 触发布局），色块不再随重排抖动。
   */
  function openTools(r) {
    var row = byId('dnd-toolsrow');
    var appRoot = byId('dnd-app');
    if (!row || !appRoot || !r || !r.ui || !r.ui.body) return;
    if (S.toolsFor === r && !row.hidden) { closeTools(); return; }
    saveRange(r);
    S.toolsFor = r;
    if (row.parentNode !== appRoot) appRoot.appendChild(row);
    row.hidden = false;
    var maxPan = Math.round((W.innerHeight || 640) * 0.42);
    row.style.maxHeight = Math.max(170, Math.min(330, maxPan)) + 'px';
    try { S.toolsPanelH = (row.scrollHeight || 0) + 12; } catch (e) { S.toolsPanelH = 220; }
    var dur = Math.max(160, Math.min(600, S.imeAnimDur || ANIM));
    setToolsTransition(dur);      // 上移动画与页面滚动同速（M85）
    markToolColor(S.toolColor);   // 恢复颜色选中环
    // 与键盘动画同时展开：聚焦编辑区触发键盘，同一帧开始工具条动画
    try {
      if (r.ui.body && DOC.activeElement !== r.ui.body) r.ui.body.focus();
    } catch (e) { }
    W.requestAnimationFrame(function () { row.classList.add('is-open'); });
    // 键盘本来就开着时（没有 IME 动画事件）：工具条上移和答题框让位同一帧开始，速度一致
    if (S.ime > 0) {
      try { D.ensureCaretVisible(S.ime, true, dur); } catch (e) { }
    }
    setTimeout(function () {
      if (S) {
        try { S.toolsPanelH = byId('dnd-toolsrow').getBoundingClientRect().height + 12; } catch (e) { }
      }
    }, ANIM_AFTER);
    invalidateTops();
  }

  function restoreSelection(r) {
    if (!r || !r.ui || !r.ui.body) return;
    try {
      r.ui.body.focus();
      if (r.ui.range) {
        var sel = W.getSelection();
        sel.removeAllRanges();
        sel.addRange(r.ui.range);
      }
    } catch (e) { }
  }

  function applyFontDelta(r, delta) {
    var body = r.ui.body;
    var sel = W.getSelection ? W.getSelection() : null;
    if (!sel || !sel.rangeCount || !body) return;
    var rg = sel.getRangeAt(0);
    if (rg.collapsed) { showUp(r, '先选中要调整的文字', 'err'); setTimeout(function () { showUp(r, '', ''); }, 1600); return; }
    var span = DOC.createElement('span');
    span.style.fontSize = delta > 0 ? '19px' : '13px';
    try {
      var frag = rg.extractContents();
      span.appendChild(frag);
      rg.insertNode(span);
      sel.removeAllRanges();
      var after = DOC.createRange();
      after.selectNodeContents(span);
      after.collapse(false);
      sel.addRange(after);
    } catch (e) { log('新前端 字号异常 ' + e); }
  }

  function insertTable(r) {
    var rows = '';
    for (var i = 0; i < 3; i++) {
      rows += '<tr>';
      for (var j = 0; j < 3; j++) {
        rows += '<td style="border:1px solid #c9cfd8;padding:6px 8px;min-width:56px"><br></td>';
      }
      rows += '</tr>';
    }
    var html = '<table style="border-collapse:collapse;width:100%;margin:8px 0"><tbody>' + rows + '</tbody></table><p><br></p>';
    try { DOC.execCommand('insertHTML', false, html); } catch (e) {
      var d = DOC.createElement('div');
      d.innerHTML = html;
      insertNode(r, d);
    }
  }

  function applyTool(kind, val) {
    var r = S && S.toolsFor;
    if (!r || !r.ui || !r.ui.body) return;
    restoreSelection(r);
    try {
      if (TOOL_CMD[kind]) {
        DOC.execCommand(TOOL_CMD[kind], false, null);
      } else if (kind === 'smaller') {
        applyFontDelta(r, -2);
      } else if (kind === 'bigger') {
        applyFontDelta(r, 2);
      } else if (kind === 'table') {
        insertTable(r);
      } else if (kind === 'color') {
        DOC.execCommand('styleWithCSS', false, true);
        DOC.execCommand('foreColor', false, val);
      }
    } catch (e) { log('新前端 工具异常 ' + e); }
    saveRange(r);           // 命令执行后更新选区，便于连续使用
    syncEssay(r);
    editorCount(r);
    paintDone(r);
    updateProgress();
  }

  /* ---------------- 全部题号：吸顶条原位向下展开（单行 ↔ 多行，不用弹层） ---------------- */
  function navExpanded() {
    var st = byId('dnd-sticky');
    return !!(st && st.classList.contains('is-navopen'));
  }

  /**
   * 多行题号的布局（M90）：展开后是**绝对定位的悬浮面板**，不参与页面布局，所以不会把下面的
   * 题目卡片往下挤；面板 top 贴着「进度行底部」，max-height 按屏幕剩余高度算（vh 在本 WebView 里解析为 0，
   * 必须算成 px 写内联）。
   * 展开时**同一帧**就把当前题滚到面板中部：以前是等 280ms 动画结束再滚，会先显示第 1 题那一片、
   * 然后「跳一下」到当前题（M90 用户反馈，如 108 题先显示 1~100 再跳 10~108）。
   */
  function applyNavLayout(open) {
    var nav = byId('dnd-nav');
    if (!nav) return null;
    var st = byId('dnd-sticky');
    var geo = null;
    // 内联兜底：即使外部样式表某条规则失效，也能真正展开/收起。
    if (open) {
      var stR = st ? st.getBoundingClientRect() : { top: 0 };
      var prog = byId('dnd-progress');
      var prR = prog ? prog.getBoundingClientRect() : null;
      var topPx = prR ? Math.max(0, Math.round(prR.bottom - stR.top)) : 37;
      var avail = Math.round((W.innerHeight || 640) - stR.top - topPx - 10);
      var maxH = Math.round((W.innerHeight || 640) * 0.55);
      if (avail < maxH) maxH = avail;
      if (maxH < 160) maxH = 160;
      S.navScrollLeft = nav.scrollLeft || 0;
      nav.style.display = 'flex';
      nav.style.flexWrap = 'wrap';
      nav.style.overflowX = 'hidden';
      nav.style.overflowY = 'auto';
      nav.style.top = topPx + 'px';
      nav.style.maxHeight = maxH + 'px';
      // 同帧定位：先强制一次布局，再按「最终面板高度」把当前题放到中部，首帧就不会闪出第 1 题。
      // 注意 scrollTop 要按**展开后的最终高度**钳制：展开过程中 clientHeight 还在动画、按它钳制的话
      // 面板长高后浏览器会把 scrollTop 再压回去 = 又跳一下（M90）。
      try {
        void nav.offsetHeight;
        var r0 = S && S.recs ? S.recs[S.active] : null;
        var chip0 = r0 && r0.ui && r0.ui.nav;
        if (chip0) {
          var cr0 = chip0.getBoundingClientRect();
          var nr0 = nav.getBoundingClientRect();
          var want = nav.scrollTop + (cr0.top - nr0.top) - Math.max(0, (maxH - cr0.height) / 2);
          var maxTop = Math.max(0, (nav.scrollHeight || 0) - maxH);
          nav.scrollTop = Math.max(0, Math.min(maxTop, Math.round(want)));
        } else {
          nav.scrollTop = 0;
        }
        // M94：把「一行高度 / 当前题所在行中心」量出来，供展开动画按行滑动用
        var gcs = W.getComputedStyle(nav);
        var gPadT = parseFloat(gcs.paddingTop) || 0;
        var gPadB = parseFloat(gcs.paddingBottom) || 0;
        var gBd = (parseFloat(gcs.borderTopWidth) || 0) + (parseFloat(gcs.borderBottomWidth) || 0);
        var gChipH = chip0 ? chip0.offsetHeight : 30;
        var gRowTop = chip0 ? chip0.offsetTop : 0;
        geo = {
          finalH: maxH,
          finalScroll: nav.scrollTop,
          rowTop: gRowTop,
          chipH: gChipH,
          rowCenter: gRowTop + gChipH / 2,
          oneRowH: Math.round(gPadT + gChipH + gPadB + gBd)
        };
      } catch (e) { }
    } else {
      nav.style.display = '';
      nav.style.flexWrap = '';
      nav.style.overflowX = '';
      nav.style.overflowY = '';
      nav.style.maxHeight = '';
      nav.style.top = '';
      try { nav.scrollTop = 0; } catch (e) { }
      // 收起时把横向位置直接拉回当前题（不能走 scroll-behavior:smooth，否则会看到
      // 从第 1 题滑到当前题的动画）
      centerNavInstant(S.active);
    }
    var btn = byId('dnd-nav-open');
    if (btn) btn.classList.toggle('is-on', !!open);
    // 同步 measureTops() 会在动画第一帧强制整页重排（几十道题的大页面真机上就是「卡一下」），
    // 改成延后合并测量（M87）：位置缓存晚一点再更新，动画本身不受影响。
    invalidateTops();
    return geo;
  }

  /**
   * 单行题号条按「一页 10 个」对齐（M94，按用户演示）：当前题所在的那一整页显示在屏幕里，
   * 页内高亮移动时**不横向滑动**；只有当前题跨过 10 的边界时才翻到下一页（11~20…）。
   * 返回目标 scrollLeft（找不到元素时返回 -1）。
   */
  function navPageLeft(idx) {
    var nav = byId('dnd-nav');
    if (!nav || !S || !S.recs || !S.recs.length) return -1;
    var pageStart = Math.floor(Math.max(0, idx | 0) / 10) * 10;
    var rec = S.recs[Math.min(pageStart, S.recs.length - 1)];
    var chip = rec && rec.ui && rec.ui.nav;
    if (!chip) return -1;
    try {
      var cr = chip.getBoundingClientRect();
      var nr = nav.getBoundingClientRect();
      var left = nav.scrollLeft + (cr.left - nr.left);
      var maxLeft = Math.max(0, (nav.scrollWidth || 0) - nav.clientWidth);
      return Math.max(0, Math.min(maxLeft, Math.round(left)));
    } catch (e) { return -1; }
  }

  /** 立即把横向题号条对齐到指定题所在的那一页（无动画）。 */
  function centerNavInstant(idx) {
    var nav = byId('dnd-nav');
    if (!nav) return;
    cancelNavScroll();
    var left = navPageLeft(idx);
    if (left < 0) return;
    try {
      var old = nav.style.scrollBehavior;
      nav.style.scrollBehavior = 'auto';
      nav.scrollLeft = left;
      if (old) nav.style.scrollBehavior = old; else nav.style.scrollBehavior = '';
    } catch (e) { }
  }

  /**
   * 单行/多行题号框统一尺寸（M94）：按收起态容器量一次，把宽度写成内联 px。
   * 两个状态共用同一组宽度 → 切换时题框大小完全一致、不闪；一行正好 10 个。
   */
  function applyNavItemWidth() {
    var nav = byId('dnd-nav');
    if (!nav || !S || !S.recs || !S.recs.length) return;
    if (navExpanded()) return;                 // 展开态不量（容器宽度不同）
    try {
      var gap = 6;
      var w = Math.floor((nav.clientWidth - gap * 9) / 10);
      if (!(w > 12)) return;
      S.navItemW = w;
      qsa('.dnd-nav-item', nav).forEach(function (el) {
        el.style.width = w + 'px';
        el.style.flex = '0 0 ' + w + 'px';
      });
      updateNavTailPad(nav, w, gap);
    } catch (e) { }
  }

  /**
   * 单行横向滚动区尾部补位（M95，用户要求）：最后不满 10 个的那一页也要能**左对齐**滚到。
   * 例如共 18 题：第一页 1~10、第二页 11~18；没有补位时滚到底只能显示 9~18（跨页）。
   */
  function updateNavTailPad(nav, w, gap) {
    var old = nav.querySelector('.dnd-nav-pad');
    var n = S && S.recs ? S.recs.length : 0;
    var rem = n % 10;
    var need = rem === 0 ? 0 : Math.round((10 - rem) * (w + gap));
    if (need <= 0) {
      if (old && old.parentNode) old.parentNode.removeChild(old);
      return;
    }
    var pad = old;
    if (!pad) {
      pad = DOC.createElement('div');
      pad.className = 'dnd-nav-pad';
      pad.setAttribute('aria-hidden', 'true');
      nav.appendChild(pad);
    }
    pad.style.width = need + 'px';
    pad.style.flex = '0 0 ' + need + 'px';
  }

  var navCollapseTimer = 0;
  var navAnimRAF = 0;

  function cancelNavAnim() {
    if (navAnimRAF) {
      try { W.cancelAnimationFrame(navAnimRAF); } catch (e) { }
      navAnimRAF = 0;
    }
  }

  /**
   * 展开/收起动画的核心（M94，按用户演示文件）：
   * 面板高度从「一行」长到最终高度，同时**当前题所在行始终摆在面板正中**——
   * 于是面板长高时当前行跟着往下滑，它上面的行（或下面的行）从边缘一层层露出来，
   * 而不是整块面板一起出现/消失。收起时反向缩回一行。
   *
   * 注意：不能用 CSS transition 驱动 max-height（和吸顶层合成、以及内联 maxHeight 同帧写入会互相打架，
   * 之前就是这样丢掉了展开动画），这里统一用 rAF 逐帧写 maxHeight + scrollTop，速度/缓动和别的动画一致。
   */
  function paintNavHeight(nav, h, rowCenter) {
    nav.style.maxHeight = Math.round(h) + 'px';
    try {
      void nav.offsetHeight;
      var maxS = Math.max(0, (nav.scrollHeight || 0) - nav.clientHeight);
      var want = Math.round(rowCenter - nav.clientHeight / 2);
      nav.scrollTop = Math.max(0, Math.min(maxS, want));
    } catch (e) { }
  }

  function animateNavHeight(nav, fromH, toH, rowCenter, done) {
    if (!nav) { if (done) done(); return; }
    cancelNavAnim();
    nav.style.transition = 'none';
    if (!(fromH > 0)) fromH = toH;
    paintNavHeight(nav, fromH, rowCenter);
    var t0 = 0;
    function step(t) {
      if (!t0) t0 = t;
      var p = Math.min(1, (t - t0) / ANIM);
      var e = 1 - Math.pow(1 - p, 3);
      paintNavHeight(nav, fromH + (toH - fromH) * e, rowCenter);
      if (p < 1) {
        navAnimRAF = W.requestAnimationFrame(step);
      } else {
        navAnimRAF = 0;
        nav.style.transition = '';
        if (done) done();
      }
    }
    navAnimRAF = W.requestAnimationFrame(step);
  }

  /**
   * 展开/收起多行题号（M90 起是**悬浮面板**：绝对定位、不参与布局，不挤压下面的题目卡片）。
   * 展开：加类名 → applyNavLayout 定位/定高，再用 animateNavHeight 从「一行」长开（M94）；
   * 收起：反向缩回一行后再撤展开样式；instant=true 用于「跳题/提交」这类要立刻拿到最终布局的场景。
   */
  function setNavExpanded(open, instant) {
    var st = byId('dnd-sticky');
    if (!st) return;
    clearTimeout(navCollapseTimer);
    var nav = byId('dnd-nav');
    if (open) {
      // 悬浮面板出现/消失不参与布局（M90），这里再把吸顶条当前高度钉住，双保险避免内容位移
      if (!navExpanded()) st.style.minHeight = Math.round(st.getBoundingClientRect().height) + 'px';
      st.classList.add('is-navopen');
      var geo = applyNavLayout(true);          // 面板位置/宽度/最终高度 + 当前行几何
      if (geo && nav) {
        animateNavHeight(nav, geo.oneRowH, geo.finalH, geo.rowCenter, function () {
          try {
            nav.style.maxHeight = geo.finalH + 'px';
            nav.scrollTop = geo.finalScroll;
          } catch (e2) { }
          invalidateTops();
        });
      }
      navCollapseTimer = setTimeout(function () { measureTops(); }, ANIM_AFTER);
      return;
    }
    if (!st.classList.contains('is-navopen')) { st.style.minHeight = ''; return; }
    if (instant || !nav) {
      cancelNavAnim();
      st.classList.remove('is-navopen');
      st.style.minHeight = '';
      applyNavLayout(false);
      return;
    }
    // 逆向下滑：从当前高度缩回「一行」，当前题所在行保持在面板正中
    var geo2 = navGeometryOpen(nav);
    animateNavHeight(nav, geo2 ? geo2.curH : 0, geo2 ? geo2.oneRowH : 40, geo2 ? geo2.rowCenter : 0, function () {
      st.classList.remove('is-navopen');
      st.style.minHeight = '';
      applyNavLayout(false);
    });
  }

  /** 展开态量当前行几何（收起动画用）。 */
  function navGeometryOpen(nav) {
    try {
      var cs = W.getComputedStyle(nav);
      var padT = parseFloat(cs.paddingTop) || 0;
      var padB = parseFloat(cs.paddingBottom) || 0;
      var bd = (parseFloat(cs.borderTopWidth) || 0) + (parseFloat(cs.borderBottomWidth) || 0);
      var r = S && S.recs ? S.recs[S.active] : null;
      var chip = r && r.ui && r.ui.nav;
      var rowTop = chip ? chip.offsetTop : 0;
      var chipH = chip ? chip.offsetHeight : 30;
      return {
        curH: Math.round(nav.getBoundingClientRect().height),
        oneRowH: Math.round(padT + chipH + padB + bd),
        rowCenter: rowTop + chipH / 2
      };
    } catch (e) { return null; }
  }

  function toggleNavExpand() {
    setNavExpanded(!navExpanded());
  }

  /* ---------------- 题目跳转（带缓动动画） ---------------- */
  function pageY(el) {
    var y = W.scrollY || DOC.documentElement.scrollTop || 0;
    return el.getBoundingClientRect().top + y;
  }

  function maxScrollY() {
    var h = Math.max(
      DOC.documentElement ? DOC.documentElement.scrollHeight : 0,
      DOC.body ? DOC.body.scrollHeight : 0
    );
    return Math.max(0, h - W.innerHeight);
  }

  function cancelScrollAnim() {
    if (S && S.scrollRAF) {
      try { W.cancelAnimationFrame(S.scrollRAF); } catch (e) { }
      S.scrollRAF = 0;
    }
  }

  function smoothScrollTo(target, dur) {
    cancelScrollAnim();
    var start = W.scrollY || DOC.documentElement.scrollTop || 0;
    var dist = target - start;
    if (Math.abs(dist) < 4) { try { W.scrollTo(0, target); } catch (e) { } return; }
    var t0 = 0;
    function step(t) {
      if (!t0) t0 = t;
      var p = Math.min(1, (t - t0) / dur);
      var e = 1 - Math.pow(1 - p, 3);
      try { W.scrollTo(0, Math.round(start + dist * e)); } catch (err) { }
      if (p < 1) {
        S.scrollRAF = W.requestAnimationFrame(step);
      } else {
        S.scrollRAF = 0;
        measureTops();
      }
    }
    S.scrollRAF = W.requestAnimationFrame(step);
  }

  /**
   * 题卡落点（M86/M87）：
   * mode 缺省 = 卡片顶端贴到吸顶条下方（从题干开始读，题号跳转/提交补答用）；
   * mode='next' = 把卡片放到**屏幕偏上**的位置（可见高度约上 10% 处）——选择题答完自动换下一题用，
   *   比正中再高一点，读完正好接着看下一题；卡片比可见区还高时退回顶部对齐，否则题干会被切掉。
   */
  function cardScrollTarget(card, mode) {
    var stickyH = spyState.sticky || 84;
    var gap = 8;
    var y = pageY(card);
    var target = y - stickyH - gap;
    if (mode === 'next') {
      var visH = W.innerHeight - stickyH;
      var cardH = card.getBoundingClientRect().height;
      var topGap = Math.round(visH * 0.10);
      if (topGap < 10) topGap = 10;
      if (cardH > visH - topGap - gap) topGap = gap;    // 超高卡片：贴顶，别把题干切掉
      target = y - stickyH - topGap;
    }
    return Math.min(maxScrollY(), Math.max(0, target));
  }

  /**
   * 跳到指定题。animate=false 时即时定位（用于首屏/内部校准）。
   * keepNav=true 时保持题号条展开（提交弹层的「去补答」用它：跳完还能接着点别的题号）。
   * mode='next' 时用「偏上」落点（选择题答完自动换下一题，M87）。
   * 定位后 520ms 内锁住滚动监听，避免过渡过程中高亮闪到前后题。
   */
  function jumpTo(idx, animate, keepNav, mode) {
    var card = byId('dnd-q-' + idx);
    if (!card) return;
    // M94：点题号跳转时面板也走「逆向下滑」动画（面板绝对定位、不占布局，和页面滚动可同时进行）
    if (!keepNav && navExpanded()) setNavExpanded(false);
    var target = cardScrollTarget(card, mode);
    S.jumpLock = Date.now() + 520;
    S.active = idx;
    paintActive();
    centerNav(idx);
    if (animate === false) {
      try { W.scrollTo(0, target); } catch (e) { }
      measureTops();
    } else {
      smoothScrollTo(target, ANIM);
    }
    setTimeout(function () {
      measureTops();
      S.active = idx;
      paintActive();
      centerNav(idx);
    }, 360);
  }

  /* ---------------- 事件绑定 ---------------- */
  /**
   * 页面自己的选项选中态：单选/判断看 `.num_option.check_answer`，多选看 `.num_option_dx.check_answer_dx`（M88）。
   * 两类节点都找不到时返回 null——这时不做兜底，免得多点一次把状态又翻转回去。
   */
  function pageOptOn(opt) {
    try {
      var el = opt && opt.el;
      if (!el || !el.querySelector) return null;
      var dx = el.querySelector('.num_option_dx');
      if (dx) return dx.classList.contains('check_answer_dx');
      var n = el.querySelector('.num_option');
      if (n) return n.classList.contains('check_answer');
    } catch (e) { }
    return null;
  }

  function bindChoice(r) {
    Object.keys(r.ui.opts || {}).forEach(function (k) {
      var btn = r.ui.opts[k];
      var opt = r.options[parseInt(k, 10)];
      btn.addEventListener('click', function () {
        var beforeDone = recAnswered(r);   // 点之前答没答：用来区分「作答」和「取消选择」
        var beforeOn = pageOptOn(opt);
        try {
          // 直接点页面原来的选项节点：页面自己绑的 onclick（单选/多选/判断逻辑不同）原样执行
          if (opt.el && opt.el.click) opt.el.click();
          else if (typeof W.addChoice === 'function') W.addChoice(opt.el);
          else {
            var cur = choiceSelected(r), val = '';
            if (r.typeCode === 3) val = cur[k] ? '' : opt.data;
            else {
              cur[k] ? delete cur[k] : (r.typeCode === 1 ? (cur[k] = true) : (cur = {}, cur[k] = true));
              Object.keys(cur).forEach(function (i) { val += r.options[parseInt(i, 10)].data; });
            }
            if (r.answerInput) r.answerInput.value = val;
          }
        } catch (e) { log('新前端 选项点击异常 ' + e); }
        // 页面 div 自带 onclick 没生效时（选项事件可能绑在字母节点/委托上）：按题型直接调页面函数补一次。
        // 只有「点击前后页面选中态完全没变」才补，避免把已经点上的又取消掉（M88：多选题没选中效果）。
        if (beforeOn !== null && pageOptOn(opt) === beforeOn) {
          try {
            if (r.typeCode === 1 && typeof W.addMultipleChoice === 'function') W.addMultipleChoice(opt.el);
            else if (typeof W.addChoice === 'function') W.addChoice(opt.el);
          } catch (e2) { log('新前端 选项兜底异常 ' + e2); }
        }
        paintChoice(r);
        paintDone(r, undefined);
        updateProgress();
        // 选择题作答后自动换题（M87）：把**下一题**滑到屏幕偏上位置，读完正好接着答下一题。
        // 只在「这一下把题答上了」时触发——取消选项、本来已答只是换选项都不动；
        // 多选题不触发（要连着点好几下，提前动了就没法多选）。
        var afterDone = recAnswered(r);
        if (!beforeDone && afterDone && r.typeCode !== 1) {
          var nx = r.idx + 1;
          if (nx < S.recs.length) setTimeout(function () { if (S) jumpTo(nx, true, false, 'next'); }, 100);
        }
      });
    });
  }

  function bindEssay(r) {
    var body = r.ui.body, ed = r.ui.ed;
    if (!body) return;
    var timer = 0;
    body.addEventListener('input', function () {
      editorCount(r);
      clearTimeout(timer);
      timer = setTimeout(function () {
        syncEssay(r);
        paintDone(r);
        updateProgress();
        invalidateTops();
      }, SYNC_DELAY);
    });
    body.addEventListener('blur', function () {
      if (ed) ed.classList.remove('is-focus');
      clearTimeout(timer);
      syncEssay(r);
      paintDone(r);
      updateProgress();
    });
    body.addEventListener('focus', function () {
      if (ed) ed.classList.add('is-focus');
      followCaretOnFocus(body);   // 键盘已经开着时切到这块编辑区，也要滚到键盘上方（M86）
    });
    body.addEventListener('paste', function (ev) {
      try {
        var t = (ev.clipboardData || W.clipboardData).getData('text/plain');
        ev.preventDefault();
        DOC.execCommand('insertText', false, t);
      } catch (e) { }
    });
    var bar = r.ui.bar;
    if (bar) {
      qsa('button', bar).forEach(function (btn) {
        btn.addEventListener('mousedown', function (ev) { ev.preventDefault(); });
        btn.addEventListener('pointerdown', function (ev) { ev.preventDefault(); });   // 不抢编辑区焦点（键盘不闪）
        btn.addEventListener('click', function (ev) {
          ev.preventDefault();
          var cmd = btn.getAttribute('data-cmd');
          var act = btn.getAttribute('data-act');
          if (cmd) {
            try { body.focus(); DOC.execCommand(cmd, false, null); } catch (e) { }
            syncEssay(r);
            editorCount(r);
            paintDone(r);
            updateProgress();
          } else if (act === 'image') {
            saveRange(r);
            pickImage(r);
          } else if (act === 'file') {
            saveRange(r);
            pickFile(r);
          } else if (act === 'more') {
            openTools(r);
          }
        });
      });
    }
    if (r.ui.atts) {
      r.ui.atts.addEventListener('click', function (ev) {
        var del = ev.target.closest ? ev.target.closest('[data-del]') : null;
        if (del) {
          ev.preventDefault();
          var i = parseInt(del.getAttribute('data-del'), 10);
          if (r.att && r.att[i]) {
            r.att.splice(i, 1);
            renderAtts(r);
            syncEssay(r);
            editorCount(r);
            paintDone(r);
            updateProgress();
          }
          return;
        }
        var chip = ev.target.closest ? ev.target.closest('.dnd-attach') : null;
        if (chip) {
          ev.preventDefault();
          var idx = parseInt(chip.getAttribute('data-i'), 10);
          var a = r.att && r.att[idx];
          if (a && !a.uploading) previewAttach(a);
        }
      });
    }
    // 初始字数
    editorCount(r);
  }

  function bindBlank(r) {
    (r.ui.inputs || []).forEach(function (b, i) {
      var timer = 0;
      b.input.addEventListener('input', function () {
        clearTimeout(timer);
        timer = setTimeout(function () {
          syncBlank(r, b);
          paintDone(r);
          updateProgress();
        }, BLANK_DELAY);
      });
      // 键盘已经开着时换到别的填空（焦点变了但没有 IME 动画事件）：主动滚到键盘上方（M86）
      b.input.addEventListener('focus', function () { followCaretOnFocus(b.input); });
    });
  }

  function bindNav() {
    var nav = byId('dnd-nav');
    if (nav) {
      nav.addEventListener('click', function (ev) {
        var t = ev.target.closest ? ev.target.closest('.dnd-nav-item') : null;
        if (!t) return;
        // 提交确认层开着时点题号：先收弹层再跳转（题号条在灰罩之上，所以点得到）
        var sh = byId('dnd-sheet');
        if (sh && !sh.hidden) hideSubmitUI();
        jumpTo(parseInt(t.getAttribute('data-q'), 10), true);
      });
    }
    // 「题号」按钮：touchstart + click 双绑定（WebView 里有时 click 会被手势/滚动吃掉），
    // 并用时间戳去重，保证一次点按只切换一次；进度文字也可点（更大的命中区）。
    var open = byId('dnd-nav-open');
    if (open) {
      var lastToggle = 0;
      var onToggle = function (ev) {
        if (ev && ev.preventDefault) ev.preventDefault();
        var now = Date.now();
        if (now - lastToggle < 350) return;
        lastToggle = now;
        toggleNavExpand();
      };
      try {
        open.addEventListener('touchstart', onToggle, { passive: false });
      } catch (e) { }
      open.addEventListener('click', onToggle);
      var prog = byId('dnd-prog');
      if (prog) prog.addEventListener('click', onToggle);
    }
  }

  /* ---------------- 滚动定位（缓存 offsetTop + rAF 节流） ---------------- */
  var spyState = { tops: null, heights: null, sticky: 84, rAF: 0, timer: 0 };

  function measureTops() {
    if (!S || !S.cards || !S.cards.length) return;
    var st = byId('dnd-sticky');
    spyState.sticky = st ? (st.offsetHeight || 84) : 84;
    var y = W.scrollY || DOC.documentElement.scrollTop || 0;
    var tops = new Array(S.cards.length);
    var heights = new Array(S.cards.length);
    for (var i = 0; i < S.cards.length; i++) {
      var r = S.cards[i].getBoundingClientRect();
      tops[i] = r.top + y;
      heights[i] = r.height;
    }
    spyState.tops = tops;
    spyState.heights = heights;
    spyState.docH = Math.max(
      DOC.documentElement ? DOC.documentElement.scrollHeight : 0,
      DOC.body ? DOC.body.scrollHeight : 0
    );
    try { DOC.documentElement.style.setProperty('--dnd-sticky-h', spyState.sticky + 'px'); } catch (e) { }
  }

  function invalidateTops() {
    if (spyState.timer) clearTimeout(spyState.timer);
    // 题号条展开/收起动画中不要插进来强行整页测量（几十道题的大页面真机上是明显掉帧），
    // 等动画走完再量（M88）。
    var delay = navExpanded() ? ANIM + 120 : 180;
    spyState.timer = setTimeout(function () { spyState.timer = 0; measureTops(); }, delay);
  }

  function findActive(y) {
    var tops = spyState.tops;
    if (!tops || !tops.length) return 0;
    // 跳转落位时卡片顶端 = 吸顶高 + 8（scroll-margin-top），阈值要略大于它，
    // 否则刚跳过去会被判成上一题（高亮先闪到前一题）
    var line = y + spyState.sticky + 16;
    var lo = 0, hi = tops.length - 1, ans = 0;
    while (lo <= hi) {
      var mid = (lo + hi) >> 1;
      if (tops[mid] <= line) { ans = mid; lo = mid + 1; } else { hi = mid - 1; }
    }
    // M86/M87：选择题答完自动换下一题时，卡片落位偏上，视口顶边只露出上一题的一小截；
    // 这时高亮要给占满屏幕的那一题，否则手指轻轻一划高亮就跑到上一题去。
    var hs = spyState.heights;
    var visibleH = W.innerHeight - spyState.sticky;
    if (hs && hs[ans] && ans < tops.length - 1) {
      var shiftedOut = tops[ans] < y + spyState.sticky - 4;             // 这一题已经从顶上滑出去
      var shown = tops[ans] + hs[ans] - (y + spyState.sticky);          // 还露出来多高
      if (shiftedOut && shown < visibleH * 0.35) ans++;
    }
    return ans;
  }

  function cancelNavScroll() {
    if (S && S.navRAF) {
      try { W.cancelAnimationFrame(S.navRAF); } catch (e) { }
      S.navRAF = 0;
    }
  }

  /**
   * 横向题号条翻到当前题所在那一页（M94）：页内高亮移动不滑动，跨页才翻页；
   * 和页面滚动用同一时长、同一缓动（M87），不再依赖 CSS scroll-behavior。
   */
  function centerNav(idx) {
    var nav = byId('dnd-nav');
    if (!nav) return;
    try {
      var left = navPageLeft(idx);
      if (left < 0) return;
      var start = nav.scrollLeft;
      var dist = left - start;
      if (Math.abs(dist) <= 2) return;
      cancelNavScroll();
      var t0 = 0;
      S.navRAF = W.requestAnimationFrame(function step(t) {
        if (!S) return;
        if (!t0) t0 = t;
        var p = Math.min(1, (t - t0) / ANIM);
        var e = 1 - Math.pow(1 - p, 3);
        try { nav.scrollLeft = Math.round(start + dist * e); } catch (e2) { }
        if (p < 1) S.navRAF = W.requestAnimationFrame(step);
        else S.navRAF = 0;
      });
    } catch (e) { }
  }

  function paintActive() {
    if (!S) return;
    S.recs.forEach(function (r) {
      if (r.ui && r.ui.nav) r.ui.nav.classList.toggle('is-active', r.idx === S.active);
    });
    if (S.navCells) {
      Object.keys(S.navCells).forEach(function (k) {
        S.navCells[k].classList.toggle('is-active', parseInt(k, 10) === S.active);
      });
    }
  }

  function spy() {
    if (!S || spyState.rAF) return;
    spyState.rAF = W.requestAnimationFrame(function () {
      spyState.rAF = 0;
      if (!S) return;
      // 题目跳转动画进行中：不要用滚动位置反推高亮，避免高亮闪到前后题
      if (S.jumpLock && Date.now() < S.jumpLock) return;
      // 多行题号展开时吸顶变高，滚动位置反推会算错当前题：保持当前高亮不动
      if (navExpanded()) return;
      var y = W.scrollY || DOC.documentElement.scrollTop || 0;
      var active = findActive(y);
      // 滚到底部时最后一题可能无法顶到吸顶层下：直接高亮最后一题
      if (spyState.docH && y + W.innerHeight >= spyState.docH - 4) active = S.cards.length - 1;
      if (active !== S.active) {
        S.active = active;
        paintActive();
        centerNav(active);
      }
    });
  }

  function bindScroll() {
    W.addEventListener('scroll', spy, { passive: true });
    W.addEventListener('resize', invalidateTops);
    // 用户自己滑动时中断题目跳转动画，避免和手指抢滚动；同时停掉键盘位置守护（否则会跟用户抢滚动）
    W.addEventListener('touchstart', function () {
      cancelScrollAnim();
      cancelNavScroll();
      if (S && S.imeWatch) { try { clearInterval(S.imeWatch); } catch (e0) { } if (S) S.imeWatch = 0; }
    }, { passive: true });
    W.addEventListener('wheel', function () { cancelScrollAnim(); cancelNavScroll(); }, { passive: true });
    if (W.ResizeObserver && S.app) {
      try {
        S.ro = new W.ResizeObserver(function () { invalidateTops(); });
        S.ro.observe(S.app);
      } catch (e) { }
    }
  }

  /* ---------------- 提交 / 保存 ---------------- */
  /** 收起软键盘：blur + 原生 InputMethodManager 兜底（个别 ROM 只 blur 收不掉键盘）。 */
  function hideKeyboardNow() {
    blurActiveElement();
    try { if (W.DndBridge && typeof W.DndBridge.hideKeyboard === 'function') W.DndBridge.hideKeyboard(); } catch (e) { }
  }

  /** 键盘是否还开着（JS 标记 + CSS 变量双保险）。 */
  function keyboardOpen() {
    if (S && S.ime > 0) return true;
    try {
      var v = String(W.getComputedStyle(DOC.documentElement).getPropertyValue('--dnd-ime') || '').trim();
      return parseFloat(v) > 0;
    } catch (e) { return false; }
  }

  /** 等键盘收干净再执行（键盘开着时提示框会被顶到展开的题号条上，用户反馈「提示被压缩」）。 */
  function afterKeyboardHidden(fn) {
    var tries = 0;
    (function tick() {
      if (!S) return;
      if (!keyboardOpen() || tries++ >= 9) {
        // 再等一小会儿让键盘滑出去：否则提示框会先从键盘后面露出一半
        setTimeout(function () { if (S) fn(); }, 120);
        return;
      }
      setTimeout(tick, 70);
    })();
  }

  /* ---------------- 提交 / 保存 ---------------- */
  /**
   * 收起提交确认弹层（网页版：全屏灰罩 + 底部确认面板）：
   * 面板下滑 + 灰罩淡出 + 多行题号上滑收起——三个动画同为 260ms，动画结束再真正隐藏。
   */
  function hideSubmitUI() {
    var s = byId('dnd-sheet');
    if (S) clearTimeout(S.sheetHideTimer);
    if (s && !s.hidden) {
      s.classList.remove('is-open');
      if (S) S.sheetHideTimer = setTimeout(function () {
        var s2 = byId('dnd-sheet');
        if (s2 && !s2.classList.contains('is-open')) s2.hidden = true;
        var st2 = byId('dnd-sticky');
        if (st2) st2.classList.remove('is-submitopen');
      }, ANIM_AFTER);
    } else {
      var st0 = byId('dnd-sticky');
      if (st0) st0.classList.remove('is-submitopen');
    }
    // 题号条上滑收起（与面板下滑同 260ms）
    if (navExpanded()) setNavExpanded(false);
  }

  /**
   * 显示提交确认弹层（网页版，最初的样式）：
   * 全屏灰罩淡入 + 面板上滑；有未答题时题号条**带动画**下滑展开（与面板同 260ms），
   * 并抬到灰罩之上（不被压暗、一次点击就能跳去补答）。
   */
  function openSheet() {
    var s = byId('dnd-sheet');
    if (!s || !S) return;
    clearTimeout(S.sheetHideTimer);
    var done = 0;
    S.recs.forEach(function (r) { if (recAnswered(r)) done++; });
    var unanswered = S.recs.length - done;
    var t = byId('dnd-sheet-text');
    if (t) {
      t.innerHTML = '已答 <b>' + done + '</b> 题，未答 <b>' + unanswered + '</b> 题。' +
        (unanswered > 0 ? '<br/>已展开全部题号，未答题可直接点题号去补答。' : '') +
        '<br/>提交后不能修改，确定现在提交吗？';
    }
    var st = byId('dnd-sticky');
    if (unanswered > 0) {
      if (st) st.classList.add('is-submitopen');
      setNavExpanded(true);      // 带动画展开（260ms，与面板上滑同步）
    }
    s.hidden = false;
    try { void s.offsetHeight; } catch (e) { }
    W.requestAnimationFrame(function () {
      var s2 = byId('dnd-sheet');
      if (s2 && !s2.hidden) s2.classList.add('is-open');
    });
  }

  /** 点「提交」：先收键盘，再弹全屏灰罩 + 确认面板（有未答题时自动展开多行题号）。 */
  function showSheet(show) {
    var s = byId('dnd-sheet');
    if (!s || !S) return;
    clearTimeout(S.sheetTimer);
    if (!show) { hideSubmitUI(); return; }
    hideKeyboardNow();
    if (keyboardOpen()) {
      S.sheetTimer = setTimeout(function () { afterKeyboardHidden(openSheet); }, 60);
    } else {
      openSheet();
    }
  }

  function pageHas(fn) { try { return typeof W[fn] === 'function'; } catch (e) { return false; } }

  /** 保存成功后把当前内容记为「已保存基线」：之后再退出就不会再弹「是否保存」。 */
  function markSaved() {
    try { if (S) S.snap = snapshot(); } catch (e) { }
  }

  function doSave() {
    flushAll();
    try {
      if (pageHas('saveWork')) { W.saveWork(); markSaved(); log('新前端 保存：调用页面 saveWork'); return true; }
      var a = DOC.querySelector('a[onclick*="saveWork"]');
      if (a) { a.click(); markSaved(); log('新前端 保存：点页面按钮'); return true; }
    } catch (e) { log('新前端 保存异常 ' + e); }
    return false;
  }

  function doSubmit() {
    flushAll();
    hideSubmitUI();
    if (navExpanded()) setNavExpanded(false, true);
    try {
      if (pageHas('submitValidate')) { W.submitValidate(); log('新前端 提交：调用页面 submitValidate'); return true; }
      var a = DOC.querySelector('a[onclick*="submitValidate"]');
      if (a) { a.click(); log('新前端 提交：点页面按钮'); return true; }
    } catch (e) { log('新前端 提交异常 ' + e); }
    return false;
  }

  function bindActions() {
    var save = byId('dnd-save');
    if (save) save.addEventListener('click', function () { doSave(); });
    var sub = byId('dnd-submit');
    if (sub) sub.addEventListener('click', function () { showSheet(true); });
    var ok = byId('dnd-sheet-ok');
    if (ok) ok.addEventListener('click', function () { doSubmit(); });
    var cancel = byId('dnd-sheet-cancel');
    if (cancel) cancel.addEventListener('click', function () { showSheet(false); });
    var mask = DOC.querySelector('#dnd-sheet .dnd-sheet-mask');
    if (mask) mask.addEventListener('click', function () { showSheet(false); });

    // 内联更多工具条（随编辑区展开）
    var toolsRow = byId('dnd-toolsrow');
    if (toolsRow) {
      toolsRow.addEventListener('mousedown', function (ev) { ev.preventDefault(); });
      toolsRow.addEventListener('pointerdown', function (ev) { ev.preventDefault(); });   // 不抢编辑区焦点
      toolsRow.addEventListener('click', function (ev) {
        var t = ev.target.closest ? ev.target.closest('[data-tool]') : null;
        if (t) { ev.preventDefault(); applyTool(t.getAttribute('data-tool')); return; }
        var c = ev.target.closest ? ev.target.closest('[data-color]') : null;
        if (c) {
          ev.preventDefault();
          applyTool('color', c.getAttribute('data-color'));
          markToolColor(c.getAttribute('data-color'));   // 选中环：避免「点了没反应」的错觉（M85）
          return;
        }
      });
    }
    // 点编辑区正文时收起工具条，给正文腾空间
    var appBox = byId('dnd-app');
    if (appBox) appBox.addEventListener('click', function (ev) {
      var row = byId('dnd-toolsrow');
      if (!row || row.hidden || !row.classList.contains('is-open')) return;
      if (ev.target.closest && (ev.target.closest('#dnd-toolsrow') || ev.target.closest('.dnd-edbar') || ev.target.closest('.dnd-edbody'))) return;
      closeTools();
    });

    // 不支持的题型：退回原页面
    var app = byId('dnd-app');
    if (app) app.addEventListener('click', function (ev) {
      var alt = ev.target.closest ? ev.target.closest('[data-act="original"]') : null;
      if (alt) {
        DOC.documentElement.classList.add('dnd-original');
        showOriginalBar(true);
      }
    });
  }

  function showOriginalBar(show) {
    var b = byId('dnd-exit-orig');
    if (!b && show) {
      b = DOC.createElement('div');
      b.id = 'dnd-exit-orig';
      b.className = 'dnd-origbar';
      b.textContent = '返回手机版界面';
      b.addEventListener('click', function () {
        DOC.documentElement.classList.remove('dnd-original');
        showOriginalBar(false);
      });
      DOC.body.appendChild(b);
    }
    if (b) b.hidden = !show;
  }

  /* ---------------- 构建 / 装配 ---------------- */
  function build(m) {
    S = {
      m: m, recs: m.all, cards: [], done: {}, active: 0, snap: '', ready: false,
      navCells: null, toolsFor: null, scrollRAF: 0, navRAF: 0, jumpLock: 0,
      toolsGrow: 0, toolsBaseH: 0, toolsPanelH: 0, navScrollLeft: 0, toolColor: '',
      sheetTimer: 0, sheetHideTimer: 0, caretAt: 0, caretFor: null
    };
    DOC.documentElement.classList.add('dnd-ps');
    var app = DOC.createElement('div');
    app.id = 'dnd-app';
    app.innerHTML = heroHTML(m) + stickyHTML(m) + listHTML(m) + sheetHTML() + toolsHTML() + fabHTML();
    DOC.body.appendChild(app);
    S.app = app;
    applyNavItemWidth();
    try { W.addEventListener('resize', applyNavItemWidth); } catch (e0) { }

    m.all.forEach(function (r) {
      r.ui.card = byId('dnd-q-' + r.idx);
      if (!r.ui.card) return;
      S.cards.push(r.ui.card);
      r.ui.nav = app.querySelector('.dnd-nav-item[data-q="' + r.idx + '"]');
      if (r.kind === 'choice') {
        r.ui.opts = {};
        qsa('.dnd-opt', r.ui.card).forEach(function (btn) {
          var oi = parseInt(btn.getAttribute('data-o'), 10);
          r.ui.opts[oi] = btn;
        });
        paintChoice(r);
        paintDone(r);
        bindChoice(r);
      } else if (r.kind === 'blank') {
        r.ui.inputs = [];
        qsa('.dnd-blank input', r.ui.card).forEach(function (inp, i) {
          var rec = r.blanks[i] || { editorId: '' };
          rec.input = inp;
          r.ui.inputs.push(rec);
        });
        paintDone(r);
        bindBlank(r);
      } else if (r.kind === 'essay') {
        r.ui.ed = qsa('.dnd-ed', r.ui.card)[0];
        r.ui.bar = qsa('.dnd-edbar', r.ui.card)[0];
        r.ui.body = qsa('.dnd-edbody', r.ui.card)[0];
        r.ui.cnt = qsa('[data-cnt]', r.ui.card)[0];
        r.ui.atts = qsa('.dnd-atts', r.ui.card)[0];
        r.ui.up = qsa('.dnd-up', r.ui.card)[0];
        bindEssay(r);
        paintDone(r);
      }
    });
    bindNav();
    bindScroll();
    bindActions();
    updateProgress();
    lazyImages(app);
    measureTops();
    syncStickyVar();
    spy();

    // 编辑完成状态变化后重算进度
    S.recs.forEach(function (r) {
      if (r.kind === 'choice') r.ui.card.classList.toggle('is-done', recAnswered(r));
    });
  }

  /** 题干/选项图片懒加载（软层渲染下减少首屏解码与绘制）。 */
  function lazyImages(root) {
    try {
      qsa('img', root).forEach(function (img) {
        if (!img.getAttribute('loading')) img.setAttribute('loading', 'lazy');
        if (!img.getAttribute('decoding')) img.setAttribute('decoding', 'async');
      });
    } catch (e) { }
  }

  function syncStickyVar() {
    try {
      var st = byId('dnd-sticky');
      if (st) DOC.documentElement.style.setProperty('--dnd-sticky-h', st.offsetHeight + 'px');
    } catch (e) { }
  }

  /* ---------------- 填充页面里已有的答案 ---------------- */
  function fillAnswers() {
    var t0 = Date.now();
    var pending = [];
    S.recs.forEach(function (r) {
      if (r.kind === 'essay') pending.push({ id: r.editorId, apply: function (html) { applyEssay(r, html); } });
      else if (r.kind === 'blank') r.blanks.forEach(function (b) { pending.push({ id: b.editorId, apply: function (html) { applyBlank(b, html); } }); });
    });
    function step() {
      var el = Date.now() - t0;
      // 编辑器实例迟迟建不出来（个别懒加载题型）时，给 0.8s 宽限后直接按 textarea 取值
      var ready = pending.every(function (p) { return !p.id || editorReady(p.id) || (el > 800 && !ue(p.id)); });
      if (!ready && el < READY_TIMEOUT) { setTimeout(step, 90); return; }
      pending.forEach(function (p) {
        if (!p.id) return;
        try { p.apply(readEditor(p.id)); } catch (e) { log('新前端 回填异常 ' + e); }
      });
      // 回到顶部
      try { W.scrollTo(0, 0); } catch (e) { }
      S.snap = snapshot();
      S.ready = true;
      measureTops();
      syncStickyVar();
      paintActive();
      log('新前端 就绪 题=' + S.recs.length + ' 用时=' + el + 'ms');
    }
    step();
  }

  function applyEssay(r, html) {
    if (!r.ui || !r.ui.body) return;
    var sp = splitEssayHTML(html);
    r.att = sp.atts;
    r.ui.body.innerHTML = emptyHTML(sp.html) ? '' : String(sp.html || '');
    renderAtts(r);
    r.ui.lastHtml = ueEssayHTML(r);
    editorCount(r);
    paintDone(r);
    updateProgress();
  }

  function applyBlank(b, html) {
    var v = plain(html).replace(/\n/g, ' ');
    if (b.input) b.input.value = v;
    paintDone(b._r || {}, undefined);
  }

  /* ---------------- 主题 ---------------- */
  function applyTheme(dark) {
    DOC.documentElement.classList.toggle('dnd-dark', !!dark);
    try { W.__dndDark = !!dark; } catch (e) { }
  }

  /* ---------------- 对外 API ---------------- */
  D.boot = function (opt) {
    opt = opt || {};
    try {
      if (S && S.ready) { applyTheme(opt.dark); return true; }
      if (S && S.app && DOC.getElementById('dnd-app')) { applyTheme(opt.dark); return true; }
      var m = parsePage();
      if (!m) {
        // 提交后的「已提交」结果页（/work/prompt）：没有题目结构，单独画一张结果卡（M91）
        var pd = parsePromptPage();
        if (pd) { applyTheme(opt.dark); buildPromptPage(pd); return true; }
        // 已交作业的「查看详情」只读页（/work/view）：重画成只读预览卡（M92）
        var pv = parseViewPage();
        if (pv) { applyTheme(opt.dark); buildViewPage(pv); return true; }
        log('新前端 页面结构不匹配，跳过');
        return false;
      }
      applyTheme(opt.dark);
      build(m);
      // 填空记录反向引用，便于状态刷新
      S.recs.forEach(function (r) {
        if (r.kind === 'blank' && r.ui.inputs) r.ui.inputs.forEach(function (b) { b._r = r; });
      });
      fillAnswers();
      return true;
    } catch (e) {
      log('新前端 启动失败 ' + e);
      return false;
    }
  };

  D.isReady = function () { return !!(S && S.ready); };
  D.isDirty = function () {
    if (!S || !S.ready) return true;
    if (S.doneState) return false;          // 「已提交」页没有可保存的作答内容（M91）
    if (S.viewState) return false;          // 「查看详情」只读预览页同理（M92）
    try {
      flushAll();               // 先落盘（防抖期间的输入也算改动）
      return snapshot() !== S.snap;
    } catch (e) { return true; }
  };
  D.saveAndExit = function () {
    try { return doSave(); } catch (e) { return false; }
  };
  D.flush = function () { try { flushAll(); return true; } catch (e) { return false; } };
  D.theme = function (dark) { applyTheme(dark); };
  /** 调试用：最近一次键盘避让的计算过程。 */
  D.dbg = function () { return S ? S.dbg || null : null; };

  /** 当前焦点框是否已经吸附在键盘上方（普通框底边贴键盘顶，超高框顶部对齐）。 */
  function caretAligned(box) {
    try {
      if (!box || !S || !S.ime) return true;
      var sticky = byId('dnd-sticky');
      var top = (sticky ? sticky.offsetHeight : 84) + 10;
      var toolsRow = byId('dnd-toolsrow');
      var toolsOpen = !!(S.toolsFor && toolsRow && !toolsRow.hidden);
      var toolsExtra = toolsOpen ? ((S.toolsPanelH || 0) + 8) : 0;
      var visibleBottom = W.innerHeight - S.ime - 8 - toolsExtra;
      if (visibleBottom - top < 120) return true;
      var r = box.getBoundingClientRect();
      if (r.height <= (visibleBottom - top) * 0.92) {
        return Math.abs(r.bottom - visibleBottom) <= 8;
      }
      return Math.abs(r.top - (top + 6)) <= 12;
    } catch (e) { return true; }
  }

  /**
   * 键盘已经展开时切换答题框（M86）：
   * 焦点变了但键盘高度没变，系统不会再有 IME 动画事件、原生也就不会回调，
   * 所以这里自己把新焦点框滚到键盘上方——效果和「键盘刚弹出来」时完全一致。
   * 原生回调/工具条刚同步过同一个框时不重复滚动，避免两次滚动互相拆台。
   * M92：去重前先确认它**确实还贴着键盘**——连续在两道题之间来回切时，第二次回到同一个框
   * 会被「刚对齐过」直接跳过，哪怕上一次滚动已经把它带偏，表现为「吸附动画偶现失效」。
   */
  /**
   * 焦点落到某题编辑区时，立即把题号条高亮切到那一题（M96）：
   * 键盘避让的滚动期间 S.jumpLock 会让滚动反推高亮失效，以前要再滑一下题号条才更新。
   */
  function syncActiveFor(el) {
    try {
      if (!el || !S) return;
      var box = el.closest ? el.closest('[data-q]') : null;
      if (!box) return;
      var q = parseInt(box.getAttribute('data-q'), 10);
      if (isNaN(q) || q === S.active) return;
      S.active = q;
      paintActive();
      centerNav(q);
    } catch (e) { }
  }

  function followCaretOnFocus(el) {
    if (!el) return;
    syncActiveFor(el);   // M96：高亮立刻跟到手点的题
    setTimeout(function () {
      if (!S || !S.ime) return;                                        // 键盘没开：交给原生 IME 回调
      if (DOC.activeElement !== el) return;                            // 焦点又变了：交给那一次
      var box = el.closest ? (el.closest('.dnd-ed') || el.closest('.dnd-blank') || el) : el;
      if (S.caretFor === el && Date.now() - (S.caretAt || 0) < 420 && caretAligned(box)) return;
      try { D.ensureCaretVisible(S.ime, true, S.imeAnimDur || ANIM); } catch (e) { }
      // M96 兜底：偶发「吸附动画没生效」（原生焦点滚动和页面滚动互相顶）时，380ms 后若还没贴住键盘再吸一次
      setTimeout(function () {
        try {
          if (!S || !S.ime || DOC.activeElement !== el) return;
          if (caretAligned(box)) return;
          D.ensureCaretVisible(S.ime, true, S.imeAnimDur || ANIM);
        } catch (e2) { }
      }, 380);
    }, 120);
  }

  /**
   * 键盘弹出/收起时：维护页面底部预留空间，并把焦点编辑区滚到键盘上方。
   * imeCssPx = 键盘目标高度（CSS px；收起传 0）；animate=false 只做校准（偏差大才瞬移）。
   * durMs = 键盘动画时长（来自系统 WindowInsetsAnimation，用来让滚动/工具条动画同速，M83）。
   * 位置原则（M81）：答题框**底边贴着键盘顶**（留 8px），不再居中留大间隔。
   */
  D.ensureCaretVisible = function (imeCssPx, animate, durMs) {
    try {
      if (!S || !S.ready) return false;
      var dur = Math.round(Number(durMs) || 0);
      if (!dur) dur = ANIM;
      dur = Math.max(160, Math.min(600, dur));
      S.imeAnimDur = dur;
      var ime = Math.max(0, Math.round(Number(imeCssPx) || 0));
      // 工具条随键盘上/下移动：用 transform 平移（不改 layout），时长曲线与页面滚动一致（M85）。
      // 键盘收尾校准（animate=false）时先关掉过渡：否则估算值→真实值的小修正也会拖 250ms，
      // 看起来像工具条在「抽搐」。
      var toolsRowT = byId('dnd-toolsrow');
      var toolsOpenT = !!(toolsRowT && S.toolsFor && !toolsRowT.hidden);
      if (toolsRowT) {
        if (animate === false) {
          toolsRowT.style.transition = 'none';
          clearTimeout(S.toolsTransTimer);
          S.toolsTransTimer = setTimeout(function () {
            try { if (S) setToolsTransition(S.imeAnimDur); } catch (e) { }
          }, 80);
        } else if (toolsOpenT) {
          setToolsTransition(dur);
        }
      }
      if (!ime) {
        // 键盘收起：还没跑完的「吸附校准」全部作废，否则会拿旧位置把页面又滚回去（M92）
        S.caretGen = (S.caretGen || 0) + 1;
        if (S.caretCal) {
          clearTimeout(S.caretCal[0]);
          clearTimeout(S.caretCal[1]);
          S.caretCal = null;
        }
        // 键盘收起：工具条失去依附对象，直接淡出收起（M85，避免一条空白工具条贴在屏幕底部）
        if (toolsOpenT) {
          var rowH = toolsRowT;
          rowH.classList.remove('is-open');
          S.toolsFor = null;
          S.toolsPanelH = 0;
          setTimeout(function () {
            if (!rowH.classList.contains('is-open')) rowH.hidden = true;
          }, ANIM_AFTER);
          invalidateTops();
        }
        // 先把滚出预留空间的部分缓动退回，再撤掉底部预留（否则直接闪回）
        if (S.ime > 0) {
          var oldIme = S.ime;
          var docH0 = Math.max(
            DOC.documentElement ? DOC.documentElement.scrollHeight : 0,
            DOC.body ? DOC.body.scrollHeight : 0
          );
          var newMax = Math.max(0, docH0 - oldIme - W.innerHeight);
          var cur0 = W.scrollY || DOC.documentElement.scrollTop || 0;
          S.ime = 0;
          clearTimeout(S.imeTimer);
          if (cur0 > newMax + 2) {
            smoothScrollTo(newMax, dur);
            S.imeTimer = setTimeout(function () {
              try { DOC.documentElement.style.setProperty('--dnd-ime', '0px'); } catch (e) { }
              invalidateTops();
            }, dur + 40);
          } else {
            S.imeTimer = setTimeout(function () {
              try { DOC.documentElement.style.setProperty('--dnd-ime', '0px'); } catch (e) { }
              invalidateTops();
            }, 40);
          }
        }
        return false;
      }
      clearTimeout(S.imeTimer);
      // 底部预留键盘高度：最后一题也有足够滚动空间顶到键盘上方
      if (S.ime !== ime) {
        S.ime = ime;
        try { DOC.documentElement.style.setProperty('--dnd-ime', ime + 'px'); } catch (e) { }
        invalidateTops();
      }
      var el = DOC.activeElement;
      if (!el || !el.closest) return false;
      // 只在焦点确实落在答题框里时才滚动（M88）：点到题干文字/空白处会失焦到 <body>，
      // 按 body 的位置算出来的目标是「页首」，会让页面瞬间闪回第一题。
      var box = el.closest('.dnd-ed') || el.closest('.dnd-blank') || null;
      if (!box) {
        var app0 = byId('dnd-app');
        var tag0 = String(el.tagName || '').toUpperCase();
        var editable = tag0 === 'INPUT' || tag0 === 'TEXTAREA' || el.isContentEditable;
        if (!editable || !app0 || !app0.contains(el)) return false;
        box = el;                                  // 作答页里其它输入控件：按自身滚
      }
      // 记录「最近一次按键盘位置对齐的是哪个框」：焦点切换主动让位据此去重（M86）
      S.caretAt = Date.now();
      S.caretFor = el;
      // 简答编辑区按整块滚；填空题按「填空行」滚（带一点题干上下文）；其它输入框按自身滚
      var sticky = byId('dnd-sticky');
      var top = (sticky ? sticky.offsetHeight : 84) + 10;
      // 工具条悬浮在键盘上方时，答题框要让到工具条上面（M84）
      var toolsRow = toolsRowT;
      var toolsOpen = toolsOpenT;
      var toolsExtra = 0;
      if (toolsOpen) {
        try {
          var ph = toolsRow.offsetHeight || 0;
          if (ph > 40) S.toolsPanelH = ph + 12;
        } catch (e0) { }
        toolsExtra = (S.toolsPanelH || 0) + 8;
      }
      var visibleBottom = W.innerHeight - ime - 8 - toolsExtra;
      if (visibleBottom - top < 120) return false;
      var rect = box.getBoundingClientRect();
      var y = pageY(box);
      var h = rect.height;
      var avail = visibleBottom - top;
      var target;
      if (h <= avail * 0.92) {
        target = y + h - visibleBottom;           // 底边贴着键盘顶（无间隔）
      } else {
        target = y - top - 6;                     // 超高编辑框：顶部对齐可见区
      }
      target = Math.max(0, Math.min(maxScrollY(), target));
      var cur = W.scrollY || DOC.documentElement.scrollTop || 0;
      S.dbg = {
        ime: ime, top: top, visibleBottom: visibleBottom, toolsExtra: toolsExtra, toolsOpen: toolsOpen,
        h: Math.round(h), y: Math.round(y), target: Math.round(target), cur: Math.round(cur),
        maxScroll: Math.round(maxScrollY()), animate: animate, avail: Math.round(avail),
        branch: (h <= avail * 0.92) ? 'bottom' : 'top',
        box: (box.className || box.tagName || '')
      };
      if (animate === false) {
        // 校准：懒加载图片等会让上方内容高度变化，重新核对一次位置
        var diff = Math.abs(target - cur);
        if (diff > 24) {
          if (diff <= 140) {
            smoothScrollTo(target, 140);
          } else {
            cancelScrollAnim();
            try { W.scrollTo(0, target); } catch (e2) { }
            measureTops();
          }
        }
        return true;
      }
      S.jumpLock = Date.now() + dur + 160;
      smoothScrollTo(target, dur);
      // 滚完再校准两次：懒加载图片/工具条定位会让上方布局轻微变化（M84）。
      // 校准用「当前」键盘高度 S.ime：键盘已经收起（用户点了题干空白处）时就别再用旧值把
      // 预留空间和位置又算回来（M88，否则会闪回页首）。
      // M92：连续快速切题时，上一次留下的校准回调会按「新焦点」重算位置，可能把正在播放的
      // 吸附动画打断成瞬移（用户反馈「偶现动画失效」）——用代数号作废旧回调，只保留最新一次。
      var gen = (S.caretGen || 0) + 1;
      S.caretGen = gen;
      if (S.caretCal) {
        clearTimeout(S.caretCal[0]);
        clearTimeout(S.caretCal[1]);
      }
      S.caretCal = [
        setTimeout(function () {
          if (!S || S.caretGen !== gen) return;
          try { D.ensureCaretVisible(S.ime ? S.ime : 0, false, dur); } catch (e4) { }
        }, dur + 150),
        setTimeout(function () {
          if (!S || S.caretGen !== gen) return;
          try { D.ensureCaretVisible(S.ime ? S.ime : 0, false, dur); } catch (e5) { }
        }, dur + 520)
      ];
      startCaretWatch(ime);
      log('新前端 键盘避让 ime=' + ime + ' → ' + Math.round(target) + ' dur=' + dur + ' tools=' + toolsExtra);
      return true;
    } catch (e) { return false; }
  };
  /**
   * 键盘/工具条展开后 1.8s 内持续守护编辑区位置：懒加载图片会让上方内容变高，
   * 编辑区可能被逐渐挤到工具条/键盘下面，这里检测到偏移就直接补齐（M84）。
   */
  function startCaretWatch(ime) {
    if (!S) return;
    if (S.imeWatch) { clearInterval(S.imeWatch); S.imeWatch = 0; }
    var until = Date.now() + 1800;
    S.imeWatch = setInterval(function () {
      if (!S || Date.now() > until || S.ime !== ime) {
        try { clearInterval(S.imeWatch); } catch (e) { }
        if (S) S.imeWatch = 0;
        return;
      }
      try {
        var el = DOC.activeElement;
        if (!el || !el.closest) return;
        var box = el.closest('.dnd-ed') || el.closest('.dnd-blank');
        if (!box) {                       // 焦点已经离开答题框：别再按 body 的位置去补齐（M88）
          try { clearInterval(S.imeWatch); } catch (e3b) { }
          if (S) S.imeWatch = 0;
          return;
        }
        var sticky = byId('dnd-sticky');
        var top = (sticky ? sticky.offsetHeight : 84) + 10;
        var toolsRow = byId('dnd-toolsrow');
        var toolsOpen = !!(S.toolsFor && toolsRow && !toolsRow.hidden);
        var toolsExtra = toolsOpen ? ((S.toolsPanelH || 0) + 8) : 0;
        var visibleBottom = W.innerHeight - ime - 8 - toolsExtra;
        var r = box.getBoundingClientRect();
        var delta = r.bottom - visibleBottom;
        if (delta > 6 && delta < 320 && r.height <= (visibleBottom - top) * 0.92) {
          // 小幅补齐用平滑滚动（直接 scrollTo 会让用户觉得「滑动卡一下」）
          smoothScrollTo(Math.round((W.scrollY || DOC.documentElement.scrollTop || 0) + delta), 120);
        }
      } catch (e3) { }
    }, 150);
  }

  D.destroy = function () {
    try {
      cancelScrollAnim();
      cancelNavScroll();
      cancelNavAnim();
      if (S && S.imeWatch) { try { clearInterval(S.imeWatch); } catch (e0) { } }
      if (S && S.caretCal) {
        try { clearTimeout(S.caretCal[0]); clearTimeout(S.caretCal[1]); } catch (e0b) { }
      }
      var row = byId('dnd-toolsrow'); if (row && row.parentNode) row.parentNode.removeChild(row);
      var app = byId('dnd-app'); if (app && app.parentNode) app.parentNode.removeChild(app);
      var bar = byId('dnd-exit-orig'); if (bar && bar.parentNode) bar.parentNode.removeChild(bar);
      var css = byId('dnd-ps-css'); if (css && css.parentNode) css.parentNode.removeChild(css);
      DOC.documentElement.classList.remove('dnd-ps', 'dnd-dark', 'dnd-original');
      DOC.documentElement.style.removeProperty('--dnd-sticky-h');
      if (S && S.ro) { try { S.ro.disconnect(); } catch (e) { } }
      S = null;
    } catch (e) { }
  };

  /* 兼容旧页面跳转逻辑：保持同窗口导航；window.open 返回一个假 window，
     避免页面脚本 window.open(...).location 直接抛错（附件/图片预览会走这条路）。 */
  W.processOpenUrl = function (u) { if (u && /^https?:/i.test(u)) W.location.href = u; };
  W.open = function (u) {
    if (u && /^https?:/i.test(u)) { try { W.location.href = u; } catch (e) { } }
    return { location: { href: u || '' }, closed: false, focus: function () { }, close: function () { } };
  };
  W.close = function () { try { DndBridge.exitDetail(); } catch (e) { } };

  log('新前端 脚本已注入');
})();
