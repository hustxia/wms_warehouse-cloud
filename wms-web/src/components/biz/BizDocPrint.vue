<template>
  <span class="biz-print">
    <el-button type="text" size="mini" class="biz-link mute" @click="open">打印</el-button>

    <el-dialog :title="dialogTitle" :visible.sync="visible" width="780px" append-to-body>
      <div v-if="data" class="print-box">
        <div class="print-title">{{ titleText }} · {{ headerNo }}</div>
        <div class="print-meta">
          <span v-for="m in metaLines" :key="m">{{ m }}</span>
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
        <el-button size="small" type="primary" @click="doPrint">打印</el-button>
      </div>
    </el-dialog>
  </span>
</template>

<script>
import { printInbound, printOutbound, printStocktake, statusLabel, qty } from '@/api/wms_biz'

// V1.2 F-04：入库单 / 出库单 / 盘点单的打印预览，数据来自各单打印端点（头 + 明细）
const PRINT_API = { INBOUND: printInbound, OUTBOUND: printOutbound, STOCKTAKE: printStocktake }

const DOC = {
  INBOUND: {
    dialog: '入库单打印',
    title: '入库单',
    noField: 'orderNo',
    meta: (h) => [`仓库：${h.warehouseId}`, `货主：${h.ownerId}`, `类型：${h.orderType || '-'}`, `状态：${statusLabel(h.status)}`],
    columns: [
      { prop: 'lineNo', label: '行号' },
      { prop: 'skuId', label: 'SKU' },
      { prop: 'batchNo', label: '批次', fmt: 'text' },
      { prop: 'expectedQty', label: '预计量' },
      { prop: 'receivedQty', label: '已收' },
      { prop: 'putawayQty', label: '已上架' },
      { prop: 'status', label: '状态', fmt: 'status' },
    ],
  },
  OUTBOUND: {
    dialog: '出库单打印',
    title: '出库单',
    noField: 'orderNo',
    meta: (h) => [`仓库：${h.warehouseId}`, `货主：${h.ownerId}`, `类型：${h.orderType || '-'}`, `状态：${statusLabel(h.status)}`],
    columns: [
      { prop: 'lineNo', label: '行号' },
      { prop: 'skuId', label: 'SKU' },
      { prop: 'batchNo', label: '批次', fmt: 'text' },
      { prop: 'orderQty', label: '订单量' },
      { prop: 'allocatedQty', label: '已分配' },
      { prop: 'pickedQty', label: '已拣' },
      { prop: 'shippedQty', label: '已发' },
      { prop: 'status', label: '状态', fmt: 'status' },
    ],
  },
  STOCKTAKE: {
    dialog: '盘点单打印',
    title: '盘点单',
    noField: 'stocktakeNo',
    meta: (h) => [`仓库：${h.warehouseId}`, `库区：${h.zoneId || '-'}`, `类型：${h.stocktakeType || '-'}`, `状态：${statusLabel(h.status)}`],
    columns: [
      { prop: 'skuId', label: 'SKU' },
      { prop: 'batchNo', label: '批次', fmt: 'text' },
      { prop: 'locationId', label: '库位' },
      { prop: 'systemQty', label: '账面' },
      { prop: 'countedQty', label: '实盘' },
      { prop: 'diffQty', label: '差异' },
      { prop: 'status', label: '状态', fmt: 'status' },
    ],
  },
}

export default {
  name: 'BizDocPrint',
  props: {
    docType: { type: String, required: true },
    id: { type: [String, Number], required: true },
  },
  data() {
    return { visible: false, data: null }
  },
  computed: {
    conf() { return DOC[this.docType] || DOC.INBOUND },
    dialogTitle() { return this.conf.dialog },
    titleText() { return this.conf.title },
    header() { return (this.data && this.data.header) || {} },
    headerNo() { return this.header[this.conf.noField] || this.id },
    metaLines() { return this.conf.meta(this.header) },
    columns() { return this.conf.columns },
    items() { return (this.data && this.data.items) || [] },
  },
  methods: {
    async open() {
      const api = PRINT_API[this.docType]
      if (!api) return
      const res = await api(this.id)
      this.data = res.data
      this.visible = true
    },
    cell(item, col) {
      const v = item[col.prop]
      if (col.fmt === 'status') return statusLabel(v)
      if (col.fmt === 'text') return v || '不管理批次'
      if (typeof v === 'number' || (typeof v === 'string' && v !== '' && !isNaN(Number(v)))) return qty(v)
      return v === null || v === undefined ? '-' : v
    },
    doPrint() {
      const el = document.querySelector('.print-box')
      if (!el) return
      const w = window.open('', '_blank')
      w.document.write(el.outerHTML)
      w.document.close()
      w.print()
    },
  },
}
</script>

<style scoped>
.biz-link { color: #e1251b; padding: 0 4px; }
.biz-link.mute { color: #6b7280; }
.print-box { background: #fff; border: 1px solid #e5e7eb; border-radius: 4px; padding: 16px; }
.print-title { font-size: 16px; font-weight: 600; color: #1f2937; margin-bottom: 8px; }
.print-meta { display: flex; flex-wrap: wrap; gap: 16px; font-size: 12px; color: #6b7280; margin-bottom: 12px; }
.print-table { width: 100%; border-collapse: collapse; font-size: 12px; }
.print-table th, .print-table td { border: 1px solid #e5e7eb; padding: 6px 8px; text-align: left; }
.print-table th { background: #f7f9fc; color: #374151; font-weight: 600; }
.print-table td.empty { text-align: center; color: #9aa3b5; }
</style>
