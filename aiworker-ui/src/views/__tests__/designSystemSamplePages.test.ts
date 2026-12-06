import { describe, expect, it } from 'vitest'
import dashboard from '@/views/Dashboard.vue?raw'
import agents from '@/views/Agents.vue?raw'
import wikiLibrary from '@/views/Wiki/components/WikiLibrary.vue?raw'

describe('design system sample pages', () => {
  it('uses McPageHeader on all sample pages', () => {
    expect(dashboard).toContain('<McPageHeader')
    expect(agents).toContain('<McPageHeader')
    expect(wikiLibrary).toContain('<McPageHeader')
  })

  it('uses shared empty states on Dashboard and Wiki', () => {
    expect(dashboard).toContain('<McStateView')
    expect(wikiLibrary).toContain('<McStateView')
  })

  it('uses shared card shell on Dashboard runs', () => {
    expect(dashboard).toContain('<McSectionCard')
    expect(dashboard).toContain('#footer')
  })

  it('removes the Wiki local gradient button', () => {
    expect(wikiLibrary).not.toContain('linear-gradient')
    expect(wikiLibrary).toContain('mc-btn--primary')
  })
})
