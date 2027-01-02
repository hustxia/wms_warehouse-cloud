<template>
  <div class="v71-page">
    <div class="v71-head">
      <div>
        <h2>V7.1 健康度看板与只读导出</h2>
        <p>健康度分布（各级占比）· 补货缺口 TopN · 只读 CSV 导出（UTF-8 BOM）· 看板与导出均不改库存数量</p>
      </div>
      <div class="no-print">
        <el-button size="small" @click="doExport('health')">导出健康度 CSV</el-button>
        <el-button size="small" @click="doExport('advice')">导出补货建议 CSV</el-button>
        <el-button size="small" @click="printPage">打印(A4)</el-button>
      </div>
    </div>

    <div class="kpis">
      <div class="kpi"><label>参与统计 SKU</label><b>{{ board.skuCount || 0 }}</b><small>快照日 {{ board.snapshotDate || '—' }}</small></div>
      <div class="kpi"><label>平均健康分</label><b>{{ board.avgScore || 0 }}</b><small>0-100</small></div>
      <div class="kpi hl"><label>待确认补货建议</label><b>{{ board.newAdviceCount || 0 }}</b><small>NEW</small></div>
      <div class="kpi"><label>TopN 缺口合计</label><b>{{ board.topGapQtyTotal || 0 }}</b><small>建议补货量</small></div>
    </div>

    <el-card shadow="never" class="box">
      <div class="bar no-print">
        <el-select v-model="q.warehouseId" size="small" clearable placeholder="仓库" style="width: 170px">
          <el-option v-for="w in warehouses" :key="w.id" :label="w.warehouseName" :value="String(w.id)" />
        </el-select>
        <el-date-picker v-model="q.snapshotDate" size="small" type="date" value-format="yyyy-MM-dd" placeholder="快照日(空=最近)" style="width: 170px" />
        <el-select v-model="q.topN" size="small" style="width: 130px">
          <el-option label="Top 5" :value="5" /><el-option label="Top 10" :value="10" /><el-option label="Top 20" :value="20" />
        </el-select>
        <el-button size="small" type="primary" @click="loadBoard">刷新看板</el-button>
        <span class="muted" v-if="csvInfo">{{ csvInfo }}</span>
      </div>
      <div class="muted">口径：{{ board.caliber || '—' }}</div>
    </el-card>

    <div class="grid">
      <el-card shadow="never" class="inner">
        <div class="sub-head">健康度分布（各级占比）</div>
        <el-table :data="board.distribution || []" size="mini" border>
          <el-table-column label="等级" width="110">
            <template slot-scope="{ row }">
              <el-tag size="mini" :type="GRADES[row.grade] ? GRADES[row.grade].type : 'info'">{{ row.gradeLabel || row.grade }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="skuCount" label="SKU 数" width="90" class-name="num" />
          <el-table-column label="占比" min-width="180">
            <template slot-scope="{ row }">
              <el-progress :percentage="Number(row.ratio)" :stroke-width="10" :show-text="false" />
              <span class="muted">{{ row.ratio }}%</span>
            </template>
          </el-table-column>
          <el-table-column prop="avgScore" label="平均分" width="90" class-name="num" />
        </el-table>
      </el-card>

      <el-card shadow="never" class="inner">
        <div class="sub-head">补货缺口 Top{{ board.topN || q.topN }}（待确认 NEW）</div>
        <el-table :data="board.topGaps || []" size="mini" border>
          <el-table-column prop="adviceNo" label="建议单号" min-width="175" />
          <el-table-column prop="warehouseId" label="仓库" width="70" />
          <el-table-column prop="skuCode" label="SKU" width="110" />
          <el-table-column prop="availableQty" label="可用量" width="85" class-name="num" />
          <el-table-column prop="safetyStock" label="安全库存" width="95" class-name="num" />
          <el-table-column prop="suggestQty" label="建议补货量" width="105" class-name="num" />
          <el-table-column label="来源" width="120">
            <template slot-scope="{ row }">{{ SOURCES[row.source] || row.source }}</template>
          </el-table-column>
        </el-table>
      </el-card>
    </div>
  </div>
</template>

<script>
import request from '@/utils/request'

/** V7.1 健康度看板与只读导出（F-05）：只读端点，不写库存数量。 */
const BASE = '/api/demo'
const unwrap = (p) => Promise.resolve(p).then((r) => (r && r.data) || r)
const post = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'post', data }))
const get = (url, params) => unwrap(request({ url: BASE + url, method: 'get', params }))

const GRADES = {
  HEALTHY: { label: '健康', type: 'success' },
  WATCH: { label: '需关注', type: 'warning' },
  RISK: { label: '风险', type: 'danger' }
}
const SOURCES = { SCORE: '健康度评分驱动', SHORTAGE: '安全库存缺口' }

export default {
  name: 'V71InventoryBoard',
  data () {
    return {
      GRADES, SOURCES,
      q: { warehouseId: '', snapshotDate: '', topN: 10 },
      board: {}, warehouses: [], csvInfo: '', loading: false
    }
  },
  created () {
    this.loadMeta()
    this.loadBoard()
  },
  methods: {
    async loadMeta () {
      try {
        const m = await get('/wms_inventory/v71/meta')
        this.warehouses = m.warehouses || []
      } catch (e) { /* ignore */ }
    },
    async loadBoard () {
      this.loading = true
      try {
        this.board = await post('/wms_inventory/v71/board/dashboard', {
          warehouseId: this.q.warehouseId, snapshotDate: this.q.snapshotDate, topN: this.q.topN
        })
      } catch (e) { /* ignore */ }
      this.loading = false
    },
    async doExport (type) {
      try {
        const r = await post('/wms_inventory/v71/export/csv', {
          type, warehouseId: this.q.warehouseId, snapshotDate: this.q.snapshotDate
        })
        this.csvInfo = r.fileName + '（' + r.rowCount + ' 行 / ' + r.charset + '）'
        const blob = new Blob([r.csv || ''], { type: r.contentType || 'text/csv;charset=UTF-8' })
        const a = document.createElement('a')
        a.href = URL.createObjectURL(blob)
        a.download = r.fileName || ('v71-inventory-' + type + '.csv')
        a.click()
        URL.revokeObjectURL(a.href)
        this.$message.success('只读 CSV 已导出：' + this.csvInfo)
      } catch (e) { /* ignore */ }
    },
    printPage () { window.print() }
  }
}
</script>

<style scoped>
.v71-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v71-head { margin-bottom: 14px; display: flex; justify-content: space-between; align-items: flex-start; }
.v71-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v71-head p { margin: 0; font-size: 12px; color: #64748b; }
.kpis { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; margin-bottom: 14px; }
.kpi { background: #fff; border: 1px solid #edf0f6; border-radius: 8px; padding: 12px 14px; }
.kpi label { font-size: 12px; color: #94a3b8; }
.kpi b { display: block; font-size: 22px; margin-top: 6px; color: #1e293b; font-variant-numeric: tabular-nums; }
.kpi.hl b { color: #e1251b; }
.kpi small { color: #94a3b8; font-size: 11px; margin-left: 4px; font-weight: 400; }
.box, .inner { border-radius: 8px; margin-bottom: 12px; }
.grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 12px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; line-height: 1.8; }
.sub-head { margin: 0 0 8px; font-size: 13px; color: #475569; font-weight: 600; }
.num { font-variant-numeric: tabular-nums; }
@media print { .no-print { display: none; } }
</style>
