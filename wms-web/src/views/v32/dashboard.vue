<template>
  <div class="v32-page">
    <div class="v32-head">
      <div>
        <h2>运营看板</h2>
        <p>库存 / 作业进度 / 出入库吞吐 / 异常预警 四类只读聚合，默认 60s 自动刷新</p>
      </div>
      <div class="v32-head-actions">
        <el-input v-model="warehouseId" size="small" clearable placeholder="仓库ID（可空=全部）" style="width: 180px" @change="loadAll" />
        <el-switch v-model="autoRefresh" active-text="60s 轮询" />
        <el-button size="small" icon="el-icon-refresh" :loading="loading" @click="loadAll">刷新</el-button>
        <span class="upd">{{ updatedAt || '—' }}</span>
      </div>
    </div>

    <!-- 库存看板 -->
    <el-card shadow="never" class="v32-card">
      <div slot="header" class="card-h"><span>库存看板</span><em>{{ inv.caliber }}</em></div>
      <div class="stat-grid" v-if="inv.summary">
        <div class="stat"><label>在库总量</label><b>{{ num(inv.summary.onHand) }}</b></div>
        <div class="stat"><label>可用量</label><b class="ok">{{ num(inv.summary.available) }}</b></div>
        <div class="stat"><label>已分配</label><b>{{ num(inv.summary.allocated) }}</b></div>
        <div class="stat"><label>冻结量</label><b class="warn">{{ num(inv.summary.locked) }}</b></div>
        <div class="stat"><label>批次数</label><b>{{ inv.summary.batchCount }}</b></div>
        <div class="stat"><label>30天内临期</label><b class="warn">{{ num(inv.summary.expiring30Qty) }}</b></div>
        <div class="stat"><label>已过期</label><b class="danger">{{ num(inv.summary.expiredQty) }}</b></div>
      </div>
      <el-table :data="inv.rows" size="mini" border>
        <el-table-column prop="warehouseId" label="仓库ID" width="110" />
        <el-table-column prop="onHand" label="在库" />
        <el-table-column prop="available" label="可用" />
        <el-table-column prop="allocated" label="已分配" />
        <el-table-column prop="locked" label="冻结" />
        <el-table-column prop="skuCount" label="SKU数" width="90" />
        <el-table-column prop="locationCount" label="库位数" width="90" />
      </el-table>
    </el-card>

    <div class="two-col">
      <!-- 作业进度看板 -->
      <el-card shadow="never" class="v32-card">
        <div slot="header" class="card-h"><span>作业进度看板</span><em>{{ prog.caliber }}</em></div>
        <div class="prog-row" v-for="p in progBars" :key="p.label">
          <span class="prog-label">{{ p.label }}</span>
          <el-progress :percentage="p.pct" :stroke-width="14" :color="p.color" />
          <span class="prog-val">{{ p.done }}/{{ p.total }}</span>
        </div>
        <div class="chips" v-if="prog.summary">
          <el-tag size="mini" type="info">波次：{{ mapText(prog.summary.byWaveStatus) }}</el-tag>
          <el-tag size="mini" type="info">任务池：{{ mapText(prog.summary.byTaskStatus) }}</el-tag>
          <el-tag size="mini" type="info">拣货：{{ mapText(prog.summary.byPickStatus) }}</el-tag>
        </div>
        <el-table :data="prog.rows" size="mini" border style="margin-top: 10px" max-height="220">
          <el-table-column prop="waveNo" label="波次号" min-width="140" show-overflow-tooltip />
          <el-table-column prop="status" label="状态" width="100" />
          <el-table-column prop="taskCount" label="任务" width="70" />
          <el-table-column prop="doneCount" label="完成" width="70" />
          <el-table-column label="进度" width="90">
            <template slot-scope="{ row }">{{ pct(row.progressRate) }}</template>
          </el-table-column>
        </el-table>
      </el-card>

      <!-- 异常预警看板 -->
      <el-card shadow="never" class="v32-card">
        <div slot="header" class="card-h"><span>异常预警看板</span><em>{{ alert.caliber }}</em></div>
        <div class="stat-grid small" v-if="alert.summary">
          <div class="stat"><label>未关闭异常</label><b class="danger">{{ alert.summary.openExceptions }}</b></div>
          <div class="stat"><label>处理中异常</label><b class="warn">{{ alert.summary.handlingExceptions }}</b></div>
          <div class="stat"><label>待审调整单</label><b>{{ alert.summary.adjustInApproval }}</b></div>
          <div class="stat"><label>未处理预警</label><b class="danger">{{ alert.summary.openAlerts }}</b></div>
          <div class="stat"><label>高危预警</label><b class="danger">{{ alert.summary.highOpenAlerts }}</b></div>
          <div class="stat"><label>未读通知</label><b class="warn">{{ alert.summary.unreadNotifies }}</b></div>
        </div>
        <el-table :data="alert.rows" size="mini" border max-height="140">
          <el-table-column prop="exceptionType" label="异常类型" />
          <el-table-column prop="total" label="总数" width="80" />
          <el-table-column prop="openCount" label="未关闭" width="80" />
        </el-table>
        <el-table :data="alert.alerts" size="mini" border style="margin-top: 8px" max-height="160">
          <el-table-column prop="title" label="最近预警事件" min-width="140" show-overflow-tooltip />
          <el-table-column prop="level" label="等级" width="80" />
          <el-table-column prop="status" label="状态" width="80" />
          <el-table-column prop="notifyCount" label="通知" width="60" />
        </el-table>
      </el-card>
    </div>

    <div class="two-col">
      <!-- 入库吞吐 -->
      <el-card shadow="never" class="v32-card">
        <div slot="header" class="card-h"><span>入库实时看板（按小时）</span><em>{{ inb.caliber }}</em></div>
        <div class="chart" v-if="inb.rows">
          <div class="bar-wrap" v-for="h in inb.rows" :key="h.hour" :title="`${h.label} 入库 ${h.qty}（${h.count}笔）`">
            <div class="bar in" :style="{ height: barH(h.qty, inbMax) }"></div>
            <span class="bar-x">{{ h.hour % 3 === 0 ? h.hour : '' }}</span>
          </div>
        </div>
        <div class="chart-foot" v-if="inb.summary">
          合计 <b>{{ num(inb.summary.totalQty) }}</b>（{{ inb.summary.totalCount }} 笔），峰值时段
          <b>{{ String(inb.summary.peakHour).padStart(2, '0') }}:00</b>
        </div>
      </el-card>
      <!-- 出库吞吐 -->
      <el-card shadow="never" class="v32-card">
        <div slot="header" class="card-h"><span>出库实时看板（按小时）</span><em>{{ outb.caliber }}</em></div>
        <div class="chart" v-if="outb.rows">
          <div class="bar-wrap" v-for="h in outb.rows" :key="h.hour" :title="`${h.label} 出库 ${h.qty}（${h.count}笔）`">
            <div class="bar out" :style="{ height: barH(h.qty, outbMax) }"></div>
            <span class="bar-x">{{ h.hour % 3 === 0 ? h.hour : '' }}</span>
          </div>
        </div>
        <div class="chart-foot" v-if="outb.summary">
          合计 <b>{{ num(outb.summary.totalQty) }}</b>（{{ outb.summary.totalCount }} 笔），峰值时段
          <b>{{ String(outb.summary.peakHour).padStart(2, '0') }}:00</b>
        </div>
      </el-card>
    </div>
  </div>
