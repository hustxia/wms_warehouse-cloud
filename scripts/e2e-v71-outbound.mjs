#!/usr/bin/env node
/**
 * WMS V7.1 出库域端到端验证（O-F01 ~ O-F05，自建自清）。
 *
 * 夹具前缀 `V71-OUT-<run>` 与固定夹具 ID（720xxx），不触碰既有 seed 现场、不写库存数量。
 * 覆盖：时效口径列转行与只读回显、承诺时效 NORMAL→AT_RISK→BREACHED 与超时日志只追加、
 * 短拣确认与补拣状态机、缺货关闭只追加且订单不置已发运、履约看板同口径。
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
const P = `V71-OUT-${RUN}`;

const WH = 720001, OWNER = 720001, CUSTOMER = 720001, SKU = 720001, LOC = 720001;
const ORDER_ID = 7200001, ITEM_ID = 7200001, PICK_ID = 7200001;
const CARRIER = `${P}-CAR`;
const BASE = '/wms_outbound_order/v71';

let checks = 0;
let TOKEN, TOK_OP, TOK_NOP;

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
function sqlDateAdd(minutes) {
  return sqlOne(`SELECT DATE_FORMAT(DATE_ADD(NOW(), INTERVAL ${minutes} MINUTE), '%Y-%m-%d %H:%i:%s')`);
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
  const token = `v71-out-${RUN}-${tag}`;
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
  sql(`DELETE FROM wms_sla_policy WHERE request_id LIKE '${P}-%' OR policy_code LIKE '${P}-%'`);
  sql(`DELETE FROM wms_sla_breach_log WHERE request_id LIKE '${P}-%' OR order_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_outbound_sla WHERE request_id LIKE '${P}-%' OR order_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_stockout_close WHERE request_id LIKE '${P}-%' OR order_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_repick_task WHERE request_id LIKE '${P}-%' OR order_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_pick_task WHERE order_id = ${ORDER_ID}`);
  sql(`DELETE FROM wms_outbound_order_item WHERE order_id = ${ORDER_ID}`);
  sql(`DELETE FROM wms_outbound_order WHERE id = ${ORDER_ID}`);
  sql(`DELETE FROM wms_request_log WHERE request_id LIKE '${P}-%'`);
  sql(`DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM sys_session WHERE token LIKE 'v71-out-${RUN}-%'`);
  sqlRaw(`DELETE FROM sys_user WHERE username = 'v71_out_no_perm'`);
}

function setup() {
  cleanup();
  TOKEN = issueToken('admin', 'admin');
  TOK_OP = issueToken('operator1', 'op');
  sqlRaw(`INSERT INTO sys_user (id, username, password, nickname, deleted)
          VALUES (7200099, 'v71_out_no_perm', 'x', 'V7.1 出库无权限夹具', 0)`);
  TOK_NOP = issueToken('v71_out_no_perm', 'nop');
  sql(`INSERT INTO wms_outbound_order
       (id, order_no, order_type, warehouse_id, owner_id, customer_id, carrier, status, deleted)
       VALUES (${ORDER_ID}, '${P}-OUT', 'SALE', ${WH}, ${OWNER}, ${CUSTOMER}, '${CARRIER}', 'PICKING', 0)`);
  sql(`INSERT INTO wms_outbound_order_item
       (id, order_id, line_no, sku_id, batch_no, order_qty, allocated_qty, picked_qty, shipped_qty, status, deleted)
       VALUES (${ITEM_ID}, ${ORDER_ID}, 1, ${SKU}, '${P}-B1', 100, 60, 60, 0, 'PARTIAL', 0)`);
  sql(`INSERT INTO wms_pick_task
       (id, task_no, order_id, item_id, sku_id, location_id, batch_no, wave_no, task_qty, picked_qty,
        status, assignee_id, owner_id, deleted)
       VALUES (${PICK_ID}, '${P}-PICK', ${ORDER_ID}, ${ITEM_ID}, ${SKU}, ${LOC}, '${P}-B1', '${P}-WAVE',
        40, 0, 'ASSIGNED', 10002, ${OWNER}, 0)`);
}

// ==================== 执行 ====================
setup();
try {
  const invBefore = sqlOne(`SELECT COUNT(*) FROM wms_inventory.wms_inventory_txn`);

  await step('O-F01 元数据 / fail-closed / 时效口径列转行 / 承诺只读', async () => {
    const meta = await api('GET', `${BASE}/meta`, undefined, '出库元数据');
    ok(meta && meta.enums && meta.enums.promiseTypes && meta.enums.scopeTypes && meta.repick, '元数据含时效/口径/补拣枚举');
    await failStatus(TOK_NOP, 'GET', `${BASE}/meta`, undefined, 403, '无权限读元数据 403');
    await failStatus(TOK_NOP, 'POST', `${BASE}/board`, {}, 403, '无权限读履约看板 403');

    // 种子已含 DEFAULT/PICK_DONE=240 分钟，新增 CARRIER=60 与 CUSTOMER=90 构成三档命中
    const pp0 = await api('POST', `${BASE}/policy/page`, { enabled: 1 }, '口径分页（种子）');
    ok(pp0.total >= 4, '种子口径列转行可查');

    const car = await api('POST', `${BASE}/policy/save`, {
      requestId: rid('pol-car'), policyCode: `${P}-CAR`,
      scopeType: 'CARRIER', carrier: CARRIER, promiseType: 'PICK_DONE', promiseMinutes: 60, atRiskMinutes: 20, priority: 10,
    }, '新增承运商口径');
    eq(car.carrier, CARRIER, '承运商口径');
    await fail('POST', `${BASE}/policy/save`, {
      requestId: rid('pol-car-dup'), policyCode: `${P}-CAR2`,
      scopeType: 'CARRIER', carrier: CARRIER, promiseType: 'PICK_DONE', promiseMinutes: 50,
    }, 40001, '同范围同节点重复口径拒绝');
    const cus = await api('POST', `${BASE}/policy/save`, {
      requestId: rid('pol-cus'), policyCode: `${P}-CUS`,
      scopeType: 'CUSTOMER', customerId: CUSTOMER, promiseType: 'PICK_DONE', promiseMinutes: 90, atRiskMinutes: 20, priority: 5,
    }, '新增客户口径');
    eq(cus.customerId, CUSTOMER, '客户口径');
    await fail('POST', `${BASE}/policy/save`, {
      requestId: rid('pol-bad-risk'), scopeType: 'DEFAULT', promiseType: 'PICK_DONE',
      promiseMinutes: 60, atRiskMinutes: 61,
    }, 40000, '临界阈值超过承诺时效拒绝');
    const pp = await api('POST', `${BASE}/policy/page`, { enabled: 1 }, '口径分页');
    ok(pp.total >= 3, '夹具口径可查');

    // 业务字段只读：promiseTime/status/promiseMinutes 不接受改写
    await fail('POST', `${BASE}/sla/create`, {
      requestId: rid('sla-ro'), orderNo: `${P}-OUT`, promiseType: 'PICK_DONE',
      promiseTime: '2030-01-01 00:00:00', status: 'BREACHED',
    }, 40001, '承诺时效只读字段拒绝改写');

    const created = await api('POST', `${BASE}/sla/create`, {
      requestId: rid('sla-create'), orderNo: `${P}-OUT`, promiseType: 'PICK_DONE',
      baseTime: sqlDateAdd(-45),
    }, '创建承诺时效（最小时效口径命中）');
    eq(created.reused, false, '首次创建');
    eq(created.promiseMinutes, 60, '按最小时效口径命中 CARRIER=60（由口径计算，不接受入参改写）');
    eq(created.policyCode, `${P}-CAR`, '命中承运商规则');
    eq(created.status, 'NORMAL', '初始 NORMAL（由口径计算）');
    eq(created.noInventoryWrite, true, '零库存写标记');
    ok(created.matchedRules.length >= 3, '回显三条命中口径');
    const reused = await api('POST', `${BASE}/sla/create`, {
      requestId: rid('sla-reuse'), orderNo: `${P}-OUT`, promiseType: 'PICK_DONE',
    }, '同单同节点重复创建');
    eq(reused.reused, true, '同单同节点只一条承诺记录');
    eq(reused.id, created.id, '回放既有 SLA');
    eq(num(`SELECT COUNT(*) FROM wms_outbound_sla WHERE order_id = ${ORDER_ID} AND promise_type = 'PICK_DONE'`), 1, '承诺表唯一一行');
    const detail = await api('GET', `${BASE}/sla/detail?id=${created.id}`, undefined, '承诺详情');
    eq(detail.slaNo, created.slaNo, '详情编号一致');
  });

  await step('O-F02 时效判定 NORMAL→AT_RISK→BREACHED + 超时日志只追加', async () => {
    const slaId = sqlOne(`SELECT id FROM wms_outbound_sla WHERE order_id = ${ORDER_ID} AND promise_type = 'PICK_DONE'`);
    // baseTime=-45 分 + promise 60 分 = 未来 15 分，atRisk=20 → 首次扫描 AT_RISK
    const scan1 = await api('POST', `${BASE}/sla/scan`, {
      requestId: rid('scan-risk'), orderNo: `${P}-OUT`, promiseType: 'PICK_DONE',
    }, '扫描临界预警');
    eq(scan1.atRisk, 1, '1 条进入 AT_RISK');
    eq(scan1.breached, 0, '尚无超时');
    eq(scan1.logsAdded, 0, '临界不落超时日志');
    eq(sqlOne(`SELECT status FROM wms_outbound_sla WHERE id = ${slaId}`), 'AT_RISK', '状态 AT_RISK');

    // 模拟承诺时间已过 5 分钟
    sql(`UPDATE wms_outbound_sla SET promise_time = DATE_SUB(NOW(), INTERVAL 5 MINUTE) WHERE id = ${slaId}`);
    const scanRep = rid('scan-breach');
    const scan2 = await api('POST', `${BASE}/sla/scan`, {
      requestId: scanRep, orderNo: `${P}-OUT`, promiseType: 'PICK_DONE',
    }, '扫描超时');
    eq(scan2.breached, 1, '1 条转为 BREACHED');
    eq(scan2.logsAdded, 1, '落 1 条超时日志');
    eq(sqlOne(`SELECT status FROM wms_outbound_sla WHERE id = ${slaId}`), 'BREACHED', '状态 BREACHED');
    eq(num(`SELECT COUNT(*) FROM wms_sla_breach_log WHERE sla_id = ${slaId}`), 1, '超时日志 1 行');

    const scan3 = await api('POST', `${BASE}/sla/scan`, {
      requestId: scanRep, orderNo: `${P}-OUT`, promiseType: 'PICK_DONE',
    }, '同 requestId 重放扫描');
    eq(scan3.replayed, true, '扫描幂等回放');
    const scan4 = await api('POST', `${BASE}/sla/scan`, {
      requestId: rid('scan-again'), orderNo: `${P}-OUT`, promiseType: 'PICK_DONE',
    }, '再次扫描已超时 SLA');
    eq(scan4.breached, 0, '终态不再计数变更');
    eq(scan4.logsAdded, 0, '重复扫描不重复落超时日志');
    eq(num(`SELECT COUNT(*) FROM wms_sla_breach_log WHERE sla_id = ${slaId}`), 1, '超时日志仍 1 行');
    const bp = await api('POST', `${BASE}/sla/breach/page`, { orderNo: `${P}-OUT` }, '超时日志分页');
    eq(bp.total, 1, '超时日志分页同口径');
  });

  await step('O-F03 短拣确认与补拣状态机', async () => {
    await fail('POST', `${BASE}/repick/confirm`, {
      requestId: rid('rp-ro'), pickTaskNo: `${P}-PICK`, shortQty: 5, status: 'DONE',
    }, 40001, '补拣确认只读字段拒绝改写');
    await fail('POST', `${BASE}/repick/confirm`, {
      requestId: rid('rp-ge'), pickTaskNo: `${P}-PICK`, shortQty: 40,
    }, 40000, '短拣量必须小于任务量');
    const rpReq = rid('rp-1');
    const rp = await api('POST', `${BASE}/repick/confirm`, {
      requestId: rpReq, pickTaskNo: `${P}-PICK`, shortQty: 10, repickQty: 10, shortReason: '库位无实物',
    }, '确认短拣生成补拣任务');
    eq(rp.status, 'CREATED', '初始 CREATED');
    eq(dec(rp.shortQty), 10, '短拣量');
    eq(dec(rp.repickQty), 10, '补拣量');
    eq(rp.noInventoryWrite, true, '零库存写');
    eq(rp.created, true, '首次创建');
    const rpRep = await api('POST', `${BASE}/repick/confirm`, {
      requestId: rpReq, pickTaskNo: `${P}-PICK`, shortQty: 10, repickQty: 10, shortReason: '库位无实物',
    }, '重放补拣确认');
    eq(rpRep.replayed, true, '补拣确认幂等回放');
    eq(num(`SELECT COUNT(*) FROM wms_repick_task WHERE pick_task_id = ${PICK_ID}`), 1, '重放未重复建补拣任务');
    await fail('POST', `${BASE}/repick/confirm`, {
      requestId: rid('rp-dup'), pickTaskNo: `${P}-PICK`, shortQty: 5,
    }, 40000, '已有未闭环补拣任务时拒绝重复登记');

    await fail('POST', `${BASE}/repick/done`, {
      requestId: rid('rp-skip'), repickNo: rp.repickNo,
    }, 40000, 'CREATED 不可直接 DONE');
    const asReq = rid('rp-assign');
    const asg = await api('POST', `${BASE}/repick/assign`, {
      requestId: asReq, repickNo: rp.repickNo, assigneeId: 10002, assigneeName: 'operator1',
    }, '派工 CREATED→ASSIGNED');
    eq(asg.status, 'ASSIGNED', '派工成功');
    eq(asg.assigneeName, 'operator1', '处理人回显');
    const asgRep = await api('POST', `${BASE}/repick/assign`, {
      requestId: asReq, repickNo: rp.repickNo, assigneeId: 10002, assigneeName: 'operator1',
    }, '重放派工');
    eq(asgRep.replayed, true, '派工幂等回放');
    await fail('POST', `${BASE}/repick/assign`, {
      requestId: rid('rp-assign-again'), repickNo: rp.repickNo, assigneeName: 'operator1',
    }, 40000, 'ASSIGNED 不可重复派工');
    const doneReq = rid('rp-done');
    const done = await api('POST', `${BASE}/repick/done`, {
      requestId: doneReq, repickNo: rp.repickNo,
    }, '完成 ASSIGNED→DONE');
    eq(done.status, 'DONE', '补拣完成');
    eq(done.noInventoryWrite, true, '完成不改库存');
    const doneRep = await api('POST', `${BASE}/repick/done`, {
      requestId: doneReq, repickNo: rp.repickNo,
    }, '重放补拣完成');
    eq(doneRep.replayed, true, '完成幂等回放');
    await fail('POST', `${BASE}/repick/cancel`, {
      requestId: rid('rp-cancel-after'), repickNo: rp.repickNo, reason: '已完成后取消',
    }, 40000, 'DONE 后不可取消');
    eq(sqlOne(`SELECT status FROM wms_outbound_order WHERE id = ${ORDER_ID}`), 'PICKING', '补拣完成不改发运状态');
    const rdp = await api('GET', `${BASE}/repick/detail?id=${rp.id}`, undefined, '补拣详情');
    eq(rdp.repickNo, rp.repickNo, '详情编号一致');
    const rpp = await api('POST', `${BASE}/repick/page`, { orderNo: `${P}-OUT` }, '补拣分页');
    eq(rpp.total, 1, '补拣分页同口径');
  });

  await step('O-F04 缺货关闭只追加 + 订单状态不变', async () => {
    const rp2 = await api('POST', `${BASE}/repick/confirm`, {
      requestId: rid('rp-2'), pickTaskNo: `${P}-PICK`, shortQty: 8, shortReason: '库存不足',
    }, '确认第二条短拣');
    const closeReq = rid('stockout-close');
    const c = await api('POST', `${BASE}/repick/stockout-close`, {
      requestId: closeReq, repickNo: rp2.repickNo, reasonCode: 'OUT_OF_STOCK', reason: '确认无货，放弃补拣',
    }, '缺货关闭');
    eq(c.orderStatus, 'PICKING', '关闭前订单状态 PICKING');
    eq(c.orderShipped, false, '未置已发运');
    eq(c.itemStatusAfter, 'PARTIAL', '订单行 PARTIAL');
    eq(c.reasonCode, 'OUT_OF_STOCK', '缺货原因码');
    eq(sqlOne(`SELECT status FROM wms_outbound_order WHERE id = ${ORDER_ID}`), 'PICKING', '缺货关闭后订单状态仍 PICKING');
    eq(sqlOne(`SELECT status FROM wms_repick_task WHERE id = ${rp2.id}`), 'CANCELLED', '补拣任务 CANCELLED');
    eq(num(`SELECT COUNT(*) FROM wms_stockout_close WHERE repick_no = '${rp2.repickNo}'`), 1, '缺货关闭记录只追加 1 行');
    const cRep = await api('POST', `${BASE}/repick/stockout-close`, {
      requestId: closeReq, repickNo: rp2.repickNo, reasonCode: 'OUT_OF_STOCK', reason: '确认无货，放弃补拣',
    }, '同 requestId 重放缺货关闭');
    eq(cRep.replayed, true, '缺货关闭幂等回放');
    eq(num(`SELECT COUNT(*) FROM wms_stockout_close WHERE repick_no = '${rp2.repickNo}'`), 1, '重放未重复落关闭记录');
    await fail('POST', `${BASE}/repick/stockout-close`, {
      requestId: rid('stockout-again'), repickNo: rp2.repickNo, reason: '重复关闭',
    }, 40000, '终态补拣任务不可再缺货关闭');
    const sp = await api('POST', `${BASE}/stockout/page`, { orderNo: `${P}-OUT` }, '缺货关闭分页');
    eq(sp.total, 1, '缺货关闭分页同口径');

    // 取消状态机：新建第三条补拣 → cancel
    const rp3 = await api('POST', `${BASE}/repick/confirm`, {
      requestId: rid('rp-3'), pickTaskNo: `${P}-PICK`, shortQty: 3,
    }, '确认第三条短拣');
    const cancel = await api('POST', `${BASE}/repick/cancel`, {
      requestId: rid('rp-cancel'), repickNo: rp3.repickNo, reason: '货主取消补拣',
    }, '取消补拣 CREATED→CANCELLED');
    eq(cancel.status, 'CANCELLED', '取消成功');
    await fail('POST', `${BASE}/repick/cancel`, {
      requestId: rid('rp-cancel-2'), repickNo: rp3.repickNo, reason: '再次取消',
    }, 40000, '终态不可再取消');
  });

  await step('O-F05 履约看板同口径 + 零库存写复核', async () => {
    const b = await api('POST', `${BASE}/board`, { warehouseId: WH, days: 7 }, '履约看板');
    const row = (b.byWarehouse || []).find((r) => String(r.warehouseId) === String(WH));
    ok(row, '看板包含夹具仓库');
    eq(row.pending, num(`SELECT COUNT(*) FROM wms_pick_task t JOIN wms_outbound_order o ON o.id = t.order_id WHERE o.warehouse_id = ${WH} AND t.status = 'PENDING'`), '待拣数与明细一致');
    eq(row.picking, num(`SELECT COUNT(*) FROM wms_pick_task t JOIN wms_outbound_order o ON o.id = t.order_id WHERE o.warehouse_id = ${WH} AND t.status IN ('ASSIGNED','DOING')`), '在拣数与明细一致');
    eq(row.shortCount, num(`SELECT COUNT(*) FROM wms_repick_task WHERE warehouse_id = ${WH} AND status <> 'CANCELLED'`), '有效短拣单数与明细一致');
    eq(row.repickDone, num(`SELECT COUNT(*) FROM wms_repick_task WHERE warehouse_id = ${WH} AND status = 'DONE'`), '补拣完成数与明细一致');
    eq(row.slaCount, num(`SELECT COUNT(*) FROM wms_outbound_sla WHERE warehouse_id = ${WH}`), '承诺时效数与明细一致');
    eq(row.slaBreached, num(`SELECT COUNT(*) FROM wms_outbound_sla WHERE warehouse_id = ${WH} AND status = 'BREACHED'`), '超时数与明细一致');
    ok((b.byWave || []).some((w) => String(w.waveNo) === `${P}-WAVE`), '按波次统计含夹具波次');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_inventory.wms_inventory_txn`), invBefore, 'V7.1 出库域全程零库存流水变化');
  });
} finally {
  cleanup();
}
console.log(`\nV7.1 出库域 e2e：${checks}/${checks} 断言全部通过`);
