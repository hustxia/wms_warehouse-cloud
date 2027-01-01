<template>
  <div class="v32-page">
    <div class="v32-head">
      <div>
        <h2>V4.0 货主账单与全链路追溯</h2>
        <p>账单基数取自流水与在库快照；批次正反向追溯与 SN 一物一码不断链（F-04/F-05）</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <div class="sub-head">
        <span>按货主 × 账期生成账单</span>
        <biz-a4-print title="货主账单" :rows="bills" :columns="billPrintColumns"
          :meta="() => ['共 ' + bills.length + ' 份账单']"
          :summary="() => ['账单金额合计：¥' + bills.reduce((s, b) => s + (Number(b.totalAmount) || 0), 0).toFixed(2)]" />
      </div>
      <el-form :inline="true" size="small">
        <el-form-item label="货主">
          <el-select v-model="billForm.ownerId" style="width: 220px" filterable>
            <el-option v-for="o in ownerOptions" :key="o.id" :label="o.label" :value="String(o.id)" />
          </el-select>
        </el-form-item>
        <el-form-item label="账期起"><el-date-picker v-model="billForm.periodStart" type="date" value-format="yyyy-MM-dd" style="width: 150px" /></el-form-item>
        <el-form-item label="账期止"><el-date-picker v-model="billForm.periodEnd" type="date" value-format="yyyy-MM-dd" style="width: 150px" /></el-form-item>
        <el-form-item><el-button type="primary" @click="doGenerate">生成账单</el-button></el-form-item>
      </el-form>
      <el-table :data="bills" size="mini" border v-loading="loading">
        <el-table-column prop="billNo" label="账单号" min-width="190" />
        <el-table-column label="货主" width="180" show-overflow-tooltip :formatter="fmtOwner" />
        <el-table-column prop="periodStart" label="账期起" width="110" />
        <el-table-column prop="periodEnd" label="账期止" width="110" />
        <el-table-column prop="totalAmount" label="金额" width="110" />
        <el-table-column prop="statusLabel" label="状态" width="100" />
        <el-table-column label="操作" width="220">
          <template slot-scope="{ row }">
            <el-button size="mini" @click="doConfirm(row.id)" :disabled="row.status !== 'DRAFT'">确认</el-button>
            <el-button size="mini" type="warning" @click="doVoid(row.id)" :disabled="row.status !== 'DRAFT'">冲红</el-button>
            <el-button size="mini" icon="el-icon-download" @click="download(billingExportUrl(row.id))">导出</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card shadow="never" class="box" style="margin-top: 12px">
      <div class="sub-head"><span>批次正反向追溯与召回清单</span></div>
      <el-form :inline="true" size="small">
        <el-form-item label="货主ID"><el-input v-model="trace.ownerId" style="width: 120px" /></el-form-item>
        <el-form-item label="批次号"><el-input v-model="trace.batchNo" style="width: 180px" /></el-form-item>
        <el-form-item><el-button type="primary" @click="doForward">正向追溯</el-button></el-form-item>
        <el-form-item><el-button @click="doBackward">反向追溯</el-button></el-form-item>
        <el-form-item><el-button icon="el-icon-download" @click="download(recallExportUrl(trace.ownerId, trace.batchNo))">召回清单</el-button></el-form-item>
      </el-form>
      <el-table :data="traceNodes" size="mini" border>
        <el-table-column prop="txnNo" label="流水号" min-width="150" />
        <el-table-column prop="txnType" label="类型" width="110" />
        <el-table-column prop="docType" label="单据" width="100" />
        <el-table-column prop="docNo" label="单据号" min-width="150" />
        <el-table-column prop="docStatus" label="状态/来源" width="120" />
        <el-table-column prop="qtyChange" label="变动" width="90" />
        <el-table-column prop="supplierId" label="供应商" width="90" />
        <el-table-column prop="customerId" label="客户" width="90" />
        <el-table-column prop="trackingNo" label="运单" width="120" />
      </el-table>
    </el-card>

    <el-card shadow="never" class="box" style="margin-top: 12px">
      <div class="sub-head">
        <span>SN 一物一码登记</span>
        <biz-a4-print title="SN 一物一码清单" :rows="snRows" :columns="snPrintColumns"
          :meta="() => ['共 ' + snRows.length + ' 条序列号']" />
      </div>
      <el-form :inline="true" size="small">
        <el-form-item label="SN"><el-input v-model="snForm.snCode" placeholder="留空自动生成" style="width: 180px" /></el-form-item>
        <el-form-item label="货主">
          <el-select v-model="snForm.ownerId" style="width: 200px" filterable>
            <el-option v-for="o in ownerOptions" :key="o.id" :label="o.label" :value="String(o.id)" />
          </el-select>
        </el-form-item>
        <el-form-item label="SKU"><ref-select v-model="snForm.skuId" kind="skus" /></el-form-item>
        <el-form-item label="仓库"><ref-select v-model="snForm.warehouseId" kind="warehouses" /></el-form-item>
        <el-form-item label="批次"><el-input v-model="snForm.batchNo" style="width: 120px" /></el-form-item>
        <el-form-item><el-button type="primary" @click="doSnRegister">登记 SN</el-button></el-form-item>
      </el-form>
      <el-table :data="snRows" size="mini" border>
        <el-table-column prop="snCode" label="序列号" min-width="180" />
        <el-table-column label="货主" width="180" show-overflow-tooltip :formatter="fmtOwner" />
        <el-table-column label="SKU" width="160" show-overflow-tooltip :formatter="fmtSku" />
        <el-table-column prop="batchNo" label="批次" width="140" />
        <el-table-column prop="statusLabel" label="状态" width="110" />
        <el-table-column prop="docNo" label="单据" width="140" />
      </el-table>
    </el-card>
  </div>
