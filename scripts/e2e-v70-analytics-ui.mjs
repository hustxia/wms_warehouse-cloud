#!/usr/bin/env node
/**
 * WMS V7.0 前端页面交互端到端验证（S8，交由主 agent 串行执行）。
 * 真浏览器打开 /v70/metrics、/v70/subscription、/v70/openapi 三页，走通：
 *   经营指标：口径字典加载、快照生成、看板刷新、快照查询、只读 CSV 导出、守卫核验；
 *   报表订阅：新增订阅、模拟异步生成 ENABLED→RUNNING→DONE、暂停/启用；
 *   开放治理：密钥轮换（只追加掩码历史）、限流策略热更新与启停、SLA 计算、应用启停。
 * 夹具按前缀 `V70-UI-<run>` 自建自清；自建 UI_TOKEN，不删调用方 TOKEN。
 * 运行前：TOKEN=... node scripts/e2e-v70-analytics-ui.mjs（需先由主 agent 追加 /v70/* 路由与菜单）。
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
const P = `V70-UI-${RUN}`;
const UI_TOKEN = `v70-ui-${RUN}`;

const WH = 1001, OWNER = 1001, ZONE = 1002, SKU = 798001;
const LOC_1 = 788001, LOC_2 = 788002;
const INV_1 = 788101, INV_2 = 788102;
const TXN_1 = 788401;
const APP_ID = 788001, API_APP_ID = 788011;
const RATE_ID = 788002, SLA_ID = 788003, KEY_HISTORY_ID = 788004, SUB_ID = 788005;
const APP_CODE = `${P}-APP`;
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
const profileDir = resolve(tmpdir(), `v70-ui-${Date.now()}`);
let child = null, ws = null, checks = 0, failures = 0, send = null;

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
      ['-u' + DB_USER, '-p' + DB_PASS, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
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
const statDate = () => sqlRaw("SELECT DATE_FORMAT(CURDATE(), '%Y-%m-%d')")[0] || '';

function cleanup() {
  sqlExec(`DELETE FROM wms_metric_snapshot WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v70-%' OR (stat_date = CURDATE() AND warehouse_id = ${WH} AND owner_id = ${OWNER})`);
  sqlExec(`DELETE FROM wms_analytics_subscription WHERE task_no LIKE '${P}-%' OR request_id LIKE '${P}-%' OR request_id LIKE 'web-v70-%' OR id = ${SUB_ID}`);
  sqlExec(`DELETE FROM wms_open_key_history WHERE app_id = ${APP_ID} OR request_id LIKE '${P}-%' OR request_id LIKE 'web-v70-%' OR id = ${KEY_HISTORY_ID}`);
  sqlExec(`DELETE FROM wms_open_rate_policy WHERE app_id = ${APP_ID} OR request_id LIKE '${P}-%' OR request_id LIKE 'web-v70-%'`);
  sqlExec(`DELETE FROM wms_open_sla_stat WHERE app_id = ${APP_ID} OR id = ${SLA_ID}`);
  sqlExec(`DELETE FROM wms_api_app WHERE app_code = '${APP_CODE}' OR id = ${API_APP_ID}`);
  sqlExec(`DELETE FROM wms_open_app WHERE app_code = '${APP_CODE}' OR id = ${APP_ID}`, true);
  sqlExec(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR id BETWEEN ${TXN_1} AND ${TXN_1 + 1}`);
  sqlExec(`DELETE FROM wms_inventory WHERE batch_no LIKE '${P}%' OR id IN (${INV_1},${INV_2})`);
  sqlExec(`DELETE FROM wms_location WHERE id IN (${LOC_1},${LOC_2})`);
  sqlExec(`DELETE FROM wms_sku WHERE id = ${SKU} AND sku_code = 'V70-UI-SKU'`);
  sqlExec(`DELETE FROM wms_warehouse.wms_request_log WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v70-%'`, true);
  sqlExec(`DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v70-%'`, true);
  sqlExec(`DELETE FROM sys_session WHERE token = '${UI_TOKEN}'`, true);
}

function fixture() {
  cleanup();
  const stat = statDate();
  const d120 = sqlRaw("SELECT DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 120 DAY), '%Y-%m-%d')")[0];
  const d3 = sqlRaw("SELECT DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 3 DAY), '%Y-%m-%d')")[0];
  sql(`INSERT INTO wms_sku (id, sku_code, sku_name, spec, unit, weight, is_batch, status, deleted)
       VALUES (${SKU}, 'V70-UI-SKU', 'V7.0 UI 专用SKU', 'E2E', '件', 0.5, 1, 1, 0)`);
  sql(`INSERT INTO wms_location
       (id, warehouse_id, zone_id, location_code, location_type, row_no, col_no, temp_zone, status, deleted) VALUES
       (${LOC_1}, ${WH}, ${ZONE}, '${P}-A-01-01', '横梁', 1, 1, 'NORMAL', 1, 0),
       (${LOC_2}, ${WH}, ${ZONE}, '${P}-A-01-02', '横梁', 1, 2, 'NORMAL', 1, 0)`);
  sql(`INSERT INTO wms_inventory
       (id, warehouse_id, owner_id, sku_id, location_id, batch_no, production_date, expiry_date,
        owner_type, qty_on_hand, qty_allocated, qty_locked, version, updated_at,
        create_time, update_time, create_by, update_by, deleted) VALUES
       (${INV_1}, ${WH}, ${OWNER}, ${SKU}, ${LOC_1}, '${P}-B1', '${d120}', '2028-01-01',
        'OWNED', 8, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
       (${INV_2}, ${WH}, ${OWNER}, ${SKU}, ${LOC_2}, '${P}-B2', '${d3}', '2028-02-01',
        'OWNED', 12, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0)`);
  sql(`INSERT INTO wms_inventory_txn
       (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
        qty_change, qty_before, qty_after, ref_order_no, operator_id, remark,
        created_at, create_time, update_time, create_by, update_by, deleted) VALUES
       (${TXN_1}, 'TXN-${P}-1', 'PUTAWAY', ${WH}, ${OWNER}, ${SKU}, ${LOC_2}, '${P}-B2',
        12, 0, 12, '${P}-INIT', 1, 'V7.0 UI 期初入库', NOW(), NOW(), NOW(), 1, 1, 0),
       (${TXN_1 + 1}, 'TXN-${P}-2', 'PICK', ${WH}, ${OWNER}, ${SKU}, ${LOC_2}, '${P}-B2',
        -4, 4, 0, '${P}-INIT', 1, 'V7.0 UI 期初拣货', NOW(), NOW(), NOW(), 1, 1, 0)`);
  sql(`INSERT INTO wms_metric_snapshot
       (id, stat_date, warehouse_id, owner_id, metric_code, metric_value, unit, source_formula, request_id, create_by)
       VALUES (${SUB_ID}, '${stat}', ${WH}, ${OWNER}, 'THROUGHPUT', 16.0000, '件',
        'V7.0 UI 固定对照快照', '${P}-seed', 'admin')`);
  sql(`INSERT INTO wms_analytics_subscription
       (id, task_no, report_code, scope, granularity, receiver, format, warehouse_id, owner_id, status, request_id, create_by)
       VALUES (${SUB_ID}, '${P}-SUB', 'INVENTORY_AGE', 'WAREHOUSE', 'DAILY', 'v70ui@wms.local', 'CSV',
        ${WH}, ${OWNER}, 'ENABLED', '${P}-seed', 'admin')`);
  sqlRaw(`INSERT INTO wms_open_app
          (id, app_code, app_name, app_type, app_key, app_secret, warehouse_id, callback_mode, status, deleted)
          VALUES (${APP_ID}, '${APP_CODE}', '${P} 开放应用', 'ERP', '${P}-AK-OLD', '${P}-SK-OLD', ${WH}, 'PULL', 1, 0)`);
  sql(`INSERT INTO wms_api_app
       (id, app_code, owner_id, rate_limit_per_min, scopes, status, deleted)
       VALUES (${API_APP_ID}, '${APP_CODE}', ${OWNER}, 60, 'OPEN_API', 1, 0)`);
  sql(`INSERT INTO wms_open_rate_policy
       (id, app_id, app_code, api_pattern, max_qps, window_sec, burst, enabled, priority, request_id, create_by)
       VALUES (${RATE_ID}, ${APP_ID}, '${APP_CODE}', '*', 60, 60, 10, 1, 100, '${P}-seed', 'admin')`);
  sql(`INSERT INTO wms_open_sla_stat
       (id, app_id, app_code, stat_date, api_pattern, total_calls, success_calls, fail_calls, avg_ms, p95_ms, sla_rate, target_rate, create_by)
       VALUES (${SLA_ID}, ${APP_ID}, '${APP_CODE}', '${stat}', '*', 200, 199, 1, 30.00, 90.00, 99.50, 99.00, 'admin')`);
  sql(`INSERT INTO wms_open_key_history
       (id, app_id, app_code, old_key_mask, new_key_mask, effective_from, grace_until, reason, created_by, request_id)
       VALUES (${KEY_HISTORY_ID}, ${APP_ID}, '${APP_CODE}', 'V70****old', 'V70****new',
        NOW(), DATE_ADD(NOW(), INTERVAL 24 HOUR), '${P} 初始化轮换', 'admin', '${P}-seed')`);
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
async function clickRowButton(rowText, label) {
  const r = await evaluate(`(() => {
    const row = [...document.querySelectorAll('.el-table__row')].find(x => x.getClientRects().length > 0 && (x.innerText || '').includes(${JSON.stringify(rowText)}));
    if (!row) return 'norow';
    const b = [...row.querySelectorAll('button')].find(x => (x.innerText || '').trim() === ${JSON.stringify(label)});
    if (!b) return 'nobtn';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `在「${rowText}」行点击「${label}」（${r}）`);
  await sleep(500);
}
async function clickTab(label) {
  const r = await evaluate(`(() => {
    const t = [...document.querySelectorAll('.el-tabs__item')].find(x =>
      (x.innerText || '').trim().includes(${JSON.stringify(label)}) && x.offsetParent !== null);
    if (!t) return 'notfound'; t.click(); return 'ok';
  })()`);
  ok(r === 'ok', `切到页签「${label}」（${r}）`);
  await sleep(450);
}
async function setInput(placeholder, value) {
  const r = await evaluate(`(() => {
    const el = [...document.querySelectorAll('input')].find(x => x.placeholder === ${JSON.stringify(placeholder)} && x.offsetParent !== null);
    if (!el) return 'notfound';
    const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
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
    const t = await evaluate('(document.body.innerText || "")');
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
    source: `try { localStorage.setItem('token', ${JSON.stringify(UI_TOKEN)});
      localStorage.setItem('username', 'admin');
      localStorage.setItem('perms', JSON.stringify(['*:*:*'])); } catch (e) {}`,
  });
}

async function mainRun() {
  console.log(`V7.0 UI e2e START run=${RUN}`);
  fixture();
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${UI_TOKEN}', 'admin', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  const snapBefore = num(`SELECT COUNT(*) FROM wms_metric_snapshot`);
  const keyBefore = num(`SELECT COUNT(*) FROM wms_open_key_history`);
  await startBrowser();

  // ---- 页面一：经营指标与多维看板 ----
  await navigate('/v70/metrics', 'V7.0 经营指标与多维看板');
  ok((await evaluate('document.body.innerText')).includes('7 项指标统一取自'), '指标页展示统一口径说明');
  ok((await evaluate('document.body.innerText')).includes('THROUGHPUT'), '指标字典展示吞吐指标');
  ok((await evaluate('document.body.innerText')).includes('OWNER_BILLING_SUMMARY'), '指标字典展示货主账单汇总');
  ok((await evaluate('document.body.innerText')).includes('A4 打印兼容'), '指标页含 A4 打印兼容标识');
  ok((await evaluate('!!document.styleSheets.length')), '指标页样式表已加载');
  await clickButton('口径字典');
  await clickButton('查询快照');
  await clickButton('刷新看板');
  await setInput('统计日期(yyyy-MM-dd)', statDate());
  await setCompData('V70Metrics', { q: { statDate: statDate(), warehouseId: WH, ownerId: OWNER, metricCode: '' } });
  await clickButton('生成指标快照');
  await waitToast('已生成 7 项统一指标快照', '页面提示快照生成成功');
  eqDb('7', `SELECT COUNT(*) FROM wms_metric_snapshot WHERE stat_date='${statDate()}' AND warehouse_id=${WH} AND owner_id=${OWNER}`, '页面生成 7 项统一指标快照');
  ok(num(`SELECT COUNT(*) FROM wms_metric_snapshot`) > snapBefore, '快照入库条数增加');
  eqDb('16', `SELECT metric_value FROM wms_metric_snapshot WHERE stat_date='${statDate()}' AND warehouse_id=${WH} AND owner_id=${OWNER} AND metric_code='THROUGHPUT'`, '吞吐口径=12+4=16');
  await clickButton('守卫核验');
  await waitToast('守卫核验通过', '页面守卫核验通过');
  await clickButton('导出 CSV');
  await waitToast('只读导出', '页面只读 CSV 导出');

  // ---- 页面二：报表订阅与导出任务 ----
  await navigate('/v70/subscription', 'V7.0 报表订阅与导出任务');
  ok((await evaluate('document.body.innerText')).includes('ENABLED') || (await evaluate('document.body.innerText')).includes('已启用'), '订阅页展示中文状态穷举');
  ok((await evaluate('document.body.innerText')).includes('模拟异步生成'), '订阅页展示模拟异步生成');
  ok((await evaluate('document.body.innerText')).includes('A4 打印兼容'), '订阅页含 A4 打印兼容标识');
  await clickButton('查询任务');
  await setCompData('V70Subscription', {
    form: { id: null, reportCode: 'TURNOVER_RATE', scope: 'OWNER', granularity: 'WEEKLY',
      receiver: `${P}@wms.local`, format: 'CSV' }
  });
  await clickButton('保存订阅');
  await waitToast('订阅任务已保存', '页面保存订阅成功');
  eqDb(`${P}@wms.local`, `SELECT receiver FROM wms_analytics_subscription WHERE receiver='${P}@wms.local'`, '订阅任务落库');
  await clickRowButton(`${P}@wms.local`, '暂停');
  await waitToast('已暂停', '页面暂停订阅');
  eqDb('PAUSED', `SELECT status FROM wms_analytics_subscription WHERE receiver='${P}@wms.local'`, '订阅暂停落库 PAUSED');
  await clickRowButton(`${P}@wms.local`, '启用');
  await waitToast('已启用', '页面启用订阅');
  await clickRowButton(`${P}@wms.local`, '模拟异步生成');
  await waitToast('ENABLED→RUNNING→DONE', '页面模拟异步生成走通状态机');
  eqDb('DONE', `SELECT status FROM wms_analytics_subscription WHERE receiver='${P}@wms.local'`, '订阅状态落库 DONE');
  await clickButton('导出 CSV');

  // ---- 页面三：开放平台治理 ----
  await navigate('/v70/openapi', 'V7.0 开放平台治理');
  ok((await evaluate('document.body.innerText')).includes('密钥轮换'), '开放治理页含密钥轮换');
  ok((await evaluate('document.body.innerText')).includes('掩码不回显明文'), '开放治理页含掩码安全说明');
  ok((await evaluate('document.body.innerText')).includes('A4 打印兼容'), '开放治理页含 A4 打印兼容标识');
  ok((await evaluate('document.body.innerText')).includes('限流策略'), '开放治理页含限流策略页签');
  ok((await evaluate('document.body.innerText')).includes('SLA 与应用健康'), '开放治理页含 SLA 页签');
  await setCompData('V70Openapi', { rot: { appId: APP_ID, reason: `${P} UI 轮换`, graceHours: '36' } });
  await clickButton('执行密钥轮换');
  await waitToast('密钥已轮换', '页面密钥轮换成功');
  eqDb(String(keyBefore + 1), `SELECT COUNT(*) FROM wms_open_key_history`, '密钥轮换历史只追加 1 行');
  eqDb(`${P} UI 轮换`, `SELECT reason FROM wms_open_key_history WHERE reason='${P} UI 轮换'`, '轮换原因落库');
  await clickButton('查询轮换历史');
  await clickButton('导出轮换历史 CSV');

  await clickTab('限流策略');
  await setCompData('V70Openapi', {
    rateForm: { id: null, appId: APP_ID, apiPattern: '/wms/open/inbound*',
      maxQps: '32', windowSec: '30', burst: '5', priority: '40' }
  });
  await clickButton('保存策略');
  await waitToast('限流策略已热更新', '页面限流策略热更新');
  eqDb('32', `SELECT max_qps FROM wms_open_rate_policy WHERE app_id=${APP_ID} AND api_pattern='/wms/open/inbound*'`, '限流策略零 DDL 落库');
  await clickButton('解析生效策略');
  await waitToast('生效策略来源', '页面解析生效策略');
  await clickRowButton(APP_CODE, '停用策略');
  await waitToast('限流策略已停用', '页面停用限流策略');

  await clickTab('SLA 与应用健康');
  await clickButton('刷新健康分');
  await clickButton('计算 SLA 达成率');
  await waitToast('SLA 达成率 99.5%', '页面计算 SLA 达成率');
  await clickRowButton(APP_CODE, '停用应用');
  await waitToast('已切换为「停用」', '页面停用应用');
  eqDb('0', `SELECT status FROM wms_open_app WHERE id=${APP_ID}`, '应用停用落库');
  eqDb('0', `SELECT status FROM wms_api_app WHERE id=${API_APP_ID}`, '调用方状态同步停用');
  await clickRowButton(APP_CODE, '启用应用');
  await waitToast('已切换为「启用」', '页面启用应用');
  eqDb('1', `SELECT status FROM wms_open_app WHERE id=${APP_ID}`, '应用重新启用落库');
  await clickButton('导出 SLA CSV');

  cleanup();
  console.log(`\nV7.0 UI 结果：${checks}/${checks} 断言通过`);
  shutdown(0);
}

mainRun().catch((e) => {
  console.error(`\nV7.0 UI 失败：${e.message}（累计断言 ${checks}，失败 ${failures}）`);
  try { cleanup(); } catch { /* ignore */ }
  shutdown(1);
});
