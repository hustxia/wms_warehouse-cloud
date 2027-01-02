<template>
  <div class="v71-page">
    <div class="v71-head">
      <div>
        <h2>V7.1 上架执行与覆盖留痕</h2>
        <p>F-04 允许覆盖建议库位，但必须填写覆盖原因（缺失直接拒绝） · 任务号 / 建议库位 / 实际库位 / 原因 / 操作人 全量留痕 · 库存数量仍由入库域既有上架链路经 InventoryCoreService 变更</p>
      </div>
      <div>
        <el-button size="small" @click="load">刷新留痕</el-button>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <div class="sub-head">上架执行（覆盖必须给原因）</div>
      <el-form size="small" label-width="120px">
        <el-row :gutter="12">
          <el-col :span="8">
            <el-form-item label="入库单">
              <el-select v-model="run.orderId" filterable clearable placeholder="选择入库单" style="width: 100%" @change="loadOrderItems">
                <el-option v-for="o in orders" :key="o.id" :label="o.orderNo + ' / ' + o.status" :value="o.id" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="入库单明细">
              <el-select v-model="run.itemId" filterable clearable placeholder="选择明细行" style="width: 100%" @change="onItemChange">
                <el-option v-for="it in items" :key="it.id" :label="'行' + it.lineNo + ' / ' + (it.skuName || it.skuId) + ' / 已收 ' + it.receivedQty + ' / 已上架 ' + it.putawayQty" :value="it.id" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="建议库位">
              <!-- 建议库位是后端回显的业务字段：前端只读，实际库位才允许覆盖 -->
              <el-input :value="run.suggestedText" disabled />
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="8">
            <el-form-item label="实际上架库位">
              <el-select v-model="run.actualLocationId" filterable clearable placeholder="选择实际库位" style="width: 100%">
                <el-option v-for="l in locations" :key="l.id" :label="l.label || l.locationCode" :value="l.id" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="上架数量">
              <el-input v-model="run.qty" placeholder="默认取剩余可上架数量" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="是否覆盖">
              <el-tag size="mini" :type="overridden ? 'danger' : 'success'">{{ overridden ? '覆盖建议库位（必须填原因）' : '按建议库位上架' }}</el-tag>
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="覆盖原因">
          <el-input v-model="run.overrideReason" type="textarea" :rows="2"
            :placeholder="overridden ? '必填：建议库位不可用的具体原因（缺失将被后端直接拒绝）' : '按建议库位上架时可留空'" />
        </el-form-item>
        <el-form-item label="">
          <el-button size="small" type="primary" :loading="running" @click="doExecute">执行上架</el-button>
          <span class="muted" style="margin-left: 8px">执行成功后落覆盖留痕；requestId 幂等，重试不会重复加库存</span>
        </el-form-item>
      </el-form>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="sub-head">覆盖留痕（只读台账）</div>
      <div class="bar">
        <el-input v-model="q.logNo" size="small" clearable placeholder="留痕号" style="width: 170px" />
        <el-input v-model="q.taskNo" size="small" clearable placeholder="任务号" style="width: 170px" />
        <el-input v-model="q.orderNo" size="small" clearable placeholder="入库单号" style="width: 165px" />
        <el-input v-model="q.operator" size="small" clearable placeholder="操作人" style="width: 140px" />
        <el-button size="small" type="primary" @click="load">查询</el-button>
        <el-button size="small" @click="reset">重置</el-button>
      </div>
      <el-table :data="records" size="mini" border v-loading="loading">
        <el-table-column prop="logNo" label="留痕号" min-width="180" />
        <el-table-column prop="taskNo" label="任务号" min-width="170">
          <template slot-scope="{ row }">{{ row.taskNo || '—' }}</template>
        </el-table-column>
        <el-table-column prop="orderNo" label="入库单号" min-width="160" />
        <el-table-column prop="lineNo" label="行" width="55">
          <template slot-scope="{ row }">{{ row.lineNo || '—' }}</template>
        </el-table-column>
        <el-table-column prop="skuId" label="SKU" min-width="140" />
        <el-table-column prop="qty" label="上架数量" width="95" class-name="num" />
        <el-table-column prop="suggestedLocationId" label="建议库位" min-width="140">
          <template slot-scope="{ row }">{{ locationText(row.suggestedLocationId) }}</template>
        </el-table-column>
        <el-table-column prop="actualLocationId" label="实际库位" min-width="140">
          <template slot-scope="{ row }">{{ locationText(row.actualLocationId) }}</template>
        </el-table-column>
        <el-table-column label="是否覆盖" width="95">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="row.suggestedLocationId && String(row.suggestedLocationId) !== String(row.actualLocationId) ? 'danger' : 'success'">
              {{ row.suggestedLocationId && String(row.suggestedLocationId) !== String(row.actualLocationId) ? '已覆盖' : '按建议' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="overrideReason" label="覆盖原因" min-width="220" show-overflow-tooltip />
        <el-table-column prop="operator" label="操作人" width="100" />
        <el-table-column prop="operatedAt" label="执行时间" min-width="160" />
      </el-table>
      <div class="pager">
        <el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize"
          @current-change="p => { q.pageNum = p; load() }" />
      </div>
    </el-card>
  </div>
</template>

<script>
import { labelOf, v71Meta, overrideExecute, overridePage, inboundOrderChildren, refOptions } from './api'

export default {
  name: 'V71PutawayOverride',
  data() {
    return {
      orders: [],
      items: [],
      locations: [],
      run: { orderId: '', itemId: '', suggestedText: '', actualLocationId: '', qty: '', overrideReason: '' },
      running: false,
      q: { logNo: '', taskNo: '', orderNo: '', operator: '', pageNum: 1, pageSize: 20 },
      records: [],
      total: 0,
      loading: false
    }
  },
  computed: {
    currentItem() {
      return this.items.find(x => String(x.id) === String(this.run.itemId)) || null
    },
    overridden() {
      const it = this.currentItem
      if (!it || !it.locationId) return false
      return !!this.run.actualLocationId && String(it.locationId) !== String(this.run.actualLocationId)
    }
  },
  created() {
    this.init()
  },
  methods: {
    labelOf,
    locationText(id) {
      if (!id) return '无建议'
      const l = this.locations.find(x => String(x.id) === String(id))
      return l ? (l.label || l.locationCode || id) : id
    },
    async init() {
      const [meta, opts] = await Promise.all([v71Meta(), refOptions()])
      this.orders = meta.inboundOrders || []
      this.locations = opts.locations || []
      await this.load()
    },
    async loadOrderItems(orderId) {
      this.items = []
      this.run.itemId = ''
      this.run.suggestedText = ''
      this.run.actualLocationId = ''
      this.run.qty = ''
      if (!orderId) return
      const data = await inboundOrderChildren(orderId)
      this.items = data.items || []
    },
    onItemChange(itemId) {
      const it = this.items.find(x => String(x.id) === String(itemId))
      if (!it) {
        this.run.suggestedText = ''
        return
      }
      this.run.suggestedText = it.locationCode || (it.locationId ? String(it.locationId) : '明细未维护建议库位')
      const remain = Number(it.receivedQty || 0) - Number(it.putawayQty || 0)
      this.run.qty = remain > 0 ? String(remain) : ''
    },
    async doExecute() {
      if (!this.run.itemId) {
        this.$message.warning('请先选择入库单明细')
        return
      }
      if (!this.run.actualLocationId) {
        this.$message.warning('请选择实际上架库位')
        return
      }
      if (this.overridden && !this.run.overrideReason) {
        this.$message.warning('覆盖建议库位必须填写覆盖原因')
        return
      }
      this.running = true
      try {
        const out = await overrideExecute({
          itemId: this.run.itemId,
          actualLocationId: this.run.actualLocationId,
          qty: this.run.qty || undefined,
          overrideReason: this.run.overrideReason
        })
        this.$message.success(out.replayed ? '重复请求已回放（未重复上架）' : '上架执行完成，已落覆盖留痕：' + out.logNo)
        await this.loadOrderItems(this.run.orderId)
        await this.load()
      } finally {
        this.running = false
      }
    },
    async load() {
      this.loading = true
      try {
        const data = await overridePage(this.q)
        this.records = data.records || []
        this.total = data.total || 0
      } finally {
        this.loading = false
      }
    },
    reset() {
      this.q = { logNo: '', taskNo: '', orderNo: '', operator: '', pageNum: 1, pageSize: 20 }
      this.load()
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
.sub-head { font-weight: 600; margin-bottom: 10px; font-size: 13px; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.muted { color: #909399; font-size: 12px; }
</style>
