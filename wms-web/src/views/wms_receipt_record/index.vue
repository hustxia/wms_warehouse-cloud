<template>
  <div class="app-container">
    <!-- <gen:begin key="vue-template"> -->
    <!-- 页头：一眼看清「我在哪个页面、这页能干什么」 -->
    <div class="page-head">
      <div class="page-head__main">
        <h2 class="page-title">收货记录表</h2>
        <p class="page-desc">维护收货记录表数据，可按条件筛选、编辑与导出</p>
      </div>
      <div class="page-head__meta">
        <span class="meta-pill">{{ total }} 条记录</span>
      </div>
    </div>
    <!-- 列表 -->
    <el-card shadow="never" class="table-card">
      <div slot="header" class="card-header">
        <div class="card-title">
          <span class="title">收货记录表</span>
          <span class="subtitle">共 {{ total }} 条</span>
        </div>
        <div class="card-actions">
          <el-button v-hasPermi="['wms_warehouse_wms_receipt_record:add']" type="primary" icon="el-icon-plus" size="small" @click="openDialog()">新增收货记录表</el-button>
          <el-button icon="el-icon-download" size="small" @click="handleExport">导出</el-button>
          <biz-a4-print title="收货记录单" :rows="list" :columns="printColumns"
            :meta="() => ['共 ' + total + ' 条记录', '收货时间由后台自动记录']" />
        </div>
      </div>

      <el-table
        v-loading="loading"
        :data="list"
        class="data-table"
        stripe
        header-cell-class-name="table-head-cell"
        empty-text="暂无数据"
      >
        <el-table-column prop="id" label="ID" width="180" />
        <el-table-column prop="orderNo" label="入库单" min-width="150" show-overflow-tooltip :formatter="fmtOrder" />
        <el-table-column label="入库单明细" min-width="180" show-overflow-tooltip :formatter="fmtItem" />
        <el-table-column prop="skuName" label="SKU" width="124" align="right" show-overflow-tooltip />
        <el-table-column prop="batchNo" label="批次号" min-width="140" show-overflow-tooltip />
        <el-table-column prop="receivedQty" label="收货数量" width="110" align="right" show-overflow-tooltip />
        <el-table-column prop="locationCode" label="暂存库位" width="110" align="right" show-overflow-tooltip />
        <el-table-column prop="operatorId" label="操作人" width="110" align="right" show-overflow-tooltip />
        <el-table-column prop="receivedAt" label="收货时间" width="170" align="center" show-overflow-tooltip />
        <el-table-column prop="updateTime" label="更新时间" width="170" align="center" />
        <el-table-column label="操作" width="216" fixed="right" align="center">
          <template slot-scope="{ row }">
            <el-button type="text" @click="openDetail(row)">详情</el-button>
            <el-button v-hasPermi="['wms_warehouse_wms_receipt_record:edit']" type="text" @click="openDialog(row)">编辑</el-button>
            <el-button v-hasPermi="['wms_warehouse_wms_receipt_record:remove']" type="text" class="danger-btn" @click="handleDelete(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-pagination
        class="pagination"
        background
        layout="total, sizes, prev, pager, next, jumper"
        :total="total"
        :page-sizes="[10, 20, 50]"
        :page-size="query.size"
        :current-page.sync="query.page"
        @size-change="handleSizeChange"
        @current-change="fetchList"
      />
    </el-card>

    <!-- 新增/编辑弹窗 -->
    <el-dialog :title="form.id ? '编辑收货记录表' : '新增收货记录表'" :visible.sync="dialogVisible" width="760px" top="6vh" class="form-dialog">
      <el-form ref="form" :model="form" :rules="rules" label-width="96px">
        <el-row :gutter="20">
          <el-col :span="12">
        <el-form-item label="入库单" prop="orderId">
          <el-select v-model="form.orderId" filterable clearable placeholder="请选择入库单" style="width: 100%" @change="onOrderChange">
            <el-option v-for="o in orderOptions" :key="o.id" :label="o.orderNo || o.id" :value="String(o.id)" />
          </el-select>
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="入库单明细" prop="itemId">
          <el-select v-model="form.itemId" filterable clearable placeholder="请先选择入库单" style="width: 100%" @change="onItemChange">
            <el-option v-for="it in itemOptions" :key="it.id"
              :label="`#${it.lineNo || '-'} ${it.skuName || it.skuId || ''} ${it.batchNo || ''}（预期 ${it.expectedQty || 0}）`"
              :value="String(it.id)" />
          </el-select>
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="SKU" prop="skuId">
          <ref-select v-model="form.skuId" kind="skus" />
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="批次号" prop="batchNo">
          <el-input v-model="form.batchNo" placeholder="请输入批次号" />
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="收货数量" prop="receivedQty">
          <el-input-number v-model="form.receivedQty" controls-position="right" style="width: 100%" />
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="暂存库位" prop="locationId">
          <ref-select v-model="form.locationId" kind="locations" />
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="操作人" prop="operatorId">
          <ref-select v-model="form.operatorId" kind="users" />
        </el-form-item>
          </el-col>
        </el-row>
        <el-alert title="收货时间由后台自动记录，无需填写" type="info" :closable="false" show-icon />
      </el-form>


      <div slot="footer">
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitForm">确定</el-button>
      </div>
    </el-dialog>

    <!-- 详情抽屉（只读）。主子表：宽抽屉 + el-tabs，tab1 主表字段，tab2..N 每张明细一张只读表；
         数据复用 /with-children 一次拉全，不逐 tab 发请求 -->
    <el-drawer title="收货记录详情" :visible.sync="detailVisible" size="680px">
      <el-tabs v-model="detailTab" type="card" class="detail-tabs">
        <el-tab-pane label="收货记录" name="record">
          <div class="detail-body">
            <div class="detail-row"><span class="detail-label">ID</span><span class="detail-value">{{ detail.id }}</span></div>
            <div class="detail-row"><span class="detail-label">入库单</span><span class="detail-value">{{ detail.orderNo || detail.orderId }}</span></div>
            <div class="detail-row"><span class="detail-label">入库单明细</span><span class="detail-value">{{ fmtItem(detail) }}</span></div>
            <div class="detail-row"><span class="detail-label">SKU</span><span class="detail-value">{{ detail.skuName || detail.skuId }}</span></div>
            <div class="detail-row"><span class="detail-label">批次号</span><span class="detail-value">{{ detail.batchNo }}</span></div>
            <div class="detail-row"><span class="detail-label">收货数量</span><span class="detail-value">{{ detail.receivedQty }}</span></div>
            <div class="detail-row"><span class="detail-label">暂存库位</span><span class="detail-value">{{ detail.locationCode || detail.locationId }}</span></div>
            <div class="detail-row"><span class="detail-label">操作人</span><span class="detail-value">{{ detail.operatorId }}</span></div>
            <div class="detail-row"><span class="detail-label">收货时间</span><span class="detail-value">{{ detail.receivedAt }}</span></div>
            <div class="detail-row"><span class="detail-label">创建时间</span><span class="detail-value">{{ detail.createTime }}</span></div>
            <div class="detail-row"><span class="detail-label">更新时间</span><span class="detail-value">{{ detail.updateTime }}</span></div>
          </div>
        </el-tab-pane>
        <el-tab-pane label="入库单" name="order">
          <div class="detail-body">
            <div class="detail-row"><span class="detail-label">入库单ID</span><span class="detail-value">{{ detail.orderId }}</span></div>
            <div class="detail-row"><span class="detail-label">入库单号</span><span class="detail-value">{{ detail.orderNo }}</span></div>
            <div class="detail-row"><span class="detail-label">单据类型</span><span class="detail-value">{{ detail.orderType || '-' }}</span></div>
            <div class="detail-row"><span class="detail-label">单据状态</span><span class="detail-value">{{ detail.orderStatus || '-' }}</span></div>
          </div>
        </el-tab-pane>
        <el-tab-pane label="入库明细" name="item">
          <div class="detail-body">
            <div class="detail-row"><span class="detail-label">明细ID</span><span class="detail-value">{{ detail.itemId }}</span></div>
            <div class="detail-row"><span class="detail-label">行号</span><span class="detail-value">{{ detail.itemLineNo || '-' }}</span></div>
            <div class="detail-row"><span class="detail-label">SKU</span><span class="detail-value">{{ detail.itemSkuName || '-' }}</span></div>
            <div class="detail-row"><span class="detail-label">批次号</span><span class="detail-value">{{ detail.itemBatchNo || '-' }}</span></div>
            <div class="detail-row"><span class="detail-label">预期数量</span><span class="detail-value">{{ detail.itemExpectedQty || '-' }}</span></div>
            <div class="detail-row"><span class="detail-label">实收数量</span><span class="detail-value">{{ detail.itemReceivedQty || '-' }}</span></div>
            <div class="detail-row"><span class="detail-label">明细状态</span><span class="detail-value">{{ detail.itemStatus || '-' }}</span></div>
          </div>
        </el-tab-pane>
      </el-tabs>
    </el-drawer>

    <!-- <gen:end key="vue-template"> -->
  </div>
