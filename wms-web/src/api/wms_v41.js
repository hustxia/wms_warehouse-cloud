import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/** WMS V4.1 仓间调拨与单据级货主隔离接口。 */
const BASE = '/api/demo'
const post = (url, data = {}) => request({ url: BASE + url, method: 'post', data })
const get = (url, params) => request({ url: BASE + url, method: 'get', params })
const rid = (a) => newRequestId(a)

// F-01 调拨单与状态机
export const transferCreate = (data) => post('/wms_inventory/v41/transfer/create', { requestId: rid('v41-create'), ...data })
export const transferApprove = (data) => post('/wms_inventory/v41/transfer/approve', { requestId: rid('v41-approve'), ...data })
export const transferCancel = (data) => post('/wms_inventory/v41/transfer/cancel', { requestId: rid('v41-cancel'), ...data })

// F-02 / F-03 / F-04 出库、入库、短少、差异处理
export const transferOut = (data) => post('/wms_inventory/v41/transfer/out', { requestId: rid('v41-out'), ...data })
export const transferReceive = (data) => post('/wms_inventory/v41/transfer/receive', { requestId: rid('v41-receive'), ...data })
export const transferShortage = (data) => post('/wms_inventory/v41/transfer/shortage', { requestId: rid('v41-shortage'), ...data })
export const transferResolve = (data) => post('/wms_inventory/v41/transfer/resolve', { requestId: rid('v41-resolve'), ...data })

// F-05 查询
export const transferPage = (data = {}) => post('/wms_inventory/v41/transfer/page', { pageNum: 1, pageSize: 20, ...data })
export const transferDetail = (id) => get(`/wms_inventory/v41/transfer/${id}`)
export const transferMeta = () => get('/wms_inventory/v41/meta')
export const transitPage = (data = {}) => post('/wms_inventory/v41/transit/page', { pageNum: 1, pageSize: 20, ...data })
export const transitSummary = (params = {}) => get('/wms_inventory/v41/transit/summary', params)
export const diffPage = (data = {}) => post('/wms_inventory/v41/diff/page', { pageNum: 1, pageSize: 20, ...data })

/** 状态枚举（前后端穷举一致） */
export const TRANSFER_STATUS = {
  CREATED: { label: '待审核', type: 'info' },
  APPROVED: { label: '待出库', type: 'warning' },
  IN_TRANSIT: { label: '在途', type: 'primary' },
  RECEIVED: { label: '已入库', type: 'success' },
  DIFF_PENDING: { label: '差异待处理', type: 'danger' },
  CLOSED: { label: '已关闭', type: 'info' },
  CANCELLED: { label: '已取消', type: 'info' }
}
export const TRANSIT_STATUS = {
  IN_TRANSIT: { label: '在途', type: 'primary' },
  SETTLED: { label: '已结清', type: 'success' }
}
export const DIFF_STATUS = {
  PENDING: { label: '待处理', type: 'danger' },
  RESOLVED: { label: '已处理', type: 'success' }
}
/** 差异责任方枚举（与后端 V41TransferService.RESPONSIBLES 一致） */
export const RESPONSIBLES = [
  { value: 'CARRIER', label: '承运商' },
  { value: 'WAREHOUSE', label: '调入仓' },
  { value: 'OWNER', label: '货主' },
  { value: 'UNKNOWN', label: '待查' }
]
