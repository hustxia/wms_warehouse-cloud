#!/usr/bin/env node
/**
 * WMS V5.3 作业补缺与审批挂载端到端验证（S8）。
 *
 * 与 e2e-cloud / v40 / v41 / v51 / v52 独立：夹具前缀 `V53-<run>` 与固定夹具 ID（539xxx），
 * 自建自清，不触碰既有 seed 现场（不改 IB-DEMO-0001 / OB-DEMO-0001 状态与库存）。
 *
 * 覆盖 F-01~F-16：
 *   F-01 出库审核（提交/通过/拒绝、待审/被拒不可分配、通过后可分配、幂等）
 *   F-02/F-03 调拨申请（提交/取消/拒绝/通过挂载 V4.1 调拨单并出库、乱序跃迁 40001）
 *   F-04 货主调拨（调出货主减/调入货主增、双流水、总量守恒）
 *   F-05 补货任务 / F-07 下架任务（一出一进、可用不足、重复执行、取消）
 *   F-06 库位整理（建议→确认移库、明细 MOVED、取消守卫）
 *   F-08 波次模板（CRUD、最大单数上限、停用拒用、无已分配单 40001）
 *   F-09 拣货合并（候选分组、生成、源任务未 DONE 拒结束、完成、取消）
 *   F-10 PDA 盲收（响应无任何数量字段、提交只回 recordNo/receivedQty、记录分页带 expectedQty）
 *   F-11 移动端退货收货（扫码→收货→上架复用 V5.1 内核与校验）
 *   F-12 移动端补货（任务列表、扫码认领、条码/库位校验、确认执行）
 *   F-13 仓库数据权限（meta 范围、查询 403、写入 40001、列表收窄、授权/撤销实时生效、admin 直通）
 *   F-14 字段级审计（改主数据写 old→new、同值不记、改两次两条、按业务/单号/字段过滤）
 *   F-15 差错率（异常单+复核差异+短拣三来源与 SQL 口径一致、合计守恒、越权 403）
 *   F-16 异常升级（规则保存/分页、超时单写升级记录+站内通知各 1 条、重复扫描不重复）
 */
import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';

const GATEWAY = process.env.GATEWAY_URL || 'http://127.0.0.1:8100';
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
const INV_DB = process.env.INV_DB || 'wms_inventory';
// V5.3 新表都在主库（V53OpsService 不标 @DS）；库存/流水/调拨/在途/退货在库存独立库
const INV_TABLES = [
  'wms_inventory_txn', 'wms_inventory', 'wms_allocation', 'wms_wh_transfer', 'wms_transit_stock',
  'wms_return_request', 'wms_return_receipt', 'wms_return_disposal',
];
const RUN = randomBytes(3).toString('hex');

// ---------- 固定夹具常量 ----------
const WH = 1001, WH2 = 4101, WH_X = 4102;
const ZONE_1001 = 1002; // Z-STO 存储区
const LOC_A = 539001, LOC_B = 539002, LOC_OFF = 539003, LOC_STG = 539004, LOC_CL = 539005,
  LOC_CLT = 539006, LOC_RET = 539007;
const LOC_4101 = 410101, LOC_4102 = 410201;
const OWNER = 1001, OWNER_B = 2001;
const SKU_TEE = 1002, SKU_CL = 1001, SKU_W = 7;
const SKU_TEE_BARCODE = '6900000000028', SKU_TEE_CODE = 'SKU-1002';
const BATCH_A = `V53-${RUN}-A`, BATCH_OFF = `V53-${RUN}-OFF`, BATCH_CL1 = `V53-${RUN}-CL1`,
  BATCH_CL2 = `V53-${RUN}-CL2`, BATCH_W = `V53-${RUN}-W`, BATCH_RET = `V53-${RUN}-RET`;
const BATCH_PM = `V53-${RUN}-PM`, BATCH_PM2 = `V53-${RUN}-PM2`;

const INV_A = 539301, INV_OFF = 539302, INV_CL1 = 539303, INV_CL2 = 539304, INV_W = 539305;
const TXN1 = 539401;
// 出库单夹具（admin 操作；归属 4101 仓，避开 1001 仓种子库存，分配只命中 INV_W）
const ORD_W1 = 539210, ORD_W2 = 539211, ORD_M1 = 539212, ORD_M2 = 539213, ORD_M3 = 539214,
  ORD_M4 = 539215, ORD_W3 = 539216;
const ITM_W1 = 539220, ITM_W2 = 539221, ITM_M1 = 539222, ITM_M2 = 539223, ITM_M3 = 539224,
  ITM_M4 = 539225, ITM_W3 = 539226;
const PT_M1 = 539251, PT_M2 = 539252, PT_M3 = 539253, PT_M4 = 539254;
const EX1 = 539101, EX2 = 539102, EX3 = 539103;
const ORD_IDS = [ORD_W1, ORD_W2, ORD_W3, ORD_M1, ORD_M2, ORD_M3, ORD_M4];
const LOC_IDS = [LOC_A, LOC_B, LOC_OFF, LOC_STG, LOC_CL, LOC_CLT, LOC_RET];
const INV_IDS = [INV_A, INV_OFF, INV_CL1, INV_CL2, INV_W];

const WH1 = 'WH-DEMO', WH2_CODE = 'WH-V41-N', WH2_NAME = 'V4.1 华北调拨仓';
const SUP_CODE = `SUP-V53-${RUN}`;
const TPL_A = `TPL-V53-${RUN}-A`, TPL_B = `TPL-V53-${RUN}-B`;
const ESC_RULE = `ESC-V53-${RUN}`;

let checks = 0, failures = 0, stepName = '';
let TOKEN, TOK_MGR, TOK_OP;
const waves = [];
const addedAuth = [];

const oW1No = `V53-${RUN}-1`, oW2No = `V53-${RUN}-9`, oW3No = `V53-${RUN}-3`,
  oM1No = `V53-${RUN}-M1`, oM2No = `V53-${RUN}-M2`, oM3No = `V53-${RUN}-M3`, oM4No = `V53-${RUN}-M4`;

function assert(cond, msg) {
  checks++;
  if (!cond) { failures++; throw new Error(`[${stepName}] 断言失败：${msg}`); }
}
function eq(actual, expected, msg) {
  const na = Number(actual), ne = Number(expected);
  const pass = String(actual) !== '' && String(expected) !== '' && !Number.isNaN(na) && !Number.isNaN(ne)
    ? Math.abs(na - ne) < 1e-6 : String(actual) === String(expected);
  assert(pass, `${msg}（期望 ${expected}，实际 ${actual}）`);
}
function ok(cond, msg) { assert(!!cond, msg); }
function includes(text, part, msg) {
  assert(String(text == null ? '' : text).includes(part), `${msg}（未包含「${part}」：${String(text).slice(0, 160)}）`);
}

function qualifyInv(query) {
  let out = String(query);
  for (const t of [...INV_TABLES].sort((a, b) => b.length - a.length)) {
    out = out.replace(new RegExp(`(?<![\\w.])${t}(?![\\w.])`, 'g'), `${INV_DB}.${t}`);
  }
  return out;
}
function execMysql(query) {
  try {
    const out = execFileSync(MYSQL_BIN,
      [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
        '-e', query, DB_NAME],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 32 * 1024 * 1024 });
    return out.split('\n').map((l) => l.replace(/\r$/, '')).filter(Boolean).map((l) => l.split('\t'));
  } catch (e) {
    const detail = String(e.stderr || e.message || '')
      .split('\n').filter((l) => l && !l.includes('Using a password')).slice(0, 5).join(' | ');
    throw new Error(`SQL 失败：${detail}\n${String(query).trim().slice(0, 240)}`);
  }
}
function sql(query) { return execMysql(qualifyInv(query)); }
function sqlRaw(query) { return execMysql(String(query)); }
function sqlOne(q) { const r = sql(q); return r.length ? r[0][0] : null; }
function sqlRawOne(q) { const r = sqlRaw(q); return r.length ? r[0][0] : null; }
function sqlObjects(q) {
  const out = execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '--raw', '--default-character-set=utf8mb4',
      '-e', qualifyInv(q), DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], maxBuffer: 32 * 1024 * 1024 });
  const lines = out.split('\n').map((l) => l.replace(/\r$/, '')).filter(Boolean);
  if (!lines.length) return [];
  const cols = lines[0].split('\t');
  return lines.slice(1).map((line) => {
    const vals = line.split('\t');
    return Object.fromEntries(cols.map((c, i) => [c, vals[i]]));
  });
}
const invRows = (q) => sqlObjects(q);
function qtyAt(loc, batch, owner = OWNER, sku = SKU_TEE, wh = WH) {
  const r = invRows(`SELECT qty_on_hand, qty_locked FROM wms_inventory WHERE warehouse_id = ${wh}
    AND owner_id = ${owner} AND sku_id = ${sku} AND location_id = ${loc} AND batch_no = '${batch}'`);
  return r.length ? Number(r[0].qty_on_hand) : null;
}
function txnCount(type, refNo) {
  return Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE deleted = 0 AND txn_type = '${type}'
    AND ref_order_no = '${refNo}'`));
}

async function raw(method, url, body, headers) {
  const ctrl = new AbortController();
  const t = setTimeout(() => ctrl.abort(), 25000);
  try {
    const res = await fetch(url, {
      method,
      headers: headers || { 'Content-Type': 'application/json', Authorization: `Bearer ${TOKEN}` },
      body: body === undefined || body === null ? undefined : JSON.stringify(body),
      signal: ctrl.signal,
    });
    const text = await res.text();
    let json = null;
    try { json = JSON.parse(text); } catch { /* 非 JSON */ }
    return { status: res.status, json, text };
  } finally { clearTimeout(t); }
}
const headersOf = (tok) => ({ 'Content-Type': 'application/json', Authorization: `Bearer ${tok}` });
async function api(method, path, body, label) {
  const r = await raw(method, GATEWAY + path, body);
  assert(r.status === 200, `${label || path} HTTP ${r.status}：${r.text.slice(0, 160)}`);
  assert(r.json && r.json.code === 200, `${label || path} 业务码非 200：${r.text.slice(0, 240)}`);
  return r.json.data;
}
async function apiAs(tok, method, path, body, label) {
  const r = await raw(method, GATEWAY + path, body, headersOf(tok));
  assert(r.status === 200, `${label || path} HTTP ${r.status}：${r.text.slice(0, 160)}`);
  assert(r.json && r.json.code === 200, `${label || path} 业务码非 200：${r.text.slice(0, 240)}`);
  return r.json.data;
}
async function failAs(tok, method, path, body, code, label, msgPart) {
  const r = await raw(method, GATEWAY + path, body, headersOf(tok));
  assert(r.status === 200, `${label || path} 应 HTTP 200（业务异常契约），实际 ${r.status}：${r.text.slice(0, 160)}`);
  assert(r.json && r.json.code === code,
    `${label || path} 应业务码 ${code}，实际 ${r.json && r.json.code}：${r.text.slice(0, 240)}`);
  if (msgPart) includes(r.json.msg, msgPart, `${label || path} 提示`);
  return r.json;
}
const fail = (method, path, body, code, label, msgPart) => failAs(TOKEN, method, path, body, code, label, msgPart);
async function postWith(tok, path, body) { return raw('POST', GATEWAY + path, body, headersOf(tok)); }
async function getWith(tok, path) { return raw('GET', GATEWAY + path, undefined, headersOf(tok)); }

async function step(name, fn) {
  stepName = name;
  process.stdout.write(`\n[${name}]\n`);
  await fn();
  console.log(`  通过，累计断言 ${checks}`);
}

function issueToken(username, tag) {
  const token = `v53-${RUN}-${tag}`;
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${token}', '${username}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  return token;
}

// ==================== 夹具 ====================

function cleanup() {
  for (const w of waves) { try { sql(`DELETE FROM wms_wave WHERE wave_no = '${w}'`); } catch { /* ignore */ } }
  waves.length = 0;
  const ordIn = ORD_IDS.join(',');
  sql(`DELETE FROM wms_pick_task WHERE task_no LIKE 'PT-V53-${RUN}%' OR order_id IN (${ordIn})`);
  sql(`DELETE FROM wms_allocation WHERE order_id IN (${ordIn})`);
  sql(`DELETE FROM wms_outbound_order_item WHERE order_id IN (${ordIn})`);
  sql(`DELETE FROM wms_outbound_order WHERE id IN (${ordIn}) OR order_no LIKE 'V53-${RUN}%'`);
  // V5.3 主库单据（按幂等键/业务码前缀）
  sql(`DELETE FROM wms_transit_stock WHERE transfer_id IN (SELECT id FROM wms_wh_transfer WHERE remark LIKE 'V5.3 调拨申请%')`);
  sql(`DELETE FROM wms_wh_transfer WHERE remark LIKE 'V5.3 调拨申请%'`);
  sql(`DELETE FROM wms_transfer_apply WHERE request_id LIKE 'v53-${RUN}-%' OR reason LIKE 'V53-${RUN}%'`);
  sql(`DELETE FROM wms_owner_transfer WHERE request_id LIKE 'v53-${RUN}-%' OR remark LIKE 'V53-${RUN}%'`);
  sql(`DELETE FROM wms_replenish_task WHERE request_id LIKE 'v53-${RUN}-%' OR remark LIKE 'V53-${RUN}%'`);
  sql(`DELETE FROM wms_off_shelf_task WHERE request_id LIKE 'v53-${RUN}-%' OR reason LIKE 'V53-${RUN}%'`);
  sql(`DELETE FROM wms_loc_clean_item WHERE order_id IN (SELECT id FROM wms_loc_clean_order WHERE request_id LIKE 'v53-${RUN}-%')`);
  sql(`DELETE FROM wms_loc_clean_order WHERE request_id LIKE 'v53-${RUN}-%'`);
  sql(`DELETE FROM wms_pick_merge WHERE request_id LIKE 'v53-${RUN}-%'`);
  sql(`DELETE FROM wms_blind_receive WHERE request_id LIKE 'v53-${RUN}-%' OR inbound_order_no = 'V53-${RUN}-NONE'`);
  sql(`DELETE FROM wms_wave_template WHERE template_code LIKE 'TPL-V53-${RUN}%'`);
  sql(`DELETE FROM wms_escalation_log WHERE rule_code LIKE 'ESC-V53-${RUN}%' OR biz_id IN (${EX1},${EX2},${EX3})`);
  sql(`DELETE FROM wms_notify_message WHERE msg_type = 'ESCALATION' AND ref_id IN (${EX1},${EX2},${EX3})`);
  sql(`DELETE FROM wms_escalation_rule WHERE rule_code LIKE 'ESC-V53-${RUN}%'`);
  sql(`DELETE FROM wms_exception_order WHERE exception_no LIKE 'EX-V53-${RUN}%'`);
  sql(`DELETE FROM wms_data_audit_log WHERE biz_no LIKE 'SUP-V53-${RUN}%'`);
  sql(`DELETE FROM wms_supplier WHERE supplier_code LIKE 'SUP-V53-${RUN}%'`);
  // 库存独立库：退货与库存夹具
  sql(`DELETE FROM wms_return_disposal WHERE rma_no IN (SELECT rma_no FROM wms_return_request WHERE source_order_no LIKE 'V53-${RUN}%')`);
  sql(`DELETE FROM wms_return_receipt WHERE rma_no IN (SELECT rma_no FROM wms_return_request WHERE source_order_no LIKE 'V53-${RUN}%')`);
  sql(`DELETE FROM wms_return_request WHERE source_order_no LIKE 'V53-${RUN}%'`);
  sql(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE 'V53-${RUN}%' OR id IN (${TXN1},${TXN1 + 1},${TXN1 + 2},${TXN1 + 3},${TXN1 + 4})`);
  sql(`DELETE FROM wms_inventory WHERE batch_no LIKE 'V53-${RUN}%' OR id IN (${INV_IDS.join(',')})`);
  sql(`DELETE FROM wms_location WHERE id IN (${LOC_IDS.join(',')})`);
  // 幂等日志：V53OpsService 走主库，V4.1/V5.1（@DS("inv")）走库存库
  sqlRaw(`DELETE FROM wms_warehouse.wms_request_log WHERE request_id LIKE 'v53-${RUN}-%'`);
  sqlRaw(`DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE 'v53-${RUN}-%'`);
  for (const a of addedAuth) {
    try { sqlRaw(`DELETE FROM sys_user_warehouse WHERE user_id = ${a.userId} AND warehouse_id = ${a.warehouseId}`); } catch { /* ignore */ }
  }
  addedAuth.length = 0;
  sqlRaw(`DELETE FROM sys_session WHERE token LIKE 'v53-${RUN}-%'`);
}

