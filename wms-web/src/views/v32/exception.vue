<template>
  <div class="v32-page">
    <div class="v32-head">
      <div>
        <h2>异常单与库存调整单</h2>
        <p>异常登记 → 定责 → 提交审批 → 审批/驳回 → 处理 → 关闭；库存调整单审批通过后方可执行（F-07 / F-08）</p>
      </div>
      <el-button size="small" icon="el-icon-refresh" @click="refresh">刷新</el-button>
    </div>

    <el-tabs v-model="tab" @tab-click="refresh">
      <!-- 异常单 -->
      <el-tab-pane label="异常单" name="ex">
        <div class="filter">
          <el-select v-model="exFilter.status" size="mini" clearable placeholder="状态" style="width: 150px" @change="loadEx">
            <el-option v-for="s in exStatuses" :key="s" :label="s" :value="s" />
          </el-select>
          <el-input v-model="exFilter.exceptionType" size="mini" clearable placeholder="异常类型" style="width: 140px" @change="loadEx" />
          <el-input v-model="exFilter.refOrderNo" size="mini" clearable placeholder="关联单号" style="width: 150px" @change="loadEx" />
          <el-button type="primary" size="mini" icon="el-icon-plus" @click="exDlg = true">登记异常</el-button>
        </div>
        <el-table :data="exRows" size="mini" border v-loading="loading">
          <el-table-column prop="exception_no" label="异常单号" min-width="150" />
          <el-table-column prop="exception_type" label="类型" width="100" />
          <el-table-column prop="title" label="标题" min-width="160" show-overflow-tooltip />
          <el-table-column prop="ref_order_no" label="关联单号" width="130" />
          <el-table-column prop="priority" label="优先级" width="70" align="center" />
          <el-table-column prop="status" label="状态" width="120">
            <template slot-scope="{ row }">
              <el-tag size="mini" :type="exTag(row.status)">{{ row.status }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="approval_status" label="审批" width="70" align="center" />
          <el-table-column prop="responsible" label="责任人" width="100" />
          <el-table-column prop="reason_code" label="原因码" width="110" />
          <el-table-column label="操作" width="290" align="center">
            <template slot-scope="{ row }">
              <el-button v-if="row.status === 'OPEN'" type="text" size="mini" @click="doAssign(row)">定责</el-button>
              <el-button v-if="row.status === 'ASSIGNED'" type="text" size="mini" @click="doSubmit(row)">提交审批</el-button>
              <el-button v-if="row.status === 'ASSIGNED'" type="text" size="mini" @click="doResolve(row)">直接处理</el-button>
              <el-button v-if="row.status === 'IN_APPROVAL'" type="text" size="mini" @click="doApprove(row)">通过</el-button>
              <el-button v-if="row.status === 'IN_APPROVAL'" type="text" size="mini" class="danger-btn" @click="doReject(row)">驳回</el-button>
              <el-button v-if="row.status === 'RESOLVED'" type="text" size="mini" @click="doClose(row)">关闭</el-button>
              <el-button type="text" size="mini" @click="viewFlow(row, 'ex')">流程</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- 库存调整单 -->
      <el-tab-pane label="库存调整单" name="adj">
        <div class="filter">
          <el-select v-model="adjFilter.status" size="mini" clearable placeholder="状态" style="width: 150px" @change="loadAdj">
            <el-option v-for="s in adjStatuses" :key="s" :label="s" :value="s" />
          </el-select>
          <el-select v-model="adjFilter.adjustType" size="mini" clearable placeholder="类型" style="width: 140px" @change="loadAdj">
            <el-option label="增加 INCREASE" value="INCREASE" />
            <el-option label="减少 DECREASE" value="DECREASE" />
          </el-select>
          <el-button type="primary" size="mini" icon="el-icon-plus" @click="adjDlg = true">新建调整单</el-button>
        </div>
        <el-table :data="adjRows" size="mini" border v-loading="loading">
          <el-table-column prop="adjust_no" label="调整单号" min-width="150" />
          <el-table-column prop="adjust_type" label="类型" width="100" />
          <el-table-column prop="warehouse_id" label="仓库" width="80" />
          <el-table-column prop="sku_id" label="SKU" width="90" />
          <el-table-column prop="location_id" label="库位" width="90" />
          <el-table-column prop="batch_no" label="批次" width="110" />
          <el-table-column prop="qty" label="数量" width="90" />
          <el-table-column prop="reason_code" label="原因码" width="110" />
          <el-table-column prop="status" label="状态" width="120">
            <template slot-scope="{ row }">
              <el-tag size="mini" :type="row.status === 'EXECUTED' ? 'success' : (row.status === 'REJECTED' ? 'danger' : (row.status === 'APPROVED' ? 'warning' : 'info'))">{{ row.status }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="approval_status" label="审批" width="60" align="center" />
          <el-table-column label="操作" width="260" align="center">
            <template slot-scope="{ row }">
              <el-button v-if="row.status === 'DRAFT'" type="text" size="mini" @click="adjAct(row, 'submit')">提交审批</el-button>
              <el-button v-if="row.status === 'IN_APPROVAL'" type="text" size="mini" @click="adjAct(row, 'approve')">通过</el-button>
              <el-button v-if="row.status === 'IN_APPROVAL'" type="text" size="mini" class="danger-btn" @click="adjAct(row, 'reject')">驳回</el-button>
              <el-button v-if="row.status === 'APPROVED'" type="text" size="mini" @click="doExecute(row)">执行调整</el-button>
              <el-button type="text" size="mini" @click="viewFlow(row, 'adj')">流程</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <!-- 登记异常 -->
    <el-dialog title="登记异常单" :visible.sync="exDlg" width="500px">
      <el-form label-width="100px" size="small">
        <el-form-item label="异常类型">
          <el-select v-model="exForm.exceptionType" style="width: 100%">
            <el-option label="货损 DAMAGE" value="DAMAGE" />
            <el-option label="数量差异 DIFF" value="DIFF" />
            <el-option label="作业超时 TIMEOUT" value="TIMEOUT" />
            <el-option label="其他 OTHER" value="OTHER" />
          </el-select>
        </el-form-item>
        <el-form-item label="标题"><el-input v-model="exForm.title" /></el-form-item>
        <el-form-item label="仓库ID"><el-input v-model="exForm.warehouseId" /></el-form-item>
        <el-form-item label="关联单号"><el-input v-model="exForm.refOrderNo" /></el-form-item>
        <el-form-item label="优先级">
          <el-select v-model="exForm.priority" style="width: 100%">
            <el-option label="普通 0" :value="0" />
            <el-option label="重要 1" :value="1" />
            <el-option label="加急 2" :value="2" />
          </el-select>
        </el-form-item>
        <el-form-item label="描述"><el-input v-model="exForm.content" type="textarea" :rows="3" /></el-form-item>
      </el-form>
      <span slot="footer">
        <el-button size="small" @click="exDlg = false">取消</el-button>
        <el-button size="small" type="primary" @click="saveEx">登记</el-button>
      </span>
    </el-dialog>

    <!-- 新建调整单 -->
    <el-dialog title="新建库存调整单" :visible.sync="adjDlg" width="500px">
      <el-form label-width="100px" size="small">
        <el-form-item label="调整类型">
          <el-select v-model="adjForm.adjustType" style="width: 100%">
            <el-option label="增加 INCREASE" value="INCREASE" />
            <el-option label="减少 DECREASE" value="DECREASE" />
          </el-select>
        </el-form-item>
        <el-form-item label="仓库ID"><el-input v-model="adjForm.warehouseId" /></el-form-item>
        <el-form-item label="SKU ID"><el-input v-model="adjForm.skuId" /></el-form-item>
        <el-form-item label="库位ID"><el-input v-model="adjForm.locationId" /></el-form-item>
        <el-form-item label="批次号"><el-input v-model="adjForm.batchNo" /></el-form-item>
        <el-form-item label="数量"><el-input v-model="adjForm.qty" /></el-form-item>
        <el-form-item label="原因码"><el-input v-model="adjForm.reasonCode" placeholder="如 STOCK_GAIN / STOCK_LOSS" /></el-form-item>
        <el-form-item label="原因"><el-input v-model="adjForm.reason" type="textarea" :rows="2" /></el-form-item>
      </el-form>
      <span slot="footer">
        <el-button size="small" @click="adjDlg = false">取消</el-button>
        <el-button size="small" type="primary" @click="saveAdj">创建</el-button>
      </span>
    </el-dialog>

    <!-- 流程查看 -->
    <el-dialog title="审批流程" :visible.sync="flowDlg" width="560px">
      <pre class="flow-json">{{ JSON.stringify(flowData, null, 2) }}</pre>
    </el-dialog>
  </div>
</template>

<script>
import { exceptionPage, exceptionCreate, exceptionAction, adjustPage, adjustCreate, adjustAction } from '@/api/wms_v32'

export default {
  name: 'V32Exception',
  data () {
    return {
      tab: 'ex',
      loading: false,
      exStatuses: ['OPEN', 'ASSIGNED', 'IN_APPROVAL', 'RESOLVED', 'CLOSED'],
      adjStatuses: ['DRAFT', 'IN_APPROVAL', 'APPROVED', 'REJECTED', 'EXECUTED'],
      exRows: [],
      exFilter: { status: '', exceptionType: '', refOrderNo: '' },
      exDlg: false,
      exForm: {},
      adjRows: [],
      adjFilter: { status: '', adjustType: '' },
      adjDlg: false,
      adjForm: {},
      flowDlg: false,
      flowData: {}
    }
  },
  mounted () { this.refresh() },
  methods: {
    refresh () {
      if (this.tab === 'ex') this.loadEx()
      else this.loadAdj()
    },
    async loadEx () {
      this.loading = true
      try {
        const res = await exceptionPage({
          status: this.exFilter.status || undefined,
          exceptionType: this.exFilter.exceptionType || undefined,
          refOrderNo: this.exFilter.refOrderNo || undefined
        })
        this.exRows = (res.data && res.data.records) || []
      } finally { this.loading = false }
    },
    async loadAdj () {
      this.loading = true
      try {
        const res = await adjustPage({
          status: this.adjFilter.status || undefined,
          adjustType: this.adjFilter.adjustType || undefined
        })
        this.adjRows = (res.data && res.data.records) || []
      } finally { this.loading = false }
    },
    saveEx () {
      if (!this.exForm.title) return this.$message.warning('请填写标题')
      exceptionCreate(this.exForm).then(res => {
        this.$message.success(`已登记 ${res.data.exceptionNo}`)
        this.exDlg = false
        this.exForm = {}
        this.loadEx()
      })
    },
    doAssign (row) {
      this.$prompt('定责：责任人用户名 + 原因码（逗号分隔，如 operator01,DIFF）', `定责 · ${row.exception_no}`, {
        inputPattern: /^.+,.+$/,
        inputErrorMessage: '格式：责任人,原因码'
      }).then(async ({ value }) => {
        const [responsible, ...rest] = value.split(',')
        await exceptionAction(row.id, 'assign', { responsible: responsible.trim(), reasonCode: rest.join(',').trim() })
        this.$message.success('已定责')
        this.loadEx()
      }).catch(() => {})
    },
    doSubmit (row) {
      this.$prompt('审批说明（可空）', `提交审批 · ${row.exception_no}`, { inputValue: '' })
        .then(async ({ value }) => {
          await exceptionAction(row.id, 'submit', { comment: value })
          this.$message.success('已提交审批')
          this.loadEx()
        }).catch(() => {})
    },
    doResolve (row) {
      this.$prompt('处理说明（可空）', `直接处理 · ${row.exception_no}`, { inputValue: '' })
        .then(async ({ value }) => {
          await exceptionAction(row.id, 'resolve', { comment: value })
          this.$message.success('已处理')
          this.loadEx()
        }).catch(() => {})
    },
    doApprove (row) {
      this.$prompt('审批意见（可空）', `审批通过 · ${row.exception_no}`, { inputValue: '' })
        .then(async ({ value }) => {
          await exceptionAction(row.id, 'approve', { comment: value })
          this.$message.success('审批通过')
          this.loadEx()
        }).catch(() => {})
    },
    doReject (row) {
      this.$prompt('驳回原因', `驳回 · ${row.exception_no}`, { inputPattern: /\S+/, inputErrorMessage: '请填写驳回原因' })
        .then(async ({ value }) => {
          await exceptionAction(row.id, 'reject', { comment: value })
          this.$message.success('已驳回')
          this.loadEx()
        }).catch(() => {})
    },
    doClose (row) {
      this.$prompt('关闭原因', `关闭 · ${row.exception_no}`, { inputPattern: /\S+/, inputErrorMessage: '请填写关闭原因' })
        .then(async ({ value }) => {
          await exceptionAction(row.id, 'close', { closeReason: value })
          this.$message.success('已关闭')
          this.loadEx()
        }).catch(() => {})
    },
    saveAdj () {
      if (!this.adjForm.reasonCode) return this.$message.warning('请填写原因码')
      adjustCreate(this.adjForm).then(res => {
        this.$message.success(`已创建 ${res.data.adjustNo}`)
        this.adjDlg = false
        this.adjForm = {}
        this.loadAdj()
      })
    },
    adjAct (row, action) {
      const titleMap = { submit: '提交审批', approve: '审批通过', reject: '驳回' }
      this.$prompt(`${titleMap[action]} · ${row.adjust_no}`, titleMap[action], { inputValue: '' })
        .then(async ({ value }) => {
          await adjustAction(row.id, action, { comment: value })
          this.$message.success('操作成功')
          this.loadAdj()
        }).catch(() => {})
    },
    doExecute (row) {
      this.$confirm(`确认执行调整单 ${row.adjust_no}？将立即变更库存并写流水。`, '执行确认', { type: 'warning' })
        .then(async () => {
          await adjustAction(row.id, 'execute', { requestId: `web-adjexec-${Date.now()}` })
          this.$message.success('库存调整已执行')
          this.loadAdj()
        }).catch(() => {})
    },
    async viewFlow (row, kind) {
      const res = kind === 'ex' ? await exceptionAction(row.id, 'flow', {}) : await adjustAction(row.id, 'flow', {})
      this.flowData = res.data || {}
      this.flowDlg = true
    },
    exTag (s) {
      return { OPEN: 'danger', ASSIGNED: 'warning', IN_APPROVAL: 'warning', RESOLVED: 'success', CLOSED: 'info' }[s] || 'info'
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
.danger-btn { color: #e1251b; }
.flow-json { background: #0f172a; color: #cbd5e1; padding: 12px; border-radius: 8px; font-size: 12px; max-height: 360px; overflow: auto; }
</style>
