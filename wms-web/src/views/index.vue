<template>
  <div class="home">
    <!-- ===== 欢迎横幅 ===== -->
    <section class="hero">
      <div class="hero-grid"></div>
      <div class="hero-glow g1"></div>
      <div class="hero-glow g2"></div>

      <!-- 等距仓库箱堆装饰（纯 SVG 线框，不依赖图片资源） -->
      <svg class="hero-art" viewBox="0 0 360 240" fill="none" aria-hidden="true">
        <defs>
          <linearGradient id="boxTop" x1="0" y1="0" x2="1" y2="1">
            <stop offset="0" stop-color="#ffffff" stop-opacity="0.16" />
            <stop offset="1" stop-color="#ffffff" stop-opacity="0.04" />
          </linearGradient>
          <linearGradient id="boxHot" x1="0" y1="0" x2="1" y2="1">
            <stop offset="0" stop-color="#ff7a59" stop-opacity="0.85" />
            <stop offset="1" stop-color="#e1251b" stop-opacity="0.55" />
          </linearGradient>
        </defs>
        <g transform="translate(58 30)" stroke-linejoin="round">
          <!-- 地面等距网格 -->
          <g stroke="rgba(255,255,255,0.10)" stroke-width="1">
            <path d="M10 150 L162 76 L314 150 L162 224 Z" />
            <path d="M62 124 L214 198 M110 98 L262 172 M158 72 L310 146" />
            <path d="M214 124 L62 198 M262 98 L110 172 M310 72 L158 146" />
          </g>
          <!-- 底层左箱 -->
          <g stroke="rgba(255,255,255,0.34)" stroke-width="1.2">
            <polygon points="130,84 162,100 130,116 98,100" fill="url(#boxTop)" />
            <polygon points="98,100 130,116 130,148 98,132" fill="rgba(255,255,255,0.05)" />
            <polygon points="130,116 162,100 162,132 130,148" fill="rgba(255,255,255,0.02)" />
          </g>
          <!-- 底层右箱 -->
          <g stroke="rgba(255,255,255,0.34)" stroke-width="1.2">
            <polygon points="194,84 226,100 194,116 162,100" fill="url(#boxTop)" />
            <polygon points="162,100 194,116 194,148 162,132" fill="rgba(255,255,255,0.05)" />
            <polygon points="194,116 226,100 226,132 194,148" fill="rgba(255,255,255,0.02)" />
            <path d="M178 108 L178 140" stroke="rgba(255,255,255,0.18)" stroke-dasharray="3 3" />
          </g>
          <!-- 上层高亮箱 -->
          <g stroke="rgba(255,190,170,0.9)" stroke-width="1.4">
            <polygon points="130,52 162,68 130,84 98,68" fill="url(#boxHot)" />
            <polygon points="98,68 130,84 130,116 98,100" fill="rgba(225,37,27,0.35)" />
            <polygon points="130,84 162,68 162,100 130,116" fill="rgba(225,37,27,0.2)" />
            <path d="M113 60 L145 76 M145 60 L113 76" stroke="rgba(255,255,255,0.85)" stroke-width="1.3" />
          </g>
          <!-- 定位标记 -->
          <g transform="translate(232 46)" stroke="rgba(255,255,255,0.55)" stroke-width="1.3">
            <path d="M0 18 C0 18 12 8 12 -2 A12 12 0 0 0 -12 -2 C-12 8 0 18 0 18 Z" fill="rgba(255,255,255,0.08)" />
            <circle cx="0" cy="-2" r="4" fill="rgba(255,255,255,0.65)" stroke="none" />
          </g>
        </g>
      </svg>

      <div class="hero-main">
        <div class="hero-eyebrow">
          <span class="eyebrow-dot"></span>
          WAREHOUSE OPERATIONS · 仓储运营工作台
        </div>
        <h1 class="hero-title">{{ greeting }}，{{ userName }}</h1>
        <p class="hero-sub">{{ todayText }}<span class="hero-sep">·</span>全域库存、作业进度与异常预警一屏掌握</p>
        <div class="hero-meta">
          <span class="status-pill" :class="health">
            <i class="status-dot"></i>{{ healthText }}
          </span>
          <span class="hero-meta-item"><i class="el-icon-refresh"></i> 数据更新 {{ updatedAt || '--:--' }}</span>
        </div>
        <div class="hero-actions">
          <button class="h-act primary" @click="go('/v32/dashboard')">
            进入运营看板 <i class="el-icon-right"></i>
          </button>
          <button class="h-act" @click="go('/wms_warehouse/inbound/wms_inbound_order/list')">
            <i class="el-icon-download"></i> 入库单
          </button>
          <button class="h-act" @click="go('/wms_warehouse/outbound/wms_outbound_order/list')">
            <i class="el-icon-upload2"></i> 出库单
          </button>
          <button class="h-act" @click="go('/pda')">
            <i class="el-icon-mobile-phone"></i> PDA 作业台
          </button>
        </div>
      </div>
    </section>

    <!-- ===== 库存概览 ===== -->
    <div class="sec-head">
      <h2>库存概览</h2>
      <span>{{ caliber || '库存快照 + 近 30 天流水聚合' }}</span>
      <button class="sec-refresh" :class="{ spinning: loading }" title="刷新概览" @click="loadOverview()">
        <i class="el-icon-refresh"></i>
      </button>
    </div>
    <section class="kpi-grid">
      <div v-for="k in kpis" :key="k.key" class="kpi-card">
        <span class="kpi-bar" :style="{ background: k.color }"></span>
        <div class="kpi-top">
          <span class="kpi-label">{{ k.label }}</span>
          <span class="kpi-ico" :style="{ background: k.soft, color: k.color }"><i :class="k.icon"></i></span>
        </div>
        <div class="kpi-val">
          <span class="kpi-num">{{ fmt(k.value) }}</span>
          <span class="kpi-unit">{{ k.unit }}</span>
        </div>
        <div class="kpi-foot">{{ k.foot }}</div>
      </div>
    </section>

    <!-- 周转 / 流水 / 在途 -->
    <div class="mini-strip">
      <div class="mini">
        <span class="mini-label">30 天周转率</span>
        <span class="mini-val">{{ loaded ? fmt(turnover30d) + '%' : '--' }}</span>
      </div>
      <div class="mini">
        <span class="mini-label">30 天流水量</span>
        <span class="mini-val">{{ loaded ? fmt(txnQty30d) : '--' }} <em>件</em></span>
      </div>
      <div class="mini">
        <span class="mini-label">在途量</span>
        <span class="mini-val">{{ loaded ? fmt(inTransit) : '--' }} <em>件</em></span>
      </div>
      <div class="mini-tip">
        <i class="el-icon-info"></i> 概览数据取自库存服务实时快照，与对账口径同源；每 60 秒自动刷新
      </div>
    </div>

    <!-- ===== 作业流程 ===== -->
    <div class="sec-head">
      <h2>作业流程</h2>
      <span>从预约到发货的主链路，点击直达对应功能页</span>
    </div>
    <section class="flow-track">
      <div v-for="(s, i) in flowSteps" :key="s.path" class="flow-step" @click="go(s.path)">
        <span class="flow-idx">{{ i + 1 }}</span>
        <span class="flow-ico"><i :class="s.icon"></i></span>
        <span class="flow-txt">
          <span class="flow-name">{{ s.title }}</span>
          <span class="flow-hint">{{ s.hint }}</span>
        </span>
        <i v-if="i < flowSteps.length - 1" class="el-icon-right flow-arrow"></i>
      </div>
    </section>

    <!-- ===== 业务导航 ===== -->
    <div class="sec-head">
      <h2>业务导航</h2>
      <span>按业务链路组织 · {{ sections.length }} 个业务域 · {{ totalPages }} 个功能页</span>
    </div>
    <section class="nav-grid">
      <div v-for="g in sections" :key="g.key" class="nav-card">
        <div class="nav-card-head">
          <span class="nav-card-ico" :style="{ background: g.soft, color: g.color }"><i :class="g.icon"></i></span>
          <span class="nav-card-tt">
            <span class="nav-card-title">
              {{ g.title }}
              <em class="nav-card-count">{{ g.pages.length }}</em>
            </span>
            <span class="nav-card-desc">{{ g.desc }}</span>
          </span>
        </div>
        <div class="nav-links">
          <a
            v-for="p in g.pages"
            :key="p.path"
            class="nav-link"
            :href="'#' + p.path"
            @click.prevent="go(p.path)"
          >
            <span class="nav-link-dot" :style="{ background: g.color }"></span>
            <span class="nav-link-txt">{{ p.title }}</span>
            <i class="el-icon-right nav-link-arrow"></i>
          </a>
        </div>
      </div>
    </section>

    <footer class="home-foot">
      <span>wms_warehouse · 仓储管理系统 v4.0</span>
      <span>业务域 {{ sections.length }} 个 · 功能页 {{ totalPages }} 个</span>
    </footer>
  </div>
