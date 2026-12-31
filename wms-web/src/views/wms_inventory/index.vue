<template>
  <div class="app-container">
    <!-- <gen:begin key="vue-template"> -->
    <!-- 页头：一眼看清「我在哪个页面、这页能干什么」 -->
    <div class="page-head">
      <div class="page-head__main">
        <h2 class="page-title">库存表</h2>
        <p class="page-desc">维护库存表数据，可按条件筛选、编辑与导出</p>
      </div>
      <div class="page-head__meta">
        <span class="meta-pill">{{ total }} 条记录</span>
      </div>
    </div>
    <!-- 列表 -->
    <biz-inventory-panel @refresh="fetchList" />
    <el-card shadow="never" class="table-card">
      <div slot="header" class="card-header">
        <div class="card-title">
          <span class="title">库存表</span>
          <span class="subtitle">共 {{ total }} 条</span>
        </div>
        <div class="card-actions">
          <!-- V1.0 F-20 / V1.1 F-04：库存不允许通用新增，只能由收货上架等业务端点产生 -->
          <el-button icon="el-icon-download" size="small" @click="handleExport">导出</el-button>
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
        <el-table-column prop="warehouseName" label="仓库" width="110" align="right" show-overflow-tooltip />
        <el-table-column prop="ownerName" label="货主" width="110" align="right" show-overflow-tooltip />
        <el-table-column prop="skuName" label="SKU" width="124" align="right" show-overflow-tooltip />
        <el-table-column prop="locationCode" label="库位" width="110" align="right" show-overflow-tooltip />
        <el-table-column prop="batchNo" label="批次号" min-width="140" show-overflow-tooltip />
        <el-table-column prop="productionDate" label="生产日期" width="120" align="center" />
        <el-table-column prop="expiryDate" label="到期日期" width="120" align="center" />
        <el-table-column prop="qtyOnHand" label="在库数量" width="110" align="right" show-overflow-tooltip />
        <el-table-column prop="qtyAllocated" label="已分配数量" width="110" align="right" show-overflow-tooltip />
        <el-table-column prop="qtyLocked" label="锁定数量" width="110" align="right" show-overflow-tooltip />
        <el-table-column prop="qtyAvailable" label="可用数量" width="110" align="right" show-overflow-tooltip />
        <el-table-column label="效期状态" width="120" align="center">
          <template slot-scope="{ row }"><span :class="expiryClass(row)">{{ expiryText(row) }}</span></template>
        </el-table-column>
        <el-table-column prop="version" label="乐观锁版本号" width="124" align="right" show-overflow-tooltip />
        <el-table-column prop="updatedAt" label="更新时间" width="170" align="center" show-overflow-tooltip />
        <el-table-column prop="updateTime" label="更新时间" width="170" align="center" />
        <el-table-column label="操作" width="320" fixed="right" align="center">
          <template slot-scope="{ row }">
            <el-button type="text" @click="openDetail(row)">详情</el-button>
            <el-button v-hasPermi="['wms_warehouse_wms_inventory:edit']" type="text" @click="openDialog(row)">编辑</el-button>
            <!-- 删除入口已移除：库存是账，不是可随手删的记录 -->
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
    <el-dialog title="编辑库存表（数量字段只读）" :visible.sync="dialogVisible" width="760px" top="6vh" class="form-dialog">
      <el-form ref="form" :model="form" :rules="rules" label-width="96px">
        <el-alert
          title="在库量 / 已分配 / 锁定量 / 可用量 / 版本号由业务端点写入，不可手工修改"
          type="info" :closable="false" show-icon style="margin-bottom: 12px" />
        <el-row :gutter="20">
          <el-col :span="12">
        <el-form-item label="仓库" prop="warehouseId">
          <el-input-number v-model="form.warehouseId" controls-position="right" style="width: 100%" />
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="货主" prop="ownerId">
          <el-input-number v-model="form.ownerId" controls-position="right" style="width: 100%" />
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="SKU ID" prop="skuId">
          <el-input-number v-model="form.skuId" controls-position="right" style="width: 100%" />
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="库位" prop="locationId">
          <el-input-number v-model="form.locationId" controls-position="right" style="width: 100%" />
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="批次号" prop="batchNo">
          <el-input v-model="form.batchNo" placeholder="请输入批次号" />
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="生产日期" prop="productionDate">
          <el-date-picker v-model="form.productionDate" type="date" value-format="yyyy-MM-dd" placeholder="请选择生产日期" style="width: 100%" />
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="到期日期" prop="expiryDate">
          <el-date-picker v-model="form.expiryDate" type="date" value-format="yyyy-MM-dd" placeholder="请选择到期日期" style="width: 100%" />
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="在库数量" prop="qtyOnHand">
          <el-input-number v-model="form.qtyOnHand" controls-position="right" style="width: 100%" disabled placeholder="由业务端点写入" />
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="已分配数量" prop="qtyAllocated">
          <el-input-number v-model="form.qtyAllocated" controls-position="right" style="width: 100%" disabled placeholder="由业务端点写入" />
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="锁定数量" prop="qtyLocked">
          <el-input-number v-model="form.qtyLocked" controls-position="right" style="width: 100%" disabled placeholder="由业务端点写入" />
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="可用数量" prop="qtyAvailable">
          <el-input-number v-model="form.qtyAvailable" controls-position="right" style="width: 100%" disabled placeholder="由业务端点写入" />
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="乐观锁版本号" prop="version">
          <el-input-number v-model="form.version" controls-position="right" style="width: 100%" disabled placeholder="由业务端点写入" />
        </el-form-item>
          </el-col>
          <el-col :span="12">
        <el-form-item label="更新时间" prop="updatedAt">
          <el-date-picker v-model="form.updatedAt" type="datetime" value-format="yyyy-MM-dd HH:mm:ss" placeholder="由业务端点写入" style="width: 100%" disabled />
        </el-form-item>
          </el-col>
        </el-row>
      </el-form>


      <div slot="footer">
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitForm">确定</el-button>
      </div>
    </el-dialog>

    <!-- 详情抽屉（只读）。主子表：宽抽屉 + el-tabs，tab1 主表字段，tab2..N 每张明细一张只读表；
         数据复用 /with-children 一次拉全，不逐 tab 发请求 -->
    <el-drawer title="库存表详情" :visible.sync="detailVisible" size="420px">
      <div class="detail-body">
        <div class="detail-row">
          <span class="detail-label">ID</span>
          <span class="detail-value">{{ detail.id }}</span>
        </div>
        <div class="detail-row">
          <span class="detail-label">仓库</span>
          <span class="detail-value">{{ detail.warehouseName }}</span>
        </div>
        <div class="detail-row">
          <span class="detail-label">货主</span>
          <span class="detail-value">{{ detail.ownerName }}</span>
        </div>
        <div class="detail-row">
          <span class="detail-label">SKU</span>
          <span class="detail-value">{{ detail.skuName }}</span>
        </div>
        <div class="detail-row">
          <span class="detail-label">库位</span>
          <span class="detail-value">{{ detail.locationCode }}</span>
        </div>
        <div class="detail-row">
          <span class="detail-label">批次号</span>
          <span class="detail-value">{{ detail.batchNo }}</span>
        </div>
        <div class="detail-row">
          <span class="detail-label">生产日期</span>
          <span class="detail-value">{{ detail.productionDate }}</span>
        </div>
        <div class="detail-row">
          <span class="detail-label">到期日期</span>
          <span class="detail-value">{{ detail.expiryDate }}</span>
        </div>
        <div class="detail-row">
          <span class="detail-label">在库数量</span>
          <span class="detail-value">{{ detail.qtyOnHand }}</span>
        </div>
        <div class="detail-row">
          <span class="detail-label">已分配数量</span>
          <span class="detail-value">{{ detail.qtyAllocated }}</span>
        </div>
        <div class="detail-row">
          <span class="detail-label">锁定数量</span>
          <span class="detail-value">{{ detail.qtyLocked }}</span>
        </div>
        <div class="detail-row">
          <span class="detail-label">可用数量</span>
          <span class="detail-value">{{ detail.qtyAvailable }}</span>
        </div>
        <div class="detail-row">
          <span class="detail-label">乐观锁版本号</span>
          <span class="detail-value">{{ detail.version }}</span>
        </div>
        <div class="detail-row">
          <span class="detail-label">更新时间</span>
          <span class="detail-value">{{ detail.updatedAt }}</span>
        </div>
        <div class="detail-row">
          <span class="detail-label">创建时间</span>
          <span class="detail-value">{{ detail.createTime }}</span>
        </div>
        <div class="detail-row">
          <span class="detail-label">更新时间</span>
          <span class="detail-value">{{ detail.updateTime }}</span>
        </div>
      </div>
    </el-drawer>

    <!-- <gen:end key="vue-template"> -->
  </div>
