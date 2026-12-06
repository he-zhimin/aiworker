// @vitest-environment happy-dom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createApp, h } from 'vue'
import McSectionCard from '../McSectionCard.vue'

let app: ReturnType<typeof createApp> | undefined

afterEach(() => {
  app?.unmount()
  document.body.innerHTML = ''
})

describe('McSectionCard', () => {
  it('collapses content and keeps aria state in sync', async () => {
    const toggleEvent = vi.fn()
    app = createApp({
      setup: () => () => h(McSectionCard, {
        title: 'Details',
        collapsible: true,
        defaultOpen: true,
        onToggle: toggleEvent,
      }, { default: () => h('p', { class: 'content' }, 'Body') }),
    })
    app.mount(document.body)

    const toggle = document.querySelector<HTMLButtonElement>('.mc-section-card__header')
    const panel = document.querySelector<HTMLElement>('.mc-section-card__body')
    expect(toggle?.getAttribute('aria-expanded')).toBe('true')
    expect(toggle?.getAttribute('aria-controls')).toBe(panel?.id)
    expect(panel?.hidden).toBe(false)

    toggle?.click()
    await Promise.resolve()
    expect(toggle?.getAttribute('aria-expanded')).toBe('false')
    expect(panel?.hidden).toBe(true)
    expect(toggleEvent).toHaveBeenCalledWith(false)
  })

  it('always shows a non-collapsible body', () => {
    app = createApp({
      setup: () => () => h(McSectionCard, {
        title: 'Details',
        collapsible: false,
        defaultOpen: false,
      }, { default: () => h('p', { class: 'content' }, 'Body') }),
    })
    app.mount(document.body)

    expect(document.querySelector<HTMLElement>('.mc-section-card__body')?.hidden).toBe(false)
  })

  it('renders toolbar and footer slots', () => {
    app = createApp({
      setup: () => () => h(McSectionCard, { title: 'Runs' }, {
        toolbar: () => h('span', { class: 'toolbar' }, 'Filter'),
        default: () => h('p', 'Body'),
        footer: () => h('span', { class: 'footer' }, 'Done'),
      }),
    })
    app.mount(document.body)

    expect(document.querySelector('.toolbar')?.textContent).toBe('Filter')
    expect(document.querySelector('.footer')?.textContent).toBe('Done')
  })
})
