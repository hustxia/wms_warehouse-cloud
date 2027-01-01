<template>
  <div class="v56-page">
    <div class="v56-head">
      <div>
        <h2>V5.6 设备档案与利用率</h2>
        <p>打印机 / 称重 / RF / 语音 / PTL / 温控通用注册中心；设备利用率按模拟任务工时汇总（未接真实硬件）</p>
      </div>
      <el-tag size="mini" type="warning">模拟采集 · 不进主线断言</el-tag>
    </div>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab">
        <el-tab-pane label="设备档案" name="device">
          <div class="bar">
            <el-input v-model="q.deviceCode" size="small" clearable placeholder="设备编码 / 名称" style="width: 200px" />
            <el-select v-model="q.deviceType" size="small" clearable placeholder="设备类型" style="width: 160px">
              <el-option v-for="o in typeOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-select v-model="q.status" size="small" clearable placeholder="状态" style="width: 120px">
              <el-option v-for="o in statusOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-button size="small" type="primary" @click="loadDevices">查询</el-button>
            <el-button size="small" type="success" @click="createVisible = true">注册设备</el-button>
            <span class="muted">simulated=1 表示模拟采集；停用设备禁止发起模拟作业</span>
          </div>
          <el-table :data="devices" size="mini" border v-loading="loading">
            <el-table-column prop="deviceCode" label="设备编码" min-width="165" />
            <el-table-column prop="deviceName" label="设备名称" min-width="150" />
            <el-table-column label="类型" width="120">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(DEVICE_TYPES, row.deviceType)">{{ labelOf(DEVICE_TYPES, row.deviceType) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="warehouseId" label="仓库ID" width="85" />
            <el-table-column prop="locationId" label="库位ID" width="85" />
            <el-table-column prop="connectionType" label="连接方式" width="105" />
            <el-table-column prop="address" label="地址/模拟地址" min-width="150" show-overflow-tooltip />
            <el-table-column prop="protocolCode" label="适配层协议" width="130" />
            <el-table-column label="状态" width="85">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(DEVICE_STATUS, row.status)">{{ labelOf(DEVICE_STATUS, row.status) }}</el-tag></template>
            </el-table-column>
            <el-table-column label="模拟" width="65"><template slot-scope="{ row }">{{ row.simulated ? '是' : '否' }}</template></el-table-column>
            <el-table-column prop="lastHeartbeat" label="最后心跳" width="150" />
            <el-table-column label="操作" width="180">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="showDetail(row)">工时明细</el-button>
                <el-button v-if="row.status !== 'DISABLED'" size="mini" type="text" class="danger-text" @click="changeStatus(row, 'DISABLED')">停用</el-button>
                <el-button v-else size="mini" type="text" @click="changeStatus(row, 'ONLINE')">启用</el-button>
              </template>
            </el-table-column>
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="deviceTotal" :current-page="q.pageNum" :page-size="q.pageSize" @current-change="p => { q.pageNum = p; loadDevices() }" /></div>
        </el-tab-pane>

        <el-tab-pane label="利用率与工时" name="usage">
          <div class="bar">
            <el-select v-model="uq.deviceType" size="small" clearable placeholder="设备类型" style="width: 160px">
              <el-option v-for="o in typeOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-button size="small" type="primary" @click="loadUtilization">汇总</el-button>
            <el-button size="small" @click="logVisible = true">登记模拟工时</el-button>
            <span class="muted">利用率 = 有工时任务的启用设备数 / 启用设备数；同一任务号只记一次工时</span>
          </div>
          <div class="kpis">
            <div class="kpi"><label>设备总数</label><b>{{ util.totalDeviceCount || 0 }}</b></div>
            <div class="kpi"><label>启用 / 在线</label><b>{{ util.enabledDeviceCount || 0 }} <small>/ {{ util.onlineDeviceCount || 0 }}</small></b></div>
            <div class="kpi hl"><label>设备利用率</label><b>{{ util.utilizationRate || 0 }}<small>%</small></b></div>
            <div class="kpi"><label>任务数 / 总工时(秒)</label><b>{{ util.taskCount || 0 }} <small>/ {{ util.totalDurationSec || 0 }}</small></b></div>
          </div>
          <el-table :data="util.byDevice || []" size="mini" border>
            <el-table-column prop="deviceId" label="设备ID" width="100" />
            <el-table-column prop="deviceCode" label="设备编码" min-width="165" />
            <el-table-column prop="deviceName" label="设备名称" min-width="150" />
            <el-table-column label="类型" width="120"><template slot-scope="{ row }">{{ labelOf(DEVICE_TYPES, row.deviceType) }}</template></el-table-column>
            <el-table-column label="状态" width="85"><template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(DEVICE_STATUS, row.status)">{{ labelOf(DEVICE_STATUS, row.status) }}</el-tag></template></el-table-column>
            <el-table-column prop="taskCount" label="任务次数" width="95" />
            <el-table-column prop="durationSec" label="工时(秒)" width="100" />
          </el-table>
        </el-tab-pane>

        <el-tab-pane label="打印机关联" name="printers">
          <div class="bar"><el-button size="small" type="primary" @click="loadPrinters">查询打印机</el-button><span class="muted">wms_printer.device_id 关联 wms_device，历史打印机档案零改动</span></div>
          <el-table :data="printers" size="mini" border v-loading="loading">
            <el-table-column prop="printerCode" label="打印机编码" min-width="160" />
            <el-table-column prop="printerName" label="名称" min-width="150" />
            <el-table-column prop="printerType" label="类型" width="110" />
            <el-table-column prop="connectionType" label="连接" width="90" />
            <el-table-column prop="address" label="地址" min-width="150" />
            <el-table-column prop="deviceId" label="关联设备ID" width="110" />
            <el-table-column prop="deviceCode" label="关联设备编码" min-width="165" />
            <el-table-column label="启用" width="70"><template slot-scope="{ row }">{{ row.status === 1 ? '是' : '否' }}</template></el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <el-dialog title="注册设备（模拟采集）" :visible.sync="createVisible" width="680px" append-to-body>
      <el-form :model="form" size="small" label-width="120px">
        <el-row :gutter="12">
          <el-col :span="12"><el-form-item label="设备编码" required><el-input v-model="form.deviceCode" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="设备名称" required><el-input v-model="form.deviceName" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="设备类型" required><el-select v-model="form.deviceType" style="width: 100%"><el-option v-for="o in typeOpts" :key="o.value" :label="o.label" :value="o.value" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="所属仓库" required><el-select v-model="form.warehouseId" style="width: 100%"><el-option v-for="w in meta.warehouses || []" :key="w.id" :label="w.warehouseName || w.warehouseCode" :value="w.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="安装库位"><el-select v-model="form.locationId" clearable style="width: 100%"><el-option v-for="l in locationsOf(form.warehouseId)" :key="l.id" :label="l.locationCode" :value="l.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="连接方式"><el-select v-model="form.connectionType" style="width: 100%"><el-option v-for="o in connOpts" :key="o.value" :label="o.label" :value="o.value" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="模拟地址"><el-input v-model="form.address" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="适配层协议"><el-input v-model="form.protocolCode" /></el-form-item></el-col>
          <el-col :span="24"><el-form-item label="备注"><el-input v-model="form.remark" /></el-form-item></el-col>
        </el-row>
      </el-form>
      <div slot="footer"><el-button size="small" @click="createVisible = false">取消</el-button><el-button size="small" type="primary" @click="submitCreate">保存</el-button></div>
    </el-dialog>

    <el-dialog title="登记模拟工时" :visible.sync="logVisible" width="520px" append-to-body>
      <el-form :model="lform" size="small" label-width="110px">
        <el-form-item label="设备" required><el-select v-model="lform.deviceId" style="width: 100%"><el-option v-for="d in devices" :key="d.id" :label="d.deviceCode + ' ' + d.deviceName" :value="d.id" /></el-select></el-form-item>
        <el-form-item label="任务类型" required><el-select v-model="lform.taskType" style="width: 100%"><el-option v-for="t in taskTypes" :key="t" :label="t" :value="t" /></el-select></el-form-item>
        <el-form-item label="任务号" required><el-input v-model="lform.taskNo" /></el-form-item>
        <el-form-item label="工时(秒)"><el-input v-model="lform.durationSec" type="number" /></el-form-item>
      </el-form>
      <div slot="footer"><el-button size="small" @click="logVisible = false">取消</el-button><el-button size="small" type="primary" @click="submitUsage">保存</el-button></div>
    </el-dialog>

    <el-dialog title="设备工时明细" :visible.sync="detailVisible" width="720px" append-to-body>
      <el-table :data="detail.usageLogs || []" size="mini" border>
        <el-table-column prop="taskType" label="任务类型" width="100" />
        <el-table-column prop="taskNo" label="任务号" min-width="160" />
        <el-table-column prop="bizNo" label="业务单号" min-width="140" />
        <el-table-column prop="startTime" label="开始" width="150" />
        <el-table-column prop="endTime" label="结束" width="150" />
        <el-table-column prop="durationSec" label="工时(秒)" width="95" />
      </el-table>
    </el-dialog>
  </div>
