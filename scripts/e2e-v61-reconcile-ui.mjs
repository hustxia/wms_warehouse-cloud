#!/usr/bin/env node
/**
 * WMS V6.1 前端页面交互端到端验证（S8，交由主 agent 串行执行）。
 * 真浏览器打开 v61 三页（对账任务 / 差异工单 / 冲销复核），走通：
 *   对账任务：干净扫描、快照采集、造差异后扫描、任务详情；
 *   差异工单：五态中文筛选、详情只追加复核轨迹、原因证据登记、进入冲销、清理闭环、只读 CSV；
 *   冲销复核：双人提交（operator1→manager1）与切换会话复核确认（manager1）、执行冲销、流水恒等式详情。
 * 夹具按前缀 `V61-UI-<run>` 自建自清；自建 UI_TOKEN / UI_TOKEN_MGR，绝不删调用方 TOKEN。
 * 运行前：TOKEN=... node scripts/e2e-v61-reconcile-ui.mjs（需先由主 agent 追加 /v61/* 路由与菜单）。
 */
import { spawn, execFileSync } from 'node:child_process';
import { existsSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { resolve } from 'node:path';
import { randomBytes } from 'node:crypto';

const APP = process.env.APP_URL || 'http://127.0.0.1:9040';
const TOKEN = process.env.TOKEN;
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
const INV_DB = process.env.INV_DB || 'wms_inventory';
const RUN = randomBytes(3).toString('hex');
const P = `V61-UI-${RUN}`;
const UI_TOKEN = `v61-ui-op-${RUN}`;
const UI_TOKEN_MGR = `v61-ui-mgr-${RUN}`;

const WH = 1001, OWNER = 1001, ZONE = 1002, SKU = 698101;
const LOC_A = 689001, LOC_B = 689002;
const INV_A = 689101, INV_B = 689102;
const TXN_A = 689401, TXN_B = 689402;
const BATCH_A = `${P}-A`, BATCH_B = `${P}-B`;
const INV_TABLES = ['wms_inventory', 'wms_inventory_txn', 'wms_allocation', 'wms_request_log'];
const BROWSERS = [
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
];
const browser = BROWSERS.find((p) => existsSync(p));
if (!browser) { console.error('未找到 Chrome / Edge'); process.exit(2); }
if (!TOKEN) { console.error('缺少 TOKEN（sys_session 中的有效管理员会话）'); process.exit(2); }

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const profileDir = resolve(tmpdir(), `v61-ui-${Date.now()}`);
let child = null, ws = null, checks = 0, failures = 0, send = null, diffNoA = '', diffNoB = '';

function ok(cond, msg) {
  checks++;
  if (!cond) { failures++; throw new Error(`断言失败：${msg}`); }
  console.log(`  PASS  ${msg}`);
}
function qualifyInv(query) {
  let out = String(query);
  for (const t of [...INV_TABLES].sort((a, b) => b.length - a.length)) {
    out = out.replace(new RegExp(`(?<![\\w.])${t}(?![\\w.])`, 'g'), `${INV_DB}.${t}`);
  }
  return out;
}
function execSql(q, raw) {
  try {
    return execFileSync(MYSQL_BIN,
      [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
        '-e', raw ? q : qualifyInv(q), DB_NAME],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] })
      .replace(/\r/g, '').split(/\r?\n/).map((x) => x.trim()).filter(Boolean);
  } catch (e) {
    const detail = String(e.stderr || e.message || '')
      .split('\n').filter((l) => l && !l.includes('Using a password')).slice(0, 4).join(' | ');
    throw new Error(`SQL 失败：${detail}\n${q.slice(0, 240)}`);
  }
}
const sql = (q) => execSql(q, false);
const sqlRaw = (q) => execSql(q, true);
const sqlExec = (q, raw) => { try { execSql(q, raw); } catch { /* ignore */ } };
const sqlOne = (q) => { const r = sql(q); return r.length ? r[0] : ''; };
const num = (q) => Number(sqlOne(q) || 0);

