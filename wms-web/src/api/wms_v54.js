import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/** WMS V5.4 增值服务与组合加工接口（API + 枚举唯一来源）。 */
const BASE = '/api/demo'
// request.js 的响应拦截器返回 Result{code,msg,data}；这里先 await 再取 data，
// 不能直接对 Promise 调 r.data（否则整页表格拿到的都是 Promise 对象，静默空表）。
const unwrap = (p) => Promise.resolve(p).then((r) => (r && r.data) || r)
const post = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'post', data }))
const get = (url, params) => unwrap(request({ url: BASE + url, method: 'get', params }))
const rid = (a) => newRequestId(a)

// ---------------- 枚举唯一真源 ----------------
export const VAS_TYPES = {
  LABEL: { label: '贴标', type: 'primary' },
  RELABEL: { label: '换标', type: 'primary' },
  PACK: { label: '包装', type: 'info' },
  WEIGH: { label: '称重', type: 'info' },
  PROCESS: { label: '简单加工', type: 'warning' },
  KIT: { label: '组套', type: 'success' },
  UNPACK: { label: '拆套', type: 'success' }
}
export const VAS_STATUS = {
  CREATED: { label: '已草拟', type: 'info' },
  IN_PROGRESS: { label: '进行中', type: 'warning' },
  DONE: { label: '已完工', type: 'success' },
  CANCELLED: { label: '已取消', type: 'info' }
}
export const CHARGE_BASIS = {
  PIECE: { label: '按件' },
  HOUR: { label: '按工时' },
  WEIGHT: { label: '首重+续重' }
}
export const TASK_MODES = {
  CROSS_DOCK: { label: '越库', type: 'warning' },
  FLOW_THROUGH: { label: '直通', type: 'primary' }
}
export const TASK_STATUS = {
  CREATED: { label: '待确认', type: 'warning' },
  DONE: { label: '已完成', type: 'success' },
  CANCELLED: { label: '已取消', type: 'info' }
}
export const CONSIGN_TXN = {
  CONSIGN_IN: { label: '寄售入库', type: 'success' },
  CONSIGN_OUT: { label: '寄售出库', type: 'warning' }
}
export const MES_ACTION = {
  ISSUE: { label: '生产领料', type: 'warning' },
  RETURN: { label: '生产退料', type: 'success' }
}
export const labelOf = (dict, key) => (dict[key] && dict[key].label) || key || '—'
export const typeOf = (dict, key) => (dict[key] && dict[key].type) || 'info'
export const optionOf = (dict) => Object.keys(dict).map((k) => ({ value: k, label: dict[k].label }))

// ---------------- 元数据 ----------------
export const v54Meta = () => get('/wms_inventory/v54/meta')

// ---------------- 增值工单与组套拆套 ----------------
const V54 = '/wms_inventory/v54'
export const vasCreate = (data) => post(V54 + '/vas/create', { requestId: rid('v54-vas-create'), ...data })
export const vasStart = (data) => post(V54 + '/vas/start', { requestId: rid('v54-vas-start'), ...data })
export const vasFinish = (data) => post(V54 + '/vas/finish', { requestId: rid('v54-vas-finish'), ...data })
export const vasCancel = (data) => post(V54 + '/vas/cancel', { requestId: rid('v54-vas-cancel'), ...data })
export const vasPage = (data) => post(V54 + '/vas/page', data)
export const vasDetail = (orderNo) => get(V54 + '/vas/detail', { orderNo })
export const vasChargePage = (data) => post(V54 + '/vas/charge/page', data)

// ---------------- 越库与直通 ----------------
export const crossdockCreate = (data) => post(V54 + '/crossdock/create', { requestId: rid('v54-cd-create'), ...data })
export const crossdockConfirm = (data) => post(V54 + '/crossdock/confirm', { requestId: rid('v54-cd-confirm'), ...data })
export const crossdockCancel = (data) => post(V54 + '/crossdock/cancel', { requestId: rid('v54-cd-cancel'), ...data })
export const crossdockPage = (data) => post(V54 + '/crossdock/page', data)

// ---------------- 寄售 / VMI ----------------
export const consignmentIn = (data) => post(V54 + '/consignment/in', { requestId: rid('v54-cs-in'), ...data })
export const consignmentOut = (data) => post(V54 + '/consignment/out', { requestId: rid('v54-cs-out'), ...data })
export const consignmentPage = (data) => post(V54 + '/consignment/page', data)
export const consignmentStock = (data) => post(V54 + '/consignment/stock', data)

// ---------------- 生产与 MES ----------------
export const produceReceipt = (data) => post(V54 + '/produce/receipt', { requestId: rid('v54-prod-in'), ...data })
export const produceIssue = (data) => post(V54 + '/produce/issue', { requestId: rid('v54-prod-out'), ...data })
export const producePage = (data) => post(V54 + '/produce/page', data)
export const mesMaterial = (data) => post(V54 + '/mes/material', { requestId: rid('v54-mes'), ...data })
export const mesLogPage = (data) => post(V54 + '/mes/log/page', data)
