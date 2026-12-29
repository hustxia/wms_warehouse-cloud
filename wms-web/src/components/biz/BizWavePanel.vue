<template>
  <div class="wave-panel">
    <div class="wave-row">
      <span class="wave-label">波次合并</span>
      <el-input v-model.number="warehouseId" size="small" placeholder="仓库ID" style="width: 120px" />
      <el-input v-model="carrier" size="small" placeholder="承运商（可选）" clearable style="width: 160px" />
      <el-button type="primary" size="small" :loading="busy" @click="doGenerate">合并已分配出库单</el-button>
      <span class="wave-hint">按仓库（可选承运商）把「已分配」出库单合并为 1 个波次，并按分配切片拆拣货任务</span>
    </div>

    <el-dialog title="波次生成结果" :visible.sync="visible" width="460px" append-to-body>
      <div v-if="result" class="wave-result">
        <div><span class="k">波次号</span><span class="v">{{ result.waveNo }}</span></div>
        <div><span class="k">合并出库单</span><span class="v">{{ result.orderCount }} 张</span></div>
        <div><span class="k">生成拣货任务</span><span class="v">{{ result.taskCount }} 条</span></div>
        <div class="tip">请到「拣货任务」页确认任务，确认后才会扣减在库量。</div>
      </div>
      <div slot="footer">
        <el-button size="small" type="primary" @click="visible = false">知道了</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import { generateWave, newRequestId } from '@/api/wms_biz'

export default {
  name: 'BizWavePanel',
  data() {
    return { warehouseId: undefined, carrier: '', busy: false, visible: false, result: null }
  },
  methods: {
    async doGenerate() {
      if (!this.warehouseId) {
        this.$message.warning('请填写仓库ID')
        return
      }
      this.busy = true
      try {
        const res = await generateWave({
          warehouseId: this.warehouseId,
          carrier: this.carrier || undefined,
          requestId: newRequestId('wave')
        })
        this.result = res.data || {}
        this.visible = true
        this.$emit('done')
      } finally {
        this.busy = false
      }
    }
  }
}
</script>

<style scoped>
.wave-panel { margin-bottom: 12px; }
.wave-row { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.wave-label { font-size: 13px; font-weight: 600; color: #303133; }
.wave-hint { font-size: 12px; color: #8a94a6; }
.wave-result .k { display: inline-block; width: 110px; color: #666; font-size: 13px; }
.wave-result .v { font-weight: 600; font-size: 13px; }
.wave-result > div { margin-bottom: 8px; }
.wave-result .tip { color: #8a94a6; font-size: 12px; margin-top: 8px; }
</style>
