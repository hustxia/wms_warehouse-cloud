#!/usr/bin/env node
/**
 * WMS V5.4 增值服务与组合加工端到端验证（S8）。
 *
 * 与 e2e-cloud / v40 / v41 / v51 / v52 / v53 独立：夹具前缀 `V54-<run>` 与固定夹具 ID（549xxx），
 * 自建自清，不触碰既有 seed 现场（不改 seed 库存、不污染 PURCHASE/SALES 统计）。
 *
 * 覆盖 13 条排期条目：
 *   F-01 元数据与权限点（V54ApiPerms fail-closed、三族权限、仓库/货主范围）
 *   F-02 贴标/换标工单与完工门禁（ref_order_no 未完工拒分配 40001，完工后放行）
 *   F-03 组套 KIT（一减一增两条流水、库存恒等式、按件收费）
 *   F-04 拆套 UNPACK（反向一减一增、工时收费）
 *   F-05 称重 WEIGHT（首重+续重公式）与耗料明细扣减
 *   F-06 简单加工 PROCESS（工时收费）与取消不动库存
 *   F-07 越库 CROSS_DOCK（不落真实库位、location_id=0 一对流水、数量上限、取消）
 *   F-08 直通 FLOW_THROUGH（短暂落集货位、一对流水、库存归零）
 *   F-09 寄售 / VMI（owner_type=CONSIGNMENT 独立台账、普通 FEFO/分配/冻结排除、normalAvailable=0）
 *   F-10 生产入库 PRODUCE_IN / 生产领料 PRODUCE_ISSUE（不污染 PURCHASE/SALES 统计）
 *   F-11 MES 领退料双幂等（mesNo+action 重复推送不重复建单/不动库存）
 *   F-12 越权与状态守卫（写 40001、查 403、列表收窄、非法跃迁）
 *   F-13 收尾清理复核
 */
import { execFileSync } from 'node:child_process';
import { createHmac, randomBytes } from 'node:crypto';

const GATEWAY = process.env.GATEWAY_URL || 'http://127.0.0.1:8100';
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
const INV_DB = process.env.INV_DB || 'wms_inventory';
const INV_TABLES = ['wms_inventory', 'wms_inventory_txn', 'wms_allocation', 'wms_request_log'];
const RUN = randomBytes(3).toString('hex');
const P = `V54-${RUN}`;
const INVENTORY_DIRECT = process.env.INVENTORY_URL || 'http://127.0.0.1:8145';
const INTERNAL_TOKEN = process.env.INTERNAL_TOKEN || 'wms-internal';

// ---------- 固定夹具 ----------
const WH = 1001, OWNER = 1001, ZONE = 1002;
const SKU_TEE = 1001, SKU_BAG = 1002;
const LOC_MAT = 549001, LOC_KIT = 549002, LOC_PART = 549003, LOC_CONS = 549004,
  LOC_STAGE = 549005, LOC_MISC = 549006;
const INV_MAT = 549301, INV_UNPACK = 549302, INV_ISSUE = 549303, INV_CONS = 549304,
  INV_CONS2 = 549305;
const TXN1 = 549401;
const ORD_IN_DOCK = 549200, ORD_IN_FLOW = 549201, ORD_VAS = 549210;
const ITM_IN_DOCK = 549230, ITM_IN_FLOW = 549231, ITM_VAS = 549220;
const ORD_OUT_DOCK = 549211, ORD_OUT_FLOW = 549212;
const ITM_OUT_DOCK = 549221, ITM_OUT_FLOW = 549222;
const IN_DOCK_NO = `${P}-IN-DOCK`, IN_FLOW_NO = `${P}-IN-FLOW`, OUT_VAS_NO = `${P}-OUT-VAS`,
  OUT_DOCK_NO = `${P}-OUT-DOCK`, OUT_FLOW_NO = `${P}-OUT-FLOW`;
const BATCH_MAT = `${P}-MAT`, BATCH_KIT = `${P}-KIT`, BATCH_UNPACK = `${P}-UNPACK`,
  BATCH_PART = `${P}-PART`, BATCH_ISSUE = `${P}-ISSUE`, BATCH_CONS = `${P}-CONS`,
  BATCH_CONS2 = `${P}-CONS2`, BATCH_DOCK = `${P}-DOCK`, BATCH_FLOW = `${P}-FLOW`;
const INV_IDS = [INV_MAT, INV_UNPACK, INV_ISSUE, INV_CONS, INV_CONS2];
const LOC_IDS = [LOC_MAT, LOC_KIT, LOC_PART, LOC_CONS, LOC_STAGE, LOC_MISC];
const ORD_IDS = [ORD_IN_DOCK, ORD_IN_FLOW, ORD_VAS, ORD_OUT_DOCK, ORD_OUT_FLOW];

let checks = 0;
let TOKEN, TOK_OP, TOK_MGR, TOK_OWNER;

// ---------- 断言与 SQL 工具 ----------
function ok(cond, msg) {
  checks++;
  if (!cond) throw new Error(`断言失败 #${checks}：${msg}`);
}
function eq(actual, expect, msg) {
  ok(String(actual) === String(expect), `${msg}（期望 ${expect}，实际 ${actual}）`);
}
function includes(s, part, msg) {
  ok(String(s == null ? '' : s).includes(part), `${msg}（需含「${part}」，实际「${s}」）`);
}
function rid(action) { return `${P}-${action}-${randomBytes(2).toString('hex')}`; }

