// @vitest-environment happy-dom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createApp, h } from 'vue'
import McStateView from '../McStateView.vue'

let app: ReturnType<typeof createApp> | undefined

afterEach(() => {
  app?.unmount()
  document.body.innerHTML = ''
})

describe('McStateView', () => {
  it('renders loading as a status region', () => {
    app = createApp({
      setup: () => () => h(McStateView, { state: 'loading', title: 'Loading' }),
    })
    app.mount(document.body)

    expect(document.querySelector('.mc-state-view')?.getAttribute('role')).toBe('status')
    expect(document.querySelector('.mc-state-view__title')?.textContent).toBe('Loading')
  })

  it('renders empty action slot', () => {
    app = createApp({
      setup: () => () => h(McStateView, { state: 'empty', title: 'No items' }, {
        action: () => h('button', { class: 'create' }, 'Create'),
      }),
    })
    app.mount(document.body)

    expect(document.querySelector('.create')?.textContent).toBe('Create')
  })

  it('emits retry from the error action', async () => {
    const retry = vi.fn()
    app = createApp({
      setup: () => () => h(McStateView, {
        state: 'error',
        title: 'Failed',
        retryText: 'Retry',
        onRetry: retry,
      }),
    })
    app.mount(document.body)

    const button = document.querySelector<HTMLButtonElement>('.mc-state-view__retry')
    expect(button).not.toBeNull()
    button?.click()
    await Promise.resolve()
    expect(retry).toHaveBeenCalledOnce()
  })
})