</template>

<script>
import {
  getWmsReceiptRecordList,
  exportWmsReceiptRecord,
  createWmsReceiptRecord,
  updateWmsReceiptRecord,
  deleteWmsReceiptRecord
} from '@/api/wms_receipt_record'
import { getWmsInboundOrderList } from '@/api/wms_inbound_order'
import { getWmsInboundOrderItemList } from '@/api/wms_inbound_order_item'
import BizA4Print from '@/components/biz/BizA4Print.vue'

const defaultForm = () => ({
  id: undefined,
  orderId: undefined,
  itemId: undefined,
  skuId: undefined,
  batchNo: '',
  receivedQty: undefined,
  locationId: undefined,
  operatorId: undefined,
  receivedAt: undefined,
})

export default {
  name: 'WmsReceiptRecord',
  components: { BizA4Print },
  data() {
    return {
      printColumns: [
        { label: '入库单', formatter: r => this.fmtOrder(r) },
        { label: '入库单明细', formatter: r => this.fmtItem(r) },
        { label: 'SKU', prop: 'skuName' },
        { label: '批次号', prop: 'batchNo' },
        { label: '收货数量', prop: 'receivedQty', align: 'right' },
        { label: '暂存库位', prop: 'locationCode' },
        { label: '收货时间', prop: 'receivedAt', align: 'center' }
      ],
      // <gen:begin key="vue-data">
      loading: false,
      list: [],
      total: 0,
      query: { page: 1, size: 10 },
      dialogVisible: false,
      submitting: false,
      detailVisible: false,
      detailTab: 'record',
      detail: {},
      orderOptions: [],
      itemOptions: [],
      rules: {
        orderId: [{ required: true, message: '请选择入库单', trigger: 'change' }],
        itemId: [{ required: true, message: '请选择入库单明细', trigger: 'change' }],
        skuId: [{ required: true, message: '请选择', trigger: 'change' }],
        batchNo: [{ required: true, message: '请输入批次号', trigger: 'blur' }, { max: 64, message: '批次号长度不能超过64个字符', trigger: 'blur' }],
        receivedQty: [{ required: true, message: '请输入收货数量', trigger: 'blur' }],
      },
      form: defaultForm()
      // <gen:end key="vue-data">
    }
  },
  created() {
    this.fetchList()
  },
  methods: {
    // <gen:begin key="vue-methods">
    async fetchList() {
      this.loading = true
      try {
        const res = await getWmsReceiptRecordList(this.query)
        this.list = res.data.list || []
        this.total = res.data.total || 0
      } catch (e) {
        this.list = []
        this.total = 0
      } finally {
        this.loading = false
      }
    },
    handleSearch() {
      this.query.page = 1
      this.fetchList()
    },
    handleReset() {
      this.query = { page: 1, size: this.query.size }
      this.fetchList()
    },
    handleSizeChange(size) {
      this.query.size = size
      this.query.page = 1
      this.fetchList()
    },
    fmtOrder (r) { return r.orderNo || r.orderId || '-' },
    fmtItem (r) {
      if (!r) return '-'
      if (r.itemLineNo || r.itemSkuName) {
        return `#${r.itemLineNo || '-'} ${r.itemSkuName || ''}`.trim()
      }
      return r.itemId || '-'
    },
    openDetail(row) {
      this.detail = row || {}
      this.detailTab = 'record'
      this.detailVisible = true
    },
    async loadOrders () {
      try {
        const r = await getWmsInboundOrderList({ page: 1, size: 200 })
        this.orderOptions = (r.data && r.data.list) || []
      } catch (e) { this.orderOptions = [] }
    },
    async loadItems (orderId) {
      if (!orderId) { this.itemOptions = []; return }
      try {
        const r = await getWmsInboundOrderItemList({ page: 1, size: 200, orderId })
        const all = (r.data && r.data.list) || []
        this.itemOptions = all.filter(it => String(it.orderId) === String(orderId))
      } catch (e) { this.itemOptions = [] }
    },
    onOrderChange (orderId) {
      this.form.itemId = undefined
      this.form.skuId = undefined
      this.form.batchNo = ''
      this.loadItems(orderId)
    },
    onItemChange (itemId) {
      const it = this.itemOptions.find(x => String(x.id) === String(itemId))
      if (!it) return
      this.form.skuId = it.skuId ? String(it.skuId) : undefined
      this.form.batchNo = it.batchNo || ''
      this.form.receivedQty = it.expectedQty
    },
    async openDialog(row) {
      this.form = row ? { ...defaultForm(), ...row,
        orderId: row.orderId != null ? String(row.orderId) : undefined,
        itemId: row.itemId != null ? String(row.itemId) : undefined,
        skuId: row.skuId != null ? String(row.skuId) : undefined } : defaultForm()
      this.dialogVisible = true
      await this.loadOrders()
      await this.loadItems(this.form.orderId)
      this.$nextTick(() => {
        if (this.$refs.form) this.$refs.form.clearValidate()
      })
    },
    async submitForm() {
      const valid = await this.$refs.form.validate().catch(() => false)
      if (!valid) return
      this.submitting = true
      try {
        if (this.form.id) {
          await updateWmsReceiptRecord(this.form.id, this.form)
        } else {
          await createWmsReceiptRecord(this.form)
        }
        this.$message.success(this.form.id ? '更新成功' : '创建成功')
        this.dialogVisible = false
        this.fetchList()
      } catch (e) { /* 拦截器已提示 */ } finally {
        this.submitting = false
      }
    },
    handleDelete(row) {
      this.$confirm(`确定删除该收货记录表吗？`, '提示', { type: 'warning' })
        .then(async () => {
          await deleteWmsReceiptRecord(row.id)
          this.$message.success('删除成功')
          if (this.list.length === 1 && this.query.page > 1) this.query.page--
          this.fetchList()
        })
        .catch(() => {})
    },
    async handleExport() {
      try {
        const res = await exportWmsReceiptRecord(this.query)
        const blob = new Blob([res.data], { type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' })
        const url = window.URL.createObjectURL(blob)
        const a = document.createElement('a')
        a.href = url
        a.download = '收货记录表.xlsx'
        a.click()
        window.URL.revokeObjectURL(url)
      } catch (e) { /* 拦截器已提示 */ }
    }
    // <gen:end key="vue-methods">
    // ===== 以下为手写区：自定义方法写在这里，重新生成不会被覆盖 =====
  }
}
</script>

<style scoped>
/* <gen:begin key="vue-style"> */
.app-container {
  padding: 0;
  background: transparent;
}

/* ===== 页头 ===== */
.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 16px;
}

.page-title {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
  color: #111827;
  letter-spacing: 0.2px;
}

.page-desc {
  margin: 6px 0 0;
  font-size: 12px;
  color: #8a94a6;
}

.page-head__meta {
  display: flex;
  align-items: center;
  gap: 8px;
  padding-top: 4px;
}

.meta-pill {
  padding: 4px 12px;
  border-radius: 20px;
  background: #eef2ff;
  color: #4d7cfe;
  font-size: 12px;
  font-weight: 500;
}

/* ===== 卡片 ===== */
.filter-card,
.table-card {
  border: none;
  border-radius: 12px;
  box-shadow: 0 1px 2px rgba(16, 24, 40, 0.04), 0 6px 20px rgba(16, 24, 40, 0.05);
}

.filter-card {
  margin-bottom: 16px;
}

.filter-card >>> .el-card__body {
  padding: 18px 18px 4px;
}

.filter-card >>> .el-form-item {
  margin-right: 16px;
  margin-bottom: 14px;
}

.filter-card >>> .el-form-item__label {
  color: #5a6478;
  font-size: 13px;
}

.table-card >>> .el-card__header {
  padding: 16px 18px;
  border-bottom: 1px solid #eef1f7;
}

.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.card-title {
  display: flex;
  align-items: baseline;
}

.card-title .title {
  font-size: 15px;
  font-weight: 600;
  color: #111827;
}

.card-title .subtitle {
  margin-left: 10px;
  font-size: 12px;
  color: #909399;
}

.card-actions >>> .el-button + .el-button {
  margin-left: 8px;
}

/* ===== 表格 ===== */
.data-table >>> .table-head-cell {
  background: #f7f9fc !important;
  color: #5c6270;
  font-weight: 600;
}

.data-table >>> td {
  padding: 11px 0;
}

.data-table >>> .el-table__row:hover > td {
  background: #f5f9ff;
}

.data-table >>> .el-button--text {
  padding: 4px 6px;
}

/* ===== 分页 ===== */
.pagination {
  margin-top: 18px;
  text-align: right;
}

.danger-btn {
  color: #f56c6c;
}

.child-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 8px;
}

