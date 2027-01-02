<template>
  <div class="v71-page">
    <div class="v71-head">
      <div>
        <h2>V7.1 出库承诺时效与超时预警</h2>
        <p>F-01 时效口径规则（默认 / 按承运商 / 按客户，同一单命中多条取最小时效）+ 承诺时效建单 · F-02 判定扫描（剩余分钟 ≤ 预警阈值判临近超时，剩余分钟 ≤ 0 判已超时并只追加超时日志）· promiseTime / baseTime / policyCode / status 均由后端计算，前端只读展示</p>
      </div>
      <div>
        <el-button size="small" type="primary" :loading="scanning" @click="doScan">立即扫描</el-button>
        <el-button size="small" @click="refreshAll">刷新</el-button>
      </div>
    </div>

    <div class="kpis">
      <div class="kpi hl"><label>本次扫描行数</label><b>{{ scan.scanned || 0 }}</b><small>{{ scan.at || '尚未执行扫描' }}</small></div>
      <div class="kpi"><label>判定临近超时</label><b>{{ scan.atRisk || 0 }}</b><small>剩余分钟 ≤ 预警阈值</small></div>
      <div class="kpi"><label>判定已超时</label><b>{{ scan.breached || 0 }}</b><small>剩余分钟 ≤ 0</small></div>
      <div class="kpi"><label>新增超时日志</label><b>{{ scan.logsAdded || 0 }}</b><small>只追加，重复扫描不重复落库</small></div>
    </div>

    <el-card shadow="never" class="box">
      <div class="sub-head">承诺时效列表（F-01）</div>
      <div class="bar">
        <el-input v-model="q.orderNo" size="small" clearable placeholder="出库单号" style="width: 170px" />
        <el-select v-model="q.promiseType" size="small" clearable placeholder="承诺节点" style="width: 150px">
          <el-option v-for="o in promiseTypeOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select v-model="q.status" size="small" clearable placeholder="时效状态" style="width: 130px">
          <el-option v-for="o in slaStatusOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select v-model="q.warehouseId" size="small" clearable filterable placeholder="仓库" style="width: 170px">
          <el-option v-for="w in warehouses" :key="w.id" :label="w.label" :value="w.id" />
        </el-select>
        <el-button size="small" type="primary" @click="load">查询</el-button>
        <el-button size="small" @click="reset">重置</el-button>
        <el-button size="small" @click="openCreate">新建承诺</el-button>
      </div>
      <el-table :data="records" size="mini" border v-loading="loading">
        <el-table-column prop="slaNo" label="承诺单号" min-width="180" />
        <el-table-column prop="orderNo" label="出库单号" min-width="160" />
        <el-table-column label="承诺节点" width="130">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(PROMISE_TYPES, row.promiseType)">{{ row.promiseTypeLabel || labelOf(PROMISE_TYPES, row.promiseType) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="承运商" width="110">
          <template slot-scope="{ row }">{{ row.carrier || '—' }}</template>
        </el-table-column>
        <el-table-column prop="baseTime" label="时间基准" min-width="155">
          <template slot-scope="{ row }">{{ row.baseTime || '—' }}</template>
        </el-table-column>
        <el-table-column prop="promiseTime" label="承诺时间" min-width="155">
          <template slot-scope="{ row }">{{ row.promiseTime || '—' }}</template>
        </el-table-column>
        <el-table-column label="承诺(分钟)" width="105" class-name="num">
          <template slot-scope="{ row }">{{ numText(row.promiseMinutes) }}</template>
        </el-table-column>
        <el-table-column label="预警(分钟)" width="105" class-name="num">
          <template slot-scope="{ row }">{{ numText(row.atRiskMinutes) }}</template>
        </el-table-column>
        <el-table-column label="剩余(分钟)" width="105" class-name="num">
          <template slot-scope="{ row }">
            <span :class="{ danger: isOver(row.remainMinutes) }">{{ numText(row.remainMinutes) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="命中口径" min-width="150">
          <template slot-scope="{ row }">{{ row.policyCode || '—' }}</template>
        </el-table-column>
        <el-table-column label="时效状态" width="110">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(SLA_STATUSES, row.status)">{{ row.statusLabel || labelOf(SLA_STATUSES, row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="超时时间" min-width="155">
          <template slot-scope="{ row }">{{ row.breachedAt || '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="80">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager">
        <el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize"
          @current-change="p => { q.pageNum = p; load() }" />
      </div>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="sub-head">时效口径规则（F-01：只 INSERT/UPDATE 规则行，零 DDL）</div>
      <div class="bar">
        <el-select v-model="pq.scopeType" size="small" clearable placeholder="作用范围" style="width: 150px">
          <el-option v-for="o in scopeTypeOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select v-model="pq.promiseType" size="small" clearable placeholder="承诺节点" style="width: 150px">
          <el-option v-for="o in promiseTypeOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-input v-model="pq.carrier" size="small" clearable placeholder="承运商" style="width: 150px" />
        <el-select v-model="pq.customerId" size="small" clearable filterable placeholder="客户" style="width: 170px">
          <el-option v-for="c in customers" :key="c.id" :label="c.label" :value="c.id" />
        </el-select>
        <el-select v-model="pq.enabled" size="small" clearable placeholder="生效状态" style="width: 120px">
          <el-option v-for="o in ENABLED_OPTIONS" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-button size="small" type="primary" @click="loadPolicy">查询</el-button>
        <el-button size="small" @click="resetPolicy">重置</el-button>
        <el-button size="small" @click="openPolicy()">新增规则</el-button>
      </div>
      <el-table :data="policies" size="mini" border v-loading="policyLoading">
        <el-table-column prop="policyCode" label="规则编号" min-width="180" />
        <el-table-column label="作用范围" width="120">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(SCOPE_TYPES, row.scopeType)">{{ row.scopeTypeLabel || labelOf(SCOPE_TYPES, row.scopeType) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="作用对象" min-width="160">
          <template slot-scope="{ row }">{{ scopeTarget(row) }}</template>
        </el-table-column>
        <el-table-column label="承诺节点" width="130">
          <template slot-scope="{ row }">{{ row.promiseTypeLabel || labelOf(PROMISE_TYPES, row.promiseType) }}</template>
        </el-table-column>
        <el-table-column label="承诺(分钟)" width="105" class-name="num">
          <template slot-scope="{ row }">{{ numText(row.promiseMinutes) }}</template>
        </el-table-column>
        <el-table-column label="预警(分钟)" width="105" class-name="num">
          <template slot-scope="{ row }">{{ numText(row.atRiskMinutes) }}</template>
        </el-table-column>
        <el-table-column prop="priority" label="优先级" width="85" class-name="num" />
        <el-table-column label="生效状态" width="100">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="isEnabled(row.enabled) ? 'success' : 'info'">{{ isEnabled(row.enabled) ? '生效' : '失效' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="remark" label="规则说明" min-width="180" show-overflow-tooltip>
          <template slot-scope="{ row }">{{ row.remark || '—' }}</template>
        </el-table-column>
        <el-table-column label="更新" min-width="180">
          <template slot-scope="{ row }">{{ (row.updateBy || row.createBy || '—') + ' / ' + (row.updateTime || row.createTime || '—') }}</template>
        </el-table-column>
        <el-table-column label="操作" width="80">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" @click="openPolicy(row)">编辑</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager">
        <el-pagination small layout="total,prev,pager,next" :total="policyTotal" :current-page="pq.pageNum" :page-size="pq.pageSize"
          @current-change="p => { pq.pageNum = p; loadPolicy() }" />
      </div>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="sub-head">超时明细（只追加台账：无改删端点）</div>
      <div class="bar">
        <el-input v-model="bq.orderNo" size="small" clearable placeholder="出库单号" style="width: 170px" />
        <el-select v-model="bq.promiseType" size="small" clearable placeholder="承诺节点" style="width: 150px">
          <el-option v-for="o in promiseTypeOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select v-model="bq.warehouseId" size="small" clearable filterable placeholder="仓库" style="width: 170px">
          <el-option v-for="w in warehouses" :key="w.id" :label="w.label" :value="w.id" />
        </el-select>
        <el-button size="small" type="primary" @click="loadBreach">查询</el-button>
        <el-button size="small" @click="resetBreach">重置</el-button>
      </div>
      <el-table :data="breaches" size="mini" border v-loading="breachLoading">
        <el-table-column prop="logNo" label="超时日志号" min-width="180" />
        <el-table-column prop="slaNo" label="承诺单号" min-width="180" />
        <el-table-column prop="orderNo" label="出库单号" min-width="160" />
        <el-table-column label="承诺节点" width="130">
          <template slot-scope="{ row }">{{ row.promiseTypeLabel || labelOf(PROMISE_TYPES, row.promiseType) }}</template>
        </el-table-column>
        <el-table-column prop="promiseTime" label="承诺时间" min-width="155">
          <template slot-scope="{ row }">{{ row.promiseTime || '—' }}</template>
        </el-table-column>
        <el-table-column prop="breachedAt" label="超时判定时间" min-width="155">
          <template slot-scope="{ row }">{{ row.breachedAt || '—' }}</template>
        </el-table-column>
        <el-table-column prop="delayMinutes" label="超时(分钟)" width="105" class-name="num" />
        <el-table-column label="命中口径" min-width="150">
          <template slot-scope="{ row }">{{ row.policyCode || '—' }}</template>
        </el-table-column>
        <el-table-column prop="operator" label="判定人" width="100" />
        <el-table-column prop="remark" label="说明" min-width="220" show-overflow-tooltip />
      </el-table>
      <div class="pager">
        <el-pagination small layout="total,prev,pager,next" :total="breachTotal" :current-page="bq.pageNum" :page-size="bq.pageSize"
          @current-change="p => { bq.pageNum = p; loadBreach() }" />
      </div>
    </el-card>

    <el-dialog :title="policyForm.id ? '编辑时效口径规则' : '新增时效口径规则（零 DDL）'" :visible.sync="policyVisible" width="600px">
      <el-form size="small" label-width="120px">
        <el-form-item label="规则编号">
          <!-- 只读字段：规则编号由后端生成，前端不可编辑 -->
          <el-input :value="policyForm.policyCode" disabled placeholder="保存后由后端生成" />
        </el-form-item>
        <el-form-item label="作用范围">
          <el-radio-group v-model="policyForm.scopeType" @change="onScopeChange">
            <el-radio label="DEFAULT">默认口径</el-radio>
            <el-radio label="CARRIER">按承运商</el-radio>
            <el-radio label="CUSTOMER">按客户</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="policyForm.scopeType === 'CARRIER'" label="承运商">
          <el-input v-model="policyForm.carrier" placeholder="必填：承运商名称（与出库单 carrier 一致）" />
        </el-form-item>
        <el-form-item v-if="policyForm.scopeType === 'CUSTOMER'" label="客户">
          <el-select v-model="policyForm.customerId" filterable clearable placeholder="必填：选择客户" style="width: 100%">
            <el-option v-for="c in customers" :key="c.id" :label="c.label" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="承诺节点">
          <el-select v-model="policyForm.promiseType" style="width: 100%">
            <el-option v-for="o in promiseTypeOptions" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="承诺(分钟)">
          <el-input v-model="policyForm.promiseMinutes" placeholder="必填：大于 0，例如 120" />
        </el-form-item>
        <el-form-item label="预警阈值(分钟)">
          <el-input v-model="policyForm.atRiskMinutes" placeholder="默认 30，须 ≥ 0 且 ≤ 承诺分钟" />
        </el-form-item>
        <el-form-item label="优先级">
          <el-input v-model="policyForm.priority" placeholder="默认 100，数值越小越优先" />
        </el-form-item>
        <el-form-item label="生效状态">
          <el-switch v-model="policyForm.enabled" :active-value="1" :inactive-value="0" active-text="生效" inactive-text="失效" />
        </el-form-item>
        <el-form-item label="规则说明">
          <el-input v-model="policyForm.remark" type="textarea" :rows="2" placeholder="规则说明（可选）" />
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="policyVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="policySaving" @click="submitPolicy">保存</el-button>
      </div>
    </el-dialog>

    <el-dialog title="新建承诺时效" :visible.sync="createVisible" width="580px">
      <el-form size="small" label-width="120px">
        <el-form-item label="出库单号">
          <el-input v-model="createForm.orderNo" placeholder="必填：出库单号（已发运/已取消的订单不可建承诺）" />
        </el-form-item>
        <el-form-item label="承诺节点">
          <el-select v-model="createForm.promiseType" style="width: 100%">
            <el-option v-for="o in promiseTypeOptions" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
        </el-form-item>
        <!-- 只读字段：时间基准 / 承诺时间 / 命中口径 / 状态 全部由后端按口径规则计算，前端只展示 -->
        <el-form-item label="时间基准">
          <el-input value="由后端按当前时间取基准（只读，前端不传）" disabled />
        </el-form-item>
        <el-form-item label="承诺时间">
          <el-input value="时间基准 + MIN(命中规则 promise_minutes)（只读，后端计算）" disabled />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="createForm.remark" type="textarea" :rows="2" placeholder="备注（可选）" />
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="createVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="creating" @click="submitCreate">创建承诺</el-button>
      </div>
    </el-dialog>

    <el-drawer title="承诺时效详情（业务字段只读）" :visible.sync="detailVisible" size="640px">
      <div class="detail-body" v-loading="detailLoading">
        <el-form v-if="detail" size="small" label-width="120px">
          <el-form-item label="承诺单号"><el-input :value="detail.slaNo" disabled /></el-form-item>
          <el-form-item label="出库单号"><el-input :value="detail.orderNo" disabled /></el-form-item>
          <el-form-item label="承诺节点"><el-input :value="detail.promiseTypeLabel || labelOf(PROMISE_TYPES, detail.promiseType)" disabled /></el-form-item>
          <el-form-item label="时效状态">
            <el-tag size="mini" :type="typeOf(SLA_STATUSES, detail.status)">{{ detail.statusLabel || labelOf(SLA_STATUSES, detail.status) }}</el-tag>
          </el-form-item>
          <el-form-item label="时间基准"><el-input :value="detail.baseTime || '—'" disabled /></el-form-item>
          <el-form-item label="承诺时间"><el-input :value="detail.promiseTime || '—'" disabled /></el-form-item>
          <el-form-item label="承诺/预警(分钟)"><el-input :value="numText(detail.promiseMinutes) + ' / ' + numText(detail.atRiskMinutes)" disabled /></el-form-item>
          <el-form-item label="剩余/超时(分钟)"><el-input :value="numText(detail.remainMinutes) + ' / ' + numText(detail.overdueMinutes)" disabled /></el-form-item>
          <el-form-item label="命中口径"><el-input :value="detail.policyCode || '—'" disabled /></el-form-item>
          <el-form-item label="口径计算式"><el-input :value="detail.calculatedBy || '—'" disabled /></el-form-item>
          <el-form-item label="承运商 / 客户"><el-input :value="(detail.carrier || '—') + ' / ' + (detail.customerId || '—')" disabled /></el-form-item>
          <el-form-item label="超时判定时间"><el-input :value="detail.breachedAt || '—'" disabled /></el-form-item>
          <el-form-item label="扫描时间"><el-input :value="detail.scannedAt || '—'" disabled /></el-form-item>
          <el-form-item label="备注"><el-input :value="detail.remark || '—'" disabled /></el-form-item>
        </el-form>

        <template v-if="detail">
          <div class="sub-head">关联出库单（只读）</div>
          <el-table :data="detail.order ? [detail.order] : []" size="mini" border>
            <el-table-column prop="orderNo" label="出库单号" min-width="170" />
            <el-table-column prop="status" label="订单状态" width="130" />
            <el-table-column prop="carrier" label="承运商" width="120" />
            <el-table-column prop="warehouseId" label="仓库" width="90" />
            <el-table-column prop="ownerId" label="货主" width="90" />
          </el-table>

          <div class="sub-head">命中口径规则（只读）</div>
          <el-table :data="detail.policy ? [detail.policy] : []" size="mini" border>
            <el-table-column prop="policyCode" label="规则编号" min-width="175" />
            <el-table-column label="作用范围" width="120">
              <template slot-scope="{ row }">{{ labelOf(SCOPE_TYPES, row.scopeType) }}</template>
            </el-table-column>
            <el-table-column prop="promiseMinutes" label="承诺(分钟)" width="105" class-name="num" />
            <el-table-column prop="atRiskMinutes" label="预警(分钟)" width="105" class-name="num" />
            <el-table-column prop="priority" label="优先级" width="85" class-name="num" />
          </el-table>

          <div class="sub-head">超时日志（{{ (detail.breachLogs || []).length }} 条，只追加）</div>
          <el-table :data="detail.breachLogs || []" size="mini" border>
            <el-table-column prop="logNo" label="日志号" min-width="175" />
            <el-table-column prop="promiseTime" label="承诺时间" min-width="150" />
            <el-table-column prop="breachedAt" label="判定时间" min-width="150" />
            <el-table-column prop="delayMinutes" label="超时(分钟)" width="105" class-name="num" />
            <el-table-column prop="operator" label="判定人" width="90" />
          </el-table>
          <div class="muted" style="margin-top: 10px">
            口径：{{ caliberNote || 'promise_time = 时间基准 + MIN(命中规则 promise_minutes)；剩余分钟 ≤ 0 判已超时，剩余分钟 ≤ 预警阈值判临近超时。' }}
          </div>
        </template>
      </div>
    </el-drawer>
  </div>
</template>

<script>
import {
  SCOPE_TYPES, PROMISE_TYPES, SLA_STATUSES, ENABLED_OPTIONS,
  labelOf, typeOf, optionOf,
  v71OutboundMeta, policyPage, policySave, slaPage, slaDetail, slaCreate,
  slaScan, breachPage, refOptions
} from './api'

const emptyQ = () => ({ orderNo: '', promiseType: '', status: '', warehouseId: '', pageNum: 1, pageSize: 10 })
const emptyPq = () => ({ scopeType: '', promiseType: '', carrier: '', customerId: '', enabled: '', pageNum: 1, pageSize: 10 })
const emptyBq = () => ({ orderNo: '', promiseType: '', warehouseId: '', pageNum: 1, pageSize: 10 })

export default {
  name: 'V71OutboundSla',
  data() {
    return {
      SCOPE_TYPES,
      PROMISE_TYPES,
      SLA_STATUSES,
      ENABLED_OPTIONS,
      // 承诺时效列表
      q: emptyQ(),
      records: [],
      total: 0,
      loading: false,
      // 承诺时效详情抽屉
      detailVisible: false,
      detailLoading: false,
      detail: null,
      caliberNote: '',
      // 新建承诺
      createVisible: false,
      creating: false,
      createForm: { orderNo: '', promiseType: 'PICK_DONE', remark: '' },
      // 判定扫描
      scanning: false,
      scan: {},
      // 时效口径规则
      pq: emptyPq(),
      policies: [],
      policyTotal: 0,
      policyLoading: false,
      policyVisible: false,
      policySaving: false,
      policyForm: { id: '', policyCode: '', scopeType: 'DEFAULT', carrier: '', customerId: '', promiseType: 'PICK_DONE', promiseMinutes: '', atRiskMinutes: '', priority: '', enabled: 1, remark: '' },
      // 超时明细
      bq: emptyBq(),
      breaches: [],
      breachTotal: 0,
      breachLoading: false,
      // 只读参考数据
      warehouses: [],
      customers: []
    }
  },
  computed: {
    scopeTypeOptions() { return optionOf(SCOPE_TYPES) },
    promiseTypeOptions() { return optionOf(PROMISE_TYPES) },
    slaStatusOptions() { return optionOf(SLA_STATUSES) }
  },
  created() {
    this.init()
  },
  methods: {
    labelOf,
    typeOf,
    numText(v) {
      return v === null || v === undefined || v === '' ? '—' : String(v)
    },
    rawNum(v) {
      return v === null || v === undefined ? '' : String(v)
    },
    isOver(v) {
      return v !== null && v !== undefined && v !== '' && Number(v) <= 0
    },
    isEnabled(v) {
      return v === 1 || v === '1' || v === true
    },
    scopeTarget(row) {
      if (row.scopeType === 'CARRIER') return row.carrier || '—'
      if (row.scopeType === 'CUSTOMER') {
        const c = this.customers.find((x) => String(x.id) === String(row.customerId))
        return c ? c.label : '客户#' + (row.customerId || '—')
      }
      return '默认口径（兜底）'
    },
    async init() {
      await this.loadRefOptions()
      await this.loadMeta()
      await this.load()
      await this.loadPolicy()
      await this.loadBreach()
    },
    async loadRefOptions() {
      try {
        const data = await refOptions()
        this.warehouses = data.warehouses || []
        this.customers = data.customers || []
      } catch (err) {
        this.warehouses = []
        this.customers = []
      }
    },
    async loadMeta() {
      try {
        const data = await v71OutboundMeta()
        this.caliberNote = data.caliberNote || ''
      } catch (err) {
        this.caliberNote = ''
      }
    },
    refreshAll() {
      this.load()
      this.loadPolicy()
      this.loadBreach()
    },
    // ---------------- 承诺时效列表 ----------------
    async load() {
      this.loading = true
      try {
        const data = await slaPage(this.q)
        this.records = data.records || []
        this.total = data.total || 0
      } catch (err) {
        this.$message.error(err.message || '承诺时效查询失败')
      } finally {
        this.loading = false
      }
    },
    reset() {
      this.q = emptyQ()
      this.load()
    },
    openCreate() {
      this.createForm = { orderNo: '', promiseType: 'PICK_DONE', remark: '' }
      this.createVisible = true
    },
    async submitCreate() {
      if (!this.createForm.orderNo) {
        this.$message.warning('请填写出库单号')
        return
      }
      this.creating = true
      try {
        const out = await slaCreate({
          orderNo: this.createForm.orderNo.trim(),
          promiseType: this.createForm.promiseType,
          remark: this.createForm.remark
        })
        this.$message.success(out.replayed
          ? '重复请求已回放（未重复建单）：' + out.slaNo
          : (out.reused ? '该订单该承诺节点已存在，已回放：' : '承诺时效已创建：') + out.slaNo + '，承诺时间 ' + out.promiseTime)
        this.createVisible = false
        await this.load()
        await this.loadBreach()
      } catch (err) {
        this.$message.error(err.message || '创建承诺时效失败')
      } finally {
        this.creating = false
      }
    },
    async openDetail(row) {
      this.detail = null
      this.detailVisible = true
      this.detailLoading = true
      try {
        this.detail = await slaDetail(row.id)
      } catch (err) {
        this.$message.error(err.message || '承诺时效详情加载失败')
      } finally {
        this.detailLoading = false
      }
    },
    // ---------------- 判定扫描 + 超时明细 ----------------
    async doScan() {
      this.scanning = true
      try {
        const out = await slaScan({ limit: 500 })
        this.scan = {
          scanned: out.scanned || 0,
          atRisk: out.atRisk || 0,
          breached: out.breached || 0,
          logsAdded: out.logsAdded || 0,
          at: '扫描时间 ' + new Date().toLocaleTimeString('zh-CN')
        }
        this.$message.success('扫描完成：共 ' + (out.scanned || 0) + ' 行，判定临近超时 '
          + (out.atRisk || 0) + ' 行，判定已超时 ' + (out.breached || 0) + ' 行，新增超时日志 ' + (out.logsAdded || 0) + ' 条')
        await this.load()
        await this.loadBreach()
      } catch (err) {
        this.$message.error(err.message || '时效判定扫描失败')
      } finally {
        this.scanning = false
      }
    },
    async loadBreach() {
      this.breachLoading = true
      try {
        const data = await breachPage(this.bq)
        this.breaches = data.records || []
        this.breachTotal = data.total || 0
      } catch (err) {
        this.$message.error(err.message || '超时明细查询失败')
      } finally {
        this.breachLoading = false
      }
    },
    resetBreach() {
      this.bq = emptyBq()
      this.loadBreach()
    },
    // ---------------- 时效口径规则 ----------------
    async loadPolicy() {
      this.policyLoading = true
      try {
        const data = await policyPage(this.pq)
        this.policies = data.records || []
        this.policyTotal = data.total || 0
      } catch (err) {
        this.$message.error(err.message || '时效口径规则查询失败')
      } finally {
        this.policyLoading = false
      }
    },
    resetPolicy() {
      this.pq = emptyPq()
      this.loadPolicy()
    },
    openPolicy(row) {
      if (row) {
        this.policyForm = {
          id: row.id,
          policyCode: row.policyCode || '',
          scopeType: row.scopeType,
          carrier: row.carrier || '',
          customerId: row.customerId || '',
          promiseType: row.promiseType,
          promiseMinutes: this.rawNum(row.promiseMinutes),
          atRiskMinutes: this.rawNum(row.atRiskMinutes),
          priority: this.rawNum(row.priority),
          enabled: this.isEnabled(row.enabled) ? 1 : 0,
          remark: row.remark || ''
        }
      } else {
        this.policyForm = { id: '', policyCode: '', scopeType: 'DEFAULT', carrier: '', customerId: '', promiseType: 'PICK_DONE', promiseMinutes: '', atRiskMinutes: '', priority: '', enabled: 1, remark: '' }
      }
      this.policyVisible = true
    },
    onScopeChange() {
      // 范围切换时清掉不适用的对象，避免把上一档的承运商/客户带进请求
      if (this.policyForm.scopeType !== 'CARRIER') this.policyForm.carrier = ''
      if (this.policyForm.scopeType !== 'CUSTOMER') this.policyForm.customerId = ''
    },
    async submitPolicy() {
      const f = this.policyForm
      if (!f.promiseMinutes) {
        this.$message.warning('请填写承诺分钟数（大于 0）')
        return
      }
      if (f.scopeType === 'CARRIER' && !f.carrier) {
        this.$message.warning('作用范围为按承运商时必须填写承运商')
        return
      }
      if (f.scopeType === 'CUSTOMER' && !f.customerId) {
        this.$message.warning('作用范围为按客户时必须选择客户')
        return
      }
      this.policySaving = true
      try {
        const out = await policySave({
          id: f.id || undefined,
          scopeType: f.scopeType,
          promiseType: f.promiseType,
          carrier: f.carrier,
          customerId: f.customerId,
          promiseMinutes: f.promiseMinutes,
          atRiskMinutes: f.atRiskMinutes,
          priority: f.priority,
          enabled: f.enabled,
          remark: f.remark
        })
        this.$message.success((out.created ? '时效口径已新增：' : '时效口径已更新：') + (out.policyCode || ''))
        this.policyVisible = false
        await this.loadPolicy()
        await this.loadMeta()
      } catch (err) {
        // 同范围同承诺节点已存在等业务拒绝，直接展示后端中文原因
        this.$message.error(err.message || '时效口径保存失败')
      } finally {
        this.policySaving = false
      }
    }
  }
}
</script>

<style scoped>
.v71-page { padding: 12px; }
.v71-head { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 12px; }
.v71-head h2 { margin: 0 0 4px; font-size: 18px; }
.v71-head p { margin: 0; color: #909399; font-size: 12px; }
.kpis { display: grid; grid-template-columns: repeat(4, 1fr); gap: 10px; margin-bottom: 12px; }
.kpi { background: #fff; border: 1px solid #ebeef5; border-radius: 4px; padding: 10px 12px; }
.kpi.hl { border-color: #409eff; }
.kpi label { display: block; color: #909399; font-size: 12px; }
.kpi b { font-size: 20px; }
.kpi small { color: #c0c4cc; }
.box { margin-bottom: 12px; }
.bar { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 10px; align-items: center; }
.sub-head { font-weight: 600; margin-bottom: 10px; font-size: 13px; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.muted { color: #909399; font-size: 12px; line-height: 20px; }
.danger { color: #f56c6c; font-weight: 600; }
.detail-body { padding: 0 16px 20px; }
</style>
