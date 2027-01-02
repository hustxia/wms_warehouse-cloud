<template>
  <div class="v81-page">
    <div class="v81-head">
      <div>
        <h2>单据级全链路追溯</h2>
        <p>
          入库 5 节点：入库单 → 收货记录 → 上架任务 → 库存流水 → 当前库存 ·
          出库 6 节点：出库单 → 库存分配 → 拣货任务 → 复核 → 打包 → 发运 ·
          节点随行带批次/SN，与批次追溯、SN 台账互通 · 全只读，不改任何库存数量
        </p>
      </div>
      <div class="no-print">
        <el-button size="small" @click="loadMeta">刷新主数据</el-button>
        <el-button size="small" type="primary" :loading="loading" @click="doTrace">查询链路</el-button>
      </div>
    </div>

    <div class="kpis">
      <div class="kpi"><label>链路节点</label><b>{{ result.nodeCount || 0 }}</b><small>{{ orderLabel }}</small></div>
      <div class="kpi"><label>涉及批次</label><b>{{ (result.batchNos || []).length }}</b><small>batchNo 去重</small></div>
      <div class="kpi"><label>时间窗</label><b>{{ result.windowDays || q.windowDays }}</b><small>天（上限 {{ limits.maxWindowDays }}）</small></div>
      <div class="kpi hl"><label>节点上限</label><b>{{ result.maxNodes || q.maxNodes }}</b><small>行（上限 {{ limits.maxNodesCap }}）</small></div>
    </div>

    <el-card shadow="never" class="box">
      <div class="bar no-print">
        <el-radio-group v-model="q.orderType" size="small" @change="onTypeChange">
          <el-radio-button label="INBOUND">入库链路</el-radio-button>
          <el-radio-button label="OUTBOUND">出库链路</el-radio-button>
        </el-radio-group>
        <el-input
          v-model="q.orderNo"
          size="small"
          clearable
          :placeholder="q.orderType === 'INBOUND' ? '入库单号（必填）' : '出库单号（必填）'"
          style="width: 280px"
          @keyup.enter.native="doTrace"
        />
        <el-select v-model="q.warehouseId" size="small" clearable placeholder="仓库（可选）" style="width: 165px">
          <el-option v-for="w in warehouses" :key="w.id" :label="w.warehouseName" :value="String(w.id)" />
        </el-select>
        <el-select v-model="q.ownerId" size="small" clearable placeholder="货主（可选）" style="width: 165px">
          <el-option v-for="o in owners" :key="o.id" :label="o.ownerName" :value="String(o.id)" />
        </el-select>
        <el-select v-model="q.windowDays" size="small" style="width: 140px">
          <el-option v-for="d in windowOptions" :key="d" :label="'近 ' + d + ' 天'" :value="d" />
        </el-select>
        <el-input-number
          v-model="q.maxNodes"
          size="small"
          :min="1"
          :max="limits.maxNodesCap"
          :step="100"
          controls-position="right"
          style="width: 150px"
        />
        <el-button size="small" type="primary" :loading="loading" @click="doTrace">查询链路</el-button>
        <el-button size="small" @click="reset">重置</el-button>
      </div>
      <div class="muted">口径：{{ meta.caliber || result.caliber || '—' }}</div>
      <div class="muted">数据权限：仓库 {{ scopeText(meta.warehouseScope) }} · 货主 {{ scopeText(meta.ownerScope) }}（越权单据一律返回空集，不报错）</div>
    </el-card>

    <el-alert v-if="result.emptyReason" :title="result.emptyReason" type="warning" :closable="false" show-icon class="box" />

    <el-card v-if="result.orderNo && !result.emptyReason" shadow="never" class="box">
      <div class="sub-head">
        单据快照：{{ result.orderNo }} · 状态 {{ result.orderStatus || '—' }} · 单据类型 {{ result.orderTypeCode || '—' }} · 创建 {{ result.orderCreatedAt || '—' }}
      </div>
      <div class="muted">
        仓库 {{ result.warehouseId || '—' }} · 货主 {{ result.ownerId || '—' }} ·
        {{ result.orderType === 'INBOUND' ? ('供应商 ' + (result.supplierId || '—') + ' · 预计数量 ' + (result.expectedQty || '—'))
          : ('客户 ' + (result.customerId || '—') + ' · 订单数量 ' + (result.orderQty || '—') + ' · 承运商 ' + (result.carrier || '—')) }}
        · 时间窗起点 {{ result.windowStart || '—' }}
      </div>
    </el-card>

    <el-card v-if="!result.emptyReason" shadow="never" class="box">
      <div class="sub-head">链路时间线（{{ result.nodeCount || 0 }} 个节点，按发生时间排序；数量与批次均为后端只读聚合）</div>
      <el-timeline v-if="(result.nodes || []).length">
        <el-timeline-item
          v-for="n in result.nodes"
          :key="n.nodeType + '-' + n.seq"
          :timestamp="(n.occurredAt || '—') + ' · ' + n.nodeLabel"
          placement="top"
          :color="nodeColor(n.nodeType)"
        >
          <div class="node">
            <span class="tag">{{ n.seq }}</span>
            <b>{{ n.nodeLabel }}</b>
            <span class="chip">单据 {{ n.docNo || '—' }}</span>
            <span class="chip">数量 {{ n.qty === null || n.qty === undefined ? '—' : n.qty }}</span>
            <span class="chip">操作人 {{ n.operatorName || n.operatorId || '—' }}</span>
            <span class="chip" v-if="n.status">状态 {{ n.status }}</span>
            <span class="chip" v-if="n.batchNo">批次 {{ n.batchNo }}</span>
            <span class="chip" v-if="n.skuName">SKU {{ n.skuName }}</span>
            <span class="chip" v-if="n.locationCode">库位 {{ n.locationCode }}</span>
          </div>
          <div class="muted" v-if="n.snTotal">SN {{ (n.snList || []).length }} / {{ n.snTotal }}：{{ (n.snList || []).join(', ') }}</div>
          <div class="muted" v-if="detailText(n)">明细：{{ detailText(n) }}</div>
        </el-timeline-item>
      </el-timeline>
      <div class="muted" v-else>暂无节点（该单据在当前时间窗内没有作业记录）</div>
    </el-card>

    <el-card v-if="!result.emptyReason" shadow="never" class="box">
      <div class="sub-head">节点明细（批次 / SN 可下钻：批次追溯与召回导出复用 V4.0 既有能力）</div>
      <el-table :data="result.nodes || []" size="mini" border v-loading="loading">
        <el-table-column prop="seq" label="#" width="50" class-name="num" />
        <el-table-column prop="nodeLabel" label="节点" width="110" />
        <el-table-column prop="nodeType" label="类型" width="130" />
        <el-table-column prop="occurredAt" label="发生时间" width="150" />
        <el-table-column prop="docNo" label="单据号" min-width="160" show-overflow-tooltip />
        <el-table-column prop="qty" label="数量" width="90" class-name="num" />
        <el-table-column prop="status" label="状态" width="100" />
        <el-table-column label="操作人" width="110">
          <template slot-scope="{ row }">{{ row.operatorName || row.operatorId || '—' }}</template>
        </el-table-column>
        <el-table-column label="批次 / SN" min-width="200">
          <template slot-scope="{ row }">
            <div v-if="row.batchNo">{{ row.batchNo }}</div>
            <div class="muted" v-if="row.snTotal">SN {{ (row.snList || []).length }} / {{ row.snTotal }}</div>
            <span class="muted" v-if="!row.batchNo">—</span>
          </template>
        </el-table-column>
        <el-table-column label="互通" width="150" class-name="no-print">
          <template slot-scope="{ row }">
            <el-button v-if="row.batchNo" size="mini" type="text" @click="doBatchTrace(row)">批次追溯</el-button>
            <el-button v-if="row.batchNo" size="mini" type="text" @click="doRecallExport(row)">召回导出</el-button>
            <span class="muted" v-if="!row.batchNo">—</span>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="sub-head">节点定义（口径由后端 /wms_inventory/v81/meta 下发）</div>
      <el-table :data="nodeDefs" size="mini" border>
        <el-table-column prop="seq" label="#" width="50" class-name="num" />
        <el-table-column prop="nodeType" label="节点类型" width="150" />
        <el-table-column prop="nodeLabel" label="节点" width="110" />
        <el-table-column prop="sourceTable" label="取数表" min-width="240" />
        <el-table-column prop="rule" label="判定条件" min-width="320" show-overflow-tooltip />
      </el-table>
    </el-card>

    <el-dialog title="批次追溯（复用 V4.0 正向追溯）" :visible.sync="batchDlg" width="960px">
      <div class="muted" v-if="batchTrace.caliber">口径：{{ batchTrace.caliber }}</div>
      <div class="muted">
        批次 {{ batchTrace.batchNo || '—' }} · 货主 {{ batchTrace.ownerId || '—' }} ·
        供应商：{{ (batchTrace.suppliers || []).join('；') || '—' }} ·
        客户：{{ (batchTrace.customers || []).join('；') || '—' }}
      </div>
      <el-table :data="batchTrace.nodes || []" size="mini" border max-height="420">
        <el-table-column prop="createdAt" label="时间" width="150" />
        <el-table-column prop="txnType" label="作业类型" width="110" />
        <el-table-column prop="docType" label="单据类型" width="90" />
        <el-table-column prop="docNo" label="单据号" min-width="150" show-overflow-tooltip />
        <el-table-column prop="docStatus" label="单据状态" width="110" />
        <el-table-column prop="qtyChange" label="变动数量" width="90" class-name="num" />
        <el-table-column prop="qtyAfter" label="变动后" width="90" class-name="num" />
        <el-table-column prop="batchNo" label="批次" width="130" />
      </el-table>
      <span slot="footer">
        <el-button size="small" @click="batchDlg = false">关闭</el-button>
        <el-button size="small" type="primary" @click="doRecallExport(currentNode)">导出召回清单</el-button>
      </span>
    </el-dialog>
  </div>
