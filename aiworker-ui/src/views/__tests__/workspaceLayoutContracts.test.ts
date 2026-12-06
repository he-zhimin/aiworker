import { describe, expect, it } from 'vitest'
import settingsLayout from '@/views/Settings/Layout.vue?raw'
import securityLayout from '@/views/Security/Layout.vue?raw'

describe('workspace layout contracts', () => {
  it.each([
    ['settings', settingsLayout],
    ['security', securityLayout],
  ])('%s layout uses the shared workspace shell', (_name, source) => {
    expect(source).toContain('mc-workspace-shell')
    expect(source).toContain('mc-workspace-frame')
    expect(source).toContain('mc-workspace-content')
    expect(source).not.toContain('<style scoped>')
  })
})
