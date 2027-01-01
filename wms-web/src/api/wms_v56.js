import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/** WMS V5.6 行业扩展与硬件接口（API + 枚举唯一来源；全部模拟口径，不进主线断言）。 */
const BASE = '/api/demo'
// request.js 的响应拦截器返回 Result{code,msg,data}；必须先解包，不能对 Promise 直接 .data。
const unwrap = (p) => Promise.resolve(p).then((r) => (r && r.data) || r)
const post = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'post', data }))
const get = (url, params) => unwrap(request({ url: BASE + url, method: 'get', params }))
const rid = (a) => newRequestId(a)
const V56 = '/wms_inventory/v56'

// ---------------- 枚举唯一真源（状态中文穷举） ----------------
export const DEVICE_TYPES = {
  PRINTER: { label: '打印机', type: 'info' },
  SCALE: { label: '称重设备', type: 'primary' },
  RFID_READER: { label: 'RFID读写器', type: 'primary' },
  VOICE: { label: '语音终端', type: 'warning' },
  PTL_CONTROLLER: { label: 'PTL控制器', type: 'success' },
  PTL_TAG: { label: '电子标签', type: 'success' },
  TEMP_SENSOR: { label: '温度采集器', type: 'danger' },
  HANDHELD: { label: '手持RF', type: 'info' }
}
export const DEVICE_STATUS = {
  ONLINE: { label: '在线', type: 'success' },
  OFFLINE: { label: '离线', type: 'warning' },
  DISABLED: { label: '停用', type: 'info' }
}
export const VOICE_STATUS = {
  CREATED: { label: '已创建', type: 'info' },
  IN_PROGRESS: { label: '拣货中', type: 'warning' },
  DONE: { label: '已完成', type: 'success' },
  CANCELLED: { label: '已取消', type: 'info' }
}
export const VOICE_STEP_STATUS = {
  PENDING: { label: '待复诵', type: 'warning' },
  CONFIRMED: { label: '已复诵', type: 'success' },
  SKIPPED: { label: '已跳过', type: 'info' }
}
export const PTL_STATUS = {
  IDLE: { label: '空闲', type: 'info' },
  LIT: { label: '已点亮', type: 'warning' },
  CONFIRMED: { label: '已确认', type: 'success' },
  OFFLINE: { label: '掉线', type: 'danger' }
}
export const PTL_SIGNALS = {
  LIGHT: { label: '点亮', type: 'warning' },
  CONFIRM: { label: '确认', type: 'success' },
  OFF: { label: '熄灭', type: 'info' }
}
export const RFID_ACTIONS = {
  READ: { label: '读取', type: 'primary' },
  WRITE: { label: '写入', type: 'warning' }
}
export const SORT_STATUS = {
  CREATED: { label: '待播种', type: 'info' },
  SORTING: { label: '播种中', type: 'warning' },
  DONE: { label: '已完成', type: 'success' },
  CANCELLED: { label: '已取消', type: 'info' }
}
export const TEMP_ZONES = {
  CHILL: { label: '冷藏(2~8℃)', type: 'primary' },
  FROZEN: { label: '冷冻(-25~-18℃)', type: 'danger' }
}
export const HAZMAT_CLASSES = {
  FLAMMABLE: { label: '易燃', type: 'danger' },
  CORROSIVE: { label: '腐蚀', type: 'warning' },
  TOXIC: { label: '有毒', type: 'danger' },
  OXIDIZER: { label: '氧化剂', type: 'warning' },
  OTHER: { label: '其他特殊物料', type: 'info' }
}
export const REPORT_CATEGORIES = {
  INVENTORY: { label: '库存' },
  OUTBOUND: { label: '出库' },
  INBOUND: { label: '入库' },
  FINANCE: { label: '财务' },
  CUSTOM: { label: '自定义' }
}
export const REPORT_STATUS = {
  ACTIVE: { label: '启用', type: 'success' },
  DISABLED: { label: '停用', type: 'info' }
}
export const labelOf = (dict, key) => (dict[key] && dict[key].label) || key || '—'
export const typeOf = (dict, key) => (dict[key] && dict[key].type) || 'info'
export const optionOf = (dict) => Object.keys(dict).map((k) => ({ value: k, label: dict[k].label }))

// ---------------- 元数据 ----------------
export const v56Meta = () => get(V56 + '/meta')

// ---------------- 设备档案与利用率 ----------------
export const deviceCreate = (data) => post(V56 + '/device/create', { requestId: rid('v56-dev'), ...data })
export const deviceStatus = (data) => post(V56 + '/device/status', { requestId: rid('v56-dev-st'), ...data })
export const devicePage = (data) => post(V56 + '/device/page', data)
export const deviceDetail = (deviceId) => get(V56 + '/device/detail', { deviceId })
export const printerPage = (data) => post(V56 + '/device/printers', data)
export const usageLog = (data) => post(V56 + '/usage/log', { requestId: rid('v56-usage'), ...data })
export const utilization = (data) => post(V56 + '/usage/utilization', data)

