(function () {
  'use strict';

  const state = {
    token: sessionStorage.getItem('wc_webui_pw') || '',
    tab: 'contacts',
    contacts: [],
    cards: [],
    selectedContactId: null,
    currentContact: null,
    imgCache: new Map(),
    contactSearch: '',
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

  function updateCounts() {
    $('#contactCount').textContent = state.contacts.length;
    $('#cardCount').textContent = state.cards.length;
  }

  async function refreshAll() {
    const results = await Promise.all([api('/api/contacts'), api('/api/cards')]);
    state.contacts = results[0] || [];
    state.cards = results[1] || [];
    renderContactList();
    renderCardList();
    updateCounts();
  }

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
          '<div class="muted small">' + c.cardCount + ' 张名片 · ' + (c.links || []).length + ' 条联系方式' + (catLine ? ' · ' + esc(catLine) : '') + '</div>' +
          '<div class="muted small">更新于 ' + fmtDate(c.updatedAt) + '</div>' +
        '</div>' +
        '<span class="chev">›</span>' +
      '</div>';
    }).join('');
    $$('#contactList .list-item').forEach(function (el) {
      el.addEventListener('click', function () { selectContact(el.dataset.id); });
    });
  }

  async function selectContact(id, silent) {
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
          return '<div class="link-row"><span class="pill gray">' + esc(l.category) + '</span>' +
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
      '<form id="contactForm" class="form-grid">' +
        '<label>联系人名称<input id="cfContactEditName" required value="' + esc(contact.name) + '"></label>' +
        '<label>扩列状态<input id="cfContactEditStatus" list="statusList" value="' + esc(contact.status) + '" placeholder="未扩列 / 已扩列 / 已失效"></label>' +
        '<label>扩列成为好友日期<input id="cfContactEditExpandedAt" type="date" value="' + (contact.expandedAt ? msToDateInput(contact.expandedAt) : '') + '"></label>' +
        '<div class="row-actions"><button type="submit" class="primary">保存联系人</button></div>' +
      '</form>' +
      '<datalist id="statusList"><option value="未扩列"></option><option value="已扩列"></option><option value="已失效"></option></datalist>' +
      '<h3>联系方式 <span class="muted small">去重后 ' + links.length + ' 条</span></h3>' +
      linkHtml +
      '<h3>名片版本 <span class="muted small">' + cards.length + ' 张</span>' +
        '<button type="button" class="ghost small" id="newCardForContactBtn">＋ 为该联系人新建名片</button></h3>' +
      cardsHtml +
      '<h3>时间线纪念日与纪念图片 <span class="muted small">' + milestones.length + ' 个</span></h3>' +
      '<div id="milestoneList">' + msHtml + '</div>' +
      '<div class="sub-card">' +
        '<h4>添加时间线节点</h4>' +
        '<form id="milestoneForm" class="form-grid">' +
          '<label>名称<input id="msTitle" placeholder="例如：相识纪念日"></label>' +
          '<label>类型<select id="msKind"><option value="anniversary">自定义纪念日</option><option value="photo">纪念图片</option></select></label>' +
          '<label>日期<input id="msDate" type="date" required value="' + msToDateInput(Date.now()) + '"></label>' +
          '<label id="msImageWrap" class="hidden">纪念图片（仅上传图片）<input id="msImage" type="file" accept="image/*"></label>' +
          '<div class="row-actions"><button type="submit" class="primary">添加到时间线</button></div>' +
        '</form>' +
      '</div>';

    hydrateImages(box);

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
        switchTab('cards');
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
      const payload = { title: title, date: date, kind: kind };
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
      $('.ms-edit', row).addEventListener('click', async function () {
        if (!m) return;
        const title = prompt('节点名称', m.title);
        if (title === null) return;
        const dateStr = prompt('日期（YYYY-MM-DD）', msToDateInput(m.date));
        if (dateStr === null) return;
        const date = dateInputToMs(dateStr.trim());
        if (!date) { toast('日期格式不正确', true); return; }
        try {
          const updated = await api('/api/contacts/' + encodeURIComponent(contact.id) + '/milestones/' + encodeURIComponent(mid), { method: 'PUT', body: { title: title.trim(), date: date } });
          state.currentContact = updated;
          toast('节点已更新');
          await refreshAll();
          renderContactDetail(updated);
        } catch (e) {
          toast(e.message, true);
        }
      });
    });
  }

  function renderCardList() {
    const box = $('#cardList');
    if (!state.cards.length) {
      box.innerHTML = '<div class="empty">还没有名片，点击右上角新建名片</div>';
      return;
    }
    box.innerHTML = state.cards.map(function (c) {
      return '<div class="card-item" data-id="' + esc(c.id) + '">' +
        '<div class="card-thumb"><img data-src="' + esc(c.frontUrl) + '" alt=""></div>' +
        '<div class="card-meta">' +
          '<div class="item-title"><span class="name">' + esc(c.name) + '</span><span class="pill gray">' + esc(c.event || '未填写展会') + '</span></div>' +
          '<div class="muted small">' + esc(contactName(c.contactId) || '未关联联系人') + ' · ' + fmtDate(c.createdAt) + '</div>' +
          '<div class="muted small">' + (c.links || []).length + ' 条联系方式</div>' +
        '</div>' +
      '</div>';
    }).join('');
    hydrateImages(box);
    $$('#cardList .card-item').forEach(function (el) {
      el.addEventListener('click', function () {
        const card = state.cards.find(function (c) { return c.id === el.dataset.id; });
        if (card) openCardForm(card);
      });
    });
  }

  function openModal(title, html) {
    $('#modalTitle').textContent = title;
    $('#modalBody').innerHTML = html;
    $('#modal').classList.remove('hidden');
  }

  function closeModal() {
    $('#modal').classList.add('hidden');
    $('#modalBody').innerHTML = '';
  }

  function linkRowHtml(l) {
    return '<div class="link-edit-row">' +
      '<input class="link-cat" list="categoryList" placeholder="类型（QQ/微信…）" value="' + esc(l.category || '') + '">' +
      '<input class="link-url" placeholder="https://..." value="' + esc(l.url || '') + '">' +
      '<button type="button" class="ghost small remove-link">✕</button>' +
    '</div>';
  }

  function openCardForm(card, presetContactId) {
    const isEdit = !!(card && card.id);
    const selectedContactId = card ? (card.contactId || '') : (presetContactId || '');
    const options = ['<option value="">＋ 新建联系人</option>'].concat(
      state.contacts.map(function (c) {
        return '<option value="' + esc(c.id) + '"' + (c.id === selectedContactId ? ' selected' : '') + '>' + esc(c.name) + '</option>';
      })
    ).join('');
    const links = (card && card.links && card.links.length) ? card.links : [{ category: '', url: '' }];
    const body =
      '<form id="cardForm" class="form-grid">' +
        '<label>名片昵称<input id="cardName" required value="' + esc(card ? card.name : '') + '" placeholder="名片上的昵称"></label>' +
        '<label>展会 / 活动<input id="cardEvent" value="' + esc(card ? card.event : '') + '" placeholder="例如：CP30"></label>' +
        '<label>收录日期<input id="cardDate" type="date" required value="' + msToDateInput(card && card.createdAt ? card.createdAt : Date.now()) + '"></label>' +
        '<label>所属联系人<select id="cardContact">' + options + '</select></label>' +
        '<label id="cardNewContactWrap" class="' + (selectedContactId ? 'hidden' : '') + '">新联系人名称<input id="cardContactName" placeholder="留空则使用名片昵称"></label>' +
        '<div class="links-editor">' +
          '<div class="links-head"><span>联系方式（可选）</span><button type="button" id="addLinkBtn" class="ghost small">＋ 添加联系方式</button></div>' +
          '<div id="linkRows">' + links.map(linkRowHtml).join('') + '</div>' +
          '<datalist id="categoryList">' +
            ['QQ', '微信', '哔哩哔哩', '小红书', '微博', '抖音', '淘宝', '京东', '知乎', '网易云音乐', '支付宝', '钉钉', '领英', 'GitHub', '网页'].map(function (c) {
              return '<option value="' + c + '"></option>';
            }).join('') +
          '</datalist>' +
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
    $('#cardContact').addEventListener('change', function () {
      $('#cardNewContactWrap').classList.toggle('hidden', !!$('#cardContact').value);
    });
    $('#addLinkBtn').addEventListener('click', function () {
      $('#linkRows').insertAdjacentHTML('beforeend', linkRowHtml({ category: '', url: '' }));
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
      const contactId = $('#cardContact').value;
      const contactName = $('#cardContactName').value.trim();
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
        contactName: contactId ? '' : contactName,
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
        '<label>扩列状态<input id="ncStatus" list="statusList2" value="未扩列"></label>' +
        '<label>扩列成为好友日期（可选）<input id="ncExpandedAt" type="date"></label>' +
        '<datalist id="statusList2"><option value="未扩列"></option><option value="已扩列"></option><option value="已失效"></option></datalist>' +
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
    $('#contactsView').classList.toggle('hidden', tab !== 'contacts');
    $('#cardsView').classList.toggle('hidden', tab !== 'cards');
  }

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
