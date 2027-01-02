<template>
  <div class="v80-page">
    <div class="v80-head">
      <div>
        <h2>包装单位换算（列转行）</h2>
        <p>M1-11 SKU × 包装单位 → 基本单位系数（加规则零 DDL）· 系数优先级：SKU 专属 → SKU 0 通用 → 包装单位自身 · 折算只在显式传 packQty/packUnitId 时生效，缺省口径与既有收货一致</p>
      </div>
      <div>
        <el-button size="small" type="primary" @click="openCreate">新增换算行</el-button>
        <el-button size="small" @click="reload">刷新</el-button>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <div class="bar">
        <el-select v-model="q.skuId" size="small" clearable filterable placeholder="SKU" style="width: 220px">
          <el-option v-for="s in skus" :key="s.id" :label="s.skuCode + ' ' + (s.skuName || '')" :value="s.id" />
        </el-select>
        <el-select v-model="q.unitId" size="small" clearable placeholder="包装单位" style="width: 170px">
          <el-option v-for="u in packUnits" :key="u.id" :label="u.unitName + '（' + u.unitCode + '）'" :value="u.id" />
        </el-select>
        <el-input v-model="q.keyword" size="small" clearable placeholder="单位名称关键字" style="width: 170px" />
        <el-select v-model="q.status" size="small" clearable placeholder="状态" style="width: 120px">
          <el-option v-for="o in statusOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-button size="small" type="primary" @click="load">查询</el-button>
        <el-button size="small" @click="reset">重置</el-button>
      </div>
      <el-table :data="records" size="mini" border v-loading="loading">
        <el-table-column label="SKU" min-width="210">
          <template slot-scope="{ row }">
            {{ row.skuCode ? (row.skuCode + ' ' + (row.skuName || '')) : '全 SKU 通用（兜底）' }}
          </template>
        </el-table-column>
        <el-table-column label="包装单位" min-width="170">
          <template slot-scope="{ row }">{{ row.unitName }}（{{ row.unitCode }}）</template>
        </el-table-column>
        <el-table-column label="换算系数（1 单位 = ? 基本单位）" min-width="230" class-name="num">
          <template slot-scope="{ row }">
            <b>{{ fmtRate(row.convRate) }}</b>
            <span class="muted">　{{ row.baseUnit }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(ENABLE_STATUSES, row.status)">{{ labelOf(ENABLE_STATUSES, row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="remark" label="备注" min-width="200" show-overflow-tooltip />
        <el-table-column label="更新" min-width="160">
          <template slot-scope="{ row }">{{ row.updateBy || row.createBy }} / {{ row.updateTime || row.createTime }}</template>
        </el-table-column>
        <el-table-column label="操作" width="140">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" @click="openEdit(row)">编辑</el-button>
            <el-button size="mini" type="text" style="color: #f56c6c" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager">
        <el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize"
          @current-change="p => { q.pageNum = p; load() }" />
      </div>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="sub-head">折算预览（只读：系数与结果由服务端计算，前端不可改写）</div>
      <div class="bar">
        <el-select v-model="calc.skuId" size="small" filterable placeholder="SKU" style="width: 220px" @change="loadSkuConvs">
          <el-option v-for="s in skus" :key="s.id" :label="s.skuCode + ' ' + (s.skuName || '')" :value="s.id" />
        </el-select>
        <el-select v-model="calc.packUnitId" size="small" placeholder="包装单位" style="width: 200px">
          <el-option v-for="u in skuConvs" :key="u.unitId" :label="u.unitName + ' × ' + fmtRate(u.convRate)" :value="u.unitId" />
        </el-select>
        <el-input v-model="calc.packQty" size="small" placeholder="包装数量（如 3 箱）" style="width: 180px" />
        <el-button size="small" type="primary" :loading="calculating" @click="doCalc">折算</el-button>
      </div>
      <el-table v-if="calcResults.length" :data="calcResults" size="mini" border>
        <el-table-column prop="source" label="数据来源" width="130" />
        <el-table-column prop="convRate" label="换算系数" width="120" class-name="num" />
        <el-table-column prop="packQty" label="包装数量" width="120" class-name="num" />
        <el-table-column prop="baseQty" label="基本单位数量" width="150" class-name="num" />
        <el-table-column prop="hint" label="说明" min-width="320" show-overflow-tooltip />
      </el-table>
      <div v-else class="muted">选择 SKU / 包装单位并填入包装数量后点「折算」，会同时对比主数据折算（/wms_master/v80/pack-conv/resolve）与入库侧折算（/wms_receipt_record/v80/pack/preview），两者结果应一致。</div>
    </el-card>

    <el-dialog :title="form.id ? '编辑换算行' : '新增换算行'" :visible.sync="formVisible" width="540px">
      <el-form size="small" label-width="120px">
        <el-form-item label="SKU">
          <el-select v-model="form.skuId" filterable clearable placeholder="留空 = 全 SKU 通用兜底" style="width: 100%">
            <el-option v-for="s in skus" :key="s.id" :label="s.skuCode + ' ' + (s.skuName || '')" :value="s.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="包装单位" required>
          <el-select v-model="form.unitId" placeholder="选择包装单位" style="width: 100%">
            <el-option v-for="u in packUnits" :key="u.id" :label="u.unitName + '（' + u.unitCode + '，默认 ' + fmtRate(u.convRate) + '）'" :value="u.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="换算系数" required>
          <el-input v-model="form.convRate" placeholder="1 包装单位 = ? 基本单位，例如 12" />
        </el-form-item>
        <el-form-item label="状态">
          <el-radio-group v-model="form.status">
            <el-radio :label="1">启用</el-radio>
            <el-radio :label="0">停用</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.remark" type="textarea" :rows="2" maxlength="255" />
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="formVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="saving" @click="submit">保存</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  ENABLE_STATUSES, labelOf, typeOf, optionOf,
  v80Meta, packConvPage, packConvSave, packConvRemove,
  packConvResolve, inboundPackConv, inboundPackPreview
} from './api'

