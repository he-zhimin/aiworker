<template>
  <div class="mc-page-shell chat-console-shell">
    <div class="mc-page-frame chat-console-frame">
      <div class="chat-layout mc-surface-card">
        <!-- 移动端会话面板遮罩 -->
        <Transition name="fade">
          <div v-if="isMobile && convPanelOpen" class="conv-backdrop" @click="convPanelOpen = false"></div>
        </Transition>

    <!-- 会话侧边栏 -->
    <ConversationSidebar
      :conversations="visibleConversations"
      :current-conversation-id="currentConversationId"
      :agents="agents"
      :selected-agent-id="selectedAgentId"
      :locked-agent="lockedAgentMode"
      :allow-all-agents="true"
      :agent-filter-value="allAgentsFilter ? ALL_AGENTS : selectedAgentId"
      :collapsed="convPanelCollapsed"
      :mobile-open="convPanelOpen"
      :is-mobile="isMobile"
      @select="selectConversation"
      @new-chat="newConversation"
      @agent-picked="onAgentPicked"
      @exit-agent-scope="exitAgentScope"
      @toggle-collapse="toggleConvPanel"
      @refresh="loadConversations"
      @deleted="onConversationsDeleted"
    />

    <!-- 主聊天区域 -->
    <div
      class="chat-area"
      @dragenter.prevent="onDragEnter"
      @dragover.prevent
      @dragleave="onDragLeave"
      @drop.prevent="onDrop"
    >
      <!-- 拖拽上传遮罩 -->
      <Transition name="fade">
        <div v-if="isDragging" class="drop-overlay">
          <div class="drop-overlay__content">
            <el-icon><UploadFilled /></el-icon>
            <span>{{ $t('chat.dropToUpload') }}</span>
          </div>
        </div>
      </Transition>
      <!-- 头部 -->
      <div class="chat-header">
        <div class="chat-header-left">
          <button
            v-if="isMobile"
            type="button"
            class="conv-toggle-btn"
            :aria-label="$t('chat.conversations')"
            :title="$t('chat.conversations')"
            @click="convPanelOpen = !convPanelOpen"
          >
            <el-icon><ChatDotRound /></el-icon>
          </button>
          <div class="chat-stage-copy" v-if="currentAgent">
            <!--
              Header reads as "who is this employee" — name + tagline.
              The runtime mode (ReAct / Plan-Execute) is technical jargon
              to end users and lives in the badge tooltip instead, so the
              header doesn't get polluted.
            -->
            <div
              class="agent-badge"
              :title="`${currentAgent.name}${currentAgentRuntimeMode ? ' · ' + currentAgentRuntimeMode : ''}`"
            >
              <span class="agent-badge-icon">
                <AiWorkerLogo
                  v-if="isLocalLogoIcon(currentAgent?.icon)"
                  :size="22"
                  alt="aiworker"
                  class="agent-badge-logo"
                />
                <span v-else class="agent-badge-avatar">
                  <AgentAvatar
                    :icon="currentAgent.icon"
                    :seed="currentAgent.id"
                    :role="agentAvatarRoleText(currentAgent)"
                    :alt="currentAgent.name"
                  />
                </span>
              </span>
              <div class="agent-badge-text">
                <span class="agent-badge-name">{{ currentAgent.name }}</span>
              </div>
              <span class="status-dot" :class="connectionStatusClass" :title="connectionStatusLabel"></span>
            </div>
          </div>
          <div v-else class="no-agent-hint">{{ $t('chat.selectAgent') }}</div>
        </div>
        <div class="chat-header-right">
          <!-- Model selector — Issue #81 v2 R3: always pass full providers + show-all-states
               so unhealthy rows render as dimmed entries with status chips and a Fix
               button instead of disappearing entirely. -->
          <ModelSelector
            :providers="selectorProviders"
            :can-configure="isAdmin"
            :active-value="activeModelValue"
            :active-label="activeModelLabel"
            :saving="modelSaving"
            :show-all-states="true"
            @select="selectModel"
            @navigate-fix="onModelSelectorFix"
          />
          <!-- Overflow menu -->
          <div class="header-overflow-wrap">
            <button
              ref="headerBtnRef"
              type="button"
              class="header-btn"
              :aria-label="$t('common.more')"
              :aria-expanded="headerMenuOpen"
              aria-haspopup="menu"
              :title="$t('common.more')"
              @click="headerMenuOpen = !headerMenuOpen"
            >
              <svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor"><circle cx="12" cy="5" r="1.5"/><circle cx="12" cy="12" r="1.5"/><circle cx="12" cy="19" r="1.5"/></svg>
            </button>
            <DropdownMenu
              :open="headerMenuOpen"
              :anchor="headerBtnRef"
              :items="headerMenuItems"
              @select="onHeaderMenuSelect"
              @close="headerMenuOpen = false"
            >
              <template #item-icon="{ item }">
                <el-icon v-if="item.key === 'config'"><Setting /></el-icon>
                <el-icon v-else-if="item.key === 'clear'"><Delete /></el-icon>
              </template>
            </DropdownMenu>
          </div>
        </div>
      </div>

      <div v-if="messageNavigationNotice" class="message-navigation-notice" role="status">
        <span>{{ messageNavigationNotice }}</span>
        <button type="button" class="header-btn" :aria-label="$t('common.close')" @click="messageNavigationNotice = ''">
          <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
            <path d="M18 6 6 18M6 6l12 12" />
          </svg>
        </button>
      </div>

      <!-- 使用组件化的 MessageList -->
      <MessageList
        ref="messageListRef"
        :messages="messages"
        :loading="isGenerating"
        :assistant-icon="currentAgent?.icon || ''"
        :assistant-avatar-src="currentAgentAvatarSrc"
        :assistant-name="currentAgent?.name || ''"
        :user-icon="userInitial"
        :user-avatar-src="userAvatarSrc"
        :user-name="userProfile.displayName"
        :title="blockingPrompt ? modelPromptText.title : $t('app.title')"
        :subtitle="blockingPrompt ? modelPromptText.desc : $t('chat.subtitle')"
        :suggestions="blockingPrompt ? [] : suggestions"
        :has-more="messagesHasMore"
        :loading-older="loadingOlderMessages"
        @load-more="loadOlderMessages"
        @regenerate="handleRegenerate"
        @rewind="handleRewind"
        @suggestion-click="sendSuggestion"
        @toggle-thinking="handleToggleThinking"
        @approve="handleApprove"
        @approve-always="handleApproveAlways"
        @deny="handleDeny"
      >
        <!-- Issue #81 v2 R2: blocking-only popup. Recoverable cases use the
             non-blocking <RecoverableModelBanner> below instead. -->
        <template v-if="blockingPrompt" #empty>
          <div class="model-prompt">
            <div class="model-prompt-title">{{ modelPromptText.title }}</div>
            <div class="model-prompt-desc">{{ modelPromptText.desc }}</div>
            <div class="model-prompt-actions">
              <button class="btn-primary" @click="handlePrimaryAction">
                {{ primaryActionLabel }}
              </button>
              <button
                v-if="bestSwitchTarget"
                class="btn-secondary"
                @click="switchToBestTarget"
              >
                {{ $t('chat.promptAction.switchToModel', { name: bestSwitchTarget.label }) }}
              </button>
            </div>
          </div>
        </template>
      </MessageList>

      <!-- Issue #81: non-blocking banner — active provider is unhealthy but the
           backend fallback chain has a LIVE provider to take over. -->
      <RecoverableModelBanner
        v-if="recoverablePrompt && activeProvider && bestFallbackName"
        :provider-name="activeProvider.name"
        :fallback-name="bestFallbackName"
        @dismiss="recoverableDismissed = true"
      />

      <!-- Cron job in-flight placeholder — visible while T2 hasn't committed
           the assistant message yet. Populated by pollActivity → /cron-jobs/active-runs. -->
      <div v-if="activeCronRuns.length > 0" class="cron-running-bar">
        <div v-for="run in activeCronRuns" :key="run.runId" class="cron-running-item">
          <span class="cron-running-spinner">🌀</span>
          <span class="cron-running-text">
            <strong>{{ run.jobName || $t('chat.cronRunning.fallbackName') }}</strong>
            <span class="cron-running-meta">
              · {{ $t('chat.cronRunning.executing') }}
              <template v-if="run.startedAt"> · {{ elapsedLabel(run.startedAt) }}</template>
            </span>
          </span>
        </div>
      </div>

      <!-- Terminal-state announcement after a goal completed or exhausted
           in this conversation. Auto-dismisses when the user clicks × or
           starts a new goal. -->
      <GoalSystemLine
        v-if="goalTerminalForCurrent && currentConversationId"
        :variant="goalTerminalForCurrent.status"
        :title="goalSystemLineTitle"
        :detail="goalSystemLineDetail"
        class="goal-system-line-slot"
        @click.stop="onGoalSystemLineDismiss"
      />

      <!-- Inline "set a goal?" invitation shown after the first assistant
           reply when the conversation has no active goal and the user
           hasn't dismissed it for this conv. -->
      <GoalSetInlinePrompt
        v-if="showGoalSetPrompt"
        :conversation-id="currentConversationId"
        :agent-id="String(selectedAgentId)"
        :workspace-id="String(currentWorkspaceId || '1')"
        :suggested-title="goalSuggestedTitle"
        class="goal-set-prompt-slot"
        @dismiss="onGoalPromptDismiss"
      />

      <!-- 流式处理 Loading 栏（消息和输入框之间） -->
      <StreamLoadingBar
        :is-loading="isGenerating && !blockingPrompt"
        :tool-count="toolCallCount"
        :completion-tokens="currentGeneratingTokens"
        :prompt-tokens="currentPromptTokens"
        :phase="streamPhase"
        :phase-info="phaseInfo"
        :running-tool-name="currentRunningToolName"
        :has-queued="hasQueued"
        :lifecycle-stage="lifecycleStage"
        :compact-status="compactStatus"
      />

      <!-- Multimodal routing hint: shown when pending attachments require a
           modality the primary model lacks. -->
      <MultimodalRoutingHint
        :attachments="pendingAttachments"
        :capabilities="agentCapabilities"
        :can-configure="isAdmin"
      />

      <!-- 上下文占用（估算）：点击展开分项面板 -->
      <div v-if="contextUsage" class="ctx-usage-row">
        <ContextUsagePanel :usage="contextUsage" />
      </div>

      <!-- 使用组件化的 ChatInput -->
      <ChatInput
        ref="chatInputRef"
        v-model="inputText"
        :loading="isGenerating && !hasPendingApproval"
        :disabled="blockingPrompt || !currentAgent"
        :skills-enabled="!!currentAgent && !currentAgent.skillsDisabled"
        :placeholder="$t('chat.messagePlaceholder')"
        :hint="currentRuntimeModel"
        :attachments="pendingAttachments"
        :uploading="uploadingAttachment"
        :max-length="10240"
        :pending-approval="activePendingApproval"
        :stream-phase="streamPhase"
        :queued-message="queuedMessage"
        :queue-size="queueSize"
        @submit="handleSendMessage"
        @stop="handleStopStream"
        @cancel-queued="handleCancelQueued"
        @file-select="handleFileSelect"
        @attachment-remove="removeAttachment"
        @approve="handleApprove"
        @approve-always="handleApproveAlways"
        @deny="handleDeny"
        :enable-talk-mode="!!selectedAgentId"
        :thinking-enabled="thinkingEnabled"
        :thinking-supported="currentModelSupportsThinking"
        @toggle-thinking="thinkingEnabled = !thinkingEnabled"
        @talk="showTalkMode = true"
      />

      <!-- Talk Mode 覆盖层 -->
      <TalkMode
        v-if="showTalkMode"
        :visible="showTalkMode"
        :agent-id="selectedAgentId"
        :conversation-id="currentConversationId"
        @close="showTalkMode = false"
      />
    </div>
      </div>
    </div>
  </div>
</template>

<script lang="ts">
import { STORAGE_KEYS } from '@/utils/storageKeys'
let cachedAgents: import('@/types').Agent[] = []
</script>

<script setup lang="ts">
import { ElMessage } from 'element-plus/es/components/message/index'
import { ElMessageBox } from 'element-plus/es/components/message-box/index'
import { ref, computed, onMounted, onBeforeUnmount, onActivated, onDeactivated, watch, nextTick, inject } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { mcToast } from '@/composables/useMcToast'
import { ChatDotRound, Delete, Setting, UploadFilled } from '@element-plus/icons-vue'
import { conversationApi, agentApi, modelApi, chatApi, cronJobApi, approvalApi } from '@/api/index'
import { copyToClipboard } from '@/utils/clipboard'
import { useFileDrop } from '@/composables/useFileDrop'
import { useIsMobile, useMediaQuery, BREAKPOINTS } from '@/composables/useBreakpoint'
import { useChat } from '@/composables/chat/useChat'
import { CHAT_SESSION_KEY, type ChatSessionRef } from '@/composables/chatSession'
import { reconstructErrorInfo } from '@/types/chatError'
import { mergeRecentPage, extractMessages } from '@/utils/messageReconcile'
import { locateMessageInHistory, type MessageLocationResult } from '@/utils/messageNavigation'
import {
  ALL_AGENTS,
  filterConversationsByAgent,
  scopeForAllAgents,
  scopeForPickedAgent,
} from '@/utils/agentScope'
import type { Conversation, Agent, ModelConfig, ProviderInfo, ActiveModelsInfo, ChatAttachment, MessageContentPart, Message, ToolCallMeta, StreamPhase } from '@/types'

// 导入组件化组件
import MessageList from '@/components/chat/MessageList.vue'
import RecoverableModelBanner from '@/components/chat/RecoverableModelBanner.vue'
import AgentAvatar from '@/components/agents/AgentAvatar.vue'
import { agentAvatarRoleText, resolveAgentAvatarSrc } from '@/utils/agentAvatars'
import ConversationSidebar from '@/components/chat/ConversationSidebar.vue'
import DropdownMenu, { type DropdownMenuItem } from '@/components/common/DropdownMenu.vue'
import AiWorkerLogo from '@/components/common/AiWorkerLogo.vue'
import ChatInput from '@/components/chat/ChatInput.vue'
import MultimodalRoutingHint from '@/components/chat/MultimodalRoutingHint.vue'
import StreamLoadingBar from '@/components/chat/StreamLoadingBar.vue'
import ContextUsagePanel from '@/components/chat/ContextUsagePanel.vue'
import TalkMode from '@/components/chat/TalkMode.vue'
import ModelSelector from '@/components/chat/ModelSelector.vue'
import { useEChartsRenderer } from '@/composables/useEChartsRenderer'
import { useKatexRenderer } from '@/composables/useKatexRenderer'
import { useMermaidRenderer, handleMermaidDownload } from '@/composables/useMermaidRenderer'
import { useGoalStore } from '@/stores/useGoalStore'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import { useUserProfileStore } from '@/stores/useUserProfileStore'
import GoalSetInlinePrompt from '@/components/goal/GoalSetInlinePrompt.vue'
import GoalSystemLine from '@/components/goal/GoalSystemLine.vue'

/** Whether the stored icon value points to the local default logo file.
 *  When true, render <AiWorkerLogo> instead of the employee avatar.
 */
function isLocalLogoIcon(icon?: string | null): boolean {
  if (!icon) return false
  return icon.includes('aiworker_logo_s.png')
}

// ============ Talk Mode ============
const showTalkMode = ref(false)

// ============ 移动端 & 响应式状态 ============
const convPanelOpen = ref(false)
const convPanelCollapsed = ref(localStorage.getItem(STORAGE_KEYS.convCollapsed) === 'true')
const userExplicitConvCollapse = ref(localStorage.getItem(STORAGE_KEYS.convCollapsed) === 'true')

const isMobile = useIsMobile()
const compactViewport = useMediaQuery(BREAKPOINTS.compact)

// Leaving the mobile breakpoint closes the conversation drawer.
watch(isMobile, (mobile) => {
  if (!mobile) convPanelOpen.value = false
})

// Auto-collapse the conversation panel on narrow desktop unless the user
// toggled it explicitly.
watch(compactViewport, (compact) => {
  if (!userExplicitConvCollapse.value) convPanelCollapsed.value = compact
}, { immediate: true })

function toggleConvPanel() {
  convPanelCollapsed.value = !convPanelCollapsed.value
  userExplicitConvCollapse.value = convPanelCollapsed.value
  localStorage.setItem(STORAGE_KEYS.convCollapsed, String(convPanelCollapsed.value))
}

