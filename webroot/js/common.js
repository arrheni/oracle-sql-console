(function () {
  'use strict';

  /*
   * 演示数据只在两种静态预览环境启用：
   *   1) file:// 直接打开页面
   *   2) WorkBuddy 内置静态预览（127.0.0.1 且路径以 /static-html/ 开头）
   * 真实 HTTP 部署不会命中，避免任何假数据进入生产界面。
   */
  var loc = window.location || {};
  var isFileProtocol = String(loc.protocol || '') === 'file:';
  var isPreviewHost = String(loc.hostname || '') === '127.0.0.1' &&
    String(loc.pathname || '').indexOf('/static-html/') === 0;
  var DEMO_MODE = isFileProtocol || isPreviewHost;
  if (DEMO_MODE && document.body) document.body.classList.add('demo-mode');
  window.DEMO_MODE = DEMO_MODE;

  window.appPath = function (name) {
    return DEMO_MODE ? name : '/' + name;
  };

  function buildDemoApi() {
    var now = new Date();
    function stamp(minAgo) {
      var d = new Date(now.getTime() - minAgo * 60000);
      var p = function (n) { return String(n).padStart(2, '0'); };
      return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate()) +
        'T' + p(d.getHours()) + ':' + p(d.getMinutes()) + ':' + p(d.getSeconds());
    }
    var databases = [
      { name: 'ORCL', label: '生产库 ORCL', url: 'jdbc:oracle:thin:@//10.0.0.11:1521/orcl' },
      { name: 'HRPROD', label: 'HR 生产库', url: 'jdbc:oracle:thin:@//10.0.0.12:1521/hrprod' }
    ];
    var longColumns = ['ACCEPT_ID', 'ACCEPT_CODE', 'CHANGE_ID', 'RELATED_ID', 'CHANGE_FLAG',
      'DELAY_CAUSE', 'SERVICE_CODE', 'ACCEPT_TIME', 'ORDER_ID', 'URGENT_FLAG', 'URGENT_CAUSE',
      'URGENT_DETAIL', 'CONVEN_FLAG', 'UNCON_TYPE', 'UNCON_CAUSE', 'PRE_FLAG', 'IS_REPAY_LOAN',
      'BALANCE_FLAG', 'IS_ADD_DELAY', 'IS_RENEW_PAYMENT', 'BILL_SEND_TYPE', 'PRE_VALIDATE_DATE',
      'ACCEPT_STATUS', 'FEE_AMOUNT', 'VALIDATE_TIME', 'LIAB_VALIDATE_TIME', 'FINISH_TIME',
      'ORGAN_CODE', 'REVIEW_ID', 'REVIEW_PROPERTY', 'REVIEW_RESULT', 'REVIEW_VIEW', 'REVIEW_TIME',
      'REVIEW_END_CAUSE', 'BACK_ENTYR_CAUSE', 'REVIEW_ACCEPT_RATE', 'REVIEW_INPUT_RATE',
      'REVIEW_RATE', 'CANCEL_ID', 'CANCEL_TIME', 'CANCEL_CAUSE', 'CANCEL_NOTE', 'HESITATE_FLAG',
      'IS_SIGN_FLAG', 'SIGN_NO_LIST', 'ROLLBACK_APP_ID', 'ROLLBACK_APP_TIME', 'ROLLBACK_CAUSE'];
    var longValues = ["279268301", "'z612026121440688881'", '1542234', 'null', "'1'", 'null', "'CM'",
      "to_date('14-12-2026', 'dd-mm-yyyy')", '1'];
    for (var li = 0; li < longColumns.length - longValues.length; li++) longValues.push('null');
    var longSql = 'insert into DEV_PAS.T_CS_ACCEPT_CHANGE (' + longColumns.join(', ') + ')\n' +
      'values (' + longValues.join(', ') + ');';
    var logs = [
      { log_id: 1008, username: 'zhangsan', db_name: 'ORCL', started_at: stamp(3),
        sql_preview: "UPDATE demo_order SET status = 'CLOSED' WHERE order_no = 'SO20261130001';",
        sql_text: "UPDATE demo_order SET status = 'CLOSED' WHERE order_no = 'SO20261130001';",
        sql_types: 'UPDATE', exec_status: 'SUCCESS', affected_rows: 1, duration_ms: 18,
        client_ip: '10.20.3.41', requestId: 'DEMO-1008', request_id: 'DEMO-1008', error_message: null },
      // 超长 SQL：用于验证审计列表里三行截断 + 详情弹窗滚动/复制的显示效果
      { log_id: 1009, username: 'wangyt1_wb', db_name: 'HRPROD', started_at: stamp(12),
        sql_preview: longSql.substring(0, 4000), sql_text: longSql,
        sql_types: 'INSERT', exec_status: 'FAILED', affected_rows: 0, duration_ms: 35012,
        client_ip: '10.20.3.77', requestId: 'DEMO-1009', request_id: 'DEMO-1009',
        error_message: '等待数据库响应超时（已超过 35 秒没有返回）。大表或慢语句可调大 db.read.timeout.ms / db.query.timeout.seconds，或缩小 WHERE 范围、分批执行。原始错误：IO 错误: Socket read timed out' },
      { log_id: 1007, username: 'admin', db_name: 'HRPROD', started_at: stamp(26),
        sql_preview: "INSERT INTO hr_employee (id, name) VALUES (9001, '测试员工');",
        sql_text: "INSERT INTO hr_employee (id, name) VALUES (9001, '测试员工');",
        sql_types: 'INSERT', exec_status: 'SUCCESS', affected_rows: 1, duration_ms: 11,
        client_ip: '10.20.3.8', requestId: 'DEMO-1007', request_id: 'DEMO-1007', error_message: null },
      { log_id: 1006, username: 'lisi', db_name: 'ORCL', started_at: stamp(94),
        sql_preview: 'DELETE FROM demo_order',
        sql_text: 'DELETE FROM demo_order',
        sql_types: 'DELETE', exec_status: 'BLOCKED', affected_rows: 0, duration_ms: 0,
        client_ip: '10.20.3.55', requestId: 'DEMO-1006', request_id: 'DEMO-1006',
        error_message: 'DELETE 缺少 WHERE 条件，已被阻断' },
      { log_id: 1005, username: 'zhangsan', db_name: 'HRPROD', started_at: stamp(210),
        sql_preview: "UPDATE hr_employee SET dept = 'IT' WHERE id = 9001;",
        sql_text: "UPDATE hr_employee SET dept = 'IT' WHERE id = 9001;",
        sql_types: 'UPDATE', exec_status: 'FAILED', affected_rows: 0, duration_ms: 7,
        client_ip: '10.20.3.41', requestId: 'DEMO-1005', request_id: 'DEMO-1005',
        error_message: 'ORA-00001: 违反唯一约束条件' }
    ];
    // 归档演示数据：管理后台「归档记录」tab 用，验证归档后仍可查询与查看原文
    var archiveLogs = [
      { log_id: 990, username: 'lisi', db_name: 'ORCL', started_at: stamp(4320),
        sql_preview: "UPDATE demo_order SET status = 'VOID' WHERE order_no = 'SO20260101001';",
        sql_text: "UPDATE demo_order SET status = 'VOID' WHERE order_no = 'SO20260101001';",
        sql_types: 'UPDATE', exec_status: 'SUCCESS', affected_rows: 1, duration_ms: 22,
        client_ip: '10.20.3.55', request_id: 'DEMO-990', error_message: null, archived_at: stamp(4000) },
      { log_id: 989, username: 'wangyt1_wb', db_name: 'HRPROD', started_at: stamp(5760),
        sql_preview: longSql.substring(0, 4000), sql_text: longSql,
        sql_types: 'INSERT', exec_status: 'FAILED', affected_rows: 0, duration_ms: 30114,
        client_ip: '10.20.3.77', request_id: 'DEMO-989',
        error_message: 'ORA-00001: 违反唯一约束条件', archived_at: stamp(5400) }
    ];
    var users = [
      { username: 'admin', display_name: '系统管理员', user_role: 'ADMIN', is_enabled: 'Y', created_at: stamp(10080) },
      { username: 'zhangsan', display_name: '张三', user_role: 'USER', is_enabled: 'Y', created_at: stamp(4320) },
      { username: 'lisi', display_name: '李四', user_role: 'USER', is_enabled: 'N', created_at: stamp(2880) }
    ];

    function params(path) {
      var out = {};
      var q = path.indexOf('?');
      if (q < 0) return out;
      path.substring(q + 1).split('&').forEach(function (part) {
        var kv = part.split('=');
        if (kv[0]) out[decodeURIComponent(kv[0])] = decodeURIComponent(kv[1] || '');
      });
      return out;
    }
    function pageOf(list, p) {
      var page = Math.max(1, Number(p.page || 1));
      var size = Math.max(1, Number(p.size || 10));
      return { total: list.length, rows: list.slice((page - 1) * size, page * size) };
    }
    function filterLogs(p, includeUser) {
      return logs.filter(function (r) {
        if (p.status && r.exec_status !== p.status) return false;
        if (p.type && r.sql_types !== p.type) return false;
        if (p.db && r.db_name !== p.db) return false;
        if (p.username && r.username !== p.username) return false;
        if (p.keyword && r.sql_text.toLowerCase().indexOf(p.keyword.toLowerCase()) < 0) return false;
        if (p.from && r.started_at.substring(0, 10) < p.from) return false;
        if (p.to && r.started_at.substring(0, 10) > p.to) return false;
        return true;
      }).map(function (r) {
        if (includeUser) return r;
        return r;
      });
    }
    function label(name) {
      for (var i = 0; i < databases.length; i++) if (databases[i].name === name) return databases[i].label;
      return name || '-';
    }

    return function dispatch(path, options) {
      var method = (options.method || 'GET').toUpperCase();
      var body = options.body || {};
      var clean = path.split('?')[0];
      var p = params(path);
      var me = { username: 'admin', displayName: '系统管理员', role: 'ADMIN' };
      if (clean === '/api/auth/login') return { ok: true, user: me };
      if (clean === '/api/auth/logout') return { ok: true };
      if (clean === '/api/auth/change-password') return { passwordChanged: true, sessionsInvalidated: 1 };
      if (clean === '/api/auth/me') return me;
      if (clean === '/api/databases') return { items: databases, default: 'ORCL',
        queryPageSize: 200, queryMaxRows: 2000, maxWriteRows: 50 };
      if (clean === '/api/logs' && method === 'GET') return pageOf(filterLogs(p, false), p);
      if (clean === '/api/admin/logs' && method === 'GET') return pageOf(filterLogs(p, true), p);
      if (clean === '/api/admin/archive/logs' && method === 'GET') {
        return pageOf(archiveLogs.filter(function (r) {
          if (p.logId && String(r.log_id) !== p.logId) return false;
          if (p.username && r.username !== p.username) return false;
          if (p.status && r.exec_status !== p.status) return false;
          if (p.type && r.sql_types !== p.type) return false;
          if (p.db && r.db_name !== p.db) return false;
          if (p.keyword && r.sql_text.toLowerCase().indexOf(p.keyword.toLowerCase()) < 0) return false;
          if (p.from && r.started_at.substring(0, 10) < p.from) return false;
          if (p.to && r.started_at.substring(0, 10) > p.to) return false;
          return true;
        }), p);
      }
      if (clean.indexOf('/api/logs/') === 0) {
        var id = decodeURIComponent(clean.substring('/api/logs/'.length));
        var found = logs.filter(function (r) { return String(r.log_id) === id; })[0];
        if (!found) {
          // 模拟服务端 findById 的热表未命中 -> 归档表回退
          found = archiveLogs.filter(function (r) { return String(r.log_id) === id; })[0];
          if (found) return Object.assign({}, found, { archived: true });
        }
        if (!found) throw new Error('演示记录不存在');
        return found;
      }
      if (clean === '/api/admin/users' && method === 'GET') return pageOf(users, p);
      if (clean === '/api/admin/users' && method === 'POST') {
        if (!body.username || !body.password) throw new Error('用户名和密码不能为空');
        users.push({ username: body.username, display_name: body.displayName || body.username,
          user_role: body.role || 'USER', is_enabled: 'Y', created_at: stamp(0) });
        return { username: body.username };
      }
      if (clean.indexOf('/api/admin/users/') === 0) {
        var name = decodeURIComponent(clean.split('/').pop());
        var target = users.filter(function (u) { return u.username === name; })[0];
        if (!target) throw new Error('演示用户不存在');
        if (clean.indexOf('/password') > 0) return { ok: true };
        if (body.role) target.user_role = body.role;
        if (body.enabled !== undefined) target.is_enabled = body.enabled ? 'Y' : 'N';
        return { username: name, role: target.user_role, enabled: target.is_enabled === 'Y' };
      }
      if (clean === '/api/admin/stats') {
        var range = p.range || 'week';
        var now = new Date();
        var start = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 6);
        if (range === 'month') start = new Date(now.getFullYear(), now.getMonth(), 1);
        if (range === 'year') start = new Date(now.getFullYear(), 0, 1);
        if (range === 'custom') {
          start = new Date(String(p.from || '').replace(' ', 'T') || now.getTime() - 6 * 86400000);
        }
        var end = new Date(now.getFullYear(), now.getMonth(), now.getDate() + 1);
        if (range === 'custom' && p.to) end = new Date(String(p.to).replace(' ', 'T') + 'T00:00:00');
        var scoped = logs.filter(function (r) { return new Date(r.started_at) >= start; });
        var success = scoped.filter(function (r) { return r.exec_status === 'SUCCESS'; }).length;
        var failed = scoped.filter(function (r) { return r.exec_status === 'FAILED'; }).length;
        var blocked = scoped.filter(function (r) { return r.exec_status === 'BLOCKED'; }).length;
        function group(key) {
          var map = {};
          scoped.forEach(function (r) {
            var k = r[key] || '-';
            if (!map[k]) map[k] = { cnt: 0, success: 0, failed: 0, blocked: 0, rows: 0 };
            map[k].cnt++;
            if (r.exec_status === 'SUCCESS') { map[k].success++; map[k].rows += Number(r.affected_rows || 0); }
            else if (r.exec_status === 'FAILED') map[k].failed++;
            else if (r.exec_status === 'BLOCKED') map[k].blocked++;
          });
          var keys = Object.keys(map).sort(function (a, b) { return map[b].cnt - map[a].cnt; });
          var total = scoped.length || 1;
          var items = keys.slice(0, Number(p.top || 8)).map(function (k) {
            var item = Object.assign({}, map[k]);
            item[key] = k;
            item.share = Math.round(map[k].cnt / total * 1000) / 10;
            return item;
          });
          var rest = keys.slice(Number(p.top || 8));
          var others = { count: rest.length, cnt: 0, rows: 0 };
          rest.forEach(function (k) { others.cnt += map[k].cnt; others.rows += map[k].rows; });
          return { items: items, distinct: keys.length, others: others, top: Number(p.top || 8) };
        }
        var byUser = group('username');
        var byDatabase = group('db_name');
        var bucket = range === 'year' ? 'month' : 'day';
        var trendMap = {};
        scoped.forEach(function (r) {
          var key = bucket === 'month' ? r.started_at.substring(0, 7) : r.started_at.substring(0, 10);
          if (!trendMap[key]) trendMap[key] = { bucket: key, total: 0, success: 0, failed: 0, blocked: 0 };
          trendMap[key].total++;
          if (r.exec_status === 'SUCCESS') trendMap[key].success++;
          else if (r.exec_status === 'FAILED') trendMap[key].failed++;
          else if (r.exec_status === 'BLOCKED') trendMap[key].blocked++;
        });
        var totalCnt = scoped.length;
        return {
          range: range,
          rangeLabel: { week: '本周', month: '本月', year: '本年', custom: '自定义' }[range] || range,
          from: stamp(start.getTime() ? Math.round((now - start) / 60000) : 0),
          to: stamp(0),
          bucket: bucket,
          summary: {
            total: totalCnt, success: success, failed: failed, blocked: blocked, running: 0,
            affectedRows: scoped.reduce(function (m, r) { return m + Number(r.affected_rows || 0); }, 0),
            avgDurationMs: 18, activeUsers: byUser.distinct, activeDatabases: byDatabase.distinct,
            successRate: totalCnt ? Math.round(success / totalCnt * 1000) / 10 : 0,
            totalUsers: users.length
          },
          success: success, failed: failed, blocked: blocked,
          totalUsers: users.length, activeUsers: byUser.distinct,
          byType: ['SELECT', 'INSERT', 'UPDATE', 'DELETE'].map(function (t) {
            return { type: t, cnt: scoped.filter(function (r) { return r.sql_types === t; }).length };
          }),
          trend: Object.keys(trendMap).sort().map(function (k) { return trendMap[k]; }),
          byUser: byUser,
          byDatabase: byDatabase
        };
      }
      if (clean === '/api/execute' && method === 'POST') {
        var sql = String(body.sql || '');
        if (window.SqlGuardClient) {
          var check = window.SqlGuardClient.analyze(sql);
          if (!check.ok) throw new Error(check.reasons[0]);
        }
        var seq = 1009 + logs.length;
        var db = body.db || 'ORCL';
        var first = sql.trim().split(/\s+/)[0].toUpperCase();
        if (first === 'SELECT') {
          // 演示查询结果：共 613 行，按页返回，用于展示结果网格与翻页
          var demoTotal = 613;
          var qPage = Math.max(1, Number(body.page || 1));
          var qSize = Math.max(1, Number(body.pageSize || 200));
          var from = (qPage - 1) * qSize;
          var demoRows = [];
          for (var i = from; i < Math.min(from + qSize, demoTotal); i++) {
            demoRows.push([
              i + 1,
              'SO' + (20261130001 + i),
              i % 7 === 3 ? null : (i % 2 ? 'OPEN' : 'CLOSED'),
              stamp(0)
            ]);
          }
          var queryRow = {
            log_id: seq, username: 'admin', db_name: db, started_at: stamp(0),
            sql_preview: sql.length > 180 ? sql.substring(0, 180) + '…' : sql,
            sql_text: sql, sql_types: 'SELECT', exec_status: 'SUCCESS',
            affected_rows: demoRows.length, duration_ms: 24,
            client_ip: '127.0.0.1', request_id: 'DEMO-' + seq, error_message: null
          };
          logs.unshift(queryRow);
          return {
            status: 'SUCCESS', kind: 'QUERY', database: db, databaseLabel: label(db),
            statementCount: 1,
            columns: [
              { name: 'ORDER_NO', type: 'NUMBER' },
              { name: 'ORDER_CODE', type: 'VARCHAR2' },
              { name: 'STATUS', type: 'VARCHAR2' },
              { name: 'CREATED_AT', type: 'DATE' }
            ],
            rows: demoRows, rowCount: demoRows.length,
            hasMore: from + demoRows.length < demoTotal,
            page: qPage, pageSize: qSize, affectedRows: 0, durationMs: 24,
            requestId: queryRow.request_id, logId: seq
          };
        }
        var row = {
          log_id: seq, username: 'admin', db_name: db, started_at: stamp(0),
          sql_preview: sql.length > 180 ? sql.substring(0, 180) + '…' : sql,
          sql_text: sql, sql_types: sql.trim().split(/\s+/)[0].toUpperCase(),
          exec_status: 'SUCCESS', affected_rows: 1, duration_ms: 12,
          client_ip: '127.0.0.1', request_id: 'DEMO-' + seq, error_message: null
        };
        logs.unshift(row);
        return { database: db, databaseLabel: label(db), statementCount: 1,
          affectedRows: 1, durationMs: 12, requestId: row.request_id, logId: seq };
      }
      throw new Error('演示模式不支持该请求：' + clean);
    };
  }

  var demoDispatch = DEMO_MODE ? buildDemoApi() : null;

  async function request(path, options) {
    options = options || {};
    var method = options.method || 'GET';
    if (DEMO_MODE) return demoDispatch(path, options);
    var headers = { 'X-Requested-With': 'XMLHttpRequest' };
    if (options.body !== undefined && options.body !== null) {
      headers['Content-Type'] = 'application/json';
    }
    var response;
    try {
      response = await fetch(path, {
        method: method,
        headers: headers,
        credentials: 'same-origin',
        body: options.body === undefined || options.body === null
          ? undefined : JSON.stringify(options.body)
      });
    } catch (e) {
      throw new Error('无法连接服务，请检查网络或联系管理员');
    }
    var text = await response.text();
    var data = null;
    if (text) {
      try { data = JSON.parse(text); } catch (e) { data = null; }
    }
    if (response.status === 401 && path !== '/api/auth/login') {
      window.location.href = window.appPath('index.html');
      throw new Error('会话已过期，请重新登录');
    }
    if (!response.ok) {
      var error = (data && data.error) || {};
      throw new Error(error.message || ('请求失败（HTTP ' + response.status + '）'));
    }
    // 防止服务端把分页对象退化成字符串时前端静默显示「暂无记录」
    if (data !== null && typeof data !== 'object') {
      throw new Error('服务返回数据格式异常（可能前后端版本不匹配），请联系管理员');
    }
    return data;
  }

  window.API = {
    get: function (path) { return request(path); },
    post: function (path, body) { return request(path, { method: 'POST', body: body || {} }); },
    put: function (path, body) { return request(path, { method: 'PUT', body: body || {} }); },
    del: function (path) { return request(path, { method: 'DELETE' }); }
  };

  window.escapeHtml = function (value) {
    return String(value === null || value === undefined ? '' : value)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  };

  window.fmtTime = function (value) {
    if (!value) return '-';
    return String(value).replace('T', ' ').substring(0, 19);
  };

  /** 耗时：毫秒原样显示，超过 1 秒换算成秒，避免一长串数字。 */
  window.fmtDuration = function (ms) {
    var value = Number(ms);
    if (!isFinite(value) || value < 0) return '-';
    if (value < 1000) return Math.round(value) + 'ms';
    return (value / 1000).toFixed(value >= 10000 ? 1 : 2) + 's';
  };

  /** 耗时单元格：超过 5 秒标红，慢语句在列表里一眼可见。 */
  window.durationCell = function (ms) {
    var value = Number(ms);
    var text = window.fmtDuration(ms);
    return value >= 5000 ? '<span class="dur-slow" title="慢语句（≥5 秒）">' + text + '</span>' : text;
  };

  /** 状态徽标（带圆点）。console / admin 共用，避免两处样式漂移。 */
  window.statusBadge = function (status) {
    var cls = 'warn';
    var label = '已阻断';
    if (status === 'SUCCESS') { cls = 'ok'; label = '成功'; }
    else if (status === 'FAILED') { cls = 'fail'; label = '失败'; }
    else if (status === 'RUNNING') { cls = 'muted'; label = '执行中'; }
    return '<span class="badge dot ' + cls + '">' + label + '</span>';
  };

  /** 语句类型标签：多语句用逗号分隔，逐个着色。 */
  window.typeTag = function (types) {
    var text = String(types === null || types === undefined ? '' : types);
    if (!text) return '<span class="type-tag t-other">-</span>';
    return text.split(',').map(function (raw) {
      var t = raw.trim().toUpperCase();
      var cls = t === 'SELECT' ? 't-select' : (t === 'INSERT' ? 't-insert'
        : (t === 'UPDATE' ? 't-update' : (t === 'DELETE' ? 't-delete' : 't-other')));
      return '<span class="type-tag ' + cls + '">' + window.escapeHtml(t || '-') + '</span>';
    }).join(' ');
  };

  /** 表格加载态：避免筛选后先闪一帧「暂无记录」。 */
  window.loadingRow = function (colspan, text) {
    return '<tr class="loading-row"><td colspan="' + colspan + '">' +
      '<span class="spinner"></span>' + window.escapeHtml(text || '加载中…') + '</td></tr>';
  };

  /** 空态：带一个占位图标。 */
  window.emptyRow = function (colspan, text) {
    return '<tr class="empty-row"><td colspan="' + colspan + '">' +
      '<svg class="empty-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" ' +
      'stroke-linecap="round"><path d="M4 6h16M4 12h16M4 18h10"/></svg>' +
      window.escapeHtml(text || '暂无记录') + '</td></tr>';
  };

  window.toast = function (message, type) {
    var old = document.querySelector('.toast');
    if (old) old.remove();
    var el = document.createElement('div');
    el.className = 'toast ' + (type || 'ok');
    el.textContent = message;
    document.body.appendChild(el);
    setTimeout(function () { el.remove(); }, 3500);
  };

  window.showConfirm = function (title, contentHtml, okText, opts) {
    opts = opts || {};
    return new Promise(function (resolve) {
      var mask = document.createElement('div');
      mask.className = 'modal-mask';
      mask.innerHTML = '<div class="modal' + (opts.wide ? ' wide' : '') + '">' +
        '<h2>' + window.escapeHtml(title) + '</h2>' +
        '<div>' + contentHtml + '</div>' +
        '<div class="actions">' +
        (opts.hideCancel ? '' : '<button type="button" data-act="cancel">取消</button>') +
        '<button type="button" class="primary" data-act="ok">' + window.escapeHtml(okText || '确认') + '</button></div>' +
        '</div>';
      document.body.appendChild(mask);
      function done(value) { mask.remove(); resolve(value); }
      var cancel = mask.querySelector('[data-act="cancel"]');
      if (cancel) {
        cancel.addEventListener('click', function () { done(false); });
      }
      mask.querySelector('[data-act="ok"]').addEventListener('click', function () { done(true); });
      mask.addEventListener('click', function (e) { if (e.target === mask) done(false); });
    });
  };

  /** 复制到剪贴板：内网走 http（非安全上下文），navigator.clipboard 不可用，必须保留 execCommand 兜底。 */
  window.copyText = function (text) {
    return new Promise(function (resolve) {
      function fallback() {
        var ta = document.createElement('textarea');
        ta.value = text;
        ta.setAttribute('readonly', 'readonly');
        ta.style.position = 'fixed';
        ta.style.top = '-1000px';
        ta.style.opacity = '0';
        document.body.appendChild(ta);
        ta.select();
        var ok = false;
        try { ok = document.execCommand('copy'); } catch (e) { ok = false; }
        ta.remove();
        resolve(ok);
      }
      if (navigator.clipboard && window.isSecureContext) {
        navigator.clipboard.writeText(text).then(function () { resolve(true); }, fallback);
      } else {
        fallback();
      }
    });
  };

  /** 语法高亮（sqlformat.js 未加载时退化为纯转义文本）。 */
  window.highlightSql = function (sql) {
    var text = String(sql === null || sql === undefined ? '' : sql);
    if (window.SqlFormat && typeof window.SqlFormat.highlight === 'function') {
      return window.SqlFormat.highlight(text);
    }
    return window.escapeHtml(text);
  };

  /** 审计表格里的 SQL 单元格：最多显示三行，全文在 title 与详情弹窗里。 */
  window.sqlCell = function (sql) {
    var text = String(sql === null || sql === undefined ? '' : sql);
    // title 太长在部分浏览器里会卡顿，截到 800 字符足够判断语句内容
    var tip = text.length > 800 ? text.substring(0, 800) + '…' : text;
    // 单元格只显示三行，高亮前 1500 字符足够，避免长 SQL 产生上万个 span
    var shown = text.length > 1500 ? text.substring(0, 1500) + '…' : text;
    return '<td class="sql-cell"><div class="sql-preview" title="' + window.escapeHtml(tip) + '">' +
      window.highlightSql(shown) + '</div></td>';
  };

  /**
   * 执行详情弹窗内容：元信息 + 完整 SQL（自滚动、可复制、带语法高亮）+ 错误信息。
   * @param row   /api/logs/{id} 返回的记录
   * @param opts  { metaHtml, statusHtml }
   */
  window.renderLogDetail = function (row, opts) {
    opts = opts || {};
    var sql = String(row.sql_text === null || row.sql_text === undefined ? '' : row.sql_text);
    var domId = 'sqlDetail_' + String(row.log_id || 'x') + '_' + new Date().getTime();
    var lines = sql.split('\n').length;
    return '<p class="small muted">' + (opts.metaHtml || '') + (opts.statusHtml || '') + '</p>' +
      '<div class="sql-head"><span class="small muted">完整 SQL · ' + sql.length + ' 字符 · ' + lines + ' 行</span>' +
      '<span class="spacer"></span>' +
      '<button type="button" class="subtle" data-copy-target="' + domId + '">复制 SQL</button></div>' +
      '<pre class="sql-block" id="' + domId + '">' + window.highlightSql(sql) + '</pre>' +
      (row.error_message
        ? '<div class="notice error">' + window.escapeHtml(row.error_message) + '</div>'
        : '');
  };

  // ---------------------------------------------------------------- 导出 CSV
  // 列顺序与服务端 exportCsv 保持一致，演示模式（无后端）下由前端拼装
  var CSV_COLUMNS = [
    { key: 'log_id', label: '记录ID', numeric: true },
    { key: 'username', label: '用户' },
    { key: 'db_name', label: '数据库' },
    { key: 'sql_types', label: '语句类型' },
    { key: 'exec_status', label: '状态' },
    { key: 'affected_rows', label: '影响行数', numeric: true },
    { key: 'duration_ms', label: '耗时(ms)', numeric: true },
    { key: 'client_ip', label: '来源IP' },
    { key: 'request_id', label: '请求号' },
    { key: 'started_at', label: '开始时间' },
    { key: 'finished_at', label: '结束时间' },
    { key: 'error_message', label: '错误信息' },
    { key: 'sql_text', label: 'SQL', fallback: 'sql_preview' }
  ];

  function isFormulaLike(v) {
    if (!v) return false;
    if (v.charAt(0) === '\t' || v.charAt(0) === '\r') return true;
    return /^[=+\-@]/.test(v.replace(/^[\s\u3000]+/, ''));
  }

  function csvCell(raw, numeric) {
    var v = raw === null || raw === undefined ? '' : String(raw);
    if (!numeric && isFormulaLike(v)) v = "'" + v;
    return '"' + v.replace(/"/g, '""') + '"';
  }

  function buildCsv(rows) {
    var lines = [CSV_COLUMNS.map(function (c) { return csvCell(c.label, false); }).join(',')];
    rows.forEach(function (row) {
      lines.push(CSV_COLUMNS.map(function (c) {
        var value = row[c.key];
        if ((value === null || value === undefined) && c.fallback) value = row[c.fallback];
        return csvCell(value, !!c.numeric);
      }).join(','));
    });
    return '\uFEFF' + lines.join('\r\n') + '\r\n';
  }

  function triggerDownload(href, filename) {
    var a = document.createElement('a');
    a.href = href;
    if (filename) a.setAttribute('download', filename);
    document.body.appendChild(a);
    a.click();
    a.remove();
  }

  /**
   * 导出执行记录为 CSV。
   * @param opts { url, query, demoPath, filename }
   *   真实环境：直接让浏览器下载后端生成的附件（筛选条件与列表一致）；
   *   演示模式：没有后端，前端分页拉取后本地拼 CSV。
   */
  window.exportLogsCsv = function (opts) {
    opts = opts || {};
    var query = opts.query || '';
    if (!window.DEMO_MODE) {
      triggerDownload(opts.url + (query ? '?' + query : ''), '');
      window.toast('正在生成 CSV，浏览器将开始下载', 'ok');
      return;
    }
    (async function () {
      try {
        var rows = [];
        var page = 1;
        var size = 100;
        var path = opts.demoPath || '/api/logs';
        while (rows.length < 5000) {
          var data = await API.get(path + (query ? '?' + query + '&' : '?') +
            'page=' + page + '&size=' + size);
          var batch = (data && data.rows) || [];
          rows = rows.concat(batch);
          if (batch.length < size) break;
          page++;
        }
        if (!rows.length) { window.toast('当前筛选条件下没有可导出的记录', 'error'); return; }
        var blob = new Blob([buildCsv(rows)], { type: 'text/csv;charset=utf-8' });
        var href = URL.createObjectURL(blob);
        triggerDownload(href, opts.filename || 'exec-logs-demo.csv');
        setTimeout(function () { URL.revokeObjectURL(href); }, 2000);
        window.toast('已导出 ' + rows.length + ' 条记录', 'ok');
      } catch (e) {
        window.toast(e.message || '导出失败', 'error');
      }
    })();
  };

  // 详情弹窗里的「复制 SQL」按钮：事件委托，避免每次渲染重复绑定
  if (document.addEventListener) {
    document.addEventListener('click', function (e) {
      var btn = e.target && e.target.closest ? e.target.closest('[data-copy-target]') : null;
      if (!btn) return;
      var src = document.getElementById(btn.getAttribute('data-copy-target'));
      if (!src) return;
      window.copyText(src.textContent).then(function (ok) {
        window.toast(ok ? 'SQL 已复制到剪贴板' : '复制失败，请手动选中后复制', ok ? 'ok' : 'error');
      });
    });
  }

  window.loadMe = async function () {
    try {
      return await API.get('/api/auth/me');
    } catch (e) {
      return null;
    }
  };

  /**
   * 修改当前用户密码：弹出表单，校验两次输入一致与基本强度，
   * 成功后会话已由服务端失效，前端清 cookie 并跳转登录页。
   */
  window.showChangePassword = async function () {
    var mask = document.createElement('div');
    mask.className = 'modal-mask';
    mask.innerHTML = '<div class="modal">' +
      '<h2>修改密码</h2>' +
      '<div class="form-grid">' +
      '<label>原密码<input type="password" data-field="old" autocomplete="current-password" maxlength="128"></label>' +
      '<label>新密码<input type="password" data-field="new" autocomplete="new-password" maxlength="128"></label>' +
      '<label>确认新密码<input type="password" data-field="confirm" autocomplete="new-password" maxlength="128"></label>' +
      '</div>' +
      '<p class="hint">密码 10-128 位，须同时包含字母和数字。修改后需要重新登录。</p>' +
      '<div class="actions"><button type="button" data-act="cancel">取消</button>' +
      '<button type="button" class="primary" data-act="ok">确认修改</button></div>' +
      '</div>';
    document.body.appendChild(mask);
    var oldEl = mask.querySelector('[data-field="old"]');
    oldEl.focus();

    return new Promise(function (resolve) {
      function done(value) { mask.remove(); resolve(value); }
      mask.querySelector('[data-act="cancel"]').addEventListener('click', function () { done(false); });
      mask.querySelector('[data-act="ok"]').addEventListener('click', async function () {
        var oldPwd = oldEl.value;
        var newPwd = mask.querySelector('[data-field="new"]').value;
        var confirmPwd = mask.querySelector('[data-field="confirm"]').value;
        if (!oldPwd) { window.toast('请输入原密码', 'error'); return; }
        if (newPwd !== confirmPwd) { window.toast('两次输入的新密码不一致', 'error'); return; }
        if (newPwd.length < 10 || newPwd.length > 128 || !/[A-Za-z]/.test(newPwd) || !/\d/.test(newPwd)) {
          window.toast('新密码需 10-128 位且同时包含字母和数字', 'error'); return;
        }
        try {
          await API.post('/api/auth/change-password', { oldPassword: oldPwd, newPassword: newPwd });
          done(true);
          window.toast('密码已修改，请使用新密码重新登录', 'ok');
          setTimeout(function () { window.location.href = window.appPath('index.html'); }, 800);
        } catch (e) {
          window.toast(e.message || '修改失败', 'error');
        }
      });
      mask.addEventListener('click', function (e) { if (e.target === mask) done(false); });
      document.addEventListener('keydown', function onKey(e) {
        if (!mask.parentNode) { document.removeEventListener('keydown', onKey); return; }
        if (e.key === 'Escape') done(false);
      });
    });
  };

  window.logout = async function () {
    try { await API.post('/api/auth/logout'); } catch (e) { /* ignore */ }
    window.location.href = window.appPath('index.html');
  };
})();
