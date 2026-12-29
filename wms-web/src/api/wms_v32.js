import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'
import { Message } from 'element-ui'

/**
 * WMS V3.2 现场节点与运营闭环接口。
 * 统一走网关 8100（dev 代理 /dev-api → 8100，路径前缀 /api/demo 被剥掉）。
 * 写操作全部携带 requestId 幂等键。
 */
const BASE = '/api/demo'
const post = (url, data = {}) => request({ url: BASE + url, method: 'post', data })
const put = (url, data = {}) => request({ url: BASE + url, method: 'put', data })
const del = (url) => request({ url: BASE + url, method: 'delete' })
const get = (url, params) => request({ url: BASE + url, method: 'get', params })

const rid = (a) => newRequestId(a)

// ===== F-01/F-02 月台与预约收货 =====
export const dockPage = (data = {}) => post('/wms_dock/page', { pageNum: 1, pageSize: 50, ...data })
export const dockCreate = (data) => post('/wms_dock', { ...data })
export const dockUpdate = (data) => put('/wms_dock', { ...data })
export const dockStatus = (id, status) => post(`/wms_dock/${id}/${status}`, {})
export const appointmentPage = (data = {}) => post('/wms_receipt_appointment/page', { pageNum: 1, pageSize: 50, ...data })
export const appointmentCreate = (data) => post('/wms_receipt_appointment', { requestId: rid('appt'), ...data })
export const appointmentAction = (id, action, data = {}) => post(`/wms_receipt_appointment/${id}/${action}`, data)

// ===== F-03/F-04 打包称重与集货装车 =====
export const orderPools = (data = {}) => post('/wms_outbound_order/pools', data)
export const orderPriority = (id, priority) => post(`/wms_outbound_order/${id}/priority`, { priority })
export const packagePage = (data = {}) => post('/wms_package/page', { pageNum: 1, pageSize: 50, ...data })
export const packageCreate = (data) => post('/wms_package', { requestId: rid('pkg'), ...data })
export const packageWeight = (id, actualWeight) => post(`/wms_package/${id}/weight`, { actualWeight })
export const packageLabel = (id, data = {}) => post(`/wms_package/${id}/label`, data)
export const loadPage = (data = {}) => post('/wms_load_order/page', { pageNum: 1, pageSize: 50, ...data })
export const loadCreate = (data) => post('/wms_load_order', { requestId: rid('load'), ...data })
export const loadItems = (id) => get(`/wms_load_order/${id}/items`)
export const loadAddItems = (id, items) => post(`/wms_load_order/${id}/items`, { items })
export const loadSeal = (id, sealNo) => post(`/wms_load_order/${id}/seal`, { sealNo })
export const loadShip = (id, data = {}) => post(`/wms_load_order/${id}/ship`, { requestId: rid('loadship'), ...data })

// ===== F-06/F-10 任务看板调度与 PDA 盲盘 =====
export const pdaTaskBoard = (data = {}) => post('/pda/tasks/board', data)
export const pdaTaskReassign = (poolId, assignee) => post('/pda/tasks/reassign', { poolId, assignee })
export const pdaTaskReclaim = (data = {}) => post('/pda/tasks/reclaim', data)
export const pdaTaskPerformance = (data = {}) => post('/pda/tasks/performance', data)
export const pdaStocktakeScan = (data) => post('/pda/stocktake/scan', { requestId: rid('stscan'), ...data })
export const pdaDashboardTasks = (params) => get('/pda/dashboard/tasks', params)
export const pdaDashboardAlert = (params) => get('/pda/dashboard/exception-alert', params)

// ===== F-07/F-08 异常单与库存调整单 =====
export const exceptionPage = (data = {}) => post('/wms_exception_order/page', { pageNum: 1, pageSize: 20, ...data })
export const exceptionCreate = (data) => post('/wms_exception_order', { requestId: rid('ex'), ...data })
export const exceptionAction = (id, action, data = {}) => post(`/wms_exception_order/${id}/${action}`, data)
export const adjustPage = (data = {}) => post('/wms_inventory_adjust/page', { pageNum: 1, pageSize: 20, ...data })
export const adjustCreate = (data) => post('/wms_inventory_adjust', { requestId: rid('adj'), ...data })
export const adjustAction = (id, action, data = {}) => post(`/wms_inventory_adjust/${id}/${action}`, data)

