#!/usr/bin/env node
/**
 * WMS V8.0 / V8.1 / V8.2 前端页面交互端到端验证（沿用 V7.1 示范口径，自建自清）。
 *
 * 真浏览器打开 /v80/org、/v80/pack-conv、/v80/sn-rule、/v81/trace、
 * /v82/stocktake-diff、/v82/stocktake-reason 六页，走通三域核心闭环：
 *   V8.0：新增组织、新增 SKU 专属换算行与折算、新增 SN 规则与生成/分配/校验；
 *   V8.1：按入库单号查询只读单据级链路；
 *   V8.2：生成差异行、打原因码、按原因分布查看、提交审核、原因码新增与停用。
 * 夹具前缀 `V8UI-<run>`，自建 UI_TOKEN，不删调用方 TOKEN。
 *
 * 运行前：TOKEN=... node scripts/e2e-v80-ui.mjs
 */
import { spawn, execFileSync } from 'node:child_process';
import { existsSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { resolve } from 'node:path';
import { randomBytes } from 'node:crypto';

const APP = process.env.APP_URL || 'http://127.0.0.1:9040';
const TOKEN = process.env.TOKEN;
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
const INV_DB = process.env.INV_DB || 'wms_inventory';
const RUN = randomBytes(3).toString('hex');
const P = `V8UI-${RUN}`;
const UI_TOKEN = `v8ui-${RUN}`;

const WH = 830001, OWNER = 830001, ZONE = 830001, LOC = 830001;
const SKU = 830001, INV_ID = 8300001, STOCKTAKE_ID = 8300001, STOCKTAKE_ITEM_ID = 8300001;
const IN_ORDER_ID = 8300001, IN_ITEM_ID = 8300001;
const IN_ORDER_NO = `${P}-IN`;
const ORG_CODE = `V8U${RUN.toUpperCase()}`;
const CONV_CODE = `V8U${RUN.toUpperCase()}`;
const SN_RULE_CODE = `V8USN${RUN.toUpperCase()}`;
const REASON_CODE = `V8UR${RUN.toUpperCase()}`;
const PACK_UNIT_ID = 600302; // PU-BOX 盒
const BROWSERS = [
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
];
const browser = BROWSERS.find((p) => existsSync(p));
if (!browser) { console.error('未找到 Chrome / Edge'); process.exit(2); }
if (!TOKEN) { console.error('缺少 TOKEN（sys_session 中的有效管理员会话）'); process.exit(2); }

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const profileDir = resolve(tmpdir(), `v8ui-${Date.now()}`);
let child = null, ws = null, checks = 0, send = null;

function ok(cond, msg) {
  checks++;
  if (!cond) throw new Error(`断言失败 #${checks}：${msg}`);
  console.log(`  PASS  ${msg}`);
}
function qualifyInv(query) {
  let out = String(query);
  for (const t of ['wms_inventory_txn', 'wms_inventory', 'wms_inventory_lock',
    'wms_stocktake_item', 'wms_stocktake_order', 'wms_request_log']) {
    out = out.replace(new RegExp(`(?<![\\w.])${t}(?![\\w.])`, 'g'), `${INV_DB}.${t}`);
  }
  return out;
}
function execSql(q, raw) {
  try {
    return execFileSync(MYSQL_BIN,
      ['-u' + DB_USER, '-p' + DB_PASS, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
        '-e', raw ? q : qualifyInv(q), DB_NAME],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 32 * 1024 * 1024 })
      .replace(/\r/g, '').split(/\r?\n/).map((x) => x.trim()).filter(Boolean);
  } catch (e) {
    const detail = String(e.stderr || e.message || '')
      .split('\n').filter((l) => l && !l.includes('Using a password')).slice(0, 4).join(' | ');
    throw new Error(`SQL 失败：${detail}\n${q.slice(0, 240)}`);
  }
}
const sql = (q) => execSql(q, false);
const sqlRaw = (q) => execSql(q, true);
const sqlExec = (q, raw) => { try { execSql(q, raw); } catch { /* ignore */ } };
const sqlOne = (q) => { const r = sql(q); return r.length ? r[0] : ''; };
const num = (q) => Number(sqlOne(q) || 0);

