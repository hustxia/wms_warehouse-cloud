<template>
  <div class="v56-page">
    <div class="v56-head">
      <div>
        <h2>V5.6 模拟硬件作业</h2>
        <p>语音拣货 / 电子标签 PTL / RFID / 称重 / 分拣播种；每台设备独立适配层 + 模拟协议日志，不写库存</p>
      </div>
      <el-tag size="mini" type="warning">模拟协议 · 独立验收</el-tag>
    </div>

    <el-card shadow="never" class="box">
      <el-tabs v-model="tab">
        <!-- 语音拣货 -->
        <el-tab-pane label="语音拣货" name="voice">
          <div class="bar">
            <el-select v-model="vq.status" size="small" clearable placeholder="会话状态" style="width: 140px">
              <el-option v-for="o in voiceStatusOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-button size="small" type="primary" @click="loadVoices">查询</el-button>
            <el-button size="small" type="success" @click="voiceCreateVisible = true">新建语音会话</el-button>
            <span class="muted">复诵库位码与期望码一致才算确认，免手操作流程</span>
          </div>
          <el-table :data="voices" size="mini" border v-loading="loading">
            <el-table-column prop="sessionNo" label="会话号" min-width="165" />
            <el-table-column prop="pickTaskNo" label="拣货任务" min-width="140" />
            <el-table-column prop="deviceId" label="语音设备ID" width="110" />
            <el-table-column label="状态" width="95"><template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(VOICE_STATUS, row.status)">{{ labelOf(VOICE_STATUS, row.status) }}</el-tag></template></el-table-column>
            <el-table-column prop="stepNo" label="当前步骤" width="90" />
            <el-table-column prop="totalSteps" label="总步骤" width="80" />
            <el-table-column prop="confirmedQty" label="已确认数量" width="100" />
            <el-table-column label="操作" width="200">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="showVoice(row)">指令明细</el-button>
                <el-button v-if="row.status === 'CREATED' || row.status === 'IN_PROGRESS'" size="mini" type="text" class="danger-text" @click="doVoiceCancel(row)">取消</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 电子标签 PTL -->
        <el-tab-pane label="电子标签 PTL" name="ptl">
          <div class="bar">
            <el-select v-model="pq.status" size="small" clearable placeholder="标签状态" style="width: 130px">
              <el-option v-for="o in ptlStatusOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-button size="small" type="primary" @click="loadPtls">查询标签</el-button>
            <el-button size="small" @click="signalVisible = true">协议信号日志</el-button>
            <span class="muted">状态：空闲 → 已点亮 → 已确认 → 空闲；播种任务依赖点亮状态</span>
          </div>
          <el-table :data="ptls" size="mini" border v-loading="loading">
            <el-table-column prop="tagCode" label="标签编码" min-width="140" />
            <el-table-column prop="deviceId" label="控制器ID" width="105" />
            <el-table-column prop="warehouseId" label="仓库ID" width="85" />
            <el-table-column prop="locationId" label="库位ID" width="85" />
            <el-table-column label="状态" width="95"><template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(PTL_STATUS, row.status)">{{ labelOf(PTL_STATUS, row.status) }}</el-tag></template></el-table-column>
            <el-table-column prop="pickQty" label="点亮数量" width="95" />
            <el-table-column prop="confirmedQty" label="确认数量" width="95" />
            <el-table-column label="操作" width="210">
              <template slot-scope="{ row }">
                <el-button v-if="row.status === 'IDLE' || row.status === 'CONFIRMED'" size="mini" type="text" @click="openLight(row)">模拟点亮</el-button>
                <el-button v-if="row.status === 'LIT'" size="mini" type="text" @click="doPtlConfirm(row)">确认拣货</el-button>
                <el-button v-if="row.status === 'LIT' || row.status === 'CONFIRMED'" size="mini" type="text" class="danger-text" @click="doPtlOff(row)">熄灭</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- RFID 与称重 -->
        <el-tab-pane label="RFID 与称重" name="rfid">
          <div class="bar">
            <el-button size="small" type="primary" @click="loadRfid; loadScale">刷新采集日志</el-button>
            <el-button size="small" type="success" @click="rfidVisible = true">模拟 RFID 读写</el-button>
            <el-button size="small" type="warning" @click="scaleVisible = true">模拟称重读数</el-button>
            <span class="muted">与 PTL 共用设备档案；仅生成模拟采集记录，不替换人工库存账</span>
          </div>
          <el-row :gutter="12">
            <el-col :span="12">
              <div class="sub-title">RFID 读写日志</div>
              <el-table :data="rfids" size="mini" border>
                <el-table-column prop="readerCode" label="读写器" min-width="140" />
                <el-table-column prop="epc" label="模拟EPC" min-width="190" show-overflow-tooltip />
                <el-table-column label="动作" width="75"><template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(RFID_ACTIONS, row.action)">{{ labelOf(RFID_ACTIONS, row.action) }}</el-tag></template></el-table-column>
                <el-table-column prop="skuId" label="SKU" width="75" />
                <el-table-column prop="unknownEpc" label="未登记" width="75"><template slot-scope="{ row }">{{ row.unknownEpc ? '是' : '否' }}</template></el-table-column>
                <el-table-column prop="operatedAt" label="采集时间" width="145" />
              </el-table>
            </el-col>
            <el-col :span="12">
              <div class="sub-title">称重读数日志</div>
              <el-table :data="scales" size="mini" border>
                <el-table-column prop="scaleCode" label="电子秤" min-width="140" />
                <el-table-column prop="grossWeight" label="毛重kg" width="90" />
                <el-table-column prop="tareWeight" label="皮重kg" width="90" />
                <el-table-column prop="netWeight" label="净重kg" width="90" />
                <el-table-column prop="bizNo" label="业务单号" min-width="130" />
                <el-table-column prop="operatedAt" label="读数时间" width="145" />
              </el-table>
            </el-col>
          </el-row>
        </el-tab-pane>

        <!-- 分拣播种 -->
        <el-tab-pane label="分拣播种" name="sort">
          <div class="bar">
            <el-select v-model="sq.status" size="small" clearable placeholder="任务状态" style="width: 130px">
              <el-option v-for="o in sortStatusOpts" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-button size="small" type="primary" @click="loadSorts">查询</el-button>
            <el-button size="small" type="success" @click="sortVisible = true">新建播种任务</el-button>
            <span class="muted">依赖 PTL：逐格口确认前对应电子标签必须已点亮</span>
          </div>
          <el-table :data="sorts" size="mini" border v-loading="loading">
            <el-table-column prop="taskNo" label="播种任务号" min-width="165" />
            <el-table-column prop="wallId" label="播种墙ID" width="100" />
            <el-table-column prop="waveNo" label="波次" min-width="120" />
            <el-table-column prop="skuId" label="SKU" width="80" />
            <el-table-column prop="planQty" label="计划量" width="85" />
            <el-table-column prop="sortedQty" label="已播种" width="85" />
            <el-table-column label="状态" width="95"><template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(SORT_STATUS, row.status)">{{ labelOf(SORT_STATUS, row.status) }}</el-tag></template></el-table-column>
            <el-table-column label="操作" width="160">
              <template slot-scope="{ row }">
                <el-button size="mini" type="text" @click="showSort(row)">格口明细</el-button>
                <el-button v-if="row.status === 'CREATED' || row.status === 'SORTING'" size="mini" type="text" class="danger-text" @click="doSortCancel(row)">取消</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <el-dialog title="新建语音拣货会话（模拟）" :visible.sync="voiceCreateVisible" width="520px" append-to-body>
      <el-form :model="vform" size="small" label-width="120px">
        <el-form-item label="语音设备" required><el-select v-model="vform.deviceId" style="width: 100%"><el-option v-for="d in voiceDevices" :key="d.id" :label="d.deviceCode + ' ' + d.deviceName" :value="d.id" /></el-select></el-form-item>
        <el-form-item label="拣货任务号" required><el-input v-model="vform.pickTaskNo" /></el-form-item>
      </el-form>
      <div slot="footer"><el-button size="small" @click="voiceCreateVisible = false">取消</el-button><el-button size="small" type="primary" @click="submitVoice">生成语音指令</el-button></div>
    </el-dialog>

    <el-dialog title="语音指令明细与复诵确认" :visible.sync="voiceDetailVisible" width="780px" append-to-body>
      <el-table :data="voiceDetail.steps || []" size="mini" border>
        <el-table-column prop="stepNo" label="步骤" width="65" />
        <el-table-column prop="instruction" label="模拟播报指令" min-width="260" />
        <el-table-column prop="expectedCode" label="期望复诵码" width="120" />
        <el-table-column prop="qty" label="数量" width="75" />
        <el-table-column label="状态" width="95"><template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(VOICE_STEP_STATUS, row.status)">{{ labelOf(VOICE_STEP_STATUS, row.status) }}</el-tag></template></el-table-column>
        <el-table-column label="操作" width="150">
          <template slot-scope="{ row }">
            <el-button v-if="row.status === 'PENDING'" size="mini" type="text" @click="doVoiceConfirm(voiceDetail.session && voiceDetail.session.sessionNo, row)">复诵确认</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>

    <el-dialog title="模拟点亮电子标签" :visible.sync="lightVisible" width="440px" append-to-body>
      <el-form :model="lform" size="small" label-width="100px">
        <el-form-item label="标签"><el-input :value="lform.tagCode" disabled /></el-form-item>
        <el-form-item label="点亮数量" required><el-input v-model="lform.pickQty" type="number" /></el-form-item>
        <el-form-item label="关联任务"><el-input v-model="lform.taskNo" /></el-form-item>
      </el-form>
      <div slot="footer"><el-button size="small" @click="lightVisible = false">取消</el-button><el-button size="small" type="primary" @click="submitLight">点亮</el-button></div>
    </el-dialog>

    <el-dialog title="PTL 协议信号日志" :visible.sync="signalVisible" width="820px" append-to-body>
      <el-table :data="signals" size="mini" border>
        <el-table-column prop="tagCode" label="标签" width="130" />
        <el-table-column label="信号" width="90"><template slot-scope="{ row }"><el-tag size="mini" :type="typeOf(PTL_SIGNALS, row.signalType)">{{ labelOf(PTL_SIGNALS, row.signalType) }}</el-tag></template></el-table-column>
        <el-table-column prop="protocol" label="协议" width="120" />
        <el-table-column prop="payload" label="模拟报文" min-width="180" show-overflow-tooltip />
        <el-table-column prop="taskNo" label="任务号" min-width="140" />
        <el-table-column prop="operatedAt" label="时间" width="145" />
      </el-table>
    </el-dialog>

    <el-dialog title="模拟 RFID 读写" :visible.sync="rfidVisible" width="520px" append-to-body>
      <el-form :model="rform" size="small" label-width="110px">
        <el-form-item label="读写器" required><el-select v-model="rform.deviceId" style="width: 100%"><el-option v-for="d in rfidDevices" :key="d.id" :label="d.deviceCode + ' ' + d.deviceName" :value="d.id" /></el-select></el-form-item>
        <el-form-item label="动作"><el-select v-model="rform.action" style="width: 100%"><el-option v-for="o in rfidActionOpts" :key="o.value" :label="o.label" :value="o.value" /></el-select></el-form-item>
        <el-form-item label="模拟EPC" required><el-input v-model="rform.epc" /></el-form-item>
        <el-form-item label="SKU"><el-select v-model="rform.skuId" clearable style="width: 100%"><el-option v-for="sk in meta.skus || []" :key="sk.id" :label="sk.skuCode + ' ' + sk.skuName" :value="sk.id" /></el-select></el-form-item>
        <el-form-item label="批次"><el-input v-model="rform.batchNo" /></el-form-item>
      </el-form>
      <div slot="footer"><el-button size="small" @click="rfidVisible = false">取消</el-button><el-button size="small" type="primary" @click="submitRfid">提交采集</el-button></div>
    </el-dialog>

    <el-dialog title="模拟称重读数" :visible.sync="scaleVisible" width="480px" append-to-body>
      <el-form :model="sform" size="small" label-width="110px">
        <el-form-item label="电子秤" required><el-select v-model="sform.deviceId" style="width: 100%"><el-option v-for="d in scaleDevices" :key="d.id" :label="d.deviceCode + ' ' + d.deviceName" :value="d.id" /></el-select></el-form-item>
        <el-form-item label="毛重(kg)" required><el-input v-model="sform.grossWeight" type="number" /></el-form-item>
        <el-form-item label="皮重(kg)"><el-input v-model="sform.tareWeight" type="number" /></el-form-item>
        <el-form-item label="业务单号"><el-input v-model="sform.bizNo" /></el-form-item>
      </el-form>
      <div slot="footer"><el-button size="small" @click="scaleVisible = false">取消</el-button><el-button size="small" type="primary" @click="submitScale">采集读数</el-button></div>
    </el-dialog>

    <el-dialog title="新建播种任务" :visible.sync="sortVisible" width="640px" append-to-body>
      <el-form :model="tform" size="small" label-width="120px">
        <el-row :gutter="12">
          <el-col :span="12"><el-form-item label="播种墙ID" required><el-input v-model="tform.wallId" type="number" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="SKU" required><el-select v-model="tform.skuId" style="width: 100%"><el-option v-for="sk in meta.skus || []" :key="sk.id" :label="sk.skuCode + ' ' + sk.skuName" :value="sk.id" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="计划总量" required><el-input v-model="tform.planQty" type="number" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="波次"><el-input v-model="tform.waveNo" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="格口1标签" required><el-select v-model="tform.tag1" style="width: 100%"><el-option v-for="t in ptls" :key="t.id" :label="t.tagCode" :value="t.tagCode" /></el-select></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="格口1数量" required><el-input v-model="tform.qty1" type="number" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="格口1订单" required><el-input v-model="tform.order1" /></el-form-item></el-col>
        </el-row>
      </el-form>
      <div slot="footer"><el-button size="small" @click="sortVisible = false">取消</el-button><el-button size="small" type="primary" @click="submitSort">创建播种任务</el-button></div>
    </el-dialog>

    <el-dialog title="播种格口明细" :visible.sync="sortDetailVisible" width="780px" append-to-body>
      <el-table :data="sortDetail.slots || []" size="mini" border>
        <el-table-column prop="slotNo" label="格口" width="65" />
        <el-table-column prop="tagCode" label="电子标签" width="130" />
        <el-table-column prop="orderNo" label="目标订单" min-width="140" />
        <el-table-column prop="planQty" label="计划量" width="85" />
        <el-table-column prop="confirmedQty" label="已播种" width="85" />
        <el-table-column label="状态" width="95"><template slot-scope="{ row }"><el-tag size="mini" :type="row.status === 'CONFIRMED' ? 'success' : 'warning'">{{ row.status === 'CONFIRMED' ? '已确认' : '待播种' }}</el-tag></template></el-table-column>
        <el-table-column label="操作" width="190">
          <template slot-scope="{ row }">
            <el-button v-if="row.status === 'PENDING'" size="mini" type="text" @click="doSortSlotConfirm(sortDetail.task && sortDetail.task.taskNo, row)">确认播种</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>
  </div>
