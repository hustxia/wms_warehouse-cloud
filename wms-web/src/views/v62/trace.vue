<template>
  <div class="v62-page">
    <div class="v62-head">
      <div>
        <h2>V6.2 链路追踪与慢 SQL</h2>
        <p>X-Trace-Id 贯通查询侧 · 链路树还原 · 慢SQL阈值与TopN · 只读CSV导出（不写库存数量）</p>
      </div>
    </div>

    <div class="kpis">
      <div class="kpi hl"><label>跨度总数</label><b>{{ dash.spanTotal || 0 }}</b><small>按范围只读聚合</small></div>
      <div class="kpi"><label>P95 耗时</label><b>{{ dash.p95DurationMs || 0 }}<small>ms</small></b><small>链路跨度统计</small></div>
      <div class="kpi"><label>错误率</label><b>{{ dash.errorRatePct || 0 }}<small>%</small></b><small>含 errorMsg 的跨度</small></div>
      <div class="kpi"><label>慢 SQL 分组</label><b>{{ topGroups.length }}</b><small>按 sql_hash 聚合</small></div>
    </div>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab">
        <!-- 链路跨度 -->
        <el-tab-pane label="链路跨度" name="span">
          <div class="bar">
            <el-input v-model="q.traceId" size="small" clearable placeholder="traceId" style="width: 190px" />
            <el-select v-model="q.service" size="small" clearable placeholder="服务" style="width: 160px">
              <el-option v-for="s in services" :key="s" :label="s" :value="s" />
            </el-select>
            <el-input v-model="q.path" size="small" clearable placeholder="路径关键字" style="width: 180px" />
            <el-button size="small" type="primary" @click="loadSpan">查询</el-button>
            <el-button size="small" @click="resetSpan">重置</el-button>
            <el-button size="small" type="success" @click="loadTree" :disabled="!q.traceId">还原链路树</el-button>
            <el-button size="small" @click="openSpan">登记跨度</el-button>
            <el-button size="small" @click="doExport('TRACE')">导出CSV</el-button>
          </div>
          <el-table :data="spans" size="mini" border v-loading="loading">
            <el-table-column prop="id" label="跨度ID" width="110" />
            <el-table-column prop="traceId" label="traceId" min-width="150" show-overflow-tooltip />
            <el-table-column prop="spanId" label="spanId" min-width="150" />
            <el-table-column prop="parentSpanId" label="父spanId" min-width="150" />
            <el-table-column prop="service" label="服务" width="130" />
            <el-table-column label="方法" width="90">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(SPAN_METHODS, row.method)">{{ labelOf(SPAN_METHODS, row.method) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="path" label="路径" min-width="200" show-overflow-tooltip />
            <el-table-column prop="httpStatus" label="状态" width="72" />
            <el-table-column prop="durationMs" label="耗时ms" width="90" />
            <el-table-column label="结果" width="100">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="row.errorMsg ? 'danger' : 'success'">{{ row.errorMsg ? '异常' : '正常' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="startTime" label="开始时间" width="155" />
            <el-table-column label="操作" width="70">
              <template slot-scope="{ row }"><el-button size="mini" type="text" @click="openDetail(row)">详情</el-button></template>
            </el-table-column>
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="spanTotal" :current-page="q.pageNum" :page-size="q.pageSize" @current-change="p => { q.pageNum = p; loadSpan() }" /></div>
        </el-tab-pane>

        <!-- 慢 SQL -->
        <el-tab-pane label="慢 SQL 登记" name="slow">
          <div class="bar">
            <el-input v-model="sq.sqlHash" size="small" clearable placeholder="sqlHash" style="width: 200px" />
            <el-select v-model="sq.service" size="small" clearable placeholder="服务" style="width: 160px">
              <el-option v-for="s in services" :key="s" :label="s" :value="s" />
            </el-select>
            <el-button size="small" type="primary" @click="loadSlow">查询</el-button>
            <el-button size="small" @click="loadTop">TopN 统计</el-button>
            <el-button size="small" type="success" @click="openSlow">登记慢SQL</el-button>
            <el-button size="small" @click="doExport('SLOW_SQL')">导出CSV</el-button>
            <span class="muted">当前阈值 {{ threshold.thresholdMs }} ms（配置在 sys_dict_data）</span>
          </div>
          <el-table :data="slows" size="mini" border v-loading="loading">
            <el-table-column prop="id" label="ID" width="110" />
            <el-table-column prop="sqlHash" label="sqlHash" min-width="180" />
            <el-table-column prop="sqlText" label="SQL 摘要" min-width="260" show-overflow-tooltip />
            <el-table-column prop="paramsSummary" label="参数摘要" min-width="150" show-overflow-tooltip />
            <el-table-column prop="durationMs" label="耗时ms" width="90" />
            <el-table-column prop="rowsExamined" label="扫描行" width="100" />
            <el-table-column prop="service" label="服务" width="130" />
            <el-table-column prop="thresholdMs" label="阈值ms" width="90" />
            <el-table-column prop="recordedAt" label="登记时间" width="155" />
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="slowTotal" :current-page="sq.pageNum" :page-size="sq.pageSize" @current-change="p => { sq.pageNum = p; loadSlow() }" /></div>
          <div class="sub-head">慢 SQL TopN（按 avgDurationMs 降序）</div>
          <el-table :data="topGroups" size="mini" border>
            <el-table-column prop="sqlHash" label="sqlHash" min-width="190" />
            <el-table-column prop="count" label="次数" width="80" />
            <el-table-column prop="avgDurationMs" label="平均ms" width="100" />
            <el-table-column prop="p95DurationMs" label="P95ms" width="90" />
            <el-table-column prop="maxDurationMs" label="最大ms" width="90" />
            <el-table-column prop="sumRowsExamined" label="累计扫描行" width="120" />
            <el-table-column prop="thresholdMs" label="阈值ms" width="90" />
          </el-table>
        </el-tab-pane>

        <!-- 阈值与看板 -->
        <el-tab-pane label="阈值与健康快照" name="health">
          <div class="bar">
            <el-input v-model="th.scope" size="small" placeholder="DEFAULT 或服务名" style="width: 190px" />
            <el-input v-model="th.thresholdMs" size="small" placeholder="阈值毫秒(1~600000)" style="width: 180px" />
            <el-button size="small" type="primary" @click="saveThreshold">保存阈值</el-button>
            <el-button size="small" @click="loadThreshold">读取阈值</el-button>
            <el-button size="small" @click="loadHealth">刷新健康快照</el-button>
            <span class="muted">阈值仅影响慢 SQL 登记判定，不写库存数量</span>
          </div>
          <el-card shadow="never" class="box" v-if="health.score != null">
            <div class="sub-head">服务健康快照与健康分（只读聚合既有健康端点概念）</div>
            <div class="health-row">
              <span>健康分：<b>{{ health.score }}</b></span>
              <el-tag size="mini" :type="typeOf(HEALTH_LEVELS, health.level)">{{ labelOf(HEALTH_LEVELS, health.level) }}</el-tag>
              <span>DB：<b>{{ health.dbUp ? 'UP' : 'DOWN' }}</b></span>
              <span>错误率：<b>{{ health.errorRatePct }}%</b></span>
              <span>P95：<b>{{ health.p95DurationMs }} ms</b></span>
              <span>死信积压：<b>{{ health.deadBacklog }}</b></span>
              <span>未闭环告警：<b>{{ health.openAlerts }}</b></span>
            </div>
            <div class="muted">{{ health.formula }}</div>
          </el-card>
          <div class="bar">
            <el-select v-model="csvKind" size="small" style="width: 180px">
              <el-option v-for="(name, key) in CSV_KINDS" :key="key" :label="name" :value="key" />
            </el-select>
            <el-button size="small" @click="doExport(csvKind)">只读 CSV 导出</el-button>
          </div>
          <pre v-if="csvText">{{ csvText }}</pre>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <el-dialog title="链路树还原" :visible.sync="treeVisible" width="820px">
      <div v-if="treeData">
        <div class="sub-head">traceId：{{ treeData.traceId }} · 跨度 {{ treeData.total }} · 根 {{ treeData.rootCount }} · 最大耗时 {{ treeData.maxDurationMs }}ms · 异常 {{ treeData.errorCount }}</div>
        <el-tree :data="treeNodes" :props="{ label: 'label', children: 'children' }" default-expand-all />
      </div>
      <div slot="footer"><el-button size="small" @click="treeVisible = false">关闭</el-button></div>
    </el-dialog>

    <el-dialog title="登记链路跨度" :visible.sync="spanVisible" width="680px">
      <div class="form-grid">
        <div class="field"><label>traceId</label><el-input v-model="spanForm.traceId" size="small" placeholder="traceId" /></div>
        <div class="field"><label>spanId</label><el-input v-model="spanForm.spanId" size="small" placeholder="spanId" /></div>
        <div class="field"><label>父spanId</label><el-input v-model="spanForm.parentSpanId" size="small" placeholder="根跨度留空" /></div>
        <div class="field"><label>服务</label><el-input v-model="spanForm.service" size="small" placeholder="wms-inventory" /></div>
        <div class="field"><label>方法</label><el-select v-model="spanForm.method" size="small" style="width:100%"><el-option v-for="o in methodOpts" :key="o.value" :label="o.label" :value="o.value" /></el-select></div>
        <div class="field"><label>HTTP状态</label><el-input v-model="spanForm.httpStatus" size="small" placeholder="200" /></div>
        <div class="field wide"><label>路径</label><el-input v-model="spanForm.path" size="small" placeholder="/wms_inventory/v62/meta" /></div>
        <div class="field"><label>耗时ms</label><el-input v-model="spanForm.durationMs" size="small" placeholder="120" /></div>
        <div class="field"><label>仓库ID</label><el-input v-model="spanForm.warehouseId" size="small" placeholder="0" /></div>
        <div class="field"><label>货主ID</label><el-input v-model="spanForm.ownerId" size="small" placeholder="0" /></div>
        <div class="field wide"><label>错误信息</label><el-input v-model="spanForm.errorMsg" size="small" placeholder="正常留空" /></div>
      </div>
      <div slot="footer"><el-button size="small" @click="spanVisible = false">取消</el-button><el-button size="small" type="primary" @click="saveSpan">登记</el-button></div>
    </el-dialog>

    <el-dialog title="慢 SQL 登记" :visible.sync="slowVisible" width="680px">
      <div class="form-grid">
        <div class="field"><label>sqlHash</label><el-input v-model="slowForm.sqlHash" size="small" placeholder="SQL归一化哈希" /></div>
        <div class="field"><label>服务</label><el-input v-model="slowForm.service" size="small" placeholder="wms-inventory" /></div>
        <div class="field"><label>耗时ms</label><el-input v-model="slowForm.durationMs" size="small" placeholder="680" /></div>
        <div class="field"><label>扫描行数</label><el-input v-model="slowForm.rowsExamined" size="small" placeholder="1200" /></div>
        <div class="field wide"><label>SQL 摘要</label><el-input v-model="slowForm.sqlText" size="small" placeholder="SELECT ... WHERE trace_id = ?" /></div>
        <div class="field wide"><label>参数摘要</label><el-input v-model="slowForm.paramsSummary" size="small" placeholder="traceId=..." /></div>
      </div>
      <div slot="footer"><el-button size="small" @click="slowVisible = false">取消</el-button><el-button size="small" type="primary" @click="saveSlow">登记</el-button></div>
    </el-dialog>

    <el-dialog title="跨度详情" :visible.sync="detailVisible" width="640px">
      <pre v-if="detail">{{ pretty(detail) }}</pre>
      <div slot="footer"><el-button size="small" @click="detailVisible = false">关闭</el-button></div>
    </el-dialog>
  </div>
</template>

<script>
import {
  SPAN_METHODS, HEALTH_LEVELS, CSV_KINDS, labelOf, typeOf, optionOf,
  v62Meta, traceSpanPage, traceSpanSave, traceTree, traceSpanDetail,
  slowSqlPage, slowSqlRecord, slowSqlTop, slowSqlThreshold, slowSqlThresholdSave,
  healthSnapshot, dashboardOverview, exportCsv
} from '@/api/wms_v62'

const emptySpanQ = () => ({ pageNum: 1, pageSize: 10, traceId: '', service: '', path: '' })
const emptySlowQ = () => ({ pageNum: 1, pageSize: 10, sqlHash: '', service: '' })

export default {
  name: 'V62Trace',
  data () {
    return {
      SPAN_METHODS, HEALTH_LEVELS, CSV_KINDS, labelOf, typeOf,
      methodOpts: optionOf(SPAN_METHODS),
      tab: 'span', loading: false,
      services: ['wms-gateway', 'wms-inventory', 'wms-system', 'wms-master', 'wms-inbound', 'wms-outbound'],
      q: emptySpanQ(), spans: [], spanTotal: 0,
      sq: emptySlowQ(), slows: [], slowTotal: 0, topGroups: [],
      th: { scope: 'DEFAULT', thresholdMs: '500' }, threshold: { thresholdMs: 500 },
      health: {}, dash: {}, treeData: null, treeVisible: false,
      detail: null, detailVisible: false, csvKind: 'TRACE', csvText: '',
      spanVisible: false, slowVisible: false,
      spanForm: { traceId: '', spanId: '', parentSpanId: '', service: 'wms-inventory', method: 'GET', httpStatus: '200', path: '', durationMs: '', warehouseId: '0', ownerId: '0', errorMsg: '' },
      slowForm: { sqlHash: '', service: 'wms-inventory', durationMs: '', rowsExamined: '0', sqlText: '', paramsSummary: '' }
    }
  },
  computed: {
    treeNodes () {
      const build = (n) => ({
        label: `${n.service} · ${n.method} ${n.path} · ${n.durationMs}ms · ${n.spanId}`,
        children: (n.children || []).map(build)
      })
      return ((this.treeData && this.treeData.roots) || []).map(build)
    }
  },
  created () {
    this.loadSpan()
    this.loadSlow()
    this.loadTop()
    this.loadThreshold()
    this.loadHealth()
    this.loadDash()
    v62Meta().then((m) => {
      if (m && m.defaultThresholdMs) this.threshold.thresholdMs = m.defaultThresholdMs
    }).catch(() => {})
  },
  methods: {
    async loadSpan () {
      this.loading = true
      try { const r = await traceSpanPage({ ...this.q }); this.spans = r.records || []; this.spanTotal = r.total || 0 } catch (e) { this.$message.error(e.message || '查询失败') }
      this.loading = false
    },
    resetSpan () { this.q = emptySpanQ(); this.loadSpan() },
    async loadTree () {
      try { this.treeData = await traceTree(this.q.traceId); this.treeVisible = true } catch (e) { this.$message.error(e.message || '链路树还原失败') }
    },
    openSpan () { this.spanVisible = true },
    async saveSpan () {
      try {
        await traceSpanSave({ ...this.spanForm })
        this.$message.success('链路跨度已登记')
        this.spanVisible = false
        this.loadSpan()
      } catch (e) { this.$message.error(e.message || '登记失败') }
    },
    async openDetail (row) {
      try { this.detail = await traceSpanDetail(row.id); this.detailVisible = true } catch (e) { this.$message.error(e.message || '详情查询失败') }
    },
    async loadSlow () {
      this.loading = true
      try { const r = await slowSqlPage({ ...this.sq }); this.slows = r.records || []; this.slowTotal = r.total || 0 } catch (e) { this.$message.error(e.message || '查询失败') }
      this.loading = false
    },
    async loadTop () {
      try { const r = await slowSqlTop({ topN: 10 }); this.topGroups = r.groups || [] } catch (e) { this.$message.error(e.message || 'TopN 失败') }
    },
    openSlow () { this.slowVisible = true },
    async saveSlow () {
      try {
        await slowSqlRecord({ ...this.slowForm })
        this.$message.success('慢 SQL 已登记')
        this.slowVisible = false
        this.loadSlow()
        this.loadTop()
      } catch (e) { this.$message.error(e.message || '登记失败') }
    },
    async loadThreshold () {
      try { this.threshold = await slowSqlThreshold({ service: this.th.scope === 'DEFAULT' ? undefined : this.th.scope }); this.th.thresholdMs = String(this.threshold.thresholdMs) } catch (e) { /* ignore */ }
    },
    async saveThreshold () {
      try {
        const r = await slowSqlThresholdSave({ service: this.th.scope, thresholdMs: Number(this.th.thresholdMs) })
        this.$message.success('慢 SQL 阈值已保存：' + r.thresholdMs + 'ms')
        this.loadThreshold()
      } catch (e) { this.$message.error(e.message || '保存失败') }
    },
    async loadHealth () {
      try { this.health = await healthSnapshot({}) } catch (e) { /* ignore */ }
    },
    async loadDash () {
      try { this.dash = await dashboardOverview({}) } catch (e) { /* ignore */ }
    },
    async doExport (kind) {
      try {
        const r = await exportCsv({ kind })
        this.csvText = `${r.fileName} · ${r.rowCount} 行\n${r.csv}`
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
.health-row { display: flex; gap: 16px; align-items: center; flex-wrap: wrap; font-size: 12px; color: #475569; margin-bottom: 8px; }
.health-row b { color: #1e293b; }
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