// ============ 配置和常量 ============
const suggestions = computed(() => {
  const agent = currentAgent.value
  // If agent has custom suggestions (stored as newline-separated string in description etc.)
  const agentSuggestions = (agent as any)?.suggestions as string | undefined
  if (agentSuggestions) {
    const parsed = agentSuggestions.split('\n').filter(Boolean).slice(0, 4)
    if (parsed.length) return parsed
  }
  // Agent-type-aware defaults
  if (agent?.agentType === 'plan_execute') {
    return [
      t('chat.suggestionPlan1', '帮我制定一个完整的项目计划'),
      t('chat.suggestionPlan2', '分步骤帮我完成一个复杂任务'),
      t('chat.suggestionIntro'),
      t('chat.suggestionWeather'),
    ]
  }
  return [
    t('chat.suggestionIntro'),
    t('chat.suggestionPoem'),
    t('chat.suggestionCode'),
    t('chat.suggestionWeather'),
  ]
})

// ============ 状态 ============
const router = useRouter()
const route = useRoute()
const { t } = useI18n()
// Model configuration (provider keys, model catalog, /settings/models) is a
// global-admin surface. Ordinary accounts only pick from the agent's allowed
// models; they must not see the config entry points.
const isAdmin = computed(() => (localStorage.getItem(STORAGE_KEYS.role) || 'user') === 'admin')
const userProfile = useUserProfileStore()

const agents = ref<Agent[]>(cachedAgents.length > 0 ? [...cachedAgents] : [])
const conversations = ref<Conversation[]>([])
const selectedAgentId = ref<string | number>('')
const currentConversationId = ref<string>('')
const inputText = ref('')
// 员工视角：左侧会话列表只显示当前员工（selectedAgentId）的对话。从员工入口
// 进入时由 URL 的 locked=1 开启；在会话内切换员工同样保持该视角，让列表跟随
// 新员工。侧边栏的「查看全部」可退出，回到全工作区会话列表。
const lockedAgentMode = ref(false)
// 员工筛选框的「全部员工」模式：会话列表不按员工过滤。
const allAgentsFilter = ref(false)
// 路由水合的单调序号：async hydrate 里有 await（工作区切换、拉消息），
// 期间用户可能又切了员工/会话。只有最新一次水合允许写回选中态，
// 防止旧导航的迟到结果把新选择覆盖回去（表现为「切员工有时不生效」）。
let hydrateSeq = 0
// 用户刚在员工下拉里选定的员工。切换员工依赖 watcher 里的 router.replace
// 异步同步 URL；在此期间可能还有一条更早的「打开旧会话」导航落地，它带着
// 旧 agentId 反向水合，表现就是「切过去闪一下又跳回会话里的员工」。
// URL 跟上新选择之前，先忽略不匹配的 agentId 水合。
let pendingAgentPick: string | null = null
// ChatConsole 被 keep-alive 缓存后可能同时存在多个实例（切换工作区/进出对话页），
// 非当前可见实例里的 watcher 仍会响应 route.query 变化，并用它自己的旧状态
// 反向 router.replace，导致切换员工后 URL/选中态被旧实例拉回去（闪回）。
// 只有激活中的实例才允许同步/水合路由。
let viewActive = true
// 会话列表请求序号：工作区切换后旧请求可能迟到，只接受最新一次结果。
let conversationsSeq = 0

// 左侧会话列表跟随顶部员工下拉框：具体员工只展示其对话；全部员工展示全部。
const visibleConversations = computed(() =>
  filterConversationsByAgent(conversations.value, selectedAgentId.value, allAgentsFilter.value),
)
const modelSaving = ref(false)
// Monotonic counter for in-flight setModel PUTs. The finally handler
// only clears modelSaving when its captured seq is still the latest, so a
// stale-finishing earlier PUT can't unlock the selector while a newer one
// is still in flight, and (crucially) switching conversations mid-PUT
// can't permanently lock the selector by leaving modelSaving stuck true.
let modelSaveSeq = 0
// Issue #81 v2 R2: split the single showModelPrompt boolean into two flags so
// the chat surface can either hard-block (blockingPrompt) or warn but let the
// backend fallback chain take over (recoverablePrompt). Driven by
// recomputePromptFlags() — see the watcher below.
const blockingPrompt = ref(false)
const recoverablePrompt = ref(false)
const recoverableDismissed = ref(false)
const defaultModel = ref<ModelConfig | null>(null)
const providers = ref<ProviderInfo[]>([])
// Viewer-readable provider id → display name (GET /models/options). Needed to
// render the selector for accounts that cannot read the admin-only /models.
const providerOptions = ref<Array<{ id: string; name: string }>>([])
// True when /models 403s for a viewer-level user. Provider config (API keys,
// base URLs, liveness) is admin-only, so viewers chat without it; the prompt
// flags fall back to "trust the active model" in that branch.
const providersUnavailable = ref(false)
// Mirror of /models/enabled (viewer-accessible). Used to resolve the display
// name of the active model when providers is empty for viewer-level users —
// otherwise the model selector trigger would show its 配置模型 fallback even
// though there IS an active model.
const enabledModels = ref<ModelConfig[]>([])
// The model the CURRENT conversation uses. Per-conversation — switching it
// never leaks into other conversations (see selectModel / applyConversationModel).
const activeModels = ref<ActiveModelsInfo | null>(null)
// Global default model — seeds the selector for conversations with no pin yet.
const globalDefaultModel = ref<{ providerId: string; model: string } | null>(null)
// True once the user manually picks a model for the CURRENT conversation.
// Guards the agent-capability re-seed (see the selectedAgentId watcher) from
// clobbering that pick during the window where the async capability fetch
// resolves after a fresh conversation was already seeded. Reset whenever we
// move to a different conversation.
const userPickedModel = ref(false)
const pendingAttachments = ref<ChatAttachment[]>([])
const uploadingAttachment = ref(false)

// Per-agent capability snapshot for the multimodal routing hint above the
// input box. Refetched whenever the active agent changes; cached locally to
// avoid an extra request per attachment change.
const agentCapabilities = ref<import('@/types').AgentCapabilities | null>(null)

// 思考模式：只有两个状态 — 开或关
const thinkingEnabled = ref(localStorage.getItem(STORAGE_KEYS.thinkingEnabled) !== 'off')
const thinkingLevel = computed(() => thinkingEnabled.value ? 'high' : 'off')
watch(thinkingEnabled, (v) => localStorage.setItem(STORAGE_KEYS.thinkingEnabled, v ? 'on' : 'off'))

// Dropdowns & menus
const headerMenuOpen = ref(false)
const headerBtnRef = ref<HTMLElement | null>(null)

const headerMenuItems = computed<DropdownMenuItem[]>(() => {
  const items: DropdownMenuItem[] = []
  if (isAdmin.value) {
    items.push({ key: 'config', label: t('chat.configModel') })
    items.push({ key: 'sessions', label: t('chat.openSessions') })
    items.push({ divider: true })
  }
  items.push({ key: 'clear', label: t('chat.clearMessages'), danger: true })
  return items
})

function onHeaderMenuSelect(item: DropdownMenuItem) {
  if (item.key === 'config') goToModelSettings()
  else if (item.key === 'sessions') router.push('/sessions')
  else if (item.key === 'clear') clearMessages()
}

/** 应用一组员工视角状态（列表过滤方式 + 是否显示侧边栏退出条）。 */
function applyAgentScope(scope: { allAgentsFilter: boolean; lockedAgentMode: boolean }) {
  allAgentsFilter.value = scope.allAgentsFilter
  lockedAgentMode.value = scope.lockedAgentMode
}

async function onAgentPicked(value: string | number | null) {
  if (value != null && String(value) === ALL_AGENTS) {
    // 「全部员工」本身就是全量视角，退出员工视角，避免侧边栏残留「查看全部」出口。
    applyAgentScope(scopeForAllAgents())
    return
  }
  if (value == null) return
  // 选定了具体员工 → 列表切到该员工（历史会话跟随员工），并进入员工视角。
  // 即便选的就是当前员工也要应用：否则「全部员工」视角下选回同一个员工时，
  // 列表已按员工过滤却没有退出条，两个标志位会脱节。
  applyAgentScope(scopeForPickedAgent())
  if (String(value) === String(selectedAgentId.value)) return

  // 记录本次用户选择：在 URL 同步到新 agentId 之前，任何更早导航的
  // 水合都不能把选中员工改回旧值（否则会闪一下跳回会话里的员工）。
  pendingAgentPick = String(value)

  const target = agents.value.find(a => a.id != null && String(a.id) === String(value))
  const targetWs = target?.workspaceId ? String(target.workspaceId) : ''
  if (targetWs && targetWs !== String(workspaceStoreForGoal.currentWorkspaceId ?? '')) {
    // 员工下拉来自跨工作区聚合接口：目标员工属于其他工作区。switchWorkspace
    // 会按 workspaceKey 重挂载本视图（旧实例连状态一起销毁），所以先把
    // 「新员工 + 员工视角」写进 URL 供新实例水合，并丢掉属于旧工作区的
    // conversationId，避免新实例去加载一个跨工作区的会话。
    //
    // 同时立刻更新本地选中态：旧实例在重挂载前仍会短暂渲染，且 route.query
    // watcher 触发的 hydrate 可能先一步完成工作区切换 —— 两者都必须看到
    // 同一个目标员工，否则会出现「切了员工但界面又跳回旧员工」的偶发问题。
    currentConversationId.value = ''
    // 切到其他工作区的员工时也必须清空消息面板：否则工作区 key 未变化
    // （或重挂载被延迟）时，顶部员工已切换、中间还停留在上一个员工的对话内容。
    messages.value = []
    resetMessagePage()
    messageNavigationSeq++
    pendingMessageTarget = null
    messageNavigationNotice.value = ''
    selectedAgentId.value = value
    applyAgentScope(scopeForPickedAgent())
    await router.replace({ path: '/chat', query: { agentId: String(value), locked: '1' } })
    // hydrate 的 route watcher 可能已经切过工作区；这里再检查一次，避免重复切换
    // 触发第二次重挂载。
    if (String(workspaceStoreForGoal.currentWorkspaceId ?? '') !== targetWs) {
      await workspaceStoreForGoal.switchWorkspace(targetWs)
    }
    return
  }

  // 切换员工 = 切到该员工的会话视角：左侧历史会话必须跟着切过去，否则列表
  // 会读成「没反应」。因此这里保持员工过滤（lockedAgentMode=true），
  // 让 visibleConversations 立即以新员工为条件重算；需要看全部会话时
  // 走侧边栏的「查看全部」(exitAgentScope) 退出该视角。
  applyAgentScope(scopeForPickedAgent())
  selectedAgentId.value = value
  newConversation()
}

/** 退出「只看当前员工会话」的视角，回到全部会话列表。 */
function exitAgentScope() {
  // 侧边栏的「查看全部」必须真的让列表回到全量：visibleConversations 只在
  // allAgentsFilter 为真时放弃按员工过滤，所以这里必须同时打开「全部员工」
  // 视角，否则退出条点了列表仍按员工过滤（读起来就是「按钮没用」）。
  applyAgentScope(scopeForAllAgents())
}

function selectModel(value: string) {
  const [providerId, model] = value.split('::')
  if (!providerId || !model) return
  // Remember the explicit pick so a late-arriving agent-capability fetch
  // doesn't re-seed over it on a not-yet-persisted conversation.
  userPickedModel.value = true
  // Per-conversation model: switching here only affects THIS conversation.
  // We update the selector + the local list entry immediately so the UI is
  // responsive, then persist the pin to the server right away IF the
  // conversation already exists. Without the eager persist, IM channels
  // (Feishu / DingTalk / WeCom …) keep using whatever the conversation row
  // last had — they don't see the /chat/stream payload that the web path
  // pins on send — so the user "switches model in the chat box" but the
  // next IM inbound message still picks the old / default model.
  //
  // Snapshot the previous selection BEFORE the optimistic update so a
  // failed PUT can roll the UI back instead of stranding the user with a
  // model the backend isn't using.
  const prevLlm = activeModels.value?.activeLlm
  const prevActive: ActiveModelsInfo | null = prevLlm?.providerId && prevLlm?.model
    ? { activeLlm: { providerId: prevLlm.providerId, model: prevLlm.model } }
    : null
  const conv = conversations.value.find(c => c.conversationId === currentConversationId.value)
  const prevConvProvider = conv?.modelProvider
  const prevConvModel = conv?.modelName

  activeModels.value = { activeLlm: { providerId, model } }
  if (conv) {
    conv.modelProvider = providerId
    conv.modelName = model
  }
  // Only persist when the conversation is already in the server-side list.
  // A brand-new chat (newConversation() generated a local id that hasn't
  // been sent through /chat/stream yet) has no row to PUT against; that
  // case still relies on the first /chat/stream call writing the pin.
  if (conv && currentConversationId.value) {
    const cid = currentConversationId.value
    const mySeq = ++modelSaveSeq
    modelSaving.value = true
    conversationApi.setModel(cid, providerId, model)
      .catch((e: any) => {
        console.warn('[ChatConsole] Failed to persist model pin:', e)
        mcToast.warning(t('chat.modelSaveFailed'))
        // Roll back the visible selector + the cached conv pin so the UI
        // doesn't keep claiming a model the backend isn't using. Only do
        // it when the user is still on the same conversation AND hasn't
        // picked yet another model — otherwise we'd corrupt the more
        // recent state with this PUT's snapshot.
        const liveConv = conversations.value.find(c => c.conversationId === cid)
        if (liveConv && liveConv.modelProvider === providerId && liveConv.modelName === model) {
          liveConv.modelProvider = prevConvProvider
          liveConv.modelName = prevConvModel
        }
        if (currentConversationId.value !== cid) return
        const stillShowingFailedPick =
            activeModels.value?.activeLlm?.providerId === providerId
            && activeModels.value?.activeLlm?.model === model
        if (!stillShowingFailedPick) return
        activeModels.value = prevActive
      })
      .finally(() => {
        // Only the LATEST in-flight PUT clears the saving flag. An earlier
        // PUT finishing late must not flip saving to false while a newer
        // one is still pending (the selector would unlock during a live
        // request); and a conversation switch mid-PUT must not strand the
        // flag at true forever (which would lock the selector across
        // every conversation — the original bug this seq counter fixes).
        if (mySeq === modelSaveSeq) {
          modelSaving.value = false
        }
      })
  }
}

/**
 * The selected agent's model override, as a (provider, model) pair — or null
 * when the agent has no usable override.
 *
 * Two sources, in order:
 *   1. agentCapabilities — the backend-resolved pair from /agents/{id}/capabilities.
 *      Authoritative: it runs the same resolveModel the runtime uses (honouring
 *      disabled→default fallback and provider disambiguation). But it arrives
 *      via an async fetch that resolves AFTER the synchronous seeding on an
 *      agent switch / deep-link, and is lost entirely if that fetch fails.
 *   2. currentAgent.modelName resolved against the enabled-model list — a
 *      SYNCHRONOUS fallback so an agent switch, a capability-fetch failure, or a
 *      not-yet-hydrated deep-link still honour the per-agent override instead of
 *      silently dropping to the global default (which handleSendMessage would
 *      then pin, re-introducing the very clobber this whole change fixes).
 *
 * enabledModels is viewer-accessible (/models/enabled) and loaded at mount, so
 * the fallback works for viewers too.
 */
function agentSeedModel(): { providerId: string; model: string } | null {
  const cap = agentCapabilities.value
  if (cap?.providerId && cap?.modelName) {
    return { providerId: cap.providerId, model: cap.modelName }
  }
  const name = currentAgent.value?.modelName
  if (name) {
    const hit = enabledModels.value.find(m => m.modelName === name)
    if (hit?.provider) {
      return { providerId: hit.provider, model: hit.modelName }
    }
  }
  return null
}

/**
 * Point the model selector at the model this conversation should run, honouring
 * the same precedence the backend uses when it resolves the runtime model
 * (see AgentGraphBuilder.resolveRuntimeBaseModel):
 *
 *   conversation pin  >  selected agent's model override  >  global default
 *
 * The middle tier is the fix for the "I set the agent's model but chat used
 * another one" bug: without it a fresh conversation seeded the global default,
 * and handleSendMessage then PINNED that default onto the conversation row —
 * which outranks the agent override and silently clobbered it.
 */
function applyConversationModel(conv?: Conversation | null) {
  if (conv?.modelProvider && conv?.modelName && isModelAllowed(conv.modelProvider, conv.modelName)) {
    activeModels.value = { activeLlm: { providerId: conv.modelProvider, model: conv.modelName } }
    return
  }
  const agentModel = agentSeedModel()
  if (agentModel && isModelAllowed(agentModel.providerId, agentModel.model)) {
    activeModels.value = { activeLlm: { providerId: agentModel.providerId, model: agentModel.model } }
    return
  }
  // Admin policy wins over a stale/out-of-chain pin: fall back to the first
  // allowed model instead of showing a model the selector no longer offers.
  const firstAllowed = preferredModelOptions.value[0]
  if (firstAllowed) {
    activeModels.value = {
      activeLlm: { providerId: firstAllowed.providerId, model: firstAllowed.modelName },
    }
    return
  }
  if (globalDefaultModel.value) {
    activeModels.value = { activeLlm: { ...globalDefaultModel.value } }
  }
}

