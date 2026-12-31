<template>
  <div class="v54-page">
    <div class="v54-head">
      <div>
        <h2>V5.4 寄售与 VMI</h2>
        <p>owner_type=CONSIGNMENT 独立库存行 · 独立台账 · 不参与普通可用量与 FEFO</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab" @tab-click="onTab">
        <!-- 寄售库存 -->
        <el-tab-pane label="寄售库存" name="stock">
          <div class="bar">
            <el-select v-model="sq.ownerId" size="small" clearable placeholder="货主" style="width: 130px">
              <el-option v-for="o in meta.owners || []" :key="o.id" :label="o.ownerName || o.ownerCode" :value="o.id" />
            </el-select>
            <el-select v-model="sq.skuId" size="small" clearable placeholder="SKU" style="width: 150px">
              <el-option v-for="s in meta.skus || []" :key="s.id" :label="s.skuCode + ' ' + s.skuName" :value="s.id" />
            </el-select>
            <el-button size="small" type="primary" @click="loadStock">查询</el-button>
            <el-button size="small" @click="resetStock">重置</el-button>
            <el-button size="small" type="success" @click="openIn">寄售入库</el-button>
            <span class="muted">Mapper SQL 层排除 CONSIGNMENT；normalAvailable 恒 0；本版不做寄售结算清分与转自有</span>
          </div>
          <el-table :data="stockRows" size="mini" border v-loading="stockLoading">
            <el-table-column prop="id" label="库存ID" width="95" />
            <el-table-column prop="ownerId" label="货主ID" width="85" />
            <el-table-column prop="warehouseId" label="仓库ID" width="85" />
            <el-table-column prop="skuId" label="SKU" width="80" />
            <el-table-column prop="batchNo" label="批次" width="140" show-overflow-tooltip />
            <el-table-column prop="locationId" label="库位ID" width="85" />
            <el-table-column label="所有权类型" width="115">
              <template slot-scope="{ row }"><el-tag size="mini" type="warning">{{ row.ownerType || 'CONSIGNMENT' }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="qtyOnHand" label="寄售在库量" width="105" />
            <el-table-column prop="normalAvailable" label="普通可用量" width="100" />
            <el-table-column label="操作" width="110">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="openOut(row)">寄售出库</el-button>
              </template>
            </el-table-column>
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="stockTotal" :current-page="sq.pageNum" :page-size="sq.pageSize" @current-change="p => { sq.pageNum = p; loadStock() }" /></div>
        </el-tab-pane>

        <!-- 寄售台账 -->
        <el-tab-pane label="寄售台账" name="ledger">
          <div class="bar">
            <el-select v-model="lq.txnType" size="small" clearable placeholder="台账类型" style="width: 140px">
              <el-option v-for="o in txnOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-input v-model="lq.ledgerNo" size="small" clearable placeholder="台账单号" style="width: 180px" />
            <el-button size="small" type="primary" @click="loadLedger">查询</el-button>
            <el-button size="small" @click="resetLedger">重置</el-button>
            <span class="muted">只追加台账，与库存流水一一对应（CONSIGN_IN / CONSIGN_OUT）</span>
          </div>
          <el-table :data="ledgerRows" size="mini" border v-loading="ledgerLoading">
            <el-table-column prop="ledgerNo" label="台账单号" min-width="160" />
            <el-table-column label="类型" width="105">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(txnDict, row.txnType)">{{ labelOf(txnDict, row.txnType) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="ownerId" label="货主ID" width="85" />
            <el-table-column prop="warehouseId" label="仓库ID" width="85" />
            <el-table-column prop="skuId" label="SKU" width="80" />
            <el-table-column prop="batchNo" label="批次" width="140" show-overflow-tooltip />
            <el-table-column prop="locationId" label="库位ID" width="85" />
            <el-table-column prop="qty" label="数量" width="85" />
            <el-table-column prop="refOrderNo" label="关联单号" min-width="150" show-overflow-tooltip />
            <el-table-column prop="operatedAt" label="操作时间" min-width="160" show-overflow-tooltip />
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="ledgerTotal" :current-page="lq.pageNum" :page-size="lq.pageSize" @current-change="p => { lq.pageNum = p; loadLedger() }" /></div>
        </el-tab-pane>

        <!-- 生产与 MES -->
        <el-tab-pane label="生产与 MES" name="mes">
          <div class="bar">
            <el-button size="small" type="primary" @click="loadMes">查询</el-button>
            <el-button size="small" @click="resetMes">重置</el-button>
            <span class="muted">MES 领退料按 mes_no + action 与 request_id 双幂等；生产入出库独立单类型，不污染采购/销售统计</span>
          </div>
          <el-table :data="mesRows" size="mini" border v-loading="mesLoading">
            <el-table-column prop="mesNo" label="MES 单号" min-width="170" />
            <el-table-column label="动作" width="105">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(actionDict, row.action)">{{ labelOf(actionDict, row.action) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="warehouseId" label="仓库ID" width="85" />
            <el-table-column prop="ownerId" label="货主ID" width="85" />
            <el-table-column prop="skuId" label="SKU" width="80" />
            <el-table-column prop="batchNo" label="批次" width="140" show-overflow-tooltip />
            <el-table-column prop="qty" label="数量" width="85" />
            <el-table-column prop="refNo" label="关联单号" min-width="150" show-overflow-tooltip />
            <el-table-column prop="operatedAt" label="操作时间" min-width="160" show-overflow-tooltip />
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="mesTotal" :current-page="mq.pageNum" :page-size="mq.pageSize" @current-change="p => { mq.pageNum = p; loadMes() }" /></div>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <el-dialog title="寄售入库" :visible.sync="inVisible" width="640px" append-to-body>
      <el-form :model="inForm" size="small" label-width="110px">
        <el-row :gutter="12">
          <el-col :span="12"><el-form-item label="仓库" required><el-select v-model="inForm.warehouseId" style="width: 100%"><el-option v-for="w in meta.warehouses || []" :key="w.id" :label="w.warehouseName || w.warehouseCode" :value="w.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="货主" required><el-select v-model="inForm.ownerId" style="width: 100%"><el-option v-for="o in meta.owners || []" :key="o.id" :label="o.ownerName || o.ownerCode" :value="o.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="SKU" required><el-select v-model="inForm.skuId" style="width: 100%"><el-option v-for="s in meta.skus || []" :key="s.id" :label="s.skuCode + ' ' + s.skuName" :value="s.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="库位" required><el-select v-model="inForm.locationId" style="width: 100%"><el-option v-for="l in locationsOf(inForm.warehouseId)" :key="l.id" :label="l.locationCode" :value="l.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="批次"><el-input v-model="inForm.batchNo" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="数量" required><el-input v-model="inForm.qty" type="number" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="关联单号"><el-input v-model="inForm.refOrderNo" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="备注"><el-input v-model="inForm.remark" /></el-form-item></el-col>
        </el-row>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="inVisible = false">取消</el-button>
        <el-button size="small" type="primary" @click="submitIn">保存入库</el-button>
      </div>
    </el-dialog>

    <el-dialog title="寄售出库" :visible.sync="outVisible" width="480px" append-to-body>
      <el-form :model="outForm" size="small" label-width="110px">
        <el-form-item label="寄售库存ID"><el-input :value="outForm.inventoryId" disabled /></el-form-item>
        <el-form-item label="出库数量" required><el-input v-model="outForm.qty" type="number" /></el-form-item>
        <el-form-item label="关联单号"><el-input v-model="outForm.refOrderNo" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="outForm.remark" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="outVisible = false">取消</el-button>
        <el-button size="small" type="primary" @click="submitOut">确认出库</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  CONSIGN_TXN, MES_ACTION, labelOf, typeOf, optionOf,
  v54Meta, consignmentIn, consignmentOut, consignmentPage, consignmentStock, mesLogPage
} from '@/api/wms_v54'

