import request from '@/utils/request'

// 主数据下拉选项唯一真源：与后端 RefOptionsController / RefNameResolver 口径一致
export function fetchRefOptions() {
  return request({
    url: '/api/demo/wms_master/ref-options',
    method: 'get',
    silent: true
  }).then(r => (r && r.data) || r || {})
}
