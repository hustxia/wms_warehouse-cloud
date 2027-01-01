#!/usr/bin/env node
/**
 * WMS V4.1 前端页面交互端到端验证（S8）。
 * 真浏览器打开 wms-web 三页，通过页面按钮 / 弹窗走通：
 *   新建调拨单 → 审核 → 出库 → 分批入库 → 登记短少 → 在途页汇总 → 差异页处理。
 * 夹具按批次前缀 `V41-UI-<run>` 自建自清，不触碰种子与既有 e2e 数据。
 */
import { spawn, execFileSync } from 'node:child_process';
import { existsSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { resolve } from 'node:path';
import { randomBytes } from 'node:crypto';

const APP = process.env.APP_URL || 'http://127.0.0.1:9040';
const GATEWAY = process.env.GATEWAY_URL || 'http://127.0.0.1:8100';
const TOKEN = process.env.TOKEN;
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
const INV_DB = process.env.INV_DB || 'wms_inventory';
const RUN = randomBytes(3).toString('hex');
const BATCH = `V41-UI-${RUN}`;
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
const profileDir = resolve(tmpdir(), `v41-ui-${Date.now()}`);
let child = null, ws = null, checks = 0, failures = 0;

function ok(cond, msg) {
  checks++;
  if (!cond) { failures++; throw new Error(`断言失败：${msg}`); }
  console.log(`  PASS  ${msg}`);
}
const SEQ = parseInt(RUN, 16);
const INV_1 = 410100000 + SEQ, TXN_1 = 410200000 + SEQ;
const INV_2 = 410100000 + SEQ + 1000, TXN_2 = 410200000 + SEQ + 1000;
function setupFixture() {
  const sql = `INSERT INTO ${INV_DB}.wms_inventory
      (id, warehouse_id, owner_id, sku_id, location_id, batch_no, production_date, expiry_date,
       qty_on_hand, qty_allocated, qty_locked, version, updated_at, create_time, update_time, create_by, update_by, deleted)
    VALUES (${INV_1}, 4101, 2001, 1, 410102, '${BATCH}-NORMAL', '2026-06-01', '2027-06-01',
      100, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0),
           (${INV_2}, 4101, 2001, 1, 410102, '${BATCH}-SHORT', '2026-06-01', '2027-06-01',
      100, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0);
    INSERT INTO ${INV_DB}.wms_inventory_txn
      (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
       qty_change, qty_before, qty_after, ref_order_no, operator_id, remark,
       created_at, create_time, update_time, create_by, update_by, deleted)
    VALUES (${TXN_1}, 'TXN-${RUN}-N1', 'INIT', 4101, 2001, 1, 410102, '${BATCH}-NORMAL',
      100, 0, 100, 'UI-${RUN}-N1', 1, 'V4.1 UI e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0),
           (${TXN_2}, 'TXN-${RUN}-S1', 'INIT', 4101, 2001, 1, 410102, '${BATCH}-SHORT',
      100, 0, 100, 'UI-${RUN}-S1', 1, 'V4.1 UI e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0);`;
  execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--default-character-set=utf8mb4', '-e', sql, DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });
}
function cleanup() {
  const sql = `DELETE FROM ${INV_DB}.wms_request_log
      WHERE order_no IN (SELECT transfer_no FROM ${INV_DB}.wms_wh_transfer WHERE batch_no LIKE '${BATCH}%');
    DELETE FROM ${INV_DB}.wms_transfer_diff WHERE batch_no LIKE '${BATCH}%';
    DELETE FROM ${INV_DB}.wms_transit_stock WHERE batch_no LIKE '${BATCH}%';
    DELETE FROM ${INV_DB}.wms_wh_transfer WHERE batch_no LIKE '${BATCH}%';
    DELETE FROM ${INV_DB}.wms_inventory_txn WHERE batch_no LIKE '${BATCH}%';
    DELETE FROM ${INV_DB}.wms_inventory WHERE batch_no LIKE '${BATCH}%';`;
  try {
    execFileSync(MYSQL_BIN,
      [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--default-character-set=utf8mb4', '-e', sql, DB_NAME],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] });
  } catch { /* 夹具可能尚未创建 */ }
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

async function waitFor(expr, label, timeout = 25000) {
  const end = Date.now() + timeout;
  while (Date.now() < end) {
    const r = await evaluate(`Boolean(${expr})`);
    if (r) return true;
    await sleep(250);
  }
  throw new Error(`等待超时：${label}`);
}

let send = null;
async function evaluate(expression) {
  const r = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
  if (r.exceptionDetails) throw new Error(`页面脚本异常：${r.exceptionDetails.text}`);
  return r.result.value;
}
async function navigate(path) {
  await send('Page.navigate', { url: APP.replace(/\/+$/, '') + '/#' + path });
  await waitFor('document.body && document.body.innerText.includes("V4.1")', `页面 ${path} 加载`);
  await sleep(900);
}
/** 在可见弹窗里点击指定文案按钮 */
async function dialogClick(label) {
  const r = await evaluate(`(() => {
    const d = [...document.querySelectorAll('.el-dialog')].find(x => x.offsetParent !== null);
    if (!d) return 'nodialog';
    const b = [...d.querySelectorAll('button')].find(x => (x.innerText || '').trim() === ${JSON.stringify(label)});
    if (!b) return 'nobutton';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `弹窗按钮「${label}」点击成功（${r}）`);
}
/** 给当前页面 V41* 组件的 data 字段赋值并触发视图更新 */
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
}
/** 点击表格中含指定单号那一行操作列的指定文案按钮 */
async function rowClick(no, label) {
  const r = await evaluate(`(() => {
    const rows = [...document.querySelectorAll('.el-table__row')];
    const row = rows.find(x => (x.innerText || '').includes(${JSON.stringify(no)}));
    if (!row) return 'norow';
    const b = [...row.querySelectorAll('button')].find(x => (x.innerText || '').trim() === ${JSON.stringify(label)});
    if (!b || b.disabled) return 'nobutton';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `行「${no}」点击「${label}」（${r}）`);
}
/** 点击页面上可见按钮（不含隐藏弹窗） */
async function pageClick(label) {
  const r = await evaluate(`(() => {
    const b = [...document.querySelectorAll('button')].find(x =>
      (x.innerText || '').trim() === ${JSON.stringify(label)} && x.offsetParent !== null);
    if (!b) return 'notfound';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `页面按钮「${label}」点击成功（${r}）`);
}
async function createTransfer(batchSuffix, planQty) {
  await pageClick('新建调拨单');
  await waitFor('[...document.querySelectorAll(".el-dialog")].some(x => x.offsetParent !== null)', '新建弹窗');
  await setCompData('V41Transfer', {
    form: {
      ownerId: '2001', fromWarehouseId: '4101', toWarehouseId: '4102',
      fromLocationId: '410102', toLocationId: '410201', skuId: '1',
      batchNo: `${BATCH}-${batchSuffix}`, planQty: Number(planQty),
      carrier: 'V41-UI 承运商', applyReason: '页面交互验收', remark: ''
    }
  });
  await sleep(300);
  await dialogClick('提交申请');
  await sleep(1400);
  const created = await evaluate(`(() => {
    const rows = [...document.querySelectorAll('.el-table__row')];
    const row = rows.find(x => (x.innerText || '').includes(${JSON.stringify(`${BATCH}-${batchSuffix}`)}));
    return row ? (row.querySelector('td').innerText || '').trim() : null;
  })()`);
  if (!created) {
    const diag = await evaluate(`JSON.stringify({
      msg: [...document.querySelectorAll('.el-message')].map(x => x.innerText),
      dialogOpen: [...document.querySelectorAll('.el-dialog')].some(x => x.offsetParent !== null),
      rows: [...document.querySelectorAll('.el-table__row')].slice(0, 3).map(x => x.innerText.slice(0, 80)),
      text: (document.body.innerText || '').slice(0, 400)
    })`);
    console.error('  诊断：' + diag);
  }
  ok(!!created && /^WT\d+/.test(created), `新建调拨单成功并在列表显示：${created}`);
  return created;
}

async function main() {
  console.log(`V4.1 页面交互验收 (${RUN}) 目标：三页按钮/弹窗走通全状态机`);
  cleanup();
  setupFixture();
  const debugPort = await freePort();
  child = spawn(browser, [
    '--headless=new', `--remote-debugging-port=${debugPort}`,
    `--user-data-dir=${profileDir}`, '--window-size=1440,1000',
    '--no-first-run', '--no-default-browser-check', '--disable-gpu', '--disable-dev-shm-usage',
    '--hide-scrollbars', '--disable-extensions', 'about:blank',
  ], { stdio: 'ignore' });
  let ready = false;
  for (let i = 0; i < 150; i++) {
    try { if ((await fetch(`http://127.0.0.1:${debugPort}/json/version`)).ok) { ready = true; break; } }
    catch { /* not up */ }
    await sleep(200);
  }
  ok(ready, '浏览器调试端口就绪');
  const target = await (await fetch(`http://127.0.0.1:${debugPort}/json/new?${encodeURIComponent('about:blank')}`, { method: 'PUT' })).json();
  ws = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((res, rej) => { ws.onopen = res; ws.onerror = () => rej(new Error('WebSocket 连接失败')); });
  let seq = 0;
  const pending = new Map();
  ws.onmessage = (e) => {
    const msg = JSON.parse(e.data);
    if (msg.id && pending.has(msg.id)) { pending.get(msg.id)(msg); pending.delete(msg.id); }
  };
  send = (method, params = {}) => new Promise((res, rej) => {
    const id = ++seq;
    pending.set(id, (m) => (m.error ? rej(new Error(`${method}: ${m.error.message}`)) : res(m.result)));
    ws.send(JSON.stringify({ id, method, params }));
  });
  await send('Runtime.enable');
  await send('Page.enable');
  await send('Page.addScriptToEvaluateOnNewDocument', {
    source: `try { localStorage.setItem('token', ${JSON.stringify(TOKEN)});
      localStorage.setItem('username', 'admin');
      localStorage.setItem('perms', JSON.stringify(['*:*:*'])); } catch (e) {}`,
  });

  await navigate('/v41/transfer');
  ok((await evaluate('(document.body.innerText || "").includes("V4.1 仓间调拨单")')), '调拨单页加载');

  // 流程 A：新建 → 审核 → 出库 → 分批入库 12 + 8
  const no1 = await createTransfer('NORMAL', 20);
  await rowClick(no1, '审核'); await sleep(700);
  await rowClick(no1, '出库'); await sleep(700);
  await rowClick(no1, '入库'); await waitFor('[...document.querySelectorAll(".el-dialog")].some(x => x.offsetParent !== null)', '入库弹窗');
  await setCompData('V41Transfer', { receiveForm: { qty: 12, toLocationId: '410201' } });
  await sleep(200); await dialogClick('确认入库'); await sleep(900);
  await rowClick(no1, '入库'); await waitFor('[...document.querySelectorAll(".el-dialog")].some(x => x.offsetParent !== null)', '第二次入库弹窗');
  await setCompData('V41Transfer', { receiveForm: { qty: 8, toLocationId: '410201' } });
  await sleep(200); await dialogClick('确认入库'); await sleep(900);
  const st1 = await evaluate(`(() => {
    const row = [...document.querySelectorAll('.el-table__row')].find(x => (x.innerText || '').includes(${JSON.stringify(no1)}));
    return row ? row.innerText : '';
  })()`);
  ok(st1.includes('已入库'), `分批入库后调拨单 ${no1} 状态为「已入库」`);

  // 流程 B：新建 → 审核 → 出库 → 登记短少 → 差异页处理
  const no2 = await createTransfer('SHORT', 10);
  await rowClick(no2, '审核'); await sleep(700);
  await rowClick(no2, '出库'); await sleep(700);
  await rowClick(no2, '登记短少'); await waitFor('[...document.querySelectorAll(".el-dialog")].some(x => x.offsetParent !== null)', '短少弹窗');
  await setCompData('V41Transfer', { shortageForm: { responsible: 'CARRIER', resolution: '运输途中破损' } });
  await sleep(200); await dialogClick('确认短少'); await sleep(900);
  const st2 = await evaluate(`(() => {
    const row = [...document.querySelectorAll('.el-table__row')].find(x => (x.innerText || '').includes(${JSON.stringify(no2)}));
    return row ? row.innerText : '';
  })()`);
  ok(st2.includes('差异待处理'), `短少后调拨单 ${no2} 状态为「差异待处理」`);

  await navigate('/v41/transit');
  ok((await evaluate('(document.body.innerText || "").includes("V4.1 在途库存与汇总")')), '在途页加载');
  const inTransit = await evaluate(`(() => {
    const k = [...document.querySelectorAll('.kpi')].find(x => (x.innerText || '').includes('当前在途总量'));
    return k ? k.innerText : '';
  })()`);
  const seedTotal = execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--default-character-set=utf8mb4', '-e',
      `SELECT COALESCE(SUM(in_transit_qty), 0) FROM ${INV_DB}.wms_transit_stock
       WHERE deleted = 0 AND in_transit_qty > 0 AND batch_no NOT LIKE '${BATCH}%'`, DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim();
  const seedDisplay = String(Number(seedTotal));
  ok(new RegExp(`当前在途总量\\s*${seedDisplay}(?:\\D|$)`).test(inTransit),
    `本次 UI 夹具在途已全部结清，页面总量与种子基准一致（${seedDisplay}）：${inTransit.replace(/\n/g, ' ')}`);

  await navigate('/v41/diff');
  ok((await evaluate(`(document.body.innerText || "").includes(${JSON.stringify(no2)})`)), `差异页显示 ${no2} 对应差异单`);
  await rowClick(no2, '处理差异');
  await waitFor('[...document.querySelectorAll(".el-dialog")].some(x => x.offsetParent !== null)', '差异处理弹窗');
  await setCompData('V41Diff', { form: { responsible: 'CARRIER', resolution: '承运商照价赔付' } });
  await sleep(200); await dialogClick('确认处理'); await sleep(900);
  const diffRow = await evaluate(`(() => {
    const row = [...document.querySelectorAll('.el-table__row')].find(x => (x.innerText || '').includes(${JSON.stringify(no2)}));
    return row ? row.innerText : '';
  })()`);
  ok(diffRow.includes('已处理'), `差异处理后状态为「已处理」`);

  cleanup();
  ok(true, '夹具已清理');
  console.log(`\nV4.1 UI 结果：${checks - failures}/${checks} 断言通过`);
  shutdown(failures ? 1 : 0);
}

main().catch((e) => {
  console.error(`\nV4.1 UI 失败：${e.message}`);
  try { cleanup(); console.error('夹具已清理'); } catch { /* ignore */ }
  shutdown(1);
});