</template>

<script>
import {
  DEVICE_TYPES, DEVICE_STATUS, labelOf, typeOf, optionOf,
  v56Meta, deviceCreate, deviceStatus, devicePage, deviceDetail, printerPage, usageLog, utilization
} from '@/api/wms_v56'

const emptyForm = () => ({
  deviceCode: '', deviceName: '', deviceType: 'SCALE', warehouseId: '', locationId: null,
  connectionType: 'SIMULATED', address: '', protocolCode: '', remark: ''
})

export default {
  name: 'V56Device',
  data () {
    return {
      DEVICE_TYPES, DEVICE_STATUS, labelOf, typeOf,
      typeOpts: optionOf(DEVICE_TYPES), statusOpts: optionOf(DEVICE_STATUS),
      connOpts: ['SIMULATED', 'USB', 'NET', 'SERIAL'].map(v => ({ value: v, label: v })),
      taskTypes: ['VOICE', 'PTL', 'RFID', 'SCALE', 'SORT', 'TEMP', 'PRINT'],
      tab: 'device', meta: {}, loading: false,
      devices: [], deviceTotal: 0, printers: [], util: {}, detail: {},
      q: { pageNum: 1, pageSize: 10, deviceCode: '', deviceType: '', status: '' },
      uq: { deviceType: '' },
      createVisible: false, logVisible: false, detailVisible: false,
      form: emptyForm(),
      lform: { deviceId: '', taskType: 'VOICE', taskNo: '', durationSec: 60 }
    }
  },
  created () { this.init() },
  methods: {
    async init () {
      try { this.meta = await v56Meta() } catch (e) { this.meta = {} }
      await Promise.all([this.loadDevices(), this.loadUtilization()])
    },
    locationsOf (warehouseId) {
      return (this.meta.locations || []).filter(l => !warehouseId || String(l.warehouseId) === String(warehouseId))
    },
    async loadDevices () {
      this.loading = true
      try { const r = await devicePage(this.q); this.devices = r.records || []; this.deviceTotal = r.total || 0 } finally { this.loading = false }
    },
    async loadUtilization () {
      try { this.util = await utilization(this.uq) || {} } catch (e) { this.util = {} }
    },
    async loadPrinters () {
      this.loading = true
      try { const r = await printerPage({ pageNum: 1, pageSize: 50 }); this.printers = r.records || [] } finally { this.loading = false }
    },
    async submitCreate () {
      if (!this.form.deviceCode || !this.form.deviceName || !this.form.warehouseId) return this.$message.warning('请填写编码、名称与仓库')
      try { const r = await deviceCreate(this.form); this.$message.success('设备已注册：' + r.deviceCode); this.createVisible = false; this.form = emptyForm(); this.loadDevices(); this.loadUtilization() } catch (e) { /* ignore */ }
    },
    async changeStatus (row, status) {
      try { await deviceStatus({ deviceId: row.id, status }); this.$message.success('状态已更新'); this.loadDevices(); this.loadUtilization() } catch (e) { /* ignore */ }
    },
    async submitUsage () {
      if (!this.lform.deviceId || !this.lform.taskNo) return this.$message.warning('请选择设备并填写任务号')
      try { await usageLog(this.lform); this.$message.success('工时已登记'); this.logVisible = false; this.loadUtilization() } catch (e) { /* ignore */ }
    },
    async showDetail (row) {
      try { this.detail = await deviceDetail(row.id) || {}; this.detailVisible = true } catch (e) { /* ignore */ }
    }
  }
}
</script>

<style scoped>
.v56-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v56-head { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 14px; }
.v56-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v56-head p { margin: 0; font-size: 12px; color: #64748b; }
.box { border-radius: 8px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; }
.danger-text { color: #f56c6c; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.kpis { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; margin-bottom: 14px; }
.kpi { background: #fff; border: 1px solid #edf0f6; border-radius: 8px; padding: 12px 14px; }
.kpi label { font-size: 12px; color: #8a94a6; }
.kpi b { display: block; font-size: 22px; margin-top: 6px; color: #1e293b; }
.kpi.hl b { color: #e1251b; }
.kpi small { font-size: 11px; color: #8a94a6; font-weight: 400; }
</style>
