<template>
  <div class="v61-page">
    <div class="v61-head">
      <div>
        <h2>V6.1 冲销复核与只追加审计</h2>
        <p>冲销只能经 InventoryCoreService 产生反向流水 · 提交人与复核人不得相同 · 复核记录只追加无 deleted</p>
      </div>
      <el-button size="small" class="no-print" @click="printPage">打印(A4)</el-button>
    </div>

    <div class="kpis">
      <div class="kpi hl"><label>冲销调整单</label><b>{{ adjustTotal }}</b><small>每单一条 ADJUST 流水</small></div>
      <div class="kpi"><label>双人复核确认</label><b>{{ reviewTotal }}</b><small>dual_check = 1</small></div>
      <div class="kpi"><label>原因与证据登记</label><b>{{ reasonTotal }}</b><small>只追加留痕</small></div>
      <div class="kpi"><label>清理复核</label><b>{{ closeTotal }}</b><small>恒等式归零后闭环</small></div>
    </div>

    <el-card shadow="never" class="box no-print">
      <div class="sub-head">1. 双人制复核（F-08：提交人与复核人不得相同，冲销前必经复核）</div>
      <div class="bar">
        <el-input v-model="rv.diffId" size="small" placeholder="差异工单ID" style="width: 180px" />
        <el-input v-model="rv.reviewer" size="small" placeholder="复核人用户名(提交时指定)" style="width: 210px" />
        <el-input v-model="rv.comment" size="small" placeholder="复核意见" style="width: 220px" />
        <el-button size="small" type="primary" @click="doSubmit">提交复核</el-button>
        <el-button size="small" type="success" @click="doConfirm">复核确认(当前登录人)</el-button>
      </div>
      <div class="sub-head">2. 执行冲销（F-06 / F-07：唯一写入口 InventoryCoreService，幂等 + 条件 UPDATE）</div>
      <div class="bar">
        <el-input v-model="aj.diffId" size="small" placeholder="差异工单ID" style="width: 180px" />
        <el-select v-model="aj.direction" size="small" clearable placeholder="方向(留空自动)" style="width: 170px">
          <el-option v-for="(label, code) in ADJUST_DIRECTIONS" :key="code" :label="label" :value="code" />
        </el-select>
        <el-input v-model="aj.qty" size="small" placeholder="数量(留空自动)" style="width: 140px" />
        <el-input v-model="aj.remark" size="small" placeholder="冲销说明" style="width: 210px" />
        <el-button size="small" type="warning" @click="doAdjust">执行冲销</el-button>
        <span class="muted">仅 ADJUSTING 状态可执行，禁止直接 UPDATE 库存数量</span>
      </div>
    </el-card>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab">
        <el-tab-pane label="冲销调整单" name="adjust">
          <div class="bar no-print">
            <el-input v-model="aq.adjustNo" size="small" clearable placeholder="冲销单号" style="width: 190px" />
            <el-button size="small" type="primary" @click="loadAdjusts">查询</el-button>
            <el-button size="small" @click="resetAdjusts">重置</el-button>
          </div>
          <el-table :data="adjusts" size="mini" border v-loading="loading">
            <el-table-column prop="adjustNo" label="冲销单号" min-width="185" />
            <el-table-column prop="diffNo" label="差异工单号" min-width="185" />
            <el-table-column label="方向" width="165">
              <template slot-scope="{ row }">{{ labelOf(ADJUST_DIRECTIONS, row.direction) }}</template>
            </el-table-column>
            <el-table-column prop="qty" label="数量" width="90" class-name="num" />
            <el-table-column prop="beforeQty" label="冲销前" width="95" class-name="num" />
            <el-table-column prop="targetQty" label="目标在库" width="95" class-name="num" />
            <el-table-column prop="txnId" label="流水ID" width="110" />
            <el-table-column prop="txnNo" label="库存流水号" min-width="150" />
            <el-table-column prop="result" label="结果" width="90" />
            <el-table-column label="操作" width="80" class-name="no-print">
              <template slot-scope="{ row }"><el-button size="mini" type="text" @click="openAdjust(row)">流水详情</el-button></template>
            </el-table-column>
          </el-table>
          <div class="pager no-print"><el-pagination small layout="total,prev,pager,next" :total="adjustTotal" :current-page="aq.pageNum" :page-size="aq.pageSize" @current-change="p => { aq.pageNum = p; loadAdjusts() }" /></div>
        </el-tab-pane>

        <el-tab-pane label="只追加复核日志" name="review">
          <div class="bar no-print">
            <el-select v-model="rq.action" size="small" clearable placeholder="记录动作" style="width: 160px">
              <el-option v-for="(label, code) in REVIEW_ACTIONS" :key="code" :label="label" :value="code" />
            </el-select>
            <el-input v-model="rq.diffId" size="small" clearable placeholder="差异工单ID" style="width: 170px" />
            <el-button size="small" type="primary" @click="loadReviews">查询</el-button>
            <el-button size="small" @click="resetReviews">重置</el-button>
            <span class="muted">复核表只追加，无 deleted 列、无改删端点，查询不拼 deleted = 0</span>
          </div>
          <el-table :data="reviews" size="mini" border v-loading="loading">
            <el-table-column prop="reviewNo" label="记录号" min-width="175" />
            <el-table-column prop="diffNo" label="差异工单号" min-width="175" />
            <el-table-column label="动作" width="140">
              <template slot-scope="{ row }">{{ REVIEW_ACTIONS[row.action] || row.action }}</template>
            </el-table-column>
            <el-table-column prop="submitBy" label="提交人" width="100" />
            <el-table-column prop="reviewerBy" label="复核人" width="100" />
            <el-table-column label="双人制" width="80">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="row.dualCheck === 1 ? 'success' : 'info'">{{ row.dualCheck === 1 ? '通过' : '未校验' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="comment" label="说明" min-width="200" show-overflow-tooltip />
            <el-table-column prop="evidenceJson" label="证据" min-width="200" show-overflow-tooltip />
            <el-table-column prop="operatedAt" label="记录时间" min-width="160" />
          </el-table>
          <div class="pager no-print"><el-pagination small layout="total,prev,pager,next" :total="reviewTotal" :current-page="rq.pageNum" :page-size="rq.pageSize" @current-change="p => { rq.pageNum = p; loadReviews() }" /></div>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <el-dialog title="冲销调整单与库存流水核对" :visible.sync="detailVisible" width="760px">
      <div v-if="detail" class="snap">
        <div><b>冲销单：</b>{{ detail.adjustNo }}　<b>方向：</b>{{ labelOf(ADJUST_DIRECTIONS, detail.direction) }}　<b>数量：</b>{{ detail.qty }}</div>
        <div><b>差异工单：</b>{{ detail.diffNo }}　<b>关联库存行：</b>{{ detail.inventoryId }}　<b>幂等键：</b>{{ detail.requestId || '—' }}</div>
        <div v-if="detail.txn" class="txn">
          <b>库存流水：</b>{{ detail.txn.txnNo }}（{{ detail.txn.txnType }}）　
          qty_before={{ detail.txn.qtyBefore }}　qty_after={{ detail.txn.qtyAfter }}　qty_change={{ detail.txn.qtyChange }}　
          <el-tag size="mini" :type="identityOk ? 'success' : 'danger'">{{ identityOk ? 'qty_after - qty_before = qty_change 成立' : '流水恒等式异常' }}</el-tag>
        </div>
        <div v-else class="muted">未关联库存流水</div>
      </div>
      <div slot="footer"><el-button size="small" @click="detailVisible = false">关闭</el-button></div>
    </el-dialog>
  </div>
</template>

<script>
import {
  reviewSubmit, reviewConfirm, reviewPage, adjustExecute, adjustPage, adjustDetail,
  REVIEW_ACTIONS, ADJUST_DIRECTIONS, labelOf
} from '@/api/wms_v61'

const emptyAq = () => ({ pageNum: 1, pageSize: 10, adjustNo: '' })
const emptyRq = () => ({ pageNum: 1, pageSize: 10, action: '', diffId: '' })

export default {
  name: 'V61Adjust',
  data () {
    return {
      REVIEW_ACTIONS, ADJUST_DIRECTIONS, labelOf,
      tab: 'adjust', loading: false,
      rv: { diffId: '', reviewer: '', comment: '' },
      aj: { diffId: '', direction: '', qty: '', remark: '' },
      aq: emptyAq(), adjusts: [], adjustTotal: 0,
      rq: emptyRq(), reviews: [], reviewTotal: 0,
      reasonTotal: 0, closeTotal: 0,
      detail: null, detailVisible: false
    }
  },
  created () {
    this.loadAdjusts()
    this.loadReviews()
    this.loadActionCounts()
  },
  computed: {
    identityOk () {
      if (!this.detail || !this.detail.txn) return false
      const t = this.detail.txn
      return Number(t.qtyAfter) - Number(t.qtyBefore) === Number(t.qtyChange)
    }
  },
  methods: {
    async loadAdjusts () {
      this.loading = true
      try { const r = await adjustPage({ ...this.aq }); this.adjusts = r.records || []; this.adjustTotal = r.total || 0 } catch (e) { /* ignore */ }
      this.loading = false
    },
    resetAdjusts () { this.aq = emptyAq(); this.loadAdjusts() },
    async loadReviews () {
      this.loading = true
      try { const r = await reviewPage({ ...this.rq }); this.reviews = r.records || []; this.reviewTotal = r.total || 0 } catch (e) { /* ignore */ }
      this.loading = false
    },
    resetReviews () { this.rq = emptyRq(); this.loadReviews() },
    async loadActionCounts () {
      for (const [action, key] of [['REASON', 'reasonTotal'], ['CLOSE_CHECK', 'closeTotal']]) {
        try { const r = await reviewPage({ pageNum: 1, pageSize: 1, action }); this[key] = r.total || 0 } catch (e) { /* ignore */ }
      }
    },
    async doSubmit () {
      if (!this.rv.diffId || !this.rv.reviewer) return this.$message.warning('差异工单ID与复核人均必填')
      try {
        const r = await reviewSubmit({ diffId: this.rv.diffId, reviewer: this.rv.reviewer, comment: this.rv.comment })
        this.$message.success('已提交给 ' + r.reviewerBy + ' 复核（提交人 ' + r.submitBy + '）')
        this.loadReviews(); this.loadActionCounts()
      } catch (e) { /* ignore */ }
    },
    async doConfirm () {
      if (!this.rv.diffId) return this.$message.warning('请填写差异工单ID')
      try {
        const r = await reviewConfirm({ diffId: this.rv.diffId, comment: this.rv.comment })
        this.$message.success('双人复核通过：' + r.submitBy + ' → ' + r.reviewerBy)
        this.loadReviews()
      } catch (e) { /* ignore */ }
    },
    async doAdjust () {
      if (!this.aj.diffId) return this.$message.warning('请填写差异工单ID')
      try {
        const r = await adjustExecute({ ...this.aj })
        this.$message.success(r.direction === 'NONE'
          ? (r.note || '无需在库冲销（零库存写入）')
          : '冲销 ' + r.adjustNo + ' 已写流水 ' + r.txnNo + '，状态 ' + r.status)
        this.loadAdjusts(); this.loadReviews(); this.loadActionCounts()
      } catch (e) { /* ignore */ }
    },
    async openAdjust (row) {
      try { this.detail = await adjustDetail(row.id); this.detailVisible = true } catch (e) { /* ignore */ }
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
.box { border-radius: 8px; margin-bottom: 12px; }
.sub-head { margin: 0 0 8px; font-size: 13px; color: #475569; font-weight: 600; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.snap { font-size: 12px; line-height: 2; }
.txn { background: #fafbfe; border: 1px solid #edf0f6; border-radius: 6px; padding: 8px 10px; margin-top: 8px; }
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
