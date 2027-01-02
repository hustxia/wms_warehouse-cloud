<template>
  <div class="v70-page">
    <div class="v70-head">
      <div>
        <h2>V7.0 报表订阅与导出任务</h2>
        <p>统一报表目录 · 模拟异步生成（ENABLED → RUNNING → DONE）· 记录任务状态，不写库存数量</p>
      </div>
      <div class="head-tag">状态机条件 UPDATE · A4 打印兼容</div>
    </div>

    <el-card shadow="never" class="box no-print">
      <div class="sub-head">订阅任务表单</div>
      <div class="bar">
        <el-select v-model="form.reportCode" size="small" placeholder="报表编码" style="width: 190px">
          <el-option v-for="(name, code) in reportNames" :key="code" :label="name" :value="code" />
        </el-select>
        <el-select v-model="form.scope" size="small" placeholder="统计范围" style="width: 130px">
          <el-option v-for="o in opts(SCOPES)" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select v-model="form.granularity" size="small" placeholder="粒度" style="width: 110px">
          <el-option v-for="o in opts(GRANULARITIES)" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-input v-model="form.receiver" size="small" clearable placeholder="接收人邮箱" style="width: 200px" />
        <el-select v-model="form.format" size="small" style="width: 100px">
          <el-option label="CSV" value="CSV" />
        </el-select>
        <el-button size="small" type="primary" @click="save">保存订阅</el-button>
        <el-button size="small" @click="resetForm">重置表单</el-button>
      </div>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="bar no-print">
        <el-select v-model="q.status" size="small" clearable placeholder="任务状态" style="width: 140px">
          <el-option v-for="o in opts(SUBSCRIPTION_STATUS)" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select v-model="q.reportCode" size="small" clearable placeholder="报表编码" style="width: 190px">
          <el-option v-for="(name, code) in reportNames" :key="code" :label="name" :value="code" />
        </el-select>
        <el-input v-model="q.receiver" size="small" clearable placeholder="接收人" style="width: 160px" />
        <el-button size="small" type="primary" @click="load">查询任务</el-button>
        <el-button size="small" type="success" @click="download">导出 CSV</el-button>
      </div>
      <el-table :data="records" size="mini" border v-loading="loading">
        <el-table-column prop="id" label="任务ID" width="100" />
        <el-table-column prop="taskNo" label="任务编号" min-width="180" />
        <el-table-column prop="reportCode" label="报表编码" width="150" />
        <el-table-column label="统计范围" width="100">
          <template slot-scope="{ row }">{{ labelOf(SCOPES, row.scope) }}</template>
        </el-table-column>
        <el-table-column label="粒度" width="90">
          <template slot-scope="{ row }">{{ labelOf(GRANULARITIES, row.granularity) }}</template>
        </el-table-column>
        <el-table-column prop="receiver" label="接收人" min-width="160" />
        <el-table-column prop="format" label="格式" width="80" />
        <el-table-column label="状态" width="100">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(SUBSCRIPTION_STATUS, row.status)">{{ labelOf(SUBSCRIPTION_STATUS, row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="lastRunAt" label="最近运行" width="160" />
        <el-table-column prop="resultSummary" label="生成摘要" min-width="220" show-overflow-tooltip />
        <el-table-column label="操作" width="210" class-name="no-print">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" :disabled="row.status !== 'ENABLED'" @click="run(row)">模拟异步生成</el-button>
            <el-button size="mini" type="text" v-if="row.status === 'ENABLED'" @click="toggle(row, 'PAUSED')">暂停</el-button>
            <el-button size="mini" type="text" v-if="row.status === 'PAUSED'" @click="toggle(row, 'ENABLED')">启用</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager no-print"><el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize" @current-change="p => { q.pageNum = p; load() }" /></div>
      <div class="muted">状态机：ENABLED ⇄ PAUSED，执行 ENABLED → RUNNING → DONE；条件 UPDATE 影响行数=1；CSV 模拟生成只读快照</div>
    </el-card>
  </div>
</template>

