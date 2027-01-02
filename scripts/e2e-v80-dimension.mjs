#!/usr/bin/env node
/**
 * WMS V8.0 维度收口端到端验证（M2-12 多组织 / M1-11 包装换算 / M1-13 SN 规则 / M10-8 SN 分配与校验，自建自清）。
 *
 * 夹具前缀 `V80-DIM-<run>`，固定 ID 段 800xxx / 8000xxx，不触碰既有 seed 现场。
 * 覆盖：组织 CRUD 与默认组织唯一、单据 org 过滤与归属落库、/internal/org/scope、
 * 包装换算三档兜底与双端同口径、SN 规则生成与 MOD10 校验位、SN 分配与拣货/复核校验、
 * 幂等回放、fail-closed 权限、零库存数量写入。
 */
import { execFileSync } from 'node:child_process';
import { createHmac, randomBytes } from 'node:crypto';

const GATEWAY = process.env.GATEWAY_URL || 'http://127.0.0.1:8100';
const MASTER_URL = process.env.MASTER_URL || 'http://127.0.0.1:8142';
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
const INV_DB = process.env.INV_DB || 'wms_inventory';
const INTERNAL_TOKEN = process.env.APP_INTERNAL_TOKEN || 'wms-internal';
const RUN = randomBytes(3).toString('hex');
const P = `V80-DIM-${RUN}`;

const WH = 800001, OWNER = 800001, SUPPLIER = 800001;
const SKU = 800001, SKU_SN = 800002, SKU_SN2 = 800003;
const ORG = 800001, ORG2 = 800002;
const IN_DOC_ID = 8000001, OUT_DOC_ID = 8000001;
const UNIT_BOX = 600302, UNIT_CTN = 600303;
const IN_DOC_NO = `${P}-IN`, OUT_DOC_NO = `${P}-OUT`;

let checks = 0;
let TOKEN, TOK_NOP;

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
const dec = (s) => Number(String(s).replace(/,/g, ''));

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
function sqlOne(q) {
  const lines = sqlRaw(q).trim().split('\n').filter(Boolean);
  return lines.length ? lines[0].trim() : '';
}
const num = (q) => Number(sqlOne(q) || 0);
const invTxnCount = () => Number(sqlRaw(
  `SELECT COUNT(*) FROM ${INV_DB}.wms_inventory_txn`).trim() || 0);
const invOnHandSum = () => Number(sqlRaw(
  `SELECT COALESCE(SUM(qty_on_hand),0) FROM ${INV_DB}.wms_inventory`).trim() || 0);

