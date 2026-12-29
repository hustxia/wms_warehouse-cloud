<template>
  <div class="login-page">
    <div class="bg-grid"></div>
    <div class="bg-glow g1"></div>
    <div class="bg-glow g2"></div>

    <div class="login-shell">
      <!-- 左侧：品牌与价值展示 -->
      <section class="brand-pane">
        <div class="brand-top">
          <span class="brand-badge">
            <svg viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="currentColor"
                 stroke-width="1.7" stroke-linejoin="round" stroke-linecap="round" aria-hidden="true">
              <path d="M12 3 L21 7.5 L12 12 L3 7.5 Z" fill="rgba(255,255,255,0.28)" />
              <path d="M3 7.5 V16.5 L12 21 V12" />
              <path d="M21 7.5 V16.5 L12 21" />
            </svg>
          </span>
          <span class="brand-title">
            <b>wms_warehouse</b>
            <em>仓储管理系统 · WMS</em>
          </span>
        </div>

        <div class="brand-hero">
          <div class="brand-kicker"><span></span>SMART WAREHOUSE OPERATIONS</div>
          <h1>让每一件库存<br /><span class="hl">清晰 · 可控 · 可追溯</span></h1>
          <p>从预约收货、上架、拣货到发货，全链路数字化协同；多货主隔离、实时库存与开放集成，让仓储运营从容有序。</p>
        </div>

        <ul class="brand-feats">
          <li v-for="f in feats" :key="f.title">
            <span class="feat-ico"><i :class="f.icon"></i></span>
            <span class="feat-tt">
              <b>{{ f.title }}</b>
              <em>{{ f.desc }}</em>
            </span>
          </li>
        </ul>

        <div class="brand-foot">
          <span>© 2026 wms_warehouse</span>
          <span class="dot"></span>
          <span>v4.0 规模化与协同智能</span>
        </div>

        <!-- 装饰：等距货箱线框 -->
        <svg class="brand-art" viewBox="0 0 360 260" fill="none" aria-hidden="true">
          <defs>
            <linearGradient id="lgHot" x1="0" y1="0" x2="1" y2="1">
              <stop offset="0" stop-color="#ff8666" stop-opacity="0.9" />
              <stop offset="1" stop-color="#e1251b" stop-opacity="0.6" />
            </linearGradient>
          </defs>
          <g transform="translate(40 42)" stroke-linejoin="round">
            <g stroke="rgba(255,255,255,0.22)" stroke-width="1.2">
              <polygon points="150,60 190,80 150,100 110,80" fill="rgba(255,255,255,0.10)" />
              <polygon points="110,80 150,100 150,140 110,120" fill="rgba(255,255,255,0.05)" />
              <polygon points="150,100 190,80 190,120 150,140" fill="rgba(255,255,255,0.02)" />
            </g>
            <g stroke="rgba(255,255,255,0.22)" stroke-width="1.2">
              <polygon points="222,80 262,100 222,120 182,100" fill="rgba(255,255,255,0.08)" />
              <polygon points="182,100 222,120 222,160 182,140" fill="rgba(255,255,255,0.04)" />
              <polygon points="222,120 262,100 262,140 222,160" fill="rgba(255,255,255,0.02)" />
            </g>
            <g stroke="rgba(255,190,170,0.9)" stroke-width="1.5">
              <polygon points="150,22 190,42 150,62 110,42" fill="url(#lgHot)" />
              <polygon points="110,42 150,62 150,100 110,80" fill="rgba(225,37,27,0.38)" />
              <polygon points="150,62 190,42 190,80 150,100" fill="rgba(225,37,27,0.22)" />
              <path d="M130,32 L170,52 M170,32 L130,52" stroke="rgba(255,255,255,0.85)" stroke-width="1.3" />
            </g>
            <g stroke="rgba(255,255,255,0.16)" stroke-width="1">
              <path d="M6 178 L150 106 L294 178 L150 250 Z" />
              <path d="M54 154 L198 226 M102 130 L246 202 M150 106 L294 178" />
              <path d="M198 154 L54 226 M246 130 L102 202" />
            </g>
          </g>
        </svg>
      </section>

      <!-- 右侧：登录表单 -->
      <section class="form-pane">
        <!-- 小屏（<1080px）隐藏左侧品牌区，在表单上方补一行品牌标识 -->
        <div class="form-brand">
          <span class="brand-badge">
            <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor"
                 stroke-width="1.7" stroke-linejoin="round" stroke-linecap="round" aria-hidden="true">
              <path d="M12 3 L21 7.5 L12 12 L3 7.5 Z" fill="rgba(255,255,255,0.28)" />
              <path d="M3 7.5 V16.5 L12 21 V12" />
              <path d="M21 7.5 V16.5 L12 21" />
            </svg>
          </span>
          <span class="form-brand-tt">
            <b>wms_warehouse</b>
            <em>仓储管理系统 · WMS</em>
          </span>
        </div>

        <div class="form-head">
          <h2>欢迎回来</h2>
          <p>请使用您的账号登录仓储运营工作台</p>
        </div>

        <el-form class="login-form" @submit.native.prevent="doLogin">
          <div class="field-label">账号</div>
          <el-form-item>
            <el-input v-model="form.username" prefix-icon="el-icon-user" placeholder="请输入用户名" />
          </el-form-item>

          <div class="field-label">密码</div>
          <el-form-item>
            <el-input v-model="form.password" prefix-icon="el-icon-lock" type="password" placeholder="请输入密码" show-password />
          </el-form-item>

          <div class="field-label">验证码</div>
          <el-form-item>
            <div class="captcha-row">
              <el-input v-model="form.captchaAnswer" prefix-icon="el-icon-key" placeholder="请输入计算结果" @keyup.enter.native="doLogin" />
              <img
                v-if="captchaImage"
                :src="captchaImage"
                class="captcha-img"
                alt="验证码"
                title="点击刷新验证码"
                @click="loadCaptcha"
              />
              <span v-else class="captcha-img captcha-empty" @click="loadCaptcha">点击加载</span>
            </div>
          </el-form-item>

          <button type="submit" class="login-btn" :class="{ 'is-loading': loading }" :disabled="loading">
            <i v-if="loading" class="el-icon-loading"></i>
            <span>{{ loading ? '登录中…' : '登 录' }}</span>
            <i v-if="!loading" class="el-icon-right btn-arrow"></i>
          </button>
        </el-form>

        <div class="form-tip">
          <i class="el-icon-info"></i>
          <span>演示账号 <code>admin</code> / <code>admin123</code></span>
        </div>
      </section>
    </div>
  </div>
