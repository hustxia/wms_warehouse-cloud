#!/usr/bin/env node
/**
 * WMS V8.1 单据级追溯与全链路查询端到端验证（只读，自建临时会话自清）。
 *
 * 覆盖：元数据口径、fail-closed 权限、入库 5 节点与出库 6 节点定义、
 * 链路响应公共结构、时间窗/条数上限、空集语义（不存在与越权同口径）、
 * 流水分页可选 refOrderNo/txnType 过滤、批次正向追溯与召回导出复用、
 * 全程零库存写入。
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
const P = `V81-TRACE-${RUN}`;

const IN_ORDER = 'WMS_IN202600001';
const OUT_ORDER = 'WMS_OU202600001';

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
function sqlInv(q) { return sqlRaw(q.replace(/\bwms_inventory_txn\b/g, `${INV_DB}.wms_inventory_txn`).replace(/\bwms_inventory\b(?!\.)/g, `${INV_DB}.wms_inventory`)); }
function sqlOne(q) {
  const lines = sqlRaw(q).trim().split('\n').filter(Boolean);
  return lines.length ? lines[0].trim() : '';
}
const invTxnCount = () => Number(sqlInv('SELECT COUNT(*) FROM wms_inventory_txn').trim() || 0);
const invOnHandSum = () => Number(sqlInv('SELECT COALESCE(SUM(qty_on_hand),0) FROM wms_inventory').trim() || 0);

async function raw(method, path, body, tok) {
  const ctrl = new AbortController();
  const t = setTimeout(() => ctrl.abort(), 25000);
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
  eq(r.json && r.json.code, 200, `${label || path} 业务码 200：${r.text.slice(0, 220)}`);
  return r.json.data;
}
async function fail(tok, method, path, body, code, label, msgPart) {
  const r = await raw(method, path, body, tok);
  eq(r.status, 200, `${label || path} HTTP 200（业务异常契约）`);
  eq(r.json && r.json.code, code, `${label || path} 业务码：${r.text.slice(0, 220)}`);
  if (msgPart) includes(r.json.msg, msgPart, `${label || path} 提示`);
  return r.json;
}

async function failStatus(tok, method, path, body, status, label) {
  const r = await raw(method, path, body, tok);
  eq(r.status, status, `${label} HTTP 状态码：${r.text.slice(0, 160)}`);
}

function issueToken(username, tag) {
  const token = `${P}-${tag}`;
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${token}', '${username}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  return token;
}
function cleanup() {
  sqlRaw(`DELETE FROM sys_session WHERE token LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM sys_user_role WHERE user_id = 8109002`);
  sqlRaw(`DELETE FROM sys_user WHERE (id = 8109001 AND username = '${P}-noperm')
          OR (id = 8109002 AND username = '${P}-op')`);
}
async function step(name, fn) {
  process.stdout.write(`\n[${name}]\n`);
  await fn();
  console.log(`  通过，累计断言 ${checks}`);
}

async function main() {
  console.log(`V8.1 单据级追溯 e2e START run=${RUN}`);
  try {
    TOKEN = issueToken('admin', 'admin');
    sqlRaw(`INSERT IGNORE INTO sys_user (id, username, nickname, password, deleted) VALUES
           (8109001, '${P}-noperm', '无权限账号', 'x', 0),
           (8109002, '${P}-op', '受限范围账号', 'x', 0)`);
    sqlRaw(`INSERT IGNORE INTO sys_user_role (user_id, role_id) VALUES (8109002, 2)`);
    TOK_NOP = issueToken(`${P}-noperm`, 'noperm');
    TOK_OP = issueToken(`${P}-op`, 'op');

    const txnBefore = invTxnCount();
    const onHandBefore = invOnHandSum();

    await step('T-01 元数据与权限 fail-closed', async () => {
      const meta = await api('GET', '/wms_inventory/v81/meta', undefined, 'V8.1 元数据');
      eq(meta.version, 'V8.1', '版本标识');
      eq(meta.readOnly, true, 'readOnly 恒 true');
      eq(meta.inventoryWrites, 0, 'inventoryWrites 恒 0');
      includes(meta.caliber, '只读聚合', '口径文案');
      eq(meta.nodeDefinitions.inbound.length, 5, '入库链 5 节点定义');
      eq(meta.nodeDefinitions.outbound.length, 6, '出库链 6 节点定义');
      eq(meta.limits.defaultWindowDays, 90, '默认时间窗 90 天');
      eq(meta.limits.maxWindowDays, 180, '时间窗硬上限 180 天');
      eq(meta.limits.defaultMaxNodes, 500, '默认节点上限 500');
      eq(meta.limits.maxNodesCap, 2000, '节点上限 2000');
      eq(meta.limits.snPerNode, 100, '单节点 SN 上限 100');
      ok(meta.sourceTables.length >= 16, `sourceTables 至少 16 张（实际 ${meta.sourceTables.length}）`);
      eq(meta.permissions.meta, 'wms:v8.1:trace', 'meta 权限点');
      eq(meta.permissions.inbound, 'wms:v8.1:inbound', 'inbound 权限点');
      eq(meta.permissions.outbound, 'wms:v8.1:outbound', 'outbound 权限点');
      eq(meta.txnPageFilters.length, 2, '流水分页新增两个可选过滤说明');
      eq(meta.txnPageFilters[0].field, 'refOrderNo', '过滤字段 refOrderNo');
      eq(meta.txnPageFilters[1].field, 'txnType', '过滤字段 txnType');
      eq(meta.currentUser, 'admin', '当前用户');
      ok(meta.today && /^\d{4}-\d{2}-\d{2}/.test(String(meta.today)), '服务端今日格式');
      await failStatus(TOK_NOP, 'GET', '/wms_inventory/v81/meta', undefined, 403, '无权限用户读 meta');
      await failStatus(TOK_NOP, 'POST', '/wms_inventory/v81/trace/inbound', { inboundOrderNo: IN_ORDER }, 403, '无权限用户读入库链');
    });

    await step('T-02 入库链路（5 节点口径与只读）', async () => {
      const t = await api('POST', '/wms_inventory/v81/trace/inbound', { inboundOrderNo: IN_ORDER }, '入库链路');
      eq(t.orderType, 'INBOUND', 'orderType');
      eq(t.orderNo, IN_ORDER, 'orderNo');
      eq(t.readOnly, true, 'readOnly');
      eq(t.inventoryWrites, 0, 'inventoryWrites');
      includes(t.caliber, '只读聚合', 'caliber');
      eq(t.windowDays, 90, '默认时间窗');
      ok(t.windowStart && /^\d{4}-\d{2}-\d{2}/.test(String(t.windowStart)), 'windowStart 存在');
      eq(t.maxNodes, 500, '默认 maxNodes');
      eq(t.nodeCount, t.nodes.length, 'nodeCount 与 nodes 一致');
      ok(t.nodeCount >= 1, `入库链至少 1 个节点（实际 ${t.nodeCount}）`);
      ok(Array.isArray(t.nodeTypes) && t.nodeTypes.length >= 1, 'nodeTypes 非空');
      ok(Array.isArray(t.batchNos), 'batchNos 数组');
      ok(t.nodes.every(n => n.nodeType && n.nodeLabel && n.seq > 0), '节点结构含 seq/nodeType/nodeLabel');
      ok(t.nodes.every(n => n.detail && typeof n.detail === 'object'), '节点 detail 为结构化对象（前端拼中文标签=值）');
      ok(t.sourceTables.length >= 16, 'sourceTables 同口径');
      eq(t.emptyReason, null, '有单据时 emptyReason 为 null');
    });

    await step('T-03 出库链路（6 节点口径与只读）', async () => {
      const t = await api('POST', '/wms_inventory/v81/trace/outbound', { outboundOrderNo: OUT_ORDER }, '出库链路');
      eq(t.orderType, 'OUTBOUND', 'orderType');
      eq(t.orderNo, OUT_ORDER, 'orderNo');
      eq(t.readOnly, true, 'readOnly');
      eq(t.inventoryWrites, 0, 'inventoryWrites');
      eq(t.windowDays, 90, '默认时间窗');
      eq(t.maxNodes, 500, '默认 maxNodes');
      eq(t.nodeCount, t.nodes.length, 'nodeCount 一致');
      ok(t.nodeCount >= 1, `出库链至少 1 个节点（实际 ${t.nodeCount}）`);
      ok(t.nodes.every(n => n.nodeType && n.nodeLabel && n.seq > 0), '节点结构完整');
      eq(t.emptyReason, null, '有单据时 emptyReason 为 null');
    });

    await step('T-04 参数校验与空集语义', async () => {
      await fail(TOKEN, 'POST', '/wms_inventory/v81/trace/inbound', {}, 40000, '缺入库单号', '入库单号不能为空');
      await fail(TOKEN, 'POST', '/wms_inventory/v81/trace/outbound', {}, 40000, '缺出库单号', '出库单号不能为空');
      await fail(TOKEN, 'POST', '/wms_inventory/v81/trace/inbound',
        { inboundOrderNo: IN_ORDER, windowDays: 0 }, 40000, '时间窗下界', '1~180');
      await fail(TOKEN, 'POST', '/wms_inventory/v81/trace/inbound',
        { inboundOrderNo: IN_ORDER, windowDays: 181 }, 40000, '时间窗上界', '1~180');
      await fail(TOKEN, 'POST', '/wms_inventory/v81/trace/outbound',
        { outboundOrderNo: OUT_ORDER, maxNodes: 0 }, 40000, 'maxNodes 下界', '1~2000');
      await fail(TOKEN, 'POST', '/wms_inventory/v81/trace/outbound',
        { outboundOrderNo: OUT_ORDER, maxNodes: 2001 }, 40000, 'maxNodes 上界', '1~2000');

      const miss = await api('POST', '/wms_inventory/v81/trace/inbound',
        { inboundOrderNo: 'V81-NOT-EXIST-ORDER' }, '不存在单据');
      eq(miss.nodeCount, 0, '不存在单据 nodeCount=0');
      eq(miss.nodes.length, 0, '不存在单据 nodes=[]');
      includes(miss.emptyReason, '入库单不存在或无权访问', '不存在与越权同口径');
      eq(miss.inventoryWrites, 0, '空集也只读');

      // 走受限账号验证越权空集（admin 不受数据范围守卫）
      const op = await raw('POST', '/wms_inventory/v81/trace/inbound',
        { inboundOrderNo: IN_ORDER, ownerId: 999999991 }, TOK_OP);
      eq(op.json && op.json.code, 200, '越权查询不报错（返回空集契约）');
      eq(op.json.data.nodeCount, 0, '越权货主返回空集');
      includes(op.json.data.emptyReason, '入库单不存在或无权访问', '越权空集文案');
      eq(op.json.data.inventoryWrites, 0, '越权查询零写入');
    });

    await step('T-05 流水分页可选过滤与复用追溯端点', async () => {
      const base = await api('POST', '/wms_inventory_txn/page', { pageNum: 1, pageSize: 20 }, '流水分页基线');
      ok(base.records && base.records.length > 0, '基线流水非空');
      const row = base.records[0];
      const byRef = await api('POST', '/wms_inventory_txn/page',
        { pageNum: 1, pageSize: 20, refOrderNo: row.refOrderNo }, '按 refOrderNo 过滤');
      ok(byRef.records.length > 0, '按单据号过滤命中');
      ok(byRef.records.every(r => String(r.refOrderNo) === String(row.refOrderNo)), '过滤结果单据号精确匹配');
      const byType = await api('POST', '/wms_inventory_txn/page',
        { pageNum: 1, pageSize: 20, txnType: row.txnType }, '按 txnType 过滤');
      ok(byType.records.length > 0, '按作业类型过滤命中');
      ok(byType.records.every(r => String(r.txnType) === String(row.txnType)), '过滤结果作业类型精确匹配');
      const both = await api('POST', '/wms_inventory_txn/page',
        { pageNum: 1, pageSize: 20, refOrderNo: row.refOrderNo, txnType: row.txnType }, '双条件过滤');
      ok(both.records.length > 0 && both.records.every(r =>
        String(r.refOrderNo) === String(row.refOrderNo) && String(r.txnType) === String(row.txnType)), '双条件同时生效');
      const blank = await api('POST', '/wms_inventory_txn/page',
        { pageNum: 1, pageSize: 20, refOrderNo: '  ', txnType: '' }, '空白入参不过滤');
      eq(blank.total, base.total, '空白过滤语义与不传一致');

      const fwd = await raw('POST', '/wms_inventory/v4/trace/forward',
        { ownerId: row.ownerId, batchNo: row.batchNo || '' }, TOKEN);
      eq(fwd.status, 200, 'V4 批次正向追溯端点复用可达');
      eq(fwd.json && fwd.json.code, 200, '批次正向追溯业务成功');
    });

    await step('T-06 全程零库存写入', async () => {
      eq(invTxnCount(), txnBefore, 'wms_inventory_txn 行数不变');
      eq(invOnHandSum(), onHandBefore, '库存现有量合计不变');
    });

    console.log(`\nV8.1 结果：${checks}/${checks} 断言全部通过`);
  } catch (e) {
    console.error(`\nV8.1 失败：${e.message}（累计断言 ${checks}）`);
    process.exitCode = 1;
  } finally {
    cleanup();
  }
}

main();