/** True when the agent imposes no model policy, or the pair is in its chain. */
function isModelAllowed(providerId?: string | null, modelName?: string | null): boolean {
  const allowed = preferredModelOptions.value
  if (allowed.length === 0) return true
  if (!providerId || !modelName) return false
  return allowed.some(m => m.providerId === providerId && m.modelName === modelName)
}

const preferredModelOptions = computed(() => agentCapabilities.value?.preferredModels || [])

/**
 * After a poll refreshes the conversation list, the currently-open
 * conversation may have drifted server-side: an admin may have rebound the
 * channel to a different agent, or pinned a different model via another
 * tab / API call. Pull the new server-side state into the local selector +
 * agent header so the chat surface doesn't keep claiming the old binding.
 *
 * Skipped while a turn is generating — yanking the model / agent mid-stream
 * would orphan the active SSE subscription.
 */
function reconcileCurrentConversation() {
  if (!currentConversationId.value) return
  if (isGenerating.value) return
  // Don't fight an in-flight setModel write — the poll cycle may run BEFORE
  // the PUT lands, in which case the server still reports the old pin and
  // we'd flicker the UI back. Wait for the next tick.
  if (modelSaving.value) return
  const fresh = conversations.value.find(c => c.conversationId === currentConversationId.value)
  if (!fresh) return
  if (fresh.agentId != null && String(fresh.agentId) !== String(selectedAgentId.value)) {
    selectedAgentId.value = fresh.agentId
  }
  const pickedProvider = activeModels.value?.activeLlm?.providerId
  const pickedModel = activeModels.value?.activeLlm?.model
  const serverHasPin = !!(fresh.modelProvider && fresh.modelName)
  if (serverHasPin) {
    if (fresh.modelProvider !== pickedProvider || fresh.modelName !== pickedModel) {
      activeModels.value = { activeLlm: { providerId: fresh.modelProvider!, model: fresh.modelName! } }
    }
  } else if (pickedProvider || pickedModel) {
    // Server-side pin was cleared (admin reset, model deleted, …) but the
    // local selector still shows the old pick. Drop back to whatever the
    // global default resolves to — applyConversationModel does the right
    // thing when conv has no pin.
    applyConversationModel(fresh)
  }
}

// 拖拽上传 — useFileDrop owns the hover/counter state; the directory-aware
// payload handling (electron paths vs web FileSystem entries) stays here.
const { isDragging, onDragEnter, onDragLeave, onDrop } = useFileDrop(processDroppedItems)

async function processDroppedItems(e: DragEvent) {
  const dtFiles = Array.from(e.dataTransfer?.files || [])
  const items = Array.from(e.dataTransfer?.items || [])

  const electronDirs: File[] = []
  const webDirEntries: FileSystemDirectoryEntry[] = []
  const regularFiles: File[] = []

  for (let i = 0; i < items.length; i++) {
    const entry = items[i].webkitGetAsEntry?.()
    const file = dtFiles[i]
    if (entry?.isDirectory) {
      if ((file as any)?.path) {
        // Electron: has absolute path
        electronDirs.push(file)
      } else {
        // Web: need to recursively collect files
        webDirEntries.push(entry as FileSystemDirectoryEntry)
      }
    } else if (file) {
      regularFiles.push(file)
    }
  }

  // Electron directories → record path reference
  if (electronDirs.length) {
    handleDirectoryAttach(electronDirs)
  }
  // Web directories → recursively collect files and upload
  if (webDirEntries.length) {
    const collected = await collectFilesFromEntries(webDirEntries)
    if (collected.length) {
      handleFileSelect(collected)
    }
  }
  // Regular files → normal upload
  if (regularFiles.length) {
    handleFileSelect(regularFiles)
  }
}

function handleDirectoryAttach(dirFiles: File[]) {
  if (!currentConversationId.value) {
    newConversation()
  }
  for (const dir of dirFiles) {
    const dirPath = (dir as any).path as string
    pendingAttachments.value.push({
      name: dirPath.split('/').pop() || dir.name,
      size: 0,
      url: '',
      storedName: '',
      path: dirPath,
      contentType: 'inode/directory',
    })
  }
}

async function collectFilesFromEntries(dirEntries: FileSystemDirectoryEntry[]): Promise<File[]> {
  const files: File[] = []

  async function readDir(dir: FileSystemDirectoryEntry) {
    const reader = dir.createReader()
    let batch: FileSystemEntry[]
    do {
      batch = await new Promise<FileSystemEntry[]>((resolve, reject) => {
        reader.readEntries(resolve, reject)
      })
      for (const entry of batch) {
        if (entry.isFile) {
          const file = await new Promise<File>((resolve, reject) => {
            (entry as FileSystemFileEntry).file(resolve, reject)
          })
          files.push(file)
        } else if (entry.isDirectory) {
          await readDir(entry as FileSystemDirectoryEntry)
        }
      }
    } while (batch.length > 0)  // readEntries returns empty when done
  }

  for (const dir of dirEntries) {
    await readDir(dir)
  }
  return files
}

const messageListRef = ref<InstanceType<typeof MessageList> | null>(null)
const chatInputRef = ref<InstanceType<typeof ChatInput> | null>(null)

// Post-render augmentations (ECharts, KaTeX, Mermaid) all watch the same
// MessageList container — placeholders emitted by useMarkdownRenderer get
// upgraded in place after Vue paints the rendered Markdown HTML.
const echartsContainerRef = computed(() => messageListRef.value?.$el as HTMLElement | null)
const { startObserving: startECharts, dispose: disposeECharts } = useEChartsRenderer(echartsContainerRef)
const { startObserving: startKatex, dispose: disposeKatex } = useKatexRenderer(echartsContainerRef)
const { startObserving: startMermaid, dispose: disposeMermaid } = useMermaidRenderer(echartsContainerRef)

// Last-attempt draft, restored into the input box when the SSE error event
// arrives async (sendChatMessage resolves on connect, the error fires later,
// so the catch in handleSendMessage cannot recover input by itself).
const pendingSendDraft = ref<{ input: string; attachments: any[] } | null>(null)

// 使用 useChat composable
const {
  messages,
  isGenerating,
  streamPhase,
  phaseInfo,
  queuedMessage,
  hasQueued,
  queueSize,
  heartbeat,
  compactStatus,
  contextUsage,
  lifecycleStage,
  sendMessage: sendChatMessage,
  stopGeneration: stopChatGeneration,
  cancelQueued,
  reconnectStream: reconnectChatStream,
  resetForNewConversation: resetChatForNewConversation,
} = useChat({
  baseUrl: '',
  thinkingLevel,
  onStreamEnd: async (meta) => {
    // Restore the input/attachments if the turn ended in an error and the
    // user hasn't typed something else in the meantime.
    if (meta.reason === 'error' && pendingSendDraft.value) {
      const draft = pendingSendDraft.value
      if (!inputText.value) inputText.value = draft.input
      if (pendingAttachments.value.length === 0) pendingAttachments.value = draft.attachments
    }
    if (meta.reason !== 'error') {
      pendingSendDraft.value = null
    }
    // 流结束后刷新会话列表（更新 lastActiveTime / 标题等）
    await loadConversations()
    if (meta.conversationId && meta.conversationId === currentConversationId.value) {
      // Skip DB refresh for awaiting_approval / interrupted / error:
      //  - awaiting_approval / interrupted: avoids overwriting local-only state
      //    or breaking message ordering.
      //  - error: the failed turn (e.g. SSE setup failure like "无权操作该会话")
      //    was never persisted, so refreshing would wipe the user's just-sent
      //    bubble and the failed assistant placeholder, leaving no trace of
      //    the attempt in the chat window.
      if (meta.reason !== 'awaiting_approval'
          && meta.reason !== 'interrupted'
          && meta.reason !== 'error') {
        await refreshCurrentConversationMessages(meta.conversationId)
      }
    }
  },
})

// ============ 消息分页 ============
// 首屏/轮询只取最新一页，更早历史按游标上拉加载。
const MESSAGE_PAGE_SIZE = 50
const messagesHasMore = ref(false)
const olderMessagesCursor = ref<string | null>(null)
const loadingOlderMessages = ref(false)
const messageNavigationNotice = ref('')
let messageNavigationSeq = 0
let pendingMessageTarget: { messageId: string; conversationId: string } | null = null

function resetMessagePage() {
  messagesHasMore.value = false
  olderMessagesCursor.value = null
  loadingOlderMessages.value = false
}

function applyMessagePage(payload: { hasMore: boolean; nextCursor: string | null }) {
  messagesHasMore.value = payload.hasMore
  olderMessagesCursor.value = payload.nextCursor
}

// Wrap the composable reset so every conversation switch / new chat / unmount
// also releases the "locally stopped" poll guard. Function declaration is
// hoisted, so existing call sites need no changes.
function resetForNewConversation() {
  clearUserStoppedMarker()
  resetMessagePage()
  resetChatForNewConversation()
}

// ============ 连接状态 ============
const connectionStatusClass = computed(() => {
  if (isGenerating.value) return 'status-streaming'
  if (streamPhase.value === 'failed') return 'status-error'
  return 'status-idle'
})
const connectionStatusLabel = computed(() => {
  if (isGenerating.value) return t('chat.status.streaming', 'Generating...')
  if (streamPhase.value === 'failed') return t('chat.status.error', 'Disconnected')
  return t('chat.status.idle', 'Ready')
})

// ============ 计算属性 ============
const currentAgent = computed(() => agents.value.find(a => String(a.id) === String(selectedAgentId.value)))

/** 消息气泡里的助手头像：与员工卡片同一套解析规则。 */
const currentAgentAvatarSrc = computed(() => {
  const agent = currentAgent.value
  if (!agent) return ''
  return resolveAgentAvatarSrc(agent.icon, agent.id, agentAvatarRoleText(agent))
})

// ============ 向 MainLayout 提供聊天会话状态 ============
// MainLayout 是父级，方向为 子→父，故由其发牌 holder ref，这里注入并写入。
// 消息流推进时任务轨自动更新；卸载（/chat 被真正销毁）时归还为 null。
const chatSessionRef = inject<ChatSessionRef>(CHAT_SESSION_KEY, ref(null))
chatSessionRef.value = {
  messages,
  isGenerating,
  agentType: computed(() => currentAgent.value?.agentType),
  conversationId: computed(() => currentConversationId.value),
}
onBeforeUnmount(() => {
  chatSessionRef.value = null
})

/** Human label for the agent's runtime mode — surfaces in the badge tooltip
 *  only, never in the visible header. */
const currentAgentRuntimeMode = computed(() => {
  const a = currentAgent.value
  if (!a) return ''
  return a.agentType === 'react' ? t('agents.types.react') : t('agents.types.planExecute')
})

// Per-conversation last-viewed timestamp store (localStorage-backed, MVP).
// Keyed by conversationId. Updated when the user opens a conversation; the
// sidebar reads it (ConversationSidebar.hasUnread) to render the accent dot.
// Will move to a server-side table once we want cross-device read state.
const VIEWED_KEY_PREFIX = 'mc-conv-viewed:'
function markConversationViewed(conversationId: string | undefined, lastActiveTime?: string) {
  if (!conversationId) return
  const ts = lastActiveTime ? new Date(lastActiveTime).getTime() : Date.now()
  try {
    localStorage.setItem(VIEWED_KEY_PREFIX + conversationId, String(ts))
  } catch {
    // localStorage full / disabled — degrade silently; dot just stays on.
  }
}

const currentRuntimeModel = computed(() => {
  // Bind to the per-conversation active model — the same source the model
  // selector reads — so the indicator updates the instant the user switches.
  // Reading the global defaultModel here left the indicator frozen on the
  // default while the selector moved.
  const providerId = activeModels.value?.activeLlm?.providerId
  const modelName = activeModels.value?.activeLlm?.model
  if (providerId && modelName) {
    const provider = providers.value.find((p) => p.id === providerId)
    const all = provider ? [...(provider.models || []), ...(provider.extraModels || [])] : []
    const hit = all.find((m) => m.id === modelName || m.name === modelName)
    if (hit) return `${hit.name || hit.id} (${hit.id})`
    // Viewer-level users get an empty providers list — resolve via /models/enabled.
    const em = enabledModels.value.find(
      (m) => m.provider === providerId && (m.modelName === modelName || m.name === modelName)
    )
    if (em) return em.name ? `${em.name} (${em.modelName})` : em.modelName
    return modelName
  }
  // No active model resolved yet — fall back to the global default, then the agent.
  if (defaultModel.value?.name && defaultModel.value?.modelName) {
    return `${defaultModel.value.name} (${defaultModel.value.modelName})`
  }
  return currentAgent.value?.modelName || 'default'
})

/**
 * RFC-049 PR-1-UI: whether the active runtime model supports <em>any</em> form
 * of deep thinking (OpenAI reasoning_effort / Kimi native / DeepSeek-Reasoner
 * native / Anthropic extended thinking). Drives the enable/disable state of
 * the thinking-depth toggle in ChatInput.
 *
 * Reads the broad capability (`supportsThinking`) from ProviderModelInfo,
 * populated server-side in ModelInfoDTO. The narrow `supportsReasoningEffort`
 * only covers OpenAI gpt-5/o1/o3/o4 and would wrongly gray out Kimi K2.x,
 * DeepSeek-Reasoner, and Claude — all of which legitimately support thinking.
 */
const currentModelSupportsThinking = computed<boolean>(() => {
  const providerId = activeModels.value?.activeLlm?.providerId
  const modelName = activeModels.value?.activeLlm?.model
  if (!providerId || !modelName) return false
  const provider = providers.value.find((p) => p.id === providerId)
  if (!provider) return false
  const all = [...(provider.models || []), ...(provider.extraModels || [])]
  const hit = all.find((m) => m.id === modelName || m.name === modelName)
  return Boolean(hit?.supportsThinking)
})

const userInitial = computed(() => userProfile.initial)
const userAvatarSrc = computed(() => userProfile.avatar)

const activeModelValue = computed(() => {
  const providerId = activeModels.value?.activeLlm?.providerId
  const model = activeModels.value?.activeLlm?.model
  return providerId && model ? `${providerId}::${model}` : ''
})

const activeModelLabel = computed(() => {
  if (!activeModelValue.value) return ''
  const match = eligibleModels.value.find(m => m.value === activeModelValue.value)
  if (match?.label) return match.label
  // Viewer-level users have an empty providers list (admin-only endpoint), so
  // eligibleModels is empty even when there IS an active model. Fall back to
  // the viewer-readable /models/enabled list to resolve a display name —
  // otherwise the trigger button would read "配置模型" forever.
  const providerId = activeModels.value?.activeLlm?.providerId
  const modelName = activeModels.value?.activeLlm?.model
  if (!providerId || !modelName) return ''
  const hit = enabledModels.value.find(m =>
    m.provider === providerId && (m.modelName === modelName || m.name === modelName))
  if (hit) return hit.name ? `${hit.name} (${hit.modelName})` : hit.modelName
  return `${providerId} / ${modelName}`
})

const activeProvider = computed(() => {
  const providerId = activeModels.value?.activeLlm?.providerId
  return providerId ? providers.value.find((provider) => provider.id === providerId) || null : null
})

// Issue #81: liveness-aware popup state machine. modelPromptKind picks one of
// six branches; modelPromptText derives title + desc; primaryActionLabel +
// handlePrimaryAction map to the suggestedAction the backend computed.
type ModelPromptKind = 'no-active' | 'unconfigured' | 'removed' | 'cooldown' | 'unprobed' | 'no-models'

const modelPromptKind = computed<ModelPromptKind>(() => {
  if (!activeModels.value?.activeLlm?.providerId) return 'no-active'
  const p = activeProvider.value
  if (!p) return 'no-active'
  switch (p.liveness) {
    case 'UNCONFIGURED': return 'unconfigured'
    case 'REMOVED':      return 'removed'
    case 'COOLDOWN':     return 'cooldown'
    case 'UNPROBED':     return 'unprobed'
    case 'LIVE':         return 'no-models'
    default:             return 'no-active'
  }
})

const hintText = computed(() => {
  const p = activeProvider.value
  if (!p?.suggestedActionHintKey) return ''
  return t(p.suggestedActionHintKey, (p.suggestedActionHintArgs || {}) as Record<string, unknown>)
})

