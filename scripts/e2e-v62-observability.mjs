#!/usr/bin/env node
/**
 * WMS V6.2 可观测性与运维韧性端到端验证（S8，交由主 agent 串行执行）。
 * 夹具前缀 `V62-<run>`，自建自清；不触碰 seed 现场、不改任何库存数量。
 *
 * 覆盖 F-01 ~ F-11：元数据与 fail-closed 三族权限、双范围守卫、链路树、慢SQL阈值与TopN、
 * 死信幂等重放只追加审计、告警静默与集中状态机、健康分、工单只追加留痕、运维看板、只读CSV导出、
 * 越权与清理复核。成功分支 shutdown(0) 保证 Node/CDP 正常退出。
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
const P = `V62-${RUN}`;

// ---------- 固定夹具 ----------
const WH = 1001, OWNER = 1001, BAD_WH = 4102;
const TRACE_ID = `${P}-TRACE`;
const SPAN_ROOT = `${P}-SPAN-ROOT`, SPAN_CHILD = `${P}-SPAN-CHILD`,
  SPAN_LEAF = `${P}-SPAN-LEAF`, SPAN_ERR = `${P}-SPAN-ERR`;
const SPAN_IDS = [SPAN_ROOT, SPAN_CHILD, SPAN_LEAF, SPAN_ERR];
const SQL_HASH = `${P}-HASH-SELECT`, SQL_HASH2 = `${P}-HASH-SCAN`;
const SLOW_SVC = `${P}-SVC`;
const DLQ_ID1 = 621301, DLQ_ID2 = 621302;
const DLQ_MSG1 = `${P}-EVENT`, DLQ_MSG2 = `${P}-EVENT2`;
const ALERT_RULE_ID = 621411, ALERT_RULE_CODE = `${P}-RULE`;
const ALERT_ID1 = 621401, ALERT_ID2 = 621402, ALERT_ID3 = 621403;
const ALERT_EVENT_NOS = [`${P}-AE-1`, `${P}-AE-2`, `${P}-AE-3`];
const ALERT_IDS = [ALERT_ID1, ALERT_ID2, ALERT_ID3];
const TICKET_ID = 621501;
const TICKET_NO = `${P}-TICKET`;
const TRACEONLY_USER = `${P}-U`;
const TRACEONLY_ROLE_ID = 621901, TRACEONLY_USER_ID = 621902;

let checks = 0;
let TOKEN, TOK_OP, TOK_OWNER, TOK_TRACEONLY;
let INV_HAND_BEFORE = '', INV_ALLOC_BEFORE = '';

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
function sqlOne(q) {
  const lines = sqlRaw(q).trim().split('\n').filter(Boolean);
  return lines.length ? lines[0].trim() : '';
}
const num = (q) => Number(sqlOne(q) || 0);
const escapeSql = (s) => String(s).replace(/'/g, "''");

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
  eq(r.status, status, `${label} HTTP 状态码（实际 ${r.status}：${r.text.slice(0, 120)}）`);
}

function issueToken(username, tag) {
  const token = `v62-${RUN}-${tag}`;
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${token}', '${escapeSql(username)}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  return token;
}

async function step(name, fn) {
  process.stdout.write(`\n[${name}]\n`);
  await fn();
  console.log(`  通过，累计断言 ${checks}`);
}

// ==================== 夹具 ====================

function cleanup() {
  sqlRaw(`DELETE FROM wms_trace_span WHERE trace_id LIKE '${P}-%' OR request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_slow_sql_log WHERE sql_hash LIKE '${P}-%' OR request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_dlq_replay WHERE message_id LIKE '${P}-%' OR request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_alert_silence WHERE alert_code LIKE '${P}-%' OR request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_dead_letter WHERE message_no LIKE '${P}-%' OR biz_key LIKE '${P}-%' OR id IN (${DLQ_ID1},${DLQ_ID2})`);
  sqlRaw(`DELETE FROM wms_escalation_log WHERE biz_no LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_alert_event WHERE event_no LIKE '${P}-%' OR dedup_key LIKE '${P}-%' OR id IN (${ALERT_IDS.join(',')})`);
  sqlRaw(`DELETE FROM wms_alert_rule WHERE rule_code LIKE '${P}-%' OR id = ${ALERT_RULE_ID}`);
  sqlRaw(`DELETE FROM wms_exception_log WHERE exception_id IN (SELECT id FROM wms_exception_order WHERE exception_no LIKE '${P}-%' OR request_id LIKE '${P}-%')`);
  sqlRaw(`DELETE FROM wms_exception_order WHERE exception_no LIKE '${P}-%' OR request_id LIKE '${P}-%' OR id = ${TICKET_ID}`);
  sqlRaw(`DELETE FROM sys_dict_data WHERE dict_code = 'wms_v62_slow_sql_threshold' AND dict_value LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM sys_role_menu WHERE role_id = ${TRACEONLY_ROLE_ID}`);
  sqlRaw(`DELETE FROM sys_user_role WHERE user_id = ${TRACEONLY_USER_ID}`);
  sqlRaw(`DELETE FROM sys_user_owner WHERE user_id = ${TRACEONLY_USER_ID}`);
  sqlRaw(`DELETE FROM sys_user_warehouse WHERE user_id = ${TRACEONLY_USER_ID}`);
  sqlRaw(`DELETE FROM sys_user WHERE id = ${TRACEONLY_USER_ID} OR username = '${escapeSql(TRACEONLY_USER)}'`);
  sqlRaw(`DELETE FROM sys_role WHERE id = ${TRACEONLY_ROLE_ID}`);
  sqlRaw(`DELETE FROM wms_warehouse.wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM ${INV_DB}.wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM sys_session WHERE token LIKE 'v62-${RUN}-%'`);
}

function setup() {
  cleanup();
  INV_HAND_BEFORE = sqlOne(`SELECT COALESCE(SUM(qty_on_hand),0) FROM ${INV_DB}.wms_inventory`);
  INV_ALLOC_BEFORE = sqlOne(`SELECT COALESCE(SUM(qty_allocated),0) FROM ${INV_DB}.wms_inventory`);

  sqlRaw(`INSERT INTO wms_dead_letter
    (id, source, message_id, message_no, owner_id, biz_key, payload, error_msg, status, create_by, deleted)
    VALUES
    (${DLQ_ID1}, 'OUTBOX', ${DLQ_ID1}, '${DLQ_MSG1}', ${OWNER}, '${P}-BIZ-1',
     '{"eventType":"OUTBOUND_PICK","bizKey":"${P}-BIZ-1"}', '下游业务键冲突，等待人工核验', 'OPEN', 'admin', 0),
    (${DLQ_ID2}, 'OPEN_CALLBACK', ${DLQ_ID2}, '${DLQ_MSG2}', ${OWNER}, '${P}-BIZ-2',
     '{"eventType":"INBOUND_CONFIRM","bizKey":"${P}-BIZ-2"}', '回调超时待重放', 'OPEN', 'admin', 0)`);

  sqlRaw(`INSERT INTO wms_alert_rule
    (id, rule_code, rule_name, rule_type, warehouse_id, sku_id, threshold, notify_users, enabled, create_by, deleted)
    VALUES (${ALERT_RULE_ID}, '${ALERT_RULE_CODE}', 'V6.2 E2E 运维告警规则', 'V62_ALERT',
            ${WH}, NULL, 10.000, 'admin', 1, 'admin', 0)`);

  sqlRaw(`INSERT INTO wms_alert_event
    (id, event_no, rule_id, rule_type, biz_key, dedup_key, title, content, level, status, notify_count, deleted)
    VALUES
    (${ALERT_ID1}, '${ALERT_EVENT_NOS[0]}', ${ALERT_RULE_ID}, 'V62_ALERT', '${P}-BIZ', '${P}-DEDUP-1',
     '链路超时告警', '接口耗时超阈值', 'CRITICAL', 'OPEN', 1, 0),
    (${ALERT_ID2}, '${ALERT_EVENT_NOS[1]}', ${ALERT_RULE_ID}, 'V62_ALERT', '${P}-BIZ-2', '${P}-DEDUP-2',
     '死信积压告警', '死信积压待处理', 'WARN', 'OPEN', 1, 0),
    (${ALERT_ID3}, '${ALERT_EVENT_NOS[2]}', ${ALERT_RULE_ID}, 'V62_ALERT', '${P}-BIZ-3', '${P}-DEDUP-3',
     '缓存刷新提示', '历史已关闭告警', 'INFO', 'CLOSED', 1, 0)`);

  // 只拥有 wms:v6:trace 权限点的临时用户（验证三族 fail-closed 隔离）
  sqlRaw(`INSERT INTO sys_role (id, role_name, role_key, remark, deleted)
          VALUES (${TRACEONLY_ROLE_ID}, 'V62 E2E 仅链路权限', 'v62_e2e_trace_only', 'V6.2 e2e 临时角色', 0)`);
  sqlRaw(`INSERT INTO sys_user (id, username, password, password_algo, nickname, deleted)
          SELECT ${TRACEONLY_USER_ID}, '${escapeSql(TRACEONLY_USER)}', password, password_algo, 'V62 E2E 仅链路用户', 0
          FROM sys_user WHERE username = 'admin' LIMIT 1`);
  sqlRaw(`INSERT INTO sys_user_role (user_id, role_id) VALUES (${TRACEONLY_USER_ID}, ${TRACEONLY_ROLE_ID})`);
  sqlRaw(`INSERT INTO sys_role_menu (role_id, menu_id) VALUES (${TRACEONLY_ROLE_ID}, 621101)`);
  sqlRaw(`INSERT INTO sys_user_owner (user_id, owner_id) VALUES (${TRACEONLY_USER_ID}, ${OWNER})`);
  sqlRaw(`INSERT INTO sys_user_warehouse (id, user_id, warehouse_id) VALUES (${TRACEONLY_USER_ID}, ${TRACEONLY_USER_ID}, ${WH})`);

  TOKEN = issueToken('admin', 'admin');
  TOK_OP = issueToken('operator1', 'op');
  TOK_OWNER = issueToken('owner_a', 'owner');
  TOK_TRACEONLY = issueToken(TRACEONLY_USER, 'traceonly');
}

// ==================== 验证步骤 ====================

async function mainRun() {
  console.log(`V6.2 e2e START run=${RUN}`);
  setup();

  await step('F-01 元数据 + fail-closed 权限三族', async () => {
    const meta = await api('GET', '/wms_inventory/v62/meta');
    eq(meta.version, 'V6.2', 'meta 版本 V6.2');
    eq(meta.warehouseScope, 'ALL', 'admin 仓库范围 ALL');
    eq(meta.currentUser, 'admin', 'meta 当前用户 admin');
    eq(meta.defaultThresholdMs, 500, '默认慢 SQL 阈值 500ms');
    ok(meta.defaultThresholdMs === meta.currentThresholdMs, '当前阈值等于默认阈值');
    ok(meta.enums && meta.enums.alertStatuses && meta.enums.replayStatuses && meta.enums.silenceStatuses
      && meta.enums.healthLevels && meta.enums.csvKinds, 'meta 枚举三族齐全');
    eq(Object.keys(meta.enums.alertStatuses).length, 4, '告警状态中文穷举 4 态');
    eq(Object.keys(meta.enums.replayStatuses).length, 4, '重放状态中文穷举 4 态');
    eq(Object.keys(meta.enums.csvKinds).length, 8, 'CSV 导出 8 种 kind');
    ok(meta.owners.length > 0 && meta.warehouses.length > 0, 'meta 含范围主数据');
    includes(meta.invariant, '不写库存数量', 'meta 声明硬不变量');

    const metaOp = await apiAs(TOK_OP, 'GET', '/wms_inventory/v62/meta');
    eq(JSON.stringify(metaOp.warehouseScope), JSON.stringify(['1001']), 'operator1 仓库范围 [1001]');
    await apiAs(TOK_OP, 'POST', '/wms_inventory/v62/trace/span/page', { pageNum: 1, pageSize: 5 }, 'operator1 使用 trace 权限点');
    await apiAs(TOK_OP, 'POST', '/wms_inventory/v62/dlq/page', { pageNum: 1, pageSize: 5 }, 'operator1 使用 dlq 权限点');
    await apiAs(TOK_OP, 'POST', '/wms_inventory/v62/alert/page', { pageNum: 1, pageSize: 5 }, 'operator1 使用 alert 权限点');

    await apiAs(TOK_TRACEONLY, 'GET', '/wms_inventory/v62/meta', null, '仅 trace 权限用户可读 meta');
    await apiAs(TOK_TRACEONLY, 'POST', '/wms_inventory/v62/trace/span/page', { pageNum: 1, pageSize: 5 }, '仅 trace 权限用户可读 span');
    await failStatus(TOK_TRACEONLY, 'POST', '/wms_inventory/v62/dlq/page', {}, 403, '无 dlq 权限点 fail-closed');
    await failStatus(TOK_TRACEONLY, 'POST', '/wms_inventory/v62/alert/page', {}, 403, '无 alert 权限点 fail-closed');
    await failStatus(TOK_OP, 'POST', '/wms_inventory/v62/unregistered', {}, 403, '未注册 V62 端点 fail-closed');
    await failStatus(TOK_OP, 'POST', '/wms_inventory/v62/meta', {}, 403, 'meta 仅 GET，POST 未注册 fail-closed');

    eq(num(`SELECT COUNT(*) FROM sys_menu WHERE id IN (621101,621102,621103)`), 3, 'sys_menu 621101~621103 三条齐全');
    eq(num(`SELECT COUNT(*) FROM sys_role_menu WHERE menu_id IN (621101,621102,621103) AND role_id IN (2,3,4)`), 9, '三菜单授 role 2/3/4 共 9 条');
    eq(num(`SELECT COUNT(*) FROM schema_version WHERE version = 'V6.2__observability'`), 1, 'schema_version 已记账');
    for (const t of ['wms_trace_span', 'wms_slow_sql_log', 'wms_dlq_replay', 'wms_alert_silence']) {
      eq(num(`SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = '${DB_NAME}' AND table_name = '${t}'`),
        1, `主库新表 ${t} 存在`);
    }
  });

  await step('F-02 链路 span 采集检索与链路树还原', async () => {
    const reqRoot = rid('span-root');
    const root = await api('POST', '/wms_inventory/v62/trace/span/save', {
      requestId: reqRoot, traceId: TRACE_ID, spanId: SPAN_ROOT, service: 'wms-gateway',
      method: 'GET', path: '/wms_inventory/v62/meta', httpStatus: 200, durationMs: 120,
      warehouseId: WH, ownerId: OWNER, startTime: '2027-01-02 10:00:00'
    }, '登记根跨度');
    eq(root.traceId, TRACE_ID, '根跨度 traceId');
    eq(root.parentSpanId, null, '根跨度无父');
    eq(typeof root.id, 'string', 'id 字符串序列化');
    const replayRoot = await api('POST', '/wms_inventory/v62/trace/span/save', {
      requestId: reqRoot, traceId: TRACE_ID, spanId: SPAN_ROOT, service: 'wms-gateway',
      method: 'GET', path: '/wms_inventory/v62/meta', durationMs: 120
    }, '根跨度幂等回放');
    eq(replayRoot.replayed, true, '跨度回放 replayed=true');
    eq(replayRoot.id, root.id, '回放返回同一跨度 ID');

    const child = await api('POST', '/wms_inventory/v62/trace/span/save', {
      requestId: rid('span-child'), traceId: TRACE_ID, spanId: SPAN_CHILD, parentSpanId: SPAN_ROOT,
      service: 'wms-inventory', method: 'GET', path: '/wms_inventory/v62/dashboard/overview',
      httpStatus: 200, durationMs: 86, warehouseId: WH, ownerId: OWNER, startTime: '2027-01-02 10:00:01'
    }, '登记子跨度');
    eq(child.parentSpanId, SPAN_ROOT, '子跨度指向根');
    await api('POST', '/wms_inventory/v62/trace/span/save', {
      requestId: rid('span-leaf'), traceId: TRACE_ID, spanId: SPAN_LEAF, parentSpanId: SPAN_CHILD,
      service: 'wms-inventory', method: 'SQL', path: 'SELECT wms_trace_span',
      httpStatus: 200, durationMs: 54, warehouseId: WH, ownerId: OWNER, startTime: '2027-01-02 10:00:02'
    }, '登记孙跨度');
    await api('POST', '/wms_inventory/v62/trace/span/save', {
      requestId: rid('span-err'), traceId: TRACE_ID, spanId: SPAN_ERR, parentSpanId: SPAN_CHILD,
      service: 'wms-inventory', method: 'POST', path: '/wms_inventory/v62/dlq/replay',
      httpStatus: 500, durationMs: 310, errorMsg: '模拟下游超时', warehouseId: WH, ownerId: OWNER,
      startTime: '2027-01-02 10:00:03'
    }, '登记异常跨度');

    const page = await api('POST', '/wms_inventory/v62/trace/span/page', { traceId: TRACE_ID, pageNum: 1, pageSize: 20 });
    eq(page.total, 4, 'traceId 检索出 4 个跨度');
    eq(typeof page.records[0].id, 'string', '分页 id 字符串');
    eq(typeof page.records[0].warehouseId, 'string', '*Id 字符串');
    const byService = await api('POST', '/wms_inventory/v62/trace/span/page', { service: 'wms-gateway', pageNum: 1, pageSize: 20 });
    ok(byService.total >= 1, '按服务检索命中');
    const byPath = await api('POST', '/wms_inventory/v62/trace/span/page', { path: 'dashboard', pageNum: 1, pageSize: 20 });
    ok(byPath.total >= 1, '按路径模糊检索命中');
    const errPage = await api('POST', '/wms_inventory/v62/trace/span/page', { errorOnly: 1, traceId: TRACE_ID });
    eq(errPage.total, 1, 'errorOnly 检索出 1 条异常跨度');

    const tree = await api('GET', `/wms_inventory/v62/trace/tree?traceId=${encodeURIComponent(TRACE_ID)}`);
    eq(tree.total, 4, '链路树总跨度 4');
    eq(tree.rootCount, 1, '链路树根 1');
    eq(tree.roots[0].spanId, SPAN_ROOT, '根为网关跨度');
    eq(tree.roots[0].children.length, 1, '根有 1 个直接子节点');
    eq(tree.roots[0].children[0].spanId, SPAN_CHILD, '子节点为库存跨度');
    eq(tree.roots[0].children[0].children.length, 2, '库存跨度有 2 个子节点');
    eq(tree.maxDurationMs, 310, '链路最大耗时 310ms');
    eq(tree.errorCount, 1, '链路异常数 1');

    const detail = await api('GET', `/wms_inventory/v62/trace/span/detail?id=${encodeURIComponent(root.id)}`);
    eq(detail.spanId, SPAN_ROOT, '跨度详情 spanId');
    await fail('POST', '/wms_inventory/v62/trace/span/save', {
      traceId: TRACE_ID, spanId: `${P}-NO-REQ`, service: 'wms-inventory', path: '/x', durationMs: 1
    }, 40000, '缺 requestId 被拒', 'requestId 必填');
    await fail('POST', '/wms_inventory/v62/trace/span/save', {
      requestId: rid('span-dup'), traceId: TRACE_ID, spanId: SPAN_ROOT, service: 'wms-inventory', path: '/x', durationMs: 1
    }, 40000, '同 traceId+spanId 重复登记被拒');
    await fail('POST', '/wms_inventory/v62/trace/span/save', {
      requestId: rid('span-badmethod'), traceId: TRACE_ID, spanId: `${P}-BADM`, service: 'wms-inventory',
      method: 'PATCH', path: '/x', durationMs: 1
    }, 40000, '非法 method 被拒', 'method 不在允许范围');
    await fail('POST', '/wms_inventory/v62/trace/span/save', {
      requestId: rid('span-baddur'), traceId: TRACE_ID, spanId: `${P}-BADD`, service: 'wms-inventory',
      path: '/x', durationMs: -1
    }, 40000, '负数耗时被拒', 'durationMs');
    eq(num(`SELECT COUNT(*) FROM wms_trace_span WHERE trace_id = '${TRACE_ID}'`), 4, '数据库落 4 条跨度');
  });

  await step('F-03 慢 SQL 阈值配置、登记检索与 TopN', async () => {
    const th0 = await api('GET', '/wms_inventory/v62/slow-sql/threshold');
    eq(th0.thresholdMs, 500, '默认阈值 500ms');
    eq(th0.dictCode, 'wms_v62_slow_sql_threshold', '阈值字典编码');
    eq(th0.persisted, true, '阈值已持久化 sys_dict_data');

    const reqTh = rid('threshold');
    const thSave = await api('POST', '/wms_inventory/v62/slow-sql/threshold/save', {
      requestId: reqTh, service: SLOW_SVC, thresholdMs: 700
    }, '配置服务级慢 SQL 阈值 700ms');
    eq(thSave.thresholdMs, 700, '保存阈值 700');
    const thSaved = await api('GET', `/wms_inventory/v62/slow-sql/threshold?service=${encodeURIComponent(SLOW_SVC)}`);
    eq(thSaved.thresholdMs, 700, '读取服务级阈值 700');
    const thReplay = await api('POST', '/wms_inventory/v62/slow-sql/threshold/save', {
      requestId: reqTh, service: SLOW_SVC, thresholdMs: 700
    }, '阈值保存幂等回放');
    eq(thReplay.replayed, true, '阈值回放 replayed=true');
    eq(num(`SELECT COUNT(*) FROM sys_dict_data WHERE dict_code = 'wms_v62_slow_sql_threshold' AND dict_value = '${escapeSql(SLOW_SVC)}'`),
      1, '服务级阈值字典仅 1 行');

    const rec1Req = rid('slow-1');
    const rec1 = await api('POST', '/wms_inventory/v62/slow-sql/record', {
      requestId: rec1Req, sqlHash: SQL_HASH, sqlText: 'SELECT * FROM wms_trace_span WHERE trace_id = ?',
      paramsSummary: `traceId=${P}`, durationMs: 680, rowsExamined: 1240,
      service: 'wms-inventory', warehouseId: WH, ownerId: OWNER
    }, '登记慢 SQL 680ms');
    eq(rec1.thresholdMs, 500, '阈值快照 500');
    eq(rec1.isSlow, true, '命中慢 SQL');
    const rec1Replay = await api('POST', '/wms_inventory/v62/slow-sql/record', {
      requestId: rec1Req, sqlHash: SQL_HASH, sqlText: 'SELECT * FROM wms_trace_span WHERE trace_id = ?',
      durationMs: 680, service: 'wms-inventory'
    }, '慢 SQL 登记幂等回放');
    eq(rec1Replay.replayed, true, '慢 SQL 回放 replayed=true');
    eq(rec1Replay.id, rec1.id, '回放返回同一登记 ID');

    await fail('POST', '/wms_inventory/v62/slow-sql/record', {
      requestId: rid('slow-below'), sqlHash: `${P}-BELOW`, sqlText: 'SELECT 1',
      durationMs: 600, service: SLOW_SVC
    }, 40000, '低于服务级阈值 700ms 被拒', '未达到慢 SQL 阈值');
    await api('POST', '/wms_inventory/v62/slow-sql/record', {
      requestId: rid('slow-2'), sqlHash: SQL_HASH2, sqlText: 'SELECT * FROM wms_dead_letter WHERE status = ?',
      paramsSummary: 'status=OPEN', durationMs: 1250, rowsExamined: 5100,
      service: SLOW_SVC, warehouseId: WH, ownerId: OWNER
    }, '登记服务级慢 SQL 1250ms');
    await api('POST', '/wms_inventory/v62/slow-sql/record', {
      requestId: rid('slow-3'), sqlHash: SQL_HASH, sqlText: 'SELECT * FROM wms_trace_span WHERE trace_id = ?',
      paramsSummary: `traceId=${P}`, durationMs: 920, rowsExamined: 2100,
      service: 'wms-inventory', warehouseId: WH, ownerId: OWNER
    }, '登记同 hash 第二条慢 SQL');

    const slowPage = await api('POST', '/wms_inventory/v62/slow-sql/page', { sqlHash: SQL_HASH, pageNum: 1, pageSize: 20 });
    eq(slowPage.total, 2, '同 sqlHash 检索出 2 条');
    eq(typeof slowPage.records[0].id, 'string', '慢SQL id 字符串');
    const slowMin = await api('POST', '/wms_inventory/v62/slow-sql/page', { minDurationMs: 1000, pageNum: 1, pageSize: 20 });
    ok(slowMin.total >= 1 && slowMin.records.every(r => Number(r.durationMs) >= 1000), '最小耗时过滤生效');

    const top = await api('POST', '/wms_inventory/v62/slow-sql/top', { topN: 10 });
    ok(top.totalGroups >= 3, 'TopN 至少 3 个分组');
    const g1 = top.groups.find(g => g.sqlHash === SQL_HASH2);
    const g2 = top.groups.find(g => g.sqlHash === SQL_HASH);
    eq(g1.maxDurationMs, 1250, 'TopN 最大耗时 1250');
    eq(g2.count, 2, 'TopN 同 hash 计数 2');
    eq(g2.p95DurationMs, 920, 'TopN P95 920');
    eq(g2.sumRowsExamined, 3340, 'TopN 累计扫描行 3340');
    eq(top.groups[0].sqlHash, SQL_HASH2, 'TopN 按平均耗时降序');

    await fail('POST', '/wms_inventory/v62/slow-sql/threshold/save', {
      requestId: rid('threshold-bad'), thresholdMs: 0
    }, 40000, '阈值 0 被拒', 'thresholdMs');
    await fail('POST', '/wms_inventory/v62/slow-sql/record', {
      sqlHash: SQL_HASH, sqlText: 'SELECT 1', durationMs: 999
    }, 40000, '缺 requestId 被拒', 'requestId 必填');
  });

  await step('F-04 死信台账检索 + 幂等人工重放（只追加审计）', async () => {
    const dq = await api('POST', '/wms_inventory/v62/dlq/page', { status: 'OPEN', messageNo: DLQ_MSG1 });
    eq(dq.total, 1, '死信台账按消息号检索命中 1 条');
    eq(dq.records[0].messageNo, DLQ_MSG1, '死信消息号匹配');
    eq(typeof dq.records[0].ownerId, 'string', '死信 ownerId 字符串');
    const dqOpen = await api('POST', '/wms_inventory/v62/dlq/page', { status: 'OPEN', pageNum: 1, pageSize: 50 });
    ok(dqOpen.records.filter(r => String(r.messageNo).startsWith(P)).length === 2,
      '夹具两条死信均为 OPEN');

    const reqReplay = rid('dlq-replay');
    const rep = await api('POST', '/wms_inventory/v62/dlq/replay', {
      requestId: reqReplay, messageId: DLQ_MSG1, replayReason: '已核验上游单据，申请交补偿链路重放',
      topic: 'wms.dlq', warehouseId: WH, ownerId: OWNER
    }, '幂等申请人工重放');
    eq(rep.status, 'REPLAYED', '重放申请状态 REPLAYED');
    eq(rep.messageId, DLQ_MSG1, '重放消息号匹配');
    eq(rep.inventoryWritten, false, '重放不写库存数量');
    includes(rep.resultMsg, '库存数量未变更', '结果声明不动库存');
    eq(num(`SELECT COUNT(*) FROM wms_dead_letter WHERE id = ${DLQ_ID1} AND status = 'REPLAYED'`), 1, '死信状态条件 UPDATE 为 REPLAYED');
    eq(num(`SELECT COUNT(*) FROM wms_dlq_replay WHERE message_id = '${DLQ_MSG1}' AND status = 'REPLAYED'`), 1, '只追加重放审计行 1 条');

    const repReplay = await api('POST', '/wms_inventory/v62/dlq/replay', {
      requestId: reqReplay, messageId: DLQ_MSG1, replayReason: '重复提交'
    }, '重放申请幂等回放');
    eq(repReplay.replayed, true, '重放请求回放 replayed=true');
    eq(repReplay.id, rep.id, '回放返回同一审计行');
    eq(num(`SELECT COUNT(*) FROM wms_dlq_replay WHERE message_id = '${DLQ_MSG1}'`), 1, '回放不重复追加审计行');

    await fail('POST', '/wms_inventory/v62/dlq/replay', {
      requestId: rid('dlq-twice'), messageId: DLQ_MSG1, replayReason: '二次重放'
    }, 40000, '已重放死信二次申请被拒', '死信状态不允许重放');
    await fail('POST', '/wms_inventory/v62/dlq/replay', {
      requestId: rid('dlq-missing'), messageId: `${P}-NOT-EXIST`, replayReason: '不存在消息'
    }, 40400, '不存在死信被拒', '死信消息不存在');
    await fail('POST', '/wms_inventory/v62/dlq/replay', {
      messageId: DLQ_MSG2, replayReason: '缺 requestId'
    }, 40000, '缺 requestId 被拒', 'requestId 必填');

    eq(num(`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = '${DB_NAME}' AND TABLE_NAME = 'wms_dlq_replay' AND COLUMN_NAME = 'deleted'`),
      0, 'wms_dlq_replay 无 deleted 列（只追加）');
    // 未注册映射对 admin 直通（PermissionChecker 基座例外），故用非超管 TOK_OP 验证 fail-closed 403
    await failStatus(TOK_OP, 'POST', `/wms_inventory/v62/dlq/replay/${encodeURIComponent(rep.id)}/delete`, {}, 403, '只追加表无改删端点');

    const rp = await api('POST', '/wms_inventory/v62/dlq/replay/page', { messageId: DLQ_MSG1, pageNum: 1, pageSize: 20 });
    eq(rp.total, 1, '重放审计分页检索命中');
    eq(rp.records[0].requestId, reqReplay, '审计行幂等键');
    const rd = await api('GET', `/wms_inventory/v62/dlq/replay/detail?id=${encodeURIComponent(rep.id)}`);
    eq(rd.messageId, DLQ_MSG1, '重放审计详情消息号');
    includes(rd.originalPayload, 'OUTBOUND_PICK', '审计行保留原始载荷快照');
    const stillOpen = await api('POST', '/wms_inventory/v62/dlq/page', { status: 'OPEN', messageNo: DLQ_MSG2 });
    eq(stillOpen.total, 1, '另一条死信保持 OPEN 不受影响');
  });

  await step('F-05 告警静默窗口创建/撤销与生效判定', async () => {
    const now = new Date();
    const fmt = (d) => {
      const p = (n) => String(n).padStart(2, '0');
      return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`;
    };
    const from = fmt(new Date(now.getTime() - 10 * 60 * 1000));
    const to = fmt(new Date(now.getTime() + 60 * 60 * 1000));
    const reqSil = rid('silence');
    const sil = await api('POST', '/wms_inventory/v62/silence/create', {
      requestId: reqSil, alertCode: 'V62-ALERT', scopeWarehouseId: WH, scopeOwnerId: OWNER,
      silenceFrom: from, silenceTo: to, reason: '计划内维护静默窗口'
    }, '创建静默窗口');
    eq(sil.status, 'ACTIVE', '静默窗口 ACTIVE');
    eq(sil.alertCode, 'V62-ALERT', '静默告警码');
    const silReplay = await api('POST', '/wms_inventory/v62/silence/create', {
      requestId: reqSil, alertCode: 'V62-ALERT', scopeWarehouseId: WH, scopeOwnerId: OWNER,
      silenceFrom: from, silenceTo: to, reason: '计划内维护静默窗口'
    }, '静默创建幂等回放');
    eq(silReplay.replayed, true, '静默回放 replayed=true');
    eq(silReplay.id, sil.id, '回放返回同一窗口');
    eq(num(`SELECT COUNT(*) FROM wms_alert_silence WHERE request_id = '${reqSil}'`), 1, '数据库静默窗口仅 1 行');

    await fail('POST', '/wms_inventory/v62/silence/create', {
      requestId: rid('sil-badtime'), alertCode: 'V62-ALERT', silenceFrom: to, silenceTo: from, reason: '倒挂时间'
    }, 40000, '起止时间倒挂被拒', 'silenceTo 必须晚于 silenceFrom');
    await fail('POST', '/wms_inventory/v62/silence/create', {
      requestId: rid('sil-noreason'), silenceFrom: from, silenceTo: to
    }, 40000, '缺静默理由被拒', 'reason 必填');

    const eff = await api('POST', '/wms_inventory/v62/silence/effective', {
      alertCode: 'V62-ALERT', warehouseId: WH, ownerId: OWNER
    }, '静默生效判定（命中）');
    eq(eff.silenced, true, '命中静默窗口');
    ok(eff.matchedCount >= 1, 'matchedCount >= 1');
    eq(eff.windows[0].id, sil.id, '命中本夹具窗口');
    const effOtherWh = await api('POST', '/wms_inventory/v62/silence/effective', {
      alertCode: 'V62-ALERT', warehouseId: 4101, ownerId: OWNER
    }, '静默生效判定（其他仓库不命中）');
    eq(effOtherWh.silenced, false, '其他仓库不命中静默');
    const effWildcard = await api('POST', '/wms_inventory/v62/silence/effective', {
      alertCode: 'OTHER-ALERT', warehouseId: WH, ownerId: OWNER
    }, '静默生效判定（其他告警码不命中）');
    eq(effWildcard.silenced, false, '其他告警码不命中静默');

    const sp = await api('POST', '/wms_inventory/v62/silence/page', { activeOnly: 1, alertCode: 'V62-ALERT' });
    ok(sp.records.some(r => r.id === sil.id), 'activeOnly 分页含当前窗口');
    const rev = await api('POST', '/wms_inventory/v62/silence/revoke', {
      requestId: rid('sil-revoke'), id: sil.id
    }, '撤销静默窗口');
    eq(rev.status, 'CANCELLED', '撤销后状态 CANCELLED');
    eq(num(`SELECT COUNT(*) FROM wms_alert_silence WHERE id = ${sil.id} AND status = 'CANCELLED'`), 1, '数据库静默已撤销');
    await fail('POST', '/wms_inventory/v62/silence/revoke', {
      requestId: rid('sil-revoke-again'), id: sil.id
    }, 40000, '重复撤销被拒', '静默窗口状态不允许撤销');
    const effAfter = await api('POST', '/wms_inventory/v62/silence/effective', {
      alertCode: 'V62-ALERT', warehouseId: WH, ownerId: OWNER
    }, '撤销后生效判定');
    eq(effAfter.silenced, false, '撤销后不再静默');
  });

  await step('F-06 告警确认/升级/关闭集中状态机', async () => {
    const ap = await api('POST', '/wms_inventory/v62/alert/page', { status: 'OPEN', pageNum: 1, pageSize: 50 });
    const mine = ap.records.filter(r => String(r.eventNo).startsWith(`${P}-AE`));
    eq(mine.length, 2, '告警分页筛出夹具 2 条 OPEN 告警');
    const a1 = mine.find(r => r.eventNo === ALERT_EVENT_NOS[0]);
    eq(a1.level, 'CRITICAL', '告警级别 CRITICAL');
    eq(JSON.stringify(a1.allowedActions), JSON.stringify(['ACK']), 'OPEN 仅允许 ACK');
    const detail = await api('GET', `/wms_inventory/v62/alert/detail?id=${ALERT_ID1}`);
    eq(detail.status, 'OPEN', '告警详情 OPEN');
    eq(detail.silenced, false, '静默已撤销，告警未静默');

    await fail('POST', '/wms_inventory/v62/alert/action', {
      requestId: rid('alert-bad1'), alertId: ALERT_ID1, action: 'ESCALATE'
    }, 40000, 'OPEN→ESCALATE 非法跃迁被拒', '非法告警状态跃迁');
    await fail('POST', '/wms_inventory/v62/alert/action', {
      requestId: rid('alert-bad2'), alertId: ALERT_ID3, action: 'ACK'
    }, 40000, 'CLOSED→ACK 非法跃迁被拒', '非法告警状态跃迁');
    await fail('POST', '/wms_inventory/v62/alert/action', {
      requestId: rid('alert-bad3'), alertId: ALERT_ID1, action: 'INVALID'
    }, 40000, '非法动作被拒', 'action(ACK/ESCALATE/CLOSE) 必填');
    await fail('POST', '/wms_inventory/v62/alert/action', {
      alertId: ALERT_ID1, action: 'ACK'
    }, 40000, '缺 requestId 被拒', 'requestId 必填');

    const reqAck = rid('alert-ack');
    const ack = await api('POST', '/wms_inventory/v62/alert/action', {
      requestId: reqAck, alertId: ALERT_ID1, action: 'ACK', reason: '已确认链路超时'
    }, 'OPEN→ACK 确认');
    eq(ack.fromStatus, 'OPEN', '确认前状态 OPEN');
    eq(ack.toStatus, 'ACK', '确认后状态 ACK');
    eq(num(`SELECT COUNT(*) FROM wms_request_log WHERE request_id = '${reqAck}' AND result_json IS NOT NULL`), 1, '确认幂等键完成记账');
    const ackReplay = await api('POST', '/wms_inventory/v62/alert/action', {
      requestId: reqAck, alertId: ALERT_ID1, action: 'ACK'
    }, '确认幂等回放');
    eq(ackReplay.replayed, true, '确认回放 replayed=true');
    eq(num(`SELECT COUNT(*) FROM wms_escalation_log WHERE biz_id = ${ALERT_ID1}`), 0, '确认不写升级日志');

    const escBefore = num(`SELECT COUNT(*) FROM wms_escalation_log WHERE biz_id = ${ALERT_ID1}`);
    const esc = await api('POST', '/wms_inventory/v62/alert/action', {
      requestId: rid('alert-esc'), alertId: ALERT_ID1, action: 'ESCALATE', reason: '超过 15 分钟未恢复，升级主管'
    }, 'ACK→ESCALATED 升级');
    eq(esc.toStatus, 'ESCALATED', '升级后状态 ESCALATED');
    eq(num(`SELECT COUNT(*) FROM wms_escalation_log WHERE biz_id = ${ALERT_ID1}`), escBefore + 1, '升级追加只追加升级日志');
    eq(num(`SELECT COUNT(*) FROM wms_alert_event WHERE id = ${ALERT_ID1} AND status = 'ESCALATED'`), 1, '条件 UPDATE 影响行数=1');

    const reAck = await api('POST', '/wms_inventory/v62/alert/action', {
      requestId: rid('alert-reack'), alertId: ALERT_ID1, action: 'ACK', reason: '主管已接手'
    }, 'ESCALATED→ACK 再确认');
    eq(reAck.toStatus, 'ACK', '再确认后状态 ACK');
    const closed = await api('POST', '/wms_inventory/v62/alert/action', {
      requestId: rid('alert-close'), alertId: ALERT_ID1, action: 'CLOSE', reason: '链路恢复'
    }, 'ACK→CLOSED 关闭');
    eq(closed.toStatus, 'CLOSED', '关闭后状态 CLOSED');
    eq(num(`SELECT COUNT(*) FROM wms_alert_event WHERE id = ${ALERT_ID1} AND status = 'CLOSED'`), 1, '关闭条件 UPDATE 影响行数=1');
    await fail('POST', '/wms_inventory/v62/alert/action', {
      requestId: rid('alert-close2'), alertId: ALERT_ID1, action: 'CLOSE'
    }, 40000, 'CLOSED→CLOSE 非法跃迁被拒', '非法告警状态跃迁');

    const esc2 = await api('POST', '/wms_inventory/v62/alert/action', {
      requestId: rid('alert-ack2'), alertId: ALERT_ID2, action: 'ACK', reason: '确认死信积压'
    }, '第二条告警确认');
    eq(esc2.toStatus, 'ACK', '第二条告警已确认');
    const directClose = await api('POST', '/wms_inventory/v62/alert/action', {
      requestId: rid('alert-escclose'), alertId: ALERT_ID2, action: 'ESCALATE', reason: '积压扩大'
    }, '第二条告警升级');
    eq(directClose.toStatus, 'ESCALATED', '第二条告警已升级');
    const closeFromEsc = await api('POST', '/wms_inventory/v62/alert/action', {
      requestId: rid('alert-escdone'), alertId: ALERT_ID2, action: 'CLOSE', reason: '补偿完成'
    }, 'ESCALATED→CLOSED 直接关闭');
    eq(closeFromEsc.toStatus, 'CLOSED', '已升级告警可直接关闭');
  });

  await step('F-07 服务健康快照与健康分', async () => {
    const h = await api('POST', '/wms_inventory/v62/health/snapshot', {});
    eq(h.dbUp, true, 'DB 连通正常');
    eq(h.status, 'UP', '健康状态 UP');
    ok(Number(h.score) >= 0 && Number(h.score) <= 100, '健康分在 [0,100]');
    ok(['HEALTHY', 'WARN', 'DEGRADED'].includes(h.level), '健康等级中文穷举');
    ok(h.spanTotal >= 4, 'spanTotal 包含夹具跨度');
    ok(Number(h.p95DurationMs) >= 120, 'P95 耗时合理');
    ok(Number(h.errorRatePct) >= 0, '错误率非负');
    ok(Number(h.deadBacklog) >= 0, '死信积压非负');
    ok(Number(h.openAlerts) >= 0, '未闭环告警非负');
    ok(Array.isArray(h.services) && h.services.length > 0, '按服务分组非空');
    includes(h.formula, 'deadBacklog', '健康分公式公开');
    const byWh = await api('POST', '/wms_inventory/v62/health/snapshot', { warehouseId: WH });
    ok(Number(byWh.spanTotal) <= Number(h.spanTotal), '仓库范围收窄健康快照');
  });

  await step('F-08 运维处置工单与只追加处置留痕', async () => {
    const reqTicket = rid('ticket');
    const t = await api('POST', '/wms_inventory/v62/ticket/create', {
      requestId: reqTicket, title: `${P} 死信积压排查`, content: '核验上游单据并交补偿链路',
      priority: 2, warehouseId: WH, ownerId: OWNER, refOrderNo: DLQ_MSG1
    }, '创建运维处置工单');
    eq(t.status, 'OPEN', '工单初始状态 OPEN');
    eq(t.exceptionType, 'OPS_INCIDENT', '工单类型 OPS_INCIDENT');
    eq(typeof t.id, 'string', '工单 id 字符串');
    const tReplay = await api('POST', '/wms_inventory/v62/ticket/create', {
      requestId: reqTicket, title: `${P} 死信积压排查`, content: '核验上游单据并交补偿链路'
    }, '工单创建幂等回放');
    eq(tReplay.replayed, true, '工单回放 replayed=true');
    eq(num(`SELECT COUNT(*) FROM wms_exception_log WHERE exception_id = ${t.id}`), 1, '创建工单写首条 REGISTER 留痕');
    const tp = await api('POST', '/wms_inventory/v62/ticket/page', { status: 'OPEN', title: P });
    ok(tp.records.some(r => r.exceptionNo === t.exceptionNo), '工单分页检索命中');
    const eqBefore = num(`SELECT COUNT(*) FROM wms_exception_log WHERE exception_id = ${t.id}`);
    const reqLog = rid('tlog');
    const lg = await api('POST', '/wms_inventory/v62/ticket/log', {
      requestId: reqLog, ticketId: t.id, action: 'COMMENT', comment: '已登记补偿申请，库存数量未变更'
    }, '追加处置留痕');
    eq(lg.appendOnly, true, '处置留痕只追加标记');
    eq(num(`SELECT COUNT(*) FROM wms_exception_log WHERE exception_id = ${t.id}`), eqBefore + 1, '留痕行数只增 1');
    const lgReplay = await api('POST', '/wms_inventory/v62/ticket/log', {
      requestId: reqLog, ticketId: t.id, action: 'COMMENT', comment: '已登记补偿申请，库存数量未变更'
    }, '处置留痕幂等回放');
    eq(lgReplay.replayed, true, '留痕回放 replayed=true');
    eq(num(`SELECT COUNT(*) FROM wms_exception_log WHERE exception_id = ${t.id}`), eqBefore + 1, '回放不重复追加留痕');
    const lp = await api('POST', '/wms_inventory/v62/ticket/log/page', { ticketId: t.id });
    eq(lp.total, 2, '留痕分页 2 条（REGISTER + COMMENT）');
    await fail('POST', '/wms_inventory/v62/ticket/log', {
      requestId: rid('tlog-bad'), ticketId: 999999999, comment: '不存在工单'
    }, 40400, '不存在工单追加留痕被拒');
    await failStatus(TOK_OP, 'POST', `/wms_inventory/v62/ticket/log/${encodeURIComponent(lg.id)}/delete`, {}, 403, '处置留痕无改删端点');
  });

  await step('F-09 运维看板（P95 / 错误率 / TopN / 积压 / 告警分类）', async () => {
    const d = await api('POST', '/wms_inventory/v62/dashboard/overview', { topN: 5 });
    ok(Number(d.spanTotal) >= 4, '看板 spanTotal');
    ok(Number(d.p95DurationMs) >= 120, '看板 P95 耗时');
    ok(Number(d.errorRatePct) >= 0, '看板错误率');
    ok(Array.isArray(d.slowSqlTopN) && d.slowSqlTopN.length >= 1, '看板慢 SQL TopN');
    ok(Number(d.dlqBacklog) >= 0, '看板死信积压');
    ok(Number(d.replayedTotal) >= 1, '看板重放审计总数');
    eq(Object.keys(d.alertsByLevel).length, 3, '告警按 INFO/WARN/CRITICAL 分类');
    eq(Object.keys(d.alertsByStatus).length, 4, '告警按 OPEN/ACK/ESCALATED/CLOSED 分类');
    ok(Number(d.activeSilenceCount) >= 0, '看板生效静默数');
    ok(Number(d.openTicketCount) >= 1, '看板未关闭工单数');
    ok(Number(d.healthScore) >= 0 && Number(d.healthScore) <= 100, '看板健康分');
    eq(d.readonly, true, '看板只读标记');
  });

  await step('F-10 只读 CSV 导出', async () => {
    const exportLogBefore = num(`SELECT COUNT(*) FROM wms_report_export_log`);
    for (const kind of ['TRACE', 'SLOW_SQL', 'DLQ', 'REPLAY', 'ALERT', 'SILENCE', 'TICKET', 'TICKET_LOG']) {
      const r = await api('POST', '/wms_inventory/v62/export/csv', { kind, limit: 500 });
      eq(r.kind, kind, `CSV kind=${kind}`);
      ok(r.csv.startsWith('\uFEFF'), `CSV ${kind} 含 UTF-8 BOM`);
      ok(Array.isArray(r.header) && r.header.length > 0, `CSV ${kind} 表头非空`);
      ok(Number(r.rowCount) >= 0, `CSV ${kind} 行数非负`);
      ok(String(r.fileName).startsWith('V62-' + kind.toLowerCase()), `CSV ${kind} 文件名口径`);
      eq(r.readonly, true, `CSV ${kind} 只读标记`);
      if (kind === 'TRACE') includes(r.csv, TRACE_ID, 'TRACE CSV 含夹具链路');
      if (kind === 'REPLAY') includes(r.csv, DLQ_MSG1, 'REPLAY CSV 含夹具重放记录');
    }
    eq(num(`SELECT COUNT(*) FROM wms_report_export_log`), exportLogBefore, '只读 CSV 导出零写库');
    await fail('POST', '/wms_inventory/v62/export/csv', { kind: 'INVENTORY' }, 40000, '非法导出 kind 被拒', 'kind 不在允许范围');
  });

  await step('F-11 越权守卫与库存不变量 + 清理复核', async () => {
    // 查询越权 403
    await failAs(TOK_OP, 'POST', '/wms_inventory/v62/trace/span/page', { warehouseId: BAD_WH }, 403,
      'operator1 查越权仓库 span 被拒', '无权访问该仓库');
    await failAs(TOK_OP, 'POST', '/wms_inventory/v62/export/csv', { kind: 'TRACE', warehouseId: BAD_WH }, 403,
      'operator1 查越权仓库导出被拒', '无权访问该仓库');
    await failAs(TOK_OWNER, 'POST', '/wms_inventory/v62/dlq/page', { ownerId: OWNER }, 403,
      'owner_a 查越权货主死信被拒', '无权访问该货主');
    // 写越权 40001
    await failAs(TOK_OP, 'POST', '/wms_inventory/v62/trace/span/save', {
      requestId: rid('deny-wh'), traceId: `${P}-DENY`, spanId: `${P}-DENY-S`,
      service: 'wms-inventory', method: 'GET', path: '/x', durationMs: 1, warehouseId: BAD_WH
    }, 40001, 'operator1 写越权仓库 span 被拒', '无权操作该仓库');
    await failAs(TOK_OWNER, 'POST', '/wms_inventory/v62/silence/create', {
      requestId: rid('deny-owner'), alertCode: 'V62-ALERT', scopeWarehouseId: WH, scopeOwnerId: OWNER,
      silenceFrom: '2027-01-02 10:00:00', silenceTo: '2027-01-02 11:00:00', reason: '越权静默'
    }, 40001, 'owner_a 写越权货主静默被拒', '无权访问该货主');
    await failAs(TOK_OWNER, 'POST', '/wms_inventory/v62/alert/action', {
      requestId: rid('deny-alert'), alertId: ALERT_ID1, action: 'ACK', ownerId: OWNER
    }, 40001, 'owner_a 写越权货主告警被拒', '无权访问该货主');
    // 幂等失败清占位：被拒的 requestId 不应残留 wms_request_log
    eq(num(`SELECT COUNT(*) FROM wms_warehouse.wms_request_log WHERE request_id LIKE '${P}-deny-%'`), 0,
      '写越权失败手工清除幂等占位');

    // 硬不变量：库存数量零变更
    eq(sqlOne(`SELECT COALESCE(SUM(qty_on_hand),0) FROM ${INV_DB}.wms_inventory`), INV_HAND_BEFORE, '库存 qty_on_hand 总量零变更');
    eq(sqlOne(`SELECT COALESCE(SUM(qty_allocated),0) FROM ${INV_DB}.wms_inventory`), INV_ALLOC_BEFORE, '库存 qty_allocated 总量零变更');

    cleanup();
    const counts = [
      ['wms_trace_span', `SELECT COUNT(*) FROM wms_trace_span WHERE trace_id LIKE '${P}-%'`],
      ['wms_slow_sql_log', `SELECT COUNT(*) FROM wms_slow_sql_log WHERE sql_hash LIKE '${P}-%'`],
      ['wms_dlq_replay', `SELECT COUNT(*) FROM wms_dlq_replay WHERE message_id LIKE '${P}-%'`],
      ['wms_alert_silence', `SELECT COUNT(*) FROM wms_alert_silence WHERE alert_code LIKE '${P}-%' OR request_id LIKE '${P}-%'`],
      ['wms_dead_letter', `SELECT COUNT(*) FROM wms_dead_letter WHERE message_no LIKE '${P}-%'`],
      ['wms_alert_event', `SELECT COUNT(*) FROM wms_alert_event WHERE event_no LIKE '${P}-%'`],
      ['wms_alert_rule', `SELECT COUNT(*) FROM wms_alert_rule WHERE rule_code LIKE '${P}-%'`],
      ['wms_escalation_log', `SELECT COUNT(*) FROM wms_escalation_log WHERE biz_no LIKE '${P}-%'`],
      ['wms_exception_order', `SELECT COUNT(*) FROM wms_exception_order WHERE exception_no LIKE '${P}-%'`],
      ['wms_exception_log', `SELECT COUNT(*) FROM wms_exception_log WHERE exception_id IN (SELECT id FROM wms_exception_order WHERE exception_no LIKE '${P}-%')`],
      ['sys_dict_data', `SELECT COUNT(*) FROM sys_dict_data WHERE dict_code = 'wms_v62_slow_sql_threshold' AND dict_value LIKE '${P}-%'`],
      ['sys_user', `SELECT COUNT(*) FROM sys_user WHERE username = '${escapeSql(TRACEONLY_USER)}'`],
      ['sys_role', `SELECT COUNT(*) FROM sys_role WHERE id = ${TRACEONLY_ROLE_ID}`],
      ['wms_warehouse.wms_request_log', `SELECT COUNT(*) FROM wms_warehouse.wms_request_log WHERE request_id LIKE '${P}-%'`],
      [`${INV_DB}.wms_request_log`, `SELECT COUNT(*) FROM ${INV_DB}.wms_request_log WHERE request_id LIKE '${P}-%'`],
      ['sys_session', `SELECT COUNT(*) FROM sys_session WHERE token LIKE 'v62-${RUN}-%'`]
    ];
    for (const [name, q] of counts) eq(sqlRaw(q).trim(), '0', `清理后 ${name} 归零`);
  });

  console.log(`\nV6.2 结果：${checks}/${checks} 断言通过`);
  process.exit(0);
}

mainRun().catch((e) => {
  console.error(`\nV6.2 失败：${e.message}`);
  try { cleanup(); } catch { /* ignore */ }
  process.exit(1);
});
