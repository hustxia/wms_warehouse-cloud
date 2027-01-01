#!/usr/bin/env node
/**
 * WMS V5.3 前端页面交互端到端验证（S8）。
 * 真浏览器打开 wms-web 三页（审批与审核 / 库内作业 / 审计与配置），通过页面按钮 / 弹窗 / 输入框走通：
 *   出库审核：提交审核 → 拒绝（prompt 填意见）/ 提交审核 → 通过（status/audit 字段落库）；
 *   调拨申请：新建 → 提交 → 审批通过（挂载 V4.1 调拨单 APPROVED）；
 *   补货 / 下架：新建 → 执行（库存一出一进 + 流水）；
 *   库位整理：生成整理建议 → 明细弹窗 → 确认移库；
 *   货主调拨：新建并执行（库存行守恒）；
 *   拣货合并：候选查询 → 生成合并单 → 取消（prompt）；
 *   波次模板：新增 → 按模板生成波次 → 编辑 maxOrders → 删除；
 *   异常升级：新增规则 → 立即扫描；仓库授权：授权 → 查询 → 撤销；
 *   审计追踪：按 SKU-1001 / shelf_life 查询种子审计；差错率：四卡片数字与 SQL 口径一致。
 * 夹具按批次前缀 `V53-UI-<run>` 自建自清，不触碰种子与既有 e2e 数据。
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
const P = `V53-UI-${RUN}`;

// ---- 固定夹具常量 ----
const WH = 1001, WH2 = 4101, ZONE = 1002, OWNER = 1001, OWNER_B = 2001, SKU_TEE = 1002, SKU_W = 7;
const LOC1 = 545001, LOC2 = 545002, LOC_OFF = 545003, LOC_STG = 545004, LOC_CL = 545005, LOC_CLT = 545006;
const LOC_4101 = 410101;
const INV_SRC = 545301, INV_OFF = 545302, INV_CL = 545303, INV_W = 545304;
const TXN1 = 545401;
const ORD1 = 545210, ORD2 = 545211, ORD3 = 545212;
const ITM1 = 545220, ITM2 = 545221, ITM3 = 545222;
const ALLOC = 545240;
const PT1 = 545251, PT2 = 545252;
const BATCH_A = `${P}-A`, BATCH_OFF = `${P}-OFF`, BATCH_CL = `${P}-CL`, BATCH_W = `${P}-W`, BATCH_PM = `${P}-PM`;
const O1 = `${P}-1`, O2 = `${P}-2`, O3 = `${P}-W`;
const TPL = `TPL-V53-UI-${RUN}`, ESC = `ESC-V53-UI-${RUN}`;
const AUTH_USER = 30001, AUTH_WH = 4201; // owner_a 追加授权 4201（既有 1001 种子保留），事后撤销
const ORD_IDS = [ORD1, ORD2, ORD3];
const INV_IDS = [INV_SRC, INV_OFF, INV_CL, INV_W];
const LOC_IDS = [LOC1, LOC2, LOC_OFF, LOC_STG, LOC_CL, LOC_CLT];
const INV_TABLES = [
  'wms_inventory_txn', 'wms_inventory', 'wms_allocation', 'wms_wh_transfer', 'wms_transit_stock',
  'wms_return_request', 'wms_return_receipt', 'wms_return_disposal',
];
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
const profileDir = resolve(tmpdir(), `v53-ui-${Date.now()}`);
let child = null, ws = null, checks = 0, failures = 0;
let send = null, waves = [];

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
  const out = execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--default-character-set=utf8mb4', '-e', raw ? sql : qualifyInv(sql), DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] });
  return out.split(/\r?\n/).map((x) => x.trim()).filter(Boolean);
}
const sql = (q) => execSql(q, false);
const sqlRaw = (q) => execSql(q, true);
function sqlOne(q) { const r = sql(q); return r.length ? r[0] : null; }
function sqlRawOne(q) { const r = sqlRaw(q); return r.length ? r[0] : null; }
function sqlExec(q, raw) { try { execSql(q, raw); } catch { /* 夹具可能尚未创建 */ } }
async function waitSqlOne(query, check, label, timeout = 9000) {
  const end = Date.now() + timeout;
  let last = null;
  while (Date.now() < end) {
    last = sqlOne(query);
    if (check(last)) return last;
    await sleep(250);
  }
  ok(false, `${label}（实际 ${last}）`);
  return last;
}

