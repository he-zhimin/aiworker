// @vitest-environment happy-dom
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'
import design from '../../../../DESIGN.md?raw'

const css = readFileSync(resolve(process.cwd(), 'src/assets/main.css'), 'utf8')

describe('shared design system contracts', () => {
  it('documents page archetypes and state rules', () => {
    expect(design).toContain('页面 archetype')
    expect(design).toContain('loading')
    expect(design).toContain('empty')
    expect(design).toContain('error')
  })

  it('defines workspace, reading, management and canvas shells', () => {
    expect(css).toContain('--mc-form-content-width: 1120px')
    expect(css).toMatch(/\.mc-workspace-shell\s*\{[\s\S]*?min-height: 0/)
    expect(css).toMatch(/\.mc-reading-shell[^{]*\{[\s\S]*?max-width: var\(--mc-content-reading-width\)/)
    expect(css).toMatch(/\.mc-management-shell\s*\{[\s\S]*?min-width: 0/)
    expect(css).toMatch(/\.mc-canvas-shell\s*\{[\s\S]*?overflow: hidden/)
  })

  it('does not create a stacking context on the shared page inner', () => {
    const block = css.match(/\.mc-page-inner\s*\{([\s\S]*?)\}/)?.[1] || ''
    expect(block).not.toMatch(/z-index\s*:/)
    expect(block).not.toMatch(/transform\s*:/)
    expect(block).not.toMatch(/filter\s*:/)
    expect(block).not.toMatch(/backdrop-filter\s*:/)
  })

  it('defines shared controls, form sections, tables and states', () => {
    expect(css).toMatch(/\.mc-btn:focus-visible[\s\S]*?var\(--mc-primary\)/)
    expect(css).toMatch(/\.mc-form-section\s*\{[\s\S]*?border: 1px solid var\(--mc-border\)/)
    expect(css).toMatch(/\.mc-table-toolbar\s*\{[\s\S]*?flex-wrap: wrap/)
    expect(css).toMatch(/\.mc-state-view\s*\{[\s\S]*?text-align: center/)
    expect(css).toMatch(/\.mc-page-header__actions\s*\{[\s\S]*?justify-content: flex-end/)
    expect(css).toMatch(/\.mc-btn--ghost\s*\{[\s\S]*?background: transparent/)
    expect(css).toMatch(/\.mc-form-section__actions\s*\{[\s\S]*?flex-wrap: wrap/)
  })

  it('lets the workspace page scroll in the compact breakpoint', () => {
    const compact = css.match(/@media \(max-width: 900px\) \{([\s\S]*?)\n\}/)?.[1] || ''
    const shell = compact.match(/\.mc-workspace-shell\s*\{([\s\S]*?)\}/)?.[1] || ''
    expect(shell).toMatch(/height:\s*auto/)
    expect(shell).toMatch(/overflow:\s*visible/)
  })

  it('keeps section chevrons at the right edge', () => {
    expect(css).toMatch(/\.mc-section-card__chevron\s*\{[\s\S]*?margin-left: auto/)
  })

  it('uses a solid stat card instead of a gradient', () => {
    const block = css.match(/\.stat-card\s*\{([\s\S]*?)\}/)?.[1] || ''
    expect(block).not.toContain('linear-gradient')
    expect(block).toContain('color-mix')
  })
})
