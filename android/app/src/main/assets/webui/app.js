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
  };

  const $ = (sel, root) => (root || document).querySelector(sel);
  const $$ = (sel, root) => Array.from((root || document).querySelectorAll(sel));

  function esc(v) {
    return String(v == null ? '' : v).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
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
    if (txt) txt.textContent = running ? ('已连接 · ' + (conn.port || '')) : '未连接';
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

  function toggleTheme() {
    const next = currentTheme() === 'dark' ? 'light' : 'dark';
    document.documentElement.dataset.theme = next;
    try { localStorage.setItem('wc_webui_theme', next); } catch (e) { /* ignore */ }
    updateThemeButtons();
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

    const cardCap = Math.max(10, Math.ceil(Math.max(cards.length, 1) / 10) * 10);
    const contactCap = Math.max(10, Math.ceil(Math.max(contacts.length, 1) / 10) * 10);
    const cardPct = Math.min(100, cards.length / cardCap * 100);
    const contactPct = Math.min(100, contacts.length / contactCap * 100);

    const level = typeof battery.level === 'number' && battery.level >= 0 ? battery.level : null;
    const charging = !!battery.charging;
    const storagePct = storage.total > 0 ? Math.round(storage.used / storage.total * 100) : 0;
    const ramPct = ram.total > 0 ? Math.round(ram.used / ram.total * 100) : 0;

    const recent = cards.slice().sort(function (a, b) { return b.createdAt - a.createdAt; }).slice(0, 4);
    const recentHtml = recent.length
      ? recent.map(function (c) {
          return '<div class="recent-row" data-dash-card="' + esc(c.id) + '">' +
            '<div class="recent-thumb"><img data-src="' + esc(c.frontUrl) + '" alt=""></div>' +
            '<div class="recent-info">' +
              '<span class="recent-name">' + esc(c.name) + '</span>' +
              '<span class="recent-meta">' + esc(c.event || '未填写展会') + ' · ' + fmtDateMono(c.createdAt) + '</span>' +
            '</div>' +
            '<span class="chev">›</span>' +
          '</div>';
        }).join('')
      : '<div class="recent-empty">还没有收录名片，去扫描第一张吧</div>';

    box.innerHTML =
      '<article class="bento-card bento-2x2 glass">' +
        '<div class="bento-head"><span class="bento-label">核心档案</span><span class="led online"></span></div>' +
        '<div class="bento-title">斯宝名片</div>' +
        '<div class="bento-sub">把每一次扩列都安全收进本地</div>' +
        '<div class="hud-block" style="margin-top:16px">' +
          '<div class="hud-row"><span class="hud-name">名片总数</span><span class="hud-value mana"><span id="hudCards">0</span> / ' + cardCap + '</span></div>' +
          '<div class="stat-bar mana"><div class="fill" id="hudCardsBar"></div></div>' +
        '</div>' +
        '<div class="hud-block">' +
          '<div class="hud-row"><span class="hud-name">联系人总数</span><span class="hud-value hp"><span id="hudContacts">0</span> / ' + contactCap + '</span></div>' +
          '<div class="stat-bar hp"><div class="fill" id="hudContactsBar"></div></div>' +
        '</div>' +
        '<div class="hero-grid-stats">' +
          '<div class="hero-stat"><span class="k">联系信息</span><span class="v">' + totalLinks + '</span></div>' +
          '<div class="hero-stat"><span class="k">展会</span><span class="v">' + eventCount + '</span></div>' +
          '<div class="hero-stat"><span class="k">纪念节点</span><span class="v">' + milestoneCount + '</span></div>' +
          '<div class="hero-stat"><span class="k">名片</span><span class="v">' + cards.length + '</span></div>' +
        '</div>' +
      '</article>' +

      '<article class="bento-card glass">' +
        '<div class="bento-head"><span class="bento-label">手机电量</span><span class="led ' + (level == null ? 'off' : level <= 20 ? 'warn' : 'online') + '"></span></div>' +
        '<div class="bento-sub">' + (charging ? '正在充电' : '电池供电') + '</div>' +
        '<div class="big-readout"><span class="num">' + (level == null ? '--' : level) + '</span><span class="unit">%</span></div>' +
        '<div class="meter-line"><div class="stat-bar green bar-thin"><div class="fill" id="batteryBar"></div></div><span class="pct">' + (charging ? '充电中' : '电池供电') + '</span></div>' +
      '</article>' +

      '<article class="bento-card glass">' +
        '<div class="bento-head"><span class="bento-label">连接状态</span><span class="led ' + (conn.running ? 'online' : 'off') + '"></span></div>' +
        '<div class="bento-sub">' + (conn.running ? 'WebUI 服务运行中' : 'WebUI 服务未启动') + '</div>' +
        '<div class="conn-url ' + (conn.url ? '' : 'empty') + '">' + esc(conn.url || '未启动 WebUI 服务') + '</div>' +
        '<div class="kv-list" style="margin-top:auto">' +
          '<div class="kv-row"><span class="k">监听地址</span><span class="v mono">' + esc(conn.bindHost || '—') + ':' + (conn.port || '—') + '</span></div>' +
          '<div class="kv-row"><span class="k">监听范围</span><span class="v mono">' + (conn.bindAll ? '所有网卡' : '仅局域网') + '</span></div>' +
        '</div>' +
      '</article>' +

      '<article class="bento-card bento-2x1 glass">' +
        '<div class="bento-head"><span class="bento-label">手机存储</span><span class="bento-label dim">容量</span></div>' +
        '<div class="kv-row"><span class="k">已用 / 总量</span><span class="v mono">' + fmtBytes(storage.used) + ' / ' + fmtBytes(storage.total) + '</span></div>' +
        '<div class="meter-line"><div class="stat-bar plain"><div class="fill" id="storageBar"></div></div><span class="pct">' + (storage.total > 0 ? storagePct + '%' : '—') + '</span></div>' +
        '<div class="kv-row" style="margin-top:auto"><span class="k">可用空间</span><span class="v mono">' + fmtBytes(storage.free) + '</span></div>' +
      '</article>' +

      '<article class="bento-card bento-2x2 glass">' +
        '<div class="bento-head">' +
          '<span class="bento-label">最近名片</span>' +
          '<button type="button" class="ghost small" id="dashGoCards" style="margin-left:auto">全部名片 ›</button>' +
        '</div>' +
        '<div class="bento-sub" style="margin-bottom:8px">最近收录的名片预览</div>' +
        '<div class="recent-list">' + recentHtml + '</div>' +
      '</article>' +

      '<article class="bento-card bento-2x2 glass">' +
        '<div class="bento-head"><span class="bento-label">设备信息</span><span class="bento-label dim">系统</span></div>' +
        '<div class="kv-list" style="margin-top:0;gap:9px">' +
          '<div class="kv-row"><span class="k">设备型号</span><span class="v">' + esc((sys.manufacturer || '') + ' ' + (sys.model || '—')) + '</span></div>' +
          '<div class="kv-row"><span class="k">Android 版本</span><span class="v mono">' + esc(sys.android || '—') + ' (API ' + esc(sys.sdk || '—') + ')</span></div>' +
          '<div class="kv-row"><span class="k">运行时间</span><span class="v mono">' + fmtUptime(sys.uptimeMs) + '</span></div>' +
          '<div class="kv-row"><span class="k">应用 / 端口</span><span class="v mono">v' + esc(sys.appVersion || '1.0') + ' · ' + esc(conn.port || '—') + '</span></div>' +
          '<div class="kv-row"><span class="k">内存</span><span class="v mono">' + fmtBytes(ram.used) + ' / ' + fmtBytes(ram.total) + '</span></div>' +
          '<div class="stat-bar green bar-thin"><div class="fill" id="ramBar"></div></div>' +
        '</div>' +
      '</article>';

    hydrateImages(box);

    if (window.MiniMotion) {
      MiniMotion.countUp($('#hudCards'), cards.length);
      MiniMotion.countUp($('#hudContacts'), contacts.length);
      MiniMotion.bar($('#hudCardsBar'), cardPct);
      MiniMotion.bar($('#hudContactsBar'), contactPct);
      MiniMotion.bar($('#batteryBar'), level == null ? 0 : level);
      MiniMotion.bar($('#storageBar'), storagePct);
      MiniMotion.bar($('#ramBar'), ramPct);
      MiniMotion.stagger($$('.bento-card', box), 55);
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
    if (ms) {
      detail += '<div class="tl-actions"><span class="tag">可在下方管理区编辑或删除该纪念节点</span></div>';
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
            '<div class="thumb"><img data-src="' + esc(c.frontUrl) + '" alt=""></div>' +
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
          '<summary>管理纪念日 / 纪念图片 · 添加时间线节点</summary>' +
          '<div id="milestoneList">' + msHtml + '</div>' +
          '<div class="sub-card">' +
            '<h4>添加时间线节点</h4>' +
            '<form id="milestoneForm" class="form-grid">' +
              '<label>名称<input id="msTitle" placeholder="例如：相识纪念日"></label>' +
              '<label>类型<select id="msKind"><option value="anniversary">自定义纪念日</option><option value="photo">纪念图片</option></select></label>' +
              '<label>日期<input id="msDate" type="date" required value="' + msToDateInput(Date.now()) + '"></label>' +
              '<label>详情故事（可选）<textarea id="msStory" rows="3" placeholder="写下这一天想记住的事"></textarea></label>' +
              '<label id="msImageWrap" class="hidden">纪念图片（仅上传图片）<input id="msImage" type="file" accept="image/*"></label>' +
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

  function renderCardList() {
    const box = $('#cardList');
    if (!state.cards.length) {
      box.innerHTML = '<div class="empty">还没有名片，点击右上角新建名片</div>';
      return;
    }
    box.innerHTML = state.cards.map(function (c) {
      const badgeText = (c.event || '未填写展会').trim().slice(0, 12);
      return '<div class="card-item" data-id="' + esc(c.id) + '">' +
        '<span class="slant-badge amber"><span>' + esc(badgeText) + '</span></span>' +
        '<div class="card-thumb"><img data-src="' + esc(c.frontUrl) + '" alt=""></div>' +
        '<div class="card-meta">' +
          '<div class="item-title"><span class="led online"></span><span class="name">' + esc(c.name) + '</span></div>' +
          '<div class="muted small">' + esc(contactName(c.contactId) || '未关联联系人') + '</div>' +
          '<div class="recent-meta">' + fmtDateMono(c.createdAt) + ' · ' + (c.links || []).length + ' 条联系信息</div>' +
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

  function openModal(title, html) {
    const modal = $('#modal');
    if (modalCloseTimer) { clearTimeout(modalCloseTimer); modalCloseTimer = null; }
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
    modal.classList.remove('open');
    if (modalCloseTimer) clearTimeout(modalCloseTimer);
    modalCloseTimer = setTimeout(function () {
      modalCloseTimer = null;
      if (modal.classList.contains('open')) return;
      modal.classList.add('hidden');
      $('#modalBody').innerHTML = '';
    }, 220);
  }

  function linkRowHtml(l) {
    return '<div class="link-edit-row">' +
      '<input class="link-cat" data-suggest="category" placeholder="类型（QQ/微信…）" value="' + esc(l.category || '') + '">' +
      '<input class="link-url" placeholder="https://..." value="' + esc(l.url || '') + '">' +
      '<button type="button" class="ghost small remove-link">✕</button>' +
    '</div>';
  }

  function openCardForm(card, presetContactId) {
    const isEdit = !!(card && card.id);
    const selectedContactId = card ? (card.contactId || '') : (presetContactId || '');
    const selectedContact = state.contacts.find(function (c) { return c.id === selectedContactId; });
    const initialContactName = selectedContact ? selectedContact.name : '';
    const links = (card && card.links && card.links.length) ? card.links : [{ category: '', url: '' }];
    const body =
      '<form id="cardForm" class="form-grid">' +
        '<label>名片昵称<input id="cardName" required value="' + esc(card ? card.name : '') + '" placeholder="名片上的昵称"></label>' +
        '<label>收到名片的展会<input id="cardEvent" data-suggest="event" value="' + esc(card ? card.event : '') + '" placeholder="输入一个字可联想历史展会，例如：CP30"></label>' +
        '<label>收录日期<input id="cardDate" type="date" required value="' + msToDateInput(card && card.createdAt ? card.createdAt : Date.now()) + '"></label>' +
        '<label>所属联系人<input id="cardContact" data-suggest="contact" value="' + esc(initialContactName) + '" placeholder="输入一个字可联想已有联系人，输入新名称则新建"></label>' +
        '<div class="links-editor">' +
          '<div class="links-head"><span>联系方式（可选）</span><button type="button" id="addLinkBtn" class="ghost small">＋ 添加联系方式</button></div>' +
          '<div id="linkRows">' + links.map(linkRowHtml).join('') + '</div>' +
        '</div>' +
        '<div class="upload-row">' +
          '<label>正面图片' + (isEdit ? '（不选择则保留原图）' : '（必填）') + ' <span class="muted small">仅支持上传图片</span>' +
            '<input id="cardFront" type="file" accept="image/*"></label>' +
          '<label>背面图片（可选） <span class="muted small">仅支持上传图片</span>' +
            '<input id="cardBack" type="file" accept="image/*"></label>' +
        '</div>' +
        '<div class="preview-row">' +
          '<div class="preview"><img id="frontPreview" class="' + (card && card.frontUrl ? '' : 'hidden') + '" data-src="' + (card && card.frontUrl ? esc(card.frontUrl) : '') + '" alt=""></div>' +
          '<div class="preview"><img id="backPreview" class="' + (card && card.backUrl ? '' : 'hidden') + '" data-src="' + (card && card.backUrl ? esc(card.backUrl) : '') + '" alt=""></div>' +
        '</div>' +
        '<div class="row-actions">' +
          '<button type="button" id="cardCancel" class="soft">取消</button>' +
          '<button type="submit" class="primary">' + (isEdit ? '保存修改' : '创建名片') + '</button>' +
        '</div>' +
      '</form>';

    openModal(isEdit ? '编辑名片' : '新建名片', body);
    hydrateImages($('#modalBody'));
    $$('#modalBody img').forEach(function (img) { if (img.getAttribute('data-src') === null && img.src) img.classList.add('loaded'); });

    $('#cardCancel').addEventListener('click', closeModal);
    $('#addLinkBtn').addEventListener('click', function () {
      $('#linkRows').insertAdjacentHTML('beforeend', linkRowHtml({ category: '', url: '' }));
      initSuggestions($('#linkRows'));
    });
    $('#linkRows').addEventListener('click', function (ev) {
      const btn = ev.target.closest ? ev.target.closest('.remove-link') : null;
      if (!btn) return;
      const row = btn.closest('.link-edit-row');
      if ($('#linkRows').children.length > 1) {
        row.remove();
      } else {
        $('.link-cat', row).value = '';
        $('.link-url', row).value = '';
      }
    });

    function bindPreview(inputId, previewId) {
      $(inputId).addEventListener('change', function () {
        const img = $(previewId);
        const file = $(inputId).files[0];
        if (!file) return;
        try {
          requireImageFile(file);
        } catch (e) {
          toast(e.message, true);
          $(inputId).value = '';
          return;
        }
        img.src = URL.createObjectURL(file);
        img.classList.remove('hidden');
        img.classList.add('loaded');
      });
    }
    bindPreview('#cardFront', '#frontPreview');
    bindPreview('#cardBack', '#backPreview');

    $('#cardForm').addEventListener('submit', async function (ev) {
      ev.preventDefault();
      const name = $('#cardName').value.trim();
      if (!name) { toast('请填写名片昵称', true); return; }
      const createdAt = dateInputToMs($('#cardDate').value);
      if (!createdAt) { toast('请选择收录日期', true); return; }
      const linksPayload = $$('.link-edit-row', $('#linkRows')).map(function (row) {
        return {
          category: $('.link-cat', row).value.trim() || '网页',
          url: $('.link-url', row).value.trim(),
        };
      }).filter(function (l) { return !!l.url; });
      const contactInput = $('#cardContact').value.trim();
      const matchedContact = state.contacts.find(function (c) { return c.name === contactInput; });
      const contactId = matchedContact ? matchedContact.id : '';
      const contactName = matchedContact ? '' : contactInput;
      let frontFile = null;
      let backFile = null;
      try {
        frontFile = requireImageFile($('#cardFront').files[0]);
        backFile = requireImageFile($('#cardBack').files[0]);
      } catch (e) {
        toast(e.message, true);
        return;
      }
      if (!isEdit && !frontFile) { toast('新建名片必须上传正面图片', true); return; }
      const payload = {
        name: name,
        event: $('#cardEvent').value.trim(),
        createdAt: createdAt,
        contactId: contactId,
        contactName: contactName,
        links: linksPayload,
      };
      try {
        if (frontFile) payload.frontImageBase64 = await fileToDataUrl(frontFile);
        if (backFile) payload.backImageBase64 = await fileToDataUrl(backFile);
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
    $('#modalClose').addEventListener('click', closeModal);
    $('#modal').addEventListener('click', function (ev) {
      if (ev.target.id === 'modal') closeModal();
    });
    if (state.token) {
      refreshAll().then(function () { showApp(); }).catch(function (e) {
        if (e.message !== 'unauthorized') showLogin(e.message);
      });
    } else {
      showLogin('');
    }
  });
})();