</template>

<script>
/**
 * 首页（运营工作台）。
 * 菜单树推导逻辑与 layout/index.vue 同源：都从路由表读，不能静态 import 路由表，
 * 否则与 Layout 循环依赖导致白屏（见 layout/index.vue 顶部注释）。
 * 业务分组来自 router/menu-groups.js，与侧栏共用同一份配置。
 */
import request from '@/utils/request'
import { FLOW_STEPS, buildMenuSections } from '@/router/menu-groups'

function buildMenu(routes, parentPath) {
  const list = []
  ;(routes || []).forEach(route => {
    if (!route || route.hidden) return
    const path = route.path && route.path.charAt(0) === '/'
      ? route.path
      : (parentPath + '/' + route.path).replace(/\/{2,}/g, '/')
    const children = buildMenu(route.children, path)
    const hasComponent = typeof route.component === 'function'
    if (!children.length && !hasComponent) return
    list.push({ path, title: (route.meta && route.meta.title) || route.name || path, children })
  })
  return list
}

function flattenLeaves(nodes, acc) {
  ;(nodes || []).forEach(n => {
    if (n.children && n.children.length) {
      flattenLeaves(n.children, acc)
    } else if (n.path) {
      acc.push({ path: n.path, title: n.title })
    }
  })
  return acc
}

