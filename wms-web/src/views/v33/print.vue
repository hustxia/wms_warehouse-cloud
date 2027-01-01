<template>
  <div class="v32-page">
    <div class="v32-head">
      <div>
        <h2>打印机与打印任务</h2>
        <p>打印机档案 + 服务端模板渲染 + 任务留痕；本版不接硬件驱动，由浏览器完成实际打印（F-03）</p>
      </div>
      <div class="head-actions">
        <el-button size="small" type="primary" icon="el-icon-printer" @click="openRender">渲染打印任务</el-button>
        <el-button size="small" icon="el-icon-refresh" @click="load">刷新</el-button>
      </div>
    </div>

    <el-tabs v-model="tab" type="card" @tab-click="load">
      <el-tab-pane label="打印机档案" name="printers">
        <el-table :data="printers" size="mini" border v-loading="loading">
          <el-table-column prop="printerCode" label="编码" min-width="120" />
          <el-table-column prop="printerName" label="名称" min-width="140" />
          <el-table-column prop="warehouseId" label="仓库" width="90" />
          <el-table-column prop="printerType" label="类型" width="100" />
          <el-table-column prop="connectionType" label="连接" width="90" />
          <el-table-column prop="address" label="地址" min-width="130" show-overflow-tooltip />
          <el-table-column label="默认" width="70">
            <template slot-scope="{ row }"><el-tag size="mini" :type="row.isDefault === 1 ? 'success' : 'info'">{{ row.isDefault === 1 ? '是' : '否' }}</el-tag></template>
          </el-table-column>
          <el-table-column label="状态" width="70">
            <template slot-scope="{ row }"><el-tag size="mini" :type="row.status === 1 ? 'success' : 'info'">{{ row.status === 1 ? '启用' : '停用' }}</el-tag></template>
          </el-table-column>
          <el-table-column label="操作" width="200" fixed="right">
            <template slot-scope="{ row }">
              <el-button size="mini" type="text" @click="openPrinter(row)">编辑</el-button>
              <el-button size="mini" type="text" :disabled="row.status !== 1 || row.isDefault === 1" @click="setDefault(row)">设默认</el-button>
              <el-button size="mini" type="text" class="danger-btn" @click="removePrinter(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>
        <el-pagination small layout="total, prev, pager, next" :total="printerTotal" :page-size="20"
          :current-page="printerPage" @current-change="p => { printerPage = p; load() }" style="margin-top: 8px" />
      </el-tab-pane>

      <el-tab-pane label="打印任务" name="jobs">
        <div class="filter">
          <el-select v-model="jobFilter.docType" size="mini" clearable placeholder="单据类型" style="width: 130px">
            <el-option label="OUTBOUND" value="OUTBOUND" /><el-option label="INBOUND" value="INBOUND" />
            <el-option label="PACKAGE" value="PACKAGE" /><el-option label="SHIPMENT" value="SHIPMENT" />
          </el-select>
          <el-select v-model="jobFilter.status" size="mini" clearable placeholder="状态" style="width: 120px">
            <el-option label="PENDING" value="PENDING" /><el-option label="PRINTED" value="PRINTED" /><el-option label="FAILED" value="FAILED" />
          </el-select>
          <el-input v-model="jobFilter.docNo" size="mini" clearable placeholder="单据号" style="width: 150px" />
          <el-button size="mini" @click="load">查询</el-button>
          <el-button size="mini" type="primary" icon="el-icon-download" @click="exportJobs">导出 CSV</el-button>
        </div>
        <el-table :data="jobs" size="mini" border v-loading="loading">
          <el-table-column prop="jobNo" label="任务号" min-width="130" />
          <el-table-column prop="docType" label="单据类型" width="100" />
          <el-table-column prop="docNo" label="单据号" min-width="130" />
          <el-table-column prop="templateCode" label="模板" width="120" />
          <el-table-column prop="printerCode" label="打印机" width="120" />
          <el-table-column prop="copies" label="份数" width="60" />
          <el-table-column prop="status" label="状态" width="90" />
          <el-table-column prop="printedBy" label="打印人" width="90" />
          <el-table-column prop="printedAt" label="打印时间" width="150" />
          <el-table-column label="操作" width="190" fixed="right">
            <template slot-scope="{ row }">
              <el-button size="mini" type="text" @click="showJob(row)">查看</el-button>
              <el-button size="mini" type="text" :disabled="row.status !== 'PENDING'" @click="markJob(row, 'printed')">已打印</el-button>
              <el-button size="mini" type="text" class="danger-btn" :disabled="row.status !== 'PENDING'" @click="markJob(row, 'failed')">失败</el-button>
            </template>
          </el-table-column>
        </el-table>
        <el-pagination small layout="total, prev, pager, next" :total="jobTotal" :page-size="20"
          :current-page="jobPage" @current-change="p => { jobPage = p; load() }" style="margin-top: 8px" />
      </el-tab-pane>
    </el-tabs>

    <el-dialog :title="printerForm.id ? '编辑打印机' : '新增打印机'" :visible.sync="printerVisible" width="520px">
      <el-form :model="printerForm" label-width="100px" size="small">
        <el-form-item label="打印机编码" required><el-input v-model="printerForm.printerCode" /></el-form-item>
        <el-form-item label="打印机名称" required><el-input v-model="printerForm.printerName" /></el-form-item>
        <el-form-item label="仓库ID"><el-input v-model="printerForm.warehouseId" /></el-form-item>
        <el-form-item label="类型">
          <el-select v-model="printerForm.printerType" style="width: 100%">
            <el-option label="标签 LABEL" value="LABEL" /><el-option label="A4" value="A4" /><el-option label="针式 DOT_MATRIX" value="DOT_MATRIX" />
          </el-select>
        </el-form-item>
        <el-form-item label="连接方式">
          <el-select v-model="printerForm.connectionType" style="width: 100%">
            <el-option label="USB" value="USB" /><el-option label="NET" value="NET" /><el-option label="SERIAL" value="SERIAL" />
          </el-select>
        </el-form-item>
        <el-form-item label="地址"><el-input v-model="printerForm.address" /></el-form-item>
        <el-form-item label="默认机"><el-switch v-model="printerForm.isDefault" :active-value="1" :inactive-value="0" /></el-form-item>
        <el-form-item label="状态"><el-switch v-model="printerForm.status" :active-value="1" :inactive-value="0" active-text="启用" inactive-text="停用" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="printerForm.remark" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="printerVisible = false">取消</el-button>
        <el-button size="small" type="primary" @click="savePrinter">保存</el-button>
      </div>
    </el-dialog>

    <el-dialog title="渲染打印任务" :visible.sync="renderVisible" width="520px">
      <el-form :model="renderForm" label-width="100px" size="small">
        <el-form-item label="单据类型" required>
          <el-select v-model="renderForm.docType" style="width: 100%">
            <el-option label="出库单 OUTBOUND" value="OUTBOUND" /><el-option label="入库单 INBOUND" value="INBOUND" />
            <el-option label="包裹 PACKAGE" value="PACKAGE" /><el-option label="发货单 SHIPMENT" value="SHIPMENT" />
          </el-select>
        </el-form-item>
        <el-form-item label="单据ID" required><el-input v-model="renderForm.docId" placeholder="WMS 单据主键" /></el-form-item>
        <el-form-item label="模板编码" required><el-input v-model="renderForm.templateCode" placeholder="来自 V3.1 标签模板" /></el-form-item>
        <el-form-item label="打印机">
          <el-select v-model="renderForm.printerCode" clearable placeholder="留空使用默认机" style="width: 100%">
            <el-option v-for="p in options" :key="p.printerCode" :label="p.printerName + ' (' + p.printerCode + ')'" :value="p.printerCode" />
          </el-select>
        </el-form-item>
        <el-form-item label="份数"><el-input-number v-model="renderForm.copies" :min="1" :max="99" size="small" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="renderVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="busy" @click="doRender">渲染</el-button>
      </div>
    </el-dialog>

    <el-dialog title="打印任务详情" :visible.sync="jobVisible" width="700px">
      <div class="tip" v-if="currentJob">任务 {{ currentJob.jobNo }} · 模板 {{ currentJob.templateCode }} · 状态 {{ currentJob.status }}</div>
      <div class="preview" v-html="currentJob && currentJob.renderedHtml"></div>
      <div slot="footer">
        <el-button size="small" @click="jobVisible = false">关闭</el-button>
        <el-button size="small" type="primary" icon="el-icon-printer" @click="printJob">A4 打印</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  printerPage, printerOptions, printerCreate, printerUpdate, printerDelete, printerDefault,
  printJobRender, printJobPage, printJobDetail, printJobPrinted, printJobFailed, exportPrintJobs
} from '@/api/wms_v33'
import { printA4Html } from '@/utils/a4-print'

