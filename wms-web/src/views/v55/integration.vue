<template>
  <div class="v55-page">
    <div class="v55-head">
      <div>
        <h2>V5.5 对外集成适配</h2>
        <p>按对接方独立适配层 · 三层幂等（requestId + 外部单号映射 + payload_hash）· 状态回传可重投</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab" @tab-click="onTab">
        <!-- 集成单 -->
        <el-tab-pane label="集成单据" name="docs">
          <div class="bar">
            <el-select v-model="dq.appCode" size="small" clearable placeholder="对接方" style="width: 160px">
              <el-option v-for="p in meta.partners || []" :key="p.appCode" :label="p.partnerName" :value="p.appCode" />
            </el-select>
            <el-select v-model="dq.docType" size="small" clearable placeholder="单据类型" style="width: 165px">
              <el-option v-for="o in docTypeOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-select v-model="dq.status" size="small" clearable placeholder="状态" style="width: 115px">
              <el-option v-for="o in docStatusOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-input v-model="dq.extOrderNo" size="small" clearable placeholder="外部单号" style="width: 175px" />
            <el-button size="small" type="primary" @click="loadDocs">查询</el-button>
            <el-button size="small" @click="resetDocs">重置</el-button>
            <el-button size="small" type="success" @click="openPush">统一推送</el-button>
            <span class="muted">映射复用 V3.3 wms_open_order_map；同单不同内容拒 40001</span>
          </div>
          <el-table :data="docRows" size="mini" border v-loading="docLoading">
            <el-table-column prop="docNo" label="集成单号" min-width="165" show-overflow-tooltip />
            <el-table-column label="对接方" width="135">
              <template slot-scope="{ row }">{{ partnerName(row.appCode) }}</template>
            </el-table-column>
            <el-table-column label="单据类型" width="140">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(docTypeDict, row.docType)">{{ labelOf(docTypeDict, row.docType) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="extOrderNo" label="外部单号" min-width="150" show-overflow-tooltip />
            <el-table-column label="状态" width="95">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(docStatusDict, row.status)">{{ labelOf(docStatusDict, row.status) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="partnerCode" label="合作方编码" width="140" show-overflow-tooltip />
            <el-table-column prop="warehouseId" label="仓库" width="80" />
            <el-table-column prop="ownerId" label="货主" width="80" />
            <el-table-column prop="skuId" label="SKU" width="80" />
            <el-table-column prop="qty" label="数量" width="80" />
            <el-table-column prop="waybillNo" label="运单号" width="145" show-overflow-tooltip />
            <el-table-column prop="extStatus" label="回传状态" width="120" show-overflow-tooltip />
            <el-table-column prop="createTime" label="创建时间" min-width="160" show-overflow-tooltip />
            <el-table-column label="操作" width="150">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="openDetail(row)">详情</el-button>
                <el-button v-if="row.docType === 'ERP_PURCHASE_IN' && row.status === 'RECEIVED'" size="mini" type="text" @click="receiveErp(row)">收货上架</el-button>
                <el-button v-if="row.docType === 'STORE_TRANSFER' && row.status === 'ACCEPTED'" size="mini" type="text" @click="execStoreTransfer(row)">调拨出库</el-button>
              </template>
            </el-table-column>
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="docTotal" :current-page="dq.pageNum" :page-size="dq.pageSize" @current-change="p => { dq.pageNum = p; loadDocs() }" /></div>
        </el-tab-pane>

        <!-- 状态回传 -->
        <el-tab-pane label="状态回传" name="callbacks">
          <div class="bar">
            <el-select v-model="cq.appCode" size="small" clearable placeholder="对接方" style="width: 160px">
              <el-option v-for="p in meta.partners || []" :key="p.appCode" :label="p.partnerName" :value="p.appCode" />
            </el-select>
            <el-select v-model="cq.status" size="small" clearable placeholder="回传状态" style="width: 125px">
              <el-option v-for="o in callbackStatusOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-input v-model="cq.event" size="small" clearable placeholder="事件" style="width: 130px" />
            <el-button size="small" type="primary" @click="loadCallbacks">查询</el-button>
            <el-button size="small" @click="resetCallbacks">重置</el-button>
            <el-button size="small" type="success" @click="pullCallbacks">PULL 拉取</el-button>
            <span class="muted">复用 V3.3 wms_open_callback_task；唯一键 (app_code, wms_doc_id, event) 挡重，可重投</span>
          </div>
          <el-table :data="cbRows" size="mini" border v-loading="cbLoading">
            <el-table-column prop="appCode" label="对接方" width="150" />
            <el-table-column prop="extOrderNo" label="外部单号" min-width="150" show-overflow-tooltip />
            <el-table-column prop="wmsDocNo" label="WMS 单号" min-width="160" show-overflow-tooltip />
            <el-table-column prop="event" label="事件" width="120" />
            <el-table-column label="状态" width="105">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(callbackStatusDict, row.status)">{{ labelOf(callbackStatusDict, row.status) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="attempt" label="尝试次数" width="90" />
            <el-table-column prop="deliveredAt" label="送达时间" width="160" show-overflow-tooltip />
            <el-table-column prop="createTime" label="创建时间" width="160" show-overflow-tooltip />
            <el-table-column label="操作" width="140">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="ackCb(row)">ACK</el-button>
                <el-button size="mini" type="text" @click="replayCb(row)">重投</el-button>
              </template>
            </el-table-column>
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="cbTotal" :current-page="cq.pageNum" :page-size="cq.pageSize" @current-change="p => { cq.pageNum = p; loadCallbacks() }" /></div>
        </el-tab-pane>

        <!-- 对接方档案 -->
        <el-tab-pane label="对接方档案" name="partners">
          <div class="bar">
            <el-button size="small" type="primary" @click="loadPartners">刷新</el-button>
            <span class="muted">9 个对接方独立适配器，app_code 外键引用 V3.3 wms_open_app</span>
          </div>
          <el-table :data="partnerRows" size="mini" border v-loading="partnerLoading">
            <el-table-column prop="appCode" label="应用编码" width="155" />
            <el-table-column prop="partnerName" label="对接方名称" width="170" />
            <el-table-column label="类型" width="105">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(partnerTypeDict, row.partnerType)">{{ labelOf(partnerTypeDict, row.partnerType) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="adapterClass" label="适配器类" width="190" />
            <el-table-column prop="docTypes" label="支持单据类型" min-width="260" show-overflow-tooltip />
            <el-table-column prop="callbackMode" label="回传模式" width="95" />
            <el-table-column prop="remark" label="说明" min-width="220" show-overflow-tooltip />
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 统一推送弹窗 -->
    <el-dialog title="按对接方统一推送（三层幂等）" :visible.sync="pushVisible" width="720px" append-to-body>
      <div class="grid">
        <div class="field"><label>对接方</label>
          <el-select v-model="pushForm.appCode" size="small" style="width: 100%" @change="onPartnerChange">
            <el-option v-for="p in meta.partners || []" :key="p.appCode" :label="p.partnerName" :value="p.appCode" />
          </el-select>
        </div>
        <div class="field"><label>单据类型</label>
          <el-select v-model="pushForm.docType" size="small" style="width: 100%">
            <el-option v-for="t in pushDocTypes" :key="t" :label="labelOf(docTypeDict, t)" :value="t" />
          </el-select>
        </div>
        <div class="field"><label><i>*</i>外部单号</label><el-input v-model="pushForm.extOrderNo" size="small" /></div>
        <div class="field"><label>仓库</label>
          <el-select v-model="pushForm.warehouseId" size="small" clearable style="width: 100%">
            <el-option v-for="w in meta.warehouses || []" :key="w.id" :label="w.warehouseName || w.warehouseCode" :value="w.id" />
          </el-select>
        </div>
        <div class="field"><label>货主</label>
          <el-select v-model="pushForm.ownerId" size="small" clearable style="width: 100%">
            <el-option v-for="o in meta.owners || []" :key="o.id" :label="o.ownerName || o.ownerCode" :value="o.id" />
          </el-select>
        </div>
        <div class="field"><label>SKU</label>
          <el-select v-model="pushForm.skuId" size="small" clearable style="width: 100%">
            <el-option v-for="s in meta.skus || []" :key="s.id" :label="s.skuCode + ' ' + s.skuName" :value="s.id" />
          </el-select>
        </div>
        <div class="field"><label>库位</label>
          <el-select v-model="pushForm.locationId" size="small" clearable style="width: 100%">
            <el-option v-for="l in locationsOf(pushForm.warehouseId)" :key="l.id" :label="l.locationCode" :value="l.id" />
          </el-select>
        </div>
        <div class="field"><label>批次</label><el-input v-model="pushForm.batchNo" size="small" /></div>
        <div class="field"><label>数量</label><el-input v-model="pushForm.qty" size="small" /></div>
        <div class="field"><label>合作方编码</label><el-input v-model="pushForm.partnerCode" size="small" placeholder="供应商/承运商/客户/门店/平台编码" /></div>
        <div class="field"><label>运单号</label><el-input v-model="pushForm.waybillNo" size="small" /></div>
        <div class="field"><label>预约/轨迹时间</label><el-input v-model="pushForm.appointmentTime" size="small" placeholder="2027-01-01 10:00:00" /></div>
        <div class="field wide"><label>老 ERP SOAP Envelope（docType=SOAP_LEGACY_IN 时必填）</label>
          <el-input v-model="pushForm.xml" size="small" type="textarea" :rows="3" placeholder="<soap:Envelope>...</soap:Envelope>" />
        </div>
      </div>
      <div class="tip">重复推送同单同内容返回 replayed=true；同单不同内容拒 40001。所见字段与后端 V55CoreService / 各适配器逐字段对齐。</div>
      <div slot="footer">
        <el-button size="small" @click="pushVisible = false">取消</el-button>
        <el-button size="small" type="primary" @click="submitPush">推送</el-button>
      </div>
    </el-dialog>

    <!-- 集成单详情 -->
    <el-dialog title="集成单详情" :visible.sync="detailVisible" width="760px" append-to-body>
      <div v-if="detail">
        <div class="grid">
          <div class="field"><label>集成单号</label><el-input :value="detail.docNo" size="small" readonly /></div>
          <div class="field"><label>对接方</label><el-input :value="partnerName(detail.appCode)" size="small" readonly /></div>
          <div class="field"><label>单据类型</label><el-input :value="labelOf(docTypeDict, detail.docType)" size="small" readonly /></div>
          <div class="field"><label>状态</label><el-input :value="labelOf(docStatusDict, detail.status)" size="small" readonly /></div>
          <div class="field"><label>外部单号</label><el-input :value="detail.extOrderNo" size="small" readonly /></div>
          <div class="field"><label>载荷摘要</label><el-input :value="detail.payloadHash" size="small" readonly /></div>
        </div>
        <h4>回传任务</h4>
        <el-table :data="detail.callbacks || []" size="mini" border>
          <el-table-column prop="event" label="事件" width="120" />
          <el-table-column prop="status" label="状态" width="100" />
          <el-table-column prop="attempt" label="尝试" width="80" />
          <el-table-column prop="deliveredAt" label="送达时间" width="165" />
        </el-table>
        <h4>外部单号映射</h4>
        <el-table :data="detail.maps || []" size="mini" border>
          <el-table-column prop="appCode" label="应用编码" width="150" />
          <el-table-column prop="extOrderNo" label="外部单号" width="160" />
          <el-table-column prop="docType" label="单据类型" width="150" />
          <el-table-column prop="wmsDocNo" label="WMS 单号" width="160" />
          <el-table-column prop="payloadHash" label="摘要" min-width="140" show-overflow-tooltip />
        </el-table>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  DOC_TYPE, DOC_STATUS, CALLBACK_STATUS, PARTNER_TYPE,
  labelOf, typeOf, optionOf,
  v55Meta, v55DocPage, v55DocDetail, v55PartnerPage,
  callbackPage, callbackPull, callbackAck, callbackReplay,
  adapterPush, erpPurchaseInReceive, storeTransferExecute
} from '@/api/wms_v55'

