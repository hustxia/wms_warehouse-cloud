<template>
  <div class="v54-page">
    <div class="v54-head">
      <div>
        <h2>V5.4 增值与组合加工</h2>
        <p>贴标/换标与完工门禁 · 组套/拆套一减一增 · 包装称重与工时计费 · 生产入出库与 MES 领退料</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab" @tab-click="onTab">
        <!-- 增值工单 -->
        <el-tab-pane label="增值工单" name="order">
          <div class="bar">
            <el-select v-model="q.orderType" size="small" clearable placeholder="工单类型" style="width: 130px">
              <el-option v-for="o in vasTypeOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-select v-model="q.status" size="small" clearable placeholder="状态" style="width: 120px">
              <el-option v-for="o in vasStatusOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-input v-model="q.orderNo" size="small" clearable placeholder="工单号 / 关联出库单" style="width: 190px" />
            <el-button size="small" type="primary" @click="loadOrders">查询</el-button>
            <el-button size="small" @click="resetOrders">重置</el-button>
            <el-button size="small" type="success" @click="openCreate">新建增值工单</el-button>
            <span class="muted">工单未完工时，关联出库单禁止分配/拣货；完工按耗料与计价口径写流水与收费</span>
          </div>
          <el-table :data="orders" size="mini" border v-loading="loading">
            <el-table-column prop="orderNo" label="工单号" min-width="165" />
            <el-table-column label="类型" width="85">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="typeOf(vasTypeDict, row.orderType)">{{ labelOf(vasTypeDict, row.orderType) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="labelTemplateCode" label="标签模板" width="120" />
            <el-table-column prop="skuId" label="主SKU" width="80" />
            <el-table-column prop="batchNo" label="批次" width="130" show-overflow-tooltip />
            <el-table-column prop="planQty" label="计划量" width="80" />
            <el-table-column prop="doneQty" label="完成量" width="80" />
            <el-table-column prop="kitRatio" label="Kit比例" width="80" />
            <el-table-column label="计费" width="105">
              <template slot-scope="{ row }">{{ labelOf(chargeDict, row.chargeBasis) }} ¥{{ row.unitPrice }}</template>
            </el-table-column>
            <el-table-column prop="refOrderNo" label="关联出库单" min-width="150" show-overflow-tooltip />
            <el-table-column label="状态" width="90">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="typeOf(vasStatusDict, row.status)">{{ labelOf(vasStatusDict, row.status) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="190">
              <template slot-scope="{ row }">
                <el-button v-if="row.status === 'CREATED'" size="mini" type="text" @click="startOrder(row)">开始</el-button>
                <el-button v-if="row.status === 'IN_PROGRESS'" size="mini" type="text" @click="finishOrder(row)">完工</el-button>
                <el-button v-if="row.status === 'CREATED' || row.status === 'IN_PROGRESS'" size="mini" type="text" class="danger-text" @click="cancelOrder(row)">取消</el-button>
                <el-button size="mini" type="text" @click="openDetail(row)">明细</el-button>
              </template>
            </el-table-column>
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="orderTotal" :current-page="q.pageNum" :page-size="q.pageSize" @current-change="p => { q.pageNum = p; loadOrders() }" /></div>
        </el-tab-pane>

        <!-- 收费明细 -->
        <el-tab-pane label="收费明细" name="charge">
          <div class="bar">
            <el-input v-model="cq.workOrderNo" size="small" clearable placeholder="工单号" style="width: 190px" />
            <el-button size="small" type="primary" @click="loadCharges">查询</el-button>
            <el-button size="small" @click="resetCharges">重置</el-button>
            <span class="muted">只追加明细（无 deleted 列），仅生成货主应收明细、不做资金流</span>
          </div>
          <el-table :data="charges" size="mini" border v-loading="loading">
            <el-table-column prop="workOrderNo" label="工单号" min-width="165" />
            <el-table-column prop="ownerId" label="货主ID" width="90" />
            <el-table-column prop="chargeType" label="工单类型" width="100" />
            <el-table-column prop="chargeBasis" label="计费口径" width="100" />
            <el-table-column prop="basisQty" label="计费基数" width="100" />
            <el-table-column prop="unitPrice" label="单价" width="90" />
            <el-table-column prop="amount" label="金额(¥)" width="100" />
            <el-table-column prop="operator" label="操作人" width="100" />
            <el-table-column prop="operatedAt" label="时间" min-width="160" />
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="chargeTotal" :current-page="cq.pageNum" :page-size="cq.pageSize" @current-change="p => { cq.pageNum = p; loadCharges() }" /></div>
        </el-tab-pane>

        <!-- 生产与 MES -->
        <el-tab-pane label="生产与 MES" name="produce">
          <div class="bar">
            <el-select v-model="pq.orderType" size="small" clearable placeholder="生产单类型" style="width: 160px">
              <el-option label="生产入库 PRODUCE_IN" value="PRODUCE_IN" />
              <el-option label="生产领料 PRODUCE_ISSUE" value="PRODUCE_ISSUE" />
            </el-select>
            <el-input v-model="pq.orderNo" size="small" clearable placeholder="生产单号" style="width: 190px" />
            <el-button size="small" type="primary" @click="loadProduce">查询</el-button>
            <el-button size="small" @click="resetProduce">重置</el-button>
            <el-button size="small" type="success" @click="openProduce('receipt')">生产入库</el-button>
            <el-button size="small" type="warning" @click="openProduce('issue')">生产领料</el-button>
            <el-button size="small" @click="openMes">MES 领退料</el-button>
            <span class="muted">MES 只做领退料幂等接口（mesNo + action 双幂等），不做排程</span>
          </div>
          <el-table :data="produceRows" size="mini" border v-loading="loading">
            <el-table-column prop="orderNo" label="生产单号" min-width="175" />
            <el-table-column prop="orderType" label="单类型" width="130" />
            <el-table-column prop="direction" label="方向" width="80" />
            <el-table-column prop="warehouseId" label="仓库ID" width="90" />
            <el-table-column prop="ownerId" label="货主ID" width="90" />
            <el-table-column prop="refNo" label="关联单号" min-width="140" show-overflow-tooltip />
            <el-table-column prop="status" label="状态" width="100" />
            <el-table-column prop="createTime" label="创建时间" min-width="160" />
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="produceTotal" :current-page="pq.pageNum" :page-size="pq.pageSize" @current-change="p => { pq.pageNum = p; loadProduce() }" /></div>
          <h4 class="sub-head">MES 领退料日志（只追加）</h4>
          <el-table :data="mesRows" size="mini" border v-loading="loading">
            <el-table-column prop="mesNo" label="MES 单号" min-width="170" />
            <el-table-column label="动作" width="100">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="typeOf(mesDict, row.action)">{{ labelOf(mesDict, row.action) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="orderNo" label="生成生产单号" min-width="175" />
            <el-table-column prop="skuId" label="SKU" width="80" />
            <el-table-column prop="qty" label="数量" width="90" />
            <el-table-column prop="requestId" label="幂等键" min-width="180" show-overflow-tooltip />
            <el-table-column prop="operatedAt" label="时间" min-width="160" />
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 新建增值工单弹窗 -->
    <el-dialog :title="createTitle" :visible.sync="createVisible" width="760px" append-to-body>
      <el-form :model="form" size="small" label-width="130px">
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="工单类型" required>
              <el-select v-model="form.orderType" style="width: 100%">
                <el-option v-for="o in vasTypeOpts" :key="o.value" :label="o.label" :value="o.value" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="计费口径" required>
              <el-select v-model="form.chargeBasis" style="width: 100%">
                <el-option v-for="o in chargeOpts" :key="o.value" :label="o.label" :value="o.value" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12"><el-form-item label="仓库" required><el-select v-model="form.warehouseId" style="width: 100%"><el-option v-for="w in meta.warehouses || []" :key="w.id" :label="w.warehouseName || w.warehouseCode" :value="w.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="货主" required><el-select v-model="form.ownerId" style="width: 100%"><el-option v-for="o in meta.owners || []" :key="o.id" :label="o.ownerName || o.ownerCode" :value="o.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="主 SKU" required><el-select v-model="form.skuId" style="width: 100%"><el-option v-for="s in meta.skus || []" :key="s.id" :label="s.skuCode + ' ' + s.skuName" :value="s.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="作业库位" required><el-select v-model="form.locationId" style="width: 100%"><el-option v-for="l in locationsOf(form.warehouseId)" :key="l.id" :label="l.locationCode" :value="l.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="批次"><el-input v-model="form.batchNo" placeholder="选填" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="计划数量" required><el-input v-model="form.planQty" type="number" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="单价 / 首重价" required><el-input v-model="form.unitPrice" type="number" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="标签模板"><el-input v-model="form.labelTemplateCode" placeholder="贴标/换标必填" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="关联出库单"><el-input v-model="form.refOrderNo" placeholder="未完工禁止该单出库" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="配套 SKU (KIT/UNPACK)"><el-select v-model="form.kitSkuId" clearable style="width: 100%"><el-option v-for="s in meta.skus || []" :key="s.id" :label="s.skuCode + ' ' + s.skuName" :value="s.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="配套库位"><el-select v-model="form.kitLocationId" clearable style="width: 100%"><el-option v-for="l in locationsOf(form.warehouseId)" :key="l.id" :label="l.locationCode" :value="l.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="Kit 比例"><el-input v-model="form.kitRatio" type="number" placeholder="每套对应原料件数" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="配套批次"><el-input v-model="form.kitBatchNo" placeholder="选填" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="工时 (HOUR)"><el-input v-model="form.laborHours" type="number" placeholder="按工时口径必填" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="实重 kg (WEIGHT)"><el-input v-model="form.grossWeight" type="number" placeholder="留空按 SKU 重量×数量" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="首重 kg"><el-input v-model="form.firstWeight" type="number" placeholder="默认 1" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="续重单价"><el-input v-model="form.continuedUnitPrice" type="number" placeholder="WEIGHT 口径必填" /></el-form-item></el-col>
          <el-col :span="24"><el-form-item label="备注"><el-input v-model="form.remark" /></el-form-item></el-col>
        </el-row>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="createVisible = false">取消</el-button>
        <el-button size="small" type="primary" @click="submitCreate">保存工单</el-button>
      </div>
    </el-dialog>

    <!-- 工单明细弹窗 -->
    <el-dialog title="增值工单明细" :visible.sync="detailVisible" width="720px" append-to-body>
      <el-descriptions :column="2" size="mini" border v-if="detail.order">
        <el-descriptions-item label="工单号">{{ detail.order.orderNo }}</el-descriptions-item>
        <el-descriptions-item label="类型">{{ labelOf(vasTypeDict, detail.order.orderType) }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ labelOf(vasStatusDict, detail.order.status) }}</el-descriptions-item>
        <el-descriptions-item label="计划/完成量">{{ detail.order.planQty }} / {{ detail.order.doneQty }}</el-descriptions-item>
        <el-descriptions-item label="标签模板">{{ detail.order.labelTemplateCode || '—' }}</el-descriptions-item>
        <el-descriptions-item label="关联出库单">{{ detail.order.refOrderNo || '—' }}</el-descriptions-item>
      </el-descriptions>
      <h4 class="sub-head">耗料明细</h4>
      <el-table :data="detail.items || []" size="mini" border>
        <el-table-column prop="skuId" label="SKU" width="90" />
        <el-table-column prop="batchNo" label="批次" min-width="140" />
        <el-table-column prop="locationId" label="库位" width="100" />
        <el-table-column prop="usedQty" label="耗用量" width="100" />
        <el-table-column prop="unitName" label="单位" width="90" />
      </el-table>
      <h4 class="sub-head">收费明细</h4>
      <el-table :data="detail.charges || []" size="mini" border>
        <el-table-column prop="chargeBasis" label="口径" width="100" />
        <el-table-column prop="basisQty" label="基数" width="100" />
        <el-table-column prop="unitPrice" label="单价" width="100" />
        <el-table-column prop="amount" label="金额(¥)" width="100" />
        <el-table-column prop="remark" label="说明" min-width="160" />
      </el-table>
      <div slot="footer"><el-button size="small" @click="detailVisible = false">关闭</el-button></div>
    </el-dialog>

    <!-- 生产与 MES 弹窗 -->
    <el-dialog :title="produceTitle" :visible.sync="produceVisible" width="640px" append-to-body>
      <el-form :model="pform" size="small" label-width="120px">
        <el-form-item v-if="produceKind === 'mes'" label="MES 单号" required><el-input v-model="pform.mesNo" placeholder="重复推送同一 mesNo+action 幂等重放" /></el-form-item>
        <el-form-item v-if="produceKind === 'mes'" label="动作" required>
          <el-select v-model="pform.action" style="width: 100%"><el-option v-for="o in mesOpts" :key="o.value" :label="o.label" :value="o.value" /></el-select>
        </el-form-item>
        <el-row :gutter="12">
          <el-col :span="12"><el-form-item label="仓库" required><el-select v-model="pform.warehouseId" style="width: 100%"><el-option v-for="w in meta.warehouses || []" :key="w.id" :label="w.warehouseName || w.warehouseCode" :value="w.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="货主" required><el-select v-model="pform.ownerId" style="width: 100%"><el-option v-for="o in meta.owners || []" :key="o.id" :label="o.ownerName || o.ownerCode" :value="o.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="SKU" required><el-select v-model="pform.skuId" style="width: 100%"><el-option v-for="s in meta.skus || []" :key="s.id" :label="s.skuCode + ' ' + s.skuName" :value="s.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="库位" required><el-select v-model="pform.locationId" style="width: 100%"><el-option v-for="l in locationsOf(pform.warehouseId)" :key="l.id" :label="l.locationCode" :value="l.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="批次"><el-input v-model="pform.batchNo" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="数量" required><el-input v-model="pform.qty" type="number" /></el-form-item></el-col>
          <el-col :span="24"><el-form-item label="关联单号"><el-input v-model="pform.refNo" placeholder="选填" /></el-form-item></el-col>
        </el-row>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="produceVisible = false">取消</el-button>
        <el-button size="small" type="primary" @click="submitProduce">提交</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  VAS_TYPES, VAS_STATUS, CHARGE_BASIS, MES_ACTION,
  labelOf, typeOf, optionOf,
  v54Meta, vasPage, vasCreate, vasStart, vasFinish, vasCancel, vasDetail, vasChargePage,
  produceReceipt, produceIssue, producePage, mesMaterial, mesLogPage
} from '@/api/wms_v54'

const emptyForm = () => ({
  orderType: 'LABEL', chargeBasis: 'PIECE', warehouseId: '', ownerId: '', skuId: '',
  locationId: '', batchNo: '', planQty: '', unitPrice: '', labelTemplateCode: '',
  refOrderNo: '', kitSkuId: '', kitLocationId: '', kitRatio: '', kitBatchNo: '',
  laborHours: '', grossWeight: '', firstWeight: '', continuedUnitPrice: '', remark: ''
})
const emptyPForm = () => ({
  mesNo: '', action: 'ISSUE', warehouseId: '', ownerId: '', skuId: '',
  locationId: '', batchNo: '', qty: '', refNo: ''
})

export default {
  name: 'V54Vas',
  data () {
    return {
      vasTypeDict: VAS_TYPES, vasStatusDict: VAS_STATUS, chargeDict: CHARGE_BASIS, mesDict: MES_ACTION,
      vasTypeOpts: optionOf(VAS_TYPES), vasStatusOpts: optionOf(VAS_STATUS),
      chargeOpts: optionOf(CHARGE_BASIS), mesOpts: optionOf(MES_ACTION),
      labelOf, typeOf,
      tab: 'order', loading: false, meta: {},
      q: { pageNum: 1, pageSize: 10, orderNo: '', orderType: '', status: '' },
      cq: { pageNum: 1, pageSize: 10, workOrderNo: '' },
      pq: { pageNum: 1, pageSize: 10, orderNo: '', orderType: '' },
      orders: [], orderTotal: 0, charges: [], chargeTotal: 0,
      produceRows: [], produceTotal: 0, mesRows: [],
      createVisible: false, form: emptyForm(),
      detailVisible: false, detail: {},
      produceVisible: false, produceKind: 'receipt', pform: emptyPForm()
    }
  },
  computed: {
    createTitle () { return '新建增值工单' },
    produceTitle () {
      if (this.produceKind === 'mes') return 'MES 领退料'
      return this.produceKind === 'receipt' ? '生产成品入库' : '生产领料出库'
    }
  },
  created () { this.init() },
  methods: {
    async init () {
      try { this.meta = await v54Meta() } catch (e) { this.meta = {} }
      this.loadOrders()
    },
    locationsOf (warehouseId) {
      return (this.meta.locations || []).filter(l => !warehouseId || String(l.warehouseId) === String(warehouseId))
    },
    onTab (t) {
      if (t.name === 'charge') this.loadCharges()
      if (t.name === 'produce') { this.loadProduce(); this.loadMes() }
    },
    async loadOrders () {
      this.loading = true
      try { const r = await vasPage(this.q); this.orders = r.records || []; this.orderTotal = r.total || 0 } catch (e) { /* ignore */ } finally { this.loading = false }
    },
    resetOrders () { this.q = { pageNum: 1, pageSize: 10, orderNo: '', orderType: '', status: '' }; this.loadOrders() },
    async loadCharges () {
      this.loading = true
      try { const r = await vasChargePage(this.cq); this.charges = r.records || []; this.chargeTotal = r.total || 0 } catch (e) { /* ignore */ } finally { this.loading = false }
    },
    resetCharges () { this.cq = { pageNum: 1, pageSize: 10, workOrderNo: '' }; this.loadCharges() },
    async loadProduce () {
      this.loading = true
      try { const r = await producePage(this.pq); this.produceRows = r.records || []; this.produceTotal = r.total || 0 } catch (e) { /* ignore */ } finally { this.loading = false }
    },
    async loadMes () {
      try { const r = await mesLogPage({ pageNum: 1, pageSize: 10 }); this.mesRows = r.records || [] } catch (e) { /* ignore */ }
    },
    resetProduce () { this.pq = { pageNum: 1, pageSize: 10, orderNo: '', orderType: '' }; this.loadProduce() },
    openCreate () {
      this.form = emptyForm()
      const ws = this.meta.warehouses || []
      const os = this.meta.owners || []
      const ss = this.meta.skus || []
      if (ws.length) this.form.warehouseId = ws[0].id
      if (os.length) this.form.ownerId = os[0].id
      if (ss.length) this.form.skuId = ss[0].id
      const ls = this.locationsOf(this.form.warehouseId)
      if (ls.length) this.form.locationId = ls[0].id
      this.createVisible = true
    },
    async submitCreate () {
      const f = this.form
      if (!f.orderType || !f.warehouseId || !f.ownerId || !f.skuId || !f.locationId || !f.planQty || !f.unitPrice) {
        return this.$message.warning('请填写类型、仓库、货主、SKU、库位、计划数量与单价')
      }
      if ((f.orderType === 'LABEL' || f.orderType === 'RELABEL') && !f.labelTemplateCode) {
        return this.$message.warning('贴标/换标工单必须填写标签模板')
      }
      if ((f.orderType === 'KIT' || f.orderType === 'UNPACK') && (!f.kitSkuId || !f.kitLocationId || !f.kitRatio)) {
        return this.$message.warning('组套/拆套必须填写配套 SKU、配套库位与 Kit 比例')
      }
      try {
        const r = await vasCreate({ ...f })
        this.$message.success('增值工单已创建：' + r.orderNo)
        this.createVisible = false
        this.loadOrders()
      } catch (e) { /* ignore */ }
    },
    async startOrder (row) {
      try { await vasStart({ orderNo: row.orderNo }); this.$message.success('工单已开始：' + row.orderNo); this.loadOrders() } catch (e) { /* ignore */ }
    },
    async finishOrder (row) {
      try { const r = await vasFinish({ orderNo: row.orderNo }); this.$message.success('工单已完工：' + row.orderNo + '，收费 ¥' + r.chargeAmount); this.loadOrders() } catch (e) { /* ignore */ }
    },
    async cancelOrder (row) {
      try { await vasCancel({ orderNo: row.orderNo }); this.$message.success('工单已取消：' + row.orderNo); this.loadOrders() } catch (e) { /* ignore */ }
    },
    async openDetail (row) {
      try { this.detail = await vasDetail(row.orderNo); this.detailVisible = true } catch (e) { /* ignore */ }
    },
    openProduce (kind) {
      this.produceKind = kind
      this.pform = emptyPForm()
      const ws = this.meta.warehouses || [], os = this.meta.owners || [], ss = this.meta.skus || []
      if (ws.length) this.pform.warehouseId = ws[0].id
      if (os.length) this.pform.ownerId = os[0].id
      if (ss.length) this.pform.skuId = ss[0].id
      const ls = this.locationsOf(this.pform.warehouseId)
      if (ls.length) this.pform.locationId = ls[0].id
      this.produceVisible = true
    },
    openMes () { this.openProduce('mes') },
    async submitProduce () {
      const f = this.pform
      if (!f.warehouseId || !f.ownerId || !f.skuId || !f.locationId || !f.qty) {
        return this.$message.warning('请填写仓库、货主、SKU、库位与数量')
      }
      if (this.produceKind === 'mes' && !f.mesNo) return this.$message.warning('请填写 MES 单号')
      try {
        let r
        if (this.produceKind === 'mes') r = await mesMaterial({ ...f })
        else if (this.produceKind === 'receipt') r = await produceReceipt({ ...f })
        else r = await produceIssue({ ...f })
        this.$message.success('已生成生产单：' + r.orderNo + (r.replayed ? '（幂等重放）' : ''))
        this.produceVisible = false
        this.loadProduce(); this.loadMes()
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
.danger-text { color: #f56c6c; }
.sub-head { margin: 12px 0 8px; font-size: 13px; color: #475569; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
</style>
