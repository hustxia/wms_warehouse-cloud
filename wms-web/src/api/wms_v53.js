import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/** WMS V5.3 作业补缺与审批挂载接口（API + 枚举唯一来源）。 */
const BASE = '/api/demo'
const post = (url, data = {}) => request({ url: BASE + url, method: 'post', data })
const get = (url, params) => request({ url: BASE + url, method: 'get', params })
const rid = (a) => newRequestId(a)

// ---------------- 枚举唯一真源 ----------------
export const AUDIT_STATUS = {
  APPROVED: { label: '已通过', type: 'success' },
  PENDING: { label: '待审核', type: 'warning' },
  REJECTED: { label: '已拒绝', type: 'danger' }
}
export const APPLY_STATUS = {
  CREATED: { label: '已草拟', type: 'info' },
  SUBMITTED: { label: '待审批', type: 'warning' },
  APPROVED: { label: '已通过', type: 'success' },
  REJECTED: { label: '已拒绝', type: 'danger' },
  CANCELLED: { label: '已取消', type: 'info' }
}
export const TASK_STATUS = {
  CREATED: { label: '待执行', type: 'warning' },
  DONE: { label: '已完成', type: 'success' },
  CANCELLED: { label: '已取消', type: 'info' }
}
export const CLEAN_STATUS = {
  CREATED: { label: '待确认', type: 'warning' },
  CONFIRMED: { label: '已确认', type: 'success' },
  CANCELLED: { label: '已取消', type: 'info' }
}
export const MERGE_STATUS = {
  OPEN: { label: '待完成', type: 'warning' },
  DONE: { label: '已完成', type: 'success' },
  CANCELLED: { label: '已取消', type: 'info' }
}
export const CLEAN_TYPES = [
  { value: 'RELOCATE', label: '移库整理 RELOCATE' },
  { value: 'MERGE', label: '合并整理 MERGE' }
]
export const RELEASE_MODES = [
  { value: 'MANUAL', label: '人工触发 MANUAL' },
  { value: 'AUTO', label: '自动释放 AUTO' }
]
export const ESCALATE_ROLES = [
  { value: 'warehouse_manager', label: '仓储主管 warehouse_manager' },
  { value: 'admin', label: '管理员 admin' }
]

export const labelOf = (dict, key) => (dict[key] && dict[key].label) || key || '—'
export const typeOf = (dict, key) => (dict[key] && dict[key].type) || 'info'
export const optionLabel = (list, value) => {
  const hit = (list || []).find(x => String(x.value) === String(value))
  return hit ? hit.label : (value || '—')
}

// ---------------- 元数据 ----------------
export const v53Meta = () => get('/wms_inventory/v53/meta')

// ---------------- F-01 出库单审核 /wms_outbound_order/v53 ----------------
export const outboundAuditPage = (data = {}) => post('/wms_outbound_order/v53/page', { pageNum: 1, pageSize: 20, ...data })
export const outboundSubmitAudit = (data) => post('/wms_outbound_order/v53/submit-audit', { requestId: rid('v53-ob-submit'), ...data })
export const outboundAudit = (data) => post('/wms_outbound_order/v53/audit', { requestId: rid('v53-ob-audit'), ...data })

// ---------------- F-02/F-03 调拨申请 / 审批 ----------------
export const transferApplyCreate = (data) => post('/wms_inventory/v53/transfer-apply/create', { requestId: rid('v53-ta'), ...data })
export const transferApplySubmit = (id) => post('/wms_inventory/v53/transfer-apply/submit', { requestId: rid('v53-ta-sub'), id })
export const transferApplyCancel = (data) => post('/wms_inventory/v53/transfer-apply/cancel', { requestId: rid('v53-ta-cancel'), ...data })
export const transferApplyApprove = (data) => post('/wms_inventory/v53/transfer-apply/approve', { requestId: rid('v53-ta-approve'), ...data })
export const transferApplyPage = (data = {}) => post('/wms_inventory/v53/transfer-apply/page', { pageNum: 1, pageSize: 20, ...data })
export const transferApplyDetail = (id) => get(`/wms_inventory/v53/transfer-apply/${id}`)

// ---------------- F-04 货主调拨 ----------------
export const ownerTransferCreate = (data) => post('/wms_inventory/v53/owner-transfer/create', { requestId: rid('v53-ot'), ...data })
export const ownerTransferPage = (data = {}) => post('/wms_inventory/v53/owner-transfer/page', { pageNum: 1, pageSize: 20, ...data })

// ---------------- F-05 补货 / F-07 下架 ----------------
export const replenishCreate = (data) => post('/wms_inventory/v53/replenish/create', { requestId: rid('v53-rp'), ...data })
export const replenishExecute = (taskNo) => post('/wms_inventory/v53/replenish/execute', { requestId: rid('v53-rp-exe'), taskNo })
export const replenishCancel = (data) => post('/wms_inventory/v53/replenish/cancel', { requestId: rid('v53-rp-cancel'), ...data })
export const replenishPage = (data = {}) => post('/wms_inventory/v53/replenish/page', { pageNum: 1, pageSize: 20, ...data })

