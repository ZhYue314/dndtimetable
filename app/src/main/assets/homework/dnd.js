/* =====================================================================
 * 作业作答页 · 全新前端（手机版）
 * 设计：不再改写电脑版页面样式，而是按页面数据重新渲染一套独立的手机 UI
 * 数据：从 #fanyaMarking / form#submitForm 里读出题目、选项、编辑器 id
 * 作答：所有编辑都同步回页面自己的 UEditor / 隐藏 input，提交和保存调用
 *       页面自己的 submitValidate() / saveWork()，校验与提示仍然是页面的
 * ===================================================================== */
(function () {
  'use strict';
  var W = window;
  var DOC = document;
  var D = W.__dndBridge = W.__dndBridge || {};
  var S = null;               // 运行时状态
  var READY_TIMEOUT = 5000;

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
      options: [], blanks: [], editorId: '',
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
        var num = o.querySelector('.num_option');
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
        items += '<button class="dnd-nav-item" data-q="' + q.idx + '">' + q.no + '</button>';
      });
    });
    return '<div class="dnd-sticky" id="dnd-sticky">' +
      '<div class="dnd-progress">' +
      '<span class="dnd-progress-text" id="dnd-prog"><b>0</b> / ' + m.all.length + '</span>' +
      '<div class="dnd-progress-bar"><i id="dnd-prog-bar"></i></div>' +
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
      '<button class="dnd-edb" data-cmd="bold"><span style="font-weight:800">B</span></button>' +
      '<button class="dnd-edb" data-cmd="italic"><span style="font-style:italic;font-family:Georgia,serif">I</span></button>' +
      '<button class="dnd-edb" data-cmd="underline"><span style="text-decoration:underline">U</span></button>' +
      '<div class="dnd-eddiv"></div>' +
      '<button class="dnd-edb" data-cmd="insertUnorderedList"><span class="dnd-ico">≡</span></button>' +
      '<div class="dnd-eddiv"></div>' +
      '<button class="dnd-edb is-wide" data-act="image">图片</button>' +
      '<span class="dnd-edcnt" data-cnt>0 字</span>' +
      '</div>' +
      '<div class="dnd-edbody" contenteditable="true" data-ph="在这里输入答案，支持加粗、列表和插入图片"></div>' +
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
    if (r.kind === 'essay') return hasAnswer(readEditor(r.editorId));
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
    var done = force === undefined ? recAnswered(r) : force;
    var card = r.ui.card;
    if (card) card.classList.toggle('is-done', done);
    var chip = r.ui.nav;
    if (chip) chip.classList.toggle('is-done', done);
    S.done[r.idx] = done;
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
    if (!r.ui.body) return;
    var n = plain(r.ui.body.innerHTML).length;
    var imgs = r.ui.body.querySelectorAll('img').length;
    if (r.ui.cnt) r.ui.cnt.textContent = n + ' 字' + (imgs ? (' · ' + imgs + ' 图') : '');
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

  function syncEssay(r) {
    if (!r.ui.body) return;
    var html = normalizeHTML(r.ui.body);
    if (html === (r.ui.lastHtml || '')) { return; }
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

  /** 有内容（文字或图片）才算作答。 */
  function hasAnswer(html) {
    return norm(plain(html)) !== '' || /<img|<video|<table/i.test(html || '');
  }

  /* ---------------- 图片上传（沿用页面自己的上传接口） ---------------- */
  function showUp(r, msg, kind) {
    if (!r.ui.up) return;
    r.ui.up.hidden = !msg;
    r.ui.up.classList.toggle('is-err', kind === 'err');
    var i = r.ui.up.querySelector('i') || r.ui.up;
    i.textContent = msg || '';
  }

  function editorImageUrl(r) {
    var ed = ue(r.editorId);
    try { if (ed && ed.getOpt) return String(ed.getOpt('imageUrl') || ''); } catch (e) { }
    return '';
  }

  function saveRange(r) {
    try {
      var sel = W.getSelection ? W.getSelection() : null;
      if (!sel || !sel.rangeCount) return;
      var rg = sel.getRangeAt(0);
      if (r.ui.body && r.ui.body.contains(rg.startContainer)) r.ui.range = rg.cloneRange();
    } catch (e) { }
  }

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
   */
  function insertNode(r, node) {
    var body = r.ui.body;
    if (!body) return false;
    var sel = W.getSelection ? W.getSelection() : null;
    var range = null;
    try {
      body.focus();
      if (r.ui.range && body.contains(r.ui.range.startContainer)) range = r.ui.range;
      if (!range) {
        range = DOC.createRange();
        range.selectNodeContents(body);
        range.collapse(false);
      }
      var lastNode = (node.nodeType === 11) ? node.lastChild : node;
      range.deleteContents();
      range.insertNode(node);
      if (lastNode) {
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
    var p = DOC.createElement('p');
    p.appendChild(DOC.createElement('br'));
    var frag = DOC.createDocumentFragment();
    frag.appendChild(img);
    frag.appendChild(p);
    var ok = insertNode(r, frag);
    syncEssay(r);
    editorCount(r);
    paintDone(r);
    updateProgress();
    return ok;
  }

  function pickImage(r) {
    var inp = DOC.createElement('input');
    inp.type = 'file';
    inp.accept = 'image/*';
    inp.style.cssText = 'position:fixed;left:-9999px;top:0;width:1px;height:1px;opacity:0;';
    DOC.body.appendChild(inp);
    inp.addEventListener('change', function () {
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
  }

  /* ---------------- 事件绑定 ---------------- */
  function bindChoice(r) {
    Object.keys(r.ui.opts || {}).forEach(function (k) {
      var btn = r.ui.opts[k];
      var opt = r.options[parseInt(k, 10)];
      btn.addEventListener('click', function () {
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
        paintChoice(r);
        paintDone(r, undefined);
        updateProgress();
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
      }, 260);
    });
    body.addEventListener('focus', function () { if (ed) ed.classList.add('is-focus'); });
    body.addEventListener('blur', function () { if (ed) ed.classList.remove('is-focus'); });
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
        btn.addEventListener('click', function (ev) {
          ev.preventDefault();
          var cmd = btn.getAttribute('data-cmd');
          var act = btn.getAttribute('data-act');
          if (cmd) {
            try { body.focus(); DOC.execCommand(cmd, false, null); } catch (e) { }
            syncEssay(r);
            editorCount(r);
          } else if (act === 'image') {
            saveRange(r);
            pickImage(r);
          }
        });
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
        }, 280);
      });
    });
  }

  function bindNav() {
    var nav = byId('dnd-nav');
    if (!nav) return;
    nav.addEventListener('click', function (ev) {
      var t = ev.target.closest ? ev.target.closest('.dnd-nav-item') : null;
      if (!t) return;
      var idx = parseInt(t.getAttribute('data-q'), 10);
      var card = byId('dnd-q-' + idx);
      if (card) {
        try { card.scrollIntoView({ behavior: 'smooth', block: 'start' }); }
        catch (e) { card.scrollIntoView(); }
      }
    });
  }

  var spyLock = false;
  function spy() {
    if (spyLock || !S || !S.cards.length) return;
    spyLock = true;
    W.requestAnimationFrame(function () {
      spyLock = false;
      var active = 0;
      for (var i = 0; i < S.cards.length; i++) {
        var r = S.cards[i].getBoundingClientRect();
        if (r.top <= 130) active = i; else break;
      }
      if (active !== S.active) {
        S.active = active;
        S.recs.forEach(function (r) {
          if (r.ui.nav) r.ui.nav.classList.toggle('is-active', r.idx === active);
        });
        var chip = S.recs[active] && S.recs[active].ui.nav;
        var nav = byId('dnd-nav');
        if (chip && nav) {
          // 只横向滚动题号条本身，绝不能用 scrollIntoView（会把整页滚回去）
          var left = chip.offsetLeft - (nav.clientWidth - chip.offsetWidth) / 2;
          left = Math.max(0, Math.round(left));
          try { nav.scrollTo({ left: left, behavior: 'smooth' }); } catch (e) { nav.scrollLeft = left; }
        }
      }
    });
  }

  function bindScroll() {
    W.addEventListener('scroll', spy, { passive: true });
  }

  /* ---------------- 提交 / 保存 ---------------- */
  function showSheet(show) {
    var s = byId('dnd-sheet');
    if (!s) return;
    if (show) {
      var done = 0;
      S.recs.forEach(function (r) { if (recAnswered(r)) done++; });
      var t = byId('dnd-sheet-text');
      if (t) {
        t.innerHTML = '已答 <b>' + done + '</b> 题，未答 <b>' + (S.recs.length - done) + '</b> 题。' +
          '<br/>提交后不能修改，确定现在提交吗？';
      }
      s.hidden = false;
    } else {
      s.hidden = true;
    }
  }

  function pageHas(fn) { try { return typeof W[fn] === 'function'; } catch (e) { return false; } }

  function doSave() {
    flushAll();
    try {
      if (pageHas('saveWork')) { W.saveWork(); log('新前端 保存：调用页面 saveWork'); return true; }
      var a = DOC.querySelector('a[onclick*="saveWork"]');
      if (a) { a.click(); log('新前端 保存：点页面按钮'); return true; }
    } catch (e) { log('新前端 保存异常 ' + e); }
    return false;
  }

  function doSubmit() {
    flushAll();
    showSheet(false);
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
    S = { m: m, recs: m.all, cards: [], done: {}, active: 0, snap: '', ready: false };
    DOC.documentElement.classList.add('dnd-ps');
    var app = DOC.createElement('div');
    app.id = 'dnd-app';
    app.innerHTML = heroHTML(m) + stickyHTML(m) + listHTML(m) + sheetHTML() + fabHTML();
    DOC.body.appendChild(app);
    S.app = app;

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
        r.ui.up = qsa('.dnd-up', r.ui.card)[0];
        bindEssay(r);
        paintDone(r);
      }
    });
    bindNav();
    bindScroll();
    bindActions();
    updateProgress();
    spy();

    // 编辑完成状态变化后重算进度
    S.recs.forEach(function (r) {
      if (r.kind === 'choice') r.ui.card.classList.toggle('is-done', recAnswered(r));
    });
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
      log('新前端 就绪 题=' + S.recs.length + ' 用时=' + el + 'ms');
    }
    step();
  }

  function applyEssay(r, html) {
    if (!r.ui || !r.ui.body) return;
    r.ui.body.innerHTML = emptyHTML(html) ? '' : String(html || '');
    r.ui.lastHtml = normalizeHTML(r.ui.body);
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
      if (!m) { log('新前端 页面结构不匹配，跳过'); return false; }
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
  D.destroy = function () {
    try {
      var app = byId('dnd-app'); if (app && app.parentNode) app.parentNode.removeChild(app);
      var bar = byId('dnd-exit-orig'); if (bar && bar.parentNode) bar.parentNode.removeChild(bar);
      var css = byId('dnd-ps-css'); if (css && css.parentNode) css.parentNode.removeChild(css);
      DOC.documentElement.classList.remove('dnd-ps', 'dnd-dark', 'dnd-original');
      S = null;
    } catch (e) { }
  };

  /* 兼容旧页面跳转逻辑：保持同窗口导航 */
  W.processOpenUrl = function (u) { if (u && /^https?:/i.test(u)) W.location.href = u; };
  W.open = function (u) { if (u && /^https?:/i.test(u)) W.location.href = u; return null; };
  W.close = function () { try { DndBridge.exitDetail(); } catch (e) { } };

  log('新前端 脚本已注入');
})();
