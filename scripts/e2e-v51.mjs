#!/usr/bin/env node
/**
 * WMS V5.1 退货与逆向物流闭环端到端验证（S8）。
 *
 * 与 e2e-cloud / e2e-v40 / e2e-v41 独立：夹具前缀 `V51-<run>`，自建自清，不触碰 V1.0~V4.1 seed 现场。
 * 覆盖：F-01 原因码与 meta / F-02 预约与幂等 / F-03 审核拒绝取消 / F-04 独立退货收货 /
 *       F-05 质检判定 / F-06 分流上架与冻结 / F-07 报废 / F-08 换货 /
 *       F-09 逆向追溯与原因码报表 / F-10 货主强隔离 / 库存守恒恒等式。
 */
import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';

const GATEWAY = process.env.GATEWAY_URL || 'http://127.0.0.1:8100';
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
const INV_DB = process.env.INV_DB || 'wms_inventory';
const INV_TABLES = ['wms_inventory', 'wms_inventory_txn', 'wms_request_log',
  'wms_return_reason', 'wms_return_request', 'wms_return_receipt', 'wms_return_disposal'];
const RUN = randomBytes(3).toString('hex');
const RID = (a) => `v51-${RUN}-${a}`;

const WH = 4201, LOC_GOOD = 420101, LOC_BAD = 420102, SKU = 1;
const OWNER_A = 2001, OWNER_B = 2002;
const BATCH = `V51-${RUN}`;
const REASON_SCRAP = 'QUALITY_FAIL', REASON_GOOD = 'DAMAGED';