</template>

<script>
import { getV81TraceMeta, traceInbound, traceOutbound, traceBatchForward, downloadRecallExport } from './api'

const NODE_COLORS = {
  INBOUND_ORDER: '#409eff',
  RECEIPT: '#67c23a',
  PUTAWAY: '#e6a23c',
  TXN: '#909399',
  STOCK: '#f56c6c',
  OUTBOUND_ORDER: '#409eff',
  ALLOCATION: '#909399',
  PICK: '#67c23a',
  CHECK: '#e6a23c',
  PACKAGE: '#b88230',
  SHIPMENT: '#f56c6c'
}

const DETAIL_LABELS = {
  orderType: '单据类型',
  orderTypeCode: '单据类型',
  refNo: '外部单号',
  supplierId: '供应商',
  customerId: '客户',
  itemCount: '明细行数',
  expectedQty: '预计数量',
  orderQty: '订单数量',
  priority: '优先级',
  carrier: '承运商',
  trackingNo: '运单号',
  recordId: '记录ID',
  inventoryId: '库存ID',
  allocationId: '分配ID',
  fromLocationId: '来源库位',
  toLocationId: '目标库位',
  taskQty: '任务数量',
  doneQty: '完成数量',
  pickedQty: '已拣数量',
  txnType: '流水类型',
  qtyAfter: '变动后数量',
  allocatedQty: '已分配数量',
  lockedQty: '锁定数量',
  waveNo: '波次号',
  checker: '复核人',
  operator: '打包人',
  theoryWeight: '理论重量',
  actualWeight: '实测重量',
  vehicleNo: '车牌号',
  sealNo: '封签号',
  stagingLocation: '集货位',
  packageCount: '包裹数',
  totalWeight: '总重量',
  source: '取数来源',
  createdAt: '创建时间',
  remark: '备注'
}

