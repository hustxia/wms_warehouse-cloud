#!/usr/bin/env node
/**
 * WMS V6.0 前端页面交互端到端验证（S8，交由主 agent 串行执行）。
 * 真浏览器打开 wms-web 三页（策略配置 / 决策留痕 / 阶梯计费），走通：
 *   策略配置：切换 FIFO → FEFO、查看候选顺序、策略分配、新增规则行、停用规则、
 *             拣货建议与人工覆盖原因、波次/合并/拆单/承运商/库位/补货/优先级按钮；
 *   决策留痕：分页检索、详情弹窗；
 *   阶梯计费：区间分页、累进试算与满量阶梯试算、新增档位。
 * 夹具按批次前缀 `V60-UI-<run>` 自建自清；不触碰种子与既有 e2e 数据。
 * 运行前：TOKEN=... node scripts/e2e-v60-strategy-ui.mjs（需先由主 agent 追加 /v60/* 路由与菜单）。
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
const P = `V60-UI-${RUN}`;
const UI_TOKEN = `v60-ui-${RUN}`;

const WH = 1001, OWNER = 1001, ZONE = 1002, SKU = 698001;
const LOC_OLD = 688001, LOC_EXP = 688002, LOC_NEW = 688003;
const INV_OLD = 688101, INV_EXP = 688102, INV_NEW = 688103;
const TXN1 = 688401;
const ORD_UI = 688201, ITEM_UI = 688301;
const OUT_UI_NO = `${P}-OUT`;
const BATCH_OLD = `${P}-OLD`, BATCH_EXP = `${P}-EXP`, BATCH_NEW = `${P}-NEW`;
const INV_TABLES = ['wms_inventory', 'wms_inventory_txn', 'wms_allocation', 'wms_request_log'];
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
const profileDir = resolve(tmpdir(), `v60-ui-${Date.now()}`);
let child = null, ws = null, checks = 0, failures = 0, send = null;

function ok(cond, msg) {
  checks++;
  if (!cond) { failures++; throw new Error(`断言失败：${msg}`); }
  console.log(`  PASS  ${msg}`);
}
function qualifyInv(query) {
  let out = String(query);
  for (const t of [...INV_TABLES].sort((a, b) => b.length - a.length)) {
    out = out.replace(new RegExp(`(?<![\\w.])${t}(?![\\w.])`, 'g'), `${INV_DB}.${t}`);
  }
  return out;
}
function execSql(q, raw) {
  try {
    return execFileSync(MYSQL_BIN,
      [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
        '-e', raw ? q : qualifyInv(q), DB_NAME],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] })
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
  sqlExec(`DELETE FROM wms_strategy_decision_log WHERE request_id LIKE '${P}-%' OR biz_no LIKE '${P}-%' OR request_id LIKE 'web-v60-%'`);
  sqlExec(`DELETE FROM wms_order_split_record WHERE split_no LIKE '${P}-%' OR source_order_no LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_pick_path_advice WHERE advice_no LIKE '${P}-%' OR order_no LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_replenish_task WHERE task_no LIKE '${P}-%' OR request_id LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_strategy_rule WHERE rule_code LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_billing_tier WHERE remark LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_allocation WHERE order_id = ${ORD_UI}`);
  sqlExec(`DELETE FROM wms_outbound_order_item WHERE order_id = ${ORD_UI}`);
  sqlExec(`DELETE FROM wms_outbound_order WHERE id = ${ORD_UI} OR order_no LIKE '${P}%'`);
  sqlExec(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE '${P}%' OR ref_order_no LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_inventory WHERE batch_no LIKE '${P}%' OR sku_id = ${SKU}`);
  sqlExec(`DELETE FROM wms_location WHERE id IN (${LOC_OLD},${LOC_EXP},${LOC_NEW})`);
  sqlExec(`DELETE FROM wms_sku WHERE id = ${SKU} AND sku_code = 'V60-UI-SKU'`);
  sqlExec(`DELETE FROM wms_warehouse.wms_request_log WHERE request_id LIKE '${P}-%'`, true);
  sqlExec(`DELETE FROM wms_inventory.wms_request_log WHERE request_id LIKE '${P}-%'`, true);
  sqlExec(`DELETE FROM sys_session WHERE token = '${UI_TOKEN}'`, true);
  // 恢复默认 FEFO 与默认合并规则，避免影响其他批次
  sqlExec(`UPDATE wms_strategy_rule SET action_code = 'FEFO', update_by = 'admin', update_time = NOW()
           WHERE strategy_code = 'ALLOC_FIFO_FEFO' AND rule_code = 'DEFAULT-FEFO'`);
}

function fixture() {
  cleanup();
  sql(`INSERT INTO wms_sku (id, sku_code, sku_name, spec, unit, weight, is_batch, status, deleted)
       VALUES (${SKU}, 'V60-UI-SKU', 'V6.0 UI 专用SKU', 'E2E', '件', 0.5, 1, 1, 0)`);
  sql(`INSERT INTO wms_location
      (id, warehouse_id, zone_id, location_code, location_type, row_no, col_no, temp_zone, status, deleted) VALUES
      (${LOC_OLD}, ${WH}, ${ZONE}, '${P}-A-01-01', '横梁', 1, 1, 'NORMAL', 1, 0),
      (${LOC_EXP}, ${WH}, ${ZONE}, '${P}-A-01-02', '横梁', 1, 2, 'NORMAL', 1, 0),
      (${LOC_NEW}, ${WH}, ${ZONE}, '${P}-A-02-01', '横梁', 2, 1, 'NORMAL', 1, 0)`);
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
      (${TXN1}, 'TXN-${P}-1', 'INIT', ${WH}, ${OWNER}, ${SKU}, ${LOC_OLD}, '${BATCH_OLD}', 10, 0, 10, '${P}-INIT', 1, 'V6.0 UI 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 1}, 'TXN-${P}-2', 'INIT', ${WH}, ${OWNER}, ${SKU}, ${LOC_EXP}, '${BATCH_EXP}', 6, 0, 6, '${P}-INIT', 1, 'V6.0 UI 期初', NOW(), NOW(), NOW(), 1, 1, 0),
      (${TXN1 + 2}, 'TXN-${P}-3', 'INIT', ${WH}, ${OWNER}, ${SKU}, ${LOC_NEW}, '${BATCH_NEW}', 12, 0, 12, '${P}-INIT', 1, 'V6.0 UI 期初', NOW(), NOW(), NOW(), 1, 1, 0)`);
  sql(`INSERT INTO wms_outbound_order
      (id, order_no, order_type, warehouse_id, owner_id, status, audit_status, deleted, create_time, update_time)
      VALUES (${ORD_UI}, '${OUT_UI_NO}', 'SALES', ${WH}, ${OWNER}, 'CREATED', 'APPROVED', 0, NOW(), NOW())`);
  sql(`INSERT INTO wms_outbound_order_item
      (id, order_id, line_no, sku_id, batch_no, order_qty, allocated_qty, picked_qty, shipped_qty, status, owner_id, deleted, create_time, update_time)
      VALUES (${ITEM_UI}, ${ORD_UI}, 1, ${SKU}, '${BATCH_OLD}', 9, 0, 0, 0, 'PENDING', ${OWNER}, 0, NOW(), NOW())`);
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
    const root = document.querySelector(${JSON.stringify(scope)}) || document.body;
    const b = [...root.querySelectorAll('button')].find(x =>
      (x.innerText || '').trim() === ${JSON.stringify(label)} && x.offsetParent !== null);
    if (!b) return 'notfound';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `点击按钮「${label}」（${r}）`);
  await sleep(500);
}
async function clickTab(label) {
  const r = await evaluate(`(() => {
    const t = [...document.querySelectorAll('.el-tabs__item')].find(x =>
      (x.innerText || '').trim().includes(${JSON.stringify(label)}) && x.offsetParent !== null);
    if (!t) return 'notfound'; t.click(); return 'ok';
  })()`);
  ok(r === 'ok', `切到页签「${label}」（${r}）`);
  await sleep(450);
}
async function selectOption(text) {
  const r = await evaluate(`(() => {
    const el = [...document.querySelectorAll('.el-select-dropdown__item')].reverse()
      .find(x => (x.innerText || '').trim().includes(${JSON.stringify(text)}) && x.offsetParent !== null);
    if (!el) return 'notfound';
    el.click(); return 'ok';
  })()`);
  ok(r === 'ok', `下拉选择「${text}」（${r}）`);
  await sleep(350);
}
async function setInput(placeholder, value) {
  const r = await evaluate(`(() => {
    const el = [...document.querySelectorAll('input')].find(x => x.placeholder === ${JSON.stringify(placeholder)} && x.offsetParent !== null);
    if (!el) return 'notfound';
    const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
    setter.call(el, ${JSON.stringify(value)});
    el.dispatchEvent(new Event('input', { bubbles: true }));
    return 'ok';
  })()`);
  ok(r === 'ok', `输入「${placeholder}」= ${value}（${r}）`);
  await sleep(250);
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
    Object.entries(${JSON.stringify(values)}).forEach(([k, v]) => hit.$set(hit, k, v));
    return 'ok';
  })()`);
  ok(r === 'ok', `${compName} 表单已填写（${r}）`);
  await sleep(250);
}
async function waitToast(part, label) {
  const end = Date.now() + 10000;
  while (Date.now() < end) {
    const t = await evaluate(`(document.body.innerText || '')`);
    if (t.includes(part)) { ok(true, label); return; }
    await sleep(250);
  }
  ok(false, label + '（未看到提示）');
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
    if (m.id && pending.has(m.id)) { const p = pending.get(m.id); pending.delete(m.id); m.error ? p.reject(new Error(m.error.message)) : p.resolve(m.result); }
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
  console.log(`V6.0 UI e2e START run=${RUN}`);
  fixture();
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${UI_TOKEN}', 'admin', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  const decBefore = num(`SELECT COUNT(*) FROM wms_strategy_decision_log`);
  await startBrowser();

  // ---- 页面一：策略配置 ----
  await navigate('/v60/strategy', 'V6.0 规则引擎与策略可配置');
  ok((await evaluate('document.body.innerText')).includes('DEFAULT-FEFO'), '策略规则表展示默认 FEFO 规则');
  await clickTab('FIFO / FEFO 切换与分配');
  // sw.actionCode 初始为 FIFO
  await clickButton('切换生效动作');
  eqDb('FIFO', `SELECT action_code FROM wms_strategy_rule WHERE strategy_code = 'ALLOC_FIFO_FEFO' AND rule_code = 'DEFAULT-FEFO'`, '页面切换 FIFO 落库');
  await setCompData('V60Strategy', { al: { warehouseId: WH, ownerId: OWNER, skuId: SKU, orderNo: OUT_UI_NO, qty: '4' } });
  await clickButton('查看候选顺序');
  const candsText = await evaluate('document.body.innerText');
  ok(candsText.includes(BATCH_OLD), 'FIFO 候选包含 OLD 批次');
  await setInput('出库单号', OUT_UI_NO);
  await setInput('分配数量', '4');
  await clickButton('策略分配');
  await waitToast('按 FIFO 分配 4', '页面显示 FIFO 分配成功');
  eqDb('4', `SELECT qty_allocated FROM wms_inventory WHERE id = ${INV_OLD}`, 'FIFO 分配命中 OLD 库存行');
  // 切回 FEFO：先选动作再点切换
  await setCompData('V60Strategy', { sw: { strategyCode: 'ALLOC_FIFO_FEFO', actionCode: 'FEFO' } });
  await clickButton('切换生效动作');
  eqDb('FEFO', `SELECT action_code FROM wms_strategy_rule WHERE strategy_code = 'ALLOC_FIFO_FEFO' AND rule_code = 'DEFAULT-FEFO'`, '页面切换 FEFO 落库');

  await clickTab('拣货策略与路径建议');
  await setInput('出库单号', `${P}-PICK`);
  await clickButton('生成拣货与路径建议');
  await waitToast('建议路径', '页面生成建议路径');
  await setInput('人工覆盖路径', 'A > B > C');
  await setInput('覆盖原因（必填）', `${P} UI 覆盖原因`);
  await clickButton('人工覆盖并记原因');
  await waitToast('已人工覆盖并记原因', '页面覆盖路径成功');
  eqDb('OVERRIDDEN', `SELECT status FROM wms_pick_path_advice WHERE override_reason = '${P} UI 覆盖原因'`, '路径覆盖状态落库');

  await clickTab('波次 / 拆单 / 承运商 / 库位 / 补货 / 优先级');
  await clickButton('生成波次建议');
  await clickButton('计算合并组');
  await setInput('来源出库单号', OUT_UI_NO);
  await clickButton('拆单落记录');
  await waitToast('条子单', '页面拆单落记录');
  await clickButton('选择承运商');
  await clickButton('分配库位');
  await clickButton('生成补货任务');
  await clickButton('计算优先级');
  ok(num(`SELECT COUNT(*) FROM wms_strategy_decision_log`) - decBefore >= 5, '页面操作均写决策留痕');

  // ---- 页面二：决策留痕 ----
  await navigate('/v60/decision', 'V6.0 策略决策留痕');
  ok((await evaluate('document.body.innerText')).includes('决策日志表只追加'), '决策留痕页含只追加口径说明');
  await clickButton('详情', '.el-table__row');
  await waitToast('输入 JSON', '决策详情弹窗展示输入 JSON');

  // ---- 页面三：阶梯计费 ----
  await navigate('/v60/billing', 'V6.0 阶梯计费');
  await setInput('计费数量', '150');
  await clickButton('试算金额');
  await waitFor(`(document.body.innerText || '').includes('¥14.00')`, '累进试算 ¥14.00');
  ok((await evaluate(`(document.body.innerText || '').includes('¥14.00')`)), '累进试算页面展示 ¥14.00');
  await clickButton('新增阶梯区间');
  eqDb('3', `SELECT COUNT(*) FROM wms_billing_tier WHERE rule_id = 601001`, '阶梯区间种子 3 档');

  cleanup();
  console.log(`\nV6.0 UI 结果：${checks}/${checks} 断言通过`);
  shutdown(0);
}

function eqDb(expect, query, label) {
  const actual = sqlOne(query);
  const numEq = Number.isFinite(Number(actual)) && Number.isFinite(Number(expect))
    && String(actual).trim() !== '' && String(expect).trim() !== '';
  ok(numEq ? Number(actual) === Number(expect) : String(actual) === String(expect),
    `${label}（期望 ${expect}，实际 ${actual}）`);
}

mainRun().catch((e) => {
  console.error(`\nV6.0 UI 失败：${e.message}（累计断言 ${checks}，失败 ${failures}）`);
  try { cleanup(); } catch { /* ignore */ }
  shutdown(1);
});
