<template>
  <div class="v41-page">
    <div class="v41-head">
      <div>
        <h2>V4.1 调拨差异与处理</h2>
        <p>在途短少自动登记差异单并挂起调拨单（DIFF_PENDING），不做库存补回；责任认定与处理结论确认后调拨单关闭（CLOSED）</p>
      </div>
      <el-button size="small" icon="el-icon-refresh" @click="load(1)">刷新</el-button>
    </div>

    <el-card shadow="never" class="box">
      <el-form :inline="true" size="small">
        <el-form-item label="调拨单号"><el-input v-model="q.transferNo" placeholder="WT..." clearable style="width: 160px" /></el-form-item>
        <el-form-item label="货主">
          <el-select v-model="q.ownerId" clearable placeholder="全部" style="width: 130px">
            <el-option v-for="o in meta.owners" :key="o.id" :label="o.ownerName || o.ownerCode" :value="String(o.id)" />
          </el-select>
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="q.status" clearable placeholder="全部" style="width: 120px">
            <el-option v-for="(v, k) in diffStatus" :key="k" :label="v.label" :value="k" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="load(1)">查询</el-button>
          <el-button @click="reset">重置</el-button>
        </el-form-item>
      </el-form>

      <el-table :data="rows" size="mini" border v-loading="loading">
        <el-table-column prop="diffNo" label="差异单号" min-width="165" />
        <el-table-column prop="transferNo" label="调拨单号" min-width="165" />
        <el-table-column prop="ownerName" label="货主" width="95" />
        <el-table-column label="调出 → 调入" min-width="165">
          <template slot-scope="{ row }">{{ row.fromWarehouseName || row.fromWarehouseId }} → {{ row.toWarehouseName || row.toWarehouseId }}</template>
        </el-table-column>
        <el-table-column label="SKU / 批次" min-width="140">
          <template slot-scope="{ row }">
            <div>{{ row.skuCode || row.skuId }} {{ row.skuName || '' }}</div>
            <div class="muted">{{ row.batchNo || '—' }}</div>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="95">
          <template slot-scope="{ row }">{{ row.diffType === 'SHORTAGE' ? '在途短少' : row.diffType }}</template>
        </el-table-column>
        <el-table-column prop="diffQty" label="差异数量" width="90" align="right" />
        <el-table-column prop="responsible" label="责任方" width="100" />
        <el-table-column prop="resolution" label="处理说明" min-width="150" show-overflow-tooltip />
        <el-table-column label="状态" width="95">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="(diffStatus[row.status] || {}).type || 'info'">
              {{ (diffStatus[row.status] || {}).label || row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="100">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" :disabled="row.status !== 'PENDING'" @click="openResolve(row)">处理差异</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager">
        <el-pagination small layout="total, prev, pager, next" :total="total" :page-size="q.pageSize"
          :current-page="q.pageNum" @current-change="load" />
      </div>
    </el-card>

    <el-dialog title="处理调拨差异" :visible.sync="resolveVisible" width="480px" append-to-body>
      <div class="tip">差异单 {{ active.diffNo }} · 对应调拨单 {{ active.transferNo }} · 差异量 {{ active.diffQty }}</div>
      <el-form :model="form" label-width="96px" size="small">
        <el-form-item label="责任方">
          <el-select v-model="form.responsible" clearable placeholder="选择责任方" style="width: 100%">
            <el-option v-for="r in responsibles" :key="r.value" :label="r.label" :value="r.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="处理结论" required><el-input v-model="form.resolution" type="textarea" :rows="3" placeholder="写明赔付、核销或后续追踪结论" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="resolveVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitResolve">确认处理</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import { diffPage, transferResolve, transferMeta, DIFF_STATUS, RESPONSIBLES } from '@/api/wms_v41'

export default {
  name: 'V41Diff',
  data () {
    return {
      diffStatus: DIFF_STATUS,
      responsibles: RESPONSIBLES,
      q: { pageNum: 1, pageSize: 20, ownerId: '', status: '', transferNo: '' },
      meta: { owners: [] },
      rows: [], total: 0, loading: false, submitting: false,
      active: {}, resolveVisible: false,
      form: { responsible: '', resolution: '' }
    }
  },
  mounted () { this.loadMeta(); this.load(1) },
  methods: {
    async loadMeta () {
      const r = await transferMeta()
      const m = r.data || r
      this.meta = { owners: m.owners || [] }
    },
    async load (page) {
      if (typeof page === 'number') this.q.pageNum = page
      this.loading = true
      try {
        const payload = { ...this.q }
        Object.keys(payload).forEach(k => { if (payload[k] === '' || payload[k] == null) delete payload[k] })
        const r = await diffPage(payload)
        const res = r.data || r
        this.rows = res.records || []
        this.total = res.total || 0
      } finally { this.loading = false }
    },
    reset () {
      this.q = { pageNum: 1, pageSize: 20, ownerId: '', status: '', transferNo: '' }
      this.load(1)
    },
    openResolve (row) {
      this.active = row
      this.form = { responsible: row.responsible || '', resolution: '' }
      this.resolveVisible = true
    },
    async submitResolve () {
      this.submitting = true
      try {
        await transferResolve({ id: this.active.transferId, ...this.form })
        this.$message.success('差异已处理，调拨单已关闭')
        this.resolveVisible = false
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
.muted { color: #94a3b8; font-size: 11px; }
.pager { display: flex; justify-content: flex-end; margin-top: 12px; }
.tip { background: #f1f5f9; border-radius: 6px; padding: 8px 10px; font-size: 12px; color: #475569; margin-bottom: 12px; }
</style>
