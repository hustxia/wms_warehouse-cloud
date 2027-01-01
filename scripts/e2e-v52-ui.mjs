#!/usr/bin/env node
/**
 * WMS V5.2 前端页面交互端到端验证（S8）。
 * 真浏览器打开 wms-web 三页（质检作业 / 质检基础配置 / 主数据基座），通过页面按钮 / 弹窗走通：
 *   新建质检单(冻结) → 抽样录入 → 判定 PASS 解冻 → 关闭 → 报告 / 追溯；
 *   新建质检单 → 抽样(不合格) → 判定 FAIL → 申请让步 → 审批让步(通过改判 CONCESSION) → 关闭；
 *   抽样规则 / 检验项目 / 免检规则 新增与删除；供应商新增/编辑/查询/删除、承运商新增/删除、库位温区校验。
 * 夹具按批次前缀 `V52-UI-<run>` 自建自清，不触碰种子与既有 e2e 数据。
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
const BATCH = `V52-UI-${RUN}`;
const INV_ID = 530001;
const SUP_CODE = `SUP-V52-UI-${RUN}`;
const CAR_CODE = `CAR-V52-UI-${RUN}`;
const RULE_CODE = `R-V52-UI-${RUN}`;
const ITEM_CODE = `QI-V52-UI-${RUN}`;
const EXEMPT_REASON = `V52-UI-${RUN} 免检`;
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
const profileDir = resolve(tmpdir(), `v52-ui-${Date.now()}`);
let child = null, ws = null, checks = 0, failures = 0;

function ok(cond, msg) {
  checks++;
  if (!cond) { failures++; throw new Error(`断言失败：${msg}`); }
  console.log(`  PASS  ${msg}`);
}

function runSql(sql) {
  return execFileSync(MYSQL_BIN,
    [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--default-character-set=utf8mb4', '-e', sql, DB_NAME],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim().split(/\r?\n/).map((x) => x.trim()).filter(Boolean);
}
function sqlOne(sql) { const r = runSql(sql); return r.length ? r[0] : null; }
function sqlExec(sql) {
  try { runSql(sql); } catch { /* 夹具可能尚未创建 */ }
}

