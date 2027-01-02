/**
 * 菜单业务分组配置（菜单文案与归组的唯一真源）。
 *
 * 背景：路由表里 V3.2~V7.0 是按版本迭代追加的，直接按路由树渲染菜单会出现十几个版本号分组，
 * 同一条业务链路的页面（如入库单与月台预约、盘点与调拨）被拆散。参考物业项目的「业务域 → 主要功能」
 * 组织方式，把所有叶子页面按仓储真实业务链路收敛为 10 个大模块：
 *   运营总览 → 基础资料 → 入库作业 → 库存与库内作业 → 出库与发运 → 盘点与调拨
 *   → 质检与增值服务 → 逆向物流 → 集成与设备 → 规则与运维
 *
 * 这里不改动任何路由 path（收藏夹 / e2e / 外部链接全部不受影响），
 * 侧栏菜单（layout）与首页业务导航都读这一份配置，两处永远一致。
 * 新增页面：把 path 加进对应分组的 pages 即可；忘了登记也不会丢——未登记的叶子页面
 * 会自动落到末尾「更多功能」兜底组。
 */

/** 业务分组（顺序即侧栏与首页的展示顺序；与 docs/requirements/WMS-功能清单-业务域版.md 一一对应） */
export const BUSINESS_GROUPS = [
  {
    key: 'overview',
    title: '运营总览',
    icon: 'el-icon-s-data',
    color: '#4d7cfe',
    desc: '经营看板 · 指标报表 · 账单与追溯',
    pages: [
      { path: '/v32/dashboard', title: '运营看板' },
      { path: '/v40/dashboard', title: '多货主看板' },
      { path: '/v70/metrics', title: '经营指标' },
      { path: '/v32/reports', title: '运营报表' },
      { path: '/v70/subscription', title: '报表订阅' },
      { path: '/v40/billing-trace', title: '账单与追溯' },
      { path: '/v81/trace', title: '单据级追溯' }
    ]
  },
  {
    key: 'master',
    title: '基础资料',
    icon: 'el-icon-s-management',
    color: '#14b8a6',
    desc: '仓库 · 库区 · 库位 · 货主 · 商品 · 主数据基座与导入',
    pages: [
      { path: '/wms_warehouse/base/wms_warehouse/list', title: '仓库管理' },
      { path: '/wms_warehouse/other/wms_zone/list', title: '库区管理' },
      { path: '/wms_warehouse/base/wms_location/list', title: '库位管理' },
      { path: '/wms_warehouse/other/wms_owner/list', title: '货主管理' },
      { path: '/wms_warehouse/product/wms_sku/list', title: '商品 SKU' },
      { path: '/v52/master', title: '主数据基座' },
      { path: '/v33/import', title: '主数据导入' },
      { path: '/v80/org', title: '组织主数据' },
      { path: '/v80/pack-conv', title: '包装换算' },
      { path: '/v80/sn-rule', title: '序列号规则' }
    ]
  },
  {
    key: 'inbound',
    title: '入库作业',
    icon: 'el-icon-download',
    color: '#0ea5a4',
    desc: '预约到货 → 收货登记 → 上架入位',
    pages: [
      { path: '/v32/dock', title: '月台与预约' },
      { path: '/wms_warehouse/inbound/wms_inbound_order/list', title: '入库单' },
      { path: '/wms_warehouse/inbound/wms_receipt_record/list', title: '收货记录' },
      { path: '/wms_warehouse/inbound/wms_putaway_task/list', title: '上架任务' },
      { path: '/v71/tolerance', title: '收货容差' },
      { path: '/v71/receive-diff', title: '收货差异' },
      { path: '/v71/putaway-override', title: '上架覆盖' },
      { path: '/v71/inbound-dashboard', title: '收货上架看板' }
    ]
  },
  {
    key: 'inventory',
    title: '库存与库内作业',
    icon: 'el-icon-box',
    color: '#8b5cf6',
    desc: '实时库存 · 流水占用 · 移库整理 · 异常调整',
    pages: [
      { path: '/wms_warehouse/stock/wms_inventory/list', title: '库存查询' },
      { path: '/wms_warehouse/stock/wms_inventory_txn/list', title: '库存流水' },
      { path: '/wms_warehouse/stock/wms_inventory_lock/list', title: '库存锁定' },
      { path: '/wms_warehouse/stock/wms_allocation/list', title: '分配明细' },
      { path: '/wms_warehouse/stock/wms_transfer_order/list', title: '移库单' },
      { path: '/v53/ops', title: '库内作业' },
      { path: '/v32/exception', title: '异常与调整单' },
      { path: '/v71/health', title: '库存健康度' },
      { path: '/v71/advice', title: '补货建议' },
      { path: '/v71/health-board', title: '健康看板' }
    ]
  },
  {
    key: 'outbound',
    title: '出库与发运',
    icon: 'el-icon-upload2',
    color: '#f59e0b',
    desc: '订单池 → 波次拣货 → 打包装车 → 发运',
    pages: [
      { path: '/wms_warehouse/outbound/wms_outbound_order/list', title: '出库单' },
      { path: '/v32/order-pool', title: '订单池调度' },
      { path: '/wms_warehouse/other/wms_wave/list', title: '波次管理' },
      { path: '/wms_warehouse/outbound/wms_pick_task/list', title: '拣货任务' },
      { path: '/v32/pack-load', title: '打包与装车' },
      { path: '/wms_warehouse/outbound/wms_shipment/list', title: '发货单' },
      { path: '/v71/sla', title: '承诺时效' },
      { path: '/v71/repick', title: '短拣补拣' },
      { path: '/v71/fulfillment-board', title: '履约看板' }
    ]
  },
  {
    key: 'stocktake-transfer',
    title: '盘点与调拨',
    icon: 'el-icon-sort',
    color: '#ec4899',
    desc: '盘点计划与实盘 → 仓间调拨 · 在途核销 · 差异处理',
    pages: [
      { path: '/v32/stocktake-plan', title: '盘点计划' },
      { path: '/wms_warehouse/stock/wms_stocktake_order/list', title: '盘点单' },
      { path: '/wms_warehouse/stock/wms_stocktake_item/list', title: '盘点明细' },
      { path: '/v41/transfer', title: '仓间调拨单' },
      { path: '/v41/transit', title: '在途库存' },
      { path: '/v41/diff', title: '调拨差异' },
      { path: '/v82/stocktake-diff', title: '盘点差异审核' },
      { path: '/v82/stocktake-reason', title: '差异原因码配置' }
    ]
  },
  {
    key: 'quality-vas',
    title: '质检与增值服务',
    icon: 'el-icon-s-claim',
    color: '#d97706',
    desc: '质检抽样判定 · 审批审核 · 组套加工 · 越库寄售',
    pages: [
      { path: '/v52/qc', title: '质检作业' },
      { path: '/v52/qc-config', title: '质检基础配置' },
      { path: '/v53/approval', title: '审批与审核' },
      { path: '/v40/ops', title: '建议 · 质检 · 补偿' },
      { path: '/v54/vas', title: '增值与组合加工' },
      { path: '/v54/crossdock', title: '越库与直通' },
      { path: '/v54/consignment', title: '寄售与 VMI' }
    ]
  },
  {
    key: 'reverse',
    title: '逆向物流',
    icon: 'el-icon-refresh-left',
    color: '#0ea5e9',
    desc: '退货预约 → 收货质检 → 报废换货 → 退货出库与追溯',
    pages: [
      { path: '/v51/request', title: '退货预约' },
      { path: '/v51/receipt', title: '退货收货与质检' },
      { path: '/v51/disposal', title: '逆向处置与追溯' },
      { path: '/v55/returnout', title: '退货出库' }
    ]
  },
  {
    key: 'integration-device',
    title: '集成与设备',
    icon: 'el-icon-connection',
    color: '#0284c7',
    desc: 'ERP/OMS 对接 · 打印通知 · 设备与硬件 · 开放平台',
    pages: [
      { path: '/v33/open-api', title: '开放接口与回传' },
      { path: '/v33/print', title: '打印机与任务' },
      { path: '/v55/integration', title: '对外集成适配' },
      { path: '/v55/notify', title: '通知通道' },
      { path: '/v56/device', title: '设备档案与利用率' },
      { path: '/v56/hardware', title: '模拟硬件作业' },
      { path: '/v56/industry', title: '行业扩展' },
      { path: '/v70/openapi', title: '开放治理' }
    ]
  },
  {
    key: 'governance',
    title: '规则与运维',
    icon: 'el-icon-set-up',
    color: '#6366f1',
    desc: '策略计费 · 一致性对账 · 预警调度 · 链路死信与审计',
    pages: [
      { path: '/v60/strategy', title: '策略配置' },
      { path: '/v60/decision', title: '决策留痕' },
      { path: '/v60/billing', title: '阶梯计费' },
      { path: '/v61/run', title: '对账任务' },
      { path: '/v61/diff', title: '差异工单' },
      { path: '/v61/adjust', title: '冲销复核' },
      { path: '/v32/alert', title: '预警与通知' },
      { path: '/v32/task-dispatch', title: '任务看板调度' },
      { path: '/v62/trace', title: '链路与慢SQL' },
      { path: '/v62/dlq', title: '死信与处置' },
      { path: '/v62/alert', title: '告警与看板' },
      { path: '/v53/audit', title: '审计与配置' }
    ]
  }
]

