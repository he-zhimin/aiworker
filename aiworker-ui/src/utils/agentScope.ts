import type { Conversation } from '@/types'

/**
 * 员工筛选框里「全部员工」那一行的取值。
 *
 * AgentPickerDialog 的 allValue 默认值与之保持一致（见 components/common/
 * AgentPickerDialog.vue），因此这里的常量是「全部员工」语义的唯一来源。
 */
export const ALL_AGENTS = '__all__'

/**
 * 左侧会话列表的视角状态。
 *
 * - allAgentsFilter：列表是否放弃按员工过滤（「全部员工」视角）。
 * - lockedAgentMode：是否处于「员工视角」（URL 带 locked=1），侧边栏据此显示
 *   「仅显示该员工的会话 / 查看全部」的退出条。
 */
export interface AgentScopeState {
  allAgentsFilter: boolean
  lockedAgentMode: boolean
}

/**
 * 左侧会话列表的可见集合 —— 与 ChatConsole 的 visibleConversations 同源。
 *
 * 「全部员工」视角（或没有选中员工）返回全量；否则只返回当前员工的会话。
 * 员工 id 用字符串比较，避免后端返回数字、前端持有字符串时过滤失效。
 */
export function filterConversationsByAgent(
  conversations: Conversation[],
  selectedAgentId: string | number | null | undefined,
  allAgentsFilter: boolean,
): Conversation[] {
  if (allAgentsFilter || !selectedAgentId) return conversations
  return conversations.filter(
    c => c.agentId != null && String(c.agentId) === String(selectedAgentId),
  )
}

/**
 * 选中某个具体员工后的视角：列表切到该员工（历史会话跟随员工），
 * 同时进入可退出的「员工视角」。
 */
export function scopeForPickedAgent(): AgentScopeState {
  return { allAgentsFilter: false, lockedAgentMode: true }
}

/**
 * 选中「全部员工」（或点击侧边栏「查看全部」）后的视角：列表回到全量，
 * 并退出员工视角（侧边栏不再显示退出条）。
 */
export function scopeForAllAgents(): AgentScopeState {
  return { allAgentsFilter: true, lockedAgentMode: false }
}
