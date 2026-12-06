// @vitest-environment happy-dom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createApp, h, nextTick, ref } from 'vue'
import RunOverviewPanel from '../RunOverviewPanel.vue'
import type { Message } from '@/types'

vi.mock('@/composables/useToolLabel', () => ({
  useToolLabel: () => ({ getToolLabel: (name: string) => name }),
}))

const message: Message = {
  id: 'assistant-1',
  conversationId: 'conv-1',
  role: 'assistant',
  content: 'done',
  status: 'completed',
  metadata: {
    segments: [
      { id: 'delegation-1', type: 'tool_call', toolName: '→ Planner', status: 'completed' },
      { id: 'tool-1', type: 'tool_call', toolName: 'read_file', status: 'completed' },
    ],
  },
} as Message

let app: ReturnType<typeof createApp> | undefined

afterEach(() => {
  app?.unmount()
  app = undefined
  document.body.innerHTML = ''
})

describe('RunOverviewPanel collapsed model', () => {
  it('shows during any agent generation and hides when idle without content', async () => {
    const generating = ref(true)
    app = createApp({
      setup() {
        return () => h(RunOverviewPanel, {
          embedded: true,
          messages: [{ ...message, metadata: {} }],
          isGenerating: generating.value,
          agentType: 'react',
        })
      },
    })
    app.config.globalProperties.$t = (key: string) => key
    app.component('el-icon', { render: () => null })
    app.mount(document.body)

    expect(document.querySelector('.run-overview')).not.toBeNull()
    expect(document.querySelector('.run-overview__header')).not.toBeNull()

    generating.value = false
    await nextTick()
    expect(document.querySelector('.run-overview')).toBeNull()
  })

  it('shows the latest eight tool calls and expands the full list', async () => {
    const segments = Array.from({ length: 10 }, (_, index) => ({
      id: `tool-${index}`,
      type: 'tool_call',
      toolName: `tool_${index}`,
      status: 'completed',
      timestamp: String(1796374522278 + index) as unknown as number,
    }))
    app = createApp({
      setup() {
        return () => h(RunOverviewPanel, {
          embedded: true,
          keepVisible: true,
          messages: [{ ...message, metadata: { segments } } as Message],
          isGenerating: false,
        })
      },
    })
    app.config.globalProperties.$t = (key: string) => key
    app.component('el-icon', { render: () => null })
    app.mount(document.body)

    expect(document.querySelectorAll('.run-overview__timeline-item')).toHaveLength(8)
    expect(document.querySelector('.run-overview__timeline-name')?.textContent).toBe('tool_2')
    expect(document.querySelector('.run-overview__timeline-time')?.textContent).toMatch(/^\d{2}:\d{2}:\d{2}$/)

    const toggle = document.querySelector('.run-overview__tools-more') as HTMLButtonElement
    expect(toggle.textContent).toContain('chat.runOverview.viewAllTools')
    toggle.click()
    await nextTick()
    expect(document.querySelectorAll('.run-overview__timeline-item')).toHaveLength(10)

    toggle.click()
    await nextTick()
    expect(document.querySelectorAll('.run-overview__timeline-item')).toHaveLength(8)
  })

  it('collapses each section independently with accessible state', async () => {
    app = createApp({
      setup() {
        return () => h(RunOverviewPanel, {
          embedded: true,
          keepVisible: true,
          messages: [message],
          isGenerating: false,
        })
      },
    })
    app.config.globalProperties.$t = (key: string) => key
    app.component('el-icon', { render: () => null })
    app.mount(document.body)

    const planToggle = document.querySelector('[data-section-toggle="plan"]') as HTMLButtonElement
    const toolToggle = document.querySelector('[data-section-toggle="tools"]') as HTMLButtonElement
    expect(planToggle.getAttribute('aria-expanded')).toBe('true')
    expect(toolToggle.getAttribute('aria-expanded')).toBe('true')

    planToggle.click()
    await nextTick()
    expect(planToggle.getAttribute('aria-expanded')).toBe('false')
    expect(document.querySelector('.run-overview__plan-body')).toBeNull()
    expect(document.querySelector('.run-overview__timeline')).not.toBeNull()
    expect(toolToggle.getAttribute('aria-expanded')).toBe('true')

    planToggle.click()
    await nextTick()
    expect(planToggle.getAttribute('aria-expanded')).toBe('true')
    expect(document.querySelector('.run-overview__plan-body')).not.toBeNull()
  })

  it('restores the host collapsed state after remounting', async () => {
    const collapsed = ref(true)
    const mounted = ref(false)

    app = createApp({
      setup() {
        return () => h('aside', { style: { width: collapsed.value ? '44px' : '300px' } }, [
          mounted.value
            ? h(RunOverviewPanel, {
                collapsed: collapsed.value,
                'onUpdate:collapsed': (value: boolean) => { collapsed.value = value },
                embedded: true,
                keepVisible: true,
                messages: [message],
                isGenerating: false,
              })
            : null,
        ])
      },
    })
    app.config.globalProperties.$t = (key: string) => key
    app.component('el-icon', { render: () => null })
    app.mount(document.body)

    mounted.value = true
    await nextTick()

    expect(document.querySelector('.run-overview')?.classList.contains('is-collapsed')).toBe(true)
    expect(document.querySelector('.run-overview__rail')).not.toBeNull()
    expect((document.querySelector('aside') as HTMLElement).style.width).toBe('44px')

    const rail = document.querySelector('.run-overview__rail') as HTMLButtonElement
    expect(rail.type).toBe('button')
    expect(rail.getAttribute('aria-label')).toBe('chat.runOverview.expand')
    rail.click()
    await nextTick()
    expect(document.querySelector('.run-overview__timeline-item.completed .run-overview__timeline-dot')).not.toBeNull()

    const collapse = document.querySelector('.run-overview__collapse') as HTMLButtonElement
    expect(collapse.type).toBe('button')
    expect(collapse.getAttribute('aria-label')).toBe('chat.runOverview.collapse')
    collapse.click()
    await nextTick()
    expect(collapsed.value).toBe(true)

    const expandedRail = document.querySelector('.run-overview__rail') as HTMLButtonElement
    expandedRail.click()
    await nextTick()

    expect(collapsed.value).toBe(false)
    expect(document.querySelector('.run-overview')?.classList.contains('is-collapsed')).toBe(false)
    expect((document.querySelector('aside') as HTMLElement).style.width).toBe('300px')
  })
})
