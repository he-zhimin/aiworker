<template>
  <div
    class="conversation-panel"
    :class="{ 'mobile-open': mobileOpen, 'conv-collapsed': collapsed && !isMobile }"
  >
    <div class="panel-header">
      <div v-if="!collapsed || isMobile" class="panel-header-copy">
        <div class="panel-kicker">{{ t('nav.chat') }}</div>
        <h2 class="panel-title">{{ t('chat.conversations') }}</h2>
      </div>
      <div class="panel-header-actions">
        <button
          v-if="(!collapsed || isMobile) && conversations.length > 0"
          class="panel-icon-btn"
          :class="{ active: selectMode }"
          @click="toggleSelectMode"
          :title="selectMode ? t('chat.exitSelectMode') : t('chat.selectMode')"
        >
          <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><polyline points="9 11 12 14 22 4"/><path d="M21 12v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11"/></svg>
        </button>
        <button class="new-chat-btn" @click="emit('new-chat')" :title="`${t('chat.newChat')} (⌘N)`">
          <el-icon><Plus /></el-icon>
        </button>
        <button
          v-if="!isMobile"
          class="panel-icon-btn conv-collapse-btn"
          :aria-label="collapsed ? t('common.expandSidebar') : t('common.collapseSidebar')"
          :aria-expanded="!collapsed"
          :title="collapsed ? t('common.expandSidebar') : t('common.collapseSidebar')"
          @click="emit('toggle-collapse')"
        >
          <svg v-if="!collapsed" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><polyline points="15 18 9 12 15 6"/></svg>
          <svg v-else width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><polyline points="9 18 15 12 9 6"/></svg>
        </button>
      </div>
    </div>

    <div class="agent-selector">
      <AgentPickerDialog
        block
        :model-value="agentFilterValue ?? selectedAgentId"
        :agents="agents"
        :compact="collapsed && !isMobile"
        :placeholder="t('chat.selectAgent')"
        :allow-all="allowAllAgents"
        :all-label="t('chat.allAgents')"
        @change="onAgentChange"
      />
    </div>

    <!-- 员工视角：列表已按当前员工过滤，给一个退出回全部会话的入口 -->
    <div v-if="lockedAgent && (!collapsed || isMobile)" class="agent-scope-bar">
      <span class="agent-scope-text">{{ t('chat.agentScopeHint') }}</span>
      <button class="agent-scope-exit" type="button" @click="emit('exit-agent-scope')">
        {{ t('chat.viewAllConversations') }}
      </button>
    </div>

    <div v-if="!collapsed || isMobile" class="conv-filter">
      <div class="conv-search-box">
        <svg class="conv-search-icon" width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="11" cy="11" r="8"/><line x1="21" y1="21" x2="16.65" y2="16.65"/></svg>
        <input
          v-model="convSearchQuery"
          class="conv-search-input"
          type="text"
          :placeholder="t('chat.searchConversations')"
          @keydown.escape="convSearchQuery = ''"
        />
        <button
          v-if="convSearchQuery"
          class="conv-search-clear"
          type="button"
          :title="t('common.clear')"
          @click="convSearchQuery = ''"
        >
          <svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/></svg>
        </button>
      </div>
    </div>

    <div class="conversation-list">
      <template v-for="group in groupedConversations" :key="group.label">
        <div v-if="!collapsed || isMobile" class="conv-group-title">{{ group.label }}</div>
        <McTooltip
          v-for="conv in group.items"
          :key="conv.conversationId"
          :content="conv.title"
          placement="right"
          :disabled="!collapsed || isMobile || !conv.title"
        >
          <div
            class="conv-item"
            :class="{
              active: !selectMode && currentConversationId === conv.conversationId,
              'is-running': conv.streamStatus === 'running',
              'is-selected': selectMode && selectedConvIds.includes(conv.conversationId),
              'menu-open': menuConvId === conv.conversationId,
            }"
            @click="onConvClick(conv)"
          >
            <label
              v-if="selectMode && (!collapsed || isMobile)"
              class="conv-checkbox"
              @click.stop
            >
              <input
                type="checkbox"
                :checked="selectedConvIds.includes(conv.conversationId)"
                @change="toggleConvSelection(conv)"
              />
            </label>
            <div class="conv-icon">
              <span class="conv-avatar">
                <AgentAvatar
                  :icon="convAvatarIcon(conv)"
                  :seed="conv.agentId || conv.conversationId"
                  :role="convAvatarRole(conv)"
                  :alt="conv.agentName || conv.title"
                />
              </span>
              <!-- 渠道标识仍保留，叠在员工头像右下角 -->
              <img
                v-if="!iconLoadErrors[conv.conversationId]"
                class="conv-channel-badge"
                :src="channelIconUrl(conv.source)"
                width="12"
                height="12"
                alt=""
                @error="iconLoadErrors[conv.conversationId] = true"
              />
              <span
                v-else
                class="conv-channel-badge conv-channel-badge--fallback"
                aria-hidden="true"
              >
                <svg width="8" height="8" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round">
                  <circle cx="12" cy="12" r="10"/><line x1="12" y1="8" x2="12" y2="12"/><line x1="12" y1="16" x2="12.01" y2="16"/>
                </svg>
              </span>
              <span
                v-if="conv.streamStatus === 'running'"
                class="conv-running-dot"
                :title="t('chat.streamGenerating')"
              ></span>
            </div>
            <div v-if="!collapsed || isMobile" class="conv-info">
              <input
                v-if="renamingConvId === conv.conversationId"
                v-model="renameText"
                class="conv-title-input"
                @keydown.enter="confirmRename(conv)"
                @keydown.escape="cancelRename"
                @blur="confirmRename(conv)"
                @click.stop
              />
              <div v-else class="conv-title" @dblclick.stop="startRename(conv)">
                <span>{{ conv.title }}</span>
                <span
                  v-if="convGoalStatus(conv.conversationId) === 'active'"
                  class="conv-goal-dot"
                  :title="t('goal.sidebarActive', '此对话有正在进行的目标')"
                ></span>
                <span
                  v-if="hasUnread(conv)"
                  class="conv-unread-dot"
                  :title="t('chat.hasUnread', '有新内容')"
                ></span>
                <span
                  v-if="conv.streamStatus === 'running'"
                  class="conv-running-badge"
                  :title="t('chat.streamGenerating')"
                >
                  <span class="conv-running-badge-pulse"></span>
                  {{ t('chat.streamGenerating') }}
                </span>
              </div>
              <div class="conv-meta">
                <span>{{ t('chat.messages', { count: conv.messageCount }) }}</span>
                <span class="conv-dot">·</span>
                <span>{{ formatConversationTime(conv.lastActiveTime) }}</span>
              </div>
            </div>
            <!-- Single overflow ("⋮") button — opens the conversation context menu. -->
            <div v-if="!selectMode && (!collapsed || isMobile)" class="conv-kebab-wrap">
              <button
                class="conv-kebab"
                :class="{ open: menuConvId === conv.conversationId }"
                @click.stop="openMenu(conv, $event)"
                :title="t('common.more')"
              >
                <svg width="15" height="15" viewBox="0 0 24 24" fill="currentColor"><circle cx="12" cy="5" r="1.6"/><circle cx="12" cy="12" r="1.6"/><circle cx="12" cy="19" r="1.6"/></svg>
              </button>
            </div>
          </div>
        </McTooltip>
      </template>

      <div v-if="conversations.length === 0" class="empty-convs">
        <p>{{ t('chat.noConversations') }}</p>
        <p>{{ t('chat.startNewChat') }}</p>
      </div>
      <div v-else-if="groupedConversations.length === 0" class="empty-convs">
        <p>{{ t('chat.noConversations') }}</p>
      </div>
    </div>

    <div v-if="selectMode && (!collapsed || isMobile)" class="conv-select-bar">
      <button class="conv-select-all" @click="toggleSelectAll">
        {{ allVisibleSelected ? t('chat.deselectAll') : t('chat.selectAll') }}
      </button>
      <span class="conv-select-count">{{ t('chat.selectedCount', { count: selectedConvIds.length }) }}</span>
      <button
        class="conv-batch-delete"
        :disabled="selectedConvIds.length === 0"
        @click="batchDeleteSelected"
      >
        {{ t('chat.batchDelete') }}
      </button>
    </div>

    <!-- Conversation context menu (kebab). -->
    <DropdownMenu
      :open="!!menuConv"
      :anchor="menuAnchor"
      :items="menuItems"
      @select="onMenuSelect"
      @close="closeMenu"
    >
      <template #item-icon="{ item }">
        <svg v-if="item.key === 'pin'" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><line x1="12" y1="17" x2="12" y2="22"/><path d="M9 10.76V5a2 2 0 0 1 2-2h2a2 2 0 0 1 2 2v5.76a2 2 0 0 0 .59 1.41L17 14H7l1.41-1.83A2 2 0 0 0 9 10.76z"/></svg>
        <svg v-else-if="item.key === 'rename'" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M11 4H4a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7"/><path d="M18.5 2.5a2.12 2.12 0 0 1 3 3L12 15l-4 1 1-4 9.5-9.5z"/></svg>
        <svg v-else-if="item.key === 'delete'" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><polyline points="3 6 5 6 21 6"/><path d="M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6m3 0V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2"/></svg>
      </template>
    </DropdownMenu>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, nextTick, watch, onBeforeUnmount } from 'vue'
