<template>
  <div class="v80-page">
    <div class="v80-head">
      <div>
        <h2>序列号规则与分配</h2>
        <p>M1-13 规则（前缀 / 位数 / 校验位 / 流水位，加规则零 DDL）· 生成结果只写既有台账 wms_sn_registry · M10-8 分配与拣货/复核校验（is_serial=0 不生成，is_serial=1 少扫必拦）</p>
      </div>
      <div>
        <el-button size="small" type="primary" @click="openCreate">新增规则</el-button>
        <el-button size="small" @click="reload">刷新</el-button>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <div class="bar">
        <el-input v-model="q.ruleCode" size="small" clearable placeholder="规则编码" style="width: 170px" />
        <el-input v-model="q.ruleName" size="small" clearable placeholder="规则名称" style="width: 190px" />
        <el-select v-model="q.skuId" size="small" clearable filterable placeholder="SKU（0 = 通用兜底）" style="width: 220px">
          <el-option v-for="s in skus" :key="s.id" :label="s.skuCode + ' ' + (s.skuName || '')" :value="s.id" />
        </el-select>
        <el-select v-model="q.status" size="small" clearable placeholder="状态" style="width: 120px">
          <el-option v-for="o in statusOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-button size="small" type="primary" @click="load">查询</el-button>
        <el-button size="small" @click="reset">重置</el-button>
      </div>
      <el-table :data="records" size="mini" border v-loading="loading">
        <el-table-column prop="ruleCode" label="规则编码" min-width="160" />
        <el-table-column prop="ruleName" label="规则名称" min-width="200" />
        <el-table-column label="适用 SKU" min-width="190">
          <template slot-scope="{ row }">
            {{ skuLabel(row.skuId) }}
          </template>
        </el-table-column>
        <el-table-column prop="prefix" label="前缀" width="90" />
        <el-table-column label="日期段" width="130">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(DATE_PARTS, row.datePart)">{{ labelOf(DATE_PARTS, row.datePart) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="seqWidth" label="流水位" width="90" class-name="num" />
        <el-table-column label="总位数" width="90" class-name="num">
          <template slot-scope="{ row }">{{ Number(row.totalLen) === 0 ? '不校验' : row.totalLen }}</template>
        </el-table-column>
        <el-table-column label="校验位" width="100">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="Number(row.checkDigit) === 1 ? 'success' : 'info'">{{ Number(row.checkDigit) === 1 ? 'MOD10' : '无' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="seqNext" label="下一个流水" width="110" class-name="num" />
        <el-table-column label="状态" width="90">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="typeOf(ENABLE_STATUSES, row.status)">{{ labelOf(ENABLE_STATUSES, row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="140">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" @click="openEdit(row)">编辑</el-button>
            <el-button size="mini" type="text" style="color: #f56c6c" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager">
        <el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize"
          @current-change="p => { q.pageNum = p; load() }" />
      </div>
    </el-card>

    <div class="grid">
      <el-card shadow="never" class="inner">
        <div class="sub-head">M1-13 按规则生成 SN（写唯一台账 wms_sn_registry）</div>
        <el-form size="small" label-width="100px">
          <el-form-item label="SKU" required>
            <el-select v-model="gen.skuId" filterable placeholder="选择 SKU" style="width: 100%">
              <el-option v-for="s in skus" :key="s.id" :label="s.skuCode + ' ' + (s.skuName || '') + (Number(s.isSerial) === 1 ? ' [序列号]' : ' [非序列号]')" :value="s.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="规则">
            <el-select v-model="gen.ruleCode" clearable placeholder="不选=按 SKU 自动匹配" style="width: 100%">
              <el-option v-for="r in records" :key="r.id" :label="r.ruleCode + ' / ' + r.ruleName" :value="r.ruleCode" />
            </el-select>
          </el-form-item>
          <el-form-item label="货主" required>
            <el-select v-model="gen.ownerId" filterable placeholder="选择货主" style="width: 100%">
              <el-option v-for="o in owners" :key="o.id" :label="o.label || o.id" :value="o.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="仓库" required>
            <el-select v-model="gen.warehouseId" filterable placeholder="选择仓库" style="width: 100%">
              <el-option v-for="w in warehouses" :key="w.id" :label="w.label || w.id" :value="w.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="生成数量" required>
            <el-input v-model="gen.qty" placeholder="1 ~ 2000" />
          </el-form-item>
          <el-form-item label="关联单号">
            <el-input v-model="gen.docNo" placeholder="选填，写进台账 doc_no" />
          </el-form-item>
          <el-form-item label="批次号">
            <el-input v-model="gen.batchNo" placeholder="选填" />
          </el-form-item>
          <el-form-item label="">
            <el-button size="small" type="primary" :loading="generating" @click="doGenerate">生成 SN</el-button>
            <span class="muted" style="margin-left: 8px">requestId 幂等，重复提交不重复落库</span>
          </el-form-item>
        </el-form>
        <div v-if="genResult" class="snap">
          <div>
            <b>生成结果：</b>
            <el-tag size="mini" :type="genResult.generated ? 'success' : 'info'">{{ genResult.generated ? ('共 ' + genResult.count + ' 个') : '未生成' }}</el-tag>
            <span v-if="genResult.replayed" class="chip">已按 requestId 回放</span>
            <span v-if="genResult.ruleCode" class="chip">规则 {{ genResult.ruleCode }}</span>
            <span v-if="genResult.seqFrom" class="chip">流水 {{ genResult.seqFrom }} ~ {{ genResult.seqTo }}</span>
          </div>
          <div v-if="genResult.hint" class="muted">{{ genResult.hint }}</div>
          <el-input v-if="genResult.snCodes && genResult.snCodes.length" type="textarea" :rows="4" :value="(genResult.snCodes || []).join('\n')" readonly />
        </div>
      </el-card>

      <el-card shadow="never" class="inner">
        <div class="sub-head">M10-8 SN 分配与拣货/复核校验（只动 SN 台账，不动库存数量）</div>
        <el-form size="small" label-width="100px">
          <el-form-item label="单据号">
            <el-input v-model="alloc.docNo" placeholder="分配/校验都按单据号" />
          </el-form-item>
          <el-form-item label="SKU" required>
            <el-select v-model="alloc.skuId" filterable placeholder="选择 SKU" style="width: 100%">
              <el-option v-for="s in skus" :key="s.id" :label="s.skuCode + ' ' + (s.skuName || '')" :value="s.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="货主">
            <el-select v-model="alloc.ownerId" filterable placeholder="分配时必填" style="width: 100%">
              <el-option v-for="o in owners" :key="o.id" :label="o.label || o.id" :value="o.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="仓库">
            <el-select v-model="alloc.warehouseId" filterable clearable placeholder="选填，限定在该仓分配" style="width: 100%">
              <el-option v-for="w in warehouses" :key="w.id" :label="w.label || w.id" :value="w.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="数量" required>
            <el-input v-model="alloc.qty" placeholder="应扫 / 应分配数量" />
          </el-form-item>
          <el-form-item label="">
            <el-button size="small" type="primary" :loading="allocating" @click="doAllocate">分配 SN</el-button>
            <el-button size="small" @click="fillScanned">带入已分配 SN</el-button>
          </el-form-item>
          <el-form-item label="校验阶段">
            <el-radio-group v-model="verifyStage">
              <el-radio-button label="PICK">拣货</el-radio-button>
              <el-radio-button label="CHECK">复核</el-radio-button>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="扫描 SN">
            <el-input v-model="snText" type="textarea" :rows="4" placeholder="每行一个 SN，或用逗号/空格分隔" />
          </el-form-item>
          <el-form-item label="">
            <el-button size="small" type="primary" :loading="verifying" @click="doVerify">执行 SN 校验</el-button>
            <span class="muted" style="margin-left: 8px">只读端点；is_serial=1 时少扫/多扫/重复扫/串货都会拦截</span>
          </el-form-item>
        </el-form>
        <div v-if="allocResult" class="snap">
          <div>
            <b>分配结果：</b>
            <el-tag size="mini" :type="allocResult.allocated ? 'success' : 'info'">{{ allocResult.allocated ? ('已分配 ' + allocResult.qty + ' 个') : '未分配' }}</el-tag>
            <span v-if="allocResult.replayed" class="chip">已按 requestId 回放</span>
          </div>
          <div v-if="allocResult.hint" class="muted">{{ allocResult.hint }}</div>
          <el-input v-if="allocResult.snCodes && allocResult.snCodes.length" type="textarea" :rows="3" :value="(allocResult.snCodes || []).join('\n')" readonly />
        </div>
        <div v-if="verifyResult" class="snap">
          <div>
            <b>校验结果：</b>
            <el-tag size="mini" :type="verifyResult.passed ? 'success' : 'danger'">{{ verifyResult.passed ? '通过' : '拦截' }}</el-tag>
            <span class="chip">阶段 {{ labelOf(SN_STAGES, verifyResult.stage) }}</span>
            <span class="chip">应扫 {{ verifyResult.required }} / 实扫 {{ verifyResult.scanned }}</span>
          </div>
          <div v-if="verifyResult.hint" class="muted">{{ verifyResult.hint }}</div>
        </div>
      </el-card>
    </div>

    <el-dialog :title="form.id ? '编辑 SN 规则' : '新增 SN 规则'" :visible.sync="formVisible" width="580px">
      <el-form size="small" label-width="110px">
        <el-form-item label="规则编码" required>
          <el-input v-model="form.ruleCode" maxlength="64" placeholder="如 SNR-DEFAULT" />
        </el-form-item>
        <el-form-item label="规则名称" required>
          <el-input v-model="form.ruleName" maxlength="128" />
        </el-form-item>
        <el-form-item label="适用 SKU">
          <el-select v-model="form.skuId" filterable clearable placeholder="留空 = 全 SKU 通用兜底" style="width: 100%">
            <el-option v-for="s in skus" :key="s.id" :label="s.skuCode + ' ' + (s.skuName || '')" :value="s.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="前缀">
          <el-input v-model="form.prefix" maxlength="16" placeholder="0~16 位大写字母/数字，如 SN" />
        </el-form-item>
        <el-form-item label="日期段">
          <el-select v-model="form.datePart" style="width: 100%">
            <el-option v-for="o in datePartOptions" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="流水位" required>
          <el-input v-model="form.seqWidth" placeholder="4 ~ 12，左补 0 的位宽" />
        </el-form-item>
        <el-form-item label="总位数">
          <el-input v-model="form.totalLen" placeholder="0 = 不校验；8 ~ 32 时生成必须等长" />
        </el-form-item>
        <el-form-item label="校验位">
          <el-radio-group v-model="form.checkDigit">
            <el-radio :label="0">不追加</el-radio>
            <el-radio :label="1">追加 MOD10 校验位</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="状态">
          <el-radio-group v-model="form.status">
            <el-radio :label="1">启用</el-radio>
            <el-radio :label="0">停用</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.remark" type="textarea" :rows="2" maxlength="255" />
        </el-form-item>
        <el-form-item label="下一个流水">
          <!-- 流水号由服务端原子递增，前端只读 -->
          <el-input :value="form.id ? '服务端维护，不可改写' : '保存后从 1 开始'" disabled />
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="formVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="saving" @click="submit">保存</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import {
  DATE_PARTS, SN_STAGES, ENABLE_STATUSES, labelOf, typeOf, optionOf,
  v80Meta, refOptions, snRulePage, snRuleSave, snRuleRemove,
  snGenerate, snAllocate, snVerify, snAllocatedList
} from './api'

export default {
  name: 'V80MasterSnRule',
  data() {
    return {
      DATE_PARTS,
      SN_STAGES,
      ENABLE_STATUSES,
      skus: [],
      owners: [],
      warehouses: [],
      q: { ruleCode: '', ruleName: '', skuId: '', status: '', pageNum: 1, pageSize: 20 },
      records: [],
      total: 0,
      loading: false,
      formVisible: false,
      saving: false,
      form: this.blankForm(),
      gen: { skuId: '', ruleCode: '', ownerId: '', warehouseId: '', qty: '1', docNo: '', batchNo: '' },
      generating: false,
      genResult: null,
      alloc: { docNo: '', skuId: '', ownerId: '', warehouseId: '', qty: '1' },
      allocating: false,
      allocResult: null,
      verifyStage: 'PICK',
      snText: '',
      verifying: false,
      verifyResult: null
    }
  },
  computed: {
    statusOptions() { return optionOf(ENABLE_STATUSES) },
    datePartOptions() { return optionOf(DATE_PARTS) }
  },
  created() {
    this.reload()
  },
  methods: {
    labelOf,
    typeOf,
    blankForm() {
      return {
        id: '', ruleCode: '', ruleName: '', skuId: '', prefix: 'SN', datePart: 'YYMMDD',
        seqWidth: '6', totalLen: '0', checkDigit: 0, status: 1, remark: ''
      }
    },
    skuLabel(skuId) {
      if (String(skuId) === '0' || !skuId) {
        return '全 SKU 通用（兜底）'
      }
      const s = this.skus.find(x => String(x.id) === String(skuId))
      return s ? (s.skuCode + ' ' + (s.skuName || '')) : ('SKU#' + skuId)
    },
    async reload() {
      const data = await v80Meta()
      this.skus = data.skus || []
      const refs = await refOptions()
      this.owners = refs.owners || []
      this.warehouses = refs.warehouses || []
      await this.load()
    },
    async load() {
      this.loading = true
      try {
        const data = await snRulePage(this.q)
        this.records = data.records || []
        this.total = data.total || 0
      } finally {
        this.loading = false
      }
    },
    reset() {
      this.q = { ruleCode: '', ruleName: '', skuId: '', status: '', pageNum: 1, pageSize: 20 }
      this.load()
    },
    openCreate() {
      this.form = this.blankForm()
      this.formVisible = true
    },
    openEdit(row) {
      this.form = {
        id: row.id,
        ruleCode: row.ruleCode,
        ruleName: row.ruleName,
        skuId: String(row.skuId) === '0' ? '' : row.skuId,
        prefix: row.prefix || '',
        datePart: row.datePart || 'NONE',
        seqWidth: String(row.seqWidth || 6),
        totalLen: String(row.totalLen || 0),
        checkDigit: Number(row.checkDigit) === 1 ? 1 : 0,
        status: Number(row.status) === 0 ? 0 : 1,
        remark: row.remark || ''
      }
      this.formVisible = true
    },
    async submit() {
      if (!this.form.ruleCode || !this.form.ruleName) {
        this.$message.warning('规则编码与规则名称不能为空')
        return
      }
      this.saving = true
      try {
        await snRuleSave({ ...this.form, skuId: this.form.skuId || 0 })
        this.$message.success('SN 规则已保存')
        this.formVisible = false
        await this.load()
      } finally {
        this.saving = false
      }
    },
    async remove(row) {
      await this.confirm('确认删除规则 ' + row.ruleCode + '？已生成的 SN 台账不受影响。')
      await snRuleRemove(row.id)
      this.$message.success('SN 规则已删除')
      await this.load()
    },
    confirm(msg) {
      return new Promise((resolve, reject) => {
        this.$confirm(msg, '提示', { type: 'warning' }).then(resolve).catch(reject)
      })
    },
    async doGenerate() {
      if (!this.gen.skuId || !this.gen.ownerId || !this.gen.warehouseId || !this.gen.qty) {
        this.$message.warning('SKU / 货主 / 仓库 / 生成数量都要填')
        return
      }
      this.generating = true
      try {
        this.genResult = await snGenerate(this.gen)
        if (this.genResult && this.genResult.generated === false) {
          this.$message.info(this.genResult.hint || '该 SKU 未开启序列号管理，未生成 SN')
        } else {
          this.$message.success('已生成 ' + (this.genResult ? this.genResult.count : 0) + ' 个 SN')
        }
        await this.load()
      } finally {
        this.generating = false
      }
    },
    async doAllocate() {
      if (!this.alloc.docNo || !this.alloc.skuId || !this.alloc.ownerId || !this.alloc.qty) {
        this.$message.warning('单据号 / SKU / 货主 / 数量都要填')
        return
      }
      this.allocating = true
      try {
        this.allocResult = await snAllocate(this.alloc)
        this.$message.success(this.allocResult && this.allocResult.allocated
          ? ('已分配 ' + this.allocResult.qty + ' 个 SN')
          : (this.allocResult.hint || '未分配 SN'))
      } finally {
        this.allocating = false
      }
    },
    async fillScanned() {
      if (!this.alloc.docNo) {
        this.$message.warning('先填单据号')
        return
      }
      const list = (await snAllocatedList(this.alloc.docNo, this.alloc.skuId || undefined)) || []
      this.snText = list.map(x => x.snCode).join('\n')
      this.$message.info('已带入 ' + list.length + ' 个已分配 SN')
    },
    async doVerify() {
      if (!this.alloc.skuId || !this.alloc.qty) {
        this.$message.warning('SKU 与数量都要填')
        return
      }
      this.verifying = true
      this.verifyResult = null
      try {
        this.verifyResult = await snVerify({
          skuId: this.alloc.skuId,
          qty: this.alloc.qty,
          docNo: this.alloc.docNo,
          stage: this.verifyStage,
          snCodes: this.snText
        })
        this.$message.success('SN 校验通过')
      } catch (e) {
        // 少扫 / 多扫 / 重复 / 串货：服务端按业务错误码拦截（全局拦截器已弹提示），这里保留现场供复核确认
        this.verifyResult = {
          passed: false,
          required: this.alloc.qty,
          scanned: (this.snText || '').split(/[\s,;]+/).filter(Boolean).length,
          stage: this.verifyStage,
          hint: (e && e.message) || 'SN 校验被拦截'
        }
      } finally {
        this.verifying = false
      }
    }
  }
}
</script>

<style scoped>
.v80-page { padding: 4px; }
.v80-head { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 12px; }
.v80-head h2 { margin: 0 0 4px; font-size: 18px; }
.v80-head p { margin: 0; color: #909399; font-size: 12px; line-height: 1.6; }
.box { margin-bottom: 12px; }
.bar { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 10px; }
.grid { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; }
.sub-head { font-weight: 600; font-size: 13px; margin-bottom: 10px; }
.pager { margin-top: 10px; text-align: right; }
.snap { background: #f5f7fa; border-radius: 4px; padding: 10px; margin-top: 8px; font-size: 12px; line-height: 1.9; }
.chip { display: inline-block; margin-left: 8px; padding: 0 6px; background: #ecf5ff; color: #409eff; border-radius: 3px; }
.muted { color: #909399; font-size: 12px; }
</style>
