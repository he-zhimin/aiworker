import { describe, it, expect } from 'vitest'
import { extractMessages, mergeRecentPage } from '@/utils/messageReconcile'
import type { Message } from '@/types'

function msg(partial: Record<string, any>): Message {
  return {
    id: '',
    role: 'user',
    content: '',
    status: 'completed',
    conversationId: 'c1',
    createTime: '2026-01-01T00:00:00',
    ...partial,
  } as unknown as Message
}

describe('extractMessages', () => {
  it('exposes nextCursor from the paged response', () => {
    const res = { data: { messages: [{ id: '1' }], hasMore: true, nextCursor: '987654321098765432' } }
    const out = extractMessages(res)
    expect(out.hasMore).toBe(true)
    expect(out.nextCursor).toBe('987654321098765432')
  })

  it('keeps legacy array responses compatible', () => {
    const out = extractMessages({ data: [{ id: '1' }, { id: '2' }] })
    expect(out.messages).toHaveLength(2)
    expect(out.hasMore).toBe(false)
    expect(out.nextCursor).toBeNull()
  })
})

describe('mergeRecentPage', () => {
  it('keeps already-loaded older pages when refreshing with the latest page', () => {
    const older = [
      msg({ id: '100', createTime: '2026-01-01T00:00:01' }),
      msg({ id: '150', createTime: '2026-01-01T00:00:02' }),
    ]
    // 本地还留着刚流式生成的 assistant 200（timeline 更丰富）
    const localLatest = msg({
      id: '200',
      role: 'assistant',
      content: 'done',
      createTime: '2026-01-01T00:00:03',
      metadata: { segments: [{ type: 'thinking' }, { type: 'text' }] } as any,
    })
    const fetched = [
      msg({ id: '200', role: 'assistant', content: 'done', createTime: '2026-01-01T00:00:03', metadata: '{}' }),
      msg({ id: '300', createTime: '2026-01-01T00:00:04' }),
    ]

    const merged = mergeRecentPage([...older, localLatest], fetched)
    expect(merged.map(m => String(m.id))).toEqual(['100', '150', '200', '300'])
    const assistant = merged.find(m => String(m.id) === '200') as any
    expect(assistant.metadata.segments).toHaveLength(2)
  })

  it('does not reorder when fetched page is empty', () => {
    const local = [msg({ id: '100' })]
    expect(mergeRecentPage(local, [])).toBe(local)
  })

  it('keeps the local delegation segment when the snapshot has the same timeline length', () => {
    const local = msg({
      id: '400',
      role: 'assistant',
      content: 'done',
      createTime: '2026-01-01T00:00:06',
      metadata: {
        segments: [
          { type: 'thinking', thinkingText: 'plan it' },
          { type: 'tool_call', toolName: '→ Planner', status: 'completed' },
        ],
      } as any,
    })
    // 服务端快照同样有两条段，但把委派记录成了原生 tool_call（没有 → 前缀）
    const fetched = msg({
      id: '400',
      role: 'assistant',
      content: 'done',
      createTime: '2026-01-01T00:00:06',
      metadata: {
        segments: [
          { type: 'thinking', thinkingText: 'plan it' },
          { type: 'tool_call', toolName: 'delegate_agent', status: 'completed' },
        ],
      } as any,
    })

    const merged = mergeRecentPage([local], [fetched])
    const segments = (merged[0] as any).metadata.segments
    expect(segments.some((s: any) => s.toolName === '→ Planner')).toBe(true)
  })

  it('prefers the snapshot when it already carries the delegation segment', () => {
    const local = msg({
      id: '500',
      role: 'assistant',
      content: 'done',
      createTime: '2026-01-01T00:00:07',
      metadata: {
        segments: [{ type: 'tool_call', toolName: '→ Planner', status: 'running' }],
      } as any,
    })
    const fetched = msg({
      id: '500',
      role: 'assistant',
      content: 'done',
      createTime: '2026-01-01T00:00:07',
      metadata: {
        segments: [{ type: 'tool_call', toolName: '→ Planner', status: 'completed' }],
      } as any,
    })

    const merged = mergeRecentPage([local], [fetched])
    const segments = (merged[0] as any).metadata.segments
    expect(segments[0].status).toBe('completed')
  })

  it('falls back to id-based reconcile for client-side temp ids', () => {
    const local = [
      msg({ id: 'uuid-a', role: 'assistant', content: 'temp', createTime: '2026-01-01T00:00:05' }),
    ]
    const fetched = [msg({ id: 'uuid-b', role: 'assistant', content: 'temp', createTime: '2026-01-01T00:00:05' })]
    const merged = mergeRecentPage(local, fetched)
    // 临时 id 全部进入 reconcile，最终只保留一条 assistant
    expect(merged.filter(m => m.role === 'assistant')).toHaveLength(1)
  })
})