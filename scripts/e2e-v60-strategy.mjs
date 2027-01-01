#!/usr/bin/env node
/**
 * WMS V6.0 规则引擎与策略可配置端到端验证（S8）。
 *
 * 与 e2e-cloud / v40 / v41 / v51 / v52 / v53 / v54 独立：夹具前缀 `V60-<run>` 与固定夹具 ID（690xxx），
 * 自建自清，不触碰既有 seed 现场（不改 seed 库存、不改既有策略种子行）。
 *
 * 核心验收：同一脚本跑 FIFO 与 FEFO 双策略各一次，两轮均通过；策略切换零 DDL。
 * 覆盖 12 条排期条目：
 *   F-01 元数据、fail-closed 权限三族、范围守卫
 *   F-02 双策略 FIFO / FEFO（同一脚本各一次）+ 候选排序 + 策略驱动分配 + 决策留痕 + 幂等
 *   F-03 拣货策略 FIFO/FEFO/NEAR_EXPIRY 与路径建议
 *   F-04 M4-11 人工覆盖路径并记原因（条件 UPDATE）
 *   F-05 M10-3 波次策略（合并 V5.3 模板）与 M10-11 订单合并规则
 *   F-06 M10-12/M4-8 订单拆分（AVAILABLE/EXPIRY/CARRIER）与单据层落点
 *   F-07 M10-13 承运商选择（V5.2 档案 + 计费规则）
 *   F-08 M10-4 库位分配（ABC 分区 + 温层隔离硬约束）
 *   F-09 M10-9 补货策略执行侧（生成任务，不自动执行）
 *   F-10 M10-15 任务优先级规则（仅给建议）
 *   F-11 M16-6 阶梯计费（区间列转行、累进/满量、零 DDL）
 *   F-12 策略配置增改启停、零 DDL、决策留痕只追加校验
 *   F-13 越权与守卫、收尾清理复核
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
const P = `V60-${RUN}`;

// ---------- 固定夹具 ----------
const WH = 1001, OWNER = 1001, ZONE = 1002, SKU = 699001;
const LOC_OLD = 690001, LOC_EXP = 690002, LOC_NEW = 690003, LOC_CHILL = 690004;
const INV_OLD = 690101, INV_EXP = 690102, INV_NEW = 690103;
const TXN1 = 690401;
const ORD_FIFO = 690201, ORD_FEFO = 690202, ORD_SPLIT = 690203, ORD_WAVE = 690204, ORD_WAVE2 = 690205;
const ITEM_FIFO = 690301, ITEM_FEFO = 690302, ITEM_SPLIT = 690303, ITEM_WAVE = 690304, ITEM_WAVE2 = 690305;
const OUT_FIFO_NO = `${P}-OUT-FIFO`, OUT_FEFO_NO = `${P}-OUT-FEFO`, OUT_SPLIT_NO = `${P}-OUT-SPLIT`,
  OUT_WAVE_NO = `${P}-OUT-WAVE`, OUT_WAVE2_NO = `${P}-OUT-WAVE2`;
const BATCH_OLD = `${P}-OLD`, BATCH_EXP = `${P}-EXP`, BATCH_NEW = `${P}-NEW`;
const LOC_IDS = [LOC_OLD, LOC_EXP, LOC_NEW, LOC_CHILL];
const INV_IDS = [INV_OLD, INV_EXP, INV_NEW];
const ORD_IDS = [ORD_FIFO, ORD_FEFO, ORD_SPLIT, ORD_WAVE, ORD_WAVE2];

let checks = 0;
let TOKEN, TOK_OP, TOK_MGR, TOK_OWNER;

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
  const token = `v60-${RUN}-${tag}`;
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
  // 部分策略（波次/合并/承运商/计费）留痕无 requestId/bizNo，按 V60 全前缀 + 空业务号一并清理
  sql(`DELETE FROM wms_strategy_decision_log
       WHERE request_id LIKE 'V60-%' OR biz_no LIKE 'V60-%'
          OR (request_id IS NULL AND biz_no IS NULL)`);
  sql(`DELETE FROM wms_order_split_record WHERE split_no LIKE '${P}-%' OR source_order_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_pick_path_advice WHERE advice_no LIKE '${P}-%' OR order_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_replenish_task WHERE task_no LIKE '${P}-%' OR request_id LIKE '${P}-%'`);
  sql(`DELETE FROM wms_billing_tier WHERE remark LIKE '${P}-%' OR rule_id = 699001`);
  sql(`DELETE FROM wms_billing_rule WHERE id = 699001 AND fee_type = 'TIER_E2E'`);
  sql(`DELETE FROM wms_strategy_rule WHERE rule_code LIKE '${P}-%'`);
  sql(`DELETE FROM wms_allocation WHERE order_id IN (${ORD_IDS.join(',')})`);
  sql(`DELETE FROM wms_outbound_order_item WHERE order_id IN (${ORD_IDS.join(',')})`);
  sql(`DELETE FROM wms_outbound_order WHERE id IN (${ORD_IDS.join(',')}) OR order_no LIKE '${P}-%'`);
  sql(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR ref_order_no LIKE '${P}-%' OR id >= ${TXN1} AND id < ${TXN1 + 10}`);
  sql(`DELETE FROM wms_inventory WHERE batch_no LIKE '${P}%' OR id IN (${INV_IDS.join(',')}) OR sku_id = ${SKU}`);
  sql(`DELETE FROM wms_location WHERE id IN (${LOC_IDS.join(',')})`);
  sql(`DELETE FROM wms_sku WHERE id = ${SKU} AND sku_code = 'V60-E2E-SKU'`);
  sqlRaw(`DELETE FROM wms_warehouse.wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM sys_session WHERE token LIKE 'v60-${RUN}-%'`);
}

function setup() {
  cleanup();
  // 恢复基线策略：上一轮失败可能在切换后中断，重跑必须从 FEFO 默认语义开始
  sql(`UPDATE wms_strategy_rule SET action_code = 'FEFO', update_time = NOW()
       WHERE strategy_code = 'ALLOC_FIFO_FEFO' AND rule_code = 'DEFAULT-FEFO' AND enabled = 1 AND deleted = 0`);
  // 专用 SKU：避免与历史 seed 库存纠缠，保证候选排序断言稳定
  sql(`INSERT INTO wms_sku (id, sku_code, sku_name, spec, unit, weight, is_batch, status, deleted)
       VALUES (${SKU}, 'V60-E2E-SKU', 'V6.0 策略引擎专用SKU', 'E2E', '件', 0.5, 1, 1, 0)`);
  sql(`INSERT INTO wms_billing_rule (id, owner_id, fee_type, fee_name, unit_price, calc_mode, status, create_by, deleted)
       VALUES (699001, 0, 'TIER_E2E', 'V6.0 阶梯试算专用', 0.2000, 'QTY_DAY', 1, 'admin', 0)`);
  // 库位：OLD/EXP/NEW 为 NORMAL 温层，CHILL 用于温层隔离断言
  sql(`INSERT INTO wms_location
      (id, warehouse_id, zone_id, location_code, location_type, row_no, col_no, temp_zone, status, deleted) VALUES
      (${LOC_OLD}, ${WH}, ${ZONE}, '${P}-A-01-01', '横梁', 1, 1, 'NORMAL', 1, 0),
      (${LOC_EXP}, ${WH}, ${ZONE}, '${P}-A-01-02', '横梁', 1, 2, 'NORMAL', 1, 0),
      (${LOC_NEW}, ${WH}, ${ZONE}, '${P}-A-02-01', '横梁', 2, 1, 'NORMAL', 1, 0),
      (${LOC_CHILL}, ${WH}, ${ZONE}, 'A-${P}-C-01-01', '冷藏', 1, 1, 'CHILL', 1, 0)`);
  // 期初库存与流水一一对应（FIFO 与 FEFO 排序故意不同：OLD 早生产但效期远，EXP 晚生产但效期近）
  sql(`INSERT INTO wms_inventory
      (id, warehouse_id, owner_id, sku_id, location_id, batch_no, production_date, expiry_date,
       owner_type, qty_on_hand, qty_allocated, qty_locked, version, updated_at,
       create_time, update_time, create_by, update_by, deleted) VALUES
      (${INV_OLD}, ${WH}, ${OWNER}, ${SKU}, ${LOC_OLD}, '${BATCH_OLD}', '2026-01-10', '2027-06-30',
       'OWNED', 10, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_EXP}, ${WH}, ${OWNER}, ${SKU}, ${LOC_EXP}, '${BATCH_EXP}', '2026-03-01', '2027-02-28',
       'OWNED', 6, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
      (${INV_NEW}, ${WH}, ${OWNER}, ${SKU}, ${LOC_NEW}, '${BATCH_NEW}', '2026-11-01', '2028-05-01',
       'OWNED', 12, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0)`);
  sql(`INSERT INTO wms_inventory_txn
      (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
       qty_change, qty_before, qty_after, ref_order_no, operator_id, remark,
       created_at, create_time, update_time, create_by, update_by, deleted) VALUES
      (${TXN1}, 'TXN-${P}-1', 'INIT', ${WH}, ${OWNER}, ${SKU}, ${LOC_OLD}, '${BATCH_OLD}', 10, 0, 10, '${P}-INIT', 1, 'V6.0 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 1}, 'TXN-${P}-2', 'INIT', ${WH}, ${OWNER}, ${SKU}, ${LOC_EXP}, '${BATCH_EXP}', 6, 0, 6, '${P}-INIT', 1, 'V6.0 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 2}, 'TXN-${P}-3', 'INIT', ${WH}, ${OWNER}, ${SKU}, ${LOC_NEW}, '${BATCH_NEW}', 12, 0, 12, '${P}-INIT', 1, 'V6.0 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0)`);
  sql(`INSERT INTO wms_outbound_order
      (id, order_no, order_type, warehouse_id, owner_id, status, audit_status, priority, carrier, deleted, create_time, update_time) VALUES
      (${ORD_FIFO}, '${OUT_FIFO_NO}', 'SALES', ${WH}, ${OWNER}, 'CREATED', 'APPROVED', 0, 'CAR-20260001', 0, NOW(), NOW()),
      (${ORD_FEFO}, '${OUT_FEFO_NO}', 'SALES', ${WH}, ${OWNER}, 'CREATED', 'APPROVED', 0, 'CAR-20260001', 0, NOW(), NOW()),
      (${ORD_SPLIT}, '${OUT_SPLIT_NO}', 'SALES', ${WH}, ${OWNER}, 'CREATED', 'APPROVED', 0, 'CAR-20260001', 0, NOW(), NOW()),
      (${ORD_WAVE}, '${OUT_WAVE_NO}', 'SALES', ${WH}, ${OWNER}, 'CREATED', 'APPROVED', 0, 'CAR-20260001', 0, NOW(), NOW()),
      (${ORD_WAVE2}, '${OUT_WAVE2_NO}', 'SALES', ${WH}, ${OWNER}, 'CREATED', 'APPROVED', 0, 'CAR-20260001', 0, NOW(), NOW())`);
  sql(`INSERT INTO wms_outbound_order_item
      (id, order_id, line_no, sku_id, batch_no, order_qty, allocated_qty, picked_qty, shipped_qty, status, owner_id, deleted, create_time, update_time) VALUES
      (${ITEM_FIFO}, ${ORD_FIFO}, 1, ${SKU}, '${BATCH_OLD}', 10, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW()),
      (${ITEM_FEFO}, ${ORD_FEFO}, 1, ${SKU}, '${BATCH_EXP}', 10, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW()),
      (${ITEM_SPLIT}, ${ORD_SPLIT}, 1, ${SKU}, '${BATCH_OLD}', 9, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW()),
      (${ITEM_WAVE}, ${ORD_WAVE}, 1, ${SKU}, '${BATCH_OLD}', 2, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW()),
      (${ITEM_WAVE2}, ${ORD_WAVE2}, 1, ${SKU}, '${BATCH_EXP}', 3, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW())`);
  TOKEN = issueToken('admin', 'admin');
  TOK_OP = issueToken('operator1', 'op');
  TOK_MGR = issueToken('manager1', 'mgr');
  TOK_OWNER = issueToken('owner_a', 'owner');
}

// ==================== 验证步骤 ====================

async function mainRun() {
  console.log(`V6.0 e2e START run=${RUN}`);
  setup();

  await step('F-01 元数据与权限点（fail-closed 三族）', async () => {
    const meta = await api('GET', '/wms_inventory/v60/meta');
    eq(meta.warehouseScope, 'ALL', 'admin 仓库范围 ALL');
    eq(meta.currentUser, 'admin', 'meta 当前用户 admin');
    eq(meta.strategyDefs.length, 11, '策略目录 11 个编码覆盖 12 条排期条目');
    ok(meta.enums.allocationActions.includes('FIFO') && meta.enums.allocationActions.includes('FEFO'), 'meta 含 FIFO/FEFO 枚举');
    ok(meta.billingRules.some(r => String(r.id) === '601001'), 'meta 含 V6.0 阶梯计费规则 601001');
    ok(meta.owners.length > 0 && meta.warehouses.length > 0 && meta.skus.length > 0 && meta.carriers.length > 0, 'meta 含主数据');
    const metaOp = await apiAs(TOK_OP, 'GET', '/wms_inventory/v60/meta');
    eq(JSON.stringify(metaOp.warehouseScope), JSON.stringify(['1001']), 'operator1 仓库范围 [1001]');
    await apiAs(TOK_OP, 'POST', '/wms_inventory/v60/strategy/page', { pageNum: 1, pageSize: 5 }, 'operator1 使用 strategy 权限点');
    await apiAs(TOK_OP, 'POST', '/wms_inventory/v60/decision/page', { pageNum: 1, pageSize: 5 }, 'operator1 使用 decision 权限点');
    await apiAs(TOK_OP, 'POST', '/wms_inventory/v60/billing/tier/page', { pageNum: 1, pageSize: 5 }, 'operator1 使用 billing 权限点');
    await failStatus(TOK_OP, 'POST', '/wms_inventory/v60/unregistered', {}, 403, '未注册 V60 端点 fail-closed');
    await failStatus(TOK_OP, 'GET', '/wms_inventory/v60/strategy/allocate', null, 403, 'GET 未注册端点 fail-closed');
    const seed = await api('POST', '/wms_inventory/v60/strategy/page', { strategyCode: 'ALLOC_FIFO_FEFO' });
    eq(seed.total, 2, '分配策略种子 2 条规则行');
    eq(seed.records.filter(r => r.enabled === 1)[0].actionCode, 'FEFO', '默认启用 FEFO');
    const eff = await api('GET', '/wms_inventory/v60/strategy/effective?strategyCode=ALLOC_FIFO_FEFO');
    eq(eff.actionCode, 'FEFO', '当前生效 FEFO 与既有语义一致');
    const tiers = await api('POST', '/wms_inventory/v60/billing/tier/page', { ruleId: 601001 });
    eq(tiers.total, 3, '种子阶梯区间 3 档');
  });

  // ---------- 核心验收：同一脚本跑 FIFO 与 FEFO 双策略各一次 ----------
  for (const action of ['FIFO', 'FEFO']) {
    await step(`F-02 双策略 · ${action}（切换零 DDL + 候选排序 + 策略驱动分配）`, async () => {
      const orderNo = action === 'FIFO' ? OUT_FIFO_NO : OUT_FEFO_NO;
      const orderId = action === 'FIFO' ? ORD_FIFO : ORD_FEFO;
      const itemId = action === 'FIFO' ? ITEM_FIFO : ITEM_FEFO;
      const expectFirstBatch = action === 'FIFO' ? BATCH_OLD : BATCH_EXP;
      const expectFirstInv = action === 'FIFO' ? INV_OLD : INV_EXP;

      const schemaBefore = sqlOne(`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = '${DB_NAME}' AND TABLE_NAME = 'wms_strategy_rule'`);
      const swReq = rid(`switch-${action}`);
      const sw = await api('POST', '/wms_inventory/v60/strategy/switch', {
        requestId: swReq, strategyCode: 'ALLOC_FIFO_FEFO', actionCode: action,
      }, `切换 ${action}`);
      eq(sw.actionCode, action, `切换生效动作 ${action}`);
      eq(sw.affectedRules, 1, '仅更新 1 条规则行');
      const swReplay = await api('POST', '/wms_inventory/v60/strategy/switch', {
        requestId: swReq, strategyCode: 'ALLOC_FIFO_FEFO', actionCode: action,
      });
      eq(swReplay.replayed, true, '切换幂等重放');
      const eff = await api('GET', `/wms_inventory/v60/strategy/effective?strategyCode=ALLOC_FIFO_FEFO&warehouseId=${WH}&ownerId=${OWNER}`);
      eq(eff.actionCode, action, `生效规则动作 ${action}`);
      eq(eff.source, 'RULE', '命中规则行而非默认回退');
      eq(sqlOne(`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = '${DB_NAME}' AND TABLE_NAME = 'wms_strategy_rule'`),
        schemaBefore, `切换到 ${action} 零 DDL（列数未变）`);

      const cands = await api('POST', '/wms_inventory/v60/strategy/candidates', {
        warehouseId: WH, ownerId: OWNER, skuId: SKU,
      }, `查询 ${action} 候选顺序`);
      eq(cands.actionCode, action, `候选动作 ${action}`);
      eq(cands.total, 3, '3 条自有可用批次（寄售行在库存侧不出现）');
      eq(cands.candidates[0].batchNo, expectFirstBatch, `${action} 首候选批次 ${expectFirstBatch}`);
      eq(cands.candidates[1].batchNo, action === 'FIFO' ? BATCH_EXP : BATCH_OLD, `${action} 次候选批次`);
      eq(cands.candidates[2].batchNo, BATCH_NEW, `${action} 末候选批次`);

      const payload = {
        requestId: rid(`alloc-${action}`), warehouseId: WH, ownerId: OWNER, skuId: SKU,
        orderNo, orderId, itemId, qty: 4,
      };
      const alloc = await api('POST', '/wms_inventory/v60/strategy/allocate', payload, `${action} 策略分配`);
      eq(alloc.actionCode, action, `分配动作 ${action}`);
      eq(alloc.allocatedQty, 4, '分配 4 件');
      eq(alloc.slices.length, 1, '首批次即满足');
      eq(alloc.slices[0].batchNo, expectFirstBatch, `${action} 命中批次 ${expectFirstBatch}`);
      eq(num(`SELECT qty_allocated FROM wms_inventory WHERE id = ${expectFirstInv}`), 4, `${action} 命中行占用 4`);
      eq(num(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${orderNo}' AND qty_change = 0`), 1, '分配写 1 条流水');
      eq(num(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${orderNo}' AND qty_after - qty_before <> qty_change`), 0, '流水恒等式成立');
      eq(num(`SELECT COUNT(*) FROM wms_allocation WHERE order_id = ${orderId} AND allocated_qty = 4`), 1, '分配明细落库');
      eq(num(`SELECT COUNT(*) FROM wms_strategy_decision_log WHERE biz_type = 'ALLOCATE' AND biz_no = '${orderNo}' AND action_code = '${action}'`), 1, '决策留痕 1 条');
      const decId = alloc.decisionId;
      const snap = await api('GET', `/wms_inventory/v60/decision/detail?id=${decId}`);
      eq(snap.bizNo, orderNo, '决策快照可回溯业务单号');
      eq(snap.actionCode, action, '决策快照动作一致');
      ok(snap.reason && snap.reason.includes(action), '决策快照含理由');

      const replay = await api('POST', '/wms_inventory/v60/strategy/allocate', payload, `${action} 分配幂等重放`);
      eq(replay.replayed, true, `${action} 重放带 replayed=true`);
      eq(num(`SELECT COUNT(*) FROM wms_allocation WHERE order_id = ${orderId}`), 1, `${action} 幂等未重复分配`);
      eq(num(`SELECT COUNT(*) FROM wms_strategy_decision_log WHERE biz_type = 'ALLOCATE' AND biz_no = '${orderNo}'`), 1, '幂等未重复写决策日志');
    });
  }

  await step('F-03 拣货策略（FIFO/FEFO/NEAR_EXPIRY）与路径建议', async () => {
    for (const action of ['FIFO', 'FEFO', 'NEAR_EXPIRY']) {
      const r = await api('POST', '/wms_inventory/v60/pick/advise', {
        requestId: rid(`pick-${action}`), warehouseId: WH, ownerId: OWNER, skuId: SKU,
        orderNo: `${P}-PICK-${action}`, actionCode: action,
      }, `拣货建议 ${action}`);
      eq(r.pickAction, action, `拣货动作 ${action}`);
      eq(r.picks.length, 3, '候选 3 条');
      eq(r.picks[0].batchNo, action === 'FIFO' ? BATCH_OLD : BATCH_EXP, `${action} 首拣批次`);
      eq(r.status, 'SUGGESTED', '建议路径初始 SUGGESTED');
      ok(r.suggestedPath.includes('>'), '建议路径含库位序列');
      eq(num(`SELECT COUNT(*) FROM wms_pick_path_advice WHERE advice_no = '${r.adviceNo}' AND status = 'SUGGESTED'`), 1, '路径建议落库');
    }
    eq(num(`SELECT COUNT(*) FROM wms_strategy_decision_log WHERE biz_type IN ('PICK','PATH') AND biz_no LIKE '${P}-PICK-%'`), 6, '拣货与路径决策各留痕 3 条');
    const unavailable = await api('POST', '/wms_inventory/v60/strategy/candidates', {
      warehouseId: WH, ownerId: OWNER, skuId: SKU, actionCode: 'NEAR_EXPIRY',
    }, '近效期候选（显式动作）');
    eq(unavailable.actionCode, 'NEAR_EXPIRY', '显式 actionCode 覆盖生效规则');
  });

  await step('F-04 M4-11 人工覆盖路径并记原因', async () => {
    const adv = await api('POST', '/wms_inventory/v60/pick/advise', {
      requestId: rid('pick-override'), warehouseId: WH, ownerId: OWNER, skuId: SKU,
      orderNo: `${P}-PICK-OV`,
    });
    await fail('POST', '/wms_inventory/v60/pick/path/override', {
      requestId: rid('ov-no-reason'), adviceNo: adv.adviceNo, overridePath: 'X > Y',
    }, 40000, '覆盖不带原因被拒', '覆盖必须记原因');
    const ov = await api('POST', '/wms_inventory/v60/pick/path/override', {
      requestId: rid('ov-ok'), adviceNo: adv.adviceNo,
      overridePath: `${P}-A-02-01 > ${P}-A-01-01`, overrideReason: 'A-01 通道临时盘点封存',
    }, '人工覆盖并记原因');
    eq(ov.status, 'OVERRIDDEN', '覆盖后状态 OVERRIDDEN');
    eq(ov.overrideReason, 'A-01 通道临时盘点封存', '覆盖原因留存');
    eq(sqlOne(`SELECT override_reason FROM wms_pick_path_advice WHERE advice_no = '${adv.adviceNo}'`),
      'A-01 通道临时盘点封存', '覆盖原因落库');
    await fail('POST', '/wms_inventory/v60/pick/path/override', {
      requestId: rid('ov-again'), adviceNo: adv.adviceNo, overridePath: 'Z', overrideReason: '二次覆盖',
    }, 40001, '重复覆盖被条件 UPDATE 拒绝', '仅 SUGGESTED 状态允许覆盖');
    eq(num(`SELECT COUNT(*) FROM wms_strategy_decision_log WHERE biz_type = 'PATH' AND biz_no = '${P}-PICK-OV' AND action_code = 'OVERRIDE'`),
      1, '人工覆盖决策留痕');
  });

  await step('F-05 M10-3 波次策略与 M10-11 订单合并规则', async () => {
    const orderNos = [OUT_WAVE_NO, OUT_WAVE2_NO];
    const wave = await api('POST', '/wms_inventory/v60/wave/plan', {
      warehouseId: WH, orderNos, actionCode: 'BY_CARRIER',
    }, '按承运商组波');
    eq(wave.actionCode, 'BY_CARRIER', '波次动作 BY_CARRIER');
    eq(wave.waves.length, 1, '同承运商合并为 1 个波次');
    eq(wave.waves[0].orderCount, 2, '波次含 2 单');
    eq(wave.waves[0].truncated, false, '未超过 maxOrders');
    const waveByOrder = await api('POST', '/wms_inventory/v60/wave/plan', {
      warehouseId: WH, orderNos, actionCode: 'BY_ORDER',
    }, '按订单组波');
    eq(waveByOrder.waves.length, 2, 'BY_ORDER 每单 1 波');
    const waveByZone = await api('POST', '/wms_inventory/v60/wave/plan', {
      warehouseId: WH, orderNos, actionCode: 'BY_ZONE',
    }, '按库区组波');
    eq(waveByZone.actionCode, 'BY_ZONE', 'BY_ZONE 可用');
    ok(waveByZone.waves.length >= 1, 'BY_ZONE 至少 1 组');

    const merge = await api('POST', '/wms_inventory/v60/order/merge/plan', {
      warehouseId: WH, orderNos, actionCode: 'SAME_CARRIER',
    }, '订单合并（可配置）');
    eq(merge.actionCode, 'SAME_CARRIER', '合并动作 SAME_CARRIER');
    eq(merge.groups.length, 1, '同承运商合并 1 组');
    eq(merge.groups[0].orderCount, 2, '合并组含 2 单');
    const mergeSku = await api('POST', '/wms_inventory/v60/order/merge/plan', {
      warehouseId: WH, orderNos, actionCode: 'SAME_SKU',
    }, '按同 SKU 合并');
    eq(mergeSku.groups.length, 1, '同 SKU 合并 1 组');
    eq(num(`SELECT COUNT(*) FROM wms_strategy_decision_log WHERE biz_type IN ('WAVE','MERGE') AND strategy_code IN ('WAVE_STRATEGY','ORDER_MERGE')`), 5,
      '波次与合并共 5 条决策留痕（3 次组波 + 2 次合并）');
  });

  await step('F-06 M10-12 / M4-8 订单拆分与单据层落点', async () => {
    const splitReq = rid('split-avail');
    const available = await api('POST', '/wms_inventory/v60/order/split', {
      requestId: splitReq, sourceOrderNo: OUT_SPLIT_NO, splitMode: 'AVAILABLE',
    }, '按可用量拆单');
    eq(available.splitMode, 'AVAILABLE', '拆单口径 AVAILABLE');
    // F-02 已分别占用 OLD 4 件、EXP 4 件，故 FEFO 可用序列为 EXP 2 + OLD 6 + NEW 12
    eq(available.children.length, 3, '按扣除已占用后的可用量拆 3 子单（2 + 6 + 1）');
    eq(available.children.reduce((s, c) => s + Number(c.childQty), 0), 9, '子单数量合计 9');
    eq(available.children.map(c => Number(c.childQty)).join(','), '2,6,1', '各子单不超过对应批次可用量');
    const expectedTotal = num(`SELECT COUNT(*) FROM wms_order_split_record WHERE split_no = '${available.splitNo}'`);
    eq(expectedTotal, 3, '单据层记录 3 条');
    const replay = await api('POST', '/wms_inventory/v60/order/split', {
      requestId: splitReq, sourceOrderNo: OUT_SPLIT_NO, splitMode: 'AVAILABLE',
    });
    eq(replay.replayed, true, '拆单幂等重放');
    eq(num(`SELECT COUNT(*) FROM wms_order_split_record WHERE split_no = '${available.splitNo}'`), 3, '幂等未重复落子单');

    const byExpiry = await api('POST', '/wms_inventory/v60/order/split', {
      requestId: rid('split-exp'), sourceOrderNo: OUT_SPLIT_NO, splitMode: 'EXPIRY',
    }, '按效期拆单');
    eq(byExpiry.splitMode, 'EXPIRY', '拆单口径 EXPIRY');
    ok(byExpiry.children.length >= 2, '不同效期拆出多子单');
    includes(byExpiry.children[0].reason, '效期分组', '拆分理由含效期分组');

    const byCarrier = await api('POST', '/wms_inventory/v60/order/split', {
      requestId: rid('split-car'), sourceOrderNo: OUT_SPLIT_NO, splitMode: 'CARRIER',
    }, '按承运商拆单');
    eq(byCarrier.splitMode, 'CARRIER', '拆单口径 CARRIER');
    eq(byCarrier.children.length, 2, '按 2 个启用承运商拆单');
    eq(byCarrier.children.reduce((s, c) => s + Number(c.childQty), 0), 9, '承运商拆单数量合计 9');

    const page = await api('POST', '/wms_inventory/v60/order/split/page', { sourceOrderNo: OUT_SPLIT_NO });
    eq(page.total, available.children.length + byExpiry.children.length + 2, '拆单分页可查全量子单');
    eq(num(`SELECT COUNT(*) FROM wms_strategy_decision_log WHERE biz_type = 'SPLIT' AND biz_no = '${OUT_SPLIT_NO}'`), 3, '拆单决策留痕 3 条');
    eq(num(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${INV_OLD}`), 10, '拆单不动库存');
  });

  await step('F-07 M10-13 承运商选择规则', async () => {
    const low = await api('POST', '/wms_inventory/v60/carrier/select', {
      warehouseId: WH, ownerId: OWNER, qty: 150, actionCode: 'LOWEST_COST',
    }, '成本优先选承运商');
    eq(low.actionCode, 'LOWEST_COST', '动作 LOWEST_COST');
    ok(low.carrierCode && low.carrierName, '返回承运商编码与名称');
    eq(low.candidates.length, 3, 'V5.2 档案 3 家启用承运商');
    const fast = await api('POST', '/wms_inventory/v60/carrier/select', {
      warehouseId: WH, ownerId: OWNER, qty: 150, actionCode: 'FASTEST',
    }, '时效优先选承运商');
    eq(fast.serviceLevel, 'SAME_DAY', '时效优先命中 SAME_DAY');
    eq(num(`SELECT COUNT(*) FROM wms_strategy_decision_log WHERE biz_type = 'CARRIER'`), 2, '承运商决策留痕 2 条');
  });

  await step('F-08 M10-4 库位分配（ABC 分区与温层隔离）', async () => {
    const normal = await api('POST', '/wms_inventory/v60/location/assign', {
      warehouseId: WH, ownerId: OWNER, tempZone: 'NORMAL', abcZone: P,
    }, '分配 NORMAL 温层库位');
    eq(normal.tempZone, 'NORMAL', '温层 NORMAL');
    eq(normal.abcZone, P, 'ABC 分区按前缀匹配');
    ok(normal.locationCode.startsWith(P), '命中夹具库位');
    const chill = await api('POST', '/wms_inventory/v60/location/assign', {
      warehouseId: WH, ownerId: OWNER, tempZone: 'CHILL',
    }, '分配 CHILL 温层库位（默认 ABC 分区 A）');
    eq(chill.locationCode, `A-${P}-C-01-01`, '温层隔离命中冷藏库位');
    eq(chill.abcZone, 'A', '默认 ABC 分区来自规则 actionJson');
    await fail('POST', '/wms_inventory/v60/location/assign', {
      warehouseId: WH, ownerId: OWNER, tempZone: 'FROZEN',
    }, 40001, '无 FROZEN 温层库位直接拒绝', '温层隔离冲突');
    await fail('POST', '/wms_inventory/v60/location/assign', {
      warehouseId: WH, ownerId: OWNER, tempZone: 'CHILL', abcZone: P,
    }, 40001, '冷藏 + 普通 ABC 分区冲突拒绝', 'ABC 分区');
    eq(num(`SELECT COUNT(*) FROM wms_strategy_decision_log WHERE biz_type = 'LOCATION'`), 2, '库位决策留痕 2 条');
  });

  await step('F-09 M10-9 补货策略执行侧（生成任务，不自动执行）', async () => {
    const payload = {
      requestId: rid('repl'), warehouseId: WH, ownerId: OWNER, skuId: SKU,
      fromLocationId: LOC_NEW, toLocationId: LOC_OLD, currentQty: 2,
    };
    const r = await api('POST', '/wms_inventory/v60/replenish/plan', payload, '生成补货任务');
    eq(r.status, 'CREATED', '任务状态 CREATED');
    eq(r.autoExecute, false, '不自动执行');
    eq(r.planQty, 8, '阈值 10 - 当前 2 = 8');
    eq(sqlOne(`SELECT source FROM wms_replenish_task WHERE task_no = '${r.taskNo}'`), 'STRATEGY', '任务来源 STRATEGY');
    eq(num(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${INV_OLD}`), 10, '补货策略不动库存');
    const replay = await api('POST', '/wms_inventory/v60/replenish/plan', payload);
    eq(replay.replayed, true, '补货任务幂等重放');
    eq(num(`SELECT COUNT(*) FROM wms_replenish_task WHERE task_no = '${r.taskNo}'`), 1, '幂等未重复建任务');
    await fail('POST', '/wms_inventory/v60/replenish/plan', {
      requestId: rid('repl-no-need'), warehouseId: WH, ownerId: OWNER, skuId: SKU,
      fromLocationId: LOC_NEW, toLocationId: LOC_OLD, currentQty: 20,
    }, 40001, '库存高于阈值不生成补货任务', '无需生成补货任务');
  });

  await step('F-10 M10-15 任务优先级规则（仅给建议）', async () => {
    const urgent = await api('POST', '/wms_inventory/v60/priority/plan', {
      warehouseId: WH, orderNo: OUT_SPLIT_NO, amount: 120,
    }, '加急优先级计算');
    eq(urgent.suggestedPriority, 90, '达到阈值建议 90');
    eq(urgent.overrideManual, false, '不覆盖人工优先级');
    includes(urgent.reason, '加急阈值', '理由含阈值说明');
    const normal = await api('POST', '/wms_inventory/v60/priority/plan', {
      warehouseId: WH, orderNo: OUT_SPLIT_NO, amount: 10,
    }, '常规优先级计算');
    eq(normal.suggestedPriority, 10, '常规建议 10');
    const fifo = await api('POST', '/wms_inventory/v60/priority/plan', {
      warehouseId: WH, orderNo: OUT_SPLIT_NO, actionCode: 'FIFO_BY_CREATE', daysOld: 5,
    }, '按创建时间优先级');
    eq(fifo.suggestedPriority, 45, '滞留 5 天建议 45');
    eq(sqlOne(`SELECT priority FROM wms_outbound_order WHERE id = ${ORD_SPLIT}`), '0', '未改写原订单优先级');
    eq(num(`SELECT COUNT(*) FROM wms_strategy_decision_log WHERE biz_type = 'PRIORITY'`), 3, '优先级决策留痕 3 条');
  });

  await step('F-11 M16-6 阶梯计费（列转行、零 DDL）', async () => {
    const calc = await api('POST', '/wms_inventory/v60/billing/tier/calc', {
      ruleId: 601001, qty: 150, calcMode: 'TIERED_PROGRESSIVE',
    }, '累进阶梯试算');
    eq(calc.amount, '14.00', '100×0.10 + 50×0.08 = 14.00');
    eq(calc.segments.length, 2, '跨 2 个区间');
    const flat = await api('POST', '/wms_inventory/v60/billing/tier/calc', {
      ruleId: 601001, qty: 150, calcMode: 'TIERED_FLAT',
    }, '满量阶梯单价试算');
    eq(flat.amount, '12.00', '150×0.08 = 12.00');
    const big = await api('POST', '/wms_inventory/v60/billing/tier/calc', {
      ruleId: 601001, qty: 600, calcMode: 'TIERED_PROGRESSIVE',
    }, '三档累进试算');
    eq(big.amount, '48.00', '[0,100)×0.10 + [100,500)×0.08 + [500,+∞)×0.06 = 10+32+6 = 48.00');

    const colsBefore = sqlOne(`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = '${DB_NAME}' AND TABLE_NAME = 'wms_billing_tier'`);
    const save = await api('POST', '/wms_inventory/v60/billing/tier/save', {
      requestId: rid('tier-save'), ruleId: 699001, feeType: 'TIER_E2E',
      minQty: 0, maxQty: 100, unitPrice: 0.20, calcMode: 'TIERED_PROGRESSIVE', remark: `${P} 新增档位`,
    }, '新增阶梯区间（零 DDL）');
    ok(save.id, '新增档位返回 ID');
    eq(sqlOne(`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = '${DB_NAME}' AND TABLE_NAME = 'wms_billing_tier'`),
      colsBefore, '新增档位零 DDL');
    await fail('POST', '/wms_inventory/v60/billing/tier/save', {
      requestId: rid('tier-overlap'), ruleId: 699001, feeType: 'TIER_E2E',
      minQty: 50, maxQty: 200, unitPrice: 0.15,
    }, 40001, '区间重叠被拒绝', '区间重叠');
    const tierPage = await api('POST', '/wms_inventory/v60/billing/tier/page', { ruleId: 699001 });
    eq(tierPage.total, 1, '专用计费规则新增 1 档');
    eq(num(`SELECT COUNT(*) FROM wms_strategy_decision_log WHERE biz_type = 'BILLING'`), 4, '计费决策留痕 4 条（3 次试算 + 1 次新增档位）');
  });

  await step('F-12 策略配置增改启停与决策留痕只追加', async () => {
    const colsBefore = sqlOne(`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = '${DB_NAME}' AND TABLE_NAME = 'wms_strategy_rule'`);
    const saved = await api('POST', '/wms_inventory/v60/strategy/save', {
      requestId: rid('rule-save'), strategyCode: 'ORDER_MERGE',
      scopeWarehouseId: WH, scopeOwnerId: 0, ruleCode: `${P}-MERGE-WH`,
      ruleName: '示范仓专属合并规则', priority: 50, actionCode: 'SAME_ZONE',
      action: { maxOrders: 8 }, enabled: 1,
    }, '新增仓库级策略规则行');
    eq(saved.actionCode, 'SAME_ZONE', '新规则动作 SAME_ZONE');
    eq(sqlOne(`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = '${DB_NAME}' AND TABLE_NAME = 'wms_strategy_rule'`),
      colsBefore, '新增规则零 DDL');
    const eff = await api('GET', `/wms_inventory/v60/strategy/effective?strategyCode=ORDER_MERGE&warehouseId=${WH}`);
    eq(eff.ruleCode, `${P}-MERGE-WH`, '仓库级规则优先于全局规则');
    eq(eff.actionCode, 'SAME_ZONE', '生效动作 SAME_ZONE');
    const toggled = await api('POST', '/wms_inventory/v60/strategy/toggle', {
      requestId: rid('rule-toggle'), ruleId: saved.id, enabled: 0,
    }, '停用仓库级规则');
    eq(toggled.enabled, 0, '规则已停用');
    const effAfter = await api('GET', `/wms_inventory/v60/strategy/effective?strategyCode=ORDER_MERGE&warehouseId=${WH}`);
    eq(effAfter.ruleCode, 'MERGE-CARRIER', '停用后回退全局规则');
    await fail('POST', '/wms_inventory/v60/strategy/switch', {
      requestId: rid('bad-action'), strategyCode: 'ALLOC_FIFO_FEFO', actionCode: 'UNKNOWN',
    }, 40000, '非法动作编码被拒', 'actionCode 必须为');
    const decBefore = num(`SELECT COUNT(*) FROM wms_strategy_decision_log`);
    const decPage = await api('POST', '/wms_inventory/v60/decision/page', { pageNum: 1, pageSize: 200 });
    eq(decPage.total, decBefore, '决策留痕分页全量可读（只追加）');
    eq(num(`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = '${DB_NAME}' AND TABLE_NAME = 'wms_strategy_decision_log' AND COLUMN_NAME = 'deleted'`),
      0, '决策日志表无 deleted 列（只追加）');
    // 恢复默认 FEFO，避免影响后续批次
    await api('POST', '/wms_inventory/v60/strategy/switch', {
      requestId: rid('restore-fefo'), strategyCode: 'ALLOC_FIFO_FEFO', actionCode: 'FEFO',
    }, '恢复默认 FEFO');
  });

  await step('F-13 越权与守卫', async () => {
    await failAs(TOK_OWNER, 'POST', '/wms_inventory/v60/strategy/allocate', {
      requestId: rid('owner-deny'), warehouseId: WH, ownerId: OWNER, skuId: SKU,
      orderNo: `${P}-DENY`, qty: 1,
    }, 40001, 'owner_a 无货主 1001 权限写分配被拒', '无权访问该货主');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v60/strategy/allocate', {
      requestId: rid('wh-deny'), warehouseId: 4101, ownerId: OWNER, skuId: SKU,
      orderNo: `${P}-DENY2`, qty: 1,
    }, 40001, 'operator1 写越权仓库 4101 被拒', '无权操作该仓库');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v60/strategy/candidates', {
      warehouseId: 4102, ownerId: OWNER, skuId: SKU,
    }, 403, 'operator1 查越权仓库 4102 被拒', '无权访问该仓库');
    await fail('POST', '/wms_inventory/v60/strategy/allocate', {
      requestId: rid('qty-bad'), warehouseId: WH, ownerId: OWNER, skuId: SKU,
      orderNo: `${P}-BADQTY`, qty: 0,
    }, 40000, '非正数数量被拒', 'qty(>0)');
    await fail('POST', '/wms_inventory/v60/strategy/allocate', {
      requestId: rid('qty-over'), warehouseId: WH, ownerId: OWNER, skuId: SKU,
      orderNo: `${P}-OVER`, qty: 999,
    }, 40001, '可用量不足被拒', '可用量不足');
  });

  await step('F-14 收尾清理复核', async () => {
    cleanup();
    const counts = [
      ['wms_strategy_decision_log', `SELECT COUNT(*) FROM wms_strategy_decision_log WHERE request_id LIKE '${P}-%' OR biz_no LIKE '${P}-%'`],
      ['wms_order_split_record', `SELECT COUNT(*) FROM wms_order_split_record WHERE split_no LIKE '${P}-%'`],
      ['wms_pick_path_advice', `SELECT COUNT(*) FROM wms_pick_path_advice WHERE advice_no LIKE '${P}-%'`],
      ['wms_replenish_task', `SELECT COUNT(*) FROM wms_replenish_task WHERE task_no LIKE '${P}-%'`],
      ['wms_billing_tier', `SELECT COUNT(*) FROM wms_billing_tier WHERE remark LIKE '${P}-%' OR rule_id = 699001`],
      ['wms_billing_rule', `SELECT COUNT(*) FROM wms_billing_rule WHERE id = 699001 AND fee_type = 'TIER_E2E'`],
      ['wms_strategy_rule', `SELECT COUNT(*) FROM wms_strategy_rule WHERE rule_code LIKE '${P}-%'`],
      ['wms_outbound_order', `SELECT COUNT(*) FROM wms_outbound_order WHERE order_no LIKE '${P}-%'`],
      ['wms_outbound_order_item', `SELECT COUNT(*) FROM wms_outbound_order_item WHERE order_id IN (${ORD_IDS.join(',')})`],
      ['wms_inventory', `SELECT COUNT(*) FROM wms_inventory WHERE batch_no LIKE '${P}%' OR id IN (${INV_IDS.join(',')})`],
      ['wms_inventory_txn', `SELECT COUNT(*) FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR ref_order_no LIKE '${P}-%'`],
      ['wms_allocation', `SELECT COUNT(*) FROM wms_allocation WHERE order_id IN (${ORD_IDS.join(',')})`],
      ['wms_location', `SELECT COUNT(*) FROM wms_location WHERE id IN (${LOC_IDS.join(',')})`],
      ['wms_sku', `SELECT COUNT(*) FROM wms_sku WHERE id = ${SKU} AND sku_code = 'V60-E2E-SKU'`],
      ['wms_warehouse.wms_request_log', `SELECT COUNT(*) FROM wms_warehouse.wms_request_log WHERE request_id LIKE '${P}-%'`],
      ['wms_inventory.wms_request_log', `SELECT COUNT(*) FROM wms_inventory.wms_request_log WHERE request_id LIKE '${P}-%'`],
      ['sys_session', `SELECT COUNT(*) FROM sys_session WHERE token LIKE 'v60-${RUN}-%'`],
    ];
    for (const [name, query] of counts) {
      eq(sql(query).trim(), '0', `清理后 ${name} 归零`);
    }
    eq(sqlOne(`SELECT action_code FROM wms_strategy_rule WHERE strategy_code = 'ALLOC_FIFO_FEFO' AND rule_code = 'DEFAULT-FEFO'`),
      'FEFO', '默认 FEFO 规则行已恢复');
  });

  console.log(`\nV6.0 结果：${checks}/${checks} 断言通过`);
}

mainRun().catch((e) => {
  console.error(`\nV6.0 失败：${e.message}`);
  try { cleanup(); } catch { /* ignore */ }
  process.exit(1);
});
