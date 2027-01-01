<template>
  <div class="v60-page">
    <div class="v60-head">
      <div>
        <h2>V6.0 阶梯计费</h2>
        <p>区间阶梯列转行 · 与 V4.0 计费规则表共用 · 新增/调整档位零 DDL</p>
      </div>
    </div>

    <el-card shadow="never" class="box">
      <div class="bar">
        <el-select v-model="q.ruleId" size="small" clearable placeholder="计费规则" style="width: 220px">
          <el-option v-for="r in billingRules" :key="r.id" :label="r.feeName + ' (#' + r.id + ')'" :value="r.id" />
        </el-select>
        <el-input v-model="q.feeType" size="small" clearable placeholder="计费项" style="width: 150px" />
        <el-button size="small" type="primary" @click="load">查询</el-button>
        <el-button size="small" @click="reset">重置</el-button>
        <el-button size="small" type="success" @click="openTier">新增阶梯区间</el-button>
      </div>
      <el-table :data="tiers" size="mini" border v-loading="loading">
        <el-table-column prop="id" label="区间ID" width="110" />
        <el-table-column prop="ruleId" label="规则ID" width="100" />
        <el-table-column prop="feeType" label="计费项" width="150" />
        <el-table-column prop="minQty" label="下限(含)" width="110" />
        <el-table-column label="上限(不含)" width="110">
          <template slot-scope="{ row }">{{ row.maxQty == null ? '无上限' : row.maxQty }}</template>
        </el-table-column>
        <el-table-column prop="unitPrice" label="单价(¥)" width="110" />
        <el-table-column label="计费口径" width="160">
          <template slot-scope="{ row }">{{ labelOf(TIER_CALC_MODES, row.calcMode) }}</template>
        </el-table-column>
        <el-table-column label="启用" width="80">
          <template slot-scope="{ row }">
            <el-tag size="mini" :type="row.enabled === 1 ? 'success' : 'info'">{{ row.enabled === 1 ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="remark" label="说明" min-width="180" />
        <el-table-column label="操作" width="90">
          <template slot-scope="{ row }">
            <el-button size="mini" type="text" @click="openTier(row)">编辑</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager"><el-pagination small layout="total,prev,pager,next" :total="total" :current-page="q.pageNum" :page-size="q.pageSize" @current-change="p => { q.pageNum = p; load() }" /></div>
    </el-card>

    <el-card shadow="never" class="box">
      <div class="sub-head">阶梯试算（决策留痕）</div>
      <div class="bar">
        <el-select v-model="calc.ruleId" size="small" style="width: 220px">
          <el-option v-for="r in billingRules" :key="r.id" :label="r.feeName + ' (#' + r.id + ')'" :value="r.id" />
        </el-select>
        <el-select v-model="calc.calcMode" size="small" style="width: 170px">
          <el-option v-for="o in calcOpts" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-input v-model="calc.qty" size="small" placeholder="计费数量" style="width: 140px" />
        <el-button size="small" type="primary" @click="doCalc">试算金额</el-button>
        <span class="muted" v-if="calcResult">结果：<b style="color:#e1251b">¥{{ calcResult.amount }}</b> · 落档单价 ¥{{ calcResult.unitPrice }} · {{ (calcResult.segments || []).length }} 段</span>
      </div>
      <el-table v-if="calcResult" :data="calcResult.segments || []" size="mini" border>
        <el-table-column prop="minQty" label="下限" width="110" />
        <el-table-column prop="maxQty" label="上限" width="110" />
        <el-table-column prop="unitPrice" label="单价" width="110" />
        <el-table-column prop="qty" label="计费量" width="110" />
        <el-table-column prop="amount" label="分段金额" width="120" />
      </el-table>
    </el-card>

    <el-dialog title="阶梯区间（列转行，零 DDL）" :visible.sync="tierVisible" width="620px">
      <el-form size="small" label-width="120px">
        <el-form-item label="计费规则ID">
          <el-select v-model="tf.ruleId" style="width: 100%" :disabled="!!tf.id">
            <el-option v-for="r in billingRules" :key="r.id" :label="r.feeName + ' (#' + r.id + ')'" :value="r.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="计费项 / 货主">
          <el-input v-model="tf.feeType" placeholder="与规则表一致" style="width: 45%" />
          <el-input v-model="tf.ownerId" placeholder="0=通用" style="width: 45%; margin-left: 10px" />
        </el-form-item>
        <el-form-item label="下限 / 上限">
          <el-input v-model="tf.minQty" placeholder="下限(含)" style="width: 45%" />
          <el-input v-model="tf.maxQty" placeholder="上限(不含，空=无上限)" style="width: 45%; margin-left: 10px" />
        </el-form-item>
        <el-form-item label="单价 / 口径">
          <el-input v-model="tf.unitPrice" placeholder="单价" style="width: 45%" />
          <el-select v-model="tf.calcMode" style="width: 45%; margin-left: 10px">
            <el-option v-for="o in calcOpts" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="说明">
          <el-input v-model="tf.remark" />
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="tierVisible = false">取消</el-button>
        <el-button size="small" type="primary" @click="submitTier">保存区间</el-button>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import { v60Meta, billingTierPage, billingTierSave, billingTierCalc, TIER_CALC_MODES, labelOf, optionOf } from '@/api/wms_v60'

const emptyTier = () => ({
  id: null, ruleId: 601001, ownerId: 0, feeType: 'TIER_STORAGE',
  minQty: 0, maxQty: '', unitPrice: '', calcMode: 'TIERED_PROGRESSIVE', remark: ''
})

export default {
  name: 'V60Billing',
  data () {
    return {
      TIER_CALC_MODES, labelOf, calcOpts: optionOf(TIER_CALC_MODES),
      billingRules: [], q: { pageNum: 1, pageSize: 10, ruleId: '', feeType: '' },
      tiers: [], total: 0, loading: false, tierVisible: false, tf: emptyTier(),
      calc: { ruleId: 601001, calcMode: 'TIERED_PROGRESSIVE', qty: '150' }, calcResult: null
    }
  },
  created () {
    v60Meta().then(m => {
      const rules = (m && m.billingRules) || []
      this.billingRules = rules
      // V4.0 计费规则在前，默认试算/新增档位必须命中带阶梯区间的 V6.0 规则
      const tierRule = rules.find(r => String(r.id) === '601001' || r.feeType === 'TIER_STORAGE') || rules[0]
      if (tierRule) { this.calc.ruleId = tierRule.id; this.tf.ruleId = tierRule.id; this.tf.feeType = tierRule.feeType }
    }).catch(() => {})
    this.load()
  },
  methods: {
    async load () {
      this.loading = true
      try { const r = await billingTierPage({ ...this.q }); this.tiers = r.records || []; this.total = r.total || 0 } catch (e) { /* ignore */ }
      this.loading = false
    },
    reset () { this.q = { pageNum: 1, pageSize: 10, ruleId: '', feeType: '' }; this.load() },
    openTier (row) { this.tf = row ? { ...row, maxQty: row.maxQty == null ? '' : row.maxQty } : emptyTier(); this.tierVisible = true },
    async submitTier () {
      const f = this.tf
      if (!f.ruleId || !f.feeType || f.minQty === '' || f.minQty == null || !f.unitPrice) {
        return this.$message.warning('请填写计费规则、计费项、下限与单价')
      }
      try { await billingTierSave({ ...f }); this.$message.success('阶梯区间已保存，零 DDL'); this.tierVisible = false; this.load() } catch (e) { /* ignore */ }
    },
    async doCalc () {
      if (!this.calc.qty) return this.$message.warning('请填写计费数量')
      try { this.calcResult = await billingTierCalc({ ...this.calc }) } catch (e) { /* ignore */ }
    }
  }
}
</script>

<style scoped>
.v60-page { padding: 16px 20px 32px; background: #f5f7fb; min-height: 100%; }
.v60-head { margin-bottom: 14px; }
.v60-head h2 { margin: 0 0 6px; font-size: 20px; color: #1e293b; }
.v60-head p { margin: 0; font-size: 12px; color: #64748b; }
.box { border-radius: 8px; margin-bottom: 12px; }
.bar { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; flex-wrap: wrap; }
.muted { color: #94a3b8; font-size: 11px; }
.sub-head { margin: 0 0 8px; font-size: 13px; color: #475569; font-weight: 600; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }
</style>
