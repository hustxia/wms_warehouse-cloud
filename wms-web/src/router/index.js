import Vue from 'vue'
import VueRouter from 'vue-router'
import Layout from '@/layout/index.vue'
import genRoutes from './gen-routes'

Vue.use(VueRouter)

const routes = [
  {
    path: '/login',
    name: 'Login',
    component: () => import('@/views/login.vue'),
    // hidden: 不进侧栏菜单树（否则登录页会被当成一个"系统"混进菜单，业务域全部降级成叶子项）
    hidden: true,
    meta: { title: '登录' }
  },
  {
    // V3.1：PDA 移动端 Web/PWA 独立入口，扫码枪回车作业，不占 PC 侧栏
    path: '/pda',
    name: 'PdaWorkbench',
    component: () => import('@/views/pda/index.vue'),
    hidden: true,
    meta: { title: 'PDA 作业' }
  },
  {
    path: '/',
    component: Layout,
    redirect: '/home',
    children: [
      {
        path: 'home',
        name: 'Home',
        component: () => import('@/views/index.vue'),
        meta: { title: '首页' }
      }
    ]
  },
  {
    // V3.2：现场节点与运营闭环（月台预约 / 打包装车 / 订单池 / 任务调度 / 异常调整 / 预警通知 / 盘点计划 / 报表 / 看板）
    path: '/v32',
    component: Layout,
    meta: { title: 'V3.2 运营闭环' },
    children: [
      { path: 'dashboard', name: 'V32Dashboard', component: () => import('@/views/v32/dashboard.vue'), meta: { title: '运营看板' } },
      { path: 'dock', name: 'V32Dock', component: () => import('@/views/v32/dock.vue'), meta: { title: '月台与预约' } },
      { path: 'pack-load', name: 'V32PackLoad', component: () => import('@/views/v32/pack-load.vue'), meta: { title: '打包与装车' } },
      { path: 'order-pool', name: 'V32OrderPool', component: () => import('@/views/v32/order-pool.vue'), meta: { title: '订单池调度' } },
      { path: 'task-dispatch', name: 'V32TaskDispatch', component: () => import('@/views/v32/task-dispatch.vue'), meta: { title: '任务看板调度' } },
      { path: 'exception', name: 'V32Exception', component: () => import('@/views/v32/exception.vue'), meta: { title: '异常与调整单' } },
      { path: 'alert', name: 'V32Alert', component: () => import('@/views/v32/alert.vue'), meta: { title: '预警与通知' } },
      { path: 'stocktake-plan', name: 'V32StocktakePlan', component: () => import('@/views/v32/stocktake-plan.vue'), meta: { title: '盘点计划' } },
      { path: 'reports', name: 'V32Reports', component: () => import('@/views/v32/reports.vue'), meta: { title: '运营报表' } }
    ]
  },
  {
    // V3.3：集成与初始化（开放接口/状态回传 / 打印机与任务 / 主数据导入向导）
    path: '/v33',
    component: Layout,
    meta: { title: 'V3.3 集成与初始化' },
    children: [
      { path: 'open-api', name: 'V33OpenApi', component: () => import('@/views/v33/open-api.vue'), meta: { title: '开放接口与回传' } },
      { path: 'import', name: 'V33Import', component: () => import('@/views/v33/import.vue'), meta: { title: '主数据导入' } },
      { path: 'print', name: 'V33Print', component: () => import('@/views/v33/print.vue'), meta: { title: '打印机与任务' } }
    ]
  },
  {
    // V4.0：规模化与协同智能（多货主强隔离 / 账单与追溯 / 建议质检与补偿）
    path: '/v40',
    component: Layout,
    meta: { title: 'V4.0 规模化与协同智能' },
    children: [
      { path: 'dashboard', name: 'V40Dashboard', component: () => import('@/views/v40/dashboard.vue'), meta: { title: '多货主看板' } },
      { path: 'billing-trace', name: 'V40BillingTrace', component: () => import('@/views/v40/billing-trace.vue'), meta: { title: '账单与追溯' } },
      { path: 'ops', name: 'V40Ops', component: () => import('@/views/v40/ops.vue'), meta: { title: '建议质检与补偿' } }
    ]
  },
  {
    // V4.1：仓间调拨与单据级货主隔离（调拨单 / 在途库存 / 调拨差异）
    path: '/v41',
    component: Layout,
    meta: { title: 'V4.1 仓间调拨' },
    children: [
      { path: 'transfer', name: 'V41Transfer', component: () => import('@/views/v41/transfer.vue'), meta: { title: '仓间调拨单' } },
      { path: 'transit', name: 'V41Transit', component: () => import('@/views/v41/transit.vue'), meta: { title: '在途库存' } },
      { path: 'diff', name: 'V41Diff', component: () => import('@/views/v41/diff.vue'), meta: { title: '调拨差异' } }
    ]
  },
  {
    // V5.1：退货与逆向物流闭环（退货预约 / 退货收货与质检 / 逆向处置与追溯）
    path: '/v51',
    component: Layout,
    meta: { title: 'V5.1 退货与逆向物流' },
    children: [
      { path: 'request', name: 'V51Request', component: () => import('@/views/v51/request.vue'), meta: { title: '退货预约' } },
      { path: 'receipt', name: 'V51Receipt', component: () => import('@/views/v51/receipt.vue'), meta: { title: '退货收货与质检' } },
      { path: 'disposal', name: 'V51Disposal', component: () => import('@/views/v51/disposal.vue'), meta: { title: '逆向处置与追溯' } }
    ]
  },
  {
    path: '/v52',
    component: Layout,
    meta: { title: 'V5.2 质检深化与主数据基座' },
    children: [
      { path: 'qc', name: 'V52Qc', component: () => import('@/views/v52/qc.vue'), meta: { title: '质检作业' } },
      { path: 'qc-config', name: 'V52QcConfig', component: () => import('@/views/v52/qc-config.vue'), meta: { title: '质检基础配置' } },
      { path: 'master', name: 'V52Master', component: () => import('@/views/v52/master.vue'), meta: { title: '主数据基座' } }
    ]
  },
  {
    // V5.3：作业补缺与审批挂载（审批与审核 / 库内作业 / 审计与配置）
    path: '/v53',
    component: Layout,
    meta: { title: 'V5.3 作业补缺与审批挂载' },
    children: [
      { path: 'approval', name: 'V53Approval', component: () => import('@/views/v53/approval.vue'), meta: { title: '审批与审核' } },
      { path: 'ops', name: 'V53Ops', component: () => import('@/views/v53/ops.vue'), meta: { title: '库内作业' } },
      { path: 'audit', name: 'V53Audit', component: () => import('@/views/v53/audit.vue'), meta: { title: '审计与配置' } }
    ]
  },
  {
    // V5.4：增值服务与组合加工（增值与组合加工 / 越库与直通 / 寄售与 VMI）
    path: '/v54',
    component: Layout,
    meta: { title: 'V5.4 增值服务与组合加工' },
    children: [
      { path: 'vas', name: 'V54Vas', component: () => import('@/views/v54/vas.vue'), meta: { title: '增值与组合加工' } },
      { path: 'crossdock', name: 'V54Crossdock', component: () => import('@/views/v54/crossdock.vue'), meta: { title: '越库与直通' } },
      { path: 'consignment', name: 'V54Consignment', component: () => import('@/views/v54/consignment.vue'), meta: { title: '寄售与 VMI' } }
    ]
  },
  {
    // V5.5：对外集成与通知通道（对外集成适配 / 通知通道 / 退货出库）
    path: '/v55',
    component: Layout,
    meta: { title: 'V5.5 对外集成与通知通道' },
    children: [
      { path: 'integration', name: 'V55Integration', component: () => import('@/views/v55/integration.vue'), meta: { title: '对外集成适配' } },
      { path: 'notify', name: 'V55Notify', component: () => import('@/views/v55/notify.vue'), meta: { title: '通知通道' } },
      { path: 'returnout', name: 'V55Returnout', component: () => import('@/views/v55/returnout.vue'), meta: { title: '退货出库' } }
    ]
  },
  {
    // V5.6：行业扩展与硬件（设备档案与利用率 / 模拟硬件作业 / 行业扩展；独立验收不进主线断言）
    path: '/v56',
    component: Layout,
    meta: { title: 'V5.6 行业扩展与硬件' },
    children: [
      { path: 'device', name: 'V56Device', component: () => import('@/views/v56/device.vue'), meta: { title: '设备档案与利用率' } },
      { path: 'hardware', name: 'V56Hardware', component: () => import('@/views/v56/hardware.vue'), meta: { title: '模拟硬件作业' } },
      { path: 'industry', name: 'V56Industry', component: () => import('@/views/v56/industry.vue'), meta: { title: '行业扩展' } }
    ]
  },
  {
    // V6.0：规则引擎与策略可配置（策略配置 / 决策留痕 / 阶梯计费）
    path: '/v60',
    component: Layout,
    meta: { title: 'V6.0 规则引擎与策略可配置' },
    children: [
      { path: 'strategy', name: 'V60Strategy', component: () => import('@/views/v60/strategy.vue'), meta: { title: '策略配置' } },
      { path: 'decision', name: 'V60Decision', component: () => import('@/views/v60/decision.vue'), meta: { title: '决策留痕' } },
      { path: 'billing', name: 'V60Billing', component: () => import('@/views/v60/billing.vue'), meta: { title: '阶梯计费' } }
    ]
  },
  {
    // V6.1：一致性对账与差异工单闭环（对账任务 / 差异工单 / 冲销复核）
    path: '/v61',
    component: Layout,
    meta: { title: 'V6.1 一致性对账与差异工单闭环' },
    children: [
      { path: 'run', name: 'V61Run', component: () => import('@/views/v61/run.vue'), meta: { title: '对账任务' } },
      { path: 'diff', name: 'V61Diff', component: () => import('@/views/v61/diff.vue'), meta: { title: '差异工单' } },
      { path: 'adjust', name: 'V61Adjust', component: () => import('@/views/v61/adjust.vue'), meta: { title: '冲销复核' } }
    ]
  },
  {
    // V6.2：可观测性与运维韧性（链路与慢SQL / 死信与处置 / 告警与看板）
    path: '/v62',
    component: Layout,
    meta: { title: 'V6.2 可观测性与运维韧性' },
    children: [
      { path: 'trace', name: 'V62Trace', component: () => import('@/views/v62/trace.vue'), meta: { title: '链路与慢SQL' } },
      { path: 'dlq', name: 'V62Dlq', component: () => import('@/views/v62/dlq.vue'), meta: { title: '死信与处置' } },
      { path: 'alert', name: 'V62Alert', component: () => import('@/views/v62/alert.vue'), meta: { title: '告警与看板' } }
    ]
  },
  {
    // V7.0：经营分析与开放平台治理（经营指标 / 报表订阅 / 开放治理）
    path: '/v70',
    component: Layout,
    meta: { title: 'V7.0 经营分析与开放平台治理' },
    children: [
      { path: 'metrics', name: 'V70Metrics', component: () => import('@/views/v70/metrics.vue'), meta: { title: '经营指标' } },
      { path: 'subscription', name: 'V70Subscription', component: () => import('@/views/v70/subscription.vue'), meta: { title: '报表订阅' } },
      { path: 'openapi', name: 'V70Openapi', component: () => import('@/views/v70/openapi.vue'), meta: { title: '开放治理' } }
    ]
  },
  {
    // V7.1：入库补强 · 出库履约 · 库存健康度（10 页，按业务域归入侧栏分组）
    path: '/v71',
    component: Layout,
    meta: { title: '入库补强 · 出库履约 · 库存健康度' },
    children: [
      { path: 'tolerance', name: 'V71Tolerance', component: () => import('@/views/v71_inbound/tolerance.vue'), meta: { title: '收货容差' } },
      { path: 'receive-diff', name: 'V71ReceiveDiff', component: () => import('@/views/v71_inbound/diff.vue'), meta: { title: '收货差异' } },
      { path: 'putaway-override', name: 'V71PutawayOverride', component: () => import('@/views/v71_inbound/putaway.vue'), meta: { title: '上架覆盖' } },
      { path: 'inbound-dashboard', name: 'V71InboundDashboard', component: () => import('@/views/v71_inbound/dashboard.vue'), meta: { title: '收货上架看板' } },
      { path: 'sla', name: 'V71Sla', component: () => import('@/views/v71_outbound/sla.vue'), meta: { title: '承诺时效' } },
      { path: 'repick', name: 'V71Repick', component: () => import('@/views/v71_outbound/repick.vue'), meta: { title: '短拣补拣' } },
      { path: 'fulfillment-board', name: 'V71FulfillmentBoard', component: () => import('@/views/v71_outbound/board.vue'), meta: { title: '履约看板' } },
      { path: 'health', name: 'V71Health', component: () => import('@/views/v71_inventory/health.vue'), meta: { title: '库存健康度' } },
      { path: 'advice', name: 'V71Advice', component: () => import('@/views/v71_inventory/advice.vue'), meta: { title: '补货建议' } },
      { path: 'health-board', name: 'V71HealthBoard', component: () => import('@/views/v71_inventory/board.vue'), meta: { title: '健康看板' } }
    ]
  },
  {
    // V8.0 维度收口：多组织 / 包装换算 / 序列号规则与分配
    path: '/v80',
    component: Layout,
    meta: { title: '维度收口' },
    children: [
      { path: 'org', name: 'V80MasterOrg', component: () => import('@/views/v80_master/org.vue'), meta: { title: '组织主数据' } },
      { path: 'pack-conv', name: 'V80MasterPackConv', component: () => import('@/views/v80_master/pack-conv.vue'), meta: { title: '包装换算' } },
      { path: 'sn-rule', name: 'V80MasterSnRule', component: () => import('@/views/v80_master/sn-rule.vue'), meta: { title: '序列号规则' } }
    ]
  },
  {
    // V8.1 单据级追溯：入库 5 节点 / 出库 6 节点只读聚合
    path: '/v81',
    component: Layout,
    meta: { title: '单据级追溯' },
    children: [
      { path: 'trace', name: 'V81TraceIndex', component: () => import('@/views/v81_trace/index.vue'), meta: { title: '单据级追溯' } }
    ]
  },
  {
    // V8.2 盘点差异审核闭环：原因码 / 差异审核 / 调整单
    path: '/v82',
    component: Layout,
    meta: { title: '盘点差异审核' },
    children: [
      { path: 'stocktake-diff', name: 'V82StocktakeDiff', component: () => import('@/views/v82_stocktake/diff.vue'), meta: { title: '盘点差异审核' } },
      { path: 'stocktake-reason', name: 'V82StocktakeReason', component: () => import('@/views/v82_stocktake/reason.vue'), meta: { title: '差异原因码配置' } }
    ]
  },
  ...genRoutes
]

const router = new VueRouter({
  routes
})

// 未登录一律踢到 /login；401 时 request.js 会清 token 并跳这里
router.beforeEach((to, from, next) => {
  const token = localStorage.getItem('token')
  if (to.path !== '/login' && !token) {
    next('/login')
  } else {
    next()
  }
})

export default router