import { useI18n } from 'vue-i18n'
import { Plus } from '@element-plus/icons-vue'
import AgentPickerDialog from '@/components/common/AgentPickerDialog.vue'
import AgentAvatar from '@/components/agents/AgentAvatar.vue'
import { agentAvatarRoleText } from '@/utils/agentAvatars'
import DropdownMenu, { type DropdownMenuItem } from '@/components/common/DropdownMenu.vue'
import McTooltip from '@/components/common/McTooltip.vue'
import { conversationApi } from '@/api/index'
import { extractMessages } from '@/utils/messageReconcile'
import { channelIconUrl } from '@/utils/channelSource'

// Track per-conversation channel-icon load failures so the fallback
// glyph renders cleanly instead of the browser's "broken image" icon.
const iconLoadErrors = ref<Record<string, boolean>>({})
import { mcToast } from '@/composables/useMcToast'
import { mcConfirm } from '@/components/common/useConfirm'
import type { Conversation, Agent } from '@/types'
import { useGoalStore } from '@/stores/useGoalStore'

const goalStore = useGoalStore()
/** Sidebar marker: a 6 px dot next to the conv title when that conv
 *  has an active goal. Color tracks status (orange = in progress).
 *  Falls back silently when the store hasn't loaded this conv yet. */
function convGoalStatus(cid: string): string | null {
  const g = goalStore.activeGoalByConv?.[cid]
  return g?.status ?? null
}

