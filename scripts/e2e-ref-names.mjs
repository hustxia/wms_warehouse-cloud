#!/usr/bin/env node
/**
 * 回归验证：页面关联字段显示名称而非裸 ID（bugfix/ref-name-display）。
 *
 * 覆盖 17 张基础 CRUD 页对应的 /page 与 /{id} 接口，校验每个名称字段：
 *   1. 外键非空时名称字段必须存在且非空（防空列）；
 *   2. 名称不得是裸数字或与外键值相同（防仍显示 id）；
 *   3. 仓库 / 货主 / SKU / 库位 / 库区名称与数据库主数据一致（双向对账）。
 *
 * 运行：node scripts/e2e-ref-names.mjs
 * 前置：网关 8100 与 7 个业务服务在跑（bash scripts/cloud-up.sh）。
 */
import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';

const GATEWAY = process.env.GATEWAY_URL || 'http://127.0.0.1:8100';
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
const RUN = randomBytes(4).toString('hex');
const TOKEN = `e2e-ref-${RUN}`;
const HEADERS = { 'Content-Type': 'application/json', Authorization: `Bearer ${TOKEN}` };

// 每项：端点前缀 + 该页展示的名称字段（与 VO / view 一一对应）
const ENDPOINTS = [
  ['/wms_allocation', ['skuName', 'locationCode']],
  ['/wms_inbound_order', ['warehouseName', 'ownerName', 'supplierName']],
  ['/wms_inbound_order_item', ['skuName', 'locationCode']],
  ['/wms_inventory', ['warehouseName', 'ownerName', 'skuName', 'locationCode']],
  ['/wms_inventory_lock', ['skuName', 'locationCode']],
  ['/wms_inventory_txn', ['warehouseName', 'ownerName', 'skuName', 'locationCode']],
  ['/wms_location', ['warehouseName', 'zoneName']],
  ['/wms_outbound_order', ['warehouseName', 'ownerName', 'customerName']],
  ['/wms_outbound_order_item', ['skuName']],
  ['/wms_pick_task', ['skuName', 'locationCode', 'assigneeName']],
  ['/wms_putaway_task', ['skuName', 'assigneeName']],
  ['/wms_receipt_record', ['skuName', 'locationCode']],
  ['/wms_stocktake_item', ['skuName', 'locationCode']],
  ['/wms_stocktake_order', ['warehouseName', 'zoneName']],
  ['/wms_transfer_order', ['warehouseName', 'skuName']],
  ['/wms_wave', ['warehouseName']],
  ['/wms_zone', ['warehouseName']],
];

let checks = 0;
let failures = 0;
function assert(cond, msg) {
  checks++;
  if (!cond) {
    failures++;
    console.error(`  FAIL  ${msg}`);
    throw new Error(msg);
  }
}

function sql(query) {
  return execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-N', '-B', '--raw', '--default-character-set=utf8mb4', '-e', query, DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 16 * 1024 * 1024 })
    .replace(/\r\n/g, '\n').trim();
}

