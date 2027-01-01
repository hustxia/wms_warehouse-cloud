#!/usr/bin/env node
/**
 * UI 实机验证：表单主数据下拉选 + 单据主从明细编辑。
 * 打开真实页面的编辑弹窗，检查 .el-select 渲染与业务名称回显，
 * 并验证入库单/出库单弹窗可增删明细行（同事务提交入口）。
 *
 * 用法：TOKEN=<sys_session.token> node scripts/ui-check-dropdowns.mjs
 */
import { spawn } from 'node:child_process';
import { existsSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createServer } from 'node:net';

const APP = process.env.APP_URL || 'http://127.0.0.1:9040';
const TOKEN = process.env.TOKEN || '';
if (!TOKEN) { console.error('缺少 TOKEN'); process.exit(2); }

const BROWSERS = [
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
];
const browser = BROWSERS.find(p => existsSync(p));
if (!browser) { console.error('未找到 Chrome / Edge'); process.exit(2); }

const TARGETS = [
  { name: '库位管理', path: '/wms_warehouse/base/wms_location/list', minSelects: 2 },
  { name: '入库单', path: '/wms_warehouse/inbound/wms_inbound_order/list', minSelects: 3, detail: true },
  { name: '出库单', path: '/wms_warehouse/outbound/wms_outbound_order/list', minSelects: 3, detail: true },
  { name: '库存查询', path: '/wms_warehouse/stock/wms_inventory/list', minSelects: 4 },
];

const sleep = (ms) => new Promise(r => setTimeout(r, ms));
const freePort = () => new Promise((res, rej) => {
  const srv = createServer();
  srv.listen(0, '127.0.0.1', () => { const p = srv.address().port; srv.close(() => res(p)); });
  srv.on('error', rej);
});
const profileDir = mkdtempSync(join(tmpdir(), 'wms-dd-'));
let child = null, ws = null;
function shutdown(code) {
  try { ws && ws.close(); } catch {}
  try { child && child.kill(); } catch {}
  try { rmSync(profileDir, { recursive: true, force: true }); } catch {}
  process.exit(code);
}

const consoleErrors = [], httpErrors = [];
let checks = 0, failures = 0;
function assert(cond, msg) {
  checks++;
  if (!cond) { failures++; console.error(`  FAIL  ${msg}`); }
  else console.log(`  PASS  ${msg}`);
}