const modelPromptText = computed<{ title: string; desc: string }>(() => {
  const p = activeProvider.value
  switch (modelPromptKind.value) {
    case 'no-active':
      return { title: t('chat.prompt.noActive.title'), desc: t('chat.prompt.noActive.desc') }
    case 'unconfigured':
      return {
        title: t('chat.prompt.unconfigured.title', { name: p?.name || '' }),
        desc:  t('chat.prompt.unconfigured.desc', { fields: p?.missingFields || '', hint: hintText.value }),
      }
    case 'removed':
      return {
        title: t('chat.prompt.removed.title', { name: p?.name || '' }),
        desc:  p?.unavailableReason || t('chat.prompt.removed.descFallback'),
      }
    case 'cooldown':
      return {
        title: t('chat.prompt.cooldown.title', { name: p?.name || '' }),
        desc:  t('chat.prompt.cooldown.desc', {
          seconds: Math.max(1, Math.ceil((p?.cooldownRemainingMs || 0) / 1000)),
        }),
      }
    case 'unprobed':
      return { title: t('chat.prompt.unprobed.title'), desc: t('chat.prompt.unprobed.desc') }
    case 'no-models':
    default:
      return {
        title: t('chat.prompt.noModels.title', { name: p?.name || '' }),
        desc:  t('chat.prompt.noModels.desc'),
      }
  }
})

const primaryActionLabel = computed(() => {
  const action = activeProvider.value?.suggestedAction || 'configure_required_fields'
  switch (action) {
    case 'fill_base_url':              return t('chat.promptAction.fillBaseUrl')
    case 'fill_api_key':               return t('chat.promptAction.fillApiKey')
    case 'start_oauth':                return t('chat.promptAction.startOAuth')
    case 'test_connection':            return t('chat.promptAction.testConnection')
    case 'pull_model':                 return t('chat.promptAction.pullModel')
    case 'wait_cooldown':              return t('chat.promptAction.waitCooldown')
    case 'reprobe':                    return t('chat.promptAction.reprobe')
    case 'configure_required_fields':
    default:                           return t('chat.goToModelSettings')
  }
})

function handlePrimaryAction() {
  goToModelSettings(activeProvider.value?.id)
}

/** First eligible model that is NOT the active one — what the secondary button switches to. */
const bestSwitchTarget = computed<{ value: string; label: string } | null>(() => {
  for (const m of eligibleModels.value) {
    if (m.value !== activeModelValue.value) return m
  }
  return null
})

/** First LIVE provider name — used by RecoverableModelBanner. */
const bestFallbackName = computed<string>(() => {
  const target = bestSwitchTarget.value
  if (!target) return ''
  const [providerId] = target.value.split('::')
  return selectorProviders.value.find(p => p.id === providerId)?.name || ''
})

function switchToBestTarget() {
  const t = bestSwitchTarget.value
  if (t) selectModel(t.value)
}

function onModelSelectorFix(provider?: { id?: string | null } | null) {
  const providerId = provider?.id
  if (!providerId) return
  goToModelSettings(providerId)
}

function providerLabel(providerId?: string | null): string {
  if (!providerId) return ''
  return providerOptions.value.find(p => p && p.id === providerId)?.name
    || providers.value.find(p => p && p.id === providerId)?.name
    || providerId
}

function syntheticProvider(providerId: string, models: Array<{ id: string; name: string }>): ProviderInfo {
  return {
    id: providerId,
    name: providerLabel(providerId),
    models,
    extraModels: [],
    isCustom: false,
    isLocal: false,
    supportModelDiscovery: false,
    supportConnectionCheck: false,
    freezeUrl: false,
    requireApiKey: false,
    configured: true,
    available: true,
    liveness: 'LIVE',
  } as ProviderInfo
}

/**
 * Providers handed to ModelSelector.
 *
 * 1. Agent has a preferred-model policy → only those models. This also fixes
 *    viewer-level accounts, which cannot read /models (admin-only) and used to
 *    see an empty "no models available" dropdown.
 * 2. Legacy admin view with no policy → the real provider list.
 * 3. Viewer fallback → synthesize groups from /models/enabled.
 */
const selectorProviders = computed<ProviderInfo[]>(() => {
  const allowed = preferredModelOptions.value
  if (allowed.length > 0) {
    const grouped = new Map<string, ProviderInfo>()
    for (const entry of allowed) {
      if (!entry || !entry.providerId) continue
      let provider = grouped.get(entry.providerId)
      if (!provider) {
        const real = providers.value.find(p => p && p.id === entry.providerId)
        provider = real
          ? { ...real, models: [], extraModels: [] }
          : syntheticProvider(entry.providerId, [])
        grouped.set(entry.providerId, provider)
      }
      if (!provider.models?.some(m => m && m.id === entry.modelName)) {
        provider.models = [
          ...(provider.models || []),
          { id: entry.modelName, name: entry.name || entry.modelName },
        ]
      }
    }
    return [...grouped.values()]
  }

  const realProviders = providers.value.filter(p => p && p.id)
  if (realProviders.length > 0) return realProviders

  const grouped = new Map<string, ProviderInfo>()
  for (const model of enabledModels.value) {
    if (!model || !model.provider) continue
    let provider = grouped.get(model.provider)
    if (!provider) {
      provider = syntheticProvider(model.provider, [])
      grouped.set(model.provider, provider)
    }
    if (!provider.models.some(m => m && m.id === model.modelName)) {
      provider.models.push({ id: model.modelName, name: model.name || model.modelName })
    }
  }
  return [...grouped.values()]
})

const eligibleModels = computed(() => {
  return selectorProviders.value.flatMap((provider) => {
    if (!provider || !provider.id) return []
    const allModels = [...(provider.models || []), ...(provider.extraModels || [])]
      .filter(m => m && m.id)
    return allModels.map((model) => ({
      value: `${provider.id}::${model.id}`,
      label: `${provider.name} / ${model.name || model.id}`,
    }))
  })
})

// ============ 生命周期 ============
// Global shortcuts (Ctrl+K agents, Ctrl+N new chat) live in MainLayout so they
// work from any page; this view reacts to the dispatched event when mounted.
function handleChatShortcut(e: Event) {
  const action = (e as CustomEvent).detail as 'newChat' | undefined
  if (action === 'newChat') {
    newConversation()
    nextTick(() => chatInputRef.value?.focus?.())
  }
}

// Cross-page hand-off from MainLayout's global shortcuts: read once on mount
// (before loadAgents triggers syncRouteState, which would wipe the action key)
// and apply after agents are loaded so the dropdown actually has something to show.
let pendingRouteAction: 'newChat' | '' = ''

function captureRouteAction() {
  const action = route.query.action
  if (action === 'newChat') {
    pendingRouteAction = action
  }
}

function applyPendingRouteAction() {
  const action = pendingRouteAction
  pendingRouteAction = ''
  if (action === 'newChat') {
    newConversation()
    nextTick(() => chatInputRef.value?.focus?.())
  }
}

// 轮询定时器：让 ChatConsole 能实时感知外部渠道（WeChat/DingTalk/…）推进来的新消息，
// 无需 F5 即可看到侧栏列表更新和选中会话的消息/流状态。
let activityPollTimer: number | null = null
// Reentrancy guard: setInterval fires every ACTIVITY_POLL_MS regardless of
// whether the previous async pollActivity has finished. If one cycle runs long
// (slow reconnectStream / sluggish backend), unguarded ticks stack up and run
// concurrently, multiplying in-flight requests. This flag keeps one cycle at a
// time — late ticks become no-ops until the running cycle returns.
let activityPolling = false
const ACTIVITY_POLL_MS = 4000
// 增量探测：会话消息数 / 最后活跃时间没变时，跳过 /messages 拉取，
// 把 4s 全量轮询收敛成「运行中只问 /status，完成后拉一次增量」。
let polledConvId = ''
let polledActivityKey = ''
let polledWasRunning = false

/**
 * Conversation whose run was explicitly stopped from this client. The backend
 * sets state.done / stream_status=idle asynchronously, so /status can still
 * report `running` for a few seconds afterwards. The 4s poll would then
 * reconnect to the finished run and replay its buffered phase/thinking events,
 * making the loading bar flip from "已停止" back to "思考中". Only the automatic
 * reconnect in pollActivity consults this marker; explicit navigation paths
 * (onActivated / route hydrate / selectConversation) still trust /status so
 * external-channel runs remain attachable.
 */
let userStoppedConvId: string | null = null
/** Number of user bubbles at stop time; a larger count means a new run started
 *  (e.g. from Feishu) and the poll guard must be released. ID/timestamp
 *  comparisons are unreliable here because DB reconcile replaces temp IDs and
 *  client/server clocks can skew. */
let userStoppedUserCount = 0

function clearUserStoppedMarker(convId?: string | null) {
  if (!userStoppedConvId) return
  if (!convId || convId === userStoppedConvId) {
    userStoppedConvId = null
    userStoppedUserCount = 0
  }
}

// Cron progress placeholder: when a cron job is mid-run on the currently
// visible conversation (tasks_<wsId> / cron_<id>) the assistant bubble only
// appears after T2 commits, which can be 1–5 minutes for tool-heavy ReAct
// loops. activeCronRuns is filled by the same pollActivity tick so the user
// sees a "executing…" placeholder instead of staring at a blank screen.
interface ActiveCronRun {
  runId: number | string
  jobId: number | string
  jobName?: string
  triggerType?: string
  conversationId?: string
  startedAt?: string
}
const activeCronRuns = ref<ActiveCronRun[]>([])
function isCronConversation(cid: string | null | undefined): boolean {
  return !!cid && (cid.startsWith('tasks_') || cid.startsWith('cron_'))
}
// True when a conversation id was minted client-side for a brand-new chat
// the user hasn't sent anything in yet, so the backend has never persisted
// (and therefore can't "own") it. Every per-conversation endpoint called with
// such an id is rejected with 403 "无权访问该会话" — the status/messages poller
// and the goal loader both skip the request entirely for these ids instead of
// spamming the console with ownership errors.
//
// Conservative by construction: an id counts as ephemeral only when it is
// absent from BOTH the loaded conversation list AND the local message buffer,
// so a freshly-persisted conversation is never mistaken for one. At worst a
// single stray 403 slips through during the persist race, which the leaf
// callers swallow.
function isEphemeralConversation(cid: string | null | undefined): boolean {
  if (!cid) return true
  // Server-managed virtual conversations (cron / scheduled tasks) always exist.
  if (cid.startsWith('tasks_') || cid.startsWith('cron_')) return false
  if (conversations.value.some((c) => c.conversationId === cid)) return false
  return !messages.value.some((m: any) => m.conversationId === cid)
}
async function refreshActiveCronRuns(cid: string) {
  if (!isCronConversation(cid)) {
    activeCronRuns.value = []
    return
  }
  try {
    const res: any = await cronJobApi.activeRuns(cid)
    if (currentConversationId.value !== cid) return
    const next: ActiveCronRun[] = res?.data ?? []
    const wasRunning = activeCronRuns.value.length > 0
    activeCronRuns.value = next
    // Transition from "had runs" to "no runs" → assistant bubble was just
    // persisted by T2; fetch messages so it shows up without waiting for the
    // next pollActivity tick to align.
    if (wasRunning && next.length === 0) {
      await refreshCurrentConversationMessages(cid)
    }
  } catch {
    // Network blip — keep the previous state, next tick will retry.
  }
}
// Reactive ticker so the elapsed label updates without depending on a poll.
const elapsedNow = ref(Date.now())
let elapsedTickTimer: number | null = null
function elapsedLabel(startedAt?: string): string {
  if (!startedAt) return ''
  const ms = elapsedNow.value - new Date(startedAt).getTime()
  if (ms < 0 || !Number.isFinite(ms)) return ''
  const sec = Math.floor(ms / 1000)
  if (sec < 60) return `${sec}s`
  const min = Math.floor(sec / 60)
  const rem = sec % 60
  return `${min}m${rem > 0 ? rem + 's' : ''}`
}

/**
 * 判断当前消息列表的末尾是不是一条"本地仅有的失败气泡"。
 * 典型场景：SSE setup 阶段就抛错（如"无权操作该会话"），
 * 这次 turn 的 user / assistant 消息从未持久化进 DB。
 * 数据库快照不知道它们存在，pollActivity 的对齐会把它们冲掉。
 *
 * 识别条件：末尾 assistant 状态为 failed、带 errorInfo、且 id 不是 DB 数值 id（client uuid）。
 */
function hasLocalOnlyFailedTail(): boolean {
  const last = messages.value[messages.value.length - 1] as any
  if (!last || last.role !== 'assistant') return false
  if (last.status !== 'failed') return false
  if (!last.errorInfo) return false
  return !/^\d+$/.test(String(last.id))
}

async function pollActivity() {
  // 页面不可见时不轮询，避免切到别的标签还在空耗
  if (typeof document !== 'undefined' && document.hidden) return
  // Skip when the previous cycle is still running so slow polls can't stack.
  if (activityPolling) return
  activityPolling = true
  try {
    try {
      await loadConversations()
      reconcileCurrentConversation()
    } catch {
      // 静默失败，下一轮再试
    }
    // 自己没在生成时才刷新当前选中会话的消息 + 探测是否该接入流。
    // 跳过尚未落库的临时会话(新建空会话、还没发消息):后端查不到会话行,
    // getStatus / listMessages 一律 403,4s 轮询会把 console 刷爆(见 issue #408)。
    if (currentConversationId.value
        && !isGenerating.value
        && streamPhase.value !== 'awaiting_approval'
        && !isEphemeralConversation(currentConversationId.value)) {
      const cid = currentConversationId.value
      try {
        const statusRes: any = await conversationApi.getStatus(cid)
        if (currentConversationId.value !== cid) return
        const running = statusRes?.data?.streamStatus === 'running'
        if (!running) clearUserStoppedMarker(cid)

        // 会话列表已在上面刷新过，用 messageCount + lastActiveTime 判断是否有新消息。
        const conv = conversations.value.find(c => c.conversationId === cid) as any
        const activityKey = `${conv?.messageCount ?? ''}:${conv?.lastActiveTime ?? ''}`
        if (polledConvId !== cid) {
          polledConvId = cid
          polledActivityKey = activityKey
          polledWasRunning = running
        }
        const changed = activityKey !== polledActivityKey
        const justFinished = polledWasRunning && !running
        const shouldSync = changed || justFinished || polledActivityKey === ''
        polledActivityKey = activityKey
        polledWasRunning = running

        if (running) {
          // 外部渠道正在跑：
          // 1. 有新消息时才从 DB 拉取（把刚插入的 user 问题带进来）；
          // 2. 再接入流，让后续 content_delta 实时累积到 assistant 气泡。
          if (shouldSync) {
            await refreshCurrentConversationMessages(cid)
            if (currentConversationId.value !== cid || isGenerating.value) return
          }

          // Backend finalizes a Stop asynchronously, so /status may still say
          // `running` right after we stopped locally. Re-attaching here replays
          // the finished run's buffered thinking/phase events and makes the
          // loading bar flip back to "思考中". Keep DB messages in sync, but
          // wait for `idle` unless a new user bubble proves a new run started.
          if (cid === userStoppedConvId) {
            const userCount = messages.value.filter(m => m.role === 'user').length
            if (userCount > userStoppedUserCount) clearUserStoppedMarker(cid)
          }
          if (cid !== userStoppedConvId) {
            // Match selectConversation's behavior: a stale scroll-escape from an
            // earlier upward scroll must not suppress follow-scroll on reconnect.
            messageListRef.value?.resetScrollLock()
            await reconnectStream(cid)
          }
        } else if (shouldSync && !hasLocalOnlyFailedTail()) {
          // 不在跑且有变化（或刚从 running 结束）：从 DB 拉增量。
          // 若末尾是本地失败气泡（SSE setup 失败一类，后端从未持久化过），
          // 就跳过对齐 —— 不然这次的 user/失败 assistant 会被 DB 快照覆盖掉，
          // 用户除了上面的 toast 看不到任何痕迹。
          await refreshCurrentConversationMessages(cid)
        }
      } catch {
        // 忽略探测失败
      }
      // Cron progress placeholder — independent of streamStatus because cron
      // runs use the non-streaming chat() path, so streamStatus stays idle.
      await refreshActiveCronRuns(cid)
    }
  } finally {
    activityPolling = false
  }
}

onMounted(async () => {
  void userProfile.load()
  captureRouteAction()
  window.addEventListener('mc:chat-shortcut', handleChatShortcut)
  document.addEventListener('click', handleCodeCopy)
  startECharts()
  startKatex()
  startMermaid()
  await Promise.all([loadAgents(), loadModelState(), loadConversations()])
  await hydrateStateFromRoute()
  applyPendingRouteAction()
  activityPollTimer = window.setInterval(pollActivity, ACTIVITY_POLL_MS)
  elapsedTickTimer = window.setInterval(() => {
    if (activeCronRuns.value.length > 0) elapsedNow.value = Date.now()
  }, 1000)
})

onBeforeUnmount(() => {
  viewActive = false
  window.removeEventListener('mc:chat-shortcut', handleChatShortcut)
  document.removeEventListener('click', handleCodeCopy)
  disposeECharts()
  disposeKatex()
  disposeMermaid()
  if (activityPollTimer !== null) {
    clearInterval(activityPollTimer)
    activityPollTimer = null
  }
  if (elapsedTickTimer !== null) {
    clearInterval(elapsedTickTimer)
    elapsedTickTimer = null
  }
  // Switching tabs / route changes / mouse-detach unmount this component, but the
  // backend agent should keep running so the user can reconnect later. Use
  // resetForNewConversation (front-end SSE disconnect only) instead of
  // stopChatGeneration which would POST /stop and abort the in-flight turn.
  resetForNewConversation()
  // 释放所有附件的 ObjectURL，防止内存泄漏
  revokeAllPreviewUrls()
})

