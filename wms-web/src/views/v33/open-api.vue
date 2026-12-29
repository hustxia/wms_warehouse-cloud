<template>
  <div class="v32-page">
    <div class="v32-head">
      <div>
        <h2>开放接口与状态回传</h2>
        <p>外部系统通过 HMAC-SHA256 应用签名幂等下单/取消/查询；状态变更按 PULL / PUSH 双模式回传（F-01 / F-02）</p>
      </div>
      <div class="head-actions">
        <el-button size="small" type="primary" icon="el-icon-plus" @click="openEdit()">新增应用</el-button>
        <el-button size="small" icon="el-icon-refresh" @click="load">刷新</el-button>
      </div>
    </div>

    <el-tabs v-model="tab" type="card" @tab-click="load">
      <el-tab-pane label="应用凭证" name="apps">
        <div class="tip">签名头：X-Open-App / X-Open-Timestamp(毫秒) / X-Open-Nonce / X-Open-Signature = HMAC-SHA256(appSecret, appCode + "\n" + timestamp + "\n" + nonce)</div>
        <el-table :data="apps" size="mini" border v-loading="loading" style="margin-top: 8px">
          <el-table-column prop="appCode" label="应用编码" min-width="120" />
          <el-table-column prop="appName" label="应用名称" min-width="130" />
          <el-table-column prop="appType" label="类型" width="80" />
          <el-table-column prop="appKey" label="AppKey" min-width="140" />
          <el-table-column label="AppSecret" min-width="140">
            <template slot-scope="{ row }">{{ row.appSecret }}</template>
          </el-table-column>
          <el-table-column prop="callbackMode" label="回传模式" width="90" />
          <el-table-column prop="callbackUrl" label="回传地址" min-width="160" show-overflow-tooltip />
          <el-table-column label="状态" width="70">
            <template slot-scope="{ row }">
              <el-tag size="mini" :type="row.status === 1 ? 'success' : 'info'">{{ row.status === 1 ? '启用' : '停用' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="210" fixed="right">
            <template slot-scope="{ row }">
              <el-button size="mini" type="text" @click="openEdit(row)">编辑</el-button>
              <el-button size="mini" type="text" @click="resetSecret(row)">重置密钥</el-button>
              <el-button size="mini" type="text" :class="row.status === 1 ? 'danger-btn' : ''" @click="toggleStatus(row)">
                {{ row.status === 1 ? '停用' : '启用' }}
              </el-button>
              <el-button size="mini" type="text" class="danger-btn" @click="removeApp(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>
        <el-pagination small layout="total, prev, pager, next" :total="appTotal" :page-size="20"
          :current-page="appPage" @current-change="p => { appPage = p; load() }" style="margin-top: 8px" />
      </el-tab-pane>

      <el-tab-pane label="回传任务" name="callbacks">
        <div class="filter">
          <el-select v-model="cbFilter.status" size="mini" clearable placeholder="状态" style="width: 120px">
            <el-option label="PENDING" value="PENDING" /><el-option label="SUCCESS" value="SUCCESS" /><el-option label="FAILED" value="FAILED" />
          </el-select>
          <el-input v-model="cbFilter.appCode" size="mini" clearable placeholder="应用编码" style="width: 150px" />
          <el-button size="mini" @click="load">查询</el-button>
        </div>
        <el-table :data="callbacks" size="mini" border v-loading="loading">
          <el-table-column prop="appCode" label="应用" width="110" />
          <el-table-column prop="extOrderNo" label="外部单号" min-width="130" />
          <el-table-column prop="orderNo" label="WMS单号" min-width="130" />
          <el-table-column prop="event" label="事件" width="110" />
          <el-table-column prop="status" label="状态" width="90" />
          <el-table-column prop="attempt" label="尝试" width="60" />
          <el-table-column prop="nextRetryAt" label="下次重试" width="150" />
          <el-table-column prop="lastError" label="最近错误" min-width="160" show-overflow-tooltip />
          <el-table-column label="操作" width="90" fixed="right">
            <template slot-scope="{ row }">
              <el-button size="mini" type="text" @click="retryCb(row)">重投</el-button>
            </template>
          </el-table-column>
        </el-table>
        <el-pagination small layout="total, prev, pager, next" :total="cbTotal" :page-size="20"
          :current-page="cbPage" @current-change="p => { cbPage = p; load() }" style="margin-top: 8px" />
      </el-tab-pane>

      <el-tab-pane label="外部单号映射" name="maps">
        <el-table :data="maps" size="mini" border v-loading="loading">
          <el-table-column prop="appCode" label="应用" width="110" />
          <el-table-column prop="extOrderNo" label="外部单号" min-width="140" />
          <el-table-column prop="wmsDocNo" label="WMS单号" min-width="140" />
          <el-table-column prop="docType" label="单据类型" width="100" />
          <el-table-column prop="extStatus" label="外部状态" width="110" />
          <el-table-column prop="requestId" label="RequestId" min-width="150" show-overflow-tooltip />
        </el-table>
        <el-pagination small layout="total, prev, pager, next" :total="mapTotal" :page-size="20"
          :current-page="mapPage" @current-change="p => { mapPage = p; load() }" style="margin-top: 8px" />
      </el-tab-pane>
    </el-tabs>

    <el-dialog :title="form.id ? '编辑应用' : '新增应用'" :visible.sync="editVisible" width="560px">
      <el-form :model="form" label-width="110px" size="small">
        <el-form-item label="应用编码" required><el-input v-model="form.appCode" :disabled="!!form.id" placeholder="如 ERP-PROD" /></el-form-item>
        <el-form-item label="应用名称" required><el-input v-model="form.appName" /></el-form-item>
        <el-form-item label="应用类型">
          <el-select v-model="form.appType" style="width: 100%">
            <el-option label="ERP" value="ERP" /><el-option label="OMS" value="OMS" /><el-option label="TMS" value="TMS" />
          </el-select>
        </el-form-item>
        <el-form-item label="AppKey" required><el-input v-model="form.appKey" /></el-form-item>
        <el-form-item label="AppSecret">
          <el-input v-model="form.appSecret" type="password" show-password :placeholder="form.id ? '留空保留原密钥' : '留空自动生成'" />
        </el-form-item>
        <el-form-item label="默认仓库ID"><el-input v-model="form.warehouseId" placeholder="下单未指定仓库时使用" /></el-form-item>
        <el-form-item label="回传模式">
          <el-select v-model="form.callbackMode" style="width: 100%">
            <el-option label="PULL 拉取" value="PULL" /><el-option label="PUSH 推送" value="PUSH" />
          </el-select>
        </el-form-item>
        <el-form-item label="回传地址"><el-input v-model="form.callbackUrl" placeholder="PUSH 模式必填" /></el-form-item>
        <el-form-item label="状态">
          <el-select v-model="form.status" style="width: 100%">
            <el-option label="启用" :value="1" /><el-option label="停用" :value="0" />
          </el-select>
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="editVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="saving" @click="saveApp">保存</el-button>
      </div>
    </el-dialog>

    <el-dialog title="应用密钥（仅显示一次）" :visible.sync="secretVisible" width="480px">
      <p class="tip">请妥善保存以下 AppSecret，关闭后不再明文展示：</p>
      <el-input :value="secretText" readonly size="small" />
      <div slot="footer"><el-button size="small" type="primary" @click="secretVisible = false">我已保存</el-button></div>
    </el-dialog>
  </div>
</template>

<script>
import {
  openAppPage, openAppCreate, openAppUpdate, openAppDelete, openAppResetSecret,
  callbackPage, callbackRetry, openMapPage
} from '@/api/wms_v33'

export default {
  name: 'V33OpenApi',
  data () {
    return {
      tab: 'apps', loading: false, saving: false,
      apps: [], appTotal: 0, appPage: 1,
      callbacks: [], cbTotal: 0, cbPage: 1, cbFilter: { status: '', appCode: '' },
      maps: [], mapTotal: 0, mapPage: 1,
      editVisible: false, form: {},
      secretVisible: false, secretText: ''
    }
  },
  mounted () { this.load() },
  methods: {
    async load () {
      this.loading = true
      try {
        if (this.tab === 'apps') {
          const d = (await openAppPage({ pageNum: this.appPage })).data || {}
          this.apps = d.records || []
          this.appTotal = d.total || 0
        } else if (this.tab === 'callbacks') {
          const d = (await callbackPage({ pageNum: this.cbPage, ...this.cbFilter })).data || {}
          this.callbacks = d.records || []
          this.cbTotal = d.total || 0
        } else {
          const d = (await openMapPage({ pageNum: this.mapPage })).data || {}
          this.maps = d.records || []
          this.mapTotal = d.total || 0
        }
      } finally { this.loading = false }
    },
    openEdit (row) {
      this.form = row ? { ...row } : { appType: 'ERP', callbackMode: 'PULL', status: 1, appSecret: '' }
      this.editVisible = true
    },
    async saveApp () {
      if (!this.form.appCode || !this.form.appName || !this.form.appKey) {
        this.$message.warning('应用编码、名称、AppKey 必填')
        return
      }
      this.saving = true
      try {
        if (this.form.id) await openAppUpdate(this.form)
        else await openAppCreate(this.form)
        this.$message.success('已保存')
        this.editVisible = false
        this.load()
      } finally { this.saving = false }
    },
    async toggleStatus (row) {
      await openAppUpdate({ ...row, status: row.status === 1 ? 0 : 1, appSecret: '' })
      this.$message.success('状态已变更')
      this.load()
    },
    async removeApp (row) {
      await this.$confirm(`确认删除应用 ${row.appCode}？`, '提示', { type: 'warning' })
      await openAppDelete(row.id)
      this.$message.success('已删除')
      this.load()
    },
    async resetSecret (row) {
      const d = (await openAppResetSecret(row.id)).data || {}
      this.secretText = d.appSecret || ''
      this.secretVisible = true
      this.load()
    },
    async retryCb (row) {
      await callbackRetry(row.id)
      this.$message.success('已重置为重投')
      this.load()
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
.filter { display: flex; gap: 8px; margin-bottom: 10px; align-items: center; }
.tip { font-size: 12px; color: #5a6478; }
.danger-btn { color: #e1251b; }
</style>