</template>

<script>
import {
  VOICE_STATUS, VOICE_STEP_STATUS, PTL_STATUS, PTL_SIGNALS, RFID_ACTIONS, SORT_STATUS,
  labelOf, typeOf, optionOf, v56Meta,
  voiceCreate, voiceConfirm, voiceCancel, voicePage, voiceDetail, devicePage,
  ptlTagPage, ptlLight, ptlConfirm, ptlOff, ptlSignalPage,
  rfidRead, rfidWrite, rfidPage, scaleRead, scalePage,
  sortTaskCreate, sortSlotConfirm, sortCancel, sortPage, sortDetail
} from '@/api/wms_v56'

export default {
  name: 'V56Hardware',
  data () {
    return {
      VOICE_STATUS, VOICE_STEP_STATUS, PTL_STATUS, PTL_SIGNALS, RFID_ACTIONS, SORT_STATUS,
      labelOf, typeOf,
      voiceStatusOpts: optionOf(VOICE_STATUS), ptlStatusOpts: optionOf(PTL_STATUS),
      rfidActionOpts: optionOf(RFID_ACTIONS), sortStatusOpts: optionOf(SORT_STATUS),
      tab: 'voice', meta: {}, loading: false,
      v56Devices: [],
      voices: [], voiceDetail: {}, ptls: [], signals: [], rfids: [], scales: [], sorts: [], sortDetail: {},
      vq: { pageNum: 1, pageSize: 20, status: '' }, pq: { pageNum: 1, pageSize: 20, status: '' },
      sq: { pageNum: 1, pageSize: 20, status: '' },
      voiceCreateVisible: false, voiceDetailVisible: false, lightVisible: false, signalVisible: false,
      rfidVisible: false, scaleVisible: false, sortVisible: false, sortDetailVisible: false,
      vform: { deviceId: '', pickTaskNo: '' },
      lform: { tagCode: '', pickQty: 1, taskNo: '' },
      rform: { deviceId: '', action: 'READ', epc: '', skuId: '', batchNo: '' },
      sform: { deviceId: '', grossWeight: '', tareWeight: 0, bizNo: '' },
      tform: { wallId: 560701, skuId: '', planQty: '', waveNo: '', tag1: '', qty1: '', order1: '' }
    }
  },
  computed: {
    devices () { return this.v56Devices || [] },
    voiceDevices () { return (this.v56Devices || []).filter(d => d.deviceType === 'VOICE' && d.status === 'ONLINE') },
    rfidDevices () { return (this.v56Devices || []).filter(d => d.deviceType === 'RFID_READER' && d.status === 'ONLINE') },
    scaleDevices () { return (this.v56Devices || []).filter(d => d.deviceType === 'SCALE' && d.status === 'ONLINE') }
  },
  async created () {
    try {
      this.meta = await v56Meta()
      const d = await devicePage({ pageNum: 1, pageSize: 100 })
      this.v56Devices = d.records || []
    } catch (e) { this.meta = {}; this.v56Devices = [] }
    await Promise.all([this.loadVoices(), this.loadPtls(), this.loadRfid(), this.loadScale(), this.loadSorts()])
  },
  methods: {
    async loadVoices () { try { const r = await voicePage(this.vq); this.voices = r.records || [] } catch (e) { this.voices = [] } },
    async loadPtls () { try { const r = await ptlTagPage(this.pq); this.ptls = r.records || [] } catch (e) { this.ptls = [] } },
    async loadRfid () { try { const r = await rfidPage({ pageNum: 1, pageSize: 20 }); this.rfids = r.records || [] } catch (e) { this.rfids = [] } },
    async loadScale () { try { const r = await scalePage({ pageNum: 1, pageSize: 20 }); this.scales = r.records || [] } catch (e) { this.scales = [] } },
    async loadSorts () { try { const r = await sortPage(this.sq); this.sorts = r.records || [] } catch (e) { this.sorts = [] } },
    async submitVoice () {
      if (!this.vform.deviceId || !this.vform.pickTaskNo) return this.$message.warning('请选择设备并填写拣货任务号')
      try { const r = await voiceCreate(this.vform); this.$message.success('会话已创建：' + r.sessionNo); this.voiceCreateVisible = false; this.loadVoices() } catch (e) { /* ignore */ }
    },
    async showVoice (row) {
      try { this.voiceDetail = await voiceDetail(row.sessionNo) || {}; this.voiceDetailVisible = true } catch (e) { /* ignore */ }
    },
    async doVoiceConfirm (sessionNo, step) {
      try {
        const r = await voiceConfirm({ sessionNo, stepNo: step.stepNo, spokenCode: step.expectedCode })
        this.$message.success('复诵确认成功：' + r.status)
        await this.showVoice({ sessionNo })
        this.loadVoices()
      } catch (e) { /* ignore */ }
    },
    async doVoiceCancel (row) {
      try { await voiceCancel({ sessionNo: row.sessionNo }); this.$message.success('会话已取消'); this.loadVoices() } catch (e) { /* ignore */ }
    },
    openLight (row) { this.lform = { tagCode: row.tagCode, pickQty: 1, taskNo: '' }; this.lightVisible = true },
    async submitLight () {
      try { await ptlLight(this.lform); this.$message.success('标签已点亮'); this.lightVisible = false; await this.loadPtls(); const s = await ptlSignalPage({ pageNum: 1, pageSize: 20 }); this.signals = s.records || [] } catch (e) { /* ignore */ }
    },
    async doPtlConfirm (row) {
      try { await ptlConfirm({ tagCode: row.tagCode }); this.$message.success('标签已确认'); await this.loadPtls(); const s = await ptlSignalPage({ pageNum: 1, pageSize: 20 }); this.signals = s.records || [] } catch (e) { /* ignore */ }
    },
    async doPtlOff (row) {
      try { await ptlOff({ tagCode: row.tagCode }); this.$message.success('标签已熄灭'); await this.loadPtls(); const s = await ptlSignalPage({ pageNum: 1, pageSize: 20 }); this.signals = s.records || [] } catch (e) { /* ignore */ }
    },
    async submitRfid () {
      if (!this.rform.deviceId || !this.rform.epc) return this.$message.warning('请选择读写器并填写 EPC')
      try {
        const fn = this.rform.action === 'WRITE' ? rfidWrite : rfidRead
        await fn(this.rform)
        this.$message.success('RFID 模拟采集已记录')
        this.rfidVisible = false
        this.loadRfid()
      } catch (e) { /* ignore */ }
    },
    async submitScale () {
      if (!this.sform.deviceId || !this.sform.grossWeight) return this.$message.warning('请选择电子秤并填写毛重')
      try { const r = await scaleRead(this.sform); this.$message.success('净重 ' + r.netWeight + ' kg 已采集'); this.scaleVisible = false; this.loadScale() } catch (e) { /* ignore */ }
    },
    async submitSort () {
      if (!this.tform.wallId || !this.tform.skuId || !this.tform.planQty || !this.tform.tag1) return this.$message.warning('请填写播种墙、SKU、总量与格口标签')
      const payload = {
        wallId: this.tform.wallId, skuId: this.tform.skuId, planQty: this.tform.planQty,
        waveNo: this.tform.waveNo,
        slots: [{ slotNo: 1, tagCode: this.tform.tag1, orderNo: this.tform.order1 || 'OUT-DEMO-1', planQty: this.tform.qty1 || this.tform.planQty }]
      }
      try { const r = await sortTaskCreate(payload); this.$message.success('播种任务已创建：' + r.taskNo); this.sortVisible = false; this.loadSorts() } catch (e) { /* ignore */ }
    },
    async showSort (row) {
      try { this.sortDetail = await sortDetail(row.taskNo) || {}; this.sortDetailVisible = true } catch (e) { /* ignore */ }
    },
    async doSortSlotConfirm (taskNo, slot) {
      try {
        await ptlLight({ tagCode: slot.tagCode, pickQty: slot.planQty, taskNo })
        await sortSlotConfirm({ taskNo, slotNo: slot.slotNo })
        this.$message.success('格口播种确认成功')
        await this.showSort({ taskNo })
        await this.loadPtls()
        this.loadSorts()
      } catch (e) { /* ignore */ }
    },
    async doSortCancel (row) {
      try { await sortCancel({ taskNo: row.taskNo }); this.$message.success('播种任务已取消'); this.loadSorts() } catch (e) { /* ignore */ }
    }
  }
}
</script>

<style scoped>
.v56-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v56-head { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 14px; }
.v56-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v56-head p { margin: 0; font-size: 12px; color: #64748b; }
.box { border-radius: 8px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; }
.danger-text { color: #f56c6c; }
.sub-title { font-size: 13px; font-weight: 600; color: #334155; margin-bottom: 8px; }
</style>
