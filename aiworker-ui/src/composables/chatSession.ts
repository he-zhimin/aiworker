import type { Ref, ComputedRef } from 'vue'
import type { Message } from '@/types'

/**
 * Shape of the chat session state shared from ChatConsole (provider) to
 * MainLayout (injector) so the global TaskMonitor rail can render the
 * run overview without ChatConsole having to mount it internally.
 *
 * All fields are reactive refs/computeds so the rail re-renders whenever the
 * underlying chat state changes.
 */
export interface ChatSessionState {
  messages: Ref<Message[]>
  isGenerating: Ref<boolean>
  agentType: ComputedRef<string | undefined>
  /** Active conversation id — lets the rail hold its visibility per session. */
  conversationId: ComputedRef<string>
}

/**
 * MainLayout is the PARENT of ChatConsole (router-view), so a plain
 * child→parent provide cannot work. Instead the layout provides the empty
 * holder ref below; ChatConsole injects it and writes its live session state
 * in. Because the holder is reactive, the layout re-renders on assignment
 * without either side knowing about the other.
 */
export type ChatSessionRef = Ref<ChatSessionState | null>

/** Symbol key used by provide/inject — avoids string-collision regressions. */
export const CHAT_SESSION_KEY = Symbol('ChatSession')

/**
 * Whether the run overview has anything worth showing. Mirrors
 * `RunOverviewPanel.hasContent` so MainLayout can keep the right rail from
 * occupying space (empty surface + border) when the panel itself renders
 * nothing. Exported here — single source of truth for both consumers.
 */
export function hasRunOverviewContent(messages: Message[]): boolean {
  for (let i = messages.length - 1; i >= 0; i--) {
    const m = messages[i]
    if (m.role !== 'assistant') continue
    const meta = m.metadata as any
    if (!meta) continue
    if (meta.plan?.steps?.length) return true
    if (Array.isArray(meta.generatedFiles) && meta.generatedFiles.length > 0) return true
    const segs = Array.isArray(meta.segments) ? meta.segments : []
    return segs.some(
      (s: any) => s?.type === 'tool_call' && String(s.toolName || '').startsWith('→'),
    )
  }
  return false
}

export function shouldShowTaskMonitor(
  messages: Message[],
  isGenerating: boolean,
  stickyConversationId: string | null,
  conversationId: string,
): boolean {
  return isGenerating
    || hasRunOverviewContent(messages)
    || (!!stickyConversationId && stickyConversationId === conversationId)
}