const props = defineProps<{
  conversations: Conversation[]
  currentConversationId: string
  agents: Agent[]
  selectedAgentId: string | number
  collapsed: boolean
  mobileOpen: boolean
  isMobile: boolean
  /** 员工视角：会话列表由父组件按 selectedAgentId 过滤，模板会显示「查看全部」出口 */
  lockedAgent?: boolean
  /** 顶部员工筛选框是否提供「全部员工」选项 */
  allowAllAgents?: boolean
  /** 筛选框当前值；未传时回退到 selectedAgentId */
  agentFilterValue?: string | number | null
}>()

const emit = defineEmits<{
  (e: 'select', conv: Conversation): void
  (e: 'new-chat'): void
  (e: 'agent-picked', value: string | number | null): void
  (e: 'exit-agent-scope'): void
  (e: 'toggle-collapse'): void
  (e: 'refresh'): void
  (e: 'deleted', ids: string[]): void
}>()

const { t } = useI18n()

/** 会话所属员工：优先用完整 Agent 数据做头像匹配，缺失时退回会话快照。 */
function convAgent(conv: Conversation): Agent | undefined {
  return props.agents.find(a => String(a.id) === String(conv.agentId))
}

function convAvatarIcon(conv: Conversation): string {
  return convAgent(conv)?.icon || conv.agentIcon || ''
}

function convAvatarRole(conv: Conversation): string {
  const agent = convAgent(conv)
  if (agent) return agentAvatarRoleText(agent)
  return [conv.agentName, conv.title].filter(Boolean).join(' ')
}

function onAgentChange(value: string | number | null) {
  emit('agent-picked', value)
}

// ==================== Conversation search ====================
// 查询框：在当前选中员工（selectedAgentId）的会话范围内，按标题或消息内容
// 关键字过滤。标题即时匹配；消息内容需要逐个会话拉取消息，做防抖异步搜索。
const convSearchQuery = ref('')

// 防抖后的关键字：只在此值变化时触发异步消息内容搜索。
const debouncedQuery = ref('')
const messageMatchedConvIds = ref<Set<string>>(new Set())
let searchTimer: ReturnType<typeof setTimeout> | null = null
let searchSeq = 0

watch(convSearchQuery, (val) => {
  if (searchTimer) clearTimeout(searchTimer)
  searchTimer = setTimeout(() => {
    debouncedQuery.value = val.trim()
  }, 300)
})