</template>

<script>
import { billingGenerate, billingPage, billingConfirm, billingVoid, billingExportUrl,
  traceForward, traceBackward, recallExportUrl, snRegister, snPage } from '@/api/wms_v40'
import { fetchRefOptions } from '@/api/wms_ref_options'
import BizA4Print from '@/components/biz/BizA4Print.vue'

const today = () => {
  const d = new Date()
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}

export default {
  name: 'V40BillingTrace',
  components: { BizA4Print },
  data () {
    return {
      billPrintColumns: [
        { label: '账单号', prop: 'billNo' },
        { label: '货主', formatter: r => this.fmtOwner(r) },
        { label: '账期起', prop: 'periodStart' },
        { label: '账期止', prop: 'periodEnd' },
        { label: '金额(¥)', prop: 'totalAmount', align: 'right' },
        { label: '状态', prop: 'statusLabel', align: 'center' }
      ],
      snPrintColumns: [
        { label: '序列号', prop: 'snCode' },
        { label: '货主', formatter: r => this.fmtOwner(r) },
        { label: 'SKU', formatter: r => this.fmtSku(r) },
        { label: '批次', prop: 'batchNo' },
        { label: '状态', prop: 'statusLabel' },
        { label: '单据', prop: 'docNo' }
      ],
      loading: false, ownerOptions: [],
      billForm: { ownerId: '2001', periodStart: today().slice(0, 8) + '01', periodEnd: today() },
      bills: [],
      trace: { ownerId: '2001', batchNo: '' },
      traceNodes: [],
      snForm: { snCode: '', ownerId: '2001', skuId: '1002', warehouseId: '1001', batchNo: 'V4-SN-DEMO' },
      snRows: [],
      billingExportUrl, recallExportUrl
    }
  },
  mounted () { this.loadOwnerOptions(); this.load() },
  methods: {
    fmtOwner (r) { return r.ownerName || r.ownerId || '-' },
    fmtSku (r) { return r.skuName || r.skuId || '-' },
    async loadOwnerOptions () {
      try {
        const o = await fetchRefOptions()
        // 默认展示 V4.0 三个演示货主，并兼容其他主数据货主
        this.ownerOptions = o.owners || []
      } catch (e) {
        this.ownerOptions = []
      }
    },
    async load () {
      const [br, sr] = await Promise.all([billingPage({}), snPage({})])
      this.bills = (br.data || br).records || []
      this.snRows = (sr.data || sr).records || []
    },
    download (url) { window.open(url, '_blank') },
    async doGenerate () {
      if (!this.billForm.periodStart || !this.billForm.periodEnd) {
        this.$message.warning('请选择账期起止日期')
        return
      }
      await billingGenerate(this.billForm)
      this.$message.success('账单已生成')
      this.load()
    },
    async doConfirm (id) { await billingConfirm(id); this.load() },
    async doVoid (id) { await billingVoid(id); this.load() },
    async doForward () { const r = await traceForward(this.trace); this.traceNodes = (r.data || r).nodes || [] },
    async doBackward () { const r = await traceBackward(this.trace); this.traceNodes = (r.data || r).materialBatches || [] },
    async doSnRegister () {
      const form = { ...this.snForm }
      if (!form.snCode || !String(form.snCode).trim()) {
        form.snCode = 'SN-' + Date.now()
      }
      await snRegister(form)
      this.snForm.snCode = ''
      this.$message.success('SN 已登记：' + form.snCode)
      this.load()
    }
  }
}
</script>

<style scoped>
.sub-head { font-weight: 600; margin-bottom: 8px; }
</style>