function fixture() {
  cleanup();
  sql(`INSERT INTO wms_location (id, warehouse_id, zone_id, location_code, location_type, status, deleted) VALUES
    (${LOC_A}, ${WH}, ${ZONE_1001}, 'V53-${RUN}-L1', 'STORAGE', 1, 0),
    (${LOC_B}, ${WH}, ${ZONE_1001}, 'V53-${RUN}-L2', 'STORAGE', 1, 0),
    (${LOC_OFF}, ${WH}, ${ZONE_1001}, 'V53-${RUN}-L3', 'STORAGE', 1, 0),
    (${LOC_STG}, ${WH}, ${ZONE_1001}, 'V53-${RUN}-L4', 'STORAGE', 1, 0),
    (${LOC_CL}, ${WH}, ${ZONE_1001}, 'V53-${RUN}-L5', 'STORAGE', 1, 0),
    (${LOC_CLT}, ${WH}, ${ZONE_1001}, 'V53-${RUN}-L6', 'STORAGE', 1, 0),
    (${LOC_RET}, ${WH}, ${ZONE_1001}, 'V53-${RUN}-L7', 'STORAGE', 1, 0)`);
  sql(`INSERT INTO wms_inventory
      (id, warehouse_id, owner_id, sku_id, location_id, batch_no, qty_on_hand, qty_allocated, qty_locked,
       version, updated_at, create_time, update_time, create_by, update_by, deleted) VALUES
      (${INV_A}, ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC_A}, '${BATCH_A}', 100, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_OFF}, ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC_OFF}, '${BATCH_OFF}', 40, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_CL1}, ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC_CL}, '${BATCH_CL1}', 30, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_CL2}, ${WH}, ${OWNER}, ${SKU_CL}, ${LOC_CL}, '${BATCH_CL2}', 20, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_W}, ${WH2}, ${OWNER}, ${SKU_W}, ${LOC_4101}, '${BATCH_W}', 50, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0)`);
  sql(`INSERT INTO wms_inventory_txn
      (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
       qty_change, qty_before, qty_after, ref_order_no, operator_id, remark,
       created_at, create_time, update_time, create_by, update_by, deleted) VALUES
      (${TXN1}, 'TXN-V53-${RUN}-1', 'INIT', ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC_A}, '${BATCH_A}', 100, 0, 100, 'V53-${RUN}-INIT', 1, 'V5.3 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 1}, 'TXN-V53-${RUN}-2', 'INIT', ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC_OFF}, '${BATCH_OFF}', 40, 0, 40, 'V53-${RUN}-INIT', 1, 'V5.3 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 2}, 'TXN-V53-${RUN}-3', 'INIT', ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC_CL}, '${BATCH_CL1}', 30, 0, 30, 'V53-${RUN}-INIT', 1, 'V5.3 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 3}, 'TXN-V53-${RUN}-4', 'INIT', ${WH}, ${OWNER}, ${SKU_CL}, ${LOC_CL}, '${BATCH_CL2}', 20, 0, 20, 'V53-${RUN}-INIT', 1, 'V5.3 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 4}, 'TXN-V53-${RUN}-5', 'INIT', ${WH2}, ${OWNER}, ${SKU_W}, ${LOC_4101}, '${BATCH_W}', 50, 0, 50, 'V53-${RUN}-INIT', 1, 'V5.3 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0)`);
  // 出库单夹具（4101 仓）：W1 走审核→分配→波次；W3 走拒绝；W2 直接 ALLOCATED 作为 maxOrders 上限的第二张
  sql(`INSERT INTO wms_outbound_order
      (id, order_no, order_type, warehouse_id, owner_id, status, priority, carrier, audit_status, deleted, create_time, update_time) VALUES
      (${ORD_W1}, '${oW1No}', 'SALES', ${WH2}, ${OWNER}, 'CREATED', 0, NULL, 'APPROVED', 0, NOW(), NOW()),
      (${ORD_W2}, '${oW2No}', 'SALES', ${WH2}, ${OWNER}, 'ALLOCATED', 0, NULL, 'APPROVED', 0, NOW(), NOW()),
      (${ORD_W3}, '${oW3No}', 'SALES', ${WH2}, ${OWNER}, 'CREATED', 0, NULL, 'APPROVED', 0, NOW(), NOW()),
      (${ORD_M1}, '${oM1No}', 'SALES', ${WH2}, ${OWNER}, 'ALLOCATED', 0, NULL, 'APPROVED', 0, NOW(), NOW()),
      (${ORD_M2}, '${oM2No}', 'SALES', ${WH2}, ${OWNER}, 'ALLOCATED', 0, NULL, 'APPROVED', 0, NOW(), NOW()),
      (${ORD_M3}, '${oM3No}', 'SALES', ${WH2}, ${OWNER}, 'ALLOCATED', 0, NULL, 'APPROVED', 0, NOW(), NOW()),
      (${ORD_M4}, '${oM4No}', 'SALES', ${WH2}, ${OWNER}, 'ALLOCATED', 0, NULL, 'APPROVED', 0, NOW(), NOW())`);
  sql(`INSERT INTO wms_outbound_order_item
      (id, order_id, line_no, sku_id, batch_no, order_qty, allocated_qty, picked_qty, shipped_qty, status, owner_id, deleted, create_time, update_time) VALUES
      (${ITM_W1}, ${ORD_W1}, 1, ${SKU_W}, '${BATCH_W}', 5, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW()),
      (${ITM_W2}, ${ORD_W2}, 1, ${SKU_W}, '${BATCH_W}', 3, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW()),
      (${ITM_W3}, ${ORD_W3}, 1, ${SKU_W}, '${BATCH_W}', 2, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW()),
      (${ITM_M1}, ${ORD_M1}, 1, ${SKU_W}, '${BATCH_PM}', 4, 4, 0, 0, 'DONE', ${OWNER}, 0, NOW(), NOW()),
      (${ITM_M2}, ${ORD_M2}, 1, ${SKU_W}, '${BATCH_PM}', 6, 6, 0, 0, 'DONE', ${OWNER}, 0, NOW(), NOW()),
      (${ITM_M3}, ${ORD_M3}, 1, ${SKU_W}, '${BATCH_PM2}', 2, 2, 0, 0, 'DONE', ${OWNER}, 0, NOW(), NOW()),
      (${ITM_M4}, ${ORD_M4}, 1, ${SKU_W}, '${BATCH_PM2}', 3, 3, 0, 0, 'DONE', ${OWNER}, 0, NOW(), NOW())`);
  // 拣货任务夹具：M1/M2 一组（PM），M3/M4 一组（PM2），均在 410101 / SKU_W / 待拣
  sql(`INSERT INTO wms_pick_task
      (id, task_no, order_id, item_id, sku_id, location_id, batch_no, task_qty, picked_qty, status, owner_id, deleted) VALUES
      (${PT_M1}, 'PT-V53-${RUN}-M1', ${ORD_M1}, ${ITM_M1}, ${SKU_W}, ${LOC_4101}, '${BATCH_PM}', 4, 0, 'PENDING', ${OWNER}, 0),
      (${PT_M2}, 'PT-V53-${RUN}-M2', ${ORD_M2}, ${ITM_M2}, ${SKU_W}, ${LOC_4101}, '${BATCH_PM}', 6, 0, 'PENDING', ${OWNER}, 0),
      (${PT_M3}, 'PT-V53-${RUN}-M3', ${ORD_M3}, ${ITM_M3}, ${SKU_W}, ${LOC_4101}, '${BATCH_PM2}', 2, 0, 'PENDING', ${OWNER}, 0),
      (${PT_M4}, 'PT-V53-${RUN}-M4', ${ORD_M4}, ${ITM_M4}, ${SKU_W}, ${LOC_4101}, '${BATCH_PM2}', 3, 0, 'PENDING', ${OWNER}, 0)`);
  // 异常单夹具：EX1 超时 OPEN（3 小时前）；EX2 刚建 OPEN；EX3 超时但 CLOSED
  sql(`INSERT INTO wms_exception_order
      (id, exception_no, exception_type, warehouse_id, title, content, status, priority, request_id, create_time, update_time, deleted) VALUES
      (${EX1}, 'EX-V53-${RUN}-1', 'OTHER', ${WH}, 'V53 升级夹具-超时', 'e2e', 'OPEN', 0, 'v53-${RUN}-ex1', DATE_SUB(NOW(), INTERVAL 3 HOUR), NOW(), 0),
      (${EX2}, 'EX-V53-${RUN}-2', 'OTHER', ${WH}, 'V53 升级夹具-新建', 'e2e', 'OPEN', 0, 'v53-${RUN}-ex2', NOW(), NOW(), 0),
      (${EX3}, 'EX-V53-${RUN}-3', 'OTHER', ${WH}, 'V53 升级夹具-已关', 'e2e', 'CLOSED', 0, 'v53-${RUN}-ex3', DATE_SUB(NOW(), INTERVAL 3 HOUR), NOW(), 0)`);
}