// 关键字清空时立即复位消息匹配结果，避免残留高亮/过滤。
watch(debouncedQuery, async (query) => {
  const seq = ++searchSeq
  if (!query) {
    messageMatchedConvIds.value = new Set()
    return
  }
  // 只搜索当前选中员工的会话；分批限制并发，避免员工会话过多时打爆接口。
  const scope = props.conversations.filter(
    c => c.agentId != null && String(c.agentId) === String(props.selectedAgentId),
  )
  const matched = new Set<string>()
  const CONCURRENCY = 6
  for (let i = 0; i < scope.length; i += CONCURRENCY) {
    const batch = scope.slice(i, i + CONCURRENCY)
    await Promise.all(
      batch.map(async (conv) => {
        try {
          const res: any = await conversationApi.listMessages(conv.conversationId)
          const messages = extractMessages(res).messages
          if (messages.some((m: any) => String(m.content ?? '').toLowerCase().includes(query.toLowerCase()))) {
            matched.add(conv.conversationId)
          }
        } catch {
          // 单个会话拉取失败不阻塞整体搜索
        }
      }),
    )
    if (seq !== searchSeq) return
  }
  if (seq !== searchSeq) return
  messageMatchedConvIds.value = matched
})

// 切换员工时作废旧员工的异步匹配结果，避免残留集合误匹配新员工的会话。
watch(() => props.selectedAgentId, () => {
  messageMatchedConvIds.value = new Set()
})

onBeforeUnmount(() => {
  if (searchTimer) clearTimeout(searchTimer)
})

// ==================== Grouping ====================
const groupedConversations = computed(() => {
  const now = new Date()
  const todayStart = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
  const yesterdayStart = todayStart - 86400000
  const last7Start = todayStart - 7 * 86400000

  // Pinned group sits at the top: the unified cron output (tasks_<wsId>) plus
  // any conversation the user has explicitly pinned, so important threads stay
  // reachable in one glance even after a busy day pushes others ahead.
  const pinned: Conversation[] = []
  const groups: { label: string; items: Conversation[] }[] = [
    { label: t('chat.datePinned', '置顶'), items: pinned },
    { label: t('chat.dateToday'), items: [] },
    { label: t('chat.dateYesterday'), items: [] },
    { label: t('chat.dateLast7Days'), items: [] },
    { label: t('chat.dateEarlier'), items: [] },
  ]

  const query = debouncedQuery.value.toLowerCase()
  const searching = !!query
  // 查询模式的搜索范围：当前选中员工（selectedAgentId）的会话。
  const agentScope = props.selectedAgentId != null && String(props.selectedAgentId) !== ''
    ? String(props.selectedAgentId)
    : ''

  for (const conv of props.conversations) {
    if (searching) {
      // 查询模式下：只保留当前员工的会话，且标题或消息内容命中关键字。
      if (agentScope && String(conv.agentId ?? '') !== agentScope) continue
      const titleHit = (conv.title || '').toLowerCase().includes(query)
      const contentHit = messageMatchedConvIds.value.has(conv.conversationId)
      if (!titleHit && !contentHit) continue
    }
    if ((conv.conversationId && conv.conversationId.startsWith('tasks_')) || conv.pinned) {
      pinned.push(conv)
      continue
    }
    const ts = conv.lastActiveTime ? new Date(conv.lastActiveTime).getTime() : 0
    if (ts >= todayStart) groups[1].items.push(conv)
    else if (ts >= yesterdayStart) groups[2].items.push(conv)
    else if (ts >= last7Start) groups[3].items.push(conv)
    else groups[4].items.push(conv)
  }

  return groups.filter(g => g.items.length > 0)
})

// ==================== Multi-select ====================
const selectMode = ref(false)
const selectedConvIds = ref<string[]>([])

function toggleSelectMode() {
  selectMode.value = !selectMode.value
  selectedConvIds.value = []
  closeMenu()
}

function toggleConvSelection(conv: Conversation) {
  const id = conv.conversationId
  const idx = selectedConvIds.value.indexOf(id)
  if (idx >= 0) selectedConvIds.value.splice(idx, 1)
  else selectedConvIds.value.push(id)
}

function onConvClick(conv: Conversation) {
  if (selectMode.value) toggleConvSelection(conv)
  else emit('select', conv)
}

const visibleConvIds = computed(() =>
  groupedConversations.value.flatMap(g => g.items.map(i => i.conversationId)))

const allVisibleSelected = computed(() =>
  visibleConvIds.value.length > 0 &&
  visibleConvIds.value.every(id => selectedConvIds.value.includes(id)))

function toggleSelectAll() {
  selectedConvIds.value = allVisibleSelected.value ? [] : [...visibleConvIds.value]
}