function cleanup() {
  sqlExec(`DELETE FROM wms_stocktake_diff WHERE stocktake_id = ${STOCKTAKE_ID}`);
  sqlExec(`DELETE FROM sys_flow_task WHERE flow_code='wms_stocktake_diff' AND biz_id IN (SELECT id FROM wms_stocktake_diff WHERE stocktake_id=${STOCKTAKE_ID})`);
  sqlExec(`DELETE FROM wms_stocktake_diff_reason WHERE reason_code = '${REASON_CODE}'`);
  sqlExec(`DELETE FROM wms_sku_pack_conv WHERE sku_id = ${SKU}`);
  sqlExec(`DELETE FROM wms_sn_rule WHERE rule_code = '${SN_RULE_CODE}'`);
  sqlExec(`DELETE FROM wms_sn_registry WHERE sku_id = ${SKU}`);
  sqlExec(`DELETE FROM wms_org WHERE org_code = '${ORG_CODE}'`);
  sqlExec(`DELETE FROM wms_inbound_order_item WHERE order_id = ${IN_ORDER_ID}`);
  sqlExec(`DELETE FROM wms_inbound_order WHERE id = ${IN_ORDER_ID}`);
  sqlExec(`DELETE FROM wms_sku WHERE id = ${SKU}`);
  sqlExec(`DELETE FROM wms_location WHERE id = ${LOC}`);
  sqlExec(`DELETE FROM wms_owner WHERE id = ${OWNER}`);
  sqlExec(`DELETE FROM wms_warehouse WHERE id = ${WH}`);
  sqlExec(`DELETE FROM wms_request_log WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v8ui-%'`);
  sqlExec(`DELETE FROM sys_session WHERE token = '${UI_TOKEN}'`, true);
  sqlExec(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR ref_order_no LIKE '${P}%'`);
  sqlExec(`DELETE FROM wms_inventory_lock WHERE ref_order_no LIKE '${P}%'`);
  sqlExec(`DELETE FROM wms_stocktake_item WHERE stocktake_id = ${STOCKTAKE_ID}`);
  sqlExec(`DELETE FROM wms_stocktake_order WHERE id = ${STOCKTAKE_ID}`);
  sqlExec(`DELETE FROM wms_inventory WHERE id = ${INV_ID}`);
  sqlExec(`DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v8ui-%'`, true);
}

function fixture() {
  cleanup();
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${UI_TOKEN}', 'admin', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  sql(`INSERT INTO wms_warehouse (id, warehouse_code, warehouse_name, status, deleted)
       VALUES (${WH}, '${P}-WH', 'V8 UI 夹具仓', 1, 0)`);
  sql(`INSERT INTO wms_owner (id, owner_code, owner_name, status, deleted)
       VALUES (${OWNER}, '${P}-OWNER', 'V8 UI 夹具货主', 1, 0)`);
  sql(`INSERT INTO wms_sku (id, sku_code, sku_name, spec, unit, is_batch, is_serial, status, deleted)
       VALUES (${SKU}, '${P}-SKU', 'V8 UI SKU', '件', '件', 0, 1, 1, 0)`);
  sql(`INSERT INTO wms_location (id, warehouse_id, zone_id, location_code, location_type, status, deleted)
       VALUES (${LOC}, ${WH}, ${ZONE}, '${P}-LOC', '横梁', 1, 0)`);
  sql(`INSERT INTO wms_inbound_order (id, order_no, order_type, warehouse_id, owner_id, status, deleted)
       VALUES (${IN_ORDER_ID}, '${IN_ORDER_NO}', 'PURCHASE', ${WH}, ${OWNER}, 'RECEIVED', 0)`);
  sql(`INSERT INTO wms_inbound_order_item (id, order_id, line_no, sku_id, batch_no, expected_qty, received_qty, status, deleted)
       VALUES (${IN_ITEM_ID}, ${IN_ORDER_ID}, 1, ${SKU}, '${P}-B1', 20, 20, 'RECEIVED', 0)`);
  sql(`INSERT INTO wms_inventory (id, warehouse_id, owner_id, sku_id, location_id, batch_no,
       qty_on_hand, qty_allocated, qty_locked, deleted)
       VALUES (${INV_ID}, ${WH}, ${OWNER}, ${SKU}, ${LOC}, '${P}-B1', 20, 0, 0, 0)`);
  sql(`INSERT INTO wms_stocktake_order (id, stocktake_no, warehouse_id, status, deleted)
       VALUES (${STOCKTAKE_ID}, '${P}-ST', ${WH}, 'FROZEN', 0)`);
  sql(`INSERT INTO wms_stocktake_item (id, stocktake_id, inventory_id, sku_id, location_id, batch_no,
       system_qty, counted_qty, status, deleted)
       VALUES (${STOCKTAKE_ITEM_ID}, ${STOCKTAKE_ID}, ${INV_ID}, ${SKU}, ${LOC}, '${P}-B1', 20, 23, 'COUNTED', 0)`);
}

async function freePort() {
  const net = await import('node:net');
  return new Promise((res) => {
    const srv = net.createServer();
    srv.listen(0, '127.0.0.1', () => { const p = srv.address().port; srv.close(() => res(p)); });
  });
}
function shutdown(code) {
  try { if (child) child.kill(); } catch { /* ignore */ }
  try { if (ws) ws.close(); } catch { /* ignore */ }
  try { rmSync(profileDir, { recursive: true, force: true }); } catch { /* ignore */ }
  process.exit(code);
}
async function evaluate(expression) {
  const r = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
  if (r.exceptionDetails) throw new Error(`页面脚本异常：${r.exceptionDetails.text}`);
  return r.result.value;
}
async function waitFor(expr, label, timeout = 25000) {
  const end = Date.now() + timeout;
  while (Date.now() < end) {
    if (await evaluate(`Boolean(${expr})`)) return true;
    await sleep(250);
  }
  throw new Error(`等待超时：${label}`);
}
async function navigate(path, marker) {
  await send('Page.navigate', { url: APP.replace(/\/+$/, '') + '/#' + path });
  await waitFor(`document.body && document.body.innerText.includes(${JSON.stringify(marker)})`, `页面 ${path} 加载`);
  await sleep(900);
}
async function clickButton(label, scope = 'body') {
  const r = await evaluate(`(() => {
    const scopeSel = ${JSON.stringify(scope)};
    const roots = scopeSel === 'body' ? [document.body]
      : [...document.querySelectorAll(scopeSel)].filter(x => x.getClientRects().length > 0);
    for (const root of roots) {
      const b = [...root.querySelectorAll('button')].find(x =>
        (x.innerText || '').trim() === ${JSON.stringify(label)} && x.getClientRects().length > 0);
      if (b) { b.click(); return 'ok'; }
    }
    return 'notfound';
  })()`);
  ok(r === 'ok', `点击按钮「${label}」（${r}）`);
  await sleep(550);
}
async function clickRowButton(rowText, label) {
  const r = await evaluate(`(() => {
    const row = [...document.querySelectorAll('.el-table__row')].find(x =>
      x.getClientRects().length > 0 && (x.innerText || '').includes(${JSON.stringify(rowText)}));
    if (!row) return 'norow';
    const b = [...row.querySelectorAll('button')].find(x => (x.innerText || '').trim() === ${JSON.stringify(label)});
    if (!b) return 'nobtn';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `在包含「${rowText}」的行点击「${label}」（${r}）`);
  await sleep(550);
}
async function setCompData(compName, values) {
  const r = await evaluate(`(() => {
    let hit = null;
    const walk = (vm) => {
      if (!vm || hit) return;
      if ((vm.$options && vm.$options.name) === ${JSON.stringify(compName)}) hit = vm;
      (vm.$children || []).forEach(walk);
    };
    walk(document.querySelector('#app').__vue__);
    if (!hit) return 'nocomp';
    const patch = (obj, src) => Object.entries(src).forEach(([k, v]) => {
      if (v && typeof v === 'object' && !Array.isArray(v) && obj[k] && typeof obj[k] === 'object') patch(obj[k], v);
      else hit.$set(obj, k, v);
    });
    patch(hit, ${JSON.stringify(values)});
    return 'ok';
  })()`);
  ok(r === 'ok', `${compName} 表单已填写（${r}）`);
  await sleep(250);
}
async function callComp(compName, method) {
  const r = await evaluate(`(() => {
    let hit = null;
    const walk = (vm) => {
      if (!vm || hit) return;
      if ((vm.$options && vm.$options.name) === ${JSON.stringify(compName)}) hit = vm;
      (vm.$children || []).forEach(walk);
    };
    walk(document.querySelector('#app').__vue__);
    if (!hit || typeof hit[${JSON.stringify(method)}] !== 'function') return 'nomethod';
    hit[${JSON.stringify(method)}]();
    return 'ok';
  })()`);
  ok(r === 'ok', `调用 ${compName}.${method}（${r}）`);
  await sleep(600);
}
async function waitToast(part, label) {
  const end = Date.now() + 12000;
  while (Date.now() < end) {
    const t = await evaluate('(document.body.innerText || "")');
    if (t.includes(part)) { ok(true, label); return; }
    await sleep(250);
  }
  ok(false, label + '（未看到提示「' + part + '」）');
}
function eqDb(expect, query, label) {
  const actual = sqlOne(query);
  const numEq = Number.isFinite(Number(actual)) && Number.isFinite(Number(expect))
    && String(actual).trim() !== '' && String(expect).trim() !== '';
  ok(numEq ? Number(actual) === Number(expect) : String(actual) === String(expect),
    `${label}（期望 ${expect}，实际 ${actual}）`);
}

async function startBrowser() {
  const debugPort = await freePort();
  child = spawn(browser, [
    '--headless=new', `--remote-debugging-port=${debugPort}`,
    `--user-data-dir=${profileDir}`, '--no-first-run', '--disable-gpu', '--disable-dev-shm-usage',
    '--window-size=1440,900', 'about:blank',
  ], { stdio: 'ignore' });
  const targets = await (async () => {
    for (let i = 0; i < 150; i++) {
      try {
        const r = await fetch(`http://127.0.0.1:${debugPort}/json/list`);
        const j = await r.json();
        const page = j.find((t) => t.type === 'page');
        if (page) return page;
      } catch { /* 等待浏览器就绪 */ }
      await sleep(250);
    }
    throw new Error('无法连接 Chrome DevTools');
  })();
  ws = new WebSocket(targets.webSocketDebuggerUrl);
  await new Promise((res, rej) => { ws.onopen = res; ws.onerror = () => rej(new Error('WebSocket 连接失败')); });
  let seq = 0;
  const pending = new Map();
  ws.onmessage = (ev) => {
    const m = JSON.parse(ev.data);
    if (m.id && pending.has(m.id)) {
      const p = pending.get(m.id); pending.delete(m.id);
      m.error ? p.reject(new Error(m.error.message)) : p.resolve(m.result);
    }
  };
  send = (method, params = {}) => new Promise((resolve, reject) => {
    const id = ++seq;
    pending.set(id, { resolve, reject });
    ws.send(JSON.stringify({ id, method, params }));
  });
  await send('Page.enable');
  await send('Runtime.enable');
  await send('Page.addScriptToEvaluateOnNewDocument', {
    source: `try { localStorage.setItem('token', ${JSON.stringify(UI_TOKEN)});
      localStorage.setItem('username', 'admin');
      localStorage.setItem('perms', JSON.stringify(['*:*:*'])); } catch (e) {}`,
  });
}

async function mainRun() {
  console.log(`V8.0/V8.1/V8.2 UI e2e START run=${RUN}`);
  fixture();
  const txnBefore = num(`SELECT COUNT(*) FROM wms_inventory_txn`);
  await startBrowser();

  // ---- V8.0 页面一：组织主数据 ----
  await navigate('/v80/org', '组织主数据（多组织收口）');
  await clickButton('新增组织');
  await setCompData('V80MasterOrg', {
    form: { orgCode: ORG_CODE, orgName: 'V8 UI 组织', orgType: 'OPERATION', status: 1, remark: 'V8 UI e2e' }
  });
  await clickButton('保存');
  await waitToast('组织已保存', '组织新增成功提示');
  eqDb('1', `SELECT COUNT(*) FROM wms_org WHERE org_code='${ORG_CODE}'`, '组织落库 1 行');
  await clickButton('查询');
  await clickButton('重置');
  ok((await evaluate('document.body.innerText')).includes(ORG_CODE), '组织列表刷新可见新组织');

  // ---- V8.0 页面二：包装换算 ----
  await navigate('/v80/pack-conv', '包装单位换算（列转行）');
  await clickButton('新增换算行');
  await setCompData('V80MasterPackConv', {
    form: { skuId: SKU, unitId: PACK_UNIT_ID, convRate: '12', status: 1, remark: 'V8 UI 换算' }
  });
  await clickButton('保存');
  await waitToast('换算行已保存', '换算行保存提示');
  eqDb('12', `SELECT conv_rate FROM wms_sku_pack_conv WHERE sku_id=${SKU} AND unit_id=${PACK_UNIT_ID}`,
    'SKU 专属换算系数 12 落库');
  await setCompData('V80MasterPackConv', {
    calc: { skuId: SKU, packUnitId: PACK_UNIT_ID, packQty: '2' }
  });
  await clickButton('折算');
  await waitFor(`document.body.innerText.includes('主数据 resolve')`, '折算结果展示');
  ok((await evaluate('document.body.innerText')).includes('24'), '折算结果 2 盒 × 12 = 24 件');

  // ---- V8.0 页面三：序列号规则与分配 ----
  await navigate('/v80/sn-rule', '序列号规则与分配');
  await clickButton('新增规则');
  await setCompData('V80MasterSnRule', {
    form: { ruleCode: SN_RULE_CODE, ruleName: 'V8 UI SN 规则', skuId: SKU,
      prefix: 'V8U', datePart: 'YYMMDD', seqWidth: '6', totalLen: '0', checkDigit: 0, status: 1 }
  });
  await clickButton('保存');
  await waitToast('SN 规则已保存', 'SN 规则保存提示');
  eqDb('1', `SELECT COUNT(*) FROM wms_sn_rule WHERE rule_code='${SN_RULE_CODE}'`, 'SN 规则落库 1 行');
  await setCompData('V80MasterSnRule', {
    gen: { skuId: SKU, ruleCode: SN_RULE_CODE, ownerId: OWNER, warehouseId: WH, qty: '2', docNo: IN_ORDER_NO, batchNo: `${P}-B1` },
    alloc: { docNo: IN_ORDER_NO, skuId: SKU, ownerId: OWNER, warehouseId: WH, qty: '2' }
  });
  await clickButton('生成 SN');
  await waitToast('已生成 2 个 SN', 'SN 生成提示');
  eqDb('2', `SELECT COUNT(*) FROM wms_sn_registry WHERE sku_id=${SKU}`, 'SN 台账新增 2 条');
  await clickButton('分配 SN');
  await waitToast('已分配 2 个 SN', 'SN 分配提示');
  await clickButton('带入已分配 SN');
  await waitToast('已带入 2 个已分配 SN', '带入 SN 提示');
  await clickButton('执行 SN 校验');
  await waitToast('SN 校验通过', 'SN 校验通过提示');
  eqDb(String(txnBefore), 'SELECT COUNT(*) FROM wms_inventory_txn', 'SN 生成/分配/校验零库存数量写入');

  // ---- V8.1 页面四：单据级追溯 ----
  await navigate('/v81/trace', '单据级全链路追溯');
  await setCompData('V81TraceIndex', {
    q: { orderType: 'INBOUND', orderNo: IN_ORDER_NO, windowDays: 90, maxNodes: 500 }
  });
  await clickButton('查询链路');
  await waitFor(`document.body.innerText.includes('节点明细')`, '链路节点明细展示');
  ok((await evaluate('document.body.innerText')).includes(IN_ORDER_NO), '链路回显入库单号');
  eqDb(String(txnBefore), 'SELECT COUNT(*) FROM wms_inventory_txn', 'V8.1 链路查询零库存写入');

  // ---- V8.2 页面五：盘点差异审核 ----
  await navigate('/v82/stocktake-diff', '盘点差异审核闭环');
  await setCompData('V82StocktakeDiff', { op: { stocktakeId: STOCKTAKE_ID } });
  await clickButton('生成/刷新差异行');
  await waitToast('生成差异行 1 条', '差异行生成提示');
  eqDb('1', `SELECT COUNT(*) FROM wms_stocktake_diff WHERE stocktake_id=${STOCKTAKE_ID}`, '差异行落库 1 行');
  eqDb('NEW', `SELECT diff_status FROM wms_stocktake_diff WHERE stocktake_id=${STOCKTAKE_ID}`, '差异行初始状态 NEW');
  await clickRowButton(`${P}-SKU`, '打原因码');
  await setCompData('V82StocktakeDiff', { form: { reasonCode: 'COUNT_ERR', remark: 'V8 UI 归类' } });
  await clickButton('保存原因码');
  await waitToast('已归类 1 条差异', '原因码归类提示');
  eqDb('REASONED', `SELECT diff_status FROM wms_stocktake_diff WHERE stocktake_id=${STOCKTAKE_ID}`, '状态 REASONED');
  await callComp('V82StocktakeDiff', 'loadDimension');
  await waitFor(`document.body.innerText.includes('按原因分布查看')`, '原因分布区加载');
  await clickButton('按原因分布查看');
  await waitFor(`document.body.innerText.includes('差异率')`, '差异率与原因分布展示');
  await clickButton('提交审核');
  await waitFor(`document.body.innerText.includes('确认提交')`, '提交审核确认弹窗');
  await clickButton('确定');
  await waitToast('已提交审核 1 条', '提交审核提示');
  eqDb('SUBMITTED', `SELECT diff_status FROM wms_stocktake_diff WHERE stocktake_id=${STOCKTAKE_ID}`, '状态 SUBMITTED');
  eqDb('1', `SELECT approval_status FROM wms_stocktake_diff WHERE stocktake_id=${STOCKTAKE_ID}`, '审批状态 1');
  eqDb(String(txnBefore), 'SELECT COUNT(*) FROM wms_inventory_txn', '审核提交阶段零库存写入');

  // ---- V8.2 页面六：差异原因码配置 ----
  await navigate('/v82/stocktake-reason', '差异原因码配置（列转行，零 DDL）');
  await clickButton('新增原因码');
  await setCompData('V82StocktakeReason', {
    form: { reasonCode: REASON_CODE, reasonName: 'V8 UI 原因码', diffDirection: 'BOTH',
      category: '作业', sortNo: 999, enabled: 1, remark: 'V8 UI e2e' }
  });
  await clickButton('保存');
  await waitToast('已新增原因码 ' + REASON_CODE, '原因码新增提示');
  eqDb('1', `SELECT enabled FROM wms_stocktake_diff_reason WHERE reason_code='${REASON_CODE}'`, '原因码启用落库');
  await setCompData('V82StocktakeReason', { q: { reasonCode: REASON_CODE, pageNum: 1 } });
  await clickButton('查询');
  await waitFor(`document.body.innerText.includes('${REASON_CODE}')`, '原因码筛选结果');
  await clickRowButton(REASON_CODE, '停用');
  await waitToast('已停用 ' + REASON_CODE, '原因码停用提示');
  eqDb('0', `SELECT enabled FROM wms_stocktake_diff_reason WHERE reason_code='${REASON_CODE}'`, '原因码已停用');

  console.log(`\nV8 UI 结果：${checks}/${checks} 断言全部通过`);
}

mainRun()
  .catch((e) => { console.error(`\nV8 UI 失败：${e.message}（累计断言 ${checks}）`); process.exitCode = 1; })
  .finally(() => { cleanup(); shutdown(process.exitCode || 0); });
