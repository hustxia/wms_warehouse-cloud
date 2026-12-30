<template>
  <div class="v51-page">
    <div class="v51-head">
      <div>
        <h2>V5.1 退货收货与质检分流</h2>
        <p>独立退货收货单（不写采购入库单）→ 质检判定 GOOD / DAMAGED / SCRAP → 分流上架：良品入良品库位，不良品/待报废入不良品库位并 QC_FAIL 冻结</p>
      </div>
      <el-button type="primary" size="small" icon="el-icon-plus" @click="openCreate">退货收货登记</el-button>
    </div>

    <el-card shadow="never" class="box">
      <el-form :inline="true" size="small" class="filter">
        <el-form-item label="收货单号"><el-input v-model="q.receiptNo" placeholder="RR..." clearable style="width: 170px" /></el-form-item>
        <el-form-item label="RMA 单号"><el-input v-model="q.rmaNo" placeholder="RMA..." clearable style="width: 180px" /></el-form-item>
        <el-form-item label="状态">
          <el-select v-model="q.status" clearable placeholder="全部状态" style="width: 130px">
            <el-option v-for="(v, k) in receiptStatus" :key="k" :label="v.label" :value="k" />
          </el-select>
        </el-form-item>
        <el-form-item label="质检结果">
          <el-select v-model="q.qcResult" clearable placeholder="全部" style="width: 130px">
            <el-option v-for="v in qcResults" :key="v.value" :label="v.label" :value="v.value" />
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
        <el-table-column prop="receiptNo" label="退货收货单号" min-width="185" />
        <el-table-column prop="rmaNo" label="关联 RMA" min-width="185" />
        <el-table-column prop="ownerName" label="货主" width="120" show-overflow-tooltip />
        <el-table-column label="SKU / 批次" min-width="150">
          <template slot-scope="{ row }">
            <div>{{ row.skuCode || row.skuId }} {{ row.skuName || '' }}</div>
            <div class="muted">{{ row.batchNo || '—' }}</div>
          </template>
        </el-table-column>
        <el-table-column label="计划 / 实收" width="100" align="right">
          <template slot-scope="{ row }">{{ row.planQty }} / {{ row.receivedQty }}</template>
        </el-table-column>
        <el-table-column label="原因码" width="100">
          <template slot-scope="{ row }">{{ row.reasonName || row.reasonCode }}</template>
        </el-table-column>
        <el-table-column label="质检结果" width="95">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="(qcStatus[row.qcResult] || {}).type || 'info'">
              {{ (qcStatus[row.qcResult] || {}).label || row.qcResult }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="上架库位" width="115">
          <template slot-scope="{ row }">
            <span v-if="row.qcResult === 'GOOD'">{{ row.goodLocationCode || '—' }}</span>
            <span v-else-if="row.qcResult === 'DAMAGED' || row.qcResult === 'SCRAP'">{{ row.badLocationCode || '—' }}</span>
            <span v-else class="muted">待质检</span>
          </template>
        </el-table-column>
        <el-table-column prop="putawayQty" label="上架量" width="80" align="right" />
        <el-table-column label="状态" width="90">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="(receiptStatus[row.status] || {}).type || 'info'">
              {{ (receiptStatus[row.status] || {}).label || row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="140">
          <template slot-scope="{ row }">
            <el-button v-if="row.status === 'RECEIVED'" size="mini" type="text" @click="openQc(row)">质检判定</el-button>
            <el-button v-if="row.status === 'QC_DONE'" size="mini" type="text" @click="doPutaway(row)">上架</el-button>
            <span v-if="row.status === 'PUTAWAY' || row.status === 'SCRAPPED' || row.status === 'EXCHANGED'" class="muted">已流转</span>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager">
        <el-pagination small layout="total, prev, pager, next" :total="total" :page-size="q.pageSize"
          :current-page="q.pageNum" @current-change="load" />
      </div>
    </el-card>

    <!-- 收货登记 -->
    <el-dialog title="退货收货登记" :visible.sync="createVisible" width="620px" append-to-body>
      <div class="tip">仅「已审核」的退货预约可收货；实收数量不得超过计划数量</div>
      <el-form :model="form" label-width="100px" size="small">
        <el-form-item label="退货预约" required>
          <el-select v-model="form.rmaNo" filterable placeholder="选择已审核的预约单" style="width: 100%" @change="onPickRma">
            <el-option v-for="r in approvedList" :key="r.rmaNo" :label="r.rmaNo + ' · ' + (r.skuName || r.skuId) + ' · 计划 ' + r.planQty" :value="r.rmaNo" />
          </el-select>
        </el-form-item>
        <el-form-item label="实收数量" required>
          <el-input-number v-model="form.receivedQty" :min="0.001" :precision="3" style="width: 100%" />
        </el-form-item>
        <el-form-item label="良品库位" required>
          <el-select v-model="form.goodLocationId" filterable placeholder="良品回库库位" style="width: 100%">
            <el-option v-for="l in locations" :key="l.id" :label="l.locationCode + (l.locationType ? ' (' + l.locationType + ')' : '')" :value="String(l.id)" />
          </el-select>
        </el-form-item>
        <el-form-item label="不良品库位" required>
          <el-select v-model="form.badLocationId" filterable placeholder="不良品/待报废库位" style="width: 100%">
            <el-option v-for="l in locations" :key="l.id" :label="l.locationCode + (l.locationType ? ' (' + l.locationType + ')' : '')" :value="String(l.id)" />
          </el-select>
        </el-form-item>
        <el-form-item label="备注"><el-input v-model="form.remark" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="createVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitCreate">确认收货</el-button>
      </div>
    </el-dialog>

    <!-- 质检判定 -->
    <el-dialog title="质检判定" :visible.sync="qcVisible" width="480px" append-to-body>
      <div class="tip">收货单 {{ active.receiptNo || '' }} · 实收 {{ active.receivedQty || '' }} · GOOD 入良品库位；DAMAGED / SCRAP 入不良品库位并冻结</div>
      <el-form :model="qcForm" label-width="88px" size="small">
        <el-form-item label="质检结果" required>
          <el-select v-model="qcForm.qcResult" placeholder="选择质检结果" style="width: 100%">
            <el-option v-for="v in qcResults" :key="v.value" :label="v.label" :value="v.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="质检说明"><el-input v-model="qcForm.qcNote" type="textarea" :rows="2" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="qcVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitQc">确认判定</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  v51Meta, returnRequestPage, returnReceiptCreate, returnReceiptQc, returnReceiptPutaway,
  returnReceiptPage, RECEIPT_STATUS, QC_RESULTS, QC_STATUS
} from '@/api/wms_v51'

export default {
  name: 'V51Receipt',
  data () {
    return {
      receiptStatus: RECEIPT_STATUS,
      qcResults: QC_RESULTS,
      qcStatus: QC_STATUS,
      q: { pageNum: 1, pageSize: 20, receiptNo: '', rmaNo: '', status: '', qcResult: '', ownerId: '' },
      meta: { owners: [], warehouses: [], locations: [], skus: [], reasons: [] },
      rows: [], total: 0, loading: false, submitting: false,
      createVisible: false, qcVisible: false,
      approvedList: [], active: {},
      form: { rmaNo: '', receivedQty: 1, goodLocationId: '', badLocationId: '', remark: '' },
      qcForm: { qcResult: '', qcNote: '' }
    }
  },
  computed: {
    locations () {
      const rma = this.approvedList.find(r => r.rmaNo === this.form.rmaNo)
      const wh = rma ? String(rma.warehouseId) : ''
      return (this.meta.locations || []).filter(l => !wh || String(l.warehouseId) === wh)
    }
  },
  mounted () {
    if (this.$route.query.rmaNo) this.q.rmaNo = String(this.$route.query.rmaNo)
    this.loadMeta(); this.load(1)
  },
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
        const r = await returnReceiptPage(payload)
        const res = r.data || r
        this.rows = res.records || []
        this.total = res.total || 0
      } finally { this.loading = false }
    },
    resetQuery () {
      this.q = { pageNum: 1, pageSize: 20, receiptNo: '', rmaNo: '', status: '', qcResult: '', ownerId: '' }
      this.load(1)
    },
    async openCreate () {
      this.form = { rmaNo: '', receivedQty: 1, goodLocationId: '', badLocationId: '', remark: '' }
      const r = await returnRequestPage({ pageNum: 1, pageSize: 50, status: 'APPROVED' })
      const res = r.data || r
      this.approvedList = res.records || []
      if (this.$route.query.rmaNo) this.form.rmaNo = String(this.$route.query.rmaNo)
      if (this.form.rmaNo) this.onPickRma(this.form.rmaNo)
      this.createVisible = true
    },
    onPickRma (rmaNo) {
      const rma = this.approvedList.find(r => r.rmaNo === rmaNo)
      if (rma) this.form.receivedQty = Number(rma.planQty || 1)
    },
    async submitCreate () {
      if (!this.form.rmaNo) { this.$message.warning('请选择退货预约'); return }
      if (!this.form.goodLocationId || !this.form.badLocationId) { this.$message.warning('请选择良品库位与不良品库位'); return }
      this.submitting = true
      try {
        await returnReceiptCreate({ ...this.form, receivedQty: Number(this.form.receivedQty) })
        this.$message.success('退货收货登记成功')
        this.createVisible = false
        this.load(1)
      } finally { this.submitting = false }
    },
    openQc (row) {
      this.active = row
      this.qcForm = { qcResult: '', qcNote: '' }
      this.qcVisible = true
    },
    async submitQc () {
      if (!this.qcForm.qcResult) { this.$message.warning('请选择质检结果'); return }
      this.submitting = true
      try {
        await returnReceiptQc({ id: this.active.id, ...this.qcForm })
        this.$message.success('质检判定已保存，可执行上架')
        this.qcVisible = false
        this.load()
      } finally { this.submitting = false }
    },
    doPutaway (row) {
      const target = row.qcResult === 'GOOD' ? (row.goodLocationCode || '良品库位') : (row.badLocationCode || '不良品库位')
      const extra = row.qcResult === 'GOOD' ? '' : '，并冻结 QC_FAIL'
      this.$confirm(`确认将 ${row.receiptNo} 的 ${row.receivedQty} 件上架到 ${target}${extra}？`, '分流上架', { type: 'warning' })
        .then(async () => {
          await returnReceiptPutaway({ id: row.id })
          this.$message.success('上架成功，库存流水已生成')
          this.load()
        }).catch(() => {})
    }
  }
}
</script>

<style scoped>
.v51-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v51-head { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 14px; }
.v51-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v51-head p { margin: 0; font-size: 12px; color: #64748b; }
.box { border-radius: 8px; }
.filter { margin-bottom: 10px; }
.muted { color: #94a3b8; font-size: 11px; }
.pager { display: flex; justify-content: flex-end; margin-top: 12px; }
.tip { background: #f1f5f9; border-radius: 6px; padding: 8px 10px; font-size: 12px; color: #475569; margin-bottom: 12px; }
</style>
