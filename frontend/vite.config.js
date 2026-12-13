import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 前端通过同源 /api 访问网关；验证环境可使用独立网关端口。
export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    strictPort: true,
    proxy: {
      '/api': {
        target: process.env.TICKET_GATEWAY_URL || 'http://localhost:8080',
        changeOrigin: true
      }
    }
  }
})
