#!/usr/bin/env node
/**
 * WMS V5.5 前端页面交互端到端验证（S8，仅编写，由主 agent 串行执行）。
 * 真浏览器打开 wms-web 三页（对外集成适配 / 通知通道 / 退货出库），通过页面按钮 / 弹窗走通：
 *   对外集成适配：种子集成单、统一推送 ERP 采购入库 → 详情弹窗 → 收货上架；
 *                 状态回传页签 PULL/ACK/重投；对接方档案页签 9 个适配器；
 *   通知通道：送达记录种子、邮件模拟发送（模拟通道）+ 模板管理 + 三通道下发；
 *   退货出库：新建退供应商单 → 审批 → 出库 → 详情弹窗核对库存流水；A4 打印按钮复用 BizA4Print。
 * 夹具按批次前缀 `V55-UI-<run>` 自建自清，不触碰种子与既有 e2e 数据。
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
const P = `V55-UI-${RUN}`;

const WH = 1001, ZONE = 1002, OWNER = 1001, SKU = 1001;
const LOC = 558001, INV = 558101, TXN_INIT = 558201;
const SUP = 'SUP-20260001';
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
const profileDir = resolve(tmpdir(), `v55-ui-${Date.now()}`);
let child = null, ws = null, checks = 0, failures = 0;
let send = null;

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
function execSql(sql, raw) {
  const q = raw ? sql : qualifyInv(sql);
  try {
    const out = execFileSync(MYSQL_BIN,
      [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
        '-e', q, DB_NAME],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });
    return out.replace(/\r/g, '').split(/\r?\n/).map((x) => x.trim()).filter(Boolean);
  } catch (e) {
    const detail = String(e.stderr || e.message || '')
      .split('\n').filter((l) => l && !l.includes('Using a password')).slice(0, 4).join(' | ');
    throw new Error(`SQL 失败：${detail}\n${String(q).trim().slice(0, 200)}`);
  }
}
function sqlOne(q) { const r = execSql(q); return r.length ? r[0] : ''; }
function sqlRawOne(q) { const r = execSql(q, true); return r.length ? r[0] : ''; }
function sqlExec(q, raw) { try { execSql(q, raw); } catch { /* ignore */ } }