function cleanup() {
  sqlExec(`
    DELETE FROM wms_qc_exempt_log WHERE qc_no IN (SELECT qc_no FROM wms_qc_order WHERE batch_no LIKE '${BATCH}%');
    DELETE FROM wms_qc_item WHERE qc_no IN (SELECT qc_no FROM wms_qc_order WHERE batch_no LIKE '${BATCH}%');
    DELETE FROM sys_flow_task WHERE flow_code = 'wms_qc_concession' AND biz_id IN
      (SELECT id FROM wms_qc_concession WHERE qc_no IN (SELECT qc_no FROM wms_qc_order WHERE batch_no LIKE '${BATCH}%'));
    DELETE FROM wms_qc_concession WHERE qc_no IN (SELECT qc_no FROM wms_qc_order WHERE batch_no LIKE '${BATCH}%');
    DELETE FROM wms_qc_order WHERE batch_no LIKE '${BATCH}%';
    DELETE FROM wms_request_log WHERE request_id LIKE 'v52-qc-%' OR request_id LIKE 'v52-con-%'
      OR request_id LIKE 'v52-sample-%' OR request_id LIKE 'v52-judge-%' OR request_id LIKE 'v52-ui-%';
    DELETE FROM ${INV_DB}.wms_inventory_txn WHERE id = ${INV_ID} OR batch_no LIKE '${BATCH}%';
    DELETE FROM ${INV_DB}.wms_inventory WHERE id = ${INV_ID} OR batch_no LIKE '${BATCH}%';
    DELETE FROM wms_qc_sampling_rule WHERE rule_code LIKE 'R-V52-UI-%';
    DELETE FROM wms_qc_inspect_item WHERE item_code LIKE 'QI-V52-UI-%';
    DELETE FROM wms_qc_exemption WHERE reason LIKE 'V52-UI-%';
    DELETE FROM wms_supplier WHERE supplier_code LIKE 'SUP-V52-UI-%';
    DELETE FROM wms_carrier WHERE carrier_code LIKE 'CAR-V52-UI-%';
  `);
}
function fixture() {
  cleanup();
  sqlExec(`
    INSERT INTO ${INV_DB}.wms_inventory
      (id, warehouse_id, owner_id, sku_id, location_id, batch_no, production_date, expiry_date,
       qty_on_hand, qty_allocated, qty_locked, version, updated_at, create_time, update_time, create_by, update_by, deleted)
    VALUES (${INV_ID}, 4201, 2001, 1, 420101, '${BATCH}-A', '2026-12-01', '2027-12-01',
       100, 0, 0, 0, NOW(), NOW(), NOW(), 1, 1, 0);
    INSERT INTO ${INV_DB}.wms_inventory_txn
      (id, txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
       qty_change, qty_before, qty_after, ref_order_no, operator_id, remark,
       created_at, create_time, update_time, create_by, update_by, deleted)
    VALUES (${INV_ID}, 'TXN-${BATCH}-INIT', 'INIT', 4201, 2001, 1, 420101, '${BATCH}-A',
       100, 0, 100, '${BATCH}-INIT', 1, 'V5.2 UI e2e 期初', NOW(), NOW(), NOW(), 1, 1, 0);
  `);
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
const VISIBLE_DIALOG = '[...document.querySelectorAll(".el-dialog")].find(x => x.offsetParent !== null)';
async function dialogClick(label) {
  const r = await evaluate(`(() => {
    const d = ${VISIBLE_DIALOG};
    if (!d) return 'nodialog';
    const b = [...d.querySelectorAll('button')].find(x => (x.innerText || '').trim() === ${JSON.stringify(label)});
    if (!b) return 'nobutton';
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `弹窗按钮「${label}」点击成功（${r}）`);
}
async function closeDialog() {
  const r = await evaluate(`(() => {
    const d = ${VISIBLE_DIALOG};
    if (!d) return 'nodialog';
    const b = d.querySelector('.el-dialog__headerbtn');
    if (!b) return 'nobtn';
    b.click(); return 'ok';
  })()`);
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
}
/** 在指定组件实例上执行一段脚本（用于局部字段赋值 / 取数） */
async function compEval(compName, body) {
  const r = await evaluate(`(() => {
    let hit = null;
    const walk = (vm) => {
      if (!vm || hit) return;
      if ((vm.$options && vm.$options.name) === ${JSON.stringify(compName)}) hit = vm;
      (vm.$children || []).forEach(walk);
    };
    walk(document.querySelector('#app').__vue__);
    if (!hit) return 'nocomp';
    const vm = hit;
    ${body}
  })()`);
  ok(r !== 'nocomp', `${compName} 组件定位成功`);
  return r;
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
async function firstColByText(fragment) {
  return evaluate(`(() => {
    const rows = [...document.querySelectorAll('.el-table__row')];
    const row = rows.find(x => (x.innerText || '').includes(${JSON.stringify(fragment)}));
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
  console.log(`V5.2 页面交互验收 (${RUN}) 目标：三页按钮/弹窗走通质检主线与主数据基座`);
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

  // ================= 页面一：质检作业 =================
  await navigate('/v52/qc', 'V5.2 质检作业');
  ok((await evaluate('(document.body.innerText || "").includes("V5.2 质检作业")')), '质检作业页加载');

  // ---- 质检单 A：冻结 → 合格 PASS → 解冻 → 关闭 ----
  await pageClick('新建质检单');
  await waitFor(`${VISIBLE_DIALOG}`, '新建质检单弹窗');
  await sleep(500);
  await setCompData('V52Qc', {
    form: {
      ownerId: '2001', warehouseId: '4201', skuId: '1', batchNo: `${BATCH}-A`, qty: 40,
      sourceType: 'INCOMING', sourceNo: `${BATCH}-IN-A`, supplierId: '', freeze: true, remark: 'V5.2 UI 验收冻结',
    },
  });
  await sleep(300);
  await dialogClick('创建');
  await sleep(1300);
  const qcA = await firstColByText(`${BATCH}-A`);
  ok(!!qcA && /^QC\d+/.test(qcA), `新建质检单（冻结）成功并显示：${qcA}`);
  let rowA = await rowText(qcA);
  ok(rowA.includes('待抽样') && rowA.includes('已冻结'), `新单状态「待抽样」且「已冻结」：${rowA.replace(/\s+/g, ' ').slice(0, 120)}`);
  ok(sqlOne(`SELECT qty_locked FROM ${INV_DB}.wms_inventory WHERE id = ${INV_ID}`) === '40.000', '页面建单即冻结库存行 40（qty_locked=40.000）');

  // 抽样录入（必检项默认勾选，缺陷数 0）
  await rowClick(qcA, '抽样录入');
  await waitFor(`${VISIBLE_DIALOG}`, '抽样录入弹窗');
  await sleep(600);
  await compEval('V52Qc', "vm.sampleForm.inspector = '王芳'; return 'ok';");
  await sleep(200);
  await dialogClick('提交抽样结果');
  await sleep(1200);
  rowA = await rowText(qcA);
  ok(rowA.includes('检验中'), `抽样提交后状态「检验中」：${rowA.replace(/\s+/g, ' ').slice(0, 120)}`);

  // 判定 PASS（全合格默认 PASS）
  await rowClick(qcA, '判定');
  await waitFor(`${VISIBLE_DIALOG}`, '判定弹窗');
  await sleep(600);
  await compEval('V52Qc', "vm.judgeForm.note = '外观、包装、数量均合格'; return 'ok';");
  await dialogClick('提交判定');
  await sleep(1300);
  rowA = await rowText(qcA);
  ok(rowA.includes('已判定') && rowA.includes('合格'), `判定后状态「已判定」判定「合格」：${rowA.replace(/\s+/g, ' ').slice(0, 120)}`);
  ok(rowA.includes('已释放'), 'PASS 后冻结标签为「已释放」');
  ok(sqlOne(`SELECT qty_locked FROM ${INV_DB}.wms_inventory WHERE id = ${INV_ID}`) === '0.000', '判定 PASS 后库存解冻（qty_locked=0.000）');
  ok(Number(sqlOne(`SELECT COUNT(*) FROM ${INV_DB}.wms_inventory_txn WHERE ref_order_no = '${qcA}' AND txn_type = 'UNLOCK'`)) === 1, '页面判定 PASS 写 1 条 UNLOCK 流水');

  // 报告弹窗
  await rowClick(qcA, '报告');
  await waitFor(`${VISIBLE_DIALOG}`, '质检报告弹窗');
  await sleep(900);
  const reportA = await evaluate(`(${VISIBLE_DIALOG}).innerText || ''`);
  ok(reportA.includes('质检报告') && reportA.includes(qcA), '报告弹窗显示表头与单号');
  ok(reportA.includes('检验项结果') && reportA.includes('外观检查'), '报告含检验项结果');
  ok(reportA.includes('批次追溯链') && reportA.includes('UNLOCK'), '报告追溯链含 UNLOCK 流水');
  await dialogClick('关闭');
  await sleep(500);

  // 关闭质检单 A
  await rowClick(qcA, '关闭');
  await sleep(500);
  ok((await confirmBox()) === 'ok', '关闭质检单确认弹窗点击确定');
  await sleep(1100);
  rowA = await rowText(qcA);
  ok(rowA.includes('已关闭'), `关闭后状态「已关闭」：${rowA.replace(/\s+/g, ' ').slice(0, 120)}`);

  // ---- 质检单 B：不合格 FAIL → 申请让步 → 审批通过 → 关闭 ----
  await pageClick('新建质检单');
  await waitFor(`${VISIBLE_DIALOG}`, '新建质检单弹窗2');
  await sleep(500);
  await setCompData('V52Qc', {
    form: {
      ownerId: '2001', warehouseId: '4201', skuId: '1', batchNo: `${BATCH}-B`, qty: 30,
      sourceType: 'MANUAL', sourceNo: `${BATCH}-SRC-B`, supplierId: '', freeze: false, remark: 'V5.2 UI 验收让步',
    },
  });
  await dialogClick('创建');
  await sleep(1300);
  const qcB = await firstColByText(`${BATCH}-B`);
  ok(!!qcB && qcB !== qcA, `新建第二张质检单：${qcB}`);

  await rowClick(qcB, '抽样录入');
  await waitFor(`${VISIBLE_DIALOG}`, '抽样录入弹窗2');
  await sleep(700);
  await compEval('V52Qc', `
    const it = vm.sampleItems.find(x => x.itemCode === 'QI-APPEARANCE');
    if (!it) return 'noitem';
    it.defectQty = 1;
    vm.sampleForm.inspector = '王芳';
    return 'ok';`);
  await sleep(300);
  await dialogClick('提交抽样结果');
  await sleep(1200);
  let rowB = await rowText(qcB);
  ok(rowB.includes('检验中'), `第二张单抽样后「检验中」：${rowB.replace(/\s+/g, ' ').slice(0, 120)}`);

  await rowClick(qcB, '判定');
  await waitFor(`${VISIBLE_DIALOG}`, '判定弹窗2');
  await sleep(700);
  await compEval('V52Qc', "vm.judgeForm.judgement = 'FAIL'; vm.judgeForm.note = '外观划伤 1 件'; return 'ok';");
  await dialogClick('提交判定');
  await sleep(1300);
  rowB = await rowText(qcB);
  ok(rowB.includes('不合格'), `判定 FAIL 后标签「不合格」：${rowB.replace(/\s+/g, ' ').slice(0, 120)}`);
  ok(rowB.includes('申请让步'), 'FAIL 且无让步时出现「申请让步」按钮');

  await rowClick(qcB, '申请让步');
  await waitFor(`${VISIBLE_DIALOG}`, '申请让步弹窗');
  await sleep(500);
  await setCompData('V52Qc', {
    concessionForm: { reason: '划伤不影响装配使用，客户同意让步接收', customerAgreeBy: '客户-王经理' },
  });
  await dialogClick('提交让步申请');
  await sleep(1300);
  rowB = await rowText(qcB);
  ok(rowB.includes('审批让步'), '提交让步申请后出现「审批让步」按钮');
  ok(rowB.includes('不合格'), '审批前判定仍为「不合格」');

  await rowClick(qcB, '审批让步');
  await waitFor(`${VISIBLE_DIALOG}`, '审批让步弹窗');
  await sleep(900);
  const approveDlg = await evaluate(`(${VISIBLE_DIALOG}).innerText || ''`);
  ok(approveDlg.includes('让步接收审批') && approveDlg.includes('划伤不影响装配'), '审批弹窗带出让步理由');
  await setCompData('V52Qc', { approveForm: { approved: true, comment: '同意让步接收' } });
  await dialogClick('提交审批');
  await sleep(1400);
  rowB = await rowText(qcB);
  ok(rowB.includes('让步接收'), `审批通过后判定改为「让步接收」：${rowB.replace(/\s+/g, ' ').slice(0, 120)}`);
  ok(sqlOne(`SELECT approve_status FROM wms_qc_concession WHERE qc_no = '${qcB}'`) === '2', '让步单落库 approve_status=2');
  ok(sqlOne(`SELECT judgement FROM wms_qc_order WHERE qc_no = '${qcB}'`) === 'CONCESSION', '质检单落库 judgement=CONCESSION');

  await rowClick(qcB, '关闭');
  await sleep(500);
  ok((await confirmBox()) === 'ok', '关闭质检单 B 确认');
  await sleep(1100);
  rowB = await rowText(qcB);
  ok(rowB.includes('已关闭'), `质检单 B 关闭：${rowB.replace(/\s+/g, ' ').slice(0, 120)}`);
  ok(sqlOne(`SELECT GROUP_CONCAT(status ORDER BY status) FROM wms_qc_order WHERE batch_no LIKE '${BATCH}%'`) === 'CLOSED,CLOSED', '两张质检单均已 CLOSED');

  // 批次追溯弹窗
  await pageClick('批次追溯');
  await waitFor(`${VISIBLE_DIALOG}`, '批次追溯弹窗');
  await sleep(500);
  await setCompData('V52Qc', { traceQuery: { batchNo: `${BATCH}-A`, qcNo: '' } });
  await dialogClick('追溯');
  await sleep(1000);
  const traceDlg = await evaluate(`(${VISIBLE_DIALOG}).innerText || ''`);
  ok(traceDlg.includes(qcA) && traceDlg.includes('LOCK'), '追溯弹窗显示质检单与 LOCK/UNLOCK 流水');
  await closeDialog();

  // ================= 页面二：质检基础配置 =================
  await navigate('/v52/qc-config', 'V5.2 质检基础配置');
  ok((await evaluate('(document.body.innerText || "").includes("V5.2 质检基础配置")')), '质检基础配置页加载');

  // 抽样规则
  await pageClick('新增抽样规则');
  await waitFor(`${VISIBLE_DIALOG}`, '抽样规则弹窗');
  await sleep(500);
  await setCompData('V52QcConfig', {
    ruleForm: {
      ruleCode: RULE_CODE, ruleName: 'UI 验收抽样规则', applyCategoryId: 43, aqlLevel: '1.0',
      sampleRatio: 0.25, sampleTable: '{"1":1,"50":5}', enabled: true, remark: 'ui e2e',
    },
  });
  await dialogClick('保存');
  await sleep(1100);
  ok((await rowText(RULE_CODE)).includes('UI 验收抽样规则'), `抽样规则 ${RULE_CODE} 已出现在列表`);
  await rowClick(RULE_CODE, '删除');
  await sleep(500);
  ok((await confirmBox()) === 'ok', '删除抽样规则确认');
  await sleep(1000);
  ok((await rowText(RULE_CODE)) === '', '抽样规则删除后列表不再显示');

  // 检验项目
  await clickTab('检验项目');
  await pageClick('新增检验项目');
  await waitFor(`${VISIBLE_DIALOG}`, '检验项目弹窗');
  await sleep(500);
  await setCompData('V52QcConfig', {
    itemForm: {
      itemCode: ITEM_CODE, itemName: 'UI 验收检验项', applyCategoryId: 0, inspectMethod: '目视',
      standard: '表面无划痕', required: false, enabled: true, remark: 'ui e2e',
    },
  });
  await dialogClick('保存');
  await sleep(1100);
  ok((await rowText(ITEM_CODE)).includes('UI 验收检验项'), `检验项目 ${ITEM_CODE} 已出现在列表`);
  await rowClick(ITEM_CODE, '删除');
  await sleep(500);
  await confirmBox();
  await sleep(1000);
  ok((await rowText(ITEM_CODE)) === '', '检验项目删除后列表不再显示');

  // 免检规则
  await clickTab('免检规则');
  await pageClick('新增免检规则');
  await waitFor(`${VISIBLE_DIALOG}`, '免检规则弹窗');
  await sleep(500);
  await setCompData('V52QcConfig', {
    exemptionForm: { exemptionType: 'SKU', refId: '2', reason: EXEMPT_REASON, enabled: true, remark: 'ui e2e' },
  });
  await dialogClick('保存');
  await sleep(1100);
  ok((await rowText(EXEMPT_REASON)).includes('WMS_SK'), `免检规则已保存并带出对象名称：${(await rowText(EXEMPT_REASON)).replace(/\s+/g, ' ').slice(0, 100)}`);
  await rowClick(EXEMPT_REASON, '删除');
  await sleep(500);
  await confirmBox();
  await sleep(1000);
  ok((await rowText(EXEMPT_REASON)) === '', '免检规则删除后列表不再显示');

  // ================= 页面三：主数据基座 =================
  await navigate('/v52/master', 'V5.2 主数据基座');
  ok((await evaluate('(document.body.innerText || "").includes("V5.2 主数据基座")')), '主数据基座页加载');

  // 供应商：新增 → 查询 → 编辑 → 删除
  await pageClick('新增供应商');
  await waitFor(`${VISIBLE_DIALOG}`, '供应商弹窗');
  await sleep(500);
  await setCompData('V52Master', {
    form: {
      supplierCode: SUP_CODE, supplierName: 'UI 验收供应商', contact: '张三', phone: '13800001111',
      address: 'UI 验收地址', status: true, remark: 'ui e2e',
    },
  });
  await dialogClick('保存');
  await sleep(1200);
  await compEval('V52Master', `vm.queries.supplier = ${JSON.stringify(SUP_CODE)}; return 'ok';`);
  await pageClick('查询');
  await sleep(1000);
  let supRow = await rowText(SUP_CODE);
  ok(supRow.includes(SUP_CODE) && supRow.includes('UI 验收供应商') && supRow.includes('启用'), `供应商新增并按编码查询命中：${supRow.replace(/\s+/g, ' ').slice(0, 110)}`);
  ok(sqlOne(`SELECT status FROM wms_supplier WHERE supplier_code = '${SUP_CODE}'`) === '1', '供应商落库 status=1（开关 true 转 1）');

  await rowClick(SUP_CODE, '编辑');
  await waitFor(`${VISIBLE_DIALOG}`, '编辑供应商弹窗');
  await sleep(500);
  await compEval('V52Master', "vm.form.contact = '李四'; return 'ok';");
  await dialogClick('保存');
  await sleep(1200);
  await pageClick('查询');
  await sleep(1000);
  supRow = await rowText(SUP_CODE);
  ok(supRow.includes('李四'), `供应商编辑联系人后列表显示「李四」：${supRow.replace(/\s+/g, ' ').slice(0, 110)}`);

  await rowClick(SUP_CODE, '删除');
  await sleep(500);
  ok((await confirmBox()) === 'ok', '删除供应商确认');
  await sleep(1100);
  ok((await rowText(SUP_CODE)) === '', '供应商删除后列表不再显示');
  ok(Number(sqlOne(`SELECT COUNT(*) FROM wms_supplier WHERE supplier_code = '${SUP_CODE}' AND deleted = 1`)) === 1, '供应商软删落库 deleted=1');

  // 承运商：新增（服务等级下拉）→ 删除
  await clickTab('承运商');
  await pageClick('新增承运商');
  await waitFor(`${VISIBLE_DIALOG}`, '承运商弹窗');
  await sleep(500);
  await setCompData('V52Master', {
    form: {
      carrierCode: CAR_CODE, carrierName: 'UI 验收承运商', serviceLevel: 'EXPRESS',
      contact: '王五', phone: '13900002222', status: true, remark: 'ui e2e',
    },
  });
  await dialogClick('保存');
  await sleep(1200);
  await compEval('V52Master', `vm.queries.carrier = ${JSON.stringify(CAR_CODE)}; return 'ok';`);
  await pageClick('查询');
  await sleep(1000);
  let carRow = await rowText(CAR_CODE);
  ok(carRow.includes(CAR_CODE) && carRow.includes('EXPRESS'), `承运商新增并带出服务等级 EXPRESS：${carRow.replace(/\s+/g, ' ').slice(0, 110)}`);
  await rowClick(CAR_CODE, '删除');
  await sleep(500);
  await confirmBox();
  await sleep(1100);
  ok((await rowText(CAR_CODE)) === '', '承运商删除后列表不再显示');

  // 库位温区：温区校验弹窗（SKU 1 NORMAL vs 库位 420102 NORMAL → 兼容）
  await clickTab('库位温区');
  ok((await evaluate('(document.body.innerText || "").includes("V51-R-GOOD") || (document.body.innerText || "").includes("库位编码")')), '库位温区页签加载');
  await pageClick('温区校验');
  await waitFor(`${VISIBLE_DIALOG}`, '温区校验弹窗');
  await sleep(500);
  await setCompData('V52Master', { checkForm: { skuId: '1', locationId: '420102' } });
  await dialogClick('校验');
  await sleep(1000);
  const checkDlg = await evaluate(`(${VISIBLE_DIALOG}).innerText || ''`);
  ok(checkDlg.includes('温区兼容'), `温区校验结果显示「温区兼容」：${checkDlg.replace(/\s+/g, ' ').slice(0, 140)}`);
  await closeDialog();

  cleanup();
  ok(sqlOne(`SELECT COUNT(*) FROM wms_qc_order WHERE batch_no LIKE '${BATCH}%'`) === '0', '质检夹具已清理');
  ok(sqlOne(`SELECT COUNT(*) FROM ${INV_DB}.wms_inventory WHERE id = ${INV_ID}`) === '0', '库存夹具已清理');
  console.log(`\nV5.2 UI 结果：${checks - failures}/${checks} 断言通过`);
  shutdown(failures ? 1 : 0);
}

main().catch((e) => {
  console.error(`\nV5.2 UI 失败：${e.message}`);
  try { cleanup(); console.error('夹具已清理'); } catch { /* ignore */ }
  shutdown(1);
});
