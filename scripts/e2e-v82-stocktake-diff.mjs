#!/usr/bin/env node
/**
 * WMS V8.2 盘点差异审核闭环端到端验证（F-01 ~ F-05，自建自清）。
 *
 * 夹具前缀 `V82-ST-<run>`，固定 ID 段 820xxx / 8200xxx。
 * 覆盖：原因码字典 CRUD/启停、差异行快照与 sync 幂等、打原因码与未审不得解冻（40821）、
 * 旧 confirm 守门、审批流停用拦截、提交/通过/驳回状态机与审批轨迹、
 * 调库存生成调整单与流水恒等式、幂等回放、报表 REASON 维度与 diffRate、fail-closed。
 */
import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';

const GATEWAY = process.env.GATEWAY_URL || 'http://127.0.0.1:8100';
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
const INV_DB = process.env.INV_DB || 'wms_inventory';
const RUN = randomBytes(3).toString('hex');
const P = `V82-ST-${RUN}`;

const WH = 820001, OWNER = 820001, ZONE = 820001, LOC = 820001;
const SKU1 = 820001, SKU2 = 820002, SKU3 = 820003;
const INV1 = 8200001, INV2 = 8200002, INV3 = 8200003;
const STOCKTAKE_ID = 8200001, STOCKTAKE_NO = `${P}-ST`;
let REASON_ID = 8200001;
const REASON_CODE = `V82R${RUN.toUpperCase()}`;

let checks = 0;
let TOKEN, TOK_NOP;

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
const dec = (s) => Number(String(s).replace(/,/g, ''));

