<template>
  <div class="v62-page">
    <div class="v62-head">
      <div>
        <h2>V6.2 死信重放与运维处置</h2>
        <p>死信台账检索 · 幂等人工重放申请（只登记台账与结果，不改库存数量）· 只追加、无 deleted 列 · 工单只追加处置留痕</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab">
        <!-- 死信台账 -->
        <el-tab-pane label="死信台账" name="dlq">
          <div class="bar">
            <el-select v-model="dq.status" size="small" clearable placeholder="状态" style="width: 130px">
              <el-option v-for="o in statusOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-input v-model="dq.messageNo" size="small" clearable placeholder="消息号 / 业务键" style="width: 190px" />
            <el-button size="small" type="primary" @click="loadDlq">查询</el-button>
            <el-button size="small" @click="resetDlq">重置</el-button>
            <el-button size="small" type="success" @click="openReplay">申请人工重放</el-button>
            <el-button size="small" @click="doExport('DLQ')">导出CSV</el-button>
          </div>
          <el-table :data="dlqs" size="mini" border v-loading="loading">
            <el-table-column prop="id" label="ID" width="100" />
            <el-table-column prop="source" label="来源" width="120" />
            <el-table-column prop="messageNo" label="消息号" min-width="180" />
            <el-table-column prop="bizKey" label="业务键" min-width="150" />
            <el-table-column prop="ownerId" label="货主" width="80" />
            <el-table-column label="状态" width="110">
              <template slot-scope="{ row }"><el-tag size="mini" :type="row.status === 'OPEN' ? 'danger' : (row.status === 'REPLAYED' ? 'success' : 'info')">{{ dlqLabel(row.status) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="errorMsg" label="失败原因" min-width="200" show-overflow-tooltip />
            <el-table-column prop="replayedBy" label="重放人" width="100" />
            <el-table-column prop="replayedAt" label="重放时间" width="150" />
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="dlqTotal" :current-page="dq.pageNum" :page-size="dq.pageSize" @current-change="p => { dq.pageNum = p; loadDlq() }" /></div>
        </el-tab-pane>

        <!-- 重放审计（只追加） -->
        <el-tab-pane label="重放审计（只追加）" name="replay">
          <div class="bar">
            <el-input v-model="rq.messageId" size="small" clearable placeholder="消息ID" style="width: 190px" />
            <el-button size="small" type="primary" @click="loadReplay">查询</el-button>
            <el-button size="small" @click="doExport('REPLAY')">导出CSV</el-button>
            <span class="muted">只追加、无 deleted 列、无改删端点 · 查询不拼 deleted 条件</span>
          </div>
          <el-table :data="replays" size="mini" border v-loading="loading">
            <el-table-column prop="id" label="审计ID" width="110" />
            <el-table-column prop="messageId" label="消息ID" min-width="170" />
            <el-table-column prop="topic" label="主题" width="130" />
            <el-table-column label="状态" width="130">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(REPLAY_STATUSES, row.status)">{{ labelOf(REPLAY_STATUSES, row.status) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="replayReason" label="重放理由" min-width="190" show-overflow-tooltip />
            <el-table-column prop="replayBy" label="申请人" width="100" />
            <el-table-column prop="replayedAt" label="申请时间" width="150" />
            <el-table-column prop="requestId" label="幂等键" min-width="160" />
            <el-table-column label="操作" width="75">
              <template slot-scope="{ row }"><el-button size="mini" type="text" @click="openDetail(row)">详情</el-button></template>
            </el-table-column>
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="replayTotal" :current-page="rq.pageNum" :page-size="rq.pageSize" @current-change="p => { rq.pageNum = p; loadReplay() }" /></div>
        </el-tab-pane>

        <!-- 运维处置工单与只追加处置留痕 -->
        <el-tab-pane label="运维处置工单" name="ticket">
          <div class="bar">
            <el-input v-model="tq.title" size="small" clearable placeholder="工单标题" style="width: 180px" />
            <el-select v-model="tq.status" size="small" clearable placeholder="状态" style="width: 130px">
              <el-option v-for="o in ticketOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-button size="small" type="primary" @click="loadTicket">查询</el-button>
            <el-button size="small" type="success" @click="openTicket">新建处置工单</el-button>
            <el-button size="small" @click="doExport('TICKET')">导出CSV</el-button>
          </div>
          <el-table :data="tickets" size="mini" border v-loading="loading">
            <el-table-column prop="id" label="工单ID" width="110" />
            <el-table-column prop="exceptionNo" label="工单号" min-width="170" />
            <el-table-column prop="title" label="标题" min-width="200" show-overflow-tooltip />
            <el-table-column label="状态" width="105">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(TICKET_STATUSES, row.status)">{{ labelOf(TICKET_STATUSES, row.status) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="priority" label="优先级" width="80" />
            <el-table-column prop="warehouseId" label="仓库" width="80" />
            <el-table-column prop="createTime" label="创建时间" width="150" />
            <el-table-column label="操作" width="100">
              <template slot-scope="{ row }"><el-button size="mini" type="text" @click="openLog(row)">追加留痕</el-button></template>
            </el-table-column>
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="ticketTotal" :current-page="tq.pageNum" :page-size="tq.pageSize" @current-change="p => { tq.pageNum = p; loadTicket() }" /></div>

          <div class="sub-head">处置留痕（只追加）</div>
          <div class="bar">
            <el-button size="small" @click="loadLogs">刷新留痕</el-button>
            <el-button size="small" @click="doExport('TICKET_LOG')">导出留痕CSV</el-button>
          </div>
          <el-table :data="logs" size="mini" border>
            <el-table-column prop="id" label="日志ID" width="110" />
            <el-table-column prop="exceptionId" label="工单ID" width="110" />
            <el-table-column prop="action" label="动作" width="120" />
            <el-table-column prop="fromStatus" label="原状态" width="100" />
            <el-table-column prop="toStatus" label="新状态" width="100" />
            <el-table-column prop="comment" label="处置意见" min-width="240" show-overflow-tooltip />
            <el-table-column prop="operator" label="操作人" width="100" />
            <el-table-column prop="createTime" label="时间" width="150" />
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <el-dialog title="申请人工重放" :visible.sync="replayVisible" width="620px">
      <div class="form-grid">
        <div class="field wide"><label>死信消息ID（messageNo / bizKey）</label><el-input v-model="replayForm.messageId" size="small" placeholder="V62-E2E-EVENT" /></div>
        <div class="field"><label>主题</label><el-input v-model="replayForm.topic" size="small" placeholder="wms.dlq" /></div>
        <div class="field"><label>仓库ID</label><el-input v-model="replayForm.warehouseId" size="small" placeholder="0" /></div>
        <div class="field"><label>货主ID</label><el-input v-model="replayForm.ownerId" size="small" placeholder="0" /></div>
        <div class="field wide"><label>重放理由（必填）</label><el-input v-model="replayForm.replayReason" size="small" placeholder="已修复上游数据，申请交补偿链路重放" /></div>
      </div>
      <div class="tip">仅登记重放申请与结果，不直接修改任何库存数量；实际补偿由既有 MQ 补偿链路执行。</div>
      <div slot="footer"><el-button size="small" @click="replayVisible = false">取消</el-button><el-button size="small" type="primary" @click="submitReplay">提交申请</el-button></div>
    </el-dialog>

    <el-dialog title="新建运维处置工单" :visible.sync="ticketVisible" width="620px">
      <div class="form-grid">
        <div class="field wide"><label>标题（必填）</label><el-input v-model="ticketForm.title" size="small" placeholder="死信积压排查" /></div>
        <div class="field"><label>优先级</label><el-input v-model="ticketForm.priority" size="small" placeholder="1" /></div>
        <div class="field"><label>仓库ID</label><el-input v-model="ticketForm.warehouseId" size="small" placeholder="0" /></div>
        <div class="field"><label>货主ID</label><el-input v-model="ticketForm.ownerId" size="small" placeholder="0" /></div>
        <div class="field"><label>关联单号</label><el-input v-model="ticketForm.refOrderNo" size="small" placeholder="可选" /></div>
        <div class="field wide"><label>描述</label><el-input v-model="ticketForm.content" size="small" type="textarea" :rows="3" placeholder="现象与影响范围" /></div>
      </div>
      <div slot="footer"><el-button size="small" @click="ticketVisible = false">取消</el-button><el-button size="small" type="primary" @click="submitTicket">创建</el-button></div>
    </el-dialog>

    <el-dialog title="追加处置留痕" :visible.sync="logVisible" width="560px">
      <div class="form-grid">
        <div class="field"><label>动作</label><el-select v-model="logForm.action" size="small" style="width:100%"><el-option v-for="a in ['COMMENT','ASSIGN','RESOLVE','CLOSE']" :key="a" :label="a" :value="a" /></el-select></div>
        <div class="field"><label>目标状态</label><el-input v-model="logForm.toStatus" size="small" placeholder="可选" /></div>
        <div class="field wide"><label>处置意见（必填）</label><el-input v-model="logForm.comment" size="small" type="textarea" :rows="3" placeholder="排查结论 / 补偿动作说明" /></div>
      </div>
      <div slot="footer"><el-button size="small" @click="logVisible = false">取消</el-button><el-button size="small" type="primary" @click="submitLog">追加留痕</el-button></div>
    </el-dialog>

    <el-dialog title="重放审计详情" :visible.sync="detailVisible" width="680px">
      <pre v-if="detail">{{ pretty(detail) }}</pre>
      <div slot="footer"><el-button size="small" @click="detailVisible = false">关闭</el-button></div>
    </el-dialog>
  </div>
</template>

<script>
import {
  REPLAY_STATUSES, TICKET_STATUSES, labelOf, typeOf, optionOf,
  dlqPage, dlqReplay, dlqReplayPage, dlqReplayDetail,
  ticketCreate, ticketPage, ticketLog, ticketLogPage, exportCsv
} from '@/api/wms_v62'

const emptyDq = () => ({ pageNum: 1, pageSize: 10, status: '', messageNo: '' })
const emptyRq = () => ({ pageNum: 1, pageSize: 10, messageId: '' })
const emptyTq = () => ({ pageNum: 1, pageSize: 10, status: '', title: '' })

export default {
  name: 'V62Dlq',
  data () {
    return {
      REPLAY_STATUSES, TICKET_STATUSES, labelOf, typeOf,
      statusOpts: [{ value: 'OPEN', label: '待重放' }, { value: 'REPLAYED', label: '已重放' }, { value: 'IGNORED', label: '已忽略' }],
      ticketOpts: optionOf(TICKET_STATUSES),
      tab: 'dlq', loading: false,
      dq: emptyDq(), dlqs: [], dlqTotal: 0,
      rq: emptyRq(), replays: [], replayTotal: 0,
      tq: emptyTq(), tickets: [], ticketTotal: 0, logs: [],
      replayVisible: false, ticketVisible: false, logVisible: false, detailVisible: false,
      detail: null,
      replayForm: { messageId: '', topic: 'wms.dlq', warehouseId: '0', ownerId: '0', replayReason: '' },
      ticketForm: { title: '', content: '', priority: '1', warehouseId: '0', ownerId: '0', refOrderNo: '' },
      logForm: { action: 'COMMENT', toStatus: '', comment: '', ticketId: '' }
    }
  },
  created () {
    this.loadDlq()
    this.loadReplay()
    this.loadTicket()
    this.loadLogs()
  },
  methods: {
    dlqLabel (s) { return (this.statusOpts.find(x => x.value === s) || {}).label || s || '—' },
    async loadDlq () {
      this.loading = true
      try { const r = await dlqPage({ ...this.dq }); this.dlqs = r.records || []; this.dlqTotal = r.total || 0 } catch (e) { this.$message.error(e.message || '查询失败') }
      this.loading = false
    },
    resetDlq () { this.dq = emptyDq(); this.loadDlq() },
    openReplay () { this.replayVisible = true },
    async submitReplay () {
      try {
        const r = await dlqReplay({ ...this.replayForm })
        this.$message.success('重放申请已登记：' + r.messageId)
        this.replayVisible = false
        this.loadDlq()
        this.loadReplay()
      } catch (e) { this.$message.error(e.message || '申请失败') }
    },
    async loadReplay () {
      this.loading = true
      try { const r = await dlqReplayPage({ ...this.rq }); this.replays = r.records || []; this.replayTotal = r.total || 0 } catch (e) { this.$message.error(e.message || '查询失败') }
      this.loading = false
    },
    async openDetail (row) {
      try { this.detail = await dlqReplayDetail(row.id); this.detailVisible = true } catch (e) { this.$message.error(e.message || '详情查询失败') }
    },
    async loadTicket () {
      this.loading = true
      try { const r = await ticketPage({ ...this.tq }); this.tickets = r.records || []; this.ticketTotal = r.total || 0 } catch (e) { this.$message.error(e.message || '查询失败') }
      this.loading = false
    },
    openTicket () { this.ticketVisible = true },
    async submitTicket () {
      try {
        const r = await ticketCreate({ ...this.ticketForm })
        this.$message.success('运维处置工单已创建：' + r.exceptionNo)
        this.ticketVisible = false
        this.loadTicket()
        this.loadLogs()
      } catch (e) { this.$message.error(e.message || '创建失败') }
    },
    openLog (row) { this.logForm = { action: 'COMMENT', toStatus: '', comment: '', ticketId: row.id }; this.logVisible = true },
    async submitLog () {
      try {
        await ticketLog({ ...this.logForm })
        this.$message.success('处置留痕已追加')
        this.logVisible = false
        this.loadLogs()
      } catch (e) { this.$message.error(e.message || '追加失败') }
    },
    async loadLogs () {
      try { const r = await ticketLogPage({ ticketId: this.logForm.ticketId || undefined, pageNum: 1, pageSize: 50 }); this.logs = r.records || [] } catch (e) { /* ignore */ }
    },
    async doExport (kind) {
      try {
        const r = await exportCsv({ kind })
        this.$message.success('只读 CSV 导出 ' + r.rowCount + ' 行：' + r.fileName)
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
.box { border-radius: 8px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.sub-head { margin: 14px 0 8px; font-size: 13px; color: #475569; font-weight: 600; }
.form-grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 10px 14px; }
.field label { display: block; font-size: 12px; color: #64748b; margin-bottom: 4px; }
.field.wide { grid-column: span 2; }
.tip { background: #f1f5f9; border-radius: 6px; padding: 8px 10px; font-size: 12px; color: #475569; margin-top: 10px; }
pre { background: #fafbfe; border: 1px solid #edf0f6; border-radius: 6px; padding: 8px; font-size: 11px; white-space: pre-wrap; word-break: break-all; max-height: 320px; overflow: auto; }
@media print {
  .v62-page { padding: 0; background: #fff; }
  .bar, .pager, .el-dialog__footer { display: none !important; }
  .box { border: none; }
  @page { size: A4; margin: 12mm; }
}
</style>
