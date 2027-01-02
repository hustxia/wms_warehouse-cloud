#!/usr/bin/env node
/**
 * WMS V7.1 前端页面交互端到端验证（沿用 V5.4 示范口径，自建自清）。
 * 真浏览器打开 /v71/tolerance、/v71/repick、/v71/health、/v71/advice、/v71/health-board，
 * 走通三域核心闭环：
 *   入库域：新增容差规则（零 DDL）、执行容差校验（只追加决策日志）、规则生效/失效；
 *   出库域：登记短拣 → CREATED → 派工 ASSIGNED → 完成 DONE（订单状态不变）；
 *   库存域：健康度评分、按日快照重算、补货建议生成与确认（只建 CREATED 补货任务）、只读 CSV 导出。
 * 夹具按前缀 `V71-UI-<run>` 自建自清；自建 UI_TOKEN，不删调用方 TOKEN。
 * 运行前：TOKEN=... node scripts/e2e-v71-ui.mjs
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
const P = `V71-UI-${RUN}`;
const UI_TOKEN = `v71-ui-${RUN}`;

// 入库夹具
const IN_WH = 710001, IN_OWNER = 710001, IN_SUPPLIER = 710001, IN_SKU = 710001;
const IN_LOC = 710001, IN_ORDER_ID = 7100001, IN_ITEM_ID = 7100001;
// 出库夹具
const OUT_WH = 720001, OUT_OWNER = 720001, OUT_SKU = 720001, OUT_LOC = 720001;
const OUT_ORDER_ID = 7200001, OUT_ITEM_ID = 7200001, OUT_PICK_ID = 7200001;
const OUT_PICK_NO = `${P}-PICK`;
// 库存夹具
const INV_WH = 730001, INV_OWNER = 730001;
const INV_SKU_1 = 730001, INV_SKU_2 = 730002;
const INV_LOC_1 = 730001, INV_LOC_2 = 730002, ZONE = 1002;
const INV_ID_1 = 730101, INV_ID_2 = 730102, INV_ID_3 = 730103;
const TXN_ID_1 = 730401, TXN_ID_2 = 730402;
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
const profileDir = resolve(tmpdir(), `v71-ui-${Date.now()}`);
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
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 32 * 1024 * 1024 })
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
  // 入库域
  sqlExec(`DELETE FROM wms_receive_tolerance WHERE request_id LIKE '${P}-%' OR rule_name LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_receive_tolerance_log WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v71-%'`);
  sqlExec(`DELETE FROM wms_inbound_order_item WHERE order_id = ${IN_ORDER_ID}`);
  sqlExec(`DELETE FROM wms_inbound_order WHERE id = ${IN_ORDER_ID}`);
  sqlExec(`DELETE FROM wms_location WHERE id = ${IN_LOC}`);
  sqlExec(`DELETE FROM wms_sku WHERE id = ${IN_SKU}`);
  // 出库域
  sqlExec(`DELETE FROM wms_repick_task WHERE request_id LIKE '${P}-%' OR order_no LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_pick_task WHERE order_id = ${OUT_ORDER_ID}`);
  sqlExec(`DELETE FROM wms_outbound_order_item WHERE order_id = ${OUT_ORDER_ID}`);
  sqlExec(`DELETE FROM wms_outbound_order WHERE id = ${OUT_ORDER_ID}`);
  sqlExec(`DELETE FROM wms_location WHERE id = ${OUT_LOC}`);
  sqlExec(`DELETE FROM wms_sku WHERE id = ${OUT_SKU}`);
  // 库存域
  sqlExec(`DELETE FROM wms_inventory_health_snapshot WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v71-%' OR (warehouse_id = ${INV_WH} AND sku_id IN (${INV_SKU_1},${INV_SKU_2}))`);
  sqlExec(`DELETE FROM wms_replenish_advice WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v71-%' OR (warehouse_id = ${INV_WH} AND sku_id IN (${INV_SKU_1},${INV_SKU_2}))`);
  sqlExec(`DELETE FROM wms_replenish_task WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v71-%' OR (warehouse_id = ${INV_WH} AND owner_id = ${INV_OWNER} AND sku_id IN (${INV_SKU_1},${INV_SKU_2}))`);
  sqlExec(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR id IN (${TXN_ID_1},${TXN_ID_2})`);
  sqlExec(`DELETE FROM wms_inventory WHERE batch_no LIKE '${P}%'`);
  sqlExec(`DELETE FROM wms_location WHERE id IN (${INV_LOC_1},${INV_LOC_2})`);
  sqlExec(`DELETE FROM wms_sku WHERE id IN (${INV_SKU_1},${INV_SKU_2})`);
  // 幂等日志与会话
  sqlExec(`DELETE FROM wms_request_log WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v71-%'`);
  sqlExec(`DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v71-%'`, true);
  sqlExec(`DELETE FROM sys_session WHERE token = '${UI_TOKEN}'`, true);
}

function fixture() {
  cleanup();
  const stat = statDate();
  const d150 = sqlRaw("SELECT DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 150 DAY), '%Y-%m-%d')")[0];
  const d10 = sqlRaw("SELECT DATE_FORMAT(DATE_ADD(CURDATE(), INTERVAL 10 DAY), '%Y-%m-%d')")[0];
  const d200 = sqlRaw("SELECT DATE_FORMAT(DATE_ADD(CURDATE(), INTERVAL 200 DAY), '%Y-%m-%d')")[0];
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${UI_TOKEN}', 'admin', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);

  // ---- 入库夹具 ----
  sql(`INSERT INTO wms_sku (id, sku_code, sku_name, spec, unit, weight, is_batch, status, deleted)
       VALUES (${IN_SKU}, '${P}-IN-SKU', 'V7.1 UI 入库SKU', 'E2E', '件', 0.5, 0, 1, 0)`);
  sql(`INSERT INTO wms_location
       (id, warehouse_id, zone_id, location_code, location_type, row_no, col_no, temp_zone, status, deleted)
       VALUES (${IN_LOC}, ${IN_WH}, ${ZONE}, '${P}-IN-LOC', '横梁', 1, 1, 'NORMAL', 1, 0)`);
  sql(`INSERT INTO wms_inbound_order
       (id, order_no, order_type, warehouse_id, owner_id, supplier_id, status, deleted)
       VALUES (${IN_ORDER_ID}, '${P}-IN', 'PURCHASE', ${IN_WH}, ${IN_OWNER}, ${IN_SUPPLIER}, 'RECEIVED', 0)`);
  sql(`INSERT INTO wms_inbound_order_item
       (id, order_id, line_no, sku_id, batch_no, expected_qty, received_qty, putaway_qty, location_id, status, deleted)
       VALUES (${IN_ITEM_ID}, ${IN_ORDER_ID}, 1, ${IN_SKU}, '${P}-B1', 100, 0, 0, ${IN_LOC}, 'RECEIVED', 0)`);

  // ---- 出库夹具 ----
  sql(`INSERT INTO wms_sku (id, sku_code, sku_name, spec, unit, weight, is_batch, status, deleted)
       VALUES (${OUT_SKU}, '${P}-OUT-SKU', 'V7.1 UI 出库SKU', 'E2E', '件', 0.5, 0, 1, 0)`);
  sql(`INSERT INTO wms_location
       (id, warehouse_id, zone_id, location_code, location_type, row_no, col_no, temp_zone, status, deleted)
       VALUES (${OUT_LOC}, ${OUT_WH}, ${ZONE}, '${P}-OUT-LOC', '横梁', 1, 1, 'NORMAL', 1, 0)`);
  sql(`INSERT INTO wms_outbound_order
       (id, order_no, order_type, warehouse_id, owner_id, customer_id, carrier, status, deleted)
       VALUES (${OUT_ORDER_ID}, '${P}-OUT', 'SALE', ${OUT_WH}, ${OUT_OWNER}, ${OUT_OWNER}, '${P}-CAR', 'PICKING', 0)`);
  sql(`INSERT INTO wms_outbound_order_item
       (id, order_id, line_no, sku_id, batch_no, order_qty, allocated_qty, picked_qty, shipped_qty, status, deleted)
       VALUES (${OUT_ITEM_ID}, ${OUT_ORDER_ID}, 1, ${OUT_SKU}, '${P}-B1', 100, 60, 60, 0, 'PARTIAL', 0)`);
  sql(`INSERT INTO wms_pick_task
       (id, task_no, order_id, item_id, sku_id, location_id, batch_no, wave_no, task_qty, picked_qty,
        status, assignee_id, owner_id, deleted)
       VALUES (${OUT_PICK_ID}, '${OUT_PICK_NO}', ${OUT_ORDER_ID}, ${OUT_ITEM_ID}, ${OUT_SKU}, ${OUT_LOC},
        '${P}-B1', '${P}-WAVE', 40, 0, 'ASSIGNED', 10002, ${OUT_OWNER}, 0)`);

  // ---- 库存夹具 ----
  sqlRaw(`INSERT INTO wms_sku (id, sku_code, sku_name, spec, unit, weight, is_batch, status, deleted) VALUES
    (${INV_SKU_1}, '${P}-INV-SKU1', 'V7.1 UI 健康度SKU1', 'E2E', '件', 0.5, 0, 1, 0),
    (${INV_SKU_2}, '${P}-INV-SKU2', 'V7.1 UI 健康度SKU2', 'E2E', '件', 0.5, 0, 1, 0)`);
  sql(`INSERT INTO wms_location
       (id, warehouse_id, zone_id, location_code, location_type, row_no, col_no, temp_zone, status, deleted) VALUES
       (${INV_LOC_1}, ${INV_WH}, ${ZONE}, '${P}-L1', '横梁', 1, 1, 'NORMAL', 1, 0),
       (${INV_LOC_2}, ${INV_WH}, ${ZONE}, '${P}-L2', '横梁', 1, 2, 'NORMAL', 1, 0)`);
  sql(`INSERT INTO wms_inventory
       (id, warehouse_id, owner_id, sku_id, location_id, batch_no, production_date, expiry_date,
        owner_type, qty_on_hand, qty_allocated, qty_locked, version, updated_at,
        create_time, update_time, create_by, update_by, deleted) VALUES
       (${INV_ID_1}, ${INV_WH}, ${INV_OWNER}, ${INV_SKU_1}, ${INV_LOC_1}, '${P}-B1', '${d150}', '${d10}',
        'OWNED', 10, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
       (${INV_ID_2}, ${INV_WH}, ${INV_OWNER}, ${INV_SKU_1}, ${INV_LOC_2}, '${P}-B2', '${stat}', '${d200}',
        'OWNED', 5, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
       (${INV_ID_3}, ${INV_WH}, ${INV_OWNER}, ${INV_SKU_2}, ${INV_LOC_1}, '${P}-B3', '${stat}', '${d200}',
        'OWNED', 5, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0)`);
  sql(`INSERT INTO wms_inventory_txn
       (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
        qty_change, qty_before, qty_after, ref_order_no, create_by, create_time, deleted) VALUES
       (${TXN_ID_1}, '${P}-TXN1', 'PICK', ${INV_WH}, ${INV_OWNER}, ${INV_SKU_1}, ${INV_LOC_1}, '${P}-B1',
        -300, 300, 0, '${P}-OUT1', 1, NOW(), 0),
       (${TXN_ID_2}, '${P}-TXN2', 'PICK', ${INV_WH}, ${INV_OWNER}, ${INV_SKU_2}, ${INV_LOC_1}, '${P}-B3',
        -300, 300, 0, '${P}-OUT2', 1, NOW(), 0)`);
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
  // fixed 弹窗内按钮 offsetParent 可能为 null，用 getClientRects().length 判可见
  const r = await evaluate(`(() => {
    const scopeSel = ${JSON.stringify(scope)};
    const roots = scopeSel === 'body' ? [document.body]
      : [...document.querySelectorAll(scopeSel)].filter(x => x.getClientRects().length > 0);
    for (const root of roots) {
      const b = [...root.querySelectorAll('button')].find(x =>
        (x.innerText || '').trim() === ${JSON.stringify(label)} && x.getClientRects().length > 0);
      if (b) { b.click(); return 'ok'; }
    }
    return 'notfound';
  })()`);
  ok(r === 'ok', `点击按钮「${label}」（${r}）`);
  await sleep(550);
}
async function clickRowButton(rowText, label) {
  const r = await evaluate(`(() => {
    const row = [...document.querySelectorAll('.el-table__row')].find(x =>
      x.getClientRects().length > 0 && (x.innerText || '').includes(${JSON.stringify(rowText)}));
    if (!row) return 'norow';
    const b = [...row.querySelectorAll('button')].find(x => (x.innerText || '').trim() === ${JSON.stringify(label)});
    if (!b) return 'nobtn';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `在「${rowText}」行点击「${label}」（${r}）`);
  await sleep(550);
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
    const patch = (obj, src) => Object.entries(src).forEach(([k, v]) => {
      if (v && typeof v === 'object' && !Array.isArray(v) && obj[k] && typeof obj[k] === 'object') patch(obj[k], v);
      else hit.$set(obj, k, v);
    });
    patch(hit, ${JSON.stringify(values)});
    return 'ok';
  })()`);
  ok(r === 'ok', `${compName} 表单已填写（${r}）`);
  await sleep(250);
}
async function waitToast(part, label) {
  const end = Date.now() + 12000;
  while (Date.now() < end) {
    const t = await evaluate('(document.body.innerText || "")');
    if (t.includes(part)) { ok(true, label); return; }
    await sleep(250);
  }
  ok(false, label + '（未看到提示「' + part + '」）');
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
    if (m.id && pending.has(m.id)) {
      const p = pending.get(m.id); pending.delete(m.id);
      m.error ? p.reject(new Error(m.error.message)) : p.resolve(m.result);
    }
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
  console.log(`V7.1 UI e2e START run=${RUN}`);
  fixture();
  const invTxnBefore = num(`SELECT COUNT(*) FROM wms_inventory_txn`);
  await startBrowser();

  // ---- 页面一：收货容差配置与校验 ----
  await navigate('/v71/tolerance', 'V7.1 收货容差配置与校验');
  ok((await evaluate('document.body.innerText')).includes('F-02 收货容差校验'), '容差页展示 F-02 试算区');
  await clickButton('新增容差规则');
  await waitFor(`document.body.innerText.includes('新增容差规则（零 DDL）')`, '新增容差规则弹窗');
  await setCompData('V71ReceiveTolerance', {
    form: { ruleName: `${P}-超收10%提示`, scopeType: 'SKU', skuId: IN_SKU,
      overRatio: '10', underRatio: '5', block: 0, status: 'ENABLED', remark: 'V7.1 UI 规则' }
  });
  await clickButton('保存', '.el-dialog');
  await waitToast('容差规则已新增（零 DDL）', '页面新增容差规则成功');
  eqDb('1', `SELECT COUNT(*) FROM wms_receive_tolerance WHERE rule_name='${P}-超收10%提示'`, '容差规则落库 1 行');
  eqDb('10', `SELECT over_ratio FROM wms_receive_tolerance WHERE rule_name='${P}-超收10%提示'`, '超收容差落库 10%');
  await clickButton('执行容差校验');
  await setCompData('V71ReceiveTolerance', {
    chk: { orderId: IN_ORDER_ID, itemId: IN_ITEM_ID, expectedQty: '100', alreadyReceived: '0', receivedQty: '105' }
  });
  await clickButton('执行容差校验');
  const checkText = await evaluate('document.body.innerText');
  ok(checkText.includes('决策：') && checkText.includes('容差上下限：'), '容差校验结果卡片回显决策与上下限');
  eqDb('WARN', `SELECT decision FROM wms_receive_tolerance_log WHERE order_no='${P}-IN' ORDER BY id DESC LIMIT 1`, '容差决策日志只追加 WARN');
  eqDb('10', `SELECT over_ratio FROM wms_receive_tolerance_log WHERE order_no='${P}-IN' ORDER BY id DESC LIMIT 1`, '决策日志命中 10% 容差规则');
  await clickRowButton(`${P}-超收10%提示`, '失效');
  eqDb('DISABLED', `SELECT status FROM wms_receive_tolerance WHERE rule_name='${P}-超收10%提示'`, '规则状态失效落库');
  await clickRowButton(`${P}-超收10%提示`, '生效');
  eqDb('ENABLED', `SELECT status FROM wms_receive_tolerance WHERE rule_name='${P}-超收10%提示'`, '规则状态生效落库');

  // ---- 页面二：短拣确认与补拣闭环 ----
  await navigate('/v71/repick', 'V7.1 短拣确认与补拣闭环');
  await clickButton('登记短拣');
  await waitFor(`document.body.innerText.includes('确认短拣（登记短拣量并生成补拣任务）')`, '短拣弹窗');
  await setCompData('V71OutboundRepick', {
    confirmForm: { pickTaskNo: OUT_PICK_NO, shortQty: '5', repickQty: '5',
      shortReason: 'SHORT_PICK', remark: `${P} UI 短拣` }
  });
  await clickButton('确认短拣', '.el-dialog');
  await waitToast('短拣已确认，补拣任务', '页面确认短拣成功');
  eqDb('1', `SELECT COUNT(*) FROM wms_repick_task WHERE pick_task_no='${OUT_PICK_NO}'`, '补拣任务落库 1 行');
  eqDb('CREATED', `SELECT status FROM wms_repick_task WHERE pick_task_no='${OUT_PICK_NO}'`, '补拣任务初始 CREATED');
  const repickNo = sqlOne(`SELECT repick_no FROM wms_repick_task WHERE pick_task_no='${OUT_PICK_NO}'`);
  await clickRowButton(repickNo, '派工');
  await waitFor(`document.body.innerText.includes('补拣派工（待派工 → 补拣中）')`, '派工弹窗');
  await setCompData('V71OutboundRepick', {
    assignForm: { repickNo, assigneeId: 10002, assigneeName: 'picker1' }
  });
  await clickButton('确认派工', '.el-dialog');
  await waitToast('已派工：' + repickNo, '页面派工成功');
  eqDb('ASSIGNED', `SELECT status FROM wms_repick_task WHERE repick_no='${repickNo}'`, '补拣任务跃迁 ASSIGNED');
  await clickRowButton(repickNo, '完成');
  await clickButton('确定', '.el-message-box');
  await waitToast('补拣任务已完成：' + repickNo, '页面完成补拣');
  eqDb('DONE', `SELECT status FROM wms_repick_task WHERE repick_no='${repickNo}'`, '补拣任务跃迁 DONE');
  eqDb('PICKING', `SELECT status FROM wms_outbound_order WHERE id=${OUT_ORDER_ID}`, '缺货/补拣全程不改出库单状态');

  // ---- 页面三：健康度评分、快照、补货建议与只读 CSV ----
  await navigate('/v71/health', 'V7.1 库存健康度');
  await setCompData('V71InventoryHealth', { q: { warehouseId: INV_WH } });
  await clickButton('计算评分(F-01)');
  await clickButton('按日重算快照(F-02)');
  await waitToast('快照已重算 2 行', '页面按日重算快照成功');
  eqDb('2', `SELECT COUNT(*) FROM wms_inventory_health_snapshot WHERE warehouse_id=${INV_WH} AND snapshot_date='${statDate()}'`, '当日健康快照 2 行');
  eqDb('RISK', `SELECT grade FROM wms_inventory_health_snapshot WHERE warehouse_id=${INV_WH} AND sku_id=${INV_SKU_1} AND snapshot_date='${statDate()}'`, 'SKU1 评分 50 判 RISK');

  await navigate('/v71/advice', 'V7.1 补货建议与确认闭环');
  await setCompData('V71ReplenishAdvice', { gen: { warehouseId: INV_WH, safetyDays: 7, windowDays: 30 } });
  await clickButton('生成建议(F-03)');
  await waitToast('生成建议 2 条', '页面生成 2 条补货建议');
  eqDb('2', `SELECT COUNT(*) FROM wms_replenish_advice WHERE warehouse_id=${INV_WH} AND advice_date='${statDate()}'`, '补货建议落库 2 行');
  eqDb('55', `SELECT suggest_qty FROM wms_replenish_advice WHERE warehouse_id=${INV_WH} AND sku_id=${INV_SKU_1}`, 'SKU1 建议量 = 70 - 15 = 55');
  await clickRowButton(`${INV_WH} / ${INV_OWNER} / ${INV_SKU_1}`, '确认生成任务');
  await waitFor(`document.body.innerText.includes('确认补货建议（只生成补货任务，不执行补货、不改库存数量）')`, '确认建议弹窗');
  await clickButton('确认并生成补货任务', '.el-dialog');
  await waitToast('已确认，补货任务', '页面确认补货建议成功');
  eqDb('CREATED', `SELECT status FROM wms_replenish_task WHERE warehouse_id=${INV_WH} AND sku_id=${INV_SKU_1}`, '仅生成 CREATED 补货任务');
  eqDb('10', `SELECT qty_on_hand FROM wms_inventory WHERE id=${INV_ID_1}`, '确认后源库存数量不变');

  await navigate('/v71/health-board', 'V7.1 健康度看板与只读导出');
  await clickButton('导出健康度 CSV');
  await waitToast('只读导出', '页面只读健康度 CSV 导出');
  await clickButton('打印(A4)');
  eqDb(String(invTxnBefore), `SELECT COUNT(*) FROM wms_inventory_txn`, 'V7.1 UI 全程零库存流水变化');

  cleanup();
  console.log(`\nV7.1 UI 结果：${checks}/${checks} 断言通过`);
  shutdown(0);
}

mainRun().catch((e) => {
  console.error(`\nV7.1 UI 失败：${e.message}（累计断言 ${checks}，失败 ${failures}）`);
  try { cleanup(); } catch { /* ignore */ }
  shutdown(1);
});
