import { describe, expect, it } from 'vitest'
import workflowsSource from '../Workflows.vue?raw'
import sopSource from '../Sop/index.vue?raw'

function template(source: string): string {
  return source.match(/<template>([\s\S]*?)<\/template>\s*<script/)?.[1] ?? ''
}

function scopedStyles(source: string): string {
  return source.match(/<style scoped>([\s\S]*?)<\/style>/)?.[1] ?? ''
}

function ruleBody(source: string, selector: string): string {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  return source.match(new RegExp(`${escaped}\\s*\\{([\\s\\S]*?)\\}`, 'm'))?.[1] ?? ''
}

describe('Workflows and SOP shared design contracts', () => {
  it.each([
    ['Workflows', workflowsSource],
    ['SOP', sopSource],
  ])('%s uses McPageHeader and shared button variants', (_name, source) => {
    expect(source).toMatch(/import McPageHeader from ['"]@\/components\/common\/McPageHeader\.vue['"]/)
    expect(template(source)).toMatch(/<McPageHeader[\s\S]*?<template #actions>/)
    expect(template(source)).toContain('mc-btn mc-btn--primary')
    expect(template(source)).toContain('mc-btn mc-btn--secondary')
    expect(template(source)).not.toMatch(/class="[^"]*\b(?:btn-primary|btn-secondary|btn-ghost|btn-danger)\b/)
  })

  it('keeps Workflows primary action ordering and accessible editor/list semantics', () => {
    const html = template(workflowsSource)
    expect(html).toMatch(/<button[^>]*mc-btn--secondary[^>]*@click="openGenerate"/)
    expect(html).toMatch(/<button[^>]*mc-btn--primary[^>]*@click="openCreate"/)
    expect(html).toMatch(/<button[\s\S]*?class="list-row[^"]*"[\s\S]*?aria-pressed=/)
    expect(html).toMatch(/<button[\s\S]*?class="list-row[^"]*"[\s\S]*?:aria-current=/)
    expect(html).toMatch(/v-model="selected\.name"[^>]*:aria-label=/)
    expect(html).toMatch(/v-model="selected\.description"[^>]*:aria-label=/)
    expect(html).toContain('role="tablist"')
    expect(html).toContain('role="tab"')
    expect(html).toContain(':aria-selected=')
    expect(html).toContain('role="status"')
    expect(html).toContain('role="alert"')
    expect(html).toMatch(/v-if="listLoading"/)
    expect(html).toMatch(/v-else-if="listError"/)
    expect(html).toMatch(/@click="reload"/)
  })

  it('uses token-only scoped styles on both pages', () => {
    for (const source of [workflowsSource, sopSource]) {
      expect(scopedStyles(source)).not.toContain('--el-')
      const variables = scopedStyles(source).match(/var\((--[\w-]+)/g) ?? []
      expect(variables.every((name) => name.startsWith('var(--mc-'))).toBe(true)
      expect(scopedStyles(source)).not.toMatch(/#[0-9a-f]{3,8}\b/i)
    }
  })

  it('preserves the fixed canvas overlay containing-block boundaries', () => {
    const css = scopedStyles(workflowsSource)
    expect(ruleBody(css, '.mc-page-inner')).not.toMatch(/transform|filter|backdrop-filter|z-index|contain\s*:|perspective/)
    expect(ruleBody(css, '.mc-page-frame')).not.toMatch(/transform|filter|backdrop-filter|z-index|contain\s*:|perspective/)
    expect(ruleBody(css, '.canvas-pane.canvas-fullscreen')).toContain('position: static')
    expect(ruleBody(css, '.canvas-pane.canvas-fullscreen > .step-panel')).toContain('position: fixed')
  })

  it('wraps SOP in the shared shell and separates contextual actions', () => {
    const html = template(sopSource)
    expect(html).toContain('mc-page-shell')
    expect(html).toContain('mc-page-frame')
    expect(html).toContain('mc-page-inner')
    const header = html.match(/<McPageHeader[\s\S]*?<\/McPageHeader>/)?.[0] ?? ''
    expect(header).toContain('openGenerate')
    expect(header).toContain('newSop')
    expect(header).toContain('openHelp')
    expect(header).not.toContain('openRewrite')
    expect(html).toMatch(/<(?:div|section)[^>]*class="sop-context-toolbar"[\s\S]*?openRewrite/)
    expect(html).toMatch(/<(?:div|section)[^>]*class="sop-context-toolbar"[\s\S]*?duplicateSelected/)
    expect(html).toMatch(/<(?:div|section)[^>]*class="sop-context-toolbar"[\s\S]*?refresh/)
    expect(html).toContain(':aria-pressed=')
  })

  it('makes the SOP help dialog accessible and dismissible with Escape', () => {
    const html = template(sopSource)
    expect(html).toMatch(/class="help-dialog"[^>]*role="dialog"[^>]*aria-modal="true"/)
    expect(html).toMatch(/class="help-dialog"[^>]*aria-labelledby=/)
    expect(html).toMatch(/id="sop-help-title"/)
    expect(html).toMatch(/@click="helpOpen = false"[^>]*:aria-label=/)
    expect(sopSource).toMatch(/function onHelpKeydown\([\s\S]*?key === 'Escape'[\s\S]*?helpOpen\.value = false/)
    expect(sopSource).toMatch(/window\.addEventListener\('keydown', onHelpKeydown\)/)
  })

  it('provides keyboard resizing and locally scrolling tray tables', () => {
    const html = template(sopSource)
    expect(html).toMatch(/class="sop-tray__resizer"[^>]*role="separator"[^>]*aria-orientation="vertical"[^>]*@keydown=/)
    expect(sopSource).toMatch(/function onTrayResizeKeydown\([\s\S]*?ArrowUp[\s\S]*?ArrowDown/)
    expect(ruleBody(scopedStyles(sopSource), '.sop-tray__body')).toContain('overflow: auto')
    expect(ruleBody(scopedStyles(sopSource), '.sop-tray__inner')).toContain('min-width:')
  })

  it('shows SOP list loading, empty and retryable error states', () => {
    const html = template(sopSource)
    expect(html).toMatch(/v-if="loading"[\s\S]*?role="status"/)
    expect(html).toMatch(/v-else-if="listError"[\s\S]*?role="alert"/)
    expect(html).toMatch(/v-else-if="items\.length === 0"/)
    expect(sopSource).toContain('const listError = ref')
    expect(sopSource).toMatch(/catch[\s\S]*?listError\.value =/)
  })
})
