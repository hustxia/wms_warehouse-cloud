<template>
  <div class="v70-page">
    <div class="v70-head">
      <div>
        <h2>V7.0 开放平台治理</h2>
        <p>密钥轮换（宽限期 + 掩码不回显明文） · 限流策略列转行热更新零 DDL · 调用统计与 SLA · 应用健康分</p>
      </div>
      <div class="head-tag">只追加历史 · 状态机集中管理 · A4 打印兼容</div>
    </div>

    <el-tabs v-model="tab" class="no-print">
      <el-tab-pane label="密钥轮换" name="key" />
      <el-tab-pane label="限流策略" name="rate" />
      <el-tab-pane label="SLA 与应用健康" name="sla" />
    </el-tabs>

    <!-- 密钥轮换（只追加历史） -->
    <el-card v-if="tab === 'key'" shadow="never" class="box">
      <div class="sub-head">执行密钥轮换 <small>旧密钥保留宽限期，历史只追加，页面仅展示掩码</small></div>
      <div class="bar no-print">
        <el-select v-model="rot.appId" size="small" placeholder="开放应用" style="width: 220px">
          <el-option v-for="a in apps" :key="a.id" :label="a.appName + ' (' + a.appCode + ')'" :value="a.id" />
        </el-select>
        <el-input v-model="rot.reason" size="small" clearable placeholder="轮换原因" style="width: 240px" />
        <el-input v-model="rot.graceHours" size="small" clearable placeholder="宽限期小时(1~720)" style="width: 180px" />
        <el-button size="small" type="primary" @click="rotate">执行密钥轮换</el-button>
        <el-button size="small" @click="loadKeyHistory">查询轮换历史</el-button>
        <el-button size="small" type="success" @click="download('keyHistory')">导出轮换历史 CSV</el-button>
      </div>
      <el-table :data="keyRows" size="mini" border v-loading="loading">
        <el-table-column prop="id" label="历史ID" width="100" />
        <el-table-column prop="appId" label="应用ID" width="90" />
        <el-table-column prop="appCode" label="应用编码" width="130" />
        <el-table-column prop="oldKeyMask" label="旧密钥掩码" width="140" />
        <el-table-column prop="newKeyMask" label="新密钥掩码" width="140" />
        <el-table-column prop="effectiveFrom" label="生效时间" width="160" />
        <el-table-column prop="graceUntil" label="宽限截止" width="160" />
        <el-table-column prop="reason" label="轮换原因" min-width="200" show-overflow-tooltip />
        <el-table-column prop="createdBy" label="操作人" width="90" />
      </el-table>
      <div class="pager no-print"><el-pagination small layout="total,prev,pager,next" :total="keyTotal" :current-page="keyQ.pageNum" :page-size="keyQ.pageSize" @current-change="p => { keyQ.pageNum = p; loadKeyHistory() }" /></div>
      <div class="muted">轮换历史表只追加、无 deleted 列、无改删端点；明文密钥永不回显</div>
    </el-card>

    <!-- 限流策略 -->
    <el-card v-if="tab === 'rate'" shadow="never" class="box">
      <div class="sub-head">限流策略配置 <small>按 appId/端点热更新，列转行零 DDL</small></div>
      <div class="bar no-print">
        <el-select v-model="rateForm.appId" size="small" placeholder="开放应用" style="width: 210px">
          <el-option v-for="a in apps" :key="a.id" :label="a.appName + ' (' + a.appCode + ')'" :value="a.id" />
        </el-select>
        <el-input v-model="rateForm.apiPattern" size="small" clearable placeholder="端点模式(如 /wms/open/inbound*)" style="width: 230px" />
        <el-input v-model="rateForm.maxQps" size="small" clearable placeholder="最大QPS" style="width: 110px" />
        <el-input v-model="rateForm.windowSec" size="small" clearable placeholder="窗口秒" style="width: 100px" />
        <el-input v-model="rateForm.burst" size="small" clearable placeholder="突发容量" style="width: 110px" />
        <el-input v-model="rateForm.priority" size="small" clearable placeholder="优先级" style="width: 100px" />
        <el-button size="small" type="primary" @click="saveRate">保存策略</el-button>
        <el-button size="small" @click="loadRates">查询策略</el-button>
        <el-button size="small" @click="effectiveRate">解析生效策略</el-button>
        <el-button size="small" type="success" @click="download('rate')">导出 CSV</el-button>
      </div>
      <el-table :data="rateRows" size="mini" border v-loading="loading">
        <el-table-column prop="id" label="策略ID" width="100" />
        <el-table-column prop="appId" label="应用ID" width="90" />
        <el-table-column prop="appCode" label="应用编码" width="130" />
        <el-table-column prop="apiPattern" label="端点模式" min-width="190" />
        <el-table-column prop="maxQps" label="最大QPS" width="100" />
        <el-table-column prop="windowSec" label="窗口秒" width="90" />
        <el-table-column prop="burst" label="突发" width="80" />
        <el-table-column label="启用" width="90">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(ENABLED_FLAG, row.enabled)">{{ labelOf(ENABLED_FLAG, row.enabled) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="priority" label="优先级" width="90" />
        <el-table-column label="操作" width="130" class-name="no-print">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" @click="toggleRate(row)">{{ row.enabled === 1 ? '停用策略' : '启用策略' }}</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="muted">生效解析：{{ effPolicy.source || '—' }} · {{ effPolicy.apiPattern || '—' }} · {{ effPolicy.maxQps === undefined ? '—' : effPolicy.maxQps }} QPS / {{ effPolicy.windowSec || '—' }} 秒</div>
    </el-card>

    <!-- SLA 与应用健康 -->
    <el-card v-if="tab === 'sla'" shadow="never" class="box">
      <div class="sub-head">应用健康分与启用/停用 <small>SLA×50% + 成功率×20 + 限流覆盖15 + 近90天轮换15</small></div>
      <div class="bar no-print">
        <el-button size="small" type="primary" @click="loadHealth">刷新健康分</el-button>
        <el-button size="small" @click="calcSla">计算 SLA 达成率</el-button>
        <el-button size="small" type="success" @click="download('sla')">导出 SLA CSV</el-button>
      </div>
      <el-table :data="appRows" size="mini" border v-loading="loading">
        <el-table-column prop="appId" label="应用ID" width="90" />
        <el-table-column prop="appCode" label="应用编码" width="130" />
        <el-table-column prop="appName" label="应用名称" min-width="150" />
        <el-table-column label="状态" width="90">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(APP_STATUS, row.status)">{{ labelOf(APP_STATUS, row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="healthScore" label="健康分" width="90" />
        <el-table-column label="健康等级" width="100">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(HEALTH_LEVELS, row.healthLevel)">{{ labelOf(HEALTH_LEVELS, row.healthLevel) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="slaRate" label="SLA率%" width="90" />
        <el-table-column prop="totalCalls" label="总调用" width="90" />
        <el-table-column prop="avgMs" label="平均ms" width="90" />
        <el-table-column prop="p95Ms" label="P95ms" width="90" />
        <el-table-column label="操作" width="130" class-name="no-print">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" @click="toggleApp(row)">{{ row.status === 1 ? '停用应用' : '启用应用' }}</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="sub-head" style="margin-top: 16px">调用统计与 SLA 明细</div>
      <el-table :data="slaRows" size="mini" border>
        <el-table-column prop="appId" label="应用ID" width="90" />
        <el-table-column prop="appCode" label="应用编码" width="130" />
        <el-table-column prop="statDate" label="统计日期" width="110" />
        <el-table-column prop="totalCalls" label="总调用" width="90" />
        <el-table-column prop="successCalls" label="成功" width="90" />
        <el-table-column prop="failCalls" label="失败" width="90" />
        <el-table-column prop="avgMs" label="平均ms" width="90" />
        <el-table-column prop="p95Ms" label="P95ms" width="90" />
        <el-table-column prop="slaRate" label="SLA率%" width="90" />
        <el-table-column prop="targetRate" label="目标%" width="90" />
      </el-table>
      <div class="muted">SLA 达成率 = success_calls / total_calls × 100% · {{ slaResult.achieved === undefined ? '—' : (slaResult.achieved ? '达成目标' : '未达成目标') }} · {{ slaResult.caliber || '' }}</div>
    </el-card>
  </div>