// ===== F-09 预警中心与站内通知 =====
export const alertRulePage = (data = {}) => post('/wms_alert_rule/page', { pageNum: 1, pageSize: 50, ...data })
export const alertRuleCreate = (data) => post('/wms_alert_rule', data)
export const alertRuleUpdate = (data) => put('/wms_alert_rule', data)
export const alertRuleDelete = (id) => del(`/wms_alert_rule/${id}`)
export const alertScan = () => post('/wms_alert/scan', {})
export const alertEventPage = (data = {}) => post('/wms_alert_event/page', { pageNum: 1, pageSize: 50, ...data })
export const alertEventAction = (id, action) => post(`/wms_alert_event/${id}/${action}`, {})
export const notifyPage = (data = {}) => post('/notify/page', { pageNum: 1, pageSize: 20, ...data })
export const notifyUnread = (params) => get('/notify/unread-count', params)
export const notifyRead = (id) => post(`/notify/${id}/read`, {})
export const notifyReadAll = () => post('/notify/read-all', {})

// ===== F-10 盘点计划 =====
export const stocktakePlanPage = (data = {}) => post('/wms_stocktake_plan/page', { pageNum: 1, pageSize: 50, ...data })
export const stocktakePlanCreate = (data) => post('/wms_stocktake_plan', data)
export const stocktakePlanUpdate = (data) => put('/wms_stocktake_plan', data)
export const stocktakePlanDelete = (id) => del(`/wms_stocktake_plan/${id}`)
export const stocktakePlanGenerate = (id) => post(`/wms_stocktake_plan/${id}/generate`, { requestId: rid('stplan') })
export const stocktakePlanReport = (id) => get(`/wms_stocktake_plan/${id}/report`)

// ===== F-11 报表与统一 CSV 导出 =====
export const reportLocationUtilization = (params) => get('/wms_inventory/reports/location-utilization', params)
export const reportShortage = (params) => get('/wms_inventory/reports/shortage', params)
export const reportException = (params) => get('/wms_inventory/reports/exception', params)
export const reportStocktake = (params) => get('/wms_inventory/reports/stocktake', params)
export const reportPerformance = (params) => get('/pda/reports/performance', params)
export const reportPickEfficiency = (params) => get('/pda/reports/pick-efficiency', params)
export const reportFulfillment = (params) => get('/wms_outbound_order/reports/fulfillment', params)

/**
 * 统一 CSV 下载：与页面同端点同参数（/export 后缀），读 X-Export-* 响应头提示超限。
 * 返回 { total, truncated } 供页面提示。
 */
export async function downloadCsv(path, params, fallbackName) {
  const res = await request({ url: BASE + path, method: 'get', params, responseType: 'blob' })
  const headers = res.headers || {}
  const blob = res.data
  if (blob && blob.type && blob.type.indexOf('json') >= 0) {
    const text = await blob.text()
    let msg = '导出失败'
    try { msg = JSON.parse(text).msg || msg } catch (e) { /* ignore */ }
    Message({ message: msg, type: 'error' })
    throw new Error(msg)
  }
  const total = Number(headers['x-export-total'] || 0)
  const truncated = String(headers['x-export-truncated']) === 'true'
  const url = window.URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = fallbackName + '.csv'
  document.body.appendChild(a)
  a.click()
  a.remove()
  window.URL.revokeObjectURL(url)
  if (truncated) {
    Message({ message: `数据共 ${total} 行，超过 10000 行上限，已导出前 10000 行，请缩小筛选范围`, type: 'warning', duration: 6000 })
  } else {
    Message({ message: `已导出 ${total} 行 CSV（UTF-8 BOM）`, type: 'success' })
  }
  return { total, truncated }
}

// ===== F-12 四类看板 =====
export const dashboardInventory = (params) => get('/wms_dashboard/inventory', params)
export const dashboardProgress = (params) => get('/wms_dashboard/progress', params)
export const dashboardInbound = (params) => get('/wms_dashboard/inbound', params)
export const dashboardOutbound = (params) => get('/wms_dashboard/outbound', params)
export const dashboardExceptionAlert = (params) => get('/wms_dashboard/exception-alert', params)
