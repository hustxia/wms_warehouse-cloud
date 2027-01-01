<template>
  <div class="v32-page">
    <div class="v32-head">
      <div>
        <h2>运营报表与统一导出</h2>
        <p>7 张只读报表，数据与明细同源；导出走同端点同条件的 /export（UTF-8 BOM，≤10000 行，超限提示）（F-11）</p>
      </div>
      <div class="head-actions">
        <el-input v-model="common.warehouseId" size="small" clearable placeholder="仓库ID（可空=全部）" style="width: 170px" @change="load" />
        <el-button size="small" icon="el-icon-refresh" :loading="loading" @click="load">查询</el-button>
        <el-button size="small" type="primary" icon="el-icon-download" @click="exportCsv">导出 CSV</el-button>
      </div>
    </div>

    <el-tabs v-model="tab" type="card" @tab-click="load">
      <!-- 库位利用率 -->
      <el-tab-pane label="库位利用率" name="loc">
        <div class="caliber">{{ data.caliber }}</div>
        <div class="chips" v-if="data.summary">
          <el-tag size="mini">库位 {{ data.summary.locationCount }}</el-tag>
          <el-tag size="mini" type="success">在用 {{ data.summary.usedCount }}</el-tag>
          <el-tag size="mini" type="info">空闲 {{ data.summary.idleCount }}</el-tag>
          <el-tag size="mini" type="danger">满载 {{ data.summary.fullCount }}</el-tag>
          <el-tag size="mini" type="warning">平均利用率 {{ pct(data.summary.avgUtilizationRate) }}</el-tag>
          <el-tag size="mini" type="info">容量未配置 {{ data.noCapacityCount || 0 }}</el-tag>
        </div>
        <el-table :data="data.rows || []" size="mini" border v-loading="loading" max-height="460">
          <el-table-column prop="locationCode" label="库位编码" min-width="120" />
          <el-table-column prop="warehouseId" label="仓库" width="80" />
          <el-table-column prop="locationTypeLabel" label="类型" width="90" />
          <el-table-column prop="maxCapacity" label="最大容量" width="100" />
          <el-table-column prop="onHand" label="在库量" width="100" />
          <el-table-column prop="available" label="可用量" width="100" />
          <el-table-column label="利用率" width="180">
            <template slot-scope="{ row }">
              <el-progress :percentage="pctNum(row.utilizationRate)" :stroke-width="10" :color="row.status === 'FULL' ? '#e1251b' : '#4d7cfe'" />
            </template>
          </el-table-column>
          <el-table-column prop="skuCount" label="SKU数" width="80" />
          <el-table-column prop="statusLabel" label="状态" width="90" />
        </el-table>
      </el-tab-pane>

      <!-- 库区利用率（V3.3 F-05） -->
      <el-tab-pane label="库区利用率" name="zone">
        <div class="caliber">{{ data.caliber }}</div>
        <div class="chips" v-if="data.summary">
          <el-tag size="mini">库区 {{ data.summary.zoneCount }}</el-tag>
          <el-tag size="mini">库位 {{ data.summary.locationCount }}</el-tag>
          <el-tag size="mini" type="success">在用 {{ data.summary.usedCount }}</el-tag>
          <el-tag size="mini" type="info">空闲 {{ data.summary.idleCount }}</el-tag>
          <el-tag size="mini" type="danger">满载 {{ data.summary.fullCount }}</el-tag>
          <el-tag size="mini" type="warning">容量未配置 {{ data.summary.noCapacityCount }}</el-tag>
          <el-tag size="mini">容量合计 {{ data.summary.capacitySum }}</el-tag>
          <el-tag size="mini">在库合计 {{ data.summary.onHandSum }}</el-tag>
          <el-tag size="mini" type="warning">库区平均利用率 {{ pct(data.summary.avgUtilizationRate) }}</el-tag>
        </div>
        <el-table :data="data.zoneSummary || []" size="mini" border v-loading="loading" max-height="460">
          <el-table-column prop="zoneCode" label="库区编码" min-width="120" />
          <el-table-column prop="zoneName" label="库区名称" min-width="130" />
          <el-table-column prop="locationCount" label="库位数" width="80" />
          <el-table-column prop="usedCount" label="使用数" width="80" />
          <el-table-column prop="fullCount" label="满库数" width="80" />
          <el-table-column prop="idleCount" label="空库数" width="80" />
          <el-table-column prop="noCapacityCount" label="未配容量" width="90" />
          <el-table-column prop="capacitySum" label="容量合计" width="100" />
          <el-table-column prop="onHandSum" label="在库合计" width="100" />
          <el-table-column label="利用率" width="180">
            <template slot-scope="{ row }">
              <el-progress :percentage="pctNum(row.utilizationRate)" :stroke-width="10" />
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- 缺货报表 -->
      <el-tab-pane label="缺货报表" name="shortage">
        <div class="caliber">{{ data.caliber }}</div>
        <div class="chips" v-if="data.summary">
          <el-tag size="mini" type="danger">缺货 SKU×仓 {{ data.summary.shortageSkuCount }} 项</el-tag>
          <el-tag size="mini" type="warning">缺口合计 {{ data.summary.totalShortageQty }}</el-tag>
        </div>
        <el-table :data="data.rows || []" size="mini" border v-loading="loading" max-height="460">
          <el-table-column prop="warehouseId" label="仓库" width="80" />
          <el-table-column prop="skuCode" label="SKU编码" min-width="130" />
          <el-table-column prop="skuName" label="SKU名称" min-width="130" />
          <el-table-column prop="orderCount" label="涉及订单" width="90" />
          <el-table-column prop="demandQty" label="需求量" width="100" />
          <el-table-column prop="availableQty" label="可用量" width="100" />
          <el-table-column prop="shortageQty" label="缺口量" width="100">
            <template slot-scope="{ row }"><b style="color: #e1251b">{{ row.shortageQty }}</b></template>
          </el-table-column>
          <el-table-column label="缺口率" width="100">
            <template slot-scope="{ row }">{{ pct(row.shortageRate) }}</template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- 异常报表 -->
      <el-tab-pane label="异常报表" name="exception">
        <div class="filter">
          <el-date-picker v-model="common.from" size="mini" type="date" value-format="yyyy-MM-dd" placeholder="开始日期" style="width: 140px" />
          <el-date-picker v-model="common.to" size="mini" type="date" value-format="yyyy-MM-dd" placeholder="结束日期" style="width: 140px" />
          <el-button size="mini" @click="load">按日期查询</el-button>
        </div>
        <div class="caliber">{{ data.caliber }}</div>
        <div class="chips" v-if="data.summary">
          <el-tag size="mini">总数 {{ data.summary.total }}</el-tag>
          <el-tag size="mini" type="danger">未处理 {{ data.summary.openCount }}</el-tag>
          <el-tag size="mini" type="warning">处理中 {{ data.summary.handlingCount }}</el-tag>
          <el-tag size="mini" type="success">已关闭 {{ data.summary.closedCount }}</el-tag>
          <el-tag size="mini">关闭率 {{ pct(data.summary.closeRate) }}</el-tag>
          <el-tag size="mini">平均关闭 {{ data.summary.avgCloseHours }} 小时</el-tag>
        </div>
        <el-table :data="data.rows || []" size="mini" border v-loading="loading">
          <el-table-column prop="exceptionTypeLabel" label="异常类型" min-width="120" />
          <el-table-column prop="total" label="总数" />
          <el-table-column prop="openCount" label="未处理" />
          <el-table-column prop="handlingCount" label="处理中" />
          <el-table-column prop="closedCount" label="已关闭" />
          <el-table-column prop="urgentOpenCount" label="加急未关闭" />
          <el-table-column prop="avgCloseHours" label="平均关闭时长(h)" />
        </el-table>
      </el-tab-pane>

      <!-- 盘点报表 -->
      <el-tab-pane label="盘点报表" name="stocktake">
        <div class="filter">
          <el-date-picker v-model="common.from" size="mini" type="date" value-format="yyyy-MM-dd" placeholder="开始日期" style="width: 140px" />
          <el-date-picker v-model="common.to" size="mini" type="date" value-format="yyyy-MM-dd" placeholder="结束日期" style="width: 140px" />
          <el-button size="mini" @click="load">按日期查询</el-button>
        </div>
        <div class="caliber">{{ data.caliber }}</div>
        <div class="chips" v-if="data.summary">
          <el-tag size="mini">盘点单 {{ data.summary.stocktakeCount }}</el-tag>
          <el-tag size="mini" type="success">已确认 {{ data.summary.confirmedCount }}</el-tag>
          <el-tag size="mini" type="success">盘盈 {{ data.summary.profitQty }}</el-tag>
          <el-tag size="mini" type="danger">盘亏 {{ data.summary.lossQty }}</el-tag>
          <el-tag size="mini">净差异 {{ data.summary.netDiffQty }}</el-tag>
        </div>
        <el-table :data="data.rows || []" size="mini" border v-loading="loading" max-height="460">
          <el-table-column prop="stocktakeNo" label="盘点单号" min-width="140" />
          <el-table-column prop="warehouseId" label="仓库" width="80" />
          <el-table-column prop="stocktakeTypeLabel" label="类型" width="100" />
          <el-table-column prop="statusLabel" label="状态" width="110" />
          <el-table-column prop="itemCount" label="明细" width="70" />
          <el-table-column prop="countedCount" label="已录数" width="80" />
          <el-table-column prop="systemQty" label="账面" width="90" />
          <el-table-column prop="countedQty" label="实盘" width="90" />
          <el-table-column prop="profitQty" label="盘盈" width="80" />
          <el-table-column prop="lossQty" label="盘亏" width="80" />
          <el-table-column prop="confirmedAt" label="确认时间" width="150" />
        </el-table>
      </el-tab-pane>

      <!-- 人员绩效 -->
      <el-tab-pane label="人员绩效" name="perf">
        <div class="caliber">{{ data.caliber }}</div>
        <div class="chips" v-if="data.summary">
          <el-tag size="mini">作业员 {{ data.summary.personCount }} 人</el-tag>
          <el-tag size="mini">任务 {{ data.summary.totalTasks }} 条</el-tag>
          <el-tag size="mini" type="success">完成 {{ data.summary.totalDone }} 条</el-tag>
          <el-tag size="mini" type="warning">完成率 {{ pct(data.summary.completionRate) }}</el-tag>
        </div>
        <el-table :data="data.rows || []" size="mini" border v-loading="loading">
          <el-table-column prop="username" label="作业员" />
          <el-table-column prop="taskCount" label="任务数" />
          <el-table-column prop="doneCount" label="完成数" />
          <el-table-column prop="doingCount" label="进行中" />
          <el-table-column prop="poolCount" label="待抢" />
          <el-table-column label="完成率"><template slot-scope="{ row }">{{ pct(row.completionRate) }}</template></el-table-column>
          <el-table-column prop="totalQty" label="任务总量" />
          <el-table-column prop="avgFinishMinutes" label="平均完成(分钟)" />
          <el-table-column prop="errorCount" label="异常差错数" />
        </el-table>
      </el-tab-pane>

      <!-- 拣货效率 -->
      <el-tab-pane label="拣货效率" name="pick">
        <div class="filter">
          <el-input v-model="common.days" size="mini" placeholder="最近天数(默认7)" style="width: 140px" @change="load" />
        </div>
        <div class="caliber">{{ data.caliber }}</div>
        <div class="chips" v-if="data.summary">
          <el-tag size="mini">任务 {{ data.summary.totalTasks }} 条</el-tag>
          <el-tag size="mini">拣货量 {{ data.summary.totalPickedQty }}</el-tag>
          <el-tag size="mini" type="warning">总工时 {{ data.summary.totalHours }} h</el-tag>
          <el-tag size="mini" type="success">每小时拣货 {{ data.summary.qtyPerHour }}</el-tag>
        </div>
        <el-table :data="data.rows || []" size="mini" border v-loading="loading">
          <el-table-column prop="statDate" label="日期" width="120" />
          <el-table-column prop="taskCount" label="任务数" />
          <el-table-column prop="doneCount" label="完成数" />
          <el-table-column prop="taskQty" label="任务量" />
          <el-table-column prop="pickedQty" label="已拣量" />
          <el-table-column label="完成率"><template slot-scope="{ row }">{{ pct(row.pickRate) }}</template></el-table-column>
          <el-table-column prop="avgPickMinutes" label="平均拣货(分钟)" />
          <el-table-column prop="qtyPerHour" label="每小时拣货量" />
        </el-table>
      </el-tab-pane>

      <!-- 履约概览 -->
      <el-tab-pane label="履约概览" name="fulfill">
        <div class="caliber">{{ data.caliber }}</div>
        <div class="chips" v-if="data.summary">
          <el-tag size="mini">总单数 {{ data.summary.totalOrders }}</el-tag>
          <el-tag size="mini" type="success">已发运 {{ data.summary.shippedOrders }}</el-tag>
          <el-tag size="mini" type="warning">进行中 {{ data.summary.inProgressOrders }}</el-tag>
          <el-tag size="mini">发运率 {{ pct(data.summary.shipRate) }}</el-tag>
          <el-tag size="mini">数量履约率 {{ pct(data.summary.fulfillmentRate) }}</el-tag>
          <el-tag size="mini">平均履约 {{ data.summary.avgFulfillHours }} h</el-tag>
        </div>
        <el-table :data="data.rows || []" size="mini" border v-loading="loading">
          <el-table-column prop="status" label="订单状态" width="130" />
          <el-table-column prop="orderCount" label="订单数" />
          <el-table-column prop="orderQty" label="订单数量" />
          <el-table-column prop="pickedQty" label="已拣数量" />
          <el-table-column prop="shippedQty" label="已发数量" />
        </el-table>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script>
