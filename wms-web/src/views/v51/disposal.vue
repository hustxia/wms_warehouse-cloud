<template>
  <div class="v51-page">
    <div class="v51-head">
      <div>
        <h2>V5.1 逆向处置与追溯</h2>
        <p>报废 SCRAP_OUT / 换货出库 EXCHANGE_OUT，均经库存唯一入口并写流水；按 RMA、原出库单或批次号串联全链路，按原因码汇总退货</p>
      </div>
      <el-button type="primary" size="small" icon="el-icon-plus" @click="openCreate">新建报废 / 换货处置</el-button>
    </div>

    <div class="kpis">
      <div class="kpi"><label>退货计划总量</label><b>{{ summary.totalQty }}</b></div>
      <div class="kpi"><label>原因码种类</label><b>{{ summary.totalRequests }}</b></div>
      <div class="kpi"><label>处置单总数</label><b>{{ disposalTotal }}</b></div>
      <div class="kpi hl"><label>已处置数量</label><b>{{ summary.disposedQty }}</b></div>
    </div>

    <el-card shadow="never" class="box">
      <div class="sub-head">逆向处置单</div>
      <el-form :inline="true" size="small" class="filter">
        <el-form-item label="处置单号"><el-input v-model="q.disposalNo" placeholder="RD..." clearable style="width: 170px" /></el-form-item>
        <el-form-item label="处置类型">
          <el-select v-model="q.disposalType" clearable placeholder="全部" style="width: 140px">
            <el-option v-for="t in disposalTypes" :key="t.value" :label="t.label" :value="t.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="货主">
          <el-select v-model="q.ownerId" clearable placeholder="全部货主" style="width: 150px">
            <el-option v-for="o in meta.owners" :key="o.id" :label="o.ownerName || o.ownerCode" :value="String(o.id)" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="load(1)">查询</el-button>
          <el-button @click="resetQuery">重置</el-button>
        </el-form-item>
      </el-form>
      <el-table :data="rows" size="mini" border v-loading="loading">
        <el-table-column prop="disposalNo" label="处置单号" min-width="185" />
        <el-table-column prop="receiptNo" label="退货收货单号" min-width="185" />
        <el-table-column prop="ownerName" label="货主" width="120" show-overflow-tooltip />
        <el-table-column label="类型" width="90">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="(disposalTypeTag[row.disposalType] || {}).type || 'info'">
              {{ (disposalTypeTag[row.disposalType] || {}).label || row.disposalType }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="SKU / 批次" min-width="150">
          <template slot-scope="{ row }">
            <div>{{ row.skuCode || row.skuId }} {{ row.skuName || '' }}</div>
            <div class="muted">{{ row.batchNo || '—' }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="qty" label="数量" width="80" align="right" />
        <el-table-column prop="locationCode" label="扣减库位" width="110" />
        <el-table-column prop="txnType" label="库存流水" width="110" />
        <el-table-column prop="reason" label="处置说明" min-width="160" show-overflow-tooltip />
        <el-table-column prop="createTime" label="处置时间" min-width="150" />
      </el-table>
      <div class="pager">
        <el-pagination small layout="total, prev, pager, next" :total="disposalTotal" :page-size="q.pageSize"
          :current-page="q.pageNum" @current-change="load" />
      </div>
    </el-card>

    <div class="two-col">
      <el-card shadow="never" class="box">
        <div class="sub-head">逆向全链路追溯</div>
        <el-form :inline="true" size="small" class="filter">
          <el-form-item label="RMA 单号"><el-input v-model="traceQ.rmaNo" placeholder="RMA..." clearable style="width: 170px" /></el-form-item>
          <el-form-item label="原出库单"><el-input v-model="traceQ.sourceOrderNo" placeholder="OUT..." clearable style="width: 150px" /></el-form-item>
          <el-form-item label="批次号"><el-input v-model="traceQ.batchNo" placeholder="批次" clearable style="width: 130px" /></el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="tracing" @click="doTrace">追溯</el-button>
          </el-form-item>
        </el-form>
        <div v-if="trace.requests && trace.requests.length" class="trace-steps">
          <span v-for="r in trace.requests" :key="r.rmaNo" class="step">预约 {{ r.rmaNo }} · {{ r.status }}</span>
          <span v-for="r in trace.receipts" :key="r.receiptNo" class="step">收货 {{ r.receiptNo }} · {{ r.status }}</span>
          <span v-for="d in trace.disposals" :key="d.disposalNo" class="step">处置 {{ d.disposalNo }} · {{ d.txnType }}</span>
        </div>
        <el-table v-if="trace.txns && trace.txns.length" :data="trace.txns" size="mini" border style="margin-top: 8px">
          <el-table-column prop="txnType" label="流水类型" width="120" />
          <el-table-column prop="qtyChange" label="变动量" width="80" align="right" />
          <el-table-column prop="qtyBefore" label="变动前" width="80" align="right" />
          <el-table-column prop="qtyAfter" label="变动后" width="80" align="right" />
          <el-table-column prop="refOrderNo" label="关联单号" min-width="160" />
          <el-table-column prop="remark" label="备注" min-width="150" show-overflow-tooltip />
        </el-table>
        <div v-else-if="traced" class="muted" style="padding: 8px 0">未查询到相关逆向单据</div>
        <div v-else class="muted" style="padding: 8px 0">输入 RMA 单号 / 原出库单号 / 批次号后点击追溯</div>
      </el-card>

      <el-card shadow="never" class="box">
        <div class="sub-head">退货原因码分布</div>
        <el-table :data="reasonRows" size="mini" border>
          <el-table-column prop="reasonCode" label="原因码" width="120" />
          <el-table-column prop="reasonName" label="原因名称" min-width="110" />
          <el-table-column prop="requestCount" label="次数" width="70" align="right" />
          <el-table-column prop="planQty" label="退货量" width="90" align="right" />
        </el-table>
        <div class="muted" style="margin-top: 8px">合计 {{ summary.totalQty }} 件 · 共 {{ summary.totalRequests }} 种原因码</div>
      </el-card>
    </div>

    <!-- 新建处置 -->
    <el-dialog title="新建报废 / 换货处置" :visible.sync="createVisible" width="620px" append-to-body>
      <div class="tip">仅「已上架」的退货收货单可处置；良品（GOOD）只能换货，不良品/待报废（DAMAGED/SCRAP）只能报废</div>
      <el-form :model="form" label-width="100px" size="small">
        <el-form-item label="退货收货单" required>
          <el-select v-model="form.receiptId" filterable placeholder="选择已上架的收货单" style="width: 100%" @change="onPickReceipt">
            <el-option v-for="r in putawayList" :key="r.id"
              :label="r.receiptNo + ' · ' + (r.skuName || r.skuId) + ' · 质检 ' + r.qcResult + ' · 上架 ' + r.putawayQty" :value="String(r.id)" />
          </el-select>
        </el-form-item>
        <el-form-item label="处置类型" required>
          <el-select v-model="form.disposalType" placeholder="选择处置类型" style="width: 100%">
            <el-option v-for="t in allowedDisposalTypes" :key="t.value" :label="t.label" :value="t.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="处置数量" required>
          <el-input-number v-model="form.qty" :min="0.001" :precision="3" style="width: 100%" />
        </el-form-item>
        <el-form-item label="处置说明"><el-input v-model="form.reason" placeholder="可留空" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="createVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitCreate">确认处置</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  v51Meta, returnDisposalCreate, returnDisposalPage, returnReasonReport, returnReceiptPage, returnTrace,
  DISPOSAL_TYPES, DISPOSAL_TYPE_TAG
} from '@/api/wms_v51'

export default {
  name: 'V51Disposal',
  data () {
    return {
      disposalTypes: DISPOSAL_TYPES,
      disposalTypeTag: DISPOSAL_TYPE_TAG,
      q: { pageNum: 1, pageSize: 20, disposalNo: '', disposalType: '', ownerId: '' },
      meta: { owners: [], warehouses: [], locations: [], skus: [], reasons: [] },
      rows: [], disposalTotal: 0, loading: false, submitting: false,
      reasonRows: [], summary: { totalQty: '0', totalRequests: 0, disposedQty: '0' },
      traceQ: { rmaNo: '', sourceOrderNo: '', batchNo: '' },
      trace: {}, traced: false, tracing: false,
      createVisible: false, putawayList: [],
      form: { receiptId: '', disposalType: '', qty: 1, reason: '' }
    }
  },
  computed: {
    allowedDisposalTypes () {
      const rc = this.putawayList.find(r => String(r.id) === String(this.form.receiptId))
      if (!rc) return DISPOSAL_TYPES
      return rc.qcResult === 'GOOD' ? DISPOSAL_TYPES.filter(t => t.value === 'EXCHANGE') : DISPOSAL_TYPES.filter(t => t.value === 'SCRAP')
    }
  },
  mounted () { this.loadMeta(); this.load(1); this.loadReport() },
  methods: {
    async loadMeta () {
      const r = await v51Meta()
      const m = r.data || r
      this.meta = {
        owners: m.owners || [], warehouses: m.warehouses || [],
        locations: m.locations || [], skus: m.skus || [], reasons: m.reasons || []
      }
    },
    async load (page) {
      if (typeof page === 'number') this.q.pageNum = page
      this.loading = true
      try {
        const payload = { ...this.q }
        Object.keys(payload).forEach(k => { if (payload[k] === '' || payload[k] == null) delete payload[k] })
        const r = await returnDisposalPage(payload)
        const res = r.data || r
        this.rows = res.records || []
        this.disposalTotal = res.total || 0
        const all = await returnDisposalPage({ pageNum: 1, pageSize: 200, ...(payload.ownerId ? { ownerId: payload.ownerId } : {}) })
        const allRes = all.data || all
        const sum = (allRes.records || []).reduce((acc, x) => acc + Number(x.qty || 0), 0)
        this.summary = { ...this.summary, disposedQty: String(Math.round(sum * 1000) / 1000) }
      } finally { this.loading = false }
    },
    resetQuery () {
      this.q = { pageNum: 1, pageSize: 20, disposalNo: '', disposalType: '', ownerId: '' }
      this.load(1)
    },
    async loadReport () {
      const r = await returnReasonReport({})
      const d = r.data || r
      this.reasonRows = d.rows || []
      this.summary = { ...this.summary, totalQty: d.totalQty || '0', totalRequests: d.totalRequests || 0 }
    },
    async doTrace () {
      const payload = {}
      Object.keys(this.traceQ).forEach(k => { if (String(this.traceQ[k] || '').trim()) payload[k] = String(this.traceQ[k]).trim() })
      if (!Object.keys(payload).length) { this.$message.warning('请输入 RMA 单号 / 原出库单号 / 批次号'); return }
      this.tracing = true
      try {
        const r = await returnTrace(payload)
        this.trace = r.data || r
        this.traced = true
      } finally { this.tracing = false }
    },
    async openCreate () {
      this.form = { receiptId: '', disposalType: '', qty: 1, reason: '' }
      const r = await returnReceiptPage({ pageNum: 1, pageSize: 100, status: 'PUTAWAY' })
      const res = r.data || r
      this.putawayList = res.records || []
      this.createVisible = true
    },
    onPickReceipt (id) {
      const rc = this.putawayList.find(r => String(r.id) === String(id))
      if (!rc) return
      this.form.qty = Number(rc.putawayQty || 1)
      this.form.disposalType = rc.qcResult === 'GOOD' ? 'EXCHANGE' : 'SCRAP'
    },
    async submitCreate () {
      if (!this.form.receiptId) { this.$message.warning('请选择退货收货单'); return }
      if (!this.form.disposalType) { this.$message.warning('请选择处置类型'); return }
      this.submitting = true
      try {
        await returnDisposalCreate({ ...this.form, receiptId: this.form.receiptId, qty: Number(this.form.qty) })
        this.$message.success(this.form.disposalType === 'SCRAP' ? '报废处置完成，SCRAP_OUT 流水已生成' : '换货出库完成，EXCHANGE_OUT 流水已生成')
        this.createVisible = false
        this.load(1); this.loadReport()
      } finally { this.submitting = false }
    }
  }
}
</script>

<style scoped>
.v51-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v51-head { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 14px; }
.v51-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v51-head p { margin: 0; font-size: 12px; color: #64748b; }
.box { border-radius: 8px; margin-bottom: 14px; }
.filter { margin-bottom: 10px; }
.muted { color: #94a3b8; font-size: 11px; }
.pager { display: flex; justify-content: flex-end; margin-top: 12px; }
.tip { background: #f1f5f9; border-radius: 6px; padding: 8px 10px; font-size: 12px; color: #475569; margin-bottom: 12px; }
.sub-head { font-weight: 600; font-size: 13px; margin-bottom: 8px; color: #334155; }
.kpis { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; margin-bottom: 14px; }
.kpi { background: #fff; border: 1px solid #edf0f6; border-radius: 10px; padding: 12px 14px; }
.kpi label { font-size: 12px; color: #64748b; }
.kpi b { display: block; font-size: 22px; margin-top: 6px; color: #1e293b; }
.kpi.hl b { color: #e1251b; }
.two-col { display: grid; grid-template-columns: 1.25fr 1fr; gap: 14px; }
.trace-steps { display: flex; flex-wrap: wrap; gap: 6px; }
.step { font-size: 11px; padding: 3px 8px; border-radius: 6px; background: #eef4ff; color: #3b6fd4; }
@media (max-width: 1100px) { .two-col { grid-template-columns: 1fr; } .kpis { grid-template-columns: repeat(2, 1fr); } }
</style>