async function main() {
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
    catch {}
    await sleep(200);
  }
  if (!ready) { console.error('浏览器调试端口未就绪'); shutdown(2); }

  const target = await (await fetch(
    `http://127.0.0.1:${debugPort}/json/new?${encodeURIComponent('about:blank')}`, { method: 'PUT' })).json();
  ws = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((res, rej) => { ws.onopen = res; ws.onerror = () => rej(new Error('WebSocket 连接失败')); });

  let seq = 0;
  const pending = new Map();
  ws.onmessage = (e) => {
    const msg = JSON.parse(e.data);
    if (msg.id && pending.has(msg.id)) { pending.get(msg.id)(msg); pending.delete(msg.id); return; }
    const p = msg.params || {};
    if (msg.method === 'Runtime.consoleAPICalled' && p.type === 'error') {
      consoleErrors.push((p.args || []).map(a => a.value ?? a.description ?? a.type).join(' ').slice(0, 240));
    } else if (msg.method === 'Network.responseReceived' && p.response?.status >= 400) {
      httpErrors.push(`${p.response.status} ${p.response.url}`.slice(0, 240));
    }
  };
  const send = (method, params = {}) => new Promise((res, rej) => {
    const id = ++seq;
    pending.set(id, m => m.error ? rej(new Error(`${method}: ${m.error.message}`)) : res(m.result));
    ws.send(JSON.stringify({ id, method, params }));
  });
  const evaluate = async (expression) => {
    const r = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
    return r.result.value;
  };

  await send('Runtime.enable');
  await send('Network.enable');
  await send('Page.enable');
  await send('Emulation.setDeviceMetricsOverride', { width: 1440, height: 1000, deviceScaleFactor: 1, mobile: false });
  await send('Page.addScriptToEvaluateOnNewDocument', {
    source: `try {
      localStorage.setItem('token', ${JSON.stringify(TOKEN)});
      localStorage.setItem('username', 'admin');
      localStorage.setItem('perms', JSON.stringify(['*:*:*']));
    } catch (e) {}`,
  });

  for (const t of TARGETS) {
    const ce0 = consoleErrors.length, he0 = httpErrors.length;
    await send('Page.navigate', { url: APP.replace(/\/+$/, '') + '/#' + t.path });
    await sleep(3200);
    // 打开首个「编辑」弹窗，验证外键是下拉选且显示名称
    const clicked = await evaluate(`(() => {
      const b = [...document.querySelectorAll('button')].find(x => (x.innerText || '').trim() === '编辑' && x.offsetParent !== null);
      if (!b) return false; b.click(); return true;
    })()`);
    assert(clicked === true, `${t.name} 编辑按钮可点击`);
    await sleep(1200);
    const info = JSON.parse(await evaluate(`(() => {
      const dlg = [...document.querySelectorAll('.el-dialog')]
        .find(d => { const w = d.closest('.el-dialog__wrapper'); return !w || w.style.display !== 'none'; });
      if (!dlg) return JSON.stringify({ shown: false });
      const sels = [...dlg.querySelectorAll('.el-select')];
      const values = sels.map(s => {
        const inp = s.querySelector('input.el-input__inner');
        return (inp && inp.value) || '';
      });
      const options = [...dlg.querySelectorAll('.el-select-dropdown__item')].map(o => (o.innerText || '').trim());
      return JSON.stringify({
        shown: true,
        selects: sels.length,
        values,
        numericValues: values.filter(v => /^\\d+$/.test(v.trim())).length,
        optionCount: options.length,
        numericOptions: options.filter(o => /^\\d+$/.test(o)).length,
        addDetailBtn: [...dlg.querySelectorAll('button')].some(b => (b.innerText || '').includes('新增明细行')),
        detailRows: dlg.querySelectorAll('.el-table__body-wrapper .el-table__row').length,
      });
    })()`));
    assert(info.shown, `${t.name} 编辑弹窗正常打开`);
    assert(info.selects >= t.minSelects, `${t.name} 弹窗含 ${info.selects} 个下拉选（要求 ≥ ${t.minSelects}）`);
    assert(info.numericValues === 0, `${t.name} 下拉选无裸数字回显（${info.numericValues} 个，当前值=${JSON.stringify(info.values)}）`);
    assert(info.optionCount > 0 && info.numericOptions === 0,
      `${t.name} 下拉选项共 ${info.optionCount} 项且全部为业务名称（裸数字 ${info.numericOptions}）`);
    if (t.detail) {
      assert(info.addDetailBtn, `${t.name} 弹窗含「新增明细行」入口`);
      const before = info.detailRows;
      const addClicked = await evaluate(`(() => {
        const b = [...document.querySelectorAll('.el-dialog button')].find(x => (x.innerText || '').includes('新增明细行') && x.offsetParent !== null);
        if (!b) return false; b.click(); return true;
      })()`);
      await sleep(500);
      const after = JSON.parse(await evaluate(`(() => {
        const dlg = [...document.querySelectorAll('.el-dialog')]
          .find(d => { const w = d.closest('.el-dialog__wrapper'); return !w || w.style.display !== 'none'; });
        return JSON.stringify({
          rows: dlg.querySelectorAll('.el-table__body-wrapper .el-table__row').length,
          selects: dlg.querySelectorAll('.el-table .el-select').length,
        });
      })()`));
      assert(addClicked === true && after.rows === before + 1,
        `${t.name} 点击「新增明细行」后明细从 ${before} → ${after.rows} 行`);
      assert(after.selects >= 1, `${t.name} 明细行含 SKU 下拉选 ${after.selects} 个`);
    }
    assert(consoleErrors.length === ce0, `${t.name} console error 0 条`);
    assert(httpErrors.length === he0, `${t.name} HTTP >=400 0 条`);
    await evaluate(`(() => { [...document.querySelectorAll('.el-dialog__headerbtn')].forEach(b => b.click()); })()`);
    await sleep(300);
  }
  console.log(`\n结果：${checks - failures}/${checks} 断言通过`);
  shutdown(failures === 0 ? 0 : 1);
}

main().catch(e => { console.error('UI CHECK FAILED:', e.message); shutdown(1); });