onDeactivated(() => {
  // 先标记失活：下面的 resetForNewConversation 会触发状态 watcher，
  // 失活实例不能再改写全局路由。
  viewActive = false
  // 关键：把「刚选的员工」标记清掉。跨工作区切换员工时，本实例会先写入
  // pendingAgentPick，再切工作区；若失活发生在 URL watcher 消费它之前，
  // 这个标记会跟着实例一起被 keep-alive 缓存下来。以后本工作区被重新激活时，
  // hydrate 会因 routeAgentId !== pendingAgentPick 直接 return，导致选中员工
  // 永远停在旧值（顶部员工名不刷新、左侧列表按旧员工过滤成空列表），
  // 而地址栏却是新员工 —— 即「闪回 / 不跟随」。失活即作废该标记。
  pendingAgentPick = null
  if (activityPollTimer !== null) {
    clearInterval(activityPollTimer)
    activityPollTimer = null
  }
  if (elapsedTickTimer !== null) {
    clearInterval(elapsedTickTimer)
    elapsedTickTimer = null
  }
  document.removeEventListener('click', handleCodeCopy)
  disposeECharts()
  disposeKatex()
  disposeMermaid()
  revokeAllPreviewUrls()
  resetForNewConversation()
})

onActivated(async () => {
  viewActive = true
  // 缓存实例恢复时，路由才是唯一可信来源：清掉可能残留的「刚选员工」标记，
  // 否则它会挡住下面按 URL 的补水合（见 onDeactivated 中的说明）。
  pendingAgentPick = null
  document.addEventListener('click', handleCodeCopy)
  startECharts()
  startKatex()
  startMermaid()
  // Issue #538: ChatConsole is kept alive by the router (meta.keepAlive), so
  // navigating away and back only fires onActivated, not onMounted — an
  // agent created/edited/deleted elsewhere (e.g. the Employees page) never
  // reached this component's own `agents` list otherwise, and stayed
  // invisible in the picker until a full page reload forced a fresh mount.
  // 失活期间可能切了工作区/员工：激活时同时刷新员工和会话列表，
  // 否则左侧列表要等下一次 4s 轮询才会跟上，表现为「切了员工会话没跟着变」。
  await Promise.all([loadAgents(), loadConversations()])
  // 失活期间路由可能已经变了（例如从员工页点了另一个员工的「对话」），
  // 那时 watcher 因 viewActive=false 被跳过，激活后补一次水合。
  if (viewActive) {
    const routeAgentId = route.query.agentId ? String(route.query.agentId) : ''
    const routeConvId = String(route.query.conversationId || '')
    const stateAgentId = String(selectedAgentId.value ?? '')
    if ((routeAgentId && routeAgentId !== stateAgentId)
        || (routeConvId && routeConvId !== currentConversationId.value)) {
      await hydrateStateFromRoute()
    }
    // 员工入口语义是「该员工的新对话」（URL 只有 agentId、没有 conversationId）。
    // 切回曾被缓存的工作区时，keep-alive 会把上一次的实例连同旧会话一起还原；
    // 若旧会话属于别的员工，就会出现「员工/URL 已切换、中间还是旧对话内容」。
    // 此时必须清掉缓存会话，为 URL 指定的员工开一个新对话。
    const cachedConv = conversations.value.find(c => c.conversationId === currentConversationId.value)
    const cachedAgentId = cachedConv?.agentId != null ? String(cachedConv.agentId) : ''
    const staleAgent = cachedAgentId
      ? cachedAgentId !== routeAgentId
      : (stateAgentId !== '' && stateAgentId !== routeAgentId)
    if (routeAgentId && !routeConvId && currentConversationId.value && staleAgent) {
      newConversation()
    }
  }
  activityPollTimer = window.setInterval(pollActivity, ACTIVITY_POLL_MS)
  elapsedTickTimer = window.setInterval(() => {
    if (activeCronRuns.value.length > 0) elapsedNow.value = Date.now()
  }, 1000)
  // 登出已改为 window.location.href（刷新页面），所以切回时不会有跨用户残留
  if (currentConversationId.value && !isEphemeralConversation(currentConversationId.value)) {
    try {
      const statusRes: any = await conversationApi.getStatus(currentConversationId.value)
      if (currentConversationId.value && statusRes.data?.streamStatus === 'running') {
        await reconnectStream(currentConversationId.value)
      }
    } catch {
      // 忽略
    }
  }
})

watch(() => route.query, () => {
  if (pendingMessageTarget && !route.query.messageId
      && currentConversationId.value === pendingMessageTarget.conversationId) return
  // If a fresh action arrives (e.g. user re-fires Ctrl+K via the URL while
  // the view is already alive), pick it up immediately.
  captureRouteAction()
  if (pendingRouteAction) applyPendingRouteAction()
  void hydrateStateFromRoute()
})

watch([selectedAgentId, currentConversationId, lockedAgentMode], () => {
  syncRouteState()
})

// Load the active goal whenever the user switches conversation. The
// avatar ring listens on goalStore.activeGoalByConv[cid]; without this
// fetch the ring would only appear after an SSE event mutated the store.
const goalStore = useGoalStore()
const workspaceStoreForGoal = useWorkspaceStore()
const currentWorkspaceId = computed(() => workspaceStoreForGoal.currentWorkspaceId ?? '1')
watch(currentConversationId, async (cid) => {
  // Skip un-persisted conversations: a brand-new empty chat has no goal yet
  // and the lookup would only 403 (Not the owner). The ring is hydrated by the
  // goal_created SSE event once the first turn lands.
  if (cid && !isEphemeralConversation(cid)) {
    await goalStore.loadActiveForConversation(cid)
  }
}, { immediate: true })

// Re-fetch the active goal when a turn finishes. A goal can be created or
// mutated mid-conversation — e.g. auto-derived server-side from a Plan-Execute
// plan, or completed by the agent — without the conversation id changing and
// without a goal_* SSE event reaching this client (skipped creation, missed
// event, reconnect). The per-conversation watch above only fires on switch, so
// this transition-to-idle refresh is what keeps the goal ring honest after
// every turn against the persisted truth.
watch(isGenerating, async (generating, wasGenerating) => {
  if (wasGenerating && !generating
      && currentConversationId.value
      && !isEphemeralConversation(currentConversationId.value)) {
    await goalStore.loadActiveForConversation(currentConversationId.value)
  }
})

// Derive props for the inline prompt + system-line slots that sit
// between MessageList and ChatInput. The prompt shows only when:
//   1) there's a current conversation, agent, and at least one assistant
//      reply (otherwise the prompt is premature);
//   2) there's no active goal (the ring already covers active state);
//   3) the user hasn't dismissed the prompt on this conv;
//   4) we're not mid-stream (don't pop suggestions while the agent
//      is still typing).
const goalTerminalForCurrent = computed(() =>
  currentConversationId.value
    ? goalStore.recentTerminal(currentConversationId.value)
    : null,
)
const goalSystemLineTitle = computed(() => {
  const g = goalTerminalForCurrent.value
  if (!g) return ''
  // The leading icon is owned by GoalSystemLine (✦ / ⚠) so we don't
  // prepend one here — doing so produced "✦ 🎉 …" double-glyph titles.
  return g.status === 'completed'
    ? `${t('goal.completedTitle')} · ${g.title}`
    : `${t('goal.exhaustedTitle')} · ${g.title}`
})
const goalSystemLineDetail = computed(() => {
  const g = goalTerminalForCurrent.value
  if (!g) return ''
  if (g.status === 'completed') {
    return g.score != null
      ? t('goal.completedWithScore', { score: g.score.toFixed(2) })
      : t('goal.completedDetail')
  }
  // exhausted
  if (g.reason === 'turn_budget') return t('goal.exhaustedTurnsShort')
  if (g.reason === 'llm_call_budget') return t('goal.exhaustedLlmShort')
  return t('goal.exhaustedGeneric')
})

// True when the current conversation's message stream already contains a
// setGoal tool call — authoritative even before the goal_created SSE event
// updates the goal store.
const goalSetInStream = computed(() => {
  return messages.value.some((m) => {
    if (m.role !== 'assistant') return false
    const tcs: any = (m as any).metadata?.toolCalls
    return Array.isArray(tcs) && tcs.some((tc: any) => tc?.name === 'setGoal')
  })
})

const showGoalSetPrompt = computed(() => {
  if (!currentConversationId.value || !selectedAgentId.value) return false
  if (isGenerating.value) return false
  // Active goal? The ring covers that — no need for a prompt.
  if (goalStore.activeGoal(currentConversationId.value)) return false
  // A goal was already set this conversation via the setGoal tool — even if
  // the goal_created/goal_evaluated SSE event hasn't updated the store yet
  // (the turn can end a render frame before that event lands). Reading the
  // stream directly closes that flash window: never offer to set a goal when
  // the agent already set one here.
  if (goalSetInStream.value) return false
  // Recent terminal still showing? Let the user dismiss that first.
  if (goalTerminalForCurrent.value) return false
  if (goalStore.isPromptDismissed(currentConversationId.value)) return false
  // Need at least one user → assistant exchange so the prompt has
  // context to derive a suggested title from.
  const hasAssistantReply = messages.value.some(m => m.role === 'assistant')
  if (!hasAssistantReply) return false
  // Heuristic: don't claim "this looks multi-turn" without evidence. Fire
  // the prompt only when at least one signal of a real ongoing task is
  // present. Without these the prompt fires after one-shot Q&A like
  // "三句话告诉我 X" and the copy lies to the user.
  const userTurns = messages.value.filter(m => m.role === 'user').length
  if (userTurns >= 2) return true // multiple user messages = ongoing thread
  // Single-turn case: only suggest if the agent did non-trivial work.
  return messages.value.some(m => {
    if (m.role !== 'assistant') return false
    const md: any = (m as any).metadata
    if (!md) return false
    // Tool calls — strongest signal of real work.
    if (Array.isArray(md.toolCalls) && md.toolCalls.length > 0) return true
    // Plan steps — Plan-Execute agent ran a multi-step plan.
    if (md.plan && Array.isArray(md.plan.steps) && md.plan.steps.length > 1) return true
    // Multiple ReAct iterations / segments — agent looped.
    if (Array.isArray(md.segments) && md.segments.length > 3) return true
    return false
  })
})

// Build a sensible default title from the conversation's first user
// message. The user can always edit later via the goal page.
const goalSuggestedTitle = computed(() => {
  const firstUser = messages.value.find(m => m.role === 'user')
  const raw = (firstUser?.content || '').trim()
  if (!raw) return t('goal.defaultTitle')
  // 80 char clip mirrors GoalController.create validation.
  return raw.length > 80 ? raw.slice(0, 77) + '...' : raw
})

function onGoalPromptDismiss() {
  if (currentConversationId.value) {
    goalStore.dismissPrompt(currentConversationId.value)
  }
}

function onGoalSystemLineDismiss() {
  if (currentConversationId.value) {
    goalStore.clearRecentTerminal(currentConversationId.value)
  }
}

// Refetch agent capabilities (modalities + sidecar config) on agent change so
// the multimodal routing hint above the input box can react synchronously when
// the user attaches an image / video.
watch(selectedAgentId, async (id) => {
  if (!id) { agentCapabilities.value = null; return }
  // 员工来自跨工作区聚合列表；工作区尚未切换到位时先不发请求，
  // 否则后端会以「资源不属于当前工作区」返回 403。
  const selectedAgent = agents.value.find(a => String(a.id) === String(id))
  if (selectedAgent?.workspaceId != null
      && String(selectedAgent.workspaceId) !== String(workspaceStoreForGoal.currentWorkspaceId ?? '')) {
    agentCapabilities.value = null
    return
  }
  try {
    const res: any = await agentApi.getCapabilities(id)
    agentCapabilities.value = res.data || null
    // The capability fetch is async and typically resolves AFTER the
    // synchronous newConversation()/applyConversationModel() that ran on this
    // same agent switch (which fell back to the global default because caps
    // weren't loaded yet). Re-seed now that we know the agent's resolved model
    // — but only for a conversation with no server-side pin and where the user
    // hasn't manually picked a model, so we never clobber an explicit choice.
    const conv = conversations.value.find(c => c.conversationId === currentConversationId.value)
    const hasServerPin = !!(conv?.modelProvider && conv?.modelName)
    const pinAllowed = !hasServerPin
      || isModelAllowed(conv?.modelProvider, conv?.modelName)
    // Re-seed when there is no pin, or when the pin is outside the agent's
    // preference chain (policy wins over a stale per-conversation choice).
    if (!hasServerPin || !pinAllowed) {
      if (!userPickedModel.value || !pinAllowed) {
        applyConversationModel(conv)
      }
    }
  } catch {
    agentCapabilities.value = null
  }
}, { immediate: true })

// ============ 方法 ============
async function loadAgents() {
  try {
    // 使用跨工作区聚合接口：让对话侧员工下拉能看到所有可见工作区的员工
    // （而不只是当前工作区）。聊天端点会拒绝禁用员工，因此这里仍过滤掉
    // 禁用项，避免展示后点击出现困惑的失败路径。
    const res: any = await agentApi.allWorkspaces()
    const list: Agent[] = res.data || []
    agents.value = list.filter(a => a.enabled !== false)
    if (agents.value.length > 0) cachedAgents = [...agents.value]
    // 只有在 URL 没有指定 agentId 且当前无选中时，才默认选一个员工。
    // /agents/all 是跨工作区聚合，列表顺序按工作区排；必须优先选当前工作区的
    // 员工，否则默认选到别的 workspace 的员工，capabilities / 聊天都会 403。
    if (agents.value.length > 0 && !selectedAgentId.value && !route.query.agentId) {
      const currentWsId = String(workspaceStoreForGoal.currentWorkspaceId ?? '')
      const localAgent = agents.value.find(
        a => a.workspaceId != null && String(a.workspaceId) === currentWsId,
      )
      selectedAgentId.value = (localAgent || agents.value[0]).id
    }
  } catch (e) {
    mcToast.error(t('chat.loadAgentsFailed'))
  }
}

async function loadModelState() {
  // /default + /active + /enabled are viewer-accessible and required to chat.
  // /models (provider list) is admin-only because it returns API keys + base
  // URLs; viewers degrade to "trust the active model, skip the liveness
  // banner" and resolve the label via /enabled instead.
  try {
    const [defaultRes, activeRes, enabledRes]: any = await Promise.all([
      modelApi.getDefault(),
      modelApi.getActive(),
      modelApi.listEnabled(),
    ])
    defaultModel.value = defaultRes.data || null
    const ga = activeRes.data?.activeLlm
    globalDefaultModel.value = ga?.providerId && ga?.model
      ? { providerId: ga.providerId, model: ga.model }
      : null
    // Seed the selector when no conversation has set it yet (fresh chat, or
    // before a conversation is selected). A conversation that already has a
    // model keeps it — selectConversation/applyConversationModel own that.
    if (!activeModels.value && globalDefaultModel.value) {
      activeModels.value = { activeLlm: { ...globalDefaultModel.value } }
    }
    enabledModels.value = enabledRes.data || []
  } catch (e) {
    mcToast.error(t('chat.loadModelFailed'))
    blockingPrompt.value = true
    recoverablePrompt.value = false
    return
  }
  if (isAdmin.value) {
    try {
      const providersRes: any = await modelApi.listProviders()
      providers.value = providersRes.data || []
      providersUnavailable.value = false
    } catch (e: any) {
      if (e?.response?.status === 403) {
        providers.value = []
        providersUnavailable.value = true
      } else {
        // Non-403 failure is still a real problem worth surfacing.
        mcToast.error(t('chat.loadModelFailed'))
      }
    }
  } else {
    // Provider config/credentials are admin-only. Ordinary accounts build the
    // selector from /models/enabled + the agent's preferred-model policy.
    providers.value = []
    providersUnavailable.value = true
  }
  // Id → display name, viewer-accessible. Used when building synthetic provider
  // groups from /models/enabled for non-admin accounts.
  try {
    const optRes: any = await modelApi.listProviderOptions()
    providerOptions.value = optRes.data || []
  } catch {
    providerOptions.value = []
  }
  recomputePromptFlags()
}

/**
 * Issue #81 v2 R2: derive blocking / recoverable prompt flags from the current
 * providers + active model snapshot. Called from loadModelState after every
 * /providers refresh, and from a watcher when the user switches model. The
 * runtime fallback chain in NodeStreamingChatHelper picks the first LIVE
 * provider regardless of which one is "active", so as long as ANY provider is
 * LIVE we should NOT block — we just hint with a banner.
 */
