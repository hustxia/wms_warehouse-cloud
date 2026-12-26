<template>
  <div class="inv-panel-wrap">
    <div class="inv-panel">
      <div class="inv-eq">
        <span class="eq-icon">Σ</span>
        <span>库存恒等式：<b>在库数量 = 已分配 + 锁定 + 可用数量</b></span>
        <span class="eq-sub">分配 / 锁定只改占用，不改在库；只有上架、拣货、盘点调整才会动在库量，且每笔都写流水。</span>
      </div>
      <div class="inv-actions">
        <el-button size="small" icon="el-icon-refresh" @click="$emit('refresh')">刷新</el-button>
        <el-button size="small" icon="el-icon-warning-outline" @click="openExpiry">效期预警</el-button>
        <el-button size="small" icon="el-icon-data-analysis" @click="openReport">经营报表</el-button>
        <el-button size="small" icon="el-icon-tickets" @click="goTxn">查看库存流水</el-button>
      </div>
    </div>

    <!-- V1.1 F-02：并发验收结果。数据来自 e2e 写出的报告文件，页面不自行推导 -->
    <div class="inv-verify" v-if="report">
      <span class="verify-badge" :class="report.passed ? 'ok' : 'bad'">
        {{ report.passed ? '并发验收通过' : '并发验收未通过' }}
      </span>
      <span v-if="report.concurrent.scenario100">
        100 并发：成功 {{ report.concurrent.scenario100.succeeded }} /
        拒绝 {{ report.concurrent.scenario100.rejected }} /
        流水 {{ report.concurrent.scenario100.txns }}
      </span>
      <span v-if="report.concurrent.scenario150">
        150 并发：成功 {{ report.concurrent.scenario150.succeeded }} /
        拒绝 {{ report.concurrent.scenario150.rejected }} /
        流水 {{ report.concurrent.scenario150.txns }} / 无负数
      </span>
      <span class="verify-time">{{ report.generatedAt }}</span>
    </div>
    <div class="inv-verify muted" v-else>
      并发验收报告尚未生成 —— 在 cloud 工程执行 <code>bash scripts/verify.sh</code>，本页读取真实结果（不自行推导）
    </div>

    <!-- V1.2 F-05：效期预警 -->
    <el-dialog title="效期预警 · 临期与已过期批次" :visible.sync="expiryVisible" width="820px" append-to-body>
      <div class="dlg-bar">
        <span>预警天数</span>
        <el-input-number v-model="expiryDays" size="mini" :min="1" :max="365" controls-position="right"
                         style="width: 110px" @change="loadExpiry" />
        <span class="dlg-tip">按 expiry_date 查询，数据来自库存表；已过期标红，不自动冻结。</span>
      </div>
      <el-table :data="expiryRows" size="mini" border v-loading="expiryLoading" max-height="360">
        <el-table-column prop="skuId" label="SKU" width="90" />
        <el-table-column prop="locationId" label="库位" width="90" />
        <el-table-column prop="batchNo" label="批次" min-width="130">
          <template slot-scope="{ row }">{{ row.batchNo || '不管理批次' }}</template>
        </el-table-column>
        <el-table-column prop="expiryDate" label="效期" width="110" />
        <el-table-column prop="daysLeft" label="剩余天数" width="90" align="right" />
        <el-table-column label="状态" width="90" align="center">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="row.status === 'EXPIRED' ? 'danger' : 'warning'">
              {{ row.status === 'EXPIRED' ? '已过期' : '临期' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="qtyOnHand" label="在库" width="90" align="right" />
        <el-table-column prop="available" label="可用" width="90" align="right" />
      </el-table>
      <div class="dlg-sum">共 <b>{{ expiryRows.length }}</b> 条预警记录</div>
    </el-dialog>

    <!-- V1.2 F-03：只读经营报表 -->
    <el-dialog title="经营报表 · 从流水聚合（与对账同源）" :visible.sync="reportVisible" width="900px" append-to-body>
      <el-tabs v-model="reportTab" @tab-click="loadReportTab">
        <el-tab-pane label="收发存汇总" name="summary">
          <el-table :data="summaryRows" size="mini" border v-loading="reportLoading" max-height="360"
                    empty-text="当前区间无流水（口径为流水聚合，跑一笔出入库后即有数据）">
            <el-table-column prop="warehouseId" label="仓库" width="100" />
            <el-table-column prop="skuId" label="SKU" width="110" />
            <el-table-column prop="inQty" label="期间入库" width="110" align="right" />
            <el-table-column prop="outQty" label="期间出库" width="110" align="right" />
            <el-table-column prop="netQty" label="净变动" width="110" align="right" />
            <el-table-column prop="onHand" label="当前在库" width="110" align="right" />
            <el-table-column prop="txnCount" label="流水条数" width="100" align="right" />
          </el-table>
          <div class="dlg-sum">{{ summaryCaliber }}</div>
        </el-tab-pane>
        <el-tab-pane label="库龄分析" name="aging">
          <el-table :data="agingRows" size="mini" border v-loading="reportLoading">
            <el-table-column prop="bucket" label="库龄区间" min-width="140" />
            <el-table-column prop="qty" label="在库数量" width="140" align="right" />
            <el-table-column prop="skuCount" label="记录数" width="120" align="right" />
          </el-table>
        </el-tab-pane>
        <el-tab-pane label="周转率" name="turnover">
          <el-table :data="turnoverRows" size="mini" border v-loading="reportLoading" max-height="360">
            <el-table-column prop="skuId" label="SKU" width="120" />
            <el-table-column prop="outQty" label="期间出库" width="130" align="right" />
            <el-table-column prop="onHand" label="当前在库" width="130" align="right" />
            <el-table-column prop="turnoverRate" label="周转率" width="130" align="right" />
          </el-table>
        </el-tab-pane>
        <el-tab-pane label="呆滞料" name="slow">
          <el-table :data="slowRows" size="mini" border v-loading="reportLoading">
            <el-table-column prop="skuId" label="SKU" width="140" />
            <el-table-column prop="onHand" label="当前在库" width="140" align="right" />
            <el-table-column prop="idleDays" label="无出库天数" width="140" align="right" />
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-dialog>
  </div>
</template>

<script>
import {
  expiryAlerts, reportSummary, reportAging, reportTurnover, reportSlowMoving
} from '@/api/wms_biz'

export default {
  name: 'BizInventoryPanel',
  data() {
    return {
      report: null,
      expiryVisible: false, expiryDays: 30, expiryRows: [], expiryLoading: false,
      reportVisible: false, reportTab: 'summary', reportLoading: false,
      summaryRows: [], summaryCaliber: '', agingRows: [], turnoverRows: [], slowRows: []
    }
  },
  created() {
    this.loadReport()
  },
  methods: {
    goTxn() {
      this.$router.push('/wms_warehouse/stock/wms_inventory_txn/list')
    },
    async loadReport() {
      // public/wms-verify-report.json 由 verify.sh 调用 e2e 时生成；
      // 本地开发没跑过门禁时 404 属正常，静默降级为提示文案，不弹错误。
      try {
        const res = await fetch('/wms-verify-report.json?ts=' + Date.now())
        if (!res.ok) return
        const data = await res.json()
        if (data && data.concurrent) this.report = data
      } catch (e) { /* 未生成报告 */ }
    },
    async openExpiry() {
      this.expiryVisible = true
      await this.loadExpiry()
    },
    async loadExpiry() {
      this.expiryLoading = true
      try {
        const res = await expiryAlerts({ days: this.expiryDays })
        this.expiryRows = (res.data && res.data.rows) || []
      } finally {
        this.expiryLoading = false
      }
    },
    async openReport() {
      this.reportVisible = true
      await this.loadReportTab()
    },
    async loadReportTab() {
      this.reportLoading = true
      try {
        if (this.reportTab === 'summary') {
          const res = await reportSummary({})
          this.summaryRows = (res.data && res.data.rows) || []
          this.summaryCaliber = (res.data && res.data.caliber) || ''
        } else if (this.reportTab === 'aging') {
          const res = await reportAging({})
          this.agingRows = (res.data && res.data.buckets) || []
        } else if (this.reportTab === 'turnover') {
          const res = await reportTurnover({ days: 30 })
          this.turnoverRows = (res.data && res.data.rows) || []
        } else {
          const res = await reportSlowMoving({ days: 90 })
          this.slowRows = (res.data && res.data.rows) || []
        }
      } finally {
        this.reportLoading = false
      }
    }
  }
}
</script>

<style scoped>
.inv-panel-wrap { margin-bottom: 16px; }
.inv-panel {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 12px 16px;
  background: #fff;
  border: 1px solid #f0f2f7;
  border-left: 3px solid #e1251b;
  border-radius: 8px;
  box-shadow: 0 1px 2px rgba(16, 24, 40, .04);
}
.inv-eq { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; font-size: 13px; color: #374151; }
.inv-eq b { color: #e1251b; font-weight: 600; }
.eq-icon {
  width: 22px; height: 22px; border-radius: 50%; background: #fdecea; color: #e1251b;
  display: inline-flex; align-items: center; justify-content: center; font-weight: 600; font-size: 13px;
}
.eq-sub { color: #9aa3b5; font-size: 12px; }
.inv-actions { flex: 0 0 auto; }
.inv-verify {
  display: flex; align-items: center; flex-wrap: wrap; gap: 12px;
  margin-top: 8px; padding: 8px 14px;
  background: #fff; border: 1px solid #eef1f6; border-radius: 8px;
  font-size: 12px; color: #4b5563;
}
.inv-verify.muted { color: #9aa3b5; }
.inv-verify code { background: #f3f4f6; padding: 1px 5px; border-radius: 4px; }
.verify-badge { padding: 2px 8px; border-radius: 10px; font-weight: 600; }
.verify-badge.ok { background: #e8f5e9; color: #1b7f3a; }
.verify-badge.bad { background: #fdecea; color: #c62828; }
.verify-time { margin-left: auto; color: #9aa3b5; }
.dlg-bar { display: flex; align-items: center; gap: 10px; margin-bottom: 10px; font-size: 13px; }
.dlg-tip { color: #8a94a6; font-size: 12px; }
.dlg-sum { margin-top: 8px; font-size: 12px; color: #6b7280; }
</style>
