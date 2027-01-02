#!/usr/bin/env node
/**
 * WMS S8 UI 层验证：真实打开业务页，注入登录态，抓 console/网络错误，
 * 实机检查「业务字段只读」是否真的生效（不是只看源码），
 * 并按页点击只读业务弹窗（打印 / 效期预警 / 经营报表）核对渲染结果。
 *
 * 用法：
 *   TOKEN=<sys_session.token> node scripts/ui-check-pages.mjs
 *   node scripts/ui-check-pages.mjs --token <TOKEN> --app http://127.0.0.1:9040
 *
 * 前置：前端 dev server 9040 已启动；sys_session 里有一条有效 admin 会话；
 *       localStorage.perms 注入 '*:*:*' 让所有权限按钮显示，避免「按钮被权限指令
 *       隐藏」造成只读验收假阳性。
 *
 * 退出码：0 = 4 页全部通过；1 = 有页面不满足；2 = 环境错误。
 */
import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, writeFileSync, rmSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { tmpdir } from 'node:os';

const argv = process.argv.slice(2);
const arg = (name, def = null) => {
  const i = argv.indexOf(`--${name}`);
  return i >= 0 && argv[i + 1] && !argv[i + 1].startsWith('--') ? argv[i + 1] : def;
};
const opts = {
  app: arg('app', 'http://127.0.0.1:9040'),
  token: arg('token', process.env.TOKEN || ''),
  outDir: arg('out', ''),
  wait: Number(arg('wait', '3200')),
};
if (!opts.token) {
  console.error('缺少 --token（sys_session 里有效的 admin 会话 token）');
  process.exit(2);
}

const BROWSERS = [
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
];
const browser = BROWSERS.find((p) => existsSync(p));
if (!browser) { console.error('未找到 Chrome / Edge'); process.exit(2); }