async function batchDeleteSelected() {
  const ids = [...selectedConvIds.value]
  if (ids.length === 0) return
  const ok = await mcConfirm({
    title: t('common.confirm'),
    message: t('chat.batchDeleteConfirm', { count: ids.length }),
    tone: 'danger',
  })
  if (!ok) return
  try {
    await conversationApi.batchDelete(ids)
    emit('deleted', ids)
    selectedConvIds.value = []
    selectMode.value = false
  } catch {
    mcToast.error(t('chat.batchDeleteFailed'))
  }
}

// ==================== Rename ====================
const renamingConvId = ref('')
const renameText = ref('')

function startRename(conv: Conversation) {
  renamingConvId.value = conv.conversationId
  renameText.value = conv.title || ''
  // Only one rename input exists at a time (v-if), so a query is reliable —
  // a template ref inside v-for resolves to an array and would not focus.
  nextTick(() => {
    const el = document.querySelector<HTMLInputElement>('.conv-title-input')
    el?.focus()
    el?.select()
  })
}

async function confirmRename(conv: Conversation) {
  const newTitle = renameText.value.trim()
  renamingConvId.value = ''
  if (!newTitle || newTitle === conv.title) return
  conv.title = newTitle
  try {
    await conversationApi.rename(conv.conversationId, newTitle)
  } catch {
    // Revert by asking the parent to reload the authoritative list.
    emit('refresh')
  }
}

function cancelRename() {
  renamingConvId.value = ''
}

// ==================== Pin ====================
async function togglePin(conv: Conversation) {
  const next = !conv.pinned
  conv.pinned = next ? 1 : 0
  try {
    await conversationApi.setPinned(conv.conversationId, next)
    emit('refresh')
  } catch {
    conv.pinned = next ? 0 : 1
    mcToast.error(t('chat.pinFailed'))
  }
}

// ==================== Delete ====================
async function confirmDelete(conv: Conversation) {
  const ok = await mcConfirm({
    title: t('common.confirm'),
    message: t('chat.deleteConfirm') || 'Delete this conversation?',
    tone: 'danger',
  })
  if (!ok) return
  try {
    await conversationApi.delete(conv.conversationId)
    emit('deleted', [conv.conversationId])
  } catch {
    mcToast.error(t('chat.deleteConversationFailed'))
  }
}

// ==================== Unread / formatting ====================
// Written by ChatConsole's markConversationViewed when a conversation is opened.
const VIEWED_KEY_PREFIX = 'mc-conv-viewed:'

function hasUnread(conv: Conversation): boolean {
  // Only the unified tasks_<wsId> conversation gets the unread treatment.
  if (!conv.conversationId || !conv.conversationId.startsWith('tasks_')) return false
  if (!conv.lastActiveTime) return false
  const lastActive = new Date(conv.lastActiveTime).getTime()
  if (!Number.isFinite(lastActive)) return false
  let viewed = 0
  try {
    viewed = Number(localStorage.getItem(VIEWED_KEY_PREFIX + conv.conversationId) || '0') // snowflake-precision-ok: stored value is a last-viewed epoch-ms timestamp, not an id
  } catch {
    // Treat as never-viewed when storage is unavailable.
  }
  if (props.currentConversationId === conv.conversationId) return false
  return lastActive > viewed
}

function formatConversationTime(time?: string) {
  if (!time) return t('chat.timeJustNow')
  const date = new Date(time)
  const diff = Date.now() - date.getTime()
  if (diff < 60 * 60 * 1000) return t('chat.timeMinutesAgo', { n: Math.max(1, Math.floor(diff / (60 * 1000))) })
  if (diff < 24 * 60 * 60 * 1000) return t('chat.timeHoursAgo', { n: Math.floor(diff / (60 * 60 * 1000)) })
  return date.toLocaleDateString()
}

// ==================== Context menu ====================
// One shared DropdownMenu instance, anchored to whichever row's kebab was
// clicked. menuConv being non-null is the open state.
const menuConv = ref<Conversation | null>(null)
const menuConvId = computed(() => menuConv.value?.conversationId || '')
const menuAnchor = ref<HTMLElement | null>(null)

const menuItems = computed<DropdownMenuItem[]>(() => [
  { key: 'pin', label: menuConv.value?.pinned ? t('chat.unpin') : t('chat.pin') },
  { key: 'rename', label: t('chat.rename') },
  { divider: true },
  { key: 'delete', label: t('common.delete'), danger: true },
])

