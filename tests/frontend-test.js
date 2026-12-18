/*
 * 前端离线测试：不依赖 npm、浏览器或数据库。
 * 运行：node tests/frontend-test.js
 */
'use strict';

const fs = require('fs');
const path = require('path');
const vm = require('vm');

const JS_DIR = path.join(__dirname, '..', 'webroot', 'js');
let failed = 0;
let passed = 0;

function check(name, ok, detail) {
  if (ok) { passed++; console.log('[PASS] ' + name); }
  else { failed++; console.log('[FAIL] ' + name + (detail ? ' → ' + detail : '')); }
}

function loadScript(file, sandbox) {
  vm.createContext(sandbox);
  vm.runInContext(fs.readFileSync(path.join(JS_DIR, file), 'utf8'), sandbox, { filename: file });
}

function makeSandbox() {
  const added = [];
  const sandbox = {
    console,
    setTimeout,
    clearTimeout,
    document: {
      body: { classList: { add(c) { added.push(c); }, remove() {}, toggle() {} }, appendChild() {} },
      querySelector() { return null; },
      createElement() { return { className: '', textContent: '', remove() {} }; }
    },
    location: { protocol: 'file:', href: '' }
  };
  sandbox.window = sandbox;
  sandbox.__added = added;
  return sandbox;
}

