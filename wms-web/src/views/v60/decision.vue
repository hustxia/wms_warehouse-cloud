<template>
  <div class="v60-page">
    <div class="v60-head">
      <div>
        <h2>V6.0 策略决策留痕</h2>
        <p>只追加、无 deleted 列、无改删入口 · 每次策略命中都可回溯规则编码、动作、输入、结果与理由</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <div class="bar">
        <el-select v-model="q.strategyCode" size="small" clearable placeholder="策略编码" style="width: 190px">
          <el-option v-for="d in defs" :key="d.strategyCode" :label="d.strategyName" :value="d.strategyCode" />
        </el-select>
        <el-select v-model="q.bizType" size="small" clearable placeholder="业务类型" style="width: 140px">
          <el-option v-for="t in bizTypes" :key="t" :label="t" :value="t" />
        </el-select>
        <el-input v-model="q.bizNo" size="small" clearable placeholder="业务单号" style="width: 180px" />
        <el-input v-model="q.requestId" size="small" clearable placeholder="幂等键 requestId" style="width: 200px" />
        <el-button size="small" type="primary" @click="load">查询</el-button>
        <el-button size="small" @click="reset">重置</el-button>
        <span class="muted">决策日志表只追加，查询不拼 deleted 条件</span>
      </div>
      <el-table :data="records" size="mini" border v-loading="loading">
        <el-table-column prop="id" label="日志ID" width="110" />
        <el-table-column prop="strategyCode" label="策略编码" min-width="160" />
        <el-table-column prop="ruleCode" label="规则编码" min-width="140" />
        <el-table-column prop="actionCode" label="动作编码" width="150" />
        <el-table-column prop="bizType" label="业务类型" width="110" />
        <el-table-column prop="bizNo" label="业务单号" min-width="170" show-overflow-tooltip />
        <el-table-column prop="warehouseId" label="仓库" width="80" />
        <el-table-column prop="ownerId" label="货主" width="80" />
        <el-table-column prop="reason" label="决策理由" min-width="240" show-overflow-tooltip />
        <el-table-column prop="operator" label="操作人" width="100" />
        <el-table-column prop="operatedAt" label="决策时间" min-width="160" />
        <el-table-column label="操作" width="90">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize" @current-change="p => { q.pageNum = p; load() }" /></div>
    </el-card>

    <el-dialog title="决策快照" :visible.sync="detailVisible" width="760px">
      <div v-if="detail" class="snap">
        <div><b>策略 / 规则 / 动作：</b>{{ detail.strategyCode }} / {{ detail.ruleCode }} / {{ detail.actionCode }}</div>
        <div><b>业务类型 / 单号：</b>{{ detail.bizType }} / {{ detail.bizNo }}</div>
        <div><b>决策理由：</b>{{ detail.reason }}</div>
        <div><b>幂等键：</b>{{ detail.requestId || '—' }}　<b>操作人：</b>{{ detail.operator }}　<b>时间：</b>{{ detail.operatedAt }}</div>
        <div class="sub-head">输入 JSON</div><pre>{{ detail.inputJson || '—' }}</pre>
        <div class="sub-head">结果 JSON</div><pre>{{ detail.resultJson || '—' }}</pre>
      </div>
      <div slot="footer"><el-button size="small" @click="detailVisible = false">关闭</el-button></div>
    </el-dialog>
  </div>
</template>

<script>
import { v60Meta, decisionPage, decisionDetail } from '@/api/wms_v60'

const emptyQ = () => ({ pageNum: 1, pageSize: 10, strategyCode: '', bizType: '', bizNo: '', requestId: '' })

export default {
  name: 'V60Decision',
  data () {
    return {
      defs: [], bizTypes: ['ALLOCATE', 'PICK', 'WAVE', 'SPLIT', 'CARRIER', 'LOCATION',
        'REPLENISH', 'MERGE', 'PRIORITY', 'PATH', 'BILLING', 'CONFIG'],
      q: emptyQ(), records: [], total: 0, loading: false,
      detail: null, detailVisible: false
    }
  },
  created () {
    v60Meta().then(m => { this.defs = (m && m.strategyDefs) || [] }).catch(() => {})
    this.load()
  },
  methods: {
    async load () {
      this.loading = true
      try { const r = await decisionPage({ ...this.q }); this.records = r.records || []; this.total = r.total || 0 } catch (e) { /* ignore */ }
      this.loading = false
    },
    reset () { this.q = emptyQ(); this.load() },
    async openDetail (row) {
      try { this.detail = await decisionDetail(row.id); this.detailVisible = true } catch (e) { /* ignore */ }
    }
  }
}
</script>

<style scoped>
.v60-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v60-head { margin-bottom: 14px; }
.v60-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v60-head p { margin: 0; font-size: 12px; color: #64748b; }
.box { border-radius: 8px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.snap { font-size: 12px; line-height: 2; }
.sub-head { margin: 8px 0 4px; font-size: 13px; color: #475569; font-weight: 600; }
pre { background: #fafbfe; border: 1px solid #edf0f6; border-radius: 6px; padding: 8px; font-size: 11px; white-space: pre-wrap; word-break: break-all; }
</style>
