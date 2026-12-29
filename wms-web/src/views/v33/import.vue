<template>
  <div class="v32-page">
    <div class="v32-head">
      <div>
        <h2>主数据 Excel 导入向导</h2>
        <p>仓库 / 库区 / 库位 / SKU / 货主五类档案：模板下载 → 试运行校验（不落库）→ 幂等提交 → 批次行级留痕（F-04）</p>
      </div>
      <div class="head-actions">
        <el-select v-model="masterType" size="small" style="width: 140px">
          <el-option label="SKU 商品" value="SKU" />
          <el-option label="WAREHOUSE 仓库" value="WAREHOUSE" />
          <el-option label="ZONE 库区" value="ZONE" />
          <el-option label="LOCATION 库位" value="LOCATION" />
          <el-option label="OWNER 货主" value="OWNER" />
        </el-select>
        <el-button size="small" icon="el-icon-download" @click="doTemplate">下载模板</el-button>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <div class="upload-row">
        <el-upload action="#" :auto-upload="false" :limit="1" :file-list="fileList"
          :on-change="onFileChange" :on-remove="onFileRemove" accept=".xlsx,.xls">
          <el-button size="small" type="primary" icon="el-icon-upload2">选择 Excel 文件</el-button>
          <div slot="tip" class="tip">仅第一个 Sheet，表头需与模板完全一致，单文件 ≤ 2000 行</div>
        </el-upload>
        <div class="actions">
          <el-button size="small" :disabled="!file" :loading="busy" @click="doPreview">试运行校验</el-button>
          <el-button size="small" type="primary" :disabled="!file" :loading="busy" @click="doCommit">提交导入</el-button>
        </div>
      </div>

      <div v-if="result" class="result">
        <div class="chips">
          <el-tag size="mini">总行 {{ result.totalRows }}</el-tag>
          <el-tag size="mini" type="success">新增 {{ result.inserted }}</el-tag>
          <el-tag size="mini" type="warning">更新 {{ result.updated }}</el-tag>
          <el-tag size="mini" type="danger">失败 {{ result.failed }}</el-tag>
          <el-tag v-if="result.duplicated" size="mini" type="info">重复文件回放：{{ result.batchNo || '' }}</el-tag>
        </div>
        <el-table :data="result.rows || []" size="mini" border max-height="320" style="margin-top: 8px">
          <el-table-column prop="rowNo" label="行号" width="70" />
          <el-table-column prop="rowKey" label="业务键" min-width="130" />
          <el-table-column prop="action" label="动作" width="100">
            <template slot-scope="{ row }">
              <el-tag size="mini" :type="row.action === 'FAILED' ? 'danger' : (row.action === 'UPDATED' ? 'warning' : 'success')">{{ row.action }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="message" label="说明" min-width="240" show-overflow-tooltip />
        </el-table>
      </div>
    </el-card>

    <el-card shadow="never" class="box" style="margin-top: 12px">
      <div class="sub-head">
        <span>导入批次</span>
        <el-button size="mini" icon="el-icon-refresh" @click="loadBatches">刷新</el-button>
      </div>
      <el-table :data="batches" size="mini" border v-loading="loading">
        <el-table-column prop="batchNo" label="批次号" min-width="150" />
        <el-table-column prop="masterType" label="类型" width="110" />
        <el-table-column prop="fileName" label="文件名" min-width="160" show-overflow-tooltip />
        <el-table-column prop="total" label="总行" width="70" />
        <el-table-column prop="inserted" label="新增" width="70" />
        <el-table-column prop="updated" label="更新" width="70" />
        <el-table-column prop="skipped" label="跳过" width="70" />
        <el-table-column prop="failed" label="失败" width="70" />
        <el-table-column prop="status" label="状态" width="90" />
        <el-table-column prop="operator" label="操作人" width="90" />
        <el-table-column prop="createTime" label="创建时间" width="150" />
        <el-table-column label="操作" width="80" fixed="right">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" @click="showBatch(row)">明细</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination small layout="total, prev, pager, next" :total="batchTotal" :page-size="20"
        :current-page="batchPage" @current-change="p => { batchPage = p; loadBatches() }" style="margin-top: 8px" />
    </el-card>

    <el-dialog title="批次行结果" :visible.sync="detailVisible" width="760px">
      <el-table :data="detail.rows || []" size="mini" border max-height="420">
        <el-table-column prop="rowNo" label="行号" width="70" />
        <el-table-column prop="rowKey" label="业务键" min-width="130" />
        <el-table-column prop="action" label="动作" width="100" />
        <el-table-column prop="message" label="说明" min-width="240" show-overflow-tooltip />
      </el-table>
    </el-dialog>
  </div>
</template>

<script>
import {
  downloadTemplate, importPreview, importCommit, importPage, importDetail
} from '@/api/wms_v33'

export default {
  name: 'V33Import',
  data () {
    return {
      masterType: 'SKU', file: null, fileList: [],
      busy: false, loading: false, result: null,
      batches: [], batchTotal: 0, batchPage: 1,
      detailVisible: false, detail: {}
    }
  },
  mounted () { this.loadBatches() },
  methods: {
    onFileChange (file) {
      this.file = file.raw
      this.fileList = [file]
      this.result = null
    },
    onFileRemove () {
      this.file = null
      this.fileList = []
      this.result = null
    },
    async doTemplate () {
      try {
        await downloadTemplate(this.masterType)
      } catch (e) { /* 拦截器已提示 */ }
    },
    async doPreview () {
      if (!this.file) return
      this.busy = true
      try {
        this.result = (await importPreview(this.masterType, this.file)).data || {}
        this.$message.success('试运行完成（未写入数据库）')
      } finally { this.busy = false }
    },
    async doCommit () {
      if (!this.file) return
      this.busy = true
      try {
        this.result = (await importCommit(this.masterType, this.file)).data || {}
        if (this.result.duplicated) {
          this.$message.info('同一文件已导入过，回放首次批次，未重复写入')
        } else {
          this.$message.success(`导入完成：新增 ${this.result.inserted} / 更新 ${this.result.updated} / 失败 ${this.result.failed}`)
        }
        this.loadBatches()
      } finally { this.busy = false }
    },
    async loadBatches () {
      this.loading = true
      try {
        const d = (await importPage({ pageNum: this.batchPage })).data || {}
        this.batches = d.records || []
        this.batchTotal = d.total || 0
      } finally { this.loading = false }
    },
    async showBatch (row) {
      this.detail = (await importDetail(row.batchNo)).data || {}
      this.detailVisible = true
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
.box { border-radius: 4px; }
.upload-row { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; flex-wrap: wrap; }
.actions { display: flex; gap: 8px; }
.chips { display: flex; gap: 8px; flex-wrap: wrap; }
.tip { font-size: 12px; color: #8792a8; margin-top: 6px; }
.sub-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px; font-size: 14px; font-weight: 600; color: #1f2a44; }
</style>
