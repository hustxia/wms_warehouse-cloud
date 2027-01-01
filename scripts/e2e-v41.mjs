#!/usr/bin/env node
/**
 * WMS V4.1 仓间调拨与单据级货主隔离端到端验证（S8）。
 *
 * 与 e2e-cloud / e2e-v40 独立：夹具前缀 `v41-<run>`，自建自清，不触碰 V1.0~V4.0 seed 现场。
 * 夹具：
 *   - 专属调拨库存行（4101/410102，货主 2001，SKU 1，批次 V41-<run>，500）+ 配对 INIT 流水；
 *   - 两张跨货主入库单（2001 / 2002）用于验证 MyBatis 拦截器的单据级隔离；
 *   - 临时货主操作员（只授权 2001，角色带生成式入库单读写权限；新用户名避开 perms 60s 缓存）。
 * 覆盖：F-01 状态机与幂等 / F-02 出库+在途 / F-03 分批入库核销 / F-04 短少差异 / F-05 查询与恒等式 /
 *       F-06 13 张表 owner_id + 回填一致性 + 写链路继承 + 拦截器与 V4.1 端点越权。
 */
import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';

const GATEWAY = process.env.GATEWAY_URL || 'http://127.0.0.1:8100';
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
const INV_DB = process.env.INV_DB || 'wms_inventory';
const INV_TABLES = ['wms_inventory_txn', 'wms_inventory_lock', 'wms_allocation',
  'wms_stocktake_order', 'wms_stocktake_item', 'wms_transfer_order', 'wms_inventory',
  'wms_wh_transfer', 'wms_transit_stock', 'wms_transfer_diff'];
const RUN = randomBytes(3).toString('hex');
const RID = (a) => `v41-${RUN}-${a}`;

const WH_FROM = 4101, WH_TO = 4102;
const LOC_FROM = 410102, LOC_TO = 410201;
const SKU = 1, OWNER_A = 2001, OWNER_B = 2002;
const BATCH = `V41-${RUN}`;
const INV_ID = 41011001, INIT_TXN = 41011001;
const IN_A = 41013001, IN_A_ITEM = 41013011;
const IN_B = 41013002, IN_B_ITEM = 41013021;
const TMP_USER_ID = 941001, TMP_ROLE = 9401;
const TMP_MENU_LIST = 941101, TMP_MENU_EDIT = 941102;
const TMP_USER = `v41_owner_${RUN}`;

let checks = 0, failures = 0, stepName = '';

function assert(cond, msg) {
  checks++;
  if (!cond) { failures++; throw new Error(`[${stepName}] 断言失败：${msg}`); }
}
function eq(actual, expected, msg) {
  const na = Number(actual), ne = Number(expected);
  const pass = !Number.isNaN(na) && !Number.isNaN(ne)
    ? Math.abs(na - ne) < 1e-6 : String(actual) === String(expected);
  assert(pass, `${msg}（期望 ${expected}，实际 ${actual}）`);
}
function ok(cond, msg) { assert(!!cond, msg); }

/** 裸表名补 wms_inventory. 前缀（已带 schema 的不重复加） */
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
    const detail = String(e.stderr || e.message || '').split('\n')
      .filter((l) => l && !l.includes('Using a password')).slice(0, 5).join(' | ');
    throw new Error(`SQL 失败：${detail}\n${String(query).trim().slice(0, 220)}`);
  }
}
function sql(query) { return execMysql(qualifyInv(query)); }
/** 不做前缀替换：information_schema 里带引号的表名不能被改写 */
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

async function raw(method, url, body, headers) {
  const ctrl = new AbortController();
  const t = setTimeout(() => ctrl.abort(), 20000);
  try {
    const res = await fetch(url, {
      method,
      headers: headers || { 'Content-Type': 'application/json', Authorization: `Bearer ${TOKEN}` },
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: ctrl.signal,
    });
    const text = await res.text();
    let json = null;
    try { json = JSON.parse(text); } catch { /* 非 JSON */ }
    return { status: res.status, json, text, headers: res.headers };
  } finally { clearTimeout(t); }
}
async function api(method, path, body, label) {
  const r = await raw(method, GATEWAY + path, body);
  assert(r.status === 200, `${label || path} HTTP ${r.status}：${r.text.slice(0, 160)}`);
  assert(r.json && r.json.code === 200, `${label || path} 业务码非 200：${r.text.slice(0, 160)}`);
  return r.json.data;
}
/** 业务失败断言：HTTP 200 + body.code 指定值 */
async function apiFail(method, path, body, code, label) {
  const r = await raw(method, GATEWAY + path, body);
  assert(r.status === 200, `${label || path} 应 HTTP 200（业务异常契约），实际 ${r.status}：${r.text.slice(0, 160)}`);
  assert(r.json && r.json.code === code,
    `${label || path} 应业务码 ${code}，实际 ${r.json && r.json.code}：${r.text.slice(0, 200)}`);
  return r.json;
}
async function step(name, fn) {
  stepName = name;
  process.stdout.write(`\n[${name}]\n`);
  await fn();
  console.log(`  通过，累计断言 ${checks}`);
}
function issueToken(username, tag) {
  const token = `v41-${RUN}-${tag}`;
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${token}', '${username}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  return token;
}
const headersOf = (tok) => ({ 'Content-Type': 'application/json', Authorization: `Bearer ${tok}` });
const postWith = (tok, path, body) => raw('POST', GATEWAY + path, body, headersOf(tok));
const getWith = (tok, path) => raw('GET', GATEWAY + path, undefined, headersOf(tok));
const asAdmin = async (method, path, body, label) => api(method, path, body, label);

