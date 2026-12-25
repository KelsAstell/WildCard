(function () {
  'use strict';

  const state = {
    token: sessionStorage.getItem('wc_webui_pw') || '',
    tab: 'dashboard',
    contacts: [],
    cards: [],
    device: null,
    selectedContactId: null,
    currentContact: null,
    imgCache: new Map(),
    contactSearch: '',
    timelineSearch: '',
    batchOpen: false,
    batch: null,
    cardFormCtx: null,
    qrEditorOpen: false,
    qrEditorCtx: null,
  };

  const $ = (sel, root) => (root || document).querySelector(sel);
  const $$ = (sel, root) => Array.from((root || document).querySelectorAll(sel));

  function esc(v) {
    return String(v == null ? '' : v).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }

  let localIdSeq = 0;

  function nextLocalId(prefix) {
    localIdSeq++;
    return prefix + localIdSeq;
  }

  function urlKey(url) {
    return String(url == null ? '' : url).trim();
  }

  function clamp01(v) {
    v = Number(v);
    if (!isFinite(v)) return 0;
    return v < 0 ? 0 : v > 1 ? 1 : v;
  }

  /** 重渲染局部 DOM 时保留输入框焦点与光标位置 */
  function withFocusPreserved(fn) {
    const active = document.activeElement;
    let rec = null;
    if (active && active !== document.body) {
      let selector = null;
      if (active.id) selector = '#' + active.id;
      else if (active.dataset && active.dataset.focusKey) selector = '[data-focus-key="' + active.dataset.focusKey + '"]';
      if (selector) {
        rec = { selector: selector, start: null, end: null };
        try {
          rec.start = active.selectionStart;
          rec.end = active.selectionEnd;
        } catch (e) { /* ignore */ }
      }
    }
    fn();
    if (!rec) return;
    const el = document.querySelector(rec.selector);
    if (el && el !== document.activeElement) {
      try {
        el.focus({ preventScroll: true });
        if (rec.start != null && typeof el.setSelectionRange === 'function') {
          el.setSelectionRange(rec.start, rec.end);
        }
      } catch (e) { /* ignore */ }
    }
  }

  function pad2(n) { return String(n).padStart(2, '0'); }

  function msToDateInput(ms) {
    if (!ms) return '';
    const d = new Date(ms);
    return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate());
  }

  function dateInputToMs(v) {
    if (!v) return null;
    const parts = v.split('-').map(Number);
    if (parts.length !== 3 || parts.some(isNaN)) return null;
    return new Date(parts[0], parts[1] - 1, parts[2], 12, 0, 0, 0).getTime();
  }

  function fmtDate(ms) {
    if (!ms) return '—';
    const d = new Date(ms);
    return d.getFullYear() + '年' + (d.getMonth() + 1) + '月' + d.getDate() + '日';
  }

  function dayKey(ms) {
    const d = new Date(ms);
    return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate());
  }

  function fmtDateMono(ms) {
    const d = new Date(ms);
    return d.getFullYear() + '.' + pad2(d.getMonth() + 1) + '.' + pad2(d.getDate());
  }

  function fmtDateTime(ms) {
    const d = new Date(ms);
    return fmtDateMono(ms) + ' ' + pad2(d.getHours()) + ':' + pad2(d.getMinutes());
  }

  function fmtBytes(n) {
    n = Number(n) || 0;
    if (n <= 0) return '—';
    const units = ['B', 'KB', 'MB', 'GB', 'TB'];
    let i = 0;
    let v = n;
    while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
    return (i === 0 ? v.toFixed(0) : v.toFixed(1)) + ' ' + units[i];
  }

  function fmtUptime(ms) {
    let sec = Math.floor((Number(ms) || 0) / 1000);
    const d = Math.floor(sec / 86400); sec -= d * 86400;
    const h = Math.floor(sec / 3600); sec -= h * 3600;
    const m = Math.floor(sec / 60);
    if (d > 0) return d + 'd ' + h + 'h ' + m + 'm';
    if (h > 0) return h + 'h ' + m + 'm';
    return m + 'm';
  }

  function statusClass(s) {
    return s === '已扩列' ? 'pill green' : s === '已失效' ? 'pill red' : 'pill gray';
  }

  function toast(msg, isErr) {
    const t = $('#toast');
    t.textContent = msg;
    t.className = 'toast' + (isErr ? ' error' : '');
    clearTimeout(toast._timer);
    toast._timer = setTimeout(function () { t.classList.add('hidden'); }, 2600);
  }

  function showLogin(msg) {
    $('#app').classList.add('hidden');
    $('#login').classList.remove('hidden');
    $('#loginError').textContent = msg || '';
    $('#loginPassword').value = '';
    $('#loginPassword').focus();
  }

  function showApp() {
    $('#login').classList.add('hidden');
    $('#app').classList.remove('hidden');
    switchTab(state.tab);
  }

  async function api(path, options) {
    const opts = Object.assign({}, options || {});
    const headers = Object.assign({}, opts.headers || {});
    if (state.token) headers['Authorization'] = 'Bearer ' + state.token;
    if (opts.body && typeof opts.body !== 'string') {
      headers['Content-Type'] = 'application/json';
      opts.body = JSON.stringify(opts.body);
    }
    opts.headers = headers;
    let res;
    try {
      res = await fetch(path, opts);
    } catch (e) {
      throw new Error('无法连接 WebUI 服务');
    }
    const ct = res.headers.get('content-type') || '';
    let data = null;
    if (ct.indexOf('application/json') >= 0) {
      try { data = await res.json(); } catch (e) { data = null; }
    }
    if (res.status === 401) {
      state.token = '';
      sessionStorage.removeItem('wc_webui_pw');
      showLogin('访问密码错误或未授权');
      throw new Error('unauthorized');
    }
    if (!res.ok) {
      throw new Error((data && (data.error || data.message)) || ('请求失败（' + res.status + '）'));
    }
    return data;
  }

  async function loadImage(path) {
    if (!path) return null;
    if (state.imgCache.has(path)) return state.imgCache.get(path);
    try {
      const headers = state.token ? { 'Authorization': 'Bearer ' + state.token } : {};
      const res = await fetch(path, { headers: headers });
      if (!res.ok) return null;
      const blob = await res.blob();
      const url = URL.createObjectURL(blob);
      state.imgCache.set(path, url);
      return url;
    } catch (e) {
      return null;
    }
  }

  function hydrateImages(root) {
    $$('img[data-src]', root || document).forEach(async function (img) {
      const src = img.getAttribute('data-src');
      img.removeAttribute('data-src');
      if (!src) return;
      const url = await loadImage(src);
      if (url) {
        img.src = url;
        img.classList.add('loaded');
      }
    });
  }

  function fileToDataUrl(file) {
    return new Promise(function (resolve, reject) {
      const r = new FileReader();
      r.onload = function () { resolve(r.result); };
      r.onerror = function () { reject(new Error('读取图片失败')); };
      r.readAsDataURL(file);
    });
  }

  function blobToDataUrl(blob) {
    return new Promise(function (resolve, reject) {
      const r = new FileReader();
      r.onload = function () { resolve(r.result); };
      r.onerror = function () { reject(new Error('读取图片失败')); };
      r.readAsDataURL(blob);
    });
  }

  // ---------------------------------------------------------------------------
  // 二维码识别与图片状态
  // ---------------------------------------------------------------------------

  function makeFileImage(file, side) {
    return {
      side: side,
      file: file,
      path: null,
      url: URL.createObjectURL(file),
      dataUrl: null,
      busy: false,
      detected: false,
      removed: false,
      error: '',
      linksRef: null,
      nameHint: String(file.name || '').replace(/\.[^.]+$/, '').trim() || '未命名',
    };
  }

  function makeServerImage(path, side) {
    return {
      side: side,
      file: null,
      path: path,
      url: null,
      dataUrl: null,
      busy: false,
      detected: false,
      removed: false,
      error: '',
      linksRef: null,
      nameHint: '',
    };
  }

  async function ensureImageUrl(img) {
    if (img.url) return img.url;
    if (img.file) {
      img.url = URL.createObjectURL(img.file);
      return img.url;
    }
    if (img.path) {
      const url = await loadImage(img.path);
      if (!url) throw new Error('图片加载失败');
      img.url = url;
      return url;
    }
    throw new Error('图片不可用');
  }

  async function ensureImageDataUrl(img) {
    if (img.dataUrl) return img.dataUrl;
    if (img.file) {
      img.dataUrl = await fileToDataUrl(img.file);
      return img.dataUrl;
    }
    if (img.path) {
      const headers = state.token ? { 'Authorization': 'Bearer ' + state.token } : {};
      const res = await fetch(img.path, { headers: headers });
      if (!res.ok) throw new Error('读取图片失败');
      const blob = await res.blob();
      img.dataUrl = await blobToDataUrl(blob);
      return img.dataUrl;
    }
    throw new Error('图片不可用');
  }

  function revokeOwnedImageUrl(img) {
    if (!img) return;
    if (img.file && img.url) {
      try { URL.revokeObjectURL(img.url); } catch (e) { /* ignore */ }
      img.url = null;
    }
  }

  function blankLink() {
    return { id: nextLocalId('l'), image: null, rect: null, category: '', url: '' };
  }

  function dedupeLinks(links) {
    const out = [];
    const seen = {};
    (links || []).forEach(function (l) {
      const key = urlKey(l && l.url);
      if (!key || seen[key]) return;
      seen[key] = 1;
      out.push(l);
    });
    return out;
  }

  function addDetectedHits(links, side, hits) {
    if (!links || !hits || !hits.length) return 0;
    let changed = 0;
    hits.forEach(function (h) {
      const key = urlKey(h && h.url);
      if (!key) return;
      const rect = h.rect
        ? { left: h.rect.left, top: h.rect.top, right: h.rect.right, bottom: h.rect.bottom }
        : null;
      const existing = links.find(function (l) { return urlKey(l.url) === key; });
      if (existing) {
        if (!existing.rect && rect) {
          existing.image = side;
          existing.rect = rect;
          if (!existing.category) existing.category = h.category || '';
          changed++;
        }
        return;
      }
      links.push({
        id: nextLocalId('l'),
        image: side,
        rect: rect,
        category: h.category || '网页',
        url: h.url || key,
      });
      changed++;
    });
    if (changed > 0 && links.length > 1) {
      const hasReal = links.some(function (l) { return !!urlKey(l.url); });
      if (hasReal) {
        for (let i = links.length - 1; i >= 0; i--) {
          const l = links[i];
          if (!urlKey(l.url) && !String(l.category || '').trim() && !l.rect) links.splice(i, 1);
        }
      }
    }
    return changed;
  }

  let qrTaskChain = Promise.resolve();

  function enqueueQrTask(fn) {
    qrTaskChain = qrTaskChain.then(fn, fn);
    return qrTaskChain;
  }

  async function detectQr(imageBase64, options) {
    const payload = Object.assign({ imageBase64: imageBase64 }, options || {});
    const res = await api('/api/qr/detect', { method: 'POST', body: payload });
    return (res && res.hits) || [];
  }

  /** 排队自动识别二维码（串行执行，避免手机端同时解码多张大图） */
  function queueAutoDetect(img) {
    if (!img || img.detected || img.busy || img.removed) return;
    img.detected = true;
    enqueueQrTask(function () {
      if (img.removed) return null;
      img.busy = true;
      refreshQrUI();
      return ensureImageDataUrl(img).then(function (data) {
        return detectQr(data, { mode: 'auto' });
      }).then(function (hits) {
        if (img.removed) return;
        const links = img.linksRef;
        if (links) addDetectedHits(links, img.side, hits);
      }).catch(function (e) {
        img.error = (e && e.message) || '二维码识别失败';
      }).then(function () {
        img.busy = false;
        refreshQrUI();
      });
    });
  }

  async function manualDetectImage(img, mode, extra) {
    if (!img || img.removed) return;
    if (img.busy) { toast('正在识别中，请稍候', true); return; }
    img.busy = true;
    refreshQrUI();
    try {
      const data = await ensureImageDataUrl(img);
      const hits = await detectQr(data, Object.assign({ mode: mode }, extra || {}));
      if (!hits.length) {
        toast('该位置没有识别到二维码，请靠近二维码中心或精确框选后再试', true);
        return;
      }
      const links = img.linksRef;
      const changed = links ? addDetectedHits(links, img.side, hits) : 0;
      if (!changed) {
        toast('这个二维码已经识别过了');
      } else {
        const cats = [];
        hits.forEach(function (h) {
          if (h.category && cats.indexOf(h.category) < 0) cats.push(h.category);
        });
        toast('已识别：' + (cats.join('、') || '二维码'));
      }
    } catch (e) {
      toast(e.message, true);
    } finally {
      img.busy = false;
      refreshQrUI();
    }
  }

  function refreshQrUI() {
    if (state.qrEditorOpen) {
      if (qrDrag) state.qrRenderDeferred = true;
      else renderQrEditor();
    }
    if (state.batchOpen) scheduleBatchRender();
    if (state.cardFormCtx) renderFormLinkRows();
  }

  function requireImageFile(file) {
    if (!file) return null;
    if (file.type && file.type.indexOf('image/') !== 0) {
      throw new Error('只能上传图片文件');
    }
    return file;
  }

  function contactName(id) {
    const c = state.contacts.find(function (x) { return x.id === id; });
    return c ? c.name : '';
  }

  function updateTopStatus() {
    const conn = (state.device && state.device.connection) || {};
    const running = !!conn.running;
    const led = $('#topConnLed');
    const txt = $('#topConnText');
    if (led) led.className = 'led ' + (running ? 'online' : 'off');
    if (txt) txt.textContent = running ? '已连接': '未连接';
  }

  function updateBrand() {
    const sub = $('#brandSub');
    if (!sub) return;
    const sys = (state.device && state.device.system) || {};
    const version = String(sys.appVersion || '').trim();
    sub.textContent = '斯宝名片' + (version ? ' · v' + version : '');
  }

  function currentTheme() {
    return document.documentElement.dataset.theme === 'dark' ? 'dark' : 'light';
  }

  function updateThemeButtons() {
    const dark = currentTheme() === 'dark';
    const label = dark ? '浅色模式' : '夜间模式';
    const a = $('#themeToggle');
    const b = $('#loginThemeToggle');
    if (a) a.textContent = label;
    if (b) b.textContent = label;
  }

  function applyTheme(next) {
    document.documentElement.dataset.theme = next;
    try { localStorage.setItem('wc_webui_theme', next); } catch (e) { /* ignore */ }
    updateThemeButtons();
  }

  let themeAnimating = false;

  function themeClickOrigin(ev, el) {
    if (ev && (ev.clientX || ev.clientY)) return { x: ev.clientX, y: ev.clientY };
    if (el && el.getBoundingClientRect) {
      const r = el.getBoundingClientRect();
      return { x: r.left + r.width / 2, y: r.top + r.height / 2 };
    }
    return { x: (window.innerWidth || 0) / 2, y: (window.innerHeight || 0) / 2 };
  }

  function toggleTheme(ev) {
    if (themeAnimating) return;
    const next = currentTheme() === 'dark' ? 'light' : 'dark';
    const reduced = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    // 不支持视图过渡的浏览器直接切换，避免出现纯色遮罩
    if (reduced || typeof document.startViewTransition !== 'function') {
      applyTheme(next);
      return;
    }
    const el = ev && ev.currentTarget ? ev.currentTarget : null;
    const origin = themeClickOrigin(ev, el);
    const vw = window.innerWidth || document.documentElement.clientWidth || 0;
    const vh = window.innerHeight || document.documentElement.clientHeight || 0;
    const fullRadius = Math.max(
      Math.hypot(origin.x, origin.y),
      Math.hypot(vw - origin.x, origin.y),
      Math.hypot(origin.x, vh - origin.y),
      Math.hypot(vw - origin.x, vh - origin.y)
    );
    const startClip = 'circle(0px at ' + origin.x + 'px ' + origin.y + 'px)';
    const endClip = 'circle(' + Math.ceil(fullRadius) + 'px at ' + origin.x + 'px ' + origin.y + 'px)';
    themeAnimating = true;
    // 用视图过渡截取新旧界面快照，再从点击处圆形展开完整新主题界面
    const transition = document.startViewTransition(function () {
      applyTheme(next);
    });
    transition.ready.then(function () {
      document.documentElement.animate(
        { clipPath: [startClip, endClip] },
        {
          duration: 360,
          easing: 'cubic-bezier(.2, .8, .2, 1)',
          pseudoElement: '::view-transition-new(root)'
        }
      );
    }).catch(function () { /* 过渡被跳过时忽略 */ });
    transition.finished.then(function () {
      themeAnimating = false;
    }, function () {
      themeAnimating = false;
    });
  }

  function updateCounts() {
    const cc = $('#contactCount');
    const kc = $('#cardCount');
    if (cc) cc.textContent = state.contacts.length;
    if (kc) kc.textContent = state.cards.length;
  }

  async function refreshAll() {
    const results = await Promise.all([
      api('/api/contacts'),
      api('/api/cards'),
      api('/api/device').catch(function () { return null; }),
    ]);
    state.contacts = results[0] || [];
    state.cards = results[1] || [];
    state.device = results[2] || null;
    renderContactList();
    renderCardList();
    renderDashboard();
    updateCounts();
    updateTopStatus();
    updateBrand();
  }

  // ---------------------------------------------------------------------------
  // 概览 Dashboard（Bento 布局）
  // ---------------------------------------------------------------------------

  function renderDashboard() {
    const box = $('#bento');
    if (!box) return;
    const contacts = state.contacts;
    const cards = state.cards;
    const device = state.device || {};
    const battery = device.battery || {};
    const storage = device.storage || {};
    const ram = device.ram || {};
    const conn = device.connection || {};
    const sys = device.system || {};

    const totalLinks = cards.reduce(function (n, c) { return n + ((c.links || []).length); }, 0);
    const eventSet = {};
    cards.forEach(function (c) { if (c.event && c.event.trim()) eventSet[c.event.trim()] = 1; });
    const eventCount = Object.keys(eventSet).length;
    const milestoneCount = contacts.reduce(function (n, c) { return n + (c.milestoneCount || 0); }, 0);

    const level = typeof battery.level === 'number' && battery.level >= 0 ? battery.level : null;
    const charging = !!battery.charging;
    const storagePct = storage.total > 0 ? Math.round(storage.used / storage.total * 100) : 0;
    const ramPct = ram.total > 0 ? Math.round(ram.used / ram.total * 100) : 0;

    const recent = cards.slice().sort(function (a, b) { return b.createdAt - a.createdAt; }).slice(0, 4);
    const latestAt = recent.length ? recent[0].createdAt : null;
    const recentHtml = recent.length
      ? recent.map(function (c) {
          return '<button type="button" class="recent-tile" data-dash-card="' + esc(c.id) + '">' +
            '<div class="tile-thumb">' +
              '<img data-src="' + esc(c.frontUrl) + '" alt="">' +
              '<span class="tile-badge">' + (c.backUrl ? '双面' : '单面') + '</span>' +
            '</div>' +
            '<div class="tile-name">' + esc(c.name || '未命名名片') + '</div>' +
            '<div class="tile-meta">' + esc(c.event || '未填写展会') + ' · ' + fmtDateMono(c.createdAt) + '</div>' +
          '</button>';
        }).join('')
      : '<div class="recent-empty">还没有收录名片，去扫描第一张吧</div>';

    box.innerHTML =
      '<article class="dash-card hero-card bento-2x2">' +
        '<div class="hero-label">已收录名片</div>' +
        '<div class="hero-count"><span id="hudCards">0</span><span class="hero-unit">张</span></div>' +
        '<div class="hero-stats">' +
          '<div class="hero-stat"><span class="k">联系信息</span><span class="v">' + totalLinks + '</span></div>' +
          '<div class="hero-stat"><span class="k">展会</span><span class="v">' + eventCount + '</span></div>' +
          '<div class="hero-stat"><span class="k">联系人</span><span class="v">' + contacts.length + '</span></div>' +
          '<div class="hero-stat"><span class="k">纪念节点</span><span class="v">' + milestoneCount + '</span></div>' +
        '</div>' +
        '<div class="hero-foot">' + (latestAt ? '最近收录 · ' + fmtDateTime(latestAt) : '还没有收录名片') + '</div>' +
      '</article>' +

      '<article class="dash-card">' +
        '<div class="card-head"><span class="card-title">手机电量</span><span class="led ' + (level == null ? 'off' : level <= 20 ? 'warn' : 'online') + '"></span></div>' +
        '<div class="big-readout"><span class="num">' + (level == null ? '--' : level) + '</span><span class="unit">%</span></div>' +
        '<div class="card-sub">' + (charging ? '正在充电' : '电池供电') + '</div>' +
        '<div class="meter-line bottom"><div class="meter"><div class="fill green" id="batteryBar"></div></div></div>' +
      '</article>' +

      '<article class="dash-card">' +
        '<div class="card-head"><span class="card-title">连接状态</span><span class="led ' + (conn.running ? 'online' : 'off') + '"></span></div>' +
        '<div class="card-sub">' + (conn.running ? 'WebUI 服务运行中' : 'WebUI 服务未启动') + '</div>' +
        '<div class="conn-url ' + (conn.url ? '' : 'empty') + '">' + esc(conn.url || '未启动 WebUI 服务') + '</div>' +
        '<div class="info-list bottom">' +
          '<div class="info-row"><span class="k">监听地址</span><span class="v mono">' + esc(conn.bindHost || '—') + ':' + (conn.port || '—') + '</span></div>' +
          '<div class="info-row"><span class="k">监听范围</span><span class="v">' + (conn.bindAll ? '所有网卡' : '仅局域网') + '</span></div>' +
        '</div>' +
      '</article>' +

      '<article class="dash-card bento-2x1">' +
        '<div class="card-head"><span class="card-title">手机存储</span><span class="card-note">' + (storage.total > 0 ? storagePct + '%' : '—') + '</span></div>' +
        '<div class="meter-line"><div class="meter"><div class="fill" id="storageBar"></div></div></div>' +
        '<div class="info-list spaced">' +
          '<div class="info-row"><span class="k">已用 / 总量</span><span class="v mono">' + fmtBytes(storage.used) + ' / ' + fmtBytes(storage.total) + '</span></div>' +
          '<div class="info-row"><span class="k">可用空间</span><span class="v mono">' + fmtBytes(storage.free) + '</span></div>' +
          '<div class="info-row"><span class="k">运行内存</span><span class="v mono">' + fmtBytes(ram.used) + ' / ' + fmtBytes(ram.total) + (ram.total > 0 ? ' · ' + ramPct + '%' : '') + '</span></div>' +
        '</div>' +
      '</article>' +

      '<article class="dash-card bento-2x1">' +
        '<div class="card-head">' +
          '<span class="card-title">最近名片</span>' +
          '<button type="button" class="link-btn" id="dashGoCards">全部名片 ›</button>' +
        '</div>' +
        '<div class="recent-grid">' + recentHtml + '</div>' +
      '</article>' +

      '<article class="dash-card bento-2x1">' +
        '<div class="card-head"><span class="card-title">设备信息</span><span class="card-note">系统</span></div>' +
        '<div class="info-list">' +
          '<div class="info-row"><span class="k">设备型号</span><span class="v">' + esc((sys.manufacturer || '') + ' ' + (sys.model || '—')) + '</span></div>' +
          '<div class="info-row"><span class="k">Android 版本</span><span class="v mono">' + esc(sys.android || '—') + ' (API ' + esc(sys.sdk || '—') + ')</span></div>' +
          '<div class="info-row"><span class="k">设备代号</span><span class="v mono">' + esc(sys.device || '—') + '</span></div>' +
          '<div class="info-row"><span class="k">运行时间</span><span class="v mono">' + fmtUptime(sys.uptimeMs) + '</span></div>' +
          '<div class="info-row"><span class="k">应用版本</span><span class="v mono">v' + esc(sys.appVersion || '1.0') + '</span></div>' +
          '<div class="info-row"><span class="k">WebUI 端口</span><span class="v mono">' + esc(conn.port || '—') + '</span></div>' +
        '</div>' +
      '</article>';

    hydrateImages(box);

    if (window.MiniMotion) {
      MiniMotion.countUp($('#hudCards'), cards.length);
      MiniMotion.bar($('#batteryBar'), level == null ? 0 : level);
      MiniMotion.bar($('#storageBar'), storagePct);
      MiniMotion.stagger($$('.dash-card', box), 55);
    }

    const goCards = $('#dashGoCards');
    if (goCards) goCards.addEventListener('click', function () { switchTab('cards'); });
    $$('[data-dash-card]', box).forEach(function (el) {
      el.addEventListener('click', function () {
        const card = state.cards.find(function (c) { return c.id === el.dataset.dashCard; });
        openCardForm(card || { id: el.dataset.dashCard });
      });
    });
  }

  // ---------------------------------------------------------------------------
  // 联系人列表
  // ---------------------------------------------------------------------------

  function renderContactList() {
    const box = $('#contactList');
    const q = state.contactSearch.trim().toLowerCase();
    const items = state.contacts.filter(function (c) {
      if (!q) return true;
      const links = (c.links || []).map(function (l) { return l.category + ' ' + l.url; }).join(' ');
      return (c.name || '').toLowerCase().indexOf(q) >= 0 ||
        links.toLowerCase().indexOf(q) >= 0 ||
        (c.status || '').toLowerCase().indexOf(q) >= 0;
    });
    if (!items.length) {
      box.innerHTML = '<div class="empty small">暂无匹配的联系人</div>';
      return;
    }
    box.innerHTML = items.map(function (c) {
      const cats = [];
      (c.links || []).forEach(function (l) {
        if (cats.indexOf(l.category) < 0) cats.push(l.category);
      });
      const catLine = cats.slice(0, 3).join(' · ') + (cats.length > 3 ? ' 等' : '');
      return '<div class="list-item ' + (c.id === state.selectedContactId ? 'active' : '') + '" data-id="' + esc(c.id) + '">' +
        '<div class="item-main">' +
          '<div class="item-title"><span class="name">' + esc(c.name) + '</span><span class="' + statusClass(c.status) + '">' + esc(c.status) + '</span></div>' +
          '<div class="muted small">' + c.cardCount + ' 张名片 · ' + (c.links || []).length + ' 条联系信息' + (catLine ? ' · ' + esc(catLine) : '') + '</div>' +
          '<div class="recent-meta">更新于 ' + fmtDateMono(c.updatedAt) + '</div>' +
        '</div>' +
        '<span class="chev">›</span>' +
      '</div>';
    }).join('');
    $$('#contactList .list-item').forEach(function (el) {
      el.addEventListener('click', function () { selectContact(el.dataset.id); });
    });
  }

  async function selectContact(id, silent) {
    if (state.selectedContactId !== id) state.timelineSearch = '';
    state.selectedContactId = id;
    renderContactList();
    try {
      const contact = await api('/api/contacts/' + encodeURIComponent(id));
      state.currentContact = contact;
      renderContactDetail(contact);
    } catch (e) {
      if (!silent) toast(e.message, true);
    }
  }

  // ---------------------------------------------------------------------------
  // 时间线渲染
  // ---------------------------------------------------------------------------

  const TYPE_META = {
    card: { badge: '名片', cls: 'cyan', label: '名片版本', tone: 'cyan' },
    friend: { badge: '好友', cls: 'green', label: '扩列成为好友', tone: 'green' },
    anniversary: { badge: '纪念日', cls: 'amber', label: '纪念日', tone: 'amber' },
    photo: { badge: '纪念图片', cls: 'pink', label: '纪念图片', tone: 'pink' },
  };

  function renderTimeline(contact) {
    const box = $('#timelineBox');
    if (!box) return;
    const all = contact.timeline || [];
    const cardsById = {};
    (contact.cards || []).forEach(function (c) { cardsById[c.id] = c; });
    const milestoneById = {};
    (contact.milestones || []).forEach(function (m) { milestoneById[m.id] = m; });

    const cardVer = {};
    (contact.cards || []).slice().sort(function (a, b) { return a.createdAt - b.createdAt; }).forEach(function (c, i) {
      cardVer[c.id] = i + 1;
    });

    const q = state.timelineSearch.trim().toLowerCase();
    const nodes = all.filter(function (n) {
      if (!q) return true;
      const meta = TYPE_META[n.type] || { label: n.type };
      const card = n.cardId ? cardsById[n.cardId] : null;
      const milestone = n.milestoneId ? milestoneById[n.milestoneId] : null;
      const haystack = [
        n.title, n.subtitle, n.story || '', milestone ? (milestone.story || '') : '',
        meta.label, meta.badge, n.type,
        fmtDate(n.date), dayKey(n.date),
        card ? card.event : '',
        card ? (card.links || []).map(function (l) { return l.category + ' ' + l.url; }).join(' ') : '',
      ].join(' ').toLowerCase();
      return haystack.indexOf(q) >= 0;
    });

    if (!nodes.length) {
      box.innerHTML = '<div class="tl-empty">' + (q ? '没有匹配的时间线节点' : '暂无时间线节点') + '</div>';
      return;
    }

    const groups = [];
    const groupIndex = {};
    nodes.forEach(function (n) {
      const key = dayKey(n.date);
      if (groupIndex[key] == null) {
        groupIndex[key] = groups.length;
        groups.push({ key: key, date: n.date, nodes: [] });
      }
      groups[groupIndex[key]].nodes.push(n);
    });

    let seq = 0;
    const html = groups.map(function (g) {
      const nodeHtml = g.nodes.map(function (n) {
        const nodeHtmlStr = timelineNodeHtml(n, contact, cardsById, milestoneById, cardVer, seq % 2 === 0 ? 'left' : 'right');
        seq++;
        return nodeHtmlStr;
      }).join('');
      return '<div class="timeline-group">' +
        '<div class="timeline-date"><span class="date-chip">' + esc(fmtDateMono(g.date)) + '</span>' +
        '<span class="date-count">' + g.nodes.length + ' 个节点</span></div>' +
        '<div class="timeline-axis">' + nodeHtml + '</div>' +
      '</div>';
    }).join('');

    box.innerHTML = html;
    hydrateImages(box);
    setupTimelineReveal(box);
    $$('[data-tl-card]', box).forEach(function (btn) {
      btn.addEventListener('click', function () {
        const card = state.cards.find(function (c) { return c.id === btn.dataset.tlCard; });
        switchTab('cards');
        openCardForm(card || { id: btn.dataset.tlCard });
      });
    });
  }

  let timelineObserver = null;

  function setupTimelineReveal(box) {
    const nodes = $$('.tl-node', box);
    if (timelineObserver) { timelineObserver.disconnect(); timelineObserver = null; }
    if (!nodes.length) return;
    if (!('IntersectionObserver' in window) || window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
      nodes.forEach(function (n) { n.classList.add('tl-visible'); });
      return;
    }
    nodes.forEach(function (n) { n.classList.add('tl-reveal'); });
    timelineObserver = new IntersectionObserver(function (entries) {
      const visible = entries.filter(function (e) { return e.isIntersecting; });
      visible.forEach(function (entry, i) {
        const el = entry.target;
        el.style.setProperty('--reveal-delay', (i * 70) + 'ms');
        el.classList.add('tl-visible');
        timelineObserver.unobserve(el);
      });
    }, { rootMargin: '0px 0px -8% 0px', threshold: 0.05 });
    nodes.forEach(function (n) { timelineObserver.observe(n); });
  }

  function timelineNodeHtml(node, contact, cardsById, milestoneById, cardVer, side) {
    const meta = TYPE_META[node.type] || { badge: '节点', cls: 'ghost', label: '节点', tone: '' };
    const card = node.cardId ? cardsById[node.cardId] : null;
    const ms = node.milestoneId ? milestoneById[node.milestoneId] : null;
    let badge = meta.badge;
    if (node.type === 'card' && card) badge = '第 ' + (cardVer[card.id] || 1) + ' 版';

    const tags = [];
    if (node.type === 'card' && card) {
      tags.push({ text: card.event || '未填展会', tone: 'cyan' });
      if (card.backUrl) tags.push({ text: '双面', tone: '' });
      tags.push({ text: (card.links || []).length + ' 条联系', tone: '' });
    } else if (node.type === 'friend') {
      tags.push({ text: '已扩列', tone: 'green' });
    } else if (node.type === 'anniversary') {
      tags.push({ text: '纪念日', tone: 'amber' });
    } else if (node.type === 'photo') {
      tags.push({ text: '纪念图片', tone: 'pink' });
    }
    tags.push({ text: meta.label, tone: '' });

    const story = String(node.story || (ms && ms.story) || '').trim();
    let detail = '';
    if (story) {
      detail += '<div class="tl-story">' + esc(story) + '</div>';
    }
    detail += '<div class="tl-sub">' + esc(node.subtitle || '') + '</div>';
    if (node.type === 'card' && card && card.frontUrl) {
      detail += '<div class="tl-image"><img data-src="' + esc(card.frontUrl) + '" alt=""></div>';
    }
    if (ms && ms.imageUrl) {
      detail += '<div class="tl-image"><img data-src="' + esc(ms.imageUrl) + '" alt=""></div>';
    }
    if (node.type === 'card' && card) {
      detail += '<div class="tl-actions"><button type="button" class="ghost small" data-tl-card="' + esc(card.id) + '">在名片页打开 ›</button></div>';
    }

    return '<div class="tl-node ' + side + '" data-type="' + esc(node.type) + '">' +
      '<div class="tl-card">' +
        '<span class="slant-badge ' + meta.cls + '"><span>' + esc(badge) + '</span></span>' +
        '<div class="tl-title">' + esc(node.title) + '</div>' +
        '<div class="tl-meta">' + esc(fmtDateTime(node.date)) + ' · ' + esc(meta.label) + '</div>' +
        '<div class="tl-tags">' + tags.map(function (t) {
          return '<span class="tag ' + t.tone + '">' + esc(t.text) + '</span>';
        }).join('') + '</div>' +
        '<div class="tl-details">' +
          '<div class="tl-details-hint">悬停展开详情</div>' +
          '<div class="tl-details-clip">' +
            '<div class="tl-details-body">' + detail + '</div>' +
          '</div>' +
        '</div>' +
      '</div>' +
    '</div>';
  }

  // ---------------------------------------------------------------------------
  // 联系人详情
  // ---------------------------------------------------------------------------

  function renderContactDetail(contact) {
    const box = $('#contactDetail');
    if (!contact) {
      box.innerHTML = '<div class="empty">选择左侧联系人查看和编辑</div>';
      return;
    }
    const cards = contact.cards || [];
    const milestones = contact.milestones || [];
    const links = contact.links || [];

    const linkHtml = links.length
      ? links.map(function (l) {
          return '<div class="link-row"><span class="tag cyan">' + esc(l.category) + '</span>' +
            '<a href="' + esc(l.url) + '" target="_blank" rel="noopener noreferrer">' + esc(l.url) + '</a></div>';
        }).join('')
      : '<div class="muted small">暂无联系方式</div>';

    const cardsHtml = cards.length
      ? '<div class="mini-cards">' + cards.map(function (c) {
          return '<div class="mini-card" data-edit-card="' + esc(c.id) + '">' +
            cardThumbHtml(c, 'thumb') +
            '<div class="mini-info">' +
              '<strong>' + esc(c.name) + '</strong>' +
              '<span class="muted small">' + esc(c.event || '未填写展会') + ' · ' + fmtDate(c.createdAt) + '</span>' +
              '<span class="muted small">' + (c.links || []).length + ' 条联系信息</span>' +
            '</div>' +
          '</div>';
        }).join('') + '</div>'
      : '<div class="muted small">该联系人还没有名片</div>';

    const msHtml = milestones.length
      ? milestones.map(function (m) {
          return '<div class="milestone-row" data-mid="' + esc(m.id) + '">' +
            (m.imageUrl ? '<div class="thumb small"><img data-src="' + esc(m.imageUrl) + '" alt=""></div>' : '') +
            '<div class="ms-info">' +
              '<strong>' + esc(m.title) + '</strong>' +
              '<span class="muted small">' + (m.kind === 'photo' ? '纪念图片' : '纪念日') + ' · ' + fmtDate(m.date) + '</span>' +
              (m.story ? '<span class="muted small ms-story-preview">' + esc(m.story.length > 60 ? m.story.slice(0, 60) + '…' : m.story) + '</span>' : '') +
            '</div>' +
            '<div class="ms-actions">' +
              '<button type="button" class="ghost small ms-edit">编辑</button>' +
              '<button type="button" class="ghost small danger ms-del">删除</button>' +
            '</div>' +
          '</div>';
        }).join('')
      : '<div class="muted small">还没有纪念日或纪念图片</div>';

    box.innerHTML =
      '<div class="detail-head">' +
        '<div>' +
          '<h2>' + esc(contact.name) + '</h2>' +
          '<div class="muted small">创建于 ' + fmtDate(contact.createdAt) + ' · 更新于 ' + fmtDate(contact.updatedAt) + '</div>' +
        '</div>' +
        '<span class="' + statusClass(contact.status) + '">' + esc(contact.status) + '</span>' +
      '</div>' +

      '<section class="detail-section">' +
        '<h3>联系人资料</h3>' +
        '<form id="contactForm" class="form-grid">' +
          '<label>联系人名称<input id="cfContactEditName" required value="' + esc(contact.name) + '"></label>' +
          '<label>扩列状态<input id="cfContactEditStatus" data-suggest="status" value="' + esc(contact.status) + '" placeholder="未扩列 / 已扩列 / 已失效"></label>' +
          '<label>扩列成为好友日期<input id="cfContactEditExpandedAt" type="date" value="' + (contact.expandedAt ? msToDateInput(contact.expandedAt) : '') + '"></label>' +
          '<div class="row-actions"><button type="submit" class="primary">保存联系人</button></div>' +
        '</form>' +
      '</section>' +

      '<section class="detail-section">' +
        '<h3>联系方式 <span class="small">去重后 ' + links.length + ' 条</span></h3>' +
        linkHtml +
      '</section>' +

      '<section class="detail-section">' +
        '<div class="detail-section-head">' +
          '<h3>名片版本 <span class="small">' + cards.length + ' 张</span></h3>' +
          '<button type="button" class="ghost small" id="newCardForContactBtn">＋ 为该联系人新建名片</button>' +
        '</div>' +
        cardsHtml +
      '</section>' +

      '<section class="detail-section" id="timelineSection">' +
        '<div class="detail-section-head">' +
          '<h3>时间线 <span class="small">' + ((contact.timeline || []).length) + ' 个节点</span></h3>' +
          '<input id="timelineSearch" class="search search-inline" placeholder="筛选时间线节点（ / 聚焦）" value="' + esc(state.timelineSearch) + '">' +
        '</div>' +
        '<div id="timelineBox" class="timeline-wrap"></div>' +
      '</section>' +

      '<section class="detail-section">' +
        '<details class="mgmt-details">' +
          '<summary>添加时间节点</summary>' +
          '<div id="milestoneList">' + msHtml + '</div>' +
          '<div class="sub-card">' +
            '<h4>添加时间节点</h4>' +
            '<form id="milestoneForm" class="form-grid">' +
              '<label>名称<input id="msTitle" placeholder="例如：相识纪念日"></label>' +
              '<label>类型<select id="msKind"><option value="anniversary">自定义纪念日</option><option value="photo">纪念图片</option></select></label>' +
              '<label>日期<input id="msDate" type="date" required value="' + msToDateInput(Date.now()) + '"></label>' +
              '<label>详情故事（可选）<textarea id="msStory" rows="3" placeholder="写下这一天想记住的事"></textarea></label>' +
              '<label id="msImageWrap" class="hidden">纪念图片<input id="msImage" type="file" accept="image/*"></label>' +
              '<div class="row-actions"><button type="submit" class="primary">添加到时间线</button></div>' +
            '</form>' +
          '</div>' +
        '</details>' +
      '</section>';

    hydrateImages(box);
    initSuggestions(box);
    renderTimeline(contact);

    const tlSearch = $('#timelineSearch');
    if (tlSearch) {
      tlSearch.addEventListener('input', function () {
        state.timelineSearch = tlSearch.value;
        renderTimeline(contact);
      });
    }

    $('#contactForm').addEventListener('submit', async function (ev) {
      ev.preventDefault();
      const payload = {
        name: $('#cfContactEditName').value.trim(),
        status: $('#cfContactEditStatus').value.trim() || '未扩列',
        expandedAt: dateInputToMs($('#cfContactEditExpandedAt').value),
      };
      try {
        const updated = await api('/api/contacts/' + encodeURIComponent(contact.id), { method: 'PUT', body: payload });
        state.currentContact = updated;
        toast('联系人已保存');
        await refreshAll();
        renderContactDetail(updated);
      } catch (e) {
        toast(e.message, true);
      }
    });

    $$('[data-edit-card]', box).forEach(function (el) {
      el.addEventListener('click', function () {
        const card = state.cards.find(function (c) { return c.id === el.dataset.editCard; });
        openCardForm(card || { id: el.dataset.editCard });
      });
    });

    $('#newCardForContactBtn').addEventListener('click', function () {
      switchTab('cards');
      openCardForm(null, contact.id);
    });

    $('#msKind').addEventListener('change', function () {
      $('#msImageWrap').classList.toggle('hidden', $('#msKind').value !== 'photo');
    });

    $('#milestoneForm').addEventListener('submit', async function (ev) {
      ev.preventDefault();
      const kind = $('#msKind').value;
      const title = $('#msTitle').value.trim() || (kind === 'photo' ? '纪念图片' : '纪念日');
      const date = dateInputToMs($('#msDate').value);
      if (!date) { toast('请选择日期', true); return; }
      const payload = { title: title, date: date, kind: kind, story: $('#msStory').value.trim() };
      try {
        if (kind === 'photo') {
          const file = requireImageFile($('#msImage').files[0]);
          if (!file) { toast('纪念图片节点需要上传一张图片', true); return; }
          payload.imageBase64 = await fileToDataUrl(file);
        }
        const updated = await api('/api/contacts/' + encodeURIComponent(contact.id) + '/milestones', { method: 'POST', body: payload });
        state.currentContact = updated;
        toast('已添加到时间线');
        await refreshAll();
        renderContactDetail(updated);
      } catch (e) {
        toast(e.message, true);
      }
    });

    $$('.milestone-row', box).forEach(function (row) {
      const mid = row.dataset.mid;
      const m = milestones.find(function (x) { return x.id === mid; });
      $('.ms-del', row).addEventListener('click', async function () {
        if (!confirm('确定删除「' + (m ? m.title : '') + '」？')) return;
        try {
          const updated = await api('/api/contacts/' + encodeURIComponent(contact.id) + '/milestones/' + encodeURIComponent(mid), { method: 'DELETE' });
          state.currentContact = updated;
          toast('已删除');
          await refreshAll();
          renderContactDetail(updated);
        } catch (e) {
          toast(e.message, true);
        }
      });
      $('.ms-edit', row).addEventListener('click', function () {
        if (m) openMilestoneEditModal(contact, m);
      });
    });
  }

  function openMilestoneEditModal(contact, m) {
    const kindLabel = m.kind === 'photo' ? '纪念图片' : '自定义纪念日';
    openModal('编辑' + kindLabel,
      '<form id="msEditForm" class="form-grid">' +
        '<label>名称<input id="msEditTitle" value="' + esc(m.title) + '"></label>' +
        '<label>日期<input id="msEditDate" type="date" required value="' + msToDateInput(m.date) + '"></label>' +
        '<label>详情故事（可选）<textarea id="msEditStory" rows="4" placeholder="写下这一天想记住的事">' + esc(m.story || '') + '</textarea></label>' +
        '<div class="row-actions">' +
          '<button type="button" id="msEditCancel" class="soft">取消</button>' +
          '<button type="submit" class="primary">保存修改</button>' +
        '</div>' +
      '</form>');
    $('#msEditCancel').addEventListener('click', closeModal);
    $('#msEditForm').addEventListener('submit', async function (ev) {
      ev.preventDefault();
      const title = $('#msEditTitle').value.trim();
      const date = dateInputToMs($('#msEditDate').value);
      const story = $('#msEditStory').value.trim();
      if (!date) { toast('日期格式不正确', true); return; }
      try {
        const updated = await api('/api/contacts/' + encodeURIComponent(contact.id) + '/milestones/' + encodeURIComponent(m.id), {
          method: 'PUT',
          body: { title: title, date: date, story: story },
        });
        state.currentContact = updated;
        closeModal();
        toast('节点已更新');
        await refreshAll();
        renderContactDetail(updated);
      } catch (e) {
        toast(e.message, true);
      }
    });
  }

  // ---------------------------------------------------------------------------
  // 名片列表
  // ---------------------------------------------------------------------------

  const QR_ICON_SVG = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' +
    '<rect x="3" y="3" width="5" height="5" rx="1"/><rect x="16" y="3" width="5" height="5" rx="1"/><rect x="3" y="16" width="5" height="5" rx="1"/>' +
    '<path d="M21 16h-3a2 2 0 0 0-2 2v3"/><path d="M21 21v.01"/><path d="M12 7v3a2 2 0 0 1-2 2H7"/><path d="M3 12h.01"/>' +
    '<path d="M12 3h.01"/><path d="M12 16v.01"/><path d="M16 12h1"/><path d="M21 12v.01"/><path d="M12 21v-1"/></svg>';

  /** 名片缩略图：有背面时交叠显示正反面，悬停哪张哪张置顶（样式见 .has-stack） */
  function cardThumbHtml(c, cls) {
    const base = cls || 'card-thumb';
    if (c.backUrl) {
      return '<div class="' + base + ' has-stack">' +
        '<div class="stack-layer back"><img data-src="' + esc(c.backUrl) + '" alt=""></div>' +
        '<div class="stack-layer front"><img data-src="' + esc(c.frontUrl) + '" alt=""></div>' +
      '</div>';
    }
    return '<div class="' + base + '"><img data-src="' + esc(c.frontUrl) + '" alt=""></div>';
  }

  function renderCardList() {
    const box = $('#cardList');
    if (!state.cards.length) {
      box.innerHTML = '<div class="empty">还没有名片，点击右上角新建名片</div>';
      return;
    }
    box.innerHTML = state.cards.map(function (c) {
      return '<div class="card-item" data-id="' + esc(c.id) + '">' +
        cardThumbHtml(c) +
        '<div class="card-meta">' +
          '<div class="card-name">' + esc(c.name || '未命名名片') + '</div>' +
          '<div class="card-meta-line">' + esc(c.event || '未填写展会') + ' · ' + fmtDateMono(c.createdAt) + '</div>' +
          '<div class="card-meta-line">' + esc(contactName(c.contactId) || '未关联联系人') + ' · ' + (c.links || []).length + ' 条联系信息</div>' +
        '</div>' +
      '</div>';
    }).join('');
    hydrateImages(box);
    if (window.MiniMotion) MiniMotion.stagger($$('.card-item', box), 45);
    $$('#cardList .card-item').forEach(function (el) {
      el.addEventListener('click', function () {
        const card = state.cards.find(function (c) { return c.id === el.dataset.id; });
        if (card) openCardForm(card);
      });
    });
  }

  // ---------------------------------------------------------------------------
  // 弹窗 / 表单
  // ---------------------------------------------------------------------------

  // ---------------------------------------------------------------------------
  // 下拉联想菜单（替代浏览器原生 datalist）
  // ---------------------------------------------------------------------------

  const COMBO_OPTIONS = {
    status: function () { return ['未扩列', '已扩列', '已失效']; },
    category: function () {
      return ['QQ', '微信', '哔哩哔哩', '小红书', '微博', '抖音', '淘宝', '京东', '知乎', '网易云音乐', '支付宝', '钉钉', '领英', 'GitHub', '网页'];
    },
    event: function () {
      const list = [];
      state.cards.forEach(function (c) {
        const ev = (c.event || '').trim();
        if (ev && list.indexOf(ev) < 0) list.push(ev);
      });
      return list;
    },
    contact: function () {
      return state.contacts.map(function (c) { return c.name; });
    },
  };

  let comboMenuEl = null;
  let activeCombo = null;

  function closeComboMenu() {
    activeCombo = null;
    if (comboMenuEl) comboMenuEl.classList.add('hidden');
  }

  function ensureComboMenu() {
    if (comboMenuEl) return comboMenuEl;
    comboMenuEl = document.createElement('div');
    comboMenuEl.className = 'combo-menu hidden';
    document.body.appendChild(comboMenuEl);
    comboMenuEl.addEventListener('mousedown', function (ev) { ev.preventDefault(); });
    comboMenuEl.addEventListener('click', function (ev) {
      const btn = ev.target.closest ? ev.target.closest('.combo-option') : null;
      if (!btn || !activeCombo) return;
      activeCombo.select(btn.dataset.value);
    });
    document.addEventListener('mousedown', function (ev) {
      if (!activeCombo) return;
      if (ev.target === activeCombo.input || comboMenuEl.contains(ev.target)) return;
      closeComboMenu();
    });
    window.addEventListener('scroll', function () { if (activeCombo) closeComboMenu(); }, true);
    window.addEventListener('resize', function () { if (activeCombo) closeComboMenu(); });
    return comboMenuEl;
  }

  function attachSuggestions(input, getOptions) {
    if (!input || input.dataset.comboReady) return;
    input.dataset.comboReady = '1';
    let currentItems = [];
    let activeIndex = -1;

    function highlight() {
      $$('.combo-option', comboMenuEl).forEach(function (el, i) {
        el.classList.toggle('active', i === activeIndex);
        if (i === activeIndex && el.scrollIntoView) el.scrollIntoView({ block: 'nearest' });
      });
    }

    function hide() {
      if (activeCombo && activeCombo.input === input) closeComboMenu();
    }

    function show(filter) {
      const opts = getOptions() || [];
      const q = filter ? input.value.trim().toLowerCase() : '';
      const items = q ? opts.filter(function (v) { return v.toLowerCase().indexOf(q) >= 0; }) : opts;
      if (!items.length) { hide(); return; }
      ensureComboMenu();
      currentItems = items;
      activeIndex = -1;
      comboMenuEl.innerHTML = items.map(function (v) {
        return '<button type="button" class="combo-option" data-value="' + esc(v) + '">' + esc(v) + '</button>';
      }).join('');
      const rect = input.getBoundingClientRect();
      const maxHeight = 220;
      const spaceBelow = window.innerHeight - rect.bottom - 12;
      const spaceAbove = rect.top - 12;
      const menuH = Math.min(items.length * 34 + 8, maxHeight);
      let top = rect.bottom + 4;
      if (spaceBelow < menuH && spaceAbove > spaceBelow) {
        top = Math.max(8, rect.top - menuH - 4);
      }
      comboMenuEl.style.left = rect.left + 'px';
      comboMenuEl.style.top = top + 'px';
      comboMenuEl.style.width = rect.width + 'px';
      comboMenuEl.style.maxHeight = Math.max(80, Math.min(maxHeight, Math.max(spaceBelow, spaceAbove))) + 'px';
      comboMenuEl.classList.remove('hidden');
      activeCombo = {
        input: input,
        select: function (value) {
          input.value = value;
          closeComboMenu();
        },
      };
    }

    input.addEventListener('focus', function () { show(false); });
    input.addEventListener('click', function () { show(false); });
    input.addEventListener('input', function () { show(true); });
    input.addEventListener('keydown', function (ev) {
      if (!activeCombo || activeCombo.input !== input || comboMenuEl.classList.contains('hidden')) {
        if (ev.key === 'ArrowDown') { ev.preventDefault(); show(true); }
        return;
      }
      if (ev.key === 'ArrowDown' || ev.key === 'ArrowUp') {
        ev.preventDefault();
        if (!currentItems.length) return;
        activeIndex = ev.key === 'ArrowDown'
          ? (activeIndex + 1) % currentItems.length
          : (activeIndex <= 0 ? currentItems.length - 1 : activeIndex - 1);
        highlight();
      } else if (ev.key === 'Enter') {
        if (activeIndex >= 0 && currentItems[activeIndex] != null) {
          ev.preventDefault();
          activeCombo.select(currentItems[activeIndex]);
        }
      } else if (ev.key === 'Escape') {
        ev.preventDefault();
        ev.stopPropagation();
        hide();
      }
    });
    input.addEventListener('blur', function () {
      setTimeout(function () { if (activeCombo && activeCombo.input === input) closeComboMenu(); }, 120);
    });
  }

  function initSuggestions(root) {
    $$('[data-suggest]', root).forEach(function (input) {
      const getOptions = COMBO_OPTIONS[input.dataset.suggest];
      if (getOptions) attachSuggestions(input, getOptions);
    });
  }

  let modalCloseTimer = null;
  let modalCloseHandler = null;

  function runModalCloseHandler() {
    const handler = modalCloseHandler;
    modalCloseHandler = null;
    if (handler) {
      try { handler(); } catch (e) { /* ignore */ }
    }
  }

  function openModal(title, html, options) {
    const opts = options || {};
    const modal = $('#modal');
    if (modalCloseTimer) { clearTimeout(modalCloseTimer); modalCloseTimer = null; }
    runModalCloseHandler();
    modalCloseHandler = opts.onClose || null;
    const box = $('.modal-box', modal);
    if (box) box.classList.toggle('wide', !!opts.wide);
    modal.classList.remove('open');
    modal.classList.remove('hidden');
    $('#modalTitle').textContent = title;
    $('#modalBody').innerHTML = html;
    void modal.offsetWidth;
    modal.classList.add('open');
    initSuggestions($('#modalBody'));
  }

  function closeModal() {
    const modal = $('#modal');
    if (!modal || modal.classList.contains('hidden')) return;
    closeComboMenu();
    runModalCloseHandler();
    modal.classList.remove('open');
    if (modalCloseTimer) clearTimeout(modalCloseTimer);
    modalCloseTimer = setTimeout(function () {
      modalCloseTimer = null;
      if (modal.classList.contains('open')) return;
      modal.classList.add('hidden');
      $('#modalBody').innerHTML = '';
    }, 220);
  }

  // ---------------------------------------------------------------------------
  // 二维码识别弹窗（图片标注 + 点选/框选补充识别 + 联系方式编辑）
  // ---------------------------------------------------------------------------

  let qrDrag = null;
  let qrModalTimer = null;

  function openQrModalShell(title) {
    const modal = $('#qrModal');
    if (!modal) return;
    if (qrModalTimer) { clearTimeout(qrModalTimer); qrModalTimer = null; }
    $('#qrModalTitle').textContent = title || '二维码识别';
    modal.classList.remove('open');
    modal.classList.remove('hidden');
    void modal.offsetWidth;
    modal.classList.add('open');
  }

  function closeQrModal() {
    if (!state.qrEditorOpen && !state.qrEditorCtx) return;
    const modal = $('#qrModal');
    const ctx = state.qrEditorCtx;
    const qrBody = $('#qrModalBody');
    if (qrBody && document.activeElement && qrBody.contains(document.activeElement)) {
      try { document.activeElement.blur(); } catch (e) { /* ignore */ }
    }
    state.qrEditorOpen = false;
    state.qrEditorCtx = null;
    state.qrRenderDeferred = false;
    qrDrag = null;
    if (ctx && typeof ctx.onChange === 'function') {
      try { ctx.onChange(); } catch (e) { /* ignore */ }
    }
    if (!modal) return;
    modal.classList.remove('open');
    if (qrModalTimer) clearTimeout(qrModalTimer);
    qrModalTimer = setTimeout(function () {
      qrModalTimer = null;
      if (modal.classList.contains('open')) return;
      modal.classList.add('hidden');
      $('#qrModalBody').innerHTML = '';
    }, 220);
  }

  function openQrEditor(opts) {
    const images = (opts.images || []).filter(Boolean);
    if (!images.length) return;
    state.qrEditorCtx = {
      images: images,
      links: opts.links || [],
      onChange: opts.onChange || function () {},
    };
    state.qrEditorOpen = true;
    state.qrRenderDeferred = false;
    openQrModalShell(opts.title || '二维码识别');
    Promise.all(images.map(function (img) { return ensureImageUrl(img); })).then(function () {
      if (!state.qrEditorOpen) return;
      renderQrEditor();
      images.forEach(function (img) {
        if (!img.detected && !img.busy) queueAutoDetect(img);
      });
    }).catch(function (e) {
      toast((e && e.message) || '图片加载失败', true);
      closeQrModal();
    });
  }

  function renderQrEditor() {
    if (!state.qrEditorOpen || !state.qrEditorCtx) return;
    const ctx = state.qrEditorCtx;
    const body = $('#qrModalBody');
    if (!body) return;
    const links = ctx.links || [];
    withFocusPreserved(function () {
      const imagesHtml = ctx.images.map(function (img) {
        const boxes = links.filter(function (l) {
          return l.image === img.side && l.rect;
        }).map(function (l) {
          const r = l.rect;
          const left = clamp01(r.left) * 100;
          const top = clamp01(r.top) * 100;
          const w = Math.max(0, clamp01(r.right) - clamp01(r.left)) * 100;
          const h = Math.max(0, clamp01(r.bottom) - clamp01(r.top)) * 100;
          return '<div class="qr-box" data-link-id="' + esc(l.id) + '" style="left:' + left.toFixed(2) + '%;top:' + top.toFixed(2) + '%;width:' + w.toFixed(2) + '%;height:' + h.toFixed(2) + '%">' +
            '<span class="qr-box-label">' + esc(l.category || '二维码') + '</span>' +
          '</div>';
        }).join('');
        const sideLabel = ctx.images.length > 1 ? (img.side === 'front' ? '正面' : '背面') : '';
        return '<div class="qr-image-block" data-side="' + img.side + '">' +
          (sideLabel ? '<div class="qr-image-label">' + sideLabel + '</div>' : '') +
          '<div class="qr-stage" data-side="' + img.side + '">' +
            '<img src="' + esc(img.url || '') + '" alt="" draggable="false">' +
            '<div class="qr-layer" data-side="' + img.side + '">' +
              boxes +
              '<div class="qr-drag-box hidden"></div>' +
              (img.busy ? '<div class="qr-busy-tag">识别中…</div>' : '') +
            '</div>' +
          '</div>' +
        '</div>';
      }).join('');
      const rows = links.map(function (l) {
        return '<div class="qr-link-row link-edit-row" data-link-id="' + esc(l.id) + '">' +
          '<input class="link-cat" data-role="cat" data-focus-key="qrl-cat-' + esc(l.id) + '" data-suggest="category" placeholder="类型（QQ/微信…）" value="' + esc(l.category || '') + '">' +
          '<input class="link-url" data-role="url" data-focus-key="qrl-url-' + esc(l.id) + '" placeholder="https://..." value="' + esc(l.url || '') + '">' +
          '<button type="button" class="ghost small" data-role="remove-link">✕</button>' +
        '</div>';
      }).join('');
      closeComboMenu();
      body.innerHTML =
        '<div class="qr-editor">' +
          '<div class="qr-images' + (ctx.images.length > 1 ? ' two' : '') + '">' + imagesHtml + '</div>' +
          '<div class="qr-side">' +
            '<div class="qr-hint">点按图片或拖拽框选补充识别</div>' +
            '<div class="qr-link-list">' + (rows || '<div class="muted small qr-no-links">暂无联系方式</div>') + '</div>' +
            '<button type="button" id="qrAddLink" class="ghost small">＋ 添加联系方式</button>' +
          '</div>' +
        '</div>';
      initSuggestions(body);
    });
  }

  function onQrLayerPointerDown(ev) {
    if (!state.qrEditorOpen || !state.qrEditorCtx) return;
    if (ev.target.closest && ev.target.closest('.qr-box')) return;
    const layer = ev.target.closest ? ev.target.closest('.qr-layer') : null;
    if (!layer) return;
    if (ev.button != null && ev.button !== 0) return;
    const stage = layer.closest('.qr-stage');
    const side = stage ? stage.dataset.side : '';
    const img = state.qrEditorCtx.images.find(function (x) { return x.side === side; });
    if (!img) return;
    if (img.busy) { toast('正在识别中，请稍候', true); return; }
    const rect = layer.getBoundingClientRect();
    if (rect.width <= 0 || rect.height <= 0) return;
    ev.preventDefault();
    qrDrag = {
      img: img,
      layer: layer,
      rect: rect,
      startX: ev.clientX,
      startY: ev.clientY,
      moved: false,
      pointerId: ev.pointerId,
      dragEl: layer.querySelector('.qr-drag-box'),
    };
    layer.classList.add('pressing');
    try { layer.setPointerCapture(ev.pointerId); } catch (e) { /* ignore */ }
  }

  function onQrLayerPointerMove(ev) {
    if (!qrDrag || ev.pointerId !== qrDrag.pointerId) return;
    const dx = ev.clientX - qrDrag.startX;
    const dy = ev.clientY - qrDrag.startY;
    if (!qrDrag.moved && Math.hypot(dx, dy) < 5) return;
    qrDrag.moved = true;
    ev.preventDefault();
    if (!qrDrag.dragEl) return;
    const r = qrDrag.rect;
    const left = clamp01((Math.min(qrDrag.startX, ev.clientX) - r.left) / r.width) * 100;
    const top = clamp01((Math.min(qrDrag.startY, ev.clientY) - r.top) / r.height) * 100;
    const width = clamp01(Math.abs(ev.clientX - qrDrag.startX) / r.width) * 100;
    const height = clamp01(Math.abs(ev.clientY - qrDrag.startY) / r.height) * 100;
    qrDrag.dragEl.style.left = left.toFixed(2) + '%';
    qrDrag.dragEl.style.top = top.toFixed(2) + '%';
    qrDrag.dragEl.style.width = width.toFixed(2) + '%';
    qrDrag.dragEl.style.height = height.toFixed(2) + '%';
    qrDrag.dragEl.classList.remove('hidden');
  }

  function onQrLayerPointerUp(ev) {
    if (!qrDrag || (ev && ev.pointerId != null && ev.pointerId !== qrDrag.pointerId)) return;
    const d = qrDrag;
    qrDrag = null;
    d.layer.classList.remove('pressing');
    if (d.dragEl) d.dragEl.classList.add('hidden');
    if (qrDrag === null && state.qrRenderDeferred) {
      state.qrRenderDeferred = false;
      renderQrEditor();
    }
    if (!ev || ev.type !== 'pointerup') return;
    const r = d.rect;
    const norm = function (cx, cy) {
      return {
        x: clamp01((cx - r.left) / r.width),
        y: clamp01((cy - r.top) / r.height),
      };
    };
    if (d.moved) {
      const a = norm(d.startX, d.startY);
      const b = norm(ev.clientX, ev.clientY);
      const left = Math.min(a.x, b.x);
      const right = Math.max(a.x, b.x);
      const top = Math.min(a.y, b.y);
      const bottom = Math.max(a.y, b.y);
      if (right - left < 0.01 || bottom - top < 0.01) {
        toast('框选区域太小，请重新框选', true);
        return;
      }
      manualDetectImage(d.img, 'rect', { left: left, top: top, right: right, bottom: bottom });
    } else {
      const p = norm(ev.clientX, ev.clientY);
      manualDetectImage(d.img, 'point', { x: p.x, y: p.y });
    }
  }

  function bindQrModalEvents() {
    const body = $('#qrModalBody');
    if (!body) return;
    body.addEventListener('click', function (ev) {
      if (!state.qrEditorOpen || !state.qrEditorCtx) return;
      const ctx = state.qrEditorCtx;
      const addBtn = ev.target.closest ? ev.target.closest('#qrAddLink') : null;
      if (addBtn) {
        const entry = blankLink();
        ctx.links.push(entry);
        renderQrEditor();
        const input = body.querySelector('.qr-link-row[data-link-id="' + entry.id + '"] .link-url');
        if (input) input.focus();
        if (typeof ctx.onChange === 'function') ctx.onChange();
        return;
      }
      const removeBtn = ev.target.closest ? ev.target.closest('[data-role="remove-link"]') : null;
      if (removeBtn) {
        const row = removeBtn.closest('.qr-link-row');
        const id = row ? row.dataset.linkId : '';
        const idx = ctx.links.findIndex(function (l) { return l.id === id; });
        if (idx >= 0) {
          ctx.links.splice(idx, 1);
          renderQrEditor();
          if (typeof ctx.onChange === 'function') ctx.onChange();
        }
        return;
      }
      const box = ev.target.closest ? ev.target.closest('.qr-box') : null;
      if (box) {
        const row = body.querySelector('.qr-link-row[data-link-id="' + box.dataset.linkId + '"]');
        if (row) {
          const input = row.querySelector('.link-url');
          if (input) {
            input.focus();
            input.scrollIntoView({ block: 'nearest' });
          }
        }
      }
    });
    body.addEventListener('input', function (ev) {
      if (!state.qrEditorOpen || !state.qrEditorCtx) return;
      const row = ev.target.closest ? ev.target.closest('.qr-link-row') : null;
      if (!row) return;
      const entry = state.qrEditorCtx.links.find(function (l) { return l.id === row.dataset.linkId; });
      if (!entry) return;
      const role = ev.target.dataset ? ev.target.dataset.role : '';
      if (role === 'cat') {
        entry.category = ev.target.value;
        const box = body.querySelector('.qr-box[data-link-id="' + entry.id + '"] .qr-box-label');
        if (box) box.textContent = entry.category || '二维码';
      } else if (role === 'url') {
        entry.url = ev.target.value;
      }
    });
    body.addEventListener('pointerdown', onQrLayerPointerDown);
    body.addEventListener('pointermove', onQrLayerPointerMove);
    body.addEventListener('pointerup', onQrLayerPointerUp);
    body.addEventListener('pointercancel', onQrLayerPointerUp);
  }

  // ---------------------------------------------------------------------------
  // 批量上传：多图暂存、拖动合并双面、批量建档
  // ---------------------------------------------------------------------------

  let stageDrag = null;

  function fileNameToNickname(name) {
    const base = String(name || '').replace(/\.[^.]+$/, '').trim();
    return base || '未命名';
  }

  function findBatchItem(sid) {
    if (!sid || !state.batch) return null;
    return state.batch.items.find(function (it) { return it.id === sid; }) || null;
  }

  function revokeItemImages(item) {
    if (!item) return;
    [item.front, item.back].forEach(function (img) {
      if (!img) return;
      img.removed = true;
      revokeOwnedImageUrl(img);
    });
  }

  function scheduleBatchRender() {
    if (!state.batchOpen || !state.batch) return;
    if (stageDrag && stageDrag.dragging) { state.batch.renderDeferred = true; return; }
    renderBatchGrid();
  }

  function stageLayerHtml(img, side) {
    return '<div class="stack-layer ' + side + '" data-layer="' + side + '">' +
      '<img src="' + esc(img.url || '') + '" alt="" draggable="false">' +
    '</div>';
  }

  function stageItemHtml(item) {
    const links = dedupeLinks(item.links);
    const busy = item.front.busy || (item.back && item.back.busy);
    const layers = [];
    if (item.back) layers.push(stageLayerHtml(item.back, 'back'));
    layers.push(stageLayerHtml(item.front, 'front'));
    const chips = links.slice(0, 3).map(function (l) {
      return '<span class="tag cyan">' + esc(l.category || '网页') + '</span>';
    }).join('');
    const more = links.length > 3 ? '<span class="muted small">+' + (links.length - 3) + '</span>' : '';
    const linkLine = chips
      ? '<div class="stage-links">' + chips + more + '</div>'
      : '<div class="stage-links"><span class="muted small">' + (busy ? '识别二维码中…' : '未识别到二维码') + '</span></div>';
    return '<div class="stage-item" data-sid="' + esc(item.id) + '">' +
      '<div class="stage-stack' + (item.back ? ' has-stack' : '') + '">' +
        layers.join('') +
        '<span class="stage-qr' + (busy ? ' busy' : '') + '" data-role="qr" title="识别 / 编辑二维码">' + (busy ? '识别中…' : ('⌖ ' + links.length)) + '</span>' +
        '<button type="button" class="stage-remove" data-role="remove" title="移除">✕</button>' +
        (item.back ? '<button type="button" class="stage-split" data-role="split">拆开</button>' : '') +
      '</div>' +
      '<input class="stage-name" data-role="name" data-focus-key="stage-name-' + esc(item.id) + '" value="' + esc(item.name) + '" placeholder="名片昵称">' +
      linkLine +
    '</div>';
  }

  function renderBatchGrid() {
    if (!state.batchOpen || !state.batch) return;
    const grid = $('#batchGrid');
    if (!grid) return;
    const items = state.batch.items;
    const submitBtn = $('#batchSubmit');
    if (submitBtn && !state.batch.submitting) {
      submitBtn.disabled = !items.length;
      submitBtn.textContent = items.length ? ('全部建档（' + items.length + '）') : '全部建档';
    }
    withFocusPreserved(function () {
      if (!items.length) {
        grid.innerHTML = '<div class="batch-empty" id="batchEmpty">选择图片或拖到这里</div>';
        return;
      }
      grid.innerHTML = items.map(stageItemHtml).join('');
    });
  }

  function queueBatchDetect(img) {
    queueAutoDetect(img);
  }

  function addBatchFiles(fileList) {
    if (!fileList || !fileList.length || !state.batch) return;
    let addedAny = false;
    Array.from(fileList).forEach(function (file) {
      try {
        requireImageFile(file);
      } catch (e) {
        toast(e.message, true);
        return;
      }
      const item = {
        id: 's' + (++state.batch.seq),
        name: fileNameToNickname(file.name),
        front: makeFileImage(file, 'front'),
        back: null,
        links: [],
      };
      item.front.linksRef = item.links;
      state.batch.items.push(item);
      addedAny = true;
      queueBatchDetect(item.front);
    });
    if (addedAny) renderBatchGrid();
  }

  function removeBatchItem(sid) {
    const idx = state.batch ? state.batch.items.findIndex(function (it) { return it.id === sid; }) : -1;
    if (idx < 0) return;
    const item = state.batch.items[idx];
    state.batch.items.splice(idx, 1);
    revokeItemImages(item);
    renderBatchGrid();
  }

  function mergeBatchItems(target, source) {
    if (!target || !source || target === source) return false;
    if (target.back || source.back) return false;
    const srcImg = source.front;
    srcImg.side = 'back';
    srcImg.linksRef = target.links;
    source.links.forEach(function (entry) {
      entry.image = 'back';
      const key = urlKey(entry.url);
      if (key && target.links.some(function (l) { return urlKey(l.url) === key; })) return;
      target.links.push(entry);
    });
    target.back = srcImg;
    const idx = state.batch.items.indexOf(source);
    if (idx >= 0) state.batch.items.splice(idx, 1);
    renderBatchGrid();
    return true;
  }

  function splitBatchItem(sid) {
    const idx = state.batch ? state.batch.items.findIndex(function (it) { return it.id === sid; }) : -1;
    if (idx < 0) return;
    const item = state.batch.items[idx];
    if (!item.back) return;
    const backImg = item.back;
    backImg.side = 'front';
    const newLinks = [];
    const kept = [];
    item.links.forEach(function (entry) {
      if (entry.image === 'back') {
        entry.image = 'front';
        newLinks.push(entry);
      } else {
        kept.push(entry);
      }
    });
    item.links.length = 0;
    Array.prototype.push.apply(item.links, kept);
    backImg.linksRef = newLinks;
    item.back = null;
    const newItem = {
      id: 's' + (++state.batch.seq),
      name: backImg.nameHint || '未命名',
      front: backImg,
      back: null,
      links: newLinks,
    };
    state.batch.items.splice(idx + 1, 0, newItem);
    renderBatchGrid();
  }

  function cleanupBatch() {
    if (!state.batchOpen) return;
    if (state.qrEditorOpen) closeQrModal();
    state.batchOpen = false;
    const batch = state.batch;
    state.batch = null;
    if (batch) {
      const items = batch.items || [];
      batch.items = [];
      items.forEach(function (item) {
        [item.front, item.back].forEach(function (img) {
          if (img) img.removed = true;
        });
      });
      // 等弹窗淡出后再释放预览图 URL，避免淡出瞬间图片空白
      setTimeout(function () { items.forEach(revokeItemImages); }, 260);
    }
  }

  function endStageDrag(ev) {
    if (!stageDrag || (ev && ev.pointerId != null && ev.pointerId !== stageDrag.pointerId)) return;
    const d = stageDrag;
    stageDrag = null;
    if (d.ghost) d.ghost.remove();
    d.itemEl.classList.remove('dragging');
    const targetEl = d.targetEl;
    if (targetEl) targetEl.classList.remove('drop-target');
    if (d.dragging) {
      if (targetEl && ev && ev.type === 'pointerup') {
        const target = findBatchItem(targetEl.dataset.sid);
        if (target && !target.back && !d.item.back && target !== d.item) {
          mergeBatchItems(target, d.item);
        }
      }
      if (state.batch && state.batch.renderDeferred) {
        state.batch.renderDeferred = false;
        renderBatchGrid();
      }
      return;
    }
    if (ev && ev.type === 'pointerup') {
      openQrEditorForItem(d.item.id);
    }
  }

  function openQrEditorForItem(sid) {
    const item = findBatchItem(sid);
    if (!item) return;
    const images = [item.front, item.back].filter(Boolean);
    openQrEditor({
      title: '二维码识别',
      images: images,
      links: item.links,
      onChange: function () {
        if (state.batchOpen) scheduleBatchRender();
      },
    });
  }

  function openBatchModal() {
    state.batchOpen = true;
    state.batch = { items: [], seq: 0, submitting: false, renderDeferred: false };
    const today = msToDateInput(Date.now());
    const body =
      '<div class="batch-form">' +
        '<div class="batch-toolbar">' +
          '<label class="batch-pick"><input id="batchFiles" type="file" accept="image/*" multiple><span class="primary small">＋ 选择图片</span></label>' +
          '<label class="batch-field">展会<input id="batchEvent" data-suggest="event" placeholder="如 CP30"></label>' +
          '<label class="batch-field">收录日期<input id="batchDate" type="date" value="' + today + '"></label>' +
        '</div>' +
        '<div id="batchGrid" class="batch-grid"><div class="batch-empty" id="batchEmpty">选择图片或拖到这里</div></div>' +
        '<div class="batch-actions">' +
          '<span id="batchTip" class="muted small">拖到另一张上可合并为双面名片</span>' +
          '<button type="button" id="batchCancel" class="soft">取消</button>' +
          '<button type="button" id="batchSubmit" class="primary" disabled>全部建档</button>' +
        '</div>' +
      '</div>';
    openModal('批量上传', body, { wide: true, onClose: cleanupBatch });
    const filesInput = $('#batchFiles');
    const grid = $('#batchGrid');
    filesInput.addEventListener('change', function () {
      addBatchFiles(filesInput.files);
      filesInput.value = '';
    });
    $('#batchCancel').addEventListener('click', closeModal);
    $('#batchSubmit').addEventListener('click', submitBatch);

    grid.addEventListener('click', function (ev) {
      const empty = ev.target.closest ? ev.target.closest('#batchEmpty') : null;
      if (empty) { filesInput.click(); return; }
      const removeBtn = ev.target.closest ? ev.target.closest('[data-role="remove"]') : null;
      if (removeBtn) {
        const itemEl = removeBtn.closest('.stage-item');
        removeBatchItem(itemEl ? itemEl.dataset.sid : '');
        return;
      }
      const splitBtn = ev.target.closest ? ev.target.closest('[data-role="split"]') : null;
      if (splitBtn) {
        const itemEl = splitBtn.closest('.stage-item');
        splitBatchItem(itemEl ? itemEl.dataset.sid : '');
        return;
      }
      const qrBtn = ev.target.closest ? ev.target.closest('[data-role="qr"]') : null;
      if (qrBtn) {
        const itemEl = qrBtn.closest('.stage-item');
        openQrEditorForItem(itemEl ? itemEl.dataset.sid : '');
      }
    });
    grid.addEventListener('input', function (ev) {
      if (!ev.target.classList || !ev.target.classList.contains('stage-name')) return;
      const itemEl = ev.target.closest('.stage-item');
      const item = itemEl ? findBatchItem(itemEl.dataset.sid) : null;
      if (item) item.name = ev.target.value;
    });

    grid.addEventListener('pointerdown', function (ev) {
      if (stageDrag) return;
      const stack = ev.target.closest ? ev.target.closest('.stage-stack') : null;
      if (!stack) return;
      if (ev.target.closest('button') || ev.target.closest('.stage-qr')) return;
      if (ev.button != null && ev.button !== 0) return;
      const itemEl = stack.closest('.stage-item');
      const item = itemEl ? findBatchItem(itemEl.dataset.sid) : null;
      if (!item) return;
      ev.preventDefault();
      stageDrag = {
        item: item,
        itemEl: itemEl,
        stack: stack,
        pointerId: ev.pointerId,
        startX: ev.clientX,
        startY: ev.clientY,
        dragging: false,
        ghost: null,
        targetEl: null,
        canDrag: !item.back,
      };
      try { stack.setPointerCapture(ev.pointerId); } catch (e) { /* ignore */ }
    });
    grid.addEventListener('pointermove', function (ev) {
      if (!stageDrag || ev.pointerId !== stageDrag.pointerId) return;
      const dx = ev.clientX - stageDrag.startX;
      const dy = ev.clientY - stageDrag.startY;
      if (!stageDrag.dragging) {
        if (Math.hypot(dx, dy) < 6) return;
        if (!stageDrag.canDrag) return;
        stageDrag.dragging = true;
        stageDrag.itemEl.classList.add('dragging');
        const ghost = document.createElement('div');
        ghost.className = 'drag-ghost';
        ghost.innerHTML = '<img src="' + esc(stageDrag.item.front.url) + '" alt="">';
        document.body.appendChild(ghost);
        stageDrag.ghost = ghost;
      }
      ev.preventDefault();
      if (stageDrag.ghost) {
        stageDrag.ghost.style.left = ev.clientX + 'px';
        stageDrag.ghost.style.top = ev.clientY + 'px';
      }
      const under = document.elementFromPoint(ev.clientX, ev.clientY);
      const targetEl = under && under.closest ? under.closest('.stage-item') : null;
      let target = targetEl ? findBatchItem(targetEl.dataset.sid) : null;
      if (!target || target === stageDrag.item || target.back) target = null;
      if (stageDrag.targetEl && stageDrag.targetEl !== targetEl) stageDrag.targetEl.classList.remove('drop-target');
      stageDrag.targetEl = target ? targetEl : null;
      if (stageDrag.targetEl) stageDrag.targetEl.classList.add('drop-target');
    }, { passive: false });
    grid.addEventListener('pointerup', endStageDrag);
    grid.addEventListener('pointercancel', endStageDrag);

    grid.addEventListener('dragover', function (ev) {
      if (!ev.dataTransfer || Array.from(ev.dataTransfer.types || []).indexOf('Files') < 0) return;
      ev.preventDefault();
      grid.classList.add('file-over');
    });
    grid.addEventListener('dragleave', function (ev) {
      if (!grid.contains(ev.relatedTarget)) grid.classList.remove('file-over');
    });
    grid.addEventListener('drop', function (ev) {
      if (!ev.dataTransfer || !ev.dataTransfer.files || !ev.dataTransfer.files.length) return;
      ev.preventDefault();
      grid.classList.remove('file-over');
      addBatchFiles(ev.dataTransfer.files);
    });
  }

  async function submitBatch() {
    const batch = state.batch;
    if (!batch || batch.submitting) return;
    if (!batch.items.length) { toast('请先选择图片', true); return; }
    const dateInput = $('#batchDate');
    const createdAt = dateInput ? dateInputToMs(dateInput.value) : null;
    if (!createdAt) { toast('请选择收录日期', true); return; }
    const eventInput = $('#batchEvent');
    const event = eventInput ? eventInput.value.trim() : '';
    batch.submitting = true;
    const submitBtn = $('#batchSubmit');
    const cancelBtn = $('#batchCancel');
    if (submitBtn) { submitBtn.disabled = true; submitBtn.textContent = '识别二维码中…'; }
    if (cancelBtn) cancelBtn.disabled = true;
    let created = 0;
    let failedMsg = '';
    try {
      await qrTaskChain.catch(function () {});
      const total = batch.items.length;
      while (batch.items.length) {
        const item = batch.items[0];
        if (submitBtn) submitBtn.textContent = '正在建档 ' + (created + 1) + ' / ' + total + '…';
        const name = (item.name || '').trim() || item.front.nameHint || '未命名';
        const links = dedupeLinks(item.links).map(function (l) {
          return { category: (l.category || '').trim() || '网页', url: (l.url || '').trim() };
        }).filter(function (l) { return !!l.url; });
        try {
          const payload = { name: name, event: event, createdAt: createdAt, links: links };
          payload.frontImageBase64 = await ensureImageDataUrl(item.front);
          if (item.back) payload.backImageBase64 = await ensureImageDataUrl(item.back);
          await api('/api/cards', { method: 'POST', body: payload });
        } catch (e) {
          failedMsg = '「' + name + '」建档失败：' + (e && e.message ? e.message : '未知错误');
          break;
        }
        created++;
        batch.items.shift();
        revokeItemImages(item);
        if (state.batch === batch) renderBatchGrid();
      }
      if (created > 0) await refreshAll();
      if (!batch.items.length) {
        closeModal();
        if (created > 0) toast('已建档 ' + created + ' 张名片');
      } else {
        toast(failedMsg || '部分名片未建档', true);
      }
    } catch (e) {
      toast(e.message, true);
    } finally {
      if (state.batch === batch) {
        batch.submitting = false;
        renderBatchGrid();
        if (cancelBtn) cancelBtn.disabled = false;
      }
    }
  }

  // ---------------------------------------------------------------------------
  // 名片表单
  // ---------------------------------------------------------------------------

  function linkRowHtml(l) {
    return '<div class="link-edit-row" data-link-id="' + esc(l.id) + '">' +
      '<input class="link-cat" data-role="cat" data-focus-key="fl-cat-' + esc(l.id) + '" data-suggest="category" placeholder="类型（QQ/微信…）" value="' + esc(l.category || '') + '">' +
      '<input class="link-url" data-role="url" data-focus-key="fl-url-' + esc(l.id) + '" placeholder="https://..." value="' + esc(l.url || '') + '">' +
      '<button type="button" class="ghost small remove-link">✕</button>' +
    '</div>';
  }

  function renderFormLinkRows() {
    const ctx = state.cardFormCtx;
    const box = $('#linkRows');
    if (!ctx || !box) return;
    withFocusPreserved(function () {
      if (!ctx.links.length) ctx.links.push(blankLink());
      box.innerHTML = ctx.links.map(linkRowHtml).join('');
      initSuggestions(box);
    });
  }

  function cleanupCardForm(ctx) {
    if (state.cardFormCtx === ctx) state.cardFormCtx = null;
    if (state.qrEditorOpen) closeQrModal();
    const imgs = [ctx.images.front, ctx.images.back].filter(Boolean);
    imgs.forEach(function (img) { img.removed = true; });
    setTimeout(function () { imgs.forEach(revokeOwnedImageUrl); }, 260);
  }

  function openCardQrEditor(ctx) {
    if (!ctx || state.cardFormCtx !== ctx) return;
    const images = [ctx.images.front, ctx.images.back].filter(Boolean);
    if (!images.length) { toast('请先上传名片图片', true); return; }
    openQrEditor({
      title: '二维码识别',
      images: images,
      links: ctx.links,
      onChange: function () {
        if (state.cardFormCtx === ctx) renderFormLinkRows();
      },
    });
  }

  function openCardForm(card, presetContactId) {
    const isEdit = !!(card && card.id);
    const selectedContactId = card ? (card.contactId || '') : (presetContactId || '');
    const selectedContact = state.contacts.find(function (c) { return c.id === selectedContactId; });
    const initialContactName = selectedContact ? selectedContact.name : '';
    const formCtx = {
      links: [],
      images: { front: null, back: null },
      cardId: isEdit ? card.id : null,
    };
    (card && card.links ? card.links : []).forEach(function (l) {
      formCtx.links.push({
        id: nextLocalId('l'),
        image: null,
        rect: null,
        category: l.category || '',
        url: l.url || '',
      });
    });
    if (!formCtx.links.length) formCtx.links.push(blankLink());
    if (card && card.frontUrl) formCtx.images.front = makeServerImage(card.frontUrl, 'front');
    if (card && card.backUrl) formCtx.images.back = makeServerImage(card.backUrl, 'back');
    if (formCtx.images.front) formCtx.images.front.linksRef = formCtx.links;
    if (formCtx.images.back) formCtx.images.back.linksRef = formCtx.links;
    const body =
      '<form id="cardForm" class="form-grid">' +
        '<label>名片昵称<input id="cardName" required value="' + esc(card ? card.name : '') + '" placeholder="名片上的昵称"></label>' +
        '<label>收到名片的展会<input id="cardEvent" data-suggest="event" value="' + esc(card ? card.event : '') + '" placeholder="输入一个字可联想历史展会，例如：CP30"></label>' +
        '<label>收录日期<input id="cardDate" type="date" required value="' + msToDateInput(card && card.createdAt ? card.createdAt : Date.now()) + '"></label>' +
        '<label>所属联系人<input id="cardContact" data-suggest="contact" value="' + esc(initialContactName) + '" placeholder="输入一个字可联想已有联系人，输入新名称则新建"></label>' +
        '<div class="links-editor">' +
          '<div class="links-head"><span>联系方式（可选）</span><button type="button" id="addLinkBtn" class="ghost small">＋ 添加联系方式</button></div>' +
          '<div id="linkRows"></div>' +
        '</div>' +
        '<input id="cardFront" type="file" accept="image/*" hidden>' +
        '<input id="cardBack" type="file" accept="image/*" hidden>' +
        '<div class="preview-row">' +
          '<div class="preview' + (card && card.frontUrl ? ' has-image' : '') + '" data-preview-side="front">' +
            '<img id="frontPreview" class="' + (card && card.frontUrl ? '' : 'hidden') + '" data-src="' + (card && card.frontUrl ? esc(card.frontUrl) : '') + '" alt="">' +
            '<span class="preview-hint">点击或拖拽上传正面图片</span>' +
            '<button type="button" class="preview-qr-btn ghost small' + (card && card.frontUrl ? '' : ' hidden') + '" aria-label="识别二维码" title="识别二维码">' + QR_ICON_SVG + '</button>' +
          '</div>' +
          '<div class="preview' + (card && card.backUrl ? ' has-image' : '') + '" data-preview-side="back">' +
            '<img id="backPreview" class="' + (card && card.backUrl ? '' : 'hidden') + '" data-src="' + (card && card.backUrl ? esc(card.backUrl) : '') + '" alt="">' +
            '<span class="preview-hint">点击或拖拽上传背面图片（可选）</span>' +
            '<button type="button" class="preview-qr-btn ghost small' + (card && card.backUrl ? '' : ' hidden') + '" aria-label="识别二维码" title="识别二维码">' + QR_ICON_SVG + '</button>' +
          '</div>' +
        '</div>' +
        '<div class="row-actions">' +
          '<button type="button" id="cardCancel" class="soft">取消</button>' +
          '<button type="submit" class="primary">' + (isEdit ? '保存修改' : '创建名片') + '</button>' +
        '</div>' +
      '</form>';

    openModal(isEdit ? '编辑名片' : '新建名片', body, {
      onClose: function () { cleanupCardForm(formCtx); },
    });
    state.cardFormCtx = formCtx;
    renderFormLinkRows();
    hydrateImages($('#modalBody'));
    $$('#modalBody img').forEach(function (img) { if (img.getAttribute('data-src') === null && img.src) img.classList.add('loaded'); });

    $('#cardCancel').addEventListener('click', closeModal);
    $('#addLinkBtn').addEventListener('click', function () {
      const entry = blankLink();
      formCtx.links.push(entry);
      renderFormLinkRows();
      const input = $('#linkRows .link-edit-row[data-link-id="' + entry.id + '"] .link-url');
      if (input) input.focus();
    });
    $('#linkRows').addEventListener('input', function (ev) {
      const row = ev.target.closest ? ev.target.closest('.link-edit-row') : null;
      if (!row) return;
      const entry = formCtx.links.find(function (l) { return l.id === row.dataset.linkId; });
      if (!entry) return;
      const role = ev.target.dataset ? ev.target.dataset.role : '';
      if (role === 'cat') entry.category = ev.target.value;
      else if (role === 'url') entry.url = ev.target.value;
    });
    $('#linkRows').addEventListener('click', function (ev) {
      const btn = ev.target.closest ? ev.target.closest('.remove-link') : null;
      if (!btn) return;
      const row = btn.closest('.link-edit-row');
      const idx = formCtx.links.findIndex(function (l) { return l.id === row.dataset.linkId; });
      if (idx < 0) return;
      if (formCtx.links.length > 1) {
        formCtx.links.splice(idx, 1);
      } else {
        formCtx.links[idx].category = '';
        formCtx.links[idx].url = '';
        formCtx.links[idx].image = null;
        formCtx.links[idx].rect = null;
      }
      renderFormLinkRows();
    });
    function applyCardImage(file, previewId, side) {
      if (!file) return;
      try {
        requireImageFile(file);
      } catch (e) {
        toast(e.message, true);
        return;
      }
      const imgEl = $(previewId);
      // 替换图片时清掉旧图上的二维码识别结果
      for (let i = formCtx.links.length - 1; i >= 0; i--) {
        if (formCtx.links[i].image === side) formCtx.links.splice(i, 1);
      }
      const oldImg = formCtx.images[side];
      if (oldImg) {
        oldImg.removed = true;
        revokeOwnedImageUrl(oldImg);
      }
      const imgState = makeFileImage(file, side);
      imgState.linksRef = formCtx.links;
      formCtx.images[side] = imgState;
      const pv = imgEl.closest('.preview');
      if (pv) {
        pv.classList.add('has-image');
        pv.classList.remove('drag-over');
      }
      const qrBtn = pv ? pv.querySelector('.preview-qr-btn') : null;
      if (qrBtn) qrBtn.classList.remove('hidden');
      imgEl.src = imgState.url;
      imgEl.classList.remove('hidden');
      imgEl.classList.add('loaded');
      renderFormLinkRows();
      queueAutoDetect(imgState);
    }

    function bindPreview(inputId, previewId, side) {
      const input = $(inputId);
      input.addEventListener('change', function () {
        applyCardImage(input.files[0], previewId, side);
        input.value = '';
      });
    }
    bindPreview('#cardFront', '#frontPreview', 'front');
    bindPreview('#cardBack', '#backPreview', 'back');

    $$('.preview', $('#modalBody')).forEach(function (pv) {
      const side = pv.dataset.previewSide;
      const input = $(side === 'front' ? '#cardFront' : '#cardBack');
      const previewId = side === 'front' ? '#frontPreview' : '#backPreview';
      pv.addEventListener('click', function (ev) {
        if (ev.target.closest && ev.target.closest('.preview-qr-btn')) return;
        if (input) input.click();
      });
      const qrBtn = pv.querySelector('.preview-qr-btn');
      if (qrBtn) qrBtn.addEventListener('click', function (ev) {
        ev.stopPropagation();
        if (formCtx.images[side]) openCardQrEditor(formCtx);
      });
      pv.addEventListener('dragover', function (ev) {
        ev.preventDefault();
        if (ev.dataTransfer) ev.dataTransfer.dropEffect = 'copy';
        pv.classList.add('drag-over');
      });
      pv.addEventListener('dragleave', function (ev) {
        if (ev.relatedTarget && pv.contains(ev.relatedTarget)) return;
        pv.classList.remove('drag-over');
      });
      pv.addEventListener('drop', function (ev) {
        ev.preventDefault();
        pv.classList.remove('drag-over');
        const files = ev.dataTransfer && ev.dataTransfer.files;
        if (files && files.length) applyCardImage(files[0], previewId, side);
      });
    });

    $('#cardForm').addEventListener('submit', async function (ev) {
      ev.preventDefault();
      const name = $('#cardName').value.trim();
      if (!name) { toast('请填写名片昵称', true); return; }
      const createdAt = dateInputToMs($('#cardDate').value);
      if (!createdAt) { toast('请选择收录日期', true); return; }
      const linksPayload = [];
      const seen = {};
      formCtx.links.forEach(function (l) {
        const url = (l.url || '').trim();
        if (!url) return;
        const key = urlKey(url);
        if (seen[key]) return;
        seen[key] = 1;
        linksPayload.push({ category: (l.category || '').trim() || '网页', url: url });
      });
      const contactInput = $('#cardContact').value.trim();
      const matchedContact = state.contacts.find(function (c) { return c.name === contactInput; });
      const contactId = matchedContact ? matchedContact.id : '';
      const contactName = matchedContact ? '' : contactInput;
      const frontImg = formCtx.images.front;
      const backImg = formCtx.images.back;
      if (!isEdit && !(frontImg && frontImg.file)) { toast('新建名片必须上传正面图片', true); return; }
      const payload = {
        name: name,
        event: $('#cardEvent').value.trim(),
        createdAt: createdAt,
        contactId: contactId,
        contactName: contactName,
        links: linksPayload,
      };
      try {
        if (frontImg && frontImg.file) payload.frontImageBase64 = await ensureImageDataUrl(frontImg);
        if (backImg && backImg.file) payload.backImageBase64 = await ensureImageDataUrl(backImg);
        if (isEdit) {
          await api('/api/cards/' + encodeURIComponent(card.id), { method: 'PUT', body: payload });
        } else {
          await api('/api/cards', { method: 'POST', body: payload });
        }
        closeModal();
        toast(isEdit ? '名片已保存' : '名片已创建');
        await refreshAll();
        if (state.selectedContactId) await selectContact(state.selectedContactId, true);
      } catch (e) {
        toast(e.message, true);
      }
    });
  }

  function openNewContactModal() {
    openModal('新建联系人',
      '<form id="newContactForm" class="form-grid">' +
        '<label>联系人名称<input id="ncName" required placeholder="联系人的名称"></label>' +
        '<label>扩列状态<input id="ncStatus" data-suggest="status" value="未扩列"></label>' +
        '<label>扩列成为好友日期（可选）<input id="ncExpandedAt" type="date"></label>' +
        '<div class="row-actions">' +
          '<button type="button" id="ncCancel" class="soft">取消</button>' +
          '<button type="submit" class="primary">创建联系人</button>' +
        '</div>' +
      '</form>');
    $('#ncCancel').addEventListener('click', closeModal);
    $('#newContactForm').addEventListener('submit', async function (ev) {
      ev.preventDefault();
      const name = $('#ncName').value.trim();
      if (!name) { toast('请填写联系人名称', true); return; }
      const payload = {
        name: name,
        status: $('#ncStatus').value.trim() || '未扩列',
        expandedAt: dateInputToMs($('#ncExpandedAt').value),
      };
      try {
        const created = await api('/api/contacts', { method: 'POST', body: payload });
        closeModal();
        toast('联系人已创建');
        await refreshAll();
        await selectContact(created.id);
      } catch (e) {
        toast(e.message, true);
      }
    });
  }

  function switchTab(tab) {
    state.tab = tab;
    $$('.tab[data-tab]').forEach(function (b) {
      b.classList.toggle('active', b.dataset.tab === tab);
    });
    const dash = $('#dashboardView');
    const contacts = $('#contactsView');
    const cards = $('#cardsView');
    if (dash) dash.classList.toggle('hidden', tab !== 'dashboard');
    if (contacts) contacts.classList.toggle('hidden', tab !== 'contacts');
    if (cards) cards.classList.toggle('hidden', tab !== 'cards');
  }

  function isTypingTarget(el) {
    if (!el) return false;
    const tag = (el.tagName || '').toLowerCase();
    return tag === 'input' || tag === 'textarea' || tag === 'select' || el.isContentEditable;
  }

  document.addEventListener('keydown', function (ev) {
    if (ev.key === 'Escape') {
      if (state.qrEditorOpen) {
        ev.preventDefault();
        closeQrModal();
        return;
      }
      if (state.batch && state.batch.submitting) return;
      const modal = $('#modal');
      if (modal && !modal.classList.contains('hidden')) {
        ev.preventDefault();
        closeModal();
      }
      return;
    }
    if (ev.key === '/' && !isTypingTarget(ev.target) && !ev.ctrlKey && !ev.metaKey && !ev.altKey) {
      const tl = $('#timelineSearch');
      if (tl && tl.offsetParent !== null) {
        ev.preventDefault();
        tl.focus();
        tl.select();
        return;
      }
      const cs = $('#contactSearch');
      if (state.tab === 'contacts' && cs && cs.offsetParent !== null) {
        ev.preventDefault();
        cs.focus();
        cs.select();
      }
    }
  });

  document.addEventListener('DOMContentLoaded', function () {
    $('#loginForm').addEventListener('submit', async function (ev) {
      ev.preventDefault();
      const pw = $('#loginPassword').value;
      if (!pw) return;
      state.token = pw;
      try {
        await refreshAll();
        sessionStorage.setItem('wc_webui_pw', pw);
        showApp();
      } catch (e) {
        if (e.message !== 'unauthorized') {
          state.token = '';
          showLogin(e.message);
        }
      }
    });
    $('#logoutBtn').addEventListener('click', function () {
      state.token = '';
      sessionStorage.removeItem('wc_webui_pw');
      showLogin('');
    });
    const themeBtn = $('#themeToggle');
    const loginThemeBtn = $('#loginThemeToggle');
    if (themeBtn) themeBtn.addEventListener('click', toggleTheme);
    if (loginThemeBtn) loginThemeBtn.addEventListener('click', toggleTheme);
    updateThemeButtons();
    $$('.tab[data-tab]').forEach(function (b) {
      b.addEventListener('click', function () { switchTab(b.dataset.tab); });
    });
    $('#contactSearch').addEventListener('input', function (ev) {
      state.contactSearch = ev.target.value;
      renderContactList();
    });
    $('#newContactBtn').addEventListener('click', openNewContactModal);
    $('#newCardBtn').addEventListener('click', function () { openCardForm(null); });
    $('#batchUploadBtn').addEventListener('click', openBatchModal);
    $('#modalClose').addEventListener('click', function () {
      if (state.batch && state.batch.submitting) return;
      closeModal();
    });
    $('#modal').addEventListener('click', function (ev) {
      if (ev.target.id !== 'modal') return;
      if (state.batch && state.batch.submitting) return;
      closeModal();
    });
    $('#qrModalClose').addEventListener('click', closeQrModal);
    $('#qrModal').addEventListener('click', function (ev) {
      if (ev.target.id === 'qrModal') closeQrModal();
    });
    bindQrModalEvents();
    if (state.token) {
      refreshAll().then(function () { showApp(); }).catch(function (e) {
        if (e.message !== 'unauthorized') showLogin(e.message);
      });
    } else {
      showLogin('');
    }
  });
})();