function recomputePromptFlags() {
  const active = activeModels.value?.activeLlm
  if (!active?.providerId || !active?.model) {
    blockingPrompt.value = true
    recoverablePrompt.value = false
    recoverableDismissed.value = false
    return
  }
  // Viewer-level users cannot read the provider list (admin-only because it
  // returns API keys), so we can't compute liveness. Trust the active model
  // and let the agent runtime surface any per-call failure instead of
  // blocking the entire chat surface.
  if (providersUnavailable.value) {
    blockingPrompt.value = false
    recoverablePrompt.value = false
    recoverableDismissed.value = false
    return
  }
  const ap = providers.value.find(p => p.id === active.providerId) || null
  const apHasModels = ap
    ? ((ap.models?.length || 0) + (ap.extraModels?.length || 0)) > 0
    : false
  const activeUsable = ap?.liveness === 'LIVE' && apHasModels
  if (activeUsable) {
    blockingPrompt.value = false
    recoverablePrompt.value = false
    recoverableDismissed.value = false
    return
  }
  const anyUsable = providers.value.some(p =>
    p.liveness === 'LIVE'
    && ((p.models?.length || 0) + (p.extraModels?.length || 0)) > 0)
  blockingPrompt.value = !anyUsable
  recoverablePrompt.value = anyUsable && !recoverableDismissed.value
}

// Issue #81 v2 R2: keep blocking/recoverable in sync with the providers list
// and the active model selection without forcing every mutation site to call
// recomputePromptFlags() manually.
watch([providers, activeModels], recomputePromptFlags, { deep: true })

async function loadConversations() {
  const seq = ++conversationsSeq
  try {
    const res: any = await conversationApi.list()
    // 切工作区/切员工时可能有多个请求并发（激活、4s 轮询、手动刷新），
    // 只接受最后一次请求的结果，避免旧工作区的迟到响应覆盖新列表。
    if (seq !== conversationsSeq) return
    conversations.value = res.data || []
  } catch (e) {
    mcToast.error(t('chat.loadConversationsFailed'))
  }
}

async function refreshCurrentConversationMessages(conversationId: string) {
  if (!conversationId) return
  if (isGenerating.value) return
  if (streamPhase.value === 'awaiting_approval') return
  try {
    // 只拉最新一页；已上拉加载的更早历史由 mergeRecentPage 保留
    const res: any = await conversationApi.listMessages(conversationId, { limit: MESSAGE_PAGE_SIZE })
    // Stale guard：await 返回后确认仍是当前会话
    if (currentConversationId.value !== conversationId) return
    // 二次 isGenerating 检查：如果 await 期间用户已发新消息，不覆盖本地状态
    if (isGenerating.value) return
    const fetched = extractMessages(res).messages.map((msg: Message) => normalizeMessage(msg))
    // 严格过滤：只保留 conversationId 完全匹配的本地消息，orphan（空 conversationId）直接丢弃
    const currentMessages = messages.value.filter(
      (m: any) => m.conversationId === conversationId
    )
    messages.value = mergeRecentPage(currentMessages, fetched)
  } catch (e) {
    console.warn('[ChatConsole] Failed to refresh current conversation messages:', e)
  }
}

async function loadOlderMessages() {
  await loadOlderMessagePage(currentConversationId.value)
}

async function loadOlderMessagePage(
  cid: string,
  preserveAnchor = true,
): Promise<'loaded' | 'exhausted' | 'failed' | 'busy'> {
  const cursor = olderMessagesCursor.value
  if (!cid || !messagesHasMore.value) return 'exhausted'
  if (!cursor || loadingOlderMessages.value) return 'busy'
  loadingOlderMessages.value = true
  const anchor = preserveAnchor ? messageListRef.value?.captureScrollAnchor?.() ?? null : null
  try {
    const res: any = await conversationApi.listMessages(cid, {
      beforeId: cursor,
      limit: MESSAGE_PAGE_SIZE,
    })
    if (currentConversationId.value !== cid) return 'failed'
    const page = extractMessages(res)
    const older = page.messages.map((msg: Message) => normalizeMessage(msg))
    if (older.length) {
      const existingIds = new Set(messages.value.map(m => String(m.id)))
      const unique = older.filter(m => !existingIds.has(String(m.id)))
      messages.value = [...unique, ...messages.value]
    }
    applyMessagePage(page)
    return 'loaded'
  } catch (e) {
    console.warn('[ChatConsole] Failed to load older messages:', e)
    return 'failed'
  } finally {
    if (currentConversationId.value === cid) {
      loadingOlderMessages.value = false
      if (anchor) await messageListRef.value?.restoreScrollAnchor?.(anchor)
    }
  }
}

async function hydrateStateFromRoute() {
  // 失活（keep-alive 缓存）实例不参与路由水合，避免旧状态回写。
  if (!viewActive) return
  const seq = ++hydrateSeq
  // 用户刚选了员工时，URL 里可能还残留上一个 agentId（syncRouteState 的
  // router.replace 尚未落地）。此时若把旧 agentId 写回选中态，就会覆盖用户
  // 的选择，表现为切员工后「闪一下又跳回会话里的员工」。等 URL 跟上再水合。
  const routeAgentId = route.query.agentId ? String(route.query.agentId) : ''
  if (pendingAgentPick) {
    if (routeAgentId !== pendingAgentPick) return
    pendingAgentPick = null
  }
  let agentId = routeAgentId
  let conversationId = String(route.query.conversationId || '')
  const routeMessageId = route.query.messageId ? String(route.query.messageId) : ''
  if (routeMessageId && conversationId) {
    pendingMessageTarget = { messageId: routeMessageId, conversationId }
  }
  const messageTarget = pendingMessageTarget

  // The URL can outlive its workspace: switching workspaces remounts this view
  // (via the router-view key) but keeps the query string, so agentId /
  // conversationId may still point at entities of the previous workspace. An
  // agentId missing from the workspace-scoped agent list is such a leftover —
  // drop it so the default-select below picks a real employee instead of the
  // picker rendering the unresolvable raw id.
  if (agentId && agents.value.length > 0 && !agents.value.some(a => String(a.id) === agentId)) {
    agentId = ''
    // Only follow the paired conversationId when it resolves locally (e.g. a
    // Sessions-page jump within this workspace); otherwise it is equally stale
    // and would attach the fallback agent to a foreign conversation.
    if (!conversations.value.some(conv => conv.conversationId === conversationId)) {
      conversationId = ''
    }
  }

  // 深链 / 旧 URL 可能指向其他工作区的员工：先切工作区再水合，避免
  // capabilities、会话列表、聊天请求带着错误的 X-Workspace-Id 触发 403。
  const routeAgent = agentId ? agents.value.find(a => String(a.id) === agentId) : undefined
  if (routeAgent?.workspaceId != null) {
    const currentWsId = String(workspaceStoreForGoal.currentWorkspaceId ?? '')
    if (String(routeAgent.workspaceId) !== currentWsId) {
      const query: Record<string, string> = { agentId }
      if (route.query.locked === '1') query.locked = '1'
      if (messageTarget) query.messageId = messageTarget.messageId
      if (messageTarget) query.conversationId = messageTarget.conversationId
      await router.replace({ path: '/chat', query })
      await workspaceStoreForGoal.switchWorkspace(String(routeAgent.workspaceId))
      return
    }
  }

  // 上面没有 await，seq 仍是最新；写回前再确认一次，防止并发水合交错。
  if (seq !== hydrateSeq) return
  if (agentId && agentId !== String(selectedAgentId.value)) {
    selectedAgentId.value = agentId
  }

  // 员工视角（URL 带 locked=1）必须在下面任何 await 之前落定。
  // syncRouteState 由 selectedAgentId / currentConversationId / lockedAgentMode
  // 的 watcher 触发：若等到水合末尾才设置 lockedAgentMode，中途的 await
  // （拉消息、拉状态）会让 watcher 用「还没进员工视角」的旧值重写 URL，
  // locked=1 被抹掉、退出条随之消失，但列表仍按员工过滤 —— 标志位脱节。
  //
  // 反过来，URL 不带 locked 时不能动 allAgentsFilter：用户主动选过「全部员工」
  // 后它是 true，而 syncRouteState 不会写 locked；若强行改回 false，
  // 列表会被重新按员工过滤，表现为「点了全部员工又跳回某个员工」。
  if (route.query.locked === '1' && !!agentId) {
    applyAgentScope(scopeForPickedAgent())
  } else {
    lockedAgentMode.value = false
  }

  if (conversationId && conversationId !== currentConversationId.value) {
    const matchedConversation = conversations.value.find(conv => conv.conversationId === conversationId)
    if (matchedConversation) {
      // URL 里的员工与这条会话所属员工不一致（切换员工过程中的中间态）：
      // 以 URL 指定的员工为准开新会话，绝不能把它改回会话里的员工，
      // 否则表现就是「切完员工闪一下又跳回会话中的员工」。
      if (agentId && matchedConversation.agentId != null
          && String(matchedConversation.agentId) !== agentId) {
        newConversation()
      } else {
        await selectConversation(matchedConversation, true)
        if (seq !== hydrateSeq) return
      }
    } else {
      // 会话不在已加载列表中（可能来自 Sessions 页面跳转），尝试加载最新一页消息
      currentConversationId.value = conversationId
      messages.value = []
      resetMessagePage()
      try {
        const res: any = await conversationApi.listMessages(conversationId, { limit: MESSAGE_PAGE_SIZE })
        if (currentConversationId.value !== conversationId) return
        const page = extractMessages(res)
        messages.value = page.messages.map((msg: Message) => normalizeMessage(msg, true))
        applyMessagePage(page)
      } catch {
        // 消息加载失败，保持空
      }
      try {
        if (currentConversationId.value !== conversationId) return
        const statusRes: any = await conversationApi.getStatus(conversationId)
        if (currentConversationId.value === conversationId && statusRes.data?.streamStatus === 'running') {
          await reconnectStream(conversationId)
        }
      } catch {
        // 忽略
      }
    }
  }

  // 期间若有更新的导航/水合，放弃本次的收尾写回（含 locked 判定）。
  if (seq !== hydrateSeq) return

  // 如果仍然没选中 agent，默认选第一个
  if (!selectedAgentId.value && agents.value.length > 0) {
    selectedAgentId.value = agents.value[0].id
  }

  // 员工视角已在 await 之前按 URL 落定（见上），此处不再重复设置：
  // 末尾再设一次会让中途 await 期间的 URL 重写把 locked=1 抹掉。

  if (messageTarget && currentConversationId.value === messageTarget.conversationId) {
    await locateRequestedMessage(messageTarget.messageId, seq)
    if (seq === hydrateSeq) pendingMessageTarget = null
  }
}

async function locateRequestedMessage(messageId: string, hydrateId: number) {
  const navigationId = ++messageNavigationSeq
  const conversationId = currentConversationId.value
  messageNavigationNotice.value = ''
  const result = await locateMessageInHistory({
    targetId: messageId,
    contains: targetId => messages.value.some(message => message.id != null && String(message.id) === targetId),
    loadOlder: () => loadOlderMessagePage(conversationId, false),
    scrollToMessage: targetId => messageListRef.value?.scrollToMessage(targetId) ?? false,
  })
  if (navigationId !== messageNavigationSeq || hydrateId !== hydrateSeq || currentConversationId.value !== conversationId) return

  const noticeKeys: Record<MessageLocationResult, string> = {
    found: '',
    'not-found': 'chat.messageNavigation.notFound',
    'limit-reached': 'chat.messageNavigation.limitReached',
    'load-failed': 'chat.messageNavigation.loadFailed',
  }
  messageNavigationNotice.value = noticeKeys[result] ? t(noticeKeys[result]) : ''
}

function syncRouteState() {
  // 缓存中的失活实例不能改写全局路由（否则会把当前实例的选择拉回去）。
  if (!viewActive) return
  const query: Record<string, string> = {}
  if (selectedAgentId.value) query.agentId = String(selectedAgentId.value)
  if (currentConversationId.value) query.conversationId = currentConversationId.value
  if (lockedAgentMode.value) query.locked = '1'
  router.replace({ path: '/chat', query })
}

async function selectConversation(conv: Conversation, preserveMessageNavigation = false) {
  // 用户主动打开某条会话时，以该会话的实际员工为准，作废上一步「选员工」
  // 的待落地状态，避免它把随后带旧 agentId 的导航一直挡掉。
  pendingAgentPick = null
  if (isMobile.value) convPanelOpen.value = false
  if (!preserveMessageNavigation) {
    messageNavigationSeq++
    pendingMessageTarget = null
    messageNavigationNotice.value = ''
  }
  // 切换到不同会话：只清理本地 UI/SSE（resetForNewConversation 会 stream.disconnect + 清变量），
  // 但不 POST /chat/{A}/stop —— 让 A 的后台 agent run 跑到完成。
  // 用户之后回到 A：pollActivity / selectConversation 的 /status 探测会自动 reconnect 接回实时流；
  // 若 A 已完成，refreshCurrentConversationMessages 会从 DB 拉完整结果。
  // 点同一个会话则完全不 reset，避免打断正在观察的流。
  const switchingAway = currentConversationId.value !== conv.conversationId
  if (switchingAway) {
    resetForNewConversation()
    messageListRef.value?.resetScrollLock()
  }
  currentConversationId.value = conv.conversationId
  selectedAgentId.value = conv.agentId || selectedAgentId.value
  // Opening another conversation: its pin (or the agent/global fallback) is
  // authoritative, so clear the previous conversation's manual-pick guard.
  userPickedModel.value = false
  // Restore this conversation's pinned model into the selector.
  applyConversationModel(conv)
  // Reset cron placeholder state up front; the immediate fetch below repopulates
  // it for cron conversations so the user doesn't wait up to 4s for the next tick.
  activeCronRuns.value = []
  if (isCronConversation(conv.conversationId)) {
    void refreshActiveCronRuns(conv.conversationId)
  }
  // Mark as read when opened — clears the unread dot on tasks_<wsId> after
  // the user actually visits the cron output. localStorage-only for MVP;
  // server-side last-viewed table is a future enhancement.
  markConversationViewed(conv.conversationId, conv.lastActiveTime)
  const requestedConvId = conv.conversationId
  try {
    const res: any = await conversationApi.listMessages(requestedConvId, { limit: MESSAGE_PAGE_SIZE })
    // Stale guard：await 返回后确认仍是当前会话，否则丢弃
    if (currentConversationId.value !== requestedConvId) return
    const page = extractMessages(res)
    // 点同一个会话时，若已有 SSE 在跑就不要覆盖本地消息状态
    if (switchingAway || !isGenerating.value) {
      const convRunning = conv.streamStatus === 'running'
      messages.value = page.messages.map((msg: Message) => normalizeMessage(msg, convRunning))
      applyMessagePage(page)
    }

    // Hydrate pending approvals：恢复刷新后丢失的审批卡片（RFC-067 §4.9）
    //
    // Two-way reconciliation between the server's pending list and each
    // message's metadata.pendingApproval:
    //   1. Forward — server pending → align onto the message that already
    //      carries the same pendingId (so multi-pending convs don't have
    //      every banner overwrite the same row); fallback to last assistant
    //      only when no message has that id yet.
    //   2. Reverse — local message metadata still says pending_approval but
    //      the server no longer lists that pendingId → flip to 'expired'
    //      locally. This closes the GC/timeout loop without requiring an
    //      extra server-side broadcast: the next refresh sees a clean state.
    try {
      const approvalRes: any = await chatApi.getPendingApprovals(requestedConvId)
      if (currentConversationId.value !== requestedConvId) return
      const pendingApprovals: any[] = approvalRes.data || []

      // Index existing messages by their embedded pendingId (assistant only).
      const indexById = new Map<string, Message>()
      for (const m of messages.value) {
        if (m.role !== 'assistant') continue
        const pid = (m as any).metadata?.pendingApproval?.pendingId
        if (typeof pid === 'string' && pid) indexById.set(pid, m)
      }

      // Forward direction: align server-known pending onto its owning message.
      for (const pa of pendingApprovals) {
        const enriched = {
          pendingId: pa.pendingId,
          toolName: pa.toolName,
          arguments: pa.toolArguments,
          reason: pa.reason,
          status: 'pending_approval' as const,
          findings: pa.findingsJson ? JSON.parse(pa.findingsJson) : undefined,
          maxSeverity: pa.maxSeverity || undefined,
          summary: pa.summary || undefined,
        }
        const target = indexById.get(pa.pendingId)
        if (target) {
          (target as any).metadata = {
            ...(target as any).metadata,
            currentPhase: 'awaiting_approval',
            pendingApproval: enriched,
          }
        } else {
          // Fallback: no message in the loaded history claims this pendingId
          // (typical when the assistant message hasn't been persisted yet —
          // e.g., approval fired before doOnComplete). Append to the last
          // assistant; same as pre-RFC behavior, but logged so a regression
          // where multiple unmatched pendings collide is observable.
          const assistantMessages = messages.value.filter(m => m.role === 'assistant')
          const lastAssistant = assistantMessages[assistantMessages.length - 1]
          if (lastAssistant) {
            console.warn('[hydrate] pendingId %s has no owning message — falling back to last assistant', pa.pendingId)
            ;(lastAssistant as any).metadata = {
              ...(lastAssistant as any).metadata,
              currentPhase: 'awaiting_approval',
              pendingApproval: enriched,
            }
          }
        }
      }

      // Reverse direction: any local pending_approval whose pendingId is not
      // in the server's list got resolved (timeout / consume) without a UI
      // event — flip to expired so MessageBubble hides the banner.
      const serverIds = new Set<string>(pendingApprovals.map((p: any) => p.pendingId))
      for (const m of messages.value) {
        if (m.role !== 'assistant') continue
        const meta = (m as any).metadata
        const local = meta?.pendingApproval
        if (local?.status === 'pending_approval'
            && local.pendingId
            && !serverIds.has(local.pendingId)) {
          (m as any).metadata = {
            ...meta,
            pendingApproval: { ...local, status: 'expired' },
          }
        }
      }
    } catch {
      // hydration 失败不影响正常使用
    }

    // 决定是否重连 SSE：
    // - 快照 streamStatus==='running' → 直接重连
    // - 否则探测实时状态（兜底处理：渠道消息进入后侧栏快照未刷新时，仍能接入运行中的流）
    let shouldReconnect = conv.streamStatus === 'running'
    if (!shouldReconnect) {
      try {
        const statusRes: any = await conversationApi.getStatus(requestedConvId)
        if (currentConversationId.value !== requestedConvId) return
        shouldReconnect = statusRes?.data?.streamStatus === 'running'
      } catch {
        // 探测失败不阻断主流程
      }
    }
    if (currentConversationId.value === requestedConvId && shouldReconnect) {
      await reconnectStream(requestedConvId)
    }
  } catch (e) {
    mcToast.error(t('chat.loadMessagesFailed'))
  }
}

