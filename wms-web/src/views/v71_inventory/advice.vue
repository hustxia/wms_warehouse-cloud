<template>
  <div class="v71-page">
    <div class="v71-head">
      <div>
        <h2>V7.1 补货建议与确认闭环</h2>
        <p>安全库存缺口生成建议（同 仓库×SKU×日 只一条）· NEW → CONFIRMED / REJECTED 状态机 · 确认后只用既有 V5.3 逻辑生成 wms_replenish_task（不自动执行补货、不改库存数量）· 业务字段前后端双层只读</p>
      </div>
      <div class="no-print">
        <el-button size="small" type="primary" @click="doGenerate">生成建议(F-03)</el-button>
        <el-button size="small" @click="load">查询</el-button>
      </div>
    </div>

    <div class="kpis">
      <div class="kpi"><label>建议总数</label><b>{{ total }}</b><small>按当前筛选</small></div>
      <div class="kpi hl"><label>待确认 NEW</label><b>{{ statusCount.NEW || 0 }}</b><small>仅此状态可确认/驳回</small></div>
      <div class="kpi"><label>已确认</label><b>{{ statusCount.CONFIRMED || 0 }}</b><small>已生成补货任务</small></div>
      <div class="kpi"><label>已驳回</label><b>{{ statusCount.REJECTED || 0 }}</b><small>驳回必填原因</small></div>
    </div>

    <el-card shadow="never" class="box">
      <div class="sub-head">F-03 生成补货建议（安全库存缺口 · 同 仓库×SKU×日 只一条 · requestId 幂等）</div>
      <div class="bar no-print">
        <el-select v-model="gen.warehouseId" size="small" clearable placeholder="仓库(空=全部)" style="width: 170px">
          <el-option v-for="w in warehouses" :key="w.id" :label="w.warehouseName" :value="String(w.id)" />
        </el-select>
        <el-select v-model="gen.windowDays" size="small" style="width: 150px">
          <el-option label="近 7 天出库" :value="7" /><el-option label="近 30 天出库" :value="30" /><el-option label="近 90 天出库" :value="90" />
        </el-select>
        <el-input-number v-model="gen.safetyDays" size="small" :min="1" :max="90" label="安全天数" />
        <span class="muted">安全天数：安全库存 = 日均出库量 × 安全天数</span>
        <el-button size="small" type="primary" @click="doGenerate">按缺口生成</el-button>
      </div>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="sub-head">F-03 / F-04 建议列表与确认闭环（业务字段只读，确认只生成补货任务）</div>
      <div class="bar no-print">
        <el-input v-model="q.adviceNo" size="small" clearable placeholder="建议单号" style="width: 190px" />
        <el-select v-model="q.status" size="small" clearable placeholder="状态" style="width: 130px">
          <el-option v-for="(v, k) in ADVICE_STATUS" :key="k" :label="v.label" :value="k" />
        </el-select>
        <el-select v-model="q.source" size="small" clearable placeholder="来源" style="width: 165px">
          <el-option v-for="(v, k) in ADVICE_SOURCES" :key="k" :label="v" :value="k" />
        </el-select>
        <el-select v-model="q.warehouseId" size="small" clearable placeholder="仓库" style="width: 160px">
          <el-option v-for="w in warehouses" :key="w.id" :label="w.warehouseName" :value="String(w.id)" />
        </el-select>
        <el-date-picker v-model="q.adviceDate" size="small" type="date" value-format="yyyy-MM-dd" placeholder="建议日期" style="width: 160px" />
        <el-button size="small" type="primary" @click="load">查询</el-button>
        <el-button size="small" @click="reset">重置</el-button>
      </div>
      <el-table :data="records" size="mini" border v-loading="loading">
        <el-table-column prop="adviceNo" label="建议单号" min-width="185" />
        <el-table-column prop="adviceDate" label="建议日期" width="105" />
        <el-table-column label="仓库 / 货主 / SKU" min-width="185">
          <template slot-scope="{ row }">{{ row.warehouseId }} / {{ row.ownerId }} / {{ row.skuId }}</template>
        </el-table-column>
        <el-table-column prop="skuName" label="SKU 名称" min-width="130" show-overflow-tooltip />
        <el-table-column prop="availableQty" label="可用量(只读)" width="105" class-name="num" />
        <el-table-column prop="safetyStock" label="安全库存(只读)" width="120" class-name="num" />
        <el-table-column prop="suggestQty" label="建议补货量(只读)" width="130" class-name="num" />
        <el-table-column label="来源" width="130">
          <template slot-scope="{ row }">{{ ADVICE_SOURCES[row.source] || row.source }}</template>
        </el-table-column>
        <el-table-column label="状态" width="95">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="ADVICE_STATUS[row.status] ? ADVICE_STATUS[row.status].type : 'info'">{{ ADVICE_STATUS[row.status] ? ADVICE_STATUS[row.status].label : row.status }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="confirmBy" label="确认人" width="95" />
        <el-table-column prop="confirmAt" label="确认时间" width="150" />
        <el-table-column label="补货任务号" min-width="170">
          <template slot-scope="{ row }">{{ row.taskNo || '—' }}</template>
        </el-table-column>
        <el-table-column label="驳回原因" min-width="150" show-overflow-tooltip>
          <template slot-scope="{ row }">{{ row.rejectReason || '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="190" class-name="no-print">
          <template slot-scope="{ row }">
            <el-button v-if="row.status === 'NEW'" size="mini" type="text" @click="openConfirm(row)">确认生成任务</el-button>
            <el-button v-if="row.status === 'NEW'" size="mini" type="text" @click="openReject(row)">驳回</el-button>
            <el-button size="mini" type="text" @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager no-print"><el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize" @current-change="p => { q.pageNum = p; load() }" /></div>
    </el-card>

    <!-- 确认：业务字段全部禁用输入（后端只回显不接收改写） -->
    <el-dialog title="确认补货建议（只生成补货任务，不执行补货、不改库存数量）" :visible.sync="confirmVisible" width="620px">
      <el-form v-if="current" size="small" label-width="120px">
        <el-form-item label="建议单号"><el-input :value="current.adviceNo" disabled /></el-form-item>
        <el-form-item label="仓库 / 货主 / SKU"><el-input :value="current.warehouseId + ' / ' + current.ownerId + ' / ' + current.skuId" disabled /></el-form-item>
        <el-form-item label="可用量"><el-input :value="current.availableQty" disabled /></el-form-item>
        <el-form-item label="安全库存"><el-input :value="current.safetyStock" disabled /></el-form-item>
        <el-form-item label="建议补货量"><el-input :value="current.suggestQty" disabled /></el-form-item>
        <el-form-item label="生成口径"><el-input :value="current.caliber || ''" type="textarea" :rows="2" disabled /></el-form-item>
        <div class="muted">确认后由 V5.3 补货任务唯一的落库逻辑生成 CREATED 任务单；计划量取「建议量与源库位可移库量」的较小值，库存数量不变。</div>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="confirmVisible = false">取消</el-button>
        <el-button size="small" type="primary" @click="submitConfirm">确认并生成补货任务</el-button>
      </div>
    </el-dialog>

    <!-- 驳回：原因必填 -->
    <el-dialog title="驳回补货建议（原因必填）" :visible.sync="rejectVisible" width="560px">
      <el-form v-if="current" size="small" label-width="120px">
        <el-form-item label="建议单号"><el-input :value="current.adviceNo" disabled /></el-form-item>
        <el-form-item label="建议补货量"><el-input :value="current.suggestQty" disabled /></el-form-item>
        <el-form-item label="驳回原因"><el-input v-model="rejectReason" type="textarea" :rows="3" placeholder="请填写驳回原因（必填）" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="rejectVisible = false">取消</el-button>
        <el-button size="small" type="danger" @click="submitReject">确认驳回</el-button>
      </div>
    </el-dialog>

    <el-dialog title="补货建议详情（只读）" :visible.sync="detailVisible" width="700px">
      <div v-if="detail" class="snap">
        <div><b>建议单号：</b>{{ detail.adviceNo }}　<b>状态：</b>{{ ADVICE_STATUS[detail.status] ? ADVICE_STATUS[detail.status].label : detail.status }}　<b>来源：</b>{{ ADVICE_SOURCES[detail.source] || detail.source }}</div>
        <div><b>维度：</b>{{ detail.warehouseId }} / {{ detail.ownerId }} / {{ detail.skuId }}　<b>建议日期：</b>{{ detail.adviceDate }}</div>
        <div><b>可用量：</b>{{ detail.availableQty }}　<b>安全库存：</b>{{ detail.safetyStock }}　<b>建议量：</b>{{ detail.suggestQty }}</div>
        <div><b>确认/驳回人：</b>{{ detail.confirmBy || '—' }}　<b>时间：</b>{{ detail.confirmAt || '—' }}　<b>驳回原因：</b>{{ detail.rejectReason || '—' }}</div>
        <div><b>补货任务：</b>{{ detail.taskNo || '未生成' }}（task_id {{ detail.taskId || '—' }}）</div>
        <div class="muted">生成口径：{{ detail.caliber || '—' }}</div>
        <div class="muted">备注：{{ detail.remark || '—' }}</div>
      </div>
      <div slot="footer"><el-button size="small" @click="detailVisible = false">关闭</el-button></div>
    </el-dialog>
  </div>
</template>

<script>
import request from '@/utils/request'
import { newRequestId } from '@/api/wms_biz'

/** V7.1 补货建议（F-03 生成 / F-04 确认与驳回闭环）。可用量/安全库存/建议量前后端双层只读。 */
const BASE = '/api/demo'
const unwrap = (p) => Promise.resolve(p).then((r) => (r && r.data) || r)
const post = (url, data = {}) => unwrap(request({ url: BASE + url, method: 'post', data }))
const get = (url, params) => unwrap(request({ url: BASE + url, method: 'get', params }))

const ADVICE_STATUS = {
  NEW: { label: '待确认', type: 'warning' },
  CONFIRMED: { label: '已确认', type: 'success' },
  REJECTED: { label: '已驳回', type: 'info' }
}
const ADVICE_SOURCES = { SCORE: '健康度评分驱动', SHORTAGE: '安全库存缺口' }

const emptyQ = () => ({ pageNum: 1, pageSize: 10, adviceNo: '', status: '', source: '', warehouseId: '', adviceDate: '' })

export default {
  name: 'V71ReplenishAdvice',
  data () {
    return {
      ADVICE_STATUS, ADVICE_SOURCES,
      q: emptyQ(), records: [], total: 0, statusCount: {}, loading: false,
      warehouses: [], gen: { warehouseId: '', safetyDays: 7, windowDays: 30 },
      current: null, confirmVisible: false, rejectVisible: false, rejectReason: '',
      detail: null, detailVisible: false
    }
  },
  created () {
    this.loadMeta()
    this.load()
  },
  methods: {
    async loadMeta () {
      try {
        const m = await get('/wms_inventory/v71/meta')
        this.warehouses = m.warehouses || []
      } catch (e) { /* ignore */ }
    },
    async load () {
      this.loading = true
      try {
        const r = await post('/wms_inventory/v71/advice/page', { ...this.q })
        this.records = (r && r.records) || []
        this.total = (r && r.total) || 0
      } catch (e) { /* ignore */ }
      this.loading = false
      this.loadStatusCount()
    },
    async loadStatusCount () {
      const counts = {}
      for (const k of Object.keys(ADVICE_STATUS)) {
        try {
          const r = await post('/wms_inventory/v71/advice/page', { pageNum: 1, pageSize: 1, status: k })
          counts[k] = (r && r.total) || 0
        } catch (e) { counts[k] = 0 }
      }
      this.statusCount = counts
    },
    reset () { this.q = emptyQ(); this.load() },
    async doGenerate () {
      try {
        const r = await post('/wms_inventory/v71/advice/generate', {
          requestId: newRequestId('v71-advice-generate'),
          warehouseId: this.gen.warehouseId, safetyDays: this.gen.safetyDays, windowDays: this.gen.windowDays
        })
        this.$message.success((r.replayed ? '幂等重放：' : '') + '生成建议 ' + r.generatedCount + ' 条，跳过（无缺口或已存在）' + r.skippedCount + ' 条')
        this.load()
      } catch (e) { /* ignore */ }
    },
    openConfirm (row) { this.current = row; this.confirmVisible = true },
    openReject (row) { this.current = row; this.rejectReason = ''; this.rejectVisible = true },
    async submitConfirm () {
      try {
        const r = await post('/wms_inventory/v71/advice/confirm', {
          requestId: newRequestId('v71-advice-confirm'),
          adviceId: this.current.id
        })
        this.$message.success((r.replayed ? '幂等重放：' : '') + '已确认，补货任务 ' + r.taskNo + '（计划量 ' + r.planQty + (r.qtyLimited ? '，已按源库位可移库量收敛' : '') + '）')
        this.confirmVisible = false
        this.load()
      } catch (e) { /* ignore */ }
    },
    async submitReject () {
      if (!this.rejectReason) return this.$message.warning('驳回必须填写原因')
      try {
        const r = await post('/wms_inventory/v71/advice/reject', {
          requestId: newRequestId('v71-advice-reject'),
          adviceId: this.current.id, rejectReason: this.rejectReason
        })
        this.$message.success((r.replayed ? '幂等重放：' : '') + '已驳回：' + r.adviceNo)
        this.rejectVisible = false
        this.load()
      } catch (e) { /* ignore */ }
    },
    openDetail (row) { this.detail = row; this.detailVisible = true }
  }
}
</script>

<style scoped>
.v71-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v71-head { margin-bottom: 14px; display: flex; justify-content: space-between; align-items: flex-start; }
.v71-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v71-head p { margin: 0; font-size: 12px; color: #64748b; }
.kpis { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; margin-bottom: 14px; }
.kpi { background: #fff; border: 1px solid #edf0f6; border-radius: 8px; padding: 12px 14px; }
.kpi label { font-size: 12px; color: #94a3b8; }
.kpi b { display: block; font-size: 22px; margin-top: 6px; color: #1e293b; font-variant-numeric: tabular-nums; }
.kpi.hl b { color: #e1251b; }
.kpi small { color: #94a3b8; font-size: 11px; margin-left: 4px; font-weight: 400; }
.box { border-radius: 8px; margin-bottom: 12px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; line-height: 1.8; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.snap { font-size: 12px; line-height: 2; }
.num { font-variant-numeric: tabular-nums; }
</style>