</template>

<script>
import {
  getWmsInventoryList,
  exportWmsInventory,
  updateWmsInventory
} from '@/api/wms_inventory'
// V1.1 F-04：库存页去掉「新增 / 删除」入口，库存只能由 InventoryCoreService 产生。
// createWmsInventory / deleteWmsInventory 不再 import，避免误接回通用 CRUD。
import { stripReadonly } from '@/utils/readonly'

const defaultForm = () => ({
  id: undefined,
  warehouseId: undefined,
  ownerId: undefined,
  skuId: undefined,
  locationId: undefined,
  batchNo: '',
  productionDate: undefined,
  expiryDate: undefined,
  qtyOnHand: undefined,
  qtyAllocated: undefined,
  qtyLocked: undefined,
  qtyAvailable: undefined,
  version: undefined,
  updatedAt: undefined,
})

import BizInventoryPanel from '@/components/biz/BizInventoryPanel.vue'

export default {
  name: 'WmsInventory',
  components: { BizInventoryPanel },
  data() {
    return {
      // <gen:begin key="vue-data">
      loading: false,
      list: [],
      total: 0,
      query: { page: 1, size: 10 },
      dialogVisible: false,
      submitting: false,
      detailVisible: false,
      detail: {},
      rules: {
        warehouseId: [{ required: true, message: '请输入仓库ID', trigger: 'blur' }],
        ownerId: [{ required: true, message: '请输入货主ID', trigger: 'blur' }],
        skuId: [{ required: true, message: '请输入SKU ID', trigger: 'blur' }],
        locationId: [{ required: true, message: '请输入库位ID', trigger: 'blur' }],
        batchNo: [{ required: true, message: '请输入批次号', trigger: 'blur' }, { max: 64, message: '批次号长度不能超过64个字符', trigger: 'blur' }],
        // V1.1 F-02：只读字段的 required 必须同步删掉，否则新增/编辑弹窗
        // 在 validate() 阶段就被拦住（disabled 控件不会触发用户输入）。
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
        const res = await getWmsInventoryList(this.query)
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
    openDetail(row) {
      this.detail = row || {}
      this.detailVisible = true
    },
    openDialog(row) {
      this.form = row ? { ...defaultForm(), ...row } : defaultForm()
      this.dialogVisible = true
      this.$nextTick(() => {
        if (this.$refs.form) this.$refs.form.clearValidate()
      })
    },
    async submitForm() {
      const valid = await this.$refs.form.validate().catch(() => false)
      if (!valid) return
      // V1.1 F-04：页面已无新增按钮，这里再兜一层，防止被人从控制台调用
      if (!this.form.id) {
        this.$message.warning('库存记录只能由收货上架等业务端点产生，不能手工新增')
        return
      }
      this.submitting = true
      try {
        // 剔除只读字段：后端 ProtectedFieldGuard 对这些字段「携带即拒绝」
        await updateWmsInventory(this.form.id, stripReadonly(this.form, 'wms_inventory'))
        this.$message.success('更新成功')
        this.dialogVisible = false
        this.fetchList()
      } catch (e) { /* 拦截器已提示 */ } finally {
        this.submitting = false
      }
    },
    async handleExport() {
      try {
        const res = await exportWmsInventory(this.query)
        const blob = new Blob([res.data], { type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' })
        const url = window.URL.createObjectURL(blob)
        const a = document.createElement('a')
        a.href = url
        a.download = '库存表.xlsx'
        a.click()
        window.URL.revokeObjectURL(url)
      } catch (e) { /* 拦截器已提示 */ }
    }
    // <gen:end key="vue-methods">
    // ===== 以下为手写区：自定义方法写在这里，重新生成不会被覆盖 =====
    ,expiryText(row) {
      if (!row.expiryDate) return '无保质期'
      const days = Math.ceil((new Date(row.expiryDate) - Date.now()) / 86400000)
      if (days < 0) return '已过期 ' + (-days) + ' 天'
      return '剩余 ' + days + ' 天'
    }
    ,expiryClass(row) {
      if (!row.expiryDate) return 'expiry-none'
      const days = Math.ceil((new Date(row.expiryDate) - Date.now()) / 86400000)
      if (days < 0) return 'expiry-over'
      if (days <= 30) return 'expiry-soon'
      return 'expiry-ok'
    }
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
/* V1.0 手写区：效期状态 */
.expiry-over { color: #e1251b; font-weight: 600; }
.expiry-soon { color: #c07c1a; }
.expiry-ok { color: #5a9e4a; }
.expiry-none { color: #9aa3b5; }