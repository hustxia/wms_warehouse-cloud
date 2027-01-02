<template>
  <div class="v71-page">
    <div class="v71-head">
      <div>
        <h2>V7.1 收货差异登记与闭环</h2>
        <p>F-03 实收≠预期即登记（OVER 超收 / SHORT 短收） · OPEN → HANDLED → CLOSED 处理闭环 · requestId 幂等重复登记不落双份 · 预期/实收/差异由后台按入库单明细回显，前端只读</p>
      </div>
      <div>
        <el-button size="small" type="primary" @click="openRegister">登记收货差异</el-button>
        <el-button size="small" @click="load">刷新</el-button>
      </div>
    </div>

    <div class="kpis">
      <div class="kpi hl"><label>差异总数</label><b>{{ total }}</b><small>按当前范围</small></div>
      <div class="kpi"><label>超收</label><b>{{ countByDirection('OVER') }}</b><small>实收 &gt; 预期</small></div>
      <div class="kpi"><label>短收</label><b>{{ countByDirection('SHORT') }}</b><small>实收 &lt; 预期</small></div>
      <div class="kpi"><label>未闭环</label><b>{{ openCount }}</b><small>OPEN + HANDLED</small></div>
    </div>

    <el-card shadow="never" class="box">
      <div class="bar">
        <el-input v-model="q.diffNo" size="small" clearable placeholder="差异单号" style="width: 180px" />
        <el-input v-model="q.orderNo" size="small" clearable placeholder="入库单号" style="width: 170px" />
        <el-select v-model="q.status" size="small" clearable placeholder="处理状态" style="width: 130px">
          <el-option v-for="o in statusOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select v-model="q.direction" size="small" clearable placeholder="差异方向" style="width: 120px">
          <el-option v-for="o in directionOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select v-model="q.warehouseId" size="small" clearable filterable placeholder="仓库" style="width: 170px">
          <el-option v-for="w in warehouses" :key="w.id" :label="w.warehouseName || w.id" :value="w.id" />
        </el-select>
        <el-button size="small" type="primary" @click="load">查询</el-button>
        <el-button size="small" @click="reset">重置</el-button>
      </div>
      <el-table :data="records" size="mini" border v-loading="loading">
        <el-table-column prop="diffNo" label="差异单号" min-width="180" />
        <el-table-column prop="orderNo" label="入库单号" min-width="160" />
        <el-table-column prop="lineNo" label="行" width="55" />
        <el-table-column prop="skuId" label="SKU" min-width="150" />
        <el-table-column prop="expectedQty" label="预期数量" width="100" class-name="num" />
        <el-table-column prop="receivedQty" label="实收数量" width="100" class-name="num" />
        <el-table-column label="差异量" width="95" class-name="num">
          <template slot-scope="{ row }">{{ row.diffQty }}</template>
        </el-table-column>
        <el-table-column label="方向" width="90">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(DIFF_DIRECTIONS, row.direction)">{{ labelOf(DIFF_DIRECTIONS, row.direction) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="处理状态" width="100">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(DIFF_STATUSES, row.status)">{{ labelOf(DIFF_STATUSES, row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="handlerBy" label="处理人" width="100">
          <template slot-scope="{ row }">{{ row.handlerBy || '—' }}</template>
        </el-table-column>
        <el-table-column prop="handleRemark" label="处理说明" min-width="220" show-overflow-tooltip>
          <template slot-scope="{ row }">{{ row.handleRemark || '—' }}</template>
        </el-table-column>
        <el-table-column prop="handledAt" label="处理时间" min-width="160">
          <template slot-scope="{ row }">{{ row.handledAt || '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="150">
          <template slot-scope="{ row }">
            <el-button v-if="row.status !== 'CLOSED'" size="mini" type="text" @click="openHandle(row)">处理/闭环</el-button>
            <span v-else class="muted">已闭环</span>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager">
        <el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize"
          @current-change="p => { q.pageNum = p; load() }" />
      </div>
    </el-card>

    <el-dialog title="收货差异登记" :visible.sync="regVisible" width="640px">
      <el-form size="small" label-width="120px">
        <el-form-item label="入库单">
          <el-select v-model="reg.orderId" filterable clearable placeholder="选择入库单" style="width: 100%" @change="loadOrderItems">
            <el-option v-for="o in orders" :key="o.id" :label="o.orderNo + ' / ' + o.status" :value="o.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="入库单明细">
          <el-select v-model="reg.itemId" filterable clearable placeholder="选择明细行" style="width: 100%" @change="onItemChange">
            <el-option v-for="it in items" :key="it.id" :label="'行' + it.lineNo + ' / ' + (it.skuName || it.skuId) + ' / 预期 ' + it.expectedQty + ' / 已收 ' + it.receivedQty" :value="it.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="预期数量">
          <!-- 业务字段双层只读：后端只回显不接收改写，前端禁用输入 -->
          <el-input :value="reg.expectedQty" disabled />
        </el-form-item>
        <el-form-item label="实收数量">
          <el-input :value="reg.receivedQty" disabled />
        </el-form-item>
        <el-form-item label="差异量 / 方向">
          <el-input :value="reg.diffText" disabled />
        </el-form-item>
        <el-form-item label="登记说明">
          <el-input v-model="reg.remark" type="textarea" :rows="2" placeholder="差异登记说明" />
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="regVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="saving" @click="submitRegister">登记差异</el-button>
      </div>
    </el-dialog>

    <el-dialog title="差异处理与闭环" :visible.sync="handleVisible" width="560px">
      <el-form size="small" label-width="110px" v-if="current">
        <el-form-item label="差异单号"><el-input :value="current.diffNo" disabled /></el-form-item>
        <el-form-item label="预期/实收/差异">
          <el-input :value="current.expectedQty + ' / ' + current.receivedQty + ' / ' + current.diffQty" disabled />
        </el-form-item>
        <el-form-item label="当前状态">
          <el-tag size="mini" :type="typeOf(DIFF_STATUSES, current.status)">{{ labelOf(DIFF_STATUSES, current.status) }}</el-tag>
        </el-form-item>
        <el-form-item label="目标状态">
          <el-select v-model="handle.status" style="width: 100%">
            <el-option v-for="s in nextStatuses" :key="s" :label="labelOf(DIFF_STATUSES, s)" :value="s" />
          </el-select>
        </el-form-item>
        <el-form-item label="处理说明">
          <el-input v-model="handle.handleRemark" type="textarea" :rows="3" placeholder="必填：处理动作与依据" />
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="handleVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="saving" @click="submitHandle">提交处理</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  DIFF_DIRECTIONS, DIFF_STATUSES, DIFF_TRANSITIONS,
  labelOf, typeOf, optionOf,
  v71Meta, diffPage, diffRegister, diffHandle, inboundOrderChildren
} from './api'

export default {
  name: 'V71ReceiveDiff',
  data() {
    return {
      DIFF_DIRECTIONS,
      DIFF_STATUSES,
      q: { diffNo: '', orderNo: '', status: '', direction: '', warehouseId: '', pageNum: 1, pageSize: 20 },
      records: [],
      total: 0,
      loading: false,
      warehouses: [],
      orders: [],
      items: [],
      regVisible: false,
      reg: { orderId: '', itemId: '', expectedQty: '', receivedQty: '', diffText: '' },
      handleVisible: false,
      current: null,
      handle: { status: 'HANDLED', handleRemark: '' },
      saving: false
    }
  },
  computed: {
    statusOptions() { return optionOf(DIFF_STATUSES) },
    directionOptions() { return optionOf(DIFF_DIRECTIONS) },
    nextStatuses() {
      if (!this.current) return []
      return (DIFF_TRANSITIONS[this.current.status] || [])
    },
    openCount() {
      return this.records.filter(r => r.status !== 'CLOSED').length
    }
  },
  created() {
    this.init()
  },
  methods: {
    labelOf,
    typeOf,
    countByDirection(d) {
      return this.records.filter(r => r.direction === d).length
    },
    async init() {
      const meta = await v71Meta()
      this.warehouses = meta.warehouses || []
      this.orders = meta.inboundOrders || []
      await this.load()
    },
    async load() {
      this.loading = true
      try {
        const data = await diffPage(this.q)
        this.records = data.records || []
        this.total = data.total || 0
      } finally {
        this.loading = false
      }
    },
    reset() {
      this.q = { diffNo: '', orderNo: '', status: '', direction: '', warehouseId: '', pageNum: 1, pageSize: 20 }
      this.load()
    },
    openRegister() {
      this.reg = { orderId: '', itemId: '', expectedQty: '', receivedQty: '', diffText: '' }
      this.items = []
      this.regVisible = true
    },
    async loadOrderItems(orderId) {
      this.items = []
      this.reg.itemId = ''
      this.reg.expectedQty = ''
      this.reg.receivedQty = ''
      this.reg.diffText = ''
      if (!orderId) return
      const data = await inboundOrderChildren(orderId)
      this.items = data.items || []
    },
    onItemChange(itemId) {
      const it = this.items.find(x => String(x.id) === String(itemId))
      if (!it) {
        this.reg.expectedQty = ''
        this.reg.receivedQty = ''
        this.reg.diffText = ''
        return
      }
      // 预期/实收/差异全部取后端回显，前端不可改写
      const expected = Number(it.expectedQty)
      const received = Number(it.receivedQty)
      const diff = received - expected
      this.reg.expectedQty = it.expectedQty
      this.reg.receivedQty = it.receivedQty
      this.reg.diffText = diff === 0 ? '无差异（无需登记）' : (Math.abs(diff) + ' / ' + (diff > 0 ? '超收' : '短收'))
    },
    async submitRegister() {
      if (!this.reg.itemId) {
        this.$message.warning('请先选择入库单明细')
        return
      }
      this.saving = true
      try {
        const out = await diffRegister({ itemId: this.reg.itemId, remark: this.reg.remark })
        this.$message.success(out.replayed ? '重复请求已回放（未重复登记）' : '差异已登记：' + out.diffNo)
        this.regVisible = false
        await this.load()
      } finally {
        this.saving = false
      }
    },
    openHandle(row) {
      this.current = row
      this.handle = { status: (DIFF_TRANSITIONS[row.status] || ['CLOSED'])[0], handleRemark: '' }
      this.handleVisible = true
    },
    async submitHandle() {
      if (!this.handle.handleRemark) {
        this.$message.warning('请填写处理说明')
        return
      }
      this.saving = true
      try {
        await diffHandle({ diffId: this.current.id, status: this.handle.status, handleRemark: this.handle.handleRemark })
        this.$message.success('差异已' + labelOf(DIFF_STATUSES, this.handle.status))
        this.handleVisible = false
        await this.load()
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
.kpis { display: grid; grid-template-columns: repeat(4, 1fr); gap: 10px; margin-bottom: 12px; }
.kpi { background: #fff; border: 1px solid #ebeef5; border-radius: 4px; padding: 10px 12px; }
.kpi.hl { border-color: #409eff; }
.kpi label { display: block; color: #909399; font-size: 12px; }
.kpi b { font-size: 20px; }
.kpi small { color: #c0c4cc; }
.box { margin-bottom: 12px; }
.bar { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 10px; align-items: center; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.muted { color: #909399; font-size: 12px; }
</style>