function qualifyInv(query) {
  let out = String(query);
  for (const t of [...INV_TABLES].sort((a, b) => b.length - a.length)) {
    out = out.replace(new RegExp(`(?<![\\w.])${t}(?![\\w.])`, 'g'), `${INV_DB}.${t}`);
  }
  return out;
}
function sqlRaw(q) {
  try {
    return execFileSync(MYSQL_BIN,
      [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
        '-e', q, DB_NAME],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 32 * 1024 * 1024 })
      .replace(/\r/g, '');
  } catch (e) {
    const detail = String(e.stderr || e.message || '')
      .split('\n').filter((l) => l && !l.includes('Using a password')).slice(0, 5).join(' | ');
    throw new Error(`SQL 失败：${detail}\n${String(q).trim().slice(0, 240)}`);
  }
}
function sql(q) { return sqlRaw(qualifyInv(q)); }
function sqlOne(q) {
  const lines = sql(q).trim().split('\n').filter(Boolean);
  return lines.length ? lines[0].trim() : '';
}
function sqlObjects(q) {
  const lines = execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '--raw', '--default-character-set=utf8mb4',
      '-e', qualifyInv(q), DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 32 * 1024 * 1024 })
    .replace(/\r/g, '').split('\n').filter(Boolean);
  if (!lines.length) return [];
  const cols = lines[0].split('\t');
  return lines.slice(1).map((line) => {
    const vals = line.split('\t');
    return Object.fromEntries(cols.map((c, i) => [c, vals[i]]));
  });
}
const num = (q) => Number(sqlOne(q) || 0);
function qtyOf(invId) { return num(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${invId}`); }
function txnCount(type, refNo) {
  return num(`SELECT COUNT(*) FROM wms_inventory_txn WHERE deleted = 0 AND txn_type = '${type}' AND ref_order_no = '${refNo}'`);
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
function internalHeaders(caller = 'v54-e2e') {
  const ts = String(Date.now());
  const nonce = randomBytes(16).toString('hex');
  const sig = createHmac('sha256', INTERNAL_TOKEN).update(`${caller}\n${ts}\n${nonce}`).digest('hex');
  return {
    'Content-Type': 'application/json', 'X-Internal-Token': INTERNAL_TOKEN,
    'X-Internal-Caller': caller, 'X-Internal-Timestamp': ts,
    'X-Internal-Nonce': nonce, 'X-Internal-Signature': sig,
  };
}
async function fefoCandidates(skuId) {
  const r = await raw('POST', `${INVENTORY_DIRECT}/internal/inventory/fefo-candidates`,
    { warehouseId: WH, ownerId: OWNER, skuId }, internalHeaders());
  eq(r.status, 200, `FEFO 候选查询 HTTP 200（SKU ${skuId}）`);
  eq(r.json && r.json.code, 200, `FEFO 候选查询业务码 200（SKU ${skuId}）`);
  return r.json.data;
}

async function api(method, path, body, label) {
  const r = await raw(method, GATEWAY + path, body);
  ok(r.status === 200, `${label || path} HTTP ${r.status}：${r.text.slice(0, 180)}`);
  ok(r.json && r.json.code === 200, `${label || path} 业务码非 200：${r.text.slice(0, 240)}`);
  return r.json.data;
}
async function apiAs(tok, method, path, body, label) {
  const r = await raw(method, GATEWAY + path, body, headersOf(tok));
  ok(r.status === 200, `${label || path} HTTP ${r.status}：${r.text.slice(0, 180)}`);
  ok(r.json && r.json.code === 200, `${label || path} 业务码非 200：${r.text.slice(0, 240)}`);
  return r.json.data;
}
async function failAs(tok, method, path, body, code, label, msgPart) {
  const r = await raw(method, GATEWAY + path, body, headersOf(tok));
  eq(r.status, 200, `${label || path} 应 HTTP 200（业务异常契约）`);
  eq(r.json && r.json.code, code, `${label || path} 业务码：${r.text.slice(0, 240)}`);
  if (msgPart) includes(r.json.msg, msgPart, `${label || path} 提示`);
  return r.json;
}
const fail = (method, path, body, code, label, msgPart) => failAs(TOKEN, method, path, body, code, label, msgPart);
async function failStatus(tok, method, path, body, status, label) {
  const r = await raw(method, GATEWAY + path, body, headersOf(tok));
  eq(r.status, status, `${label} HTTP 状态码`);
}


function issueToken(username, tag) {
  const token = `v54-${RUN}-${tag}`;
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${token}', '${username}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  return token;
}

async function step(name, fn) {
  process.stdout.write(`\n[${name}]\n`);
  await fn();
  console.log(`  通过，累计断言 ${checks}`);
}

// ==================== 夹具 ====================

function cleanup() {
  sql(`DELETE FROM wms_mes_material_log WHERE request_id LIKE '${P}-%' OR mes_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_consignment_ledger WHERE ledger_no LIKE '${P}-%' OR ref_order_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_vas_charge WHERE work_order_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_vas_material WHERE work_order_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_vas_work_order WHERE request_id LIKE '${P}-%' OR ref_order_no LIKE '${P}-%' OR remark LIKE '${P}-%'`);
  sql(`DELETE FROM wms_crossdock_task WHERE request_id LIKE '${P}-%' OR inbound_order_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_allocation WHERE order_id IN (${ORD_IDS.join(',')})`);
  sql(`DELETE FROM wms_outbound_order_item WHERE order_id IN (${ORD_IDS.join(',')})`);
  sql(`DELETE FROM wms_outbound_order WHERE id IN (${ORD_IDS.join(',')}) OR order_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_inbound_order_item WHERE order_id IN (${ORD_IDS.join(',')})`);
  sql(`DELETE FROM wms_inbound_order WHERE id IN (${ORD_IDS.join(',')}) OR order_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR id >= ${TXN1} AND id < ${TXN1 + 10}`);
  sql(`DELETE FROM wms_inventory WHERE batch_no LIKE '${P}%' OR id IN (${INV_IDS.join(',')})`);
  sql(`DELETE FROM wms_location WHERE id IN (${LOC_IDS.join(',')})`);
  sqlRaw(`DELETE FROM wms_warehouse.wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM sys_session WHERE token LIKE 'v54-${RUN}-%'`);
}

function setup() {
  cleanup();
  sql(`INSERT INTO wms_location (id, warehouse_id, zone_id, location_code, location_type, status, deleted) VALUES
      (${LOC_MAT}, ${WH}, ${ZONE}, '${P}-L1', 'STORAGE', 1, 0),
      (${LOC_KIT}, ${WH}, ${ZONE}, '${P}-L2', 'STORAGE', 1, 0),
      (${LOC_PART}, ${WH}, ${ZONE}, '${P}-L3', 'STORAGE', 1, 0),
      (${LOC_CONS}, ${WH}, ${ZONE}, '${P}-L4', 'STORAGE', 1, 0),
      (${LOC_STAGE}, ${WH}, ${ZONE}, '${P}-L5', 'STAGING', 1, 0),
      (${LOC_MISC}, ${WH}, ${ZONE}, '${P}-L6', 'STORAGE', 1, 0)`);
  // 期初库存与流水一一对应（reconcile.mjs 0 差异）
  sql(`INSERT INTO wms_inventory
      (id, warehouse_id, owner_id, sku_id, location_id, batch_no, owner_type, qty_on_hand, qty_allocated, qty_locked,
       version, updated_at, create_time, update_time, create_by, update_by, deleted) VALUES
      (${INV_MAT}, ${WH}, ${OWNER}, ${SKU_BAG}, ${LOC_MAT}, '${BATCH_MAT}', 'OWNED', 100, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_UNPACK}, ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC_KIT}, '${BATCH_UNPACK}', 'OWNED', 20, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_ISSUE}, ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC_MISC}, '${BATCH_ISSUE}', 'OWNED', 30, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_CONS}, ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC_CONS}, '${BATCH_CONS}', 'CONSIGNMENT', 20, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_CONS2}, ${WH}, ${OWNER}, ${SKU_BAG}, ${LOC_CONS}, '${BATCH_CONS2}', 'CONSIGNMENT', 10, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0)`);
  sql(`INSERT INTO wms_inventory_txn
      (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
       qty_change, qty_before, qty_after, ref_order_no, operator_id, remark,
       created_at, create_time, update_time, create_by, update_by, deleted) VALUES
      (${TXN1}, 'TXN-${P}-1', 'INIT', ${WH}, ${OWNER}, ${SKU_BAG}, ${LOC_MAT}, '${BATCH_MAT}', 100, 0, 100, '${P}-INIT', 1, 'V5.4 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 1}, 'TXN-${P}-2', 'INIT', ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC_KIT}, '${BATCH_UNPACK}', 20, 0, 20, '${P}-INIT', 1, 'V5.4 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 2}, 'TXN-${P}-3', 'INIT', ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC_MISC}, '${BATCH_ISSUE}', 30, 0, 30, '${P}-INIT', 1, 'V5.4 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 3}, 'TXN-${P}-4', 'CONSIGN_IN', ${WH}, ${OWNER}, ${SKU_TEE}, ${LOC_CONS}, '${BATCH_CONS}', 20, 0, 20, '${P}-INIT', 1, 'V5.4 e2e 期初寄售', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 4}, 'TXN-${P}-5', 'CONSIGN_IN', ${WH}, ${OWNER}, ${SKU_BAG}, ${LOC_CONS}, '${BATCH_CONS2}', 10, 0, 10, '${P}-INIT', 1, 'V5.4 e2e 期初寄售', NOW(), NOW(), NOW(), 1, 1, 0)`);
  // 越库用入库单 + 出库单（明细数量一致 10 / 6）
  sql(`INSERT INTO wms_inbound_order
      (id, order_no, order_type, warehouse_id, owner_id, status, deleted, create_time, update_time) VALUES
      (${ORD_IN_DOCK}, '${IN_DOCK_NO}', 'PURCHASE', ${WH}, ${OWNER}, 'RECEIVED', 0, NOW(), NOW()),
      (${ORD_IN_FLOW}, '${IN_FLOW_NO}', 'PURCHASE', ${WH}, ${OWNER}, 'RECEIVED', 0, NOW(), NOW())`);
  sql(`INSERT INTO wms_inbound_order_item
      (id, order_id, line_no, sku_id, batch_no, expected_qty, received_qty, putaway_qty, location_id, status, owner_id, deleted, create_time, update_time) VALUES
      (${ITM_IN_DOCK}, ${ORD_IN_DOCK}, 1, ${SKU_TEE}, '${BATCH_DOCK}', 12, 12, 0, ${LOC_MISC}, 'RECEIVED', ${OWNER}, 0, NOW(), NOW()),
      (${ITM_IN_FLOW}, ${ORD_IN_FLOW}, 1, ${SKU_BAG}, '${BATCH_FLOW}', 6, 6, 0, ${LOC_MISC}, 'RECEIVED', ${OWNER}, 0, NOW(), NOW())`);
  sql(`INSERT INTO wms_outbound_order
      (id, order_no, order_type, warehouse_id, owner_id, status, audit_status, deleted, create_time, update_time) VALUES
      (${ORD_OUT_DOCK}, '${OUT_DOCK_NO}', 'SALES', ${WH}, ${OWNER}, 'ALLOCATED', 'APPROVED', 0, NOW(), NOW()),
      (${ORD_OUT_FLOW}, '${OUT_FLOW_NO}', 'SALES', ${WH}, ${OWNER}, 'ALLOCATED', 'APPROVED', 0, NOW(), NOW()),
      (${ORD_VAS}, '${OUT_VAS_NO}', 'SALES', ${WH}, ${OWNER}, 'CREATED', 'APPROVED', 0, NOW(), NOW())`);
  sql(`INSERT INTO wms_outbound_order_item
      (id, order_id, line_no, sku_id, batch_no, order_qty, allocated_qty, picked_qty, shipped_qty, status, owner_id, deleted, create_time, update_time) VALUES
      (${ITM_OUT_DOCK}, ${ORD_OUT_DOCK}, 1, ${SKU_TEE}, '${BATCH_DOCK}', 12, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW()),
      (${ITM_OUT_FLOW}, ${ORD_OUT_FLOW}, 1, ${SKU_BAG}, '${BATCH_FLOW}', 6, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW()),
      (${ITM_VAS}, ${ORD_VAS}, 1, ${SKU_TEE}, '${BATCH_ISSUE}', 2, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW())`);
  TOKEN = issueToken('admin', 'admin');
  TOK_OP = issueToken('operator1', 'op');
  TOK_MGR = issueToken('manager1', 'mgr');
  TOK_OWNER = issueToken('owner_a', 'owner');
}

