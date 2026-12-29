<template>
  <div class="pda-shell">
    <div class="pda-top">
      <div class="pda-top-row">
        <div class="pda-brand">织仓 PDA<small>WAREHOUSE HANDHELD</small></div>
        <div class="pda-who">{{ username }} · 在线</div>
      </div>
      <div class="pda-tabs">
        <div v-for="t in tabs" :key="t.key" class="pda-tab" :class="{ on: activeTab === t.key }"
             @click="activeTab = t.key">{{ t.label }}</div>
      </div>
    </div>

    <div class="pda-body">
      <!-- 扫码输入条：扫码枪回车即触发 -->
      <div class="pda-scan" v-if="activeTab !== 'tasks' && activeTab !== 'label' && activeTab !== 'stocktake'">
        <div class="pda-scan-label">
          <span>{{ scanPrompt }}</span>
          <span class="pda-ready">● 枪已就绪</span>
        </div>
        <input ref="scanInput" v-model="scanValue" class="pda-scan-input"
               placeholder="扫描条码后按回车" @keyup.enter.native="onScanEnter" />
        <div class="pda-scan-hint">USB / 蓝牙扫码枪模拟键盘输入，回车自动解析</div>
      </div>

      <!-- 任务池 -->
      <div v-if="activeTab === 'tasks'">
        <div class="pda-kicker"><span>待抢任务</span><b>{{ tasks.length }} 条</b></div>
        <div class="pda-row-actions">
          <button class="pda-btn ghost" @click="loadTasks">刷新</button>
          <button class="pda-btn ghost" @click="syncTasks">同步待作业</button>
          <button class="pda-btn ghost" @click="loadProgress">进度</button>
        </div>
        <div v-if="progressText" class="pda-alert ok">{{ progressText }}</div>
        <div v-for="t in tasks" :key="t.id" class="pda-task" :class="t.status === 'POOL' ? 'pool' : (t.status === 'DONE' ? 'done' : 'mine')">
          <div class="pda-task-head">
            <span class="pda-task-no">{{ t.poolNo }} · {{ t.taskType === 'PICK' ? '拣货' : '上架' }}</span>
            <span class="pda-pill" :class="t.status === 'POOL' ? 'pool' : (t.status === 'DONE' ? 'done' : 'mine')">
              {{ statusText(t.status) }}
            </span>
          </div>
          <div class="pda-task-meta">
            单据 <strong>{{ t.orderId }}</strong> · 库位 <strong>{{ t.locationId || '-' }}</strong><br>
            SKU {{ t.skuId || '-' }} · 批次 {{ t.batchNo || '-' }}
          </div>
          <div class="pda-task-foot">
            <span class="pda-qty">{{ t.taskQty }} 件</span>
            <button v-if="t.status === 'POOL'" class="pda-btn primary" @click="claimTask(t)">抢单开始</button>
            <button v-if="t.status === 'ASSIGNED'" class="pda-btn primary" @click="startTask(t)">去作业</button>
            <button v-if="t.status === 'ASSIGNED'" class="pda-btn ghost" @click="releaseTask(t)">释放</button>
          </div>
        </div>
      </div>

      <!-- 收货 / 上架 / 拣货 共用扫码作业表单 -->
      <div v-else-if="activeTab === 'receive' || activeTab === 'putaway' || activeTab === 'pick'">
        <div class="pda-kicker"><span>{{ tabTitle }}</span><b>requestId 幂等</b></div>
        <div class="pda-field"><label>单据 ID</label>
          <input v-model="form.orderId" type="number" class="pda-val" placeholder="入库单 / 出库单 ID" /></div>
        <div class="pda-field" v-if="activeTab === 'pick'"><label>拣货任务 ID</label>
          <input v-model="form.taskId" type="number" class="pda-val" placeholder="wms_pick_task.id" /></div>
        <div class="pda-field"><label>SKU 条码</label>
          <input v-model="form.skuBarcode" class="pda-val" placeholder="扫码或输入 6900000000011" /></div>
        <div class="pda-field"><label>库位码</label>
          <input v-model="form.locationCode" class="pda-val" placeholder="扫码或输入 A-01-01" /></div>
        <div class="pda-field"><label>批次号</label>
          <input v-model="form.batchNo" class="pda-val" placeholder="扫码或输入 B20280101" /></div>
        <div class="pda-field"><label>数量</label>
          <input v-model="form.qty" type="number" class="pda-val" placeholder="实收 / 上架 / 拣货数量" /></div>
        <div class="pda-alert" :class="verifyOk ? 'ok' : 'bad'" v-if="verifyMsg">
          <b>{{ verifyOk ? '四重校验通过' : '扫码拦截' }}</b>{{ verifyMsg }}
        </div>
        <div class="pda-row-actions">
          <button class="pda-btn ghost" @click="doVerify">扫码防错校验</button>
        </div>
        <button class="pda-submit" @click="doSubmit">{{ submitLabel }}</button>
      </div>

      <!-- 复核与发运 -->
      <div v-else-if="activeTab === 'check'">
        <div class="pda-kicker"><span>复核扫描</span><b>通过后允许发运</b></div>
        <div class="pda-field"><label>出库单 ID</label><input v-model="form.orderId" type="number" class="pda-val" /></div>
        <div class="pda-field"><label>复核明细（扫码行，JSON 数组）</label>
          <textarea v-model="scanLines" class="pda-val pda-textarea" rows="4"
                    placeholder='[{"skuBarcode":"6900000000011","batchNo":"B20280101","qty":8}]'></textarea></div>
        <button class="pda-submit" @click="doCheck">提交复核</button>
        <div class="pda-alert" :class="checkStatus === 'PASSED' ? 'ok' : 'bad'" v-if="checkMsg">
          <b>{{ checkStatus === 'PASSED' ? '复核通过' : '复核未通过' }}</b>{{ checkMsg }}
        </div>
        <div class="pda-kicker"><span>发运</span><b>需 PASSED 复核</b></div>
        <div class="pda-field"><label>承运商</label><input v-model="shipForm.carrier" class="pda-val" placeholder="如 顺丰" /></div>
        <div class="pda-field"><label>运单号</label><input v-model="shipForm.trackingNo" class="pda-val" placeholder="如 SF123456" /></div>
        <button class="pda-submit" @click="doShip">确认发运</button>
      </div>

      <!-- V3.2 F-10 盲盘录实盘：响应不返回账面数量 -->
      <div v-else-if="activeTab === 'stocktake'">
        <div class="pda-kicker"><span>盲盘录入</span><b>不显示账面量</b></div>
        <div class="pda-field"><label>盘点单 ID</label>
          <input v-model="stForm.stocktakeId" type="number" class="pda-val" placeholder="wms_stocktake_order.id" /></div>
        <div class="pda-field"><label>SKU 条码</label>
          <input v-model="stForm.skuBarcode" class="pda-val" placeholder="扫码或输入 6900000000011" /></div>
        <div class="pda-field"><label>库位码</label>
          <input v-model="stForm.locationCode" class="pda-val" placeholder="如 A-01-01" /></div>
        <div class="pda-field"><label>批次号</label>
          <input v-model="stForm.batchNo" class="pda-val" placeholder="如 B20280101" /></div>
        <div class="pda-field"><label>实盘数量</label>
          <input v-model="stForm.qty" type="number" class="pda-val" placeholder="盲盘只填实盘数" /></div>
        <button class="pda-submit" @click="doStocktake">提交实盘</button>
        <div v-if="stResult" class="pda-alert ok">
          <b>已录实盘 {{ stResult.countedQty }}</b>
          SKU {{ stResult.skuCode }} · 行 {{ stResult.itemId }} · 状态 {{ stResult.status }}
          <template v-if="stResult.blind"><br>盲盘响应已脱敏：不含账面/差异字段</template>
        </div>
      </div>

      <!-- 标签模板与打印 -->
      <div v-else-if="activeTab === 'label'">
        <div class="pda-kicker"><span>标签模板</span><b>HTML 打印</b></div>
        <div class="pda-field"><label>模板编码</label>
          <select v-model="labelCode" class="pda-val" @change="renderLabel">
            <option v-for="t in templates" :key="t.templateCode" :value="t.templateCode">{{ t.templateName }}</option>
          </select></div>
        <div class="pda-field"><label>标签字段（JSON）</label>
          <textarea v-model="labelFields" class="pda-val pda-textarea" rows="4" @change="renderLabel"></textarea></div>
        <button class="pda-btn ghost" @click="renderLabel">渲染标签</button>
        <div v-if="labelHtml" class="pda-label" v-html="labelHtml"></div>
        <button v-if="labelHtml" class="pda-submit" @click="printLabel">打印标签</button>
      </div>
    </div>

    <div class="pda-bottom">
      <div v-for="t in tabs" :key="t.key" :class="{ on: activeTab === t.key }" @click="activeTab = t.key">
        <span class="pda-ic">{{ t.icon }}</span>{{ t.short }}
      </div>
    </div>
  </div>