function openMenu(conv: Conversation, e: MouseEvent) {
  if (menuConv.value?.conversationId === conv.conversationId) {
    closeMenu()
    return
  }
  menuAnchor.value = e.currentTarget as HTMLElement
  menuConv.value = conv
}

function closeMenu() {
  menuConv.value = null
}

function onMenuSelect(item: DropdownMenuItem) {
  const conv = menuConv.value
  if (!conv) return
  if (item.key === 'pin') togglePin(conv)
  else if (item.key === 'rename') startRename(conv)
  else if (item.key === 'delete') confirmDelete(conv)
}
</script>

<style scoped>
.conversation-panel {
  width: 248px;
  min-width: 248px;
  background: var(--mc-card-bg);
  border-right: 1px solid var(--mc-border);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  transition: width 0.25s ease, min-width 0.25s ease;
}

.conversation-panel.conv-collapsed {
  width: 54px;
  min-width: 54px;
}

.conversation-panel.conv-collapsed .panel-header {
  justify-content: center;
  padding: 16px 8px;
}

.conversation-panel.conv-collapsed .agent-selector {
  padding: 12px 6px;
}

.conversation-panel.conv-collapsed .conv-item {
  justify-content: center;
  padding: 10px 6px;
}

.conversation-panel.conv-collapsed .conv-icon {
  margin: 0;
}

.conv-collapse-btn:hover {
  color: var(--mc-text-primary);
  border-color: var(--mc-border-strong);
}

.panel-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  min-height: 64px;
  padding: 12px 14px;
  border-bottom: 1px solid var(--mc-border);
}

.panel-header-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-left: auto;
}

.panel-icon-btn {
  width: 28px;
  height: 28px;
  padding: 0;
  border: 1px solid var(--mc-border);
  background: var(--mc-panel-raised);
  border-radius: var(--mc-radius-sm);
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--mc-text-secondary);
  transition: color 0.15s, border-color 0.15s, background 0.15s;
}

.panel-icon-btn:hover {
  color: var(--mc-text-primary);
  border-color: var(--mc-border-strong);
}

.panel-icon-btn:focus-visible,
.new-chat-btn:focus-visible,
.conv-search-clear:focus-visible,
.agent-scope-exit:focus-visible {
  outline: 2px solid var(--mc-primary);
  outline-offset: 2px;
}

.panel-icon-btn.active {
  background: var(--mc-primary);
  border-color: var(--mc-primary);
  color: white;
}

.new-chat-btn {
  width: 28px;
  height: 28px;
  padding: 0;
  border: 1px solid var(--mc-border);
  background: var(--mc-primary-bg);
  border-radius: var(--mc-radius-sm);
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--mc-primary);
  transition: color 0.15s, border-color 0.15s, background 0.15s;
}

.new-chat-btn:hover {
  background: var(--mc-primary);
  border-color: var(--mc-primary);
  color: white;
}

.agent-selector {
  padding: 10px 12px 12px;
  border-bottom: 1px solid var(--mc-border-light);
  position: relative;
}

/* Scope hint + exit: shown while the list is filtered to one employee. */
.agent-scope-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 6px 12px;
  border-bottom: 1px solid var(--mc-border-light);
  background: var(--mc-primary-bg);
}

.agent-scope-text {
  font-size: 11px;
  color: var(--mc-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.agent-scope-exit {
  flex-shrink: 0;
  font-size: 11px;
  font-weight: 600;
  color: var(--mc-primary);
  background: transparent;
  border: none;
  padding: 2px 4px;
  border-radius: 6px;
  cursor: pointer;
  white-space: nowrap;
  transition: background 0.15s, opacity 0.15s;
}

.agent-scope-exit:hover {
  background: var(--mc-bg-elevated);
}

/* Conversation search box above the list. */
.conv-filter {
  padding: 8px 12px 0;
}

.conv-search-box {
  position: relative;
  display: flex;
  align-items: center;
}

.conv-search-icon {
  position: absolute;
  left: 9px;
  color: var(--mc-text-tertiary);
  pointer-events: none;
}

.conv-search-input {
  width: 100%;
  min-height: 32px;
  box-sizing: border-box;
  font-size: 12px;
  color: var(--mc-text-primary);
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-sm);
  padding: 6px 28px 6px 28px;
  outline: none;
  transition: border-color 0.15s, box-shadow 0.15s;
}

.conv-search-input::placeholder {
  color: var(--mc-text-tertiary);
}

.conv-search-box:focus-within {
  border-radius: var(--mc-radius-sm);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--mc-primary) 14%, transparent);
}

