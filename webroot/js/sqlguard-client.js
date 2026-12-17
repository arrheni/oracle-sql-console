/*
 * 前端 SQL 预检规则（与后端 SqlGuard 保持同构）
 * 浏览器：window.SqlGuardClient.analyze(sql)
 * Node 测试：require('./webroot/js/sqlguard-client.js').analyze(sql)
 * 注意：前端预检只用于即时反馈，服务端始终执行独立校验。
 */
(function (root) {
  'use strict';

  var MAX_CHARS = 8000;
  var MAX_STATEMENTS = 20;
  var ALLOWED = ['SELECT', 'INSERT', 'UPDATE', 'DELETE'];

  function maskSql(sql) {
    var src = sql.split('');
    var out = src.slice();
    var i = 0;
    while (i < src.length) {
      var c = src[i];
      if (c === '-' && src[i + 1] === '-') {
        while (i < src.length && src[i] !== '\n' && src[i] !== '\r') { out[i] = ' '; i++; }
        continue;
      }
      if (c === '/' && src[i + 1] === '*') {
        out[i] = ' '; out[i + 1] = ' '; i += 2;
        while (i < src.length) {
          if (src[i] === '*' && src[i + 1] === '/') { out[i] = ' '; out[i + 1] = ' '; i += 2; break; }
          out[i] = ' '; i++;
        }
        continue;
      }
      if (c === "'") {
        if (i >= 1 && (src[i - 1] === 'q' || src[i - 1] === 'Q') && i + 1 < src.length) {
          var open = src[i + 1];
          var close = open === '[' ? ']' : open === '{' ? '}' : open === '(' ? ')' : open === '<' ? '>' : open;
          out[i] = ' '; out[i + 1] = ' '; i += 2;
          while (i < src.length) {
            if (src[i] === close && src[i + 1] === "'") { out[i] = ' '; out[i + 1] = ' '; i += 2; break; }
            out[i] = ' '; i++;
          }
          continue;
        }
        out[i] = ' '; i++;
        while (i < src.length) {
          if (src[i] === "'") {
            if (src[i + 1] === "'") { out[i] = ' '; out[i + 1] = ' '; i += 2; continue; }
            out[i] = ' '; i++; break;
          }
          out[i] = ' '; i++;
        }
        continue;
      }
      i++;
    }
    return out.join('');
  }

  // 恒真只检查 WHERE 条件本身：SET / VALUES 里的 '1=1' / 'a'='a' 是数据不是条件。
  // 掩码与原文逐字符对应，用掩码版定位 WHERE 起点，再分别截取两版的 WHERE 片段。
  // structural 省略时自动掩码，保证单参数调用（含测试）行为一致。
  function isTautology(sql, structural) {
    if (structural === undefined) structural = maskSql(sql);
    var w = /\bWHERE\b/i.exec(structural);
    if (!w) return false;
    var from = w.index + w[0].length;
    var whereMasked = structural.substring(from);
    var whereRaw = sql.substring(Math.min(from, sql.length));
    var m;
    var reNum = /\b(\d+)\s*=\s*(\d+)\b/g;
    while ((m = reNum.exec(whereMasked)) !== null) { if (m[1] === m[2]) return true; }
    var reNe = /\b(\d+)\s*(!=|<>)\s*(\d+)\b/g;
    while ((m = reNe.exec(whereMasked)) !== null) { if (m[1] !== m[3]) return true; }
    var reStr = /'([^']*)'\s*=\s*'([^']*)'/g;
    while ((m = reStr.exec(whereRaw)) !== null) { if (m[1].toUpperCase() === m[2].toUpperCase()) return true; }
    return false;
  }

  function analyze(sql) {
    var reasons = [];
    var statements = [];
    var text = (sql || '').trim();
    if (!text) {
      return { ok: false, reasons: ['尚未输入 SQL'], statements: statements };
    }
    if (text.length > MAX_CHARS) {
      reasons.push('SQL 长度超过 ' + MAX_CHARS + ' 字符');
    }
    var masked = maskSql(text);
    var start = 0;
    for (var i = 0; i <= masked.length; i++) {
      if (i === masked.length || masked[i] === ';') {
        var structural = masked.substring(start, i).trim();
        var original = text.substring(start, i).trim();
        if (structural) {
          var type = structural.split(/\s+/)[0].toUpperCase();
          var hasWhere = /\bWHERE\b/i.test(structural);
          var isQuery = type === 'SELECT';
          var isWrite = type === 'UPDATE' || type === 'DELETE';
          // 恒真条件只对写语句有意义：SELECT ... WHERE 1=1 不改变任何数据，不应阻断
          var tautology = isWrite && hasWhere && isTautology(original, structural);
          if (ALLOWED.indexOf(type) < 0) {
            reasons.push('语句类型不被允许：' + type + '（仅允许 SELECT / INSERT / UPDATE / DELETE）');
          }
          if (isQuery && /\bFOR\s+UPDATE\b/i.test(structural)) {
            reasons.push('SELECT ... FOR UPDATE 会给数据行加锁，已被前端阻断');
          }
          if (isQuery && /\bINTO\b/i.test(structural)) {
            reasons.push('不支持 SELECT INTO（仅 PL/SQL 赋值可用），已被前端阻断');
          }
          if ((type === 'UPDATE' || type === 'DELETE') && !hasWhere) {
            reasons.push(type + ' 缺少 WHERE 条件，已被前端阻断');
          }
          if (tautology) {
            reasons.push('检测到恒真条件（如 1=1），已被前端阻断');
          }
          statements.push({
            text: original, type: type, hasWhere: hasWhere, tautology: tautology,
            query: isQuery,
            ok: ALLOWED.indexOf(type) >= 0 &&
              !(type === 'UPDATE' || type === 'DELETE' ? !hasWhere : false) &&
              !(isQuery && /\bFOR\s+UPDATE\b/i.test(structural)) &&
              !(isQuery && /\bINTO\b/i.test(structural)) &&
              !tautology
          });
        }
        start = i + 1;
      }
    }
    if (!statements.length) reasons.push('未识别出可执行语句');
    if (statements.length > MAX_STATEMENTS) reasons.push('一次最多执行 ' + MAX_STATEMENTS + ' 条语句');
    var hasQuery = false, hasWrite = false;
    statements.forEach(function (s) { if (s.query) hasQuery = true; else hasWrite = true; });
    if (hasQuery && hasWrite) reasons.push('查询与补录语句不能混在一次执行中，请拆开提交');
    return { ok: reasons.length === 0, reasons: reasons, statements: statements,
      isQuery: statements.length === 1 && statements[0].query };
  }

  var api = { analyze: analyze, maskSql: maskSql, isTautology: isTautology,
    MAX_CHARS: MAX_CHARS, MAX_STATEMENTS: MAX_STATEMENTS };
  root.SqlGuardClient = api;
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
})(typeof window !== 'undefined' ? window : globalThis);