</template>

<script>
import { pdaStocktakeScan } from '@/api/wms_v32'
import {
  pdaScanVerify, pdaReceive, pdaPutaway, pdaPick, pdaCheck, pdaShip,
  pdaTaskPool, pdaTaskSync, pdaTaskAssign, pdaTaskClaim, pdaTaskRelease, pdaTaskProgress,
  pdaLabelTemplatesPage, pdaLabelRender
} from '@/api/wms_pda'

export default {
  name: 'PdaWorkbench',
  data () {
    return {
      tabs: [
        { key: 'tasks', label: '任务池', short: '任务池', icon: '▤' },
        { key: 'receive', label: '收货', short: '收货', icon: '▣' },
        { key: 'putaway', label: '上架', short: '上架', icon: '↥' },
        { key: 'pick', label: '拣货', short: '拣货', icon: '↦' },
        { key: 'check', label: '复核发运', short: '复核', icon: '✓' },
        { key: 'stocktake', label: '盲盘', short: '盲盘', icon: '◎' },
        { key: 'label', label: '标签模板', short: '标签', icon: '⌗' }
      ],
      activeTab: 'tasks',
      scanValue: '',
      form: { orderId: 1001, taskId: '', skuBarcode: '6900000000011', locationCode: 'A-01-01', batchNo: 'B20280101', qty: 1 },
      shipForm: { carrier: '', trackingNo: '' },
      tasks: [],
      progressText: '',
      verifyOk: false,
      verifyMsg: '',
      checkStatus: '',
      checkMsg: '',
      scanLines: '[{"skuBarcode":"6900000000011","batchNo":"B20280101","qty":8}]',
      templates: [],
      labelCode: 'TPL-SKU',
      labelFields: JSON.stringify({ skuCode: 'SKU-1001', skuName: '纯棉T恤 白色 L', barcode: '6900000000011', spec: 'L', unit: '件' }, null, 2),
      labelHtml: '',
      stForm: { stocktakeId: '', skuBarcode: '', locationCode: '', batchNo: '', qty: '' },
      stResult: null
    }
  },
  computed: {
    username () { return localStorage.getItem('username') || 'admin' },
    tabTitle () { return (this.tabs.find(t => t.key === this.activeTab) || {}).label || '' },
    submitLabel () {
      return this.activeTab === 'receive' ? '确认收货' : (this.activeTab === 'putaway' ? '确认上架' : '确认拣货')
    },
    scanPrompt () {
      return this.activeTab === 'receive' ? '扫描 SKU 条码（回车确认）'
        : (this.activeTab === 'putaway' ? '扫描库位 / SKU 条码' : '扫描目标库位码')
    }
  },
  created () {
    this.loadTasks()
    this.loadTemplates()
  },
  methods: {
    statusText (s) {
      return { POOL: '待抢', ASSIGNED: '已指派', DOING: '作业中', DONE: '已完成', CANCELLED: '已取消' }[s] || s
    },
    async loadTasks () {
      const r = await pdaTaskPool()
      this.tasks = (r.data && r.data.records) || []
    },
    async syncTasks () {
      await pdaTaskSync()
      await this.loadTasks()
      this.$message.success('任务已同步')
    },
    async loadProgress () {
      const r = await pdaTaskProgress()
      const d = r.data || {}
      this.progressText = `总数 ${d.total || 0} · ${JSON.stringify(d.byStatus || {})}`
    },
    async claimTask (t) {
      await pdaTaskClaim({ poolId: t.id, assignee: this.username })
      this.$message.success('抢单成功')
      await this.loadTasks()
    },
    startTask (t) {
      this.form.orderId = t.orderId
      this.form.taskId = t.taskType === 'PICK' ? t.taskId : ''
      this.form.locationCode = ''
      this.activeTab = t.taskType === 'PICK' ? 'pick' : 'putaway'
    },
    async releaseTask (t) {
      await pdaTaskRelease({ poolId: t.id })
      await this.loadTasks()
    },
    onScanEnter () {
      const code = (this.scanValue || '').trim()
      if (!code) return
      if (this.activeTab === 'receive') {
        this.form.skuBarcode = code
      } else if (this.activeTab === 'putaway') {
        if (!this.form.locationCode || code.startsWith('A-')) this.form.locationCode = code
        else this.form.skuBarcode = code
      } else if (this.activeTab === 'pick') {
        this.form.locationCode = code
      } else if (this.activeTab === 'check') {
        try {
          const lines = JSON.parse(this.scanLines || '[]')
          lines.push({ skuBarcode: code, batchNo: this.form.batchNo, qty: Number(this.form.qty) || 1 })
          this.scanLines = JSON.stringify(lines, null, 2)
        } catch (e) {
          this.scanLines = JSON.stringify([{ skuBarcode: code, qty: 1 }], null, 2)
        }
      }
      this.scanValue = ''
      this.doVerify()
    },
    async doVerify () {
      this.verifyMsg = ''
      try {
        const r = await pdaScanVerify({ action: this.activeTab.toUpperCase(), ...this.form })
        const m = (r.data && r.data.matched) || {}
        this.verifyOk = true
        this.verifyMsg = `SKU ${m.skuCode} · 库位 ${m.locationId} · 批次 ${m.batchNo} · 剩余 ${m.remainQty}`
      } catch (e) {
        this.verifyOk = false
        this.verifyMsg = e.message || '校验失败'
      }
    },
    async doSubmit () {
      const action = this.activeTab
      const api = action === 'receive' ? pdaReceive : (action === 'putaway' ? pdaPutaway : pdaPick)
      const payload = { ...this.form }
      if (action === 'receive') payload.expiryDate = undefined
      const r = await api(payload)
      this.$message.success(`${this.submitLabel}成功`)
      this.verifyMsg = JSON.stringify(r.data || {})
      this.loadTasks()
    },
    async doCheck () {
      try {
        const r = await pdaCheck({ orderId: this.form.orderId, scans: JSON.parse(this.scanLines || '[]') })
        this.checkStatus = r.data.status
        this.checkMsg = `${r.data.checkNo} · 复核量 ${r.data.checkedQty}` +
          (r.data.mismatches && r.data.mismatches.length ? ' · ' + r.data.mismatches.join('；') : '')
      } catch (e) {
        this.checkStatus = 'FAILED'
        this.checkMsg = e.message || '复核提交失败'
      }
    },
    async doShip () {
      const r = await pdaShip({ orderId: this.form.orderId, ...this.shipForm })
      this.$message.success('发运成功：' + JSON.stringify(r.data || {}))
    },
    async loadTemplates () {
      const r = await pdaLabelTemplatesPage()
      this.templates = (r.data && r.data.records) || []
      if (this.templates.length) this.renderLabel()
    },
    async renderLabel () {
      try {
        const r = await pdaLabelRender({ templateCode: this.labelCode, fields: JSON.parse(this.labelFields || '{}') })
        this.labelHtml = (r.data && r.data.html) || ''
      } catch (e) {
        this.labelHtml = ''
      }
    },
    printLabel () { window.print() },
    async doStocktake () {
      if (!this.stForm.stocktakeId || !this.stForm.skuBarcode || this.stForm.qty === '') {
        return this.$message.warning('盘点单ID、SKU条码、实盘数量必填')
      }
      const body = {
        stocktakeId: this.stForm.stocktakeId,
        skuBarcode: this.stForm.skuBarcode,
        qty: this.stForm.qty
      }
      if (this.stForm.locationCode) body.locationCode = this.stForm.locationCode
      if (this.stForm.batchNo) body.batchNo = this.stForm.batchNo
      const r = await pdaStocktakeScan(body)
      this.stResult = r.data || {}
      this.$message.success('实盘已录入')
      this.stForm.qty = ''
    }
  }
}
</script>

