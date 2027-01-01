#!/usr/bin/env node
/**
 * WMS V5.1 前端页面交互端到端验证（S8）。
 * 真浏览器打开 wms-web 三页，通过页面按钮 / 弹窗走通：
 *   新建退货预约 → 审核 → 退货收货登记 → 质检判定 → 分流上架 → 报废 / 换货处置 → 追溯 → 原因码报表。
 * 夹具按批次前缀 `V51-UI-<run>` 自建自清，不触碰种子与既有 e2e 数据。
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
const BATCH = `V51-UI-${RUN}`;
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
const profileDir = resolve(tmpdir(), `v51-ui-${Date.now()}`);
let child = null, ws = null, checks = 0, failures = 0;

function ok(cond, msg) {
  checks++;
  if (!cond) { failures++; throw new Error(`断言失败：${msg}`); }
  console.log(`  PASS  ${msg}`);
}

function cleanup() {
  const sql = `DELETE FROM ${INV_DB}.wms_return_disposal WHERE batch_no LIKE '${BATCH}%';
    DELETE FROM ${INV_DB}.wms_return_receipt WHERE batch_no LIKE '${BATCH}%';
    DELETE FROM ${INV_DB}.wms_return_request WHERE batch_no LIKE '${BATCH}%';
    DELETE FROM ${INV_DB}.wms_inventory_txn WHERE batch_no LIKE '${BATCH}%';
    DELETE FROM ${INV_DB}.wms_inventory WHERE batch_no LIKE '${BATCH}%';
    DELETE FROM ${INV_DB}.wms_request_log WHERE request_id LIKE 'v51-%';`;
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

let send = null;
async function evaluate(expression) {
  const r = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
  if (r.exceptionDetails) throw new Error(`页面脚本异常：${r.exceptionDetails.text}`);
  return r.result.value;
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
async function navigate(path, marker) {
  await send('Page.navigate', { url: APP.replace(/\/+$/, '') + '/#' + path });
  await waitFor(`document.body && document.body.innerText.includes(${JSON.stringify(marker)})`, `页面 ${path} 加载`);
  await sleep(900);
}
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
async function pageClick(label) {
  const r = await evaluate(`(() => {
    const b = [...document.querySelectorAll('button')].find(x =>
      (x.innerText || '').trim() === ${JSON.stringify(label)} && x.offsetParent !== null);
    if (!b) return 'notfound';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `页面按钮「${label}」点击成功（${r}）`);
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
}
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
async function rowText(no) {
  return evaluate(`(() => {
    const row = [...document.querySelectorAll('.el-table__row')].find(x => (x.innerText || '').includes(${JSON.stringify(no)}));
    return row ? row.innerText : '';
  })()`);
}
/** 高负载下固定 sleep 800ms 不足以等 API 刷新列表，轮询等待行状态文本 */
async function waitRowText(no, part, label, timeout = 8000) {
  const end = Date.now() + timeout;
  let text = '';
  while (Date.now() < end) {
    text = await rowText(no);
    if (text.includes(part)) { ok(true, label); return text; }
    await sleep(200);
  }
  ok(false, `${label}（当前行：${text.slice(0, 160)}）`);
  return text;
}
async function firstColByBatch(suffix) {
  return evaluate(`(() => {
    const rows = [...document.querySelectorAll('.el-table__row')];
    const row = rows.find(x => (x.innerText || '').includes(${JSON.stringify(`${BATCH}-${suffix}`)}));
    return row ? (row.querySelector('td').innerText || '').trim() : null;
  })()`);
}
function confirmBox() {
  return evaluate(`(() => {
    const btns = [...document.querySelectorAll('.el-message-box__btns button')];
    const b = btns.find(x => (x.innerText || '').includes('确定')) || btns[btns.length - 1];
    if (!b) return 'nobtn';
    b.click(); return 'ok';
  })()`);
}

