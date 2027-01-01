#!/usr/bin/env node
/**
 * WMS V5.6 行业扩展与硬件 独立端到端验收脚本（模拟口径，不进 verify.sh 主线）。
 *
 * 门槛与假设：无真实硬件/危化资质/归档文件/BI 选型，按 V5.4 示范口径做设备档案 + 模拟采集 + 独立验收。
 * 夹具前缀 `V56-<run>`，自建自清；断言覆盖 13 条排期条目：
 *   F-01 设备档案 + wms_printer.device_id；F-02 工时与利用率
 *   F-03 语音拣货；F-04 PTL 点亮/确认；F-05 RFID 读写；F-06 称重读数；F-07 分拣播种
 *   F-08 2D 库位图；F-09 大屏只读状态；F-10 冷链温控与超标告警
 *   F-11 危化资质分区与禁忌矩阵；F-12 归档只读登记与样本恒等式；F-13 报表目录与模板导出
 *   F-14 fail-closed 权限/越权守卫；F-15 真实库存零写复核与清理
 *
 * 运行（需主 agent 串行合并迁移并启动服务后）：node scripts/e2e-v56-hardware.mjs
 */
import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';

const GATEWAY = process.env.GATEWAY_URL || 'http://127.0.0.1:8100';
const MYSQL_BIN = process.env.MYSQL_BIN || 'C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe';
const DB_USER = process.env.DB_USER || 'root';
const DB_PASS = process.env.DB_PASS || 'root';
const DB_NAME = process.env.DB_NAME || 'wms_warehouse';
const INV_DB = process.env.INV_DB || 'wms_inventory';
const RUN = randomBytes(3).toString('hex');
const P = `V56-${RUN}`;
const INV_TABLES = ['wms_inventory', 'wms_inventory_txn', 'wms_allocation', 'wms_request_log'];
const WH = 1001, SKU = 1001, SKU2 = 1002;
const LOC_A = 1001, LOC_B = 1002, HAZ_LOC = 1003, LOC_CHILL = 560099;
const DEV_VOICE = 560003, DEV_PTL = 560004, DEV_RFID = 560005, DEV_SCALE = 560006, DEV_TEMP = 560007;
const WALL = 560701, TAG1 = 'PTL-A0101', TAG2 = 'PTL-A0102';

let checks = 0;
let TOKEN, TOK_OP, TOK_NODEV;
const createdIds = { device: [], tag: [], usage: [], signal: [], rfid: [], scale: [], temp: [], voice: [], ptlSignal: [], sort: [], archive: [], report: [] };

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
const rid = (a) => `${P}-${a}-${randomBytes(2).toString('hex')}`;

function qualifyInv(query) {
  let out = String(query);
  for (const t of [...INV_TABLES].sort((a, b) => b.length - a.length)) {
    out = out.replace(new RegExp(`(?<![\\w.])${t}(?![\\w.])`, 'g'), `${INV_DB}.${t}`);
  }
  return out;
}
function sqlRaw(q) {
  try {
    return execFileSync(MYSQL_BIN,
      [`-u${DB_USER}`, `-p${DB_PASS}`, '-B', '-N', '--raw', '--default-character-set=utf8mb4',
        '-e', q, DB_NAME],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 32 * 1024 * 1024 })
      .replace(/\r/g, '');
  } catch (e) {
    const detail = String(e.stderr || e.message || '')
      .split('\n').filter((l) => l && !l.includes('Using a password')).slice(0, 5).join(' | ');
    throw new Error(`SQL 失败：${detail}\n${String(q).trim().slice(0, 240)}`);
  }
}
const sql = (q) => sqlRaw(qualifyInv(q));
const sqlOne = (q) => sql(q).trim();
const num = (q) => Number(sqlOne(q) || 0);

