#!/usr/bin/env node
/**
 * 回归验证：表单下拉选项、审计字段自动填充、数据录入闭环、单据主从同事务级联。
 * 对应 bug 分支 bugfix/form-dropdown-audit-masterdetail 的四项修复。
 *
 * 运行：node scripts/e2e-form-masterdetail.mjs
 * 前置：网关 8100 + 7 业务服务已启动（bash scripts/cloud-up.sh）。
 */
import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';

const GATEWAY = process.env.GATEWAY_URL || 'http://127.0.0.1:8100';
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
const RUN = randomBytes(4).toString('hex');
const TOKEN = `e2e-fm-${RUN}`;
const HEADERS = { 'Content-Type': 'application/json', Authorization: `Bearer ${TOKEN}` };
const PREFIX = `E2E-FM-${RUN}`;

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
function ok(msg) { console.log(`  PASS  ${msg}`); }

function sql(query, db = DB_NAME) {
  return execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-N', '-B', '--raw', '--default-character-set=utf8mb4', '-e', query, db],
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
  try { json = JSON.parse(text); } catch { /* 保留原文 */ }
  assert(res.status === 200, `${method} ${path} HTTP ${res.status}：${text.slice(0, 260)}`);
  assert(json && json.code === 200, `${method} ${path} 业务码非 200：${text.slice(0, 260)}`);
  return json.data;
}

