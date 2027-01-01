<template>
  <div class="v56-page">
    <div class="v56-head">
      <div>
        <h2>V5.6 行业扩展</h2>
        <p>2D 库位可视化 / 大屏只读轮播 / 冷链温控 / 危化资质与禁忌 / 归档只读登记 / 自定义报表目录（外接 BI）</p>
      </div>
      <el-tag size="mini" type="warning">模拟数据 · 不进主线断言</el-tag>
    </div>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab">
        <!-- 2D 库位与大屏 -->
        <el-tab-pane label="2D 库位与大屏" name="map">
          <div class="bar">
            <el-select v-model="mapForm.warehouseId" size="small" style="width: 160px"><el-option v-for="w in meta.warehouses || []" :key="w.id" :label="w.warehouseName || w.warehouseCode" :value="w.id" /></el-select>
            <el-button size="small" type="primary" @click="loadMap">渲染 2D 库位图</el-button>
            <el-button size="small" @click="loadScreen">刷新大屏只读轮播</el-button>
            <span class="muted">基于 wms_location.row_no/col_no/layer_no；3D 后置；大屏轮播复用 V3.2 看板端点</span>
          </div>
          <div class="kpis">
            <div class="kpi"><label>库位数</label><b>{{ mapData.total || 0 }}</b></div>
            <div class="kpi hl"><label>有货库位</label><b>{{ mapData.occupiedCount || 0 }}</b></div>
            <div class="kpi"><label>在线设备</label><b>{{ screen.onlineDeviceCount || 0 }} <small>/ {{ screen.deviceCount || 0 }}</small></b></div>
            <div class="kpi"><label>24h 温度告警</label><b>{{ screen.tempAlarmCount || 0 }}</b></div>
          </div>
          <div class="grid-2d" v-for="layer in mapData.layers || []" :key="layer">
            <div class="grid-title">第 {{ layer }} 层</div>
            <div class="grid-row" v-for="row in rowsOf(layer)" :key="'r' + row">
              <span class="row-label">排 {{ row }}</span>
              <span v-for="cell in colsOf(layer, row)" :key="'c' + cell"
                :class="['cell', cellClass(findCell(layer, row, cell))]"
                :title="cellTip(findCell(layer, row, cell))">
                {{ cell }}
              </span>
            </div>
          </div>
          <div class="sub-title">大屏只读轮播 · V3.2 看板端点数据</div>
          <el-table :data="screenFeed" size="mini" border>
            <el-table-column prop="name" label="轮播卡片" width="160" />
            <el-table-column prop="endpoint" label="复用端点" width="240" />
            <el-table-column prop="summary" label="只读摘要(JSON)" min-width="320" show-overflow-tooltip />
          </el-table>
        </el-tab-pane>

        <!-- 冷链温控 -->
        <el-tab-pane label="冷链温控" name="cold">
          <div class="bar">
            <el-select v-model="tq.tempZone" size="small" clearable placeholder="温区" style="width: 150px"><el-option v-for="o in zoneOpts" :key="o.value" :label="o.label" :value="o.value" /></el-select>
            <el-select v-model="tq.alarmFlag" size="small" clearable placeholder="告警" style="width: 110px"><el-option label="超标告警" value="1" /><el-option label="正常" value="0" /></el-select>
            <el-button size="small" type="primary" @click="loadTemps">查询采样</el-button>
            <el-button size="small" type="success" @click="tempVisible = true">模拟温度采集</el-button>
            <span class="muted">温区库位来自 wms_location.temp_zone；阈值配置给定，超标 alarmFlag=1</span>
          </div>
          <el-table :data="temps" size="mini" border v-loading="loading">
            <el-table-column prop="sensorCode" label="采集器" min-width="160" />
            <el-table-column prop="locationId" label="库位ID" width="85" />
            <el-table-column label="温区" width="135"><template slot-scope="{ row }">{{ labelOf(TEMP_ZONES, row.tempZone) }}</template></el-table-column>
            <el-table-column prop="temperature" label="温度℃" width="90" />
            <el-table-column prop="thresholdMin" label="下限" width="75" />
            <el-table-column prop="thresholdMax" label="上限" width="75" />
            <el-table-column label="告警" width="85"><template slot-scope="{ row }"><el-tag size="mini" :type="row.alarmFlag ? 'danger' : 'success'">{{ row.alarmFlag ? '超标' : '正常' }}</el-tag></template></el-table-column>
            <el-table-column prop="sampledAt" label="采样时间" width="150" />
          </el-table>
        </el-tab-pane>

        <!-- 危险品 -->
        <el-tab-pane label="危险品与特殊物料" name="hazmat">
          <div class="bar">
            <el-button size="small" type="primary" @click="loadHazmat">查询资质档案</el-button>
            <el-button size="small" type="success" @click="hazmatVisible = true">登记资质</el-button>
            <el-button size="small" type="warning" @click="hazmatCheckVisible = true">同区禁忌校验</el-button>
            <span class="muted">危化类别、资质与禁忌矩阵由配置种子给定，客户须按自身合规要求复核</span>
          </div>
          <el-table :data="hazmats" size="mini" border v-loading="loading">
            <el-table-column prop="skuId" label="SKU" width="80" />
            <el-table-column label="危化类别" width="110"><template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(HAZMAT_CLASSES, row.hazmatClass)">{{ labelOf(HAZMAT_CLASSES, row.hazmatClass) }}</el-tag></template></el-table-column>
            <el-table-column prop="qualificationNo" label="资质编号" min-width="140" />
            <el-table-column prop="qualificationExpire" label="资质到期" width="120" />
            <el-table-column prop="storageZone" label="指定分区" width="110" />
            <el-table-column label="允许" width="75"><template slot-scope="{ row }">{{ row.isAllowed ? '是' : '否' }}</template></el-table-column>
          </el-table>
          <div class="sub-title">禁忌矩阵（配置给定）</div>
          <el-table :data="hazmatRules" size="mini" border>
            <el-table-column label="类别A" width="110"><template slot-scope="{ row }">{{ labelOf(HAZMAT_CLASSES, row.classA) }}</template></el-table-column>
            <el-table-column label="类别B" width="110"><template slot-scope="{ row }">{{ labelOf(HAZMAT_CLASSES, row.classB) }}</template></el-table-column>
            <el-table-column prop="ruleDesc" label="禁忌说明" min-width="260" />
            <el-table-column label="启用" width="75"><template slot-scope="{ row }">{{ row.enabled ? '是' : '否' }}</template></el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 数据归档 -->
        <el-tab-pane label="数据归档" name="archive">
          <div class="bar">
            <el-button size="small" type="primary" @click="loadArchives">查询归档登记</el-button>
            <el-button size="small" type="success" @click="archiveVisible = true">登记年度归档</el-button>
            <span class="muted">只读归档登记 + 样本流水对账；不删除、不分区、不动真实 wms_inventory_txn</span>
          </div>
          <el-table :data="archives" size="mini" border v-loading="loading">
            <el-table-column prop="archiveNo" label="归档号" min-width="170" />
            <el-table-column prop="archiveYear" label="年度" width="80" />
            <el-table-column prop="sourceTable" label="源流水表" width="165" />
            <el-table-column prop="rowCount" label="行数" width="90" />
            <el-table-column prop="checksum" label="校验和" min-width="140" />
            <el-table-column prop="status" label="状态" width="105" />
            <el-table-column prop="reconcileSummary" label="对账口径" min-width="240" show-overflow-tooltip />
          </el-table>
          <div class="sub-title">归档只读样本流水（qty_after - qty_before = qty_change）</div>
          <el-table :data="archiveSamples" size="mini" border>
            <el-table-column prop="archiveNo" label="归档号" min-width="160" />
            <el-table-column prop="sourceTxnId" label="源流水ID" width="105" />
            <el-table-column prop="bizKey" label="五元业务键" min-width="220" show-overflow-tooltip />
            <el-table-column prop="qtyBefore" label="变更前" width="90" />
            <el-table-column prop="qtyChange" label="变动" width="90" />
            <el-table-column prop="qtyAfter" label="变更后" width="90" />
            <el-table-column prop="txnTime" label="流水时间" width="145" />
          </el-table>
        </el-tab-pane>

        <!-- 自定义报表 -->
        <el-tab-pane label="自定义报表目录" name="report">
          <div class="bar">
            <el-button size="small" type="primary" @click="loadReports">查询报表目录</el-button>
            <el-button size="small" type="success" @click="reportVisible = true">登记报表定义</el-button>
            <BizA4Print title="V5.6 自定义报表定义目录" :columns="reportPrintColumns" :rows="reports" />
            <span class="muted">优先外接 BI；本页只做目录 + 导出模板，不自研报表设计器</span>
          </div>
          <el-table :data="reports" size="mini" border v-loading="loading">
            <el-table-column prop="reportCode" label="报表编码" min-width="160" />
            <el-table-column prop="reportName" label="报表名称" min-width="170" />
            <el-table-column label="分类" width="90"><template slot-scope="{ row }">{{ labelOf(REPORT_CATEGORIES, row.category) }}</template></el-table-column>
            <el-table-column prop="dataSource" label="数据源/BI数据集" min-width="180" />
            <el-table-column prop="biUrl" label="BI 链接" min-width="180" show-overflow-tooltip />
            <el-table-column prop="exportTemplate" label="导出模板" min-width="160" />
            <el-table-column label="状态" width="85"><template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(REPORT_STATUS, row.status)">{{ labelOf(REPORT_STATUS, row.status) }}</el-tag></template></el-table-column>
            <el-table-column label="操作" width="105"><template slot-scope="{ row }"><el-button size="mini" type="text" @click="doExport(row)">生成模板</el-button></template></el-table-column>
          </el-table>
          <div class="sub-title">导出记录</div>
          <el-table :data="reportExports" size="mini" border>
            <el-table-column prop="reportCode" label="报表编码" min-width="160" />
            <el-table-column prop="exportFormat" label="格式" width="80" />
            <el-table-column prop="fileName" label="文件名" min-width="210" />
            <el-table-column prop="templateCode" label="模板" min-width="160" />
            <el-table-column prop="rowCount" label="行数" width="80" />
            <el-table-column prop="exportedBy" label="操作人" width="100" />
            <el-table-column prop="exportedAt" label="导出时间" width="150" />
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <el-dialog title="模拟温度采集" :visible.sync="tempVisible" width="500px" append-to-body>
      <el-form :model="tf" size="small" label-width="110px">
        <el-form-item label="温度采集器" required><el-select v-model="tf.deviceId" style="width: 100%"><el-option v-for="d in tempDevices" :key="d.id" :label="d.deviceCode + ' ' + d.deviceName" :value="d.id" /></el-select></el-form-item>
        <el-form-item label="温区库位" required><el-select v-model="tf.locationId" style="width: 100%"><el-option v-for="l in tempLocations" :key="l.id" :label="l.locationCode + ' (' + l.tempZone + ')'" :value="l.id" /></el-select></el-form-item>
        <el-form-item label="温区"><el-select v-model="tf.tempZone" style="width: 100%"><el-option v-for="o in zoneOpts" :key="o.value" :label="o.label" :value="o.value" /></el-select></el-form-item>
        <el-form-item label="温度℃" required><el-input v-model="tf.temperature" type="number" /></el-form-item>
      </el-form>
      <div slot="footer"><el-button size="small" @click="tempVisible = false">取消</el-button><el-button size="small" type="primary" @click="submitTemp">提交采样</el-button></div>
    </el-dialog>

    <el-dialog title="登记危化资质" :visible.sync="hazmatVisible" width="520px" append-to-body>
      <el-form :model="hf" size="small" label-width="120px">
        <el-form-item label="SKU" required><el-select v-model="hf.skuId" style="width: 100%"><el-option v-for="sk in meta.skus || []" :key="sk.id" :label="sk.skuCode + ' ' + sk.skuName" :value="sk.id" /></el-select></el-form-item>
        <el-form-item label="危化类别"><el-select v-model="hf.hazmatClass" style="width: 100%"><el-option v-for="o in classOpts" :key="o.value" :label="o.label" :value="o.value" /></el-select></el-form-item>
        <el-form-item label="资质编号"><el-input v-model="hf.qualificationNo" /></el-form-item>
        <el-form-item label="资质到期日"><el-input v-model="hf.qualificationExpire" placeholder="YYYY-MM-DD" /></el-form-item>
        <el-form-item label="指定分区" required><el-input v-model="hf.storageZone" /></el-form-item>
      </el-form>
      <div slot="footer"><el-button size="small" @click="hazmatVisible = false">取消</el-button><el-button size="small" type="primary" @click="submitHazmat">保存</el-button></div>
    </el-dialog>

    <el-dialog title="同区禁忌校验" :visible.sync="hazmatCheckVisible" width="560px" append-to-body>
      <el-form :model="cf" size="small" label-width="110px">
        <el-form-item label="目标分区" required><el-input v-model="cf.storageZone" /></el-form-item>
        <el-form-item label="SKU 列表" required><el-input v-model="cf.skuIds" placeholder="逗号分隔，如 1001,1002" /></el-form-item>
      </el-form>
      <div v-if="checkResult" :class="['check-box', checkResult.allowed ? 'ok' : 'bad']">
        <div>{{ checkResult.allowed ? '校验通过：无禁忌与资质问题' : '校验未通过：' + checkResult.issues.length + ' 项' }}</div>
        <ul><li v-for="(i, idx) in checkResult.issues || []" :key="idx">{{ i }}</li></ul>
      </div>
      <div slot="footer"><el-button size="small" @click="hazmatCheckVisible = false">关闭</el-button><el-button size="small" type="primary" @click="submitCheck">执行校验</el-button></div>
    </el-dialog>

    <el-dialog title="登记年度归档（只读）" :visible.sync="archiveVisible" width="520px" append-to-body>
      <el-form :model="af" size="small" label-width="120px">
        <el-form-item label="归档年度" required><el-input v-model="af.archiveYear" type="number" /></el-form-item>
        <el-form-item label="源流水表"><el-input value="wms_inventory_txn" disabled /></el-form-item>
        <el-form-item label="登记行数"><el-input v-model="af.rowCount" type="number" /></el-form-item>
        <el-form-item label="存储引用"><el-input v-model="af.storageRef" placeholder="sim://archive/..." /></el-form-item>
      </el-form>
      <div slot="footer"><el-button size="small" @click="archiveVisible = false">取消</el-button><el-button size="small" type="primary" @click="submitArchive">登记</el-button></div>
    </el-dialog>

    <el-dialog title="登记自定义报表定义" :visible.sync="reportVisible" width="600px" append-to-body>
      <el-form :model="rf" size="small" label-width="125px">
        <el-row :gutter="12">
          <el-col :span="12"><el-form-item label="报表编码" required><el-input v-model="rf.reportCode" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="报表名称" required><el-input v-model="rf.reportName" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="分类"><el-select v-model="rf.category" style="width: 100%"><el-option v-for="o in categoryOpts" :key="o.value" :label="o.label" :value="o.value" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="导出模板" required><el-input v-model="rf.exportTemplate" /></el-form-item></el-col>
          <el-col :span="24"><el-form-item label="数据源口径" required><el-input v-model="rf.dataSource" /></el-form-item></el-col>
          <el-col :span="24"><el-form-item label="BI 链接"><el-input v-model="rf.biUrl" /></el-form-item></el-col>
        </el-row>
      </el-form>
      <div slot="footer"><el-button size="small" @click="reportVisible = false">取消</el-button><el-button size="small" type="primary" @click="submitReport">保存</el-button></div>
    </el-dialog>
  </div>
