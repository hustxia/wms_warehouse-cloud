#!/usr/bin/env node
/**
 * WMS V1.0 微服务版端到端闭环验证（S8）。
 *
 * 前置：Nacos 8848 + wms-system/master/inbound/outbound/inventory/gateway 六个服务已启动
 *       （见 scripts/cloud-up.sh）。数据库 wms_warehouse 已灌 V1.0 seed。
 *
 * 运行：node scripts/e2e-cloud.mjs            # 跑完自动恢复 seed 现场
 *       node scripts/e2e-cloud.mjs --keep     # 保留结果，便于人工查库
 *
 * 设计要点：
 * 1. 只用 V1.0 seed 的 1001 号入库单/出库单与 3 行库存，开始前把这几行重置回初始值，
 *    其余演示数据一律不碰；因此脚本可反复运行，结果稳定。
 * 2. 登录接口的验证码是图形算术题，自动化不可解，所以按集成测试同构方式直接向
 *    sys_session 插一条 admin 会话；AuthContextFilter / PermissionChecker 全链路仍是真实的。
 * 3. 所有断言走 HTTP（网关）+ 数据库双向核对，不靠「接口返回 200」就算通过。
 */
import { execFileSync } from 'node:child_process';
import { createHmac, randomBytes } from 'node:crypto';
import { writeFileSync } from 'node:fs';

const GATEWAY = process.env.GATEWAY_URL || 'http://127.0.0.1:8100';
const INVENTORY_DIRECT = process.env.INVENTORY_URL || 'http://127.0.0.1:8145';
// V3.3：内部回传投递只在内网（网关不路由 /internal/**），e2e 直连出库服务
const OUTBOUND_DIRECT = process.env.OUTBOUND_URL || 'http://127.0.0.1:8144';
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
// V2.0 F-02：库存域独立库。库存域 7 张表已搬到 wms_inventory，e2e 仍从主库连接，
// 执行前把库存域表名限定成 `wms_inventory.<表>`，不改各条 SQL 的写法。
const INV_DB = process.env.INV_DB || 'wms_inventory';
const INV_TABLES = ['wms_inventory_txn', 'wms_inventory_lock', 'wms_allocation',
  'wms_stocktake_order', 'wms_stocktake_item', 'wms_transfer_order', 'wms_inventory'];
function qualifyInv(query) {
  let out = String(query);
  for (const t of [...INV_TABLES].sort((a, b) => b.length - a.length)) {
    out = out.replace(new RegExp(`(?<![\\w.])${t}(?![\\w.])`, 'g'), `${INV_DB}.${t}`);
  }
  return out;
}
// V1.1 F-09：内部端点不再带默认令牌，必须由环境注入；脚本与 cloud-up.sh 保持同源
const INTERNAL_TOKEN = process.env.APP_INTERNAL_TOKEN || 'wms-internal';

/**
 * V2.0 F-08：/internal/** 除 /internal/health 外都要服务间签名（token + 时间戳 + 一次性 nonce + HMAC）。
 * 每次调用都生成新 nonce；只有「重放」用例才复用同一份 headers。
 */
function internalHeaders(caller = 'e2e-script') {
  const ts = String(Date.now());
  const nonce = randomBytes(16).toString('hex');
  const sig = createHmac('sha256', INTERNAL_TOKEN).update(`${caller}\n${ts}\n${nonce}`).digest('hex');
  return {
    'Content-Type': 'application/json',
    'X-Internal-Token': INTERNAL_TOKEN,
    'X-Internal-Caller': caller,
    'X-Internal-Timestamp': ts,
    'X-Internal-Nonce': nonce,
    'X-Internal-Signature': sig,
  };
}
// V1.1 F-02：verify.sh 会把报告写进前端 public/，库存页据此展示并发验收结果
const REPORT_FILE = process.env.E2E_REPORT_FILE || '';
const KEEP = process.argv.includes('--keep');

const RUN = randomBytes(4).toString('hex');
const RID = (action) => `e2e-${RUN}-${action}`;
// V2.0 F-04：16 位十六进制，与 TraceContext.newId 同格式；上架步骤带上它验证全链路透传
const TRACE_ID = `${RUN}${'0'.repeat(8)}`.slice(0, 16);
const TOKEN = `e2e-${RUN}-token`;
const IN_NO = 'IB-DEMO-0001';
const OUT_NO = 'OB-DEMO-0001';
// V1.2 移库夹具：必须用独立库存行，不能复用 1001 号行——V1.1 出库步骤已把它的在库量拣空
const TRANSFER_INV_ID = 91002;
const TRANSFER_BATCH = 'BTR20260101';

let checks = 0;
let failures = 0;
let currentStep = '';

function assert(cond, msg) {
  checks++;
  if (!cond) {
    failures++;
    throw new Error(`[${currentStep}] 断言失败：${msg}`);
  }
}
function eq(actual, expected, msg) {
  // 数值按 1e-6 容差比较（金额/数量）；非数值（状态串、密钥、编码）按严格字符串比较。
  // 不能用纯 Number() 比较：字符串会被转成 NaN，NaN !== NaN 导致「期望与实际一模一样却失败」。
  const na = Number(actual);
  const ne = Number(expected);
  const numeric = !Number.isNaN(na) && !Number.isNaN(ne);
  const pass = numeric ? Math.abs(na - ne) < 1e-6 : String(actual) === String(expected);
  assert(pass, `${msg}（期望 ${expected}，实际 ${actual}）`);
}
function ok(cond, msg) {
  assert(!!cond, msg);
}

/** 执行 SQL，返回按列位置切分的行数组（-B -N --raw，无表头） */
function sql(query) {
  let out;
  // Windows 偶发 spawnSync mysql.exe EPERM/EAGAIN（进程创建瞬时失败，非 SQL 错误）：
  // 仅对这两种启动错误重试，其余错误（含断言/语法）立即抛出，不掩盖真实失败。
  for (let attempt = 0; attempt < 3; attempt++) {
    try {
      out = execFileSync(MYSQL_BIN,
        [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
          '-e', qualifyInv(query), DB_NAME],
        { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 16 * 1024 * 1024 });
      break;
    } catch (e) {
      if ((e.code === 'EPERM' || e.code === 'EAGAIN') && attempt < 2) continue;
      // 把 mysql 的报错原文带出来，否则多语句块里哪条失败完全看不见
      const detail = String(e.stderr || e.message || '').split('\n')
        .filter((l) => l && !l.includes('Using a password')).slice(0, 6).join(' | ');
      throw new Error(`SQL 执行失败：${detail}\nSQL 片段：${String(query).trim().slice(0, 240)}`);
    }
  }
  // Windows mysql.exe 的 batch 输出是 CRLF，最后一列会带上 \r，必须剥掉
  return out.split('\n').map((l) => l.replace(/\r$/, '')).filter(Boolean)
    .map((line) => line.split('\t'));
}
function sqlOne(query) {
  const rows = sql(query);
  return rows.length ? rows[0][0] : null;
}
/** 取带列名的对象数组 */
function sqlObjects(query) {
  const out = execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '--raw', '--default-character-set=utf8mb4',
      '-e', qualifyInv(query), DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], maxBuffer: 16 * 1024 * 1024 });
  const lines = out.split('\n').map((l) => l.replace(/\r$/, '')).filter(Boolean);
  if (!lines.length) return [];
  const cols = lines[0].split('\t');
  return lines.slice(1).map((line) => {
    const vals = line.split('\t');
    return Object.fromEntries(cols.map((c, i) => [c, vals[i]]));
  });
}
/**
 * V2.0：不经过 qualifyInv 的裸 SQL。qualifyInv 会把字面量 'wms_inventory' 也当成表名改写，
 * 查 information_schema 的库名/表名断言必须走这里。
 */
function sqlRawObjects(query) {
  const out = execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '--raw', '--default-character-set=utf8mb4',
      '-e', String(query), DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], maxBuffer: 16 * 1024 * 1024 });
  const lines = out.split('\n').map((l) => l.replace(/\r$/, '')).filter(Boolean);
  if (!lines.length) return [];
  const cols = lines[0].split('\t');
  return lines.slice(1).map((line) => {
    const vals = line.split('\t');
    return Object.fromEntries(cols.map((c, i) => [c, vals[i]]));
  });
}
function sqlRawOne(query) {
  const rows = sqlRawObjects(query);
  return rows.length ? Object.values(rows[0])[0] : null;
}

const HEADERS = { 'Content-Type': 'application/json', Authorization: `Bearer ${TOKEN}` };