</template>

<script>
import request from '@/utils/request'

export default {
  name: 'Login',
  data() {
    return {
      form: { username: 'admin', password: '', captchaId: '', captchaAnswer: '' },
      captchaImage: '',
      loading: false,
      feats: [
        { icon: 'el-icon-box', title: '全链路库存可视', desc: '预约到发货一屏掌握' },
        { icon: 'el-icon-s-check', title: '多货主强隔离', desc: '数据权限 · 计费 · 审计' },
        { icon: 'el-icon-mobile-phone', title: 'PDA 移动作业', desc: '断网离线补传幂等' },
        { icon: 'el-icon-connection', title: '开放集成', desc: '限流 API · 导入 · 打印' }
      ]
    }
  },
  created() {
    this.loadCaptcha()
  },
  methods: {
    async loadCaptcha() {
      try {
        const res = await request.get('/auth/captcha')
        this.captchaImage = res.data.image
        this.form.captchaId = res.data.captchaId
        this.form.captchaAnswer = ''
      } catch (e) {
        // 验证码服务不可用时保留占位，点击可重试
      }
    },
    async doLogin() {
      if (this.loading) return
      if (!this.form.username || !this.form.password) {
        this.$message.warning('请输入用户名和密码')
        return
      }
      if (!this.form.captchaAnswer) {
        this.$message.warning('请输入验证码')
        return
      }
      this.loading = true
      try {
        const res = await request.post('/auth/login', this.form)
        localStorage.setItem('token', res.data.token)
        localStorage.setItem('username', res.data.username)
        // V6.4：perms 落地供 v-hasPermi 指令与后端权限校验对齐
        localStorage.setItem('perms', JSON.stringify(res.data.perms || []))
        this.$router.push('/')
      } catch (e) {
        // 验证码一次性：失败（含密码错）后必须换新码，否则重放必错
        this.loadCaptcha()
      } finally {
        this.loading = false
      }
    }
  }
}
</script>