// 会话在 fixture()（含 cleanup）之后签发，避免被夹具清理语句误删
let TOKEN = null, TOK_A = null, TOK_B = null, TOK_TMP = null;
function issueSessions() {
  TOKEN = issueToken('admin', 'admin');
  TOK_A = issueToken('owner_a', 'a');
  TOK_B = issueToken('owner_b', 'b');
  TOK_TMP = issueToken(TMP_USER, 'tmp');
}

// ---------------- 夹具 ----------------

function fixture() {
  cleanup();
  // 0) 调拨仓种子库位幂等兜底：仓库/库区已由 V4.1 迁移落库，但保留 ID 可能被误删或被其它脚本覆写
  //    （曾出现 410201 被改成 1001 仓的 WMS_LO202600001 重复行），先清掉不匹配的占位行再按迁移原值补齐。
  sqlRaw(`DELETE FROM wms_location WHERE
      (id = 410101 AND (warehouse_id <> 4101 OR location_code <> 'V41-N-A01'))
      OR (id = 410102 AND (warehouse_id <> 4101 OR location_code <> 'V41-N-A02'))
      OR (id = 410201 AND (warehouse_id <> 4102 OR location_code <> 'V41-S-B01'))
      OR (id = 410202 AND (warehouse_id <> 4102 OR location_code <> 'V41-S-B02'))`);
  sqlRaw(`INSERT IGNORE INTO wms_location
        (id, warehouse_id, zone_id, location_code, location_type, max_capacity, is_mixed, status,
         created_at, create_time, update_time, create_by, update_by, deleted)
      VALUES
        (410101, 4101, 410101, 'V41-N-A01', 'STORAGE', 1000.000, 0, 1, NOW(), NOW(), NOW(), 1, 1, 0),
        (410102, 4101, 410101, 'V41-N-A02', 'STORAGE', 1000.000, 0, 1, NOW(), NOW(), NOW(), 1, 1, 0),
        (410201, 4102, 410201, 'V41-S-B01', 'STORAGE', 1000.000, 0, 1, NOW(), NOW(), NOW(), 1, 1, 0),
        (410202, 4102, 410201, 'V41-S-B02', 'STORAGE', 1000.000, 0, 1, NOW(), NOW(), NOW(), 1, 1, 0)`);
  // 1) 专属调拨库存：4101/410102，货主 2001，批次 V41-<run>，期初 500 + 配对流水
  sql(`INSERT INTO wms_inventory
        (id, warehouse_id, owner_id, sku_id, location_id, batch_no, production_date, expiry_date,
         qty_on_hand, qty_allocated, qty_locked, version, updated_at, create_time, update_time, create_by, update_by, deleted)
       VALUES (${INV_ID}, ${WH_FROM}, ${OWNER_A}, ${SKU}, ${LOC_FROM}, '${BATCH}', '2026-06-01', '2027-06-01',
         500, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0)`);
  sql(`INSERT INTO wms_inventory_txn
        (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
         qty_change, qty_before, qty_after, ref_order_no, operator_id, remark,
         created_at, create_time, update_time, create_by, update_by, deleted)
       VALUES (${INIT_TXN}, 'TXN-V41-${RUN}-INIT', 'INIT', ${WH_FROM}, ${OWNER_A}, ${SKU}, ${LOC_FROM}, '${BATCH}',
         500, 0, 500, 'V41-${RUN}-INIT', 1, 'V4.1 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0)`);
  // 2) 两张跨货主入库单（F-06 拦截器隔离夹具；明细 owner_id 直接给上，验证回填口径之外的新写）
  sqlRaw(`INSERT INTO wms_inbound_order
        (id, order_no, order_type, warehouse_id, owner_id, status, created_at, create_time)
        VALUES (${IN_A}, 'V41IN-${RUN}-A', 'PURCHASE', ${WH_FROM}, ${OWNER_A}, 'CREATED', NOW(), NOW()),
               (${IN_B}, 'V41IN-${RUN}-B', 'PURCHASE', ${WH_FROM}, ${OWNER_B}, 'CREATED', NOW(), NOW())`);
  sqlRaw(`INSERT INTO wms_inbound_order_item
        (id, order_id, line_no, sku_id, batch_no, expected_qty, received_qty, putaway_qty, location_id, status, owner_id, create_time)
        VALUES (${IN_A_ITEM}, ${IN_A}, 1, ${SKU}, '${BATCH}-IN', 10, 0, 0, ${LOC_FROM}, 'PENDING', ${OWNER_A}, NOW()),
               (${IN_B_ITEM}, ${IN_B}, 1, ${SKU}, '${BATCH}-IN', 5, 0, 0, ${LOC_FROM}, 'PENDING', ${OWNER_B}, NOW())`);
  // 3) 临时货主操作员：只授权货主 2001，角色含生成式入库单读写权限点（fresh 用户名避开 perms 缓存）
  sqlRaw(`INSERT INTO sys_role (id, role_name, role_key, remark) VALUES
          (${TMP_ROLE}, 'V4.1 e2e 货主操作员', 'v41_owner_ops_${RUN}', 'e2e 自建自清')`);
  sqlRaw(`INSERT INTO sys_menu (id, parent_id, name, path, component, perms, type, sort, status, deleted) VALUES
          (${TMP_MENU_LIST}, 0, 'V4.1 e2e 入库单查询', '', '', 'wms_warehouse_wms_inbound_order:list', 2, 901, 1, 0),
          (${TMP_MENU_EDIT}, 0, 'V4.1 e2e 入库单编辑', '', '', 'wms_warehouse_wms_inbound_order:edit', 2, 902, 1, 0)`);
  sqlRaw(`INSERT INTO sys_role_menu (role_id, menu_id) VALUES
          (${TMP_ROLE}, ${TMP_MENU_LIST}), (${TMP_ROLE}, ${TMP_MENU_EDIT})`);
  sqlRaw(`INSERT INTO sys_user (id, username, password, password_algo, nickname, create_time)
          VALUES (${TMP_USER_ID}, '${TMP_USER}', 'e2e-not-a-real-hash', 'bcrypt', 'V4.1 e2e', NOW())`);
  sqlRaw(`INSERT INTO sys_user_role (user_id, role_id) VALUES (${TMP_USER_ID}, ${TMP_ROLE})`);
  sqlRaw(`INSERT INTO sys_user_owner (user_id, owner_id, create_by) VALUES (${TMP_USER_ID}, ${OWNER_A}, 'e2e')`);
}

