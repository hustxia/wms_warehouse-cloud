<template>
  <span class="biz-a4-print">
    <el-button type="text" size="mini" class="biz-link mute" @click="open">打印</el-button>
    <el-dialog :title="title + ' · A4 打印预览'" :visible.sync="visible" width="780px" append-to-body>
      <div class="print-box">
        <div class="print-title">{{ title }}<span v-if="docNo"> · {{ docNo }}</span></div>
        <div class="print-meta"><span v-for="(m, i) in metaLines" :key="i">{{ m }}</span></div>
        <table class="print-table">
          <thead><tr><th v-for="(c, i) in columns" :key="i">{{ c.label }}</th></tr></thead>
          <tbody>
            <tr v-for="(r, ri) in rows" :key="ri">
              <td v-for="(c, ci) in columns" :key="ci">{{ cell(r, c) }}</td>
            </tr>
            <tr v-if="!rows.length"><td :colspan="columns.length" class="empty">无明细</td></tr>
          </tbody>
        </table>
      </div>
      <div slot="footer">
        <el-button size="small" @click="visible = false">关闭</el-button>
        <el-button size="small" type="primary" icon="el-icon-printer" @click="doPrint">A4 打印</el-button>
      </div>
    </el-dialog>
  </span>
</template>

<script>
import { buildA4DocBody, printA4Html } from '@/utils/a4-print'

/**
 * 通用 A4 单据打印入口：把当前页面列表 / 单据行按统一 A4 版式输出。
 * props.columns: [{ label, prop, formatter?: (row) => string, align?: 'right'|'center' }]
 */
export default {
  name: 'BizA4Print',
  props: {
    title: { type: String, required: true },
    columns: { type: Array, required: true },
    rows: { type: Array, default: () => [] },
    docNo: { type: String, default: '' },
    meta: { type: [Array, Function], default: () => [] },
    summary: { type: [Array, Function], default: () => [] },
    signLabels: { type: Array, default: () => ['制单', '审核', '经办', '签收'] }
  },
  data() {
    return { visible: false }
  },
  computed: {
    metaLines() {
      return typeof this.meta === 'function' ? (this.meta() || []) : (this.meta || [])
    },
    summaryLines() {
      return typeof this.summary === 'function' ? (this.summary() || []) : (this.summary || [])
    }
  },
  methods: {
    cell(row, col) {
      const v = col.formatter ? col.formatter(row) : row[col.prop]
      return v === null || v === undefined || v === '' ? '-' : v
    },
    open() { this.visible = true },
    doPrint() {
      const body = buildA4DocBody({
        title: this.title,
        docNo: this.docNo || '-',
        metaLines: this.metaLines,
        columns: this.columns.map(c => ({ label: c.label, align: c.align })),
        rows: this.rows.map(r => this.columns.map(c => this.cell(r, c))),
        summaryLines: this.summaryLines,
        signLabels: this.signLabels
      })
      printA4Html(body, `${this.title}${this.docNo ? ' ' + this.docNo : ''}`)
    }
  }
}
</script>

<style scoped>
.biz-link { color: #6b7280; padding: 0 4px; }
.print-box { background: #fff; border: 1px solid #e5e7eb; border-radius: 4px; padding: 16px; }
.print-title { font-size: 16px; font-weight: 600; color: #1f2937; margin-bottom: 8px; }
.print-meta { display: flex; flex-wrap: wrap; gap: 8px 16px; font-size: 12px; color: #6b7280; margin-bottom: 12px; }
.print-table { width: 100%; border-collapse: collapse; font-size: 12px; table-layout: fixed; }
.print-table th, .print-table td { border: 1px solid #e5e7eb; padding: 6px 8px; text-align: left; word-break: break-all; }
.print-table th { background: #f7f9fc; color: #374151; font-weight: 600; }
.print-table td.empty { text-align: center; color: #9aa3b5; }
</style>
