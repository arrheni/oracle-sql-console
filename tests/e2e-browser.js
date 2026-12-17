/*
 * 可选：真实浏览器端到端测试（file:// 演示模式，不需要数据库）。
 * 需要本机 puppeteer-core 与 Chromium/Edge，仅用于开发验证，非项目运行依赖。
 * 运行示例：
 *   PUPPETEER_PATH=<puppeteer-core 目录> EDGE_PATH=<浏览器 exe> \
 *   SHOT_DIR=<截图目录> node tests/e2e-browser.js
 */
'use strict';

const path = require('path');
const { pathToFileURL } = require('url');

const puppeteer = require(process.env.PUPPETEER_PATH || 'puppeteer-core');
const webroot = path.resolve(__dirname, '..', 'webroot');
const shotDir = process.env.SHOT_DIR || path.join(__dirname, 'screenshots');
const edge = process.env.EDGE_PATH || 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';

let passed = 0;
let failed = 0;
const jsErrors = [];

function check(name, ok, detail) {
  if (ok) { passed++; console.log('[PASS] ' + name); }
  else { failed++; console.log('[FAIL] ' + name + (detail ? ' → ' + detail : '')); }
}

async function text(page, selector) {
  return page.$eval(selector, function (el) { return el.textContent.trim(); });
}

async function hidden(page, selector) {
  return page.$eval(selector, function (el) { return el.classList.contains('hidden'); });
}

async function shot(page, name) {
  await new Promise(function (resolve) { setTimeout(resolve, 500); });
  await page.screenshot({ path: path.join(shotDir, name), fullPage: true });
}

async function main() {
  const fs = require('fs');
  fs.mkdirSync(shotDir, { recursive: true });
  const browser = await puppeteer.launch({
    executablePath: edge,
    headless: true,
    args: ['--no-sandbox', '--disable-gpu', '--no-first-run', '--allow-file-access-from-files',
      '--window-size=1440,1000', '--user-data-dir=' + path.join(require('os').tmpdir(), 'wb-e2e-edge-profile')]
  });
  const page = await browser.newPage();
  await page.setViewport({ width: 1440, height: 1000, deviceScaleFactor: 1 });
  page.on('pageerror', function (e) { jsErrors.push(String(e)); });
  try {
    // 1. 登录页
    await page.goto(pathToFileURL(path.join(webroot, 'index.html')).href, { waitUntil: 'networkidle0' });
    check('登录页标题', (await page.title()).includes('登录'));
    check('登录页加载样式', await page.$eval('.login-shell', function (el) {
      return getComputedStyle(el).display === 'grid';
    }));
    await shot(page, '01-login.png');

    await page.type('#username', 'admin');
    await page.type('#password', 'Admin@123456');
    await Promise.all([
      page.waitForNavigation({ waitUntil: 'networkidle0' }),
      page.click('#loginBtn')
    ]);
    check('登录跳转到执行台', page.url().endsWith('console.html'), page.url());

    // 2. 执行台
    await page.waitForSelector('#dbSelect option[value="HRPROD"]');
    check('演示模式标识可见', !(await hidden(page, '.demo-chip')));
    check('数据库下拉有两个目标', (await page.$$eval('#dbSelect option', function (o) { return o.length; })) === 2);
    check('初始执行按钮禁用', await page.$eval('#executeBtn', function (b) { return b.disabled; }));

    await page.type('#sqlInput', 'DELETE FROM demo_order');
    check('无 WHERE 时提示已阻断', (await text(page, '#guardPill')) === '已阻断');
    check('无 WHERE 时按钮仍禁用', await page.$eval('#executeBtn', function (b) { return b.disabled; }));
    check('阻断原因含 WHERE', (await text(page, '#guardBox')).includes('WHERE'));
    check('编辑器显示错误态', await page.$eval('#editorShell', function (el) {
      return el.classList.contains('has-error');
    }));

    await page.click('#exampleBtn');
    check('合法 SQL 检查通过', (await text(page, '#guardPill')) === '检查通过');
    check('合法 SQL 按钮可用', !(await page.$eval('#executeBtn', function (b) { return b.disabled; })));
    check('字符计数已更新', (await text(page, '#charCount')).includes('/ 8000'));

    await page.select('#dbSelect', 'HRPROD');
    await page.click('#executeBtn');
    await page.waitForSelector('.modal-mask');
    check('确认弹窗显示目标库', (await text(page, '.modal')).includes('HR 生产库'));
    await page.click('.modal [data-act="ok"]');
    await page.waitForFunction(function () {
      return !document.getElementById('resultBox').classList.contains('hidden');
    });
    check('执行结果含目标库', (await text(page, '#resultBox')).includes('HR 生产库'));
    check('执行结果含请求号', /DEMO-/.test(await text(page, '#resultBox')));
    await page.waitForFunction(function () {
      return document.querySelectorAll('#logRows tr').length > 0 &&
        document.querySelector('#logRows tr').textContent.includes('HRPROD');
    });
    check('审计列表刷新出新的执行记录', true);
    await shot(page, '02-console.png');

    await page.click('#logRows .detailBtn');
    await page.waitForSelector('.modal-mask');
    check('详情弹窗显示完整 SQL', (await text(page, '.modal')).includes('demo_order'));
    await page.click('.modal [data-act="ok"]');

    // 3. 管理后台
    await Promise.all([
      page.waitForNavigation({ waitUntil: 'networkidle0' }),
      page.click('#adminLink')
    ]);
    await page.waitForFunction(function () {
      return document.querySelectorAll('#userRows tr').length >= 3;
    });
    check('管理员用户列表加载', (await page.$$eval('#userRows tr', function (r) { return r.length; })) === 3);
    await shot(page, '03-admin-users.png');

    await page.click('[data-tab="audit"]');
    await page.waitForFunction(function () {
      return document.querySelectorAll('#auditRows tr').length >= 4;
    });
    check('全量审计显示所有用户记录', (await text(page, '#auditRows')).includes('zhangsan'));
    await page.select('#aStatus', 'BLOCKED');
    await page.click('#auditBtn');
    await page.waitForFunction(function () {
      return document.querySelectorAll('#auditRows tr').length === 1;
    });
    check('审计状态筛选生效', (await text(page, '#auditRows')).includes('DELETE FROM demo_order'));
    await shot(page, '04-admin-audit.png');

    await page.click('[data-tab="stats"]');
    await page.waitForFunction(function () {
      return document.querySelectorAll('#statSummary .stat .num').length >= 6;
    });
    check('统计卡片渲染', true);
    check('按数据库统计渲染', (await text(page, '#statDb')).length > 0);
    check('按用户统计渲染', (await text(page, '#statUser')).length > 0);
    await page.click('#statRange [data-range="year"]');
    await page.waitForFunction(function () {
      return /本年/.test(document.getElementById('statRangeLabel').textContent);
    });
    check('切换本年维度生效', true);
    await shot(page, '05-admin-stats.png');

    check('页面无 JavaScript 错误', jsErrors.length === 0, jsErrors.join(' | '));
  } finally {
    await browser.close();
  }
  console.log('\n浏览器测试结果：' + passed + ' 通过，' + failed + ' 失败');
  console.log('截图目录：' + shotDir);
  if (failed) process.exit(1);
}

main().catch(function (e) {
  console.error(e);
  process.exit(1);
});
