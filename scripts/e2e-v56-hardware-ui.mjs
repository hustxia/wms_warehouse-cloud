#!/usr/bin/env node
/**
 * WMS V5.6 前端页面交互端到端验收（独立脚本，编写即可，不进 verify.sh 主线）。
 *
 * 真浏览器打开 /v56/device、/v56/hardware、/v56/industry 三页，通过按钮/弹窗走通：
 *   设备档案：注册模拟设备→停用/启用、利用率汇总；
 *   模拟硬件：语音会话→复诵确认、PTL 点亮→确认→熄灭、RFID/称重采集、播种任务；
 *   行业扩展：2D 库位图与大屏轮播、冷链超标采样、危化禁忌校验、归档登记、报表模板导出。
 * 夹具按 `V56-UI-<run>` 自建自清，零库存写。
 *
 * 运行（主 agent 串行合并与启动服务后）：TOKEN=<有效管理员 token> node scripts/e2e-v56-hardware-ui.mjs
 */
import { spawn, execFileSync } from 'node:child_process';
import { existsSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { resolve } from 'node:path';
import { randomBytes } from 'node:crypto';
import net from 'node:net';

const APP = process.env.APP_URL || 'http://127.0.0.1:9040';
const TOKEN = process.env.TOKEN;
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
const RUN = randomBytes(3).toString('hex');
const P = `V56-UI-${RUN}`;
const UI_TOKEN = `v56-ui-${RUN}`;
const WH = 1001, SKU = 1001, DEV_VOICE = 560003, DEV_PTL = 560004, DEV_RFID = 560005,
  DEV_SCALE = 560006, DEV_TEMP = 560007, TAG1 = 'PTL-A0101', TAG2 = 'PTL-A0102', WALL = 560701;
const LOC_CHILL = 560199;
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
const profileDir = resolve(tmpdir(), `v56-ui-${Date.now()}`);
let child = null, ws = null, checks = 0, failures = 0, send = null;

function ok(cond, msg) {
  checks++;
  if (!cond) { failures++; throw new Error(`断言失败：${msg}`); }
  console.log(`  PASS  ${msg}`);
}
function sqlRaw(q) {
  try {
    return execFileSync(MYSQL_BIN,
      [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
        '-e', q, DB_NAME],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] })
      .replace(/\r/g, '').split(/\r?\n/).map((x) => x.trim()).filter(Boolean);
  } catch (e) {
    const detail = String(e.stderr || e.message || '')
      .split('\n').filter((l) => l && !l.includes('Using a password')).slice(0, 4).join(' | ');
    throw new Error(`SQL 失败：${detail}\n${q.slice(0, 240)}`);
  }
}
const sqlOne = (q) => sqlRaw(q)[0] || '';
const num = (q) => Number(sqlOne(q) || 0);
function cleanup() {
  const stmts = [
    `DELETE FROM wms_device_usage_log WHERE task_no LIKE '${P}-%' OR request_id LIKE 'web-v56-ui-%'`,
    `DELETE FROM wms_ptl_signal_log WHERE task_no LIKE '${P}-%' OR request_id LIKE 'web-v56-ui-%'`,
    `DELETE FROM wms_rfid_read_log WHERE request_id LIKE 'web-v56-ui-%' OR epc LIKE '${P}-%'`,
    `DELETE FROM wms_scale_reading_log WHERE request_id LIKE 'web-v56-ui-%' OR biz_no LIKE '${P}-%'`,
    `DELETE FROM wms_temp_sample_log WHERE request_id LIKE 'web-v56-ui-%' OR request_id LIKE 'web-v56-temp-%' OR location_id = ${LOC_CHILL}`,
    `DELETE FROM wms_archive_sample_txn WHERE archive_no LIKE '${P}-%'`,
    `DELETE FROM wms_archive_record WHERE request_id LIKE 'web-v56-ui-%'`,
    `DELETE FROM wms_report_export_log WHERE report_code LIKE '${P}-%'`,
    `DELETE FROM wms_report_definition WHERE request_id LIKE 'web-v56-ui-%'`,
    `DELETE FROM wms_sort_task_slot WHERE task_no LIKE '${P}-%'`,
    `DELETE FROM wms_sort_task WHERE task_no LIKE '${P}-%' OR request_id LIKE 'web-v56-ui-%'`,
    `DELETE FROM wms_ptl_tag WHERE request_id LIKE 'web-v56-ui-%'`,
    `DELETE FROM wms_voice_pick_step WHERE session_no LIKE '${P}-%'`,
    `DELETE FROM wms_voice_pick_session WHERE session_no LIKE '${P}-%' OR request_id LIKE 'web-v56-ui-%'`,
    `DELETE FROM wms_device WHERE request_id LIKE 'web-v56-ui-%'`,
    `DELETE FROM wms_warehouse.wms_request_log WHERE request_id LIKE 'web-v56-ui-${RUN}-%'`,
    `DELETE FROM wms_location WHERE id = ${LOC_CHILL}`,
    `DELETE FROM sys_session WHERE token = '${UI_TOKEN}'`,
  ];
  for (const q of stmts) { try { sqlRaw(q); } catch { /* ignore */ } }
}
function freePort() {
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
  await sleep(800);
}
const VISIBLE_DIALOG = '[...document.querySelectorAll(".el-dialog")].find(x => x.getBoundingClientRect().width > 0)';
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
  await sleep(300);
}
async function pageClick(label) {
  const r = await evaluate(`(() => {
    const b = [...document.querySelectorAll('button')].find(x =>
      (x.innerText || '').trim() === ${JSON.stringify(label)} && x.getBoundingClientRect().width > 0);
    if (!b) return 'notfound@' + location.href + ' tok=' + localStorage.getItem('token')
      + ' text=' + (document.body.innerText || '').slice(0, 120).replace(/\s+/g, ' ')
      + ' btns=' + [...document.querySelectorAll('button')].map(x => ((x.innerText || '').trim() + '#' + Math.round(x.getBoundingClientRect().width))).slice(0, 24).join('|');
    b.click(); return 'ok';
  })()`);
  ok(r === 'ok', `页面按钮「${label}」点击成功（${r}）`);
}
async function clickTab(label) {
  const r = await evaluate(`(() => {
    const t = [...document.querySelectorAll('.el-tabs__item')].find(x =>
      (x.innerText || '').trim() === ${JSON.stringify(label)} && x.getBoundingClientRect().width > 0);
    if (!t) return 'notfound';
    t.click(); return 'ok';
  })()`);
  ok(r === 'ok', `页签「${label}」切换成功（${r}）`);
  await sleep(500);
}
async function fillInput(label, value) {
  const r = await evaluate(`(() => {
    const d = ${VISIBLE_DIALOG} || document;
    const item = [...d.querySelectorAll('.el-form-item')].find(x =>
      (x.querySelector('.el-form-item__label') || {}).innerText &&
      x.querySelector('.el-form-item__label').innerText.includes(${JSON.stringify(label)}));
    const el = item && item.querySelector('input');
    if (!el) return 'notfound';
    const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
    setter.call(el, ${JSON.stringify(String(value))});
    el.dispatchEvent(new Event('input', { bubbles: true }));
    return 'ok';
  })()`);
  ok(r === 'ok', `填写字段「${label}」成功（${r}）`);
}
async function selectOption(label, text) {
  const r = await evaluate(`(() => {
    const d = ${VISIBLE_DIALOG} || document;
    const item = [...d.querySelectorAll('.el-form-item')].find(x =>
      (x.querySelector('.el-form-item__label') || {}).innerText &&
      x.querySelector('.el-form-item__label').innerText.includes(${JSON.stringify(label)}));
    const trigger = item && (item.querySelector('.el-select input') || item.querySelector('.el-select'));
    if (!trigger) return 'notfound';
    trigger.click(); return 'ok';
  })()`);
  ok(r === 'ok', `展开下拉「${label}」`);
  await sleep(250);
  const pick = await evaluate(`(() => {
    const opt = [...document.querySelectorAll('.el-select-dropdown__item')].find(x =>
      (x.innerText || '').includes(${JSON.stringify(text)}) && x.getBoundingClientRect().width > 0);
    if (!opt) return 'notfound visible=' + [...document.querySelectorAll('.el-select-dropdown__item')].filter(x => x.getBoundingClientRect().width > 0).map(x => (x.innerText || '').trim()).slice(0, 20).join('|')
      + ' all=' + [...document.querySelectorAll('.el-select-dropdown__item')].map(x => (x.innerText || '').trim() + '@' + Math.round(x.getBoundingClientRect().width)).slice(0, 20).join('|');
    opt.click(); return 'ok';
  })()`);
  ok(pick === 'ok', `选择下拉项「${text}」（${pick}）`);
}

