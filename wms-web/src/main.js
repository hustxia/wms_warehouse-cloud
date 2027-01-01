import Vue from 'vue'
import ElementUI from 'element-ui'
import 'element-ui/lib/theme-chalk/index.css'
import App from './App.vue'
import router from './router'
import store from './store'
import RefSelect from './components/RefSelect.vue'
import { fetchRefOptions } from './api/wms_ref_options'

Vue.use(ElementUI, { size: 'small' })
Vue.component('RefSelect', RefSelect)
Vue.config.productionTip = false

// 主数据下拉选项：登录后幂等加载一次，所有表单共用，保证列表名称与下拉选项同源
const refOptions = {
  data: {},
  loaded: false,
  promise: null,
  load() {
    if (!localStorage.getItem('token')) return Promise.resolve({})
    if (this.promise) return this.promise
    this.promise = fetchRefOptions()
      .then(data => {
        this.data = data || {}
        this.loaded = true
        return this.data
      })
      .catch(() => {
        this.promise = null
        return {}
      })
    return this.promise
  }
}
Vue.prototype.$refOptions = refOptions
router.beforeEach((to, from, next) => {
  if (to.path !== '/login') refOptions.load()
  next()
})

// V6.4 按钮级权限：v-hasPermi="['demo_fee:add']"，命中任一即显示；超管 *:*:* 直通
Vue.directive('hasPermi', {
  inserted(el, binding) {
    let perms = []
    try { perms = JSON.parse(localStorage.getItem('perms') || '[]') } catch (e) { perms = [] }
    const need = binding.value || []
    const ok = perms.includes('*:*:*') || need.some(p => perms.includes(p)
      || perms.includes(p.replace(/:[^:]*$/, ':*')))
    if (!ok) {
      el.parentNode && el.parentNode.removeChild(el)
    }
  }
})

new Vue({
  router,
  store,
  render: h => h(App)
}).$mount('#app')
