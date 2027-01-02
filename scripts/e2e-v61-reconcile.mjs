#!/usr/bin/env node
/**
 * WMS V6.1 一致性对账与差异工单闭环端到端验证（S8，交由主 agent 串行执行）。
 *
 * 与 e2e-cloud / v40~v60 独立：夹具前缀 `V61-<run>` 与固定夹具 ID（691xxx），
 * 自建自清，不触碰既有 seed 现场（不改 seed 库存、不改种子工单）。
 *
 * 覆盖 12 条功能点：
 *   F-01 元数据 + fail-closed 权限三族 + 范围守卫
 *   F-02 在库快照采集与查询
 *   F-03 差异扫描（on_hand = Σ qty_change 与可用量恒等式，四维归集）
 *   F-04 工单状态机集中管理与非法跃迁拒绝
 *   F-05 差异原因分类与证据登记（只追加）
 *   F-06 冲销只能经 InventoryCoreService 产生反向流水
 *   F-07 冲销幂等 + 条件 UPDATE 影响行数=1 + 重放 replayed: true
 *   F-08 复核双人制（提交人≠复核人，冲销前必经复核）
 *   F-09 差异趋势与仓库/货主汇总
 *   F-10 只读 CSV 导出
 *   F-11 只追加审计日志（无 deleted 列、无改删端点）
 *   F-12 越权守卫与清理复核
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
const P = `V61-${RUN}`;

// ---------- 固定夹具 ----------
const WH = 1001, OWNER = 1001, ZONE = 1002, SKU = 691001;
const LOC_A = 691001, LOC_B = 691002, LOC_IDS = [LOC_A, LOC_B];
const INV_A = 691101, INV_B = 691102, INV_IDS = [INV_A, INV_B];
const TXN_A = 691401, TXN_B = 691402;
const BATCH_A = `${P}-A`, BATCH_B = `${P}-B`;
const BASE = '/wms_inventory/v61';

let checks = 0;
let TOKEN, TOK_OP, TOK_MGR, TOK_OWNER;
let runId, runNo, diffA, diffB, adjustA, adjustNo, txnId;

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
const num = (q) => Number(sqlOne(q) || 0);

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
  const token = `v61-${RUN}-${tag}`;
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${token}', '${username}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  return token;
}

async function step(name, fn) {
  process.stdout.write(`\n[${name}]\n`);
  await fn();
  console.log(`  通过，累计断言 ${checks}`);
}

function shutdown(code) {
  process.exit(code);
}

// ==================== 夹具 ====================

function cleanup() {
  // 按前缀 ${P}- 清理本轮全部台账与幂等键（含只追加复核日志）
  sqlRaw(`DELETE FROM wms_reconcile_review WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_reconcile_adjust WHERE request_id LIKE '${P}-%' OR adjust_no LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_reconcile_diff WHERE request_id LIKE '${P}-%' OR diff_no LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_inventory_snapshot WHERE request_id LIKE '${P}-%' OR snapshot_no LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_reconcile_run WHERE request_id LIKE '${P}-%' OR run_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR ref_order_no LIKE '${P}-%'
       OR (location_id IN (${LOC_IDS.join(',')}) AND txn_type = 'ADJUST')`);
  sql(`DELETE FROM wms_inventory WHERE batch_no LIKE '${P}%' OR id IN (${INV_IDS.join(',')})`);
  sql(`DELETE FROM wms_location WHERE id IN (${LOC_IDS.join(',')})`);
  sql(`DELETE FROM wms_sku WHERE id = ${SKU} AND sku_code = 'V61-E2E-SKU'`);
  sqlRaw(`DELETE FROM wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM sys_session WHERE token LIKE 'v61-${RUN}-%'`);
}

function setup() {
  cleanup();
  sql(`INSERT INTO wms_sku (id, sku_code, sku_name, spec, unit, weight, is_batch, status, deleted)
       VALUES (${SKU}, 'V61-E2E-SKU', 'V6.1 对账闭环专用SKU', 'E2E', '件', 0.5, 1, 1, 0)`);
  sql(`INSERT INTO wms_location
      (id, warehouse_id, zone_id, location_code, location_type, row_no, col_no, temp_zone, status, deleted) VALUES
      (${LOC_A}, ${WH}, ${ZONE}, '${P}-A-01-01', '横梁', 1, 1, 'NORMAL', 1, 0),
      (${LOC_B}, ${WH}, ${ZONE}, '${P}-B-01-01', '横梁', 1, 2, 'NORMAL', 1, 0)`);
  sql(`INSERT INTO wms_inventory
      (id, warehouse_id, owner_id, sku_id, location_id, batch_no, owner_type,
       qty_on_hand, qty_allocated, qty_locked, version, updated_at,
       create_time, update_time, create_by, update_by, deleted) VALUES
      (${INV_A}, ${WH}, ${OWNER}, ${SKU}, ${LOC_A}, '${BATCH_A}', 'OWNED',
       20, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_B}, ${WH}, ${OWNER}, ${SKU}, ${LOC_B}, '${BATCH_B}', 'OWNED',
       10, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0)`);
  sql(`INSERT INTO wms_inventory_txn
      (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
       qty_change, qty_before, qty_after, ref_order_no, operator_id, remark,
       created_at, create_time, update_time, create_by, update_by, deleted) VALUES
      (${TXN_A}, 'TXN-${P}-1', 'INIT', ${WH}, ${OWNER}, ${SKU}, ${LOC_A}, '${BATCH_A}',
       20, 0, 20, '${P}-INIT', 1, 'V6.1 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN_B}, 'TXN-${P}-2', 'INIT', ${WH}, ${OWNER}, ${SKU}, ${LOC_B}, '${BATCH_B}',
       10, 0, 10, '${P}-INIT', 1, 'V6.1 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0)`);
  TOKEN = issueToken('admin', 'admin');
  TOK_OP = issueToken('operator1', 'op');
  TOK_MGR = issueToken('manager1', 'mgr');
  TOK_OWNER = issueToken('owner_a', 'owner');
}

// ==================== 验证步骤 ====================

async function mainRun() {
  console.log(`V6.1 e2e START run=${RUN} prefix=${P}`);
  setup();

  await step('F-01 元数据 + fail-closed 权限三族 + 菜单范围', async () => {
    const meta = await api('GET', BASE + '/meta');
    eq(meta.warehouseScope, 'ALL', 'admin 仓库范围 ALL');
    eq(meta.currentUser, 'admin', 'meta 当前用户 admin');
    eq(Object.keys(meta.enums.diffStatuses).length, 5, '状态枚举 5 态中文穷举');
    eq(meta.enums.diffStatuses.DETECTED.label, '已发现差异', 'DETECTED 中文标签');
    eq(meta.enums.diffStatuses.CLOSED.label, '差异已闭环', 'CLOSED 中文标签');
    eq(meta.enums.statusTransitions.DETECTED, 'ANALYZED', '状态机集中暴露 DETECTED→ANALYZED');
    eq(meta.enums.statusTransitions.REVIEWED, 'CLOSED', '状态机集中暴露 REVIEWED→CLOSED');
    eq(Object.keys(meta.enums.reasonCodes).length, 7, '7 个中文差异原因码');
    eq(Object.keys(meta.enums.reviewActions).length, 5, '5 种只追加复核动作');
    eq(Object.keys(meta.enums.adjustDirections).length, 2, '2 种冲销方向');
    ok(meta.owners.length > 0 && meta.warehouses.length > 0, 'meta 含主数据');
    const metaOp = await apiAs(TOK_OP, 'GET', BASE + '/meta');
    eq(JSON.stringify(metaOp.warehouseScope), JSON.stringify(['1001']), 'operator1 仓库范围 [1001]');
    ok(metaOp.enums.reasonCodes.ON_HAND_TAMPER.includes('绕过'), 'operator1 可读枚举');
    await apiAs(TOK_OP, 'POST', BASE + '/run/page', { pageNum: 1, pageSize: 5 }, 'operator1 使用 run 权限点');
    await apiAs(TOK_OP, 'POST', BASE + '/diff/page', { pageNum: 1, pageSize: 5 }, 'operator1 使用 diff 权限点');
    await apiAs(TOK_OP, 'POST', BASE + '/review/page', { pageNum: 1, pageSize: 5 }, 'operator1 使用 adjust 权限点');
    await failStatus(TOK_OP, 'POST', BASE + '/unregistered', {}, 403, '未注册 V61 端点 fail-closed');
    await failStatus(TOK_OP, 'GET', BASE + '/run/scan', null, 403, 'GET 未注册端点 fail-closed');
    eq(sqlOne(`SELECT COUNT(*) FROM sys_menu WHERE id IN (611101,611102,611103)`), '3', '菜单 611101~611103 已就绪');
    eq(sqlOne(`SELECT COUNT(*) FROM sys_role_menu WHERE menu_id IN (611101,611102,611103) AND role_id IN (2,3,4)`),
      '9', '菜单授 role 2/3/4 共 9 行');
    eq(sqlOne(`SELECT COUNT(*) FROM schema_version WHERE version = 'V6.1__reconcile_closure'`), '1', 'schema_version 记账存在');
    eq(sqlOne(`SELECT COUNT(*) FROM information_schema.tables WHERE TABLE_SCHEMA = '${DB_NAME}'
       AND TABLE_NAME IN ('wms_reconcile_run','wms_reconcile_diff','wms_reconcile_adjust','wms_reconcile_review','wms_inventory_snapshot')`),
      '5', '主库 5 张新表齐备');
    eq(sqlOne(`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = '${DB_NAME}'
       AND TABLE_NAME = 'wms_reconcile_review' AND COLUMN_NAME = 'deleted'`), '0', '只追加表无 deleted 列');
  });

  await step('F-02 在库快照采集与查询（含幂等）', async () => {
    const capReq = rid('cap-base');
    const capPayload = { requestId: capReq, warehouseId: WH, ownerId: OWNER, batchNo: P };
    const cap = await api('POST', BASE + '/snapshot/capture', capPayload, '采集基线快照');
    ok(cap.snapshotNo && cap.snapshotNo.startsWith('V61-SNAP'), '快照批次号带 V61 前缀');
    eq(cap.captured, 2, '采集 2 行夹具库存');
    eq(cap.warehouseId, String(WH), '快照范围仓库正确');
    eq(cap.ownerId, String(OWNER), '快照范围货主正确');
    eq(num(`SELECT COUNT(*) FROM wms_inventory_snapshot WHERE request_id = '${capReq}'`), 2, '2 行快照落库');
    eq(sqlOne(`SELECT available FROM wms_inventory_snapshot WHERE request_id = '${capReq}' AND inventory_id = ${INV_A}`),
      '20.000', 'INV_A 快照可用量 20');
    eq(sqlOne(`SELECT available FROM wms_inventory_snapshot WHERE request_id = '${capReq}' AND inventory_id = ${INV_B}`),
      '10.000', 'INV_B 快照可用量 10');
    const replay = await api('POST', BASE + '/snapshot/capture', capPayload, '快照幂等重放');
    eq(replay.replayed, true, '快照采集重放 replayed=true');
    eq(num(`SELECT COUNT(*) FROM wms_inventory_snapshot WHERE snapshot_no LIKE '${cap.snapshotNo}%'`), 2, '重放未重复采集');
    const page = await api('POST', BASE + '/snapshot/page', { pageNum: 1, pageSize: 20, warehouseId: WH, ownerId: OWNER, skuId: SKU });
    ok(page.total >= 2, '快照分页可查夹具行');
    const mine = page.records.filter(r => String(r.requestId) === capReq);
    eq(mine.length, 2, '快照分页精确返回本轮 2 行');
    ok(mine.every(r => typeof r.id === 'string' && typeof r.warehouseId === 'string'), '快照 id/*Id 全字符串');
    ok(mine.every(r => String(r.available) === String(Number(r.onHand) - Number(r.allocated) - Number(r.locked))),
      '快照可用量恒等式逐行成立');
  });

  await step('F-03 差异扫描（干净库 0 差异 + 造差异四维核对）', async () => {
    const cleanReq = rid('scan-clean');
    const clean = await api('POST', BASE + '/run/scan', {
      requestId: cleanReq, warehouseId: WH, ownerId: OWNER, batchNo: P, remark: '干净现场核对',
    }, '干净现场扫描');
    eq(clean.status, 'FINISHED', '干净扫描任务完成');
    eq(clean.diffCount, 0, '干净现场 0 差异（无假差异）');
    eq(clean.totalChecked, 2, '按四维归集出 2 组');
    eq(clean.snapshotCount, 2, '扫描自动采集 2 行快照');
    const cleanReplay = await api('POST', BASE + '/run/scan', {
      requestId: cleanReq, warehouseId: WH, ownerId: OWNER, batchNo: P,
    }, '扫描幂等重放');
    eq(cleanReplay.replayed, true, '扫描重放 replayed=true');
    eq(num(`SELECT COUNT(*) FROM wms_reconcile_run WHERE request_id = '${cleanReq}'`), 1, '重放未重复建任务');

    // 模拟事故 1：绕过 InventoryCoreService 直接改账面（盈库 7）
    sql(`UPDATE wms_inventory SET qty_on_hand = 27 WHERE id = ${INV_A}`);
    // 模拟事故 2：占用量漂移（qty_allocated 由 0 改为 2，生成列 available 由 10 变为 8）
    sql(`UPDATE wms_inventory SET qty_allocated = 2 WHERE id = ${INV_B}`);
    eq(num(`SELECT qty_available FROM wms_inventory WHERE id = ${INV_B}`), 8, '生成列 qty_available 随占用变为 8');

    const scanReq = rid('scan-diff');
    const scan = await api('POST', BASE + '/run/scan', {
      requestId: scanReq, warehouseId: WH, ownerId: OWNER, batchNo: P, remark: 'V6.1 差异扫描',
    }, '造差异后扫描');
    runId = scan.runId; runNo = scan.runNo;
    eq(scan.diffCount, 2, '精确发现 2 条差异');
    eq(scan.totalChecked, 2, '核查 2 个四维分组');
    eq(scan.snapshotCount, 2, '留存 2 行在库快照');
    eq(num(`SELECT COUNT(*) FROM wms_reconcile_run WHERE id = ${runId} AND status = 'FINISHED'`), 1, '任务 FINISHED 落库');
    eq(sqlOne(`SELECT request_id FROM wms_reconcile_run WHERE id = ${runId}`), scanReq, '任务幂等键落库');
    const diffs = await api('POST', BASE + '/diff/page', { runId, pageNum: 1, pageSize: 20 });
    eq(diffs.total, 2, '差异工单分页 2 条');
    const excess = diffs.records.find(d => d.diffType === 'ON_HAND_EXCESS');
    const avail = diffs.records.find(d => d.diffType === 'AVAIL_IDENTITY');
    ok(excess && avail, '同时识别在库盈库与可用量恒等式偏离');
    diffA = excess; diffB = avail;
    eq(diffA.status, 'DETECTED', '盈库工单初始 DETECTED');
    eq(diffA.onHand, '27', '盈库四维 on_hand=27');
    eq(diffA.txnSum, '20', '盈库四维 txn_sum=20（baseline+Σqty_change）');
    eq(diffA.availDiff, '0', '盈库工单可用量恒等式偏差 0');
    eq(diffA.warehouseId, String(WH), '工单仓库四维字符串化');
    eq(diffA.ownerId, String(OWNER), '工单货主四维字符串化');
    eq(diffA.skuId, String(SKU), '工单 SKU 四维字符串化');
    eq(diffA.locationId, String(LOC_A), '工单库位四维字符串化');
    eq(diffA.inventoryId, String(INV_A), '工单代表库存行 ID 字符串化');
    eq(diffB.status, 'DETECTED', '可用量偏离工单初始 DETECTED');
    eq(diffB.onHand, '10', '偏离工单 on_hand=10');
    eq(diffB.txnSum, '10', '偏离工单 on_hand=txn_sum');
    eq(diffB.availDiff, '-2', '偏离工单 avail_diff=-2（与基线快照对比）');
    eq(diffB.locationId, String(LOC_B), '偏离工单库位四维');
    const detail = await api('GET', `${BASE}/run/detail?id=${runId}`);
    eq(detail.runNo, runNo, '任务详情可回溯任务号');
    eq(detail.diffs.length, 2, '任务详情含 2 条差异');
    eq(detail.snapshots.length, 2, '任务详情含 2 行快照');
    eq(num(`SELECT COUNT(*) FROM wms_inventory_txn WHERE location_id IN (${LOC_A}, ${LOC_B}) AND qty_after - qty_before <> qty_change`), 0,
      '全库库存流水恒等式 0 偏离');
  });

  await step('F-04 集中状态机与非法跃迁拒绝', async () => {
    await fail('POST', BASE + '/diff/transition', {
      requestId: rid('jump-closed'), diffId: diffA.id, targetStatus: 'CLOSED',
    }, 40001, 'DETECTED 直接跳 CLOSED 被拒', '非法状态跃迁');
    await fail('POST', BASE + '/diff/transition', {
      requestId: rid('jump-adjust'), diffId: diffA.id, targetStatus: 'ADJUSTING',
    }, 40001, 'DETECTED 直接跳 ADJUSTING 被拒', '非法状态跃迁');
    await fail('POST', BASE + '/diff/transition', {
      requestId: rid('jump-review'), diffId: diffA.id, targetStatus: 'REVIEWED',
    }, 40001, 'DETECTED 直接跳 REVIEWED 被拒', '非法状态跃迁');
    await fail('POST', BASE + '/diff/transition', {
      requestId: rid('bad-target'), diffId: diffA.id, targetStatus: 'UNKNOWN',
    }, 40001, '未知目标状态被拒', '非法状态跃迁');

    const trReq = rid('tr-a-analyzed');
    const tr = await api('POST', BASE + '/diff/transition', {
      requestId: trReq, diffId: diffA.id, targetStatus: 'ANALYZED',
    }, 'DETECTED→ANALYZED');
    eq(tr.fromStatus, 'DETECTED', '跃迁起点 DETECTED');
    eq(tr.status, 'ANALYZED', '跃迁终点 ANALYZED');
    eq(tr.diffId, String(diffA.id), '跃迁返回字符串工单ID');
    const replay = await api('POST', BASE + '/diff/transition', {
      requestId: trReq, diffId: diffA.id, targetStatus: 'ANALYZED',
    }, '跃迁幂等重放');
    eq(replay.replayed, true, '状态跃迁重放 replayed=true');
    eq(sqlOne(`SELECT status FROM wms_reconcile_diff WHERE id = ${diffA.id}`), 'ANALYZED', 'ANALYZED 条件 UPDATE 落库');
    await fail('POST', BASE + '/diff/transition', {
      requestId: rid('tr-again'), diffId: diffA.id, targetStatus: 'ANALYZED',
    }, 40001, 'ANALYZED 重复跃迁被拒', '非法状态跃迁');
    await fail('POST', BASE + '/diff/transition', {
      requestId: rid('tr-manual-reviewed'), diffId: diffA.id, targetStatus: 'REVIEWED',
    }, 40001, 'ANALYZED 跨级到 REVIEWED 被拒', '非法状态跃迁');
    await fail('POST', BASE + '/diff/transition', {
      requestId: rid('tr-manual-adjust-done'), diffId: diffA.id, targetStatus: 'REVIEWED',
    }, 40001, 'ADJUSTING→REVIEWED 不允许手工跃迁', '非法状态跃迁');
    await fail('POST', BASE + '/diff/transition', {
      diffId: diffA.id, targetStatus: 'ADJUSTING',
    }, 40000, '缺少 requestId 被拒', 'requestId 必填');
    const trB = await api('POST', BASE + '/diff/transition', {
      requestId: rid('tr-b-analyzed'), diffId: diffB.id, targetStatus: 'ANALYZED',
    }, '偏离工单 DETECTED→ANALYZED');
    eq(trB.status, 'ANALYZED', '偏离工单进入 ANALYZED');
  });

  await step('F-05 原因分类与证据登记（只追加）', async () => {
    const reasonReq = rid('reason-a');
    const ev = { photo: `${P}-A-01`, operator: 'operator1', note: '账面 27 与流水 20 不符' };
    const r = await api('POST', BASE + '/diff/reason', {
      requestId: reasonReq, diffId: diffA.id, reasonCode: 'ON_HAND_TAMPER',
      reason: '绕过库存核心直接改账面导致盈库 7 件', evidence: ev,
    }, '登记盈库原因与证据');
    eq(r.reasonCode, 'ON_HAND_TAMPER', '原因分类落库');
    eq(r.evidenceLogged, true, '证据已只追加登记');
    ok(r.reviewId, '返回只追加复核/证据记录ID');
    eq(num(`SELECT COUNT(*) FROM wms_reconcile_review WHERE diff_id = ${diffA.id} AND action = 'REASON'`), 1,
      'REASON 行只追加 1 条');
    includes(sqlOne(`SELECT evidence_json FROM wms_reconcile_review WHERE id = ${r.reviewId}`), `${P}-A-01`,
      '证据 JSON 完整留存');
    eq(sqlOne(`SELECT reason_code FROM wms_reconcile_diff WHERE id = ${diffA.id}`), 'ON_HAND_TAMPER', '工单原因分类同步');
    const replay = await api('POST', BASE + '/diff/reason', {
      requestId: reasonReq, diffId: diffA.id, reasonCode: 'ON_HAND_TAMPER',
      reason: '绕过库存核心直接改账面导致盈库 7 件', evidence: ev,
    }, '原因证据幂等重放');
    eq(replay.replayed, true, '原因登记重放 replayed=true');
    eq(num(`SELECT COUNT(*) FROM wms_reconcile_review WHERE diff_id = ${diffA.id} AND action = 'REASON'`), 1,
      '重放未重复追加证据');
    await fail('POST', BASE + '/diff/reason', {
      requestId: rid('reason-bad-code'), diffId: diffA.id, reasonCode: 'UNKNOWN', reason: '错误原因码', evidence: 'x',
    }, 40000, '非法原因码被拒', 'reasonCode');
    await fail('POST', BASE + '/diff/reason', {
      requestId: rid('reason-no-ev'), diffId: diffA.id, reasonCode: 'COUNT_SURPLUS', reason: '无证据',
    }, 40000, '缺少证据被拒', 'evidence');
    await api('POST', BASE + '/diff/reason', {
      requestId: rid('reason-b'), diffId: diffB.id, reasonCode: 'OCCUPANCY_DRIFT',
      reason: '占用量漂移导致可用量低于四维恒等式', evidence: { photo: `${P}-B-01` },
    }, '登记偏离工单原因与证据');
    eq(num(`SELECT COUNT(*) FROM wms_reconcile_diff WHERE id = ${diffB.id} AND reason_code = 'OCCUPANCY_DRIFT'`), 1,
      '偏离工单原因分类落库');
    const d = await api('GET', `${BASE}/diff/detail?id=${diffA.id}`);
    eq(d.reviews.length, 1, '工单详情可回溯只追加证据行');
    eq(d.status, 'ANALYZED', '工单详情状态 ANALYZED');
  });

  await step('F-08 双人制复核（提交人≠复核人，冲销前必经）', async () => {
    // 未登记双人复核前禁止进入 ADJUSTING
    await fail('POST', BASE + '/diff/transition', {
      requestId: rid('adjust-no-review'), diffId: diffA.id, targetStatus: 'ADJUSTING',
    }, 40001, '缺双人复核禁止进入 ADJUSTING', '冲销前必经双人复核');
    // 同一人提交并指定自己为复核人 → 拒绝
    await failAs(TOK_OP, 'POST', BASE + '/review/submit', {
      requestId: rid('same-person'), diffId: diffA.id, reviewer: 'operator1', comment: '自审自批',
    }, 40001, '提交人与复核人相同被拒', '不得相同');
    const subReq = rid('submit-a');
    const sub = await apiAs(TOK_OP, 'POST', BASE + '/review/submit', {
      requestId: subReq, diffId: diffA.id, reviewer: 'manager1', comment: '提交冲销复核',
    }, 'operator1 提交给 manager1');
    eq(sub.submitBy, 'operator1', '提交人 operator1');
    eq(sub.reviewerBy, 'manager1', '指定复核人 manager1');
    eq(sub.reviewerAssigned, true, '复核人已指派');
    eq(num(`SELECT COUNT(*) FROM wms_reconcile_review WHERE diff_id = ${diffA.id} AND action = 'SUBMIT'`), 1,
      'SUBMIT 行只追加 1 条');
    const subReplay = await apiAs(TOK_OP, 'POST', BASE + '/review/submit', {
      requestId: subReq, diffId: diffA.id, reviewer: 'manager1', comment: '提交冲销复核',
    }, '提交复核幂等重放');
    eq(subReplay.replayed, true, '提交复核重放 replayed=true');
    // operator1 不能自己确认 manager1 的复核
    await failAs(TOK_OP, 'POST', BASE + '/review/confirm', {
      requestId: rid('confirm-wrong'), diffId: diffA.id, comment: '越权确认',
    }, 40001, '非指定复核人确认被拒', '未找到匹配的复核提交');
    const confReq = rid('confirm-a');
    const conf = await apiAs(TOK_MGR, 'POST', BASE + '/review/confirm', {
      requestId: confReq, diffId: diffA.id, comment: '核对盘点照片与账面修改记录，同意冲销',
    }, 'manager1 复核确认');
    eq(conf.submitBy, 'operator1', '确认行回指提交人 operator1');
    eq(conf.reviewerBy, 'manager1', '确认行复核人 manager1');
    eq(conf.dualCheck, 1, '双人制校验 dual_check=1');
    eq(conf.preAdjustReviewPassed, true, '冲销前复核门禁通过');
    eq(sqlOne(`SELECT dual_check FROM wms_reconcile_review WHERE id = ${conf.reviewId}`), '1', 'dual_check 落库');
    const confReplay = await apiAs(TOK_MGR, 'POST', BASE + '/review/confirm', {
      requestId: confReq, diffId: diffA.id, comment: '核对盘点照片与账面修改记录，同意冲销',
    }, '复核确认幂等重放');
    eq(confReplay.replayed, true, '复核确认重放 replayed=true');
    eq(num(`SELECT COUNT(*) FROM wms_reconcile_review WHERE diff_id = ${diffA.id} AND action = 'REVIEW'`), 1,
      'REVIEW 行只追加 1 条');
    const toAdj = await api('POST', BASE + '/diff/transition', {
      requestId: rid('tr-a-adjusting'), diffId: diffA.id, targetStatus: 'ADJUSTING',
    }, 'ANALYZED→ADJUSTING');
    eq(toAdj.status, 'ADJUSTING', '双人复核后允许进入 ADJUSTING');
    // 偏离工单同样完成双人复核并进入 ADJUSTING
    await apiAs(TOK_OP, 'POST', BASE + '/review/submit', {
      requestId: rid('submit-b'), diffId: diffB.id, reviewer: 'manager1', comment: '提交占用修复复核',
    });
    await apiAs(TOK_MGR, 'POST', BASE + '/review/confirm', {
      requestId: rid('confirm-b'), diffId: diffB.id, comment: '同意修复占用量',
    });
    const toAdjB = await api('POST', BASE + '/diff/transition', {
      requestId: rid('tr-b-adjusting'), diffId: diffB.id, targetStatus: 'ADJUSTING',
    });
    eq(toAdjB.status, 'ADJUSTING', '偏离工单进入 ADJUSTING');
  });

  await step('F-06 / F-07 冲销唯一入口、幂等与条件 UPDATE', async () => {
    await fail('POST', BASE + '/adjust/execute', {
      requestId: rid('adj-wrong-qty'), diffId: diffA.id, qty: 5, direction: 'DECREASE',
    }, 40000, '冲销数量与差异量不一致被拒', '冲销数量与差异量不一致');
    await fail('POST', BASE + '/adjust/execute', {
      requestId: rid('adj-wrong-dir'), diffId: diffA.id, qty: 7, direction: 'INCREASE',
    }, 40000, '冲销方向与差异方向相反被拒', '方向相反');
    await fail('POST', BASE + '/adjust/execute', {
      requestId: rid('adj-avail-block'), diffId: diffB.id,
    }, 40001, '占用漂移未修复禁止以在库冲销修复', '禁止以在库冲销方式修复');
    eq(num(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${INV_A}`), 27, '拒绝后账面在库量未被直接改写');

    const adjReq = rid('adjust-a');
    const adj = await api('POST', BASE + '/adjust/execute', {
      requestId: adjReq, diffId: diffA.id, remark: '按双人复核结论冲减 7 件',
    }, '执行盈库冲销');
    adjustA = adj.adjustId; adjustNo = adj.adjustNo; txnId = adj.txnId;
    ok(adjustNo && adjustNo.startsWith('V61-ADJ'), '冲销调整单号带 V61 前缀');
    eq(adj.direction, 'DECREASE', '盈库反向减少');
    eq(adj.qty, '7', '冲销数量 7');
    eq(adj.before, '27', '冲销前 27');
    eq(adj.after, '20', '冲销后 20');
    eq(adj.qtyChange, '-7', '流水 qty_change=-7');
    eq(adj.status, 'REVIEWED', '条件 UPDATE 后工单 REVIEWED');
    eq(num(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${INV_A}`), 20, '冲销后在库量回到 20');
    eq(num(`SELECT COUNT(*) FROM wms_inventory_txn WHERE id = ${txnId} AND txn_type = 'ADJUST'`), 1,
      'InventoryCoreService 写出 1 条 ADJUST 流水');
    eq(num(`SELECT qty_after - qty_before FROM wms_inventory_txn WHERE id = ${txnId}`), -7,
      '流水 qty_after - qty_before = qty_change');
    eq(sqlOne(`SELECT ref_order_no FROM wms_inventory_txn WHERE id = ${txnId}`), adjustNo,
      '流水 ref_order_no 关联冲销单号');
    eq(sqlOne(`SELECT request_id FROM wms_reconcile_adjust WHERE id = ${adjustA}`), adjReq,
      '调整单 request_id 落库');
    eq(sqlOne(`SELECT txn_id FROM wms_reconcile_adjust WHERE id = ${adjustA}`), String(txnId),
      '调整单 txn_id 指向库存流水');
    eq(sqlOne(`SELECT status FROM wms_reconcile_diff WHERE id = ${diffA.id}`), 'REVIEWED',
      '工单条件 UPDATE 影响行数=1，状态 REVIEWED');
    eq(sqlOne(`SELECT adjust_no FROM wms_reconcile_diff WHERE id = ${diffA.id}`), adjustNo,
      '工单回填冲销单号');
    eq(num(`SELECT COUNT(*) FROM wms_reconcile_review WHERE diff_id = ${diffA.id} AND action = 'ADJUST_CHECK' AND dual_check = 1`),
      1, '冲销后追加双人 ADJUST_CHECK 行');
    const adjReplay = await api('POST', BASE + '/adjust/execute', {
      requestId: adjReq, diffId: diffA.id, remark: '按双人复核结论冲减 7 件',
    }, '冲销幂等重放');
    eq(adjReplay.replayed, true, '冲销重放 replayed=true');
    eq(adjReplay.adjustNo, adjustNo, '重放返回同一冲销单号');
    eq(adjReplay.txnId, String(txnId), '重放返回同一流水ID');
    eq(num(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${adjustNo}'`), 1, '重放未重复写流水');
    eq(num(`SELECT COUNT(*) FROM wms_reconcile_adjust WHERE diff_id = ${diffA.id}`), 1, '重放未重复建调整单');
    const aPage = await api('POST', BASE + '/adjust/page', { diffId: diffA.id });
    eq(aPage.total, 1, '冲销调整单分页可查');
    const aDetail = await api('GET', `${BASE}/adjust/detail?id=${adjustA}`);
    eq(aDetail.txn.txnNo, adj.txnNo, '调整单详情回溯库存流水');
    eq(String(Number(aDetail.txn.qtyAfter) - Number(aDetail.txn.qtyBefore)), String(Number(aDetail.txn.qtyChange)),
      '调整单详情流水恒等式成立');
  });

  await step('F-11 只追加审计日志（无 deleted 列、无改删端点）', async () => {
    const rp = await api('POST', BASE + '/review/page', { pageNum: 1, pageSize: 100 });
    ok(rp.total >= 6, '复核日志分页可读全量只追加行（REASON/SUBMIT/REVIEW/ADJUST_CHECK）');
    const mine = rp.records.filter(r => String(r.requestId).startsWith(P + '-'));
    ok(mine.length >= 6, '本轮只追加复核日志 ≥ 6 条');
    ok(mine.every(r => typeof r.id === 'string' && typeof r.diffId === 'string'), '复核日志 ID 全字符串');
    ok(mine.some(r => r.action === 'REASON'), '含原因证据登记行');
    ok(mine.some(r => r.action === 'SUBMIT'), '含复核提交行');
    ok(mine.some(r => r.action === 'REVIEW' && r.dualCheck === 1 && r.submitBy !== r.reviewerBy), '含双人复核通过行');
    ok(mine.some(r => r.action === 'ADJUST_CHECK'), '含冲销流水校验行');
    eq(sqlOne(`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = '${DB_NAME}'
       AND TABLE_NAME = 'wms_reconcile_review' AND COLUMN_NAME = 'deleted'`), '0', '复核表无 deleted 列');
    eq(sqlOne(`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = '${DB_NAME}'
       AND TABLE_NAME = 'wms_reconcile_review' AND COLUMN_NAME = 'update_time'`), '0', '复核表无 update_time 列');
    await failStatus(TOK_OP, 'POST', BASE + '/review/delete', { id: 1 }, 403, '无复核删除端点（fail-closed）');
    await failStatus(TOK_OP, 'POST', BASE + '/review/update', { id: 1 }, 403, '无复核修改端点（fail-closed）');
  });

  await step('F-12 清理复核闭环（恒等式归零 + 占用修复）', async () => {
    await fail('POST', BASE + '/diff/close', {
      requestId: rid('close-b-before-repair'), diffId: diffB.id,
    }, 40001, 'REVIEWED 前不可直接闭环', '非法状态跃迁');
    // 首先尝试 AVAIL_IDENTITY 在占用未修复时执行 → 拒绝，且零库存写入
    await fail('POST', BASE + '/adjust/execute', {
      requestId: rid('avail-unrepaired'), diffId: diffB.id,
    }, 40001, '占用恒等式未恢复时拒绝完成冲销环节', '尚未修复');
    eq(num(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${INV_B}`), 10, 'AVAIL_IDENTITY 处理零库存写入');
    // 修复占用量（模拟修复冻结/分配错账），绝不改在库量
    sql(`UPDATE wms_inventory SET qty_allocated = 0 WHERE id = ${INV_B}`);
    const availFinish = await api('POST', BASE + '/adjust/execute', {
      requestId: rid('avail-repaired'), diffId: diffB.id, remark: '占用量已修复，恒等式恢复',
    }, '占用修复核验完成 ADJUSTING→REVIEWED');
    eq(availFinish.status, 'REVIEWED', '无需在库冲销，工单进入 REVIEWED');
    eq(availFinish.reversed, false, 'AVAIL_IDENTITY 未产生在库冲销流水');
    eq(availFinish.txnId, null, 'AVAIL_IDENTITY 无 ADJUST 流水');
    eq(num(`SELECT COUNT(*) FROM wms_inventory_txn WHERE location_id IN (${LOC_A}, ${LOC_B}) AND txn_type = 'ADJUST'`), 1,
      '全轮仅 1 条真实 ADJUST 流水');

    const closeReq = rid('close-a');
    const closedA = await api('POST', BASE + '/diff/close', {
      requestId: closeReq, diffId: diffA.id, comment: '清理复核：恒等式归零',
    }, '盈库工单清理复核闭环');
    eq(closedA.status, 'CLOSED', '盈库工单 CLOSED');
    eq(closedA.clean, true, '清理复核通过');
    eq(closedA.onHandGap, '0', '在库差额归零');
    eq(closedA.identityGap, '0', '可用量恒等式差额归零');
    const replayClose = await api('POST', BASE + '/diff/close', {
      requestId: closeReq, diffId: diffA.id, comment: '清理复核：恒等式归零',
    }, '闭环幂等重放');
    eq(replayClose.replayed, true, '闭环重放 replayed=true');
    eq(num(`SELECT COUNT(*) FROM wms_reconcile_review WHERE diff_id = ${diffA.id} AND action = 'CLOSE_CHECK'`), 1,
      '清理复核只追加 1 行');
    const closedB = await api('POST', BASE + '/diff/close', {
      requestId: rid('close-b'), diffId: diffB.id, comment: '占用修复已核验',
    }, '偏离工单清理复核闭环');
    eq(closedB.status, 'CLOSED', '偏离工单 CLOSED');
    eq(closedB.clean, true, '偏离工单清理复核通过');
    await fail('POST', BASE + '/diff/transition', {
      requestId: rid('closed-reopen'), diffId: diffA.id, targetStatus: 'DETECTED',
    }, 40001, 'CLOSED 终态禁止回退', '非法状态跃迁');
    const reScan = await api('POST', BASE + '/run/scan', {
      requestId: rid('scan-final'), warehouseId: WH, ownerId: OWNER, batchNo: P,
    }, '闭环后复扫');
    eq(reScan.diffCount, 0, '清理复核后复扫 0 差异');
    eq(num(`SELECT COUNT(*) FROM wms_inventory_txn WHERE location_id IN (${LOC_A}, ${LOC_B}) AND qty_after - qty_before <> qty_change`), 0,
      '全库流水恒等式仍 0 偏离');
    eq(sqlOne(`SELECT status FROM wms_reconcile_diff WHERE id = ${diffA.id}`), 'CLOSED', '工单 A 终态 CLOSED');
    eq(sqlOne(`SELECT status FROM wms_reconcile_diff WHERE id = ${diffB.id}`), 'CLOSED', '工单 B 终态 CLOSED');
  });

  await step('F-09 差异趋势与仓库/货主汇总', async () => {
    const trend = await api('POST', BASE + '/stats/trend', { days: 7, warehouseId: WH, ownerId: OWNER }, '7 日趋势');
    ok(trend.byDay.length >= 1, '按日趋势有数据');
    eq(trend.total, 2, '本仓库/货主 7 日差异合计 2 条');
    const byType = Object.fromEntries((trend.byType || []).map(x => [x.diffType + ':' + x.status, Number(x.diffCount)]));
    eq(byType['ON_HAND_EXCESS:CLOSED'], 1, '盈库已闭环 1 条');
    eq(byType['AVAIL_IDENTITY:CLOSED'], 1, '可用量偏离已闭环 1 条');
    const summary = await api('POST', BASE + '/stats/summary', { warehouseId: WH, ownerId: OWNER }, '仓库货主汇总');
    eq(summary.totalDiff, 2, '汇总差异数 2');
    eq(String(summary.byWarehouse[0].warehouseId), String(WH), '按仓库分组正确');
    eq(Number(summary.byWarehouse[0].closedCount), 2, '仓库已闭环 2');
    eq(Number(summary.byWarehouse[0].openCount), 0, '仓库待闭环 0');
    eq(String(summary.byOwner[0].ownerId), String(OWNER), '按货主分组正确');
    eq(Number(summary.byOwner[0].closedCount), 2, '货主已闭环 2');
  });

  await step('F-10 只读 CSV 导出', async () => {
    const before = num(`SELECT COUNT(*) FROM wms_reconcile_review`);
    const csv = await api('POST', BASE + '/export/diff-csv', {
      warehouseId: WH, ownerId: OWNER, status: 'CLOSED',
    }, '只读 CSV 导出');
    eq(csv.readOnly, true, '导出标记只读');
    includes(csv.contentType, 'text/csv', 'CSV contentType 正确');
    ok(csv.fileName.endsWith('.csv'), '导出文件名 .csv');
    eq(csv.headers.length, 15, '15 个中文表头');
    eq(csv.headers[0], '差异工单号', '首列中文表头');
    ok(csv.csv.startsWith('\ufeff'), '含 UTF-8 BOM 兼容 Excel 中文');
    ok(csv.csv.includes(diffA.diffNo), 'CSV 含工单 A 单号');
    ok(csv.csv.includes(diffB.diffNo), 'CSV 含工单 B 单号');
    ok(csv.csv.includes(adjustNo), 'CSV 含冲销单号');
    eq(csv.rowCount, 2, 'CSV 仅导出当前范围 2 行');
    eq(num(`SELECT COUNT(*) FROM wms_reconcile_review`), before, '导出过程零写库');
  });

  await step('F-12 越权守卫与范围收窄', async () => {
    await failAs(TOK_OWNER, 'POST', BASE + '/run/scan', {
      requestId: rid('owner-deny-run'), warehouseId: WH, ownerId: OWNER, batchNo: P,
    }, 40001, 'owner_a 越权货主扫描被拒', '无权访问该货主');
    await failAs(TOK_OP, 'POST', BASE + '/run/scan', {
      requestId: rid('wh-deny-run'), warehouseId: 4101, ownerId: OWNER,
    }, 40001, 'operator1 写越权仓库被拒', '无权操作该仓库');
    await failAs(TOK_OP, 'POST', BASE + '/snapshot/capture', {
      requestId: rid('wh-deny-snap'), warehouseId: 4102,
    }, 40001, 'operator1 采集越权仓库快照被拒', '无权操作该仓库');
    await failAs(TOK_OP, 'POST', BASE + '/diff/page', { warehouseId: 4102 }, 403,
      'operator1 查越权仓库工单 403', '无权访问该仓库');
    await failAs(TOK_OP, 'POST', BASE + '/run/page', { ownerId: 1002 }, 403,
      'operator1 查越权货主任务 403', '无权访问该货主');
    await failAs(TOK_OP, 'POST', BASE + '/stats/summary', { warehouseId: 4102 }, 403,
      'operator1 查越权仓库汇总 403', '无权访问该仓库');
    await failAs(TOK_OP, 'POST', BASE + '/export/diff-csv', { ownerId: 1002 }, 403,
      'operator1 导出越权货主 403', '无权访问该货主');
    await failAs(TOK_OWNER, 'GET', `${BASE}/run/detail?id=${runId}`, null, 403,
      'owner_a 越权查任务详情 403', '无权访问');
    await failAs(TOK_OWNER, 'GET', `${BASE}/diff/detail?id=${diffA.id}`, null, 403,
      'owner_a 越权查工单详情 403', '无权访问');
    await failAs(TOK_OWNER, 'GET', `${BASE}/adjust/detail?id=${adjustA}`, null, 403,
      'owner_a 越权查调整单详情 403', '无权访问');
    const scoped = await apiAs(TOK_OP, 'POST', BASE + '/diff/page', { pageNum: 1, pageSize: 50 });
    ok(scoped.records.every(r => String(r.warehouseId) === '1001' && String(r.ownerId) === '1001'),
      'operator1 列表范围自动收窄到授权仓库与货主');
  });

  await step('收尾清理复核（按 ${P}- 前缀归零）', async () => {
    cleanup();
    const counts = [
      ['wms_reconcile_run', `SELECT COUNT(*) FROM wms_reconcile_run WHERE request_id LIKE '${P}-%' OR run_no LIKE '${P}-%'`],
      ['wms_reconcile_diff', `SELECT COUNT(*) FROM wms_reconcile_diff WHERE request_id LIKE '${P}-%' OR diff_no LIKE '${P}-%'`],
      ['wms_reconcile_adjust', `SELECT COUNT(*) FROM wms_reconcile_adjust WHERE request_id LIKE '${P}-%' OR adjust_no LIKE '${P}-%'`],
      ['wms_reconcile_review', `SELECT COUNT(*) FROM wms_reconcile_review WHERE request_id LIKE '${P}-%'`],
      ['wms_inventory_snapshot', `SELECT COUNT(*) FROM wms_inventory_snapshot WHERE request_id LIKE '${P}-%' OR snapshot_no LIKE '${P}-%'`],
      ['wms_inventory', `SELECT COUNT(*) FROM wms_inventory WHERE batch_no LIKE '${P}%' OR id IN (${INV_IDS.join(',')})`],
      ['wms_inventory_txn', `SELECT COUNT(*) FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR ref_order_no LIKE '${P}-%'`],
      ['wms_location', `SELECT COUNT(*) FROM wms_location WHERE id IN (${LOC_IDS.join(',')})`],
      ['wms_sku', `SELECT COUNT(*) FROM wms_sku WHERE id = ${SKU} AND sku_code = 'V61-E2E-SKU'`],
      ['wms_warehouse.wms_request_log', `SELECT COUNT(*) FROM wms_warehouse.wms_request_log WHERE request_id LIKE '${P}-%'`],
      ['wms_inventory.wms_request_log', `SELECT COUNT(*) FROM wms_inventory.wms_request_log WHERE request_id LIKE '${P}-%'`],
      ['sys_session', `SELECT COUNT(*) FROM sys_session WHERE token LIKE 'v61-${RUN}-%'`],
    ];
    for (const [name, query] of counts) {
      eq(sql(query).trim(), '0', `清理后 ${name} 归零`);
    }
    eq(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE location_id IN (${LOC_A}, ${LOC_B}) AND qty_after - qty_before <> qty_change`), '0',
      '清理后全库流水恒等式 0 偏离');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_reconcile_diff WHERE diff_no = 'V61-SEED-DIFF-001' AND status = 'CLOSED'`), '1',
      '中文种子工单未受影响');
    eq(sqlOne(`SELECT COUNT(*) FROM sys_menu WHERE id IN (611101,611102,611103)`), '3', '菜单种子未受影响');
  });

  console.log(`\nV6.1 结果：${checks}/${checks} 断言通过`);
  shutdown(0);
}

mainRun().catch((e) => {
  console.error(`\nV6.1 失败：${e.message}`);
  try { cleanup(); } catch { /* ignore */ }
  shutdown(1);
});