async function main() {
  console.log('=== 1. 前端 SQL 预检规则 ===');
  const guardBox = {};
  loadScript('sqlguard-client.js', guardBox);
  const guard = guardBox.SqlGuardClient;
  check('预检模块导出', !!guard && typeof guard.analyze === 'function');

  const allowed = [
    "UPDATE demo_order SET status='CLOSED' WHERE order_no='SO001'",
    "INSERT INTO demo_order (id, status) VALUES (1, 'NEW')",
    "UPDATE t SET note='; DROP TABLE users' WHERE id=1",
    "UPDATE t SET a=1 WHERE id=1;\nDELETE FROM t WHERE id=2;",
    "UPDATE t SET note=q'[WHERE ; DELETE]' WHERE id=1",
    "DELETE FROM t WHERE id <> 5 AND flag = 'Y'"
  ];
  allowed.forEach(function (sql, i) {
    const r = guard.analyze(sql);
    check('允许 ' + (i + 1) + ': ' + sql.substring(0, 46), r.ok, r.reasons.join('；'));
  });

  const blocked = [
    ["DELETE FROM demo_order", '缺少 WHERE'],
    ["UPDATE t SET a=1 -- WHERE id=1", '注释伪 WHERE'],
    ["UPDATE t SET a=1 /* WHERE id=1 */", '块注释伪 WHERE'],
    ["DELETE FROM t WHERE 1=1", '数字恒真'],
    ["DELETE FROM t WHERE 'a'='a'", '字符串恒真'],
    ["DROP TABLE t", 'DROP'],
    ["UPDATE t SET a=1 WHERE id=1; DELETE FROM t", '第二条缺 WHERE'],
    ["UPDATE t SET a=1 WHERE id=1; INSERT INTO t VALUES (1)", 'INSERT 允许（不应阻断）'],
    ['   ', '空输入']
  ];
  blocked.forEach(function (entry, i) {
    const r = guard.analyze(entry[0]);
    if (entry[1].indexOf('不应阻断') >= 0) check('允许 ' + entry[1], r.ok, r.reasons.join('；'));
    else check('阻断 ' + entry[1], !r.ok, r.reasons.join('；'));
  });

  const many = new Array(25).fill('DELETE FROM t WHERE id=1;').join('\n');
  check('超过 20 条语句阻断', !guard.analyze(many).ok);
  check('超过 8000 字符阻断', !guard.analyze('INSERT INTO t VALUES (' + '1'.repeat(8100) + ')').ok);
  check('字符串中的分号不拆分', guard.analyze("UPDATE t SET a='a;b' WHERE id=1").statements.length === 1);
  check('q 引号内伪 WHERE 被遮蔽', guard.analyze("DELETE FROM t WHERE note = q'[WHERE]'").ok);
  check('语句类型解析为大写', guard.analyze('update t set a=1 where id=1').statements[0].type === 'UPDATE');
  check('阻断恒真不等条件', !guard.analyze('DELETE FROM t WHERE 1<>2').ok);
  // 恒真只应检查 WHERE 条件本身；SET / VALUES 里的字面量是待写入的数据
  check('SET 中 1=1 字面量不误伤', guard.analyze("UPDATE t SET note='1=1' WHERE id=1").ok);
  check('SET 中字符串相等不误伤', guard.analyze("UPDATE t SET note='a'='a' WHERE id=1").ok);
  check('WHERE 中字符串值 1=1 不误伤', guard.analyze("DELETE FROM t WHERE note='1=1' AND id=5").ok);
  check('q 引号内 1=1 不误伤', guard.analyze("DELETE FROM t WHERE note=q'[1=1]' AND id=5").ok);
  check('WHERE 真恒真仍阻断', !guard.analyze('UPDATE t SET a=1 WHERE 1=1').ok);
  check('WHERE 真字符串恒真仍阻断', !guard.analyze("DELETE FROM t WHERE 'a'='a'").ok);

  console.log('\n=== 2. XSS 转义 ===');
  const sandbox = makeSandbox();
  loadScript('sqlguard-client.js', sandbox);
  loadScript('common.js', sandbox);
  check('escapeHtml 转义尖括号与引号',
    sandbox.escapeHtml('<script>alert("x")</script>') ===
    '&lt;script&gt;alert(&quot;x&quot;)&lt;/script&gt;');
  check('escapeHtml 处理空值', sandbox.escapeHtml(null) === '');
  check('演示模式标记已启用', sandbox.__added.indexOf('demo-mode') >= 0);

  console.log('\n=== 3. 演示 API（仅 file:// 生效） ===');
  const API = sandbox.API;
  const me = await API.get('/api/auth/me');
  check('登录用户信息', me.role === 'ADMIN' && me.displayName === '系统管理员');
  const dbs = await API.get('/api/databases');
  check('数据库列表', dbs.items.length === 2 && dbs.default === 'ORCL');
  const logs = await API.get('/api/logs?db=ORCL&page=1&size=10');
  check('按库筛选执行记录', logs.total === 2 && logs.rows.length === 2, JSON.stringify(logs.total));
  const blockedRow = await API.get('/api/logs/1006');
  check('审计详情含阻断原因', /WHERE/.test(blockedRow.error_message));
  const stats = await API.get('/api/admin/stats');
  check('统计按库聚合', stats.byDatabase.items.length === 2 && stats.success === 2,
    JSON.stringify(stats.byDatabase));
  check('统计含维度与时间窗', stats.range === 'week' && !!stats.from && !!stats.to, stats.range);
  check('统计含趋势与类型分布', Array.isArray(stats.trend) && stats.byType.length === 4);
  const yearStats = await API.get('/api/admin/stats?range=year');
  check('统计支持本年维度', yearStats.range === 'year' && yearStats.bucket === 'month', yearStats.bucket);
  const customStats = await API.get('/api/admin/stats?range=custom&from=2026-01-01&to=2026-12-31');
  check('统计支持自定义维度', customStats.range === 'custom', customStats.range);
  const dbsLimit = await API.get('/api/databases');
  check('数据库列表下发行数阈值', dbsLimit.maxWriteRows === 50, String(dbsLimit.maxWriteRows));
  const archivePage = await API.get('/api/admin/archive/logs?page=1&size=10');
  check('演示归档列表可查', archivePage.total === 2 && archivePage.rows.length === 2,
    String(archivePage.total));
  const archiveById = await API.get('/api/admin/archive/logs?logId=990');
  check('演示归档支持按 ID 筛选', archiveById.total === 1, String(archiveById.total));
  const archiveDetail = await API.get('/api/logs/990');
  check('演示归档详情回退并带标记',
    archiveDetail.archived === true && !!archiveDetail.sql_text && !!archiveDetail.archived_at,
    String(archiveDetail.archived));

  const before = await API.get('/api/admin/users?page=1&size=10');
  await API.post('/api/admin/users', { username: 'wangwu', displayName: '王五', password: 'Abcd123456', role: 'USER' });
  const after = await API.get('/api/admin/users?page=1&size=10');
  check('创建用户生效', after.total === before.total + 1);
  await API.put('/api/admin/users/wangwu', { enabled: false });
  const user = (await API.get('/api/admin/users?page=1&size=10')).rows.filter(function (u) { return u.username === 'wangwu'; })[0];
  check('禁用用户生效', user && user.is_enabled === 'N');

  let rejected = false;
  try { await API.post('/api/execute', { sql: 'DELETE FROM demo_order', db: 'ORCL' }); }
  catch (e) { rejected = /WHERE/.test(e.message); }
  check('执行接口阻断无 WHERE', rejected);
  const executed = await API.post('/api/execute', {
    sql: "UPDATE demo_order SET status='X' WHERE id=1", db: 'HRPROD'
  });
  check('执行接口返回请求号与库名', /^DEMO-/.test(executed.requestId) && executed.database === 'HRPROD');
  const newest = await API.get('/api/logs?page=1&size=10');
  check('执行后审计新增记录', newest.rows[0].db_name === 'HRPROD' && newest.rows[0].exec_status === 'SUCCESS');

  console.log('\n=== 4. 内置静态预览模式 ===');
  const preview = makeSandbox();
  preview.location = { protocol: 'http:', hostname: '127.0.0.1',
    pathname: '/static-html/abc123/console.html', href: '' };
  loadScript('sqlguard-client.js', preview);
  loadScript('common.js', preview);
  check('静态预览启用演示标记', preview.__added.indexOf('demo-mode') >= 0);
  const previewDbs = await preview.API.get('/api/databases');
  check('静态预览返回演示数据库', previewDbs.items.length === 2);
  check('静态预览使用相对跳转', preview.appPath('console.html') === 'console.html');

  console.log('\n=== 5. 生产模式安全 ===');
  const prod = {
    console, setTimeout, clearTimeout,
    document: { body: { classList: { add() {}, remove() {} } }, querySelector() { return null; } },
    location: { protocol: 'http:', href: '' },
    fetch() { return Promise.resolve({ status: 200, ok: true, text: () => Promise.resolve('{}') }); }
  };
  prod.window = prod;
  loadScript('sqlguard-client.js', prod);
  loadScript('common.js', prod);
  check('HTTP 模式不注入演示数据', prod.appPath('console.html') === '/console.html');
  const prodData = await prod.API.get('/api/auth/me');
  check('HTTP 模式走真实 fetch', prodData && typeof prodData === 'object');

  function sandboxWith(body) {
    const box = {
      console, setTimeout, clearTimeout,
      document: { body: { classList: { add() {}, remove() {} } }, querySelector() { return null; } },
      location: { protocol: 'http:', href: '' },
      fetch() { return Promise.resolve({ status: 200, ok: true, text: () => Promise.resolve(body) }); }
    };
    box.window = box;
    loadScript('sqlguard-client.js', box);
    loadScript('common.js', box);
    return box;
  }

  // 回归：服务端曾把分页对象序列化成字符串，前端拿到后 rows 为 undefined，静默显示「暂无记录」
  const broken = sandboxWith('"com.intra.sqlconsole.platform.db.Db$Page@1a2b3c"');
  let formatError = '';
  try { await broken.API.get('/api/logs?page=1&size=10'); } catch (e) { formatError = e.message; }
  check('非对象响应不再静默（提示格式异常）', /格式异常/.test(formatError), formatError);

  const paged = sandboxWith('{"total":1,"rows":[{"log_id":7,"exec_status":"SUCCESS"}]}');
  const pagedData = await paged.API.get('/api/logs?page=1&size=10');
  check('分页响应可读取 total/rows', pagedData.total === 1
    && Array.isArray(pagedData.rows) && pagedData.rows[0].log_id === 7);

  console.log('\n=== 6. SQL 格式化与高亮 ===');
  const fmtBox = {};
  fmtBox.window = fmtBox;
  loadScript('sqlformat.js', fmtBox);
  const F = fmtBox.SqlFormat;
  check('格式化模块导出', !!F && typeof F.format === 'function' && typeof F.highlight === 'function');

  const fmtCases = [
    "update demo_order set status='CLOSED' where order_no='SO001' and status<>'CLOSED';",
    "INSERT INTO t (id, name) VALUES (1, 'a;b')",
    "UPDATE t SET note='; DROP TABLE users' WHERE id=1 -- 尾注释",
    "DELETE FROM t WHERE note = q'[WHERE ; DELETE]' AND id <> 5",
    "/* 块注释 */ UPDATE t SET a=1 WHERE id=1; DELETE FROM t WHERE id=2;",
    "SELECT a, b FROM t WHERE c IN (1,2,3) ORDER BY a DESC"
  ];
  let fmtBroken = 0;
  fmtCases.forEach(function (sql, i) {
    const r = F.format(sql);
    const before = guard.analyze(sql);
    const after = guard.analyze(r.text);
    const same = !r.changed || (after.ok === before.ok && after.statements.length === before.statements.length);
    if (!same) fmtBroken++;
    check('格式化不改变预检结论 ' + (i + 1), same,
      before.ok + '/' + before.statements.length + ' -> ' + after.ok + '/' + after.statements.length);
  });
  check('格式化未破坏任何语句', fmtBroken === 0, String(fmtBroken));

  const fmtOnce = F.format("update t set a=1 where id=1");
  const fmtTwice = F.format(fmtOnce.text);
  check('格式化幂等', fmtTwice.text === fmtOnce.text, fmtTwice.text);

  const withComment = F.format("UPDATE t SET a=1 WHERE id=1 -- 注释\n; DELETE FROM t WHERE id=2");
  check('行注释后强制换行', /-- 注释\r?\n/.test(withComment.text), withComment.text);

  const sigBefore = F.tokenize("select a from t where b='x'").filter(function (t) { return t.t !== 'ws'; })
    .map(function (t) { return t.v; }).join('|');
  const sigAfter = F.tokenize(F.format("select a from t where b='x'").text)
    .filter(function (t) { return t.t !== 'ws'; })
    .map(function (t) { return t.t === 'kw' || t.t === 'fn' ? t.v.toUpperCase() : t.v; }).join('|');
  check('格式化只改空白与关键字大小写',
    sigBefore.toUpperCase() === sigAfter.toUpperCase(), sigBefore + ' vs ' + sigAfter);

  check('高亮转义 HTML', /&lt;/.test(F.highlight("SELECT '<script>' FROM t")));
  check('高亮标记关键字与字符串',
    /tok-kw">SELECT/.test(F.highlight('SELECT 1')) && /tok-str/.test(F.highlight("SELECT 'a'")));
  check('高亮不吞掉分号', F.highlight("SELECT ';' FROM t").indexOf('tok-str') > 0);
  check('空输入不报错', F.format('').changed === false && F.format(null).text === '');

  console.log('\n=== 7. 展示工具 ===');
  const uiBox = makeSandbox();
  loadScript('sqlguard-client.js', uiBox);
  loadScript('common.js', uiBox);
  check('耗时格式化：毫秒', uiBox.fmtDuration(18) === '18ms', uiBox.fmtDuration(18));
  check('耗时格式化：秒', uiBox.fmtDuration(35012) === '35.0s', uiBox.fmtDuration(35012));
  check('慢语句标红', /dur-slow/.test(uiBox.durationCell(35012)) && !/dur-slow/.test(uiBox.durationCell(18)));
  check('状态徽标带圆点', /badge dot ok/.test(uiBox.statusBadge('SUCCESS')));
  check('类型标签按类型着色',
    /t-select/.test(uiBox.typeTag('SELECT')) && /t-delete/.test(uiBox.typeTag('DELETE')) &&
    /t-insert/.test(uiBox.typeTag('INSERT, UPDATE')));
  check('加载态与空态可渲染',
    /loading-row/.test(uiBox.loadingRow(9)) && /empty-row/.test(uiBox.emptyRow(9)));
  check('未加载格式化模块时退化为转义',
    uiBox.highlightSql('<b>') === '&lt;b&gt;', uiBox.highlightSql('<b>'));

  check('提供修改密码弹窗函数', typeof uiBox.showChangePassword === 'function');
  const consoleHtml = fs.readFileSync(path.join(__dirname, '..', 'webroot', 'console.html'), 'utf8');
  const adminHtml = fs.readFileSync(path.join(__dirname, '..', 'webroot', 'admin.html'), 'utf8');
  check('执行台有修改密码按钮', consoleHtml.includes('id="changePwdBtn"'));
  check('管理后台有修改密码按钮', adminHtml.includes('id="changePwdBtn"'));
  check('console.js 绑定修改密码按钮',
    fs.readFileSync(path.join(JS_DIR, 'console.js'), 'utf8').includes("'changePwdBtn'"));
  check('admin.js 绑定修改密码按钮',
    fs.readFileSync(path.join(JS_DIR, 'admin.js'), 'utf8').includes("'changePwdBtn'"));

  console.log('\n结果：' + passed + ' 通过，' + failed + ' 失败');
  if (failed) process.exit(1);
}

main().catch(function (e) {
  console.error(e);
  process.exit(1);
});
