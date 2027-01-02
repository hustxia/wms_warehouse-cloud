<template>
  <div class="v80-page">
    <div class="v80-head">
      <div>
        <h2>组织主数据（多组织收口）</h2>
        <p>M2-12 组织 CRUD（单层，不做组织树）· 默认组织（单据 org_id 为空时的归属）· 单据按组织过滤（越权返回空集，不报 500）· 单据组织归属落库</p>
      </div>
      <div>
        <el-button size="small" type="primary" @click="openCreate">新增组织</el-button>
        <el-button size="small" @click="reload">刷新</el-button>
      </div>
    </div>

    <el-alert v-if="scope" type="info" :closable="false" class="scope-tip"
      :title="scope.mode === 'ALL'
        ? ('当前用户组织范围：全部（默认组织 ' + (scope.defaultOrgId || '未配置') + '）')
        : ('当前用户组织范围：' + (scope.orgIds || []).length + ' 个组织（默认组织 ' + (scope.defaultOrgId || '未配置') + '）；越权组织查询返回空集')" />

    <el-card shadow="never" class="box">
      <div class="bar">
        <el-input v-model="q.orgCode" size="small" clearable placeholder="组织编码" style="width: 170px" />
        <el-input v-model="q.orgName" size="small" clearable placeholder="组织名称" style="width: 190px" />
        <el-select v-model="q.status" size="small" clearable placeholder="状态" style="width: 120px">
          <el-option v-for="o in statusOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-button size="small" type="primary" @click="load">查询</el-button>
        <el-button size="small" @click="reset">重置</el-button>
      </div>
      <el-table :data="records" size="mini" border v-loading="loading">
        <el-table-column prop="orgCode" label="组织编码" min-width="150" />
        <el-table-column prop="orgName" label="组织名称" min-width="180" />
        <el-table-column label="组织类型" width="130">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(ORG_TYPES, row.orgType)">{{ labelOf(ORG_TYPES, row.orgType) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="默认组织" width="110">
          <template slot-scope="{ row }">
            <el-tag v-if="isDefault(row)" size="mini" type="danger">默认</el-tag>
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(ENABLE_STATUSES, row.status)">{{ labelOf(ENABLE_STATUSES, row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="remark" label="备注" min-width="220" show-overflow-tooltip />
        <el-table-column label="更新" min-width="160">
          <template slot-scope="{ row }">{{ row.updateBy || row.createBy }} / {{ row.updateTime || row.createTime }}</template>
        </el-table-column>
        <el-table-column label="操作" width="210">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" @click="openEdit(row)">编辑</el-button>
            <el-button size="mini" type="text" :disabled="isDefault(row)" @click="setDefault(row)">设为默认</el-button>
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
      <div class="sub-head">单据按组织过滤（fail-closed：越权组织返回空集，不返回 500）+ 组织归属落库</div>
      <div class="bar">
        <el-select v-model="dq.docType" size="small" style="width: 160px">
          <el-option v-for="o in docTypeOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-input v-model="dq.orderNo" size="small" clearable placeholder="单据号" style="width: 190px" />
        <el-select v-model="dq.orgId" size="small" clearable placeholder="组织（含默认组织）" style="width: 220px">
          <el-option v-for="o in orgOptions" :key="o.id" :label="o.orgCode + ' ' + o.orgName" :value="o.id" />
        </el-select>
        <el-input v-model="dq.status" size="small" clearable placeholder="单据状态" style="width: 140px" />
        <el-button size="small" type="primary" @click="loadDocs">查询</el-button>
        <el-button size="small" @click="resetDocs">重置</el-button>
      </div>
      <el-alert v-if="docEmptyHint" type="warning" :closable="false" :title="docEmptyHint" />
      <el-table :data="docs" size="mini" border v-loading="docLoading">
        <el-table-column label="单据类型" width="110">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(DOC_TYPES, row.docType)">{{ labelOf(DOC_TYPES, row.docType) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="orderNo" label="单据号" min-width="180" />
        <el-table-column label="组织" min-width="180">
          <template slot-scope="{ row }">{{ row.orgName }}</template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="140" />
        <el-table-column prop="ownerId" label="货主ID" width="150" />
        <el-table-column prop="createTime" label="创建时间" min-width="160" />
        <el-table-column label="操作" width="130">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" @click="openBind(row)">归入组织</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager">
        <el-pagination small layout="total,prev,pager,next" :total="docTotal" :current-page="dq.pageNum" :page-size="dq.pageSize"
          @current-change="p => { dq.pageNum = p; loadDocs() }" />
      </div>
    </el-card>

    <el-dialog :title="form.id ? '编辑组织' : '新增组织'" :visible.sync="formVisible" width="520px">
      <el-form size="small" label-width="100px">
        <el-form-item label="组织编码" required>
          <el-input v-model="form.orgCode" maxlength="32" placeholder="如 ORG-SH" />
        </el-form-item>
        <el-form-item label="组织名称" required>
          <el-input v-model="form.orgName" maxlength="128" placeholder="如 上海运营中心" />
        </el-form-item>
        <el-form-item label="组织类型">
          <el-select v-model="form.orgType" style="width: 100%">
            <el-option v-for="o in orgTypeOptions" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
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
        <el-form-item label="上级组织">
          <!-- 单层组织：不做组织树，parent_id 恒为 0 -->
          <el-input value="0（单层，不做组织树）" disabled />
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="formVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="saving" @click="submit">保存</el-button>
      </div>
    </el-dialog>

    <el-dialog title="单据组织归属" :visible.sync="bindVisible" width="480px">
      <el-form size="small" label-width="100px">
        <el-form-item label="单据">
          <el-input :value="bindForm.docType + ' / ' + bindForm.docNo" disabled />
        </el-form-item>
        <el-form-item label="目标组织" required>
          <el-select v-model="bindForm.orgId" filterable placeholder="选择组织" style="width: 100%">
            <el-option v-for="o in orgOptions" :key="o.id" :label="o.orgCode + ' ' + o.orgName" :value="o.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="">
          <span class="muted">单据 org_id 可空，为空即视为默认组织；写入后查询按组织过滤生效。</span>
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="bindVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="binding" @click="submitBind">确认归入</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  ORG_TYPES, DOC_TYPES, ENABLE_STATUSES, labelOf, typeOf, optionOf,
  v80Meta, orgPage, orgSave, orgRemove, orgSetDefault,
  orgDocPage, orgDocBind
} from './api'