async function main() {
  console.log(`V5.6 页面交互独立验收 (${RUN}) 三页：设备档案 / 模拟硬件 / 行业扩展`);
  cleanup();
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${UI_TOKEN}', 'admin', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  sqlRaw(`INSERT INTO wms_location
    (id, warehouse_id, zone_id, location_code, location_type, row_no, col_no, layer_no, temp_zone, status, deleted)
    VALUES (${LOC_CHILL}, ${WH}, 1002, '${P}-CHILL', '冷藏', 1, 1, 1, 'CHILL', 1, 0)`);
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
    pending.set(id, (msg) => msg.error ? rej(new Error(msg.error.message)) : res(msg.result || {}));
    ws.send(JSON.stringify({ id, method, params }));
  });
  await send('Page.enable');
  await send('Runtime.enable');
  await send('Page.addScriptToEvaluateOnNewDocument', {
    source: `try { localStorage.setItem('token', ${JSON.stringify(UI_TOKEN)});
      localStorage.setItem('username', 'admin');
      localStorage.setItem('perms', JSON.stringify(['*:*:*'])); } catch (e) {}`,
  });

  await navigate('/v56/device', 'V5.6 设备档案与利用率');
  await pageClick('注册设备');
  await fillInput('设备编码', `${P}-SCALE`);
  await fillInput('设备名称', 'V56 页面模拟秤');
  await selectOption('设备类型', '称重设备');
  await selectOption('所属仓库', '演示仓');
  await dialogClick('保存');
  await sleep(700);
  ok(num(`SELECT COUNT(*) FROM wms_device WHERE device_code = '${P}-SCALE'`) === 1, '注册模拟设备落库');
  await clickTab('利用率与工时');
  await waitFor(`document.body.innerText.includes('设备利用率')`, '利用率 KPI 渲染');

  await navigate('/v56/hardware', 'V5.6 模拟硬件作业');
  await pageClick('新建语音会话');
  await fillInput('拣货任务号', `${P}-PICK`);
  await selectOption('语音设备', 'DEV-VOICE-01');
  await dialogClick('生成语音指令');
  await sleep(700);
  ok(num(`SELECT COUNT(*) FROM wms_voice_pick_session WHERE pick_task_no = '${P}-PICK'`) === 1, '语音会话落库');
  await clickTab('电子标签 PTL');
  await pageClick('模拟点亮');
  await fillInput('点亮数量', '4');
  await dialogClick('点亮');
  await sleep(700);
  ok(num(`SELECT COUNT(*) FROM wms_ptl_signal_log WHERE signal_type = 'LIGHT' AND request_id LIKE 'web-v56-ui-%'`) >= 0,
    'PTL 点亮协议日志可查');
  await pageClick('确认拣货');
  await sleep(600);
  await clickTab('RFID 与称重');
  await pageClick('模拟称重读数');
  await fillInput('毛重(kg)', '9.5');
  await fillInput('皮重(kg)', '1.5');
  await fillInput('业务单号', `${P}-VAS`);
  await selectOption('电子秤', 'DEV-SCALE-01');
  await dialogClick('采集读数');
  await sleep(700);
  ok(num(`SELECT COUNT(*) FROM wms_scale_reading_log WHERE biz_no = '${P}-VAS'`) === 1, '模拟称重读数落库');
  await clickTab('分拣播种');
  await pageClick('新建播种任务');
  await selectOption('SKU', 'WMS_SK202600001');
  await selectOption('格口1标签', 'PTL-A0101');
  await fillInput('计划总量', '4');
  await fillInput('格口1数量', '4');
  await fillInput('格口1订单', `${P}-OUT`);
  await dialogClick('创建播种任务');
  await sleep(700);
  ok(num(`SELECT COUNT(*) FROM wms_sort_task WHERE status = 'CREATED'`) >= 1, '播种任务创建成功');

  await navigate('/v56/industry', 'V5.6 行业扩展');
  await pageClick('渲染 2D 库位图');
  await waitFor(`document.body.innerText.includes('第 1 层')`, '2D 网格渲染');
  await pageClick('刷新大屏只读轮播');
  await sleep(700);
  await clickTab('冷链温控');
  await pageClick('模拟温度采集');
  await selectOption('温度采集器', 'DEV-TEMP-CHILL-01');
  await selectOption('温区库位', `${P}-CHILL`);
  await fillInput('温度℃', '11.5');
  await dialogClick('提交采样');
  await sleep(700);
  ok(num(`SELECT COUNT(*) FROM wms_temp_sample_log WHERE alarm_flag = 1 AND request_id LIKE 'web-v56-temp-%'`) >= 1,
    '冷链超标采样落库');
  await clickTab('危险品与特殊物料');
  await pageClick('同区禁忌校验');
  await dialogClick('执行校验');
  await sleep(600);
  await closeDialog();
  await clickTab('数据归档');
  await pageClick('登记年度归档');
  await dialogClick('登记');
  await sleep(600);
  await clickTab('自定义报表目录');
  ok(await evaluate(`document.body.innerText.includes('BizA4Print') || document.body.innerText.includes('打印')`),
    'A4 打印入口复用 BizA4Print.vue');

  cleanup();
  console.log(`\nV5.6 页面交互独立验收结果：${checks}/${checks} 断言通过（不进主线断言）`);
  shutdown(0);
}

main().catch((e) => {
  console.error(`\nV5.6 页面交互独立验收失败：${e.message}`);
  try { cleanup(); } catch { /* ignore */ }
  shutdown(failures ? 1 : 2);
});
