// @vitest-environment happy-dom
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'

const h = vi.hoisted(() => {
  const handlers = new Map<string, Array<(data: any) => void>>()
  const stream = {
    on: (event: string, fn: (data: any) => void) => {
      const list = handlers.get(event) || []
      list.push(fn)
      handlers.set(event, list)
      return () => {
        const idx = list.indexOf(fn)
        if (idx >= 0) list.splice(idx, 1)
      }
    },
    connect: async () => {},
    disconnect: () => {},
    resetDedup: () => {},
  }
  return { handlers, stream }
})

vi.mock('../useStream', () => ({ useStream: () => h.stream }))

import { useChat } from '../useChat'

function emit(event: string, data: any = {}) {
  for (const fn of h.handlers.get(event) || []) fn(data)
}

describe('terminal streamPhase guard', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    h.handlers.clear()
    localStorage.clear()
  })

  it('keeps stopped phase when in-flight events from the ended run arrive', async () => {
    const chat = useChat({ baseUrl: '' })
    await chat.sendMessage('hi', { conversationId: 'c1', agentId: 'a1' })
    expect(chat.streamPhase.value).toBe('thinking')

    emit('done', { status: 'stopped' })
    expect(chat.streamPhase.value).toBe('stopped')

    emit('heartbeat', { currentPhase: 'thinking', queueLength: 0 })
    emit('thinking_delta', { delta: 'late reasoning' })
    emit('thinking_start', {})
    emit('phase', { phase: 'reasoning' })
    emit('tool_call_started', { toolCallId: 'late' })
    emit('delegation_start', {})
    expect(chat.streamPhase.value).toBe('stopped')
  })

  it('releases the guard on a new turn', async () => {
    const chat = useChat({ baseUrl: '' })
    await chat.sendMessage('first', { conversationId: 'c1', agentId: 'a1' })
    emit('done', { status: 'stopped' })
    expect(chat.streamPhase.value).toBe('stopped')

    await chat.sendMessage('second', { conversationId: 'c1', agentId: 'a1' })
    expect(chat.streamPhase.value).toBe('thinking')
    emit('phase', { phase: 'reasoning' })
    expect(chat.streamPhase.value).toBe('reasoning')
  })

  it('heals a stuck thinking bar from a terminal heartbeat when done was missed', async () => {
    const chat = useChat({ baseUrl: '' })
    await chat.sendMessage('hi', { conversationId: 'c1', agentId: 'a1' })
    expect(chat.streamPhase.value).toBe('thinking')
    expect(chat.isGenerating.value).toBe(true)

    emit('heartbeat', { currentPhase: 'completed', conversationId: 'c1', queueLength: 0 })
    expect(chat.streamPhase.value).toBe('completed')
    expect(chat.isGenerating.value).toBe(false)
  })

  it('still applies the phase metadata side effect while display phase is frozen', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: true, json: async () => ({}) })))
    const chat = useChat({ baseUrl: '' })
    await chat.sendMessage('hi', { conversationId: 'c1', agentId: 'a1' })
    // User Stop freezes the display phase but keeps the assistant placeholder,
    // which is exactly the window where late SSE events used to cause the flicker.
    await chat.stopGeneration()
    expect(chat.streamPhase.value).toBe('stopped')

    emit('phase', { phase: 'streaming', conversationId: 'c1' })
    expect(chat.streamPhase.value).toBe('stopped')
    expect((chat.messages.value[chat.messages.value.length - 1] as any).metadata.currentPhase).toBe('streaming')
    vi.unstubAllGlobals()
  })
})