function newConversation() {
  messageNavigationSeq++
  pendingMessageTarget = null
  messageNavigationNotice.value = ''
  // Creating a new chat is just local navigation. Keep any previous backend
  // run alive so the user can return and reconnect to it later.
  resetForNewConversation()
  currentConversationId.value = `conv_${Date.now()}_${Math.random().toString(36).slice(2, 8)}`
  messages.value = []
  // A fresh conversation defers to the selected agent's model (then the global
  // default) until the user explicitly picks one.
  userPickedModel.value = false
  applyConversationModel()
}

// The sidebar performs the delete API call(s) and emits the removed ids.
// Drop them from the local list and reset the chat area if the conversation
// currently open was among those deleted.
function onConversationsDeleted(ids: string[]) {
  conversations.value = conversations.value.filter(c => !ids.includes(c.conversationId))
  if (ids.includes(currentConversationId.value)) {
    messageNavigationSeq++
    pendingMessageTarget = null
    messageNavigationNotice.value = ''
    resetStreamingState()
    messages.value = []
    resetMessagePage()
    polledConvId = ''
    polledActivityKey = ''
    polledWasRunning = false
    currentConversationId.value = ''
    // Deleting the open conversation drops us back to a blank slate — clear the
    // manual-pick guard so the next message (which mints a fresh conversation)
    // seeds from the agent override again instead of inheriting the deleted
    // conversation's pick. Mirrors newConversation()/selectConversation().
    userPickedModel.value = false
  }
}

async function clearMessages() {
  if (!currentConversationId.value) return
  try {
    resetStreamingState()
    await conversationApi.clearMessages(currentConversationId.value)
    messages.value = []
  } catch {
    messages.value = []
  }
}

// onModelChange removed — replaced by selectModel()

function goToModelSettings(providerId?: string) {
  if (!isAdmin.value) {
    mcToast.warning(t('chat.modelConfigAdminOnly'))
    return
  }
  // Issue #81: when called with a providerId (e.g. from the unhealthy popup or
  // ModelSelector's Fix button), pass it as a query param so a follow-up PR can
  // scroll/focus the right card on the settings page. Today the consumer just
  // ignores it; harmless meanwhile.
  router.push({ path: '/settings/models', query: providerId ? { focus: providerId } : {} })
}

// ============ 计算属性：是否有待审批 ============
const hasPendingApproval = computed(() => {
  return messages.value.some(
    m => m.role === 'assistant' && (m as any).metadata?.pendingApproval?.status === 'pending_approval'
  )
})

// 当前待审批的那条数据（传给 ChatInput 用于渲染审批栏）
const activePendingApproval = computed(() => {
  const msg = messages.value.findLast(
    m => m.role === 'assistant' && (m as any).metadata?.pendingApproval?.status === 'pending_approval'
  )
  return (msg as any)?.metadata?.pendingApproval ?? null
})

// 当前工具调用数
const toolCallCount = computed(() => {
  const lastMsg = messages.value.findLast(m => m.role === 'assistant')
  return lastMsg?.metadata?.toolCalls?.length ?? 0
})

// 当前正在执行的工具名称
const currentRunningToolName = computed(() => {
  if (!isGenerating.value) return ''
  const lastMsg = messages.value.findLast(m => m.role === 'assistant')
  const metadata = lastMsg?.metadata
  if (metadata?.runningToolName) return metadata.runningToolName
  const runningTool = metadata?.toolCalls?.findLast((tc: any) => tc.status === 'running')
  return runningTool?.name || heartbeat.value?.runningToolName || ''
})

// 当前正在生成的消息的 token 数据
const currentGeneratingTokens = computed(() => {
  if (!isGenerating.value) return 0
  // 找到最后一条 assistant 消息（可能仍在生成）
  const lastMsg = messages.value.findLast(m => m.role === 'assistant')
  // 返回 completionTokens（从服务器响应中获取）
  return (lastMsg as any)?.completionTokens ?? 0
})

const currentPromptTokens = computed(() => {
  if (!isGenerating.value) return 0
  const lastMsg = messages.value.findLast(m => m.role === 'assistant')
  return (lastMsg as any)?.promptTokens ?? 0
})

// ============ 消息发送和处理 ============
async function handleSendMessage(content: string) {
  // 允许在等待审批时发送审批命令
  const isApprovalCommand = /^\/(approve|deny)$/i.test(content.trim())

  if ((!content && pendingAttachments.value.length === 0) || !selectedAgentId.value || blockingPrompt.value) return
  // 员工已下线：前端先拦一层，避免把消息发出去再收到一条失败气泡。
  if (currentAgent.value && currentAgent.value.enabled === false) {
    mcToast.warning(t('chat.agentOffline'))
    return
  }
  // 不再阻止运行中发送 — useChat 会自动走 interrupt/queue 路径

  // 拦截 /approve 和 /deny 命令 —— 通过 SSE 流发送（和普通消息相同通道）
  const trimmed = content.trim().toLowerCase()
  if (trimmed === '/approve' || trimmed === '/deny') {
    if (!currentConversationId.value) {
      mcToast.warning('No active conversation')
      inputText.value = ''
      chatInputRef.value?.clear?.()
      return
    }

    // 检查是否有 pending approval
    const pendingMsg = messages.value.findLast(
      m => m.role === 'assistant' && (m as any).metadata?.pendingApproval?.status === 'pending_approval'
    )
    if (!pendingMsg) {
      mcToast.warning('No pending approval to process')
      inputText.value = ''
      chatInputRef.value?.clear?.()
      return
    }

    // 乐观更新审批状态
    const decision = trimmed === '/approve' ? 'approved' : 'denied'
    ;(pendingMsg as any).metadata.pendingApproval.status = decision

    inputText.value = ''
    chatInputRef.value?.clear?.()

    // 通过正常 SSE 流发送（复用聊天通道，replay 结果实时流式推送）
    try {
      await sendChatMessage(trimmed, {
        conversationId: currentConversationId.value,
        agentId: selectedAgentId.value,
        contentParts: [],
      })
      clearUserStoppedMarker(currentConversationId.value)
    } catch (e: any) {
      console.error('Approval stream failed:', e)
      // 回滚乐观更新
      ;(pendingMsg as any).metadata.pendingApproval.status = 'pending_approval'
      mcToast.error(e?.message || 'Approval failed')
    }
    return
  }

  if (!currentConversationId.value) {
    currentConversationId.value = `conv_${Date.now()}_${Math.random().toString(36).slice(2, 8)}`
  }

  // Issue #81 v2 R2: only abort when there is genuinely no usable provider.
  // If the active provider is unhealthy but another is LIVE, let the request
  // through — NodeStreamingChatHelper's fallback walker will pick it up and
  // emit a "warning" SSE delta which the input handler surfaces as a toast.
  if (!activeModels.value?.activeLlm?.providerId || !activeModels.value?.activeLlm?.model) {
    blockingPrompt.value = true
    return
  }
  if (blockingPrompt.value) {
    return
  }

  const outgoingAttachments = pendingAttachments.value.map((attachment) => ({ ...attachment }))
  const contentParts = buildOutgoingParts(content, outgoingAttachments)

  // 先暂存，发送成功后再清空（失败时恢复）
  const savedInput = inputText.value
  const savedAttachments = [...pendingAttachments.value]
  // Stash for async-error recovery in onStreamEnd (sync catch can't reach this).
  pendingSendDraft.value = { input: savedInput, attachments: savedAttachments }
  inputText.value = ''
  chatInputRef.value?.clear?.()
  pendingAttachments.value = []

  try {
    await sendChatMessage(content, {
      conversationId: currentConversationId.value,
      agentId: selectedAgentId.value,
      contentParts,
      thinkingLevel: thinkingLevel.value,
      modelProvider: activeModels.value?.activeLlm?.providerId,
      modelName: activeModels.value?.activeLlm?.model,
      attachments: outgoingAttachments.map(a => ({
        type: 'file' as const,
        fileUrl: a.url,
        fileName: a.name,
        storedName: a.storedName,
        contentType: a.contentType,
        fileSize: a.size,
        path: a.path,
      })),
    })
    clearUserStoppedMarker(currentConversationId.value)
    // 发送成功后释放 ObjectURL
    revokeAllPreviewUrls()
  } catch (e) {
    console.error('Send message failed:', e)
    // 发送失败：恢复输入和附件，用户不丢失已上传的文件
    if (!inputText.value) inputText.value = savedInput
    if (pendingAttachments.value.length === 0) pendingAttachments.value = savedAttachments
  }
}

function handleStopStream() {
  // Mirror useChat's `activelyStreaming` gate: only arm the poll guard when the
  // Stop actually applies to a run we are attached to.
  const activelyStreaming = isGenerating.value
    || streamPhase.value === 'reconnecting'
    || streamPhase.value === 'awaiting_approval'
  if (activelyStreaming && currentConversationId.value) {
    userStoppedConvId = currentConversationId.value
    userStoppedUserCount = messages.value.filter(m => m.role === 'user').length
  }
  stopChatGeneration()
}

async function handleRegenerate(message: Message) {
  if (isGenerating.value || !currentConversationId.value || !selectedAgentId.value) return
  const idx = messages.value.indexOf(message)
  if (idx >= 0) {
    // The server drops the trailing assistant block and reuses the persisted
    // seed user message (no duplicate user row) — mirror the truncation locally.
    messages.value.splice(idx)
  }
  try {
    await sendChatMessage('', {
      conversationId: currentConversationId.value,
      agentId: selectedAgentId.value,
      contentParts: [],
      thinkingLevel: thinkingLevel.value,
      modelProvider: activeModels.value?.activeLlm?.providerId,
      modelName: activeModels.value?.activeLlm?.model,
      regenerate: true,
    })
  } catch (e: any) {
    console.error('Regenerate failed:', e)
    mcToast.error(e?.message || t('chat.regenerateFailed'))
  }
}

async function handleRewind(message: Message) {
  if (isGenerating.value || !currentConversationId.value) return
  const idx = messages.value.indexOf(message)
  if (idx < 0) return
  const count = messages.value.length - idx
  try {
    await ElMessageBox.confirm(
      t('chat.rewindConfirm', { count }),
      t('chat.rewindHere'),
      { type: 'warning' }
    )
  } catch {
    return // user cancelled
  }
  try {
    const res = await conversationApi.rewindMessage(
      currentConversationId.value,
      String(message.id)
    )
    messages.value.splice(idx)
    // Sync the sidebar entry from the server-recomputed aggregates.
    const data = res.data as { deletedCount: number; messageCount: number; lastMessage: string | null } | undefined
    const conv = conversations.value.find(c => c.conversationId === currentConversationId.value)
    if (conv && data) {
      conv.lastMessage = data.lastMessage ?? ''
      conv.messageCount = data.messageCount
    }
  } catch (e: any) {
    mcToast.error(e?.message || t('chat.rewindFailed'))
  }
}

function sendSuggestion(text: string) {
  inputText.value = text
  handleSendMessage(text)
}

function handleToggleThinking(message: import('@/types').Message, expanded: boolean) {
  message.thinkingExpanded = expanded
}

// ============ 审批处理 ============
async function handleApprove(pendingId: string) {
  if (!currentConversationId.value) return
  await handleSendMessage('/approve')
}

async function handleDeny(pendingId: string) {
  if (!currentConversationId.value) return
  await handleSendMessage('/deny')
}

// Always-approve: create the matching grant first, then send /approve as usual.
// Failure to create the grant doesn't block the approval — we still forward
// /approve so the user's click isn't lost, just toast the error.
async function handleApproveAlways(
  payload: { pendingId: string; scope: 'CONVERSATION' | 'AGENT' | 'USER' },
) {
  if (!currentConversationId.value) return
  const pa = activePendingApproval.value
  if (!pa) return

  // Resolve scope_id from the scope dimension.
  let scopeId = ''
  if (payload.scope === 'CONVERSATION') {
    scopeId = currentConversationId.value
  } else if (payload.scope === 'AGENT') {
    scopeId = String(currentAgent.value?.id ?? '')
  } else if (payload.scope === 'USER') {
    // Login persists the id under 'userId' (see Login.vue); the old 'mc-user-id'
    // key was never written, so USER-scope always-approve silently failed to
    // resolve a scopeId and fell back to a one-shot /approve without a grant.
    const me = localStorage.getItem(STORAGE_KEYS.userId)
    if (me) scopeId = me
  }
  if (!scopeId) {
    ElMessage.error('Cannot resolve scope id for always-approve')
    await handleSendMessage('/approve')
    return
  }

  try {
    const sev = pa.maxSeverity ?? 'LOW'
    // Severity ceiling = at-or-above the current finding's severity. CRITICAL
    // never enters this path (the backend rejects it), so HIGH covers the rest.
    const ceiling = sev === 'HIGH' || sev === 'CRITICAL' ? 'HIGH'
      : sev === 'MEDIUM' ? 'MEDIUM' : 'LOW'
    const ruleId = pa.findings?.find((f: { ruleId?: string }) => !!f.ruleId)?.ruleId ?? null
    await approvalApi.createGrant({
      scopeType: payload.scope,
      scopeId,
      toolName: pa.toolName,
      ruleId,
      maxSeverity: ceiling,
      grantKind: payload.scope === 'CONVERSATION' ? 'UNTIL_CONVERSATION_END' : 'ALWAYS',
      note: `created from approval banner (${pa.toolName})`,
    })
    ElMessage.success(
      t('chat.approveAlwaysCreated', { tool: pa.toolName }) as string,
    )
  } catch (e: any) {
    ElMessage.error(e?.message || 'Failed to create auto-approve rule')
  }
  await handleSendMessage('/approve')
}

// 重连到运行中的流
async function reconnectStream(conversationId: string) {
  try {
    await reconnectChatStream(conversationId)
  } catch (e) {
    console.error('[ChatConsole] Reconnect failed:', e)
    mcToast.warning(t('chat.reconnectFailed') || 'Stream reconnection failed')
  }
}

function handleCancelQueued() {
  cancelQueued()
}

// 简化版重置函数
function resetStreamingState() {
  // 先通知后端停止旧流（fire-and-forget），再彻底清理前端状态
  stopChatGeneration()
  resetForNewConversation()
}

// ============ 附件处理 ============
async function handleFileSelect(files: File[]) {
  if (!currentConversationId.value) {
    newConversation()
  }

  uploadingAttachment.value = true
  try {
    for (const file of files) {
      const res: any = await chatApi.uploadFile(currentConversationId.value, file)
      const data = res.data || {}
      // 图片/视频使用本地 ObjectURL 预览（避免 /api/v1/chat/files/ 需要 JWT 认证导致加载失败）
      const ct = data.contentType || file.type || ''
      const isPreviewable = ct.startsWith('image/') || ct.startsWith('video/')
      const previewUrl = isPreviewable ? URL.createObjectURL(file) : data.url
      pendingAttachments.value.push({
        name: data.fileName || file.name,
        size: data.size || file.size,
        url: data.url,
        storedName: data.storedName,
        path: data.path,
        contentType: data.contentType || file.type,
        previewUrl,
      })
    }
  } catch (e) {
    mcToast.error(t('chat.uploadFailed'))
  } finally {
    uploadingAttachment.value = false
  }
}

