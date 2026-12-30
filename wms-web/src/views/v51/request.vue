<template>
  <div class="v51-page">
    <div class="v51-head">
      <div>
        <h2>V5.1 退货预约（RMA）</h2>
        <p>逆向入口：登记原出库单、退货类型与原因码 → 审核 → 方可收货；与采购入库单彻底隔离，货主按授权范围隔离</p>
      </div>
      <el-button type="primary" size="small" icon="el-icon-plus" @click="openCreate">新建退货预约</el-button>
    </div>

    <el-card shadow="never" class="box">
      <el-form :inline="true" size="small" class="filter">
        <el-form-item label="RMA 单号"><el-input v-model="q.rmaNo" placeholder="RMA..." clearable style="width: 170px" /></el-form-item>
        <el-form-item label="原出库单"><el-input v-model="q.sourceOrderNo" placeholder="OUT..." clearable style="width: 160px" /></el-form-item>
        <el-form-item label="状态">
          <el-select v-model="q.status" clearable placeholder="全部状态" style="width: 130px">
            <el-option v-for="(v, k) in rmaStatus" :key="k" :label="v.label" :value="k" />
          </el-select>
        </el-form-item>
        <el-form-item label="退货类型">
          <el-select v-model="q.returnType" clearable placeholder="全部" style="width: 130px">
            <el-option v-for="t in returnTypes" :key="t.value" :label="t.label" :value="t.value" />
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
        <el-table-column prop="rmaNo" label="退货预约单号" min-width="190" />
        <el-table-column prop="ownerName" label="货主" width="120" show-overflow-tooltip />
        <el-table-column prop="sourceOrderNo" label="原出库单号" min-width="160" />
        <el-table-column label="类型" width="90">
          <template slot-scope="{ row }">{{ typeLabel(row.returnType) }}</template>
        </el-table-column>
        <el-table-column label="SKU / 批次" min-width="160">
          <template slot-scope="{ row }">
            <div>{{ row.skuCode || row.skuId }} {{ row.skuName || '' }}</div>
            <div class="muted">{{ row.batchNo || '—' }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="planQty" label="计划量" width="80" align="right" />
        <el-table-column label="原因码" width="110">
          <template slot-scope="{ row }">{{ row.reasonName || row.reasonCode }}</template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="(rmaStatus[row.status] || {}).type || 'info'">
              {{ (rmaStatus[row.status] || {}).label || row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="expectedAt" label="预计到货" min-width="150" />
        <el-table-column label="操作" width="190">
          <template slot-scope="{ row }">
            <el-button v-if="row.status === 'CREATED'" size="mini" type="text" @click="doApprove(row)">审核</el-button>
            <el-button v-if="row.status === 'CREATED'" size="mini" type="text" @click="openReason('reject', row)">拒绝</el-button>
            <el-button v-if="row.status === 'CREATED' || row.status === 'APPROVED'" size="mini" type="text" @click="openReason('cancel', row)">取消</el-button>
            <el-button v-if="row.status === 'APPROVED'" size="mini" type="text" @click="goReceipt(row)">去收货</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager">
        <el-pagination small layout="total, prev, pager, next" :total="total" :page-size="q.pageSize"
          :current-page="q.pageNum" @current-change="load" />
      </div>
    </el-card>

    <!-- 新建退货预约 -->
    <el-dialog title="新建退货预约" :visible.sync="createVisible" width="700px" append-to-body>
      <el-form :model="form" label-width="96px" size="small">
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="货主" required>
              <el-select v-model="form.ownerId" filterable placeholder="选择货主" style="width: 100%">
                <el-option v-for="o in meta.owners" :key="o.id" :label="o.ownerName || o.ownerCode" :value="String(o.id)" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="退货类型" required>
              <el-select v-model="form.returnType" style="width: 100%">
                <el-option v-for="t in returnTypes" :key="t.value" :label="t.label + ' (' + t.value + ')'" :value="t.value" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="原出库单号" required>
              <el-input v-model="form.sourceOrderNo" placeholder="OUT..." />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="退货仓" required>
              <el-select v-model="form.warehouseId" filterable placeholder="选择仓库" style="width: 100%">
                <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName || w.warehouseCode" :value="String(w.id)" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="SKU" required>
              <el-select v-model="form.skuId" filterable placeholder="选择商品" style="width: 100%">
                <el-option v-for="s in meta.skus" :key="s.id" :label="(s.skuCode || '') + ' ' + (s.skuName || '')" :value="String(s.id)" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="批次号"><el-input v-model="form.batchNo" placeholder="可留空" /></el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="计划退货量" required><el-input-number v-model="form.planQty" :min="0.001" :precision="3" style="width: 100%" /></el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="原因码" required>
              <el-select v-model="form.reasonCode" filterable placeholder="选择原因码" style="width: 100%">
                <el-option v-for="r in meta.reasons" :key="r.reasonCode" :label="r.reasonName + ' (' + r.reasonCode + ')'" :value="r.reasonCode" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="预计到货"><el-date-picker v-model="form.expectedAt" type="datetime" value-format="yyyy-MM-dd HH:mm:ss" placeholder="选择时间" style="width: 100%" /></el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="原因说明"><el-input v-model="form.reasonNote" placeholder="可留空" /></el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="备注"><el-input v-model="form.remark" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="createVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitCreate">提交预约</el-button>
      </div>
    </el-dialog>

    <!-- 拒绝 / 取消原因 -->
    <el-dialog :title="reasonMode === 'reject' ? '拒绝退货预约' : '取消退货预约'" :visible.sync="reasonVisible" width="440px" append-to-body>
      <div class="tip">单号 {{ active.rmaNo || '' }}</div>
      <el-form :model="reasonForm" label-width="88px" size="small">
        <el-form-item :label="reasonMode === 'reject' ? '拒绝原因' : '取消原因'" :required="reasonMode === 'reject'">
          <el-input v-model="reasonForm.closeReason" type="textarea" :rows="3" placeholder="填写原因" />
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="reasonVisible = false">返回</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitReason">确认</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  v51Meta, returnRequestCreate, returnRequestApprove, returnRequestReject, returnRequestCancel,
  returnRequestPage, RMA_STATUS, RETURN_TYPES
} from '@/api/wms_v51'

export default {
  name: 'V51Request',
  data () {
    return {
      rmaStatus: RMA_STATUS,
      returnTypes: RETURN_TYPES,
      q: { pageNum: 1, pageSize: 20, rmaNo: '', sourceOrderNo: '', status: '', returnType: '', ownerId: '' },
      meta: { owners: [], warehouses: [], skus: [], reasons: [] },
      rows: [], total: 0, loading: false, submitting: false,
      createVisible: false, reasonVisible: false, reasonMode: 'reject',
      active: {},
      form: this.emptyForm(),
      reasonForm: { closeReason: '' }
    }
  },
  mounted () { this.loadMeta(); this.load(1) },
  methods: {
    emptyForm () {
      return { ownerId: '', returnType: 'CUSTOMER_RETURN', sourceOrderNo: '', warehouseId: '', skuId: '', batchNo: '', planQty: 1, reasonCode: '', expectedAt: '', reasonNote: '', remark: '' }
    },
    typeLabel (v) {
      const hit = RETURN_TYPES.find(t => t.value === v)
      return hit ? hit.label : v
    },
    async loadMeta () {
      const r = await v51Meta()
      const m = r.data || r
      this.meta = {
        owners: m.owners || [], warehouses: m.warehouses || [],
        locations: m.locations || [], skus: m.skus || [], reasons: m.reasons || []
      }
      if (this.meta.owners.length === 1 && !this.form.ownerId) this.form.ownerId = String(this.meta.owners[0].id)
    },
    async load (page) {
      if (typeof page === 'number') this.q.pageNum = page
      this.loading = true
      try {
        const payload = { ...this.q }
        Object.keys(payload).forEach(k => { if (payload[k] === '' || payload[k] == null) delete payload[k] })
        const r = await returnRequestPage(payload)
        const res = r.data || r
        this.rows = res.records || []
        this.total = res.total || 0
      } finally { this.loading = false }
    },
    resetQuery () {
      this.q = { pageNum: 1, pageSize: 20, rmaNo: '', sourceOrderNo: '', status: '', returnType: '', ownerId: '' }
      this.load(1)
    },
    openCreate () {
      this.form = this.emptyForm()
      if (this.meta.owners.length === 1) this.form.ownerId = String(this.meta.owners[0].id)
      this.createVisible = true
    },
    async submitCreate () {
      const payload = { ...this.form, planQty: Number(this.form.planQty) }
      Object.keys(payload).forEach(k => { if (payload[k] === '' || payload[k] == null) delete payload[k] })
      this.submitting = true
      try {
        await returnRequestCreate(payload)
        this.$message.success('退货预约已创建')
        this.createVisible = false
        this.load(1)
      } finally { this.submitting = false }
    },
    async doApprove (row) {
      await returnRequestApprove({ id: row.id })
      this.$message.success('预约已审核，可进行收货')
      this.load()
    },
    openReason (mode, row) {
      this.reasonMode = mode
      this.active = row
      this.reasonForm = { closeReason: '' }
      this.reasonVisible = true
    },
    async submitReason () {
      if (this.reasonMode === 'reject' && !String(this.reasonForm.closeReason || '').trim()) {
        this.$message.warning('请填写拒绝原因')
        return
      }
      this.submitting = true
      try {
        const api = this.reasonMode === 'reject' ? returnRequestReject : returnRequestCancel
        await api({ id: this.active.id, ...this.reasonForm })
        this.$message.success(this.reasonMode === 'reject' ? '已拒绝' : '已取消')
        this.reasonVisible = false
        this.load()
      } finally { this.submitting = false }
    },
    goReceipt (row) {
      this.$router.push({ path: '/v51/receipt', query: { rmaNo: row.rmaNo } })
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
