import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/**
 * V8.2 盘点差异审核闭环接口 + 枚举唯一来源。
 *
 * 闭环：盘点差异 → 差异行(NEW) → 原因码(REASONED) → 提交审核(SUBMITTED/approval=1)
 *      → 审核通过(APPROVED/approval=2) 或 驳回(REJECTED/approval=3) → 生成调整单(ADJUSTED)。
 * 只有「生成调整单」会改库存数量（后端经 InventoryCoreService 写 ADJUST 流水）；
 * 审核/驳回只改状态与原因码；差异数量、账面量、实盘量前后端双层只读。
 * 写操作全部带 requestId，后端幂等，重放返回 replayed=true。
 */
const BASE = '/api/demo'
// request.js 返回完整 Result{code,msg,data}，先解 Promise 再取 data
const unwrap = (p) => Promise.resolve(p).then((r) => (r && r.data) || r)
const post = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'post', data }))
const get = (url, params) => unwrap(request({ url: BASE + url, method: 'get', params }))
const rid = (a) => newRequestId(a)

const V82 = '/wms_inventory/v82/stocktake'

// ---------------- 枚举（与后端 meta 一致，前端只做展示） ----------------
export const DIFF_STATUS = {
  NEW: { label: '待归类', type: 'info' },
  REASONED: { label: '已归类待提交', type: 'warning' },
  SUBMITTED: { label: '审核中', type: 'warning' },
  APPROVED: { label: '审核通过待调整', type: 'success' },
  ADJUSTING: { label: '调整中', type: 'warning' },
  ADJUSTED: { label: '已调整', type: 'success' },
  REJECTED: { label: '已驳回', type: 'danger' },
  VOID: { label: '已作废', type: 'info' }
}

export const APPROVAL_STATUS = {
  0: { label: '草稿（未提交）', type: 'info' },
  1: { label: '待审核', type: 'warning' },
  2: { label: '审核通过', type: 'success' },
  3: { label: '审核驳回', type: 'danger' }
}

export const DIRECTIONS = {
  PROFIT: '仅盘盈',
  LOSS: '仅盘亏',
  BOTH: '盘盈盘亏通用'
}

export const labelOf = (dict, key) => (dict[key] && dict[key].label) || key || '—'
export const typeOf = (dict, key) => (dict[key] && dict[key].type) || 'info'
export const optionOf = (dict) => Object.keys(dict).map((k) => ({ value: k, label: dict[k].label || dict[k] }))

// ---------------- F-00 元数据（枚举 / 原因码 / 审批流配置状态 / 口径） ----------------
export const v82Meta = () => get(V82 + '/meta')

// ---------------- F-01 原因码字典（列转行，加原因码零 DDL） ----------------
export const reasonPage = (data) => post(V82 + '/reason/page', data)
export const reasonSave = (data) => post(V82 + '/reason/save', { requestId: rid('v82-reason-save'), ...data })
export const reasonToggle = (data) => post(V82 + '/reason/toggle', { requestId: rid('v82-reason-toggle'), ...data })

// ---------------- F-02 差异行（从盘点明细生成，数量只读） ----------------
export const diffSync = (data) => post(V82 + '/diff/sync', { requestId: rid('v82-diff-sync'), ...data })
export const diffPage = (data) => post(V82 + '/diff/page', data)

// ---------------- F-03 打原因码（只改原因码与状态） ----------------
export const diffMarkReason = (data) => post(V82 + '/diff/reason', { requestId: rid('v82-diff-reason'), ...data })

// ---------------- F-04 提交审核 / 通过 / 驳回 / 轨迹 ----------------
export const diffSubmit = (data) => post(V82 + '/diff/submit', { requestId: rid('v82-diff-submit'), ...data })
export const diffApprove = (data) => post(V82 + '/diff/approve', { requestId: rid('v82-diff-approve'), ...data })
export const diffReject = (data) => post(V82 + '/diff/reject', { requestId: rid('v82-diff-reject'), ...data })
export const diffFlow = (diffId) => get(V82 + '/diff/flow', { diffId })

// ---------------- F-06 解冻（存在未审差异 → body.code=40821） ----------------
export const stocktakeUnfreeze = (id, data) => post(`${V82}/${id}/unfreeze`, { requestId: rid('v82-unfreeze'), ...data })

// ---------------- F-07 生成盘点调整单（唯一改库存数量的端点） ----------------
export const diffAdjust = (data) => post(V82 + '/diff/adjust', { requestId: rid('v82-diff-adjust'), ...data })

// ---------------- 报表：既有 /reports/stocktake 加可选维度（既有字段语义不变） ----------------
export const stocktakeReport = (params) => get('/wms_inventory/reports/stocktake', params)
export const stocktakeReportWithReason = (params) => get('/wms_inventory/reports/stocktake', { dimension: 'REASON', ...params })