.conv-search-box:focus-within .conv-search-input {
  border-color: var(--mc-primary);
}

.conv-search-clear {
  position: absolute;
  right: 4px;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  border: none;
  background: transparent;
  color: var(--mc-text-tertiary);
  border-radius: 6px;
  cursor: pointer;
  padding: 0;
  transition: color 0.15s, background 0.15s;
}

.conv-search-clear:hover {
  color: var(--mc-text-primary);
  background: var(--mc-bg-sunken);
}

.conversation-list {
  flex: 1;
  overflow-y: auto;
  padding: 8px;
}

.conv-group-title {
  padding: 10px 10px 6px;
  font-size: 10px;
  font-weight: 700;
  color: var(--mc-text-tertiary);
  text-transform: uppercase;
  letter-spacing: 0.12em;
}

.conv-item {
  position: relative;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border-radius: var(--mc-radius-lg);
  cursor: pointer;
  transition: background 0.15s, color 0.15s;
}

.conv-item:hover {
  background: var(--mc-bg-sunken);
}

.conv-item.active {
  background: var(--mc-primary-bg);
}

.conv-icon {
  color: var(--mc-text-tertiary);
  flex-shrink: 0;
  position: relative;
  width: 28px;
  height: 28px;
}

.conv-avatar {
  width: 28px;
  height: 28px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  overflow: hidden;
  background: var(--conversation-sidebar-conv-avatar-bg);
}

/* 渠道标识缩成头像右下角的小徽标，保留来源辨识度。 */
.conv-channel-badge {
  position: absolute;
  right: -3px;
  bottom: -3px;
  width: 14px;
  height: 14px;
  padding: 1px;
  border-radius: 50%;
  background: var(--mc-bg-primary);
  box-shadow: 0 0 0 1px var(--mc-border-light);
  object-fit: contain;
}

.conv-channel-badge--fallback {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: var(--mc-text-tertiary);
}

.conv-item.active .conv-icon {
  color: var(--mc-primary);
}

/* Running indicator: pulsing dot on the icon corner (visible collapsed too). */
.conv-running-dot {
  position: absolute;
  top: -2px;
  right: -2px;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--conversation-sidebar-conv-running-dot-bg);
  box-shadow: 0 0 4px var(--conversation-sidebar-conv-running-dot-shadow), 0 0 0 2px var(--mc-bg-primary);
  animation: pulse-dot 1.2s infinite;
  pointer-events: none;
}

/* Fallback glyph when a channel icon SVG fails to load — replaces the
   browser's "broken image" placeholder with a small info icon that
   matches the surrounding icon's visual weight. */
.conv-icon-fallback {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: var(--mc-text-tertiary);
  line-height: 0;
}

/* Inline unread accent dot — shown next to title when a conversation has
   activity since the user's last view (currently scoped to tasks_<wsId>). */
.conv-unread-dot {
  display: inline-block;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--mc-primary);
  margin-left: 6px;
  flex-shrink: 0;
  vertical-align: middle;
}

/* Sidebar marker for "this conversation has an active goal". Same hue
 * family as the avatar ring; sits at 60% opacity so it whispers rather
 * than competes with unread / running indicators on the same row. */
.conv-goal-dot {
  display: inline-block;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--mc-primary);
  opacity: 0.7;
  margin-left: 6px;
  flex-shrink: 0;
  vertical-align: middle;
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--mc-primary) 18%, transparent);
}

.conv-item.is-running {
  background: color-mix(in srgb, var(--conversation-sidebar-conv-item-is-running-bg) 8%, transparent);
}

.conv-item.is-running:hover {
  background: color-mix(in srgb, var(--conversation-sidebar-conv-item-is-running-hover-bg) 14%, var(--mc-bg-sunken));
}

.conv-item.is-running.active {
  background: var(--mc-primary-bg);
}

/* Expanded state: small "generating..." badge to the right of the title. */
.conv-running-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
  font-size: 10px;
  font-weight: 500;
  color: var(--conversation-sidebar-conv-running-badge-text);
  background: var(--conversation-sidebar-conv-running-badge-bg);
  border: 1px solid var(--conversation-sidebar-conv-running-badge-border);
  padding: 1px 6px 1px 5px;
  border-radius: 10px;
  line-height: 1.3;
  white-space: nowrap;
}

.conv-running-badge-pulse {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--conversation-sidebar-conv-running-badge-pulse-bg);
  animation: pulse-dot 1.2s infinite;
}