import {
  reportLocationUtilization, reportShortage, reportException, reportStocktake,
  reportPerformance, reportPickEfficiency, reportFulfillment, downloadCsv
} from '@/api/wms_v32'
import { reportLocationUtilizationZone } from '@/api/wms_v33'

const META = {
  loc: { fn: reportLocationUtilization, path: '/wms_inventory/reports/location-utilization', exportPath: '/wms_inventory/reports/location-utilization/export', file: '库位利用率' },
  zone: { fn: reportLocationUtilizationZone, path: '/wms_inventory/reports/location-utilization/zone', exportPath: '/wms_inventory/reports/location-utilization/export', dimension: 'zone', file: '库区利用率' },
  shortage: { fn: reportShortage, path: '/wms_inventory/reports/shortage', file: '缺货报表' },
  exception: { fn: reportException, path: '/wms_inventory/reports/exception', file: '异常报表', dated: true },
  stocktake: { fn: reportStocktake, path: '/wms_inventory/reports/stocktake', file: '盘点报表', dated: true },
  perf: { fn: reportPerformance, path: '/pda/reports/performance', file: '人员绩效' },
  pick: { fn: reportPickEfficiency, path: '/pda/reports/pick-efficiency', file: '拣货效率', days: true },
  fulfill: { fn: reportFulfillment, path: '/wms_outbound_order/reports/fulfillment', file: '履约概览' }
}