/** 首页「作业流程」条：从预约到发货的主链路，每步直达最常用的页面 */
export const FLOW_STEPS = [
  { title: '月台预约', hint: '到货预约与月台排期', icon: 'el-icon-time', path: '/v32/dock' },
  { title: '收货入库', hint: '入库单收货与批次登记', icon: 'el-icon-download', path: '/wms_warehouse/inbound/wms_inbound_order/list' },
  { title: '上架入位', hint: '推荐库位上架确认', icon: 'el-icon-box', path: '/wms_warehouse/inbound/wms_putaway_task/list' },
  { title: '拣货复核', hint: '波次拣货任务执行', icon: 'el-icon-shopping-cart-full', path: '/wms_warehouse/outbound/wms_pick_task/list' },
  { title: '打包发货', hint: '称重打包与集货装车', icon: 'el-icon-upload2', path: '/v32/pack-load' }
]

/**
 * 明细表不单独占侧栏菜单：通过主表详情 / 业务联动查看，避免菜单过长、入口重复。
 * 路由仍可直达（收藏夹 / 自动化 / 外部链接不受影响），只是不进侧栏与兜底组。
 */
export const HIDDEN_MENU_PATHS = new Set([
  '/wms_warehouse/inbound/wms_inbound_order_item/list',
  '/wms_warehouse/outbound/wms_outbound_order_item/list'
])

