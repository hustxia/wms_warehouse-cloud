import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/** WMS V6.2 可观测性与运维韧性接口（API + 枚举唯一真源）。 */
const BASE = '/api/demo'
// request.js 返回完整 Result{code,msg,data}；必须先解 Promise 再取 data。
const unwrap = (p) => Promise.resolve(p).then((r) => (r && r.data) || r)
const post = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'post', data }))
const get = (url, params) => unwrap(request({ url: BASE + url, method: 'get', params }))
const rid = (a) => newRequestId(a)

// ---------------- 枚举唯一真源（状态中文穷举） ----------------
export const SPAN_METHODS = {
  GET: { label: 'GET 查询', type: 'primary' },
  POST: { label: 'POST 提交', type: 'success' },
  PUT: { label: 'PUT 更新', type: 'info' },
  DELETE: { label: 'DELETE 删除', type: 'danger' },
  SQL: { label: 'SQL 执行', type: 'warning' },
  MQ: { label: 'MQ 消息', type: 'info' }
}
export const REPLAY_STATUSES = {
  APPLIED: { label: '已申请', type: 'info' },
  REPLAYED: { label: '已交补偿链路', type: 'success' },
  FAILED: { label: '重放失败', type: 'danger' },
  CANCELLED: { label: '已撤销', type: 'info' }
}
export const ALERT_STATUSES = {
  OPEN: { label: '待确认', type: 'danger' },
  ACK: { label: '已确认', type: 'warning' },
  ESCALATED: { label: '已升级', type: 'primary' },
  CLOSED: { label: '已关闭', type: 'success' }
}
export const ALERT_LEVELS = {
  INFO: { label: '提示', type: 'info' },
  WARN: { label: '预警', type: 'warning' },
  CRITICAL: { label: '严重', type: 'danger' }
}
export const ALERT_ACTIONS = {
  ACK: { label: '确认', type: 'warning' },
  ESCALATE: { label: '升级', type: 'primary' },
  CLOSE: { label: '关闭', type: 'success' }
}
export const SILENCE_STATUSES = {
  ACTIVE: { label: '生效中', type: 'success' },
  CANCELLED: { label: '已撤销', type: 'info' }
}
export const SILENCE_EFFECTIVE = {
  true: { label: '已静默', type: 'warning' },
  false: { label: '未静默', type: 'success' }
}
export const HEALTH_LEVELS = {
  HEALTHY: { label: '健康', type: 'success' },
  WARN: { label: '需关注', type: 'warning' },
  DEGRADED: { label: '降级', type: 'danger' }
}
export const TICKET_STATUSES = {
  OPEN: { label: '待处理', type: 'danger' },
  ASSIGNED: { label: '已指派', type: 'warning' },
  IN_APPROVAL: { label: '审批中', type: 'primary' },
  RESOLVED: { label: '已解决', type: 'success' },
  CLOSED: { label: '已关闭', type: 'info' }
}
export const CSV_KINDS = {
  TRACE: '链路跨度', SLOW_SQL: '慢SQL登记', DLQ: '死信台账', REPLAY: '重放审计',
  ALERT: '告警事件', SILENCE: '静默窗口', TICKET: '运维工单', TICKET_LOG: '处置留痕'
}
export const labelOf = (dict, key) => (dict[key] && dict[key].label) || key || '—'
export const typeOf = (dict, key) => (dict[key] && dict[key].type) || 'info'
export const optionOf = (dict) => Object.keys(dict).map((k) => ({ value: k, label: dict[k].label }))

const V62 = '/wms_inventory/v62'

// ---------------- F-01 元数据 ----------------
export const v62Meta = () => get(V62 + '/meta')

// ---------------- F-02 链路跨度与链路树 ----------------
export const traceSpanSave = (data) => post(V62 + '/trace/span/save', { requestId: rid('v62-span'), ...data })
export const traceSpanPage = (data) => post(V62 + '/trace/span/page', data)
export const traceTree = (traceId, params = {}) => get(V62 + '/trace/tree', { traceId, ...params })
export const traceSpanDetail = (id) => get(V62 + '/trace/span/detail', { id })

// ---------------- F-03 慢 SQL ----------------
export const slowSqlThreshold = (params) => get(V62 + '/slow-sql/threshold', params)
export const slowSqlThresholdSave = (data) => post(V62 + '/slow-sql/threshold/save', { requestId: rid('v62-threshold'), ...data })
export const slowSqlRecord = (data) => post(V62 + '/slow-sql/record', { requestId: rid('v62-slow'), ...data })
export const slowSqlPage = (data) => post(V62 + '/slow-sql/page', data)
export const slowSqlTop = (data) => post(V62 + '/slow-sql/top', data)

// ---------------- F-04 死信台账与幂等重放 ----------------
export const dlqPage = (data) => post(V62 + '/dlq/page', data)
export const dlqReplay = (data) => post(V62 + '/dlq/replay', { requestId: rid('v62-replay'), ...data })
export const dlqReplayPage = (data) => post(V62 + '/dlq/replay/page', data)
export const dlqReplayDetail = (id) => get(V62 + '/dlq/replay/detail', { id })

// ---------------- F-05 告警静默 ----------------
export const silenceCreate = (data) => post(V62 + '/silence/create', { requestId: rid('v62-silence'), ...data })
export const silenceRevoke = (data) => post(V62 + '/silence/revoke', { requestId: rid('v62-revoke'), ...data })
export const silencePage = (data) => post(V62 + '/silence/page', data)
export const silenceEffective = (data) => post(V62 + '/silence/effective', data)

// ---------------- F-06 告警状态机 ----------------
export const alertPage = (data) => post(V62 + '/alert/page', data)
export const alertDetail = (id) => get(V62 + '/alert/detail', { id })
export const alertAction = (data) => post(V62 + '/alert/action', { requestId: rid('v62-alert'), ...data })

// ---------------- F-07 / F-08 / F-09 / F-10 ----------------
export const healthSnapshot = (data) => post(V62 + '/health/snapshot', data)
export const ticketCreate = (data) => post(V62 + '/ticket/create', { requestId: rid('v62-ticket'), ...data })
export const ticketPage = (data) => post(V62 + '/ticket/page', data)
export const ticketLog = (data) => post(V62 + '/ticket/log', { requestId: rid('v62-tlog'), ...data })
export const ticketLogPage = (data) => post(V62 + '/ticket/log/page', data)
export const dashboardOverview = (data) => post(V62 + '/dashboard/overview', data)
export const exportCsv = (data) => post(V62 + '/export/csv', data)