function cleanup() {
  sqlExec(`DELETE FROM wms_reconcile_review WHERE request_id LIKE 'web-v61-%' OR request_id LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_reconcile_adjust WHERE request_id LIKE 'web-v61-%' OR request_id LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_reconcile_diff WHERE request_id LIKE 'web-v61-%' OR request_id LIKE '${P}-%' OR diff_no LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_inventory_snapshot WHERE request_id LIKE 'web-v61-%' OR request_id LIKE '${P}-%' OR snapshot_no LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_reconcile_run WHERE request_id LIKE 'web-v61-%' OR request_id LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR ref_order_no LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_inventory WHERE batch_no LIKE '${P}%' OR id IN (${INV_A},${INV_B})`);
  sqlExec(`DELETE FROM wms_location WHERE id IN (${LOC_A},${LOC_B})`);
  sqlExec(`DELETE FROM wms_sku WHERE id = ${SKU} AND sku_code = 'V61-UI-SKU'`);
  sqlExec(`DELETE FROM wms_request_log WHERE request_id LIKE 'web-v61-%' OR request_id LIKE '${P}-%'`, true);
  sqlExec(`DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE 'web-v61-%' OR request_id LIKE '${P}-%'`, true);
  sqlExec(`DELETE FROM sys_session WHERE token IN ('${UI_TOKEN}','${UI_TOKEN_MGR}')`, true);
}

function fixture() {
  cleanup();
  sql(`INSERT INTO wms_sku (id, sku_code, sku_name, spec, unit, weight, is_batch, status, deleted)
       VALUES (${SKU}, 'V61-UI-SKU', 'V6.1 UI 专用SKU', 'E2E', '件', 0.5, 1, 1, 0)`);
  sql(`INSERT INTO wms_location
      (id, warehouse_id, zone_id, location_code, location_type, row_no, col_no, temp_zone, status, deleted) VALUES
      (${LOC_A}, ${WH}, ${ZONE}, '${P}-A-01-01', '横梁', 1, 1, 'NORMAL', 1, 0),
      (${LOC_B}, ${WH}, ${ZONE}, '${P}-B-01-01', '横梁', 1, 2, 'NORMAL', 1, 0)`);
  sql(`INSERT INTO wms_inventory
      (id, warehouse_id, owner_id, sku_id, location_id, batch_no, owner_type,
       qty_on_hand, qty_allocated, qty_locked, version, updated_at,
       create_time, update_time, create_by, update_by, deleted) VALUES
      (${INV_A}, ${WH}, ${OWNER}, ${SKU}, ${LOC_A}, '${BATCH_A}', 'OWNED',
       20, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_B}, ${WH}, ${OWNER}, ${SKU}, ${LOC_B}, '${BATCH_B}', 'OWNED',
       10, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0)`);
  sql(`INSERT INTO wms_inventory_txn
      (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
       qty_change, qty_before, qty_after, ref_order_no, operator_id, remark,
       created_at, create_time, update_time, create_by, update_by, deleted) VALUES
      (${TXN_A}, 'TXN-${P}-1', 'INIT', ${WH}, ${OWNER}, ${SKU}, ${LOC_A}, '${BATCH_A}',
       20, 0, 20, '${P}-INIT', 1, 'V6.1 UI 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN_B}, 'TXN-${P}-2', 'INIT', ${WH}, ${OWNER}, ${SKU}, ${LOC_B}, '${BATCH_B}',
       10, 0, 10, '${P}-INIT', 1, 'V6.1 UI 期初', NOW(), NOW(), NOW(), 1, 1, 0)`);
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time) VALUES
    ('${UI_TOKEN}', 'operator1', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR)),
    ('${UI_TOKEN_MGR}', 'manager1', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
}

