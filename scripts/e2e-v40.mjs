#!/usr/bin/env node
/**
 * WMS V4.0 规模化与协同智能端到端验证（S8）。
 *
 * 与 e2e-cloud.mjs 独立：使用 2001/2002/2003 三货主专用夹具，结束后清理自身写入，
 * 不触碰 V1.0~V3.3 seed 现场。覆盖 F-01~F-10 与 500 并发防超卖。
 */
import { execFileSync } from 'node:child_process';
import { createHmac, randomBytes } from 'node:crypto';

const GATEWAY = process.env.GATEWAY_URL || 'http://127.0.0.1:8100';
const INVENTORY_DIRECT = process.env.INVENTORY_URL || 'http://127.0.0.1:8145';
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
const INV_DB = process.env.INV_DB || 'wms_inventory';
const INV_TABLES = ['wms_inventory_txn', 'wms_inventory_lock', 'wms_allocation',
  'wms_stocktake_order', 'wms_stocktake_item', 'wms_transfer_order', 'wms_inventory'];
const INTERNAL_TOKEN = process.env.APP_INTERNAL_TOKEN || 'wms-internal';
const RUN = randomBytes(4).toString('hex');
const RID = (a) => `v4-${RUN}-${a}`;
const OWNERS = [2001, 2002, 2003];
const WH = 1001, LOC = 1001, SKU = 1001, BATCH = `V4B-${RUN}`;
const BASE_INV_ID = 950000;
const CONCURRENT_ID = 960001;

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