.conv-info {
  flex: 1;
  overflow: hidden;
}

.conv-title {
  font-size: 13px;
  font-weight: 500;
  color: var(--mc-text-primary);
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

/* The title text itself carries the ellipsis; overflow:hidden on the flex
   parent would otherwise stop text-overflow from working. */
.conv-title > span:first-child {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  min-width: 0;
  flex: 1 1 auto;
}

.conv-item.active .conv-title {
  color: var(--mc-primary);
}

.conv-meta {
  font-size: 11px;
  color: var(--mc-text-tertiary);
  margin-top: 1px;
  display: flex;
  align-items: center;
  gap: 4px;
}

.conv-dot {
  color: var(--mc-text-tertiary);
}

.conv-title-input {
  width: 100%;
  font-size: 13px;
  font-weight: 500;
  color: var(--mc-text-primary);
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-primary);
  border-radius: 6px;
  padding: 2px 6px;
  outline: none;
  box-shadow: 0 0 0 2px var(--conversation-sidebar-conv-title-input-shadow);
}

/* The kebab overlays the right edge of the row so it reserves no layout
   width — the conversation title keeps its full space. A left-fading
   gradient masks the meta text behind it when the row is hovered. */
.conv-kebab-wrap {
  position: absolute;
  right: 6px;
  top: 50%;
  transform: translateY(-50%);
  display: flex;
  align-items: center;
  padding-left: 18px;
  border-radius: 12px;
  background: linear-gradient(to right, transparent, var(--mc-bg-sunken) 42%);
  opacity: 0;
  transition: opacity 0.15s;
}

.conv-item:hover .conv-kebab-wrap,
.conv-item:focus-within .conv-kebab-wrap,
.conv-item.active .conv-kebab-wrap,
.conv-item.menu-open .conv-kebab-wrap {
  opacity: 1;
}

.conv-item.active .conv-kebab-wrap {
  background: linear-gradient(to right, transparent, var(--mc-primary-bg) 42%);
}

.conv-kebab {
  width: 24px;
  height: 24px;
  border: none;
  background: none;
  cursor: pointer;
  color: var(--mc-text-tertiary);
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 6px;
  padding: 0;
  flex-shrink: 0;
  transition: background 0.15s, color 0.15s;
}

.conv-kebab:hover,
.conv-kebab.open {
  background: var(--mc-bg-elevated);
  color: var(--mc-text-primary);
}

.conv-checkbox {
  display: flex;
  align-items: center;
  flex-shrink: 0;
  cursor: pointer;
}

.conv-checkbox input {
  width: 15px;
  height: 15px;
  cursor: pointer;
  accent-color: var(--mc-primary);
}

.conv-item.is-selected {
  background: var(--mc-primary-bg);
}

.conv-select-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border-top: 1px solid var(--mc-border-light);
}

.conv-select-all {
  font-size: 12px;
  color: var(--mc-text-secondary);
  background: none;
  border: none;
  cursor: pointer;
  padding: 4px 6px;
  border-radius: 6px;
  white-space: nowrap;
}

.conv-select-all:hover {
  background: var(--mc-bg-sunken);
  color: var(--mc-text-primary);
}

.conv-select-count {
  flex: 1;
  font-size: 12px;
  color: var(--mc-text-tertiary);
  text-align: center;
  white-space: nowrap;
}

.conv-batch-delete {
  font-size: 12px;
  font-weight: 600;
  color: white;
  background: var(--mc-danger);
  border: none;
  border-radius: 8px;
  padding: 6px 12px;
  cursor: pointer;
  white-space: nowrap;
  transition: opacity 0.15s;
}

.conv-batch-delete:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.conv-batch-delete:not(:disabled):hover {
  opacity: 0.88;
}

.empty-convs {
  text-align: center;
  padding: 32px 16px;
  color: var(--mc-text-tertiary);
  font-size: 13px;
  line-height: 1.8;
}

@keyframes pulse-dot {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.4; }
}

/* ===== Mobile ===== */
@media (max-width: 768px) {
  .conversation-panel {
    position: fixed;
    left: 0;
    top: 0;
    bottom: 0;
    z-index: 100;
    width: 272px;
    min-width: 272px;
    transform: translateX(-100%);
    transition: transform 0.25s ease;
    box-shadow: none;
  }

  .conversation-panel.mobile-open {
    transform: translateX(0);
    box-shadow: 4px 0 16px var(--conversation-sidebar-conversation-panel-mobile-open-shadow);
  }
}
</style>
