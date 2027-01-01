<template>
  <div class="v55-page">
    <div class="v55-head">
      <div>
        <h2>V5.5 退货出库</h2>
        <p>退供应商 / 退回客户两类单据 · 与 V5.1 换货出库并列 · 审批后经 InventoryCoreService 扣减并写流水</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <div class="bar">
        <el-select v-model="q.returnType" size="small" clearable placeholder="退货类型" style="width: 140px">
          <el-option v-for="o in returnTypeOpts" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select v-model="q.status" size="small" clearable placeholder="状态" style="width: 125px">
          <el-option v-for="o in returnStatusOpts" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-input v-model="q.returnNo" size="small" clearable placeholder="退货出库单号" style="width: 175px" />
        <el-input v-model="q.partnerCode" size="small" clearable placeholder="供应商/客户编码" style="width: 165px" />
        <el-button size="small" type="primary" @click="load">查询</el-button>
        <el-button size="small" @click="reset">重置</el-button>
        <el-button size="small" type="success" @click="openCreate">新建退货出库</el-button>
        <biz-a4-print title="退货出库单" :rows="rows" :columns="printColumns"
          :meta="() => ['共 ' + rows.length + ' 条退货出库单']" />
      </div>
      <el-table :data="rows" size="mini" border v-loading="loading">
        <el-table-column prop="returnNo" label="退货单号" width="160" show-overflow-tooltip />
        <el-table-column label="退货类型" width="115">
          <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(returnTypeDict, row.returnType)">{{ labelOf(returnTypeDict, row.returnType) }}</el-tag></template>
        </el-table-column>
        <el-table-column label="状态" width="95">
          <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(returnStatusDict, row.status)">{{ labelOf(returnStatusDict, row.status) }}</el-tag></template>
        </el-table-column>
        <el-table-column prop="partnerCode" label="供应商/客户" width="145" show-overflow-tooltip />
        <el-table-column prop="sourceOrderNo" label="来源单号" width="150" show-overflow-tooltip />
        <el-table-column prop="extOrderNo" label="外部单号" width="150" show-overflow-tooltip />
        <el-table-column prop="warehouseId" label="仓库" width="75" />
        <el-table-column prop="ownerId" label="货主" width="75" />
        <el-table-column prop="skuId" label="SKU" width="75" />
        <el-table-column prop="batchNo" label="批次" width="125" show-overflow-tooltip />
        <el-table-column prop="locationId" label="库位" width="80" />
        <el-table-column prop="qty" label="数量" width="80" />
        <el-table-column prop="txnType" label="流水类型" width="165" show-overflow-tooltip />
        <el-table-column prop="inventoryId" label="库存行" width="95" />
        <el-table-column prop="createTime" label="创建时间" width="160" show-overflow-tooltip />
        <el-table-column label="操作" width="190">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" @click="openDetail(row)">详情</el-button>
            <el-button v-if="row.status === 'CREATED'" size="mini" type="text" @click="approve(row)">审批</el-button>
            <el-button v-if="row.status === 'APPROVED'" size="mini" type="text" @click="execute(row)">出库</el-button>
            <el-button v-if="row.status === 'CREATED' || row.status === 'APPROVED'" size="mini" type="text" @click="cancel(row)">取消</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize" @current-change="p => { q.pageNum = p; load() }" /></div>
    </el-card>

    <!-- 新建弹窗 -->
    <el-dialog title="新建退货出库单" :visible.sync="createVisible" width="720px" append-to-body>
      <div class="grid">
        <div class="field"><label><i>*</i>退货类型</label>
          <el-select v-model="form.returnType" size="small" style="width: 100%">
            <el-option v-for="o in returnTypeOpts" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
        </div>
        <div class="field"><label><i>*</i>合作方编码（V5.2 档案）</label>
          <el-select v-model="form.partnerCode" size="small" filterable allow-create style="width: 100%">
            <el-option v-for="p in partnersOfType" :key="p.code" :label="p.name" :value="p.code" />
          </el-select>
        </div>
        <div class="field"><label><i>*</i>外部单号</label><el-input v-model="form.extOrderNo" size="small" /></div>
        <div class="field"><label>来源单号</label><el-input v-model="form.sourceOrderNo" size="small" /></div>
        <div class="field"><label><i>*</i>仓库</label>
          <el-select v-model="form.warehouseId" size="small" style="width: 100%">
            <el-option v-for="w in meta.warehouses || []" :key="w.id" :label="w.warehouseName || w.warehouseCode" :value="w.id" />
          </el-select>
        </div>
        <div class="field"><label><i>*</i>货主</label>
          <el-select v-model="form.ownerId" size="small" style="width: 100%">
            <el-option v-for="o in meta.owners || []" :key="o.id" :label="o.ownerName || o.ownerCode" :value="o.id" />
          </el-select>
        </div>
        <div class="field"><label><i>*</i>SKU</label>
          <el-select v-model="form.skuId" size="small" style="width: 100%">
            <el-option v-for="s in meta.skus || []" :key="s.id" :label="s.skuCode + ' ' + s.skuName" :value="s.id" />
          </el-select>
        </div>
        <div class="field"><label><i>*</i>库位</label>
          <el-select v-model="form.locationId" size="small" style="width: 100%">
            <el-option v-for="l in locationsOf(form.warehouseId)" :key="l.id" :label="l.locationCode" :value="l.id" />
          </el-select>
        </div>
        <div class="field"><label>批次</label><el-input v-model="form.batchNo" size="small" /></div>
        <div class="field"><label><i>*</i>数量</label><el-input v-model="form.qty" size="small" /></div>
        <div class="field wide"><label>备注</label><el-input v-model="form.remark" size="small" /></div>
      </div>
      <div class="tip">状态机：已草拟 → 已审批 → 已出库；出库流水为 RETURN_SUPPLIER_OUT / RETURN_CUSTOMER_OUT，只经 InventoryCoreService。</div>
      <div slot="footer">
        <el-button size="small" @click="createVisible = false">取消</el-button>
        <el-button size="small" type="primary" @click="submitCreate">创建</el-button>
      </div>
    </el-dialog>

    <!-- 详情弹窗 -->
    <el-dialog title="退货出库单详情" :visible.sync="detailVisible" width="760px" append-to-body>
      <div v-if="detail">
        <div class="grid">
          <div class="field"><label>退货单号</label><el-input :value="detail.returnNo" size="small" readonly /></div>
          <div class="field"><label>退货类型</label><el-input :value="labelOf(returnTypeDict, detail.returnType)" size="small" readonly /></div>
          <div class="field"><label>状态</label><el-input :value="labelOf(returnStatusDict, detail.status)" size="small" readonly /></div>
          <div class="field"><label>流水类型</label><el-input :value="detail.txnType" size="small" readonly /></div>
          <div class="field"><label>合作方编码</label><el-input :value="detail.partnerCode" size="small" readonly /></div>
          <div class="field"><label>数量</label><el-input :value="detail.qty" size="small" readonly /></div>
          <div class="field"><label>库存行ID</label><el-input :value="detail.inventoryId || '—'" size="small" readonly /></div>
          <div class="field"><label>批次</label><el-input :value="detail.batchNo || '—'" size="small" readonly /></div>
        </div>
        <h4>库存流水（qty_after − qty_before = qty_change）</h4>
        <el-table :data="detail.txns || []" size="mini" border>
          <el-table-column prop="txnNo" label="流水号" width="165" show-overflow-tooltip />
          <el-table-column prop="txnType" label="类型" width="170" />
          <el-table-column prop="qtyBefore" label="变动前" width="85" />
          <el-table-column prop="qtyChange" label="变动量" width="85" />
          <el-table-column prop="qtyAfter" label="变动后" width="85" />
          <el-table-column prop="refOrderNo" label="关联单号" width="160" show-overflow-tooltip />
          <el-table-column prop="createdAt" label="时间" width="160" show-overflow-tooltip />
        </el-table>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import BizA4Print from '@/components/biz/BizA4Print.vue'
