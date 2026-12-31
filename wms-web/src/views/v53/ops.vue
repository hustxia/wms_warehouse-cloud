<template>
  <div class="v53-page">
    <div class="v53-head">
      <div>
        <h2>V5.3 库内作业</h2>
        <p>补货任务 · 下架任务 · 库位整理 · 货主调拨 · 拣货任务合并（库内移动一出一进，库存只经核心服务扣增）</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab" @tab-click="onTab">
        <!-- 补货任务 -->
        <el-tab-pane label="补货任务" name="replenish">
          <div class="bar">
            <el-select v-model="rpQ.status" size="small" clearable placeholder="任务状态" style="width: 130px">
              <el-option v-for="(v, k) in taskStatusDict" :key="k" :label="v.label" :value="k" />
            </el-select>
            <el-input v-model="rpQ.taskNo" size="small" clearable placeholder="任务号" style="width: 190px" />
            <el-button size="small" type="primary" @click="loadReplenish">查询</el-button>
            <el-button size="small" @click="resetReplenish">重置</el-button>
            <el-button size="small" icon="el-icon-plus" @click="openReplenish">新建补货任务</el-button>
          </div>
          <el-table :data="replenishRows" size="mini" border v-loading="loading">
            <el-table-column prop="taskNo" label="任务号" min-width="170" />
            <el-table-column prop="warehouseName" label="仓库" min-width="130" />
            <el-table-column prop="fromLocationCode" label="源库位" width="120" />
            <el-table-column prop="toLocationCode" label="目标库位" width="120" />
            <el-table-column prop="skuCode" label="SKU" width="130" />
            <el-table-column prop="batchNo" label="批次" width="110" />
            <el-table-column prop="planQty" label="计划量" width="80" align="right" />
            <el-table-column prop="movedQty" label="已搬量" width="80" align="right" />
            <el-table-column label="状态" width="90">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="typeOf(taskStatusDict, row.status)">{{ labelOf(taskStatusDict, row.status) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="130">
              <template slot-scope="{ row }">
                <el-button v-if="row.status === 'CREATED'" size="mini" type="text" @click="execReplenish(row)">执行</el-button>
                <el-button v-if="row.status === 'CREATED'" size="mini" type="text" class="danger-text" @click="cancelReplenish(row)">取消</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 下架任务 -->
        <el-tab-pane label="下架任务" name="offshelf">
          <div class="bar">
            <el-select v-model="osQ.status" size="small" clearable placeholder="任务状态" style="width: 130px">
              <el-option v-for="(v, k) in taskStatusDict" :key="k" :label="v.label" :value="k" />
            </el-select>
            <el-input v-model="osQ.taskNo" size="small" clearable placeholder="任务号" style="width: 190px" />
            <el-button size="small" type="primary" @click="loadOffShelf">查询</el-button>
            <el-button size="small" @click="resetOffShelf">重置</el-button>
            <el-button size="small" icon="el-icon-plus" @click="openOffShelf">新建下架任务</el-button>
          </div>
          <el-table :data="offShelfRows" size="mini" border v-loading="loading">
            <el-table-column prop="taskNo" label="任务号" min-width="170" />
            <el-table-column prop="warehouseName" label="仓库" min-width="130" />
            <el-table-column prop="fromLocationCode" label="源库位" width="120" />
            <el-table-column prop="toLocationCode" label="暂存位" width="120" />
            <el-table-column prop="skuCode" label="SKU" width="130" />
            <el-table-column prop="batchNo" label="批次" width="110" />
            <el-table-column prop="qty" label="下架数量" width="90" align="right" />
            <el-table-column prop="reason" label="下架原因" min-width="130" show-overflow-tooltip />
            <el-table-column label="状态" width="90">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="typeOf(taskStatusDict, row.status)">{{ labelOf(taskStatusDict, row.status) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="130">
              <template slot-scope="{ row }">
                <el-button v-if="row.status === 'CREATED'" size="mini" type="text" @click="execOffShelf(row)">执行</el-button>
                <el-button v-if="row.status === 'CREATED'" size="mini" type="text" class="danger-text" @click="cancelOffShelf(row)">取消</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 库位整理 -->
        <el-tab-pane label="库位整理" name="clean">
          <div class="bar">
            <el-select v-model="lcQ.status" size="small" clearable placeholder="整理状态" style="width: 130px">
              <el-option v-for="(v, k) in cleanStatusDict" :key="k" :label="v.label" :value="k" />
            </el-select>
            <el-input v-model="lcQ.orderNo" size="small" clearable placeholder="整理单号" style="width: 190px" />
            <el-button size="small" type="primary" @click="loadClean">查询</el-button>
            <el-button size="small" @click="resetClean">重置</el-button>
            <el-button size="small" icon="el-icon-plus" @click="openClean">生成整理建议</el-button>
          </div>
          <el-table :data="cleanRows" size="mini" border v-loading="loading">
            <el-table-column prop="orderNo" label="整理单号" min-width="170" />
            <el-table-column prop="cleanType" label="整理类型" width="100" />
            <el-table-column prop="fromLocationCode" label="源库位" width="120" />
            <el-table-column prop="toLocationCode" label="目标库位" width="120" />
            <el-table-column prop="itemCount" label="明细数" width="80" align="right" />
            <el-table-column prop="totalQty" label="建议总量" width="90" align="right" />
            <el-table-column label="状态" width="90">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="typeOf(cleanStatusDict, row.status)">{{ labelOf(cleanStatusDict, row.status) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="200">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="viewCleanDetail(row)">明细</el-button>
                <el-button v-if="row.status === 'CREATED'" size="mini" type="text" @click="confirmClean(row)">确认移库</el-button>
                <el-button v-if="row.status === 'CREATED'" size="mini" type="text" class="danger-text" @click="cancelClean(row)">取消</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 货主调拨 -->
        <el-tab-pane label="货主调拨" name="owner">
          <div class="bar">
            <el-input v-model="otQ.transferNo" size="small" clearable placeholder="调拨单号" style="width: 190px" />
            <el-button size="small" type="primary" @click="loadOwnerTransfer">查询</el-button>
            <el-button size="small" @click="resetOwnerTransfer">重置</el-button>
            <el-button size="small" icon="el-icon-plus" @click="openOwnerTransfer">新建货主调拨</el-button>
            <span class="muted">同仓同库位跨货主：调出货主减、调入货主增，两货主合计守恒</span>
          </div>
          <el-table :data="ownerRows" size="mini" border v-loading="loading">
            <el-table-column prop="transferNo" label="调拨单号" min-width="170" />
            <el-table-column prop="warehouseName" label="仓库" min-width="130" />
            <el-table-column prop="locationCode" label="库位" width="120" />
            <el-table-column prop="skuCode" label="SKU" width="130" />
            <el-table-column prop="batchNo" label="批次" width="110" />
            <el-table-column prop="ownerName" label="调出货主" min-width="150" />
            <el-table-column prop="toOwnerName" label="调入货主" min-width="150" />
            <el-table-column prop="qty" label="数量" width="80" align="right" />
            <el-table-column label="状态" width="90">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="row.status === 'DONE' ? 'success' : 'warning'">{{ row.status === 'DONE' ? '已完成' : row.status }}</el-tag>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 拣货合并 -->
        <el-tab-pane label="拣货合并" name="merge">
          <div class="bar">
            <el-select v-model="pmCandQ.warehouseId" size="small" clearable placeholder="仓库" style="width: 150px">
              <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName" :value="w.id" />
            </el-select>
            <el-select v-model="pmCandQ.locationId" size="small" clearable placeholder="库位" style="width: 150px">
              <el-option v-for="l in candLocations" :key="l.id" :label="l.locationCode" :value="l.id" />
            </el-select>
            <el-input v-model="pmCandQ.batchNo" size="small" clearable placeholder="批次号" style="width: 120px" />
            <el-select v-model="pmCandQ.skuId" size="small" clearable placeholder="SKU" style="width: 170px">
              <el-option v-for="s in meta.skus" :key="s.id" :label="s.skuCode" :value="s.id" />
            </el-select>
            <el-button size="small" type="primary" @click="loadCandidates">查询候选</el-button>
            <span class="muted">同库位 + 同批次 + 同 SKU 下待拣任务 ≥ 2 张才可合并</span>
          </div>
          <el-table :data="candidateGroups" size="mini" border v-loading="loading">
            <el-table-column prop="locationCode" label="库位" width="120" />
            <el-table-column prop="batchNo" label="批次" width="120" />
            <el-table-column prop="skuCode" label="SKU" width="130" />
            <el-table-column prop="taskCount" label="任务数" width="80" align="right" />
            <el-table-column prop="totalQty" label="待拣合计" width="90" align="right" />
            <el-table-column label="涉及出库单" min-width="200" show-overflow-tooltip>
              <template slot-scope="{ row }">{{ (row.orderNos || []).join('、') }}</template>
            </el-table-column>
            <el-table-column label="操作" width="110">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="createMerge(row)">生成合并单</el-button>
              </template>
            </el-table-column>
          </el-table>

          <div class="bar" style="margin-top: 14px">
            <el-select v-model="pmQ.status" size="small" clearable placeholder="合并单状态" style="width: 130px">
              <el-option v-for="(v, k) in mergeStatusDict" :key="k" :label="v.label" :value="k" />
            </el-select>
            <el-input v-model="pmQ.mergeNo" size="small" clearable placeholder="合并单号" style="width: 180px" />
            <el-button size="small" type="primary" @click="loadMerge">查询</el-button>
            <el-button size="small" @click="resetMerge">重置</el-button>
          </div>
          <el-table :data="mergeRows" size="mini" border v-loading="loading">
            <el-table-column prop="mergeNo" label="合并单号" min-width="170" />
            <el-table-column prop="locationCode" label="库位" width="120" />
            <el-table-column prop="skuCode" label="SKU" width="130" />
            <el-table-column prop="batchNo" label="批次" width="120" />
            <el-table-column prop="taskCount" label="任务数" width="80" align="right" />
            <el-table-column prop="totalQty" label="待拣合计" width="90" align="right" />
            <el-table-column label="状态" width="90">
              <template slot-scope="{ row }">
                <el-tag size="mini" :type="typeOf(mergeStatusDict, row.status)">{{ labelOf(mergeStatusDict, row.status) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="130">
              <template slot-scope="{ row }">
                <el-button v-if="row.status === 'OPEN'" size="mini" type="text" @click="finishMerge(row)">完成</el-button>
                <el-button v-if="row.status === 'OPEN'" size="mini" type="text" class="danger-text" @click="cancelMerge(row)">取消</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 新建补货 / 下架 弹窗 -->
    <el-dialog :title="taskDialogTitle" :visible.sync="taskVisible" width="560px" append-to-body>
      <el-form :model="taskForm" label-width="100px" size="small">
        <el-form-item label="货主" required>
          <el-select v-model="taskForm.ownerId" style="width: 100%">
            <el-option v-for="o in meta.owners" :key="o.id" :label="o.ownerName" :value="o.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="仓库" required>
          <el-select v-model="taskForm.warehouseId" style="width: 100%">
            <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName" :value="w.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="源库位" required>
          <el-select v-model="taskForm.fromLocationId" style="width: 100%">
            <el-option v-for="l in locationsOf(taskForm.warehouseId)" :key="l.id" :label="l.locationCode" :value="l.id" />
          </el-select>
        </el-form-item>
        <el-form-item :label="taskKind === 'replenish' ? '目标库位' : '暂存位'" required>
          <el-select v-model="taskForm.toLocationId" style="width: 100%">
            <el-option v-for="l in locationsOf(taskForm.warehouseId)" :key="l.id" :label="l.locationCode" :value="l.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="SKU" required>
          <el-select v-model="taskForm.skuId" filterable style="width: 100%">
            <el-option v-for="s in meta.skus" :key="s.id" :label="s.skuCode + ' · ' + s.skuName" :value="s.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="批次号"><el-input v-model="taskForm.batchNo" /></el-form-item>
        <el-form-item label="数量" required><el-input-number v-model="taskForm.qty" :min="0.001" :precision="3" style="width: 100%" /></el-form-item>
        <el-form-item v-if="taskKind === 'offshelf'" label="下架原因"><el-input v-model="taskForm.reason" placeholder="如 质检冻结 / 呆滞清理" /></el-form-item>
        <el-form-item v-else label="备注"><el-input v-model="taskForm.remark" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="taskVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitTask">保存</el-button>
      </div>
    </el-dialog>

    <!-- 生成整理建议弹窗 -->
    <el-dialog title="生成整理建议" :visible.sync="cleanVisible" width="560px" append-to-body>
      <el-form :model="cleanForm" label-width="100px" size="small">
        <el-form-item label="货主" required>
          <el-select v-model="cleanForm.ownerId" style="width: 100%">
            <el-option v-for="o in meta.owners" :key="o.id" :label="o.ownerName" :value="o.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="仓库" required>
          <el-select v-model="cleanForm.warehouseId" style="width: 100%">
            <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName" :value="w.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="源库位" required>
          <el-select v-model="cleanForm.fromLocationId" style="width: 100%">
            <el-option v-for="l in locationsOf(cleanForm.warehouseId)" :key="l.id" :label="l.locationCode" :value="l.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="目标库位" required>
          <el-select v-model="cleanForm.toLocationId" style="width: 100%">
            <el-option v-for="l in locationsOf(cleanForm.warehouseId)" :key="l.id" :label="l.locationCode" :value="l.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="整理类型">
          <el-select v-model="cleanForm.cleanType" style="width: 100%">
            <el-option v-for="t in cleanTypeOptions" :key="t.value" :label="t.label" :value="t.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="备注"><el-input v-model="cleanForm.remark" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="cleanVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitClean">生成建议单</el-button>
      </div>
    </el-dialog>

    <!-- 整理明细弹窗 -->
    <el-dialog title="整理单明细" :visible.sync="cleanDetailVisible" width="620px" append-to-body>
      <div class="muted" style="margin-bottom: 8px">单号：{{ cleanDetail.orderNo }} · 状态：{{ labelOf(cleanStatusDict, cleanDetail.status) }}</div>
      <el-table :data="cleanDetail.items || []" size="mini" border>
        <el-table-column prop="skuId" label="SKU ID" width="100" />
        <el-table-column prop="batchNo" label="批次" width="130" />
        <el-table-column prop="suggestQty" label="建议数量" width="100" align="right" />
        <el-table-column prop="movedQty" label="已搬数量" width="100" align="right" />
        <el-table-column prop="status" label="明细状态" width="100" />
      </el-table>
    </el-dialog>

    <!-- 新建货主调拨弹窗 -->
    <el-dialog title="新建货主调拨" :visible.sync="ownerVisible" width="560px" append-to-body>
      <el-form :model="ownerForm" label-width="100px" size="small">
        <el-form-item label="仓库" required>
          <el-select v-model="ownerForm.warehouseId" style="width: 100%">
            <el-option v-for="w in meta.warehouses" :key="w.id" :label="w.warehouseName" :value="w.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="库位" required>
          <el-select v-model="ownerForm.locationId" style="width: 100%">
            <el-option v-for="l in locationsOf(ownerForm.warehouseId)" :key="l.id" :label="l.locationCode" :value="l.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="SKU" required>
          <el-select v-model="ownerForm.skuId" filterable style="width: 100%">
            <el-option v-for="s in meta.skus" :key="s.id" :label="s.skuCode + ' · ' + s.skuName" :value="s.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="批次号"><el-input v-model="ownerForm.batchNo" /></el-form-item>
        <el-form-item label="数量" required><el-input-number v-model="ownerForm.qty" :min="0.001" :precision="3" style="width: 100%" /></el-form-item>
        <el-form-item label="调出货主" required>
          <el-select v-model="ownerForm.ownerId" style="width: 100%">
            <el-option v-for="o in meta.owners" :key="o.id" :label="o.ownerName" :value="o.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="调入货主" required>
          <el-select v-model="ownerForm.toOwnerId" style="width: 100%">
            <el-option v-for="o in meta.owners" :key="o.id" :label="o.ownerName" :value="o.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="备注"><el-input v-model="ownerForm.remark" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="ownerVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="submitting" @click="submitOwnerTransfer">保存并执行</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  v53Meta, replenishCreate, replenishExecute, replenishCancel, replenishPage,
  offShelfCreate, offShelfExecute, offShelfCancel, offShelfPage,
  locCleanSuggest, locCleanConfirm, locCleanCancel, locCleanPage, locCleanDetail,
  ownerTransferCreate, ownerTransferPage,
  pickMergeCandidates, pickMergeCreate, pickMergeFinish, pickMergeCancel, pickMergePage,
  TASK_STATUS, CLEAN_STATUS, MERGE_STATUS, CLEAN_TYPES, labelOf, typeOf
} from '@/api/wms_v53'

const EMPTY_TASK = () => ({ ownerId: '', warehouseId: '', fromLocationId: '', toLocationId: '', skuId: '', batchNo: '', qty: 1, reason: '', remark: '' })

export default {
  name: 'V53Ops',
  data () {
    return {
      tab: 'replenish',
      taskStatusDict: TASK_STATUS,
      cleanStatusDict: CLEAN_STATUS,
      mergeStatusDict: MERGE_STATUS,
      cleanTypeOptions: CLEAN_TYPES,
      meta: { owners: [], warehouses: [], skus: [], locations: [] },
      loading: false, submitting: false,
      rpQ: { status: '', taskNo: '' }, replenishRows: [],
      osQ: { status: '', taskNo: '' }, offShelfRows: [],
      lcQ: { status: '', orderNo: '' }, cleanRows: [],
      otQ: { transferNo: '' }, ownerRows: [],
      pmCandQ: { warehouseId: '', locationId: '', batchNo: '', skuId: '' }, candidateGroups: [],
      pmQ: { status: '', mergeNo: '' }, mergeRows: [],
      taskVisible: false, taskKind: 'replenish', taskForm: EMPTY_TASK(),
      cleanVisible: false, cleanForm: {},
      cleanDetailVisible: false, cleanDetail: {},
      ownerVisible: false, ownerForm: {}
    }
  },
  computed: {
    taskDialogTitle () {
      return this.taskKind === 'replenish' ? '新建补货任务' : '新建下架任务'
    },
    candLocations () {
      return this.locationsOf(this.pmCandQ.warehouseId)
    }
  },
  mounted () {
    this.loadMeta()
    this.loadReplenish()
  },
  methods: {
    labelOf, typeOf,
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
    locationsOf (warehouseId) {
      if (!warehouseId) return []
      return (this.meta.locations || []).filter(l => String(l.warehouseId) === String(warehouseId))
    },
    onTab () {
      if (this.tab === 'replenish') this.loadReplenish()
      else if (this.tab === 'offshelf') this.loadOffShelf()
      else if (this.tab === 'clean') this.loadClean()
      else if (this.tab === 'owner') this.loadOwnerTransfer()
      else { this.loadCandidates(); this.loadMerge() }
    },
    // ---------- 补货 ----------
    async loadReplenish () {
      this.loading = true
      try {
        const r = await replenishPage({ pageNum: 1, pageSize: 50, status: this.rpQ.status || undefined, taskNo: this.rpQ.taskNo || undefined })
        this.replenishRows = (r.data || r).records || []
      } finally { this.loading = false }
    },
    resetReplenish () { this.rpQ = { status: '', taskNo: '' }; this.loadReplenish() },
    openReplenish () {
      this.taskKind = 'replenish'
      this.taskForm = { ...EMPTY_TASK(), ownerId: (this.meta.owners[0] && this.meta.owners[0].id) || '', warehouseId: (this.meta.warehouses[0] && this.meta.warehouses[0].id) || '' }
      this.taskVisible = true
    },
    async execReplenish (row) {
      try { await this.$confirm(`确认执行补货任务 ${row.taskNo}？源库位 → 目标库位各记一笔流水。`, '执行补货', { type: 'warning' }) } catch (e) { return }
      try {
        await replenishExecute(row.taskNo)
        this.$message.success('补货已完成')
        this.loadReplenish()
      } catch (e) { /* ignore */ }
    },
    async cancelReplenish (row) {
      let reason = ''
      try { const res = await this.$prompt(`取消补货任务 ${row.taskNo}，请填写原因（可留空）`, '取消补货', { inputPlaceholder: '取消原因' }); reason = (res && res.value) || '' } catch (e) { return }
      try {
        await replenishCancel({ taskNo: row.taskNo, reason })
        this.$message.success('已取消')
        this.loadReplenish()
      } catch (e) { /* ignore */ }
    },
    // ---------- 下架 ----------
    async loadOffShelf () {
      this.loading = true
      try {
        const r = await offShelfPage({ pageNum: 1, pageSize: 50, status: this.osQ.status || undefined, taskNo: this.osQ.taskNo || undefined })
        this.offShelfRows = (r.data || r).records || []
      } finally { this.loading = false }
    },
    resetOffShelf () { this.osQ = { status: '', taskNo: '' }; this.loadOffShelf() },
    openOffShelf () {
      this.taskKind = 'offshelf'
      this.taskForm = { ...EMPTY_TASK(), ownerId: (this.meta.owners[0] && this.meta.owners[0].id) || '', warehouseId: (this.meta.warehouses[0] && this.meta.warehouses[0].id) || '' }
      this.taskVisible = true
    },
    async submitTask () {
      const f = this.taskForm
      if (!f.ownerId || !f.warehouseId || !f.fromLocationId || !f.toLocationId || !f.skuId) {
        this.$message.warning('请完整选择货主 / 仓库 / 源库位与目标库位 / SKU')
        return
      }
      this.submitting = true
      try {
        const payload = { ...f, warehouseId: f.warehouseId, fromLocationId: f.fromLocationId, toLocationId: f.toLocationId }
        if (this.taskKind === 'replenish') {
          const r = await replenishCreate(payload)
          this.$message.success(`补货任务已创建：${(r.data || r).taskNo || ''}`)
        } else {
          const r = await offShelfCreate(payload)
          this.$message.success(`下架任务已创建：${(r.data || r).taskNo || ''}`)
        }
        this.taskVisible = false
        if (this.taskKind === 'replenish') this.loadReplenish()
        else this.loadOffShelf()
      } catch (e) { /* ignore */ } finally { this.submitting = false }
    },
    async execOffShelf (row) {
      try { await this.$confirm(`确认执行下架任务 ${row.taskNo}？`, '执行下架', { type: 'warning' }) } catch (e) { return }
      try {
        await offShelfExecute(row.taskNo)
        this.$message.success('下架已完成')
        this.loadOffShelf()
      } catch (e) { /* ignore */ }
    },
    async cancelOffShelf (row) {
      let reason = ''
      try { const res = await this.$prompt(`取消下架任务 ${row.taskNo}，请填写原因（可留空）`, '取消下架', { inputPlaceholder: '取消原因' }); reason = (res && res.value) || '' } catch (e) { return }
      try {
        await offShelfCancel({ taskNo: row.taskNo, reason })
        this.$message.success('已取消')
        this.loadOffShelf()
      } catch (e) { /* ignore */ }
    },
    // ---------- 库位整理 ----------
    async loadClean () {
      this.loading = true
      try {
        const r = await locCleanPage({ pageNum: 1, pageSize: 50, status: this.lcQ.status || undefined, orderNo: this.lcQ.orderNo || undefined })
        this.cleanRows = (r.data || r).records || []
      } finally { this.loading = false }
    },
    resetClean () { this.lcQ = { status: '', orderNo: '' }; this.loadClean() },
    openClean () {
      this.cleanForm = {
        ownerId: (this.meta.owners[0] && this.meta.owners[0].id) || '',
        warehouseId: '', fromLocationId: '', toLocationId: '', cleanType: 'RELOCATE', remark: ''
      }
      this.cleanVisible = true
    },
    async submitClean () {
      const f = this.cleanForm
      if (!f.ownerId || !f.warehouseId || !f.fromLocationId || !f.toLocationId) {
        this.$message.warning('请完整选择货主 / 仓库 / 源库位与目标库位')
        return
      }
      this.submitting = true
      try {
        const r = await locCleanSuggest(f)
        const d = r.data || r
        this.$message.success(`已生成整理建议单：${d.orderNo || ''}（${d.itemCount || 0} 条明细，共 ${d.totalQty || 0}）`)
        this.cleanVisible = false
        this.loadClean()
      } catch (e) { /* ignore */ } finally { this.submitting = false }
    },
    async confirmClean (row) {
      try { await this.$confirm(`确认按建议单 ${row.orderNo} 移库 ${row.totalQty}？`, '确认移库', { type: 'warning' }) } catch (e) { return }
      try {
        const r = await locCleanConfirm(row.id)
        const d = r.data || r
        this.$message.success(`移库完成，共搬移 ${d.movedQty || 0}`)
        this.loadClean()
      } catch (e) { /* ignore */ }
    },
    async cancelClean (row) {
      let reason = ''
      try { const res = await this.$prompt(`取消整理单 ${row.orderNo}，请填写原因（可留空）`, '取消整理', { inputPlaceholder: '取消原因' }); reason = (res && res.value) || '' } catch (e) { return }
      try {
        await locCleanCancel({ id: row.id, reason })
        this.$message.success('已取消')
        this.loadClean()
      } catch (e) { /* ignore */ }
    },
    async viewCleanDetail (row) {
      try {
        const r = await locCleanDetail(row.id)
        this.cleanDetail = r.data || r
        this.cleanDetailVisible = true
      } catch (e) { /* ignore */ }
    },
    // ---------- 货主调拨 ----------
    async loadOwnerTransfer () {
      this.loading = true
      try {
        const r = await ownerTransferPage({ pageNum: 1, pageSize: 50, transferNo: this.otQ.transferNo || undefined })
        this.ownerRows = (r.data || r).records || []
      } finally { this.loading = false }
    },
    resetOwnerTransfer () { this.otQ = { transferNo: '' }; this.loadOwnerTransfer() },
    openOwnerTransfer () {
      this.ownerForm = {
        warehouseId: '', locationId: '', skuId: '', batchNo: '', qty: 1,
        ownerId: (this.meta.owners[0] && this.meta.owners[0].id) || '',
        toOwnerId: (this.meta.owners[1] && this.meta.owners[1].id) || '', remark: ''
      }
      this.ownerVisible = true
    },
    async submitOwnerTransfer () {
      const f = this.ownerForm
      if (!f.warehouseId || !f.locationId || !f.skuId || !f.ownerId || !f.toOwnerId) {
        this.$message.warning('请完整选择仓库 / 库位 / SKU / 调出与调入货主')
        return
      }
      this.submitting = true
      try {
        const r = await ownerTransferCreate(f)
        const d = r.data || r
        this.$message.success(`货主调拨已完成：${d.transferNo || ''}`)
        this.ownerVisible = false
        this.loadOwnerTransfer()
      } catch (e) { /* ignore */ } finally { this.submitting = false }
    },
    // ---------- 拣货合并 ----------
    async loadCandidates () {
      this.loading = true
      try {
        const q = {}
        Object.keys(this.pmCandQ).forEach(k => { if (this.pmCandQ[k] !== '' && this.pmCandQ[k] != null) q[k] = this.pmCandQ[k] })
        const r = await pickMergeCandidates(q)
        this.candidateGroups = (r.data || r).groups || []
      } finally { this.loading = false }
    },
    async createMerge (row) {
      if (!this.pmCandQ.warehouseId) { this.$message.warning('请先在候选查询中选择仓库'); return }
      try { await this.$confirm(`按条件生成合并单：${row.taskCount} 张任务，待拣合计 ${row.totalQty}？`, '生成合并单', { type: 'warning' }) } catch (e) { return }
      try {
        const r = await pickMergeCreate({
          warehouseId: this.pmCandQ.warehouseId, locationId: row.locationId, batchNo: row.batchNo, skuId: row.skuId
        })
        const d = r.data || r
        this.$message.success(`合并单已生成：${d.mergeNo || ''}`)
        this.loadCandidates()
        this.loadMerge()
      } catch (e) { /* ignore */ }
    },
    async loadMerge () {
      this.loading = true
      try {
        const r = await pickMergePage({ pageNum: 1, pageSize: 50, status: this.pmQ.status || undefined, mergeNo: this.pmQ.mergeNo || undefined })
        this.mergeRows = (r.data || r).records || []
      } finally { this.loading = false }
    },
    resetMerge () { this.pmQ = { status: '', mergeNo: '' }; this.loadMerge() },
    async finishMerge (row) {
      try { await this.$confirm(`确认完成合并单 ${row.mergeNo}？源拣货任务需全部为 DONE。`, '完成合并', { type: 'warning' }) } catch (e) { return }
      try {
        await pickMergeFinish(row.mergeNo)
        this.$message.success('合并单已完成')
        this.loadMerge()
      } catch (e) { /* ignore */ }
    },
    async cancelMerge (row) {
      let reason = ''
      try { const res = await this.$prompt(`取消合并单 ${row.mergeNo}，请填写原因（可留空）`, '取消合并', { inputPlaceholder: '取消原因' }); reason = (res && res.value) || '' } catch (e) { return }
      try {
        await pickMergeCancel({ mergeNo: row.mergeNo, reason })
        this.$message.success('合并单已取消')
        this.loadMerge()
      } catch (e) { /* ignore */ }
    }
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
</style>