const emptyDocQuery = () => ({ pageNum: 1, pageSize: 10, appCode: '', docType: '', status: '', extOrderNo: '' })
const emptyCbQuery = () => ({ pageNum: 1, pageSize: 10, appCode: '', status: '', event: '' })
const emptyPushForm = () => ({
  appCode: 'APP-V55-ERP', docType: 'ERP_PURCHASE_IN', extOrderNo: '',
  warehouseId: '', ownerId: '', skuId: '', locationId: '', batchNo: '',
  qty: '', partnerCode: '', waybillNo: '', appointmentTime: '', xml: ''
})

export default {
  name: 'V55Integration',
  data () {
    return {
      docTypeDict: DOC_TYPE, docStatusDict: DOC_STATUS,
      callbackStatusDict: CALLBACK_STATUS, partnerTypeDict: PARTNER_TYPE,
      docTypeOpts: optionOf(DOC_TYPE), docStatusOpts: optionOf(DOC_STATUS),
      callbackStatusOpts: optionOf(CALLBACK_STATUS),
      labelOf, typeOf,
      tab: 'docs', meta: {},
      docLoading: false, docRows: [], docTotal: 0, dq: emptyDocQuery(),
      cbLoading: false, cbRows: [], cbTotal: 0, cq: emptyCbQuery(),
      partnerLoading: false, partnerRows: [],
      pushVisible: false, pushForm: emptyPushForm(),
      detailVisible: false, detail: null
    }
  },
  created () { this.init() },
  computed: {
    pushDocTypes () {
      const p = (this.meta.partners || []).find(x => x.appCode === this.pushForm.appCode)
      return p ? String(p.docTypes || '').split(',').filter(Boolean) : []
    }
  },
  methods: {
    async init () {
      try { this.meta = await v55Meta() } catch (e) { this.meta = {} }
      if (!this.pushForm.warehouseId && (this.meta.warehouses || []).length) this.pushForm.warehouseId = this.meta.warehouses[0].id
      if (!this.pushForm.ownerId && (this.meta.owners || []).length) this.pushForm.ownerId = this.meta.owners[0].id
      this.loadDocs()
    },
    onTab (tab) {
      if (tab.name === 'docs') this.loadDocs()
      if (tab.name === 'callbacks') this.loadCallbacks()
      if (tab.name === 'partners') this.loadPartners()
    },
    partnerName (appCode) {
      const p = (this.meta.partners || []).find(x => x.appCode === appCode)
      return p ? p.partnerName : appCode
    },
    locationsOf (warehouseId) {
      return (this.meta.locations || []).filter(l => !warehouseId || String(l.warehouseId) === String(warehouseId))
    },
    async loadDocs () {
      this.docLoading = true
      try { const r = await v55DocPage(this.dq); this.docRows = r.records || []; this.docTotal = r.total || 0 } catch (e) { /* ignore */ } finally { this.docLoading = false }
    },
    resetDocs () { this.dq = emptyDocQuery(); this.loadDocs() },
    async loadCallbacks () {
      this.cbLoading = true
      try { const r = await callbackPage(this.cq); this.cbRows = r.records || []; this.cbTotal = r.total || 0 } catch (e) { /* ignore */ } finally { this.cbLoading = false }
    },
    resetCallbacks () { this.cq = emptyCbQuery(); this.loadCallbacks() },
    async loadPartners () {
      this.partnerLoading = true
      try { const r = await v55PartnerPage({ pageNum: 1, pageSize: 50 }); this.partnerRows = r.records || [] } catch (e) { /* ignore */ } finally { this.partnerLoading = false }
    },
    async openDetail (row) {
      try { this.detail = await v55DocDetail(row.docNo); this.detailVisible = true } catch (e) { /* ignore */ }
    },
    async receiveErp (row) {
      try {
        const r = await erpPurchaseInReceive({ docNo: row.docNo })
        this.$message.success('采购入库收货完成：' + r.txnType)
        this.loadDocs()
      } catch (e) { /* ignore */ }
    },
    async execStoreTransfer (row) {
      try {
        const r = await storeTransferExecute({ docNo: row.docNo })
        this.$message.success('门店调拨出库完成：' + r.txnType)
        this.loadDocs()
      } catch (e) { /* ignore */ }
    },
    async pullCallbacks () {
      try {
        const r = await callbackPull({ appCode: this.cq.appCode, limit: 20 })
        this.$message.success('拉取待回传 ' + ((r.records || []).length) + ' 条')
        this.loadCallbacks()
      } catch (e) { /* ignore */ }
    },
    async ackCb (row) {
      try { await callbackAck({ taskId: row.id, status: 'SUCCESS' }); this.$message.success('已 ACK'); this.loadCallbacks() } catch (e) { /* ignore */ }
    },
    async replayCb (row) {
      try { await callbackReplay({ appCode: row.appCode, docNo: row.wmsDocNo, event: row.event }); this.$message.success('已重投（不新建任务）'); this.loadCallbacks() } catch (e) { /* ignore */ }
    },
    openPush () {
      this.pushForm = emptyPushForm()
      if ((this.meta.partners || []).length) this.pushForm.appCode = this.meta.partners[0].appCode
      if (!this.pushForm.warehouseId && (this.meta.warehouses || []).length) this.pushForm.warehouseId = this.meta.warehouses[0].id
      if (!this.pushForm.ownerId && (this.meta.owners || []).length) this.pushForm.ownerId = this.meta.owners[0].id
      this.pushVisible = true
    },
    onPartnerChange (code) {
      const p = (this.meta.partners || []).find(x => x.appCode === code)
      this.pushForm.docType = p ? String(p.docTypes || '').split(',')[0] : ''
    },
    async submitPush () {
      const f = this.pushForm
      if (!f.extOrderNo) return this.$message.warning('请填写外部单号')
      if (f.docType === 'ERP_PURCHASE_IN' || f.docType === 'OMS_ORDER' || f.docType === 'ECOM_ORDER'
        || f.docType === 'STORE_REPLENISH' || f.docType === 'STORE_TRANSFER' || f.docType === 'SRM_ASN'
        || f.docType === 'RETURN_OUT_SUP' || f.docType === 'RETURN_OUT_CUST') {
        if (!f.skuId || !f.qty || !f.warehouseId || !f.ownerId) {
          return this.$message.warning('请填写仓库、货主、SKU 与数量')
        }
      }
      try {
        const payload = { ...f }
        if (payload.docType === 'SOAP_LEGACY_IN') { payload.soapAction = 'urn:wms:CreatePurchaseIn' }
        if (payload.docType === 'ERP_PURCHASE_IN' || payload.docType === 'SRM_APPOINT') { payload.supplierCode = payload.partnerCode }
        if (payload.docType === 'TMS_SHIPMENT') { payload.carrierCode = payload.partnerCode }
        if (payload.docType === 'ECOM_ORDER') { payload.platformCode = payload.partnerCode || 'TAOBAO' }
        if (payload.docType === 'STORE_REPLENISH' || payload.docType === 'STORE_TRANSFER') { payload.storeCode = payload.partnerCode || 'STORE-001' }
        if (payload.docType === 'RETURN_OUT_SUP') { payload.returnType = 'SUPPLIER' }
        if (payload.docType === 'RETURN_OUT_CUST') { payload.returnType = 'CUSTOMER' }
        const r = await adapterPush(payload)
        this.$message.success((r.replayed ? '幂等重放：' : '推送成功：') + r.docNo)
        this.pushVisible = false
        this.loadDocs()
      } catch (e) { /* ignore */ }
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
.field.wide { grid-column: span 3; }
.tip { margin-top: 12px; font-size: 12px; color: #64748b; background: #f8fafc; padding: 8px 10px; border-radius: 6px; }
h4 { margin: 14px 0 8px; font-size: 13px; color: #334155; }
</style>