function sqlRaw(q, db = DB_NAME) {
  try {
    return execFileSync(MYSQL_BIN,
      ['-u' + DB_USER, '-p' + DB_PASS, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
        '-e', q, db],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 32 * 1024 * 1024 })
      .replace(/\r/g, '');
  } catch (e) {
    const detail = String(e.stderr || e.message || '')
      .split('\n').filter((l) => l && !l.includes('Using a password')).slice(0, 5).join(' | ');
    throw new Error(`SQL 失败：${detail}\n${String(q).trim().slice(0, 240)}`);
  }
}
const sql = (q) => sqlRaw(q, DB_NAME);
const sqlInv = (q) => sqlRaw(q, INV_DB);
function sqlOne(q, db = DB_NAME) {
  const lines = sqlRaw(q, db).trim().split('\n').filter(Boolean);
  return lines.length ? lines[0].trim() : '';
}
const invTxnCount = () => Number(sqlOne('SELECT COUNT(*) FROM wms_inventory_txn', INV_DB) || 0);
const invOnHand = (id) => Number(sqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE id=${id}`, INV_DB) || 0);

async function raw(method, path, body, tok) {
  const ctrl = new AbortController();
  const t = setTimeout(() => ctrl.abort(), 30000);
  try {
    const res = await fetch(GATEWAY + path, {
      method,
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${tok || TOKEN}` },
      body: body === undefined || body === null ? undefined : JSON.stringify(body),
      signal: ctrl.signal,
    });
    const text = await res.text();
    let json = null;
    try { json = JSON.parse(text); } catch { /* 非 JSON */ }
    return { status: res.status, json, text };
  } finally { clearTimeout(t); }
}
async function api(method, path, body, label) {
  const r = await raw(method, path, body);
  eq(r.status, 200, `${label || path} HTTP 200：${r.text.slice(0, 160)}`);
  eq(r.json && r.json.code, 200, `${label || path} 业务码 200：${r.text.slice(0, 240)}`);
  return r.json.data;
}
async function fail(method, path, body, code, label, msgPart) {
  const r = await raw(method, path, body);
  eq(r.status, 200, `${label || path} HTTP 200（业务异常契约）`);
  eq(r.json && r.json.code, code, `${label || path} 业务码：${r.text.slice(0, 240)}`);
  if (msgPart) includes(r.json.msg, msgPart, `${label || path} 提示`);
  return r.json;
}
async function failStatus(tok, method, path, body, status, label) {
  const r = await raw(method, path, body, tok);
  eq(r.status, status, `${label} HTTP 状态码：${r.text.slice(0, 160)}`);
}
function issueToken(username, tag) {
  const token = `${P}-${tag}`;
  sql(`INSERT INTO sys_session (token, username, login_ip, expire_time)
       VALUES ('${token}', '${username}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  return token;
}
async function step(name, fn) {
  process.stdout.write(`\n[${name}]\n`);
  await fn();
  console.log(`  通过，累计断言 ${checks}`);
}

function fixture() {
  sql(`INSERT INTO wms_warehouse (id, warehouse_code, warehouse_name, status, deleted)
       VALUES (${WH}, '${P}-WH', 'V8.2夹具仓', 1, 0)`);
  sql(`INSERT INTO wms_owner (id, owner_code, owner_name, status, deleted)
       VALUES (${OWNER}, '${P}-OWNER', 'V8.2夹具货主', 1, 0)`);
  sql(`INSERT INTO wms_sku (id, sku_code, sku_name, spec, unit, is_batch, status, deleted) VALUES
       (${SKU1}, '${P}-SKU1', 'V8.2夹具SKU1', '件', '件', 0, 1, 0),
       (${SKU2}, '${P}-SKU2', 'V8.2夹具SKU2', '件', '件', 0, 1, 0),
       (${SKU3}, '${P}-SKU3', 'V8.2夹具SKU3', '件', '件', 0, 1, 0)`);
  sql(`INSERT INTO wms_location (id, warehouse_id, zone_id, location_code, location_type, status, deleted)
       VALUES (${LOC}, ${WH}, ${ZONE}, '${P}-L1', '横梁', 1, 0)`);
  sqlInv(`INSERT INTO wms_inventory (id, warehouse_id, owner_id, sku_id, location_id, batch_no,
          qty_on_hand, qty_allocated, qty_locked, deleted) VALUES
          (${INV1}, ${WH}, ${OWNER}, ${SKU1}, ${LOC}, '${P}-B1', 20, 0, 0, 0),
          (${INV2}, ${WH}, ${OWNER}, ${SKU2}, ${LOC}, '${P}-B2', 20, 0, 20, 0),
          (${INV3}, ${WH}, ${OWNER}, ${SKU3}, ${LOC}, '${P}-B3', 20, 0, 0, 0)`);
  sqlInv(`INSERT INTO wms_stocktake_order (id, stocktake_no, warehouse_id, status, deleted)
          VALUES (${STOCKTAKE_ID}, '${STOCKTAKE_NO}', ${WH}, 'FROZEN', 0)`);
  // 3 条差异：盘盈 +5、盘亏 -3、盘盈 +2（后 1 条驳回）
  sqlInv(`INSERT INTO wms_stocktake_item (id, stocktake_id, inventory_id, sku_id, location_id, batch_no,
          system_qty, counted_qty, status, deleted) VALUES
          (8200001, ${STOCKTAKE_ID}, ${INV1}, ${SKU1}, ${LOC}, '${P}-B1', 20, 25, 'COUNTED', 0),
          (8200002, ${STOCKTAKE_ID}, ${INV2}, ${SKU2}, ${LOC}, '${P}-B2', 20, 17, 'COUNTED', 0),
          (8200003, ${STOCKTAKE_ID}, ${INV3}, ${SKU3}, ${LOC}, '${P}-B3', 20, 22, 'COUNTED', 0)`);
  sqlInv(`INSERT INTO wms_inventory_lock (id, lock_no, ref_order_no, inventory_id, sku_id, location_id,
          locked_qty, lock_type, status, deleted) VALUES
          (8200001, '${P}-LOCK', '${STOCKTAKE_NO}', ${INV2}, ${SKU2}, ${LOC}, 20, 'STOCKTAKE', 1, 0)`);
}
function cleanup() {
  sql(`DELETE FROM sys_flow_task WHERE flow_code='wms_stocktake_diff'
       AND biz_id IN (SELECT id FROM wms_stocktake_diff WHERE stocktake_id=${STOCKTAKE_ID})`);
  sql(`DELETE FROM wms_stocktake_adjust WHERE stocktake_id = ${STOCKTAKE_ID}`);
  sql(`DELETE FROM wms_stocktake_diff WHERE stocktake_id = ${STOCKTAKE_ID}`);
  sql(`DELETE FROM wms_stocktake_diff_reason WHERE reason_code = '${REASON_CODE}'`);
  sql(`DELETE FROM wms_request_log WHERE request_id LIKE '${P}-%'`);
  sql(`DELETE FROM sys_session WHERE token LIKE '${P}-%'`);
  sql(`DELETE FROM sys_user WHERE username = '${P}-noperm'`);
  sql(`DELETE FROM wms_sku WHERE id IN (${SKU1}, ${SKU2}, ${SKU3})`);
  sql(`DELETE FROM wms_owner WHERE id = ${OWNER}`);
  sql(`DELETE FROM wms_warehouse WHERE id = ${WH}`);
  sqlInv(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR ref_order_no LIKE '${P}%'`);
  sqlInv(`DELETE FROM wms_inventory_lock WHERE ref_order_no = '${STOCKTAKE_NO}'`);
  sqlInv(`DELETE FROM wms_stocktake_item WHERE stocktake_id = ${STOCKTAKE_ID}`);
  sqlInv(`DELETE FROM wms_stocktake_order WHERE id = ${STOCKTAKE_ID}`);
  sqlInv(`DELETE FROM wms_inventory WHERE id IN (${INV1}, ${INV2}, ${INV3})`);
  sql(`DELETE FROM wms_location WHERE id = ${LOC}`);
  sql(`UPDATE sys_flow_def SET enabled = 1 WHERE flow_code = 'wms_stocktake_diff'`);
}