// ---------------- 语音拣货 ----------------
export const voiceCreate = (data) => post(V56 + '/voice/create', { requestId: rid('v56-vc'), ...data })
export const voiceConfirm = (data) => post(V56 + '/voice/confirm', { requestId: rid('v56-vcf'), ...data })
export const voiceComplete = (data) => post(V56 + '/voice/complete', { requestId: rid('v56-vdone'), ...data })
export const voiceCancel = (data) => post(V56 + '/voice/cancel', { requestId: rid('v56-vcancel'), ...data })
export const voicePage = (data) => post(V56 + '/voice/page', data)
export const voiceDetail = (sessionNo) => get(V56 + '/voice/detail', { sessionNo })

// ---------------- 电子标签 PTL ----------------
export const ptlTagCreate = (data) => post(V56 + '/ptl/tag/create', { requestId: rid('v56-ptl-tag'), ...data })
export const ptlTagPage = (data) => post(V56 + '/ptl/tag/page', data)
export const ptlLight = (data) => post(V56 + '/ptl/light', { requestId: rid('v56-ptl-light'), ...data })
export const ptlConfirm = (data) => post(V56 + '/ptl/confirm', { requestId: rid('v56-ptl-cfm'), ...data })
export const ptlOff = (data) => post(V56 + '/ptl/off', { requestId: rid('v56-ptl-off'), ...data })
export const ptlSignalPage = (data) => post(V56 + '/ptl/signal/page', data)

// ---------------- RFID 与称重 ----------------
export const rfidRead = (data) => post(V56 + '/rfid/read', { requestId: rid('v56-rfid-r'), ...data })
export const rfidWrite = (data) => post(V56 + '/rfid/write', { requestId: rid('v56-rfid-w'), ...data })
export const rfidPage = (data) => post(V56 + '/rfid/page', data)
export const scaleRead = (data) => post(V56 + '/scale/read', { requestId: rid('v56-scale'), ...data })
export const scalePage = (data) => post(V56 + '/scale/page', data)

// ---------------- 分拣播种 ----------------
export const sortWallCreate = (data) => post(V56 + '/sort/wall/create', { requestId: rid('v56-wall'), ...data })
export const sortTaskCreate = (data) => post(V56 + '/sort/task/create', { requestId: rid('v56-sort'), ...data })
export const sortSlotConfirm = (data) => post(V56 + '/sort/slot/confirm', { requestId: rid('v56-slot'), ...data })
export const sortComplete = (data) => post(V56 + '/sort/complete', { requestId: rid('v56-sort-done'), ...data })
export const sortCancel = (data) => post(V56 + '/sort/cancel', { requestId: rid('v56-sort-cancel'), ...data })
export const sortPage = (data) => post(V56 + '/sort/page', data)
export const sortDetail = (taskNo) => get(V56 + '/sort/detail', { taskNo })

// ---------------- 行业能力 ----------------
export const locationMap = (data) => post(V56 + '/location/map', data)
export const screenStatus = () => get(V56 + '/screen/status')
export const tempThresholdUpsert = (data) => post(V56 + '/temp/threshold/upsert', { requestId: rid('v56-th'), ...data })
export const tempSample = (data) => post(V56 + '/temp/sample', { requestId: rid('v56-temp'), ...data })
export const tempSamplePage = (data) => post(V56 + '/temp/sample/page', data)
export const hazmatMaterialUpsert = (data) => post(V56 + '/hazmat/material/upsert', { requestId: rid('v56-haz'), ...data })
export const hazmatRuleUpsert = (data) => post(V56 + '/hazmat/rule/upsert', { requestId: rid('v56-haz-rule'), ...data })
export const hazmatCheck = (data) => post(V56 + '/hazmat/check', data)
export const hazmatPage = (data) => post(V56 + '/hazmat/page', data)
export const hazmatRulePage = (data) => post(V56 + '/hazmat/rule/page', data)
export const archiveCreate = (data) => post(V56 + '/archive/create', { requestId: rid('v56-arc'), ...data })
export const archiveSampleAdd = (data) => post(V56 + '/archive/sample/add', { requestId: rid('v56-arc-s'), ...data })
export const archivePage = (data) => post(V56 + '/archive/page', data)
export const archiveSamplePage = (data) => post(V56 + '/archive/sample/page', data)
export const reportUpsert = (data) => post(V56 + '/report/upsert', { requestId: rid('v56-rpt'), ...data })
export const reportExport = (data) => post(V56 + '/report/export', { requestId: rid('v56-rpt-exp'), ...data })
export const reportPage = (data) => post(V56 + '/report/page', data)
export const reportExportPage = (data) => post(V56 + '/report/export/page', data)
