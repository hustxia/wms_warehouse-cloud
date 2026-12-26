#!/usr/bin/env node
/**
 * WMS V1.0 微服务版端到端闭环验证（S8）。
 *
 * 前置：Nacos 8848 + wms-system/master/inbound/outbound/inventory/gateway 六个服务已启动
 *       （见 scripts/cloud-up.sh）。数据库 wms_warehouse 已灌 V1.0 seed。
 *
 * 运行：node scripts/e2e-cloud.mjs            # 跑完自动恢复 seed 现场
 *       node scripts/e2e-cloud.mjs --keep     # 保留结果，便于人工查库
 *
 * 设计要点：
 * 1. 只用 V1.0 seed 的 1001 号入库单/出库单与 3 行库存，开始前把这几行重置回初始值，
 *    其余演示数据一律不碰；因此脚本可反复运行，结果稳定。
 * 2. 登录接口的验证码是图形算术题，自动化不可解，所以按集成测试同构方式直接向
 *    sys_session 插一条 admin 会话；AuthContextFilter / PermissionChecker 全链路仍是真实的。
 * 3. 所有断言走 HTTP（网关）+ 数据库双向核对，不靠「接口返回 200」就算通过。
 */
import { execFileSync } from 'node:child_process';
import { createHmac, randomBytes } from 'node:crypto';
import { writeFileSync } from 'node:fs';

const GATEWAY = process.env.GATEWAY_URL || 'http://127.0.0.1:8100';
const INVENTORY_DIRECT = process.env.INVENTORY_URL || 'http://127.0.0.1:8145';
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
// V2.0 F-02：库存域独立库。库存域 7 张表已搬到 wms_inventory，e2e 仍从主库连接，
// 执行前把库存域表名限定成 `wms_inventory.<表>`，不改各条 SQL 的写法。
const INV_DB = process.env.INV_DB || 'wms_inventory';
const INV_TABLES = ['wms_inventory_txn', 'wms_inventory_lock', 'wms_allocation',
  'wms_stocktake_order', 'wms_stocktake_item', 'wms_transfer_order', 'wms_inventory'];
function qualifyInv(query) {
  let out = String(query);
  for (const t of [...INV_TABLES].sort((a, b) => b.length - a.length)) {
    out = out.replace(new RegExp(`(?<![\\w.])${t}(?![\\w.])`, 'g'), `${INV_DB}.${t}`);
  }
  return out;
}
// V1.1 F-09：内部端点不再带默认令牌，必须由环境注入；脚本与 cloud-up.sh 保持同源
const INTERNAL_TOKEN = process.env.APP_INTERNAL_TOKEN || 'wms-internal';

/**
 * V2.0 F-08：/internal/** 除 /internal/health 外都要服务间签名（token + 时间戳 + 一次性 nonce + HMAC）。
 * 每次调用都生成新 nonce；只有「重放」用例才复用同一份 headers。
 */
function internalHeaders(caller = 'e2e-script') {
  const ts = String(Date.now());
  const nonce = randomBytes(16).toString('hex');
  const sig = createHmac('sha256', INTERNAL_TOKEN).update(`${caller}\n${ts}\n${nonce}`).digest('hex');
  return {
    'Content-Type': 'application/json',
    'X-Internal-Token': INTERNAL_TOKEN,
    'X-Internal-Caller': caller,
    'X-Internal-Timestamp': ts,
    'X-Internal-Nonce': nonce,
    'X-Internal-Signature': sig,
  };
}
// V1.1 F-02：verify.sh 会把报告写进前端 public/，库存页据此展示并发验收结果
const REPORT_FILE = process.env.E2E_REPORT_FILE || '';
const KEEP = process.argv.includes('--keep');

const RUN = randomBytes(4).toString('hex');
const RID = (action) => `e2e-${RUN}-${action}`;
// V2.0 F-04：16 位十六进制，与 TraceContext.newId 同格式；上架步骤带上它验证全链路透传
const TRACE_ID = `${RUN}${'0'.repeat(8)}`.slice(0, 16);
const TOKEN = `e2e-${RUN}-token`;
const IN_NO = 'IB-DEMO-0001';
const OUT_NO = 'OB-DEMO-0001';
// V1.2 移库夹具：必须用独立库存行，不能复用 1001 号行——V1.1 出库步骤已把它的在库量拣空
const TRANSFER_INV_ID = 91002;
const TRANSFER_BATCH = 'BTR20260101';

let checks = 0;
let failures = 0;
let currentStep = '';

function assert(cond, msg) {
  checks++;
  if (!cond) {
    failures++;
    throw new Error(`[${currentStep}] 断言失败：${msg}`);
  }
}
function eq(actual, expected, msg) {
  assert(Math.abs(Number(actual) - Number(expected)) < 1e-6,
    `${msg}（期望 ${expected}，实际 ${actual}）`);
}
function ok(cond, msg) {
  assert(!!cond, msg);
}

/** 执行 SQL，返回按列位置切分的行数组（-B -N --raw，无表头） */
function sql(query) {
  const out = execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
      '-e', qualifyInv(query), DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], maxBuffer: 16 * 1024 * 1024 });
  // Windows mysql.exe 的 batch 输出是 CRLF，最后一列会带上 \r，必须剥掉
  return out.split('\n').map((l) => l.replace(/\r$/, '')).filter(Boolean)
    .map((line) => line.split('\t'));
}
function sqlOne(query) {
  const rows = sql(query);
  return rows.length ? rows[0][0] : null;
}
/** 取带列名的对象数组 */
function sqlObjects(query) {
  const out = execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '--raw', '--default-character-set=utf8mb4',
      '-e', qualifyInv(query), DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], maxBuffer: 16 * 1024 * 1024 });
  const lines = out.split('\n').map((l) => l.replace(/\r$/, '')).filter(Boolean);
  if (!lines.length) return [];
  const cols = lines[0].split('\t');
  return lines.slice(1).map((line) => {
    const vals = line.split('\t');
    return Object.fromEntries(cols.map((c, i) => [c, vals[i]]));
  });
}
/**
 * V2.0：不经过 qualifyInv 的裸 SQL。qualifyInv 会把字面量 'wms_inventory' 也当成表名改写，
 * 查 information_schema 的库名/表名断言必须走这里。
 */
function sqlRawObjects(query) {
  const out = execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '--raw', '--default-character-set=utf8mb4',
      '-e', String(query), DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], maxBuffer: 16 * 1024 * 1024 });
  const lines = out.split('\n').map((l) => l.replace(/\r$/, '')).filter(Boolean);
  if (!lines.length) return [];
  const cols = lines[0].split('\t');
  return lines.slice(1).map((line) => {
    const vals = line.split('\t');
    return Object.fromEntries(cols.map((c, i) => [c, vals[i]]));
  });
}
function sqlRawOne(query) {
  const rows = sqlRawObjects(query);
  return rows.length ? Object.values(rows[0])[0] : null;
}

const HEADERS = { 'Content-Type': 'application/json', Authorization: `Bearer ${TOKEN}` };

