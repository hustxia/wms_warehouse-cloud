<template>
  <div class="v41-page">
    <div class="v41-head">
      <div>
        <h2>V4.1 在途库存与汇总</h2>
        <p>在途仅登记于 wms_transit_stock，不占用任何仓库库位库存；调入分批核销，归零自动结清；支持按货主与调出→调入路线汇总</p>
      </div>
      <el-button size="small" icon="el-icon-refresh" @click="load">刷新</el-button>
    </div>

    <div class="kpi-row">
      <div class="kpi"><span>当前在途总量</span><strong>{{ summary.totalInTransit || '0' }}</strong></div>
      <div class="kpi"><span>在途路线数</span><strong>{{ summary.rows ? summary.rows.length : 0 }}</strong></div>
      <div class="kpi"><span>在途调拨笔数</span><strong>{{ routeCount }}</strong></div>
    </div>

    <el-card shadow="never" class="box">
      <div class="sub-head">在途汇总（货主 × 调出仓 → 调入仓）</div>
      <el-table :data="summary.rows || []" size="mini" border>
        <el-table-column prop="ownerName" label="货主" width="120" />
        <el-table-column label="调出 → 调入" min-width="240">
          <template slot-scope="{ row }">{{ row.fromWarehouseName || row.fromWarehouseId }} → {{ row.toWarehouseName || row.toWarehouseId }}</template>
        </el-table-column>
        <el-table-column prop="transferCount" label="调拨笔数" width="110" align="right" />
        <el-table-column prop="inTransitQty" label="在途数量" width="120" align="right" />
      </el-table>
    </el-card>

    <el-card shadow="never" class="box" style="margin-top: 12px">
      <div class="sub-head">
        <span>在途明细</span>
        <el-checkbox v-model="includeSettled" @change="load(1)">含已结清</el-checkbox>
      </div>
      <el-form :inline="true" size="small">
        <el-form-item label="货主">
          <el-select v-model="q.ownerId" clearable placeholder="全部" style="width: 130px">
            <el-option v-for="o in meta.owners" :key="o.id" :label="o.ownerName || o.ownerCode" :value="String(o.id)" />
          </el-select>
        </el-form-item>
        <el-form-item label="调出仓">
          <el-select v-model="q.fromWarehouseId" clearable placeholder="全部" style="width: 130px">
            <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName || w.warehouseCode" :value="String(w.id)" />
          </el-select>
        </el-form-item>
        <el-form-item label="调入仓">
          <el-select v-model="q.toWarehouseId" clearable placeholder="全部" style="width: 130px">
            <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName || w.warehouseCode" :value="String(w.id)" />
          </el-select>
        </el-form-item>
        <el-form-item label="批次"><el-input v-model="q.batchNo" clearable style="width: 130px" /></el-form-item>
        <el-form-item label="状态">
          <el-select v-model="q.status" clearable placeholder="全部" style="width: 110px">
            <el-option v-for="(v, k) in transitStatus" :key="k" :label="v.label" :value="k" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="load(1)">查询</el-button>
          <el-button @click="reset">重置</el-button>
        </el-form-item>
      </el-form>
      <el-table :data="rows" size="mini" border v-loading="loading">
        <el-table-column prop="transferNo" label="调拨单号" min-width="165" />
        <el-table-column prop="ownerName" label="货主" width="100" />
        <el-table-column label="调出 → 调入" min-width="165">
          <template slot-scope="{ row }">{{ row.fromWarehouseName || row.fromWarehouseId }} → {{ row.toWarehouseName || row.toWarehouseId }}</template>
        </el-table-column>
        <el-table-column label="SKU / 批次" min-width="145">
          <template slot-scope="{ row }">
            <div>{{ row.skuCode || row.skuId }} {{ row.skuName || '' }}</div>
            <div class="muted">{{ row.batchNo || '—' }} / {{ row.toLocationCode || '—' }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="outQty" label="调出" width="70" align="right" />
        <el-table-column prop="receivedQty" label="已收" width="70" align="right" />
        <el-table-column prop="diffQty" label="短少" width="70" align="right" />
        <el-table-column prop="inTransitQty" label="在途" width="70" align="right" />
        <el-table-column label="状态" width="90">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="(transitStatus[row.status] || {}).type || 'info'">
              {{ (transitStatus[row.status] || {}).label || row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="outAt" label="调出时间" min-width="150" />
      </el-table>
      <div class="pager">
        <el-pagination small layout="total, prev, pager, next" :total="total" :page-size="q.pageSize"
          :current-page="q.pageNum" @current-change="load" />
      </div>
    </el-card>
  </div>
</template>

<script>
import { transitPage, transitSummary, transferMeta, TRANSIT_STATUS } from '@/api/wms_v41'

export default {
  name: 'V41Transit',
  data () {
    return {
      transitStatus: TRANSIT_STATUS,
      q: { pageNum: 1, pageSize: 20, ownerId: '', fromWarehouseId: '', toWarehouseId: '', batchNo: '', status: '' },
      meta: { owners: [], warehouses: [] },
      summary: { rows: [], totalInTransit: '0' },
      includeSettled: false,
      rows: [], total: 0, loading: false
    }
  },
  computed: {
    routeCount () {
      return (this.summary.rows || []).reduce((sum, r) => sum + Number(r.transferCount || 0), 0)
    }
  },
  mounted () { this.loadMeta(); this.load(1) },
  methods: {
    async loadMeta () {
      const r = await transferMeta()
      const m = r.data || r
      this.meta = { owners: m.owners || [], warehouses: m.warehouses || [] }
    },
    async load (page) {
      if (typeof page === 'number') this.q.pageNum = page
      this.loading = true
      try {
        const payload = { ...this.q, onlyInTransit: !this.includeSettled }
        Object.keys(payload).forEach(k => { if (payload[k] === '' || payload[k] == null) delete payload[k] })
        const [pr, sr] = await Promise.all([transitPage(payload), transitSummary()])
        const p = pr.data || pr
        this.rows = p.records || []
        this.total = p.total || 0
        this.summary = sr.data || sr || { rows: [], totalInTransit: '0' }
      } finally { this.loading = false }
    },
    reset () {
      this.q = { pageNum: 1, pageSize: 20, ownerId: '', fromWarehouseId: '', toWarehouseId: '', batchNo: '', status: '' }
      this.includeSettled = false
      this.load(1)
    }
  }
}
</script>

<style scoped>
.v41-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v41-head { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 14px; }
.v41-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v41-head p { margin: 0; font-size: 12px; color: #64748b; }
.kpi-row { display: flex; gap: 12px; margin-bottom: 12px; }
.kpi { flex: 1; background: #fff; border: 1px solid #e2e8f0; border-radius: 8px; padding: 14px 18px; display: flex; flex-direction: column; gap: 6px; }
.kpi span { font-size: 12px; color: #64748b; }
.kpi strong { font-size: 24px; color: #2563eb; }
.box { border-radius: 8px; }
.sub-head { display: flex; justify-content: space-between; align-items: center; font-weight: 600; font-size: 13px; margin-bottom: 10px; color: #334155; }
.muted { color: #94a3b8; font-size: 11px; }
.pager { display: flex; justify-content: flex-end; margin-top: 12px; }
</style>
