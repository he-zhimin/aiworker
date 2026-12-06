// @vitest-environment happy-dom
import { afterEach, describe, expect, it } from 'vitest'
import { createApp, h } from 'vue'
import McPageHeader from '../McPageHeader.vue'

let app: ReturnType<typeof createApp> | undefined

afterEach(() => {
  app?.unmount()
  document.body.innerHTML = ''
})

describe('McPageHeader', () => {
  it('renders title, description, kicker and slots', () => {
    app = createApp({
      setup: () => () => h(McPageHeader, {
        kicker: 'Workspace',
        title: 'Employees',
        description: 'Manage your team',
      }, {
        meta: () => h('span', { class: 'meta' }, 'Meta'),
        actions: () => h('button', { class: 'action' }, 'Create'),
      }),
    })
    app.mount(document.body)

    expect(document.querySelector('.mc-page-header--shared h1')?.textContent).toBe('Employees')
    expect(document.querySelector('.mc-page-kicker')?.textContent).toBe('Workspace')
    expect(document.querySelector('.mc-page-desc')?.textContent).toBe('Manage your team')
    expect(document.querySelector('.meta')?.textContent).toBe('Meta')
    expect(document.querySelector('.action')?.textContent).toBe('Create')
  })

  it('omits optional kicker and description', () => {
    app = createApp({
      setup: () => () => h(McPageHeader, { title: 'Simple' }),
    })
    app.mount(document.body)

    expect(document.querySelector('.mc-page-kicker')).toBeNull()
    expect(document.querySelector('.mc-page-desc')).toBeNull()
  })
})
