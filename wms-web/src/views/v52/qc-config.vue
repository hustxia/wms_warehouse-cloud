<template>
  <div class="v52-page">
    <div class="v52-head">
      <div>
        <h2>V5.2 质检基础配置</h2>
        <p>抽样规则（AQL / 固定比例，加规则零 DDL）· 检验项目（按品类配置判定标准与必检）· 免检规则（按 SKU 或供应商，命中必留痕）</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab" @tab-click="onTab">
        <!-- 抽样规则 -->
        <el-tab-pane label="抽样规则" name="rule">
          <div class="bar">
            <el-input v-model="ruleQ.keyword" size="small" placeholder="规则编码" clearable style="width: 180px" />
            <el-button size="small" type="primary" @click="loadRules">查询</el-button>
            <el-button size="small" icon="el-icon-plus" @click="openRule()">新增抽样规则</el-button>
          </div>
          <el-table :data="rules" size="mini" border v-loading="loading">
            <el-table-column prop="ruleCode" label="规则编码" width="140" />
            <el-table-column prop="ruleName" label="规则名称" min-width="160" />
            <el-table-column label="适用品类" width="100">
              <template slot-scope="{ row }">{{ Number(row.applyCategoryId) === 0 ? '默认兜底' : row.applyCategoryId }}</template>
            </el-table-column>
            <el-table-column prop="aqlLevel" label="AQL等级" width="90" />
            <el-table-column prop="sampleRatio" label="抽样比例" width="90" align="right" />
            <el-table-column prop="sampleTable" label="样本映射JSON" min-width="180" show-overflow-tooltip />
            <el-table-column label="启用" width="70">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="Number(row.enabled) === 1 ? 'success' : 'info'">{{ Number(row.enabled) === 1 ? '启用' : '停用' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="130">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="openRule(row)">编辑</el-button>
                <el-button size="mini" type="text" @click="removeRule(row)">删除</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 检验项目 -->
        <el-tab-pane label="检验项目" name="item">
          <div class="bar">
            <el-input v-model="itemQ.keyword" size="small" placeholder="项目编码" clearable style="width: 180px" />
            <el-button size="small" type="primary" @click="loadItems">查询</el-button>
            <el-button size="small" icon="el-icon-plus" @click="openItem()">新增检验项目</el-button>
          </div>
          <el-table :data="items" size="mini" border v-loading="loading">
            <el-table-column prop="itemCode" label="项目编码" width="150" />
            <el-table-column prop="itemName" label="项目名称" width="130" />
            <el-table-column prop="inspectMethod" label="检验方法" width="100" />
            <el-table-column prop="standard" label="判定标准" min-width="220" show-overflow-tooltip />
            <el-table-column label="必检" width="70">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="Number(row.required) === 1 ? 'danger' : 'info'">{{ Number(row.required) === 1 ? '必检' : '选检' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="启用" width="70">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="Number(row.enabled) === 1 ? 'success' : 'info'">{{ Number(row.enabled) === 1 ? '启用' : '停用' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="130">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="openItem(row)">编辑</el-button>
                <el-button size="mini" type="text" @click="removeItem(row)">删除</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 免检规则 -->
        <el-tab-pane label="免检规则" name="exemption">
          <div class="bar">
            <el-button size="small" type="primary" @click="loadExemptions">刷新</el-button>
            <el-button size="small" icon="el-icon-plus" @click="openExemption()">新增免检规则</el-button>
            <span class="muted">命中免检的质检单直接判定 PASS，并写 wms_qc_exempt_log 留痕</span>
          </div>
          <el-table :data="exemptions" size="mini" border v-loading="loading">
            <el-table-column label="类型" width="120">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="row.exemptionType === 'SKU' ? 'primary' : 'warning'">{{ row.exemptionType === 'SKU' ? '按 SKU' : '按供应商' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="refName" label="免检对象" min-width="180" />
            <el-table-column prop="reason" label="免检依据" min-width="220" show-overflow-tooltip />
            <el-table-column label="启用" width="70">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="Number(row.enabled) === 1 ? 'success' : 'info'">{{ Number(row.enabled) === 1 ? '启用' : '停用' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="130">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="openExemption(row)">编辑</el-button>
                <el-button size="mini" type="text" @click="removeExemption(row)">删除</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 抽样规则弹窗 -->
    <el-dialog :title="ruleForm.id ? '编辑抽样规则' : '新增抽样规则'" :visible.sync="ruleVisible" width="560px" append-to-body>
      <el-form :model="ruleForm" label-width="100px" size="small">
        <el-form-item label="规则编码" required><el-input v-model="ruleForm.ruleCode" placeholder="如 R-AQL-4.0" /></el-form-item>
        <el-form-item label="规则名称" required><el-input v-model="ruleForm.ruleName" /></el-form-item>
        <el-form-item label="适用品类ID"><el-input-number v-model="ruleForm.applyCategoryId" :min="0" style="width: 100%" /></el-form-item>
        <el-form-item label="AQL 等级"><el-input v-model="ruleForm.aqlLevel" placeholder="如 1.0 / 2.5，可留空" /></el-form-item>
        <el-form-item label="抽样比例" required><el-input-number v-model="ruleForm.sampleRatio" :min="0.0001" :max="1" :step="0.05" :precision="4" style="width: 100%" /></el-form-item>
        <el-form-item label="样本映射"><el-input v-model="ruleForm.sampleTable" placeholder='可选 JSON，如 {"50":5,"200":20}' /></el-form-item>
        <el-form-item label="启用"><el-switch v-model="ruleForm.enabled" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="ruleForm.remark" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="ruleVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitRule">保存</el-button>
      </div>
    </el-dialog>

    <!-- 检验项目弹窗 -->
    <el-dialog :title="itemForm.id ? '编辑检验项目' : '新增检验项目'" :visible.sync="itemVisible" width="560px" append-to-body>
      <el-form :model="itemForm" label-width="100px" size="small">
        <el-form-item label="项目编码" required><el-input v-model="itemForm.itemCode" placeholder="如 QI-APPEARANCE" /></el-form-item>
        <el-form-item label="项目名称" required><el-input v-model="itemForm.itemName" /></el-form-item>
        <el-form-item label="适用品类ID"><el-input-number v-model="itemForm.applyCategoryId" :min="0" style="width: 100%" /></el-form-item>
        <el-form-item label="检验方法"><el-input v-model="itemForm.inspectMethod" placeholder="目视 / 量具 / 计数" /></el-form-item>
        <el-form-item label="判定标准"><el-input v-model="itemForm.standard" /></el-form-item>
        <el-form-item label="必检"><el-switch v-model="itemForm.required" /></el-form-item>
        <el-form-item label="启用"><el-switch v-model="itemForm.enabled" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="itemForm.remark" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="itemVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitItem">保存</el-button>
      </div>
    </el-dialog>

    <!-- 免检规则弹窗 -->
    <el-dialog :title="exemptionForm.id ? '编辑免检规则' : '新增免检规则'" :visible.sync="exemptionVisible" width="560px" append-to-body>
      <el-form :model="exemptionForm" label-width="100px" size="small">
        <el-form-item label="免检类型" required>
          <el-radio-group v-model="exemptionForm.exemptionType" @change="exemptionForm.refId = ''">
            <el-radio v-for="t in exemptionTypes" :key="t.value" :label="t.value">{{ t.label }}</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="免检对象" required>
          <el-select v-if="exemptionForm.exemptionType === 'SKU'" v-model="exemptionForm.refId" filterable placeholder="选择 SKU" style="width: 100%">
            <el-option v-for="s in meta.skus" :key="s.id" :label="(s.skuCode || '') + ' ' + (s.skuName || '')" :value="String(s.id)" />
          </el-select>
          <el-select v-else v-model="exemptionForm.refId" filterable placeholder="选择供应商" style="width: 100%">
            <el-option v-for="s in meta.suppliers" :key="s.id" :label="s.supplierName" :value="String(s.id)" />
          </el-select>
        </el-form-item>
        <el-form-item label="免检依据" required><el-input v-model="exemptionForm.reason" type="textarea" :rows="2" /></el-form-item>
        <el-form-item label="启用"><el-switch v-model="exemptionForm.enabled" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="exemptionForm.remark" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="exemptionVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitExemption">保存</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  v52Meta, samplingRulePage, samplingRuleSave, samplingRuleDelete,
  inspectItemPage, inspectItemSave, inspectItemDelete,
  exemptionPage, exemptionSave, exemptionDelete, EXEMPTION_TYPES
} from '@/api/wms_v52'

export default {
  name: 'V52QcConfig',
  data () {
    return {
      tab: 'rule',
      exemptionTypes: EXEMPTION_TYPES,
      meta: { skus: [], suppliers: [] },
      ruleQ: { keyword: '' }, itemQ: { keyword: '' },
      rules: [], items: [], exemptions: [],
      loading: false, submitting: false,
      ruleVisible: false, itemVisible: false, exemptionVisible: false,
      ruleForm: {}, itemForm: {}, exemptionForm: {}
    }
  },
  mounted () {
    this.loadMeta()
    this.loadRules()
  },
  methods: {
    async loadMeta () {
      const r = await v52Meta()
      const m = r.data || r
      this.meta = { skus: m.skus || [], suppliers: m.suppliers || [] }
    },
    onTab () {
      if (this.tab === 'rule') this.loadRules()
      else if (this.tab === 'item') this.loadItems()
      else this.loadExemptions()
    },
    async loadRules () {
      this.loading = true
      try {
        const r = await samplingRulePage({ keyword: this.ruleQ.keyword })
        const d = r.data || r
        this.rules = d.records || []
      } finally { this.loading = false }
    },
    async loadItems () {
      this.loading = true
      try {
        const r = await inspectItemPage({ keyword: this.itemQ.keyword })
        const d = r.data || r
        this.items = d.records || []
      } finally { this.loading = false }
    },
    async loadExemptions () {
      this.loading = true
      try {
        const r = await exemptionPage({})
        const d = r.data || r
        this.exemptions = d.records || []
      } finally { this.loading = false }
    },
    openRule (row) {
      this.ruleForm = row ? {
        id: row.id, ruleCode: row.ruleCode, ruleName: row.ruleName, applyCategoryId: Number(row.applyCategoryId || 0),
        aqlLevel: row.aqlLevel || '', sampleRatio: Number(row.sampleRatio), sampleTable: row.sampleTable || '',
        enabled: Number(row.enabled) === 1, remark: row.remark || ''
      } : { ruleCode: '', ruleName: '', applyCategoryId: 0, aqlLevel: '', sampleRatio: 0.1, sampleTable: '', enabled: true, remark: '' }
      this.ruleVisible = true
    },
    async submitRule () {
      this.submitting = true
      try {
        const p = { ...this.ruleForm, enabled: this.ruleForm.enabled ? 1 : 0 }
        if (p.sampleTable === '') delete p.sampleTable
        if (p.aqlLevel === '') delete p.aqlLevel
        await samplingRuleSave(p)
        this.$message.success('抽样规则已保存')
        this.ruleVisible = false
        this.loadRules()
      } finally { this.submitting = false }
    },
    async removeRule (row) {
      try { await this.$confirm(`确认删除抽样规则 ${row.ruleCode}？`, '删除', { type: 'warning' }) } catch (e) { return }
      await samplingRuleDelete(row.id)
      this.$message.success('已删除')
      this.loadRules()
    },
    openItem (row) {
      this.itemForm = row ? {
        id: row.id, itemCode: row.itemCode, itemName: row.itemName, applyCategoryId: Number(row.applyCategoryId || 0),
        inspectMethod: row.inspectMethod || '', standard: row.standard || '', required: Number(row.required) === 1,
        enabled: Number(row.enabled) === 1, remark: row.remark || ''
      } : { itemCode: '', itemName: '', applyCategoryId: 0, inspectMethod: '', standard: '', required: true, enabled: true, remark: '' }
      this.itemVisible = true
    },
    async submitItem () {
      this.submitting = true
      try {
        const p = { ...this.itemForm, required: this.itemForm.required ? 1 : 0, enabled: this.itemForm.enabled ? 1 : 0 }
        await inspectItemSave(p)
        this.$message.success('检验项目已保存')
        this.itemVisible = false
        this.loadItems()
      } finally { this.submitting = false }
    },
    async removeItem (row) {
      try { await this.$confirm(`确认删除检验项目 ${row.itemCode}？`, '删除', { type: 'warning' }) } catch (e) { return }
      await inspectItemDelete(row.id)
      this.$message.success('已删除')
      this.loadItems()
    },
    openExemption (row) {
      this.exemptionForm = row ? {
        id: row.id, exemptionType: row.exemptionType, refId: String(row.refId || ''),
        reason: row.reason || '', enabled: Number(row.enabled) === 1, remark: row.remark || ''
      } : { exemptionType: 'SKU', refId: '', reason: '', enabled: true, remark: '' }
      this.exemptionVisible = true
    },
    async submitExemption () {
      if (!this.exemptionForm.refId) { this.$message.warning('请选择免检对象'); return }
      this.submitting = true
      try {
        const p = { ...this.exemptionForm, enabled: this.exemptionForm.enabled ? 1 : 0 }
        await exemptionSave(p)
        this.$message.success('免检规则已保存')
        this.exemptionVisible = false
        this.loadExemptions()
      } finally { this.submitting = false }
    },
    async removeExemption (row) {
      try { await this.$confirm('确认删除该免检规则？', '删除', { type: 'warning' }) } catch (e) { return }
      await exemptionDelete(row.id)
      this.$message.success('已删除')
      this.loadExemptions()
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
</style>
