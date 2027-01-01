<template>
  <span class="biz-print">
    <el-button type="text" size="mini" class="biz-link mute" @click="open">打印</el-button>

    <el-dialog :title="dialogTitle" :visible.sync="visible" width="780px" append-to-body>
      <div v-if="data" class="print-box">
        <div class="print-title">{{ titleText }} · {{ headerNo }}</div>
        <div class="print-meta">
          <span v-for="(m, i) in metaLines" :key="i">{{ m }}</span>
        </div>
        <table class="print-table">
          <thead>
            <tr>
              <th v-for="c in columns" :key="c.prop">{{ c.label }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(it, idx) in items" :key="idx">
              <td v-for="c in columns" :key="c.prop">{{ cell(it, c) }}</td>
            </tr>
            <tr v-if="!items.length">
              <td :colspan="columns.length" class="empty">无明细</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div slot="footer">
        <el-button size="small" @click="visible = false">关闭</el-button>
        <el-button size="small" type="primary" @click="doPrint">A4 打印</el-button>
      </div>
    </el-dialog>
  </span>
</template>

<script>
import { printInbound, printOutbound, printStocktake, statusLabel, qty } from '@/api/wms_biz'
import { fetchRefOptions } from '@/api/wms_ref_options'
import { buildA4DocBody, printA4Html } from '@/utils/a4-print'

// V1.2 F-04：入库单 / 出库单 / 盘点单的打印预览，数据来自各单打印端点（头 + 明细）
const PRINT_API = { INBOUND: printInbound, OUTBOUND: printOutbound, STOCKTAKE: printStocktake }

const DOC = {
  INBOUND: {
    dialog: '入库单打印',
    title: '入库单',
    noField: 'orderNo',
    meta: (h, name) => [
      `仓库：${name('warehouses', h.warehouseId, h.warehouseName)}`,
      `货主：${name('owners', h.ownerId, h.ownerName)}`,
      `供应商：${name('suppliers', h.supplierId, h.supplierName)}`,
      `入库类型：${h.orderType || '-'}`,
      `状态：${statusLabel(h.status)}`,
      `预计日期：${h.expectedDate || '-'}`,
      `操作人：${name('users', h.operatorId, h.operatorName)}`
    ],
    columns: [
      { prop: 'lineNo', label: '行号', align: 'center' },
      { prop: 'skuId', label: 'SKU', fmt: 'sku' },
      { prop: 'batchNo', label: '批次', fmt: 'text' },
      { prop: 'expectedQty', label: '预计量', align: 'right' },
      { prop: 'receivedQty', label: '已收', align: 'right' },
      { prop: 'putawayQty', label: '已上架', align: 'right' },
      { prop: 'locationId', label: '库位', fmt: 'location' },
      { prop: 'status', label: '状态', fmt: 'status', align: 'center' },
    ],
    signLabels: ['制单', '审核', '收货', '上架']
  },
  OUTBOUND: {
    dialog: '出库单打印',
    title: '出库单',
    noField: 'orderNo',
    meta: (h, name) => [
      `仓库：${name('warehouses', h.warehouseId, h.warehouseName)}`,
      `货主：${name('owners', h.ownerId, h.ownerName)}`,
      `客户：${name('customers', h.customerId, h.customerName)}`,
      `出库类型：${h.orderType || '-'}`,
      `状态：${statusLabel(h.status)}`,
      `承运商：${h.carrier || '-'}`,
      `运单号：${h.trackingNo || '-'}`
    ],
    columns: [
      { prop: 'lineNo', label: '行号', align: 'center' },
      { prop: 'skuId', label: 'SKU', fmt: 'sku' },
      { prop: 'batchNo', label: '批次', fmt: 'text' },
      { prop: 'orderQty', label: '订单量', align: 'right' },
      { prop: 'allocatedQty', label: '已分配', align: 'right' },
      { prop: 'pickedQty', label: '已拣', align: 'right' },
      { prop: 'shippedQty', label: '已发', align: 'right' },
      { prop: 'status', label: '状态', fmt: 'status', align: 'center' },
    ],
    signLabels: ['制单', '审核', '拣货', '发运']
  },
  STOCKTAKE: {
    dialog: '盘点单打印',
    title: '盘点单',
    noField: 'stocktakeNo',
    meta: (h, name) => [
      `仓库：${name('warehouses', h.warehouseId, h.warehouseName)}`,
      `库区：${name('zones', h.zoneId, h.zoneName)}`,
      `盘点类型：${h.stocktakeType || '-'}`,
      `状态：${statusLabel(h.status)}`,
      `创建时间：${h.createdAt || '-'}`
    ],
    columns: [
      { prop: 'skuId', label: 'SKU', fmt: 'sku' },
      { prop: 'batchNo', label: '批次', fmt: 'text' },
      { prop: 'locationId', label: '库位', fmt: 'location' },
      { prop: 'systemQty', label: '账面', align: 'right' },
      { prop: 'countedQty', label: '实盘', align: 'right' },
      { prop: 'diffQty', label: '差异', align: 'right' },
      { prop: 'status', label: '状态', fmt: 'status', align: 'center' },
    ],
    signLabels: ['盘点人', '复核人', '仓管员', '审批人']
  },
}

export default {
  name: 'BizDocPrint',
  props: {
    docType: { type: String, required: true },
    id: { type: [String, Number], required: true },
  },
  data() {
    return { visible: false, data: null, refs: {} }
  },
  computed: {
    conf() { return DOC[this.docType] || DOC.INBOUND },
    dialogTitle() { return this.conf.dialog },
    titleText() { return this.conf.title },
    header() { return (this.data && this.data.header) || {} },
    headerNo() { return this.header[this.conf.noField] || this.id },
    metaLines() { return this.conf.meta(this.header, this.refName) },
    columns() { return this.conf.columns },
    items() { return (this.data && this.data.items) || [] },
  },
  methods: {
    refName(kind, id, existing) {
      if (existing) return existing
      if (id === null || id === undefined || id === '') return '-'
      const opts = this.refs[kind] || []
      const hit = opts.find(o => String(o.id) === String(id))
      return hit ? hit.label : String(id)
    },
    async loadRefs() {
      try { this.refs = await fetchRefOptions() } catch (e) { this.refs = {} }
    },
    async open() {
      const api = PRINT_API[this.docType]
      if (!api) return
      const [res] = await Promise.all([api(this.id), this.loadRefs()])
      this.data = res.data
      this.visible = true
    },
    cell(item, col) {
      const v = item[col.prop]
      if (col.fmt === 'status') return statusLabel(v)
      if (col.fmt === 'text') return v || '不管理批次'
      if (col.fmt === 'sku') return this.refName('skus', v, item.skuName)
      if (col.fmt === 'location') return this.refName('locations', v, item.locationCode || item.locationName)
      if (typeof v === 'number' || (typeof v === 'string' && v !== '' && !isNaN(Number(v)))) return qty(v)
      return v === null || v === undefined ? '-' : v
    },
    doPrint() {
      const conf = this.conf
      const rows = this.items.map(it => this.columns.map(c => this.cell(it, c)))
      const metaLines = conf.meta(this.header, this.refName)
      const sumQty = (field) => this.items.reduce((s, it) => s + (Number(it[field]) || 0), 0)
      const summaryLines = []
      if (this.docType === 'INBOUND') {
        summaryLines.push(`合计：预计 ${qty(sumQty('expectedQty'))} · 已收 ${qty(sumQty('receivedQty'))} · 已上架 ${qty(sumQty('putawayQty'))}，共 ${this.items.length} 行`)
      } else if (this.docType === 'OUTBOUND') {
        summaryLines.push(`合计：订单 ${qty(sumQty('orderQty'))} · 已分配 ${qty(sumQty('allocatedQty'))} · 已拣 ${qty(sumQty('pickedQty'))} · 已发 ${qty(sumQty('shippedQty'))}，共 ${this.items.length} 行`)
      } else if (this.docType === 'STOCKTAKE') {
        summaryLines.push(`合计：账面 ${qty(sumQty('systemQty'))} · 实盘 ${qty(sumQty('countedQty'))} · 差异 ${qty(sumQty('diffQty'))}，共 ${this.items.length} 行`)
      }
      const body = buildA4DocBody({
        title: conf.title,
        docNo: this.headerNo,
        metaLines,
        columns: this.columns.map(c => ({ label: c.label, align: c.align })),
        rows,
        summaryLines,
        signLabels: conf.signLabels
      })
      printA4Html(body, `${conf.title} ${this.headerNo}`)
    },
  },
}
</script>

<style scoped>
.biz-link { color: #e1251b; padding: 0 4px; }
.biz-link.mute { color: #6b7280; }
.print-box { background: #fff; border: 1px solid #e5e7eb; border-radius: 4px; padding: 16px; }
.print-title { font-size: 16px; font-weight: 600; color: #1f2937; margin-bottom: 8px; }
.print-meta { display: flex; flex-wrap: wrap; gap: 8px 16px; font-size: 12px; color: #6b7280; margin-bottom: 12px; }
.print-table { width: 100%; border-collapse: collapse; font-size: 12px; table-layout: fixed; }
.print-table th, .print-table td { border: 1px solid #e5e7eb; padding: 6px 8px; text-align: left; word-break: break-all; }
.print-table th { background: #f7f9fc; color: #374151; font-weight: 600; }
.print-table td.empty { text-align: center; color: #9aa3b5; }
</style>
