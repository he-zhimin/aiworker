import { describe, expect, it } from 'vitest'
import {
  ALL_AGENTS,
  filterConversationsByAgent,
  scopeForAllAgents,
  scopeForPickedAgent,
} from '@/utils/agentScope'
import type { Conversation } from '@/types'

function conv(conversationId: string, agentId: string | number | null): Conversation {
  return {
    conversationId,
    title: conversationId,
    agentId: agentId as string | number,
    messageCount: 0,
  }
}

const CONVERSATIONS: Conversation[] = [
  conv('c1', 100),
  conv('c2', 100),
  conv('c3', 200),
  // 历史脏数据：没有归属员工的会话。
  conv('c4', null),
]

describe('filterConversationsByAgent — 左侧历史会话跟随员工', () => {
  it('只看某个员工时，只返回该员工的会话', () => {
    const r = filterConversationsByAgent(CONVERSATIONS, 100, false)
    expect(r.map(c => c.conversationId)).toEqual(['c1', 'c2'])
  })

  it('切换到另一个员工后，列表跟着换成该员工的会话', () => {
    const r = filterConversationsByAgent(CONVERSATIONS, 200, false)
    expect(r.map(c => c.conversationId)).toEqual(['c3'])
  })

  it('数字 / 字符串 id 视为同一个员工（后端返数字、前端持字符串）', () => {
    expect(filterConversationsByAgent(CONVERSATIONS, '100', false)).toHaveLength(2)
  })

  it('「全部员工」视角返回全量列表', () => {
    const r = filterConversationsByAgent(CONVERSATIONS, 100, true)
    expect(r).toHaveLength(CONVERSATIONS.length)
  })

  it('没有选中员工时返回全量列表', () => {
    expect(filterConversationsByAgent(CONVERSATIONS, '', false)).toHaveLength(CONVERSATIONS.length)
    expect(filterConversationsByAgent(CONVERSATIONS, null, false)).toHaveLength(CONVERSATIONS.length)
  })

  it('员工 id 为 null 的历史会话不会出现在任何员工的过滤结果里', () => {
    expect(filterConversationsByAgent(CONVERSATIONS, 100, false).some(c => c.conversationId === 'c4'))
      .toBe(false)
  })
})

describe('员工视角状态（allAgentsFilter 与 lockedAgentMode 必须同时切换）', () => {
  it('选中具体员工：列表按员工过滤，且处于员工视角（侧边栏显示退出条）', () => {
    expect(scopeForPickedAgent()).toEqual({ allAgentsFilter: false, lockedAgentMode: true })
  })

  it('选中「全部员工」：列表不过滤，且退出员工视角', () => {
    expect(scopeForAllAgents()).toEqual({ allAgentsFilter: true, lockedAgentMode: false })
  })

  it('「全部员工」视角下退出员工视角后，列表恢复全量', () => {
    const scope = scopeForAllAgents()
    const r = filterConversationsByAgent(CONVERSATIONS, 100, scope.allAgentsFilter)
    expect(r).toHaveLength(CONVERSATIONS.length)
    expect(scope.lockedAgentMode).toBe(false)
  })
})

describe('ALL_AGENTS 常量', () => {
  it('与 AgentPickerDialog 的 allValue 默认值一致', () => {
    expect(ALL_AGENTS).toBe('__all__')
  })
})
