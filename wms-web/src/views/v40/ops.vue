<template>
  <div class="v32-page">
    <div class="v32-head">
      <div>
        <h2>V4.0 建议、质检与消息补偿</h2>
        <p>上架/补货只给建议由人确认（F-06）；质检冻结走库存唯一入口（F-09）；outbox 退避重试与死信重放（F-02）；PDA 离线补传幂等（F-03）</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <div class="sub-head"><span>上架 / 补货建议（不自动执行库存搬迁）</span></div>
      <el-form :inline="true" size="small">
        <el-form-item label="货主"><el-input v-model="advice.ownerId" style="width: 100px" /></el-form-item>
        <el-form-item label="仓库"><el-input v-model="advice.warehouseId" style="width: 100px" /></el-form-item>
        <el-form-item label="SKU"><el-input v-model="advice.skuId" style="width: 100px" /></el-form-item>
        <el-form-item label="数量"><el-input v-model="advice.qty" style="width: 90px" /></el-form-item>
        <el-form-item><el-button type="primary" @click="doAdvice">生成建议</el-button></el-form-item>
      </el-form>
      <el-table :data="adviceRows" size="mini" border>
        <el-table-column prop="adviceNo" label="建议单号" min-width="180" />
        <el-table-column prop="adviceType" label="类型" width="110" />
        <el-table-column prop="suggestedLocationId" label="建议库位" width="110" />
        <el-table-column prop="actualLocationId" label="实际库位" width="110" />
        <el-table-column prop="overrideReason" label="覆盖原因" min-width="150" />
        <el-table-column prop="status" label="状态" width="110" />
        <el-table-column label="操作" width="140">
          <template slot-scope="{ row }">
            <el-button size="mini" :disabled="row.status !== 'SUGGESTED'" @click="doAdviceConfirm(row)">人工确认</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card shadow="never" class="box" style="margin-top: 12px">
      <div class="sub-head">
        <span>质检 / 批次冻结 / 临期锁定</span>
        <el-button size="mini" @click="doExpiryLock">临期自动锁定</el-button>
      </div>
      <el-form :inline="true" size="small">
        <el-form-item label="货主"><el-input v-model="qc.ownerId" style="width: 100px" /></el-form-item>
        <el-form-item label="仓库"><el-input v-model="qc.warehouseId" style="width: 100px" /></el-form-item>
        <el-form-item label="SKU"><el-input v-model="qc.skuId" style="width: 100px" /></el-form-item>
        <el-form-item label="批次"><el-input v-model="qc.batchNo" style="width: 130px" /></el-form-item>
        <el-form-item label="类型">
          <el-select v-model="qc.holdType" style="width: 130px">
            <el-option label="质检不合格" value="QC_FAIL" />
            <el-option label="批次冻结" value="BATCH_FREEZE" />
            <el-option label="临期锁定" value="EXPIRY" />
          </el-select>
        </el-form-item>
        <el-form-item><el-button type="primary" @click="doQcHold">登记冻结</el-button></el-form-item>
      </el-form>
      <el-table :data="qcRows" size="mini" border>
        <el-table-column prop="holdNo" label="管控单号" min-width="190" />
        <el-table-column prop="holdType" label="类型" width="120" />
        <el-table-column prop="batchNo" label="批次" width="130" />
        <el-table-column prop="lockedQty" label="锁定量" width="100" />
        <el-table-column prop="status" label="状态" width="100" />
        <el-table-column prop="approveStatus" label="审批" width="100" />
        <el-table-column label="操作" width="140">
          <template slot-scope="{ row }">
            <el-button size="mini" :disabled="row.approveStatus !== 'PENDING'" @click="doQcApprove(row)">批准解冻</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card shadow="never" class="box" style="margin-top: 12px">
      <div class="sub-head">
        <span>本地消息表(outbox) 与死信补偿</span>
        <el-button size="mini" type="primary" @click="doCompensate">执行补偿</el-button>
      </div>
      <el-form :inline="true" size="small">
        <el-form-item label="货主"><el-input v-model="msg.ownerId" style="width: 100px" /></el-form-item>
        <el-form-item label="事件"><el-input v-model="msg.eventType" style="width: 150px" /></el-form-item>
        <el-form-item label="业务键"><el-input v-model="msg.bizKey" style="width: 170px" /></el-form-item>
        <el-form-item><el-button @click="doEnqueue">入队消息</el-button></el-form-item>
      </el-form>
      <el-table :data="outboxRows" size="mini" border>
        <el-table-column prop="message_no" label="消息号" min-width="180" />
        <el-table-column prop="event_type" label="事件" width="150" />
        <el-table-column prop="biz_key" label="业务键" min-width="160" />
        <el-table-column prop="status" label="状态" width="100" />
        <el-table-column prop="attempt" label="重试次数" width="90" />
        <el-table-column prop="last_error" label="最近错误" min-width="180" show-overflow-tooltip />
      </el-table>
      <div class="sub-head" style="margin-top: 10px"><span>死信队列（人工修正后按原幂等键重放）</span></div>
      <el-table :data="deadRows" size="mini" border>
        <el-table-column prop="source" label="来源" width="120" />
        <el-table-column prop="biz_key" label="业务键" min-width="180" />
        <el-table-column prop="error_msg" label="失败原因" min-width="200" show-overflow-tooltip />
        <el-table-column prop="status" label="状态" width="100" />
        <el-table-column label="操作" width="120">
          <template slot-scope="{ row }">
            <el-button size="mini" :disabled="row.status !== 'OPEN'" @click="doDeadReplay(row.id)">重放</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script>
