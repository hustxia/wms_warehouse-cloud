/**
 * A4 单据打印统一工具
 *
 * 所有单据（入库单 / 出库单 / 盘点单 / 移库单 / 拣货任务 / 面单 / 质检报告）
 * 统一走本工具输出完整 A4 HTML 文档，避免直接 document.write 页面片段导致
 * 样式丢失、表格超宽被截断、多页无表头、未设置 @page 尺寸等问题。
 */

const A4_CSS = `
@page { size: A4 portrait; margin: 12mm 10mm; }
* { box-sizing: border-box; }
html, body {
  margin: 0; padding: 0; background: #fff; color: #111827;
  font-family: "Microsoft YaHei", "PingFang SC", "SimSun", Arial, sans-serif;
  font-size: 11px; line-height: 1.5; -webkit-print-color-adjust: exact; print-color-adjust: exact;
}
.a4-sheet { width: 100%; max-width: 190mm; margin: 0 auto; }
.a4-head { border-bottom: 2px solid #1f2937; padding-bottom: 8px; margin-bottom: 10px; overflow: hidden; }
.a4-title { font-size: 19px; font-weight: 700; letter-spacing: 2px; float: left; }
.a4-org { font-size: 11px; color: #4b5563; text-align: right; }
.a4-sub { font-size: 10px; color: #6b7280; text-align: right; margin-top: 3px; }
.a4-clear { clear: both; }
.a4-meta {
  display: grid; grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 4px 16px; margin-bottom: 10px; font-size: 11px;
}
.a4-meta span { display: block; overflow-wrap: anywhere; }
.a4-meta b { color: #374151; font-weight: 600; }
.a4-table { width: 100%; border-collapse: collapse; table-layout: fixed; font-size: 10px; margin-bottom: 10px; }
.a4-table th, .a4-table td {
  border: 1px solid #9ca3af; padding: 5px 6px; text-align: left;
  word-break: break-all; overflow-wrap: anywhere; vertical-align: middle;
}
.a4-table th { background: #f3f4f6; font-weight: 700; text-align: center; }
.a4-table td.num, .a4-table th.num { text-align: right; }
.a4-table td.center { text-align: center; }
.a4-table td.empty { text-align: center; color: #6b7280; padding: 14px 0; }
thead { display: table-header-group; }
tfoot { display: table-footer-group; }
tr { page-break-inside: avoid; break-inside: avoid; }
.a4-summary { font-size: 11px; margin: 6px 0 14px; color: #374151; }
.a4-summary b { color: #111827; }
.a4-sign {
  margin-top: 18px; display: grid; grid-template-columns: repeat(4, 1fr); gap: 10px;
  font-size: 11px; color: #374151; page-break-inside: avoid; break-inside: avoid;
}
.a4-sign div { border-top: 1px solid #9ca3af; padding-top: 5px; }
.a4-foot {
  margin-top: 14px; border-top: 1px solid #d1d5db; padding-top: 5px;
  font-size: 9px; color: #6b7280; display: flex; justify-content: space-between;
}
.a4-label-wrap { text-align: center; padding-top: 6mm; }
.a4-label-wrap > * { display: inline-block; text-align: left; }
@media print { .no-print { display: none !important; } }
`

export function escapeHtml(v) {
  return String(v === null || v === undefined ? '' : v)
    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;').replace(/'/g, '&#39;')
}