const emptyStockQuery = () => ({ pageNum: 1, pageSize: 10, ownerId: '', skuId: '' })
const emptyLedgerQuery = () => ({ pageNum: 1, pageSize: 10, ledgerNo: '', txnType: '' })
const emptyMesQuery = () => ({ pageNum: 1, pageSize: 10 })
const emptyInForm = () => ({
  warehouseId: '', ownerId: '', skuId: '', locationId: '',
  batchNo: '', qty: '', refOrderNo: '', remark: ''
})

export default {
  name: 'V54Consignment',
  data () {
    return {
      txnDict: CONSIGN_TXN, actionDict: MES_ACTION,
      txnOpts: optionOf(CONSIGN_TXN),
      labelOf, typeOf,
      tab: 'stock', meta: {},
      stockLoading: false, stockRows: [], stockTotal: 0, sq: emptyStockQuery(),
      ledgerLoading: false, ledgerRows: [], ledgerTotal: 0, lq: emptyLedgerQuery(),
      mesLoading: false, mesRows: [], mesTotal: 0, mq: emptyMesQuery(),
      inVisible: false, inForm: emptyInForm(),
      outVisible: false, outForm: { inventoryId: '', qty: '', refOrderNo: '', remark: '' }
    }
  },
  created () { this.init() },
  methods: {
    async init () {
      try { this.meta = await v54Meta() } catch (e) { this.meta = {} }
      this.loadStock()
    },
    onTab (tab) {
      if (tab.name === 'ledger') this.loadLedger()
      if (tab.name === 'mes') this.loadMes()
    },
    locationsOf (warehouseId) {
      return (this.meta.locations || []).filter(l => !warehouseId || String(l.warehouseId) === String(warehouseId))
    },
    async loadStock () {
      this.stockLoading = true
      try { const r = await consignmentStock(this.sq); this.stockRows = r.records || []; this.stockTotal = r.total || 0 } catch (e) { /* ignore */ } finally { this.stockLoading = false }
    },
    resetStock () { this.sq = emptyStockQuery(); this.loadStock() },
    async loadLedger () {
      this.ledgerLoading = true
      try { const r = await consignmentPage(this.lq); this.ledgerRows = r.records || []; this.ledgerTotal = r.total || 0 } catch (e) { /* ignore */ } finally { this.ledgerLoading = false }
    },
    resetLedger () { this.lq = emptyLedgerQuery(); this.loadLedger() },
    async loadMes () {
      this.mesLoading = true
      try { const r = await mesLogPage(this.mq); this.mesRows = r.records || []; this.mesTotal = r.total || 0 } catch (e) { /* ignore */ } finally { this.mesLoading = false }
    },
    resetMes () { this.mq = emptyMesQuery(); this.loadMes() },
    openIn () {
      this.inForm = emptyInForm()
      const ws = this.meta.warehouses || [], os = this.meta.owners || [], ss = this.meta.skus || []
      if (ws.length) this.inForm.warehouseId = ws[0].id
      if (os.length) this.inForm.ownerId = os[0].id
      if (ss.length) this.inForm.skuId = ss[0].id
      this.inVisible = true
    },
    async submitIn () {
      const f = this.inForm
      if (!f.warehouseId || !f.ownerId || !f.skuId || !f.locationId || !f.qty) {
        return this.$message.warning('请填写仓库、货主、SKU、库位与数量')
      }
      try {
        const r = await consignmentIn(f)
        this.$message.success('寄售入库成功：' + r.ledgerNo)
        this.inVisible = false
        this.loadStock()
      } catch (e) { /* ignore */ }
    },
    openOut (row) {
      this.outForm = { inventoryId: String(row.id), qty: '', refOrderNo: '', remark: '' }
      this.outVisible = true
    },
    async submitOut () {
      const f = this.outForm
      if (!f.qty || Number(f.qty) <= 0) return this.$message.warning('请填写大于 0 的出库数量')
      try {
        const r = await consignmentOut(f)
        this.$message.success('寄售出库成功：' + r.ledgerNo)
        this.outVisible = false
        this.loadStock()
      } catch (e) { /* ignore */ }
    }
  }
}
</script>

<style scoped>
.v54-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v54-head { margin-bottom: 14px; }
.v54-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v54-head p { margin: 0; font-size: 12px; color: #64748b; }
.box { border-radius: 8px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
</style>
