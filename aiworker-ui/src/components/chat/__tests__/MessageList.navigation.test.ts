// @vitest-environment happy-dom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createApp, h, nextTick, ref } from 'vue'
import MessageList from '../MessageList.vue'
import type { Message } from '@/types'

vi.mock('vue-i18n', () => ({ useI18n: () => ({ t: (key: string) => key }) }))
vi.mock('/logo/aiworker_wordmark_black.png', () => ({ default: '/logo/aiworker_wordmark_black.png' }))
vi.mock('../MessageBubble.vue', () => ({
  default: { props: ['message'], template: '<div class="message-bubble-stub">{{ message.content }}</div>' },
}))
vi.mock('../CompressionSummary.vue', () => ({ default: { template: '<div />' } }))
vi.mock('../TeamAnnouncePanel.vue', () => ({ default: { template: '<div />' } }))

const messages = [
  { id: '1', conversationId: 'conv-1', role: 'user', content: 'first' },
  { id: '193847283746283746', conversationId: 'conv-1', role: 'user', content: 'target' },
] as Message[]

let app: ReturnType<typeof createApp> | undefined

afterEach(() => {
  app?.unmount()
  app = undefined
  vi.restoreAllMocks()
  document.body.innerHTML = ''
})

describe('MessageList exact-message navigation', () => {
  it('renders stable data-message-id attributes without losing Snowflake precision', async () => {
    app = createApp({ setup: () => () => h(MessageList, { messages }) })
    app.component('el-icon', { render: () => null })
    app.config.globalProperties.$t = (key: string) => key
    app.mount(document.body)

    const rows = document.querySelectorAll('.message-row[data-message-id]')
    expect(Array.from(rows, row => row.getAttribute('data-message-id'))).toEqual([
      '1', '193847283746283746',
    ])
  })

  it('scrolls to and highlights the exact loaded message', async () => {
    const list = ref<any>(null)
    app = createApp({ setup: () => () => h(MessageList, { ref: list, messages }) })
    app.component('el-icon', { render: () => null })
    app.config.globalProperties.$t = (key: string) => key
    app.mount(document.body)

    const target = document.querySelector('[data-message-id="193847283746283746"]') as HTMLElement
    const scrollIntoView = vi.fn()
    target.scrollIntoView = scrollIntoView

    await list.value.scrollToMessage('193847283746283746')

    expect(scrollIntoView).toHaveBeenCalledWith({ behavior: 'smooth', block: 'center' })
    expect(target.classList.contains('is-message-highlighted')).toBe(true)
    expect(document.querySelector('[data-message-id="1"]')?.classList.contains('is-message-highlighted')).toBe(false)
  })

  it('returns false when the target is not loaded', async () => {
    const list = ref<any>(null)
    app = createApp({ setup: () => () => h(MessageList, { ref: list, messages }) })
    app.component('el-icon', { render: () => null })
    app.config.globalProperties.$t = (key: string) => key
    app.mount(document.body)

    const result = await list.value.scrollToMessage('missing')

    expect(result).toBe(false)
    expect(document.querySelector('.is-message-highlighted')).toBeNull()
  })

  it('locates a target added by a later messages load', async () => {
    const currentMessages = ref<Message[]>([])
    const list = ref<any>(null)
    app = createApp({
      setup: () => () => h(MessageList, { ref: list, messages: currentMessages.value }),
    })
    app.component('el-icon', { render: () => null })
    app.config.globalProperties.$t = (key: string) => key
    app.mount(document.body)

    currentMessages.value = messages
    await nextTick()
    const target = document.querySelector('[data-message-id="193847283746283746"]') as HTMLElement
    target.scrollIntoView = vi.fn()

    expect(await list.value.scrollToMessage('193847283746283746')).toBe(true)
    expect(target.classList.contains('is-message-highlighted')).toBe(true)
  })
})
