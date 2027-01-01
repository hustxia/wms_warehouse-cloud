<template>
  <div class="v55-page">
    <div class="v55-head">
      <div>
        <h2>V5.5 通知通道</h2>
        <p>站内信（V3.2）+ 邮件/短信模拟通道 · 模板渲染 · 送达记录只追加 · 真实网关成本待确认</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab" @tab-click="onTab">
        <!-- 送达记录 -->
        <el-tab-pane label="送达记录" name="delivery">
          <div class="bar">
            <el-select v-model="dq.channel" size="small" clearable placeholder="通道" style="width: 115px">
              <el-option v-for="o in channelOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-select v-model="dq.status" size="small" clearable placeholder="送达状态" style="width: 125px">
              <el-option v-for="o in notifyStatusOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-input v-model="dq.templateCode" size="small" clearable placeholder="模板编码" style="width: 165px" />
            <el-input v-model="dq.receiver" size="small" clearable placeholder="接收人" style="width: 165px" />
            <el-button size="small" type="primary" @click="loadDelivery">查询</el-button>
            <el-button size="small" @click="resetDelivery">重置</el-button>
            <el-button size="small" type="success" @click="openSend">发送通知</el-button>
            <span class="muted">MOCK-GATEWAY 模拟通道；wms_v55_notify_delivery 只追加无 deleted</span>
          </div>
          <el-table :data="dRows" size="mini" border v-loading="dLoading">
            <el-table-column prop="deliveryNo" label="送达流水" width="155" show-overflow-tooltip />
            <el-table-column label="通道" width="90">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(channelDict, row.channel)">{{ labelOf(channelDict, row.channel) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="templateCode" label="模板编码" width="155" />
            <el-table-column prop="receiver" label="接收人" width="175" show-overflow-tooltip />
            <el-table-column prop="title" label="渲染标题" min-width="180" show-overflow-tooltip />
            <el-table-column label="状态" width="100">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(notifyStatusDict, row.status)">{{ labelOf(notifyStatusDict, row.status) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="provider" label="提供方" width="120" />
            <el-table-column prop="mockMessageId" label="模拟消息ID" width="155" show-overflow-tooltip />
            <el-table-column prop="errorMsg" label="错误" width="160" show-overflow-tooltip />
            <el-table-column prop="operatedAt" label="操作时间" width="160" show-overflow-tooltip />
            <el-table-column label="操作" width="90">
              <template slot-scope="{ row }">
                <el-button v-if="row.status === 'FAILED'" size="mini" type="text" @click="retryRow(row)">重试</el-button>
              </template>
            </el-table-column>
          </el-table>
          <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="dTotal" :current-page="dq.pageNum" :page-size="dq.pageSize" @current-change="p => { dq.pageNum = p; loadDelivery() }" /></div>
        </el-tab-pane>

        <!-- 模板管理 -->
        <el-tab-pane label="模板管理" name="templates">
          <div class="bar">
            <el-select v-model="tq.channel" size="small" clearable placeholder="通道" style="width: 120px">
              <el-option v-for="o in channelOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-input v-model="tq.templateCode" size="small" clearable placeholder="模板编码" style="width: 165px" />
            <el-button size="small" type="primary" @click="loadTemplates">查询</el-button>
            <el-button size="small" type="success" @click="openTpl">新增/编辑模板</el-button>
            <span class="muted">同一 template_code 可按 IN_SITE / EMAIL / SMS 各配一套，内容支持 ${key} 占位符</span>
          </div>
          <el-table :data="tRows" size="mini" border v-loading="tLoading">
            <el-table-column prop="templateCode" label="模板编码" width="165" />
            <el-table-column prop="templateName" label="模板名称" width="150" />
            <el-table-column label="通道" width="90">
              <template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(channelDict, row.channel)">{{ labelOf(channelDict, row.channel) }}</el-tag></template>
            </el-table-column>
            <el-table-column prop="title" label="标题/签名" width="215" show-overflow-tooltip />
            <el-table-column prop="content" label="内容" min-width="280" show-overflow-tooltip />
            <el-table-column label="状态" width="90">
              <template slot-scope="{ row }"><el-tag size="mini" :type="row.status === 1 ? 'success' : 'info'">{{ row.status === 1 ? '启用' : '停用' }}</el-tag></template>
            </el-table-column>
            <el-table-column label="操作" width="90">
              <template slot-scope="{ row }"><el-button size="mini" type="text" @click="editTpl(row)">编辑</el-button></template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 通道下发 -->
        <el-tab-pane label="三通道下发" name="push">
          <el-card shadow="never" class="inner">
            <div class="grid">
              <div class="field"><label>通道</label>
                <el-select v-model="pushForm.channel" size="small" style="width: 100%">
                  <el-option label="全部三通道 (IN_SITE+EMAIL+SMS)" value="ALL" />
                  <el-option v-for="o in channelOpts" :key="o.value" :label="o.label" :value="o.value" />
                </el-select>
              </div>
              <div class="field"><label><i>*</i>模板编码</label><el-input v-model="pushForm.templateCode" size="small" placeholder="TPL_STOCK_ALERT" /></div>
              <div class="field"><label><i>*</i>接收人（站内信用户名 / 单通道地址）</label><el-input v-model="pushForm.receiver" size="small" placeholder="admin 或 ops@example.com" /></div>
              <div class="field"><label>邮件接收人（ALL 时用）</label><el-input v-model="pushForm.emailReceiver" size="small" placeholder="ops@example.com" /></div>
              <div class="field"><label>短信接收人（ALL 时用）</label><el-input v-model="pushForm.smsReceiver" size="small" placeholder="13800138000" /></div>
              <div class="field"><label>关联单号</label><el-input v-model="pushForm.refDocNo" size="small" /></div>
              <div class="field"><label>skuCode</label><el-input v-model="pushForm.skuCode" size="small" /></div>
              <div class="field"><label>available</label><el-input v-model="pushForm.available" size="small" /></div>
              <div class="field"><label>threshold</label><el-input v-model="pushForm.threshold" size="small" /></div>
              <div class="field"><label>extOrderNo</label><el-input v-model="pushForm.extOrderNo" size="small" /></div>
              <div class="field"><label>waybillNo</label><el-input v-model="pushForm.waybillNo" size="small" /></div>
              <div class="field"><label>carrierCode</label><el-input v-model="pushForm.carrierCode" size="small" /></div>
            </div>
            <div class="bar" style="margin-top: 12px; margin-bottom: 0">
              <el-button size="small" type="primary" @click="submitChannelPush">下发</el-button>
              <span class="muted">站内信写 wms_notify_message；EMAIL/SMS 走 MOCK-GATEWAY 并写只追加送达记录</span>
            </div>
          </el-card>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 单通道发送弹窗 -->
    <el-dialog title="发送邮件/短信（模拟通道）" :visible.sync="sendVisible" width="620px" append-to-body>
      <div class="grid">
        <div class="field"><label>通道</label>
          <el-select v-model="sendForm.channel" size="small" style="width: 100%">
            <el-option label="邮件" value="EMAIL" />
            <el-option label="短信" value="SMS" />
          </el-select>
        </div>
        <div class="field"><label><i>*</i>模板编码</label>
          <el-select v-model="sendForm.templateCode" size="small" style="width: 100%" @change="onSendChannelChange">
            <el-option v-for="t in templatesOf(sendForm.channel)" :key="t.templateCode" :label="t.templateCode + ' ' + t.templateName" :value="t.templateCode" />
          </el-select>
        </div>
        <div class="field"><label><i>*</i>接收人</label><el-input v-model="sendForm.receiver" size="small" placeholder="邮箱或 11 位手机号" /></div>
        <div class="field"><label>关联单号</label><el-input v-model="sendForm.refDocNo" size="small" /></div>
        <div class="field"><label>skuCode</label><el-input v-model="sendForm.skuCode" size="small" /></div>
        <div class="field"><label>available</label><el-input v-model="sendForm.available" size="small" /></div>
        <div class="field"><label>threshold</label><el-input v-model="sendForm.threshold" size="small" /></div>
        <div class="field"><label>模拟结果</label>
          <el-select v-model="sendForm.mockStatus" size="small" style="width: 100%">
            <el-option label="已发送 SENT" value="SENT" />
            <el-option label="已送达 DELIVERED" value="DELIVERED" />
            <el-option label="失败 FAILED（用于重试验证）" value="FAILED" />
          </el-select>
        </div>
      </div>
      <div slot="footer">
        <el-button size="small" @click="sendVisible = false">取消</el-button>
        <el-button size="small" type="primary" @click="submitSend">发送</el-button>
      </div>
    </el-dialog>

    <!-- 模板保存弹窗 -->
    <el-dialog title="通知模板" :visible.sync="tplVisible" width="620px" append-to-body>
      <div class="grid">
        <div class="field"><label><i>*</i>模板编码</label><el-input v-model="tplForm.templateCode" size="small" /></div>
        <div class="field"><label><i>*</i>模板名称</label><el-input v-model="tplForm.templateName" size="small" /></div>
        <div class="field"><label>通道</label>
          <el-select v-model="tplForm.channel" size="small" style="width: 100%">
            <el-option v-for="o in channelOpts" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
        </div>
        <div class="field"><label>状态</label>
          <el-select v-model="tplForm.status" size="small" style="width: 100%">
            <el-option label="启用" :value="1" />
            <el-option label="停用" :value="0" />
          </el-select>
        </div>
        <div class="field wide"><label><i>*</i>标题/签名</label><el-input v-model="tplForm.title" size="small" /></div>
        <div class="field wide"><label><i>*</i>内容</label><el-input v-model="tplForm.content" size="small" type="textarea" :rows="3" /></div>
        <div class="field wide"><label>备注</label><el-input v-model="tplForm.remark" size="small" /></div>
      </div>
      <div slot="footer">
        <el-button size="small" @click="tplVisible = false">取消</el-button>
        <el-button size="small" type="primary" @click="submitTpl">保存</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  CHANNEL, NOTIFY_STATUS, labelOf, typeOf, optionOf,
  v55Meta, notifyDeliveryPage, notifyTemplatePage, notifyTemplateSave,
  notifySend, notifyRetry, notifyChannelPush
} from '@/api/wms_v55'

