<template>
  <div class="v71-page">
    <div class="v71-head">
      <div>
        <h2>V7.1 短拣确认与补拣闭环</h2>
        <p>F-03 短拣确认 → 补拣任务（待派工）→ 派工（补拣中）→ 完成；待派工/补拣中可取消，完成与已取消为终态 · F-04 缺货关闭=放弃补拣，只关订单行不发货 · 状态非法跃迁由后端返回中文原因，前端不硬拦</p>
      </div>
      <div>
        <el-button size="small" type="primary" @click="openConfirm()">登记短拣</el-button>
        <el-button size="small" @click="refreshAll">刷新</el-button>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <div class="sub-head">补拣任务列表（F-03）</div>
      <div class="bar">
        <el-input v-model="q.repickNo" size="small" clearable placeholder="补拣单号" style="width: 170px" />
        <el-input v-model="q.orderNo" size="small" clearable placeholder="出库单号" style="width: 165px" />
        <el-select v-model="q.status" size="small" clearable placeholder="补拣状态" style="width: 130px">
          <el-option v-for="o in statusOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-input v-model="q.assigneeName" size="small" clearable placeholder="处理人" style="width: 130px" />
        <el-input v-model="q.waveNo" size="small" clearable placeholder="波次号" style="width: 140px" />
        <el-select v-model="q.warehouseId" size="small" clearable filterable placeholder="仓库" style="width: 170px">
          <el-option v-for="w in warehouses" :key="w.id" :label="w.label" :value="w.id" />
        </el-select>
        <el-button size="small" type="primary" @click="load">查询</el-button>
        <el-button size="small" @click="reset">重置</el-button>
      </div>
      <el-table :data="records" size="mini" border v-loading="loading">
        <el-table-column prop="repickNo" label="补拣单号" min-width="180" />
        <el-table-column prop="orderNo" label="出库单号" min-width="160" />
        <el-table-column prop="pickTaskNo" label="拣货任务号" min-width="170">
          <template slot-scope="{ row }">{{ row.pickTaskNo || '—' }}</template>
        </el-table-column>
        <el-table-column prop="skuId" label="SKU" min-width="130" />
        <el-table-column prop="locationId" label="库位" min-width="110">
          <template slot-scope="{ row }">{{ row.locationId || '—' }}</template>
        </el-table-column>
        <el-table-column prop="waveNo" label="波次" width="120">
          <template slot-scope="{ row }">{{ row.waveNo || '—' }}</template>
        </el-table-column>
        <el-table-column prop="shortQty" label="短拣量" width="90" class-name="num" />
        <el-table-column prop="repickQty" label="补拣量" width="90" class-name="num" />
        <el-table-column label="状态" width="100">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(REPICK_STATUSES, row.status)">{{ row.statusLabel || labelOf(REPICK_STATUSES, row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="处理人" width="110">
          <template slot-scope="{ row }">{{ row.assigneeName || '—' }}</template>
        </el-table-column>
        <el-table-column label="确认 / 派工 / 完成" min-width="230">
          <template slot-scope="{ row }">
            {{ (row.confirmedAt || '—') + ' / ' + (row.assignedAt || '—') + ' / ' + (row.finishedAt || '—') }}
          </template>
        </el-table-column>
        <el-table-column prop="shortReason" label="短拣原因" min-width="180" show-overflow-tooltip>
          <template slot-scope="{ row }">{{ row.shortReason || '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="270">
          <template slot-scope="{ row }">
            <el-button v-if="row.status === 'CREATED'" size="mini" type="text" @click="openConfirm(row)">确认短拣</el-button>
            <el-button v-if="row.status === 'CREATED'" size="mini" type="text" @click="openAssign(row)">派工</el-button>
            <el-button v-if="row.status === 'ASSIGNED'" size="mini" type="text" @click="doDone(row)">完成</el-button>
            <el-button v-if="row.status === 'ASSIGNED'" size="mini" type="text" @click="openCancel(row)">取消</el-button>
            <el-button v-if="row.status === 'CREATED' || row.status === 'ASSIGNED'" size="mini" type="text" style="color: #e6a23c" @click="openStockout(row)">缺货关闭</el-button>
            <el-button size="mini" type="text" @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager">
        <el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize"
          @current-change="p => { q.pageNum = p; load() }" />
      </div>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="sub-head">缺货关闭记录（F-04：只追加台账，订单状态不动，绝不置为已发运）</div>
      <div class="bar">
        <el-input v-model="sq.orderNo" size="small" clearable placeholder="出库单号" style="width: 170px" />
        <el-select v-model="sq.reasonCode" size="small" clearable placeholder="关闭原因分类" style="width: 160px">
          <el-option v-for="o in reasonOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-button size="small" type="primary" @click="loadStockouts">查询</el-button>
        <el-button size="small" @click="resetStockouts">重置</el-button>
      </div>
      <el-table :data="stockouts" size="mini" border v-loading="stockoutLoading">
        <el-table-column prop="closeNo" label="关闭单号" min-width="180" />
        <el-table-column prop="orderNo" label="出库单号" min-width="160" />
        <el-table-column prop="repickNo" label="补拣单号" min-width="175">
          <template slot-scope="{ row }">{{ row.repickNo || '—' }}</template>
        </el-table-column>
        <el-table-column prop="lineNo" label="行" width="55" />
        <el-table-column prop="skuId" label="SKU" min-width="130" />
        <el-table-column prop="shortQty" label="短拣量" width="90" class-name="num" />
        <el-table-column prop="closedQty" label="关闭量" width="90" class-name="num" />
        <el-table-column label="原因分类" width="125">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(STOCKOUT_REASONS, row.reasonCode)">{{ row.reasonCodeLabel || labelOf(STOCKOUT_REASONS, row.reasonCode) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="reason" label="关闭原因" min-width="200" show-overflow-tooltip />
        <el-table-column prop="orderStatusBefore" label="订单状态(关闭前)" width="140" />
        <el-table-column prop="itemStatusAfter" label="订单行(关闭后)" width="140" />
        <el-table-column prop="operator" label="操作人" width="100" />
        <el-table-column prop="createTime" label="关闭时间" min-width="155" />
      </el-table>
      <div class="pager">
        <el-pagination small layout="total,prev,pager,next" :total="stockoutTotal" :current-page="sq.pageNum" :page-size="sq.pageSize"
          @current-change="p => { sq.pageNum = p; loadStockouts() }" />
      </div>
    </el-card>

    <el-dialog title="确认短拣（登记短拣量并生成补拣任务）" :visible.sync="confirmVisible" width="580px">
      <el-form size="small" label-width="120px">
        <el-form-item label="拣货任务号">
          <el-input v-model="confirmForm.pickTaskNo" placeholder="必填：拣货任务号（从列表行打开时已预填）" />
        </el-form-item>
        <el-form-item label="短拣量">
          <el-input v-model="confirmForm.shortQty" placeholder="必填：大于 0 且小于拣货任务数量" />
        </el-form-item>
        <el-form-item label="补拣量">
          <el-input v-model="confirmForm.repickQty" placeholder="选填：默认等于短拣量，不得超过短拣量" />
        </el-form-item>
        <el-form-item label="短拣原因">
          <el-input v-model="confirmForm.shortReason" placeholder="选填：例如库位实物不足" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="confirmForm.remark" type="textarea" :rows="2" placeholder="备注（可选）" />
        </el-form-item>
      </el-form>
      <div class="muted" style="padding: 0 20px 8px">
        短拣量 / 补拣量为业务入参；补拣单号、状态、处理人、完成时间等由后端回写，前端不可编辑。
      </div>
      <div slot="footer">
        <el-button size="small" @click="confirmVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="saving" @click="submitConfirm">确认短拣</el-button>
      </div>
    </el-dialog>

    <el-dialog title="补拣派工（待派工 → 补拣中）" :visible.sync="assignVisible" width="540px">
      <el-form size="small" label-width="120px">
        <el-form-item label="补拣单号">
          <el-input :value="assignForm.repickNo" disabled />
        </el-form-item>
        <el-form-item label="当前状态">
          <el-tag size="mini" type="warning">待派工</el-tag>
        </el-form-item>
        <el-form-item label="处理人账号">
          <el-select v-model="assignForm.assigneeId" filterable clearable placeholder="选择处理人" style="width: 100%" @change="onAssigneeChange">
            <el-option v-for="u in users" :key="u.id" :label="u.label" :value="u.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="处理人姓名">
          <el-input v-model="assignForm.assigneeName" placeholder="必填：处理人（选择账号后自动带出）" />
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="assignVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="saving" @click="submitAssign">确认派工</el-button>
      </div>
    </el-dialog>

    <el-dialog title="取消补拣（补拣中 / 待派工 → 已取消）" :visible.sync="cancelVisible" width="520px">
      <el-form size="small" label-width="120px">
        <el-form-item label="补拣单号">
          <el-input :value="cancelForm.repickNo" disabled />
        </el-form-item>
        <el-form-item label="取消原因">
          <el-input v-model="cancelForm.reason" type="textarea" :rows="3" placeholder="必填：取消原因（缺失将被后端拒绝）" />
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="cancelVisible = false">返回</el-button>
        <el-button size="small" type="primary" :loading="saving" @click="submitCancel">确认取消</el-button>
      </div>
    </el-dialog>

    <el-dialog title="缺货关闭（放弃补拣，只关订单行不发货）" :visible.sync="stockoutVisible" width="560px">
      <el-form size="small" label-width="120px">
        <el-form-item label="补拣单号">
          <el-input :value="stockoutForm.repickNo" disabled />
        </el-form-item>
        <el-form-item label="原因分类">
          <el-select v-model="stockoutForm.reasonCode" style="width: 100%">
            <el-option v-for="o in reasonOptions" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="关闭原因">
          <el-input v-model="stockoutForm.reason" type="textarea" :rows="3" placeholder="必填：关闭原因（例如连续两次补拣仍无实物）" />
        </el-form-item>
      </el-form>
      <div class="muted" style="padding: 0 20px 8px">
        缺货关闭只把订单行置为部分满足并留记录，出库单状态保持不变，不会变成已发运。
      </div>
      <div slot="footer">
        <el-button size="small" @click="stockoutVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="saving" @click="submitStockout">确认缺货关闭</el-button>
      </div>
    </el-dialog>

    <el-drawer title="补拣任务详情（业务字段只读）" :visible.sync="detailVisible" size="660px">
      <div class="detail-body" v-loading="detailLoading">
        <template v-if="detail">
          <el-form size="small" label-width="120px">
            <el-form-item label="补拣单号"><el-input :value="detail.repickNo" disabled /></el-form-item>
            <el-form-item label="出库单号"><el-input :value="detail.orderNo" disabled /></el-form-item>
            <el-form-item label="拣货任务号"><el-input :value="detail.pickTaskNo || '—'" disabled /></el-form-item>
            <el-form-item label="SKU / 库位"><el-input :value="(detail.skuId || '—') + ' / ' + (detail.locationId || '—')" disabled /></el-form-item>
            <el-form-item label="批次 / 波次"><el-input :value="(detail.batchNo || '—') + ' / ' + (detail.waveNo || '—')" disabled /></el-form-item>
            <el-form-item label="短拣 / 补拣量"><el-input :value="detail.shortQty + ' / ' + detail.repickQty" disabled /></el-form-item>
            <el-form-item label="补拣状态">
              <el-tag size="mini" :type="typeOf(REPICK_STATUSES, detail.status)">{{ detail.statusLabel || labelOf(REPICK_STATUSES, detail.status) }}</el-tag>
            </el-form-item>
            <el-form-item label="处理人"><el-input :value="detail.assigneeName || '—'" disabled /></el-form-item>
            <el-form-item label="确认人 / 时间"><el-input :value="(detail.confirmedBy || '—') + ' / ' + (detail.confirmedAt || '—')" disabled /></el-form-item>
            <el-form-item label="派工时间"><el-input :value="detail.assignedAt || '—'" disabled /></el-form-item>
            <el-form-item label="完成时间"><el-input :value="detail.finishedAt || '—'" disabled /></el-form-item>
            <el-form-item label="取消时间 / 原因"><el-input :value="(detail.cancelledAt || '—') + ' / ' + (detail.cancelReason || '—')" disabled /></el-form-item>
            <el-form-item label="短拣原因"><el-input :value="detail.shortReason || '—'" disabled /></el-form-item>
            <el-form-item label="备注"><el-input :value="detail.remark || '—'" disabled /></el-form-item>
            <el-form-item label="后端允许动作">
              <span class="muted">{{ (detail.allowedActions || []).join(' / ') || '终态，无可执行动作' }}</span>
            </el-form-item>
          </el-form>

          <div class="sub-head">关联拣货任务（只读）</div>
          <el-table :data="detail.pickTask ? [detail.pickTask] : []" size="mini" border>
            <el-table-column prop="taskNo" label="任务号" min-width="170" />
            <el-table-column prop="taskQty" label="任务量" width="90" class-name="num" />
            <el-table-column prop="pickedQty" label="已拣量" width="90" class-name="num" />
            <el-table-column prop="waveNo" label="波次" width="110" />
            <el-table-column prop="status" label="任务状态" width="110" />
          </el-table>

          <div class="sub-head">关联出库单（只读）</div>
          <el-table :data="detail.order ? [detail.order] : []" size="mini" border>
            <el-table-column prop="orderNo" label="出库单号" min-width="170" />
            <el-table-column prop="status" label="订单状态" width="120" />
            <el-table-column prop="carrier" label="承运商" width="110" />
            <el-table-column prop="warehouseId" label="仓库" width="90" />
          </el-table>

          <div class="sub-head">缺货关闭记录（只追加）</div>
          <el-table :data="detail.stockoutClose ? [detail.stockoutClose] : []" size="mini" border>
            <el-table-column prop="closeNo" label="关闭单号" min-width="175" />
            <el-table-column label="原因分类" width="125">
              <template slot-scope="{ row }">{{ labelOf(STOCKOUT_REASONS, row.reasonCode) }}</template>
            </el-table-column>
            <el-table-column prop="reason" label="关闭原因" min-width="200" show-overflow-tooltip />
            <el-table-column prop="itemStatusAfter" label="订单行(关闭后)" width="140" />
            <el-table-column prop="operator" label="操作人" width="95" />
          </el-table>
        </template>
      </div>
    </el-drawer>
  </div>
</template>

<script>
import {
  REPICK_STATUSES, STOCKOUT_REASONS,
  labelOf, typeOf, optionOf,
  repickPage, repickDetail, repickConfirm, repickAssign, repickDone, repickCancel,
  stockoutClose, stockoutPage, refOptions
} from './api'

const emptyQ = () => ({ repickNo: '', orderNo: '', status: '', assigneeName: '', waveNo: '', warehouseId: '', pageNum: 1, pageSize: 10 })
const emptySq = () => ({ orderNo: '', reasonCode: '', pageNum: 1, pageSize: 10 })

export default {
  name: 'V71OutboundRepick',
  data() {
    return {
      REPICK_STATUSES,
      STOCKOUT_REASONS,
      // 补拣任务列表
      q: emptyQ(),
      records: [],
      total: 0,
      loading: false,
      // 缺货关闭记录
      sq: emptySq(),
      stockouts: [],
      stockoutTotal: 0,
      stockoutLoading: false,
      // 确认短拣
      confirmVisible: false,
      confirmForm: { pickTaskNo: '', shortQty: '', repickQty: '', shortReason: '', remark: '' },
      // 派工
      assignVisible: false,
      assignForm: { repickNo: '', assigneeId: '', assigneeName: '' },
      // 取消
      cancelVisible: false,
      cancelForm: { repickNo: '', reason: '' },
      // 缺货关闭
      stockoutVisible: false,
      stockoutForm: { repickNo: '', reasonCode: 'OUT_OF_STOCK', reason: '' },
      // 详情抽屉
      detailVisible: false,
      detailLoading: false,
      detail: null,
      saving: false,
      // 只读参考数据
      warehouses: [],
      users: []
    }
  },
  computed: {
    statusOptions() { return optionOf(REPICK_STATUSES) },
    reasonOptions() { return optionOf(STOCKOUT_REASONS) }
  },
  created() {
    this.init()
  },
  methods: {
    labelOf,
    typeOf,
    async init() {
      await this.loadRefOptions()
      await this.load()
      await this.loadStockouts()
    },
    async loadRefOptions() {
      try {
        const data = await refOptions()
        this.warehouses = data.warehouses || []
        this.users = data.users || []
      } catch (err) {
        this.warehouses = []
        this.users = []
      }
    },
    refreshAll() {
      this.load()
      this.loadStockouts()
    },
    // ---------------- 补拣任务列表 ----------------
    async load() {
      this.loading = true
      try {
        const data = await repickPage(this.q)
        this.records = data.records || []
        this.total = data.total || 0
      } catch (err) {
        this.$message.error(err.message || '补拣任务查询失败')
      } finally {
        this.loading = false
      }
    },
    reset() {
      this.q = emptyQ()
      this.load()
    },
    async loadStockouts() {
      this.stockoutLoading = true
      try {
        const data = await stockoutPage(this.sq)
        this.stockouts = data.records || []
        this.stockoutTotal = data.total || 0
      } catch (err) {
        this.$message.error(err.message || '缺货关闭记录查询失败')
      } finally {
        this.stockoutLoading = false
      }
    },
    resetStockouts() {
      this.sq = emptySq()
      this.loadStockouts()
    },
    async openDetail(row) {
      this.detail = null
      this.detailVisible = true
      this.detailLoading = true
      try {
        this.detail = await repickDetail(row.id)
      } catch (err) {
        this.$message.error(err.message || '补拣任务详情加载失败')
      } finally {
        this.detailLoading = false
      }
    },
    // ---------------- 确认短拣 ----------------
    openConfirm(row) {
      // 从行内打开时预填该行拣货任务号；若该任务已有未闭环补拣任务，后端会返回中文原因，前端原样展示
      this.confirmForm = { pickTaskNo: row ? (row.pickTaskNo || '') : '', shortQty: '', repickQty: '', shortReason: '', remark: '' }
      this.confirmVisible = true
    },
    async submitConfirm() {
      if (!this.confirmForm.pickTaskNo) {
        this.$message.warning('请填写拣货任务号')
        return
      }
      if (!this.confirmForm.shortQty) {
        this.$message.warning('请填写短拣量')
        return
      }
      this.saving = true
      try {
        const out = await repickConfirm({
          pickTaskNo: this.confirmForm.pickTaskNo.trim(),
          shortQty: this.confirmForm.shortQty,
          repickQty: this.confirmForm.repickQty,
          shortReason: this.confirmForm.shortReason,
          remark: this.confirmForm.remark
        })
        this.$message.success(out.replayed ? '重复请求已回放（未重复建补拣任务）' : '短拣已确认，补拣任务：' + out.repickNo)
        this.confirmVisible = false
        await this.load()
      } catch (err) {
        // 短拣量超任务量、已有未闭环补拣任务等业务拒绝，直接展示后端中文原因
        this.$message.error(err.message || '确认短拣失败')
      } finally {
        this.saving = false
      }
    },
    // ---------------- 派工 ----------------
    openAssign(row) {
      this.assignForm = { repickNo: row.repickNo, assigneeId: '', assigneeName: row.assigneeName || '' }
      this.assignVisible = true
    },
    onAssigneeChange(assigneeId) {
      const u = this.users.find((x) => String(x.id) === String(assigneeId))
      this.assignForm.assigneeName = u ? u.label : ''
    },
    async submitAssign() {
      if (!this.assignForm.assigneeName) {
        this.$message.warning('请填写处理人姓名')
        return
      }
      this.saving = true
      try {
        await repickAssign({
          repickNo: this.assignForm.repickNo,
          assigneeId: this.assignForm.assigneeId,
          assigneeName: this.assignForm.assigneeName
        })
        this.$message.success('已派工：' + this.assignForm.repickNo)
        this.assignVisible = false
        await this.load()
      } catch (err) {
        this.$message.error(err.message || '派工失败')
      } finally {
        this.saving = false
      }
    },
    // ---------------- 完成 ----------------
    async doDone(row) {
      try {
        await this.$confirm('确认补拣任务 ' + row.repickNo + ' 已完成？补拣完成后不可再取消。', '提示', { type: 'warning' })
      } catch (e) {
        return
      }
      this.saving = true
      try {
        await repickDone({ repickNo: row.repickNo })
        this.$message.success('补拣任务已完成：' + row.repickNo)
        await this.load()
      } catch (err) {
        // 未派工直接完成等非法跃迁由后端拒绝，前端只展示中文原因
        this.$message.error(err.message || '补拣完成失败')
      } finally {
        this.saving = false
      }
    },
    // ---------------- 取消 ----------------
    openCancel(row) {
      this.cancelForm = { repickNo: row.repickNo, reason: '' }
      this.cancelVisible = true
    },
    async submitCancel() {
      if (!this.cancelForm.reason) {
        this.$message.warning('请填写取消原因')
        return
      }
      this.saving = true
      try {
        await repickCancel({ repickNo: this.cancelForm.repickNo, reason: this.cancelForm.reason })
        this.$message.success('补拣任务已取消：' + this.cancelForm.repickNo)
        this.cancelVisible = false
        await this.load()
      } catch (err) {
        this.$message.error(err.message || '取消补拣失败')
      } finally {
        this.saving = false
      }
    },
    // ---------------- 缺货关闭 ----------------
    openStockout(row) {
      this.stockoutForm = { repickNo: row.repickNo, reasonCode: 'OUT_OF_STOCK', reason: '' }
      this.stockoutVisible = true
    },
    async submitStockout() {
      if (!this.stockoutForm.reason) {
        this.$message.warning('请填写缺货关闭原因')
        return
      }
      this.saving = true
      try {
        const out = await stockoutClose({
          repickNo: this.stockoutForm.repickNo,
          reasonCode: this.stockoutForm.reasonCode,
          reason: this.stockoutForm.reason
        })
        this.$message.success('已缺货关闭：' + out.closeNo + '，订单行置为 ' + out.itemStatusAfter
          + '，出库单状态保持 ' + out.orderStatus)
        this.stockoutVisible = false
        await this.load()
        await this.loadStockouts()
      } catch (err) {
        this.$message.error(err.message || '缺货关闭失败')
      } finally {
        this.saving = false
      }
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
.bar { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 10px; align-items: center; }
.sub-head { font-weight: 600; margin-bottom: 10px; font-size: 13px; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.muted { color: #909399; font-size: 12px; line-height: 20px; }
.detail-body { padding: 0 16px 20px; }
</style>
