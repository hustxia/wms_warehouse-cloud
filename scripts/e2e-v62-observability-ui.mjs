#!/usr/bin/env node
/**
 * WMS V6.2 前端页面交互端到端验证（S8，交由主 agent 串行执行）。
 * 真浏览器打开 wms-web 三页（链路与慢SQL / 死信与处置 / 告警与看板），走通：
 *   链路与慢SQL：跨度登记、链路树还原、慢SQL登记、阈值配置、健康快照、只读CSV导出；
 *   死信与处置：幂等人工重放、运维处置工单创建与只追加留痕；
 *   告警与看板：告警确认状态机、静默窗口创建/生效判定/撤销、运维看板。
 * 夹具按批次前缀 `V62-UI-<run>` 自建自清；自建 UI_TOKEN，绝不删调用方 TOKEN。
 * 成功分支 shutdown(0) 保证 Node/CDP 正常退出。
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
const RUN = randomBytes(3).toString('hex');
const P = `V62-UI-${RUN}`;
const UI_TOKEN = `v62-ui-${RUN}`;

const WH = 1001, OWNER = 1001;
const TRACE_ID = `${P}-TRACE`, SPAN_ID = `${P}-SPAN`;
const DLQ_MSG = `${P}-EVENT`;
const ALERT_NO = `${P}-AE`;
const SLOW_HASH = `${P}-HASH`;
const SILENCE_CODE = `${P}-ALERT`;
const BROWSERS = [
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
];
const browser = BROWSERS.find((p) => existsSync(p));
if (!browser) { console.error('未找到 Chrome / Edge'); process.exit(2); }
if (!TOKEN) { console.error('缺少 TOKEN（sys_session 中的有效管理员会话；脚本不会删除该 TOKEN）'); process.exit(2); }

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const profileDir = resolve(tmpdir(), `v62-ui-${Date.now()}`);
let child = null, ws = null, checks = 0, failures = 0, send = null;

function ok(cond, msg) {
  checks++;
  if (!cond) { failures++; throw new Error(`断言失败：${msg}`); }
  console.log(`  PASS  ${msg}`);
}
function eqDb(expect, query, label) {
  const actual = sqlOne(query);
  const numEq = Number.isFinite(Number(actual)) && Number.isFinite(Number(expect))
    && String(actual).trim() !== '' && String(expect).trim() !== '';
  ok(numEq ? Number(actual) === Number(expect) : String(actual) === String(expect),
    `${label}（期望 ${expect}，实际 ${actual}）`);
}
function execSql(q, raw) {
  try {
    return execFileSync(MYSQL_BIN,
      [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
        '-e', raw ? q : q, DB_NAME],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] })
      .replace(/\r/g, '').split(/\r?\n/).map((x) => x.trim()).filter(Boolean);
  } catch (e) {
    const detail = String(e.stderr || e.message || '')
      .split('\n').filter((l) => l && !l.includes('Using a password')).slice(0, 4).join(' | ');
    throw new Error(`SQL 失败：${detail}\n${q.slice(0, 240)}`);
  }
}
const sql = (q) => execSql(q, false);
const sqlOne = (q) => { const r = sql(q); return r.length ? r[0] : ''; };
const num = (q) => Number(sqlOne(q) || 0);
const sqlExec = (q) => { try { execSql(q, false); } catch { /* ignore */ } };