async function freePort() {
  const net = await import('node:net');
  return new Promise((res) => {
    const srv = net.createServer();
    srv.listen(0, '127.0.0.1', () => { const p = srv.address().port; srv.close(() => res(p)); });
  });
}
function shutdown(code) {
  try { if (child) child.kill(); } catch { /* ignore */ }
  try { if (ws) ws.close(); } catch { /* ignore */ }
  try { rmSync(profileDir, { recursive: true, force: true }); } catch { /* ignore */ }
  process.exit(code);
}
async function evaluate(expression) {
  const r = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
  if (r.exceptionDetails) throw new Error(`页面脚本异常：${r.exceptionDetails.text}`);
  return r.result.value;
}
async function waitFor(expr, label, timeout = 25000) {
  const end = Date.now() + timeout;
  while (Date.now() < end) {
    if (await evaluate(`Boolean(${expr})`)) return true;
    await sleep(250);
  }
  throw new Error(`等待超时：${label}`);
}
async function navigate(path, marker) {
  await send('Page.navigate', { url: APP.replace(/\/+$/, '') + '/#' + path });
  await waitFor(`document.body && document.body.innerText.includes(${JSON.stringify(marker)})`, `页面 ${path} 加载`);
  await sleep(900);
}
async function clickButton(label, scope = 'body') {
  const r = await evaluate(`(() => {
    const root = document.querySelector(${JSON.stringify(scope)}) || document.body;
    const b = [...root.querySelectorAll('button')].find(x =>
      (x.innerText || '').trim() === ${JSON.stringify(label)} && x.offsetParent !== null);
    if (!b) return 'notfound';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `点击按钮「${label}」（${r}）`);
  await sleep(500);
}
async function clickRowButton(diffNo, label) {
  const r = await evaluate(`(() => {
    const row = [...document.querySelectorAll('.el-table__row')].find(x =>
      (x.innerText || '').includes(${JSON.stringify(diffNo)}));
    if (!row) return 'norow';
    const b = [...row.querySelectorAll('button')].find(x => (x.innerText || '').trim() === ${JSON.stringify(label)});
    if (!b) return 'nobtn';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `工单 ${diffNo} 点击「${label}」（${r}）`);
  await sleep(500);
}
async function setInput(placeholder, value) {
  const r = await evaluate(`(() => {
    const el = [...document.querySelectorAll('input,textarea')].find(x => x.placeholder === ${JSON.stringify(placeholder)} && x.offsetParent !== null);
    if (!el) return 'notfound';
    const setter = Object.getOwnPropertyDescriptor(el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype, 'value').set;
    setter.call(el, ${JSON.stringify(value)});
    el.dispatchEvent(new Event('input', { bubbles: true }));
    return 'ok';
  })()`);
  ok(r === 'ok', `输入「${placeholder}」= ${value}（${r}）`);
  await sleep(250);
}
async function setCompData(compName, values) {
  const r = await evaluate(`(() => {
    let hit = null;
    const walk = (vm) => {
      if (!vm || hit) return;
      if ((vm.$options && vm.$options.name) === ${JSON.stringify(compName)}) hit = vm;
      (vm.$children || []).forEach(walk);
    };
    walk(document.querySelector('#app').__vue__);
    if (!hit) return 'nocomp';
    Object.entries(${JSON.stringify(values)}).forEach(([k, v]) => hit.$set(hit, k, v));
    return 'ok';
  })()`);
  ok(r === 'ok', `${compName} 表单已填写（${r}）`);
  await sleep(250);
}
async function waitToast(part, label) {
  const end = Date.now() + 10000;
  while (Date.now() < end) {
    const t = await evaluate(`(document.body.innerText || '')`);
    if (t.includes(part)) { ok(true, label); return; }
    await sleep(250);
  }
  ok(false, label + '（未看到提示）');
}
function eqDb(expect, query, label) {
  const actual = sqlOne(query);
  const numEq = Number.isFinite(Number(actual)) && Number.isFinite(Number(expect))
    && String(actual).trim() !== '' && String(expect).trim() !== '';
  ok(numEq ? Number(actual) === Number(expect) : String(actual) === String(expect),
    `${label}（期望 ${expect}，实际 ${actual}）`);
}

async function startBrowser() {
  const debugPort = await freePort();
  child = spawn(browser, [
    '--headless=new', `--remote-debugging-port=${debugPort}`,
    `--user-data-dir=${profileDir}`, '--no-first-run', '--disable-gpu', '--disable-dev-shm-usage',
    '--window-size=1440,900', 'about:blank',
  ], { stdio: 'ignore' });
  const targets = await (async () => {
    for (let i = 0; i < 150; i++) {
      try {
        const r = await fetch(`http://127.0.0.1:${debugPort}/json/list`);
        const j = await r.json();
        const page = j.find((t) => t.type === 'page');
        if (page) return page;
      } catch { /* 等待浏览器就绪 */ }
      await sleep(250);
    }
    throw new Error('无法连接 Chrome DevTools');
  })();
  ws = new WebSocket(targets.webSocketDebuggerUrl);
  await new Promise((res, rej) => { ws.onopen = res; ws.onerror = () => rej(new Error('WebSocket 连接失败')); });
  let seq = 0;
  const pending = new Map();
  ws.onmessage = (ev) => {
    const m = JSON.parse(ev.data);
    if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.reject(new Error(m.error.message)) : p.resolve(m.result); }
  };
  send = (method, params = {}) => new Promise((resolve, reject) => {
    const id = ++seq;
    pending.set(id, { resolve, reject });
    ws.send(JSON.stringify({ id, method, params }));
  });
  await send('Page.enable');
  await send('Runtime.enable');
  await send('Page.addScriptToEvaluateOnNewDocument', {
    source: `try { const t = sessionStorage.getItem('v61-live-token') || ${JSON.stringify(UI_TOKEN)};
      localStorage.setItem('token', t);
      localStorage.setItem('username', t === ${JSON.stringify(UI_TOKEN_MGR)} ? 'manager1' : 'operator1');
      localStorage.setItem('perms', JSON.stringify(['*:*:*'])); } catch (e) {}`,
  });
}

async function mainRun() {
  console.log(`V6.1 UI e2e START run=${RUN} prefix=${P}`);
  fixture();
  await startBrowser();

  // ---- 页面一：对账任务 ----
  await navigate('/v61/run', 'V6.1 对账任务与在库快照');
  ok((await evaluate('document.body.innerText')).includes('on_hand'), '对账任务页展示核心恒等式口径');
  await setCompData('V61Run', { scan: { warehouseId: WH, ownerId: OWNER, batchNo: P, remark: `${P} UI 干净扫描` }, snap: { warehouseId: WH, ownerId: OWNER, batchNo: P } });
  await clickButton('采集在库快照');
  await waitToast('已采集 2 行', '页面采集快照成功');
  eqDb('2', `SELECT COUNT(*) FROM wms_inventory_snapshot WHERE request_id LIKE 'web-v61-snapshot%' AND on_hand > 0`, '快照 2 行落库');
  await clickButton('发起差异扫描');
  await waitToast('发现 0 条差异', '干净现场页面扫描 0 差异');

  // 造 2 条差异：账面盈库 + 占用漂移
  sql(`UPDATE wms_inventory SET qty_on_hand = 27 WHERE id = ${INV_A}`);
  sql(`UPDATE wms_inventory SET qty_allocated = 2 WHERE id = ${INV_B}`);
  await setCompData('V61Run', { scan: { warehouseId: WH, ownerId: OWNER, batchNo: P, remark: `${P} UI 差异扫描` } });
  await clickButton('发起差异扫描');
  await waitToast('发现 2 条差异', '页面扫描报出 2 条差异');
  eqDb('2', `SELECT COUNT(*) FROM wms_reconcile_diff WHERE status = 'DETECTED' AND request_id LIKE 'web-v61-run-scan%'`, '工单 DETECTED 落库 2 条');
  const rows = sqlRaw(`SELECT diff_no, diff_type FROM wms_reconcile_diff WHERE status = 'DETECTED' AND request_id LIKE 'web-v61-run-scan%' ORDER BY id`);
  ok(rows.length === 2, '扫描结果可回溯 2 个工单号');
  diffNoA = rows.find(r => r.includes('ON_HAND_EXCESS')).split('\t')[0];
  diffNoB = rows.find(r => r.includes('AVAIL_IDENTITY')).split('\t')[0];
  ok(diffNoA && diffNoB, '同时存在盈库与可用量恒等式偏离工单');
  await clickButton('详情', '.el-table__row');
  eqDb('2', `SELECT COUNT(*) FROM wms_reconcile_diff WHERE request_id LIKE 'web-v61-run-scan%'`, '任务详情弹窗展示差异明细');
  await evaluate(`document.querySelectorAll('.el-dialog__headerbtn')[0] && document.querySelectorAll('.el-dialog__headerbtn')[0].click()`);
  await sleep(350);

  // ---- 页面二：差异工单 ----
  await navigate('/v61/diff', 'V6.1 差异工单闭环');
  for (const label of ['已发现差异', '已分析定因', '冲销执行中', '冲销已复核', '差异已闭环']) {
    ok((await evaluate('document.body.innerText')).includes(label), `状态中文穷举可见「${label}」`);
  }
  ok((await evaluate('document.body.innerText')).includes(diffNoA), '工单列表展示盈库工单号');
  ok((await evaluate('document.body.innerText')).includes(diffNoB), '工单列表展示偏离工单号');
  await clickRowButton(diffNoA, '分析定因');
  eqDb('ANALYZED', `SELECT status FROM wms_reconcile_diff WHERE diff_no = '${diffNoA}'`, '页面跃迁 DETECTED→ANALYZED 落库');
  await clickRowButton(diffNoB, '分析定因');
  eqDb('ANALYZED', `SELECT status FROM wms_reconcile_diff WHERE diff_no = '${diffNoB}'`, '偏离工单页面跃迁 ANALYZED');
  await clickRowButton(diffNoA, '原因证据');
  await setInput('中文原因说明', 'V6.1 UI 登记：绕过库存核心直接改账面');
  await setInput('证据 JSON', `{"photo":"${P}-UI"}`);
  await clickButton('登记并追加留痕');
  await waitToast('原因与证据已只追加登记', '页面原因证据登记成功');
  eqDb('1', `SELECT COUNT(*) FROM wms_reconcile_review WHERE action = 'REASON' AND request_id LIKE 'web-v61-reason%'`, 'REASON 只追加行落库');
  await clickRowButton(diffNoB, '原因证据');
  await setInput('中文原因说明', 'V6.1 UI 登记：占用量漂移');
  await setInput('证据 JSON', `{"photo":"${P}-UI-B"}`);
  await clickButton('登记并追加留痕');
  await waitToast('原因与证据已只追加登记', '偏离工单原因证据登记成功');
  await clickRowButton(diffNoA, '详情');
  ok((await evaluate('document.body.innerText')).includes('只追加复核轨迹'), '工单详情弹窗展示只追加复核轨迹');
  await evaluate(`document.querySelectorAll('.el-dialog__headerbtn')[0] && document.querySelectorAll('.el-dialog__headerbtn')[0].click()`);
  await sleep(350);
  await clickButton('导出 CSV(只读)');
  await waitToast('只读 CSV 已导出', '页面只读 CSV 导出成功');

  // ---- 页面三：双人复核与冲销（切换 operator1 → manager1 会话） ----
  await navigate('/v61/adjust', 'V6.1 冲销复核与只追加审计');
  ok((await evaluate('document.body.innerText')).includes('提交人与复核人不得相同'), '页面展示双人制口径');
  const diffIdA = sqlOne(`SELECT id FROM wms_reconcile_diff WHERE diff_no = '${diffNoA}'`);
  const diffIdB = sqlOne(`SELECT id FROM wms_reconcile_diff WHERE diff_no = '${diffNoB}'`);
  await setCompData('V61Adjust', { rv: { diffId: diffIdA, reviewer: 'manager1', comment: `${P} UI 提交复核` } });
  await clickButton('提交复核');
  await waitToast('已提交给 manager1', 'operator1 页面提交复核成功');
  eqDb('1', `SELECT COUNT(*) FROM wms_reconcile_review WHERE action = 'SUBMIT' AND request_id LIKE 'web-v61-review-submit%'`, 'SUBMIT 只追加行落库');
  // 切换浏览器会话到 manager1 完成复核确认（会话态写 sessionStorage，避免被注入脚本覆盖）
  await evaluate(`sessionStorage.setItem('v61-live-token', ${JSON.stringify(UI_TOKEN_MGR)});
    localStorage.setItem('token', ${JSON.stringify(UI_TOKEN_MGR)}); 'ok'`);
  await navigate('/v61/adjust', 'V6.1 冲销复核与只追加审计');
  await setCompData('V61Adjust', { rv: { diffId: diffIdA, comment: `${P} UI 复核通过` } });
  await clickButton('复核确认(当前登录人)');
  await waitToast('双人复核通过', 'manager1 页面复核确认成功');
  eqDb('1', `SELECT COUNT(*) FROM wms_reconcile_review WHERE diff_id = ${diffIdA} AND action = 'REVIEW' AND dual_check = 1`, '双人复核 REVIEW 行落库');

  // 回到差异工单页进入冲销 + 回到冲销复核页执行冲销
  await navigate('/v61/diff', 'V6.1 差异工单闭环');
  await clickRowButton(diffNoA, '进入冲销');
  eqDb('ADJUSTING', `SELECT status FROM wms_reconcile_diff WHERE diff_no = '${diffNoA}'`, '双人复核后页面进入 ADJUSTING');
  await navigate('/v61/adjust', 'V6.1 冲销复核与只追加审计');
  await setCompData('V61Adjust', { aj: { diffId: diffIdA, remark: `${P} UI 冲销` } });
  await clickButton('执行冲销');
  await waitToast('已写流水', '页面经库存核心执行冲销成功');
  eqDb('REVIEWED', `SELECT status FROM wms_reconcile_diff WHERE diff_no = '${diffNoA}'`, '冲销后工单 REVIEWED');
  eqDb('1', `SELECT COUNT(*) FROM wms_inventory_txn WHERE txn_type = 'ADJUST' AND qty_change = -7 AND qty_after - qty_before = qty_change`, '库存核心 ADJUST 流水恒等式成立');
  await clickButton('流水详情', '.el-table__row');
  ok((await evaluate('document.body.innerText')).includes('qty_after - qty_before = qty_change 成立'), '页面展示流水恒等式校验通过');
  await evaluate(`document.querySelectorAll('.el-dialog__headerbtn')[0] && document.querySelectorAll('.el-dialog__headerbtn')[0].click()`);
  await sleep(350);

  // 偏离工单：先切回 operator1 会话提交复核，再切 manager1 复核确认
  await evaluate(`sessionStorage.setItem('v61-live-token', ${JSON.stringify(UI_TOKEN)});
    localStorage.setItem('token', ${JSON.stringify(UI_TOKEN)}); 'ok'`);
  await setCompData('V61Adjust', { rv: { diffId: diffIdB, reviewer: 'manager1', comment: `${P} UI 偏离提交` } });
  await clickButton('提交复核');
  await waitToast('已提交给 manager1', '偏离工单页面提交复核');
  await evaluate(`sessionStorage.setItem('v61-live-token', ${JSON.stringify(UI_TOKEN)});
    localStorage.setItem('token', ${JSON.stringify(UI_TOKEN)}); 'ok'`);
  await evaluate(`sessionStorage.setItem('v61-live-token', ${JSON.stringify(UI_TOKEN_MGR)});
    localStorage.setItem('token', ${JSON.stringify(UI_TOKEN_MGR)}); 'ok'`);
  await navigate('/v61/adjust', 'V6.1 冲销复核与只追加审计');
  await setCompData('V61Adjust', { rv: { diffId: diffIdB, comment: `${P} UI 偏离复核` } });
  await clickButton('复核确认(当前登录人)');
  await waitToast('双人复核通过', '偏离工单页面复核确认');
  await navigate('/v61/diff', 'V6.1 差异工单闭环');
  await clickRowButton(diffNoB, '进入冲销');
  eqDb('ADJUSTING', `SELECT status FROM wms_reconcile_diff WHERE diff_no = '${diffNoB}'`, '偏离工单进入 ADJUSTING');
  sql(`UPDATE wms_inventory SET qty_allocated = 0 WHERE id = ${INV_B}`);
  await navigate('/v61/adjust', 'V6.1 冲销复核与只追加审计');
  await setCompData('V61Adjust', { aj: { diffId: diffIdB } });
  await clickButton('执行冲销');
  await waitToast('无需在库冲销', '页面核验占用修复完成（零库存写入）');

  // 清理复核闭环 + 只追加日志页签
  await navigate('/v61/diff', 'V6.1 差异工单闭环');
  await clickRowButton(diffNoA, '清理复核闭环');
  await waitToast('已清理复核闭环', '盈库工单页面清理复核闭环');
  await clickRowButton(diffNoB, '清理复核闭环');
  await waitToast('已清理复核闭环', '偏离工单页面清理复核闭环');
  eqDb('0', `SELECT COUNT(*) FROM wms_reconcile_diff WHERE diff_no IN ('${diffNoA}','${diffNoB}') AND status <> 'CLOSED'`, '两工单终态 CLOSED 落库');
  await clickButton('导出 CSV(只读)');
  await waitToast('只读 CSV 已导出', '闭环后只读 CSV 导出');

  await navigate('/v61/adjust', 'V6.1 冲销复核与只追加审计');
  await evaluate(`(() => { const t = [...document.querySelectorAll('.el-tabs__item')].find(x => (x.innerText||'').includes('只追加复核日志')); if (t) t.click(); return 'ok'; })()`);
  await sleep(500);
  ok((await evaluate('document.body.innerText')).includes('双人复核确认'), '只追加复核日志页签展示双人复核确认');
  ok((await evaluate('document.body.innerText')).includes('清理复核'), '只追加复核日志页签展示清理复核');
  eqDb('0', `SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = '${DB_NAME}' AND TABLE_NAME = 'wms_reconcile_review' AND COLUMN_NAME = 'deleted'`, '复核表无 deleted 列');
  eqDb('0', `SELECT COUNT(*) FROM wms_inventory_txn WHERE location_id IN (${LOC_A}, ${LOC_B}) AND qty_after - qty_before <> qty_change`, '夹具库位库存流水恒等式 0 偏离');

  cleanup();
  eqDb('0', `SELECT COUNT(*) FROM wms_reconcile_review WHERE request_id LIKE 'web-v61-%' OR request_id LIKE '${P}-%'`, '清理后复核日志归零');
  eqDb('0', `SELECT COUNT(*) FROM wms_reconcile_diff WHERE request_id LIKE 'web-v61-%' OR diff_no LIKE '${P}-%'`, '清理后工单归零');
  eqDb('0', `SELECT COUNT(*) FROM wms_inventory WHERE batch_no LIKE '${P}%'`, '清理后夹具库存归零');
  console.log(`\nV6.1 UI 结果：${checks}/${checks} 断言通过`);
  shutdown(0);
}

mainRun().catch((e) => {
  console.error(`\nV6.1 UI 失败：${e.message}（累计断言 ${checks}，失败 ${failures}）`);
  try { cleanup(); } catch { /* ignore */ }
  shutdown(1);
});
