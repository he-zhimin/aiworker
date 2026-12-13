// @vitest-environment happy-dom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createApp, h } from 'vue'
import RunOverviewPanel from '../RunOverviewPanel.vue'
import runOverviewSource from '../RunOverviewPanel.vue?raw'
import sidebarSource from '../ConversationSidebar.vue?raw'
import messageListSource from '../MessageList.vue?raw'
import chatInputSource from '../ChatInput.vue?raw'
import messageBubbleSource from '../MessageBubble.vue?raw'
import consoleSource from '@/views/ChatConsole.vue?raw'
import MessageList from '../MessageList.vue'
import type { Message } from '@/types'

vi.mock('@/composables/useToolLabel', () => ({
  useToolLabel: () => ({ getToolLabel: (name: string) => name }),
}))
vi.mock('vue-i18n', () => ({ useI18n: () => ({ t: (key: string) => key }) }))
vi.mock('/logo/aiworker_wordmark_black.png', () => ({ default: '/logo/aiworker_wordmark_black.png' }))
vi.mock('../MessageBubble.vue', () => ({ default: { props: ['message'], template: '<div>{{ message.content }}</div>' } }))
vi.mock('../CompressionSummary.vue', () => ({ default: { template: '<div />' } }))
vi.mock('../TeamAnnouncePanel.vue', () => ({ default: { template: '<div />' } }))

let app: ReturnType<typeof createApp> | undefined
let style: HTMLStyleElement | undefined

function installScopedStyle(source: string): void {
  const css = source.match(/<style scoped>([\s\S]*?)<\/style>/)?.[1] || ''
  style = document.createElement('style')
  style.textContent = css.replace(/\[data-v-[\w-]+\]/g, '')
  document.head.appendChild(style)
}

afterEach(() => {
  app?.unmount()
  app = undefined
  style?.remove()
  style = undefined
  document.body.innerHTML = ''
})

describe('chat design contracts', () => {
  it('keeps every task section chevron at the right edge', () => {
    installScopedStyle(runOverviewSource)
    app = createApp({
      setup: () => () => h(RunOverviewPanel, {
        embedded: true,
        keepVisible: true,
        isGenerating: false,
        messages: [{
          id: 'assistant-1',
          conversationId: 'conv-1',
          role: 'assistant',
          content: 'done',
          status: 'completed',
          metadata: { segments: [{ id: 'tool-1', type: 'tool_call', toolName: 'read_file', status: 'completed' }] },
        } as Message],
      }),
    })
    app.config.globalProperties.$t = (key: string) => key
    app.component('el-icon', { render: () => h('i') })
    app.mount(document.body)

    const chevrons = Array.from(document.querySelectorAll<HTMLElement>('.run-overview__section-chevron'))
    const badges = Array.from(document.querySelectorAll<HTMLElement>('.run-overview__card-badge'))
    expect(chevrons.length).toBeGreaterThan(0)
    expect(badges.length).toBeGreaterThan(0)
    expect(chevrons.every((node) => getComputedStyle(node).marginLeft === 'auto')).toBe(true)
    expect(badges.every((node) => getComputedStyle(node).marginLeft !== 'auto')).toBe(true)
  })

  it('keeps the sidebar collapse action compact and in the right-aligned header group', () => {
    const source = sidebarSource
    const actions = source.match(/<div class="panel-header-actions">([\s\S]*?)<\/div>/)?.[1] || ''
    const collapseStyle = source.match(/\.conv-collapse-btn\s*\{([\s\S]*?)\}/)?.[1] || ''
    expect(actions).toContain('conv-collapse-btn')
    expect(actions).toContain('aria-expanded')
    expect(collapseStyle).not.toContain('width: 100%')
  })

  it('uses shared surface, reading-axis and focus tokens across the chat workspace', () => {
    const sidebar = sidebarSource
    const input = chatInputSource
    const bubble = messageBubbleSource

    expect(sidebar).toContain('background: var(--mc-card-bg)')
    expect(sidebar).toMatch(/\.conv-search-box:focus-within\s*\{[\s\S]*?var\(--mc-primary\)/)
    expect(consoleSource).toMatch(/\.chat-area\s*\{[\s\S]*?background: var\(--mc-chat-bg\)/)
    expect(consoleSource).toMatch(/\.chat-header\s*\{[\s\S]*?min-height: 64px/)
    expect(input).toMatch(/\.input-area-container[^{]*\{[\s\S]*?max-width: var\(--mc-content-reading-width\)/)
    expect(input).toMatch(/\.input-area:focus-within\s*\{[\s\S]*?var\(--mc-primary\)/)
    expect(bubble).toContain('max-width: var(--mc-content-reading-width)')
  })

  it('uses the shared 960px reading column for messages and the welcome state', () => {
    document.documentElement.style.setProperty('--mc-content-reading-width', '960px')
    installScopedStyle(messageListSource)
    app = createApp({
      setup: () => () => h(MessageList, {
        messages: [{ id: '1', conversationId: 'conv-1', role: 'user', content: 'hello' } as Message],
      }),
    })
    app.config.globalProperties.$t = (key: string) => key
    app.component('el-icon', { render: () => h('i') })
    app.mount(document.body)

    expect(getComputedStyle(document.querySelector('.message-list-content')!).maxWidth).toBe('960px')
    document.documentElement.style.removeProperty('--mc-content-reading-width')
  })

  it('keeps the welcome state on the same reading axis', () => {
    document.documentElement.style.setProperty('--mc-content-reading-width', '960px')
    installScopedStyle(messageListSource)
    app = createApp({
      setup: () => () => h(MessageList, { messages: [] }),
    })
    app.config.globalProperties.$t = (key: string) => key
    app.component('el-icon', { render: () => h('i') })
    app.mount(document.body)

    expect(getComputedStyle(document.querySelector('.welcome-screen')!).maxWidth).toBe('960px')
    document.documentElement.style.removeProperty('--mc-content-reading-width')
  })

  // 员工视角（切换员工后左侧历史会话只显示该员工）相关的接线契约。
  // 这些点一旦脱钩，侧边栏就会退化成「切换员工无反应」：
  //  - locked-agent 之前被硬编码成 false，退出条永远不渲染；
  //  - exitAgentScope 只改 lockedAgentMode，而列表过滤只看 allAgentsFilter，
  //    于是「查看全部」点了没反应。
  it('binds the agent scope bar to the live employee scope state', () => {
    expect(consoleSource).toContain(':locked-agent="lockedAgentMode"')
    expect(consoleSource).not.toContain(':locked-agent="false"')
    expect(sidebarSource).toContain('v-if="lockedAgent && (!collapsed || isMobile)"')
    expect(sidebarSource).toContain("@click=\"emit('exit-agent-scope')\"")
  })

  it('keeps the agent scope flags in sync when switching or leaving the scope', () => {
    expect(consoleSource).toContain('applyAgentScope(scopeForPickedAgent())')
    expect(consoleSource).toContain('applyAgentScope(scopeForAllAgents())')
    // 列表过滤必须复用同一个纯函数，不能出现第二份过滤实现。
    expect(consoleSource).toContain('filterConversationsByAgent(conversations.value, selectedAgentId.value, allAgentsFilter.value)')
  })
})
