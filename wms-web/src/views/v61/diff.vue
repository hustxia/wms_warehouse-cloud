<template>
  <div class="v61-page">
    <div class="v61-head">
      <div>
        <h2>V6.1 差异工单闭环</h2>
        <p>DETECTED → ANALYZED → ADJUSTING → REVIEWED → CLOSED · 已发现差异 / 已分析定因 / 冲销执行中 / 冲销已复核 / 差异已闭环 · 原因证据只追加 · 趋势汇总与只读 CSV 导出</p>
      </div>
      <div class="no-print">
        <el-button size="small" @click="doExport">导出 CSV(只读)</el-button>
        <el-button size="small" @click="printPage">打印(A4)</el-button>
      </div>
    </div>

    <div class="kpis">
      <div class="kpi hl"><label>差异工单总数</label><b>{{ total }}</b><small>按当前范围</small></div>
      <div class="kpi"><label>已发现差异</label><b>{{ statusCount.DETECTED || 0 }}</b><small>待分析定因</small></div>
      <div class="kpi"><label>冲销执行中</label><b>{{ statusCount.ADJUSTING || 0 }}</b><small>必经双人复核</small></div>
      <div class="kpi"><label>已闭环</label><b>{{ statusCount.CLOSED || 0 }}</b><small>清理复核通过</small></div>
    </div>

    <el-card shadow="never" class="box">
      <div class="bar no-print">
        <el-input v-model="q.diffNo" size="small" clearable placeholder="工单号" style="width: 185px" />
        <el-input v-model="q.runNo" size="small" clearable placeholder="对账任务号" style="width: 185px" />
        <el-select v-model="q.status" size="small" clearable placeholder="工单状态" style="width: 140px">
          <el-option v-for="(v, k) in DIFF_STATUS" :key="k" :label="v.label" :value="k" />
        </el-select>
        <el-select v-model="q.diffType" size="small" clearable placeholder="差异类型" style="width: 210px">
          <el-option v-for="(v, k) in DIFF_TYPES" :key="k" :label="v.label" :value="k" />
        </el-select>
        <el-button size="small" type="primary" @click="load">查询</el-button>
        <el-button size="small" @click="reset">重置</el-button>
      </div>
      <el-table :data="records" size="mini" border v-loading="loading">
        <el-table-column prop="diffNo" label="差异工单号" min-width="180" />
        <el-table-column prop="runNo" label="对账任务号" min-width="175" />
        <el-table-column label="仓库/货主/SKU/库位" min-width="200">
          <template slot-scope="{ row }">{{ row.warehouseId }} / {{ row.ownerId }} / {{ row.skuId }} / {{ row.locationId }}</template>
        </el-table-column>
        <el-table-column prop="onHand" label="on_hand" width="90" class-name="num" />
        <el-table-column prop="txnSum" label="txn_sum" width="90" class-name="num" />
        <el-table-column prop="availDiff" label="avail_diff" width="95" class-name="num" />
        <el-table-column label="差异类型" min-width="180">
          <template slot-scope="{ row }">{{ labelOf(DIFF_TYPES, row.diffType) }}</template>
        </el-table-column>
        <el-table-column label="原因分类" min-width="160">
          <template slot-scope="{ row }">{{ REASON_CODES[row.reasonCode] || '未登记' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(DIFF_STATUS, row.status)">{{ labelOf(DIFF_STATUS, row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="adjustNo" label="冲销单号" min-width="170">
          <template slot-scope="{ row }">{{ row.adjustNo || '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="290" class-name="no-print">
          <template slot-scope="{ row }">
            <el-button v-if="row.status === 'DETECTED'" size="mini" type="text" @click="transition(row, 'ANALYZED')">分析定因</el-button>
            <el-button v-if="row.status === 'DETECTED' || row.status === 'ANALYZED'" size="mini" type="text" @click="openReason(row)">原因证据</el-button>
            <el-button v-if="row.status === 'ANALYZED'" size="mini" type="text" @click="transition(row, 'ADJUSTING')">进入冲销</el-button>
            <el-button v-if="row.status === 'REVIEWED'" size="mini" type="text" @click="doClose(row)">清理复核闭环</el-button>
            <el-button size="mini" type="text" @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager no-print"><el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize" @current-change="p => { q.pageNum = p; load() }" /></div>
    </el-card>

    <div class="grid no-print">
      <el-card shadow="never" class="inner">
        <div class="sub-head">差异趋势（F-09）</div>
        <div class="bar">
          <el-select v-model="trendDays" size="small" style="width: 130px">
            <el-option label="近 7 天" :value="7" /><el-option label="近 30 天" :value="30" /><el-option label="全部" :value="0" />
          </el-select>
          <el-button size="small" @click="loadTrend">刷新趋势</el-button>
        </div>
        <el-tag v-for="t in byType" :key="t.diffType + t.status" size="mini" class="chip">
          {{ labelOf(DIFF_TYPES, t.diffType) }} · {{ labelOf(DIFF_STATUS, t.status) }}：{{ t.diffCount }}
        </el-tag>
      </el-card>
      <el-card shadow="never" class="inner">
        <div class="sub-head">仓库 / 货主汇总（F-09）</div>
        <div class="muted">仓库：{{ byWarehouse.map(x => x.warehouseId + '(' + x.diffCount + '/' + x.closedCount + ')').join('，') || '—' }}</div>
        <div class="muted">货主：{{ byOwner.map(x => x.ownerId + '(' + x.diffCount + '/' + x.closedCount + ')').join('，') || '—' }}</div>
      </el-card>
    </div>

    <!-- 原因分类与证据登记（只追加） -->
    <el-dialog title="差异原因分类与证据登记（只追加）" :visible.sync="reasonVisible" width="640px">
      <el-form size="small" label-width="110px" v-if="current">
        <el-form-item label="工单号"><el-input :value="current.diffNo" readonly /></el-form-item>
        <el-form-item label="原因分类">
          <el-select v-model="rf.reasonCode" style="width: 100%">
            <el-option v-for="(label, code) in REASON_CODES" :key="code" :label="label" :value="code" />
          </el-select>
        </el-form-item>
        <el-form-item label="原因说明"><el-input v-model="rf.reason" placeholder="中文原因说明" /></el-form-item>
        <el-form-item label="证据 JSON"><el-input v-model="rf.evidence" placeholder="证据 JSON" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="reasonVisible = false">取消</el-button>
        <el-button size="small" type="primary" @click="submitReason">登记并追加留痕</el-button>
      </div>
    </el-dialog>

    <!-- 工单详情 -->
    <el-dialog title="差异工单详情与只追加复核轨迹" :visible.sync="detailVisible" width="820px">
      <div v-if="detail" class="snap">
        <div><b>工单：</b>{{ detail.diffNo }}　<b>状态：</b>{{ labelOf(DIFF_STATUS, detail.status) }}　<b>类型：</b>{{ labelOf(DIFF_TYPES, detail.diffType) }}</div>
        <div><b>四维：</b>{{ detail.warehouseId }} / {{ detail.ownerId }} / {{ detail.skuId }} / {{ detail.locationId }}　<b>原因：</b>{{ REASON_CODES[detail.reasonCode] || '未登记' }} {{ detail.reason || '' }}</div>
        <div class="sub-head">只追加复核 / 证据记录（{{ (detail.reviews || []).length }} 条，无 deleted 列）</div>
        <el-table :data="detail.reviews || []" size="mini" border>
          <el-table-column prop="reviewNo" label="记录号" min-width="170" />
          <el-table-column label="动作" width="130">
            <template slot-scope="{ row }">{{ REVIEW_ACTIONS[row.action] || row.action }}</template>
          </el-table-column>
          <el-table-column prop="submitBy" label="提交人" width="100" />
          <el-table-column prop="reviewerBy" label="复核人" width="100" />
          <el-table-column label="双人制" width="80">
            <template slot-scope="{ row }">{{ row.dualCheck === 1 ? '通过' : '—' }}</template>
          </el-table-column>
          <el-table-column prop="comment" label="说明" min-width="180" show-overflow-tooltip />
        </el-table>
        <div class="sub-head">冲销调整单（{{ (detail.adjusts || []).length }} 条）</div>
        <el-table :data="detail.adjusts || []" size="mini" border>
          <el-table-column prop="adjustNo" label="冲销单号" min-width="170" />
          <el-table-column label="方向" width="160">
            <template slot-scope="{ row }">{{ labelOf(ADJUST_DIRECTIONS, row.direction) }}</template>
          </el-table-column>
          <el-table-column prop="qty" label="数量" width="90" />
          <el-table-column prop="txnNo" label="库存流水号" min-width="150" />
          <el-table-column prop="result" label="结果" width="90" />
        </el-table>
      </div>
      <div slot="footer"><el-button size="small" @click="detailVisible = false">关闭</el-button></div>
    </el-dialog>
  </div>
</template>

<script>
import {
  diffPage, diffDetail, diffTransition, diffReason, diffClose,
  statsTrend, statsSummary, exportDiffCsv,
  DIFF_STATUS, DIFF_TYPES, REASON_CODES, REVIEW_ACTIONS, ADJUST_DIRECTIONS, labelOf, typeOf
} from '@/api/wms_v61'

const emptyQ = () => ({ pageNum: 1, pageSize: 10, diffNo: '', runNo: '', status: '', diffType: '' })

export default {
  name: 'V61Diff',
  data () {
    return {
      DIFF_STATUS, DIFF_TYPES, REASON_CODES, REVIEW_ACTIONS, ADJUST_DIRECTIONS, labelOf, typeOf,
      q: emptyQ(), records: [], total: 0, loading: false,
      statusCount: {}, trendDays: 7, byDay: [], byType: [], byWarehouse: [], byOwner: [],
      current: null, reasonVisible: false, rf: { reasonCode: 'ON_HAND_TAMPER', reason: '', evidence: '' },
      detail: null, detailVisible: false, csvInfo: ''
    }
  },
  created () {
    this.load()
    this.loadTrend()
    this.loadSummary()
  },
  methods: {
    async load () {
      this.loading = true
      try {
        const r = await diffPage({ ...this.q })
        this.records = r.records || []
        this.total = r.total || 0
      } catch (e) { /* ignore */ }
      this.loading = false
      this.loadStatusCount()
    },
    async loadStatusCount () {
      const counts = {}
      for (const k of Object.keys(DIFF_STATUS)) {
        try { const r = await diffPage({ pageNum: 1, pageSize: 1, status: k }); counts[k] = r.total || 0 } catch (e) { counts[k] = 0 }
      }
      this.statusCount = counts
    },
    reset () { this.q = emptyQ(); this.load() },
    async transition (row, target) {
      try {
        await diffTransition({ diffId: row.id, targetStatus: target })
        this.$message.success('状态已跃迁为「' + labelOf(DIFF_STATUS, target) + '」')
        this.load()
      } catch (e) { /* ignore */ }
    },
    openReason (row) {
      this.current = row
      this.rf = { reasonCode: row.reasonCode || 'ON_HAND_TAMPER', reason: row.reason || '', evidence: row.evidenceJson || '' }
      this.reasonVisible = true
    },
    async submitReason () {
      const f = this.rf
      if (!f.reason || !f.evidence) return this.$message.warning('原因说明与证据 JSON 均必填')
      try {
        await diffReason({ diffId: this.current.id, reasonCode: f.reasonCode, reason: f.reason, evidence: f.evidence })
        this.$message.success('原因与证据已只追加登记')
        this.reasonVisible = false
        this.load()
      } catch (e) { /* ignore */ }
    },
    async doClose (row) {
      try {
        const r = await diffClose({ diffId: row.id, comment: '清理复核：恒等式归零，流水合法' })
        this.$message.success(r.diffNo + ' 已清理复核闭环')
        this.load()
      } catch (e) { /* ignore */ }
    },
    async openDetail (row) {
      try { this.detail = await diffDetail(row.id); this.detailVisible = true } catch (e) { /* ignore */ }
    },
    async loadTrend () {
      try {
        const r = await statsTrend({ days: this.trendDays })
        this.byDay = r.byDay || []
        this.byType = r.byType || []
      } catch (e) { /* ignore */ }
    },
    async loadSummary () {
      try {
        const r = await statsSummary({})
        this.byWarehouse = r.byWarehouse || []
        this.byOwner = r.byOwner || []
      } catch (e) { /* ignore */ }
    },
    async doExport () {
      try {
        const r = await exportDiffCsv({ status: this.q.status, diffType: this.q.diffType })
        this.csvInfo = r.fileName + '（' + r.rowCount + ' 行）'
        const blob = new Blob([r.csv || ''], { type: r.contentType || 'text/csv;charset=UTF-8' })
        const a = document.createElement('a')
        a.href = URL.createObjectURL(blob)
        a.download = r.fileName || 'v61-reconcile-diff.csv'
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
.v61-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v61-head { margin-bottom: 14px; display: flex; justify-content: space-between; align-items: flex-start; }
.v61-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v61-head p { margin: 0; font-size: 12px; color: #64748b; }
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
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.snap { font-size: 12px; line-height: 2; }
.chip { margin: 3px 6px 3px 0; }
.num { font-variant-numeric: tabular-nums; }
@media print {
  .v61-page { padding: 0; background: #fff; }
  .no-print, .el-pagination, .el-dialog__footer { display: none !important; }
  .box { border: none; margin-bottom: 6px; }
  .kpis { grid-template-columns: repeat(4, 1fr); gap: 6px; }
  .kpi { padding: 6px 8px; border: 1px solid #d1d5db; }
  table { font-size: 10px; }
  th, td { padding: 4px 5px !important; }
  thead { display: table-header-group; }
  tr { page-break-inside: avoid; }
  @page { size: A4 landscape; margin: 10mm; }
}
</style>
