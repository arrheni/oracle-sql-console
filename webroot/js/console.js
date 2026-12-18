(function () {
  'use strict';

  var guard = window.SqlGuardClient;
  var input = document.getElementById('sqlInput');
  var highlightEl = document.getElementById('sqlHighlight');
  var dbSelect = document.getElementById('dbSelect');
  var editorShell = document.getElementById('editorShell');
  var guardBox = document.getElementById('guardBox');
  var guardPill = document.getElementById('guardPill');
  var charCount = document.getElementById('charCount');
  var stmtList = document.getElementById('stmtList');
  var executeBtn = document.getElementById('executeBtn');
  var executeLabel = executeBtn.innerHTML;
  var resultBox = document.getElementById('resultBox');
  var errorBox = document.getElementById('errorBox');
  var resultHint = document.getElementById('resultHint');
  var logRows = document.getElementById('logRows');
  var pageInfo = document.getElementById('pageInfo');
  var queryBox = document.getElementById('queryBox');
  var queryMeta = document.getElementById('queryMeta');
  var queryHead = document.getElementById('queryHead');
  var queryBody = document.getElementById('queryBody');
  var queryHint = document.getElementById('queryHint');
  var qPrev = document.getElementById('qPrev');
  var qNext = document.getElementById('qNext');
  var qPage = document.getElementById('qPage');
  var formatBtn = document.getElementById('formatBtn');
  var undoFormatBtn = document.getElementById('undoFormatBtn');
  var page = 1;
  var pageSize = 10;
  var total = 0;
  // UPDATE / DELETE 单次允许变更的最大行数，由 /api/databases 下发，服务端强制校验
  var maxWriteRows = 0;
  // 最近一次查询：翻页时复用同一条 SQL 与分页大小
  var lastQuery = null;
  // 格式化前的原文：只保留到下一次手动编辑为止
  var beforeFormat = null;

  function clearQuery() {
    queryBox.classList.add('hidden');
    queryHead.innerHTML = '';
    queryBody.innerHTML = '';
    queryHint.textContent = '';
    lastQuery = null;
  }

  function clearResult() {
    resultBox.classList.add('hidden');
    errorBox.classList.add('hidden');
    resultHint.classList.remove('hidden');
    clearQuery();
  }

  function setResult(text, ok, requestId) {
    resultHint.classList.add('hidden');
    queryBox.classList.add('hidden');
    (ok ? errorBox : resultBox).classList.add('hidden');
    var box = ok ? resultBox : errorBox;
    box.textContent = text;
    if (ok && requestId) {
      var btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'subtle copy-req';
      btn.textContent = '复制请求号';
      btn.addEventListener('click', function () {
        window.copyText(requestId).then(function (copied) {
          window.toast(copied ? '请求号已复制：' + requestId : '复制失败，请手动选中', copied ? 'ok' : 'error');
        });
      });
      box.appendChild(btn);
    }
    box.classList.remove('hidden');
  }

  function cellText(value) {
    if (value === null || value === undefined) return null;
    var text = String(value);
    return text.length > 300 ? text.substring(0, 300) + '…' : text;
  }

  /* 查询结果网格：列定义来自后端元数据，行是数组，同名列不会互相覆盖 */
  function renderQuery(result, sql, db) {
    var columns = result.columns || [];
    var rows = result.rows || [];
    lastQuery = {
      sql: sql,
      db: db,
      page: Number(result.page || 1),
      pageSize: Number(result.pageSize || rows.length || 200),
      hasMore: !!result.hasMore
    };
    resultHint.classList.add('hidden');
    resultBox.classList.add('hidden');
    errorBox.classList.add('hidden');

    queryHead.innerHTML = '<tr><th class="rn">#</th>' + columns.map(function (c) {
      return '<th>' + window.escapeHtml(c.name) + '<span class="col-type">' +
        window.escapeHtml(c.type) + '</span></th>';
    }).join('') + '</tr>';

    if (!rows.length) {
      queryBody.innerHTML = window.emptyRow(columns.length + 1, '查询无结果（0 行）');
    } else {
      var offset = (lastQuery.page - 1) * lastQuery.pageSize;
      queryBody.innerHTML = rows.map(function (row, index) {
        return '<tr><td class="rn">' + (offset + index + 1) + '</td>' +
          row.map(function (value) {
            var text = cellText(value);
            return text === null
              ? '<td class="null-cell">(NULL)</td>'
              : '<td title="' + window.escapeHtml(text) + '">' + window.escapeHtml(text) + '</td>';
          }).join('') + '</tr>';
      }).join('');
    }

    queryMeta.textContent = '目标库 ' + (result.databaseLabel || result.database) +
      ' · 本页 ' + rows.length + ' 行 · 耗时 ' + window.fmtDuration(result.durationMs) +
      (result.logId ? ' · 审计记录 #' + result.logId : '');
    queryHint.textContent = result.hasMore
      ? '结果多于当前页：可翻页继续查看，或加 WHERE / ORDER BY 缩小范围。'
      : (rows.length ? '已到结果末尾。' : '');
    qPage.textContent = '第 ' + lastQuery.page + ' 页';
    qPrev.disabled = lastQuery.page <= 1;
    qNext.disabled = !result.hasMore;
    queryBox.classList.remove('hidden');
  }

  async function submit(sql, db, targetPage, confirmFirst) {
    if (confirmFirst) {
      var check = renderGuard();
      if (!check.ok) {
        window.toast('前端预检未通过，已阻断提交', 'error');
        return;
      }
      var content = '<p class="small muted">目标数据库：<b>' + window.escapeHtml(dbLabel(db)) + '</b>' +
        (check.isQuery ? ' · 只读查询，结果按页返回' : '') + '</p>' +
        check.statements.map(function (s, i) {
          return '<div class="stmt ok"><span class="badge info">' + (i + 1) + '. ' +
            window.escapeHtml(s.type) + '</span><div class="text">' +
            window.highlightSql(s.text) + '</div></div>';
        }).join('');
      var ok = await window.showConfirm('确认执行以下 SQL？', content, '确认执行');
      if (!ok) return;
    }

    var body = { sql: sql, db: db, page: targetPage || 1 };
    if (lastQuery) body.pageSize = lastQuery.pageSize;

    executeBtn.disabled = true;
    executeBtn.innerHTML = '执行中…';
    try {
      var result = await API.post('/api/execute', body);
      if (result && result.kind === 'QUERY') {
        renderQuery(result, sql, db);
      } else {
        clearQuery();
        setResult('执行成功 · 目标库 ' + (result.databaseLabel || result.database) +
          ' · ' + result.statementCount + ' 条语句 · 影响 ' + result.affectedRows +
          ' 行 · 耗时 ' + window.fmtDuration(result.durationMs) + ' · 请求号 ' + result.requestId +
          (result.logId ? ' · 审计记录 #' + result.logId : ''), true, result.requestId);
      }
      page = 1;
      await loadLogs();
    } catch (e) {
      setResult(e.message, false);
    } finally {
      executeBtn.innerHTML = executeLabel;
      renderGuard();
    }
  }

  /** 高亮层与输入层同步：内容、滚动、高度都跟 textarea 走，保证光标不漂移。 */
  function syncEditor() {
    // 末尾补一个换行：textarea 末行为空时 pre 不会渲染出这一行
    highlightEl.innerHTML = window.highlightSql(input.value) + '\n';
    input.style.height = 'auto';
    input.style.height = input.scrollHeight + 'px';
  }

  function renderGuard() {
    var result = guard.analyze(input.value);
    executeBtn.disabled = !result.ok;
    charCount.textContent = input.value.length + ' / ' + guard.MAX_CHARS;
    editorShell.classList.toggle('has-error', !!input.value.trim() && !result.ok);
    syncEditor();

    var state = !input.value.trim() ? 'idle' : (result.ok ? 'ok' : 'bad');
    guardPill.className = 'guard-pill state-' + state;
    guardPill.textContent = state === 'idle' ? '待输入' : (state === 'ok' ? '检查通过' : '已阻断');

    guardBox.className = 'notice ' + (result.ok ? 'ok' : (input.value.trim() ? 'error' : 'warn'));
    if (!input.value.trim()) {
      guardBox.textContent = '尚未输入 SQL';
    } else if (result.ok) {
      guardBox.textContent = result.isQuery
        ? '检查通过：只读查询，结果按页返回（建议加 WHERE / ORDER BY 控制范围）'
        : '检查通过：' + result.statements.length + ' 条语句可以执行' +
          (maxWriteRows > 0 ? '（UPDATE / DELETE 变更超过 ' + maxWriteRows + ' 行将被阻断）' : '');
    } else {
      guardBox.textContent = '已阻断：' + result.reasons.join('；');
    }

    var html = '';
    result.statements.forEach(function (s, idx) {
      html += '<div class="stmt ' + (s.ok ? 'ok' : 'fail') + '">' +
        '<div class="head"><span class="badge ' + (s.ok ? 'info' : 'fail') + '">' +
        (idx + 1) + '. ' + window.escapeHtml(s.type) + '</span>' +
        '<span class="small muted">' + (s.ok ? '通过' : '阻断') + '</span></div>' +
        '<div class="text">' + window.highlightSql(s.text) + '</div></div>';
    });
    stmtList.innerHTML = html;
    return result;
  }

  function doFormat() {
    if (!input.value.trim()) {
      window.toast('请先输入 SQL', 'error');
      return;
    }
    if (!window.SqlFormat || typeof window.SqlFormat.format !== 'function') {
      window.toast('格式化模块未加载，请刷新页面', 'error');
      return;
    }
    var original = input.value;
    var result = window.SqlFormat.format(original);
    if (!result.changed) {
      window.toast(result.reason === 'empty' ? '没有可格式化的内容' : '已是规范格式，无需调整', 'ok');
      return;
    }
    beforeFormat = original;
    input.value = result.text;
    undoFormatBtn.classList.remove('hidden');
    renderGuard();
    window.toast('已格式化，可点「撤销格式化」恢复', 'ok');
  }

  function undoFormat() {
    if (beforeFormat === null) return;
    input.value = beforeFormat;
    beforeFormat = null;
    undoFormatBtn.classList.add('hidden');
    renderGuard();
  }

  function insertAtCursor(text) {
    var start = input.selectionStart;
    var end = input.selectionEnd;
    if (typeof input.setRangeText === 'function') {
      input.setRangeText(text, start, end, 'end');
    } else {
      input.value = input.value.substring(0, start) + text + input.value.substring(end);
      input.selectionStart = input.selectionEnd = start + text.length;
    }
    renderGuard();
  }

  async function loadDatabases() {
    try {
      var data = await API.get('/api/databases');
      var items = data.items || [];
      var options = items.map(function (d) {
        return '<option value="' + window.escapeHtml(d.name) + '">' + window.escapeHtml(d.label) + '</option>';
      }).join('');
      dbSelect.innerHTML = options || '<option value="default">默认数据库</option>';
      dbSelect.value = data.default || (items[0] && items[0].name) || 'default';
      document.getElementById('fDb').innerHTML = '<option value="">全部</option>' + options;
      maxWriteRows = Number(data.maxWriteRows || 0);
      var limitEl = document.getElementById('rowLimitHint');
      if (limitEl) {
        limitEl.textContent = maxWriteRows > 0
          ? 'UPDATE / DELETE 单次最多变更 ' + maxWriteRows + ' 行，超过将被阻断并整体回滚'
          : 'UPDATE / DELETE 行数不设上限';
      }
    } catch (e) {
      dbSelect.innerHTML = '<option value="default">默认数据库</option>';
      window.toast(e.message, 'error');
    }
  }

  function dbLabel(name) {
    var options = dbSelect.querySelectorAll('option');
    for (var i = 0; i < options.length; i++) {
      if (options[i].value === name) return options[i].textContent;
    }
    return name || '-';
  }

  function filterQuery() {
    return 'status=' + encodeURIComponent(document.getElementById('fStatus').value) +
      '&type=' + encodeURIComponent(document.getElementById('fType').value) +
      '&db=' + encodeURIComponent(document.getElementById('fDb').value) +
      '&from=' + encodeURIComponent(document.getElementById('fFrom').value) +
      '&to=' + encodeURIComponent(document.getElementById('fTo').value) +
      '&keyword=' + encodeURIComponent(document.getElementById('fKeyword').value);
  }

  function queryString() {
    return '?' + filterQuery() + '&page=' + page + '&size=' + pageSize;
  }

  async function loadLogs() {
    logRows.innerHTML = window.loadingRow(9, '加载中…');
    try {
      var data = await API.get('/api/logs' + queryString());
      total = Number(data.total || 0);
      var rows = data.rows || [];
      if (!rows.length) {
        logRows.innerHTML = window.emptyRow(9, total ? '当前页没有记录' : '暂无记录');
      } else {
        logRows.innerHTML = rows.map(function (r) {
          var cls = r.exec_status === 'FAILED' ? ' class="row-fail"'
            : (r.exec_status === 'BLOCKED' ? ' class="row-blocked"' : '');
          return '<tr' + cls + '><td class="nowrap">' + window.fmtTime(r.started_at) + '</td>' +
            '<td class="nowrap">' + window.escapeHtml(r.db_name || '-') + '</td>' +
            window.sqlCell(r.sql_preview) +
            '<td class="nowrap">' + window.typeTag(r.sql_types) + '</td>' +
            '<td class="nowrap">' + window.statusBadge(r.exec_status) + '</td>' +
            '<td class="num">' + window.escapeHtml(r.affected_rows) + '</td>' +
            '<td class="num">' + window.durationCell(r.duration_ms) + '</td>' +
            '<td class="mono">' + window.escapeHtml(r.client_ip) + '</td>' +
            '<td class="actions"><button type="button" data-id="' + window.escapeHtml(r.log_id) + '" class="detailBtn subtle">查看</button></td></tr>';
        }).join('');
        Array.prototype.forEach.call(document.querySelectorAll('.detailBtn'), function (btn) {
          btn.addEventListener('click', function () { showDetail(btn.getAttribute('data-id')); });
        });
      }
      var pages = Math.max(1, Math.ceil(total / pageSize));
      pageInfo.textContent = '第 ' + page + ' / ' + pages + ' 页 · 共 ' + total + ' 条';
      document.getElementById('prevPage').disabled = page <= 1;
      document.getElementById('nextPage').disabled = page * pageSize >= total;
    } catch (e) {
      logRows.innerHTML = window.emptyRow(9, '加载失败：' + e.message);
      window.toast(e.message, 'error');
    }
  }

  async function showDetail(id) {
    try {
      var row = await API.get('/api/logs/' + encodeURIComponent(id));
      var content = window.renderLogDetail(row, {
        metaHtml: '请求 ' + window.escapeHtml(row.request_id) + ' · ' +
          window.fmtTime(row.started_at) + ' · 数据库 ' + window.escapeHtml(row.db_name || '-') +
          ' · 耗时 ' + window.fmtDuration(row.duration_ms) + ' · ',
        statusHtml: window.statusBadge(row.exec_status)
      });
      await window.showConfirm('执行详情', content, '关闭', { wide: true, hideCancel: true });
    } catch (e) {
      window.toast(e.message, 'error');
    }
  }

  function resetFilters() {
    ['fStatus', 'fType', 'fDb', 'fFrom', 'fTo', 'fKeyword'].forEach(function (id) {
      document.getElementById(id).value = '';
    });
    page = 1;
    loadLogs();
  }

  async function init() {
    var me = await window.loadMe();
    if (!me) return;
    document.getElementById('whoami').textContent = me.displayName + '（' + me.role + '）';
    if (me.role === 'ADMIN') document.getElementById('adminLink').classList.remove('hidden');
  }

  input.addEventListener('input', function () {
    // 手动编辑后「撤销格式化」不再有意义：再点会把用户的改动一起丢掉
    beforeFormat = null;
    undoFormatBtn.classList.add('hidden');
    renderGuard();
  });
  input.addEventListener('keydown', function (e) {
    if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {
      e.preventDefault();
      if (!executeBtn.disabled) submit(input.value, dbSelect.value, 1, true);
    } else if ((e.ctrlKey || e.metaKey) && e.shiftKey && (e.key === 'F' || e.key === 'f')) {
      e.preventDefault();
      doFormat();
    } else if (e.key === 'Tab' && !e.ctrlKey && !e.metaKey && !e.altKey) {
      e.preventDefault();
      insertAtCursor('  ');
    }
  });
  formatBtn.addEventListener('click', doFormat);
  undoFormatBtn.addEventListener('click', undoFormat);

  document.getElementById('clearBtn').addEventListener('click', function () {
    input.value = '';
    beforeFormat = null;
    undoFormatBtn.classList.add('hidden');
    renderGuard();
    clearResult();
  });
  document.getElementById('exampleBtn').addEventListener('click', function () {
    input.value = "UPDATE demo_order SET status = 'CLOSED'\nWHERE order_no = 'SO20261130001';";
    renderGuard();
  });
  document.getElementById('exampleQueryBtn').addEventListener('click', function () {
    input.value = "SELECT order_no, status, created_at\nFROM demo_order\nWHERE status = 'OPEN'\nORDER BY created_at DESC;";
    renderGuard();
  });
  document.getElementById('logoutBtn').addEventListener('click', window.logout);
  document.getElementById('changePwdBtn').addEventListener('click', window.showChangePassword);

  executeBtn.addEventListener('click', function () {
    submit(input.value, dbSelect.value, 1, true);
  });

  qPrev.addEventListener('click', function () {
    if (lastQuery && lastQuery.page > 1) {
      submit(lastQuery.sql, lastQuery.db, lastQuery.page - 1, false);
    }
  });
  qNext.addEventListener('click', function () {
    if (lastQuery && lastQuery.hasMore) {
      submit(lastQuery.sql, lastQuery.db, lastQuery.page + 1, false);
    }
  });

  document.getElementById('filterBtn').addEventListener('click', function () { page = 1; loadLogs(); });
  document.getElementById('resetBtn').addEventListener('click', resetFilters);
  document.getElementById('refreshBtn').addEventListener('click', loadLogs);
  document.getElementById('exportBtn').addEventListener('click', function () {
    window.exportLogsCsv({
      url: '/api/logs/export',
      query: filterQuery(),
      demoPath: '/api/logs',
      filename: 'my-exec-logs.csv'
    });
  });
  document.getElementById('fKeyword').addEventListener('keydown', function (e) {
    if (e.key === 'Enter') { page = 1; loadLogs(); }
  });
  document.getElementById('pageSize').addEventListener('change', function (e) {
    pageSize = Number(e.target.value) || 10;
    page = 1;
    loadLogs();
  });
  document.getElementById('prevPage').addEventListener('click', function () {
    if (page > 1) { page--; loadLogs(); }
  });
  document.getElementById('nextPage').addEventListener('click', function () {
    if (page * pageSize < total) { page++; loadLogs(); }
  });

  init();
  renderGuard();
  loadDatabases().then(loadLogs);
})();
