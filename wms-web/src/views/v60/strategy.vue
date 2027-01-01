<template>
  <div class="v60-page">
    <div class="v60-head">
      <div>
        <h2>V6.0 规则引擎与策略可配置</h2>
        <p>策略表列转行 · FIFO/FEFO 切换零 DDL · 决策只追加留痕 · 12 条排期策略统一入口</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab" @tab-click="onTab">
        <!-- 策略规则 -->
        <el-tab-pane label="策略规则（列转行）" name="rule">
          <div class="bar">
            <el-select v-model="q.strategyCode" size="small" clearable placeholder="策略编码" style="width: 190px">
              <el-option v-for="d in defs" :key="d.strategyCode" :label="d.strategyName" :value="d.strategyCode" />
            </el-select>
            <el-select v-model="q.enabled" size="small" clearable placeholder="启用状态" style="width: 120px">
              <el-option label="启用" value="1" /><el-option label="停用" value="0" />
            </el-select>
            <el-input v-model="q.ruleCode" size="small" clearable placeholder="规则编码" style="width: 170px" />
            <el-button size="small" type="primary" @click="loadRules">查询</el-button>
            <el-button size="small" @click="resetRules">重置</el-button>
            <el-button size="small" type="success" @click="openRule">新增规则行</el-button>
            <span class="muted">新增或切换策略只 INSERT/UPDATE 规则行，零 DDL</span>
          </div>
          <el-table :data="rules" size="mini" border v-loading="loading">
            <el-table-column prop="strategyCode" label="策略编码" min-width="165" />
            <el-table-column prop="strategyName" label="策略名称" min-width="170" />
            <el-table-column prop="ruleCode" label="规则编码" min-width="150" />
            <el-table-column prop="ruleName" label="规则名称" min-width="170" />
            <el-table-column label="范围" width="140">
              <template slot-scope="{ row }">仓库 {{ row.scopeWarehouseId || '全部' }} / 货主 {{ row.scopeOwnerId || '全部' }}</template>
            </el-table-column>
            <el-table-column prop="priority" label="优先级" width="75" />
            <el-table-column prop="actionCode" label="动作编码" width="150" />
            <el-table-column label="启用" width="80">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="row.enabled === 1 ? 'success' : 'info'">{{ row.enabled === 1 ? '启用' : '停用' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="210">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="openSwitch(row)">切换生效</el-button>
                <el-button size="mini" type="text" @click="toggleRule(row)">{{ row.enabled === 1 ? '停用' : '启用' }}</el-button>
                <el-button size="mini" type="text" @click="openRule(row)">编辑</el-button>
                <el-button size="mini" type="text" @click="showEffective(row)">当前生效</el-button>
              </template>
            </el-table-column>
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="ruleTotal" :current-page="q.pageNum" :page-size="q.pageSize" @current-change="p => { q.pageNum = p; loadRules() }" /></div>
        </el-tab-pane>

        <!-- FIFO / FEFO 切换与策略分配 -->
        <el-tab-pane label="FIFO / FEFO 切换与分配" name="alloc">
          <el-card shadow="never" class="inner">
            <div class="sub-head">1. 切换分配策略（同一策略表，零 DDL）</div>
            <div class="bar">
              <el-select v-model="sw.strategyCode" size="small" style="width: 190px">
                <el-option label="库存分配 (ALLOC_FIFO_FEFO)" value="ALLOC_FIFO_FEFO" />
                <el-option label="拣货策略 (PICK_STRATEGY)" value="PICK_STRATEGY" />
              </el-select>
              <el-select v-model="sw.actionCode" size="small" style="width: 210px">
                <el-option v-for="o in allocOpts" :key="o.value" :label="o.label" :value="o.value" />
              </el-select>
              <el-button size="small" type="primary" @click="doSwitch">切换生效动作</el-button>
              <span class="muted">默认 FEFO 与 V1.0~V5.4 既有语义一致；切换后 e2e 双策略都跑</span>
            </div>
          </el-card>
          <el-card shadow="never" class="inner">
            <div class="sub-head">2. 候选库存排序与策略驱动分配</div>
            <div class="bar">
              <el-select v-model="al.warehouseId" size="small" placeholder="仓库" style="width: 130px">
                <el-option v-for="w in warehouses" :key="w.id" :label="w.warehouseName" :value="w.id" />
              </el-select>
              <el-select v-model="al.ownerId" size="small" placeholder="货主" style="width: 130px">
                <el-option v-for="o in owners" :key="o.id" :label="o.ownerName" :value="o.id" />
              </el-select>
              <el-select v-model="al.skuId" size="small" placeholder="SKU" style="width: 180px">
                <el-option v-for="s in skus" :key="s.id" :label="s.skuName + ' (' + s.skuCode + ')'" :value="s.id" />
              </el-select>
              <el-input v-model="al.orderNo" size="small" placeholder="出库单号" style="width: 170px" />
              <el-input v-model="al.qty" size="small" placeholder="分配数量" style="width: 110px" />
              <el-button size="small" @click="loadCandidates">查看候选顺序</el-button>
              <el-button size="small" type="primary" @click="doAllocate">策略分配</el-button>
            </div>
            <el-table :data="candidates" size="mini" border v-loading="loading">
              <el-table-column prop="batchNo" label="批次" min-width="150" />
              <el-table-column prop="productionDate" label="生产日期" width="120" />
              <el-table-column prop="expiryDate" label="到期日期" width="120" />
              <el-table-column prop="locationId" label="库位ID" width="100" />
              <el-table-column label="可用量" width="100">
                <template slot-scope="{ row }">{{ avail(row) }}</template>
              </el-table-column>
              <el-table-column label="排序位置" width="90">
                <template slot-scope="{ row }">第 {{ row.idx }} 位</template>
              </el-table-column>
            </el-table>
          </el-card>
        </el-tab-pane>

        <!-- 拣货与路径 -->
        <el-tab-pane label="拣货策略与路径建议" name="pick">
          <div class="bar">
            <el-select v-model="pk.warehouseId" size="small" placeholder="仓库" style="width: 130px">
              <el-option v-for="w in warehouses" :key="w.id" :label="w.warehouseName" :value="w.id" />
            </el-select>
            <el-select v-model="pk.ownerId" size="small" placeholder="货主" style="width: 130px">
              <el-option v-for="o in owners" :key="o.id" :label="o.ownerName" :value="o.id" />
            </el-select>
            <el-select v-model="pk.skuId" size="small" placeholder="SKU" style="width: 180px">
              <el-option v-for="s in skus" :key="s.id" :label="s.skuName + ' (' + s.skuCode + ')'" :value="s.id" />
            </el-select>
            <el-input v-model="pk.orderNo" size="small" placeholder="出库单号" style="width: 170px" />
            <el-button size="small" type="primary" @click="doPickAdvise">生成拣货与路径建议</el-button>
            <span class="muted">只给建议路径；人工覆盖必须填原因并留痕</span>
          </div>
          <el-table :data="picks" size="mini" border v-loading="loading">
            <el-table-column prop="inventoryId" label="库存ID" width="100" />
            <el-table-column prop="locationId" label="库位ID" width="100" />
            <el-table-column prop="batchNo" label="批次" min-width="150" />
            <el-table-column prop="expiryDate" label="效期" width="120" />
            <el-table-column prop="availableQty" label="可用量" width="100" />
          </el-table>
          <div v-if="advice" class="advice">
            <div>建议单号：<b>{{ advice.adviceNo }}</b> 状态：<el-tag size="mini" :type="typeOf(PATH_STATUS, advice.status)">{{ labelOf(PATH_STATUS, advice.status) }}</el-tag></div>
            <div class="path-line">建议路径：<b>{{ advice.suggestedPath }}</b>（估算 {{ advice.distanceM }} m）</div>
            <div class="bar" style="margin-top: 8px">
              <el-input v-model="ov.overridePath" size="small" placeholder="人工覆盖路径" style="width: 260px" />
              <el-input v-model="ov.overrideReason" size="small" placeholder="覆盖原因（必填）" style="width: 260px" />
              <el-button size="small" type="warning" @click="doOverride">人工覆盖并记原因</el-button>
            </div>
          </div>
        </el-tab-pane>

        <!-- 其余策略决策 -->
        <el-tab-pane label="波次 / 拆单 / 承运商 / 库位 / 补货 / 优先级" name="biz">
          <div class="grid">
            <el-card shadow="never" class="inner">
              <div class="sub-head">波次策略（合并 V5.3 模板）</div>
              <div class="bar"><el-input v-model="biz.wh" size="small" placeholder="仓库ID" style="width: 110px" /><el-button size="small" type="primary" @click="doWave">生成波次建议</el-button></div>
              <el-tag v-for="w in waveResult" :key="w.waveNo" size="mini" class="chip">{{ w.groupKey }}：{{ w.orderCount }} 单</el-tag>
            </el-card>
            <el-card shadow="never" class="inner">
              <div class="sub-head">订单合并规则（可配置）</div>
              <div class="bar"><el-input v-model="biz.wh" size="small" placeholder="仓库ID" style="width: 110px" /><el-button size="small" type="primary" @click="doMerge">计算合并组</el-button></div>
              <el-tag v-for="g in mergeResult" :key="g.groupKey" size="mini" class="chip">{{ g.groupKey }}：{{ g.orderCount }} 单</el-tag>
            </el-card>
            <el-card shadow="never" class="inner">
              <div class="sub-head">订单拆分（M10-12 / M4-8）</div>
              <div class="bar">
                <el-input v-model="biz.sourceOrderNo" size="small" placeholder="来源出库单号" style="width: 180px" />
                <el-select v-model="biz.splitMode" size="small" style="width: 140px">
                  <el-option v-for="o in splitOpts" :key="o.value" :label="o.label" :value="o.value" />
                </el-select>
                <el-button size="small" type="primary" @click="doSplit">拆单落记录</el-button>
              </div>
              <div class="muted" v-if="splitResult">{{ splitResult.splitNo }} · {{ (splitResult.children || []).length }} 条子单</div>
            </el-card>
            <el-card shadow="never" class="inner">
              <div class="sub-head">承运商选择（V5.2 档案 + 计费）</div>
              <div class="bar">
                <el-input v-model="biz.carrierQty" size="small" placeholder="数量" style="width: 100px" />
                <el-button size="small" type="primary" @click="doCarrier">选择承运商</el-button>
              </div>
              <div class="muted" v-if="carrierResult">{{ carrierResult.carrierName }}（{{ carrierResult.actionCode }}，预估 ¥{{ carrierResult.estimatedCost }}）</div>
            </el-card>
            <el-card shadow="never" class="inner">
              <div class="sub-head">库位分配（ABC + 温层隔离）</div>
              <div class="bar">
                <el-input v-model="biz.wh" size="small" placeholder="仓库ID" style="width: 110px" />
                <el-select v-model="biz.tempZone" size="small" style="width: 120px">
                  <el-option v-for="z in tempZones" :key="z" :label="z" :value="z" />
                </el-select>
                <el-button size="small" type="primary" @click="doLocation">分配库位</el-button>
              </div>
              <div class="muted" v-if="locationResult">{{ locationResult.locationCode }}（{{ locationResult.tempZone }} / {{ locationResult.abcZone || '不限分区' }}）</div>
            </el-card>
            <el-card shadow="never" class="inner">
              <div class="sub-head">补货策略（仅生成任务）</div>
              <div class="bar">
                <el-input v-model="biz.currentQty" size="small" placeholder="当前量" style="width: 100px" />
                <el-button size="small" type="primary" @click="doReplenish">生成补货任务</el-button>
              </div>
              <div class="muted" v-if="replenishResult">{{ replenishResult.taskNo }} · 建议 {{ replenishResult.planQty }}（不自动执行）</div>
            </el-card>
            <el-card shadow="never" class="inner">
              <div class="sub-head">任务优先级规则（仅给建议）</div>
              <div class="bar">
                <el-input v-model="biz.amount" size="small" placeholder="订单金额" style="width: 110px" />
                <el-button size="small" type="primary" @click="doPriority">计算优先级</el-button>
              </div>
              <div class="muted" v-if="priorityResult">建议优先级 {{ priorityResult.suggestedPriority }}：{{ priorityResult.reason }}</div>
            </el-card>
          </div>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 规则编辑 -->
    <el-dialog title="策略规则行（列转行，零 DDL）" :visible.sync="ruleVisible" width="720px">
      <el-form size="small" label-width="120px">
        <el-form-item label="策略编码">
          <el-select v-model="rf.strategyCode" style="width: 100%" :disabled="!!rf.id">
            <el-option v-for="d in defs" :key="d.strategyCode" :label="d.strategyName + ' (' + d.strategyCode + ')'" :value="d.strategyCode" />
          </el-select>
        </el-form-item>
        <el-form-item label="范围仓库 / 货主">
          <el-input v-model="rf.scopeWarehouseId" placeholder="0=全部仓库" style="width: 45%" />
          <el-input v-model="rf.scopeOwnerId" placeholder="0=全部货主" style="width: 45%; margin-left: 10px" />
        </el-form-item>
        <el-form-item label="规则编码 / 名称">
          <el-input v-model="rf.ruleCode" placeholder="规则编码" style="width: 45%" />
          <el-input v-model="rf.ruleName" placeholder="中文规则名" style="width: 45%; margin-left: 10px" />
        </el-form-item>
        <el-form-item label="优先级">
          <el-input v-model="rf.priority" placeholder="数字越小越优先" style="width: 160px" />
        </el-form-item>
        <el-form-item label="动作编码">
          <el-select v-model="rf.actionCode" style="width: 260px">
            <el-option v-for="a in (defActions[rf.strategyCode] || [])" :key="a" :label="a" :value="a" />
          </el-select>
        </el-form-item>
        <el-form-item label="匹配 / 参数 JSON">
          <el-input v-model="rf.matchJson" placeholder='{"carrier":"CAR-20260001"}' style="width: 48%" />
          <el-input v-model="rf.actionJson" placeholder='{"maxOrders":20}' style="width: 48%; margin-left: 10px" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="rf.enabled" :active-value="1" :inactive-value="0" />
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="ruleVisible = false">取消</el-button>
        <el-button size="small" type="primary" @click="submitRule">保存规则行</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  v60Meta, strategyPage, strategySave, strategyToggle, strategySwitch, strategyEffective,
  strategyCandidates, strategyAllocate, pickAdvise, pickPathOverride,
  wavePlan, orderMergePlan, orderSplit, carrierSelect, locationAssign, replenishPlan, priorityPlan,
  ALLOC_ACTIONS, SPLIT_MODES, PATH_STATUS, TIER_CALC_MODES, labelOf, typeOf, optionOf
} from '@/api/wms_v60'

const emptyRule = () => ({
  id: null, strategyCode: 'ALLOC_FIFO_FEFO', scopeWarehouseId: 0, scopeOwnerId: 0,
  ruleCode: '', ruleName: '', priority: 100, actionCode: 'FEFO',
  matchJson: '', actionJson: '', enabled: 1
})

export default {
  name: 'V60Strategy',
  data () {
    return {
      ALLOC_ACTIONS, SPLIT_MODES, PATH_STATUS, TIER_CALC_MODES,
      labelOf, typeOf,
      allocOpts: optionOf(ALLOC_ACTIONS), splitOpts: optionOf(SPLIT_MODES),
      tempZones: ['NORMAL', 'CHILL', 'FROZEN', 'HAZMAT'],
      tab: 'rule', loading: false, meta: {}, defs: [], defActions: {},
      owners: [], warehouses: [], skus: [],
      q: { pageNum: 1, pageSize: 10, strategyCode: '', enabled: '', ruleCode: '' },
      rules: [], ruleTotal: 0, ruleVisible: false, rf: emptyRule(),
      sw: { strategyCode: 'ALLOC_FIFO_FEFO', actionCode: 'FIFO' },
      al: { warehouseId: '', ownerId: '', skuId: '', orderNo: '', qty: '' },
      candidates: [], pk: { warehouseId: '', ownerId: '', skuId: '', orderNo: '' },
      picks: [], advice: null, ov: { overridePath: '', overrideReason: '' },
      biz: { wh: '1001', sourceOrderNo: '', splitMode: 'AVAILABLE', carrierQty: '10', tempZone: 'NORMAL', currentQty: '2', amount: '100' },
      waveResult: [], mergeResult: [], splitResult: null, carrierResult: null,
      locationResult: null, replenishResult: null, priorityResult: null
    }
  },
  created () { this.boot() },
  methods: {
    async boot () {
      try {
        const m = await v60Meta()
        this.meta = m || {}
        this.defs = m.strategyDefs || []
        this.defActions = (m.enums && m.enums.strategies) || {}
        this.owners = m.owners || []
        this.warehouses = m.warehouses || []
        this.skus = m.skus || []
        const w = this.warehouses[0], o = this.owners[0], s = this.skus[0]
        if (w) { this.al.warehouseId = w.id; this.pk.warehouseId = w.id; this.biz.wh = w.id }
        if (o) { this.al.ownerId = o.id; this.pk.ownerId = o.id }
        if (s) { this.al.skuId = s.id; this.pk.skuId = s.id }
      } catch (e) { /* 静默降级，不阻断页面 */ }
      this.loadRules()
    },
    onTab (t) { if (t.name === 'rule') this.loadRules() },
    async loadRules () {
      this.loading = true
      try { const r = await strategyPage({ ...this.q }); this.rules = r.records || []; this.ruleTotal = r.total || 0 } catch (e) { /* ignore */ }
      this.loading = false
    },
    resetRules () { this.q = { pageNum: 1, pageSize: 10, strategyCode: '', enabled: '', ruleCode: '' }; this.loadRules() },
    openRule (row) {
      this.rf = row ? { ...row } : emptyRule()
      this.ruleVisible = true
    },
    async submitRule () {
      const f = this.rf
      if (!f.strategyCode || !f.ruleCode || !f.ruleName || !f.actionCode) {
        return this.$message.warning('请填写策略编码、规则编码、规则名称与动作编码')
      }
      try { await strategySave({ ...f }); this.$message.success('规则行已保存，零 DDL'); this.ruleVisible = false; this.loadRules() } catch (e) { /* ignore */ }
    },
    openSwitch (row) {
      this.sw = { strategyCode: row.strategyCode, ruleCode: row.ruleCode, actionCode: row.actionCode }
      this.tab = 'alloc'
    },
    async doSwitch () {
      try {
        const r = await strategySwitch({ ...this.sw })
        this.$message.success('已切换生效动作：' + r.actionCode + '（零 DDL）')
      } catch (e) { /* ignore */ }
    },
    async toggleRule (row) {
      try { await strategyToggle({ ruleId: row.id, enabled: row.enabled === 1 ? 0 : 1 }); this.loadRules() } catch (e) { /* ignore */ }
    },
    async showEffective (row) {
      try {
        const r = await strategyEffective({ strategyCode: row.strategyCode })
        this.$message.info('当前生效：' + (r.ruleCode || '默认') + ' → ' + r.actionCode)
      } catch (e) { /* ignore */ }
    },
    avail (row) {
      return Number(row.qtyOnHand || 0) - Number(row.qtyAllocated || 0) - Number(row.qtyLocked || 0)
    },
    async loadCandidates () {
      this.loading = true
      try {
        const r = await strategyCandidates({ ...this.al })
        this.candidates = (r.candidates || []).map((c, i) => ({ ...c, idx: i + 1 }))
      } catch (e) { /* ignore */ }
      this.loading = false
    },
    async doAllocate () {
      if (!this.al.orderNo || !this.al.qty) return this.$message.warning('请填写出库单号与分配数量')
      try {
        const r = await strategyAllocate({ ...this.al })
        this.$message.success('按 ' + r.actionCode + ' 分配 ' + r.allocatedQty + '（' + (r.slices || []).length + ' 个批次）')
        this.loadCandidates()
      } catch (e) { /* ignore */ }
    },
    async doPickAdvise () {
      if (!this.pk.orderNo) return this.$message.warning('请填写出库单号')
      try {
        const r = await pickAdvise({ ...this.pk })
        this.picks = r.picks || []
        this.advice = r
        this.ov = { overridePath: '', overrideReason: '' }
      } catch (e) { /* ignore */ }
    },
    async doOverride () {
      if (!this.advice || !this.ov.overridePath || !this.ov.overrideReason) {
        return this.$message.warning('覆盖路径与覆盖原因均必填')
      }
      try {
        await pickPathOverride({ adviceNo: this.advice.adviceNo, ...this.ov })
        this.$message.success('已人工覆盖并记原因')
        this.doPickAdvise()
      } catch (e) { /* ignore */ }
    },
    async doWave () {
      try { const r = await wavePlan({ warehouseId: this.biz.wh }); this.waveResult = r.waves || [] } catch (e) { /* ignore */ }
    },
    async doMerge () {
      try { const r = await orderMergePlan({ warehouseId: this.biz.wh }); this.mergeResult = r.groups || [] } catch (e) { /* ignore */ }
    },
    async doSplit () {
      if (!this.biz.sourceOrderNo) return this.$message.warning('请填写来源出库单号')
      try { const r = await orderSplit({ sourceOrderNo: this.biz.sourceOrderNo, splitMode: this.biz.splitMode }); this.splitResult = r; this.$message.success('已记录 ' + (r.children || []).length + ' 条子单') } catch (e) { /* ignore */ }
    },
    async doCarrier () {
      try { this.carrierResult = await carrierSelect({ warehouseId: this.biz.wh, qty: this.biz.carrierQty }) } catch (e) { /* ignore */ }
    },
    async doLocation () {
      try { this.locationResult = await locationAssign({ warehouseId: this.biz.wh, tempZone: this.biz.tempZone }) } catch (e) { /* ignore */ }
    },
    async doReplenish () {
      if (!this.al.skuId) return this.$message.warning('请先选择 SKU')
      try {
        this.replenishResult = await replenishPlan({
          warehouseId: this.al.warehouseId, ownerId: this.al.ownerId, skuId: this.al.skuId,
          fromLocationId: (this.meta.locations || [])[0] && this.meta.locations[0].id,
          toLocationId: (this.meta.locations || [])[1] && this.meta.locations[1].id,
          currentQty: this.biz.currentQty
        })
        this.$message.success('已生成补货任务（不自动执行）')
      } catch (e) { /* ignore */ }
    },
    async doPriority () {
      try { this.priorityResult = await priorityPlan({ warehouseId: this.biz.wh, amount: this.biz.amount }) } catch (e) { /* ignore */ }
    }
  }
}
</script>

<style scoped>
.v60-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v60-head { margin-bottom: 14px; }
.v60-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v60-head p { margin: 0; font-size: 12px; color: #64748b; }
.box, .inner { border-radius: 8px; margin-bottom: 12px; }
.grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 12px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; }
.sub-head { margin: 0 0 8px; font-size: 13px; color: #475569; font-weight: 600; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.advice { margin-top: 12px; padding: 10px 12px; background: #fafbfe; border: 1px solid #edf0f6; border-radius: 8px; font-size: 12px; line-height: 2; }
.path-line b { color: #e1251b; }
.chip { margin: 3px 6px 3px 0; }
</style>