</template>

<script>
import {
  TEMP_ZONES, HAZMAT_CLASSES, REPORT_CATEGORIES, REPORT_STATUS,
  labelOf, typeOf, optionOf, v56Meta, devicePage,
  locationMap, screenStatus, tempSample, tempSamplePage,
  hazmatMaterialUpsert, hazmatCheck, hazmatPage, hazmatRulePage,
  archiveCreate, archivePage, archiveSamplePage,
  reportUpsert, reportExport, reportPage, reportExportPage
} from '@/api/wms_v56'
import {
  dashboardInventory, dashboardProgress, dashboardInbound, dashboardOutbound, dashboardExceptionAlert
} from '@/api/wms_v32'
import BizA4Print from '@/components/biz/BizA4Print.vue'

export default {
  name: 'V56Industry',
  components: { BizA4Print },
  data () {
    return {
      TEMP_ZONES, HAZMAT_CLASSES, REPORT_CATEGORIES, REPORT_STATUS, labelOf, typeOf,
      zoneOpts: optionOf(TEMP_ZONES), classOpts: optionOf(HAZMAT_CLASSES), categoryOpts: optionOf(REPORT_CATEGORIES),
      reportPrintColumns: [
        { label: '报表编码', prop: 'reportCode' },
        { label: '报表名称', prop: 'reportName' },
        { label: '数据源', prop: 'dataSource' },
        { label: '导出模板', prop: 'exportTemplate' }
      ],
      tab: 'map', meta: {}, loading: false, devices: [],
      mapForm: { warehouseId: 1001 }, mapData: {}, screen: {}, screenFeed: [],
      temps: [], hazmats: [], hazmatRules: [], archives: [], archiveSamples: [],
      reports: [], reportExports: [], checkResult: null,
      tq: { tempZone: '', alarmFlag: '' },
      tf: { deviceId: '', locationId: '', tempZone: 'CHILL', temperature: '' },
      hf: { skuId: '', hazmatClass: 'FLAMMABLE', qualificationNo: '', qualificationExpire: '', storageZone: '' },
      cf: { storageZone: 'HAZ-A', skuIds: '1001,1002' },
      af: { archiveYear: 2026, rowCount: 0, storageRef: '' },
      rf: { reportCode: '', reportName: '', category: 'CUSTOM', dataSource: '', exportTemplate: '', biUrl: '' },
      tempVisible: false, hazmatVisible: false, hazmatCheckVisible: false,
      archiveVisible: false, reportVisible: false
    }
  },
  computed: {
    tempDevices () { return (this.devices || []).filter(d => d.deviceType === 'TEMP_SENSOR' && d.status === 'ONLINE') },
    tempLocations () { return (this.meta.locations || []).filter(l => l.tempZone && l.tempZone !== 'NORMAL') }
  },
  async created () {
    try { this.meta = await v56Meta() } catch (e) { this.meta = {} }
    try { const d = await devicePage({ pageNum: 1, pageSize: 100 }); this.devices = d.records || [] } catch (e) { this.devices = [] }
    await Promise.all([this.loadMap(), this.loadScreen(), this.loadTemps(), this.loadHazmat(), this.loadArchives(), this.loadReports()])
  },
  methods: {
    rowsOf (layer) {
      const set = new Set((this.mapData.cells || []).filter(c => String(c.layerNo || 0) === String(layer) && c.rowNo != null).map(c => c.rowNo))
      return Array.from(set).sort((a, b) => a - b)
    },
    colsOf (layer, row) {
      const cols = (this.mapData.cells || []).filter(c => String(c.layerNo || 0) === String(layer) && String(c.rowNo) === String(row) && c.colNo != null).map(c => c.colNo)
      const max = cols.length ? Math.max(...cols) : 0
      return Array.from({ length: Math.min(max, 20) }, (_, i) => i + 1)
    },
    findCell (layer, row, col) {
      return (this.mapData.cells || []).find(c => String(c.layerNo || 0) === String(layer) && String(c.rowNo) === String(row) && String(c.colNo) === String(col))
    },
    cellClass (c) { return c ? (c.occupied ? 'cell full' : 'cell empty') : 'cell none' },
    cellTip (c) { return c ? (c.locationCode + ' · 温区 ' + (c.tempZone || 'NORMAL') + ' · 在库 ' + c.onHandQty) : '无库位' },
    async loadMap () {
      try { this.mapData = await locationMap(this.mapForm) || {} } catch (e) { this.mapData = {} }
    },
    async loadScreen () {
      try {
        this.screen = await screenStatus() || {}
        const feeds = [
          ['库存总览', '/wms_dashboard/inventory', dashboardInventory({ warehouseId: this.mapForm.warehouseId })],
          ['作业进度', '/wms_dashboard/progress', dashboardProgress({ warehouseId: this.mapForm.warehouseId })],
          ['入库趋势', '/wms_dashboard/inbound', dashboardInbound({ warehouseId: this.mapForm.warehouseId })],
          ['出库趋势', '/wms_dashboard/outbound', dashboardOutbound({ warehouseId: this.mapForm.warehouseId })],
          ['异常预警', '/wms_dashboard/exception-alert', dashboardExceptionAlert({ warehouseId: this.mapForm.warehouseId })]
        ]
        const out = []
        for (const [name, endpoint, p] of feeds) {
          try { const d = await p; out.push({ name, endpoint, summary: JSON.stringify(d && (d.summary || d.rows || d)) }) } catch (e) { out.push({ name, endpoint, summary: '只读端点暂不可用' }) }
        }
        this.screenFeed = out
      } catch (e) { this.screen = {} }
    },
    async loadTemps () {
      this.loading = true
      try { const r = await tempSamplePage({ pageNum: 1, pageSize: 30, ...this.tq }); this.temps = r.records || [] } finally { this.loading = false }
    },
    async submitTemp () {
      if (!this.tf.deviceId || !this.tf.locationId || !this.tf.temperature) return this.$message.warning('请填写采集器、温区库位与温度')
      try { const r = await tempSample(this.tf); this.$message.success(r.alarmFlag ? '采样已记录：超标告警' : '采样已记录：正常'); this.tempVisible = false; this.loadTemps(); this.loadScreen() } catch (e) { /* ignore */ }
    },
    async loadHazmat () {
      try {
        const [a, r] = await Promise.all([hazmatPage({ pageNum: 1, pageSize: 50 }), hazmatRulePage({ pageNum: 1, pageSize: 50 })])
        this.hazmats = a.records || []
        this.hazmatRules = r.records || []
      } catch (e) { this.hazmats = []; this.hazmatRules = [] }
    },
    async submitHazmat () {
      if (!this.hf.skuId || !this.hf.storageZone) return this.$message.warning('请填写 SKU 与分区')
      try { await hazmatMaterialUpsert(this.hf); this.$message.success('危化资质已保存'); this.hazmatVisible = false; this.loadHazmat() } catch (e) { /* ignore */ }
    },
    async submitCheck () {
      const ids = String(this.cf.skuIds || '').split(/[,，\s]+/).filter(Boolean)
      try { this.checkResult = await hazmatCheck({ storageZone: this.cf.storageZone, skuIds: ids }) || {} } catch (e) { this.checkResult = null }
    },
    async loadArchives () {
      try {
        const [a, s] = await Promise.all([archivePage({ pageNum: 1, pageSize: 30 }), archiveSamplePage({ pageNum: 1, pageSize: 30 })])
        this.archives = a.records || []
        this.archiveSamples = s.records || []
      } catch (e) { this.archives = []; this.archiveSamples = [] }
    },
    async submitArchive () {
      try { const r = await archiveCreate(this.af); this.$message.success('归档已登记：' + r.archiveNo); this.archiveVisible = false; this.loadArchives() } catch (e) { /* ignore */ }
    },
    async loadReports () {
      try {
        const [r, e] = await Promise.all([reportPage({ pageNum: 1, pageSize: 50 }), reportExportPage({ pageNum: 1, pageSize: 30 })])
        this.reports = r.records || []
        this.reportExports = e.records || []
      } catch (e) { this.reports = []; this.reportExports = [] }
    },
    async submitReport () {
      if (!this.rf.reportCode || !this.rf.reportName || !this.rf.dataSource || !this.rf.exportTemplate) return this.$message.warning('请填写必填字段')
      try { await reportUpsert(this.rf); this.$message.success('报表定义已保存'); this.reportVisible = false; this.loadReports() } catch (e) { /* ignore */ }
    },
    async doExport (row) {
      try { const r = await reportExport({ reportCode: row.reportCode, exportFormat: 'CSV' }); this.$message.success('导出模板已生成：' + r.fileName); this.loadReports() } catch (e) { /* ignore */ }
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
.sub-title { font-size: 13px; font-weight: 600; color: #334155; margin: 14px 0 8px; }
.kpis { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; margin-bottom: 14px; }
.kpi { background: #fff; border: 1px solid #edf0f6; border-radius: 8px; padding: 12px 14px; }
.kpi label { font-size: 12px; color: #8a94a6; }
.kpi b { display: block; font-size: 22px; margin-top: 6px; color: #1e293b; }
.kpi.hl b { color: #e1251b; }
.kpi small { font-size: 11px; color: #8a94a6; font-weight: 400; }
.grid-2d { background: #fafbfe; border: 1px solid #edf0f6; border-radius: 8px; padding: 10px 12px; margin-bottom: 10px; }
.grid-title { font-size: 12px; color: #475569; font-weight: 600; margin-bottom: 8px; }
.grid-row { display: flex; align-items: center; gap: 5px; margin-bottom: 5px; }
.row-label { width: 48px; font-size: 11px; color: #8a94a6; }
.cell { display: inline-flex; align-items: center; justify-content: center; width: 32px; height: 28px; border-radius: 5px; font-size: 11px; border: 1px solid #e2e8f0; }
.cell.empty { background: #fff; color: #64748b; }
.cell.full { background: #fdecec; border-color: #f5b7b7; color: #e1251b; font-weight: 600; }
.cell.none { background: #f1f5f9; border-style: dashed; color: #cbd5e1; }
.check-box { margin-top: 10px; padding: 10px 12px; border-radius: 6px; font-size: 12px; }
.check-box.ok { background: #e9f9ef; color: #1a9e54; }
.check-box.bad { background: #fdecec; color: #e1251b; }
.check-box ul { margin: 6px 0 0 18px; }
</style>
