<template>
  <div class="v61-page">
    <div class="v61-head">
      <div>
        <h2>V6.1 对账任务与在库快照</h2>
        <p>四维恒等式 on_hand = Σ qty_change · 可用量 qty_available = on_hand - allocated - locked · 快照可追溯</p>
      </div>
      <el-button size="small" class="no-print" @click="printPage">打印(A4)</el-button>
    </div>

    <div class="kpis">
      <div class="kpi hl"><label>对账任务数</label><b>{{ runTotal }}</b><small>按仓库/货主/批次范围</small></div>
      <div class="kpi"><label>累计差异工单</label><b>{{ diffTotal }}</b><small>四维归集发现</small></div>
      <div class="kpi"><label>待闭环差异</label><b>{{ openTotal }}</b><small>DETECTED~REVIEWED</small></div>
      <div class="kpi"><label>在库快照行</label><b>{{ snapTotal }}</b><small>采集时间可回溯</small></div>
    </div>

    <el-card shadow="never" class="box no-print">
      <div class="sub-head">1. 发起差异扫描（F-03）</div>
      <div class="bar">
        <el-select v-model="scan.warehouseId" size="small" clearable placeholder="范围仓库" style="width: 150px">
          <el-option v-for="w in warehouses" :key="w.id" :label="w.warehouseName" :value="w.id" />
        </el-select>
        <el-select v-model="scan.ownerId" size="small" clearable placeholder="范围货主" style="width: 150px">
          <el-option v-for="o in owners" :key="o.id" :label="o.ownerName" :value="o.id" />
        </el-select>
        <el-input v-model="scan.batchNo" size="small" clearable placeholder="范围批次号" style="width: 170px" />
        <el-input v-model="scan.remark" size="small" clearable placeholder="任务说明" style="width: 200px" />
        <el-button size="small" type="primary" @click="doScan">发起差异扫描</el-button>
      </div>
      <div class="sub-head">2. 独立采集在库快照（F-02）</div>
      <div class="bar">
        <el-select v-model="snap.warehouseId" size="small" clearable placeholder="范围仓库" style="width: 150px">
          <el-option v-for="w in warehouses" :key="w.id" :label="w.warehouseName" :value="w.id" />
        </el-select>
        <el-select v-model="snap.ownerId" size="small" clearable placeholder="范围货主" style="width: 150px">
          <el-option v-for="o in owners" :key="o.id" :label="o.ownerName" :value="o.id" />
        </el-select>
        <el-input v-model="snap.batchNo" size="small" clearable placeholder="范围批次号" style="width: 170px" />
        <el-button size="small" type="success" @click="doCapture">采集在库快照</el-button>
        <span class="muted">扫描前自动留存上一份快照作为可用量漂移基线</span>
      </div>
    </el-card>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab">
        <el-tab-pane label="对账任务" name="run">
          <div class="bar no-print">
            <el-input v-model="q.runNo" size="small" clearable placeholder="任务编号" style="width: 190px" />
            <el-select v-model="q.status" size="small" clearable placeholder="任务状态" style="width: 130px">
              <el-option v-for="(v, k) in RUN_STATUS" :key="k" :label="v.label" :value="k" />
            </el-select>
            <el-button size="small" type="primary" @click="loadRuns">查询</el-button>
            <el-button size="small" @click="resetRuns">重置</el-button>
          </div>
          <el-table :data="runs" size="mini" border v-loading="loading">
            <el-table-column prop="runNo" label="任务编号" min-width="190" />
            <el-table-column label="范围仓库" width="110">
              <template slot-scope="{ row }">{{ row.warehouseId || '全部' }}</template>
            </el-table-column>
            <el-table-column label="范围货主" width="110">
              <template slot-scope="{ row }">{{ row.ownerId || '全部' }}</template>
            </el-table-column>
            <el-table-column prop="batchNo" label="批次范围" min-width="140">
              <template slot-scope="{ row }">{{ row.batchNo || '全部' }}</template>
            </el-table-column>
            <el-table-column prop="scanTime" label="扫描时间" min-width="160" />
            <el-table-column label="核查分组" width="95"><template slot-scope="{ row }">{{ row.totalChecked }}</template></el-table-column>
            <el-table-column label="差异数" width="85"><template slot-scope="{ row }">{{ row.diffCount }}</template></el-table-column>
            <el-table-column label="快照行数" width="95"><template slot-scope="{ row }">{{ row.snapshotCount }}</template></el-table-column>
            <el-table-column label="状态" width="110">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="typeOf(RUN_STATUS, row.status)">{{ labelOf(RUN_STATUS, row.status) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="90" class-name="no-print">
              <template slot-scope="{ row }"><el-button size="mini" type="text" @click="openRun(row)">详情</el-button></template>
            </el-table-column>
          </el-table>
          <div class="pager no-print"><el-pagination small layout="total,prev,pager,next" :total="runTotal" :current-page="q.pageNum" :page-size="q.pageSize" @current-change="p => { q.pageNum = p; loadRuns() }" /></div>
        </el-tab-pane>

        <el-tab-pane label="在库快照" name="snap">
          <div class="bar no-print">
            <el-input v-model="sq.snapshotNo" size="small" clearable placeholder="快照批次号" style="width: 200px" />
            <el-button size="small" type="primary" @click="loadSnaps">查询</el-button>
            <el-button size="small" @click="resetSnaps">重置</el-button>
          </div>
          <el-table :data="snaps" size="mini" border v-loading="loading">
            <el-table-column prop="snapshotNo" label="快照批次" min-width="190" />
            <el-table-column prop="warehouseId" label="仓库" width="85" />
            <el-table-column prop="ownerId" label="货主" width="85" />
            <el-table-column prop="skuId" label="SKU" width="85" />
            <el-table-column prop="locationId" label="库位" width="85" />
            <el-table-column prop="batchNo" label="批次" min-width="140" />
            <el-table-column prop="onHand" label="在库量" width="95" class-name="num" />
            <el-table-column prop="allocated" label="已分配" width="95" class-name="num" />
            <el-table-column prop="locked" label="锁定" width="90" class-name="num" />
            <el-table-column prop="available" label="可用量" width="95" class-name="num" />
            <el-table-column prop="capturedAt" label="采集时间" min-width="160" />
          </el-table>
          <div class="pager no-print"><el-pagination small layout="total,prev,pager,next" :total="snapTotal" :current-page="sq.pageNum" :page-size="sq.pageSize" @current-change="p => { sq.pageNum = p; loadSnaps() }" /></div>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <el-dialog title="对账任务详情" :visible.sync="detailVisible" width="820px">
      <div v-if="detail" class="snap">
        <div><b>任务编号：</b>{{ detail.runNo }}　<b>状态：</b>{{ labelOf(RUN_STATUS, detail.status) }}　<b>扫描时间：</b>{{ detail.scanTime }}</div>
        <div><b>核查分组：</b>{{ detail.totalChecked }}　<b>差异数：</b>{{ detail.diffCount }}　<b>快照行数：</b>{{ detail.snapshotCount }}</div>
        <div class="sub-head">差异明细（{{ (detail.diffs || []).length }} 条）</div>
        <el-table :data="detail.diffs || []" size="mini" border>
          <el-table-column prop="diffNo" label="工单号" min-width="180" />
          <el-table-column label="差异类型" min-width="170">
            <template slot-scope="{ row }">{{ labelOf(DIFF_TYPES, row.diffType) }}</template>
          </el-table-column>
          <el-table-column prop="onHand" label="on_hand" width="95" />
          <el-table-column prop="txnSum" label="txn_sum" width="95" />
          <el-table-column prop="availDiff" label="avail_diff" width="100" />
          <el-table-column label="状态" width="110">
            <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(DIFF_STATUS, row.status)">{{ labelOf(DIFF_STATUS, row.status) }}</el-tag></template>
          </el-table-column>
        </el-table>
      </div>
      <div slot="footer"><el-button size="small" @click="detailVisible = false">关闭</el-button></div>
    </el-dialog>
  </div>
</template>

<script>
import {
  v61Meta, runScan, runPage, runDetail, snapshotCapture, snapshotPage, diffPage,
  DIFF_STATUS, RUN_STATUS, DIFF_TYPES, labelOf, typeOf
} from '@/api/wms_v61'

const emptyRunQ = () => ({ pageNum: 1, pageSize: 10, runNo: '', status: '' })
const emptySnapQ = () => ({ pageNum: 1, pageSize: 10, snapshotNo: '' })

export default {
  name: 'V61Run',
  data () {
    return {
      DIFF_STATUS, RUN_STATUS, DIFF_TYPES, labelOf, typeOf,
      tab: 'run', loading: false, owners: [], warehouses: [],
      scan: { warehouseId: '', ownerId: '', batchNo: '', remark: '' },
      snap: { warehouseId: '', ownerId: '', batchNo: '' },
      q: emptyRunQ(), runs: [], runTotal: 0,
      sq: emptySnapQ(), snaps: [], snapTotal: 0,
      diffTotal: 0, openTotal: 0, detail: null, detailVisible: false
    }
  },
  created () { this.boot() },
  methods: {
    async boot () {
      try {
        const m = await v61Meta()
        this.owners = (m && m.owners) || []
        this.warehouses = (m && m.warehouses) || []
      } catch (e) { /* 静默降级，不阻断页面 */ }
      this.loadRuns()
      this.loadSnaps()
      this.loadSummary()
    },
    async loadRuns () {
      this.loading = true
      try { const r = await runPage({ ...this.q }); this.runs = r.records || []; this.runTotal = r.total || 0 } catch (e) { /* ignore */ }
      this.loading = false
    },
    resetRuns () { this.q = emptyRunQ(); this.loadRuns() },
    async loadSnaps () {
      this.loading = true
      try { const r = await snapshotPage({ ...this.sq }); this.snaps = r.records || []; this.snapTotal = r.total || 0 } catch (e) { /* ignore */ }
      this.loading = false
    },
    resetSnaps () { this.sq = emptySnapQ(); this.loadSnaps() },
    async loadSummary () {
      try {
        const all = await diffPage({ pageNum: 1, pageSize: 1 })
        this.diffTotal = all.total || 0
        const open = await diffPage({ pageNum: 1, pageSize: 1, status: 'DETECTED' })
        const analyzed = await diffPage({ pageNum: 1, pageSize: 1, status: 'ANALYZED' })
        const adjusting = await diffPage({ pageNum: 1, pageSize: 1, status: 'ADJUSTING' })
        const reviewed = await diffPage({ pageNum: 1, pageSize: 1, status: 'REVIEWED' })
        this.openTotal = (open.total || 0) + (analyzed.total || 0) + (adjusting.total || 0) + (reviewed.total || 0)
      } catch (e) { /* ignore */ }
    },
    async doScan () {
      try {
        const r = await runScan({ ...this.scan })
        this.$message.success('扫描完成：核查 ' + r.totalChecked + ' 组，发现 ' + r.diffCount + ' 条差异')
        this.loadRuns(); this.loadSnaps(); this.loadSummary()
      } catch (e) { /* ignore */ }
    },
    async doCapture () {
      try {
        const r = await snapshotCapture({ ...this.snap })
        this.$message.success('快照 ' + r.snapshotNo + ' 已采集 ' + r.captured + ' 行')
        this.loadSnaps()
      } catch (e) { /* ignore */ }
    },
    async openRun (row) {
      try { this.detail = await runDetail(row.id); this.detailVisible = true } catch (e) { /* ignore */ }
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
.sub-head { margin: 0 0 8px; font-size: 13px; color: #475569; font-weight: 600; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.snap { font-size: 12px; line-height: 2; }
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
