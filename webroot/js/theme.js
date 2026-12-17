/*
 * 主题初始化与切换。放在 <head> 里同步加载，避免首屏闪白/闪黑。
 * 选择优先级：localStorage 显式选择 > 系统 prefers-color-scheme > 浅色。
 * 注意：CSP style-src 'self' 禁止内联 style，所以主题用 data-theme 属性 + CSS 变量实现。
 */
(function () {
  'use strict';

  var KEY = 'dsc-theme';
  var root = document.documentElement;
  var explicit = false;
  var current = 'light';

  function read() {
    try { return window.localStorage.getItem(KEY); } catch (e) { return null; }
  }

  function write(value) {
    try { window.localStorage.setItem(KEY, value); } catch (e) { /* 隐私模式下忽略 */ }
  }

  function prefersDark() {
    try {
      return !!(window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches);
    } catch (e) { return false; }
  }

  function apply(theme) {
    if (!root || !root.setAttribute) return;
    root.setAttribute('data-theme', theme);
    syncButtons();
  }

  function syncButtons() {
    if (!document.querySelectorAll) return;
    var label = current === 'dark' ? '切换到浅色模式' : '切换到深色模式';
    var buttons = document.querySelectorAll('[data-theme-toggle]');
    for (var i = 0; i < buttons.length; i++) {
      buttons[i].setAttribute('title', label);
      buttons[i].setAttribute('aria-label', label);
      buttons[i].setAttribute('aria-pressed', current === 'dark' ? 'true' : 'false');
    }
  }

  var stored = read();
  if (stored === 'dark' || stored === 'light') {
    current = stored;
    explicit = true;
  } else {
    current = prefersDark() ? 'dark' : 'light';
  }
  apply(current);

  window.Theme = {
    get: function () { return current; },
    set: function (theme) {
      if (theme !== 'dark' && theme !== 'light') return;
      current = theme;
      explicit = true;
      apply(theme);
      write(theme);
    },
    toggle: function () {
      this.set(current === 'dark' ? 'light' : 'dark');
      return current;
    }
  };

  function bind() {
    if (!document.querySelectorAll) return;
    var buttons = document.querySelectorAll('[data-theme-toggle]');
    for (var i = 0; i < buttons.length; i++) {
      buttons[i].addEventListener('click', function () { window.Theme.toggle(); });
    }
    syncButtons();
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', bind);
  } else {
    bind();
  }

  // 用户没有显式选过时，跟随系统主题变化
  try {
    if (window.matchMedia) {
      var mq = window.matchMedia('(prefers-color-scheme: dark)');
      var onChange = function (e) {
        if (explicit) return;
        current = e.matches ? 'dark' : 'light';
        apply(current);
      };
      if (mq.addEventListener) mq.addEventListener('change', onChange);
      else if (mq.addListener) mq.addListener(onChange);
    }
  } catch (e) { /* 老浏览器忽略 */ }
})();