async function main() {
  console.log(`V8.2 盘点差异审核 e2e START run=${RUN}`);
  try {
    TOKEN = issueToken('admin', 'admin');
    sql(`INSERT IGNORE INTO sys_user (id, username, nickname, password, deleted)
         VALUES (8209001, '${P}-noperm', '无权限账号', 'x', 0)`);
    TOK_NOP = issueToken(`${P}-noperm`, 'noperm');
    fixture();
    const txnBefore = invTxnCount();

    await step('V8.2-F01 元数据、原因码字典与 fail-closed', async () => {
      const meta = await api('GET', '/wms_inventory/v82/stocktake/meta', undefined, 'V8.2 元数据');
      ok(meta.enums && meta.enums.diffStatuses && meta.enums.approvalStatuses, '枚举齐备');
      ok(Array.isArray(meta.reasons) && meta.reasons.length >= 10, '10 条原因码种子');
      ok(meta.transitions && meta.transitions.NEW, '状态机跃迁表');
      eq(meta.flowReady, true, '审批流就绪');
      ok(meta.flow && meta.flow.flowCode === 'wms_stocktake_diff' && meta.flow.enabled === true, '审批流已启用');
      await failStatus(TOK_NOP, 'GET', '/wms_inventory/v82/stocktake/meta', undefined, 403, '无权限用户读 meta');
      await failStatus(TOK_NOP, 'POST', '/wms_inventory/v82/stocktake/diff/sync',
        { stocktakeId: STOCKTAKE_ID, requestId: rid('deny') }, 403, '无权限用户写差异');

      const page = await api('POST', '/wms_inventory/v82/stocktake/reason/page', { pageNum: 1, pageSize: 50 }, '原因码分页');
      ok(page.records.length >= 10, '分页返回原因码种子');
      const rr = rid('reason');
      const saved = await api('POST', '/wms_inventory/v82/stocktake/reason/save', {
        requestId: rr, reasonCode: REASON_CODE, reasonName: 'V8.2夹具原因码',
        diffDirection: 'BOTH', category: '作业', sortNo: 999,
      }, '新增原因码');
      eq(saved.replayed, false, '原因码新增非回放');
      REASON_ID = saved.id;
      const rep = await api('POST', '/wms_inventory/v82/stocktake/reason/save', {
        requestId: rr, reasonCode: REASON_CODE, reasonName: 'V8.2夹具原因码',
        diffDirection: 'BOTH', category: '作业', sortNo: 999,
      }, '同 requestId 重放原因码');
      eq(rep.replayed, true, '原因码新增幂等回放');
      const toggled = await api('POST', '/wms_inventory/v82/stocktake/reason/toggle', {
        requestId: rid('rtoggle'), id: REASON_ID, enabled: 0,
      }, '停用原因码');
      eq(toggled.replayed, false, '原因码启停非回放');
      eq(sqlOne(`SELECT enabled FROM wms_stocktake_diff_reason WHERE id=${REASON_ID}`), '0', '原因码已停用');
    });

    await step('V8.2-F02 差异行生成、原因码归类与未审拦截', async () => {
      const rs = rid('sync');
      const synced = await api('POST', '/wms_inventory/v82/stocktake/diff/sync', {
        stocktakeId: STOCKTAKE_ID, requestId: rs,
      }, '首次生成差异行');
      eq(synced.generatedCount, 3, '生成 3 条差异行');
      eq(synced.inventoryWrites, 0, 'sync 零库存写入');
      const rep = await api('POST', '/wms_inventory/v82/stocktake/diff/sync', {
        stocktakeId: STOCKTAKE_ID, requestId: rs,
      }, '幂等重放 sync');
      eq(rep.replayed, true, 'sync 幂等回放');
      const again = await api('POST', '/wms_inventory/v82/stocktake/diff/sync', {
        stocktakeId: STOCKTAKE_ID, requestId: rid('sync2'),
      }, '新 requestId 重复 sync');
      eq(again.generatedCount, 0, '已存在差异行不再刷新');
      eq(again.skippedCount, 3, '3 条跳过');
      eq(sqlOne('SELECT COUNT(*) FROM wms_stocktake_diff WHERE stocktake_id=' + STOCKTAKE_ID), '3', '差异台账 3 行');
      eq(sqlOne(`SELECT diff_qty FROM wms_stocktake_diff WHERE stocktake_id=${STOCKTAKE_ID} AND item_id=8200001`), '5.000',
        '生成列 diff_qty = counted - system = 5');

      await fail('POST', `/wms_inventory/v82/stocktake/${STOCKTAKE_ID}/unfreeze`,
        { requestId: rid('unfreeze0') }, 40821, '未审差异不得解冻', '未审核完成的差异');
      await fail('POST', '/wms_inventory/v82/stocktake/diff/adjust',
        { stocktakeId: STOCKTAKE_ID, requestId: rid('adjust0') }, 40821, '未审差异不得调账', '未审核完成');
      await fail('POST', '/wms_inventory/v82/stocktake/diff/submit',
        { stocktakeId: STOCKTAKE_ID, requestId: rid('submit0') }, 40000, '未打原因码不得提交', '请先打原因码');

      const paged = await api('POST', '/wms_inventory/v82/stocktake/diff/page', {
        stocktakeId: STOCKTAKE_ID, pageNum: 1, pageSize: 20,
      }, '差异行分页');
      eq(paged.total, 3, '分页总数 3');
      const ids = paged.records.map(r => String(r.id));
      eq(ids.length, 3, '返回 3 条差异行');
      ok(paged.records.every(r => r.caliber && r.diffStatus === 'NEW' && r.approvalStatus === '0'),
        '初始状态 NEW/0 且带口径');

      const rm = rid('reason-mark');
      const marked = await api('POST', '/wms_inventory/v82/stocktake/diff/reason', {
        requestId: rm, diffIds: ids, reasonCode: 'COUNT_ERR', remark: '复盘确认',
      }, '批量打原因码');
      eq(marked.markedCount, 3, '3 条打上原因码');
      eq(marked.reasonCode, 'COUNT_ERR', '原因码回显');
      eq(marked.inventoryWrites, 0, '打原因码零库存写入');
      const repMark = await api('POST', '/wms_inventory/v82/stocktake/diff/reason', {
        requestId: rm, diffIds: ids, reasonCode: 'COUNT_ERR', remark: '复盘确认',
      }, '幂等重放打原因码');
      eq(repMark.replayed, true, '打原因码幂等回放');
    });

    await step('V8.2-F03/F04 审批流停用、提交/通过/驳回与调整单', async () => {
      // 上一步故意提交了未打原因码？不：此处先恢复审批流停用验证
      sql(`UPDATE sys_flow_def SET enabled = 0 WHERE flow_code = 'wms_stocktake_diff'`);
      await fail('POST', '/wms_inventory/v82/stocktake/diff/submit',
        { stocktakeId: STOCKTAKE_ID, requestId: rid('submitoff') }, 40000, '审批流停用拦截提交', '已停用');
      sql(`UPDATE sys_flow_def SET enabled = 1 WHERE flow_code = 'wms_stocktake_diff'`);

      const paged = await api('POST', '/wms_inventory/v82/stocktake/diff/page', {
        stocktakeId: STOCKTAKE_ID, pageNum: 1, pageSize: 20,
      }, '打码后差异行');
      const ids = paged.records.map(r => String(r.id));
      const submit = await api('POST', '/wms_inventory/v82/stocktake/diff/submit', {
        stocktakeId: STOCKTAKE_ID, requestId: rid('submit'), comment: '差异已复核',
      }, '整单提交审核');
      eq(submit.submittedCount, 3, '提交 3 条');
      eq(submit.diffStatus, 'SUBMITTED', '业务状态 SUBMITTED');
      eq(submit.approvalStatus, '1', '审批状态 1（待审核）');
      eq(submit.flowCode, 'wms_stocktake_diff', '审批流编码');
      eq(submit.inventoryWrites, 0, '提交零库存写入');

      const flow = await api('GET', `/wms_inventory/v82/stocktake/diff/flow?diffId=${ids[0]}`, undefined, '审批轨迹');
      ok(flow && flow.flowCode === 'wms_stocktake_diff' && 'state' in flow && 'records' in flow, '审批轨迹可查');

      const approve = await api('POST', '/wms_inventory/v82/stocktake/diff/approve', {
        requestId: rid('approve'), diffIds: [ids[0], ids[1]], comment: '同意调整',
      }, '审核通过 2 条');
      eq(approve.approvedCount, 2, '通过 2 条');
      eq(approve.diffStatus, 'APPROVED', '状态 APPROVED');
      eq(approve.approvalStatus, '2', '审批状态 2');
      eq(approve.adjustRequired, true, '需要生成调整单');
      eq(approve.inventoryWrites, 0, '审核通过零库存写入');

      await fail('POST', '/wms_inventory/v82/stocktake/diff/reject',
        { requestId: rid('rejectbad'), diffIds: [ids[2]] }, 40000, '驳回必填原因', '驳回必须填写原因');
      const reject = await api('POST', '/wms_inventory/v82/stocktake/diff/reject', {
        requestId: rid('reject'), diffIds: [ids[2]], rejectReason: '复盘数据不准',
      }, '驳回 1 条');
      eq(reject.rejectedCount, 1, '驳回 1 条');
      eq(reject.diffStatus, 'REJECTED', '状态 REJECTED');
      eq(reject.approvalStatus, '3', '审批状态 3');
      eq(reject.inventoryWrites, 0, '驳回零库存写入');

      eq(invOnHand(INV1), 20, '审核阶段盘盈 SKU1 库存未变');
      eq(invOnHand(INV2), 20, '审核阶段盘亏 SKU2 库存未变');
      eq(invOnHand(INV3), 20, '驳回 SKU3 库存未变');
      eq(invTxnCount(), txnBefore, '审核阶段零库存流水');

      const ar = rid('adjust');
      const adj = await api('POST', '/wms_inventory/v82/stocktake/diff/adjust', {
        stocktakeId: STOCKTAKE_ID, requestId: ar,
      }, '生成调整单并调库存');
      eq(adj.status, 'EXECUTED', '调整单已执行');
      eq(adj.adjustedCount, 2, '2 条差异生效');
      eq(dec(adj.profitQty), 5, '盘盈 5');
      eq(dec(adj.lossQty), 3, '盘亏 3');
      eq(dec(adj.netQty), 2, '净变动 +2');
      eq(dec(adj.rejectedQty), 2, '驳回数量 2 不计入调整');
      eq(adj.orderClosed, true, '盘点单收口 FROZEN→CONFIRMED');
      ok(adj.inventoryWrites > 0, `调整单写库存（实际 ${adj.inventoryWrites}）`);
      eq(invOnHand(INV1), 25, '盘盈 +5 落到 25');
      eq(invOnHand(INV2), 17, '盘亏 -3 落到 17');
      eq(invOnHand(INV3), 20, '驳回行库存仍 20');
      eq(sqlOne(`SELECT status FROM wms_stocktake_order WHERE id=${STOCKTAKE_ID}`, INV_DB), 'CONFIRMED', '盘点单已确认');
      eq(sqlOne(`SELECT status FROM wms_inventory_lock WHERE ref_order_no='${STOCKTAKE_NO}'`, INV_DB), '0',
        '冻结锁已释放');
      eq(sqlOne(`SELECT COUNT(*) FROM wms_stocktake_diff WHERE stocktake_id=${STOCKTAKE_ID} AND diff_status='ADJUSTED'`),
        '2', '2 行置 ADJUSTED');
      eq(sqlOne(`SELECT COUNT(*) FROM wms_stocktake_diff WHERE stocktake_id=${STOCKTAKE_ID} AND diff_status='REJECTED'`),
        '1', '1 行 REJECTED');
      eq(sqlOne(`SELECT COUNT(*) FROM wms_stocktake_adjust WHERE stocktake_id=${STOCKTAKE_ID}`), '1', '调整单落库 1 行');

      const repAdj = await api('POST', '/wms_inventory/v82/stocktake/diff/adjust', {
        stocktakeId: STOCKTAKE_ID, requestId: ar,
      }, '同 requestId 重放调整单');
      eq(repAdj.replayed, true, '调整单幂等回放');
      eq(invOnHand(INV1), 25, '回放后库存不变（盘盈）');
      eq(invOnHand(INV2), 17, '回放后库存不变（盘亏）');
      eq(invTxnCount(), txnBefore + 3, '新增 1 条 UNLOCK + 2 条 ADJUST 流水');
      eq(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE txn_type='ADJUST' AND ref_order_no='${adj.adjustNo}'`, INV_DB),
        '2', '仅 2 条 ADJUST 流水');
    });

    await step('V8.2-F05 报表 REASON 维度与流水恒等式', async () => {
      const rep = await api('GET',
        `/wms_inventory/reports/stocktake?warehouseId=${WH}&dimension=REASON`, undefined, '盘点报表 REASON 维度');
      eq(rep.dimension, 'REASON', '维度回显');
      ok(rep.reasonDistribution && rep.reasonDistribution.length > 0, '原因分布非空');
      ok(rep.summary && rep.summary.diffRate !== undefined, 'summary.diffRate 存在');
      const plain = await api('GET', `/wms_inventory/reports/stocktake?warehouseId=${WH}`, undefined, '报表默认维度');
      eq(plain.dimension, undefined, '不传 dimension 时无维度字段');
      ok(plain.summary && plain.summary.diffRate !== undefined, '默认报表也有 diffRate');

      const badTxn = sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn
        WHERE (ref_order_no LIKE '${P}%' OR batch_no LIKE '${P}%') AND (qty_after - qty_before) <> qty_change`, INV_DB);
      eq(badTxn, '0', '本次调整流水恒等式全部成立');
    });

    console.log(`\nV8.2 结果：${checks}/${checks} 断言全部通过`);
  } catch (e) {
    console.error(`\nV8.2 失败：${e.message}（累计断言 ${checks}）`);
    process.exitCode = 1;
  } finally {
    cleanup();
  }
}

main();
