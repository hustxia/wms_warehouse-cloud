#!/usr/bin/env node
/**
 * WMS V5.4 前端页面交互端到端验证（S8）。
 * 真浏览器打开 wms-web 三页（增值与组合加工 / 越库与直通 / 寄售与 VMI），通过页面按钮 / 弹窗走通：
 *   增值工单：新建 LABEL → 开始 → 完工（按件收费落库）；新建 KIT → 开始 → 完工（一减一增两条流水）；
 *   明细弹窗（耗料/收费）、收费明细页签；生产成品入库 / 生产领料 / MES 领退料与幂等重放；
 *   越库任务：新建 CROSS_DOCK → 确认完成（location_id=0 一进一出、库存归零）；
 *   直通任务：校验集货位必填提示 → 新建 FLOW_THROUGH → 取消；
 *   寄售 VMI：寄售入库 → 寄售库存页 normalAvailable=0 → 寄售出库 → 寄售台账只追加 → 生产与 MES 页签。
 * 夹具按批次前缀 `V54-UI-<run>` 自建自清，不触碰种子与既有 e2e 数据。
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
const P = `V54-UI-${RUN}`;
// 自建独立 UI 会话：不能删除或复用调用方传入的 TOKEN，否则 verify.sh 后续 UI 脚本会被重定向到登录页
const UI_TOKEN = `v54-ui-${RUN}`;

// ---- 固定夹具常量 ----
const WH = 1001, ZONE = 1002, OWNER = 1001, SKU_TEE = 1001, SKU_BAG = 1002;
const LOC1 = 548001, LOC2 = 548002, LOC3 = 548003, LOC4 = 548004, LOC5 = 548005, LOC6 = 548006;
const INV_MAT = 548301, INV_KIT = 548302, INV_ISSUE = 548303;
const TXN1 = 548401;
const ORD_IN_DOCK = 548201, ORD_OUT_DOCK = 548202, ORD_OUT_VAS = 548203, ORD_IN_FLOW = 548204, ORD_OUT_FLOW = 548205;
const ITM_IN_DOCK = 548231, ITM_OUT_DOCK = 548232, ITM_OUT_VAS = 548233, ITM_IN_FLOW = 548234, ITM_OUT_FLOW = 548235;
const IN_DOCK_NO = `${P}-IN-DOCK`, OUT_DOCK_NO = `${P}-OUT-DOCK`, OUT_VAS_NO = `${P}-OUT-VAS`;
const IN_FLOW_NO = `${P}-IN-FLOW`, OUT_FLOW_NO = `${P}-OUT-FLOW`;
const BATCH_MAT = `${P}-MAT`, BATCH_KIT = `${P}-KIT`, BATCH_ISSUE = `${P}-ISSUE`,
  BATCH_CONS = `${P}-CONS`, BATCH_DOCK = `${P}-DOCK`, BATCH_FLOW = `${P}-FLOW`;
const INV_IDS = [INV_MAT, INV_KIT, INV_ISSUE];
const LOC_IDS = [LOC1, LOC2, LOC3, LOC4, LOC5, LOC6];
const ORD_IDS = [ORD_IN_DOCK, ORD_OUT_DOCK, ORD_OUT_VAS, ORD_IN_FLOW, ORD_OUT_FLOW];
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
const profileDir = resolve(tmpdir(), `v54-ui-${Date.now()}`);
let child = null, ws = null, checks = 0, failures = 0;
let send = null;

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
function execSql(sql, raw) {
  const q = raw ? sql : qualifyInv(sql);
  try {
    const out = execFileSync(MYSQL_BIN,
      [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
        '-e', q, DB_NAME],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });
    return out.replace(/\r/g, '').split(/\r?\n/).map((x) => x.trim()).filter(Boolean);
  } catch (e) {
    const detail = String(e.stderr || e.message || '')
      .split('\n').filter((l) => l && !l.includes('Using a password')).slice(0, 4).join(' | ');
    throw new Error(`SQL 失败：${detail}\n${q.slice(0, 240)}`);
  }
}
const sql = (q) => execSql(q, false);
const sqlRaw = (q) => execSql(q, true);
function sqlOne(q) { const r = sql(q); return r.length ? r[0] : ''; }
function sqlRawOne(q) { const r = sqlRaw(q); return r.length ? r[0] : ''; }
function sqlExec(q, raw) { try { execSql(q, raw); } catch { /* ignore */ } }
const num = (q) => Number(sqlOne(q) || 0);
const qtyOf = (id) => num(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${id}`);
const txnCount = (type, refNo) => num(`SELECT COUNT(*) FROM wms_inventory_txn WHERE deleted = 0 AND txn_type = '${type}' AND ref_order_no = '${refNo}'`);

function cleanup() {
  sqlExec(`DELETE FROM wms_mes_material_log WHERE request_id LIKE 'web-v54-ui-%' OR mes_no LIKE 'V54-UI-%'`);
  sqlExec(`DELETE FROM wms_consignment_ledger WHERE remark LIKE 'V54-UI-%' OR ref_order_no LIKE 'V54-UI-%'`);
  sqlExec(`DELETE FROM wms_vas_charge WHERE remark LIKE 'V54-UI-%'`);
  sqlExec(`DELETE FROM wms_vas_material WHERE remark LIKE 'V54-UI-%'`);
  sqlExec(`DELETE FROM wms_vas_work_order WHERE request_id LIKE 'web-v54-ui-%' OR remark LIKE 'V54-UI-%' OR ref_order_no LIKE 'V54-UI-%'`);
  sqlExec(`DELETE FROM wms_crossdock_task WHERE request_id LIKE 'web-v54-ui-%' OR remark LIKE 'V54-UI-%' OR inbound_order_no LIKE '${P}%'`);
  sqlExec(`DELETE FROM wms_allocation WHERE order_id IN (${ORD_IDS.join(',')})`);
  sqlExec(`DELETE FROM wms_outbound_order_item WHERE order_id IN (${ORD_IDS.join(',')}) OR order_id IN (SELECT id FROM wms_outbound_order WHERE ref_no LIKE 'V54-UI-%')`);
  sqlExec(`DELETE FROM wms_outbound_order WHERE id IN (${ORD_IDS.join(',')}) OR order_no LIKE '${P}%' OR ref_no LIKE 'V54-UI-%'`);
  sqlExec(`DELETE FROM wms_inbound_order_item WHERE order_id IN (${ORD_IDS.join(',')}) OR order_id IN (SELECT id FROM wms_inbound_order WHERE ref_no LIKE 'V54-UI-%')`);
  sqlExec(`DELETE FROM wms_inbound_order WHERE id IN (${ORD_IDS.join(',')}) OR order_no LIKE '${P}%' OR ref_no LIKE 'V54-UI-%'`);
  sqlExec(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE 'V54-UI-%' OR ref_order_no LIKE 'V54-UI-%' OR id BETWEEN 548401 AND 548409`);
  sqlExec(`DELETE FROM wms_inventory WHERE batch_no LIKE 'V54-UI-%' OR id IN (${INV_IDS.join(',')})`);
  sqlExec(`DELETE FROM wms_location WHERE id IN (${LOC_IDS.join(',')})`);
  sqlExec(`DELETE FROM wms_warehouse.wms_request_log WHERE request_id LIKE 'web-v54-ui-${RUN}-%'`, true);
  sqlExec(`DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE 'web-v54-ui-${RUN}-%'`, true);
  sqlExec(`DELETE FROM sys_session WHERE token = '${UI_TOKEN}'`, true);
}

