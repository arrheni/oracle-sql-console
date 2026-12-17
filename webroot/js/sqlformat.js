/*
 * SQL 词法分析 / 语法高亮 / 安全格式化（零依赖）。
 * 浏览器：window.SqlFormat.highlight(sql) / window.SqlFormat.format(sql)
 * Node 测试：require('./webroot/js/sqlformat.js')
 *
 * 设计约束：
 *   1. 字符串字面量（含 q'[...]'）、注释、绑定变量一律按整块 token 处理，
 *      格式化只重排 token 之间的空白，绝不增删或改写非空白字符；
 *   2. 行注释后强制换行，否则会把后面的语句注释掉；
 *   3. 格式化结束做一次 token 序列自检，不一致就原样返回（宁可不变也不能改坏 SQL）。
 */
(function (root) {
  'use strict';

  var KEYWORDS = toSet([
    'SELECT', 'INSERT', 'UPDATE', 'DELETE', 'MERGE', 'INTO', 'VALUES', 'SET', 'FROM', 'WHERE',
    'GROUP', 'BY', 'ORDER', 'HAVING', 'UNION', 'ALL', 'MINUS', 'INTERSECT', 'DISTINCT', 'AS',
    'AND', 'OR', 'NOT', 'IN', 'EXISTS', 'BETWEEN', 'LIKE', 'IS', 'NULL', 'ASC', 'DESC',
    'JOIN', 'INNER', 'LEFT', 'RIGHT', 'FULL', 'OUTER', 'CROSS', 'ON', 'USING', 'WITH',
    'CASE', 'WHEN', 'THEN', 'ELSE', 'END', 'RETURNING', 'COMMIT', 'ROLLBACK', 'SAVEPOINT',
    'DECLARE', 'BEGIN', 'EXCEPTION', 'IF', 'LOOP', 'FOR', 'WHILE', 'PRIMARY', 'KEY', 'CONSTRAINT'
  ]);

  var FUNCTIONS = toSet([
    'TO_DATE', 'TO_CHAR', 'TO_NUMBER', 'TO_TIMESTAMP', 'NVL', 'NVL2', 'DECODE', 'COALESCE',
    'SYSDATE', 'SYSTIMESTAMP', 'CURRENT_DATE', 'CURRENT_TIMESTAMP', 'USER', 'UID', 'ROWID',
    'ROWNUM', 'COUNT', 'SUM', 'AVG', 'MIN', 'MAX', 'ROUND', 'TRUNC', 'CEIL', 'FLOOR', 'ABS',
    'MOD', 'POWER', 'SQRT', 'LENGTH', 'SUBSTR', 'INSTR', 'REPLACE', 'TRIM', 'LTRIM', 'RTRIM',
    'UPPER', 'LOWER', 'LPAD', 'RPAD', 'CONCAT', 'GREATEST', 'LEAST', 'SIGN', 'NULLIF',
    'ADD_MONTHS', 'MONTHS_BETWEEN', 'LAST_DAY', 'NEXT_DAY', 'EXTRACT', 'CAST', 'LISTAGG',
    'ROW_NUMBER', 'RANK', 'DENSE_RANK', 'LAG', 'LEAD', 'OVER', 'PARTITION'
  ]);

  /** 触发换行的子句关键字（顶层）。 */
  var BREAK_BEFORE = toSet([
    'SELECT', 'FROM', 'WHERE', 'GROUP', 'ORDER', 'HAVING', 'VALUES', 'SET', 'UPDATE',
    'DELETE', 'INSERT', 'UNION', 'MINUS', 'INTERSECT', 'RETURNING', 'WITH'
  ]);

  /** 单行超过该长度时，逗号后换行（长列清单/长 VALUES 列表）。 */
  var WRAP_AT = 78;

  function toSet(list) {
    var map = {};
    for (var i = 0; i < list.length; i++) map[list[i]] = true;
    return map;
  }

  function isWordStart(c) {
    return /[A-Za-z_$\u0080-\uFFFF]/.test(c);
  }

  function isWordPart(c) {
    return /[A-Za-z0-9_$#\u0080-\uFFFF]/.test(c);
  }

  function isDigit(c) {
    return c >= '0' && c <= '9';
  }

  /**
   * 分词。返回 [{ t: 类型, v: 原文 }]，类型：
   * ws / cmt / str / qident / num / kw / fn / ident / bind / op
   */
  function tokenize(sql) {
    var src = String(sql === null || sql === undefined ? '' : sql);
    var out = [];
    var i = 0;
    var n = src.length;
    while (i < n) {
      var c = src.charAt(i);

      // 空白
      if (c === ' ' || c === '\t' || c === '\n' || c === '\r' || c === '\f' || c === '\v') {
        var start = i;
        while (i < n && /\s/.test(src.charAt(i))) i++;
        out.push({ t: 'ws', v: src.substring(start, i) });
        continue;
      }

      // 行注释
      if (c === '-' && src.charAt(i + 1) === '-') {
        var ls = i;
        while (i < n && src.charAt(i) !== '\n' && src.charAt(i) !== '\r') i++;
        out.push({ t: 'cmt', v: src.substring(ls, i) });
        continue;
      }

      // 块注释
      if (c === '/' && src.charAt(i + 1) === '*') {
        var bs = i;
        i += 2;
        while (i < n && !(src.charAt(i) === '*' && src.charAt(i + 1) === '/')) i++;
        i = Math.min(n, i + 2);
        out.push({ t: 'cmt', v: src.substring(bs, i) });
        continue;
      }

      // 字符串：q'[...]' / n'...' / '...'（内部 '' 表示转义）
      if (c === "'" || ((c === 'q' || c === 'Q' || c === 'n' || c === 'N') && src.charAt(i + 1) === "'")) {
        var ss = i;
        var isQ = (c === 'q' || c === 'Q');
        if (c !== "'") i++;               // 跳过 q / n 前缀
        i++;                             // 跳过开头的 '
        if (isQ) {
          var open = src.charAt(i);
          if (open) {
            var close = open === '[' ? ']' : (open === '{' ? '}' : (open === '(' ? ')' : (open === '<' ? '>' : open)));
            i++;
            while (i < n && !(src.charAt(i) === close && src.charAt(i + 1) === "'")) i++;
            i = Math.min(n, i + 2);
          }
        } else {
          while (i < n) {
            if (src.charAt(i) === "'") {
              if (src.charAt(i + 1) === "'") { i += 2; continue; }
              i++;
              break;
            }
            i++;
          }
        }
        out.push({ t: 'str', v: src.substring(ss, i) });
        continue;
      }

      // 双引号标识符
      if (c === '"') {
        var qs = i;
        i++;
        while (i < n) {
          if (src.charAt(i) === '"') {
            if (src.charAt(i + 1) === '"') { i += 2; continue; }
            i++;
            break;
          }
          i++;
        }
        out.push({ t: 'qident', v: src.substring(qs, i) });
        continue;
      }

      // 数字
      if (isDigit(c) || (c === '.' && isDigit(src.charAt(i + 1)))) {
        var ns = i;
        while (i < n && isDigit(src.charAt(i))) i++;
        if (src.charAt(i) === '.') {
          i++;
          while (i < n && isDigit(src.charAt(i))) i++;
        }
        if (src.charAt(i) === 'e' || src.charAt(i) === 'E') {
          var save = i;
          i++;
          if (src.charAt(i) === '+' || src.charAt(i) === '-') i++;
          if (isDigit(src.charAt(i))) {
            while (i < n && isDigit(src.charAt(i))) i++;
          } else {
            i = save;
          }
        }
        out.push({ t: 'num', v: src.substring(ns, i) });
        continue;
      }

      // 绑定变量 / 替代变量
      if ((c === ':' || c === '&') && isWordStart(src.charAt(i + 1) || '')) {
        var vs = i;
        i++;
        while (i < n && isWordPart(src.charAt(i))) i++;
        out.push({ t: 'bind', v: src.substring(vs, i) });
        continue;
      }

      // 单词：关键字 / 函数 / 标识符
      if (isWordStart(c)) {
        var ws = i;
        while (i < n && isWordPart(src.charAt(i))) i++;
        var word = src.substring(ws, i);
        var upper = word.toUpperCase();
        var type = KEYWORDS[upper] ? 'kw' : (FUNCTIONS[upper] ? 'fn' : 'ident');
        out.push({ t: type, v: word });
        continue;
      }

      // 运算符与标点
      var three = src.substr(i, 3);
      var two = src.substr(i, 2);
      var op = null;
      if (three === '...') op = three;
      else if (two === '>=' || two === '<=' || two === '<>' || two === '!=' || two === '||' ||
               two === ':=' || two === '=>' || two === '**') op = two;
      else op = c;
      out.push({ t: 'op', v: op });
      i += op.length;
    }
    return out;
  }

  function escapeHtml(value) {
    return String(value === null || value === undefined ? '' : value)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  }

  var SPAN = {
    cmt: 'tok-cmt', str: 'tok-str', num: 'tok-num', kw: 'tok-kw',
    fn: 'tok-fn', bind: 'tok-bind', qident: 'tok-ident'
  };

  /** 生成高亮 HTML（已转义），可直接塞进 innerHTML。 */
  function highlight(sql) {
    var tokens = tokenize(sql);
    var html = '';
    for (var i = 0; i < tokens.length; i++) {
      var tk = tokens[i];
      var cls = SPAN[tk.t];
      var text = escapeHtml(tk.v);
      html += cls ? '<span class="' + cls + '">' + text + '</span>' : text;
    }
    return html;
  }

  function repeat(str, times) {
    var out = '';
    for (var i = 0; i < times; i++) out += str;
    return out;
  }

  /** 去掉空白后的 token 序列签名：用于校验格式化没有增删/改写任何实义内容。 */
  function signature(tokens) {
    var parts = [];
    for (var i = 0; i < tokens.length; i++) {
      var tk = tokens[i];
      if (tk.t === 'ws') continue;
      parts.push(tk.t === 'kw' || tk.t === 'fn' ? tk.v.toUpperCase() : tk.v);
    }
    return parts.join('\u0001');
  }

  /**
   * 格式化：关键字大写、子句换行、AND/OR 缩进、长列表按逗号折行。
   * @returns {{text: string, changed: boolean, reason: string}}
   */
  function format(sql) {
    var original = String(sql === null || sql === undefined ? '' : sql);
    if (!original.trim()) {
      return { text: original, changed: false, reason: 'empty' };
    }
    var tokens = tokenize(original);
    var out = '';
    var lineLen = 0;
    var lineStart = true;    // 行首不再补空格
    var depth = 0;
    var prev = null;          // 上一个实义 token
    var stmtType = '';        // 当前语句的首个关键字
    var pendingBlank = false; // 上一条语句结束后空一行

    function nl(indent) {
      out += '\n' + repeat('  ', indent);
      lineLen = indent * 2;
      lineStart = true;
    }

    function emit(text) {
      out += text;
      lineLen += text.length;
      lineStart = false;
    }

    function needSpace(tk) {
      if (lineStart) return false;
      if (!prev) return false;
      if (tk.t === 'op') {
        if (tk.v === ',' || tk.v === ')' || tk.v === ';' || tk.v === '.') return false;
        if (tk.v === '(') return prev.t !== 'fn';
      }
      if (prev.t === 'op' && (prev.v === '(' || prev.v === '.')) return false;
      return true;
    }

    for (var i = 0; i < tokens.length; i++) {
      var tk = tokens[i];
      if (tk.t === 'ws') continue;

      if (tk.t === 'cmt') {
        if (tk.v.charAt(0) === '-' && tk.v.charAt(1) === '-') {
          if (!lineStart) emit(' ');
          emit(tk.v);
          nl(depth);                       // 行注释后必须换行，否则吞掉后面的语句
        } else {
          if (!lineStart) emit(' ');
          emit(tk.v);
        }
        prev = tk;
        continue;
      }

      var upper = tk.v.toUpperCase();
      var isKw = tk.t === 'kw';

      // 语句结束
      if (tk.t === 'op' && tk.v === ';') {
        emit(';');
        stmtType = '';
        prev = tk;
        pendingBlank = true;
        nl(0);
        continue;
      }

      if (pendingBlank && lineStart) {
        out += '\n';
        pendingBlank = false;
      }

      if (isKw && !stmtType) stmtType = upper;

      // 子句换行
      if (isKw && BREAK_BEFORE[upper] && !lineStart) {
        if (!(upper === 'FROM' && stmtType === 'DELETE')) {
          nl(depth);
        }
      } else if (isKw && (upper === 'AND' || upper === 'OR') && !lineStart) {
        nl(depth + 1);
      }

      if (needSpace(tk)) emit(' ');

      if (tk.t === 'op' && tk.v === '(') {
        depth++;
      } else if (tk.t === 'op' && tk.v === ')') {
        depth = Math.max(0, depth - 1);
      }

      emit(isKw || tk.t === 'fn' ? upper : tk.v);

      // 长列表按逗号折行；未折行时由下一个 token 的 needSpace 补一个空格
      if (tk.t === 'op' && tk.v === ',' && lineLen > WRAP_AT) {
        nl(depth + 1);
      }

      prev = tk;
    }

    var formatted = out.replace(/[ \t]+$/gm, '').replace(/^\n+/, '').replace(/\n{3,}/g, '\n\n').trim();
    if (!formatted) {
      return { text: original, changed: false, reason: 'empty' };
    }

    // 自检：实义 token 序列必须与原文完全一致
    if (signature(tokenize(formatted)) !== signature(tokens)) {
      return { text: original, changed: false, reason: 'token-mismatch' };
    }
    return { text: formatted, changed: formatted !== original, reason: '' };
  }

  var api = {
    tokenize: tokenize,
    highlight: highlight,
    format: format,
    escapeHtml: escapeHtml,
    KEYWORDS: KEYWORDS,
    FUNCTIONS: FUNCTIONS
  };

  root.SqlFormat = api;
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
})(typeof window !== 'undefined' ? window : globalThis);
