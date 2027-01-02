<template>
  <div class="v71-page">
    <div class="v71-head">
      <div>
        <h2>V7.1 出库履约看板</h2>
        <p>F-05 按仓库 / 波次 / 拣货员统计：待拣、在拣、短拣单数、补拣完成率、超时率 · 只读端点，不写任何库存数量、不改任何单据状态</p>
      </div>
      <div>
        <el-button size="small" @click="load">刷新</el-button>
      </div>
    </div>

    <!-- 口径说明：与 V71FulfillmentBoardService 的 caliber 同一份文案 -->
    <el-card shadow="never" class="box">
      <div class="caliber">
        <div class="sub-head">统计口径说明</div>
        <div class="muted">统计窗口：近 {{ board.windowDays || q.days }} 天（自 {{ board.windowStart || '—' }} 起，按 create_time 起算），生成时间 {{ board.generatedAt || '—' }}。</div>
        <div class="muted">待拣 = 拣货任务 PENDING；在拣 = 拣货任务 ASSIGNED / DOING；短拣单数 = 窗口内登记且未取消的补拣任务数。</div>
        <div class="muted">补拣完成率 = DONE / (补拣总数 - 已取消)；超时率 = 承诺时效 BREACHED / 承诺时效总数；临近超时率 = AT_RISK / 承诺时效总数。</div>
        <div class="muted" v-for="c in caliberRows" :key="c.key">{{ c.text }}</div>
      </div>
    </el-card>

    <div class="kpis">
      <div class="kpi hl"><label>待拣</label><b>{{ kpi.pendingCount || 0 }}</b><small>拣货任务 PENDING</small></div>
      <div class="kpi"><label>在拣</label><b>{{ kpi.pickingCount || 0 }}</b><small>ASSIGNED / DOING</small></div>
      <div class="kpi"><label>短拣单数</label><b>{{ kpi.shortCount || 0 }}</b><small>未取消的补拣任务</small></div>
      <div class="kpi"><label>补拣完成率</label><b>{{ pct(kpi.repickDoneRate) }}</b><small>完成 {{ kpi.repickDone || 0 }} 单</small></div>
      <div class="kpi"><label>超时率</label><b>{{ pct(kpi.slaBreachRate) }}</b><small>超时 {{ kpi.slaBreached || 0 }} / 共 {{ kpi.slaCount || 0 }}</small></div>
    </div>

    <el-card shadow="never" class="box">
      <div class="bar">
        <el-select v-model="q.warehouseId" size="small" clearable filterable placeholder="全部仓库" style="width: 180px">
          <el-option v-for="w in warehouses" :key="w.id" :label="w.label" :value="w.id" />
        </el-select>
        <el-input v-model="q.waveNo" size="small" clearable placeholder="波次（按波次明细筛选）" style="width: 180px" />
        <el-input v-model="q.pickerName" size="small" clearable placeholder="拣货员（按拣货员明细筛选）" style="width: 190px" />
        <el-select v-model="q.days" size="small" placeholder="统计窗口" style="width: 130px">
          <el-option label="近 7 天" :value="7" />
          <el-option label="近 30 天" :value="30" />
          <el-option label="近 90 天" :value="90" />
        </el-select>
        <el-button size="small" type="primary" @click="load">查询</el-button>
        <el-button size="small" @click="reset">重置</el-button>
        <span class="muted">波次 / 拣货员为明细表的筛选条件，仓库与窗口由后端统计。</span>
      </div>
      <el-table :data="kpiRows" size="mini" border v-loading="loading">
        <el-table-column prop="name" label="指标" min-width="170" />
        <el-table-column prop="value" label="数值" width="130" class-name="num" />
        <el-table-column prop="note" label="口径" min-width="280" show-overflow-tooltip />
      </el-table>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="sub-head">按仓库汇总</div>
      <el-table :data="byWarehouse" size="mini" border>
        <el-table-column label="仓库" min-width="150">
          <template slot-scope="{ row }">{{ warehouseName(row.warehouseId) }}</template>
        </el-table-column>
        <el-table-column prop="pending" label="待拣" width="80" class-name="num" />
        <el-table-column prop="picking" label="在拣" width="80" class-name="num" />
        <el-table-column prop="pickedDone" label="已拣完成" width="95" class-name="num" />
        <el-table-column prop="taskCount" label="拣货任务" width="95" class-name="num" />
        <el-table-column prop="shortCount" label="短拣单数" width="95" class-name="num" />
        <el-table-column prop="repickDoing" label="补拣中" width="85" class-name="num" />
        <el-table-column prop="repickDone" label="补拣完成" width="90" class-name="num" />
        <el-table-column label="补拣完成率" width="110" class-name="num">
          <template slot-scope="{ row }">{{ pct(row.repickDoneRate) }}</template>
        </el-table-column>
        <el-table-column prop="slaCount" label="承诺时效数" width="105" class-name="num" />
        <el-table-column prop="slaBreached" label="已超时" width="85" class-name="num" />
        <el-table-column label="超时率" width="95" class-name="num">
          <template slot-scope="{ row }">
            <span :class="{ danger: Number(row.slaBreached || 0) > 0 }">{{ pct(row.slaBreachRate) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="slaAtRisk" label="临近超时" width="95" class-name="num" />
      </el-table>
    </el-card>

    <el-row :gutter="12">
      <el-col :span="12">
        <el-card shadow="never" class="inner">
          <div class="sub-head">按波次（Top 50）</div>
          <el-table :data="filteredWaves" size="mini" border>
            <el-table-column prop="waveNo" label="波次号" min-width="150" />
            <el-table-column prop="pendingCnt" label="待拣" width="80" class-name="num" />
            <el-table-column prop="pickingCnt" label="在拣" width="80" class-name="num" />
            <el-table-column prop="doneCnt" label="已完成" width="85" class-name="num" />
            <el-table-column prop="taskCnt" label="任务数" width="85" class-name="num" />
            <el-table-column label="完成率" width="95" class-name="num">
              <template slot-scope="{ row }">{{ ratio(row.doneCnt, row.taskCnt) }}</template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-col>
      <el-col :span="12">
        <el-card shadow="never" class="inner">
          <div class="sub-head">按拣货员（Top 50）</div>
          <el-table :data="filteredPickers" size="mini" border>
            <el-table-column label="拣货员" min-width="140">
              <template slot-scope="{ row }">{{ row.assigneeName || ('用户#' + (row.assigneeId || '—')) }}</template>
            </el-table-column>
            <el-table-column prop="pendingCnt" label="待拣" width="80" class-name="num" />
            <el-table-column prop="pickingCnt" label="在拣" width="80" class-name="num" />
            <el-table-column prop="doneCnt" label="已完成" width="85" class-name="num" />
            <el-table-column prop="pickedQty" label="已拣数量" width="95" class-name="num" />
            <el-table-column label="完成率" width="95" class-name="num">
              <template slot-scope="{ row }">{{ ratio(row.doneCnt, row.taskCnt) }}</template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<script>
import { fulfillmentBoard, refOptions } from './api'

export default {
  name: 'V71OutboundBoard',
  data() {
    return {
      q: { warehouseId: '', waveNo: '', pickerName: '', days: 7 },
      board: {},
      warehouses: [],
      loading: false
    }
  },
  computed: {
    kpi() {
      return this.board.kpi || {}
    },
    byWarehouse() {
      return this.board.byWarehouse || []
    },
    caliberRows() {
      const c = this.board.caliber || {}
      return Object.keys(c).map((k) => ({ key: k, text: c[k] }))
    },
    filteredWaves() {
      const list = this.board.byWave || []
      const kw = (this.q.waveNo || '').trim()
      if (!kw) return list
      return list.filter((x) => String(x.waveNo || '').indexOf(kw) >= 0)
    },
    filteredPickers() {
      const list = this.board.byPicker || []
      const kw = (this.q.pickerName || '').trim()
      if (!kw) return list
      return list.filter((x) => String(x.assigneeName || '').indexOf(kw) >= 0)
    },
    kpiRows() {
      const k = this.kpi
      return [
        { name: '待拣任务数', value: k.pendingCount || 0, note: 'wms_pick_task 中 status=PENDING 的任务数' },
        { name: '在拣任务数', value: k.pickingCount || 0, note: 'wms_pick_task 中 status 为 ASSIGNED / DOING 的任务数' },
        { name: '短拣单数', value: k.shortCount || 0, note: '窗口内登记且未取消的补拣任务数' },
        { name: '补拣完成数', value: k.repickDone || 0, note: '补拣任务 status=DONE 的条数' },
        { name: '补拣完成率', value: this.pct(k.repickDoneRate), note: 'DONE / (补拣总数 - 已取消)' },
        { name: '承诺时效总数', value: k.slaCount || 0, note: '窗口内创建的承诺时效行数' },
        { name: '已超时数', value: k.slaBreached || 0, note: '承诺时效 status=BREACHED 的行数' },
        { name: '超时率', value: this.pct(k.slaBreachRate), note: 'BREACHED / 承诺时效总数' },
        { name: '临近超时数', value: k.slaAtRisk || 0, note: '承诺时效 status=AT_RISK 的行数' },
        { name: '临近超时率', value: this.pct(k.atRiskRate), note: 'AT_RISK / 承诺时效总数' }
      ]
    }
  },
  created() {
    this.init()
  },
  methods: {
    async init() {
      try {
        const data = await refOptions()
        this.warehouses = data.warehouses || []
      } catch (err) {
        this.warehouses = []
      }
      await this.load()
    },
    async load() {
      this.loading = true
      try {
        this.board = await fulfillmentBoard({ warehouseId: this.q.warehouseId, days: this.q.days })
      } catch (err) {
        this.$message.error(err.message || '履约看板统计失败')
      } finally {
        this.loading = false
      }
    },
    reset() {
      this.q = { warehouseId: '', waveNo: '', pickerName: '', days: 7 }
      this.load()
    },
    warehouseName(id) {
      const w = this.warehouses.find((x) => String(x.id) === String(id))
      return w ? w.label : '仓库#' + (id || '—')
    },
    /** 后端 rate 返回 4 位小数的比值（0.5000），这里按百分比展示 */
    pct(v) {
      if (v === null || v === undefined || v === '') return '0.00%'
      const n = Number(v)
      if (isNaN(n)) return '0.00%'
      return (n * 100).toFixed(2) + '%'
    },
    ratio(done, total) {
      const t = Number(total || 0)
      if (!t) return '0.00%'
      return ((Number(done || 0) * 100) / t).toFixed(2) + '%'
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
.inner { margin-bottom: 12px; }
.bar { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 10px; align-items: center; }
.kpis { display: grid; grid-template-columns: repeat(5, 1fr); gap: 10px; margin-bottom: 12px; }
.kpi { background: #fff; border: 1px solid #ebeef5; border-radius: 4px; padding: 10px 12px; }
.kpi.hl { border-color: #409eff; }
.kpi label { display: block; color: #909399; font-size: 12px; }
.kpi b { font-size: 20px; }
.kpi small { color: #c0c4cc; }
.sub-head { font-weight: 600; margin-bottom: 10px; font-size: 13px; }
.caliber { line-height: 20px; }
.muted { color: #909399; font-size: 12px; }
.danger { color: #f56c6c; font-weight: 600; }
</style>
