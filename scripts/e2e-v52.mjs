#!/usr/bin/env node
/**
 * WMS V5.2 质检深化与主数据基座端到端验证（S8）。
 *
 * 与 e2e-cloud / v40 / v41 / v51 独立：夹具前缀 `V52-<run>`，自建自清，不触碰 V1.0~V5.1 seed 现场。
 * 夹具：3 条专属库存行（520001 期初 200 / 520002 期初 50 / 520003 期初 5）+ 配对 INIT 流水；
 *       质检/主数据单据全部按批次前缀或 unique 编码 RUN 隔离，收尾硬删。
 * 覆盖：F-01 meta 与权限 fail-closed / F-02~F-06 主数据六类档案（校验、唯一、引用拒删、停用拒用、失败占位释放）/
 *       F-05 库位温区与温区隔离（不一致 / 混放 / 兼容）/
 *       F-07~F-09 质检单主线（冻结→抽样→判定→解冻、状态守卫、幂等、出库拦截与解除、关闭）/
 *       F-12 让步接收（审批角色校验、通过解冻改判 CONCESSION、拒绝/重复申请守卫）/
 *       F-10 抽样规则（品类优先、样本表、比例、零重启生效）/ F-11 检验项一致性 / F-14 免检留痕 /
 *       F-13 报告与追溯 / 货主隔离 / 库存守恒恒等式。
 */
import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';

const GATEWAY = process.env.GATEWAY_URL || 'http://127.0.0.1:8100';
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
const INV_DB = process.env.INV_DB || 'wms_inventory';
// V5.2 质检/主数据表与幂等日志都在主库（V52QcService 不标 @DS，默认 master 数据源），
// 只有库存数量/流水在库存独立库，需要显式补 schema 前缀
const INV_TABLES = ['wms_inventory_txn', 'wms_inventory'];
const RUN = randomBytes(3).toString('hex');
const RID = (a) => `v52-${RUN}-${a}`;

const WH = 4201, LOC_GOOD = 420101, LOC_BAD = 420102;
const SKU = 1, SKU_OUT = 2, SKU_EXEMPT = 7;
const OWNER_A = 2001, OWNER_B = 2002;
const BATCH = `V52-${RUN}`, BATCH2 = `V52-${RUN}-B`, BATCH_TZ = `V52-${RUN}-TZ`, BATCH_OUT = `V52-${RUN}-OUT`;
const INV1 = 520001, INV2 = 520002, INV3 = 520003;

const CODES = {
  supplier: `SUP-V52-${RUN}`, customer: `CUS-V52-${RUN}`, carrier: `CAR-V52-${RUN}`,
  packUnit: `PU-V52-${RUN}`, team: `TEAM-V52-${RUN}`, staff: `STF-V52-${RUN}`,
  ruleA: `R-V52-${RUN}-A`, ruleB: `R-V52-${RUN}-B`, item: `QI-V52-${RUN}`,
  exemptReason: `V52-${RUN} 免检`,
};

let checks = 0, failures = 0, stepName = '';
let TOKEN, TOK_A, TOK_B, TOK_OP;

function assert(cond, msg) {
  checks++;
  if (!cond) { failures++; throw new Error(`[${stepName}] 断言失败：${msg}`); }
}
function eq(actual, expected, msg) {
  const na = Number(actual), ne = Number(expected);
  const pass = !Number.isNaN(na) && !Number.isNaN(ne)
    ? Math.abs(na - ne) < 1e-6 : String(actual) === String(expected);
  assert(pass, `${msg}（期望 ${expected}，实际 ${actual}）`);
}
function ok(cond, msg) { assert(!!cond, msg); }
function includes(text, part, msg) {
  assert(String(text == null ? '' : text).includes(part), `${msg}（未包含「${part}」：${String(text).slice(0, 120)}）`);
}

function qualifyInv(query) {
  let out = String(query);
  for (const t of [...INV_TABLES].sort((a, b) => b.length - a.length)) {
    out = out.replace(new RegExp(`(?<![\\w.])${t}(?![\\w.])`, 'g'), `${INV_DB}.${t}`);
  }
  return out;
}
function execMysql(query) {
  try {
    const out = execFileSync(MYSQL_BIN,
      [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
        '-e', query, DB_NAME],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 32 * 1024 * 1024 });
    return out.split('\n').map((l) => l.replace(/\r$/, '')).filter(Boolean).map((l) => l.split('\t'));
  } catch (e) {
    const detail = String(e.stderr || e.message || '')
      .split('\n').filter((l) => l && !l.includes('Using a password')).slice(0, 5).join(' | ');
    throw new Error(`SQL 失败：${detail}\n${String(query).trim().slice(0, 220)}`);
  }
}
function sql(query) { return execMysql(qualifyInv(query)); }
function sqlRaw(query) { return execMysql(String(query)); }
function sqlOne(q) { const r = sql(q); return r.length ? r[0][0] : null; }
function sqlRawOne(q) { const r = sqlRaw(q); return r.length ? r[0][0] : null; }
function sqlObjects(q) {
  const out = execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '--raw', '--default-character-set=utf8mb4',
      '-e', qualifyInv(q), DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], maxBuffer: 32 * 1024 * 1024 });
  const lines = out.split('\n').map((l) => l.replace(/\r$/, '')).filter(Boolean);
  if (!lines.length) return [];
  const cols = lines[0].split('\t');
  return lines.slice(1).map((line) => {
    const vals = line.split('\t');
    return Object.fromEntries(cols.map((c, i) => [c, vals[i]]));
  });
}

async function raw(method, url, body, headers) {
  const ctrl = new AbortController();
  const t = setTimeout(() => ctrl.abort(), 20000);
  try {
    const res = await fetch(url, {
      method,
      headers: headers || { 'Content-Type': 'application/json', Authorization: `Bearer ${TOKEN}` },
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: ctrl.signal,
    });
    const text = await res.text();
    let json = null;
    try { json = JSON.parse(text); } catch { /* 非 JSON */ }
    return { status: res.status, json, text };
  } finally { clearTimeout(t); }
}
async function api(method, path, body, label) {
  const r = await raw(method, GATEWAY + path, body);
  assert(r.status === 200, `${label || path} HTTP ${r.status}：${r.text.slice(0, 160)}`);
  assert(r.json && r.json.code === 200, `${label || path} 业务码非 200：${r.text.slice(0, 200)}`);
  return r.json.data;
}
async function apiFail(method, path, body, code, label) {
  const r = await raw(method, GATEWAY + path, body);
  assert(r.status === 200, `${label || path} 应 HTTP 200（业务异常契约），实际 ${r.status}：${r.text.slice(0, 160)}`);
  assert(r.json && r.json.code === code,
    `${label || path} 应业务码 ${code}，实际 ${r.json && r.json.code}：${r.text.slice(0, 220)}`);
  return r.json;
}
/** 业务失败且校验提示包含指定片段 */
async function apiFailMsg(method, path, body, code, part, label) {
  const j = await apiFail(method, path, body, code, label);
  includes(j.msg, part, `${label || path} 提示`);
  return j;
}
const headersOf = (tok) => ({ 'Content-Type': 'application/json', Authorization: `Bearer ${tok}` });
async function postWith(tok, path, body) { return raw('POST', GATEWAY + path, body, headersOf(tok)); }
async function getWith(tok, path) { return raw('GET', GATEWAY + path, undefined, headersOf(tok)); }
async function step(name, fn) {
  stepName = name;
  process.stdout.write(`\n[${name}]\n`);
  await fn();
  console.log(`  通过，累计断言 ${checks}`);
}

function issueToken(username, tag) {
  const token = `v52-${RUN}-${tag}`;
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${token}', '${username}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  return token;
}

