import { describe, expect, it } from 'vitest'
import { hasRunOverviewContent, shouldShowTaskMonitor } from '@/composables/chatSession'
import type { Message } from '@/types'

const emptyAssistant = {
  id: 'assistant-1',
  conversationId: 'conv-1',
  role: 'assistant',
  content: '',
  metadata: {},
} as Message

describe('task monitor visibility', () => {
  it('shows for any generating agent before content arrives', () => {
    expect(shouldShowTaskMonitor([emptyAssistant], true, null, 'conv-1')).toBe(true)
  })

  it('hides when an idle conversation has no overview content', () => {
    expect(shouldShowTaskMonitor([emptyAssistant], false, null, 'conv-1')).toBe(false)
  })

  it('keeps overview content visible after generation ends', () => {
    const withTool = {
      ...emptyAssistant,
      metadata: {
        segments: [{ id: 'tool-1', type: 'tool_call', toolName: 'read_file', status: 'completed' }],
      },
    } as Message
    expect(hasRunOverviewContent([withTool])).toBe(false)
    expect(shouldShowTaskMonitor([withTool], false, null, 'conv-1')).toBe(false)
  })

  it('keeps a previously active conversation visible until switching sessions', () => {
    expect(shouldShowTaskMonitor([emptyAssistant], false, 'conv-1', 'conv-1')).toBe(true)
    expect(shouldShowTaskMonitor([emptyAssistant], false, 'conv-1', 'conv-2')).toBe(false)
  })
})
