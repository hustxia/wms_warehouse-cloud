import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/** WMS V7.0 经营分析与开放平台治理接口（API + 枚举唯一来源）。 */
const BASE = '/api/demo'
// request.js 返回完整 Result{code,msg,data}；必须先解 Promise 再取 data。
const unwrap = (p) => Promise.resolve(p).then((r) => (r && r.data) || r)
const post = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'post', data }))
const get = (url, params) => unwrap(request({ url: BASE + url, method: 'get', params }))
const rid = (a) => newRequestId(a)

// ---------------- 枚举唯一真源（中文穷举） ----------------
export const SUBSCRIPTION_STATUS = {
  ENABLED: { label: '已启用', type: 'success' },
  RUNNING: { label: '生成中', type: 'warning' },
  DONE: { label: '已生成', type: 'primary' },
  PAUSED: { label: '已暂停', type: 'info' }
}
export const SCOPES = {
  WAREHOUSE: { label: '按仓库', type: 'primary' },
  OWNER: { label: '按货主', type: 'info' },
  ALL: { label: '全量', type: 'success' }
}
export const GRANULARITIES = {
  DAILY: { label: '每日', type: 'primary' },
  WEEKLY: { label: '每周', type: 'info' },
  MONTHLY: { label: '每月', type: 'warning' }
}
export const EXPORT_TYPES = {
  snapshot: { label: '指标快照', type: 'primary' },
  subscription: { label: '订阅任务', type: 'info' },
  rate: { label: '限流策略', type: 'warning' },
  sla: { label: 'SLA统计', type: 'success' },
  keyHistory: { label: '密钥轮换历史', type: 'danger' }
}
export const APP_STATUS = {
  1: { label: '启用', type: 'success' },
  0: { label: '停用', type: 'info' }
}
export const HEALTH_LEVELS = {
  EXCELLENT: { label: '优秀', type: 'success' },
  GOOD: { label: '良好', type: 'primary' },
  WATCH: { label: '需关注', type: 'warning' },
  RISK: { label: '风险', type: 'danger' }
}
export const ENABLED_FLAG = {
  1: { label: '启用', type: 'success' },
  0: { label: '停用', type: 'info' }
}
export const labelOf = (dict, key) => (dict[key] && dict[key].label) || key || '—'
export const typeOf = (dict, key) => (dict[key] && dict[key].type) || 'info'
export const optionOf = (dict) => Object.keys(dict).map((k) => ({ value: k, label: dict[k].label }))

const V70 = '/wms_inventory/v70'

// ---------------- F-01 / F-02 元数据与指标字典 ----------------
export const v70Meta = () => get(V70 + '/meta')
export const metricDict = (data) => post(V70 + '/metric/dict', data)

// ---------------- F-03 / F-04 指标快照与经营看板 ----------------
export const snapshotGenerate = (data) => post(V70 + '/snapshot/generate', { requestId: rid('v70-snapshot'), ...data })
export const snapshotPage = (data) => post(V70 + '/snapshot/page', data)
export const dashboard = (data) => post(V70 + '/dashboard', data)

// ---------------- F-05 / F-10 报表订阅与导出任务 ----------------
export const subscriptionPage = (data) => post(V70 + '/subscription/page', data)
export const subscriptionSave = (data) => post(V70 + '/subscription/save', { requestId: rid('v70-sub-save'), ...data })
export const subscriptionRun = (data) => post(V70 + '/subscription/run', { requestId: rid('v70-sub-run'), ...data })
export const subscriptionToggle = (data) => post(V70 + '/subscription/toggle', { requestId: rid('v70-sub-toggle'), ...data })

// ---------------- F-06 密钥轮换（历史只追加，仅掩码） ----------------
export const openKeyRotate = (data) => post(V70 + '/open/key/rotate', { requestId: rid('v70-key-rotate'), ...data })
export const openKeyHistory = (data) => post(V70 + '/open/key/history', data)

// ---------------- F-07 限流策略（列转行，零 DDL） ----------------
export const openRatePage = (data) => post(V70 + '/open/rate/page', data)
export const openRateSave = (data) => post(V70 + '/open/rate/save', { requestId: rid('v70-rate-save'), ...data })
export const openRateToggle = (data) => post(V70 + '/open/rate/toggle', { requestId: rid('v70-rate-toggle'), ...data })
export const openRateEffective = (data) => post(V70 + '/open/rate/effective', data)

// ---------------- F-08 / F-09 SLA 与应用健康分 ----------------
export const openSlaPage = (data) => post(V70 + '/open/sla/page', data)
export const openSlaCalc = (data) => post(V70 + '/open/sla/calc', data)
export const openAppHealth = (data) => post(V70 + '/open/app/health', data)
export const openAppToggle = (data) => post(V70 + '/open/app/toggle', { requestId: rid('v70-app-toggle'), ...data })

// ---------------- F-11 / F-12 只读导出与守卫核验 ----------------
export const exportCsv = (params) => get(V70 + '/export/csv', params)
export const guardVerify = (data) => post(V70 + '/guard/verify', data)