</template>

<script>
import { v70Meta, openKeyRotate, openKeyHistory, openRatePage, openRateSave, openRateToggle,
  openRateEffective, openSlaPage, openSlaCalc, openAppHealth, openAppToggle, exportCsv,
  APP_STATUS, HEALTH_LEVELS, ENABLED_FLAG, labelOf, typeOf, optionOf } from '@/api/wms_v70'

export default {
  name: 'V70Openapi',
  data () {
    return {
      APP_STATUS, HEALTH_LEVELS, ENABLED_FLAG, labelOf, typeOf,
      tab: 'key', apps: [], loading: false,
      rot: { appId: '', reason: '', graceHours: '24' },
      keyQ: { pageNum: 1, pageSize: 10 }, keyRows: [], keyTotal: 0,
      rateForm: { id: null, appId: '', apiPattern: '*', maxQps: '60', windowSec: '60', burst: '10', priority: '100' },
      rateRows: [], effPolicy: {},
      appRows: [], slaRows: [], slaResult: {}
    }
  },
  created () {
    v70Meta().then(m => { this.apps = (m && m.apps) || [] }).catch(() => {})
    this.loadKeyHistory()
    this.loadRates()
    this.loadHealth()
    this.loadSla()
  },
  methods: {
    opts: optionOf,
    notify (msg, type) { this.$message && this.$message({ message: msg, type: type || 'success' }) },
    async loadKeyHistory () {
      this.loading = true
      try { const r = await openKeyHistory({ ...this.keyQ }); this.keyRows = r.records || []; this.keyTotal = r.total || 0 } catch (e) { /* ignore */ }
      this.loading = false
    },
    async rotate () {
      try {
        const r = await openKeyRotate({ ...this.rot })
        this.notify('密钥已轮换（掩码 ' + r.oldKeyMask + ' → ' + r.newKeyMask + '，宽限 ' + r.graceHours + ' 小时）')
        this.loadKeyHistory()
      } catch (e) { /* ignore */ }
    },
    async loadRates () {
      this.loading = true
      try { const r = await openRatePage({ pageNum: 1, pageSize: 50 }); this.rateRows = r.records || [] } catch (e) { /* ignore */ }
      this.loading = false
    },
    async saveRate () {
      try {
        const r = await openRateSave({ ...this.rateForm, id: this.rateForm.id || undefined })
        this.notify('限流策略已热更新（零 DDL）：' + r.apiPattern + ' / ' + r.maxQps + ' QPS')
        this.loadRates()
      } catch (e) { /* ignore */ }
    },
    async toggleRate (row) {
      try {
        await openRateToggle({ policyId: row.id, enabled: row.enabled === 1 ? 0 : 1 })
        this.notify('限流策略已' + (row.enabled === 1 ? '停用' : '启用'))
        this.loadRates()
      } catch (e) { /* ignore */ }
    },
    async effectiveRate () {
      try {
        const r = await openRateEffective({ appId: this.rateForm.appId || undefined })
        this.effPolicy = r || {}
        this.notify('生效策略来源：' + (r.source === 'POLICY' ? '策略行' : '内置默认'))
      } catch (e) { /* ignore */ }
    },
    async loadHealth () {
      try { const r = await openAppHealth({}); this.appRows = (r && r.apps) || [] } catch (e) { /* ignore */ }
    },
    async toggleApp (row) {
      try {
        const status = row.status === 1 ? 0 : 1
        await openAppToggle({ appId: row.appId, status })
        this.notify('应用状态已切换为「' + labelOf(APP_STATUS, status) + '」')
        this.loadHealth()
      } catch (e) { /* ignore */ }
    },
    async loadSla () {
      try { const r = await openSlaPage({ pageNum: 1, pageSize: 50 }); this.slaRows = r.records || [] } catch (e) { /* ignore */ }
    },
    async calcSla () {
      try {
        this.slaResult = await openSlaCalc({ appId: this.rot.appId || undefined, targetRate: 99 })
        this.notify('SLA 达成率 ' + this.slaResult.slaRate + '%（' + (this.slaResult.achieved ? '达成' : '未达成') + '）')
      } catch (e) { /* ignore */ }
    },
    async download (type) {
      try {
        const r = await exportCsv({ type })
        const blob = new Blob([r.content], { type: 'text/csv;charset=utf-8' })
        const a = document.createElement('a')
        a.href = URL.createObjectURL(blob)
        a.download = r.fileName || ('V70-' + type + '.csv')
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
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.sub-head { font-size: 14px; color: #1e293b; font-weight: 600; margin-bottom: 10px; }
.sub-head small { font-size: 11px; color: #94a3b8; font-weight: 400; margin-left: 10px; }
.muted { color: #94a3b8; font-size: 11px; margin-top: 8px; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
@media print {
  @page { size: A4; margin: 12mm; }
  body, .v70-page { background: #fff !important; padding: 0 !important; }
  .no-print, .bar, .pager, .el-tabs, .el-pagination { display: none !important; }
  .box { border: none; box-shadow: none; break-inside: avoid; }
  .el-table, .el-table th, .el-table td { font-size: 10px !important; }
}
</style>
