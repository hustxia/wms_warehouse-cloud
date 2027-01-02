import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'
import { fetchRefOptions } from '@/api/wms_ref_options'

/**
 * WMS V7.1 出库域履约时效与短拣闭环接口（wms-outbound，网关前缀 /wms_outbound_order/v71）。
 *
 * <p>契约以 V71OutboundController 为准（17 个端点）：
 * sla=承诺时效与口径配置/判定扫描、repick=短拣补拣闭环/缺货关闭、board=履约看板。
 * <p>本文件放在 views/v71_outbound 下（不改动 src/api 目录），枚举中文与服务端
 * V71OutboundSlaService / V71RepickService 的标签表保持一致。
 */
const BASE = '/api/demo'
// request.js 返回完整 Result{code,msg,data}；必须先解 Promise 再取 data。
const unwrap = (p) => Promise.resolve(p).then((r) => (r && r.data) || r)
const post = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'post', data }))
// 写操作 silent：不再弹全局提示，由页面统一 this.$message.error(err.message) 展示后端中文原因。
const postWrite = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'post', data, silent: true }))
const get = (url, params) => unwrap(request({ url: BASE + url, method: 'get', params }))
const rid = (action) => newRequestId(action)

export const V71 = '/wms_outbound_order/v71'

// ---------------- 枚举唯一真源（镜像后端 SCOPE_LABELS / PROMISE_LABELS / SLA_STATUS_LABELS / STATUS_LABELS） ----------------
export const SCOPE_TYPES = {
  DEFAULT: { label: '默认口径', type: 'info' },
  CARRIER: { label: '按承运商', type: 'primary' },
  CUSTOMER: { label: '按客户', type: 'success' }
}
export const PROMISE_TYPES = {
  PICK_DONE: { label: '拣货完成时限', type: 'primary' },
  SHIP_OUT: { label: '发运出库时限', type: 'warning' }
}
export const SLA_STATUSES = {
  NORMAL: { label: '时效正常', type: 'success' },
  AT_RISK: { label: '临近超时', type: 'warning' },
  BREACHED: { label: '已超时', type: 'danger' }
}
export const REPICK_STATUSES = {
  CREATED: { label: '待派工', type: 'warning' },
  ASSIGNED: { label: '补拣中', type: 'primary' },
  DONE: { label: '补拣完成', type: 'success' },
  CANCELLED: { label: '已取消', type: 'info' }
}
export const STOCKOUT_REASONS = {
  OUT_OF_STOCK: { label: '库位无实物', type: 'danger' },
  SKU_DISABLED: { label: 'SKU已停用', type: 'warning' },
  OWNER_CANCEL: { label: '货主取消', type: 'info' },
  QUALITY_HOLD: { label: '质量暂扣', type: 'warning' },
  OTHER: { label: '其他', type: 'info' }
}
/** 口径规则生效开关（wms_sla_policy.enabled：1 生效 / 0 失效） */
export const ENABLED_OPTIONS = [{ value: 1, label: '生效' }, { value: 0, label: '失效' }]

export const labelOf = (dict, key) => (dict[key] && dict[key].label) || dict[key] || key || '—'
export const typeOf = (dict, key) => (dict[key] && dict[key].type) || 'info'
export const optionOf = (dict) => Object.keys(dict).map((k) => ({ value: k, label: labelOf(dict, k) }))

// ---------------- F-01 元数据 / 时效口径配置 / 承诺时效 ----------------
export const v71OutboundMeta = () => get(V71 + '/meta')
export const policyPage = (data) => post(V71 + '/policy/page', data)
export const policySave = (data) => postWrite(V71 + '/policy/save', { requestId: rid('v71out-policy-save'), ...data })
export const slaPage = (data) => post(V71 + '/sla/page', data)
export const slaDetail = (id) => get(V71 + '/sla/detail', { id })
export const slaCreate = (data) => postWrite(V71 + '/sla/create', { requestId: rid('v71out-sla-create'), ...data })

// ---------------- F-02 时效判定与预警（扫描 + 只追加超时日志） ----------------
export const slaScan = (data) => postWrite(V71 + '/sla/scan', { requestId: rid('v71out-sla-scan'), ...data })
export const breachPage = (data) => post(V71 + '/sla/breach/page', data)

// ---------------- F-03 短拣确认与补拣闭环 ----------------
export const repickPage = (data) => post(V71 + '/repick/page', data)
export const repickDetail = (id) => get(V71 + '/repick/detail', { id })
export const repickConfirm = (data) => postWrite(V71 + '/repick/confirm', { requestId: rid('v71out-repick-confirm'), ...data })
export const repickAssign = (data) => postWrite(V71 + '/repick/assign', { requestId: rid('v71out-repick-assign'), ...data })
export const repickDone = (data) => postWrite(V71 + '/repick/done', { requestId: rid('v71out-repick-done'), ...data })
export const repickCancel = (data) => postWrite(V71 + '/repick/cancel', { requestId: rid('v71out-repick-cancel'), ...data })

// ---------------- F-04 缺货关闭（放弃补拣，不改发运状态） ----------------
export const stockoutClose = (data) => postWrite(V71 + '/repick/stockout-close', { requestId: rid('v71out-stockout-close'), ...data })
export const stockoutPage = (data) => post(V71 + '/stockout/page', data)

// ---------------- F-05 履约看板（只读） ----------------
export const fulfillmentBoard = (data) => post(V71 + '/board', data)

// ---------------- 只读参考数据（复用既有主数据下拉端点） ----------------
export const refOptions = () => fetchRefOptions()
