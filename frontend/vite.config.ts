import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  server: { proxy: { '/api': 'http://127.0.0.1:18120' } },
  test: { environment: 'jsdom', include: ['tests/**/*.test.ts'] },
  build: { chunkSizeWarningLimit: 1400 },
})