let checks = 0, failures = 0, stepName = '';
let TOKEN, TOK_A, TOK_B;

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
    throw new Error(`SQL 失败：${detail}\n${String(query).trim().slice(0, 220)}`);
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
    return { status: res.status, json, text };
  } finally { clearTimeout(t); }
}
async function api(method, path, body, label) {
  const r = await raw(method, GATEWAY + path, body);
  assert(r.status === 200, `${label || path} HTTP ${r.status}：${r.text.slice(0, 160)}`);
  assert(r.json && r.json.code === 200, `${label || path} 业务码非 200：${r.text.slice(0, 160)}`);
  return r.json.data;
}
async function apiFail(method, path, body, code, label) {
  const r = await raw(method, GATEWAY + path, body);
  assert(r.status === 200, `${label || path} 应 HTTP 200（业务异常契约），实际 ${r.status}：${r.text.slice(0, 160)}`);
  assert(r.json && r.json.code === code,
    `${label || path} 应业务码 ${code}，实际 ${r.json && r.json.code}：${r.text.slice(0, 200)}`);
  return r.json;
}
async function postWith(token, path, body) {
  return raw('POST', GATEWAY + path, body, { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` });
}
async function getWith(token, path) {
  return raw('GET', GATEWAY + path, undefined, { Authorization: `Bearer ${token}` });
}
async function step(name, fn) {
  stepName = name;
  process.stdout.write(`\n[${name}]\n`);
  await fn();
  console.log(`  通过，累计断言 ${checks}`);
}

function issueToken(username, tag) {
  const token = `v51-${RUN}-${tag}`;
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${token}', '${username}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  return token;
}

function cleanup() {
  sql(`DELETE FROM wms_return_disposal WHERE batch_no = '${BATCH}'`);
  sql(`DELETE FROM wms_return_receipt WHERE batch_no = '${BATCH}'`);
  sql(`DELETE FROM wms_return_request WHERE batch_no = '${BATCH}'`);
  sql(`DELETE FROM wms_inventory_txn WHERE batch_no = '${BATCH}' AND owner_id IN (${OWNER_A}, ${OWNER_B})`);
  sql(`DELETE FROM wms_request_log WHERE action LIKE 'RETURN_%' AND request_id LIKE 'v51-${RUN}-%'`);
  sql(`DELETE FROM wms_inventory WHERE batch_no = '${BATCH}' AND owner_id IN (${OWNER_A}, ${OWNER_B})`);
  sqlRaw(`DELETE FROM sys_session WHERE token LIKE 'v51-${RUN}-%'`);
}

function createBody(extra = {}) {
  return {
    ownerId: OWNER_A, sourceOrderNo: `${BATCH}-OUT-01`, returnType: 'CUSTOMER_RETURN',
    warehouseId: WH, skuId: SKU, batchNo: BATCH, planQty: 100,
    reasonCode: REASON_SCRAP, reasonNote: '逆向闭环自动验收',
    goodLocationId: LOC_GOOD, badLocationId: LOC_BAD,
    ...extra
  };
}
function invRow(ownerId, locationId) {
  const rows = sqlObjects(`SELECT * FROM wms_inventory WHERE deleted=0 AND owner_id=${ownerId}
      AND warehouse_id=${WH} AND sku_id=${SKU} AND location_id=${locationId} AND batch_no='${BATCH}' LIMIT 1`);
  return rows[0] || null;
}
function txnRows(receiptNo, txnType) {
  return sqlObjects(`SELECT * FROM wms_inventory_txn WHERE deleted=0 AND txn_type='${txnType}'
      AND ref_order_no='${receiptNo}' ORDER BY id ASC`);
}

async function main() {
  cleanup();
  // 坑库 #31：token 必须在夹具之后签发，避免被 cleanup() 误删导致首个接口 401
  TOKEN = issueToken('admin', 'admin');
  TOK_A = issueToken('owner_a', 'a');
  TOK_B = issueToken('owner_b', 'b');

  await step('F-01 元数据与原因码字典', async () => {
    const m = await api('GET', '/wms_inventory/v51/meta');
    eq(m.reasons.length, 8, '8 条退货原因码');
    ok(m.reasons.some((r) => r.reasonCode === REASON_SCRAP), '包含质量不合格原因码');
    ok(m.owners.some((o) => String(o.id) === String(OWNER_A)), '货主下拉含 2001');
    ok(m.locations.some((l) => String(l.id) === String(LOC_GOOD)), '库位下拉含良品库位');
    const aMeta = await getWith(TOK_A, '/wms_inventory/v51/meta');
    eq(aMeta.json.code, 200, '货主 A 可读 meta');
    ok((aMeta.json.data.owners || []).every((o) => String(o.id) === String(OWNER_A)), '货主 A 仅见授权货主');
  });

  // ---------- 预约 ----------
  let rmaGood, rmaScrap, rmaDamaged, rmaReject, rmaCancel;
  await step('F-02 退货预约创建、必填校验与幂等', async () => {
    const missing = await apiFail('POST', '/wms_inventory/v51/request/create', { ownerId: OWNER_A }, 40001, '缺必填');
    ok(String(missing.msg || '').includes('sourceOrderNo'), '提示 sourceOrderNo 必填');
    await apiFail('POST', '/wms_inventory/v51/request/create', createBody({ reasonCode: 'NO_SUCH_CODE' }),
      40001, '非法原因码');
    await apiFail('POST', '/wms_inventory/v51/request/create', createBody({ planQty: 0 }), 40001, '数量必须大于 0');
    await apiFail('POST', '/wms_inventory/v51/request/create', createBody({ returnType: 'UNKNOWN' }),
      40001, '非法退货类型');

    rmaGood = await api('POST', '/wms_inventory/v51/request/create',
      createBody({ sourceOrderNo: `${BATCH}-OUT-GOOD`, reasonCode: 'DAMAGED', planQty: 60, requestId: RID('good') }),
      '创建良品预约');
    eq(rmaGood.status, 'CREATED', '良品预约初始 CREATED');
    ok(/^RMA\d+/.test(rmaGood.rmaNo), 'RMA 单号格式');
    eq(rmaGood.ownerId, String(OWNER_A), 'Long 货主 ID 字符串下发');
    const replay = await api('POST', '/wms_inventory/v51/request/create',
      createBody({ sourceOrderNo: `${BATCH}-OUT-GOOD`, reasonCode: 'DAMAGED', planQty: 60, requestId: RID('good') }),
      '重复 requestId 幂等重放');
    eq(replay.rmaNo, rmaGood.rmaNo, '幂等返回同一张预约单');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_return_request WHERE rma_no='${rmaGood.rmaNo}'`), 1, '幂等不重复建单');

    rmaScrap = await api('POST', '/wms_inventory/v51/request/create',
      createBody({ sourceOrderNo: `${BATCH}-OUT-SCRAP`, reasonCode: REASON_SCRAP, planQty: 40 }), '创建报废预约');
    rmaDamaged = await api('POST', '/wms_inventory/v51/request/create',
      createBody({ sourceOrderNo: `${BATCH}-OUT-DAMAGED`, reasonCode: 'SPEC_MISMATCH', planQty: 30 }), '创建不良品预约');
    rmaReject = await api('POST', '/wms_inventory/v51/request/create',
      createBody({ sourceOrderNo: `${BATCH}-OUT-REJECT`, planQty: 10 }), '创建拒绝预约');
    rmaCancel = await api('POST', '/wms_inventory/v51/request/create',
      createBody({ sourceOrderNo: `${BATCH}-OUT-CANCEL`, planQty: 10 }), '创建取消预约');
    const page = await api('POST', '/wms_inventory/v51/request/page', { pageNum: 1, pageSize: 20, rmaNo: rmaGood.rmaNo });
    eq(page.total, 1, '预约按 RMA 号查询命中 1 条');
    eq(page.records[0].id, rmaGood.id, '预约详情 ID 字符串一致');
    const detail = await api('GET', `/wms_inventory/v51/request/${rmaGood.id}`);
    eq(detail.rmaNo, rmaGood.rmaNo, '预约详情一致');
  });

  await step('F-03 预约审核 / 拒绝 / 取消与状态守卫', async () => {
    await apiFail('POST', '/wms_inventory/v51/request/reject', { id: rmaReject.id }, 40001, '拒绝原因必填');
    eq((await api('POST', '/wms_inventory/v51/request/reject', { id: rmaReject.id, closeReason: '重复申请' })).status,
      'REJECTED', '拒绝生效');
    eq((await api('POST', '/wms_inventory/v51/request/cancel', { id: rmaCancel.id })).status,
      'CANCELLED', '取消生效');
    for (const r of [rmaGood, rmaScrap, rmaDamaged]) {
      eq((await api('POST', '/wms_inventory/v51/request/approve', { id: r.id })).status, 'APPROVED', `${r.rmaNo} 审核通过`);
    }
    await apiFail('POST', '/wms_inventory/v51/request/approve', { id: rmaGood.id }, 40001, '重复审核被拒');
    await apiFail('POST', '/wms_inventory/v51/request/cancel', { id: rmaReject.id }, 40001, '已拒绝不能取消');
    const inboundBefore = Number(sqlRawOne('SELECT COUNT(*) FROM wms_inbound_order'));
    await apiFail('POST', '/wms_inventory/v51/receipt/create',
      { rmaNo: rmaReject.rmaNo, receivedQty: 5 }, 40001, '已拒绝预约不能收货');
    eq(Number(sqlRawOne('SELECT COUNT(*) FROM wms_inbound_order')), inboundBefore, '预约/拒绝不污染采购入库单');
  });

  // ---------- 收货 + 质检 + 上架 ----------
  const receipts = {};
  await step('F-04 / F-05 独立退货收货与质检判定', async () => {
    const inboundBefore = Number(sqlRawOne('SELECT COUNT(*) FROM wms_inbound_order'));
    await apiFail('POST', '/wms_inventory/v51/receipt/create',
      { rmaNo: rmaGood.rmaNo, receivedQty: 61 }, 40001, '实收超计划被拒');
    receipts.good = await api('POST', '/wms_inventory/v51/receipt/create',
      { rmaNo: rmaGood.rmaNo, receivedQty: 60, goodLocationId: LOC_GOOD, badLocationId: LOC_BAD }, '良品收货');
    receipts.scrap = await api('POST', '/wms_inventory/v51/receipt/create',
      { rmaNo: rmaScrap.rmaNo, receivedQty: 40, goodLocationId: LOC_GOOD, badLocationId: LOC_BAD }, '报废收货');
    receipts.damaged = await api('POST', '/wms_inventory/v51/receipt/create',
      { rmaNo: rmaDamaged.rmaNo, receivedQty: 30, goodLocationId: LOC_GOOD, badLocationId: LOC_BAD }, '不良品收货');
    eq(Number(sqlRawOne('SELECT COUNT(*) FROM wms_inbound_order')), inboundBefore, '退货收货不写采购入库单');
    eq(sqlOne(`SELECT status FROM wms_return_request WHERE rma_no='${rmaGood.rmaNo}'`), 'RECEIVED', '预约推进至 RECEIVED');
    await apiFail('POST', '/wms_inventory/v51/receipt/create',
      { rmaNo: rmaGood.rmaNo, receivedQty: 1 }, 40001, '重复收货被拒');

    await apiFail('POST', '/wms_inventory/v51/receipt/qc', { id: receipts.good.id, qcResult: 'WRONG' },
      40001, '非法质检结果被拒');
    eq((await api('POST', '/wms_inventory/v51/receipt/qc',
      { id: receipts.good.id, qcResult: 'GOOD', qcNote: '可二次销售' })).qcResult, 'GOOD', '良品质检');
    eq((await api('POST', '/wms_inventory/v51/receipt/qc',
      { id: receipts.scrap.id, qcResult: 'SCRAP', qcNote: '破损严重' })).qcResult, 'SCRAP', '待报废质检');
    eq((await api('POST', '/wms_inventory/v51/receipt/qc',
      { id: receipts.damaged.id, qcResult: 'DAMAGED', qcNote: '外观划伤' })).qcResult, 'DAMAGED', '不良品质检');
    await apiFail('POST', '/wms_inventory/v51/receipt/qc', { id: receipts.good.id, qcResult: 'GOOD' },
      40001, '重复质检被拒');
    const rpage = await api('POST', '/wms_inventory/v51/receipt/page',
      { pageNum: 1, pageSize: 20, ownerId: OWNER_A, rmaNo: rmaGood.rmaNo });
    eq(rpage.total, 1, '按 RMA 号分页命中 1 条收货单');
    eq(rpage.records[0].receiptNo, receipts.good.receiptNo, '分页返回的收货单号一致');
    const rdetail = await api('GET', `/wms_inventory/v51/receipt/${receipts.good.id}`);
    eq(rdetail.receiptNo, receipts.good.receiptNo, '收货单详情一致');
  });

  await step('F-06 分流上架：RETURN_IN 与 QC_FAIL 冻结', async () => {
    const pGood = await api('POST', '/wms_inventory/v51/receipt/putaway', { id: receipts.good.id }, '良品上架');
    eq(pGood.status, 'PUTAWAY', '良品收货单 PUTAWAY');
    eq(pGood.lockedQty, '0', '良品无冻结');
    const invGood = invRow(OWNER_A, LOC_GOOD);
    ok(invGood, '良品库存行已生成');
    eq(invGood.qty_on_hand, 60, '良品在库量 60');
    eq(invGood.qty_locked, 0, '良品冻结量 0');
    eq(txnRows(receipts.good.receiptNo, 'RETURN_IN').length, 1, '良品 RETURN_IN 流水 1 条');

    const pScrap = await api('POST', '/wms_inventory/v51/receipt/putaway', { id: receipts.scrap.id }, '待报废上架');
    eq(pScrap.lockedQty, '40', '待报废冻结 40');
    const invBad = invRow(OWNER_A, LOC_BAD);
    eq(invBad.qty_on_hand, 40, '不良库位在库量 40（良品与不良品分流）');
    eq(invBad.qty_locked, 40, '不良库位冻结量 40');
    eq(txnRows(receipts.scrap.receiptNo, 'RETURN_IN').length, 1, '待报废 RETURN_IN 流水 1 条');
    eq(txnRows(receipts.scrap.receiptNo, 'LOCK').length, 1, '待报废 QC_FAIL LOCK 流水 1 条');

    await api('POST', '/wms_inventory/v51/receipt/putaway', { id: receipts.damaged.id }, '不良品上架');
    eq(invRow(OWNER_A, LOC_BAD).qty_on_hand, 70, '不良库位累计 40+30=70');
    eq(invRow(OWNER_A, LOC_BAD).qty_locked, 70, '不良库位全部冻结');
    await apiFail('POST', '/wms_inventory/v51/receipt/putaway', { id: receipts.good.id },
      40001, '重复上架被拒');
  });

  // ---------- 报废 / 换货 ----------
  await step('F-07 / F-08 报废与换货处置（UNLOCK + SCRAP_OUT / EXCHANGE_OUT）', async () => {
    await apiFail('POST', '/wms_inventory/v51/disposal/create',
      { receiptId: receipts.good.id, disposalType: 'SCRAP', qty: 60 }, 40001, '良品不能直接报废');
    await apiFail('POST', '/wms_inventory/v51/disposal/create',
      { receiptId: receipts.scrap.id, disposalType: 'EXCHANGE', qty: 40 }, 40001, '不良品不能换货');
    await apiFail('POST', '/wms_inventory/v51/disposal/create',
      { receiptId: receipts.scrap.id, disposalType: 'SCRAP', qty: 41 }, 40001, '报废超上架量被拒');

    const d1 = await api('POST', '/wms_inventory/v51/disposal/create',
      { receiptId: receipts.scrap.id, disposalType: 'SCRAP', qty: 40, reason: '质检判定报废' }, '报废处置');
    eq(d1.txnType, 'SCRAP_OUT', '报废流水类型');
    eq(txnRows(receipts.scrap.receiptNo, 'UNLOCK').length, 1, '报废前精确解冻流水 1 条');
    eq(txnRows(receipts.scrap.receiptNo, 'SCRAP_OUT').length, 1, '报废扣减流水 1 条');
    eq(invRow(OWNER_A, LOC_BAD).qty_locked, 30, '解冻 40 后不良库位冻结剩 30');
    eq(sqlOne(`SELECT status FROM wms_return_receipt WHERE id=${receipts.scrap.id}`), 'SCRAPPED', '收货单 SCRAPPED');

    const d2 = await api('POST', '/wms_inventory/v51/disposal/create',
      { receiptId: receipts.damaged.id, disposalType: 'SCRAP', qty: 30, reason: '划伤不可修复' }, '不良品报废');
    eq(d2.qty, '30', '不良品报废数量 30');
    eq(invRow(OWNER_A, LOC_BAD).qty_on_hand, 0, '不良库位在库量归零');
    eq(invRow(OWNER_A, LOC_BAD).qty_locked, 0, '不良库位冻结量归零');

    const d3 = await api('POST', '/wms_inventory/v51/disposal/create',
      { receiptId: receipts.good.id, disposalType: 'EXCHANGE', qty: 60, reason: '换发新货' }, '良品换货出库');
    eq(d3.txnType, 'EXCHANGE_OUT', '换货流水类型');
    eq(txnRows(receipts.good.receiptNo, 'EXCHANGE_OUT').length, 1, '换货扣减流水 1 条');
    eq(invRow(OWNER_A, LOC_GOOD).qty_on_hand, 0, '良品库位在库量归零');
    eq(sqlOne(`SELECT status FROM wms_return_receipt WHERE id=${receipts.good.id}`), 'EXCHANGED', '收货单 EXCHANGED');
    await apiFail('POST', '/wms_inventory/v51/disposal/create',
      { receiptId: receipts.good.id, disposalType: 'EXCHANGE', qty: 1 }, 40001, '重复处置被拒');
    const dpage = await api('POST', '/wms_inventory/v51/disposal/page',
      { pageNum: 1, pageSize: 20, ownerId: OWNER_A, disposalNo: d1.disposalNo });
    eq(dpage.total, 1, '按处置单号分页命中 1 条');
    eq(dpage.records[0].disposalNo, d1.disposalNo, '处置单号一致');
  });

  await step('F-09 逆向全链路追溯与原因码报表', async () => {
    const tr = await api('GET', `/wms_inventory/v51/trace?rmaNo=${rmaGood.rmaNo}`);
    eq(tr.requests.length, 1, '追溯含 1 张预约');
    eq(tr.receipts.length, 1, '追溯含 1 张收货单');
    eq(tr.disposals.length, 1, '追溯含 1 张处置单');
    ok(tr.txns.some((t) => t.txnType === 'RETURN_IN'), '追溯含 RETURN_IN 流水');
    ok(tr.txns.some((t) => t.txnType === 'EXCHANGE_OUT'), '追溯含 EXCHANGE_OUT 流水');
    const trSrc = await api('GET', `/wms_inventory/v51/trace?sourceOrderNo=${BATCH}-OUT-SCRAP`);
    eq(trSrc.requests.length, 1, '按原出库单号可追溯');
    ok(trSrc.txns.some((t) => t.txnType === 'SCRAP_OUT'), '报废链路含 SCRAP_OUT');
    await apiFail('GET', '/wms_inventory/v51/trace', undefined, 40001, '追溯至少传一个条件');

    const rep = await api('POST', '/wms_inventory/v51/report/reason', { ownerId: OWNER_A });
    eq(rep.totalQty, 150, '原因码报表总量 60+40+30+10+10 = 150');
    const byCode = Object.fromEntries(rep.rows.map((r) => [r.reasonCode, Number(r.planQty)]));
    eq(byCode.DAMAGED, 60, 'DAMAGED 汇总 60');
    eq(byCode.QUALITY_FAIL, 60, 'QUALITY_FAIL 合并三单汇总 40+10+10=60');
    eq(byCode.SPEC_MISMATCH, 30, 'SPEC_MISMATCH 汇总 30');
    eq(rep.totalRequests, 3, '报表按 3 种原因码分组');
  });

  await step('F-10 单据级货主隔离与库存守恒', async () => {
    const rA = await getWith(TOK_B, `/wms_inventory/v51/request/${rmaGood.id}`);
    eq(rA.json.code, 403, '货主 B 读货主 A 预约 403');
    const recB = await getWith(TOK_B, `/wms_inventory/v51/receipt/${receipts.good.id}`);
    eq(recB.json.code, 403, '货主 B 读货主 A 收货单 403');
    const cross = await postWith(TOK_B, '/wms_inventory/v51/request/create', createBody({ ownerId: OWNER_A }));
    eq(cross.json.code, 40001, '货主 B 不能替货主 A 建预约');
    const crossQc = await postWith(TOK_B, '/wms_inventory/v51/receipt/qc',
      { id: receipts.damaged.id, qcResult: 'GOOD' });
    eq(crossQc.json.code, 40001, '货主 B 不能质检货主 A 收货单');
    const bPage = await postWith(TOK_B, '/wms_inventory/v51/request/page', { pageNum: 1, pageSize: 20 });
    eq(bPage.json.data.total, 0, '货主 B 预约列表按授权范围收窄');
    const bMeta = await getWith(TOK_B, '/wms_inventory/v51/meta');
    ok((bMeta.json.data.owners || []).every((o) => String(o.id) === String(OWNER_B)), '货主 B meta 仅见 2002');

    // 库存恒等式：夹具库存行的在库量 = 该行所有流水 qty_change 之和
    const rows = sqlObjects(`SELECT id, qty_on_hand FROM wms_inventory
        WHERE deleted=0 AND owner_id=${OWNER_A} AND warehouse_id=${WH} AND batch_no='${BATCH}'`);
    eq(rows.length, 2, '夹具生成良品/不良品两条库存行');
    for (const row of rows) {
      const sum = Number(sqlOne(`SELECT COALESCE(SUM(qty_change),0) FROM wms_inventory_txn
          WHERE deleted=0 AND warehouse_id=${WH} AND owner_id=${OWNER_A} AND batch_no='${BATCH}'
            AND location_id=(SELECT location_id FROM wms_inventory WHERE id=${row.id})`));
      eq(Number(row.qty_on_hand), sum, `库存行 ${row.id} 守恒（在库量 = Σ 流水 qty_change）`);
    }
  });

  await step('收尾：夹具清理并复核', async () => {
    cleanup();
    eq(sqlOne(`SELECT COUNT(*) FROM wms_return_request WHERE batch_no='${BATCH}'`), 0, '预约夹具已清理');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_return_receipt WHERE batch_no='${BATCH}'`), 0, '收货单夹具已清理');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_return_disposal WHERE batch_no='${BATCH}'`), 0, '处置单夹具已清理');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_inventory WHERE batch_no='${BATCH}' AND owner_id IN (${OWNER_A},${OWNER_B})`),
      0, '夹具库存已清理');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE batch_no='${BATCH}'`), 0, '夹具流水已清理');
    eq(sqlRawOne(`SELECT COUNT(*) FROM sys_session WHERE token LIKE 'v51-${RUN}-%'`), 0, '会话已清理');
  });
}

main()
  .then(() => {
    console.log(`\nV5.1 结果：${checks - failures}/${checks} 断言通过`);
    if (failures) process.exit(1);
  })
  .catch((e) => {
    console.error(`\nV5.1 失败：${e.message}`);
    try { cleanup(); console.error('夹具已清理'); } catch (err) { console.error(`清理失败：${err.message}`); }
    process.exit(1);
  });