async function apiExpectFail(method, path, body) {
  const res = await fetch(GATEWAY + path, {
    method,
    headers: HEADERS,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch { /* 保留原文 */ }
  assert(res.status === 200 && json && json.code !== 200,
    `${method} ${path} 期望业务失败却成功：HTTP ${res.status} ${text.slice(0, 260)}`);
  return json;
}

function cleanup() {
  try {
    sql(`DELETE FROM wms_inbound_order_item WHERE order_id IN (SELECT id FROM wms_inbound_order WHERE order_no LIKE '${PREFIX}%')`);
    sql(`DELETE FROM wms_inbound_order WHERE order_no LIKE '${PREFIX}%'`);
    sql(`DELETE FROM wms_outbound_order_item WHERE order_id IN (SELECT id FROM wms_outbound_order WHERE order_no LIKE '${PREFIX}%')`);
    sql(`DELETE FROM wms_outbound_order WHERE order_no LIKE '${PREFIX}%'`);
    sql(`DELETE FROM wms_location WHERE location_code LIKE '${PREFIX}%'`);
    sql(`DELETE FROM sys_session WHERE token = '${TOKEN}'`);
  } catch (e) {
    console.error('cleanup warning:', e.message);
  }
}

async function main() {
  sql(`INSERT INTO sys_session (token, username, login_ip, expire_time)
    VALUES ('${TOKEN}', 'admin', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  try {
    // ---------- 1. 主数据下拉选项 ----------
    console.log('\n[1] 录入信息/管理信息：主数据下拉选项');
    const opts = await api('GET', '/wms_master/ref-options');
    const kinds = ['warehouses', 'owners', 'skus', 'locations', 'zones', 'suppliers', 'customers', 'users'];
    for (const k of kinds) {
      assert(Array.isArray(opts[k]) && opts[k].length > 0, `下拉选项 ${k} 为空`);
      assert(opts[k].every(o => o.id && typeof o.label === 'string' && o.label.trim().length > 0),
        `下拉选项 ${k} 存在空 label`);
      assert(opts[k].every(o => !/^\d+$/.test(o.label.trim())),
        `下拉选项 ${k} 存在裸数字 label`);
    }
    const dbWh = Number(sql('SELECT COUNT(*) FROM wms_warehouse WHERE deleted = 0'));
    assert(opts.warehouses.length === dbWh, `仓库下拉数量 ${opts.warehouses.length} 与数据库 ${dbWh} 不一致`);
    assert(opts.skus.some(o => /^[A-Z0-9_-]+ /i.test(o.label)), 'SKU 下拉未按「编码 名称」展示');
    ok(`8 类主数据下拉全部非空且为业务名称（仓库 ${opts.warehouses.length}、SKU ${opts.skus.length}、库位 ${opts.locations.length}）`);

    // ---------- 2. 审计字段自动填充（新增/修改）----------
    console.log('\n[2] 新增自动录入创建人/创建时间，修改自动录入修改人/修改时间');
    const whId = opts.warehouses[0].id;
    const zoneId = opts.zones[0].id;
    const locNo = `${PREFIX}-LOC`;
    await api('POST', '/wms_location', {
      warehouseId: whId, zoneId, locationCode: locNo,
      locationType: '0', rowNo: 1, colNo: 1, layerNo: 1,
      isMixed: 1, status: 1
      // 故意不传 createdAt / createTime / createBy —— 验证后端自动落库
    });
    const locRow = sql(`SELECT id, create_by, create_time, created_at, update_by, update_time
      FROM wms_location WHERE location_code = '${locNo}' AND deleted = 0`).split('\t');
    assert(locRow.length >= 6 && locRow[0], `新建库位未落库`);
    assert(locRow[1] === '1', `create_by 期望当前用户 id=1，实际 ${locRow[1]}`);
    assert(locRow[2] && locRow[3], `create_time/created_at 未自动写入：${locRow.join('|')}`);
    assert(locRow[5], `update_time 未自动写入`);
    // 雪花 ID 19 位超过 Number.MAX_SAFE_INTEGER，必须保持字符串；转 Number 会丢精度导致后续 PUT 命中不存在的行
    const locId = locRow[0];
    ok(`新增库位 #${locId} 自动写入 create_by=${locRow[1]}、create_time=${locRow[2]}、created_at=${locRow[3]}`);

    await new Promise(r => setTimeout(r, 1100));
    await api('PUT', '/wms_location', {
      id: locId, warehouseId: whId, zoneId, locationCode: locNo,
      locationType: '1', rowNo: 2, colNo: 2, layerNo: 2,
      isMixed: 0, status: 1
    });
    const updRow = sql(`SELECT update_by, update_time, create_time, location_type
      FROM wms_location WHERE id = ${locId}`).split('\t');
    assert(updRow[0] === '1', `update_by 期望 1，实际 ${updRow[0]}`);
    assert(updRow[1] > locRow[5], `update_time 未随修改更新：${updRow[1]} <= ${locRow[5]}`);
    assert(updRow[2] === locRow[2], `create_time 被修改操作覆盖：${updRow[2]} != ${locRow[2]}`);
    assert(updRow[3] === '1', `修改未生效：location_type=${updRow[3]}`);
    ok(`修改库位 #${locId} 自动写入 update_by=${updRow[0]}、update_time=${updRow[1]}，create_time 保持不变`);

    // 老表 bigint 审计列校验（坑库 #34：不得把用户名字符串写进 bigint）
    const outOrderNo = `${PREFIX}-AUDIT-OUT`;
    // V1.1 F-03：wms_outbound_order.status 为受保护字段，通用 POST 携带即拒；DB 默认 CREATED
    await api('POST', '/wms_outbound_order', {
      orderNo: outOrderNo, orderType: 'SALES', warehouseId: whId, ownerId: opts.owners[0].id,
      customerId: opts.customers[0].id, priority: 1
    });
    const auditBy = sql(`SELECT create_by FROM wms_outbound_order WHERE order_no = '${outOrderNo}'`);
    assert(/^\d+$/.test(auditBy), `老表 bigint create_by 写入异常：${auditBy}`);
    ok(`老表 wms_outbound_order bigint create_by 正确落数字用户 ID：${auditBy}`);

    // ---------- 3. 流程闭环/数据录入正常显示 ----------
    console.log('\n[3] 数据录入闭环：列表 / 详情 / 关联名称');
    const page = await api('POST', '/wms_location/page', { pageNum: 1, pageSize: 50, locationCode: locNo });
    const listRow = (page.records || []).find(r => r.locationCode === locNo);
    assert(listRow, '新建库位未在列表页出现');
    assert(listRow.warehouseName && !/^\d+$/.test(String(listRow.warehouseName)),
      `列表仓库仍显示裸 ID：${listRow.warehouseName}`);
    assert(listRow.zoneName && !/^\d+$/.test(String(listRow.zoneName)),
      `列表库区仍显示裸 ID：${listRow.zoneName}`);
    assert(listRow.createTime && listRow.updateTime, '列表未返回审计时间');
    const one = await api('GET', `/wms_location/${locId}`);
    assert(one && one.locationCode === locNo && one.warehouseName, '详情回显缺失');
    ok(`录入 → 列表/详情回显闭环：${listRow.locationCode} / ${listRow.warehouseName} / ${listRow.zoneName}`);

    // ---------- 4. 单据主从级联新增/更新/删除同一事务 ----------
    console.log('\n[4] 单据主从：级联新增 / 更新 / 删除同一事务');
    const sku1 = opts.skus[0].id, sku2 = opts.skus[1].id;
    const inNo = `${PREFIX}-IN`;
    const saved = await api('POST', '/wms_inbound_order/save-with-children', {
      order: {
        orderNo: inNo, orderType: 'PURCHASE', warehouseId: whId,
        ownerId: opts.owners[0].id, supplierId: opts.suppliers[0].id, status: 'CREATED'
      },
      items: [
        { skuId: sku1, batchNo: 'B1', expectedQty: 2 },
        { skuId: sku2, batchNo: 'B2', expectedQty: 3 }
      ]
    });
    const inId = saved.id;
    assert(typeof inId === 'string' && /^\d+$/.test(inId) && saved.itemCount === 2,
      `入库主从新增失败或雪花 ID 未字符串化：${JSON.stringify(saved)}`);
    assert(Number(sql(`SELECT COUNT(*) FROM wms_inbound_order_item WHERE order_id = ${inId} AND deleted = 0`)) === 2,
      '入库明细未级联落库 2 行');
    const withChildren = await api('GET', `/wms_inbound_order/${inId}/with-children`);
    assert(withChildren.header && withChildren.header.warehouseName, '主从详情主表名称缺失');
    assert(Array.isArray(withChildren.items) && withChildren.items.length === 2
      && withChildren.items.every(i => i.skuName), '主从详情明细/名称缺失');
    ok(`入库单 #${inId} 主从新增 2 明细，with-children 名称完整`);

    // 主子更新：明细全量替换
    await api('POST', '/wms_inbound_order/save-with-children', {
      order: { id: inId, orderNo: inNo, orderType: 'PURCHASE', warehouseId: whId,
        ownerId: opts.owners[0].id, supplierId: opts.suppliers[0].id, status: 'CREATED', refNo: 'UPDATED' },
      items: [{ skuId: sku1, batchNo: 'B1-NEW', expectedQty: 5 }]
    });
    assert(Number(sql('SELECT COUNT(*) FROM wms_inbound_order_item WHERE order_id = ' + inId + ' AND deleted = 0')) === 1,
      '入库明细全量替换后有效行数不为 1');
    assert(Number(sql('SELECT COUNT(*) FROM wms_inbound_order_item WHERE order_id = ' + inId + ' AND deleted = 1')) === 2,
      '入库旧明细未逻辑删除');
    assert(sql(`SELECT ref_no FROM wms_inbound_order WHERE id = ${inId}`) === 'UPDATED', '主表更新未生效');
    ok(`入库单 #${inId} 主从更新：旧明细逻辑删 2 行、新明细 1 行、主表同步更新`);

    // 事务回滚：非法明细必须连主表一起回滚
    const badNo = `${PREFIX}-ROLLBACK`;
    await apiExpectFail('POST', '/wms_inbound_order/save-with-children', {
      order: { orderNo: badNo, orderType: 'PURCHASE', warehouseId: whId, ownerId: opts.owners[0].id },
      items: [{ skuId: sku1, batchNo: 'BAD', expectedQty: 1 }, { skuId: null, batchNo: 'BAD', expectedQty: 0 }]
    });
    assert(Number(sql(`SELECT COUNT(*) FROM wms_inbound_order WHERE order_no = '${badNo}'`)) === 0,
      '事务回滚失败：非法明细时主表仍落库');
    ok('主从同事务负向验证：明细非法时主表一并回滚，无脏数据');

    // 级联删除
    await api('DELETE', `/wms_inbound_order/${inId}`);
    assert(Number(sql(`SELECT COUNT(*) FROM wms_inbound_order WHERE id = ${inId} AND deleted = 0`)) === 0,
      '入库主表未逻辑删除');
    assert(Number(sql(`SELECT COUNT(*) FROM wms_inbound_order_item WHERE order_id = ${inId} AND deleted = 0`)) === 0,
      '入库明细未级联删除');
    ok(`入库单 #${inId} 级联删除：主表与明细均 deleted = 1`);

    // 出库单主从
    const outNo = `${PREFIX}-OUT`;
    const outSaved = await api('POST', '/wms_outbound_order/save-with-children', {
      order: {
        orderNo: outNo, orderType: 'SALES', warehouseId: whId, ownerId: opts.owners[0].id,
        customerId: opts.customers[0].id, priority: 1, status: 'CREATED'
      },
      items: [{ skuId: sku1, batchNo: 'O1', orderQty: 4 }, { skuId: sku2, batchNo: 'O2', orderQty: 6 }]
    });
    const outId = outSaved.id;
    assert(typeof outId === 'string' && /^\d+$/.test(outId), `出库雪花 ID 未字符串化：${JSON.stringify(outSaved)}`);
    assert(outSaved.itemCount === 2
      && Number(sql(`SELECT COUNT(*) FROM wms_outbound_order_item WHERE order_id = ${outId} AND deleted = 0`)) === 2,
      '出库主从新增失败');
    const outWith = await api('GET', `/wms_outbound_order/${outId}/with-children`);
    assert(outWith.items.length === 2 && outWith.items.every(i => i.skuName), '出库主从详情名称缺失');
    await api('POST', '/wms_outbound_order/save-with-children', {
      order: { id: outId, orderNo: outNo, orderType: 'SALES', warehouseId: whId, ownerId: opts.owners[0].id, status: 'CREATED' },
      items: [{ skuId: sku2, batchNo: 'O2-NEW', orderQty: 9 }]
    });
    assert(Number(sql(`SELECT COUNT(*) FROM wms_outbound_order_item WHERE order_id = ${outId} AND deleted = 0`)) === 1,
      '出库明细全量替换失败');
    await api('DELETE', `/wms_outbound_order/${outId}`);
    assert(Number(sql(`SELECT COUNT(*) FROM wms_outbound_order_item WHERE order_id = ${outId} AND deleted = 0`)) === 0,
      '出库明细未级联删除');
    ok(`出库单 #${outId} 主从新增/更新/删除同事务闭环`);

    console.log(`\n结果：${checks}/${checks} 断言通过`);
  } finally {
    cleanup();
  }
}

main().catch(e => {
  console.error('\nE2E FAILED:', e.message);
  process.exitCode = 1;
});
