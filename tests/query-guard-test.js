/*
 * SELECT 查询规则测试（纯 Node，不依赖浏览器/数据库）。
 * 前端预检 sqlguard-client.js 与服务端 SqlGuard 规则同构，这里覆盖查询放行与危险查询阻断。
 * 运行：node tests/query-guard-test.js
 */
'use strict';

const path = require('path');
const guard = require(path.join(__dirname, '..', 'webroot', 'js', 'sqlguard-client.js'));

let passed = 0;
let failed = 0;

function check(name, ok, detail) {
  if (ok) { passed++; console.log('[PASS] ' + name); }
  else { failed++; console.log('[FAIL] ' + name + (detail ? ' → ' + detail : '')); }
}

const queries = [
  'SELECT * FROM demo_order',
  "select order_no, status from demo_order where status = 'OPEN'",
  'SELECT COUNT(*) FROM demo_order',
  'SELECT a.id, b.name FROM a JOIN b ON a.id = b.id ORDER BY a.id DESC',
  'SELECT * FROM demo_order WHERE 1=1',
  'SELECT * FROM demo_order WHERE ROWNUM <= 50'
];

queries.forEach(function (sql) {
  const r = guard.analyze(sql);
  check('允许查询: ' + sql.substring(0, 48), r.ok && r.isQuery, r.reasons.join('；'));
});

const blocked = [
  ['SELECT * FROM demo_order FOR UPDATE', /FOR UPDATE/],
  ['SELECT * FROM demo_order FOR\n  UPDATE NOWAIT', /FOR UPDATE/],
  ['SELECT * INTO v FROM demo_order', /INTO/],
  ['SELECT * FROM demo_order; DELETE FROM demo_order WHERE id = 1', /不能混/],
  ['DROP TABLE demo_order', /不被允许/],
  ['DELETE FROM demo_order', /WHERE/]
];

blocked.forEach(function (entry) {
  const r = guard.analyze(entry[0]);
  check('阻断: ' + entry[0].replace(/\s+/g, ' ').substring(0, 48),
    !r.ok && entry[1].test(r.reasons.join('；')), r.reasons.join('；'));
});

check('写语句的恒真条件仍阻断', !guard.analyze('DELETE FROM t WHERE 1=1').ok);
check('SELECT 的 1=1 不误伤', guard.analyze('SELECT * FROM t WHERE 1=1').ok);
check('补录语句仍可执行', guard.analyze("UPDATE t SET a = 1 WHERE id = 2").ok);

console.log('\n结果：' + passed + ' 通过，' + failed + ' 失败');
if (failed > 0) process.exit(1);