export default {
  name: 'V32Reports',
  data () {
    return {
      tab: 'loc',
      loading: false,
      common: { warehouseId: '', from: '', to: '', days: '' },
      data: {}
    }
  },
  mounted () { this.load() },
  methods: {
    params () {
      const p = {}
      const m = META[this.tab]
      if (this.common.warehouseId !== '') p.warehouseId = this.common.warehouseId
      if (m.dated) {
        if (this.common.from) p.from = this.common.from
        if (this.common.to) p.to = this.common.to
      }
      if (m.days && this.common.days !== '') p.days = this.common.days
      return p
    },
    async load () {
      this.loading = true
      try {
        const res = await META[this.tab].fn(this.params())
        this.data = res.data || {}
      } finally { this.loading = false }
    },
    async exportCsv () {
      const m = META[this.tab]
      const p = this.params()
      if (m.dimension) p.dimension = m.dimension
      try {
        await downloadCsv(m.exportPath || (m.path + '/export'), p, m.file)
      } catch (e) { /* 拦截器已提示 */ }
    },
    pct (r) {
      const n = Number(r || 0) * 100
      return (Math.round(n * 10) / 10) + '%'
    },
    pctNum (r) {
      // el-progress 只接受 0~100 的 Number；pct() 返回带 % 的字符串会触发 prop 校验告警
      const n = Number(r || 0) * 100
      return Math.max(0, Math.min(100, Math.round(n * 10) / 10))
    }
  }
}
</script>

<style scoped>
.v32-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v32-head { display: flex; justify-content: space-between; align-items: flex-end; margin-bottom: 10px; flex-wrap: wrap; gap: 10px; }
.v32-head h2 { margin: 0; font-size: 20px; color: #1f2a44; }
.v32-head p { margin: 4px 0 0; font-size: 12px; color: #8792a8; }
.head-actions { display: flex; gap: 8px; align-items: center; }
.filter { display: flex; gap: 8px; align-items: center; margin-bottom: 8px; flex-wrap: wrap; }
.caliber { font-size: 12px; color: #8792a8; background: #fff; border-left: 3px solid var(--app-primary); padding: 6px 10px; border-radius: 4px; margin-bottom: 8px; }
.chips { display: flex; gap: 6px; flex-wrap: wrap; margin-bottom: 10px; }
</style>
