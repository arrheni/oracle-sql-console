(function () {
  'use strict';

  var userRows = document.getElementById('userRows');
  var userPageInfo = document.getElementById('userPageInfo');
  var userPage = 1;
  var userTotal = 0;
  var auditPage = 1;
  var auditTotal = 0;
  var archivePage = 1;
  var archiveTotal = 0;
  var pageSize = 10;
  var currentUser = '';
  var statRange = 'week';
  var STAT_TOP = 8;

  async function loadDatabases() {
    try {
      var data = await API.get('/api/databases');
      var options = (data.items || []).map(function (d) {
        return '<option value="' + window.escapeHtml(d.name) + '">' + window.escapeHtml(d.label) + '</option>';
      }).join('');
      document.getElementById('aDb').innerHTML = '<option value="">全部</option>' + options;
      document.getElementById('rDb').innerHTML = '<option value="">全部</option>' + options;
    } catch (e) { window.toast(e.message, 'error'); }
  }

  function statusBadge(status) {
    return window.statusBadge(status);
  }

  async function loadUsers() {
    try {
      var data = await API.get('/api/admin/users?page=' + userPage + '&size=' + pageSize);
      userTotal = Number(data.total || 0);
      var rows = data.rows || [];
      if (!rows.length) {
        userRows.innerHTML = '<tr class="empty-row"><td colspan="6">暂无用户</td></tr>';
      } else {
        userRows.innerHTML = rows.map(function (u) {
          var enabled = String(u.is_enabled) === 'Y';
          var role = String(u.user_role);
          return '<tr><td class="mono">' + window.escapeHtml(u.username) + '</td>' +
            '<td>' + window.escapeHtml(u.display_name) + '</td>' +
            '<td><select data-role="' + window.escapeHtml(u.username) + '">' +
            '<option value="USER"' + (role === 'USER' ? ' selected' : '') + '>普通用户</option>' +
            '<option value="ADMIN"' + (role === 'ADMIN' ? ' selected' : '') + '>管理员</option></select></td>' +
            '<td><span class="badge ' + (enabled ? 'ok' : 'muted') + '">' + (enabled ? '启用' : '已禁用') + '</span></td>' +
            '<td>' + window.fmtTime(u.created_at) + '</td>' +
            '<td><div class="row">' +
            '<button type="button" data-toggle="' + window.escapeHtml(u.username) + '" data-enabled="' + enabled + '">' +
            (enabled ? '禁用' : '启用') + '</button>' +
            '<button type="button" data-reset="' + window.escapeHtml(u.username) + '">重置密码</button>' +
            '</div></td></tr>';
        }).join('');
        Array.prototype.forEach.call(document.querySelectorAll('[data-role]'), function (sel) {
          sel.addEventListener('change', async function () {
            var name = sel.getAttribute('data-role');
            try {
              await API.put('/api/admin/users/' + encodeURIComponent(name), { role: sel.value });
              window.toast('角色已更新');
            } catch (e) { window.toast(e.message, 'error'); loadUsers(); }
          });
        });
        Array.prototype.forEach.call(document.querySelectorAll('[data-toggle]'), function (btn) {
          btn.addEventListener('click', async function () {
            var name = btn.getAttribute('data-toggle');
            var enabled = btn.getAttribute('data-enabled') === 'true';
            try {
              await API.put('/api/admin/users/' + encodeURIComponent(name), { enabled: !enabled });
              window.toast(enabled ? '用户已禁用' : '用户已启用');
              loadUsers();
            } catch (e) { window.toast(e.message, 'error'); }
          });
        });
        Array.prototype.forEach.call(document.querySelectorAll('[data-reset]'), function (btn) {
          btn.addEventListener('click', async function () {
            var name = btn.getAttribute('data-reset');
            var pwd = window.prompt('为 ' + name + ' 设置新密码（至少10位，含字母和数字）：');
            if (!pwd) return;
            try {
              await API.post('/api/admin/users/' + encodeURIComponent(name) + '/password', { password: pwd });
              window.toast('密码已重置');
            } catch (e) { window.toast(e.message, 'error'); }
          });
        });
      }
      var pages = Math.max(1, Math.ceil(userTotal / pageSize));
      userPageInfo.textContent = '第 ' + userPage + ' / ' + pages + ' 页 · 共 ' + userTotal + ' 人';
    } catch (e) { window.toast(e.message, 'error'); }
  }

  function auditFilterQuery() {
    return 'username=' + encodeURIComponent(document.getElementById('aUsername').value) +
      '&status=' + encodeURIComponent(document.getElementById('aStatus').value) +
      '&type=' + encodeURIComponent(document.getElementById('aType').value) +
      '&db=' + encodeURIComponent(document.getElementById('aDb').value) +
      '&from=' + encodeURIComponent(document.getElementById('aFrom').value) +
      '&to=' + encodeURIComponent(document.getElementById('aTo').value) +
      '&keyword=' + encodeURIComponent(document.getElementById('aKeyword').value);
  }

  function auditQuery() {
    return '?' + auditFilterQuery() + '&page=' + auditPage + '&size=' + pageSize;
  }

  async function loadAudit() {
    var tbody = document.getElementById('auditRows');
    tbody.innerHTML = window.loadingRow(10, '加载中…');
    try {
      var data = await API.get('/api/admin/logs' + auditQuery());
      auditTotal = Number(data.total || 0);
      var rows = data.rows || [];
      if (!rows.length) {
        tbody.innerHTML = window.emptyRow(10, auditTotal ? '当前页没有记录' : '暂无记录');
      } else {
        tbody.innerHTML = rows.map(function (r) {
          var cls = r.exec_status === 'FAILED' ? ' class="row-fail"'
            : (r.exec_status === 'BLOCKED' ? ' class="row-blocked"' : '');
          return '<tr' + cls + '><td class="nowrap">' + window.fmtTime(r.started_at) + '</td>' +
            '<td class="mono">' + window.escapeHtml(r.username) + '</td>' +
            '<td class="nowrap">' + window.escapeHtml(r.db_name || '-') + '</td>' +
            window.sqlCell(r.sql_preview) +
            '<td class="nowrap">' + window.typeTag(r.sql_types) + '</td>' +
            '<td class="nowrap">' + statusBadge(r.exec_status) + '</td>' +
            '<td class="num">' + window.escapeHtml(r.affected_rows) + '</td>' +
            '<td class="num">' + window.durationCell(r.duration_ms) + '</td>' +
            '<td class="mono">' + window.escapeHtml(r.client_ip) + '</td>' +
            '<td class="actions"><button type="button" class="subtle" data-detail="' + window.escapeHtml(r.log_id) + '">查看</button></td></tr>';
        }).join('');
        Array.prototype.forEach.call(document.querySelectorAll('[data-detail]'), function (btn) {
          btn.addEventListener('click', async function () {
            try {
              var row = await API.get('/api/logs/' + encodeURIComponent(btn.getAttribute('data-detail')));
              var content = window.renderLogDetail(row, {
                metaHtml: window.escapeHtml(row.username) + ' · ' +
                  window.fmtTime(row.started_at) + ' · 数据库 ' + window.escapeHtml(row.db_name || '-') +
                  ' · 耗时 ' + window.fmtDuration(row.duration_ms) + ' · ',
                statusHtml: statusBadge(row.exec_status)
              });
              await window.showConfirm('执行详情', content, '关闭', { wide: true, hideCancel: true });
            } catch (e) { window.toast(e.message, 'error'); }
          });
        });
      }
      var pages = Math.max(1, Math.ceil(auditTotal / pageSize));
      document.getElementById('auditPageInfo').textContent =
        '第 ' + auditPage + ' / ' + pages + ' 页 · 共 ' + auditTotal + ' 条';
      document.getElementById('auditPrev').disabled = auditPage <= 1;
      document.getElementById('auditNext').disabled = auditPage * pageSize >= auditTotal;
    } catch (e) {
      tbody.innerHTML = window.emptyRow(10, '加载失败：' + e.message);
      window.toast(e.message, 'error');
    }
  }

  function resetAuditFilters() {
    ['aUsername', 'aStatus', 'aType', 'aDb', 'aFrom', 'aTo', 'aKeyword'].forEach(function (id) {
      document.getElementById(id).value = '';
    });
    auditPage = 1;
    loadAudit();
  }

  /* 归档记录：走 APP_EXEC_LOG_ARCHIVE，筛选参数与热表列表一致，多一个 logId 精确查找 */
  function archiveFilterQuery() {
    return 'logId=' + encodeURIComponent(document.getElementById('rId').value.trim()) +
      '&username=' + encodeURIComponent(document.getElementById('rUsername').value) +
      '&db=' + encodeURIComponent(document.getElementById('rDb').value) +
      '&status=' + encodeURIComponent(document.getElementById('rStatus').value) +
      '&type=' + encodeURIComponent(document.getElementById('rType').value) +
      '&from=' + encodeURIComponent(document.getElementById('rFrom').value) +
      '&to=' + encodeURIComponent(document.getElementById('rTo').value) +
      '&keyword=' + encodeURIComponent(document.getElementById('rKeyword').value);
  }

  async function loadArchive() {
    var tbody = document.getElementById('archiveRows');
    tbody.innerHTML = window.loadingRow(11, '加载中…');
    try {
      var data = await API.get('/api/admin/archive/logs?' + archiveFilterQuery() +
        '&page=' + archivePage + '&size=' + pageSize);
      archiveTotal = Number(data.total || 0);
      var rows = data.rows || [];
      if (!rows.length) {
        tbody.innerHTML = window.emptyRow(11, archiveTotal ? '当前页没有记录' : '暂无归档记录');
      } else {
        tbody.innerHTML = rows.map(function (r) {
          var cls = r.exec_status === 'FAILED' ? ' class="row-fail"'
            : (r.exec_status === 'BLOCKED' ? ' class="row-blocked"' : '');
          return '<tr' + cls + '><td class="nowrap">' + window.fmtTime(r.started_at) + '</td>' +
            '<td class="mono">' + window.escapeHtml(r.username) + '</td>' +
            '<td class="nowrap">' + window.escapeHtml(r.db_name || '-') + '</td>' +
            window.sqlCell(r.sql_preview) +
            '<td class="nowrap">' + window.typeTag(r.sql_types) + '</td>' +
            '<td class="nowrap">' + statusBadge(r.exec_status) + '</td>' +
            '<td class="num">' + window.escapeHtml(r.affected_rows) + '</td>' +
            '<td class="num">' + window.durationCell(r.duration_ms) + '</td>' +
            '<td class="mono">' + window.escapeHtml(r.client_ip) + '</td>' +
            '<td class="nowrap">' + window.fmtTime(r.archived_at) + '</td>' +
            '<td class="actions"><button type="button" class="subtle" data-archive-detail="' +
            window.escapeHtml(r.log_id) + '">查看</button></td></tr>';
        }).join('');
        Array.prototype.forEach.call(document.querySelectorAll('[data-archive-detail]'), function (btn) {
          btn.addEventListener('click', function () { showArchiveDetail(btn.getAttribute('data-archive-detail')); });
        });
      }
      var pages = Math.max(1, Math.ceil(archiveTotal / pageSize));
      document.getElementById('archivePageInfo').textContent =
        '第 ' + archivePage + ' / ' + pages + ' 页 · 共 ' + archiveTotal + ' 条';
      document.getElementById('archivePrev').disabled = archivePage <= 1;
      document.getElementById('archiveNext').disabled = archivePage * pageSize >= archiveTotal;
    } catch (e) {
      tbody.innerHTML = window.emptyRow(11, '加载失败：' + e.message);
      window.toast(e.message, 'error');
    }
  }

  async function showArchiveDetail(id) {
    try {
      // /api/logs/{id} 在热表未命中时自动回退归档表，返回体带 archived=true
      var row = await API.get('/api/logs/' + encodeURIComponent(id));
      var content = window.renderLogDetail(row, {
        metaHtml: window.escapeHtml(row.username) + ' · ' +
          window.fmtTime(row.started_at) + ' · 数据库 ' + window.escapeHtml(row.db_name || '-') +
          ' · 耗时 ' + window.fmtDuration(row.duration_ms) +
          (row.archived ? ' · <span class="badge muted">归档记录</span>' : '') + ' · ',
        statusHtml: statusBadge(row.exec_status)
      });
      await window.showConfirm('归档执行详情', content, '关闭', { wide: true, hideCancel: true });
    } catch (e) { window.toast(e.message, 'error'); }
  }

  function resetArchiveFilters() {
    ['rId', 'rUsername', 'rDb', 'rStatus', 'rType', 'rFrom', 'rTo', 'rKeyword'].forEach(function (id) {
      document.getElementById(id).value = '';
    });
    archivePage = 1;
    loadArchive();
  }

  async function loadStats() {
    var range = statRange;
    try {
      var url = '/api/admin/stats?range=' + encodeURIComponent(range) + '&top=' + STAT_TOP;
      if (range === 'custom') {
        var from = document.getElementById('statFrom').value;
        var to = document.getElementById('statTo').value;
        if (!from) { window.toast('请选择开始日期', 'error'); return; }
        url += '&from=' + encodeURIComponent(from) + '&to=' + encodeURIComponent(to);
      }
      var s = await API.get(url);
      renderSummary(s);
      renderTrend(s);
      renderType(s.byType || []);
      renderRank(document.getElementById('statUser'), document.getElementById('statUserCount'),
        s.byUser, 'username', '用户');
      renderRank(document.getElementById('statDb'), document.getElementById('statDbCount'),
        s.byDatabase, 'db_name', '数据库');
    } catch (e) { window.toast(e.message, 'error'); }
  }

  function renderSummary(s) {
    var sum = s.summary || {};
    document.getElementById('statRangeLabel').textContent = s.rangeLabel || '-';
    document.getElementById('statWindow').textContent =
      window.fmtTime(s.from) + ' ~ ' + window.fmtTime(s.to);
    var cards = [
      { label: '执行总次数', num: sum.total || 0, cls: 'accent' },
      { label: '成功', num: sum.success || 0, cls: 'good' },
      { label: '失败', num: sum.failed || 0, cls: 'bad' },
      { label: '已阻断', num: sum.blocked || 0 },
      { label: '成功率', num: (sum.successRate || 0) + '%' },
      { label: '变更行数', num: sum.affectedRows || 0 },
      { label: '平均耗时', num: (sum.avgDurationMs || 0) + 'ms' },
      { label: '活跃用户 / 总用户', num: (sum.activeUsers || 0) + ' / ' + (sum.totalUsers || 0) }
    ];
    document.getElementById('statSummary').innerHTML = cards.map(function (c) {
      return '<div class="stat ' + (c.cls || '') + '"><div class="num">' +
        window.escapeHtml(c.num) + '</div><div class="label">' + c.label + '</div></div>';
    }).join('');
  }

  /* 趋势：服务端只给有数据的桶，这里按时间窗补齐空桶，避免柱状图误导 */
  function renderTrend(s) {
    var box = document.getElementById('statTrend');
    var rows = s.trend || [];
    var buckets = fillBuckets(s.from, s.to, s.bucket, rows);
    var peak = buckets.reduce(function (m, b) { return Math.max(m, b.total); }, 0);
    // 单一桶有数据时不能让柱子顶满，否则 4 次也像"爆表"：给一个最小刻度基准
    var max = Math.max(peak, 5);
    box.innerHTML = buckets.map(function (b) {
      var h = b.total > 0 ? Math.max(6, Math.round(b.total / max * 100)) : 0;
      var tip = b.bucket + '：共 ' + b.total + ' 次（成功 ' + b.success +
        ' / 失败 ' + b.failed + ' / 阻断 ' + b.blocked + '）';
      return '<div class="bar' + (b.total > 0 ? '' : ' empty') + '" title="' + window.escapeHtml(tip) + '">' +
        '<div class="bar-fill" data-h="' + h + '"></div>' +
        '<span class="bar-label">' + window.escapeHtml(shortBucket(b.bucket, s.bucket)) + '</span></div>';
    }).join('');
    applySizes(box);
  }

  /* CSP style-src 'self' 会拦掉内联 style 属性，改用 data-* 承载数值后经 CSSOM 应用 */
  function applySizes(root) {
    var nodes = root.querySelectorAll('[data-h]');
    for (var i = 0; i < nodes.length; i++) {
      nodes[i].style.height = nodes[i].getAttribute('data-h') + '%';
    }
    var bars = root.querySelectorAll('[data-w]');
    for (var j = 0; j < bars.length; j++) {
      bars[j].style.width = bars[j].getAttribute('data-w') + '%';
    }
  }

  function fillBuckets(from, to, bucket, rows) {
    var map = {};
    rows.forEach(function (r) { map[r.bucket] = r; });
    var out = [];
    var start = new Date(String(from).replace(' ', 'T'));
    var end = new Date(String(to).replace(' ', 'T'));
    if (isNaN(start.getTime()) || isNaN(end.getTime())) { return rows.slice(); }
    var cursor = new Date(start.getTime());
    var guard = 0;
    while (cursor < end && guard < 400) {
      var key = bucket === 'month'
        ? cursor.getFullYear() + '-' + pad2(cursor.getMonth() + 1)
        : cursor.getFullYear() + '-' + pad2(cursor.getMonth() + 1) + '-' + pad2(cursor.getDate());
      var hit = map[key];
      out.push({
        bucket: key,
        total: hit ? Number(hit.total) : 0,
        success: hit ? Number(hit.success) : 0,
        failed: hit ? Number(hit.failed) : 0,
        blocked: hit ? Number(hit.blocked) : 0
      });
      cursor = bucket === 'month'
        ? new Date(cursor.getFullYear(), cursor.getMonth() + 1, 1)
        : new Date(cursor.getFullYear(), cursor.getMonth(), cursor.getDate() + 1);
      guard++;
    }
    return out;
  }

  function pad2(n) { return (n < 10 ? '0' : '') + n; }

  function shortBucket(key, bucket) {
    return bucket === 'month' ? String(key).substring(5) : String(key).substring(5);
  }

  function renderType(items) {
    var total = items.reduce(function (m, i) { return m + Number(i.cnt || 0); }, 0) || 1;
    var typeBox = document.getElementById('statType');
    typeBox.innerHTML = items.map(function (i) {
      var share = Math.round(Number(i.cnt || 0) / total * 1000) / 10;
      return rankRow(i.type, Number(i.cnt || 0), share, '');
    }).join('');
    applySizes(typeBox);
  }

  /* 排行榜：Top N + 折叠的「其他」，行内用占比条代替长表格 */
  function renderRank(box, countEl, data, key, label) {
    if (!data || !data.items) { box.innerHTML = '<p class="small muted">暂无数据</p>'; return; }
    var items = data.items || [];
    var others = data.others || {};
    var distinct = Number(data.distinct || items.length);
    countEl.textContent = '共 ' + distinct + ' 个' + label +
      (distinct > items.length ? '，显示前 ' + items.length : '');
    var shown = items.reduce(function (m, i) { return m + Number(i.cnt || 0); }, 0);
    var total = shown + Number(others.cnt || 0) || 1;
    var html = items.map(function (i) {
      return rankRow(i[key], Number(i.cnt || 0), Number(i.share || 0),
        '成功 ' + (i.success || 0) + ' · 失败 ' + (i.failed || 0) + ' · 阻断 ' + (i.blocked || 0));
    }).join('');
    if (Number(others.count || 0) > 0) {
      html += rankRow('其他 ' + others.count + ' 个' + label, Number(others.cnt || 0),
        Math.round(Number(others.cnt || 0) / total * 1000) / 10, '已折叠，缩小时间范围可查看明细');
    }
    box.innerHTML = html || '<p class="small muted">暂无数据</p>';
    applySizes(box);
  }

  function rankRow(name, cnt, share, tip) {
    return '<div class="rank-row"' + (tip ? ' title="' + window.escapeHtml(tip) + '"' : '') + '>' +
      '<span class="rank-name">' + window.escapeHtml(name) + '</span>' +
      '<span class="rank-bar"><i data-w="' + Math.min(100, share) + '"></i></span>' +
      '<span class="rank-num">' + cnt + '<em>' + share + '%</em></span></div>';
  }

  document.getElementById('createBtn').addEventListener('click', async function () {
    var msg = document.getElementById('userMsg');
    msg.classList.add('hidden');
    try {
      await API.post('/api/admin/users', {
        username: document.getElementById('newUsername').value.trim(),
        displayName: document.getElementById('newDisplay').value.trim(),
        password: document.getElementById('newPassword').value,
        role: document.getElementById('newRole').value
      });
      window.toast('用户创建成功');
      document.getElementById('newUsername').value = '';
      document.getElementById('newDisplay').value = '';
      document.getElementById('newPassword').value = '';
      loadUsers();
    } catch (e) {
      msg.textContent = e.message;
      msg.classList.remove('hidden');
    }
  });

  document.getElementById('userPrev').addEventListener('click', function () { if (userPage > 1) { userPage--; loadUsers(); } });
  document.getElementById('userNext').addEventListener('click', function () { if (userPage * pageSize < userTotal) { userPage++; loadUsers(); } });
  document.getElementById('auditBtn').addEventListener('click', function () { auditPage = 1; loadAudit(); });
  document.getElementById('auditReset').addEventListener('click', resetAuditFilters);
  document.getElementById('auditRefresh').addEventListener('click', loadAudit);
  document.getElementById('auditExport').addEventListener('click', function () {
    window.exportLogsCsv({
      url: '/api/admin/logs/export',
      query: auditFilterQuery(),
      demoPath: '/api/admin/logs',
      filename: 'all-exec-logs.csv'
    });
  });
  document.getElementById('aKeyword').addEventListener('keydown', function (e) {
    if (e.key === 'Enter') { auditPage = 1; loadAudit(); }
  });
  document.getElementById('aUsername').addEventListener('keydown', function (e) {
    if (e.key === 'Enter') { auditPage = 1; loadAudit(); }
  });
  document.getElementById('auditPrev').addEventListener('click', function () { if (auditPage > 1) { auditPage--; loadAudit(); } });
  document.getElementById('auditNext').addEventListener('click', function () { if (auditPage * pageSize < auditTotal) { auditPage++; loadAudit(); } });

  document.getElementById('archiveBtn').addEventListener('click', function () { archivePage = 1; loadArchive(); });
  document.getElementById('archiveReset').addEventListener('click', resetArchiveFilters);
  document.getElementById('archiveRefresh').addEventListener('click', loadArchive);
  document.getElementById('rId').addEventListener('keydown', function (e) {
    if (e.key === 'Enter') { archivePage = 1; loadArchive(); }
  });
  document.getElementById('rKeyword').addEventListener('keydown', function (e) {
    if (e.key === 'Enter') { archivePage = 1; loadArchive(); }
  });
  document.getElementById('archivePrev').addEventListener('click', function () {
    if (archivePage > 1) { archivePage--; loadArchive(); }
  });
  document.getElementById('archiveNext').addEventListener('click', function () {
    if (archivePage * pageSize < archiveTotal) { archivePage++; loadArchive(); }
  });

  document.getElementById('logoutBtn').addEventListener('click', window.logout);
  document.getElementById('changePwdBtn').addEventListener('click', window.showChangePassword);

  Array.prototype.forEach.call(document.querySelectorAll('#statRange [data-range]'), function (btn) {
    btn.addEventListener('click', function () {
      statRange = btn.getAttribute('data-range');
      Array.prototype.forEach.call(document.querySelectorAll('#statRange [data-range]'), function (b) {
        b.classList.toggle('active', b === btn);
      });
      document.getElementById('statCustom').classList.toggle('hidden', statRange !== 'custom');
      if (statRange !== 'custom') loadStats();
    });
  });
  document.getElementById('statApply').addEventListener('click', loadStats);

  Array.prototype.forEach.call(document.querySelectorAll('[data-tab]'), function (btn) {
    btn.addEventListener('click', function () {
      Array.prototype.forEach.call(document.querySelectorAll('[data-tab]'), function (b) { b.classList.remove('active'); });
      btn.classList.add('active');
      ['users', 'audit', 'archive', 'stats'].forEach(function (name) {
        document.getElementById('tab-' + name).classList.toggle('hidden', name !== btn.getAttribute('data-tab'));
      });
      if (btn.getAttribute('data-tab') === 'stats') loadStats();
      if (btn.getAttribute('data-tab') === 'audit') loadAudit();
      if (btn.getAttribute('data-tab') === 'archive') loadArchive();
    });
  });

  (async function init() {
    var me = await window.loadMe();
    if (!me) return;
    if (me.role !== 'ADMIN') { window.location.href = window.appPath('console.html'); return; }
    currentUser = me.username;
    document.getElementById('whoami').textContent = me.displayName + '（管理员）';
    loadDatabases();
    loadUsers();
    // 支持 admin.html#stats / #audit 直接打开对应标签页
    var hash = String(window.location.hash || '').replace('#', '');
    var tabBtn = hash ? document.querySelector('[data-tab="' + hash + '"]') : null;
    if (tabBtn) tabBtn.click();
  })();
})();