function cleanup() {
  const sub = `SELECT qc_no FROM wms_qc_order WHERE batch_no LIKE 'V52-${RUN}%'`;
  sql(`DELETE FROM wms_qc_exempt_log WHERE qc_no IN (${sub})`);
  sql(`DELETE FROM wms_qc_item WHERE qc_no IN (${sub})`);
  sql(`DELETE FROM sys_flow_task WHERE flow_code = 'wms_qc_concession' AND biz_id IN (SELECT id FROM wms_qc_concession WHERE qc_no IN (${sub}))`);
  sql(`DELETE FROM wms_qc_concession WHERE qc_no IN (${sub})`);
  sql(`DELETE FROM wms_qc_order WHERE batch_no LIKE 'V52-${RUN}%'`);
  sql(`DELETE FROM wms_request_log WHERE request_id LIKE 'v52-${RUN}-%'`);
  sql(`DELETE FROM wms_inventory_txn WHERE id IN (${INV1},${INV2},${INV3}) OR batch_no LIKE 'V52-${RUN}%'`);
  sql(`DELETE FROM wms_inventory WHERE id IN (${INV1},${INV2},${INV3}) OR batch_no LIKE 'V52-${RUN}%'`);
  sql(`DELETE FROM wms_qc_sampling_rule WHERE rule_code LIKE 'R-V52-${RUN}%'`);
  sql(`DELETE FROM wms_qc_inspect_item WHERE item_code LIKE 'QI-V52-${RUN}%'`);
  sql(`DELETE FROM wms_qc_exemption WHERE reason LIKE 'V52-${RUN}%'`);
  sql(`DELETE FROM wms_supplier WHERE supplier_code LIKE 'SUP-V52-${RUN}%'`);
  sql(`DELETE FROM wms_customer WHERE customer_code LIKE 'CUS-V52-${RUN}%'`);
  sql(`DELETE FROM wms_carrier WHERE carrier_code LIKE 'CAR-V52-${RUN}%'`);
  sql(`DELETE FROM wms_pack_unit WHERE unit_code LIKE 'PU-V52-${RUN}%'`);
  sql(`DELETE FROM wms_staff WHERE staff_no LIKE 'STF-V52-${RUN}%'`);
  sql(`DELETE FROM wms_team WHERE team_code LIKE 'TEAM-V52-${RUN}%'`);
  sqlRaw(`UPDATE wms_sku SET temp_zone = 'NORMAL' WHERE id = ${SKU_OUT}`);
  sqlRaw(`UPDATE wms_location SET temp_zone = 'NORMAL' WHERE id IN (${LOC_GOOD}, ${LOC_BAD})`);
  sqlRaw(`DELETE FROM sys_session WHERE token LIKE 'v52-${RUN}-%'`);
}

function fixture() {
  cleanup();
  sql(`INSERT INTO wms_inventory
        (id, warehouse_id, owner_id, sku_id, location_id, batch_no, production_date, expiry_date,
         qty_on_hand, qty_allocated, qty_locked, version, updated_at, create_time, update_time, create_by, update_by, deleted)
       VALUES (${INV1}, ${WH}, ${OWNER_A}, ${SKU}, ${LOC_GOOD}, '${BATCH}', '2026-12-01', '2027-12-01',
         200, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
              (${INV2}, ${WH}, ${OWNER_A}, ${SKU}, ${LOC_GOOD}, '${BATCH2}', '2026-12-01', '2027-12-01',
         50, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
              (${INV3}, ${WH}, ${OWNER_A}, ${SKU_OUT}, ${LOC_BAD}, '${BATCH_TZ}', '2026-12-01', '2027-12-01',
         5, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0)`);
  sql(`INSERT INTO wms_inventory_txn
        (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
         qty_change, qty_before, qty_after, ref_order_no, operator_id, remark,
         created_at, create_time, update_time, create_by, update_by, deleted)
       VALUES (${INV1}, 'TXN-V52-${RUN}-1', 'INIT', ${WH}, ${OWNER_A}, ${SKU}, ${LOC_GOOD}, '${BATCH}',
         200, 0, 200, 'V52-${RUN}-INIT1', 1, 'V5.2 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0),
              (${INV2}, 'TXN-V52-${RUN}-2', 'INIT', ${WH}, ${OWNER_A}, ${SKU}, ${LOC_GOOD}, '${BATCH2}',
         50, 0, 50, 'V52-${RUN}-INIT2', 1, 'V5.2 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0),
              (${INV3}, 'TXN-V52-${RUN}-3', 'INIT', ${WH}, ${OWNER_A}, ${SKU_OUT}, ${LOC_BAD}, '${BATCH_TZ}',
         5, 0, 5, 'V52-${RUN}-INIT3', 1, 'V5.2 e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0)`);
}