import { adviceGenerate, advicePage, adviceConfirm, qcHold, qcApprove, qcExpiryLock, qcPage,
  outboxEnqueue, outboxPage, outboxCompensate, deadLetterPage, deadLetterReplay } from '@/api/wms_v40'
export default {
  name: 'V40Ops',
  data () {
    return {
      advice: { ownerId: '2001', warehouseId: '1001', skuId: '1001', qty: '10' },
      adviceRows: [],
      qc: { ownerId: '2001', warehouseId: '1001', skuId: '1001', batchNo: '', holdType: 'QC_FAIL' },
      qcRows: [],
      msg: { ownerId: '2001', eventType: 'V4_DEMO_EVENT', bizKey: '' },
      outboxRows: [], deadRows: []
    }
  },
  mounted () { this.load() },
  methods: {
    async load () {
      const [ar, qr, or, dr] = await Promise.all([
        advicePage({}), qcPage({}), outboxPage({}), deadLetterPage({})
      ])
      this.adviceRows = (ar.data || ar).records || []
      this.qcRows = (qr.data || qr).records || []
      this.outboxRows = (or.data || or).records || []
      this.deadRows = (dr.data || dr).records || []
    },
    async doAdvice () { await adviceGenerate(this.advice); this.$message.success('建议已生成（未改动库存）'); this.load() },
    async doAdviceConfirm (row) {
      await adviceConfirm(row.id, {})
      this.$message.success('已人工确认')
      this.load()
    },
    async doQcHold () { await qcHold(this.qc); this.load() },
    async doQcApprove (row) { await qcApprove(row.id, { approved: true }); this.load() },
    async doExpiryLock () { const r = await qcExpiryLock({ days: 30 }); const d = r.data || r; this.$message.info(`扫描 ${d.scanned} 行，新建 ${d.created} 条`); this.load() },
    async doEnqueue () { await outboxEnqueue({ ...this.msg, payload: {} }); this.load() },
    async doCompensate () { const r = await outboxCompensate({}); const d = r.data || r; this.$message.info(`补偿 ${d.scanned} 条：成功 ${d.sent} / 退避 ${d.retried} / 死信 ${d.dead}`); this.load() },
    async doDeadReplay (id) { await deadLetterReplay(id); this.load() }
  }
}
</script>

<style scoped>
.sub-head { display: flex; justify-content: space-between; align-items: center; font-weight: 600; margin-bottom: 8px; }
</style>
