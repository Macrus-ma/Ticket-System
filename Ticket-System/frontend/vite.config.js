import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 前端只通过 /api 访问网关，开发时由 Vite 代理到 8080，避免浏览器跨域。
export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    strictPort: true,
    proxy: {
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true
      }
    }
  }
})