function fixture() {
  cleanup();
  sql(`INSERT INTO wms_location (id, warehouse_id, zone_id, location_code, location_type, status, deleted) VALUES
    (${LOC1}, ${WH}, ${ZONE}, '${P}-L1', 'STORAGE', 1, 0),
    (${LOC2}, ${WH}, ${ZONE}, '${P}-L2', 'STORAGE', 1, 0),
    (${LOC3}, ${WH}, ${ZONE}, '${P}-L3', 'STORAGE', 1, 0),
    (${LOC4}, ${WH}, ${ZONE}, '${P}-L4', 'STORAGE', 1, 0),
    (${LOC5}, ${WH}, ${ZONE}, '${P}-L5', 'STAGING', 1, 0),
    (${LOC6}, ${WH}, ${ZONE}, '${P}-L6', 'STORAGE', 1, 0)`);
  sql(`INSERT INTO wms_inventory
      (id, warehouse_id, owner_id, sku_id, location_id, batch_no, owner_type, qty_on_hand, qty_allocated, qty_locked,
       version, updated_at, create_time, update_time, create_by, update_by, deleted) VALUES
      (${INV_MAT}, ${WH}, ${OWNER}, ${SKU_BAG}, ${LOC1}, '${BATCH_MAT}', 'OWNED', 100, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_KIT}, ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC2}, '${BATCH_KIT}', 'OWNED', 20, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_ISSUE}, ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC6}, '${BATCH_ISSUE}', 'OWNED', 30, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0)`);
  sql(`INSERT INTO wms_inventory_txn
      (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
       qty_change, qty_before, qty_after, ref_order_no, operator_id, remark,
       created_at, create_time, update_time, create_by, update_by, deleted) VALUES
      (${TXN1}, 'TXN-${P}-1', 'INIT', ${WH}, ${OWNER}, ${SKU_BAG}, ${LOC1}, '${BATCH_MAT}', 100, 0, 100, '${P}-INIT', 1, 'V5.4 UI 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 1}, 'TXN-${P}-2', 'INIT', ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC2}, '${BATCH_KIT}', 20, 0, 20, '${P}-INIT', 1, 'V5.4 UI 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 2}, 'TXN-${P}-3', 'INIT', ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC6}, '${BATCH_ISSUE}', 30, 0, 30, '${P}-INIT', 1, 'V5.4 UI 期初', NOW(), NOW(), NOW(), 1, 1, 0)`);
  sql(`INSERT INTO wms_inbound_order
      (id, order_no, order_type, warehouse_id, owner_id, status, deleted, create_time, update_time) VALUES
      (${ORD_IN_DOCK}, '${IN_DOCK_NO}', 'PURCHASE', ${WH}, ${OWNER}, 'RECEIVED', 0, NOW(), NOW()),
      (${ORD_IN_FLOW}, '${IN_FLOW_NO}', 'PURCHASE', ${WH}, ${OWNER}, 'RECEIVED', 0, NOW(), NOW())`);
  sql(`INSERT INTO wms_inbound_order_item
      (id, order_id, line_no, sku_id, batch_no, expected_qty, received_qty, putaway_qty, location_id, status, owner_id, deleted, create_time, update_time) VALUES
      (${ITM_IN_DOCK}, ${ORD_IN_DOCK}, 1, ${SKU_TEE}, '${BATCH_DOCK}', 12, 12, 0, ${LOC6}, 'RECEIVED', ${OWNER}, 0, NOW(), NOW()),
      (${ITM_IN_FLOW}, ${ORD_IN_FLOW}, 1, ${SKU_BAG}, '${BATCH_FLOW}', 6, 6, 0, ${LOC6}, 'RECEIVED', ${OWNER}, 0, NOW(), NOW())`);
  sql(`INSERT INTO wms_outbound_order
      (id, order_no, order_type, warehouse_id, owner_id, status, audit_status, deleted, create_time, update_time) VALUES
      (${ORD_OUT_DOCK}, '${OUT_DOCK_NO}', 'SALES', ${WH}, ${OWNER}, 'ALLOCATED', 'APPROVED', 0, NOW(), NOW()),
      (${ORD_OUT_FLOW}, '${OUT_FLOW_NO}', 'SALES', ${WH}, ${OWNER}, 'ALLOCATED', 'APPROVED', 0, NOW(), NOW()),
      (${ORD_OUT_VAS}, '${OUT_VAS_NO}', 'SALES', ${WH}, ${OWNER}, 'CREATED', 'APPROVED', 0, NOW(), NOW())`);
  sql(`INSERT INTO wms_outbound_order_item
      (id, order_id, line_no, sku_id, batch_no, order_qty, allocated_qty, picked_qty, shipped_qty, status, owner_id, deleted, create_time, update_time) VALUES
      (${ITM_OUT_DOCK}, ${ORD_OUT_DOCK}, 1, ${SKU_TEE}, '${BATCH_DOCK}', 12, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW()),
      (${ITM_OUT_FLOW}, ${ORD_OUT_FLOW}, 1, ${SKU_BAG}, '${BATCH_FLOW}', 6, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW()),
      (${ITM_OUT_VAS}, ${ORD_OUT_VAS}, 1, ${SKU_TEE}, '${BATCH_ISSUE}', 2, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW())`);
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${UI_TOKEN}', 'admin', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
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
const VISIBLE_DIALOG = '[...document.querySelectorAll(".el-dialog")].find(x => x.offsetParent !== null)';
async function dialogClick(label) {
  const r = await evaluate(`(() => {
    const d = ${VISIBLE_DIALOG};
    if (!d) return 'nodialog';
    const b = [...d.querySelectorAll('button')].find(x => (x.innerText || '').trim() === ${JSON.stringify(label)});
    if (!b) return 'nobutton';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `弹窗按钮「${label}」点击成功（${r}）`);
}
async function closeDialog() {
  const r = await evaluate(`(() => {
    const d = ${VISIBLE_DIALOG};
    if (!d) return 'nodialog';
    const b = d.querySelector('.el-dialog__headerbtn');
    if (!b) return 'nobtn';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `关闭弹窗（${r}）`);
  await sleep(500);
}
async function pageClick(label) {
  const r = await evaluate(`(() => {
    const b = [...document.querySelectorAll('button')].find(x =>
      (x.innerText || '').trim() === ${JSON.stringify(label)} && x.offsetParent !== null);
    if (!b) return 'notfound';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `页面按钮「${label}」点击成功（${r}）`);
}
async function clickTab(label) {
  const r = await evaluate(`(() => {
    const t = [...document.querySelectorAll('.el-tabs__item')].find(x =>
      (x.innerText || '').trim() === ${JSON.stringify(label)} && x.offsetParent !== null);
    if (!t) return 'notfound';
    t.click(); return 'ok';
  })()`);
  ok(r === 'ok', `页签「${label}」切换成功（${r}）`);
  await sleep(900);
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
async function rowText(no) {
  return evaluate(`(() => {
    const row = [...document.querySelectorAll('.el-table__row')].find(x => (x.innerText || '').includes(${JSON.stringify(no)}));
    return row ? row.innerText : '';
  })()`);
}
async function waitRowText(no, part, label, timeout = 10000) {
  const end = Date.now() + timeout;
  let t = '';
  while (Date.now() < end) {
    t = await rowText(no);
    if (t && t.includes(part)) return t;
    await sleep(250);
  }
  const diag = await evaluate(`JSON.stringify({rows: [...document.querySelectorAll('.el-table__row')].map(x => (x.innerText || '').replace(/\\s+/g,' ').slice(0,120)), body: (document.body.innerText || '').replace(/\\s+/g,' ').slice(0,300)})`);
  ok(false, `${label}（行「${no}」未找到，诊断 ${diag}）`);
  return t;
}
async function waitRowMatch(parts, label, timeout = 10000) {
  const end = Date.now() + timeout;
  let t = '';
  while (Date.now() < end) {
    t = await evaluate(`(() => {
      const row = [...document.querySelectorAll('.el-table__row')].find(x =>
        ${JSON.stringify(parts)}.every(p => (x.innerText || '').includes(p)));
      return row ? row.innerText : '';
    })()`);
    if (t) return t;
    await sleep(250);
  }
  ok(false, `${label}（未找到同时包含 ${parts.join(' + ')} 的行）`);
  return t;
}
async function rowClick(no, label) {
  const r = await evaluate(`(() => {
    const row = [...document.querySelectorAll('.el-table__row')].find(x => (x.innerText || '').includes(${JSON.stringify(no)}));
    if (!row) return 'norow';
    const b = [...row.querySelectorAll('button')].find(x => (x.innerText || '').trim() === ${JSON.stringify(label)} && x.offsetParent !== null);
    if (!b || b.disabled) return 'nobutton';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `行「${no}」点击「${label}」（${r}）`);
  await sleep(400);
}
async function waitRowGone(no, label, timeout = 10000) {
  const end = Date.now() + timeout;
  let t = '';
  while (Date.now() < end) {
    t = await rowText(no);
    if (!t) return;
    await sleep(250);
  }
  ok(false, `${label}（行仍存在：${String(t).replace(/\s+/g, ' ').slice(0, 140)}）`);
}
async function waitToast(part, label, timeout = 10000) {
  const end = Date.now() + timeout;
  let all = [];
  while (Date.now() < end) {
    all = await evaluate(`[...document.querySelectorAll('.el-message')].map(x => x.innerText || '')`);
    const hit = all.find((x) => x.includes(part));
    if (hit) return hit;
    await sleep(150);
  }
  ok(false, `${label || `等待提示「${part}」`}（当前提示：${all.join(' | ')}）`);
  return '';
}

async function main() {
  console.log(`V5.4 页面交互验收 (${RUN}) 目标：三页按钮 / 弹窗 / 提示框走通增值、越库、寄售与生产 MES`);
  fixture();

  const debugPort = await freePort();
  child = spawn(browser, [
    '--headless=new', `--remote-debugging-port=${debugPort}`,
    `--user-data-dir=${profileDir}`, '--window-size=1440,1000',
    '--no-first-run', '--no-default-browser-check', '--disable-gpu', '--disable-dev-shm-usage',
    '--hide-scrollbars', '--disable-extensions', 'about:blank',
  ], { stdio: 'ignore' });
  let ready = false;
  for (let i = 0; i < 150; i++) {
    try { if ((await fetch(`http://127.0.0.1:${debugPort}/json/version`)).ok) { ready = true; break; } }
    catch { /* not up */ }
    await sleep(200);
  }
  ok(ready, '浏览器调试端口就绪');
  const target = await (await fetch(
    `http://127.0.0.1:${debugPort}/json/new?${encodeURIComponent('about:blank')}`,
    { method: 'PUT' })).json();
  ws = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((res, rej) => { ws.onopen = res; ws.onerror = () => rej(new Error('WebSocket 连接失败')); });
  let seq = 0;
  const pending = new Map();
  ws.onmessage = (e) => {
    const msg = JSON.parse(e.data);
    if (msg.id && pending.has(msg.id)) { pending.get(msg.id)(msg); pending.delete(msg.id); }
  };
  send = (method, params = {}) => new Promise((res, rej) => {
    const id = ++seq;
    pending.set(id, (m) => (m.error ? rej(new Error(`${method}: ${m.error.message}`)) : res(m.result)));
    ws.send(JSON.stringify({ id, method, params }));
  });
  await send('Runtime.enable');
  await send('Page.enable');
  await send('Page.addScriptToEvaluateOnNewDocument', {
    source: `try { localStorage.setItem('token', ${JSON.stringify(UI_TOKEN)});
      localStorage.setItem('username', 'admin');
      localStorage.setItem('perms', JSON.stringify(['*:*:*'])); } catch (e) {}`,
  });

  // ================= 页面一：增值与组合加工 =================
  await navigate('/v54/vas', 'V5.4 增值与组合加工');
  ok((await evaluate('(document.body.innerText || "").includes("新建增值工单")')), '增值工单页加载');
  await waitRowText('VAS-SEED-LABEL', '已完工', '增值工单页加载种子工单');

  // LABEL 工单：新建 → 开始 → 完工（按件收费 ¥1.50 × 3 = ¥4.50）
  await pageClick('新建增值工单');
  await setCompData('V54Vas', { form: {
    orderType: 'LABEL', chargeBasis: 'PIECE', warehouseId: WH, ownerId: OWNER,
    skuId: SKU_TEE, locationId: LOC2, batchNo: BATCH_KIT, planQty: 3, unitPrice: 1.5,
    labelTemplateCode: `TPL-${P}`, refOrderNo: OUT_VAS_NO, remark: `${P} 贴标`,
  } });
  await dialogClick('保存工单');
  await waitToast('增值工单已创建', 'LABEL 工单创建成功提示');
  const labelNo = sqlRawOne(`SELECT order_no FROM wms_vas_work_order WHERE remark = '${P} 贴标'`);
  ok(!!labelNo, `LABEL 工单 ${labelNo} 落库`);
  await waitRowText(labelNo, '已草拟', 'LABEL 工单首屏可见且状态已草拟');
  ok(Number(sqlRawOne(`SELECT status = 'CREATED' FROM wms_vas_work_order WHERE order_no = '${labelNo}'`)) === 1, 'LABEL 工单 DB 状态 CREATED');

  await rowClick(labelNo, '开始');
  await waitRowText(labelNo, '进行中', 'LABEL 工单开始后进入进行中');
  ok(Number(sqlRawOne(`SELECT status = 'IN_PROGRESS' FROM wms_vas_work_order WHERE order_no = '${labelNo}'`)) === 1, 'LABEL 工单 DB 状态 IN_PROGRESS');

  await rowClick(labelNo, '完工');
  await waitToast('工单已完工', 'LABEL 工单完工提示');
  await waitRowText(labelNo, '已完工', 'LABEL 工单完工状态回显');
  ok(Number(sqlRawOne(`SELECT status = 'DONE' FROM wms_vas_work_order WHERE order_no = '${labelNo}'`)) === 1, 'LABEL 工单 DB 状态 DONE');
  const labelCharge = Number(sqlRawOne(`SELECT amount FROM wms_vas_charge WHERE work_order_no = '${labelNo}'`));
  ok(labelCharge === 4.5, `LABEL 按件收费 3 × 1.5 = 4.5（实际 ${labelCharge}）`);

  // 明细弹窗：展示收费明细
  await rowClick(labelNo, '明细');
  await waitFor(`${VISIBLE_DIALOG} && (${VISIBLE_DIALOG}.innerText || '').includes(${JSON.stringify(labelNo)})`, '增值工单明细弹窗出现');
  const detailText = await evaluate(`(${VISIBLE_DIALOG}).innerText || ''`);
  ok(detailText.includes('收费明细') && detailText.includes('4.5'), '明细弹窗回显收费金额');
  await closeDialog();

  // 收费明细页签
  await clickTab('收费明细');
  await setCompData('V54Vas', { cq: { workOrderNo: labelNo } });
  await pageClick('查询');
  await waitRowMatch([labelNo, '4.5'], '收费明细页签命中 LABEL 收费行');

  // KIT 组套：新建 → 开始 → 完工（原料减 2×3=6，成品增 3）
  await clickTab('增值工单');
  await pageClick('新建增值工单');
  await setCompData('V54Vas', { form: {
    orderType: 'KIT', chargeBasis: 'PIECE', warehouseId: WH, ownerId: OWNER,
    skuId: SKU_TEE, locationId: LOC2, batchNo: BATCH_KIT, planQty: 3, unitPrice: 2,
    kitSkuId: SKU_BAG, kitLocationId: LOC1, kitRatio: 2, kitBatchNo: BATCH_MAT,
    remark: `${P} 组套`,
  } });
  await dialogClick('保存工单');
  await waitToast('增值工单已创建', 'KIT 工单创建成功提示');
  const kitNo = sqlRawOne(`SELECT order_no FROM wms_vas_work_order WHERE remark = '${P} 组套'`);
  ok(!!kitNo, `KIT 工单 ${kitNo} 落库`);
  await waitRowText(kitNo, '已草拟', 'KIT 工单首屏可见');
  await rowClick(kitNo, '开始');
  await waitRowText(kitNo, '进行中', 'KIT 工单进行中');
  await rowClick(kitNo, '完工');
  await waitToast('工单已完工', 'KIT 工单完工提示');
  ok(txnCount('KIT_OUT', kitNo) === 1, 'KIT_OUT 流水 1 条');
  ok(txnCount('KIT_IN', kitNo) === 1, 'KIT_IN 流水 1 条');
  ok(qtyOf(INV_MAT) === 94, `组套原料库存 100 - 3×2 = 94（实际 ${qtyOf(INV_MAT)}）`);
  ok(qtyOf(INV_KIT) === 23, `组套成品库存 20 + 3 = 23（实际 ${qtyOf(INV_KIT)}）`);

  // 生产与 MES 页签：生产入库 / 生产领料 / MES 领退料
  await clickTab('生产与 MES');
  await pageClick('生产入库');
  await setCompData('V54Vas', { pform: {
    warehouseId: WH, ownerId: OWNER, skuId: SKU_TEE, locationId: LOC6,
    batchNo: BATCH_ISSUE, qty: 5, refNo: `${P}-PROD-IN`,
  } });
  await dialogClick('提交');
  await waitToast('已生成生产单', '生产成品入库提示');
  ok(num(`SELECT COUNT(*) FROM wms_inbound_order WHERE order_type = 'PRODUCE_IN' AND ref_no = '${P}-PROD-IN'`) === 1,
    '生产入库单 PRODUCE_IN 落库');

  await pageClick('生产领料');
  await setCompData('V54Vas', { pform: {
    warehouseId: WH, ownerId: OWNER, skuId: SKU_TEE, locationId: LOC6,
    batchNo: BATCH_ISSUE, qty: 2, refNo: `${P}-PROD-OUT`,
  } });
  await dialogClick('提交');
  await waitToast('已生成生产单', '生产领料出库提示');
  const poutNo = sqlRawOne(`SELECT order_no FROM wms_outbound_order WHERE order_type = 'PRODUCE_ISSUE' AND ref_no = '${P}-PROD-OUT'`);
  ok(!!poutNo && txnCount('PRODUCE_ISSUE', poutNo) === 1, '生产领料单与流水落库');

  await pageClick('MES 领退料');
  await setCompData('V54Vas', { pform: {
    mesNo: `${P}-MES1`, action: 'ISSUE', warehouseId: WH, ownerId: OWNER,
    skuId: SKU_TEE, locationId: LOC6, batchNo: BATCH_ISSUE, qty: 4,
  } });
  await dialogClick('提交');
  await waitToast('已生成生产单', 'MES 领料提交提示');
  ok(num(`SELECT COUNT(*) FROM wms_mes_material_log WHERE mes_no = '${P}-MES1' AND action = 'ISSUE'`) === 1, 'MES 领料日志落库');
  await pageClick('MES 领退料');
  await setCompData('V54Vas', { pform: {
    mesNo: `${P}-MES1`, action: 'ISSUE', warehouseId: WH, ownerId: OWNER,
    skuId: SKU_TEE, locationId: LOC6, batchNo: BATCH_ISSUE, qty: 4,
  } });
  await dialogClick('提交');
  await waitToast('幂等重放', 'MES 重复推送提示幂等重放');
  ok(num(`SELECT COUNT(*) FROM wms_mes_material_log WHERE mes_no = '${P}-MES1' AND action = 'ISSUE'`) === 1, 'MES 重复推送未重复建日志');

  // ================= 页面二：越库与直通 =================
  await navigate('/v54/crossdock', 'V5.4 越库与直通');
  ok((await evaluate('(document.body.innerText || "").includes("新建越库任务")')), '越库与直通页加载');

  await pageClick('新建越库任务');
  await setCompData('V54Crossdock', { form: {
    taskMode: 'CROSS_DOCK', warehouseId: WH, ownerId: OWNER, skuId: SKU_TEE,
    inboundOrderNo: IN_DOCK_NO, outboundOrderNo: OUT_DOCK_NO,
    batchNo: BATCH_DOCK, planQty: 10, stagingLocationId: null, remark: `${P} 越库`,
  } });
  await dialogClick('保存任务');
  await waitToast('越库任务已创建', '越库任务创建提示');
  const dockNo = sqlRawOne(`SELECT task_no FROM wms_crossdock_task WHERE remark = '${P} 越库'`);
  ok(!!dockNo, `越库任务 ${dockNo} 落库`);
  ok(Number(sqlRawOne(`SELECT staging_location_id IS NULL FROM wms_crossdock_task WHERE task_no = '${dockNo}'`)) === 1, '越库任务不落集货位');
  await waitRowText(dockNo, '待确认', '越库任务首屏可见');

  await rowClick(dockNo, '确认完成');
  await waitToast('越库任务已确认', '越库任务确认提示');
  await waitRowText(dockNo, '已完成', '越库任务确认后状态已完成');
  ok(txnCount('CROSS_DOCK_IN', dockNo) === 1, 'CROSS_DOCK_IN 流水 1 条');
  ok(txnCount('CROSS_DOCK_OUT', dockNo) === 1, 'CROSS_DOCK_OUT 流水 1 条');
  ok(Number(sqlOne(`SELECT IFNULL(SUM(qty_on_hand),0) FROM wms_inventory WHERE batch_no = '${BATCH_DOCK}'`)) === 0, '越库后虚拟通道库存归零');

  // 直通：未指定集货位先触发前端提示；再指定集货位创建并取消
  await pageClick('新建越库任务');
  await setCompData('V54Crossdock', { form: {
    taskMode: 'FLOW_THROUGH', warehouseId: WH, ownerId: OWNER, skuId: SKU_BAG,
    inboundOrderNo: IN_FLOW_NO, outboundOrderNo: OUT_FLOW_NO,
    batchNo: BATCH_FLOW, planQty: 6, stagingLocationId: null, remark: `${P} 直通`,
  } });
  await dialogClick('保存任务');
  await waitToast('直通模式必须指定集货位', '直通集货位必填前端守卫');
  await setCompData('V54Crossdock', { form: {
    taskMode: 'FLOW_THROUGH', warehouseId: WH, ownerId: OWNER, skuId: SKU_BAG,
    inboundOrderNo: IN_FLOW_NO, outboundOrderNo: OUT_FLOW_NO,
    batchNo: BATCH_FLOW, planQty: 6, stagingLocationId: LOC5, remark: `${P} 直通`,
  } });
  await dialogClick('保存任务');
  await waitToast('越库任务已创建', '直通任务创建提示');
  const flowNo = sqlRawOne(`SELECT task_no FROM wms_crossdock_task WHERE remark = '${P} 直通'`);
  ok(!!flowNo, `直通任务 ${flowNo} 落库`);
  ok(Number(sqlRawOne(`SELECT staging_location_id = ${LOC5} FROM wms_crossdock_task WHERE task_no = '${flowNo}'`)) === 1, '直通任务绑定集货位');
  await waitRowText(flowNo, '待确认', '直通任务首屏可见');
  await rowClick(flowNo, '取消');
  await waitToast('越库任务已取消', '直通任务取消提示');
  await waitRowText(flowNo, '已取消', '直通任务取消后状态回显');

  // ================= 页面三：寄售与 VMI =================
  await navigate('/v54/consignment', 'V5.4 寄售与 VMI');
  ok((await evaluate('(document.body.innerText || "").includes("寄售入库")')), '寄售与 VMI 页加载');

  await pageClick('寄售入库');
  await setCompData('V54Consignment', { inForm: {
    warehouseId: WH, ownerId: OWNER, skuId: SKU_TEE, locationId: LOC4,
    batchNo: BATCH_CONS, qty: 7, refOrderNo: `${P}-CS-IN`, remark: `${P} 寄售补入`,
  } });
  await dialogClick('保存入库');
  await waitToast('寄售入库成功', '寄售入库提示');
  const inLedger = sqlRawOne(`SELECT ledger_no FROM wms_consignment_ledger WHERE ref_order_no = '${P}-CS-IN'`);
  ok(!!inLedger, `寄售入库台账 ${inLedger} 落库`);
  const consQty = num(`SELECT qty_on_hand FROM wms_inventory WHERE batch_no = '${BATCH_CONS}' AND owner_type = 'CONSIGNMENT'`);
  ok(consQty === 7, `寄售库存 7（实际 ${consQty}）`);
  await waitRowText(BATCH_CONS, 'CONSIGNMENT', '寄售库存页回显 CONSIGNMENT 行');
  const consRow = await rowText(BATCH_CONS);
  ok(consRow.includes('0'), '寄售库存行普通可用量列展示 0');
  ok(txnCount('CONSIGN_IN', inLedger) === 1, 'CONSIGN_IN 流水 1 条');

  await rowClick(String(sqlOne(`SELECT id FROM wms_inventory WHERE batch_no = '${BATCH_CONS}'`)), '寄售出库');
  await evaluate(`(() => {
    const d = ${VISIBLE_DIALOG};
    const inp = d.querySelectorAll('input')[1];
    const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
    setter.call(inp, '2');
    inp.dispatchEvent(new Event('input', { bubbles: true }));
    const r = d.querySelectorAll('input')[2];
    setter.call(r, ${JSON.stringify(`${P}-CS-OUT`)});
    r.dispatchEvent(new Event('input', { bubbles: true }));
    return true;
  })()`);
  await dialogClick('确认出库');
  await waitToast('寄售出库成功', '寄售出库提示');
  ok(qtyOf(sqlOne(`SELECT id FROM wms_inventory WHERE batch_no = '${BATCH_CONS}'`)) === 5, '寄售出库后库存 7-2=5');
  const outLedger = sqlRawOne(`SELECT ledger_no FROM wms_consignment_ledger WHERE ref_order_no = '${P}-CS-OUT'`);
  ok(!!outLedger && txnCount('CONSIGN_OUT', outLedger) === 1, 'CONSIGN_OUT 流水与台账一致');

  await clickTab('寄售台账');
  await setCompData('V54Consignment', { lq: { ledgerNo: inLedger } });
  await pageClick('查询');
  await waitRowText(inLedger, '寄售入库', '寄售台账命中入库行');
  await clickTab('生产与 MES');
  await pageClick('查询');
  ok(num(`SELECT COUNT(*) FROM wms_mes_material_log WHERE mes_no = '${P}-MES1'`) >= 1, '生产与 MES 页签可见 MES 日志数据');

  cleanup();
  ok(num(`SELECT COUNT(*) FROM wms_vas_work_order WHERE remark LIKE '${P}%'`) === 0, '增值工单夹具已清理');
  ok(num(`SELECT COUNT(*) FROM wms_crossdock_task WHERE remark LIKE '${P}%'`) === 0, '越库任务夹具已清理');
  ok(num(`SELECT COUNT(*) FROM wms_consignment_ledger WHERE ref_order_no LIKE '${P}%'`) === 0, '寄售台账夹具已清理');
  ok(num(`SELECT COUNT(*) FROM wms_inventory WHERE batch_no LIKE '${P}%'`) === 0, '库存夹具已清理');
  console.log(`\nV5.4 UI 结果：${checks - failures}/${checks} 断言通过`);
  shutdown(failures ? 1 : 0);
}

main().catch((e) => {
  console.error(`\nV5.4 UI 失败：${e.message}`);
  try { cleanup(); console.error('夹具已清理'); } catch { /* ignore */ }
  shutdown(1);
});