export default {
  name: 'V33Print',
  data () {
    return {
      tab: 'printers', loading: false, busy: false,
      printers: [], printerTotal: 0, printerPage: 1,
      jobs: [], jobTotal: 0, jobPage: 1,
      jobFilter: { docType: '', status: '', docNo: '' },
      options: [],
      printerVisible: false, printerForm: {},
      renderVisible: false, renderForm: { docType: 'OUTBOUND', copies: 1 },
      jobVisible: false, currentJob: {}
    }
  },
  mounted () { this.load() },
  methods: {
    async load () {
      this.loading = true
      try {
        this.options = (await printerOptions()).data || []
        if (this.tab === 'printers') {
          const d = (await printerPage({ pageNum: this.printerPage })).data || {}
          this.printers = d.records || []
          this.printerTotal = d.total || 0
        } else {
          const d = (await printJobPage({ pageNum: this.jobPage, ...this.jobFilter })).data || {}
          this.jobs = d.records || []
          this.jobTotal = d.total || 0
        }
      } finally { this.loading = false }
    },
    openPrinter (row) {
      this.printerForm = row ? { ...row } : { printerType: 'LABEL', connectionType: 'NET', isDefault: 0, status: 1 }
      this.printerVisible = true
    },
    async savePrinter () {
      if (!this.printerForm.printerCode || !this.printerForm.printerName) {
        this.$message.warning('编码与名称必填')
        return
      }
      if (this.printerForm.id) await printerUpdate(this.printerForm)
      else await printerCreate(this.printerForm)
      this.$message.success('已保存')
      this.printerVisible = false
      this.load()
    },
    async setDefault (row) {
      await printerDefault(row.id)
      this.$message.success('已设为默认打印机')
      this.load()
    },
    async removePrinter (row) {
      await this.$confirm(`确认删除打印机 ${row.printerCode}？`, '提示', { type: 'warning' })
      await printerDelete(row.id)
      this.$message.success('已删除')
      this.load()
    },
    openRender () {
      this.renderForm = { docType: 'OUTBOUND', copies: 1 }
      this.renderVisible = true
    },
    async doRender () {
      this.busy = true
      try {
        const d = (await printJobRender(this.renderForm)).data || {}
        this.$message.success(`任务 ${d.jobNo || ''} 已生成${d.duplicated ? '（幂等回放）' : ''}`)
        this.renderVisible = false
        this.tab = 'jobs'
        await this.load()
        if (d.html) {
          this.currentJob = { ...d, renderedHtml: d.html }
          this.jobVisible = true
        }
      } finally { this.busy = false }
    },
    async showJob (row) {
      this.currentJob = (await printJobDetail(row.id)).data || row
      this.jobVisible = true
    },
    printJob () {
      const html = this.currentJob && this.currentJob.renderedHtml
      if (!html) return this.$message.warning('该打印任务暂无渲染内容')
      printA4Html(html, `打印任务 ${this.currentJob.jobNo || ''}`)
    },
    async markJob (row, action) {
      if (action === 'printed') await printJobPrinted(row.id)
      else await printJobFailed(row.id, '人工标记失败')
      this.$message.success('已回写状态')
      this.load()
    },
    async exportJobs () {
      try { await exportPrintJobs(this.jobFilter) } catch (e) { /* 已提示 */ }
    }
  }
}
</script>

<style scoped>
.v32-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v32-head { display: flex; justify-content: space-between; align-items: flex-end; margin-bottom: 10px; flex-wrap: wrap; gap: 10px; }
.v32-head h2 { margin: 0; font-size: 20px; color: #1f2a44; }
.v32-head p { margin: 4px 0 0; font-size: 12px; color: #8792a8; }
.head-actions { display: flex; gap: 8px; }
.filter { display: flex; gap: 8px; margin-bottom: 10px; align-items: center; flex-wrap: wrap; }
.tip { font-size: 12px; color: #5a6478; margin-bottom: 8px; }
.danger-btn { color: #e1251b; }
.preview { border: 1px solid #e5e9f2; padding: 12px; max-height: 420px; overflow: auto; background: #fff; }
</style>
