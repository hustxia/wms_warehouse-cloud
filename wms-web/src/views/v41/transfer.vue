<template>
  <div class="v41-page">
    <div class="v41-head">
      <div>
        <h2>V4.1 仓间调拨单</h2>
        <p>跨仓调拨全流程：新建申请 → 审核 → 调出扣减并登记在途 → 分批调入核销 / 短少差异；库存变动统一走库存核心，货主按授权范围隔离</p>
      </div>
      <el-button type="primary" size="small" icon="el-icon-plus" @click="openCreate">新建调拨单</el-button>
    </div>

    <el-card shadow="never" class="box">
      <el-form :inline="true" size="small" class="filter">
        <el-form-item label="调拨单号"><el-input v-model="q.transferNo" placeholder="WT..." clearable style="width: 150px" /></el-form-item>
        <el-form-item label="状态">
          <el-select v-model="q.status" clearable placeholder="全部状态" style="width: 130px">
            <el-option v-for="(v, k) in transferStatus" :key="k" :label="v.label" :value="k" />
          </el-select>
        </el-form-item>
        <el-form-item label="货主">
          <el-select v-model="q.ownerId" clearable placeholder="全部货主" style="width: 140px">
            <el-option v-for="o in meta.owners" :key="o.id" :label="o.ownerName || o.ownerCode" :value="String(o.id)" />
          </el-select>
        </el-form-item>
        <el-form-item label="调出仓">
          <el-select v-model="q.fromWarehouseId" clearable placeholder="全部" style="width: 140px">
            <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName || w.warehouseCode" :value="String(w.id)" />
          </el-select>
        </el-form-item>
        <el-form-item label="调入仓">
          <el-select v-model="q.toWarehouseId" clearable placeholder="全部" style="width: 140px">
            <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName || w.warehouseCode" :value="String(w.id)" />
          </el-select>
        </el-form-item>
        <el-form-item label="SKU">
          <el-select v-model="q.skuId" clearable filterable placeholder="全部" style="width: 150px">
            <el-option v-for="s in meta.skus" :key="s.id" :label="(s.skuCode || '') + ' ' + (s.skuName || '')" :value="String(s.id)" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="load(1)">查询</el-button>
          <el-button @click="resetQuery">重置</el-button>
        </el-form-item>
      </el-form>

      <el-table :data="rows" size="mini" border v-loading="loading">
        <el-table-column prop="transferNo" label="调拨单号" min-width="155" />
        <el-table-column prop="ownerName" label="货主" width="90" />
        <el-table-column label="调出 → 调入" min-width="150">
          <template slot-scope="{ row }">
            {{ row.fromWarehouseName || row.fromWarehouseId }} → {{ row.toWarehouseName || row.toWarehouseId }}
          </template>
        </el-table-column>
        <el-table-column label="SKU / 批次" min-width="130">
          <template slot-scope="{ row }">
            <div>{{ row.skuCode || row.skuId }} {{ row.skuName || '' }}</div>
            <div class="muted">{{ row.batchNo || '—' }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="planQty" label="计划" width="64" align="right" />
        <el-table-column prop="outQty" label="已调出" width="64" align="right" />
        <el-table-column prop="inQty" label="已调入" width="64" align="right" />
        <el-table-column prop="diffQty" label="短少" width="64" align="right" />
        <el-table-column label="状态" width="90">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="(transferStatus[row.status] || {}).type || 'info'">
              {{ (transferStatus[row.status] || {}).label || row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="240">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" @click="openDetail(row)">详情</el-button>
            <el-button v-if="row.status === 'CREATED'" size="mini" type="text" @click="doAction('approve', row)">审核</el-button>
            <el-button v-if="['CREATED', 'APPROVED'].indexOf(row.status) >= 0" size="mini" type="text" @click="openCancel(row)">取消</el-button>
            <el-button v-if="row.status === 'APPROVED'" size="mini" type="text" @click="doAction('out', row)">出库</el-button>
            <el-button v-if="row.status === 'IN_TRANSIT'" size="mini" type="text" @click="openReceive(row)">入库</el-button>
            <el-button v-if="row.status === 'IN_TRANSIT'" size="mini" type="text" @click="openShortage(row)">登记短少</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager">
        <el-pagination small layout="total, prev, pager, next" :total="total" :page-size="q.pageSize"
          :current-page="q.pageNum" @current-change="load" />
      </div>
    </el-card>

    <!-- 新建调拨单 -->
    <el-dialog title="新建调拨单" :visible.sync="createVisible" width="680px" append-to-body>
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
            <el-form-item label="SKU" required>
              <el-select v-model="form.skuId" filterable placeholder="选择商品" style="width: 100%">
                <el-option v-for="s in meta.skus" :key="s.id" :label="(s.skuCode || '') + ' ' + (s.skuName || '')" :value="String(s.id)" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="调出仓" required>
              <el-select v-model="form.fromWarehouseId" placeholder="调出仓" style="width: 100%">
                <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName || w.warehouseCode" :value="String(w.id)" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="调出库位" required>
              <el-select v-model="form.fromLocationId" filterable placeholder="调出库位" style="width: 100%">
                <el-option v-for="l in fromLocations" :key="l.id" :label="l.locationCode" :value="String(l.id)" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="调入仓" required>
              <el-select v-model="form.toWarehouseId" placeholder="调入仓" style="width: 100%">
                <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName || w.warehouseCode" :value="String(w.id)" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="调入库位" required>
              <el-select v-model="form.toLocationId" filterable placeholder="调入库位" style="width: 100%">
                <el-option v-for="l in toLocations" :key="l.id" :label="l.locationCode" :value="String(l.id)" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="批次"><el-input v-model="form.batchNo" placeholder="为空则按空批次匹配" /></el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="计划数量" required><el-input-number v-model="form.planQty" :min="1" :step="1" style="width: 100%" /></el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="承运商"><el-input v-model="form.carrier" placeholder="选填" /></el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="申请原因"><el-input v-model="form.applyReason" placeholder="选填" /></el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="备注"><el-input v-model="form.remark" type="textarea" :rows="2" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="createVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitCreate">提交申请</el-button>
      </div>
    </el-dialog>

    <!-- 分批入库 -->
    <el-dialog title="调拨入库" :visible.sync="receiveVisible" width="460px" append-to-body>
      <div class="tip">调拨单 {{ active.transferNo }} · 当前在途 {{ active.inTransitQty || '—' }}</div>
      <el-form :model="receiveForm" label-width="96px" size="small">
        <el-form-item label="实收数量" required>
          <el-input-number v-model="receiveForm.qty" :min="1" :step="1" style="width: 100%" />
        </el-form-item>
        <el-form-item label="目标库位">
          <el-select v-model="receiveForm.toLocationId" filterable clearable placeholder="默认调拨单目标库位" style="width: 100%">
            <el-option v-for="l in toLocations" :key="l.id" :label="l.locationCode" :value="String(l.id)" />
          </el-select>
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="receiveVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitReceive">确认入库</el-button>
      </div>
    </el-dialog>

    <!-- 登记短少 -->
    <el-dialog title="登记在途短少" :visible.sync="shortageVisible" width="460px" append-to-body>
      <div class="tip">将把剩余在途量登记为差异单，调拨单进入「差异待处理」，不自动补回库存。</div>
      <el-form :model="shortageForm" label-width="96px" size="small">
        <el-form-item label="责任方">
          <el-select v-model="shortageForm.responsible" clearable placeholder="选择责任方" style="width: 100%">
            <el-option v-for="r in responsibles" :key="r.value" :label="r.label" :value="r.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="差异说明"><el-input v-model="shortageForm.resolution" type="textarea" :rows="2" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="shortageVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitShortage">确认短少</el-button>
      </div>
    </el-dialog>

    <!-- 取消 -->
    <el-dialog title="取消调拨单" :visible.sync="cancelVisible" width="420px" append-to-body>
      <el-form :model="cancelForm" label-width="80px" size="small">
        <el-form-item label="取消原因"><el-input v-model="cancelForm.reason" placeholder="选填" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="cancelVisible = false">取消</el-button>
        <el-button size="small" type="danger" :loading="submitting" @click="submitCancel">确认取消</el-button>
      </div>
    </el-dialog>

    <!-- 详情 -->
    <el-dialog title="调拨单详情" :visible.sync="detailVisible" width="720px" append-to-body>
      <el-descriptions :column="2" size="small" border v-if="detail.id">
        <el-descriptions-item label="调拨单号">{{ detail.transferNo }}</el-descriptions-item>
        <el-descriptions-item label="状态">
          <el-tag size="mini" :type="(transferStatus[detail.status] || {}).type || 'info'">
            {{ (transferStatus[detail.status] || {}).label || detail.status }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="货主">{{ detail.ownerName || detail.ownerId }}</el-descriptions-item>
        <el-descriptions-item label="SKU / 批次">{{ detail.skuCode || detail.skuId }} {{ detail.skuName || '' }} / {{ detail.batchNo || '—' }}</el-descriptions-item>
        <el-descriptions-item label="调出仓库 / 库位">{{ detail.fromWarehouseName || detail.fromWarehouseId }} / {{ detail.fromLocationCode || detail.fromLocationId }}</el-descriptions-item>
        <el-descriptions-item label="调入仓库 / 库位">{{ detail.toWarehouseName || detail.toWarehouseId }} / {{ detail.toLocationCode || detail.toLocationId }}</el-descriptions-item>
        <el-descriptions-item label="计划 / 调出 / 调入 / 短少">{{ detail.planQty }} / {{ detail.outQty }} / {{ detail.inQty }} / {{ detail.diffQty }}</el-descriptions-item>
        <el-descriptions-item label="承运商">{{ detail.carrier || '—' }}</el-descriptions-item>
        <el-descriptions-item label="申请原因">{{ detail.applyReason || '—' }}</el-descriptions-item>
        <el-descriptions-item label="备注 / 关闭原因">{{ detail.remark || detail.closeReason || '—' }}</el-descriptions-item>
      </el-descriptions>
      <div class="sub-head" style="margin-top: 14px">在途台账</div>
      <el-table :data="detail.transit ? [detail.transit] : []" size="mini" border>
        <el-table-column prop="outQty" label="调出量" width="90" />
        <el-table-column prop="receivedQty" label="已核销" width="90" />
        <el-table-column prop="inTransitQty" label="在途余量" width="100" />
        <el-table-column prop="diffQty" label="短少" width="90" />
        <el-table-column prop="status" label="状态" width="100" />
        <el-table-column prop="outAt" label="出库时间" min-width="160" />
      </el-table>
      <div class="sub-head" style="margin-top: 14px">差异单</div>
      <el-table :data="detail.diff ? [detail.diff] : []" size="mini" border>
        <el-table-column prop="diffNo" label="差异单号" min-width="180" />
        <el-table-column prop="diffType" label="类型" width="110" />
        <el-table-column prop="diffQty" label="差异数量" width="100" />
        <el-table-column prop="responsible" label="责任方" width="120" />
        <el-table-column prop="resolution" label="处理说明" min-width="160" />
        <el-table-column prop="status" label="状态" width="100" />
      </el-table>
      <div slot="footer">
        <el-button size="small" @click="detailVisible = false">关闭</el-button>
        <el-button v-if="detail.diff && detail.diff.status === 'PENDING'" size="small" type="primary"
          @click="openResolve(detail)">处理差异</el-button>
      </div>
    </el-dialog>

    <!-- 差异处理 -->
    <el-dialog title="处理调拨差异" :visible.sync="resolveVisible" width="460px" append-to-body>
      <div class="tip">差异单 {{ active.diffNo || '' }} · 差异量 {{ active.diffQty || '' }}</div>
      <el-form :model="resolveForm" label-width="96px" size="small">
        <el-form-item label="责任方">
          <el-select v-model="resolveForm.responsible" clearable placeholder="选择责任方" style="width: 100%">
            <el-option v-for="r in responsibles" :key="r.value" :label="r.label" :value="r.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="处理结论" required><el-input v-model="resolveForm.resolution" type="textarea" :rows="3" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="resolveVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitResolve">确认处理</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  transferCreate, transferApprove, transferCancel, transferOut, transferReceive,
  transferShortage, transferResolve, transferPage, transferDetail, transferMeta,
  TRANSFER_STATUS, DIFF_STATUS, RESPONSIBLES
} from '@/api/wms_v41'

export default {
  name: 'V41Transfer',
  data () {
    return {
      transferStatus: TRANSFER_STATUS,
      diffStatus: DIFF_STATUS,
      responsibles: RESPONSIBLES,
      q: { pageNum: 1, pageSize: 20, transferNo: '', status: '', ownerId: '', fromWarehouseId: '', toWarehouseId: '', skuId: '' },
      meta: { owners: [], warehouses: [], locations: [], skus: [] },
      rows: [], total: 0, loading: false, submitting: false,
      form: this.emptyForm(),
      createVisible: false, receiveVisible: false, shortageVisible: false,
      cancelVisible: false, detailVisible: false, resolveVisible: false,
      active: {}, detail: {},
      receiveForm: { qty: 1, toLocationId: '' },
      shortageForm: { responsible: '', resolution: '' },
      cancelForm: { reason: '' },
      resolveForm: { responsible: '', resolution: '' }
    }
  },
  computed: {
    fromLocations () {
      return (this.meta.locations || []).filter(l => !this.form.fromWarehouseId || String(l.warehouseId) === String(this.form.fromWarehouseId))
    },
    toLocations () {
      const wh = this.receiveVisible ? this.active.toWarehouseId : this.form.toWarehouseId
      return (this.meta.locations || []).filter(l => !wh || String(l.warehouseId) === String(wh))
    }
  },
  mounted () { this.loadMeta(); this.load(1) },
  methods: {
    emptyForm () {
      return { ownerId: '', fromWarehouseId: '', toWarehouseId: '', fromLocationId: '', toLocationId: '', skuId: '', batchNo: '', planQty: 1, carrier: '', applyReason: '', remark: '' }
    },
    async loadMeta () {
      const r = await transferMeta()
      const m = r.data || r
      this.meta = { owners: m.owners || [], warehouses: m.warehouses || [], locations: m.locations || [], skus: m.skus || [] }
      if (this.meta.owners.length === 1 && !this.form.ownerId) {
        this.form.ownerId = String(this.meta.owners[0].id)
      }
    },
    async load (page) {
      if (typeof page === 'number') this.q.pageNum = page
      this.loading = true
      try {
        const payload = { ...this.q }
        Object.keys(payload).forEach(k => { if (payload[k] === '' || payload[k] == null) delete payload[k] })
        const r = await transferPage(payload)
        const res = r.data || r
        this.rows = res.records || []
        this.total = res.total || 0
      } finally { this.loading = false }
    },
    resetQuery () {
      this.q = { pageNum: 1, pageSize: 20, transferNo: '', status: '', ownerId: '', fromWarehouseId: '', toWarehouseId: '', skuId: '' }
      this.load(1)
    },
    openCreate () { this.form = this.emptyForm(); if (this.meta.owners.length === 1) this.form.ownerId = String(this.meta.owners[0].id); this.createVisible = true },
    async submitCreate () {
      const payload = { ...this.form, planQty: Number(this.form.planQty) }
      Object.keys(payload).forEach(k => { if (payload[k] === '' || payload[k] == null) delete payload[k] })
      this.submitting = true
      try {
        await transferCreate(payload)
        this.$message.success('调拨单已创建')
        this.createVisible = false
        this.load(1)
      } finally { this.submitting = false }
    },
    async doAction (action, row) {
      const api = action === 'approve' ? transferApprove : transferOut
      await api({ id: row.id })
      this.$message.success(action === 'approve' ? '审核通过，待出库' : '已出库并登记在途')
      this.load()
    },
    openReceive (row) {
      this.active = row
      this.receiveForm = { qty: Math.max(1, Number(row.inTransitQty || row.planQty || 1)), toLocationId: '' }
      this.receiveVisible = true
    },
    async submitReceive () {
      this.submitting = true
      try {
        const payload = { id: this.active.id, qty: Number(this.receiveForm.qty) }
        if (this.receiveForm.toLocationId) payload.toLocationId = this.receiveForm.toLocationId
        await transferReceive(payload)
        this.$message.success('调入入库成功，在途已核销')
        this.receiveVisible = false
        this.load()
      } finally { this.submitting = false }
    },
    openShortage (row) { this.active = row; this.shortageForm = { responsible: '', resolution: '' }; this.shortageVisible = true },
    async submitShortage () {
      this.submitting = true
      try {
        await transferShortage({ id: this.active.id, ...this.shortageForm })
        this.$message.success('已登记短少并生成差异单')
        this.shortageVisible = false
        this.load()
      } finally { this.submitting = false }
    },
    openCancel (row) { this.active = row; this.cancelForm = { reason: '' }; this.cancelVisible = true },
    async submitCancel () {
      this.submitting = true
      try {
        await transferCancel({ id: this.active.id, ...this.cancelForm })
        this.$message.success('调拨单已取消')
        this.cancelVisible = false
        this.load()
      } finally { this.submitting = false }
    },
    async openDetail (row) {
      const r = await transferDetail(row.id)
      this.detail = r.data || r
      this.detailVisible = true
    },
    openResolve (row) {
      this.active = row.diff || row
      this.resolveForm = { responsible: this.active.responsible || '', resolution: '' }
      this.resolveVisible = true
    },
    async submitResolve () {
      this.submitting = true
      try {
        await transferResolve({ id: this.active.transferId, ...this.resolveForm })
        this.$message.success('差异已处理，调拨单已关闭')
        this.resolveVisible = false
        this.detailVisible = false
        this.load()
      } finally { this.submitting = false }
    }
  }
}
</script>

<style scoped>
.v41-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v41-head { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 14px; }
.v41-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v41-head p { margin: 0; font-size: 12px; color: #64748b; }
.box { border-radius: 8px; }
.filter { margin-bottom: 10px; }
.muted { color: #94a3b8; font-size: 11px; }
.pager { display: flex; justify-content: flex-end; margin-top: 12px; }
.tip { background: #f1f5f9; border-radius: 6px; padding: 8px 10px; font-size: 12px; color: #475569; margin-bottom: 12px; }
.sub-head { font-weight: 600; font-size: 13px; margin-bottom: 8px; color: #334155; }
</style>