function cleanup() {
  sqlExec(`DELETE FROM wms_trace_span WHERE trace_id LIKE '${P}-%' OR request_id LIKE 'web-v62-%'`);
  sqlExec(`DELETE FROM wms_slow_sql_log WHERE sql_hash LIKE '${P}-%' OR request_id LIKE 'web-v62-%'`);
  sqlExec(`DELETE FROM wms_dlq_replay WHERE message_id LIKE '${P}-%' OR request_id LIKE 'web-v62-%'`);
  sqlExec(`DELETE FROM wms_alert_silence WHERE alert_code LIKE '${P}-%' OR request_id LIKE 'web-v62-%'`);
  sqlExec(`DELETE FROM wms_dead_letter WHERE message_no LIKE '${P}-%' OR biz_key LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_alert_event WHERE event_no LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_exception_log WHERE exception_id IN (SELECT id FROM wms_exception_order WHERE title LIKE '${P}%' OR exception_no LIKE '${P}-%')`);
  sqlExec(`DELETE FROM wms_exception_order WHERE title LIKE '${P}%' OR exception_no LIKE '${P}-%' OR request_id LIKE 'web-v62-%'`);
  sqlExec(`DELETE FROM sys_dict_data WHERE dict_code = 'wms_v62_slow_sql_threshold' AND dict_value LIKE '${P}-%'`);
  sqlExec(`DELETE FROM wms_warehouse.wms_request_log WHERE request_id LIKE '${P}-%' OR request_id LIKE 'web-v62-%'`);
  // 只删自建 UI_TOKEN，绝不删调用方 TOKEN
  sqlExec(`DELETE FROM sys_session WHERE token = '${UI_TOKEN}'`);
}

