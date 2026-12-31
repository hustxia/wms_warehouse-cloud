<template>
  <div class="v52-page">
    <div class="v52-head">
      <div>
        <h2>V5.2 质检作业</h2>
        <p>质检单主线：创建 → 抽样录入检验项 → 判定（合格/不合格）→ 让步接收审批 → 关闭；来料可冻结待检批次，出库不合格自动打拦截标记</p>
      </div>
      <div>
        <el-button size="small" icon="el-icon-search" @click="openTrace()">批次追溯</el-button>
        <el-button type="primary" size="small" icon="el-icon-plus" @click="openCreate">新建质检单</el-button>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <el-form :inline="true" size="small" class="filter">
        <el-form-item label="质检单号"><el-input v-model="q.qcNo" placeholder="QC..." clearable style="width: 170px" /></el-form-item>
        <el-form-item label="批次号"><el-input v-model="q.batchNo" placeholder="批次" clearable style="width: 140px" /></el-form-item>
        <el-form-item label="状态">
          <el-select v-model="q.status" clearable placeholder="全部状态" style="width: 120px">
            <el-option v-for="(v, k) in qcStatus" :key="k" :label="v.label" :value="k" />
          </el-select>
        </el-form-item>
        <el-form-item label="判定">
          <el-select v-model="q.judgement" clearable placeholder="全部判定" style="width: 120px">
            <el-option v-for="(v, k) in judgementDict" :key="k" :label="v.label" :value="k" />
          </el-select>
        </el-form-item>
        <el-form-item label="来源">
          <el-select v-model="q.sourceType" clearable placeholder="全部来源" style="width: 130px">
            <el-option v-for="t in sourceTypes" :key="t.value" :label="t.label" :value="t.value" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="load(1)">查询</el-button>
          <el-button @click="resetQuery">重置</el-button>
        </el-form-item>
      </el-form>

      <el-table :data="rows" size="mini" border v-loading="loading">
        <el-table-column prop="qcNo" label="质检单号" min-width="180" />
        <el-table-column label="来源" width="150">
          <template slot-scope="{ row }">
            <div>{{ sourceLabel(row.sourceType) }}</div>
            <div class="muted">{{ row.sourceNo || '—' }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="ownerName" label="货主" width="110" show-overflow-tooltip />
        <el-table-column label="SKU / 批次" min-width="150">
          <template slot-scope="{ row }">
            <div>{{ row.skuCode || row.skuId }} {{ row.skuName || '' }}</div>
            <div class="muted">{{ row.batchNo || '—' }}</div>
          </template>
        </el-table-column>
        <el-table-column label="送检 / 抽样" width="110" align="right">
          <template slot-scope="{ row }">{{ row.qty }} / {{ row.sampleQty }}</template>
        </el-table-column>
        <el-table-column label="状态" width="88">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(qcStatus, row.status)">{{ labelOf(qcStatus, row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="判定" width="96">
          <template slot-scope="{ row }">
            <el-tag v-if="row.judgement" size="mini" :type="typeOf(judgementDict, row.judgement)">{{ labelOf(judgementDict, row.judgement) }}</el-tag>
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
        <el-table-column label="冻结" width="150">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(lockStates, row.lockState)">{{ labelOf(lockStates, row.lockState) }}</el-tag>
            <span v-if="row.lockState === 'LOCKED'" class="muted"> {{ row.lockedQty }}</span>
            <el-tag v-if="Number(row.outboundBlock) === 1" size="mini" type="danger" style="margin-left: 4px">出库拦截</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="250">
          <template slot-scope="{ row }">
            <el-button v-if="row.status === 'CREATED'" size="mini" type="text" @click="openSample(row)">抽样录入</el-button>
            <el-button v-if="row.status === 'SAMPLING'" size="mini" type="text" @click="openJudge(row)">判定</el-button>
            <el-button v-if="row.status === 'JUDGED' && row.judgement === 'FAIL' && Number(row.pendingConcession) === 0" size="mini" type="text" @click="openConcession(row)">申请让步</el-button>
            <el-button v-if="Number(row.pendingConcession) > 0" size="mini" type="text" @click="openApprove(row)">审批让步</el-button>
            <el-button v-if="row.status === 'JUDGED'" size="mini" type="text" @click="openClose(row)">关闭</el-button>
            <el-button v-if="Number(row.outboundBlock) === 1" size="mini" type="text" @click="doRelease(row)">解除拦截</el-button>
            <el-button size="mini" type="text" @click="openReport(row)">报告</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager">
        <el-pagination small layout="total, prev, pager, next" :total="total" :page-size="q.pageSize"
          :current-page="q.pageNum" @current-change="load" />
      </div>
    </el-card>

    <!-- 新建质检单 -->
    <el-dialog title="新建质检单" :visible.sync="createVisible" width="720px" append-to-body>
      <el-form :model="form" label-width="96px" size="small">
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="货主" required>
              <el-select v-model="form.ownerId" filterable placeholder="选择货主" style="width: 100%">
                <el-option v-for="o in meta.owners" :key="o.id" :label="o.ownerName || o.ownerCode" :value="String(o.id)" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="仓库" required>
              <el-select v-model="form.warehouseId" filterable placeholder="选择仓库" style="width: 100%">
                <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName || w.warehouseCode" :value="String(w.id)" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="SKU" required>
              <el-select v-model="form.skuId" filterable placeholder="选择商品" style="width: 100%">
                <el-option v-for="s in meta.skus" :key="s.id" :label="(s.skuCode || '') + ' ' + (s.skuName || '')" :value="String(s.id)" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="批次号"><el-input v-model="form.batchNo" placeholder="来料/出库批次" /></el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="送检数量" required>
              <el-input-number v-model="form.qty" :min="0.001" :precision="3" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="质检来源">
              <el-select v-model="form.sourceType" style="width: 100%">
                <el-option v-for="t in sourceTypes" :key="t.value" :label="t.label" :value="t.value" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="来源单号"><el-input v-model="form.sourceNo" placeholder="入库单/出库单号，可留空" /></el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="供应商">
              <el-select v-model="form.supplierId" filterable clearable placeholder="来料质检可选" style="width: 100%">
                <el-option v-for="s in meta.suppliers" :key="s.id" :label="(s.supplierName || '') + (Number(s.status) === 1 ? '' : '（停用）')"
                  :value="String(s.id)" :disabled="Number(s.status) !== 1" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="冻结待检">
              <el-switch v-model="form.freeze" active-text="冻结该批次可用库存（QC_HOLD）" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="备注"><el-input v-model="form.remark" placeholder="可留空" /></el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="createVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitCreate">创建</el-button>
      </div>
    </el-dialog>

    <!-- 抽样录入 -->
    <el-dialog title="抽样录入（检验项）" :visible.sync="sampleVisible" width="760px" append-to-body>
      <div class="tip">质检单 {{ active.qcNo }} ｜ 送检 {{ active.qty }} ｜ 应抽样本量 {{ active.sampleQty }} ｜ 必检项不可取消勾选</div>
      <el-table :data="sampleItems" size="mini" border max-height="320">
        <el-table-column width="60" align="center">
          <template slot-scope="{ row }">
            <el-checkbox v-model="row.checked" :disabled="row.required === 1 || Number(row.required) === 1" />
          </template>
        </el-table-column>
        <el-table-column label="检验项" min-width="160">
          <template slot-scope="{ row }">
            <div>{{ row.itemName }}</div>
            <div class="muted">{{ row.itemCode }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="standard" label="判定标准" min-width="200" />
        <el-table-column label="不合格数" width="150">
          <template slot-scope="{ row }">
            <el-input-number v-model="row.defectQty" :min="0" :precision="0" size="mini" style="width: 110px" />
          </template>
        </el-table-column>
        <el-table-column label="结论" width="96">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="row.defectQty > 0 ? 'danger' : 'success'">{{ row.defectQty > 0 ? '不合格' : '合格' }}</el-tag>
          </template>
        </el-table-column>
      </el-table>
      <el-form label-width="80px" size="small" style="margin-top: 10px">
        <el-form-item label="检验员"><el-input v-model="sampleForm.inspector" placeholder="检验员姓名" style="width: 200px" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="sampleVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitSample">提交抽样结果</el-button>
      </div>
    </el-dialog>

    <!-- 判定 -->
    <el-dialog title="质检判定" :visible.sync="judgeVisible" width="480px" append-to-body>
      <div class="tip">质检单 {{ active.qcNo }} ｜ 不合格项 {{ activeUnqualified }} 项（有不合格项只能判 FAIL，全部合格只能判 PASS）</div>
      <el-form label-width="80px" size="small">
        <el-form-item label="判定" required>
          <el-radio-group v-model="judgeForm.judgement">
            <el-radio label="PASS">合格 PASS</el-radio>
            <el-radio label="FAIL">不合格 FAIL</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="检验说明"><el-input v-model="judgeForm.note" type="textarea" :rows="2" placeholder="判定说明" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="judgeVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitJudge">提交判定</el-button>
      </div>
    </el-dialog>

    <!-- 申请让步 -->
    <el-dialog title="申请让步接收" :visible.sync="concessionVisible" width="500px" append-to-body>
      <div class="tip">质检单 {{ active.qcNo }} 判定为不合格（FAIL），让步接收需提交审批（仓储主管），审批通过前判定不会改变</div>
      <el-form label-width="96px" size="small">
        <el-form-item label="让步理由" required>
          <el-input v-model="concessionForm.reason" type="textarea" :rows="3" placeholder="说明为何可以让步接收" />
        </el-form-item>
        <el-form-item label="客户同意人"><el-input v-model="concessionForm.customerAgreeBy" placeholder="客户/需求方确认人" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="concessionVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitConcession">提交让步申请</el-button>
      </div>
    </el-dialog>

    <!-- 审批让步 -->
    <el-dialog title="让步接收审批" :visible.sync="approveVisible" width="520px" append-to-body>
      <div class="tip">质检单 {{ active.qcNo }} ｜ 让步单 {{ concessionDetail.concessionNo || '' }} ｜ 申请人 {{ concessionDetail.applyBy || '—' }} ｜ 理由：{{ concessionDetail.reason || '—' }}</div>
      <el-form label-width="80px" size="small">
        <el-form-item label="审批" required>
          <el-radio-group v-model="approveForm.approved">
            <el-radio :label="true">通过（判定改 CONCESSION 并解冻）</el-radio>
            <el-radio :label="false">拒绝（维持 FAIL 与冻结）</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="审批意见"><el-input v-model="approveForm.comment" type="textarea" :rows="2" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="approveVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitApprove">提交审批</el-button>
      </div>
    </el-dialog>

    <!-- 报告 -->
    <el-dialog title="质检报告" :visible.sync="reportVisible" width="820px" append-to-body>
      <div id="v52-report-body">
        <h3 style="margin: 0 0 8px">质检报告 {{ reportHeader.qcNo || '' }}</h3>
        <el-descriptions :column="2" size="small" border>
          <el-descriptions-item label="货主">{{ reportHeader.ownerName || reportHeader.ownerId }}</el-descriptions-item>
          <el-descriptions-item label="仓库">{{ reportHeader.warehouseName || reportHeader.warehouseId }}</el-descriptions-item>
          <el-descriptions-item label="SKU">{{ reportHeader.skuName }}（{{ reportHeader.skuCode }}）</el-descriptions-item>
          <el-descriptions-item label="批次">{{ reportHeader.batchNo || '—' }}</el-descriptions-item>
          <el-descriptions-item label="送检 / 抽样">{{ reportHeader.qty }} / {{ reportHeader.sampleQty }}</el-descriptions-item>
          <el-descriptions-item label="来源">{{ reportHeader.sourceType }} · {{ reportHeader.sourceNo || '—' }}</el-descriptions-item>
          <el-descriptions-item label="供应商">{{ reportHeader.supplierName || '—' }}</el-descriptions-item>
          <el-descriptions-item label="抽样规则">{{ reportHeader.ruleCode || '—' }}</el-descriptions-item>
          <el-descriptions-item label="状态 / 判定">{{ reportHeader.status }} / {{ reportHeader.judgement || '—' }}</el-descriptions-item>
          <el-descriptions-item label="检验员 / 判定人">{{ reportHeader.inspector || '—' }} / {{ reportHeader.judgedBy || '—' }}</el-descriptions-item>
          <el-descriptions-item label="检验说明" :span="2">{{ reportHeader.inspectionNote || '—' }}</el-descriptions-item>
        </el-descriptions>
        <div class="sub-title">检验项结果</div>
        <el-table :data="reportItems" size="mini" border>
          <el-table-column prop="itemCode" label="项目编码" width="120" />
          <el-table-column prop="itemName" label="项目" min-width="120" />
          <el-table-column prop="standard" label="判定标准" min-width="180" />
          <el-table-column prop="defectQty" label="不合格数" width="90" align="right" />
          <el-table-column label="结论" width="90">
            <template slot-scope="{ row }">
              <el-tag size="mini" :type="row.result === 'UNQUALIFIED' ? 'danger' : 'success'">{{ row.result === 'UNQUALIFIED' ? '不合格' : '合格' }}</el-tag>
            </template>
          </el-table-column>
        </el-table>
        <div class="sub-title">让步接收记录</div>
        <div v-if="reportConcession" class="muted">
          让步单 {{ reportConcession.concessionNo }} ｜ 理由 {{ reportConcession.reason }} ｜ 状态 {{ labelOf(concessionStatus, reportConcession.approveStatus) }}
          ｜ 申请人 {{ reportConcession.applyBy }} ｜ 审批人 {{ reportConcession.approveBy || '—' }}
        </div>
        <div v-else class="muted">无让步接收记录</div>
        <div class="sub-title">批次追溯链</div>
        <el-timeline>
          <el-timeline-item v-for="(t, i) in reportTrace" :key="i" :timestamp="t.step" placement="top">
            {{ t.value }} · <span class="muted">{{ t.detail }}</span>
          </el-timeline-item>
        </el-timeline>
      </div>
      <div slot="footer">
        <el-button size="small" @click="reportVisible = false">关闭</el-button>
        <el-button size="small" type="primary" icon="el-icon-printer" @click="printReport">打印</el-button>
      </div>
    </el-dialog>

    <!-- 批次追溯 -->
    <el-dialog title="批次 / 单号追溯" :visible.sync="traceVisible" width="720px" append-to-body>
      <el-form :inline="true" size="small">
        <el-form-item label="批次号"><el-input v-model="traceQuery.batchNo" placeholder="批次" clearable /></el-form-item>
        <el-form-item label="质检单号"><el-input v-model="traceQuery.qcNo" placeholder="QC..." clearable /></el-form-item>
        <el-form-item><el-button type="primary" @click="doTrace">追溯</el-button></el-form-item>
      </el-form>
      <el-table :data="traceOrders" size="mini" border max-height="220">
        <el-table-column prop="qcNo" label="质检单" min-width="170" />
        <el-table-column prop="batchNo" label="批次" min-width="120" />
        <el-table-column prop="status" label="状态" width="90" />
        <el-table-column prop="judgement" label="判定" width="90" />
        <el-table-column prop="lockState" label="冻结" width="90" />
        <el-table-column prop="sourceNo" label="来源单" min-width="130" />
      </el-table>
      <div class="sub-title">库存流水（{{ traceTxns.length }} 条）</div>
      <el-table :data="traceTxns" size="mini" border max-height="220">
        <el-table-column prop="txnType" label="类型" width="130" />
        <el-table-column prop="refOrderNo" label="单据号" min-width="150" />
        <el-table-column prop="qtyChange" label="变动" width="80" align="right" />
        <el-table-column prop="qtyAfter" label="结存" width="90" align="right" />
        <el-table-column prop="createTime" label="时间" width="150" />
      </el-table>
    </el-dialog>
  </div>
</template>

<script>
import {
  v52Meta, qcCreate, qcSample, qcJudge, qcClose, qcOutboundRelease,
  qcConcessionApply, qcConcessionApprove, qcPage, qcDetail, qcReport, qcTrace,
  QC_STATUS, QC_JUDGEMENT, QC_SOURCE_TYPES, QC_LOCK_STATES, CONCESSION_STATUS,
  labelOf, typeOf
} from '@/api/wms_v52'

export default {
  name: 'V52Qc',
  data () {
    return {
      qcStatus: QC_STATUS,
      judgementDict: QC_JUDGEMENT,
      sourceTypes: QC_SOURCE_TYPES,
      lockStates: QC_LOCK_STATES,
      concessionStatus: CONCESSION_STATUS,
      q: { pageNum: 1, pageSize: 20, qcNo: '', batchNo: '', status: '', judgement: '', sourceType: '' },
      meta: { owners: [], warehouses: [], skus: [], suppliers: [], items: [], rules: [] },
      rows: [], total: 0, loading: false, submitting: false,
      active: {}, activeUnqualified: 0,
      createVisible: false, sampleVisible: false, judgeVisible: false, concessionVisible: false,
      approveVisible: false, reportVisible: false, traceVisible: false,
      form: this.emptyForm(),
      sampleItems: [], sampleForm: { inspector: '' },
      judgeForm: { judgement: 'PASS', note: '' },
      concessionForm: { reason: '', customerAgreeBy: '' },
      concessionDetail: {},
      approveForm: { approved: true, comment: '' },
      reportHeader: {}, reportItems: [], reportConcession: null, reportTrace: [],
      traceQuery: { batchNo: '', qcNo: '' }, traceOrders: [], traceTxns: []
    }
  },
  mounted () { this.loadMeta(); this.load(1) },
  methods: {
    labelOf, typeOf,
    sourceLabel (v) {
      const hit = QC_SOURCE_TYPES.find(t => t.value === v)
      return hit ? hit.label : (v || '—')
    },
    emptyForm () {
      return { ownerId: '', warehouseId: '', skuId: '', batchNo: '', qty: 1, sourceType: 'INCOMING', sourceNo: '', supplierId: '', freeze: false, remark: '' }
    },
    async loadMeta () {
      const r = await v52Meta()
      const m = r.data || r
      this.meta = {
        owners: m.owners || [], warehouses: m.warehouses || [], skus: m.skus || [],
        suppliers: m.suppliers || [], items: m.items || [], rules: m.rules || []
      }
      if (this.meta.owners.length === 1 && !this.form.ownerId) this.form.ownerId = String(this.meta.owners[0].id)
    },
    async load (page) {
      if (typeof page === 'number') this.q.pageNum = page
      this.loading = true
      try {
        const payload = { ...this.q }
        Object.keys(payload).forEach(k => { if (payload[k] === '' || payload[k] == null) delete payload[k] })
        const r = await qcPage(payload)
        const res = r.data || r
        this.rows = res.records || []
        this.total = res.total || 0
      } finally { this.loading = false }
    },
    resetQuery () {
      this.q = { pageNum: 1, pageSize: 20, qcNo: '', batchNo: '', status: '', judgement: '', sourceType: '' }
      this.load(1)
    },
    openCreate () {
      this.form = this.emptyForm()
      if (this.meta.owners.length === 1) this.form.ownerId = String(this.meta.owners[0].id)
      this.createVisible = true
    },
    async submitCreate () {
      const payload = { ...this.form, qty: Number(this.form.qty) }
      Object.keys(payload).forEach(k => { if (payload[k] === '' || payload[k] == null) delete payload[k] })
      this.submitting = true
      try {
        await qcCreate(payload)
        this.$message.success('质检单已创建')
        this.createVisible = false
        this.load(1)
      } finally { this.submitting = false }
    },
    itemsForOrder (row) {
      const sku = this.meta.skus.find(s => String(s.id) === String(row.skuId))
      const cat = sku ? Number(sku.categoryId || 0) : 0
      return (this.meta.items || []).filter(it => Number(it.enabled) === 1 &&
        (Number(it.applyCategoryId) === 0 || Number(it.applyCategoryId) === cat))
    },
    async openSample (row) {
      this.active = row
      this.sampleForm = { inspector: '' }
      this.sampleItems = this.itemsForOrder(row).map(it => ({
        itemCode: it.itemCode, itemName: it.itemName, standard: it.standard,
        required: Number(it.required), checked: Number(it.required) === 1, defectQty: 0
      }))
      this.sampleVisible = true
    },
    async submitSample () {
      const items = this.sampleItems.filter(it => it.checked).map(it => ({
        itemCode: it.itemCode,
        defectQty: it.defectQty,
        result: it.defectQty > 0 ? 'UNQUALIFIED' : 'QUALIFIED'
      }))
      this.submitting = true
      try {
        await qcSample({ qcNo: this.active.qcNo, inspector: this.sampleForm.inspector, items })
        this.$message.success('抽样结果已提交')
        this.sampleVisible = false
        this.load()
      } finally { this.submitting = false }
    },
    async openJudge (row) {
      this.active = row
      const r = await qcDetail(row.id)
      const d = r.data || r
      this.activeUnqualified = (d.items || []).filter(i => i.result === 'UNQUALIFIED').length
      this.judgeForm = { judgement: this.activeUnqualified > 0 ? 'FAIL' : 'PASS', note: '' }
      this.judgeVisible = true
    },
    async submitJudge () {
      this.submitting = true
      try {
        await qcJudge({ qcNo: this.active.qcNo, judgement: this.judgeForm.judgement, note: this.judgeForm.note })
        this.$message.success('判定已提交')
        this.judgeVisible = false
        this.load()
      } finally { this.submitting = false }
    },
    openConcession (row) {
      this.active = row
      this.concessionForm = { reason: '', customerAgreeBy: '' }
      this.concessionVisible = true
    },
    async submitConcession () {
      if (!String(this.concessionForm.reason || '').trim()) {
        this.$message.warning('请填写让步理由')
        return
      }
      this.submitting = true
      try {
        await qcConcessionApply({ qcNo: this.active.qcNo, ...this.concessionForm })
        this.$message.success('让步申请已提交，等待审批')
        this.concessionVisible = false
        this.load()
      } finally { this.submitting = false }
    },
    async openApprove (row) {
      this.active = row
      const r = await qcDetail(row.id)
      const d = r.data || r
      this.concessionDetail = d.concession || {}
      this.approveForm = { approved: true, comment: '' }
      this.approveVisible = true
    },
    async submitApprove () {
      this.submitting = true
      try {
        const r = await qcConcessionApprove({
          concessionId: String(this.concessionDetail.id),
          approved: this.approveForm.approved,
          comment: this.approveForm.comment
        })
        const res = r.data || r
        this.$message.success(res.approveStatus === '2' ? '让步已通过，判定改为 CONCESSION' : '让步已拒绝，维持 FAIL')
        this.approveVisible = false
        this.load()
      } finally { this.submitting = false }
    },
    async openClose (row) {
      try {
        await this.$confirm(`确认关闭质检单 ${row.qcNo}？`, '关闭质检单', { type: 'warning' })
      } catch (e) { return }
      await qcClose({ qcNo: row.qcNo, closeReason: '质检流程完成' })
      this.$message.success('质检单已关闭')
      this.load()
    },
    async doRelease (row) {
      try {
        await this.$confirm(`确认解除 ${row.qcNo} 的出库拦截标记？`, '解除出库拦截', { type: 'warning' })
      } catch (e) { return }
      await qcOutboundRelease({ qcNo: row.qcNo, remark: '人工确认回退/放行' })
      this.$message.success('出库拦截已解除')
      this.load()
    },
    async openReport (row) {
      this.active = row
      const r = await qcReport(row.qcNo)
      const d = r.data || r
      this.reportHeader = d.header || {}
      this.reportItems = d.items || []
      this.reportConcession = d.concession || null
      this.reportTrace = d.trace || []
      this.reportVisible = true
    },
    printReport () {
      const html = document.getElementById('v52-report-body')
      if (!html) return
      const win = window.open('', '_blank', 'width=900,height=700')
      if (!win) { this.$message.warning('浏览器拦截了打印窗口'); return }
      win.document.write('<html><head><title>质检报告</title><style>body{font-family:sans-serif;padding:16px;font-size:12px}table{border-collapse:collapse;width:100%;margin:8px 0}td,th{border:1px solid #ccc;padding:4px 6px;text-align:left}</style></head><body>')
      win.document.write(html.innerHTML)
      win.document.write('</body></html>')
      win.document.close()
      win.focus()
      win.print()
    },
    openTrace () {
      this.traceQuery = { batchNo: this.q.batchNo || '', qcNo: this.q.qcNo || '' }
      this.traceVisible = true
    },
    async doTrace () {
      const params = {}
      if (this.traceQuery.batchNo) params.batchNo = this.traceQuery.batchNo
      if (this.traceQuery.qcNo) params.qcNo = this.traceQuery.qcNo
      const r = await qcTrace(params)
      const d = r.data || r
      this.traceOrders = d.orders || []
      this.traceTxns = d.txns || []
    }
  }
}
</script>

<style scoped>
.v52-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v52-head { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 14px; }
.v52-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v52-head p { margin: 0; font-size: 12px; color: #64748b; }
.box { border-radius: 8px; }
.filter { margin-bottom: 10px; }
.muted { color: #94a3b8; font-size: 11px; }
.pager { display: flex; justify-content: flex-end; margin-top: 12px; }
.tip { background: #f1f5f9; border-radius: 6px; padding: 8px 10px; font-size: 12px; color: #475569; margin-bottom: 12px; }
.sub-title { font-size: 13px; font-weight: 600; color: #334155; margin: 12px 0 6px; }
</style>