function qualifyInv(query) {
  let out = String(query);
  for (const t of [...INV_TABLES].sort((a, b) => b.length - a.length)) {
    out = out.replace(new RegExp(`(?<![\\w.])${t}(?![\\w.])`, 'g'), `${INV_DB}.${t}`);
  }
  return out;
}
function sql(query) {
  try {
    const out = execFileSync(MYSQL_BIN,
      [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
        '-e', qualifyInv(query), DB_NAME],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 32 * 1024 * 1024 });
    return out.split('\n').map((l) => l.replace(/\r$/, '')).filter(Boolean).map((l) => l.split('\t'));
  } catch (e) {
    const detail = String(e.stderr || e.message || '').split('\n')
      .filter((l) => l && !l.includes('Using a password')).slice(0, 5).join(' | ');
    throw new Error(`SQL 失败：${detail}\n${String(query).trim().slice(0, 220)}`);
  }
}
function sqlOne(q) { const r = sql(q); return r.length ? r[0][0] : null; }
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
function internalHeaders(caller = 'v4-e2e') {
  const ts = String(Date.now());
  const nonce = randomBytes(16).toString('hex');
  const sig = createHmac('sha256', INTERNAL_TOKEN).update(`${caller}\n${ts}\n${nonce}`).digest('hex');
  return {
    'Content-Type': 'application/json', 'X-Internal-Token': INTERNAL_TOKEN,
    'X-Internal-Caller': caller, 'X-Internal-Timestamp': ts,
    'X-Internal-Nonce': nonce, 'X-Internal-Signature': sig,
  };
}
function signOpen(app, secret) {
  const ts = String(Date.now());
  const nonce = randomBytes(16).toString('hex');
  const sig = createHmac('sha256', secret).update(`${app}\n${ts}\n${nonce}`).digest('hex');
  return {
    'Content-Type': 'application/json', 'X-Open-App': app,
    'X-Open-Timestamp': ts, 'X-Open-Nonce': nonce, 'X-Open-Signature': sig,
  };
}
async function step(name, fn) {
  stepName = name;
  process.stdout.write(`\n[${name}]\n`);
  await fn();
  console.log(`  通过，累计断言 ${checks}`);
}
function issueToken(username, tag) {
  const token = `v4-${RUN}-${tag}`;
  sql(`INSERT INTO sys_session (token, username, login_ip, expire_time)
       VALUES ('${token}', '${username}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  return token;
}
const headersOf = (tok) => ({ 'Content-Type': 'application/json', Authorization: `Bearer ${tok}` });
async function postWith(tok, path, body) { return raw('POST', GATEWAY + path, body, headersOf(tok)); }
async function getWith(tok, path) { return raw('GET', GATEWAY + path, undefined, headersOf(tok)); }

const ADMIN_TOKEN = issueToken('admin', 'admin');
const TOKEN = ADMIN_TOKEN;
const TOK_A = issueToken('owner_a', 'a');
const TOK_B = issueToken('owner_b', 'b');
const TOK_C = issueToken('owner_c', 'c');
let concurrentPrepared = false;

function cleanup() {
  sql(`DELETE FROM sys_session WHERE token LIKE 'v4-${RUN}-%'`);
  sql(`DELETE FROM wms_inventory_txn WHERE ref_order_no LIKE 'V4-${RUN}%'`);
  sql(`DELETE FROM wms_inventory WHERE id >= ${BASE_INV_ID} AND id < ${BASE_INV_ID + 100}`);
  sql(`DELETE FROM wms_inventory WHERE id = ${CONCURRENT_ID}`);
  sql(`DELETE FROM wms_outbox_message WHERE biz_key LIKE 'V4-${RUN}%'`);
  sql(`DELETE FROM wms_dead_letter WHERE biz_key LIKE 'V4-${RUN}%'`);
  sql(`DELETE FROM wms_bill_item WHERE bill_id IN (SELECT id FROM wms_bill WHERE request_id LIKE 'V4-${RUN}%')`);
  sql(`DELETE FROM wms_bill WHERE request_id LIKE 'V4-${RUN}%'`);
  sql(`DELETE FROM wms_putaway_advice WHERE advice_no LIKE 'V4-${RUN}%'`);
  sql(`DELETE FROM wms_qc_hold WHERE hold_no LIKE 'V4-${RUN}%'`);
  sql(`DELETE FROM wms_sn_registry WHERE sn_code LIKE 'SN-${RUN}%'`);
  sql(`DELETE FROM wms_api_call_log WHERE request_id LIKE 'V4-${RUN}%'
       OR (create_by='open-guard' AND owner_id IS NULL AND create_time >= DATE_SUB(NOW(), INTERVAL 3 MINUTE))`);
  sql(`UPDATE wms_open_app SET rate_limit_per_min = 60 WHERE app_code = 'APP-DEMO'`);
  sql(`UPDATE wms_api_app SET rate_limit_per_min = 60 WHERE app_code = 'APP-DEMO'`);
}

async function main() {
  console.log(`WMS V4.0 e2e (${RUN}) 目标：三货主强隔离 / outbox / 离线补传 / 追溯 / 计费 / 建议 / 质检 / 限流 / 500 并发`);

  // ------------------------------------------------------------------
  await step('F-01 三货主同仓同库位同SKU同批次五维独立库存 + 越权强隔离', async () => {
    // 期初库存夹具：与 V1.0 seed 同口径，库存行与期初流水成对插入，保证恒等式
    for (let i = 0; i < OWNERS.length; i++) {
      const owner = OWNERS[i], invId = BASE_INV_ID + i, qty = (i + 1) * 10;
      sql(`INSERT INTO wms_inventory
            (id, warehouse_id, owner_id, sku_id, location_id, batch_no,
             qty_on_hand, qty_allocated, qty_locked, version, updated_at, create_time, deleted)
           VALUES (${invId}, ${WH}, ${owner}, ${SKU}, ${LOC}, '${BATCH}',
                   ${qty}, 0, 0, 0, NOW(), NOW(), 0)
           ON DUPLICATE KEY UPDATE qty_on_hand=${qty}, qty_allocated=0, qty_locked=0, deleted=0`);
      // 货主A 期初流水引用真实入库单，供 F-04 验证供应商→批次链路
      const initRef = owner === 2001 ? 'WMS_IN202600001' : `V4-${RUN}-DOC-${owner}`;
      sql(`INSERT INTO wms_inventory_txn
            (txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
             qty_change, qty_before, qty_after, ref_order_no, remark, created_at, create_time, update_time)
           VALUES ('V4-${RUN}-INIT-${owner}', 'RECEIPT', ${WH}, ${owner}, ${SKU}, ${LOC}, '${BATCH}',
                   ${qty}, 0, ${qty}, '${initRef}', 'V4三货主期初夹具', NOW(), NOW(), NOW())`);
    }
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory WHERE warehouse_id=${WH} AND location_id=${LOC}
      AND sku_id=${SKU} AND batch_no='${BATCH}' AND deleted=0`)), 3,
      '同仓同库位同SKU同批次允许三条不同货主独立库存');
    for (let i = 0; i < OWNERS.length; i++) {
      const owner = OWNERS[i], invId = BASE_INV_ID + i;
      const row = sqlObjects(`SELECT id, owner_id, qty_on_hand, qty_allocated, qty_locked, qty_available
        FROM wms_inventory WHERE id=${invId}`)[0];
      eq(Number(row.owner_id), owner, `货主 ${owner} 库存行归属`);
      eq(Number(row.qty_on_hand), (i + 1) * 10, `货主 ${owner} 在库量`);
      eq(Number(row.qty_available), Number(row.qty_on_hand) - Number(row.qty_allocated) - Number(row.qty_locked),
        `货主 ${owner} 可用量恒等式`);
      const txn = sqlObjects(`SELECT SUM(qty_change) AS delta FROM wms_inventory_txn
        WHERE owner_id=${owner} AND batch_no='${BATCH}' AND deleted=0`)[0];
      eq(Number(txn.delta), Number(row.qty_on_hand), `货主 ${owner} 流水之和=在库量`);
      const lines = sqlObjects(`SELECT qty_before, qty_change, qty_after FROM wms_inventory_txn
        WHERE owner_id=${owner} AND batch_no='${BATCH}' AND deleted=0`);
      for (const l of lines) {
        eq(Number(l.qty_after) - Number(l.qty_before), Number(l.qty_change),
          `货主 ${owner} 逐条流水 qty_after-qty_before=qty_change`);
      }
    }
    // 货主用户查询自动收窄
    const pa = await postWith(TOK_A, '/wms_inventory/v4/owner-scope/page', { pageNum: 1, pageSize: 50 });
    eq(pa.status, 200, 'owner_a 查询自身货主范围 200');
    ok(pa.json.data.records.length > 0, 'owner_a 可见自身库存');
    for (const r of pa.json.data.records) eq(r.ownerId, '2001', 'owner_a 查询结果仅含货主 2001');
    const pb = await postWith(TOK_B, '/wms_inventory/v4/owner-scope/page', { pageNum: 1, pageSize: 50 });
    for (const r of pb.json.data.records) eq(r.ownerId, '2002', 'owner_b 查询结果仅含货主 2002');
    const pc = await postWith(TOK_C, '/wms_inventory/v4/owner-scope/page', { pageNum: 1, pageSize: 50 });
    for (const r of pc.json.data.records) eq(r.ownerId, '2003', 'owner_c 查询结果仅含货主 2003');
    // 越权查询 403、越权写 40001 且库存/流水不变
    const crossQ = await postWith(TOK_A, '/wms_inventory/v4/owner-scope/page', { ownerId: 2002 });
    eq(crossQ.json.code, 403, 'owner_a 直连查询货主 2002 应返回 403 业务码（HTTP 200 契约）');
    const txnBefore = Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE batch_no='${BATCH}'`));
    const crossW = await postWith(TOK_A, '/wms_inventory/v4/outbox/enqueue', {
      ownerId: 2002, eventType: 'V4_CROSS', bizKey: RID('cross'),
    });
    eq(crossW.json.code, 40001, 'owner_a 越权操作货主 2002 应 40001');
    ok(String(crossW.json.msg).includes('无权访问该货主资源'), '越权错误信息');
    const crossQc = await postWith(TOK_A, '/wms_inventory/v4/qc/hold', {
      ownerId: 2002, warehouseId: WH, skuId: SKU, batchNo: BATCH, holdType: 'BATCH_FREEZE',
    });
    eq(crossQc.json.code, 40001, 'owner_a 越权冻结货主 2002 库存应 40001');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE batch_no='${BATCH}'`)), txnBefore,
      '越权写操作不产生库存流水');
    eq(Number(sqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE id=${BASE_INV_ID + 1}`)), 20,
      '越权写操作后货主 2002 库存不变');
  });

  // ------------------------------------------------------------------
  await step('F-02 outbox 本地消息表：幂等入队 / 退避 / 死信 / 人工重放', async () => {
    const okKey = RID('outbox-ok'), deadKey = RID('outbox-dead'), retryKey = RID('outbox-retry');
    const e1 = await api('POST', '/wms_inventory/v4/outbox/enqueue', {
      ownerId: 2001, eventType: 'V4_EVENT', bizKey: okKey, payload: { ok: true },
    }, 'outbox 正常入队');
    eq(e1.duplicated, false, '首次入队非重复');
    eq(e1.status, 'PENDING', '初始 PENDING');
    const e1dup = await api('POST', '/wms_inventory/v4/outbox/enqueue', {
      ownerId: 2001, eventType: 'V4_EVENT', bizKey: okKey, payload: { ok: true },
    }, 'outbox 重复入队');
    eq(e1dup.duplicated, true, '同 event+bizKey 重复入队回放');
    eq(e1dup.id, e1.id, '回放同一消息 ID');
    await api('POST', '/wms_inventory/v4/outbox/enqueue', {
      ownerId: 2001, eventType: 'V4_EVENT', bizKey: deadKey,
      payload: { simulateFail: true }, maxAttempt: 1,
    }, 'outbox 死信夹具入队');
    await api('POST', '/wms_inventory/v4/outbox/enqueue', {
      ownerId: 2001, eventType: 'V4_EVENT', bizKey: retryKey,
      payload: { simulateFail: true }, maxAttempt: 3,
    }, 'outbox 退避夹具入队');
    const c1 = await api('POST', '/wms_inventory/v4/outbox/compensate', { limit: 50 }, '补偿第一轮');
    ok(c1.scanned >= 3, '扫描到三条消息');
    eq(sqlOne(`SELECT status FROM wms_outbox_message WHERE biz_key='${okKey}'`), 'SENT', '正常消息 SENT');
    eq(sqlOne(`SELECT status FROM wms_outbox_message WHERE biz_key='${deadKey}'`), 'DEAD', '超限消息 DEAD');
    eq(sqlOne(`SELECT status FROM wms_outbox_message WHERE biz_key='${retryKey}'`), 'FAILED', '未超限消息 FAILED');
    ok(sqlOne(`SELECT next_retry_at FROM wms_outbox_message WHERE biz_key='${retryKey}'`) !== null,
      '失败消息写入退避时间');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_dead_letter WHERE biz_key='${deadKey}' AND status='OPEN'`)), 1,
      '死信队列写入 1 条 OPEN');
    const dlPage = await api('POST', '/wms_inventory/v4/dead-letter/page', { ownerId: 2001 }, '死信分页');
    ok(dlPage.total >= 1, '死信分页可见');
    const dlId = sqlOne(`SELECT id FROM wms_dead_letter WHERE biz_key='${deadKey}'`);
    // 模拟下游故障已恢复：清除故障注入标记，再人工重放
    sql(`UPDATE wms_outbox_message SET payload='{"recovered":true}' WHERE biz_key='${deadKey}'`);
    const rep = await api('POST', `/wms_inventory/v4/dead-letter/${dlId}/replay`, {}, '死信人工重放');
    eq(rep.status, 'REPLAYED', '死信置 REPLAYED');
    eq(sqlOne(`SELECT status FROM wms_outbox_message WHERE biz_key='${deadKey}'`), 'PENDING',
      '原消息回 PENDING 保留原幂等键');
    const dupReplay = await postWith(TOKEN, `/wms_inventory/v4/dead-letter/${dlId}/replay`, {});
    eq(dupReplay.json.code, 40000, '重复重放被拒绝');
    await api('POST', '/wms_inventory/v4/outbox/compensate', { limit: 50 }, '补偿第二轮');
    eq(sqlOne(`SELECT status FROM wms_outbox_message WHERE biz_key='${deadKey}'`), 'SENT',
      '重放后补偿成功 SENT');
  });

  // ------------------------------------------------------------------
  await step('F-03 PDA 离线队列补传：重复 requestId 200 次命中幂等回放', async () => {
    const rid = RID('offline-receive');
    const resultJson = JSON.stringify({ replayedOffline: true, requestId: rid, action: 'RECEIVE', orderNo: 'IB-DEMO-0001' });
    sql(`INSERT INTO wms_request_log (request_id, action, order_no, result_json, create_time)
         VALUES ('${rid}', 'RECEIVE', 'IB-DEMO-0001', '${resultJson}', NOW())
         ON DUPLICATE KEY UPDATE result_json = VALUES(result_json)`);
    const txnBefore = Number(sqlOne('SELECT COUNT(*) FROM wms_inventory_txn'));
    const invBefore = Number(sqlOne('SELECT SUM(qty_on_hand) FROM wms_inventory'));
    const action = { action: 'RECEIVE', requestId: rid, orderId: 1001, skuBarcode: 'SKU-1001', qty: 1 };
    for (let i = 0; i < 200; i++) {
      const r = await api('POST', '/pda/v4/offline/sync', { actions: [action] }, `离线补传 #${i + 1}`);
      eq(r.total, 1, `补传 #${i + 1} 总数`);
      eq(r.replayed, 1, `补传 #${i + 1} 命中幂等回放`);
      eq(r.failed, 0, `补传 #${i + 1} 零失败`);
      eq(r.results[0].status, 'REPLAYED', `补传 #${i + 1} 状态 REPLAYED`);
    }
    eq(Number(sqlOne('SELECT COUNT(*) FROM wms_inventory_txn')), txnBefore, '200 次补传不新增流水');
    eq(Number(sqlOne('SELECT SUM(qty_on_hand) FROM wms_inventory')), invBefore, '200 次补传不改变库存');
    const bad = await api('POST', '/pda/v4/offline/sync', {
      actions: [{ action: 'UNKNOWN', requestId: RID('bad') }],
    }, '离线非法动作');
    eq(bad.failed, 1, '非法动作进入 failed 不静默丢弃');
    ok(String(bad.results[0].error).includes('未知作业类型'), '失败原因明确');
  });

  // ------------------------------------------------------------------
  await step('F-04 全链路批次正反向追溯与 SN 唯一约束', async () => {
    const fwd = await api('POST', '/wms_inventory/v4/trace/forward',
      { ownerId: 2001, batchNo: BATCH }, '正向追溯');
    eq(fwd.brokenChain, false, '正向追溯不断链');
    eq(fwd.nodes.length, 1, '正向追溯节点数');
    eq(fwd.nodes[0].qtyChange, 10, '正向追溯数量');
    // 构造真实出库流水，供反向追溯按出库批次反查上游入库与供应商
    const outTxn = await raw('POST', `${INVENTORY_DIRECT}/internal/inventory/decrease`, {
      inventoryId: BASE_INV_ID, qty: 2, txnType: 'PICK',
      refNo: 'WMS_OU202600001', remark: 'V4 全链路追溯出库夹具',
    }, internalHeaders());
    eq(outTxn.json.code, 200, '出库追溯夹具流水写入成功');
    const fwd2 = await api('POST', '/wms_inventory/v4/trace/forward',
      { ownerId: 2001, batchNo: BATCH }, '全链路正向追溯（含出入库单据）');
    ok(fwd2.suppliers.some((s) => String(s).includes('WMS_IN202600001')), '正向追溯命中供应商入库单');
    eq(fwd2.nodes.find((n) => n.docType === 'INBOUND').supplierId, '31', '正向追溯还原供应商 ID');
    eq(fwd2.nodes.find((n) => n.docType === 'OUTBOUND').customerId, '70', '正向追溯还原客户 ID');
    const bwd = await api('POST', '/wms_inventory/v4/trace/backward',
      { ownerId: 2001, batchNo: BATCH }, '反向追溯');
    eq(bwd.brokenChain, false, '反向追溯不断链');
    eq(bwd.materialBatches[0].batchNo, BATCH, '反查领用批次');
    eq(bwd.materialBatches[0].outboundOrderNo, 'WMS_OU202600001', '反查出库单号');
    ok(bwd.materialBatches[0].upstreamNodes.length >= 1, '反查还原上游入库单与供应商');
    const recall = await raw('GET', `${GATEWAY}/wms_inventory/v4/trace/recall-export?ownerId=2001&batchNo=${BATCH}`);
    eq(recall.status, 200, '召回清单导出 200');
    ok(recall.text.includes(BATCH) && recall.text.includes('V4-'), '召回清单含批次与流水');
    const sn = `SN-${RUN}-0001`;
    const s1 = await api('POST', '/wms_inventory/v4/sn/register', {
      snCode: sn, ownerId: 2001, skuId: SKU, warehouseId: WH, locationId: LOC, batchNo: BATCH, docNo: 'IB-DEMO-0001',
    }, 'SN 登记');
    eq(s1.status, 'IN_STOCK', 'SN 初始 IN_STOCK');
    const s2 = await postWith(TOKEN, '/wms_inventory/v4/sn/register', {
      snCode: sn, ownerId: 2002, skuId: SKU, warehouseId: WH,
    });
    eq(s2.json.code, 40000, '重复 SN 注册被唯一约束拦截');
    ok(String(s2.json.msg).includes('序列号已存在'), '重复 SN 错误文案');
    const sd = await api('GET', `/wms_inventory/v4/sn/${sn}`, undefined, 'SN 详情');
    eq(sd.ownerId, '2001', 'SN 归属货主 2001');
    const sp = await api('POST', '/wms_inventory/v4/sn/page', { ownerId: 2001 }, 'SN 分页');
    ok(sp.total >= 1, 'SN 分页可见');
  });

  // ------------------------------------------------------------------
  await step('F-05 多货主计费账单：流水/快照口径、幂等、确认与冲红重出', async () => {
    const start = '2026-01-01', end = '2026-12-31';
    const reqId = RID('bill-a');
    const b1 = await api('POST', '/wms_inventory/v4/billing/generate', {
      ownerId: 2001, periodStart: start, periodEnd: end, requestId: reqId,
    }, '货主A 生成账单');
    eq(b1.duplicated, false, '首次出账');
    eq(b1.ownerId, '2001', '账单归属货主A');
    ok(b1.items.length >= 3, '按规则列转行生成多条明细');
    for (const it of b1.items) {
      eq(Number(it.amount), Number((Number(it.qty_days) * Number(it.unit_price)).toFixed(2)),
        `明细 ${it.fee_type} 金额=计费量×单价`);
      ok(String(it.source_ref).includes('快照') || String(it.source_ref).includes('流水') || String(it.source_ref).includes('固定'),
        `明细 ${it.fee_type} 口径来源来自流水/快照`);
    }
    const totalCalc = b1.items.reduce((s, it) => s + Number(it.amount), 0);
    eq(Number(b1.totalAmount), Number(totalCalc.toFixed(2)), '账单总额=明细之和');
    const b1dup = await api('POST', '/wms_inventory/v4/billing/generate', {
      ownerId: 2001, periodStart: start, periodEnd: end, requestId: reqId,
    }, '同 requestId 重复出账');
    eq(b1dup.duplicated, true, '重复出账回放原账单');
    eq(b1dup.id, b1.id, '重复出账账单ID一致');
    const b1period = await api('POST', '/wms_inventory/v4/billing/generate', {
      ownerId: 2001, periodStart: start, periodEnd: end, requestId: RID('bill-a-2'),
    }, '同货主同账期重复出账');
    eq(b1period.duplicated, true, '同货主×账期唯一约束挡重复');
    const bB = await api('POST', '/wms_inventory/v4/billing/generate', {
      ownerId: 2002, periodStart: start, periodEnd: end, requestId: RID('bill-b'),
    }, '货主B 生成账单');
    eq(bB.ownerId, '2002', '货主B 独立出账');
    ok(Number(bB.totalAmount) >= 0, '货主B 账单金额非负');
    // 越权出账
    const crossBill = await postWith(TOK_A, '/wms_inventory/v4/billing/generate', {
      ownerId: 2003, periodStart: start, periodEnd: end, requestId: RID('bill-cross'),
    });
    eq(crossBill.json.code, 40001, 'owner_a 不得为货主C 出账');
    const conf = await api('POST', `/wms_inventory/v4/billing/${b1.id}/confirm`, {}, '账单确认');
    eq(conf.status, 'CONFIRMED', '账单确认成功');
    const voided = await api('POST', `/wms_inventory/v4/billing/${b1.id}/void`, {}, '账单冲红');
    eq(voided.status, 'VOID', '账单冲红成功');
    const reissue = await api('POST', '/wms_inventory/v4/billing/generate', {
      ownerId: 2001, periodStart: start, periodEnd: end, requestId: RID('bill-a-reissue'),
    }, '冲红后重出账单');
    eq(reissue.duplicated, false, '冲红后同账期可重出');
    eq(reissue.status, 'DRAFT', '重出账单为 DRAFT');
    const exp = await raw('GET', `${GATEWAY}/wms_inventory/v4/billing/${reissue.id}/export`);
    eq(exp.status, 200, '账单明细导出 200');
    ok(exp.text.includes('计费项') && exp.text.includes('仓储费'), '导出含计费项表头与仓储费');
  });

  // ------------------------------------------------------------------
  await step('F-06 上架/补货建议与人工覆盖审计（不自动改库存）', async () => {
    const invBefore = Number(sqlOne('SELECT SUM(qty_on_hand) FROM wms_inventory'));
    const a = await api('POST', '/wms_inventory/v4/advice/generate', {
      ownerId: 2001, warehouseId: WH, skuId: SKU, qty: 5, adviceType: 'PUTAWAY',
    }, '生成上架建议');
    eq(a.status, 'SUGGESTED', '建议初始 SUGGESTED');
    eq(a.inventoryChanged, false, '建议不改库存');
    eq(Number(sqlOne('SELECT SUM(qty_on_hand) FROM wms_inventory')), invBefore, '生成建议后库存不变');
    // 选一个与推荐库位不同的实际库位，保证走「人工覆盖」分支
    const overrideLoc = String(a.suggestedLocationId) === '1002' ? '1003' : '1002';
    const noReason = await postWith(TOKEN, `/wms_inventory/v4/advice/${a.id}/confirm`,
      { actualLocationId: overrideLoc });
    eq(noReason.json.code, 40000, '覆盖建议库位未填原因应拒绝');
    const confirmed = await api('POST', `/wms_inventory/v4/advice/${a.id}/confirm`,
      { actualLocationId: overrideLoc, overrideReason: '现场通道临时占用' }, '人工覆盖确认');
    eq(confirmed.status, 'OVERRIDDEN', '覆盖后置 OVERRIDDEN');
    eq(confirmed.overrideReason, '现场通道临时占用', '覆盖原因落库');
    eq(confirmed.inventoryChanged, false, '确认建议仍不直接改库存');
    eq(sqlOne(`SELECT override_reason FROM wms_putaway_advice WHERE id=${a.id}`), '现场通道临时占用', '覆盖原因持久化');
  });

  // ------------------------------------------------------------------
  await step('F-07 开放 API 限流 429 与调用日志；/internal/** 不受影响', async () => {
    const limitBackup = sqlOne(`SELECT rate_limit_per_min FROM wms_api_app WHERE app_code='APP-DEMO'`);
    // 清除近 2 分钟限流窗口内的开放调用日志，避免上一轮 e2e 计数污染本轮用例
    sql(`DELETE FROM wms_api_call_log WHERE app_code='APP-DEMO' AND create_by='open-guard'
         AND owner_id IS NULL AND create_time >= DATE_SUB(NOW(), INTERVAL 2 MINUTE)`);
    sql(`UPDATE wms_api_app SET rate_limit_per_min = 2 WHERE app_code='APP-DEMO'`);
    try {
      for (let i = 0; i < 2; i++) {
        const r = await raw('GET', `${GATEWAY}/open/api/v1/events`, undefined, signOpen('APP-DEMO', 'sk-demo-secret'));
        eq(r.status, 200, `开放 API 第 ${i + 1} 次调用通过`);
      }
      const over = await raw('GET', `${GATEWAY}/open/api/v1/events`, undefined, signOpen('APP-DEMO', 'sk-demo-secret'));
      eq(over.status, 429, '超过每分钟上限返回 HTTP 429');
      eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_api_call_log WHERE app_code='APP-DEMO' AND status_code=429`)) >= 1, 1,
        '429 调用写入 wms_api_call_log');
      const noApp = await raw('GET', `${GATEWAY}/open/api/v1/events`);
      ok(noApp.json && noApp.json.code !== 200, '缺少应用标识被验签器拒绝（沿用 V3.3 HTTP 200 + 业务码契约）');
      const internal = await raw('POST', `${INVENTORY_DIRECT}/internal/v4/outbox/compensate`, {}, internalHeaders());
      assert(internal.status === 200 || internal.status === 404,
        `内网 /internal/** 不受开放限流影响（HTTP ${internal.status}）`);
    } finally {
      sql(`UPDATE wms_api_app SET rate_limit_per_min = ${limitBackup} WHERE app_code='APP-DEMO'`);
    }
  });

  // ------------------------------------------------------------------
  await step('F-08/F-10 多维看板与货主级审计口径同源', async () => {
    const d = await api('GET', '/wms_inventory/v4/dashboard/owner?ownerId=2001', undefined, '货主A 看板');
    ok(String(d.caliber).includes('快照'), '看板口径同源声明');
    const snap = sqlObjects(`SELECT SUM(qty_on_hand) AS onHand, SUM(qty_allocated) AS allocated,
      SUM(qty_locked) AS locked, SUM(qty_available) AS available
      FROM wms_inventory WHERE deleted=0 AND owner_id=2001`)[0];
    eq(Number(d.summary.onHand), Number(snap.onHand), '看板在库量=快照聚合');
    eq(Number(d.summary.allocated), Number(snap.allocated), '看板已分配=快照聚合');
    eq(Number(d.summary.locked), Number(snap.locked), '看板冻结=快照聚合');
    eq(Number(d.summary.available), Number(snap.available), '看板可用=快照聚合');
    const pa = await getWith(TOK_A, '/wms_inventory/v4/dashboard/owner?ownerId=2002');
    eq(pa.json.code, 403, 'owner_a 下钻货主B 看板应返回 403 业务码');
    const audit = await api('POST', '/wms_inventory/v4/audit/page', { ownerId: 2001 }, '货主审计检索');
    ok(audit.total >= 1, '货主A 审计有记录');
  });

  // ------------------------------------------------------------------
  await step('F-09 质检冻结/解冻审批走库存唯一入口', async () => {
    const invId = BASE_INV_ID;
    const before = Number(sqlOne(`SELECT qty_locked FROM wms_inventory WHERE id=${invId}`));
    const beforeAvail = Number(sqlOne(`SELECT qty_available FROM wms_inventory WHERE id=${invId}`));
    const hold = await api('POST', '/wms_inventory/v4/qc/hold', {
      ownerId: 2001, warehouseId: WH, skuId: SKU, batchNo: BATCH, holdType: 'QC_FAIL', reason: '抽检不合格',
    }, '质检不合格冻结');
    eq(hold.status, 'ACTIVE', '冻结单 ACTIVE');
    eq(hold.approveStatus, 'PENDING', '待审批');
    eq(hold.lockedQty, beforeAvail, '冻结锁定当前全部可用量');
    eq(Number(sqlOne(`SELECT qty_locked FROM wms_inventory WHERE id=${invId}`)), before + beforeAvail,
      '库存 qty_locked 增加本次锁定可用量');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no='${hold.holdNo}' AND txn_type='LOCK'`)), 1,
      '产生 1 条 LOCK 流水（唯一入口）');
    const dup = await postWith(TOKEN, '/wms_inventory/v4/qc/hold', {
      ownerId: 2001, warehouseId: WH, skuId: SKU, batchNo: BATCH, holdType: 'QC_FAIL',
    });
    eq(dup.json.code, 40000, '同批次同类型重复冻结被拒绝');
    const appro = await api('POST', `/wms_inventory/v4/qc/approve/${hold.id}`, { approved: true }, '批准解冻');
    eq(appro.status, 'RELEASED', '解冻后 RELEASED');
    eq(Number(sqlOne(`SELECT qty_locked FROM wms_inventory WHERE id=${invId}`)), before,
      '解冻后 qty_locked 精确恢复');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no='${hold.holdNo}' AND txn_type='UNLOCK'`)), 1,
      '产生 1 条 UNLOCK 流水');
    const expLock = await api('POST', '/wms_inventory/v4/qc/expiry-lock', { days: 30 }, '临期自动锁定');
    ok(Number(expLock.scanned) >= 0 && Number(expLock.created) >= 0, '临期扫描幂等执行');
  });

  // ------------------------------------------------------------------
  await step('F-10 500 并发各扣 1 件（初始100）：成功100/拒绝400/流水100/无负数', async () => {
    sql(`DELETE FROM wms_inventory_txn WHERE ref_order_no LIKE 'V4-${RUN}-CONCURRENT-%'`);
    sql(`INSERT INTO wms_inventory
          (id, warehouse_id, owner_id, sku_id, location_id, batch_no,
           qty_on_hand, qty_allocated, qty_locked, version, updated_at, create_time, deleted)
         VALUES (${CONCURRENT_ID}, 1001, 1001, 1001, 1002, 'V4CONCURRENT',
                 100, 0, 0, 0, NOW(), NOW(), 0)
         ON DUPLICATE KEY UPDATE qty_on_hand=100, qty_allocated=0, qty_locked=0, deleted=0`);
    concurrentPrepared = true;
    const N = 500;
    const tasks = Array.from({ length: N }, (_, i) =>
      raw('POST', `${INVENTORY_DIRECT}/internal/inventory/decrease`, {
        inventoryId: CONCURRENT_ID, qty: 1, txnType: 'PICK',
        refNo: `V4-${RUN}-CONCURRENT-${i}`, remark: 'V4 500并发防超卖',
      }, internalHeaders()));
    const results = await Promise.all(tasks);
    const succeeded = results.filter((r) => r.json && r.json.code === 200);
    const rejected = results.filter((r) => !r.json || r.json.code !== 200);
    eq(succeeded.length, 100, '500 并发恰好成功 100 次');
    eq(rejected.length, 400, '500 并发恰好拒绝 400 次');
    for (const r of rejected) {
      ok(String(r.json?.msg || '').includes('库存不足'), `拒绝原因均为库存不足：${r.text.slice(0, 80)}`);
    }
    const row = sqlObjects(`SELECT qty_on_hand, qty_available FROM wms_inventory WHERE id=${CONCURRENT_ID}`)[0];
    eq(Number(row.qty_on_hand), 0, '并发后在库量 0');
    eq(Number(row.qty_available), 0, '并发后可用量 0');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no LIKE 'V4-${RUN}-CONCURRENT-%'`)), 100,
      '并发流水恰好 100 条');
    ok(Number(row.qty_on_hand) >= 0, '无负数');
  });

  console.log(`\nV4.0 结果：${checks - failures}/${checks} 断言通过`);
  if (failures) throw new Error(`${failures} 条断言失败`);
}

try { await main(); }
catch (e) { console.error(`\nV4.0 E2E FAILED: ${e.message}`); process.exitCode = 1; }
finally {
  try { cleanup(); console.log('V4.0 夹具已清理'); }
  catch (e) { console.error(`V4.0 清理失败：${e.message}`); }
}