export const offShelfCreate = (data) => post('/wms_inventory/v53/off-shelf/create', { requestId: rid('v53-os'), ...data })
export const offShelfExecute = (taskNo) => post('/wms_inventory/v53/off-shelf/execute', { requestId: rid('v53-os-exe'), taskNo })
export const offShelfCancel = (data) => post('/wms_inventory/v53/off-shelf/cancel', { requestId: rid('v53-os-cancel'), ...data })
export const offShelfPage = (data = {}) => post('/wms_inventory/v53/off-shelf/page', { pageNum: 1, pageSize: 20, ...data })

// ---------------- F-06 库位整理 ----------------
export const locCleanSuggest = (data) => post('/wms_inventory/v53/loc-clean/suggest', { requestId: rid('v53-lc'), ...data })
export const locCleanConfirm = (id) => post('/wms_inventory/v53/loc-clean/confirm', { requestId: rid('v53-lc-cf'), id })
export const locCleanCancel = (data) => post('/wms_inventory/v53/loc-clean/cancel', { requestId: rid('v53-lc-cc'), ...data })
export const locCleanPage = (data = {}) => post('/wms_inventory/v53/loc-clean/page', { pageNum: 1, pageSize: 20, ...data })
export const locCleanDetail = (id) => get(`/wms_inventory/v53/loc-clean/${id}`)

// ---------------- F-09 拣货合并 ----------------
export const pickMergeCandidates = (data = {}) => post('/wms_inventory/v53/pick/merge-candidates', data)
export const pickMergeCreate = (data) => post('/wms_inventory/v53/pick/merge', { requestId: rid('v53-pm'), ...data })
export const pickMergeFinish = (mergeNo) => post('/wms_inventory/v53/pick/merge/finish', { requestId: rid('v53-pm-fin'), mergeNo })
export const pickMergeCancel = (data) => post('/wms_inventory/v53/pick/merge/cancel', { requestId: rid('v53-pm-can'), ...data })
export const pickMergePage = (data = {}) => post('/wms_inventory/v53/pick/merge/page', { pageNum: 1, pageSize: 20, ...data })

// ---------------- F-08 波次模板 /wms_wave/v53 ----------------
export const waveTemplateSave = (data) => post('/wms_wave/v53/template/save', data)
export const waveTemplatePage = (data = {}) => post('/wms_wave/v53/template/page', { pageNum: 1, pageSize: 20, ...data })
export const waveTemplateDelete = (id) => post('/wms_wave/v53/template/delete', { id })
export const waveGenerate = (templateCode) => post('/wms_wave/v53/generate', { requestId: rid('v53-wave'), templateCode })

// ---------------- F-16 异常升级 / F-14 审计 / F-15 差错率 / F-13 仓库授权 ----------------
export const escalationRuleSave = (data) => post('/wms_inventory/v53/escalation/rule/save', data)
export const escalationRulePage = (data = {}) => post('/wms_inventory/v53/escalation/rule/page', { pageNum: 1, pageSize: 20, ...data })
export const escalationRun = () => post('/wms_inventory/v53/escalation/run', {})
export const auditPage = (data = {}) => post('/wms_inventory/v53/audit/page', { pageNum: 1, pageSize: 20, ...data })
export const errorRate = (params = {}) => get('/wms_inventory/v53/report/error-rate', params)
export const whAuthList = (data = {}) => post('/wms_inventory/v53/wh-auth/list', data)
export const whAuthSave = (data) => post('/wms_inventory/v53/wh-auth/save', data)
export const whAuthRevoke = (data) => post('/wms_inventory/v53/wh-auth/revoke', data)

// ---------------- PDA 端点（盲收 / 移动退货 / 移动补货，页面不承载交互，供 PDA 端或联调复用） ----------------
export const blindLookup = (inboundOrderNo) => get(`/wms_inventory/v53/pda/blind-receive/${encodeURIComponent(inboundOrderNo)}`)
export const blindSubmit = (data) => post('/wms_inventory/v53/pda/blind-receive/submit', { requestId: rid('v53-blind'), ...data })
export const blindPage = (data = {}) => post('/wms_inventory/v53/pda/blind-receive/page', { pageNum: 1, pageSize: 20, ...data })
export const pdaReturnScan = (rmaNo) => get('/wms_inventory/v53/pda/return/scan', { rmaNo })
export const pdaReturnReceive = (data) => post('/wms_inventory/v53/pda/return/receive', { requestId: rid('v53-rtn-rcv'), ...data })
export const pdaReturnPutaway = (data) => post('/wms_inventory/v53/pda/return/putaway', { requestId: rid('v53-rtn-put'), ...data })
export const pdaReplenishTasks = (status) => get('/wms_inventory/v53/pda/replenish/tasks', status ? { status } : {})
export const pdaReplenishScan = (data) => post('/wms_inventory/v53/pda/replenish/scan', data)
export const pdaReplenishConfirm = (taskNo) => post('/wms_inventory/v53/pda/replenish/confirm', { requestId: rid('v53-rep-pda'), taskNo })