.child-tip {
  color: #909399;
  font-size: 12px;
}

.import-summary {
  margin-bottom: 8px;
}

.import-tpl-tip {
  margin-bottom: 10px;
  padding: 8px 12px;
  background: #f5f7fa;
  border-radius: 4px;
  font-size: 12px;
  line-height: 1.7;
  color: #606266;
}

.import-summary .ok {
  color: #67c23a;
}

.import-summary .bad {
  color: #f56c6c;
}

.import-fail-box {
  max-height: 200px;
  overflow: auto;
  padding: 8px;
  background: #fdf6ec;
  border-radius: 4px;
}

.import-fail-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 4px;
  font-weight: 600;
}

.import-fail {
  color: #f56c6c;
  font-size: 12px;
  line-height: 20px;
}

.import-fail-more {
  color: #909399;
  font-size: 12px;
}

.child-table {
  margin-bottom: 8px;
}

.detail-body {
  padding: 0 20px;
}

.detail-row {
  display: flex;
  padding: 8px 0;
  border-bottom: 1px solid #ebeef5;
  font-size: 13px;
}

.detail-label {
  width: 110px;
  color: #909399;
  flex-shrink: 0;
}

.detail-value {
  color: #303133;
  word-break: break-all;
}

.import-result {
  margin-top: 12px;
  font-size: 13px;
}

.import-fail {
  color: #f56c6c;
}
</style>
/* <gen:end key="vue-style"> */