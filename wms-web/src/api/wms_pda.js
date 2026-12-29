import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/**
 * WMS V3.1 PDA 在线作业接口。
 * 全部经网关 8100 转发到 wms-pda，写操作统一携带 requestId 幂等键。
 */
const BASE = '/api/demo/pda'
const post = (url, data) => request({ url: BASE + url, method: 'post', data })
const put = (url, data) => request({ url: BASE + url, method: 'put', data })
const del = (url) => request({ url: BASE + url, method: 'delete' })

export const pdaScanVerify = (data) => post('/scan/verify', data)
export const pdaReceive = (data) => post('/receive', { requestId: newRequestId('pda-receive'), ...data })
export const pdaPutaway = (data) => post('/putaway', { requestId: newRequestId('pda-putaway'), ...data })
export const pdaPick = (data) => post('/pick', { requestId: newRequestId('pda-pick'), ...data })
export const pdaCheck = (data) => post('/check', { requestId: newRequestId('pda-check'), ...data })
export const pdaShip = (data) => post('/ship', { requestId: newRequestId('pda-ship'), ...data })

export const pdaTaskPool = (data = {}) => post('/tasks/pool', { pageNum: 1, pageSize: 50, ...data })
export const pdaTaskSync = () => post('/tasks/sync', {})
export const pdaTaskAssign = (data) => post('/tasks/assign', { requestId: newRequestId('pda-assign'), ...data })
export const pdaTaskClaim = (data) => post('/tasks/claim', { requestId: newRequestId('pda-claim'), ...data })
export const pdaTaskRelease = (data) => post('/tasks/release', { requestId: newRequestId('pda-release'), ...data })
export const pdaTaskProgress = (warehouseId) => post('/tasks/progress', { warehouseId })

export const pdaBarcodeRulesPage = (data = {}) => post('/barcode/rules/page', { pageNum: 1, pageSize: 50, ...data })
export const pdaBarcodeGenerate = (ruleCode) => post('/barcode/generate', { ruleCode })
export const pdaBarcodeParse = (barcode) => post('/barcode/parse', { barcode })
export const pdaLabelTemplatesPage = (data = {}) => post('/label/templates/page', { pageNum: 1, pageSize: 50, ...data })
export const pdaLabelRender = (data) => post('/label/render', data)
export const pdaLabelSave = (data) => (data.id ? put('/label/templates', data) : post('/label/templates', data))
export const pdaLabelDelete = (id) => del(`/label/templates/${id}`)
