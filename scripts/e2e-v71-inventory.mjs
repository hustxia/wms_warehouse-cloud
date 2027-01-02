#!/usr/bin/env node
/**
 * WMS V7.1 库存域端到端验证（S-F01 ~ S-F05，自建自清）。
 *
 * 夹具前缀 `V71-INV-<run>` 与固定夹具 ID（730xxx），不触碰既有 seed 现场。
 * 覆盖：健康度评分口径与扣分回显一致、按日快照幂等重算与趋势、
 * 补货建议缺口口径与唯一性、确认/驳回状态机（只生成补货任务不改库存数量）、健康看板与只读 CSV。
 */
import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';

const GATEWAY = process.env.GATEWAY_URL || 'http://127.0.0.1:8100';
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
const INV_DB = process.env.INV_DB || 'wms_inventory';
const INV_TABLES = ['wms_inventory', 'wms_inventory_txn', 'wms_allocation', 'wms_request_log'];
const RUN = randomBytes(3).toString('hex');
const P = `V71-INV-${RUN}`;

const WH = 730001, OWNER = 730001, SKU_1 = 730001, SKU_2 = 730002;
const LOC_1 = 730001, LOC_2 = 730002, ZONE = 1002;
const INV_1 = 730101, INV_2 = 730102, INV_3 = 730103;
const TXN_1 = 730401, TXN_2 = 730402;
const BASE = '/wms_inventory/v71';

