import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/** WMS V6.0 规则引擎与策略可配置接口（API + 枚举唯一来源）。 */
const BASE = '/api/demo'
// request.js 返回完整 Result{code,msg,data}；必须先解 Promise 再取 data。
const unwrap = (p) => Promise.resolve(p).then((r) => (r && r.data) || r)
const post = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'post', data }))
const get = (url, params) => unwrap(request({ url: BASE + url, method: 'get', params }))
const rid = (a) => newRequestId(a)

// ---------------- 枚举唯一真源 ----------------
export const ALLOC_ACTIONS = {
  FIFO: { label: '先进先出(FIFO)', type: 'primary' },
  FEFO: { label: '近效期先出(FEFO)', type: 'success' },
  NEAR_EXPIRY: { label: '近效期优先(少量先清)', type: 'warning' }
}
export const SPLIT_MODES = {
  AVAILABLE: { label: '按可用量拆单', type: 'primary' },
  EXPIRY: { label: '按效期拆单', type: 'warning' },
  CARRIER: { label: '按承运商拆单', type: 'info' }
}
export const PATH_STATUS = {
  SUGGESTED: { label: '待确认建议', type: 'info' },
  ACCEPTED: { label: '已采纳', type: 'success' },
  OVERRIDDEN: { label: '人工已覆盖', type: 'warning' }
}
export const TIER_CALC_MODES = {
  TIERED_PROGRESSIVE: { label: '按区间累进', type: 'primary' },
  TIERED_FLAT: { label: '满量阶梯单价', type: 'info' }
}
export const STRATEGY_GROUPS = {
  INVENTORY: '库存域', OUTBOUND: '出库域', WAVE: '波次域', BILLING: '计费域'
}
export const labelOf = (dict, key) => (dict[key] && dict[key].label) || key || '—'
export const typeOf = (dict, key) => (dict[key] && dict[key].type) || 'info'
export const optionOf = (dict) => Object.keys(dict).map((k) => ({ value: k, label: dict[k].label }))

const V60 = '/wms_inventory/v60'

// ---------------- 元数据与策略配置 ----------------
export const v60Meta = () => get(V60 + '/meta')
export const strategyPage = (data) => post(V60 + '/strategy/page', data)
export const strategySave = (data) => post(V60 + '/strategy/save', { requestId: rid('v60-strategy-save'), ...data })
export const strategyToggle = (data) => post(V60 + '/strategy/toggle', { requestId: rid('v60-strategy-toggle'), ...data })
export const strategySwitch = (data) => post(V60 + '/strategy/switch', { requestId: rid('v60-strategy-switch'), ...data })
export const strategyEffective = (params) => get(V60 + '/strategy/effective', params)
export const strategyCandidates = (data) => post(V60 + '/strategy/candidates', data)
export const strategyAllocate = (data) => post(V60 + '/strategy/allocate', { requestId: rid('v60-allocate'), ...data })

// ---------------- 业务策略落点 ----------------
export const pickAdvise = (data) => post(V60 + '/pick/advise', { requestId: rid('v60-pick-advise'), ...data })
export const pickPathOverride = (data) => post(V60 + '/pick/path/override', { requestId: rid('v60-path-override'), ...data })
export const wavePlan = (data) => post(V60 + '/wave/plan', data)
export const orderMergePlan = (data) => post(V60 + '/order/merge/plan', data)
export const orderSplit = (data) => post(V60 + '/order/split', { requestId: rid('v60-split'), ...data })
export const orderSplitPage = (data) => post(V60 + '/order/split/page', data)
export const carrierSelect = (data) => post(V60 + '/carrier/select', data)
export const locationAssign = (data) => post(V60 + '/location/assign', data)
export const replenishPlan = (data) => post(V60 + '/replenish/plan', { requestId: rid('v60-replenish'), ...data })
export const priorityPlan = (data) => post(V60 + '/priority/plan', data)

// ---------------- 决策留痕（只追加） ----------------
export const decisionPage = (data) => post(V60 + '/decision/page', data)
export const decisionDetail = (id) => get(V60 + '/decision/detail', { id })

// ---------------- 阶梯计费 ----------------
export const billingTierPage = (data) => post(V60 + '/billing/tier/page', data)
export const billingTierSave = (data) => post(V60 + '/billing/tier/save', { requestId: rid('v60-tier-save'), ...data })
export const billingTierCalc = (data) => post(V60 + '/billing/tier/calc', data)
