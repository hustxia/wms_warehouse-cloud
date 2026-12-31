<template>
  <div class="v52-page">
    <div class="v52-head">
      <div>
        <h2>V5.2 主数据基座</h2>
        <p>供应商 / 客户 / 承运商 / 包装单位（换算率）/ 班组 / 作业人员 六类全局档案 + 库位温区属性与温区隔离校验</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab" @tab-click="onTab">
        <el-tab-pane v-for="key in entityKeys" :key="key" :label="entities[key].label" :name="key">
          <div class="bar">
            <el-input v-model="queries[key]" size="small" :placeholder="'关键词（编码 / 名称）'" clearable style="width: 220px" />
            <el-button size="small" type="primary" @click="load(key)">查询</el-button>
            <el-button size="small" icon="el-icon-plus" @click="openForm(key)">新增{{ entities[key].label }}</el-button>
          </div>
          <el-table :data="rows[key]" size="mini" border v-loading="loading">
            <el-table-column v-for="c in entities[key].cols" :key="c.prop" :prop="c.prop" :label="c.label"
              :width="c.width" :min-width="c.minWidth" show-overflow-tooltip />
            <el-table-column label="状态" width="80">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="Number(row.status) === 1 ? 'success' : 'info'">{{ Number(row.status) === 1 ? '启用' : '停用' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="remark" label="备注" min-width="150" show-overflow-tooltip />
            <el-table-column label="操作" width="130">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="openForm(key, row)">编辑</el-button>
                <el-button size="mini" type="text" @click="remove(key, row)">删除</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <el-tab-pane label="库位温区" name="location">
          <div class="bar">
            <el-button size="small" type="primary" @click="loadLocations">刷新</el-button>
            <el-button size="small" icon="el-icon-check" @click="openTempCheck">温区校验</el-button>
            <span class="muted">温区取值 NORMAL / CHILL / FROZEN / HAZMAT；同库位禁止混放不同温区库存</span>
          </div>
          <el-table :data="locations" size="mini" border v-loading="loading">
            <el-table-column prop="locationCode" label="库位编码" min-width="130" />
            <el-table-column prop="warehouseName" label="仓库" min-width="140" />
            <el-table-column prop="locationType" label="库位类型" width="100" />
            <el-table-column label="温区" width="120">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="row.tempZone === 'NORMAL' ? 'info' : 'warning'">{{ row.tempZone }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="120">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="openLocation(row)">设置温区</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 主数据表单 -->
    <el-dialog :title="(form.id ? '编辑' : '新增') + currentLabel" :visible.sync="formVisible" width="560px" append-to-body>
      <el-form :model="form" label-width="100px" size="small">
        <el-form-item v-for="f in formFields" :key="f.prop" :label="f.label" :required="!!f.required">
          <el-input v-if="!f.type || f.type === 'input'" v-model="form[f.prop]" :placeholder="f.placeholder || ''" />
          <el-input-number v-else-if="f.type === 'number'" v-model="form[f.prop]" :min="0" :precision="f.precision || 0" style="width: 100%" />
          <el-select v-else-if="f.type === 'select'" v-model="form[f.prop]" filterable clearable :placeholder="f.placeholder || '请选择'" style="width: 100%">
            <el-option v-for="o in optionsOf(f)" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
          <el-switch v-else-if="f.type === 'switch'" v-model="form[f.prop]" />
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="formVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitForm">保存</el-button>
      </div>
    </el-dialog>

    <!-- 库位温区设置 -->
    <el-dialog title="设置库位温区" :visible.sync="locationVisible" width="440px" append-to-body>
      <div class="tip">库位 {{ locationForm.locationCode }}（{{ locationForm.warehouseName }}）</div>
      <el-form label-width="80px" size="small">
        <el-form-item label="温区">
          <el-select v-model="locationForm.tempZone" style="width: 100%">
            <el-option v-for="z in tempZones" :key="z.value" :label="z.label" :value="z.value" />
          </el-select>
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="locationVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitLocation">保存</el-button>
      </div>
    </el-dialog>

    <!-- 温区校验 -->
    <el-dialog title="温区隔离校验" :visible.sync="checkVisible" width="520px" append-to-body>
      <el-form label-width="80px" size="small">
        <el-form-item label="SKU" required>
          <el-select v-model="checkForm.skuId" filterable placeholder="选择 SKU" style="width: 100%">
            <el-option v-for="s in meta.skus" :key="s.id" :label="(s.skuCode || '') + ' ' + (s.skuName || '') + '  [' + (s.tempZone || 'NORMAL') + ']'" :value="String(s.id)" />
          </el-select>
        </el-form-item>
        <el-form-item label="库位" required>
          <el-select v-model="checkForm.locationId" filterable placeholder="选择库位" style="width: 100%">
            <el-option v-for="l in locations" :key="l.id" :label="l.locationCode + '  [' + l.tempZone + ']'" :value="String(l.id)" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="submitting" @click="runTempCheck">校验</el-button>
        </el-form-item>
      </el-form>
      <el-alert v-if="checkResult" :title="checkResult.message" :type="checkResult.compatible ? 'success' : 'error'"
        :closable="false" show-icon :description="'SKU 温区 ' + checkResult.skuTempZone + ' / 库位温区 ' + checkResult.locationTempZone + ' / 库位现存温区 ' + ((checkResult.existingTempZones || []).join(',') || '无')" />
    </el-dialog>
  </div>
</template>

<script>
import {
  v52MasterMeta, masterPage, masterSave, masterDelete, locationPage, locationSave, tempCheck, TEMP_ZONES, SERVICE_LEVELS
} from '@/api/wms_v52'

const ENTITY_DEFS = {
  supplier: {
    label: '供应商', codeProp: 'supplierCode',
    cols: [
      { prop: 'supplierCode', label: '编码', width: 150 },
      { prop: 'supplierName', label: '名称', minWidth: 170 },
      { prop: 'contact', label: '联系人', width: 90 },
      { prop: 'phone', label: '电话', width: 130 }
    ],
    fields: [
      { prop: 'supplierCode', label: '供应商编码', required: true, placeholder: '如 SUP-20260004' },
      { prop: 'supplierName', label: '供应商名称', required: true },
      { prop: 'contact', label: '联系人' }, { prop: 'phone', label: '电话' }, { prop: 'address', label: '地址' },
      { prop: 'status', label: '启用', type: 'switch' }, { prop: 'remark', label: '备注' }
    ]
  },
  customer: {
    label: '客户', codeProp: 'customerCode',
    cols: [
      { prop: 'customerCode', label: '编码', width: 150 },
      { prop: 'customerName', label: '名称', minWidth: 170 },
      { prop: 'contact', label: '联系人', width: 90 },
      { prop: 'phone', label: '电话', width: 130 }
    ],
    fields: [
      { prop: 'customerCode', label: '客户编码', required: true, placeholder: '如 CUS-20260004' },
      { prop: 'customerName', label: '客户名称', required: true },
      { prop: 'contact', label: '联系人' }, { prop: 'phone', label: '电话' }, { prop: 'address', label: '地址' },
      { prop: 'status', label: '启用', type: 'switch' }, { prop: 'remark', label: '备注' }
    ]
  },
  carrier: {
    label: '承运商', codeProp: 'carrierCode',
    cols: [
      { prop: 'carrierCode', label: '编码', width: 150 },
      { prop: 'carrierName', label: '名称', minWidth: 150 },
      { prop: 'serviceLevel', label: '服务等级', width: 120 },
      { prop: 'contact', label: '联系人', width: 90 },
      { prop: 'phone', label: '电话', width: 120 }
    ],
    fields: [
      { prop: 'carrierCode', label: '承运商编码', required: true, placeholder: '如 CAR-20260004' },
      { prop: 'carrierName', label: '承运商名称', required: true },
      { prop: 'serviceLevel', label: '服务等级', type: 'select', options: SERVICE_LEVELS },
      { prop: 'contact', label: '联系人' }, { prop: 'phone', label: '电话' },
      { prop: 'status', label: '启用', type: 'switch' }, { prop: 'remark', label: '备注' }
    ]
  },
  'pack-unit': {
    label: '包装单位', codeProp: 'unitCode',
    cols: [
      { prop: 'unitCode', label: '单位编码', width: 130 },
      { prop: 'unitName', label: '单位名称', width: 120 },
      { prop: 'baseUnit', label: '基本单位', width: 100 },
      { prop: 'convRate', label: '换算率', width: 110 }
    ],
    fields: [
      { prop: 'unitCode', label: '单位编码', required: true, placeholder: '如 PU-BAG' },
      { prop: 'unitName', label: '单位名称', required: true },
      { prop: 'baseUnit', label: '基本单位', required: true, placeholder: '件' },
      { prop: 'convRate', label: '换算率', type: 'number', required: true, precision: 4 },
      { prop: 'status', label: '启用', type: 'switch' }, { prop: 'remark', label: '备注' }
    ]
  },
  team: {
    label: '班组', codeProp: 'teamCode',
    cols: [
      { prop: 'teamCode', label: '班组编码', width: 150 },
      { prop: 'teamName', label: '班组名称', width: 150 },
      { prop: 'leader', label: '班组长', width: 110 }
    ],
    fields: [
      { prop: 'teamCode', label: '班组编码', required: true, placeholder: '如 TEAM-QC' },
      { prop: 'teamName', label: '班组名称', required: true },
      { prop: 'leader', label: '班组长' },
      { prop: 'status', label: '启用', type: 'switch' }, { prop: 'remark', label: '备注' }
    ]
  },
  staff: {
    label: '作业人员', codeProp: 'staffNo',
    cols: [
      { prop: 'staffNo', label: '工号', width: 120 },
      { prop: 'staffName', label: '姓名', width: 110 },
      { prop: 'teamName', label: '班组', width: 140 },
      { prop: 'phone', label: '电话', width: 130 }
    ],
    fields: [
      { prop: 'staffNo', label: '工号', required: true, placeholder: '如 STF-0005' },
      { prop: 'staffName', label: '姓名', required: true },
      { prop: 'teamId', label: '班组', type: 'select', optionsKey: 'teams' },
      { prop: 'phone', label: '电话' },
      { prop: 'status', label: '在职', type: 'switch' }, { prop: 'remark', label: '备注' }
    ]
  }
}

export default {
  name: 'V52Master',
  data () {
    return {
      entityKeys: ['supplier', 'customer', 'carrier', 'pack-unit', 'team', 'staff'],
      entities: ENTITY_DEFS,
      tempZones: TEMP_ZONES,
      tab: 'supplier',
      meta: { skus: [], suppliers: [], customers: [], carriers: [], packUnits: [], teams: [] },
      queries: { supplier: '', customer: '', carrier: '', 'pack-unit': '', team: '', staff: '' },
      rows: { supplier: [], customer: [], carrier: [], 'pack-unit': [], team: [], staff: [] },
      locations: [],
      loading: false, submitting: false,
      formVisible: false, locationVisible: false, checkVisible: false,
      form: {}, locationForm: {}, checkForm: { skuId: '', locationId: '' }, checkResult: null
    }
  },
  computed: {
    currentLabel () { return (this.entities[this.tab] || {}).label || '' },
    // 库位温区页签没有实体表单定义：返回空数组，避免渲染 entities['location'].fields 报 undefined
    formFields () { return (this.entities[this.tab] || {}).fields || [] }
  },
  mounted () { this.loadMeta(); this.load('supplier') },
  methods: {
    async loadMeta () {
      const r = await v52MasterMeta()
      this.meta = r.data || r
    },
    onTab () {
      if (this.tab === 'location') this.loadLocations()
      else this.load(this.tab)
    },
    optionsOf (f) {
      if (f.options) return f.options
      if (f.optionsKey === 'teams') {
        return (this.meta.teams || []).map(t => ({ value: String(t.id), label: t.teamName }))
      }
      return []
    },
    async load (key) {
      this.loading = true
      try {
        const r = await masterPage(key, { keyword: this.queries[key] || '' })
        const d = r.data || r
        this.rows[key] = d.records || []
      } finally { this.loading = false }
    },
    async loadLocations () {
      this.loading = true
      try {
        const r = await locationPage({})
        const d = r.data || r
        this.locations = d.records || []
      } finally { this.loading = false }
    },
    openForm (key, row) {
      this.tab = key
      const def = this.entities[key]
      const base = {}
      def.fields.forEach(f => {
        if (f.type === 'switch') base[f.prop] = true
        else if (f.type === 'number') base[f.prop] = 1
        else base[f.prop] = ''
      })
      if (row) {
        def.fields.forEach(f => {
          const v = row[f.prop]
          if (f.type === 'switch') base[f.prop] = Number(v) === 1
          else if (f.type === 'number') base[f.prop] = Number(v || 0)
          else base[f.prop] = v == null ? '' : String(v)
        })
        base.id = row.id
      }
      this.form = base
      this.formVisible = true
    },
    async submitForm () {
      const key = this.tab
      const def = this.entities[key]
      const missing = def.fields.filter(f => f.required && (this.form[f.prop] === '' || this.form[f.prop] == null))
      if (missing.length) {
        this.$message.warning('请填写：' + missing.map(f => f.label).join('、'))
        return
      }
      const payload = {}
      Object.keys(this.form).forEach(k => {
        const f = def.fields.find(x => x.prop === k)
        let v = this.form[k]
        if (f && f.type === 'switch') v = v ? 1 : 0
        if (v === '' || v == null) return
        payload[k] = v
      })
      this.submitting = true
      try {
        await masterSave(key, payload)
        this.$message.success(def.label + '已保存')
        this.formVisible = false
        this.load(key)
        this.loadMeta()
      } finally { this.submitting = false }
    },
    async remove (key, row) {
      const code = row[this.entities[key].codeProp]
      try { await this.$confirm(`确认删除 ${code}？被单据引用的档案会被拒绝删除`, '删除', { type: 'warning' }) } catch (e) { return }
      try {
        await masterDelete(key, row.id)
        this.$message.success('已删除')
        this.load(key)
      } catch (e) { /* 业务提示由 request 拦截器统一弹出 */ }
    },
    openLocation (row) {
      this.locationForm = { id: row.id, locationCode: row.locationCode, warehouseName: row.warehouseName, tempZone: row.tempZone || 'NORMAL' }
      this.locationVisible = true
    },
    async submitLocation () {
      this.submitting = true
      try {
        await locationSave({ id: this.locationForm.id, tempZone: this.locationForm.tempZone })
        this.$message.success('库位温区已保存')
        this.locationVisible = false
        this.loadLocations()
      } finally { this.submitting = false }
    },
    openTempCheck () {
      this.checkForm = { skuId: '', locationId: '' }
      this.checkResult = null
      if (this.tab !== 'location') this.loadLocations()
      this.checkVisible = true
    },
    async runTempCheck () {
      if (!this.checkForm.skuId || !this.checkForm.locationId) {
        this.$message.warning('请选择 SKU 与库位')
        return
      }
      this.submitting = true
      try {
        const r = await tempCheck({ skuId: this.checkForm.skuId, locationId: this.checkForm.locationId })
        this.checkResult = r.data || r
      } finally { this.submitting = false }
    }
  }
}
</script>

<style scoped>
.v52-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v52-head { margin-bottom: 14px; }
.v52-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v52-head p { margin: 0; font-size: 12px; color: #64748b; }
.box { border-radius: 8px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; }
.muted { color: #94a3b8; font-size: 11px; }
.tip { background: #f1f5f9; border-radius: 6px; padding: 8px 10px; font-size: 12px; color: #475569; margin-bottom: 12px; }
</style>
