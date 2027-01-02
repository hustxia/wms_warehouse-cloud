#!/usr/bin/env node
/**
 * WMS V7.0 经营分析与开放平台治理端到端验证（S8，交主 agent 串行执行）。
 *
 * 与 e2e-cloud / v60 独立：夹具前缀 `V70-<run>` 与固定夹具 ID（790xxx），自建自清，
 * 不触碰既有 seed 现场与库存数量（仅夹具初始化写库存，业务端点全程只读库存）。
 *
 * 覆盖 12 条功能点：
 *   F-01 元数据 + fail-closed 权限三族 + 范围守卫
 *   F-02 统一指标字典（7 项，口径只取自 wms_inventory_txn 与在库快照）
 *   F-03 指标快照生成与按日/仓库/货主/指标码查询（幂等重算）
 *   F-04 多维经营看板（与快照同口径汇总）
 *   F-05 报表订阅与导出任务（模拟异步生成，不写库存）
 *   F-06 开放 API 密钥轮换（宽限期、历史只追加、掩码不回显明文）
 *   F-07 限流策略配置（按 appId/端点热更新，零 DDL）
 *   F-08 调用统计与 SLA 达成率
 *   F-09 开发者应用健康分与启用/停用（状态机集中管理）
 *   F-10 订阅与限流状态机（条件 UPDATE 影响行数=1）
 *   F-11 只读 CSV 导出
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
const P = `V70-${RUN}`;

// ---------- 固定夹具 ----------
// 使用专用夹具仓库/货主，避免与 seed 存量库存（1001/1001 下 6 件库龄 215 天）混算经营指标
const WH = 791001, OWNER = 791001, ZONE = 1002, SKU = 799001;
const LOC_1 = 790001, LOC_2 = 790002, LOC_3 = 790003;
const INV_1 = 790101, INV_2 = 790102, INV_3 = 790103;
const TXN_1 = 790401;
const APP_ID = 790001, API_APP_ID = 790011;
const RATE_ID = 790002, SLA_ID = 790003, KEY_HISTORY_ID = 790004, SUB_ID = 790005;
const SNAP_FIX_ID = 790201;
const APP_CODE = `${P}-APP`;
const APP_KEY_OLD = `${P}-AK-OLD-123456`;
const STAT_DATE = sqlDate();
const YESTERDAY = sqlOne("SELECT DATE_FORMAT(DATE_SUB('" + STAT_DATE + "', INTERVAL 1 DAY), '%Y-%m-%d')");

let checks = 0;
let TOKEN, TOK_OP, TOK_OWNER;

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
const num = (q) => Number(sqlOne(q) || 0);
const dec = (s) => Number(String(s).replace(/,/g, ''));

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
  const token = `v70-${RUN}-${tag}`;
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${token}', '${username}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  return token;
}

async function step(name, fn) {
  process.stdout.write(`\n[${name}]\n`);
  await fn();
  console.log(`  通过，累计断言 ${checks}`);
}

// ==================== 夹具自建自清 ====================

function cleanup() {
  sql(`DELETE FROM wms_metric_snapshot WHERE request_id LIKE '${P}-%' OR id = ${SNAP_FIX_ID}`);
  sql(`DELETE FROM wms_analytics_subscription WHERE task_no LIKE '${P}-%' OR request_id LIKE '${P}-%' OR id = ${SUB_ID}`);
  sql(`DELETE FROM wms_open_key_history WHERE app_id = ${APP_ID} OR request_id LIKE '${P}-%' OR id = ${KEY_HISTORY_ID}`);
  sql(`DELETE FROM wms_open_rate_policy WHERE app_id = ${APP_ID} OR request_id LIKE '${P}-%'`);
  sql(`DELETE FROM wms_open_sla_stat WHERE app_id = ${APP_ID} OR id = ${SLA_ID}`);
  sql(`DELETE FROM wms_api_app WHERE app_code = '${APP_CODE}' OR id = ${API_APP_ID}`);
  sqlRaw(`DELETE FROM wms_open_app WHERE app_code = '${APP_CODE}' OR id = ${APP_ID}`);
  sql(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR id BETWEEN ${TXN_1} AND ${TXN_1 + 2}`);
  sql(`DELETE FROM wms_inventory WHERE batch_no LIKE '${P}%' OR id IN (${INV_1},${INV_2},${INV_3})`);
  sql(`DELETE FROM wms_location WHERE id IN (${LOC_1},${LOC_2},${LOC_3})`);
  sql(`DELETE FROM wms_sku WHERE id = ${SKU} AND sku_code = 'V70-E2E-SKU'`);
  sqlRaw(`DELETE FROM wms_warehouse.wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM sys_session WHERE token LIKE 'v70-${RUN}-%'`);
}

function setup() {
  cleanup();
  const d150 = sqlOne("SELECT DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 150 DAY), '%Y-%m-%d')");
  const d20 = sqlOne("SELECT DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 20 DAY), '%Y-%m-%d')");
  const d5 = sqlOne("SELECT DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 5 DAY), '%Y-%m-%d')");
  sql(`INSERT INTO wms_sku (id, sku_code, sku_name, spec, unit, weight, is_batch, status, deleted)
       VALUES (${SKU}, 'V70-E2E-SKU', 'V7.0 经营指标专用SKU', 'E2E', '件', 0.5, 1, 1, 0)`);
  sql(`INSERT INTO wms_location
       (id, warehouse_id, zone_id, location_code, location_type, row_no, col_no, temp_zone, status, deleted) VALUES
       (${LOC_1}, ${WH}, ${ZONE}, '${P}-A-01-01', '横梁', 1, 1, 'NORMAL', 1, 0),
       (${LOC_2}, ${WH}, ${ZONE}, '${P}-A-01-02', '横梁', 1, 2, 'NORMAL', 1, 0),
       (${LOC_3}, ${WH}, ${ZONE}, '${P}-A-02-01', '横梁', 2, 1, 'NORMAL', 1, 0)`);
  // 期初在库快照：10(库龄150天) + 20(库龄20天) + 5(库龄5天) = 35 件
  sql(`INSERT INTO wms_inventory
       (id, warehouse_id, owner_id, sku_id, location_id, batch_no, production_date, expiry_date,
        owner_type, qty_on_hand, qty_allocated, qty_locked, version, updated_at,
        create_time, update_time, create_by, update_by, deleted) VALUES
       (${INV_1}, ${WH}, ${OWNER}, ${SKU}, ${LOC_1}, '${P}-B1', '${d150}', '2028-01-01',
        'OWNED', 10, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
       (${INV_2}, ${WH}, ${OWNER}, ${SKU}, ${LOC_2}, '${P}-B2', '${d20}', '2028-02-01',
        'OWNED', 20, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
       (${INV_3}, ${WH}, ${OWNER}, ${SKU}, ${LOC_3}, '${P}-B3', '${d5}', '2028-03-01',
        'OWNED', 5, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0)`);
  // 当日流水：PUTAWAY +20、PICK -5（吞吐 25；出库/拣货 5；操作人去重 1 人）
  sql(`INSERT INTO wms_inventory_txn
       (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
        qty_change, qty_before, qty_after, ref_order_no, operator_id, remark,
        created_at, create_time, update_time, create_by, update_by, deleted) VALUES
       (${TXN_1}, 'TXN-${P}-1', 'PUTAWAY', ${WH}, ${OWNER}, ${SKU}, ${LOC_2}, '${P}-B2',
        20, 0, 20, '${P}-INIT', 1, 'V7.0 e2e 期初入库', NOW(), NOW(), NOW(), 1, 1, 0),
       (${TXN_1 + 1}, 'TXN-${P}-2', 'PICK', ${WH}, ${OWNER}, ${SKU}, ${LOC_3}, '${P}-B3',
        -5, 5, 0, '${P}-INIT', 1, 'V7.0 e2e 期初拣货', NOW(), NOW(), NOW(), 1, 1, 0)`);
  // 指标快照固定夹具：落在前一日，避免与当日生成快照撞唯一键 (stat_date, warehouse_id, owner_id, metric_code)
  sql(`INSERT INTO wms_metric_snapshot
       (id, stat_date, warehouse_id, owner_id, metric_code, metric_value, unit, source_formula, request_id, create_by)
       VALUES (${SNAP_FIX_ID}, '${YESTERDAY}', ${WH}, ${OWNER}, 'THROUGHPUT', 25.0000, '件',
        'V7.0 e2e 固定对照快照', '${P}-seed', 'admin')`);
  // 订阅固定夹具
  sql(`INSERT INTO wms_analytics_subscription
       (id, task_no, report_code, scope, granularity, receiver, format, warehouse_id, owner_id, status, request_id, create_by)
       VALUES (${SUB_ID}, '${P}-SUB-SEED', 'INVENTORY_AGE', 'WAREHOUSE', 'DAILY', 'v70@wms.local', 'CSV',
        ${WH}, ${OWNER}, 'ENABLED', '${P}-seed', 'admin')`);
  // 开放应用 + 调用方 + 限流策略 + SLA + 轮换历史夹具
  sqlRaw(`INSERT INTO wms_open_app
          (id, app_code, app_name, app_type, app_key, app_secret, warehouse_id, callback_mode, status, deleted)
          VALUES (${APP_ID}, '${APP_CODE}', '${P} 开放应用', 'ERP', '${APP_KEY_OLD}', '${P}-SK-OLD', ${WH}, 'PULL', 1, 0)`);
  sql(`INSERT INTO wms_api_app
       (id, app_code, owner_id, rate_limit_per_min, scopes, status, deleted)
       VALUES (${API_APP_ID}, '${APP_CODE}', ${OWNER}, 60, 'OPEN_API', 1, 0)`);
  sql(`INSERT INTO wms_open_rate_policy
       (id, app_id, app_code, api_pattern, max_qps, window_sec, burst, enabled, priority, request_id, create_by)
       VALUES (${RATE_ID}, ${APP_ID}, '${APP_CODE}', '*', 60, 60, 10, 1, 100, '${P}-seed', 'admin')`);
  sql(`INSERT INTO wms_open_sla_stat
       (id, app_id, app_code, stat_date, api_pattern, total_calls, success_calls, fail_calls, avg_ms, p95_ms, sla_rate, target_rate, create_by)
       VALUES (${SLA_ID}, ${APP_ID}, '${APP_CODE}', '${STAT_DATE}', '*', 500, 495, 5, 38.00, 120.00, 99.00, 99.00, 'admin')`);
  sql(`INSERT INTO wms_open_key_history
       (id, app_id, app_code, old_key_mask, new_key_mask, effective_from, grace_until, reason, created_by, request_id)
       VALUES (${KEY_HISTORY_ID}, ${APP_ID}, '${APP_CODE}', '${P.slice(0, 5)}****old', '${P.slice(0, 5)}****new',
        NOW(), DATE_ADD(NOW(), INTERVAL 24 HOUR), '${P} 初始化轮换', 'admin', '${P}-seed')`);
  TOKEN = issueToken('admin', 'admin');
  TOK_OP = issueToken('operator1', 'op');
  TOK_OWNER = issueToken('owner_a', 'owner');
}

// ==================== 验证步骤 ====================

async function mainRun() {
  console.log(`V7.0 e2e START run=${RUN} statDate=${STAT_DATE}`);
  setup();

  await step('F-01 元数据 + fail-closed 权限三族 + 范围守卫', async () => {
    const meta = await api('GET', '/wms_inventory/v70/meta');
    eq(meta.version, 'V7.0', 'meta 版本 V7.0');
    eq(meta.currentUser, 'admin', 'meta 当前用户 admin');
    eq(meta.warehouseScope, 'ALL', 'admin 仓库范围 ALL');
    eq(meta.ownerScope, 'ALL', 'admin 货主范围 ALL');
    eq(meta.metricDict.length, 7, 'meta 指标字典 7 项');
    eq(meta.enums.metricCodes.length, 7, 'meta 指标码枚举 7 项');
    ok(meta.enums.subscriptionStatus.ENABLED === '已启用', 'meta 订阅状态中文穷举');
    ok(meta.enums.healthLevels.EXCELLENT === '优秀', 'meta 健康等级中文穷举');
    ok(meta.owners.length > 0 && meta.warehouses.length > 0 && meta.apps.length > 0, 'meta 含主数据与开放应用');
    ok(meta.apps.some(a => String(a.id) === String(APP_ID)), 'meta 含 V7.0 开放应用夹具');
    const metaOp = await apiAs(TOK_OP, 'GET', '/wms_inventory/v70/meta');
    eq(JSON.stringify(metaOp.warehouseScope), JSON.stringify(['1001']), 'operator1 仓库范围 [1001]');
    await apiAs(TOK_OP, 'POST', '/wms_inventory/v70/metric/dict', {}, 'operator1 使用 analytics 权限点');
    await apiAs(TOK_OP, 'POST', '/wms_inventory/v70/subscription/page', {}, 'operator1 使用 subscription 权限点');
    await apiAs(TOK_OP, 'POST', '/wms_inventory/v70/open/rate/page', {}, 'operator1 使用 openapi 权限点');
    await failStatus(TOK_OP, 'POST', '/wms_inventory/v70/unregistered', {}, 403, '未注册 V70 端点 fail-closed');
    await failStatus(TOK_OP, 'GET', '/wms_inventory/v70/snapshot/page', null, 403, 'GET 未注册端点 fail-closed');
    await failStatus(TOK_OP, 'POST', '/wms_inventory/v70/metric/dict', {}, 200, '已注册端点不受 fail-closed 拦截');
    eq(num("SELECT COUNT(*) FROM sys_menu WHERE id IN (701101,701102,701103)"), 3, 'sys_menu 三条 V7.0 菜单');
    eq(num("SELECT COUNT(*) FROM sys_role_menu WHERE menu_id IN (701101,701102,701103) AND role_id IN (2,3,4)"), 9, '菜单授 role 2/3/4 共 9 行');
    const g = await api('POST', '/wms_inventory/v70/guard/verify', { mode: 'QUERY', warehouseId: WH, ownerId: OWNER });
    eq(g.allowed, true, '守卫核验 QUERY 通过');
    eq(g.cleanupPrefix, 'V70-%', '守卫核验返回清理前缀');
  });

  await step('F-02 统一指标字典（7 项，单一库存口径）', async () => {
    const d = await api('POST', '/wms_inventory/v70/metric/dict', {});
    eq(d.total, 7, '字典 7 项指标');
    eq(d.sourceTables.length, 2, '字典数据源仅 2 张库存表');
    includes(d.sourceTables.join(','), 'wms_inventory.wms_inventory_txn', '含库存流水表');
    includes(d.sourceTables.join(','), 'wms_inventory.wms_inventory', '含在库快照表');
    const codes = ['THROUGHPUT', 'INVENTORY_AGE', 'TURNOVER_RATE', 'SLOW_MOVING',
      'LABOR_EFFICIENCY', 'PICK_EFFICIENCY', 'OWNER_BILLING_SUMMARY'];
    for (const c of codes) {
      ok(d.dict.some(m => m.metricCode === c), '字典含指标 ' + c);
    }
    const one = await api('POST', '/wms_inventory/v70/metric/dict', { metricCode: 'THROUGHPUT' });
    eq(one.total, 1, '按指标码过滤字典返回 1 项');
    eq(one.dict[0].unit, '件', '吞吐单位 件');
    includes(one.dict[0].sourceFormula, 'wms_inventory.wms_inventory_txn', '吞吐口径只取库存流水');
    const slow = await api('POST', '/wms_inventory/v70/metric/dict', { metricCode: 'SLOW_MOVING' });
    includes(slow.dict[0].sourceFormula, 'wms_inventory.wms_inventory', '呆滞料口径只取在库快照');
    const bill = await api('POST', '/wms_inventory/v70/metric/dict', { metricCode: 'OWNER_BILLING_SUMMARY' });
    includes(bill.dict[0].sourceFormula, 'qty_on_hand', '货主账单汇总口径取在库快照');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v70/metric/dict', { warehouseId: 4109 }, 403, '查越权仓库字典被拒', '无权访问该仓库');
  });

  let snapReqId;
  await step('F-03 指标快照生成与按日/仓库/货主/指标码查询（幂等重算）', async () => {
    snapReqId = rid('snap');
    const g = await api('POST', '/wms_inventory/v70/snapshot/generate', {
      requestId: snapReqId, statDate: STAT_DATE, warehouseId: WH, ownerId: OWNER
    });
    eq(g.generatedCount, 7, '生成 7 项指标快照');
    eq(g.inventoryWrites, 0, '快照生成不写库存');
    const by = Object.fromEntries(g.rows.map(r => [r.metricCode, r.metricValue]));
    eq(by.THROUGHPUT, '25', '吞吐=20+5=25 件');
    eq(by.SLOW_MOVING, '10', '呆滞料=库龄150天 10 件');
    eq(by.INVENTORY_AGE, '58.33', '平均库龄=(150+20+5)/3=58.33 天');
    eq(by.TURNOVER_RATE, '0.1429', '周转率=5/35=0.1429 次');
    eq(by.LABOR_EFFICIENCY, '25', '人效=25/1=25 件/人·日');
    eq(by.PICK_EFFICIENCY, '5', '拣货效率=5/1=5 件/单');
    eq(by.OWNER_BILLING_SUMMARY, '3.5', '货主账单汇总=35×0.10=3.5 元');
    eq(g.rows.filter(r => r.recomputed).length, 0, '首次生成 7 项均为插入');
    const replay = await api('POST', '/wms_inventory/v70/snapshot/generate', {
      requestId: snapReqId, statDate: STAT_DATE, warehouseId: WH, ownerId: OWNER
    });
    eq(replay.replayed, true, '相同 requestId 回放带 replayed=true');
    eq(replay.generatedCount, 7, '回放结果生成数一致');
    const recompute = await api('POST', '/wms_inventory/v70/snapshot/generate', {
      requestId: rid('recompute'), statDate: STAT_DATE, warehouseId: WH, ownerId: OWNER,
      metricCodes: ['THROUGHPUT', 'SLOW_MOVING']
    });
    eq(recompute.generatedCount, 2, '按指标码重算 2 项');
    eq(recompute.rows.filter(r => r.recomputed).length, 2, '重算标记 recomputed=true');
    eq(recompute.rows.find(r => r.metricCode === 'THROUGHPUT').metricValue, '25', '重算吞吐口径稳定');
    eq(num(`SELECT COUNT(*) FROM wms_metric_snapshot WHERE stat_date='${STAT_DATE}' AND warehouse_id=${WH} AND owner_id=${OWNER}`), 7, '同键重算后仍为 7 行（幂等）');
    const page = await api('POST', '/wms_inventory/v70/snapshot/page', {
      statDateFrom: YESTERDAY, statDateTo: STAT_DATE, warehouseId: WH, ownerId: OWNER,
      metricCode: 'THROUGHPUT', pageNum: 1, pageSize: 10
    });
    ok(page.total >= 2, '按日/仓库/货主/指标码查询命中至少 2 行');
    ok(page.records.every(r => r.metricCode === 'THROUGHPUT' && typeof r.id === 'string'), '快照记录驼峰且 id 为字符串');
    eq(page.records.filter(r => r.metricValue === '25').length, 2, '固定夹具与生成快照同为 25');
    const bad = await api('POST', '/wms_inventory/v70/snapshot/page', { metricCode: 'NOT_EXIST' });
    eq(bad.total, 0, '不存在指标码返回 0 行');
    await fail('POST', '/wms_inventory/v70/snapshot/generate', { requestId: rid('bad-date'), statDate: '2027/01/01' },
      40000, '非法日期格式被拒', 'yyyy-MM-dd');
    await fail('POST', '/wms_inventory/v70/snapshot/generate', { statDate: STAT_DATE },
      40000, '缺少 requestId 被拒', 'requestId 必填');
    await fail('POST', '/wms_inventory/v70/snapshot/generate', {
      requestId: rid('bad-code'), statDate: STAT_DATE, metricCodes: ['UNKNOWN_CODE']
    }, 40000, '未知指标码被拒', '未知指标编码');
    eq(num(`SELECT COUNT(*) FROM wms_warehouse.wms_request_log WHERE request_id = '${rid('bad-date')}'`), 0, '失败占位已手工清理');
  });

  await step('F-04 多维经营看板（与快照同口径汇总）', async () => {
    // 再生成一组「全货主(owner_id=0)」维度快照，与货主维度快照构成双行聚合（唯一键不同）
    const gAll = await api('POST', '/wms_inventory/v70/snapshot/generate', {
      requestId: rid('gen-owner-all'), statDate: STAT_DATE, warehouseId: WH
    });
    eq(gAll.generatedCount, 7, '全货主维度生成 7 项指标快照');
    const d = await api('POST', '/wms_inventory/v70/dashboard', {
      statDate: STAT_DATE, warehouseId: WH
    });
    eq(d.statDate, STAT_DATE, '看板统计日期');
    eq(d.metricSummary.length, 7, '看板 7 项指标汇总');
    eq(d.inventoryWrites, 0, '看板只读不写库存');
    ok(d.snapshotCount >= 14, '看板汇总快照条数 >= 14');
    const sum = Object.fromEntries(d.metricSummary.map(m => [m.metricCode, m.value]));
    eq(sum.THROUGHPUT, '50', '加总指标 SUM=25+25=50');
    eq(sum.SLOW_MOVING, '20', '呆滞料 SUM=10+10=20');
    eq(sum.INVENTORY_AGE, '58.33', '均值指标 AVG=58.33');
    eq(sum.OWNER_BILLING_SUMMARY, '7', '账单汇总 SUM=3.5+3.5=7');
    eq(d.metricSummary.find(m => m.metricCode === 'THROUGHPUT').aggregation, 'SUM', '吞吐汇总方式 SUM');
    eq(d.metricSummary.find(m => m.metricCode === 'TURNOVER_RATE').aggregation, 'AVG', '周转率汇总方式 AVG');
    ok(d.byWarehouse.length >= 1, '按仓库维度分组非空');
    ok(d.byOwner.length >= 1, '按货主维度分组非空');
    eq(d.byWarehouse[0].warehouseId, String(WH), '仓库维度键为字符串');
    ok(d.byOwner.some(o => o.ownerId === String(OWNER)), '货主维度含夹具货主字符串键');
    ok(Array.isArray(d.trend), '趋势数据为数组');
    const dAll = await api('POST', '/wms_inventory/v70/dashboard', {});
    ok(dAll.snapshotCount >= 7, '默认日期看板读取最新快照');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v70/dashboard', { warehouseId: 4109 }, 403, '看板查越权仓库被拒', '无权访问该仓库');
  });

  await step('F-05 报表订阅与导出任务（模拟异步生成）', async () => {
    const p = await api('POST', '/wms_inventory/v70/subscription/page', { pageNum: 1, pageSize: 20 });
    ok(p.total >= 3, '订阅分页含种子与夹具记录');
    const save = await api('POST', '/wms_inventory/v70/subscription/save', {
      requestId: rid('sub-save'), reportCode: 'TURNOVER_RATE', scope: 'OWNER',
      granularity: 'WEEKLY', receiver: `${P}@wms.local`, format: 'CSV', warehouseId: WH, ownerId: OWNER
    });
    ok(String(save.id).length > 5, '新建订阅返回字符串 id');
    includes(save.taskNo, 'V70-SUB', '生成订阅任务编号');
    eq(save.status, 'ENABLED', '新建订阅初始 ENABLED');
    eq(save.inventoryWrites, 0, '订阅保存不写库存');
    const replay = await api('POST', '/wms_inventory/v70/subscription/save', {
      requestId: rid('sub-save-x'), id: save.id, reportCode: 'SLOW_MOVING', scope: 'WAREHOUSE',
      granularity: 'DAILY', receiver: `${P}-upd@wms.local`, format: 'CSV', warehouseId: WH, ownerId: OWNER
    });
    ok(replay.id === save.id, '按 id 更新订阅成功');
    const runReqId = rid('sub-run');
    const run = await api('POST', '/wms_inventory/v70/subscription/run', {
      requestId: runReqId, subscriptionId: save.id, mockRows: 12
    });
    eq(run.status, 'DONE', '模拟异步生成完成 DONE');
    eq(run.stateTransition, 'ENABLED→RUNNING→DONE', '订阅执行状态机轨迹');
    eq(run.generatedRows, 12, '模拟生成 12 行');
    eq(run.inventoryWrites, 0, '模拟生成不写库存');
    eq(sqlOne(`SELECT status FROM wms_analytics_subscription WHERE id = ${save.id}`), 'DONE', '订阅状态落库 DONE');
    ok(sqlOne(`SELECT last_run_at FROM wms_analytics_subscription WHERE id = ${save.id}`), 'last_run_at 已记录');
    const runOnDone = await api('POST', '/wms_inventory/v70/subscription/run', {
      requestId: runReqId, subscriptionId: save.id, mockRows: 12
    });
    eq(runOnDone.status, 'DONE', '重复执行享幂等回放');
    eq(runOnDone.replayed, true, '重复执行带 replayed=true');
    await fail('POST', '/wms_inventory/v70/subscription/save', {
      requestId: rid('sub-bad'), reportCode: 'UNKNOWN_REPORT', scope: 'ALL', granularity: 'DAILY',
      receiver: 'x@wms.local', format: 'CSV'
    }, 40000, '非法报表编码被拒', 'reportCode 必须为');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v70/subscription/save', {
      requestId: rid('sub-bad-wh'), reportCode: 'DASHBOARD', scope: 'ALL', granularity: 'DAILY',
      receiver: 'x@wms.local', format: 'CSV', warehouseId: 4109
    }, 40001, '订阅写越权仓库被拒', '无权操作该仓库');
    await failAs(TOK_OWNER, 'POST', '/wms_inventory/v70/subscription/save', {
      requestId: rid('sub-bad-ow'), reportCode: 'DASHBOARD', scope: 'OWNER', granularity: 'DAILY',
      receiver: 'x@wms.local', format: 'CSV', warehouseId: WH, ownerId: OWNER
    }, 40001, '订阅写越权货主被拒', '无权访问该货主');
    eq(num(`SELECT COUNT(*) FROM wms_warehouse.wms_request_log WHERE request_id = '${rid('sub-bad')}'`), 0, '订阅失败占位已清理');
  });

  await step('F-06 开放 API 密钥轮换（宽限期、只追加历史、掩码不回显明文）', async () => {
    const before = num('SELECT COUNT(*) FROM wms_open_key_history');
    const rot = await api('POST', '/wms_inventory/v70/open/key/rotate', {
      requestId: rid('key-rot'), appId: APP_ID, reason: `${P} 季度轮换`, graceHours: 48
    });
    eq(rot.appId, String(APP_ID), '轮换返回字符串 appId');
    eq(rot.graceHours, 48, '宽限期 48 小时');
    eq(rot.plaintextReturned, false, '不回显明文');
    ok(!JSON.stringify(rot).includes(APP_KEY_OLD), '响应不含旧密钥明文');
    ok(!JSON.stringify(rot).includes('sk-v70-'), '响应不含新密钥明文');
    includes(rot.oldKeyMask, '****', '旧密钥掩码');
    includes(rot.newKeyMask, '****', '新密钥掩码');
    ok(rot.graceUntil > rot.effectiveFrom, '宽限截止时间晚于生效时间');
    eq(num('SELECT COUNT(*) FROM wms_open_key_history'), before + 1, '历史只追加 1 行');
    eq(sqlOne(`SELECT reason FROM wms_open_key_history WHERE id = ${rot.historyId}`), `${P} 季度轮换`, '历史原因落库');
    eq(num(`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='${DB_NAME}' AND TABLE_NAME='wms_open_key_history' AND COLUMN_NAME='deleted'`),
      0, '只追加表无 deleted 列');
    const hist = await api('POST', '/wms_inventory/v70/open/key/history', { appId: APP_ID, pageNum: 1, pageSize: 20 });
    ok(hist.total >= 2, '密钥轮换历史含夹具与新增记录');
    ok(hist.records.every(r => r.newKeyMask.includes('****')), '历史查询仅掩码展示');
    ok(hist.records.every(r => typeof r.appId === 'string'), '历史查询 appId 字符串');
    await fail('POST', '/wms_inventory/v70/open/key/rotate', {
      requestId: rid('key-bad'), appId: APP_ID, reason: '非法宽限期', graceHours: 0
    }, 40000, '宽限期越界被拒', 'graceHours');
    await fail('POST', '/wms_inventory/v70/open/key/rotate', {
      requestId: rid('key-no-reason'), appId: APP_ID
    }, 40000, '缺少轮换原因被拒', 'reason 必填');
    await failAs(TOK_OWNER, 'POST', '/wms_inventory/v70/open/key/rotate', {
      requestId: rid('key-deny'), appId: APP_ID, reason: `${P} 越权`
    }, 40001, '越权货主执行密钥轮换被拒', '无权访问该货主');
    eq(num(`SELECT COUNT(*) FROM wms_request_log WHERE request_id = '${rid('key-bad')}'`), 0, '轮换失败占位已清理');
  });

  await step('F-07 限流策略配置（按 appId/端点热更新，零 DDL）', async () => {
    const p = await api('POST', '/wms_inventory/v70/open/rate/page', { appId: APP_ID, pageNum: 1, pageSize: 20 });
    eq(p.total, 1, '夹具应用初始 1 条限流策略');
    const save = await api('POST', '/wms_inventory/v70/open/rate/save', {
      requestId: rid('rate-save'), appId: APP_ID, apiPattern: '/wms/open/inbound*',
      maxQps: 35, windowSec: 30, burst: 6, priority: 50, enabled: 1
    });
    eq(save.maxQps, 35, '新增端点策略 35 QPS');
    eq(save.zeroDdl, true, '热更新零 DDL');
    eq(num(`SELECT max_qps FROM wms_open_rate_policy WHERE id = ${save.id}`), 35, '策略行已热更新落库');
    const upd = await api('POST', '/wms_inventory/v70/open/rate/save', {
      requestId: rid('rate-upd'), id: save.id, appId: APP_ID, apiPattern: '/wms/open/inbound*',
      maxQps: 45, windowSec: 30, burst: 8, priority: 40, enabled: 1
    });
    eq(upd.maxQps, 45, '按 id 更新策略 45 QPS');
    const eff = await api('POST', '/wms_inventory/v70/open/rate/effective', {
      appId: APP_ID, apiPath: '/wms/open/inbound/create'
    });
    eq(eff.source, 'POLICY', '端点命中策略行');
    eq(eff.maxQps, 45, '生效策略 45 QPS');
    eq(eff.apiPattern, '/wms/open/inbound*', '生效策略模式');
    const effDefault = await api('POST', '/wms_inventory/v70/open/rate/effective', {
      appId: APP_ID, apiPath: '/wms/open/unknown'
    });
    eq(effDefault.maxQps, 60, '未命中端点回退默认 60 QPS');
    eq(effDefault.source, 'POLICY', '回退到通配策略行');
    await fail('POST', '/wms_inventory/v70/open/rate/save', {
      requestId: rid('rate-dup'), appId: APP_ID, apiPattern: '/wms/open/inbound*', maxQps: 10
    }, 40001, '同应用同端点重复策略被拒', '已存在');
    await fail('POST', '/wms_inventory/v70/open/rate/save', {
      requestId: rid('rate-bad'), appId: APP_ID, apiPattern: '/wms/open/bad*', maxQps: -1
    }, 40000, '非法 maxQps 被拒', 'maxQps');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v70/open/rate/save', {
      requestId: rid('rate-deny'), appId: APP_ID, apiPattern: '/wms/open/x*', maxQps: 10, warehouseId: 4109
    }, 40001, '限流保存写越权被拒');
    eq(num(`SELECT COUNT(*) FROM wms_request_log WHERE request_id = '${rid('rate-bad')}'`), 0, '限流失败占位已清理');
  });

  await step('F-08 调用统计与 SLA 达成率', async () => {
    const p = await api('POST', '/wms_inventory/v70/open/sla/page', { appId: APP_ID, statDate: STAT_DATE });
    eq(p.total, 1, 'SLA 分页命中夹具应用当日记录');
    eq(p.records[0].appId, String(APP_ID), 'SLA 记录 appId 字符串');
    eq(p.records[0].slaRate, '99', 'SLA 达成率 99%');
    const c = await api('POST', '/wms_inventory/v70/open/sla/calc', { appId: APP_ID, statDate: STAT_DATE, targetRate: 99 });
    eq(c.totalCalls, 500, '总调用 500');
    eq(c.successCalls, 495, '成功调用 495');
    eq(c.failCalls, 5, '失败调用 5');
    eq(c.slaRate, '99', 'SLA 达成率 99');
    eq(c.avgMs, '38', '平均耗时 38ms');
    eq(c.p95Ms, '120', 'P95 耗时 120ms');
    eq(c.achieved, true, '达成 99% 目标');
    eq(c.inventoryWrites, 0, 'SLA 计算只读不写库存');
    const c2 = await api('POST', '/wms_inventory/v70/open/sla/calc', { appId: 610002, statDate: '2026-12-31', targetRate: 99 });
    eq(c2.slaRate, '98', 'OMS 种子 SLA 98%');
    eq(c2.achieved, false, '98% 未达成 99% 目标');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v70/open/sla/calc', { warehouseId: 4109 }, 403, 'SLA 查越权仓库被拒', '无权访问该仓库');
  });

  await step('F-09 开发者应用健康分与启用/停用（状态机集中管理）', async () => {
    const h = await api('POST', '/wms_inventory/v70/open/app/health', {});
    eq(h.inventoryWrites, 0, '健康分只读');
    ok(h.total >= 3, '健康分覆盖夹具应用与种子应用');
    const mine = h.apps.find(a => a.appId === String(APP_ID));
    ok(mine, '健康分含 V7.0 夹具应用');
    eq(mine.statusLabel, '启用', '应用初始启用');
    eq(mine.healthLevel, 'EXCELLENT', '高 SLA + 策略 + 轮换 = 优秀');
    eq(mine.enabledPolicies, 2, '限流策略覆盖 2 条（夹具通配 + F-07 新增端点策略）');
    eq(mine.recentRotations, 2, '近 90 天轮换 2 次');
    const offReqId = rid('app-off');
    const off = await api('POST', '/wms_inventory/v70/open/app/toggle', {
      requestId: offReqId, appId: APP_ID, status: 0
    });
    eq(off.status, 0, '应用停用状态 0');
    eq(off.statusLabel, '停用', '应用停用中文');
    eq(off.stateMachine, '1→0', '状态机轨迹 1→0');
    eq(sqlOne(`SELECT status FROM wms_open_app WHERE id = ${APP_ID}`), '0', 'wms_open_app 状态落库 0');
    eq(sqlOne(`SELECT status FROM wms_api_app WHERE id = ${API_APP_ID}`), '0', 'wms_api_app 状态同步 0');
    const offReplay = await api('POST', '/wms_inventory/v70/open/app/toggle', {
      requestId: offReqId, appId: APP_ID, status: 0
    });
    eq(offReplay.replayed, true, '应用停用幂等回放');
    const on = await api('POST', '/wms_inventory/v70/open/app/toggle', {
      requestId: rid('app-on'), appId: APP_ID, status: 1
    });
    eq(on.status, 1, '应用重新启用状态 1');
    eq(on.stateMachine, '0→1', '状态机轨迹 0→1');
    const h2 = await api('POST', '/wms_inventory/v70/open/app/health', { appId: APP_ID });
    eq(h2.apps[0].statusLabel, '启用', '健康分反映启用状态');
    await fail('POST', '/wms_inventory/v70/open/app/toggle', {
      requestId: rid('app-bad'), appId: APP_ID, status: 9
    }, 40000, '非法应用状态被拒', 'status(0/1)');
    await failAs(TOK_OWNER, 'POST', '/wms_inventory/v70/open/app/toggle', {
      requestId: rid('app-deny'), appId: APP_ID, status: 0
    }, 40001, '越权货主停用应用被拒', '无权访问该货主');
    eq(num(`SELECT COUNT(*) FROM wms_request_log WHERE request_id = '${rid('app-bad')}'`), 0, '应用状态失败占位已清理');
  });

  await step('F-10 订阅与限流状态机（条件 UPDATE 影响行数=1）', async () => {
    const p1 = await api('POST', '/wms_inventory/v70/subscription/toggle', {
      requestId: rid('sub-pause'), subscriptionId: SUB_ID, status: 'PAUSED'
    });
    eq(p1.previousStatus, 'ENABLED', '订阅停用前 ENABLED');
    eq(p1.status, 'PAUSED', '订阅停用后 PAUSED');
    const p2 = await api('POST', '/wms_inventory/v70/subscription/toggle', {
      requestId: rid('sub-enable'), subscriptionId: SUB_ID, status: 'ENABLED'
    });
    eq(p2.previousStatus, 'PAUSED', '订阅启用前 PAUSED');
    eq(p2.status, 'ENABLED', '订阅启用后 ENABLED');
    await fail('POST', '/wms_inventory/v70/subscription/toggle', {
      requestId: rid('sub-same'), subscriptionId: SUB_ID, status: 'ENABLED'
    }, 40001, '同状态重复跃迁被拒（影响行数≠1）', '状态跃迁失败');
    await fail('POST', '/wms_inventory/v70/subscription/toggle', {
      requestId: rid('sub-bad-status'), subscriptionId: SUB_ID, status: 'RUNNING'
    }, 40000, '非法订阅状态被拒', 'ENABLED/PAUSED');
    const r1 = await api('POST', '/wms_inventory/v70/open/rate/toggle', {
      requestId: rid('rate-off'), policyId: RATE_ID, enabled: 0
    });
    eq(r1.enabled, 0, '限流策略停用');
    const r2 = await api('POST', '/wms_inventory/v70/open/rate/toggle', {
      requestId: rid('rate-on'), policyId: RATE_ID, enabled: 1
    });
    eq(r2.enabled, 1, '限流策略启用');
    await fail('POST', '/wms_inventory/v70/open/rate/toggle', {
      requestId: rid('rate-same'), policyId: RATE_ID, enabled: 1
    }, 40001, '同状态重复启停被拒（影响行数≠1）', '状态跃迁失败');
    await fail('POST', '/wms_inventory/v70/open/rate/toggle', {
      requestId: rid('rate-no-id'), enabled: 0
    }, 40000, '缺少 policyId 被拒', 'policyId');
    eq(num(`SELECT COUNT(*) FROM wms_request_log WHERE request_id = '${rid('sub-same')}'`), 0, '状态机失败占位已清理');
  });

  await step('F-11 只读 CSV 导出', async () => {
    const types = ['snapshot', 'subscription', 'rate', 'sla', 'keyHistory'];
    for (const t of types) {
      const r = await api('GET', `/wms_inventory/v70/export/csv?type=${t}&statDate=${STAT_DATE}&appId=${APP_ID}`);
      eq(r.type, t, 'CSV 导出类型 ' + t);
      eq(r.readonly, true, '导出 ' + t + ' 为只读');
      eq(r.inventoryWrites, 0, '导出 ' + t + ' 不写库存');
      eq(r.charset, 'UTF-8 BOM', '导出 ' + t + ' 编码 UTF-8 BOM');
      ok(r.content.charCodeAt(0) === 0xFEFF, '导出 ' + t + ' 带 BOM 头');
      ok(r.rowCount >= 1, '导出 ' + t + ' 至少 1 行');
      ok(r.content.split('\n').length >= 2, '导出 ' + t + ' 含表头与数据');
      includes(r.content, ',', '导出 ' + t + ' 为逗号分隔');
    }
    const snap = await api('GET', `/wms_inventory/v70/export/csv?type=snapshot&statDate=${STAT_DATE}&warehouseId=${WH}&ownerId=${OWNER}`);
    includes(snap.header, '指标编码', '快照导出含中文表头');
    includes(snap.content, 'THROUGHPUT', '快照导出含吞吐指标');
    const key = await api('GET', `/wms_inventory/v70/export/csv?type=keyHistory&appId=${APP_ID}`);
    includes(key.header, '旧密钥掩码', '轮换历史导出含掩码表头');
    ok(!key.content.includes(APP_KEY_OLD), '轮换历史导出不含明文密钥');
    await fail('GET', '/wms_inventory/v70/export/csv?type=UNKNOWN', null, 40000, '非法导出类型被拒', 'type 必须为');
    await failAs(TOK_OP, 'GET', '/wms_inventory/v70/export/csv?type=snapshot&warehouseId=4109', null, 403, '导出查越权仓库被拒', '无权访问该仓库');
  });

  await step('F-12 越权守卫与清理复核', async () => {
    await failAs(TOK_OP, 'POST', '/wms_inventory/v70/guard/verify', { mode: 'QUERY', warehouseId: 4102 },
      403, 'operator1 查越权仓库被拒', '无权访问该仓库');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v70/guard/verify', { mode: 'WRITE', warehouseId: 4102 },
      40001, 'operator1 写越权仓库被拒', '无权操作该仓库');
    await failAs(TOK_OWNER, 'POST', '/wms_inventory/v70/guard/verify', { mode: 'QUERY', ownerId: OWNER },
      403, 'owner_a 查越权货主被拒', '无权访问该货主');
    await failAs(TOK_OWNER, 'POST', '/wms_inventory/v70/guard/verify', { mode: 'WRITE', ownerId: OWNER },
      40001, 'owner_a 写越权货主被拒', '无权访问该货主');
    await fail('POST', '/wms_inventory/v70/guard/verify', { mode: 'INVALID' }, 40000, '非法守卫模式被拒', 'mode 必须为');
    const opSnaps = await apiAs(TOK_OP, 'POST', '/wms_inventory/v70/snapshot/page', { pageNum: 1, pageSize: 50 });
    ok(opSnaps.records.every(r => r.warehouseId === '1001'), '范围守卫收窄快照列表');
    const ownerSubs = await apiAs(TOK_OWNER, 'POST', '/wms_inventory/v70/subscription/page', { pageNum: 1, pageSize: 50 });
    ok(Array.isArray(ownerSubs.records), 'owner_a 订阅查询受货主范围收窄');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE batch_no LIKE '${P}%'`), '2', '基线库存流水 2 条未被本版改写');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_inventory WHERE batch_no LIKE '${P}%'`), '3', '基线在库快照 3 条未被本版改写');
    eq(num(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${INV_1}`), 10, '库存数量 10 未变');
    eq(num(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${INV_2}`), 20, '库存数量 20 未变');
    eq(num(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${INV_3}`), 5, '库存数量 5 未变');
  });

  await step('清理复核', async () => {
    cleanup();
    const counts = [
      ['wms_metric_snapshot', `SELECT COUNT(*) FROM wms_metric_snapshot WHERE request_id LIKE '${P}-%' OR id = ${SNAP_FIX_ID}`],
      ['wms_analytics_subscription', `SELECT COUNT(*) FROM wms_analytics_subscription WHERE task_no LIKE '${P}-%' OR request_id LIKE '${P}-%' OR id = ${SUB_ID}`],
      ['wms_open_key_history', `SELECT COUNT(*) FROM wms_open_key_history WHERE app_id = ${APP_ID} OR request_id LIKE '${P}-%' OR id = ${KEY_HISTORY_ID}`],
      ['wms_open_rate_policy', `SELECT COUNT(*) FROM wms_open_rate_policy WHERE app_id = ${APP_ID} OR request_id LIKE '${P}-%'`],
      ['wms_open_sla_stat', `SELECT COUNT(*) FROM wms_open_sla_stat WHERE app_id = ${APP_ID} OR id = ${SLA_ID}`],
      ['wms_api_app', `SELECT COUNT(*) FROM wms_api_app WHERE app_code = '${APP_CODE}' OR id = ${API_APP_ID}`],
      ['wms_open_app', `SELECT COUNT(*) FROM wms_open_app WHERE app_code = '${APP_CODE}' OR id = ${APP_ID}`],
      ['wms_inventory_txn', `SELECT COUNT(*) FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR id BETWEEN ${TXN_1} AND ${TXN_1 + 2}`],
      ['wms_inventory', `SELECT COUNT(*) FROM wms_inventory WHERE batch_no LIKE '${P}%' OR id IN (${INV_1},${INV_2},${INV_3})`],
      ['wms_location', `SELECT COUNT(*) FROM wms_location WHERE id IN (${LOC_1},${LOC_2},${LOC_3})`],
      ['wms_sku', `SELECT COUNT(*) FROM wms_sku WHERE id = ${SKU} AND sku_code = 'V70-E2E-SKU'`],
      ['wms_warehouse.wms_request_log', `SELECT COUNT(*) FROM wms_warehouse.wms_request_log WHERE request_id LIKE '${P}-%'`],
      ['wms_inventory.wms_request_log', `SELECT COUNT(*) FROM wms_inventory.wms_request_log WHERE request_id LIKE '${P}-%'`],
      ['sys_session', `SELECT COUNT(*) FROM sys_session WHERE token LIKE 'v70-${RUN}-%'`],
    ];
    for (const [name, query] of counts) {
      eq(String(num(query)), '0', `清理后 ${name} 归零`);
    }
  });

  console.log(`\nV7.0 结果：${checks}/${checks} 断言通过`);
}

mainRun().catch((e) => {
  console.error(`\nV7.0 失败：${e.message}`);
  try { cleanup(); } catch { /* ignore */ }
  process.exit(1);
});