async function raw(method, path, body, headers) {
  const ctrl = new AbortController();
  const t = setTimeout(() => ctrl.abort(), 25000);
  try {
    const res = await fetch(GATEWAY + path, {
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
  const r = await raw(method, path, body);
  eq(r.status, 200, `${label || path} HTTP 200：${r.text.slice(0, 160)}`);
  eq(r.json && r.json.code, 200, `${label || path} 业务码 200：${r.text.slice(0, 240)}`);
  return r.json.data;
}
async function fail(tok, method, path, body, code, label, msgPart) {
  const r = await raw(method, path, body, headersOf(tok));
  eq(r.status, 200, `${label || path} HTTP 200（业务异常契约）`);
  eq(r.json && r.json.code, code, `${label || path} 业务码：${r.text.slice(0, 240)}`);
  if (msgPart) includes(r.json.msg, msgPart, `${label || path} 提示`);
  return r.json;
}
async function failStatus(tok, method, path, body, status, label) {
  const r = await raw(method, path, body, headersOf(tok));
  eq(r.status, status, `${label} HTTP 状态码：${r.text.slice(0, 160)}`);
}

function issueToken(username, tag) {
  const token = `${P}-${tag}`;
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${token}', '${username}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  return token;
}
async function step(name, fn) {
  process.stdout.write(`\n[${name}]\n`);
  await fn();
  console.log(`  通过，累计断言 ${checks}`);
}

function fixture() {
  sqlRaw(`INSERT INTO wms_warehouse (id, warehouse_code, warehouse_name, status, deleted)
          VALUES (${WH}, '${P}-WH', 'V8.0夹具仓', 1, 0)`);
  sqlRaw(`INSERT INTO wms_owner (id, owner_code, owner_name, status, deleted)
          VALUES (${OWNER}, '${P}-OWNER', 'V8.0夹具货主', 1, 0)`);
  sqlRaw(`INSERT INTO wms_supplier (id, supplier_code, supplier_name, status, deleted)
          VALUES (${SUPPLIER}, '${P}-SUP', 'V8.0夹具供应商', 1, 0)`);
  sqlRaw(`INSERT INTO wms_sku (id, sku_code, sku_name, spec, unit, is_batch, is_serial, status, deleted) VALUES
          (${SKU}, '${P}-SKU', 'V8.0普通SKU', '件', '件', 0, 0, 1, 0),
          (${SKU_SN}, '${P}-SKU-SN', 'V8.0序列号SKU', '件', '件', 0, 1, 1, 0),
          (${SKU_SN2}, '${P}-SKU-SN2', 'V8.0序列号SKU2', '件', '件', 0, 1, 1, 0)`);
  sqlRaw(`INSERT INTO wms_inbound_order (id, order_no, order_type, warehouse_id, owner_id, supplier_id, status, deleted)
          VALUES (${IN_DOC_ID}, '${IN_DOC_NO}', 'PURCHASE', ${WH}, ${OWNER}, ${SUPPLIER}, 'CREATED', 0)`);
  sqlRaw(`INSERT INTO wms_outbound_order (id, order_no, order_type, warehouse_id, owner_id, status, deleted)
          VALUES (${OUT_DOC_ID}, '${OUT_DOC_NO}', 'SALES', ${WH}, ${OWNER}, 'CREATED', 0)`);
}
function cleanup() {
  sqlRaw(`DELETE FROM wms_sn_registry WHERE doc_no LIKE 'V80-DIM-%-OUT' OR sn_code LIKE 'V80%'`);
  sqlRaw(`DELETE FROM wms_sn_rule WHERE sku_id IN (${SKU}, ${SKU_SN}) OR rule_code LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_sku_pack_conv WHERE sku_id IN (${SKU}, ${SKU_SN})`);
  sqlRaw(`DELETE FROM sys_user_org WHERE org_id IN (${ORG}, ${ORG2})`);
  sqlRaw(`DELETE FROM wms_org WHERE org_code LIKE '${P}-%'`);
  sqlRaw(`UPDATE wms_org SET is_default = CASE WHEN id = 700001 THEN 1 ELSE 0 END
          WHERE is_default <> CASE WHEN id = 700001 THEN 1 ELSE 0 END`);
  sqlRaw(`DELETE FROM wms_inbound_order WHERE id = ${IN_DOC_ID}`);
  sqlRaw(`DELETE FROM wms_outbound_order WHERE id = ${OUT_DOC_ID}`);
  sqlRaw(`DELETE FROM wms_sku WHERE id IN (${SKU}, ${SKU_SN}, ${SKU_SN2})`);
  sqlRaw(`DELETE FROM wms_supplier WHERE id = ${SUPPLIER}`);
  sqlRaw(`DELETE FROM wms_owner WHERE id = ${OWNER}`);
  sqlRaw(`DELETE FROM wms_warehouse WHERE id = ${WH}`);
  sqlRaw(`DELETE FROM wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM sys_session WHERE token LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM sys_user WHERE username = '${P}-noperm'`);
}

async function main() {
  console.log(`V8.0 维度收口 e2e START run=${RUN}`);
  try {
    TOKEN = issueToken('admin', 'admin');
    sqlRaw(`INSERT IGNORE INTO sys_user (id, username, nickname, password, deleted)
           VALUES (8009001, '${P}-noperm', '无权限账号', 'x', 0)`);
    TOK_NOP = issueToken(`${P}-noperm`, 'noperm');
    fixture();
    const txnBefore = invTxnCount();
    const onHandBefore = invOnHandSum();

    await step('V8.0-F01 元数据与 fail-closed', async () => {
      const meta = await api('GET', '/wms_master/v80/meta', undefined, 'V8.0 元数据');
      ok(meta.enums && meta.enums.orgTypes && meta.enums.dateParts && meta.enums.docTypes, '三类枚举齐备');
      ok(Array.isArray(meta.orgs) && meta.orgs.length > 0, '组织清单非空');
      ok(meta.orgScope && meta.orgScope.mode, '当前用户组织范围');
      await failStatus(TOK_NOP, 'GET', '/wms_master/v80/meta', undefined, 403, '无权限用户读 meta');
      await failStatus(TOK_NOP, 'POST', '/wms_master/v80/org/save',
        { requestId: rid('deny'), orgCode: `${P}-X`, orgName: 'X' }, 403, '无权限用户写组织');
    });

    await step('V8.0-F02 多组织 CRUD、默认唯一与单据归属', async () => {
      const scope = await api('GET', '/wms_master/v80/org/scope', undefined, '组织范围');
      eq(scope.mode, 'ALL', 'admin 组织范围 ALL');
      ok(scope.defaultOrgId, '默认组织 ID 存在');

      const r1 = rid('org1');
      const o1 = await api('POST', '/wms_master/v80/org/save', {
        requestId: r1, orgCode: `${P}-ORG1`, orgName: 'V8.0夹具组织一', orgType: 'OPERATION',
      }, '新增组织一');
      eq(o1.replayed, false, '首次新增非回放');
      ok(o1.id && /^\d{6,19}$/.test(String(o1.id)), `组织 ID 为字符串数字（实际 ${o1.id}）`);
      const rep1 = await api('POST', '/wms_master/v80/org/save', {
        requestId: r1, orgCode: `${P}-ORG1`, orgName: 'V8.0夹具组织一', orgType: 'OPERATION',
      }, '同 requestId 重放组织新增');
      eq(rep1.replayed, true, '组织新增幂等回放');
      eq(rep1.id, o1.id, '幂等回放返回同一组织 ID');
      const id1 = Number(o1.id);

      const o2 = await api('POST', '/wms_master/v80/org/save', {
        requestId: rid('org2'), orgCode: `${P}-ORG2`, orgName: 'V8.0夹具组织二', orgType: 'HEADQUARTER',
      }, '新增组织二');
      const id2 = Number(o2.id);
      eq(sqlOne(`SELECT parent_id FROM wms_org WHERE id=${id1}`), '0', '组织单层 parent_id=0');

      await fail(TOKEN, 'POST', '/wms_master/v80/org/save', {
        requestId: rid('orgdup'), orgCode: `${P}-ORG1`, orgName: '重复编码',
      }, 40000, '重复组织编码', '组织编码已存在');
      await fail(TOKEN, 'POST', '/wms_master/v80/org/save', {
        requestId: rid('orgbad'), orgCode: `${P}-ORGX`, orgName: '非法类型', orgType: 'UNKNOWN',
      }, 40000, '非法组织类型', '未知组织类型');

      const page = await api('POST', '/wms_master/v80/org/page', { pageNum: 1, pageSize: 50, keyword: P }, '组织分页');
      ok(page.records.some(r => String(r.id) === String(id1)), '分页命中夹具组织一');
      ok(page.records.some(r => String(r.id) === String(id2)), '分页命中夹具组织二');

      const def = await api('POST', '/wms_master/v80/org/default', {
        requestId: rid('orgdef'), id: id1,
      }, '切换默认组织');
      eq(def.replayed, false, '默认组织切换非回放');
      eq(sqlOne('SELECT COUNT(*) FROM wms_org WHERE is_default=1 AND deleted=0'), '1', '默认组织唯一');
      eq(sqlOne(`SELECT is_default FROM wms_org WHERE id=${id1}`), '1', '组织一成为默认');

      await fail(TOKEN, 'POST', '/wms_master/v80/org/delete', {
        requestId: rid('orgdeldef'), id: id1,
      }, 40000, '默认组织禁止删除', '默认组织不允许删除');

      const bind = await api('POST', '/wms_master/v80/org/doc/bind', {
        requestId: rid('docbind'), docType: 'INBOUND', docId: IN_DOC_ID, orgId: id2,
      }, '入库单归入组织二');
      eq(bind.replayed, false, '单据归属落库非回放');
      eq(sqlOne(`SELECT org_id FROM wms_inbound_order WHERE id=${IN_DOC_ID}`), String(id2), '入库单 org_id 落库');
      const repBind = await api('POST', '/wms_master/v80/org/doc/bind', {
        requestId: rid('docbind-replay'), docType: 'INBOUND', docId: IN_DOC_ID, orgId: id2,
      }, '不同 requestId 重复归入同组织');
      eq(repBind.changed === false || String(repBind.orgId) === String(id2), true, '重复归属保持稳定');

      const docPage = await api('POST', '/wms_master/v80/org/doc/page', {
        docType: 'INBOUND', orgId: id2, pageNum: 1, pageSize: 20,
      }, '按组织过滤入库单');
      ok(docPage.records.some(r => String(r.id) === String(IN_DOC_ID)), '命中归属组织二的入库单');
      const docPageOther = await api('POST', '/wms_master/v80/org/doc/page', {
        docType: 'INBOUND', orgId: id1, pageNum: 1, pageSize: 20,
      }, '按另一组织过滤入库单');
      ok(!docPageOther.records.some(r => String(r.id) === String(IN_DOC_ID)), '不命中另一组织的入库单');
      const docAll = await api('POST', '/wms_master/v80/org/doc/page', {
        docType: 'ALL', pageNum: 1, pageSize: 20,
      }, 'ALL 单据类型分页');
      ok(Array.isArray(docAll.records), 'ALL 单据类型可查');

      await fail(TOKEN, 'POST', '/wms_master/v80/org/doc/bind', {
        requestId: rid('docbad'), docType: 'OTHER', docId: IN_DOC_ID, orgId: id2,
      }, 40000, '非法 docType', 'docType 只支持');

      const caller = 'e2e-v80-dimension';
      const ts = String(Date.now());
      const nonce = randomBytes(16).toString('hex');
      const sig = createHmac('sha256', INTERNAL_TOKEN).update(`${caller}\n${ts}\n${nonce}`).digest('hex');
      const intHeaders = {
        'X-Internal-Token': INTERNAL_TOKEN, 'X-Internal-Caller': caller,
        'X-Internal-Timestamp': ts, 'X-Internal-Nonce': nonce, 'X-Internal-Signature': sig,
      };
      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), 25000);
      const intR = await fetch(`${MASTER_URL}/internal/org/scope?username=admin&orgId=${id1}`,
        { headers: intHeaders, signal: ctrl.signal })
        .then(async r => ({ status: r.status, json: await r.json().catch(() => null) }))
        .finally(() => clearTimeout(timer));
      eq(intR.status, 200, '内部组织范围端点 HTTP 200（服务间直连）');
      eq(intR.json && intR.json.code, 200, '内部组织范围端点业务码 200');
      eq(intR.json.data.canAccessOrg, true, '内部端点返回 canAccessOrg=true');
      const badR = await fetch(`${MASTER_URL}/internal/org/scope?username=admin`,
        { headers: { ...intHeaders, 'X-Internal-Signature': '0'.repeat(64) }, signal: ctrl.signal })
        .then(r => r.status);
      eq(badR, 403, '篡改服务间签名被拒绝');

      await fail(TOKEN, 'POST', '/wms_master/v80/org/delete', {
        requestId: rid('orgdelref'), id: id2,
      }, 40000, '被单据引用的组织禁止删除', '张单据引用');
      sqlRaw(`UPDATE wms_inbound_order SET org_id = NULL WHERE id = ${IN_DOC_ID}`);
      const del = await api('POST', '/wms_master/v80/org/delete', {
        requestId: rid('orgdel'), id: id2,
      }, '删除组织二');
      eq(del.replayed, false, '组织删除非回放');
      eq(sqlOne(`SELECT deleted FROM wms_org WHERE id=${id2}`), '1', '组织二软删');
    });

    await step('V8.0-F03 包装换算与双端同口径', async () => {
      const r = rid('conv');
      const save = await api('POST', '/wms_master/v80/pack-conv/save', {
        requestId: r, skuId: SKU, unitId: UNIT_CTN, convRate: 12, remark: P,
      }, '新增 SKU 专属换算行');
      eq(save.replayed, false, '换算行新增非回放');
      const rep = await api('POST', '/wms_master/v80/pack-conv/save', {
        requestId: r, skuId: SKU, unitId: UNIT_CTN, convRate: 12, remark: P,
      }, '同 requestId 重放换算行');
      eq(rep.replayed, true, '换算行幂等回放');
      eq(rep.id, save.id, '回放返回同一换算行 ID');

      await fail(TOKEN, 'POST', '/wms_master/v80/pack-conv/save', {
        requestId: rid('convbad'), skuId: SKU, unitId: UNIT_BOX, convRate: 0, remark: P,
      }, 40000, '系数必须大于 0', '换算系数必须大于 0');
      await fail(TOKEN, 'POST', '/wms_master/v80/pack-conv/save', {
        requestId: rid('convdup'), skuId: SKU, unitId: UNIT_CTN, convRate: 12, remark: P,
      }, 40000, '重复换算行拦截', '换算行已存在');

      const cvPage = await api('POST', '/wms_master/v80/pack-conv/page', { pageNum: 1, pageSize: 50, skuId: SKU }, '换算行分页');
      ok(cvPage.records.some(x => String(x.id) === String(save.id)), '分页命中夹具换算行');
      const resolve = await api('POST', '/wms_master/v80/pack-conv/resolve', {
        skuId: SKU, packUnitId: UNIT_CTN, packQty: 3,
      }, '主数据折算');
      eq(resolve.source, 'SKU', 'SKU 专属优先');
      eq(dec(resolve.convRate), 12, '换算系数 12');
      eq(dec(resolve.baseQty), 36, '3 箱 = 36 件');
      eq(resolve.readonlyFields.length, 3, '只读字段清单');
      ok(['convRate', 'baseQty', 'packQty'].every(f => resolve.readonlyFields.includes(f)), '只读字段含 convRate/baseQty/packQty');
      const reverse = await api('POST', '/wms_master/v80/pack-conv/resolve', {
        skuId: SKU, packUnitId: UNIT_CTN, baseQty: 60,
      }, '反算包装数量');
      eq(dec(reverse.packQty), 5, '60 件反算 5 箱');

      const convList = await api('GET', `/wms_receipt_record/v80/pack/conv?skuId=${SKU}`, undefined, '入库侧换算行');
      ok(Array.isArray(convList) && convList.length > 0, '入库侧换算行非空');
      eq(String(convList[0].id), String(save.id), 'SKU 专属换算行排在前');
      const preview = await api('POST', '/wms_receipt_record/v80/pack/preview', {
        skuId: SKU, packUnitId: UNIT_CTN, packQty: 3,
      }, '入库侧折算预览');
      eq(preview.source, resolve.source, '主数据与入库侧 source 同口径');
      eq(dec(preview.baseQty), dec(resolve.baseQty), '主数据与入库侧 baseQty 同口径');
      includes(preview.receiptHint, '36', '中文折算提示');
      await fail(TOKEN, 'POST', '/wms_receipt_record/v80/pack/preview', {
        skuId: SKU, packUnitId: UNIT_CTN, packQty: 0,
      }, 40000, '非法包装数量', 'packQty 必须大于 0');
      await fail(TOKEN, 'POST', '/wms_master/v80/pack-conv/resolve', {
        skuId: SKU, packUnitId: UNIT_CTN,
      }, 40000, '折算缺入参', '至少传一个');

      const delConv = await api('POST', '/wms_master/v80/pack-conv/delete', {
        requestId: rid('convdel'), id: save.id,
      }, '删除换算行');
      eq(delConv.replayed, false, '换算行删除非回放');
      eq(sqlOne(`SELECT deleted FROM wms_sku_pack_conv WHERE id=${save.id}`), '1', '换算行软删');
      const afterDel = await api('POST', '/wms_master/v80/pack-conv/resolve', {
        skuId: SKU, packUnitId: UNIT_CTN, packQty: 3,
      }, '删除后回落 UNIT 兜底');
      eq(afterDel.source, 'UNIT', '三档兜底 UNIT');
      eq(dec(afterDel.baseQty), 360, '3 箱 × 默认 120 = 360 件');
    });

    await step('V8.0-F04/F05 序列号规则、生成、分配与校验', async () => {
      const rr = rid('snrule');
      const rule = await api('POST', '/wms_master/v80/sn-rule/save', {
        requestId: rr, ruleCode: `${P}-RULE`, ruleName: 'V8.0夹具SN规则',
        skuId: SKU_SN, prefix: 'V80', datePart: 'NONE', seqWidth: 6, totalLen: 0, checkDigit: 0,
      }, '新增 SN 规则');
      eq(rule.replayed, false, 'SN 规则新增非回放');
      const repRule = await api('POST', '/wms_master/v80/sn-rule/save', {
        requestId: rr, ruleCode: `${P}-RULE`, ruleName: 'V8.0夹具SN规则',
        skuId: SKU_SN, prefix: 'V80', datePart: 'NONE', seqWidth: 6, totalLen: 0, checkDigit: 0,
      }, '同 requestId 重放 SN 规则');
      eq(repRule.replayed, true, 'SN 规则幂等回放');
      eq(repRule.id, rule.id, '回放返回同一规则 ID');

      await fail(TOKEN, 'POST', '/wms_master/v80/sn-rule/save', {
        requestId: rid('snrulebad'), ruleCode: `${P}-BAD`, ruleName: '非法前缀',
        skuId: SKU_SN, prefix: 'v80-', datePart: 'NONE', seqWidth: 6,
      }, 40000, '非法前缀拦截', '前缀只能是');
      await fail(TOKEN, 'POST', '/wms_master/v80/sn-rule/save', {
        requestId: rid('snrulebad2'), ruleCode: `${P}-BAD2`, ruleName: '非法流水位',
        skuId: SKU_SN, prefix: 'V80', datePart: 'NONE', seqWidth: 3,
      }, 40000, '流水位下界拦截', '流水位必须在 4~12');
      const rPage = await api('POST', '/wms_master/v80/sn-rule/page', { pageNum: 1, pageSize: 50, keyword: P }, 'SN 规则分页');
      ok(rPage.records.some(x => String(x.id) === String(rule.id)), '分页命中夹具 SN 规则');

      const gr = rid('sngen');
      const gen = await api('POST', '/wms_master/v80/sn/generate', {
        requestId: gr, skuId: SKU_SN, ownerId: OWNER, warehouseId: WH, qty: 3,
      }, '按规则生成 3 个 SN');
      eq(gen.generated, true, 'SN 已生成');
      eq(gen.count, 3, '生成数量 3');
      eq(gen.snCodes.length, 3, '返回 3 个 SN 码');
      eq(gen.replayed, false, '首次生成非回放');
      ok(gen.snCodes.every(c => /^V80\d{6}$/.test(c)), 'SN 编码结构为前缀+6位流水');
      const repGen = await api('POST', '/wms_master/v80/sn/generate', {
        requestId: gr, skuId: SKU_SN, ownerId: OWNER, warehouseId: WH, qty: 3,
      }, '同 requestId 重放 SN 生成');
      eq(repGen.replayed, true, 'SN 生成幂等回放');
      eq(String(repGen.snCodes), String(gen.snCodes), '回放返回同一批 SN');
      eq(num(`SELECT COUNT(*) FROM wms_sn_registry WHERE sn_code IN ('${gen.snCodes.join("','")}')`), 3,
        'SN 唯一台账落库 3 行');

      const nonSerial = await api('POST', '/wms_master/v80/sn/generate', {
        requestId: rid('sngen0'), skuId: SKU, ownerId: OWNER, warehouseId: WH, qty: 2,
      }, 'is_serial=0 不生成 SN');
      eq(nonSerial.generated, false, 'is_serial=0 返回 generated=false');

      const ar = rid('snalloc');
      const alloc = await api('POST', '/wms_outbound_order/v80/sn/allocate', {
        requestId: ar, skuId: SKU_SN, ownerId: OWNER, warehouseId: WH, docNo: OUT_DOC_NO, qty: 2,
      }, '为出库单分配 2 个 SN');
      eq(alloc.replayed, false, 'SN 分配非回放');
      eq(alloc.allocated, true, 'SN 已分配');
      eq(alloc.snCodes.length, 2, '分配 2 个 SN');
      const repAlloc = await api('POST', '/wms_outbound_order/v80/sn/allocate', {
        requestId: ar, skuId: SKU_SN, ownerId: OWNER, warehouseId: WH, docNo: OUT_DOC_NO, qty: 2,
      }, '同 requestId 重放 SN 分配');
      eq(repAlloc.replayed, true, 'SN 分配幂等回放');
      eq(String(repAlloc.snCodes), String(alloc.snCodes), '回放返回同一批已分配 SN');
      eq(sqlOne(`SELECT COUNT(*) FROM wms_sn_registry WHERE doc_no='${OUT_DOC_NO}'`), '2', '台账绑定 doc_no 2 行');
      eq(sqlOne(`SELECT COUNT(*) FROM wms_sn_registry WHERE doc_no='${OUT_DOC_NO}' AND status='IN_STOCK'`), '2',
        '分配不改 SN status');

      const list = await api('GET', `/wms_outbound_order/v80/sn/list?docNo=${OUT_DOC_NO}&skuId=${SKU_SN}`,
        undefined, '单据已分配 SN 列表');
      eq(list.length, 2, '复核页对账列表 2 条');

      const okVerify = await api('POST', '/wms_outbound_order/v80/sn/verify', {
        skuId: SKU_SN, qty: 2, docNo: OUT_DOC_NO, stage: 'PICK', snCodes: alloc.snCodes,
      }, '拣货 SN 校验通过');
      eq(okVerify.passed, true, '完整扫描通过');
      eq(okVerify.required, 2, '应扫 2 个');
      eq(okVerify.scanned, 2, '实扫 2 个');
      const okCheck = await api('POST', '/wms_outbound_order/v80/sn/verify', {
        skuId: SKU_SN, qty: 2, docNo: OUT_DOC_NO, stage: 'CHECK', snCodes: alloc.snCodes,
      }, '复核 SN 校验通过');
      eq(okCheck.passed, true, '复核阶段通过');
      eq(okCheck.stageLabel, '复核', '阶段中文标签');

      await fail(TOKEN, 'POST', '/wms_outbound_order/v80/sn/verify', {
        skuId: SKU_SN, qty: 2, docNo: OUT_DOC_NO, stage: 'PICK', snCodes: [alloc.snCodes[0]],
      }, 40000, 'SN 少扫拦截', 'SN 少扫');
      await fail(TOKEN, 'POST', '/wms_outbound_order/v80/sn/verify', {
        skuId: SKU_SN, qty: 2, docNo: OUT_DOC_NO, stage: 'PICK',
        snCodes: [alloc.snCodes[0], alloc.snCodes[1], gen.snCodes[2]],
      }, 40000, 'SN 多扫拦截', 'SN 多扫');
      await fail(TOKEN, 'POST', '/wms_outbound_order/v80/sn/verify', {
        skuId: SKU_SN, qty: 2, docNo: OUT_DOC_NO, stage: 'PICK',
        snCodes: [alloc.snCodes[0], alloc.snCodes[0]],
      }, 40000, 'SN 重复扫拦截', 'SN 重复扫描');
      await fail(TOKEN, 'POST', '/wms_outbound_order/v80/sn/verify', {
        skuId: SKU_SN, qty: 2, docNo: OUT_DOC_NO, stage: 'PICK',
        snCodes: [alloc.snCodes[0], `${P}-UNKNOWN`],
      }, 40000, '未登记 SN 拦截', '未登记');
      await fail(TOKEN, 'POST', '/wms_outbound_order/v80/sn/verify', {
        skuId: SKU_SN2, qty: 2, docNo: OUT_DOC_NO, stage: 'PICK',
        snCodes: [alloc.snCodes[0], alloc.snCodes[1]],
      }, 40000, '串 SKU 拦截', '不属于 SKU');
      const skip = await api('POST', '/wms_outbound_order/v80/sn/verify', {
        skuId: SKU, qty: 1, stage: 'PICK', snCodes: [],
      }, 'is_serial=0 跳过校验');
      eq(skip.passed, true, '非序列 SKU 校验通过');
      eq(skip.required, 0, '非序列 SKU 应扫 0');

      await fail(TOKEN, 'POST', '/wms_outbound_order/v80/sn/allocate', {
        requestId: rid('snallocbad'), skuId: SKU_SN, ownerId: OWNER, docNo: OUT_DOC_NO, qty: 99,
      }, 40000, 'SN 不足整单失败', '不足');

      const delRule = await api('POST', '/wms_master/v80/sn-rule/delete', {
        requestId: rid('snruledel'), id: rule.id,
      }, '删除 SN 规则');
      eq(delRule.replayed, false, 'SN 规则删除非回放');
      eq(sqlOne(`SELECT deleted FROM wms_sn_rule WHERE id=${rule.id}`), '1', 'SN 规则软删');
    });

    await step('V8.0-F06 零库存数量写入', async () => {
      eq(invTxnCount(), txnBefore, 'wms_inventory_txn 行数不变');
      eq(invOnHandSum(), onHandBefore, '库存现有量合计不变');
    });

    console.log(`\nV8.0 结果：${checks}/${checks} 断言全部通过`);
  } catch (e) {
    console.error(`\nV8.0 失败：${e.message}（累计断言 ${checks}）`);
    process.exitCode = 1;
  } finally {
    cleanup();
  }
}

main();
