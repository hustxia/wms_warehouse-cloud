<template>
  <div class="v82-page">
    <div class="v82-head">
      <div>
        <h2>盘点差异审核闭环</h2>
        <p>差异行 → 原因码 → 审批（flow_code=wms_stocktake_diff）→ 调整单。审核/驳回只改状态与原因码；只有「生成调整单」会经 InventoryCoreService 改库存数量。账面量/实盘量/差异量前后端双层只读。</p>
      </div>
      <div class="no-print">
        <el-button size="small" @click="load">刷新</el-button>
        <el-button size="small" type="primary" :disabled="!flowReady" @click="openSubmit">提交审核</el-button>
        <el-button size="small" type="success" @click="openApprove">审核通过</el-button>
        <el-button size="small" type="danger" @click="openReject">驳回</el-button>
        <el-button size="small" type="warning" @click="doAdjust">生成调整单</el-button>
      </div>
    </div>

    <el-alert
      v-if="!flowReady"
      type="error"
      :closable="false"
      show-icon
      title="审批流未就绪：请先在「流程定义」启用 flow_code=wms_stocktake_diff，否则提交审核会被拒绝（不会静默通过）" />

    <div class="kpis">
      <div class="kpi"><label>差异条数(当前筛选)</label><b>{{ total }}</b><small>不含已作废</small></div>
      <div class="kpi hl"><label>待归类 NEW</label><b>{{ statusCount.NEW || 0 }}</b><small>必须打原因码</small></div>
      <div class="kpi"><label>审核中 SUBMITTED</label><b>{{ statusCount.SUBMITTED || 0 }}</b><small>审批流待处理</small></div>
      <div class="kpi"><label>待调整 APPROVED</label><b>{{ statusCount.APPROVED || 0 }}</b><small>审核已通过，库存未变</small></div>
      <div class="kpi"><label>已调整 ADJUSTED</label><b>{{ statusCount.ADJUSTED || 0 }}</b><small>已生成调整单</small></div>
      <div class="kpi"><label>已驳回 REJECTED</label><b>{{ statusCount.REJECTED || 0 }}</b><small>库存不变</small></div>
    </div>

    <el-card shadow="never" class="box">
      <div class="sub-head">F-02 从盘点明细生成差异行（只有已冻结 FROZEN 的盘点单可生成 · requestId 幂等）</div>
      <div class="bar no-print">
        <el-input v-model="op.stocktakeId" size="small" clearable placeholder="盘点单 ID" style="width: 170px" />
        <el-button size="small" type="primary" @click="doSync">生成/刷新差异行</el-button>
        <span class="muted">已提交或已审核的差异行不会被覆盖（差异数量就是审核依据）；差异归零且未提交的行自动作废</span>
      </div>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="sub-head">差异行列表（勾选后可批量打原因码 / 提交 / 审核 / 驳回）</div>
      <div class="bar no-print">
        <el-input v-model="q.stocktakeId" size="small" clearable placeholder="盘点单 ID" style="width: 140px" />
        <el-input v-model="q.stocktakeNo" size="small" clearable placeholder="盘点单号" style="width: 175px" />
        <el-select v-model="q.warehouseId" size="small" clearable placeholder="仓库(空=全部)" style="width: 165px">
          <el-option v-for="w in warehouses" :key="w.id" :label="w.warehouseName" :value="String(w.id)" />
        </el-select>
        <el-select v-model="q.diffStatus" size="small" clearable placeholder="差异状态" style="width: 150px">
          <el-option v-for="o in diffStatusOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select v-model="q.approvalStatus" size="small" clearable placeholder="审批状态" style="width: 145px">
          <el-option v-for="o in approvalOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select v-model="q.reasonCode" size="small" clearable placeholder="原因码" style="width: 175px">
          <el-option v-for="r in reasons" :key="r.reasonCode" :label="r.reasonName + '（' + r.reasonCode + '）'" :value="r.reasonCode" />
        </el-select>
        <el-select v-model="q.direction" size="small" clearable placeholder="差异方向" style="width: 130px">
          <el-option label="盘盈" value="PROFIT" /><el-option label="盘亏" value="LOSS" />
        </el-select>
        <el-select v-model="q.hasReason" size="small" clearable placeholder="是否已归类" style="width: 135px">
          <el-option label="已打原因码" value="Y" /><el-option label="未打原因码" value="N" />
        </el-select>
        <el-button size="small" type="primary" @click="load">查询</el-button>
        <el-button size="small" @click="reset">重置</el-button>
      </div>

      <el-table :data="records" size="mini" border v-loading="loading" @selection-change="onSelect">
        <el-table-column type="selection" width="42" class-name="no-print" />
        <el-table-column prop="stocktakeNo" label="盘点单号" min-width="165" />
        <el-table-column label="仓库 / 库位" min-width="150">
          <template slot-scope="{ row }">{{ row.warehouseName || row.warehouseId }} / {{ row.locationCode || row.locationId }}</template>
        </el-table-column>
        <el-table-column label="SKU" min-width="150">
          <template slot-scope="{ row }">{{ row.skuCode || row.skuId }}<span v-if="row.skuName"> · {{ row.skuName }}</span></template>
        </el-table-column>
        <el-table-column prop="batchNo" label="批次" width="110" show-overflow-tooltip />
        <el-table-column prop="systemQty" label="账面量(只读)" width="105" class-name="num" />
        <el-table-column prop="countedQty" label="实盘量(只读)" width="105" class-name="num" />
        <el-table-column label="差异量(只读)" width="105" class-name="num">
          <template slot-scope="{ row }">
            <span :class="Number(row.diffQty) > 0 ? 'profit' : (Number(row.diffQty) < 0 ? 'loss' : '')">{{ row.diffQty }}</span>
          </template>
        </el-table-column>
        <el-table-column label="原因码" min-width="150">
          <template slot-scope="{ row }">{{ row.reasonCode ? (row.reasonName || row.reasonCode) : '未归类' }}</template>
        </el-table-column>
        <el-table-column label="差异状态" width="130">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(DIFF_STATUS, row.diffStatus)">{{ labelOf(DIFF_STATUS, row.diffStatus) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="审批状态" width="110">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(APPROVAL_STATUS, row.approvalStatus)">{{ labelOf(APPROVAL_STATUS, row.approvalStatus) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="adjustNo" label="调整单号" min-width="165">
          <template slot-scope="{ row }">{{ row.adjustNo || '—' }}</template>
        </el-table-column>
        <el-table-column prop="rejectReason" label="驳回原因" min-width="140" show-overflow-tooltip>
          <template slot-scope="{ row }">{{ row.rejectReason || '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="185" class-name="no-print">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" @click="openReason(row)">打原因码</el-button>
            <el-button size="mini" type="text" @click="openFlow(row)">审批轨迹</el-button>
            <el-button size="mini" type="text" @click="fillStocktake(row)">带入单号</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager no-print">
        <span class="muted">已选 {{ selection.length }} 条</span>
        <el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize" @current-change="p => { q.pageNum = p; load() }" />
      </div>
    </el-card>

    <el-card shadow="never" class="box" v-if="dimension">
      <div class="sub-head">F-05 差异率与原因分布（并入既有 /reports/stocktake 口径，既有字段语义不变）</div>
      <div class="bar no-print">
        <el-input v-model="dim.warehouseId" size="small" clearable placeholder="仓库 ID(空=全部)" style="width: 165px" />
        <el-date-picker v-model="dim.from" size="small" type="date" value-format="yyyy-MM-dd" placeholder="开始日期" style="width: 150px" />
        <el-date-picker v-model="dim.to" size="small" type="date" value-format="yyyy-MM-dd" placeholder="结束日期" style="width: 150px" />
        <el-button size="small" type="primary" @click="loadDimension">按原因分布查看</el-button>
      </div>
      <div class="muted">
        盘点单 {{ dimension.total }} 张 · 盘盈 {{ dimension.summary && dimension.summary.profitQty }} · 盘亏 {{ dimension.summary && dimension.summary.lossQty }} ·
        差异率 {{ dimension.summary && dimension.summary.diffRate }}
      </div>
      <el-table :data="(dimension.reasonTotals ? dimension.reasonDistribution : [])" size="mini" border>
        <el-table-column prop="reasonCode" label="原因码" width="150" />
        <el-table-column prop="reasonName" label="原因名称" min-width="160" />
        <el-table-column prop="diffCount" label="差异条数" width="100" class-name="num" />
        <el-table-column prop="profitQty" label="盘盈数量" width="110" class-name="num" />
        <el-table-column prop="lossQty" label="盘亏数量" width="110" class-name="num" />
        <el-table-column prop="approvedCount" label="已通过" width="95" class-name="num" />
        <el-table-column prop="rejectedCount" label="已驳回" width="95" class-name="num" />
        <el-table-column prop="pendingCount" label="未审完" width="95" class-name="num" />
      </el-table>
      <div class="muted">
        合计：差异 {{ dimension.reasonTotals && dimension.reasonTotals.diffCount }} 条 ·
        盘盈 {{ dimension.reasonTotals && dimension.reasonTotals.profitQty }} · 盘亏 {{ dimension.reasonTotals && dimension.reasonTotals.lossQty }}
      </div>
    </el-card>

    <!-- 打原因码：方向不匹配会被后端拒绝 -->
    <el-dialog title="差异归类（打原因码）" :visible.sync="reasonVisible" width="620px">
      <el-form v-if="current" size="small" label-width="120px">
        <el-form-item label="盘点单号"><el-input :value="current.stocktakeNo" disabled /></el-form-item>
        <el-form-item label="账面 / 实盘 / 差异">
          <el-input :value="current.systemQty + ' / ' + current.countedQty + ' / ' + current.diffQty" disabled />
        </el-form-item>
        <el-form-item label="目标行数"><el-input :value="reasonTargets.length + ' 条'" disabled /></el-form-item>
        <el-form-item label="原因码" required>
          <el-select v-model="form.reasonCode" placeholder="选择原因码" style="width: 100%">
            <el-option v-for="r in enabledReasons" :key="r.reasonCode" :label="r.reasonName + '（' + r.reasonCode + ' · ' + (DIRECTIONS[r.diffDirection] || r.diffDirection) + '）'" :value="r.reasonCode" />
          </el-select>
        </el-form-item>
        <el-form-item label="原因说明"><el-input v-model="form.remark" type="textarea" :rows="2" placeholder="选填" /></el-form-item>
        <div class="muted">原因码是列转行配置：新增原因码在「差异原因码配置」页插一行即可，不需要改表结构。</div>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="reasonVisible = false">取消</el-button>
        <el-button size="small" type="primary" @click="submitReason">保存原因码</el-button>
      </div>
    </el-dialog>

    <!-- 驳回：原因必填 -->
    <el-dialog title="驳回差异（原因必填，库存不变）" :visible.sync="rejectVisible" width="560px">
      <el-form size="small" label-width="120px">
        <el-form-item label="驳回条数"><el-input :value="selection.length + ' 条'" disabled /></el-form-item>
        <el-form-item label="驳回原因" required>
          <el-input v-model="rejectReason" type="textarea" :rows="3" placeholder="请填写驳回原因（必填）" />
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="rejectVisible = false">取消</el-button>
        <el-button size="small" type="danger" @click="submitReject">确认驳回</el-button>
      </div>
    </el-dialog>

    <el-dialog title="审批轨迹（只读）" :visible.sync="flowVisible" width="700px">
      <div v-if="flow" class="snap">
        <div><b>差异行：</b>{{ flow.diffId }}　<b>流程：</b>{{ flow.flowCode }}　<b>配置：</b>{{ flow.flow && flow.flow.message }}</div>
        <div><b>当前审批状态：</b>{{ flow.state && flow.state.approvalStatus }}</div>
        <el-table :data="flow.records || []" size="mini" border style="margin-top: 8px">
          <el-table-column prop="nodeName" label="节点" min-width="130" />
          <el-table-column prop="action" label="动作" width="100" />
          <el-table-column prop="operator" label="操作人" width="120" />
          <el-table-column prop="comment" label="意见" min-width="170" show-overflow-tooltip />
          <el-table-column prop="createTime" label="时间" width="165" />
        </el-table>
      </div>
      <div slot="footer"><el-button size="small" @click="flowVisible = false">关闭</el-button></div>
    </el-dialog>
  </div>
</template>

<script>
import {
  DIFF_STATUS, APPROVAL_STATUS, DIRECTIONS, labelOf, typeOf, optionOf,
  v82Meta, diffPage, diffSync, diffMarkReason, diffSubmit, diffApprove, diffReject,
  diffAdjust, diffFlow, stocktakeReportWithReason
} from './api'

const emptyQ = () => ({
  pageNum: 1, pageSize: 10, stocktakeId: '', stocktakeNo: '', warehouseId: '',
  diffStatus: '', approvalStatus: '', reasonCode: '', direction: '', hasReason: ''
})

export default {
  name: 'V82StocktakeDiff',
  data () {
    return {
      DIFF_STATUS, APPROVAL_STATUS, DIRECTIONS,
      q: emptyQ(), records: [], total: 0, statusCount: {}, loading: false,
      warehouses: [], reasons: [], flowReady: false,
      op: { stocktakeId: '' },
      selection: [], current: null, reasonTargets: [],
      reasonVisible: false, rejectVisible: false, flowVisible: false, rejectReason: '', flow: null,
      form: { reasonCode: '', remark: '' },
      dimension: null, dim: { warehouseId: '', from: '', to: '' }
    }
  },
  computed: {
    diffStatusOptions () { return optionOf(DIFF_STATUS) },
    approvalOptions () {
      return Object.keys(APPROVAL_STATUS).map((k) => ({ value: k, label: APPROVAL_STATUS[k].label }))
    },
    enabledReasons () { return this.reasons.filter((r) => Number(r.enabled) === 1) }
  },
  created () {
    this.loadMeta()
    this.load()
  },
  methods: {
    labelOf, typeOf,
    async loadMeta () {
      try {
        const m = await v82Meta()
        this.warehouses = m.warehouses || []
        this.reasons = m.reasons || []
        this.flowReady = !!m.flowReady
      } catch (e) { /* 元数据失败不阻断列表 */ }
    },
    async load () {
      this.loading = true
      try {
        const r = await diffPage({ ...this.q })
        this.records = (r && r.records) || []
        this.total = (r && r.total) || 0
        this.statusCount = (r && r.statusCount) || {}
      } catch (e) { /* 拦截器已提示 */ }
      this.loading = false
    },
    reset () { this.q = emptyQ(); this.load() },
    onSelect (rows) { this.selection = rows },
    fillStocktake (row) { this.op.stocktakeId = row.stocktakeId },
    selectedIds () { return this.selection.map((r) => r.id) },

    async doSync () {
      if (!this.op.stocktakeId) return this.$message.warning('请先填盘点单 ID')
      try {
        const r = await diffSync({ stocktakeId: this.op.stocktakeId })
        this.$message.success((r.replayed ? '幂等重放：' : '') + '生成差异行 ' + r.generatedCount +
          ' 条，跳过已进入流程 ' + r.skippedCount + ' 条，作废 ' + r.voidedCount + ' 条')
        this.q.stocktakeId = this.op.stocktakeId
        this.load()
      } catch (e) { /* 拦截器已提示 */ }
    },

    openReason (row) {
      this.current = row
      const selected = this.selection.length ? this.selection : [row]
      const ids = selected.map((r) => r.id)
      this.reasonTargets = ids.includes(row.id) ? selected : [row]
      this.form = { reasonCode: row.reasonCode || '', remark: row.reasonRemark || '' }
      this.reasonVisible = true
    },
    async submitReason () {
      if (!this.form.reasonCode) return this.$message.warning('请选择原因码')
      try {
        const r = await diffMarkReason({
          diffIds: this.reasonTargets.map((x) => x.id),
          reasonCode: this.form.reasonCode,
          remark: this.form.remark
        })
        this.$message.success((r.replayed ? '幂等重放：' : '') + '已归类 ' + r.markedCount + ' 条差异为「' + r.reasonName + '」')
        this.reasonVisible = false
        this.load()
      } catch (e) { /* 拦截器已提示 */ }
    },

    openSubmit () {
      const payload = this.selection.length
        ? { diffIds: this.selectedIds() }
        : { stocktakeId: this.q.stocktakeId || this.op.stocktakeId }
      if (!this.selection.length && !payload.stocktakeId) {
        return this.$message.warning('请勾选差异行，或填写盘点单 ID 做整单提交')
      }
      this.$confirm('提交后进入审批流（flow_code=wms_stocktake_diff），审批前不得生成调整单、不得解冻。确认提交？', '提交审核', { type: 'warning' })
        .then(async () => {
          const r = await diffSubmit(payload)
          this.$message.success((r.replayed ? '幂等重放：' : '') + '已提交审核 ' + r.submittedCount + ' 条')
          this.load()
        })
        .catch(() => {})
    },

    openApprove () {
      if (!this.selection.length) return this.$message.warning('请勾选待审核的差异行')
      this.$confirm('审核通过只改状态与原因码，不会改动库存数量；生成调整单时才调库存。确认通过？', '审核通过', { type: 'warning' })
        .then(async () => {
          const r = await diffApprove({ diffIds: this.selectedIds() })
          this.$message.success((r.replayed ? '幂等重放：' : '') + '审核通过 ' + r.approvedCount + ' 条（库存未变，待生成调整单）')
          this.load()
        })
        .catch(() => {})
    },

    openReject () {
      if (!this.selection.length) return this.$message.warning('请勾选待审核的差异行')
      this.rejectReason = ''
      this.rejectVisible = true
    },
    async submitReject () {
      if (!this.rejectReason) return this.$message.warning('驳回必须填写原因')
      try {
        const r = await diffReject({ diffIds: this.selectedIds(), rejectReason: this.rejectReason })
        this.$message.success((r.replayed ? '幂等重放：' : '') + '已驳回 ' + r.rejectedCount + ' 条（库存不变）')
        this.rejectVisible = false
        this.load()
      } catch (e) { /* 拦截器已提示 */ }
    },

    async doAdjust () {
      const stocktakeId = this.q.stocktakeId || this.op.stocktakeId
      if (!stocktakeId) return this.$message.warning('请填写盘点单 ID（生成调整单按盘点单维度执行）')
      try {
        await this.$confirm('生成调整单会先解冻该盘点单，再按「已审核通过」的差异逐条经 InventoryCoreService 调库存并写 ADJUST 流水；驳回与未审行不动库存。确认执行？', '生成盘点调整单', { type: 'warning' })
        const r = await diffAdjust({ stocktakeId })
        this.$message.success((r.replayed ? '幂等重放：' : '') + '调整单 ' + r.adjustNo + '：调整 ' + r.adjustedCount +
          ' 条，盘盈 ' + r.profitQty + '，盘亏 ' + r.lossQty + '，驳回未调整 ' + r.rejectedQty)
        this.load()
      } catch (e) { /* 取消或后端拒绝（40821=存在未审差异） */ }
    },

    async openFlow (row) {
      try {
        this.flow = await diffFlow(row.id)
        this.flowVisible = true
      } catch (e) { /* 拦截器已提示 */ }
    },

    async loadDimension () {
      try {
        this.dimension = await stocktakeReportWithReason({
          warehouseId: this.dim.warehouseId || undefined,
          from: this.dim.from || undefined,
          to: this.dim.to || undefined
        })
      } catch (e) { /* 拦截器已提示 */ }
    }
  }
}
</script>

<style scoped>
.v82-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v82-head { margin-bottom: 14px; display: flex; justify-content: space-between; align-items: flex-start; }
.v82-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v82-head p { margin: 0; font-size: 12px; color: #64748b; max-width: 1080px; line-height: 1.7; }
.kpis { display: grid; grid-template-columns: repeat(6, 1fr); gap: 12px; margin: 12px 0 14px; }
.kpi { background: #fff; border: 1px solid #edf0f6; border-radius: 8px; padding: 12px 14px; }
.kpi label { font-size: 12px; color: #94a3b8; }
.kpi b { display: block; font-size: 22px; margin-top: 6px; color: #1e293b; font-variant-numeric: tabular-nums; }
.kpi.hl b { color: #e1251b; }
.kpi small { color: #94a3b8; font-size: 11px; font-weight: 400; }
.box { border-radius: 8px; margin-bottom: 12px; }
.sub-head { font-size: 13px; font-weight: 600; color: #334155; margin-bottom: 10px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; line-height: 1.8; }
.pager { display: flex; justify-content: space-between; align-items: center; margin-top: 10px; }
.snap { font-size: 12px; line-height: 2; }
.num { font-variant-numeric: tabular-nums; }
.profit { color: #16a34a; font-weight: 600; }
.loss { color: #e1251b; font-weight: 600; }
</style>
