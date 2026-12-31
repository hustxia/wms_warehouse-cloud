import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/** WMS V5.2 质检深化与主数据基座接口（API + 枚举唯一来源）。 */
const BASE = '/api/demo'
const post = (url, data = {}) => request({ url: BASE + url, method: 'post', data })
const get = (url, params) => request({ url: BASE + url, method: 'get', params })
const rid = (a) => newRequestId(a)

// ---------------- 枚举唯一真源 ----------------
export const QC_STATUS = {
  CREATED: { label: '待抽样', type: 'warning' },
  SAMPLING: { label: '检验中', type: 'primary' },
  JUDGED: { label: '已判定', type: 'success' },
  CLOSED: { label: '已关闭', type: 'info' }
}
export const QC_JUDGEMENT = {
  PASS: { label: '合格', type: 'success' },
  FAIL: { label: '不合格', type: 'danger' },
  CONCESSION: { label: '让步接收', type: 'warning' }
}
export const QC_SOURCE_TYPES = [
  { value: 'INCOMING', label: '来料质检' },
  { value: 'OUTGOING', label: '出库质检' },
  { value: 'RETURN', label: '退货质检' },
  { value: 'MANUAL', label: '手工送检' }
]
export const QC_LOCK_STATES = {
  NONE: { label: '未冻结', type: 'info' },
  LOCKED: { label: '已冻结', type: 'warning' },
  RELEASED: { label: '已释放', type: 'success' }
}
export const CONCESSION_STATUS = {
  0: { label: '草稿', type: 'info' },
  1: { label: '待审批', type: 'warning' },
  2: { label: '已通过', type: 'success' },
  3: { label: '已拒绝', type: 'danger' }
}
export const TEMP_ZONES = [
  { value: 'NORMAL', label: '常温 NORMAL' },
  { value: 'CHILL', label: '冷藏 CHILL' },
  { value: 'FROZEN', label: '冷冻 FROZEN' },
  { value: 'HAZMAT', label: '危化隔离 HAZMAT' }
]
export const SERVICE_LEVELS = [
  { value: 'STANDARD', label: '标准 STANDARD' },
  { value: 'EXPRESS', label: '加急 EXPRESS' },
  { value: 'SAME_DAY', label: '当日达 SAME_DAY' }
]
export const EXEMPTION_TYPES = [
  { value: 'SKU', label: '按 SKU 免检' },
  { value: 'SUPPLIER', label: '按供应商免检' }
]
export const labelOf = (dict, key) => (dict[key] && dict[key].label) || key || '—'
export const typeOf = (dict, key) => (dict[key] && dict[key].type) || 'info'
export const optionLabel = (list, value) => {
  const hit = (list || []).find(x => x.value === value)
  return hit ? hit.label : value
}

// ---------------- 质检族 /wms_inventory/v52 ----------------
export const v52Meta = () => get('/wms_inventory/v52/meta')

export const qcCreate = (data) => post('/wms_inventory/v52/qc/create', { requestId: rid('v52-qc'), ...data })
export const qcSample = (data) => post('/wms_inventory/v52/qc/sample', { requestId: rid('v52-sample'), ...data })
export const qcJudge = (data) => post('/wms_inventory/v52/qc/judge', { requestId: rid('v52-judge'), ...data })
export const qcClose = (data) => post('/wms_inventory/v52/qc/close', data)
export const qcOutboundRelease = (data) => post('/wms_inventory/v52/qc/outbound-release', data)
export const qcConcessionApply = (data) => post('/wms_inventory/v52/qc/concession/apply', { requestId: rid('v52-con'), ...data })
export const qcConcessionApprove = (data) => post('/wms_inventory/v52/qc/concession/approve', data)
export const qcPage = (data = {}) => post('/wms_inventory/v52/qc/page', { pageNum: 1, pageSize: 20, ...data })
export const qcDetail = (id) => get(`/wms_inventory/v52/qc/${id}`)
export const qcReport = (qcNo) => get('/wms_inventory/v52/qc/report', { qcNo })
export const qcTrace = (params = {}) => get('/wms_inventory/v52/qc/trace', params)

export const samplingRulePage = (data = {}) => post('/wms_inventory/v52/sampling-rule/page', { pageNum: 1, pageSize: 50, ...data })
export const samplingRuleSave = (data) => post('/wms_inventory/v52/sampling-rule/save', data)
export const samplingRuleDelete = (id) => post('/wms_inventory/v52/sampling-rule/delete', { id })

export const inspectItemPage = (data = {}) => post('/wms_inventory/v52/inspect-item/page', { pageNum: 1, pageSize: 50, ...data })
export const inspectItemSave = (data) => post('/wms_inventory/v52/inspect-item/save', data)
export const inspectItemDelete = (id) => post('/wms_inventory/v52/inspect-item/delete', { id })

export const exemptionPage = (data = {}) => post('/wms_inventory/v52/exemption/page', { pageNum: 1, pageSize: 50, ...data })
export const exemptionSave = (data) => post('/wms_inventory/v52/exemption/save', data)
export const exemptionDelete = (id) => post('/wms_inventory/v52/exemption/delete', { id })

// ---------------- 主数据族 /wms_master/v52 ----------------
export const v52MasterMeta = () => get('/wms_master/v52/meta')
export const masterPage = (res, data = {}) => post(`/wms_master/v52/${res}/page`, { pageNum: 1, pageSize: 20, ...data })
export const masterSave = (res, data) => post(`/wms_master/v52/${res}/save`, data)
export const masterDelete = (res, id) => post(`/wms_master/v52/${res}/delete`, { id })
export const locationPage = (data = {}) => post('/wms_master/v52/location/page', { pageNum: 1, pageSize: 50, ...data })
export const locationSave = (data) => post('/wms_master/v52/location/save', data)
export const tempCheck = (data) => post('/wms_master/v52/temp-check', data)
