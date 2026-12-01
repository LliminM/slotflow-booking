import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwindcss from '@tailwindcss/vite'

export default defineConfig({
  plugins: [vue(), tailwindcss()],
  server: {
    port: 5173,
    proxy: {
      '/api/mobile': {
        target: 'http://127.0.0.1:82',
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/api\/mobile/, ''),
      },
      '/api/admin': {
        target: 'http://127.0.0.1:81',
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/api\/admin/, ''),
      },
    },
  },
})