export default {
  name: 'V80MasterOrg',
  data() {
    return {
      ORG_TYPES,
      DOC_TYPES,
      ENABLE_STATUSES,
      scope: null,
      orgs: [],
      q: { orgCode: '', orgName: '', status: '', pageNum: 1, pageSize: 20 },
      records: [],
      total: 0,
      loading: false,
      formVisible: false,
      saving: false,
      form: this.blankForm(),
      dq: { docType: 'INBOUND', orderNo: '', orgId: '', status: '', pageNum: 1, pageSize: 20 },
      docs: [],
      docTotal: 0,
      docLoading: false,
      docEmptyHint: '',
      bindVisible: false,
      binding: false,
      bindForm: { docType: 'INBOUND', docId: '', docNo: '', orgId: '' }
    }
  },
  computed: {
    statusOptions() { return optionOf(ENABLE_STATUSES) },
    orgTypeOptions() { return optionOf(ORG_TYPES) },
    docTypeOptions() { return optionOf(DOC_TYPES) },
    orgOptions() { return this.orgs || [] }
  },
  created() {
    this.reload()
  },
  methods: {
    labelOf,
    typeOf,
    blankForm() {
      return { id: '', orgCode: '', orgName: '', orgType: 'OPERATION', status: 1, remark: '' }
    },
    isDefault(row) {
      return row.isDefault === 1 || row.isDefault === '1' || row.isDefault === true
    },
    async reload() {
      await this.loadMeta()
      await this.load()
      await this.loadDocs()
    },
    async loadMeta() {
      const data = await v80Meta()
      this.orgs = data.orgs || []
      this.scope = data.orgScope || null
    },
    async load() {
      this.loading = true
      try {
        const data = await orgPage(this.q)
        this.records = data.records || []
        this.total = data.total || 0
      } finally {
        this.loading = false
      }
    },
    reset() {
      this.q = { orgCode: '', orgName: '', status: '', pageNum: 1, pageSize: 20 }
      this.load()
    },
    openCreate() {
      this.form = this.blankForm()
      this.formVisible = true
    },
    openEdit(row) {
      this.form = {
        id: row.id,
        orgCode: row.orgCode,
        orgName: row.orgName,
        orgType: row.orgType || 'OPERATION',
        status: Number(row.status) === 0 ? 0 : 1,
        remark: row.remark || ''
      }
      this.formVisible = true
    },
    async submit() {
      if (!this.form.orgCode || !this.form.orgName) {
        this.$message.warning('组织编码与组织名称不能为空')
        return
      }
      this.saving = true
      try {
        await orgSave(this.form)
        this.$message.success('组织已保存')
        this.formVisible = false
        await this.reload()
      } finally {
        this.saving = false
      }
    },
    async setDefault(row) {
      await orgSetDefault(row.id)
      this.$message.success('已切换默认组织：' + row.orgName)
      await this.reload()
    },
    async remove(row) {
      await this.confirm('确认删除组织 ' + row.orgName + '？默认组织与被单据引用的组织不允许删除。')
      await orgRemove(row.id)
      this.$message.success('组织已删除')
      await this.reload()
    },
    confirm(msg) {
      return new Promise((resolve, reject) => {
        this.$confirm(msg, '提示', { type: 'warning' })
          .then(resolve)
          .catch(reject)
      })
    },
    async loadDocs() {
      this.docLoading = true
      this.docEmptyHint = ''
      try {
        const data = await orgDocPage(this.dq)
        this.docs = data.records || []
        this.docTotal = data.total || 0
        if (this.dq.orgId && this.docTotal === 0) {
          this.docEmptyHint = '该组织下没有单据：可能确实没有数据，也可能是当前用户无此组织权限（fail-closed 返回空集而不是报错）'
        }
      } finally {
        this.docLoading = false
      }
    },
    resetDocs() {
      this.dq = { docType: 'INBOUND', orderNo: '', orgId: '', status: '', pageNum: 1, pageSize: 20 }
      this.loadDocs()
    },
    openBind(row) {
      this.bindForm = {
        docType: row.docType,
        docId: row.id,
        docNo: row.orderNo,
        orgId: row.orgId || (this.scope && this.scope.defaultOrgId) || ''
      }
      this.bindVisible = true
    },
    async submitBind() {
      if (!this.bindForm.orgId) {
        this.$message.warning('请选择目标组织')
        return
      }
      this.binding = true
      try {
        const data = await orgDocBind(this.bindForm)
        this.$message.success('单据已归入组织' + (data && data.replayed ? '（requestId 回放，未重复落库）' : ''))
        this.bindVisible = false
        await this.loadDocs()
      } finally {
        this.binding = false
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
.scope-tip { margin-bottom: 12px; }
</style>