async function raw(method, url, body, headers) {
  const ctrl = new AbortController();
  const t = setTimeout(() => ctrl.abort(), 25000);
  try {
    const res = await fetch(url, {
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
  const r = await raw(method, GATEWAY + path, body);
  ok(r.status === 200, `${label || path} HTTP ${r.status}：${r.text.slice(0, 180)}`);
  ok(r.json && r.json.code === 200, `${label || path} 业务码非 200：${r.text.slice(0, 240)}`);
  return r.json.data;
}
async function apiAs(tok, method, path, body, label) {
  const r = await raw(method, GATEWAY + path, body, headersOf(tok));
  ok(r.status === 200, `${label || path} HTTP ${r.status}：${r.text.slice(0, 180)}`);
  ok(r.json && r.json.code === 200, `${label || path} 业务码非 200：${r.text.slice(0, 240)}`);
  return r.json.data;
}
async function failAs(tok, method, path, body, code, label, msgPart) {
  const r = await raw(method, GATEWAY + path, body, headersOf(tok));
  // 权限拒绝走 HTTP 403（网关/PermissionChecker），业务异常走 HTTP 200 + body.code
  ok(r.status === 200 || r.status === 403, `${label || path} 应 HTTP 200/403，实际 ${r.status}：${r.text.slice(0, 180)}`);
  eq(r.json && r.json.code, code, `${label || path} 业务码：${r.text.slice(0, 240)}`);
  if (msgPart) includes(r.json.msg, msgPart, `${label || path} 提示`);
  return r.json;
}
const fail = (method, path, body, code, label, msgPart) => failAs(TOKEN, method, path, body, code, label, msgPart);

function issueToken(username, tag) {
  const token = `v56-${RUN}-${tag}`;
  sqlRaw(`INSERT INTO sys_session (token, username, login_ip, expire_time)
          VALUES ('${token}', '${username}', '127.0.0.1', DATE_ADD(NOW(), INTERVAL 1 HOUR))`);
  return token;
}
function cleanup() {
  sqlRaw(`DELETE FROM wms_device_usage_log WHERE task_no LIKE '${P}-%' OR biz_no LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_ptl_signal_log WHERE request_id LIKE '${P}-%' OR task_no LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_rfid_read_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_scale_reading_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_temp_sample_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_hazmat_material WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_hazmat_incompatibility WHERE create_by = '${P}'`);
  sqlRaw(`DELETE FROM wms_archive_sample_txn WHERE archive_no LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_archive_record WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_report_export_log WHERE report_code LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_report_definition WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_sort_task_slot WHERE task_no LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_sort_task WHERE request_id LIKE '${P}-%' OR task_no LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_sort_wall WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_ptl_tag WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_voice_pick_step WHERE session_no LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_voice_pick_session WHERE request_id LIKE '${P}-%' OR session_no LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_device WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM wms_temp_threshold WHERE create_by = '${P}'`);
  sqlRaw(`DELETE FROM wms_location WHERE id = ${LOC_CHILL}`);
  sqlRaw(`DELETE FROM wms_warehouse.wms_request_log WHERE request_id LIKE '${P}-%'`);
  sqlRaw(`DELETE FROM sys_session WHERE token LIKE 'v56-${RUN}-%'`);
}
async function step(name, fn) {
  process.stdout.write(`\n[${name}]\n`);
  await fn();
  console.log(`  通过，累计断言 ${checks}`);
}
const B = '/wms_inventory/v56';

async function mainRun() {
  cleanup();
  // 冷链采样专用 CHILL 库位（温区隔离校验要求库位温区与采样一致）
  sqlRaw(`INSERT IGNORE INTO wms_location
    (id, location_code, warehouse_id, zone_id, location_type, row_no, col_no, layer_no, temp_zone, status, deleted)
    VALUES (${LOC_CHILL}, '${P}-CHILL-01', ${WH}, 1, '冷藏', 9, 9, 1, 'CHILL', 1, 0)`);
  TOKEN = issueToken('admin', 'admin');
  TOK_OP = issueToken('operator1', 'op');
  TOK_NODEV = issueToken('owner_a', 'owner');
  const invTxnBefore = num(`SELECT COUNT(*) FROM wms_inventory_txn`);

  await step('F-01 元数据与设备档案（M1-16）', async () => {
    const meta = await api('GET', B + '/meta');
    eq(meta.simulatedOnly, true, '元数据显示模拟口径');
    ok(meta.enums.deviceTypes.length === 8, '设备类型穷举 8 类');
    const code = `${P}-SCALE`;
    const devReq = rid('dev');
    const c = await api('POST', B + '/device/create', {
      requestId: devReq, deviceCode: code, deviceName: 'V56 模拟电子秤', deviceType: 'SCALE',
      warehouseId: WH, locationId: LOC_A, connectionType: 'SIMULATED', protocolCode: 'SIM-SCALE-V1',
    }, '注册设备');
    createdIds.device.push(c.id);
    eq(c.status, 'ONLINE', '新设备默认在线');
    eq(c.simulated, true, '新设备模拟标记');
    const replay = await api('POST', B + '/device/create', {
      requestId: devReq, deviceCode: code, deviceName: 'V56 模拟电子秤', deviceType: 'SCALE', warehouseId: WH,
    }, 'requestId 幂等重放');
    eq(replay.deviceCode, code, '相同 requestId 重放返回首次结果');
    const page = await api('POST', B + '/device/page', { deviceCode: code });
    eq(page.total, 1, '设备分页可查到新建设备');
    const detail = await api('GET', B + '/device/detail?deviceId=' + c.id);
    eq(detail.device.deviceCode, code, '设备详情编码一致');
    const printers = await api('POST', B + '/device/printers', {});
    ok((printers.records || []).some(p => p.printerCode === 'PRT-LABEL-01' && p.deviceId), 'wms_printer.device_id 与设备档案自洽');
    await api('POST', B + '/device/status', { requestId: rid('st'), deviceId: c.id, status: 'DISABLED' });
    await fail('POST', B + '/scale/read', { requestId: rid('dis'), deviceId: c.id, grossWeight: 1 }, 40000, '停用设备拒绝模拟作业');
    await api('POST', B + '/device/status', { requestId: rid('st2'), deviceId: c.id, status: 'ONLINE' });
  });

  await step('F-02 工时与设备利用率（M13-9）', async () => {
    const req = rid('usage');
    await api('POST', B + '/usage/log', {
      requestId: req, deviceId: DEV_VOICE, taskType: 'VOICE', taskNo: `${P}-TASK-1`, durationSec: 120,
    });
    await api('POST', B + '/usage/log', {
      requestId: rid('usage2'), deviceId: DEV_VOICE, taskType: 'VOICE', taskNo: `${P}-TASK-1`, durationSec: 120,
    });
    eq(num(`SELECT COUNT(*) FROM wms_device_usage_log WHERE device_id = ${DEV_VOICE} AND task_no = '${P}-TASK-1'`), 1,
      '同一任务号只记一次工时');
    const u = await api('POST', B + '/usage/utilization', {});
    ok(Number(u.taskCount) >= 1, '利用率汇总含工时任务');
    ok(Number(u.utilizationRate) >= 0, '设备利用率有值');
    ok((u.byDevice || []).some(d => d.deviceType === 'VOICE'), '按设备明细含语音设备');
  });

  await step('F-03 语音拣货（M12-12）', async () => {
    const c = await api('POST', B + '/voice/create', {
      requestId: rid('vc'), deviceId: DEV_VOICE, pickTaskNo: `${P}-PICK`,
      steps: [
        { expectedCode: 'A-01-01', qty: 3 },
        { expectedCode: 'A-01-02', qty: 2 },
      ],
    });
    ok(String(c.sessionNo).startsWith('VP'), '生成语音会话号');
    eq(c.totalSteps, 2, '生成 2 条语音指令');
    const d0 = await api('GET', B + '/voice/detail?sessionNo=' + c.sessionNo);
    includes(d0.steps[0].instruction, 'A-01-01', '中文播报指令含库位码');
    await fail('POST', B + '/voice/confirm', {
      requestId: rid('bad-vc'), sessionNo: c.sessionNo, stepNo: 1, spokenCode: 'WRONG',
    }, 40001, '复诵码不符被拒');
    const r1 = await api('POST', B + '/voice/confirm', {
      requestId: rid('vc1'), sessionNo: c.sessionNo, stepNo: 1, spokenCode: 'A-01-01',
    });
    eq(r1.status, 'IN_PROGRESS', '首步确认后会话进行中');
    const r2 = await api('POST', B + '/voice/confirm', {
      requestId: rid('vc2'), sessionNo: c.sessionNo, stepNo: 2, spokenCode: 'A-01-02',
    });
    eq(r2.status, 'DONE', '全部指令复诵后自动完工');
    eq(num(`SELECT COUNT(*) FROM wms_voice_pick_step WHERE session_no = '${c.sessionNo}' AND status = 'CONFIRMED'`), 2,
      '两条语音指令均已确认');
  });

  await step('F-04 电子标签 PTL 模拟协议（M12-13）', async () => {
    await fail('POST', B + '/ptl/confirm', { requestId: rid('bad-ptl'), tagCode: TAG1 }, 40001, '未点亮标签不可确认');
    const l = await api('POST', B + '/ptl/light', {
      requestId: rid('light'), tagCode: TAG1, pickQty: 6, taskNo: `${P}-PTL`,
    });
    eq(l.status, 'LIT', '标签点亮成功');
    const c = await api('POST', B + '/ptl/confirm', {
      requestId: rid('ptlcf'), tagCode: TAG1, confirmedQty: 6, taskNo: `${P}-PTL`,
    });
    eq(c.status, 'CONFIRMED', '标签确认成功');
    const o = await api('POST', B + '/ptl/off', { requestId: rid('off'), tagCode: TAG1, taskNo: `${P}-PTL` });
    eq(o.status, 'IDLE', '标签熄灭回归空闲');
    const sig = await api('POST', B + '/ptl/signal/page', { tagCode: TAG1 });
    ok((sig.records || []).filter(r => r.taskNo === `${P}-PTL`).length === 3, '点亮/确认/熄灭三条协议日志');
  });

  await step('F-05 RFID 与 F-06 称重模拟采集（M15-8 / M15-10）', async () => {
    const epc = `EPC-${P}-0001`;
    const r = await api('POST', B + '/rfid/read', {
      requestId: rid('rfid'), deviceId: DEV_RFID, epc, skuId: SKU, batchNo: `${P}-BATCH`, locationId: LOC_A,
    });
    eq(r.action, 'READ', 'RFID 读取动作');
    eq(r.unknownEpc, false, '已登记 EPC 不标未知');
    const w = await api('POST', B + '/rfid/write', { requestId: rid('rfidw'), deviceId: DEV_RFID, epc });
    eq(w.unknownEpc, true, '未映射 EPC 标记 unknownEpc=true');
    const s = await api('POST', B + '/scale/read', {
      requestId: rid('scale'), deviceId: DEV_SCALE, grossWeight: 12.5, tareWeight: 2.5, bizNo: `${P}-VAS`,
    });
    eq(s.netWeight, 10, '净重 = 毛重 - 皮重');
    await fail('POST', B + '/scale/read', {
      requestId: rid('unstable'), deviceId: DEV_SCALE, grossWeight: 10, stable: 0,
    }, 40001, '不稳定读数禁止采信');
    await fail('POST', B + '/scale/read', {
      requestId: rid('neg'), deviceId: DEV_SCALE, grossWeight: 1, tareWeight: 2,
    }, 40000, '净重为负被拒');
  });

  await step('F-07 分拣播种（M4-17，依赖 PTL）', async () => {
    const w = await api('POST', B + '/sort/wall/create', {
      requestId: rid('wall'), wallCode: `${P}-WALL`, wallName: 'V56 模拟播种墙', warehouseId: WH, slotCount: 4,
    });
    const t = await api('POST', B + '/sort/task/create', {
      requestId: rid('sort'), wallId: w.id, waveNo: `${P}-WAVE`, skuId: SKU, planQty: 5,
      slots: [{ slotNo: 1, tagCode: TAG2, orderNo: `${P}-OUT`, planQty: 5 }],
    });
    eq(t.status, 'CREATED', '播种任务初始状态');
    await fail('POST', B + '/sort/slot/confirm', {
      requestId: rid('unlit'), taskNo: t.taskNo, slotNo: 1,
    }, 40001, '标签未点亮时播种确认被拒');
    await api('POST', B + '/ptl/light', { requestId: rid('sort-light'), tagCode: TAG2, pickQty: 5, taskNo: t.taskNo });
    const c = await api('POST', B + '/sort/slot/confirm', { requestId: rid('sort-c'), taskNo: t.taskNo, slotNo: 1 });
    eq(c.status, 'DONE', '唯一格口确认后任务自动完工');
    const d = await api('GET', B + '/sort/detail?taskNo=' + t.taskNo);
    eq(d.slots[0].status, 'CONFIRMED', '格口明细已确认');
  });

  await step('F-08 2D 库位图与 F-09 大屏只读状态（M14-5 / M14-6）', async () => {
    const m = await api('POST', B + '/location/map', { warehouseId: WH });
    eq(m.dimension, '2D', '仅 2D，3D 后置');
    ok((m.cells || []).some(c => c.rowNo != null && c.colNo != null && c.layerNo != null), '2D 网格含行列层坐标');
    const sc = await api('GET', B + '/screen/status');
    ok(sc.dashboardEndpoints.includes('/wms_dashboard/inventory'), '大屏轮播复用 V3.2 看板端点');
    ok(Number(sc.deviceCount) >= 8, '大屏设备状态可读');
  });

  await step('F-10 冷链温控与超标告警（M19-5）', async () => {
    const th = await api('POST', B + '/temp/threshold/upsert', {
      requestId: rid('th'), warehouseId: WH, tempZone: 'CHILL', minTemp: 2, maxTemp: 8,
    });
    eq(th.minTemp, 2, '温区下限配置生效');
    const okSample = await api('POST', B + '/temp/sample', {
      requestId: rid('t1'), deviceId: DEV_TEMP, locationId: LOC_CHILL, tempZone: 'CHILL', temperature: 4.5,
    });
    eq(okSample.alarmFlag, false, '阈值内采样正常');
    const bad = await api('POST', B + '/temp/sample', {
      requestId: rid('t2'), deviceId: DEV_TEMP, locationId: LOC_CHILL, tempZone: 'CHILL', temperature: 10.5,
    });
    eq(bad.alarmFlag, true, '超上限触发告警');
    const alarms = await api('POST', B + '/temp/sample/page', { alarmFlag: '1' });
    ok((alarms.records || []).some(r => Number(r.temperature) === 10.5), '告警页可筛选超标采样');
  });

  await step('F-11 危险品资质分区与禁忌矩阵（M19-6）', async () => {
    await api('POST', B + '/hazmat/material/upsert', {
      requestId: rid('h1'), skuId: SKU, hazmatClass: 'FLAMMABLE', qualificationNo: `${P}-Q1`,
      qualificationExpire: '2030-12-31', storageZone: 'HAZ-A',
    });
    await api('POST', B + '/hazmat/material/upsert', {
      requestId: rid('h2'), skuId: SKU2, hazmatClass: 'OXIDIZER', qualificationNo: `${P}-Q2`,
      qualificationExpire: '2030-12-31', storageZone: 'HAZ-B',
    });
    const pass = await api('POST', B + '/hazmat/check', { storageZone: 'HAZ-A', skuIds: [SKU] });
    eq(pass.allowed, true, '单品类同区校验通过');
    const conflict = await api('POST', B + '/hazmat/check', { storageZone: 'HAZ-A', skuIds: [SKU, SKU2] });
    eq(conflict.allowed, false, '分区不符 + 禁忌冲突被拒');
    ok(conflict.issues.some(i => i.includes('禁忌冲突')), '禁忌矩阵给出冲突说明');
    const badQual = await api('POST', B + '/hazmat/check', { storageZone: 'HAZ-C', skuIds: [99999] });
    eq(badQual.allowed, false, '未登记危化资质被拒');
  });

  await step('F-12 归档只读登记与对账口径（M20-7）', async () => {
    const a = await api('POST', B + '/archive/create', {
      requestId: rid('arc'), archiveYear: 2026, sourceTable: 'wms_inventory_txn', rowCount: 2,
      storageRef: `sim://archive/${P}`,
    });
    ok(String(a.archiveNo).startsWith('ARC-2026-'), '生成归档号');
    await fail('POST', B + '/archive/sample/add', {
      requestId: rid('bads'), archiveNo: a.archiveNo, sourceTxnId: 1, bizKey: '1001/1001/1001/1001/B',
      qtyBefore: 10, qtyChange: 5, qtyAfter: 16, txnTime: '2026-01-01 00:00:00',
    }, 40001, '样本恒等式不符被拒');
    const s = await api('POST', B + '/archive/sample/add', {
      requestId: rid('arcs'), archiveNo: a.archiveNo, sourceTxnId: 2, bizKey: '1001/1001/1001/1001/B',
      qtyBefore: 10, qtyChange: 5, qtyAfter: 15, txnTime: '2026-01-01 00:00:00',
    });
    eq(s.reconcileOk, true, '归档样本 qty_after - qty_before = qty_change');
    eq(num(`SELECT COUNT(*) FROM wms_inventory_txn WHERE ref_order_no LIKE '${P}-%'`), 0, '真实流水表零写入');
  });

  await step('F-13 自定义报表目录与导出模板（M13-14）', async () => {
    const code = `${P}-RPT`;
    const r = await api('POST', B + '/report/upsert', {
      requestId: rid('rpt'), reportCode: code, reportName: 'V56 自定义测试报表',
      category: 'CUSTOM', dataSource: 'bi_dataset.custom', exportTemplate: 'TPL-CUSTOM-CSV',
    });
    eq(r.status, 'ACTIVE', '报表定义启用');
    const e = await api('POST', B + '/report/export', {
      requestId: rid('exp'), reportCode: code, exportFormat: 'CSV',
    });
    includes(e.header, '报表编码', '导出模板表头生成');
    const log = await api('POST', B + '/report/export/page', { reportCode: code });
    eq(log.total, 1, '导出记录落库');
  });

  await step('F-14 fail-closed 权限与范围守卫', async () => {
    const meta = await apiAs(TOK_NODEV, 'GET', B + '/meta');
    ok(meta.currentUser === 'owner_a', '持 wms:v5:device 的货主操作员可访问 meta');
    await failAs(TOK_NODEV, 'POST', B + '/rfid/read', {
      requestId: rid('noperm'), deviceId: DEV_RFID, epc: `EPC-${P}-NO`,
    }, 403, '无 hardware 权限点读写均拒绝（fail-closed）');
    await failAs(TOK_OP, 'POST', B + '/device/create', {
      requestId: rid('badwh'), deviceCode: `${P}-BADWH`, deviceName: '越权仓库', deviceType: 'SCALE', warehouseId: 4101,
    }, 40001, '写越权仓库被拒', '无权操作该仓库');
    await fail('POST', B + '/device/status', {
      requestId: rid('badst'), deviceId: DEV_RFID, status: 'NO_SUCH_STATUS',
    }, 40000, '非法设备状态被拒', 'status');
  });

  await step('F-15 库存零写复核与清理', async () => {
    eq(num(`SELECT COUNT(*) FROM wms_inventory_txn`), invTxnBefore, '本批模拟硬件零库存流水写入');
    cleanup();
    const tables = [
      'wms_device', 'wms_device_usage_log', 'wms_voice_pick_session', 'wms_voice_pick_step',
      'wms_ptl_tag', 'wms_ptl_signal_log', 'wms_rfid_read_log', 'wms_scale_reading_log',
      'wms_sort_wall', 'wms_sort_task', 'wms_sort_task_slot', 'wms_temp_sample_log',
      'wms_hazmat_material', 'wms_archive_record', 'wms_archive_sample_txn',
      'wms_report_definition', 'wms_report_export_log',
    ];
    const cand = ['request_id', 'task_no', 'session_no', 'device_code', 'tag_code',
      'report_code', 'archive_no', 'wall_code', 'create_by'];
    for (const t of tables) {
      // 每张表只按自身真实存在的列构造清理复核条件，避免 1054 Unknown column
      const cols = sqlOne(`SELECT GROUP_CONCAT(COLUMN_NAME) FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = '${DB_NAME}' AND TABLE_NAME = '${t}'
          AND COLUMN_NAME IN ('${cand.join("','")}')`).split(',').filter(Boolean);
      const where = cols.map(c => c === 'create_by' ? `create_by = '${P}'` : `${c} LIKE '${P}-%'`).join(' OR ');
      eq(num(`SELECT COUNT(*) FROM ${t} WHERE ${where}`), 0, `清理后 ${t} 归零`);
    }
  });

  console.log(`\nV5.6 独立验收结果：${checks}/${checks} 断言通过（模拟口径，不进主线断言）`);
}

mainRun().catch((e) => {
  console.error(`\nV5.6 独立验收失败：${e.message}`);
  try { cleanup(); } catch { /* ignore */ }
  process.exit(1);
});
