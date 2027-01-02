<template>
  <div class="v71-page">
    <div class="v71-head">
      <div>
        <h2>V7.1 库存健康度</h2>
        <p>按 仓库×SKU 计算 呆滞天数 / 临期占比 / 周转天数 / 账实差异 → 0-100 分与 HEALTHY·WATCH·RISK 等级 · 按日幂等重算快照 · 趋势对比 · 本页只读库存口径，不改库存数量</p>
      </div>
      <div class="no-print">
        <el-button size="small" @click="loadMeta">刷新主数据</el-button>
        <el-button size="small" type="primary" @click="doCalc">计算评分(F-01)</el-button>
        <el-button size="small" type="warning" @click="doRecalc">按日重算快照(F-02)</el-button>
      </div>
    </div>

    <div class="kpis">
      <div class="kpi"><label>参与评分 SKU</label><b>{{ calc.total || 0 }}</b><small>仓库×SKU</small></div>
      <div class="kpi"><label>健康 HEALTHY</label><b>{{ gradeCount.HEALTHY || 0 }}</b><small>80-100 分</small></div>
      <div class="kpi"><label>需关注 WATCH</label><b>{{ gradeCount.WATCH || 0 }}</b><small>60-79 分</small></div>
      <div class="kpi hl"><label>风险 RISK</label><b>{{ gradeCount.RISK || 0 }}</b><small>0-59 分</small></div>
    </div>

    <el-card shadow="never" class="box">
      <div class="bar no-print">
        <el-select v-model="q.warehouseId" size="small" clearable placeholder="仓库" style="width: 165px">
          <el-option v-for="w in warehouses" :key="w.id" :label="w.warehouseName" :value="String(w.id)" />
        </el-select>
        <el-select v-model="q.skuId" size="small" clearable filterable placeholder="SKU" style="width: 185px">
          <el-option v-for="s in skus" :key="s.id" :label="s.skuCode + ' ' + s.skuName" :value="String(s.id)" />
        </el-select>
        <el-date-picker v-model="q.snapshotDate" size="small" type="date" value-format="yyyy-MM-dd" placeholder="统计日(默认今日)" style="width: 165px" />
        <el-select v-model="q.windowDays" size="small" style="width: 140px">
          <el-option label="近 7 天出库" :value="7" /><el-option label="近 30 天出库" :value="30" /><el-option label="近 90 天出库" :value="90" />
        </el-select>
        <el-button size="small" type="primary" @click="doCalc">计算评分</el-button>
        <el-button size="small" @click="loadSnapshot">查询快照</el-button>
        <el-button size="small" @click="loadTrend">趋势对比</el-button>
      </div>
      <div class="muted">口径：{{ calc.caliber || '—' }}</div>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="sub-head">F-01 健康度评分（只读计算，不落库 · 不做库存变动）</div>
      <el-table :data="calc.rows || []" size="mini" border v-loading="loading">
        <el-table-column label="仓库 / 货主 / SKU" min-width="200">
          <template slot-scope="{ row }">{{ row.warehouseId }} / {{ row.ownerId }} / {{ row.skuId }}</template>
        </el-table-column>
        <el-table-column prop="onHand" label="在库量" width="90" class-name="num" />
        <el-table-column prop="available" label="可用量" width="90" class-name="num" />
        <el-table-column prop="outQty" label="近N天出库" width="100" class-name="num" />
        <el-table-column prop="avgDailyOut" label="日均出库" width="90" class-name="num" />
        <el-table-column prop="slowMovingDays" label="呆滞天数" width="90" class-name="num" />
        <el-table-column label="临期占比" width="90" class-name="num">
          <template slot-scope="{ row }">{{ row.nearExpiryRatio }}%</template>
        </el-table-column>
        <el-table-column prop="turnoverDays" label="周转天数" width="90" class-name="num" />
        <el-table-column prop="reconcileDiff" label="账实差异" width="90" class-name="num" />
        <el-table-column label="评分" width="80" class-name="num">
          <template slot-scope="{ row }"><b>{{ row.score }}</b></template>
        </el-table-column>
        <el-table-column label="等级" width="100">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="GRADES[row.grade] ? GRADES[row.grade].type : 'info'">{{ GRADES[row.grade] ? GRADES[row.grade].label : row.grade }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="扣分明细（只读）" min-width="220">
          <template slot-scope="{ row }">
            <span class="muted">呆滞 {{ row.penalty.slowMoving }} · 临期 {{ row.penalty.nearExpiry }} · 周转 {{ row.penalty.turnover }} · 账实 {{ row.penalty.reconcile }}</span>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="sub-head">F-02 健康度快照（按日重算覆盖旧值，不留重复行）</div>
      <el-table :data="snapshots" size="mini" border v-loading="loading">
        <el-table-column prop="snapshotDate" label="快照日期" width="110" />
        <el-table-column prop="warehouseId" label="仓库" width="80" />
        <el-table-column prop="skuId" label="SKU" width="100" />
        <el-table-column prop="skuName" label="SKU 名称" min-width="140" />
        <el-table-column prop="onHand" label="在库量" width="90" class-name="num" />
        <el-table-column prop="available" label="可用量" width="90" class-name="num" />
        <el-table-column prop="slowMovingDays" label="呆滞天数" width="90" class-name="num" />
        <el-table-column label="临期占比" width="90" class-name="num">
          <template slot-scope="{ row }">{{ row.nearExpiryRatio }}%</template>
        </el-table-column>
        <el-table-column prop="turnoverDays" label="周转天数" width="90" class-name="num" />
        <el-table-column prop="reconcileDiff" label="账实差异" width="90" class-name="num" />
        <el-table-column prop="score" label="评分" width="70" class-name="num" />
        <el-table-column label="等级" width="95">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="GRADES[row.grade] ? GRADES[row.grade].type : 'info'">{{ GRADES[row.grade] ? GRADES[row.grade].label : row.grade }}</el-tag>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager no-print"><el-pagination small layout="total,prev,pager,next" :total="snapshotTotal" :current-page="sq.pageNum" :page-size="sq.pageSize" @current-change="p => { sq.pageNum = p; loadSnapshot() }" /></div>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="sub-head">F-02 趋势对比（近 {{ trend.days || 7 }} 天快照聚合）</div>
      <div class="muted" v-if="trend.compare && trend.compare.fromDate">
        对比 {{ trend.compare.fromDate }} → {{ trend.compare.toDate }}：平均分 {{ trend.compare.avgScoreDelta }}，风险 SKU {{ trend.compare.riskCountDelta }}，需关注 SKU {{ trend.compare.watchCountDelta }}
      </div>
      <el-table :data="trend.trend || []" size="mini" border>
        <el-table-column prop="snapshotDate" label="快照日期" width="110" />
        <el-table-column prop="skuCount" label="SKU 数" width="80" class-name="num" />
        <el-table-column prop="avgScore" label="平均分" width="90" class-name="num" />
        <el-table-column prop="healthyCount" label="HEALTHY" width="100" class-name="num" />
        <el-table-column prop="watchCount" label="WATCH" width="90" class-name="num" />
        <el-table-column prop="riskCount" label="RISK" width="80" class-name="num" />
      </el-table>
    </el-card>
  </div>
</template>

<script>
import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/** V7.1 库存健康度（F-01 评分 / F-02 快照与趋势）：本页只读库存口径，不改库存数量。 */
const BASE = '/api/demo'
const unwrap = (p) => Promise.resolve(p).then((r) => (r && r.data) || r)
const post = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'post', data }))
const get = (url, params) => unwrap(request({ url: BASE + url, method: 'get', params }))

