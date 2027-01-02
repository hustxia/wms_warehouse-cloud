<template>
  <div class="v70-page">
    <div class="v70-head">
      <div>
        <h2>V7.0 经营指标与多维看板</h2>
        <p>7 项指标统一取自 wms_inventory_txn 与在库快照 · 幂等重算 · 只读统计，本版不写库存数量</p>
      </div>
      <div class="head-tag">统一口径 · A4 打印兼容</div>
    </div>

    <el-card shadow="never" class="box no-print">
      <div class="bar">
        <el-input v-model="q.statDate" size="small" clearable placeholder="统计日期(yyyy-MM-dd)" style="width: 180px" />
        <el-select v-model="q.warehouseId" size="small" clearable placeholder="仓库" style="width: 170px">
          <el-option v-for="w in warehouses" :key="w.id" :label="w.warehouseName" :value="w.id" />
        </el-select>
        <el-select v-model="q.ownerId" size="small" clearable placeholder="货主" style="width: 170px">
          <el-option v-for="o in owners" :key="o.id" :label="o.ownerName" :value="o.id" />
        </el-select>
        <el-select v-model="q.metricCode" size="small" clearable placeholder="指标编码" style="width: 210px">
          <el-option v-for="m in dict" :key="m.metricCode" :label="m.metricName + ' (' + m.metricCode + ')'" :value="m.metricCode" />
        </el-select>
        <el-button size="small" type="primary" @click="genSnapshot">生成指标快照</el-button>
        <el-button size="small" @click="loadSnapshots">查询快照</el-button>
        <el-button size="small" @click="loadDashboard">刷新看板</el-button>
        <el-button size="small" @click="loadDict">口径字典</el-button>
        <el-button size="small" type="success" @click="download('snapshot')">导出 CSV</el-button>
        <el-button size="small" @click="verifyGuard">守卫核验</el-button>
      </div>
      <div class="muted">口径只取自 wms_inventory.wms_inventory_txn 与 wms_inventory.wms_inventory，不与单据表分裂；加总指标 SUM，比率/均值指标 AVG</div>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="sub-head">多维经营看板 <small>{{ dash.statDate || '—' }} · 与快照同口径汇总</small></div>
      <div class="kpis">
        <div v-for="m in dash.metricSummary || []" :key="m.metricCode" class="kpi">
          <label>{{ m.metricName }} <span class="code">{{ m.metricCode }}</span></label>
          <b>{{ m.value }}<small>{{ m.unit }}</small></b>
          <div class="muted">{{ m.aggregation === 'SUM' ? '加总(SUM)' : '均值(AVG)' }} · {{ m.sampleCount }} 条快照</div>
        </div>
      </div>
      <div class="muted">快照 {{ dash.snapshotCount || 0 }} 条 · 库存写入 {{ dash.inventoryWrites === undefined ? 0 : dash.inventoryWrites }} · {{ dash.caliber || '—' }}</div>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="sub-head">指标快照明细 <small>按统计日期 / 仓库 / 货主 / 指标码查询；同键重算幂等</small></div>
      <el-table :data="records" size="mini" border v-loading="loading">
        <el-table-column prop="statDate" label="统计日期" width="110" />
        <el-table-column prop="warehouseId" label="仓库ID" width="90" />
        <el-table-column prop="ownerId" label="货主ID" width="90" />
        <el-table-column prop="metricCode" label="指标编码" width="200" />
        <el-table-column prop="metricValue" label="指标值" width="120" />
        <el-table-column prop="unit" label="单位" width="100" />
        <el-table-column prop="sourceFormula" label="口径公式" min-width="300" show-overflow-tooltip />
        <el-table-column prop="generatedAt" label="生成时间" width="160" />
      </el-table>
      <div class="pager no-print"><el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize" @current-change="p => { q.pageNum = p; loadSnapshots() }" /></div>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="sub-head">统一指标字典 <small>7 项指标唯一口径真源</small></div>
      <el-table :data="dict" size="mini" border>
        <el-table-column prop="metricCode" label="指标编码" width="200" />
        <el-table-column prop="metricName" label="中文名称" width="130" />
        <el-table-column prop="group" label="指标域" width="110" />
        <el-table-column prop="unit" label="单位" width="100" />
        <el-table-column prop="aggregation" label="汇总方式" width="90" />
        <el-table-column prop="sourceFormula" label="统一口径公式" min-width="320" show-overflow-tooltip />
        <el-table-column prop="description" label="说明" min-width="220" show-overflow-tooltip />
      </el-table>
    </el-card>
  </div>
</template>

