<template>
  <div class="v82-page">
    <div class="v82-head">
      <div>
        <h2>差异原因码配置（列转行，零 DDL）</h2>
        <p>原因码是配置数据：新增一个原因码 = 在 wms_stocktake_diff_reason 插一行，不需要改表结构、不需要发版。停用只影响「新差异能否选用」，历史差异行已记录的原因码不受影响。</p>
      </div>
      <div class="no-print">
        <el-button size="small" type="primary" @click="openCreate">新增原因码</el-button>
        <el-button size="small" @click="load">刷新</el-button>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <div class="bar no-print">
        <el-input v-model="q.reasonCode" size="small" clearable placeholder="原因码" style="width: 165px" />
        <el-input v-model="q.reasonName" size="small" clearable placeholder="原因名称" style="width: 185px" />
        <el-select v-model="q.diffDirection" size="small" clearable placeholder="适用方向" style="width: 150px">
          <el-option v-for="(label, k) in DIRECTIONS" :key="k" :label="label" :value="k" />
        </el-select>
        <el-select v-model="q.enabled" size="small" clearable placeholder="状态" style="width: 125px">
          <el-option label="启用" :value="1" /><el-option label="停用" :value="0" />
        </el-select>
        <el-button size="small" type="primary" @click="load">查询</el-button>
        <el-button size="small" @click="reset">重置</el-button>
      </div>

      <el-table :data="records" size="mini" border v-loading="loading">
        <el-table-column prop="reasonCode" label="原因码" width="160" />
        <el-table-column prop="reasonName" label="原因名称" min-width="170" />
        <el-table-column label="适用方向" width="120">
          <template slot-scope="{ row }">{{ DIRECTIONS[row.diffDirection] || row.diffDirection }}</template>
        </el-table-column>
        <el-table-column prop="category" label="分类" width="100" />
        <el-table-column prop="sortNo" label="排序" width="80" class-name="num" />
        <el-table-column label="状态" width="90">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="Number(row.enabled) === 1 ? 'success' : 'info'">{{ Number(row.enabled) === 1 ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="remark" label="备注" min-width="200" show-overflow-tooltip />
        <el-table-column prop="updateTime" label="更新时间" width="165" />
        <el-table-column label="操作" width="150" class-name="no-print">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" @click="openEdit(row)">编辑</el-button>
            <el-button size="mini" type="text" @click="toggle(row)">{{ Number(row.enabled) === 1 ? '停用' : '启用' }}</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager no-print">
        <el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize" @current-change="p => { q.pageNum = p; load() }" />
      </div>
      <div class="muted">{{ caliber }}</div>
    </el-card>

    <el-dialog :title="form.id ? '编辑原因码' : '新增原因码（插一行即可，零 DDL）'" :visible.sync="dialogVisible" width="600px">
      <el-form size="small" label-width="110px">
        <el-form-item label="原因码" required>
          <el-input v-model="form.reasonCode" :disabled="!!form.id" placeholder="大写字母开头，如 PICK_MISS" />
        </el-form-item>
        <el-form-item label="原因名称" required>
          <el-input v-model="form.reasonName" placeholder="如 拣货漏记/多发" />
        </el-form-item>
        <el-form-item label="适用方向">
          <el-select v-model="form.diffDirection" style="width: 100%">
            <el-option v-for="(label, k) in DIRECTIONS" :key="k" :label="label" :value="k" />
          </el-select>
        </el-form-item>
        <el-form-item label="分类"><el-input v-model="form.category" placeholder="作业 / 系统 / 外部 / 管理" /></el-form-item>
        <el-form-item label="排序号"><el-input-number v-model="form.sortNo" :min="0" :max="9999" /></el-form-item>
        <el-form-item label="状态">
          <el-switch v-model="form.enabled" :active-value="1" :inactive-value="0" active-text="启用" inactive-text="停用" />
        </el-form-item>
        <el-form-item label="备注"><el-input v-model="form.remark" type="textarea" :rows="2" placeholder="选填，写清什么场景用这个原因码" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="dialogVisible = false">取消</el-button>
        <el-button size="small" type="primary" @click="submit">保存</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import { DIRECTIONS, reasonPage, reasonSave, reasonToggle } from './api'

const emptyQ = () => ({ pageNum: 1, pageSize: 10, reasonCode: '', reasonName: '', diffDirection: '', enabled: '' })
const emptyForm = () => ({ id: '', reasonCode: '', reasonName: '', diffDirection: 'BOTH', category: '', sortNo: 100, enabled: 1, remark: '' })

export default {
  name: 'V82StocktakeReason',
  data () {
    return {
      DIRECTIONS,
      q: emptyQ(), records: [], total: 0, loading: false, caliber: '',
      dialogVisible: false, form: emptyForm()
    }
  },
  created () { this.load() },
  methods: {
    async load () {
      this.loading = true
      try {
        const r = await reasonPage({ ...this.q })
        this.records = (r && r.records) || []
        this.total = (r && r.total) || 0
        this.caliber = (r && r.reasonCaliber) || ''
      } catch (e) { /* 拦截器已提示 */ }
      this.loading = false
    },
    reset () { this.q = emptyQ(); this.load() },
    openCreate () { this.form = emptyForm(); this.dialogVisible = true },
    openEdit (row) {
      this.form = {
        id: row.id, reasonCode: row.reasonCode, reasonName: row.reasonName,
        diffDirection: row.diffDirection || 'BOTH', category: row.category || '',
        sortNo: Number(row.sortNo) || 100, enabled: Number(row.enabled), remark: row.remark || ''
      }
      this.dialogVisible = true
    },
    async submit () {
      if (!this.form.reasonCode) return this.$message.warning('原因码必填')
      if (!this.form.reasonName) return this.$message.warning('原因名称必填')
      try {
        const r = await reasonSave({ ...this.form })
        this.$message.success((r.replayed ? '幂等重放：' : '') + (r.created ? '已新增原因码 ' : '已更新原因码 ') + r.reasonCode)
        this.dialogVisible = false
        this.load()
      } catch (e) { /* 拦截器已提示 */ }
    },
    async toggle (row) {
      const next = Number(row.enabled) === 1 ? 0 : 1
      try {
        const r = await reasonToggle({ id: row.id, enabled: next })
        this.$message.success((r.replayed ? '幂等重放：' : '') + (next === 1 ? '已启用 ' : '已停用 ') + r.reasonCode)
        this.load()
      } catch (e) { /* 拦截器已提示 */ }
    }
  }
}
</script>

<style scoped>
.v82-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v82-head { margin-bottom: 14px; display: flex; justify-content: space-between; align-items: flex-start; }
.v82-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v82-head p { margin: 0; font-size: 12px; color: #64748b; max-width: 1080px; line-height: 1.7; }
.box { border-radius: 8px; margin-bottom: 12px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; line-height: 1.8; margin-top: 8px; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.num { font-variant-numeric: tabular-nums; }
</style>
