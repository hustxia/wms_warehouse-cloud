<template>
  <span class="biz-actions">
    <el-button v-if="row.status === 'CREATED'" type="text" size="mini" class="biz-link"
               :loading="busy" @click="doExecute">执行移库</el-button>
    <span v-if="row.status === 'DONE'" class="biz-muted">已完成</span>
    <el-button type="text" size="mini" class="biz-link mute" @click="openPrint">打印</el-button>

    <el-dialog title="移库单打印" :visible.sync="printVisible" width="720px" append-to-body>
      <div v-if="printData" class="print-box">
        <div class="print-title">同仓移库单 · {{ printData.header.transferNo }}</div>
        <div class="print-meta">
          <span>仓库：{{ printData.header.warehouseId }}</span>
          <span>状态：{{ statusLabel(printData.header.status) }}</span>
          <span>操作人：{{ printData.header.operatorId || '-' }}</span>
        </div>
        <table class="print-table">
          <thead>
            <tr><th>SKU</th><th>批次</th><th>来源库位</th><th>目标库位</th><th>数量</th></tr>
          </thead>
          <tbody>
            <tr>
              <td>{{ printData.header.skuId }}</td>
              <td>{{ printData.header.batchNo || '不管理批次' }}</td>
              <td>{{ printData.header.fromLocation }}</td>
              <td>{{ printData.header.toLocation }}</td>
              <td>{{ qty(printData.header.transferQty) }}</td>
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
import { executeTransfer, printTransfer, newRequestId, statusLabel, qty } from '@/api/wms_biz'

export default {
  name: 'BizTransferActions',
  props: { row: { type: Object, required: true } },
  data() {
    return { busy: false, printVisible: false, printData: null }
  },
  methods: {
    statusLabel,
    qty,
    async doExecute() {
      try {
        await this.$confirm(
          `确认把 SKU ${this.row.skuId} 从库位 ${this.row.fromLocation} 移至 ${this.row.toLocation}，数量 ${qty(this.row.transferQty)}？将写入一出一入两条 TRANSFER 流水。`,
          '执行移库', { type: 'warning' })
      } catch (e) { return }
      this.busy = true
      try {
        const res = await executeTransfer(this.row.id, { requestId: newRequestId('transfer') })
        const d = res.data || {}
        this.$message.success(`移库完成：${d.transferNo || ''}，流水 ${d.txnCount || 0} 条${d.replayed ? '（重复请求回放）' : ''}`)
        this.$emit('done')
      } finally {
        this.busy = false
      }
    },
    async openPrint() {
      const res = await printTransfer(this.row.id)
      this.printData = res.data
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
.biz-muted { color: #8a94a6; font-size: 12px; }
.print-box { padding: 8px 4px; }
.print-title { font-size: 16px; font-weight: 600; text-align: center; margin-bottom: 12px; }
.print-meta { display: flex; gap: 18px; font-size: 12px; color: #666; margin-bottom: 10px; }
.print-table { width: 100%; border-collapse: collapse; font-size: 12px; }
.print-table th, .print-table td { border: 1px solid #d9d9d9; padding: 6px 8px; text-align: left; }
</style>
