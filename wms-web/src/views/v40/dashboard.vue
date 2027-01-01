<template>
  <div class="v32-page">
    <div class="v32-head">
      <div>
        <h2>V4.0 多货主看板与强隔离</h2>
        <p>在库 / 可用 / 冻结 / 临期 / 呆滞 / 周转率一律从库存快照与流水聚合；货主越权查询 403、库存写 40001（F-01/F-08/F-10）</p>
      </div>
      <div class="head-actions">
        <el-select v-model="ownerId" size="small" clearable placeholder="全部货主" style="width: 200px" @change="loadAll">
          <el-option v-for="o in ownerOptions" :key="o.id" :label="o.label" :value="String(o.id)" />
        </el-select>
        <el-button size="small" type="primary" icon="el-icon-refresh" @click="loadAll">刷新</el-button>
      </div>
    </div>

    <el-row :gutter="12">
      <el-col :span="4" v-for="k in kpis" :key="k.label">
        <el-card shadow="never" class="kpi">
          <div class="kpi-label">{{ k.label }}</div>
          <div class="kpi-value">{{ k.value }}</div>
        </el-card>
      </el-col>
    </el-row>

    <el-card shadow="never" class="box" style="margin-top: 12px">
      <div class="sub-head">
        <span>货主范围库存（按当前用户授权自动过滤）</span>
        <el-tag size="mini" type="info">口径：库存快照</el-tag>
      </div>
      <el-table :data="invRows" size="mini" border v-loading="loading">
        <el-table-column label="货主" width="150" show-overflow-tooltip :formatter="fmtOwner" />
        <el-table-column label="仓库" width="140" show-overflow-tooltip :formatter="fmtWarehouse" />
        <el-table-column label="库位" width="120" show-overflow-tooltip :formatter="fmtLocation" />
        <el-table-column label="SKU" width="160" show-overflow-tooltip :formatter="fmtSku" />
        <el-table-column prop="batchNo" label="批次" width="120" />
        <el-table-column prop="qtyOnHand" label="在库" width="100" />
        <el-table-column prop="qtyAvailable" label="可用" width="100" />
        <el-table-column prop="expiryDate" label="效期" />
      </el-table>
    </el-card>

    <el-card shadow="never" class="box" style="margin-top: 12px">
      <div class="sub-head"><span>按货主操作审计（开放 API 调用与留痕）</span></div>
      <el-table :data="auditRows" size="mini" border v-loading="loading">
        <el-table-column prop="source" label="来源" width="130" />
        <el-table-column prop="operator" label="调用方" width="130" />
        <el-table-column label="货主" width="150" show-overflow-tooltip
          :formatter="fmtOwner" />
        <el-table-column prop="apiPath" label="接口/对象" min-width="220" show-overflow-tooltip />
        <el-table-column prop="errorMsg" label="说明/原因" min-width="160" show-overflow-tooltip />
        <el-table-column prop="statusCode" label="状态" width="80" />
        <el-table-column prop="createTime" label="时间" width="160" />
      </el-table>
    </el-card>
  </div>
</template>

<script>
import { ownerDashboard, ownerScopePage, auditPage } from '@/api/wms_v40'
import { fetchRefOptions } from '@/api/wms_ref_options'
export default {
  name: 'V40Dashboard',
  data () {
    return {
      ownerId: '', loading: false, summary: {}, rows: [], invRows: [], auditRows: [],
      ownerOptions: []
    }
  },
  computed: {
    kpis () {
      const s = this.summary || {}
      return [
        { label: '在库量', value: s.onHand || 0 },
        { label: '可用量', value: s.available || 0 },
        { label: '已分配', value: s.allocated || 0 },
        { label: '冻结量', value: s.locked || 0 },
        { label: '30天临期', value: s.expiring30 || 0 },
        { label: '90天呆滞', value: s.slowMoving90 || 0 }
      ]
    }
  },
  mounted () { this.loadOwnerOptions(); this.loadAll() },
  methods: {
    fmtOwner (r) { return r.ownerName || r.ownerId || '-' },
    fmtWarehouse (r) { return r.warehouseName || r.warehouseId || '-' },
    fmtLocation (r) { return r.locationCode || r.locationId || '-' },
    fmtSku (r) { return r.skuName || r.skuId || '-' },
    async loadOwnerOptions () {
      try {
        const o = await fetchRefOptions()
        this.ownerOptions = o.owners || []
      } catch (e) {
        this.ownerOptions = []
      }
    },
    async loadAll () {
      this.loading = true
      try {
        const params = this.ownerId ? { ownerId: this.ownerId } : {}
        const dr = await ownerDashboard(params)
        const d = dr.data || dr
        this.summary = d.summary || {}
        this.rows = d.rows || []
        const pr = await ownerScopePage({ ...params, pageNum: 1, pageSize: 20 })
        this.invRows = (pr.data || pr).records || []
        const ar = await auditPage({ ...params, pageNum: 1, pageSize: 20 })
        this.auditRows = (ar.data || ar).records || []
      } finally { this.loading = false }
    }
  }
}
</script>

<style scoped>
.kpi { text-align: center; padding: 6px 0; }
.kpi-label { font-size: 12px; color: #909399; }
.kpi-value { font-size: 20px; font-weight: 600; margin-top: 4px; }
.sub-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px; font-weight: 600; }
</style>