export default {
  name: 'V81TraceIndex',
  data () {
    return {
      q: { orderType: 'INBOUND', orderNo: '', warehouseId: '', ownerId: '', windowDays: 90, maxNodes: 500 },
      result: {}, meta: {}, limits: { maxWindowDays: 180, maxNodesCap: 2000 }, warehouses: [], owners: [], loading: false,
      windowOptions: [30, 90, 180],
      batchDlg: false, batchTrace: {}, currentNode: {}
    }
  },
  computed: {
    orderLabel () {
      return this.q.orderType === 'INBOUND' ? '入库链路' : '出库链路'
    },
    nodeDefs () {
      const defs = this.meta.nodeDefinitions || {}
      return this.q.orderType === 'INBOUND' ? (defs.inbound || []) : (defs.outbound || [])
    }
  },
  created () {
    this.loadMeta()
  },
  methods: {
    async loadMeta () {
      try {
        const m = await getV81TraceMeta()
        this.meta = m || {}
        this.limits = Object.assign({ maxWindowDays: 180, maxNodesCap: 2000 }, (m && m.limits) || {})
        this.warehouses = (m && m.warehouses) || []
        this.owners = (m && m.owners) || []
        if (this.limits.defaultWindowDays) this.q.windowDays = this.limits.defaultWindowDays
        if (this.limits.defaultMaxNodes) this.q.maxNodes = this.limits.defaultMaxNodes
      } catch (e) { /* 错误提示由请求拦截器统一处理 */ }
    },
    onTypeChange () {
      this.result = {}
    },
    reset () {
      this.q.orderNo = ''
      this.q.warehouseId = ''
      this.q.ownerId = ''
      this.result = {}
    },
    async doTrace () {
      if (!this.q.orderNo) return this.$message.warning('请先输入单据号')
      const payload = {
        windowDays: this.q.windowDays,
        maxNodes: this.q.maxNodes
      }
      if (this.q.warehouseId) payload.warehouseId = this.q.warehouseId
      if (this.q.ownerId) payload.ownerId = this.q.ownerId
      this.loading = true
      try {
        if (this.q.orderType === 'INBOUND') {
          payload.inboundOrderNo = this.q.orderNo
          this.result = (await traceInbound(payload)) || {}
        } else {
          payload.outboundOrderNo = this.q.orderNo
          this.result = (await traceOutbound(payload)) || {}
        }
        if (this.result.nodeCount === 0 && !this.result.emptyReason) {
          this.$message.info('该单据在当前时间窗内没有链路节点')
        }
      } catch (e) { /* 错误提示由请求拦截器统一处理 */ }
      this.loading = false
    },
    async doBatchTrace (row) {
      this.currentNode = row
      const ownerId = this.result.ownerId || this.q.ownerId
      if (!ownerId) return this.$message.warning('缺少货主，无法复用批次追溯')
      try {
        this.batchTrace = (await traceBatchForward({ ownerId, batchNo: row.batchNo, skuId: row.skuId })) || {}
        this.batchDlg = true
      } catch (e) { /* ignore */ }
    },
    async doRecallExport (row) {
      const ownerId = this.result.ownerId || this.q.ownerId
      if (!ownerId || !row || !row.batchNo) return this.$message.warning('缺少货主或批次，无法导出召回清单')
      try {
        await downloadRecallExport(ownerId, row.batchNo, row.skuId)
        this.$message.success('召回清单已导出（复用 V4.0 trace 导出）')
      } catch (e) { /* ignore */ }
    },
    nodeColor (type) {
      return NODE_COLORS[type] || '#909399'
    },
    detailText (n) {
      const d = n && n.detail
      if (!d) return ''
      return Object.keys(d)
        .filter((k) => d[k] !== null && d[k] !== undefined && d[k] !== '' && k !== 'detailJson' && k !== 'itemJson')
        .map((k) => (DETAIL_LABELS[k] || k) + '=' + d[k])
        .join(' · ')
    },
    scopeText (v) {
      if (v === 'ALL') return '全部'
      if (!v) return '—'
      return Array.isArray(v) ? v.join(',') : String(v)
    }
  }
}
</script>