function cleanup() {
  for (const w of waves) {
    try { sqlExec(`DELETE FROM wms_pick_task WHERE wave_no = '${w}'`); } catch { /* ignore */ }
    try { sqlExec(`DELETE FROM wms_wave WHERE wave_no = '${w}'`); } catch { /* ignore */ }
  }
  waves = [];
  const ordIn = ORD_IDS.join(',');
  sqlExec(`DELETE FROM wms_pick_task WHERE task_no LIKE 'PT-${P}%' OR order_id IN (${ordIn})`);
  sqlExec(`DELETE FROM wms_allocation WHERE order_id IN (${ordIn}) OR id = ${ALLOC}`);
  sqlExec(`DELETE FROM wms_outbound_order_item WHERE order_id IN (${ordIn})`);
  sqlExec(`DELETE FROM wms_outbound_order WHERE id IN (${ordIn}) OR order_no LIKE '${P}%'`);
  // 调拨申请审批挂载出的 V4.1 调拨单（先删关联调拨单，再删申请）
  sqlExec(`DELETE FROM wms_wh_transfer WHERE id IN (SELECT transfer_id FROM wms_transfer_apply WHERE reason LIKE '${P}%' AND transfer_id IS NOT NULL)`);
  sqlExec(`DELETE FROM wms_transfer_apply WHERE reason LIKE '${P}%'`);
  sqlExec(`DELETE FROM wms_owner_transfer WHERE remark LIKE '${P}%'`);
  sqlExec(`DELETE FROM wms_replenish_task WHERE remark LIKE '${P}%'`);
  sqlExec(`DELETE FROM wms_off_shelf_task WHERE reason LIKE '${P}%'`);
  sqlExec(`DELETE FROM wms_loc_clean_item WHERE order_id IN (SELECT id FROM wms_loc_clean_order WHERE remark LIKE '${P}%')`);
  sqlExec(`DELETE FROM wms_loc_clean_order WHERE remark LIKE '${P}%'`);
  sqlExec(`DELETE FROM wms_pick_merge WHERE batch_no = '${BATCH_PM}'`);
  sqlExec(`DELETE FROM wms_wave_template WHERE template_code LIKE 'TPL-V53-UI-%'`);
  sqlExec(`DELETE FROM wms_escalation_log WHERE rule_code LIKE 'ESC-V53-UI-%'`);
  sqlExec(`DELETE FROM wms_escalation_rule WHERE rule_code LIKE 'ESC-V53-UI-%'`);
  sqlExec(`DELETE FROM sys_user_warehouse WHERE user_id = ${AUTH_USER} AND warehouse_id = ${AUTH_WH}`, true);
  sqlExec(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR id IN (${TXN1},${TXN1 + 1},${TXN1 + 2},${TXN1 + 3})`);
  sqlExec(`DELETE FROM wms_inventory WHERE batch_no LIKE '${P}%' OR id IN (${INV_IDS.join(',')})`);
  sqlExec(`DELETE FROM wms_location WHERE id IN (${LOC_IDS.join(',')})`);
  sqlExec(`DELETE FROM wms_warehouse.wms_request_log WHERE request_id LIKE 'web-v53-%'`, true);
  sqlExec(`DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE 'web-v53-%'`, true);
}

function fixture() {
  cleanup();
  sqlExec(`INSERT INTO wms_location (id, warehouse_id, zone_id, location_code, location_type, status, deleted) VALUES
    (${LOC1}, ${WH}, ${ZONE}, '${P}-L1', 'STORAGE', 1, 0),
    (${LOC2}, ${WH}, ${ZONE}, '${P}-L2', 'STORAGE', 1, 0),
    (${LOC_OFF}, ${WH}, ${ZONE}, '${P}-L3', 'STORAGE', 1, 0),
    (${LOC_STG}, ${WH}, ${ZONE}, '${P}-L4', 'STORAGE', 1, 0),
    (${LOC_CL}, ${WH}, ${ZONE}, '${P}-L5', 'STORAGE', 1, 0),
    (${LOC_CLT}, ${WH}, ${ZONE}, '${P}-L6', 'STORAGE', 1, 0)`);
  sqlExec(`INSERT INTO wms_inventory
      (id, warehouse_id, owner_id, sku_id, location_id, batch_no, qty_on_hand, qty_allocated, qty_locked,
       version, updated_at, create_time, update_time, create_by, update_by, deleted) VALUES
      (${INV_SRC}, ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC1}, '${BATCH_A}', 100, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_OFF}, ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC_OFF}, '${BATCH_OFF}', 40, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_CL}, ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC_CL}, '${BATCH_CL}', 30, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_W}, ${WH2}, ${OWNER}, ${SKU_W}, ${LOC_4101}, '${BATCH_W}', 50, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0)`);
  sqlExec(`INSERT INTO wms_inventory_txn
      (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
       qty_change, qty_before, qty_after, ref_order_no, operator_id, remark,
       created_at, create_time, update_time, create_by, update_by, deleted) VALUES
      (${TXN1}, 'TXN-${P}-1', 'INIT', ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC1}, '${BATCH_A}', 100, 0, 100, '${P}-INIT', 1, 'V5.3 UI 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 1}, 'TXN-${P}-2', 'INIT', ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC_OFF}, '${BATCH_OFF}', 40, 0, 40, '${P}-INIT', 1, 'V5.3 UI 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 2}, 'TXN-${P}-3', 'INIT', ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC_CL}, '${BATCH_CL}', 30, 0, 30, '${P}-INIT', 1, 'V5.3 UI 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 3}, 'TXN-${P}-4', 'INIT', ${WH2}, ${OWNER}, ${SKU_W}, ${LOC_4101}, '${BATCH_W}', 50, 0, 50, '${P}-INIT', 1, 'V5.3 UI 期初', NOW(), NOW(), NOW(), 1, 1, 0)`);
  sqlExec(`INSERT INTO wms_outbound_order
      (id, order_no, order_type, warehouse_id, owner_id, status, priority, carrier, audit_status, deleted, create_time, update_time) VALUES
      (${ORD1}, '${O1}', 'SALES', ${WH}, ${OWNER}, 'CREATED', 0, NULL, 'APPROVED', 0, NOW(), NOW()),
      (${ORD2}, '${O2}', 'SALES', ${WH}, ${OWNER}, 'CREATED', 0, NULL, 'APPROVED', 0, NOW(), NOW()),
      (${ORD3}, '${O3}', 'SALES', ${WH2}, ${OWNER}, 'ALLOCATED', 0, NULL, 'APPROVED', 0, NOW(), NOW())`);
  sqlExec(`INSERT INTO wms_outbound_order_item
      (id, order_id, line_no, sku_id, batch_no, order_qty, allocated_qty, picked_qty, shipped_qty, status, owner_id, deleted, create_time, update_time) VALUES
      (${ITM1}, ${ORD1}, 1, ${SKU_TEE}, '${BATCH_A}', 2, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW()),
      (${ITM2}, ${ORD2}, 1, ${SKU_TEE}, '${BATCH_A}', 2, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW()),
      (${ITM3}, ${ORD3}, 1, ${SKU_W}, '${BATCH_W}', 3, 3, 0, 0, 'DONE', ${OWNER}, 0, NOW(), NOW())`);
  sqlExec(`INSERT INTO wms_allocation
      (id, order_id, item_id, inventory_id, sku_id, location_id, batch_no, allocated_qty, status, created_at, create_time, update_time, deleted, owner_id) VALUES
      (${ALLOC}, ${ORD3}, ${ITM3}, ${INV_W}, ${SKU_W}, ${LOC_4101}, '${BATCH_W}', 3, 1, NOW(), NOW(), NOW(), 0, ${OWNER})`);
  sqlExec(`INSERT INTO wms_pick_task
      (id, task_no, order_id, item_id, sku_id, location_id, batch_no, task_qty, picked_qty, status, owner_id, deleted) VALUES
      (${PT1}, 'PT-${P}-M1', ${ORD3}, ${ITM3}, ${SKU_W}, ${LOC_4101}, '${BATCH_PM}', 4, 0, 'PENDING', ${OWNER}, 0),
      (${PT2}, 'PT-${P}-M2', ${ORD3}, ${ITM3}, ${SKU_W}, ${LOC_4101}, '${BATCH_PM}', 6, 0, 'PENDING', ${OWNER}, 0)`);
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
    const r = await evaluate(`Boolean(${expr})`);
    if (r) return true;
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
async function compEval(compName, body) {
  const r = await evaluate(`(() => {
    let hit = null;
    const walk = (vm) => {
      if (!vm || hit) return;
      if ((vm.$options && vm.$options.name) === ${JSON.stringify(compName)}) hit = vm;
      (vm.$children || []).forEach(walk);
    };
    walk(document.querySelector('#app').__vue__);
    if (!hit) return 'nocomp';
    const vm = hit;
    ${body}
  })()`);
  ok(r !== 'nocomp', `${compName} 组件定位成功`);
  return r;
}
async function rowClick(no, label) {
  const r = await evaluate(`(() => {
    const rows = [...document.querySelectorAll('.el-table__row')];
    const row = rows.find(x => (x.innerText || '').includes(${JSON.stringify(no)}));
    if (!row) return 'norow';
    const b = [...row.querySelectorAll('button')].find(x => (x.innerText || '').trim() === ${JSON.stringify(label)});
    if (!b || b.disabled) return 'nobutton';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `行「${no}」点击「${label}」（${r}）`);
  await sleep(350);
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
  ok(false, `${label}（行「${no}」当前：${String(t).replace(/\s+/g, ' ').slice(0, 140)}）`);
  return t;
}
/** 找到同时包含所有片段的行（用于同表多行同用户/同前缀时的精确定位） */
async function findRowText(parts) {
  return evaluate(`(() => {
    const row = [...document.querySelectorAll('.el-table__row')].find(x =>
      ${JSON.stringify(parts)}.every(p => (x.innerText || '').includes(p)));
    return row ? row.innerText : '';
  })()`);
}
async function waitRowMatch(parts, label, timeout = 10000) {
  const end = Date.now() + timeout;
  let t = '';
  while (Date.now() < end) {
    t = await findRowText(parts);
    if (t) return t;
    await sleep(250);
  }
  ok(false, `${label}（未找到同时包含 ${parts.join(' + ')} 的行）`);
  return t;
}
async function rowClickMatch(parts, label) {
  const r = await evaluate(`(() => {
    const row = [...document.querySelectorAll('.el-table__row')].find(x =>
      ${JSON.stringify(parts)}.every(p => (x.innerText || '').includes(p)));
    if (!row) return 'norow';
    const b = [...row.querySelectorAll('button')].find(x => (x.innerText || '').trim() === ${JSON.stringify(label)} && x.offsetParent !== null);
    if (!b || b.disabled) return 'nobutton';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `行 ${parts.join(' + ')} 点击「${label}」（${r}）`);
  await sleep(350);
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
async function waitToast(part, timeout = 10000) {
  const end = Date.now() + timeout;
  let all = [];
  while (Date.now() < end) {
    all = await evaluate(`[...document.querySelectorAll('.el-message')].map(x => x.innerText || '')`);
    const hit = all.find((x) => x.includes(part));
    if (hit) return hit;
    await sleep(150);
  }
  ok(false, `等待提示「${part}」超时（当前提示：${all.join(' | ')}）`);
  return '';
}
/** 等待可见的确认弹框（.el-message-box）并按确定 */
async function confirmBox(waitText) {
  await waitFor(`[...document.querySelectorAll('.el-message-box')].some(x => x.offsetParent !== null${waitText ? ` && (x.innerText || '').includes(${JSON.stringify(waitText)})` : ''})`, `确认弹框出现${waitText ? '：' + waitText : ''}`);
  const r = await evaluate(`(() => {
    const box = [...document.querySelectorAll('.el-message-box')].find(x => x.offsetParent !== null);
    if (!box) return 'nobox';
    const btns = [...box.querySelectorAll('.el-message-box__btns button')];
    const b = btns.find(x => (x.innerText || '').includes('确定')) || btns[btns.length - 1];
    if (!b) return 'nobtn';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `确认弹框点击确定（${r}）`);
  await sleep(350);
}
/** prompt 输入框填值（Element UI MessageBox.prompt） */
async function promptType(text) {
  await waitFor(`[...document.querySelectorAll('.el-message-box')].some(x => x.offsetParent !== null && x.querySelector('input'))`, '输入弹框出现');
  const r = await evaluate(`(() => {
    const box = [...document.querySelectorAll('.el-message-box')].find(x => x.offsetParent !== null);
    const inp = box && box.querySelector('input');
    if (!inp) return 'noinput';
    const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
    setter.call(inp, ${JSON.stringify(text)});
    inp.dispatchEvent(new Event('input', { bubbles: true }));
    inp.dispatchEvent(new Event('change', { bubbles: true }));
    return 'ok';
  })()`);
  ok(r === 'ok', `输入弹框填写「${text}」（${r}）`);
  await sleep(250);
}
function confirmBoxNoWait(waitText) { return confirmBox(waitText); }

async function main() {
  console.log(`V5.3 页面交互验收 (${RUN}) 目标：三页按钮 / 弹窗 / 提示框走通审批挂载、库内作业与治理配置`);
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
  const target = await (await fetch(`http://127.0.0.1:${debugPort}/json/new?${encodeURIComponent('about:blank')}`, { method: 'PUT' })).json();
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
    source: `try { localStorage.setItem('token', ${JSON.stringify(TOKEN)});
      localStorage.setItem('username', 'admin');
      localStorage.setItem('perms', JSON.stringify(['*:*:*'])); } catch (e) {}`,
  });

  // ================= 页面一：审批与审核 =================
  await navigate('/v53/approval', 'V5.3 审批与审核');
  ok((await evaluate('(document.body.innerText || "").includes("V5.3 审批与审核")')), '审批与审核页加载');

  // 出库审核：按单号筛选夹具
  await setCompData('V53Approval', { obQ: { auditStatus: '', orderNo: P } });
  await pageClick('查询');
  await waitRowText(O1, '已通过', '出库单 O1 初始审核状态已通过');
  await waitRowText(O2, '已通过', '出库单 O2 初始审核状态已通过');

  // O1：提交审核 → 待审核 → 拒绝（prompt 填意见）
  await rowClick(O1, '提交审核');
  await confirmBox('提交审核');
  const tSub = await waitToast('已提交审核');
  ok(tSub.includes('待审核'), `提交审核提示：${tSub}`);
  await waitRowText(O1, '待审核', 'O1 提交后列表显示待审核');
  await waitSqlOne(`SELECT audit_status FROM wms_outbound_order WHERE id = ${ORD1}`, (v) => v === 'PENDING', 'O1 落库 audit_status=PENDING');
  ok((await rowText(O1)).includes('拒绝') && (await rowText(O1)).includes('通过'), '待审核行出现「通过 / 拒绝」按钮');

  await rowClick(O1, '拒绝');
  await promptType('单据信息有误');
  await confirmBoxNoWait('审核拒绝');
  const tRej = await waitToast('已拒绝该出库单');
  ok(tRej.includes('已拒绝'), '拒绝审核提示');
  await waitRowText(O1, '已拒绝', 'O1 拒绝后列表显示已拒绝');
  ok(sqlOne(`SELECT audit_remark FROM wms_outbound_order WHERE id = ${ORD1}`) === '单据信息有误', 'O1 落库拒绝意见「单据信息有误」');
  const auditBy1 = sqlOne(`SELECT audit_by FROM wms_outbound_order WHERE id = ${ORD1}`);
  ok(auditBy1 === 'admin', `O1 落库审核人 admin（实际 ${auditBy1}）`);

  // O2：提交审核 → 通过（写回审核意见）
  await rowClick(O2, '提交审核');
  await confirmBox('提交审核');
  await waitToast('已提交审核');
  await waitRowText(O2, '待审核', 'O2 提交后列表显示待审核');
  await rowClick(O2, '通过');
  await confirmBox('审核通过');
  await waitToast('审核已通过');
  await waitRowText(O2, '已通过', 'O2 通过后列表显示已通过');
  await waitSqlOne(`SELECT audit_remark FROM wms_outbound_order WHERE id = ${ORD2}`, (v) => v === '同意', 'O2 落库审核意见「同意」');
  await waitSqlOne(`SELECT audit_at FROM wms_outbound_order WHERE id = ${ORD2}`, (v) => !!v, 'O2 落库审核时间');
  ok(sqlOne(`SELECT audit_status FROM wms_outbound_order WHERE id = ${ORD2}`) === 'APPROVED', 'O2 落库 audit_status=APPROVED');

  // 调拨申请：新建 → 提交 → 审批通过（挂载 V4.1 调拨单）
  await clickTab('调拨申请');
  await pageClick('新建调拨申请');
  await waitFor(`${VISIBLE_DIALOG} && (${VISIBLE_DIALOG}).innerText.includes('新建调拨申请')`, '新建调拨申请弹窗');
  await setCompData('V53Approval', {
    applyForm: {
      ownerId: OWNER, fromWarehouseId: WH, toWarehouseId: WH2, fromLocationId: LOC1, toLocationId: LOC_4101,
      skuId: SKU_TEE, batchNo: BATCH_A, qty: 2, reason: `${P} 调拨申请`,
    },
  });
  await dialogClick('保存');
  const tApply = await waitToast('调拨申请已创建');
  const applyNo = tApply.split('：')[1].trim();
  ok(/^TA/.test(applyNo), `调拨申请创建成功并回显单号：${applyNo}`);
  await waitRowText(applyNo, '已草拟', '新建申请列表显示已草拟');
  await waitSqlOne(`SELECT status FROM wms_transfer_apply WHERE apply_no = '${applyNo}'`, (v) => v === 'CREATED', '调拨申请落库 status=CREATED');

  await rowClick(applyNo, '提交');
  await confirmBox('确认提交调拨申请');
  await waitToast('已提交，等待审批');
  await waitRowText(applyNo, '待审批', '提交后列表显示待审批');

  await rowClick(applyNo, '通过');
  await confirmBox('通过调拨申请');
  const tApprove = await waitToast('已通过，挂载调拨单');
  const transferNo = tApprove.split('：')[1].trim();
  ok(!!transferNo, `审批通过提示挂载调拨单号：${transferNo}`);
  await waitRowText(applyNo, '已通过', '审批通过后申请显示已通过');
  await waitRowText(applyNo, transferNo, '申请列表带出挂载调拨单号');
  const trRow = sqlOne(`SELECT CONCAT(status, '|', plan_qty) FROM wms_wh_transfer WHERE transfer_no = '${transferNo}'`);
  ok(!!trRow && trRow.startsWith('APPROVED|') && Number(trRow.split('|')[1]) === 2, `V4.1 调拨单落库 APPROVED / 计划量 2（实际 ${trRow}）`);

  // ================= 页面二：库内作业 =================
  await navigate('/v53/ops', 'V5.3 库内作业');
  ok((await evaluate('(document.body.innerText || "").includes("V5.3 库内作业")')), '库内作业页加载');

  // 补货任务：新建 → 执行
  await pageClick('新建补货任务');
  await waitFor(`${VISIBLE_DIALOG} && (${VISIBLE_DIALOG}).innerText.includes('新建补货任务')`, '新建补货任务弹窗');
  await setCompData('V53Ops', {
    taskForm: {
      ownerId: OWNER, warehouseId: WH, fromLocationId: LOC1, toLocationId: LOC2,
      skuId: SKU_TEE, batchNo: BATCH_A, qty: 20, reason: '', remark: `${P} 补货`,
    },
  });
  await dialogClick('保存');
  const tRp = await waitToast('补货任务已创建');
  const rpNo = tRp.split('：')[1].trim();
  ok(/^RP/.test(rpNo), `补货任务创建成功：${rpNo}`);
  await waitRowText(rpNo, '待执行', '补货任务列表显示待执行');
  ok(sqlOne(`SELECT status FROM wms_replenish_task WHERE task_no = '${rpNo}'`) === 'CREATED', '补货任务落库 CREATED');

  await rowClick(rpNo, '执行');
  await confirmBox('执行补货');
  await waitToast('补货已完成');
  await waitRowText(rpNo, '已完成', '补货执行后列表显示已完成');
  await waitSqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${INV_SRC}`, (v) => Number(v) === 80, '补货源库位 100→80');
  await waitSqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE location_id = ${LOC2} AND batch_no = '${BATCH_A}'`, (v) => Number(v) === 20, '补货目标库位 +20');
  ok(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${rpNo}' AND txn_type IN ('REPLENISH_OUT','REPLENISH_IN')`)) === 2, '补货写一出一进 2 条流水');

  // 下架任务：新建 → 执行
  await clickTab('下架任务');
  await pageClick('新建下架任务');
  await waitFor(`${VISIBLE_DIALOG} && (${VISIBLE_DIALOG}).innerText.includes('新建下架任务')`, '新建下架任务弹窗');
  await setCompData('V53Ops', {
    taskForm: {
      ownerId: OWNER, warehouseId: WH, fromLocationId: LOC_OFF, toLocationId: LOC_STG,
      skuId: SKU_TEE, batchNo: BATCH_OFF, qty: 12, reason: `${P} 下架`, remark: '',
    },
  });
  await dialogClick('保存');
  const tOs = await waitToast('下架任务已创建');
  const osNo = tOs.split('：')[1].trim();
  ok(/^OF/.test(osNo), `下架任务创建成功：${osNo}`);
  await waitRowText(osNo, '待执行', '下架任务列表显示待执行');
  await rowClick(osNo, '执行');
  await confirmBox('执行下架');
  await waitToast('下架已完成');
  await waitRowText(osNo, '已完成', '下架执行后列表显示已完成');
  await waitSqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${INV_OFF}`, (v) => Number(v) === 28, '下架源库位 40→28');
  await waitSqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE location_id = ${LOC_STG} AND batch_no = '${BATCH_OFF}'`, (v) => Number(v) === 12, '下架暂存位 +12');

  // 库位整理：生成建议 → 明细 → 确认移库
  await clickTab('库位整理');
  await pageClick('生成整理建议');
  await waitFor(`${VISIBLE_DIALOG} && (${VISIBLE_DIALOG}).innerText.includes('生成整理建议')`, '生成整理建议弹窗');
  await setCompData('V53Ops', {
    cleanForm: { ownerId: OWNER, warehouseId: WH, fromLocationId: LOC_CL, toLocationId: LOC_CLT, cleanType: 'RELOCATE', remark: `${P} 整理` },
  });
  await dialogClick('生成建议单');
  const tLc = await waitToast('已生成整理建议单');
  const lcNo = tLc.split('：')[1].split('（')[0].trim();
  ok(/^LC/.test(lcNo), `整理建议单创建成功：${lcNo}`);
  await waitRowText(lcNo, '待确认', '整理建议列表显示待确认');
  ok(sqlOne(`SELECT status FROM wms_loc_clean_order WHERE order_no = '${lcNo}'`) === 'CREATED', '整理单落库 CREATED');
  ok(Number(sqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${INV_CL}`)) === 30, '生成建议单不动库存（仍 30）');

  await rowClick(lcNo, '明细');
  await waitFor(`${VISIBLE_DIALOG} && (${VISIBLE_DIALOG}).innerText.includes('整理单明细')`, '整理单明细弹窗');
  await sleep(500);
  const lcDlg = await evaluate(`(${VISIBLE_DIALOG}).innerText || ''`);
  ok(lcDlg.includes(lcNo) && lcDlg.includes(BATCH_CL) && lcDlg.includes('30'), `明细弹窗带出单号 / 批次 / 建议数量 30：${lcDlg.replace(/\s+/g, ' ').slice(0, 140)}`);
  await closeDialog();

  await rowClick(lcNo, '确认移库');
  await confirmBox('确认按建议单');
  await waitToast('移库完成');
  await waitRowText(lcNo, '已确认', '确认移库后列表显示已确认');
  await waitSqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE location_id = ${LOC_CLT} AND batch_no = '${BATCH_CL}'`, (v) => Number(v) === 30, '整理目标库位 +30');
  await waitSqlOne(`SELECT COALESCE(SUM(qty_on_hand), 0) FROM wms_inventory WHERE location_id = ${LOC_CL} AND batch_no = '${BATCH_CL}'`, (v) => Number(v) === 0, '整理源库位清零');

  // 货主调拨：新建并执行（1001 → 2001）
  await clickTab('货主调拨');
  await pageClick('新建货主调拨');
  await waitFor(`${VISIBLE_DIALOG} && (${VISIBLE_DIALOG}).innerText.includes('新建货主调拨')`, '新建货主调拨弹窗');
  await setCompData('V53Ops', {
    ownerForm: {
      warehouseId: WH, locationId: LOC1, skuId: SKU_TEE, batchNo: BATCH_A, qty: 5,
      ownerId: OWNER, toOwnerId: OWNER_B, remark: `${P} 货主调拨`,
    },
  });
  await dialogClick('保存并执行');
  const tOt = await waitToast('货主调拨已完成');
  const otNo = tOt.split('：')[1].trim();
  ok(/^OT/.test(otNo), `货主调拨完成并回显单号：${otNo}`);
  await waitRowText(otNo, '已完成', '货主调拨列表显示已完成');
  await waitSqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE location_id = ${LOC1} AND batch_no = '${BATCH_A}' AND owner_id = ${OWNER}`, (v) => Number(v) === 75, '调出货主 80→75');
  await waitSqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE location_id = ${LOC1} AND batch_no = '${BATCH_A}' AND owner_id = ${OWNER_B}`, (v) => Number(v) === 5, '调入货主 +5');
  ok(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${otNo}' AND txn_type IN ('OWNER_TRANSFER_OUT','OWNER_TRANSFER_IN')`)) === 2, '货主调拨写 2 条流水');

  // 拣货合并：候选查询 → 生成合并单 → 取消
  await clickTab('拣货合并');
  await setCompData('V53Ops', { pmCandQ: { warehouseId: WH2, locationId: LOC_4101, batchNo: BATCH_PM, skuId: SKU_W } });
  await pageClick('查询候选');
  await sleep(900);
  const candText = await rowText(BATCH_PM);
  ok(candText.includes('2') && candText.includes('10'), `候选组命中 2 张任务 / 待拣合计 10：${candText.replace(/\s+/g, ' ').slice(0, 120)}`);
  await rowClick(BATCH_PM, '生成合并单');
  await confirmBox('按条件生成合并单');
  const tPm = await waitToast('合并单已生成');
  const pmNo = tPm.split('：')[1].trim();
  ok(/^PM/.test(pmNo), `合并单生成成功：${pmNo}`);
  await waitRowText(pmNo, '待完成', '合并单列表显示待完成（OPEN）');
  ok(sqlOne(`SELECT status FROM wms_pick_merge WHERE merge_no = '${pmNo}'`) === 'OPEN', '合并单落库 OPEN');

  await rowClick(pmNo, '取消');
  await promptType('改人工拣选');
  await confirmBox('取消合并');
  await waitToast('合并单已取消');
  await waitRowText(pmNo, '已取消', '取消后合并单列表显示已取消');
  ok(sqlOne(`SELECT status FROM wms_pick_merge WHERE merge_no = '${pmNo}'`) === 'CANCELLED', '合并单落库 CANCELLED');

  // ================= 页面三：审计与配置 =================
  await navigate('/v53/audit', 'V5.3 审计与配置');
  ok((await evaluate('(document.body.innerText || "").includes("V5.3 审计与配置")')), '审计与配置页加载');

  // 波次模板：新增 → 按模板生成波次 → 编辑 maxOrders → 删除
  await pageClick('新增波次模板');
  await waitFor(`${VISIBLE_DIALOG} && (${VISIBLE_DIALOG}).innerText.includes('新增波次模板')`, '新增波次模板弹窗');
  await setCompData('V53Audit', {
    templateForm: {
      templateCode: TPL, templateName: 'UI 验收波次模板', warehouseId: WH2, carrier: '', waveType: '按订单',
      releaseMode: 'MANUAL', maxOrders: 1, enabled: true, remark: `${P} 模板`,
    },
  });
  await dialogClick('保存');
  await waitToast('波次模板已保存');
  await waitRowText(TPL, 'UI 验收波次模板', '波次模板已出现在列表');
  ok(sqlOne(`SELECT CONCAT(enabled, '|', max_orders) FROM wms_wave_template WHERE template_code = '${TPL}' AND deleted = 0`) === '1|1', '模板落库 enabled=1 / max_orders=1');

  await rowClick(TPL, '按模板生成波次');
  await confirmBox('按模板');
  const tWave = await waitToast('波次已生成');
  const waveNo = tWave.split('：')[1].split('（')[0].trim();
  ok(/^WV/.test(waveNo), `按模板生成波次成功：${waveNo}`);
  waves.push(waveNo);
  await waitSqlOne(`SELECT status FROM wms_wave WHERE wave_no = '${waveNo}'`, (v) => v === 'RELEASED', '波次落库 RELEASED');
  await waitSqlOne(`SELECT order_count FROM wms_wave WHERE wave_no = '${waveNo}'`, (v) => Number(v) >= 1, '波次 order_count ≥ 1（模板上限 1）');
  ok(Number(sqlOne(`SELECT COUNT(*) FROM wms_pick_task WHERE wave_no = '${waveNo}'`)) >= 1, '波次生成至少 1 张拣货任务');

  await rowClick(TPL, '编辑');
  await waitFor(`${VISIBLE_DIALOG} && (${VISIBLE_DIALOG}).innerText.includes('编辑波次模板')`, '编辑波次模板弹窗');
  await sleep(400);
  ok((await evaluate(`(${VISIBLE_DIALOG}).innerText.includes('新增波次模板') === false`)), '编辑弹窗标题为编辑波次模板');
  await compEval('V53Audit', "vm.templateForm.maxOrders = 3; vm.templateForm.templateName = 'UI 验收波次模板-改'; return 'ok';");
  await dialogClick('保存');
  await waitToast('波次模板已保存');
  await waitSqlOne(`SELECT CONCAT(max_orders, '|', template_name) FROM wms_wave_template WHERE template_code = '${TPL}' AND deleted = 0`,
    (v) => v === '3|UI 验收波次模板-改', '模板编辑落库 max_orders=3 / 新名称');
  await waitRowText(TPL, 'UI 验收波次模板-改', '模板列表刷新为新名称');

  await rowClick(TPL, '删除');
  await confirmBox('删除模板');
  await waitToast('模板已删除');
  await waitRowGone(TPL, '删除后模板不再显示');
  ok(Number(sqlOne(`SELECT COUNT(*) FROM wms_wave_template WHERE template_code = '${TPL}' AND deleted = 0`)) === 0, '模板软删（deleted=0 计数 0）');

  // 异常升级：新增规则 → 立即扫描
  await clickTab('异常升级');
  await pageClick('新增升级规则');
  await waitFor(`${VISIBLE_DIALOG} && (${VISIBLE_DIALOG}).innerText.includes('新增升级规则')`, '新增升级规则弹窗');
  await setCompData('V53Audit', {
    ruleForm: { ruleCode: ESC, ruleName: 'UI 验收升级规则', thresholdMinutes: 99990, escalateToRole: 'warehouse_manager', enabled: true, remark: `${P} 规则` },
  });
  await dialogClick('保存');
  await waitToast('升级规则已保存');
  await waitRowText(ESC, 'UI 验收升级规则', '升级规则已出现在列表');
  const ruleRow = sqlOne(`SELECT CONCAT(threshold_minutes, '|', enabled, '|', escalate_to_role) FROM wms_escalation_rule WHERE rule_code = '${ESC}'`);
  ok(ruleRow === '99990|1|warehouse_manager', `升级规则落库 99990 / 1 / warehouse_manager（实际 ${ruleRow}）`);

  await pageClick('立即扫描');
  const tScan = await waitToast('条启用规则');
  ok(/扫描 \d+ 条启用规则，升级 \d+ 条超时异常单/.test(tScan), `立即扫描提示：${tScan}`);

  // 仓库授权：授权 owner_a → 4201，查询，撤销
  await clickTab('仓库授权');
  await sleep(600);
  await pageClick('授权仓库');
  await waitFor(`${VISIBLE_DIALOG} && (${VISIBLE_DIALOG}).innerText.includes('授权仓库')`, '授权仓库弹窗');
  await sleep(400);
  await setCompData('V53Audit', { grantForm: { userId: AUTH_USER, warehouseIds: [AUTH_WH] } });
  await dialogClick('授权');
  const tGrant = await waitToast('授权完成');
  ok(tGrant.includes('1'), `授权完成提示新增 1 条：${tGrant}`);
  ok(Number(sqlRawOne(`SELECT COUNT(*) FROM sys_user_warehouse WHERE user_id = ${AUTH_USER} AND warehouse_id = ${AUTH_WH}`)) === 1, '授权落库 sys_user_warehouse');

  await setCompData('V53Audit', { authUser: AUTH_USER });
  await pageClick('查询');
  await waitRowMatch(['owner_a', 'WH-V51-R'], '授权列表按用户筛选命中 owner_a → WH-V51-R');
  await rowClickMatch(['owner_a', 'WH-V51-R'], '撤销');
  await confirmBox('撤销用户');
  await waitToast('已撤销');
  await waitRowGone('WH-V51-R', '撤销后列表不再显示该授权');
  ok(Number(sqlOne(`SELECT COUNT(*) FROM sys_user_warehouse WHERE user_id = ${AUTH_USER} AND warehouse_id = ${AUTH_WH}`)) === 0, '撤销后授权行已删除');
  ok(Number(sqlOne(`SELECT COUNT(*) FROM sys_user_warehouse WHERE user_id = ${AUTH_USER} AND warehouse_id = ${WH} AND deleted = 0`)) === 1, '既有 1001 授权未被误删');

  // 审计追踪：按种子审计（SKU-1001 / shelf_life）筛选
  await clickTab('审计追踪');
  await setCompData('V53Audit', { auQ: { bizType: 'wms_sku', bizNo: 'SKU-1001', fieldName: 'shelf_life' } });
  await pageClick('查询');
  const auRow = await waitRowText('SKU-1001', 'shelf_life', '审计追踪命中种子审计行');
  ok(auRow.includes('180') && auRow.includes('365'), `审计行展示旧值 180 → 新值 365：${auRow.replace(/\s+/g, ' ').slice(0, 160)}`);
  ok(auRow.includes('wms_sku') && auRow.includes('admin'), '审计行带业务类型 wms_sku 与操作人 admin');

  // 差错率：仓库 1001 近 7 天，四卡片数字与 SQL 口径一致
  await clickTab('差错率');
  await sleep(500);
  await setCompData('V53Audit', { erQ: { warehouseId: WH, days: 7 } });
  await pageClick('查询');
  await sleep(900);
  const statNums = await evaluate(`[...document.querySelectorAll('.stat-num')].map(x => (x.innerText || '').trim())`);
  ok(statNums.length === 4, `差错率 4 个统计卡片（实际 ${statNums.length}）`);
  const sqlEx = `SELECT COUNT(*) FROM wms_exception_order WHERE deleted = 0 AND create_time >= DATE_SUB(NOW(), INTERVAL 7 DAY) AND warehouse_id = ${WH}`;
  const sqlChk = `SELECT COUNT(*) FROM wms_pda_check_record c JOIN wms_outbound_order o ON o.id = c.order_id
      WHERE c.deleted = 0 AND c.status = 'FAILED' AND c.create_time >= DATE_SUB(NOW(), INTERVAL 7 DAY) AND o.warehouse_id = ${WH}`;
  const sqlShort = `SELECT COUNT(*) FROM wms_outbound_order_item oi JOIN wms_outbound_order o ON o.id = oi.order_id
      WHERE oi.deleted = 0 AND IFNULL(oi.picked_qty,0) > 0 AND IFNULL(oi.picked_qty,0) < IFNULL(oi.order_qty,0)
      AND oi.update_time >= DATE_SUB(NOW(), INTERVAL 7 DAY) AND o.warehouse_id = ${WH}`;
  const nEx = Number(sqlOne(sqlEx)), nChk = Number(sqlOne(sqlChk)), nSh = Number(sqlOne(sqlShort));
  const shown = statNums.map(Number);
  ok(shown[0] === nEx, `异常单数 ${shown[0]} 与 SQL 一致（${nEx}）`);
  ok(shown[1] === nChk, `复核差异数 ${shown[1]} 与 SQL 一致（${nChk}）`);
  ok(shown[2] === nSh, `短拣数 ${shown[2]} 与 SQL 一致（${nSh}）`);
  ok(shown[3] === shown[0] + shown[1] + shown[2], `合计 ${shown[3]} = 三项之和`);
  const erTabs = await evaluate(`[...document.querySelectorAll('.el-tabs--card .el-tabs__item')].map(x => (x.innerText || '').trim())`);
  ok(erTabs.length >= 3, `差错率明细子页签 ≥ 3 个（实际 ${erTabs.length}：${erTabs.join('/')}）`);

  cleanup();
  ok(Number(sqlOne(`SELECT COUNT(*) FROM wms_replenish_task WHERE remark LIKE '${P}%'`)) === 0, '补货夹具已清理');
  ok(Number(sqlOne(`SELECT COUNT(*) FROM wms_outbound_order WHERE id IN (${ORD_IDS.join(',')})`)) === 0, '出库单夹具已清理');
  ok(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory WHERE batch_no LIKE '${P}%'`)) === 0, '库存夹具已清理');
  ok(Number(sqlRawOne(`SELECT COUNT(*) FROM sys_user_warehouse WHERE user_id = ${AUTH_USER} AND warehouse_id = ${AUTH_WH}`)) === 0, '临时授权已清理');
  console.log(`\nV5.3 UI 结果：${checks - failures}/${checks} 断言通过`);
  shutdown(failures ? 1 : 0);
}

main().catch((e) => {
  console.error(`\nV5.3 UI 失败：${e.message}`);
  try { cleanup(); console.error('夹具已清理'); } catch { /* ignore */ }
  shutdown(1);
});