const PAGES = [
  { name: '入库单', path: '/wms_warehouse/inbound/wms_inbound_order/list', minDisabled: 3,
    dialogs: [{ click: '打印', title: '入库单打印', minRows: 1 }] },
  { name: '出库单', path: '/wms_warehouse/outbound/wms_outbound_order/list', minDisabled: 5 },
  { name: '盘点单', path: '/wms_warehouse/stock/wms_stocktake_order/list',
    minDisabled: 4, forbidText: '新增盘点单表' },
  { name: '库存', path: '/wms_warehouse/stock/wms_inventory/list',
    minDisabled: 6, forbidText: '新增库存表', forbidDelete: true,
    dialogs: [
      { click: '效期预警', title: '效期预警 · 临期与已过期批次', minRows: 1, dir: 'v1.2' },
      { click: '经营报表', title: '经营报表 · 从流水聚合（与对账同源）', minTabs: 4, dir: 'v1.2' },
    ] },
  // ---- V1.2 新增：作业补全页面 ----
  { name: '移库单', path: '/wms_warehouse/stock/wms_transfer_order/list', minDisabled: 0,
    dir: 'v1.2', expectButtons: ['执行移库', '打印'],
    dialogs: [{ click: '打印', title: '移库单打印', minRows: 1 }] },
  { name: '波次表', path: '/wms_warehouse/other/wms_wave/list', minDisabled: 0,
    dir: 'v1.2', expectButtons: ['合并已分配出库单'] },
  { name: '拣货任务表', path: '/wms_warehouse/outbound/wms_pick_task/list', minDisabled: 0,
    dir: 'v1.2', expectButtons: ['打印'],
    dialogs: [{ click: '打印', title: '拣货任务单', minRows: 1 }] },
  // ---- V3.1 新增：PDA 移动端 390px 视口 ----
  { name: 'PDA扫码作业', path: '/pda', width: 390, height: 844, dir: 'v3.1',
    expectText: ['织仓 PDA', '待抢任务'], expectButtons: ['同步待作业'] },
  // ---- V3.2 新增：运营看板 + 报表统一导出 ----
  { name: '运营看板', path: '/v32/dashboard', dir: 'v3.2',
    expectText: ['运营看板', '库存看板', '作业进度看板', '异常预警看板'],
    expectButtons: ['刷新'] },
  { name: '运营报表', path: '/v32/reports', dir: 'v3.2',
    expectText: ['运营报表与统一导出', '库位利用率', '缺货报表'],
    expectButtons: ['导出 CSV', '查询'] },
  // ---- V3.3 新增：集成与初始化（开放接口 / 导入向导 / 打印） ----
  { name: '开放接口与回传', path: '/v33/open-api', dir: 'v3.3',
    expectText: ['开放接口与状态回传', '应用凭证', '回传任务', '外部单号映射'],
    expectButtons: ['新增应用'] },
  { name: '主数据导入', path: '/v33/import', dir: 'v3.3',
    expectText: ['主数据 Excel 导入向导', '导入批次'],
    expectButtons: ['下载模板', '试运行校验', '提交导入'] },
  { name: '打印机与任务', path: '/v33/print', dir: 'v3.3',
    expectText: ['打印机与打印任务', '打印机档案', '打印任务'],
    expectButtons: ['渲染打印任务'] },
  // ---- V4.0 新增：多货主看板 / 账单追溯 / 建议质检与补偿 ----
  { name: '多货主看板', path: '/v40/dashboard', dir: 'v4.0',
    expectText: ['V4.0 多货主看板与强隔离', '货主范围库存', '操作审计'],
    expectButtons: ['刷新'] },
  { name: '账单与追溯', path: '/v40/billing-trace', dir: 'v4.0',
    expectText: ['V4.0 货主账单与全链路追溯', '正向追溯', 'SN'],
    expectButtons: ['生成账单', '正向追溯', '反向追溯', '登记 SN'] },
  { name: '建议质检与补偿', path: '/v40/ops', dir: 'v4.0',
    expectText: ['V4.0 建议、质检与消息补偿', '上架 / 补货建议', '质检冻结', '消息补偿'],
    expectButtons: ['生成建议', '登记冻结', '执行补偿', '入队消息'] },
  // ---- V4.1 新增：仓间调拨 / 在途库存 / 调拨差异 ----
  { name: '仓间调拨单', path: '/v41/transfer', dir: 'v4.1',
    expectText: ['V4.1 仓间调拨单', '调出 → 调入', '新建调拨单'],
    expectButtons: ['查询', '重置', '新建调拨单'] },
  { name: '在途库存', path: '/v41/transit', dir: 'v4.1',
    expectText: ['V4.1 在途库存与汇总', '当前在途总量', '在途明细'],
    expectButtons: ['查询', '重置'] },
  { name: '调拨差异', path: '/v41/diff', dir: 'v4.1',
    expectText: ['V4.1 调拨差异与处理', '差异单号', '差异数量'],
    expectButtons: ['查询', '重置'] },
  // ---- V5.1 新增：退货预约 / 退货收货与质检 / 逆向处置与追溯 ----
  { name: '退货预约', path: '/v51/request', dir: 'v5.1',
    expectText: ['V5.1 退货预约（RMA）', '原出库单号', '新建退货预约'],
    expectButtons: ['查询', '重置', '新建退货预约'] },
  { name: '退货收货与质检', path: '/v51/receipt', dir: 'v5.1',
    expectText: ['V5.1 退货收货与质检分流', '退货收货登记', '质检结果'],
    expectButtons: ['查询', '重置', '退货收货登记'] },
  { name: '逆向处置与追溯', path: '/v51/disposal', dir: 'v5.1',
    expectText: ['V5.1 逆向处置与追溯', '逆向全链路追溯', '退货原因码分布'],
    expectButtons: ['查询', '重置', '追溯', '新建报废 / 换货处置'] },
  // ---- V5.2 新增：质检作业 / 质检基础配置 / 主数据基座 ----
  { name: '质检作业', path: '/v52/qc', dir: 'v5.2',
    expectText: ['V5.2 质检作业', '新建质检单', '批次追溯'],
    expectButtons: ['查询', '重置', '批次追溯', '新建质检单'] },
  { name: '质检基础配置', path: '/v52/qc-config', dir: 'v5.2',
    expectText: ['V5.2 质检基础配置', '抽样规则', '检验项目', '免检规则'],
    expectButtons: ['新增抽样规则'] },
  { name: '主数据基座', path: '/v52/master', dir: 'v5.2', noEditDialog: true,
    expectText: ['V5.2 主数据基座', '供应商', '库位温区', '作业人员'],
    expectButtons: ['新增供应商'] },
  // ---- V5.3 新增：审批与审核 / 库内作业 / 审计与配置 ----
  { name: '审批与审核', path: '/v53/approval', dir: 'v5.3', noEditDialog: true,
    expectText: ['V5.3 审批与审核', '出库审核', '调拨申请'],
    expectButtons: ['查询', '重置'] },
  { name: '库内作业', path: '/v53/ops', dir: 'v5.3', noEditDialog: true,
    expectText: ['V5.3 库内作业', '补货任务', '下架任务', '库位整理', '货主调拨', '拣货合并'],
    expectButtons: ['查询', '重置', '新建补货任务'] },
  { name: '审计与配置', path: '/v53/audit', dir: 'v5.3', noEditDialog: true,
    expectText: ['V5.3 审计与配置', '波次模板', '异常升级', '仓库授权', '审计追踪', '差错率'],
    expectButtons: ['查询', '重置', '新增波次模板'] },
  // ---- V5.4 新增：增值与组合加工 / 越库与直通 / 寄售与 VMI ----
  { name: '增值与组合加工', path: '/v54/vas', dir: 'v5.4', noEditDialog: true, minRows: 1,
    expectText: ['V5.4 增值与组合加工', '增值工单', '收费明细', '生产与 MES'],
    expectButtons: ['查询', '重置', '新建增值工单'] },
  { name: '越库与直通', path: '/v54/crossdock', dir: 'v5.4', noEditDialog: true, minRows: 1,
    expectText: ['V5.4 越库与直通', 'location_id=0', '集货位'],
    expectButtons: ['查询', '重置', '新建越库任务'] },
  // 寄售库存种子为 0（迁移铁律「不写任何库存数量」），首屏空表属真实状态；交互 e2e 负责验证有数据时的渲染
  { name: '寄售与VMI', path: '/v54/consignment', dir: 'v5.4', noEditDialog: true,
    expectText: ['V5.4 寄售与 VMI', 'owner_type=CONSIGNMENT', '寄售台账', '生产与 MES'],
    expectButtons: ['查询', '重置', '寄售入库'] },
  // ---- V5.5 新增：对外集成适配 / 通知通道 / 退货出库 ----
  { name: '对外集成适配', path: '/v55/integration', dir: 'v5.5', noEditDialog: true,
    expectText: ['V5.5 对外集成适配', 'wms_open_order_map', '对接方档案'],
    expectButtons: ['查询', '重置', '统一推送', 'PULL 拉取'] },
  { name: '通知通道', path: '/v55/notify', dir: 'v5.5', noEditDialog: true,
    expectText: ['V5.5 通知通道', '送达记录', '模板管理', '三通道下发'],
    expectButtons: ['查询', '重置', '发送通知', '下发'] },
  { name: '退货出库', path: '/v55/returnout', dir: 'v5.5', noEditDialog: true,
    expectText: ['V5.5 退货出库'],
    expectButtons: ['查询', '重置', '新建退货出库'] },
  // ---- V5.6 新增：设备档案与利用率 / 模拟硬件作业 / 行业扩展 ----
  { name: '设备档案与利用率', path: '/v56/device', dir: 'v5.6', noEditDialog: true,
    expectText: ['V5.6 设备档案与利用率', '设备档案', '利用率与工时', '打印机关联'],
    expectButtons: ['查询', '注册设备', '汇总', '登记模拟工时'] },
  { name: '模拟硬件作业', path: '/v56/hardware', dir: 'v5.6', noEditDialog: true,
    expectText: ['V5.6 模拟硬件作业', '语音拣货', '电子标签 PTL', 'RFID 与称重'],
    expectButtons: ['查询', '新建语音会话', '模拟 RFID 读写', '模拟称重读数'] },
  { name: '行业扩展', path: '/v56/industry', dir: 'v5.6', noEditDialog: true,
    expectText: ['V5.6 行业扩展', '2D 库位与大屏', '冷链温控', '危险品与特殊物料', '数据归档'],
    expectButtons: ['渲染 2D 库位图', '查询采样', '查询资质档案', '查询归档登记', '查询报表目录'] },
  // ---- V6.0 新增：策略配置 / 决策留痕 / 阶梯计费 ----
  { name: '策略配置', path: '/v60/strategy', dir: 'v6.0', noEditDialog: true,
    expectText: ['V6.0 规则引擎与策略可配置', '策略规则（列转行）', '零 DDL'],
    expectButtons: ['查询', '重置', '新增规则行', '切换生效'] },
  { name: '决策留痕', path: '/v60/decision', dir: 'v6.0', noEditDialog: true,
    expectText: ['V6.0 策略决策留痕', '决策日志表只追加'],
    // 决策日志是只追加表，接口 e2e 收尾会清空；「详情」是行内按钮，空表时不存在，故只校验工具栏入口
    expectButtons: ['查询', '重置'] },
  { name: '阶梯计费', path: '/v60/billing', dir: 'v6.0', noEditDialog: true,
    expectText: ['V6.0 阶梯计费', '阶梯试算（决策留痕）', '计费口径'],
    expectButtons: ['查询', '重置', '新增阶梯区间', '试算金额'] },
  // ---- V6.1 新增：对账任务 / 差异工单 / 冲销复核 ----
  { name: '对账任务', path: '/v61/run', dir: 'v6.1', noEditDialog: true,
    expectText: ['V6.1 对账任务与在库快照'],
    expectButtons: ['发起差异扫描', '采集在库快照', '查询', '重置'] },
  { name: '差异工单', path: '/v61/diff', dir: 'v6.1', noEditDialog: true,
    expectText: ['V6.1 差异工单闭环'],
    expectButtons: ['查询', '重置', '导出 CSV(只读)', '打印(A4)'] },
  { name: '冲销复核', path: '/v61/adjust', dir: 'v6.1', noEditDialog: true,
    expectText: ['V6.1 冲销复核与只追加审计', '提交人与复核人不得相同'],
    expectButtons: ['提交复核', '复核确认(当前登录人)', '执行冲销', '查询', '重置'] },
  // ---- V6.2 新增：链路与慢SQL / 死信与处置 / 告警与看板 ----
  { name: '链路与慢SQL', path: '/v62/trace', dir: 'v6.2', noEditDialog: true,
    expectText: ['V6.2 链路追踪与慢 SQL', '链路树还原', '不写库存数量'],
    expectButtons: ['查询', '重置', '还原链路树', '登记跨度', '登记慢SQL', '导出CSV'] },
  { name: '死信与处置', path: '/v62/dlq', dir: 'v6.2', noEditDialog: true,
    expectText: ['V6.2 死信重放与运维处置', '只追加、无 deleted 列'],
    expectButtons: ['查询', '重置', '申请人工重放', '新建处置工单'] },
  { name: '告警与看板', path: '/v62/alert', dir: 'v6.2', noEditDialog: true,
    expectText: ['V6.2 告警状态机与运维看板', '告警分类'],
    expectButtons: ['查询', '重置', '导出CSV'] },
  // ---- V7.0 新增：经营指标 / 报表订阅 / 开放治理 ----
  { name: '经营指标', path: '/v70/metrics', dir: 'v7.0', noEditDialog: true,
    expectText: ['V7.0 经营指标与多维看板', '统一指标字典', 'A4 打印兼容'],
    expectButtons: ['查询快照', '生成指标快照', '口径字典', '导出 CSV'] },
  { name: '报表订阅', path: '/v70/subscription', dir: 'v7.0', noEditDialog: true,
    expectText: ['V7.0 报表订阅与导出任务', '模拟异步生成'],
    expectButtons: ['查询任务', '模拟异步生成', '重置表单'] },
  { name: '开放治理', path: '/v70/openapi', dir: 'v7.0', noEditDialog: true,
    expectText: ['V7.0 开放平台治理', '密钥轮换'],
    expectButtons: ['查询轮换历史', '执行密钥轮换'] },
  // ---- V7.1 新增：入库四页 / 出库三页 / 库存三页 ----
  { name: '收货容差', path: '/v71/tolerance', dir: 'v7.1', noEditDialog: true,
    expectText: ['收货容差配置与校验'],
    expectButtons: ['新增容差规则', '查询', '重置', '执行容差校验'] },
  { name: '收货差异', path: '/v71/receive-diff', dir: 'v7.1', noEditDialog: true,
    expectText: ['收货差异登记与闭环'],
    expectButtons: ['登记收货差异', '查询', '重置'] },
  { name: '上架覆盖', path: '/v71/putaway-override', dir: 'v7.1', noEditDialog: true,
    expectText: ['上架执行与覆盖留痕'],
    expectButtons: ['刷新留痕', '执行上架', '查询', '重置'] },
  { name: '收货上架看板', path: '/v71/inbound-dashboard', dir: 'v7.1', noEditDialog: true,
    expectText: ['收货-上架闭环看板'],
    expectButtons: ['刷新', '查询'] },
  { name: '承诺时效', path: '/v71/sla', dir: 'v7.1', noEditDialog: true,
    expectText: ['出库承诺时效与超时预警'],
    expectButtons: ['立即扫描', '刷新', '新建承诺'] },
  { name: '短拣补拣', path: '/v71/repick', dir: 'v7.1', noEditDialog: true,
    expectText: ['短拣确认与补拣闭环'],
    expectButtons: ['登记短拣', '刷新', '查询', '重置'] },
  { name: '履约看板', path: '/v71/fulfillment-board', dir: 'v7.1', noEditDialog: true,
    expectText: ['出库履约看板'],
    expectButtons: ['刷新', '查询', '重置'] },
  { name: '库存健康度', path: '/v71/health', dir: 'v7.1', noEditDialog: true,
    expectText: ['库存健康度'],
    expectButtons: ['刷新主数据', '计算评分(F-01)', '按日重算快照(F-02)', '查询快照', '趋势对比'] },
  { name: '补货建议', path: '/v71/advice', dir: 'v7.1', noEditDialog: true,
    expectText: ['补货建议与确认闭环'],
    expectButtons: ['生成建议(F-03)', '按缺口生成', '查询', '重置'] },
  { name: '健康看板', path: '/v71/health-board', dir: 'v7.1', noEditDialog: true,
    expectText: ['健康度看板与只读导出'],
    expectButtons: ['导出健康度 CSV', '导出补货建议 CSV', '打印(A4)', '刷新看板'] },
  // ---- V8.0 新增：维度收口三页 ----
  { name: '组织主数据', path: '/v80/org', dir: 'v8.0', noEditDialog: true,
    expectText: ['组织主数据（多组织收口）'],
    expectButtons: ['新增组织', '刷新', '查询', '重置'] },
  { name: '包装换算', path: '/v80/pack-conv', dir: 'v8.0', noEditDialog: true,
    expectText: ['包装单位换算（列转行）'],
    expectButtons: ['新增换算行', '刷新', '查询', '重置', '折算'] },
  { name: '序列号规则', path: '/v80/sn-rule', dir: 'v8.0', noEditDialog: true,
    expectText: ['序列号规则与分配'],
    expectButtons: ['新增规则', '刷新', '查询', '重置', '生成 SN', '分配 SN', '执行 SN 校验'] },
  // ---- V8.1 新增：单据级追溯 ----
  { name: '单据级追溯', path: '/v81/trace', dir: 'v8.1', noEditDialog: true,
    expectText: ['单据级全链路追溯'],
    expectButtons: ['刷新主数据', '查询链路', '重置'] },
  // ---- V8.2 新增：盘点差异审核闭环 ----
  { name: '盘点差异审核', path: '/v82/stocktake-diff', dir: 'v8.2', noEditDialog: true,
    expectText: ['盘点差异审核闭环'],
    expectButtons: ['提交审核', '审核通过', '驳回', '生成调整单', '生成/刷新差异行'] },
  { name: '差异原因码配置', path: '/v82/stocktake-reason', dir: 'v8.2', noEditDialog: true,
    expectText: ['差异原因码配置（列转行，零 DDL）'],
    expectButtons: ['新增原因码', '刷新', '查询', '重置'] },
];

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const profileDir = resolve(tmpdir(), `ui-check-v11-${Date.now()}`);
let child = null;
let ws = null;

