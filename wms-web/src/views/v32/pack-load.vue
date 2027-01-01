<template>
  <div class="v32-page">
    <div class="v32-head">
      <div>
        <h2>现场节点 · 打包称重与集货装车</h2>
        <p>理论重量 5% 偏差拦截、面单贴标（WMS&nbsp;PACKED）与集货封签发运（F-03 / F-04）</p>
      </div>
      <el-button size="small" icon="el-icon-refresh" @click="refresh">刷新</el-button>
    </div>

    <el-tabs v-model="tab" @tab-click="refresh">
      <!-- 打包称重 -->
      <el-tab-pane label="打包称重" name="pkg">
        <div class="filter">
          <el-input v-model="pkgFilter.orderId" size="mini" clearable placeholder="出库单ID" style="width: 150px" @change="loadPkgs" />
          <el-select v-model="pkgFilter.status" size="mini" clearable placeholder="状态" style="width: 160px" @change="loadPkgs">
            <el-option v-for="s in pkgStatuses" :key="s" :label="s" :value="s" />
          </el-select>
          <el-button type="primary" size="mini" icon="el-icon-plus" @click="openPkg">新建包裹</el-button>
        </div>
        <el-table :data="pkgs" size="mini" border v-loading="loading">
          <el-table-column prop="package_no" label="包裹号" min-width="150" />
          <el-table-column prop="order_no" label="出库单号" min-width="140" />
          <el-table-column prop="order_id" label="出库单ID" width="100" />
          <el-table-column prop="theory_weight" label="理论重量" width="100" />
          <el-table-column prop="actual_weight" label="实测重量" width="100" />
          <el-table-column prop="weight_tolerance_pct" label="容差%" width="80" />
          <el-table-column prop="status" label="状态" width="140">
            <template slot-scope="{ row }">
              <el-tag size="mini" :type="pkgTag(row.status)">{{ row.status }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="operator" label="作业员" width="100" />
          <el-table-column label="操作" width="220" align="center">
            <template slot-scope="{ row }">
              <el-button type="text" size="mini" @click="openWeight(row)">称重</el-button>
              <el-button type="text" size="mini" :disabled="row.status !== 'WEIGHT_OK' && row.status !== 'PACKED'" @click="doLabel(row)">贴标</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- 集货装车 -->
      <el-tab-pane label="集货装车" name="load">
        <div class="filter">
          <el-select v-model="loadFilter.status" size="mini" clearable placeholder="状态" style="width: 140px" @change="loadLoads">
            <el-option v-for="s in ['LOADING', 'SEALED', 'SHIPPED']" :key="s" :label="s" :value="s" />
          </el-select>
          <el-button type="primary" size="mini" icon="el-icon-plus" @click="openLoad">新建装车单</el-button>
        </div>
        <el-table :data="loads" size="mini" border v-loading="loading">
          <el-table-column prop="load_no" label="装车单号" min-width="150" />
          <el-table-column prop="warehouse_id" label="仓库ID" width="100" />
          <el-table-column prop="carrier" label="承运商" width="110" />
          <el-table-column prop="vehicle_no" label="车牌" width="110" />
          <el-table-column prop="driver" label="司机" width="100" />
          <el-table-column prop="seal_no" label="封签号" width="120" />
          <el-table-column prop="status" label="状态" width="110">
            <template slot-scope="{ row }">
              <el-tag size="mini" :type="row.status === 'SHIPPED' ? 'success' : (row.status === 'SEALED' ? 'warning' : 'info')">{{ row.status }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="330" align="center">
            <template slot-scope="{ row }">
              <el-button type="text" size="mini" @click="viewItems(row)">集货明细</el-button>
              <el-button v-if="row.status === 'LOADING'" type="text" size="mini" @click="openAddItems(row)">添加明细</el-button>
              <el-button v-if="row.status === 'LOADING'" type="text" size="mini" @click="doSeal(row)">封签</el-button>
              <el-button v-if="row.status === 'SEALED'" type="text" size="mini" @click="doShip(row)">发运</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <!-- 新建包裹 -->
    <el-dialog title="新建包裹" :visible.sync="pkgDlg" width="500px">
      <el-form label-width="110px" size="small">
        <el-form-item label="出库单ID"><el-input v-model="pkgForm.orderId" /></el-form-item>
        <el-form-item label="容差%(可选)"><el-input v-model="pkgForm.weightTolerancePct" placeholder="默认 5.00" /></el-form-item>
        <el-form-item label="箱内明细(JSON)">
          <el-input v-model="pkgForm.itemsText" type="textarea" :rows="4"
                    placeholder='[{"skuId":1001,"qty":10}]' />
        </el-form-item>
      </el-form>
      <span slot="footer">
        <el-button size="small" @click="pkgDlg = false">取消</el-button>
        <el-button size="small" type="primary" @click="savePkg">创建</el-button>
      </span>
    </el-dialog>

    <!-- 称重 -->
    <el-dialog title="称重" :visible.sync="weightDlg" width="400px">
      <p class="tip">理论重量 <b>{{ weightRow.theory_weight }}</b>，偏差超过 {{ weightRow.weight_tolerance_pct }}% 将置为 WEIGHT_MISMATCH 并拦截装车</p>
      <el-input v-model="weightForm.actualWeight" placeholder="实测重量(kg)" />
      <span slot="footer">
        <el-button size="small" @click="weightDlg = false">取消</el-button>
        <el-button size="small" type="primary" @click="saveWeight">提交称重</el-button>
      </span>
    </el-dialog>

    <!-- 贴标结果 -->
    <el-dialog title="面单 / 装箱单" :visible.sync="labelDlg" width="520px">
      <div class="label-html" v-html="labelHtml"></div>
      <span slot="footer">
        <el-button size="small" type="primary" @click="printLabel">打印</el-button>
      </span>
    </el-dialog>

    <!-- 新建装车单 -->
    <el-dialog title="新建装车单" :visible.sync="loadDlg" width="460px">
      <el-form label-width="90px" size="small">
        <el-form-item label="仓库ID"><el-input v-model="loadForm.warehouseId" placeholder="默认 1001" /></el-form-item>
        <el-form-item label="承运商"><el-input v-model="loadForm.carrier" /></el-form-item>
        <el-form-item label="车牌"><el-input v-model="loadForm.vehicleNo" /></el-form-item>
        <el-form-item label="司机"><el-input v-model="loadForm.driver" /></el-form-item>
      </el-form>
      <span slot="footer">
        <el-button size="small" @click="loadDlg = false">取消</el-button>
        <el-button size="small" type="primary" @click="saveLoad">创建</el-button>
      </span>
    </el-dialog>

    <!-- 集货明细 -->
    <el-dialog :title="itemsTitle" :visible.sync="itemsDlg" width="560px">
      <div v-if="!adding" style="margin-bottom: 8px">
        <span class="tip">共 {{ items.length }} 条集货明细</span>
      </div>
      <div v-if="adding">
        <el-input v-model="itemsText" type="textarea" :rows="4" placeholder='[{"orderId":1001,"packageId":123,"stagingLocation":"ST-A"}]' />
        <el-button size="small" type="primary" style="margin-top: 8px" @click="saveItems">提交明细</el-button>
      </div>
      <el-table :data="items" size="mini" border>
        <el-table-column prop="order_no" label="出库单号" min-width="140" />
        <el-table-column prop="package_id" label="包裹ID" min-width="120" />
        <el-table-column prop="staging_location" label="集货位" width="100" />
        <el-table-column prop="loaded_at" label="集货时间" width="160" />
      </el-table>
    </el-dialog>
  </div>
</template>

<script>
import {
  packagePage, packageCreate, packageWeight, packageLabel,
  loadPage, loadCreate, loadItems, loadAddItems, loadSeal, loadShip
} from '@/api/wms_v32'
import { printA4Html } from '@/utils/a4-print'

export default {
  name: 'V32PackLoad',
  data () {
    return {
      tab: 'pkg',
      loading: false,
      pkgs: [],
      pkgStatuses: ['CREATED', 'WEIGHT_OK', 'WEIGHT_MISMATCH', 'PACKED', 'LOADED'],
      pkgFilter: { orderId: '', status: '' },
      pkgDlg: false,
      pkgForm: { orderId: '', weightTolerancePct: '', itemsText: '[{"skuId":1001,"qty":10}]' },
      weightDlg: false,
      weightRow: {},
      weightForm: { actualWeight: '' },
      labelDlg: false,
      labelHtml: '',
      loads: [],
      loadFilter: { status: '' },
      loadDlg: false,
      loadForm: { warehouseId: '', carrier: '', vehicleNo: '', driver: '' },
      itemsDlg: false,
      itemsTitle: '集货明细',
      adding: false,
      itemsText: '[{"orderId":1001}]',
      items: [],
      currentLoad: {}
    }
  },
  mounted () { this.refresh() },
  methods: {
    refresh () {
      if (this.tab === 'pkg') this.loadPkgs()
      else this.loadLoads()
    },
    async loadPkgs () {
      this.loading = true
      try {
        const res = await packagePage({
          orderId: this.pkgFilter.orderId || undefined,
          status: this.pkgFilter.status || undefined
        })
        this.pkgs = (res.data && res.data.records) || []
      } finally { this.loading = false }
    },
    async loadLoads () {
      this.loading = true
      try {
        const res = await loadPage({ status: this.loadFilter.status || undefined })
        this.loads = (res.data && res.data.records) || []
      } finally { this.loading = false }
    },
    openPkg () {
      this.pkgForm = { orderId: '', weightTolerancePct: '', itemsText: '[{"skuId":1001,"qty":10}]' }
      this.pkgDlg = true
    },
    async savePkg () {
      let items
      try { items = JSON.parse(this.pkgForm.itemsText) } catch (e) { return this.$message.error('箱内明细不是合法 JSON') }
      const body = { orderId: this.pkgForm.orderId, items }
      if (this.pkgForm.weightTolerancePct !== '') body.weightTolerancePct = this.pkgForm.weightTolerancePct
      const res = await packageCreate(body)
      this.$message.success(`包裹 ${res.data.packageNo} 已创建，理论重量 ${res.data.theoryWeight}`)
      this.pkgDlg = false
      this.loadPkgs()
    },
    openWeight (row) {
      this.weightRow = row
      this.weightForm.actualWeight = row.theory_weight
      this.weightDlg = true
    },
    async saveWeight () {
      try {
        const res = await packageWeight(this.weightRow.id, this.weightForm.actualWeight)
        this.$message.success(`称重通过，偏差率 ${res.data.deviationPct}%`)
        this.weightDlg = false
      } finally { this.loadPkgs() }
    },
    async doLabel (row) {
      const res = await packageLabel(row.id, { templateCode: 'TPL-PACKAGE' })
      this.labelHtml = res.data.html || ''
      this.labelDlg = true
      this.loadPkgs()
    },
    printLabel () {
      // 面单统一在 A4 纸上输出，保留模板自身尺寸与样式，避免非 A4 纸张导致打印截断
      printA4Html(`<div class="a4-label-wrap">${this.labelHtml || ''}</div>`, '面单 / 装箱单')
    },
    openLoad () {
      this.loadForm = { warehouseId: '', carrier: '', vehicleNo: '', driver: '' }
      this.loadDlg = true
    },
    async saveLoad () {
      const res = await loadCreate(this.loadForm)
      this.$message.success(`装车单 ${res.data.loadNo} 已创建`)
      this.loadDlg = false
      this.loadLoads()
    },
    async viewItems (row) {
      this.currentLoad = row
      this.adding = false
      this.itemsTitle = `集货明细 · ${row.load_no}`
      const res = await loadItems(row.id)
      this.items = (res.data && res.data.records) || []
      this.itemsDlg = true
    },
    openAddItems (row) {
      this.currentLoad = row
      this.items = []
      this.adding = true
      this.itemsTitle = `添加集货明细 · ${row.load_no}`
      this.itemsText = '[{"orderId":1001}]'
      this.itemsDlg = true
    },
    async saveItems () {
      let items
      try { items = JSON.parse(this.itemsText) } catch (e) { return this.$message.error('集货明细不是合法 JSON') }
      const res = await loadAddItems(this.currentLoad.id, items)
      this.$message.success(`已添加 ${res.data.added} 条`)
      this.adding = false
      this.itemsDlg = false
      this.loadLoads()
    },
    doSeal (row) {
      this.$prompt('请输入封签号', `封签 · ${row.load_no}`, { inputPattern: /\S+/, inputErrorMessage: '封签号不能为空' })
        .then(async ({ value }) => {
          await loadSeal(row.id, value)
          this.$message.success('已封签')
          this.loadLoads()
        }).catch(() => {})
    },
    doShip (row) {
      this.$confirm(`确认对装车单 ${row.load_no} 发运？将逐单复用发运幂等。`, '发运确认', { type: 'warning' })
        .then(async () => {
          await loadShip(row.id, {})
          this.$message.success('发运成功')
          this.loadLoads()
        }).catch(() => {})
    },
    pkgTag (s) {
      if (s === 'PACKED' || s === 'LOADED' || s === 'WEIGHT_OK') return 'success'
      if (s === 'WEIGHT_MISMATCH') return 'danger'
      return 'info'
    }
  }
}
</script>

<style scoped>
.v32-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v32-head { display: flex; justify-content: space-between; align-items: flex-end; margin-bottom: 10px; }
.v32-head h2 { margin: 0; font-size: 20px; color: #1f2a44; }
.v32-head p { margin: 4px 0 0; font-size: 12px; color: #8792a8; }
.filter { display: flex; gap: 8px; margin-bottom: 10px; align-items: center; flex-wrap: wrap; }
.tip { font-size: 12px; color: #5a6478; margin: 0 0 10px; }
.label-html { border: 1px dashed #d9e1ee; padding: 12px; min-height: 120px; background: #fff; }
</style>