export default {
  name: 'V80MasterPackConv',
  data() {
    return {
      ENABLE_STATUSES,
      skus: [],
      packUnits: [],
      q: { skuId: '', unitId: '', keyword: '', status: '', pageNum: 1, pageSize: 20 },
      records: [],
      total: 0,
      loading: false,
      formVisible: false,
      saving: false,
      form: this.blankForm(),
      calc: { skuId: '', packUnitId: '', packQty: '1' },
      skuConvs: [],
      calcResults: [],
      calculating: false
    }
  },
  computed: {
    statusOptions() { return optionOf(ENABLE_STATUSES) }
  },
  created() {
    this.reload()
  },
  methods: {
    labelOf,
    typeOf,
    blankForm() {
      return { id: '', skuId: '', unitId: '', convRate: '', status: 1, remark: '' }
    },
    fmtRate(v) {
      if (v === null || v === undefined || v === '') {
        return '—'
      }
      const n = Number(v)
      return Number.isNaN(n) ? String(v) : String(n)
    },
    async reload() {
      const data = await v80Meta()
      this.skus = data.skus || []
      this.packUnits = data.packUnits || []
      await this.load()
    },
    async load() {
      this.loading = true
      try {
        const data = await packConvPage(this.q)
        this.records = data.records || []
        this.total = data.total || 0
      } finally {
        this.loading = false
      }
    },
    reset() {
      this.q = { skuId: '', unitId: '', keyword: '', status: '', pageNum: 1, pageSize: 20 }
      this.load()
    },
    openCreate() {
      this.form = this.blankForm()
      this.formVisible = true
    },
    openEdit(row) {
      this.form = {
        id: row.id,
        skuId: String(row.skuId) === '0' ? '' : row.skuId,
        unitId: row.unitId,
        convRate: this.fmtRate(row.convRate),
        status: Number(row.status) === 0 ? 0 : 1,
        remark: row.remark || ''
      }
      this.formVisible = true
    },
    async submit() {
      if (!this.form.unitId) {
        this.$message.warning('请选择包装单位')
        return
      }
      const rate = Number(this.form.convRate)
      if (!this.form.convRate || Number.isNaN(rate) || rate <= 0) {
        this.$message.warning('换算系数必须是大于 0 的数字')
        return
      }
      this.saving = true
      try {
        await packConvSave({ ...this.form, skuId: this.form.skuId || 0 })
        this.$message.success('换算行已保存')
        this.formVisible = false
        await this.load()
      } finally {
        this.saving = false
      }
    },
    async remove(row) {
      await this.confirm('确认删除该换算行？')
      await packConvRemove(row.id)
      this.$message.success('换算行已删除')
      await this.load()
    },
    confirm(msg) {
      return new Promise((resolve, reject) => {
        this.$confirm(msg, '提示', { type: 'warning' }).then(resolve).catch(reject)
      })
    },
    async loadSkuConvs() {
      this.calc.packUnitId = ''
      this.skuConvs = []
      if (!this.calc.skuId) {
        return
      }
      this.skuConvs = (await inboundPackConv(this.calc.skuId)) || []
    },
    async doCalc() {
      if (!this.calc.skuId || !this.calc.packUnitId || !this.calc.packQty) {
        this.$message.warning('请选择 SKU / 包装单位并填写包装数量')
        return
      }
      this.calculating = true
      try {
        const payload = { skuId: this.calc.skuId, packUnitId: this.calc.packUnitId, packQty: this.calc.packQty }
        const master = await packConvResolve(payload)
        const inbound = await inboundPackPreview(payload)
        this.calcResults = [
          {
            source: '主数据 resolve',
            convRate: this.fmtRate(master.convRate),
            packQty: master.packQty,
            baseQty: master.baseQty,
            hint: '系数来源 ' + (master.source || '—') + '，基本单位 ' + (master.baseUnit || '件')
          },
          {
            source: '入库侧 preview',
            convRate: this.fmtRate(inbound.convRate),
            packQty: inbound.packQty,
            baseQty: inbound.baseQty,
            hint: inbound.receiptHint
          }
        ]
        if (String(master.baseQty) !== String(inbound.baseQty)) {
          this.$message.warning('两侧折算结果不一致，请检查换算行是否被并发改动')
        }
      } finally {
        this.calculating = false
      }
    }
  }
}
</script>

<style scoped>
.v80-page { padding: 4px; }
.v80-head { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 12px; }
.v80-head h2 { margin: 0 0 4px; font-size: 18px; }
.v80-head p { margin: 0; color: #909399; font-size: 12px; line-height: 1.6; }
.box { margin-bottom: 12px; }
.bar { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 10px; }
.sub-head { font-weight: 600; font-size: 13px; margin-bottom: 10px; }
.pager { margin-top: 10px; text-align: right; }
.muted { color: #909399; font-size: 12px; }
</style>