function shutdown(code) {
  try { if (child) child.kill(); } catch { /* ignore */ }
  try { if (ws) ws.close(); } catch { /* ignore */ }
  try { rmSync(profileDir, { recursive: true, force: true }); } catch { /* ignore */ }
  process.exit(code);
}

async function freePort() {
  const net = await import('node:net');
  return new Promise((res) => {
    const srv = net.createServer();
    srv.listen(0, '127.0.0.1', () => { const p = srv.address().port; srv.close(() => res(p)); });
  });
}

const consoleErrors = [];
const pageErrors = [];
const failedRequests = [];
const httpErrors = [];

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
    catch { /* not up */ }
    await sleep(200);
  }
  if (!ready) { console.error('浏览器调试端口未就绪'); shutdown(2); }

  const target = await (await fetch(
    `http://127.0.0.1:${debugPort}/json/new?${encodeURIComponent('about:blank')}`,
    { method: 'PUT' })).json();
  ws = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((res, rej) => { ws.onopen = res; ws.onerror = () => rej(new Error('WebSocket 连接失败')); });

  let seq = 0;
  const pending = new Map();
  ws.onmessage = (e) => {
    const msg = JSON.parse(e.data);
    if (msg.id && pending.has(msg.id)) { pending.get(msg.id)(msg); pending.delete(msg.id); return; }
    const p = msg.params || {};
    if (msg.method === 'Runtime.consoleAPICalled' && p.type === 'error') {
      consoleErrors.push((p.args || []).map((a) => a.value ?? a.description ?? a.type).join(' ').slice(0, 300));
    } else if (msg.method === 'Runtime.exceptionThrown') {
      pageErrors.push((p.exceptionDetails?.exception?.description || p.exceptionDetails?.text || 'unknown').slice(0, 300));
    } else if (msg.method === 'Network.loadingFailed' && !p.canceled) {
      failedRequests.push(`${p.type || ''} ${p.errorText || ''}`.trim());
    } else if (msg.method === 'Network.responseReceived' && p.response?.status >= 400) {
      httpErrors.push(`${p.response.status} ${p.response.url}`.slice(0, 300));
    }
  };
  const send = (method, params = {}) => new Promise((res, rej) => {
    const id = ++seq;
    pending.set(id, (m) => (m.error ? rej(new Error(`${method}: ${m.error.message}`)) : res(m.result)));
    ws.send(JSON.stringify({ id, method, params }));
  });

  await send('Runtime.enable');
  await send('Network.enable');
  await send('Page.enable');
  await send('Emulation.setDeviceMetricsOverride',
    { width: 1440, height: 1000, deviceScaleFactor: 1, mobile: false });
  // 新文档创建时注入登录态；about:blank 上 localStorage 不可用，必须 try/catch
  await send('Page.addScriptToEvaluateOnNewDocument', {
    source: `try {
      localStorage.setItem('token', ${JSON.stringify(opts.token)});
      localStorage.setItem('username', 'admin');
      localStorage.setItem('perms', JSON.stringify(['*:*:*']));
    } catch (e) { /* about:blank */ }`,
  });

  if (opts.outDir) mkdirSync(opts.outDir, { recursive: true });
  let failures = 0;
  const shots = [];
  console.log(`UI 实机走查 | app=${opts.app} | ${PAGES.length} 页\n`);

  const shotDir = (dir) => (opts.outDir || resolve('docs/evidence', dir || 'v1.1'));

  const clickButton = async (label) => {
    const r = await send('Runtime.evaluate', {
      expression: `(() => {
        const b = [...document.querySelectorAll('button')]
          .find(x => (x.innerText || '').trim() === ${JSON.stringify(label)} && x.offsetParent !== null);
        if (!b) return 'notfound';
        b.click();
        return 'ok';
      })()`, returnByValue: true,
    });
    return r.result.value;
  };

  const closeDialogs = async () => {
    await send('Runtime.evaluate', {
      expression: `(() => {
        [...document.querySelectorAll('.el-dialog__headerbtn')]
          .filter(b => b.offsetParent !== null)
          .forEach(b => b.click());
      })()`, returnByValue: true,
    });
    await sleep(400);
  };

  // 点击只读业务弹窗按钮并核对渲染结果（打印 / 效期预警 / 经营报表）
  const probeDialog = async (dlg) => {
    await closeDialogs();
    const clicked = await clickButton(dlg.click);
    if (clicked !== 'ok') return { found: false, rows: 0, tabs: 0, disabled: 0, clicked };
    await sleep(1100);
    const r = await send('Runtime.evaluate', {
      expression: `(() => {
        const dlgs = [...document.querySelectorAll('.el-dialog')];
        // ElementUI 对话框外层是 position:fixed，offsetParent 恒为 null，只能看 wrapper 的 display
        const shown = (x) => { const w = x.closest('.el-dialog__wrapper'); return !w || w.style.display !== 'none'; };
        const titled = dlgs.filter(x => (((x.querySelector('.el-dialog__title') || {}).innerText) || '').includes(${JSON.stringify(dlg.title)}));
        const d = titled.find(shown);
        if (!d) return JSON.stringify({ found: false, titles: titled.map(x => ({ title: ((x.querySelector('.el-dialog__title') || {}).innerText) || '', shown: shown(x) })) });
        const bodyRows = d.querySelectorAll('.print-table tbody tr, .el-table__body-wrapper .el-table__row').length;
        const hasBox = !!d.querySelector('.print-box');
        return JSON.stringify({
          found: true,
          rows: bodyRows,
          hasBox,
          textLen: (d.innerText || '').length,
          tabs: d.querySelectorAll('.el-tabs__item').length,
          disabled: d.querySelectorAll('input[disabled]').length,
        });
      })()`, returnByValue: true,
    });
    return JSON.parse(r.result.value);
  };

  for (const page of PAGES) {
    const before = {
      console: consoleErrors.length, page: pageErrors.length,
      net: failedRequests.length, http: httpErrors.length,
    };
    await send('Emulation.setDeviceMetricsOverride',
      { width: page.width || 1440, height: page.height || 1000, deviceScaleFactor: 1, mobile: !!page.width });
    const url = opts.app.replace(/\/+$/, '') + '/#' + page.path;
    await send('Page.navigate', { url });
    await sleep(opts.wait);

    // 打开第一个「编辑」弹窗，让 disabled 控件真正渲染进 DOM
    const openResult = await send('Runtime.evaluate', {
      expression: `(() => {
        const btns = [...document.querySelectorAll('button')];
        const edit = ${JSON.stringify(!!page.noEditDialog)} ? null : btns.find(b => (b.innerText || '').trim() === '编辑');
        if (edit) edit.click();
        return JSON.stringify({ clicked: !!edit, text: document.body.innerText.slice(0, 200) });
      })()`, returnByValue: true,
    });
    await sleep(900);

    const probe = await send('Runtime.evaluate', {
      expression: `(() => {
        const text = document.body.innerText || '';
        const buttons = [...document.querySelectorAll('button')].map(b => (b.innerText || '').trim());
        return JSON.stringify({
          disabledInDialog: document.querySelectorAll('.el-dialog input[disabled]').length,
          hasForbiddenText: ${JSON.stringify(page.forbidText || '')} ? text.includes(${JSON.stringify(page.forbidText || '')}) : false,
          hasDeleteButton: buttons.some(t => t === '删除'),
          buttons,
          rowCount: document.querySelectorAll('.el-table__row').length,
          alert: text.includes('由业务端点写入'),
          hasExpectedText: ${JSON.stringify(page.expectText || [])}.every(t => text.includes(t))
        });
      })()`, returnByValue: true,
    });
    const p = JSON.parse(probe.result.value);
    const shot = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: true });
    const dir = shotDir(page.dir);
    mkdirSync(dir, { recursive: true });
    const png = resolve(dir, `${page.name}.png`);
    writeFileSync(png, Buffer.from(shot.data, 'base64'));
    shots.push(png);

    const checks = [];
    if (page.minDisabled > 0) {
      checks.push([p.disabledInDialog >= page.minDisabled, `只读控件 ${p.disabledInDialog} 个（要求 ≥ ${page.minDisabled}）`]);
    }
    if (page.minRows > 0) {
      checks.push([p.rowCount >= page.minRows, `首屏表格 ${p.rowCount} 行（要求 ≥ ${page.minRows}，防 API 解包错误造成静默空表）`]);
    }
    for (const label of (page.expectButtons || [])) {
      checks.push([p.buttons.includes(label), `操作列存在「${label}」入口`]);
    }
    if (page.forbidText) checks.push([!p.hasForbiddenText, `不存在「${page.forbidText}」入口`]);
    if (page.forbidDelete) checks.push([!p.hasDeleteButton, '库存页无「删除」按钮']);
    if (page.expectText) checks.push([p.hasExpectedText, `包含关键文案 ${page.expectText.join(' / ')}`]);

    // 只读弹窗：打印 / 效期预警 / 经营报表
    for (const dlg of (page.dialogs || [])) {
      const d = await probeDialog(dlg);
      checks.push([d.found === true,
        `弹窗「${dlg.title}」打开${d.found ? '' : `（未找到，clicked=${d.clicked}，现有弹窗：${(d.titles || []).join('/')}）`}`]);
      if (dlg.minRows) checks.push([d.rows >= dlg.minRows, `弹窗内明细行 ${d.rows}（要求 ≥ ${dlg.minRows}）`]);
      if (dlg.minTabs) checks.push([d.tabs >= dlg.minTabs, `弹窗内页签 ${d.tabs} 个（要求 ≥ ${dlg.minTabs}）`]);
      const dshot = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: true });
      const ddir = shotDir(dlg.dir || page.dir || 'v1.2');
      mkdirSync(ddir, { recursive: true });
      const dpng = resolve(ddir, `${page.name}-${dlg.click}.png`);
      writeFileSync(dpng, Buffer.from(dshot.data, 'base64'));
      shots.push(dpng);
      await closeDialogs();
    }

    const errs = {
      console: consoleErrors.slice(before.console),
      page: pageErrors.slice(before.page),
      net: failedRequests.slice(before.net),
      http: httpErrors.slice(before.http),
    };
    checks.push(
      [errs.console.length === 0, `console error ${errs.console.length} 条`],
      [errs.page.length === 0, `JS 异常 ${errs.page.length} 条`],
      [errs.http.length === 0, `HTTP >= 400 ${errs.http.length} 条`],
      [errs.net.length === 0, `失败请求 ${errs.net.length} 条`],
    );
    const bad = checks.filter(([ok]) => !ok);
    if (bad.length) failures++;
    console.log(`  ${bad.length ? 'FAIL' : 'PASS'}  ${page.name}  表格 ${p.rowCount} 行 / 只读控件 ${p.disabledInDialog} 个 / 截图 ${png}`);
    for (const [okCheck, msg] of checks) console.log(`        ${okCheck ? '-' : '✗'} ${msg}`);
    for (const e of [...errs.console, ...errs.page, ...errs.http, ...errs.net]) console.log(`        ! ${e}`);
    void openResult;
  }

  console.log(`\n结果：${PAGES.length - failures}/${PAGES.length} 页面通过，截图 ${shots.length} 张`);
  shutdown(failures ? 1 : 0);
}

main().catch((e) => { console.error(`UI CHECK FAILED: ${e.message}`); shutdown(2); });
