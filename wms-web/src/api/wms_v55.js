import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/** WMS V5.5 对外集成与通知通道接口（API + 枚举唯一真源）。 */
const BASE = '/api/demo'
// request.js 响应拦截器返回 Result{code,msg,data}；先解包 Promise 再取 data，
// 严禁对 Promise 直接 .data（否则整页表格静默为空，见 V5.4 实测坑）。
const unwrap = (p) => Promise.resolve(p).then((r) => (r && r.data) || r)
const post = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'post', data }))
const get = (url, params) => unwrap(request({ url: BASE + url, method: 'get', params }))
const rid = (a) => newRequestId(a)
const V55 = '/wms_inventory/v55'

// ---------------- 枚举唯一真源（中文穷举） ----------------
export const DOC_TYPE = {
  ERP_PURCHASE_IN: { label: 'ERP采购入库', type: 'primary' },
  ERP_MASTER: { label: 'ERP主数据同步', type: 'info' },
  OMS_ORDER: { label: 'OMS订单下发', type: 'primary' },
  TMS_SHIPMENT: { label: 'TMS发运交接', type: 'warning' },
  SRM_APPOINT: { label: 'SRM到货预约', type: 'info' },
  SRM_ASN: { label: 'SRM ASN通知', type: 'info' },
  ECOM_ORDER: { label: '电商平台订单', type: 'primary' },
  STORE_REPLENISH: { label: '门店补货单', type: 'success' },
  STORE_TRANSFER: { label: '门店调拨单', type: 'warning' },
  SOAP_LEGACY_IN: { label: '老ERP SOAP', type: 'info' },
  RETURN_OUT_SUP: { label: '退货出库·退供', type: 'danger' },
  RETURN_OUT_CUST: { label: '退货出库·退客户', type: 'danger' }
}
export const DOC_STATUS = {
  RECEIVED: { label: '已接收', type: 'info' },
  ACCEPTED: { label: '已受理', type: 'primary' },
  DONE: { label: '已完成', type: 'success' },
  REJECTED: { label: '已拒绝', type: 'danger' },
  CANCELLED: { label: '已取消', type: 'info' }
}
export const CALLBACK_STATUS = {
  PENDING: { label: '待回传', type: 'warning' },
  SUCCESS: { label: '回传成功', type: 'success' },
  FAILED: { label: '回传失败', type: 'danger' }
}
export const CHANNEL = {
  IN_SITE: { label: '站内信', type: 'info' },
  EMAIL: { label: '邮件', type: 'primary' },
  SMS: { label: '短信', type: 'warning' }
}
export const NOTIFY_STATUS = {
  SENT: { label: '已发送', type: 'primary' },
  DELIVERED: { label: '已送达', type: 'success' },
  FAILED: { label: '发送失败', type: 'danger' }
}
export const TRACE_STATUS = {
  CREATED: { label: '发运单创建', type: 'info' },
  PICKED_UP: { label: '已揽收', type: 'primary' },
  IN_TRANSIT: { label: '运输中', type: 'warning' },
  DELIVERED: { label: '已签收', type: 'success' },
  EXCEPTION: { label: '运输异常', type: 'danger' }
}
export const RETURN_TYPE = {
  SUPPLIER: { label: '退供应商', type: 'warning' },
  CUSTOMER: { label: '退回客户', type: 'primary' }
}
export const RETURN_STATUS = {
  CREATED: { label: '已草拟', type: 'info' },
  APPROVED: { label: '已审批', type: 'warning' },
  DONE: { label: '已出库', type: 'success' },
  CANCELLED: { label: '已取消', type: 'info' }
}
export const PARTNER_TYPE = {
  ERP: { label: 'ERP', type: 'primary' },
  OMS: { label: 'OMS', type: 'primary' },
  TMS: { label: 'TMS', type: 'warning' },
  SRM: { label: 'SRM', type: 'info' },
  ECOM: { label: '电商平台', type: 'success' },
  STORE: { label: '门店系统', type: 'info' },
  SOAP: { label: '老ERP SOAP', type: 'info' },
  NOTIFY: { label: '通知通道', type: 'warning' },
  RETURN: { label: '退货出库', type: 'danger' }
}
export const MASTER_TYPE = {
  SKU: { label: 'SKU 商品' },
  SUPPLIER: { label: '供应商档案' },
  CUSTOMER: { label: '客户档案' },
  CARRIER: { label: '承运商档案' }
}
export const labelOf = (dict, key) => (dict[key] && dict[key].label) || key || '—'
export const typeOf = (dict, key) => (dict[key] && dict[key].type) || 'info'
export const optionOf = (dict) => Object.keys(dict).map((k) => ({ value: k, label: dict[k].label }))