let checks = 0;
let TOKEN, TOK_NOP;
const STAT_DATE = sqlDate();
const YESTERDAY = sqlOne("SELECT DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 1 DAY), '%Y-%m-%d')");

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
const num = (q) => Number(sqlOne(q) || 0);
const dec = (s) => Number(String(s).replace(/,/g, ''));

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
      ['-u' + DB_USER, '-p' + DB_PASS, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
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
function sqlDate() {
  try {
    return execFileSync(MYSQL_BIN,
      ['-u' + DB_USER, '-p' + DB_PASS, '-B', '-N', '--raw', '-e',
        "SELECT DATE_FORMAT(CURDATE(), '%Y-%m-%d')", DB_NAME],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim().split(/\r?\n/)[0];
  } catch { return new Date().toISOString().slice(0, 10); }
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
const fail = (method, path, body, code, label, msgPart) =>
  failAs(TOKEN, method, path, body, code, label, msgPart);
async function failStatus(tok, method, path, body, status, label) {
  const r = await raw(method, GATEWAY + path, body, headersOf(tok));
  eq(r.status, status, `${label} HTTP 状态码：${r.text.slice(0, 180)}`);
}

function issueToken(username, tag) {
  const token = `v71-inv-${RUN}-${tag}`;
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${token}', '${username}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  return token;
}

async function step(name, fn) {
  process.stdout.write(`\n[${name}]\n`);
  await fn();
  console.log(`  通过，累计断言 ${checks}`);
}

function cleanup() {
  sql(`DELETE FROM wms_inventory_health_snapshot WHERE request_id LIKE '${P}-%' OR (warehouse_id = ${WH} AND sku_id IN (${SKU_1},${SKU_2}))`);
  sql(`DELETE FROM wms_replenish_advice WHERE request_id LIKE '${P}-%' OR (warehouse_id = ${WH} AND sku_id IN (${SKU_1},${SKU_2}))`);
  sql(`DELETE FROM wms_replenish_task WHERE request_id LIKE '${P}-%' OR (warehouse_id = ${WH} AND owner_id = ${OWNER} AND sku_id IN (${SKU_1},${SKU_2}))`);
  sql(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR id IN (${TXN_1},${TXN_2})`);
  sql(`DELETE FROM wms_inventory WHERE batch_no LIKE '${P}%'`);
  sql(`DELETE FROM wms_location WHERE id IN (${LOC_1},${LOC_2})`);
  sql(`DELETE FROM wms_sku WHERE id IN (${SKU_1},${SKU_2})`);
  sql(`DELETE FROM wms_request_log WHERE request_id LIKE '${P}-%'`);
  sql(`DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM sys_session WHERE token LIKE 'v71-inv-${RUN}-%'`);
  sqlRaw(`DELETE FROM sys_user WHERE username = 'v71_inv_no_perm'`);
}

function setup() {
  cleanup();
  TOKEN = issueToken('admin', 'admin');
  sqlRaw(`INSERT INTO sys_user (id, username, password, nickname, deleted)
          VALUES (7300099, 'v71_inv_no_perm', 'x', 'V7.1 库存无权限夹具', 0)`);
  TOK_NOP = issueToken('v71_inv_no_perm', 'nop');
  const d150 = sqlOne("SELECT DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 150 DAY), '%Y-%m-%d')");
  const d10 = sqlOne("SELECT DATE_FORMAT(DATE_ADD(CURDATE(), INTERVAL 10 DAY), '%Y-%m-%d')");
  const d200 = sqlOne("SELECT DATE_FORMAT(DATE_ADD(CURDATE(), INTERVAL 200 DAY), '%Y-%m-%d')");
  sqlRaw(`INSERT INTO wms_sku (id, sku_code, sku_name, spec, unit, weight, is_batch, status, deleted) VALUES
    (${SKU_1}, '${P}-SKU1', 'V7.1 健康度专用SKU1', 'E2E', '件', 0.5, 0, 1, 0),
    (${SKU_2}, '${P}-SKU2', 'V7.1 健康度专用SKU2', 'E2E', '件', 0.5, 0, 1, 0)`);
  sql(`INSERT INTO wms_location
       (id, warehouse_id, zone_id, location_code, location_type, row_no, col_no, temp_zone, status, deleted) VALUES
       (${LOC_1}, ${WH}, ${ZONE}, '${P}-L1', '横梁', 1, 1, 'NORMAL', 1, 0),
       (${LOC_2}, ${WH}, ${ZONE}, '${P}-L2', '横梁', 1, 2, 'NORMAL', 1, 0)`);
  // SKU1：10 件库龄150天 + 10天内到期（呆滞-25/临期-25），5 件新货；SKU2：5 件新货
  sql(`INSERT INTO wms_inventory
       (id, warehouse_id, owner_id, sku_id, location_id, batch_no, production_date, expiry_date,
        owner_type, qty_on_hand, qty_allocated, qty_locked, version, updated_at,
        create_time, update_time, create_by, update_by, deleted) VALUES
       (${INV_1}, ${WH}, ${OWNER}, ${SKU_1}, ${LOC_1}, '${P}-B1', '${d150}', '${d10}',
        'OWNED', 10, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
       (${INV_2}, ${WH}, ${OWNER}, ${SKU_1}, ${LOC_2}, '${P}-B2', '${STAT_DATE}', '${d200}',
        'OWNED', 5, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
       (${INV_3}, ${WH}, ${OWNER}, ${SKU_2}, ${LOC_1}, '${P}-B3', '${STAT_DATE}', '${d200}',
        'OWNED', 5, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0)`);
  // 近 30 天出库 300（SKU1）与 300（SKU2）：日均出库 10，安全库存 7 天 = 70，可用 15/5 → 缺口 55/65
  sql(`INSERT INTO wms_inventory_txn
       (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
        qty_change, qty_before, qty_after, ref_order_no, create_by, create_time, deleted) VALUES
       (${TXN_1}, '${P}-TXN1', 'PICK', ${WH}, ${OWNER}, ${SKU_1}, ${LOC_1}, '${P}-B1',
        -300, 300, 0, '${P}-OUT1', 1, NOW(), 0),
       (${TXN_2}, '${P}-TXN2', 'PICK', ${WH}, ${OWNER}, ${SKU_2}, ${LOC_1}, '${P}-B3',
        -300, 300, 0, '${P}-OUT2', 1, NOW(), 0)`);
  // 昨日口径快照（用于趋势对比）
  sql(`INSERT INTO wms_inventory_health_snapshot
       (id, snapshot_date, warehouse_id, owner_id, sku_id, on_hand, available, out_qty, avg_daily_out,
        slow_moving_days, near_expiry_ratio, turnover_days, reconcile_diff, score, grade, caliber, request_id, create_by, update_by)
       VALUES (730901, '${YESTERDAY}', ${WH}, ${OWNER}, ${SKU_1}, 15, 15, 300, 10,
        150, 66.67, 1.5, 0, 80, 'HEALTHY', 'V7.1 趋势基线', '${P}-seed', 1, 1)`);
}

// ==================== 执行 ====================
setup();
try {
  const invTxnBefore = num(`SELECT COUNT(*) FROM wms_inventory_txn`);

  await step('S-F01 元数据 / fail-closed / 健康度评分口径一致（只读）', async () => {
    const meta = await api('GET', `${BASE}/meta`, undefined, '库存元数据');
    ok(meta && meta.enums && meta.enums.grades && meta.caliber && meta.adviceCaliber, '元数据含等级枚举与双口径');
    eq(meta.inventoryWrites, 0, '元数据零库存写');
    await failStatus(TOK_NOP, 'GET', `${BASE}/meta`, undefined, 403, '无权限读元数据 403');
    await failStatus(TOK_NOP, 'POST', `${BASE}/health/calc`, { warehouseId: WH }, 403, '无权限读健康度 403');

    const calc = await api('POST', `${BASE}/health/calc`, {
      warehouseId: WH, snapshotDate: STAT_DATE, windowDays: 30,
    }, '健康度评分计算');
    eq(calc.total, 2, '夹具仓库×SKU 共 2 组');
    eq(calc.inventoryWrites, 0, '计算零库存写');
    ok(calc.caliber && calc.caliber.includes('≥90天'), '口径随响应回显');
    const row1 = calc.rows.find((r) => String(r.skuId) === String(SKU_1));
    ok(row1, 'SKU1 评分行存在');
    eq(dec(row1.onHand), 15, 'SKU1 在库 15');
    eq(dec(row1.available), 15, 'SKU1 可用 15');
    eq(dec(row1.outQty), 300, 'SKU1 近 30 天出库 300');
    eq(dec(row1.avgDailyOut), 10, 'SKU1 日均出库 10');
    eq(row1.slowMovingDays, 150, 'SKU1 呆滞 150 天');
    eq(dec(row1.nearExpiryRatio), 66.67, 'SKU1 临期占比 66.67%');
    eq(dec(row1.turnoverDays), 1.5, 'SKU1 周转天数 1.5');
    eq(row1.penalty.slowMoving, 25, '呆滞≥90天扣 25');
    eq(row1.penalty.nearExpiry, 25, '临期≥20%扣 25');
    eq(row1.penalty.turnover, 0, '周转<30天扣 0');
    eq(row1.penalty.reconcile, 0, '无账实差异扣 0');
    eq(row1.score, 100 - 25 - 25, '评分 = 100 - 扣分明细之和');
    eq(row1.grade, 'RISK', '50 分判定 RISK');
    const row2 = calc.rows.find((r) => String(r.skuId) === String(SKU_2));
    ok(row2, 'SKU2 评分行存在');
    eq(row2.penalty.slowMoving, 0, 'SKU2 无呆滞扣分');
    eq(row2.penalty.nearExpiry, 0, 'SKU2 无临期扣分');
    eq(row2.score, 100, 'SKU2 满分 100');
    eq(row2.grade, 'HEALTHY', 'SKU2 判定 HEALTHY');
    ok(calc.gradeSummary && calc.gradeSummary.HEALTHY === 1 && calc.gradeSummary.RISK === 1 && calc.gradeSummary.total === 2, '等级汇总三档齐备且与夹具一致');
  });

  await step('S-F02 按日快照幂等重算与趋势对比', async () => {
    const snapReq = rid('snap-1');
    const recalc1 = await api('POST', `${BASE}/health/snapshot/recalc`, {
      requestId: snapReq, warehouseId: WH, snapshotDate: STAT_DATE, windowDays: 30,
    }, '首次重算当日快照');
    eq(recalc1.generatedCount, 2, '生成 2 行');
    eq(recalc1.insertedCount, 2, '首次全部插入');
    eq(recalc1.recomputedCount, 0, '首次无覆盖');
    eq(recalc1.inventoryWrites, 0, '零库存写');
    ok(recalc1.caliber && recalc1.caliber.includes('≥90天'), '快照口径落库');

    const replay = await api('POST', `${BASE}/health/snapshot/recalc`, {
      requestId: snapReq, warehouseId: WH, snapshotDate: STAT_DATE, windowDays: 30,
    }, '同 requestId 重放快照');
    eq(replay.replayed, true, '快照重算幂等回放');

    const recalc2 = await api('POST', `${BASE}/health/snapshot/recalc`, {
      requestId: rid('snap-2'), warehouseId: WH, snapshotDate: STAT_DATE, windowDays: 30,
    }, '不同 requestId 同日重算（覆盖旧值）');
    eq(recalc2.insertedCount, 0, '重算无新增行');
    eq(recalc2.recomputedCount, 2, '两行全部覆盖');
    eq(num(`SELECT COUNT(*) FROM wms_inventory_health_snapshot WHERE warehouse_id = ${WH} AND sku_id IN (${SKU_1},${SKU_2})`), 3, '同日唯一键无重复行（含昨日 1 行）');
    eq(sqlOne(`SELECT score FROM wms_inventory_health_snapshot WHERE snapshot_date = '${STAT_DATE}' AND sku_id = ${SKU_1}`), 50, '覆盖后评分仍按口径计算');

    const sp = await api('POST', `${BASE}/health/snapshot/page`, {
      warehouseId: WH, snapshotDate: STAT_DATE,
    }, '快照分页');
    eq(sp.total, 2, '当日快照 2 行');
    const trend = await api('POST', `${BASE}/health/trend`, {
      warehouseId: WH, days: 7,
    }, '健康度趋势');
    eq(trend.trend.length, 2, '昨日与今日两天趋势');
    ok(trend.compare && trend.compare.fromDate === YESTERDAY && trend.compare.toDate === STAT_DATE, '近两日对比区间正确');
  });

  await step('S-F03 补货建议生成（安全库存缺口口径、同日唯一）', async () => {
    const genReq = rid('adv-gen');
    const gen = await api('POST', `${BASE}/advice/generate`, {
      requestId: genReq, warehouseId: WH, snapshotDate: STAT_DATE, windowDays: 30, safetyDays: 7,
    }, '生成补货建议');
    eq(gen.generatedCount, 2, 'SKU1/SKU2 均存在缺口');
    eq(gen.inventoryWrites, 0, '生成零库存写');
    const a1 = gen.rows.find((r) => String(r.skuId) === String(SKU_1));
    eq(dec(a1.availableQty), 15, 'SKU1 可用量 15');
    eq(dec(a1.safetyStock), 70, '安全库存 = 日均10 × 7 = 70');
    eq(dec(a1.suggestQty), 55, '建议量 = 70 - 15 = 55');
    eq(a1.status, 'NEW', '初始 NEW');
    eq(a1.source, 'SCORE', 'RISK 等级来源 SCORE');
    const a2 = gen.rows.find((r) => String(r.skuId) === String(SKU_2));
    eq(dec(a2.suggestQty), 65, 'SKU2 建议量 = 70 - 5 = 65');
    eq(a2.source, 'SHORTAGE', 'HEALTHY 等级来源 SHORTAGE');

    const rep = await api('POST', `${BASE}/advice/generate`, {
      requestId: genReq, warehouseId: WH, snapshotDate: STAT_DATE, windowDays: 30, safetyDays: 7,
    }, '同 requestId 重放建议生成');
    eq(rep.replayed, true, '建议生成幂等回放');
    const gen2 = await api('POST', `${BASE}/advice/generate`, {
      requestId: rid('adv-gen-2'), warehouseId: WH, snapshotDate: STAT_DATE, windowDays: 30, safetyDays: 7,
    }, '不同 requestId 同日重复生成');
    eq(gen2.generatedCount, 0, '同仓同 SKU 同日唯一，不重复生成');
    eq(num(`SELECT COUNT(*) FROM wms_replenish_advice WHERE warehouse_id = ${WH} AND advice_date = '${STAT_DATE}'`), 2, '建议表仅 2 行');
    const ap = await api('POST', `${BASE}/advice/page`, { warehouseId: WH, adviceDate: STAT_DATE }, '建议分页');
    eq(ap.total, 2, '建议分页同口径');
  });

  await step('S-F04 建议确认/驳回状态机（只生成补货任务，库存 0 变化）', async () => {
    const a1Id = sqlOne(`SELECT id FROM wms_replenish_advice WHERE warehouse_id = ${WH} AND sku_id = ${SKU_1} AND advice_date = '${STAT_DATE}'`);
    const a2Id = sqlOne(`SELECT id FROM wms_replenish_advice WHERE warehouse_id = ${WH} AND sku_id = ${SKU_2} AND advice_date = '${STAT_DATE}'`);
    const tasksBefore = num(`SELECT COUNT(*) FROM wms_replenish_task WHERE warehouse_id = ${WH} AND sku_id = ${SKU_1}`);

    await fail('POST', `${BASE}/advice/reject`, {
      requestId: rid('rej-empty'), adviceId: a2Id,
    }, 40000, '驳回必填原因');
    const confReq = rid('adv-confirm');
    const c = await api('POST', `${BASE}/advice/confirm`, {
      requestId: confReq, adviceId: a1Id, fromLocationId: LOC_1, toLocationId: LOC_2,
    }, '确认 SKU1 补货建议');
    eq(c.status, 'CONFIRMED', 'NEW → CONFIRMED');
    eq(dec(c.suggestQty), 55, '建议量 55');
    eq(dec(c.planQty), 10, '计划量受源库位可移库量限制 = min(55,10)=10');
    eq(c.qtyLimited, true, '标记受源库位可移库量限制');
    eq(c.taskStatus, 'CREATED', '仅生成 CREATED 补货任务，不执行补货');
    eq(c.inventoryWrites, 0, '确认零库存写');
    eq(num(`SELECT COUNT(*) FROM wms_replenish_task WHERE warehouse_id = ${WH} AND sku_id = ${SKU_1}`), tasksBefore + 1, '补货任务新增 1 行');
    eq(num(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${INV_1}`), 10, '确认后源库存数量不变');

    const cRep = await api('POST', `${BASE}/advice/confirm`, {
      requestId: confReq, adviceId: a1Id, fromLocationId: LOC_1, toLocationId: LOC_2,
    }, '同 requestId 重放确认');
    eq(cRep.replayed, true, '确认幂等回放');
    eq(num(`SELECT COUNT(*) FROM wms_replenish_task WHERE warehouse_id = ${WH} AND sku_id = ${SKU_1}`), tasksBefore + 1, '重放未重复生成任务');
    await fail('POST', `${BASE}/advice/reject`, {
      requestId: rid('rej-after-conf'), adviceId: a1Id, rejectReason: '已确认再驳回',
    }, 40001, 'CONFIRMED 不可再驳回');

    const rj = await api('POST', `${BASE}/advice/reject`, {
      requestId: rid('adv-reject'), adviceId: a2Id, rejectReason: '暂不补货，优先消化现有库存',
    }, '驳回 SKU2 补货建议');
    eq(rj.status, 'REJECTED', 'NEW → REJECTED');
    includes(rj.rejectReason, '暂不补货', '驳回原因回显');
    await fail('POST', `${BASE}/advice/confirm`, {
      requestId: rid('conf-after-rej'), adviceId: a2Id,
    }, 40001, 'REJECTED 不可再确认');
    eq(num(`SELECT COUNT(*) FROM wms_replenish_task WHERE warehouse_id = ${WH} AND sku_id = ${SKU_2}`), 0, '驳回不生成补货任务');
  });

  await step('S-F05 健康看板与 UTF-8 BOM 只读 CSV', async () => {
    const b = await api('POST', `${BASE}/board/dashboard`, {
      warehouseId: WH, snapshotDate: STAT_DATE, topN: 10,
    }, '健康看板');
    eq(b.skuCount, num(`SELECT COUNT(*) FROM wms_inventory_health_snapshot WHERE warehouse_id = ${WH} AND snapshot_date = '${STAT_DATE}'`), '等级分布总数与快照一致');
    eq(b.distribution.reduce((s, x) => s + Number(x.skuCount), 0), b.skuCount, '三档分布合计一致');
    eq(b.newAdviceCount, 0, '两条建议已确认/驳回，无 NEW 建议');
    eq(b.inventoryWrites, 0, '看板零库存写');

    const csvH = await api('POST', `${BASE}/export/csv`, {
      type: 'health', warehouseId: WH, snapshotDate: STAT_DATE,
    }, '健康度 CSV');
    eq(csvH.charset, 'UTF-8 BOM', '编码 UTF-8 BOM');
    ok(csvH.csv.startsWith('\uFEFF'), 'CSV 以 BOM 开头');
    eq(csvH.rowCount, b.skuCount, '健康 CSV 行数与查询一致');
    const linesH = csvH.csv.trim().split(/\r?\n/);
    eq(linesH.length - 1, csvH.rowCount, 'CSV 数据行数 = rowCount');

    const csvA = await api('POST', `${BASE}/export/csv`, {
      type: 'advice', warehouseId: WH, adviceDate: STAT_DATE,
    }, '补货建议 CSV');
    eq(csvA.rowCount, num(`SELECT COUNT(*) FROM wms_replenish_advice WHERE warehouse_id = ${WH} AND advice_date = '${STAT_DATE}'`), '建议 CSV 行数与查询一致');
    await fail('POST', `${BASE}/export/csv`, { type: 'unknown' }, 40000, '非法导出类型拒绝');
    eq(num(`SELECT COUNT(*) FROM wms_inventory_txn`), invTxnBefore, 'V7.1 库存域全程零库存流水变化');
  });
} finally {
  cleanup();
}
console.log(`\nV7.1 库存域 e2e：${checks}/${checks} 断言全部通过`);
