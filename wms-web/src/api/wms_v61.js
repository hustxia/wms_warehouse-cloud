import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/** WMS V6.1 一致性对账与差异工单闭环接口（API + 枚举唯一真源）。 */
const BASE = '/api/demo'
// request.js 返回完整 Result{code,msg,data}；必须先解 Promise 再取 data。
const unwrap = (p) => Promise.resolve(p).then((r) => (r && r.data) || r)
const post = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'post', data }))
const get = (url, params) => unwrap(request({ url: BASE + url, method: 'get', params }))
const rid = (a) => newRequestId(a)

// ---------------- 枚举唯一真源（状态中文穷举） ----------------
export const DIFF_STATUS = {
  DETECTED: { label: '已发现差异', type: 'danger' },
  ANALYZED: { label: '已分析定因', type: 'warning' },
  ADJUSTING: { label: '冲销执行中', type: 'primary' },
  REVIEWED: { label: '冲销已复核', type: 'success' },
  CLOSED: { label: '差异已闭环', type: 'info' }
}
export const STATUS_TRANSITIONS = {
  DETECTED: 'ANALYZED',
  ANALYZED: 'ADJUSTING',
  ADJUSTING: 'REVIEWED',
  REVIEWED: 'CLOSED'
}
export const DIFF_TYPES = {
  ON_HAND_EXCESS: { label: '账面在库多于流水合计(盈库)', type: 'danger' },
  ON_HAND_SHORTAGE: { label: '账面在库少于流水合计(亏库)', type: 'warning' },
  AVAIL_IDENTITY: { label: '可用量恒等式偏离', type: 'info' },
  MIXED: { label: '在库与可用量双重偏离', type: 'danger' }
}
export const REASON_CODES = {
  ON_HAND_TAMPER: '绕过库存核心直接改账面',
  COUNT_SURPLUS: '盘点盈库',
  COUNT_SHORTAGE: '盘点亏库',
  OCCUPANCY_DRIFT: '占用/冻结量漂移',
  TXN_LOST: '流水缺失或丢失',
  SYSTEM_SYNC: '跨系统同步偏移',
  OTHER: '其他原因'
}
export const REVIEW_ACTIONS = {
  REASON: '原因与证据登记',
  SUBMIT: '复核提交',
  REVIEW: '双人复核确认',
  ADJUST_CHECK: '冲销流水校验',
  CLOSE_CHECK: '清理复核'
}
export const ADJUST_DIRECTIONS = {
  INCREASE: '盘盈补增(反向增加)',
  DECREASE: '盘亏冲减(反向减少)'
}
export const RUN_STATUS = {
  RUNNING: { label: '扫描中', type: 'warning' },
  FINISHED: { label: '扫描完成', type: 'success' },
  FAILED: { label: '扫描失败', type: 'danger' }
}
export const labelOf = (dict, key) => (dict[key] && dict[key].label) || dict[key] || key || '—'
export const typeOf = (dict, key) => (dict[key] && dict[key].type) || 'info'
export const optionOf = (dict) => Object.keys(dict).map((k) => ({ value: k, label: labelOf(dict, k) }))

const V61 = '/wms_inventory/v61'

// ---------------- F-01 元数据 ----------------
export const v61Meta = () => get(V61 + '/meta')

// ---------------- F-02 在库快照 ----------------
export const snapshotCapture = (data) => post(V61 + '/snapshot/capture', { requestId: rid('v61-snapshot'), ...data })
export const snapshotPage = (data) => post(V61 + '/snapshot/page', data)

// ---------------- F-03 对账任务与差异扫描 ----------------
export const runScan = (data) => post(V61 + '/run/scan', { requestId: rid('v61-run-scan'), ...data })
export const runPage = (data) => post(V61 + '/run/page', data)
export const runDetail = (id) => get(V61 + '/run/detail', { id })

// ---------------- F-04 / F-05 差异工单 ----------------
export const diffPage = (data) => post(V61 + '/diff/page', data)
export const diffDetail = (id) => get(V61 + '/diff/detail', { id })
export const diffTransition = (data) => post(V61 + '/diff/transition', { requestId: rid('v61-transition'), ...data })
export const diffReason = (data) => post(V61 + '/diff/reason', { requestId: rid('v61-reason'), ...data })
export const diffClose = (data) => post(V61 + '/diff/close', { requestId: rid('v61-close'), ...data })

// ---------------- F-08 / F-11 双人复核与只追加审计 ----------------
export const reviewSubmit = (data) => post(V61 + '/review/submit', { requestId: rid('v61-review-submit'), ...data })
export const reviewConfirm = (data) => post(V61 + '/review/confirm', { requestId: rid('v61-review-confirm'), ...data })
export const reviewPage = (data) => post(V61 + '/review/page', data)

// ---------------- F-06 / F-07 冲销调整 ----------------
export const adjustExecute = (data) => post(V61 + '/adjust/execute', { requestId: rid('v61-adjust'), ...data })
export const adjustPage = (data) => post(V61 + '/adjust/page', data)
export const adjustDetail = (id) => get(V61 + '/adjust/detail', { id })

// ---------------- F-09 / F-10 趋势汇总与只读 CSV 导出 ----------------
export const statsTrend = (data) => post(V61 + '/stats/trend', data)
export const statsSummary = (data) => post(V61 + '/stats/summary', data)
export const exportDiffCsv = (data) => post(V61 + '/export/diff-csv', data)