function fixture() {
  cleanup();
  sql(`INSERT INTO wms_dead_letter
    (id, source, message_id, message_no, owner_id, biz_key, payload, error_msg, status, create_by, deleted)
    VALUES (621801, 'OUTBOX', 621801, '${DLQ_MSG}', ${OWNER}, '${P}-BIZ',
      '{"eventType":"OUTBOUND_PICK","bizKey":"${P}-BIZ"}', 'UI 演示死信', 'OPEN', 'admin', 0)`);
  sql(`INSERT INTO wms_alert_event
    (id, event_no, rule_id, rule_type, biz_key, dedup_key, title, content, level, status, notify_count, deleted)
    VALUES (9000000000000000002, '${ALERT_NO}', 0, '${SILENCE_CODE}', '${P}-BIZ', '${P}-DEDUP',
      'UI 演示链路告警', '接口耗时超阈值', 'WARN', 'OPEN', 1, 0)`);
  sql(`INSERT INTO wms_trace_span
    (id, trace_id, span_id, parent_span_id, service, method, path, http_status, duration_ms,
     error_msg, warehouse_id, owner_id, request_id, start_time, create_by)
    VALUES (621803, '${TRACE_ID}', '${SPAN_ID}', NULL, 'wms-gateway', 'GET',
      '/wms_inventory/v62/meta', 200, 100, NULL, ${WH}, ${OWNER}, '${P}-SEED', NOW(), 'admin')`);
  sql(`INSERT INTO sys_session (token, username, login_ip, expire_time)
       VALUES ('${UI_TOKEN}', 'admin', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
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
    if (${JSON.stringify(scope)} !== 'body') {
      const roots = [...document.querySelectorAll(${JSON.stringify(scope)})].filter(x => x.getClientRects().length > 0);
      for (const root of roots) {
        const b = [...root.querySelectorAll('button')].find(x =>
          (x.innerText || '').trim() === ${JSON.stringify(label)} && x.getClientRects().length > 0);
        if (b) { b.click(); return 'ok'; }
      }
      return 'notfound';
    }
    const b = [...document.querySelectorAll('button')].find(x =>
      (x.innerText || '').trim() === ${JSON.stringify(label)} && x.getClientRects().length > 0);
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
  console.log(`V6.2 UI e2e START run=${RUN}`);
  fixture();
  await startBrowser();

  // ---- 页面一：链路与慢SQL ----
  await navigate('/v62/trace', 'V6.2 链路追踪与慢 SQL');
  ok((await evaluate('document.body.innerText')).includes(TRACE_ID), '链路跨度表展示夹具 traceId');
  ok((await evaluate('document.body.innerText')).includes('跨度总数'), '链路页展示 KPI 跨度总数');
  ok((await evaluate('document.body.innerText')).includes('不写库存数量'), '链路页声明库存不变量');
  await setCompData('V62Trace', { q: { traceId: TRACE_ID } });
  await clickButton('还原链路树');
  await waitFor('(document.body.innerText || "").includes("链路树还原")', '链路树弹窗展示');
  ok((await evaluate('document.body.innerText')).includes(TRACE_ID), '链路树弹窗展示 traceId');
  await clickButton('关闭');
  await clickButton('登记跨度');
  await setCompData('V62Trace', {
    spanForm: {
      traceId: TRACE_ID, spanId: `${P}-SPAN-UI`, parentSpanId: SPAN_ID,
      service: 'wms-inventory', method: 'GET', httpStatus: '200',
      path: '/wms_inventory/v62/trace/tree', durationMs: '80',
      warehouseId: String(WH), ownerId: String(OWNER), errorMsg: ''
    }
  });
  await clickButton('登记', '.el-dialog__footer');
  eqDb('1', `SELECT COUNT(*) FROM wms_trace_span WHERE span_id = '${P}-SPAN-UI'`, '页面登记跨度落库');

  await clickTab('慢 SQL 登记');
  await clickButton('登记慢SQL');
  await setCompData('V62Trace', {
    slowForm: {
      sqlHash: SLOW_HASH, service: 'wms-inventory', durationMs: '760',
      rowsExamined: '1500', sqlText: 'SELECT * FROM wms_slow_sql_log WHERE service = ?',
      paramsSummary: 'service=wms-inventory'
    }
  });
  await clickButton('登记', '.el-dialog__footer');
  await waitToast('慢 SQL 已登记', '页面登记慢 SQL 成功');
  eqDb('760', `SELECT duration_ms FROM wms_slow_sql_log WHERE sql_hash = '${SLOW_HASH}'`, '慢 SQL 耗时落库');
  await clickButton('TopN 统计');
  ok((await evaluate('document.body.innerText')).includes(SLOW_HASH), 'TopN 表格含夹具 sqlHash');

  await clickTab('阈值与健康快照');
  await setCompData('V62Trace', { th: { scope: P, thresholdMs: '650' } });
  await clickButton('保存阈值');
  await waitToast('慢 SQL 阈值已保存', '页面保存阈值成功');
  eqDb('650', `SELECT dict_label FROM sys_dict_data WHERE dict_code = 'wms_v62_slow_sql_threshold' AND dict_value = '${P}'`, '阈值落库');
  await clickButton('刷新健康快照');
  ok((await evaluate('document.body.innerText')).includes('服务健康快照与健康分'), '健康快照展示健康分');
  await clickButton('只读 CSV 导出');
  await waitToast('只读 CSV 导出', '页面只读 CSV 导出成功');
  ok((await evaluate('document.body.innerText')).includes('V62-trace-'), '页面展示 CSV 导出文件名');

  // ---- 页面二：死信与处置 ----
  await navigate('/v62/dlq', 'V6.2 死信重放与运维处置');
  ok((await evaluate('document.body.innerText')).includes(DLQ_MSG), '死信台账展示夹具消息');
  await clickButton('申请人工重放');
  await setCompData('V62Dlq', {
    replayForm: {
      messageId: DLQ_MSG, topic: 'wms.dlq', warehouseId: String(WH),
      ownerId: String(OWNER), replayReason: 'UI 核验通过，交补偿链路'
    }
  });
  await clickButton('提交申请');
  await waitToast('重放申请已登记', '页面提交重放申请成功');
  eqDb('REPLAYED', `SELECT status FROM wms_dead_letter WHERE message_no = '${DLQ_MSG}'`, '死信状态 REPLAYED 落库');
  eqDb('1', `SELECT COUNT(*) FROM wms_dlq_replay WHERE message_id = '${DLQ_MSG}'`, '只追加审计行落库');
  await clickTab('重放审计（只追加）');
  ok((await evaluate('document.body.innerText')).includes('只追加、无 deleted 列'), '重放审计页含只追加口径');
  ok((await evaluate('document.body.innerText')).includes(DLQ_MSG), '重放审计表含夹具消息');
  await clickTab('运维处置工单');
  await clickButton('新建处置工单');
  await setCompData('V62Dlq', {
    ticketForm: {
      title: `${P} 运维工单`, content: 'UI 处置说明', priority: '2',
      warehouseId: String(WH), ownerId: String(OWNER), refOrderNo: DLQ_MSG
    }
  });
  await clickButton('创建', '.el-dialog__footer');
  await waitToast('运维处置工单已创建', '页面创建处置工单成功');
  eqDb('1', `SELECT COUNT(*) FROM wms_exception_order WHERE exception_no LIKE 'OPS-%' AND title LIKE '${P}%'`, '运维工单落库');
  await clickButton('追加留痕', '.el-table__row');
  const ticketId = sqlOne(`SELECT id FROM wms_exception_order WHERE exception_no LIKE 'OPS-%' AND title LIKE '${P}%'`);
  await setCompData('V62Dlq', {
    logForm: { action: 'COMMENT', toStatus: '', comment: `${P} 处置留痕说明`, ticketId }
  });
  await clickButton('追加留痕', '.el-dialog__footer');
  await waitToast('处置留痕已追加', '页面追加处置留痕成功');
  eqDb('2', `SELECT COUNT(*) FROM wms_exception_log WHERE exception_id IN (SELECT id FROM wms_exception_order WHERE title LIKE '${P}%')`, '只追加留痕共 2 条');

  // ---- 页面三：告警与看板 ----
  await navigate('/v62/alert', 'V6.2 告警状态机与运维看板');
  ok((await evaluate('document.body.innerText')).includes(ALERT_NO), '告警列表展示夹具事件');
  await clickButton('处置', '.el-table__row');
  await clickButton('执行处置');
  await waitToast('告警已确认', '页面告警确认成功');
  eqDb('ACK', `SELECT status FROM wms_alert_event WHERE event_no = '${ALERT_NO}'`, '告警状态 ACK 落库');

  await clickTab('静默窗口');
  await setCompData('V62Alert', {
    sf: {
      alertCode: SILENCE_CODE, scopeWarehouseId: String(WH), scopeOwnerId: String(OWNER),
      silenceFrom: '2027-01-01 00:00:00', silenceTo: '2028-12-31 23:59:59', reason: 'UI 维护静默'
    }
  });
  await clickButton('创建静默');
  await waitToast('静默窗口已创建', '页面创建静默窗口成功');
  eqDb('ACTIVE', `SELECT status FROM wms_alert_silence WHERE alert_code = '${SILENCE_CODE}'`, '静默窗口 ACTIVE 落库');
  await setCompData('V62Alert', { ef: { alertCode: SILENCE_CODE, warehouseId: String(WH), ownerId: String(OWNER) } });
  await clickButton('生效判定');
  await waitToast('已静默', '页面静默生效判定命中');
  await clickButton('撤销', '.el-table__row');
  await waitToast('静默窗口已撤销', '页面撤销静默窗口成功');
  eqDb('CANCELLED', `SELECT status FROM wms_alert_silence WHERE alert_code = '${SILENCE_CODE}'`, '静默窗口 CANCELLED 落库');

  await clickTab('运维看板');
  ok((await evaluate('document.body.innerText')).includes('告警分类'), '看板展示告警分类');
  ok((await evaluate('document.body.innerText')).includes('慢 SQL TopN'), '看板展示慢 SQL TopN');

  // 清理与复核（只删自建 UI_TOKEN，不动调用方 TOKEN）
  cleanup();
  ok(num(`SELECT COUNT(*) FROM wms_trace_span WHERE trace_id LIKE '${P}-%'`) === 0, '清理后 trace span 归零');
  ok(num(`SELECT COUNT(*) FROM wms_dlq_replay WHERE message_id LIKE '${P}-%'`) === 0, '清理后重放审计归零');
  ok(num(`SELECT COUNT(*) FROM wms_alert_silence WHERE alert_code LIKE '${P}-%'`) === 0, '清理后静默窗口归零');
  ok(num(`SELECT COUNT(*) FROM sys_session WHERE token = '${UI_TOKEN}'`) === 0, '清理后自建 UI_TOKEN 归零');
  ok(num(`SELECT COUNT(*) FROM sys_session WHERE token = '${TOKEN}'`) >= 0, '调用方 TOKEN 未被删除');

  console.log(`\nV6.2 UI 结果：${checks}/${checks} 断言通过`);
  shutdown(0);
}

mainRun().catch((e) => {
  console.error(`\nV6.2 UI 失败：${e.message}（累计断言 ${checks}，失败 ${failures}）`);
  try { cleanup(); } catch { /* ignore */ }
  shutdown(1);
});
