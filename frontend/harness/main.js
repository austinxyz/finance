// 组件级 UI harness：不经过路由、不需要登录。
//
// 需要登录的是被路由包起来的应用，组件本身不 import router 也不碰 auth store。
// 这里用 vite 的 alias 把两个 api 模块换成固定数据，于是页面能真的渲染出来，
// 可以截图对着 mock 核 —— 这是 token/文案的机器比对覆盖不到的那一半。
import { createApp } from 'vue'
import { createPinia } from 'pinia'
import '../src/style.css'

// 用 glob 而不是写死 import：这样还没建出来的页面不会让整个 harness
// 在静态分析阶段就失败。
const modules = import.meta.glob('../src/views/analysis/*.vue')

const byName = {
  'expense-detail': '../src/views/analysis/ExpenseDetail.vue',
  'expense-monthly-trend': '../src/views/analysis/ExpenseMonthlyTrend.vue'
}

const name = new URLSearchParams(location.search).get('page') || 'expense-detail'
const load = modules[byName[name]]

if (!load) {
  document.getElementById('app').textContent = `页面尚未实现或名称有误: ${name}`
} else {
  load().then((mod) => {
    createApp(mod.default).use(createPinia()).mount('#app')
  })
}
