<template>
  <div class="v53-page">
    <div class="v53-head">
      <div>
        <h2>V5.3 审批与审核</h2>
        <p>出库单审核节点（待审/被拒不可分配）· 调拨申请 → 审批挂载 V4.1 调拨单（通过即建单审核）</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab" @tab-click="onTab">
        <!-- 出库审核 -->
        <el-tab-pane label="出库审核" name="outbound">
          <div class="bar">
            <el-select v-model="obQ.auditStatus" size="small" clearable placeholder="审核状态" style="width: 140px">
              <el-option v-for="(v, k) in auditStatusDict" :key="k" :label="v.label" :value="k" />
            </el-select>
            <el-input v-model="obQ.orderNo" size="small" clearable placeholder="出库单号" style="width: 200px" />
            <el-button size="small" type="primary" @click="loadOutbound">查询</el-button>
            <el-button size="small" @click="resetOutbound">重置</el-button>
            <span class="muted">未提交审核的单默认 APPROVED 直通；提交后 PENDING，仅 CREATED 状态可提交</span>
          </div>
          <el-table :data="outboundRows" size="mini" border v-loading="loading">
            <el-table-column prop="orderNo" label="出库单号" min-width="170" />
            <el-table-column prop="warehouseId" label="仓库ID" width="90" />
            <el-table-column prop="ownerId" label="货主ID" width="90" />
            <el-table-column prop="status" label="单据状态" width="100" />
            <el-table-column label="审核状态" width="100">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="typeOf(auditStatusDict, row.auditStatus)">{{ labelOf(auditStatusDict, row.auditStatus) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="auditBy" label="审核人" width="100" />
            <el-table-column prop="auditRemark" label="审核意见" min-width="160" show-overflow-tooltip />
            <el-table-column label="操作" width="220">
              <template slot-scope="{ row }">
                <el-button v-if="row.status === 'CREATED' && row.auditStatus === 'APPROVED'" size="mini" type="text" @click="submitAudit(row)">提交审核</el-button>
                <el-button v-if="row.auditStatus === 'PENDING'" size="mini" type="text" @click="approveOrder(row)">通过</el-button>
                <el-button v-if="row.auditStatus === 'PENDING'" size="mini" type="text" class="danger-text" @click="rejectOrder(row)">拒绝</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 调拨申请 -->
        <el-tab-pane label="调拨申请" name="apply">
          <div class="bar">
            <el-select v-model="taQ.status" size="small" clearable placeholder="申请状态" style="width: 140px">
              <el-option v-for="(v, k) in applyStatusDict" :key="k" :label="v.label" :value="k" />
            </el-select>
            <el-input v-model="taQ.applyNo" size="small" clearable placeholder="申请单号" style="width: 180px" />
            <el-button size="small" type="primary" @click="loadApply">查询</el-button>
            <el-button size="small" @click="resetApply">重置</el-button>
            <el-button size="small" icon="el-icon-plus" @click="openApply()">新建调拨申请</el-button>
            <span class="muted">审批通过后自动生成并审核 V4.1 调拨单（APPROVED），可继续调拨出库</span>
          </div>
          <el-table :data="applyRows" size="mini" border v-loading="loading">
            <el-table-column prop="applyNo" label="申请单号" min-width="170" />
            <el-table-column label="调拨路径" min-width="180">
              <template slot-scope="{ row }">
                <span>{{ whName(row.fromWarehouseId) }} → {{ whName(row.toWarehouseId) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="SKU" min-width="130">
              <template slot-scope="{ row }">{{ skuName(row.skuId) }}</template>
            </el-table-column>
            <el-table-column prop="batchNo" label="批次" width="110" />
            <el-table-column prop="qty" label="数量" width="80" align="right" />
            <el-table-column label="状态" width="90">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="typeOf(applyStatusDict, row.status)">{{ labelOf(applyStatusDict, row.status) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="transferNo" label="挂载调拨单" min-width="160" />
            <el-table-column prop="reason" label="申请理由" min-width="150" show-overflow-tooltip />
            <el-table-column label="操作" width="200">
              <template slot-scope="{ row }">
                <el-button v-if="row.status === 'CREATED'" size="mini" type="text" @click="submitApply(row)">提交</el-button>
                <el-button v-if="row.status === 'CREATED' || row.status === 'SUBMITTED'" size="mini" type="text" @click="cancelApply(row)">取消</el-button>
                <el-button v-if="row.status === 'SUBMITTED'" size="mini" type="text" @click="approveApply(row)">通过</el-button>
                <el-button v-if="row.status === 'SUBMITTED'" size="mini" type="text" class="danger-text" @click="rejectApply(row)">拒绝</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 新建调拨申请 -->
    <el-dialog title="新建调拨申请" :visible.sync="applyVisible" width="600px" append-to-body>
      <el-form :model="applyForm" label-width="100px" size="small">
        <el-form-item label="货主" required>
          <el-select v-model="applyForm.ownerId" style="width: 100%">
            <el-option v-for="o in meta.owners" :key="o.id" :label="o.ownerName" :value="o.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="调出仓库" required>
          <el-select v-model="applyForm.fromWarehouseId" style="width: 100%">
            <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName" :value="w.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="调出库位" required>
          <el-select v-model="applyForm.fromLocationId" style="width: 100%">
            <el-option v-for="l in fromLocationOptions" :key="l.id" :label="l.locationCode" :value="l.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="调入仓库" required>
          <el-select v-model="applyForm.toWarehouseId" style="width: 100%">
            <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName" :value="w.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="调入库位" required>
          <el-select v-model="applyForm.toLocationId" style="width: 100%">
            <el-option v-for="l in toLocationOptions" :key="l.id" :label="l.locationCode" :value="l.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="SKU" required>
          <el-select v-model="applyForm.skuId" filterable style="width: 100%">
            <el-option v-for="s in meta.skus" :key="s.id" :label="s.skuCode + ' · ' + s.skuName" :value="s.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="批次号"><el-input v-model="applyForm.batchNo" /></el-form-item>
        <el-form-item label="申请数量" required><el-input-number v-model="applyForm.qty" :min="0.001" :precision="3" style="width: 100%" /></el-form-item>
        <el-form-item label="申请理由"><el-input v-model="applyForm.reason" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="applyVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitApplyForm">保存</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  v53Meta, outboundAuditPage, outboundSubmitAudit, outboundAudit,
  transferApplyCreate, transferApplySubmit, transferApplyCancel, transferApplyApprove, transferApplyPage,
  AUDIT_STATUS, APPLY_STATUS, labelOf, typeOf
} from '@/api/wms_v53'

export default {
  name: 'V53Approval',
  data () {
    return {
      tab: 'outbound',
      auditStatusDict: AUDIT_STATUS,
      applyStatusDict: APPLY_STATUS,
      meta: { owners: [], warehouses: [], skus: [], locations: [] },
      loading: false, submitting: false,
      obQ: { auditStatus: '', orderNo: '' },
      outboundRows: [],
      taQ: { status: '', applyNo: '' },
      applyRows: [],
      applyVisible: false,
      applyForm: {}
    }
  },
  computed: {
    fromLocationOptions () {
      return (this.meta.locations || []).filter(l => String(l.warehouseId) === String(this.applyForm.fromWarehouseId))
    },
    toLocationOptions () {
      return (this.meta.locations || []).filter(l => String(l.warehouseId) === String(this.applyForm.toWarehouseId))
    }
  },
  mounted () {
    this.loadMeta()
    this.loadOutbound()
  },
  methods: {
    labelOf, typeOf,
    async loadMeta () {
      const r = await v53Meta()
      const m = r.data || r
      this.meta = {
        owners: m.owners || [],
        warehouses: m.warehouses || [],
        skus: m.skus || [],
        locations: m.locations || []
      }
    },
    whName (id) {
      const hit = (this.meta.warehouses || []).find(w => String(w.id) === String(id))
      return hit ? hit.warehouseName : (id || '—')
    },
    skuName (id) {
      const hit = (this.meta.skus || []).find(s => String(s.id) === String(id))
      return hit ? (hit.skuCode + ' · ' + hit.skuName) : (id || '—')
    },
    onTab () {
      if (this.tab === 'outbound') this.loadOutbound()
      else this.loadApply()
    },
    async loadOutbound () {
      this.loading = true
      try {
        const r = await outboundAuditPage({ pageNum: 1, pageSize: 50, auditStatus: this.obQ.auditStatus || undefined, orderNo: this.obQ.orderNo || undefined })
        const d = r.data || r
        this.outboundRows = d.records || []
      } finally { this.loading = false }
    },
    resetOutbound () {
      this.obQ = { auditStatus: '', orderNo: '' }
      this.loadOutbound()
    },
    async submitAudit (row) {
      try { await this.$confirm(`确认将出库单 ${row.orderNo} 提交审核？提交后待审核期间不可分配。`, '提交审核', { type: 'warning' }) } catch (e) { return }
      try {
        await outboundSubmitAudit({ orderNo: row.orderNo })
        this.$message.success('已提交审核（待审核）')
        this.loadOutbound()
      } catch (e) { /* 拦截器已提示 */ }
    },
    async approveOrder (row) {
      try { await this.$confirm(`确认通过出库单 ${row.orderNo} 的审核？通过后可继续分配。`, '审核通过', { type: 'success' }) } catch (e) { return }
      try {
        await outboundAudit({ orderNo: row.orderNo, approved: true, remark: '同意' })
        this.$message.success('审核已通过')
        this.loadOutbound()
      } catch (e) { /* ignore */ }
    },
    async rejectOrder (row) {
      let remark = ''
      try {
        const res = await this.$prompt(`拒绝出库单 ${row.orderNo} 的审核，请填写拒绝意见`, '审核拒绝', {
          inputPlaceholder: '如：单据信息有误', inputValidator: v => !!(v && v.trim()) || '请填写拒绝意见'
        })
        remark = (res && res.value) || ''
      } catch (e) { return }
      try {
        await outboundAudit({ orderNo: row.orderNo, approved: false, remark })
        this.$message.success('已拒绝该出库单')
        this.loadOutbound()
      } catch (e) { /* ignore */ }
    },
    async loadApply () {
      this.loading = true
      try {
        const r = await transferApplyPage({ pageNum: 1, pageSize: 50, status: this.taQ.status || undefined, applyNo: this.taQ.applyNo || undefined })
        const d = r.data || r
        this.applyRows = d.records || []
      } finally { this.loading = false }
    },
    resetApply () {
      this.taQ = { status: '', applyNo: '' }
      this.loadApply()
    },
    openApply () {
      this.applyForm = {
        ownerId: (this.meta.owners[0] && this.meta.owners[0].id) || '',
        fromWarehouseId: '', toWarehouseId: '', fromLocationId: '', toLocationId: '',
        skuId: '', batchNo: '', qty: 1, reason: ''
      }
      this.applyVisible = true
    },
    async submitApplyForm () {
      const f = this.applyForm
      if (!f.ownerId || !f.fromWarehouseId || !f.toWarehouseId || !f.fromLocationId || !f.toLocationId || !f.skuId) {
        this.$message.warning('请完整选择货主 / 调出与调入仓库库位 / SKU')
        return
      }
      this.submitting = true
      try {
        const r = await transferApplyCreate(f)
        const d = r.data || r
        this.$message.success(`调拨申请已创建：${d.applyNo || ''}`)
        this.applyVisible = false
        this.loadApply()
      } catch (e) { /* ignore */ } finally { this.submitting = false }
    },
    async submitApply (row) {
      try { await this.$confirm(`确认提交调拨申请 ${row.applyNo}？`, '提交', { type: 'warning' }) } catch (e) { return }
      try {
        await transferApplySubmit(row.id)
        this.$message.success('已提交，等待审批')
        this.loadApply()
      } catch (e) { /* ignore */ }
    },
    async cancelApply (row) {
      let reason = ''
      try {
        const res = await this.$prompt(`取消调拨申请 ${row.applyNo}，请填写原因（可留空）`, '取消申请', { inputPlaceholder: '取消原因' })
        reason = (res && res.value) || ''
      } catch (e) { return }
      try {
        await transferApplyCancel({ id: row.id, reason })
        this.$message.success('申请已取消')
        this.loadApply()
      } catch (e) { /* ignore */ }
    },
    async approveApply (row) {
      try { await this.$confirm(`通过调拨申请 ${row.applyNo}？通过后将自动生成并审核 V4.1 调拨单。`, '审批通过', { type: 'success' }) } catch (e) { return }
      try {
        const r = await transferApplyApprove({ id: row.id, approved: true, remark: '同意' })
        const d = r.data || r
        this.$message.success(`已通过，挂载调拨单：${d.transferNo || ''}`)
        this.loadApply()
      } catch (e) { /* ignore */ }
    },
    async rejectApply (row) {
      let remark = ''
      try {
        const res = await this.$prompt(`拒绝调拨申请 ${row.applyNo}，请填写拒绝意见`, '审批拒绝', {
          inputPlaceholder: '如：数量不合理', inputValidator: v => !!(v && v.trim()) || '请填写拒绝意见'
        })
        remark = (res && res.value) || ''
      } catch (e) { return }
      try {
        await transferApplyApprove({ id: row.id, approved: false, remark })
        this.$message.success('已拒绝该调拨申请')
        this.loadApply()
      } catch (e) { /* ignore */ }
    }
  }
}
</script>

<style scoped>
.v53-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v53-head { margin-bottom: 14px; }
.v53-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v53-head p { margin: 0; font-size: 12px; color: #64748b; }
.box { border-radius: 8px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; }
.danger-text { color: #f56c6c; }
</style>
