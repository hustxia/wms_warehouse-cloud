import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/**
 * WMS V7.1 收货-上架闭环补强接口（入库域 wms-inbound，网关前缀 /wms_receipt_record/** 与 /wms_putaway_task/**）。
 *
 * <p>本文件放在 views/v71_inbound 下（不改动 src/api 目录），页面与枚举同源，
 * 枚举中文穷举与服务端 V71InboundService 的契约镜像保持一致。
 */
const BASE = '/api/demo'
// request.js 返回完整 Result{code,msg,data}；必须先解 Promise 再取 data。
const unwrap = (p) => Promise.resolve(p).then((r) => (r && r.data) || r)
const post = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'post', data }))
const put = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'put', data }))
const get = (url, params) => unwrap(request({ url: BASE + url, method: 'get', params }))
const del = (url) => unwrap(request({ url: BASE + url, method: 'delete' }))
const rid = (a) => newRequestId(a)

// ---------------- 枚举唯一真源 ----------------
export const DECISIONS = {
  ALLOW: { label: '容差内放行', type: 'success' },
  WARN: { label: '提示放行', type: 'warning' },
  BLOCK: { label: '超容差拦截', type: 'danger' }
}
export const SCOPE_TYPES = {
  SKU: { label: '按 SKU 作用域', type: 'primary' },
  SUPPLIER: { label: '按供应商作用域', type: 'info' }
}
export const DIFF_DIRECTIONS = {
  OVER: { label: '超收', type: 'danger' },
  SHORT: { label: '短收', type: 'warning' }
}
export const DIFF_STATUSES = {
  OPEN: { label: '待处理', type: 'danger' },
  HANDLED: { label: '已处理', type: 'warning' },
  CLOSED: { label: '已闭环', type: 'success' }
}
export const DIFF_TRANSITIONS = {
  OPEN: ['HANDLED', 'CLOSED'],
  HANDLED: ['CLOSED']
}
export const RULE_STATUSES = {
  ENABLED: { label: '生效', type: 'success' },
  DISABLED: { label: '失效', type: 'info' }
}
export const labelOf = (dict, key) => (dict[key] && dict[key].label) || dict[key] || key || '—'
export const typeOf = (dict, key) => (dict[key] && dict[key].type) || 'info'
export const optionOf = (dict) => Object.keys(dict).map((k) => ({ value: k, label: labelOf(dict, k) }))

const V71 = '/wms_receipt_record/v71'
const PV71 = '/wms_putaway_task/v71'

// ---------------- F-01 元数据 + 收货容差配置 ----------------
export const v71Meta = () => get(V71 + '/meta')
export const tolerancePage = (data) => post(V71 + '/tolerance/page', data)
export const toleranceDetail = (id) => get(V71 + '/tolerance/detail', { id })
export const toleranceCreate = (data) => post(V71 + '/tolerance', { requestId: rid('v71-tolerance'), ...data })
export const toleranceUpdate = (data) => put(V71 + '/tolerance', data)
export const toleranceStatus = (id, status) => post(V71 + '/tolerance/status', { id, status })
export const toleranceRemove = (id) => del(V71 + '/tolerance/' + id)

// ---------------- F-02 收货容差校验 + 只追加决策日志 ----------------
export const toleranceCheck = (data) => post(V71 + '/tolerance/check', { requestId: rid('v71-check'), ...data })
export const toleranceLogPage = (data) => post(V71 + '/tolerance/log/page', data)

// ---------------- F-03 收货差异登记与处理闭环 ----------------
export const diffRegister = (data) => post(V71 + '/diff/register', { requestId: rid('v71-diff'), ...data })
export const diffPage = (data) => post(V71 + '/diff/page', data)
export const diffHandle = (data) => post(V71 + '/diff/handle', { requestId: rid('v71-diff-handle'), ...data })

// ---------------- F-04 上架执行与覆盖留痕 ----------------
export const overrideExecute = (data) => post(PV71 + '/override/execute', { requestId: rid('v71-override'), ...data })
export const overridePage = (data) => post(PV71 + '/override/page', data)

// ---------------- F-05 汇总看板 ----------------
export const statsSummary = (data) => post(V71 + '/stats/summary', data)

// ---------------- 只读参考数据（复用既有只读端点） ----------------
export const inboundOrderChildren = (id) => get('/wms_inbound_order/' + id + '/with-children')
export const refOptions = () => get('/wms_master/ref-options')