function assertClean() {
  const zeros = [
    [`SELECT COUNT(*) FROM wms_transfer_apply WHERE request_id LIKE 'v53-${RUN}-%'`, '调拨申请夹具'],
    [`SELECT COUNT(*) FROM wms_owner_transfer WHERE request_id LIKE 'v53-${RUN}-%'`, '货主调拨夹具'],
    [`SELECT COUNT(*) FROM wms_replenish_task WHERE request_id LIKE 'v53-${RUN}-%'`, '补货任务夹具'],
    [`SELECT COUNT(*) FROM wms_off_shelf_task WHERE request_id LIKE 'v53-${RUN}-%'`, '下架任务夹具'],
    [`SELECT COUNT(*) FROM wms_loc_clean_order WHERE request_id LIKE 'v53-${RUN}-%'`, '库位整理夹具'],
    [`SELECT COUNT(*) FROM wms_loc_clean_item WHERE order_id NOT IN (SELECT id FROM wms_loc_clean_order)`, '整理明细孤儿'],
    [`SELECT COUNT(*) FROM wms_pick_merge WHERE request_id LIKE 'v53-${RUN}-%'`, '拣货合并夹具'],
    [`SELECT COUNT(*) FROM wms_blind_receive WHERE request_id LIKE 'v53-${RUN}-%'`, '盲收记录夹具'],
    [`SELECT COUNT(*) FROM wms_wave_template WHERE template_code LIKE 'TPL-V53-${RUN}%'`, '波次模板夹具'],
    [`SELECT COUNT(*) FROM wms_escalation_rule WHERE rule_code LIKE 'ESC-V53-${RUN}%'`, '升级规则夹具'],
    [`SELECT COUNT(*) FROM wms_escalation_log WHERE rule_code LIKE 'ESC-V53-${RUN}%' OR biz_id IN (${EX1},${EX2},${EX3})`, '升级记录夹具'],
    [`SELECT COUNT(*) FROM wms_notify_message WHERE msg_type = 'ESCALATION' AND ref_id IN (${EX1},${EX2},${EX3})`, '升级通知夹具'],
    [`SELECT COUNT(*) FROM wms_exception_order WHERE exception_no LIKE 'EX-V53-${RUN}%'`, '异常单夹具'],
    [`SELECT COUNT(*) FROM wms_supplier WHERE supplier_code LIKE 'SUP-V53-${RUN}%'`, '供应商夹具'],
    [`SELECT COUNT(*) FROM wms_data_audit_log WHERE biz_no LIKE 'SUP-V53-${RUN}%'`, '审计日志夹具'],
    [`SELECT COUNT(*) FROM wms_outbound_order WHERE id IN (${ORD_IDS.join(',')}) OR order_no LIKE 'V53-${RUN}%'`, '出库单夹具'],
    [`SELECT COUNT(*) FROM wms_outbound_order_item WHERE order_id IN (${ORD_IDS.join(',')})`, '出库明细夹具'],
    [`SELECT COUNT(*) FROM wms_pick_task WHERE task_no LIKE 'PT-V53-${RUN}%' OR order_id IN (${ORD_IDS.join(',')})`, '拣货任务夹具'],
    [`SELECT COUNT(*) FROM wms_allocation WHERE order_id IN (${ORD_IDS.join(',')})`, '分配明细夹具'],
    [`SELECT COUNT(*) FROM wms_return_request WHERE source_order_no LIKE 'V53-${RUN}%'`, '退货预约夹具'],
    [`SELECT COUNT(*) FROM wms_return_receipt WHERE rma_no NOT IN (SELECT rma_no FROM wms_return_request)`, '退货收货孤儿'],
    [`SELECT COUNT(*) FROM wms_inventory WHERE batch_no LIKE 'V53-${RUN}%' OR id IN (${INV_IDS.join(',')})`, '库存夹具'],
    [`SELECT COUNT(*) FROM wms_inventory_txn WHERE batch_no LIKE 'V53-${RUN}%'`, '库存流水夹具'],
    [`SELECT COUNT(*) FROM wms_location WHERE id IN (${LOC_IDS.join(',')})`, '库位夹具'],
    [`SELECT COUNT(*) FROM sys_user_warehouse WHERE user_id = 10001 AND warehouse_id = ${WH2}`, '临时仓库授权'],
  ];
  for (const [q, label] of zeros) eq(Number(sqlOne(q)), 0, `${label}已清理`);
  eq(Number(sqlRawOne(`SELECT COUNT(*) FROM wms_warehouse.wms_request_log WHERE request_id LIKE 'v53-${RUN}-%'`)), 0, '主库幂等日志已清理');
  eq(Number(sqlRawOne(`SELECT COUNT(*) FROM wms_inventory.wms_request_log WHERE request_id LIKE 'v53-${RUN}-%'`)), 0, '库存库幂等日志已清理');
  eq(Number(sqlRawOne(`SELECT COUNT(*) FROM sys_session WHERE token LIKE 'v53-${RUN}-%'`)), 0, '会话已清理');
}

// ==================== 主流程 ====================

