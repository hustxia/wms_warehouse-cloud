import request from '@/utils/request'
import { Message } from 'element-ui'

/**
 * V8.1 单据级追溯与全链路查询 API。
 * 三个本版端点全部只读：不写库存、不写流水、不建新表，因此没有 requestId 幂等键。
 * 批次追溯 / 召回导出直接复用既有 V4.0 能力（不另建追溯或导出体系）。
 */
const BASE = '/api/demo'
const unwrap = (p) => Promise.resolve(p).then((r) => (r && r.data) || r)
const post = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'post', data }))
const get = (url, params) => unwrap(request({ url: BASE + url, method: 'get', params }))

/** 元数据：出入库节点定义 / 时间窗与条数上限 / 数据权限范围内的仓库与货主 */
export const getV81TraceMeta = () => get('/wms_inventory/v81/meta')

/** F-01 入库链路（5 节点）：入库单 → 收货记录 → 上架任务 → 库存流水 → 当前库存 */
export const traceInbound = (data = {}) => post('/wms_inventory/v81/trace/inbound', data)

/** F-02 出库链路（6 节点）：出库单 → 分配 → 拣货任务 → 复核 → 打包 → 发运 */
export const traceOutbound = (data = {}) => post('/wms_inventory/v81/trace/outbound', data)

/** 互通用：复用 V4.0 批次正向追溯（POST /wms_inventory/v4/trace/forward，入参 ownerId + batchNo） */
export const traceBatchForward = (data = {}) => post('/wms_inventory/v4/trace/forward', data)

/**
 * 召回导出：复用 V4.0 既有导出端点（GET /wms_inventory/v4/trace/recall-export?ownerId&batchNo&skuId），
 * 返回 CSV 由浏览器下载；本页不另建导出体系。
 */
export async function downloadRecallExport (ownerId, batchNo, skuId) {
  const params = { batchNo }
  if (ownerId) params.ownerId = ownerId
  if (skuId) params.skuId = skuId
  const res = await request({
    url: BASE + '/wms_inventory/v4/trace/recall-export',
    method: 'get',
    params,
    responseType: 'blob'
  })
  const blob = res.data
  if (blob && blob.type && blob.type.indexOf('json') >= 0) {
    const text = await blob.text()
    let msg = '召回导出失败'
    try { msg = JSON.parse(text).msg || msg } catch (e) { /* ignore */ }
    Message({ message: msg, type: 'error' })
    throw new Error(msg)
  }
  const url = window.URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = 'wms-v4-recall-' + batchNo + '.csv'
  document.body.appendChild(a)
  a.click()
  a.remove()
  window.URL.revokeObjectURL(url)
}

export default { getV81TraceMeta, traceInbound, traceOutbound, traceBatchForward, downloadRecallExport }