<style scoped>
.login-page {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100vh;
  padding: 28px;
  box-sizing: border-box;
  overflow: hidden;
  background:
    radial-gradient(900px 560px at 10% 6%, rgba(225, 37, 27, 0.18), transparent 62%),
    radial-gradient(820px 560px at 92% 96%, rgba(77, 124, 254, 0.22), transparent 62%),
    linear-gradient(135deg, #060a15 0%, #0a1226 52%, #0d1830 100%);
}
.bg-grid {
  position: absolute;
  top: 0;
  right: 0;
  bottom: 0;
  left: 0;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.035) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.035) 1px, transparent 1px);
  background-size: 44px 44px;
  -webkit-mask-image: radial-gradient(ellipse at 50% 45%, #000 25%, transparent 78%);
  mask-image: radial-gradient(ellipse at 50% 45%, #000 25%, transparent 78%);
  pointer-events: none;
}
.bg-glow {
  position: absolute;
  border-radius: 50%;
  filter: blur(20px);
  pointer-events: none;
}
.bg-glow.g1 {
  width: 520px;
  height: 520px;
  left: -160px;
  top: -180px;
  background: radial-gradient(circle, rgba(225, 37, 27, 0.28) 0%, transparent 68%);
}
.bg-glow.g2 {
  width: 480px;
  height: 480px;
  right: -140px;
  bottom: -180px;
  background: radial-gradient(circle, rgba(77, 124, 254, 0.3) 0%, transparent 68%);
}

/* ============ 外壳 ============ */
.login-shell {
  position: relative;
  z-index: 1;
  display: flex;
  width: 1080px;
  max-width: 100%;
  min-height: 620px;
  border-radius: 26px;
  overflow: hidden;
  background: #fff;
  box-shadow:
    0 50px 100px -30px rgba(2, 6, 23, 0.85),
    0 0 0 1px rgba(255, 255, 255, 0.08),
    0 0 90px -30px rgba(225, 37, 27, 0.35);
  animation: shell-in 0.55s cubic-bezier(0.2, 0.7, 0.2, 1) both;
}
@keyframes shell-in {
  from { opacity: 0; transform: translateY(18px) scale(0.985); }
  to { opacity: 1; transform: translateY(0) scale(1); }
}

/* ============ 左侧品牌区 ============ */
.brand-pane {
  position: relative;
  flex: 1 1 58%;
  display: flex;
  flex-direction: column;
  padding: 42px 46px 34px;
  overflow: hidden;
  color: #fff;
  background:
    radial-gradient(560px 360px at 88% 0%, rgba(225, 37, 27, 0.34), transparent 70%),
    radial-gradient(460px 360px at 0% 100%, rgba(77, 124, 254, 0.3), transparent 70%),
    linear-gradient(158deg, #091022 0%, #101c3b 56%, #182750 100%);
}
.brand-pane::before {
  content: '';
  position: absolute;
  top: 0;
  right: 0;
  bottom: 0;
  left: 0;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.04) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.04) 1px, transparent 1px);
  background-size: 36px 36px;
  -webkit-mask-image: radial-gradient(ellipse at 30% 30%, #000 10%, transparent 72%);
  mask-image: radial-gradient(ellipse at 30% 30%, #000 10%, transparent 72%);
  pointer-events: none;
}
.brand-top {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 12px;
}
.brand-badge {
  flex: 0 0 44px;
  width: 44px;
  height: 44px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 13px;
  color: #fff;
  background: linear-gradient(135deg, #ff5a3c 0%, #e1251b 100%);
  box-shadow: 0 10px 22px -8px rgba(225, 37, 27, 0.7), inset 0 1px 0 rgba(255, 255, 255, 0.35);
}
.brand-title {
  display: flex;
  flex-direction: column;
  line-height: 1.25;
}
.brand-title b {
  font-size: 16px;
  font-weight: 700;
  letter-spacing: 0.4px;
}
.brand-title em {
  margin-top: 3px;
  font-style: normal;
  font-size: 11px;
  letter-spacing: 2px;
  color: rgba(255, 255, 255, 0.52);
}

.brand-hero {
  position: relative;
  z-index: 1;
  margin-top: 58px;
  max-width: 470px;
}
.brand-kicker {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 11px;
  letter-spacing: 3px;
  color: rgba(255, 255, 255, 0.5);
}
.brand-kicker span {
  width: 18px;
  height: 2px;
  border-radius: 1px;
  background: linear-gradient(90deg, #ff7a59, #e1251b);
}
.brand-hero h1 {
  margin: 16px 0 0;
  font-size: 32px;
  font-weight: 700;
  line-height: 1.38;
  letter-spacing: 0.6px;
  color: #fff;
}
.brand-hero h1 .hl {
  background: linear-gradient(92deg, #ffb199 0%, #ff7a54 45%, #ff4d38 100%);
  -webkit-background-clip: text;
  background-clip: text;
  -webkit-text-fill-color: transparent;
}
.brand-hero p {
  margin: 16px 0 0;
  font-size: 13px;
  line-height: 1.8;
  color: rgba(255, 255, 255, 0.6);
  letter-spacing: 0.3px;
}

.brand-feats {
  position: relative;
  z-index: 1;
  list-style: none;
  margin: 34px 0 0;
  padding: 0;
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px 18px;
  max-width: 470px;
}
.brand-feats li {
  display: flex;
  align-items: center;
  gap: 11px;
}
.feat-ico {
  flex: 0 0 34px;
  width: 34px;
  height: 34px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 10px;
  font-size: 15px;
  color: #ff8f73;
  background: rgba(255, 255, 255, 0.07);
  border: 1px solid rgba(255, 255, 255, 0.1);
}
.feat-tt {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.feat-tt b {
  font-size: 13px;
  font-weight: 600;
  color: rgba(255, 255, 255, 0.92);
}
.feat-tt em {
  margin-top: 2px;
  font-style: normal;
  font-size: 11px;
  color: rgba(255, 255, 255, 0.48);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.brand-foot {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: auto;
  padding-top: 28px;
  font-size: 11px;
  letter-spacing: 0.5px;
  color: rgba(255, 255, 255, 0.38);
}
.brand-foot .dot {
  width: 3px;
  height: 3px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.35);
}

.brand-art {
  position: absolute;
  right: -54px;
  bottom: -34px;
  width: 330px;
  height: 238px;
  opacity: 0.62;
  pointer-events: none;
}

/* ============ 右侧表单区 ============ */
.form-pane {
  flex: 0 0 440px;
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 52px 46px 40px;
  background: #fff;
  box-sizing: border-box;
}
.form-brand {
  display: none;
  align-items: center;
  gap: 11px;
  margin-bottom: 24px;
}
.form-brand .brand-badge {
  flex: 0 0 40px;
  width: 40px;
  height: 40px;
}
.form-brand-tt {
  display: flex;
  flex-direction: column;
  line-height: 1.25;
}
.form-brand-tt b {
  font-size: 15px;
  font-weight: 700;
  color: #0f172a;
  letter-spacing: 0.3px;
}
.form-brand-tt em {
  margin-top: 3px;
  font-style: normal;
  font-size: 11px;
  letter-spacing: 1.5px;
  color: #94a3b8;
}
.form-head h2 {
  margin: 0;
  font-size: 25px;
  font-weight: 700;
  color: #0f172a;
  letter-spacing: 0.5px;
}
.form-head p {
  margin: 8px 0 0;
  font-size: 13px;
  color: #8a94ab;
}
.login-form {
  margin-top: 26px;
}
.field-label {
  margin: 0 0 6px 2px;
  font-size: 12px;
  font-weight: 600;
  color: #47536b;
  letter-spacing: 0.3px;
}
.login-form ::v-deep .el-form-item {
  margin-bottom: 16px;
}
.login-form ::v-deep .el-input__inner {
  height: 46px;
  line-height: 46px;
  padding-left: 38px;
  font-size: 14px;
  color: #1f2937;
  border-radius: 12px;
  border-color: #e2e8f0;
  background: #f8fafc;
  transition: all 0.16s ease;
}
.login-form ::v-deep .el-input__inner:hover {
  border-color: #cbd5e1;
}
.login-form ::v-deep .el-input__inner:focus {
  border-color: #e1251b;
  background: #fff;
  box-shadow: 0 0 0 4px rgba(225, 37, 27, 0.08);
}
.login-form ::v-deep .el-input__icon {
  line-height: 46px;
  font-size: 15px;
  color: #94a3b8;
}
.login-form ::v-deep .el-input__prefix {
  left: 8px;
}
.login-form ::v-deep .el-input__suffix {
  right: 8px;
}
.captcha-row {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
}
.captcha-row .el-input {
  flex: 1;
  min-width: 0;
}
.captcha-img {
  flex: 0 0 116px;
  width: 116px;
  height: 46px;
  border-radius: 12px;
  border: 1px solid #e2e8f0;
  background: #fff;
  cursor: pointer;
  object-fit: cover;
  transition: border-color 0.16s ease;
}
.captcha-img:hover {
  border-color: #f0b3ad;
}
.captcha-empty {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  color: #94a3b8;
}
.login-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  width: 100%;
  height: 48px;
  margin-top: 8px;
  border: none;
  border-radius: 12px;
  background: linear-gradient(135deg, #ff5a3c 0%, #e1251b 100%);
  color: #fff;
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 4px;
  cursor: pointer;
  box-shadow: 0 14px 26px -12px rgba(225, 37, 27, 0.7);
  transition: transform 0.16s ease, box-shadow 0.16s ease, filter 0.16s ease;
}
.login-btn:hover {
  filter: brightness(1.04);
  transform: translateY(-1px);
  box-shadow: 0 18px 30px -12px rgba(225, 37, 27, 0.75);
}
.login-btn:active {
  transform: translateY(0);
}
.login-btn:disabled {
  cursor: not-allowed;
  opacity: 0.85;
  transform: none;
}
.login-btn .btn-arrow {
  font-size: 12px;
  letter-spacing: 0;
  opacity: 0.85;
  transition: transform 0.16s ease;
}
.login-btn:hover .btn-arrow {
  transform: translateX(3px);
}
.form-tip {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  margin-top: 22px;
  padding-top: 18px;
  border-top: 1px dashed #e8ecf4;
  font-size: 12px;
  color: #94a3b8;
}
.form-tip i {
  font-size: 13px;
  color: #b6bfd2;
}
.form-tip code {
  padding: 1px 6px;
  border-radius: 5px;
  background: #f1f5f9;
  color: #47536b;
  font-family: Consolas, Monaco, 'Courier New', monospace;
  font-size: 12px;
}

/* ============ 响应式 ============ */
@media (max-width: 1080px) {
  .login-shell {
    width: 460px;
    min-height: 0;
  }
  .brand-pane {
    display: none;
  }
  .form-pane {
    flex: 1 1 auto;
  }
  .form-brand {
    display: flex;
  }
}
@media (max-width: 480px) {
  .login-page {
    padding: 16px;
  }
  .form-pane {
    padding: 36px 24px 28px;
  }
  .form-head h2 {
    font-size: 22px;
  }
}
@media (max-height: 700px) and (min-width: 1081px) {
  .login-shell {
    min-height: 0;
  }
  .brand-pane {
    padding: 32px 40px 26px;
  }
  .brand-hero {
    margin-top: 34px;
  }
  .brand-feats {
    margin-top: 24px;
  }
  .form-pane {
    padding: 36px 44px 30px;
  }
}
</style>
