<template>
  <div class="v32-page">
    <div class="v32-head">
      <div>
        <h2>盘点计划</h2>
        <p>计划 CRUD、周期生成既有盘点单（未终态不重复生成）、盲盘/动态冻结与盈亏报表（F-10）</p>
      </div>
      <el-button size="small" icon="el-icon-refresh" @click="load">刷新</el-button>
    </div>

    <div class="filter">
      <el-select v-model="filter.enabled" size="mini" clearable placeholder="启用状态" style="width: 130px" @change="load">
        <el-option label="启用" :value="1" />
        <el-option label="停用" :value="0" />
      </el-select>
      <el-button type="primary" size="mini" icon="el-icon-plus" @click="open(null)">新增计划</el-button>
    </div>

    <el-table :data="rows" size="mini" border v-loading="loading">
      <el-table-column prop="plan_no" label="计划编号" min-width="140" />
      <el-table-column prop="plan_name" label="计划名称" min-width="140" />
      <el-table-column prop="warehouse_id" label="仓库" width="80" />
      <el-table-column prop="zone_id" label="库区" width="80" />
      <el-table-column prop="cycle_type" label="周期" width="90" />
      <el-table-column prop="cycle_day" label="周期日" width="80" align="center" />
      <el-table-column label="盲盘" width="70" align="center">
        <template slot-scope="{ row }"><el-tag size="mini" :type="row.blind_flag ? 'warning' : 'info'">{{ row.blind_flag ? '是' : '否' }}</el-tag></template>
      </el-table-column>
      <el-table-column label="动态" width="70" align="center">
        <template slot-scope="{ row }"><el-tag size="mini" :type="row.dynamic_flag ? 'warning' : 'info'">{{ row.dynamic_flag ? '是' : '否' }}</el-tag></template>
      </el-table-column>
      <el-table-column prop="owner_username" label="负责人" width="110" />
      <el-table-column prop="next_run_date" label="下次生成" width="120" />
      <el-table-column prop="last_order_id" label="最近盘点单" width="140" />
      <el-table-column label="启用" width="70" align="center">
        <template slot-scope="{ row }"><el-tag size="mini" :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '是' : '否' }}</el-tag></template>
      </el-table-column>
      <el-table-column label="操作" width="250" align="center">
        <template slot-scope="{ row }">
          <el-button type="text" size="mini" @click="doGenerate(row)">生成盘点单</el-button>
          <el-button type="text" size="mini" :disabled="!row.last_order_id" @click="doReport(row)">盈亏报表</el-button>
          <el-button type="text" size="mini" @click="open(row)">编辑</el-button>
          <el-button type="text" size="mini" class="danger-btn" @click="doDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <!-- 计划编辑 -->
    <el-dialog :title="form.id ? '编辑盘点计划' : '新增盘点计划'" :visible.sync="dlg" width="520px">
      <el-form label-width="100px" size="small">
        <el-form-item label="计划编号"><el-input v-model="form.planNo" :disabled="!!form.id" /></el-form-item>
        <el-form-item label="计划名称"><el-input v-model="form.planName" /></el-form-item>
        <el-form-item label="仓库ID"><el-input v-model="form.warehouseId" placeholder="默认 1001" /></el-form-item>
        <el-form-item label="库区ID(可空)"><el-input v-model="form.zoneId" /></el-form-item>
        <el-form-item label="周期类型">
          <el-select v-model="form.cycleType" style="width: 100%">
            <el-option label="每日 DAILY" value="DAILY" />
            <el-option label="每周 WEEKLY" value="WEEKLY" />
            <el-option label="每月 MONTHLY" value="MONTHLY" />
          </el-select>
        </el-form-item>
        <el-form-item label="周期日"><el-input v-model="form.cycleDay" placeholder="周几(1-7) 或 几号(1-31)" /></el-form-item>
        <el-form-item label="盲盘"><el-switch v-model="form.blindFlag" :active-value="1" :inactive-value="0" /></el-form-item>
        <el-form-item label="动态盘点"><el-switch v-model="form.dynamicFlag" :active-value="1" :inactive-value="0" /></el-form-item>
        <el-form-item label="负责人"><el-input v-model="form.ownerUsername" /></el-form-item>
        <el-form-item label="下次生成日"><el-date-picker v-model="form.nextRunDate" type="date" value-format="yyyy-MM-dd" style="width: 100%" /></el-form-item>
        <el-form-item label="启用"><el-switch v-model="form.enabled" :active-value="1" :inactive-value="0" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="form.remark" /></el-form-item>
      </el-form>
      <span slot="footer">
        <el-button size="small" @click="dlg = false">取消</el-button>
        <el-button size="small" type="primary" @click="save">保存</el-button>
      </span>
    </el-dialog>

    <!-- 盈亏报表 -->
    <el-dialog :title="`盘点盈亏报表 · ${reportTitle}`" :visible.sync="reportDlg" width="640px">
      <div class="rep-sum">
        <span>盘盈合计 <b class="ok">{{ report.profitQty }}</b></span>
        <span>盘亏合计 <b class="danger">{{ report.lossQty }}</b></span>
        <span>盘点单ID {{ report.orderId || '—' }}</span>
      </div>
      <el-table :data="report.rows || []" size="mini" border max-height="360">
        <el-table-column prop="sku_id" label="SKU" width="90" />
        <el-table-column prop="location_id" label="库位" width="90" />
        <el-table-column prop="batch_no" label="批次" width="120" />
        <el-table-column prop="system_qty" label="账面" width="90" />
        <el-table-column prop="counted_qty" label="实盘" width="90" />
        <el-table-column prop="diff_qty" label="差异" width="90" />
        <el-table-column prop="status" label="状态" />
      </el-table>
    </el-dialog>
  </div>