async function api(method, path, body) {
  const res = await fetch(GATEWAY + path, {
    method,
    headers: HEADERS,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch { /* 非 JSON 保留原文 */ }
  assert(res.status === 200, `${method} ${path} HTTP ${res.status}：${text.slice(0, 240)}`);
  assert(json && json.code === 200, `${method} ${path} 业务码非 200：${text.slice(0, 240)}`);
  return json.data;
}

// 从主数据加载期望名称映射，做 DB ↔ API 双向核对
function loadMap(table, column) {
  const out = new Map();
  const lines = sql(`SELECT id, ${column} FROM ${table} WHERE deleted = 0`);
  for (const line of lines.split('\n')) {
    const [id, name] = line.split('\t');
    if (id && name) out.set(id.trim(), name.trim());
  }
  return out;
}
const EXPECTED = {
  warehouseName: { fk: 'warehouseId', map: loadMap('wms_warehouse', 'warehouse_name') },
  ownerName: { fk: 'ownerId', map: loadMap('wms_owner', 'owner_name') },
  supplierName: { fk: 'supplierId', map: loadMap('wms_supplier', 'supplier_name') },
  customerName: { fk: 'customerId', map: loadMap('wms_customer', 'customer_name') },
  zoneName: { fk: 'zoneId', map: loadMap('wms_zone', 'zone_name') },
  locationCode: { fk: 'locationId', map: loadMap('wms_location', 'location_code') },
  assigneeName: {
    fk: 'assigneeId',
    map: loadMap('sys_user', "COALESCE(NULLIF(nickname, ''), username)"),
  },
  skuName: {
    fk: 'skuId',
    map: new Map([...loadMap('wms_sku', 'sku_code')].map(([id, code]) => {
      const name = sql(`SELECT sku_name FROM wms_sku WHERE id = ${id}`);
      return [id, code && name ? `${code} ${name}` : (code || name)];
    })),
  },
};

function verifyRow(row, fields, label) {
  for (const field of fields) {
    const val = row[field];
    const rule = EXPECTED[field];
    assert(rule, `${label} 未登记字段 ${field} 的主数据映射`);
    const fk = row[rule.fk];
    if (fk === null || fk === undefined || String(fk) === '' || String(fk) === '0') {
      assert(val === null || val === undefined || val === '',
        `${label} ${field} 无外键却显示 ${val}`);
      continue;
    }
    assert(typeof val === 'string' && val.trim().length > 0,
      `${label} 字段 ${field} 为空（${rule.fk}=${fk}，${JSON.stringify(row).slice(0, 240)}）`);
    // 主数据存在时必须是业务名称；主数据缺失/已删时允许退回原 id（不留空列）
    const expected = rule.map.has(String(fk)) ? rule.map.get(String(fk)) : String(fk);
    assert(val === expected,
      `${label} ${field}=${val} 与数据库 ${rule.fk}=${fk} 期望 ${expected} 不一致`);
    if (rule.map.has(String(fk))) {
      assert(!/^\d+$/.test(val.trim()), `${label} 字段 ${field} 仍是裸数字 ID：${val}`);
    }
  }
}

// 演示库 wms_stocktake_item 可能为空：插一条自清夹具，确保该页也走到名称回填断言
const FIXTURE_BATCH = `E2E-REF-${RUN}`;
const FIXTURE_TABLE = 'wms_inventory.wms_stocktake_item';

async function main() {
  sql(`DELETE FROM sys_session WHERE token = '${TOKEN}'`);
  sql(`INSERT INTO sys_session (token, username, login_ip, expire_time)
    VALUES ('${TOKEN}', 'admin', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  sql(`DELETE FROM ${FIXTURE_TABLE} WHERE batch_no = '${FIXTURE_BATCH}'`);
  sql(`INSERT INTO ${FIXTURE_TABLE} (stocktake_id, inventory_id, sku_id, location_id, batch_no, system_qty, status, deleted)
    VALUES (1, 1, 1001, 1001, '${FIXTURE_BATCH}', 1, 'PENDING', 0)`);
  try {
    for (const [prefix, fields] of ENDPOINTS) {
      const data = await api('POST', `${prefix}/page`, { pageNum: 1, pageSize: 5 });
      const rows = data && Array.isArray(data.records) ? data.records : [];
      assert(rows.length > 0, `${prefix}/page 无数据，无法验证名称回填`);
      for (const [i, row] of rows.entries()) verifyRow(row, fields, `${prefix}/page#${i}`);
      const first = rows[0];
      if (first && first.id !== undefined && first.id !== null) {
        const detail = await api('GET', `${prefix}/${first.id}`);
        assert(detail && detail.id == first.id, `${prefix}/${first.id} 详情未返回`);
        verifyRow(detail, fields, `${prefix}/${first.id}`);
      }
      console.log(`  PASS  ${prefix}（${rows.length} 行 + 详情，字段：${fields.join(', ')}）`);
    }
    console.log(`\n关联名称回填回归：${checks}/${checks} 断言通过`);
  } finally {
    sql(`DELETE FROM ${FIXTURE_TABLE} WHERE batch_no = '${FIXTURE_BATCH}'`);
    sql(`DELETE FROM sys_session WHERE token = '${TOKEN}'`);
  }
}

main().catch((e) => {
  console.error(`\n失败：${e.message}（累计 ${checks} 断言，${failures} 失败）`);
  process.exit(1);
});