<script>
import { v70Meta, subscriptionPage, subscriptionSave, subscriptionRun, subscriptionToggle,
  exportCsv, SCOPES, GRANULARITIES, SUBSCRIPTION_STATUS, labelOf, typeOf, optionOf } from '@/api/wms_v70'

const emptyQ = () => ({ pageNum: 1, pageSize: 10, status: '', reportCode: '', receiver: '' })
const emptyForm = () => ({ id: null, reportCode: 'INVENTORY_AGE', scope: 'WAREHOUSE', granularity: 'DAILY', receiver: '', format: 'CSV' })

export default {
  name: 'V70Subscription',
  data () {
    return {
      SCOPES, GRANULARITIES, SUBSCRIPTION_STATUS, labelOf, typeOf,
      q: emptyQ(), form: emptyForm(), reportNames: {},
      records: [], total: 0, loading: false
    }
  },
  created () {
    v70Meta().then(m => {
      const codes = (m && m.enums && m.enums.reportCodes) || []
      const names = { DASHBOARD: '多维经营看板', INVENTORY_AGE: '库龄分析报表', TURNOVER_RATE: '周转率报表',
        SLOW_MOVING: '呆滞料报表', THROUGHPUT: '吞吐日报', PICK_EFFICIENCY: '拣货效率报表',
        OWNER_BILLING: '货主账单报表', SLA_REPORT: '开放API SLA 报表' }
      const out = {}
      codes.forEach(c => { out[c] = names[c] || c })
      this.reportNames = out
    }).catch(() => {})
    this.load()
  },
  methods: {
    opts: optionOf,
    notify (msg, type) { this.$message && this.$message({ message: msg, type: type || 'success' }) },
    async load () {
      this.loading = true
      try { const r = await subscriptionPage({ ...this.q }); this.records = r.records || []; this.total = r.total || 0 } catch (e) { /* ignore */ }
      this.loading = false
    },
    resetForm () { this.form = emptyForm() },
    async save () {
      try {
        const r = await subscriptionSave({ ...this.form })
        this.notify('订阅任务已保存：' + (r.taskNo || r.id))
        this.load()
      } catch (e) { /* ignore */ }
    },
    async run (row) {
      try {
        const r = await subscriptionRun({ subscriptionId: row.id })
        this.notify(r.stateTransition + '，生成 ' + r.generatedRows + ' 行 CSV（不写库存）')
        this.load()
      } catch (e) { /* ignore */ }
    },
    async toggle (row, status) {
      try {
        await subscriptionToggle({ subscriptionId: row.id, status })
        this.notify('订阅状态已切换为「' + labelOf(SUBSCRIPTION_STATUS, status) + '」')
        this.load()
      } catch (e) { /* ignore */ }
    },
    async download () {
      try {
        const r = await exportCsv({ type: 'subscription', reportCode: this.q.reportCode || undefined })
        const blob = new Blob([r.content], { type: 'text/csv;charset=utf-8' })
        const a = document.createElement('a')
        a.href = URL.createObjectURL(blob)
        a.download = r.fileName || 'V70-subscription.csv'
        a.click()
        URL.revokeObjectURL(a.href)
        this.notify('只读导出 ' + (r.rowCount || 0) + ' 行 CSV')
      } catch (e) { /* ignore */ }
    }
  }
}
</script>

<style scoped>
.v70-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v70-head { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 14px; }
.v70-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v70-head p { margin: 0; font-size: 12px; color: #64748b; }
.head-tag { font-size: 11px; color: #e1251b; background: rgba(225,37,27,.09); padding: 5px 10px; border-radius: 6px; }
.box { border-radius: 8px; margin-bottom: 14px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 8px; flex-wrap: wrap; }
.sub-head { font-size: 14px; color: #1e293b; font-weight: 600; margin-bottom: 10px; }
.muted { color: #94a3b8; font-size: 11px; margin-top: 8px; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
@media print {
  @page { size: A4; margin: 12mm; }
  body, .v70-page { background: #fff !important; padding: 0 !important; }
  .no-print, .bar, .pager, .el-pagination { display: none !important; }
  .box { border: none; box-shadow: none; break-inside: avoid; }
  .el-table, .el-table th, .el-table td { font-size: 10px !important; }
}
</style>
