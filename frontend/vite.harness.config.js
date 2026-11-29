import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

/**
 * 组件级 UI harness 的 vite 配置。
 *
 * 把两个 api 模块 alias 成固定数据，于是页面不经过路由和登录就能渲染出来 ——
 * 截图对着 mock 核的那一步需要它。只用于本地核对，不参与构建产物。
 */
export default defineConfig({
  plugins: [vue()],
  root: '.',
  resolve: {
    alias: [
      { find: /^.*\/api\/expense$/, replacement: fileURLToPath(new URL('./harness/stubs/expense.js', import.meta.url)) },
      { find: /^.*\/api\/family$/, replacement: fileURLToPath(new URL('./harness/stubs/family.js', import.meta.url)) },
      { find: '@', replacement: fileURLToPath(new URL('./src', import.meta.url)) }
    ]
  },
  server: { port: 5199, strictPort: true }
})
