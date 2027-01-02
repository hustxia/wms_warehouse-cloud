<template>
  <div class="v71-page">
    <div class="v71-head">
      <div>
        <h2>V7.1 收货容差配置与校验</h2>
        <p>F-01 容差规则（SKU / 供应商两档作用域，生效/失效，新增规则零 DDL） · F-02 收货容差校验（allow / warn / block + 差值 + 容差上下限 + 命中规则） · 决策日志只追加（无改删）</p>
      </div>
      <div>
        <el-button size="small" type="primary" @click="openCreate">新增容差规则</el-button>
        <el-button size="small" @click="load">刷新</el-button>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <div class="bar">
        <el-input v-model="q.ruleNo" size="small" clearable placeholder="规则编号" style="width: 190px" />
        <el-input v-model="q.ruleName" size="small" clearable placeholder="规则名称" style="width: 190px" />
        <el-select v-model="q.scopeType" size="small" clearable placeholder="作用域" style="width: 170px">
          <el-option v-for="o in scopeOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select v-model="q.status" size="small" clearable placeholder="状态" style="width: 120px">
          <el-option v-for="o in ruleStatusOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-button size="small" type="primary" @click="load">查询</el-button>
        <el-button size="small" @click="reset">重置</el-button>
      </div>
      <el-table :data="records" size="mini" border v-loading="loading">
        <el-table-column prop="ruleNo" label="规则编号" min-width="180" />
        <el-table-column prop="ruleName" label="规则名称" min-width="180" />
        <el-table-column label="作用域" width="140">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(SCOPE_TYPES, row.scopeType)">{{ labelOf(SCOPE_TYPES, row.scopeType) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="作用对象" min-width="190">
          <template slot-scope="{ row }">{{ scopeTarget(row) }}</template>
        </el-table-column>
        <el-table-column label="超收容差(%)" width="110" class-name="num">
          <template slot-scope="{ row }">{{ fmtRatio(row.overRatio) }}</template>
        </el-table-column>
        <el-table-column label="短收容差(%)" width="110" class-name="num">
          <template slot-scope="{ row }">{{ fmtRatio(row.underRatio) }}</template>
        </el-table-column>
        <el-table-column label="超容差处理" width="120">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="isBlock(row.block) ? 'danger' : 'warning'">{{ isBlock(row.block) ? '拦截(BLOCK)' : '提示(WARN)' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(RULE_STATUSES, row.status)">{{ labelOf(RULE_STATUSES, row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="remark" label="规则说明" min-width="180" show-overflow-tooltip />
        <el-table-column label="更新" min-width="160">
          <template slot-scope="{ row }">{{ row.updateBy || row.createBy }} / {{ row.updateTime || row.createTime }}</template>
        </el-table-column>
        <el-table-column label="操作" width="190">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" @click="openEdit(row)">编辑</el-button>
            <el-button size="mini" type="text" @click="toggleStatus(row)">{{ row.status === 'ENABLED' ? '失效' : '生效' }}</el-button>
            <el-button size="mini" type="text" style="color: #f56c6c" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager">
        <el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize"
          @current-change="p => { q.pageNum = p; load() }" />
      </div>
    </el-card>

    <div class="grid">
      <el-card shadow="never" class="inner">
        <div class="sub-head">F-02 收货容差校验（试算，不落库存）</div>
        <el-form size="small" label-width="110px">
          <el-form-item label="入库单">
            <el-select v-model="chk.orderId" filterable clearable placeholder="选择入库单" style="width: 100%" @change="loadOrderItems">
              <el-option v-for="o in orders" :key="o.id" :label="o.orderNo + ' / ' + o.status" :value="o.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="入库单明细">
            <el-select v-model="chk.itemId" filterable clearable placeholder="选择明细行" style="width: 100%" @change="onItemChange">
              <el-option v-for="it in items" :key="it.id" :label="'行' + it.lineNo + ' / ' + (it.skuName || it.skuId) + ' / 预期 ' + it.expectedQty + ' / 已收 ' + it.receivedQty" :value="it.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="预期数量">
            <!-- 业务字段双层只读：后端按明细回显，前端禁用输入 -->
            <el-input :value="chk.expectedQty" disabled />
          </el-form-item>
          <el-form-item label="已收数量">
            <el-input :value="chk.alreadyReceived" disabled />
          </el-form-item>
          <el-form-item label="本次实收">
            <el-input v-model="chk.receivedQty" placeholder="本次实收数量" />
          </el-form-item>
          <el-form-item label="">
            <el-button size="small" type="primary" :loading="checking" @click="doCheck">执行容差校验</el-button>
            <span class="muted" style="margin-left: 8px">结果会落入只追加决策日志</span>
          </el-form-item>
        </el-form>
        <div v-if="checkResult" class="snap">
          <div>
            <b>决策：</b>
            <el-tag size="mini" :type="typeOf(DECISIONS, checkResult.decision)">{{ labelOf(DECISIONS, checkResult.decision) }}</el-tag>
            <span class="chip">allow={{ checkResult.allow }}</span>
            <span class="chip">warn={{ checkResult.warn }}</span>
            <span class="chip">block={{ checkResult.block }}</span>
            <span v-if="checkResult.replayed" class="chip">已按 requestId 回放（未重复落库）</span>
          </div>
          <div><b>本次实收 / 累计实收：</b>{{ checkResult.receivedQty }} / {{ checkResult.totalReceivedQty }}</div>
          <div><b>预期 / 差值 / 方向：</b>{{ checkResult.expectedQty }} / {{ checkResult.diffQty }} / {{ labelOf(DIFF_DIRECTIONS, checkResult.direction) }}</div>
          <div><b>容差上下限：</b>{{ checkResult.toleranceMin }} ~ {{ checkResult.toleranceMax }}（超收 {{ fmtRatio(checkResult.overRatio) }}% / 短收 {{ fmtRatio(checkResult.underRatio) }}%）</div>
          <div><b>命中规则：</b>{{ checkResult.hitRuleNo || '未命中规则（默认 0% 容差，默认拦截）' }}　<b>作用域：</b>{{ checkResult.hitScopeType || 'DEFAULT' }}</div>
          <div><b>说明：</b>{{ checkResult.reason }}</div>
          <div class="muted">决策日志号：{{ checkResult.logNo }}</div>
        </div>
      </el-card>

      <el-card shadow="never" class="inner">
        <div class="sub-head">校验决策日志（只追加：无 deleted 列、无改删端点）</div>
        <div class="bar">
          <el-input v-model="lq.logNo" size="small" clearable placeholder="日志号" style="width: 170px" />
          <el-select v-model="lq.decision" size="small" clearable placeholder="决策" style="width: 130px">
            <el-option v-for="o in decisionOptions" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
          <el-button size="small" @click="loadLogs">查询</el-button>
        </div>
        <el-table :data="logs" size="mini" border v-loading="logLoading">
          <el-table-column prop="logNo" label="日志号" min-width="180" />
          <el-table-column prop="orderNo" label="入库单号" min-width="150" />
          <el-table-column prop="lineNo" label="行" width="55" />
          <el-table-column label="预期/累计实收/差值" min-width="150">
            <template slot-scope="{ row }">{{ row.expectedQty }} / {{ row.totalReceivedQty }} / {{ row.diffQty }}</template>
          </el-table-column>
          <el-table-column label="决策" width="110">
            <template slot-scope="{ row }">
              <el-tag size="mini" :type="typeOf(DECISIONS, row.decision)">{{ labelOf(DECISIONS, row.decision) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="hitRuleNo" label="命中规则" min-width="170">
            <template slot-scope="{ row }">{{ row.hitRuleNo || 'DEFAULT' }}</template>
          </el-table-column>
          <el-table-column prop="reason" label="说明" min-width="240" show-overflow-tooltip />
          <el-table-column prop="createBy" label="操作人" width="100" />
          <el-table-column prop="operatedAt" label="决策时间" min-width="160" />
        </el-table>
        <div class="pager">
          <el-pagination small layout="total,prev,pager,next" :total="logTotal" :current-page="lq.pageNum" :page-size="lq.pageSize"
            @current-change="p => { lq.pageNum = p; loadLogs() }" />
        </div>
      </el-card>
    </div>

    <el-dialog :title="form.id ? '编辑容差规则' : '新增容差规则（零 DDL）'" :visible.sync="formVisible" width="600px">
      <el-form size="small" label-width="120px">
        <el-form-item label="规则名称">
          <el-input v-model="form.ruleName" placeholder="中文规则名称" />
        </el-form-item>
        <el-form-item label="作用域">
          <el-radio-group v-model="form.scopeType" @change="onScopeChange">
            <el-radio label="SKU">按 SKU</el-radio>
            <el-radio label="SUPPLIER">按供应商</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="form.scopeType === 'SKU'" label="SKU">
          <el-select v-model="form.skuId" filterable clearable placeholder="选择 SKU" style="width: 100%">
            <el-option v-for="s in skus" :key="s.id" :label="(s.skuCode || '') + ' ' + (s.skuName || '')" :value="s.id" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="form.scopeType === 'SUPPLIER'" label="供应商">
          <el-select v-model="form.supplierId" filterable clearable placeholder="选择供应商" style="width: 100%">
            <el-option v-for="s in suppliers" :key="s.id" :label="(s.supplierCode || '') + ' ' + (s.supplierName || '')" :value="s.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="超收容差(%)">
          <el-input v-model="form.overRatio" placeholder="例如 2 表示允许超收 2%" />
        </el-form-item>
        <el-form-item label="短收容差(%)">
          <el-input v-model="form.underRatio" placeholder="例如 1 表示允许短收 1%" />
        </el-form-item>
        <el-form-item label="超容差处理">
          <el-switch v-model="form.block" :active-value="1" :inactive-value="0" active-text="拦截" inactive-text="仅提示" />
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="form.status" style="width: 100%">
            <el-option v-for="o in ruleStatusOptions" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="规则说明">
          <el-input v-model="form.remark" type="textarea" :rows="2" placeholder="规则说明" />
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="formVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="saving" @click="submit">保存</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  DECISIONS, SCOPE_TYPES, DIFF_DIRECTIONS, RULE_STATUSES,
  labelOf, typeOf, optionOf,
  v71Meta, tolerancePage, toleranceCreate, toleranceUpdate, toleranceStatus, toleranceRemove,
  toleranceCheck, toleranceLogPage, inboundOrderChildren
} from './api'

export default {
  name: 'V71ReceiveTolerance',
  data() {
    return {
      DECISIONS,
      SCOPE_TYPES,
      DIFF_DIRECTIONS,
      RULE_STATUSES,
      q: { ruleNo: '', ruleName: '', scopeType: '', status: '', pageNum: 1, pageSize: 20 },
      records: [],
      total: 0,
      loading: false,
      formVisible: false,
      saving: false,
      form: this.blankForm(),
      skus: [],
      suppliers: [],
      orders: [],
      items: [],
      chk: { orderId: '', itemId: '', expectedQty: '', alreadyReceived: '', receivedQty: '' },
      checking: false,
      checkResult: null,
      lq: { logNo: '', decision: '', pageNum: 1, pageSize: 10 },
      logs: [],
      logTotal: 0,
      logLoading: false
    }
  },
  computed: {
    scopeOptions() { return optionOf(SCOPE_TYPES) },
    ruleStatusOptions() { return optionOf(RULE_STATUSES) },
    decisionOptions() { return optionOf(DECISIONS) }
  },
  created() {
    this.init()
  },
  methods: {
    labelOf,
    typeOf,
    blankForm() {
      return { id: '', ruleName: '', scopeType: 'SKU', skuId: '', supplierId: '', overRatio: '0', underRatio: '0', block: 1, status: 'ENABLED', remark: '' }
    },
    fmtRatio(v) {
      return v === null || v === undefined || v === '' ? '0' : String(Number(v))
    },
    isBlock(v) {
      return v === 1 || v === '1' || v === true
    },
    scopeTarget(row) {
      if (row.scopeType === 'SKU') {
        const s = this.skus.find(x => String(x.id) === String(row.skuId))
        return s ? ((s.skuCode || '') + ' ' + (s.skuName || '')) : ('SKU#' + row.skuId)
      }
      const s = this.suppliers.find(x => String(x.id) === String(row.supplierId))
      return s ? ((s.supplierCode || '') + ' ' + (s.supplierName || '')) : ('供应商#' + row.supplierId)
    },
    async init() {
      await this.loadMeta()
      await this.load()
      await this.loadLogs()
    },
    async loadMeta() {
      const data = await v71Meta()
      this.skus = data.skus || []
      this.suppliers = data.suppliers || []
      this.orders = data.inboundOrders || []
    },
    async load() {
      this.loading = true
      try {
        const data = await tolerancePage(this.q)
        this.records = data.records || []
        this.total = data.total || 0
      } finally {
        this.loading = false
      }
    },
    reset() {
      this.q = { ruleNo: '', ruleName: '', scopeType: '', status: '', pageNum: 1, pageSize: 20 }
      this.load()
    },
    openCreate() {
      this.form = this.blankForm()
      this.formVisible = true
    },
    openEdit(row) {
      this.form = {
        id: row.id,
        ruleName: row.ruleName,
        scopeType: row.scopeType,
        skuId: row.skuId || '',
        supplierId: row.supplierId || '',
        overRatio: this.fmtRatio(row.overRatio),
        underRatio: this.fmtRatio(row.underRatio),
        block: this.isBlock(row.block) ? 1 : 0,
        status: row.status,
        remark: row.remark || ''
      }
      this.formVisible = true
    },
    onScopeChange() {
      if (this.form.scopeType === 'SKU') {
        this.form.supplierId = ''
      } else {
        this.form.skuId = ''
      }
    },
    async submit() {
      if (!this.form.ruleName) {
        this.$message.warning('规则名称不能为空')
        return
      }
      this.saving = true
      try {
        if (this.form.id) {
          await toleranceUpdate(this.form)
          this.$message.success('容差规则已更新')
        } else {
          await toleranceCreate(this.form)
          this.$message.success('容差规则已新增（零 DDL）')
        }
        this.formVisible = false
        await this.load()
      } finally {
        this.saving = false
      }
    },
    async toggleStatus(row) {
      const target = row.status === 'ENABLED' ? 'DISABLED' : 'ENABLED'
      await toleranceStatus(row.id, target)
      this.$message.success('规则已' + labelOf(RULE_STATUSES, target))
      await this.load()
    },
    async remove(row) {
      try {
        await this.$confirm('确认删除容差规则 ' + row.ruleNo + ' ？', '提示', { type: 'warning' })
      } catch (e) {
        return
      }
      await toleranceRemove(row.id)
      this.$message.success('已删除')
      await this.load()
    },
    async loadOrderItems(orderId) {
      this.items = []
      this.chk.itemId = ''
      this.chk.expectedQty = ''
      this.chk.alreadyReceived = ''
      this.checkResult = null
      if (!orderId) return
      const data = await inboundOrderChildren(orderId)
      this.items = data.items || []
    },
    onItemChange(itemId) {
      const it = this.items.find(x => String(x.id) === String(itemId))
      // 预期 / 已收一律取后端回显值，禁止手改
      this.chk.expectedQty = it ? it.expectedQty : ''
      this.chk.alreadyReceived = it ? it.receivedQty : ''
    },
    async doCheck() {
      if (!this.chk.itemId) {
        this.$message.warning('请先选择入库单明细')
        return
      }
      if (!this.chk.receivedQty) {
        this.$message.warning('请填写本次实收数量')
        return
      }
      this.checking = true
      try {
        this.checkResult = await toleranceCheck({ itemId: this.chk.itemId, receivedQty: this.chk.receivedQty })
        await this.loadLogs()
      } finally {
        this.checking = false
      }
    },
    async loadLogs() {
      this.logLoading = true
      try {
        const data = await toleranceLogPage(this.lq)
        this.logs = data.records || []
        this.logTotal = data.total || 0
      } finally {
        this.logLoading = false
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
.grid { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; }
.inner { min-height: 240px; }
.sub-head { font-weight: 600; margin-bottom: 10px; font-size: 13px; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.snap { background: #fafafa; border: 1px solid #ebeef5; border-radius: 4px; padding: 10px; font-size: 12px; line-height: 22px; }
.chip { display: inline-block; margin-left: 8px; color: #606266; }
.muted { color: #909399; font-size: 12px; }
</style>
