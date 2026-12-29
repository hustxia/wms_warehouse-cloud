import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'
import { Message } from 'element-ui'

/**
 * WMS V3.3 集成与初始化接口：开放应用/回传任务、打印机/打印任务、主数据导入、库区利用率。
 * 统一走网关 8100（dev 代理 /dev-api → 8100，路径前缀 /api/demo 被剥掉）。
 */
const BASE = '/api/demo'
const post = (url, data = {}) => request({ url: BASE + url, method: 'post', data })
const put = (url, data = {}) => request({ url: BASE + url, method: 'put', data })
const del = (url) => request({ url: BASE + url, method: 'delete' })
const get = (url, params) => request({ url: BASE + url, method: 'get', params })
const rid = (a) => newRequestId(a)

// ===== F-01/F-02 开放应用凭证与回传任务 =====
export const openAppPage = (data = {}) => post('/wms_open_app/page', { pageNum: 1, pageSize: 20, ...data })
export const openAppOptions = () => get('/wms_open_app/options')
export const openAppDetail = (id) => get(`/wms_open_app/${id}`)
export const openAppCreate = (data) => post('/wms_open_app', data)
export const openAppUpdate = (data) => put('/wms_open_app', data)
export const openAppDelete = (id) => del(`/wms_open_app/${id}`)
export const openAppResetSecret = (id) => post(`/wms_open_app/${id}/reset-secret`, {})
export const callbackPage = (data = {}) => post('/wms_open_app/callback/page', { pageNum: 1, pageSize: 20, ...data })
export const callbackRetry = (id) => post(`/wms_open_app/callback/retry/${id}`, {})
export const openMapPage = (data = {}) => post('/wms_open_app/map/page', { pageNum: 1, pageSize: 20, ...data })

// ===== F-03 打印机档案与打印任务 =====
export const printerPage = (data = {}) => post('/wms_printer/page', { pageNum: 1, pageSize: 20, ...data })
export const printerOptions = (warehouseId) => get('/wms_printer/options', { warehouseId })
export const printerDetail = (id) => get(`/wms_printer/${id}`)
export const printerCreate = (data) => post('/wms_printer', data)
export const printerUpdate = (data) => put('/wms_printer', data)
export const printerDelete = (id) => del(`/wms_printer/${id}`)
export const printerDefault = (id) => post(`/wms_printer/${id}/default`, {})
export const printJobRender = (data) => post('/wms_print_job/render', { requestId: rid('print'), ...data })
export const printJobPage = (data = {}) => post('/wms_print_job/page', { pageNum: 1, pageSize: 20, ...data })
export const printJobDetail = (id) => get(`/wms_print_job/${id}`)
export const printJobPrinted = (id) => post(`/wms_print_job/${id}/printed`, {})
export const printJobFailed = (id, reason) => post(`/wms_print_job/${id}/failed`, { reason })

// ===== F-04 主数据 Excel 导入 =====
export const importTemplateUrl = (masterType) => BASE + `/wms_master_import/template?masterType=${encodeURIComponent(masterType)}`
export async function downloadTemplate (masterType) {
  const res = await request({ url: BASE + '/wms_master_import/template', method: 'get', params: { masterType }, responseType: 'blob' })
  const url = window.URL.createObjectURL(res.data)
  const a = document.createElement('a')
  a.href = url
  a.download = `主数据导入模板-${masterType}.xlsx`
  document.body.appendChild(a)
  a.click()
  a.remove()
  window.URL.revokeObjectURL(url)
}
export const importPreview = (masterType, file) => upload('/wms_master_import/preview', masterType, file)
export const importCommit = (masterType, file) => upload('/wms_master_import/commit', masterType, file)
export const importPage = (data = {}) => post('/wms_master_import/page', { pageNum: 1, pageSize: 20, ...data })
export const importDetail = (batchNo) => get(`/wms_master_import/${encodeURIComponent(batchNo)}`)

function upload (path, masterType, file) {
  const fd = new FormData()
  fd.append('masterType', masterType)
  fd.append('file', file)
  return request({ url: BASE + path, method: 'post', data: fd, headers: { 'Content-Type': 'multipart/form-data' } })
}

/** 打印任务 CSV 导出（UTF-8 BOM，与查询同条件） */
export async function exportPrintJobs (params, fallbackName = '打印任务') {
  const res = await request({ url: BASE + '/wms_print_job/export', method: 'get', params, responseType: 'blob' })
  const blob = res.data
  const headers = res.headers || {}
  if (blob && blob.type && blob.type.indexOf('json') >= 0) {
    const msg = JSON.parse(await blob.text()).msg || '导出失败'
    Message({ message: msg, type: 'error' })
    throw new Error(msg)
  }
  const url = window.URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = fallbackName + '.csv'
  document.body.appendChild(a)
  a.click()
  a.remove()
  window.URL.revokeObjectURL(url)
  Message({ message: `已导出 ${headers['x-export-total'] || 0} 行 CSV（UTF-8 BOM）`, type: 'success' })
}

// ===== F-05 库区维度利用率 =====
export const reportLocationUtilizationZone = (params) => get('/wms_inventory/reports/location-utilization/zone', params)