/** hex -> rgba，用于给分组/指标色生成浅色底 */
function tint(hex, alpha) {
  const h = String(hex || '#4d7cfe').replace('#', '')
  const full = h.length === 3 ? h.split('').map(c => c + c).join('') : h
  const n = parseInt(full, 16)
  return `rgba(${(n >> 16) & 255}, ${(n >> 8) & 255}, ${n & 255}, ${alpha})`
}

export default {
  name: 'Home',
  data() {
    return {
      userName: localStorage.getItem('username') || '管理员',
      summary: {},
      caliber: '',
      turnover30d: null,
      txnQty30d: null,
      inTransit: null,
      loaded: false,
      loading: false,
      updatedAt: '',
      health: 'checking', // checking | up | down
      timer: null
    }
  },
  computed: {
    greeting() {
      const h = new Date().getHours()
      if (h < 6) return '夜深了'
      if (h < 9) return '早上好'
      if (h < 12) return '上午好'
      if (h < 14) return '中午好'
      if (h < 18) return '下午好'
      return '晚上好'
    },
    todayText() {
      const d = new Date()
      const week = ['星期日', '星期一', '星期二', '星期三', '星期四', '星期五', '星期六'][d.getDay()]
      return `${d.getFullYear()} 年 ${d.getMonth() + 1} 月 ${d.getDate()} 日 ${week}`
    },
    healthText() {
      if (this.health === 'up') return '服务运行正常'
      if (this.health === 'down') return '服务连接异常'
      return '正在检测服务状态'
    },
    sections() {
      const menus = buildMenu(this.$router.options.routes, '')
        .filter(m => m.path !== '/' && m.path !== '/home' && m.path !== '/login')
      return buildMenuSections(flattenLeaves(menus, []))
        .map(g => ({ ...g, soft: tint(g.color, 0.12) }))
    },
    totalPages() {
      return this.sections.reduce((n, g) => n + g.pages.length, 0)
    },
    flowSteps() {
      return FLOW_STEPS
    },
    kpis() {
      const s = this.summary || {}
      const has = this.loaded
      const v = key => (has && s[key] !== undefined && s[key] !== null ? Number(s[key]) : null)
      const onHand = v('onHand')
      const available = v('available')
      const allocated = v('allocated')
      const locked = v('locked')
      const expiring = v('expiring30')
      const slow = v('slowMoving90')
      const rate = (a, b) => (a !== null && b ? (a / b * 100).toFixed(1) + '%' : '--')
      const width = s.skuLocationRows
      return [
        { key: 'onHand', label: '在库量', icon: 'el-icon-box', color: '#4d7cfe', value: onHand, unit: '件',
          soft: tint('#4d7cfe', 0.12), foot: has ? `覆盖 ${width || 0} 个库存维度` : '暂无数据' },
        { key: 'available', label: '可用量', icon: 'el-icon-circle-check', color: '#00b578', value: available, unit: '件',
          soft: tint('#00b578', 0.12), foot: `可用率 ${rate(available, onHand)}` },
        { key: 'allocated', label: '已分配', icon: 'el-icon-shopping-cart-full', color: '#f59e0b', value: allocated, unit: '件',
          soft: tint('#f59e0b', 0.12), foot: '已分配待拣货占用' },
        { key: 'locked', label: '冻结量', icon: 'el-icon-lock', color: '#ef4444', value: locked, unit: '件',
          soft: tint('#ef4444', 0.12), foot: '质检 / 异常锁定' },
        { key: 'expiring30', label: '30 天临期', icon: 'el-icon-time', color: '#8b5cf6', value: expiring, unit: '件',
          soft: tint('#8b5cf6', 0.12), foot: '建议优先出库' },
        { key: 'slowMoving90', label: '90 天呆滞', icon: 'el-icon-warning-outline', color: '#64748b', value: slow, unit: '件',
          soft: tint('#64748b', 0.12), foot: '建议补货或促销' }
      ]
    }
  },
  mounted() {
    this.loadOverview()
    this.checkHealth()
    // 静默轮询：看板数据与网关健康度每分钟刷新一次
    this.timer = setInterval(() => {
      this.loadOverview()
      this.checkHealth()
    }, 60000)
  },
  beforeDestroy() {
    if (this.timer) clearInterval(this.timer)
  },
  methods: {
    fmt(v) {
      if (v === null || v === undefined || v === '' || isNaN(Number(v))) return '--'
      return Number(v).toLocaleString('zh-CN', { maximumFractionDigits: 2 })
    },
    nowHM() {
      const d = new Date()
      const p = n => (n < 10 ? '0' + n : '' + n)
      return `${p(d.getHours())}:${p(d.getMinutes())}`
    },
    async loadOverview() {
      if (this.loading) return
      this.loading = true
      try {
        // silent：概览数据不可用时卡片降级显示 --，不弹全局错误提示
        const res = await request({
          url: '/api/demo/wms_inventory/v4/dashboard/owner',
          method: 'get',
          silent: true
        })
        const d = (res && res.data) || {}
        this.summary = d.summary || {}
        this.caliber = d.caliber || ''
        this.turnover30d = d.turnover30d
        this.txnQty30d = d.txnQty30d
        this.inTransit = d.inTransit
        this.loaded = true
        this.updatedAt = this.nowHM()
      } catch (e) {
        // 保留上一次成功的数据；首次失败则所有指标显示 --
      } finally {
        this.loading = false
      }
    },
    async checkHealth() {
      try {
        const res = await request({ url: '/health', method: 'get', silent: true })
        const status = res && res.data && res.data.status
        this.health = status === 'UP' || res.code === 200 ? 'up' : 'down'
      } catch (e) {
        this.health = 'down'
      }
    },
    go(path) {
      if (path && this.$route.path !== path) this.$router.push(path)
    }
  }
}
</script>

