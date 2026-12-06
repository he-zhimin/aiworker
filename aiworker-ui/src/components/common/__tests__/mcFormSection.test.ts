// @vitest-environment happy-dom
import { afterEach, describe, expect, it } from 'vitest'
import { createApp, h } from 'vue'
import McFormSection from '../McFormSection.vue'

let app: ReturnType<typeof createApp> | undefined

afterEach(() => {
  app?.unmount()
  document.body.innerHTML = ''
})

describe('McFormSection', () => {
  it('renders title, description, body and actions', () => {
    app = createApp({
      setup: () => () => h(McFormSection, {
        title: 'General',
        description: 'Basic settings',
      }, {
        default: () => h('input', { class: 'field' }),
        actions: () => h('button', { class: 'save' }, 'Save'),
      }),
    })
    app.mount(document.body)

    expect(document.querySelector('.mc-form-section__title')?.textContent).toBe('General')
    expect(document.querySelector('.mc-form-section__desc')?.textContent).toBe('Basic settings')
    expect(document.querySelector('.field')).not.toBeNull()
    expect(document.querySelector('.save')?.textContent).toBe('Save')
  })
})