</template>

<script>
import {
  stocktakePlanPage, stocktakePlanCreate, stocktakePlanUpdate, stocktakePlanDelete,
  stocktakePlanGenerate, stocktakePlanReport
} from '@/api/wms_v32'

export default {
  name: 'V32StocktakePlan',
  data () {
    return {
      loading: false,
      filter: { enabled: '' },
      rows: [],
      dlg: false,
      form: {},
      reportDlg: false,
      reportTitle: '',
      report: {}
    }
  },
  mounted () { this.load() },
  methods: {
    async load () {
      this.loading = true
      try {
        const res = await stocktakePlanPage({ enabled: this.filter.enabled === '' ? undefined : this.filter.enabled })
        this.rows = (res.data && res.data.records) || []
      } finally { this.loading = false }
    },
    open (row) {
      this.form = row ? { ...row } : {
        planNo: '', planName: '', warehouseId: '1001', cycleType: 'WEEKLY', cycleDay: 1,
        blindFlag: 1, dynamicFlag: 0, ownerUsername: 'admin', enabled: 1
      }
      this.dlg = true
    },
    async save () {
      if (this.form.id) await stocktakePlanUpdate(this.form)
      else await stocktakePlanCreate(this.form)
      this.$message.success('已保存')
      this.dlg = false
      this.load()
    },
    doDelete (row) {
      this.$confirm(`删除盘点计划 ${row.plan_no}？`, '确认', { type: 'warning' }).then(async () => {
        await stocktakePlanDelete(row.id)
        this.$message.success('已删除')
        this.load()
      }).catch(() => {})
    },
    async doGenerate (row) {
      const res = await stocktakePlanGenerate(row.id)
      const d = res.data || {}
      this.$message.success(d.created ? `已生成盘点单 ${d.stocktakeNo || d.stocktakeId}` : `存在未终态盘点单 ${d.stocktakeNo}，已跳过`)
      this.load()
    },
    async doReport (row) {
      const res = await stocktakePlanReport(row.id)
      this.report = res.data || {}
      this.reportTitle = row.plan_no
      this.reportDlg = true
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
.danger-btn { color: #e1251b; }
.rep-sum { display: flex; gap: 24px; font-size: 13px; color: #5a6478; margin-bottom: 10px; }
.rep-sum b { font-size: 18px; }
.rep-sum b.ok { color: #12b76a; }
.rep-sum b.danger { color: #e1251b; }
</style>
