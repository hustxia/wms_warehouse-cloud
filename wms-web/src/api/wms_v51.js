import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/** WMS V5.1 退货与逆向物流闭环接口。 */
const BASE = '/api/demo'
const post = (url, data = {}) => request({ url: BASE + url, method: 'post', data })
const get = (url, params) => request({ url: BASE + url, method: 'get', params })
const rid = (a) => newRequestId(a)

export const v51Meta = () => get('/wms_inventory/v51/meta')

// F-02 / F-03 退货预约
export const returnRequestCreate = (data) => post('/wms_inventory/v51/request/create', { requestId: rid('v51-rma'), ...data })
export const returnRequestApprove = (data) => post('/wms_inventory/v51/request/approve', { requestId: rid('v51-approve'), ...data })
export const returnRequestReject = (data) => post('/wms_inventory/v51/request/reject', { requestId: rid('v51-reject'), ...data })
export const returnRequestCancel = (data) => post('/wms_inventory/v51/request/cancel', { requestId: rid('v51-cancel'), ...data })
export const returnRequestPage = (data = {}) => post('/wms_inventory/v51/request/page', { pageNum: 1, pageSize: 20, ...data })
export const returnRequestDetail = (id) => get(`/wms_inventory/v51/request/${id}`)

// F-04 / F-05 / F-06 退货收货、质检与上架
export const returnReceiptCreate = (data) => post('/wms_inventory/v51/receipt/create', { requestId: rid('v51-receipt'), ...data })
export const returnReceiptQc = (data) => post('/wms_inventory/v51/receipt/qc', { requestId: rid('v51-qc'), ...data })
export const returnReceiptPutaway = (data) => post('/wms_inventory/v51/receipt/putaway', { requestId: rid('v51-putaway'), ...data })
export const returnReceiptPage = (data = {}) => post('/wms_inventory/v51/receipt/page', { pageNum: 1, pageSize: 20, ...data })
export const returnReceiptDetail = (id) => get(`/wms_inventory/v51/receipt/${id}`)

// F-07 / F-08 / F-09 处置、追溯与原因码报表
export const returnDisposalCreate = (data) => post('/wms_inventory/v51/disposal/create', { requestId: rid('v51-disposal'), ...data })
export const returnDisposalPage = (data = {}) => post('/wms_inventory/v51/disposal/page', { pageNum: 1, pageSize: 20, ...data })
export const returnTrace = (params = {}) => get('/wms_inventory/v51/trace', params)
export const returnReasonReport = (data = {}) => post('/wms_inventory/v51/report/reason', data)

/** 状态与枚举（与后端 V51ReturnService 穷举一致） */
export const RMA_STATUS = {
  CREATED: { label: '待审核', type: 'warning' },
  APPROVED: { label: '已审核', type: 'success' },
  REJECTED: { label: '已拒绝', type: 'danger' },
  RECEIVED: { label: '已收货', type: 'primary' },
  CANCELLED: { label: '已取消', type: 'info' }
}
export const RETURN_TYPES = [
  { value: 'CUSTOMER_RETURN', label: '客户退货' },
  { value: 'SUPPLIER_RETURN', label: '退供应商' },
  { value: 'EXCHANGE', label: '换货' }
]
export const RECEIPT_STATUS = {
  RECEIVED: { label: '已收货', type: 'warning' },
  QC_DONE: { label: '质检完成', type: 'primary' },
  PUTAWAY: { label: '已上架', type: 'success' },
  SCRAPPED: { label: '已报废', type: 'danger' },
  EXCHANGED: { label: '已换货', type: 'info' }
}
export const QC_RESULTS = [
  { value: 'GOOD', label: '良品 GOOD', type: 'success' },
  { value: 'DAMAGED', label: '不良品 DAMAGED', type: 'warning' },
  { value: 'SCRAP', label: '待报废 SCRAP', type: 'danger' }
]
export const QC_STATUS = {
  PENDING: { label: '待检', type: 'info' },
  GOOD: { label: '良品', type: 'success' },
  DAMAGED: { label: '不良品', type: 'warning' },
  SCRAP: { label: '待报废', type: 'danger' }
}
export const DISPOSAL_TYPES = [
  { value: 'SCRAP', label: '报废 SCRAP' },
  { value: 'EXCHANGE', label: '换货出库 EXCHANGE' }
]
export const DISPOSAL_TYPE_TAG = {
  SCRAP: { label: '报废', type: 'danger' },
  EXCHANGE: { label: '换货出库', type: 'primary' }
}