<script>
import { v70Meta, metricDict, snapshotGenerate, snapshotPage, dashboard, exportCsv, guardVerify } from '@/api/wms_v70'

const emptyQ = () => ({ pageNum: 1, pageSize: 10, statDate: '', warehouseId: '', ownerId: '', metricCode: '' })

export default {
  name: 'V70Metrics',
  data () {
    return {
      q: emptyQ(), dict: [], owners: [], warehouses: [],
      records: [], total: 0, dash: {}, loading: false, guard: null
    }
  },
  created () {
    v70Meta().then(m => {
      this.dict = (m && m.metricDict) || []
      this.owners = (m && m.owners) || []
      this.warehouses = (m && m.warehouses) || []
    }).catch(() => {})
    this.loadDict()
    this.loadSnapshots()
    this.loadDashboard()
  },
  methods: {
    notify (msg, type) { this.$message && this.$message({ message: msg, type: type || 'success' }) },
    async loadDict () {
      try { const r = await metricDict({}); this.dict = r.dict || [] } catch (e) { /* ignore */ }
    },
    async loadSnapshots () {
      this.loading = true
      try { const r = await snapshotPage({ ...this.q }); this.records = r.records || []; this.total = r.total || 0 } catch (e) { /* ignore */ }
      this.loading = false
    },
    async loadDashboard () {
      try {
        const r = await dashboard({ statDate: this.q.statDate, warehouseId: this.q.warehouseId, ownerId: this.q.ownerId })
        this.dash = r || {}
      } catch (e) { /* ignore */ }
    },
    async genSnapshot () {
      try {
        const r = await snapshotGenerate({
          statDate: this.q.statDate,
          warehouseId: this.q.warehouseId || undefined,
          ownerId: this.q.ownerId || undefined
        })
        this.notify('已生成 ' + (r.generatedCount || 0) + ' 项统一指标快照（不写库存）')
        this.loadSnapshots()
        this.loadDashboard()
      } catch (e) { /* ignore */ }
    },
    async verifyGuard () {
      try {
        this.guard = await guardVerify({ mode: 'QUERY', warehouseId: this.q.warehouseId || undefined })
        this.notify('守卫核验通过：范围 ' + JSON.stringify(this.guard.warehouseScope))
      } catch (e) { /* ignore */ }
    },
    async download (type) {
      try {
        const r = await exportCsv({
          type, statDate: this.q.statDate || undefined,
          warehouseId: this.q.warehouseId || undefined, ownerId: this.q.ownerId || undefined
        })
        const blob = new Blob([r.content], { type: 'text/csv;charset=utf-8' })
        const a = document.createElement('a')
        a.href = URL.createObjectURL(blob)
        a.download = r.fileName || ('V70-' + type + '.csv')
        a.click()
        URL.revokeObjectURL(a.href)
        this.notify('只读导出 ' + (r.rowCount || 0) + ' 行 CSV')
      } catch (e) { /* ignore */ }
    }
  }
}
</script>

<style scoped>
.v70-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v70-head { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 14px; }
.v70-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v70-head p { margin: 0; font-size: 12px; color: #64748b; }
.head-tag { font-size: 11px; color: #e1251b; background: rgba(225,37,27,.09); padding: 5px 10px; border-radius: 6px; }
.box { border-radius: 8px; margin-bottom: 14px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 8px; flex-wrap: wrap; }
.sub-head { font-size: 14px; color: #1e293b; font-weight: 600; margin-bottom: 10px; }
.sub-head small { font-size: 11px; color: #94a3b8; font-weight: 400; margin-left: 10px; }
.muted { color: #94a3b8; font-size: 11px; }
.code { font-size: 10px; color: #94a3b8; font-weight: 400; }
.kpis { display: grid; grid-template-columns: repeat(auto-fit, minmax(180px, 1fr)); gap: 10px; margin-bottom: 10px; }
.kpi { background: #fafbfe; border: 1px solid #edf0f6; border-radius: 8px; padding: 10px 12px; }
.kpi label { font-size: 12px; color: #64748b; }
.kpi b { display: block; font-size: 21px; margin: 6px 0; color: #1e293b; font-variant-numeric: tabular-nums; }
.kpi small { font-size: 11px; color: #94a3b8; font-weight: 400; margin-left: 4px; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
@media print {
  @page { size: A4; margin: 12mm; }
  body, .v70-page { background: #fff !important; padding: 0 !important; }
  .no-print, .bar, .pager, .el-pagination { display: none !important; }
  .box { border: none; box-shadow: none; margin-bottom: 8px; break-inside: avoid; }
  .el-table, .el-table th, .el-table td { font-size: 10px !important; }
}
</style>