// ==================== 验证步骤 ====================

async function mainRun() {
  console.log(`V5.4 e2e START run=${RUN}`);
  setup();

  await step('F-01 元数据与权限点（fail-closed 三族）', async () => {
    const meta = await api('GET', '/wms_inventory/v54/meta');
    eq(meta.warehouseScope, 'ALL', 'admin 仓库范围 ALL');
    ok(meta.enums.vasTypes.includes('KIT') && meta.enums.vasTypes.includes('UNPACK'), 'meta 含组套与拆套枚举');
    ok(meta.enums.chargeBasis.includes('WEIGHT') && meta.enums.taskModes.includes('FLOW_THROUGH'), 'meta 含计费与直通枚举');
    ok(meta.owners.length > 0 && meta.warehouses.length > 0 && meta.skus.length > 0 && meta.locations.length > 0, 'meta 含主数据');
    eq(meta.currentUser, 'admin', 'meta 当前用户 admin');
    const metaOp = await apiAs(TOK_OP, 'GET', '/wms_inventory/v54/meta');
    eq(JSON.stringify(metaOp.warehouseScope), JSON.stringify(['1001']), 'operator1 仓库范围 [1001]');
    const metaMgr = await apiAs(TOK_MGR, 'GET', '/wms_inventory/v54/meta');
    eq([...metaMgr.warehouseScope].sort().join(','), ['1001', '4101'].sort().join(','), 'manager1 仓库范围 [1001,4101]');
    await apiAs(TOK_OP, 'POST', '/wms_inventory/v54/vas/page', { pageNum: 1, pageSize: 5 }, 'operator1 访问 vas 族');
    await apiAs(TOK_OP, 'POST', '/wms_inventory/v54/crossdock/page', { pageNum: 1, pageSize: 5 }, 'operator1 访问 crossdock 族');
    await apiAs(TOK_OP, 'POST', '/wms_inventory/v54/consignment/page', { pageNum: 1, pageSize: 5 }, 'operator1 访问 consignment 族');
    ok(true, '三族权限点均可用');
    await failStatus(TOK_OP, 'POST', '/wms_inventory/v54/unregistered', {}, 403, '未注册 V54 端点 fail-closed');
    const seed = await api('POST', '/wms_inventory/v54/vas/page', { orderNo: 'VAS-SEED-LABEL' });
    eq(seed.total, 1, '种子增值工单可见');
    eq(seed.records[0].labelTemplateCode, 'LBL-STD-100', '种子标签模板回显');
  });

  await step('F-02 贴标/换标与完工门禁（未完工禁止出库）', async () => {
    const reqId = rid('vas-label');
    const payload = {
      requestId: reqId, orderType: 'LABEL', warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_ISSUE, locationId: LOC_MISC, planQty: 3,
      labelTemplateCode: 'LBL-V54-TEST', chargeBasis: 'PIECE', unitPrice: 0.5,
      refOrderNo: OUT_VAS_NO, remark: `${P} 贴标门禁`,
    };
    const created = await api('POST', '/wms_inventory/v54/vas/create', payload, '创建贴标工单');
    ok(/^VAS/.test(created.orderNo), `工单号 ${created.orderNo}`);
    eq(created.status, 'CREATED', '工单初始 CREATED');
    const replay = await api('POST', '/wms_inventory/v54/vas/create', payload, '贴标工单幂等重放');
    eq(replay.orderNo, created.orderNo, '同 requestId 重放回原工单号');
    eq(replay.replayed, true, '重放带 replayed=true');
    eq(num(`SELECT COUNT(*) FROM wms_vas_work_order WHERE order_no = '${created.orderNo}'`), 1, '幂等未重复建单');

    await fail('POST', `/wms_outbound_order/${ORD_VAS}/allocate`, { requestId: rid('alloc-block') },
      40001, '未完工增值工单禁止分配出库', '关联增值工单未完工');
    await fail('POST', '/wms_inventory/v54/vas/finish', { requestId: rid('finish-early'), orderNo: created.orderNo },
      40001, 'CREATED 直接完工被拒', '仅进行中的增值工单可完工');
    const started = await api('POST', '/wms_inventory/v54/vas/start',
      { requestId: rid('vas-start'), orderNo: created.orderNo }, '开始贴标工单');
    eq(started.status, 'IN_PROGRESS', '工单进入 IN_PROGRESS');
    await fail('POST', `/wms_outbound_order/${ORD_VAS}/allocate`, { requestId: rid('alloc-block2') },
      40001, 'IN_PROGRESS 工单仍禁止分配出库', '关联增值工单未完工');
    const finished = await api('POST', '/wms_inventory/v54/vas/finish',
      { requestId: rid('vas-finish'), orderNo: created.orderNo }, '完工贴标工单');
    eq(finished.status, 'DONE', '工单 DONE');
    eq(finished.chargeAmount, '1.50', '贴标按件收费 3×0.5=1.50');
    eq(finished.txnCount, 0, '纯贴标不动库存');
    await fail('POST', '/wms_inventory/v54/vas/finish', { requestId: rid('finish-again'), orderNo: created.orderNo },
      40001, '重复完工被拒', '仅进行中的增值工单可完工');
    const detail = await api('GET', `/wms_inventory/v54/vas/detail?orderNo=${created.orderNo}`);
    eq(detail.order.labelTemplateCode, 'LBL-V54-TEST', '详情回显标签模板');
    eq(detail.charges.length, 1, '贴标收费明细 1 条');
    eq(Number(detail.charges[0].amount), Number(finished.chargeAmount), '收费明细金额与完工回显一致');

    // 完工后出库分配放行（FEFO 动态选行，核对占用总量 +2）
    const allocSql = `SELECT COALESCE(SUM(qty_allocated), 0) FROM wms_inventory WHERE warehouse_id = ${WH} AND owner_id = ${OWNER} AND sku_id = ${SKU_TEE}`;
    const allocBefore = num(allocSql);
    const alloc = await api('POST', `/wms_outbound_order/${ORD_VAS}/allocate`, { requestId: rid('alloc-ok') }, '完工后分配出库');
    eq(alloc.orderNo, OUT_VAS_NO, '关联出库单分配成功');
    eq(alloc.status, 'ALLOCATED', '出库单转 ALLOCATED');
    const slices = alloc.items[0].allocations;
    eq(slices.length, 1, '分配切片 1 条');
    eq(Number(slices[0].qty), 2, '分配数量 2');
    eq(num(allocSql) - allocBefore, 2, '分配使 SKU-1001 占用总量增加 2');
    eq(qtyOf(INV_ISSUE), 30, '分配不改在库量：仍为 30');

    // 换标缺模板校验 + 取消不动库存
    await fail('POST', '/wms_inventory/v54/vas/create', {
      requestId: rid('relabel-no-tpl'), orderType: 'RELABEL', warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_ISSUE, locationId: LOC_MISC, planQty: 1,
      chargeBasis: 'PIECE', unitPrice: 1,
    }, 40000, '换标缺标签模板被拒', 'labelTemplateCode');
    const cancelOrder = await api('POST', '/wms_inventory/v54/vas/create', {
      requestId: rid('vas-cancel'), orderType: 'RELABEL', warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_ISSUE, locationId: LOC_MISC, planQty: 2,
      labelTemplateCode: 'LBL-NEW-01', chargeBasis: 'PIECE', unitPrice: 1,
    }, '创建可取消换标工单');
    const cancelled = await api('POST', '/wms_inventory/v54/vas/cancel',
      { requestId: rid('cancel-exec'), orderNo: cancelOrder.orderNo }, '取消换标工单');
    eq(cancelled.status, 'CANCELLED', '工单已取消');
    eq(num(`SELECT COUNT(*) FROM wms_vas_charge WHERE work_order_no = '${cancelOrder.orderNo}'`), 0, '取消不写收费');
    eq(qtyOf(INV_ISSUE), 30, '取消不动库存');
  });

  await step('F-03 组套 KIT（一减一增两条流水与按件收费）', async () => {
    const created = await api('POST', '/wms_inventory/v54/vas/create', {
      requestId: rid('vas-kit'), orderType: 'KIT', warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_KIT, locationId: LOC_KIT, planQty: 4,
      kitSkuId: SKU_BAG, kitBatchNo: BATCH_MAT, kitRatio: 2, kitLocationId: LOC_MAT,
      chargeBasis: 'PIECE', unitPrice: 2.0, remark: `${P} 组套`,
    }, '创建组套工单');
    await api('POST', '/wms_inventory/v54/vas/start', { requestId: rid('kit-start'), orderNo: created.orderNo });
    const finished = await api('POST', '/wms_inventory/v54/vas/finish',
      { requestId: rid('kit-finish'), orderNo: created.orderNo }, '完工组套工单');
    eq(finished.txnCount, 2, '组套写 KIT_OUT/KIT_IN 两条流水');
    eq(finished.chargeAmount, '8.00', '组套按件收费 4×2=8.00');
    eq(qtyOf(INV_MAT), 92, '原料库存 100-4×2=92');
    eq(num(`SELECT qty_on_hand FROM wms_inventory WHERE sku_id = ${SKU_TEE} AND batch_no = '${BATCH_KIT}'`), 4, '成品库存 +4');
    eq(txnCount('KIT_OUT', created.orderNo), 1, 'KIT_OUT 流水 1 条');
    eq(txnCount('KIT_IN', created.orderNo), 1, 'KIT_IN 流水 1 条');
    const tOut = sqlObjects(`SELECT qty_change, qty_before, qty_after FROM wms_inventory_txn WHERE txn_type = 'KIT_OUT' AND ref_order_no = '${created.orderNo}'`)[0];
    eq(tOut.qty_change, '-8.000', 'KIT_OUT qty_change=-8');
    eq(Number(tOut.qty_before) - Number(tOut.qty_after), 8, 'KIT_OUT 前后差=8');
    const tIn = sqlObjects(`SELECT qty_change, qty_before, qty_after FROM wms_inventory_txn WHERE txn_type = 'KIT_IN' AND ref_order_no = '${created.orderNo}'`)[0];
    eq(tIn.qty_change, '4.000', 'KIT_IN qty_change=4');
    eq(Number(tIn.qty_after) - Number(tIn.qty_before), 4, 'KIT_IN 前后差=4');
    const charge = await api('POST', '/wms_inventory/v54/vas/charge/page', { workOrderNo: created.orderNo });
    eq(charge.total, 1, '收费明细 1 条');
    eq(Number(charge.records[0].amount), 8, '收费金额 8');
  });

  await step('F-04 拆套 UNPACK（反向一减一增与工时收费）', async () => {
    const created = await api('POST', '/wms_inventory/v54/vas/create', {
      requestId: rid('vas-unpack'), orderType: 'UNPACK', warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_UNPACK, locationId: LOC_KIT, planQty: 5,
      kitSkuId: SKU_BAG, kitBatchNo: BATCH_PART, kitRatio: 3, kitLocationId: LOC_PART,
      chargeBasis: 'HOUR', unitPrice: 6.0, laborHours: 2, remark: `${P} 拆套`,
    }, '创建拆套工单');
    await api('POST', '/wms_inventory/v54/vas/start', { requestId: rid('unpack-start'), orderNo: created.orderNo });
    const finished = await api('POST', '/wms_inventory/v54/vas/finish',
      { requestId: rid('unpack-finish'), orderNo: created.orderNo }, '完工拆套工单');
    eq(finished.txnCount, 2, '拆套写 UNPACK_OUT/UNPACK_IN 两条流水');
    eq(finished.chargeAmount, '12.00', '工时收费 2×6=12.00');
    eq(qtyOf(INV_UNPACK), 15, '成品库存 20-5=15');
    eq(num(`SELECT qty_on_hand FROM wms_inventory WHERE sku_id = ${SKU_BAG} AND batch_no = '${BATCH_PART}'`), 15, '拆出原料 +5×3=15');
    eq(txnCount('UNPACK_OUT', created.orderNo), 1, 'UNPACK_OUT 流水 1 条');
    eq(txnCount('UNPACK_IN', created.orderNo), 1, 'UNPACK_IN 流水 1 条');
  });

  await step('F-05 称重 WEIGHT（首重续重）与耗料明细', async () => {
    const created = await api('POST', '/wms_inventory/v54/vas/create', {
      requestId: rid('vas-weigh'), orderType: 'WEIGH', warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_ISSUE, locationId: LOC_MISC, planQty: 8,
      chargeBasis: 'WEIGHT', unitPrice: 10, firstWeight: 1, continuedUnitPrice: 2,
      grossWeight: 3.2,
      materials: [{ skuId: SKU_BAG, batchNo: BATCH_MAT, locationId: LOC_MAT, usedQty: 3, unitName: '个' }],
      remark: `${P} 称重耗料`,
    }, '创建称重工单');
    await api('POST', '/wms_inventory/v54/vas/start', { requestId: rid('weigh-start'), orderNo: created.orderNo });
    const finished = await api('POST', '/wms_inventory/v54/vas/finish',
      { requestId: rid('weigh-finish'), orderNo: created.orderNo }, '完工称重工单');
    // 10 + ceil(3.2-1)=3 × 2 = 16.00
    eq(finished.chargeAmount, '16.00', '首重10 + 续重ceil(2.2)×2 = 16.00');
    eq(finished.txnCount, 1, '耗料写 1 条流水');
    eq(qtyOf(INV_MAT), 89, '耗料后原料 92-3=89');
    eq(txnCount('VAS_MATERIAL_OUT', created.orderNo), 1, 'VAS_MATERIAL_OUT 流水 1 条');
    const detail = await api('GET', `/wms_inventory/v54/vas/detail?orderNo=${created.orderNo}`);
    eq(detail.items.length, 1, '详情带出耗料明细 1 条');
    eq(Number(detail.items[0].usedQty), 3, '耗料明细数量 3');
  });

  await step('F-06 简单加工 PROCESS（工时收费）与取消不动库存', async () => {
    const created = await api('POST', '/wms_inventory/v54/vas/create', {
      requestId: rid('vas-proc'), orderType: 'PROCESS', warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_ISSUE, locationId: LOC_MISC, planQty: 2,
      chargeBasis: 'HOUR', unitPrice: 5, laborHours: 1.5, remark: `${P} 加工`,
    }, '创建加工工单');
    await api('POST', '/wms_inventory/v54/vas/start', { requestId: rid('proc-start'), orderNo: created.orderNo });
    const finished = await api('POST', '/wms_inventory/v54/vas/finish',
      { requestId: rid('proc-finish'), orderNo: created.orderNo }, '完工加工工单');
    eq(finished.chargeAmount, '7.50', '工时收费 1.5×5=7.50');
    eq(finished.txnCount, 0, '无耗料不写库存流水');
    const c = await api('POST', '/wms_inventory/v54/vas/create', {
      requestId: rid('vas-cancel2'), orderType: 'PROCESS', warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_ISSUE, locationId: LOC_MISC, planQty: 1,
      chargeBasis: 'PIECE', unitPrice: 1, remark: `${P} 取消`,
    });
    await api('POST', '/wms_inventory/v54/vas/cancel', { requestId: rid('cancel2'), orderNo: c.orderNo });
    eq(num(`SELECT COUNT(*) FROM wms_vas_charge WHERE work_order_no = '${c.orderNo}'`), 0, '取消不收费');
  });

  await step('F-07 越库 CROSS_DOCK（不落真实库位且有流水）', async () => {
    // 越库不许指定 stagingLocationId
    await fail('POST', '/wms_inventory/v54/crossdock/create', {
      requestId: rid('cd-bad'), taskMode: 'CROSS_DOCK', inboundOrderNo: IN_DOCK_NO,
      outboundOrderNo: OUT_DOCK_NO, warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_DOCK, planQty: 2, stagingLocationId: LOC_STAGE,
    }, 40001, '越库指定集货位被拒', 'stagingLocationId 必须为空');
    // 超上限被拒（上限 min(12,12)=12）
    await fail('POST', '/wms_inventory/v54/crossdock/create', {
      requestId: rid('cd-over'), taskMode: 'CROSS_DOCK', inboundOrderNo: IN_DOCK_NO,
      outboundOrderNo: OUT_DOCK_NO, warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_DOCK, planQty: 13,
    }, 40000, '越库超上限被拒', '越库数量超过');
    const created = await api('POST', '/wms_inventory/v54/crossdock/create', {
      requestId: rid('cd-create'), taskMode: 'CROSS_DOCK', inboundOrderNo: IN_DOCK_NO,
      outboundOrderNo: OUT_DOCK_NO, warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_DOCK, planQty: 10, remark: `${P} 越库`,
    }, '创建越库任务');
    ok(/^CD/.test(created.taskNo), `越库任务号 ${created.taskNo}`);
    eq(created.status, 'CREATED', '越库任务初始 CREATED');
    eq(sqlOne(`SELECT staging_location_id FROM wms_crossdock_task WHERE task_no = '${created.taskNo}'`), 'NULL', '越库任务无集货位');

    const confirmed = await api('POST', '/wms_inventory/v54/crossdock/confirm',
      { requestId: rid('cd-confirm'), taskNo: created.taskNo }, '确认越库任务');
    eq(confirmed.status, 'DONE', '越库任务 DONE');
    eq(confirmed.locationId, '0', '越库使用虚拟通道 location_id=0');
    eq(confirmed.txnCount, 2, '越库写一进一出两条流水');
    eq(txnCount('CROSS_DOCK_IN', created.taskNo), 1, 'CROSS_DOCK_IN 流水 1 条');
    eq(txnCount('CROSS_DOCK_OUT', created.taskNo), 1, 'CROSS_DOCK_OUT 流水 1 条');
    const vInv = sqlObjects(`SELECT qty_on_hand, location_id FROM wms_inventory WHERE batch_no = '${BATCH_DOCK}'`);
    eq(vInv.length, 1, '越库虚拟通道库存行 1 条');
    eq(vInv[0].location_id, '0', '越库未落任何真实库位');
    eq(Number(vInv[0].qty_on_hand), 0, '越库后虚拟库存行归零');
    const tIn = sqlObjects(`SELECT qty_change, qty_after FROM wms_inventory_txn WHERE txn_type = 'CROSS_DOCK_IN' AND ref_order_no = '${created.taskNo}'`)[0];
    const tOut = sqlObjects(`SELECT qty_change, qty_after FROM wms_inventory_txn WHERE txn_type = 'CROSS_DOCK_OUT' AND ref_order_no = '${created.taskNo}'`)[0];
    eq(Number(tIn.qty_after) - Number(tIn.qty_change), 0, 'CROSS_DOCK_IN 前量 0');
    eq(tOut.qty_after, '0.000', 'CROSS_DOCK_OUT 后量 0');
    await fail('POST', '/wms_inventory/v54/crossdock/confirm',
      { requestId: rid('cd-again'), taskNo: created.taskNo }, 40001, '重复确认越库被拒', '仅草拟越库任务可确认');
    // 取消不动库存
    const cancelT = await api('POST', '/wms_inventory/v54/crossdock/create', {
      requestId: rid('cd-cancel'), taskMode: 'CROSS_DOCK', inboundOrderNo: IN_DOCK_NO,
      outboundOrderNo: OUT_DOCK_NO, warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_DOCK, planQty: 1,
    });
    await api('POST', '/wms_inventory/v54/crossdock/cancel', { requestId: rid('cd-cancel2'), taskNo: cancelT.taskNo });
    eq(txnCount('CROSS_DOCK_IN', cancelT.taskNo), 0, '取消越库不写流水');
    const page = await api('POST', '/wms_inventory/v54/crossdock/page', { taskMode: 'CROSS_DOCK' });
    ok(page.total >= 3, '越库任务分页含本轮 3 条');
  });

  await step('F-08 直通 FLOW_THROUGH（短暂落集货位）', async () => {
    await fail('POST', '/wms_inventory/v54/crossdock/create', {
      requestId: rid('ft-bad'), taskMode: 'FLOW_THROUGH', inboundOrderNo: IN_FLOW_NO,
      outboundOrderNo: OUT_FLOW_NO, warehouseId: WH, ownerId: OWNER,
      skuId: SKU_BAG, batchNo: BATCH_FLOW, planQty: 3,
    }, 40000, '直通缺集货位被拒', 'stagingLocationId');
    const created = await api('POST', '/wms_inventory/v54/crossdock/create', {
      requestId: rid('ft-create'), taskMode: 'FLOW_THROUGH', inboundOrderNo: IN_FLOW_NO,
      outboundOrderNo: OUT_FLOW_NO, warehouseId: WH, ownerId: OWNER,
      skuId: SKU_BAG, batchNo: BATCH_FLOW, planQty: 6, stagingLocationId: LOC_STAGE,
    }, '创建直通任务');
    const confirmed = await api('POST', '/wms_inventory/v54/crossdock/confirm',
      { requestId: rid('ft-confirm'), taskNo: created.taskNo }, '确认直通任务');
    eq(confirmed.locationId, String(LOC_STAGE), '直通落真实集货位');
    eq(txnCount('FLOW_THROUGH_IN', created.taskNo), 1, 'FLOW_THROUGH_IN 流水 1 条');
    eq(txnCount('FLOW_THROUGH_OUT', created.taskNo), 1, 'FLOW_THROUGH_OUT 流水 1 条');
    eq(num(`SELECT qty_on_hand FROM wms_inventory WHERE batch_no = '${BATCH_FLOW}'`), 0, '直通后集货位库存归零');
  });

  await step('F-09 寄售 / VMI（owner_type 隔离、独立台账）', async () => {
    const inRes = await api('POST', '/wms_inventory/v54/consignment/in', {
      requestId: rid('cons-in'), warehouseId: WH, ownerId: OWNER, skuId: SKU_TEE,
      batchNo: BATCH_CONS, locationId: LOC_CONS, qty: 7, refOrderNo: `${P}-CS-IN`, remark: `${P} 寄售补入`,
    }, '寄售入库');
    eq(inRes.ownerType, 'CONSIGNMENT', '寄售入库行 owner_type=CONSIGNMENT');
    eq(qtyOf(INV_CONS), 27, '寄售库存 20+7=27');
    const ledgerIn = await api('POST', '/wms_inventory/v54/consignment/page', { ledgerNo: inRes.ledgerNo });
    eq(ledgerIn.total, 1, '寄售入库台账 1 条');
    eq(ledgerIn.records[0].txnType, 'CONSIGN_IN', '台账类型 CONSIGN_IN');
    eq(Number(ledgerIn.records[0].qty), 7, '台账数量 7');
    eq(txnCount('CONSIGN_IN', inRes.ledgerNo), 1, 'CONSIGN_IN 库存流水 1 条');

    const stock = await api('POST', '/wms_inventory/v54/consignment/stock', { ownerId: OWNER });
    eq(stock.total, 2, '寄售库存查询含 2 条寄售行（新增入库累加到既有行）');
    ok(stock.records.every(r => r.ownerType === 'CONSIGNMENT' && Number(r.normalAvailable) === 0), '寄售库存 normalAvailable 恒 0');
    ok(stock.records.every(r => Number(r.consignmentQty) === Number(r.qtyOnHand)), 'consignmentQty 等于在库量');

    // 直连内部 FEFO 候选端点：两 SKU 的候选列表均不含 CONSIGNMENT 行，但含自有行
    for (const sku of [SKU_TEE, SKU_BAG]) {
      const cand = await fefoCandidates(sku);
      ok(Array.isArray(cand) && cand.length > 0, `SKU ${sku} FEFO 候选非空`);
      ok(cand.every(c => String(c.ownerType || 'OWNED') !== 'CONSIGNMENT'
              && String(c.id) !== String(INV_CONS) && String(c.id) !== String(INV_CONS2)),
        `SKU ${sku} FEFO 候选排除寄售行`);
    }
    const candBag = await fefoCandidates(SKU_BAG);
    ok(candBag.some(c => String(c.id) === String(INV_MAT)), 'FEFO 候选包含自有库存行 INV_MAT');

    // 寄售出库
    const outRes = await api('POST', '/wms_inventory/v54/consignment/out', {
      requestId: rid('cons-out'), inventoryId: String(INV_CONS), qty: 5, refOrderNo: `${P}-CS-OUT`,
    }, '寄售出库');
    eq(qtyOf(INV_CONS), 22, '寄售库存 27-5=22');
    eq(txnCount('CONSIGN_OUT', outRes.ledgerNo), 1, 'CONSIGN_OUT 流水 1 条');
    const ledgerOut = await api('POST', '/wms_inventory/v54/consignment/page', { ledgerNo: outRes.ledgerNo });
    eq(ledgerOut.records[0].txnType, 'CONSIGN_OUT', '台账类型 CONSIGN_OUT');
    await fail('POST', '/wms_inventory/v54/consignment/out', {
      requestId: rid('cons-bad'), inventoryId: String(INV_MAT), qty: 1,
    }, 40001, '非寄售行禁止走寄售出库', '仅 owner_type=CONSIGNMENT');
  });

  await step('F-10 生产入出库（独立单类型不污染采购/销售统计）', async () => {
    const P_IN = num(`SELECT COUNT(*) FROM wms_inbound_order WHERE order_type = 'PURCHASE' AND deleted = 0`);
    const S_OUT = num(`SELECT COUNT(*) FROM wms_outbound_order WHERE order_type = 'SALES' AND deleted = 0`);
    const rec = await api('POST', '/wms_inventory/v54/produce/receipt', {
      requestId: rid('prod-in'), warehouseId: WH, ownerId: OWNER, skuId: SKU_TEE,
      batchNo: BATCH_ISSUE, locationId: LOC_MISC, qty: 7, refNo: `${P}-MES-IN`,
    }, '生产成品入库');
    eq(rec.orderType, 'PRODUCE_IN', '生产入库单类型 PRODUCE_IN');
    eq(qtyOf(INV_ISSUE), 37, '生产入库后库存 30+7=37');
    eq(txnCount('PRODUCE_IN', rec.orderNo), 1, 'PRODUCE_IN 流水 1 条');
    eq(num(`SELECT COUNT(*) FROM wms_inbound_order WHERE order_type = 'PURCHASE' AND deleted = 0`), P_IN, 'PURCHASE 统计未增加');
    eq(num(`SELECT COUNT(*) FROM wms_inbound_order_item WHERE order_id = (SELECT id FROM wms_inbound_order WHERE order_no = '${rec.orderNo}')`), 1, '生产入库明细 1 条');

    const iss = await api('POST', '/wms_inventory/v54/produce/issue', {
      requestId: rid('prod-out'), warehouseId: WH, ownerId: OWNER, skuId: SKU_TEE,
      batchNo: BATCH_ISSUE, locationId: LOC_MISC, qty: 4, refNo: `${P}-MES-OUT`,
    }, '生产领料出库');
    eq(iss.orderType, 'PRODUCE_ISSUE', '生产领料单类型 PRODUCE_ISSUE');
    eq(qtyOf(INV_ISSUE), 33, '领料后库存 37-4=33');
    eq(txnCount('PRODUCE_ISSUE', iss.orderNo), 1, 'PRODUCE_ISSUE 流水 1 条');
    eq(num(`SELECT COUNT(*) FROM wms_outbound_order WHERE order_type = 'SALES' AND deleted = 0`), S_OUT, 'SALES 统计未增加');
    eq(num(`SELECT COUNT(*) FROM wms_outbound_order_item WHERE order_id = (SELECT id FROM wms_outbound_order WHERE order_no = '${iss.orderNo}')`), 1, '生产领料明细 1 条');

    const pgIn = await api('POST', '/wms_inventory/v54/produce/page', { orderType: 'PRODUCE_IN', orderNo: rec.orderNo });
    eq(pgIn.total, 1, '生产入库分页命中 1 条');
    const pgOut = await api('POST', '/wms_inventory/v54/produce/page', { orderType: 'PRODUCE_ISSUE', orderNo: iss.orderNo });
    eq(pgOut.total, 1, '生产领料分页命中 1 条');
    const pgAll = await api('POST', '/wms_inventory/v54/produce/page', { orderNo: rec.orderNo });
    eq(pgAll.total, 1, '不指定类型分页命中生产入库单');
  });

  await step('F-11 MES 领退料双幂等（重复推送不重复建单/动库存）', async () => {
    const mesIssue = `${P}-MES-ISSUE`;
    const before = qtyOf(INV_ISSUE);
    const r1 = await api('POST', '/wms_inventory/v54/mes/material', {
      requestId: rid('mes-issue-1'), mesNo: mesIssue, action: 'ISSUE', warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_ISSUE, locationId: LOC_MISC, qty: 3,
    }, 'MES 领料首次推送');
    eq(r1.action, 'ISSUE', 'MES 领料动作 ISSUE');
    eq(r1.orderType, 'PRODUCE_ISSUE', 'MES 领料生成生产领料单');
    eq(r1.replayed, false, '首次推送非重放');
    eq(qtyOf(INV_ISSUE), before - 3, 'MES 领料扣库存 3');

    const r2 = await api('POST', '/wms_inventory/v54/mes/material', {
      requestId: rid('mes-issue-2'), mesNo: mesIssue, action: 'ISSUE', warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_ISSUE, locationId: LOC_MISC, qty: 3,
    }, 'MES 领料重复推送');
    eq(r2.replayed, true, '重复推送返回 replayed=true');
    eq(r2.orderNo, r1.orderNo, '重复推送回原生产单号');
    eq(qtyOf(INV_ISSUE), before - 3, '重复推送不重复扣库存');
    eq(num(`SELECT COUNT(*) FROM wms_mes_material_log WHERE mes_no = '${mesIssue}' AND action = 'ISSUE'`), 1, 'MES 领料日志仅 1 条');

    const mesRet = `${P}-MES-RETURN`;
    const b2 = qtyOf(INV_ISSUE);
    const r3 = await api('POST', '/wms_inventory/v54/mes/material', {
      requestId: rid('mes-ret-1'), mesNo: mesRet, action: 'RETURN', warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_ISSUE, locationId: LOC_MISC, qty: 2,
    }, 'MES 退料首次推送');
    eq(r3.orderType, 'PRODUCE_IN', 'MES 退料生成生产入库单');
    eq(qtyOf(INV_ISSUE), b2 + 2, 'MES 退料加库存 2');
    const r4 = await api('POST', '/wms_inventory/v54/mes/material', {
      requestId: rid('mes-ret-2'), mesNo: mesRet, action: 'RETURN', warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_ISSUE, locationId: LOC_MISC, qty: 2,
    }, 'MES 退料重复推送');
    eq(r4.replayed, true, 'MES 退料重复推送重放');
    eq(qtyOf(INV_ISSUE), b2 + 2, 'MES 退料重复推送不重复加库存');

    const logs = await api('POST', '/wms_inventory/v54/mes/log/page', { mesNo: mesIssue });
    eq(logs.total, 1, 'MES 日志按单号筛选命中 1 条');
    eq(logs.records[0].orderNo, r1.orderNo, 'MES 日志回显生产单号');
    await fail('POST', '/wms_inventory/v54/mes/material', {
      requestId: rid('mes-bad'), action: 'ISSUE', warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_ISSUE, locationId: LOC_MISC, qty: 1,
    }, 40000, 'MES 缺 mesNo 被拒', 'mesNo 必填');
    await fail('POST', '/wms_inventory/v54/mes/material', {
      requestId: rid('mes-bad2'), mesNo: `${P}-BAD`, action: 'PLAN', warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_ISSUE, locationId: LOC_MISC, qty: 1,
    }, 40000, 'MES 禁止排程动作', 'ISSUE / RETURN');
  });

  await step('F-12 越权与状态守卫（仓库/货主 fail-closed）', async () => {
    // owner_a 只授权货主 2001：查 1001 应 403
    await failAs(TOK_OWNER, 'POST', '/wms_inventory/v54/vas/page', { ownerId: OWNER }, 403,
      'owner_a 查货主 1001 被拒', '无权');
    const ownPage = await apiAs(TOK_OWNER, 'POST', '/wms_inventory/v54/vas/page', { pageNum: 1, pageSize: 10 });
    eq(ownPage.total, 0, 'owner_a 列表自动收窄到授权货主（无 V5.4 单据）');

    // operator1 只授权仓库 1001：写 4101 应 40001
    await failAs(TOK_OP, 'POST', '/wms_inventory/v54/vas/create', {
      requestId: rid('wh-bad'), orderType: 'LABEL', warehouseId: 4101, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_ISSUE, locationId: LOC_MISC, planQty: 1,
      labelTemplateCode: 'LBL-X', chargeBasis: 'PIECE', unitPrice: 1,
    }, 40001, 'operator1 写越权仓库 4101 被拒', '无权操作该仓库');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v54/crossdock/page', { warehouseId: 4102 }, 403,
      'operator1 查越权仓库 4102 被拒', '无权访问该仓库');

    // 非法枚举与非法状态跃迁
    await fail('POST', '/wms_inventory/v54/vas/create', {
      requestId: rid('bad-type'), orderType: 'UNKNOWN', warehouseId: WH, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_ISSUE, locationId: LOC_MISC, planQty: 1,
      chargeBasis: 'PIECE', unitPrice: 1,
    }, 40000, '非法工单类型被拒', 'orderType');
    await fail('POST', '/wms_inventory/v54/crossdock/create', {
      requestId: rid('cd-wrong-wh'), taskMode: 'CROSS_DOCK', inboundOrderNo: IN_DOCK_NO,
      outboundOrderNo: OUT_DOCK_NO, warehouseId: 4101, ownerId: OWNER,
      skuId: SKU_TEE, batchNo: BATCH_DOCK, planQty: 1,
    }, 40001, 'operator/admin 越库仓库与单据不符被拒', '同仓');
    await failStatus(TOK_OP, 'POST', '/wms_inventory/v54/vas/detail', {}, 403, 'POST 详情未注册被拒（fail-closed）');
  });

  await step('F-13 收尾清理复核', async () => {
    cleanup();
    const counts = [
      ['wms_vas_work_order', `SELECT COUNT(*) FROM wms_vas_work_order WHERE request_id LIKE '${P}-%' OR ref_order_no LIKE '${P}-%' OR remark LIKE '${P}-%'`],
      ['wms_vas_material', `SELECT COUNT(*) FROM wms_vas_material WHERE work_order_no LIKE '${P}-%'`],
      ['wms_vas_charge', `SELECT COUNT(*) FROM wms_vas_charge WHERE work_order_no LIKE '${P}-%'`],
      ['wms_crossdock_task', `SELECT COUNT(*) FROM wms_crossdock_task WHERE request_id LIKE '${P}-%' OR inbound_order_no LIKE '${P}-%'`],
      ['wms_consignment_ledger', `SELECT COUNT(*) FROM wms_consignment_ledger WHERE ledger_no LIKE '${P}-%' OR ref_order_no LIKE '${P}-%'`],
      ['wms_mes_material_log', `SELECT COUNT(*) FROM wms_mes_material_log WHERE request_id LIKE '${P}-%' OR mes_no LIKE '${P}-%'`],
      ['wms_inbound_order', `SELECT COUNT(*) FROM wms_inbound_order WHERE order_no LIKE '${P}-%'`],
      ['wms_inbound_order_item', `SELECT COUNT(*) FROM wms_inbound_order_item WHERE order_id IN (${ORD_IDS.join(',')})`],
      ['wms_outbound_order', `SELECT COUNT(*) FROM wms_outbound_order WHERE order_no LIKE '${P}-%'`],
      ['wms_outbound_order_item', `SELECT COUNT(*) FROM wms_outbound_order_item WHERE order_id IN (${ORD_IDS.join(',')})`],
      ['wms_inventory', `SELECT COUNT(*) FROM wms_inventory WHERE batch_no LIKE '${P}%' OR id IN (${INV_IDS.join(',')})`],
      ['wms_inventory_txn', `SELECT COUNT(*) FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR id >= ${TXN1} AND id < ${TXN1 + 10}`],
      ['wms_location', `SELECT COUNT(*) FROM wms_location WHERE id IN (${LOC_IDS.join(',')})`],
      ['wms_warehouse.wms_request_log', `SELECT COUNT(*) FROM wms_warehouse.wms_request_log WHERE request_id LIKE '${P}-%'`],
      ['wms_inventory.wms_request_log', `SELECT COUNT(*) FROM wms_inventory.wms_request_log WHERE request_id LIKE '${P}-%'`],
      ['sys_session', `SELECT COUNT(*) FROM sys_session WHERE token LIKE 'v54-${RUN}-%'`],
    ];
    for (const [name, query] of counts) {
      eq(sql(query).trim(), '0', `清理后 ${name} 归零`);
    }
  });

  console.log(`\nV5.4 结果：${checks}/${checks} 断言通过`);
}

mainRun().catch((e) => {
  console.error(`\nV5.4 失败：${e.message}`);
  try { cleanup(); } catch { /* ignore */ }
  process.exit(1);
});