async function raw(method, url, body, headers = HEADERS) {
  const res = await fetch(url, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch { /* 非 JSON 保留原文 */ }
  return { status: res.status, json, text, headers: res.headers };
}
async function api(method, path, body, label, extraHeaders) {
  const r = await raw(method, GATEWAY + path, body,
    extraHeaders ? { ...HEADERS, ...extraHeaders } : HEADERS);
  assert(r.status === 200, `${label} HTTP ${r.status}：${r.text.slice(0, 300)}`);
  assert(r.json && r.json.code === 200,
    `${label} 业务码非 200：${r.text.slice(0, 300)}`);
  return r.json.data;
}
/** V3.2 F-11：下载 CSV（二进制），返回 BOM / 头部 / 文本，用于校验统一导出 */
async function csvExport(path) {
  const res = await fetch(GATEWAY + path, { headers: { Authorization: `Bearer ${TOKEN}` } });
  const buf = Buffer.from(await res.arrayBuffer());
  return { status: res.status, headers: res.headers, buf, text: buf.toString('utf8') };
}

// ===================== V3.3 集成与初始化：开放接口 / 打印 / Excel 导入 =====================
/** 开放接口签名头：HMAC-SHA256(appSecret, appCode + "\n" + timestamp + "\n" + nonce) */
function openHeaders(appCode, appSecret, opts = {}) {
  const ts = String(opts.timestamp ?? Date.now());
  const nonce = opts.nonce ?? `e2e-${RUN}-n-${randomBytes(8).toString('hex')}`;
  const sig = opts.signature
    ?? createHmac('sha256', appSecret).update(`${appCode}\n${ts}\n${nonce}`).digest('hex');
  return {
    'Content-Type': 'application/json',
    'X-Open-App': appCode,
    'X-Open-Timestamp': ts,
    'X-Open-Nonce': nonce,
    'X-Open-Signature': sig,
  };
}
async function openCall(method, path, body, appCode, appSecret, opts = {}) {
  const headers = opts.rawHeaders ?? openHeaders(appCode, appSecret, opts);
  return raw(method, GATEWAY + path, body, headers);
}
async function openApi(method, path, body, appCode, appSecret, label, opts = {}) {
  const r = await openCall(method, path, body, appCode, appSecret, opts);
  assert(r.status === 200, `${label} HTTP ${r.status}：${r.text.slice(0, 300)}`);
  assert(r.json && r.json.code === 200, `${label} 业务码非 200：${r.text.slice(0, 300)}`);
  return r.json.data;
}
async function openRejected(method, path, body, appCode, appSecret, label, expectMsg, opts = {}) {
  const r = await openCall(method, path, body, appCode, appSecret, opts);
  assert(r.status === 200, `${label} 应返回 HTTP 200（业务错误走 body.code），实际 ${r.status}：${r.text.slice(0, 200)}`);
  assert(r.json && r.json.code !== 200, `${label} 应被拒绝，实际 ${r.text.slice(0, 200)}`);
  if (expectMsg) {
    assert(String(r.json.msg || '').includes(expectMsg),
      `${label} 拒绝文案应含「${expectMsg}」，实际「${r.json.msg}」`);
  }
  return r.json;
}
/** 登录态端点的业务拒绝（HTTP 200 + body.code ≠ 200） */
async function apiRejected(method, path, body, label, expectMsg) {
  const r = await raw(method, GATEWAY + path, body, HEADERS);
  assert(r.status === 200, `${label} 应返回 HTTP 200（业务错误走 body.code），实际 ${r.status}：${r.text.slice(0, 200)}`);
  assert(r.json && r.json.code !== 200, `${label} 应被拒绝，实际 ${r.text.slice(0, 200)}`);
  if (expectMsg) {
    assert(String(r.json.msg || '').includes(expectMsg),
      `${label} 拒绝文案应含「${expectMsg}」，实际「${r.json.msg}」`);
  }
  return r.json;
}

// ---- F-04 夹具：e2e 自己造 xlsx（不依赖任何三方包；stored zip = 不压缩，POI 可正常解析） ----
const CRC_TABLE = (() => {
  const t = new Int32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = (c & 1) ? (0xEDB88320 ^ (c >>> 1)) : (c >>> 1);
    t[n] = c;
  }
  return t;
})();
function crc32(buf) {
  let crc = -1;
  for (let i = 0; i < buf.length; i++) crc = (crc >>> 8) ^ CRC_TABLE[(crc ^ buf[i]) & 0xFF];
  return (crc ^ -1) >>> 0;
}
function zipStored(entries) {
  const chunks = []; const central = []; let offset = 0;
  for (const { name, data } of entries) {
    const nameBuf = Buffer.from(name, 'utf8');
    const crc = crc32(data);
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0); local.writeUInt16LE(20, 4); local.writeUInt16LE(0x0800, 6);
    local.writeUInt16LE(0, 8); local.writeUInt16LE(0, 10); local.writeUInt16LE(0, 12);
    local.writeUInt32LE(crc, 14); local.writeUInt32LE(data.length, 18); local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(nameBuf.length, 26); local.writeUInt16LE(0, 28);
    chunks.push(local, nameBuf, data);
    const cd = Buffer.alloc(46);
    cd.writeUInt32LE(0x02014b50, 0); cd.writeUInt16LE(20, 4); cd.writeUInt16LE(20, 6);
    cd.writeUInt16LE(0x0800, 8); cd.writeUInt16LE(0, 10); cd.writeUInt16LE(0, 12); cd.writeUInt16LE(0, 14);
    cd.writeUInt32LE(crc, 16); cd.writeUInt32LE(data.length, 20); cd.writeUInt32LE(data.length, 24);
    cd.writeUInt16LE(nameBuf.length, 28); cd.writeUInt16LE(0, 30); cd.writeUInt16LE(0, 32);
    cd.writeUInt16LE(0, 34); cd.writeUInt16LE(0, 36); cd.writeUInt32LE(0, 38); cd.writeUInt32LE(offset, 42);
    central.push(cd, nameBuf);
    offset += 30 + nameBuf.length + data.length;
  }
  const centralBuf = Buffer.concat(central);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0); eocd.writeUInt16LE(0, 4); eocd.writeUInt16LE(0, 6);
  eocd.writeUInt16LE(entries.length, 8); eocd.writeUInt16LE(entries.length, 10);
  eocd.writeUInt32LE(centralBuf.length, 12); eocd.writeUInt32LE(offset, 16); eocd.writeUInt16LE(0, 20);
  return Buffer.concat([...chunks, centralBuf, eocd]);
}
function xmlEsc(v) {
  return String(v ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}
/** rows: 二维数组（第一行为表头）；空串/ null 写成空单元格 */
function buildXlsx(rows) {
  const colName = (i) => {
    let s = ''; let n = i + 1;
    while (n > 0) { const m = (n - 1) % 26; s = String.fromCharCode(65 + m) + s; n = Math.floor((n - 1) / 26); }
    return s;
  };
  const rowXml = rows.map((row, r) => {
    const cells = row.map((v, c) => {
      if (v === null || v === undefined || v === '') return '';
      return `<c r="${colName(c)}${r + 1}" t="inlineStr"><is><t xml:space="preserve">${xmlEsc(v)}</t></is></c>`;
    }).join('');
    return `<row r="${r + 1}">${cells}</row>`;
  }).join('');
  return zipStored([
    { name: '[Content_Types].xml', data: Buffer.from('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
      + '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
      + '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
      + '<Default Extension="xml" ContentType="application/xml"/>'
      + '<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>'
      + '<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>'
      + '</Types>', 'utf8') },
    { name: '_rels/.rels', data: Buffer.from('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
      + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
      + '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>'
      + '</Relationships>', 'utf8') },
    { name: 'xl/workbook.xml', data: Buffer.from('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
      + '<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" '
      + 'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">'
      + '<sheets><sheet name="Sheet1" sheetId="1" r:id="rId1"/></sheets></workbook>', 'utf8') },
    { name: 'xl/_rels/workbook.xml.rels', data: Buffer.from('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
      + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
      + '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>'
      + '</Relationships>', 'utf8') },
    { name: 'xl/worksheets/sheet1.xml', data: Buffer.from('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
      + '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">'
      + `<sheetData>${rowXml}</sheetData></worksheet>`, 'utf8') },
  ]);
}
async function uploadFile(path, masterType, buffer, fileName) {
  const fd = new FormData();
  fd.append('masterType', masterType);
  fd.append('file', new Blob([buffer], { type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' }), fileName);
  const res = await fetch(GATEWAY + path, { method: 'POST', headers: { Authorization: `Bearer ${TOKEN}` }, body: fd });
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch { /* 非 JSON 保留原文 */ }
  return { status: res.status, json, text };
}
async function uploadApi(path, masterType, buffer, fileName, label) {
  const r = await uploadFile(path, masterType, buffer, fileName);
  assert(r.status === 200, `${label} HTTP ${r.status}：${r.text.slice(0, 300)}`);
  assert(r.json && r.json.code === 200, `${label} 业务码非 200：${r.text.slice(0, 300)}`);
  return r.json.data;
}
async function uploadRejected(path, masterType, buffer, fileName, label, expectMsg) {
  const r = await uploadFile(path, masterType, buffer, fileName);
  assert(r.status === 200, `${label} 应返回 HTTP 200（业务错误走 body.code），实际 ${r.status}：${r.text.slice(0, 200)}`);
  assert(r.json && r.json.code !== 200, `${label} 应被拒绝，实际 ${r.text.slice(0, 200)}`);
  if (expectMsg) {
    assert(String(r.json.msg || '').includes(expectMsg), `${label} 拒绝文案应含「${expectMsg}」，实际「${r.json.msg}」`);
  }
  return r.json;
}

function inventoryRow(id) {
  return sqlObjects(`SELECT id, warehouse_id, owner_id, sku_id, location_id, batch_no,
      qty_on_hand, qty_allocated, qty_locked, qty_available
      FROM wms_inventory WHERE id = ${id}`)[0];
}
function inventoryByBatch(batchNo) {
  return sqlObjects(`SELECT id, qty_on_hand, qty_allocated, qty_locked, qty_available
      FROM wms_inventory WHERE sku_id = 1001 AND batch_no = '${batchNo}' AND deleted = 0`)[0];
}

/** 把 e2e 涉及的几行恢复到 V1.0 seed 初始状态；只删本脚本产生的记录 */
function reset(withSession = true) {
  sql(`
    DELETE FROM wms_inventory_txn
      WHERE ref_order_no IN ('${IN_NO}', '${OUT_NO}')
         OR ref_order_no IN (SELECT stocktake_no FROM wms_stocktake_order WHERE stocktake_no LIKE 'ST%')
         OR ref_order_no LIKE 'CONCURRENT-%'
         OR ref_order_no LIKE 'RECONCILE-%';
    DELETE FROM wms_inventory WHERE id = 91001;
    DELETE FROM wms_request_log WHERE request_id LIKE 'e2e-%' OR request_id LIKE 'reconcile-%';
    -- V2.0：库存域自己的 request_log 在独立库；MQ 台账/死信/消费日志按 demo 单据号清掉
    DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE 'e2e-%';
    DELETE FROM wms_inventory.wms_mq_consume_log WHERE event_id IN
      (SELECT event_id FROM wms_mq_message WHERE biz_key IN ('${IN_NO}', '${OUT_NO}')
         OR biz_key LIKE 'OB-WAVE-%');
    DELETE FROM wms_mq_message WHERE biz_key IN ('${IN_NO}', '${OUT_NO}') OR biz_key LIKE 'OB-WAVE-%';
    DELETE FROM wms_mq_dead_letter WHERE event_id NOT IN (SELECT event_id FROM wms_mq_message);
    DELETE FROM wms_allocation WHERE order_id = 1001;
    DELETE FROM wms_pick_task WHERE order_id = 1001;
    DELETE FROM wms_shipment WHERE order_id = 1001;
    DELETE FROM wms_receipt_record WHERE order_id = 1001;
    DELETE FROM wms_putaway_task WHERE order_id = 1001;
    DELETE FROM wms_inventory_lock WHERE ref_order_no LIKE 'ST%';
    DELETE FROM wms_stocktake_item WHERE stocktake_id IN
      (SELECT id FROM wms_stocktake_order WHERE stocktake_no LIKE 'ST%');
    DELETE FROM wms_stocktake_order WHERE stocktake_no LIKE 'ST%';
    DELETE FROM wms_inventory WHERE id > 1003 AND sku_id = 1001
      AND batch_no IN ('B20280101', 'B20280201');
    DELETE FROM wms_inventory_txn WHERE ref_order_no LIKE 'TR-E2E-%' OR ref_order_no LIKE 'OB-WAVE-%';
    DELETE FROM wms_inventory WHERE sku_id = 1001 AND location_id = 1002 AND batch_no = 'B20261201';
    DELETE FROM wms_inventory WHERE id IN (${TRANSFER_INV_ID}, 91003)
      OR (sku_id = 1001 AND batch_no = '${TRANSFER_BATCH}');
    DELETE FROM wms_pick_task WHERE order_id = 90002 OR wave_no LIKE 'WV%';
    DELETE FROM wms_wave WHERE wave_no LIKE 'WV%';
    DELETE FROM wms_allocation WHERE order_id = 90002;
    DELETE FROM wms_outbound_order_item WHERE order_id = 90002;
    DELETE FROM wms_outbound_order WHERE id = 90002;
    DELETE FROM wms_transfer_order WHERE id = 90001;
    -- V3.1 PDA 夹具清理（只删本脚本写入）
    DELETE FROM wms_pda_check_record WHERE request_id LIKE 'e2e-pda-%' OR order_id IN (90003, 90004);
    DELETE FROM wms_task_pool WHERE order_id IN (90003, 90004) OR pool_no LIKE 'POOL-%-9000%';
    DELETE FROM wms_barcode_rule WHERE rule_code LIKE 'E2E-%';
    DELETE FROM wms_label_template WHERE template_code LIKE 'E2E-%';
    DELETE FROM wms_shipment WHERE order_id = 90004;
    DELETE FROM wms_pick_task WHERE order_id = 90004;
    DELETE FROM wms_allocation WHERE order_id = 90004;
    DELETE FROM wms_outbound_order_item WHERE order_id = 90004;
    DELETE FROM wms_outbound_order WHERE id = 90004;
    DELETE FROM wms_putaway_task WHERE order_id = 90003;
    DELETE FROM wms_receipt_record WHERE order_id = 90003;
    DELETE FROM wms_inbound_order_item WHERE order_id = 90003;
    DELETE FROM wms_inbound_order WHERE id = 90003;
    -- PDA 上架生成的库存行是自增 id，按批次前缀清，避免带 2020 效期污染后续 FEFO 回归
    DELETE FROM wms_inventory WHERE id = 91004 OR batch_no LIKE 'PDA-%';
    DELETE FROM wms_inventory_txn WHERE ref_order_no LIKE 'IB-PDA-%' OR ref_order_no LIKE 'OB-PDA-%';
    -- V3.2 现场节点与运营闭环夹具清理（只删本脚本写入）
    DELETE FROM wms_notify_message WHERE title LIKE 'E2E-V32-%';
    DELETE FROM wms_alert_event WHERE rule_id IN (SELECT id FROM wms_alert_rule WHERE rule_code LIKE 'E2E-V32-%');
    DELETE FROM wms_alert_rule WHERE rule_code LIKE 'E2E-V32-%';
    DELETE FROM wms_exception_log WHERE exception_id IN
      (SELECT id FROM wms_exception_order WHERE request_id LIKE 'e2e-%' OR title LIKE 'E2E-V32-%');
    DELETE FROM wms_exception_order WHERE request_id LIKE 'e2e-%' OR title LIKE 'E2E-V32-%';
    DELETE FROM wms_inventory_adjust WHERE request_id LIKE 'e2e-%';
    DELETE FROM wms_inventory_txn WHERE ref_order_no LIKE 'ADJ-%';
    DELETE FROM wms_inventory WHERE batch_no LIKE 'ADJ-%';
    DELETE FROM wms_stocktake_plan WHERE plan_no LIKE 'E2E-V32-%';
    DELETE FROM wms_load_order_item WHERE load_id IN (SELECT id FROM wms_load_order WHERE request_id LIKE 'e2e-%');
    DELETE FROM wms_load_order WHERE request_id LIKE 'e2e-%';
    DELETE FROM wms_package WHERE request_id LIKE 'e2e-%';
    DELETE FROM wms_pda_check_record WHERE request_id LIKE 'e2e-v32-%';
    DELETE FROM wms_receipt_appointment WHERE request_id LIKE 'e2e-%' OR inbound_order_id IN (90003, 90005);
    DELETE FROM wms_dock WHERE dock_code LIKE 'E2E-DOCK-%';
    -- V3.3 集成与初始化夹具清理（只删本脚本写入）
    DELETE FROM wms_inventory_txn WHERE ref_order_no IN (SELECT order_no FROM wms_outbound_order WHERE ref_no LIKE 'E2E-OPEN-%');
    DELETE FROM wms_allocation WHERE order_id IN (SELECT id FROM wms_outbound_order WHERE ref_no LIKE 'E2E-OPEN-%');
    DELETE FROM wms_pick_task WHERE order_id IN (SELECT id FROM wms_outbound_order WHERE ref_no LIKE 'E2E-OPEN-%');
    DELETE FROM wms_shipment WHERE order_id IN (SELECT id FROM wms_outbound_order WHERE ref_no LIKE 'E2E-OPEN-%');
    DELETE FROM wms_outbound_order_item WHERE order_id IN (SELECT id FROM wms_outbound_order WHERE ref_no LIKE 'E2E-OPEN-%');
    DELETE FROM wms_outbound_order WHERE ref_no LIKE 'E2E-OPEN-%';
    DELETE FROM wms_open_callback_task WHERE app_code LIKE 'E2E-%' OR ext_order_no LIKE 'E2E-%' OR (app_code='APP-DEMO' AND wms_doc_id=1001);
    UPDATE wms_open_order_map SET ext_status='CREATED' WHERE app_code='APP-DEMO' AND ext_order_no='EXT-DEMO-0001';
    DELETE FROM wms_open_order_map WHERE app_code LIKE 'E2E-%' OR ext_order_no LIKE 'E2E-%';
    DELETE FROM wms_open_app WHERE app_code LIKE 'E2E-%';
    DELETE FROM wms_print_job WHERE request_id LIKE 'e2e-%' OR printer_code LIKE 'E2E-%' OR template_code LIKE 'E2E-%';
    DELETE FROM wms_printer WHERE printer_code LIKE 'E2E-%';
    DELETE FROM wms_import_row_result WHERE batch_id IN (SELECT id FROM wms_import_batch WHERE file_name LIKE 'E2E-%');
    DELETE FROM wms_import_batch WHERE file_name LIKE 'E2E-%';
    DELETE FROM wms_location WHERE location_code LIKE 'E2E-IMP-%';
    DELETE FROM wms_zone WHERE zone_code LIKE 'E2E-IMP-%';
    DELETE FROM wms_warehouse WHERE warehouse_code LIKE 'E2E-IMP-%';
    DELETE FROM wms_owner WHERE owner_code LIKE 'E2E-IMP-%';
    DELETE FROM wms_sku WHERE sku_code LIKE 'E2E-%';
    DELETE FROM wms_inventory WHERE id = 91011 OR batch_no LIKE 'OPEN-E2E-%';
    DELETE FROM wms_request_log WHERE request_id LIKE 'open-nonce:e2e-%' OR request_id LIKE 'open-alloc-e2e-%' OR request_id LIKE 'open-cancel-e2e-%';
    DELETE FROM wms_task_pool WHERE pool_no LIKE 'POOL-V32-%';
    DELETE FROM wms_pick_task WHERE id IN (900071, 900072) OR order_id = 90007;
    DELETE FROM wms_shipment WHERE order_id = 90006;
    DELETE FROM wms_outbound_order_item WHERE order_id IN (90006, 90007, 90008);
    DELETE FROM wms_outbound_order WHERE id IN (90006, 90007, 90008);
    DELETE FROM wms_inbound_order_item WHERE order_id = 90005;
    DELETE FROM wms_inbound_order WHERE id = 90005;
    DELETE FROM sys_role_menu WHERE role_id = 999001;
    DELETE FROM sys_user_role WHERE user_id = 999001;
    DELETE FROM sys_user WHERE id = 999001;
    DELETE FROM sys_role WHERE id = 999001;
    DELETE FROM sys_oper_log WHERE request_uri LIKE '/wms_outbound_order/90007/priority';
    UPDATE wms_inventory SET qty_on_hand = 6,  qty_allocated = 0, qty_locked = 0 WHERE id = 1001;
    UPDATE wms_inventory SET qty_on_hand = 4,  qty_allocated = 0, qty_locked = 0 WHERE id = 1002;
    UPDATE wms_inventory SET qty_on_hand = 50, qty_allocated = 0, qty_locked = 0 WHERE id = 1003;
    UPDATE wms_inbound_order SET status = 'CREATED' WHERE id = 1001;
    UPDATE wms_inbound_order_item SET received_qty = 0, putaway_qty = 0, status = 'PENDING'
      WHERE order_id = 1001;
    UPDATE wms_outbound_order SET status = 'CREATED', carrier = NULL, tracking_no = NULL
      WHERE id = 1001;
    UPDATE wms_outbound_order_item SET allocated_qty = 0, picked_qty = 0, shipped_qty = 0,
      status = 'PENDING' WHERE order_id = 1001;
    DELETE FROM sys_session WHERE token LIKE 'e2e-%';
  `);
  if (withSession) {
    sql(`INSERT INTO sys_session (token, username, login_ip, expire_time)
      VALUES ('${TOKEN}', 'admin', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 2 HOUR))`);
  }
}

async function step(name, fn) {
  currentStep = name;
  const t0 = Date.now();
  try {
    const ret = await fn();
    console.log(`  PASS  ${name}  (${Date.now() - t0}ms)`);
    return ret;
  } catch (e) {
    console.log(`  FAIL  ${name}  -> ${e.message}`);
    throw e;
  }
}

const keyOf = (r) => [r.warehouse_id, r.owner_id, r.sku_id, r.location_id, r.batch_no].join('|');

async function main() {
  console.log(`WMS cloud e2e | run=${RUN} | gateway=${GATEWAY} | keep=${KEEP}\n`);
  reset();
  const baseline = sqlObjects(`SELECT id, warehouse_id, owner_id, sku_id, location_id, batch_no,
      qty_on_hand, qty_allocated, qty_locked, qty_available FROM wms_inventory WHERE deleted = 0`);
  const beforeByKey = new Map(baseline.map((r) => [keyOf(r), Number(r.qty_on_hand)]));
  const maxTxnId = Number(sqlOne('SELECT COALESCE(MAX(id), 0) FROM wms_inventory_txn'));

  console.log('[网关与鉴权边界]');
  await step('网关路由 + admin 会话可用', async () => {
    // /page 生成的是 POST，GET /{id} 才是列表页的详情端点
    const r = await raw('GET', `${GATEWAY}/wms_inbound_order/1001`);
    assert(r.status === 200, `HTTP ${r.status}：${r.text.slice(0, 300)}`);
    assert(r.json && r.json.code === 200, `业务码 ${r.json && r.json.code}：${r.text.slice(0, 300)}`);
  });
  await step('无 token 访问业务接口被拒 401', async () => {
    const r = await raw('GET', `${GATEWAY}/wms_inbound_order/1001`,
      undefined, { 'Content-Type': 'application/json' });
    assert(r.status === 401, `HTTP ${r.status}：${r.text.slice(0, 200)}`);
  });
  await step('网关不路由 /internal/**（404）', async () => {
    const r = await raw('POST', `${GATEWAY}/internal/inventory/fefo-candidates`,
      { warehouseId: 1001, ownerId: 1001, skuId: 1001 });
    assert(r.status === 404, `HTTP ${r.status}`);
  });
  await step('直连内部接口缺令牌被拒 403', async () => {
    const r = await raw('POST', `${INVENTORY_DIRECT}/internal/inventory/fefo-candidates`,
      { warehouseId: 1001, ownerId: 1001, skuId: 1001 },
      { 'Content-Type': 'application/json' });
    assert(r.json && r.json.code === 403, `返回 ${r.text.slice(0, 200)}`);
  });

  console.log('\n[入库闭环：收货 → 上架]');
  const receiveRid = RID('receive');
  await step('收货登记 3 行全量 → RECEIVED', async () => {
    const d = await api('POST', '/wms_inbound_order/1001/receive', {
      requestId: receiveRid,
      items: [
        { itemId: 1001, receivedQty: 20 },
        { itemId: 1002, receivedQty: 10 },
        { itemId: 1003, receivedQty: 30 },
      ],
    }, '收货');
    eq(d.status === 'RECEIVED' ? 1 : 0, 1, '单据状态应为 RECEIVED');
    assert(typeof d.items[0].itemId === 'string',
      'itemId 必须以字符串下发，否则前端拿雪花 ID 会丢精度');
    eq(sqlOne('SELECT SUM(received_qty) FROM wms_inbound_order_item WHERE order_id = 1001'), 60,
      '实收总量');
  });
  await step('重复提交同一 requestId → 原样回放且不重复累加', async () => {
    const d = await api('POST', '/wms_inbound_order/1001/receive', {
      requestId: receiveRid,
      items: [{ itemId: 1001, receivedQty: 20 }],
    }, '重复收货');
    eq(d.replayed === true ? 1 : 0, 1, '应标记 replayed=true');
    eq(sqlOne('SELECT SUM(received_qty) FROM wms_inbound_order_item WHERE order_id = 1001'), 60,
      '实收总量未被重复累加');
  });
  await step('未收货直接上架被状态机拦截', async () => {
    // 用另一张仍是 CREATED 的单据（seed 1002）验证越级；该单无明细，端点会先校验状态
    const r = await raw('POST', `${GATEWAY}/wms_inbound_order/2/putaway`,
      { requestId: RID('illegal-putaway'), items: [{ itemId: 999999, locationId: 1001, putawayQty: 1 }] });
    assert(r.json && r.json.code !== 200, `不该放行：${r.text.slice(0, 200)}`);
  });
  await step('上架 → 库存新增 + PUTAWAY_DONE', async () => {
    // V2.0 F-04：带自定义 X-Trace-Id 走网关，验证网关透传（账本 trace_id 见 V2.0 段）
    const d = await api('POST', '/wms_inbound_order/1001/putaway', {
      requestId: RID('putaway'),
      items: [
        { itemId: 1001, locationId: 1001, putawayQty: 20 },
        { itemId: 1002, locationId: 1001, putawayQty: 10 },
        { itemId: 1003, locationId: 1002, putawayQty: 30 },
      ],
    }, '上架', { 'X-Trace-Id': TRACE_ID });
    eq(d.status === 'PUTAWAY_DONE' ? 1 : 0, 1, '单据状态应为 PUTAWAY_DONE');
    eq(d.putawayQty, 60, '上架总量');
    eq(d.inventorySync === true ? 1 : 0, 1, 'F-01 事务消息：上架应在有界等待内同步确认 inventorySync=true');
    eq(inventoryByBatch('B20280101').qty_on_hand, 20, '批次 B20280101 在库量');
    eq(inventoryByBatch('B20280201').qty_on_hand, 10, '批次 B20280201 在库量');
    eq(inventoryRow(1003).qty_on_hand, 80, 'SKU1002 在库量 50+30');
  });

  console.log('\n[出库闭环：FEFO 分配 → 取消 → 重分配 → 拣货 → 发运]');
  let allocSlices = [];
  const allocBefore = new Map();
  await step('分配 8 件：严格按效期正序（B20261201 6 件 + 次近效期批次 2 件）', async () => {
    // 期望顺序直接取 SQL 的 FEFO 排序结果，不用硬编码批次——上架新批次的效期是按保质期推算的
    const cand = sqlObjects(`SELECT id, batch_no, expiry_date, qty_available FROM wms_inventory
      WHERE deleted = 0 AND warehouse_id = 1001 AND owner_id = 1001 AND sku_id = 1001
        AND qty_on_hand - qty_allocated - qty_locked > 0
      ORDER BY CASE WHEN expiry_date IS NULL THEN 1 ELSE 0 END,
        expiry_date ASC, batch_no ASC, location_id ASC`);
    const d = await api('POST', '/wms_outbound_order/1001/allocate',
      { requestId: RID('allocate-1') }, '分配');
    eq(d.status === 'ALLOCATED' ? 1 : 0, 1, '单据状态应为 ALLOCATED');
    const slices = d.items[0].allocations;
    allocSlices = slices;
    eq(slices.length, 2, '分配切片数');
    eq(slices[0].batchNo === cand[0].batch_no ? 1 : 0, 1,
      `首个切片应为效期最近的 ${cand[0].batch_no}，实际 ${slices[0].batchNo}`);
    eq(slices[0].qty, 6, '首个切片数量');
    eq(slices[1].batchNo === cand[1].batch_no ? 1 : 0, 1,
      `第二个切片应为 ${cand[1].batch_no}，实际 ${slices[1].batchNo}`);
    eq(slices[1].qty, 2, '第二个切片数量');
    assert(String(cand[0].expiry_date) < String(cand[1].expiry_date),
      `FEFO 前提：${cand[0].expiry_date} 应早于 ${cand[1].expiry_date}`);
    for (const s of slices) {
      const inv = inventoryRow(s.inventoryId);
      allocBefore.set(String(s.inventoryId), Number(inv.qty_on_hand));
      eq(inv.qty_allocated, s.qty, `库存 ${s.inventoryId} 占用量`);
      eq(inv.qty_available, Number(inv.qty_on_hand) - Number(s.qty),
        `库存 ${s.inventoryId} 可用量生成列`);
    }
    console.log(`        FEFO 顺序：${slices.map((s) => `${s.batchNo}(${s.qty})`).join(' -> ')}`);
  });
  await step('取消分配：占用全部释放，单据回 CREATED', async () => {
    const d = await api('POST', '/wms_outbound_order/1001/cancel-allocate',
      { requestId: RID('cancel-allocate') }, '取消分配');
    eq(d.status === 'CREATED' ? 1 : 0, 1, '单据状态应为 CREATED');
    for (const s of allocSlices) {
      eq(inventoryRow(s.inventoryId).qty_allocated, 0, `库存 ${s.inventoryId} 占用释放`);
      eq(inventoryRow(s.inventoryId).qty_available, allocBefore.get(String(s.inventoryId)),
        `库存 ${s.inventoryId} 可用量恢复`);
    }
  });
  await step('重新分配 → ALLOCATED', async () => {
    const d = await api('POST', '/wms_outbound_order/1001/allocate',
      { requestId: RID('allocate-2') }, '重新分配');
    eq(d.status === 'ALLOCATED' ? 1 : 0, 1, '单据状态应为 ALLOCATED');
  });
  await step('拣货 8 件：按分配切片扣在库量并销占用 → PICKED', async () => {
    const d = await api('POST', '/wms_outbound_order/1001/pick', {
      requestId: RID('pick'),
      items: [{ itemId: 1001, pickedQty: 8 }],
    }, '拣货');
    eq(d.status === 'PICKED' ? 1 : 0, 1, '单据状态应为 PICKED');
    eq(d.pickedQty, 8, '拣货数量');
    eq(d.inventorySync === true ? 1 : 0, 1, 'F-01 事务消息：拣货应在有界等待内同步确认 inventorySync=true');
    for (const s of allocSlices) {
      const inv = inventoryRow(s.inventoryId);
      eq(inv.qty_on_hand, allocBefore.get(String(s.inventoryId)) - Number(s.qty),
        `库存 ${s.inventoryId} 在库量扣减`);
      eq(inv.qty_allocated, 0, `库存 ${s.inventoryId} 占用销账`);
    }
    // V1.2 修正：原断言写死「最远效期批次 1002 保持 4」，但上架新批次的效期按
    // 「上架当天 + SKU 保质期」推算，跨日期后它会排到 B20270601 之前，FEFO 顺序随日期变化，
    // 硬编码断言必挂（2026-12-25 实测复现）。改为与日期无关的不变量：
    // 拣货后 sku 1001 全部占用归零，且在库总量相对期初（6+4）与上架量（20+10）净减 8。
    eq(Number(sqlOne(`SELECT COALESCE(SUM(qty_allocated), 0) FROM wms_inventory
      WHERE sku_id = 1001 AND deleted = 0`)), 0, '拣货后 sku 1001 占用全部销账');
    eq(Number(sqlOne(`SELECT COALESCE(SUM(qty_on_hand), 0) FROM wms_inventory
      WHERE sku_id = 1001 AND deleted = 0`)), 32, '拣货后 sku 1001 在库总量 = 6+4+20+10-8');
  });
  const shipRid = RID('ship');
  await step('发运 → SHIPPED 且生成发货单', async () => {
    const d = await api('POST', '/wms_outbound_order/1001/ship',
      { requestId: shipRid, carrier: '顺丰', trackingNo: `SF-${RUN}` }, '发运');
    eq(d.status === 'SHIPPED' ? 1 : 0, 1, '单据状态应为 SHIPPED');
    ok(String(d.shipmentNo).startsWith('SH'), '发货单号应以 SH 开头');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_shipment WHERE order_id = 1001`), 1, '发货单条数');
  });
  await step('发运重复提交回放，不产生第二张发货单', async () => {
    const d = await api('POST', '/wms_outbound_order/1001/ship',
      { requestId: shipRid, carrier: '顺丰', trackingNo: `SF-${RUN}` }, '重复发运');
    eq(d.replayed === true ? 1 : 0, 1, '应标记 replayed=true');
    eq(sqlOne('SELECT COUNT(*) FROM wms_shipment WHERE order_id = 1001'), 1, '发货单条数');
  });

  console.log('\n[盘点闭环：快照 → 冻结 → 录实盘 → 确认调整]');
  let stocktakeId, stocktakeItemId;
  await step('按库位 1002 建盘点单，快照 1 行', async () => {
    const d = await api('POST', '/wms_stocktake_order/create', {
      requestId: RID('stocktake-create'),
      warehouseId: 1001, locationId: 1002, stocktakeType: '抽盘',
    }, '创建盘点单');
    assert(typeof d.stocktakeId === 'string',
      'stocktakeId 必须以字符串下发，否则前端拿雪花 ID 会丢精度');
    stocktakeId = d.stocktakeId;
    eq(d.itemCount, 1, '快照明细数');
    const rows = sqlObjects(`SELECT id, system_qty FROM wms_stocktake_item
      WHERE stocktake_id = ${stocktakeId}`);
    eq(rows.length, 1, '明细行数');
    eq(rows[0].system_qty, 80, '快照应锁定当前账面 80');
    stocktakeItemId = rows[0].id;
  });
  await step('冻结：可用量归零，锁定量 80', async () => {
    const d = await api('POST', `/wms_stocktake_order/${stocktakeId}/freeze`,
      { requestId: RID('stocktake-freeze') }, '冻结');
    eq(d.status === 'FROZEN' ? 1 : 0, 1, '单据状态应为 FROZEN');
    eq(d.lockedCount, 1, '冻结行数');
    eq(inventoryRow(1003).qty_locked, 80, '锁定量');
    eq(inventoryRow(1003).qty_available, 0, '可用量（生成列）');
  });
  await step('录实盘 78 → 差异 -2（生成列 diff_qty 由 DB 计算）', async () => {
    const d = await api('POST', `/wms_stocktake_item/${stocktakeItemId}/count`,
      { requestId: RID('stocktake-count'), countedQty: 78 }, '录实盘');
    eq(d.diffQty, -2, '接口返回差异');
    eq(sqlOne(`SELECT diff_qty FROM wms_stocktake_item WHERE id = ${stocktakeItemId}`), -2,
      '数据库生成列差异');
  });
  await step('确认调整：先解冻再盘亏 → 在库 78、锁定 0、状态 CONFIRMED', async () => {
    const d = await api('POST', `/wms_stocktake_order/${stocktakeId}/confirm`,
      { requestId: RID('stocktake-confirm') }, '确认调整');
    eq(d.status === 'CONFIRMED' ? 1 : 0, 1, '单据状态应为 CONFIRMED');
    eq(d.adjustedCount, 1, '调整行数');
    eq(d.diffTotal, -2, '差异合计');
    const inv = inventoryRow(1003);
    eq(inv.qty_on_hand, 78, '盘亏后账面');
    eq(inv.qty_locked, 0, '冻结已释放');
    eq(inv.qty_available, 78, '可用量恢复');
  });

  console.log('\n[全局一致性：流水恒等式 + 生成列]');
  await step('每条流水 qty_after - qty_before = qty_change', async () => {
    const txns = sqlObjects(`SELECT id, qty_change, qty_before, qty_after
      FROM wms_inventory_txn WHERE id > ${maxTxnId} ORDER BY id`);
    ok(txns.length >= 10, `流水条数应 >= 10，实际 ${txns.length}`);
    for (const t of txns) {
      eq(Number(t.qty_after) - Number(t.qty_before), Number(t.qty_change),
        `流水 ${t.id} 前后台量差`);
    }
    console.log(`        本次产生 ${txns.length} 条库存流水`);
  });
  await step('按业务键：库存变化量 = 流水 qty_change 之和', async () => {
    const txns = sqlObjects(`SELECT warehouse_id, owner_id, sku_id, location_id, batch_no, qty_change
      FROM wms_inventory_txn WHERE id > ${maxTxnId}`);
    const sums = new Map();
    for (const t of txns) {
      const k = keyOf(t);
      sums.set(k, (sums.get(k) || 0) + Number(t.qty_change));
    }
    const after = sqlObjects(`SELECT warehouse_id, owner_id, sku_id, location_id, batch_no,
      qty_on_hand, qty_allocated, qty_locked, qty_available
      FROM wms_inventory WHERE deleted = 0`);
    for (const r of after) {
      const k = keyOf(r);
      const delta = Number(r.qty_on_hand) - (beforeByKey.get(k) || 0);
      eq(delta, sums.get(k) || 0, `业务键 ${k} 的账面变化与流水合计`);
      eq(Number(r.qty_available),
        Number(r.qty_on_hand) - Number(r.qty_allocated) - Number(r.qty_locked),
        `业务键 ${k} 的 qty_available 生成列`);
    }
    ok(after.length >= baseline.length, '库存行数不应减少');
  });
  await step('单据终态：入库 PUTAWAY_DONE / 出库 SHIPPED / 盘点 CONFIRMED', async () => {
    eq(sqlOne("SELECT COUNT(*) FROM wms_inbound_order WHERE id = 1001 AND status = 'PUTAWAY_DONE'"),
      1, '入库单终态');
    eq(sqlOne("SELECT COUNT(*) FROM wms_outbound_order WHERE id = 1001 AND status = 'SHIPPED'"),
      1, '出库单终态');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_stocktake_order WHERE id = ${stocktakeId} AND status = 'CONFIRMED'`),
      1, '盘点单终态');
  });

  // ==================================================================
  // V1.1 F-05：并发验收。放在全局一致性检查之后，避免临时库存/流水污染
  // 「按业务键：库存变化量 = 流水 qty_change 之和」的 beforeByKey 基线。
  // ==================================================================
  console.log('\n[并发验收：条件 UPDATE 防超卖]');
  const CONCURRENT_ID = 91001;
  const CONCURRENT_BATCH = 'CONCURRENT-TEST';
  const concurrent = { scenario100: null, scenario150: null };

  function prepareConcurrentStock(onHand) {
    sql(`
      DELETE FROM wms_inventory_txn WHERE ref_order_no LIKE 'CONCURRENT-%';
      INSERT INTO wms_inventory
        (id, warehouse_id, owner_id, sku_id, location_id, batch_no,
         qty_on_hand, qty_allocated, qty_locked, version, updated_at, create_time, deleted)
      VALUES
        (${CONCURRENT_ID}, 1001, 1001, 1001, 1002, '${CONCURRENT_BATCH}',
         ${onHand}, 0, 0, 0, NOW(), NOW(), 0)
      ON DUPLICATE KEY UPDATE
         qty_on_hand = ${onHand}, qty_allocated = 0, qty_locked = 0,
         deleted = 0, updated_at = NOW();
    `);
  }

  const decreaseOnce = (n) => raw('POST', `${INVENTORY_DIRECT}/internal/inventory/decrease`, {
    inventoryId: CONCURRENT_ID,
    qty: 1,
    txnType: 'PICK',
    refNo: `CONCURRENT-${RUN}-${n}`,
    remark: `并发验收 #${n}`,
  }, internalHeaders());

  const concurrentSummary = (results) => {
    const succeeded = results.filter((r) => r.json && r.json.code === 200);
    const rejected = results.filter((r) => !r.json || r.json.code !== 200);
    return { succeeded, rejected };
  };

  const assertConcurrentFinalState = (expectedTxns) => {
    const row = sqlObjects(`SELECT qty_on_hand, qty_available
      FROM wms_inventory WHERE id = ${CONCURRENT_ID}`)[0];
    eq(Number(row.qty_on_hand), 0, '并发结束后在库量');
    ok(Number(row.qty_on_hand) >= 0, '在库量不得为负（超卖）');
    eq(Number(row.qty_available), 0, '并发结束后可用量');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn
      WHERE ref_order_no LIKE 'CONCURRENT-%'`)), expectedTxns, '流水条数');
    eq(Number(sqlOne(`SELECT COALESCE(SUM(qty_change), 0) FROM wms_inventory_txn
      WHERE ref_order_no LIKE 'CONCURRENT-%'`)), -expectedTxns, '流水合计');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn
      WHERE ref_order_no LIKE 'CONCURRENT-%' AND qty_after - qty_before <> qty_change`)),
      0, '每条流水前后台量差等于 qty_change');
  };

  await step('100 并发各扣 1 件（初始 100）→ 全部成功 / 账面归零 / 流水 100 条', async () => {
    prepareConcurrentStock(100);
    const results = await Promise.all(Array.from({ length: 100 }, (_, i) => decreaseOnce(i)));
    const { succeeded, rejected } = concurrentSummary(results);
    eq(succeeded.length, 100,
      `成功次数（首个拒绝响应：${rejected.length ? rejected[0].text.slice(0, 160) : '无'}）`);
    assertConcurrentFinalState(100);
    concurrent.scenario100 = { requests: 100, succeeded: 100, rejected: 0, txns: 100, negative: false };
    console.log(`        成功 100 / 拒绝 0 / 流水 100 / 无负数`);
  });

  await step('150 并发各扣 1 件（初始 100）→ 成功 100 / 拒绝 50 且均为库存不足 / 无超卖', async () => {
    prepareConcurrentStock(100);
    const results = await Promise.all(Array.from({ length: 150 }, (_, i) => decreaseOnce(i)));
    const { succeeded, rejected } = concurrentSummary(results);
    eq(succeeded.length, 100, '成功次数');
    eq(rejected.length, 50, '拒绝次数');
    ok(rejected.every((r) => r.json && String(r.json.msg || '').includes('库存不足')),
      '被拒请求必须都是「库存不足」，不能是死锁/连接超时/500');
    assertConcurrentFinalState(100);
    concurrent.scenario150 = { requests: 150, succeeded: 100, rejected: 50, txns: 100, negative: false };
    console.log(`        成功 100 / 拒绝 50 / 流水 100 / 无负数`);
  });

  // ================= V1.2 作业补全（移库 / 波次与拣货任务 / 报表 / 效期 / 打印） =================
  console.log('\n[V1.2 作业补全：移库 → 波次与拣货任务 → 报表与效期预警 → 单据打印]');
  const TRANSFER_ID = 90001;
  const TRANSFER_NO = `TR-E2E-${RUN}`;
  const TRANSFER_QTY = 2;
  const WAVE_ORDER_ID = 90002;
  const WAVE_ORDER_NO = `OB-WAVE-${RUN}`;

  await step('V1.2-F01 同仓移库：一出一入两条 TRANSFER 流水，单据 DONE', async () => {
    // 来源库存夹具：独立批次，避免与 V1.1 出库步骤消耗的 demo 库存纠缠
    sql(`INSERT INTO wms_inventory
      (id, warehouse_id, owner_id, sku_id, location_id, batch_no,
       qty_on_hand, qty_allocated, qty_locked, version, updated_at, create_time, deleted)
      VALUES (${TRANSFER_INV_ID}, 1001, 1001, 1001, 1001, '${TRANSFER_BATCH}',
       10, 0, 0, 0, NOW(), NOW(), 0)
      ON DUPLICATE KEY UPDATE qty_on_hand = 10, qty_allocated = 0, qty_locked = 0,
        deleted = 0, updated_at = NOW()`);
    sql(`INSERT INTO wms_transfer_order
      (id, transfer_no, warehouse_id, from_location, to_location, sku_id, batch_no, transfer_qty, status, created_at, create_time)
      VALUES (${TRANSFER_ID}, '${TRANSFER_NO}', 1001, 1001, 1002, 1001, '${TRANSFER_BATCH}', ${TRANSFER_QTY}, 'CREATED', NOW(), NOW())`);
    const beforeFrom = Number(inventoryRow(TRANSFER_INV_ID).qty_on_hand);
    const d = await api('POST', `/wms_transfer_order/${TRANSFER_ID}/execute`,
      { requestId: RID('transfer') }, '移库执行');
    eq(d.txnCount, 2, '移库应写两条流水');
    eq(inventoryRow(TRANSFER_INV_ID).qty_on_hand, beforeFrom - TRANSFER_QTY, '来源库位在库量减少');
    const target = sqlObjects(`SELECT id, qty_on_hand, qty_available FROM wms_inventory
      WHERE sku_id = 1001 AND location_id = 1002 AND batch_no = '${TRANSFER_BATCH}' AND deleted = 0`)[0];
    ok(target, '目标库位应生成库存记录');
    eq(Number(target.qty_on_hand), TRANSFER_QTY, '目标库位在库量');
    const txns = sqlObjects(`SELECT txn_type, qty_change, qty_before, qty_after
      FROM wms_inventory_txn WHERE ref_order_no = '${TRANSFER_NO}' ORDER BY id`);
    eq(txns.length, 2, '流水条数');
    ok(txns.every((t) => t.txn_type === 'TRANSFER'), '两条流水类型均应为 TRANSFER');
    eq(Number(txns[0].qty_change), -TRANSFER_QTY, '转出流水 qty_change');
    eq(Number(txns[1].qty_change), TRANSFER_QTY, '转入流水 qty_change');
    ok(txns.every((t) => Math.abs(Number(t.qty_after) - Number(t.qty_before) - Number(t.qty_change)) < 1e-6),
      '每条流水 qty_after - qty_before = qty_change');
    eq(sqlOne(`SELECT status FROM wms_transfer_order WHERE id = ${TRANSFER_ID}`) === 'DONE' ? 1 : 0, 1, '移库单状态应为 DONE');
  });

  await step('V1.2-F01 移库幂等：重复 requestId 回放且流水不增；已完成再执行被状态机拒绝', async () => {
    const d = await api('POST', `/wms_transfer_order/${TRANSFER_ID}/execute`,
      { requestId: RID('transfer') }, '移库重放');
    ok(d.replayed === true, '重复请求应返回 replayed=true');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${TRANSFER_NO}'`)),
      2, '重复请求不得新增流水');
    const r = await raw('POST', `${GATEWAY}/wms_transfer_order/${TRANSFER_ID}/execute`,
      { requestId: RID('transfer-again') });
    assert(r.json && r.json.code !== 200, '已完成单据再次执行应被拒绝');
    ok(String(r.json.msg).includes('不允许'), `应提示状态不允许，实际：${r.json.msg}`);
  });

  await step('V1.2-F02 波次：合并已分配出库单 → 生成波次与拣货任务', async () => {
    sql(`INSERT INTO wms_outbound_order
      (id, order_no, order_type, warehouse_id, owner_id, status, carrier, created_at, create_time)
      VALUES (${WAVE_ORDER_ID}, '${WAVE_ORDER_NO}', 'SALES', 1001, 1001, 'CREATED', 'SF-EXPRESS', NOW(), NOW())`);
    sql(`INSERT INTO wms_outbound_order_item
      (id, order_id, line_no, sku_id, batch_no, order_qty, allocated_qty, picked_qty, shipped_qty, status, create_time)
      VALUES (90001, ${WAVE_ORDER_ID}, 1, 1001, '', 2, 0, 0, 0, 'PENDING', NOW())`);
    const alloc = await api('POST', `/wms_outbound_order/${WAVE_ORDER_ID}/allocate`,
      { requestId: RID('wave-allocate') }, '波次前分配');
    eq(alloc.status === 'ALLOCATED' ? 1 : 0, 1, '出库单应为 ALLOCATED');
    const d = await api('POST', '/wms_wave/generate',
      { warehouseId: 1001, carrier: 'SF-EXPRESS', requestId: RID('wave-generate') }, '生成波次');
    ok(d.waveNo, '应返回波次号');
    eq(d.orderCount, 1, '合并出库单数');
    ok(d.taskCount >= 1, '应生成至少 1 条拣货任务');
    eq(sqlOne(`SELECT status FROM wms_outbound_order WHERE id = ${WAVE_ORDER_ID}`) === 'PICKING' ? 1 : 0, 1, '出库单应进入 PICKING');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_pick_task WHERE wave_no = '${d.waveNo}' AND status = 'PENDING'`)),
      d.taskCount, '拣货任务条数应与返回一致');
  });

  await step('V1.2-F02 拣货任务确认：经库存唯一入口扣减，幂等不重复扣减', async () => {
    const waveNo = sqlOne(`SELECT wave_no FROM wms_wave WHERE warehouse_id = 1001 ORDER BY id DESC LIMIT 1`);
    const task = sqlObjects(`SELECT id, task_no, sku_id, task_qty, location_id, batch_no FROM wms_pick_task
      WHERE wave_no = '${waveNo}' ORDER BY id LIMIT 1`)[0];
    ok(task, '应存在拣货任务');
    // 同一库位可能有多批次库存行，必须按任务上的批次精确定位，否则会核对到别的行
    const inv = sqlObjects(`SELECT id, qty_on_hand FROM wms_inventory
      WHERE sku_id = ${task.sku_id} AND location_id = ${task.location_id}
        AND batch_no = '${task.batch_no}' AND deleted = 0 ORDER BY id LIMIT 1`)[0];
    ok(inv, `任务对应库存行应存在（库位 ${task.location_id} 批次 ${task.batch_no}）`);
    const before = Number(inv.qty_on_hand);
    const d = await api('POST', `/wms_pick_task/${task.id}/confirm`,
      { requestId: RID('picktask') }, '确认拣货任务');
    eq(d.status === 'DONE' ? 1 : 0, 1, `任务状态应为 DONE（实际 ${d.status}）`);
    eq(d.inventorySync === true ? 1 : 0, 1, 'F-01 事务消息：拣货任务确认应同步确认 inventorySync=true（OUTBOUND_PICK）');
    eq(Number(sqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${inv.id}`)),
      before - Number(task.task_qty), '任务确认后库存扣减');
    const txnBefore = Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${WAVE_ORDER_NO}'`));
    ok(txnBefore >= 1, '应写入拣货流水');
    const replay = await api('POST', `/wms_pick_task/${task.id}/confirm`,
      { requestId: RID('picktask') }, '确认拣货重放');
    ok(replay.replayed === true, '重复确认应回放');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${WAVE_ORDER_NO}'`)),
      txnBefore, '重复确认不得新增流水');
    eq(sqlOne(`SELECT status FROM wms_outbound_order WHERE id = ${WAVE_ORDER_ID}`) === 'PICKED' ? 1 : 0, 1, '出库单应进入 PICKED');
  });

  await step('V1.2-F03/F05 报表与效期预警：口径来自流水，临期/过期可查', async () => {
    // 效期夹具：V1.1 出库已把最早效期批次拣空，这里单独造一行已过期库存用于断言
    sql(`INSERT INTO wms_inventory
      (id, warehouse_id, owner_id, sku_id, location_id, batch_no, production_date, expiry_date,
       qty_on_hand, qty_allocated, qty_locked, version, updated_at, create_time, deleted)
      VALUES (91003, 1001, 1001, 1001, 1003, 'EXP-E2E', DATE_SUB(CURDATE(), INTERVAL 185 DAY),
        DATE_SUB(CURDATE(), INTERVAL 5 DAY), 5, 0, 0, 0, NOW(), NOW(), 0)
      ON DUPLICATE KEY UPDATE expiry_date = DATE_SUB(CURDATE(), INTERVAL 5 DAY),
        qty_on_hand = 5, qty_allocated = 0, qty_locked = 0, deleted = 0, updated_at = NOW()`);
    const sum = await api('GET', '/wms_inventory/reports/summary', undefined, '收发存汇总');
    ok(Array.isArray(sum.rows) && sum.rows.length >= 1, '收发存汇总应有行');
    ok(String(sum.caliber).includes('流水'), '应返回口径说明');
    const aging = await api('GET', '/wms_inventory/reports/aging', undefined, '库龄');
    ok(Array.isArray(aging.buckets) && aging.buckets.length === 5, '库龄应有 5 个分桶');
    const turnover = await api('GET', '/wms_inventory/reports/turnover?days=30', undefined, '周转率');
    ok(Array.isArray(turnover.rows), '周转率应返回行');
    const slow = await api('GET', '/wms_inventory/reports/slow-moving?days=90', undefined, '呆滞料');
    ok(Array.isArray(slow.rows), '呆滞料应返回行');
    const exp = await api('GET', '/wms_inventory/reports/expiry-alerts?days=30', undefined, '效期预警');
    ok(Array.isArray(exp.rows) && exp.rows.length >= 1, '应返回效期预警批次');
    const hit = exp.rows.find((r) => r.batchNo === 'EXP-E2E');
    ok(hit, '应命中夹具批次 EXP-E2E');
    eq(hit.status === 'EXPIRED' ? 1 : 0, 1, '已过效期批次应标为 EXPIRED');
    eq(hit.daysLeft, -5, '过期批次 daysLeft 应为 -5');
    const bad = await raw('GET', `${GATEWAY}/wms_inventory/reports/expiry-alerts?days=0`);
    assert(bad.json && bad.json.code !== 200, 'days=0 应被拒绝');
  });

  await step('V1.2-F04 单据打印：四类单据返回头+明细，不存在返回 40400', async () => {
    const ib = await api('GET', '/wms_inbound_order/1001/print', undefined, '入库单打印');
    ok(ib.header && Array.isArray(ib.items) && ib.items.length === 3, '入库单打印应含头+3 明细');
    const ob = await api('GET', '/wms_outbound_order/1001/print', undefined, '出库单打印');
    ok(ob.header && Array.isArray(ob.items), '出库单打印应含头+明细');
    const tr = await api('GET', `/wms_transfer_order/${TRANSFER_ID}/print`, undefined, '移库单打印');
    ok(tr.header && Array.isArray(tr.items) && tr.items.length === 1, '移库单打印应含头+1 行');
    const missing = await raw('GET', `${GATEWAY}/wms_inbound_order/999999/print`);
    assert(missing.json && missing.json.code === 40400,
      `不存在单据应返回 40400，实际：${missing.text.slice(0, 120)}`);
  });

  // ==========================================================================
  // V2.0 生产可用（F-01~F-08）：不加新业务功能，验证架构债修复
  // ==========================================================================
  console.log('\n[V2.0 生产可用：库存独立库 / 事务消息 / 可观测 / 签名鉴权 / 迁移版本化]');

  await step('V2.0-F02 库存域独立库：wms_inventory 库 + 7 张域表 + 消费幂等表就位，主库不残留旧库存表', async () => {
    eq(sqlRawOne(`SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name = 'wms_inventory'`),
      1, '应存在 wms_inventory 库（SHOW DATABASES）');
    const seven = `'wms_inventory','wms_inventory_txn','wms_inventory_lock','wms_allocation',
      'wms_stocktake_order','wms_stocktake_item','wms_transfer_order'`;
    eq(sqlRawOne(`SELECT COUNT(*) FROM information_schema.tables
      WHERE table_schema = 'wms_inventory' AND table_name IN (${seven})`),
      7, '库存库应含 7 张库存域表');
    eq(sqlRawOne(`SELECT COUNT(*) FROM information_schema.tables
      WHERE table_schema = 'wms_warehouse' AND table_name IN (${seven})`),
      0, '主库不应残留库存域旧表（避免双写源）');
    eq(sqlRawOne(`SELECT COUNT(*) FROM information_schema.tables
      WHERE table_schema = 'wms_inventory' AND table_name IN ('wms_request_log','wms_mq_consume_log')`),
      2, '库存库应含自己的 request_log 副本与消费幂等表');
  });

  await step('V2.0-F07 迁移版本化：schema_version 记录 SQL 迁移 + 数据搬迁 + 旧表清理', async () => {
    ok(Number(sqlOne('SELECT COUNT(*) FROM schema_version')) >= 5, 'schema_version 至少记录 5 个版本');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM schema_version
      WHERE version IN ('V2.0__wms_inventory_split','V2.0__copy_inventory_data',
                        'V2.0__drop_legacy_inventory_tables')`)),
      3, 'V2.0 三个迁移步骤都应有版本记录');
  });

  await step('V2.0-F01 事务消息（入库上架 / 出库拣货 / 波次确认）：台账 CONSUMED + 消费幂等 + traceId 透传', async () => {
    const putMsg = sqlObjects(`SELECT event_id, event_type, status, trace_id, retry_count
      FROM wms_mq_message WHERE biz_key = '${IN_NO}' ORDER BY id DESC LIMIT 1`)[0];
    ok(putMsg, '上架应写消息台账（wms_mq_message）');
    ok(putMsg.event_type === 'INBOUND_INCREASE', `上架台账事件类型应为 INBOUND_INCREASE，实际 ${putMsg.event_type}`);
    ok(putMsg.status === 'CONSUMED', `上架台账应已 CONSUMED，实际 ${putMsg.status}`);
    ok(/^[0-9a-f]{16}$/.test(putMsg.trace_id), `台账 traceId 应为 16 位 hex，实际 ${putMsg.trace_id}`);
    ok(putMsg.trace_id === TRACE_ID, `台账 traceId 应等于请求头 X-Trace-Id（期望 ${TRACE_ID}，实际 ${putMsg.trace_id}）`);
    eq(sqlOne(`SELECT COUNT(*) FROM wms_inventory.wms_mq_consume_log WHERE event_id = '${putMsg.event_id}'`),
      1, '消费幂等表应恰好 1 条（重复投递会被 event_id 唯一键挡住）');

    const pickMsg = sqlObjects(`SELECT event_id, event_type, status FROM wms_mq_message
      WHERE biz_key = '${OUT_NO}' ORDER BY id DESC LIMIT 1`)[0];
    ok(pickMsg, '出库拣货应写消息台账');
    ok(pickMsg.event_type === 'OUTBOUND_PICK', `拣货台账事件类型应为 OUTBOUND_PICK，实际 ${pickMsg.event_type}`);
    ok(pickMsg.status === 'CONSUMED', `拣货台账应已 CONSUMED，实际 ${pickMsg.status}`);

    const waveMsg = sqlObjects(`SELECT event_id, event_type, status FROM wms_mq_message
      WHERE biz_key LIKE 'OB-WAVE-%' ORDER BY id DESC LIMIT 1`)[0];
    ok(waveMsg, '波次拣货任务确认应写消息台账');
    ok(waveMsg.event_type === 'OUTBOUND_PICK', `波次台账事件类型应为 OUTBOUND_PICK，实际 ${waveMsg.event_type}`);
    ok(waveMsg.status === 'CONSUMED', `波次台账应已 CONSUMED，实际 ${waveMsg.status}`);
  });

  await step('V2.0-F03 台账查询 / 重放幂等 / 不存在 40400 / FAILED+死信重放落 CONSUMED 且流水不增', async () => {
    const listRes = await raw('GET', `${INVENTORY_DIRECT}/internal/mq/messages?status=CONSUMED&limit=50`,
      undefined, internalHeaders());
    assert(listRes.json && listRes.json.code === 200, `台账列表应 200：${listRes.text.slice(0, 120)}`);
    ok(Array.isArray(listRes.json.data) && listRes.json.data.some((m) => m.status === 'CONSUMED'),
      '台账列表应返回 CONSUMED 记录');

    // 1) 重放已成功事件：直接返回「无需重放」，流水不增
    const pickMsg = sqlObjects(`SELECT event_id FROM wms_mq_message
      WHERE biz_key = '${OUT_NO}' ORDER BY id DESC LIMIT 1`)[0];
    const txnBefore = Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${OUT_NO}'`));
    const skip = await raw('POST', `${INVENTORY_DIRECT}/internal/mq/replay/${pickMsg.event_id}`,
      undefined, internalHeaders());
    assert(skip.json && skip.json.code === 200, `重放已消费事件应返回 200 业务码：${skip.text.slice(0, 120)}`);
    ok(skip.json.data && skip.json.data.replayed === false, '已消费事件重放应标记 replayed=false');
    ok(String(skip.json.data.reason || '').includes('无需重放'), '应说明已消费无需重放');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${OUT_NO}'`)),
      txnBefore, '重放已消费事件不得新增流水');

    // 2) 重放不存在的 eventId → 40400
    const nf = await raw('POST', `${INVENTORY_DIRECT}/internal/mq/replay/e2e-no-such-${RUN}`,
      undefined, internalHeaders());
    assert(nf.json && nf.json.code === 40400, `不存在的事件应返回 40400：${nf.text.slice(0, 120)}`);

    // 3) 模拟「重试超限进死信」的台账行：FAILED(16) + 死信行 + 消费幂等表已存在（证明重放幂等不重复扣加）
    const deadId = `e2e-dead-${RUN}`;
    const payload = JSON.stringify({
      eventId: deadId, eventType: 'INBOUND_INCREASE', bizKey: 'E2E-DEAD', orderId: 0,
      traceId: 'e2e', occurredAt: Date.now(), lines: [],
    });
    sql(`INSERT INTO wms_inventory.wms_mq_consume_log (event_id, event_type)
      VALUES ('${deadId}', 'INBOUND_INCREASE')`);
    sql(`INSERT INTO wms_mq_message (event_id, event_type, topic, biz_key, payload, status, retry_count, error_msg, trace_id)
      VALUES ('${deadId}', 'INBOUND_INCREASE', 'WMS_INVENTORY_EVENT', 'E2E-DEAD', '${payload}', 'FAILED', 16, 'e2e 模拟超限', 'e2e')`);
    sql(`INSERT INTO wms_mq_dead_letter (event_id, event_type, payload, error_msg, retry_count, replayed)
      VALUES ('${deadId}', 'INBOUND_INCREASE', '${payload}', 'e2e 模拟超限', 16, 0)`);
    const txnAllBefore = Number(sqlOne('SELECT COUNT(*) FROM wms_inventory_txn'));
    const dl = await raw('POST', `${INVENTORY_DIRECT}/internal/mq/replay/${deadId}`,
      undefined, internalHeaders());
    assert(dl.json && dl.json.code === 200, `死信重放应成功：${dl.text.slice(0, 160)}`);
    ok(dl.json.data && dl.json.data.replayed === true, 'FAILED 台账行重放应执行 replayed=true');
    ok(dl.json.data.applied === false, '消费幂等表已命中 → applied=false（不重复写库存）');
    eq(sqlOne(`SELECT status FROM wms_mq_message WHERE event_id = '${deadId}'`) === 'CONSUMED' ? 1 : 0,
      1, '重放后台账应转为 CONSUMED');
    eq(sqlOne(`SELECT replayed FROM wms_mq_dead_letter WHERE event_id = '${deadId}'`), 1,
      '死信行应标记 replayed=1');
    eq(Number(sqlOne('SELECT COUNT(*) FROM wms_inventory_txn')), txnAllBefore, '重放幂等不得新增流水');
    sql(`DELETE FROM wms_inventory.wms_mq_consume_log WHERE event_id = '${deadId}';
         DELETE FROM wms_mq_dead_letter WHERE event_id = '${deadId}';
         DELETE FROM wms_mq_message WHERE event_id = '${deadId}';`);
  });

  await step('V2.0-F04 链路与可观测：网关回显 X-Trace-Id、wms-health 全 UP、monitor 指标可读', async () => {
    const echo = await raw('GET', `${GATEWAY}/wms_inbound_order/1001`, undefined,
      { ...HEADERS, 'X-Trace-Id': TRACE_ID });
    ok(echo.headers && echo.headers.get('x-trace-id') === TRACE_ID,
      `网关应回显 X-Trace-Id=${TRACE_ID}，实际 ${echo.headers && echo.headers.get('x-trace-id')}`);

    const health = await raw('GET', `${INVENTORY_DIRECT}/actuator/wms-health`, undefined,
      { 'Content-Type': 'application/json' });
    assert(health.json && health.json.status === 'UP', `wms-health 应 UP：${health.text.slice(0, 160)}`);
    ok(health.json.inventory && health.json.inventory.dbUp === true, '健康聚合：库存库数据源可用');
    eq(health.json.inventory.identityViolations, 0, '健康聚合：恒等式偏离数应为 0');
    ok(health.json.mq && health.json.mq.enabled === true && health.json.mq.consumerUp === true,
      '健康聚合：MQ 已启用且消费端在跑');

    const metrics = await raw('GET', `${INVENTORY_DIRECT}/internal/monitor/metrics`, undefined, internalHeaders());
    assert(metrics.json && metrics.json.code === 200, `指标接口应 200：${metrics.text.slice(0, 160)}`);
    const m = metrics.json.data;
    eq(m.identityViolations, 0, '指标：恒等式偏离数=0');
    ok(typeof m.consumeLogRows === 'number' && m.consumeLogRows >= 3, '指标：消费幂等表行数 >= 3（上架/拣货/波次）');
    ok(typeof m.msgConsumed === 'number' && m.msgConsumed >= 3, '指标：台账 CONSUMED 数 >= 3');
    ok(typeof m.deadLetterRows === 'number' && m.deadLetterRows >= 0, '指标：死信数可读');
    ok(typeof m.msgSent === 'number' && typeof m.msgFailed === 'number' && typeof m.msgDead === 'number',
      '指标：消息状态计数齐全');
  });

  await step('V2.0-F08 网关统一鉴权 + 权限缺省拒绝：无效 token 401、无权限点 403、映射缺失 GET 也 403', async () => {
    const bad = await raw('GET', `${GATEWAY}/wms_inbound_order/1001`, undefined,
      { 'Content-Type': 'application/json', Authorization: 'Bearer e2e-invalid-token' });
    assert(bad.status === 401, `无效 token 网关应直接 401，实际 HTTP ${bad.status}：${bad.text.slice(0, 120)}`);

    // 只插会话、不绑角色菜单的普通用户：perms 为空
    const weakToken = `e2e-weak-${RUN}`;
    sql(`INSERT INTO sys_session (token, username, login_ip, expire_time)
      VALUES ('${weakToken}', 'e2e-noperm-${RUN}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
    const weakHeaders = { 'Content-Type': 'application/json', Authorization: `Bearer ${weakToken}` };

    const reg = await raw('GET', `${GATEWAY}/wms_inbound_order/1001`, undefined, weakHeaders);
    assert(reg.status === 403 || (reg.json && reg.json.code === 403),
      `有业务权限点的 GET 对无权限用户应 403，实际 HTTP ${reg.status}：${reg.text.slice(0, 120)}`);

    const miss = await raw('GET', `${GATEWAY}/system/oper-log/page?pageNum=1&pageSize=1`, undefined, weakHeaders);
    assert(miss.status === 403 || (miss.json && miss.json.code === 403),
      `映射缺失的 GET 不再放行，应 403，实际 HTTP ${miss.status}：${miss.text.slice(0, 120)}`);

    sql(`DELETE FROM sys_session WHERE token = '${weakToken}'`);

    // 超管仍直通（基座 sys 端点未注册权限点，admin 必须可用）
    const admin = await raw('GET', `${GATEWAY}/system/oper-log/page?pageNum=1&pageSize=1`);
    assert(admin.json && admin.json.code === 200, `admin 访问未注册端点应直通：${admin.text.slice(0, 120)}`);
  });

  await step('V2.0-F08 服务间签名：合法放行；同签名重放 / 篡改 / 过期时间戳均 403；/internal/health 免签名', async () => {
    const body = { warehouseId: 1001, ownerId: 1001, skuId: 1001 };
    const signed = internalHeaders('e2e-sign');
    const okRes = await raw('POST', `${INVENTORY_DIRECT}/internal/inventory/fefo-candidates`, body, signed);
    assert(okRes.json && okRes.json.code === 200, `合法签名应 200：${okRes.text.slice(0, 160)}`);

    const dup = await raw('POST', `${INVENTORY_DIRECT}/internal/inventory/fefo-candidates`, body, signed);
    assert(dup.json && dup.json.code === 403, `同一签名重放应 403（nonce 唯一键），实际：${dup.text.slice(0, 160)}`);

    const tampered = internalHeaders('e2e-sign');
    tampered['X-Internal-Signature'] = '0'.repeat(64);
    const tamper = await raw('POST', `${INVENTORY_DIRECT}/internal/inventory/fefo-candidates`, body, tampered);
    assert(tamper.json && tamper.json.code === 403, `签名被篡改应 403，实际：${tamper.text.slice(0, 160)}`);

    const oldTs = String(Date.now() - 10 * 60 * 1000);
    const oldNonce = randomBytes(16).toString('hex');
    const oldCaller = 'e2e-old';
    const oldSig = createHmac('sha256', INTERNAL_TOKEN)
      .update(`${oldCaller}\n${oldTs}\n${oldNonce}`).digest('hex');
    const stale = await raw('POST', `${INVENTORY_DIRECT}/internal/inventory/fefo-candidates`, body, {
      'Content-Type': 'application/json',
      'X-Internal-Token': INTERNAL_TOKEN,
      'X-Internal-Caller': oldCaller,
      'X-Internal-Timestamp': oldTs,
      'X-Internal-Nonce': oldNonce,
      'X-Internal-Signature': oldSig,
    });
    assert(stale.json && stale.json.code === 403, `5 分钟窗口外的时间戳应 403，实际：${stale.text.slice(0, 160)}`);

    const h = await raw('GET', `${INVENTORY_DIRECT}/internal/health`, undefined,
      { 'Content-Type': 'application/json' });
    assert(h.json && h.json.status === 'UP', `/internal/health 应免签名可访问：${h.text.slice(0, 160)}`);
  });

  // ==========================================================================
  // V3.1 条码与 PDA 在线作业（F-01~F-08；复用 V1.0~V2.0 唯一写入口与幂等）
  // ==========================================================================
  console.log('\n[V3.1 条码与 PDA 在线作业：条码规则 → 标签模板 → 任务池 → 扫码防错 → 收货/上架/拣货/复核/发运]');
  const PDA_IN_ID = 90003;
  const PDA_OUT_ID = 90004;
  const PDA_IN_NO = `IB-PDA-${RUN}`;
  const PDA_OUT_NO = `OB-PDA-${RUN}`;
  const PDA_BATCH = `PDA-${RUN.slice(0, 6)}`;
  const PDA_SKU_BARCODE = '6900000000011';
  const PDA_LOC_OK = 'A-01-01';
  const PDA_LOC_BAD = 'A-01-02';
  const PDA_RECEIVE_RID = `e2e-pda-receive-${RUN}`;
  const PDA_PUTAWAY_RID = `e2e-pda-putaway-${RUN}`;
  const PDA_PICK_RID = `e2e-pda-pick-${RUN}`;
  const PDA_CHECK_FAIL_RID = `e2e-pda-check-fail-${RUN}`;
  const PDA_CHECK_OK_RID = `e2e-pda-check-ok-${RUN}`;
  const PDA_SHIP_RID = `e2e-pda-ship-${RUN}`;
  let pdaPoolId = null;
  let pdaPickPoolId = null;

  await step('V3.1-F01 条码规则：生成/解析/MOD10 与 MOD37 校验位/自定义规则 CRUD', async () => {
    const rules = await api('POST', '/pda/barcode/rules/page', { pageNum: 1, pageSize: 50 }, '条码规则分页');
    ok(rules.total >= 3, `种子条码规则应 ≥ 3 条，实际 ${rules.total}`);
    for (const [code, prefix, docType] of [['RULE-SKU', 'SKU', 'SKU'], ['RULE-LOC', 'LOC', 'LOCATION'], ['RULE-LOT', 'LOT', 'LOT']]) {
      const g = await api('POST', '/pda/barcode/generate', { ruleCode: code }, `生成 ${code}`);
      ok(String(g.barcode).startsWith(prefix), `${code} 生成码应以 ${prefix} 开头：${g.barcode}`);
      ok(Number(g.seq) > 0, `${code} 流水号应为正数`);
      const pr = await raw('POST', `${GATEWAY}/pda/barcode/parse`, { barcode: g.barcode });
      assert(pr.json && pr.json.code === 200,
        `${code} 解析失败（码=${g.barcode} 长度=${String(g.barcode).length}）：${pr.text.slice(0, 160)}`);
      const p = pr.json.data;
      eq(p.checkDigitValid === true ? 1 : 0, 1, `${code} 校验位应有效`);
      eq(p.docType === docType ? 1 : 0, 1, `${code} 解析 docType 应一致`);
      const tampered = g.barcode.slice(0, -1) + (g.barcode.slice(-1) === '0' ? '1' : '0');
      const bad = await raw('POST', `${GATEWAY}/pda/barcode/parse`, { barcode: tampered });
      assert(bad.json && bad.json.code === 40001, `${code} 篡改校验位应 40001，实际：${bad.text.slice(0, 120)}`);
    }
    const custom = await api('POST', '/pda/barcode/rules', {
      ruleCode: `E2E-${RUN}`, ruleName: 'E2E 临时规则', docType: 'SKU', prefix: 'E2E',
      seqLen: 4, barcodeType: 'CODE128', checkDigit: 'MOD37', includeDate: 0, status: 1
    }, '新增条码规则');
    ok(custom.id, '新增规则应返回 id');
    const cg = await api('POST', '/pda/barcode/generate', { ruleCode: `E2E-${RUN}` }, '生成自定义码');
    const cp = await api('POST', '/pda/barcode/parse', { barcode: cg.barcode }, '解析自定义码');
    eq(cp.checkDigitValid === true ? 1 : 0, 1, 'MOD37 校验位应有效');
    const upd = await api('PUT', '/pda/barcode/rules',
      { id: custom.id, ruleCode: `E2E-${RUN}`, ruleName: 'E2E 已更新', docType: 'SKU', prefix: 'E2E',
        seqLen: 4, barcodeType: 'CODE128', checkDigit: 'MOD37', includeDate: 0, status: 1 }, '修改规则');
    eq(upd.updated, 1, '规则应更新 1 行');
    const del = await api('DELETE', `/pda/barcode/rules/${custom.id}`, undefined, '删除规则');
    eq(del.deleted, 1, '规则应逻辑删除 1 行');
  });

  await step('V3.1-F02 标签模板：3 套模板渲染真实字段 + 模板 CRUD', async () => {
    const tpls = await api('POST', '/pda/label/templates/page', {}, '标签模板分页');
    ok(tpls.total >= 3, `种子标签模板应 ≥ 3 套，实际 ${tpls.total}`);
    const sku = await api('POST', '/pda/label/render', {
      templateCode: 'TPL-SKU',
      fields: { skuCode: 'SKU-1001', skuName: '纯棉T恤 白色 L', barcode: PDA_SKU_BARCODE, spec: 'L', unit: '件' }
    }, '渲染 SKU 标签');
    ok(String(sku.html).includes('纯棉T恤 白色 L') && String(sku.html).includes(PDA_SKU_BARCODE),
      'SKU 标签应含商品名与条码');
    eq(sku.widthMm, 60, 'SKU 标签宽度');
    const loc = await api('POST', '/pda/label/render', {
      templateCode: 'TPL-LOC', fields: { locationCode: PDA_LOC_OK, zoneCode: '1002', barcode: 'LOC1001' }
    }, '渲染库位标签');
    ok(String(loc.html).includes(PDA_LOC_OK), '库位标签应含库位码');
    const lot = await api('POST', '/pda/label/render', {
      templateCode: 'TPL-LOT', fields: { skuName: '纯棉T恤', batchNo: PDA_BATCH, barcode: 'LOT1', expiryDate: '2027-01-01' }
    }, '渲染批次标签');
    ok(String(lot.html).includes(PDA_BATCH) && String(lot.html).includes('2027-01-01'), '批次标签应含批次与效期');
    const custom = await api('POST', '/pda/label/templates', {
      templateCode: `E2E-TPL-${RUN}`, templateName: 'E2E 标签', docType: 'SKU', widthMm: 50, heightMm: 30,
      content: '<div>${code}</div>', fieldSpec: '["code"]', status: 1
    }, '新增标签模板');
    ok(custom.id, '新增模板应返回 id');
    const cr = await api('POST', '/pda/label/render', { templateCode: `E2E-TPL-${RUN}`, fields: { code: 'OK-123' } }, '渲染自定义模板');
    ok(String(cr.html).includes('OK-123'), '自定义模板应渲染字段');
    const del = await api('DELETE', `/pda/label/templates/${custom.id}`, undefined, '删除标签模板');
    eq(del.deleted, 1, '模板应逻辑删除 1 行');
  });

  await step('V3.1-F04 任务池：同步待作业任务、抢单互斥、释放、指派与进度', async () => {
    // 独立于 V1.0 seed 的 PDA 作业夹具
    sql(`INSERT INTO wms_inbound_order
      (id, order_no, order_type, warehouse_id, owner_id, status, created_at, create_time)
      VALUES (${PDA_IN_ID}, '${PDA_IN_NO}', 'PURCHASE', 1001, 1001, 'CREATED', NOW(), NOW())`);
    sql(`INSERT INTO wms_inbound_order_item
      (id, order_id, line_no, sku_id, batch_no, expected_qty, received_qty, putaway_qty, location_id, status, create_time)
      VALUES (900031, ${PDA_IN_ID}, 1, 1001, '${PDA_BATCH}', 10, 0, 0, 1001, 'PENDING', NOW())`);
    sql(`INSERT INTO wms_putaway_task
      (id, task_no, order_id, item_id, sku_id, from_location, to_location, batch_no, task_qty, done_qty, status, created_at, create_time)
      VALUES (900031, 'PW-PDA-${RUN}', ${PDA_IN_ID}, 900031, 1001, 1003, 1001, '${PDA_BATCH}', 10, 0, 'PENDING', NOW(), NOW())`);
    const synced = await api('POST', '/pda/tasks/sync', {}, '同步任务池');
    ok(synced.added >= 1, `同步应至少新增 1 条池任务，实际 ${synced.added}`);
    const pool = await api('POST', '/pda/tasks/pool', { orderId: PDA_IN_ID, pageNum: 1, pageSize: 50 }, '查询任务池');
    const mine = pool.records.find((r) => Number(r.orderId) === PDA_IN_ID);
    ok(mine, '应查到 PDA 上架池任务');
    pdaPoolId = mine.id;
    eq(mine.status === 'POOL' ? 1 : 0, 1, '新同步池任务应为 POOL');
    eq(mine.taskType === 'PUTAWAY' ? 1 : 0, 1, '池任务类型应为 PUTAWAY');
    const c1 = await api('POST', '/pda/tasks/claim', { poolId: pdaPoolId, assignee: 'admin' }, '抢单');
    eq(c1.status === 'ASSIGNED' ? 1 : 0, 1, '抢单后状态应为 ASSIGNED');
    eq(sqlOne(`SELECT assignee_id FROM wms_putaway_task WHERE id = 900031`),
      sqlOne(`SELECT id FROM sys_user WHERE username = 'admin' AND deleted = 0`), '原上架任务 assignee_id 应同步');
    const c2 = await raw('POST', `${GATEWAY}/pda/tasks/claim`, { poolId: pdaPoolId, assignee: 'admin' });
    assert(c2.json && c2.json.code === 40001, `重复抢单应被拒绝，实际：${c2.text.slice(0, 120)}`);
    const rel = await api('POST', '/pda/tasks/release', { poolId: pdaPoolId }, '释放任务');
    eq(rel.status === 'POOL' ? 1 : 0, 1, '释放后状态应为 POOL');
    eq(sqlOne(`SELECT status FROM wms_putaway_task WHERE id = 900031`) === 'PENDING' ? 1 : 0, 1, '原任务应回到 PENDING');
    const asg = await api('POST', '/pda/tasks/assign', { poolId: pdaPoolId, assignee: 'admin' }, '指派任务');
    eq(asg.status === 'ASSIGNED' ? 1 : 0, 1, '指派后状态应为 ASSIGNED');
    const prog = await api('POST', '/pda/tasks/progress', { warehouseId: 1001 }, '任务进度统计');
    ok(prog.total >= 1 && prog.byStatus && prog.byAssignee && prog.byAssignee.admin >= 1, '进度统计应含 admin 的已指派任务');
  });

  await step('V3.1-F03 扫码防错：SKU / 库位 / 批次 / 数量四重校验与通过', async () => {
    const badSku = await raw('POST', `${GATEWAY}/pda/scan/verify`, {
      action: 'RECEIVE', orderId: PDA_IN_ID, skuBarcode: '6900000000099', qty: 1
    });
    assert(badSku.json && badSku.json.code === 40001, `未知 SKU 应 40001：${badSku.text.slice(0, 120)}`);
    const badBatch = await raw('POST', `${GATEWAY}/pda/scan/verify`, {
      action: 'RECEIVE', orderId: PDA_IN_ID, skuBarcode: PDA_SKU_BARCODE, batchNo: 'WRONG-BATCH', qty: 1
    });
    assert(badBatch.json && badBatch.json.code === 40001 && String(badBatch.json.msg).includes('批次不符'),
      `错批次应拦截并提示批次不符：${badBatch.text.slice(0, 120)}`);
    const badQty = await raw('POST', `${GATEWAY}/pda/scan/verify`, {
      action: 'RECEIVE', orderId: PDA_IN_ID, skuBarcode: PDA_SKU_BARCODE, qty: 999
    });
    assert(badQty.json && badQty.json.code === 40001 && String(badQty.json.msg).includes('数量超出剩余'),
      `超量应拦截：${badQty.text.slice(0, 120)}`);
    const badLoc = await raw('POST', `${GATEWAY}/pda/scan/verify`, {
      action: 'PUTAWAY', orderId: PDA_IN_ID, skuBarcode: PDA_SKU_BARCODE, locationCode: PDA_LOC_BAD, qty: 1
    });
    assert(badLoc.json && badLoc.json.code === 40001 && String(badLoc.json.msg).includes('库位不符'),
      `错库位应拦截并提示库位不符：${badLoc.text.slice(0, 120)}`);
    const good = await api('POST', '/pda/scan/verify', {
      action: 'RECEIVE', orderId: PDA_IN_ID, skuBarcode: PDA_SKU_BARCODE,
      locationCode: PDA_LOC_OK, batchNo: PDA_BATCH, qty: 10
    }, '扫码防错通过');
    eq(good.passed === true ? 1 : 0, 1, '四重校验应通过');
    ok(String(good.matched.itemId) === '900031', '应匹配入库明细 900031');
    eq(good.matched.remainQty, 10, '剩余收货量应为 10');
  });

  await step('V3.1-F05/F06 PDA 收货与上架：经既有业务端点 + requestId 幂等 + 池任务完成', async () => {
    const rec = await api('POST', '/pda/receive', {
      requestId: PDA_RECEIVE_RID, orderId: PDA_IN_ID, skuBarcode: PDA_SKU_BARCODE,
      locationCode: PDA_LOC_OK, batchNo: PDA_BATCH, qty: 10
    }, 'PDA 收货');
    ok(String(rec.scanMatched.skuCode) === 'SKU-1001', '收货应匹配 SKU-1001');
    eq(Number(sqlOne(`SELECT received_qty FROM wms_inbound_order_item WHERE id = 900031`)), 10, '明细实收数量');
    const receiptBefore = Number(sqlOne(`SELECT COUNT(*) FROM wms_receipt_record WHERE order_id = ${PDA_IN_ID}`));
    eq(receiptBefore, 1, '收货记录应写 1 条');
    const recReplay = await api('POST', '/pda/receive', {
      requestId: PDA_RECEIVE_RID, orderId: PDA_IN_ID, skuBarcode: PDA_SKU_BARCODE,
      locationCode: PDA_LOC_OK, batchNo: PDA_BATCH, qty: 10
    }, 'PDA 收货重放');
    ok(recReplay.replayed === true, '重复 requestId 收货应回放');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_receipt_record WHERE order_id = ${PDA_IN_ID}`)),
      receiptBefore, '重放不新增收货记录');

    const put = await api('POST', '/pda/putaway', {
      requestId: PDA_PUTAWAY_RID, orderId: PDA_IN_ID, skuBarcode: PDA_SKU_BARCODE,
      locationCode: PDA_LOC_OK, batchNo: PDA_BATCH, qty: 10, poolId: pdaPoolId
    }, 'PDA 上架');
    eq(put.inventorySync === true ? 1 : 0, 1, 'PDA 上架应走 V2.0 事务消息并同步确认');
    eq(put.poolStatus === 'DONE' ? 1 : 0, 1, '上架成功后池任务应置 DONE');
    eq(sqlOne(`SELECT status FROM wms_task_pool WHERE id = ${pdaPoolId}`) === 'DONE' ? 1 : 0, 1, '池任务落库 DONE');
    eq(Number(sqlOne(`SELECT putaway_qty FROM wms_inbound_order_item WHERE id = 900031`)), 10, '明细上架数量');
    eq(sqlOne(`SELECT status FROM wms_inbound_order WHERE id = ${PDA_IN_ID}`) === 'PUTAWAY_DONE' ? 1 : 0, 1, '入库单应 PUTAWAY_DONE');
    const inv = sqlObjects(`SELECT id, qty_on_hand, expiry_date FROM wms_inventory
      WHERE sku_id = 1001 AND location_id = 1001 AND batch_no = '${PDA_BATCH}' AND deleted = 0`)[0];
    ok(inv, 'PDA 上架应生成库存行');
    eq(Number(inv.qty_on_hand), 10, 'PDA 上架后在库量');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${PDA_IN_NO}'`)), 1, '上架流水应写 1 条');
    // 让 FEFO 优先分配本夹具库存（避免消耗 V1.0 seed 库存）
    sql(`UPDATE wms_inventory SET expiry_date = '2020-01-01', updated_at = NOW() WHERE id = ${inv.id}`);
    sql(`INSERT INTO wms_outbound_order
      (id, order_no, order_type, warehouse_id, owner_id, status, created_at, create_time)
      VALUES (${PDA_OUT_ID}, '${PDA_OUT_NO}', 'SALES', 1001, 1001, 'CREATED', NOW(), NOW())`);
    sql(`INSERT INTO wms_outbound_order_item
      (id, order_id, line_no, sku_id, batch_no, order_qty, allocated_qty, picked_qty, shipped_qty, status, create_time)
      VALUES (900041, ${PDA_OUT_ID}, 1, 1001, '${PDA_BATCH}', 4, 0, 0, 0, 'PENDING', NOW())`);
  });

  await step('V3.1-F07 PDA 拣货：任务池抢单 + 扫错拦截 + 事务消息扣减 + 幂等', async () => {
    const alloc = await api('POST', `/wms_outbound_order/${PDA_OUT_ID}/allocate`,
      { requestId: RID('pda-allocate') }, 'PDA 出库单分配');
    eq(alloc.status === 'ALLOCATED' ? 1 : 0, 1, 'PDA 出库单应 ALLOCATED');
    const allocRow = sqlObjects(`SELECT id, allocated_qty FROM wms_allocation WHERE order_id = ${PDA_OUT_ID} AND deleted = 0`)[0];
    ok(allocRow, '应生成分配切片');
    sql(`INSERT INTO wms_pick_task
      (id, task_no, order_id, item_id, allocation_id, sku_id, location_id, batch_no,
       task_qty, picked_qty, status, created_at, create_time)
      VALUES (900041, 'PK-PDA-${RUN}', ${PDA_OUT_ID}, 900041, ${allocRow.id}, 1001, 1001,
        '${PDA_BATCH}', 4, 0, 'PENDING', NOW(), NOW())`);
    await api('POST', '/pda/tasks/sync', {}, '同步拣货任务');
    const pool = await api('POST', '/pda/tasks/pool', { taskType: 'PICK', pageNum: 1, pageSize: 50 }, '查询拣货池');
    const taskPool = pool.records.find((r) => Number(r.orderId) === PDA_OUT_ID);
    ok(taskPool, '应查到 PDA 拣货池任务');
    pdaPickPoolId = taskPool.id;
    await api('POST', '/pda/tasks/claim', { poolId: pdaPickPoolId, assignee: 'admin' }, '抢拣货任务');
    const wrongLoc = await raw('POST', `${GATEWAY}/pda/pick`, {
      requestId: RID('pda-pick-bad'), taskId: 900041, skuBarcode: PDA_SKU_BARCODE,
      locationCode: PDA_LOC_BAD, batchNo: PDA_BATCH, qty: 4, poolId: pdaPickPoolId
    });
    assert(wrongLoc.json && wrongLoc.json.code === 40001 && String(wrongLoc.json.msg).includes('库位不符'),
      `PDA 拣货扫错库位应拦截：${wrongLoc.text.slice(0, 120)}`);
    eq(sqlOne(`SELECT status FROM wms_task_pool WHERE id = ${pdaPickPoolId}`) === 'ASSIGNED' ? 1 : 0, 1,
      '拦截后池任务保持 ASSIGNED');
    const pick = await api('POST', '/pda/pick', {
      requestId: PDA_PICK_RID, taskId: 900041, skuBarcode: PDA_SKU_BARCODE,
      locationCode: PDA_LOC_OK, batchNo: PDA_BATCH, qty: 4, poolId: pdaPickPoolId
    }, 'PDA 拣货');
    eq(pick.status === 'DONE' ? 1 : 0, 1, '拣货任务应 DONE');
    eq(pick.inventorySync === true ? 1 : 0, 1, 'PDA 拣货应走 OUTBOUND_PICK 事务消息并同步确认');
    eq(pick.poolStatus === 'DONE' ? 1 : 0, 1, '拣货池任务应 DONE');
    const inv = sqlObjects(`SELECT id, qty_on_hand FROM wms_inventory
      WHERE sku_id = 1001 AND location_id = 1001 AND batch_no = '${PDA_BATCH}' AND deleted = 0`)[0];
    eq(Number(inv.qty_on_hand), 6, '拣货后库存应扣至 6');
    eq(Number(sqlOne(`SELECT picked_qty FROM wms_outbound_order_item WHERE id = 900041`)), 4, '出库明细已拣数量');
    eq(sqlOne(`SELECT status FROM wms_outbound_order WHERE id = ${PDA_OUT_ID}`) === 'PICKED' ? 1 : 0, 1, '出库单应 PICKED');
    const pickReplay = await api('POST', '/pda/pick', {
      requestId: PDA_PICK_RID, taskId: 900041, skuBarcode: PDA_SKU_BARCODE,
      locationCode: PDA_LOC_OK, batchNo: PDA_BATCH, qty: 4, poolId: pdaPickPoolId
    }, 'PDA 拣货重放');
    ok(pickReplay.replayed === true, '重复 requestId 拣货应回放');
    eq(Number(sqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE id = ${inv.id}`)), 6, '重放不得重复扣减');
  });

  await step('V3.1-F08 PDA 复核与发运：复核失败禁止发运，通过后发运落单', async () => {
    const fail = await api('POST', '/pda/check', {
      requestId: PDA_CHECK_FAIL_RID, orderId: PDA_OUT_ID,
      scans: [{ skuBarcode: PDA_SKU_BARCODE, batchNo: PDA_BATCH, qty: 999 }]
    }, 'PDA 复核失败');
    eq(fail.status === 'FAILED' ? 1 : 0, 1, '超量复核应 FAILED');
    ok(fail.mismatches.length >= 1, '应返回不匹配原因');
    const blocked = await raw('POST', `${GATEWAY}/pda/ship`, {
      requestId: RID('pda-ship-blocked'), orderId: PDA_OUT_ID, carrier: 'SF', trackingNo: 'SF-BLOCK'
    });
    assert(blocked.json && blocked.json.code === 40001 && String(blocked.json.msg).includes('未完成复核'),
      `未通过复核应禁止发运：${blocked.text.slice(0, 120)}`);
    const pass = await api('POST', '/pda/check', {
      requestId: PDA_CHECK_OK_RID, orderId: PDA_OUT_ID,
      scans: [{ skuBarcode: PDA_SKU_BARCODE, batchNo: PDA_BATCH, qty: 4 }]
    }, 'PDA 复核通过');
    eq(pass.status === 'PASSED' ? 1 : 0, 1, '复核应 PASSED');
    eq(pass.checkedQty, 4, '复核数量');
    const replay = await api('POST', '/pda/check', {
      requestId: PDA_CHECK_OK_RID, orderId: PDA_OUT_ID,
      scans: [{ skuBarcode: PDA_SKU_BARCODE, batchNo: PDA_BATCH, qty: 4 }]
    }, 'PDA 复核重放');
    eq(replay.replayed === true ? 1 : 0, 1, '复核 requestId 应幂等回放');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_pda_check_record WHERE order_id = ${PDA_OUT_ID}`)), 2,
      '复核记录应为 FAILED + PASSED 两条');
    const ship = await api('POST', '/pda/ship', {
      requestId: PDA_SHIP_RID, orderId: PDA_OUT_ID, carrier: 'SF-EXPRESS', trackingNo: `SF-PDA-${RUN}`
    }, 'PDA 发运');
    eq(ship.status === 'SHIPPED' ? 1 : 0, 1, '发运后出库单应 SHIPPED');
    ok(ship.checkNo, '发运响应应带复核单号');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_shipment WHERE order_id = ${PDA_OUT_ID}`)), 1, '应写 1 条发货单');
  });

  await step('V3.1-F08 PDA 鉴权与内部签名：401/403 + HMAC 合法与重放拒绝 + /internal/health', async () => {
    const noToken = await raw('POST', `${GATEWAY}/pda/barcode/rules/page`, {},
      { 'Content-Type': 'application/json' });
    assert(noToken.status === 401, `无 token 访问 /pda/** 应 401，实际 HTTP ${noToken.status}`);
    const weakToken = `e2e-pda-weak-${RUN}`;
    sql(`INSERT INTO sys_session (token, username, login_ip, expire_time)
      VALUES ('${weakToken}', 'e2e-noperm-${RUN}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
    const weak = await raw('POST', `${GATEWAY}/pda/tasks/pool`, {},
      { 'Content-Type': 'application/json', Authorization: `Bearer ${weakToken}` });
    assert(weak.status === 403 || (weak.json && weak.json.code === 403),
      `无权限用户访问 /pda/** 应 403，实际 HTTP ${weak.status}：${weak.text.slice(0, 120)}`);
    sql(`DELETE FROM sys_session WHERE token = '${weakToken}'`);

    const signed = internalHeaders('e2e-pda-sign');
    const okRes = await raw('POST', 'http://127.0.0.1:8143/internal/pda/receive',
      { requestId: RID('pda-sign-probe'), orderId: PDA_IN_ID, items: [] }, signed);
    assert(okRes.json && okRes.json.code === 40000,
      `合法签名应进入业务校验（空明细 40000）而非 403，实际：${okRes.text.slice(0, 140)}`);
    const replayRes = await raw('POST', 'http://127.0.0.1:8143/internal/pda/receive',
      { requestId: RID('pda-sign-probe'), orderId: PDA_IN_ID, items: [] }, signed);
    assert(replayRes.json && replayRes.json.code === 403, `同签名重放应 403，实际：${replayRes.text.slice(0, 120)}`);
    const health = await raw('GET', 'http://127.0.0.1:8146/internal/health', undefined,
      { 'Content-Type': 'application/json' });
    assert(health.json && health.json.service === 'wms-pda' && health.json.status === 'UP',
      `wms-pda /internal/health 应免签 UP：${health.text.slice(0, 120)}`);
  });

  // ==========================================================================
  // V3.2 现场节点与运营闭环（F-01~F-12）
  // ==========================================================================
  console.log('\n[V3.2 现场节点与运营闭环：月台预约 → 打包装车 → 订单池/任务调度 → 异常调整审批 → 预警通知 → 盘点计划 → 报表看板]');
  const V32_WH = 1001;
  const V32_BARCODE = '6900000000011';
  const V32_NOPERM_TOKEN = `e2e-v32-np-${RUN}`;
  const V32_NOPERM_USER = `e2e-v32-u-${RUN}`;
  const V32_DOCK_CODE = `E2E-DOCK-${RUN}`;
  const V32_DOCK2_CODE = `E2E-DOCK2-${RUN}`;
  const V32_IN_FIX = 90005;
  const V32_OUT_PACK = 90006;
  const V32_OUT_POOL = 90007;
  const V32_OUT_SHORT = 90008;
  const V32_PICK_TASK = 900071;
  const V32_PICK_TASK_C = 900072;
  let v32DockId = null;
  let v32Dock2Id = null;
  let v32Pkg1 = null;
  let v32Pkg2 = null;
  let v32LoadId = null;
  let v32PoolC = null;
  let v32RuleId = null;
  let v32EventId = null;
  let v32ExId = null;
  let v32AdjId = null;
  let v32Adj2Id = null;
  let v32PlanId = null;
  let v32StId = null;

  await step('V3.2-F00 夹具：临时无审批角色用户 + 打包/订单池/任务池/预约冲突单据', async () => {
    sql(`
      INSERT INTO sys_role (id, role_name, role_key) VALUES (999001, 'E2E 无审批角色', 'e2e_role_${RUN}');
      INSERT INTO sys_role_menu (role_id, menu_id) VALUES (999001, 500105), (999001, 500106);
      INSERT INTO sys_user (id, username, password, password_algo, fail_count)
        VALUES (999001, '${V32_NOPERM_USER}', 'e2e', 'bcrypt', 0);
      INSERT INTO sys_user_role (user_id, role_id) VALUES (999001, 999001);
      INSERT INTO sys_session (token, username, login_ip, expire_time)
        VALUES ('${V32_NOPERM_TOKEN}', '${V32_NOPERM_USER}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR));
      INSERT INTO wms_inbound_order (id, order_no, order_type, warehouse_id, owner_id, status, created_at, create_time)
        VALUES (${V32_IN_FIX}, 'IB-V32-${RUN}', 'PURCHASE', 1001, 1001, 'CREATED', NOW(), NOW());
      INSERT INTO wms_outbound_order (id, order_no, order_type, warehouse_id, owner_id, status, priority, created_at, create_time)
        VALUES (${V32_OUT_PACK}, 'OB-V32-PACK-${RUN}', 'SALES', 1001, 1001, 'PICKED', 0, NOW(), NOW());
      INSERT INTO wms_outbound_order_item (id, order_id, line_no, sku_id, batch_no, order_qty, allocated_qty, picked_qty, shipped_qty, status, create_time)
        VALUES (900061, ${V32_OUT_PACK}, 1, 1001, 'B20280101', 5, 5, 5, 0, 'DONE', NOW());
      INSERT INTO wms_pda_check_record (id, check_no, order_id, order_no, checker, request_id, checked_qty, status, checked_at)
        VALUES (900061, 'CHK-V32-${RUN}', ${V32_OUT_PACK}, 'OB-V32-PACK-${RUN}', 'admin', 'e2e-v32-chk-${RUN}', 5, 'PASSED', NOW());
      INSERT INTO wms_outbound_order (id, order_no, order_type, warehouse_id, owner_id, status, priority, created_at, create_time)
        VALUES (${V32_OUT_POOL}, 'OB-V32-POOL-${RUN}', 'SALES', 1001, 1001, 'CREATED', 0, NOW(), NOW());
      INSERT INTO wms_outbound_order_item (id, order_id, line_no, sku_id, batch_no, order_qty, allocated_qty, picked_qty, shipped_qty, status, create_time)
        VALUES (900071, ${V32_OUT_POOL}, 1, 1001, 'B20280101', 2, 0, 0, 0, 'PENDING', NOW());
      INSERT INTO wms_outbound_order (id, order_no, order_type, warehouse_id, owner_id, status, priority, created_at, create_time)
        VALUES (${V32_OUT_SHORT}, 'OB-V32-SHORT-${RUN}', 'SALES', 1001, 1001, 'CREATED', 0, NOW(), NOW());
      INSERT INTO wms_outbound_order_item (id, order_id, line_no, sku_id, batch_no, order_qty, allocated_qty, picked_qty, shipped_qty, status, create_time)
        VALUES (900081, ${V32_OUT_SHORT}, 1, 1001, 'B20280101', 99999, 0, 0, 0, 'PENDING', NOW());
      INSERT INTO wms_pick_task (id, task_no, order_id, item_id, sku_id, location_id, batch_no, task_qty, picked_qty, status, created_at, create_time)
        VALUES (${V32_PICK_TASK}, 'PK-V32-${RUN}', ${V32_OUT_POOL}, 900071, 1001, 1001, 'B20280101', 2, 0, 'PENDING', NOW(), NOW());
      INSERT INTO wms_pick_task (id, task_no, order_id, item_id, sku_id, location_id, batch_no, task_qty, picked_qty, status, created_at, create_time)
        VALUES (${V32_PICK_TASK_C}, 'PK-V32C-${RUN}', ${V32_OUT_POOL}, 900071, 1001, 1001, 'B20280101', 2, 0, 'PENDING', NOW(), NOW());
      INSERT INTO wms_task_pool (id, pool_no, task_type, task_id, task_no, order_id, warehouse_id, sku_id, location_id, batch_no, task_qty, status, priority, create_time)
        VALUES (9900011, 'POOL-V32-${RUN}-A', 'PICK', ${V32_PICK_TASK}, 'PK-V32-${RUN}', ${V32_OUT_POOL}, 1001, 1001, 1001, 'B20280101', 2, 'POOL', 1, NOW());
      INSERT INTO wms_task_pool (id, pool_no, task_type, task_id, task_no, order_id, warehouse_id, sku_id, location_id, batch_no, task_qty, status, assignee, priority, claimed_at, finished_at, create_time)
        VALUES (9900012, 'POOL-V32-${RUN}-B', 'PICK', 900099, 'PK-V32-DONE-${RUN}', 90004, 1001, 1001, 1001, 'PDA-${RUN.slice(0, 6)}', 4, 'DONE', 'operator1', 1, DATE_SUB(NOW(), INTERVAL 200 MINUTE), DATE_SUB(NOW(), INTERVAL 190 MINUTE), DATE_SUB(NOW(), INTERVAL 210 MINUTE));
      INSERT INTO wms_task_pool (id, pool_no, task_type, task_id, task_no, order_id, warehouse_id, sku_id, location_id, batch_no, task_qty, status, assignee, priority, claimed_at, create_time)
        VALUES (9900013, 'POOL-V32-${RUN}-C', 'PICK', ${V32_PICK_TASK_C}, 'PK-V32C-${RUN}', ${V32_OUT_POOL}, 1001, 1001, 1001, 'B20280101', 2, 'ASSIGNED', 'operator1', 1, DATE_SUB(NOW(), INTERVAL 180 MINUTE), DATE_SUB(NOW(), INTERVAL 180 MINUTE));
    `);
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_task_pool WHERE pool_no LIKE 'POOL-V32-${RUN}-%'`)), 3, '任务池夹具 3 条');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_pda_check_record WHERE order_id = ${V32_OUT_PACK} AND status = 'PASSED'`)), 1, '打包夹具复核 PASSED');
  });

  await step('V3.2-F01 月台档案：新增/分页/修改/停用/恢复', async () => {
    const created = await api('POST', '/wms_dock', {
      dockCode: V32_DOCK_CODE, dockName: 'E2E 收货月台', warehouseId: 1001, dockType: 'RECEIVE', remark: 'e2e'
    }, '新增月台');
    v32DockId = created.id;
    ok(v32DockId, '新增月台应返回 id');
    eq(created.status === 'FREE' ? 1 : 0, 1, '新月台初始状态 FREE');
    const created2 = await api('POST', '/wms_dock', {
      dockCode: V32_DOCK2_CODE, dockName: 'E2E 备用月台', warehouseId: 1001, dockType: 'RECEIVE'
    }, '新增备用月台');
    v32Dock2Id = created2.id;
    const page = await api('POST', '/wms_dock/page', { pageNum: 1, pageSize: 100, dockType: 'RECEIVE' }, '月台分页');
    ok(page.records.some((r) => r.id === v32DockId && r.dock_code === V32_DOCK_CODE), '分页应含新增月台');
    const upd = await api('PUT', '/wms_dock', {
      id: v32DockId, dockCode: V32_DOCK_CODE, dockName: 'E2E 收货月台-改', warehouseId: 1001, dockType: 'RECEIVE', remark: 'e2e2'
    }, '修改月台');
    eq(upd.updated, 1, '月台应更新 1 行');
    const dis = await api('POST', `/wms_dock/${v32Dock2Id}/DISABLED`, {}, '停用月台');
    eq(dis.status === 'DISABLED' ? 1 : 0, 1, '月台应停用');
    eq(sqlOne(`SELECT status FROM wms_dock WHERE id = ${v32Dock2Id}`) === 'DISABLED' ? 1 : 0, 1, '停用落库');
    const rec = await api('POST', `/wms_dock/${v32Dock2Id}/FREE`, {}, '恢复月台');
    eq(rec.status === 'FREE' ? 1 : 0, 1, '月台应恢复空闲');
  });

  await step('V3.2-F02 预约收货：预约/同单重复拦截/到货占台/占用冲突/收货完成释放/取消', async () => {
    const ap = await api('POST', '/wms_receipt_appointment', {
      requestId: RID('v32-appt'), inboundOrderId: 90003, supplierId: 1001, vehicleNo: 'E2E-A1001',
      dockId: v32DockId, expectedArrive: '2026-12-27 09:00:00', remark: 'e2e 预约'
    }, '创建预约');
    ok(String(ap.appointNo).startsWith('AP-') && ap.status === 'BOOKED', '预约号 AP- 且 BOOKED');
    const apReplay = await api('POST', '/wms_receipt_appointment', {
      requestId: RID('v32-appt'), inboundOrderId: 90003, supplierId: 1001, vehicleNo: 'E2E-A1001', dockId: v32DockId
    }, '预约幂等重放');
    eq(apReplay.id === ap.id ? 1 : 0, 1, '同 requestId 预约应回放原单');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_receipt_appointment WHERE inbound_order_id = 90003 AND status NOT IN ('CANCELLED','DONE')`)), 1,
      '同一入库单仅允许一条有效预约');
    const dup = await raw('POST', `${GATEWAY}/wms_receipt_appointment`, {
      requestId: RID('v32-appt-dup'), inboundOrderId: 90003, vehicleNo: 'E2E-A1002', dockId: v32DockId
    });
    assert(dup.json && dup.json.code === 40001 && String(dup.json.msg).includes('已有有效预约'),
      `同入库单重复预约应 40001：${dup.text.slice(0, 140)}`);
    // 第二单预约同一月台，用于验占用冲突
    const ap2 = await api('POST', '/wms_receipt_appointment', {
      requestId: RID('v32-appt2'), inboundOrderId: V32_IN_FIX, supplierId: 1001, vehicleNo: 'E2E-B2002', dockId: v32DockId
    }, '第二单预约');
    const arrived = await api('POST', `/wms_receipt_appointment/${ap.id}/arrive`, { dockId: v32DockId }, '到货登记');
    eq(arrived.status === 'ARRIVED' ? 1 : 0, 1, '预约状态应 ARRIVED');
    eq(arrived.dockStatus === 'OCCUPIED' ? 1 : 0, 1, '月台应 OCCUPIED');
    eq(sqlOne(`SELECT status FROM wms_dock WHERE id = ${v32DockId}`) === 'OCCUPIED' ? 1 : 0, 1, '月台占用落库');
    eq(sqlOne(`SELECT current_appointment_id FROM wms_dock WHERE id = ${v32DockId}`) === ap.id ? 1 : 0, 1, '月台绑定当前预约');
    // 占用冲突：第二单也抢占同一月台 → 40001 月台已被占用
    const conflict = await raw('POST', `${GATEWAY}/wms_receipt_appointment/${ap2.id}/arrive`, { dockId: v32DockId });
    assert(conflict.json && conflict.json.code === 40001 && String(conflict.json.msg).includes('月台已被占用'),
      `月台被占用时到货登记应 40001：${conflict.text.slice(0, 140)}`);
    eq(sqlOne(`SELECT status FROM wms_receipt_appointment WHERE id = ${ap2.id}`) === 'BOOKED' ? 1 : 0, 1, '冲突失败后预约保持 BOOKED');
    const recv = await api('POST', `/wms_receipt_appointment/${ap.id}/receiving`, {}, '开始收货');
    eq(recv.status === 'RECEIVING' ? 1 : 0, 1, '预约应 RECEIVING');
    const done = await api('POST', `/wms_receipt_appointment/${ap.id}/done`, {}, '收货完成');
    eq(done.status === 'DONE' ? 1 : 0, 1, '预约应 DONE');
    eq(done.dockStatus === 'FREE' ? 1 : 0, 1, '收货完成应释放月台');
    eq(sqlOne(`SELECT status FROM wms_dock WHERE id = ${v32DockId}`) === 'FREE' ? 1 : 0, 1, '月台释放落库');
    // 取消第二单预约
    const cancel = await api('POST', `/wms_receipt_appointment/${ap2.id}/cancel`, {}, '取消预约');
    eq(cancel.status === 'CANCELLED' ? 1 : 0, 1, '预约应 CANCELLED');
    // 已完成预约不可取消
    const badCancel = await raw('POST', `${GATEWAY}/wms_receipt_appointment/${ap.id}/cancel`, {});
    assert(badCancel.json && badCancel.json.code === 40001, `已完成预约取消应 40001：${badCancel.text.slice(0, 120)}`);
  });

  await step('V3.2-F03 打包称重：理论重量/偏差拦截 WEIGHT_MISMATCH/复核通过称重/贴标/幂等', async () => {
    // 未复核单据禁止建包
    const p1 = await api('POST', '/wms_package', {
      requestId: RID('v32-pkg1'), orderId: V32_OUT_PACK, items: [{ skuId: 1001, qty: 10 }]
    }, '创建包裹1');
    v32Pkg1 = p1.id;
    ok(String(p1.packageNo).startsWith('PK-'), '包裹号 PK- 开头');
    eq(Number(p1.theoryWeight), 10, '理论重量=SKU 兜底 1kg × 10');
    const replay = await api('POST', '/wms_package', {
      requestId: RID('v32-pkg1'), orderId: V32_OUT_PACK, items: [{ skuId: 1001, qty: 10 }]
    }, '包裹创建重放');
    eq(replay.replayed === true ? 1 : 0, 1, '同 requestId 创建应回放');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_package WHERE order_id = ${V32_OUT_PACK}`)), 1, '重放不新增包裹');
    // 包裹1 称重 10.2 → 2% 通过
    const w1 = await api('POST', `/wms_package/${v32Pkg1}/weight`, { actualWeight: 10.2 }, '包裹1称重');
    eq(w1.status === 'WEIGHT_OK' ? 1 : 0, 1, '包裹1 应 WEIGHT_OK');
    const label = await api('POST', `/wms_package/${v32Pkg1}/label`, { templateCode: 'TPL-PACKAGE' }, '包裹1贴标');
    ok(label.html && String(label.html).length > 10 && label.status === 'PACKED', '贴标应返回面单 HTML 并置 PACKED');
    // 包裹2 偏差 20% → 拦截并置 WEIGHT_MISMATCH
    const p2 = await api('POST', '/wms_package', {
      requestId: RID('v32-pkg2'), orderId: V32_OUT_PACK, items: [{ skuId: 1001, qty: 10 }], weightTolerancePct: 5
    }, '创建包裹2');
    v32Pkg2 = p2.id;
    const wBad = await raw('POST', `${GATEWAY}/wms_package/${v32Pkg2}/weight`, { actualWeight: 12 });
    assert(wBad.json && wBad.json.code === 40001 && String(wBad.json.msg).includes('偏差率'),
      `超差称重应 40001 且提示偏差率：${wBad.text.slice(0, 160)}`);
    eq(sqlOne(`SELECT status FROM wms_package WHERE id = ${v32Pkg2}`) === 'WEIGHT_MISMATCH' ? 1 : 0, 1, '超差包裹应落 WEIGHT_MISMATCH');
    const labelBlocked = await raw('POST', `${GATEWAY}/wms_package/${v32Pkg2}/label`, {});
    assert(labelBlocked.json && labelBlocked.json.code === 40001 && String(labelBlocked.json.msg).includes('称重'),
      `未通过称重禁止贴标：${labelBlocked.text.slice(0, 140)}`);
    // 复称 10.1 → 通过
    const w2 = await api('POST', `/wms_package/${v32Pkg2}/weight`, { actualWeight: 10.1 }, '包裹2复称');
    eq(w2.status === 'WEIGHT_OK' ? 1 : 0, 1, '复称通过应 WEIGHT_OK');
    const label2 = await api('POST', `/wms_package/${v32Pkg2}/label`, {}, '包裹2贴标');
    eq(label2.status === 'PACKED' ? 1 : 0, 1, '包裹2 应 PACKED');
    const pg = await api('POST', '/wms_package/page', { orderId: V32_OUT_PACK, pageNum: 1, pageSize: 20 }, '包裹分页');
    eq(pg.total, 2, '该出库单应有 2 个包裹');
  });

  await step('V3.2-F04 集货装车：未封签禁发/加明细校验/封签/发运复用到 ship/幂等', async () => {
    const lo = await api('POST', '/wms_load_order', {
      requestId: RID('v32-load'), warehouseId: 1001, carrier: '顺丰', vehicleNo: '沪A-E2E', driver: '张师傅'
    }, '创建装车单');
    v32LoadId = lo.id;
    ok(String(lo.loadNo).startsWith('LD-') && lo.status === 'LOADING', '装车单号 LD- 且 LOADING');
    const shipNoSeal = await raw('POST', `${GATEWAY}/wms_load_order/${v32LoadId}/ship`, { requestId: RID('v32-loadship-x') });
    assert(shipNoSeal.json && shipNoSeal.json.code === 40001 && String(shipNoSeal.json.msg).includes('未封签'),
      `未封签发运应 40001：${shipNoSeal.text.slice(0, 140)}`);
    const badPkg = await raw('POST', `${GATEWAY}/wms_load_order/${v32LoadId}/items`, { items: [{ orderId: V32_OUT_POOL }] });
    assert(badPkg.json && badPkg.json.code === 40001, `未复核订单集货应被拦截：${badPkg.text.slice(0, 140)}`);
    // 未通过称重的包裹 → 先造一个未称重包裹再测拦截？已无未称重包裹，改测「包裹不存在/未打包」拦截
    const badPkg2 = await raw('POST', `${GATEWAY}/wms_load_order/${v32LoadId}/items`, {
      items: [{ orderId: V32_OUT_PACK, packageId: '999999999' }]
    });
    assert(badPkg2.json && badPkg2.json.code === 40001 && String(badPkg2.json.msg).includes('包裹未打包称重通过'),
      `未打包包裹禁用集货：${badPkg2.text.slice(0, 140)}`);
    const items = await api('POST', `/wms_load_order/${v32LoadId}/items`, {
      items: [{ orderId: V32_OUT_PACK, packageId: v32Pkg1, stagingLocation: 'ST-A' }]
    }, '添加集货明细');
    eq(items.added, 1, '应添加 1 条集货明细');
    eq(sqlOne(`SELECT status FROM wms_package WHERE id = ${v32Pkg1}`) === 'LOADED' ? 1 : 0, 1, '集货后包裹状态 LOADED');
    const itemList = await api('GET', `/wms_load_order/${v32LoadId}/items`);
    ok((itemList.records || []).some((it) => String(it.order_id) === String(V32_OUT_PACK)), '集货明细应含该出库单');
    // 封签前状态
    const seal = await api('POST', `/wms_load_order/${v32LoadId}/seal`, { sealNo: `SEAL-${RUN}` }, '封签');
    eq(seal.status === 'SEALED' ? 1 : 0, 1, '封签后 SEALED');
    const shipRid = RID('v32-loadship');
    const shipped = await api('POST', `/wms_load_order/${v32LoadId}/ship`, { requestId: shipRid, carrier: '顺丰速运' }, '装车发运');
    eq(shipped.status === 'SHIPPED' ? 1 : 0, 1, '装车单应 SHIPPED');
    ok((shipped.shippedOrders || []).includes(String(V32_OUT_PACK)), '发运明细应含该出库单');
    eq(sqlOne(`SELECT status FROM wms_outbound_order WHERE id = ${V32_OUT_PACK}`) === 'SHIPPED' ? 1 : 0, 1, '复用 ship 后出库单 SHIPPED');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_shipment WHERE order_id = ${V32_OUT_PACK}`)), 1, '复用 ship 建 1 条发货单');
    eq(Number(sqlOne(`SELECT shipped_qty FROM wms_outbound_order_item WHERE order_id = ${V32_OUT_PACK}`)), 5, '出库明细已发数量=已拣 5');
    const replay = await api('POST', `/wms_load_order/${v32LoadId}/ship`, { requestId: shipRid }, '装车发运重放');
    ok(replay.replayed === true || replay.status === 'SHIPPED', '重复发运应回放');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_shipment WHERE order_id = ${V32_OUT_PACK}`)), 1, '重复发运不新增发货单');
  });

  await step('V3.2-F05 订单池：三池计数/优先级调整/操作日志留痕', async () => {
    const pools = await api('POST', '/wms_outbound_order/pools', { warehouseId: V32_WH }, '订单池查询');
    ok(Array.isArray(pools.toAllocate) && pools.toAllocate.some((o) => String(o.id) === String(V32_OUT_POOL)), '待分配池含 90007');
    ok(Array.isArray(pools.shortage) && pools.shortage.some((o) => String(o.id) === String(V32_OUT_SHORT)), '缺货池含 90008');
    ok(!pools.shortage.some((o) => String(o.id) === String(V32_OUT_POOL)), '库存充足订单不应进缺货池');
    eq(pools.counts.toAllocate, pools.toAllocate.length, '待分配池计数一致');
    eq(pools.counts.shortage, pools.shortage.length, '缺货池计数一致');
    const pr = await api('POST', `/wms_outbound_order/${V32_OUT_POOL}/priority`, { priority: 9 }, '调整优先级');
    eq(pr.priority, 9, '优先级应更新为 9');
    eq(Number(sqlOne(`SELECT priority FROM wms_outbound_order WHERE id = ${V32_OUT_POOL}`)), 9, '优先级落库 9');
    const log = sqlObjects(`SELECT title, oper_name, oper_param FROM sys_oper_log WHERE request_uri LIKE '/wms_outbound_order/${V32_OUT_POOL}/priority' ORDER BY id DESC LIMIT 1`)[0];
    ok(log && log.title === '订单池优先级调整' && log.oper_param === 'priority=9', '优先级调整应写操作日志留痕');
    const pools2 = await api('POST', '/wms_outbound_order/pools', { warehouseId: V32_WH, poolType: 'toAllocate' }, '按池类型查询');
    ok(pools2.toAllocate.some((o) => String(o.id) === String(V32_OUT_POOL) && Number(o.priority) === 9), '调整后池内优先级为 9');
  });

  await step('V3.2-F06 任务看板调度：聚合/重分配/超时回收/绩效只读', async () => {
    const board = await api('POST', '/pda/tasks/board', { warehouseId: V32_WH }, '任务看板');
    ok(board.total >= 3, `任务看板 total 应 ≥3，实际 ${board.total}`);
    ok(board.byStatus.POOL >= 1 && board.byStatus.DONE >= 1, '看板状态分布应含 POOL 与 DONE');
    const rowA = board.records.find((r) => r.pool_no === `POOL-V32-${RUN}-A`);
    ok(rowA, '看板应含夹具任务 A');
    // 重分配 A → operator1
    const ra = await api('POST', '/pda/tasks/reassign', { poolId: rowA.id, assignee: 'operator1' }, '重分配任务A');
    eq(ra.status === 'ASSIGNED' ? 1 : 0, 1, '重分配后 ASSIGNED');
    eq(sqlOne(`SELECT assignee FROM wms_task_pool WHERE id = ${rowA.id}`) === 'operator1' ? 1 : 0, 1, '任务 A 归属 operator1');
    eq(sqlOne(`SELECT status FROM wms_pick_task WHERE id = ${V32_PICK_TASK}`) === 'ASSIGNED' ? 1 : 0, 1, '重分配应同步原拣货任务 ASSIGNED');
    eq(Number(sqlOne(`SELECT assignee_id FROM wms_pick_task WHERE id = ${V32_PICK_TASK}`)), 10001, '原任务指派人=operator1(10001)');
    const rowB = board.records.find((r) => r.pool_no === `POOL-V32-${RUN}-B`);
    const badRe = await raw('POST', `${GATEWAY}/pda/tasks/reassign`, { poolId: rowB.id, assignee: 'operator1' });
    assert(badRe.json && badRe.json.code === 40001 && String(badRe.json.msg).includes('仅待抢/已指派任务可重分配'),
      `DONE 任务重分配应 40001：${badRe.text.slice(0, 140)}`);
    // 超时回收：任务 C claimed_at 180 分钟前 → 60 分钟阈值应回池
    const rowC = board.records.find((r) => r.pool_no === `POOL-V32-${RUN}-C`);
    v32PoolC = rowC.id;
    const rec = await api('POST', '/pda/tasks/reclaim', { timeoutMinutes: 60, warehouseId: V32_WH }, '超时回收');
    ok(rec.reclaimed >= 1, `超时回收应 ≥1，实际 ${rec.reclaimed}`);
    eq(sqlOne(`SELECT status FROM wms_task_pool WHERE id = ${v32PoolC}`) === 'POOL' ? 1 : 0, 1, '超时任务应回池 POOL');
    ok(sqlOne(`SELECT COALESCE(assignee,'<none>') FROM wms_task_pool WHERE id = ${v32PoolC}`) === '<none>', '回池后 assignee 清空');
    eq(sqlOne(`SELECT status FROM wms_pick_task WHERE id = ${V32_PICK_TASK_C}`) === 'PENDING' ? 1 : 0, 1, '回收应同步原任务 PENDING');
    // 绩效（POST 只读统计 + V3.2 报表端点）
    const perf = await api('POST', '/pda/tasks/performance', { warehouseId: V32_WH }, '人员绩效');
    const p1 = perf.records.find((r) => r.username === 'operator1');
    ok(p1 && Number(p1.done_count) >= 1 && Number(p1.task_count) >= 2, 'operator1 绩效应含 DONE 任务');
    const perf2 = await api('GET', `/pda/reports/performance?warehouseId=${V32_WH}`);
    const p2 = perf2.rows.find((r) => r.username === 'operator1');
    ok(p2 && Number(p2.doneCount) >= 1 && Number(p2.errorCount) >= 0, '绩效报表应含 operator1');
    eq(perf2.summary.personCount, perf2.rows.length, '绩效报表人数一致');
  });

  await step('V3.2-F09 预警中心与站内通知：规则CRUD/扫描/事件去重/通知去重/已读', async () => {
    const ruleName = `E2E-V32-OOS-${RUN}`;
    const rule = await api('POST', '/wms_alert_rule', {
      ruleCode: `E2E-V32-${RUN}`, ruleName, ruleType: 'OUT_OF_STOCK', warehouseId: V32_WH, skuId: 1001,
      threshold: 999999, notifyUsers: 'admin', enabled: 1, remark: 'e2e'
    }, '新增预警规则');
    v32RuleId = rule.id;
    ok(v32RuleId, '新增规则返回 id');
    const rpage = await api('POST', '/wms_alert_rule/page', { ruleType: 'OUT_OF_STOCK', pageNum: 1, pageSize: 50 }, '规则分页');
    ok(rpage.records.some((r) => r.id === v32RuleId && r.rule_code === `E2E-V32-${RUN}`), '规则分页包含新规则');
    // 第一次扫描：命中并生成事件+通知
    const scan1 = await api('POST', '/wms_alert/scan', {}, '手动扫描1');
    const rr1 = (scan1.results || []).find((r) => r.ruleCode === `E2E-V32-${RUN}`);
    ok(rr1 && rr1.hits >= 1 && !rr1.error, `规则应命中 ≥1：${JSON.stringify(rr1)}`);
    const ev = sqlObjects(`SELECT id, status, level, notify_count FROM wms_alert_event WHERE rule_id = ${v32RuleId}`)[0];
    ok(ev && ev.status === 'OPEN' && ev.level === 'CRITICAL', '应生成 1 条 OPEN/CRITICAL 事件');
    v32EventId = ev.id;
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_alert_event WHERE rule_id = ${v32RuleId}`)), 1, '同规则+同业务键只生成 1 条事件');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_notify_message WHERE title = '${ruleName}' AND receiver = 'admin'`)), 1, '命中投递 1 条站内通知');
    eq(Number(sqlOne(`SELECT ref_id FROM wms_notify_message WHERE title = '${ruleName}' LIMIT 1`)), Number(v32EventId), '通知 ref_id 指向事件');
    // 第二次扫描：未闭环事件不重复生成通知
    const scan2 = await api('POST', '/wms_alert/scan', {}, '手动扫描2');
    const rr2 = (scan2.results || []).find((r) => r.ruleCode === `E2E-V32-${RUN}`);
    ok(rr2 && Number(rr2.hits) === 0, `未闭环事件重扫不应再命中：${JSON.stringify(rr2)}`);
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_alert_event WHERE rule_id = ${v32RuleId}`)), 1, '重复扫描不新增事件');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_notify_message WHERE title = '${ruleName}'`)), 1, '重复扫描不重复通知');
    // 站内通知未读/已读
    const unread1 = await api('GET', '/notify/unread-count');
    ok(Number(unread1.unread) >= 1, `未读通知数应 ≥1，实际 ${unread1.unread}`);
    const npage = await api('POST', '/notify/page', { readFlag: 0, pageNum: 1, pageSize: 50 }, '通知分页未读');
    const nmsg = (npage.records || []).find((r) => r.title === ruleName);
    ok(nmsg, '未读分页应含预警通知');
    const rd = await api('POST', `/notify/${nmsg.id}/read`, {}, '标记已读');
    eq(Number(rd.updated), 1, '标记已读应更新 1 行');
    eq(Number(sqlOne(`SELECT read_flag FROM wms_notify_message WHERE id = ${nmsg.id}`)), 1, '通知已读落库');
    const unread2 = await api('GET', '/notify/unread-count');
    eq(Number(unread2.unread), Number(unread1.unread) - 1, '已读后未读数减 1');
    // 事件确认→关闭
    const ack = await api('POST', `/wms_alert_event/${v32EventId}/ack`, {}, '确认事件');
    eq(ack.status === 'ACK' ? 1 : 0, 1, '事件应 ACK');
    const closed = await api('POST', `/wms_alert_event/${v32EventId}/close`, {}, '关闭事件');
    eq(closed.status === 'CLOSED' ? 1 : 0, 1, '事件应 CLOSED');
    // 闭环后再扫描：事件重开，通知当日去重不新增
    const scan3 = await api('POST', '/wms_alert/scan', {}, '手动扫描3');
    const rr3 = (scan3.results || []).find((r) => r.ruleCode === `E2E-V32-${RUN}`);
    ok(rr3 && rr3.hits >= 1, '闭环后再扫描应重新命中');
    eq(sqlOne(`SELECT status FROM wms_alert_event WHERE id = ${v32EventId}`) === 'OPEN' ? 1 : 0, 1, '已关闭事件重开为 OPEN');
    eq(Number(sqlOne(`SELECT notify_count FROM wms_alert_event WHERE id = ${v32EventId}`)), 2, '事件通知次数累加为 2');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_notify_message WHERE title = '${ruleName}'`)), 1, '同日同标题同关联通知去重不新增');
    // 规则改/删
    const upd = await api('PUT', '/wms_alert_rule', {
      id: v32RuleId, ruleCode: `E2E-V32-${RUN}`, ruleName: `${ruleName}-改`, ruleType: 'OUT_OF_STOCK',
      warehouseId: V32_WH, skuId: 1001, threshold: 999999, notifyUsers: 'admin', enabled: 0, remark: 'e2e'
    }, '修改规则');
    eq(upd.updated, 1, '规则应更新 1 行');
    const del = await api('DELETE', `/wms_alert_rule/${v32RuleId}`, undefined, '删除规则');
    eq(del.deleted, 1, '规则应删除 1 行');
    const readAll = await api('POST', '/notify/read-all', {}, '全部已读');
    ok(Number(readAll.updated) >= 0, '全部已读执行成功');
  });

  await step('V3.2-F07 异常单：登记/未定责禁提交/定责/审批角色403/通过/关闭/日志与流程', async () => {
    const ex = await api('POST', '/wms_exception_order', {
      requestId: RID('v32-ex'), exceptionType: 'DIFF', warehouseId: V32_WH,
      refOrderType: 'OUTBOUND', refOrderId: V32_OUT_POOL, refOrderNo: `OB-V32-POOL-${RUN}`,
      title: 'E2E-V32 数量差异', content: 'e2e 异常单', priority: 2
    }, '登记异常单');
    v32ExId = ex.id;
    ok(String(ex.exceptionNo).startsWith('EX-') && ex.status === 'OPEN', '异常单号 EX- 且 OPEN');
    const replay = await api('POST', '/wms_exception_order', {
      requestId: RID('v32-ex'), exceptionType: 'DIFF', title: 'E2E-V32 数量差异'
    }, '异常单登记重放');
    eq(replay.replayed === true ? 1 : 0, 1, '同 requestId 登记应回放');
    // 未定责提交审批 → 40001
    const noAssign = await raw('POST', `${GATEWAY}/wms_exception_order/${v32ExId}/submit`, { comment: 'x' });
    assert(noAssign.json && noAssign.json.code === 40001 && String(noAssign.json.msg).includes('未定责'),
      `未定责不得提交审批：${noAssign.text.slice(0, 140)}`);
    // 缺原因码定责 → 40001
    const noReason = await raw('POST', `${GATEWAY}/wms_exception_order/${v32ExId}/assign`, { responsible: 'admin' });
    assert(noReason.json && noReason.json.code === 40001, `定责缺原因码应 40001：${noReason.text.slice(0, 120)}`);
    const asg = await api('POST', `/wms_exception_order/${v32ExId}/assign`, { responsible: 'admin', reasonCode: 'DIFF', comment: '定责' }, '定责');
    eq(asg.status === 'ASSIGNED' ? 1 : 0, 1, '定责后 ASSIGNED');
    const asgAgain = await raw('POST', `${GATEWAY}/wms_exception_order/${v32ExId}/assign`, { responsible: 'admin', reasonCode: 'DIFF' });
    assert(asgAgain.json && asgAgain.json.code === 40001, `仅 OPEN 可定责：${asgAgain.text.slice(0, 120)}`);
    const sub = await api('POST', `/wms_exception_order/${v32ExId}/submit`, { comment: '提交审批' }, '提交审批');
    eq(sub.status === 'IN_APPROVAL' && sub.approvalStatus === '1' ? 1 : 0, 1, '提交后 IN_APPROVAL/approval_status=1');
    // 有权限点但无审批角色的用户审批 → 403「当前用户不具备该审批节点的处理角色」
    const noRole = await raw('POST', `${GATEWAY}/wms_exception_order/${v32ExId}/approve`, { comment: '越权' },
      { 'Content-Type': 'application/json', Authorization: `Bearer ${V32_NOPERM_TOKEN}` });
    assert(noRole.json && noRole.json.code === 403 && String(noRole.json.msg).includes('不具备该审批节点的处理角色'),
      `无审批角色审批应 403 且提示角色不足：${noRole.text.slice(0, 160)}`);
    eq(sqlOne(`SELECT status FROM wms_exception_order WHERE id = ${v32ExId}`) === 'IN_APPROVAL' ? 1 : 0, 1, '越权审批失败后状态不变');
    const appr = await api('POST', `/wms_exception_order/${v32ExId}/approve`, { comment: '同意' }, '审批通过');
    eq(appr.status === 'RESOLVED' && appr.approvalStatus === '2' ? 1 : 0, 1, '审批通过后 RESOLVED/2');
    const flow = await api('POST', `/wms_exception_order/${v32ExId}/flow`, {}, '异常单流程');
    ok(flow.state && Array.isArray(flow.records) && flow.records.length >= 2, '流程应返回状态与 ≥2 条审批记录');
    const closeNoReason = await raw('POST', `${GATEWAY}/wms_exception_order/${v32ExId}/close`, {});
    assert(closeNoReason.json && closeNoReason.json.code === 40001, `关闭缺原因应 40001：${closeNoReason.text.slice(0, 120)}`);
    const cls = await api('POST', `/wms_exception_order/${v32ExId}/close`, { closeReason: 'e2e 关闭' }, '关闭异常单');
    eq(cls.status === 'CLOSED' ? 1 : 0, 1, '关闭后 CLOSED');
    ok(sqlOne(`SELECT closed_at FROM wms_exception_order WHERE id = ${v32ExId}`), '关闭时间应落库');
    const logs = sqlObjects(`SELECT action, from_status, to_status FROM wms_exception_log WHERE exception_id = ${v32ExId} ORDER BY id`);
    ok(logs.length >= 5, `异常日志应 ≥5 条，实际 ${logs.length}`);
    ok(logs.some((l) => l.action === 'REGISTER') && logs.some((l) => l.action === 'APPROVE') && logs.some((l) => l.action === 'CLOSE'),
      '日志应覆盖 REGISTER/APPROVE/CLOSE');
  });

  await step('V3.2-F08 库存调整单：审批后执行/未审批拦截/无角色403/幂等/减库存/驳回', async () => {
    const adjBatch = `ADJ-${RUN}`;
    const adj = await api('POST', '/wms_inventory_adjust', {
      requestId: RID('v32-adj'), warehouseId: V32_WH, skuId: 1001, locationId: 1001, batchNo: adjBatch,
      adjustType: 'INCREASE', qty: 2, reasonCode: 'STOCK_GAIN', reason: 'e2e 盘盈调整'
    }, '新建调整单');
    v32AdjId = adj.id;
    ok(String(adj.adjustNo).startsWith('ADJ-') && adj.status === 'DRAFT', '调整单号 ADJ- 且 DRAFT');
    const adjReplay = await api('POST', '/wms_inventory_adjust', {
      requestId: RID('v32-adj'), warehouseId: V32_WH, skuId: 1001, locationId: 1001, batchNo: adjBatch,
      adjustType: 'INCREASE', qty: 2, reasonCode: 'STOCK_GAIN'
    }, '调整单创建重放');
    eq(adjReplay.replayed === true ? 1 : 0, 1, '同 requestId 创建应回放');
    const execDraft = await raw('POST', `${GATEWAY}/wms_inventory_adjust/${v32AdjId}/execute`, { requestId: RID('v32-adj-exec-early') });
    assert(execDraft.json && execDraft.json.code === 40001 && String(execDraft.json.msg).includes('未审批通过'),
      `DRAFT 调整单执行应 40001：${execDraft.text.slice(0, 140)}`);
    const sub = await api('POST', `/wms_inventory_adjust/${v32AdjId}/submit`, { comment: '提交' }, '调整单提交');
    eq(sub.status === 'IN_APPROVAL' && sub.approvalStatus === '1' ? 1 : 0, 1, '提交后 IN_APPROVAL/1');
    const noRole = await raw('POST', `${GATEWAY}/wms_inventory_adjust/${v32AdjId}/approve`, { comment: '越权' },
      { 'Content-Type': 'application/json', Authorization: `Bearer ${V32_NOPERM_TOKEN}` });
    assert(noRole.json && noRole.json.code === 403 && String(noRole.json.msg).includes('不具备该审批节点的处理角色'),
      `调整单无角色审批应 403：${noRole.text.slice(0, 160)}`);
    const appr = await api('POST', `/wms_inventory_adjust/${v32AdjId}/approve`, { comment: '同意' }, '调整单审批');
    eq(appr.status === 'APPROVED' && appr.approvalStatus === '2' ? 1 : 0, 1, '审批后 APPROVED/2');
    const execRid = RID('v32-adj-exec');
    const exec = await api('POST', `/wms_inventory_adjust/${v32AdjId}/execute`, { requestId: execRid }, '执行调整单');
    eq(exec.status === 'EXECUTED' ? 1 : 0, 1, '执行后 EXECUTED');
    const row = sqlObjects(`SELECT id, qty_on_hand FROM wms_inventory WHERE batch_no = '${adjBatch}' AND deleted = 0`)[0];
    ok(row, '执行后应生成/更新库存行');
    eq(Number(row.qty_on_hand), 2, '调整后库存行在库量=2');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${adj.adjustNo}' AND txn_type = 'ADJUST'`)), 1, '执行应写 1 条 ADJUST 流水');
    const replayExec = await api('POST', `/wms_inventory_adjust/${v32AdjId}/execute`, { requestId: execRid }, '调整单执行重放');
    eq(replayExec.replayed === true ? 1 : 0, 1, '同 requestId 执行应回放');
    eq(Number(sqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE batch_no = '${adjBatch}' AND deleted = 0`)), 2, '重放不重复加库存');
    // 减库存调整单：2 - 1 = 1
    const adj2 = await api('POST', '/wms_inventory_adjust', {
      requestId: RID('v32-adj2'), warehouseId: V32_WH, skuId: 1001, locationId: 1001, batchNo: adjBatch,
      adjustType: 'DECREASE', qty: 1, reasonCode: 'STOCK_LOSS', reason: 'e2e 盘亏调整'
    }, '新建减库存调整单');
    v32Adj2Id = adj2.id;
    await api('POST', `/wms_inventory_adjust/${v32Adj2Id}/submit`, { comment: '提交' }, '减库存调整单提交');
    await api('POST', `/wms_inventory_adjust/${v32Adj2Id}/approve`, { comment: '同意' }, '减库存调整单审批');
    const exec2 = await api('POST', `/wms_inventory_adjust/${v32Adj2Id}/execute`, { requestId: RID('v32-adj2-exec') }, '执行减库存调整');
    eq(exec2.status === 'EXECUTED' ? 1 : 0, 1, '减库存调整执行 EXECUTED');
    eq(Number(sqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE batch_no = '${adjBatch}' AND deleted = 0`)), 1, '减库存后剩余 1');
    // 驳回路径
    const adj3 = await api('POST', '/wms_inventory_adjust', {
      requestId: RID('v32-adj3'), warehouseId: V32_WH, skuId: 1001, locationId: 1001, batchNo: adjBatch,
      adjustType: 'INCREASE', qty: 5, reasonCode: 'STOCK_GAIN'
    }, '新建待驳回调整单');
    await api('POST', `/wms_inventory_adjust/${adj3.id}/submit`, { comment: '提交' }, '待驳回单提交');
    const rej = await api('POST', `/wms_inventory_adjust/${adj3.id}/reject`, { comment: '证据不足' }, '驳回调整单');
    eq(rej.status === 'REJECTED' && rej.approvalStatus === '3' ? 1 : 0, 1, '驳回后 REJECTED/3');
    eq(Number(sqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE batch_no = '${adjBatch}' AND deleted = 0`)), 1, '驳回不改变库存');
  });

  await step('V3.2-F10 盘点计划：CRUD/生成盘点单/不重复生成/盲盘无账面字段/盈亏报表', async () => {
    const plan = await api('POST', '/wms_stocktake_plan', {
      planNo: `E2E-V32-SP-${RUN}`, planName: 'E2E 循环盘点计划', warehouseId: V32_WH, cycleType: 'WEEKLY',
      cycleDay: 1, blindFlag: 1, dynamicFlag: 0, ownerUsername: 'admin', enabled: 1, nextRunDate: '2026-12-27'
    }, '新建盘点计划');
    v32PlanId = plan.id;
    ok(v32PlanId, '新建计划返回 id');
    const upd = await api('PUT', '/wms_stocktake_plan', {
      id: v32PlanId, planNo: `E2E-V32-SP-${RUN}`, planName: 'E2E 循环盘点计划-改', warehouseId: V32_WH,
      cycleType: 'WEEKLY', cycleDay: 2, blindFlag: 1, dynamicFlag: 0, ownerUsername: 'admin', enabled: 1
    }, '修改盘点计划');
    eq(upd.updated, 1, '计划应更新 1 行');
    const page = await api('POST', '/wms_stocktake_plan/page', { pageNum: 1, pageSize: 50 }, '计划分页');
    ok(page.records.some((r) => r.id === v32PlanId), '计划分页包含新计划');
    const gen = await api('POST', `/wms_stocktake_plan/${v32PlanId}/generate`, { requestId: RID('v32-sp-gen') }, '生成盘点单');
    ok(gen.created === true && gen.stocktakeId, '首次生成应 created=true');
    v32StId = gen.stocktakeId;
    eq(sqlOne(`SELECT status FROM wms_stocktake_order WHERE id = ${v32StId}`) === 'FROZEN' ? 1 : 0, 1, '盲盘生成后应冻结 FROZEN');
    eq(sqlOne(`SELECT stocktake_type FROM wms_stocktake_order WHERE id = ${v32StId}`) === 'BLIND' ? 1 : 0, 1, '盲盘单类型应为 BLIND');
    eq(Number(sqlOne(`SELECT last_order_id FROM wms_stocktake_plan WHERE id = ${v32PlanId}`)), Number(v32StId), '计划回写 last_order_id');
    const gen2 = await api('POST', `/wms_stocktake_plan/${v32PlanId}/generate`, { requestId: RID('v32-sp-gen2') }, '重复生成');
    ok(gen2.created === false && gen2.orderId === String(v32StId), '未终态盘点单存在时应跳过并返回原单');
    // 盲盘录实盘：选明细第一行，qty = 账面 + 2
    const item = sqlObjects(`SELECT id, system_qty, batch_no, location_id FROM wms_stocktake_item WHERE stocktake_id = ${v32StId} AND sku_id = 1001 AND location_id = 1001 ORDER BY id LIMIT 1`)[0];
    ok(item, '盘点明细应含 sku1001@1001 行');
    const countedQty = Number(item.system_qty) + 2;
    const scan = await api('POST', '/pda/stocktake/scan', {
      requestId: RID('v32-st-scan'), stocktakeId: v32StId, skuBarcode: V32_BARCODE,
      locationCode: 'A-01-01', batchNo: item.batch_no, qty: countedQty
    }, 'PDA 盲盘录实盘');
    eq(Number(scan.countedQty), countedQty, '盲盘实盘数量应落库并回传');
    ok(!('systemQty' in scan) && !('system_qty' in scan) && !('diffQty' in scan) && !('diff_qty' in scan) && !('bookQty' in scan),
      `盲盘响应不得含账面/差异字段：${JSON.stringify(scan)}`);
    eq(Number(sqlOne(`SELECT counted_qty FROM wms_stocktake_item WHERE id = ${item.id}`)), countedQty, '实盘写入明细');
    const scanReplay = await api('POST', '/pda/stocktake/scan', {
      requestId: RID('v32-st-scan'), stocktakeId: v32StId, skuBarcode: V32_BARCODE,
      locationCode: 'A-01-01', batchNo: item.batch_no, qty: countedQty
    }, '盲盘重放');
    eq(Number(scanReplay.countedQty), countedQty, '盲盘重放返回原实盘');
    const reprot = await api('GET', `/wms_stocktake_plan/${v32PlanId}/report`);
    eq(Number(reprot.profitQty), 2, '盈亏报表盘盈应为 2');
    eq(Number(reprot.lossQty), 0, '盈亏报表盘亏应为 0');
    ok((reprot.rows || []).length >= 1, '盈亏报表应有明细行');
    const delPlan = await api('POST', '/wms_stocktake_plan', {
      planNo: `E2E-V32-SP2-${RUN}`, planName: 'E2E 待删除计划', warehouseId: V32_WH, cycleType: 'DAILY', cycleDay: 1,
      blindFlag: 0, dynamicFlag: 0, ownerUsername: 'admin', enabled: 1
    }, '新建待删计划');
    const del = await api('DELETE', `/wms_stocktake_plan/${delPlan.id}`, undefined, '删除计划');
    eq(del.deleted, 1, '计划应逻辑删除 1 行');
  });

  await step('V3.2-F11 报表扩展与统一导出：7 端点 + CSV UTF-8 BOM/同口径/≤10000 行', async () => {
    // 1) 库位利用率
    const loc = await api('GET', `/wms_inventory/reports/location-utilization?warehouseId=${V32_WH}`);
    ok(loc.rows.length >= 3, `库位利用率应覆盖该仓 3 个库位，实际 ${loc.rows.length}`);
    eq(loc.summary.locationCount, loc.rows.length, '库位汇总计数=rows');
    const locA = loc.rows.find((r) => r.locationCode === 'A-01-01');
    ok(locA && Number(locA.onHand) > 0 && Number(locA.utilizationRate) > 0, 'A-01-01 应有在库量与利用率');
    ok(loc.caliber && loc.caliber.includes('max_capacity'), '库位利用率应带口径说明');
    const locCsv = await csvExport(`/wms_inventory/reports/location-utilization/export?warehouseId=${V32_WH}`);
    eq(locCsv.status, 200, '库位利用率导出 HTTP 200');
    ok(locCsv.buf[0] === 0xEF && locCsv.buf[1] === 0xBB && locCsv.buf[2] === 0xBF, 'CSV 应带 UTF-8 BOM(EF BB BF)');
    ok(String(locCsv.headers.get('content-type')).includes('text/csv'), 'Content-Type 应为 text/csv');
    eq(locCsv.headers.get('x-export-limit'), '10000', '导出上限头=10000');
    ok(locCsv.headers.get('x-export-truncated') === 'false', `未超限时截断标记 false，实际 ${locCsv.headers.get('x-export-truncated')}`);
    eq(locCsv.headers.get('x-export-total'), String(loc.rows.length), '导出总数头=报表行数');
    const locLines = locCsv.text.split('\r\n').filter((l) => l.length > 0);
    eq(locLines.length, loc.rows.length + 1, 'CSV 行数=表头+数据行（与页面同口径）');
    ok(locLines[0].includes('库位编码') && locCsv.text.includes('A-01-01'), 'CSV 表头与数据正确');

    // 2) 缺货报表
    const sh = await api('GET', `/wms_inventory/reports/shortage?warehouseId=${V32_WH}`);
    const shRow = sh.rows.find((r) => r.skuId === '1001');
    ok(shRow && Number(shRow.shortageQty) >= 99999, `缺货报表应命中 sku1001 缺口 ≥99999：${JSON.stringify(shRow)}`);
    eq(Number(shRow.shortageQty), Number(shRow.demandQty) - Number(shRow.availableQty), '缺口=需求-可用');
    ok(sh.summary.totalShortageQty >= 99999, '缺货汇总缺口量一致');
    const shCsv = await csvExport(`/wms_inventory/reports/shortage/export?warehouseId=${V32_WH}`);
    ok(shCsv.buf[0] === 0xEF && shCsv.text.includes('缺口量'), '缺货 CSV BOM+表头正确');
    eq(shCsv.text.split('\r\n').filter((l) => l.length).length, sh.rows.length + 1, '缺货 CSV 行数同口径');

    // 3) 异常报表
    const exRep = await api('GET', `/wms_inventory/reports/exception?warehouseId=${V32_WH}`);
    const exDiff = exRep.rows.find((r) => r.exceptionType === 'DIFF');
    ok(exDiff && exDiff.total >= 1 && exDiff.closedCount >= 1, '异常报表应含已关闭 DIFF 异常');
    eq(exRep.summary.total, exRep.rows.reduce((s, r) => s + Number(r.total), 0), '异常汇总总数=明细合计');
    ok(Number(exRep.summary.closeRate) > 0, '异常关闭率应 >0');
    const exCsv = await csvExport(`/wms_inventory/reports/exception/export?warehouseId=${V32_WH}`);
    ok(exCsv.buf[0] === 0xEF && exCsv.text.includes('异常类型'), '异常 CSV BOM+表头正确');

    // 4) 盘点报表
    const stRep = await api('GET', `/wms_inventory/reports/stocktake?warehouseId=${V32_WH}`);
    const stRow = stRep.rows.find((r) => r.stocktakeId === String(v32StId));
    ok(stRow && Number(stRow.profitQty) === 2, `盘点报表应含本计划盘点单且盘盈 2：${JSON.stringify(stRow)}`);
    eq(stRep.summary.profitQty >= 2 ? 1 : 0, 1, '盘点汇总盘盈应 ≥2');
    const stCsv = await csvExport(`/wms_inventory/reports/stocktake/export?warehouseId=${V32_WH}`);
    ok(stCsv.buf[0] === 0xEF && stCsv.text.includes('盘点单号'), '盘点 CSV BOM+表头正确');

    // 5) 人员绩效
    const perfRep = await api('GET', `/pda/reports/performance?warehouseId=${V32_WH}`);
    ok(perfRep.rows.some((r) => r.username === 'operator1'), '绩效报表含 operator1');
    const perfCsv = await csvExport(`/pda/reports/performance/export?warehouseId=${V32_WH}`);
    ok(perfCsv.buf[0] === 0xEF && perfCsv.text.includes('作业员'), '绩效 CSV BOM+表头正确');

    // 6) 拣货效率
    const pe = await api('GET', `/pda/reports/pick-efficiency?warehouseId=${V32_WH}&days=7`);
    ok(pe.rows.length >= 1, '拣货效率应有数据');
    const today = sqlOne('SELECT CURDATE()');
    const todayRow = pe.rows.find((r) => r.statDate === today);
    ok(todayRow && Number(todayRow.pickedQty) >= 4, `拣货效率应含今日已拣 ≥4：${JSON.stringify(todayRow)}`);
    ok(Number(pe.summary.totalTasks) >= 1, '拣货效率汇总任务数 ≥1');
    const peCsv = await csvExport(`/pda/reports/pick-efficiency/export?warehouseId=${V32_WH}&days=7`);
    ok(peCsv.buf[0] === 0xEF && peCsv.text.includes('每小时拣货量'), '拣货效率 CSV BOM+表头正确');

    // 7) 履约概览
    const fu = await api('GET', `/wms_outbound_order/reports/fulfillment?warehouseId=${V32_WH}`);
    const shippedRow = fu.rows.find((r) => r.status === 'SHIPPED');
    ok(shippedRow && shippedRow.orderCount >= 1, '履约概览应含 SHIPPED 订单');
    ok(fu.summary.shippedOrders >= 1 && Number(fu.summary.shipRate) > 0, '履约概览汇总发运数/发运率 >0');
    eq(fu.summary.totalOrders, fu.rows.reduce((s, r) => s + Number(r.orderCount), 0), '履约订单总数=状态行合计');
    const fuCsv = await csvExport(`/wms_outbound_order/reports/fulfillment/export?warehouseId=${V32_WH}`);
    ok(fuCsv.buf[0] === 0xEF && fuCsv.text.includes('订单状态'), '履约 CSV BOM+表头正确');

    // 无权限用户访问报表/看板 → 403
    const weakRep = await raw('GET', `${GATEWAY}/wms_dashboard/inventory`, undefined,
      { 'Content-Type': 'application/json', Authorization: `Bearer ${V32_NOPERM_TOKEN}` });
    assert(weakRep.status === 403 || (weakRep.json && weakRep.json.code === 403),
      `无 wms:dashboard 权限访问看板应 403，实际 HTTP ${weakRep.status}：${weakRep.text.slice(0, 120)}`);
  });

  await step('V3.2-F12 四类看板：库存/进度/出入库吞吐/异常预警 + PDA 看板，数值与明细一致', async () => {
    const inv = await api('GET', `/wms_dashboard/inventory?warehouseId=${V32_WH}`);
    ok(inv.rows.length >= 1 && Number(inv.summary.onHand) > 0, '库存看板应有在库数据');
    eq(inv.summary.batchCount, inv.rows.reduce((s, r) => s + Number(r.batchCount), 0), '库存看板批次数=各仓合计');
    ok(inv.expiry && 'expiring30Qty' in inv.expiry, '库存看板应含临期分布');
    ok(inv.updatedAt, '库存看板应带 updatedAt');
    const invDb = Number(sqlOne(`SELECT COALESCE(SUM(qty_on_hand),0) FROM wms_inventory WHERE deleted=0 AND warehouse_id=${V32_WH}`));
    eq(Number(inv.summary.onHand), invDb, '库存看板在库总量=wms_inventory 实算');

    const prog = await api('GET', `/wms_dashboard/progress?warehouseId=${V32_WH}`);
    ok(Number(prog.summary.taskTotal) >= 3 && Number(prog.summary.taskDone) >= 1, '进度看板任务总数/完成数>0');
    ok(Array.isArray(prog.rows) && prog.updatedAt, '进度看板 rows/updatedAt 完整');
    const taskDb = Number(sqlOne(`SELECT COUNT(*) FROM wms_task_pool WHERE deleted=0 AND warehouse_id=${V32_WH}`));
    eq(Number(prog.summary.taskTotal), taskDb, '进度看板任务总数=wms_task_pool 实算');

    const inb = await api('GET', `/wms_dashboard/inbound?warehouseId=${V32_WH}`);
    eq(inb.rows.length, 24, '入库看板应返回 24 个小时桶');
    ok(Number(inb.summary.totalQty) >= 10 && Number(inb.summary.totalCount) >= 1, `入库看板今日吞吐应 ≥10：${JSON.stringify(inb.summary)}`);
    const outb = await api('GET', `/wms_dashboard/outbound?warehouseId=${V32_WH}`);
    eq(outb.rows.length, 24, '出库看板应返回 24 个小时桶');
    ok(Number(outb.summary.totalQty) >= 4 && Number(outb.summary.totalCount) >= 1, `出库看板今日吞吐应 ≥4：${JSON.stringify(outb.summary)}`);
    ok(inb.updatedAt && outb.updatedAt, '吞吐看板应带 updatedAt');

    const ea = await api('GET', `/wms_dashboard/exception-alert?warehouseId=${V32_WH}`);
    ok(Number(ea.summary.exceptionTotal) >= 1 && Number(ea.summary.closedExceptions) >= 1, '异常预警看板异常总数/已关闭 ≥1');
    ok(Number(ea.summary.openAlerts) >= 1, '异常预警看板应含未处理预警（闭环后重扫重开）');
    ok(Array.isArray(ea.rows) && Array.isArray(ea.alerts) && ea.alerts.length >= 1, '异常预警看板应含类型行与最近预警');
    ok(ea.updatedAt, '异常预警看板应带 updatedAt');

    // PDA 看板
    const pdTasks = await api('GET', `/pda/dashboard/tasks?warehouseId=${V32_WH}`);
    ok(Number(pdTasks.summary.taskTotal) >= 3 && Array.isArray(pdTasks.rows) && pdTasks.rows.length >= 1, 'PDA 任务看板应有状态分布');
    eq(Number(pdTasks.summary.taskTotal), taskDb, 'PDA 任务看板总数与库一致');
    const pdEa = await api('GET', `/pda/dashboard/exception-alert?warehouseId=${V32_WH}`);
    ok(Number(pdEa.summary.exceptionTotal) >= 1 && Number(pdEa.summary.openAlerts) >= 1, 'PDA 异常预警看板应有数据');
  });


  // =====================================================================
  // V3.3 集成与初始化：F-01 开放接口 / F-02 状态回传 / F-03 打印 / F-04 导入 / F-05 库位利用率
  // =====================================================================
  console.log('\n[V3.3 集成与初始化]');

  const V33_WH = 1001;
  const V33_SKU_ID = 91021;
  const V33_SKU_CODE = `E2E-SKU-${RUN}`;
  const V33_INV_ID = 91011;
  const V33_TPL = `E2E-TPL33-${RUN}`;
  const V33_APP = `E2E-APP-${RUN}`;
  const V33_APP_SECRET = `sk-e2e-${RUN}-secret`;
  const V33_PUSH_APP = `E2E-PUSH-${RUN}`;
  const V33_PUSH_SECRET = `sk-e2e-push-${RUN}`;
  const V33_OFF_APP = `E2E-OFF-${RUN}`;
  const V33_OFF_SECRET = `sk-e2e-off-${RUN}`;
  const APP_DEMO = 'APP-DEMO';
  const APP_DEMO_SECRET = 'sk-demo-secret';
  const IMP = `E2E-IMP-${RUN}`;
  const printerCode = `E2E-PRT-${RUN}`;
  let v33Secret = V33_APP_SECRET;
  let v33AppId = null;
  let openOrderId = null;
  let openOrderNo = null;
  let shortOrderId = null;
  let pushOrderId = null;
  let printerId = null;

  await step('V3.3-F00 夹具：专用 SKU/库存/标签模板 + 开放应用(含停用/PUSH)建档', async () => {
    sql(`INSERT INTO wms_sku (id, sku_code, sku_name, barcode, spec, unit, weight, volume, shelf_life, is_batch, is_serial, status)
         VALUES (${V33_SKU_ID}, '${V33_SKU_CODE}', 'E2E 开放接口专用SKU', '6900000000000', 'E2E', '件', 0.5, 0.001, 0, 0, 0, 1)`);
    sql(`INSERT INTO wms_inventory (id, warehouse_id, owner_id, sku_id, location_id, batch_no,
           qty_on_hand, qty_allocated, qty_locked, version)
         VALUES (${V33_INV_ID}, ${V33_WH}, 1001, ${V33_SKU_ID}, 1001, 'OPEN-E2E-${RUN}', 100, 0, 0, 0)`);
    sql(`INSERT INTO wms_label_template (id, template_code, template_name, doc_type, width_mm, height_mm, content, field_spec, status)
         VALUES (910021, '${V33_TPL}', 'E2E 出库单模板', 'OUTBOUND', 100, 60,
           '<div class="e2e">\${orderNo}|\${carrier}|\${totalQty}|\${lineCount}|\${trackingNo}</div>',
           '["orderNo","carrier","totalQty","lineCount","trackingNo"]', 1)`);
    const inv = inventoryRow(V33_INV_ID);
    eq(inv.qty_on_hand, 100, '夹具库存行在库量 100');
    eq(inv.qty_available, 100, '夹具库存 qty_available 生成列=100');

    v33AppId = (await api('POST', '/wms_open_app', { appCode: V33_APP, appName: 'E2E 开放接口应用', appType: 'ERP',
      appSecret: V33_APP_SECRET, warehouseId: V33_WH, callbackMode: 'PULL' }, '新增开放应用')).id;
    ok(v33AppId && typeof v33AppId === 'string', '新增应用返回字符串 id');
    eq(sqlOne(`SELECT app_secret FROM wms_open_app WHERE app_code='${V33_APP}'`), V33_APP_SECRET, '应用密钥落库');
    eq(sqlOne(`SELECT callback_mode FROM wms_open_app WHERE app_code='${V33_APP}'`), 'PULL', '未指定回传模式默认 PULL');

    const offApp = await api('POST', '/wms_open_app', { appCode: V33_OFF_APP, appName: 'E2E 已停用应用', appType: 'OMS',
      appSecret: V33_OFF_SECRET, warehouseId: V33_WH, callbackMode: 'PULL', status: 0 }, '新增停用应用');
    ok(offApp.id, '停用应用也能建档');
    eq(sqlOne(`SELECT status FROM wms_open_app WHERE app_code='${V33_OFF_APP}'`), 0, '停用应用 status=0 落库');

    const pushApp = await api('POST', '/wms_open_app', { appCode: V33_PUSH_APP, appName: 'E2E PUSH 应用', appType: 'OMS',
      appSecret: V33_PUSH_SECRET, warehouseId: V33_WH, callbackMode: 'PUSH',
      callbackUrl: 'http://127.0.0.1:1/e2e-hook' }, '新增 PUSH 应用');
    ok(pushApp.id, 'PUSH 应用建档成功');
    eq(sqlOne(`SELECT callback_mode FROM wms_open_app WHERE app_code='${V33_PUSH_APP}'`), 'PUSH', 'PUSH 应用回传模式落库');
    eq(sqlOne(`SELECT callback_url FROM wms_open_app WHERE app_code='${V33_PUSH_APP}'`), 'http://127.0.0.1:1/e2e-hook', '回传地址落库');
  });

  await step('V3.3-F01 应用查询与掩码：详情/分页/下拉只给掩码密钥，停用应用不出现在下拉', async () => {
    const d1 = await api('GET', `/wms_open_app/${v33AppId}`, undefined, '应用详情');
    eq(d1.appSecret, '******', '详情密钥掩码返回');
    eq(d1.appCode, V33_APP, '详情 appCode 一致');
    eq(d1.callbackMode, 'PULL', '详情 callbackMode=PULL');
    eq(d1.warehouseId, V33_WH, '详情默认仓库 1001');
    const pg = await api('POST', '/wms_open_app/page', { pageNum: 1, pageSize: 10, appCode: V33_APP }, '应用分页');
    eq(Number(pg.total), 1, '按 appCode 过滤命中 1 条');
    eq(pg.records[0].appSecret, '******', '分页记录密钥掩码');
    eq(pg.records[0].appCode, V33_APP, '分页记录编码一致');
    const opts = await api('GET', '/wms_open_app/options', undefined, '应用下拉');
    ok(opts.some((a) => a.appCode === V33_APP), 'options 含启用应用');
    ok(!opts.some((a) => a.appCode === V33_OFF_APP), 'options 不含已停用应用');
    ok(opts.every((a) => a.appSecret === '******'), 'options 密钥全部掩码');
  });

  await step('V3.3-F01 开放接口验签：缺头/未知应用/错签名/过期/重放/停用全部被拒', async () => {
    const noHeader = await raw('POST', `${GATEWAY}/open/api/v1/outbound/orders`, { extOrderNo: 'X' },
      { 'Content-Type': 'application/json' });
    eq(noHeader.status, 200, '缺签名头仍返回 HTTP 200');
    ok(noHeader.json && noHeader.json.code !== 200, '缺签名头应被拒');
    ok(String(noHeader.json.msg).includes('缺少开放接口签名头'), `缺签名头文案：${noHeader.json.msg}`);

    await openRejected('GET', '/open/api/v1/events', undefined, `E2E-NOPE-${RUN}`, 'sk-nope', '未知应用', '应用不存在');
    await openRejected('GET', '/open/api/v1/events', undefined, V33_APP, 'sk-wrong', '签名错误', '签名校验失败');
    const expired = openHeaders(V33_APP, V33_APP_SECRET, { timestamp: Date.now() - 10 * 60 * 1000 });
    await openRejected('GET', '/open/api/v1/events', undefined, V33_APP, V33_APP_SECRET, '过期时间戳', '请求已过期', { rawHeaders: expired });
    const future = openHeaders(V33_APP, V33_APP_SECRET, { timestamp: Date.now() + 10 * 60 * 1000 });
    await openRejected('GET', '/open/api/v1/events', undefined, V33_APP, V33_APP_SECRET, '未来时间戳', '请求已过期', { rawHeaders: future });
    await openRejected('GET', '/open/api/v1/events', undefined, V33_OFF_APP, V33_OFF_SECRET, '停用应用', '已停用');
    // 重放：同一份签名头第二次必被拒
    const hv = openHeaders(APP_DEMO, APP_DEMO_SECRET);
    const first = await openApi('GET', '/open/api/v1/outbound/orders/EXT-DEMO-0001', undefined, APP_DEMO, APP_DEMO_SECRET,
      '首次请求', { rawHeaders: hv });
    eq(first.extOrderNo, 'EXT-DEMO-0001', '演示映射单可按外部单号查到');
    eq(first.orderNo, OUT_NO, '演示映射指向演示出库单');
    await openRejected('GET', '/open/api/v1/outbound/orders/EXT-DEMO-0001', undefined, APP_DEMO, APP_DEMO_SECRET,
      '重放同一 nonce', '请求已重放', { rawHeaders: hv });
    const missingApp = await openCall('GET', '/open/api/v1/events', undefined, '', '', { rawHeaders: {} });
    ok(missingApp.json && missingApp.json.code !== 200, '空头被拒');
  });

  await step('V3.3-F01 应用维护：更新保留密钥、重置密钥后旧密钥立即失效', async () => {
    await api('PUT', '/wms_open_app', { id: v33AppId, appCode: V33_APP, appName: 'E2E 开放接口应用（已改名）', appType: 'ERP',
      appSecret: '******', warehouseId: V33_WH, callbackMode: 'PULL', status: 1 }, '修改应用');
    eq(sqlOne(`SELECT app_name FROM wms_open_app WHERE app_code='${V33_APP}'`), 'E2E 开放接口应用（已改名）', '应用名称已更新');
    eq(sqlOne(`SELECT app_secret FROM wms_open_app WHERE app_code='${V33_APP}'`), V33_APP_SECRET, '掩码回传不覆盖密钥');
    const q1 = await openApi('GET', '/open/api/v1/events', undefined, V33_APP, V33_APP_SECRET, '更新后原密钥仍可验签');
    eq(q1.appCode, V33_APP, '验签成功返回应用编码');
    eq(q1.callbackMode, 'PULL', '拉取接口返回 callbackMode');
    ok(Array.isArray(q1.rows), '拉取接口 rows 为数组');

    const rst = await api('POST', `/wms_open_app/${v33AppId}/reset-secret`, {}, '重置密钥');
    ok(typeof rst.appSecret === 'string' && rst.appSecret.length > 20, '重置后返回新明文密钥');
    ok(rst.appSecret !== V33_APP_SECRET, '新密钥与旧密钥不同');
    await openRejected('GET', '/open/api/v1/events', undefined, V33_APP, V33_APP_SECRET, '旧密钥验签', '签名校验失败');
    const q2 = await openApi('GET', '/open/api/v1/events', undefined, V33_APP, rst.appSecret, '新密钥验签');
    eq(q2.appCode, V33_APP, '新密钥验签成功');
    eq(sqlOne(`SELECT app_secret FROM wms_open_app WHERE app_code='${V33_APP}'`), rst.appSecret, '新密钥已落库');
    const d2 = await api('GET', `/wms_open_app/${v33AppId}`, undefined, '重置后详情');
    eq(d2.appSecret, '******', '重置后详情仍掩码');
    v33Secret = rst.appSecret;
  });

  await step('V3.3-F01 开放下单：自动分配落库、同 requestId 幂等回放、同单不同内容被拒', async () => {
    const ext1 = `E2E-OPEN-${RUN}-1`;
    const body = { extOrderNo: ext1, requestId: `e2e-open-${RUN}-1`, items: [{ skuCode: V33_SKU_CODE, qty: 10 }] };
    const d = await openApi('POST', '/open/api/v1/outbound/orders', body, V33_APP, v33Secret, '开放下单');
    eq(d.extOrderNo, ext1, '返回外部单号');
    eq(d.duplicated, false, '首次下单 duplicated=false');
    ok(String(d.orderNo).startsWith('OB'), `WMS 单号应为 OB 前缀：${d.orderNo}`);
    eq(d.status, 'ALLOCATED', '下单并自动分配成功 → ALLOCATED');
    eq(d.allocationStatus, 'ALLOCATED', '无缺口 allocationStatus=ALLOCATED');
    eq(d.shortageQty, 0, '无缺口 shortageQty=0');
    ok(typeof d.orderId === 'string', 'orderId 以字符串下发');
    ok(d.callback && d.callback.status === 'PENDING', `下单响应带回调摘要 PENDING：${JSON.stringify(d.callback)}`);
    openOrderId = d.orderId; openOrderNo = d.orderNo;

    const ord = sqlObjects(`SELECT order_no, status, warehouse_id, ref_no FROM wms_outbound_order WHERE ref_no='${ext1}'`);
    eq(ord.length, 1, '出库单落库 1 张');
    eq(ord[0].status, 'ALLOCATED', '单据状态落库 ALLOCATED');
    eq(ord[0].ref_no, ext1, 'ref_no=外部单号');
    eq(ord[0].warehouse_id, String(V33_WH), '缺省仓库取应用配置 1001');
    eq(ord[0].order_no, d.orderNo, '返回单号与库一致');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_outbound_order_item WHERE order_id=${d.orderId}`), 1, '明细 1 行');
    eq(sqlOne(`SELECT order_qty FROM wms_outbound_order_item WHERE order_id=${d.orderId}`), 10, '明细需求量 10');
    eq(sqlOne(`SELECT allocated_qty FROM wms_outbound_order_item WHERE order_id=${d.orderId}`), 10, '明细已分配 10');
    const map = sqlObjects(`SELECT app_code, ext_order_no, wms_doc_no, payload_hash, request_id FROM wms_open_order_map WHERE app_code='${V33_APP}' AND ext_order_no='${ext1}'`);
    eq(map.length, 1, '外部单号映射落库 1 条');
    eq(map[0].wms_doc_no, d.orderNo, '映射 WMS 单号一致');
    eq(String(map[0].payload_hash).length, 64, 'payload_hash 为 64 位 SHA-256');
    eq(map[0].request_id, body.requestId, '映射记录首次 requestId');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_open_callback_task WHERE app_code='${V33_APP}' AND wms_doc_id=${d.orderId} AND event='ALLOCATED'`), 1, 'ALLOCATED 回传任务入队 1 条');
    eq(inventoryRow(V33_INV_ID).qty_on_hand, 100, '下单不改变在库量');
    eq(inventoryRow(V33_INV_ID).qty_allocated, 10, '自动分配占用 10');
    eq(inventoryRow(V33_INV_ID).qty_available, 90, '可用量=100-10');

    // 同 requestId 重复推送 → 回放，不重复建单/不重复占用
    const dup = await openApi('POST', '/open/api/v1/outbound/orders', body, V33_APP, v33Secret, '重复下单');
    eq(dup.duplicated, true, '重复推送 duplicated=true');
    eq(dup.orderNo, d.orderNo, '重复推送返回同一 WMS 单号');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_outbound_order WHERE ref_no='${ext1}'`), 1, '未重复建单');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_open_order_map WHERE app_code='${V33_APP}' AND ext_order_no='${ext1}'`), 1, '映射仍 1 条');
    eq(inventoryRow(V33_INV_ID).qty_allocated, 10, '未重复占用');
    // 同外部单号 + 同内容但新 requestId → 仍回放首次结果
    const dup2 = await openApi('POST', '/open/api/v1/outbound/orders', { ...body, requestId: `e2e-open-${RUN}-1c` }, V33_APP, v33Secret, '同内容新请求号');
    eq(dup2.duplicated, true, '同内容新 requestId 也回放');
    eq(dup2.orderNo, d.orderNo, '回放同一单号');
    eq(inventoryRow(V33_INV_ID).qty_allocated, 10, '回放不再占用');
    // 同外部单号 + 不同内容 + 新 requestId → 拒绝改单
    const changed = await openRejected('POST', '/open/api/v1/outbound/orders',
      { extOrderNo: ext1, requestId: `e2e-open-${RUN}-1b`, items: [{ skuCode: V33_SKU_CODE, qty: 12 }] },
      V33_APP, v33Secret, '同单不同内容', '外部单号已存在且内容不一致');
    eq(changed.code !== 200 ? 1 : 0, 1, '改内容被拒返回非 200 业务码');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_outbound_order WHERE ref_no='${ext1}'`), 1, '改内容被拒后单据数不变');
    eq(sqlOne(`SELECT order_qty FROM wms_outbound_order_item WHERE order_id=${d.orderId}`), 10, '明细数量未被改单');
  });

  await step('V3.3-F01 下单边界：SKU 不存在整单拒绝、库存不足建单 SHORTAGE、查询端点状态一致', async () => {
    const extX = `E2E-OPEN-${RUN}-X`;
    await openRejected('POST', '/open/api/v1/outbound/orders',
      { extOrderNo: extX, requestId: `e2e-open-${RUN}-x`, items: [{ skuCode: 'NOPE-SKU-XXX', qty: 1 }] },
      V33_APP, v33Secret, 'SKU 不存在', 'SKU 编码不存在');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_outbound_order WHERE ref_no='${extX}'`), 0, 'SKU 不存在不建单');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_open_order_map WHERE ext_order_no='${extX}'`), 0, 'SKU 不存在不落映射');
    await openRejected('POST', '/open/api/v1/outbound/orders',
      { extOrderNo: `E2E-OPEN-${RUN}-Q0`, requestId: `e2e-open-${RUN}-q0`, items: [] },
      V33_APP, v33Secret, '空明细', '');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_outbound_order WHERE ref_no='E2E-OPEN-${RUN}-Q0'`), 0, '空明细不建单');

    const ext2 = `E2E-OPEN-${RUN}-2`;
    const short = await openApi('POST', '/open/api/v1/outbound/orders',
      { extOrderNo: ext2, requestId: `e2e-open-${RUN}-2`, ownerId: 1001, priority: 3, carrier: '顺丰速运',
        items: [{ skuCode: V33_SKU_CODE, qty: 110 }] }, V33_APP, v33Secret, '库存不足下单');
    shortOrderId = short.orderId;
    eq(short.allocationStatus, 'SHORTAGE', '库存不足 allocationStatus=SHORTAGE');
    eq(short.status, 'PARTIAL', '单据状态 PARTIAL（部分分配）');
    eq(short.shortageQty, 20, '缺口量 110-90=20');
    eq(short.duplicated, false, '缺货单仍为首次建单');
    eq(short.priority, 3, '优先级透传');
    eq(short.carrier, '顺丰速运', '承运商透传');
    eq(sqlOne(`SELECT status FROM wms_outbound_order WHERE ref_no='${ext2}'`), 'PARTIAL', '缺货单状态落库 PARTIAL');
    eq(inventoryRow(V33_INV_ID).qty_allocated, 100, '库存全部占满 100');
    eq(inventoryRow(V33_INV_ID).qty_available, 0, '可用量为 0');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_open_callback_task WHERE app_code='${V33_APP}' AND wms_doc_id=${shortOrderId} AND event='ALLOCATED'`), 1, '缺货单也入队 ALLOCATED 事件');

    const qShort = await openApi('GET', `/open/api/v1/outbound/orders/${ext2}`, undefined, V33_APP, v33Secret, '查询缺货单');
    eq(qShort.extOrderNo, ext2, '查询返回外部单号');
    eq(qShort.status, 'PARTIAL', '查询状态一致');
    eq(qShort.allocationStatus, 'SHORTAGE', '查询 allocationStatus=SHORTAGE');
    eq(qShort.shortageQty, 20, '查询缺口 20');
    eq(qShort.items[0].orderQty, 110, '查询明细需求量 110');
    eq(qShort.items[0].allocatedQty, 90, '查询明细已分配 90');
    eq(qShort.items[0].pickedQty, 0, '查询明细已拣 0');
    eq(qShort.items[0].shippedQty, 0, '查询明细已发 0');
    ok(qShort.callback && qShort.callback.status === 'PENDING', `查询带回传摘要 PENDING：${JSON.stringify(qShort.callback)}`);
    eq(qShort.callback.attempt, 0, '回传摘要 attempt=0');

    const q1 = await openApi('GET', `/open/api/v1/outbound/orders/E2E-OPEN-${RUN}-1`, undefined, V33_APP, v33Secret, '查询已分配单');
    eq(q1.orderNo, openOrderNo, '查询单号与下单一致');
    eq(q1.status, 'ALLOCATED', '查询状态 ALLOCATED');
    eq(q1.shortageQty, 0, '查询无缺口');
    eq(q1.items[0].allocatedQty, 10, '查询已分配 10');
    await openRejected('GET', `/open/api/v1/outbound/orders/NO-SUCH-${RUN}`, undefined, V33_APP, v33Secret, '查询不存在单', '外部单号不存在');
  });

  await step('V3.3-F01 外部取消：已分配/PARTIAL 释放占用并回传、幂等不二次释放、已拣货与已发运拒绝', async () => {
    // 1) PARTIAL 缺货单：先释放 90 件占用再取消
    const c2 = await openApi('POST', `/open/api/v1/outbound/orders/E2E-OPEN-${RUN}-2/cancel`,
      { requestId: `e2e-open-cancel-${RUN}-2`, reason: 'e2e 释放占用' }, V33_APP, v33Secret, '取消缺货单');
    eq(c2.status, 'CANCELLED', '缺货单取消成功');
    eq(c2.released, true, '缺货单释放占用 released=true');
    eq(c2.duplicated, false, '首次取消 duplicated=false');
    eq(c2.orderNo, sqlOne(`SELECT order_no FROM wms_outbound_order WHERE id=${shortOrderId}`), '取消返回 WMS 单号一致');
    eq(sqlOne(`SELECT status FROM wms_outbound_order WHERE id=${shortOrderId}`), 'CANCELLED', '缺货单状态落库 CANCELLED');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_outbound_order_item WHERE order_id=${shortOrderId} AND allocated_qty<>0`), 0, '取消后明细已分配归零');
    eq(inventoryRow(V33_INV_ID).qty_allocated, 10, '只释放缺货单的 90，1 号单占用 10 保留');
    eq(inventoryRow(V33_INV_ID).qty_available, 90, '可用量恢复 90');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_open_callback_task WHERE app_code='${V33_APP}' AND wms_doc_id=${shortOrderId} AND event='CANCELLED'`), 1, 'CANCELLED 回传入队 1 条');
    const cbRow = sqlObjects(`SELECT payload, status FROM wms_open_callback_task WHERE app_code='${V33_APP}' AND wms_doc_id=${shortOrderId} AND event='CANCELLED'`)[0];
    eq(cbRow.status, 'PENDING', 'CANCELLED 任务初始 PENDING');
    const cbPayload = JSON.parse(cbRow.payload);
    eq(cbPayload.event, 'CANCELLED', '载荷 event=CANCELLED');
    eq(cbPayload.extOrderNo, `E2E-OPEN-${RUN}-2`, '载荷带外部单号');
    // 2) 幂等：同 requestId 回放，不二次释放
    const c2b = await openApi('POST', `/open/api/v1/outbound/orders/E2E-OPEN-${RUN}-2/cancel`,
      { requestId: `e2e-open-cancel-${RUN}-2`, reason: 'e2e 释放占用' }, V33_APP, v33Secret, '重复取消');
    eq(c2b.duplicated, true, '同 requestId 重复取消回放');
    eq(c2b.status, 'CANCELLED', '回放状态 CANCELLED');
    eq(inventoryRow(V33_INV_ID).qty_allocated, 10, '重复取消不二次释放');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_open_callback_task WHERE app_code='${V33_APP}' AND wms_doc_id=${shortOrderId} AND event='CANCELLED'`), 1, 'CANCELLED 事件不重复入队');
    // 3) 已取消单再换 requestId 取消 → 幂等返回，不释放
    const c2c = await openApi('POST', `/open/api/v1/outbound/orders/E2E-OPEN-${RUN}-2/cancel`,
      { requestId: `e2e-open-cancel-${RUN}-2b` }, V33_APP, v33Secret, '已取消单再取消');
    eq(c2c.duplicated, true, '已取消单再取消 duplicated=true');
    eq(c2c.released, false, '已取消单不再释放占用');
    eq(inventoryRow(V33_INV_ID).qty_allocated, 10, '库存占用未变');
    // 4) 已分配单（ALLOCATED）取消：释放 10 件，库存回到 100 可用
    const c1 = await openApi('POST', `/open/api/v1/outbound/orders/E2E-OPEN-${RUN}-1/cancel`,
      { requestId: `e2e-open-cancel-${RUN}-1`, reason: 'e2e 取消已分配单' }, V33_APP, v33Secret, '取消已分配单');
    eq(c1.status, 'CANCELLED', '已分配单取消成功');
    eq(c1.orderNo, openOrderNo, '取消返回单号一致');
    eq(c1.released, true, '已分配单 released=true');
    eq(sqlOne(`SELECT status FROM wms_outbound_order WHERE id=${openOrderId}`), 'CANCELLED', '已分配单状态落库 CANCELLED');
    eq(inventoryRow(V33_INV_ID).qty_allocated, 0, '取消后占用归零');
    eq(inventoryRow(V33_INV_ID).qty_available, 100, '取消后可用量恢复 100');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_open_callback_task WHERE app_code='${V33_APP}' AND wms_doc_id=${openOrderId} AND event='CANCELLED'`), 1, '已分配单 CANCELLED 入队');
    const h1 = sqlOne(`SELECT ext_status FROM wms_open_order_map WHERE app_code='${V33_APP}' AND ext_order_no='E2E-OPEN-${RUN}-1'`);
    eq(h1, 'CANCELLED', '映射 ext_status 随回传入队更新为 CANCELLED');

    // 5) 已拣货/已发运拒绝取消（状态用 SQL 夹具模拟，验证拒绝路径不释放库存）
    const ext3 = `E2E-OPEN-${RUN}-3`;
    const o3 = await openApi('POST', '/open/api/v1/outbound/orders',
      { extOrderNo: ext3, requestId: `e2e-open-${RUN}-3`, items: [{ skuCode: V33_SKU_CODE, qty: 5 }] }, V33_APP, v33Secret, '待拦截订单');
    eq(o3.status, 'ALLOCATED', '拦截用订单分配成功');
    eq(inventoryRow(V33_INV_ID).qty_allocated, 5, '拦截用订单占用 5');
    sql(`UPDATE wms_outbound_order SET status='PICKING' WHERE id=${o3.orderId}`);
    await openRejected('POST', `/open/api/v1/outbound/orders/${ext3}/cancel`,
      { requestId: `e2e-open-cancel-${RUN}-3` }, V33_APP, v33Secret, '已拣货单取消', '当前状态不允许取消');
    eq(sqlOne(`SELECT status FROM wms_outbound_order WHERE id=${o3.orderId}`), 'PICKING', '拒绝后单据状态保持 PICKING');
    eq(inventoryRow(V33_INV_ID).qty_allocated, 5, '拒绝后占用未被释放（事务回滚）');
    sql(`UPDATE wms_outbound_order SET status='SHIPPED' WHERE id=${o3.orderId}`);
    await openRejected('POST', `/open/api/v1/outbound/orders/${ext3}/cancel`,
      { requestId: `e2e-open-cancel-${RUN}-3b` }, V33_APP, v33Secret, '已发运单取消', '当前状态不允许取消');
    eq(sqlOne(`SELECT status FROM wms_outbound_order WHERE id=${o3.orderId}`), 'SHIPPED', '拒绝后单据状态保持 SHIPPED');
    eq(inventoryRow(V33_INV_ID).qty_allocated, 5, '已发运单拒绝取消占用未变');
    await openRejected('POST', `/open/api/v1/outbound/orders/NO-SUCH-${RUN}/cancel`,
      { requestId: `e2e-open-cancel-${RUN}-x` }, V33_APP, v33Secret, '取消不存在单', '外部单号不存在');
    await openRejected('POST', `/open/api/v1/outbound/orders/${ext3}/cancel`, {},
      V33_APP, v33Secret, '缺 requestId 取消', 'requestId 不能为空');
  });

  await step('V3.3-F02 回传 PULL：发运后 SHIPPED 事件可拉取、ACK 后不再返回、重复 ACK 被拒', async () => {
    const pull1 = await openApi('GET', '/open/api/v1/events?status=PENDING&limit=100', undefined, APP_DEMO, APP_DEMO_SECRET, '拉取待投递事件');
    eq(pull1.appCode, APP_DEMO, '拉取返回应用编码');
    eq(pull1.callbackMode, 'PULL', 'APP-DEMO 为 PULL 模式');
    eq(Number(pull1.total), pull1.rows.length, 'total=行数');
    ok(pull1.rows.every((r) => r.status === 'PENDING'), '拉取结果全部 PENDING');
    const dbPending = Number(sqlOne(`SELECT COUNT(*) FROM wms_open_callback_task WHERE app_code='${APP_DEMO}' AND status='PENDING' AND deleted=0`));
    eq(pull1.total, dbPending, '拉取条数=库中待投递数');
    const shipped = pull1.rows.find((r) => r.event === 'SHIPPED' && r.extOrderNo === 'EXT-DEMO-0001');
    ok(shipped, `应拉到演示单的 SHIPPED 事件：${JSON.stringify(pull1.rows.map((r) => r.event))}`);
    eq(shipped.orderNo, OUT_NO, '事件 WMS 单号=演示单');
    eq(shipped.attempt, 0, '未投递任务 attempt=0');
    const payload = JSON.parse(shipped.payload);
    eq(payload.event, 'SHIPPED', '载荷 event=SHIPPED');
    eq(payload.status, 'SHIPPED', '载荷 status=SHIPPED');
    eq(payload.extOrderNo, 'EXT-DEMO-0001', '载荷外部单号');
    eq(payload.orderNo, OUT_NO, '载荷 WMS 单号');
    eq(payload.appCode, APP_DEMO, '载荷应用编码');
    ok(payload.trackingNo || payload.carrier, '载荷含承运/运单信息');

    const ack = await openApi('POST', `/open/api/v1/events/${shipped.id}/ack`, {}, APP_DEMO, APP_DEMO_SECRET, 'ACK 事件');
    eq(ack.id, shipped.id, 'ACK 返回同一任务 id');
    eq(ack.status, 'SUCCESS', 'ACK 后状态 SUCCESS');
    ok(ack.deliveredAt, 'ACK 返回 deliveredAt');
    const dbTask = sqlObjects(`SELECT status, delivered_at FROM wms_open_callback_task WHERE id=${shipped.id}`)[0];
    eq(dbTask.status, 'SUCCESS', '库中任务 SUCCESS');
    ok(dbTask.delivered_at && dbTask.delivered_at !== 'NULL', '库中 delivered_at 已写');
    await openRejected('POST', `/open/api/v1/events/${shipped.id}/ack`, {}, APP_DEMO, APP_DEMO_SECRET, '重复 ACK', '已确认');
    await openRejected('POST', `/open/api/v1/events/999999999/ack`, {}, APP_DEMO, APP_DEMO_SECRET, 'ACK 不存在事件', '已确认');
    const pull2 = await openApi('GET', '/open/api/v1/events?status=PENDING&limit=100', undefined, APP_DEMO, APP_DEMO_SECRET, 'ACK 后再拉取');
    ok(!pull2.rows.some((r) => r.id === shipped.id), 'ACK 后不再返回该事件');
    eq(pull2.total, pull1.total - 1, '待投递数减少 1');
    const pullSucc = await openApi('GET', '/open/api/v1/events?status=SUCCESS&limit=100', undefined, APP_DEMO, APP_DEMO_SECRET, '按 SUCCESS 状态拉取');
    ok(pullSucc.rows.some((r) => r.id === shipped.id), 'ACK 后可按 SUCCESS 状态查到');
  });

  await step('V3.3-F02 回传 PUSH：重复入队 0 行、不可达地址退避重试 5 次转 FAILED、人工重投、PULL 任务跳过', async () => {
    // 同一事件重复入队：唯一键挡重（内部签名端点，网关不路由）
    const enq = await raw('POST', `${OUTBOUND_DIRECT}/internal/open/callback/enqueue/1001/SHIPPED`, undefined, internalHeaders());
    eq(enq.status, 200, '内部入队端点 HTTP 200');
    eq(enq.json && enq.json.code, 200, '内部入队端点业务码 200');
    eq(enq.json.data.enqueued, 0, '同一事件重复入队 0 行');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_open_callback_task WHERE app_code='${APP_DEMO}' AND wms_doc_id=1001 AND event='SHIPPED'`), 1, '唯一键挡住重复任务');

    // PUSH 应用下单 → ALLOCATED 入队
    const ext5 = `E2E-OPEN-${RUN}-5`;
    const o5 = await openApi('POST', '/open/api/v1/outbound/orders',
      { extOrderNo: ext5, requestId: `e2e-open-${RUN}-5`, items: [{ skuCode: V33_SKU_CODE, qty: 3 }] },
      V33_PUSH_APP, V33_PUSH_SECRET, 'PUSH 应用下单');
    pushOrderId = o5.orderId;
    eq(o5.status, 'ALLOCATED', 'PUSH 应用下单分配成功');
    eq(o5.callback && o5.callback.status === 'PENDING', true, 'PUSH 应用下单即产生待投递任务');
    const t5 = sqlObjects(`SELECT id, status, attempt, next_retry_at, last_error FROM wms_open_callback_task WHERE app_code='${V33_PUSH_APP}' AND wms_doc_id=${o5.orderId} AND event='ALLOCATED'`)[0];
    ok(t5, 'ALLOCATED 回传任务已入队');
    eq(t5.status, 'PENDING', '新任务 PENDING');
    eq(t5.attempt, 0, '新任务 attempt=0');
    eq(t5.next_retry_at, 'NULL', '新任务未排期重试');

    // dispatch：PUSH 不可达 → 失败 + 退避；PULL 待投递任务 → SKIPPED
    const dres = await raw('POST', `${OUTBOUND_DIRECT}/internal/open/callback/dispatch?limit=100`, undefined, internalHeaders());
    eq(dres.status, 200, 'dispatch HTTP 200');
    eq(dres.json && dres.json.code, 200, 'dispatch 业务码 200');
    const dj = dres.json.data;
    eq(dj.scanned, dj.results.length, 'dispatch scanned=逐条结果数');
    const r5 = dj.results.find((x) => x.taskId === String(t5.id));
    ok(r5 && r5.result === 'FAILED', `PUSH 不可达应 FAILED：${JSON.stringify(r5)}`);
    ok(r5.detail && r5.detail.length > 0, '失败明细非空');
    eq(dj.failed >= 1 ? 1 : 0, 1, 'dispatch 汇总 failed ≥1');
    const r5db = sqlObjects(`SELECT status, attempt, next_retry_at, last_error, last_attempt_at FROM wms_open_callback_task WHERE id=${t5.id}`)[0];
    eq(r5db.status, 'PENDING', '未达上限仍 PENDING');
    eq(r5db.attempt, 1, '失败一次 attempt=1');
    ok(r5db.last_error && r5db.last_error !== 'NULL', `last_error 已写：${r5db.last_error}`);
    ok(r5db.last_attempt_at && r5db.last_attempt_at !== 'NULL', 'last_attempt_at 已写');
    ok(r5db.next_retry_at && r5db.next_retry_at !== 'NULL', 'next_retry_at 已排期');
    const waitSec = Number(sqlOne(`SELECT TIMESTAMPDIFF(SECOND, NOW(), next_retry_at) FROM wms_open_callback_task WHERE id=${t5.id}`));
    ok(waitSec > 0 && waitSec <= 120, `首次失败退避约 1 分钟，实际 ${waitSec}s`);
    const skippedRows = dj.results.filter((x) => x.result === 'SKIPPED');
    ok(skippedRows.length >= 1, `PULL 应用待投递任务应被跳过：${JSON.stringify(dj.results.filter((x) => x.result !== 'FAILED').slice(0, 2))}`);
    ok(dj.skipped >= 1, 'dispatch 汇总 skipped≥1');
    ok(skippedRows.every((x) => x.detail.includes('PULL')), '跳过原因写明 PULL 模式');
    const pullPending = Number(sqlOne(`SELECT COUNT(*) FROM wms_open_callback_task WHERE app_code='${V33_APP}' AND status='PENDING'`));
    eq(pullPending >= 1 ? 1 : 0, 1, 'PULL 任务跳过不动仍为 PENDING');
    eq(sqlOne(`SELECT COALESCE(MAX(attempt),0) FROM wms_open_callback_task WHERE app_code='${V33_APP}' AND status='PENDING'`), 0, 'PULL 任务不计 attempt');

    // 管理端点重投：attempt 归零、清空重试时间
    const rt = await api('POST', `/wms_open_app/callback/retry/${t5.id}`, {}, '回传任务重投');
    eq(rt.status, 'PENDING', '重投返回 PENDING');
    const t5c = sqlObjects(`SELECT status, attempt, next_retry_at FROM wms_open_callback_task WHERE id=${t5.id}`)[0];
    eq(t5c.attempt, 0, '重投后 attempt 归零');
    eq(t5c.next_retry_at, 'NULL', '重投后 next_retry_at 清空');

    // 连续失败到 max_attempt=5 → FAILED（每次先把 next_retry_at 拨回到期）
    for (let i = 1; i <= 5; i++) {
      sql(`UPDATE wms_open_callback_task SET next_retry_at = DATE_SUB(NOW(), INTERVAL 1 MINUTE) WHERE id=${t5.id}`);
      const dr = await raw('POST', `${OUTBOUND_DIRECT}/internal/open/callback/dispatch?limit=100`, undefined, internalHeaders());
      assert(dr.json && dr.json.code === 200, `第 ${i} 次 dispatch 失败：${dr.text.slice(0, 200)}`);
      eq(sqlOne(`SELECT attempt FROM wms_open_callback_task WHERE id=${t5.id}`), i, `第 ${i} 次失败后 attempt=${i}`);
    }
    const t5d = sqlObjects(`SELECT status, attempt, max_attempt, next_retry_at, last_error FROM wms_open_callback_task WHERE id=${t5.id}`)[0];
    eq(t5d.max_attempt, 5, '最大尝试次数 5');
    eq(t5d.attempt, 5, '最终 attempt=5');
    eq(t5d.status, 'FAILED', '达到 max_attempt 置 FAILED');
    eq(t5d.next_retry_at, 'NULL', 'FAILED 后不再排期');
    ok(t5d.last_error && t5d.last_error !== 'NULL', 'FAILED 保留最后错误');
    const rt2 = await api('POST', `/wms_open_app/callback/retry/${t5.id}`, {}, 'FAILED 任务重投');
    eq(rt2.status, 'PENDING', 'FAILED 重投回 PENDING');
    eq(sqlOne(`SELECT attempt FROM wms_open_callback_task WHERE id=${t5.id}`), 0, 'FAILED 重投 attempt 归零');

    // 分页与映射查询
    const cbPage = await api('POST', '/wms_open_app/callback/page', { pageNum: 1, pageSize: 50, appCode: V33_PUSH_APP }, '回传任务分页');
    ok(Number(cbPage.total) >= 1, 'PUSH 应用回传任务分页有数据');
    ok(cbPage.records.some((r) => String(r.id) === String(t5.id)), '回传任务分页含该任务');
    ok(cbPage.records.every((r) => r.appCode === V33_PUSH_APP), '回传任务分页按应用过滤');
    const cbFailedPage = await api('POST', '/wms_open_app/callback/page', { pageNum: 1, pageSize: 50, appCode: V33_PUSH_APP, status: 'FAILED' }, '按 FAILED 过滤回传任务');
    eq(Number(cbFailedPage.total), 0, '重投后无 FAILED 任务');
    const mapPage = await api('POST', '/wms_open_app/map/page', { pageNum: 1, pageSize: 50, appCode: V33_APP }, '映射分页');
    ok(Number(mapPage.total) >= 2, `映射分页 ≥2 条：${mapPage.total}`);
    ok(mapPage.records.every((r) => r.appCode === V33_APP), '映射分页按应用过滤');
    ok(mapPage.records.some((r) => r.extOrderNo === `E2E-OPEN-${RUN}-1`), '映射分页含 1 号外部单');
    eq(Number(mapPage.total), Number(sqlOne(`SELECT COUNT(*) FROM wms_open_order_map WHERE app_code='${V33_APP}' AND deleted=0`)), '映射分页 total=实算');
  });

  await step('V3.3-F03 打印机档案：分页/下拉过滤停用机/新增/默认机互斥与还原/修改', async () => {
    const pg = await api('POST', '/wms_printer/page', { pageNum: 1, pageSize: 50, warehouseId: V33_WH }, '打印机分页');
    ok(Number(pg.total) >= 3, `演示仓库应有 ≥3 台打印机：${pg.total}`);
    const codes = pg.records.map((r) => r.printerCode);
    ok(codes.includes('PRT-LABEL-01') && codes.includes('PRT-A4-01') && codes.includes('PRT-DOT-01'), '分页含 3 台演示打印机');
    ok(pg.records.every((r) => String(r.warehouseId) === String(V33_WH)), '分页按仓库过滤');
    const opts = await api('GET', `/wms_printer/options?warehouseId=${V33_WH}`, undefined, '打印机下拉');
    ok(opts.some((p) => p.printerCode === 'PRT-LABEL-01'), 'options 含默认标签机');
    ok(opts.some((p) => p.printerCode === 'PRT-A4-01'), 'options 含 A4 机');
    ok(!opts.some((p) => p.printerCode === 'PRT-DOT-01'), 'options 不含已停用针式机');
    ok(opts.every((p) => p.status === 1), 'options 全部为启用机');

    const add = await api('POST', '/wms_printer', { printerCode, printerName: 'E2E 测试网络打印机', warehouseId: V33_WH,
      printerType: 'A4', connectionType: 'NET', address: '10.0.0.9:9100', isDefault: 0, status: 1 }, '新增打印机');
    ok(add.id, '新增打印机返回 id');
    printerId = String(add.id);
    const pd = await api('GET', `/wms_printer/${printerId}`, undefined, '打印机详情');
    eq(pd.printerCode, printerCode, '详情编码一致');
    eq(pd.printerName, 'E2E 测试网络打印机', '详情名称一致');
    eq(pd.connectionType, 'NET', '详情连接方式 NET');
    eq(pd.printerType, 'A4', '详情类型 A4');
    eq(pd.status, 1, '详情启用');
    eq(pd.isDefault, 0, '新机默认非默认机');

    await api('POST', `/wms_printer/${printerId}/default`, {}, '设为默认机');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_printer WHERE warehouse_id=${V33_WH} AND is_default=1 AND deleted=0`), 1, '同仓默认机唯一');
    eq(sqlOne(`SELECT printer_code FROM wms_printer WHERE warehouse_id=${V33_WH} AND is_default=1 AND deleted=0`), printerCode, '默认机切到新机');
    eq(sqlOne(`SELECT is_default FROM wms_printer WHERE printer_code='PRT-LABEL-01'`), 0, '原默认机被取消默认');

    const labelPg = await api('POST', '/wms_printer/page', { pageNum: 1, pageSize: 50, keyword: 'PRT-LABEL-01' }, '按编码查询');
    eq(Number(labelPg.total), 1, '关键字按编码精确命中 1 台');
    await api('POST', `/wms_printer/${labelPg.records[0].id}/default`, {}, '还原默认标签机');
    eq(sqlOne(`SELECT is_default FROM wms_printer WHERE printer_code='PRT-LABEL-01'`), 1, '默认机已还原 PRT-LABEL-01');
    eq(sqlOne(`SELECT is_default FROM wms_printer WHERE printer_code='${printerCode}'`), 0, '新机恢复非默认');

    await api('PUT', '/wms_printer', { id: add.id, printerCode, printerName: 'E2E 测试网络打印机（改名）', warehouseId: V33_WH,
      printerType: 'A4', connectionType: 'NET', address: '10.0.0.9:9101', isDefault: 0, status: 1 }, '修改打印机');
    eq(sqlOne(`SELECT printer_name FROM wms_printer WHERE printer_code='${printerCode}'`), 'E2E 测试网络打印机（改名）', '打印机名称已更新');
    eq(sqlOne(`SELECT address FROM wms_printer WHERE printer_code='${printerCode}'`), '10.0.0.9:9101', '地址已更新');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_printer WHERE printer_code='${printerCode}' AND deleted=0`), 1, '修改不产生新行');
  });

  await step('V3.3-F03 打印任务：真实字段渲染/快照留痕/幂等回放/停用机与未知模板拒绝/已打印防重/失败/导出', async () => {
    const docId = 1001; // OB-DEMO-0001：已发运，字段最全
    const orderRow = sqlObjects(`SELECT order_no, carrier, tracking_no FROM wms_outbound_order WHERE id=${docId}`)[0];
    const totals = sqlObjects(`SELECT COUNT(*) AS c, COALESCE(SUM(order_qty),0) AS q FROM wms_outbound_order_item WHERE order_id=${docId} AND deleted=0`)[0];

    const rid1 = `e2e-print-${RUN}-1`;
    const r = await api('POST', '/wms_print_job/render', { docType: 'OUTBOUND', docId, templateCode: V33_TPL, printerCode, copies: 2, requestId: rid1 }, '渲染出库单');
    ok(String(r.jobNo).startsWith('PJ'), `任务号 PJ 前缀：${r.jobNo}`);
    eq(r.duplicated, false, '首次渲染 duplicated=false');
    eq(r.docType, 'OUTBOUND', '任务单据类型 OUTBOUND');
    eq(r.docNo, orderRow.order_no, '任务单据号=出库单号');
    eq(r.templateCode, V33_TPL, '任务模板编码');
    eq(r.printerCode, printerCode, '任务打印机');
    eq(r.copies, 2, '份数 2');
    eq(r.status, 'PENDING', '渲染后任务 PENDING');
    eq(r.widthMm, 100, '模板宽 100mm 透出');
    eq(r.heightMm, 60, '模板高 60mm 透出');
    ok(!r.html.includes('${'), `渲染后不应残留占位符：${r.html}`);
    const parts = r.html.replace(/^<div class="e2e">/, '').replace(/<\/div>\s*$/, '').split('|');
    eq(parts.length, 5, '模板 5 个占位符全部替换');
    eq(parts[0], orderRow.order_no, 'HTML 单号=出库单号');
    eq(parts[1], orderRow.carrier || '', 'HTML 承运商=单据承运商');
    eq(Number(parts[2]), Number(totals.q), 'HTML 合计数量=明细实算');
    eq(Number(parts[3]), Number(totals.c), 'HTML 行数=明细行数实算');
    eq(parts[4], orderRow.tracking_no || '', 'HTML 运单号=单据运单号');
    const jobId = r.id;
    const jobRow = sqlObjects(`SELECT status, rendered_html, copies, printer_code, doc_no FROM wms_print_job WHERE id=${jobId}`)[0];
    eq(jobRow.status, 'PENDING', '任务状态落库 PENDING');
    eq(jobRow.printer_code, printerCode, '任务打印机落库');
    eq(jobRow.doc_no, orderRow.order_no, '任务单据号落库');
    eq(jobRow.copies, 2, '任务份数落库');
    ok(String(jobRow.rendered_html).includes(orderRow.order_no), '渲染快照整段落库');

    const r2 = await api('POST', '/wms_print_job/render', { docType: 'OUTBOUND', docId, templateCode: V33_TPL, printerCode, copies: 5, requestId: rid1 }, '重复渲染');
    eq(r2.duplicated, true, '同 requestId 渲染回放');
    eq(r2.jobNo, r.jobNo, '回放同一任务号');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_print_job WHERE request_id='${rid1}'`), 1, '同 requestId 仅 1 条任务');
    eq(sqlOne(`SELECT copies FROM wms_print_job WHERE id=${jobId}`), 2, '回放不改份数');

    await apiRejected('POST', '/wms_print_job/render', { docType: 'OUTBOUND', docId, templateCode: 'NO-TPL-X', printerCode, requestId: `e2e-print-${RUN}-bad1` }, '未知模板渲染', '标签模板不存在');
    await apiRejected('POST', '/wms_print_job/render', { docType: 'OUTBOUND', docId, templateCode: V33_TPL, printerCode: 'PRT-DOT-01', requestId: `e2e-print-${RUN}-bad2` }, '停用打印机渲染', '打印机已停用');
    await apiRejected('POST', '/wms_print_job/render', { docType: 'OUTBOUND', docId: 999999, templateCode: V33_TPL, printerCode, requestId: `e2e-print-${RUN}-bad3` }, '单据不存在渲染', '出库单不存在');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_print_job WHERE request_id LIKE 'e2e-print-${RUN}-bad%'`), 0, '渲染失败不落任务');

    const pr = await api('POST', `/wms_print_job/${jobId}/printed`, {}, '标记已打印');
    eq(pr.status, 'PRINTED', '回写 PRINTED');
    const pj = sqlObjects(`SELECT status, printed_by, printed_at FROM wms_print_job WHERE id=${jobId}`)[0];
    eq(pj.status, 'PRINTED', '库中 PRINTED');
    eq(pj.printed_by, 'admin', '打印人=当前登录用户');
    ok(pj.printed_at && pj.printed_at !== 'NULL', '打印时间已写');
    await apiRejected('POST', `/wms_print_job/${jobId}/printed`, {}, '重复标记已打印', '已处理');
    await apiRejected('POST', `/wms_print_job/${jobId}/failed`, { reason: 'x' }, '已打印任务不能标失败', '已处理');

    const rid2 = `e2e-print-${RUN}-2`;
    const r3 = await api('POST', '/wms_print_job/render', { docType: 'OUTBOUND', docId, templateCode: V33_TPL, printerCode, requestId: rid2 }, '渲染第二条任务');
    eq(r3.copies, 1, '未传份数默认 1');
    eq(r3.duplicated, false, '第二条任务非回放');
    const fa = await api('POST', `/wms_print_job/${r3.id}/failed`, { reason: '缺纸' }, '标记打印失败');
    eq(fa.status, 'FAILED', '回写 FAILED');
    const fj = sqlObjects(`SELECT status, fail_reason FROM wms_print_job WHERE id=${r3.id}`)[0];
    eq(fj.status, 'FAILED', '库中 FAILED');
    eq(fj.fail_reason, '缺纸', '失败原因落库');
    await apiRejected('POST', `/wms_print_job/${r3.id}/printed`, {}, '失败任务不能再标已打印', '已处理');

    const page = await api('POST', '/wms_print_job/page', { pageNum: 1, pageSize: 20, printerCode }, '任务分页');
    eq(Number(page.total), 2, '该打印机下 2 条任务');
    ok(page.records.every((x) => x.printerCode === printerCode), '任务分页按打印机过滤');
    const pagePending = await api('POST', '/wms_print_job/page', { pageNum: 1, pageSize: 20, printerCode, status: 'PENDING' }, '按状态过滤任务');
    eq(Number(pagePending.total), 0, '两条任务均已终态，PENDING 为 0');
    const det = await api('GET', `/wms_print_job/${jobId}`, undefined, '任务详情');
    eq(String(det.id), String(jobId), '详情 id 一致');
    ok(String(det.renderedHtml).includes(orderRow.order_no), '详情带渲染快照');
    ok(String(det.renderedHtml).length > 20, '详情渲染 HTML 非空');

    const csv = await csvExport(`/wms_print_job/export?printerCode=${encodeURIComponent(printerCode)}`);
    eq(csv.status, 200, '打印任务导出 HTTP 200');
    ok(csv.buf[0] === 0xEF && csv.buf[1] === 0xBB && csv.buf[2] === 0xBF, '打印任务 CSV 带 BOM');
    ok(String(csv.headers.get('content-type')).includes('text/csv'), '导出 Content-Type text/csv');
    const lines = csv.text.split('\r\n').filter((l) => l.length);
    eq(lines.length, 3, 'CSV 行数=表头+2 条任务');
    ok(lines[0].includes('任务号') && lines[0].includes('状态'), 'CSV 表头含任务号/状态');
    ok(csv.text.includes(r.jobNo) && csv.text.includes(r3.jobNo), 'CSV 含两条任务号');
    ok(csv.text.includes('PRINTED') && csv.text.includes('FAILED'), 'CSV 含两种状态');
  });

  await step('V3.3-F04 导入模板与试运行：xlsx 模板可下载、试运行逐行结论且不落库', async () => {
    const tres = await fetch(`${GATEWAY}/wms_master_import/template?masterType=LOCATION`, { headers: { Authorization: `Bearer ${TOKEN}` } });
    const tbuf = Buffer.from(await tres.arrayBuffer());
    eq(tres.status, 200, '模板下载 HTTP 200');
    ok(String(tres.headers.get('content-type')).includes('spreadsheetml'), '模板 Content-Type 为 xlsx');
    ok(String(tres.headers.get('content-disposition')).includes('attachment'), '模板以附件下发');
    ok(tbuf[0] === 0x50 && tbuf[1] === 0x4B, '模板为 zip 容器（PK）');
    ok(tbuf.length > 1000, `模板体积 >1KB：${tbuf.length}`);
    ok(tbuf.includes(Buffer.from('xl/worksheets/sheet1.xml')), '模板含工作表部件');
    ok(tbuf.includes(Buffer.from('[Content_Types].xml')), '模板含 [Content_Types].xml');
    const tBad = await raw('GET', `${GATEWAY}/wms_master_import/template?masterType=NOPE`, undefined, HEADERS);
    ok(tBad.json && tBad.json.code !== 200 && String(tBad.json.msg).includes('不支持的主数据类型'), `未知类型模板应拒绝：${tBad.text.slice(0, 120)}`);

    const headers = ['SKU编码', '商品名称', '条码', '规格', '单位', '重量', '体积', '保质期(天)', '是否批次', '是否序列号', '状态'];
    const s1 = `${IMP}-SKU1`;
    const s2 = `${IMP}-SKU2`;
    const s3 = `${IMP}-SKU3`;
    const s4 = `${IMP}-SKU4`;
    const s5 = `${IMP}-SKU5`;
    const rows = [
      headers,
      [s1, '导入测试商品1', '6900000001111', '规格A', '件', '1.5', '0.01', '365', '1', '0', '1'],
      [s2, '导入测试商品2', '', '规格B', '个', '2', '0.02', '180', '0', '0', '1'],
      [V33_SKU_CODE, 'E2E 开放接口专用SKU', '6900000000000', 'E2E', '件', '0.5', '0.001', '0', '0', '0', '1'],
      [s3, '', '6900000003333', '', '件', '', '', '', '', '', '1'],
      [s4, '导入测试商品4', '', '', '件', 'abc', '', '', '', '', '1'],
      [s1, '文件内重复行', '', '', '件', '', '', '', '', '', '1'],
      [s5, '导入测试商品5', '', '', '件', '1', '', '', '2', '', '1'],
    ];
    const file1 = buildXlsx(rows);
    const batchBefore = Number(sqlOne('SELECT COUNT(*) FROM wms_import_batch'));
    const pv = await uploadApi('/wms_master_import/preview', 'SKU', file1, `${IMP}-sku.xlsx`, '试运行 SKU');
    eq(pv.preview, true, '试运行标记 preview=true');
    eq(pv.totalRows, 7, '试运行总行数 7');
    eq(pv.inserted, 2, '试运行预计新增 2');
    eq(pv.updated, 1, '试运行预计更新 1');
    eq(pv.failed, 4, '试运行预计失败 4');
    eq(pv.skipped, 0, '试运行跳过 0');
    eq(pv.rows.length, 7, '逐行结果 7 条');
    const byNo = (n) => pv.rows.find((x) => Number(x.rowNo) === n);
    eq(byNo(2).action, 'CREATED', '第 2 行（新 SKU1）CREATED');
    eq(byNo(3).action, 'CREATED', '第 3 行（新 SKU2）CREATED');
    eq(byNo(4).action, 'UPDATED', '第 4 行（已存在 SKU）UPDATED');
    eq(byNo(5).action, 'FAILED', '第 5 行（缺商品名称）FAILED');
    ok(String(byNo(5).message).includes('商品名称'), `缺名称文案带字段名：${byNo(5).message}`);
    eq(byNo(6).action, 'FAILED', '第 6 行（重量非数字）FAILED');
    ok(String(byNo(6).message).includes('重量'), `重量文案带字段名：${byNo(6).message}`);
    eq(byNo(7).action, 'FAILED', '第 7 行（文件内重复编码）FAILED');
    ok(String(byNo(7).message).includes('重复') && String(byNo(7).message).includes('SKU编码'), `重复文案：${byNo(7).message}`);
    eq(byNo(8).action, 'FAILED', '第 8 行（是否批次非法）FAILED');
    ok(String(byNo(8).message).includes('是否批次'), `布尔列文案带字段名：${byNo(8).message}`);
    eq(byNo(2).rowKey, s1, '行结果带业务键');
    // 试运行不落库
    eq(sqlOne('SELECT COUNT(*) FROM wms_import_batch'), batchBefore, '试运行不产生批次记录');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_sku WHERE sku_code IN ('${s1}','${s2}')`), 0, '试运行不写 SKU');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_import_row_result WHERE row_key IN ('${s1}','${s2}')`), 0, '试运行不写行结果');
  });

  await step('V3.3-F04 提交导入：逐行 upsert、批次汇总与库一致、同文件回放、更新改值', async () => {
    const headers = ['SKU编码', '商品名称', '条码', '规格', '单位', '重量', '体积', '保质期(天)', '是否批次', '是否序列号', '状态'];
    const s1 = `${IMP}-SKU1`;
    const s2 = `${IMP}-SKU2`;
    const s3 = `${IMP}-SKU3`;
    const s4 = `${IMP}-SKU4`;
    const s5 = `${IMP}-SKU5`;
    const rows = [
      headers,
      [s1, '导入测试商品1', '6900000001111', '规格A', '件', '1.5', '0.01', '365', '1', '0', '1'],
      [s2, '导入测试商品2', '', '规格B', '个', '2', '0.02', '180', '0', '0', '1'],
      [V33_SKU_CODE, 'E2E 开放接口专用SKU', '6900000000000', 'E2E', '件', '0.5', '0.001', '0', '0', '0', '1'],
      [s3, '', '6900000003333', '', '件', '', '', '', '', '', '1'],
      [s4, '导入测试商品4', '', '', '件', 'abc', '', '', '', '', '1'],
      [s1, '文件内重复行', '', '', '件', '', '', '', '', '', '1'],
      [s5, '导入测试商品5', '', '', '件', '1', '', '', '2', '', '1'],
    ];
    const file1 = buildXlsx(rows);
    const cm = await uploadApi('/wms_master_import/commit', 'SKU', file1, `${IMP}-sku.xlsx`, '提交 SKU 导入');
    ok(String(cm.batchNo).startsWith('IMP'), `批次号 IMP 前缀：${cm.batchNo}`);
    eq(cm.duplicated, false, '首次提交 duplicated=false');
    eq(cm.totalRows, 7, '批次总行数 7');
    eq(cm.inserted, 2, '批次新增 2');
    eq(cm.updated, 1, '批次更新 1');
    eq(cm.failed, 4, '批次失败 4');
    eq(cm.skipped, 0, '批次跳过 0');
    eq(cm.status, 'PARTIAL', '有失败但有成功 → 批次 PARTIAL');
    eq(cm.rows.length, 7, '提交返回逐行结果 7 条');
    eq(cm.rows.find((x) => Number(x.rowNo) === 2).action, 'CREATED', '提交第 2 行 CREATED');
    eq(cm.rows.find((x) => Number(x.rowNo) === 5).action, 'FAILED', '提交第 5 行 FAILED');
    eq(cm.rows.find((x) => Number(x.rowNo) === 7).action, 'FAILED', '提交第 7 行（重复）FAILED');

    const batch = sqlObjects(`SELECT id, batch_no, master_type, file_name, file_md5, total_rows, inserted_rows, updated_rows, skipped_rows, failed_rows, status, operator FROM wms_import_batch WHERE batch_no='${cm.batchNo}'`)[0];
    eq(batch.master_type, 'SKU', '批次主数据类型 SKU');
    eq(batch.file_name, `${IMP}-sku.xlsx`, '批次记录文件名');
    eq(batch.total_rows, 7, '批次表总行数 7');
    eq(batch.inserted_rows, 2, '批次表新增 2');
    eq(batch.updated_rows, 1, '批次表更新 1');
    eq(batch.failed_rows, 4, '批次表失败 4');
    eq(batch.status, 'PARTIAL', '批次表状态 PARTIAL');
    eq(String(batch.file_md5).length, 32, '批次记录文件 MD5');
    eq(batch.operator, 'admin', '批次记录操作人');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_import_row_result WHERE batch_id=${batch.id}`), 7, '行结果表 7 条');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_sku WHERE sku_code IN ('${s1}','${s2}') AND deleted=0`), 2, '新 SKU 落库 2 条');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_sku WHERE sku_code='${s3}'`), 0, '失败行不落库（缺名称）');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_sku WHERE sku_code='${s4}'`), 0, '失败行不落库（重量非法）');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_sku WHERE sku_code='${s5}'`), 0, '失败行不落库（布尔列非法）');
    const sku1 = sqlObjects(`SELECT sku_name, unit, weight, shelf_life, is_batch, status FROM wms_sku WHERE sku_code='${s1}'`)[0];
    eq(sku1.sku_name, '导入测试商品1', 'SKU1 名称落库');
    eq(sku1.unit, '件', 'SKU1 单位落库');
    eq(Number(sku1.weight), 1.5, 'SKU1 重量落库');
    eq(Number(sku1.shelf_life), 365, 'SKU1 保质期落库');
    eq(Number(sku1.is_batch), 1, 'SKU1 批次标记落库');
    eq(Number(sku1.status), 1, 'SKU1 状态落库');

    // 同文件重复提交 → 回放首次批次
    const cm2 = await uploadApi('/wms_master_import/commit', 'SKU', file1, `${IMP}-sku.xlsx`, '重复提交 SKU 导入');
    eq(cm2.duplicated, true, '同文件重复提交 duplicated=true');
    eq(cm2.batchNo, cm.batchNo, '回放首次批次号');
    eq(cm2.inserted, 2, '回放汇总与首次一致（新增）');
    eq(cm2.updated, 1, '回放汇总与首次一致（更新）');
    eq(cm2.failed, 4, '回放汇总与首次一致（失败）');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_import_batch WHERE file_md5='${batch.file_md5}' AND master_type='SKU'`), 1, '同文件只留 1 个批次');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_import_row_result WHERE batch_no='${cm.batchNo}'`), 7, '回放不重复写行结果');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_sku WHERE sku_code='${s1}'`), 1, '回放不重复写主数据');

    // 第二批（不同 md5）：已存在编码走 UPDATED 并把值改掉
    const file2 = buildXlsx([headers, [s1, '导入测试商品1（改名）', '6900000001111', '规格A2', '箱', '3', '0.03', '900', '1', '0', '0']]);
    const cm3 = await uploadApi('/wms_master_import/commit', 'SKU', file2, `${IMP}-sku-update.xlsx`, '提交 SKU 更新');
    eq(cm3.duplicated, false, '不同文件不是回放');
    ok(cm3.batchNo !== cm.batchNo, '新文件生成新批次号');
    eq(cm3.status, 'SUCCESS', '全部成功 → 批次 SUCCESS');
    eq(cm3.inserted, 0, '无新增');
    eq(cm3.updated, 1, '已存在编码走更新 1');
    eq(cm3.failed, 0, '无失败');
    eq(cm3.rows[0].action, 'UPDATED', '行结果为 UPDATED');
    const sku1b = sqlObjects(`SELECT sku_name, unit, weight, status FROM wms_sku WHERE sku_code='${s1}'`)[0];
    eq(sku1b.sku_name, '导入测试商品1（改名）', '更新后名称已改');
    eq(sku1b.unit, '箱', '更新后单位已改');
    eq(Number(sku1b.weight), 3, '更新后重量已改');
    eq(Number(sku1b.status), 0, '更新后状态已改 0');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_sku WHERE sku_code='${s1}'`), 1, '更新不新增重复 SKU');

    // 批次明细与分页
    const det = await api('GET', `/wms_master_import/${cm.batchNo}`, undefined, '批次明细');
    eq(det.batch.batchNo, cm.batchNo, '明细返回批次号一致');
    eq(det.rows.length, 7, '明细返回 7 条行结果');
    eq(det.rows.find((x) => Number(x.rowNo) === 7).action, 'FAILED', '明细行结果为 FAILED');
    const pg = await api('POST', '/wms_master_import/page', { pageNum: 1, pageSize: 20, masterType: 'SKU' }, '批次分页');
    ok(Number(pg.total) >= 2, `SKU 批次分页 ≥2：${pg.total}`);
    ok(pg.records.some((x) => x.batchNo === cm.batchNo), '分页含本批次');
    ok(pg.records.every((x) => x.masterType === 'SKU'), '分页按类型过滤');
    const pgAll = await api('POST', '/wms_master_import/page', { pageNum: 1, pageSize: 5 }, '批次分页（全部）');
    const allBatchCount = Number(sqlOne('SELECT COUNT(*) FROM wms_import_batch'));
    ok(allBatchCount >= 2, `全部批次 ≥2：${allBatchCount}`);
    eq(Number(pgAll.total), allBatchCount, '全部批次分页 total=实算');
    ok(pgAll.records.length <= 5, '分页大小生效');
  });

  await step('V3.3-F04 多类型导入：WAREHOUSE/ZONE/LOCATION/OWNER 幂等与引用校验', async () => {
    const whCode = `${IMP}-WH1`;
    const zoneCode = `${IMP}-ZONE1`;
    const loc1 = `${IMP}-LOC1`;
    const locNoCap = `${IMP}-LOC-NOCAP`;
    const ownerCode = `${IMP}-OWN1`;

    // WAREHOUSE
    const whHead = ['仓库编码', '仓库名称', '地址', '联系人', '联系电话', '状态'];
    const whCm = await uploadApi('/wms_master_import/commit', 'WAREHOUSE',
      buildXlsx([whHead, [whCode, '导入测试仓', '测试地址 1 号', '张三', '13800000000', '1']]), `${IMP}-wh.xlsx`, '提交仓库导入');
    eq(whCm.status, 'SUCCESS', '仓库导入 SUCCESS');
    eq(whCm.inserted, 1, '仓库新增 1');
    const whRow = sqlObjects(`SELECT id, warehouse_name, contact_person, contact_phone, status FROM wms_warehouse WHERE warehouse_code='${whCode}'`)[0];
    ok(whRow, '仓库已落库');
    eq(whRow.warehouse_name, '导入测试仓', '仓库名称落库');
    eq(whRow.contact_person, '张三', '仓库联系人落库');
    eq(Number(whRow.status), 1, '仓库状态落库');
    // 同编码再导（改名称）→ UPDATED
    const whCm2 = await uploadApi('/wms_master_import/commit', 'WAREHOUSE',
      buildXlsx([whHead, [whCode, '导入测试仓（改名）', '测试地址 2 号', '李四', '13800000001', '0']]), `${IMP}-wh-update.xlsx`, '提交仓库更新');
    eq(whCm2.updated, 1, '仓库已存在走更新');
    eq(whCm2.inserted, 0, '仓库更新不新增');
    eq(sqlOne(`SELECT warehouse_name FROM wms_warehouse WHERE warehouse_code='${whCode}'`), '导入测试仓（改名）', '仓库名称已更新');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_warehouse WHERE warehouse_code='${whCode}'`), 1, '仓库更新不产生重复行');

    // ZONE（引用刚导入的仓库）
    const zoneCm = await uploadApi('/wms_master_import/commit', 'ZONE',
      buildXlsx([['仓库编码', '库区编码', '库区名称', '库区类型', '状态'], [whCode, zoneCode, '导入测试库区', 'STORAGE', '1']]), `${IMP}-zone.xlsx`, '提交库区导入');
    eq(zoneCm.status, 'SUCCESS', '库区导入 SUCCESS');
    eq(zoneCm.inserted, 1, '库区新增 1');
    eq(sqlOne(`SELECT warehouse_id FROM wms_zone WHERE zone_code='${zoneCode}'`), whRow.id, '库区挂到导入的仓库下');
    eq(sqlOne(`SELECT zone_type FROM wms_zone WHERE zone_code='${zoneCode}'`), 'STORAGE', '库区类型落库');

    // LOCATION：正常 2 行（1 行有容量、1 行容量 0）+ 引用不存在 + 文件内重复
    const locHead = ['仓库编码', '库区编码', '库位编码', '库位类型', '排', '列', '层', '最大容量', '是否混放', '状态'];
    const locCm = await uploadApi('/wms_master_import/commit', 'LOCATION',
      buildXlsx([locHead,
        ['WH-DEMO', 'Z-STO', loc1, 'STORAGE', '1', '2', '3', '50', '1', '1'],
        ['WH-DEMO', 'Z-STO', locNoCap, 'STORAGE', '', '', '', '0', '1', '1'],
        ['WH-DEMO', 'Z-NOEXIST-XX', `${IMP}-LOC2`, 'STORAGE', '', '', '', '10', '1', '1'],
        ['WH-DEMO', 'Z-STO', loc1, 'STORAGE', '9', '9', '9', '99', '1', '1'],
      ]), `${IMP}-loc.xlsx`, '提交库位导入');
    eq(locCm.inserted, 2, '库位新增 2');
    eq(locCm.failed, 2, '库位失败 2');
    eq(locCm.status, 'PARTIAL', '库位批次 PARTIAL');
    const locRow = sqlObjects(`SELECT zone_id, max_capacity, row_no, col_no, layer_no, is_mixed, status FROM wms_location WHERE location_code='${loc1}'`)[0];
    eq(locRow.zone_id, '1002', '库位挂到 Z-STO 库区');
    eq(Number(locRow.max_capacity), 50, '库位最大容量 50');
    eq(Number(locRow.row_no), 1, '库位排 1');
    eq(Number(locRow.col_no), 2, '库位列 2');
    eq(Number(locRow.layer_no), 3, '库位层 3');
    eq(Number(locRow.is_mixed), 1, '是否混放落库');
    eq(Number(locRow.status), 1, '库位状态落库');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_location WHERE location_code='${IMP}-LOC2'`), 0, '引用不存在库区不落库');
    const locRowsRes = locCm.rows;
    eq(locRowsRes.find((x) => Number(x.rowNo) === 4).action, 'FAILED', '缺库区那行 FAILED');
    ok(String(locRowsRes.find((x) => Number(x.rowNo) === 4).message).includes('库区编码不存在'), '缺库区文案');
    eq(locRowsRes.find((x) => Number(x.rowNo) === 5).action, 'FAILED', '文件内重复库位 FAILED');
    ok(String(locRowsRes.find((x) => Number(x.rowNo) === 5).message).includes('重复'), '重复库位文案');
    eq(sqlOne(`SELECT max_capacity FROM wms_location WHERE location_code='${loc1}'`), 50, '重复行不覆盖首次写入的容量');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_location WHERE location_code='${locNoCap}' AND max_capacity=0`), 1, '容量 0 库位落库（供 F-05 口径验证）');

    // OWNER
    const ownCm = await uploadApi('/wms_master_import/commit', 'OWNER',
      buildXlsx([['货主编码', '货主名称', '联系人', '联系电话', '状态'], [ownerCode, '导入测试货主', '王五', '13900000000', '1']]), `${IMP}-owner.xlsx`, '提交货主导入');
    eq(ownCm.status, 'SUCCESS', '货主导入 SUCCESS');
    eq(ownCm.inserted, 1, '货主新增 1');
    eq(sqlOne(`SELECT owner_name FROM wms_owner WHERE owner_code='${ownerCode}'`), '导入测试货主', '货主名称落库');
    eq(sqlOne(`SELECT contact FROM wms_owner WHERE owner_code='${ownerCode}'`), '王五', '货主联系人落库');

    // 异常整单拒绝：表头不匹配 / 非 Excel 文件 / 超 2000 行
    await uploadRejected('/wms_master_import/commit', 'SKU', buildXlsx([['SKU编码', '名称'], ['X1', 'x']]), `${IMP}-bad-head.xlsx`, '表头不匹配', '表头不匹配');
    await uploadRejected('/wms_master_import/preview', 'SKU', buildXlsx([['SKU编码', '名称'], ['X1', 'x']]), `${IMP}-bad-head2.xlsx`, '试运行表头不匹配', '表头不匹配');
    const batchCount = Number(sqlOne('SELECT COUNT(*) FROM wms_import_batch'));
    await uploadRejected('/wms_master_import/commit', 'SKU', Buffer.from('this is not an excel file'), `${IMP}-bad-type.xlsx`, '文件类型错误', 'Excel 解析失败');
    eq(sqlOne('SELECT COUNT(*) FROM wms_import_batch'), batchCount, '整单拒绝不产生批次记录');
    const big = [['SKU编码', '商品名称', '条码', '规格', '单位', '重量', '体积', '保质期(天)', '是否批次', '是否序列号', '状态']];
    for (let i = 0; i < 2001; i++) big.push([`${IMP}-BULK-${i}`, `批量商品${i}`]);
    await uploadRejected('/wms_master_import/preview', 'SKU', buildXlsx(big), `${IMP}-bulk.xlsx`, '超 2000 行', '2000');
    eq(sqlOne('SELECT COUNT(*) FROM wms_import_batch'), batchCount, '超限拒绝不产生批次记录');
    eq(sqlOne(`SELECT COUNT(*) FROM wms_sku WHERE sku_code LIKE '${IMP}-BULK-%'`), 0, '超限文件不落任何 SKU');
  });

  await step('V3.3-F05 库位利用率补齐：NO_CAPACITY 单列、平均口径只算有容量库位、库区维度端点与导出', async () => {
    const loc = await api('GET', `/wms_inventory/reports/location-utilization?warehouseId=${V33_WH}`, undefined, '库位利用率');
    eq(Number(loc.total), loc.rows.length, 'total=明细行数');
    eq(Number(loc.total), Number(sqlOne(`SELECT COUNT(*) FROM wms_location WHERE warehouse_id=${V33_WH} AND deleted=0`)), '库位数=wms_location 实算');
    ok(loc.caliber && loc.caliber.includes('NO_CAPACITY'), '口径说明含 NO_CAPACITY');
    ok(loc.updatedAt, '带 updatedAt');
    const s = loc.summary;
    ok('avgUtilizationRate' in s && 'locationCount' in s && 'usedCount' in s && 'fullCount' in s && 'idleCount' in s && 'totalOnHand' in s, 'V3.2 既有 summary 字段全部保留');
    ok('noCapacityCount' in s, 'summary 新增 noCapacityCount');
    const dbNoCap = Number(sqlOne(`SELECT COUNT(*) FROM wms_location WHERE warehouse_id=${V33_WH} AND deleted=0 AND (max_capacity IS NULL OR max_capacity<=0)`));
    eq(Number(s.noCapacityCount), dbNoCap, 'noCapacityCount=容量未配置库位数实算');
    ok(dbNoCap >= 1, `夹具应造出容量未配置库位：${dbNoCap}`);
    eq(Number(loc.noCapacityCount), dbNoCap, '顶层 noCapacityCount 与 summary 一致');
    const noCapRow = loc.rows.find((r) => Number(r.maxCapacity) <= 0);
    ok(noCapRow && noCapRow.status === 'NO_CAPACITY', `容量未配置行 status=NO_CAPACITY：${JSON.stringify(noCapRow)}`);
    eq(noCapRow.utilizationRate, 0, '容量未配置行利用率 0');
    ok(loc.rows.every((r) => Number(r.maxCapacity) <= 0 ? r.status === 'NO_CAPACITY' : r.status !== 'NO_CAPACITY'), 'NO_CAPACITY 只用于容量未配置行');
    ok(loc.rows.every((r) => ['NO_CAPACITY', 'IDLE', 'NORMAL', 'FULL'].includes(r.status)), 'status 取值仍在既有枚举 + NO_CAPACITY 内');
    const locA = loc.rows.find((r) => r.locationCode === 'A-01-01');
    ok(locA && Number(locA.onHand) > 0 && Number(locA.utilizationRate) > 0, 'A-01-01 仍在库且利用率>0');
    const locImp = loc.rows.find((r) => r.locationCode === `${IMP}-LOC1`);
    ok(locImp && Number(locImp.maxCapacity) === 50 && locImp.status === 'IDLE', '导入的 50 容量库位进入报表（空库 IDLE）');

    // 平均利用率口径：只统计 max_capacity>0
    const capRows = loc.rows.filter((r) => Number(r.maxCapacity) > 0);
    const sumRate = capRows.reduce((a, r) => a + Number(r.utilizationRate), 0);
    const expAvg = capRows.length ? sumRate / capRows.length : 0;
    ok(Math.abs(Number(s.avgUtilizationRate) - expAvg) < 0.001, `平均利用率只算有容量库位：期望 ${expAvg.toFixed(4)}，实际 ${s.avgUtilizationRate}`);
    const oldAvg = loc.rows.length ? loc.rows.reduce((a, r) => a + Number(r.utilizationRate), 0) / loc.rows.length : 0;
    ok(capRows.length < loc.rows.length, '存在容量未配置库位（新旧口径分母不同）');
    ok(Math.abs(Number(s.avgUtilizationRate) - oldAvg) > 0.00001, 'D-01 口径修正已生效（新口径 ≠ 含无容量库位的旧口径）');
    eq(Number(s.totalOnHand), Number(sqlOne(`SELECT COALESCE(SUM(qty_on_hand),0) FROM wms_inventory WHERE warehouse_id=${V33_WH} AND deleted=0`)), '总在库量=库存表实算');

    // zoneSummary
    ok(Array.isArray(loc.zoneSummary) && loc.zoneSummary.length >= 2, 'zoneSummary 为数组且 ≥2 个库区');
    const zs = loc.zoneSummary.find((z) => z.zoneCode === 'Z-STO');
    ok(zs, 'zoneSummary 含 Z-STO');
    eq(Number(zs.locationCount), Number(sqlOne(`SELECT COUNT(*) FROM wms_location WHERE zone_id=1002 AND deleted=0`)), 'Z-STO 库位数=实算');
    eq(Number(zs.capacitySum), Number(sqlOne(`SELECT COALESCE(SUM(max_capacity),0) FROM wms_location WHERE zone_id=1002 AND deleted=0 AND max_capacity>0`)), 'Z-STO 容量合计=有容量库位合计');
    eq(Number(zs.noCapacityCount), Number(sqlOne(`SELECT COUNT(*) FROM wms_location WHERE zone_id=1002 AND deleted=0 AND (max_capacity IS NULL OR max_capacity<=0)`)), 'Z-STO 容量未配置数=实算');
    ok(Number(zs.capacitySum) > 0 && Math.abs(Number(zs.utilizationRate) - Number(zs.onHandSum) / Number(zs.capacitySum)) < 0.001, 'Z-STO 利用率=库区在库/库区容量');
    eq(Number(zs.onHandSum), Number(sqlOne(`SELECT COALESCE(SUM(i.qty_on_hand),0) FROM wms_location l JOIN wms_inventory i ON i.location_id=l.id AND i.deleted=0 WHERE l.zone_id=1002 AND l.deleted=0`)), 'Z-STO 在库合计=实算');
    eq(loc.zoneSummary.reduce((a, z) => a + Number(z.locationCount), 0), Number(loc.total), '各库区库位数合计=总库位数');
    eq(loc.zoneSummary.reduce((a, z) => a + Number(z.idleCount) + Number(z.usedCount), 0), Number(loc.total), '各库区空闲+使用=总库位数');

    // 库区维度端点
    const zres = await api('GET', `/wms_inventory/reports/location-utilization/zone?warehouseId=${V33_WH}`, undefined, '库区利用率端点');
    eq(Number(zres.total), loc.zoneSummary.length, '库区端点数=zoneSummary 数');
    ok(Array.isArray(zres.rows) && zres.rows.length === zres.zoneSummary.length, 'rows 与 zoneSummary 同口径');
    const zs2 = zres.zoneSummary.find((z) => z.zoneCode === 'Z-STO');
    ok(zs2 && Number(zs2.capacitySum) === Number(zs.capacitySum) && Number(zs2.onHandSum) === Number(zs.onHandSum), '库区端点与库位报表 zoneSummary 数值一致');
    ok(zres.summary && 'zoneCount' in zres.summary && 'noCapacityCount' in zres.summary, '库区端点 summary 含 zoneCount/noCapacityCount');
    eq(Number(zres.summary.zoneCount), zres.zoneSummary.length, 'zoneCount=库区数');
    eq(Number(zres.summary.noCapacityCount), dbNoCap, '库区汇总 noCapacityCount 与库位汇总一致');
    eq(Number(zres.summary.capacitySum), loc.zoneSummary.reduce((a, z) => a + Number(z.capacitySum), 0), '汇总容量=各库区容量合计');
    eq(Number(zres.summary.onHandSum), loc.zoneSummary.reduce((a, z) => a + Number(z.onHandSum), 0), '汇总在库=各库区在库合计');
    ok(Number(zres.summary.capacitySum) > 0 && Math.abs(Number(zres.summary.avgUtilizationRate) - Number(zres.summary.onHandSum) / Number(zres.summary.capacitySum)) < 0.001, '总平均利用率=总在库/总容量');
    eq(Number(zres.summary.avgLocationUtilizationRate), Number(s.avgUtilizationRate), '库区端点同时透出库位平均利用率（与库位报表一致）');
    ok(zres.caliber && zres.caliber.includes('库区'), '库区口径说明存在');

    // 导出：dimension=zone
    const zc = await csvExport(`/wms_inventory/reports/location-utilization/export?warehouseId=${V33_WH}&dimension=zone`);
    eq(zc.status, 200, '库区维度导出 HTTP 200');
    ok(zc.buf[0] === 0xEF && zc.buf[1] === 0xBB && zc.buf[2] === 0xBF, '库区导出带 UTF-8 BOM');
    ok(String(zc.headers.get('content-type')).includes('text/csv'), '库区导出 Content-Type text/csv');
    const zl = zc.text.split('\r\n').filter((l) => l.length);
    eq(zl.length, zres.zoneSummary.length + 1, '库区 CSV 行数=库区数+1');
    ok(zl[0].includes('库区编码') && zl[0].includes('容量未配置数') && zl[0].includes('利用率'), '库区 CSV 表头含库区编码/容量未配置数/利用率');
    ok(zc.text.includes('Z-STO') && zc.text.includes('Z-RCV'), '库区 CSV 含 Z-STO 与 Z-RCV');
    eq(zc.headers.get('x-export-truncated'), 'false', '库区导出未超限截断标记 false');
    eq(zc.headers.get('x-export-total'), String(zres.zoneSummary.length), '库区导出总数头=库区数');
  });

  await step('V3.3 鉴权边界：V3.3 管理端点无权限用户 403，开放接口不认登录态令牌', async () => {
    const npHeaders = { 'Content-Type': 'application/json', Authorization: `Bearer ${V32_NOPERM_TOKEN}` };
    for (const [method, path, body, label] of [
      ['POST', '/wms_open_app/page', { pageNum: 1 }, '开放应用分页'],
      ['POST', '/wms_printer/page', { pageNum: 1 }, '打印机分页'],
      ['POST', '/wms_print_job/page', { pageNum: 1 }, '打印任务分页'],
      ['POST', '/wms_master_import/page', { pageNum: 1 }, '导入批次分页'],
      ['GET', `/wms_inventory/reports/location-utilization/zone?warehouseId=${V33_WH}`, undefined, '库区利用率'],
    ]) {
      const r = await raw(method, `${GATEWAY}${path}`, body, npHeaders);
      assert(r.status === 403 || (r.json && r.json.code === 403),
        `无权限用户访问${label}应 403，实际 HTTP ${r.status}：${r.text.slice(0, 120)}`);
    }
    // 开放接口只认应用签名：带管理员 Bearer 但无签名头照样 40001
    const bearerOnly = await raw('GET', `${GATEWAY}/open/api/v1/events`, undefined,
      { 'Content-Type': 'application/json', Authorization: `Bearer ${TOKEN}` });
    eq(bearerOnly.status, 200, '开放接口带 Bearer 仍 HTTP 200');
    ok(bearerOnly.json && bearerOnly.json.code !== 200 && String(bearerOnly.json.msg).includes('缺少开放接口签名头'),
      `开放接口不认登录态：${bearerOnly.text.slice(0, 120)}`);
    // 网关不路由 /internal/open/**（404），dispatch 只能内网调
    const gp = await raw('POST', `${GATEWAY}/internal/open/callback/dispatch`, {}, HEADERS);
    eq(gp.status, 404, '网关不路由 /internal/open/**');
  });

  if (REPORT_FILE) {
    writeFileSync(REPORT_FILE, JSON.stringify({
      run: RUN,
      generatedAt: new Date().toISOString(),
      checks,
      failures,
      passed: failures === 0,
      concurrent,
    }, null, 2), 'utf8');
    console.log(`验收报告已写入 ${REPORT_FILE}`);
  }

  console.log(`\n结果：${checks - failures}/${checks} 断言通过`);
  if (failures) throw new Error(`${failures} 条断言失败`);
}

try {
  await main();
} catch (e) {
  console.error(`\nE2E FAILED: ${e.message}`);
  process.exitCode = 1;
} finally {
  if (!KEEP) {
    try { reset(false); console.log('现场已恢复（seed 数据 + 清除 e2e 写入）'); }
    catch (e) { console.error(`恢复现场失败：${e.message}`); }
  } else {
    console.log('--keep：保留本次结果，下次运行会自动重置');
  }
}