import {
  RETURN_TYPE, RETURN_STATUS, labelOf, typeOf, optionOf,
  v55Meta, returnOutPage, returnOutDetail,
  returnOutCreate, returnOutApprove, returnOutExecute, returnOutCancel
} from '@/api/wms_v55'

const emptyQuery = () => ({ pageNum: 1, pageSize: 10, returnType: '', status: '', returnNo: '', partnerCode: '' })
const emptyForm = () => ({
  returnType: 'SUPPLIER', partnerCode: '', extOrderNo: '', sourceOrderNo: '',
  warehouseId: '', ownerId: '', skuId: '', locationId: '', batchNo: '', qty: '', remark: ''
})

export default {
  name: 'V55Returnout',
  components: { BizA4Print },
  data () {
    return {
      returnTypeDict: RETURN_TYPE, returnStatusDict: RETURN_STATUS,
      returnTypeOpts: optionOf(RETURN_TYPE), returnStatusOpts: optionOf(RETURN_STATUS),
      labelOf, typeOf,
      meta: {}, loading: false, rows: [], total: 0, q: emptyQuery(),
      createVisible: false, form: emptyForm(),
      detailVisible: false, detail: null,
      printColumns: [
        { label: '退货单号', prop: 'returnNo' },
        { label: '类型', formatter: r => labelOf(RETURN_TYPE, r.returnType) },
        { label: '状态', formatter: r => labelOf(RETURN_STATUS, r.status) },
        { label: '合作方', prop: 'partnerCode' },
        { label: 'SKU', prop: 'skuId' },
        { label: '批次', prop: 'batchNo' },
        { label: '库位', prop: 'locationId' },
        { label: '数量', prop: 'qty' },
        { label: '流水类型', prop: 'txnType' }
      ]
    }
  },
  created () { this.init() },
  computed: {
    partnersOfType () {
      const list = this.form.returnType === 'SUPPLIER' ? (this.meta.suppliers || []) : (this.meta.customers || [])
      return list.map(p => ({
        code: p.supplierCode || p.customerCode,
        name: (p.supplierName || p.customerName) + ' (' + (p.supplierCode || p.customerCode) + ')'
      }))
    }
  },
  methods: {
    async init () {
      try { this.meta = await v55Meta() } catch (e) { this.meta = {} }
      this.load()
    },
    locationsOf (warehouseId) {
      return (this.meta.locations || []).filter(l => !warehouseId || String(l.warehouseId) === String(warehouseId))
    },
    async load () {
      this.loading = true
      try { const r = await returnOutPage(this.q); this.rows = r.records || []; this.total = r.total || 0 } catch (e) { /* ignore */ } finally { this.loading = false }
    },
    reset () { this.q = emptyQuery(); this.load() },
    openCreate () {
      this.form = emptyForm()
      const ws = this.meta.warehouses || [], os = this.meta.owners || [], ss = this.meta.skus || []
      if (ws.length) this.form.warehouseId = ws[0].id
      if (os.length) this.form.ownerId = os[0].id
      if (ss.length) this.form.skuId = ss[0].id
      const ps = this.partnersOfType
      if (ps.length) this.form.partnerCode = ps[0].code
      this.createVisible = true
    },
    async submitCreate () {
      const f = this.form
      if (!f.partnerCode || !f.extOrderNo || !f.warehouseId || !f.ownerId || !f.skuId || !f.locationId || !f.qty) {
        return this.$message.warning('请填写合作方、外部单号、仓库、货主、SKU、库位与数量')
      }
      try {
        const r = await returnOutCreate(f)
        this.$message.success('退货出库单已创建：' + r.returnNo)
        this.createVisible = false
        this.load()
      } catch (e) { /* ignore */ }
    },
    async approve (row) {
      try { await returnOutApprove({ returnNo: row.returnNo }); this.$message.success('已审批'); this.load() } catch (e) { /* ignore */ }
    },
    async execute (row) {
      try {
        const r = await returnOutExecute({ returnNo: row.returnNo })
        this.$message.success('已出库：' + r.txnType)
        this.load()
      } catch (e) { /* ignore */ }
    },
    async cancel (row) {
      try { await returnOutCancel({ returnNo: row.returnNo }); this.$message.success('已取消'); this.load() } catch (e) { /* ignore */ }
    },
    async openDetail (row) {
      try { this.detail = await returnOutDetail(row.returnNo); this.detailVisible = true } catch (e) { /* ignore */ }
    }
  }
}
</script>

<style scoped>
.v55-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v55-head { margin-bottom: 14px; }
.v55-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v55-head p { margin: 0; font-size: 12px; color: #64748b; }
.box { border-radius: 8px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px 14px; }
.field label { display: block; font-size: 12px; color: #64748b; margin-bottom: 4px; }
.field label i { color: #e1251b; font-style: normal; }
.field.wide { grid-column: span 2; }
.tip { margin-top: 12px; font-size: 12px; color: #64748b; background: #f8fafc; padding: 8px 10px; border-radius: 6px; }
h4 { margin: 14px 0 8px; font-size: 13px; color: #334155; }
</style>