</template>

<script>
import {
  dashboardInventory, dashboardProgress, dashboardInbound, dashboardOutbound, dashboardExceptionAlert
} from '@/api/wms_v32'

export default {
  name: 'V32Dashboard',
  data () {
    return {
      warehouseId: '',
      autoRefresh: true,
      loading: false,
      timer: null,
      updatedAt: '',
      inv: {},
      prog: {},
      inb: {},
      outb: {},
      alert: {}
    }
  },
  computed: {
    progBars () {
      const s = this.prog.summary
      if (!s) return []
      return [
        { label: '波次完成率', pct: this.pct(s.waveCompletionRate), done: s.waveDone, total: s.waveTotal, color: '#4d7cfe' },
        { label: '任务完成率', pct: this.pct(s.taskCompletionRate), done: s.taskDone, total: s.taskTotal, color: '#12b76a' },
        { label: '拣货完成率', pct: this.pct(s.pickCompletionRate), done: s.pickDone, total: s.pickTotal, color: '#f79009' }
      ]
    },
    inbMax () {
      return Math.max(1, ...((this.inb.rows || []).map(r => Number(r.qty) || 0)))
    },
    outbMax () {
      return Math.max(1, ...((this.outb.rows || []).map(r => Number(r.qty) || 0)))
    }
  },
  watch: {
    autoRefresh (v) {
      if (v) this.startTimer()
      else this.stopTimer()
    }
  },
  mounted () {
    this.loadAll()
    this.startTimer()
  },
  beforeDestroy () {
    this.stopTimer()
  },
  methods: {
    params () {
      return this.warehouseId === '' || this.warehouseId === null ? {} : { warehouseId: this.warehouseId }
    },
    async loadAll () {
      this.loading = true
      const p = this.params()
      try {
        const [inv, prog, inb, outb, alert] = await Promise.all([
          dashboardInventory(p), dashboardProgress(p), dashboardInbound(p), dashboardOutbound(p),
          dashboardExceptionAlert(p)
        ])
        this.inv = inv.data || {}
        this.prog = prog.data || {}
        this.inb = inb.data || {}
        this.outb = outb.data || {}
        this.alert = alert.data || {}
        this.updatedAt = (this.inv && this.inv.updatedAt) || ''
      } finally {
        this.loading = false
      }
    },
    startTimer () {
      this.stopTimer()
      this.timer = setInterval(() => { this.loadAll() }, 60000)
    },
    stopTimer () {
      if (this.timer) { clearInterval(this.timer); this.timer = null }
    },
    num (v) { return v === null || v === undefined ? '0' : Number(v) },
    pct (r) {
      const n = Number(r || 0) * 100
      return Math.max(0, Math.min(100, Math.round(n)))
    },
    barH (qty, max) {
      const h = Math.round((Number(qty || 0) / max) * 100)
      return (h > 0 ? Math.max(h, 4) : 0) + '%'
    },
    mapText (m) {
      if (!m) return '—'
      return Object.keys(m).map(k => `${k}:${m[k]}`).join(' / ') || '—'
    }
  }
}
</script>

