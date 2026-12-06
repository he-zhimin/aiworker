import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'
import path from 'node:path'

// Two test conventions coexist in this repo:
//   - `test/**/*.test.ts` — pre-existing files using the Node `node:test`
//     runner (run via `node --test test/<file>.test.ts`).
//   - `src/**/__tests__/*.test.ts` — vitest tests for new code.
//
// Scope vitest to `src/**` so it never picks up the node:test files (which
// don't export describe/it/expect and would otherwise fail discovery).
export default defineConfig({
  // Needed to transform .vue files under test. Note: mounting components also
  // requires @vue/test-utils, which this repo does not depend on yet — the
  // existing tests in src/**/__tests__ are pure-logic tests that import .ts
  // modules, so they run without it.
  plugins: [vue()],
  test: {
    include: ['src/**/*.{test,spec}.{ts,tsx}'],
    environment: 'happy-dom',
    setupFiles: ['./test/vitest.setup.ts'],
  },
  resolve: {
    alias: {
      '@': path.resolve(__dirname, 'src'),
    },
  },
})
