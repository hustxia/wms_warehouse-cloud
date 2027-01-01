<template>
  <div class="v32-page">
    <div class="v32-head">
      <div>
        <h2>现场节点 · 月台与预约收货</h2>
        <p>月台档案（FREE / OCCUPIED / DISABLED）与到货占台、收货完成释放（F-01 / F-02）</p>
      </div>
      <el-button size="small" icon="el-icon-refresh" @click="refresh">刷新</el-button>
    </div>

    <el-tabs v-model="tab" @tab-click="refresh">
      <!-- 月台档案 -->
      <el-tab-pane label="月台档案" name="dock">
        <el-table :data="docks" size="mini" border v-loading="loading">
          <el-table-column prop="dock_code" label="月台编码" min-width="130" />
          <el-table-column prop="dock_name" label="名称" min-width="140" />
          <el-table-column label="仓库" width="140" show-overflow-tooltip :formatter="fmtWarehouse" />
          <el-table-column prop="dock_type" label="类型" width="100">
            <template slot-scope="{ row }">{{ dockTypeText(row.dock_type) }}</template>
          </el-table-column>
          <el-table-column prop="status" label="状态" width="110">
            <template slot-scope="{ row }">
              <el-tag size="mini" :type="row.status === 'FREE' ? 'success' : (row.status === 'OCCUPIED' ? 'warning' : 'info')">
                {{ dockStatusText(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="remark" label="备注" min-width="140" show-overflow-tooltip />
          <el-table-column label="操作" width="220" align="center">
            <template slot-scope="{ row }">
              <el-button type="text" size="mini" :disabled="row.status === 'OCCUPIED'" @click="openDock(row)">编辑</el-button>
              <el-button v-if="row.status === 'FREE'" type="text" size="mini" @click="changeDock(row, 'DISABLED')">停用</el-button>
              <el-button v-if="row.status === 'DISABLED'" type="text" size="mini" @click="changeDock(row, 'FREE')">恢复</el-button>
            </template>
          </el-table-column>
        </el-table>
        <div class="bar">
          <el-button type="primary" size="small" icon="el-icon-plus" @click="openDock(null)">新增月台</el-button>
          <biz-a4-print title="月台档案" :rows="docks" :columns="dockPrintColumns"
            :meta="() => ['共 ' + docks.length + ' 个月台']" />
        </div>
      </el-tab-pane>

      <!-- 预约收货 -->
      <el-tab-pane label="预约收货" name="appt">
        <div class="filter">
          <el-select v-model="apptFilter.status" size="mini" clearable placeholder="状态" style="width: 140px" @change="loadAppts">
            <el-option v-for="s in apptStatuses" :key="s" :label="s" :value="s" />
          </el-select>
          <el-input v-model="apptFilter.inboundOrderId" size="mini" clearable placeholder="入库单ID" style="width: 160px" @change="loadAppts" />
          <el-button type="primary" size="mini" icon="el-icon-plus" @click="openAppt">新建预约</el-button>
          <biz-a4-print title="预约收货单" :rows="appts" :columns="apptPrintColumns"
            :meta="() => ['共 ' + appts.length + ' 条预约']" />
        </div>
        <el-table :data="appts" size="mini" border v-loading="loading">
          <el-table-column prop="appoint_no" label="预约号" min-width="150" />
          <el-table-column prop="inbound_order_no" label="入库单号" min-width="140" />
          <el-table-column prop="inbound_order_id" label="入库单ID" width="110" />
          <el-table-column prop="vehicle_no" label="车牌" width="110" />
          <el-table-column label="供应商" width="150" show-overflow-tooltip :formatter="fmtSupplier" />
          <el-table-column prop="dock_id" label="月台ID" width="100" />
          <el-table-column prop="expected_arrive" label="预计到货" width="160" />
          <el-table-column prop="status" label="状态" width="110">
            <template slot-scope="{ row }">
              <el-tag size="mini" :type="apptTag(row.status)">{{ apptText(row.status) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="300" align="center">
            <template slot-scope="{ row }">
              <el-button v-if="row.status === 'BOOKED'" type="text" size="mini" @click="arrive(row)">到货登记</el-button>
              <el-button v-if="row.status === 'ARRIVED'" type="text" size="mini" @click="apptAct(row, 'receiving')">开始收货</el-button>
              <el-button v-if="row.status === 'RECEIVING' || row.status === 'ARRIVED'" type="text" size="mini" @click="apptAct(row, 'done')">收货完成</el-button>
              <el-button v-if="row.status !== 'DONE' && row.status !== 'CANCELLED'" type="text" size="mini" class="danger-btn" @click="apptAct(row, 'cancel')">取消</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <!-- 月台编辑 -->
    <el-dialog :title="dockForm.id ? '编辑月台' : '新增月台'" :visible.sync="dockDlg" width="460px">
      <el-form :model="dockForm" label-width="86px" size="small">
        <el-form-item label="月台编码">
          <el-input v-model="dockForm.dockCode" :disabled="!dockForm.id" :placeholder="dockForm.id ? '' : '保存时后台自动生成'" />
        </el-form-item>
        <el-form-item label="月台名称"><el-input v-model="dockForm.dockName" /></el-form-item>
        <el-form-item label="仓库">
          <ref-select v-model="dockForm.warehouseId" kind="warehouses" />
        </el-form-item>
        <el-form-item label="类型">
          <el-select v-model="dockForm.dockType" style="width: 100%">
            <el-option label="收货+发货" value="BOTH" />
            <el-option label="仅收货" value="RECEIVE" />
            <el-option label="仅发货" value="SHIP" />
          </el-select>
        </el-form-item>
        <el-form-item label="备注"><el-input v-model="dockForm.remark" /></el-form-item>
      </el-form>
      <span slot="footer">
        <el-button size="small" @click="dockDlg = false">取消</el-button>
        <el-button size="small" type="primary" @click="saveDock">保存</el-button>
      </span>
    </el-dialog>

    <!-- 新建预约 -->
    <el-dialog title="新建预约" :visible.sync="apptDlg" width="460px">
      <el-form :model="apptForm" label-width="100px" size="small">
        <el-form-item label="入库单ID"><el-input v-model="apptForm.inboundOrderId" /></el-form-item>
        <el-form-item label="供应商">
          <ref-select v-model="apptForm.supplierId" kind="suppliers" />
        </el-form-item>
        <el-form-item label="车牌号"><el-input v-model="apptForm.vehicleNo" /></el-form-item>
        <el-form-item label="月台">
          <el-select v-model="apptForm.dockId" clearable style="width: 100%">
            <el-option v-for="d in docks" :key="d.id" :label="`${d.dock_code}（${dockStatusText(d.status)}）`" :value="d.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="预计到货">
          <el-date-picker v-model="apptForm.expectedArrive" type="datetime" value-format="yyyy-MM-dd HH:mm:ss" style="width: 100%" />
        </el-form-item>
        <el-form-item label="备注"><el-input v-model="apptForm.remark" /></el-form-item>
      </el-form>
      <span slot="footer">
        <el-button size="small" @click="apptDlg = false">取消</el-button>
        <el-button size="small" type="primary" @click="saveAppt">提交预约</el-button>
      </span>
    </el-dialog>
  </div>
</template>

<script>
import {
  dockPage, dockCreate, dockUpdate, dockStatus, appointmentPage, appointmentCreate, appointmentAction
} from '@/api/wms_v32'
import { fetchRefOptions } from '@/api/wms_ref_options'
import BizA4Print from '@/components/biz/BizA4Print.vue'

export default {
  name: 'V32Dock',
  components: { BizA4Print },
  data () {
    return {
      dockPrintColumns: [
        { label: '月台编码', prop: 'dock_code' },
        { label: '名称', prop: 'dock_name' },
        { label: '仓库', formatter: r => this.fmtWarehouse(r) },
        { label: '类型', formatter: r => this.dockTypeText(r.dock_type) },
        { label: '状态', formatter: r => this.dockStatusText(r.status) },
        { label: '备注', prop: 'remark' }
      ],
      apptPrintColumns: [
        { label: '预约号', prop: 'appoint_no' },
        { label: '入库单号', prop: 'inbound_order_no' },
        { label: '车牌', prop: 'vehicle_no' },
        { label: '供应商', formatter: r => this.fmtSupplier(r) },
        { label: '月台', formatter: r => { const d = (this.docks || []).find(x => String(x.id) === String(r.dock_id)); return d ? d.dock_code : (r.dock_id || '-') } },
        { label: '预计到货', prop: 'expected_arrive' },
        { label: '状态', formatter: r => this.apptText(r.status) }
      ],
      tab: 'dock',
      loading: false,
      refOptions: {},
      docks: [],
      appts: [],
      apptFilter: { status: '', inboundOrderId: '' },
      apptStatuses: ['BOOKED', 'ARRIVED', 'RECEIVING', 'DONE', 'CANCELLED'],
      dockDlg: false,
      dockForm: {},
      apptDlg: false,
      apptForm: {}
    }
  },
  mounted () { this.loadRefOptions(); this.refresh() },
  methods: {
    async loadRefOptions () {
      try { this.refOptions = await fetchRefOptions() } catch (e) { this.refOptions = {} }
    },
    labelOf (kind, id) {
      const opts = this.refOptions[kind] || []
      const hit = opts.find(o => String(o.id) === String(id))
      return hit ? hit.label : (id == null || id === '' ? '-' : String(id))
    },
    fmtWarehouse (r) { return this.labelOf('warehouses', r.warehouse_id) },
    fmtSupplier (r) { return this.labelOf('suppliers', r.supplier_id) },
    refresh () {
      if (this.tab === 'dock') this.loadDocks()
      else this.loadAppts()
    },
    async loadDocks () {
      this.loading = true
      try {
        const res = await dockPage()
        this.docks = (res.data && res.data.records) || []
      } finally { this.loading = false }
    },
    async loadAppts () {
      this.loading = true
      try {
        const res = await appointmentPage({
          status: this.apptFilter.status || undefined,
          inboundOrderId: this.apptFilter.inboundOrderId || undefined
        })
        this.appts = (res.data && res.data.records) || []
      } finally { this.loading = false }
    },
    openDock (row) {
      this.dockForm = row ? {
        id: row.id, dockCode: row.dock_code, dockName: row.dock_name,
        warehouseId: row.warehouse_id, dockType: row.dock_type, remark: row.remark
      } : { dockCode: '', dockName: '', dockType: 'BOTH', warehouseId: '1001', remark: '' }
      this.dockDlg = true
    },
    async saveDock () {
      if (this.dockForm.id) await dockUpdate(this.dockForm)
      else await dockCreate(this.dockForm)
      this.$message.success('已保存')
      this.dockDlg = false
      this.loadDocks()
    },
    async changeDock (row, status) {
      await dockStatus(row.id, status)
      this.$message.success(status === 'DISABLED' ? '月台已停用' : '月台已恢复空闲')
      this.loadDocks()
    },
    openAppt () {
      this.apptForm = { inboundOrderId: '', supplierId: '', vehicleNo: '', dockId: '', expectedArrive: '', remark: '' }
      this.apptDlg = true
    },
    async saveAppt () {
      await appointmentCreate(this.apptForm)
      this.$message.success('预约成功')
      this.apptDlg = false
      this.tab = 'appt'
      this.loadAppts()
    },
    async arrive (row) {
      const dockId = row.dock_id || (this.docks.find(d => d.status === 'FREE') || {}).id
      if (!dockId) return this.$message.warning('没有空闲月台可占用')
      await appointmentAction(row.id, 'arrive', { dockId })
      this.$message.success('到货登记成功，月台已占用')
      this.loadAppts()
    },
    async apptAct (row, action) {
      await appointmentAction(row.id, action, {})
      this.$message.success('预约状态已更新')
      this.loadAppts()
    },
    dockTypeText (t) {
      return { BOTH: '收货+发货', RECEIVE: '仅收货', SHIP: '仅发货' }[t] || t
    },
    dockStatusText (s) {
      return { FREE: '空闲', OCCUPIED: '占用中', DISABLED: '已停用' }[s] || s
    },
    apptText (s) {
      return { BOOKED: '已预约', ARRIVED: '已到货', RECEIVING: '收货中', DONE: '已完成', CANCELLED: '已取消' }[s] || s
    },
    apptTag (s) {
      if (s === 'DONE') return 'success'
      if (s === 'ARRIVED' || s === 'RECEIVING') return 'warning'
      if (s === 'CANCELLED') return 'info'
      return ''
    }
  }
}
</script>

<style scoped>
.v32-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v32-head { display: flex; justify-content: space-between; align-items: flex-end; margin-bottom: 10px; }
.v32-head h2 { margin: 0; font-size: 20px; color: #1f2a44; }
.v32-head p { margin: 4px 0 0; font-size: 12px; color: #8792a8; }
.bar { margin-top: 12px; }
.filter { display: flex; gap: 8px; margin-bottom: 10px; align-items: center; flex-wrap: wrap; }
.danger-btn { color: #e1251b; }
</style>
