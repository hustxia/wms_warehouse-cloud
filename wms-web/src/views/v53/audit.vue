<template>
  <div class="v53-page">
    <div class="v53-head">
      <div>
        <h2>V5.3 审计与配置</h2>
        <p>波次模板 · 异常升级规则 · 仓库数据授权 · 字段级审计追踪（只追加）· 差错率统计（异常单 + 复核差异 + 短拣）</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab" @tab-click="onTab">
        <!-- 波次模板 -->
        <el-tab-pane label="波次模板" name="wave">
          <div class="bar">
            <el-select v-model="wtQ.warehouseId" size="small" clearable placeholder="仓库" style="width: 160px">
              <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName" :value="w.id" />
            </el-select>
            <el-select v-model="wtQ.enabled" size="small" clearable placeholder="启用状态" style="width: 120px">
              <el-option label="启用" :value="true" />
              <el-option label="停用" :value="false" />
            </el-select>
            <el-button size="small" type="primary" @click="loadWaveTemplates">查询</el-button>
            <el-button size="small" @click="resetWaveTemplates">重置</el-button>
            <el-button size="small" icon="el-icon-plus" @click="openTemplate()">新增波次模板</el-button>
            <span class="muted">模板只决定选哪些「已分配」出库单，最多合并 maxOrders 张；停用模板不可生成波次</span>
          </div>
          <el-table :data="templateRows" size="mini" border v-loading="loading">
            <el-table-column prop="templateCode" label="模板编码" width="160" />
            <el-table-column prop="templateName" label="模板名称" min-width="160" />
            <el-table-column prop="warehouseName" label="仓库" min-width="130" />
            <el-table-column prop="carrier" label="承运商" width="90" />
            <el-table-column prop="waveType" label="波次类型" width="100" />
            <el-table-column prop="releaseMode" label="释放方式" width="90" />
            <el-table-column prop="maxOrders" label="最大单数" width="90" align="right" />
            <el-table-column label="启用" width="80">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="Number(row.enabled) === 1 ? 'success' : 'info'">{{ Number(row.enabled) === 1 ? '启用' : '停用' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="200">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="generateWave(row)">按模板生成波次</el-button>
                <el-button size="mini" type="text" @click="openTemplate(row)">编辑</el-button>
                <el-button size="mini" type="text" class="danger-text" @click="removeTemplate(row)">删除</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 异常升级 -->
        <el-tab-pane label="异常升级" name="escalation">
          <div class="bar">
            <el-button size="small" type="primary" @click="loadRules">查询</el-button>
            <el-button size="small" @click="resetRules">重置</el-button>
            <el-button size="small" icon="el-icon-plus" @click="openRule()">新增升级规则</el-button>
            <el-button size="small" type="warning" :loading="running" @click="runEscalation">立即扫描</el-button>
            <span class="muted">超时未闭环（OPEN/PENDING）异常单每条规则只升级一次，写升级记录 + 站内通知</span>
          </div>
          <el-table :data="ruleRows" size="mini" border v-loading="loading">
            <el-table-column prop="ruleCode" label="规则编码" width="160" />
            <el-table-column prop="ruleName" label="规则名称" min-width="180" />
            <el-table-column prop="sourceType" label="来源" width="100" />
            <el-table-column prop="thresholdMinutes" label="超时阈值(分钟)" width="120" align="right" />
            <el-table-column prop="escalateToRole" label="升级至角色" width="160" />
            <el-table-column label="启用" width="80">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="Number(row.enabled) === 1 ? 'success' : 'info'">{{ Number(row.enabled) === 1 ? '启用' : '停用' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="remark" label="备注" min-width="150" show-overflow-tooltip />
            <el-table-column label="操作" width="90">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="openRule(row)">编辑</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 仓库授权 -->
        <el-tab-pane label="仓库授权" name="wh-auth">
          <div class="bar">
            <el-select v-model="authUser" size="small" clearable placeholder="用户" style="width: 180px">
              <el-option v-for="u in authUsers" :key="u.id" :label="u.username" :value="u.id" />
            </el-select>
            <el-button size="small" type="primary" @click="loadAuth">查询</el-button>
            <el-button size="small" @click="resetAuth">重置</el-button>
            <el-button size="small" icon="el-icon-plus" @click="openGrant">授权仓库</el-button>
            <span class="muted">仅管理员可维护；无授权行的用户看不到任何仓库（fail-closed），改授权实时生效</span>
          </div>
          <el-table :data="authRows" size="mini" border v-loading="loading">
            <el-table-column prop="username" label="用户" width="140" />
            <el-table-column prop="warehouseCode" label="仓库编码" width="150" />
            <el-table-column prop="warehouseName" label="仓库名称" min-width="180" />
            <el-table-column prop="warehouseId" label="仓库ID" width="100" />
            <el-table-column label="操作" width="90">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" class="danger-text" @click="revokeAuth(row)">撤销</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 审计追踪 -->
        <el-tab-pane label="审计追踪" name="audit">
          <div class="bar">
            <el-input v-model="auQ.bizType" size="small" clearable placeholder="业务类型 如 wms_supplier" style="width: 200px" />
            <el-input v-model="auQ.bizNo" size="small" clearable placeholder="业务单号" style="width: 180px" />
            <el-input v-model="auQ.fieldName" size="small" clearable placeholder="字段名 如 contact" style="width: 160px" />
            <el-button size="small" type="primary" @click="loadAudit">查询</el-button>
            <el-button size="small" @click="resetAudit">重置</el-button>
            <span class="muted">只追加留痕：同一字段同值更新不记，改两次记两条</span>
          </div>
          <el-table :data="auditRows" size="mini" border v-loading="loading">
            <el-table-column prop="operatedAt" label="操作时间" width="170" />
            <el-table-column prop="bizType" label="业务类型" width="140" />
            <el-table-column prop="bizNo" label="业务单号" width="160" />
            <el-table-column prop="fieldName" label="字段" width="130" />
            <el-table-column prop="oldValue" label="旧值" min-width="150" show-overflow-tooltip />
            <el-table-column prop="newValue" label="新值" min-width="150" show-overflow-tooltip />
            <el-table-column prop="operator" label="操作人" width="100" />
          </el-table>
        </el-tab-pane>

        <!-- 差错率 -->
        <el-tab-pane label="差错率" name="error-rate">
          <div class="bar">
            <el-select v-model="erQ.warehouseId" size="small" clearable placeholder="仓库（全部授权仓）" style="width: 180px">
              <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName" :value="w.id" />
            </el-select>
            <span>近</span>
            <el-input-number v-model="erQ.days" size="small" :min="1" :max="90" controls-position="right" style="width: 100px" />
            <span>天</span>
            <el-button size="small" type="primary" :loading="loading" @click="loadErrorRate">查询</el-button>
            <el-button size="small" @click="resetErrorRate">重置</el-button>
          </div>
          <div class="cards">
            <div class="stat"><div class="stat-num">{{ report.exceptionOrders }}</div><div class="stat-label">异常单数</div></div>
            <div class="stat"><div class="stat-num">{{ report.checkDiff }}</div><div class="stat-label">复核差异（复核失败）</div></div>
            <div class="stat"><div class="stat-num">{{ report.shortPick }}</div><div class="stat-label">短拣（已拣 &lt; 订单量）</div></div>
            <div class="stat total"><div class="stat-num">{{ report.total }}</div><div class="stat-label">差错合计（近 {{ report.days }} 天）</div></div>
          </div>
          <el-tabs v-model="erTab" type="card">
            <el-tab-pane :label="'异常单明细 (' + (report.details.exceptions || []).length + ')'" name="ex">
              <el-table :data="report.details.exceptions || []" size="mini" border>
                <el-table-column prop="exceptionNo" label="异常单号" min-width="160" />
                <el-table-column prop="exceptionType" label="异常类型" width="140" />
                <el-table-column prop="status" label="状态" width="100" />
                <el-table-column prop="warehouseId" label="仓库ID" width="100" />
                <el-table-column prop="createTime" label="创建时间" min-width="160" />
              </el-table>
            </el-tab-pane>
            <el-tab-pane :label="'复核差异明细 (' + (report.details.checkDiffs || []).length + ')'" name="chk">
              <el-table :data="report.details.checkDiffs || []" size="mini" border>
                <el-table-column prop="checkNo" label="复核单号" min-width="150" />
                <el-table-column prop="orderNo" label="出库单号" min-width="160" />
                <el-table-column prop="status" label="复核状态" width="100" />
                <el-table-column prop="checkedAt" label="复核时间" min-width="160" />
              </el-table>
            </el-tab-pane>
            <el-tab-pane :label="'短拣明细 (' + (report.details.shortPicks || []).length + ')'" name="short">
              <el-table :data="report.details.shortPicks || []" size="mini" border>
                <el-table-column prop="orderNo" label="出库单号" min-width="160" />
                <el-table-column prop="skuId" label="SKU ID" width="120" />
                <el-table-column prop="orderQty" label="订单数量" width="110" align="right" />
                <el-table-column prop="pickedQty" label="已拣数量" width="110" align="right" />
              </el-table>
            </el-tab-pane>
          </el-tabs>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 波次模板弹窗 -->
    <el-dialog :title="templateForm.id ? '编辑波次模板' : '新增波次模板'" :visible.sync="templateVisible" width="560px" append-to-body>
      <el-form :model="templateForm" label-width="100px" size="small">
        <el-form-item label="模板编码" required><el-input v-model="templateForm.templateCode" placeholder="如 TPL-NORMAL" /></el-form-item>
        <el-form-item label="模板名称" required><el-input v-model="templateForm.templateName" /></el-form-item>
        <el-form-item label="仓库" required>
          <el-select v-model="templateForm.warehouseId" style="width: 100%">
            <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName" :value="w.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="承运商"><el-input v-model="templateForm.carrier" placeholder="可留空（不限承运商）" /></el-form-item>
        <el-form-item label="波次类型"><el-input v-model="templateForm.waveType" placeholder="默认 按订单" /></el-form-item>
        <el-form-item label="释放方式">
          <el-select v-model="templateForm.releaseMode" style="width: 100%">
            <el-option v-for="m in releaseModes" :key="m.value" :label="m.label" :value="m.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="最大单数" required><el-input-number v-model="templateForm.maxOrders" :min="1" :max="999" style="width: 100%" /></el-form-item>
        <el-form-item label="启用"><el-switch v-model="templateForm.enabled" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="templateForm.remark" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="templateVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitTemplate">保存</el-button>
      </div>
    </el-dialog>

    <!-- 异常升级规则弹窗 -->
    <el-dialog :title="ruleForm.id ? '编辑升级规则' : '新增升级规则'" :visible.sync="ruleVisible" width="560px" append-to-body>
      <el-form :model="ruleForm" label-width="110px" size="small">
        <el-form-item label="规则编码" required><el-input v-model="ruleForm.ruleCode" placeholder="如 ESC-EXC-30" /></el-form-item>
        <el-form-item label="规则名称" required><el-input v-model="ruleForm.ruleName" /></el-form-item>
        <el-form-item label="超时阈值(分钟)" required><el-input-number v-model="ruleForm.thresholdMinutes" :min="1" :max="100000" style="width: 100%" /></el-form-item>
        <el-form-item label="升级至角色">
          <el-select v-model="ruleForm.escalateToRole" style="width: 100%">
            <el-option v-for="r in escalateRoles" :key="r.value" :label="r.label" :value="r.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="启用"><el-switch v-model="ruleForm.enabled" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="ruleForm.remark" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="ruleVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitRule">保存</el-button>
      </div>
    </el-dialog>

    <!-- 仓库授权弹窗 -->
    <el-dialog title="授权仓库" :visible.sync="grantVisible" width="520px" append-to-body>
      <el-form :model="grantForm" label-width="100px" size="small">
        <el-form-item label="用户" required>
          <el-select v-model="grantForm.userId" style="width: 100%">
            <el-option v-for="u in authUsers" :key="u.id" :label="u.username" :value="u.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="授权仓库" required>
          <el-select v-model="grantForm.warehouseIds" multiple style="width: 100%">
            <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName" :value="w.id" />
          </el-select>
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="grantVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitGrant">授权</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  v53Meta, waveTemplateSave, waveTemplatePage, waveTemplateDelete, waveGenerate,
  escalationRuleSave, escalationRulePage, escalationRun,
  whAuthList, whAuthSave, whAuthRevoke,
  auditPage, errorRate,
  RELEASE_MODES, ESCALATE_ROLES
} from '@/api/wms_v53'

const EMPTY_REPORT = () => ({ days: 7, exceptionOrders: 0, checkDiff: 0, shortPick: 0, total: 0, details: { exceptions: [], checkDiffs: [], shortPicks: [] } })

export default {
  name: 'V53Audit',
  data () {
    return {
      tab: 'wave',
      releaseModes: RELEASE_MODES,
      escalateRoles: ESCALATE_ROLES,
      meta: { owners: [], warehouses: [], skus: [], locations: [] },
      loading: false, submitting: false, running: false,
      wtQ: { warehouseId: '', enabled: '' }, templateRows: [],
      templateVisible: false, templateForm: {},
      ruleRows: [],
      ruleVisible: false, ruleForm: {},
      authUser: '', authUsers: [], authRows: [],
      grantVisible: false, grantForm: { userId: '', warehouseIds: [] },
      auQ: { bizType: '', bizNo: '', fieldName: '' }, auditRows: [],
      erQ: { warehouseId: '', days: 7 }, erTab: 'ex', report: EMPTY_REPORT()
    }
  },
  mounted () {
    this.loadMeta()
    this.loadWaveTemplates()
  },
  methods: {
    async loadMeta () {
      const r = await v53Meta()
      const m = r.data || r
      this.meta = {
        owners: m.owners || [],
        warehouses: m.warehouses || [],
        skus: m.skus || [],
        locations: m.locations || []
      }
    },
    onTab () {
      if (this.tab === 'wave') this.loadWaveTemplates()
      else if (this.tab === 'escalation') this.loadRules()
      else if (this.tab === 'wh-auth') this.loadAuth()
      else if (this.tab === 'audit') this.loadAudit()
      else this.loadErrorRate()
    },
    // ---------- 波次模板 ----------
    async loadWaveTemplates () {
      this.loading = true
      try {
        const q = { pageNum: 1, pageSize: 50 }
        if (this.wtQ.warehouseId !== '' && this.wtQ.warehouseId != null) q.warehouseId = this.wtQ.warehouseId
        if (this.wtQ.enabled !== '' && this.wtQ.enabled != null) q.enabled = this.wtQ.enabled
        const r = await waveTemplatePage(q)
        this.templateRows = (r.data || r).records || []
      } finally { this.loading = false }
    },
    resetWaveTemplates () { this.wtQ = { warehouseId: '', enabled: '' }; this.loadWaveTemplates() },
    openTemplate (row) {
      this.templateForm = row ? {
        id: row.id, templateCode: row.templateCode, templateName: row.templateName, warehouseId: row.warehouseId,
        carrier: row.carrier || '', waveType: row.waveType || '按订单', releaseMode: row.releaseMode || 'MANUAL',
        maxOrders: Number(row.maxOrders) || 50, enabled: Number(row.enabled) === 1, remark: row.remark || ''
      } : { templateCode: '', templateName: '', warehouseId: '', carrier: '', waveType: '按订单', releaseMode: 'MANUAL', maxOrders: 50, enabled: true, remark: '' }
      this.templateVisible = true
    },
    async submitTemplate () {
      const f = this.templateForm
      if (!f.templateCode || !f.templateName || !f.warehouseId) { this.$message.warning('请填写模板编码 / 名称并选择仓库'); return }
      this.submitting = true
      try {
        await waveTemplateSave({ ...f, enabled: f.enabled ? 1 : 0 })
        this.$message.success('波次模板已保存')
        this.templateVisible = false
        this.loadWaveTemplates()
      } catch (e) { /* ignore */ } finally { this.submitting = false }
    },
    async generateWave (row) {
      try { await this.$confirm(`按模板 ${row.templateCode} 生成波次？最多合并 ${row.maxOrders} 张已分配出库单。`, '按模板生成波次', { type: 'warning' }) } catch (e) { return }
      try {
        const r = await waveGenerate(row.templateCode)
        const d = r.data || r
        this.$message.success(`波次已生成：${d.waveNo || ''}（${d.orderCount != null ? d.orderCount : 0} 张单，${d.taskCount != null ? d.taskCount : 0} 张拣货任务）`)
      } catch (e) { /* ignore */ }
    },
    async removeTemplate (row) {
      try { await this.$confirm(`确认删除波次模板 ${row.templateCode}？（软删，删除后不可再按模板生成）`, '删除模板', { type: 'warning' }) } catch (e) { return }
      try {
        await waveTemplateDelete(row.id)
        this.$message.success('模板已删除')
        this.loadWaveTemplates()
      } catch (e) { /* ignore */ }
    },
    // ---------- 异常升级 ----------
    async loadRules () {
      this.loading = true
      try {
        const r = await escalationRulePage({ pageNum: 1, pageSize: 50 })
        this.ruleRows = (r.data || r).records || []
      } finally { this.loading = false }
    },
    resetRules () { this.loadRules() },
    openRule (row) {
      this.ruleForm = row ? {
        id: row.id, ruleCode: row.ruleCode, ruleName: row.ruleName, thresholdMinutes: Number(row.thresholdMinutes) || 30,
        escalateToRole: row.escalateToRole || 'warehouse_manager', enabled: Number(row.enabled) === 1, remark: row.remark || ''
      } : { ruleCode: '', ruleName: '', thresholdMinutes: 30, escalateToRole: 'warehouse_manager', enabled: true, remark: '' }
      this.ruleVisible = true
    },
    async submitRule () {
      const f = this.ruleForm
      if (!f.ruleCode || !f.ruleName) { this.$message.warning('请填写规则编码与名称（阈值为正整数分钟）'); return }
      this.submitting = true
      try {
        await escalationRuleSave({ ...f, enabled: f.enabled ? 1 : 0 })
        this.$message.success('升级规则已保存')
        this.ruleVisible = false
        this.loadRules()
      } catch (e) { /* ignore */ } finally { this.submitting = false }
    },
    async runEscalation () {
      this.running = true
      try {
        const r = await escalationRun()
        const d = r.data || r
        this.$message.success(`扫描 ${d.scannedRules || 0} 条启用规则，升级 ${d.escalated || 0} 条超时异常单`)
      } catch (e) { /* ignore */ } finally { this.running = false }
    },
    // ---------- 仓库授权 ----------
    async loadAuth () {
      this.loading = true
      try {
        const q = {}
        if (this.authUser !== '' && this.authUser != null) q.userId = this.authUser
        const r = await whAuthList(q)
        const d = r.data || r
        this.authRows = d.records || []
        if (d.users && d.users.length) this.authUsers = d.users
      } finally { this.loading = false }
    },
    resetAuth () { this.authUser = ''; this.loadAuth() },
    openGrant () {
      this.grantForm = { userId: '', warehouseIds: [] }
      this.grantVisible = true
    },
    async submitGrant () {
      const f = this.grantForm
      if (!f.userId || !f.warehouseIds || !f.warehouseIds.length) { this.$message.warning('请选择用户与至少一个仓库'); return }
      this.submitting = true
      try {
        const r = await whAuthSave({ userId: f.userId, warehouseIds: f.warehouseIds })
        const d = r.data || r
        this.$message.success(`授权完成，新增 ${d.granted != null ? d.granted : 0} 条（已存在的忽略）`)
        this.grantVisible = false
        this.loadAuth()
      } catch (e) { /* ignore */ } finally { this.submitting = false }
    },
    async revokeAuth (row) {
      try { await this.$confirm(`确认撤销用户 ${row.username} 对仓库「${row.warehouseName}」的授权？撤销后立即生效。`, '撤销授权', { type: 'warning' }) } catch (e) { return }
      try {
        await whAuthRevoke({ userId: row.userId, warehouseId: row.warehouseId })
        this.$message.success('已撤销')
        this.loadAuth()
      } catch (e) { /* ignore */ }
    },
    // ---------- 审计追踪 ----------
    async loadAudit () {
      this.loading = true
      try {
        const r = await auditPage({
          pageNum: 1, pageSize: 50,
          bizType: this.auQ.bizType || undefined,
          bizNo: this.auQ.bizNo || undefined,
          fieldName: this.auQ.fieldName || undefined
        })
        this.auditRows = (r.data || r).records || []
      } finally { this.loading = false }
    },
    resetAudit () { this.auQ = { bizType: '', bizNo: '', fieldName: '' }; this.loadAudit() },
    // ---------- 差错率 ----------
    async loadErrorRate () {
      this.loading = true
      try {
        const params = { days: this.erQ.days || 7 }
        if (this.erQ.warehouseId !== '' && this.erQ.warehouseId != null) params.warehouseId = this.erQ.warehouseId
        const r = await errorRate(params)
        const d = r.data || r
        this.report = {
          days: d.days != null ? d.days : 7,
          exceptionOrders: d.exceptionOrders || 0,
          checkDiff: d.checkDiff || 0,
          shortPick: d.shortPick || 0,
          total: d.total || 0,
          details: d.details || { exceptions: [], checkDiffs: [], shortPicks: [] }
        }
      } catch (e) { /* ignore */ } finally { this.loading = false }
    },
    resetErrorRate () { this.erQ = { warehouseId: '', days: 7 }; this.loadErrorRate() }
  }
}
</script>

<style scoped>
.v53-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v53-head { margin-bottom: 14px; }
.v53-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v53-head p { margin: 0; font-size: 12px; color: #64748b; }
.box { border-radius: 8px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; }
.danger-text { color: #f56c6c; }
.cards { display: flex; gap: 12px; margin-bottom: 14px; flex-wrap: wrap; }
.stat { flex: 1 1 160px; background: #f8fafc; border: 1px solid #e2e8f0; border-radius: 8px; padding: 12px 16px; }
.stat.total { background: #eff6ff; border-color: #bfdbfe; }
.stat-num { font-size: 24px; font-weight: 600; color: #1e293b; line-height: 1.2; }
.stat-label { font-size: 12px; color: #64748b; margin-top: 4px; }
</style>
