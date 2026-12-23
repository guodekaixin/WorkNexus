import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// Backend origin for the dev proxy. Override with WORKNEXUS_BACKEND_URL if needed.
const BACKEND_URL = process.env.WORKNEXUS_BACKEND_URL || 'http://localhost:18090'

export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: BACKEND_URL,
        changeOrigin: true,
      },
      '/mcp': {
        target: BACKEND_URL,
        changeOrigin: true,
      },
      '/actuator': {
        target: BACKEND_URL,
        changeOrigin: true,
      },
      '/ws': {
        target: BACKEND_URL,
        changeOrigin: true,
        ws: true,
      },
    },
  },
})
