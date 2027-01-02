<template>
  <div class="v62-page">
    <div class="v62-head">
      <div>
        <h2>V6.2 告警状态机与运维看板</h2>
        <p>确认 / 升级 / 关闭集中状态机 · 静默窗口生效判定 · P95 / 错误率 / 慢SQL TopN / 死信积压 / 告警分类</p>
      </div>
    </div>

    <div class="kpis">
      <div class="kpi hl"><label>健康分</label><b>{{ dash.healthScore == null ? '—' : dash.healthScore }}</b><small>{{ labelOf(HEALTH_LEVELS, dash.healthLevel) }}</small></div>
      <div class="kpi"><label>P95 耗时</label><b>{{ dash.p95DurationMs || 0 }}<small>ms</small></b><small>链路跨度统计</small></div>
      <div class="kpi"><label>错误率</label><b>{{ dash.errorRatePct || 0 }}<small>%</small></b><small>只读取样</small></div>
      <div class="kpi"><label>死信积压</label><b>{{ dash.dlqBacklog || 0 }}</b><small>含 MQ 死信</small></div>
    </div>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab">
        <!-- 告警事件与状态机 -->
        <el-tab-pane label="告警事件" name="alert">
          <div class="bar">
            <el-select v-model="aq.status" size="small" clearable placeholder="状态" style="width: 130px">
              <el-option v-for="o in alertStatusOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-select v-model="aq.level" size="small" clearable placeholder="级别" style="width: 120px">
              <el-option v-for="o in levelOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-button size="small" type="primary" @click="loadAlert">查询</el-button>
            <el-button size="small" @click="resetAlert">重置</el-button>
            <el-button size="small" @click="doExport('ALERT')">导出CSV</el-button>
          </div>
          <el-table :data="alerts" size="mini" border v-loading="loading">
            <el-table-column prop="id" label="ID" width="110" />
            <el-table-column prop="eventNo" label="事件编号" min-width="170" />
            <el-table-column prop="ruleType" label="规则类型" width="140" />
            <el-table-column prop="title" label="标题" min-width="200" show-overflow-tooltip />
            <el-table-column label="级别" width="95">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(ALERT_LEVELS, row.level)">{{ labelOf(ALERT_LEVELS, row.level) }}</el-tag></template>
            </el-table-column>
            <el-table-column label="状态" width="105">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(ALERT_STATUSES, row.status)">{{ labelOf(ALERT_STATUSES, row.status) }}</el-tag></template>
            </el-table-column>
            <el-table-column label="静默" width="95">
              <template slot-scope="{ row }"><el-tag size="mini" :type="row.silenced ? 'warning' : 'success'">{{ labelOf(SILENCE_EFFECTIVE, String(!!row.silenced)) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="lastSeenAt" label="最近命中" width="150" />
            <el-table-column label="操作" width="130">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="openAction(row)">处置</el-button>
                <el-button size="mini" type="text" @click="openDetail(row)">详情</el-button>
              </template>
            </el-table-column>
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="alertTotal" :current-page="aq.pageNum" :page-size="aq.pageSize" @current-change="p => { aq.pageNum = p; loadAlert() }" /></div>
        </el-tab-pane>

        <!-- 静默窗口 -->
        <el-tab-pane label="静默窗口" name="silence">
          <div class="bar">
            <el-select v-model="sq.status" size="small" clearable placeholder="状态" style="width: 130px">
              <el-option v-for="o in silenceOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-button size="small" type="primary" @click="loadSilence">查询</el-button>
            <el-button size="small" @click="doExport('SILENCE')">导出CSV</el-button>
            <span class="muted">生效判定：NOW() 落在窗口内且 alertCode / 仓库 / 货主匹配</span>
          </div>
          <el-table :data="silences" size="mini" border v-loading="loading">
            <el-table-column prop="id" label="ID" width="110" />
            <el-table-column prop="alertCode" label="告警码" width="150" />
            <el-table-column prop="scopeWarehouseId" label="仓库" width="80" />
            <el-table-column prop="scopeOwnerId" label="货主" width="80" />
            <el-table-column prop="silenceFrom" label="开始" width="150" />
            <el-table-column prop="silenceTo" label="结束" width="150" />
            <el-table-column prop="reason" label="理由" min-width="200" show-overflow-tooltip />
            <el-table-column label="状态" width="100">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(SILENCE_STATUSES, row.status)">{{ labelOf(SILENCE_STATUSES, row.status) }}</el-tag></template>
            </el-table-column>
            <el-table-column label="操作" width="80">
              <template slot-scope="{ row }"><el-button size="mini" type="text" :disabled="row.status !== 'ACTIVE'" @click="revokeSilence(row)">撤销</el-button></template>
            </el-table-column>
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="silenceTotal" :current-page="sq.pageNum" :page-size="sq.pageSize" @current-change="p => { sq.pageNum = p; loadSilence() }" /></div>

          <div class="sub-head">创建静默窗口</div>
          <div class="bar">
            <el-input v-model="sf.alertCode" size="small" placeholder="告警码(*全部)" style="width: 150px" />
            <el-input v-model="sf.scopeWarehouseId" size="small" placeholder="仓库0" style="width: 100px" />
            <el-input v-model="sf.scopeOwnerId" size="small" placeholder="货主0" style="width: 100px" />
            <el-input v-model="sf.silenceFrom" size="small" placeholder="2027-01-02 09:00:00" style="width: 175px" />
            <el-input v-model="sf.silenceTo" size="small" placeholder="2027-01-02 10:00:00" style="width: 175px" />
            <el-input v-model="sf.reason" size="small" placeholder="静默理由" style="width: 170px" />
            <el-button size="small" type="success" @click="createSilence">创建静默</el-button>
          </div>

          <div class="sub-head">生效判定</div>
          <div class="bar">
            <el-input v-model="ef.alertCode" size="small" placeholder="告警码" style="width: 160px" />
            <el-input v-model="ef.warehouseId" size="small" placeholder="仓库ID" style="width: 110px" />
            <el-input v-model="ef.ownerId" size="small" placeholder="货主ID" style="width: 110px" />
            <el-button size="small" type="primary" @click="checkEffective">生效判定</el-button>
            <el-tag size="mini" v-if="effectiveResult" :type="effectiveResult.silenced ? 'warning' : 'success'">
              {{ labelOf(SILENCE_EFFECTIVE, String(!!effectiveResult.silenced)) }}（命中 {{ effectiveResult.matchedCount }} 个窗口）
            </el-tag>
          </div>
        </el-tab-pane>

        <!-- 运维看板 -->
        <el-tab-pane label="运维看板" name="dashboard">
          <div class="bar">
            <el-button size="small" type="primary" @click="loadDash">刷新看板</el-button>
            <span class="muted">只读聚合：P95 / 错误率 / 慢SQL TopN / 死信积压 / 告警分类</span>
          </div>
          <div class="sub-head">告警分类（按级别 / 状态）</div>
          <div class="board-row" v-if="dash.alertsByLevel">
            <span v-for="(v, k) in dash.alertsByLevel" :key="'lv-' + k">{{ labelOf(ALERT_LEVELS, k) }}：<b>{{ v }}</b></span>
            <span v-for="(v, k) in dash.alertsByStatus" :key="'st-' + k">{{ labelOf(ALERT_STATUSES, k) }}：<b>{{ v }}</b></span>
            <span>生效静默：<b>{{ dash.activeSilenceCount }}</b></span>
            <span>未关闭工单：<b>{{ dash.openTicketCount }}</b></span>
            <span>重放审计：<b>{{ dash.replayedTotal }}</b></span>
          </div>
          <div class="sub-head">慢 SQL TopN</div>
          <el-table :data="dash.slowSqlTopN || []" size="mini" border>
            <el-table-column prop="sqlHash" label="sqlHash" min-width="190" />
            <el-table-column prop="count" label="次数" width="80" />
            <el-table-column prop="avgDurationMs" label="平均ms" width="100" />
            <el-table-column prop="p95DurationMs" label="P95ms" width="90" />
            <el-table-column prop="sumRowsExamined" label="累计扫描行" width="120" />
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <el-dialog title="告警状态机处置" :visible.sync="actionVisible" width="560px">
      <div v-if="currentAlert" class="sub-head">
        事件 {{ currentAlert.eventNo }} · 当前状态：{{ labelOf(ALERT_STATUSES, currentAlert.status) }}
        · 允许动作：{{ (currentAlert.allowedActions || []).map(a => labelOf(ALERT_ACTIONS, a)).join(' / ') || '无' }}
      </div>
      <div class="form-grid">
        <div class="field"><label>动作</label>
          <el-select v-model="af.action" size="small" style="width:100%">
            <el-option v-for="o in actionOpts" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
        </div>
        <div class="field"><label>仓库ID（可选）</label><el-input v-model="af.warehouseId" size="small" placeholder="0" /></div>
        <div class="field wide"><label>处置理由</label><el-input v-model="af.reason" size="small" placeholder="确认/升级/关闭原因" /></div>
      </div>
      <div slot="footer"><el-button size="small" @click="actionVisible = false">取消</el-button><el-button size="small" type="primary" @click="submitAction">执行处置</el-button></div>
    </el-dialog>

    <el-dialog title="告警事件详情" :visible.sync="detailVisible" width="640px">
      <pre v-if="detail">{{ pretty(detail) }}</pre>
      <div slot="footer"><el-button size="small" @click="detailVisible = false">关闭</el-button></div>
    </el-dialog>
  </div>
</template>

<script>
import {
  ALERT_STATUSES, ALERT_LEVELS, ALERT_ACTIONS, SILENCE_STATUSES, SILENCE_EFFECTIVE, HEALTH_LEVELS,
  labelOf, typeOf, optionOf,
  alertPage, alertDetail, alertAction,
  silencePage, silenceCreate, silenceRevoke, silenceEffective,
  dashboardOverview, exportCsv
} from '@/api/wms_v62'

const emptyAq = () => ({ pageNum: 1, pageSize: 10, status: '', level: '' })
const emptySq = () => ({ pageNum: 1, pageSize: 10, status: '' })

export default {
  name: 'V62Alert',
  data () {
    return {
      ALERT_STATUSES, ALERT_LEVELS, ALERT_ACTIONS, SILENCE_STATUSES, SILENCE_EFFECTIVE, HEALTH_LEVELS,
      labelOf, typeOf,
      alertStatusOpts: optionOf(ALERT_STATUSES), levelOpts: optionOf(ALERT_LEVELS),
      silenceOpts: optionOf(SILENCE_STATUSES), actionOpts: optionOf(ALERT_ACTIONS),
      tab: 'alert', loading: false,
      aq: emptyAq(), alerts: [], alertTotal: 0,
      sq: emptySq(), silences: [], silenceTotal: 0,
      sf: { alertCode: '*', scopeWarehouseId: '0', scopeOwnerId: '0', silenceFrom: '', silenceTo: '', reason: '' },
      ef: { alertCode: '*', warehouseId: '', ownerId: '' }, effectiveResult: null,
      dash: {}, currentAlert: null, detail: null,
      actionVisible: false, detailVisible: false,
      af: { action: 'ACK', warehouseId: '', reason: '' }
    }
  },
  created () {
    this.loadAlert()
    this.loadSilence()
    this.loadDash()
  },
  methods: {
    async loadAlert () {
      this.loading = true
      try { const r = await alertPage({ ...this.aq }); this.alerts = r.records || []; this.alertTotal = r.total || 0 } catch (e) { this.$message.error(e.message || '查询失败') }
      this.loading = false
    },
    resetAlert () { this.aq = emptyAq(); this.loadAlert() },
    openAction (row) {
      this.currentAlert = row
      this.af = { action: (row.allowedActions || ['ACK'])[0] || 'ACK', warehouseId: '', reason: '' }
      this.actionVisible = true
    },
    async submitAction () {
      try {
        const r = await alertAction({ alertId: this.currentAlert.id, ...this.af })
        this.$message.success('告警已' + labelOf(ALERT_ACTIONS, r.action))
        this.actionVisible = false
        this.loadAlert()
        this.loadDash()
      } catch (e) { this.$message.error(e.message || '状态跃迁被拒') }
    },
    async openDetail (row) {
      try { this.detail = await alertDetail(row.id); this.detailVisible = true } catch (e) { this.$message.error(e.message || '详情查询失败') }
    },
    async loadSilence () {
      this.loading = true
      try { const r = await silencePage({ ...this.sq }); this.silences = r.records || []; this.silenceTotal = r.total || 0 } catch (e) { this.$message.error(e.message || '查询失败') }
      this.loading = false
    },
    async createSilence () {
      try {
        await silenceCreate({ ...this.sf })
        this.$message.success('静默窗口已创建')
        this.loadSilence()
      } catch (e) { this.$message.error(e.message || '创建失败') }
    },
    async revokeSilence (row) {
      try {
        await silenceRevoke({ id: row.id })
        this.$message.success('静默窗口已撤销')
        this.loadSilence()
      } catch (e) { this.$message.error(e.message || '撤销失败') }
    },
    async checkEffective () {
      try {
        this.effectiveResult = await silenceEffective({ ...this.ef })
        this.$message.success(labelOf(SILENCE_EFFECTIVE, String(!!this.effectiveResult.silenced)))
      } catch (e) { this.$message.error(e.message || '判定失败') }
    },
    async loadDash () {
      try { this.dash = await dashboardOverview({}) } catch (e) { /* ignore */ }
    },
    async doExport (kind) {
      try {
        const r = await exportCsv({ kind })
        this.$message.success('只读 CSV 导出 ' + r.rowCount + ' 行')
      } catch (e) { this.$message.error(e.message || '导出失败') }
    },
    pretty (o) { return JSON.stringify(o, null, 2) }
  }
}
</script>

<style scoped>
.v62-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v62-head { margin-bottom: 14px; }
.v62-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v62-head p { margin: 0; font-size: 12px; color: #64748b; }
.kpis { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; margin-bottom: 14px; }
.kpi { background: #fff; border: 1px solid #edf0f6; border-radius: 8px; padding: 12px 14px; }
.kpi label { font-size: 12px; color: #64748b; }
.kpi b { display: block; font-size: 22px; margin-top: 6px; color: #1e293b; font-variant-numeric: tabular-nums; }
.kpi.hl b { color: #e1251b; }
.kpi small { font-size: 11px; color: #94a3b8; font-weight: 400; margin-left: 3px; }
.box { border-radius: 8px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.sub-head { margin: 12px 0 8px; font-size: 13px; color: #475569; font-weight: 600; }
.board-row { display: flex; gap: 16px; flex-wrap: wrap; font-size: 12px; color: #475569; margin-bottom: 12px; }
.board-row b { color: #1e293b; }
.form-grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 10px 14px; }
.field label { display: block; font-size: 12px; color: #64748b; margin-bottom: 4px; }
.field.wide { grid-column: span 2; }
pre { background: #fafbfe; border: 1px solid #edf0f6; border-radius: 6px; padding: 8px; font-size: 11px; white-space: pre-wrap; word-break: break-all; max-height: 320px; overflow: auto; }
@media print {
  .v62-page { padding: 0; background: #fff; }
  .bar, .pager, .el-dialog__footer { display: none !important; }
  .box { border: none; }
  .kpi { border: 1px solid #ddd; }
  @page { size: A4; margin: 12mm; }
}
</style>