// ---------------- 公共与统一分发 ----------------
export const v55Meta = () => get(V55 + '/meta')
export const adapterPush = (data) => post(V55 + '/adapter/push', { requestId: rid('v55-push'), ...data })
export const v55DocPage = (data) => post(V55 + '/doc/page', data)
export const v55DocDetail = (docNo) => get(V55 + '/doc/detail', { docNo })
export const v55PartnerPage = (data) => post(V55 + '/partner/page', data)
export const callbackPull = (data) => post(V55 + '/callback/pull', data)
export const callbackAck = (data) => post(V55 + '/callback/ack', data)
export const callbackReplay = (data) => post(V55 + '/callback/replay', data)
export const callbackPage = (data) => post(V55 + '/callback/page', data)

// ---------------- M15-1 ERP / M15-2 OMS / M15-3 TMS ----------------
export const erpPurchaseIn = (data) => post(V55 + '/erp/purchase-in', { requestId: rid('v55-erp-in'), ...data })
export const erpPurchaseInReceive = (data) => post(V55 + '/erp/purchase-in/receive', { requestId: rid('v55-erp-recv'), ...data })
export const erpMasterSync = (data) => post(V55 + '/erp/master/sync', { requestId: rid('v55-erp-mst'), ...data })
export const omsOrder = (data) => post(V55 + '/oms/order', { requestId: rid('v55-oms-order'), ...data })
export const omsStatus = (data) => post(V55 + '/oms/status', { requestId: rid('v55-oms-status'), ...data })
export const tmsShipment = (data) => post(V55 + '/tms/shipment', { requestId: rid('v55-tms-ship'), ...data })
export const tmsWaybill = (data) => post(V55 + '/tms/waybill', { requestId: rid('v55-tms-wb'), ...data })
export const tmsTrace = (data) => post(V55 + '/tms/trace', { requestId: rid('v55-tms-trace'), ...data })
export const tmsTracePage = (data) => post(V55 + '/tms/trace/page', data)

// ---------------- M15-5 SRM / M15-6 电商 / M15-7 门店 / M15-12 SOAP ----------------
export const srmAppointment = (data) => post(V55 + '/srm/appointment', { requestId: rid('v55-srm-ap'), ...data })
export const srmAsn = (data) => post(V55 + '/srm/asn', { requestId: rid('v55-srm-asn'), ...data })
export const ecomOrder = (data) => post(V55 + '/ecom/order', { requestId: rid('v55-ecom-order'), ...data })
export const ecomShipping = (data) => post(V55 + '/ecom/shipping', { requestId: rid('v55-ecom-ship'), ...data })
export const storeReplenish = (data) => post(V55 + '/store/replenish', { requestId: rid('v55-store-rp'), ...data })
export const storeTransfer = (data) => post(V55 + '/store/transfer', { requestId: rid('v55-store-tf'), ...data })
export const storeTransferExecute = (data) => post(V55 + '/store/transfer/execute', { requestId: rid('v55-store-exec'), ...data })
export const soapInvoke = (data) => post(V55 + '/soap/invoke', { requestId: rid('v55-soap'), ...data })
export const soapLogPage = (data) => post(V55 + '/soap/log/page', data)

// ---------------- M17-13 / M2-10 通知通道 ----------------
export const notifySend = (data) => post(V55 + '/notify/send', { requestId: rid('v55-notify'), ...data })
export const notifyDeliveryPage = (data) => post(V55 + '/notify/delivery/page', data)
export const notifyRetry = (data) => post(V55 + '/notify/retry', { requestId: rid('v55-notify-retry'), ...data })
export const notifyTemplatePage = (data) => post(V55 + '/notify/template/page', data)
export const notifyTemplateSave = (data) => post(V55 + '/notify/template/save', { requestId: rid('v55-tpl-save'), ...data })
export const notifyChannelPush = (data) => post(V55 + '/notify/channel/push', { requestId: rid('v55-ch-push'), ...data })

// ---------------- M4-4 退货出库 ----------------
export const returnOutCreate = (data) => post(V55 + '/returnout/create', { requestId: rid('v55-ro-create'), ...data })
export const returnOutApprove = (data) => post(V55 + '/returnout/approve', { requestId: rid('v55-ro-appr'), ...data })
export const returnOutExecute = (data) => post(V55 + '/returnout/execute', { requestId: rid('v55-ro-exec'), ...data })
export const returnOutCancel = (data) => post(V55 + '/returnout/cancel', { requestId: rid('v55-ro-cancel'), ...data })
export const returnOutPage = (data) => post(V55 + '/returnout/page', data)
export const returnOutDetail = (returnNo) => get(V55 + '/returnout/detail', { returnNo })