<style scoped>
.home {
  max-width: 1320px;
  margin: 0 auto;
  padding-bottom: 8px;
}

/* ================= 欢迎横幅 ================= */
.hero {
  position: relative;
  overflow: hidden;
  border-radius: 20px;
  padding: 30px 34px 28px;
  background: linear-gradient(118deg, #0b1226 0%, #131f3d 52%, #1c2b52 100%);
  box-shadow: 0 18px 40px -18px rgba(11, 18, 38, 0.65), inset 0 1px 0 rgba(255, 255, 255, 0.06);
  color: #fff;
}
.hero-grid {
  position: absolute;
  top: 0;
  right: 0;
  bottom: 0;
  left: 0;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.045) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.045) 1px, transparent 1px);
  background-size: 34px 34px;
  -webkit-mask-image: radial-gradient(ellipse at 30% 40%, #000 20%, transparent 78%);
  mask-image: radial-gradient(ellipse at 30% 40%, #000 20%, transparent 78%);
  pointer-events: none;
}
.hero-glow {
  position: absolute;
  border-radius: 50%;
  filter: blur(10px);
  pointer-events: none;
}
.hero-glow.g1 {
  width: 360px;
  height: 360px;
  right: -90px;
  top: -170px;
  background: radial-gradient(circle, rgba(225, 37, 27, 0.42) 0%, transparent 68%);
}
.hero-glow.g2 {
  width: 300px;
  height: 300px;
  left: 32%;
  bottom: -210px;
  background: radial-gradient(circle, rgba(77, 124, 254, 0.4) 0%, transparent 68%);
}
.hero-art {
  position: absolute;
  right: 26px;
  top: 50%;
  width: 300px;
  height: 200px;
  transform: translateY(-50%);
  opacity: 0.92;
  pointer-events: none;
}
.hero-main {
  position: relative;
  z-index: 1;
  max-width: 760px;
}
.hero-eyebrow {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 5px 12px 5px 10px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.07);
  border: 1px solid rgba(255, 255, 255, 0.12);
  font-size: 11px;
  letter-spacing: 2px;
  color: rgba(255, 255, 255, 0.72);
}
.eyebrow-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #ff6a3d;
  box-shadow: 0 0 0 3px rgba(255, 106, 61, 0.25);
}
.hero-title {
  margin: 16px 0 0;
  font-size: 30px;
  font-weight: 700;
  letter-spacing: 1px;
  line-height: 1.25;
}
.hero-sub {
  margin: 10px 0 0;
  font-size: 13px;
  color: rgba(255, 255, 255, 0.68);
  letter-spacing: 0.3px;
}
.hero-sep {
  margin: 0 8px;
  color: rgba(255, 255, 255, 0.3);
}
.hero-meta {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-top: 16px;
  font-size: 12px;
  color: rgba(255, 255, 255, 0.62);
}
.status-pill {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 4px 12px;
  border-radius: 999px;
  background: rgba(0, 181, 120, 0.16);
  border: 1px solid rgba(0, 181, 120, 0.35);
  color: #7ff0c4;
  font-size: 12px;
}
.status-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #3ddc97;
  box-shadow: 0 0 0 3px rgba(61, 220, 151, 0.22);
}
.status-pill.checking {
  background: rgba(255, 255, 255, 0.07);
  border-color: rgba(255, 255, 255, 0.18);
  color: rgba(255, 255, 255, 0.72);
}
.status-pill.checking .status-dot {
  background: #cbd5e1;
  box-shadow: none;
}
.status-pill.down {
  background: rgba(239, 68, 68, 0.16);
  border-color: rgba(239, 68, 68, 0.4);
  color: #fca5a5;
}
.status-pill.down .status-dot {
  background: #f87171;
  box-shadow: 0 0 0 3px rgba(248, 113, 113, 0.22);
}
.hero-meta-item i {
  margin-right: 4px;
}
.hero-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 22px;
}
.h-act {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 36px;
  padding: 0 16px;
  border-radius: 10px;
  border: 1px solid rgba(255, 255, 255, 0.18);
  background: rgba(255, 255, 255, 0.06);
  color: rgba(255, 255, 255, 0.88);
  font-size: 13px;
  cursor: pointer;
  transition: all 0.16s ease;
}
.h-act:hover {
  background: rgba(255, 255, 255, 0.14);
  border-color: rgba(255, 255, 255, 0.32);
  transform: translateY(-1px);
}
.h-act.primary {
  border: none;
  background: linear-gradient(135deg, #ff5a3c 0%, #e1251b 100%);
  color: #fff;
  font-weight: 600;
  box-shadow: 0 8px 18px -6px rgba(225, 37, 27, 0.6);
}
.h-act.primary:hover {
  background: linear-gradient(135deg, #ff755a 0%, #f03a2c 100%);
  transform: translateY(-1px);
}

/* ================= 区块标题 ================= */
.sec-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin: 24px 2px 12px;
}
.sec-head h2 {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: #111827;
  letter-spacing: 0.3px;
}
.sec-head h2::before {
  content: '';
  display: inline-block;
  width: 4px;
  height: 14px;
  margin-right: 8px;
  border-radius: 2px;
  background: linear-gradient(180deg, #ff6a3d 0%, #e1251b 100%);
  vertical-align: -2px;
}
.sec-head > span {
  font-size: 12px;
  color: #8a94ab;
}
.sec-refresh {
  margin-left: auto;
  width: 28px;
  height: 28px;
  border-radius: 8px;
  border: 1px solid #e5e9f2;
  background: #fff;
  color: #6b7590;
  cursor: pointer;
  transition: all 0.16s ease;
}
.sec-refresh:hover {
  color: #e1251b;
  border-color: #f6c9c5;
  background: #fff5f4;
}
.sec-refresh.spinning i {
  animation: spin 0.9s linear infinite;
  display: inline-block;
}
@keyframes spin {
  to { transform: rotate(360deg); }
}

/* ================= 指标卡 ================= */
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(6, 1fr);
  gap: 12px;
}
.kpi-card {
  position: relative;
  overflow: hidden;
  padding: 16px 16px 14px;
  border-radius: 16px;
  background: #fff;
  border: 1px solid #edf1f7;
  transition: transform 0.2s ease, box-shadow 0.2s ease;
}
.kpi-card:hover {
  transform: translateY(-3px);
  box-shadow: 0 14px 28px -12px rgba(16, 24, 40, 0.18);
}
.kpi-bar {
  position: absolute;
  left: 0;
  top: 0;
  width: 100%;
  height: 3px;
  opacity: 0.85;
}
.kpi-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.kpi-label {
  font-size: 12px;
  color: #6b7590;
}
.kpi-ico {
  width: 30px;
  height: 30px;
  border-radius: 9px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 15px;
}
.kpi-val {
  display: flex;
  align-items: baseline;
  gap: 4px;
  margin-top: 10px;
}
.kpi-num {
  font-size: 26px;
  font-weight: 700;
  color: #111827;
  line-height: 1.1;
  letter-spacing: -0.5px;
  font-variant-numeric: tabular-nums;
}
.kpi-unit {
  font-size: 12px;
  color: #9aa4bc;
}
.kpi-foot {
  margin-top: 8px;
  font-size: 11px;
  color: #9aa4bc;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* 周转条 */
.mini-strip {
  display: flex;
  align-items: center;
  gap: 26px;
  margin-top: 12px;
  padding: 12px 18px;
  border-radius: 14px;
  background: #fff;
  border: 1px solid #edf1f7;
}
.mini {
  display: flex;
  align-items: baseline;
  gap: 8px;
  white-space: nowrap;
}
.mini-label {
  font-size: 12px;
  color: #8a94ab;
}
.mini-val {
  font-size: 15px;
  font-weight: 700;
  color: #1f2937;
  font-variant-numeric: tabular-nums;
}
.mini-val em {
  font-style: normal;
  font-size: 11px;
  font-weight: 400;
  color: #9aa4bc;
}
.mini-tip {
  margin-left: auto;
  font-size: 12px;
  color: #9aa4bc;
  text-align: right;
}
.mini-tip i {
  color: #b6bfd2;
  margin-right: 2px;
}

/* ================= 作业流程 ================= */
.flow-track {
  display: flex;
  gap: 14px;
}
.flow-step {
  position: relative;
  flex: 1;
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 14px 14px 14px 16px;
  border-radius: 14px;
  background: #fff;
  border: 1px solid #edf1f7;
  cursor: pointer;
  transition: all 0.18s ease;
}
.flow-step:hover {
  border-color: #f6c9c5;
  box-shadow: 0 10px 24px -12px rgba(225, 37, 27, 0.28);
  transform: translateY(-2px);
}
.flow-idx {
  position: absolute;
  right: 10px;
  top: 8px;
  font-size: 11px;
  font-weight: 700;
  color: #d5dbe7;
  font-variant-numeric: tabular-nums;
}
.flow-ico {
  flex: 0 0 38px;
  width: 38px;
  height: 38px;
  border-radius: 11px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 17px;
  color: #e1251b;
  background: linear-gradient(135deg, #fff1ee 0%, #ffe4df 100%);
}
.flow-txt {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.flow-name {
  font-size: 13px;
  font-weight: 600;
  color: #1f2937;
}
.flow-hint {
  margin-top: 3px;
  font-size: 11px;
  color: #9aa4bc;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.flow-arrow {
  position: absolute;
  right: -12px;
  top: 50%;
  transform: translateY(-50%);
  z-index: 2;
  width: 18px;
  height: 18px;
  line-height: 18px;
  text-align: center;
  font-size: 10px;
  color: #b6bfd2;
  background: #f5f7fb;
  border-radius: 50%;
}

/* ================= 业务导航 ================= */
.nav-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 12px;
  align-items: start;
}
.nav-card {
  padding: 16px 16px 12px;
  border-radius: 16px;
  background: #fff;
  border: 1px solid #edf1f7;
  transition: all 0.2s ease;
}
.nav-card:hover {
  border-color: #dbe2f0;
  box-shadow: 0 14px 30px -16px rgba(16, 24, 40, 0.25);
  transform: translateY(-2px);
}
.nav-card-head {
  display: flex;
  align-items: center;
  gap: 11px;
  padding-bottom: 12px;
  border-bottom: 1px dashed #eef1f7;
}
.nav-card-ico {
  flex: 0 0 38px;
  width: 38px;
  height: 38px;
  border-radius: 11px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 18px;
}
.nav-card-tt {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.nav-card-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 14px;
  font-weight: 700;
  color: #1f2937;
}
.nav-card-count {
  font-style: normal;
  font-size: 10px;
  font-weight: 600;
  line-height: 16px;
  padding: 0 6px;
  border-radius: 8px;
  background: #f0f3f9;
  color: #7c87a0;
}
.nav-card-desc {
  margin-top: 2px;
  font-size: 11px;
  color: #9aa4bc;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.nav-links {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 2px 8px;
  padding-top: 10px;
}
.nav-link {
  display: flex;
  align-items: center;
  gap: 7px;
  height: 32px;
  padding: 0 8px;
  border-radius: 8px;
  color: #4b5568;
  font-size: 12.5px;
  text-decoration: none;
  transition: all 0.14s ease;
}
.nav-link:hover {
  background: #f5f7fd;
  color: #e1251b;
}
.nav-link-dot {
  flex: 0 0 5px;
  width: 5px;
  height: 5px;
  border-radius: 50%;
  opacity: 0.75;
}
.nav-link-txt {
  flex: 1;
  min-width: 0;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.nav-link-arrow {
  font-size: 10px;
  color: #c6cdde;
  opacity: 0;
  transform: translateX(-3px);
  transition: all 0.14s ease;
}
.nav-link:hover .nav-link-arrow {
  opacity: 1;
  transform: translateX(0);
  color: #e1251b;
}

.home-foot {
  display: flex;
  justify-content: space-between;
  margin-top: 22px;
  padding: 14px 4px 0;
  border-top: 1px solid #e9edf5;
  font-size: 12px;
  color: #a0a9bd;
}

/* ================= 响应式 ================= */
@media (max-width: 1360px) {
  .hero-art { display: none; }
  .hero-main { max-width: 100%; }
}
@media (max-width: 1280px) {
  .kpi-grid { grid-template-columns: repeat(3, 1fr); }
  .nav-grid { grid-template-columns: repeat(2, 1fr); }
  .mini-strip { flex-wrap: wrap; gap: 10px 22px; }
  .mini-tip { margin-left: 0; text-align: left; flex-basis: 100%; }
}
@media (max-width: 1000px) {
  .flow-track { flex-wrap: wrap; }
  .flow-step { flex: 1 1 calc(50% - 8px); }
  .flow-arrow { display: none; }
}
@media (max-width: 860px) {
  .kpi-grid { grid-template-columns: repeat(2, 1fr); }
  .nav-grid { grid-template-columns: 1fr; }
}
</style>
