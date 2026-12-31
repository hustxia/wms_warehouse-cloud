<template>
  <div class="v54-page">
    <div class="v54-head">
      <div>
        <h2>V5.4 越库与直通</h2>
        <p>预约到货 → 越库任务池 → 完成确认；越库不落真实库位（location_id=0），直通短暂落集货位</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <div class="bar">
        <el-select v-model="q.taskMode" size="small" clearable placeholder="作业模式" style="width: 140px">
          <el-option v-for="o in modeOpts" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select v-model="q.status" size="small" clearable placeholder="状态" style="width: 120px">
          <el-option v-for="o in statusOpts" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-input v-model="q.taskNo" size="small" clearable placeholder="任务号 / 入库单号 / 出库单号" style="width: 230px" />
        <el-button size="small" type="primary" @click="loadRows">查询</el-button>
        <el-button size="small" @click="resetQuery">重置</el-button>
        <el-button size="small" type="success" @click="openCreate">新建越库任务</el-button>
        <span class="muted">同仓/同货主/SKU/批次校验；确认写一进一出两条流水，最终库存行归零</span>
      </div>
      <el-table :data="rows" size="mini" border v-loading="loading">
        <el-table-column prop="taskNo" label="任务号" min-width="165" />
        <el-table-column label="模式" width="90">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(modeDict, row.taskMode)">{{ labelOf(modeDict, row.taskMode) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="inboundOrderNo" label="来源入库单" min-width="155" show-overflow-tooltip />
        <el-table-column prop="outboundOrderNo" label="目标出库单" min-width="155" show-overflow-tooltip />
        <el-table-column prop="warehouseId" label="仓库ID" width="85" />
        <el-table-column prop="ownerId" label="货主ID" width="85" />
        <el-table-column prop="skuId" label="SKU" width="80" />
        <el-table-column prop="batchNo" label="批次" width="130" show-overflow-tooltip />
        <el-table-column prop="planQty" label="计划量" width="85" />
        <el-table-column prop="doneQty" label="已确认" width="85" />
        <el-table-column prop="stagingLocationId" label="集货位" width="90" />
        <el-table-column label="状态" width="90">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(statusDict, row.status)">{{ labelOf(statusDict, row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="150">
          <template slot-scope="{ row }">
            <el-button v-if="row.status === 'CREATED'" size="mini" type="text" @click="confirmRow(row)">确认完成</el-button>
            <el-button v-if="row.status === 'CREATED'" size="mini" type="text" class="danger-text" @click="cancelRow(row)">取消</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize" @current-change="p => { q.pageNum = p; loadRows() }" /></div>
    </el-card>

    <el-dialog title="新建越库 / 直通任务" :visible.sync="createVisible" width="700px" append-to-body>
      <el-form :model="form" size="small" label-width="130px">
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="作业模式" required>
              <el-select v-model="form.taskMode" style="width: 100%">
                <el-option v-for="o in modeOpts" :key="o.value" :label="o.label" :value="o.value" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12"><el-form-item label="仓库" required><el-select v-model="form.warehouseId" style="width: 100%"><el-option v-for="w in meta.warehouses || []" :key="w.id" :label="w.warehouseName || w.warehouseCode" :value="w.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="货主" required><el-select v-model="form.ownerId" style="width: 100%"><el-option v-for="o in meta.owners || []" :key="o.id" :label="o.ownerName || o.ownerCode" :value="o.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="SKU" required><el-select v-model="form.skuId" style="width: 100%"><el-option v-for="s in meta.skus || []" :key="s.id" :label="s.skuCode + ' ' + s.skuName" :value="s.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="来源入库单" required><el-input v-model="form.inboundOrderNo" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="目标出库单" required><el-input v-model="form.outboundOrderNo" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="批次"><el-input v-model="form.batchNo" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="越库数量" required><el-input v-model="form.planQty" type="number" /></el-form-item></el-col>
          <el-col :span="12">
            <el-form-item label="集货位（直通必填）">
              <el-select v-model="form.stagingLocationId" clearable :disabled="form.taskMode === 'CROSS_DOCK'" style="width: 100%">
                <el-option v-for="l in locationsOf(form.warehouseId)" :key="l.id" :label="l.locationCode" :value="l.id" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="24"><el-form-item label="备注"><el-input v-model="form.remark" /></el-form-item></el-col>
        </el-row>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="createVisible = false">取消</el-button>
        <el-button size="small" type="primary" @click="submitCreate">保存任务</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  TASK_MODES, TASK_STATUS, labelOf, typeOf, optionOf,
  v54Meta, crossdockPage, crossdockCreate, crossdockConfirm, crossdockCancel
} from '@/api/wms_v54'