const GRADES = {
  HEALTHY: { label: '健康', type: 'success' },
  WATCH: { label: '需关注', type: 'warning' },
  RISK: { label: '风险', type: 'danger' }
}

export default {
  name: 'V71InventoryHealth',
  data () {
    return {
      GRADES,
      q: { warehouseId: '', skuId: '', snapshotDate: '', windowDays: 30 },
      sq: { pageNum: 1, pageSize: 10 },
      calc: {}, gradeCount: {}, snapshots: [], snapshotTotal: 0, trend: {},
      warehouses: [], owners: [], skus: [], caliber: '', loading: false
    }
  },
  created () {
    this.loadMeta()
    this.doCalc()
    this.loadSnapshot()
    this.loadTrend()
  },
  methods: {
    async loadMeta () {
      try {
        const m = await get('/wms_inventory/v71/meta')
        this.warehouses = m.warehouses || []
        this.owners = m.owners || []
        this.skus = m.skus || []
        this.caliber = m.caliber || ''
      } catch (e) { /* ignore */ }
    },
    async doCalc () {
      this.loading = true
      try {
        const r = await post('/wms_inventory/v71/health/calc', {
          warehouseId: this.q.warehouseId, skuId: this.q.skuId,
          snapshotDate: this.q.snapshotDate, windowDays: this.q.windowDays
        })
        this.calc = r || {}
        this.gradeCount = (r && r.gradeSummary) || {}
      } catch (e) { /* ignore */ }
      this.loading = false
    },
    async doRecalc () {
      if (!this.q.warehouseId) return this.$message.warning('请先选择仓库后再按日重算快照')
      try {
        const r = await post('/wms_inventory/v71/health/snapshot/recalc', {
          requestId: newRequestId('v71-health-recalc'),
          warehouseId: this.q.warehouseId, skuId: this.q.skuId,
          snapshotDate: this.q.snapshotDate, windowDays: this.q.windowDays
        })
        this.$message.success((r.replayed ? '幂等重放：' : '') + '快照已重算 ' + r.generatedCount + ' 行（新增 ' + r.insertedCount + ' / 覆盖 ' + r.recomputedCount + '）')
        this.loadSnapshot()
        this.loadTrend()
      } catch (e) { /* ignore */ }
    },
    async loadSnapshot () {
      this.loading = true
      try {
        const r = await post('/wms_inventory/v71/health/snapshot/page', {
          pageNum: this.sq.pageNum, pageSize: this.sq.pageSize,
          warehouseId: this.q.warehouseId, skuId: this.q.skuId,
          snapshotDate: this.q.snapshotDate || ''
        })
        this.snapshots = (r && r.records) || []
        this.snapshotTotal = (r && r.total) || 0
      } catch (e) { /* ignore */ }
      this.loading = false
    },
    async loadTrend () {
      try {
        this.trend = await post('/wms_inventory/v71/health/trend', {
          warehouseId: this.q.warehouseId, skuId: this.q.skuId, days: 7
        })
      } catch (e) { /* ignore */ }
    }
  }
}
</script>

<style scoped>
.v71-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v71-head { margin-bottom: 14px; display: flex; justify-content: space-between; align-items: flex-start; }
.v71-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v71-head p { margin: 0; font-size: 12px; color: #64748b; }
.kpis { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; margin-bottom: 14px; }
.kpi { background: #fff; border: 1px solid #edf0f6; border-radius: 8px; padding: 12px 14px; }
.kpi label { font-size: 12px; color: #94a3b8; }
.kpi b { display: block; font-size: 22px; margin-top: 6px; color: #1e293b; font-variant-numeric: tabular-nums; }
.kpi.hl b { color: #e1251b; }
.kpi small { color: #94a3b8; font-size: 11px; margin-left: 4px; font-weight: 400; }
.box { border-radius: 8px; margin-bottom: 12px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; line-height: 1.8; }
.sub-head { margin: 0 0 8px; font-size: 13px; color: #475569; font-weight: 600; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.num { font-variant-numeric: tabular-nums; }
</style>