const emptyDeliveryQuery = () => ({ pageNum: 1, pageSize: 10, channel: '', status: '', templateCode: '', receiver: '' })
const emptyTemplateQuery = () => ({ pageNum: 1, pageSize: 50, channel: '', templateCode: '' })
const emptyTplForm = () => ({ templateCode: '', templateName: '', channel: 'EMAIL', title: '', content: '', status: 1, remark: '' })
const emptyPushForm = () => ({ channel: 'ALL', templateCode: 'TPL_STOCK_ALERT', receiver: 'admin', emailReceiver: '', smsReceiver: '', refDocNo: '', skuCode: '', available: '', threshold: '', extOrderNo: '', waybillNo: '', carrierCode: '' })

export default {
  name: 'V55Notify',
  data () {
    return {
      channelDict: CHANNEL, notifyStatusDict: NOTIFY_STATUS,
      channelOpts: optionOf(CHANNEL), notifyStatusOpts: optionOf(NOTIFY_STATUS),
      labelOf, typeOf,
      tab: 'delivery', meta: {}, allTemplates: [],
      dLoading: false, dRows: [], dTotal: 0, dq: emptyDeliveryQuery(),
      tLoading: false, tRows: [], tq: emptyTemplateQuery(),
      pushForm: emptyPushForm(),
      sendVisible: false, sendForm: { channel: 'EMAIL', templateCode: '', receiver: '', refDocNo: '', skuCode: '', available: '', threshold: '', mockStatus: 'SENT' },
      tplVisible: false, tplForm: emptyTplForm()
    }
  },
  created () { this.init() },
  methods: {
    async init () {
      try { this.meta = await v55Meta() } catch (e) { this.meta = {} }
      this.loadDelivery()
      this.loadTemplates()
    },
    onTab (tab) {
      if (tab.name === 'delivery') this.loadDelivery()
      if (tab.name === 'templates') this.loadTemplates()
    },
    templatesOf (channel) {
      return (this.allTemplates || []).filter(t => t.channel === channel && t.status === 1)
    },
    async loadDelivery () {
      this.dLoading = true
      try { const r = await notifyDeliveryPage(this.dq); this.dRows = r.records || []; this.dTotal = r.total || 0 } catch (e) { /* ignore */ } finally { this.dLoading = false }
    },
    resetDelivery () { this.dq = emptyDeliveryQuery(); this.loadDelivery() },
    async loadTemplates () {
      this.tLoading = true
      try {
        const r = await notifyTemplatePage(this.tq)
        this.tRows = r.records || []
        const all = await notifyTemplatePage({ pageNum: 1, pageSize: 100 })
        this.allTemplates = all.records || this.meta.templates || []
      } catch (e) { /* ignore */ } finally { this.tLoading = false }
    },
    openSend () {
      this.sendForm.receiver = ''
      this.sendForm.templateCode = ''
      this.sendVisible = true
    },
    onSendChannelChange () {
      const list = this.templatesOf(this.sendForm.channel)
      if (list.length) this.sendForm.templateCode = list[0].templateCode
    },
    paramsOf (f) {
      const p = {}
      for (const k of ['skuCode', 'available', 'threshold', 'extOrderNo', 'waybillNo', 'carrierCode']) {
        if (f[k] !== '' && f[k] != null) p[k] = f[k]
      }
      return p
    },
    async submitSend () {
      const f = this.sendForm
      if (!f.templateCode || !f.receiver) return this.$message.warning('请选择模板并填写接收人')
      try {
        const r = await notifySend({
          channel: f.channel, templateCode: f.templateCode, receiver: f.receiver,
          refDocNo: f.refDocNo || '', params: { ...this.paramsOf(f), mockStatus: f.mockStatus }
        })
        this.$message.success('送达记录：' + r.deliveryNo + ' / ' + r.status)
        this.sendVisible = false
        this.loadDelivery()
      } catch (e) { /* ignore */ }
    },
    async retryRow (row) {
      try {
        const r = await notifyRetry({ deliveryNo: row.deliveryNo, mockStatus: 'SENT' })
        this.$message.success('重试成功：' + r.deliveryNo)
        this.loadDelivery()
      } catch (e) { /* ignore */ }
    },
    openTpl () { this.tplForm = emptyTplForm(); this.tplVisible = true },
    editTpl (row) { this.tplForm = { ...emptyTplForm(), ...row }; this.tplVisible = true },
    async submitTpl () {
      const f = this.tplForm
      if (!f.templateCode || !f.templateName || !f.title || !f.content) return this.$message.warning('请填写模板必填项')
      try { await notifyTemplateSave(f); this.$message.success('模板已保存'); this.tplVisible = false; this.loadTemplates() } catch (e) { /* ignore */ }
    },
    async submitChannelPush () {
      const f = this.pushForm
      if (!f.templateCode || !f.receiver) return this.$message.warning('请填写模板编码与接收人')
      try {
        const receivers = {}
        if (f.emailReceiver) receivers.EMAIL = f.emailReceiver
        if (f.smsReceiver) receivers.SMS = f.smsReceiver
        const r = await notifyChannelPush({
          channel: f.channel, templateCode: f.templateCode, receiver: f.receiver,
          receivers, refDocNo: f.refDocNo || '', params: this.paramsOf(f)
        })
        this.$message.success('已分发 ' + r.channelCount + ' 个通道')
        this.loadDelivery()
      } catch (e) { /* ignore */ }
    }
  }
}
</script>

<style scoped>
.v55-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v55-head { margin-bottom: 14px; }
.v55-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v55-head p { margin: 0; font-size: 12px; color: #64748b; }
.box { border-radius: 8px; }
.inner { border-radius: 8px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
.grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px 14px; }
.field label { display: block; font-size: 12px; color: #64748b; margin-bottom: 4px; }
.field label i { color: #e1251b; font-style: normal; }
.field.wide { grid-column: span 2; }
</style>
