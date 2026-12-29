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

export default {
  name: 'BizPickTaskActions',
  props: { row: { type: Object, required: true } },
  data() {
    return { busy: false, printVisible: false, printData: null }
  },
  computed: {
    canConfirm() {
      return ['PENDING', 'ASSIGNED', 'DOING'].includes(this.row.status)
    }
  },
  methods: {
    statusLabel,
    qty,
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
    },
    doPrint() {
      const el = document.querySelector('.print-box')
      if (!el) return
      const w = window.open('', '_blank')
      w.document.write(el.outerHTML)
      w.document.close()
      w.print()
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
