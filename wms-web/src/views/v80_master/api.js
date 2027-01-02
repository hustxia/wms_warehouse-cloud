import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/**
 * WMS V8.0 维度收口接口（组织 / 包装换算 / 序列号规则与分配）。
 *
 * <p>本文件放在 views/v80_master 下（不改动 src/api 目录），页面与枚举同源：
 * 枚举中文穷举与服务端 {@code V80MasterService} 的契约镜像保持一致。
 *
 * <p>服务域与网关前缀：
 * <ul>
 *   <li>wms-master → /wms_master/v80/**（组织、换算、SN 规则与生成）</li>
 *   <li>wms-inbound → /wms_receipt_record/v80/pack/**（只读折算预览）</li>
 *   <li>wms-outbound → /wms_outbound_order/v80/sn/**（SN 分配 / 拣货复核校验）</li>
 * </ul>
 *
 * <p>只读约束：换算系数、折算结果、SN 生成结果均由服务端计算，前端只展示不可改写。
 */
const BASE = '/api/demo'
// request.js 返回完整 Result{code,msg,data}；必须先解 Promise 再取 data。
const unwrap = (p) => Promise.resolve(p).then((r) => (r && r.data) || r)
const post = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'post', data }))
const get = (url, params) => unwrap(request({ url: BASE + url, method: 'get', params }))
const rid = (a) => newRequestId(a)

// ---------------- 枚举唯一真源 ----------------
export const ORG_TYPES = {
  HEADQUARTER: { label: '总部', type: 'danger' },
  OPERATION: { label: '运营中心', type: 'success' }
}
export const DATE_PARTS = {
  NONE: { label: '不含日期', type: 'info' },
  YYMMDD: { label: '年月日(6 位)', type: 'primary' },
  YYYYMMDD: { label: '年月日(8 位)', type: 'primary' },
  YYMM: { label: '年月(4 位)', type: 'info' }
}
export const DOC_TYPES = {
  INBOUND: { label: '入库单', type: 'success' },
  OUTBOUND: { label: '出库单', type: 'warning' }
}
export const SN_STAGES = {
  PICK: { label: '拣货', type: 'primary' },
  CHECK: { label: '复核', type: 'warning' }
}
export const ENABLE_STATUSES = {
  1: { label: '启用', type: 'success' },
  0: { label: '停用', type: 'info' }
}
export const labelOf = (dict, key) => (dict[key] && dict[key].label) || dict[key] || key || '—'
export const typeOf = (dict, key) => (dict[key] && dict[key].type) || 'info'
export const optionOf = (dict) => Object.keys(dict).map((k) => ({ value: k, label: labelOf(dict, k) }))

// ---------------- 只读参考数据（复用既有只读端点） ----------------
export const refOptions = () => get('/wms_master/ref-options')

const V80 = '/wms_master/v80'

// ---------------- 元数据（orgs / packUnits / skus / 枚举 / 当前用户组织范围） ----------------
export const v80Meta = () => get(V80 + '/meta')
export const orgScope = () => get(V80 + '/org/scope')

// ---------------- M2-12 组织主数据（单层，不做组织树） ----------------
export const orgPage = (data) => post(V80 + '/org/page', data)
export const orgSave = (data) => post(V80 + '/org/save', { requestId: rid('v80-org'), ...data })
export const orgRemove = (id) => post(V80 + '/org/delete', { requestId: rid('v80-org-del'), id })
export const orgSetDefault = (id) => post(V80 + '/org/default', { requestId: rid('v80-org-default'), id })

// ---------------- M2-12 单据组织维度（查询 fail-closed：越权返回空集） ----------------
export const orgDocPage = (data) => post(V80 + '/org/doc/page', data)
export const orgDocBind = (data) => post(V80 + '/org/doc/bind', { requestId: rid('v80-doc-bind'), ...data })

// ---------------- M1-11 包装单位换算 ----------------
export const packConvPage = (data) => post(V80 + '/pack-conv/page', data)
export const packConvSave = (data) => post(V80 + '/pack-conv/save', { requestId: rid('v80-pack'), ...data })
export const packConvRemove = (id) => post(V80 + '/pack-conv/delete', { requestId: rid('v80-pack-del'), id })
export const packConvResolve = (data) => post(V80 + '/pack-conv/resolve', data)
export const inboundPackConv = (skuId) => get('/wms_receipt_record/v80/pack/conv', { skuId })
export const inboundPackPreview = (data) => post('/wms_receipt_record/v80/pack/preview', data)

// ---------------- M1-13 序列号规则与生成 ----------------
export const snRulePage = (data) => post(V80 + '/sn-rule/page', data)
export const snRuleSave = (data) => post(V80 + '/sn-rule/save', { requestId: rid('v80-sn-rule'), ...data })
export const snRuleRemove = (id) => post(V80 + '/sn-rule/delete', { requestId: rid('v80-sn-rule-del'), id })
export const snGenerate = (data) => post(V80 + '/sn/generate', { requestId: rid('v80-sn-gen'), ...data })

// ---------------- M10-8 序列号分配与拣货/复核校验（出库域） ----------------
export const snAllocate = (data) => post('/wms_outbound_order/v80/sn/allocate', { requestId: rid('v80-sn-alloc'), ...data })
export const snVerify = (data) => post('/wms_outbound_order/v80/sn/verify', data)
export const snAllocatedList = (docNo, skuId) => get('/wms_outbound_order/v80/sn/list', { docNo, skuId })
