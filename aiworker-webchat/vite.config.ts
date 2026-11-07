import { defineConfig } from 'vite'
import { resolve } from 'path'

export default defineConfig({
  build: {
    lib: {
      entry: resolve(__dirname, 'src/index.ts'),
      name: 'aiworkerWebChat',
      formats: ['es', 'umd'],
      fileName: (format) => `aiworker-webchat.${format}.js`,
    },
    rollupOptions: {
      output: {
        assetFileNames: 'aiworker-webchat.[ext]',
      },
    },
    cssCodeSplit: false,
    minify: 'esbuild',
  },
})
