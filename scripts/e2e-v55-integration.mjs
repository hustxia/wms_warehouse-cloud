#!/usr/bin/env node
/**
 * WMS V5.5 对外集成与通知通道端到端验证（S8）。
 *
 * 按对接方独立跑：node scripts/e2e-v55-integration.mjs --partner=ERP（可重复指定或逗号分隔）
 *   ERP / OMS / TMS / SRM / ECOM / STORE / SOAP / NOTIFY / RETURN / ALL（默认 ALL）
 * 夹具前缀 `V55-<run>` + 固定夹具 ID（559xxx），自建自清，不触碰 seed 现场。
 *
 * 覆盖 10 条排期条目：
 *   F-01 ERP（采购入库+主数据同步+映射+库存流水）
 *   F-02 OMS（订单下发+状态回传+回调 PULL/ACK/replay 可重投）
 *   F-03 TMS（发运单/面单/轨迹；承运商来自 V5.2）
 *   F-04 SRM（预约与 ASN；供应商来自 V5.2）
 *   F-05 ECOM（平台订单与发货回传）
 *   F-06 STORE（门店补货/调拨与调拨出库流水）
 *   F-07 SOAP（独立适配层 + XML Envelope + XXE 禁用 + 只追加日志）
 *   F-08 NOTIFY（M17-13 邮件/短信模拟通道 + 送达记录 + 重试）
 *   F-09 NOTIFY（M2-10 模板 + 三通道下发到站内信）
 *   F-10 RETURN（M4-4 退供/退客户状态机 + 库存流水）
 *   F-00 元数据、三层幂等、权限 fail-closed 与收尾清理复核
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
const P = `V55-${RUN}`;

const WH = 1001, OWNER = 1001, ZONE = 1002, SKU = 1001;
const LOC_STORE = 559001, LOC_RET = 559002, LOC_ERP = 559003;
const INV_STORE = 559101, INV_RET_SUP = 559102, INV_RET_CUST = 559103;
const TXN_INIT = 559201;
const SUP = 'SUP-20260001', SUP2 = 'SUP-20260002', CAR = 'CAR-20260001', CUS = 'CUS-20260001';

const PARTNERS = {
  ERP: 'APP-V55-ERP', OMS: 'APP-V55-OMS', TMS: 'APP-V55-TMS',
  SRM: 'APP-V55-SRM', ECOM: 'APP-V55-ECOM', STORE: 'APP-V55-STORE',
  SOAP: 'APP-V55-SOAP', NOTIFY: 'APP-V55-NOTIFY', RETURN: 'APP-V55-RETURN'
};

let checks = 0;
let TOKEN, TOK_OP, TOK_MGR;

function parsePartners() {
  const arg = process.argv.find((a) => a.startsWith('--partner='));
  if (!arg) return Object.keys(PARTNERS);
  const v = arg.slice('--partner='.length).toUpperCase();
  if (v === 'ALL') return Object.keys(PARTNERS);
  const list = v.split(',').map((s) => s.trim()).filter(Boolean);
  for (const p of list) if (!PARTNERS[p]) throw new Error(`未知对接方：${p}，可选 ${Object.keys(PARTNERS).join(',')}`);
  return list;
}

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
function rid(action) { return `${P}-${action}-${randomBytes(3).toString('hex')}`; }
function ext(tag) { return `${P}-${tag}`; }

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
const qtyOf = (invId) => num(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${invId}`);
const txnCount = (type, refNo) =>
  num(`SELECT COUNT(*) FROM wms_inventory_txn WHERE deleted = 0 AND txn_type = '${type}' AND ref_order_no = '${refNo}'`);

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
const fail = (method, path, body, code, label, msgPart) =>
  failAs(TOKEN, method, path, body, code, label, msgPart);
async function failStatus(tok, method, path, body, status, label) {
  const r = await raw(method, GATEWAY + path, body, headersOf(tok));
  eq(r.status, status, `${label} HTTP 状态码`);
}
function issueToken(username, tag) {
  const token = `v55-${RUN}-${tag}`;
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
  sql(`DELETE FROM wms_v55_notify_delivery WHERE request_id LIKE '${P}-%' OR ref_doc_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_v55_tms_trace WHERE trace_no LIKE '${P}-%' OR waybill_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_v55_soap_log WHERE request_id LIKE '${P}-%' OR soap_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_v55_return_out_order WHERE request_id LIKE '${P}-%' OR ext_order_no LIKE '${P}-%' OR return_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_v55_integration_doc WHERE request_id LIKE '${P}-%' OR ext_order_no LIKE '${P}-%' OR doc_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_open_order_map WHERE request_id LIKE '${P}-%' OR ext_order_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_open_callback_task WHERE request_id LIKE '${P}-%' OR ext_order_no LIKE '${P}-%' OR wms_doc_no LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_warehouse.wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_notify_message WHERE msg_no LIKE 'V55-%' OR title LIKE '%SKU1002%'`);
  sqlRaw(`DELETE FROM wms_sku WHERE sku_code LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_supplier WHERE supplier_code LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_customer WHERE customer_code LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_carrier WHERE carrier_code LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_v55_message_template WHERE template_code LIKE '${P}-%'`);
  sql(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR ref_order_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_inventory WHERE batch_no LIKE '${P}%'`);
  sql(`DELETE FROM wms_location WHERE id IN (${LOC_STORE},${LOC_RET},${LOC_ERP})`);
  sqlRaw(`DELETE FROM sys_session WHERE token LIKE 'v55-${RUN}-%'`);
}
function setup() {
  cleanup();
  sql(`INSERT INTO wms_location (id, warehouse_id, zone_id, location_code, location_type, status, deleted) VALUES
      (${LOC_STORE}, ${WH}, ${ZONE}, '${P}-L-STORE', 'STORAGE', 1, 0),
      (${LOC_RET}, ${WH}, ${ZONE}, '${P}-L-RET', 'STORAGE', 1, 0),
      (${LOC_ERP}, ${WH}, ${ZONE}, '${P}-L-ERP', 'STORAGE', 1, 0)`);
  const batches = [
    [INV_STORE, `${P}-STORE`, 30, LOC_STORE],
    [INV_RET_SUP, `${P}-RET-SUP`, 20, LOC_RET],
    [INV_RET_CUST, `${P}-RET-CUST`, 20, LOC_RET]
  ];
  for (let i = 0; i < batches.length; i++) {
    const [id, batch, qty, loc] = batches[i];
    sql(`INSERT INTO wms_inventory
        (id, warehouse_id, owner_id, sku_id, location_id, batch_no, owner_type,
         qty_on_hand, qty_allocated, qty_locked, version, updated_at,
         create_time, update_time, create_by, update_by, deleted) VALUES
        (${id}, ${WH}, ${OWNER}, ${SKU}, ${loc}, '${batch}', 'OWNED',
         ${qty}, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0)`);
    sql(`INSERT INTO wms_inventory_txn
        (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
         qty_change, qty_before, qty_after, ref_order_no, operator_id, remark,
         created_at, create_time, update_time, create_by, update_by, deleted) VALUES
        (${TXN_INIT + i}, 'TXN-${P}-${i}', 'INIT', ${WH}, ${OWNER}, ${SKU}, ${loc}, '${batch}',
         ${qty}, 0, ${qty}, '${P}-INIT', 1, 'V5.5 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0)`);
  }
}

// ==================== 各对接方独立分组 ====================

async function runCommon() {
  await step('F-00 元数据、三层幂等与权限 fail-closed', async () => {
    const meta = await api('GET', '/wms_inventory/v55/meta');
    eq(meta.warehouseScope, 'ALL', 'admin 仓库范围 ALL');
    eq(meta.currentUser, 'admin', 'meta 当前用户 admin');
    eq(meta.partners.length, 9, 'meta 含 9 个对接方档案');
    eq(meta.templates.length, 6, 'meta 含 6 条通知模板');
    ok(meta.enums.docTypes.includes('ERP_PURCHASE_IN') && meta.enums.docTypes.includes('RETURN_OUT_CUST'), 'meta 含 12 种单据类型');
    ok(meta.suppliers.length > 0 && meta.carriers.length > 0 && meta.customers.length > 0, 'meta 含 V5.2 供应商/客户/承运商档案');
    eq(JSON.stringify((await apiAs(TOK_OP, 'GET', '/wms_inventory/v55/meta')).warehouseScope), JSON.stringify(['1001']), 'operator1 仓库范围 [1001]');
    await apiAs(TOK_OP, 'POST', '/wms_inventory/v55/doc/page', { pageNum: 1, pageSize: 5 }, 'operator1 访问 integration 族');
    await apiAs(TOK_OP, 'POST', '/wms_inventory/v55/notify/delivery/page', { pageNum: 1, pageSize: 5 }, 'operator1 访问 notify 族');
    await apiAs(TOK_OP, 'POST', '/wms_inventory/v55/returnout/page', { pageNum: 1, pageSize: 5 }, 'operator1 访问 returnout 族');
    await failStatus(TOK_OP, 'POST', '/wms_inventory/v55/unregistered', {}, 403, '未注册 V55 端点 fail-closed');
    await fail('POST', '/wms_inventory/v55/adapter/push', { requestId: rid('bad-app'), appCode: 'APP-UNKNOWN', docType: 'OMS_ORDER', extOrderNo: ext('bad') },
      40000, '未知对接方被拒', '对接方不存在');
    await fail('POST', '/wms_inventory/v55/adapter/push', { requestId: rid('bad-dt'), appCode: PARTNERS.ERP, docType: 'OMS_ORDER', extOrderNo: ext('bad') },
      40000, '对接方与单据类型不匹配被拒', '不支持单据类型');
  });
}

async function runErp() {
  await step('F-01 ERP：采购入库单 + 三层幂等 + 收货流水 + 主数据同步', async () => {
    const po = ext('ERP-PO');
    const req = rid('erp-po');
    const payload = {
      requestId: req, warehouseId: WH, ownerId: OWNER, skuId: SKU, locationId: LOC_ERP,
      batchNo: `${P}-ERP`, qty: 12, supplierCode: SUP, extOrderNo: po
    };
    const r1 = await api('POST', '/wms_inventory/v55/erp/purchase-in', payload, 'ERP 采购入库下发');
    eq(r1.status, 'RECEIVED', 'ERP 采购入库初始状态 RECEIVED');
    eq(r1.docType, 'ERP_PURCHASE_IN', 'ERP 单据类型');
    ok(r1.docNo && r1.payloadHash, '返回 docNo 与 payloadHash');
    eq(num(`SELECT COUNT(*) FROM wms_open_order_map WHERE app_code='${PARTNERS.ERP}' AND ext_order_no='${po}' AND doc_type='ERP_PURCHASE_IN'`),
      1, '复用 wms_open_order_map 写 1 条映射');

    // 三层幂等：相同 requestId 回放
    const r2 = await api('POST', '/wms_inventory/v55/erp/purchase-in', payload, '同 requestId 回放');
    eq(r2.docNo, r1.docNo, '同 requestId 回放返回同单');
    eq(r2.replayed, true, '回放带 replayed=true');
    // 三层幂等：不同 requestId 同内容 → 命中映射唯一键 + payload_hash 一致
    const r3 = await api('POST', '/wms_inventory/v55/erp/purchase-in', { ...payload, requestId: rid('erp-po-2') }, '换 requestId 同内容重推');
    eq(r3.docNo, r1.docNo, '同内容重推不重复建单');
    eq(r3.replayed, true, '同内容重推带 replayed=true');
    eq(num(`SELECT COUNT(*) FROM wms_v55_integration_doc WHERE ext_order_no='${po}'`), 1, '集成单仍为 1 条');
    // 三层幂等：同单不同内容 → 40001
    await fail('POST', '/wms_inventory/v55/erp/purchase-in', { ...payload, requestId: rid('erp-po-diff'), qty: 99 },
      40001, '同单不同内容拒 40001', '内容不一致');

    // 收货上架：唯一库存写入口 ERP_PURCHASE_IN 流水
    const recvReq = rid('erp-recv');
    const recv = await api('POST', '/wms_inventory/v55/erp/purchase-in/receive',
      { requestId: recvReq, docNo: r1.docNo }, 'ERP 采购入库收货');
    eq(recv.status, 'DONE', '收货后集成单 DONE');
    eq(recv.txnType, 'ERP_PURCHASE_IN', '库存流水类型 ERP_PURCHASE_IN');
    eq(recv.qty, 12, '收货数量 12');
    eq(txnCount('ERP_PURCHASE_IN', r1.docNo), 1, '写 1 条 ERP_PURCHASE_IN 流水');
    const invParts = sqlOne(`SELECT qty_before, qty_change, qty_after FROM wms_inventory_txn
      WHERE txn_type='ERP_PURCHASE_IN' AND ref_order_no='${r1.docNo}'`).split('\t').map(Number);
    eq(invParts[0], 0, '流水 qty_before=0');
    eq(invParts[1], 12, '流水 qty_change=12');
    eq(invParts[2], 12, '流水 qty_after=12 守恒');
    const recv2 = await api('POST', '/wms_inventory/v55/erp/purchase-in/receive',
      { requestId: recvReq, docNo: r1.docNo }, '收货重放');
    eq(recv2.replayed, true, '收货重放 replayed=true');
    eq(txnCount('ERP_PURCHASE_IN', r1.docNo), 1, '收货重放不重复写流水');

    // 主数据同步（4 类）+ upsert
    const masterTypes = ['SKU', 'SUPPLIER', 'CUSTOMER', 'CARRIER'];
    for (const mt of masterTypes) {
      const code = `${P}-${mt}`;
      const m = await api('POST', '/wms_inventory/v55/erp/master/sync', {
        requestId: rid('erp-mst-' + mt), masterType: mt, masterCode: code,
        masterName: `V5.5 同步 ${mt}`, extOrderNo: ext('MST-' + mt), spec: 'SPEC', unit: '件'
      }, `ERP ${mt} 主数据同步`);
      eq(m.status, 'DONE', `${mt} 同步完成`);
      eq(m.masterCode, code, `${mt} 编码回显`);
    }
    eq(num(`SELECT COUNT(*) FROM wms_sku WHERE sku_code='${P}-SKU'`), 1, 'SKU 落主库');
    eq(num(`SELECT COUNT(*) FROM wms_supplier WHERE supplier_code='${P}-SUPPLIER'`), 1, '供应商落主库');
    eq(num(`SELECT COUNT(*) FROM wms_customer WHERE customer_code='${P}-CUSTOMER'`), 1, '客户落主库');
    eq(num(`SELECT COUNT(*) FROM wms_carrier WHERE carrier_code='${P}-CARRIER'`), 1, '承运商落主库');
    // 统一分发入口（按 appCode + docType 路由；同内容重推命中三层幂等）
    const pushBody = {
      requestId: rid('erp-dispatch'), appCode: PARTNERS.ERP, docType: 'ERP_MASTER',
      masterType: 'CARRIER', masterCode: `${P}-CARRIER-DISPATCH`, masterName: 'V5.5 分发承运商',
      extOrderNo: ext('MST-DISPATCH')
    };
    const push = await api('POST', '/wms_inventory/v55/adapter/push', pushBody, '统一分发入口推送主数据');
    eq(push.status, 'DONE', '统一分发入口路由到 ERP 适配器');
    const pushRe = await api('POST', '/wms_inventory/v55/adapter/push',
      { ...pushBody, requestId: rid('erp-dispatch-re') }, '统一分发入口同内容重推');
    eq(pushRe.replayed, true, '统一分发入口命中三层幂等');
  });
}

async function runOms() {
  await step('F-02 OMS：订单下发 + 状态回传可重投 + PULL/ACK', async () => {
    const o = ext('OMS-ORD');
    const r = await api('POST', '/wms_inventory/v55/oms/order', {
      requestId: rid('oms-order'), warehouseId: WH, ownerId: OWNER, skuId: SKU,
      qty: 3, shopCode: 'SHOP-01', extOrderNo: o
    }, 'OMS 订单下发');
    eq(r.status, 'ACCEPTED', 'OMS 订单状态 ACCEPTED');
    eq(r.callback.event, 'ACCEPTED', '自动入队 ACCEPTED 回调');
    const replay = await api('POST', '/wms_inventory/v55/oms/order', {
      requestId: rid('oms-order-re'), warehouseId: WH, ownerId: OWNER, skuId: SKU,
      qty: 3, shopCode: 'SHOP-01', extOrderNo: o
    }, 'OMS 同单重推');
    eq(replay.replayed, true, 'OMS 重推幂等');
    eq(num(`SELECT COUNT(*) FROM wms_open_callback_task WHERE app_code='${PARTNERS.OMS}' AND wms_doc_no='${r.docNo}'`),
      1, 'OMS 重推不重复建回调任务');
    await fail('POST', '/wms_inventory/v55/oms/order', {
      requestId: rid('oms-order-diff'), warehouseId: WH, ownerId: OWNER, skuId: SKU,
      qty: 9, shopCode: 'SHOP-01', extOrderNo: o
    }, 40001, 'OMS 同单不同内容拒 40001', '内容不一致');

    const st1 = await api('POST', '/wms_inventory/v55/oms/status',
      { requestId: rid('oms-st'), docNo: r.docNo, event: 'PICKED' }, 'OMS 状态回传 PICKED');
    eq(st1.event, 'PICKED', '事件 PICKED 入队');
    const st2 = await api('POST', '/wms_inventory/v55/oms/status',
      { requestId: rid('oms-st-re'), docNo: r.docNo, event: 'PICKED' }, 'OMS 同事件重投');
    eq(st2.callback.replayed, true, '同事件重投标记 replayed');
    eq(num(`SELECT COUNT(*) FROM wms_open_callback_task WHERE app_code='${PARTNERS.OMS}' AND wms_doc_no='${r.docNo}' AND event='PICKED'`),
      1, '同事件只保留 1 条任务');
    const rep = await api('POST', '/wms_inventory/v55/callback/replay',
      { appCode: PARTNERS.OMS, docNo: r.docNo, event: 'PICKED' }, '回传任务重投');
    eq(rep.replayed, true, 'callback/replay 返回既有任务');
    eq(rep.event, 'PICKED', '重投事件一致');
    const pull = await api('POST', '/wms_inventory/v55/callback/pull',
      { appCode: PARTNERS.OMS, limit: 50 }, 'PULL 拉取 OMS 回传');
    ok((pull.records || []).some((x) => x.wmsDocNo === r.docNo && x.event === 'PICKED'), 'PULL 可见 PICKED 任务');
    const pending = pull.records.find((x) => x.wmsDocNo === r.docNo && x.event === 'PICKED');
    const ack = await api('POST', '/wms_inventory/v55/callback/ack',
      { taskId: pending.id, status: 'SUCCESS' }, 'ACK 确认');
    eq(ack.status, 'SUCCESS', 'ACK 后置 SUCCESS');
    ok(ack.deliveredAt, 'ACK 后写 deliveredAt');
    eq(sqlOne(`SELECT ext_status FROM wms_v55_integration_doc WHERE doc_no='${r.docNo}'`), 'PICKED', '回写集成单 ext_status');
  });
}

async function runTms() {
  await step('F-03 TMS：发运单/面单/轨迹回传（承运商来自 V5.2）', async () => {
    const o = ext('TMS-SHIP');
    const r = await api('POST', '/wms_inventory/v55/tms/shipment', {
      requestId: rid('tms-ship'), warehouseId: WH, ownerId: OWNER, carrierCode: CAR,
      extOrderNo: o, waybillNo: `${P}-WB-01`, traceLocation: '上海主仓'
    }, 'TMS 发运单创建');
    eq(r.status, 'DONE', '发运单状态 DONE');
    eq(r.partnerCode, CAR, '承运商档案校验通过');
    eq(r.waybillNo, `${P}-WB-01`, '运单号回显');
    eq(num(`SELECT COUNT(*) FROM wms_v55_tms_trace WHERE waybill_no='${P}-WB-01' AND trace_status='CREATED'`), 1, '自动写 CREATED 轨迹');
    await fail('POST', '/wms_inventory/v55/tms/shipment', {
      requestId: rid('tms-bad-car'), warehouseId: WH, ownerId: OWNER, carrierCode: 'CAR-NOT-EXIST',
      extOrderNo: ext('TMS-BAD')
    }, 40400, '非法承运商被拒', '承运商档案');
    const w = await api('POST', '/wms_inventory/v55/tms/waybill', {
      requestId: rid('tms-wb'), waybillNo: `${P}-WB-01`, labelCode: `${P}-LBL`, extOrderNo: o
    }, 'TMS 面单回传');
    eq(w.labelCode, `${P}-LBL`, '面单编码回显');
    eq(w.callback.event, 'SHIPPED', '面单回传触发 SHIPPED 回调');
    const t1 = await api('POST', '/wms_inventory/v55/tms/trace', {
      requestId: rid('tms-tr1'), waybillNo: `${P}-WB-01`, traceStatus: 'IN_TRANSIT',
      traceTime: '2027-01-01 11:00:00', traceLocation: '杭州中转场'
    }, '轨迹 IN_TRANSIT');
    eq(t1.traceStatus, 'IN_TRANSIT', '轨迹状态 IN_TRANSIT');
    const t2 = await api('POST', '/wms_inventory/v55/tms/trace', {
      requestId: rid('tms-tr1-re'), waybillNo: `${P}-WB-01`, traceStatus: 'IN_TRANSIT',
      traceTime: '2027-01-01 11:00:00', traceLocation: '杭州中转场'
    }, '同轨迹重投');
    eq(t2.replayed, true, '轨迹重投标记 replayed');
    eq(num(`SELECT COUNT(*) FROM wms_v55_tms_trace WHERE waybill_no='${P}-WB-01'`), 2, '轨迹只追加且去重（CREATED + IN_TRANSIT）');
    const tp = await api('POST', '/wms_inventory/v55/tms/trace/page', { waybillNo: `${P}-WB-01`, pageNum: 1, pageSize: 20 }, '轨迹分页');
    eq(tp.total, 2, '轨迹分页总数 2');
    await fail('POST', '/wms_inventory/v55/tms/trace', {
      requestId: rid('tms-bad-st'), waybillNo: `${P}-WB-01`, traceStatus: 'UNKNOWN'
    }, 40000, '非法轨迹状态被拒', 'traceStatus');
  });
}

async function runSrm() {
  await step('F-04 SRM：预约与 ASN（供应商来自 V5.2）', async () => {
    const a = await api('POST', '/wms_inventory/v55/srm/appointment', {
      requestId: rid('srm-ap'), supplierCode: SUP2, warehouseId: WH,
      appointmentTime: '2027-01-02 09:00:00', dockNo: 'D-01', extOrderNo: ext('SRM-AP')
    }, 'SRM 预约');
    eq(a.status, 'ACCEPTED', '预约状态 ACCEPTED');
    eq(a.extStatus, 'APPOINTED', '预约回传状态 APPOINTED');
    await fail('POST', '/wms_inventory/v55/srm/appointment', {
      requestId: rid('srm-bad-sup'), supplierCode: 'SUP-NOT-EXIST', warehouseId: WH,
      appointmentTime: '2027-01-02 09:00:00', extOrderNo: ext('SRM-BAD')
    }, 40400, '非法供应商被拒', '供应商档案');
    const asn = await api('POST', '/wms_inventory/v55/srm/asn', {
      requestId: rid('srm-asn'), supplierCode: SUP2, warehouseId: WH, ownerId: OWNER,
      skuId: SKU, qty: 8, batchNo: `${P}-ASN`, appointmentNo: a.docNo, extOrderNo: ext('SRM-ASN')
    }, 'SRM ASN');
    eq(asn.status, 'ACCEPTED', 'ASN 状态 ACCEPTED');
    eq(asn.extStatus, 'ASN_RECEIVED', 'ASN 回传状态');
    const asnRe = await api('POST', '/wms_inventory/v55/srm/asn', {
      requestId: rid('srm-asn-re'), supplierCode: SUP2, warehouseId: WH, ownerId: OWNER,
      skuId: SKU, qty: 8, batchNo: `${P}-ASN`, appointmentNo: a.docNo, extOrderNo: ext('SRM-ASN')
    }, 'ASN 重推');
    eq(asnRe.replayed, true, 'ASN 重推幂等');
    await fail('POST', '/wms_inventory/v55/srm/asn', {
      requestId: rid('srm-asn-wrong'), supplierCode: SUP, warehouseId: WH, ownerId: OWNER,
      skuId: SKU, qty: 8, appointmentNo: a.docNo, extOrderNo: ext('SRM-ASN-W')
    }, 40000, 'ASN 供应商与预约不符被拒', '不一致');
    await fail('POST', '/wms_inventory/v55/srm/asn', {
      requestId: rid('srm-asn-noap'), supplierCode: SUP2, warehouseId: WH, ownerId: OWNER,
      skuId: SKU, qty: 8, appointmentNo: 'AP-NOT-EXIST', extOrderNo: ext('SRM-ASN-NA')
    }, 40400, '预约单不存在被拒', '预约单不存在');
  });
}

async function runEcom() {
  await step('F-05 电商平台：平台订单 + 发货回传', async () => {
    const o = ext('ECOM-ORD');
    const r = await api('POST', '/wms_inventory/v55/ecom/order', {
      requestId: rid('ecom-order'), platformCode: 'TAOBAO', warehouseId: WH, ownerId: OWNER,
      skuId: SKU, qty: 2, extOrderNo: o
    }, '平台订单下发');
    eq(r.status, 'ACCEPTED', '平台订单 ACCEPTED');
    eq(r.callback.event, 'ACCEPTED', '平台订单入队 ACCEPTED 回调');
    await fail('POST', '/wms_inventory/v55/ecom/order', {
      requestId: rid('ecom-bad-plat'), platformCode: 'UNKNOWN', warehouseId: WH, ownerId: OWNER,
      skuId: SKU, qty: 2, extOrderNo: ext('ECOM-BAD')
    }, 40000, '非法平台编码被拒', 'platformCode');
    const ship = await api('POST', '/wms_inventory/v55/ecom/shipping', {
      requestId: rid('ecom-ship'), docNo: r.docNo, waybillNo: `${P}-ECOM-WB`, carrierCode: CAR
    }, '平台发货回传');
    eq(ship.callback.event, 'SHIPPED', '发货回传事件 SHIPPED');
    eq(sqlOne(`SELECT ext_status FROM wms_v55_integration_doc WHERE doc_no='${r.docNo}'`), 'SHIPPED', '集成单回写 SHIPPED');
    const rep = await api('POST', '/wms_inventory/v55/callback/replay',
      { appCode: PARTNERS.ECOM, docNo: r.docNo, event: 'SHIPPED' }, '平台回调重投');
    eq(rep.replayed, true, '平台回调可重投');
    eq(num(`SELECT COUNT(*) FROM wms_open_callback_task WHERE app_code='${PARTNERS.ECOM}' AND wms_doc_no='${r.docNo}'`), 2, 'ACCEPTED + SHIPPED 共 2 条回调');
  });
}

async function runStore() {
  await step('F-06 门店系统：补货/调拨单 + 调拨出库流水', async () => {
    const rp = await api('POST', '/wms_inventory/v55/store/replenish', {
      requestId: rid('store-rp'), storeCode: 'ST-001', warehouseId: WH, ownerId: OWNER,
      skuId: SKU, qty: 6, extOrderNo: ext('STORE-RP')
    }, '门店补货单');
    eq(rp.status, 'ACCEPTED', '补货单 ACCEPTED');
    const tf = await api('POST', '/wms_inventory/v55/store/transfer', {
      requestId: rid('store-tf'), storeCode: 'ST-001', toStoreCode: 'ST-002',
      warehouseId: WH, ownerId: OWNER, skuId: SKU, locationId: LOC_STORE,
      batchNo: `${P}-STORE`, qty: 7, extOrderNo: ext('STORE-TF')
    }, '门店调拨单');
    eq(tf.status, 'ACCEPTED', '调拨单 ACCEPTED');
    await fail('POST', '/wms_inventory/v55/store/transfer', {
      requestId: rid('store-tf-bad'), storeCode: 'ST-001', toStoreCode: 'ST-001',
      warehouseId: WH, ownerId: OWNER, skuId: SKU, qty: 1, extOrderNo: ext('STORE-TF-BAD')
    }, 40000, '同门店调拨被拒', 'toStoreCode');
    const before = qtyOf(INV_STORE);
    eq(before, 30, '调拨前库存 30');
    const execReq = rid('store-exec');
    const ex = await api('POST', '/wms_inventory/v55/store/transfer/execute',
      { requestId: execReq, docNo: tf.docNo }, '门店调拨出库执行');
    eq(ex.status, 'DONE', '调拨执行完成');
    eq(ex.txnType, 'STORE_TRANSFER_OUT', '流水类型 STORE_TRANSFER_OUT');
    eq(qtyOf(INV_STORE), 23, '库存由 30 扣减至 23');
    eq(txnCount('STORE_TRANSFER_OUT', tf.docNo), 1, '写 1 条 STORE_TRANSFER_OUT 流水');
    const ex2 = await api('POST', '/wms_inventory/v55/store/transfer/execute',
      { requestId: execReq, docNo: tf.docNo }, '调拨执行重放');
    eq(ex2.replayed, true, '调拨执行重放 replayed=true');
    eq(qtyOf(INV_STORE), 23, '重放不重复扣库存');
    await fail('POST', '/wms_inventory/v55/store/transfer/execute', {
      requestId: rid('store-exec-again'), docNo: tf.docNo
    }, 40001, '已完成单据再次执行被状态机拒绝', '状态跃迁被拒');
  });
}

async function runSoap() {
  await step('F-07 SOAP：独立适配层 + XML Envelope + XXE 禁用 + 只追加日志', async () => {
    const o = ext('SOAP-LEGACY');
    const xml = `<soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"><soap:Body><PurchaseIn>`
      + `<extOrderNo>${o}</extOrderNo><warehouseId>${WH}</warehouseId><ownerId>${OWNER}</ownerId>`
      + `<skuId>${SKU}</skuId><locationId>${LOC_ERP}</locationId><qty>4</qty>`
      + `<batchNo>${P}-SOAP</batchNo><supplierCode>${SUP}</supplierCode>`
      + `</PurchaseIn></soap:Body></soap:Envelope>`;
    const req = rid('soap');
    const r = await api('POST', '/wms_inventory/v55/soap/invoke',
      { requestId: req, soapAction: 'urn:wms:CreatePurchaseIn', xml }, 'SOAP 老 ERP 调用');
    eq(r.status, 'ACCEPTED', 'SOAP 载荷已受理');
    includes(r.responseXml, '<status>ACCEPTED</status>', '返回 SOAP 响应 Envelope');
    eq(num(`SELECT COUNT(*) FROM wms_v55_soap_log WHERE request_id='${req}'`), 1, '写 1 条只追加 SOAP 日志');
    const rep = await api('POST', '/wms_inventory/v55/soap/invoke',
      { requestId: rid('soap-re'), soapAction: 'urn:wms:CreatePurchaseIn', xml }, 'SOAP 同单重推');
    eq(rep.replayed, true, 'SOAP 同单重推幂等');
    eq(num(`SELECT COUNT(*) FROM wms_v55_soap_log WHERE request_id='${req}'`), 1, '重推不重复写 SOAP 日志');
    const xxe = `<!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>`
      + `<soap:Envelope><soap:Body><PurchaseIn><extOrderNo>${ext('XXE')}</extOrderNo></PurchaseIn></soap:Body></soap:Envelope>`;
    await fail('POST', '/wms_inventory/v55/soap/invoke',
      { requestId: rid('soap-xxe'), soapAction: 'urn:wms:CreatePurchaseIn', xml: xxe },
      40000, 'SOAP XXE 被拒绝', 'SOAP XML 解析失败');
    const lp = await api('POST', '/wms_inventory/v55/soap/log/page',
      { requestId: req, pageNum: 1, pageSize: 10 }, 'SOAP 日志分页');
    eq(lp.total, 1, 'SOAP 日志可查出调用');
  });
}

async function runNotify() {
  await step('F-08/F-09 通知通道：邮件/短信模拟送达 + 模板 + 三通道下发 + 重试', async () => {
    const tplPage = await api('POST', '/wms_inventory/v55/notify/template/page',
      { pageNum: 1, pageSize: 50 }, '模板分页');
    eq(tplPage.total, 6, '种子模板 6 条（IN_SITE/EMAIL/SMS）');
    const tplCode = `${P}-TPL`;
    const saved = await api('POST', '/wms_inventory/v55/notify/template/save', {
      requestId: rid('tpl-save'), templateCode: tplCode, templateName: 'V5.5 测试模板',
      channel: 'EMAIL', title: '【WMS】${skuCode} 提醒', content: '可用量 ${available}', status: 1
    }, '模板保存');
    eq(saved.templateCode, tplCode, '模板保存回显');
    const reqEmail = rid('notify-email');
    const em = await api('POST', '/wms_inventory/v55/notify/send', {
      requestId: reqEmail, channel: 'EMAIL', templateCode: 'TPL_STOCK_ALERT',
      receiver: `v55-${RUN}@example.com`, params: { skuCode: 'SKU1001', available: '3', threshold: '10' }
    }, '邮件模拟发送');
    eq(em.status, 'SENT', '模拟邮件送达状态 SENT');
    eq(em.provider, 'MOCK-GATEWAY', '提供方 MOCK-GATEWAY');
    includes(em.renderedTitle, 'SKU1001', '模板占位符渲染标题');
    includes(em.renderedContent, '可用量 3', '模板占位符渲染内容');
    const emRe = await api('POST', '/wms_inventory/v55/notify/send', {
      requestId: reqEmail, channel: 'EMAIL', templateCode: 'TPL_STOCK_ALERT',
      receiver: `v55-${RUN}@example.com`, params: { skuCode: 'SKU1001', available: '3', threshold: '10' }
    }, '邮件同 requestId 重放');
    eq(emRe.deliveryNo, em.deliveryNo, '重放回同一送达流水');
    eq(num(`SELECT COUNT(*) FROM wms_v55_notify_delivery WHERE request_id='${reqEmail}'`), 1, '重放不重复写送达记录');
    await fail('POST', '/wms_inventory/v55/notify/send', {
      requestId: rid('notify-bad-mail'), channel: 'EMAIL', templateCode: 'TPL_STOCK_ALERT',
      receiver: 'not-an-email'
    }, 40000, '非法邮箱被拒', 'EMAIL 通道 receiver');
    await fail('POST', '/wms_inventory/v55/notify/send', {
      requestId: rid('notify-bad-sms'), channel: 'SMS', templateCode: 'TPL_STOCK_ALERT',
      receiver: '12345'
    }, 40000, '非法手机号被拒', 'SMS 通道 receiver');

    const reqFail = rid('notify-fail');
    const failed = await api('POST', '/wms_inventory/v55/notify/send', {
      requestId: reqFail, channel: 'SMS', templateCode: 'TPL_STOCK_ALERT',
      receiver: '13800138000', params: { skuCode: 'SKU1001', available: '1', threshold: '10', mockStatus: 'FAILED' }
    }, '模拟短信失败');
    eq(failed.status, 'FAILED', '模拟通道可产生 FAILED');
    const retried = await api('POST', '/wms_inventory/v55/notify/retry',
      { requestId: rid('notify-retry'), deliveryNo: failed.deliveryNo, mockStatus: 'SENT' }, '失败送达重试');
    eq(retried.status, 'SENT', '重试成功 SENT');
    eq(retried.retryOf, failed.deliveryNo, '重试关联原送达流水');
    eq(num(`SELECT COUNT(*) FROM wms_v55_notify_delivery WHERE request_id LIKE '${P}-%' AND channel='SMS' AND receiver='13800138000'`),
      2, '只追加：原失败记录保留 + 新增重试记录');

    const ch = await api('POST', '/wms_inventory/v55/notify/channel/push', {
      requestId: rid('ch-push'), channel: 'ALL', templateCode: 'TPL_STOCK_ALERT',
      receiver: 'admin',
      receivers: { IN_SITE: 'admin', EMAIL: `v55-${RUN}@example.com`, SMS: '13800138000' },
      params: { skuCode: 'SKU1002', available: '4', threshold: '10' }
    }, '三通道一键下发');
    eq(ch.channelCount, 3, 'IN_SITE + EMAIL + SMS 三通道');
    eq(num(`SELECT COUNT(*) FROM wms_notify_message WHERE title LIKE '%SKU1002%'`), 1, '站内信写 V3.2 wms_notify_message');
    const dp = await api('POST', '/wms_inventory/v55/notify/delivery/page',
      { channel: 'EMAIL', receiver: `v55-${RUN}@example.com`, pageNum: 1, pageSize: 20 }, '送达记录分页');
    eq(dp.total, 2, '送达记录只追加：单发 1 条 + 三通道下发 1 条');
  });
}

async function runReturn() {
  await step('F-10 退货出库：退供/退客户状态机 + 库存流水 + 详情', async () => {
    const supExt = ext('RET-SUP'), cusExt = ext('RET-CUS');
    const base = {
      warehouseId: WH, ownerId: OWNER, skuId: SKU,
      batchNo: `${P}-RET-SUP`, locationId: LOC_RET, qty: 5, sourceOrderNo: `${P}-IN-1`
    };
    const rs = await api('POST', '/wms_inventory/v55/returnout/create', {
      ...base, requestId: rid('ro-sup'), returnType: 'SUPPLIER', partnerCode: SUP, extOrderNo: supExt
    }, '退供应商建单');
    eq(rs.status, 'CREATED', '退供单 CREATED');
    eq(rs.txnType, 'RETURN_SUPPLIER_OUT', '退供流水类型');
    const rsRe = await api('POST', '/wms_inventory/v55/returnout/create', {
      ...base, requestId: rid('ro-sup-re'), returnType: 'SUPPLIER', partnerCode: SUP, extOrderNo: supExt
    }, '退供同单重推');
    eq(rsRe.replayed, true, '退供重推幂等');
    eq(num(`SELECT COUNT(*) FROM wms_v55_return_out_order WHERE ext_order_no='${supExt}'`), 1, '不重复建退货出库单');
    await fail('POST', '/wms_inventory/v55/returnout/execute', {
      requestId: rid('ro-early'), returnNo: rs.returnNo
    }, 40001, '未审批直接出库被拒', '状态跃迁被拒');
    const ap = await api('POST', '/wms_inventory/v55/returnout/approve',
      { requestId: rid('ro-ap'), returnNo: rs.returnNo }, '退供审批');
    eq(ap.status, 'APPROVED', '退供单 APPROVED');
    const before = qtyOf(INV_RET_SUP);
    eq(before, 20, '退供前库存 20');
    const exReq = rid('ro-ex');
    const ex = await api('POST', '/wms_inventory/v55/returnout/execute',
      { requestId: exReq, returnNo: rs.returnNo }, '退供出库');
    eq(ex.status, 'DONE', '退供出库完成');
    eq(ex.txnType, 'RETURN_SUPPLIER_OUT', '退供流水类型');
    eq(qtyOf(INV_RET_SUP), 15, '退供库存由 20 扣减至 15');
    eq(txnCount('RETURN_SUPPLIER_OUT', rs.returnNo), 1, '写 1 条 RETURN_SUPPLIER_OUT 流水');
    const detail = await api('GET', `/wms_inventory/v55/returnout/detail?returnNo=${rs.returnNo}`, undefined, '退货出库详情');
    eq(detail.txns.length, 1, '详情含 1 条库存流水');
    ok(detail.integrationDoc, '详情含关联集成单');
    const exRe = await api('POST', '/wms_inventory/v55/returnout/execute',
      { requestId: exReq, returnNo: rs.returnNo }, '退供出库重放');
    eq(exRe.replayed, true, '出库重放幂等');
    eq(qtyOf(INV_RET_SUP), 15, '重放不重复扣库存');

    const rc = await api('POST', '/wms_inventory/v55/returnout/create', {
      ...base, requestId: rid('ro-cus'), returnType: 'CUSTOMER', partnerCode: CUS,
      batchNo: `${P}-RET-CUST`, extOrderNo: cusExt
    }, '退回客户建单');
    eq(rc.txnType, 'RETURN_CUSTOMER_OUT', '退客户流水类型');
    await api('POST', '/wms_inventory/v55/returnout/approve',
      { requestId: rid('ro-cus-ap'), returnNo: rc.returnNo }, '退客户审批');
    await api('POST', '/wms_inventory/v55/returnout/execute',
      { requestId: rid('ro-cus-ex'), returnNo: rc.returnNo }, '退客户出库');
    eq(qtyOf(INV_RET_CUST), 15, '退客户库存由 20 扣减至 15');
    eq(txnCount('RETURN_CUSTOMER_OUT', rc.returnNo), 1, '写 1 条 RETURN_CUSTOMER_OUT 流水');
    const rcPage = await api('POST', '/wms_inventory/v55/returnout/page',
      { returnType: 'CUSTOMER', status: 'DONE', pageNum: 1, pageSize: 20 }, '退货出库分页');
    eq(rcPage.total, 1, '按类型+状态分页准确');
    const rca = await api('POST', '/wms_inventory/v55/returnout/create', {
      ...base, requestId: rid('ro-cancel'), returnType: 'SUPPLIER', partnerCode: SUP,
      extOrderNo: ext('RET-CANCEL')
    }, '待取消退供单');
    const c = await api('POST', '/wms_inventory/v55/returnout/cancel',
      { requestId: rid('ro-cancel-act'), returnNo: rca.returnNo }, '取消退货出库单');
    eq(c.status, 'CANCELLED', '取消成功 CANCELLED');
    eq(qtyOf(INV_RET_SUP), 15, '取消不动库存');
    await fail('POST', '/wms_inventory/v55/returnout/create', {
      ...base, requestId: rid('ro-bad-sup'), returnType: 'SUPPLIER', partnerCode: 'SUP-NOT-EXIST',
      extOrderNo: ext('RET-BAD-SUP')
    }, 40400, '非法供应商建退供单被拒', '供应商档案');
  });
}

async function mainRun() {
  const partners = parsePartners();
  console.log(`V5.5 e2e START run=${RUN} partners=${partners.join(',')}`);
  setup();
  TOKEN = issueToken('admin', 'admin');
  TOK_OP = issueToken('operator1', 'op');
  TOK_MGR = issueToken('manager1', 'mgr');

  await runCommon();
  const runners = {
    ERP: runErp, OMS: runOms, TMS: runTms, SRM: runSrm,
    ECOM: runEcom, STORE: runStore, SOAP: runSoap, NOTIFY: runNotify, RETURN: runReturn
  };
  for (const p of partners) await runners[p]();

  await step('F-99 收尾清理复核', async () => {
    cleanup();
    const counts = [
      ['wms_v55_integration_doc', `SELECT COUNT(*) FROM wms_v55_integration_doc WHERE request_id LIKE '${P}-%' OR ext_order_no LIKE '${P}-%'`],
      ['wms_open_order_map', `SELECT COUNT(*) FROM wms_open_order_map WHERE request_id LIKE '${P}-%' OR ext_order_no LIKE '${P}-%'`],
      ['wms_open_callback_task', `SELECT COUNT(*) FROM wms_open_callback_task WHERE request_id LIKE '${P}-%' OR ext_order_no LIKE '${P}-%'`],
      ['wms_v55_notify_delivery', `SELECT COUNT(*) FROM wms_v55_notify_delivery WHERE request_id LIKE '${P}-%'`],
      ['wms_v55_tms_trace', `SELECT COUNT(*) FROM wms_v55_tms_trace WHERE waybill_no LIKE '${P}-%'`],
      ['wms_v55_soap_log', `SELECT COUNT(*) FROM wms_v55_soap_log WHERE request_id LIKE '${P}-%'`],
      ['wms_v55_return_out_order', `SELECT COUNT(*) FROM wms_v55_return_out_order WHERE request_id LIKE '${P}-%'`],
      ['wms_inventory_txn', `SELECT COUNT(*) FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR ref_order_no LIKE '${P}-%'`],
      ['wms_inventory', `SELECT COUNT(*) FROM wms_inventory WHERE batch_no LIKE '${P}%'`],
      ['wms_location', `SELECT COUNT(*) FROM wms_location WHERE id IN (${LOC_STORE},${LOC_RET},${LOC_ERP})`],
      ['wms_request_log', `SELECT COUNT(*) FROM wms_request_log WHERE request_id LIKE '${P}-%'`],
      ['sys_session', `SELECT COUNT(*) FROM sys_session WHERE token LIKE 'v55-${RUN}-%'`]
    ];
    for (const [name, query] of counts) eq(sql(query).trim(), '0', `清理后 ${name} 归零`);
  });

  console.log(`\nV5.5 结果：${checks}/${checks} 断言通过（对接方：${partners.join(',')}）`);
}

mainRun().catch((e) => {
  console.error(`\nV5.5 失败：${e.message}`);
  try { cleanup(); } catch { /* ignore */ }
  process.exit(1);
});