<style scoped>
/* V3.1 S4 工业实用风：深石板顶栏 + 项目主色扫码条 + 大触控按钮 */
.pda-shell { max-width: 430px; min-height: 100vh; margin: 0 auto; background: #f4f6f8;
  box-shadow: 0 0 24px rgba(24,32,44,.08); display: flex; flex-direction: column; }
.pda-top { background: #1b2430; color: #fff; padding: 14px 16px 12px; position: relative; }
.pda-top:after { content: ''; position: absolute; left: 0; right: 0; bottom: 0; height: 3px; background: var(--app-primary, #e1251b); }
.pda-top-row { display: flex; align-items: center; justify-content: space-between; }
.pda-brand { font-size: 15px; font-weight: 700; }
.pda-brand small { display: block; font-size: 10px; color: #9aa8bb; letter-spacing: .08em; margin-top: 2px; }
.pda-who { font-size: 11px; background: #2c3848; border: 1px solid #3d4c60; border-radius: 20px; padding: 4px 9px; }
.pda-tabs { display: flex; gap: 4px; margin-top: 12px; flex-wrap: wrap; }
.pda-tab { flex: 1; min-width: 52px; text-align: center; font-size: 12px; padding: 7px 3px;
  border-radius: 7px; color: #a9b6c8; background: #253140; cursor: pointer; }
.pda-tab.on { background: var(--app-primary, #e1251b); color: #fff; font-weight: 700; }
.pda-body { padding: 14px; flex: 1; }
.pda-scan { background: #fff; border: 2px solid var(--app-primary, #e1251b); border-radius: 10px;
  padding: 10px 12px; box-shadow: 0 0 0 4px rgba(225,37,27,.10); margin-bottom: 6px; }
.pda-scan-label { display: flex; justify-content: space-between; font-size: 11px;
  font-weight: 700; color: var(--app-primary, #e1251b); }
.pda-ready { color: #0f8a5f; }
.pda-scan-input { width: 100%; border: 0; outline: 0; font-size: 16px; font-weight: 700;
  margin-top: 7px; font-variant-numeric: tabular-nums; }
.pda-scan-hint { font-size: 11px; color: #8590a0; margin-top: 4px; }
.pda-kicker { display: flex; justify-content: space-between; font-size: 11px; font-weight: 700;
  color: #8590a0; letter-spacing: .06em; margin: 14px 0 8px; }
.pda-kicker b { color: var(--app-primary, #e1251b); }
.pda-row-actions { display: flex; gap: 8px; margin: 8px 0; }
.pda-task { background: #fff; border: 1px solid #e4e8ef; border-left: 4px solid #8590a0;
  border-radius: 8px; padding: 11px 12px; margin-bottom: 9px; }
.pda-task.pool { border-left-color: #c96a00; }
.pda-task.mine { border-left-color: var(--app-primary, #e1251b); }
.pda-task.done { border-left-color: #0f8a5f; }
.pda-task-head { display: flex; justify-content: space-between; align-items: center; }
.pda-task-no { font-size: 12px; font-weight: 700; }
.pda-pill { font-size: 10px; font-weight: 700; padding: 2px 7px; border-radius: 4px; }
.pda-pill.pool { background: #fff3e3; color: #c96a00; }
.pda-pill.mine { background: rgba(225,37,27,.10); color: var(--app-primary, #e1251b); }
.pda-pill.done { background: #e7f7f0; color: #0f8a5f; }
.pda-task-meta { font-size: 12px; color: #4b5768; line-height: 1.65; margin-top: 6px; }
.pda-task-foot { display: flex; gap: 8px; align-items: center; margin-top: 8px; }
.pda-qty { font-size: 17px; font-weight: 800; }
.pda-btn { border: 0; border-radius: 7px; padding: 8px 12px; font-size: 12px; font-weight: 700; cursor: pointer; }
.pda-btn.primary { background: var(--app-primary, #e1251b); color: #fff; flex: 1; }
.pda-btn.ghost { background: #fff; border: 1px solid #e4e8ef; color: #4b5768; }
.pda-field { margin-bottom: 10px; }
.pda-field label { display: block; font-size: 11px; font-weight: 700; color: #4b5768; margin-bottom: 5px; }
.pda-val { width: 100%; background: #fff; border: 1px solid #e4e8ef; border-radius: 7px;
  padding: 10px 11px; font-size: 14px; outline: 0; }
.pda-textarea { resize: vertical; font-family: monospace; font-size: 12px; }
.pda-submit { width: 100%; border: 0; border-radius: 9px; background: var(--app-primary, #e1251b);
  color: #fff; font-size: 15px; font-weight: 800; padding: 14px; margin-top: 8px; cursor: pointer; }
.pda-alert { border-radius: 8px; padding: 10px 12px; font-size: 12px; line-height: 1.6; margin-top: 8px; }
.pda-alert b { display: block; margin-bottom: 2px; }
.pda-alert.bad { background: #fdeceb; border-left: 4px solid #c62f25; color: #8f221b; }
.pda-alert.ok { background: #e7f7f0; border-left: 4px solid #0f8a5f; color: #0a6646; }
.pda-label { background: #fff; border: 2px dashed #9aa6b6; border-radius: 6px; padding: 14px; margin-top: 10px; }
.pda-bottom { display: flex; background: #fff; border-top: 1px solid #e4e8ef; padding: 8px 4px 10px; }
.pda-bottom div { flex: 1; text-align: center; font-size: 10px; font-weight: 600; color: #8590a0; cursor: pointer; }
.pda-bottom div.on { color: var(--app-primary, #e1251b); }
.pda-ic { display: block; font-size: 16px; line-height: 1.2; }
</style>
