<template>
  <div class="v32-page">
    <div class="v32-head">
      <div>
        <h2>V4.0 货主账单与全链路追溯</h2>
        <p>账单基数取自流水与在库快照；批次正反向追溯与 SN 一物一码不断链（F-04/F-05）</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <div class="sub-head"><span>按货主 × 账期生成账单</span></div>
      <el-form :inline="true" size="small">
        <el-form-item label="货主ID">
          <el-select v-model="billForm.ownerId" style="width: 160px">
            <el-option label="2001 货主A" value="2001" />
            <el-option label="2002 货主B" value="2002" />
            <el-option label="2003 货主C" value="2003" />
          </el-select>
        </el-form-item>
        <el-form-item label="账期起"><el-date-picker v-model="billForm.periodStart" type="date" value-format="yyyy-MM-dd" style="width: 150px" /></el-form-item>
        <el-form-item label="账期止"><el-date-picker v-model="billForm.periodEnd" type="date" value-format="yyyy-MM-dd" style="width: 150px" /></el-form-item>
        <el-form-item><el-button type="primary" @click="doGenerate">生成账单</el-button></el-form-item>
      </el-form>
      <el-table :data="bills" size="mini" border v-loading="loading">
        <el-table-column prop="billNo" label="账单号" min-width="190" />
        <el-table-column prop="ownerId" label="货主" width="90" />
        <el-table-column prop="periodStart" label="账期起" width="110" />
        <el-table-column prop="periodEnd" label="账期止" width="110" />
        <el-table-column prop="totalAmount" label="金额" width="110" />
        <el-table-column prop="status" label="状态" width="100" />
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
      <div class="sub-head"><span>SN 一物一码登记</span></div>
      <el-form :inline="true" size="small">
        <el-form-item label="SN"><el-input v-model="snForm.snCode" style="width: 180px" /></el-form-item>
        <el-form-item label="货主"><el-input v-model="snForm.ownerId" style="width: 100px" /></el-form-item>
        <el-form-item label="SKU"><el-input v-model="snForm.skuId" style="width: 100px" /></el-form-item>
        <el-form-item label="仓库"><el-input v-model="snForm.warehouseId" style="width: 100px" /></el-form-item>
        <el-form-item label="批次"><el-input v-model="snForm.batchNo" style="width: 120px" /></el-form-item>
        <el-form-item><el-button type="primary" @click="doSnRegister">登记 SN</el-button></el-form-item>
      </el-form>
      <el-table :data="snRows" size="mini" border>
        <el-table-column prop="snCode" label="序列号" min-width="180" />
        <el-table-column prop="ownerId" label="货主" width="90" />
        <el-table-column prop="skuId" label="SKU" width="90" />
        <el-table-column prop="batchNo" label="批次" width="140" />
        <el-table-column prop="status" label="状态" width="110" />
        <el-table-column prop="docNo" label="单据" width="140" />
      </el-table>
    </el-card>
  </div>
</template>

<script>
import { billingGenerate, billingPage, billingConfirm, billingVoid, billingExportUrl,
  traceForward, traceBackward, recallExportUrl, snRegister, snPage } from '@/api/wms_v40'
export default {
  name: 'V40BillingTrace',
  data () {
    return {
      loading: false,
      billForm: { ownerId: '2001', periodStart: '', periodEnd: '' },
      bills: [],
      trace: { ownerId: '2001', batchNo: '' },
      traceNodes: [],
      snForm: { snCode: '', ownerId: '2001', skuId: '', warehouseId: '1001', batchNo: '' },
      snRows: [],
      billingExportUrl, recallExportUrl
    }
  },
  mounted () { this.load() },
  methods: {
    async load () {
      const [br, sr] = await Promise.all([billingPage({}), snPage({})])
      this.bills = (br.data || br).records || []
      this.snRows = (sr.data || sr).records || []
    },
    download (url) { window.open(url, '_blank') },
    async doGenerate () { await billingGenerate(this.billForm); this.$message.success('账单已生成'); this.load() },
    async doConfirm (id) { await billingConfirm(id); this.load() },
    async doVoid (id) { await billingVoid(id); this.load() },
    async doForward () { const r = await traceForward(this.trace); this.traceNodes = (r.data || r).nodes || [] },
    async doBackward () { const r = await traceBackward(this.trace); this.traceNodes = (r.data || r).materialBatches || [] },
    async doSnRegister () { await snRegister(this.snForm); this.$message.success('SN 已登记'); this.load() }
  }
}
</script>

<style scoped>
.sub-head { font-weight: 600; margin-bottom: 8px; }
</style>