function removeAttachment(key: string) {
  // revoke 被移除附件的 ObjectURL，防止内存泄漏
  const removed = pendingAttachments.value.find(a => a.storedName === key || a.path === key)
  if (removed?.previewUrl?.startsWith('blob:')) {
    URL.revokeObjectURL(removed.previewUrl)
  }
  pendingAttachments.value = pendingAttachments.value.filter(
    a => a.storedName !== key && a.path !== key
  )
}

/** 释放所有 pending 附件的 ObjectURL */
function revokeAllPreviewUrls() {
  for (const a of pendingAttachments.value) {
    if (a.previewUrl?.startsWith('blob:')) {
      URL.revokeObjectURL(a.previewUrl)
    }
  }
}

function buildOutgoingParts(text: string, attachments: ChatAttachment[]): MessageContentPart[] {
  const parts: MessageContentPart[] = []
  if (text) parts.push({ type: 'text', text })
  for (const attachment of attachments) {
    const ct = attachment.contentType || ''
    const partType: MessageContentPart['type'] = ct.startsWith('video/') ? 'video'
      : ct.startsWith('image/') ? 'image'
      : 'file'
    parts.push({
      type: partType,
      fileUrl: attachment.url,
      fileName: attachment.name,
      storedName: attachment.storedName,
      contentType: attachment.contentType,
      fileSize: attachment.size,
      path: attachment.path,
    })
  }
  return parts
}

// ============ 工具函数 ============
function normalizeMessage(raw: Message, preserveGeneratingStatus?: boolean): Message {
  const msg: Message = { ...raw, contentParts: raw.contentParts ? [...raw.contentParts] : [] }

  // 统一解析 metadata：确保是对象而非 JSON 字符串
  // 注意：后端 metadata 在 DB 中是 JSON 字符串，Jackson 序列化时可能双重编码
  if (typeof msg.metadata === 'string') {
    try {
      let parsed = JSON.parse(msg.metadata)
      // 处理双重编码：parse 后仍然是字符串的情况
      if (typeof parsed === 'string') {
        try { parsed = JSON.parse(parsed) } catch { /* ignore */ }
      }
      msg.metadata = parsed
    } catch { msg.metadata = {} as any }
  }

  // 保留后端返回的 token 字段（MessageVO 新增）
  if ((raw as any).promptTokens) msg.promptTokens = (raw as any).promptTokens
  if ((raw as any).completionTokens) msg.completionTokens = (raw as any).completionTokens
  if ((raw as any).cacheReadTokens) msg.cacheReadTokens = (raw as any).cacheReadTokens
  if ((raw as any).cacheWriteTokens) msg.cacheWriteTokens = (raw as any).cacheWriteTokens
  if ((raw as any).reasoningTokens) msg.reasoningTokens = (raw as any).reasoningTokens
  if ((raw as any).runtimeModel) msg.runtimeModel = (raw as any).runtimeModel
  if ((raw as any).runtimeProvider) msg.runtimeProvider = (raw as any).runtimeProvider

  if (msg.contentParts.length === 0 && msg.content) {
    if (msg.role === 'assistant') {
      const parsed = parseThinkingContent(msg.content)
      // thinkingLevel=off 时不展示 thinking 内容，直接剥离 <think> 标签
      if (parsed.thinking && thinkingLevel.value !== 'off') {
        msg.contentParts.push({ type: 'thinking', text: parsed.thinking })
      }
      if (parsed.content) msg.contentParts.push({ type: 'text', text: parsed.content })
      msg.content = parsed.content
    } else {
      msg.contentParts.push({ type: 'text', text: msg.content })
    }
  }

  // 从 tool_call contentParts 还原 metadata.toolCalls
  const toolCallParts = msg.contentParts.filter(p => p.type === 'tool_call')
  if (toolCallParts.length > 0) {
    const toolCalls: ToolCallMeta[] = []
    for (const part of toolCallParts) {
      try {
        const parsed = JSON.parse(part.text || '{}')
        toolCalls.push({
          name: parsed.name || '',
          arguments: parsed.arguments,
          result: parsed.result,
          success: parsed.success,
          // 历史消息中不应有 running 状态的工具调用（流已结束）
          status: 'completed',
        })
      } catch {
        // skip malformed tool_call parts
      }
    }
    if (toolCalls.length > 0) {
      msg.metadata = { ...msg.metadata, toolCalls }
    }
    msg.contentParts = msg.contentParts.filter(p => p.type !== 'tool_call')
  }

  // 历史消息的 metadata.toolCalls 也需要清理 running 状态
  if (msg.metadata?.toolCalls) {
    const cleaned = msg.metadata.toolCalls.map((tc: ToolCallMeta) => ({
      ...tc,
      status: tc.status === 'running' ? 'completed' as const : tc.status,
    }))
    msg.metadata = { ...msg.metadata, toolCalls: cleaned }
  }

  if (!preserveGeneratingStatus && msg.status === 'generating') msg.status = 'failed'
  // interrupted 是合法的历史状态（interrupt-with-followup），不映射为 stopped
  if (!msg.status) msg.status = 'completed'

  // 从 file/image/video contentParts 恢复 attachments（历史消息 API 不返回单独的 attachments 字段）
  const fileParts = msg.contentParts.filter(p => (p.type === 'file' || p.type === 'image' || p.type === 'video') && p.fileUrl)
  if (fileParts.length > 0 && (!msg.attachments || msg.attachments.length === 0)) {
    msg.attachments = fileParts.map(p => ({
      name: p.fileName || 'unknown',
      size: typeof p.fileSize === 'number' ? p.fileSize : Number(p.fileSize) || 0,
      url: p.fileUrl!,
      storedName: p.storedName || '',
      path: p.path || '',
      contentType: p.contentType,
    }))
  }

  // 从持久化的 [错误] 文本重建 errorInfo，使刷新后也能显示错误卡片
  if (msg.role === 'assistant' && !msg.errorInfo) {
    const text = msg.content || msg.contentParts?.find(p => p.type === 'text')?.text || ''
    const rebuilt = reconstructErrorInfo(text)
    if (rebuilt) {
      msg.errorInfo = rebuilt
      msg.status = 'failed'
    }
  }

  return msg
}

function parseThinkingContent(raw: string): { content: string; thinking: string; hasThinking: boolean } {
  if (!raw) return { content: '', thinking: '', hasThinking: false }

  const normalized = raw.replace(/<thinking>/gi, '<think>').replace(/<\/thinking>/gi, '</think>')
  const thinkingParts: string[] = []
  const content = normalized.replace(/<think>([\s\S]*?)<\/think>/gi, (_, thinkingText: string) => {
    const cleanText = thinkingText.trim()
    if (cleanText) thinkingParts.push(cleanText)
    return ''
  }).trim()

  return {
    content,
    thinking: thinkingParts.join('\n\n').trim(),
    hasThinking: thinkingParts.length > 0,
  }
}

function handleCodeCopy(e: MouseEvent) {
  // Mermaid download button shares the same global click delegation. Handle
  // it first so the SVG export beats the copy-button selector below if the
  // user happens to click in an area where both ancestors are reachable.
  if (handleMermaidDownload(e)) return
  const btn = (e.target as HTMLElement).closest('.code-block__copy') as HTMLElement | null
  if (!btn) return
  // The copy button now sits inside <details><summary> for collapsible code
  // blocks. Without preventDefault the click would also toggle the details
  // open state — a regression introduced when we wrapped long blocks in
  // <details>. stopPropagation guards against any future ancestor handlers.
  e.preventDefault()
  e.stopPropagation()
  const encoded = btn.getAttribute('data-code')
  if (!encoded) return
  const code = decodeURIComponent(encoded)
  copyToClipboard(code).then(() => {
    btn.classList.add('copied')
    const textEl = btn.querySelector('.code-block__copy-text')
    if (textEl) textEl.textContent = t('chat.copied')
    setTimeout(() => {
      btn.classList.remove('copied')
      if (textEl) textEl.textContent = t('chat.copy')
    }, 1500)
  }).catch(() => {
    mcToast.error(t('chat.copyFailed'))
  })
}
</script>

<style scoped>
.ctx-usage-row {
  display: flex;
  justify-content: flex-end;
  width: calc(100% - 48px);
  max-width: var(--mc-content-reading-width);
  margin: 0 auto;
  padding: 0 4px 4px;
  box-sizing: border-box;
}
.cron-running-bar {
  display: flex;
  flex-direction: column;
  gap: 6px;
  width: calc(100% - 48px);
  max-width: var(--mc-content-reading-width);
  margin: 0 auto;
  padding: 10px 16px;
  box-sizing: border-box;
  background: var(--mc-warning-bg);
  border: 1px solid var(--mc-warning);
  border-radius: var(--mc-radius-md);
  color: var(--mc-text-primary);
  font-size: 13px;
}
.cron-running-item {
  display: flex;
  align-items: center;
  gap: 10px;
}
.cron-running-spinner {
  display: inline-block;
  font-size: 16px;
  animation: cron-spin 1.6s linear infinite;
}
@keyframes cron-spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}
.cron-running-text { line-height: 1.4; }
.cron-running-meta { color: var(--mc-text-secondary); margin-left: 4px; }

.chat-console-shell {
  background: transparent;
  min-height: 0;
  height: 100%;
  overflow: hidden;
}

.chat-console-frame {
  height: min(calc(100vh - var(--mc-viewport-chrome)), 100%);
  min-height: 0;
  overflow: hidden;
}

.chat-layout {
  display: flex;
  height: 100%;
  overflow: hidden;
  min-height: 0;
}

.chat-area {
  flex: 1;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--mc-chat-bg);
  position: relative;
  min-height: 0;
}

/* 拖拽上传遮罩 */
.drop-overlay {
  position: absolute;
  inset: 0;
  z-index: 100;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--chat-console-drop-overlay-bg);
  backdrop-filter: blur(2px);
}

.drop-overlay__content {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  padding: 40px 60px;
  border: 2px dashed var(--mc-primary);
  border-radius: 16px;
  background: var(--mc-bg-elevated);
  color: var(--mc-primary);
  font-size: 16px;
  font-weight: 500;
}

.fade-enter-active,
.fade-leave-active {
  transition: opacity 0.2s ease;
}

.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}

.chat-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 24px;
  background: var(--mc-card-bg);
  border-bottom: 1px solid var(--mc-border);
  min-height: 64px;
  box-sizing: border-box;
  gap: 16px;
}

.chat-header-left {
  display: flex;
  align-items: center;
  min-width: 0;
  gap: 10px;
}

.chat-header-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.chat-stage-copy {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.agent-badge {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0;
  background: transparent;
  max-width: 100%;
}

.agent-badge-icon {
  display: flex;
  align-items: center;
  font-size: 14px;
}

.agent-badge-avatar {
  width: 22px;
  height: 22px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  overflow: hidden;
  background: var(--chat-console-agent-badge-avatar-bg);
}

.agent-badge-logo {
  width: 22px;
  height: 22px;
  object-fit: contain;
  border-radius: 50%;
  flex-shrink: 0;
}

.agent-badge-text {
  display: flex;
  flex-direction: column;
  gap: 1px;
  min-width: 0;
}

.agent-badge-name {
  font-size: 16px;
  font-weight: 700;
  color: var(--mc-text-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  line-height: 1.4;
}


.status-dot {
  width: 8px; height: 8px; border-radius: 50%; flex-shrink: 0; margin-left: 2px;
  transition: background 0.3s;
}
.status-idle { background: var(--chat-console-status-idle-bg); box-shadow: 0 0 4px var(--chat-console-status-idle-shadow); }
.status-streaming { background: var(--chat-console-status-streaming-bg); box-shadow: 0 0 4px var(--chat-console-status-streaming-shadow); animation: pulse-dot 1.2s infinite; }
.status-error { background: var(--chat-console-status-error-bg); box-shadow: 0 0 4px var(--chat-console-status-error-shadow); }
@keyframes pulse-dot { 0%, 100% { opacity: 1; } 50% { opacity: 0.4; } }

.no-agent-hint {
  font-size: 13px;
  color: var(--mc-text-tertiary);
}

/* Model selector */
/* Model selector styles moved to ModelSelector.vue */

/* Header overflow menu */
.header-overflow-wrap {
  position: relative;
}

.header-btn {
  width: var(--mc-icon-button-size);
  height: var(--mc-icon-button-size);
  padding: 0;
  border: 1px solid var(--mc-border);
  background: var(--mc-card-bg);
  border-radius: var(--mc-radius-sm);
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--mc-text-secondary);
  transition: color 0.15s, border-color 0.15s, background 0.15s;
}

.header-btn:hover {
  border-color: var(--mc-danger);
  color: var(--mc-danger);
}

.header-btn:focus-visible,
.conv-toggle-btn:focus-visible {
  outline: 2px solid var(--mc-primary);
  outline-offset: 2px;
}

.message-navigation-notice {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 8px 24px 0;
  padding: 8px 12px;
  border: 1px solid var(--mc-border-light);
  border-radius: 8px;
  background: var(--mc-bg-sunken);
  color: var(--mc-text-secondary);
  font-size: 13px;
}

.model-prompt {
  margin: 24px auto 0;
  width: 100%;
  max-width: var(--mc-content-reading-width);
  padding: 24px;
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-xl);
  text-align: center;
  box-shadow: var(--mc-shadow-soft);
  box-sizing: border-box;
}

.model-prompt-title {
  font-size: 18px;
  font-weight: 700;
  color: var(--mc-text-primary);
  margin-bottom: 8px;
}

.model-prompt-desc {
  font-size: 14px;
  color: var(--mc-text-secondary);
  line-height: 1.6;
  margin-bottom: 16px;
}

.btn-primary {
  min-height: var(--mc-control-height);
  padding: 8px 16px;
  background: var(--mc-primary);
  color: white;
  border: none;
  border-radius: var(--mc-radius-sm);
  font-size: 14px;
  cursor: pointer;
  transition: background 0.15s;
}

.btn-primary:hover {
  background: var(--mc-primary-hover);
}

.btn-primary:focus-visible,
.btn-secondary:focus-visible {
  outline: 2px solid var(--mc-primary);
  outline-offset: 2px;
}

/* Issue #81: side-by-side primary + secondary actions in the model prompt. */
.model-prompt-actions {
  display: inline-flex;
  flex-wrap: wrap;
  gap: 8px;
  justify-content: center;
}

.btn-secondary {
  min-height: var(--mc-control-height);
  padding: 8px 16px;
  background: transparent;
  color: var(--mc-text-primary);
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-sm);
  font-size: 14px;
  cursor: pointer;
  transition: background 0.15s, color 0.15s, border-color 0.15s;
}

.btn-secondary:hover {
  background: var(--mc-panel-raised);
  border-color: var(--mc-primary);
}

/* ===== 移动端元素（桌面端隐藏） ===== */
.conv-backdrop {
  display: none;
}

.conv-toggle-btn {
  display: none;
}

/* ===== 移动端适配 ===== */
@media (max-width: 768px) {
  .chat-console-shell {
    padding: 0 !important;
    height: 100dvh !important;
    height: 100vh !important;
    overflow: hidden !important;
    min-height: 0 !important;
  }

  .chat-console-frame {
    height: 100% !important;
    min-height: 0 !important;
    overflow: hidden !important;
    border-radius: 0;
    border: none;
  }

  .conv-backdrop {
    display: block;
    position: fixed;
    inset: 0;
    z-index: 99;
    background: var(--chat-console-conv-backdrop-bg);
  }

  .conv-toggle-btn {
    display: flex;
    align-items: center;
    justify-content: center;
    width: 32px;
    height: 32px;
    border: 1px solid var(--mc-border);
    background: var(--mc-bg-elevated);
    border-radius: 6px;
    cursor: pointer;
    color: var(--mc-text-secondary);
    flex-shrink: 0;
    transition: all 0.15s;
  }

  .conv-toggle-btn:hover {
    border-color: var(--mc-primary);
    color: var(--mc-primary);
  }

  .chat-header {
    padding: 12px 16px;
    gap: 8px;
  }

  .agent-badge {
    min-width: 0;
  }

  .agent-badge-text {
    min-width: 0;
  }

  .model-select-trigger {
    max-width: 160px;
  }

  .model-dropdown {
    min-width: 200px;
  }

  .drop-overlay__content {
    padding: 24px 32px;
    font-size: 14px;
  }
}

@media (max-width: 480px) {
  .chat-header {
    padding: 8px 12px;
    min-height: 56px;
  }

  .chat-header-right {
    gap: 4px;
  }

  .model-select-trigger {
    max-width: 120px;
    height: 30px;
    padding: 0 8px;
    font-size: 12px;
  }

  .header-btn {
    width: 28px;
    height: 28px;
  }
}

</style>
