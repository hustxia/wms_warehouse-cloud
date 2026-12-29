import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/** WMS V4.0 规模化与协同智能接口（多货主 / 补偿 / 追溯 / 计费 / 建议 / 质检 / 审计）。 */
const BASE = '/api/demo'
const post = (url, data = {}) => request({ url: BASE + url, method: 'post', data })
const get = (url, params) => request({ url: BASE + url, method: 'get', params })
const rid = (a) => newRequestId(a)

// F-01 / F-08 / F-10
export const ownerScopePage = (data = {}) => post('/wms_inventory/v4/owner-scope/page', { pageNum: 1, pageSize: 20, ...data })
export const ownerDashboard = (params = {}) => get('/wms_inventory/v4/dashboard/owner', params)
export const auditPage = (data = {}) => post('/wms_inventory/v4/audit/page', { pageNum: 1, pageSize: 20, ...data })

// F-02 outbox 与死信
export const outboxEnqueue = (data) => post('/wms_inventory/v4/outbox/enqueue', data)
export const outboxPage = (data = {}) => post('/wms_inventory/v4/outbox/page', { pageNum: 1, pageSize: 20, ...data })
export const outboxCompensate = (data = {}) => post('/wms_inventory/v4/outbox/compensate', data)
export const deadLetterPage = (data = {}) => post('/wms_inventory/v4/dead-letter/page', { pageNum: 1, pageSize: 20, ...data })
export const deadLetterReplay = (id) => post(`/wms_inventory/v4/dead-letter/${id}/replay`, {})

// F-03 PDA 离线补传
export const offlineSync = (actions) => post('/pda/v4/offline/sync', { actions })

// F-04 追溯与 SN
export const traceForward = (data) => post('/wms_inventory/v4/trace/forward', data)
export const traceBackward = (data) => post('/wms_inventory/v4/trace/backward', data)
export const recallExportUrl = (ownerId, batchNo) =>
  BASE + `/wms_inventory/v4/trace/recall-export?ownerId=${encodeURIComponent(ownerId)}&batchNo=${encodeURIComponent(batchNo)}`
export const snRegister = (data) => post('/wms_inventory/v4/sn/register', data)
export const snPage = (data = {}) => post('/wms_inventory/v4/sn/page', { pageNum: 1, pageSize: 20, ...data })
export const snDetail = (snCode) => get(`/wms_inventory/v4/sn/${encodeURIComponent(snCode)}`)

// F-05 计费账单
export const billingGenerate = (data) => post('/wms_inventory/v4/billing/generate', { requestId: rid('v4-bill'), ...data })
export const billingPage = (data = {}) => post('/wms_inventory/v4/billing/page', { pageNum: 1, pageSize: 20, ...data })
export const billingConfirm = (id) => post(`/wms_inventory/v4/billing/${id}/confirm`, {})
export const billingVoid = (id) => post(`/wms_inventory/v4/billing/${id}/void`, {})
export const billingExportUrl = (id) => BASE + `/wms_inventory/v4/billing/${id}/export`

// F-06 建议与 F-09 质检
export const adviceGenerate = (data) => post('/wms_inventory/v4/advice/generate', data)
export const advicePage = (data = {}) => post('/wms_inventory/v4/advice/page', { pageNum: 1, pageSize: 20, ...data })
export const adviceConfirm = (id, data) => post(`/wms_inventory/v4/advice/${id}/confirm`, data)
export const qcHold = (data) => post('/wms_inventory/v4/qc/hold', data)
export const qcApprove = (id, data) => post(`/wms_inventory/v4/qc/approve/${id}`, data)
export const qcExpiryLock = (data = {}) => post('/wms_inventory/v4/qc/expiry-lock', data)
export const qcPage = (data = {}) => post('/wms_inventory/v4/qc/page', { pageNum: 1, pageSize: 20, ...data })