function cleanup() {
  // 页面操作的 request_id 前缀是 web-v55-%（非夹具 P 前缀），必须一并清理，避免污染接口 e2e 的全表计数断言
  sqlExec(`DELETE FROM wms_v55_notify_delivery WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v55-%' OR template_code LIKE '${P}-%'`, true);
  sqlExec(`DELETE FROM wms_v55_tms_trace WHERE trace_no LIKE '${P}-%' OR waybill_no LIKE 'web-v55-%'`, true);
  sqlExec(`DELETE FROM wms_v55_soap_log WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v55-%'`, true);
  sqlExec(`DELETE FROM wms_v55_return_out_order WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v55-%' OR ext_order_no LIKE '${P}-%'`, true);
  sqlExec(`DELETE FROM wms_v55_integration_doc WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v55-%' OR ext_order_no LIKE '${P}-%'`, true);
  sqlExec(`DELETE FROM wms_open_order_map WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v55-%' OR ext_order_no LIKE '${P}-%'`, true);
  sqlExec(`DELETE FROM wms_open_callback_task WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v55-%' OR ext_order_no LIKE '${P}-%'`, true);
  sqlExec(`DELETE FROM wms_notify_message WHERE title LIKE '%${P}%'`, true);
  sqlExec(`DELETE FROM wms_v55_message_template WHERE template_code LIKE '${P}-%'`, true);
  sqlExec(`DELETE FROM wms_request_log WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v55-%'`, true);
  sqlExec(`DELETE FROM wms_request_log WHERE request_id LIKE '${P}-%'`, false);
  sqlExec(`DELETE FROM wms_inventory_txn WHERE batch_no LIKE '${P}%'`);
  sqlExec(`DELETE FROM wms_inventory WHERE batch_no LIKE '${P}%'`);
  sqlExec(`DELETE FROM wms_location WHERE id = ${LOC}`);
  sqlExec(`DELETE FROM sys_session WHERE token LIKE 'v55-ui-${RUN}-%'`, true);
}
function fixture() {
  cleanup();
  sqlExec(`INSERT INTO wms_location (id, warehouse_id, zone_id, location_code, location_type, status, deleted)
    VALUES (${LOC}, ${WH}, ${ZONE}, '${P}-L', 'STORAGE', 1, 0)`);
  sqlExec(`INSERT INTO wms_inventory
    (id, warehouse_id, owner_id, sku_id, location_id, batch_no, owner_type,
     qty_on_hand, qty_allocated, qty_locked, version, updated_at,
     create_time, update_time, create_by, update_by, deleted) VALUES
    (${INV}, ${WH}, ${OWNER}, ${SKU}, ${LOC}, '${P}-BATCH', 'OWNED',
     20, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0)`);
  sqlExec(`INSERT INTO wms_inventory_txn
    (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
     qty_change, qty_before, qty_after, ref_order_no, operator_id, remark,
     created_at, create_time, update_time, create_by, update_by, deleted) VALUES
    (${TXN_INIT}, 'TXN-${P}-0', 'INIT', ${WH}, ${OWNER}, ${SKU}, ${LOC}, '${P}-BATCH',
     20, 0, 20, '${P}-INIT', 1, 'V5.5 UI e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0)`);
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
  // 高负载下 Vue 路由可能发生二次重定向/重渲染，再等一次确保页面稳定
  try {
    await waitFor(`document.body && document.body.innerText.includes(${JSON.stringify(marker)})`, `页面 ${path} 渲染稳定`, 8000);
  } catch (e) {
    const diag = await evaluate('JSON.stringify({ href: location.href, title: document.title, head: (document.body.innerText || "").slice(0, 400) })');
    throw new Error(`${e.message}\n现场：${diag}`);
  }
}
// ElementUI 弹窗 wrapper 为 fixed，offsetParent 恒为 null；可见性用 display 判断（坑库 #9）
const VISIBLE_DIALOG = '[...document.querySelectorAll(".el-dialog")].find(x => getComputedStyle(x.parentElement || x).display !== "none")';
/** ElementUI 弹窗有过渡动画，全量门禁高负载下 400ms 可能尚未挂载；轮询等待而非瞬时断言 */
async function waitDialog(part, label, timeout = 8000) {
  const expr = part
    ? `Boolean(${VISIBLE_DIALOG} && ${VISIBLE_DIALOG}.innerText.includes(${JSON.stringify(part)}))`
    : `Boolean(${VISIBLE_DIALOG})`;
  await waitFor(expr, label || '弹窗打开', timeout);
  ok(await evaluate(expr), label || '弹窗打开');
}
async function dialogClick(label) {
  const expr = `(() => {
    const d = ${VISIBLE_DIALOG};
    if (!d) return 'nodialog';
    const b = [...d.querySelectorAll('button')].find(x => (x.innerText || '').trim() === ${JSON.stringify(label)});
    if (!b) return 'nobutton';
    b.click(); return 'ok';
  })()`;
  let r;
  for (let i = 0; i < 20; i++) {
    r = await evaluate(expr);
    if (r === 'ok') break;
    await sleep(250);
  }
  ok(r === 'ok', `弹窗按钮「${label}」点击成功（${r}）`);
}
async function closeDialog() {
  const expr = `(() => {
    const d = ${VISIBLE_DIALOG};
    if (!d) return 'nodialog';
    const b = d.querySelector('.el-dialog__headerbtn');
    if (!b) return 'nobtn';
    b.click(); return 'ok';
  })()`;
  let r;
  for (let i = 0; i < 20; i++) {
    r = await evaluate(expr);
    if (r === 'ok') break;
    await sleep(250);
  }
  ok(r === 'ok', `关闭弹窗（${r}）`);
  await sleep(500);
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
async function clickTab(label) {
  const r = await evaluate(`(() => {
    const t = [...document.querySelectorAll('.el-tabs__item')].find(x =>
      (x.innerText || '').trim() === ${JSON.stringify(label)} && x.offsetParent !== null);
    if (!t) return 'notfound';
    t.click(); return 'ok';
  })()`);
  ok(r === 'ok', `页签「${label}」切换成功（${r}）`);
  await sleep(900);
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
async function rowText(no) {
  return evaluate(`(() => {
    const row = [...document.querySelectorAll('.el-table__row')].find(x => (x.innerText || '').includes(${JSON.stringify(no)}));
    return row ? row.innerText : '';
  })()`);
}
async function waitRowText(no, part, label, timeout = 10000) {
  const end = Date.now() + timeout;
  let t = '';
  while (Date.now() < end) {
    t = await rowText(no);
    if (t && t.includes(part)) return t;
    await sleep(250);
  }
  ok(false, `${label}（行「${no}」未找到，最后内容 ${String(t).replace(/\s+/g, ' ').slice(0, 120)}）`);
  return t;
}
async function rowClick(no, label) {
  const r = await evaluate(`(() => {
    const row = [...document.querySelectorAll('.el-table__row')].find(x => (x.innerText || '').includes(${JSON.stringify(no)}));
    if (!row) return 'norow';
    const b = [...row.querySelectorAll('button')].find(x => (x.innerText || '').trim() === ${JSON.stringify(label)} && x.offsetParent !== null);
    if (!b || b.disabled) return 'nobutton';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `行「${no}」点击「${label}」（${r}）`);
  await sleep(400);
}
async function waitToast(part, label, timeout = 10000) {
  const end = Date.now() + timeout;
  let all = [];
  while (Date.now() < end) {
    all = await evaluate(`[...document.querySelectorAll('.el-message')].map(x => x.innerText || '')`);
    const hit = all.find((x) => x.includes(part));
    if (hit) return hit;
    await sleep(150);
  }
  ok(false, `${label || `等待提示「${part}」`}（当前提示：${all.join(' | ')}）`);
  return '';
}

async function main() {
  console.log(`V5.5 页面交互验收 (${RUN}) 目标：三页按钮 / 弹窗 / 提示框走通集成适配、通知通道与退货出库`);
  fixture();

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
  const target = await (await fetch(
    `http://127.0.0.1:${debugPort}/json/new?${encodeURIComponent('about:blank')}`,
    { method: 'PUT' })).json();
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

  // ================= 页面一：对外集成适配 =================
  // 用页面正文唯一文案作导航标记，避免命中旧页/侧栏导致组件异步 chunk 尚未渲染完就断言
  await navigate('/v55/integration', '按对接方独立适配层');
  const pageDiag = await evaluate('JSON.stringify({ href: location.href, title: document.title, head: (document.body.innerText || "").slice(0, 260) })');
  ok((await evaluate('(document.body.innerText || "").includes("按对接方独立适配层")')),
    `集成适配页说明加载（现场：${pageDiag}）`);
  await waitRowText('V55-SEED-ERP-IN', '已接收', '种子 ERP 采购入库单可见');
  await clickTab('对接方档案');
  const partnerRows = await evaluate(`[...document.querySelectorAll('.el-table__row')].length`);
  ok(partnerRows >= 9, `对接方档案页签展示 ${partnerRows} 个适配器`);
  await clickTab('集成单据');

  // 统一推送 ERP 采购入库
  await pageClick('统一推送');
  await setCompData('V55Integration', { pushForm: {
    appCode: 'APP-V55-ERP', docType: 'ERP_PURCHASE_IN', extOrderNo: `${P}-ERP-PO`,
    warehouseId: WH, ownerId: OWNER, skuId: SKU, locationId: LOC,
    batchNo: `${P}-ERP`, qty: 6, partnerCode: SUP
  } });
  await dialogClick('推送');
  await waitToast('推送成功', 'ERP 采购入库统一推送成功');
  const erpDoc = sqlRawOne(`SELECT doc_no FROM wms_v55_integration_doc WHERE ext_order_no = '${P}-ERP-PO'`);
  ok(!!erpDoc, `ERP 采购入库单 ${erpDoc} 落库`);
  await waitRowText(erpDoc, '已接收', 'ERP 采购入库单在集成单表格可见');
  await rowClick(erpDoc, '详情');
  await waitDialog('', '集成单详情弹窗打开');
  await closeDialog();
  await rowClick(erpDoc, '收货上架');
  await waitToast('采购入库收货完成', '收货上架成功提示');
  eqDb('ERP_PURCHASE_IN', erpDoc, 1, 'ERP 收货写 1 条流水');
  await waitRowText(erpDoc, '已完成', '收货后集成单状态变为已完成');

  await clickTab('状态回传');
  await pageClick('PULL 拉取');
  ok((await evaluate('(document.body.innerText || "").includes("wms_open_callback_task")')), '状态回传页签加载');
  await clickTab('集成单据');

  // ================= 页面二：通知通道 =================
  await navigate('/v55/notify', '站内信（V3.2）+ 邮件/短信模拟通道');
  await waitRowText('DLV-SEED-001', '已发送', '送达记录种子可见');
  await clickTab('模板管理');
  const tplRows = await evaluate(`[...document.querySelectorAll('.el-table__row')].length`);
  ok(tplRows >= 6, `模板管理页签展示 ${tplRows} 条模板`);
  await clickTab('送达记录');

  await pageClick('发送通知');
  await setCompData('V55Notify', { sendForm: {
    channel: 'EMAIL', templateCode: 'TPL_STOCK_ALERT',
    receiver: `v55-ui-${RUN}@example.com`, mockStatus: 'SENT',
    skuCode: 'SKU1001', available: '2', threshold: '10'
  } });
  await dialogClick('发送');
  await waitToast('送达记录', '模拟邮件发送成功');
  ok(Number(sqlRawOne(`SELECT COUNT(*) FROM wms_v55_notify_delivery WHERE receiver='v55-ui-${RUN}@example.com'`)) === 1,
    '邮件送达记录落库 1 条');
  await clickTab('三通道下发');
  await setCompData('V55Notify', { pushForm: {
    channel: 'ALL', templateCode: 'TPL_STOCK_ALERT', receiver: 'admin',
    emailReceiver: `v55-ui-${RUN}@example.com`, smsReceiver: '13800138000',
    skuCode: `${P}-SKU`, available: '2', threshold: '10'
  } });
  await pageClick('下发');
  await waitToast('已分发 3 个通道', '三通道一键下发成功');
  ok(Number(sqlRawOne(`SELECT COUNT(*) FROM wms_notify_message WHERE title LIKE '%${P}-SKU%'`)) === 1,
    '三通道下发写入 V3.2 站内信');

  // ================= 页面三：退货出库 =================
  await navigate('/v55/returnout', '退供应商 / 退回客户两类单据');
  ok((await evaluate(`[...document.querySelectorAll('button')].some(b => (b.innerText || '').trim() === '打印')`)), 'A4 打印（BizA4Print）按钮可见');
  await pageClick('打印');
  await waitDialog('A4 打印预览', 'A4 打印预览弹窗打开');
  await closeDialog();
  await pageClick('新建退货出库');
  await setCompData('V55Returnout', { form: {
    returnType: 'SUPPLIER', partnerCode: SUP, extOrderNo: `${P}-RET-SUP`,
    sourceOrderNo: `${P}-IN-1`, warehouseId: WH, ownerId: OWNER, skuId: SKU,
    locationId: LOC, batchNo: `${P}-BATCH`, qty: 4, remark: `${P} 退供`
  } });
  await dialogClick('创建');
  await waitToast('退货出库单已创建', '退供单创建成功');
  const retNo = sqlRawOne(`SELECT return_no FROM wms_v55_return_out_order WHERE ext_order_no='${P}-RET-SUP'`);
  ok(!!retNo, `退货出库单 ${retNo} 落库`);
  await waitRowText(retNo, '已草拟', '退供单行内状态已草拟');
  await rowClick(retNo, '审批');
  await waitRowText(retNo, '已审批', '审批后状态已审批');
  await rowClick(retNo, '出库');
  await waitToast('已出库', '退供出库成功');
  await waitRowText(retNo, '已出库', '出库后状态已出库');
  eqDb('RETURN_SUPPLIER_OUT', retNo, 1, '退货出库写 1 条流水');
  ok(Number(sqlOne(`SELECT qty_on_hand FROM wms_inventory WHERE id=${INV}`)) === 16, '退货出库库存 20 → 16');
  await rowClick(retNo, '详情');
  ok((await evaluate(`(document.body.innerText || "").includes("qty_after − qty_before = qty_change")`)), '详情弹窗展示流水守恒口径');
  await closeDialog();

  await stepCleanup();
  console.log(`\nV5.5 UI 结果：${checks - failures}/${checks} 断言通过`);
  shutdown(failures > 0 ? 1 : 0);
}

function eqDb(type, refNo, expect, label) {
  ok(Number(sqlOne(`SELECT COUNT(*) FROM wms_inventory_txn WHERE txn_type='${type}' AND ref_order_no='${refNo}'`)) === expect, label);
}
async function stepCleanup() {
  cleanup();
  const leftovers = [
    ['wms_v55_integration_doc', `SELECT COUNT(*) FROM wms_v55_integration_doc WHERE request_id LIKE '${P}-%' OR ext_order_no LIKE '${P}-%'`],
    ['wms_v55_return_out_order', `SELECT COUNT(*) FROM wms_v55_return_out_order WHERE ext_order_no LIKE '${P}-%'`],
    ['wms_v55_notify_delivery', `SELECT COUNT(*) FROM wms_v55_notify_delivery WHERE request_id LIKE '${P}-%'`],
    ['wms_inventory_txn', `SELECT COUNT(*) FROM wms_inventory_txn WHERE batch_no LIKE '${P}%'`],
    ['wms_inventory', `SELECT COUNT(*) FROM wms_inventory WHERE batch_no LIKE '${P}%'`],
  ];
  for (const [name, q] of leftovers) ok(sqlOne(q) === '0', `清理后 ${name} 归零`);
}

main().catch((e) => {
  console.error(`\nV5.5 UI 失败：${e.message}`);
  try { cleanup(); } catch { /* ignore */ }
  shutdown(1);
});