async function main() {
  fixture();
  TOKEN = issueToken('admin', 'admin');
  TOK_MGR = issueToken('manager1', 'mgr');
  TOK_OP = issueToken('operator1', 'op');

  let transferId, transferNo, applyApprovedId, applyRejectId, applyCancelId, applyCancel2Id;
  let rep1TaskNo, rep2TaskNo, repPdaTaskNo, repPdaTaskNo2, offTaskNo, offTaskNo2, cleanOrderId, cleanOrder2Id, cleanOrderNo;
  let mergeNo1, mergeNo2, tplAId, supplierId, rmaNo, receiptNo;

  // ------------------------------------------------------------------
  await step('F-01 出库单审核节点（M4-5）', async () => {
    const p0 = await api('POST', '/wms_outbound_order/v53/page', { orderNo: oW1No, pageNum: 1, pageSize: 10 });
    eq(p0.total, 1, '审核分页命中 W1');
    eq(p0.records[0].auditStatus, 'APPROVED', '新单审核状态默认 APPROVED 直通');

    // 提交审核（幂等）
    const s1 = await api('POST', '/wms_outbound_order/v53/submit-audit', { requestId: `v53-${RUN}-oa1`, orderNo: oW1No });
    eq(s1.auditStatus, 'PENDING', '提交审核 → PENDING');
    const s1r = await api('POST', '/wms_outbound_order/v53/submit-audit', { requestId: `v53-${RUN}-oa1`, orderNo: oW1No });
    ok(s1r.replayed === true, '同 requestId 重放返回上次结果');
    eq(sqlRawOne(`SELECT CONCAT(audit_status, '|', audit_by) FROM wms_outbound_order WHERE id = ${ORD_W1}`), 'PENDING|admin', '库中审核状态/审核人已写');

    // PENDING 不可分配、不可重复提交
    await fail('POST', `/wms_outbound_order/${ORD_W1}/allocate`, { requestId: `v53-${RUN}-alloc-blocked` }, 40001, '待审核分配', '待审核');
    eq(Number(sqlRawOne(`SELECT COUNT(*) FROM wms_warehouse.wms_request_log WHERE request_id = 'v53-${RUN}-alloc-blocked'`)), 0, '分配到失败不留幂等占位（事务回滚）');
    await fail('POST', '/wms_outbound_order/v53/submit-audit', { requestId: `v53-${RUN}-oa2`, orderNo: oW1No }, 40001, '重复提交审核', '不允许提交审核');
    await fail('POST', '/wms_outbound_order/v53/audit', { requestId: `v53-${RUN}-oa3`, orderNo: oW1No }, 40000, '审核缺 approved');

    // 拒绝路径（W3）
    await api('POST', '/wms_outbound_order/v53/submit-audit', { requestId: `v53-${RUN}-oa4`, orderNo: oW3No });
    const rej = await api('POST', '/wms_outbound_order/v53/audit', { requestId: `v53-${RUN}-oa5`, orderNo: oW3No, approved: false, remark: '单据信息有误' });
    eq(rej.auditStatus, 'REJECTED', '审核拒绝 → REJECTED');
    eq(sqlRawOne(`SELECT audit_remark FROM wms_outbound_order WHERE id = ${ORD_W3}`), '单据信息有误', '拒绝意见已落库');
    await fail('POST', `/wms_outbound_order/${ORD_W3}/allocate`, { requestId: `v53-${RUN}-alloc-rej` }, 40001, '拒绝单分配', '审核已拒绝');
    await fail('POST', '/wms_outbound_order/v53/submit-audit', { requestId: `v53-${RUN}-oa6`, orderNo: oW3No }, 40001, '拒绝单再提交审核', '不允许提交审核');

    // 通过路径（W1）：通过 → 可分配
    const app = await api('POST', '/wms_outbound_order/v53/audit', { requestId: `v53-${RUN}-oa7`, orderNo: oW1No, approved: true, remark: '同意' });
    eq(app.auditStatus, 'APPROVED', '审核通过 → APPROVED');
    eq(app.auditBy, 'admin', '审核人回显');
    await fail('POST', '/wms_outbound_order/v53/audit', { requestId: `v53-${RUN}-oa8`, orderNo: oW1No, approved: true }, 40001, '重复审核', '不允许审批');
    const alloc = await api('POST', `/wms_outbound_order/${ORD_W1}/allocate`, { requestId: `v53-${RUN}-alloc-ok` });
    eq(alloc.status, 'ALLOCATED', '审核通过后可分配 → ALLOCATED');
    eq(alloc.items[0].allocatedQty, 5, '分配量 5');
    eq(qtyAt(LOC_4101, BATCH_W, OWNER, SKU_W, WH2), 50, '分配只占 qty_allocated 不减在库');
    eq(Number(sqlOne(`SELECT qty_allocated FROM wms_inventory WHERE id = ${INV_W}`)), 5, 'INV_W 已分配量 5');

    // 分页筛选
    const pr = await api('POST', '/wms_outbound_order/v53/page', { auditStatus: 'REJECTED', orderNo: `V53-${RUN}` });
    ok(pr.records.some((r) => r.orderNo === oW3No), '按 auditStatus=REJECTED 过滤命中 W3');
    ok(pr.records.every((r) => r.auditStatus === 'REJECTED'), '过滤结果全部 REJECTED');
    const pw = await api('POST', '/wms_outbound_order/v53/page', { warehouseId: WH2, orderNo: `V53-${RUN}` });
    eq(pw.total, 7, '按仓库 4101 命中 7 张夹具单');

    // 仓库范围：operator1 仅 1001 仓
    await failAs(TOK_OP, 'POST', '/wms_outbound_order/v53/page', { warehouseId: WH2, orderNo: `V53-${RUN}` }, 403, 'operator1 查 4101 单');
    const po = await apiAs(TOK_OP, 'POST', '/wms_outbound_order/v53/page', { orderNo: `V53-${RUN}` });
    eq(po.total, 0, 'operator1 不带仓库时列表收窄到 1001 仓（看不到 4101 夹具）');
    await failAs(TOK_OP, 'POST', '/wms_outbound_order/v53/submit-audit', { requestId: `v53-${RUN}-oa9`, orderNo: oW1No }, 40001, 'operator1 提交 4101 单审核', '无权操作');
  });

  // ------------------------------------------------------------------
  await step('F-02/F-03 调拨申请 → 审批挂载 V4.1 调拨单', async () => {
    const mk = async (tag, qty) => api('POST', '/wms_inventory/v53/transfer-apply/create', {
      requestId: `v53-${RUN}-ta-${tag}`, ownerId: OWNER, fromWarehouseId: WH, toWarehouseId: WH2,
      fromLocationId: LOC_A, toLocationId: LOC_4101, skuId: SKU_TEE, batchNo: BATCH_A, qty, reason: `V53-${RUN} 调拨测试`,
    });
    // 参数校验
    await fail('POST', '/wms_inventory/v53/transfer-apply/create', {
      requestId: `v53-${RUN}-ta-bad1`, ownerId: OWNER, fromWarehouseId: WH, toWarehouseId: WH,
      fromLocationId: LOC_A, toLocationId: LOC_B, skuId: SKU_TEE, qty: 1,
    }, 40001, '同仓调拨申请', '调出仓与调入仓不同');
    await fail('POST', '/wms_inventory/v53/transfer-apply/create', {
      requestId: `v53-${RUN}-ta-bad2`, ownerId: OWNER, fromWarehouseId: WH, toWarehouseId: WH2,
      fromLocationId: LOC_A, toLocationId: LOC_4101, skuId: SKU_TEE, qty: 0,
    }, 40000, 'qty=0');
    await fail('POST', '/wms_inventory/v53/transfer-apply/create', {
      requestId: `v53-${RUN}-ta-bad3`, ownerId: OWNER, fromWarehouseId: WH, toWarehouseId: WH2,
      fromLocationId: LOC_A, toLocationId: LOC_4102, skuId: SKU_TEE, qty: 1,
    }, 40001, '调入库位不属于调入仓', '不属于指定仓库');

    const a1 = await mk('1', 10);
    eq(a1.status, 'CREATED', '调拨申请创建 → CREATED');
    ok(a1.applyNo && a1.applyNo.startsWith('TA'), '申请单号 TA 前缀');
    applyApprovedId = a1.id;
    // 幂等
    const a1r = await mk('1', 10);
    eq(a1r.applyNo, a1.applyNo, '同 requestId 重放同一申请单');
    // 未提交不能审批
    await fail('POST', '/wms_inventory/v53/transfer-apply/approve', { requestId: `v53-${RUN}-ta-ap0`, id: a1.id, approved: true }, 40001, 'CREATED 直接审批', '不允许审批');
    // 提交
    const sub = await api('POST', '/wms_inventory/v53/transfer-apply/submit', { requestId: `v53-${RUN}-ta-sub1`, id: a1.id });
    eq(sub.status, 'SUBMITTED', '提交 → SUBMITTED');
    const subR = await api('POST', '/wms_inventory/v53/transfer-apply/submit', { requestId: `v53-${RUN}-ta-sub1`, id: a1.id });
    ok(subR.replayed === true, '提交幂等重放');
    await fail('POST', '/wms_inventory/v53/transfer-apply/submit', { requestId: `v53-${RUN}-ta-sub1b`, id: a1.id }, 40001, '重复提交乱序跃迁');
    // 审批前无调拨单
    const detailBefore = await api('GET', `/wms_inventory/v53/transfer-apply/${a1.id}`);
    eq(detailBefore.status, 'SUBMITTED', '详情回显 SUBMITTED');
    ok(detailBefore.transferId == null, '审批前未生成调拨单');

    // 审批通过 → 挂载 V4.1 调拨单（APPROVED）
    const ap = await api('POST', '/wms_inventory/v53/transfer-apply/approve', {
      requestId: `v53-${RUN}-ta-ap1`, id: a1.id, approved: true, remark: '同意调拨',
    });
    eq(ap.status, 'APPROVED', '审批通过 → APPROVED');
    ok(ap.transferId && ap.transferNo, '回写 transferId/transferNo');
    transferId = ap.transferId; transferNo = ap.transferNo;
    const tr = sqlObjects(`SELECT status, owner_id, from_warehouse_id, to_warehouse_id, plan_qty, transfer_no FROM wms_wh_transfer WHERE id = ${transferId}`)[0];
    ok(!!tr, 'wms_wh_transfer 已生成');
    eq(tr.status, 'APPROVED', 'V4.1 调拨单状态 APPROVED');
    eq(Number(tr.plan_qty), 10, '调拨单计划量 10');
    eq(sqlOne(`SELECT transfer_no FROM wms_transfer_apply WHERE id = ${a1.id}`), transferNo, '申请单回写 transfer_no');
    await fail('POST', '/wms_inventory/v53/transfer-apply/approve', { requestId: `v53-${RUN}-ta-ap1b`, id: a1.id, approved: true }, 40001, '重复审批', '不允许审批');
    await fail('POST', '/wms_inventory/v53/transfer-apply/cancel', { requestId: `v53-${RUN}-ta-cn1b`, id: a1.id, reason: 'x' }, 40001, '已通过不可取消', '不允许取消');

    // 通过后可调 V4.1 out（库存真实扣减 + 在途）
    const before = qtyAt(LOC_A, BATCH_A);
    const out = await api('POST', '/wms_inventory/v41/transfer/out', { id: transferId, requestId: `v53-${RUN}-trout` });
    eq(out.status, 'IN_TRANSIT', '调拨出库 → IN_TRANSIT');
    eq(qtyAt(LOC_A, BATCH_A), before - 10, '调出库位库存 -10');
    eq(txnCount('WH_TRANSFER_OUT', transferNo), 1, 'WH_TRANSFER_OUT 流水 1 条');
    eq(sqlOne(`SELECT status FROM wms_wh_transfer WHERE id = ${transferId}`), 'IN_TRANSIT', '调拨单转 IN_TRANSIT');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_transit_stock WHERE transfer_id = ${transferId} AND status = 'IN_TRANSIT'`)), 1, '在途台账 1 条');

    // 拒绝路径
    const a2 = await mk('2', 2);
    applyRejectId = a2.id;
    await api('POST', '/wms_inventory/v53/transfer-apply/submit', { requestId: `v53-${RUN}-ta-sub2`, id: a2.id });
    const rj = await api('POST', '/wms_inventory/v53/transfer-apply/approve', { requestId: `v53-${RUN}-ta-ap2`, id: a2.id, approved: false, remark: '数量不合理' });
    eq(rj.status, 'REJECTED', '审批拒绝 → REJECTED');
    ok(rj.transferId == null, '拒绝不生成调拨单');
    eq(sqlOne(`SELECT IFNULL(transfer_id, 'NULL') FROM wms_transfer_apply WHERE id = ${a2.id}`), 'NULL', '拒绝申请 transfer_id 为空');

    // 取消路径：CREATED 直接取消 + SUBMITTED 取消
    const a3 = await mk('3', 1);
    applyCancelId = a3.id;
    const c3 = await api('POST', '/wms_inventory/v53/transfer-apply/cancel', { requestId: `v53-${RUN}-ta-cn3`, id: a3.id, reason: '计划变更' });
    eq(c3.status, 'CANCELLED', 'CREATED 取消 → CANCELLED');
    await fail('POST', '/wms_inventory/v53/transfer-apply/submit', { requestId: `v53-${RUN}-ta-cn3b`, id: a3.id }, 40001, '已取消不可提交');
    await fail('POST', '/wms_inventory/v53/transfer-apply/cancel', { requestId: `v53-${RUN}-ta-cn3c`, id: a3.id }, 40001, '重复取消失败', '不允许取消');
    const a4 = await mk('4', 1);
    applyCancel2Id = a4.id;
    await api('POST', '/wms_inventory/v53/transfer-apply/submit', { requestId: `v53-${RUN}-ta-sub4`, id: a4.id });
    const c4 = await api('POST', '/wms_inventory/v53/transfer-apply/cancel', { requestId: `v53-${RUN}-ta-cn4`, id: a4.id, reason: '撤销' });
    eq(c4.status, 'CANCELLED', 'SUBMITTED 取消 → CANCELLED');
    await fail('POST', '/wms_inventory/v53/transfer-apply/approve', { requestId: `v53-${RUN}-ta-ap4`, id: a4.id, approved: true }, 40001, '已取消不可审批');

    // 分页与详情
    const pg = await api('POST', '/wms_inventory/v53/transfer-apply/page', { pageNum: 1, pageSize: 10, applyNo: a1.applyNo });
    eq(pg.total, 1, '调拨申请按单号筛选 1 条');
    eq(pg.records[0].status, 'APPROVED', '分页回显 APPROVED');
    const pg2 = await api('POST', '/wms_inventory/v53/transfer-apply/page', { pageNum: 1, pageSize: 50, status: 'REJECTED' });
    ok(pg2.records.every((r) => r.status === 'REJECTED'), '按状态 REJECTED 过滤');
    const det = await api('GET', `/wms_inventory/v53/transfer-apply/${a1.id}`);
    eq(det.transferNo, transferNo, '详情回显挂载的调拨单号');
  });

  // ------------------------------------------------------------------
  await step('F-04 货主调拨（同仓跨货主、总量守恒）', async () => {
    const beforeSrc = qtyAt(LOC_A, BATCH_A);
    eq(qtyAt(LOC_A, BATCH_A, OWNER_B), null, '调入货主调拨前无库存行');
    await fail('POST', '/wms_inventory/v53/owner-transfer/create', {
      requestId: `v53-${RUN}-ot-bad1`, warehouseId: WH, locationId: LOC_A, skuId: SKU_TEE, batchNo: BATCH_A,
      qty: 1, ownerId: OWNER, toOwnerId: OWNER,
    }, 40001, '同货主调拨', '不能相同');
    await fail('POST', '/wms_inventory/v53/owner-transfer/create', {
      requestId: `v53-${RUN}-ot-bad2`, warehouseId: WH, locationId: LOC_A, skuId: SKU_TEE, batchNo: BATCH_A,
      qty: 1, ownerId: OWNER, toOwnerId: 999999,
    }, 40400, '调入货主不存在');
    await fail('POST', '/wms_inventory/v53/owner-transfer/create', {
      requestId: `v53-${RUN}-ot-bad3`, warehouseId: WH, locationId: LOC_A, skuId: SKU_TEE, batchNo: BATCH_A,
      qty: 99999, ownerId: OWNER, toOwnerId: OWNER_B,
    }, 40001, '调出货主可用不足', '可用库存不足');
    eq(Number(sqlRawOne(`SELECT COUNT(*) FROM wms_warehouse.wms_request_log WHERE request_id = 'v53-${RUN}-ot-bad3'`)), 0, '失败不占幂等键（可重试）');

    const ot = await api('POST', '/wms_inventory/v53/owner-transfer/create', {
      requestId: `v53-${RUN}-ot-1`, warehouseId: WH, locationId: LOC_A, skuId: SKU_TEE, batchNo: BATCH_A,
      qty: 25, ownerId: OWNER, toOwnerId: OWNER_B, remark: `V53-${RUN} 货主调拨`,
    });
    eq(ot.status, 'DONE', '货主调拨 → DONE');
    eq(ot.qty, '25', '回显数量 25');
    eq(qtyAt(LOC_A, BATCH_A, OWNER), beforeSrc - 25, '调出货主库存 -25');
    eq(qtyAt(LOC_A, BATCH_A, OWNER_B), 25, '调入货主新库存行 +25');
    eq(Number(sqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${ot.fromInventoryId}`)), beforeSrc - 25, 'fromInventoryId 扣减');
    eq(Number(sqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${ot.toInventoryId}`)), 25, 'toInventoryId 新增 25');
    eq(txnCount('OWNER_TRANSFER_OUT', ot.transferNo), 1, 'OWNER_TRANSFER_OUT 流水 1 条');
    eq(txnCount('OWNER_TRANSFER_IN', ot.transferNo), 1, 'OWNER_TRANSFER_IN 流水 1 条');
    const totalAfter = sqlOne(`SELECT SUM(qty_on_hand) FROM wms_inventory WHERE warehouse_id = ${WH} AND sku_id = ${SKU_TEE}
      AND location_id = ${LOC_A} AND batch_no = '${BATCH_A}' AND owner_id IN (${OWNER}, ${OWNER_B})`);
    eq(Number(totalAfter), beforeSrc, '两货主合计守恒');

    // 幂等重放：不二次搬库存
    const otr = await api('POST', '/wms_inventory/v53/owner-transfer/create', {
      requestId: `v53-${RUN}-ot-1`, warehouseId: WH, locationId: LOC_A, skuId: SKU_TEE, batchNo: BATCH_A,
      qty: 25, ownerId: OWNER, toOwnerId: OWNER_B,
    });
    ok(otr.replayed === true, '货主调拨幂等重放');
    eq(qtyAt(LOC_A, BATCH_A, OWNER), beforeSrc - 25, '重放不重复扣减');
    eq(qtyAt(LOC_A, BATCH_A, OWNER_B), 25, '重放不重复增加');

    const pg = await api('POST', '/wms_inventory/v53/owner-transfer/page', { pageNum: 1, pageSize: 10, transferNo: ot.transferNo });
    eq(pg.total, 1, '货主调拨按单号筛选 1 条');
    eq(pg.records[0].status, 'DONE', '货主调拨分页状态 DONE');
    ok(pg.records[0].toOwnerName, '分页带调入货主名');
  });

  // ------------------------------------------------------------------
  await step('F-05 补货任务（一出一进 + 状态守卫 + 幂等）', async () => {
    const src0 = qtyAt(LOC_A, BATCH_A);
    await fail('POST', '/wms_inventory/v53/replenish/create', {
      requestId: `v53-${RUN}-rp-bad1`, ownerId: OWNER, warehouseId: WH, skuId: SKU_TEE, batchNo: BATCH_A,
      fromLocationId: LOC_A, toLocationId: LOC_A, qty: 1,
    }, 40001, '补货源=目标库位', '不能相同');
    await fail('POST', '/wms_inventory/v53/replenish/create', {
      requestId: `v53-${RUN}-rp-bad2`, ownerId: OWNER, warehouseId: WH, skuId: SKU_TEE, batchNo: BATCH_A,
      fromLocationId: LOC_A, toLocationId: LOC_B, qty: 99999,
    }, 40001, '补货源可用不足', '可用库存不足');
    eq(Number(sqlRawOne(`SELECT COUNT(*) FROM wms_warehouse.wms_request_log WHERE request_id = 'v53-${RUN}-rp-bad2'`)), 0, '补货失败释放幂等占位');

    const rp = await api('POST', '/wms_inventory/v53/replenish/create', {
      requestId: `v53-${RUN}-rp-c1`, ownerId: OWNER, warehouseId: WH, skuId: SKU_TEE, batchNo: BATCH_A,
      fromLocationId: LOC_A, toLocationId: LOC_B, qty: 20, remark: `V53-${RUN} 补货`,
    });
    eq(rp.status, 'CREATED', '补货任务创建 → CREATED');
    rep1TaskNo = rp.taskNo;
    const exe = await api('POST', '/wms_inventory/v53/replenish/execute', { requestId: `v53-${RUN}-rp-e1`, taskNo: rp.taskNo });
    eq(exe.status, 'DONE', '补货执行 → DONE');
    eq(exe.movedQty, '20', '回显搬运量 20');
    eq(qtyAt(LOC_A, BATCH_A), src0 - 20, '补货源库位 -20');
    eq(qtyAt(LOC_B, BATCH_A), 20, '补货目标库位 +20');
    eq(txnCount('REPLENISH_OUT', rp.taskNo), 1, 'REPLENISH_OUT 流水 1 条');
    eq(txnCount('REPLENISH_IN', rp.taskNo), 1, 'REPLENISH_IN 流水 1 条');
    // 幂等重放不重复搬
    const exeR = await api('POST', '/wms_inventory/v53/replenish/execute', { requestId: `v53-${RUN}-rp-e1`, taskNo: rp.taskNo });
    ok(exeR.replayed === true, '补货执行幂等重放');
    eq(qtyAt(LOC_B, BATCH_A), 20, '重放不重复搬运');
    // 重复执行（新幂等键）→ 状态守卫
    await fail('POST', '/wms_inventory/v53/replenish/execute', { requestId: `v53-${RUN}-rp-e1b`, taskNo: rp.taskNo }, 40001, '重复执行', '不允许执行');
    await fail('POST', '/wms_inventory/v53/replenish/cancel', { requestId: `v53-${RUN}-rp-c1b`, taskNo: rp.taskNo }, 40001, 'DONE 不可取消', '不允许取消');

    // 取消路径
    const rp2 = await api('POST', '/wms_inventory/v53/replenish/create', {
      requestId: `v53-${RUN}-rp-c2`, ownerId: OWNER, warehouseId: WH, skuId: SKU_TEE, batchNo: BATCH_A,
      fromLocationId: LOC_A, toLocationId: LOC_B, qty: 5,
    });
    rep2TaskNo = rp2.taskNo;
    const cn = await api('POST', '/wms_inventory/v53/replenish/cancel', { requestId: `v53-${RUN}-rp-cn1`, taskNo: rp2.taskNo, reason: '取消' });
    eq(cn.status, 'CANCELLED', '补货取消 → CANCELLED');
    await fail('POST', '/wms_inventory/v53/replenish/execute', { requestId: `v53-${RUN}-rp-e2`, taskNo: rp2.taskNo }, 40001, '已取消不可执行');
    await fail('POST', '/wms_inventory/v53/replenish/cancel', { requestId: `v53-${RUN}-rp-cn2`, taskNo: rp2.taskNo }, 40001, '重复取消', '不允许取消');

    const pg = await api('POST', '/wms_inventory/v53/replenish/page', { pageNum: 1, pageSize: 10, status: 'DONE', taskNo: rp.taskNo });
    eq(pg.total, 1, '补货分页按 DONE+单号命中 1 条');
    eq(pg.records[0].status, 'DONE', '补货分页状态 DONE');
    eq(Number(pg.records[0].movedQty), 20, '补货分页 movedQty=20');
    ok(pg.records[0].fromLocationCode === `V53-${RUN}-L1`, '补货分页带源库位码');
  });

  // ------------------------------------------------------------------
  await step('F-06 库位整理（建议→确认移库、明细 MOVED、取消）', async () => {
    await fail('POST', '/wms_inventory/v53/loc-clean/suggest', {
      requestId: `v53-${RUN}-lc-bad1`, ownerId: OWNER, warehouseId: WH, fromLocationId: LOC_A, toLocationId: LOC_A,
    }, 40001, '整理源=目标', '不能相同');
    await fail('POST', '/wms_inventory/v53/loc-clean/suggest', {
      requestId: `v53-${RUN}-lc-bad2`, ownerId: OWNER, warehouseId: WH, fromLocationId: LOC_STG, toLocationId: LOC_CLT,
    }, 40001, '整理源库位无可用库存', '没有可整理');
    await fail('POST', '/wms_inventory/v53/loc-clean/suggest', {
      requestId: `v53-${RUN}-lc-bad3`, ownerId: OWNER, warehouseId: WH, fromLocationId: LOC_CL, toLocationId: LOC_CLT, cleanType: 'BAD',
    }, 40001, 'cleanType 非法');

    const sg = await api('POST', '/wms_inventory/v53/loc-clean/suggest', {
      requestId: `v53-${RUN}-lc-s1`, ownerId: OWNER, warehouseId: WH, fromLocationId: LOC_CL, toLocationId: LOC_CLT,
      cleanType: 'RELOCATE', remark: `V53-${RUN} 整理`,
    });
    cleanOrderId = sg.id; cleanOrderNo = sg.orderNo;
    eq(sg.status, 'CREATED', '整理建议单 → CREATED');
    eq(sg.itemCount, 2, '按 SKU/批次分组 2 条建议明细');
    eq(sg.totalQty, 50, '建议总量 30+20=50');
    eq(sg.items.length, 2, '返回明细 2 条');
    ok(sg.items.every((i) => Number(i.suggestQty) > 0), '每条建议数量 > 0');
    // 建议单生成不动库存
    eq(qtyAt(LOC_CL, BATCH_CL1), 30, '生成建议单不扣库存（CL1）');
    eq(qtyAt(LOC_CL, BATCH_CL2, OWNER, SKU_CL), 20, '生成建议单不扣库存（CL2）');

    const cf = await api('POST', '/wms_inventory/v53/loc-clean/confirm', { requestId: `v53-${RUN}-lc-cf1`, id: cleanOrderId });
    eq(cf.status, 'CONFIRMED', '整理确认 → CONFIRMED');
    eq(cf.movedQty, 50, '搬移总量 50');
    eq(cf.itemCount, 2, '搬移明细 2 条');
    eq(qtyAt(LOC_CL, BATCH_CL1), 0, '源库位 CL1 清空为 0');
    eq(qtyAt(LOC_CL, BATCH_CL2, OWNER, SKU_CL), 0, '源库位 CL2 清空为 0');
    eq(qtyAt(LOC_CLT, BATCH_CL1), 30, '目标库位 CL1 +30');
    eq(qtyAt(LOC_CLT, BATCH_CL2, OWNER, SKU_CL), 20, '目标库位 CL2 +20');
    eq(txnCount('LOC_CLEAN_OUT', sg.orderNo), 2, 'LOC_CLEAN_OUT 流水 2 条');
    eq(txnCount('LOC_CLEAN_IN', sg.orderNo), 2, 'LOC_CLEAN_IN 流水 2 条');
    await fail('POST', '/wms_inventory/v53/loc-clean/confirm', { requestId: `v53-${RUN}-lc-cf1b`, id: cleanOrderId }, 40001, '重复确认', '不允许确认');

    const det = await api('GET', `/wms_inventory/v53/loc-clean/${cleanOrderId}`);
    eq(det.status, 'CONFIRMED', '整理详情状态 CONFIRMED');
    eq(det.items.length, 2, '详情明细 2 条');
    ok(det.items.every((i) => i.status === 'MOVED' && Number(i.movedQty) > 0), '明细全部 MOVED 且有搬运量');

    // 取消路径（源用已搬到 LOC_CLT 的库存，cleanType=MERGE）
    const sg2 = await api('POST', '/wms_inventory/v53/loc-clean/suggest', {
      requestId: `v53-${RUN}-lc-s2`, ownerId: OWNER, warehouseId: WH, fromLocationId: LOC_CLT, toLocationId: LOC_CL, cleanType: 'MERGE',
    });
    cleanOrder2Id = sg2.id;
    eq(sg2.status, 'CREATED', '第二张整理单 CREATED');
    const cc = await api('POST', '/wms_inventory/v53/loc-clean/cancel', { requestId: `v53-${RUN}-lc-cc2`, id: cleanOrder2Id, reason: '暂不整理' });
    eq(cc.status, 'CANCELLED', '整理取消 → CANCELLED');
    await fail('POST', '/wms_inventory/v53/loc-clean/confirm', { requestId: `v53-${RUN}-lc-cf2`, id: cleanOrder2Id }, 40001, '已取消不可确认', '不允许确认');
    eq(qtyAt(LOC_CLT, BATCH_CL1), 30, '取消后库存未动');

    const pg = await api('POST', '/wms_inventory/v53/loc-clean/page', { pageNum: 1, pageSize: 10, orderNo: sg.orderNo });
    eq(pg.total, 1, '整理分页按单号命中 1 条');
    eq(pg.records[0].status, 'CONFIRMED', '整理分页状态 CONFIRMED');
    const pgc = await api('POST', '/wms_inventory/v53/loc-clean/page', { pageNum: 1, pageSize: 20, status: 'CANCELLED' });
    ok(pgc.records.every((r) => r.status === 'CANCELLED'), '按状态 CANCELLED 过滤');
  });

  // ------------------------------------------------------------------
  await step('F-07 下架任务（源库位→暂存位、一出一进、取消）', async () => {
    await fail('POST', '/wms_inventory/v53/off-shelf/create', {
      requestId: `v53-${RUN}-os-bad1`, ownerId: OWNER, warehouseId: WH, skuId: SKU_TEE, batchNo: BATCH_OFF,
      fromLocationId: LOC_OFF, toLocationId: LOC_STG, qty: 999, reason: 'x',
    }, 40001, '下架可用不足', '可用库存不足');
    await fail('POST', '/wms_inventory/v53/off-shelf/create', {
      requestId: `v53-${RUN}-os-bad2`, ownerId: OWNER, warehouseId: WH, skuId: SKU_TEE, batchNo: BATCH_OFF,
      fromLocationId: LOC_OFF, toLocationId: LOC_OFF, qty: 1,
    }, 40001, '下架源=目标');

    const os = await api('POST', '/wms_inventory/v53/off-shelf/create', {
      requestId: `v53-${RUN}-os-c1`, ownerId: OWNER, warehouseId: WH, skuId: SKU_TEE, batchNo: BATCH_OFF,
      fromLocationId: LOC_OFF, toLocationId: LOC_STG, qty: 12, reason: `V53-${RUN} 下架`,
    });
    offTaskNo = os.taskNo;
    eq(os.status, 'CREATED', '下架任务创建 → CREATED');
    const exe = await api('POST', '/wms_inventory/v53/off-shelf/execute', { requestId: `v53-${RUN}-os-e1`, taskNo: offTaskNo });
    eq(exe.status, 'DONE', '下架执行 → DONE');
    eq(exe.qty, '12', '回显下架量 12');
    eq(qtyAt(LOC_OFF, BATCH_OFF), 28, '下架源库位 40→28');
    eq(qtyAt(LOC_STG, BATCH_OFF), 12, '暂存位 +12');
    eq(txnCount('OFF_SHELF_OUT', offTaskNo), 1, 'OFF_SHELF_OUT 流水 1 条');
    eq(txnCount('OFF_SHELF_IN', offTaskNo), 1, 'OFF_SHELF_IN 流水 1 条');
    await fail('POST', '/wms_inventory/v53/off-shelf/execute', { requestId: `v53-${RUN}-os-e1b`, taskNo: offTaskNo }, 40001, '重复执行下架', '不允许执行');

    const os2 = await api('POST', '/wms_inventory/v53/off-shelf/create', {
      requestId: `v53-${RUN}-os-c2`, ownerId: OWNER, warehouseId: WH, skuId: SKU_TEE, batchNo: BATCH_OFF,
      fromLocationId: LOC_OFF, toLocationId: LOC_STG, qty: 3, reason: `V53-${RUN} 下架2`,
    });
    offTaskNo2 = os2.taskNo;
    const cn = await api('POST', '/wms_inventory/v53/off-shelf/cancel', { requestId: `v53-${RUN}-os-cn1`, taskNo: offTaskNo2, reason: '取消' });
    eq(cn.status, 'CANCELLED', '下架取消 → CANCELLED');
    await fail('POST', '/wms_inventory/v53/off-shelf/execute', { requestId: `v53-${RUN}-os-e2`, taskNo: offTaskNo2 }, 40001, '已取消不可执行');
    eq(qtyAt(LOC_OFF, BATCH_OFF), 28, '取消后源库位未动');

    const pg = await api('POST', '/wms_inventory/v53/off-shelf/page', { pageNum: 1, pageSize: 10, status: 'DONE', taskNo: offTaskNo });
    eq(pg.total, 1, '下架分页命中 1 条');
    eq(pg.records[0].status, 'DONE', '下架分页状态 DONE');
  });

  // ------------------------------------------------------------------
  await step('F-08 波次模板（CRUD、最大单数上限、停用拒用、无已分配单）', async () => {
    await fail('POST', '/wms_wave/v53/template/save', { templateCode: `TPL-V53-${RUN}-BAD`, templateName: 'x', warehouseId: WH2, maxOrders: 0 }, 40001, 'maxOrders=0');
    await fail('POST', '/wms_wave/v53/template/save', { templateCode: `TPL-V53-${RUN}-BAD`, templateName: 'x', warehouseId: WH2, releaseMode: 'BAD' }, 40001, 'releaseMode 非法');
    await fail('POST', '/wms_wave/v53/template/save', { templateCode: '', templateName: 'x', warehouseId: WH2 }, 40000, '缺 templateCode');

    const t1 = await api('POST', '/wms_wave/v53/template/save', {
      templateCode: TPL_A, templateName: 'V53 上限 1 单模板', warehouseId: WH2, waveType: '按订单', maxOrders: 1, enabled: true,
    });
    tplAId = t1.id;
    eq(t1.templateCode, TPL_A, '模板保存返回编码');
    await fail('POST', '/wms_wave/v53/template/save', { templateCode: TPL_A, templateName: '重复', warehouseId: WH2, maxOrders: 1 }, 40000, '模板编码重复', '已存在');

    // 4101 仓现有 W1(ALLOCATED) + W2(ALLOCATED)，模板 maxOrders=1 → 只取 1 张
    const gen = await api('POST', '/wms_wave/v53/generate', { requestId: `v53-${RUN}-wave1`, templateCode: TPL_A });
    waves.push(gen.waveNo);
    eq(gen.orderCount, 1, 'maxOrders=1 只合并 1 张单');
    eq(gen.maxOrders, 1, '回显模板最大单数');
    eq(gen.templateCode, TPL_A, '回显模板编码');
    eq(gen.waveType, '按订单', '回显波次类型');
    const wv = sqlObjects(`SELECT order_count, status, warehouse_id, wave_type FROM wms_wave WHERE wave_no = '${gen.waveNo}'`)[0];
    ok(!!wv, 'wms_wave 已生成');
    eq(Number(wv.order_count), 1, 'wms_wave.order_count = 1');
    eq(wv.status, 'RELEASED', '波次状态 RELEASED');
    eq(sqlOne(`SELECT status FROM wms_outbound_order WHERE id = ${ORD_W1}`), 'PICKING', '被合并的 W1 转 PICKING');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_pick_task WHERE order_id = ${ORD_W1}`)), 1, '为 W1 生成 1 张拣货任务');
    eq(sqlOne(`SELECT status FROM wms_outbound_order WHERE id = ${ORD_W2}`), 'ALLOCATED', '超上限的 W2 未被合并');

    // 同 requestId 重放：同一波次，不再新建
    const genR = await api('POST', '/wms_wave/v53/generate', { requestId: `v53-${RUN}-wave1`, templateCode: TPL_A });
    ok(genR.replayed === true, '波次生成幂等重放');
    eq(genR.waveNo, gen.waveNo, '重放返回同一 waveNo');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_wave WHERE wave_no = '${gen.waveNo}'`)), 1, '重放不重复建波次');

    // 分页
    const pg = await api('POST', '/wms_wave/v53/template/page', { pageNum: 1, pageSize: 10, warehouseId: WH2 });
    const row = pg.records.find((r) => r.templateCode === TPL_A);
    ok(!!row, '模板分页命中 TPL_A');
    eq(Number(row.maxOrders), 1, '分页回显 maxOrders=1');
    eq(row.warehouseName, WH2_NAME, '分页带仓库名');
    ok(row.id, '分页 id 为字符串');

    // 停用 → 拒用
    await api('POST', '/wms_wave/v53/template/save', {
      id: tplAId, templateCode: TPL_A, templateName: 'V53 上限 1 单模板', warehouseId: WH2, maxOrders: 1, enabled: false,
    });
    await fail('POST', '/wms_wave/v53/generate', { requestId: `v53-${RUN}-wave2`, templateCode: TPL_A }, 40001, '停用模板生成', '已停用');

    // 无已分配单的仓库：4102 → 40000
    const t2 = await api('POST', '/wms_wave/v53/template/save', {
      templateCode: TPL_B, templateName: 'V53 空仓模板', warehouseId: WH_X, maxOrders: 5,
    });
    await fail('POST', '/wms_wave/v53/generate', { requestId: `v53-${RUN}-wave3`, templateCode: TPL_B }, 40000, '无已分配单', '没有「已分配」');
    // 模板不存在 → 40400
    await fail('POST', '/wms_wave/v53/generate', { requestId: `v53-${RUN}-wave4`, templateCode: `TPL-V53-${RUN}-NONE` }, 40400, '模板不存在');

    // 删除模板（软删）→ 再生成 40400
    const d1 = await api('POST', '/wms_wave/v53/template/delete', { id: t2.id });
    eq(d1.id, t2.id, '模板删除返回 id');
    await fail('POST', '/wms_wave/v53/generate', { requestId: `v53-${RUN}-wave5`, templateCode: TPL_B }, 40400, '已删模板生成');
    await fail('POST', '/wms_wave/v53/template/delete', { id: t2.id }, 40400, '重复删模板');
    const pgAfter = await api('POST', '/wms_wave/v53/template/page', { pageNum: 1, pageSize: 10, warehouseId: WH_X });
    ok(!pgAfter.records.some((r) => r.templateCode === TPL_B), '软删后分页不再出现');
  });

  // ------------------------------------------------------------------
  await step('F-09 拣货任务合并（候选分组、生成、守卫、完成/取消）', async () => {
    const cand = await api('POST', '/wms_inventory/v53/pick/merge-candidates', { warehouseId: WH2, locationId: LOC_4101, batchNo: BATCH_PM, skuId: SKU_W });
    eq(cand.groups.length, 1, 'PM 批次命中 1 个合并候选组');
    const g = cand.groups[0];
    eq(g.taskCount, 2, '候选组 2 张任务');
    eq(g.totalQty, 10, '候选组待拣合计 4+6=10');
    eq(g.taskIds.length, 2, 'taskIds 2 个');
    eq(g.orderNos.length, 2, 'orderNos 2 个');
    eq(g.locationCode, 'V41-N-A01', '候选组带库位码');
    eq(g.skuCode, 'WMS_SK202600007', '候选组带 SKU 编码');
    const candNone = await api('POST', '/wms_inventory/v53/pick/merge-candidates', { warehouseId: WH2, locationId: LOC_4101, batchNo: `V53-${RUN}-NONE` });
    eq(candNone.groups.length, 0, '不存在的批次无候选');

    await fail('POST', '/wms_inventory/v53/pick/merge', {
      requestId: `v53-${RUN}-pm-bad1`, warehouseId: WH2, locationId: LOC_4101, batchNo: `V53-${RUN}-NONE`, skuId: SKU_W,
    }, 40001, '不足 2 张不可合并', '不足 2 张');

    const m1 = await api('POST', '/wms_inventory/v53/pick/merge', {
      requestId: `v53-${RUN}-pm-1`, warehouseId: WH2, locationId: LOC_4101, batchNo: BATCH_PM, skuId: SKU_W,
    });
    mergeNo1 = m1.mergeNo;
    eq(m1.status, 'OPEN', '合并单创建 → OPEN');
    eq(m1.taskCount, 2, '合并单 taskCount=2');
    eq(m1.totalQty, 10, '合并单 totalQty=10');
    ok(m1.id && m1.mergeNo, '返回 id/mergeNo');
    await fail('POST', '/wms_inventory/v53/pick/merge/finish', { requestId: `v53-${RUN}-pm-f1`, mergeNo: mergeNo1 }, 40001, '源任务未 DONE 结束被拒', '未拣完');
    // 源任务置 DONE 后可结束
    sql(`UPDATE wms_pick_task SET status = 'DONE', picked_qty = task_qty WHERE id IN (${PT_M1},${PT_M2})`);
    const fin = await api('POST', '/wms_inventory/v53/pick/merge/finish', { requestId: `v53-${RUN}-pm-f2`, mergeNo: mergeNo1 });
    eq(fin.status, 'DONE', '合并单完成 → DONE');
    await fail('POST', '/wms_inventory/v53/pick/merge/finish', { requestId: `v53-${RUN}-pm-f3`, mergeNo: mergeNo1 }, 40001, '重复结束', '不允许结束');
    await fail('POST', '/wms_inventory/v53/pick/merge/cancel', { requestId: `v53-${RUN}-pm-c1`, mergeNo: mergeNo1 }, 40001, 'DONE 不可取消');

    // 取消路径（PM2 组）
    const m2 = await api('POST', '/wms_inventory/v53/pick/merge', {
      requestId: `v53-${RUN}-pm-2`, warehouseId: WH2, locationId: LOC_4101, batchNo: BATCH_PM2, skuId: SKU_W,
    });
    mergeNo2 = m2.mergeNo;
    eq(m2.taskCount, 2, 'PM2 组 2 张任务');
    eq(m2.totalQty, 5, 'PM2 组待拣合计 2+3=5');
    const cn = await api('POST', '/wms_inventory/v53/pick/merge/cancel', { requestId: `v53-${RUN}-pm-c2`, mergeNo: mergeNo2, reason: '改人工拣选' });
    eq(cn.status, 'CANCELLED', '合并单取消 → CANCELLED');
    await fail('POST', '/wms_inventory/v53/pick/merge/finish', { requestId: `v53-${RUN}-pm-f4`, mergeNo: mergeNo2 }, 40001, '已取消不可结束');

    const pg = await api('POST', '/wms_inventory/v53/pick/merge/page', { pageNum: 1, pageSize: 10, mergeNo: mergeNo1 });
    eq(pg.total, 1, '合并分页按单号命中 1 条');
    eq(pg.records[0].status, 'DONE', '合并分页状态 DONE');
    eq(pg.records[0].locationCode, 'V41-N-A01', '合并分页带库位码');
    const pgs = await api('POST', '/wms_inventory/v53/pick/merge/page', { pageNum: 1, pageSize: 10, status: 'CANCELLED' });
    ok(pgs.records.every((r) => r.status === 'CANCELLED'), '合并按状态 CANCELLED 过滤');
  });

  // ------------------------------------------------------------------
  await step('F-10 PDA 盲收（响应无任何数量字段）', async () => {
    const lk = await apiAs(TOK_OP, 'GET', '/wms_inventory/v53/pda/blind-receive/IB-DEMO-0001');
    eq(lk.inboundOrderNo, 'IB-DEMO-0001', '盲收查单回显入库单号');
    eq(String(lk.warehouseId), String(WH), '回显仓库');
    ok(Array.isArray(lk.items) && lk.items.length >= 2, '返回入库明细（按 SKU）');
    const lkJson = JSON.stringify(lk);
    ok(!/qty/i.test(lkJson), `盲收查单 JSON 不含任何数量字段：${lkJson.slice(0, 160)}`);
    ok(lk.items.every((i) => Object.keys(i).every((k) => !/qty|expected|plan/i.test(k))), '明细键名无数量/预期字段');
    ok(lk.items.some((i) => String(i.skuId) === String(SKU_CL)), '明细含 SKU-1001');
    await failAs(TOK_OP, 'GET', `/wms_inventory/v53/pda/blind-receive/V53-${RUN}-NONE`, null, 40400, '盲收查不存在的入库单');

    const sub = await apiAs(TOK_OP, 'POST', '/wms_inventory/v53/pda/blind-receive/submit', {
      requestId: `v53-${RUN}-blind-1`, inboundOrderNo: 'IB-DEMO-0001', skuId: SKU_CL, receivedQty: 7.5, locationId: LOC_A, remark: `V53-${RUN} 盲收`,
    });
    ok(sub.recordNo && sub.recordNo.startsWith('BR'), '盲收记录号 BR 前缀');
    eq(sub.receivedQty, '7.5', '只回实收数量 7.5');
    ok(!/expected|plan/i.test(JSON.stringify(sub)), '盲收提交不回显预期量');
    const subR = await apiAs(TOK_OP, 'POST', '/wms_inventory/v53/pda/blind-receive/submit', {
      requestId: `v53-${RUN}-blind-1`, inboundOrderNo: 'IB-DEMO-0001', skuId: SKU_CL, receivedQty: 7.5, locationId: LOC_A,
    });
    ok(subR.replayed === true, '盲收提交幂等重放');
    eq(subR.recordNo, sub.recordNo, '重放返回同一记录号');
    const br = sqlObjects(`SELECT * FROM wms_blind_receive WHERE record_no = '${sub.recordNo}'`)[0];
    ok(!!br, 'wms_blind_receive 落库');
    eq(br.operator, 'operator1', '盲收操作人 operator1');
    eq(Number(br.received_qty), 7.5, '盲收实收 7.5');
    eq(Number(br.warehouse_id), WH, '盲收记录仓库 1001');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_blind_receive WHERE request_id = 'v53-${RUN}-blind-1'`)), 1, '幂等只落 1 条');

    await failAs(TOK_OP, 'POST', '/wms_inventory/v53/pda/blind-receive/submit', {
      requestId: `v53-${RUN}-blind-2`, inboundOrderNo: 'IB-DEMO-0001', skuId: SKU_W, receivedQty: 1,
    }, 40001, '盲收 SKU 不在入库单明细', '不在入库单明细');
    eq(Number(sqlRawOne(`SELECT COUNT(*) FROM wms_warehouse.wms_request_log WHERE request_id = 'v53-${RUN}-blind-2'`)), 0, '盲收失败释放幂等占位');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v53/pda/blind-receive/submit', {
      requestId: `v53-${RUN}-blind-3`, inboundOrderNo: 'IB-DEMO-0001', skuId: SKU_CL, receivedQty: 0,
    }, 40000, '盲收数量 0');

    const pg = await apiAs(TOK_OP, 'POST', '/wms_inventory/v53/pda/blind-receive/page', { pageNum: 1, pageSize: 20, inboundOrderNo: 'IB-DEMO-0001' });
    const rec = pg.records.find((r) => r.recordNo === sub.recordNo);
    ok(!!rec, '盲收记录分页命中刚提交记录');
    eq(Number(rec.expectedQty), 20, '治理侧分页带 expectedQty=20（对照明细）');
    eq(Number(rec.receivedQty), 7.5, '治理侧分页带 receivedQty=7.5');
  });

  // ------------------------------------------------------------------
  await step('F-11 移动端退货收货（复用 V5.1 内核与校验）', async () => {
    const rq = await api('POST', '/wms_inventory/v51/request/create', {
      requestId: `v53-${RUN}-rma-c1`, ownerId: OWNER, sourceOrderNo: `V53-${RUN}-RMA`, returnType: 'CUSTOMER_RETURN',
      warehouseId: WH, skuId: SKU_TEE, planQty: 5, reasonCode: 'DAMAGED', batchNo: BATCH_RET, remark: `V53-${RUN} 退货`,
    });
    rmaNo = rq.rmaNo;
    ok(rq.rmaNo && rq.status === 'CREATED', 'V5.1 退货预约创建 CREATED');
    const apr = await api('POST', '/wms_inventory/v51/request/approve', { id: rq.id, requestId: `v53-${RUN}-rma-a1` });
    eq(apr.status, 'APPROVED', 'V5.1 预约审核通过 → APPROVED');

    const sc = await apiAs(TOK_OP, 'GET', `/wms_inventory/v53/pda/return/scan?rmaNo=${encodeURIComponent(rmaNo)}`);
    eq(sc.rmaNo, rmaNo, '扫码回显 rmaNo');
    eq(sc.status, 'APPROVED', '扫码回显 APPROVED');
    eq(sc.skuCode, SKU_TEE_CODE, '扫码回显 SKU 编码');
    eq(sc.planQty, '5', '扫码回显计划量 5');
    eq(sc.reasonCode, 'DAMAGED', '扫码回显原因码');
    await failAs(TOK_OP, 'GET', `/wms_inventory/v53/pda/return/scan?rmaNo=V53-${RUN}-NORMA`, null, 40400, '扫码不存在的预约');

    await failAs(TOK_OP, 'POST', '/wms_inventory/v53/pda/return/receive', {
      requestId: `v53-${RUN}-ret-r0`, rmaNo, receivedQty: 6, goodLocationId: LOC_RET,
    }, 40001, '移动端收货超计划量', '不能超过计划数量');
    const rc = await apiAs(TOK_OP, 'POST', '/wms_inventory/v53/pda/return/receive', {
      requestId: `v53-${RUN}-ret-r1`, rmaNo, receivedQty: 5, goodLocationId: LOC_RET, remark: `V53-${RUN} 移动端收货`,
    });
    receiptNo = rc.receiptNo;
    eq(rc.status, 'RECEIVED', '移动端收货 → 收货单 RECEIVED');
    eq(rc.receivedQty, '5', '实收 5');
    eq(sqlOne(`SELECT status FROM wms_return_request WHERE rma_no = '${rmaNo}'`), 'RECEIVED', '预约单转 RECEIVED');
    eq(qtyAt(LOC_RET, BATCH_RET), null, '收货未上架前不加库存');

    const put = await apiAs(TOK_OP, 'POST', '/wms_inventory/v53/pda/return/putaway', {
      requestId: `v53-${RUN}-ret-p1`, receiptNo, qcResult: 'GOOD', locationId: LOC_RET,
    });
    eq(put.status, 'PUTAWAY', '移动端上架 → PUTAWAY');
    eq(put.putawayQty, '5', '上架数量 5');
    eq(put.lockedQty, '0', '良品不锁定');
    eq(sqlOne(`SELECT status FROM wms_return_receipt WHERE receipt_no = '${receiptNo}'`), 'PUTAWAY', '收货单状态 PUTAWAY');
    eq(qtyAt(LOC_RET, BATCH_RET), 5, '上架后良品库位 +5');
    eq(txnCount('RETURN_IN', receiptNo), 1, 'RETURN_IN 流水 1 条');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v53/pda/return/putaway', {
      requestId: `v53-${RUN}-ret-p2`, receiptNo, qcResult: 'GOOD', locationId: LOC_RET,
    }, 40001, '重复上架被拒');
  });

  // ------------------------------------------------------------------
  await step('F-12 移动端补货（任务列表、扫码认领、条码/库位校验、确认）', async () => {
    const src0 = qtyAt(LOC_A, BATCH_A);
    const dst0 = qtyAt(LOC_B, BATCH_A);
    const c = await apiAs(TOK_OP, 'POST', '/wms_inventory/v53/replenish/create', {
      requestId: `v53-${RUN}-pda-c1`, ownerId: OWNER, warehouseId: WH, skuId: SKU_TEE, batchNo: BATCH_A,
      fromLocationId: LOC_A, toLocationId: LOC_B, qty: 15, remark: `V53-${RUN} PDA 补货`,
    });
    repPdaTaskNo = c.taskNo;
    ok(!!repPdaTaskNo, 'operator1 创建 PDA 补货任务');

    const tasks = await apiAs(TOK_OP, 'GET', '/wms_inventory/v53/pda/replenish/tasks?status=CREATED');
    const row = tasks.records.find((t) => t.taskNo === repPdaTaskNo);
    ok(!!row, 'PDA 任务列表包含未认领的补货任务');
    eq(row.fromLocationCode, `V53-${RUN}-L1`, '任务列表带源库位码');
    eq(row.toLocationCode, `V53-${RUN}-L2`, '任务列表带目标库位码');
    eq(row.skuCode, SKU_TEE_CODE, '任务列表带 SKU 编码');
    eq(Number(row.planQty), 15, '任务列表计划量 15');

    await failAs(TOK_OP, 'POST', '/wms_inventory/v53/pda/replenish/scan', {
      taskNo: repPdaTaskNo, locationCode: `V53-${RUN}-L2`, skuCode: SKU_TEE_BARCODE,
    }, 40001, '扫错库位', '库位校验失败');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v53/pda/replenish/scan', {
      taskNo: repPdaTaskNo, locationCode: `V53-${RUN}-L1`, skuCode: SKU_CL,
    }, 40001, '扫错条码', '条码校验失败');
    expect_still_unassigned(repPdaTaskNo);
    const scan = await apiAs(TOK_OP, 'POST', '/wms_inventory/v53/pda/replenish/scan', {
      taskNo: repPdaTaskNo, locationCode: `V53-${RUN}-L1`, skuCode: SKU_TEE_BARCODE,
    });
    eq(scan.matched, true, '扫码校验通过');
    eq(scan.planQty, '15', '扫码回显计划量');
    eq(scan.fromLocationCode, `V53-${RUN}-L1`, '扫码回显源库位');
    eq(sqlOne(`SELECT assignee FROM wms_replenish_task WHERE task_no = '${repPdaTaskNo}'`), 'operator1', '首个扫码人认领任务');

    const cf = await apiAs(TOK_OP, 'POST', '/wms_inventory/v53/pda/replenish/confirm', { requestId: `v53-${RUN}-pda-cf1`, taskNo: repPdaTaskNo });
    eq(cf.status, 'DONE', 'PDA 确认执行 → DONE');
    eq(cf.movedQty, '15', '搬运 15');
    eq(qtyAt(LOC_A, BATCH_A), src0 - 15, 'PDA 补货源 -15');
    eq(qtyAt(LOC_B, BATCH_A), dst0 + 15, 'PDA 补货目标 +15');
    eq(txnCount('REPLENISH_OUT', repPdaTaskNo), 1, 'PDA 补货 REPLENISH_OUT 1 条');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v53/pda/replenish/confirm', { requestId: `v53-${RUN}-pda-cf1b`, taskNo: repPdaTaskNo }, 40001, '重复确认', '不允许执行');

    // 他人认领后不可确认：admin 扫码认领 → operator1 确认被拒 → admin 确认成功
    const c2 = await api('POST', '/wms_inventory/v53/replenish/create', {
      requestId: `v53-${RUN}-pda-c2`, ownerId: OWNER, warehouseId: WH, skuId: SKU_TEE, batchNo: BATCH_A,
      fromLocationId: LOC_A, toLocationId: LOC_B, qty: 4, remark: `V53-${RUN} PDA 补货2`,
    });
    repPdaTaskNo2 = c2.taskNo;
    const scan2 = await api('POST', '/wms_inventory/v53/pda/replenish/scan', {
      taskNo: repPdaTaskNo2, locationCode: `V53-${RUN}-L1`, skuCode: SKU_TEE_CODE,
    });
    eq(scan2.matched, true, 'admin 用 SKU 编码扫码通过');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v53/pda/replenish/confirm', { requestId: `v53-${RUN}-pda-cf2`, taskNo: repPdaTaskNo2 }, 40001, '非认领人确认被拒', '已被 admin 认领');
    const cf2 = await api('POST', '/wms_inventory/v53/pda/replenish/confirm', { requestId: `v53-${RUN}-pda-cf3`, taskNo: repPdaTaskNo2 });
    eq(cf2.status, 'DONE', '认领人 admin 确认成功');
    await fail('POST', '/wms_inventory/v53/pda/replenish/scan', {
      taskNo: repPdaTaskNo2, locationCode: `V53-${RUN}-L1`, skuCode: SKU_TEE_CODE,
    }, 40001, '已 DONE 任务不可再扫码', '不允许扫码作业');
  });

  // ------------------------------------------------------------------
  await step('F-13 仓库数据权限（fail-closed、查询 403、写入 40001、授权实时生效）', async () => {
    const metaAdmin = await api('GET', '/wms_inventory/v53/meta');
    eq(metaAdmin.warehouseScope, 'ALL', 'admin meta 仓库范围为 ALL');
    ok(metaAdmin.enums.auditStatuses.includes('PENDING'), 'meta 审核状态枚举含 PENDING');
    ok(metaAdmin.enums.applyStatuses.includes('CANCELLED'), 'meta 申请状态枚举含 CANCELLED');
    ok(metaAdmin.enums.mergeStatuses.includes('OPEN'), 'meta 合并状态枚举含 OPEN');
    ok(metaAdmin.warehouses.length > 0, 'admin meta 含全部仓库');

    const metaOp = await apiAs(TOK_OP, 'GET', '/wms_inventory/v53/meta');
    eq(JSON.stringify(metaOp.warehouseScope), JSON.stringify([String(WH)]), 'operator1 meta 范围为 [1001]');
    eq(metaOp.warehouses.length, 1, 'operator1 meta 仓库列表只含 1 个');
    eq(String(metaOp.warehouses[0].id), String(WH), 'operator1 meta 仓库为 1001');
    eq(metaOp.currentUser, 'operator1', 'meta 回显当前用户');
    const metaMgr = await apiAs(TOK_MGR, 'GET', '/wms_inventory/v53/meta');
    eq([...metaMgr.warehouseScope].sort().join(','), [String(WH), String(WH2)].sort().join(','), 'manager1 meta 范围为 [1001,4101]');

    // 查询越权 403
    await failAs(TOK_OP, 'POST', '/wms_inventory/v53/replenish/page', { warehouseId: WH2 }, 403, 'operator1 查 4101 补货列表', '无权访问该仓库');
    await failAs(TOK_MGR, 'POST', '/wms_inventory/v53/replenish/page', { warehouseId: WH_X }, 403, 'manager1 查 4102（未授权）', '无权访问该仓库');
    await apiAs(TOK_MGR, 'POST', '/wms_inventory/v53/replenish/page', { warehouseId: WH2 }, null, 'manager1 查 4101 补货列表');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v53/loc-clean/page', { warehouseId: WH2 }, 403, 'operator1 查 4101 整理列表');
    await failAs(TOK_OP, 'POST', '/wms_wave/v53/template/page', { warehouseId: WH2 }, 403, 'operator1 查 4101 波次模板');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v53/pick/merge-candidates', { warehouseId: WH2 }, 403, 'operator1 查 4101 合并候选');

    // 写入越权 40001
    await failAs(TOK_OP, 'POST', '/wms_inventory/v53/transfer-apply/create', {
      requestId: `v53-${RUN}-ta-perm1`, ownerId: OWNER, fromWarehouseId: WH, toWarehouseId: WH_X,
      fromLocationId: LOC_A, toLocationId: LOC_4102, skuId: SKU_TEE, qty: 1,
    }, 40001, 'operator1 写未授权调入仓', '无权操作该仓库');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v53/replenish/create', {
      requestId: `v53-${RUN}-rp-perm1`, ownerId: OWNER, warehouseId: WH2, skuId: SKU_TEE,
      fromLocationId: LOC_4101, toLocationId: 410102, qty: 1,
    }, 40001, 'operator1 在 4101 建补货', '无权操作该仓库');
    eq(Number(sqlRawOne(`SELECT COUNT(*) FROM wms_warehouse.wms_request_log WHERE request_id = 'v53-${RUN}-ta-perm1'`)), 0, '写越权失败不留幂等占位');

    // 列表收窄（不带 warehouseId）
    const opList = await apiAs(TOK_OP, 'POST', '/wms_inventory/v53/replenish/page', { pageNum: 1, pageSize: 50 });
    ok(opList.total >= 2, 'operator1 列表能看到本仓夹具任务');
    ok(opList.records.every((r) => String(r.warehouseId) === String(WH)), 'operator1 列表全部为 1001 仓');
    const mgrList = await apiAs(TOK_MGR, 'POST', '/wms_inventory/v53/transfer-apply/page', { pageNum: 1, pageSize: 50 });
    ok(mgrList.records.every((r) => [String(WH), String(WH2)].includes(String(r.fromWarehouseId))), 'manager1 列表收窄到已授权仓');

    // admin 直通
    const adminX = await api('POST', '/wms_inventory/v53/replenish/page', { warehouseId: WH_X });
    ok(adminX.total >= 0, 'admin 可查未授权给 operator1 的 4102 仓');

    // 授权维护：非管理员 403
    await failAs(TOK_OP, 'POST', '/wms_inventory/v53/wh-auth/save', { userId: 10001, warehouseIds: [WH2] }, 403, 'operator1 维护授权', '仅管理员');
    await failAs(TOK_MGR, 'POST', '/wms_inventory/v53/wh-auth/revoke', { userId: 10001, warehouseId: WH }, 403, 'manager1 撤销授权', '仅管理员');
    await fail('POST', '/wms_inventory/v53/wh-auth/save', { userId: 999999, warehouseIds: [WH2] }, 40400, '授权不存在用户');
    await fail('POST', '/wms_inventory/v53/wh-auth/save', { userId: 10001, warehouseIds: [999999] }, 40400, '授权不存在仓库');

    const list0 = await api('POST', '/wms_inventory/v53/wh-auth/list', { userId: 10001 });
    ok(list0.records.some((r) => String(r.warehouseId) === String(WH) && r.username === 'operator1'), '授权列表含种子授权 10001→1001');
    ok(Array.isArray(list0.users) && list0.users.length > 0, '授权列表带用户选项');

    // 授权 → 实时生效（无缓存）
    const sv = await api('POST', '/wms_inventory/v53/wh-auth/save', { userId: 10001, warehouseIds: [WH2] });
    addedAuth.push({ userId: 10001, warehouseId: WH2 });
    eq(String(sv.userId), '10001', '授权保存回显 userId');
    eq(Number(sv.granted), 1, '新增授权 1 条');
    const metaAfter = await apiAs(TOK_OP, 'GET', '/wms_inventory/v53/meta');
    ok([...metaAfter.warehouseScope].map(String).includes(String(WH2)), '授权后 operator1 meta 含 4101');
    await apiAs(TOK_OP, 'POST', '/wms_inventory/v53/replenish/page', { warehouseId: WH2 }, null, '授权后 operator1 可查 4101');
    const list1 = await api('POST', '/wms_inventory/v53/wh-auth/list', { userId: 10001 });
    const arow = list1.records.find((r) => String(r.warehouseId) === String(WH2));
    ok(!!arow, '授权列表含新授权 10001→4101');
    eq(arow.warehouseCode, WH2_CODE, '授权列表带仓库编码');

    // 撤销 → 实时收回
    const rv = await api('POST', '/wms_inventory/v53/wh-auth/revoke', { userId: 10001, warehouseId: WH2 });
    addedAuth.pop();
    eq(Number(rv.removed), 1, '撤销 1 条');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v53/replenish/page', { warehouseId: WH2 }, 403, '撤销后 operator1 再查 4101', '无权访问该仓库');
    const metaBack = await apiAs(TOK_OP, 'GET', '/wms_inventory/v53/meta');
    eq(JSON.stringify(metaBack.warehouseScope), JSON.stringify([String(WH)]), '撤销后 operator1 meta 回到 [1001]');
  });

  // ------------------------------------------------------------------
  await step('F-14 字段级审计追踪（改主数据写 old→new、同值不记）', async () => {
    const sup = await api('POST', '/wms_master/v52/supplier/save', {
      supplierCode: SUP_CODE, supplierName: 'V53 审计夹具供应商', contact: '张三', phone: '13800000001',
    });
    supplierId = sup.id;
    ok(!!supplierId, '创建供应商夹具');
    // 新建不写审计
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_data_audit_log WHERE biz_no = '${SUP_CODE}'`)), 0, '新建主数据不写审计');

    // 改 contact 张三 → 李四
    await api('POST', '/wms_master/v52/supplier/save', {
      id: supplierId, supplierCode: SUP_CODE, supplierName: 'V53 审计夹具供应商', contact: '李四', phone: '13800000001',
    });
    let pg = await api('POST', '/wms_inventory/v53/audit/page', { pageNum: 1, pageSize: 20, bizType: 'wms_supplier', bizNo: SUP_CODE });
    eq(pg.total, 1, '改 1 个字段只写 1 条审计（其他字段同值不记）');
    eq(pg.records[0].fieldName, 'contact', '审计字段 contact');
    eq(pg.records[0].oldValue, '张三', '旧值 张三');
    eq(pg.records[0].newValue, '李四', '新值 李四');
    eq(pg.records[0].operator, 'admin', '操作人 admin');
    eq(pg.records[0].bizType, 'wms_supplier', '业务类型 wms_supplier');
    eq(pg.records[0].bizNo, SUP_CODE, '业务单号 supplierCode');
    eq(String(pg.records[0].bizId), String(supplierId), '业务主键为供应商 id（字符串）');
    ok(!!pg.records[0].operatedAt, '审计带操作时间');

    // 同值更新不写行
    await api('POST', '/wms_master/v52/supplier/save', {
      id: supplierId, supplierCode: SUP_CODE, supplierName: 'V53 审计夹具供应商', contact: '李四', phone: '13800000001',
    });
    pg = await api('POST', '/wms_inventory/v53/audit/page', { pageNum: 1, pageSize: 20, bizType: 'wms_supplier', bizNo: SUP_CODE });
    eq(pg.total, 1, '同值更新不写审计行');

    // 改两次 → 两条（同字段两次）
    await api('POST', '/wms_master/v52/supplier/save', {
      id: supplierId, supplierCode: SUP_CODE, supplierName: 'V53 审计夹具供应商', contact: '王五', phone: '13800000001',
    });
    pg = await api('POST', '/wms_inventory/v53/audit/page', { pageNum: 1, pageSize: 20, bizType: 'wms_supplier', bizNo: SUP_CODE, fieldName: 'contact' });
    eq(pg.total, 2, '同字段改两次写两条审计');
    const pairs = pg.records.map((r) => `${r.oldValue}->${r.newValue}`).sort();
    eq(pairs.join(','), '张三->李四,李四->王五', '两条审计链 张三→李四→王五');
    // 字段过滤不匹配
    const none = await api('POST', '/wms_inventory/v53/audit/page', { pageNum: 1, pageSize: 20, bizType: 'wms_supplier', bizNo: SUP_CODE, fieldName: 'phone' });
    eq(none.total, 0, 'phone 未变化无审计行');
    // 种子审计可查
    const seed = await api('POST', '/wms_inventory/v53/audit/page', { pageNum: 1, pageSize: 10, bizType: 'wms_sku', bizNo: 'SKU-1001', fieldName: 'shelf_life' });
    ok(seed.total >= 1, '可查到种子审计（SKU-1001 shelf_life）');
    ok(seed.records.some((r) => r.oldValue === '180' && r.newValue === '365'), '种子审计 old 180 → new 365');
  });

  // ------------------------------------------------------------------
  await step('F-15 差错率（三来源与 SQL 口径一致、合计守恒、越权 403）', async () => {
    const sqlEx = `SELECT COUNT(*) FROM wms_exception_order WHERE deleted = 0 AND create_time >= DATE_SUB(NOW(), INTERVAL 7 DAY) AND warehouse_id = ${WH}`;
    const sqlChk = `SELECT COUNT(*) FROM wms_pda_check_record c JOIN wms_outbound_order o ON o.id = c.order_id
      WHERE c.deleted = 0 AND c.status = 'FAILED' AND c.create_time >= DATE_SUB(NOW(), INTERVAL 7 DAY) AND o.warehouse_id = ${WH}`;
    const sqlShort = `SELECT COUNT(*) FROM wms_outbound_order_item oi JOIN wms_outbound_order o ON o.id = oi.order_id
      WHERE oi.deleted = 0 AND IFNULL(oi.picked_qty,0) > 0 AND IFNULL(oi.picked_qty,0) < IFNULL(oi.order_qty,0)
      AND oi.update_time >= DATE_SUB(NOW(), INTERVAL 7 DAY) AND o.warehouse_id = ${WH}`;
    const ex = Number(sqlOne(sqlEx)), chk = Number(sqlOne(sqlChk)), sh = Number(sqlOne(sqlShort));
    ok(ex >= 1, '口径包含夹具超时异常单');

    const rep = await api('GET', `/wms_inventory/v53/report/error-rate?warehouseId=${WH}&days=7`);
    eq(rep.days, 7, '默认回显天数 7');
    eq(rep.exceptionOrders, ex, '异常单数与 SQL 一致');
    eq(rep.checkDiff, chk, '复核差异数与 SQL 一致');
    eq(rep.shortPick, sh, '短拣数与 SQL 一致');
    eq(rep.total, ex + chk + sh, '合计 = 异常单 + 复核差异 + 短拣');
    ok(Array.isArray(rep.details.exceptions) && Array.isArray(rep.details.checkDiffs) && Array.isArray(rep.details.shortPicks), '三类明细数组齐全');
    eq(rep.details.exceptions.length, Math.min(ex, 20), '异常单明细条数=min(异常单数,20)');

    // days 缺省 = 7
    const repDef = await api('GET', `/wms_inventory/v53/report/error-rate?warehouseId=${WH}`);
    eq(repDef.days, 7, 'days 缺省 7');
    eq(repDef.total, rep.total, '缺省天数与 days=7 一致');

    // 越权 403
    await failAs(TOK_OP, 'GET', `/wms_inventory/v53/report/error-rate?warehouseId=${WH2}&days=7`, null, 403, 'operator1 查 4101 差错率', '无权访问该仓库');
    // 不带 warehouseId → operator1 收窄为 1001，与 admin 查 1001 一致
    const repOp = await apiAs(TOK_OP, 'GET', '/wms_inventory/v53/report/error-rate?days=7');
    eq(repOp.total, rep.total, 'operator1 不带仓库时统计范围收窄为授权仓 1001');
    // admin 查未授权给 operator1 的 4102 仓（直通，且应为 0）
    const repX = await api('GET', `/wms_inventory/v53/report/error-rate?warehouseId=${WH_X}&days=7`);
    const sumX = repX.exceptionOrders + repX.checkDiff + repX.shortPick;
    eq(repX.total, sumX, '4102 仓合计守恒');
    eq(repX.exceptionOrders, 0, '4102 仓无异常单');
  });

  // ------------------------------------------------------------------
  await step('F-16 异常升级规则（超时写升级记录+通知各 1 条、不重复）', async () => {
    await fail('POST', '/wms_inventory/v53/escalation/rule/save', { ruleCode: ESC_RULE, ruleName: 'x', thresholdMinutes: 0 }, 40000, '阈值 0');
    await fail('POST', '/wms_inventory/v53/escalation/rule/save', { ruleCode: '', ruleName: 'x', thresholdMinutes: 10 }, 40000, '缺 ruleCode');

    const sv = await api('POST', '/wms_inventory/v53/escalation/rule/save', {
      ruleCode: ESC_RULE, ruleName: 'V53 超时 10 分钟升级', thresholdMinutes: 10, escalateToRole: 'warehouse_manager', enabled: true,
    });
    ok(sv.id, '规则保存返回 id');
    eq(sv.ruleCode, ESC_RULE, '规则保存回显编码');
    await fail('POST', '/wms_inventory/v53/escalation/rule/save', {
      ruleCode: ESC_RULE, ruleName: '重复', thresholdMinutes: 5,
    }, 40000, '规则编码重复', '已存在');

    const pg = await api('POST', '/wms_inventory/v53/escalation/rule/page', { pageNum: 1, pageSize: 20 });
    const rr = pg.records.find((r) => r.ruleCode === ESC_RULE);
    ok(!!rr, '规则分页命中');
    eq(Number(rr.thresholdMinutes), 10, '规则分页 thresholdMinutes=10');
    eq(rr.escalateToRole, 'warehouse_manager', '规则分页 escalateToRole');
    eq(Number(rr.enabled), 1, '规则分页 enabled=1');

    // 首次扫描：EX1 超时未闭环命中；EX2 未超时、EX3 已关闭不命中
    const run1 = await api('POST', '/wms_inventory/v53/escalation/run', {});
    ok(run1.scannedRules >= 1, '至少扫描 1 条启用规则');
    const mine1 = (run1.items || []).filter((i) => i.ruleCode === ESC_RULE);
    ok(mine1.some((i) => i.exceptionNo === `EX-V53-${RUN}-1`), '超时 OPEN 的 EX1 被升级');
    ok(!mine1.some((i) => i.exceptionNo === `EX-V53-${RUN}-2`), '刚创建的 EX2 不升级');
    ok(!mine1.some((i) => i.exceptionNo === `EX-V53-${RUN}-3`), '已关闭的 EX3 不升级');
    eq(mine1.filter((i) => i.exceptionNo === `EX-V53-${RUN}-1`)[0].escalatedTo, 'warehouse_manager', '升级对象 warehouse_manager');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_escalation_log WHERE rule_code = '${ESC_RULE}' AND biz_id = ${EX1}`)), 1, '升级记录 1 条');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_notify_message WHERE msg_type = 'ESCALATION' AND ref_id = ${EX1} AND receiver = 'warehouse_manager' AND content LIKE '%超过 10 分钟%'`)), 1, '本规则站内通知 1 条（receiver=role=warehouse_manager）');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_notify_message WHERE msg_type = 'ESCALATION' AND ref_id IN (${EX2}, ${EX3})`)), 0, 'EX2/EX3 无通知');

    // 再次扫描：不重复升级、不重复通知
    const run2 = await api('POST', '/wms_inventory/v53/escalation/run', {});
    const mine2 = (run2.items || []).filter((i) => i.ruleCode === ESC_RULE && i.exceptionNo === `EX-V53-${RUN}-1`);
    eq(mine2.length, 0, '再次扫描不重复升级');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_escalation_log WHERE rule_code = '${ESC_RULE}' AND biz_id = ${EX1}`)), 1, '升级记录仍为 1 条');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_notify_message WHERE msg_type = 'ESCALATION' AND ref_id = ${EX1} AND content LIKE '%超过 10 分钟%'`)), 1, '本规则通知仍为 1 条');

    // 改规则（阈值 5 分钟）：id 更新
    const up = await api('POST', '/wms_inventory/v53/escalation/rule/save', {
      id: sv.id, ruleCode: ESC_RULE, ruleName: 'V53 超时 5 分钟升级', thresholdMinutes: 5, escalateToRole: 'admin', enabled: false,
    });
    eq(up.id, sv.id, '规则更新返回同一 id');
    eq(Number(sqlOne(`SELECT threshold_minutes FROM wms_escalation_rule WHERE id = ${sv.id}`)), 5, '阈值更新为 5');
    eq(Number(sqlOne(`SELECT enabled FROM wms_escalation_rule WHERE id = ${sv.id}`)), 0, '规则停用 enabled=0');
    // 停用后扫描不命中该规则
    const run3 = await api('POST', '/wms_inventory/v53/escalation/run', {});
    ok(!(run3.items || []).some((i) => i.ruleCode === ESC_RULE), '停用规则不再参与扫描');
  });

  // ------------------------------------------------------------------
  await step('收尾：夹具清理并复核', async () => {
    cleanup();
    assertClean();
  });
}

function expect_still_unassigned(taskNo) {
  eq(sqlOne(`SELECT IFNULL(assignee, 'NULL') FROM wms_replenish_task WHERE task_no = '${taskNo}'`), 'NULL', '扫码校验失败不认领任务');
}

main()
  .then(() => {
    console.log(`\nV5.3 结果：${checks - failures}/${checks} 断言通过`);
    if (failures) process.exit(1);
  })
  .catch((e) => {
    console.error(`\nV5.3 失败：${e.message}`);
    try { cleanup(); console.error('夹具已清理'); } catch (err) { console.error(`清理失败：${err.message}`); }
    process.exit(1);
  });
