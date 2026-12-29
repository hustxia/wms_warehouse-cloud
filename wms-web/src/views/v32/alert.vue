<template>
  <div class="v32-page">
    <div class="v32-head">
      <div>
        <h2>预警中心与站内通知</h2>
        <p>规则 CRUD、手动扫描（定时默认关）、事件去重与站内信未读/已读（F-09）</p>
      </div>
      <el-button size="small" icon="el-icon-refresh" @click="refresh">刷新</el-button>
    </div>

    <el-tabs v-model="tab" @tab-click="refresh">
      <!-- 规则 -->
      <el-tab-pane label="预警规则" name="rule">
        <div class="filter">
          <el-select v-model="ruleFilter.ruleType" size="mini" clearable placeholder="规则类型" style="width: 160px" @change="loadRules">
            <el-option v-for="t in ruleTypes" :key="t" :label="t" :value="t" />
          </el-select>
          <el-button type="primary" size="mini" icon="el-icon-plus" @click="openRule(null)">新增规则</el-button>
          <el-button size="mini" type="warning" plain :loading="scanning" @click="doScan">手动扫描</el-button>
          <span v-if="scanResult" class="tip">{{ scanResult }}</span>
        </div>
        <el-table :data="rules" size="mini" border v-loading="loading">
          <el-table-column prop="rule_code" label="规则编码" min-width="130" />
          <el-table-column prop="rule_name" label="规则名称" min-width="140" />
          <el-table-column prop="rule_type" label="类型" width="130" />
          <el-table-column prop="warehouse_id" label="仓库" width="80" />
          <el-table-column prop="sku_id" label="SKU" width="80" />
          <el-table-column prop="threshold" label="阈值" width="100" />
          <el-table-column prop="notify_users" label="通知人" width="120" />
          <el-table-column prop="enabled" label="启用" width="70" align="center">
            <template slot-scope="{ row }">
              <el-tag size="mini" :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '是' : '否' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="140" align="center">
            <template slot-scope="{ row }">
              <el-button type="text" size="mini" @click="openRule(row)">编辑</el-button>
              <el-button type="text" size="mini" class="danger-btn" @click="delRule(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- 事件 -->
      <el-tab-pane label="预警事件" name="event">
        <div class="filter">
          <el-select v-model="eventFilter.status" size="mini" clearable placeholder="状态" style="width: 130px" @change="loadEvents">
            <el-option v-for="s in ['OPEN', 'ACK', 'CLOSED']" :key="s" :label="s" :value="s" />
          </el-select>
          <el-select v-model="eventFilter.ruleType" size="mini" clearable placeholder="类型" style="width: 160px" @change="loadEvents">
            <el-option v-for="t in ruleTypes" :key="t" :label="t" :value="t" />
          </el-select>
        </div>
        <el-table :data="events" size="mini" border v-loading="loading">
          <el-table-column prop="event_no" label="事件号" min-width="150" />
          <el-table-column prop="rule_type" label="类型" width="120" />
          <el-table-column prop="title" label="标题" min-width="130" />
          <el-table-column prop="content" label="内容" min-width="220" show-overflow-tooltip />
          <el-table-column prop="level" label="等级" width="90">
            <template slot-scope="{ row }">
              <el-tag size="mini" :type="row.level === 'CRITICAL' || row.level === 'HIGH' ? 'danger' : 'warning'">{{ row.level }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="status" label="状态" width="90" />
          <el-table-column prop="notify_count" label="通知次数" width="80" align="center" />
          <el-table-column prop="last_seen_at" label="最近命中" width="150" />
          <el-table-column label="操作" width="150" align="center">
            <template slot-scope="{ row }">
              <el-button v-if="row.status === 'OPEN'" type="text" size="mini" @click="eventAct(row, 'ack')">确认</el-button>
              <el-button v-if="row.status !== 'CLOSED'" type="text" size="mini" @click="eventAct(row, 'close')">关闭</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- 站内通知 -->
      <el-tab-pane :label="`站内通知${unread ? '（未读 ' + unread + '）' : ''}`" name="notify">
        <div class="filter">
          <el-select v-model="notifyFilter.readFlag" size="mini" clearable placeholder="已读状态" style="width: 130px" @change="loadNotify">
            <el-option label="未读" :value="0" />
            <el-option label="已读" :value="1" />
          </el-select>
          <el-button size="mini" @click="doReadAll">全部标记已读</el-button>
        </div>
        <el-table :data="notifies" size="mini" border v-loading="loading">
          <el-table-column prop="msg_no" label="消息号" min-width="150" />
          <el-table-column prop="title" label="标题" min-width="150" />
          <el-table-column prop="content" label="内容" min-width="240" show-overflow-tooltip />
          <el-table-column prop="msg_type" label="类型" width="90" />
          <el-table-column prop="receiver" label="接收人" width="100" />
          <el-table-column prop="read_flag" label="状态" width="80" align="center">
            <template slot-scope="{ row }">
              <el-tag size="mini" :type="row.read_flag ? 'info' : 'danger'">{{ row.read_flag ? '已读' : '未读' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="create_time" label="时间" width="160" />
          <el-table-column label="操作" width="110" align="center">
            <template slot-scope="{ row }">
              <el-button v-if="!row.read_flag" type="text" size="mini" @click="doRead(row)">标记已读</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <!-- 规则编辑 -->
    <el-dialog :title="ruleForm.id ? '编辑规则' : '新增规则'" :visible.sync="ruleDlg" width="500px">
      <el-form label-width="100px" size="small">
        <el-form-item label="规则编码"><el-input v-model="ruleForm.ruleCode" :disabled="!!ruleForm.id" /></el-form-item>
        <el-form-item label="规则名称"><el-input v-model="ruleForm.ruleName" /></el-form-item>
        <el-form-item label="规则类型">
          <el-select v-model="ruleForm.ruleType" style="width: 100%">
            <el-option v-for="t in ruleTypes" :key="t" :label="t" :value="t" />
          </el-select>
        </el-form-item>
        <el-form-item label="仓库ID(可空)"><el-input v-model="ruleForm.warehouseId" /></el-form-item>
        <el-form-item label="SKU ID(可空)"><el-input v-model="ruleForm.skuId" /></el-form-item>
        <el-form-item label="阈值"><el-input v-model="ruleForm.threshold" placeholder="数量或天数/分钟" /></el-form-item>
        <el-form-item label="通知人"><el-input v-model="ruleForm.notifyUsers" placeholder="逗号分隔，默认 admin" /></el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="ruleForm.enabled" :active-value="1" :inactive-value="0" />
        </el-form-item>
        <el-form-item label="备注"><el-input v-model="ruleForm.remark" /></el-form-item>
      </el-form>
      <span slot="footer">
        <el-button size="small" @click="ruleDlg = false">取消</el-button>
        <el-button size="small" type="primary" @click="saveRule">保存</el-button>
      </span>
    </el-dialog>
  </div>
</template>

<script>
import {
  alertRulePage, alertRuleCreate, alertRuleUpdate, alertRuleDelete, alertScan,
  alertEventPage, alertEventAction, notifyPage, notifyRead, notifyReadAll, notifyUnread
} from '@/api/wms_v32'

export default {
  name: 'V32Alert',
  data () {
    return {
      tab: 'rule',
      loading: false,
      scanning: false,
      scanResult: '',
      ruleTypes: ['OUT_OF_STOCK', 'OVER_STOCK', 'TASK_TIMEOUT', 'EXPIRY'],
      rules: [],
      ruleFilter: { ruleType: '' },
      ruleDlg: false,
      ruleForm: {},
      events: [],
      eventFilter: { status: '', ruleType: '' },
      notifies: [],
      notifyFilter: { readFlag: '' },
      unread: 0
    }
  },
  mounted () {
    if (this.$route && this.$route.query && this.$route.query.tab) {
      this.tab = this.$route.query.tab
    }
    this.refresh()
  },
  methods: {
    refresh () {
      if (this.tab === 'rule') this.loadRules()
      else if (this.tab === 'event') this.loadEvents()
      else this.loadNotify()
    },
    async loadRules () {
      this.loading = true
      try {
        const res = await alertRulePage({ ruleType: this.ruleFilter.ruleType || undefined })
        this.rules = (res.data && res.data.records) || []
      } finally { this.loading = false }
    },
    async loadEvents () {
      this.loading = true
      try {
        const res = await alertEventPage({
          status: this.eventFilter.status || undefined,
          ruleType: this.eventFilter.ruleType || undefined
        })
        this.events = (res.data && res.data.records) || []
      } finally { this.loading = false }
    },
    async loadNotify () {
      this.loading = true
      try {
        const flag = this.notifyFilter.readFlag === '' ? undefined : this.notifyFilter.readFlag
        const res = await notifyPage({ readFlag: flag })
        this.notifies = (res.data && res.data.records) || []
        this.unread = (res.data && res.data.unread) || 0
      } finally { this.loading = false }
    },
    openRule (row) {
      this.ruleForm = row ? { ...row } : { ruleType: 'OUT_OF_STOCK', threshold: '0', notifyUsers: 'admin', enabled: 1 }
      this.ruleDlg = true
    },
    async saveRule () {
      if (this.ruleForm.id) await alertRuleUpdate(this.ruleForm)
      else await alertRuleCreate(this.ruleForm)
      this.$message.success('已保存')
      this.ruleDlg = false
      this.loadRules()
    },
    delRule (row) {
      this.$confirm(`删除规则 ${row.rule_code}？`, '确认', { type: 'warning' }).then(async () => {
        await alertRuleDelete(row.id)
        this.$message.success('已删除')
        this.loadRules()
      }).catch(() => {})
    },
    async doScan () {
      this.scanning = true
      try {
        const res = await alertScan()
        const d = res.data || {}
        const rs = d.results || []
        const errs = rs.filter(r => r.error).length
        this.scanResult = `扫描完成：命中 ${d.totalHits || 0}，规则 ${rs.length} 条${errs ? '（异常 ' + errs + ' 条）' : ''}`
        this.$message.success(this.scanResult)
        if (this.tab === 'event') this.loadEvents()
      } finally { this.scanning = false }
    },
    async eventAct (row, action) {
      await alertEventAction(row.id, action)
      this.$message.success(action === 'ack' ? '已确认' : '已关闭')
      this.loadEvents()
    },
    async doRead (row) {
      await notifyRead(row.id)
      this.loadNotify()
    },
    async doReadAll () {
      await notifyReadAll()
      this.$message.success('已全部标记已读')
      this.loadNotify()
      this.$root.$emit && this.$root.$emit('notify-refresh')
    }
  }
}
</script>

<style scoped>
.v32-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v32-head { display: flex; justify-content: space-between; align-items: flex-end; margin-bottom: 10px; }
.v32-head h2 { margin: 0; font-size: 20px; color: #1f2a44; }
.v32-head p { margin: 4px 0 0; font-size: 12px; color: #8792a8; }
.filter { display: flex; gap: 8px; margin-bottom: 10px; align-items: center; flex-wrap: wrap; }
.tip { font-size: 12px; color: #5a6478; }
.danger-btn { color: #e1251b; }
</style>
