<template>
  <div class="v32-page">
    <div class="v32-head">
      <div>
        <h2>订单池与优先级调度</h2>
        <p>待分配 / 已分配执行中 / 缺货挂起 三池视图；优先级调整写入操作日志留痕（F-05）</p>
      </div>
      <div class="head-actions">
        <el-select v-model="warehouseId" size="small" clearable placeholder="全部仓库" style="width: 180px" @change="load">
          <el-option v-for="w in warehouses" :key="w.id" :label="w.label" :value="String(w.id)" />
        </el-select>
        <el-button size="small" icon="el-icon-refresh" :loading="loading" @click="load">刷新</el-button>
      </div>
    </div>

    <div class="pool-cards">
      <div class="pool-card" :class="{ on: pool === 'toAllocate' }" @click="pool = 'toAllocate'">
        <label>待分配池</label><b>{{ counts.toAllocate || 0 }}</b>
      </div>
      <div class="pool-card" :class="{ on: pool === 'allocated' }" @click="pool = 'allocated'">
        <label>已分配 / 拣货中</label><b>{{ counts.allocated || 0 }}</b>
      </div>
      <div class="pool-card danger" :class="{ on: pool === 'shortage' }" @click="pool = 'shortage'">
        <label>缺货挂起池</label><b>{{ counts.shortage || 0 }}</b>
      </div>
    </div>

    <el-table :data="current" size="mini" border v-loading="loading" empty-text="该池暂无订单">
      <el-table-column prop="order_no" label="出库单号" min-width="150" />
      <el-table-column prop="order_type" label="类型" width="110" />
      <el-table-column label="仓库" width="140" show-overflow-tooltip :formatter="fmtWarehouse" />
      <el-table-column prop="status" label="状态" width="110">
        <template slot-scope="{ row }"><el-tag size="mini" :type="row.status === 'CREATED' ? 'info' : 'warning'">{{ statusText(row.status) }}</el-tag></template>
      </el-table-column>
      <el-table-column prop="priority" label="优先级" width="90" align="center" />
      <el-table-column prop="carrier" label="承运商" width="110" />
      <el-table-column prop="created_at" label="创建时间" width="160" />
      <el-table-column label="操作" width="160" align="center">
        <template slot-scope="{ row }">
          <el-button type="text" size="mini" @click="changePriority(row)">调整优先级</el-button>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script>
import { orderPools, orderPriority } from '@/api/wms_v32'
import { fetchRefOptions } from '@/api/wms_ref_options'

const STATUS_TEXT = {
  CREATED: '已创建', ALLOCATED: '已分配', PICKING: '拣货中', PACKING: '打包中',
  SHORTAGE: '缺货挂起', SHIPPED: '已发运', CANCELLED: '已取消'
}

export default {
  name: 'V32OrderPool',
  data () {
    return {
      warehouseId: '',
      warehouses: [],
      loading: false,
      pool: 'toAllocate',
      pools: { toAllocate: [], allocated: [], shortage: [] },
      counts: {}
    }
  },
  computed: {
    current () { return this.pools[this.pool] || [] }
  },
  mounted () { this.loadWarehouses(); this.load() },
  methods: {
    statusText (s) { return STATUS_TEXT[s] || s || '-' },
    fmtWarehouse (r) {
      const hit = this.warehouses.find(w => String(w.id) === String(r.warehouse_id))
      return hit ? hit.label : (r.warehouse_id || '-')
    },
    async loadWarehouses () {
      try { const o = await fetchRefOptions(); this.warehouses = o.warehouses || [] } catch (e) { this.warehouses = [] }
    },
    async load () {
      this.loading = true
      try {
        const res = await orderPools(this.warehouseId === '' ? {} : { warehouseId: this.warehouseId })
        const d = res.data || {}
        // 后端返回裸数组（toAllocate/allocated/shortage），兼容 { records: [] } 包装
        const list = (x) => (Array.isArray(x) ? x : (x && x.records) || [])
        this.pools = {
          toAllocate: list(d.toAllocate),
          allocated: list(d.allocated),
          shortage: list(d.shortage)
        }
        this.counts = d.counts || {}
      } finally { this.loading = false }
    },
    changePriority (row) {
      this.$prompt(`调整出库单 ${row.order_no} 优先级（数值越大越优先）`, '优先级调整', {
        inputValue: String(row.priority || 0),
        inputPattern: /^-?\d+$/,
        inputErrorMessage: '请输入整数'
      }).then(async ({ value }) => {
        await orderPriority(row.id, Number(value))
        this.$message.success('优先级已更新')
        this.load()
      }).catch(() => {})
    }
  }
}
</script>

<style scoped>
.v32-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v32-head { display: flex; justify-content: space-between; align-items: flex-end; margin-bottom: 14px; flex-wrap: wrap; gap: 10px; }
.v32-head h2 { margin: 0; font-size: 20px; color: #1f2a44; }
.v32-head p { margin: 4px 0 0; font-size: 12px; color: #8792a8; }
.head-actions { display: flex; gap: 10px; align-items: center; }
.pool-cards { display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px; margin-bottom: 14px; }
.pool-card { background: #fff; border: 1px solid #e8edf6; border-radius: 10px; padding: 12px 16px; cursor: pointer; transition: all 0.16s ease; }
.pool-card label { display: block; font-size: 12px; color: #8792a8; }
.pool-card b { font-size: 24px; color: #1f2a44; }
.pool-card.on { border-color: var(--app-primary); box-shadow: 0 0 0 2px var(--app-primary-soft); }
.pool-card.danger b { color: #e1251b; }
</style>
