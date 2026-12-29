<template>
  <div class="v32-page">
    <div class="v32-head">
      <div>
        <h2>任务看板与调度</h2>
        <p>任务池聚合进度、重分配（仅 POOL/ASSIGNED）、超时回收与人员绩效（F-06）</p>
      </div>
      <div class="head-actions">
        <el-input v-model="filter.warehouseId" size="small" clearable placeholder="仓库ID" style="width: 120px" @change="loadBoard" />
        <el-select v-model="filter.status" size="small" clearable placeholder="状态" style="width: 120px" @change="loadBoard">
          <el-option v-for="s in ['POOL', 'ASSIGNED', 'DOING', 'DONE']" :key="s" :label="s" :value="s" />
        </el-select>
        <el-input v-model="filter.assignee" size="small" clearable placeholder="作业员" style="width: 130px" @change="loadBoard" />
        <el-button size="small" icon="el-icon-refresh" @click="loadAll">刷新</el-button>
      </div>
    </div>

    <el-card shadow="never" class="v32-card">
      <div slot="header" class="card-h">
        <span>任务池状态分布 <em>共 {{ board.total || 0 }} 条</em></span>
        <div class="head-actions">
          <el-input v-model="reclaimForm.timeoutMinutes" size="mini" style="width: 110px" placeholder="超时分钟" />
          <el-button size="mini" type="warning" plain @click="doReclaim">超时回收</el-button>
        </div>
      </div>
      <div class="chips">
        <el-tag v-for="(v, k) in board.byStatus" :key="k" size="mini" :type="k === 'POOL' ? 'info' : (k === 'DONE' ? 'success' : 'warning')">
          {{ statusText(k) }}：{{ v }}
        </el-tag>
        <span class="sep">|</span>
        <el-tag v-for="(v, k) in board.byAssignee" :key="k" size="mini" type="info">{{ k }}：{{ v }}</el-tag>
      </div>
      <el-table :data="board.records" size="mini" border v-loading="loading" max-height="380">
        <el-table-column prop="pool_no" label="池任务号" min-width="150" />
        <el-table-column prop="task_type" label="类型" width="90" />
        <el-table-column prop="task_no" label="来源任务号" min-width="140" />
        <el-table-column prop="warehouse_id" label="仓库" width="80" />
        <el-table-column prop="order_id" label="单据" width="90" />
        <el-table-column prop="task_qty" label="数量" width="80" />
        <el-table-column prop="status" label="状态" width="100">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="row.status === 'DONE' ? 'success' : (row.status === 'POOL' ? 'info' : 'warning')">{{ statusText(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="assignee" label="作业员" width="100" />
        <el-table-column prop="priority" label="优先级" width="70" align="center" />
        <el-table-column prop="claimed_at" label="领取时间" width="150" />
        <el-table-column label="操作" width="130" align="center">
          <template slot-scope="{ row }">
            <el-button v-if="row.status === 'POOL' || row.status === 'ASSIGNED'" type="text" size="mini" @click="doReassign(row)">重分配</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card shadow="never" class="v32-card">
      <div slot="header" class="card-h"><span>人员绩效 <em>只读统计，差错来自异常单责任人</em></span></div>
      <el-table :data="perf" size="mini" border>
        <el-table-column prop="username" label="作业员" />
        <el-table-column prop="task_count" label="任务数" />
        <el-table-column prop="done_count" label="完成数" />
        <el-table-column prop="total_qty" label="任务总量" />
        <el-table-column prop="errorCount" label="异常差错数" />
      </el-table>
    </el-card>
  </div>
</template>

<script>
import { pdaTaskBoard, pdaTaskReassign, pdaTaskReclaim, pdaTaskPerformance } from '@/api/wms_v32'

export default {
  name: 'V32TaskDispatch',
  data () {
    return {
      loading: false,
      filter: { warehouseId: '', status: '', assignee: '' },
      board: { byStatus: {}, byAssignee: {}, records: [], total: 0 },
      reclaimForm: { timeoutMinutes: '60' },
      perf: []
    }
  },
  mounted () { this.loadAll() },
  methods: {
    loadAll () { this.loadBoard(); this.loadPerf() },
    params (extra) {
      const p = { ...extra }
      if (this.filter.warehouseId !== '') p.warehouseId = this.filter.warehouseId
      if (this.filter.status) p.status = this.filter.status
      if (this.filter.assignee) p.assignee = this.filter.assignee
      return p
    },
    async loadBoard () {
      this.loading = true
      try {
        const res = await pdaTaskBoard(this.params({}))
        this.board = res.data || { byStatus: {}, byAssignee: {}, records: [], total: 0 }
      } finally { this.loading = false }
    },
    async loadPerf () {
      const res = await pdaTaskPerformance(this.filter.warehouseId === '' ? {} : { warehouseId: this.filter.warehouseId })
      this.perf = (res.data && res.data.records) || []
    },
    doReassign (row) {
      this.$prompt(`把任务 ${row.pool_no} 分配给（填用户名）`, '任务重分配', {
        inputPlaceholder: '如 operator01',
        inputPattern: /\S+/,
        inputErrorMessage: '用户名不能为空'
      }).then(async ({ value }) => {
        await pdaTaskReassign(row.id, value.trim())
        this.$message.success('已重分配')
        this.loadAll()
      }).catch(() => {})
    },
    async doReclaim () {
      const res = await pdaTaskReclaim(this.params({ timeoutMinutes: this.reclaimForm.timeoutMinutes || 60 }))
      this.$message.success(`超时回收 ${res.data.reclaimed} 条`)
      this.loadAll()
    },
    statusText (s) {
      return { POOL: '待抢', ASSIGNED: '已指派', DOING: '执行中', DONE: '已完成' }[s] || s
    }
  }
}
</script>

<style scoped>
.v32-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v32-head { display: flex; justify-content: space-between; align-items: flex-end; margin-bottom: 14px; flex-wrap: wrap; gap: 10px; }
.v32-head h2 { margin: 0; font-size: 20px; color: #1f2a44; }
.v32-head p { margin: 4px 0 0; font-size: 12px; color: #8792a8; }
.head-actions { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
.v32-card { margin-bottom: 14px; border-radius: 10px; }
.card-h { display: flex; justify-content: space-between; align-items: center; font-weight: 600; color: #1f2a44; }
.card-h em { font-style: normal; font-weight: 400; font-size: 11px; color: #98a2b3; margin-left: 8px; }
.chips { display: flex; gap: 6px; flex-wrap: wrap; align-items: center; margin-bottom: 10px; }
.sep { color: #d0d7e2; }
</style>