async function main() {
  console.log(`V5.1 页面交互验收 (${RUN}) 目标：三页按钮/弹窗走通逆向全状态机`);
  cleanup();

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

  // ---------- 页面一：退货预约 ----------
  await navigate('/v51/request', 'V5.1 退货预约（RMA）');
  ok((await evaluate('(document.body.innerText || "").includes("V5.1 退货预约（RMA）")')), '退货预约页加载');

  async function createRma(suffix, planQty, reasonCode) {
    await pageClick('新建退货预约');
    await waitFor('[...document.querySelectorAll(".el-dialog")].some(x => x.offsetParent !== null)', '新建预约弹窗');
    await setCompData('V51Request', {
      form: {
        ownerId: '2001', returnType: 'CUSTOMER_RETURN', sourceOrderNo: `${BATCH}-OUT-${suffix}`,
        warehouseId: '4201', skuId: '1', batchNo: `${BATCH}-${suffix}`, planQty: Number(planQty),
        reasonCode, expectedAt: '2026-12-31 10:00:00', reasonNote: 'V5.1 页面交互验收', remark: ''
      }
    });
    await sleep(300);
    await dialogClick('提交预约');
    await sleep(1200);
    const no = await firstColByBatch(suffix);
    ok(!!no && /^RMA\d+/.test(no), `新建退货预约成功并在列表显示：${no}`);
    return no;
  }

  const rma1 = await createRma('GOOD', 20, 'DAMAGED');
  const rma2 = await createRma('BAD', 10, 'QUALITY_FAIL');
  await rowClick(rma1, '审核');
  await waitRowText(rma1, '已审核', `预约 ${rma1} 审核后状态「已审核」`);
  await rowClick(rma2, '审核');
  await waitRowText(rma2, '已审核', `预约 ${rma2} 审核后状态「已审核」`);

  // 取消流程（第三张预约，确认取消弹窗）
  const rma3 = await createRma('CANCEL', 5, 'OTHER');
  await rowClick(rma3, '取消');
  await waitFor('[...document.querySelectorAll(".el-dialog")].some(x => x.offsetParent !== null)', '取消弹窗');
  await setCompData('V51Request', { reasonForm: { closeReason: '页面验收取消' } });
  await sleep(200);
  await dialogClick('确认');
  await sleep(800);
  ok((await rowText(rma3)).includes('已取消'), `预约 ${rma3} 取消后状态「已取消」`);

  // ---------- 页面二：退货收货与质检 ----------
  await navigate('/v51/receipt', 'V5.1 退货收货与质检分流');
  ok((await evaluate('(document.body.innerText || "").includes("V5.1 退货收货与质检分流")')), '退货收货页加载');

  async function createReceipt(rmaNo, qty) {
    await pageClick('退货收货登记');
    await waitFor('[...document.querySelectorAll(".el-dialog")].some(x => x.offsetParent !== null)', '收货登记弹窗');
    await sleep(600);
    await setCompData('V51Receipt', {
      form: { rmaNo, receivedQty: Number(qty), goodLocationId: '420101', badLocationId: '420102', remark: '页面验收收货' }
    });
    await sleep(300);
    await dialogClick('确认收货');
    await sleep(1200);
    const no = await evaluate(`(() => {
      const rows = [...document.querySelectorAll('.el-table__row')];
      const row = rows.find(x => (x.innerText || '').includes(${JSON.stringify(rmaNo)}));
      return row ? (row.querySelector('td').innerText || '').trim() : null;
    })()`);
    ok(!!no && /^RR\d+/.test(no), `退货收货登记成功：${no}`);
    return no;
  }

  const rr1 = await createReceipt(rma1, 20);
  const rr2 = await createReceipt(rma2, 10);

  // 质检：rr1 良品 GOOD；rr2 待报废 SCRAP
  await rowClick(rr1, '质检判定');
  await waitFor('[...document.querySelectorAll(".el-dialog")].some(x => x.offsetParent !== null)', '质检弹窗');
  await setCompData('V51Receipt', { qcForm: { qcResult: 'GOOD', qcNote: '包装完好，可二次销售' } });
  await sleep(200);
  await dialogClick('确认判定');
  await sleep(900);
  ok((await rowText(rr1)).includes('质检完成'), `收货单 ${rr1} 质检后状态「质检完成」`);

  await rowClick(rr2, '质检判定');
  await waitFor('[...document.querySelectorAll(".el-dialog")].some(x => x.offsetParent !== null)', '质检弹窗2');
  await setCompData('V51Receipt', { qcForm: { qcResult: 'SCRAP', qcNote: '破损严重，待报废' } });
  await sleep(200);
  await dialogClick('确认判定');
  await sleep(900);
  ok((await rowText(rr2)).includes('质检完成'), `收货单 ${rr2} 质检后状态「质检完成」`);

  // 上架：rr1 良品入库位 420101；rr2 待报废入不良品库位 420102 并冻结
  await rowClick(rr1, '上架');
  await sleep(500);
  ok((await confirmBox()) === 'ok', '上架确认弹窗点击确定');
  await sleep(1200);
  ok((await rowText(rr1)).includes('已上架'), `收货单 ${rr1} 上架后状态「已上架」`);

  await rowClick(rr2, '上架');
  await sleep(500);
  ok((await confirmBox()) === 'ok', '待报废上架确认弹窗点击确定');
  await sleep(1200);
  ok((await rowText(rr2)).includes('已上架'), `收货单 ${rr2} 上架后状态「已上架」`);

  const invCheck = execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--default-character-set=utf8mb4', '-e',
      `SELECT CONCAT(location_id, ':', qty_on_hand, ':', qty_locked) FROM ${INV_DB}.wms_inventory
       WHERE batch_no = '${BATCH}-GOOD' AND owner_id = 2001
       UNION ALL
       SELECT CONCAT(location_id, ':', qty_on_hand, ':', qty_locked) FROM ${INV_DB}.wms_inventory
       WHERE batch_no = '${BATCH}-BAD' AND owner_id = 2001`, DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim().split(/\r?\n/).map((x) => x.trim()).filter(Boolean);
  ok(invCheck.includes('420101:20.000:0.000'), `良品上架到 420101 在库 20 无冻结：${invCheck.join(' | ')}`);
  ok(invCheck.includes('420102:10.000:10.000'), `待报废上架到 420102 在库 10 冻结 10：${invCheck.join(' | ')}`);

  // ---------- 页面三：逆向处置与追溯 ----------
  await navigate('/v51/disposal', 'V5.1 逆向处置与追溯');
  ok((await evaluate('(document.body.innerText || "").includes("V5.1 逆向处置与追溯")')), '逆向处置页加载');

  // 从库里读取已上架收货单 ID 供处置弹窗选择
  const ids = execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--default-character-set=utf8mb4', '-e',
      `SELECT CONCAT(batch_no, '|', id) FROM ${INV_DB}.wms_return_receipt WHERE batch_no LIKE '${BATCH}%' AND status = 'PUTAWAY'`, DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim().split(/\r?\n/).map((x) => x.trim()).filter(Boolean);
  const rr1IdVal = ids.find((x) => x.includes(`${BATCH}-GOOD`)) ? ids.find((x) => x.includes(`${BATCH}-GOOD`)).split('|')[1] : null;
  const rr2IdVal = ids.find((x) => x.includes(`${BATCH}-BAD`)) ? ids.find((x) => x.includes(`${BATCH}-BAD`)).split('|')[1] : null;
  ok(!!rr1IdVal && !!rr2IdVal, `取到两张已上架收货单 ID：${rr1IdVal} / ${rr2IdVal}`);

  async function createDisposal(receiptId, type, qty, reason) {
    await pageClick('新建报废 / 换货处置');
    await waitFor('[...document.querySelectorAll(".el-dialog")].some(x => x.offsetParent !== null)', '处置弹窗');
    await sleep(800);
    await setCompData('V51Disposal', { form: { receiptId: String(receiptId), disposalType: type, qty: Number(qty), reason } });
    await sleep(300);
    await dialogClick('确认处置');
    await sleep(1300);
  }

  await createDisposal(rr2IdVal, 'SCRAP', 10, '页面验收报废');
  ok((await evaluate(`(document.body.innerText || '').includes('SCRAP_OUT')`)), '报废处置后列表出现 SCRAP_OUT 流水类型');

  await createDisposal(rr1IdVal, 'EXCHANGE', 20, '页面验收换货');
  ok((await evaluate(`(document.body.innerText || '').includes('EXCHANGE_OUT')`)), '换货处置后列表出现 EXCHANGE_OUT 流水类型');

  // 追溯
  await setCompData('V51Disposal', { traceQ: { rmaNo: rma1, sourceOrderNo: '', batchNo: '' } });
  await sleep(200);
  await pageClick('追溯');
  await sleep(1200);
  const traceText = await evaluate('document.body.innerText || ""');
  ok(traceText.includes('EXCHANGE_OUT') && traceText.includes(rr1), `逆向追溯串联到 ${rma1} → ${rr1} → EXCHANGE_OUT`);
  ok(traceText.includes('质量不合格') || traceText.includes('QUALITY_FAIL'), '原因码分布卡片显示本次原因码');

  const disposalCount = execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--default-character-set=utf8mb4', '-e',
      `SELECT COUNT(*) FROM ${INV_DB}.wms_return_disposal WHERE batch_no LIKE '${BATCH}%'`, DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim();
  ok(Number(disposalCount) === 2, `处置单落库 2 条（实际 ${disposalCount}）`);

  const invAfter = execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--default-character-set=utf8mb4', '-e',
      `SELECT CONCAT(location_id, ':', qty_on_hand, ':', qty_locked) FROM ${INV_DB}.wms_inventory
       WHERE batch_no IN ('${BATCH}-GOOD', '${BATCH}-BAD') AND owner_id = 2001`, DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim().split(/\r?\n/).map((x) => x.trim()).filter(Boolean);
  ok(invAfter.every((x) => x.endsWith(':0.000:0.000')), `处置后夹具库存归零：${invAfter.join(' | ')}`);

  cleanup();
  ok(true, '夹具已清理');
  console.log(`\nV5.1 UI 结果：${checks - failures}/${checks} 断言通过`);
  shutdown(failures ? 1 : 0);
}

main().catch((e) => {
  console.error(`\nV5.1 UI 失败：${e.message}`);
  try { cleanup(); console.error('夹具已清理'); } catch { /* ignore */ }
  shutdown(1);
});
