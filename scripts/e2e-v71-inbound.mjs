#!/usr/bin/env node
/**
 * WMS V7.1 入库域端到端验证（A-F01 ~ A-F05，自建自清）。
 *
 * 夹具前缀 `V71-IN-<run>` 与固定夹具 ID（710xxx），不触碰既有 seed 现场。
 * 覆盖：容差规则双档更严格优先、容差校验与只追加决策日志、幂等回放、
 * 收货差异三态闭环与非法跃迁、上架覆盖原因必填与既有库存核心链路流水恒等式、看板同口径。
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
const P = `V71-IN-${RUN}`;

const WH = 710001, OWNER = 710001, SUPPLIER = 710001;
const SKU = 710001, LOC_SUG = 710001, LOC_ACT = 710002, ZONE = 1002;
const ORDER_ID = 7100001, ITEM_ID = 7100001;
const BATCH = `${P}-B1`;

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
  const token = `v71-in-${RUN}-${tag}`;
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
  sql(`DELETE FROM wms_receive_tolerance WHERE request_id LIKE '${P}-%' OR rule_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_receive_tolerance_log WHERE request_id LIKE '${P}-%'`);
  sql(`DELETE FROM wms_receive_diff WHERE request_id LIKE '${P}-%' OR handle_request_id LIKE '${P}-%'`);
  sql(`DELETE FROM wms_putaway_override_log WHERE request_id LIKE '${P}-%'`);
  sql(`DELETE FROM wms_putaway_task WHERE order_id = ${ORDER_ID}`);
  sql(`DELETE FROM wms_inbound_order_item WHERE order_id = ${ORDER_ID}`);
  sql(`DELETE FROM wms_inbound_order WHERE id = ${ORDER_ID}`);
  sql(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR ref_order_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_inventory WHERE batch_no LIKE '${P}%'`);
  sql(`DELETE FROM wms_location WHERE id IN (${LOC_SUG}, ${LOC_ACT})`);
  sql(`DELETE FROM wms_sku WHERE id = ${SKU}`);
  sqlRaw(`DELETE FROM wms_request_log WHERE request_id LIKE '${P}-%'`);
  sql(`DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM sys_session WHERE token LIKE 'v71-in-${RUN}-%'`);
  sqlRaw(`DELETE FROM sys_user WHERE username = 'v71_no_perm'`);
}

function setup() {
  cleanup();
  TOKEN = issueToken('admin', 'admin');
  TOK_OP = issueToken('operator1', 'op');
  sqlRaw(`INSERT INTO sys_user (id, username, password, nickname, deleted)
          VALUES (7100099, 'v71_no_perm', 'x', 'V7.1 无权限夹具', 0)`);
  TOK_NOP = issueToken('v71_no_perm', 'nop');
  sql(`INSERT INTO wms_sku (id, sku_code, sku_name, spec, unit, weight, is_batch, status, deleted)
       VALUES (${SKU}, '${P}-SKU', 'V7.1 入库容差专用SKU', 'E2E', '件', 0.5, 0, 1, 0)`);
  sql(`INSERT INTO wms_location
       (id, warehouse_id, zone_id, location_code, location_type, row_no, col_no, temp_zone, status, deleted) VALUES
       (${LOC_SUG}, ${WH}, ${ZONE}, '${P}-SUG', '横梁', 1, 1, 'NORMAL', 1, 0),
       (${LOC_ACT}, ${WH}, ${ZONE}, '${P}-ACT', '横梁', 1, 2, 'NORMAL', 1, 0)`);
  sql(`INSERT INTO wms_inbound_order
       (id, order_no, order_type, warehouse_id, owner_id, supplier_id, status, deleted)
       VALUES (${ORDER_ID}, '${P}-IN', 'PURCHASE', ${WH}, ${OWNER}, ${SUPPLIER}, 'RECEIVED', 0)`);
  sql(`INSERT INTO wms_inbound_order_item
       (id, order_id, line_no, sku_id, batch_no, expected_qty, received_qty, putaway_qty, location_id, status, deleted)
       VALUES (${ITEM_ID}, ${ORDER_ID}, 1, ${SKU}, '${BATCH}', 100, 100, 0, ${LOC_SUG}, 'RECEIVED', 0)`);
}

// ==================== 执行 ====================
setup();
try {
  await step('A-F01 元数据 + fail-closed 权限 + 容差规则 CRUD', async () => {
    const meta = await api('GET', '/wms_receipt_record/v71/meta', undefined, '入库元数据');
    ok(meta && meta.enums && meta.enums.decisions && meta.enums.scopeTypes, '元数据含决策/作用域枚举');
    ok(meta.enums.decisions.ALLOW && meta.enums.decisions.WARN && meta.enums.decisions.BLOCK, '三态决策枚举齐备');
    await failStatus(TOK_NOP, 'GET', '/wms_receipt_record/v71/meta', undefined, 403, '无权限读元数据 403');
    await failStatus(TOK_NOP, 'POST', '/wms_receipt_record/v71/tolerance/page', {}, 403, '无权限读容差分页 403');

    // 作用域二选一与参数校验
    await fail('POST', '/wms_receipt_record/v71/tolerance',
      { requestId: rid('bad-sku'), scopeType: 'SKU', ruleName: '缺 skuId', overRatio: 5 }, 40001, 'SKU 规则缺 skuId');
    await fail('POST', '/wms_receipt_record/v71/tolerance',
      { requestId: rid('bad-sup'), scopeType: 'SUPPLIER', ruleName: '缺 supplierId', overRatio: 5 }, 40001, '供应商规则缺 supplierId');
    await fail('POST', '/wms_receipt_record/v71/tolerance',
      { requestId: rid('bad-block'), scopeType: 'SKU', skuId: SKU, ruleName: '非法 block', block: 2 }, 40001, '非法 block');

    const r1id = rid('sku-rule');
    const skuRule = await api('POST', '/wms_receipt_record/v71/tolerance', {
      requestId: r1id, ruleNo: `${P}-SKU-LOOSE`, ruleName: 'SKU 宽松仅提示',
      scopeType: 'SKU', skuId: SKU, overRatio: 20, underRatio: 20, block: 0,
    }, '新增 SKU 容差规则');
    eq(skuRule.scopeType, 'SKU', 'SKU 作用域');
    eq(skuRule.block, 0, '仅提示');
    eq(skuRule.replayed, false, '首次创建非回放');
    const replay = await api('POST', '/wms_receipt_record/v71/tolerance', {
      requestId: r1id, ruleNo: `${P}-SKU-LOOSE`, ruleName: 'SKU 宽松仅提示',
      scopeType: 'SKU', skuId: SKU, overRatio: 20, underRatio: 20, block: 0,
    }, '同 requestId 重放容差新增');
    eq(replay.replayed, true, '容差新增幂等回放');
    eq(replay.id, skuRule.id, '回放返回同一规则 ID');
    eq(num(`SELECT COUNT(*) FROM wms_receive_tolerance WHERE request_id = '${r1id}'`), 1, '重放未重复落规则');

    await fail('POST', '/wms_receipt_record/v71/tolerance', {
      requestId: rid('dup-no'), ruleNo: `${P}-SKU-LOOSE`, ruleName: '重复编号',
      scopeType: 'SUPPLIER', supplierId: SUPPLIER, overRatio: 5,
    }, 40001, '规则编号重复拒绝');

    const supRule = await api('POST', '/wms_receipt_record/v71/tolerance', {
      requestId: rid('sup-rule'), ruleNo: `${P}-SUP-STRICT`, ruleName: '供应商严格拦截',
      scopeType: 'SUPPLIER', supplierId: SUPPLIER, overRatio: 10, underRatio: 10, block: 1,
    }, '新增供应商容差规则');
    eq(supRule.scopeType, 'SUPPLIER', '供应商作用域');

    const page = await api('POST', '/wms_receipt_record/v71/tolerance/page', { ruleNo: `${P}-` }, '规则分页');
    eq(page.total, 2, '夹具规则 2 条');
    const detail = await api('GET', `/wms_receipt_record/v71/tolerance/detail?id=${skuRule.id}`, undefined, '规则详情');
    eq(detail.ruleNo, `${P}-SKU-LOOSE`, '详情编号一致');

    const upd = await api('PUT', '/wms_receipt_record/v71/tolerance', {
      id: skuRule.id, scopeType: 'SKU', skuId: SKU, ruleName: 'SKU 宽松仅提示（改名）',
      overRatio: 30, underRatio: 30, block: 0, status: 'ENABLED',
    }, '修改容差规则');
    eq(dec(upd.overRatio), 30, '规则修改生效');
    await api('PUT', '/wms_receipt_record/v71/tolerance', {
      id: skuRule.id, scopeType: 'SKU', skuId: SKU, ruleName: 'SKU 宽松仅提示',
      overRatio: 20, underRatio: 20, block: 0, status: 'ENABLED',
    }, '恢复 SKU 规则容差');

    const disabled = await api('POST', '/wms_receipt_record/v71/tolerance/status',
      { id: supRule.id, status: 'DISABLED' }, '停用供应商规则');
    eq(disabled.status, 'DISABLED', '停用成功');
    await fail('POST', '/wms_receipt_record/v71/tolerance/status',
      { id: supRule.id, status: 'DISABLED' }, 40001, '重复停用拒绝');
    await api('POST', '/wms_receipt_record/v71/tolerance/status',
      { id: supRule.id, status: 'ENABLED' }, '恢复供应商规则');
  });

  await step('A-F02 容差校验（更严格者生效）+ 只追加决策日志 + 只读', async () => {
    // 本次实收量累加到明细已有实收量：先将明细 received_qty 归零，确保断言口径清晰
    sql(`UPDATE wms_inbound_order_item SET received_qty = 0 WHERE id = ${ITEM_ID}`);
    // 当前：SKU 规则 20%/20% block=0；供应商规则 10%/10% block=1 → 更严格者（block=1）生效
    const blockCheck = await api('POST', '/wms_receipt_record/v71/tolerance/check', {
      requestId: rid('check-block'), itemId: ITEM_ID, receivedQty: 115,
      expectedQty: 1, received_qty: 1,
    }, '超容差校验（双档命中取严）');
    eq(blockCheck.decision, 'BLOCK', '超容差且 block=1 决策 BLOCK');
    eq(blockCheck.allow, false, 'BLOCK 不允许放行');
    eq(blockCheck.block, true, 'block 标记 true');
    eq(blockCheck.blockHit, 1, '命中拦截标记');
    eq(blockCheck.hitScopeType, 'SUPPLIER', '命中更严格的供应商规则');
    eq(dec(blockCheck.expectedQty), 100, '预期量按明细回显，不接受篡改');
    eq(dec(blockCheck.toleranceMax), 110, '容差上限按命中规则计算');
    eq(blockCheck.direction, 'OVER', '超收方向');
    eq(blockCheck.replayed, false, '首次校验非回放');
    eq(num(`SELECT COUNT(*) FROM wms_receive_tolerance_log WHERE request_id = '${blockCheck.requestId}'`), 1, '决策日志落 1 行');
    eq(num(`SELECT COUNT(*) FROM wms_receive_tolerance_log WHERE decision = 'BLOCK' AND request_id LIKE '${P}-%'`), 1, 'BLOCK 日志落库');

    const replay = await api('POST', '/wms_receipt_record/v71/tolerance/check', {
      requestId: blockCheck.requestId, itemId: ITEM_ID, receivedQty: 115,
    }, '同 requestId 重放容差校验');
    eq(replay.replayed, true, '校验幂等回放');
    eq(replay.decision, 'BLOCK', '回放同一决策');
    eq(num(`SELECT COUNT(*) FROM wms_receive_tolerance_log WHERE request_id = '${blockCheck.requestId}'`), 1, '重放未重复落日志');

    // 停用供应商拦截规则：剩 SKU 20%/20% block=0 → 超容差在容差外但仅 WARN
    await api('POST', '/wms_receipt_record/v71/tolerance/status',
      { id: sqlOne(`SELECT id FROM wms_receive_tolerance WHERE rule_no = '${P}-SUP-STRICT'`), status: 'DISABLED' }, '停用严格规则');
    const warnOut = await api('POST', '/wms_receipt_record/v71/tolerance/check', {
      requestId: rid('check-warn-out'), itemId: ITEM_ID, receivedQty: 125,
    }, '超容差仅提示');
    eq(warnOut.decision, 'WARN', 'block=0 超容差决策 WARN');
    eq(warnOut.hitScopeType, 'SKU', '命中 SKU 宽松规则');
    eq(dec(warnOut.toleranceMax), 120, 'SKU 容差上限 120');
    const warnIn = await api('POST', '/wms_receipt_record/v71/tolerance/check', {
      requestId: rid('check-warn-in'), itemId: ITEM_ID, receivedQty: 110,
    }, '容差内超收提示放行');
    eq(warnIn.decision, 'WARN', '容差内差异决策 WARN');
    eq(warnIn.allow, true, '容差内允许放行');

    // 停用 SKU 规则 → 无规则默认 0%/0% block=1
    await api('POST', '/wms_receipt_record/v71/tolerance/status',
      { id: sqlOne(`SELECT id FROM wms_receive_tolerance WHERE rule_no = '${P}-SKU-LOOSE'`), status: 'DISABLED' }, '停用 SKU 规则');
    const exact = await api('POST', '/wms_receipt_record/v71/tolerance/check', {
      requestId: rid('check-exact'), itemId: ITEM_ID, receivedQty: 100,
    }, '无规则等量 ALLOW');
    eq(exact.decision, 'ALLOW', '等量 ALLOW');
    eq(exact.hitScopeType, 'DEFAULT', '无规则默认口径');
    const shortBlock = await api('POST', '/wms_receipt_record/v71/tolerance/check', {
      requestId: rid('check-short'), itemId: ITEM_ID, receivedQty: 80,
    }, '无规则短收 BLOCK');
    eq(shortBlock.decision, 'BLOCK', '默认 0% 短收拦截');
    eq(shortBlock.direction, 'SHORT', '短收方向');

    const logPage = await api('POST', '/wms_receipt_record/v71/tolerance/log/page',
      { itemId: ITEM_ID }, '决策日志分页');
    eq(logPage.total, 5, '夹具决策日志共 5 条');
    await fail('POST', '/wms_receipt_record/v71/tolerance/check',
      { requestId: rid('check-zero'), itemId: ITEM_ID, receivedQty: 0 }, 40001, '非正实收量拒绝');
    await fail('POST', '/wms_receipt_record/v71/tolerance/check',
      { itemId: ITEM_ID, receivedQty: 100 }, 40001, '缺 requestId 拒绝');
  });

  await step('A-F03 收货差异登记与三态闭环', async () => {
    // 构造超收明细（received_qty=112, expected_qty=100）
    sql(`UPDATE wms_inbound_order_item SET received_qty = 112 WHERE id = ${ITEM_ID}`);
    const req = rid('diff-over');
    const d = await api('POST', '/wms_receipt_record/v71/diff/register', {
      requestId: req, itemId: ITEM_ID, expectedQty: 1, receivedQty: 1, diffQty: 999, remark: '超收差异',
    }, '登记超收差异');
    eq(d.direction, 'OVER', '超收方向');
    eq(d.status, 'OPEN', '初始 OPEN');
    eq(dec(d.expectedQty), 100, '预期量后端回显不可改写');
    eq(dec(d.receivedQty), 112, '实收量后端回显不可改写');
    eq(dec(d.diffQty), 12, '差异量后端计算');
    eq(d.replayed, false, '首次登记非回放');
    const rep = await api('POST', '/wms_receipt_record/v71/diff/register',
      { requestId: req, itemId: ITEM_ID }, '重放差异登记');
    eq(rep.replayed, true, '差异登记幂等回放');
    eq(num(`SELECT COUNT(*) FROM wms_receive_diff WHERE request_id = '${req}'`), 1, '重放未重复落差异单');

    const handleReq = rid('diff-handle');
    const h = await api('POST', '/wms_receipt_record/v71/diff/handle', {
      requestId: handleReq, diffId: d.id, status: 'HANDLED', handleRemark: '已与供应商确认超收',
    }, '差异处理 HANDLED');
    eq(h.status, 'HANDLED', 'OPEN → HANDLED');
    const hRep = await api('POST', '/wms_receipt_record/v71/diff/handle', {
      requestId: handleReq, diffId: d.id, status: 'HANDLED', handleRemark: '已与供应商确认超收',
    }, '重放差异处理');
    eq(hRep.replayed, true, '同 requestId 回放处理');
    await fail('POST', '/wms_receipt_record/v71/diff/handle', {
      requestId: rid('diff-back'), diffId: d.id, status: 'OPEN', handleRemark: '回退',
    }, 40000, '非法回退 HANDLED → OPEN');
    const c = await api('POST', '/wms_receipt_record/v71/diff/handle', {
      requestId: rid('diff-close'), diffId: d.id, status: 'CLOSED', handleRemark: '补单完成，差异闭环',
    }, '差异闭环 CLOSED');
    eq(c.status, 'CLOSED', 'HANDLED → CLOSED');
    await fail('POST', '/wms_receipt_record/v71/diff/handle', {
      requestId: rid('diff-after'), diffId: d.id, status: 'HANDLED', handleRemark: '终态再处理',
    }, 40000, '终态 CLOSED 不可再处理');

    // 短收差异
    sql(`UPDATE wms_inbound_order_item SET received_qty = 88 WHERE id = ${ITEM_ID}`);
    const sd = await api('POST', '/wms_receipt_record/v71/diff/register', {
      requestId: rid('diff-short'), itemId: ITEM_ID, remark: '短收差异',
    }, '登记短收差异');
    eq(sd.direction, 'SHORT', '短收方向');
    eq(dec(sd.diffQty), 12, '短收差异量');
    const directClose = await api('POST', '/wms_receipt_record/v71/diff/handle', {
      requestId: rid('diff-direct-close'), diffId: sd.id, status: 'CLOSED', handleRemark: '短收已按实收结案',
    }, '设计 §6.4：OPEN 可直接 CLOSED');
    eq(directClose.status, 'CLOSED', 'OPEN → CLOSED 允许');
    await fail('POST', '/wms_receipt_record/v71/diff/handle', {
      requestId: rid('diff-after-short'), diffId: sd.id, status: 'HANDLED', handleRemark: '终态回退',
    }, 40000, '终态 CLOSED 不可回退 HANDLED');
    eq(num(`SELECT COUNT(*) FROM wms_receive_diff WHERE request_id LIKE '${P}-%'`), 2, '差异单共 2 条');
    const dp = await api('POST', '/wms_receipt_record/v71/diff/page',
      { orderNo: `${P}-IN` }, '差异分页');
    eq(dp.total, 2, '差异分页与明细同口径');
  });

  await step('A-F04 上架覆盖留痕 + 库存核心唯一链路', async () => {
    const invBefore = num(`SELECT COUNT(*) FROM wms_inventory WHERE warehouse_id = ${WH} AND owner_id = ${OWNER} AND sku_id = ${SKU}`);
    eq(invBefore, 0, '夹具上架前无在库');

    await fail('POST', '/wms_putaway_task/v71/override/execute', {
      requestId: rid('ov-no-reason'), itemId: ITEM_ID, actualLocationId: LOC_ACT,
    }, 40001, '覆盖建议库位缺原因被拒');
    eq(num(`SELECT COUNT(*) FROM wms_putaway_override_log WHERE request_id LIKE '${P}-%'`), 0, '失败不落覆盖留痕');

    const ovReq = rid('ov-exec');
    const ov = await api('POST', '/wms_putaway_task/v71/override/execute', {
      requestId: ovReq, itemId: ITEM_ID, actualLocationId: LOC_ACT,
      overrideReason: '建议库位占用，改放相邻空库位', qty: 10,
    }, '填写原因执行覆盖上架');
    eq(ov.overridden, true, '标记覆盖');
    eq(ov.suggestedLocationId, LOC_SUG, '建议库位后端回显');
    eq(ov.actualLocationId, LOC_ACT, '实际库位');
    eq(ov.overrideReason, '建议库位占用，改放相邻空库位', '覆盖原因落库');
    eq(ov.replayed, false, '首次执行非回放');
    eq(num(`SELECT qty_on_hand FROM wms_inventory WHERE warehouse_id = ${WH} AND owner_id = ${OWNER} AND sku_id = ${SKU} AND location_id = ${LOC_ACT} AND batch_no = '${BATCH}'`), 10, '上架 10 件经库存核心落库');
    eq(num(`SELECT COUNT(*) FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' AND txn_type = 'PUTAWAY'`), 1, '上架落 1 条流水');
    eq(num(`SELECT COUNT(*) FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' AND qty_after - qty_before <> qty_change`), 0, '夹具流水恒等式 0 偏离');

    const ovRep = await api('POST', '/wms_putaway_task/v71/override/execute', {
      requestId: ovReq, itemId: ITEM_ID, actualLocationId: LOC_ACT,
      overrideReason: '建议库位占用，改放相邻空库位', qty: 10,
    }, '同 requestId 重放覆盖上架');
    eq(ovRep.replayed, true, '覆盖上架幂等回放');
    eq(num(`SELECT qty_on_hand FROM wms_inventory WHERE warehouse_id = ${WH} AND owner_id = ${OWNER} AND sku_id = ${SKU} AND location_id = ${LOC_ACT} AND batch_no = '${BATCH}'`), 10, '重放未重复加库存');
    eq(num(`SELECT COUNT(*) FROM wms_putaway_override_log WHERE request_id LIKE '${P}-%'`), 1, '重放未重复落留痕');

    const opp = await api('POST', '/wms_putaway_task/v71/override/page',
      { orderNo: `${P}-IN` }, '覆盖留痕分页');
    eq(opp.total, 1, '覆盖留痕 1 条');
  });

  await step('A-F05 收货上架看板同口径 + 终态复核', async () => {
    const s = await api('POST', '/wms_receipt_record/v71/stats/summary', { warehouseId: WH }, '收货上架看板');
    eq(s.overCount, num(`SELECT COUNT(*) FROM wms_receive_diff WHERE warehouse_id = ${WH} AND direction = 'OVER' AND deleted = 0`), '超收次数与明细一致');
    eq(s.shortCount, num(`SELECT COUNT(*) FROM wms_receive_diff WHERE warehouse_id = ${WH} AND direction = 'SHORT' AND deleted = 0`), '短收次数与明细一致');
    eq(s.openDiffCount, num(`SELECT COUNT(*) FROM wms_receive_diff WHERE warehouse_id = ${WH} AND status <> 'CLOSED' AND deleted = 0`), '未闭环差异与明细一致');
    eq(s.blockCount, num(`SELECT COUNT(*) FROM wms_receive_tolerance_log WHERE warehouse_id = ${WH} AND decision = 'BLOCK'`), '拦截次数与日志一致');
    eq(s.warnCount, num(`SELECT COUNT(*) FROM wms_receive_tolerance_log WHERE warehouse_id = ${WH} AND decision = 'WARN'`), '提示次数与日志一致');
    eq(s.checkTotal, 5, '校验次数与日志总数一致');
    eq(s.overrideCount, 1, '覆盖次数与留痕一致');
    eq(s.putawayTotal, num(`SELECT COUNT(*) FROM wms_putaway_task WHERE order_id = ${ORDER_ID}`), '上架任务数与明细一致');
    ok(dec(s.coverageRate) >= 0 && dec(s.coverageRate) <= 100, '上架覆盖率 0~100');
  });
} finally {
  cleanup();
}
console.log(`\nV7.1 入库域 e2e：${checks}/${checks} 断言全部通过`);