const emptyForm = () => ({
  taskMode: 'CROSS_DOCK', warehouseId: '', ownerId: '', skuId: '',
  inboundOrderNo: '', outboundOrderNo: '', batchNo: '', planQty: '',
  stagingLocationId: null, remark: ''
})

export default {
  name: 'V54Crossdock',
  data () {
    return {
      modeDict: TASK_MODES, statusDict: TASK_STATUS,
      modeOpts: optionOf(TASK_MODES), statusOpts: optionOf(TASK_STATUS),
      labelOf, typeOf,
      loading: false, meta: {}, rows: [], total: 0,
      q: { pageNum: 1, pageSize: 10, taskNo: '', taskMode: '', status: '' },
      createVisible: false, form: emptyForm()
    }
  },
  created () { this.init() },
  methods: {
    async init () {
      try { this.meta = await v54Meta() } catch (e) { this.meta = {} }
      this.loadRows()
    },
    locationsOf (warehouseId) {
      return (this.meta.locations || []).filter(l => !warehouseId || String(l.warehouseId) === String(warehouseId))
    },
    async loadRows () {
      this.loading = true
      try { const r = await crossdockPage(this.q); this.rows = r.records || []; this.total = r.total || 0 } catch (e) { /* ignore */ } finally { this.loading = false }
    },
    resetQuery () { this.q = { pageNum: 1, pageSize: 10, taskNo: '', taskMode: '', status: '' }; this.loadRows() },
    openCreate () {
      this.form = emptyForm()
      const ws = this.meta.warehouses || [], os = this.meta.owners || [], ss = this.meta.skus || []
      if (ws.length) this.form.warehouseId = ws[0].id
      if (os.length) this.form.ownerId = os[0].id
      if (ss.length) this.form.skuId = ss[0].id
      this.createVisible = true
    },
    async submitCreate () {
      const f = this.form
      if (!f.inboundOrderNo || !f.outboundOrderNo || !f.warehouseId || !f.ownerId || !f.skuId || !f.planQty) {
        return this.$message.warning('请填写入库单、出库单、仓库、货主、SKU 与数量')
      }
      if (f.taskMode === 'FLOW_THROUGH' && !f.stagingLocationId) {
        return this.$message.warning('直通模式必须指定集货位')
      }
      const payload = { ...f }
      if (payload.taskMode === 'CROSS_DOCK') payload.stagingLocationId = null
      try {
        const r = await crossdockCreate(payload)
        this.$message.success('越库任务已创建：' + r.taskNo)
        this.createVisible = false
        this.loadRows()
      } catch (e) { /* ignore */ }
    },
    async confirmRow (row) {
      try { const r = await crossdockConfirm({ taskNo: row.taskNo }); this.$message.success('越库任务已确认：' + r.taskNo + '，流水 ' + r.txnCount + ' 条'); this.loadRows() } catch (e) { /* ignore */ }
    },
    async cancelRow (row) {
      try { await crossdockCancel({ taskNo: row.taskNo }); this.$message.success('越库任务已取消：' + row.taskNo); this.loadRows() } catch (e) { /* ignore */ }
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
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
</style>