async function raw(method, url, body, headers = HEADERS) {
  const res = await fetch(url, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch { /* 非 JSON 保留原文 */ }
  return { status: res.status, json, text, headers: res.headers };
}
async function api(method, path, body, label, extraHeaders) {
  const r = await raw(method, GATEWAY + path, body,
    extraHeaders ? { ...HEADERS, ...extraHeaders } : HEADERS);
  assert(r.status === 200, `${label} HTTP ${r.status}：${r.text.slice(0, 300)}`);
  assert(r.json && r.json.code === 200,
    `${label} 业务码非 200：${r.text.slice(0, 300)}`);
  return r.json.data;
}
function inventoryRow(id) {
  return sqlObjects(`SELECT id, warehouse_id, owner_id, sku_id, location_id, batch_no,
      qty_on_hand, qty_allocated, qty_locked, qty_available
      FROM wms_inventory WHERE id = ${id}`)[0];
}
function inventoryByBatch(batchNo) {
  return sqlObjects(`SELECT id, qty_on_hand, qty_allocated, qty_locked, qty_available
      FROM wms_inventory WHERE sku_id = 1001 AND batch_no = '${batchNo}' AND deleted = 0`)[0];
}

/** 把 e2e 涉及的几行恢复到 V1.0 seed 初始状态；只删本脚本产生的记录 */
function reset(withSession = true) {
  sql(`
    DELETE FROM wms_inventory_txn
      WHERE ref_order_no IN ('${IN_NO}', '${OUT_NO}')
         OR ref_order_no IN (SELECT stocktake_no FROM wms_stocktake_order WHERE stocktake_no LIKE 'ST%')
         OR ref_order_no LIKE 'CONCURRENT-%'
         OR ref_order_no LIKE 'RECONCILE-%';
    DELETE FROM wms_inventory WHERE id = 91001;
    DELETE FROM wms_request_log WHERE request_id LIKE 'e2e-%' OR request_id LIKE 'reconcile-%';
    -- V2.0：库存域自己的 request_log 在独立库；MQ 台账/死信/消费日志按 demo 单据号清掉
    DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE 'e2e-%';
    DELETE FROM wms_inventory.wms_mq_consume_log WHERE event_id IN
      (SELECT event_id FROM wms_mq_message WHERE biz_key IN ('${IN_NO}', '${OUT_NO}')
         OR biz_key LIKE 'OB-WAVE-%');
    DELETE FROM wms_mq_message WHERE biz_key IN ('${IN_NO}', '${OUT_NO}') OR biz_key LIKE 'OB-WAVE-%';
    DELETE FROM wms_mq_dead_letter WHERE event_id NOT IN (SELECT event_id FROM wms_mq_message);
    DELETE FROM wms_allocation WHERE order_id = 1001;
    DELETE FROM wms_pick_task WHERE order_id = 1001;
    DELETE FROM wms_shipment WHERE order_id = 1001;
    DELETE FROM wms_receipt_record WHERE order_id = 1001;
    DELETE FROM wms_putaway_task WHERE order_id = 1001;
    DELETE FROM wms_inventory_lock WHERE ref_order_no LIKE 'ST%';
    DELETE FROM wms_stocktake_item WHERE stocktake_id IN
      (SELECT id FROM wms_stocktake_order WHERE stocktake_no LIKE 'ST%');
    DELETE FROM wms_stocktake_order WHERE stocktake_no LIKE 'ST%';
    DELETE FROM wms_inventory WHERE id > 1003 AND sku_id = 1001
      AND batch_no IN ('B20280101', 'B20280201');
    DELETE FROM wms_inventory_txn WHERE ref_order_no LIKE 'TR-E2E-%' OR ref_order_no LIKE 'OB-WAVE-%';
    DELETE FROM wms_inventory WHERE sku_id = 1001 AND location_id = 1002 AND batch_no = 'B20261201';
    DELETE FROM wms_inventory WHERE id IN (${TRANSFER_INV_ID}, 91003)
      OR (sku_id = 1001 AND batch_no = '${TRANSFER_BATCH}');
    DELETE FROM wms_pick_task WHERE order_id = 90002 OR wave_no LIKE 'WV%';
    DELETE FROM wms_wave WHERE wave_no LIKE 'WV%';
    DELETE FROM wms_allocation WHERE order_id = 90002;
    DELETE FROM wms_outbound_order_item WHERE order_id = 90002;
    DELETE FROM wms_outbound_order WHERE id = 90002;
    DELETE FROM wms_transfer_order WHERE id = 90001;
    UPDATE wms_inventory SET qty_on_hand = 6,  qty_allocated = 0, qty_locked = 0 WHERE id = 1001;
    UPDATE wms_inventory SET qty_on_hand = 4,  qty_allocated = 0, qty_locked = 0 WHERE id = 1002;
    UPDATE wms_inventory SET qty_on_hand = 50, qty_allocated = 0, qty_locked = 0 WHERE id = 1003;
    UPDATE wms_inbound_order SET status = 'CREATED' WHERE id = 1001;
    UPDATE wms_inbound_order_item SET received_qty = 0, putaway_qty = 0, status = 'PENDING'
      WHERE order_id = 1001;
    UPDATE wms_outbound_order SET status = 'CREATED', carrier = NULL, tracking_no = NULL
      WHERE id = 1001;
    UPDATE wms_outbound_order_item SET allocated_qty = 0, picked_qty = 0, shipped_qty = 0,
      status = 'PENDING' WHERE order_id = 1001;
    DELETE FROM sys_session WHERE token LIKE 'e2e-%';
  `);
  if (withSession) {
    sql(`INSERT INTO sys_session (token, username, login_ip, expire_time)
      VALUES ('${TOKEN}', 'admin', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 2 HOUR))`);
  }
}

async function step(name, fn) {
  currentStep = name;
  const t0 = Date.now();
  try {
    const ret = await fn();
    console.log(`  PASS  ${name}  (${Date.now() - t0}ms)`);
    return ret;
  } catch (e) {
    console.log(`  FAIL  ${name}  -> ${e.message}`);
    throw e;
  }
}

const keyOf = (r) => [r.warehouse_id, r.owner_id, r.sku_id, r.location_id, r.batch_no].join('|');

async function main() {
  console.log(`WMS cloud e2e | run=${RUN} | gateway=${GATEWAY} | keep=${KEEP}\n`);
  reset();
  const baseline = sqlObjects(`SELECT id, warehouse_id, owner_id, sku_id, location_id, batch_no,
      qty_on_hand, qty_allocated, qty_locked, qty_available FROM wms_inventory WHERE deleted = 0`);
  const beforeByKey = new Map(baseline.map((r) => [keyOf(r), Number(r.qty_on_hand)]));
  const maxTxnId = Number(sqlOne('SELECT COALESCE(MAX(id), 0) FROM wms_inventory_txn'));

  console.log('[网关与鉴权边界]');
  await step('网关路由 + admin 会话可用', async () => {
    // /page 生成的是 POST，GET /{id} 才是列表页的详情端点
    const r = await raw('GET', `${GATEWAY}/wms_inbound_order/1001`);
    assert(r.status === 200, `HTTP ${r.status}：${r.text.slice(0, 300)}`);
    assert(r.json && r.json.code === 200, `业务码 ${r.json && r.json.code}：${r.text.slice(0, 300)}`);
  });
  await step('无 token 访问业务接口被拒 401', async () => {
    const r = await raw('GET', `${GATEWAY}/wms_inbound_order/1001`,
      undefined, { 'Content-Type': 'application/json' });
    assert(r.status === 401, `HTTP ${r.status}：${r.text.slice(0, 200)}`);
  });
  await step('网关不路由 /internal/**（404）', async () => {
    const r = await raw('POST', `${GATEWAY}/internal/inventory/fefo-candidates`,
      { warehouseId: 1001, ownerId: 1001, skuId: 1001 });
    assert(r.status === 404, `HTTP ${r.status}`);
  });
  await step('直连内部接口缺令牌被拒 403', async () => {
    const r = await raw('POST', `${INVENTORY_DIRECT}/internal/inventory/fefo-candidates`,
      { warehouseId: 1001, ownerId: 1001, skuId: 1001 },
      { 'Content-Type': 'application/json' });
    assert(r.json && r.json.code === 403, `返回 ${r.text.slice(0, 200)}`);
  });

  console.log('\n[入库闭环：收货 → 上架]');
  const receiveRid = RID('receive');
  await step('收货登记 3 行全量 → RECEIVED', async () => {
    const d = await api('POST', '/wms_inbound_order/1001/receive', {
      requestId: receiveRid,
      items: [
        { itemId: 1001, receivedQty: 20 },
        { itemId: 1002, receivedQty: 10 },
        { itemId: 1003, receivedQty: 30 },
      ],
    }, '收货');
    eq(d.status === 'RECEIVED' ? 1 : 0, 1, '单据状态应为 RECEIVED');
    assert(typeof d.items[0].itemId === 'string',
      'itemId 必须以字符串下发，否则前端拿雪花 ID 会丢精度');
    eq(sqlOne('SELECT SUM(received_qty) FROM wms_inbound_order_item WHERE order_id = 1001'), 60,
      '实收总量');
  });
  await step('重复提交同一 requestId → 原样回放且不重复累加', async () => {
    const d = await api('POST', '/wms_inbound_order/1001/receive', {
      requestId: receiveRid,
      items: [{ itemId: 1001, receivedQty: 20 }],
    }, '重复收货');
    eq(d.replayed === true ? 1 : 0, 1, '应标记 replayed=true');
    eq(sqlOne('SELECT SUM(received_qty) FROM wms_inbound_order_item WHERE order_id = 1001'), 60,
      '实收总量未被重复累加');
  });
  await step('未收货直接上架被状态机拦截', async () => {
    // 用另一张仍是 CREATED 的单据（seed 1002）验证越级；该单无明细，端点会先校验状态
    const r = await raw('POST', `${GATEWAY}/wms_inbound_order/2/putaway`,
      { requestId: RID('illegal-putaway'), items: [{ itemId: 999999, locationId: 1001, putawayQty: 1 }] });
    assert(r.json && r.json.code !== 200, `不该放行：${r.text.slice(0, 200)}`);
  });
  await step('上架 → 库存新增 + PUTAWAY_DONE', async () => {
    // V2.0 F-04：带自定义 X-Trace-Id 走网关，验证网关透传（账本 trace_id 见 V2.0 段）
    const d = await api('POST', '/wms_inbound_order/1001/putaway', {
      requestId: RID('putaway'),
      items: [
        { itemId: 1001, locationId: 1001, putawayQty: 20 },
        { itemId: 1002, locationId: 1001, putawayQty: 10 },
        { itemId: 1003, locationId: 1002, putawayQty: 30 },
      ],
    }, '上架', { 'X-Trace-Id': TRACE_ID });
    eq(d.status === 'PUTAWAY_DONE' ? 1 : 0, 1, '单据状态应为 PUTAWAY_DONE');
    eq(d.putawayQty, 60, '上架总量');
    eq(d.inventorySync === true ? 1 : 0, 1, 'F-01 事务消息：上架应在有界等待内同步确认 inventorySync=true');
    eq(inventoryByBatch('B20280101').qty_on_hand, 20, '批次 B20280101 在库量');
    eq(inventoryByBatch('B20280201').qty_on_hand, 10, '批次 B20280201 在库量');
    eq(inventoryRow(1003).qty_on_hand, 80, 'SKU1002 在库量 50+30');
  });

  console.log('\n[出库闭环：FEFO 分配 → 取消 → 重分配 → 拣货 → 发运]');
  let allocSlices = [];
  const allocBefore = new Map();
  await step('分配 8 件：严格按效期正序（B20261201 6 件 + 次近效期批次 2 件）', async () => {
    // 期望顺序直接取 SQL 的 FEFO 排序结果，不用硬编码批次——上架新批次的效期是按保质期推算的
    const cand = sqlObjects(`SELECT id, batch_no, expiry_date, qty_available FROM wms_inventory
      WHERE deleted = 0 AND warehouse_id = 1001 AND owner_id = 1001 AND sku_id = 1001
        AND qty_on_hand - qty_allocated - qty_locked > 0
      ORDER BY CASE WHEN expiry_date IS NULL THEN 1 ELSE 0 END,
        expiry_date ASC, batch_no ASC, location_id ASC`);
    const d = await api('POST', '/wms_outbound_order/1001/allocate',
      { requestId: RID('allocate-1') }, '分配');
    eq(d.status === 'ALLOCATED' ? 1 : 0, 1, '单据状态应为 ALLOCATED');
    const slices = d.items[0].allocations;
    allocSlices = slices;
    eq(slices.length, 2, '分配切片数');
    eq(slices[0].batchNo === cand[0].batch_no ? 1 : 0, 1,
      `首个切片应为效期最近的 ${cand[0].batch_no}，实际 ${slices[0].batchNo}`);
    eq(slices[0].qty, 6, '首个切片数量');
    eq(slices[1].batchNo === cand[1].batch_no ? 1 : 0, 1,
      `第二个切片应为 ${cand[1].batch_no}，实际 ${slices[1].batchNo}`);
    eq(slices[1].qty, 2, '第二个切片数量');
    assert(String(cand[0].expiry_date) < String(cand[1].expiry_date),
      `FEFO 前提：${cand[0].expiry_date} 应早于 ${cand[1].expiry_date}`);
    for (const s of slices) {
      const inv = inventoryRow(s.inventoryId);
      allocBefore.set(String(s.inventoryId), Number(inv.qty_on_hand));
      eq(inv.qty_allocated, s.qty, `库存 ${s.inventoryId} 占用量`);
      eq(inv.qty_available, Number(inv.qty_on_hand) - Number(s.qty),
        `库存 ${s.inventoryId} 可用量生成列`);
    }
    console.log(`        FEFO 顺序：${slices.map((s) => `${s.batchNo}(${s.qty})`).join(' -> ')}`);
  });
  await step('取消分配：占用全部释放，单据回 CREATED', async () => {
    const d = await api('POST', '/wms_outbound_order/1001/cancel-allocate',
      { requestId: RID('cancel-allocate') }, '取消分配');
    eq(d.status === 'CREATED' ? 1 : 0, 1, '单据状态应为 CREATED');
    for (const s of allocSlices) {
      eq(inventoryRow(s.inventoryId).qty_allocated, 0, `库存 ${s.inventoryId} 占用释放`);
      eq(inventoryRow(s.inventoryId).qty_available, allocBefore.get(String(s.inventoryId)),
        `库存 ${s.inventoryId} 可用量恢复`);
    }
  });
  await step('重新分配 → ALLOCATED', async () => {
    const d = await api('POST', '/wms_outbound_order/1001/allocate',
      { requestId: RID('allocate-2') }, '重新分配');
    eq(d.status === 'ALLOCATED' ? 1 : 0, 1, '单据状态应为 ALLOCATED');
  });
  await step('拣货 8 件：按分配切片扣在库量并销占用 → PICKED', async () => {
    const d = await api('POST', '/wms_outbound_order/1001/pick', {
      requestId: RID('pick'),
      items: [{ itemId: 1001, pickedQty: 8 }],
    }, '拣货');
    eq(d.status === 'PICKED' ? 1 : 0, 1, '单据状态应为 PICKED');
    eq(d.pickedQty, 8, '拣货数量');
    eq(d.inventorySync === true ? 1 : 0, 1, 'F-01 事务消息：拣货应在有界等待内同步确认 inventorySync=true');
    for (const s of allocSlices) {
      const inv = inventoryRow(s.inventoryId);
      eq(inv.qty_on_hand, allocBefore.get(String(s.inventoryId)) - Number(s.qty),
        `库存 ${s.inventoryId} 在库量扣减`);
      eq(inv.qty_allocated, 0, `库存 ${s.inventoryId} 占用销账`);
    }
    // V1.2 修正：原断言写死「最远效期批次 1002 保持 4」，但上架新批次的效期按
    // 「上架当天 + SKU 保质期」推算，跨日期后它会排到 B20270601 之前，FEFO 顺序随日期变化，
    // 硬编码断言必挂（2026-12-25 实测复现）。改为与日期无关的不变量：
    // 拣货后 sku 1001 全部占用归零，且在库总量相对期初（6+4）与上架量（20+10）净减 8。
    eq(Number(sqlOne(`SELECT COALESCE(SUM(qty_allocated), 0) FROM wms_inventory
      WHERE sku_id = 1001 AND deleted = 0`)), 0, '拣货后 sku 1001 占用全部销账');
    eq(Number(sqlOne(`SELECT COALESCE(SUM(qty_on_hand), 0) FROM wms_inventory
      WHERE sku_id = 1001 AND deleted = 0`)), 32, '拣货后 sku 1001 在库总量 = 6+4+20+10-8');
  });
  const shipRid = RID('ship');
  await step('发运 → SHIPPED 且生成发货单', async () => {
    const d = await api('POST', '/wms_outbound_order/1001/ship',
      { requestId: shipRid, carrier: '顺丰', trackingNo: `SF-${RUN}` }, '发运');
    eq(d.status === 'SHIPPED' ? 1 : 0, 1, '单据状态应为 SHIPPED');
    ok(String(d.shipmentNo).startsWith('SH'), '发货单号应以 SH 开头');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_shipment WHERE order_id = 1001`), 1, '发货单条数');
  });
  await step('发运重复提交回放，不产生第二张发货单', async () => {
    const d = await api('POST', '/wms_outbound_order/1001/ship',
      { requestId: shipRid, carrier: '顺丰', trackingNo: `SF-${RUN}` }, '重复发运');
    eq(d.replayed === true ? 1 : 0, 1, '应标记 replayed=true');
    eq(sqlOne('SELECT COUNT(*) FROM wms_shipment WHERE order_id = 1001'), 1, '发货单条数');
  });

  console.log('\n[盘点闭环：快照 → 冻结 → 录实盘 → 确认调整]');
  let stocktakeId, stocktakeItemId;
  await step('按库位 1002 建盘点单，快照 1 行', async () => {
    const d = await api('POST', '/wms_stocktake_order/create', {
      requestId: RID('stocktake-create'),
      warehouseId: 1001, locationId: 1002, stocktakeType: '抽盘',
    }, '创建盘点单');
    assert(typeof d.stocktakeId === 'string',
      'stocktakeId 必须以字符串下发，否则前端拿雪花 ID 会丢精度');
    stocktakeId = d.stocktakeId;
    eq(d.itemCount, 1, '快照明细数');
    const rows = sqlObjects(`SELECT id, system_qty FROM wms_stocktake_item
      WHERE stocktake_id = ${stocktakeId}`);
    eq(rows.length, 1, '明细行数');
    eq(rows[0].system_qty, 80, '快照应锁定当前账面 80');
    stocktakeItemId = rows[0].id;
  });
  await step('冻结：可用量归零，锁定量 80', async () => {
    const d = await api('POST', `/wms_stocktake_order/${stocktakeId}/freeze`,
      { requestId: RID('stocktake-freeze') }, '冻结');
    eq(d.status === 'FROZEN' ? 1 : 0, 1, '单据状态应为 FROZEN');
    eq(d.lockedCount, 1, '冻结行数');
    eq(inventoryRow(1003).qty_locked, 80, '锁定量');
    eq(inventoryRow(1003).qty_available, 0, '可用量（生成列）');
  });
  await step('录实盘 78 → 差异 -2（生成列 diff_qty 由 DB 计算）', async () => {
    const d = await api('POST', `/wms_stocktake_item/${stocktakeItemId}/count`,
      { requestId: RID('stocktake-count'), countedQty: 78 }, '录实盘');
    eq(d.diffQty, -2, '接口返回差异');
    eq(sqlOne(`SELECT diff_qty FROM wms_stocktake_item WHERE id = ${stocktakeItemId}`), -2,
      '数据库生成列差异');
  });
  await step('确认调整：先解冻再盘亏 → 在库 78、锁定 0、状态 CONFIRMED', async () => {
    const d = await api('POST', `/wms_stocktake_order/${stocktakeId}/confirm`,
      { requestId: RID('stocktake-confirm') }, '确认调整');
    eq(d.status === 'CONFIRMED' ? 1 : 0, 1, '单据状态应为 CONFIRMED');
    eq(d.adjustedCount, 1, '调整行数');
    eq(d.diffTotal, -2, '差异合计');
    const inv = inventoryRow(1003);
    eq(inv.qty_on_hand, 78, '盘亏后账面');
    eq(inv.qty_locked, 0, '冻结已释放');
    eq(inv.qty_available, 78, '可用量恢复');
  });

  console.log('\n[全局一致性：流水恒等式 + 生成列]');
  await step('每条流水 qty_after - qty_before = qty_change', async () => {
    const txns = sqlObjects(`SELECT id, qty_change, qty_before, qty_after
      FROM wms_inventory_txn WHERE id > ${maxTxnId} ORDER BY id`);
    ok(txns.length >= 10, `流水条数应 >= 10，实际 ${txns.length}`);
    for (const t of txns) {
      eq(Number(t.qty_after) - Number(t.qty_before), Number(t.qty_change),
        `流水 ${t.id} 前后台量差`);
    }
    console.log(`        本次产生 ${txns.length} 条库存流水`);
  });
  await step('按业务键：库存变化量 = 流水 qty_change 之和', async () => {
    const txns = sqlObjects(`SELECT warehouse_id, owner_id, sku_id, location_id, batch_no, qty_change
      FROM wms_inventory_txn WHERE id > ${maxTxnId}`);
    const sums = new Map();
    for (const t of txns) {
      const k = keyOf(t);
      sums.set(k, (sums.get(k) || 0) + Number(t.qty_change));
    }
    const after = sqlObjects(`SELECT warehouse_id, owner_id, sku_id, location_id, batch_no,
      qty_on_hand, qty_allocated, qty_locked, qty_available
      FROM wms_inventory WHERE deleted = 0`);
    for (const r of after) {
      const k = keyOf(r);
      const delta = Number(r.qty_on_hand) - (beforeByKey.get(k) || 0);
      eq(delta, sums.get(k) || 0, `业务键 ${k} 的账面变化与流水合计`);
      eq(Number(r.qty_available),
        Number(r.qty_on_hand) - Number(r.qty_allocated) - Number(r.qty_locked),
        `业务键 ${k} 的 qty_available 生成列`);
    }
    ok(after.length >= baseline.length, '库存行数不应减少');
  });
  await step('单据终态：入库 PUTAWAY_DONE / 出库 SHIPPED / 盘点 CONFIRMED', async () => {
    eq(sqlOne("SELECT COUNT(*) FROM wms_inbound_order WHERE id = 1001 AND status = 'PUTAWAY_DONE'"),
      1, '入库单终态');
    eq(sqlOne("SELECT COUNT(*) FROM wms_outbound_order WHERE id = 1001 AND status = 'SHIPPED'"),
      1, '出库单终态');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_stocktake_order WHERE id = ${stocktakeId} AND status = 'CONFIRMED'`),
      1, '盘点单终态');
  });

  // ==================================================================
  // V1.1 F-05：并发验收。放在全局一致性检查之后，避免临时库存/流水污染
  // 「按业务键：库存变化量 = 流水 qty_change 之和」的 beforeByKey 基线。
  // ==================================================================
  console.log('\n[并发验收：条件 UPDATE 防超卖]');
  const CONCURRENT_ID = 91001;
  const CONCURRENT_BATCH = 'CONCURRENT-TEST';
  const concurrent = { scenario100: null, scenario150: null };

  function prepareConcurrentStock(onHand) {
    sql(`
      DELETE FROM wms_inventory_txn WHERE ref_order_no LIKE 'CONCURRENT-%';
      INSERT INTO wms_inventory
        (id, warehouse_id, owner_id, sku_id, location_id, batch_no,
         qty_on_hand, qty_allocated, qty_locked, version, updated_at, create_time, deleted)
      VALUES
        (${CONCURRENT_ID}, 1001, 1001, 1001, 1002, '${CONCURRENT_BATCH}',
         ${onHand}, 0, 0, 0, NOW(), NOW(), 0)
      ON DUPLICATE KEY UPDATE
         qty_on_hand = ${onHand}, qty_allocated = 0, qty_locked = 0,
         deleted = 0, updated_at = NOW();
    `);
  }

  const decreaseOnce = (n) => raw('POST', `${INVENTORY_DIRECT}/internal/inventory/decrease`, {
    inventoryId: CONCURRENT_ID,
    qty: 1,
    txnType: 'PICK',
    refNo: `CONCURRENT-${RUN}-${n}`,
    remark: `并发验收 #${n}`,
  }, internalHeaders());

  const concurrentSummary = (results) => {
    const succeeded = results.filter((r) => r.json && r.json.code === 200);
    const rejected = results.filter((r) => !r.json || r.json.code !== 200);
    return { succeeded, rejected };
  };

  const assertConcurrentFinalState = (expectedTxns) => {
    const row = sqlObjects(`SELECT qty_on_hand, qty_available
      FROM wms_inventory WHERE id = ${CONCURRENT_ID}`)[0];
    eq(Number(row.qty_on_hand), 0, '并发结束后在库量');
    ok(Number(row.qty_on_hand) >= 0, '在库量不得为负（超卖）');
    eq(Number(row.qty_available), 0, '并发结束后可用量');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn
      WHERE ref_order_no LIKE 'CONCURRENT-%'`)), expectedTxns, '流水条数');
    eq(Number(sqlOne(`SELECT COALESCE(SUM(qty_change), 0) FROM wms_inventory_txn
      WHERE ref_order_no LIKE 'CONCURRENT-%'`)), -expectedTxns, '流水合计');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn
      WHERE ref_order_no LIKE 'CONCURRENT-%' AND qty_after - qty_before <> qty_change`)),
      0, '每条流水前后台量差等于 qty_change');
  };

  await step('100 并发各扣 1 件（初始 100）→ 全部成功 / 账面归零 / 流水 100 条', async () => {
    prepareConcurrentStock(100);
    const results = await Promise.all(Array.from({ length: 100 }, (_, i) => decreaseOnce(i)));
    const { succeeded, rejected } = concurrentSummary(results);
    eq(succeeded.length, 100,
      `成功次数（首个拒绝响应：${rejected.length ? rejected[0].text.slice(0, 160) : '无'}）`);
    assertConcurrentFinalState(100);
    concurrent.scenario100 = { requests: 100, succeeded: 100, rejected: 0, txns: 100, negative: false };
    console.log(`        成功 100 / 拒绝 0 / 流水 100 / 无负数`);
  });

  await step('150 并发各扣 1 件（初始 100）→ 成功 100 / 拒绝 50 且均为库存不足 / 无超卖', async () => {
    prepareConcurrentStock(100);
    const results = await Promise.all(Array.from({ length: 150 }, (_, i) => decreaseOnce(i)));
    const { succeeded, rejected } = concurrentSummary(results);
    eq(succeeded.length, 100, '成功次数');
    eq(rejected.length, 50, '拒绝次数');
    ok(rejected.every((r) => r.json && String(r.json.msg || '').includes('库存不足')),
      '被拒请求必须都是「库存不足」，不能是死锁/连接超时/500');
    assertConcurrentFinalState(100);
    concurrent.scenario150 = { requests: 150, succeeded: 100, rejected: 50, txns: 100, negative: false };
    console.log(`        成功 100 / 拒绝 50 / 流水 100 / 无负数`);
  });

  // ================= V1.2 作业补全（移库 / 波次与拣货任务 / 报表 / 效期 / 打印） =================
  console.log('\n[V1.2 作业补全：移库 → 波次与拣货任务 → 报表与效期预警 → 单据打印]');
  const TRANSFER_ID = 90001;
  const TRANSFER_NO = `TR-E2E-${RUN}`;
  const TRANSFER_QTY = 2;
  const WAVE_ORDER_ID = 90002;
  const WAVE_ORDER_NO = `OB-WAVE-${RUN}`;

  await step('V1.2-F01 同仓移库：一出一入两条 TRANSFER 流水，单据 DONE', async () => {
    // 来源库存夹具：独立批次，避免与 V1.1 出库步骤消耗的 demo 库存纠缠
    sql(`INSERT INTO wms_inventory
      (id, warehouse_id, owner_id, sku_id, location_id, batch_no,
       qty_on_hand, qty_allocated, qty_locked, version, updated_at, create_time, deleted)
      VALUES (${TRANSFER_INV_ID}, 1001, 1001, 1001, 1001, '${TRANSFER_BATCH}',
       10, 0, 0, 0, NOW(), NOW(), 0)
      ON DUPLICATE KEY UPDATE qty_on_hand = 10, qty_allocated = 0, qty_locked = 0,
        deleted = 0, updated_at = NOW()`);
    sql(`INSERT INTO wms_transfer_order
      (id, transfer_no, warehouse_id, from_location, to_location, sku_id, batch_no, transfer_qty, status, created_at, create_time)
      VALUES (${TRANSFER_ID}, '${TRANSFER_NO}', 1001, 1001, 1002, 1001, '${TRANSFER_BATCH}', ${TRANSFER_QTY}, 'CREATED', NOW(), NOW())`);
    const beforeFrom = Number(inventoryRow(TRANSFER_INV_ID).qty_on_hand);
    const d = await api('POST', `/wms_transfer_order/${TRANSFER_ID}/execute`,
      { requestId: RID('transfer') }, '移库执行');
    eq(d.txnCount, 2, '移库应写两条流水');
    eq(inventoryRow(TRANSFER_INV_ID).qty_on_hand, beforeFrom - TRANSFER_QTY, '来源库位在库量减少');
    const target = sqlObjects(`SELECT id, qty_on_hand, qty_available FROM wms_inventory
      WHERE sku_id = 1001 AND location_id = 1002 AND batch_no = '${TRANSFER_BATCH}' AND deleted = 0`)[0];
    ok(target, '目标库位应生成库存记录');
    eq(Number(target.qty_on_hand), TRANSFER_QTY, '目标库位在库量');
    const txns = sqlObjects(`SELECT txn_type, qty_change, qty_before, qty_after
      FROM wms_inventory_txn WHERE ref_order_no = '${TRANSFER_NO}' ORDER BY id`);
    eq(txns.length, 2, '流水条数');
    ok(txns.every((t) => t.txn_type === 'TRANSFER'), '两条流水类型均应为 TRANSFER');
    eq(Number(txns[0].qty_change), -TRANSFER_QTY, '转出流水 qty_change');
    eq(Number(txns[1].qty_change), TRANSFER_QTY, '转入流水 qty_change');
    ok(txns.every((t) => Math.abs(Number(t.qty_after) - Number(t.qty_before) - Number(t.qty_change)) < 1e-6),
      '每条流水 qty_after - qty_before = qty_change');
    eq(sqlOne(`SELECT status FROM wms_transfer_order WHERE id = ${TRANSFER_ID}`) === 'DONE' ? 1 : 0, 1, '移库单状态应为 DONE');
  });

  await step('V1.2-F01 移库幂等：重复 requestId 回放且流水不增；已完成再执行被状态机拒绝', async () => {
    const d = await api('POST', `/wms_transfer_order/${TRANSFER_ID}/execute`,
      { requestId: RID('transfer') }, '移库重放');
    ok(d.replayed === true, '重复请求应返回 replayed=true');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${TRANSFER_NO}'`)),
      2, '重复请求不得新增流水');
    const r = await raw('POST', `${GATEWAY}/wms_transfer_order/${TRANSFER_ID}/execute`,
      { requestId: RID('transfer-again') });
    assert(r.json && r.json.code !== 200, '已完成单据再次执行应被拒绝');
    ok(String(r.json.msg).includes('不允许'), `应提示状态不允许，实际：${r.json.msg}`);
  });

  await step('V1.2-F02 波次：合并已分配出库单 → 生成波次与拣货任务', async () => {
    sql(`INSERT INTO wms_outbound_order
      (id, order_no, order_type, warehouse_id, owner_id, status, carrier, created_at, create_time)
      VALUES (${WAVE_ORDER_ID}, '${WAVE_ORDER_NO}', 'SALES', 1001, 1001, 'CREATED', 'SF-EXPRESS', NOW(), NOW())`);
    sql(`INSERT INTO wms_outbound_order_item
      (id, order_id, line_no, sku_id, batch_no, order_qty, allocated_qty, picked_qty, shipped_qty, status, create_time)
      VALUES (90001, ${WAVE_ORDER_ID}, 1, 1001, '', 2, 0, 0, 0, 'PENDING', NOW())`);
    const alloc = await api('POST', `/wms_outbound_order/${WAVE_ORDER_ID}/allocate`,
      { requestId: RID('wave-allocate') }, '波次前分配');
    eq(alloc.status === 'ALLOCATED' ? 1 : 0, 1, '出库单应为 ALLOCATED');
    const d = await api('POST', '/wms_wave/generate',
      { warehouseId: 1001, carrier: 'SF-EXPRESS', requestId: RID('wave-generate') }, '生成波次');
    ok(d.waveNo, '应返回波次号');
    eq(d.orderCount, 1, '合并出库单数');
    ok(d.taskCount >= 1, '应生成至少 1 条拣货任务');
    eq(sqlOne(`SELECT status FROM wms_outbound_order WHERE id = ${WAVE_ORDER_ID}`) === 'PICKING' ? 1 : 0, 1, '出库单应进入 PICKING');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_pick_task WHERE wave_no = '${d.waveNo}' AND status = 'PENDING'`)),
      d.taskCount, '拣货任务条数应与返回一致');
  });

  await step('V1.2-F02 拣货任务确认：经库存唯一入口扣减，幂等不重复扣减', async () => {
    const waveNo = sqlOne(`SELECT wave_no FROM wms_wave WHERE warehouse_id = 1001 ORDER BY id DESC LIMIT 1`);
    const task = sqlObjects(`SELECT id, task_no, sku_id, task_qty, location_id, batch_no FROM wms_pick_task
      WHERE wave_no = '${waveNo}' ORDER BY id LIMIT 1`)[0];
    ok(task, '应存在拣货任务');
    // 同一库位可能有多批次库存行，必须按任务上的批次精确定位，否则会核对到别的行
    const inv = sqlObjects(`SELECT id, qty_on_hand FROM wms_inventory
      WHERE sku_id = ${task.sku_id} AND location_id = ${task.location_id}
        AND batch_no = '${task.batch_no}' AND deleted = 0 ORDER BY id LIMIT 1`)[0];
    ok(inv, `任务对应库存行应存在（库位 ${task.location_id} 批次 ${task.batch_no}）`);
    const before = Number(inv.qty_on_hand);
    const d = await api('POST', `/wms_pick_task/${task.id}/confirm`,
      { requestId: RID('picktask') }, '确认拣货任务');
    eq(d.status === 'DONE' ? 1 : 0, 1, `任务状态应为 DONE（实际 ${d.status}）`);
    eq(d.inventorySync === true ? 1 : 0, 1, 'F-01 事务消息：拣货任务确认应同步确认 inventorySync=true（OUTBOUND_PICK）');
    eq(Number(sqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${inv.id}`)),
      before - Number(task.task_qty), '任务确认后库存扣减');
    const txnBefore = Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${WAVE_ORDER_NO}'`));
    ok(txnBefore >= 1, '应写入拣货流水');
    const replay = await api('POST', `/wms_pick_task/${task.id}/confirm`,
      { requestId: RID('picktask') }, '确认拣货重放');
    ok(replay.replayed === true, '重复确认应回放');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${WAVE_ORDER_NO}'`)),
      txnBefore, '重复确认不得新增流水');
    eq(sqlOne(`SELECT status FROM wms_outbound_order WHERE id = ${WAVE_ORDER_ID}`) === 'PICKED' ? 1 : 0, 1, '出库单应进入 PICKED');
  });

  await step('V1.2-F03/F05 报表与效期预警：口径来自流水，临期/过期可查', async () => {
    // 效期夹具：V1.1 出库已把最早效期批次拣空，这里单独造一行已过期库存用于断言
    sql(`INSERT INTO wms_inventory
      (id, warehouse_id, owner_id, sku_id, location_id, batch_no, production_date, expiry_date,
       qty_on_hand, qty_allocated, qty_locked, version, updated_at, create_time, deleted)
      VALUES (91003, 1001, 1001, 1001, 1003, 'EXP-E2E', DATE_SUB(CURDATE(), INTERVAL 185 DAY),
        DATE_SUB(CURDATE(), INTERVAL 5 DAY), 5, 0, 0, 0, NOW(), NOW(), 0)
      ON DUPLICATE KEY UPDATE expiry_date = DATE_SUB(CURDATE(), INTERVAL 5 DAY),
        qty_on_hand = 5, qty_allocated = 0, qty_locked = 0, deleted = 0, updated_at = NOW()`);
    const sum = await api('GET', '/wms_inventory/reports/summary', undefined, '收发存汇总');
    ok(Array.isArray(sum.rows) && sum.rows.length >= 1, '收发存汇总应有行');
    ok(String(sum.caliber).includes('流水'), '应返回口径说明');
    const aging = await api('GET', '/wms_inventory/reports/aging', undefined, '库龄');
    ok(Array.isArray(aging.buckets) && aging.buckets.length === 5, '库龄应有 5 个分桶');
    const turnover = await api('GET', '/wms_inventory/reports/turnover?days=30', undefined, '周转率');
    ok(Array.isArray(turnover.rows), '周转率应返回行');
    const slow = await api('GET', '/wms_inventory/reports/slow-moving?days=90', undefined, '呆滞料');
    ok(Array.isArray(slow.rows), '呆滞料应返回行');
    const exp = await api('GET', '/wms_inventory/reports/expiry-alerts?days=30', undefined, '效期预警');
    ok(Array.isArray(exp.rows) && exp.rows.length >= 1, '应返回效期预警批次');
    const hit = exp.rows.find((r) => r.batchNo === 'EXP-E2E');
    ok(hit, '应命中夹具批次 EXP-E2E');
    eq(hit.status === 'EXPIRED' ? 1 : 0, 1, '已过效期批次应标为 EXPIRED');
    eq(hit.daysLeft, -5, '过期批次 daysLeft 应为 -5');
    const bad = await raw('GET', `${GATEWAY}/wms_inventory/reports/expiry-alerts?days=0`);
    assert(bad.json && bad.json.code !== 200, 'days=0 应被拒绝');
  });

  await step('V1.2-F04 单据打印：四类单据返回头+明细，不存在返回 40400', async () => {
    const ib = await api('GET', '/wms_inbound_order/1001/print', undefined, '入库单打印');
    ok(ib.header && Array.isArray(ib.items) && ib.items.length === 3, '入库单打印应含头+3 明细');
    const ob = await api('GET', '/wms_outbound_order/1001/print', undefined, '出库单打印');
    ok(ob.header && Array.isArray(ob.items), '出库单打印应含头+明细');
    const tr = await api('GET', `/wms_transfer_order/${TRANSFER_ID}/print`, undefined, '移库单打印');
    ok(tr.header && Array.isArray(tr.items) && tr.items.length === 1, '移库单打印应含头+1 行');
    const missing = await raw('GET', `${GATEWAY}/wms_inbound_order/999999/print`);
    assert(missing.json && missing.json.code === 40400,
      `不存在单据应返回 40400，实际：${missing.text.slice(0, 120)}`);
  });

  // ==========================================================================
  // V2.0 生产可用（F-01~F-08）：不加新业务功能，验证架构债修复
  // ==========================================================================
  console.log('\n[V2.0 生产可用：库存独立库 / 事务消息 / 可观测 / 签名鉴权 / 迁移版本化]');

  await step('V2.0-F02 库存域独立库：wms_inventory 库 + 7 张域表 + 消费幂等表就位，主库不残留旧库存表', async () => {
    eq(sqlRawOne(`SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name = 'wms_inventory'`),
      1, '应存在 wms_inventory 库（SHOW DATABASES）');
    const seven = `'wms_inventory','wms_inventory_txn','wms_inventory_lock','wms_allocation',
      'wms_stocktake_order','wms_stocktake_item','wms_transfer_order'`;
    eq(sqlRawOne(`SELECT COUNT(*) FROM information_schema.tables
      WHERE table_schema = 'wms_inventory' AND table_name IN (${seven})`),
      7, '库存库应含 7 张库存域表');
    eq(sqlRawOne(`SELECT COUNT(*) FROM information_schema.tables
      WHERE table_schema = 'wms_warehouse' AND table_name IN (${seven})`),
      0, '主库不应残留库存域旧表（避免双写源）');
    eq(sqlRawOne(`SELECT COUNT(*) FROM information_schema.tables
      WHERE table_schema = 'wms_inventory' AND table_name IN ('wms_request_log','wms_mq_consume_log')`),
      2, '库存库应含自己的 request_log 副本与消费幂等表');
  });

  await step('V2.0-F07 迁移版本化：schema_version 记录 SQL 迁移 + 数据搬迁 + 旧表清理', async () => {
    ok(Number(sqlOne('SELECT COUNT(*) FROM schema_version')) >= 5, 'schema_version 至少记录 5 个版本');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM schema_version
      WHERE version IN ('V2.0__wms_inventory_split','V2.0__copy_inventory_data',
                        'V2.0__drop_legacy_inventory_tables')`)),
      3, 'V2.0 三个迁移步骤都应有版本记录');
  });

  await step('V2.0-F01 事务消息（入库上架 / 出库拣货 / 波次确认）：台账 CONSUMED + 消费幂等 + traceId 透传', async () => {
    const putMsg = sqlObjects(`SELECT event_id, event_type, status, trace_id, retry_count
      FROM wms_mq_message WHERE biz_key = '${IN_NO}' ORDER BY id DESC LIMIT 1`)[0];
    ok(putMsg, '上架应写消息台账（wms_mq_message）');
    ok(putMsg.event_type === 'INBOUND_INCREASE', `上架台账事件类型应为 INBOUND_INCREASE，实际 ${putMsg.event_type}`);
    ok(putMsg.status === 'CONSUMED', `上架台账应已 CONSUMED，实际 ${putMsg.status}`);
    ok(/^[0-9a-f]{16}$/.test(putMsg.trace_id), `台账 traceId 应为 16 位 hex，实际 ${putMsg.trace_id}`);
    ok(putMsg.trace_id === TRACE_ID, `台账 traceId 应等于请求头 X-Trace-Id（期望 ${TRACE_ID}，实际 ${putMsg.trace_id}）`);
    eq(sqlOne(`SELECT COUNT(*) FROM wms_inventory.wms_mq_consume_log WHERE event_id = '${putMsg.event_id}'`),
      1, '消费幂等表应恰好 1 条（重复投递会被 event_id 唯一键挡住）');

    const pickMsg = sqlObjects(`SELECT event_id, event_type, status FROM wms_mq_message
      WHERE biz_key = '${OUT_NO}' ORDER BY id DESC LIMIT 1`)[0];
    ok(pickMsg, '出库拣货应写消息台账');
    ok(pickMsg.event_type === 'OUTBOUND_PICK', `拣货台账事件类型应为 OUTBOUND_PICK，实际 ${pickMsg.event_type}`);
    ok(pickMsg.status === 'CONSUMED', `拣货台账应已 CONSUMED，实际 ${pickMsg.status}`);

    const waveMsg = sqlObjects(`SELECT event_id, event_type, status FROM wms_mq_message
      WHERE biz_key LIKE 'OB-WAVE-%' ORDER BY id DESC LIMIT 1`)[0];
    ok(waveMsg, '波次拣货任务确认应写消息台账');
    ok(waveMsg.event_type === 'OUTBOUND_PICK', `波次台账事件类型应为 OUTBOUND_PICK，实际 ${waveMsg.event_type}`);
    ok(waveMsg.status === 'CONSUMED', `波次台账应已 CONSUMED，实际 ${waveMsg.status}`);
  });

  await step('V2.0-F03 台账查询 / 重放幂等 / 不存在 40400 / FAILED+死信重放落 CONSUMED 且流水不增', async () => {
    const listRes = await raw('GET', `${INVENTORY_DIRECT}/internal/mq/messages?status=CONSUMED&limit=50`,
      undefined, internalHeaders());
    assert(listRes.json && listRes.json.code === 200, `台账列表应 200：${listRes.text.slice(0, 120)}`);
    ok(Array.isArray(listRes.json.data) && listRes.json.data.some((m) => m.status === 'CONSUMED'),
      '台账列表应返回 CONSUMED 记录');

    // 1) 重放已成功事件：直接返回「无需重放」，流水不增
    const pickMsg = sqlObjects(`SELECT event_id FROM wms_mq_message
      WHERE biz_key = '${OUT_NO}' ORDER BY id DESC LIMIT 1`)[0];
    const txnBefore = Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${OUT_NO}'`));
    const skip = await raw('POST', `${INVENTORY_DIRECT}/internal/mq/replay/${pickMsg.event_id}`,
      undefined, internalHeaders());
    assert(skip.json && skip.json.code === 200, `重放已消费事件应返回 200 业务码：${skip.text.slice(0, 120)}`);
    ok(skip.json.data && skip.json.data.replayed === false, '已消费事件重放应标记 replayed=false');
    ok(String(skip.json.data.reason || '').includes('无需重放'), '应说明已消费无需重放');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${OUT_NO}'`)),
      txnBefore, '重放已消费事件不得新增流水');

    // 2) 重放不存在的 eventId → 40400
    const nf = await raw('POST', `${INVENTORY_DIRECT}/internal/mq/replay/e2e-no-such-${RUN}`,
      undefined, internalHeaders());
    assert(nf.json && nf.json.code === 40400, `不存在的事件应返回 40400：${nf.text.slice(0, 120)}`);

    // 3) 模拟「重试超限进死信」的台账行：FAILED(16) + 死信行 + 消费幂等表已存在（证明重放幂等不重复扣加）
    const deadId = `e2e-dead-${RUN}`;
    const payload = JSON.stringify({
      eventId: deadId, eventType: 'INBOUND_INCREASE', bizKey: 'E2E-DEAD', orderId: 0,
      traceId: 'e2e', occurredAt: Date.now(), lines: [],
    });
    sql(`INSERT INTO wms_inventory.wms_mq_consume_log (event_id, event_type)
      VALUES ('${deadId}', 'INBOUND_INCREASE')`);
    sql(`INSERT INTO wms_mq_message (event_id, event_type, topic, biz_key, payload, status, retry_count, error_msg, trace_id)
      VALUES ('${deadId}', 'INBOUND_INCREASE', 'WMS_INVENTORY_EVENT', 'E2E-DEAD', '${payload}', 'FAILED', 16, 'e2e 模拟超限', 'e2e')`);
    sql(`INSERT INTO wms_mq_dead_letter (event_id, event_type, payload, error_msg, retry_count, replayed)
      VALUES ('${deadId}', 'INBOUND_INCREASE', '${payload}', 'e2e 模拟超限', 16, 0)`);
    const txnAllBefore = Number(sqlOne('SELECT COUNT(*) FROM wms_inventory_txn'));
    const dl = await raw('POST', `${INVENTORY_DIRECT}/internal/mq/replay/${deadId}`,
      undefined, internalHeaders());
    assert(dl.json && dl.json.code === 200, `死信重放应成功：${dl.text.slice(0, 160)}`);
    ok(dl.json.data && dl.json.data.replayed === true, 'FAILED 台账行重放应执行 replayed=true');
    ok(dl.json.data.applied === false, '消费幂等表已命中 → applied=false（不重复写库存）');
    eq(sqlOne(`SELECT status FROM wms_mq_message WHERE event_id = '${deadId}'`) === 'CONSUMED' ? 1 : 0,
      1, '重放后台账应转为 CONSUMED');
    eq(sqlOne(`SELECT replayed FROM wms_mq_dead_letter WHERE event_id = '${deadId}'`), 1,
      '死信行应标记 replayed=1');
    eq(Number(sqlOne('SELECT COUNT(*) FROM wms_inventory_txn')), txnAllBefore, '重放幂等不得新增流水');
    sql(`DELETE FROM wms_inventory.wms_mq_consume_log WHERE event_id = '${deadId}';
         DELETE FROM wms_mq_dead_letter WHERE event_id = '${deadId}';
         DELETE FROM wms_mq_message WHERE event_id = '${deadId}';`);
  });

  await step('V2.0-F04 链路与可观测：网关回显 X-Trace-Id、wms-health 全 UP、monitor 指标可读', async () => {
    const echo = await raw('GET', `${GATEWAY}/wms_inbound_order/1001`, undefined,
      { ...HEADERS, 'X-Trace-Id': TRACE_ID });
    ok(echo.headers && echo.headers.get('x-trace-id') === TRACE_ID,
      `网关应回显 X-Trace-Id=${TRACE_ID}，实际 ${echo.headers && echo.headers.get('x-trace-id')}`);

    const health = await raw('GET', `${INVENTORY_DIRECT}/actuator/wms-health`, undefined,
      { 'Content-Type': 'application/json' });
    assert(health.json && health.json.status === 'UP', `wms-health 应 UP：${health.text.slice(0, 160)}`);
    ok(health.json.inventory && health.json.inventory.dbUp === true, '健康聚合：库存库数据源可用');
    eq(health.json.inventory.identityViolations, 0, '健康聚合：恒等式偏离数应为 0');
    ok(health.json.mq && health.json.mq.enabled === true && health.json.mq.consumerUp === true,
      '健康聚合：MQ 已启用且消费端在跑');

    const metrics = await raw('GET', `${INVENTORY_DIRECT}/internal/monitor/metrics`, undefined, internalHeaders());
    assert(metrics.json && metrics.json.code === 200, `指标接口应 200：${metrics.text.slice(0, 160)}`);
    const m = metrics.json.data;
    eq(m.identityViolations, 0, '指标：恒等式偏离数=0');
    ok(typeof m.consumeLogRows === 'number' && m.consumeLogRows >= 3, '指标：消费幂等表行数 >= 3（上架/拣货/波次）');
    ok(typeof m.msgConsumed === 'number' && m.msgConsumed >= 3, '指标：台账 CONSUMED 数 >= 3');
    ok(typeof m.deadLetterRows === 'number' && m.deadLetterRows >= 0, '指标：死信数可读');
    ok(typeof m.msgSent === 'number' && typeof m.msgFailed === 'number' && typeof m.msgDead === 'number',
      '指标：消息状态计数齐全');
  });

  await step('V2.0-F08 网关统一鉴权 + 权限缺省拒绝：无效 token 401、无权限点 403、映射缺失 GET 也 403', async () => {
    const bad = await raw('GET', `${GATEWAY}/wms_inbound_order/1001`, undefined,
      { 'Content-Type': 'application/json', Authorization: 'Bearer e2e-invalid-token' });
    assert(bad.status === 401, `无效 token 网关应直接 401，实际 HTTP ${bad.status}：${bad.text.slice(0, 120)}`);

    // 只插会话、不绑角色菜单的普通用户：perms 为空
    const weakToken = `e2e-weak-${RUN}`;
    sql(`INSERT INTO sys_session (token, username, login_ip, expire_time)
      VALUES ('${weakToken}', 'e2e-noperm-${RUN}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
    const weakHeaders = { 'Content-Type': 'application/json', Authorization: `Bearer ${weakToken}` };

    const reg = await raw('GET', `${GATEWAY}/wms_inbound_order/1001`, undefined, weakHeaders);
    assert(reg.status === 403 || (reg.json && reg.json.code === 403),
      `有业务权限点的 GET 对无权限用户应 403，实际 HTTP ${reg.status}：${reg.text.slice(0, 120)}`);

    const miss = await raw('GET', `${GATEWAY}/system/oper-log/page?pageNum=1&pageSize=1`, undefined, weakHeaders);
    assert(miss.status === 403 || (miss.json && miss.json.code === 403),
      `映射缺失的 GET 不再放行，应 403，实际 HTTP ${miss.status}：${miss.text.slice(0, 120)}`);

    sql(`DELETE FROM sys_session WHERE token = '${weakToken}'`);

    // 超管仍直通（基座 sys 端点未注册权限点，admin 必须可用）
    const admin = await raw('GET', `${GATEWAY}/system/oper-log/page?pageNum=1&pageSize=1`);
    assert(admin.json && admin.json.code === 200, `admin 访问未注册端点应直通：${admin.text.slice(0, 120)}`);
  });

  await step('V2.0-F08 服务间签名：合法放行；同签名重放 / 篡改 / 过期时间戳均 403；/internal/health 免签名', async () => {
    const body = { warehouseId: 1001, ownerId: 1001, skuId: 1001 };
    const signed = internalHeaders('e2e-sign');
    const okRes = await raw('POST', `${INVENTORY_DIRECT}/internal/inventory/fefo-candidates`, body, signed);
    assert(okRes.json && okRes.json.code === 200, `合法签名应 200：${okRes.text.slice(0, 160)}`);

    const dup = await raw('POST', `${INVENTORY_DIRECT}/internal/inventory/fefo-candidates`, body, signed);
    assert(dup.json && dup.json.code === 403, `同一签名重放应 403（nonce 唯一键），实际：${dup.text.slice(0, 160)}`);

    const tampered = internalHeaders('e2e-sign');
    tampered['X-Internal-Signature'] = '0'.repeat(64);
    const tamper = await raw('POST', `${INVENTORY_DIRECT}/internal/inventory/fefo-candidates`, body, tampered);
    assert(tamper.json && tamper.json.code === 403, `签名被篡改应 403，实际：${tamper.text.slice(0, 160)}`);

    const oldTs = String(Date.now() - 10 * 60 * 1000);
    const oldNonce = randomBytes(16).toString('hex');
    const oldCaller = 'e2e-old';
    const oldSig = createHmac('sha256', INTERNAL_TOKEN)
      .update(`${oldCaller}\n${oldTs}\n${oldNonce}`).digest('hex');
    const stale = await raw('POST', `${INVENTORY_DIRECT}/internal/inventory/fefo-candidates`, body, {
      'Content-Type': 'application/json',
      'X-Internal-Token': INTERNAL_TOKEN,
      'X-Internal-Caller': oldCaller,
      'X-Internal-Timestamp': oldTs,
      'X-Internal-Nonce': oldNonce,
      'X-Internal-Signature': oldSig,
    });
    assert(stale.json && stale.json.code === 403, `5 分钟窗口外的时间戳应 403，实际：${stale.text.slice(0, 160)}`);

    const h = await raw('GET', `${INVENTORY_DIRECT}/internal/health`, undefined,
      { 'Content-Type': 'application/json' });
    assert(h.json && h.json.status === 'UP', `/internal/health 应免签名可访问：${h.text.slice(0, 160)}`);
  });

  if (REPORT_FILE) {
    writeFileSync(REPORT_FILE, JSON.stringify({
      run: RUN,
      generatedAt: new Date().toISOString(),
      checks,
      failures,
      passed: failures === 0,
      concurrent,
    }, null, 2), 'utf8');
    console.log(`验收报告已写入 ${REPORT_FILE}`);
  }

  console.log(`\n结果：${checks - failures}/${checks} 断言通过`);
  if (failures) throw new Error(`${failures} 条断言失败`);
}

try {
  await main();
} catch (e) {
  console.error(`\nE2E FAILED: ${e.message}`);
  process.exitCode = 1;
} finally {
  if (!KEEP) {
    try { reset(false); console.log('现场已恢复（seed 数据 + 清除 e2e 写入）'); }
    catch (e) { console.error(`恢复现场失败：${e.message}`); }
  } else {
    console.log('--keep：保留本次结果，下次运行会自动重置');
  }
}