function nowText() {
  const d = new Date()
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

/**
 * 构造 A4 单据表格式正文（不含 html/head/body）
 * @param {Object} opt
 * @param {string} opt.title 单据名称，如「入库单」
 * @param {string} opt.docNo 单号
 * @param {string[]} opt.metaLines 表头元信息行
 * @param {Array<{label:string,align?:string}>} opt.columns 明细列
 * @param {Array<Object>} opt.rows 明细行（值已按列顺序排列的数组，或对象）
 * @param {string[]} opt.summaryLines 合计行（可选）
 * @param {string[]} opt.signLabels 签字栏（默认 制单/审核/经办/收货）
 */
export function buildA4DocBody(opt) {
  const title = escapeHtml(opt.title || 'WMS 单据')
  const docNo = escapeHtml(opt.docNo || '-')
  const meta = (opt.metaLines || []).map(m => `<span>${escapeHtml(m)}</span>`).join('')
  const columns = opt.columns || []
  const rows = opt.rows || []
  const summaryLines = opt.summaryLines || []
  const signLabels = opt.signLabels || ['制单', '审核', '经办', '签收']

  const ths = columns.map(c => `<th class="${c.align === 'right' ? 'num' : ''}">${escapeHtml(c.label)}</th>`).join('')
  const trs = rows.length
    ? rows.map(r => {
        const cells = (Array.isArray(r) ? r : columns.map(c => r[c.prop])).map((v, i) => {
          const c = columns[i] || {}
          const cls = c.align === 'right' ? 'num' : (c.align === 'center' ? 'center' : '')
          return `<td class="${cls}">${escapeHtml(v === null || v === undefined || v === '' ? '-' : v)}</td>`
        }).join('')
        return `<tr>${cells}</tr>`
      }).join('')
    : `<tr><td class="empty" colspan="${Math.max(columns.length, 1)}">无明细</td></tr>`

  const summaryHtml = summaryLines.length
    ? `<div class="a4-summary">${summaryLines.map(s => `<div>${escapeHtml(s)}</div>`).join('')}</div>`
    : ''
  const signHtml = signLabels.length
    ? `<div class="a4-sign">${signLabels.map(s => `<div>${escapeHtml(s)}：____________</div>`).join('')}</div>`
    : ''

  return `
    <div class="a4-head">
      <div class="a4-title">${title}</div>
      <div class="a4-org">仓储管理系统（WMS）</div>
      <div class="a4-sub">单号：${docNo}</div>
      <div class="a4-clear"></div>
    </div>
    <div class="a4-meta">${meta}</div>
    <table class="a4-table">
      <thead><tr>${ths}</tr></thead>
      <tbody>${trs}</tbody>
    </table>
    ${summaryHtml}
    ${signHtml}
    <div class="a4-foot"><span>打印时间：${nowText()}</span><span>A4 标准单据 · 由 WMS 自动生成</span></div>
  `
}

/**
 * 输出完整 A4 HTML 文档并触发打印；若浏览器拦截弹窗则自动降级到隐藏 iframe 打印。
 * @param {string} bodyHtml 正文 HTML
 * @param {string} title 打印窗口标题
 * @param {string} extraStyle 附加样式（如面单自身样式）
 */
export function printA4Html(bodyHtml, title = 'WMS 单据', extraStyle = '') {
  const doc = `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">` +
    `<title>${escapeHtml(title)}</title><style>${A4_CSS}\n${extraStyle || ''}</style></head>` +
    `<body><div class="a4-sheet">${bodyHtml}</div></body></html>`

  // 统一用离屏 A4 iframe（srcdoc）承载完整文档：
  // 相比 window.open + document.write，不会被浏览器弹窗拦截，也不会在部分内核/无头环境
  // 被重置为空白 about:blank；iframe 内同样完整应用 @page A4 与分页样式。
  const frame = document.createElement('iframe')
  frame.setAttribute('aria-hidden', 'true')
  frame.style.cssText = 'position:fixed;left:-9999px;top:0;width:210mm;height:297mm;border:0;'
  frame.srcdoc = doc
  document.body.appendChild(frame)
  const fire = () => {
    setTimeout(() => {
      try { frame.contentWindow && frame.contentWindow.print() } catch (e) { /* 忽略打印取消 */ }
      setTimeout(() => { if (frame.parentNode) frame.parentNode.removeChild(frame) }, 60000)
    }, 200)
  }
  if (frame.contentWindow) frame.contentWindow.addEventListener('load', fire, { once: true })
  else setTimeout(fire, 200)
  return true
}