<style scoped>
.v81-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v81-head { margin-bottom: 14px; display: flex; justify-content: space-between; align-items: flex-start; }
.v81-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v81-head p { margin: 0; font-size: 12px; color: #64748b; line-height: 1.7; max-width: 900px; }
.kpis { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; margin-bottom: 14px; }
.kpi { background: #fff; border: 1px solid #edf0f6; border-radius: 8px; padding: 12px 14px; }
.kpi label { font-size: 12px; color: #94a3b8; }
.kpi b { display: block; font-size: 22px; margin-top: 6px; color: #1e293b; font-variant-numeric: tabular-nums; }
.kpi.hl b { color: #e1251b; }
.kpi small { color: #94a3b8; font-size: 11px; margin-left: 4px; font-weight: 400; }
.box { border-radius: 8px; margin-bottom: 12px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; line-height: 1.8; }
.sub-head { margin: 0 0 8px; font-size: 13px; color: #475569; font-weight: 600; }
.num { font-variant-numeric: tabular-nums; }
.node { display: flex; gap: 6px; align-items: center; flex-wrap: wrap; font-size: 12px; color: #334155; }
.chip { background: #f1f5f9; border-radius: 10px; padding: 1px 8px; font-size: 11px; color: #475569; }
.tag { background: #e2e8f0; border-radius: 50%; width: 20px; height: 20px; display: inline-flex; align-items: center; justify-content: center; font-size: 11px; color: #475569; }
</style>