function invRow(id) {
  return sqlObjects(`SELECT qty_on_hand, qty_locked, qty_available FROM wms_inventory WHERE id = ${id}`)[0] || null;
}
function txnCount(qcNo, type) {
  return Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE deleted = 0 AND txn_type = '${type}'
      AND ref_order_no = '${qcNo}'`));
}
function items3(defectAppearance = 0) {
  return [
    { itemCode: 'QI-APPEARANCE', defectQty: defectAppearance },
    { itemCode: 'QI-PACKAGE', defectQty: 0 },
    { itemCode: 'QI-QTY', defectQty: 0 },
  ];
}

async function main() {
  fixture();
  TOKEN = issueToken('admin', 'admin');
  TOK_A = issueToken('owner_a', 'a');
  TOK_B = issueToken('owner_b', 'b');
  TOK_OP = issueToken('operator1', 'op');

  let supId;
  let qc1, qc2, qc3, retryOrder;

  await step('F-01 元数据字典与权限 fail-closed', async () => {
    const m = await api('GET', '/wms_inventory/v52/meta');
    eq(m.enums.statuses.length, 4, '质检状态 4 档');
    eq(m.enums.sourceTypes.length, 4, '质检来源 4 类');
    ok(m.enums.judgements.includes('CONCESSION'), '判定枚举含 CONCESSION');
    ok(m.enums.lockStates.includes('RELEASED'), '冻结枚举含 RELEASED');
    ok(m.owners.some((o) => String(o.id) === String(OWNER_A)), 'meta.owners 含 2001');
    ok(m.suppliers.some((s) => String(s.id) === '600001'), 'meta.suppliers 含种子供应商');
    ok((m.rules || []).some((r) => r.ruleCode === 'R-DEFAULT'), 'meta.rules 含 R-DEFAULT');
    ok((m.items || []).some((i) => i.itemCode === 'QI-APPEARANCE'), 'meta.items 含 QI-APPEARANCE');
    ok((m.exemptions || []).some((e) => String(e.refId) === String(SKU_EXEMPT)), 'meta.exemptions 含 SKU 7 种子免检');

    const mm = await api('GET', '/wms_master/v52/meta');
    eq(mm.tempZones.length, 4, '温区枚举 4 类');
    eq(mm.serviceLevels.length, 3, '服务等级 3 类');
    ok(mm.suppliers.length >= 3 && mm.packUnits.length >= 4 && mm.teams.length >= 2, '主数据 meta 带种子下拉');

    const aMeta = await getWith(TOK_A, '/wms_inventory/v52/meta');
    eq(aMeta.json.code, 200, '货主 A 可读质检 meta');
    ok((aMeta.json.data.owners || []).every((o) => String(o.id) === String(OWNER_A)), '货主 A 仅见授权货主 2001');
    const bMaster = await getWith(TOK_B, '/wms_master/v52/meta');
    eq(bMaster.json.code, 200, '货主 B 可读主数据 meta（全局主数据）');
    ok((bMaster.json.data.suppliers || []).length >= 3, '主数据不做货主隔离');

    // fail-closed：未注册权限映射的端点，普通用户 403；admin 直通走到控制器再报未知资源
    const opDenied = await postWith(TOK_OP, '/wms_master/v52/unknown/page', {});
    eq(opDenied.status, 403, '未注册端点非管理员 HTTP 403');
    eq(opDenied.json && opDenied.json.code, 403, '未注册端点非管理员业务码 403');
    const opAllowed = await postWith(TOK_OP, '/wms_master/v52/supplier/page', { pageNum: 1, pageSize: 5 });
    eq(opAllowed.json && opAllowed.json.code, 200, '作业员角色已授权 wms:v5:md 可查供应商');
    await apiFail('POST', '/wms_master/v52/unknown/page', {}, 40000, 'admin 直通后未知资源报 40000');
  });

  await step('F-02 供应商档案：必填 / 唯一 / 停用拒用 / 失败占位释放', async () => {
    await apiFailMsg('POST', '/wms_master/v52/supplier/save', { supplierName: '缺编码' }, 40000, 'supplierCode', '缺编码');
    await apiFailMsg('POST', '/wms_master/v52/supplier/save',
      { supplierCode: CODES.supplier, supplierName: 'V5.2 e2e 供应商', status: 5 }, 40000, 'status', '非法状态');
    const created = await api('POST', '/wms_master/v52/supplier/save', {
      supplierCode: CODES.supplier, supplierName: 'V5.2 e2e 供应商', contact: '张三', phone: '13800001111',
      address: '测试地址', status: 0, remark: 'V5.2 e2e 停用态创建',
    });
    supId = String(created.id);
    ok(/^\d+$/.test(supId), '供应商返回字符串 ID');
    await apiFailMsg('POST', '/wms_master/v52/supplier/save',
      { supplierCode: CODES.supplier, supplierName: '重复' }, 40000, '供应商编码已存在', '编码唯一');
    const sp = await api('POST', '/wms_master/v52/supplier/page', { keyword: CODES.supplier });
    eq(sp.total, 1, '按编码关键词命中 1 条');
    eq(sp.records[0].status, 0, '新档案为停用状态');

    // 停用供应商不可用来料质检；失败后幂等占位必须释放，重试同一 requestId 才能成功
    await apiFailMsg('POST', '/wms_inventory/v52/qc/create', {
      ownerId: OWNER_A, warehouseId: WH, skuId: SKU, batchNo: `${BATCH}-RT`, qty: 10,
      sourceType: 'INCOMING', supplierId: supId, requestId: RID('retry'),
    }, 40000, '停用', '停用供应商被拒');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_qc_order WHERE request_id = '${RID('retry')}'`)), 0, '失败未落质检单');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_request_log WHERE request_id = '${RID('retry')}'`)), 0, '失败后幂等占位已释放');

    await api('POST', '/wms_master/v52/supplier/save', {
      id: supId, supplierCode: CODES.supplier, supplierName: 'V5.2 e2e 供应商', contact: '张三', phone: '13800001111',
      address: '测试地址', status: 1, remark: 'V5.2 e2e 启用',
    }, '启用供应商');
    retryOrder = await api('POST', '/wms_inventory/v52/qc/create', {
      ownerId: OWNER_A, warehouseId: WH, skuId: SKU, batchNo: `${BATCH}-RT`, qty: 10,
      sourceType: 'INCOMING', supplierId: supId, requestId: RID('retry'),
    }, '重试同一 requestId');
    eq(retryOrder.status, 'CREATED', '重试成功建单');
    eq(retryOrder.sampleQty, '1', '默认规则 10% 向上取整：10 → 1');
    eq(retryOrder.ruleCode, 'R-DEFAULT', '无品类规则命中默认规则');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_request_log WHERE request_id = '${RID('retry')}'`)), 1, '成功写入幂等日志');

    await api('POST', '/wms_master/v52/supplier/save', {
      id: supId, supplierCode: CODES.supplier, supplierName: 'V5.2 e2e 供应商', status: 0,
    }, '再次停用供应商');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/create', {
      ownerId: OWNER_A, warehouseId: WH, skuId: SKU, batchNo: `${BATCH}-DIS`, qty: 5,
      sourceType: 'INCOMING', supplierId: supId, requestId: RID('dis2'),
    }, 40000, '停用', '停用供应商再次被拒');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_qc_order WHERE request_id = '${RID('dis2')}'`)), 0, '被拒请求不落单');
    await api('POST', '/wms_master/v52/supplier/save', {
      id: supId, supplierCode: CODES.supplier, supplierName: 'V5.2 e2e 供应商', contact: '张三',
      phone: '13800001111', address: '测试地址', status: 1, remark: 'V5.2 e2e 启用',
    }, '恢复启用供应商');
    await apiFail('POST', '/wms_master/v52/supplier/delete', { id: 999999999 }, 40400, '删除不存在记录 40400');
  });

  await step('F-03 客户 / 承运商 / 包装单位 档案与校验', async () => {
    await apiFailMsg('POST', '/wms_master/v52/customer/save', { customerCode: CODES.customer }, 40000, 'customerName', '客户缺名称');
    const c = await api('POST', '/wms_master/v52/customer/save',
      { customerCode: CODES.customer, customerName: 'V5.2 e2e 客户', contact: '李四', phone: '13900002222' });
    ok(c.id, '客户创建返回 ID');
    await apiFailMsg('POST', '/wms_master/v52/customer/save',
      { customerCode: CODES.customer, customerName: '重复客户' }, 40000, '客户编码已存在', '客户编码唯一');
    eq((await api('POST', '/wms_master/v52/customer/page', { keyword: CODES.customer })).total, 1, '客户按编码命中 1 条');
    await api('POST', '/wms_master/v52/customer/delete', { id: c.id }, '删除未引用客户');
    eq((await api('POST', '/wms_master/v52/customer/page', { keyword: CODES.customer })).total, 0, '软删后列表不再返回');

    await apiFailMsg('POST', '/wms_master/v52/carrier/save',
      { carrierCode: CODES.carrier, carrierName: 'V5.2 e2e 承运商', serviceLevel: 'ROCKET' }, 40000, 'serviceLevel', '非法服务等级');
    const car = await api('POST', '/wms_master/v52/carrier/save',
      { carrierCode: CODES.carrier, carrierName: 'V5.2 e2e 承运商', serviceLevel: 'EXPRESS', contact: '王五' });
    const carPage = await api('POST', '/wms_master/v52/carrier/page', { keyword: CODES.carrier });
    eq(carPage.total, 1, '承运商按编码命中 1 条');
    eq(carPage.records[0].serviceLevel, 'EXPRESS', '服务等级落库一致');
    await api('POST', '/wms_master/v52/carrier/delete', { id: car.id }, '删除承运商');

    await apiFailMsg('POST', '/wms_master/v52/pack-unit/save',
      { unitCode: CODES.packUnit, unitName: '箱', baseUnit: '件', convRate: 0 }, 40000, '换算率必须大于 0', '换算率必须为正');
    await apiFailMsg('POST', '/wms_master/v52/pack-unit/save',
      { unitCode: CODES.packUnit, unitName: '箱', baseUnit: '箱', convRate: 12 }, 40000, '基本单位自身', '基本单位换算率必须为 1');
    const pu = await api('POST', '/wms_master/v52/pack-unit/save',
      { unitCode: CODES.packUnit, unitName: '箱', baseUnit: '件', convRate: 12, remark: 'V5.2 e2e' });
    const puPage = await api('POST', '/wms_master/v52/pack-unit/page', { keyword: CODES.packUnit });
    eq(puPage.total, 1, '包装单位按编码命中 1 条');
    eq(puPage.records[0].convRate, 12, '换算率落库 12');
    await api('POST', '/wms_master/v52/pack-unit/delete', { id: pu.id }, '删除包装单位');
  });

  await step('F-04 班组与作业人员：引用校验拒删', async () => {
    await apiFailMsg('POST', '/wms_master/v52/team/save', { teamCode: CODES.team }, 40000, 'teamName', '班组缺名称');
    const team = await api('POST', '/wms_master/v52/team/save',
      { teamCode: CODES.team, teamName: 'V5.2 检验班组', leader: '赵六' }, '创建班组');
    await apiFailMsg('POST', '/wms_master/v52/staff/save',
      { staffNo: CODES.staff, staffName: '钱七', teamId: 999999999 }, 40000, '班组不存在', '班组不存在被拒');
    const staff = await api('POST', '/wms_master/v52/staff/save',
      { staffNo: CODES.staff, staffName: '钱七', teamId: team.id, phone: '13700003333' }, '创建作业人员');
    const staffPage = await api('POST', '/wms_master/v52/staff/page', { keyword: CODES.staff });
    eq(staffPage.total, 1, '人员按工号命中 1 条');
    eq(staffPage.records[0].teamName, 'V5.2 检验班组', '人员列表回填班组名');
    eq(staffPage.records[0].teamId, String(team.id), '人员 teamId 字符串下发');

    await apiFailMsg('POST', '/wms_master/v52/team/delete', { id: team.id }, 40000, '班组下仍有作业人员', '有人员的班组拒删');
    await api('POST', '/wms_master/v52/staff/delete', { id: staff.id }, '删除人员');
    await apiFailMsg('POST', '/wms_master/v52/staff/delete', { id: staff.id }, 40400, '记录不存在', '重复删除 40400');
    await api('POST', '/wms_master/v52/team/delete', { id: team.id }, '人员清空后删除班组');
    await apiFailMsg('POST', '/wms_master/v52/team/delete', { id: 424242 }, 40400, '记录不存在', '删除不存在班组 40400');
  });

  await step('F-05 库位温区与温区隔离校验（不一致 / 混放 / 兼容）', async () => {
    const lp = await api('POST', '/wms_master/v52/location/page', { locationCode: 'V51-R', pageNum: 1, pageSize: 20 });
    ok(lp.total >= 3, '库位分页按编码前缀命中 >=3');
    const goodLoc = lp.records.find((r) => String(r.id) === String(LOC_GOOD));
    ok(goodLoc && goodLoc.tempZone === 'NORMAL', '420101 温区默认 NORMAL');

    await apiFailMsg('POST', '/wms_master/v52/location/save', { id: LOC_BAD, tempZone: 'HOT' }, 40000, 'tempZone', '非法温区');
    await apiFailMsg('POST', '/wms_master/v52/location/save', { tempZone: 'CHILL' }, 40000, 'id 必填', '缺库位 ID');
    await apiFailMsg('POST', '/wms_master/v52/location/save', { id: 999999, tempZone: 'CHILL' }, 40400, '库位不存在', '库位不存在');
    const changed = await api('POST', '/wms_master/v52/location/save', { id: LOC_BAD, tempZone: 'CHILL' });
    eq(changed.tempZone, 'CHILL', '420102 改 CHILL 成功');
    const chillPage = await api('POST', '/wms_master/v52/location/page', { locationCode: 'V51-R-BAD', tempZone: 'CHILL' });
    eq(chillPage.total, 1, '按温区过滤命中 420102');

    const mismatch = await api('POST', '/wms_master/v52/temp-check', { skuId: SKU, locationId: LOC_BAD });
    eq(mismatch.compatible, false, 'SKU NORMAL 入 CHILL 库位不兼容');
    eq(mismatch.skuTempZone, 'NORMAL', '返回 SKU 温区');
    eq(mismatch.locationTempZone, 'CHILL', '返回库位温区');
    includes(mismatch.message, '不一致', '不兼容提示温区不一致');

    await api('POST', '/wms_master/v52/location/save', { id: LOC_BAD, tempZone: 'NORMAL' });
    const compatible = await api('POST', '/wms_master/v52/temp-check', { skuId: SKU, locationId: LOC_BAD });
    eq(compatible.compatible, true, '温区恢复一致后可上架');
    includes(compatible.message, '温区兼容', '兼容提示');

    // 混放：420102 已存 CHILL 温区 SKU_OUT 库存（夹具 INV3），NORMAL 的 SKU 1 不可再入
    sqlRaw(`UPDATE wms_sku SET temp_zone = 'CHILL' WHERE id = ${SKU_OUT}`);
    const mixed = await api('POST', '/wms_master/v52/temp-check', { skuId: SKU, locationId: LOC_BAD });
    eq(mixed.compatible, false, '同库位已存其他温区库存判混放');
    includes(mixed.message, '混放', '混放提示');
    ok((mixed.existingTempZones || []).includes('CHILL'), '返回库位已存温区列表');
    sqlRaw(`UPDATE wms_sku SET temp_zone = 'NORMAL' WHERE id = ${SKU_OUT}`);
    eq((await api('POST', '/wms_master/v52/temp-check', { skuId: SKU, locationId: LOC_BAD })).compatible, true, '已存温区恢复一致');

    await apiFailMsg('POST', '/wms_master/v52/temp-check', { skuId: SKU }, 40000, '必填', '温区校验缺库位');
    await apiFailMsg('POST', '/wms_master/v52/temp-check', { skuId: 999999, locationId: LOC_GOOD }, 40400, 'SKU 不存在', '温区校验 SKU 不存在');
  });

  await step('F-07 质检单创建校验与冻结数量取小', async () => {
    await apiFailMsg('POST', '/wms_inventory/v52/qc/create', {}, 40000, 'ownerId', '缺必填');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/create',
      { ownerId: OWNER_A, warehouseId: WH, skuId: SKU, qty: 0 }, 40000, 'qty', '数量必须大于 0');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/create',
      { ownerId: OWNER_A, warehouseId: WH, skuId: SKU, qty: 1, sourceType: 'BAD' }, 40000, 'sourceType', '非法来源');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/create',
      { ownerId: OWNER_A, warehouseId: 999999, skuId: SKU, qty: 1 }, 40400, '仓库不存在', '仓库不存在');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/create',
      { ownerId: OWNER_A, warehouseId: WH, skuId: 999999, qty: 1 }, 40400, 'SKU 不存在', 'SKU 不存在');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/create',
      { ownerId: OWNER_A, warehouseId: WH, skuId: SKU, qty: 1, supplierId: 999999 }, 40000, '供应商不存在', '供应商不存在');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/create',
      { ownerId: OWNER_A, warehouseId: WH, skuId: SKU, batchNo: `${BATCH}-NOSTOCK`, qty: 5, freeze: true, requestId: RID('nostock') },
      40000, '未找到可冻结库存', '无库存可冻结被拒');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_qc_order WHERE batch_no = '${BATCH}-NOSTOCK'`)), 0, '冻结失败不落质检单');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_request_log WHERE request_id = '${RID('nostock')}'`)), 0, '冻结失败占位已释放');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no LIKE 'QC%' AND batch_no = '${BATCH}-NOSTOCK'`)), 0, '冻结失败无流水');
  });

  await step('F-08 质检主线 PASS：创建冻结 → 抽样 → 判定解冻 → 关闭', async () => {
    qc1 = await api('POST', '/wms_inventory/v52/qc/create', {
      ownerId: OWNER_A, warehouseId: WH, skuId: SKU, batchNo: BATCH, qty: 120,
      sourceType: 'INCOMING', sourceNo: `${BATCH}-IN-01`, supplierId: supId, freeze: true,
      remark: 'V5.2 e2e 来料冻结', requestId: RID('qc1'),
    }, '创建质检单 QC1');
    ok(/^QC\d+/.test(qc1.qcNo), '质检单号 QC 前缀');
    eq(qc1.status, 'CREATED', '初始 CREATED');
    eq(qc1.exempt, 0, '非免检');
    eq(qc1.sampleQty, '12', '默认规则 10%：120 → 12');
    eq(qc1.lockState, 'LOCKED', '冻结成功 LOCKED');
    eq(qc1.lockedQty, '120', '送检 120 全部冻结');
    eq(qc1.lockInvId, String(INV1), '冻结命中可用量最大的库存行');
    const replay = await api('POST', '/wms_inventory/v52/qc/create', {
      ownerId: OWNER_A, warehouseId: WH, skuId: SKU, batchNo: BATCH, qty: 120,
      sourceType: 'INCOMING', sourceNo: `${BATCH}-IN-01`, supplierId: supId, freeze: true,
      remark: 'V5.2 e2e 来料冻结', requestId: RID('qc1'),
    }, '幂等重放创建');
    eq(replay.qcNo, qc1.qcNo, '幂等重放返回同一质检单');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_qc_order WHERE request_id = '${RID('qc1')}'`)), 1, '幂等不重复建单');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${qc1.qcNo}' AND txn_type = 'LOCK'`)), 1, '冻结只记 1 条 LOCK 流水');
    ok(invRow(INV1).qty_locked === '120.000' && invRow(INV1).qty_available === '80.000', '库存行冻结 120 可用 80');

    const d1 = await api('GET', `/wms_inventory/v52/qc/${qc1.id}`);
    eq(d1.status, 'CREATED', '详情状态 CREATED');
    eq(d1.items.length, 0, '详情尚无检验项');
    eq(d1.outboundBlock, 0, '无出库拦截');
    const pg = await api('POST', '/wms_inventory/v52/qc/page', { pageNum: 1, pageSize: 20, qcNo: qc1.qcNo });
    eq(pg.total, 1, '按质检单号分页命中 1 条');
    eq(pg.records[0].pendingConcession, 0, '无待审批让步');
    eq(pg.records[0].lockedQty, '120.000', '列表带冻结数量');

    // 抽样：非法项全在状态跃迁前被拒，订单保持 CREATED
    await apiFailMsg('POST', '/wms_inventory/v52/qc/sample', {}, 40000, 'qcNo', '抽样缺单号');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/sample', { qcNo: qc1.qcNo, items: [] }, 40000, 'items 不能为空', '抽样无明细');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/sample',
      { qcNo: qc1.qcNo, items: [{ itemCode: 'QI-APPEARANCE', defectQty: 0 }] }, 40000, '必检项缺失', '缺必检项');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/sample',
      { qcNo: qc1.qcNo, items: [...items3(0), { itemCode: 'NO-SUCH', defectQty: 0 }] }, 40000, '检验项不存在', '未知检验项');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/sample',
      { qcNo: qc1.qcNo, items: [{ itemCode: 'QI-APPEARANCE', defectQty: -1 }, ...items3(0).slice(1)] }, 40000, '不能为负', '不合格数为负');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/sample',
      { qcNo: qc1.qcNo, items: [{ itemCode: 'QI-APPEARANCE', defectQty: 2, result: 'QUALIFIED' }, ...items3(0).slice(1)] },
      40000, '存在不合格数', '不合格数>0 不能判合格');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/sample',
      { qcNo: qc1.qcNo, items: [{ itemCode: 'QI-APPEARANCE', defectQty: 0, result: 'UNQUALIFIED' }, ...items3(0).slice(1)] },
      40000, '不合格数为 0', '不合格数=0 不能判不合格');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/sample',
      { qcNo: qc1.qcNo, items: [{ itemCode: 'QI-APPEARANCE', defectQty: 0, result: 'MAYBE' }, ...items3(0).slice(1)] },
      40000, 'result 仅支持', '非法结论枚举');
    eq(sqlOne(`SELECT status FROM wms_qc_order WHERE id = ${qc1.id}`), 'CREATED', '非法抽样不推进状态（无 SAMPLING 半成品）');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_qc_item WHERE qc_order_id = ${qc1.id}`)), 0, '非法抽样不落检验项');

    const s1 = await api('POST', '/wms_inventory/v52/qc/sample',
      { qcNo: qc1.qcNo, inspector: '王芳', items: items3(0), requestId: RID('sample1') }, '提交抽样');
    eq(s1.status, 'SAMPLING', '抽样后 SAMPLING');
    eq(s1.itemCount, 3, '录入 3 个检验项');
    eq(s1.unqualifiedCount, 0, '全部合格');
    eq(s1.sampleQty, '12', '返回样本量 12');
    const sReplay = await api('POST', '/wms_inventory/v52/qc/sample',
      { qcNo: qc1.qcNo, inspector: '王芳', items: items3(0), requestId: RID('sample1') }, '抽样幂等重放');
    eq(sReplay.itemCount, 3, '抽样幂等重放返回原结果');
    await apiFail('POST', '/wms_inventory/v52/qc/sample',
      { qcNo: qc1.qcNo, items: items3(0), requestId: RID('sample1b') }, 40001, '重复抽样被拒 40001');
    const d2 = await api('GET', `/wms_inventory/v52/qc/${qc1.id}`);
    eq(d2.items.length, 3, '详情 3 个检验项');
    eq(d2.inspector, '王芳', '检验员落库');
    ok(d2.items.every((i) => i.result === 'QUALIFIED'), '检验项结论均 QUALIFIED');

    // 判定
    await apiFailMsg('POST', '/wms_inventory/v52/qc/judge', { qcNo: qc1.qcNo }, 40000, 'judgement', '判定必填');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/judge', { qcNo: qc1.qcNo, judgement: 'CONCESSION' },
      40000, '让步申请', 'CONCESSION 只能走让步流程');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/judge', { qcNo: qc1.qcNo, judgement: 'MAYBE' },
      40000, 'judgement 仅支持', '非法判定枚举');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/judge', { qcNo: qc1.qcNo, judgement: 'FAIL' },
      40000, '检验项全部合格', '全合格不能判 FAIL');
    const j1 = await api('POST', '/wms_inventory/v52/qc/judge',
      { qcNo: qc1.qcNo, judgement: 'PASS', note: '外观包装数量均合格', inspector: '王芳', requestId: RID('judge1') }, '判定 PASS');
    eq(j1.status, 'JUDGED', '判定后 JUDGED');
    eq(j1.judgement, 'PASS', '判定 PASS');
    eq(j1.lockState, 'RELEASED', 'PASS 解冻 RELEASED');
    eq(j1.outboundBlock, 0, '来料质检无出库拦截');
    eq(txnCount(qc1.qcNo, 'UNLOCK'), 1, 'PASS 写 1 条 UNLOCK 流水');
    ok(invRow(INV1).qty_locked === '0.000' && invRow(INV1).qty_available === '200.000', 'PASS 后库存行解冻归零可用恢复 200');
    const jReplay = await api('POST', '/wms_inventory/v52/qc/judge',
      { qcNo: qc1.qcNo, judgement: 'PASS', note: '外观包装数量均合格', inspector: '王芳', requestId: RID('judge1') }, '判定幂等重放');
    eq(jReplay.judgement, 'PASS', '判定幂等重放返回原结果');
    eq(txnCount(qc1.qcNo, 'UNLOCK'), 1, '重放不重复解冻');
    await apiFail('POST', '/wms_inventory/v52/qc/judge',
      { qcNo: qc1.qcNo, judgement: 'PASS', requestId: RID('judge1b') }, 40001, '已判定再判被拒 40001');
    const d3 = await api('GET', `/wms_inventory/v52/qc/${qc1.id}`);
    eq(d3.judgement, 'PASS', '详情判定 PASS');
    eq(d3.judgedBy, 'admin', '判定人落库');

    // 关闭
    const c1 = await api('POST', '/wms_inventory/v52/qc/close', { qcNo: qc1.qcNo, closeReason: '质检流程完成' }, '关闭质检单');
    eq(c1.status, 'CLOSED', '关闭后 CLOSED');
    eq((await api('GET', `/wms_inventory/v52/qc/${qc1.id}`)).closeReason, '质检流程完成', '关闭原因落库');
    await apiFail('POST', '/wms_inventory/v52/qc/close', { qcNo: qc1.qcNo }, 40001, '重复关闭被拒 40001');
    await apiFail('POST', '/wms_inventory/v52/qc/sample', { qcNo: qc1.qcNo, items: items3(0) }, 40001, '已关闭不可抽样');
  });

  await step('F-09 / F-12 不合格 FAIL：冻结保持 → 让步申请 → 角色校验 → 审批通过解冻改判', async () => {
    qc2 = await api('POST', '/wms_inventory/v52/qc/create', {
      ownerId: OWNER_A, warehouseId: WH, skuId: SKU, batchNo: BATCH2, qty: 120,
      sourceType: 'INCOMING', sourceNo: `${BATCH2}-IN-01`, supplierId: supId, freeze: true, requestId: RID('qc2'),
    }, '创建质检单 QC2');
    eq(qc2.status, 'CREATED', 'QC2 初始 CREATED');
    eq(qc2.lockState, 'LOCKED', 'QC2 冻结 LOCKED');
    eq(qc2.lockedQty, '50', '冻结数量取小：可用 50 < 送检 120 → 冻结 50');
    eq(qc2.lockInvId, String(INV2), 'QC2 命中库存行 520002');
    ok(invRow(INV2).qty_locked === '50.000' && invRow(INV2).qty_available === '0.000', '库存行 520002 全额冻结可用 0');

    const s2 = await api('POST', '/wms_inventory/v52/qc/sample',
      { qcNo: qc2.qcNo, inspector: '王芳', items: items3(1), requestId: RID('sample2') }, '抽样：外观 1 件不合格');
    eq(s2.status, 'SAMPLING', 'QC2 SAMPLING');
    eq(s2.unqualifiedCount, 1, '不合格检验项 1 个');

    await apiFailMsg('POST', '/wms_inventory/v52/qc/judge', { qcNo: qc2.qcNo, judgement: 'PASS' },
      40000, '存在不合格检验项', '有不合格项不能判 PASS');
    const j2 = await api('POST', '/wms_inventory/v52/qc/judge',
      { qcNo: qc2.qcNo, judgement: 'FAIL', note: '外观划伤 1 件', requestId: RID('judge2') }, '判定 FAIL');
    eq(j2.judgement, 'FAIL', 'QC2 判定 FAIL');
    eq(j2.lockState, 'LOCKED', 'FAIL 不解冻');
    eq(j2.outboundBlock, 0, '来料质检 FAIL 不打出库拦截');
    eq(txnCount(qc2.qcNo, 'UNLOCK'), 0, 'FAIL 无 UNLOCK 流水');
    ok(invRow(INV2).qty_locked === '50.000', 'FAIL 后库存行仍冻结 50');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/outbound-release', { qcNo: qc2.qcNo },
      40000, '没有出库拦截标记', '无拦截标记不可解除');

    // 让步申请
    await apiFailMsg('POST', '/wms_inventory/v52/qc/concession/apply', { qcNo: qc2.qcNo }, 40000, '让步理由', '让步理由必填');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/concession/apply', { qcNo: qc1.qcNo, reason: '已关闭单' },
      40000, '已判定不合格', '仅 FAIL 可申请让步');
    const ap = await api('POST', '/wms_inventory/v52/qc/concession/apply',
      { qcNo: qc2.qcNo, reason: '划伤不影响装配使用，客户同意让步接收', customerAgreeBy: '客户-王经理', requestId: RID('con2') },
      '申请让步接收');
    ok(/^CON\d+/.test(ap.concessionNo), '让步单号 CON 前缀');
    eq(ap.approveStatus, '1', '提交后待审批(1)');
    const conId = String(ap.concessionId);
    eq(sqlOne(`SELECT approve_status FROM wms_qc_concession WHERE id = ${conId}`), '1', '让步单落库待审批');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM sys_flow_task WHERE flow_code = 'wms_qc_concession' AND biz_id = ${conId} AND action = 'SUBMIT'`)), 1, '内置流写入 SUBMIT 任务');
    const apReplay = await api('POST', '/wms_inventory/v52/qc/concession/apply',
      { qcNo: qc2.qcNo, reason: '划伤不影响装配使用，客户同意让步接收', customerAgreeBy: '客户-王经理', requestId: RID('con2') },
      '让步申请幂等重放');
    eq(apReplay.concessionNo, ap.concessionNo, '幂等重放返回同一让步单');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_qc_concession WHERE qc_order_id = ${qc2.id}`)), 1, '幂等不重复建让步单');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/concession/apply', { qcNo: qc2.qcNo, reason: '再来一单' },
      40000, '已存在有效让步申请', '重复申请被拒');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/close', { qcNo: qc2.qcNo },
      40000, '未审批完成的让步申请', '有在途让步不能关闭');
    const pg2 = await api('POST', '/wms_inventory/v52/qc/page', { pageNum: 1, pageSize: 20, qcNo: qc2.qcNo });
    eq(pg2.records[0].pendingConcession, 1, '列表待审批让步计数 1');
    eq((await api('GET', `/wms_inventory/v52/qc/${qc2.id}`)).concession.approveStatus, '1', '详情带最新让步单');

    // 审批：非 warehouse_manager 被内置流拒绝（403），任何字段不变
    const roleDenied = await postWith(TOK_A, '/wms_inventory/v52/qc/concession/approve', { concessionId: conId, approved: true, comment: '越权审批' });
    eq(roleDenied.json && roleDenied.json.code, 403, '无仓储主管角色审批 403');
    eq(sqlOne(`SELECT approve_status FROM wms_qc_concession WHERE id = ${conId}`), '1', '角色不足让步单仍待审批');
    eq(sqlOne(`SELECT judgement FROM wms_qc_order WHERE id = ${qc2.id}`), 'FAIL', '角色不足判定仍 FAIL');
    eq(sqlOne(`SELECT lock_state FROM wms_qc_order WHERE id = ${qc2.id}`), 'LOCKED', '角色不足冻结保持');
    eq(txnCount(qc2.qcNo, 'UNLOCK'), 0, '角色不足不产生解冻流水');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/concession/approve', { approved: true }, 40000, 'concessionId', '缺让步单 ID');

    const okApprove = await api('POST', '/wms_inventory/v52/qc/concession/approve',
      { concessionId: conId, approved: true, comment: '客户同意，让步接收' }, '仓储主管审批通过');
    eq(okApprove.approveStatus, '2', '审批通过(2)');
    eq(okApprove.judgement, 'CONCESSION', '判定改为 CONCESSION');
    eq(okApprove.lockState, 'RELEASED', '通过后解冻 RELEASED');
    eq(sqlOne(`SELECT judgement FROM wms_qc_order WHERE id = ${qc2.id}`), 'CONCESSION', '库内判定 CONCESSION');
    eq(sqlOne(`SELECT approve_by FROM wms_qc_concession WHERE id = ${conId}`), 'admin', '审批人落库');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM sys_flow_task WHERE flow_code = 'wms_qc_concession' AND biz_id = ${conId} AND action = 'APPROVE'`)), 1, '内置流写入 APPROVE 任务');
    eq(txnCount(qc2.qcNo, 'UNLOCK'), 1, '让步通过写 1 条 UNLOCK 流水');
    ok(invRow(INV2).qty_locked === '0.000' && invRow(INV2).qty_available === '50.000', '让步通过解冻 50 可用恢复');

    await apiFailMsg('POST', '/wms_inventory/v52/qc/concession/approve', { concessionId: conId, approved: true },
      40000, '不可审批', '已审批不可重复审批');
    // 让步通过后判定已改为 CONCESSION，不再满足「FAIL 才可申请」的入口条件
    await apiFailMsg('POST', '/wms_inventory/v52/qc/concession/apply', { qcNo: qc2.qcNo, reason: '重复申请' },
      40000, '已判定不合格', '已通过让步不可再次申请');
    const c2 = await api('POST', '/wms_inventory/v52/qc/close', { qcNo: qc2.qcNo, closeReason: '让步接收后关闭' }, '关闭 QC2');
    eq(c2.status, 'CLOSED', 'QC2 关闭');
  });

  await step('F-09 出库质检不合格自动拦截与解除；合格不拦截', async () => {
    qc3 = await api('POST', '/wms_inventory/v52/qc/create', {
      ownerId: OWNER_A, warehouseId: WH, skuId: SKU_OUT, batchNo: BATCH_OUT, qty: 40,
      sourceType: 'OUTGOING', sourceNo: `${BATCH_OUT}-OB-01`, freeze: false, requestId: RID('qc3'),
    }, '创建出库质检单 QC3');
    eq(qc3.status, 'CREATED', 'QC3 初始 CREATED');
    eq(qc3.sampleQty, '4', '出库质检默认 10%：40 → 4');
    eq(qc3.lockState, 'NONE', '未开启冻结 → NONE');
    eq(qc3.lockedQty, '0', '未冻结数量 0');
    await api('POST', '/wms_inventory/v52/qc/sample', { qcNo: qc3.qcNo, inspector: '刘洋', items: items3(2) }, '出库抽样');
    const j3 = await api('POST', '/wms_inventory/v52/qc/judge', { qcNo: qc3.qcNo, judgement: 'FAIL', note: '外观划伤 2 件' }, '出库判定 FAIL');
    eq(j3.judgement, 'FAIL', 'QC3 FAIL');
    eq(j3.outboundBlock, 1, '出库不合格自动打拦截标记');
    eq(sqlOne(`SELECT outbound_block FROM wms_qc_order WHERE id = ${qc3.id}`), '1', '库内 outbound_block=1');
    const pg3 = await api('POST', '/wms_inventory/v52/qc/page', { pageNum: 1, pageSize: 20, sourceType: 'OUTGOING', qcNo: qc3.qcNo });
    eq(pg3.total, 1, '按来源 OUTGOING + 单号命中 1 条');
    eq(pg3.records[0].outboundBlock, 1, '列表带出库拦截标记');

    const rel = await api('POST', '/wms_inventory/v52/qc/outbound-release', { qcNo: qc3.qcNo, remark: '人工复核放行' }, '解除出库拦截');
    eq(rel.outboundBlock, 0, '解除后 outboundBlock=0');
    eq(rel.releasedBy, 'admin', '解除人落库');
    eq((await api('GET', `/wms_inventory/v52/qc/${qc3.id}`)).outboundReleaseBy, 'admin', '详情带解除人');
    await apiFailMsg('POST', '/wms_inventory/v52/qc/outbound-release', { qcNo: qc3.qcNo }, 40000, '没有出库拦截标记', '重复解除被拒');
    eq((await api('POST', '/wms_inventory/v52/qc/close', { qcNo: qc3.qcNo })).status, 'CLOSED', 'QC3 关闭');

    const qc4 = await api('POST', '/wms_inventory/v52/qc/create', {
      ownerId: OWNER_A, warehouseId: WH, skuId: SKU_OUT, batchNo: `${BATCH}-O2`, qty: 20,
      sourceType: 'OUTGOING', sourceNo: `${BATCH}-OB-02`, requestId: RID('qc4'),
    }, '创建出库质检单 QC4');
    await api('POST', '/wms_inventory/v52/qc/sample', { qcNo: qc4.qcNo, items: items3(0) }, 'QC4 抽样全合格');
    const j4 = await api('POST', '/wms_inventory/v52/qc/judge', { qcNo: qc4.qcNo, judgement: 'PASS' }, 'QC4 判定 PASS');
    eq(j4.outboundBlock, 0, '出库质检合格不拦截');
    eq(txnCount(qc4.qcNo, 'LOCK') + txnCount(qc4.qcNo, 'UNLOCK'), 0, '未冻结订单无冻结/解冻流水');
  });

  await step('F-11 检验项目配置与抽样项扩展', async () => {
    await apiFailMsg('POST', '/wms_inventory/v52/inspect-item/save', { itemCode: CODES.item }, 40000, 'itemName', '缺检验项名称');
    await apiFailMsg('POST', '/wms_inventory/v52/inspect-item/save', { itemCode: 'QI-APPEARANCE', itemName: '重复' },
      40000, '项目编码已存在', '检验项编码唯一');
    const it = await api('POST', '/wms_inventory/v52/inspect-item/save', {
      itemCode: CODES.item, itemName: 'V5.2 自定义检验项', inspectMethod: '目视', standard: '无破损',
      required: 0, enabled: 1, remark: 'V5.2 e2e',
    }, '新增检验项');
    ok(it.id, '检验项创建返回 ID');
    const ip = await api('POST', '/wms_inventory/v52/inspect-item/page', { keyword: CODES.item });
    eq(ip.total, 1, '检验项按编码命中 1 条');
    eq(ip.records[0].required, 0, '非必检项落库');

    const ord = await api('POST', '/wms_inventory/v52/qc/create', {
      ownerId: OWNER_A, warehouseId: WH, skuId: SKU, batchNo: `${BATCH}-IT`, qty: 10, sourceType: 'MANUAL', requestId: RID('it1'),
    }, '为检验项扩展建单');
    const sIt = await api('POST', '/wms_inventory/v52/qc/sample', {
      qcNo: ord.qcNo, inspector: '王芳',
      items: [...items3(0), { itemCode: CODES.item, defectQty: 0, remark: '自定义项合格' }],
    }, '抽样：3 必检 + 1 自定义');
    eq(sIt.itemCount, 4, '可选检验项一并录入 4 项');
    eq(sIt.unqualifiedCount, 0, '含自定义项全部合格');
    await api('POST', '/wms_inventory/v52/inspect-item/delete', { id: it.id }, '删除检验项');
    eq((await api('POST', '/wms_inventory/v52/inspect-item/page', { keyword: CODES.item })).total, 0, '删除后查询为 0');
  });

  await step('F-10 抽样规则：品类精确优先 / 样本映射 / 比例 / 启用停用', async () => {
    await apiFailMsg('POST', '/wms_inventory/v52/sampling-rule/save', { ruleName: '缺编码' }, 40000, 'ruleCode', '缺规则编码');
    await apiFailMsg('POST', '/wms_inventory/v52/sampling-rule/save', { ruleCode: 'R-DEFAULT', ruleName: '重码' },
      40000, '规则编码已存在', '规则编码唯一');
    await apiFailMsg('POST', '/wms_inventory/v52/sampling-rule/save', { ruleCode: CODES.ruleA, ruleName: '比例 0', sampleRatio: 0 },
      40000, '抽样比例', '比例必须 >0');
    await apiFailMsg('POST', '/wms_inventory/v52/sampling-rule/save', { ruleCode: CODES.ruleA, ruleName: '比例 2', sampleRatio: 2 },
      40000, '抽样比例', '比例必须 <=1');
    await apiFailMsg('POST', '/wms_inventory/v52/sampling-rule/save',
      { ruleCode: CODES.ruleA, ruleName: '非法表', sampleRatio: 0.2, sampleTable: 'abc' }, 40000, 'sampleTable', '样本映射必须 JSON 对象');

    const ruleA = await api('POST', '/wms_inventory/v52/sampling-rule/save', {
      ruleCode: CODES.ruleA, ruleName: 'V5.2 品类精确规则', applyCategoryId: 43, aqlLevel: '1.0',
      sampleRatio: 0.25, sampleTable: '{"1":1,"50":5,"200":20}', enabled: 1, remark: 'V5.2 e2e',
    }, '创建品类抽样规则 A');
    ok(ruleA.id, '抽样规则创建返回 ID');
    const mk = (qty, tag) => api('POST', '/wms_inventory/v52/qc/create', {
      ownerId: OWNER_A, warehouseId: WH, skuId: SKU, batchNo: `${BATCH}-S-${tag}`, qty, sourceType: 'MANUAL', requestId: RID(`s-${tag}`),
    }, `品类规则建单 ${tag}`);
    const o100 = await mk(100, '100');
    eq(o100.ruleCode, CODES.ruleA, 'SKU 品类 43 命中品类规则（优先于默认规则）');
    eq(o100.sampleQty, '5', '样本表 100 → 键 50 → 5');
    eq((await mk(30, '30')).sampleQty, '1', '样本表 30 → 键 1 → 1');
    eq((await mk(300, '300')).sampleQty, '20', '样本表 300 → 键 200 → 20');

    const ruleB = await api('POST', '/wms_inventory/v52/sampling-rule/save', {
      ruleCode: CODES.ruleB, ruleName: 'V5.2 品类比例规则', applyCategoryId: 43, sampleRatio: 0.3, enabled: 1,
    }, '创建品类抽样规则 B');
    // 规则 A 仍启用且 id 更小会一直优先：停用 A 后 B 生效，比例 0.3 对 33 向上取整 10
    await api('POST', '/wms_inventory/v52/sampling-rule/save', {
      id: ruleA.id, ruleCode: CODES.ruleA, ruleName: 'V5.2 品类精确规则', applyCategoryId: 43, aqlLevel: '1.0',
      sampleRatio: 0.25, sampleTable: '{"1":1,"50":5,"200":20}', enabled: 0, remark: 'V5.2 e2e 停用',
    }, '停用规则 A');
    const o33 = await mk(33, '33');
    eq(o33.ruleCode, CODES.ruleB, '停用 A 后命中规则 B');
    eq(o33.sampleQty, '10', '比例 0.3：33 → ceil(9.9) = 10');
    const rp = await api('POST', '/wms_inventory/v52/sampling-rule/page', { keyword: `R-V52-${RUN}` });
    eq(rp.total, 2, '按关键词命中 2 条自建规则');
    await api('POST', '/wms_inventory/v52/sampling-rule/delete', { id: ruleB.id }, '删除规则 B');
    await api('POST', '/wms_inventory/v52/sampling-rule/delete', { id: ruleA.id }, '删除规则 A');
    eq((await api('POST', '/wms_inventory/v52/sampling-rule/page', { keyword: `R-V52-${RUN}` })).total, 0, '删除后规则归 0');
    const fallback = await mk(50, 'FB');
    eq(fallback.ruleCode, 'R-DEFAULT', '品类规则删除后回落默认规则');
    eq(fallback.sampleQty, '5', '默认规则 10%：50 → 5');
  });

  await step('F-14 免检规则：命中留痕 / 停用失效 / SKU 优先于供应商', async () => {
    await apiFailMsg('POST', '/wms_inventory/v52/exemption/save', { exemptionType: 'OTHER', refId: 1, reason: 'x' },
      40000, 'exemptionType', '非法免检类型');
    await apiFailMsg('POST', '/wms_inventory/v52/exemption/save', { exemptionType: 'SKU', refId: 999999, reason: 'x' },
      40000, 'SKU 不存在', '免检对象 SKU 不存在');
    const ex = await api('POST', '/wms_inventory/v52/exemption/save', {
      exemptionType: 'SKU', refId: SKU_OUT, reason: `${CODES.exemptReason} 长期稳定`, enabled: 1,
    }, '新增 SKU 免检规则');
    ok(ex.id, '免检规则创建返回 ID');
    includes(ex.refName, 'WMS_SK', '免检对象名称自动带出（SKU 编码 + 名称）');
    await apiFailMsg('POST', '/wms_inventory/v52/exemption/save', { exemptionType: 'SKU', refId: SKU_OUT, reason: '重复' },
      40000, '已配置免检规则', '同对象不可重复配置');

    const mkEx = (tag, extra = {}) => api('POST', '/wms_inventory/v52/qc/create', {
      ownerId: OWNER_A, warehouseId: WH, skuId: SKU_OUT, batchNo: `${BATCH}-EX${tag}`, qty: 30,
      sourceType: 'INCOMING', freeze: true, requestId: RID(`ex${tag}`), ...extra,
    }, `免检建单 ${tag}`);
    const e1 = await mkEx('1');
    eq(e1.exempt, 1, '命中 SKU 免检 exempt=1');
    eq(e1.status, 'JUDGED', '免检直接 JUDGED');
    eq(e1.judgement, 'PASS', '免检直接 PASS');
    eq(e1.sampleQty, '0', '免检样本量 0');
    eq(e1.lockState, 'NONE', '免检不冻结');
    eq(e1.lockedQty, '0', '免检冻结量 0');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_qc_exempt_log WHERE qc_no = '${e1.qcNo}' AND rule_type = 'SKU' AND rule_id = ${ex.id}`)), 1, '免检留痕 1 条');
    eq((await api('GET', `/wms_inventory/v52/qc/${e1.id}`)).exemptLog.length, 1, '详情带免检留痕');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no = '${e1.qcNo}'`)), 0, '免检不产生冻结流水');

    await api('POST', '/wms_inventory/v52/exemption/save', {
      id: ex.id, exemptionType: 'SKU', refId: SKU_OUT, reason: `${CODES.exemptReason} 长期稳定`, enabled: 0,
    }, '停用 SKU 免检规则');
    const e2 = await mkEx('2', { freeze: false });
    eq(e2.exempt, 0, '停用后不再免检');
    eq(e2.status, 'CREATED', '停用后进入正常 CREATED');
    eq(e2.sampleQty, '3', '正常抽样 30 → 3');

    const supEx = await api('POST', '/wms_inventory/v52/exemption/save', {
      exemptionType: 'SUPPLIER', refId: supId, reason: `${CODES.exemptReason} 供应商免检`, enabled: 1,
    }, '新增供应商免检');
    ok(supEx.id, '供应商免检创建成功');
    const e3 = await mkEx('3', { skuId: SKU, supplierId: supId, batchNo: `${BATCH}-EX3` });
    eq(e3.exempt, 1, '命中供应商免检');
    eq(sqlOne(`SELECT rule_type FROM wms_qc_exempt_log WHERE qc_no = '${e3.qcNo}'`), 'SUPPLIER', '留痕类型 SUPPLIER');
    const e4 = await api('POST', '/wms_inventory/v52/qc/create', {
      ownerId: OWNER_A, warehouseId: WH, skuId: SKU_EXEMPT, batchNo: `${BATCH}-EX4`, qty: 12,
      sourceType: 'INCOMING', supplierId: supId, requestId: RID('ex4'),
    }, 'SKU 与供应商同时命中');
    eq(e4.exempt, 1, '同时命中仍免检');
    eq(sqlOne(`SELECT rule_type FROM wms_qc_exempt_log WHERE qc_no = '${e4.qcNo}'`), 'SKU', 'SKU 免检优先于供应商');
    eq(sqlOne(`SELECT rule_id FROM wms_qc_exempt_log WHERE qc_no = '${e4.qcNo}'`), '600801', '命中种子 SKU 免检规则 600801');

    await api('POST', '/wms_inventory/v52/exemption/delete', { id: supEx.id }, '删除供应商免检');
    const e5 = await api('POST', '/wms_inventory/v52/qc/create', {
      ownerId: OWNER_A, warehouseId: WH, skuId: SKU, batchNo: `${BATCH}-EX5`, qty: 20,
      sourceType: 'INCOMING', supplierId: supId, requestId: RID('ex5'),
    }, '删除供应商免检后建单');
    eq(e5.exempt, 0, '供应商免检删除后不再免检');
    ok((await api('POST', '/wms_inventory/v52/exemption/page', { keyword: CODES.exemptReason })).total >= 1, '免检规则分页按依据命中');
  });

  await step('F-13 报告、批次追溯与库存守恒恒等式', async () => {
    const rep1 = await api('GET', `/wms_inventory/v52/qc/report?qcNo=${qc1.qcNo}`);
    eq(rep1.header.qcNo, qc1.qcNo, '报告表头单号');
    eq(rep1.header.judgement, 'PASS', '报告判定 PASS');
    eq(rep1.items.length, 3, '报告含 3 个检验项');
    ok(rep1.header.supplierName, '报告带供应商名称');
    ok(rep1.generatedAt, '报告带生成时间');
    ok(rep1.trace.some((t) => t.step === '质检单') && rep1.trace.some((t) => t.step === '库存流水'), '报告追溯链含质检单与库存流水');
    ok(rep1.trace.some((t) => t.step === '库存流水' && t.value === 'UNLOCK'), '报告追溯链含 UNLOCK 流水');

    const rep2 = await api('GET', `/wms_inventory/v52/qc/report?qcNo=${qc2.qcNo}`);
    eq(rep2.header.judgement, 'CONCESSION', '报告判定 CONCESSION');
    ok(rep2.concession && rep2.concession.concessionNo, '报告带让步记录');
    eq(rep2.concession.approveStatus, '2', '报告让步状态已通过');
    ok(rep2.trace.some((t) => t.step === '让步申请'), '报告追溯链含让步申请节点');

    const tr1 = await api('GET', `/wms_inventory/v52/qc/trace?qcNo=${qc1.qcNo}`);
    eq(tr1.orders.length, 1, '按质检单号追溯命中 1 单');
    eq(tr1.orders[0].qcNo, qc1.qcNo, '追溯订单号一致');
    eq(tr1.holds[0].lockState, 'RELEASED', '追溯冻结态 RELEASED');
    ok(tr1.txns.some((t) => t.txnType === 'LOCK' && t.refOrderNo === qc1.qcNo), '追溯流水含该单 LOCK');
    ok(tr1.txns.some((t) => t.txnType === 'UNLOCK' && t.refOrderNo === qc1.qcNo), '追溯流水含该单 UNLOCK');

    const trB = await api('GET', `/wms_inventory/v52/qc/trace?batchNo=${BATCH}`);
    eq(trB.orders.length, 1, '按批次追溯精确命中 1 单');
    ok(trB.txns.length >= 3, '批次追溯带 INI/冻结/解冻流水');
    await apiFailMsg('GET', '/wms_inventory/v52/qc/trace', undefined, 40000, '至少传一个', '追溯缺条件');

    eq((await api('POST', '/wms_inventory/v52/qc/page', { batchNo: BATCH, status: 'CLOSED' })).total, 1, '批次 + 状态过滤命中 1 条');
    eq((await api('POST', '/wms_inventory/v52/qc/page', { batchNo: BATCH2, judgement: 'CONCESSION' })).total, 1, '批次 + 判定过滤命中 1 条');
    eq((await api('POST', '/wms_inventory/v52/qc/page', { qcNo: 'NOT-EXIST-QC' })).total, 0, '不存在的单号返回 0 条');

    // 库存守恒：在库量 = 期初 + Σ 本批次流水 qty_change；冻结量在库存行与订单间一致
    for (const [id, batch, init] of [[INV1, BATCH, 200], [INV2, BATCH2, 50], [INV3, BATCH_TZ, 5]]) {
      const row = invRow(id);
      const sum = Number(sqlOne(`SELECT COALESCE(SUM(qty_change), 0) FROM wms_inventory_txn
          WHERE deleted = 0 AND ref_order_no LIKE 'V52-${RUN}%' AND batch_no = '${batch}' AND id NOT IN (${id})`));
      eq(Number(row.qty_on_hand), init + sum, `库存行 ${id} 守恒：在库 = 期初 + Σ流水变动`);
      eq(row.qty_locked, '0.000', `库存行 ${id} 终态无冻结`);
    }
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_qc_order WHERE batch_no LIKE 'V52-${RUN}%' AND lock_state = 'LOCKED'`)), 0, '终态不存在仍冻结的质检单');
  });

  await step('F-10 货主隔离：单据级读写与追溯范围', async () => {
    const bDetail = await getWith(TOK_B, `/wms_inventory/v52/qc/${qc1.id}`);
    eq(bDetail.json && bDetail.json.code, 403, '货主 B 读货主 A 质检单 403');
    const bReport = await getWith(TOK_B, `/wms_inventory/v52/qc/report?qcNo=${qc1.qcNo}`);
    eq(bReport.json && bReport.json.code, 403, '货主 B 拉货主 A 报告 403');
    const bTrace = await getWith(TOK_B, `/wms_inventory/v52/qc/trace?batchNo=${BATCH}`);
    eq(bTrace.json.code, 200, '货主 B 追溯接口可调用');
    eq(bTrace.json.data.orders.length, 0, '货主 B 追溯不到货主 A 的质检单');
    eq(bTrace.json.data.txns.length, 0, '货主 B 追溯不到货主 A 批次的库存流水');
    const bCreate = await postWith(TOK_B, '/wms_inventory/v52/qc/create', {
      ownerId: OWNER_A, warehouseId: WH, skuId: SKU, qty: 5, batchNo: `${BATCH}-CROSS`,
    });
    eq(bCreate.json && bCreate.json.code, 40001, '货主 B 不能替货主 A 建质检单');
    const bPage = await postWith(TOK_B, '/wms_inventory/v52/qc/page', { batchNo: BATCH });
    eq(bPage.json.data.total, 0, '货主 B 列表按授权范围收窄');
    const aDetail = await getWith(TOK_A, `/wms_inventory/v52/qc/${qc1.id}`);
    eq(aDetail.json && aDetail.json.code, 200, '货主 A 可读本货主质检单');
    const aClose = await postWith(TOK_A, '/wms_inventory/v52/qc/close', { qcNo: retryOrder.qcNo });
    eq(aClose.json && aClose.json.code, 40001, '货主 A 过权限后在状态守卫被拒（CREATED 不可关闭）');
    const aPage = await postWith(TOK_A, '/wms_inventory/v52/qc/page', { batchNo: BATCH });
    eq(aPage.json.data.total, 1, '货主 A 列表命中本货主 1 条');
  });

  await step('收尾：夹具清理并复核', async () => {
    cleanup();
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_qc_order WHERE batch_no LIKE 'V52-${RUN}%'`)), 0, '质检单夹具已清理');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_qc_item WHERE qc_no LIKE 'QC%' AND qc_order_id NOT IN (SELECT id FROM wms_qc_order)`)), 0, '检验项结果无孤儿');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_qc_concession WHERE concession_no LIKE 'CON%' AND qc_order_id NOT IN (SELECT id FROM wms_qc_order)`)), 0, '让步单无孤儿');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_qc_exempt_log WHERE qc_order_id NOT IN (SELECT id FROM wms_qc_order)`)), 0, '免检留痕无孤儿');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_request_log WHERE request_id LIKE 'v52-${RUN}-%'`)), 0, '幂等日志已清理');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory WHERE batch_no LIKE 'V52-${RUN}%' OR id IN (${INV1},${INV2},${INV3})`)), 0, '库存夹具已清理');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE batch_no LIKE 'V52-${RUN}%' OR id IN (${INV1},${INV2},${INV3})`)), 0, '库存流水夹具已清理');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_qc_sampling_rule WHERE rule_code LIKE 'R-V52-${RUN}%'`)), 0, '抽样规则夹具已清理');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_qc_inspect_item WHERE item_code LIKE 'QI-V52-${RUN}%'`)), 0, '检验项夹具已清理');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_qc_exemption WHERE reason LIKE 'V52-${RUN}%'`)), 0, '免检规则夹具已清理');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_supplier WHERE supplier_code LIKE 'SUP-V52-${RUN}%'`)), 0, '供应商夹具已清理');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_customer WHERE customer_code LIKE 'CUS-V52-${RUN}%'`)), 0, '客户夹具已清理');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_carrier WHERE carrier_code LIKE 'CAR-V52-${RUN}%'`)), 0, '承运商夹具已清理');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_pack_unit WHERE unit_code LIKE 'PU-V52-${RUN}%'`)), 0, '包装单位夹具已清理');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_staff WHERE staff_no LIKE 'STF-V52-${RUN}%'`)), 0, '人员夹具已清理');
    eq(Number(sqlOne(`SELECT COUNT(*) FROM wms_team WHERE team_code LIKE 'TEAM-V52-${RUN}%'`)), 0, '班组夹具已清理');
    eq(sqlRawOne(`SELECT temp_zone FROM wms_sku WHERE id = ${SKU_OUT}`), 'NORMAL', 'SKU 温区已复原');
    eq(Number(sqlRawOne(`SELECT COUNT(*) FROM sys_session WHERE token LIKE 'v52-${RUN}-%'`)), 0, '会话已清理');
  });
}

main()
  .then(() => {
    console.log(`\nV5.2 结果：${checks - failures}/${checks} 断言通过`);
    if (failures) process.exit(1);
  })
  .catch((e) => {
    console.error(`\nV5.2 失败：${e.message}`);
    try { cleanup(); console.error('夹具已清理'); } catch (err) { console.error(`清理失败：${err.message}`); }
    process.exit(1);
  });
