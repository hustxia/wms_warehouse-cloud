<template>
  <div class="v71-page">
    <div class="v71-head">
      <div>
        <h2>V7.1 收货-上架闭环看板</h2>
        <p>F-05 按仓库 / 时间窗统计：超收次数、短收次数、拦截次数、未闭环差异数、上架覆盖率（按建议库位执行占比）</p>
      </div>
      <div>
        <el-button size="small" @click="load">刷新</el-button>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <div class="bar">
        <el-select v-model="q.warehouseId" size="small" clearable filterable placeholder="全部仓库" style="width: 200px">
          <el-option v-for="w in warehouses" :key="w.id" :label="w.warehouseName || w.id" :value="w.id" />
        </el-select>
        <el-select v-model="q.days" size="small" placeholder="时间窗" style="width: 150px">
          <el-option label="近 7 天" :value="7" />
          <el-option label="近 30 天" :value="30" />
          <el-option label="近 90 天" :value="90" />
          <el-option label="全部" :value="0" />
        </el-select>
        <el-button size="small" type="primary" @click="load">查询</el-button>
      </div>

      <div class="kpis">
        <div class="kpi hl"><label>超收次数</label><b>{{ data.overCount || 0 }}</b><small>实收 &gt; 预期</small></div>
        <div class="kpi"><label>短收次数</label><b>{{ data.shortCount || 0 }}</b><small>实收 &lt; 预期</small></div>
        <div class="kpi"><label>容差拦截次数</label><b>{{ data.blockCount || 0 }}</b><small>决策 BLOCK</small></div>
        <div class="kpi"><label>未闭环差异</label><b>{{ data.openDiffCount || 0 }}</b><small>OPEN + HANDLED</small></div>
        <div class="kpi"><label>上架覆盖率</label><b>{{ data.coverageRate || 0 }}%</b><small>按建议库位执行占比</small></div>
      </div>

      <el-row :gutter="12">
        <el-col :span="12">
          <div class="sub-head">明细口径</div>
          <el-table :data="rows" size="mini" border>
            <el-table-column prop="name" label="指标" min-width="180" />
            <el-table-column prop="value" label="数值" width="120" class-name="num" />
            <el-table-column prop="note" label="口径说明" min-width="240" show-overflow-tooltip />
          </el-table>
        </el-col>
        <el-col :span="12">
          <div class="sub-head">差异方向分布</div>
          <el-table :data="byDirection" size="mini" border>
            <el-table-column label="方向" width="140">
              <template slot-scope="{ row }">{{ labelOf(DIFF_DIRECTIONS, row.direction) }}</template>
            </el-table-column>
            <el-table-column prop="cnt" label="条数" width="120" class-name="num" />
            <el-table-column label="占比" min-width="140">
              <template slot-scope="{ row }">{{ pct(row.cnt) }}</template>
            </el-table-column>
          </el-table>
          <div class="muted" style="margin-top: 10px">
            覆盖率 = （上架任务数 - 覆盖建议库位任务数）/ 上架任务数；覆盖留痕与差异台账均为只读展示。
          </div>
        </el-col>
      </el-row>
    </el-card>
  </div>
</template>

<script>
import { DIFF_DIRECTIONS, labelOf, v71Meta, statsSummary } from './api'

export default {
  name: 'V71InboundDashboard',
  data() {
    return {
      DIFF_DIRECTIONS,
      warehouses: [],
      q: { warehouseId: '', days: 30 },
      data: {}
    }
  },
  computed: {
    byDirection() {
      return this.data.byDirection || []
    },
    rows() {
      const d = this.data
      return [
        { name: '超收次数', value: d.overCount || 0, note: 'wms_receive_diff 中 direction=OVER 的登记条数' },
        { name: '短收次数', value: d.shortCount || 0, note: 'wms_receive_diff 中 direction=SHORT 的登记条数' },
        { name: '差异总数', value: d.diffTotal || 0, note: '时间窗内登记的收货差异总数' },
        { name: '未闭环差异数', value: d.openDiffCount || 0, note: 'status 为 OPEN / HANDLED 的差异条数' },
        { name: '容差校验次数', value: d.checkTotal || 0, note: 'wms_receive_tolerance_log 决策日志条数（只追加）' },
        { name: '容差拦截次数', value: d.blockCount || 0, note: '决策为 BLOCK 的条数（超容差拦截）' },
        { name: '容差提示次数', value: d.warnCount || 0, note: '决策为 WARN 的条数（提示放行）' },
        { name: '上架任务数', value: d.putawayTotal || 0, note: 'wms_putaway_task 在时间窗内的任务条数' },
        { name: '覆盖建议库位次数', value: d.overrideCount || 0, note: 'wms_putaway_override_log 留痕条数' },
        { name: '按建议上架次数', value: d.followedCount || 0, note: '上架任务数 - 覆盖建议库位次数' },
        { name: '上架覆盖率(%)', value: d.coverageRate || 0, note: '按建议库位执行占比，保留 2 位小数' }
      ]
    }
  },
  created() {
    this.init()
  },
  methods: {
    labelOf,
    pct(cnt) {
      const total = this.byDirection.reduce((s, x) => s + Number(x.cnt || 0), 0)
      if (!total) return '0%'
      return ((Number(cnt || 0) * 100) / total).toFixed(2) + '%'
    },
    async init() {
      const meta = await v71Meta()
      this.warehouses = meta.warehouses || []
      await this.load()
    },
    async load() {
      this.data = await statsSummary({ warehouseId: this.q.warehouseId, days: this.q.days })
    }
  }
}
</script>

<style scoped>
.v71-page { padding: 12px; }
.v71-head { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 12px; }
.v71-head h2 { margin: 0 0 4px; font-size: 18px; }
.v71-head p { margin: 0; color: #909399; font-size: 12px; }
.box { margin-bottom: 12px; }
.bar { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 12px; align-items: center; }
.kpis { display: grid; grid-template-columns: repeat(5, 1fr); gap: 10px; margin-bottom: 14px; }
.kpi { background: #fff; border: 1px solid #ebeef5; border-radius: 4px; padding: 10px 12px; }
.kpi.hl { border-color: #409eff; }
.kpi label { display: block; color: #909399; font-size: 12px; }
.kpi b { font-size: 20px; }
.kpi small { color: #c0c4cc; }
.sub-head { font-weight: 600; margin-bottom: 10px; font-size: 13px; }
.muted { color: #909399; font-size: 12px; line-height: 20px; }
</style>