function cleanup() {
  // 会话与幂等键
  sqlRaw(`DELETE FROM sys_session WHERE token LIKE 'v41-${RUN}-%'`);
  sqlRaw(`DELETE FROM wms_request_log WHERE request_id LIKE 'v41-${RUN}-%'`);
  // 调拨三表 → 流水 → 库存（先子后主，batch 前缀覆盖 create 的 AUTO 夹具）
  sqlRaw(`DELETE FROM ${INV_DB}.wms_transfer_diff WHERE batch_no LIKE '${BATCH}%'`);
  sqlRaw(`DELETE FROM ${INV_DB}.wms_transit_stock WHERE batch_no LIKE '${BATCH}%'`);
  sqlRaw(`DELETE FROM ${INV_DB}.wms_wh_transfer WHERE batch_no LIKE '${BATCH}%'`);
  sqlRaw(`DELETE FROM ${INV_DB}.wms_inventory_txn WHERE batch_no LIKE '${BATCH}%'`);
  sqlRaw(`DELETE FROM ${INV_DB}.wms_inventory WHERE batch_no LIKE '${BATCH}%'`);
  // 入库单夹具（收货/上架产物一并清）
  sqlRaw(`DELETE FROM wms_receipt_record WHERE order_id IN (${IN_A}, ${IN_B})`);
  sqlRaw(`DELETE FROM wms_putaway_task WHERE order_id IN (${IN_A}, ${IN_B})`);
  sqlRaw(`DELETE FROM wms_inbound_order_item WHERE order_id IN (${IN_A}, ${IN_B})`);
  sqlRaw(`DELETE FROM wms_inbound_order WHERE id IN (${IN_A}, ${IN_B})`);
  sqlRaw(`DELETE FROM wms_outbox_message WHERE biz_key LIKE '%V41IN-${RUN}%'`);
  // 临时角色/用户/菜单
  sqlRaw(`DELETE FROM sys_user_owner WHERE user_id = ${TMP_USER_ID}`);
  sqlRaw(`DELETE FROM sys_user_role WHERE user_id = ${TMP_USER_ID}`);
  sqlRaw(`DELETE FROM sys_user WHERE id = ${TMP_USER_ID}`);
  sqlRaw(`DELETE FROM sys_role_menu WHERE role_id = ${TMP_ROLE}`);
  sqlRaw(`DELETE FROM sys_menu WHERE id IN (${TMP_MENU_LIST}, ${TMP_MENU_EDIT})`);
  sqlRaw(`DELETE FROM sys_role WHERE id = ${TMP_ROLE}`);
}

// ---------------- 业务小工具 ----------------

function invOf(ownerId, warehouseId, locationId, batch) {
  return sqlObjects(`SELECT id, qty_on_hand, qty_allocated, qty_locked FROM wms_inventory
    WHERE owner_id = ${ownerId} AND warehouse_id = ${warehouseId} AND location_id = ${locationId}
      AND batch_no = '${batch}' AND deleted = 0`)[0] || null;
}
function transitOf(transferId) {
  return sqlObjects(`SELECT out_qty, received_qty, diff_qty, in_transit_qty, status FROM wms_transit_stock
    WHERE transfer_id = ${transferId} AND deleted = 0`)[0] || null;
}
function transferStatus(id) {
  return sqlOne(`SELECT status FROM wms_wh_transfer WHERE id = ${id} AND deleted = 0`);
}
async function createTransfer(body, tok) {
  const r = await postWith(tok || TOKEN, '/wms_inventory/v41/transfer/create', body);
  assert(r.status === 200 && r.json && r.json.code === 200,
    `创建调拨单失败：${r.text.slice(0, 200)}`);
  return r.json.data;
}
function createBody(extra) {
  return {
    fromWarehouseId: WH_FROM, toWarehouseId: WH_TO,
    fromLocationId: LOC_FROM, toLocationId: LOC_TO,
    skuId: SKU, batchNo: BATCH, planQty: 100, carrier: 'e2e 承运',
    applyReason: `V4.1 e2e ${RUN}`, ...extra,
  };
}

// ---------------- 用例 ----------------