<style scoped>
.v32-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v32-head { display: flex; justify-content: space-between; align-items: flex-end; margin-bottom: 14px; flex-wrap: wrap; gap: 10px; }
.v32-head h2 { margin: 0; font-size: 20px; color: #1f2a44; }
.v32-head p { margin: 4px 0 0; font-size: 12px; color: #8792a8; }
.v32-head-actions { display: flex; align-items: center; gap: 10px; }
.upd { font-size: 12px; color: #8792a8; }
.v32-card { margin-bottom: 14px; border-radius: 10px; }
.card-h { display: flex; justify-content: space-between; align-items: baseline; font-weight: 600; color: #1f2a44; }
.card-h em { font-style: normal; font-weight: 400; font-size: 11px; color: #98a2b3; margin-left: 10px; }
.stat-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(120px, 1fr)); gap: 10px; margin-bottom: 12px; }
.stat-grid.small { grid-template-columns: repeat(3, 1fr); }
.stat { background: #f8fafc; border: 1px solid #eef1f6; border-radius: 8px; padding: 8px 10px; }
.stat label { display: block; font-size: 11px; color: #8792a8; }
.stat b { font-size: 18px; color: #1f2a44; }
.stat b.ok { color: #12b76a; }
.stat b.warn { color: #f79009; }
.stat b.danger { color: #e1251b; }
.two-col { display: grid; grid-template-columns: 1fr 1fr; gap: 14px; }
@media (max-width: 1100px) { .two-col { grid-template-columns: 1fr; } }
.prog-row { display: grid; grid-template-columns: 96px 1fr 70px; align-items: center; gap: 10px; margin-bottom: 10px; }
.prog-label { font-size: 12px; color: #5a6478; }
.prog-val { font-size: 12px; color: #1f2a44; text-align: right; }
.chips { display: flex; gap: 6px; flex-wrap: wrap; }
.chart { display: flex; align-items: flex-end; gap: 3px; height: 150px; padding-top: 10px; }
.bar-wrap { flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: flex-end; height: 100%; }
.bar { width: 80%; border-radius: 3px 3px 0 0; transition: height 0.3s ease; }
.bar.in { background: linear-gradient(180deg, #4d7cfe, #7ea6ff); }
.bar.out { background: linear-gradient(180deg, #e1251b, #ff8a7a); }
.bar-x { font-size: 10px; color: #98a2b3; height: 14px; }
.chart-foot { margin-top: 8px; font-size: 12px; color: #5a6478; }
.chart-foot b { color: #1f2a44; }
</style>