/**
 * 把路由表推导出的叶子页面按业务分组重建菜单。
 * @param {{path:string,title:string}[]} leafPages 路由表展平后的全部叶子页面
 * @returns {{key:string,path:string,title:string,icon:string,color:string,desc:string,pages:{path:string,title:string}[]}[]}
 */
export function buildMenuSections(leafPages) {
  const visible = (leafPages || []).filter(p => !HIDDEN_MENU_PATHS.has(p.path))
  const valid = new Set(visible.map(p => p.path))
  const used = new Set()
  const sections = BUSINESS_GROUPS.map(g => {
    const pages = g.pages
      .filter(p => valid.has(p.path))
      .map(p => {
        used.add(p.path)
        return { path: p.path, title: p.title }
      })
    return {
      key: g.key,
      // el-submenu 的 index：不能直接用作路由（el-menu 开了 router 模式），前面加保留前缀避免与真实路由冲突
      path: '/_group/' + g.key,
      title: g.title,
      icon: g.icon,
      color: g.color,
      desc: g.desc,
      pages
    }
  }).filter(g => g.pages.length)

  // 兜底：路由里存在但业务配置未登记的页面（例如代码生成器新加的页面）不能从菜单消失
  const rest = visible.filter(p => !used.has(p.path))
  if (rest.length) {
    sections.push({
      key: 'other',
      path: '/_group/other',
      title: '更多功能',
      icon: 'el-icon-folder-opened',
      color: '#94a3b8',
      desc: '尚未归类的业务页面',
      pages: rest.map(p => ({ path: p.path, title: p.title }))
    })
  }
  return sections
}

/**
 * 按当前路由定位所属业务分组与页面（供面包屑显示业务名，例如「入库作业 / 入库单」）。
 * 找不到（如首页）返回 null。
 */
export function locatePage(sections, path) {
  for (let i = 0; i < (sections || []).length; i++) {
    const g = sections[i]
    const hit = g.pages.find(p => path === p.path || (path && path.indexOf(p.path + '/') === 0))
    if (hit) return { group: g, page: hit }
  }
  return null
}