async function main() {
  console.log(`WMS V4.1 e2e (${RUN}) 目标：仓间调拨三段 / 在途核销 / 短少差异 / 13 张表单据级货主隔离`);

  await step('夹具：调拨库存行 + 跨货主入库单 + 临时货主操作员', async () => {
    fixture();
    issueSessions();
    eq(Number(invOf(OWNER_A, WH_FROM, LOC_FROM, BATCH).qty_on_hand), 500, '调拨源库存期初 500');
    eq(sqlRawOne(`SELECT COUNT(*) FROM wms_inbound_order WHERE id IN (${IN_A}, ${IN_B})`), 2, '两张跨货主入库单就绪');
    eq(sqlRawOne(`SELECT owner_id FROM sys_user_owner WHERE user_id = ${TMP_USER_ID}`), OWNER_A, '临时用户只授权货主 2001');
  });

  let t1 = null, t2 = null, t3 = null, t4 = null;

  await step('F-01 创建调拨单：同仓拒绝 / ownerId 必填 / requestId 幂等回放', async () => {
    await apiFail('POST', '/wms_inventory/v41/transfer/create',
      createBody({ fromWarehouseId: WH_TO }), 40001, '调出仓=调入仓');
    await apiFail('POST', '/wms_inventory/v41/transfer/create',
      { fromWarehouseId: WH_FROM, toWarehouseId: WH_TO, fromLocationId: LOC_FROM, toLocationId: LOC_TO, skuId: SKU, planQty: 1 },
      40001, '超管缺省 ownerId');
    await apiFail('POST', '/wms_inventory/v41/transfer/create',
      createBody({ fromLocationId: LOC_TO }), 40001, '调出库位不属于调出仓');
    await apiFail('POST', '/wms_inventory/v41/transfer/create',
      createBody({ planQty: 0 }), 40001, 'planQty 必须大于 0');

    const rid = RID('create-t1');
    t1 = await createTransfer(createBody({ ownerId: OWNER_A, requestId: rid }));
    eq(t1.status, 'CREATED', '新建应为 CREATED');
    eq(t1.ownerId, String(OWNER_A), '货主应为 2001');
    ok(/^WT\d{17}\d{3}$/.test(String(t1.transferNo)), `调拨单号格式 WT+时间戳+3位，实际 ${t1.transferNo}`);
    eq(sqlOne(`SELECT COUNT(*) FROM wms_wh_transfer WHERE request_id = '${rid}'`), 1, '幂等键落库 1 行');

    const replay = await createTransfer(createBody({ ownerId: OWNER_A, requestId: rid }));
    eq(replay.transferNo, t1.transferNo, '同 requestId 回放同一单号');
    eq(replay.replayed === true ? 1 : 0, 1, '回放应标记 replayed=true');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_wh_transfer WHERE request_id = '${rid}'`), 1, '回放不新增行');
  });

  await step('F-01 状态机：CREATED 不能出库 / APPROVED 可取消 / 重复动作被拒', async () => {
    await apiFail('POST', '/wms_inventory/v41/transfer/out', { id: t1.id }, 40001, 'CREATED 直接出库');
    t4 = await createTransfer(createBody({ ownerId: OWNER_A }));
    const c = await api('POST', '/wms_inventory/v41/transfer/cancel', { id: t4.id, reason: 'e2e 取消' }, '取消 CREATED');
    eq(c.status, 'CANCELLED', '取消后状态');
    eq(c.closeReason, 'e2e 取消', '取消原因回写');
    await apiFail('POST', '/wms_inventory/v41/transfer/cancel', { id: t4.id }, 40001, '重复取消');
    await apiFail('POST', '/wms_inventory/v41/transfer/receive', { id: t4.id, qty: 1 }, 40001, '已取消不允许入库');
    await apiFail('POST', '/wms_inventory/v41/transfer/shortage', { id: t4.id }, 40001, '已取消不允许短少确认');
    await apiFail('POST', '/wms_inventory/v41/transfer/resolve', { id: t4.id, resolution: 'x' }, 40001, '已取消不允许差异处理');
    await apiFail('POST', '/wms_inventory/v41/transfer/approve', { id: 99999999 }, 40400, '不存在的调拨单');

    const a = await api('POST', '/wms_inventory/v41/transfer/approve', { id: t1.id, requestId: RID('approve-t1') }, '审核');
    eq(a.status, 'APPROVED', '审核后状态');
    await apiFail('POST', '/wms_inventory/v41/transfer/approve', { id: t1.id }, 40001, '重复审核');
  });

  await step('F-02 调拨出库：扣减库存 + WH_TRANSFER_OUT 流水 + 在途挂账', async () => {
    const before = Number(invOf(OWNER_A, WH_FROM, LOC_FROM, BATCH).qty_on_hand);
    const d = await api('POST', '/wms_inventory/v41/transfer/out', { id: t1.id, requestId: RID('out-t1') }, '调拨出库');
    eq(d.status, 'IN_TRANSIT', '出库后状态 IN_TRANSIT');
    eq(d.outQty, 100, '出库量 = plan_qty');
    eq(Number(invOf(OWNER_A, WH_FROM, LOC_FROM, BATCH).qty_on_hand), before - 100, '调出库位在库量精确 -100');
    const txn = sqlObjects(`SELECT txn_type, qty_change, qty_before, qty_after FROM wms_inventory_txn
      WHERE ref_order_no = '${t1.transferNo}' AND txn_type = 'WH_TRANSFER_OUT'`);
    eq(txn.length, 1, 'WH_TRANSFER_OUT 流水 1 条');
    eq(txn[0].qty_change, -100, '流水变动 -100');
    eq(Number(txn[0].qty_after), before - 100, '流水 qty_after = 原在库 - out_qty');
    const tr = transitOf(t1.id);
    ok(tr, '在途台账应写入');
    eq(tr.out_qty, 100, '在途 out_qty');
    eq(tr.in_transit_qty, 100, '在途余量 = out_qty');
    eq(tr.status, 'IN_TRANSIT', '在途台账状态');
    eq(Number(invOf(OWNER_A, WH_TO, LOC_TO, BATCH) ? invOf(OWNER_A, WH_TO, LOC_TO, BATCH).qty_on_hand : 0), 0,
      '在途期间调入仓不产生库存行');
    // 幂等回放
    const replay = await api('POST', '/wms_inventory/v41/transfer/out', { id: t1.id, requestId: RID('out-t1') }, '出库回放');
    eq(replay.replayed === true ? 1 : 0, 1, '同 requestId 出库回放');
    eq(Number(invOf(OWNER_A, WH_FROM, LOC_FROM, BATCH).qty_on_hand), before - 100, '回放不重复扣减');
  });

  await step('F-02 可用量不足：出库拒绝且库存与流水不变', async () => {
    t3 = await createTransfer(createBody({ ownerId: OWNER_A, planQty: 999 }));
    await api('POST', '/wms_inventory/v41/transfer/approve', { id: t3.id }, '审核 T3');
    const inv = invOf(OWNER_A, WH_FROM, LOC_FROM, BATCH);
    const txnCnt = Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${t3.transferNo}'`));
    await apiFail('POST', '/wms_inventory/v41/transfer/out', { id: t3.id }, 40001, '可用量不足');
    eq(Number(invOf(OWNER_A, WH_FROM, LOC_FROM, BATCH).qty_on_hand), Number(inv.qty_on_hand), '库存不变');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${t3.transferNo}'`), txnCnt, '流水不新增');
    eq(transferStatus(t3.id), 'APPROVED', '状态仍为 APPROVED');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_transit_stock WHERE transfer_id = ${t3.id}`), 0, '不产生在途台账');
  });

  await step('F-03 分批入库：60 + 40 核销在途、超收拒绝', async () => {
    const r1 = await api('POST', '/wms_inventory/v41/transfer/receive', { id: t1.id, qty: 60, requestId: RID('recv-t1-a') }, '入库 60');
    eq(r1.status, 'IN_TRANSIT', '未收完仍为 IN_TRANSIT');
    eq(r1.inTransitQty, 40, '在途余量 40');
    eq(Number(invOf(OWNER_A, WH_TO, LOC_TO, BATCH).qty_on_hand), 60, '调入仓库存 60');
    let tr = transitOf(t1.id);
    eq(tr.received_qty, 60, '在途台账 received_qty');
    eq(tr.in_transit_qty, 40, '在途台账余量');
    eq(tr.status, 'IN_TRANSIT', '在途台账未结清');
    await apiFail('POST', '/wms_inventory/v41/transfer/receive', { id: t1.id, qty: 41 }, 40001, '超收拒绝');

    const r2 = await api('POST', '/wms_inventory/v41/transfer/receive', { id: t1.id, qty: 40, requestId: RID('recv-t1-b') }, '入库 40');
    eq(r2.status, 'RECEIVED', '收完状态 RECEIVED');
    eq(r2.transitStatus, 'SETTLED', '在途台账 SETTLED');
    eq(r2.inTransitQty, 0, '在途余量 0');
    eq(Number(invOf(OWNER_A, WH_TO, LOC_TO, BATCH).qty_on_hand), 100, '调入仓累计 100');
    tr = transitOf(t1.id);
    eq(tr.received_qty, 100, '在途 received_qty = out_qty');
    eq(tr.status, 'SETTLED', '在途台账结清');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${t1.transferNo}' AND txn_type = 'WH_TRANSFER_IN'`),
      2, '两批各 1 条 WH_TRANSFER_IN 流水');
    await apiFail('POST', '/wms_inventory/v41/transfer/receive', { id: t1.id, qty: 1 }, 40001, '已收完再入库');
  });

  await step('F-04 短少与差异：生成差异单 → 处理 → 关闭', async () => {
    t2 = await createTransfer(createBody({ ownerId: OWNER_A }));
    await api('POST', '/wms_inventory/v41/transfer/approve', { id: t2.id }, '审核 T2');
    await api('POST', '/wms_inventory/v41/transfer/out', { id: t2.id }, '出库 T2');
    const toLocBefore = Number(invOf(OWNER_A, WH_TO, LOC_TO, BATCH).qty_on_hand);
    await apiFail('POST', '/wms_inventory/v41/transfer/receive', { id: t2.id, qty: 101 }, 40001, '超收 101 拒绝');
    eq(Number(invOf(OWNER_A, WH_TO, LOC_TO, BATCH).qty_on_hand), toLocBefore, '超收拒绝后库存不变');
    const r = await api('POST', '/wms_inventory/v41/transfer/receive', { id: t2.id, qty: 90 }, '入库 90');
    eq(r.inTransitQty, 10, '剩余在途 10');

    const s = await api('POST', '/wms_inventory/v41/transfer/shortage',
      { id: t2.id, responsible: 'CARRIER', resolution: '运输途中破损', requestId: RID('short-t2') }, '短少确认');
    eq(s.status, 'DIFF_PENDING', '短少后状态 DIFF_PENDING');
    eq(s.diffQty, 10, '差异数量 = 剩余在途');
    ok(s.diffNo, '差异单号应返回');
    const diffs = sqlObjects(`SELECT diff_qty, status, responsible FROM wms_transfer_diff WHERE transfer_id = ${t2.id} AND deleted = 0`);
    eq(diffs.length, 1, '差异单 1 张');
    eq(diffs[0].diff_qty, 10, '差异单数量');
    eq(diffs[0].status, 'PENDING', '差异单初始 PENDING');
    const tr = transitOf(t2.id);
    eq(tr.in_transit_qty, 0, '在途余量清零');
    eq(tr.diff_qty, 10, '在途台账 diff_qty = 短少量');
    eq(tr.status, 'SETTLED', '在途台账 SETTLED');
    await apiFail('POST', '/wms_inventory/v41/transfer/shortage', { id: t2.id }, 40001, '重复短少确认');
    await apiFail('POST', '/wms_inventory/v41/transfer/resolve', { id: t2.id }, 40001, '缺处理说明');

    const res = await api('POST', '/wms_inventory/v41/transfer/resolve',
      { id: t2.id, responsible: 'CARRIER', resolution: '承运商照价赔付', requestId: RID('resolve-t2') }, '差异处理');
    eq(res.status, 'CLOSED', '处理完调拨单 CLOSED');
    eq(res.diffStatus, 'RESOLVED', '差异单 RESOLVED');
    eq(sqlOne(`SELECT status FROM wms_transfer_diff WHERE transfer_id = ${t2.id} AND deleted = 0`), 'RESOLVED', '差异单落库 RESOLVED');
    eq(sqlOne(`SELECT responsible FROM wms_transfer_diff WHERE transfer_id = ${t2.id} AND deleted = 0`), 'CARRIER', '责任方落库');
    await apiFail('POST', '/wms_inventory/v41/transfer/resolve', { id: t2.id, resolution: 'x' }, 40001, '重复处理差异');
  });

  await step('F-05 查询：分页/筛选/详情/在途/差异/汇总 与在途恒等式', async () => {
    const pg = await api('POST', '/wms_inventory/v41/transfer/page',
      { pageNum: 1, pageSize: 200, ownerId: OWNER_A }, '调拨单分页');
    const byId = new Map(pg.records.map((r) => [String(r.id), r]));
    ok(byId.has(String(t1.id)), '分页应含 T1');
    eq(byId.get(String(t1.id)).status, 'RECEIVED', 'T1 = RECEIVED');
    eq(byId.get(String(t2.id)).status, 'CLOSED', 'T2 = CLOSED');
    eq(byId.get(String(t3.id)).status, 'APPROVED', 'T3 = APPROVED');
    eq(byId.get(String(t4.id)).status, 'CANCELLED', 'T4 = CANCELLED');
    ok(String(byId.get(String(t1.id)).fromWarehouseName || '').length > 0, '列表应带调出仓名称');
    ok(pg.records.every((r) => r.ownerId === String(OWNER_A)), '分页只含货主 2001');

    const cancelled = await api('POST', '/wms_inventory/v41/transfer/page',
      { pageNum: 1, pageSize: 200, ownerId: OWNER_A, status: 'CANCELLED' }, '按状态筛选');
    ok(cancelled.records.every((r) => r.status === 'CANCELLED'), '状态筛选生效');
    ok(cancelled.records.some((r) => String(r.id) === String(t4.id)), '筛选结果含已取消单');
    const byNo = await api('POST', '/wms_inventory/v41/transfer/page',
      { pageNum: 1, pageSize: 20, transferNo: t1.transferNo }, '按单号筛选');
    eq(byNo.records.length, 1, '单号模糊查询命中 1 条');

    const d1 = await api('GET', `/wms_inventory/v41/transfer/${t1.id}`, undefined, '调拨单详情');
    ok(d1.transit, '详情应含在途台账');
    eq(d1.transit.inTransitQty, 0, 'T1 在途已结清');
    eq(d1.transit.status, 'SETTLED', 'T1 在途台账 SETTLED');
    eq(d1.diff === null ? 1 : 0, 1, 'T1 无差异单');
    const d2 = await api('GET', `/wms_inventory/v41/transfer/${t2.id}`, undefined, '短少单详情');
    ok(d2.diff, 'T2 详情应含差异单');
    eq(d2.diff.diffQty, 10, 'T2 差异数量');
    eq(d2.diff.status, 'RESOLVED', 'T2 差异单已处理');

    const settled = await api('POST', '/wms_inventory/v41/transit/page',
      { pageNum: 1, pageSize: 200, ownerId: OWNER_A, onlyInTransit: false }, '在途分页（含结清）');
    const transitIds = settled.records.map((r) => String(r.transferId));
    ok(transitIds.includes(String(t1.id)) && transitIds.includes(String(t2.id)), '在途台账应含 T1/T2');
    ok(settled.records.filter((r) => transitIds.includes(String(r.transferId)) && String(r.ownerId) === String(OWNER_A))
      .every((r) => Number(r.inTransitQty) >= 0), '在途数量非负');
    const live = await api('POST', '/wms_inventory/v41/transit/page',
      { pageNum: 1, pageSize: 200, ownerId: OWNER_A }, '在途分页（默认只看在途）');
    ok(live.records.every((r) => Number(r.inTransitQty) > 0), '默认只返回在途余量 > 0 的行');
    ok(!live.records.some((r) => transitIds.includes(String(r.transferId))), '本夹具已全部结清，不应出现在在途列表');

    const diffs = await api('POST', '/wms_inventory/v41/diff/page',
      { pageNum: 1, pageSize: 200, ownerId: OWNER_A, status: 'RESOLVED' }, '差异单分页');
    const ourDiff = diffs.records.find((r) => String(r.transferId) === String(t2.id));
    ok(ourDiff, '差异分页应含 T2 的差异单');
    eq(ourDiff.diffQty, 10, '差异分页数量');
    eq(ourDiff.status, 'RESOLVED', '差异分页状态');

    const summary = await api('GET', `/wms_inventory/v41/transit/summary?ownerId=${OWNER_A}`, undefined, '在途汇总');
    ok(Array.isArray(summary.rows), '汇总应返回 rows');
    ok(summary.rows.every((r) => String(r.ownerId) === String(OWNER_A)), '汇总只含货主 2001');
    ok(!summary.rows.some((r) => String(r.fromWarehouseId) === String(WH_FROM) && String(r.toWarehouseId) === String(WH_TO)
      && Number(r.inTransitQty) > 0 && r.transferCount >= 0), '本夹具已结清，汇总不应再有在途量');

    const meta = await api('GET', '/wms_inventory/v41/meta', undefined, '表单下拉');
    ok(meta.warehouses.some((w) => String(w.id) === String(WH_FROM)), '下拉应含调出仓 4101');
    ok(meta.locations.some((l) => String(l.id) === String(LOC_TO)), '下拉应含调入库位 410201');

    eq(sqlOne(`SELECT COUNT(*) FROM wms_transit_stock WHERE in_transit_qty <> out_qty - received_qty - diff_qty`),
      0, '在途恒等式 in_transit_qty = out_qty - received_qty - diff_qty 全部成立');
  });

  await step('F-06 13 张表补列 + 历史回填一致性', async () => {
    const master = ['wms_inbound_order', 'wms_inbound_order_item', 'wms_receipt_record', 'wms_putaway_task',
      'wms_outbound_order', 'wms_outbound_order_item', 'wms_pick_task', 'wms_package', 'wms_shipment',
      'wms_inventory_adjust'];
    const inv = ['wms_transfer_order', 'wms_allocation', 'wms_inventory_lock'];
    const inList = (arr) => arr.map((t) => `'${t}'`).join(', ');
    const cols = sqlRawOne(`SELECT COUNT(*) FROM information_schema.COLUMNS
      WHERE COLUMN_NAME = 'owner_id'
        AND ((TABLE_SCHEMA = '${DB_NAME}' AND TABLE_NAME IN (${inList(master)}))
          OR (TABLE_SCHEMA = '${INV_DB}' AND TABLE_NAME IN (${inList(inv)})))`);
    eq(cols, master.length + inv.length, '13 张单据/库存表 owner_id 列齐全');

    const pairs = [
      ['wms_inbound_order_item', 'order_id', 'wms_inbound_order'],
      ['wms_receipt_record', 'order_id', 'wms_inbound_order'],
      ['wms_putaway_task', 'order_id', 'wms_inbound_order'],
      ['wms_outbound_order_item', 'order_id', 'wms_outbound_order'],
      ['wms_pick_task', 'order_id', 'wms_outbound_order'],
      ['wms_package', 'order_id', 'wms_outbound_order'],
      ['wms_shipment', 'order_id', 'wms_outbound_order'],
    ];
    let mismatch = 0;
    for (const [child, fk, parent] of pairs) {
      mismatch += Number(sqlRawOne(`SELECT COUNT(*) FROM ${child} c JOIN ${parent} p ON p.id = c.${fk}
        WHERE c.owner_id IS NOT NULL AND p.owner_id IS NOT NULL AND c.owner_id <> p.owner_id`));
    }
    eq(mismatch, 0, '7 张子单据 owner_id 与主单不一致行数 = 0');
    const invMismatch = Number(sqlRawOne(`SELECT COUNT(*) FROM ${INV_DB}.wms_allocation a
        JOIN ${INV_DB}.wms_inventory i ON i.id = a.inventory_id
        WHERE a.owner_id IS NOT NULL AND i.owner_id IS NOT NULL AND a.owner_id <> i.owner_id`))
      + Number(sqlRawOne(`SELECT COUNT(*) FROM ${INV_DB}.wms_inventory_lock l
        JOIN ${INV_DB}.wms_inventory i ON i.id = l.inventory_id
        WHERE l.owner_id IS NOT NULL AND i.owner_id IS NOT NULL AND l.owner_id <> i.owner_id`));
    eq(invMismatch, 0, '分配/锁定单 owner_id 与库存不一致行数 = 0');
  });

  await step('F-06 写链路继承：收货记录 / 上架任务带出主单货主', async () => {
    const rec = await asAdmin('POST', `/wms_inbound_order/${IN_A}/receive`,
      { requestId: RID('in-receive'), items: [{ itemId: IN_A_ITEM, receivedQty: 10 }] }, '入库收货');
    eq(rec.status, 'RECEIVED', '入库单收货后 RECEIVED');
    const receipts = sqlObjects(`SELECT owner_id FROM wms_receipt_record WHERE order_id = ${IN_A}`);
    eq(receipts.length, 1, '收货记录 1 条');
    eq(receipts[0].owner_id, OWNER_A, '收货记录继承主单货主 2001');

    const put = await asAdmin('POST', `/wms_inbound_order/${IN_A}/putaway`,
      { requestId: RID('in-putaway'), items: [{ itemId: IN_A_ITEM, locationId: LOC_FROM, putawayQty: 10 }] }, '入库上架');
    eq(put.inventorySync === true ? 1 : 0, 1, '上架应同步确认库存');
    const tasks = sqlObjects(`SELECT owner_id, status FROM wms_putaway_task WHERE order_id = ${IN_A}`);
    ok(tasks.length >= 1, '上架任务应落库');
    ok(tasks.every((t) => t.owner_id === String(OWNER_A)), '上架任务全部继承主单货主 2001');
    eq(Number(invOf(OWNER_A, WH_FROM, LOC_FROM, `${BATCH}-IN`).qty_on_hand), 10, '上架后货主 2001 库存 +10');
  });

  await step('F-06 拦截器隔离：货主 B 读不到 A 的单据、改不动、V1 列表自动收窄', async () => {
    // 临时用户（只授权 2001）走生成式 CRUD：列表被拦截器改写
    const page = await postWith(TOK_TMP, '/wms_inbound_order/page', { pageNum: 1, pageSize: 50 });
    assert(page.status === 200 && page.json && page.json.code === 200,
      `临时货主用户分页应放行（有权限点）：${page.text.slice(0, 200)}`);
    const recs = page.json.data.records || [];
    ok(recs.length >= 1, '应能看到自己货主的入库单');
    ok(recs.every((r) => String(r.ownerId) === String(OWNER_A)), '列表只含货主 2001');
    ok(!recs.some((r) => String(r.id) === String(IN_B)), '看不到货主 2002 的入库单');

    const adminPage = await asAdmin('POST', '/wms_inbound_order/page', { pageNum: 1, pageSize: 200 }, '超管分页');
    ok(adminPage.records.some((r) => String(r.id) === String(IN_B)), '超管应能看到货主 2002 的单（证明数据存在）');

    const crossGet = await getWith(TOK_TMP, `/wms_inbound_order/${IN_B}`);
    const crossBody = crossGet.json || {};
    ok(crossGet.status !== 200 || crossBody.code !== 200 || String(crossBody.data && crossBody.data.id) !== String(IN_B),
      `越权按 id 读取不应返回他人单据：${crossGet.text.slice(0, 160)}`);

    const beforeB = sqlRawOne(`SELECT order_no FROM wms_inbound_order WHERE id = ${IN_B}`);
    const put = await raw('PUT', `${GATEWAY}/wms_inbound_order`,
      { id: IN_B, orderNo: 'HACKED-BY-OWNER-A', remark: 'hacked' }, headersOf(TOK_TMP));
    ok(put.status === 200 && put.json && (put.json.code !== 200 || put.json.data === false || put.json.data === 0
      || put.json.data === null), `越权修改应被拒或 0 行：${put.text.slice(0, 160)}`);
    eq(sqlRawOne(`SELECT order_no FROM wms_inbound_order WHERE id = ${IN_B}`), beforeB, '他人单据内容未被改写');
    eq(sqlRawOne(`SELECT owner_id FROM wms_inbound_order WHERE id = ${IN_B}`), OWNER_B, '他人单据货主未被过户');
  });

  await step('F-06 V4.1 端点越权：货主 B 读 403 / 写 40001 且数据不变', async () => {
    const d = await getWith(TOK_B, `/wms_inventory/v41/transfer/${t1.id}`);
    eq(d.json && d.json.code, 403, '货主 B 读货主 A 调拨单应 403');
    const bPage = await postWith(TOK_B, '/wms_inventory/v41/transfer/page', { pageNum: 1, pageSize: 200 });
    eq(bPage.json && bPage.json.code, 200, '货主 B 调拨分页放行');
    ok((bPage.json.data.records || []).every((r) => r.ownerId === String(OWNER_B)), '货主 B 只看到自己的调拨单');
    ok(!(bPage.json.data.records || []).some((r) => String(r.id) === String(t1.id)), '货主 B 看不到货主 A 的调拨单');
    const bSum = await getWith(TOK_B, '/wms_inventory/v41/transit/summary');
    eq(bSum.json && bSum.json.code, 200, '货主 B 在途汇总放行');
    eq(bSum.json.data.totalInTransit, '0', '货主 B 无在途');

    const invBefore = Number(invOf(OWNER_A, WH_FROM, LOC_FROM, BATCH).qty_on_hand);
    const out = await postWith(TOK_B, '/wms_inventory/v41/transfer/out', { id: t3.id });
    eq(out.json && out.json.code, 40001, '货主 B 对货主 A 调拨单出库应 40001');
    eq(transferStatus(t3.id), 'APPROVED', '越权出库后状态不变');
    eq(Number(invOf(OWNER_A, WH_FROM, LOC_FROM, BATCH).qty_on_hand), invBefore, '越权出库后库存不变');
    const crossCreate = await postWith(TOK_B, '/wms_inventory/v41/transfer/create', createBody({ ownerId: OWNER_A }));
    eq(crossCreate.json && crossCreate.json.code, 40001, '货主 B 不能替货主 A 建调拨单');
    const bDetail = await getWith(TOK_B, `/wms_inventory/v41/transfer/${t2.id}`);
    eq(bDetail.json && bDetail.json.code, 403, '货主 B 读差异单所属调拨单 403');
  });

  await step('F-06 货主侧写链路：单授权货主自动归属 / 显式他人货主被拒', async () => {
    const auto = await postWith(TOK_A, '/wms_inventory/v41/transfer/create',
      createBody({ batchNo: `${BATCH}-AUTO`, planQty: 1, requestId: RID('auto-owner') }));
    eq(auto.json && auto.json.code, 200, `货主 A 未传 ownerId 应自动取唯一授权货主：${auto.text.slice(0, 160)}`);
    eq(auto.json.data.ownerId, String(OWNER_A), '自动归属货主 2001');
    const bad = await postWith(TOK_A, '/wms_inventory/v41/transfer/create',
      createBody({ ownerId: OWNER_B, batchNo: `${BATCH}-AUTO2`, planQty: 1 }));
    eq(bad.json && bad.json.code, 40001, '货主 A 显式指定货主 2002 应 40001');
    const aMeta = await getWith(TOK_A, '/wms_inventory/v41/meta');
    eq(aMeta.json && aMeta.json.code, 200, '货主 A 允许读 meta');
    ok((aMeta.json.data.owners || []).every((o) => String(o.id) === String(OWNER_A)), 'meta 货主下拉只含授权货主');
  });

  await step('收尾：夹具清理并复核', async () => {
    cleanup();
    eq(sqlOne(`SELECT COUNT(*) FROM wms_wh_transfer WHERE batch_no LIKE '${BATCH}%'`), 0, '调拨单已清理');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_transit_stock WHERE batch_no LIKE '${BATCH}%'`), 0, '在途台账已清理');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_transfer_diff WHERE batch_no LIKE '${BATCH}%'`), 0, '差异单已清理');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_inventory WHERE batch_no LIKE '${BATCH}%'`), 0, '夹具库存已清理');
    eq(sqlRawOne(`SELECT COUNT(*) FROM wms_inbound_order WHERE id IN (${IN_A}, ${IN_B})`), 0, '入库单夹具已清理');
    eq(sqlRawOne(`SELECT COUNT(*) FROM sys_user WHERE id = ${TMP_USER_ID}`), 0, '临时用户已清理');
    eq(sqlRawOne(`SELECT COUNT(*) FROM sys_role WHERE id = ${TMP_ROLE}`), 0, '临时角色已清理');
    eq(sqlRawOne(`SELECT COUNT(*) FROM sys_session WHERE token LIKE 'v41-${RUN}-%'`), 0, '会话已清理');
  });
}

main()
  .then(() => {
    console.log(`\nV4.1 结果：${checks - failures}/${checks} 断言通过`);
    if (failures) process.exit(1);
  })
  .catch((e) => {
    console.error(`\nV4.1 失败：${e.message}`);
    try { cleanup(); console.error('夹具已清理'); } catch (err) { console.error(`清理失败：${err.message}`); }
    process.exit(1);
  });
