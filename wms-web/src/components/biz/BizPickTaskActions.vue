<template>
  <span class="biz-actions">
    <el-button v-if="canConfirm" type="text" size="mini" class="biz-link"
               :loading="busy" @click="doConfirm">确认拣货</el-button>
    <el-button type="text" size="mini" class="biz-link mute" @click="openPrint">打印</el-button>

    <el-dialog title="拣货任务单" :visible.sync="printVisible" width="680px" append-to-body>
      <div v-if="printData" class="print-box">
        <div class="print-title">拣货任务 · {{ printData.header.taskNo }}</div>
        <div class="print-meta">
          <span>波次：{{ printData.header.waveNo || '-' }}</span>
          <span>状态：{{ statusLabel(printData.header.status) }}</span>
        </div>
        <table class="print-table">
          <thead><tr><th>SKU</th><th>库位</th><th>批次</th><th>任务量</th><th>已拣</th></tr></thead>
          <tbody>
            <tr>
              <td>{{ printData.header.skuId }}</td>
              <td>{{ printData.header.locationId }}</td>
              <td>{{ printData.header.batchNo || '不管理批次' }}</td>
              <td>{{ qty(printData.header.taskQty) }}</td>
              <td>{{ qty(printData.header.pickedQty) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div slot="footer">
        <el-button size="small" @click="printVisible = false">关闭</el-button>
        <el-button size="small" type="primary" @click="doPrint">打印</el-button>
      </div>
    </el-dialog>
  </span>
</template>

<script>
import { confirmPickTask, newRequestId, statusLabel, qty } from '@/api/wms_biz'
import { fetchRefOptions } from '@/api/wms_ref_options'
import { buildA4DocBody, printA4Html } from '@/utils/a4-print'

export default {
  name: 'BizPickTaskActions',
  props: { row: { type: Object, required: true } },
  data() {
    return { busy: false, printVisible: false, printData: null, refs: {} }
  },
  computed: {
    canConfirm() {
      return ['PENDING', 'ASSIGNED', 'DOING'].includes(this.row.status)
    }
  },
  methods: {
    statusLabel,
    qty,
    refName(kind, id, existing) {
      if (existing) return existing
      if (id === null || id === undefined || id === '') return '-'
      const hit = (this.refs[kind] || []).find(o => String(o.id) === String(id))
      return hit ? hit.label : String(id)
    },
    async doConfirm() {
      try {
        await this.$confirm(
          `确认拣货任务 ${this.row.taskNo}，数量 ${qty(this.row.taskQty)}？确认后将经库存唯一入口扣减在库量。`,
          '确认拣货', { type: 'warning' })
      } catch (e) { return }
      this.busy = true
      try {
        const res = await confirmPickTask(this.row.id, { requestId: newRequestId('picktask') })
        const d = res.data || {}
        this.$message.success(`拣货完成：${d.taskNo || ''}，扣减 ${d.qty || 0}${d.replayed ? '（重复请求回放）' : ''}`)
        this.$emit('done')
      } finally {
        this.busy = false
      }
    },
    async openPrint() {
      // 拣货任务无独立打印端点：直接用列表行数据渲染打印视图
      this.printData = { header: this.row }
      this.printVisible = true
      try { this.refs = await fetchRefOptions() } catch (e) { this.refs = {} }
    },
    doPrint() {
      const h = (this.printData && this.printData.header) || {}
      const body = buildA4DocBody({
        title: '拣货任务单',
        docNo: h.taskNo || '-',
        metaLines: [
          `波次：${h.waveNo || '-'}`,
          `状态：${statusLabel(h.status)}`,
          `仓库：${this.refName('warehouses', h.warehouseId, h.warehouseName)}`,
          `拣货人：${this.refName('users', h.assigneeId || h.operatorId, h.assigneeName || h.operatorName)}`
        ],
        columns: [
          { label: 'SKU' }, { label: '库位' }, { label: '批次' }, { label: '任务量', align: 'right' }, { label: '已拣', align: 'right' }
        ],
        rows: [[
          this.refName('skus', h.skuId, h.skuName),
          this.refName('locations', h.locationId, h.locationCode),
          h.batchNo || '不管理批次',
          qty(h.taskQty),
          qty(h.pickedQty)
        ]],
        summaryLines: [`本任务应拣 ${qty(h.taskQty)}，已拣 ${qty(h.pickedQty)}`],
        signLabels: ['制单', '拣货人', '复核人', '交接人']
      })
      printA4Html(body, `拣货任务单 ${h.taskNo || ''}`)
    }
  }
}
</script>

<style scoped>
.biz-link { color: #e1251b; padding: 0 4px; }
.biz-link.mute { color: #8a94a6; }
.print-box { padding: 8px 4px; }
.print-title { font-size: 16px; font-weight: 600; text-align: center; margin-bottom: 12px; }
.print-meta { display: flex; gap: 18px; font-size: 12px; color: #666; margin-bottom: 10px; }
.print-table { width: 100%; border-collapse: collapse; font-size: 12px; }
.print-table th, .print-table td { border: 1px solid #d9d9d9; padding: 6px 8px; text-align: left; }
</style>
